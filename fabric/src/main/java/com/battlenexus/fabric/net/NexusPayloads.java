package com.battlenexus.fabric.net;

import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * Battle Nexus packets. In host mode a player's registrations live on their own computer, so
 * whoever hosts the match asks each player's client for them and re-verifies every one.
 *
 * Client → server packets are capped by Minecraft at 32 KiB, so registrations travel one per packet.
 */
public final class NexusPayloads {
    private NexusPayloads() {}

    /** Largest JSON a client sends in one packet (bytes, UTF-8), under vanilla's 32767 limit. */
    public static final int MAX_C2S_JSON = 30_000;
    private static final int MAX_S2C_JSON = 900_000;

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("battle_nexus", path);
    }

    // ---- server → client ----

    /** "Send me your registrations for this player id." */
    public record RequestRoster(UUID player) implements CustomPacketPayload {
        public static final Type<RequestRoster> TYPE = new Type<>(id("request_roster"));
        public static final StreamCodec<ByteBuf, RequestRoster> CODEC =
                StreamCodec.composite(UUIDUtil.STREAM_CODEC, RequestRoster::player, RequestRoster::new);
        @Override public Type<RequestRoster> type() { return TYPE; }
    }

    /** "Store this registration in your local roster" (a player registered while on someone else's world). */
    public record StoreRegistration(String json) implements CustomPacketPayload {
        public static final Type<StoreRegistration> TYPE = new Type<>(id("store_registration"));
        public static final StreamCodec<ByteBuf, StoreRegistration> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_S2C_JSON), StoreRegistration::json, StoreRegistration::new);
        @Override public Type<StoreRegistration> type() { return TYPE; }
    }

    public record RemoveRegistration(UUID owner, String key) implements CustomPacketPayload {
        public static final Type<RemoveRegistration> TYPE = new Type<>(id("remove_registration"));
        public static final StreamCodec<ByteBuf, RemoveRegistration> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, RemoveRegistration::owner, ByteBufCodecs.stringUtf8(512), RemoveRegistration::key,
                RemoveRegistration::new);
        @Override public Type<RemoveRegistration> type() { return TYPE; }
    }

    /** The host's seed commitment, sent before any player nonce is accepted. */
    public record MatchCommit(UUID matchId, String commitment) implements CustomPacketPayload {
        public static final Type<MatchCommit> TYPE = new Type<>(id("match_commit"));
        public static final StreamCodec<ByteBuf, MatchCommit> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, MatchCommit::matchId, ByteBufCodecs.stringUtf8(128), MatchCommit::commitment,
                MatchCommit::new);
        @Override public Type<MatchCommit> type() { return TYPE; }
    }

    /** The finished match record, for the player's own history. */
    public record MatchResult(String json) implements CustomPacketPayload {
        public static final Type<MatchResult> TYPE = new Type<>(id("match_result"));
        public static final StreamCodec<ByteBuf, MatchResult> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_S2C_JSON), MatchResult::json, MatchResult::new);
        @Override public Type<MatchResult> type() { return TYPE; }
    }

    /** "Open the Battle Nexus screen" (right-clicking the Registrar), on the given tab. */
    public record OpenNexusUi(int tab) implements CustomPacketPayload {
        public static final Type<OpenNexusUi> TYPE = new Type<>(id("open_ui"));
        public static final StreamCodec<ByteBuf, OpenNexusUi> CODEC =
                StreamCodec.composite(ByteBufCodecs.VAR_INT, OpenNexusUi::tab, OpenNexusUi::new);
        @Override public Type<OpenNexusUi> type() { return TYPE; }
    }

    /** Team selection for a match: rules, opponent and every registration with the host's verdict on it. */
    public record OpenTeamPicker(String json) implements CustomPacketPayload {
        public static final Type<OpenTeamPicker> TYPE = new Type<>(id("open_team_picker"));
        public static final StreamCodec<ByteBuf, OpenTeamPicker> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_S2C_JSON), OpenTeamPicker::json, OpenTeamPicker::new);
        @Override public Type<OpenTeamPicker> type() { return TYPE; }
    }

    /** The answer to {@link PickTeam}: empty {@code problems} means the team is locked in. */
    public record TeamResult(UUID matchId, String problems) implements CustomPacketPayload {
        public static final Type<TeamResult> TYPE = new Type<>(id("team_result"));
        public static final StreamCodec<ByteBuf, TeamResult> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, TeamResult::matchId, ByteBufCodecs.stringUtf8(8192), TeamResult::problems, TeamResult::new);
        @Override public Type<TeamResult> type() { return TYPE; }
    }

    /** The match left team selection (it started, or was called off when {@code cancelled}): close the picker. */
    /** {@code noPick}: the player who ran out of time picking a team, or "" when nobody (or both) did. */
    public record CloseTeamPicker(UUID matchId, boolean cancelled, String noPick) implements CustomPacketPayload {
        public static final Type<CloseTeamPicker> TYPE = new Type<>(id("close_team_picker"));
        public static final StreamCodec<ByteBuf, CloseTeamPicker> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, CloseTeamPicker::matchId, ByteBufCodecs.BOOL, CloseTeamPicker::cancelled,
                ByteBufCodecs.stringUtf8(64), CloseTeamPicker::noPick, CloseTeamPicker::new);
        @Override public Type<CloseTeamPicker> type() { return TYPE; }
    }

    /** A short message for the open Battle Nexus screen (also shown in chat). */
    public record Notice(String text, boolean error) implements CustomPacketPayload {
        public static final Type<Notice> TYPE = new Type<>(id("notice"));
        public static final StreamCodec<ByteBuf, Notice> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(2048), Notice::text, ByteBufCodecs.BOOL, Notice::error, Notice::new);
        @Override public Type<Notice> type() { return TYPE; }
    }

    // ---- client → server ----

    /** The team, as registration keys in battle order (comma separated). */
    public record PickTeam(UUID matchId, String keys) implements CustomPacketPayload {
        public static final Type<PickTeam> TYPE = new Type<>(id("pick_team"));
        public static final StreamCodec<ByteBuf, PickTeam> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, PickTeam::matchId, ByteBufCodecs.stringUtf8(4096), PickTeam::keys, PickTeam::new);
        @Override public Type<PickTeam> type() { return TYPE; }
    }

    public record LeaveMatch(UUID matchId) implements CustomPacketPayload {
        public static final Type<LeaveMatch> TYPE = new Type<>(id("leave_match"));
        public static final StreamCodec<ByteBuf, LeaveMatch> CODEC =
                StreamCodec.composite(UUIDUtil.STREAM_CODEC, LeaveMatch::matchId, LeaveMatch::new);
        @Override public Type<LeaveMatch> type() { return TYPE; }
    }

    /** "Register the Pokémon in party slot {@code slot} (0–5)." */
    public record RegisterSlot(int slot) implements CustomPacketPayload {
        public static final Type<RegisterSlot> TYPE = new Type<>(id("register_slot"));
        public static final StreamCodec<ByteBuf, RegisterSlot> CODEC =
                StreamCodec.composite(ByteBufCodecs.VAR_INT, RegisterSlot::slot, RegisterSlot::new);
        @Override public Type<RegisterSlot> type() { return TYPE; }
    }

    /** "Remove my registration with this key." */
    public record Unregister(String key) implements CustomPacketPayload {
        public static final Type<Unregister> TYPE = new Type<>(id("unregister"));
        public static final StreamCodec<ByteBuf, Unregister> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(512), Unregister::key, Unregister::new);
        @Override public Type<Unregister> type() { return TYPE; }
    }

    /** "Start a practice battle against this AI trainer" (an id, or random:DIFFICULTY). */
    public record StartPractice(String trainerId, String gameType, String levelRule) implements CustomPacketPayload {
        public static final Type<StartPractice> TYPE = new Type<>(id("start_practice"));
        public static final StreamCodec<ByteBuf, StartPractice> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(64), StartPractice::trainerId,
                ByteBufCodecs.stringUtf8(32), StartPractice::gameType,
                ByteBufCodecs.stringUtf8(32), StartPractice::levelRule, StartPractice::new);
        @Override public Type<StartPractice> type() { return TYPE; }
    }

    /** "Stop my practice battle and send me home." */
    public record LeavePractice(boolean confirm) implements CustomPacketPayload {
        public static final Type<LeavePractice> TYPE = new Type<>(id("leave_practice"));
        public static final StreamCodec<ByteBuf, LeavePractice> CODEC =
                StreamCodec.composite(ByteBufCodecs.BOOL, LeavePractice::confirm, LeavePractice::new);
        @Override public Type<LeavePractice> type() { return TYPE; }
    }

    /** Server → client: a practice battle started (trainer name) or is over (empty). */
    public record PracticeStatus(String trainer) implements CustomPacketPayload {
        public static final Type<PracticeStatus> TYPE = new Type<>(id("practice_status"));
        public static final StreamCodec<ByteBuf, PracticeStatus> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(128), PracticeStatus::trainer, PracticeStatus::new);
        @Override public Type<PracticeStatus> type() { return TYPE; }
    }

    public record RosterEntry(String json) implements CustomPacketPayload {
        public static final Type<RosterEntry> TYPE = new Type<>(id("roster_entry"));
        public static final StreamCodec<ByteBuf, RosterEntry> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_C2S_JSON), RosterEntry::json, RosterEntry::new);
        @Override public Type<RosterEntry> type() { return TYPE; }
    }

    public record RosterDone(int count) implements CustomPacketPayload {
        public static final Type<RosterDone> TYPE = new Type<>(id("roster_done"));
        public static final StreamCodec<ByteBuf, RosterDone> CODEC =
                StreamCodec.composite(ByteBufCodecs.VAR_INT, RosterDone::count, RosterDone::new);
        @Override public Type<RosterDone> type() { return TYPE; }
    }

    public record MatchNonce(UUID matchId, String nonce) implements CustomPacketPayload {
        public static final Type<MatchNonce> TYPE = new Type<>(id("match_nonce"));
        public static final StreamCodec<ByteBuf, MatchNonce> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, MatchNonce::matchId, ByteBufCodecs.stringUtf8(256), MatchNonce::nonce,
                MatchNonce::new);
        @Override public Type<MatchNonce> type() { return TYPE; }
    }

    /**
     * "Start the backend match {@code matchId} against {@code opponent} here." The match only starts once
     * both players have sent the same id naming each other, so neither the host nor anyone else can
     * start a ranked match for a player who did not agree to it.
     */
    public record StartOnlineMatch(UUID matchId, UUID opponent, String format, boolean ranked) implements CustomPacketPayload {
        public static final Type<StartOnlineMatch> TYPE = new Type<>(id("start_online_match"));
        public static final StreamCodec<ByteBuf, StartOnlineMatch> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, StartOnlineMatch::matchId, UUIDUtil.STREAM_CODEC, StartOnlineMatch::opponent,
                ByteBufCodecs.stringUtf8(64), StartOnlineMatch::format, ByteBufCodecs.BOOL, StartOnlineMatch::ranked,
                StartOnlineMatch::new);
        @Override public Type<StartOnlineMatch> type() { return TYPE; }
    }

    /** The optional battle-relevant mods this client has (comma separated mod ids), sent on join. */
    public record ClientHello(String mods) implements CustomPacketPayload {
        public static final Type<ClientHello> TYPE = new Type<>(id("client_hello"));
        public static final StreamCodec<ByteBuf, ClientHello> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(1024), ClientHello::mods, ClientHello::new);
        @Override public Type<ClientHello> type() { return TYPE; }
    }

    // ---- online play with nothing hosted (Find Match, friends), from any world or server ----
    //
    // The matchmaker runs on the logical server the player is on (their own single-player world, a LAN
    // host, or a dedicated server). The account's private key never leaves the player's computer: the
    // server asks the client to sign, and the client signs only Battle Nexus texts (LocalIdentity.signable).

    /** Client → server: this account's Mojang certificate and friends list ({"cert":…, "name":…, "friends":[…]}). */
    public record P2PHello(String json) implements CustomPacketPayload {
        public static final Type<P2PHello> TYPE = new Type<>(id("p2p_hello"));
        public static final StreamCodec<ByteBuf, P2PHello> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_C2S_JSON), P2PHello::json, P2PHello::new);
        @Override public Type<P2PHello> type() { return TYPE; }
    }

    /** Client → server: a button ({"a":"find"|"stop"|"invite"|…}) or one stored receipt ({"a":"receipt",…}). */
    public record P2PAction(String json) implements CustomPacketPayload {
        public static final Type<P2PAction> TYPE = new Type<>(id("p2p_action"));
        public static final StreamCodec<ByteBuf, P2PAction> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_C2S_JSON), P2PAction::json, P2PAction::new);
        @Override public Type<P2PAction> type() { return TYPE; }
    }

    /** Server → client: "sign these bytes with your account key". */
    public record P2PSignRequest(int requestId, byte[] data) implements CustomPacketPayload {
        public static final Type<P2PSignRequest> TYPE = new Type<>(id("p2p_sign_request"));
        public static final StreamCodec<ByteBuf, P2PSignRequest> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, P2PSignRequest::requestId, ByteBufCodecs.byteArray(MAX_C2S_JSON), P2PSignRequest::data, P2PSignRequest::new);
        @Override public Type<P2PSignRequest> type() { return TYPE; }
    }

    /** Client → server: the signature, or why not (empty signature). */
    public record P2PSignature(int requestId, byte[] signature, String error) implements CustomPacketPayload {
        public static final Type<P2PSignature> TYPE = new Type<>(id("p2p_signature"));
        public static final StreamCodec<ByteBuf, P2PSignature> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, P2PSignature::requestId, ByteBufCodecs.byteArray(4096), P2PSignature::signature,
                ByteBufCodecs.stringUtf8(512), P2PSignature::error, P2PSignature::new);
        @Override public Type<P2PSignature> type() { return TYPE; }
    }

    /** Server → client: what the screen shows (matchmaking, friends, results). */
    public record P2PState(String json) implements CustomPacketPayload {
        public static final Type<P2PState> TYPE = new Type<>(id("p2p_state"));
        public static final StreamCodec<ByteBuf, P2PState> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_S2C_JSON), P2PState::json, P2PState::new);
        @Override public Type<P2PState> type() { return TYPE; }
    }

    /** Server → client: a receipt both players signed, for the player's own copy. */
    public record P2PReceipt(String json) implements CustomPacketPayload {
        public static final Type<P2PReceipt> TYPE = new Type<>(id("p2p_receipt"));
        public static final StreamCodec<ByteBuf, P2PReceipt> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_S2C_JSON), P2PReceipt::json, P2PReceipt::new);
        @Override public Type<P2PReceipt> type() { return TYPE; }
    }

    // ---- registering from the party and PC boxes, on the Team tab ----

    /** Client → server: "show me page {@code page}" (0 = party, 1… = PC boxes). */
    public record RequestPcPage(int page) implements CustomPacketPayload {
        public static final Type<RequestPcPage> TYPE = new Type<>(id("request_pc_page"));
        public static final StreamCodec<ByteBuf, RequestPcPage> CODEC =
                StreamCodec.composite(ByteBufCodecs.VAR_INT, RequestPcPage::page, RequestPcPage::new);
        @Override public Type<RequestPcPage> type() { return TYPE; }
    }

    /** Server → client: one page ({page, pages, title, slots:[{slot, species, aspects, name, level, shiny, registered}]}). */
    /** Team tab edits: {"op":"get"}, {"op":"set","team":i,"keys":[...]}, {"op":"use","team":i}. */
    public record TeamEdit(String json) implements CustomPacketPayload {
        public static final Type<TeamEdit> TYPE = new Type<>(id("team_edit"));
        public static final StreamCodec<ByteBuf, TeamEdit> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(8192), TeamEdit::json, TeamEdit::new);
        @Override public Type<TeamEdit> type() { return TYPE; }
    }

    /** The player's teams: {"active":i,"teams":[[keys]...]}. */
    /** Server → client: the stadium show starts (JSON: mode, cx/cy/cz slot centre, side, seed). */
    public record StadiumStart(String json) implements CustomPacketPayload {
        public static final Type<StadiumStart> TYPE = new Type<>(id("stadium_start"));
        public static final StreamCodec<ByteBuf, StadiumStart> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(4096), StadiumStart::json, StadiumStart::new);
        @Override public Type<StadiumStart> type() { return TYPE; }
    }

    /** Client → server: which stadium show this player wants (FULL, ENTRANCE or OFF). */
    public record StadiumPrefs(String mode) implements CustomPacketPayload {
        public static final Type<StadiumPrefs> TYPE = new Type<>(id("stadium_prefs"));
        public static final StreamCodec<ByteBuf, StadiumPrefs> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(32), StadiumPrefs::mode, StadiumPrefs::new);
        @Override public Type<StadiumPrefs> type() { return TYPE; }
    }

    /** Client → server: "arrived" (reached the battle spot on the walk-out) or "skip" (skip the show). */
    public record StadiumSignal(String kind) implements CustomPacketPayload {
        public static final Type<StadiumSignal> TYPE = new Type<>(id("stadium_signal"));
        public static final StreamCodec<ByteBuf, StadiumSignal> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(32), StadiumSignal::kind, StadiumSignal::new);
        @Override public Type<StadiumSignal> type() { return TYPE; }
    }

    /**
     * Server → client: play the VS intro. JSON: me {name, partner}, them {name, partner, entity (stand-in id)},
     * title (format). Partners are {@link com.battlenexus.fabric.lockstep.Partners} JSON or "".
     */
    public record BattleIntro(String json) implements CustomPacketPayload {
        public static final Type<BattleIntro> TYPE = new Type<>(id("battle_intro"));
        public static final StreamCodec<ByteBuf, BattleIntro> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_S2C_JSON), BattleIntro::json, BattleIntro::new);
        @Override public Type<BattleIntro> type() { return TYPE; }
    }

    /**
     * Server → client: team preview before an online battle. JSON: {phase: "pick"|"wait"|"close", seconds,
     * pick (how many to bring), format, theirName, mine:[{species, aspects, name, level, shiny, gender, item, moves:[...]}],
     * theirs:[{species, aspects, level, shiny, gender}]} (theirs never carries items or moves).
     */
    public record TeamPreview(String json) implements CustomPacketPayload {
        public static final Type<TeamPreview> TYPE = new Type<>(id("team_preview"));
        public static final StreamCodec<ByteBuf, TeamPreview> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_S2C_JSON), TeamPreview::json, TeamPreview::new);
        @Override public Type<TeamPreview> type() { return TYPE; }
    }

    /** Client → server: the team preview pick, team slots in battle order ("2,0,1,3"). */
    public record TeamPreviewPick(String order) implements CustomPacketPayload {
        public static final Type<TeamPreviewPick> TYPE = new Type<>(id("team_preview_pick"));
        public static final StreamCodec<ByteBuf, TeamPreviewPick> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(64), TeamPreviewPick::order, TeamPreviewPick::new);
        @Override public Type<TeamPreviewPick> type() { return TYPE; }
    }

    public record TeamState(String json) implements CustomPacketPayload {
        public static final Type<TeamState> TYPE = new Type<>(id("team_state"));
        public static final StreamCodec<ByteBuf, TeamState> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_S2C_JSON), TeamState::json, TeamState::new);
        @Override public Type<TeamState> type() { return TYPE; }
    }

    public record PcPage(String json) implements CustomPacketPayload {
        public static final Type<PcPage> TYPE = new Type<>(id("pc_page"));
        public static final StreamCodec<ByteBuf, PcPage> CODEC =
                StreamCodec.composite(ByteBufCodecs.stringUtf8(MAX_S2C_JSON), PcPage::json, PcPage::new);
        @Override public Type<PcPage> type() { return TYPE; }
    }

    /** Client → server: "register the Pokémon in this slot of this page". */
    public record RegisterPc(int page, int slot) implements CustomPacketPayload {
        public static final Type<RegisterPc> TYPE = new Type<>(id("register_pc"));
        public static final StreamCodec<ByteBuf, RegisterPc> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, RegisterPc::page, ByteBufCodecs.VAR_INT, RegisterPc::slot, RegisterPc::new);
        @Override public Type<RegisterPc> type() { return TYPE; }
    }

    /** Called from the common initializer: both sides must know every packet type. */
    public static void register() {
        PayloadTypeRegistry.playS2C().register(TeamPreview.TYPE, TeamPreview.CODEC);
        PayloadTypeRegistry.playC2S().register(TeamPreviewPick.TYPE, TeamPreviewPick.CODEC);
        PayloadTypeRegistry.playC2S().register(RequestPcPage.TYPE, RequestPcPage.CODEC);
        PayloadTypeRegistry.playS2C().register(PcPage.TYPE, PcPage.CODEC);
        PayloadTypeRegistry.playC2S().register(TeamEdit.TYPE, TeamEdit.CODEC);
        PayloadTypeRegistry.playS2C().register(TeamState.TYPE, TeamState.CODEC);
        PayloadTypeRegistry.playS2C().register(BattleIntro.TYPE, BattleIntro.CODEC);
        PayloadTypeRegistry.playS2C().register(StadiumStart.TYPE, StadiumStart.CODEC);
        PayloadTypeRegistry.playC2S().register(StadiumPrefs.TYPE, StadiumPrefs.CODEC);
        PayloadTypeRegistry.playC2S().register(StadiumSignal.TYPE, StadiumSignal.CODEC);
        PayloadTypeRegistry.playC2S().register(RegisterPc.TYPE, RegisterPc.CODEC);
        PayloadTypeRegistry.playC2S().register(P2PHello.TYPE, P2PHello.CODEC);
        PayloadTypeRegistry.playC2S().register(P2PAction.TYPE, P2PAction.CODEC);
        PayloadTypeRegistry.playC2S().register(P2PSignature.TYPE, P2PSignature.CODEC);
        PayloadTypeRegistry.playS2C().register(P2PSignRequest.TYPE, P2PSignRequest.CODEC);
        PayloadTypeRegistry.playS2C().register(P2PState.TYPE, P2PState.CODEC);
        PayloadTypeRegistry.playS2C().register(P2PReceipt.TYPE, P2PReceipt.CODEC);
        PayloadTypeRegistry.playS2C().register(RequestRoster.TYPE, RequestRoster.CODEC);
        PayloadTypeRegistry.playS2C().register(StoreRegistration.TYPE, StoreRegistration.CODEC);
        PayloadTypeRegistry.playS2C().register(RemoveRegistration.TYPE, RemoveRegistration.CODEC);
        PayloadTypeRegistry.playS2C().register(MatchCommit.TYPE, MatchCommit.CODEC);
        PayloadTypeRegistry.playS2C().register(MatchResult.TYPE, MatchResult.CODEC);
        PayloadTypeRegistry.playC2S().register(RosterEntry.TYPE, RosterEntry.CODEC);
        PayloadTypeRegistry.playC2S().register(RosterDone.TYPE, RosterDone.CODEC);
        PayloadTypeRegistry.playC2S().register(MatchNonce.TYPE, MatchNonce.CODEC);
        PayloadTypeRegistry.playC2S().register(StartOnlineMatch.TYPE, StartOnlineMatch.CODEC);
        PayloadTypeRegistry.playC2S().register(ClientHello.TYPE, ClientHello.CODEC);
        PayloadTypeRegistry.playS2C().register(OpenNexusUi.TYPE, OpenNexusUi.CODEC);
        PayloadTypeRegistry.playS2C().register(OpenTeamPicker.TYPE, OpenTeamPicker.CODEC);
        PayloadTypeRegistry.playS2C().register(TeamResult.TYPE, TeamResult.CODEC);
        PayloadTypeRegistry.playS2C().register(CloseTeamPicker.TYPE, CloseTeamPicker.CODEC);
        PayloadTypeRegistry.playS2C().register(Notice.TYPE, Notice.CODEC);
        PayloadTypeRegistry.playC2S().register(PickTeam.TYPE, PickTeam.CODEC);
        PayloadTypeRegistry.playC2S().register(LeaveMatch.TYPE, LeaveMatch.CODEC);
        PayloadTypeRegistry.playC2S().register(RegisterSlot.TYPE, RegisterSlot.CODEC);
        PayloadTypeRegistry.playC2S().register(Unregister.TYPE, Unregister.CODEC);
        PayloadTypeRegistry.playC2S().register(StartPractice.TYPE, StartPractice.CODEC);
        PayloadTypeRegistry.playC2S().register(LeavePractice.TYPE, LeavePractice.CODEC);
        PayloadTypeRegistry.playS2C().register(PracticeStatus.TYPE, PracticeStatus.CODEC);
    }
}
