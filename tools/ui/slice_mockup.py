"""Cuts the UI mockup (docs/ui/find-match-mockup.webp) into the textures the Battle Nexus screen draws.

The screen *is* the mockup: every frame, card, button, icon and fixed label comes from these pixels. Only
text that changes (names, numbers, status) is erased here (filled from the pixels either side of it) and
drawn live by the game. Coordinates are mockup pixels.

    python tools/ui/slice_mockup.py          (needs Pillow and numpy)

Writes fabric/src/main/resources/assets/battle_nexus/textures/gui/nexus/*.png (+ .mcmeta: smooth scaling).
"""
import json
import os
import sys

import numpy as np
from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(ROOT, "docs", "ui", "find-match-mockup.webp")
OUT = os.path.join(ROOT, "fabric", "src", "main", "resources", "assets", "battle_nexus", "textures", "gui", "nexus")

IM = np.asarray(Image.open(SRC).convert("RGB")).astype(np.float64)
written = {}


def erase(a, x0, y0, x1, y1, pad=3):
    """Fills the box row by row, blending from the pixels just left of it to those just right of it."""
    t = np.linspace(0.0, 1.0, x1 - x0)[:, None]
    for y in range(y0, y1):
        left = np.median(a[y, x0 - pad:x0], axis=0)
        right = np.median(a[y, x1:x1 + pad], axis=0)
        a[y, x0:x1] = left * (1 - t) + right * t


def erase_v(a, x0, y0, x1, y1, pad=2):
    """Like erase, but blends from the pixels above the box to those below it."""
    t = np.linspace(0.0, 1.0, y1 - y0)[:, None]
    for x in range(x0, x1):
        top = np.median(a[y0 - pad:y0, x], axis=0)
        bottom = np.median(a[y1:y1 + pad, x], axis=0)
        a[y0:y1, x] = top * (1 - t) + bottom * t


def save(name, rgb, alpha=None):
    rgb = np.clip(rgb, 0, 255).astype(np.uint8)
    if alpha is None:
        alpha = np.full(rgb.shape[:2], 255, np.uint8)
    img = Image.fromarray(np.dstack([rgb, np.clip(alpha, 0, 255).astype(np.uint8)]), "RGBA")
    img.save(os.path.join(OUT, name + ".png"))
    with open(os.path.join(OUT, name + ".png.mcmeta"), "w", encoding="utf-8", newline="\n") as f:
        json.dump({"texture": {"blur": True, "clamp": True}}, f)
    written[name] = list(img.size)


def crop(a, x0, y0, x1, y1):
    return a[y0:y1, x0:x1].copy()


def lum(a):
    return a[..., 0] * 0.299 + a[..., 1] * 0.587 + a[..., 2] * 0.114


def disc_alpha(size, cx, cy, r):
    yy, xx = np.mgrid[0:size[1], 0:size[0]]
    d = np.sqrt((xx + 0.5 - cx) ** 2 + (yy + 0.5 - cy) ** 2)
    return np.clip((r - d) * 255, 0, 255)


def outside_alpha(rgb, dark=60):
    """Transparent where the background shows outside a dark outline: flood fill from the corners."""
    h, w = rgb.shape[:2]
    s = rgb.sum(axis=2)
    alpha = np.full((h, w), 255.0)
    seen = np.zeros((h, w), bool)
    stack = [(0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1)]
    while stack:
        x, y = stack.pop()
        if x < 0 or y < 0 or x >= w or y >= h or seen[y, x] or s[y, x] < dark:
            continue
        seen[y, x] = True
        alpha[y, x] = 0
        stack += [(x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)]
    return alpha


def rounded_alpha(w, h, r):
    """A rounded rectangle: the corners outside radius r are transparent (soft edge)."""
    yy, xx = np.mgrid[0:h, 0:w] + 0.5
    dx = np.maximum(np.maximum(r - xx, xx - (w - r)), 0)
    dy = np.maximum(np.maximum(r - yy, yy - (h - r)), 0)
    return np.clip((r - np.sqrt(dx ** 2 + dy ** 2)) * 255 + 128, 0, 255)


def text_layer(original, blank):
    """How much of each pixel is white text (and how much dark text shadow) over the blank button."""
    lo, lb = lum(original), lum(blank)
    white = np.clip((lo - lb) / np.maximum(250 - lb, 1), 0, 1)
    shadow = np.clip((lb - lo) / np.maximum(lb, 1), 0, 1)
    return white, shadow


def stretch(blank, width, cap=14):
    """A button stretched sideways: the end caps stay, the middle is resized."""
    h, w = blank.shape[:2]
    mid = Image.fromarray(np.clip(blank[:, cap:w - cap], 0, 255).astype(np.uint8)).resize((width - 2 * cap, h), Image.BILINEAR)
    return np.concatenate([blank[:, :cap], np.asarray(mid).astype(np.float64), blank[:, w - cap:]], axis=1)


def white_only(original, blank):
    """An icon drawn in white on a button, as a white sprite with alpha."""
    white, _ = text_layer(original, blank)
    rgb = np.full(original.shape, 255.0)
    return rgb, white * 255


def main():
    os.makedirs(OUT, exist_ok=True)

    # ---- the frame: whole panel, tab row and content emptied (tabs and contents are drawn on top) ----
    PANEL = (299, 25, 1372, 653)
    f = IM.copy()
    erase(f, 312, 90, 1362, 154)        # tab row
    erase(f, 309, 155, 1362, 620)       # content area (cards are drawn per tab)
    erase(f, 320, 622, 1350, 645, 4)    # status bar text
    frame = crop(f, *PANEL)
    save("frame", frame, rounded_alpha(frame.shape[1], frame.shape[0], 9))

    # ---- Find Match contents: the cards exactly, with the changing text erased ----
    g = IM.copy()
    erase(g, 335, 186, 525, 229, 4)     # "Singles C" (label and icon drawn live)
    erase(g, 575, 186, 785, 229, 4)     # "Level 50 C"
    erase(g, 335, 270, 785, 323, 4)     # "Find a match"
    erase(g, 350, 356, 778, 409, 4)     # progress dots and lines (state-dependent)
    erase(g, 330, 478, 800, 510, 4)     # "Playing: …"
    erase(g, 848, 203, 1068, 248)       # rating
    erase(g, 1088, 203, 1342, 248)      # wins / losses
    erase(g, 960, 384, 1200, 416)       # ladder format
    erase_v(g, 1298, 535, 1354, 566)    # the "Flagged" badge (kept as its own sprite)
    erase(g, 850, 450, 1349, 593)       # ladder rows
    save("find", crop(g, 309, 155, 1362, 620))

    # ---- tabs: each in both states, its label pixels kept ----
    tabs = [(317, 470), (480, 622), (632, 786), (796, 955), (965, 1139), (1148, 1355)]
    ty0, ty1 = 92, 152
    off_src = crop(IM, tabs[0][0] - 1, ty0, tabs[0][1] + 2, ty1)
    off_blank = off_src.copy()
    erase(off_blank, 12, 4, off_src.shape[1] - 12, off_src.shape[0] - 6, 3)
    on_src = crop(IM, tabs[5][0] - 1, ty0, tabs[5][1] + 2, ty1)
    on_blank = on_src.copy()
    erase(on_blank, 12, 4, on_src.shape[1] - 12, on_src.shape[0] - 10, 3)
    for i, (x0, x1) in enumerate(tabs):
        src = crop(IM, x0 - 1, ty0, x1 + 2, ty1)
        own_blank = src.copy()
        erase(own_blank, 12, 4, src.shape[1] - 12, src.shape[0] - (10 if i == 5 else 6), 3)
        white, shadow = text_layer(src, own_blank)
        for state, blank in (("on", on_blank), ("off", off_blank)):
            if (state == "on") == (i == 5):
                out = src
            else:
                base = stretch(blank, src.shape[1])
                out = base * (1 - shadow[..., None] * 0.8)
                out = out * (1 - white[..., None]) + 255 * white[..., None]
            save("tab_%d_%s" % (i, state), out)

    # ---- buttons (blank, label drawn live) ----
    save("button_purple", crop(g, 318, 176, 541, 238))
    save("button_red_wide", crop(g, 318, 261, 801, 332))
    icon_src, icon_blank = crop(IM, 468, 192, 500, 225), crop(g, 468, 192, 500, 225)
    rgb, a = white_only(icon_src, icon_blank)
    save("icon_cycle", rgb, a)

    def blank_button(name, box, text_box, pad=4):
        b = IM.copy()
        erase(b, *text_box, pad)
        save(name, crop(b, *box), rounded_alpha(box[2] - box[0], box[3] - box[1], 5))

    blank_button("button_teal", (1112, 712, 1236, 750), (1126, 718, 1222, 745))
    blank_button("button_green", (1112, 754, 1236, 792), (1126, 760, 1222, 787))
    blank_button("button_red", (1112, 795, 1236, 833), (1126, 801, 1222, 828))
    blank_button("button_teal_big", (344, 729, 428, 773), (352, 736, 420, 768))
    blank_button("button_red_big", (344, 789, 428, 833), (352, 796, 420, 828))
    blank_button("pill_green", (475, 732, 583, 758), (484, 735, 574, 755), 3)
    blank_button("pill_blue", (475, 759, 583, 785), (484, 762, 574, 782), 3)
    blank_button("pill_orange", (475, 786, 583, 812), (484, 789, 574, 809), 3)
    blank_button("pill_magenta", (475, 813, 583, 839), (484, 816, 574, 836), 3)
    blank_button("button_red_long", (475, 845, 840, 884), (500, 851, 815, 879))
    save("button_plus", crop(IM, 1195, 845, 1236, 886), rounded_alpha(41, 41, 5))
    field = IM.copy()
    erase(field, 890, 852, 1180, 879, 4)
    save("field", crop(field, 884, 846, 1188, 885))

    # ---- cards, slots, dots, badges ----
    card = np.zeros((48, 48, 3))
    parts = {(0, 0): (832, 163), (32, 0): (1342, 163), (0, 32): (310, 598), (32, 32): (806, 598),
             (16, 0): (542, 163), (16, 32): (560, 598), (0, 16): (310, 242), (32, 16): (806, 242), (16, 16): (330, 242)}
    for (dx, dy), (sx, sy) in parts.items():
        card[dy:dy + 16, dx:dx + 16] = IM[sy:sy + 16, sx:sx + 16]
    # Edges and middle: the median along the left card's long edges, so stretching shows no smudges.
    top = np.median(IM[163:179, 543:557], axis=1)[:, None, :]
    bottom = np.median(IM[598:614, 340:800], axis=1)[:, None, :]
    left = np.median(IM[240:256, 310:326].reshape(-1, 16, 3), axis=0)[None, :, :]
    right = np.median(IM[240:256, 806:822].reshape(-1, 16, 3), axis=0)[None, :, :]
    card[0:16, 16:32] = np.repeat(top, 16, axis=1)
    card[32:48, 16:32] = np.repeat(bottom, 16, axis=1)
    card[16:32, 0:16] = np.repeat(left, 16, axis=0)
    card[16:32, 32:48] = np.repeat(right, 16, axis=0)
    card[16:32, 16:32] = np.median(IM[240:256, 330:346].reshape(-1, 3), axis=0)
    save("card", card)
    save("slot", crop(IM, 851, 286, 919, 357))
    for name, (cx, cy, r) in {"dot_done": (381, 382, 21), "dot_active": (624, 382, 22.5), "dot_pending": (745, 382, 21)}.items():
        src = crop(IM, cx - 23, cy - 23, cx + 23, cy + 23)
        save(name, src, disc_alpha((46, 46), 23, 23, r))
    save("badge_flagged", crop(IM, 1300, 538, 1356, 563))
    gsum = IM[618:648, 625:675]
    green = (gsum[..., 1] > 150) & (gsum[..., 0] < 120)
    ys, xs = np.nonzero(green)
    ccx, ccy = int(round(xs.mean())) + 625, int(round(ys.mean())) + 618
    save("icon_check", crop(IM, ccx - 12, ccy - 12, ccx + 12, ccy + 12), disc_alpha((24, 24), 12, 12, 11))
    save("icon_online", crop(IM, 879, 711, 898, 730), disc_alpha((19, 19), 9.5, 9.5, 9))

    with open(os.path.join(OUT, "sizes.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(written, f, indent=1, sort_keys=True)
    print("wrote %d textures to %s" % (len(written), OUT))
    print("status check icon centre", ccx, ccy)


if __name__ == "__main__":
    sys.exit(main())
