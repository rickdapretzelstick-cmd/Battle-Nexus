package com.battlenexus.fabric.client;

import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.client.ui.Ui;
import com.battlenexus.fabric.client.ui.Skin;
import com.battlenexus.fabric.menu.Labels;
import com.battlenexus.fabric.net.NexusPayloads;
import com.battlenexus.fabric.practice.PracticeTeams;
import com.cobblemon.mod.common.client.CobblemonClient;
import com.cobblemon.mod.common.item.PokemonItem;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The Battle Nexus screen (key N, or right-click the Registrar).
 *
 * <p>It is the UI mockup itself (docs/ui/find-match-mockup.webp): the frame, tabs, cards, buttons, icons
 * and fixed labels are textures cut from it by tools/ui/slice_mockup.py. Only what changes is drawn here:
 * names, numbers, the progress dots, status lines. Coordinates are mockup pixels; {@link #mx}/{@link #my}
 * map them onto the panel at any GUI scale.
 */
public final class NexusScreen extends Screen {
    private static final String[] TABS = {"Play", "Team", "Rankings", "History", "Practice", "Find Match"};
    public static final int PLAY_TAB = 0, TEAM_TAB = 1, RANKINGS_TAB = 2, HISTORY_TAB = 3, PRACTICE_TAB = 4, FIND_TAB = 5;

    // ---- mockup geometry: the panel texture is mockup x 299..1372, y 25..653 ----
    private static final int MOCK_X = 299, MOCK_Y = 25, MOCK_W = 1073, MOCK_H = 628;
    private static final int[][] TAB_X = {{317, 470}, {480, 622}, {632, 786}, {796, 955}, {965, 1139}, {1148, 1355}};
    private static final int[][] SLOT_X = {{852, 917}, {935, 1000}, {1019, 1083}, {1102, 1166}, {1186, 1250}, {1270, 1334}};
    private static final int[] STEP_X = {381, 503, 624, 745};
    private static final int[] ROW_Y = {463, 492, 521, 550, 578};
    // Colours sampled from the mockup.
    private static final int M_GREEN = 0xFF4FCC5D, M_GREEN_LINE = 0xFF57CF69, M_RING_LINE = 0xFFE3FFFF, M_GREY_LINE = 0xFF858890;
    private static final int M_RULE = 0xFF3E434A, M_LINK = 0xFF3FA6E6, M_WIN = 0xFF3FCF4A, M_LOSS = 0xFFE07B39, M_MUTED = 0xFFAEB4BD;

    // ---- state kept between openings ----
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
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM/dd/yyyy").withZone(ZoneId.systemDefault());

    private int tab;
    private int px, py, pw, ph;
    private String seenKey = "";
    private final Map<String, ItemStack> icons = new HashMap<>();

    // Team
    private String selectedKey;
    private int regScroll;
    // History
    private int histScroll;
    // Clickable spots drawn as text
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

    private int mx(int mockX) {
        return px + Math.round((mockX - MOCK_X) * pw / (float) MOCK_W);
    }

    private int my(int mockY) {
        return py + Math.round((mockY - MOCK_Y) * ph / (float) MOCK_H);
    }

    /** The scale that makes the 7-pixel font as tall as {@code mockPx} mockup pixels, kept pixel-exact. */
    private float sc(int mockPx) {
        return Skin.crisp(Math.max(0.5f, mockPx * ph / (float) MOCK_H / 7f));
    }

    /** A gold card heading, its middle on mockup row {@code y}. */
    private void heading(GuiGraphics g, String s, int x, int y) {
        float k = sc(22);
        Ui.text(g, font, s, mx(x), my(y) - Math.round(3.5f * k), Skin.GOLD, k, true);
    }

    private Ui.FlatButton button(int x0, int y0, int x1, int y1, String label, int color, Runnable action) {
        return addRenderableWidget(new Ui.FlatButton(mx(x0), my(y0), mx(x1) - mx(x0), my(y1) - my(y0), label, color, action));
    }

    private int view() {
        return tab;
    }

    @Override
    protected void init() {
        OnlineClient.setUiOpen(true);
        pw = Math.min(width - 12, 470);
        ph = Math.round(pw * MOCK_H / (float) MOCK_W);
        if (ph > height - 12) {
            ph = height - 12;
            pw = Math.round(ph * MOCK_W / (float) MOCK_H);
        }
        px = (width - pw) / 2;
        py = (height - ph) / 2;

        for (int i = 0; i < TABS.length; i++) {
            final int t = i;
            button(TAB_X[i][0] - 1, 92, TAB_X[i][1] + 2, 152, TABS[i], 0, () -> {
                tab = t;
                rebuildWidgets();
            }).baked("tab_" + i + "_off", "tab_" + i + "_on").labelScale(sc(24)).selected(i == tab);
        }
        addRenderableWidget(new HitArea(mx(1316), my(35), mx(1361) - mx(1316), my(79) - my(35), "Close", this::onClose));

        if (view() == PLAY_TAB || view() == FIND_TAB) P2PClient.connect();
        switch (view()) {
            case PLAY_TAB -> initPlay();
            case TEAM_TAB -> initTeam();
            case RANKINGS_TAB -> initRankings();
            case PRACTICE_TAB -> initPractice();
            case FIND_TAB -> initFind();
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
        return tab + "|" + selectedKey + "|" + selectedSlot + "|" + pcStamp + "|" + practicing + "|" + findKey() + "|" + partyKey();
    }

    private static String partyKey() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 6; i++) b.append(party(i) == null ? '-' : '+');
        return b.toString();
    }

    @Override
    public void tick() {
        if (!dataKey().equals(seenKey)) rebuildWidgets();
    }

    // ------------------------------------------------------------------ drawing

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float pt) {
        super.renderBackground(g, mouseX, mouseY, pt);
        Skin.frame(g, font, px, py, pw, ph, my(86) - py, my(156));
        Skin.close(g, mx(1316), my(37), mx(1361) - mx(1316), my(77) - my(37), Ui.inside(mouseX, mouseY, mx(1316), my(35), mx(1361) - mx(1316), my(79) - my(35)));
        switch (view()) {
            case PLAY_TAB -> drawPlay(g);
            case TEAM_TAB -> drawTeamBack(g);
            case RANKINGS_TAB -> drawRankings(g);
            case HISTORY_TAB -> drawHistory(g);
            case PRACTICE_TAB -> drawPracticeBack(g);
            case FIND_TAB -> drawFind(g);
            default -> { }
        }
        drawStatus(g);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float pt) {
        super.render(g, mouseX, mouseY, pt);
        List<Component> tip = switch (view()) {
            case TEAM_TAB -> drawTeamFront(g, mouseX, mouseY);
            case PRACTICE_TAB -> drawPracticeFront(g, mouseX, mouseY);
            case HISTORY_TAB -> historyTooltip(mouseX, mouseY);
            default -> null;
        };
        if (tip != null) g.renderComponentTooltip(font, tip, mouseX, mouseY);
    }

    private void drawStatus(GuiGraphics g) {
        int top = my(622), bottom = my(645);
        int y = (top + bottom) / 2 - 4;
        String text;
        int color;
        boolean check = false;
        if (view() == FIND_TAB || view() == PLAY_TAB) {
            String fs = P2PClient.findState();
            if (!P2PClient.notice().isEmpty()) {
                text = P2PClient.notice();
                color = P2PClient.noticeError() ? Ui.BAD : M_MUTED;
            } else if (view() == PLAY_TAB) {
                text = P2PClient.friendStatus().isEmpty() ? "Friends are found over the internet with nothing hosted: add them by Minecraft name."
                        : P2PClient.friendStatus();
                color = P2PClient.friendStatusError() ? Ui.BAD : M_MUTED;
            } else if (fs.equals("DONE") && P2PClient.published()) {
                text = "Result signed by both players and published.";
                color = M_GREEN;
                check = true;
            } else if (fs.equals("FAILED")) {
                text = P2PClient.findStatus();
                color = Ui.BAD;
            } else {
                text = "Ranked online with nothing hosted: results are signed by both players' Minecraft accounts.";
                color = M_MUTED;
            }
        } else if (!notice.isEmpty()) {
            text = notice;
            color = noticeError ? Ui.BAD : M_MUTED;
        } else {
            text = switch (view()) {
                case TEAM_TAB -> "Register Pokémon on the left. Pick registered ones on the right to build a team: your battle team goes online.";
                case PRACTICE_TAB -> "Practice works offline: no ratings, nothing reported.";
                case RANKINGS_TAB -> "Rebuilt every hour from results both players signed.";
                case HISTORY_TAB -> "Your battles on this computer.";
                default -> "";
            };
            color = M_MUTED;
        }
        int icon = check ? Math.max(8, bottom - top - 4) : 0;
        text = Ui.clip(font, text, mx(1340) - mx(330) - icon);
        int w = font.width(text) + (check ? icon + 4 : 0);
        int x = (mx(320) + mx(1350) - w) / 2;
        if (check) {
            Ui.sprite(g, "icon_check", x, (top + bottom - icon) / 2, icon, icon);
            x += icon + 4;
        }
        g.drawString(font, text, x, y, color, false);
    }

    // ------------------------------------------------------------------ Find Match

    private static String findFormat() {
        return findType.name() + "/" + findLevel.name();
    }

    private static String findKey() {
        return P2PClient.starting() + "|" + P2PClient.unavailable() + "|" + P2PClient.findState() + "|" + P2PClient.findStage()
                + "|" + friendsKey();
    }

    /** What the Play tab's buttons were built from. */
    private static String friendsKey() {
        StringBuilder b = new StringBuilder(P2PClient.friendsReady() ? "r" : "-");
        for (var e : P2PClient.friends()) {
            JsonObject f = e.getAsJsonObject();
            b.append(f.get("uuid").getAsString(), 0, 8).append(f.get("online").getAsBoolean() ? '+' : '-').append(f.has("request") ? "R" : "");
            if (f.has("invite")) b.append(f.getAsJsonObject("invite"));
        }
        JsonObject fm = P2PClient.friendMatch();
        return b + (fm == null ? "" : fm.get("stage").getAsString());
    }

    private void initFind() {
        String state = P2PClient.findState();
        boolean searching = state.equals("SEARCHING"), playing = state.equals("PLAYING");
        button(318, 176, 541, 238, findType.displayName, 0, () -> {
            findType = MatchRules.GameType.values()[(findType.ordinal() + 1) % MatchRules.GameType.values().length];
            rebuildWidgets();
        }).skin("button_purple", 12).icon("icon_cycle").labelScale(sc(26)).enabled(!searching && !playing);
        button(559, 176, 800, 238, findLevel.displayName, 0, () -> {
            findLevel = MatchRules.LevelRule.values()[(findLevel.ordinal() + 1) % MatchRules.LevelRule.values().length];
            rebuildWidgets();
        }).skin("button_purple", 12).icon("icon_cycle").labelScale(sc(26)).enabled(!searching && !playing);
        if (searching) {
            button(318, 261, 801, 332, "Stop searching", 0, P2PClient::stop).skin("button_red_wide", 14).labelScale(sc(28)).tint(0.72f);
        } else if (playing) {
            button(318, 261, 801, 332, "In a match…", 0, () -> { }).skin("button_red_wide", 14).labelScale(sc(28)).enabled(false);
        } else {
            button(318, 261, 801, 332, P2PClient.starting() ? "Starting…" : "Find a match", 0, () -> P2PClient.findMatch(findType, findLevel))
                    .skin("button_red_wide", 14).labelScale(sc(28)).enabled(P2PClient.unavailable() == null && !P2PClient.starting());
        }
    }

    private void drawFind(GuiGraphics g) {
        // Three cards, drawn (they were one picture with the headings baked in).
        Ui.card(g, mx(309), my(163), mx(821) - mx(309), my(613) - my(163));
        Ui.card(g, mx(834), my(165), mx(1357) - mx(834), my(367) - my(165));
        Ui.card(g, mx(834), my(380), mx(1357) - mx(834), my(615) - my(380));
        heading(g, "Your results", 854, 189);
        g.fill(mx(1079), my(208), mx(1079) + 1, my(246), Skin.RULE);
        Ui.text(g, font, "Your team", mx(854), my(270) - Math.round(3.5f * sc(18)), Skin.MUTED, sc(18), true);
        for (int i = 0; i < 6; i++) {
            Skin.slot(g, mx(SLOT_X[i][0]), my(286), mx(SLOT_X[i][1]) - mx(SLOT_X[i][0]), my(352) - my(286), party(i) == null, false, false);
        }
        heading(g, "Ladder · " + findType.displayName + " " + findLevel.displayName, 852, 402);
        float hs = sc(16);
        for (String[] col : new String[][]{{"#", "866"}, {"Player", "934"}, {"Rating", "1142"}, {"W / L", "1222"}}) {
            int cx = mx(Integer.parseInt(col[1]));
            if (col[0].equals("#")) cx -= Math.round(font.width("#") * Skin.crisp(hs) / 2);
            Ui.text(g, font, col[0], cx, my(431) - Math.round(3.5f * hs), Skin.FAINT, hs, false);
        }
        g.fill(mx(852), my(444), mx(1340), my(444) + 1, Skin.RULE);
        String[] steps = {"Connect", "Verify", "Battle", "Sign"};
        String stage = P2PClient.findStage(), peer = P2PClient.findPeer();

        // Progress: connecting → accounts proven → battle → signing result.
        int current = -1;
        boolean failed = false;
        switch (stage) {
            case "CONNECTING" -> current = 0;
            case "ACCOUNTS" -> current = 1;
            case "BATTLE" -> current = 2;
            case "SIGNING" -> current = 3;
            case "DONE" -> current = 4;
            case "FAILED" -> {
                failed = true;
                // The cross goes on the step it actually failed at.
                current = switch (P2PClient.findFailedDuring()) {
                    case "CONNECTING" -> 0;
                    case "ACCOUNTS" -> 1;
                    case "SIGNING" -> 3;
                    case "BATTLE" -> 2;
                    default -> peer.isEmpty() ? 1 : 2;
                };
            }
            default -> { }
        }
        int ty = my(382), d = Math.max(8, mx(46) - mx(0)), r = mx(20) - mx(0), t = Math.max(1, (my(386) - my(378)) / 2);
        for (int i = 0; i < 3; i++) {
            int x0 = mx(STEP_X[i]) + r, x1 = mx(STEP_X[i + 1]) - r, mid = (x0 + x1) / 2;
            int left = i < current ? M_GREEN_LINE : M_GREY_LINE, right = left;
            if (i == current - 1) right = M_RING_LINE;
            if (i == current) left = M_RING_LINE;
            if (failed && i >= current - 1) left = right = M_GREY_LINE;
            g.fill(x0, ty - t, mid, ty + t, left);
            g.fill(mid, ty - t, x1, ty + t, right);
        }
        for (int i = 0; i < 4; i++) {
            int x = mx(STEP_X[i]) - d / 2, y = ty - d / 2;
            if (i < current) {
                Ui.sprite(g, "dot_done", x, y, d, d);
            } else if (i == current && failed) {
                Ui.sprite(g, "dot_pending", x, y, d, d, 1f, 0.38f, 0.38f);
                g.drawCenteredString(font, "✕", x + d / 2, ty - 4, 0xFFFFFFFF);
            } else if (i == current) {
                Ui.sprite(g, "dot_active", x, y, d, d);
            } else {
                Ui.sprite(g, "dot_pending", x, y, d, d);
            }
        }

        for (int i = 0; i < 4; i++) {
            int col = current >= 0 && i <= current ? Skin.TEXT : Skin.MUTED;
            int sw = Math.round(font.width(steps[i]) * Skin.crisp(hs));
            Ui.text(g, font, steps[i], mx(STEP_X[i]) - sw / 2, my(430) - Math.round(3.5f * hs), col, hs, true);
        }
        g.fill(mx(330), my(540), mx(802), my(540) + 1, Skin.RULE);
        String foot = "No server needed: you stay in your world.";
        int fw = Math.round(font.width(foot) * Skin.crisp(hs));
        Ui.text(g, font, Ui.clip(font, foot, mx(800) - mx(330)), mx(563) - Math.min(fw, mx(800) - mx(330)) / 2, my(568) - 4, Skin.FAINT, hs, false);
        String link = "Full ladder on the web →";
        int lw = font.width(link);
        g.drawString(font, link, mx(1345) - lw, my(600) - 4, Skin.LINK, false);
        String line;
        String why = P2PClient.unavailable();
        if (!peer.isEmpty() && current >= 2 && current <= 4) {
            line = (current == 4 ? "Played " : "Playing ") + peer + " · verified by Mojang";
        } else if (!P2PClient.findStatus().isEmpty()) {
            line = P2PClient.findStatus();
        } else if (why != null) {
            line = why;
        } else {
            line = "Pick a format and press Find a match.";
        }
        float ls = sc(16);
        line = Ui.clip(font, line, (int) ((mx(800) - mx(330)) / ls));
        Ui.text(g, font, line, mx(563) - Math.round(font.width(line) * ls / 2), my(494) - Math.round(4 * ls), 0xFFFFFFFF, ls, true);

        // Your results.
        JsonObject me = P2PClient.standing(findFormat());
        String rating = me == null ? "—" : Math.round(me.get("rating").getAsDouble()) + " ±" + Math.round(2 * me.get("deviation").getAsDouble());
        String wl = me == null ? "0 W · 0 L" : me.get("wins").getAsInt() + " W · " + me.get("losses").getAsInt() + " L";
        float big = sc(30);
        Ui.text(g, font, rating, mx(855), my(226) - Math.round(4 * big), 0xFFFFFFFF, big, true);
        Ui.text(g, font, wl, mx(1124), my(226) - Math.round(4 * big), 0xFFFFFFFF, big, true);
        for (int i = 0; i < 6; i++) {
            Pokemon p = party(i);
            if (p == null) continue;
            int x0 = mx(SLOT_X[i][0]), x1 = mx(SLOT_X[i][1]), y0 = my(288), y1 = my(350);
            item(g, PokemonItem.from(p), (x0 + x1) / 2, (y0 + y1) / 2, Math.min(x1 - x0, y1 - y0) - 4);
        }

        // The public ladder.
        drawLadderRows(g, P2PClient.ladder(findFormat()), ROW_Y, 866, 933, 1135, 1142, 1222, 1300);
        linkX = mx(1168);
        linkY = my(595);
        linkW = mx(1350) - linkX;
    }

    /** Ladder rows at the given mockup row centres and columns (#, name, name end, rating, W/L, badge). */
    private void drawLadderRows(GuiGraphics g, JsonObject board, int[] rows, int cRank, int cName, int cNameEnd, int cRating, int cWl, int cBadge) {
        if (P2PClient.ladderBase().isEmpty()) {
            g.drawString(font, "The public ladder isn't set up in this build.", mx(cName), my(rows[0]) - 4, M_MUTED, false);
            return;
        }
        if (board == null || !board.has("players") || board.getAsJsonArray("players").isEmpty()) {
            g.drawString(font, board == null ? "Loading the ladder…" : "No ranked matches yet.", mx(cName), my(rows[0]) - 4, M_MUTED, false);
            return;
        }
        JsonArray players = board.getAsJsonArray("players");
        UUID mine = P2PClient.account();
        for (int i = 0; i < Math.min(rows.length, players.size()); i++) {
            JsonObject p = players.get(i).getAsJsonObject();
            int y = my(rows[i]) - 4;
            boolean isMe = mine != null && mine.toString().equals(p.get("uuid").getAsString());
            int c = isMe ? Ui.GOLD : 0xFFFFFFFF;
            g.drawCenteredString(font, String.valueOf(p.get("rank").getAsInt()), mx(cRank), y, c);
            Ui.clipped(g, font, p.get("name").getAsString(), mx(cName), y, mx(cNameEnd) - mx(cName), c);
            g.drawString(font, String.valueOf(p.get("rating").getAsLong()), mx(cRating), y, c, false);
            g.drawString(font, p.get("wins").getAsInt() + " / " + p.get("losses").getAsInt(), mx(cWl), y, c, false);
            if (p.has("flag")) Ui.sprite(g, "badge_flagged", mx(cBadge), my(rows[i] - 12), mx(cBadge + 56) - mx(cBadge), my(rows[i] + 13) - my(rows[i] - 12));
        }
    }

    // ------------------------------------------------------------------ Play: friends (mockup: Play panel)

    private static final int FRIEND_Y = 222, FRIEND_PITCH = 52, FRIEND_H = 44, FRIEND_ROWS = 6;
    private static UUID selectedFriend;
    private static MatchRules.GameType inviteType = MatchRules.GameType.SINGLES;
    private static MatchRules.LevelRule inviteLevel = MatchRules.LevelRule.LEVEL_50;
    private static String addText = "";
    private int friendScroll;
    private net.minecraft.client.gui.components.EditBox addBox;

    private JsonObject friend(UUID id) {
        if (id == null) return null;
        for (var e : P2PClient.friends()) {
            JsonObject f = e.getAsJsonObject();
            if (f.get("uuid").getAsString().equals(id.toString())) return f;
        }
        return null;
    }

    private void initPlay() {
        boolean ready = P2PClient.unavailable() == null && P2PClient.friendsReady();
        int fh = my(594) - my(552);
        addBox = new net.minecraft.client.gui.components.EditBox(font, mx(345), my(552) + (fh - 8) / 2, mx(730) - mx(345), 10,
                Component.literal("Add a friend by Minecraft name"));
        addBox.setBordered(false);
        addBox.setMaxLength(16);
        addBox.setValue(addText);
        addBox.setHint(Component.literal("Add a friend by Minecraft name").withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
        addBox.setResponder(s -> addText = s);
        addBox.setEditable(ready);
        addRenderableWidget(addBox);
        button(752, 552, 796, 594, "", 0, this::addFriend).skin("button_plus", 10).enabled(ready);

        JsonObject f = friend(selectedFriend);
        if (f == null) {
            selectedFriend = null;
            return;
        }
        UUID id = selectedFriend;
        if (f.has("request")) {
            button(853, 400, 1336, 450, "Add back", 0, () -> P2PClient.friendAction("addback", id))
                    .skin("button_green", 12).labelScale(sc(20)).enabled(ready);
            button(853, 464, 1336, 514, "Ignore", 0, () -> {
                P2PClient.friendAction("ignore", id);
                selectedFriend = null;
            }).skin("button_red", 12).labelScale(sc(20)).enabled(ready);
            return;
        }
        boolean online = f.get("online").getAsBoolean();
        JsonObject inv = f.has("invite") ? f.getAsJsonObject("invite") : null;
        boolean incoming = inv != null && inv.get("incoming").getAsBoolean() && inv.get("ready").getAsBoolean();
        boolean outgoing = inv != null && !inv.get("incoming").getAsBoolean();
        JsonObject fm = P2PClient.friendMatch();
        boolean busy = fm != null && !fm.get("stage").getAsString().equals("DONE") && !fm.get("stage").getAsString().equals("FAILED");
        button(853, 262, 1090, 312, inviteType.displayName, 0, () -> {
            inviteType = MatchRules.GameType.values()[(inviteType.ordinal() + 1) % MatchRules.GameType.values().length];
            rebuildWidgets();
        }).skin("button_purple", 12).icon("icon_cycle").labelScale(sc(18)).enabled(!outgoing && !incoming);
        button(1100, 262, 1336, 312, inviteLevel.displayName, 0, () -> {
            inviteLevel = MatchRules.LevelRule.values()[(inviteLevel.ordinal() + 1) % MatchRules.LevelRule.values().length];
            rebuildWidgets();
        }).skin("button_purple", 12).icon("icon_cycle").labelScale(sc(18)).enabled(!outgoing && !incoming);
        if (outgoing) {
            button(853, 336, 1336, 386, "Take back the invite", 0, () -> P2PClient.friendAction("cancel", id))
                    .skin("button_teal", 12).labelScale(sc(20)).tint(0.72f);
        } else {
            button(853, 336, 1336, 386, "Invite", 0, () -> P2PClient.invite(id, inviteType, inviteLevel))
                    .skin("button_teal", 12).labelScale(sc(20)).enabled(ready && online && !incoming && !busy);
        }
        button(853, 400, 1336, 450, "Accept", 0, () -> P2PClient.friendAction("accept", id))
                .skin("button_green", 12).labelScale(sc(20)).enabled(ready && incoming && !busy);
        button(853, 464, 1336, 514, "Decline", 0, () -> P2PClient.friendAction("decline", id))
                .skin("button_red", 12).labelScale(sc(20)).enabled(ready && incoming);
        button(1180, 552, 1336, 594, "Remove friend", 0, () -> {
            P2PClient.friendAction("remove", id);
            selectedFriend = null;
        }).skin("button_red", 10).labelScale(sc(15)).enabled(ready && inv == null);
    }

    private void addFriend() {
        String name = addText.trim();
        if (name.isEmpty()) return;
        P2PClient.addFriend(name);
        addText = "";
        if (addBox != null) addBox.setValue("");
    }

    private void drawPlay(GuiGraphics g) {
        Ui.card(g, mx(313), my(166), mx(820) - mx(313), my(611) - my(166));
        Ui.card(g, mx(835), my(166), mx(1354) - mx(835), my(611) - my(166));
        Ui.sprite(g, "field", mx(333), my(552), mx(740) - mx(333), my(594) - my(552));
        var friends = P2PClient.friends();
        int on = 0;
        for (var e : friends) if (e.getAsJsonObject().get("online").getAsBoolean() && !e.getAsJsonObject().has("request")) on++;
        float hs = sc(22);
        Ui.text(g, font, P2PClient.friendsChecked() ? "Friends (" + on + " online)" : "Friends", mx(333), my(190) - Math.round(4 * hs), Skin.GOLD, hs, true);
        String why = P2PClient.unavailable();
        if (why != null || !P2PClient.friendsReady()) {
            String t = why != null ? why : P2PClient.starting() ? "Getting your account's Mojang certificate…"
                    : !P2PClient.notice().isEmpty() ? P2PClient.notice() : "Connecting…";
            List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(t), mx(800) - mx(345));
            for (int i = 0; i < lines.size(); i++) g.drawString(font, lines.get(i), mx(345), my(FRIEND_Y) + 4 + i * 10, M_MUTED, false);
            return;
        }
        if (friends.isEmpty()) {
            List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(
                    "No friends yet: type a Minecraft name below and press +. They get a friend request to add you back, then you see each other online."), mx(800) - mx(345));
            for (int i = 0; i < lines.size(); i++) g.drawString(font, lines.get(i), mx(345), my(FRIEND_Y) + 4 + i * 10, M_MUTED, false);
        }
        friendScroll = Math.max(0, Math.min(friendScroll, Math.max(0, friends.size() - FRIEND_ROWS)));
        float ns = sc(18), ss = sc(15);
        for (int i = friendScroll; i < Math.min(friends.size(), friendScroll + FRIEND_ROWS); i++) {
            JsonObject f = friends.get(i).getAsJsonObject();
            int y0 = FRIEND_Y + (i - friendScroll) * FRIEND_PITCH;
            boolean online = f.get("online").getAsBoolean();
            if (f.get("uuid").getAsString().equals(String.valueOf(selectedFriend))) {
                { g.fill(mx(333), my(y0), mx(800), my(y0 + FRIEND_H), 0xFF232C37); g.fill(mx(333), my(y0), mx(333) + 2, my(y0 + FRIEND_H), Skin.GOLD); }
            }
            int ic = mx(364) - mx(345);
            if (online) Ui.sprite(g, "icon_online", mx(345), my(y0 + 12), ic, ic);
            else Ui.sprite(g, "icon_online", mx(345), my(y0 + 12), ic, ic, 0.35f, 0.35f, 0.35f);
            Ui.text(g, font, Ui.clip(font, f.get("name").getAsString(), (int) ((mx(560) - mx(376)) / ns)), mx(376),
                    my(y0 + 22) - Math.round(4 * ns), 0xFFFFFFFF, ns, true);
            String st;
            int col;
            JsonObject inv = f.has("invite") ? f.getAsJsonObject("invite") : null;
            if (f.has("request")) {
                st = "Wants to be friends";
                col = Ui.GOLD;
            } else if (inv != null && inv.get("incoming").getAsBoolean()) {
                st = "Invites you · " + prettyFormat(inv.get("format").getAsString());
                col = Ui.GOLD;
            } else if (inv != null) {
                st = "Invite sent…";
                col = Ui.GOLD;
            } else if (online) {
                st = "Online";
                col = M_GREEN;
            } else {
                st = P2PClient.friendsChecked() ? "Offline" : "Checking…";
                col = M_MUTED;
            }
            int w = Math.round(font.width(st) * ss);
            Ui.text(g, font, st, mx(788) - w, my(y0 + 22) - Math.round(4 * ss), col, ss, true);
        }

        JsonObject f = friend(selectedFriend);
        if (f == null) {
            List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(
                    "Pick a friend to invite them to a battle. Friend battles are casual: they don't go on the ladder."), mx(1336) - mx(853));
            for (int i = 0; i < lines.size(); i++) g.drawString(font, lines.get(i), mx(853), my(200) + i * 10, M_MUTED, false);
            return;
        }
        float ts = sc(24);
        Ui.text(g, font, f.get("name").getAsString(), mx(853), my(192) - Math.round(4 * ts), 0xFFFFFFFF, ts, true);
        if (f.has("request")) {
            float rs = sc(15);
            List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(
                    "Wants to be friends: they added you. Add them back to see each other online and send battle invites."),
                    (int) ((mx(1336) - mx(853)) / rs));
            for (int i = 0; i < lines.size(); i++) {
                g.pose().pushPose();
                g.pose().translate(mx(853), my(222) + i * 10 * rs, 0);
                g.pose().scale(rs, rs, 1f);
                g.drawString(font, lines.get(i), 0, 0, M_MUTED, true);
                g.pose().popPose();
            }
            return;
        }
        boolean online = f.get("online").getAsBoolean();
        JsonObject inv = f.has("invite") ? f.getAsJsonObject("invite") : null;
        String line = online ? "Online" : "Offline: invites need them in a world with the mod";
        if (inv != null && inv.get("incoming").getAsBoolean()) line = "Online · invites you to " + prettyFormat(inv.get("format").getAsString());
        else if (inv != null) line = "Waiting for them to accept " + prettyFormat(inv.get("format").getAsString()) + "…";
        float ls = sc(15);
        Ui.text(g, font, Ui.clip(font, line, (int) ((mx(1336) - mx(853)) / ls)), mx(853), my(230) - Math.round(4 * ls), M_MUTED, ls, true);
        JsonObject fm = P2PClient.friendMatch();
        if (fm != null && fm.has("peer") && fm.get("peer").getAsString().equals(f.get("name").getAsString()) || fm != null && !fm.has("peer")) {
            String stage = fm.get("stage").getAsString();
            String t = switch (stage) {
                case "CONNECTING" -> "Connecting to them…";
                case "ACCOUNTS" -> "Proving both accounts…";
                case "BATTLE", "SIGNING" -> "Battle under way.";
                case "DONE" -> "Battle finished.";
                default -> "Battle ended: " + (fm.has("failure") ? fm.get("failure").getAsString() : "?");
            };
            Ui.clipped(g, font, t, mx(853), my(530), mx(1336) - mx(853), stage.equals("FAILED") ? Ui.BAD : M_MUTED);
        }
    }

    private boolean clickPlay(double mouseX, double mouseY) {
        var friends = P2PClient.friends();
        for (int i = friendScroll; i < Math.min(friends.size(), friendScroll + FRIEND_ROWS); i++) {
            int y0 = FRIEND_Y + (i - friendScroll) * FRIEND_PITCH;
            if (Ui.inside(mouseX, mouseY, mx(333), my(y0), mx(800) - mx(333), my(y0 + FRIEND_H) - my(y0))) {
                UUID id = UUID.fromString(friends.get(i).getAsJsonObject().get("uuid").getAsString());
                selectedFriend = id.equals(selectedFriend) ? null : id;
                rebuildWidgets();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (view() == PLAY_TAB && addBox != null && addBox.isFocused()
                && (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER || key == org.lwjgl.glfw.GLFW.GLFW_KEY_KP_ENTER)) {
            addFriend();
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    // ------------------------------------------------------------------ Team (mockup: Team panel)

    // The left card is a PC: the party and every box, page by page, sent by the server (it holds the PC).
    private static final int PC_X = 333, PC_Y = 236, PC_PITCH_X = 78, PC_PITCH_Y = 60, PC_W = 70, PC_H = 54, PC_COLS = 6;
    private static final int REG_X = 852, REG_Y = 214, REG_PITCH_X = 70, REG_PITCH_Y = 76, REG_W = 64, REG_H = 67;
    private static JsonObject pcPage;
    private static int pcPageIndex;
    private static int pcStamp;
    private int selectedSlot = -1;
    private boolean pcRequested;

    // Premade teams (right card, under the registered Pokémon): pages Team 1–6, six slots each.
    private static final int TEAM_X = 853, TEAM_Y = 430, TEAM_PITCH = 82, TEAM_W = 70, TEAM_H = 67;
    private static JsonObject teamState;
    private static int shownTeam = -1;
    private boolean teamsRequested;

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
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        keys.forEach(a::add);
        o.add("keys", a);
        // Show it at once; the server's answer replaces it.
        if (teamState != null) teamState.getAsJsonArray("teams").set(team, a.deepCopy());
        sendTeamEdit(o);
    }

    private int[] teamBox(int i) {
        int x0 = TEAM_X + i * TEAM_PITCH;
        return new int[]{mx(x0), my(TEAM_Y), mx(x0 + TEAM_W) - mx(x0), my(TEAM_Y + TEAM_H) - my(TEAM_Y)};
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
        if (!teamsRequested) {
            teamsRequested = true;
            JsonObject get = new JsonObject();
            get.addProperty("op", "get");
            sendTeamEdit(get);
        }
        boolean teamsReady = teamState != null && ClientPlayNetworking.canSend(NexusPayloads.TeamEdit.TYPE) && !OnlineClient.visiting();
        int shown = Math.max(0, shownTeam);
        button(853, 378, 903, 416, "<", 0, () -> {
            shownTeam = Math.floorMod(Math.max(0, shownTeam) - 1, com.battlenexus.fabric.registration.TeamBook.TEAMS);
            rebuildWidgets();
        }).skin("button_purple", 10).labelScale(sc(20)).enabled(teamsReady);
        button(1286, 378, 1336, 416, ">", 0, () -> {
            shownTeam = Math.floorMod(Math.max(0, shownTeam) + 1, com.battlenexus.fabric.registration.TeamBook.TEAMS);
            rebuildWidgets();
        }).skin("button_purple", 10).labelScale(sc(20)).enabled(teamsReady);
        button(853, 556, 1090, 598, shown == activeTeam() ? "Battle team" : "Use for battles", 0, () -> {
            JsonObject o = new JsonObject();
            o.addProperty("op", "use");
            o.addProperty("team", Math.max(0, shownTeam));
            if (teamState != null) teamState.addProperty("active", Math.max(0, shownTeam));
            sendTeamEdit(o);
            rebuildWidgets();
        }).skin("button_green", 12).labelScale(sc(20)).enabled(teamsReady && shown != activeTeam());
        boolean isPartner = selectedKey != null && selectedKey.equals(partnerKey());
        button(1170, 176, 1336, 210, isPartner ? "Unset partner" : "Set partner", 0, () -> {
            JsonObject o = new JsonObject();
            o.addProperty("op", "partner");
            o.addProperty("key", isPartner ? "" : selectedKey);
            if (teamState != null) teamState.addProperty("partner", isPartner ? "" : selectedKey);
            sendTeamEdit(o);
            rebuildWidgets();
        }).skin("button_purple", 10).labelScale(sc(17)).enabled(teamsReady && selectedKey != null);
        button(1100, 556, 1336, 598, "Clear team", 0, () -> {
            setTeamKeys(Math.max(0, shownTeam), List.of());
            rebuildWidgets();
        }).skin("button_red", 12).labelScale(sc(20)).enabled(teamsReady && !teamKeys(shown).isEmpty());
        boolean pcReady = pcPage != null && ClientPlayNetworking.canSend(NexusPayloads.RegisterPc.TYPE);
        int pages = pcPage == null ? 1 : pcPage.get("pages").getAsInt();
        button(333, 176, 393, 222, "<", 0, () -> {
            selectedSlot = -1;
            requestPage(Math.floorMod(pcPageIndex - 1, pages));
        }).skin("button_purple", 12).labelScale(sc(22)).enabled(pcReady && pages > 1);
        button(740, 176, 800, 222, ">", 0, () -> {
            selectedSlot = -1;
            requestPage(Math.floorMod(pcPageIndex + 1, pages));
        }).skin("button_purple", 12).labelScale(sc(22)).enabled(pcReady && pages > 1);
        JsonObject sel = pcSlot(selectedSlot);
        boolean already = sel != null && sel.get("registered").getAsBoolean();
        button(333, 556, 560, 598, already ? "Register again" : "Register", 0, () -> {
            if (selectedSlot < 0 || pcPage == null) return;
            showNotice("Registering…", false);
            ClientPlayNetworking.send(new NexusPayloads.RegisterPc(pcPageIndex, selectedSlot));
        }).skin("button_teal", 12).labelScale(sc(20)).enabled(pcReady && !OnlineClient.visiting() && sel != null);
        button(572, 556, 800, 598, "Remove", 0, () -> {
            if (selectedKey != null && ClientPlayNetworking.canSend(NexusPayloads.Unregister.TYPE)) {
                ClientPlayNetworking.send(new NexusPayloads.Unregister(selectedKey));
                selectedKey = null;
                teamsRequested = false; // the server takes the removed one out of every team
                // The "registered" marks change: fetch the page again shortly.
                net.minecraft.Util.backgroundExecutor().execute(() -> {
                    try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                    Minecraft.getInstance().execute(() -> requestPage(pcPageIndex));
                });
            }
        }).skin("button_red", 12).labelScale(sc(20)).enabled(selectedKey != null && !OnlineClient.visiting());
    }

    private int[] pcBox(int slot) {
        int x0 = PC_X + (slot % PC_COLS) * PC_PITCH_X, y0 = PC_Y + (slot / PC_COLS) * PC_PITCH_Y;
        return new int[]{mx(x0), my(y0), mx(x0 + PC_W) - mx(x0), my(y0 + PC_H) - my(y0)};
    }

    private void drawTeamBack(GuiGraphics g) {
        Ui.card(g, mx(313), my(166), mx(820) - mx(313), my(611) - my(166));
        Ui.card(g, mx(835), my(166), mx(1354) - mx(835), my(611) - my(166));
        float hs = sc(22);
        String title = pcPage == null ? "Loading your PC…" : pcPage.get("title").getAsString();
        int tw = Math.round(font.width(title) * hs);
        Ui.text(g, font, title, (mx(393) + mx(740) - tw) / 2, my(199) - Math.round(4 * hs), 0xFFFFFFFF, hs, true);
        if (pcPage != null) {
            String of = (pcPageIndex + 1) + " / " + pcPage.get("pages").getAsInt();
            float os = sc(13);
            Ui.text(g, font, of, (mx(393) + mx(740) - Math.round(font.width(of) * os)) / 2, my(213), M_MUTED, os, true);
        }
        List<Registration> regs = registrations();
        Ui.text(g, font, "Registered (" + regs.size() + ")", mx(853), my(190) - Math.round(4 * hs), Skin.GOLD, hs, true);
        for (int i = 0; i < pcSize(); i++) {
            int[] b = pcBox(i);
            Ui.sprite(g, "slot", b[0], b[1], b[2], b[3]);
        }
        if (pcPage != null && pcPageIndex == 0) {
            List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(
                    "Your party. Use < and > to go through your PC boxes. Pick a Pokémon and press Register."), mx(800) - mx(333));
            for (int i = 0; i < lines.size(); i++) g.drawString(font, lines.get(i), mx(333), my(310) + i * 10, M_MUTED, false);
        }
        if (OnlineClient.visiting()) {
            g.drawString(font, "You are visiting: register Pokémon in your own world.", mx(333), my(536), Ui.WARN, false);
        }
        if (regs.isEmpty()) {
            List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(
                    "Nothing registered yet: pick a Pokémon on the left and press Register."), mx(1340) - mx(853));
            for (int i = 0; i < lines.size(); i++) g.drawString(font, lines.get(i), mx(853), my(230) + i * 10, M_MUTED, false);
        }
        int cols = regCols(), rows = regRows();
        regScroll = Math.max(0, Math.min(regScroll, Math.max(0, (regs.size() + cols - 1) / cols - rows)));
        for (int i = regScroll * cols; i < Math.min(regs.size(), (regScroll + rows) * cols); i++) {
            int[] b = regBox(i);
            Ui.sprite(g, "slot", b[0], b[1], b[2], b[3]);
        }
        if (regs.size() > cols * rows) {
            String more = (regScroll + 1) + " / " + ((regs.size() + cols - 1) / cols - rows + 1) + "  (scroll)";
            float ms = sc(12);
            Ui.text(g, font, more, mx(1160) - Math.round(font.width(more) * ms), my(190) - Math.round(4 * ms), M_MUTED, ms, true);
        }
        // Teams
        int shown = Math.max(0, shownTeam);
        String tt = teamState == null ? "Loading your teams…" : "Team " + (shown + 1) + (shown == activeTeam() ? "  ·  battle team" : "");
        int tw2 = Math.round(font.width(tt) * hs);
        Ui.text(g, font, tt, (mx(903) + mx(1286) - tw2) / 2, my(397) - Math.round(4 * hs), shown == activeTeam() ? Ui.GOLD : 0xFFFFFFFF, hs, true);
        for (int i = 0; i < com.battlenexus.fabric.registration.TeamBook.SIZE; i++) {
            int[] b = teamBox(i);
            Ui.sprite(g, "slot", b[0], b[1], b[2], b[3]);
        }
        if (teamState != null && teamKeys(shown).isEmpty()) {
            List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(regs.isEmpty()
                    ? "Register Pokémon first, then pick them above to build a team."
                    : "Pick registered Pokémon above to put them in this team. Online battles use your battle team."), mx(1336) - mx(853));
            for (int i = 0; i < lines.size(); i++) g.drawString(font, lines.get(i), mx(853), my(510) + i * 10, M_MUTED, false);
        }
    }

    private ItemStack pcIcon(JsonObject s) {
        StringBuilder props = new StringBuilder(s.get("species").getAsString());
        for (var a : s.getAsJsonArray("aspects")) props.append(' ').append(a.getAsString());
        return speciesIcon(props.toString());
    }

    private List<Component> drawTeamFront(GuiGraphics g, int mouseX, int mouseY) {
        List<Component> tip = null;
        if (pcPage != null) {
            for (var e : pcPage.getAsJsonArray("slots")) {
                JsonObject s = e.getAsJsonObject();
                int slot = s.get("slot").getAsInt();
                if (slot >= pcSize()) continue;
                int[] b = pcBox(slot);
                item(g, pcIcon(s), b[0] + b[2] / 2, b[1] + b[3] / 2 - b[3] / 10, Math.min(b[2], b[3]) * 3 / 5);
                boolean reg = s.get("registered").getAsBoolean();
                if (reg) {
                    int c = Math.max(6, b[2] / 4);
                    Ui.sprite(g, "icon_check", b[0] + b[2] - c - 1, b[1] + 1, c, c);
                }
                if (slot == selectedSlot) outline(g, b[0], b[1], b[2], b[3], Skin.GOLD);
                if (Ui.inside(mouseX, mouseY, b[0], b[1], b[2], b[3])) {
                    List<Component> t = new ArrayList<>();
                    t.add(Component.literal(s.get("name").getAsString() + "  Lv. " + s.get("level").getAsInt()));
                    if (s.get("shiny").getAsBoolean()) t.add(Component.literal("Shiny").withStyle(net.minecraft.ChatFormatting.GOLD));
                    t.add(Component.literal(reg ? "Registered (Register again updates the snapshot)" : "Not registered")
                            .withStyle(reg ? net.minecraft.ChatFormatting.GREEN : net.minecraft.ChatFormatting.GRAY));
                    tip = t;
                }
            }
        }
        List<Registration> regs = registrations();
        int cols = regCols(), rows = regRows();
        List<String> inTeam = teamKeys(Math.max(0, shownTeam));
        for (int t = 0; t < inTeam.size(); t++) {
            Registration r = byKey(regs, inTeam.get(t));
            if (r == null) continue;
            int[] b = teamBox(t);
            item(g, icons.computeIfAbsent(r.key(), k -> Labels.pokemonIcon(r.snapshot().profile())), b[0] + b[2] / 2, b[1] + b[3] / 2 - b[3] / 10, Math.min(b[2], b[3]) * 3 / 5);
            g.fill(b[0] + 2, b[1] + b[3] - 2, b[0] + b[2] - 2, b[1] + b[3], verdictColor(r));
            if (r.key().equals(effectivePartner())) Skin.star(g, b[0] + 2, b[1] + 2, Math.max(7, b[2] / 5));
            if (Ui.inside(mouseX, mouseY, b[0], b[1], b[2], b[3])) {
                List<Component> t2 = new ArrayList<>();
                t2.add(Component.literal(Labels.speciesName(r.snapshot().profile().species())).withStyle(net.minecraft.ChatFormatting.WHITE));
                t2.addAll(Labels.registrationLines(r));
                t2.add(Component.literal("Click to take it out of the team").withStyle(net.minecraft.ChatFormatting.GRAY));
                tip = t2;
            }
        }
        for (int i = regScroll * cols; i < Math.min(regs.size(), (regScroll + rows) * cols); i++) {
            Registration r = regs.get(i);
            int[] b = regBox(i);
            item(g, icons.computeIfAbsent(r.key(), k -> Labels.pokemonIcon(r.snapshot().profile())), b[0] + b[2] / 2, b[1] + b[3] / 2 - b[3] / 10, Math.min(b[2], b[3]) * 3 / 5);
            g.fill(b[0] + 2, b[1] + b[3] - 2, b[0] + b[2] - 2, b[1] + b[3], verdictColor(r));
            if (inTeam.contains(r.key())) {
                int ck = Math.max(6, b[2] / 4);
                Ui.sprite(g, "icon_check", b[0] + b[2] - ck - 1, b[1] + 1, ck, ck);
            }
            if (r.key().equals(selectedKey)) outline(g, b[0], b[1], b[2], b[3], Skin.GOLD);
            boolean partner = r.key().equals(effectivePartner());
            if (partner) Skin.star(g, b[0] + 2, b[1] + 2, Math.max(7, b[2] / 5));
            if (Ui.inside(mouseX, mouseY, b[0], b[1], b[2], b[3])) {
                List<Component> t = new ArrayList<>();
                t.add(Component.literal(Labels.speciesName(r.snapshot().profile().species())).withStyle(net.minecraft.ChatFormatting.WHITE));
                t.addAll(Labels.registrationLines(r));
                if (partner) t.add(Component.literal(partnerKey().isEmpty() ? "★ Partner (your battle team's first)" : "★ Your partner: stands behind you in the VS intro")
                        .withStyle(net.minecraft.ChatFormatting.GOLD));
                tip = t;
            }
        }
        return tip;
    }

    private int regCols() { return 7; }

    private int regRows() { return 2; }

    private static Registration byKey(List<Registration> regs, String key) {
        for (Registration r : regs) if (r.key().equals(key)) return r;
        return null;
    }

    private int[] regBox(int i) {
        int col = i % regCols(), row = i / regCols() - regScroll;
        int x0 = REG_X + col * REG_PITCH_X, y0 = REG_Y + row * REG_PITCH_Y;
        return new int[]{mx(x0), my(y0), mx(x0 + REG_W) - mx(x0), my(y0 + REG_H) - my(y0)};
    }

    private boolean clickTeam(double mouseX, double mouseY) {
        for (int i = 0; i < pcSize(); i++) {
            int[] b = pcBox(i);
            if (Ui.inside(mouseX, mouseY, b[0], b[1], b[2], b[3]) && pcSlot(i) != null) {
                selectedSlot = selectedSlot == i ? -1 : i;
                rebuildWidgets();
                return true;
            }
        }
        List<Registration> regs = registrations();
        int cols = regCols(), rows = regRows();
        int shown = Math.max(0, shownTeam);
        List<String> inTeam = teamKeys(shown);
        for (int t = 0; t < inTeam.size(); t++) {
            int[] b = teamBox(t);
            if (Ui.inside(mouseX, mouseY, b[0], b[1], b[2], b[3]) && teamState != null && !OnlineClient.visiting()) {
                List<String> keys = new ArrayList<>(inTeam);
                keys.remove(t);
                setTeamKeys(shown, keys);
                rebuildWidgets();
                return true;
            }
        }
        for (int i = regScroll * cols; i < Math.min(regs.size(), (regScroll + rows) * cols); i++) {
            int[] b = regBox(i);
            if (Ui.inside(mouseX, mouseY, b[0], b[1], b[2], b[3])) {
                String k = regs.get(i).key();
                selectedKey = k;
                // Picking a registered Pokémon puts it in the team shown (if there's room).
                if (teamState != null && !OnlineClient.visiting() && !inTeam.contains(k)) {
                    if (inTeam.size() >= com.battlenexus.fabric.registration.TeamBook.SIZE) {
                        showNotice("Team " + (shown + 1) + " is full: click one of its Pokémon to take it out.", true);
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

    private List<Registration> registrations() {
        var p = minecraft == null ? null : minecraft.player;
        return p == null ? List.of() : NexusServices.localBackend().registrations(p.getUUID());
    }

    // ------------------------------------------------------------------ Practice (mockup: Practice panel)

    private static final String[] PILLS = {"pill_green", "pill_blue", "pill_orange", "pill_magenta"};
    private static final int TRAINER_X = 672, TRAINER_Y = 214, TRAINER_W = 88, TRAINER_H = 92, TRAINER_PITCH = 104;

    private void initPractice() {
        boolean canSend = ClientPlayNetworking.canSend(NexusPayloads.StartPractice.TYPE);
        if (!teamsRequested) {
            // Your battle team is shown here too (practice battles use it).
            teamsRequested = true;
            JsonObject get = new JsonObject();
            get.addProperty("op", "get");
            sendTeamEdit(get);
        }
        PracticeTeams.Difficulty[] ds = PracticeTeams.Difficulty.values();
        for (int i = 0; i < ds.length; i++) {
            PracticeTeams.Difficulty d = ds[i];
            int y = 214 + i * 54;
            button(332, y, 622, y + 44, d.display, 0, () -> {
                practiceDifficulty = d;
                practiceTrainer = "random:" + d.name();
                rebuildWidgets();
            }).skin(PILLS[i % PILLS.length], 8).labelScale(sc(18)).selected(d == practiceDifficulty);
        }
        button(332, 530, 472, 580, practiceDoubles ? "Doubles" : "Singles", 0, () -> {
            practiceDoubles = !practiceDoubles;
            rebuildWidgets();
        }).skin("button_purple", 12).icon("icon_cycle").labelScale(sc(17));
        button(482, 530, 622, 580, practiceLevel.displayName, 0, () -> {
            practiceLevel = MatchRules.LevelRule.values()[(practiceLevel.ordinal() + 1) % MatchRules.LevelRule.values().length];
            rebuildWidgets();
        }).skin("button_purple", 12).icon("icon_cycle").labelScale(sc(17));
        if (!practicing.isEmpty()) {
            button(672, 525, 1338, 590, "Give up and go back", 0, () -> ClientPlayNetworking.send(new NexusPayloads.LeavePractice(true)))
                    .skin("button_red_long", 14).labelScale(sc(22)).tint(0.72f);
        } else {
            PracticeTeams.Trainer t = PracticeTeams.byId(practiceTrainer);
            String label = t == null ? "Battle a random " + practiceDifficulty.display : "Battle " + t.name();
            button(672, 525, 1338, 590, label, 0, () -> {
                showNotice("Starting practice…", false);
                ClientPlayNetworking.send(new NexusPayloads.StartPractice(practiceTrainer, practiceDoubles ? "DOUBLES" : "SINGLES", practiceLevel.name()));
                onClose();
            }).skin("button_red_long", 14).labelScale(sc(22)).enabled(canSend && !OnlineClient.visiting());
        }
    }

    private List<PracticeTeams.Trainer> trainerChoices() {
        List<PracticeTeams.Trainer> all = new ArrayList<>();
        all.add(null); // random
        all.addAll(PracticeTeams.of(practiceDifficulty));
        return all.subList(0, Math.min(all.size(), 6));
    }

    private void drawPracticeBack(GuiGraphics g) {
        Ui.card(g, mx(313), my(166), mx(640) - mx(313), my(611) - my(166));
        Ui.card(g, mx(655), my(166), mx(1354) - mx(655), my(611) - my(166));
        float hs = sc(22);
        Ui.text(g, font, "AI Difficulty:", mx(333), my(190) - Math.round(4 * hs), Skin.GOLD, hs, true);
        Ui.text(g, font, "Trainers:", mx(673), my(190) - Math.round(4 * hs), Skin.GOLD, hs, true);
        List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(practiceDifficulty.blurb), mx(622) - mx(332));
        for (int i = 0; i < Math.min(3, lines.size()); i++) g.drawString(font, lines.get(i), mx(333), my(440) + i * 10, M_MUTED, false);
        List<PracticeTeams.Trainer> choices = trainerChoices();
        for (int i = 0; i < choices.size(); i++) {
            int x = mx(TRAINER_X + i * TRAINER_PITCH), y = my(TRAINER_Y);
            Ui.sprite(g, "slot", x, y, mx(TRAINER_X + i * TRAINER_PITCH + TRAINER_W) - x, my(TRAINER_Y + TRAINER_H) - y);
        }
        PracticeTeams.Trainer t = PracticeTeams.byId(practiceTrainer);
        float ns = sc(18);
        Ui.text(g, font, t == null ? "Random " + practiceDifficulty.display : t.name() + "'s team", mx(673), my(372) - Math.round(4 * ns), 0xFFFFFFFF, ns, true);
        if (t == null) {
            StringBuilder names = new StringBuilder("One of: ");
            for (PracticeTeams.Trainer o : PracticeTeams.of(practiceDifficulty)) names.append(names.length() > 8 ? ", " : "").append(o.name());
            List<net.minecraft.util.FormattedCharSequence> ls = font.split(Component.literal(names.toString()), mx(1338) - mx(673));
            for (int i = 0; i < Math.min(4, ls.size()); i++) g.drawString(font, ls.get(i), mx(673), my(395) + i * 10, M_MUTED, false);
        } else {
            for (int i = 0; i < t.team().size(); i++) {
                int x = mx(673 + i * 80), y = my(392);
                Ui.sprite(g, "slot", x, y, mx(673 + i * 80 + 70) - x, my(392 + 73) - y);
            }
        }
        // Your side: the battle team (Team tab), which is what practice battles use.
        float ys = sc(16);
        Ui.text(g, font, "Your battle team:", mx(673), my(489) - Math.round(4 * ys), Skin.GOLD, ys, true);
        for (int i = 0; i < com.battlenexus.fabric.registration.TeamBook.SIZE; i++) {
            int[] b = myTeamBox(i);
            Ui.sprite(g, "slot", b[0], b[1], b[2], b[3]);
        }
        if (teamState != null && teamKeys(activeTeam()).isEmpty()) {
            g.drawString(font, "Empty: build it in the Team tab.", mx(1170), my(484), Ui.WARN, false);
        }
        if (!practicing.isEmpty()) g.drawString(font, "In a practice battle with " + practicing + ".", mx(673), my(597), Ui.WARN, false);
    }

    private int[] myTeamBox(int i) {
        int x0 = 860 + i * 50;
        return new int[]{mx(x0), my(472), mx(x0 + 44) - mx(x0), my(472 + 44) - my(472)};
    }

    private List<Component> drawPracticeFront(GuiGraphics g, int mouseX, int mouseY) {
        List<Component> tip = null;
        List<PracticeTeams.Trainer> choices = trainerChoices();
        for (int i = 0; i < choices.size(); i++) {
            PracticeTeams.Trainer c = choices.get(i);
            int x = mx(TRAINER_X + i * TRAINER_PITCH), y = my(TRAINER_Y);
            int w = mx(TRAINER_X + i * TRAINER_PITCH + TRAINER_W) - x, h = my(TRAINER_Y + TRAINER_H) - y;
            if (c == null) {
                float qs = sc(40);
                Ui.text(g, font, "?", x + w / 2 - Math.round(font.width("?") * qs / 2), y + h / 2 - Math.round(5 * qs), 0xFFFFFFFF, qs, true);
            } else if (!c.team().isEmpty()) {
                item(g, speciesIcon(c.team().get(0).species()), x + w / 2, y + h / 2 - h / 10, Math.min(w, h) * 3 / 5);
            }
            String id = c == null ? "random:" + practiceDifficulty.name() : c.id();
            if (id.equals(practiceTrainer)) outline(g, x, y, w, h, Skin.GOLD);
            String name = c == null ? "Random" : c.name();
            g.drawCenteredString(font, Ui.clip(font, name, w + 10), x + w / 2, y + h + 3, id.equals(practiceTrainer) ? 0xFFFFFFFF : M_MUTED);
            if (Ui.inside(mouseX, mouseY, x, y, w, h)) tip = List.of(Component.literal(c == null ? "A random " + practiceDifficulty.display + " trainer" : c.name()));
        }
        List<Registration> regs = registrations();
        List<String> mineKeys = teamKeys(activeTeam());
        for (int i = 0; i < Math.min(mineKeys.size(), com.battlenexus.fabric.registration.TeamBook.SIZE); i++) {
            Registration r = byKey(regs, mineKeys.get(i));
            if (r == null) continue;
            int[] b = myTeamBox(i);
            item(g, icons.computeIfAbsent(r.key(), k -> Labels.pokemonIcon(r.snapshot().profile())), b[0] + b[2] / 2, b[1] + b[3] / 2 - b[3] / 10, Math.min(b[2], b[3]) * 3 / 5);
            if (Ui.inside(mouseX, mouseY, b[0], b[1], b[2], b[3])) {
                List<Component> t2 = new ArrayList<>();
                t2.add(Component.literal(Labels.speciesName(r.snapshot().profile().species())).withStyle(net.minecraft.ChatFormatting.WHITE));
                t2.addAll(Labels.registrationLines(r));
                tip = t2;
            }
        }
        PracticeTeams.Trainer t = PracticeTeams.byId(practiceTrainer);
        if (t != null) {
            for (int i = 0; i < t.team().size(); i++) {
                PracticeTeams.Mon m = t.team().get(i);
                int x = mx(673 + i * 80), y = my(392), w = mx(673 + i * 80 + 70) - x, h = my(392 + 73) - y;
                item(g, speciesIcon(m.species()), x + w / 2, y + h / 2 - h / 10, Math.min(w, h) * 3 / 5);
                if (Ui.inside(mouseX, mouseY, x, y, w, h)) {
                    tip = new ArrayList<>();
                    tip.add(Component.literal(pretty(m.species())));
                    if (m.item() != null) tip.add(Component.literal("Holds " + pretty(m.item())).withStyle(net.minecraft.ChatFormatting.GRAY));
                    tip.add(Component.literal(String.join(", ", m.moves().stream().map(NexusScreen::pretty).toList())).withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
                }
            }
        }
        return tip;
    }

    private boolean clickPractice(double mouseX, double mouseY) {
        List<PracticeTeams.Trainer> choices = trainerChoices();
        for (int i = 0; i < choices.size(); i++) {
            int x = mx(TRAINER_X + i * TRAINER_PITCH), y = my(TRAINER_Y);
            if (Ui.inside(mouseX, mouseY, x, y, mx(TRAINER_X + i * TRAINER_PITCH + TRAINER_W) - x, my(TRAINER_Y + TRAINER_H) - y)) {
                PracticeTeams.Trainer c = choices.get(i);
                practiceTrainer = c == null ? "random:" + practiceDifficulty.name() : c.id();
                rebuildWidgets();
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ Rankings (the ladder card, full size)

    private static final int[] RANK_ROWS = {280, 309, 338, 367, 396, 425, 454, 483, 512, 541};

    private void initRankings() {
        button(1000, 176, 1168, 222, rankType.displayName, 0, () -> {
            rankType = MatchRules.GameType.values()[(rankType.ordinal() + 1) % MatchRules.GameType.values().length];
            rebuildWidgets();
        }).skin("button_purple", 12).icon("icon_cycle").labelScale(sc(18));
        button(1178, 176, 1340, 222, rankLevel.displayName, 0, () -> {
            rankLevel = MatchRules.LevelRule.values()[(rankLevel.ordinal() + 1) % MatchRules.LevelRule.values().length];
            rebuildWidgets();
        }).skin("button_purple", 12).icon("icon_cycle").labelScale(sc(18));
    }

    private void drawRankings(GuiGraphics g) {
        Ui.card(g, mx(313), my(166), mx(1354) - mx(313), my(611) - my(166));
        float ts = sc(24);
        Ui.text(g, font, "Ladder · " + rankType.displayName + " " + rankLevel.displayName, mx(333), my(199) - Math.round(4 * ts), 0xFFFFFFFF, ts, true);
        int hy = my(248) - 4;
        g.drawCenteredString(font, "#", mx(350), hy, M_MUTED);
        g.drawString(font, "Player", mx(400), hy, M_MUTED, false);
        g.drawString(font, "Rating", mx(980), hy, M_MUTED, false);
        g.drawString(font, "W / L", mx(1120), hy, M_MUTED, false);
        g.fill(mx(333), my(262), mx(1336), my(262) + 1, M_RULE);
        JsonObject board = P2PClient.ladder(rankType.name() + "/" + rankLevel.name());
        drawLadderRows(g, board, RANK_ROWS, 350, 400, 960, 980, 1120, 1250);
        if (!P2PClient.ladderBase().isEmpty()) {
            String link = "Full ladder on the web →";
            linkW = font.width(link);
            linkX = mx(1336) - linkW;
            linkY = my(585);
            g.drawString(font, link, linkX, linkY, M_LINK, false);
            g.fill(linkX, linkY + 9, linkX + linkW, linkY + 10, M_LINK);
        }
    }

    // ------------------------------------------------------------------ History (mockup: History panel)

    /** One finished battle: a hosted/LAN match record or a serverless receipt. */
    private record HistoryRow(String opponent, boolean won, boolean draw, Instant when, String format, int turns) {}

    private List<HistoryRow> historyRows() {
        var p = minecraft == null ? null : minecraft.player;
        if (p == null) return List.of();
        List<HistoryRow> rows = new ArrayList<>();
        for (MatchRecord r : NexusServices.history().history(p.getUUID())) {
            String outcome = r.outcomeFor(p.getUUID());
            rows.add(new HistoryRow(r.opponentOf(p.getUUID()).map(MatchRecord.Participant::name).orElse("?"), "WIN".equals(outcome),
                    !"WIN".equals(outcome) && !"LOSS".equals(outcome), r.endedAt(), r.rules().displayName(), r.turns()));
        }
        for (var e : P2PClient.history()) {
            JsonObject h = e.getAsJsonObject();
            String res = h.get("result").getAsString();
            rows.add(new HistoryRow(h.get("opponent").getAsString(), res.equals("W"), res.equals("D"), Instant.ofEpochMilli(h.get("at").getAsLong()),
                    prettyFormat(h.get("format").getAsString()) + " · ranked", h.get("turns").getAsInt()));
        }
        rows.sort(Comparator.comparing(HistoryRow::when).reversed());
        return rows;
    }

    private static final int HIST_TOP = 236, HIST_PITCH = 34;

    private int historyVisible() {
        return (590 - HIST_TOP) / HIST_PITCH;
    }

    private void drawHistory(GuiGraphics g) {
        Ui.card(g, mx(313), my(166), mx(1354) - mx(313), my(611) - my(166));
        float hs = sc(20);
        int hy = my(196) - Math.round(4 * hs);
        Ui.text(g, font, "Opponent", mx(340), hy, Skin.GOLD, hs, true);
        Ui.text(g, font, "Result", mx(880), hy, Skin.GOLD, hs, true);
        Ui.text(g, font, "Date", mx(1110), hy, Skin.GOLD, hs, true);
        g.fill(mx(333), my(214), mx(1336), my(214) + 1, M_RULE);
        List<HistoryRow> rows = historyRows();
        if (rows.isEmpty()) {
            g.drawString(font, "No battles yet.", mx(340), my(HIST_TOP) - 4, M_MUTED, false);
            return;
        }
        int visible = historyVisible();
        histScroll = Math.max(0, Math.min(histScroll, Math.max(0, rows.size() - visible)));
        float rs = sc(17);
        for (int i = histScroll; i < Math.min(rows.size(), histScroll + visible); i++) {
            HistoryRow r = rows.get(i);
            int y = my(HIST_TOP + (i - histScroll) * HIST_PITCH) - Math.round(4 * rs);
            String name = Ui.clip(font, r.opponent(), (int) ((mx(860) - mx(340)) / rs));
            Ui.text(g, font, name, mx(340), y, 0xFFFFFFFF, rs, true);
            String res = r.draw() ? "D" : r.won() ? "W" : "L";
            Ui.text(g, font, res, mx(905) - Math.round(font.width(res) * rs / 2), y, r.draw() ? Ui.WARN : r.won() ? M_WIN : M_LOSS, rs, true);
            Ui.text(g, font, DATE.format(r.when()), mx(1110), y, 0xFFFFFFFF, rs, true);
        }
    }

    private List<Component> historyTooltip(int mouseX, int mouseY) {
        List<HistoryRow> rows = historyRows();
        for (int i = histScroll; i < Math.min(rows.size(), histScroll + historyVisible()); i++) {
            int y = my(HIST_TOP + (i - histScroll) * HIST_PITCH - HIST_PITCH / 2);
            if (Ui.inside(mouseX, mouseY, mx(333), y, mx(1336) - mx(333), my(HIST_PITCH) - my(0))) {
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
        int v = view();
        if ((v == FIND_TAB || v == RANKINGS_TAB) && linkW > 0 && !P2PClient.ladderBase().isEmpty()
                && Ui.inside(mouseX, mouseY, linkX, linkY - 2, linkW, 13)) {
            ConfirmLinkScreen.confirmLinkNow(this, P2PClient.ladderBase());
            return true;
        }
        if (v == PLAY_TAB) return clickPlay(mouseX, mouseY);
        if (v == TEAM_TAB) return clickTeam(mouseX, mouseY);
        if (v == PRACTICE_TAB) return clickPractice(mouseX, mouseY);
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double dx, double dy) {
        int step = dy > 0 ? -1 : 1;
        switch (view()) {
            case PLAY_TAB -> friendScroll = Math.max(0, friendScroll + step);
            case TEAM_TAB -> regScroll = Math.max(0, regScroll + step);
            case HISTORY_TAB -> histScroll = Math.max(0, histScroll + step);
            default -> { }
        }
        return true;
    }

    // ------------------------------------------------------------------ helpers

    private static Pokemon party(int slot) {
        try {
            return CobblemonClient.INSTANCE.getStorage().getParty().get(slot);
        } catch (RuntimeException e) {
            return null;
        }
    }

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

    private static void outline(GuiGraphics g, int x, int y, int w, int h, int color) {
        g.fill(x, y, x + w, y + 1, color);
        g.fill(x, y + h - 1, x + w, y + h, color);
        g.fill(x, y, x + 1, y + h, color);
        g.fill(x + w - 1, y, x + w, y + h, color);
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

    /** A clickable spot over something drawn in the texture (the close cross): only a hover highlight. */
    private static final class HitArea extends AbstractButton {
        private final Runnable action;

        HitArea(int x, int y, int w, int h, String label, Runnable action) {
            super(x, y, w, h, Component.literal(label));
            this.action = action;
        }

        @Override
        public void onPress() {
            action.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            if (isHoveredOrFocused()) g.fill(getX() + 1, getY() + 1, getX() + getWidth() - 1, getY() + getHeight() - 1, 0x30FFFFFF);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput out) {
            defaultButtonNarrationText(out);
        }
    }
}
