package com.battlenexus.fabric.client;

import com.battlenexus.core.api.NexusApi;
import com.battlenexus.core.api.NexusApiClient;
import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.relay.RelayGuestProxy;
import com.battlenexus.core.relay.RelayHost;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.config.NexusConfig;
import com.battlenexus.fabric.net.NexusPayloads;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.HttpUtil;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * The player's connection to the Nexus backend: friends, invites, the ranked queue and result reporting.
 *
 * A battle takes two clicks: one player invites, the other accepts. Everything after that happens by
 * itself: the inviter's world opens to the Nexus relay (online only, nothing on the local network),
 * the invitee's game saves, leaves and joins it through the relay, both games ask the world to start
 * the match, and when it ends the visitor is taken back to their own world.
 *
 * Without a {@code backendUrl} in {@code config/battle_nexus.json} the mod is fully offline and
 * same-world battles ({@code /nexus challenge}) still work.
 */
public final class OnlineClient {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "battle-nexus-online");
        t.setDaemon(true);
        return t;
    });
    private static final int POLL_TICKS = 20 * 3;
    private static final int RETURN_HOME_TICKS = 20 * 6;
    private static final int CLOSE_RELAY_TICKS = 20 * 20;

    public static final List<String> FORMATS = NexusApi.FORMATS;

    private static NexusApiClient api;
    /** The accepted invite or ranked pairing we are about to play (backend challenge JSON). */
    private static volatile JsonObject active;
    private static volatile boolean searching;
    private static volatile String searchingFormat;
    private static final Set<String> announced = new HashSet<>();
    private static volatile int signalSeq;
    /** Polls in a row in which the backend no longer listed our arranged match. */
    private static volatile int missingPolls;
    private static int tick;
    private static volatile boolean polling;
    private static volatile boolean loggingIn;
    /** Host side: our world, carried through the backend's relay. */
    private static volatile RelayHost relayHost;
    private static volatile String hostedFor;
    /** We opened our world (to the relay only); false if the player had opened it to LAN themselves. */
    private static volatile boolean openedOnline;
    /** Guest side: the local port the game connects to, carried to the host through the relay. */
    private static volatile RelayGuestProxy relayProxy;
    private static volatile String joinedFor;
    /** The newest relay invite from the host ("port:token") and the one we last tried. */
    private static volatile String relayInvite;
    private static volatile String joinedToken;
    /** Ticks spent on the "could not connect" screen while trying to reach the host. */
    private static int failedJoinTicks;
    /** The world folder the visitor left, reopened after the match. */
    private static volatile String homeWorld;
    /** The match we asked the current world to start (once per visit). */
    private static String startSentFor;
    private static int returnHomeAt = -1;
    private static int closeRelayAt = -1;
    private static boolean warnedDevAuth;

    // What the Battle Nexus screen shows.
    private static volatile JsonObject friendsView;
    private static volatile JsonObject meView;
    private static volatile JsonObject challengesView;
    private static volatile String status = "";
    private static volatile boolean statusError;
    private static volatile boolean uiOpen;

    private OnlineClient() {}

    public static void init() {
        ClientPlayConnectionEvents.JOIN.register((handler, sender, mc) -> {
            startSentFor = null;
            // Log in by itself as soon as the player is in a world.
            if (NexusConfig.get().online() && (api == null || !api.loggedIn())) ensureLoggedIn(null);
            else sendPresence(mc.getSingleplayerServer() != null ? "singleplayer" : "server");
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> {
            startSentFor = null;
            sendPresence("menu"); // the matchmaker only picks hosts who are in a world of their own
            if (mc.getSingleplayerServer() != null) {
                closeRelayHost(); // leaving the world we hosted
                openedOnline = false;
            }
            RelayGuestProxy p = relayProxy;
            var srv = mc.getCurrentServer();
            if (p != null && srv != null && srv.ip.equals("127.0.0.1:" + p.localPort())) {
                p.close(); // leaving the host's world we reached through the relay
                relayProxy = null;
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            // Development only: dev clients have no real Mojang session, so an opened world would refuse
            // every other dev client. With devOffline (an explicit dev switch) the opened world skips that check.
            IntegratedServer srv = mc.getSingleplayerServer();
            if (srv != null && srv.isPublished() && srv.usesAuthentication() && NexusConfig.get().devOffline()) {
                srv.execute(() -> srv.setUsesAuthentication(false));
                if (!warnedDevAuth) {
                    warnedDevAuth = true;
                    BattleNexusMod.LOG.warn("[Battle Nexus] devOffline=true: the opened world accepts players without Mojang verification (development only)");
                }
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(OnlineClient::clientTick);
    }

    private static void clientTick(Minecraft mc) {
        tick++;
        if (returnHomeAt >= 0 && tick >= returnHomeAt) {
            returnHomeAt = -1;
            returnHome();
        }
        if (closeRelayAt >= 0 && tick >= closeRelayAt) {
            closeRelayAt = -1;
            closeRelayHost();
        }
        autoStart(mc);
        // A visitor who could not reach the host and gets no new invite goes back home after 30 s.
        if (relayProxy != null && mc.player == null && mc.screen instanceof net.minecraft.client.gui.screens.DisconnectedScreen) {
            if (++failedJoinTicks == 20 * 30) {
                failedJoinTicks = 0;
                RelayGuestProxy p = relayProxy;
                relayProxy = null;
                if (p != null) p.close();
                abandon();
                setStatus("Could not reach your opponent's world.", true);
                returnHome();
            }
        } else {
            failedJoinTicks = 0;
        }
        // Keep polling while a match is arranged, even from a menu (e.g. between leaving one world and joining another).
        if (api == null || !api.loggedIn() || (mc.player == null && active == null) || polling) return;
        if (tick % POLL_TICKS != 0) return;
        polling = true;
        IO.execute(() -> {
            try {
                poll();
            } catch (Exception e) {
                BattleNexusMod.LOG.debug("[Battle Nexus] backend poll failed: {}", e.toString());
            } finally {
                polling = false;
            }
        });
    }

    /** Once both players are in the same world, each game asks it to start the arranged match. */
    private static void autoStart(Minecraft mc) {
        JsonObject a = active;
        if (a == null || mc.player == null || mc.getConnection() == null || api == null || !api.loggedIn()) return;
        String id = a.get("id").getAsString();
        if (id.equals(startSentFor)) return;
        if (mc.getConnection().getPlayerInfo(opponent(a)) == null) return;
        if (!ClientPlayNetworking.canSend(NexusPayloads.StartOnlineMatch.TYPE)) return;
        startSentFor = id;
        setStatus("Both of you are here. Starting the match…", false);
        ClientPlayNetworking.send(new NexusPayloads.StartOnlineMatch(matchId(a), opponent(a), a.get("format").getAsString(),
                a.get("ranked").getAsBoolean()));
    }

    // ------------------------------------------------------------------ what the screen reads and calls

    public static boolean configured() { return NexusConfig.get().online(); }
    public static boolean loggedIn() { return api != null && api.loggedIn(); }
    public static String myName() { return loggedIn() ? api.name() : null; }
    public static JsonObject friendsView() { return friendsView; }
    public static JsonObject challengesView() { return challengesView; }
    public static JsonObject active() { return active; }
    public static boolean searching() { return searching; }
    public static String searchingFormat() { return searchingFormat; }
    public static String status() { return status; }
    public static boolean statusError() { return statusError; }
    public static boolean visiting() { return relayProxy != null; }
    /** Our world is open, and only through the relay (we opened it; nothing on the local network). */
    public static boolean hostingOnline() {
        IntegratedServer s = Minecraft.getInstance().getSingleplayerServer();
        return s != null && s.isPublished() && openedOnline;
    }

    public static boolean inOwnWorld() { return Minecraft.getInstance().getSingleplayerServer() != null; }

    /** The backend's view of us: ratings, ranks per format, badges and any no-show cooldown. */
    public static JsonObject meView() { return meView; }

    /** Our rank in a format (backend rank JSON), or null before the first answer. */
    public static JsonObject myRank(String format) {
        JsonObject me = meView;
        if (me == null || !me.has("ranks")) return null;
        JsonObject ranks = me.getAsJsonObject("ranks");
        return ranks.has(format) ? ranks.getAsJsonObject(format) : null;
    }

    private static void sendPresence(String world) {
        if (api == null || !api.loggedIn()) return;
        IO.execute(() -> {
            try {
                api.presence(world);
            } catch (Exception e) {
                BattleNexusMod.LOG.debug("[Battle Nexus] presence failed: {}", e.toString());
            }
        });
    }

    /** The host world timed a player out for not picking a team: tell the backend (only counts if it is us, or both games agree). */
    public static void reportNoPick(UUID matchId, String player) {
        JsonObject a = active;
        if (a == null || !matchId(a).equals(matchId) || api == null || !api.loggedIn()) return;
        String id = a.get("id").getAsString();
        UUID who;
        try {
            who = UUID.fromString(player);
        } catch (IllegalArgumentException e) {
            return;
        }
        if (who.equals(me())) {
            setStatus(a.get("ranked").getAsBoolean() ? "You ran out of time picking a team. In ranked that counts as a missed match."
                    : "You ran out of time picking a team.", true);
        } else {
            setStatus(opponentName(a) + " ran out of time picking a team.", true);
        }
        IO.execute(() -> {
            try {
                api.reportNoPick(id, who);
                meView = api.me();
            } catch (Exception e) {
                BattleNexusMod.LOG.debug("[Battle Nexus] no-pick report failed: {}", e.toString());
            }
        });
    }

    public static void setUiOpen(boolean open) {
        uiOpen = open;
        if (open) refresh();
    }

    public static void setStatus(String text, boolean error) {
        status = text;
        statusError = error;
    }

    /** Fetches friends and invites now (after logging in if needed). */
    public static void refresh() {
        if (!configured()) return;
        background(() -> {
            friendsView = api.friends();
            challengesView = api.challenges();
            meView = api.me();
        });
    }

    public static void invite(UUID friend, String name, String format) {
        if (!inOwnWorld()) {
            setStatus("Open one of your own worlds first: whoever invites hosts the battle.", true);
            return;
        }
        background(() -> {
            api.challenge(friend, NexusApi.parseFormatKey(format));
            setStatus("Invite sent to " + name + " (" + pretty(format) + "). It starts as soon as they accept.", false);
            challengesView = api.challenges();
        });
    }

    public static void accept(String id) {
        background(() -> answer(id, true));
    }

    public static void decline(String id) {
        background(() -> answer(id, false));
    }

    public static void addFriend(String name) {
        background(() -> {
            friendsView = api.friendRequest(name.trim());
            setStatus("Friend request sent to " + name.trim() + ".", false);
        });
    }

    public static void acceptFriend(UUID uuid, String name) {
        background(() -> {
            friendsView = api.friendAccept(uuid);
            setStatus("You and " + name + " are now friends.", false);
        });
    }

    public static void removeFriend(UUID uuid, String name) {
        background(() -> {
            friendsView = api.friendRemove(uuid);
            setStatus("Removed " + name + ".", false);
        });
    }

    public static void findRanked(String format) {
        if (!inOwnWorld()) {
            setStatus("Open one of your own worlds first: you may be the one who hosts.", true);
            return;
        }
        background(() -> queue(format));
    }

    public static void stopSearching() {
        background(() -> {
            api.queueLeave();
            searching = false;
            setStatus("Stopped searching.", false);
        });
    }

    public static void ladder(String format, Consumer<JsonObject> done) {
        background(() -> {
            JsonObject board = api.leaderboard(format, 10);
            Minecraft.getInstance().execute(() -> done.accept(board));
        });
    }

    /** Calls off the arranged match on this side (the backend lets it expire). */
    public static void abandon() {
        JsonObject a = active;
        if (a != null && api != null && api.loggedIn()) {
            String id = a.get("id").getAsString();
            IO.execute(() -> {
                try {
                    api.cancelChallenge(id);
                } catch (Exception e) {
                    BattleNexusMod.LOG.debug("[Battle Nexus] cancel failed: {}", e.toString());
                }
            });
        }
        active = null;
        hostedFor = null;
        joinedFor = null;
        closeRelayHost();
        setStatus("Match called off.", false);
    }

    /** A visitor leaves the host's world and goes back to their own. */
    public static void returnHome() {
        Minecraft mc = Minecraft.getInstance();
        String home = homeWorld;
        homeWorld = null;
        mc.execute(() -> {
            if (mc.level != null && !mc.isLocalServer()) {
                mc.level.disconnect();
                mc.disconnect();
            }
            if (home != null) {
                mc.createWorldOpenFlows().openWorld(home, () -> mc.setScreen(new TitleScreen()));
            } else {
                mc.setScreen(new TitleScreen());
            }
        });
    }

    private static void background(Task task) {
        if (!configured()) {
            setStatus("Online play is off: set \"backendUrl\" to \"default\" in config/battle_nexus.json.", true);
            return;
        }
        IO.execute(() -> {
            try {
                if (api == null || !api.loggedIn()) login();
                task.run();
            } catch (NexusApiClient.ApiError e) {
                setStatus(e.status == 0 ? e.getMessage() : "Backend: " + e.getMessage(), true);
            } catch (Exception e) {
                setStatus("Failed: " + e.getMessage(), true);
            }
        });
    }

    private static void ensureLoggedIn(Runnable then) {
        if (loggingIn) return;
        loggingIn = true;
        IO.execute(() -> {
            try {
                login();
                friendsView = api.friends();
                challengesView = api.challenges();
                meView = api.me();
                if (then != null) then.run();
            } catch (Exception e) {
                setStatus("Could not reach the Nexus backend: " + e.getMessage(), true);
                BattleNexusMod.LOG.warn("[Battle Nexus] login failed: {}", e.toString());
            } finally {
                loggingIn = false;
            }
        });
    }

    // ------------------------------------------------------------------ commands (power users; the screen does all of this)

    public static void registerCommands(CommandDispatcher<FabricClientCommandSource> d) {
        d.register(ClientCommandManager.literal("nexusonline")
                .executes(c -> run(c, OnlineClient::statusCommand))
                .then(ClientCommandManager.literal("login").executes(c -> run(c, OnlineClient::statusCommand, false)))
                .then(ClientCommandManager.literal("friends").executes(c -> run(c, OnlineClient::friendsCommand)))
                .then(ClientCommandManager.literal("friend")
                        .then(ClientCommandManager.literal("add").then(name().executes(c -> run(c, () -> {
                            api.friendRequest(arg(c));
                            say("Friend request sent to " + arg(c) + ".", ChatFormatting.GREEN);
                        }))))
                        .then(ClientCommandManager.literal("accept").then(name().executes(c -> run(c, () -> {
                            api.friendAccept(friendUuid(arg(c), "incoming"));
                            say("You and " + arg(c) + " are now friends.", ChatFormatting.GREEN);
                        }))))
                        .then(ClientCommandManager.literal("remove").then(name().executes(c -> run(c, () -> {
                            api.friendRemove(friendUuid(arg(c), null));
                            say("Removed " + arg(c) + ".", ChatFormatting.GRAY);
                        })))))
                .then(ClientCommandManager.literal("challenge").then(name()
                        .executes(c -> run(c, () -> challengeCommand(arg(c), "singles-50")))
                        .then(ClientCommandManager.argument("format", StringArgumentType.word())
                                .executes(c -> run(c, () -> challengeCommand(arg(c), StringArgumentType.getString(c, "format")))))))
                .then(ClientCommandManager.literal("accept").then(id().executes(c -> run(c, () -> answer(idArg(c), true)))))
                .then(ClientCommandManager.literal("decline").then(id().executes(c -> run(c, () -> answer(idArg(c), false)))))
                .then(ClientCommandManager.literal("queue")
                        .executes(c -> run(c, () -> queue("singles-50")))
                        .then(ClientCommandManager.argument("format", StringArgumentType.word())
                                .executes(c -> run(c, () -> queue(StringArgumentType.getString(c, "format"))))))
                .then(ClientCommandManager.literal("leave").executes(c -> run(c, () -> {
                    api.queueLeave();
                    searching = false;
                    say("Left the ranked queue.", ChatFormatting.GRAY);
                })))
                .then(ClientCommandManager.literal("ui").executes(c -> {
                    Minecraft mc = Minecraft.getInstance();
                    mc.tell(() -> mc.setScreen(new NexusScreen(0)));
                    return 1;
                }))
                .then(ClientCommandManager.literal("home").executes(c -> {
                    returnHome();
                    return 1;
                }))
                .then(ClientCommandManager.literal("ladder")
                        .executes(c -> run(c, () -> ladderCommand("singles-50")))
                        .then(ClientCommandManager.argument("format", StringArgumentType.word())
                                .executes(c -> run(c, () -> ladderCommand(StringArgumentType.getString(c, "format"))))))
                .then(ClientCommandManager.literal("sync").executes(c -> run(c, OnlineClient::uploadAll)))
                .then(ClientCommandManager.literal("tournament")
                        .executes(c -> run(c, OnlineClient::tournaments))
                        .then(ClientCommandManager.literal("show").then(id().executes(c -> run(c, () -> tournament(idArg(c))))))
                        .then(ClientCommandManager.literal("join").then(id().executes(c -> run(c, () -> {
                            api.tournamentJoin(idArg(c));
                            say("Joined tournament " + idArg(c) + ".", ChatFormatting.GREEN);
                        }))))
                        .then(ClientCommandManager.literal("leave").then(id().executes(c -> run(c, () -> {
                            api.tournamentLeave(idArg(c));
                            say("Left tournament " + idArg(c) + ".", ChatFormatting.GRAY);
                        }))))
                        .then(ClientCommandManager.literal("start").then(id().executes(c -> run(c, () -> {
                            api.tournamentStart(idArg(c));
                            say("Tournament started: your first pairings arrive as matches.", ChatFormatting.GREEN);
                            tournament(idArg(c));
                        }))))
                        .then(ClientCommandManager.literal("create")
                                .then(ClientCommandManager.argument("maxPlayers", IntegerArgumentType.integer(2, 64))
                                        .then(ClientCommandManager.argument("format", StringArgumentType.word())
                                                .then(ClientCommandManager.argument("name", StringArgumentType.greedyString())
                                                        .executes(c -> run(c, () -> createTournament(StringArgumentType.getString(c, "name"),
                                                                StringArgumentType.getString(c, "format"), IntegerArgumentType.getInteger(c, "maxPlayers")))))))))
                .then(ClientCommandManager.literal("season")
                        .executes(c -> run(c, OnlineClient::seasons))
                        .then(ClientCommandManager.argument("n", IntegerArgumentType.integer(1))
                                .executes(c -> run(c, () -> season(IntegerArgumentType.getInteger(c, "n")))))));
    }

    private static String idArg(CommandContext<FabricClientCommandSource> c) {
        return StringArgumentType.getString(c, "id");
    }

    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<FabricClientCommandSource, String> name() {
        return ClientCommandManager.argument("player", StringArgumentType.word());
    }

    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<FabricClientCommandSource, String> id() {
        return ClientCommandManager.argument("id", StringArgumentType.word());
    }

    private static String arg(CommandContext<FabricClientCommandSource> c) {
        return StringArgumentType.getString(c, "player");
    }

    @FunctionalInterface
    interface Task { void run() throws Exception; }

    private static int run(CommandContext<FabricClientCommandSource> ctx, Task task) {
        return run(ctx, task, true);
    }

    /** Runs {@code task} off the game thread, logging in first when needed ({@code reuseSession}) or always (an explicit login). */
    private static int run(CommandContext<FabricClientCommandSource> ctx, Task task, boolean reuseSession) {
        if (!configured()) {
            say("Online features are off: set \"backendUrl\" to \"default\" in config/battle_nexus.json. Same-world battles work without it (/nexus challenge).",
                    ChatFormatting.YELLOW);
            return 0;
        }
        IO.execute(() -> {
            try {
                if (!reuseSession || api == null || !api.loggedIn()) login();
                task.run();
            } catch (NexusApiClient.ApiError e) {
                say(e.status == 0 ? e.getMessage() : "Backend said: " + e.getMessage(), ChatFormatting.RED);
            } catch (Exception e) {
                say("Failed: " + e.getMessage(), ChatFormatting.RED);
            }
        });
        return 1;
    }

    // ------------------------------------------------------------------ login

    private static synchronized void login() throws Exception {
        NexusConfig cfg = NexusConfig.get();
        if (api == null || !api.baseUrl().equals(cfg.backendUrl().replaceAll("/$", ""))) api = new NexusApiClient(cfg.backendUrl());
        if (api.loggedIn()) return;
        Minecraft mc = Minecraft.getInstance();
        var user = mc.getUser();
        api.login(user.getName(), serverId -> {
            try {
                // Same proof a Minecraft server asks for: Mojang confirms we own this account; the token never leaves the game.
                mc.getMinecraftSessionService().joinServer(user.getProfileId(), user.getAccessToken(), serverId);
            } catch (Exception e) {
                if (!cfg.devOffline()) throw e;
                BattleNexusMod.LOG.warn("[Battle Nexus] Mojang session check failed ({}); continuing because devOffline=true", e.toString());
            }
        });
        BattleNexusMod.LOG.info("[Battle Nexus] logged in to the Nexus backend as {}", api.name());
        setStatus("Online as " + api.name() + ".", false);
        try {
            api.presence(currentWorld());
            if (cfg.uploadRegistrations()) {
                // Keep the backend copy in step with this computer (friends see your roster from it).
                for (Registration r : NexusServices.localBackend().registrations(api.uuid())) api.putRegistration(r);
            }
        } catch (Exception e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] post-login sync failed: {}", e.toString());
        }
    }

    private static String currentWorld() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() != null) return "singleplayer";
        return mc.getCurrentServer() != null ? "server" : "menu";
    }

    // ------------------------------------------------------------------ actions

    private static void statusCommand() throws Exception {
        JsonObject me = api.me();
        say("Online as " + me.get("name").getAsString() + " · backend " + api.baseUrl(), ChatFormatting.AQUA);
        JsonObject ratings = me.getAsJsonObject("ratings");
        if (ratings == null || ratings.entrySet().isEmpty()) {
            say(" No ranked games yet.", ChatFormatting.GRAY);
        } else {
            ratings.entrySet().forEach(e -> {
                JsonObject r = e.getValue().getAsJsonObject();
                say(" " + e.getKey() + ": " + Math.round(r.get("rating").getAsDouble()) + " ±" + Math.round(2 * r.get("deviation").getAsDouble())
                        + " (" + r.get("games").getAsInt() + " games)", ChatFormatting.WHITE);
            });
        }
        JsonObject a = active;
        if (a != null) say(" Next match: " + describe(a), ChatFormatting.GOLD);
        else if (searching) say(" Searching the ranked queue…", ChatFormatting.GOLD);
    }

    private static void friendsCommand() throws Exception {
        JsonObject f = api.friends();
        friendsView = f;
        JsonArray list = f.getAsJsonArray("friends");
        say("Friends (" + list.size() + "):", ChatFormatting.AQUA);
        for (JsonElement e : list) {
            JsonObject o = e.getAsJsonObject();
            boolean on = o.get("online").getAsBoolean();
            MutableComponent line = Component.literal(" " + o.get("name").getAsString() + (on ? " · online " : " · offline "))
                    .withStyle(on ? ChatFormatting.GREEN : ChatFormatting.GRAY);
            line.append(button("[Invite]", ChatFormatting.GOLD, "/nexusonline challenge " + o.get("name").getAsString(), "Singles, level 50"));
            show(line);
        }
        for (JsonElement e : f.getAsJsonArray("incoming")) {
            String n = e.getAsJsonObject().get("name").getAsString();
            show(Component.literal(" " + n + " wants to be friends ").withStyle(ChatFormatting.YELLOW)
                    .append(button("[Accept]", ChatFormatting.GREEN, "/nexusonline friend accept " + n, "Become friends"))
                    .append(Component.literal(" "))
                    .append(button("[Decline]", ChatFormatting.RED, "/nexusonline friend remove " + n, "Decline")));
        }
        for (JsonElement e : f.getAsJsonArray("outgoing")) {
            say(" Waiting for " + e.getAsJsonObject().get("name").getAsString() + " to accept", ChatFormatting.GRAY);
        }
    }

    private static UUID friendUuid(String name, String list) throws Exception {
        JsonObject f = api.friends();
        for (String key : list == null ? List.of("friends", "incoming", "outgoing") : List.of(list)) {
            for (JsonElement e : f.getAsJsonArray(key)) {
                JsonObject o = e.getAsJsonObject();
                if (o.get("name").getAsString().equalsIgnoreCase(name)) return UUID.fromString(o.get("uuid").getAsString());
            }
        }
        throw new IllegalArgumentException(name + " is not in your " + (list == null ? "friends list" : list + " requests"));
    }

    private static void challengeCommand(String name, String format) throws Exception {
        if (!inOwnWorld()) throw new IllegalStateException("open one of your own worlds first: whoever invites hosts the battle");
        api.challenge(friendUuid(name, "friends"), NexusApi.parseFormatKey(format));
        say("Invite sent to " + name + " (" + pretty(format) + "). It starts by itself once they accept.", ChatFormatting.GREEN);
    }

    private static void answer(String id, boolean accept) throws Exception {
        api.answerChallenge(id, accept);
        challengesView = api.challenges();
        if (!accept) {
            setStatus("Invite declined.", false);
            return;
        }
        for (JsonElement e : challengesView.getAsJsonArray("active")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("id").getAsString().equals(id) && announced.add("act:" + id)) setActive(o);
        }
    }

    private static void queue(String format) throws Exception {
        NexusApi.parseFormatKey(format);
        JsonObject s = api.queueJoin(format, inOwnWorld()); // 409 with the wait while a no-show cooldown runs
        searching = true;
        searchingFormat = format;
        setStatus("Searching for a " + pretty(format) + " ranked opponent…", false);
        handleQueue(s);
    }

    private static void ladderCommand(String format) throws Exception {
        JsonObject board = api.leaderboard(format, 10);
        say("Top players, " + format + " (ranked by rating − 2×deviation):", ChatFormatting.AQUA);
        int i = 1;
        for (JsonElement e : board.getAsJsonArray("entries")) {
            JsonObject o = e.getAsJsonObject();
            say(" " + i++ + ". " + o.get("name").getAsString() + " " + Math.round(o.get("rating").getAsDouble())
                    + " ±" + Math.round(2 * o.get("deviation").getAsDouble()) + " (" + o.get("games").getAsInt() + " games)", ChatFormatting.WHITE);
        }
        if (i == 1) say(" Nobody has played yet.", ChatFormatting.GRAY);
    }

    // ------------------------------------------------------------------ relay: hosting and visiting, both automatic

    /** Host: opens this world to the opponent through the backend's relay (online only, never on the local network). */
    private static void ensureHosting(JsonObject a) throws Exception {
        String id = a.get("id").getAsString();
        RelayHost h = relayHost;
        if (id.equals(hostedFor) && h != null && h.running()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() == null) {
            setStatus("You host this match: open one of your own worlds and it continues by itself.", true);
            return;
        }
        int port;
        try {
            port = mc.submit(() -> {
                IntegratedServer srv = mc.getSingleplayerServer();
                if (srv == null) throw new IllegalStateException("your world closed");
                try {
                    if (!srv.isPublished()) openedOnline = true;
                    int p = ((OnlineHosting) srv).battleNexus$openOnline(HttpUtil.getAvailablePort());
                    mc.updateTitle();
                    return p;
                } catch (java.io.IOException e) {
                    openedOnline = false;
                    throw new java.io.UncheckedIOException(e);
                }
            }).get();
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException("could not open your world: " + (e.getCause() != null ? e.getCause().getMessage() : e.getMessage()));
        }
        JsonObject open = api.relayOpen(id);
        int relayPort = open.get("port").getAsInt();
        String token = open.get("token").getAsString();
        closeRelayHost();
        relayHost = new RelayHost(api.relayHost(), relayPort, token, port,
                m -> BattleNexusMod.LOG.warn("[Battle Nexus] relay (host): {}", m));
        hostedFor = id;
        api.signal(id, "relay:" + relayPort + ":" + token);
        setStatus(opponentName(a) + " is on the way to your world…", false);
    }

    /** Guest: saves and leaves the current world, then joins the host's world through the relay. */
    private static void joinViaRelay(JsonObject a, String invite) throws Exception {
        int sep = invite.indexOf(':');
        int relayPort = Integer.parseInt(invite.substring(0, sep));
        String token = invite.substring(sep + 1);
        RelayGuestProxy old = relayProxy;
        if (old != null) old.close();
        RelayGuestProxy proxy = new RelayGuestProxy(api.relayHost(), relayPort, token,
                m -> setStatus("Relay: " + m, true));
        relayProxy = proxy;
        joinedFor = a.get("id").getAsString();
        int port = proxy.localPort();
        String name = opponentName(a);
        setStatus("Joining " + name + "'s world…", false);
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            IntegratedServer own = mc.getSingleplayerServer();
            if (own != null) {
                homeWorld = own.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString();
            }
            boolean local = mc.isLocalServer();
            if (mc.level != null) {
                mc.level.disconnect();
                if (local) mc.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                else mc.disconnect();
            }
            ConnectScreen.startConnecting(new TitleScreen(), mc, new ServerAddress("127.0.0.1", port),
                    new ServerData(name + "'s world (Battle Nexus)", "127.0.0.1:" + port, ServerData.Type.OTHER), false, null);
        });
    }

    private static void closeRelayHost() {
        RelayHost h = relayHost;
        if (h != null) h.close();
        relayHost = null;
        hostedFor = null;
    }

    // ------------------------------------------------------------------ tournaments & seasons

    private static void tournaments() throws Exception {
        JsonArray list = api.tournaments().getAsJsonArray("tournaments");
        say("Tournaments (" + list.size() + "):", ChatFormatting.AQUA);
        for (JsonElement e : list) {
            JsonObject t = e.getAsJsonObject();
            String id = t.get("id").getAsString();
            MutableComponent line = Component.literal(" " + t.get("name").getAsString() + " · " + t.get("format").getAsString() + " · "
                    + t.get("players").getAsInt() + "/" + t.get("maxPlayers").getAsInt() + " · " + t.get("state").getAsString() + " ")
                    .withStyle(ChatFormatting.WHITE);
            line.append(button("[Show]", ChatFormatting.AQUA, "/nexusonline tournament show " + id, "Players and bracket"));
            if ("OPEN".equals(t.get("state").getAsString())) {
                line.append(Component.literal(" ")).append(button("[Join]", ChatFormatting.GREEN, "/nexusonline tournament join " + id, "Enter this tournament"));
            }
            show(line);
        }
        if (list.isEmpty()) say(" None yet. /nexusonline tournament create <maxPlayers> <format> <name>", ChatFormatting.GRAY);
    }

    private static void tournament(String id) throws Exception {
        JsonObject t = api.tournament(id);
        say(t.get("name").getAsString() + " (" + t.get("format").getAsString() + ", " + t.get("state").getAsString() + ", id " + id + ")", ChatFormatting.AQUA);
        StringBuilder players = new StringBuilder();
        for (JsonElement p : t.getAsJsonArray("players")) {
            if (players.length() > 0) players.append(", ");
            players.append(p.getAsJsonObject().get("name").getAsString());
        }
        say(" Players: " + (players.length() == 0 ? "none yet" : players), ChatFormatting.WHITE);
        if (t.has("bracket")) {
            JsonArray rounds = t.getAsJsonArray("bracket");
            for (int r = 0; r < rounds.size(); r++) {
                StringBuilder sb = new StringBuilder(" Round " + (r + 1) + ": ");
                boolean first = true;
                for (JsonElement m : rounds.get(r).getAsJsonArray()) {
                    JsonObject mj = m.getAsJsonObject();
                    if (!first) sb.append(" | ");
                    first = false;
                    String pa = str(mj, "a"), pb = str(mj, "b");
                    sb.append(mj.get("bye").getAsBoolean() ? (pa != null ? pa : pb) + " (bye)" : (pa == null ? "?" : pa) + " vs " + (pb == null ? "?" : pb));
                    String w = str(mj, "winner");
                    if (w != null && !mj.get("bye").getAsBoolean()) sb.append(" → ").append(w);
                }
                say(sb.toString(), ChatFormatting.GRAY);
            }
        }
        if (t.has("champion")) {
            String champ = t.get("champion").getAsString();
            for (JsonElement p : t.getAsJsonArray("players")) {
                if (p.getAsJsonObject().get("uuid").getAsString().equals(champ)) champ = p.getAsJsonObject().get("name").getAsString();
            }
            say(" Champion: " + champ, ChatFormatting.GOLD);
        }
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }

    private static void createTournament(String name, String format, int max) throws Exception {
        NexusApi.parseFormatKey(format);
        JsonObject t = api.tournamentCreate(name, format, max);
        String id = t.has("id") ? t.get("id").getAsString() : "?";
        api.tournamentJoin(id);
        show(Component.literal("[Battle Nexus] Created and joined \"" + name + "\" (id " + id + "). Friends join with /nexusonline tournament join "
                + id + "; you start it with ").withStyle(ChatFormatting.GREEN)
                .append(button("[Start]", ChatFormatting.GOLD, "/nexusonline tournament start " + id, "Seeds players by rating and arranges round 1")));
    }

    private static void seasons() throws Exception {
        JsonObject s = api.seasons();
        say("Current season: " + s.get("current").getAsInt(), ChatFormatting.AQUA);
        JsonArray past = s.getAsJsonArray("past");
        if (past.isEmpty()) say(" No past seasons yet.", ChatFormatting.GRAY);
        for (JsonElement e : past) {
            int n = e.getAsInt();
            show(Component.literal(" Season " + n + " ").withStyle(ChatFormatting.WHITE)
                    .append(button("[Final standings]", ChatFormatting.AQUA, "/nexusonline season " + n, "Top players when it ended")));
        }
    }

    private static void season(int n) throws Exception {
        JsonObject s = api.season(n);
        say("Season " + n + " final standings:", ChatFormatting.AQUA);
        JsonObject ladders = s.getAsJsonObject("ladders");
        for (var e : ladders.entrySet()) {
            say(" " + e.getKey() + ":", ChatFormatting.GOLD);
            int i = 1;
            for (JsonElement p : e.getValue().getAsJsonArray()) {
                if (i > 5) break;
                JsonObject o = p.getAsJsonObject();
                say("  " + i++ + ". " + o.get("name").getAsString() + " " + Math.round(o.get("rating").getAsDouble()) + " (" + o.get("games").getAsInt() + " games)",
                        ChatFormatting.WHITE);
            }
        }
    }

    private static void uploadAll() throws Exception {
        UUID me = api.uuid();
        int n = 0;
        for (Registration r : NexusServices.localBackend().registrations(me)) {
            api.putRegistration(r);
            n++;
        }
        say("Uploaded " + n + " registration(s) to the backend.", ChatFormatting.GREEN);
    }

    // ------------------------------------------------------------------ hooks from BattleNexusClient

    /** A registration was stored on this computer: keep the backend copy in step. */
    public static void onRegistrationStored(Registration r) {
        if (!configured() || !NexusConfig.get().uploadRegistrations() || api == null || !api.loggedIn()) return;
        IO.execute(() -> {
            try {
                api.putRegistration(r);
            } catch (Exception e) {
                BattleNexusMod.LOG.warn("[Battle Nexus] could not upload registration {}: {}", r.key(), e.toString());
            }
        });
    }

    /** Any match we took part in ended (whatever the seed check said): wind down the visit. */
    public static void afterMatch(UUID matchId) {
        JsonObject a = active;
        if (a != null && matchId(a).equals(matchId)) {
            active = null;
            joinedFor = null;
        }
        Minecraft.getInstance().execute(() -> {
            if (relayProxy != null) {
                setStatus("Match over. Taking you back to your world…", false);
                returnHomeAt = tick + RETURN_HOME_TICKS;
            } else if (relayHost != null) {
                setStatus("Match over.", false);
                closeRelayAt = tick + CLOSE_RELAY_TICKS;
            }
        });
    }

    /** A match we played finished and the seed check passed: report it from our side. */
    public static void onMatchFinished(MatchRecord r) {
        if (!configured() || api == null || !api.loggedIn()) return;
        IO.execute(() -> {
            try {
                JsonObject res = api.report(r);
                String st = res.get("status").getAsString();
                if ("CONFIRMED".equals(st)) {
                    JsonObject before = r.rules() == null ? null : myRank(NexusApi.formatKey(r.rules()));
                    meView = api.me();
                    JsonObject after = myRank(NexusApi.formatKey(r.rules()));
                    if (after != null && before != null && !after.get("label").getAsString().replaceAll(" \\d+$", "")
                            .equals(before.get("label").getAsString().replaceAll(" \\d+$", ""))) {
                        say("New rank: " + after.get("label").getAsString() + " (" + pretty(NexusApi.formatKey(r.rules())) + ")", ChatFormatting.GOLD);
                    }
                }
                switch (st) {
                    case "CONFIRMED" -> say("Result confirmed by the backend.", ChatFormatting.GREEN);
                    case "PENDING" -> say("Result reported; waiting for your opponent's report.", ChatFormatting.GRAY);
                    default -> say("Result DISPUTED: " + (res.has("reason") ? res.get("reason").getAsString() : "reports differ"), ChatFormatting.RED);
                }
            } catch (Exception e) {
                say("Could not report the result: " + e.getMessage(), ChatFormatting.RED);
            }
        });
    }

    // ------------------------------------------------------------------ polling

    private static void poll() throws Exception {
        JsonObject ch = api.challenges();
        challengesView = ch;
        if (uiOpen) friendsView = api.friends();
        for (JsonElement e : ch.getAsJsonArray("incoming")) {
            JsonObject o = e.getAsJsonObject();
            String id = o.get("id").getAsString();
            if (announced.add("in:" + id)) announceInvite(o, id);
        }
        for (JsonElement e : ch.getAsJsonArray("active")) {
            JsonObject o = e.getAsJsonObject();
            if (announced.add("act:" + o.get("id").getAsString())) setActive(o);
        }
        if (searching) handleQueue(api.queueStatus());

        JsonObject a = active;
        if (a == null) return;
        String id = a.get("id").getAsString();
        // The opponent called it off (or it expired): the backend no longer lists it. Two polls in a row, so one odd answer cannot end it.
        boolean listed = false;
        for (JsonElement e : ch.getAsJsonArray("active")) listed |= e.getAsJsonObject().get("id").getAsString().equals(id);
        if (!listed && ++missingPolls >= 2) {
            calledOff(a);
            return;
        }
        if (listed) missingPolls = 0;
        if (a.get("youHost").getAsBoolean()) ensureHosting(a);
        JsonObject sig = api.signals(id, signalSeq);
        String latestInvite = null;
        for (JsonElement e : sig.getAsJsonArray("messages")) {
            JsonObject m = e.getAsJsonObject();
            signalSeq = Math.max(signalSeq, m.get("seq").getAsInt());
            String payload = m.get("payload").getAsString();
            if (payload.startsWith("relay:")) latestInvite = payload.substring(6); // only the newest token is valid
        }
        if (latestInvite != null) relayInvite = latestInvite;
        String invite = relayInvite;
        // Join on a token we have not tried yet, or retry when a new one comes after a failed attempt.
        if (invite != null && !a.get("youHost").getAsBoolean() && !invite.equals(joinedToken) && !connectedToHost()) {
            joinedToken = invite;
            joinViaRelay(a, invite);
        }
    }

    /** The other player called the match off: stop hosting, or go home if we were visiting. */
    private static void calledOff(JsonObject a) {
        if (active != a) return;
        String name = opponentName(a);
        active = null;
        missingPolls = 0;
        joinedFor = null;
        boolean wasVisiting = relayProxy != null;
        // A ranked match the backend ended for a no-show: if we got the cooldown, it was us.
        String why = name + " called the match off.";
        if (a.get("ranked").getAsBoolean()) {
            try {
                JsonObject me = api.me();
                meView = me;
                if (me.has("cooldownUntil")) {
                    long secs = java.time.Duration.between(java.time.Instant.now(), java.time.Instant.parse(me.get("cooldownUntil").getAsString())).toSeconds();
                    why = "The ranked match ended: you didn't make it in time. You can search again in " + Math.max(1, (secs + 59) / 60) + " min.";
                } else {
                    why = "The ranked match ended: " + name + " didn't make it in time. No rating change for you.";
                }
            } catch (Exception ignored) {
                // keep the plain message
            }
        }
        String message = why;
        Minecraft.getInstance().execute(() -> {
            closeRelayHost();
            if (wasVisiting) {
                setStatus(message + " Taking you back to your world…", true);
                returnHomeAt = tick + RETURN_HOME_TICKS;
            } else {
                setStatus(message, true);
            }
        });
        say(message, ChatFormatting.YELLOW);
    }

    /** True while we are in the host's world through the relay proxy. */
    private static boolean connectedToHost() {
        Minecraft mc = Minecraft.getInstance();
        RelayGuestProxy p = relayProxy;
        var srv = mc.getCurrentServer();
        return p != null && mc.player != null && srv != null && srv.ip.equals("127.0.0.1:" + p.localPort());
    }

    private static void announceInvite(JsonObject o, String id) {
        String from = o.get("fromName").getAsString();
        String format = pretty(o.get("format").getAsString());
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> SystemToast.addOrUpdate(mc.getToasts(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                Component.literal("Battle invite from " + from), Component.literal(format + " · press N to answer")));
        show(Component.literal("[Battle Nexus] " + from + " invites you to battle: " + format + " ").withStyle(ChatFormatting.GOLD)
                .append(button("[Accept]", ChatFormatting.GREEN, "/nexusonline accept " + id, "Join their world and battle"))
                .append(Component.literal(" "))
                .append(button("[Decline]", ChatFormatting.RED, "/nexusonline decline " + id, "Say no")));
    }

    private static void handleQueue(JsonObject s) {
        if (!"matched".equals(s.get("state").getAsString())) return;
        searching = false;
        JsonObject t = s.getAsJsonObject("ticket");
        if (announced.add("act:" + t.get("id").getAsString())) setActive(t);
    }

    private static void setActive(JsonObject o) {
        active = o;
        missingPolls = 0;
        signalSeq = 0;
        joinedFor = null;
        relayInvite = null;
        joinedToken = null;
        boolean host = o.get("youHost").getAsBoolean();
        setStatus(describe(o) + (host ? ": opening your world…" : ": waiting for " + opponentName(o) + "'s world to open…"), false);
        show(Component.literal("[Battle Nexus] " + describe(o) + (host
                ? ". Your world opens to them by itself."
                : ". You will join their world by itself in a moment.")).withStyle(ChatFormatting.GOLD));
    }

    public static String describe(JsonObject o) {
        String kind = o.has("tournament") && !o.get("tournament").isJsonNull() ? "Tournament "
                : o.get("ranked").getAsBoolean() ? "Ranked " : "Friendly ";
        return kind + pretty(o.get("format").getAsString()) + " vs " + opponentName(o);
    }

    /** "singles-50" → "Singles · Lv 50". */
    public static String pretty(String format) {
        String[] p = format.split("-", 2);
        if (p.length != 2) return format;
        String type = Character.toUpperCase(p[0].charAt(0)) + p[0].substring(1);
        return type + " · " + ("open".equals(p[1]) ? "Any level" : "Lv " + p[1]);
    }

    private static UUID me() {
        return api.uuid();
    }

    private static UUID opponent(JsonObject o) {
        UUID from = UUID.fromString(o.get("from").getAsString());
        return from.equals(me()) ? UUID.fromString(o.get("to").getAsString()) : from;
    }

    /** True when the other player in this challenge is its "from" side. */
    public static boolean opponentIsFrom(JsonObject o) {
        return api == null || !UUID.fromString(o.get("from").getAsString()).equals(me());
    }

    public static String opponentName(JsonObject o) {
        return UUID.fromString(o.get("from").getAsString()).equals(me()) ? o.get("toName").getAsString() : o.get("fromName").getAsString();
    }

    /** The backend's challenge id is the match id both players' records must carry. */
    static UUID matchId(JsonObject o) {
        String id = o.get("id").getAsString();
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8));
        }
    }

    // ------------------------------------------------------------------ chat

    private static Component button(String label, ChatFormatting color, String command, String hover) {
        return Component.literal(label).withStyle(s -> s.withColor(color).withBold(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    private static void say(String text, ChatFormatting color) {
        show(Component.literal(text.startsWith(" ") ? text : "[Battle Nexus] " + text).withStyle(color));
    }

    private static void show(Component c) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player != null) mc.player.displayClientMessage(c, false);
        });
    }
}
