package com.battlenexus.fabric.menu;

import com.battlenexus.fabric.registration.TeamBook;

import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.match.MatchService;
import com.battlenexus.fabric.net.NexusPayloads;
import com.battlenexus.fabric.registration.RegistrationService;
import com.battlenexus.fabric.registration.TeamVerifier;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Server side of the Battle Nexus screens. Players with the mod get the real screens (drawn by their
 * client); a player without it falls back to the chest menus, so nobody is locked out.
 */
public final class NexusUi {
    private NexusUi() {}

    public static void init() {
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.PickTeam.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> { pickTeam(ctx.server(), ctx.player(), payload.matchId(), payload.keys()); }));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.LeaveMatch.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> {
                    MatchService.Match m = MatchService.get(payload.matchId());
                    if (m != null && m.involves(ctx.player().getUUID()) && m.state() == MatchService.State.PICKING) {
                        MatchService.cancel(ctx.server(), m, ctx.player().getGameProfile().getName() + " left the team selection.");
                    }
                }));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.RegisterSlot.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> registerSlot(ctx.player(), payload.slot())));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.Unregister.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> {
                    boolean removed = NexusServices.registration().unregister(ctx.player().getUUID(), payload.key());
                    notice(ctx.player(), removed ? "Registration removed." : "That registration was not found.", !removed);
                }));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.TeamEdit.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> editTeams(ctx.player(), payload.json())));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.RequestPcPage.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> sendPage(ctx.player(), payload.page())));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.RegisterPc.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> {
                    Pokemon pk = pageSlot(ctx.player(), payload.page(), payload.slot());
                    if (pk == null) notice(ctx.player(), "That slot is empty.", true);
                    else register(ctx.player(), pk);
                    sendPage(ctx.player(), payload.page());
                }));
    }

    // ---- premade teams (Team tab) ----

    /** Applies a Team tab edit and sends the teams back. Only the player's own registrations can go in. */
    public static void editTeams(ServerPlayer p, String json) {
        UUID me = p.getUUID();
        var keys = new java.util.HashSet<String>();
        for (Registration r : NexusServices.registration().registrations(me)) keys.add(r.key());
        try {
            JsonObject o = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            String op = o.has("op") ? o.get("op").getAsString() : "get";
            int team = o.has("team") ? o.get("team").getAsInt() : 0;
            if (team < 0 || team >= TeamBook.TEAMS) throw new IllegalArgumentException("no such team");
            switch (op) {
                case "set" -> {
                    java.util.List<String> want = new java.util.ArrayList<>();
                    for (var k : o.getAsJsonArray("keys")) if (keys.contains(k.getAsString())) want.add(k.getAsString());
                    TeamBook.setTeam(me, team, want);
                }
                case "use" -> {
                    TeamBook.setActive(me, team);
                    notice(p, "Team " + (team + 1) + " is now your battle team.", false);
                }
                case "partner" -> {
                    String k = o.has("key") ? o.get("key").getAsString() : "";
                    if (!k.isEmpty() && !keys.contains(k)) throw new IllegalArgumentException("only your own registered Pokémon can be your partner");
                    TeamBook.setPartner(me, k);
                    notice(p, k.isEmpty() ? "No partner chosen: your battle team's first Pokémon stands behind you." : "Partner set: it stands behind you in the VS intro.", false);
                }
                default -> { }
            }
        } catch (RuntimeException e) {
            notice(p, "Couldn't change the team: " + e.getMessage(), true);
        }
        sendTeams(p, keys);
    }

    private static void sendTeams(ServerPlayer p, java.util.Set<String> keys) {
        if (!ServerPlayNetworking.canSend(p, NexusPayloads.TeamState.TYPE)) return;
        ServerPlayNetworking.send(p, new NexusPayloads.TeamState(TeamBook.toJson(TeamBook.pruned(p.getUUID(), keys)).toString()));
    }

    // ---- the party and PC boxes, page by page (0 = party, 1… = boxes) ----

    /** How many pages: the party and every PC box. */
    static int pages(ServerPlayer p) {
        try {
            return 1 + PlayerExtensionsKt.pc(p).getBoxes().size();
        } catch (RuntimeException e) {
            return 1;
        }
    }

    /** The Pokémon at a page's slot, or null (also for slots that don't exist). */
    static Pokemon pageSlot(ServerPlayer p, int page, int slot) {
        try {
            if (page == 0) return slot >= 0 && slot < 6 ? PlayerExtensionsKt.party(p).get(slot) : null;
            var boxes = PlayerExtensionsKt.pc(p).getBoxes();
            if (page < 1 || page > boxes.size() || slot < 0 || slot >= 30) return null;
            return boxes.get(page - 1).get(slot);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void sendPage(ServerPlayer p, int page) {
        if (!ServerPlayNetworking.canSend(p, NexusPayloads.PcPage.TYPE)) return;
        int pages = pages(p);
        page = Math.floorMod(page, pages);
        var registered = new java.util.HashSet<UUID>();
        for (Registration r : NexusServices.registration().registrations(p.getUUID())) registered.add(r.snapshot().pokemonUuid());
        JsonObject o = new JsonObject();
        o.addProperty("page", page);
        o.addProperty("pages", pages);
        o.addProperty("title", page == 0 ? "Party" : "Box " + page);
        JsonArray slots = new JsonArray();
        int size = page == 0 ? 6 : 30;
        for (int i = 0; i < size; i++) {
            Pokemon pk = pageSlot(p, page, i);
            if (pk == null) continue;
            JsonObject s = new JsonObject();
            s.addProperty("slot", i);
            s.addProperty("species", pk.getSpecies().resourceIdentifier.toString());
            JsonArray aspects = new JsonArray();
            pk.getAspects().forEach(aspects::add);
            s.add("aspects", aspects);
            s.addProperty("name", pk.getSpecies().getName());
            s.addProperty("level", pk.getLevel());
            s.addProperty("shiny", pk.getShiny());
            s.addProperty("registered", registered.contains(pk.getUuid()));
            slots.add(s);
        }
        o.add("slots", slots);
        ServerPlayNetworking.send(p, new NexusPayloads.PcPage(o.toString()));
    }

    /** The Registrar / {@code /nexus menu}: the Battle Nexus screen, or the chest menu for players without the mod. */
    public static void openMain(ServerPlayer p) {
        MatchService.Match m = MatchService.matchOf(p.getUUID());
        if (m != null && m.state() == MatchService.State.PICKING && !m.hasTeam(p.getUUID())) {
            openTeamPicker(p, m);
        } else if (ServerPlayNetworking.canSend(p, NexusPayloads.OpenNexusUi.TYPE)) {
            ServerPlayNetworking.send(p, new NexusPayloads.OpenNexusUi(0));
        } else {
            new MainMenuScreen(p).open();
        }
    }

    public static void openTeamPicker(ServerPlayer p, MatchService.Match m) {
        if (!ServerPlayNetworking.canSend(p, NexusPayloads.OpenTeamPicker.TYPE)) {
            new TeamPickerScreen(p, m).open();
            return;
        }
        JsonObject o = new JsonObject();
        o.addProperty("matchId", m.id.toString());
        o.addProperty("rules", m.rules.displayName());
        o.addProperty("minTeam", m.rules.gameType().minTeam);
        o.addProperty("maxTeam", m.rules.gameType().maxTeam);
        o.addProperty("ranked", m.ranked());
        o.addProperty("opponent", m.name(1 - m.sideOf(p.getUUID())));
        o.addProperty("secondsLeft", m.pickSecondsLeft());
        JsonArray entries = new JsonArray();
        for (Registration r : NexusServices.registration().registrations(p.getUUID())) {
            TeamVerifier.Checked c = NexusServices.teamVerifier().check(r, p.getUUID(), m.strictness, p.server.registryAccess());
            JsonObject e = new JsonObject();
            e.addProperty("key", r.key());
            e.addProperty("ok", c.ok());
            JsonArray problems = new JsonArray();
            c.problems().stream().limit(4).forEach(problems::add);
            e.add("problems", problems);
            e.add("registration", NexusJson.registration(r));
            entries.add(e);
        }
        o.add("entries", entries);
        ServerPlayNetworking.send(p, new NexusPayloads.OpenTeamPicker(o.toString()));
    }

    /** The match left team selection: close the picker for both players. */
    public static void closeTeamPicker(MinecraftServer server, MatchService.Match m, boolean cancelled) {
        for (int side = 0; side < 2; side++) {
            ServerPlayer p = server.getPlayerList().getPlayer(m.player(side));
            if (p != null && ServerPlayNetworking.canSend(p, NexusPayloads.CloseTeamPicker.TYPE)) {
                ServerPlayNetworking.send(p, new NexusPayloads.CloseTeamPicker(m.id, cancelled,
                        m.noPick() == null ? "" : m.noPick().toString()));
            }
        }
    }

    /** A team picked on the client screen. Returns the problems (empty = locked in) and tells the client. */
    public static List<String> pickTeam(MinecraftServer server, ServerPlayer p, UUID matchId, String keys) {
        MatchService.Match m = MatchService.get(matchId);
        List<String> problems;
        if (m == null || !m.involves(p.getUUID())) {
            problems = List.of("That match is over.");
        } else {
            List<Registration> regs = NexusServices.registration().registrations(p.getUUID());
            List<Registration> team = new ArrayList<>();
            for (String key : Arrays.stream(keys.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList()) {
                regs.stream().filter(r -> r.key().equals(key)).findFirst().ifPresent(team::add);
            }
            problems = MatchService.setTeam(server, m, p.getUUID(), team);
        }
        if (ServerPlayNetworking.canSend(p, NexusPayloads.TeamResult.TYPE)) {
            ServerPlayNetworking.send(p, new NexusPayloads.TeamResult(matchId, String.join("\n", problems.stream().limit(8).toList())));
        }
        if (problems.isEmpty() && m != null && m.state() == MatchService.State.PICKING) {
            p.sendSystemMessage(Component.literal("[Battle Nexus] Team locked in. Waiting for your opponent…").withStyle(ChatFormatting.GREEN));
        }
        return problems;
    }

    private static void registerSlot(ServerPlayer p, int slot) {
        if (slot < 0 || slot >= 6) return;
        Pokemon pk = PlayerExtensionsKt.party(p).get(slot);
        if (pk == null) {
            notice(p, "That party slot is empty.", true);
            return;
        }
        register(p, pk);
    }

    private static void register(ServerPlayer p, Pokemon pk) {
        RegistrationService.Result result = NexusServices.registration().register(p.server, p.getUUID(), pk);
        switch (result) {
            case RegistrationService.Accepted ok -> notice(p, (ok.replacedExisting() ? "Updated " : "Registered ")
                    + pk.getSpecies().getName() + " · " + Labels.verdict(ok.registration().verdict()).getString(), false);
            case RegistrationService.Rejected no -> notice(p, "Not registered: " + no.reason()
                    + (no.details().isEmpty() ? "" : " (" + String.join("; ", no.details().stream().limit(3).toList()) + ")"), true);
        }
    }

    public static void notice(ServerPlayer p, String text, boolean error) {
        if (ServerPlayNetworking.canSend(p, NexusPayloads.Notice.TYPE)) {
            ServerPlayNetworking.send(p, new NexusPayloads.Notice(text, error));
        } else {
            p.sendSystemMessage(Component.literal("[Battle Nexus] " + text).withStyle(error ? ChatFormatting.RED : ChatFormatting.GREEN));
        }
    }
}
