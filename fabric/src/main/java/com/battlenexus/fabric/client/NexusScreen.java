package com.battlenexus.fabric.client;

import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.client.ui.Skin;
import com.battlenexus.fabric.client.ui.Ui;
import com.battlenexus.fabric.menu.Labels;
import com.battlenexus.fabric.net.NexusPayloads;
import com.battlenexus.fabric.practice.PracticeTeams;
import com.battlenexus.fabric.registration.TeamBook;
import com.cobblemon.mod.common.client.gui.PokemonGuiUtilsKt;
import com.cobblemon.mod.common.client.gui.ProfileTransformType;
import com.cobblemon.mod.common.client.render.models.blockbench.FloatingState;
import com.cobblemon.mod.common.item.PokemonItem;
import com.cobblemon.mod.common.pokemon.RenderablePokemon;
import com.cobblemon.mod.common.pokemon.Species;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import org.joml.Quaternionf;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The Battle Nexus screen (key N, or right-click the Registrar), laid out like the redesign
 * (design page "Battle Nexus UI redesign"): a header with five tabs (Battle, Team, Practice, Rankings,
 * History) over dark cards with one accent colour.
 *
 * <p>Everything is drawn in code. Coordinates are design pixels on a 1280 x 720 page; {@link #mx}/{@link #my}
 * map them onto the panel at any GUI scale, and {@link #sc} picks a pixel-exact text scale for a design size.
 */
public final class NexusScreen extends Screen {
    private static final String[] TABS = {"Battle", "Team", "Practice", "Rankings", "History"};
    public static final int BATTLE_TAB = 0, TEAM_TAB = 1, PRACTICE_TAB = 2, RANKINGS_TAB = 3, HISTORY_TAB = 4;
    private static final int[][] TAB_X = {{262, 330}, {350, 410}, {430, 512}, {532, 620}, {640, 718}};

    // ---- the design's colours: dark neutrals, white, one red ----
    static final int BG = 0xFF0F1115, P1 = 0xFF171A20, P2 = 0xFF1F232B, LINE = 0xFF2C313B, TX = 0xFFF1F3F6, MU = 0xFF9BA3B0;
    static final int RED = 0xFFE5484D, RED_HOVER = 0xFFEE6A6E, LIGHT = 0xFFECEFF3, INK = 0xFF14161A, HOVER = 0xFF262B34;
    private static final int D_W = 1280, D_H = 720;

    // ---- state kept between openings ----
    private enum Mode { RANKED, FRIENDLY }
    private static Mode mode = Mode.RANKED;
    private static PracticeTeams.Difficulty practiceDifficulty = PracticeTeams.Difficulty.ROOKIE;
    private static String practiceTrainer = "random:ROOKIE";
    private static boolean practiceDoubles;
    private static MatchRules.LevelRule practiceLevel = MatchRules.LevelRule.LEVEL_50;
    /** The trainer of the practice battle in progress, empty when none (from the server). */
    private static String practicing = "";
    private static MatchRules.GameType findType = MatchRules.GameType.SINGLES;
    private static MatchRules.LevelRule findLevel = MatchRules.LevelRule.LEVEL_50;
    private static MatchRules.GameType rankType = MatchRules.GameType.SINGLES;
    private static MatchRules.LevelRule rankLevel = MatchRules.LevelRule.LEVEL_50;
    private static String notice = "";
    private static boolean noticeError;
    private static int historyFilter; // 0 all, 1 ranked, 2 other
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy").withZone(ZoneId.systemDefault());

    private int tab;
    private int px, py, pw, ph;
    private String seenKey = "";
    private final Map<String, ItemStack> icons = new HashMap<>();
    private int mouseX, mouseY;

    // Team
    private String selectedKey;
    private int regScroll;
    private boolean pcMode;
    // History
    private int histScroll;
    // Clickable text
    private int linkX, linkY, linkW;

    public NexusScreen(int tab) {
        super(Component.literal("Battle Nexus"));
        this.tab = Math.max(0, Math.min(TABS.length - 1, tab));
    }

    public static void setPracticing(String trainer) {
        practicing = trainer == null ? "" : trainer;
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

    // ------------------------------------------------------------------ geometry

    private int mx(int x) {
        return px + Math.round(x * pw / (float) D_W);
    }

    private int my(int y) {
        return py + Math.round(y * ph / (float) D_H);
    }

    /** Text scale whose capital letters are about {@code designPx} design pixels tall, kept pixel-exact. */
    private float sc(int designPx) {
        return Skin.crisp(Math.max(0.5f, designPx * ph / (float) D_H / 7f));
    }

    /** A text's width in design pixels at that size. */
    private int dw(String s, int size) {
        return Math.round(font.width(s) * sc(size) * D_W / (float) pw);
    }

    private void text(GuiGraphics g, String s, int x, int y, int size, int color) {
        Skin.text(g, font, s, mx(x), my(y), color, sc(size), false);
    }

    private void textRight(GuiGraphics g, String s, int xRight, int y, int size, int color) {
        text(g, s, xRight - dw(s, size), y, size, color);
    }

    private void textCentre(GuiGraphics g, String s, int xMid, int y, int size, int color) {
        text(g, s, xMid - dw(s, size) / 2, y, size, color);
    }

    /** A text cut to {@code maxW} design pixels. */
    private String fit(String s, int size, int maxW) {
        return Ui.clip(font, s, Math.max(4, (int) (maxW * pw / (float) D_W / sc(size))));
    }

    /** Wrapped lines (at most {@code max}) of {@code size} text within {@code maxW} design pixels. */
    private int para(GuiGraphics g, String s, int x, int y, int size, int maxW, int color, int max) {
        float k = sc(size);
        List<FormattedCharSequence> lines = font.split(Component.literal(s), Math.max(10, (int) (maxW * pw / (float) D_W / k)));
        int lh = Math.round(10 * k * D_H / (float) ph);
        for (int i = 0; i < Math.min(max, lines.size()); i++) {
            g.pose().pushPose();
            g.pose().translate(mx(x), my(y + i * lh), 0);
            g.pose().scale(k, k, 1f);
            g.drawString(font, lines.get(i), 0, 0, color, false);
            g.pose().popPose();
        }
        return Math.min(max, lines.size()) * lh;
    }

    private void card(GuiGraphics g, int x0, int y0, int x1, int y1) {
        Skin.rounded(g, mx(x0), my(y0), mx(x1) - mx(x0), my(y1) - my(y0), P1, LINE, null);
    }

    /** A small pill with the player's aura (Creator, Alpha Tester, Supporter, Builder), in its colour; nothing if none. */
    private void auraBadge(GuiGraphics g, String name, int x, int yMid, int size) {
        com.battlenexus.core.aura.Aura a = Auras.of(name);
        if (a == null) return;
        String t = a.title.toUpperCase(java.util.Locale.ROOT);
        int padX = size, h = size + size;
        int w = dw(t, size) + 2 * padX;
        int col = 0xFF000000 | a.primary;
        Skin.rounded(g, mx(x), my(yMid - h / 2), mx(x + w) - mx(x), my(yMid + h / 2) - my(yMid - h / 2), P2, col, null);
        text(g, t, x + padX, yMid - size / 2, size, col);
    }

    private void label(GuiGraphics g, String s, int x, int y) {
        text(g, s.toUpperCase(java.util.Locale.ROOT), x, y, 10, MU);
    }

    /** A Pokémon slot: a dark box with the icon, an optional red ring. */
    private void slot(GuiGraphics g, int x0, int y0, int size, ItemStack icon, boolean ring) {
        int x = mx(x0), y = my(y0), s = mx(x0 + size) - x;
        Skin.rounded(g, x, y, s, s, P2, ring ? RED : LINE, null);
        if (ring) Skin.outline(g, x + 1, y + 1, s - 2, s - 2, RED);
        item(g, icon, x + s / 2, y + s / 2, s * 7 / 10);
    }

    private Btn btn(int x0, int y0, int x1, int y1, String label, Kind kind, int size, Runnable action) {
        return addRenderableWidget(new Btn(mx(x0), my(y0), mx(x1) - mx(x0), my(y1) - my(y0), label, kind, sc(size), action));
    }

    /** One option button per value; the chosen one white. Returns the right edge. */
    private <T> int options(int x, int y0, int y1, List<T> values, T on, java.util.function.Function<T, String> name,
                            java.util.function.Consumer<T> pick, boolean enabled) {
        for (T v : values) {
            String n = name.apply(v);
            int w = dw(n, 12) + 26;
            btn(x, y0, x + w, y1, n, v.equals(on) ? Kind.SEL : Kind.GHOST, 12, () -> {
                pick.accept(v);
                rebuildWidgets();
            }).enabled(enabled);
            x += w + 6;
        }
        return x;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void init() {
        OnlineClient.setUiOpen(true);
        pw = width - 8;
        ph = Math.round(pw * D_H / (float) D_W);
        if (ph > height - 8) {
            ph = height - 8;
            pw = Math.round(ph * D_W / (float) D_H);
        }
        px = (width - pw) / 2;
        py = (height - ph) / 2;
        linkW = 0;

        for (int i = 0; i < TABS.length; i++) {
            final int t = i;
            btn(TAB_X[i][0], 0, TAB_X[i][1], 64, TABS[i], Kind.TAB, 13, () -> {
                tab = t;
                rebuildWidgets();
            }).selected(i == tab);
        }
        btn(1216, 14, 1252, 50, "×", Kind.GHOST, 16, this::onClose);

        if (!teamsRequested) {
            teamsRequested = true;
            JsonObject get = new JsonObject();
            get.addProperty("op", "get");
            sendTeamEdit(get);
        }
        if (tab == BATTLE_TAB || tab == RANKINGS_TAB) P2PClient.connect();
        switch (tab) {
            case BATTLE_TAB -> initBattle();
            case TEAM_TAB -> initTeam();
            case PRACTICE_TAB -> initPractice();
            case RANKINGS_TAB -> initRankings();
            case HISTORY_TAB -> initHistory();
            default -> { }
        }
        seenKey = dataKey();
    }

    @Override
    public void removed() {
        OnlineClient.setUiOpen(false);
    }

    /** Changes when anything the widgets were built from changes. */
    private String dataKey() {
        return tab + "|" + selectedKey + "|" + selectedSlot + "|" + pcStamp + "|" + practicing + "|" + findKey() + "|" + pcMode;
    }

    @Override
    public void tick() {
        if (!dataKey().equals(seenKey)) rebuildWidgets();
    }

    // ------------------------------------------------------------------ drawing

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float pt) {
        super.renderBackground(g, mouseX, mouseY, pt);
        g.fill(px, py, px + pw, py + ph, BG);
        Skin.outline(g, px - 1, py - 1, pw + 2, ph + 2, LINE);
        // Header: logo, name, the line under the tabs, who you are.
        g.fill(px, my(64), px + pw, my(64) + 1, LINE);
        int lp = Math.max(1, (my(26) - my(0)) / 16);
        logo(g, mx(28), my(32) - 8 * lp, lp);
        Skin.text(g, font, "Battle Nexus", mx(28) + 16 * lp + Math.max(4, mx(12) - mx(0)), my(25), TX, sc(16), false);
        String me = minecraft != null && minecraft.player != null ? minecraft.player.getGameProfile().getName() : "";
        JsonObject st = P2PClient.standing(findFormat());
        textRight(g, me, 1200, 20, 11, TX);
        textRight(g, st == null ? "Unranked" : Math.round(st.get("rating").getAsDouble()) + " rating", 1200, 36, 9, MU);
        switch (tab) {
            case BATTLE_TAB -> drawBattle(g, pt);
            case TEAM_TAB -> drawTeamBack(g);
            case PRACTICE_TAB -> drawPracticeBack(g);
            case RANKINGS_TAB -> drawRankings(g);
            case HISTORY_TAB -> drawHistory(g);
            default -> { }
        }
        drawNotice(g);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float pt) {
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        super.render(g, mouseX, mouseY, pt);
        List<Component> tip = switch (tab) {
            case TEAM_TAB -> drawTeamFront(g, mouseX, mouseY);
            case PRACTICE_TAB -> drawPracticeFront(g, mouseX, mouseY);
            case HISTORY_TAB -> historyTooltip(mouseX, mouseY);
            default -> null;
        };
        if (tip != null) g.renderComponentTooltip(font, tip, mouseX, mouseY);
    }

    /** The Battle Nexus mark: a red and a white pixel chevron clashing, 16 x 16 art pixels of {@code p} screen pixels. */
    private static void logo(GuiGraphics g, int x, int y, int p) {
        for (int row = 3; row < 13; row++) {
            int d = (int) (Math.abs(row - 7.5) - 0.5);
            for (int k = 0; k < 3; k++) {
                int rx = 4 - d + k, wx = 11 + d - k;
                g.fill(x + rx * p, y + row * p, x + (rx + 1) * p, y + (row + 1) * p, RED);
                g.fill(x + wx * p, y + row * p, x + (wx + 1) * p, y + (row + 1) * p, LIGHT);
            }
        }
        for (int row : new int[]{6, 9}) g.fill(x + 7 * p, y + row * p, x + 9 * p, y + (row + 1) * p, RED);
        g.fill(x + 7 * p, y + 7 * p, x + 9 * p, y + 9 * p, LIGHT);
    }

    /** A message from the world or the network, top right under the header. */
    private void drawNotice(GuiGraphics g) {
        String t;
        boolean err;
        if (!P2PClient.notice().isEmpty() && (tab == BATTLE_TAB || tab == RANKINGS_TAB)) {
            t = P2PClient.notice();
            err = P2PClient.noticeError();
        } else if (!notice.isEmpty()) {
            t = notice;
            err = noticeError;
        } else {
            return;
        }
        textRight(g, fit(t, 9, 900), 1252, 70, 9, err ? RED : MU);
    }

    // ------------------------------------------------------------------ Battle (Find Match + friends)

    private static String findFormat() {
        return findType.name() + "/" + findLevel.name();
    }

    private static String findKey() {
        return P2PClient.starting() + "|" + P2PClient.unavailable() + "|" + P2PClient.findState() + "|" + P2PClient.findStage()
                + "|" + friendsKey() + "|" + mode;
    }

    /** What the friend rows' buttons were built from. */
    private static String friendsKey() {
        StringBuilder b = new StringBuilder(P2PClient.friendsReady() ? "r" : "-");
        for (var e : P2PClient.friends()) {
            JsonObject f = e.getAsJsonObject();
            b.append(f.get("uuid").getAsString(), 0, 8).append(f.get("online").getAsBoolean() ? '+' : '-').append(f.has("request") ? "R" : "");
            if (f.has("invite")) b.append(f.getAsJsonObject("invite"));
        }
        JsonObject fm = P2PClient.friendMatch();
        return b + (fm == null ? "" : fm.get("stage").getAsString()) + "|" + selectedFriend;
    }

    private static final int FRIEND_ROWS = 3, FRIEND_Y = 356, FRIEND_PITCH = 40;
    private static UUID selectedFriend;
    private static String addText = "";
    private int friendScroll;
    private EditBox addBox;

    private JsonObject friend(UUID id) {
        if (id == null) return null;
        for (var e : P2PClient.friends()) {
            JsonObject f = e.getAsJsonObject();
            if (f.get("uuid").getAsString().equals(id.toString())) return f;
        }
        return null;
    }

    private boolean friendBusy() {
        JsonObject fm = P2PClient.friendMatch();
        return fm != null && !fm.get("stage").getAsString().equals("DONE") && !fm.get("stage").getAsString().equals("FAILED");
    }

    private void initBattle() {
        String state = P2PClient.findState();
        boolean searching = state.equals("SEARCHING"), playing = state.equals("PLAYING");
        boolean locked = searching || playing;
        // Mode tiles.
        String[][] tiles = {{"Ranked", "Rating on the line. Signed by both players."}, {"Friendly", "Invite a friend. No rating change."},
                {"Practice", "AI trainers, offline. Nothing reported."}};
        for (int i = 0; i < 3; i++) {
            final int t = i;
            int x0 = 652 + i * 204;
            Btn b = btn(x0, 88, x0 + 192, 228, tiles[i][0], Kind.TILE, 18, () -> {
                if (t == 2) tab = PRACTICE_TAB;
                else mode = t == 0 ? Mode.RANKED : Mode.FRIENDLY;
                rebuildWidgets();
            });
            b.desc = tiles[i][1];
            b.descScale = sc(11);
            b.selected((i == 0 && mode == Mode.RANKED) || (i == 1 && mode == Mode.FRIENDLY));
            b.enabled(!locked || i == 2);
        }
        // Rules (used for ranked searches and friend invites alike).
        int x = options(652, 242, 276, List.of(MatchRules.GameType.values()), findType, v -> v.displayName, v -> findType = v, !locked);
        options(x + 10, 242, 276, List.of(MatchRules.LevelRule.values()), findLevel, v -> v == MatchRules.LevelRule.AS_IS ? "Any level" : v.displayName,
                v -> findLevel = v, !locked);

        // Friends: add box, then rows with their own actions.
        boolean ready = P2PClient.unavailable() == null && P2PClient.friendsReady();
        addBox = new EditBox(font, mx(990) + 4, my(302) + (my(330) - my(302) - 8) / 2, mx(1200) - mx(990) - 8, 10, Component.literal("Add friend"));
        addBox.setBordered(false);
        addBox.setMaxLength(16);
        addBox.setValue(addText);
        addBox.setHint(Component.literal("Add friend…").withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
        addBox.setResponder(s -> addText = s);
        addBox.setEditable(ready);
        addRenderableWidget(addBox);
        btn(1206, 302, 1236, 330, "+", Kind.GHOST, 12, this::addFriend).enabled(ready);
        var friends = P2PClient.friends();
        friendScroll = Math.max(0, Math.min(friendScroll, Math.max(0, friends.size() - FRIEND_ROWS)));
        boolean busy = friendBusy();
        for (int i = friendScroll; i < Math.min(friends.size(), friendScroll + FRIEND_ROWS); i++) {
            JsonObject f = friends.get(i).getAsJsonObject();
            UUID id = UUID.fromString(f.get("uuid").getAsString());
            int y0 = FRIEND_Y + (i - friendScroll) * FRIEND_PITCH + 6, y1 = y0 + 28;
            boolean online = f.get("online").getAsBoolean();
            JsonObject inv = f.has("invite") ? f.getAsJsonObject("invite") : null;
            boolean incoming = inv != null && inv.get("incoming").getAsBoolean() && inv.get("ready").getAsBoolean();
            boolean outgoing = inv != null && !inv.get("incoming").getAsBoolean();
            if (f.has("request")) {
                btn(1088, y0, 1162, y1, "Add back", Kind.SEL, 11, () -> P2PClient.friendAction("addback", id)).enabled(ready);
                btn(1168, y0, 1236, y1, "Ignore", Kind.GHOST, 11, () -> P2PClient.friendAction("ignore", id)).enabled(ready);
            } else if (incoming) {
                btn(1088, y0, 1162, y1, "Accept", Kind.SEL, 11, () -> P2PClient.friendAction("accept", id)).enabled(ready && !busy);
                btn(1168, y0, 1236, y1, "Decline", Kind.GHOST, 11, () -> P2PClient.friendAction("decline", id)).enabled(ready);
            } else if (outgoing) {
                btn(1140, y0, 1236, y1, "Take back", Kind.GHOST, 11, () -> P2PClient.friendAction("cancel", id));
            } else if (id.equals(selectedFriend) && !online) {
                btn(1150, y0, 1236, y1, "Remove", Kind.GHOST, 11, () -> {
                    P2PClient.friendAction("remove", id);
                    selectedFriend = null;
                }).enabled(ready);
            } else {
                btn(1160, y0, 1236, y1, "Invite", Kind.GHOST, 11, () -> P2PClient.invite(id, findType, findLevel)).enabled(ready && online && !busy);
            }
        }

        // The big button.
        String sub = (mode == Mode.RANKED ? "Ranked" : "Friendly") + " · " + findType.displayName + " · "
                + (findLevel == MatchRules.LevelRule.AS_IS ? "any level" : findLevel.displayName);
        if (mode == Mode.FRIENDLY) {
            JsonObject sf = friend(selectedFriend);
            boolean can = sf != null && sf.get("online").getAsBoolean() && !sf.has("invite") && !sf.has("request") && ready && !busy;
            Btn b = btn(912, 566, 1252, 632, sf == null ? "Pick a friend" : "Invite " + sf.get("name").getAsString(), Kind.PRIMARY, 20,
                    () -> P2PClient.invite(selectedFriend, findType, findLevel));
            b.sub = sub;
            b.enabled(can);
        } else if (searching) {
            btn(912, 566, 1252, 632, "Stop searching", Kind.GHOST, 18, P2PClient::stop).sub = "Searching · " + sub;
        } else if (playing) {
            btn(912, 566, 1252, 632, "In a match…", Kind.PRIMARY, 18, () -> { }).enabled(false);
        } else {
            Btn b = btn(912, 566, 1252, 632, P2PClient.starting() ? "Starting…" : "Find match", Kind.PRIMARY, 20,
                    () -> P2PClient.findMatch(findType, findLevel));
            b.sub = sub;
            b.enabled(P2PClient.unavailable() == null && !P2PClient.starting());
        }
    }

    private void addFriend() {
        String name = addText.trim();
        if (name.isEmpty()) return;
        P2PClient.addFriend(name);
        addText = "";
        if (addBox != null) addBox.setValue("");
    }

    private void drawBattle(GuiGraphics g, float pt) {
        // Left: who you are, your trainer and partner on a stage.
        String me = minecraft != null && minecraft.player != null ? minecraft.player.getGameProfile().getName() : "You";
        String shownMe = fit(me, 40, 560);
        text(g, shownMe, 28, 92, 40, TX);
        auraBadge(g, me, 28 + dw(shownMe, 40) + 16, 112, 10);
        JsonObject st = P2PClient.standing(findFormat());
        String line = st == null ? "Unranked in " + prettyFormat(findFormat())
                : Math.round(st.get("rating").getAsDouble()) + " ±" + Math.round(2 * st.get("deviation").getAsDouble()) + "  ·  "
                + st.get("wins").getAsInt() + " W · " + st.get("losses").getAsInt() + " L  ·  " + prettyFormat(findFormat());
        text(g, line, 28, 150, 11, MU);
        drawStage(g, pt);

        // Right: modes, rules, friends, progress.
        label(g, "Mode", 652, 72);
        card(g, 652, 290, 1252, 482);
        var friends = P2PClient.friends();
        int on = 0;
        for (var e : friends) if (e.getAsJsonObject().get("online").getAsBoolean() && !e.getAsJsonObject().has("request")) on++;
        label(g, P2PClient.friendsChecked() ? "Friends · " + on + " online" : "Friends", 668, 312);
        Skin.rounded(g, mx(990), my(302), mx(1200) - mx(990), my(330) - my(302), P2, LINE, null);
        String why = P2PClient.unavailable();
        if (why != null || !P2PClient.friendsReady()) {
            String t = why != null ? why : P2PClient.starting() ? "Getting your account's Mojang certificate…" : "Connecting…";
            para(g, t, 668, FRIEND_Y + 12, 10, 560, MU, 3);
        } else if (friends.isEmpty()) {
            para(g, "No friends yet: type a Minecraft name above and press +. They get a request to add you back.", 668, FRIEND_Y + 12, 10, 560, MU, 3);
        }
        for (int i = friendScroll; i < Math.min(friends.size(), friendScroll + FRIEND_ROWS); i++) {
            JsonObject f = friends.get(i).getAsJsonObject();
            int y0 = FRIEND_Y + (i - friendScroll) * FRIEND_PITCH;
            g.fill(mx(668), my(y0), mx(1236), my(y0) + 1, LINE);
            boolean sel = f.get("uuid").getAsString().equals(String.valueOf(selectedFriend));
            if (sel) g.fill(mx(668), my(y0 + 4), mx(668) + Math.max(1, mx(3) - mx(0)), my(y0 + FRIEND_PITCH - 4), RED);
            boolean online = f.get("online").getAsBoolean();
            JsonObject inv = f.has("invite") ? f.getAsJsonObject("invite") : null;
            String status;
            if (f.has("request")) status = "Wants to be friends";
            else if (inv != null && inv.get("incoming").getAsBoolean()) status = "Invites you · " + prettyFormat(inv.get("format").getAsString());
            else if (inv != null) status = "Invite sent…";
            else if (online) status = "Online";
            else status = P2PClient.friendsChecked() ? "Offline" : "Checking…";
            String fname = fit(f.get("name").getAsString(), 12, 380);
            text(g, fname, 680, y0 + 9, 12, online || inv != null ? TX : MU);
            auraBadge(g, f.get("name").getAsString(), 680 + dw(fname, 12) + 10, y0 + 15, 7);
            text(g, fit(status, 9, 380), 680, y0 + 25, 9, inv != null || f.has("request") ? RED : MU);
        }
        if (friends.size() > FRIEND_ROWS) textRight(g, (friendScroll + 1) + "–" + Math.min(friends.size(), friendScroll + FRIEND_ROWS) + " of " + friends.size() + " · scroll", 1236, 470, 8, MU);

        // Progress of the match in hand (ranked search or friend battle).
        drawProgress(g);
    }

    private void drawProgress(GuiGraphics g) {
        String stage, failedAt = "", peer;
        JsonObject fm = P2PClient.friendMatch();
        if (mode == Mode.FRIENDLY && fm != null) {
            stage = fm.get("stage").getAsString();
            peer = fm.has("peer") ? fm.get("peer").getAsString() : "";
        } else {
            stage = P2PClient.findStage();
            failedAt = P2PClient.findFailedDuring();
            peer = P2PClient.findPeer();
        }
        int current = switch (stage) {
            case "CONNECTING" -> 0;
            case "ACCOUNTS" -> 1;
            case "BATTLE" -> 2;
            case "SIGNING" -> 3;
            case "DONE" -> 4;
            case "FAILED" -> switch (failedAt) {
                case "CONNECTING" -> 0;
                case "ACCOUNTS" -> 1;
                case "SIGNING" -> 3;
                default -> 2;
            };
            default -> -1;
        };
        boolean failed = stage.equals("FAILED");
        String[] names = {"Connected", "Accounts proven", "Battle", "Result signed"};
        int x0 = 652, w = 132;
        for (int i = 0; i < 4; i++) {
            int x = x0 + i * (w + 8);
            int c = current < 0 ? LINE : i < current ? LIGHT : i == current ? RED : LINE;
            g.fill(mx(x), my(498), mx(x + w), my(498) + Math.max(1, my(502) - my(498)), c);
            text(g, names[i], x, 508, 9, current >= 0 && i <= current ? TX : MU);
        }
        String line;
        if (failed) {
            line = mode == Mode.FRIENDLY && fm != null ? "Battle ended: " + (fm.has("failure") ? fm.get("failure").getAsString() : "?") : P2PClient.findStatus();
        } else if (!peer.isEmpty() && current >= 2) {
            line = (current == 4 ? "Played " : "Playing ") + peer + " · verified by Mojang";
        } else if (current == 4 && P2PClient.published()) {
            line = "Result signed by both players and published.";
        } else if (!P2PClient.findStatus().isEmpty() && mode == Mode.RANKED) {
            line = P2PClient.findStatus();
        } else if (P2PClient.unavailable() != null) {
            line = P2PClient.unavailable();
        } else {
            line = mode == Mode.RANKED ? "Ranked with nothing hosted: both players' Minecraft accounts sign the result."
                    : "Pick an online friend and invite them. Friendly battles don't change ratings.";
        }
        para(g, line, 652, 532, 10, 240, failed ? RED : MU, 4);
    }

    // ---- your trainer and partner, drawn live ----
    private final FloatingState partnerState = new FloatingState();
    private String partnerFor = null;
    private RenderablePokemon partnerModel;
    private String partnerLabel = "";

    private void drawStage(GuiGraphics g, float pt) {
        int fx0 = mx(60), fx1 = mx(520), fy = my(588);
        Skin.rounded(g, fx0, fy - (my(30) - my(0)) / 2, fx1 - fx0, my(30) - my(0), P1, LINE, null);
        // Partner (the chosen one, else the battle team's first).
        String key = effectivePartner();
        if (!key.equals(partnerFor)) {
            partnerFor = key;
            partnerModel = null;
            partnerLabel = "";
            Registration r = byKey(registrations(), key);
            if (r != null) {
                Species sp = Labels.species(r.snapshot().profile().species());
                if (sp != null) {
                    partnerModel = new RenderablePokemon(sp, new HashSet<>(r.snapshot().profile().aspects()), ItemStack.EMPTY);
                    partnerLabel = sp.getTranslatedName().getString();
                }
            }
        }
        if (partnerModel != null) {
            float s = (my(198) - my(0)) / 33f; // about 60% of your height: a partner beside you
            g.pose().pushPose();
            g.pose().translate(mx(208), my(362), 100);
            g.pose().scale(s, s, s);
            Quaternionf rot = new Quaternionf().rotationXYZ((float) Math.toRadians(13), (float) Math.toRadians(325), 0);
            try {
                PokemonGuiUtilsKt.drawProfilePokemon(partnerModel, g.pose(), rot, com.cobblemon.mod.common.entity.PoseType.PROFILE, partnerState, pt, 20f,
                        ProfileTransformType.SUMMARY, false, 1f, 1f, 1f, 1f, 0f, 0f, 15);
            } catch (RuntimeException ignored) {
                // A model that can't draw in a GUI just doesn't appear.
            }
            g.pose().popPose();
        }
        if (minecraft != null && minecraft.player != null) {
            int scale = Math.max(10, (my(300) - my(0)) / 2);
            InventoryScreen.renderEntityInInventoryFollowsMouse(g, mx(300), my(250), mx(500), my(600), scale, 0.0625f, mouseX, mouseY, minecraft.player);
        }
        String plate = partnerModel == null ? "No partner yet: build a team in the Team tab" : "★ " + partnerLabel + " · partner";
        int w = dw(plate, 11) + 24;
        Skin.rounded(g, mx(60), my(618), mx(60 + w) - mx(60), my(646) - my(618), P2, LINE, null);
        text(g, plate, 72, 627, 11, partnerModel == null ? MU : TX);
    }

    // ------------------------------------------------------------------ Team

    // The PC (party and every box, page by page) comes from the server, which holds it.
    private static JsonObject pcPage;
    private static int pcPageIndex;
    private static int pcStamp;
    private int selectedSlot = -1;
    private boolean pcRequested;
    private static JsonObject teamState;
    private static int shownTeam = -1;
    private boolean teamsRequested;
    private static final int CARD_Y0 = 136, CARD_Y1 = 476, CARD_W = 194, CARD_GAP = 12;
    private static final int REG_Y = 532, REG_SIZE = 46, REG_PITCH = 54, REG_COLS = 22;
    private static final int PC_X = 28, PC_Y = 150, PC_SIZE = 64, PC_PITCH = 74, PC_COLS = 10;

    /** The player's teams from the server. */
    public static void setTeams(String json) {
        try {
            teamState = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            if (shownTeam < 0) shownTeam = teamState.get("active").getAsInt();
            pcStamp++;
        } catch (RuntimeException ignored) {
        }
    }

    private static void sendTeamEdit(JsonObject o) {
        if (ClientPlayNetworking.canSend(NexusPayloads.TeamEdit.TYPE)) ClientPlayNetworking.send(new NexusPayloads.TeamEdit(o.toString()));
    }

    private static List<String> teamKeys(int team) {
        List<String> out = new ArrayList<>();
        if (teamState == null || team < 0) return out;
        var teams = teamState.getAsJsonArray("teams");
        if (team < teams.size()) for (var k : teams.get(team).getAsJsonArray()) out.add(k.getAsString());
        return out;
    }

    private static int activeTeam() { return teamState == null ? 0 : teamState.get("active").getAsInt(); }

    /** The chosen partner's key, or "" (then the battle team's first Pokémon stands behind you). */
    private static String partnerKey() {
        return teamState == null || !teamState.has("partner") ? "" : teamState.get("partner").getAsString();
    }

    /** Who actually stands behind you: the chosen partner, else the battle team's first. */
    private static String effectivePartner() {
        String k = partnerKey();
        if (!k.isEmpty()) return k;
        List<String> t = teamKeys(activeTeam());
        return t.isEmpty() ? "" : t.get(0);
    }

    private static void setTeamKeys(int team, List<String> keys) {
        JsonObject o = new JsonObject();
        o.addProperty("op", "set");
        o.addProperty("team", team);
        JsonArray a = new JsonArray();
        keys.forEach(a::add);
        o.add("keys", a);
        // Show it at once; the server's answer replaces it.
        if (teamState != null) teamState.getAsJsonArray("teams").set(team, a.deepCopy());
        sendTeamEdit(o);
    }

    /** A page of the party or PC from the server. */
    public static void setPcPage(String json) {
        try {
            pcPage = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            pcPageIndex = pcPage.get("page").getAsInt();
            pcStamp++;
        } catch (RuntimeException ignored) {
        }
    }

    private static void requestPage(int page) {
        if (ClientPlayNetworking.canSend(NexusPayloads.RequestPcPage.TYPE)) ClientPlayNetworking.send(new NexusPayloads.RequestPcPage(page));
    }

    private JsonObject pcSlot(int slot) {
        if (pcPage == null) return null;
        for (var e : pcPage.getAsJsonArray("slots")) {
            JsonObject s = e.getAsJsonObject();
            if (s.get("slot").getAsInt() == slot) return s;
        }
        return null;
    }

    private int pcSize() {
        return pcPage == null || pcPage.get("page").getAsInt() == 0 ? 6 : 30;
    }

    private void initTeam() {
        if (!pcRequested) {
            pcRequested = true; // fresh each time the screen opens: boxes change outside it
            requestPage(pcPageIndex);
        }
        boolean teamsReady = teamState != null && ClientPlayNetworking.canSend(NexusPayloads.TeamEdit.TYPE) && !OnlineClient.visiting();
        int shown = Math.max(0, shownTeam);
        if (pcMode) {
            boolean pcReady = pcPage != null && ClientPlayNetworking.canSend(NexusPayloads.RegisterPc.TYPE);
            int pages = pcPage == null ? 1 : pcPage.get("pages").getAsInt();
            btn(28, 88, 64, 122, "<", Kind.GHOST, 13, () -> {
                selectedSlot = -1;
                requestPage(Math.floorMod(pcPageIndex - 1, pages));
            }).enabled(pcReady && pages > 1);
            btn(420, 88, 456, 122, ">", Kind.GHOST, 13, () -> {
                selectedSlot = -1;
                requestPage(Math.floorMod(pcPageIndex + 1, pages));
            }).enabled(pcReady && pages > 1);
            btn(1092, 88, 1252, 122, "Back to teams", Kind.GHOST, 12, () -> {
                pcMode = false;
                rebuildWidgets();
            });
            JsonObject sel = pcSlot(selectedSlot);
            boolean already = sel != null && sel.get("registered").getAsBoolean();
            btn(1012, 566, 1252, 632, already ? "Register again" : "Register", Kind.PRIMARY, 18, () -> {
                if (selectedSlot < 0 || pcPage == null) return;
                showNotice("Registering…", false);
                ClientPlayNetworking.send(new NexusPayloads.RegisterPc(pcPageIndex, selectedSlot));
            }).enabled(pcReady && !OnlineClient.visiting() && sel != null);
            return;
        }
        int x = 28;
        for (int i = 0; i < TeamBook.TEAMS; i++) {
            final int t = i;
            String n = "Team " + (i + 1) + (i == activeTeam() ? " · battle team" : "");
            int w = dw(n, 12) + 26;
            btn(x, 88, x + w, 122, n, i == shown ? Kind.SEL : Kind.GHOST, 12, () -> {
                shownTeam = t;
                rebuildWidgets();
            }).enabled(teamState != null);
            x += w + 6;
        }
        boolean inTeam = selectedKey != null && teamKeys(shown).contains(selectedKey);
        boolean isPartner = selectedKey != null && selectedKey.equals(partnerKey());
        int bx = 1252;
        bx = rightBtn(bx, shown == activeTeam() ? "Battle team ✓" : "Use for battles", shown == activeTeam() ? Kind.GHOST : Kind.PRIMARY, () -> {
            JsonObject o = new JsonObject();
            o.addProperty("op", "use");
            o.addProperty("team", Math.max(0, shownTeam));
            if (teamState != null) teamState.addProperty("active", Math.max(0, shownTeam));
            sendTeamEdit(o);
            rebuildWidgets();
        }, teamsReady && shown != activeTeam());
        bx = rightBtn(bx, "Take out", Kind.GHOST, () -> {
            List<String> keys = new ArrayList<>(teamKeys(Math.max(0, shownTeam)));
            keys.remove(selectedKey);
            setTeamKeys(Math.max(0, shownTeam), keys);
            rebuildWidgets();
        }, teamsReady && inTeam);
        rightBtn(bx, isPartner ? "Unset partner" : "Set partner", Kind.GHOST, () -> {
            JsonObject o = new JsonObject();
            o.addProperty("op", "partner");
            o.addProperty("key", isPartner ? "" : selectedKey);
            if (teamState != null) teamState.addProperty("partner", isPartner ? "" : selectedKey);
            sendTeamEdit(o);
            rebuildWidgets();
        }, teamsReady && selectedKey != null);
        // Registered strip.
        btn(1092, 496, 1236, 522, "Register from PC", Kind.GHOST, 11, () -> {
            pcMode = true;
            rebuildWidgets();
        });
        btn(978, 496, 1086, 522, "Unregister", Kind.GHOST, 11, () -> {
            if (selectedKey != null && ClientPlayNetworking.canSend(NexusPayloads.Unregister.TYPE)) {
                ClientPlayNetworking.send(new NexusPayloads.Unregister(selectedKey));
                selectedKey = null;
                teamsRequested = false; // the server takes the removed one out of every team
                net.minecraft.Util.backgroundExecutor().execute(() -> {
                    try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                    Minecraft.getInstance().execute(() -> requestPage(pcPageIndex));
                });
            }
        }).enabled(selectedKey != null && !OnlineClient.visiting());
    }

    /** A header button ending at {@code xRight}; returns where the next one (to its left) ends. */
    private int rightBtn(int xRight, String label, Kind kind, Runnable action, boolean enabled) {
        int w = dw(label, 12) + 28;
        btn(xRight - w, 88, xRight, 122, label, kind, 12, action).enabled(enabled);
        return xRight - w - 8;
    }

    private int[] cardBox(int i) {
        int x0 = 28 + i * (CARD_W + CARD_GAP);
        return new int[]{x0, CARD_Y0, x0 + CARD_W, CARD_Y1};
    }

    private int regCols() {
        return REG_COLS;
    }

    private void drawTeamBack(GuiGraphics g) {
        if (pcMode) {
            String title = pcPage == null ? "Loading your PC…" : pcPage.get("title").getAsString();
            textCentre(g, title, 242, 96, 13, TX);
            if (pcPage != null) textCentre(g, (pcPageIndex + 1) + " / " + pcPage.get("pages").getAsInt(), 242, 114, 8, MU);
            label(g, "Pick a Pokémon, then Register: it becomes a registered copy you can battle with", 480, 100);
            for (int i = 0; i < pcSize(); i++) {
                int[] b = pcBox(i);
                Skin.rounded(g, mx(b[0]), my(b[1]), mx(b[0] + PC_SIZE) - mx(b[0]), mx(b[0] + PC_SIZE) - mx(b[0]), P2, LINE, null);
            }
            if (OnlineClient.visiting()) text(g, "You are visiting: register Pokémon in your own world.", 28, 600, 10, RED);
            return;
        }
        int shown = Math.max(0, shownTeam);
        List<Registration> regs = registrations();
        List<String> keys = teamKeys(shown);
        for (int i = 0; i < TeamBook.SIZE; i++) {
            int[] b = cardBox(i);
            Registration r = i < keys.size() ? byKey(regs, keys.get(i)) : null;
            boolean sel = r != null && r.key().equals(selectedKey);
            Skin.rounded(g, mx(b[0]), my(b[1]), mx(b[2]) - mx(b[0]), my(b[3]) - my(b[1]), P1, sel ? RED : LINE, null);
            if (sel) Skin.outline(g, mx(b[0]) + 1, my(b[1]) + 1, mx(b[2]) - mx(b[0]) - 2, my(b[3]) - my(b[1]) - 2, RED);
            Skin.rounded(g, mx(b[0] + 10), my(b[1] + 10), mx(b[2] - 10) - mx(b[0] + 10), my(b[1] + 130) - my(b[1] + 10), P2, P2, null);
            textRight(g, String.valueOf(i + 1), b[2] - 18, b[1] + 18, 10, MU);
            if (r == null) {
                textCentre(g, "Empty", (b[0] + b[2]) / 2, b[1] + 64, 11, MU);
                para(g, "Pick a registered Pokémon below to add it.", b[0] + 14, b[1] + 148, 9, CARD_W - 28, MU, 3);
                continue;
            }
            var p = r.snapshot().profile();
            if (r.key().equals(effectivePartner())) text(g, "★ Partner", b[0] + 18, b[1] + 18, 9, RED);
            text(g, fit(Labels.speciesName(p.species()), 15, CARD_W - 28), b[0] + 14, b[1] + 144, 15, TX);
            text(g, fit("Lv " + p.level() + " · " + (p.heldItem() == null ? "no item" : Labels.pretty(p.heldItem())), 9, CARD_W - 28), b[0] + 14, b[1] + 166, 9, MU);
            for (int m = 0; m < Math.min(4, p.moves().size()); m++) {
                int my0 = b[1] + 186 + m * 30;
                Skin.rounded(g, mx(b[0] + 12), my(my0), mx(b[2] - 12) - mx(b[0] + 12), my(my0 + 24) - my(my0), P2, P2, null);
                text(g, fit(Labels.pretty(p.moves().get(m)), 10, CARD_W - 44), b[0] + 20, my0 + 7, 10, TX);
            }
            g.fill(mx(b[0] + 14), my(b[3] - 14), mx(b[0] + 22), my(b[3] - 6), verdictColor(r));
            text(g, fit(Labels.verdict(r.verdict()).getString(), 9, CARD_W - 50), b[0] + 28, b[3] - 15, 9, MU);
        }
        if (teamState == null) para(g, "Loading your teams…", 28, 140, 11, 600, MU, 1);
        card(g, 28, 488, 1252, 632);
        label(g, regs.isEmpty() ? "Registered Pokémon · none yet: press Register from PC" : "Registered Pokémon (" + regs.size() + ") · click to add to this team", 44, 504);
        int cols = Math.min(regCols(), visibleRegCols());
        regScroll = Math.max(0, Math.min(regScroll, Math.max(0, regs.size() - cols)));
        for (int i = regScroll; i < Math.min(regs.size(), regScroll + cols); i++) {
            int x0 = 44 + (i - regScroll) * REG_PITCH;
            Skin.rounded(g, mx(x0), my(REG_Y + 14), mx(x0 + REG_SIZE) - mx(x0), mx(x0 + REG_SIZE) - mx(x0), P2, LINE, null);
        }
        if (regs.size() > cols) textRight(g, "scroll for more", 1236, 612, 8, MU);
    }

    private int visibleRegCols() {
        return (1236 - 44) / REG_PITCH;
    }

    private int[] pcBox(int slot) {
        int x0 = PC_X + (slot % PC_COLS) * PC_PITCH, y0 = PC_Y + (slot / PC_COLS) * PC_PITCH;
        return new int[]{x0, y0};
    }

    private ItemStack pcIcon(JsonObject s) {
        StringBuilder props = new StringBuilder(s.get("species").getAsString());
        for (var a : s.getAsJsonArray("aspects")) props.append(' ').append(a.getAsString());
        return speciesIcon(props.toString());
    }

    private ItemStack regIcon(Registration r) {
        return icons.computeIfAbsent(r.key(), k -> Labels.pokemonIcon(r.snapshot().profile()));
    }

    private List<Component> drawTeamFront(GuiGraphics g, int mouseX, int mouseY) {
        List<Component> tip = null;
        if (pcMode) {
            if (pcPage == null) return null;
            for (var e : pcPage.getAsJsonArray("slots")) {
                JsonObject s = e.getAsJsonObject();
                int slot = s.get("slot").getAsInt();
                if (slot >= pcSize()) continue;
                int[] b = pcBox(slot);
                int x = mx(b[0]), y = my(b[1]), sz = mx(b[0] + PC_SIZE) - x;
                item(g, pcIcon(s), x + sz / 2, y + sz / 2, sz * 7 / 10);
                boolean reg = s.get("registered").getAsBoolean();
                if (reg) Skin.check(g, x + sz - Math.max(7, sz / 4) - 1, y + 1, Math.max(7, sz / 4));
                if (slot == selectedSlot) {
                    Skin.outline(g, x, y, sz, sz, RED);
                    Skin.outline(g, x + 1, y + 1, sz - 2, sz - 2, RED);
                }
                if (Ui.inside(mouseX, mouseY, x, y, sz, sz)) {
                    List<Component> t = new ArrayList<>();
                    t.add(Component.literal(s.get("name").getAsString() + "  Lv. " + s.get("level").getAsInt()));
                    if (s.get("shiny").getAsBoolean()) t.add(Component.literal("Shiny").withStyle(net.minecraft.ChatFormatting.GOLD));
                    t.add(Component.literal(reg ? "Registered (Register again updates the snapshot)" : "Not registered")
                            .withStyle(reg ? net.minecraft.ChatFormatting.GREEN : net.minecraft.ChatFormatting.GRAY));
                    tip = t;
                }
            }
            return tip;
        }
        List<Registration> regs = registrations();
        int shown = Math.max(0, shownTeam);
        List<String> inTeam = teamKeys(shown);
        for (int t = 0; t < Math.min(inTeam.size(), TeamBook.SIZE); t++) {
            Registration r = byKey(regs, inTeam.get(t));
            if (r == null) continue;
            int[] b = cardBox(t);
            int cx = mx((b[0] + b[2]) / 2), cy = my(b[1] + 70);
            item(g, regIcon(r), cx, cy, my(b[1] + 120) - my(b[1] + 20));
            if (Ui.inside(mouseX, mouseY, mx(b[0]), my(b[1]), mx(b[2]) - mx(b[0]), my(b[3]) - my(b[1]))) {
                List<Component> t2 = new ArrayList<>();
                t2.add(Component.literal(Labels.speciesName(r.snapshot().profile().species())).withStyle(net.minecraft.ChatFormatting.WHITE));
                t2.addAll(Labels.registrationLines(r));
                t2.add(Component.literal("Click to select · Take out removes it").withStyle(net.minecraft.ChatFormatting.GRAY));
                tip = t2;
            }
        }
        int cols = Math.min(regCols(), visibleRegCols());
        for (int i = regScroll; i < Math.min(regs.size(), regScroll + cols); i++) {
            Registration r = regs.get(i);
            int x0 = 44 + (i - regScroll) * REG_PITCH;
            int x = mx(x0), y = my(REG_Y + 14), sz = mx(x0 + REG_SIZE) - x;
            item(g, regIcon(r), x + sz / 2, y + sz / 2, sz * 7 / 10);
            g.fill(x + 2, y + sz - 2, x + sz - 2, y + sz, verdictColor(r));
            if (inTeam.contains(r.key())) Skin.check(g, x + sz - Math.max(7, sz / 4) - 1, y + 1, Math.max(7, sz / 4));
            if (r.key().equals(selectedKey)) {
                Skin.outline(g, x, y, sz, sz, RED);
                Skin.outline(g, x + 1, y + 1, sz - 2, sz - 2, RED);
            }
            if (Ui.inside(mouseX, mouseY, x, y, sz, sz)) {
                List<Component> t = new ArrayList<>();
                t.add(Component.literal(Labels.speciesName(r.snapshot().profile().species())).withStyle(net.minecraft.ChatFormatting.WHITE));
                t.addAll(Labels.registrationLines(r));
                if (r.key().equals(effectivePartner())) t.add(Component.literal(partnerKey().isEmpty() ? "★ Partner (your battle team's first)"
                        : "★ Your partner: stands behind you in the VS intro").withStyle(net.minecraft.ChatFormatting.GOLD));
                tip = t;
            }
        }
        return tip;
    }

    private boolean clickTeam(double mouseX, double mouseY) {
        if (pcMode) {
            for (int i = 0; i < pcSize(); i++) {
                int[] b = pcBox(i);
                int x = mx(b[0]), y = my(b[1]), sz = mx(b[0] + PC_SIZE) - x;
                if (Ui.inside(mouseX, mouseY, x, y, sz, sz) && pcSlot(i) != null) {
                    selectedSlot = selectedSlot == i ? -1 : i;
                    rebuildWidgets();
                    return true;
                }
            }
            return false;
        }
        List<Registration> regs = registrations();
        int shown = Math.max(0, shownTeam);
        List<String> inTeam = teamKeys(shown);
        for (int t = 0; t < Math.min(inTeam.size(), TeamBook.SIZE); t++) {
            int[] b = cardBox(t);
            if (Ui.inside(mouseX, mouseY, mx(b[0]), my(b[1]), mx(b[2]) - mx(b[0]), my(b[3]) - my(b[1]))) {
                selectedKey = inTeam.get(t).equals(selectedKey) ? null : inTeam.get(t);
                rebuildWidgets();
                return true;
            }
        }
        int cols = Math.min(regCols(), visibleRegCols());
        for (int i = regScroll; i < Math.min(regs.size(), regScroll + cols); i++) {
            int x0 = 44 + (i - regScroll) * REG_PITCH;
            int x = mx(x0), y = my(REG_Y + 14), sz = mx(x0 + REG_SIZE) - x;
            if (Ui.inside(mouseX, mouseY, x, y, sz, sz)) {
                String k = regs.get(i).key();
                selectedKey = k;
                // Picking a registered Pokémon puts it in the team shown (if there's room).
                if (teamState != null && !OnlineClient.visiting() && !inTeam.contains(k)) {
                    if (inTeam.size() >= TeamBook.SIZE) {
                        showNotice("Team " + (shown + 1) + " is full: select one of its Pokémon and press Take out.", true);
                    } else {
                        List<String> keys = new ArrayList<>(inTeam);
                        keys.add(k);
                        setTeamKeys(shown, keys);
                    }
                }
                rebuildWidgets();
                return true;
            }
        }
        return false;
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

    private static Registration byKey(List<Registration> regs, String key) {
        for (Registration r : regs) if (r.key().equals(key)) return r;
        return null;
    }

    private List<Registration> registrations() {
        var p = minecraft == null ? null : minecraft.player;
        return p == null ? List.of() : NexusServices.localBackend().registrations(p.getUUID());
    }

    // ------------------------------------------------------------------ Practice (trainer select)

    private static final int TR_X = 28, TR_Y = 136, TR_W = 128, TR_H = 140, TR_GAP = 10;

    private void initPractice() {
        boolean canSend = ClientPlayNetworking.canSend(NexusPayloads.StartPractice.TYPE);
        options(28, 88, 122, List.of(PracticeTeams.Difficulty.values()), practiceDifficulty, d -> d.display, d -> {
            practiceDifficulty = d;
            practiceTrainer = "random:" + d.name();
        }, true);
        int x = options(752, 470, 504, List.of(false, true), practiceDoubles, d -> d ? "Doubles" : "Singles", d -> practiceDoubles = d, true);
        options(x + 10, 470, 504, List.of(MatchRules.LevelRule.values()), practiceLevel,
                v -> v == MatchRules.LevelRule.AS_IS ? "Any level" : v.displayName, v -> practiceLevel = v, true);
        if (!practicing.isEmpty()) {
            btn(912, 566, 1236, 632, "Give up and go back", Kind.GHOST, 16, () -> ClientPlayNetworking.send(new NexusPayloads.LeavePractice(true)));
        } else {
            PracticeTeams.Trainer t = PracticeTeams.byId(practiceTrainer);
            Btn b = btn(912, 566, 1236, 632, "Battle", Kind.PRIMARY, 20, () -> {
                showNotice("Starting practice…", false);
                ClientPlayNetworking.send(new NexusPayloads.StartPractice(practiceTrainer, practiceDoubles ? "DOUBLES" : "SINGLES", practiceLevel.name()));
                onClose();
            });
            b.sub = (t == null ? "A random " + practiceDifficulty.display : t.name()) + " · " + (practiceDoubles ? "Doubles" : "Singles");
            b.enabled(canSend && !OnlineClient.visiting() && !teamKeys(activeTeam()).isEmpty());
        }
    }

    private List<PracticeTeams.Trainer> trainerChoices() {
        List<PracticeTeams.Trainer> all = new ArrayList<>();
        all.add(null); // random
        all.addAll(PracticeTeams.of(practiceDifficulty));
        return all.subList(0, Math.min(all.size(), 10));
    }

    private int[] trainerBox(int i) {
        int x0 = TR_X + (i % 5) * (TR_W + TR_GAP), y0 = TR_Y + (i / 5) * (TR_H + TR_GAP);
        return new int[]{x0, y0, x0 + TR_W, y0 + TR_H};
    }

    private void drawPracticeBack(GuiGraphics g) {
        List<PracticeTeams.Trainer> choices = trainerChoices();
        for (int i = 0; i < choices.size(); i++) {
            PracticeTeams.Trainer c = choices.get(i);
            int[] b = trainerBox(i);
            String id = c == null ? "random:" + practiceDifficulty.name() : c.id();
            boolean sel = id.equals(practiceTrainer);
            Skin.rounded(g, mx(b[0]), my(b[1]), mx(b[2]) - mx(b[0]), my(b[3]) - my(b[1]), P1, sel ? RED : LINE, null);
            if (sel) Skin.outline(g, mx(b[0]) + 1, my(b[1]) + 1, mx(b[2]) - mx(b[0]) - 2, my(b[3]) - my(b[1]) - 2, RED);
            if (c == null) textCentre(g, "?", (b[0] + b[2]) / 2, b[1] + 38, 30, MU);
            textCentre(g, fit(c == null ? "Random" : c.name(), 11, TR_W - 12), (b[0] + b[2]) / 2, b[3] - 24, 11, sel ? TX : MU);
        }
        para(g, practiceDifficulty.blurb + " Practice is offline: no rating, nothing reported.", 28, 440, 10, 680, MU, 3);

        card(g, 732, 88, 1252, 632);
        PracticeTeams.Trainer t = PracticeTeams.byId(practiceTrainer);
        label(g, practiceDifficulty.display, 752, 108);
        text(g, fit(t == null ? "Random trainer" : t.name(), 30, 480), 752, 126, 30, TX);
        label(g, t == null ? "Their team" : "Their team", 752, 180);
        if (t == null) {
            StringBuilder names = new StringBuilder("One of: ");
            for (PracticeTeams.Trainer o : PracticeTeams.of(practiceDifficulty)) names.append(names.length() > 8 ? ", " : "").append(o.name());
            para(g, names.toString(), 752, 198, 10, 480, MU, 4);
        } else {
            for (int i = 0; i < t.team().size(); i++) slot(g, 752 + i * 56, 196, 48, ItemStack.EMPTY, false);
        }
        label(g, "Your battle team", 752, 270);
        List<String> mine = teamKeys(activeTeam());
        for (int i = 0; i < TeamBook.SIZE; i++) slot(g, 752 + i * 56, 286, 48, ItemStack.EMPTY, false);
        if (teamState != null && mine.isEmpty()) para(g, "Empty: build your battle team in the Team tab first.", 752, 344, 10, 480, RED, 2);
        if (!practicing.isEmpty()) para(g, "In a practice battle with " + practicing + ".", 752, 530, 10, 480, RED, 2);
    }

    private List<Component> drawPracticeFront(GuiGraphics g, int mouseX, int mouseY) {
        List<Component> tip = null;
        List<PracticeTeams.Trainer> choices = trainerChoices();
        for (int i = 0; i < choices.size(); i++) {
            PracticeTeams.Trainer c = choices.get(i);
            int[] b = trainerBox(i);
            int x = mx(b[0]), y = my(b[1]), w = mx(b[2]) - x, h = my(b[3]) - y;
            if (c != null && !c.team().isEmpty()) item(g, speciesIcon(c.team().get(0).species()), x + w / 2, my(b[1] + 56), my(b[1] + 92) - my(b[1] + 20));
            if (Ui.inside(mouseX, mouseY, x, y, w, h)) tip = List.of(Component.literal(c == null ? "A random " + practiceDifficulty.display + " trainer" : c.name()));
        }
        PracticeTeams.Trainer t = PracticeTeams.byId(practiceTrainer);
        if (t != null) {
            for (int i = 0; i < t.team().size(); i++) {
                PracticeTeams.Mon m = t.team().get(i);
                int x = mx(752 + i * 56), y = my(196), s = mx(752 + i * 56 + 48) - x;
                item(g, speciesIcon(m.species()), x + s / 2, y + s / 2, s * 7 / 10);
                if (Ui.inside(mouseX, mouseY, x, y, s, s)) {
                    tip = new ArrayList<>();
                    tip.add(Component.literal(pretty(m.species())));
                    if (m.item() != null) tip.add(Component.literal("Holds " + pretty(m.item())).withStyle(net.minecraft.ChatFormatting.GRAY));
                    tip.add(Component.literal(String.join(", ", m.moves().stream().map(NexusScreen::pretty).toList())).withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
                }
            }
        }
        List<Registration> regs = registrations();
        List<String> mine = teamKeys(activeTeam());
        for (int i = 0; i < Math.min(mine.size(), TeamBook.SIZE); i++) {
            Registration r = byKey(regs, mine.get(i));
            if (r == null) continue;
            int x = mx(752 + i * 56), y = my(286), s = mx(752 + i * 56 + 48) - x;
            item(g, regIcon(r), x + s / 2, y + s / 2, s * 7 / 10);
            if (r.key().equals(effectivePartner())) {
                Skin.outline(g, x, y, s, s, RED);
                Skin.outline(g, x + 1, y + 1, s - 2, s - 2, RED);
            }
            if (Ui.inside(mouseX, mouseY, x, y, s, s)) {
                List<Component> t2 = new ArrayList<>();
                t2.add(Component.literal(Labels.speciesName(r.snapshot().profile().species())).withStyle(net.minecraft.ChatFormatting.WHITE));
                t2.addAll(Labels.registrationLines(r));
                tip = t2;
            }
        }
        return tip;
    }

    private boolean clickPractice(double mouseX, double mouseY) {
        List<PracticeTeams.Trainer> choices = trainerChoices();
        for (int i = 0; i < choices.size(); i++) {
            int[] b = trainerBox(i);
            if (Ui.inside(mouseX, mouseY, mx(b[0]), my(b[1]), mx(b[2]) - mx(b[0]), my(b[3]) - my(b[1]))) {
                PracticeTeams.Trainer c = choices.get(i);
                practiceTrainer = c == null ? "random:" + practiceDifficulty.name() : c.id();
                rebuildWidgets();
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ Rankings (podium + list + you)

    private void initRankings() {
        int x = options(28, 88, 122, List.of(MatchRules.GameType.values()), rankType, v -> v.displayName, v -> rankType = v, true);
        options(x + 10, 88, 122, List.of(MatchRules.LevelRule.values()), rankLevel, v -> v == MatchRules.LevelRule.AS_IS ? "Any level" : v.displayName,
                v -> rankLevel = v, true);
        btn(932, 566, 1236, 606, "Play ranked", Kind.PRIMARY, 13, () -> {
            tab = BATTLE_TAB;
            mode = Mode.RANKED;
            findType = rankType;
            findLevel = rankLevel;
            rebuildWidgets();
        });
    }

    private void drawRankings(GuiGraphics g) {
        String fmt = rankType.name() + "/" + rankLevel.name();
        card(g, 28, 136, 892, 632);
        card(g, 912, 88, 1252, 632);
        JsonObject board = P2PClient.ladder(fmt);
        UUID mine = P2PClient.account();
        JsonObject meRow = null;
        if (P2PClient.ladderBase().isEmpty()) {
            para(g, "The public ladder isn't set up in this build.", 48, 156, 11, 800, MU, 2);
        } else if (board == null || !board.has("players") || board.getAsJsonArray("players").isEmpty()) {
            para(g, board == null ? "Loading the ladder…" : "No ranked matches yet in " + prettyFormat(fmt) + ".", 48, 156, 11, 800, MU, 2);
        } else {
            JsonArray players = board.getAsJsonArray("players");
            for (var e : players) {
                JsonObject p = e.getAsJsonObject();
                if (mine != null && mine.toString().equals(p.get("uuid").getAsString())) meRow = p;
            }
            // Podium: 2nd, 1st, 3rd.
            int[][] spots = {{1, 64}, {0, 100}, {2, 44}};
            for (int s = 0; s < 3; s++) {
                int idx = spots[s][0];
                if (idx >= players.size()) continue;
                JsonObject p = players.get(idx).getAsJsonObject();
                int x0 = 60 + s * 270, x1 = x0 + 250, base = 340, top = base - spots[s][1];
                textCentre(g, fit(p.get("name").getAsString(), 13, 240), (x0 + x1) / 2, top - 44, 13, TX);
                textCentre(g, p.get("rating").getAsLong() + "", (x0 + x1) / 2, top - 24, 10, MU);
                int body = idx == 0 ? LIGHT : P2;
                Skin.rounded(g, mx(x0), my(top), mx(x1) - mx(x0), my(base) - my(top), body, body, null);
                textCentre(g, String.valueOf(idx + 1), (x0 + x1) / 2, top + 10, 22, idx == 0 ? INK : TX);
                if (p.has("flag")) textCentre(g, "flagged", (x0 + x1) / 2, top + 40, 8, idx == 0 ? INK : RED);
            }
            // Rows 4 to 8.
            text(g, "#", 52, 356, 9, MU);
            text(g, "PLAYER", 100, 356, 9, MU);
            text(g, "RATING", 640, 356, 9, MU);
            text(g, "W / L", 760, 356, 9, MU);
            for (int i = 3; i < Math.min(players.size(), 8); i++) {
                JsonObject p = players.get(i).getAsJsonObject();
                int y = 372 + (i - 3) * 34;
                g.fill(mx(44), my(y), mx(876), my(y) + 1, LINE);
                boolean me = p == meRow;
                int c = me ? TX : MU;
                text(g, String.valueOf(p.get("rank").getAsInt()), 52, y + 12, 11, c);
                text(g, fit(p.get("name").getAsString() + (p.has("flag") ? "  (flagged)" : ""), 11, 520), 100, y + 12, 11, me ? TX : TX);
                text(g, String.valueOf(p.get("rating").getAsLong()), 640, y + 12, 11, c);
                text(g, p.get("wins").getAsInt() + " / " + p.get("losses").getAsInt(), 760, y + 12, 11, c);
            }
            if (meRow != null && meRow.get("rank").getAsInt() > 8) {
                int y = 552;
                Skin.rounded(g, mx(44), my(y), mx(876) - mx(44), my(y + 36) - my(y), P2, P2, null);
                g.fill(mx(44), my(y), mx(44) + Math.max(1, mx(3) - mx(0)), my(y + 36), RED);
                text(g, String.valueOf(meRow.get("rank").getAsInt()), 52, y + 13, 11, TX);
                text(g, fit(meRow.get("name").getAsString() + " (you)", 11, 520), 100, y + 13, 11, TX);
                text(g, String.valueOf(meRow.get("rating").getAsLong()), 640, y + 13, 11, TX);
                text(g, meRow.get("wins").getAsInt() + " / " + meRow.get("losses").getAsInt(), 760, y + 13, 11, TX);
            }
        }
        // You.
        label(g, "Your standing · " + prettyFormat(fmt), 932, 108);
        JsonObject st = P2PClient.standing(fmt);
        text(g, meRow != null ? "#" + meRow.get("rank").getAsInt() : st == null ? "Unranked" : "Not placed", 932, 128, 30, TX);
        int w = st == null ? 0 : st.get("wins").getAsInt(), l = st == null ? 0 : st.get("losses").getAsInt();
        String[][] stats = {{"Rating", st == null ? "—" : String.valueOf(Math.round(st.get("rating").getAsDouble()))},
                {"Uncertainty", st == null ? "—" : "±" + Math.round(2 * st.get("deviation").getAsDouble())},
                {"Record", w + " – " + l}, {"Win rate", w + l == 0 ? "—" : Math.round(100.0 * w / (w + l)) + "%"}};
        for (int i = 0; i < 4; i++) {
            int x0 = 932 + (i % 2) * 156, y0 = 190 + (i / 2) * 82;
            Skin.rounded(g, mx(x0), my(y0), mx(x0 + 148) - mx(x0), my(y0 + 72) - my(y0), P2, P2, null);
            text(g, stats[i][0], x0 + 12, y0 + 12, 9, MU);
            text(g, stats[i][1], x0 + 12, y0 + 34, 18, TX);
        }
        para(g, "Ratings are rebuilt every hour from results both players signed.", 932, 368, 10, 300, MU, 3);
        if (!P2PClient.ladderBase().isEmpty()) {
            String link = "Full ladder on the web →";
            text(g, link, 932, 620, 10, TX);
            linkX = mx(932);
            linkY = my(616);
            linkW = mx(932 + dw(link, 10)) - linkX;
        }
    }

    // ------------------------------------------------------------------ History (match cards)

    /** One finished battle: a hosted/LAN match record or a serverless receipt. */
    private record HistoryRow(String opponent, boolean won, boolean draw, Instant when, String format, int turns, boolean ranked) {}

    private List<HistoryRow> historyRows() {
        var p = minecraft == null ? null : minecraft.player;
        if (p == null) return List.of();
        List<HistoryRow> rows = new ArrayList<>();
        for (MatchRecord r : NexusServices.history().history(p.getUUID())) {
            String outcome = r.outcomeFor(p.getUUID());
            rows.add(new HistoryRow(r.opponentOf(p.getUUID()).map(MatchRecord.Participant::name).orElse("?"), "WIN".equals(outcome),
                    !"WIN".equals(outcome) && !"LOSS".equals(outcome), r.endedAt(), r.rules().displayName(), r.turns(), false));
        }
        for (var e : P2PClient.history()) {
            JsonObject h = e.getAsJsonObject();
            String res = h.get("result").getAsString();
            rows.add(new HistoryRow(h.get("opponent").getAsString(), res.equals("W"), res.equals("D"), Instant.ofEpochMilli(h.get("at").getAsLong()),
                    prettyFormat(h.get("format").getAsString()), h.get("turns").getAsInt(), true));
        }
        rows.sort(Comparator.comparing(HistoryRow::when).reversed());
        if (historyFilter == 1) rows.removeIf(r -> !r.ranked());
        if (historyFilter == 2) rows.removeIf(HistoryRow::ranked);
        return rows;
    }

    private static final int HIST_TOP = 136, HIST_H = 78, HIST_PITCH = 90, HIST_ROWS = 5;

    private void initHistory() {
        options(28, 88, 122, List.of(0, 1, 2), historyFilter, i -> new String[]{"All", "Ranked", "Other"}[i], i -> {
            historyFilter = i;
            histScroll = 0;
        }, true);
    }

    private void drawHistory(GuiGraphics g) {
        List<HistoryRow> rows = historyRows();
        int w = 0, l = 0;
        for (int i = 0; i < Math.min(10, rows.size()); i++) {
            if (rows.get(i).won()) w++;
            else if (!rows.get(i).draw()) l++;
        }
        textRight(g, "Last " + Math.min(10, rows.size()) + ":  " + w + " W · " + l + " L", 1252, 100, 11, MU);
        if (rows.isEmpty()) {
            para(g, "No battles yet.", 28, HIST_TOP + 8, 11, 600, MU, 1);
            return;
        }
        histScroll = Math.max(0, Math.min(histScroll, Math.max(0, rows.size() - HIST_ROWS)));
        for (int i = histScroll; i < Math.min(rows.size(), histScroll + HIST_ROWS); i++) {
            HistoryRow r = rows.get(i);
            int y0 = HIST_TOP + (i - histScroll) * HIST_PITCH;
            card(g, 28, y0, 1252, y0 + HIST_H);
            String res = r.draw() ? "DRAW" : r.won() ? "WIN" : "LOSS";
            int bx0 = 46, bx1 = 118, by0 = y0 + 24, by1 = y0 + 54;
            if (r.won()) Skin.rounded(g, mx(bx0), my(by0), mx(bx1) - mx(bx0), my(by1) - my(by0), LIGHT, LIGHT, null);
            else Skin.rounded(g, mx(bx0), my(by0), mx(bx1) - mx(bx0), my(by1) - my(by0), P1, r.draw() ? MU : RED, null);
            textCentre(g, res, (bx0 + bx1) / 2, by0 + 9, 12, r.won() ? INK : r.draw() ? MU : RED);
            text(g, fit(r.opponent(), 15, 420), 142, y0 + 22, 15, TX);
            text(g, (r.ranked() ? "Ranked " : "") + r.format() + " · " + DATE.format(r.when()), 142, y0 + 46, 10, MU);
            textRight(g, r.turns() + " turns", 1232, y0 + 22, 13, TX);
            textRight(g, r.ranked() ? "Signed by both players" : "Played on a server", 1232, y0 + 46, 9, MU);
        }
        if (rows.size() > HIST_ROWS) textRight(g, (histScroll + 1) + "–" + Math.min(rows.size(), histScroll + HIST_ROWS) + " of " + rows.size() + " · scroll", 1252, 590, 9, MU);
    }

    private List<Component> historyTooltip(int mouseX, int mouseY) {
        List<HistoryRow> rows = historyRows();
        for (int i = histScroll; i < Math.min(rows.size(), histScroll + HIST_ROWS); i++) {
            int y0 = HIST_TOP + (i - histScroll) * HIST_PITCH;
            if (Ui.inside(mouseX, mouseY, mx(28), my(y0), mx(1252) - mx(28), my(y0 + HIST_H) - my(y0))) {
                HistoryRow r = rows.get(i);
                return List.of(Component.literal("vs " + r.opponent()), Component.literal(r.format() + " · " + r.turns() + " turns")
                        .withStyle(net.minecraft.ChatFormatting.GRAY));
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ input

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (tab == RANKINGS_TAB && linkW > 0 && !P2PClient.ladderBase().isEmpty() && Ui.inside(mouseX, mouseY, linkX, linkY - 2, linkW, 13)) {
            ConfirmLinkScreen.confirmLinkNow(this, P2PClient.ladderBase());
            return true;
        }
        if (tab == BATTLE_TAB) return clickFriend(mouseX, mouseY);
        if (tab == TEAM_TAB) return clickTeam(mouseX, mouseY);
        if (tab == PRACTICE_TAB) return clickPractice(mouseX, mouseY);
        return false;
    }

    private boolean clickFriend(double mouseX, double mouseY) {
        var friends = P2PClient.friends();
        for (int i = friendScroll; i < Math.min(friends.size(), friendScroll + FRIEND_ROWS); i++) {
            int y0 = FRIEND_Y + (i - friendScroll) * FRIEND_PITCH;
            if (Ui.inside(mouseX, mouseY, mx(668), my(y0), mx(1080) - mx(668), my(y0 + FRIEND_PITCH) - my(y0))) {
                UUID id = UUID.fromString(friends.get(i).getAsJsonObject().get("uuid").getAsString());
                selectedFriend = id.equals(selectedFriend) ? null : id;
                if (selectedFriend != null) mode = Mode.FRIENDLY;
                rebuildWidgets();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (tab == BATTLE_TAB && addBox != null && addBox.isFocused()
                && (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER || key == org.lwjgl.glfw.GLFW.GLFW_KEY_KP_ENTER)) {
            addFriend();
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double dx, double dy) {
        int step = dy > 0 ? -1 : 1;
        switch (tab) {
            case BATTLE_TAB -> {
                friendScroll = Math.max(0, friendScroll + step);
                rebuildWidgets();
            }
            case TEAM_TAB -> regScroll = Math.max(0, regScroll + step);
            case HISTORY_TAB -> histScroll = Math.max(0, histScroll + step);
            default -> { }
        }
        return true;
    }

    // ------------------------------------------------------------------ helpers

    /** An item icon centred on (cx, cy), {@code size} pixels across. */
    private static void item(GuiGraphics g, ItemStack stack, int cx, int cy, int size) {
        if (stack == null || stack.isEmpty() || size <= 0) return;
        float s = size / 16f;
        g.pose().pushPose();
        g.pose().translate(cx - size / 2f, cy - size / 2f, 0);
        g.pose().scale(s, s, 1f);
        g.renderItem(stack, 0, 0);
        g.pose().popPose();
    }

    private ItemStack speciesIcon(String species) {
        return icons.computeIfAbsent("species:" + species, s -> {
            try {
                return PokemonItem.from(com.cobblemon.mod.common.api.pokemon.PokemonProperties.Companion.parse(species));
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
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1).toLowerCase());
        }
        return b.toString();
    }

    /** "SINGLES/LEVEL_50" → "Singles Level 50". */
    static String prettyFormat(String format) {
        StringBuilder b = new StringBuilder();
        for (String part : format.split("/")) {
            if (b.length() > 0) b.append(' ');
            b.append(pretty(part));
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ the one button widget, in the design's styles

    enum Kind { PRIMARY, SEL, GHOST, TAB, TILE }

    static final class Btn extends AbstractButton {
        private final Runnable action;
        private final Kind kind;
        private final float scale;
        private boolean selected;
        String sub;
        String desc;
        float descScale = 1f;

        Btn(int x, int y, int w, int h, String label, Kind kind, float scale, Runnable action) {
            super(x, y, w, h, Component.literal(label));
            this.kind = kind;
            this.scale = scale;
            this.action = action;
        }

        Btn selected(boolean s) {
            this.selected = s;
            return this;
        }

        Btn enabled(boolean e) {
            this.active = e;
            return this;
        }

        @Override
        public void onPress() {
            action.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float pt) {
            int x = getX(), y = getY(), w = getWidth(), h = getHeight();
            Font f = Minecraft.getInstance().font;
            boolean hover = active && isHoveredOrFocused();
            String label = getMessage().getString();
            switch (kind) {
                case TAB -> {
                    int c = selected || hover ? TX : MU;
                    float k = Skin.crisp(scale);
                    int tw = Math.round(f.width(label) * k);
                    Skin.text(g, f, label, x + (w - tw) / 2, y + (h - Math.round(7 * k)) / 2, c, scale, false);
                    if (selected) g.fill(x, y + h - 2, x + w, y + h, RED);
                    return;
                }
                case TILE -> {
                    Skin.rounded(g, x, y, w, h, hover ? HOVER : P1, selected ? RED : LINE, null);
                    if (selected) Skin.outline(g, x + 1, y + 1, w - 2, h - 2, RED);
                    float k = Skin.crisp(scale), ks = Skin.crisp(descScale);
                    int pad = Math.max(4, w / 14);
                    int dy = y + h - pad;
                    List<FormattedCharSequence> lines = desc == null ? List.of() : f.split(Component.literal(desc), Math.max(10, (int) ((w - 2 * pad) / ks)));
                    int lh = Math.round(10 * ks);
                    dy -= lines.size() * lh;
                    for (int i = 0; i < lines.size(); i++) {
                        g.pose().pushPose();
                        g.pose().translate(x + pad, dy + i * lh, 0);
                        g.pose().scale(ks, ks, 1f);
                        g.drawString(f, lines.get(i), 0, 0, MU, false);
                        g.pose().popPose();
                    }
                    Skin.text(g, f, label, x + pad, dy - Math.round(9 * k), active ? TX : MU, scale, false);
                    if (selected) Skin.text(g, f, "SELECTED", x + pad, y + pad, RED, descScale, false);
                    return;
                }
                default -> { }
            }
            int body, edge, fg;
            switch (kind) {
                case PRIMARY -> {
                    body = !active ? 0xFF3A2427 : hover ? RED_HOVER : RED;
                    edge = body;
                    fg = active ? 0xFFFFFFFF : 0xFF9A7E80;
                }
                case SEL -> {
                    body = hover ? 0xFFFFFFFF : LIGHT;
                    edge = body;
                    fg = active ? INK : 0xFF6B7280;
                }
                default -> {
                    body = hover ? HOVER : P2;
                    edge = LINE;
                    fg = active ? TX : 0xFF5E6570;
                }
            }
            Skin.rounded(g, x, y, w, h, body, edge, null);
            float k = Skin.crisp(scale);
            if (sub == null) {
                String l = Ui.clip(f, label, (int) ((w - 8) / k));
                int tw = Math.round(f.width(l) * k);
                Skin.text(g, f, l, x + (w - tw) / 2, y + (h - Math.round(7 * k)) / 2, fg, scale, false);
            } else {
                float ks = Skin.crisp(Math.max(0.5f, scale * 0.5f));
                String l = Ui.clip(f, label, (int) ((w - 8) / k));
                String s = Ui.clip(f, sub, (int) ((w - 8) / ks));
                int total = Math.round(7 * k) + Math.round(3 * k) + Math.round(7 * ks);
                int ty = y + (h - total) / 2;
                Skin.text(g, f, l, x + (w - Math.round(f.width(l) * k)) / 2, ty, fg, scale, false);
                Skin.text(g, f, s, x + (w - Math.round(f.width(s) * ks)) / 2, ty + Math.round(10 * k), fg, ks, false);
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput out) {
            defaultButtonNarrationText(out);
        }
    }
}
