package com.battlenexus.fabric.client;

import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.receipt.RatingReplay;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.client.ui.Ui;
import com.battlenexus.fabric.menu.Labels;
import com.battlenexus.fabric.net.NexusPayloads;
import com.battlenexus.fabric.practice.PracticeTeams;
import com.cobblemon.mod.common.client.CobblemonClient;
import com.cobblemon.mod.common.item.PokemonItem;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The Battle Nexus screen (key N, or right-click the Registrar). Play: invite a friend or find a ranked
 * opponent, and answer invites. Team: register Pokémon from your party. Rankings and History.
 */
public final class NexusScreen extends Screen {
    private static final String[] TABS = {"Play", "Team", "Rankings", "History", "Practice", "Find Match"};
    public static final int PRACTICE_TAB = 4;
    public static final int FIND_TAB = 5;

    // Practice tab (kept between openings)
    private static PracticeTeams.Difficulty practiceDifficulty = PracticeTeams.Difficulty.ROOKIE;
    private static String practiceTrainer = "random:ROOKIE";
    private static boolean practiceDoubles;
    private static MatchRulesLevel practiceLevel = MatchRulesLevel.LEVEL_50;
    /** The trainer of the practice battle in progress, empty when none (from the server). */
    private static String practicing = "";
    private final Map<String, ItemStack> speciesIcons = new HashMap<>();

    private enum MatchRulesLevel {
        LEVEL_50("Level 50"), LEVEL_100("Level 100"), AS_IS("Levels as they are");
        final String label;
        MatchRulesLevel(String label) { this.label = label; }
    }

    public static void setPracticing(String trainer) {
        practicing = trainer == null ? "" : trainer;
    }
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MMM d, HH:mm").withZone(ZoneId.systemDefault());
    private static final int ROW = 20;
    private static final int BOX = 30;
    private static final int PITCH = 34;

    private static int formatIndex;
    private static String notice = "";
    private static boolean noticeError;

    private int tab;
    private int px, py, pw, ph, cx, cy, cw, chh;

    // Play tab snapshot (what the widgets were built from)
    private String seenKey = "";
    private record FriendRow(UUID uuid, String name, boolean online, boolean request, int y) {}
    private final List<FriendRow> friendRows = new ArrayList<>();
    private int friendScroll;
    private int rightX, rightW;
    private JsonObject shownActive;
    private final List<JsonObject> shownIncoming = new ArrayList<>();
    private final List<JsonObject> shownOutgoing = new ArrayList<>();
    private EditBox addFriendBox;
    private String addFriendText = "";
    private boolean addFriendFocused;

    // Team tab
    private String selectedKey;
    private int regScroll;
    private final Map<String, ItemStack> icons = new HashMap<>();

    // Rankings
    private int rankFormat;
    private JsonObject ladder;
    private String ladderFor;

    // History
    private int histScroll;

    public NexusScreen(int tab) {
        super(Component.literal("Battle Nexus"));
        this.tab = Math.max(0, Math.min(TABS.length - 1, tab));
    }

    /** A message from the world (registration result and the like). */
    public static void showNotice(String text, boolean error) {
        notice = text;
        noticeError = error;
    }

    @Override
    public boolean isPauseScreen() {
        return false; // the world keeps running: an arriving opponent must not find it paused
    }

    @Override
    protected void init() {
        OnlineClient.setUiOpen(true);
        pw = Math.min(width - 16, 460);
        ph = Math.min(height - 16, 280);
        px = (width - pw) / 2;
        py = (height - ph) / 2;
        // Frame measured from the UI mockup (1070 x 625 panel): content area, tabs, close button.
        cx = mx(313);
        cy = my(166);
        cw = mx(1354) - cx;
        chh = my(611) - cy;

        for (int i = 0; i < TABS.length; i++) {
            final int t = i;
            int x0 = mx(TAB_X[i][0]), x1 = mx(TAB_X[i][1]);
            addRenderableWidget(new Ui.FlatButton(x0, my(95), x1 - x0, my(148) - my(95), TABS[i], 0xFF2AB0B8, () -> {
                tab = t;
                rebuildWidgets();
            }).idle(0xFF1F7583).selected(i == tab));
        }
        addRenderableWidget(new Ui.FlatButton(mx(1316), my(35), mx(1360) - mx(1316), my(78) - my(35), "✕", 0xFF3A3F48, this::onClose)
                .idle(0xFF2C3038));

        switch (view()) {
            case 0 -> initPlay();
            case 1 -> initTeam();
            case 2 -> initRankings();
            case PRACTICE_TAB -> initPractice();
            case FIND_TAB -> initFind();
            default -> { }
        }
        seenKey = dataKey();
    }

    @Override
    protected void rebuildWidgets() {
        addFriendFocused = addFriendBox != null && addFriendBox.isFocused();
        super.rebuildWidgets();
    }

    @Override
    public void removed() {
        OnlineClient.setUiOpen(false);
    }

    /** Changes when anything the widgets were built from changes. */
    private String dataKey() {
        JsonObject f = OnlineClient.friendsView(), c = OnlineClient.challengesView(), a = OnlineClient.active();
        return tab + "|" + (f == null ? "" : f) + "|" + (c == null ? "" : c) + "|" + (a == null ? "" : a.get("id"))
                + "|" + OnlineClient.searching() + "|" + OnlineClient.visiting() + "|" + OnlineClient.loggedIn()
                + "|" + (ladder == null ? "" : ladderFor) + "|" + selectedKey + "|" + cooldownMinutes() + "|" + practicing
                + "|" + findKey();
    }

    @Override
    public void tick() {
        if (!dataKey().equals(seenKey)) rebuildWidgets();
    }

    /** Minutes left of a no-show cooldown, 0 when there is none. */
    private static long cooldownMinutes() {
        JsonObject me = OnlineClient.meView();
        if (me == null || !me.has("cooldownUntil")) return 0;
        long secs = java.time.Duration.between(java.time.Instant.now(), java.time.Instant.parse(me.get("cooldownUntil").getAsString())).toSeconds();
        return secs <= 0 ? 0 : (secs + 59) / 60;
    }

    /** The other player's rank in a challenge JSON. */
    private static JsonObject opponentRank(JsonObject challenge) {
        String key = OnlineClient.opponentIsFrom(challenge) ? "fromRank" : "toRank";
        return challenge.has(key) ? challenge.getAsJsonObject(key) : null;
    }

    /**
     * What the selected tab shows. Ranked online play is serverless now (Find Match); the old hosted mode
     * only runs when a server address is configured. Without one, Play is the Find Match screen.
     */
    private int view() {
        return tab == 0 && !OnlineClient.configured() ? FIND_TAB : tab;
    }

    // ------------------------------------------------------------------ Play

    private void initPlay() {
        friendRows.clear();
        shownIncoming.clear();
        shownOutgoing.clear();
        if (!OnlineClient.configured()) return;

        int lw = (int) (cw * 0.55);
        rightX = cx + lw + 6;
        rightW = cw - lw - 6;

        String format = OnlineClient.FORMATS.get(formatIndex);
        addRenderableWidget(new Ui.FlatButton(cx + 6, cy + 15, lw - 12, 15, "Format: " + OnlineClient.pretty(format) + "  ⟳", 0xFF5B4DB0, () -> {
            formatIndex = (formatIndex + 1) % OnlineClient.FORMATS.size();
            rebuildWidgets();
        }));

        JsonObject f = OnlineClient.friendsView();
        List<FriendRow> all = new ArrayList<>();
        if (f != null) {
            List<JsonObject> friends = new ArrayList<>();
            for (JsonElement e : f.getAsJsonArray("friends")) friends.add(e.getAsJsonObject());
            friends.sort((a, b) -> Boolean.compare(b.get("online").getAsBoolean(), a.get("online").getAsBoolean()));
            for (JsonObject o : friends) {
                all.add(new FriendRow(UUID.fromString(o.get("uuid").getAsString()), o.get("name").getAsString(), o.get("online").getAsBoolean(), false, 0));
            }
            for (JsonElement e : f.getAsJsonArray("incoming")) {
                JsonObject o = e.getAsJsonObject();
                all.add(new FriendRow(UUID.fromString(o.get("uuid").getAsString()), o.get("name").getAsString(), false, true, 0));
            }
        }
        int listTop = cy + 36;
        int visible = Math.max(1, (cy + chh - 4 - listTop) / ROW);
        friendScroll = Math.max(0, Math.min(friendScroll, Math.max(0, all.size() - visible)));
        boolean busy = OnlineClient.active() != null;
        for (int i = friendScroll; i < Math.min(all.size(), friendScroll + visible); i++) {
            FriendRow r = all.get(i);
            int y = listTop + (i - friendScroll) * ROW;
            friendRows.add(new FriendRow(r.uuid(), r.name(), r.online(), r.request(), y));
            int bx = cx + lw - 6;
            if (r.request()) {
                addRenderableWidget(new Ui.FlatButton(bx - 50, y + 2, 50, 15, "Accept", 0xFF2E9E57, () -> OnlineClient.acceptFriend(r.uuid(), r.name())));
            } else {
                addRenderableWidget(new Ui.FlatButton(bx - 14, y + 2, 14, 15, "✕", 0xFF6A3A3A, () -> OnlineClient.removeFriend(r.uuid(), r.name())));
                addRenderableWidget(new Ui.FlatButton(bx - 70, y + 2, 54, 15, "Invite", 0xFFE0A030,
                        () -> OnlineClient.invite(r.uuid(), r.name(), OnlineClient.FORMATS.get(formatIndex))).enabled(!busy));
            }
        }

        // Right: match / invites card
        int y = cy;
        JsonObject a = OnlineClient.active();
        shownActive = a;
        JsonObject ch = OnlineClient.challengesView();
        if (a != null) {
            addRenderableWidget(new Ui.FlatButton(rightX + 6, y + 62, rightW - 12, 15, OnlineClient.visiting() ? "Leave and go home" : "Call off",
                    0xFFB04444, () -> {
                        if (OnlineClient.visiting()) OnlineClient.returnHome();
                        else OnlineClient.abandon();
                    }));
        } else if (ch != null) {
            for (JsonElement e : ch.getAsJsonArray("incoming")) {
                if (shownIncoming.size() >= 2) break;
                JsonObject o = e.getAsJsonObject();
                int ry = y + 16 + shownIncoming.size() * 30;
                shownIncoming.add(o);
                String id = o.get("id").getAsString();
                int half = (rightW - 16) / 2;
                addRenderableWidget(new Ui.FlatButton(rightX + 6, ry + 11, half, 14, "Accept", 0xFF2E9E57, () -> OnlineClient.accept(id)));
                addRenderableWidget(new Ui.FlatButton(rightX + 10 + half, ry + 11, half, 14, "Decline", 0xFF8A3B3B, () -> OnlineClient.decline(id)));
            }
            if (shownIncoming.isEmpty()) {
                for (JsonElement e : ch.getAsJsonArray("outgoing")) shownOutgoing.add(e.getAsJsonObject());
            }
        }
        if (OnlineClient.visiting() && a == null) {
            addRenderableWidget(new Ui.FlatButton(rightX + 6, y + 62, rightW - 12, 15, "Go back to my world", 0xFF3B6BB0, OnlineClient::returnHome));
        }

        // Ranked card
        y = cy + 86;
        long cooldown = cooldownMinutes();
        if (OnlineClient.searching()) {
            addRenderableWidget(new Ui.FlatButton(rightX + 6, y + 16, rightW - 12, 16, "Stop searching", 0xFF8A3B3B, OnlineClient::stopSearching));
        } else if (cooldown > 0) {
            addRenderableWidget(new Ui.FlatButton(rightX + 6, y + 16, rightW - 12, 16, "Missed a match: wait " + cooldown + " min", 0xFF5A3030, () -> { })
                    .enabled(false));
        } else {
            addRenderableWidget(new Ui.FlatButton(rightX + 6, y + 16, rightW - 12, 16, "Find ranked: " + OnlineClient.pretty(format), 0xFFB0302F,
                    () -> OnlineClient.findRanked(OnlineClient.FORMATS.get(formatIndex))).enabled(a == null));
        }

        // Add friend card
        y = cy + 128;
        addFriendBox = new EditBox(font, rightX + 6, y + 16, rightW - 52, 16, Component.literal("Player name"));
        addFriendBox.setMaxLength(16);
        addFriendBox.setValue(addFriendText);
        addFriendBox.setHint(Component.literal("Player name"));
        addFriendBox.setResponder(s -> addFriendText = s);
        addRenderableWidget(addFriendBox);
        if (addFriendFocused) setFocused(addFriendBox);
        addRenderableWidget(new Ui.FlatButton(rightX + rightW - 42, y + 16, 36, 16, "Add", 0xFF2B8C9C, () -> {
            if (!addFriendText.isBlank()) {
                OnlineClient.addFriend(addFriendText);
                addFriendText = "";
                rebuildWidgets();
            }
        }));
    }

    private void drawPlay(GuiGraphics g) {
        if (!OnlineClient.configured()) {
            Ui.card(g, cx, cy, cw, 60);
            g.drawString(font, "Online play is turned off.", cx + 8, cy + 10, Ui.TEXT, false);
            g.drawString(font, "Online play is off: set \"backendUrl\" to \"default\" in config/battle_nexus.json.", cx + 8, cy + 24, Ui.MUTED, false);
            g.drawString(font, "Battles with players in this world: /nexus challenge <player>", cx + 8, cy + 38, Ui.MUTED, false);
            return;
        }
        int lw = (int) (cw * 0.55);
        Ui.card(g, cx, cy, lw, chh);
        Ui.cardTitle(g, font, "Friends", cx + 6, cy + 5);
        if (!OnlineClient.loggedIn()) {
            g.drawString(font, "Connecting to the Nexus…", cx + 8, cy + 40, Ui.MUTED, false);
        } else if (friendRows.isEmpty()) {
            g.drawString(font, "No friends yet: add one on the right.", cx + 8, cy + 40, Ui.MUTED, false);
        }
        for (FriendRow r : friendRows) {
            g.fill(cx + 4, r.y(), cx + lw - 4, r.y() + ROW - 1, 0x40000000);
            int dot = r.request() ? Ui.WARN : r.online() ? Ui.GOOD : 0xFF55606B;
            g.fill(cx + 9, r.y() + 7, cx + 14, r.y() + 12, dot);
            String label = r.request() ? r.name() + " wants to be friends" : r.name();
            Ui.clipped(g, font, label, cx + 19, r.y() + 6, lw - (r.request() ? 84 : 104), r.online() || r.request() ? Ui.TEXT : Ui.MUTED);
        }

        // Match / invites
        Ui.card(g, rightX, cy, rightW, 82);
        JsonObject a = shownActive;
        if (a != null) {
            Ui.cardTitle(g, font, "Your match", rightX + 6, cy + 5);
            JsonObject their = opponentRank(a);
            if (their != null && a.get("ranked").getAsBoolean()) Ui.rank(g, font, their, rightX + rightW - 18, cy + 3, 0.75f, true);
            Ui.clipped(g, font, OnlineClient.describe(a), rightX + 6, cy + 18, rightW - 12, Ui.GOLD);
            List<String> lines = font.getSplitter().splitLines(OnlineClient.status(), rightW - 12, net.minecraft.network.chat.Style.EMPTY)
                    .stream().map(net.minecraft.network.chat.FormattedText::getString).limit(3).toList();
            int ly = cy + 31;
            for (String l : lines) {
                g.drawString(font, l, rightX + 6, ly, OnlineClient.statusError() ? Ui.BAD : Ui.TEXT, false);
                ly += 10;
            }
        } else if (!shownIncoming.isEmpty()) {
            Ui.cardTitle(g, font, "Invites", rightX + 6, cy + 5);
            for (int i = 0; i < shownIncoming.size(); i++) {
                JsonObject o = shownIncoming.get(i);
                int iw = Ui.rank(g, font, o.has("fromRank") ? o.getAsJsonObject("fromRank") : null, rightX + 6, cy + 15 + i * 30, 0.6f, true);
                Ui.clipped(g, font, o.get("fromName").getAsString() + " · " + OnlineClient.pretty(o.get("format").getAsString()),
                        rightX + 6 + iw + (iw > 0 ? 3 : 0), cy + 17 + i * 30, rightW - 12 - iw, Ui.GOLD);
            }
        } else if (!shownOutgoing.isEmpty()) {
            Ui.cardTitle(g, font, "Invite sent", rightX + 6, cy + 5);
            JsonObject o = shownOutgoing.get(0);
            Ui.clipped(g, font, "Waiting for " + o.get("toName").getAsString() + " to accept…", rightX + 6, cy + 20, rightW - 12, Ui.TEXT);
            Ui.clipped(g, font, OnlineClient.pretty(o.get("format").getAsString()), rightX + 6, cy + 32, rightW - 12, Ui.MUTED);
            Ui.clipped(g, font, "Your world opens by itself.", rightX + 6, cy + 48, rightW - 12, Ui.MUTED);
        } else {
            Ui.cardTitle(g, font, "Battle", rightX + 6, cy + 5);
            g.drawString(font, "Invite a friend: they", rightX + 6, cy + 20, Ui.TEXT, false);
            g.drawString(font, "accept, and the rest", rightX + 6, cy + 31, Ui.TEXT, false);
            g.drawString(font, "happens by itself.", rightX + 6, cy + 42, Ui.TEXT, false);
            if (!OnlineClient.inOwnWorld() && !OnlineClient.visiting()) {
                Ui.clipped(g, font, "Inviting needs your own world.", rightX + 6, cy + 56, rightW - 12, Ui.WARN);
            }
        }

        Ui.card(g, rightX, cy + 86, rightW, 38);
        Ui.cardTitle(g, font, OnlineClient.searching() ? "Searching…" : "Ranked", rightX + 6, cy + 91);
        JsonObject mine = OnlineClient.myRank(OnlineClient.FORMATS.get(formatIndex));
        if (mine != null) {
            // Your rank in the chosen format, right-aligned on the title row.
            String label = mine.get("label").getAsString();
            int w = 13 + font.width(label);
            int x = rightX + rightW - 6 - w;
            Ui.rank(g, font, mine, x, cy + 88, 0.625f, true);
            g.drawString(font, label, x + 13, cy + 91, Ui.tierColor(mine.get("tier").getAsString()), false);
        }

        Ui.card(g, rightX, cy + 128, rightW, 38);
        Ui.cardTitle(g, font, "Add a friend", rightX + 6, cy + 133);
    }

    // ------------------------------------------------------------------ Team

    private void initTeam() {
        boolean canRegister = !OnlineClient.visiting() && ClientPlayNetworking.canSend(NexusPayloads.RegisterSlot.TYPE);
        for (int i = 0; i < 6; i++) {
            final int slot = i;
            Pokemon p = party(i);
            if (p == null) continue;
            int x = cx + 8 + i * PITCH;
            addRenderableWidget(new Ui.FlatButton(x, cy + 50, BOX, 12, "Add", 0xFF2E9E57, () -> {
                showNotice("Registering…", false);
                ClientPlayNetworking.send(new NexusPayloads.RegisterSlot(slot));
            }).enabled(canRegister));
        }
        addRenderableWidget(new Ui.FlatButton(cx + cw - 74, cy + 70, 66, 14, "Remove", 0xFF8A3B3B, () -> {
            if (selectedKey != null && ClientPlayNetworking.canSend(NexusPayloads.Unregister.TYPE)) {
                ClientPlayNetworking.send(new NexusPayloads.Unregister(selectedKey));
                selectedKey = null;
            }
        }).enabled(selectedKey != null && !OnlineClient.visiting()));
    }

    private static Pokemon party(int slot) {
        try {
            return CobblemonClient.INSTANCE.getStorage().getParty().get(slot);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private List<Registration> registrations() {
        var p = minecraft == null ? null : minecraft.player;
        return p == null ? List.of() : NexusServices.localBackend().registrations(p.getUUID());
    }

    private void drawTeam(GuiGraphics g, int mx, int my) {
        Ui.card(g, cx, cy, cw, 66);
        Ui.cardTitle(g, font, "Your party", cx + 6, cy + 5);
        String hint = OnlineClient.visiting() ? "You are visiting: register Pokémon in your own world."
                : "Add takes a snapshot of that Pokémon for Nexus battles.";
        Ui.clipped(g, font, hint, cx + 8 + 6 * PITCH + 4, cy + 22, cw - (6 * PITCH + 20), Ui.MUTED);
        List<Component> tooltip = null;
        for (int i = 0; i < 6; i++) {
            int x = cx + 8 + i * PITCH, y = cy + 16;
            g.fill(x, y, x + BOX, y + BOX, 0xFF0E141B);
            g.fill(x + 1, y + 1, x + BOX - 1, y + BOX - 1, 0xFF1E2833);
            Pokemon p = party(i);
            if (p == null) continue;
            g.renderItem(PokemonItem.from(p), x + 7, y + 7);
            if (Ui.inside(mx, my, x, y, BOX, BOX)) {
                tooltip = List.of(Component.literal(p.getSpecies().getName() + "  Lv. " + p.getLevel()));
            }
        }

        List<Registration> regs = registrations();
        int top = cy + 70;
        Ui.card(g, cx, top, cw, chh - 70);
        Ui.cardTitle(g, font, "Registered (" + regs.size() + ")", cx + 6, top + 5);
        int cols = Math.max(1, (cw - 16) / PITCH);
        int rows = Math.max(1, (chh - 70 - 22) / (PITCH + 2));
        int maxScroll = Math.max(0, (regs.size() + cols - 1) / cols - rows);
        regScroll = Math.max(0, Math.min(regScroll, maxScroll));
        if (regs.isEmpty()) g.drawString(font, "Nothing registered yet: press Add under a party Pokémon.", cx + 8, top + 24, Ui.MUTED, false);
        for (int i = regScroll * cols; i < Math.min(regs.size(), (regScroll + rows) * cols); i++) {
            Registration r = regs.get(i);
            int col = i % cols, row = i / cols - regScroll;
            int x = cx + 8 + col * PITCH, y = top + 18 + row * (PITCH + 2);
            boolean sel = r.key().equals(selectedKey);
            g.fill(x, y, x + BOX, y + BOX, sel ? Ui.ACCENT : 0xFF0E141B);
            g.fill(x + 1, y + 1, x + BOX - 1, y + BOX - 1, 0xFF1E2833);
            g.fill(x + 1, y + BOX - 3, x + BOX - 1, y + BOX - 1, verdictColor(r));
            g.renderItem(icons.computeIfAbsent(r.key(), k -> Labels.pokemonIcon(r.snapshot().profile())), x + 7, y + 6);
            if (Ui.inside(mx, my, x, y, BOX, BOX)) {
                List<Component> t = new ArrayList<>();
                t.add(Component.literal(Labels.speciesName(r.snapshot().profile().species())).withStyle(net.minecraft.ChatFormatting.WHITE));
                t.addAll(Labels.registrationLines(r));
                tooltip = t;
            }
        }
        if (tooltip != null) g.renderComponentTooltip(font, tooltip, mx, my);
    }

    static int verdictColor(Registration r) {
        return switch (r.verdict().status()) {
            case LEGITIMATE -> Ui.GOOD;
            case LEGACY -> 0xFFE8D44D;
            case UNKNOWN -> Ui.WARN;
            case ADMIN_CREATED -> Ui.BAD;
            case TAMPERED -> 0xFF8B1A1A;
        };
    }

    private boolean clickTeam(double mx, double my) {
        List<Registration> regs = registrations();
        int top = cy + 70;
        int cols = Math.max(1, (cw - 16) / PITCH);
        int rows = Math.max(1, (chh - 70 - 22) / (PITCH + 2));
        for (int i = regScroll * cols; i < Math.min(regs.size(), (regScroll + rows) * cols); i++) {
            int col = i % cols, row = i / cols - regScroll;
            int x = cx + 8 + col * PITCH, y = top + 18 + row * (PITCH + 2);
            if (Ui.inside(mx, my, x, y, BOX, BOX)) {
                String k = regs.get(i).key();
                selectedKey = k.equals(selectedKey) ? null : k;
                rebuildWidgets();
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ Rankings

    private void initRankings() {
        if (!OnlineClient.configured()) {
            if (!P2PClient.ladderBase().isEmpty()) {
                addRenderableWidget(new Ui.FlatButton(cx + 8, cy + 62, 170, 16, "Open the ladder website", M_RED,
                        () -> net.minecraft.client.gui.screens.ConfirmLinkScreen.confirmLinkNow(this, P2PClient.ladderBase())).idle(M_RED));
            }
            addRenderableWidget(new Ui.FlatButton(cx + 184, cy + 62, 110, 16, "Find a match", 0xFF2AB0B8, () -> {
                tab = FIND_TAB;
                rebuildWidgets();
            }).idle(0xFF1F7583));
            return;
        }
        String format = OnlineClient.FORMATS.get(rankFormat);
        addRenderableWidget(new Ui.FlatButton(cx + 6, cy + 15, 170, 15, "Ladder: " + OnlineClient.pretty(format) + "  ⟳", 0xFF5B4DB0, () -> {
            rankFormat = (rankFormat + 1) % OnlineClient.FORMATS.size();
            ladder = null;
            rebuildWidgets();
        }));
        if (OnlineClient.configured() && (ladder == null || !format.equals(ladderFor))) {
            ladderFor = format;
            OnlineClient.ladder(format, board -> {
                if (format.equals(ladderFor)) ladder = board;
            });
        }
    }

    private void drawRankings(GuiGraphics g) {
        Ui.card(g, cx, cy, cw, chh);
        Ui.cardTitle(g, font, "Top players", cx + 6, cy + 5);
        if (!OnlineClient.configured()) {
            g.drawString(font, "Ranked results from Find Match go on the public ladder,", cx + 8, cy + 24, Ui.TEXT, false);
            g.drawString(font, "rebuilt every hour from results both players signed.", cx + 8, cy + 36, Ui.MUTED, false);
            g.drawString(font, "Your own record is on the Find Match tab.", cx + 8, cy + 48, Ui.MUTED, false);
            return;
        }
        // Your own rank in this format, next to the ladder picker.
        JsonObject mine = OnlineClient.myRank(OnlineClient.FORMATS.get(rankFormat));
        if (mine != null) {
            g.drawString(font, "You:", cx + 184, cy + 19, Ui.MUTED, false);
            Ui.rank(g, font, mine, cx + 184 + font.width("You: "), cy + 15, 1f, false);
        }
        if (ladder == null) {
            g.drawString(font, "Loading…", cx + 8, cy + 40, Ui.MUTED, false);
            return;
        }
        JsonArray entries = ladder.getAsJsonArray("entries");
        if (entries.isEmpty()) g.drawString(font, "Nobody has played this format yet.", cx + 8, cy + 40, Ui.MUTED, false);
        int y = cy + 36;
        int i = 1;
        for (JsonElement e : entries) {
            if (y > cy + chh - 14) break;
            JsonObject o = e.getAsJsonObject();
            g.fill(cx + 4, y - 2, cx + cw - 4, y + 13, i % 2 == 0 ? 0x30000000 : 0x18000000);
            int rankColor = i == 1 ? Ui.GOLD : i == 2 ? 0xFFC9D1D9 : i == 3 ? 0xFFCD8B5A : Ui.MUTED;
            g.drawString(font, "#" + i, cx + 10, y + 2, rankColor, false);
            Ui.clipped(g, font, o.get("name").getAsString(), cx + 40, y + 2, cw - 320, Ui.TEXT);
            if (o.has("rank")) Ui.rank(g, font, o.getAsJsonObject("rank"), cx + cw - 270, y - 1, 0.75f, false);
            String rating = Math.round(o.get("rating").getAsDouble()) + " ±" + Math.round(2 * o.get("deviation").getAsDouble());
            g.drawString(font, rating, cx + cw - 130, y + 2, Ui.ACCENT, false);
            g.drawString(font, o.get("games").getAsInt() + " games", cx + cw - 60, y + 2, Ui.MUTED, false);
            y += 16;
            i++;
        }
    }

    // ------------------------------------------------------------------ History

    private void drawHistory(GuiGraphics g) {
        Ui.card(g, cx, cy, cw, chh);
        Ui.cardTitle(g, font, "Your battles", cx + 6, cy + 5);
        var p = minecraft == null ? null : minecraft.player;
        List<MatchRecord> records = p == null ? List.of() : NexusServices.history().history(p.getUUID());
        if (records.isEmpty()) {
            g.drawString(font, "No battles yet.", cx + 8, cy + 24, Ui.MUTED, false);
            return;
        }
        int visible = Math.max(1, (chh - 24) / 16);
        histScroll = Math.max(0, Math.min(histScroll, Math.max(0, records.size() - visible)));
        int y = cy + 20;
        for (int i = histScroll; i < Math.min(records.size(), histScroll + visible); i++) {
            MatchRecord r = records.get(i);
            String outcome = r.outcomeFor(p.getUUID());
            int color = "WIN".equals(outcome) ? Ui.GOOD : "LOSS".equals(outcome) ? Ui.BAD : Ui.WARN;
            g.fill(cx + 4, y - 2, cx + cw - 4, y + 13, i % 2 == 0 ? 0x30000000 : 0x18000000);
            g.fill(cx + 4, y - 2, cx + 7, y + 13, color);
            g.drawString(font, outcome, cx + 12, y + 2, color, false);
            String opp = r.opponentOf(p.getUUID()).map(MatchRecord.Participant::name).orElse("?");
            Ui.clipped(g, font, "vs " + opp + " · " + r.rules().displayName() + " · " + r.turns() + " turns", cx + 48, y + 2, cw - 160, Ui.TEXT);
            g.drawString(font, DATE.format(r.endedAt()), cx + cw - 80, y + 2, Ui.MUTED, false);
            y += 16;
        }
    }

    // ------------------------------------------------------------------ Practice

    private int practiceSplit() {
        return cx + 150;
    }

    private void initPractice() {
        boolean canSend = ClientPlayNetworking.canSend(NexusPayloads.StartPractice.TYPE);
        int y = cy + 16;
        for (PracticeTeams.Difficulty d : PracticeTeams.Difficulty.values()) {
            addRenderableWidget(new Ui.FlatButton(cx + 6, y, 138, 15, d.display, difficultyColor(d), () -> {
                practiceDifficulty = d;
                practiceTrainer = "random:" + d.name();
                rebuildWidgets();
            }).selected(d == practiceDifficulty));
            y += 18;
        }
        y += 22; // blurb
        addRenderableWidget(new Ui.FlatButton(cx + 6, y, 138, 14, "Random trainer", 0xFF3B4A5A, () -> {
            practiceTrainer = "random:" + practiceDifficulty.name();
            rebuildWidgets();
        }).selected(practiceTrainer.startsWith("random:")));
        y += 16;
        for (PracticeTeams.Trainer t : PracticeTeams.of(practiceDifficulty)) {
            addRenderableWidget(new Ui.FlatButton(cx + 6, y, 138, 14, t.name(), 0xFF3B4A5A, () -> {
                practiceTrainer = t.id();
                rebuildWidgets();
            }).selected(t.id().equals(practiceTrainer)));
            y += 16;
        }

        int rx = practiceSplit() + 6, rw = cx + cw - rx - 6;
        int by = cy + chh - 22;
        int half = (rw - 4) / 2;
        addRenderableWidget(new Ui.FlatButton(rx, by - 20, half, 15, (practiceDoubles ? "Doubles" : "Singles") + "  ⟳", 0xFF5B4DB0, () -> {
            practiceDoubles = !practiceDoubles;
            rebuildWidgets();
        }));
        addRenderableWidget(new Ui.FlatButton(rx + half + 4, by - 20, rw - half - 4, 15, practiceLevel.label + "  ⟳", 0xFF5B4DB0, () -> {
            practiceLevel = MatchRulesLevel.values()[(practiceLevel.ordinal() + 1) % MatchRulesLevel.values().length];
            rebuildWidgets();
        }));
        if (!practicing.isEmpty()) {
            addRenderableWidget(new Ui.FlatButton(rx, by, rw, 17, "Give up and go back", 0xFF8A3B3B,
                    () -> ClientPlayNetworking.send(new NexusPayloads.LeavePractice(true))));
        } else {
            PracticeTeams.Trainer t = PracticeTeams.byId(practiceTrainer);
            String label = t == null ? "Battle a random " + practiceDifficulty.display : "Battle " + t.name();
            addRenderableWidget(new Ui.FlatButton(rx, by, rw, 17, label, 0xFFB0302F, () -> {
                showNotice("Starting practice…", false);
                ClientPlayNetworking.send(new NexusPayloads.StartPractice(practiceTrainer,
                        practiceDoubles ? "DOUBLES" : "SINGLES", practiceLevel.name()));
                onClose();
            }).enabled(canSend && !OnlineClient.visiting()));
        }
    }

    private static int difficultyColor(PracticeTeams.Difficulty d) {
        return switch (d) {
            case ROOKIE -> 0xFF2E9E57;
            case ACE -> 0xFF2B7CB0;
            case LEADER -> 0xFFB07A2B;
            case CHAMPION -> 0xFFB0302F;
        };
    }

    private ItemStack speciesIcon(String species) {
        return speciesIcons.computeIfAbsent(species, s -> {
            try {
                return PokemonItem.from(com.cobblemon.mod.common.api.pokemon.PokemonProperties.Companion.parse(s));
            } catch (RuntimeException e) {
                return ItemStack.EMPTY;
            }
        });
    }

    private static String pretty(String id) {
        String s = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        StringBuilder b = new StringBuilder();
        for (String w : s.split("_")) {
            if (w.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return b.toString();
    }

    private void drawPractice(GuiGraphics g, int mx, int my) {
        int split = practiceSplit();
        Ui.card(g, cx, cy, split - cx, chh);
        Ui.cardTitle(g, font, "Difficulty", cx + 6, cy + 5);
        int blurbY = cy + 16 + 4 * 18 + 2;
        List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(practiceDifficulty.blurb), 136);
        for (int i = 0; i < Math.min(2, lines.size()); i++) g.drawString(font, lines.get(i), cx + 7, blurbY + i * 10, Ui.MUTED, false);

        int rx = split + 6, rw = cx + cw - rx;
        Ui.card(g, split + 2, cy, cx + cw - split - 2, chh);
        PracticeTeams.Trainer t = PracticeTeams.byId(practiceTrainer);
        Ui.cardTitle(g, font, t == null ? "Random " + practiceDifficulty.display : t.name(), rx, cy + 5);
        if (!practicing.isEmpty()) {
            g.drawString(font, "In a practice battle with " + practicing + ".", rx + 2, cy + 22, Ui.WARN, false);
        }

        // Their team (or every possible trainer's lead when random)
        int y = cy + 34;
        g.drawString(font, "Their team", rx + 2, y, Ui.MUTED, false);
        y += 11;
        List<Component> tooltip = null;
        if (t == null) {
            g.drawString(font, "One of:", rx + 2, y + 4, Ui.TEXT, false);
            int x = rx + 44;
            for (PracticeTeams.Trainer o : PracticeTeams.of(practiceDifficulty)) {
                g.drawString(font, o.name(), x, y + 4, Ui.TEXT, false);
                y += 11;
            }
            y += 14;
        } else {
            for (int i = 0; i < t.team().size(); i++) {
                PracticeTeams.Mon m = t.team().get(i);
                int x = rx + 2 + i * PITCH;
                g.fill(x, y, x + BOX, y + BOX, 0xFF0E141B);
                g.fill(x + 1, y + 1, x + BOX - 1, y + BOX - 1, 0xFF1E2833);
                g.renderItem(speciesIcon(m.species()), x + 7, y + 7);
                if (Ui.inside(mx, my, x, y, BOX, BOX)) {
                    tooltip = new ArrayList<>();
                    tooltip.add(Component.literal(pretty(m.species())));
                    if (m.item() != null) tooltip.add(Component.literal("Holds " + pretty(m.item())).withStyle(net.minecraft.ChatFormatting.GRAY));
                    tooltip.add(Component.literal(String.join(", ", m.moves().stream().map(NexusScreen::pretty).toList())).withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
                }
            }
            y += BOX + 8;
        }

        // Your team: copies of your party
        g.drawString(font, "Your team (copies of your party, nothing changes)", rx + 2, y, Ui.MUTED, false);
        y += 11;
        for (int i = 0; i < 6; i++) {
            int x = rx + 2 + i * PITCH;
            g.fill(x, y, x + BOX, y + BOX, 0xFF0E141B);
            g.fill(x + 1, y + 1, x + BOX - 1, y + BOX - 1, 0xFF1E2833);
            Pokemon p = party(i);
            if (p != null) g.renderItem(PokemonItem.from(p), x + 7, y + 7);
        }
        if (tooltip != null) g.renderComponentTooltip(font, tooltip, mx, my);
    }

    // ------------------------------------------------------------------ mockup geometry
    //
    // Positions and colours below are measured from the UI mockup (docs/ui/find-match-mockup.webp): its
    // panel spans x 300..1370 and y 25..650. mx/my map a mockup pixel onto this panel at any GUI scale.

    private static final int M_PANEL = 0xFF1C2028, M_TITLE = 0xFF212932, M_EDGE = 0xFF3E414B, M_STATUS = 0xFF171C1F;
    private static final int M_CARD = 0xFF1A1F27, M_CARD_EDGE = 0xFF2C343E, M_SLOT = 0xFF262931, M_SLOT_EDGE = 0xFF3A414A;
    private static final int M_PURPLE = 0xFF6443A9, M_RED = 0xFFAC2E2F, M_STOP = 0xFF7E2E30;
    private static final int M_GREEN = 0xFF4FCC5D, M_GREEN_LINE = 0xFF57CF69, M_RING = 0xFF3FACEB, M_RING_LINE = 0xFFE3FFFF;
    private static final int M_GREY = 0xFF5C5F6C, M_GREY_LINE = 0xFF858890, M_RULE = 0xFF3E434A, M_LINK = 0xFF3FA6E6;
    private static final int[][] TAB_X = {{317, 470}, {481, 622}, {632, 786}, {797, 955}, {966, 1138}, {1150, 1354}};
    private static final int[][] SLOT_X = {{852, 917}, {935, 1000}, {1019, 1083}, {1102, 1166}, {1186, 1250}, {1270, 1334}};
    private static final int[] STEP_X = {381, 503, 624, 745};
    private static final int[] ROW_Y = {463, 492, 521, 550, 578};

    private int mx(int mockX) {
        return px + Math.round((mockX - 300) * pw / 1070f);
    }

    private int my(int mockY) {
        return py + Math.round((mockY - 25) * ph / 625f);
    }

    private void text(GuiGraphics g, String s, int x, int y, int color, float scale) {
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().scale(scale, scale, 1f);
        g.drawString(font, s, 0, 0, color, false);
        g.pose().popPose();
    }

    private void centered(GuiGraphics g, String s, int x, int y, int color) {
        g.drawString(font, s, x - font.width(s) / 2, y, color, false);
    }

    private static void box(GuiGraphics g, int x0, int y0, int x1, int y1, int fill, int edge) {
        g.fill(x0, y0, x1, y1, edge);
        g.fill(x0 + 1, y0 + 1, x1 - 1, y1 - 1, fill);
    }

    /** A filled disc (no circle primitive in GuiGraphics). */
    private static void disc(GuiGraphics g, int cx, int cy, int r, int color) {
        for (int dy = -r; dy <= r; dy++) {
            int half = (int) Math.round(Math.sqrt(r * r - dy * dy + 0.25));
            g.fill(cx - half, cy + dy, cx + half + 1, cy + dy + 1, color);
        }
    }

    // ------------------------------------------------------------------ Find Match (serverless)

    private static com.battlenexus.core.match.MatchRules.GameType findType = com.battlenexus.core.match.MatchRules.GameType.SINGLES;
    private static com.battlenexus.core.match.MatchRules.LevelRule findLevel = com.battlenexus.core.match.MatchRules.LevelRule.LEVEL_50;
    private int ladderLinkX, ladderLinkY, ladderLinkW;

    private static String findFormat() {
        return findType.name() + "/" + findLevel.name();
    }

    private static String findKey() {
        com.battlenexus.fabric.p2p.Matchmaker m = P2PClient.matchmaker();
        String s = P2PClient.starting() + "|" + P2PClient.unavailable();
        if (m == null) return s;
        var match = m.match();
        return s + "|" + m.state() + "|" + (match == null ? "" : match.stage());
    }

    private void initFind() {
        var m = P2PClient.matchmaker();
        var state = m == null ? com.battlenexus.fabric.p2p.Matchmaker.State.IDLE : m.state();
        boolean searching = state == com.battlenexus.fabric.p2p.Matchmaker.State.SEARCHING;
        boolean playing = state == com.battlenexus.fabric.p2p.Matchmaker.State.PLAYING;
        addRenderableWidget(new Ui.FlatButton(mx(321), my(180), mx(537) - mx(321), my(234) - my(180), findType.displayName + "  ⟳", M_PURPLE, () -> {
            findType = com.battlenexus.core.match.MatchRules.GameType.values()[(findType.ordinal() + 1) % com.battlenexus.core.match.MatchRules.GameType.values().length];
            rebuildWidgets();
        }).idle(M_PURPLE).enabled(!searching && !playing));
        addRenderableWidget(new Ui.FlatButton(mx(562), my(180), mx(795) - mx(562), my(234) - my(180), findLevel.displayName + "  ⟳", M_PURPLE, () -> {
            findLevel = com.battlenexus.core.match.MatchRules.LevelRule.values()[(findLevel.ordinal() + 1) % com.battlenexus.core.match.MatchRules.LevelRule.values().length];
            rebuildWidgets();
        }).idle(M_PURPLE).enabled(!searching && !playing));
        int bx = mx(322), by = my(265), bw = mx(797) - bx, bh = my(326) - by;
        if (searching) {
            addRenderableWidget(new Ui.FlatButton(bx, by, bw, bh, "Stop searching", M_STOP, P2PClient::stop).idle(M_STOP));
        } else if (playing) {
            addRenderableWidget(new Ui.FlatButton(bx, by, bw, bh, "In a match…", M_RED, () -> { }).idle(M_RED).enabled(false));
        } else {
            addRenderableWidget(new Ui.FlatButton(bx, by, bw, bh, P2PClient.starting() ? "Starting…" : "Find a match", M_RED,
                    () -> P2PClient.findMatch(findType, findLevel)).idle(M_RED)
                    .enabled(P2PClient.unavailable() == null && !P2PClient.starting()));
        }
    }

    private void drawFind(GuiGraphics g) {
        var m = P2PClient.matchmaker();
        var match = m == null ? null : m.match();

        // ---- left card: format, button, progress
        box(g, mx(313), my(166), mx(819), my(611), M_CARD, M_CARD_EDGE);
        int current = -1;
        boolean failed = false;
        if (match != null) {
            switch (match.stage()) {
                case CONNECTING -> current = 0;
                case ACCOUNTS -> current = 1;
                case BATTLE -> current = 2;
                case SIGNING -> current = 3;
                case DONE -> current = 4;
                case FAILED -> {
                    failed = true;
                    current = match.peer() == null ? 1 : 2;
                }
            }
        }
        int ty = my(382), r = Math.max(4, my(402) - my(382));
        for (int i = 0; i < 3; i++) {
            int x0 = mx(STEP_X[i]) + r, x1 = mx(STEP_X[i + 1]) - r, mid = (x0 + x1) / 2, t = Math.max(1, r / 4);
            int left = i < current - 1 ? M_GREEN_LINE : i == current - 1 ? M_GREEN_LINE : i == current ? M_RING_LINE : M_GREY_LINE;
            int right = i < current - 1 ? M_GREEN_LINE : i == current - 1 ? M_RING_LINE : M_GREY_LINE;
            if (failed && i >= current - 1) left = right = M_GREY_LINE;
            g.fill(x0, ty - t, mid, ty + t, left);
            g.fill(mid, ty - t, x1, ty + t, right);
        }
        String[][] labels = {{"Connecting"}, {"Accounts", "proven"}, {"Battle"}, {"Signing", "result"}};
        for (int i = 0; i < 4; i++) {
            int x = mx(STEP_X[i]);
            if (i < current) {
                disc(g, x, ty, r, M_GREEN);
                g.drawString(font, "✔", x - font.width("✔") / 2, ty - 4, 0xFFFFFFFF, false);
            } else if (i == current && failed) {
                disc(g, x, ty, r, Ui.BAD);
                g.drawString(font, "✕", x - font.width("✕") / 2, ty - 4, 0xFFFFFFFF, false);
            } else if (i == current) {
                disc(g, x, ty, r, M_RING);
                disc(g, x, ty, r * 3 / 4, M_RING_LINE);
                disc(g, x, ty, r / 2, M_RING);
            } else {
                disc(g, x, ty, r, M_GREY_LINE);
                disc(g, x, ty, r - 1, M_GREY);
            }
            int ly = my(418);
            for (String l : labels[i]) {
                centered(g, l, x, ly, i <= current && !(failed && i == current) ? 0xFFFFFFFF : Ui.MUTED);
                ly += 10;
            }
        }
        String line;
        String why = P2PClient.unavailable();
        if (match != null && match.peer() != null && current >= 2 && current <= 4) {
            line = (current == 4 ? "Played: " : "Playing: ") + match.peer().name() + "  ·  account verified by Mojang";
        } else if (m != null && !m.status().isEmpty()) {
            line = m.status();
        } else if (why != null) {
            line = why;
        } else {
            line = "Pick a format and press Find a match.";
        }
        String clipped = Ui.clip(font, line, mx(803) - mx(322));
        centered(g, clipped, mx(563), my(490), 0xFFFFFFFF);
        g.fill(mx(322), my(541), mx(803), my(541) + 1, M_RULE);
        g.drawCenteredString(font, Component.literal("No server needed: you stay in your own world.")
                .withStyle(net.minecraft.ChatFormatting.ITALIC), mx(563), my(566), 0xFFC4C9D2);

        // ---- right top card: your results and team
        box(g, mx(835), my(166), mx(1354), my(352), M_CARD, M_CARD_EDGE);
        text(g, "Your results", mx(853), my(179), 0xFFFFFFFF, 1.25f);
        RatingReplay.Standing me = P2PClient.ownStanding(findFormat());
        String rating = me == null ? "—" : Math.round(me.rating().rating()) + " ±" + Math.round(2 * me.rating().deviation());
        String wl = me == null ? "0 W · 0 L" : me.wins() + " W · " + me.losses() + " L";
        float big = Math.max(1f, (my(240) - my(213)) / 7f);
        text(g, rating, mx(855), my(212), 0xFFFFFFFF, big);
        g.fill(mx(1076), my(207), mx(1076) + 1, my(246), 0xFFFFFFFF);
        text(g, wl, mx(1125), my(212), 0xFFFFFFFF, big);
        g.drawString(font, "Your team:", mx(853), my(266), 0xFFFFFFFF, false);
        for (int i = 0; i < 6; i++) {
            int x0 = mx(SLOT_X[i][0]), x1 = mx(SLOT_X[i][1]), y0 = my(288), y1 = my(355);
            g.fill(x0, y0, x1, y1, M_SLOT_EDGE);
            g.fill(x0 + 1, y0 + 1, x1 - 1, y1 - 2, M_SLOT);
            Pokemon p = party(i);
            if (p != null) g.renderItem(PokemonItem.from(p), (x0 + x1) / 2 - 8, (y0 + y1) / 2 - 8);
        }

        // ---- right bottom card: the public ladder
        box(g, mx(835), my(369), mx(1354), my(611), M_CARD, M_CARD_EDGE);
        text(g, "Ladder · " + findType.displayName + " " + findLevel.displayName, mx(852), my(391), 0xFFFFFFFF, 1.25f);
        ladderLinkW = 0;
        String base = P2PClient.ladderBase();
        if (base.isEmpty()) {
            g.drawString(font, "The public ladder isn't set up in this build.", mx(852), my(440), Ui.MUTED, false);
            return;
        }
        int hy = my(426);
        centered(g, "#", mx(866), hy, Ui.MUTED);
        g.drawString(font, "Player", mx(933), hy, Ui.MUTED, false);
        g.drawString(font, "Rating", mx(1142), hy, Ui.MUTED, false);
        g.drawString(font, "W / L", mx(1247), hy, Ui.MUTED, false);
        g.fill(mx(852), my(446), mx(1340), my(446) + 1, M_RULE);
        JsonObject board = P2PClient.ladder(findFormat());
        if (board == null || !board.has("players") || board.getAsJsonArray("players").isEmpty()) {
            g.drawString(font, board == null ? "Loading the ladder…" : "No ranked matches yet.", mx(933), my(463) - 4, Ui.MUTED, false);
        } else {
            JsonArray players = board.getAsJsonArray("players");
            UUID mine = m == null ? null : m.account();
            for (int i = 0; i < Math.min(ROW_Y.length, players.size()); i++) {
                JsonObject p = players.get(i).getAsJsonObject();
                int y = my(ROW_Y[i]) - 4;
                boolean isMe = mine != null && mine.toString().equals(p.get("uuid").getAsString());
                int c = isMe ? Ui.GOLD : 0xFFFFFFFF;
                centered(g, String.valueOf(p.get("rank").getAsInt()), mx(866), y, c);
                Ui.clipped(g, font, p.get("name").getAsString(), mx(933), y, mx(1135) - mx(933), c);
                g.drawString(font, String.valueOf(p.get("rating").getAsLong()), mx(1148), y, c, false);
                g.drawString(font, p.get("wins").getAsInt() + " / " + p.get("losses").getAsInt(), mx(1237), y, c, false);
                if (p.has("flag")) {
                    int fx = mx(1305), fw = font.width("Flagged") + 4;
                    g.fill(fx, y - 2, fx + fw, y + 9, 0xFF4A4F58);
                    g.drawString(font, "Flagged", fx + 2, y, 0xFFE0E3E8, false);
                }
            }
        }
        String link = "Full ladder on the web →";
        ladderLinkW = font.width(link);
        ladderLinkX = mx(1349) - ladderLinkW;
        ladderLinkY = my(600);
        g.drawString(font, link, ladderLinkX, ladderLinkY, M_LINK, false);
        g.fill(ladderLinkX, ladderLinkY + 9, ladderLinkX + ladderLinkW, ladderLinkY + 10, M_LINK);
    }

    private void drawFindStatus(GuiGraphics g, int sy) {
        var m = P2PClient.matchmaker();
        String text;
        int color;
        boolean check = false;
        if (!P2PClient.notice().isEmpty()) {
            text = P2PClient.notice();
            color = P2PClient.noticeError() ? Ui.BAD : Ui.MUTED;
        } else if (m != null && m.state() == com.battlenexus.fabric.p2p.Matchmaker.State.DONE && m.published()) {
            text = "Result signed by both players and published.";
            color = M_GREEN;
            check = true;
        } else if (m != null && m.state() == com.battlenexus.fabric.p2p.Matchmaker.State.FAILED) {
            text = m.status();
            color = Ui.BAD;
        } else {
            text = "Ranked online with nothing hosted: results are signed by both players' Minecraft accounts.";
            color = Ui.MUTED;
        }
        text = Ui.clip(font, text, pw - 40);
        int w = font.width(text) + (check ? 12 : 0);
        int x = px + (pw - w) / 2;
        if (check) {
            disc(g, x + 4, sy + 6, 5, M_GREEN);
            g.drawString(font, "✔", x + 4 - font.width("✔") / 2, sy + 2, 0xFFFFFFFF, false);
            x += 12;
        }
        g.drawString(font, text, x, sy + 3, color, false);
    }

    // ------------------------------------------------------------------ frame

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt) {
        super.renderBackground(g, mx, my, pt);
        // Panel, title bar and title as in the mockup.
        g.fill(px - 2, py - 2, px + pw + 2, py + ph + 2, M_EDGE);
        g.fill(px, py, px + pw, py + ph, M_PANEL);
        g.fill(px, py, px + pw, my(92), M_TITLE);
        int logo = my(85) - my(30);
        g.pose().pushPose();
        g.pose().translate(mx(318), my(30), 0);
        g.pose().scale(logo / 16f, logo / 16f, 1f);
        g.renderItem(Ui.item("cobblemon:poke_ball"), 0, 0);
        g.pose().popPose();
        float titleScale = (my(75) - my(40)) / 7f;
        g.pose().pushPose();
        g.pose().translate(mx(395), my(40), 0);
        g.pose().scale(titleScale, titleScale, 1f);
        g.drawString(font, "Battle Nexus", 0, 0, 0xFFFFFFFF, true);
        g.pose().popPose();
        String who;
        int whoColor;
        if (!OnlineClient.configured()) {
            // Serverless: you're whoever is signed in to Minecraft; nothing to connect to until Find Match.
            who = "● " + net.minecraft.client.Minecraft.getInstance().getUser().getName();
            whoColor = Ui.MUTED;
        } else if (OnlineClient.loggedIn()) {
            who = "● " + OnlineClient.myName() + (OnlineClient.visiting() ? " · visiting" : "");
            whoColor = Ui.GOOD;
        } else {
            who = "● Connecting…";
            whoColor = Ui.WARN;
        }
        g.drawString(font, who, mx(1300) - font.width(who), (my(35) + my(78)) / 2 - 4, whoColor, false);
        switch (view()) {
            case 0 -> drawPlay(g);
            case 2 -> drawRankings(g);
            case 3 -> drawHistory(g);
            case FIND_TAB -> drawFind(g);
            default -> { }
        }
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        if (tab == 1) drawTeam(g, mx, my);
        if (tab == PRACTICE_TAB) drawPractice(g, mx, my);
        // Status bar
        int top = my(621), bottom = my(644);
        g.fill(mx(314), top, mx(1356), bottom, M_STATUS);
        int sy = (top + bottom) / 2 - 4 - 3;
        if (view() == FIND_TAB) {
            drawFindStatus(g, sy);
            return;
        }
        boolean local = !notice.isEmpty() && (tab == 1 || tab == PRACTICE_TAB);
        String text = local ? notice : tab == PRACTICE_TAB ? "Practice works offline: no ratings, nothing reported." : OnlineClient.status();
        boolean err = local ? noticeError : tab != PRACTICE_TAB && OnlineClient.statusError();
        Ui.clipped(g, font, text, px + 8, sy + 3, pw - 16, err ? Ui.BAD : Ui.MUTED);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        if (view() == FIND_TAB && ladderLinkW > 0 && Ui.inside(mx, my, ladderLinkX, ladderLinkY - 2, ladderLinkW, 12)) {
            net.minecraft.client.gui.screens.ConfirmLinkScreen.confirmLinkNow(this, P2PClient.ladderBase());
            return true;
        }
        return tab == 1 && clickTeam(mx, my);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        int step = dy > 0 ? -1 : 1;
        switch (view()) {
            case 0 -> {
                friendScroll = Math.max(0, friendScroll + step);
                rebuildWidgets();
            }
            case 1 -> regScroll = Math.max(0, regScroll + step);
            case 3 -> histScroll = Math.max(0, histScroll + step);
            default -> { }
        }
        return true;
    }
}
