"""Offline renders of the "Crisp Nexus" UI (docs/ui/REDESIGN.md), the same drawing as client/ui/Skin.java.

Usage: python preview_v3.py <font dir with ascii.png, nonlatin_european.png, default.json> <out dir>
Renders every tab at GUI scale 2 and 3 on a 1920x1080 window, with Minecraft's own bitmap font.
"""
import json, os, sys
from PIL import Image

FONT_DIR, OUT = sys.argv[1], sys.argv[2]

# ---------------------------------------------------------------- font (Minecraft bitmap font)
GLYPHS = {}


def load_font():
    d = json.load(open(os.path.join(FONT_DIR, "default.json"), encoding="utf8"))
    for p in d["providers"]:
        name = p["file"].split("/")[-1]
        path = os.path.join(FONT_DIR, name)
        if p.get("type") != "bitmap" or not os.path.exists(path) or p.get("height", 8) != 8:
            continue
        sheet = Image.open(path).convert("RGBA")
        for row, chars in enumerate(p["chars"]):
            for col, ch in enumerate(chars):
                if ch in GLYPHS or ch == "\u0000":
                    continue
                g = sheet.crop((col * 8, row * 8, col * 8 + 8, row * 8 + 8))
                a = g.split()[3]
                w = 0
                for x in range(8):
                    if any(a.getpixel((x, y)) for y in range(8)):
                        w = x + 1
                GLYPHS[ch] = (a, w)


load_font()


def adv(ch):
    if ch == " ":
        return 4
    g = GLYPHS.get(ch)
    return (g[1] + 1) if g else 6


def width(s):
    return sum(adv(c) for c in s)


# ---------------------------------------------------------------- canvas in GUI pixels
class Canvas:
    def __init__(self, w, h, gs):
        self.gs = gs
        self.im = Image.new("RGBA", (w * gs, h * gs), (0, 0, 0, 0))

    def fill(self, x0, y0, x1, y1, argb):
        if x1 <= x0 or y1 <= y0:
            return
        a = (argb >> 24) & 255
        col = ((argb >> 16) & 255, (argb >> 8) & 255, argb & 255, a)
        box = (x0 * self.gs, y0 * self.gs, x1 * self.gs, y1 * self.gs)
        if a == 255:
            self.im.paste(col, box)
        else:
            layer = Image.new("RGBA", (box[2] - box[0], box[3] - box[1]), col)
            self.im.alpha_composite(layer, (box[0], box[1]))

    def grad(self, x0, y0, x1, y1, top, bottom):
        h = y1 - y0
        for i in range(h):
            t = i / max(1, h - 1)
            self.fill(x0, y0 + i, x1, y0 + i + 1, mix(top, bottom, t))

    def crisp(self, scale):
        """Rounded so one font pixel is a whole number of screen pixels (as Skin.crisp)."""
        return max(1, int(scale * self.gs + 1e-3)) / self.gs

    def fit(self, s, scale, max_w):
        k = max(1, int(scale * self.gs + 1e-3))
        while k > 1 and width(s) * k / self.gs > max_w:
            k -= 1
        return k / self.gs

    def text(self, s, x, y, color, scale=1.0, shadow=True):
        k = round(self.crisp(scale) * self.gs)  # screen pixels per font pixel
        sx, sy = x * self.gs, y * self.gs
        if shadow:
            self._run(s, sx + k, sy + k, k, shade(color, 0.25))
        self._run(s, sx, sy, k, color)

    def _run(self, s, sx, sy, k, argb):
        col = ((argb >> 16) & 255, (argb >> 8) & 255, argb & 255, 255)
        for ch in s:
            g = GLYPHS.get(ch)
            if g:
                mask = g[0].resize((8 * k, 8 * k), Image.NEAREST)
                self.im.paste(col, (sx, sy), mask)
            sx += adv(ch) * k

    def twidth(self, s, scale=1.0):
        return width(s) * self.crisp(scale)


def mix(a, b, t):
    out = 0xFF000000
    for sh in (16, 8, 0):
        ca, cb = (a >> sh) & 255, (b >> sh) & 255
        out |= int(round(ca + (cb - ca) * t)) << sh
    return out


def shade(c, f):
    r, g, b = ((c >> 16) & 255) * f, ((c >> 8) & 255) * f, (c & 255) * f
    return 0xFF000000 | (min(255, int(r)) << 16) | (min(255, int(g)) << 8) | min(255, int(b))


def lift(c, add):
    r, g, b = (c >> 16) & 255, (c >> 8) & 255, c & 255
    return 0xFF000000 | (min(255, r + add) << 16) | (min(255, g + add) << 8) | min(255, b + add)


# ---------------------------------------------------------------- palette (REDESIGN.md)
FRAME, FRAME_EDGE, FRAME_RIM = 0xFF14181E, 0xFF07090C, 0xFF2C3540
HEAD_TOP = 0xFF1C232D
CARD, CARD_EDGE, CARD_RIM = 0xFF1B222B, 0xFF0B0E12, 0xFF2A3440
WELL, WELL_DARK, WELL_LIGHT = 0xFF0F1318, 0xFF080A0D, 0xFF2A323C
TEXT, MUTED, FAINT = 0xFFEEF2F6, 0xFF97A3B0, 0xFF5E6873
TEAL, TEAL_DARK, GOLD = 0xFF2BB3BF, 0xFF17606A, 0xFFF2C14E
GREEN, RED, PURPLE, BLUE, ORANGE, MAGENTA = 0xFF3FA557, 0xFFC2403D, 0xFF6C4CC2, 0xFF2E86C1, 0xFFD9772A, 0xFFB3285A
DISABLED, DISABLED_TEXT = 0xFF262D36, 0xFF5E6873


# ---------------------------------------------------------------- pieces (mirror Skin.java)
def outline(c, x, y, w, h, col):
    c.fill(x, y, x + w, y + 1, col); c.fill(x, y + h - 1, x + w, y + h, col)
    c.fill(x, y, x + 1, y + h, col); c.fill(x + w - 1, y, x + w, y + h, col)


def rounded(c, x, y, w, h, body, edge, rim=None):
    """A box with a 1 px outline and corners cut by one pixel."""
    c.fill(x + 1, y, x + w - 1, y + 1, edge); c.fill(x + 1, y + h - 1, x + w - 1, y + h, edge)
    c.fill(x, y + 1, x + 1, y + h - 1, edge); c.fill(x + w - 1, y + 1, x + w, y + h - 1, edge)
    c.fill(x + 1, y + 1, x + w - 1, y + h - 1, body)
    if rim is not None:
        c.fill(x + 2, y + 1, x + w - 2, y + 2, rim)


POKEBALL = [
    "..XXXX..",
    ".XRRRRX.",
    "XRRRRRWX",
    "XXXWWXXX",
    "XWXWWXWX",
    "XWWXXWWX",
    ".XWWWWX.",
    "..XXXX..",
]
PB = {"X": 0xFF101215, "R": 0xFFE0353A, "W": 0xFFF2F4F6}


def pixel_art(c, art, colors, x, y, px=1):
    for j, row in enumerate(art):
        for i, ch in enumerate(row):
            if ch in colors:
                c.fill(x + i * px, y + j * px, x + (i + 1) * px, y + (j + 1) * px, colors[ch])


def frame(c, x, y, w, h, header_h, tabs_bottom):
    rounded(c, x, y, w, h, FRAME, FRAME_EDGE, FRAME_RIM)
    c.grad(x + 1, y + 2, x + w - 1, y + header_h, HEAD_TOP, FRAME)
    c.fill(x + 1, tabs_bottom, x + w - 1, tabs_bottom + 1, TEAL_DARK)
    # title: Poké Ball and "Battle Nexus" at 2x
    s = 2
    pixel_art(c, POKEBALL, PB, x + 8, y + (header_h - 16) // 2, s)
    ty = y + (header_h - 14) // 2
    c.text("Battle ", x + 30, ty, TEXT, 2)
    c.text("Nexus", x + 30 + int(c.twidth("Battle ", 2)), ty, GOLD, 2)
    # close button
    bx = x + w - 20
    rounded(c, bx, y + (header_h - 14) // 2, 14, 14, 0xFF2A313B, FRAME_EDGE, 0xFF3A434E)
    for i in range(6):
        c.fill(bx + 4 + i, y + (header_h - 14) // 2 + 4 + i, bx + 5 + i, y + (header_h - 14) // 2 + 5 + i, TEXT)
        c.fill(bx + 9 - i, y + (header_h - 14) // 2 + 4 + i, bx + 10 - i, y + (header_h - 14) // 2 + 5 + i, TEXT)


def tab(c, x, y, w, h, label, on, hover=False):
    if on:
        y -= 1; h += 1
        rounded(c, x, y, w, h, TEAL, FRAME_EDGE, lift(TEAL, 40))
        c.fill(x + 1, y + h - 2, x + w - 1, y + h, GOLD)
        col, sc = 0xFFFFFFFF, 1.0
    else:
        body = lift(TEAL_DARK, 18) if hover else TEAL_DARK
        rounded(c, x, y, w, h, body, FRAME_EDGE, lift(body, 22))
        c.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, shade(body, 0.7))
        col, sc = (0xFFD7E3E8 if hover else 0xFFA9C3C8), 1.0
    sc = c.fit(label, 1.33, w - 6)
    tw = c.twidth(label, sc)
    c.text(label, x + int((w - tw) / 2), y + int(round((h - 7 * sc) / 2)) - 1, col, sc)


def button(c, x, y, w, h, color, label, scale=1.0, state="normal", icon=None):
    if state == "disabled":
        rounded(c, x, y, w, h, DISABLED, FRAME_EDGE)
        tc = DISABLED_TEXT
        dy = 0
    else:
        body = lift(color, 16) if state == "hover" else color
        pressed = state == "pressed"
        rounded(c, x, y, w, h, shade(body, 0.62), FRAME_EDGE)            # lip colour fills, body sits on top
        c.fill(x + 1, y + 1, x + w - 1, y + h - (1 if pressed else 3), body)
        c.fill(x + 2, y + 1, x + w - 2, y + 2, lift(body, 34))           # top light edge
        tc = 0xFFFFFFFF
        dy = 1 if pressed else 0
    s = c.fit(label, scale, w - 6 - (round(10 * scale) if icon else 0))
    px = max(1, round(s))
    iw = 10 * px if icon else 0
    tw = c.twidth(label, s) + iw
    tx = x + int((w - tw) / 2)
    ty = y + int(round((h - (2 if state != "disabled" else 0) - 7 * s) / 2)) + dy
    c.text(label, tx, ty, tc, s, shadow=state != "disabled")
    if icon == "cycle":
        cycle(c, tx + int(tw) - 7 * px, ty + int(round((7 * s - 7 * px) / 2)), px, tc)


CYCLE = [
    "..XXX.X",
    ".X...XX",
    "X...XXX",
    "X......",
    "X.....X",
    ".X...X.",
    "..XXX..",
]


def cycle(c, x, y, px, col):
    pixel_art(c, CYCLE, {"X": col}, x, y, px)


def card(c, x, y, w, h, title=None, tscale=1.0):
    rounded(c, x, y, w, h, CARD, CARD_EDGE, CARD_RIM)
    if title:
        c.text(title, x + 9, y + 8, GOLD, tscale)


def well(c, x, y, w, h):
    c.fill(x, y, x + w, y + h, WELL)
    c.fill(x, y, x + w, y + 1, WELL_DARK); c.fill(x, y, x + 1, y + h, WELL_DARK)
    c.fill(x, y + h - 1, x + w, y + h, WELL_LIGHT); c.fill(x + w - 1, y, x + w, y + h, WELL_LIGHT)


BALL_OUTLINE = [
    "..XXXX..",
    ".X....X.",
    "X......X",
    "XXX..XXX",
    "X..XX..X",
    "X......X",
    ".X....X.",
    "..XXXX..",
]


def slot(c, x, y, w, h, selected=False, hover=False, empty=True, check=False):
    well(c, x, y, w, h)
    if empty:
        pixel_art(c, BALL_OUTLINE, {"X": 0xFF1E252E}, x + (w - 16) // 2, y + (h - 16) // 2, 2)
    if hover:
        outline(c, x, y, w, h, TEAL)
    if selected:
        outline(c, x, y, w, h, GOLD)
        for (cx, cy, dx, dy) in ((x, y, 1, 1), (x + w - 1, y, -1, 1), (x, y + h - 1, 1, -1), (x + w - 1, y + h - 1, -1, -1)):
            c.fill(min(cx, cx + 3 * dx), min(cy, cy + dy), max(cx, cx + 3 * dx) + 1, max(cy, cy + dy) + 1, GOLD)
            c.fill(min(cx, cx + dx), min(cy, cy + 3 * dy), max(cx, cx + dx) + 1, max(cy, cy + 3 * dy) + 1, GOLD)
    if check:
        badge_check(c, x + w - 9, y + 2)


CHECK_BADGE = [
    ".GGGGG.",
    "GGGGGWG",
    "GGGGWGG",
    "GWGWGGG",
    "GGWGGGG",
    ".GGGGG.",
]


def badge_check(c, x, y):
    pixel_art(c, CHECK_BADGE, {"G": GREEN, "W": 0xFFFFFFFF}, x, y)


def field(c, x, y, w, h, hint):
    well(c, x, y, w, h)
    c.text(hint, x + 6, y + (h - 8) // 2, FAINT, 1, shadow=False)


DOT = [
    "..XXXX..",
    ".XXXXXX.",
    "XXXXXXXX",
    "XXXXXXXX",
    "XXXXXXXX",
    "XXXXXXXX",
    ".XXXXXX.",
    "..XXXX..",
]
RING = [
    "..XXXX..",
    ".XXXXXX.",
    "XXX..XXX",
    "XX....XX",
    "XX....XX",
    "XXX..XXX",
    ".XXXXXX.",
    "..XXXX..",
]
TICK = [
    "........",
    "........",
    "......W.",
    ".....W..",
    ".W..W...",
    "..WW....",
    "........",
    "........",
]


def step(c, cx, cy, kind):
    px = 2
    x, y = cx - 8, cy - 8
    if kind == "done":
        pixel_art(c, DOT, {"X": GREEN}, x, y, px); pixel_art(c, TICK, {"W": 0xFFFFFFFF}, x, y, px)
    elif kind == "now":
        pixel_art(c, RING, {"X": TEAL}, x, y, px)
    elif kind == "failed":
        pixel_art(c, DOT, {"X": RED}, x, y, px)
        c.text("x", cx - 2, cy - 5, 0xFFFFFFFF)
    else:
        pixel_art(c, RING, {"X": 0xFF4A535E}, x, y, px)


def online_dot(c, x, y, on):
    pixel_art(c, DOT, {"X": GREEN if on else 0xFF3A424C}, x, y, 1)


def status(c, x, y, w, h, s, col, check=False):
    well(c, x, y, w, h)
    tw = c.twidth(s) + (10 if check else 0)
    tx = x + int((w - tw) / 2)
    if check:
        badge_check(c, tx, y + (h - 6) // 2)
        tx += 10
    c.text(s, tx, y + (h - 8) // 2, col, 1)


def chip(c, x, y, w, h, color, s):
    rounded(c, x, y, w, h, color, FRAME_EDGE)
    sc = c.crisp(0.67)
    c.text(s, x + int((w - c.twidth(s, sc)) / 2), y + int((h - 7 * sc) / 2), 0xFFFFFFFF, sc, shadow=False)


# ---------------------------------------------------------------- layout (the mockup's coordinates)
MOCK_X, MOCK_Y, MOCK_W, MOCK_H = 299, 25, 1073, 628
TAB_X = [(317, 470), (480, 622), (632, 786), (796, 955), (965, 1139), (1148, 1355)]
TABS = ["Play", "Team", "Rankings", "History", "Practice", "Find Match"]


class Screen:
    def __init__(self, gs, win_w=1920, win_h=1080):
        self.gs = gs
        W, H = win_w // gs, win_h // gs
        self.pw = min(W - 12, 470)
        self.ph = round(self.pw * MOCK_H / MOCK_W)
        self.c = Canvas(self.pw + 8, self.ph + 8, gs)
        self.px, self.py = 4, 4

    def mx(self, v):
        return self.px + round((v - MOCK_X) * self.pw / MOCK_W)

    def my(self, v):
        return self.py + round((v - MOCK_Y) * self.ph / MOCK_H)

    def sc(self, mock):
        return max(0.5, mock * self.ph / MOCK_H / 7)

    def box(self, x0, y0, x1, y1):
        return self.mx(x0), self.my(y0), self.mx(x1) - self.mx(x0), self.my(y1) - self.my(y0)

    # helpers in mockup coordinates
    def card(self, x0, y0, x1, y1, title=None):
        card(self.c, *self.box(x0, y0, x1, y1), title, self.sc(22))

    def button(self, x0, y0, x1, y1, color, label, mock_text=20, state="normal", icon=None):
        button(self.c, *self.box(x0, y0, x1, y1), color, label, self.sc(mock_text), state, icon)

    def text(self, s, x, y, col=TEXT, mock_text=16, center=False, right=False):
        sc = self.c.crisp(self.sc(mock_text))
        w = self.c.twidth(s, sc)
        tx = self.mx(x) - (w / 2 if center else w if right else 0)
        self.c.text(s, int(tx), self.my(y) - int(round(3.5 * sc)), col, sc)


def base(gs, active):
    s = Screen(gs)
    frame(s.c, s.px, s.py, s.pw, s.ph, s.my(86) - s.py, s.my(156))
    for i, (a, b) in enumerate(TAB_X):
        tab(s.c, *s.box(a - 1, 96, b + 2, 150), TABS[i], i == active, hover=(i == 3 and active != 3))
    return s


def status_bar(s, text, col=MUTED, check=False):
    status(s.c, *s.box(313, 619, 1354, 646), text, col, check)


def play(gs):
    s = base(gs, 0)
    s.card(313, 166, 820, 611, "Friends (2 online)"); s.card(835, 166, 1354, 611)
    rows = [("NovaTrainer", True, "Invites you", GOLD), ("KyogreFan", True, "Online", GREEN),
            ("AshenRival", False, "Offline", FAINT), ("ZephyrPKMN", False, "Offline", FAINT)]
    for i, (n, on, st, col) in enumerate(rows):
        y = 222 + i * 52
        x, yy, w, h = s.box(333, y, 800, y + 44)
        if i == 0:
            s.c.fill(x, yy, x + w, yy + h, 0xFF232C37)
            s.c.fill(x, yy, x + 2, yy + h, GOLD)
        online_dot(s.c, s.mx(347), yy + (h - 8) // 2, on)
        s.text(n, 372, y + 22, TEXT, 18)
        s.text(st, 788, y + 22, col, 16, right=True)
    field(s.c, *s.box(333, 552, 740, 594), "Add a friend by Minecraft name")
    s.button(752, 552, 796, 594, TEAL, "+", 24)
    x, y, w, h = s.box(853, 176, 1336, 230)
    s.text("NovaTrainer", 853, 196, TEXT, 24)
    s.text("Online · invites you to Singles Level 50", 853, 232, MUTED, 15)
    s.button(853, 262, 1090, 312, PURPLE, "Singles", 18, "disabled", icon="cycle")
    s.button(1100, 262, 1336, 312, PURPLE, "Level 50", 18, "disabled", icon="cycle")
    s.button(853, 336, 1336, 386, TEAL, "Invite", 20, "disabled")
    s.button(853, 400, 1336, 450, GREEN, "Accept", 20, "hover")
    s.button(853, 464, 1336, 514, RED, "Decline", 20)
    s.button(1180, 552, 1336, 594, RED, "Remove friend", 15)
    status_bar(s, "Friends are found over the internet with nothing hosted.")
    return s


def team(gs):
    s = base(gs, 1)
    s.card(313, 166, 820, 611); s.card(835, 166, 1354, 611)
    s.button(333, 176, 393, 222, PURPLE, "<", 22)
    s.button(740, 176, 800, 222, PURPLE, ">", 22)
    s.text("Box 3", 566, 194, GOLD, 22, center=True); s.text("4 / 31", 566, 216, FAINT, 13, center=True)
    for i in range(30):
        x, y = 333 + (i % 6) * 78, 236 + (i // 6) * 60
        slot(s.c, *s.box(x, y, x + 70, y + 54), selected=(i == 9), hover=(i == 14), empty=True, check=i in (2, 9, 17))
    s.button(333, 556, 560, 598, TEAL, "Register again", 20)
    s.button(572, 556, 800, 598, RED, "Remove", 20, "disabled")
    s.text("Registered (10)", 853, 190, GOLD, 22)
    for i in range(14):
        x, y = 853 + (i % 7) * 69, 214 + (i // 7) * 76
        slot(s.c, *s.box(x, y, x + 64, y + 67), check=i in (0, 3, 5), selected=(i == 3))
    s.button(853, 378, 903, 416, PURPLE, "<", 22)
    s.button(1286, 378, 1336, 416, PURPLE, ">", 22)
    s.text("Team 1 · battle team", 1094, 397, GOLD, 18, center=True)
    for i in range(6):
        x = 853 + i * 82
        slot(s.c, *s.box(x, 430, x + 70, 497), empty=i > 2)
    s.button(853, 556, 1090, 598, GREEN, "Use for battles", 20, "disabled")
    s.button(1100, 556, 1336, 598, RED, "Clear team", 20)
    status_bar(s, "Register Pokémon on the left. Build teams on the right.")
    return s


def rankings(gs):
    s = base(gs, 2)
    s.card(313, 166, 1354, 611, "Ladder · Singles Level 50")
    s.button(1000, 176, 1168, 222, PURPLE, "Singles", 18, icon="cycle")
    s.button(1178, 176, 1340, 222, PURPLE, "Level 50", 18, icon="cycle")
    for t, x in (("#", 350), ("Player", 400), ("Rating", 980), ("W / L", 1120)):
        s.text(t, x, 248, FAINT, 16)
    x, y, w, h = s.box(333, 262, 1336, 263)
    s.c.fill(x, y, x + w, y + 1, 0xFF2A323C)
    medals = [0xFFF2C14E, 0xFFC9D1D9, 0xFFD08A4E]
    for i, yy in enumerate([280, 309, 338, 367, 396, 425, 454, 483, 512, 541]):
        if i % 2 == 1:
            bx, by, bw, bh = s.box(333, yy - 14, 1336, yy + 15)
            s.c.fill(bx, by, bx + bw, by + bh, 0xFF1F2731)
        s.text(str(i + 1), 350, yy, medals[i] if i < 3 else MUTED, 16, center=True)
        s.text("Player%d" % (i + 1), 400, yy, TEXT, 16)
        s.text(str(1900 - i * 13), 980, yy, TEXT, 16)
        s.text("%d / %d" % (90 - i, 20 + i), 1120, yy, MUTED, 16)
    chip(s.c, *s.box(1250, 355, 1306, 380), 0xFFB34A2A, "Flagged")
    s.text("Full ladder on the web ->", 1336, 590, 0xFF5FB7F0, 16, right=True)
    status_bar(s, "Rebuilt every hour from results both players signed.")
    return s


def history(gs):
    s = base(gs, 3)
    s.card(313, 166, 1354, 611)
    for t, x in (("Opponent", 340), ("Result", 880), ("Date", 1110)):
        s.text(t, x, 196, GOLD, 20)
    x, y, w, h = s.box(333, 214, 1336, 215)
    s.c.fill(x, y, x + w, y + 1, 0xFF2A323C)
    for i in range(10):
        yy = 236 + i * 34
        if i % 2 == 1:
            bx, by, bw, bh = s.box(333, yy - 16, 1336, yy + 17)
            s.c.fill(bx, by, bx + bw, by + bh, 0xFF1F2731)
        s.text(["NovaTrainer", "PokeMaster99", "KyogreFan", "AshenRival", "ZephyrPKMN"][i % 5], 340, yy, TEXT, 17)
        win = i % 3 != 1
        s.text("Win" if win else "Loss", 905, yy, GREEN if win else 0xFFE07B39, 17, center=True)
        s.text("12/%02d/2026" % (8 - i % 8), 1110, yy, MUTED, 17)
    status_bar(s, "Your battles on this computer.")
    return s


def practice(gs):
    s = base(gs, 4)
    s.card(313, 166, 640, 611, "AI difficulty"); s.card(655, 166, 1354, 611, "Trainers")
    for i, (col, n) in enumerate(zip([GREEN, BLUE, ORANGE, MAGENTA], ["Rookie", "Ace", "Leader", "Champion"])):
        y = 214 + i * 54
        button(s.c, *s.box(332, y, 622, y + 44), col, n, s.sc(18), "normal" if i != 1 else "hover")
        if i == 0:
            outline(s.c, *s.box(332, y, 622, y + 44), GOLD)
    s.text("Fixed teams, no EV training, easy AI.", 333, 445, MUTED, 15)
    s.button(332, 530, 472, 580, PURPLE, "Singles", 17, icon="cycle")
    s.button(482, 530, 622, 580, PURPLE, "Level 50", 17, icon="cycle")
    for i in range(5):
        x = 672 + i * 104
        slot(s.c, *s.box(x, 214, x + 88, 306), selected=(i == 0))
        s.text(["Random", "Joey", "Lass", "Hiker", "Youngster"][i], x + 44, 320, TEXT if i == 0 else MUTED, 15, center=True)
    s.text("Random Rookie", 673, 372, GOLD, 18)
    s.text("One of: Joey, Lass, Hiker, Youngster", 673, 400, MUTED, 15)
    s.button(672, 525, 1338, 590, RED, "Battle a random Rookie", 22)
    status_bar(s, "Practice works offline: no ratings, nothing reported.")
    return s


def find(gs):
    s = base(gs, 5)
    s.card(309, 163, 821, 613); s.card(834, 165, 1357, 367, "Your results"); s.card(834, 380, 1357, 615, "Ladder · Singles Level 50")
    s.button(326, 178, 548, 236, PURPLE, "Singles", 26, icon="cycle")
    s.button(560, 178, 806, 236, PURPLE, "Level 50", 26, icon="cycle")
    s.button(326, 256, 806, 330, RED, "Find a match", 28)
    xs = [381, 503, 624, 745]
    ty = s.my(382)
    for i in range(3):
        x0, x1 = s.mx(xs[i]) + 9, s.mx(xs[i + 1]) - 9
        col = GREEN if i < 1 else (TEAL if i == 1 else 0xFF3A424C)
        s.c.fill(x0, ty - 1, x1, ty + 1, col)
    for i, x in enumerate(xs):
        step(s.c, s.mx(x), ty, ["done", "done", "now", "pending"][i])
    for i, a in enumerate(["Connect", "Verify", "Battle", "Sign"]):
        s.text(a, xs[i], 430, TEXT if i <= 2 else MUTED, 16, center=True)
    s.text("Playing KyogreFan · verified by Mojang", 563, 494, TEXT, 16, center=True)
    x, y, w, h = s.box(330, 540, 802, 541)
    s.c.fill(x, y, x + w, y + 1, 0xFF2A323C)
    s.text("No server needed: you stay in your world.", 563, 568, FAINT, 16, center=True)
    s.text("Full ladder on the web ->", 1345, 600, 0xFF5FB7F0, 16, right=True)
    s.text("1612 ±94", 855, 226, TEXT, 30)
    s.text("7 W · 3 L", 1124, 226, TEXT, 30)
    x, y, w, h = s.box(1078, 206, 1080, 248)
    s.c.fill(x, y, x + 1, y + h, 0xFF3A424C)
    s.text("Your team", 853, 270, MUTED, 16)
    for i in range(6):
        x = 853 + i * 83
        slot(s.c, *s.box(x, 286, x + 68, 354), empty=i > 3)
    for t, x in (("#", 866), ("Player", 933), ("Rating", 1142), ("W / L", 1222)):
        s.text(t, x, 432, FAINT, 16, center=(t == "#"))
    medals = [0xFFF2C14E, 0xFFC9D1D9, 0xFFD08A4E]
    rows = [("NovaTrainer", "1904", "41 / 9"), ("PokeMaster99", "1877", "35 / 12"), ("KyogreFan", "1803", "30 / 14"),
            ("AshenRival", "1765", "22 / 10"), ("ZephyrPKMN", "1702", "19 / 11")]
    for i, ((n, r, wl), y) in enumerate(zip(rows, [463, 492, 521, 550, 578])):
        s.text(str(i + 1), 866, y, medals[i] if i < 3 else MUTED, 16, center=True)
        s.text(n, 933, y, TEXT, 16); s.text(r, 1142, y, TEXT, 16); s.text(wl, 1222, y, MUTED, 16)
    chip(s.c, *s.box(1300, 538, 1352, 562), 0xFFB34A2A, "Flagged")
    status_bar(s, "Result signed by both players and published.", GREEN, check=True)
    return s


os.makedirs(OUT, exist_ok=True)
for gs in (2, 3):
    for name, f in (("play", play), ("team", team), ("rankings", rankings), ("history", history), ("practice", practice), ("find_match", find)):
        f(gs).c.im.save(os.path.join(OUT, "v3_%s_gs%d.png" % (name, gs)))
print("ok")
