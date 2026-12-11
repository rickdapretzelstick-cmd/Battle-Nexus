package com.battlenexus.fabric.p2p;

import com.battlenexus.core.identity.AccountBinding;
import com.battlenexus.core.identity.LocalIdentity;
import com.battlenexus.core.identity.MojangTrust;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.net.PeerConnection;
import com.battlenexus.core.net.PeerMux;
import com.battlenexus.core.receipt.MatchReceipt;
import com.battlenexus.core.receipt.ReceiptExchange;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.lockstep.LockstepBattle;
import com.battlenexus.fabric.lockstep.LockstepService;
import com.battlenexus.fabric.util.ServerScheduler;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One online match between two players' own games, start to finish, over a {@link PeerConnection}:
 *
 * <ol>
 * <li><b>Connect</b>: hole punch or relay, encrypted.</li>
 * <li><b>Accounts</b>: both sides prove their Minecraft account on this exact connection
 *     ({@link AccountBinding}, Mojang player certificates).</li>
 * <li><b>Battle</b>: the lockstep battle ({@link LockstepService}), only against the proven account.</li>
 * <li><b>Receipt</b>: when both games agree on the result, both sign it ({@link ReceiptExchange}).</li>
 * </ol>
 *
 * Network callbacks are moved onto the server thread, so every step runs there, in message order.
 */
public final class NetMatch implements PeerConnection.Listener, AccountBinding.Listener, ReceiptExchange.Listener {

    public enum Stage { CONNECTING, ACCOUNTS, BATTLE, SIGNING, DONE, FAILED }

    private final MinecraftServer server;
    private final UUID player, matchId, expectedPeer;
    private final MatchRules.GameType type;
    private final MatchRules.LevelRule levels;
    private final LocalIdentity me;
    private final String installKey;
    private final MojangTrust trust;
    private final Consumer<MatchReceipt> onReceipt;
    private PeerConnection conn;

    private volatile Stage stage = Stage.CONNECTING;
    private volatile String failure;
    private AccountBinding binding;
    private AccountBinding.PeerIdentity peer;
    private ReceiptExchange receipts;
    private volatile MatchReceipt receipt;
    private final List<JsonObject> heldBind = new ArrayList<>(), heldReceipt = new ArrayList<>();
    /**
     * Battle messages that came while our side was still checking their account. The other game may prove
     * ours a moment sooner and open the battle straight away (a remote signature, a relay hop): its opening
     * message must wait here, not be lost, or the handshake never completes. Played once their account is
     * proven; thrown away if it never is.
     */
    private final List<String> heldBattle = new ArrayList<>();
    private static final int MAX_HELD_BATTLE = 64;

    private NetMatch(MinecraftServer server, UUID player, UUID matchId, UUID expectedPeer, MatchRules.GameType type,
                     MatchRules.LevelRule levels, LocalIdentity me, String installKey, MojangTrust trust, Consumer<MatchReceipt> onReceipt) {
        this.server = server;
        this.player = player;
        this.matchId = matchId;
        this.expectedPeer = expectedPeer;
        this.type = type;
        this.levels = levels;
        this.me = me;
        this.installKey = installKey;
        this.trust = trust;
        this.onReceipt = onReceipt;
    }

    /**
     * Starts connecting. Both players call this with the same match id.
     *
     * @param expectedPeer the account matchmaking paired us with, or null to accept any proven account
     * @param peerAddress  their address as the DHT saw it (null: relay only)
     * @param relay        a volunteer relay, or null
     * @param onReceipt    gets the receipt both players signed
     */
    public static NetMatch start(MinecraftServer server, ServerPlayer player, UUID matchId, UUID expectedPeer,
                                 MatchRules.GameType type, MatchRules.LevelRule levels, LocalIdentity me, String installKey,
                                 MojangTrust trust, PeerMux mux, InetSocketAddress peerAddress, InetSocketAddress relay,
                                 PeerConnection.Options options, Consumer<MatchReceipt> onReceipt) {
        NetMatch m = new NetMatch(server, player.getUUID(), matchId, expectedPeer, type, levels, me, installKey, trust, onReceipt);
        m.conn = mux.connect(PeerMux.pairId(matchId.toString()), peerAddress, relay, options, m);
        return m;
    }

    public Stage stage() { return stage; }
    public String failure() { return failure; }

    private volatile Stage failedDuring;

    /** The step the match was on when it failed, or null. */
    public Stage failedDuring() { return failedDuring; }
    public MatchReceipt receipt() { return receipt; }
    public AccountBinding.PeerIdentity peer() { return peer; }
    public PeerConnection connection() { return conn; }

    /** Gives up (the player stopped searching or left). Any thread; a finished match is left alone. */
    public void cancel(String reason) {
        server.execute(() -> fail(reason));
    }

    // ---- connection (network threads) ----

    @Override
    public void onOpen(PeerConnection.Path path) {
        server.execute(() -> {
            if (stage != Stage.CONNECTING) return;
            stage = Stage.ACCOUNTS;
            binding = new AccountBinding(me, expectedPeer, conn.sessionTranscript(), trust, conn::send, this, System::currentTimeMillis);
            binding.start();
            for (JsonObject held : heldBind) binding.receive(held);
            heldBind.clear();
        });
    }

    @Override
    public void onMessage(String message) {
        server.execute(() -> dispatch(message));
    }

    @Override
    public void onClosed(String reason, boolean byPeer) {
        server.execute(() -> {
            if (stage == Stage.DONE || stage == Stage.FAILED) return;
            fail((byPeer ? "the other player closed the connection: " : "connection lost: ") + reason);
        });
    }

    private void dispatch(String message) {
        if (stage == Stage.DONE || stage == Stage.FAILED) return;
        JsonObject o;
        try {
            o = JsonParser.parseString(message).getAsJsonObject();
        } catch (RuntimeException e) {
            fail("the other game sent something unreadable");
            return;
        }
        String t = o.has("t") ? o.get("t").getAsString() : "";
        if (AccountBinding.handles(t)) {
            if (binding == null) heldBind.add(o); else binding.receive(o);
        } else if (ReceiptExchange.handles(t)) {
            if (receipts == null) heldReceipt.add(o); else receipts.receive(o);
        } else if (stage == Stage.BATTLE || stage == Stage.SIGNING) {
            LockstepService.receive(server, player, message);
        } else if (stage == Stage.CONNECTING || stage == Stage.ACCOUNTS) {
            // Not played until their account is proven (onBound); nothing is played with an unknown account.
            if (heldBattle.size() >= MAX_HELD_BATTLE) fail("the other game sent too much before its account was proven");
            else heldBattle.add(message);
        }
    }

    // ---- accounts ----

    @Override
    public void onBound(AccountBinding.PeerIdentity who) {
        peer = who;
        ServerPlayer p = server.getPlayerList().getPlayer(player);
        if (p == null) {
            fail("the player left");
            return;
        }
        String why = LockstepService.start(p, matchId, who.uuid(), type, levels, expectedPeer == null, conn::send);
        if (why != null) {
            fail(why);
            return;
        }
        stage = Stage.BATTLE;
        LockstepBattle battle = LockstepService.sessionOf(player);
        if (battle != null) {
            battle.setOnAgreed(this::onAgreed);
            // Called off, timed out or never finished here: the match is over. A battle that did finish here
            // is left alone (the other game's result can still be on its way; the receipt step decides then).
            battle.setOnClosed(b -> {
                if (stage != Stage.BATTLE) return;
                if (b.abortReason() != null) fail(b.abortReason());
                else if (b.localWinnerSide() == null) fail("the battle ended before it was finished");
                else if (b.disagreed()) fail("the two games disagree on the result");
            });
        }
        for (String held : heldBattle) LockstepService.receive(server, player, held);
        heldBattle.clear();
        BattleNexusMod.LOG.info("[Battle Nexus] match {}: playing {} ({}), account proven", matchId, who.name(), who.uuid());
    }

    @Override
    public void onFailed(String reason, boolean byPeer) {
        fail((byPeer ? "the other player refused our account: " : "their account could not be proven: ") + reason);
    }

    // ---- receipt ----

    private void onAgreed(LockstepBattle b) {
        if (stage != Stage.BATTLE || peer == null) return;
        stage = Stage.SIGNING;
        receipts = new ReceiptExchange(me, installKey, b.isSide1(), peer, matchId.toString(), b.format(), trust,
                conn::send, this, System::currentTimeMillis);
        for (JsonObject held : heldReceipt) receipts.receive(held);
        heldReceipt.clear();
        receipts.resultAgreed(b.localWinnerSide(), b.finalTurns(), b.finalState());
    }

    @Override
    public void onReceipt(MatchReceipt r) {
        receipt = r;
        stage = Stage.DONE;
        BattleNexusMod.LOG.info("[Battle Nexus] match {}: result signed by both players (receipt {})", matchId, r.id());
        try {
            onReceipt.accept(r);
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.error("[Battle Nexus] storing receipt {} failed", r.id(), e);
        }
        // Give the last message time to arrive before hanging up.
        ServerScheduler.later(100, srv -> conn.close("match finished"));
    }

    @Override
    public void onReceiptFailed(String reason) {
        fail("the result could not be signed: " + reason);
    }

    private void fail(String reason) {
        if (stage == Stage.DONE || stage == Stage.FAILED) return;
        Stage was = stage;
        failedDuring = was;
        stage = Stage.FAILED;
        failure = reason;
        BattleNexusMod.LOG.warn("[Battle Nexus] match {} failed during {}: {}", matchId, was, reason);
        if (was == Stage.BATTLE) LockstepService.leave(player, reason);
        conn.close(reason);
    }
}
