"""Renders the Battle Nexus concept video (video/PROMPT.md): 1920x1080, 30 fps, the bundled CC0 theme.

Usage: python video/make_video.py <ffmpeg.exe> <screenshot.png> <out.mp4>
Frames are drawn with Pillow and piped straight into ffmpeg.
"""
import math
import random
import subprocess
import sys

from PIL import Image, ImageDraw, ImageFont

W, H, FPS = 1920, 1080, 30
BG = (15, 17, 21)
P1 = (23, 26, 32)
P2 = (31, 35, 43)
LINE = (44, 49, 59)
TX = (241, 243, 246)
MU = (155, 163, 176)
RED = (229, 72, 77)
LIGHT = (236, 239, 243)

FONT = "C:/Windows/Fonts/bahnschrift.ttf"


def font(size, bold=True):
    f = ImageFont.truetype(FONT, size)
    try:
        f.set_variation_by_name("Bold" if bold else "Regular")
    except Exception:
        pass
    return f


def ease(x):
    x = max(0.0, min(1.0, x))
    return 1 - (1 - x) ** 3


# ---------------------------------------------------------------- elements: pre-rendered RGBA layers


class El:
    """A layer that slides up and fades in at `at` seconds (scene time)."""

    def __init__(self, img, x, y, at, dur=0.5, rise=36):
        self.img, self.x, self.y, self.at, self.dur, self.rise = img, x, y, at, dur, rise

    def draw(self, frame, t, scene_alpha):
        k = ease((t - self.at) / self.dur)
        if k <= 0:
            return
        a = k * scene_alpha
        if a <= 0:
            return
        im = self.img
        if a < 0.999:
            im = im.copy()
            alpha = im.getchannel("A").point(lambda v: int(v * a))
            im.putalpha(alpha)
        frame.alpha_composite(im, (int(self.x), int(self.y + (1 - k) * self.rise)))


def text_img(s, size, color=TX, bold=True):
    f = font(size, bold)
    box = f.getbbox(s)
    im = Image.new("RGBA", (box[2] + 4, box[3] + 8), (0, 0, 0, 0))
    ImageDraw.Draw(im).text((0, 0), s, font=f, fill=color)
    return im


def card_img(w, h, fill=P1, edge=LINE, accent=False, radius=18):
    im = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.rounded_rectangle((0, 0, w - 1, h - 1), radius, fill=fill, outline=RED if accent else edge, width=3 if accent else 2)
    return im


def bullet_card(title, body, w=1180, accent=False):
    """A card with a red marker, a bold line and a muted line."""
    tf, bf = font(46), font(32, False)
    lines = wrap(body, bf, w - 120)
    h = 60 + 56 + len(lines) * 42 + 30
    im = card_img(w, h, accent=accent)
    d = ImageDraw.Draw(im)
    d.rectangle((0, 22, 6, h - 22), fill=RED)
    d.text((48, 34), title, font=tf, fill=TX)
    for i, ln in enumerate(lines):
        d.text((48, 34 + 64 + i * 42), ln, font=bf, fill=MU)
    return im


def wrap(s, f, maxw):
    words, lines, cur = s.split(), [], ""
    for w in words:
        t = (cur + " " + w).strip()
        if f.getlength(t) <= maxw:
            cur = t
        else:
            lines.append(cur)
            cur = w
    if cur:
        lines.append(cur)
    return lines


def logo_img(p):
    """The Battle Nexus mark: a red and a white pixel chevron clashing (16 x 16 art pixels)."""
    im = Image.new("RGBA", (16 * p, 16 * p), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    for x, y, c in logo_cells():
        d.rectangle((x * p, y * p, (x + 1) * p - 1, (y + 1) * p - 1), fill=c)
    return im


def logo_cells():
    g = {}
    for y in range(3, 13):
        dd = int(abs(y - 7.5) - 0.5)
        for k in range(3):
            g[(4 - dd + k, y)] = RED
            g[(11 + dd - k, y)] = LIGHT
    for y in (6, 9):
        g[(7, y)] = g[(8, y)] = RED
    for y in (7, 8):
        g[(7, y)] = g[(8, y)] = LIGHT
    return [(x, y, c) for (x, y), c in g.items()]


def kicker(s):
    return text_img(s.upper(), 30, RED)


def heading(s, size=84):
    return text_img(s, size, TX)


# ---------------------------------------------------------------- scenes

def scene_title():
    els = []
    lg = logo_img(14)
    els.append(El(lg, W / 2 - lg.width / 2, 250, 0.2, 0.7))
    t = text_img("BATTLE NEXUS", 150)
    els.append(El(t, W / 2 - t.width / 2, 500, 0.6, 0.7))
    s = text_img("Ranked online battles for Cobblemon. No server needed. Out now.", 46, MU, False)
    els.append(El(s, W / 2 - s.width / 2, 690, 1.3, 0.7))
    bar = Image.new("RGBA", (240, 8), RED + (255,))
    els.append(El(bar, W / 2 - 120, 790, 1.8, 0.6, 0))
    return 7.0, els


def scene_list(kick, head, cards, length, accent_first=False):
    els = [El(kicker(kick), 150, 130, 0.1), El(heading(head), 150, 180, 0.3)]
    y = 340
    for i, (a, b) in enumerate(cards):
        c = bullet_card(a, b, accent=accent_first and i == 0)
        els.append(El(c, 150, y, 0.9 + i * 0.7))
        y += c.height + 26
    return length, els


def scene_idea():
    els = [El(kicker("The idea"), 150, 130, 0.1), El(heading("Stay in your own world. Battle anyone."), 150, 180, 0.3)]
    cw, ch = 560, 420
    for i, (name, sub) in enumerate([("Your world", "runs the battle"), ("Their world", "runs the same battle")]):
        x = 150 + i * (cw + 470)
        im = card_img(cw, ch)
        d = ImageDraw.Draw(im)
        lg = logo_img(8)
        im.alpha_composite(lg, (cw // 2 - lg.width // 2, 70))
        f1, f2 = font(54), font(32, False)
        d.text((cw / 2 - f1.getlength(name) / 2, 240), name, font=f1, fill=TX)
        d.text((cw / 2 - f2.getlength(sub) / 2, 312), sub, font=f2, fill=MU)
        els.append(El(im, x, 360, 0.9 + i * 0.4))
    # the wire between them: moves only
    mid = Image.new("RGBA", (470, 200), (0, 0, 0, 0))
    d = ImageDraw.Draw(mid)
    d.line((30, 70, 440, 70), fill=RED, width=6)
    d.polygon([(440, 56), (466, 70), (440, 84)], fill=RED)
    d.line((30, 130, 440, 130), fill=LIGHT, width=6)
    d.polygon([(30, 116), (4, 130), (30, 144)], fill=LIGHT)
    f = font(30, False)
    d.text((235 - f.getlength("moves only") / 2, 10), "moves only", font=f, fill=MU)
    els.append(El(mid, 150 + cw, 470, 1.8))
    s = text_img("Same seed  +  same moves  =  the same battle in both games", 44, TX)
    els.append(El(s, W / 2 - s.width / 2, 850, 2.8))
    return 10.0, els


def scene_screenshot(path):
    shot = Image.open(path).convert("RGB")
    d = ImageDraw.Draw(shot)
    # Privacy: no account names. Cover the friend's name; also the add-friend hint as it looked before its fix.
    d.rectangle((1005, 540, 1300, 595), fill=P1)
    d.text((1018, 546), "Friend", font=font(22, False), fill=TX)
    d.text((1018, 572), "Offline", font=font(18, False), fill=MU)
    d.rectangle((1330, 450, 1919, 500), fill=P1)
    d.rounded_rectangle((1480, 458, 1800, 492), 4, fill=P2, outline=LINE)
    d.text((1490, 464), "Add friend…", font=font(18, False), fill=MU)
    # The right half: modes, rules, friends, progress and the Find match button.
    shot = shot.crop((955, 105, 1870, 950))
    return 8.0, [], shot


def scene_outro():
    els = []
    lg = logo_img(10)
    els.append(El(lg, W / 2 - lg.width / 2, 170, 0.2))
    t = text_img("BATTLE NEXUS", 110)
    els.append(El(t, W / 2 - t.width / 2, 360, 0.5))
    s = text_img("Version 1.0.1 out now for Cobblemon 1.8.4 (Fabric, Minecraft 1.21.1).", 44, TX, False)
    els.append(El(s, W / 2 - s.width / 2, 520, 1.0))
    g = text_img("github.com/rickdapretzelstick-cmd/Battle-Nexus", 40, TX)
    els.append(El(g, W / 2 - g.width / 2, 640, 1.5))
    m = text_img("Music: \u201cJRPG Epic Rock Battle Theme #1\u201d by HydroGene (CC0)", 28, MU, False)
    els.append(El(m, W / 2 - m.width / 2, 860, 2.0))
    n = text_img("Fan-made Cobblemon mod. Not affiliated with Nintendo, Game Freak, The Pokémon Company, Mojang or the Cobblemon team.", 22, MU, False)
    els.append(El(n, W / 2 - n.width / 2, 910, 2.2))
    return 8.0, els


# Real gameplay, recorded by the dev-only demo recorder (fabric/src/demo): (start s, length s, caption).
FOOTAGE_CLIPS = [
    (3.0, 5.0, "The stadium builds itself around you"),
    (14.5, 6.0, "Then both trainers walk out"),
    (27.5, 3.5, "VS intro, with your partner Pokémon"),
    (33.0, 10.0, "Real Cobblemon battles, Level 50 for both sides"),
    (68.0, 8.0, "Every move is played in both players' games"),
]


def scene_footage(path):
    return sum(c[1] for c in FOOTAGE_CLIPS), [], None, (path, FOOTAGE_CLIPS)


def caption_card(text):
    k = text_img("RECORDED IN GAME", 22, RED)
    c = text_img(text, 40, TX)
    w = max(k.width, c.width) + 56
    card = Image.new("RGBA", (w, 118), (0, 0, 0, 0))
    ImageDraw.Draw(card).rounded_rectangle((0, 0, w - 1, 117), 10, fill=(15, 17, 21, 225), outline=LINE + (255,), width=2)
    ImageDraw.Draw(card).rectangle((0, 22, 6, 96), fill=RED + (255,))
    card.alpha_composite(k, (28, 18))
    card.alpha_composite(c, (28, 52))
    return card


def footage_frames(ffmpeg, path, start, length):
    """Decoded 1920x1080 RGB frames of [start, start+length) of the recording."""
    p = subprocess.Popen([ffmpeg, "-loglevel", "error", "-ss", f"{start:.2f}", "-t", f"{length:.2f}", "-i", path,
                          "-vf", f"fps={FPS},scale={W}:{H}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], stdout=subprocess.PIPE)
    size = W * H * 3
    n = int(round(length * FPS))
    last = None
    for _ in range(n):
        b = p.stdout.read(size)
        if len(b) == size:
            last = Image.frombytes("RGB", (W, H), b)
        if last is not None:
            yield last
    p.stdout.close()
    p.wait()


# ---------------------------------------------------------------- the hook-first cut (YouTube)
#
# Gameplay from the first frame with a big hook line, a cut every 3-5 s, every point said in one line over
# footage instead of reading slides, and a clear ending: free download, link below. Times are in the recording.

def hook_img(lines, size=104):
    """Big outlined lines, centred, for the opening seconds."""
    f = font(size, True)
    imgs = []
    for ln in lines:
        box = f.getbbox(ln, stroke_width=8)
        im = Image.new("RGBA", (box[2] - box[0] + 16, box[3] - box[1] + 16), (0, 0, 0, 0))
        ImageDraw.Draw(im).text((8 - box[0], 8 - box[1]), ln, font=f, fill=TX, stroke_width=8, stroke_fill=(10, 11, 14))
        imgs.append(im)
    w = max(i.width for i in imgs) + 40
    h = sum(i.height for i in imgs) + 14 * (len(imgs) - 1) + 40
    out = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    y = 0
    for i in imgs:
        out.alpha_composite(i, ((w - i.width) // 2, y))
        y += i.height + 14
    ImageDraw.Draw(out).rectangle((w // 2 - 90, h - 22, w // 2 + 90, h - 12), fill=RED + (255,))
    return out


def scene_brand():
    els = []
    lg = logo_img(12)
    els.append(El(lg, W / 2 - lg.width / 2, 300, 0.0, 0.35))
    t = text_img("BATTLE NEXUS", 150)
    els.append(El(t, W / 2 - t.width / 2, 520, 0.15, 0.35))
    s2 = text_img("A free mod for Cobblemon", 46, MU, False)
    els.append(El(s2, W / 2 - s2.width / 2, 710, 0.4, 0.35))
    return 2.6, els


def scene_cta():
    els = []
    t = text_img("Download it free", 120)
    els.append(El(t, W / 2 - t.width / 2, 250, 0.1, 0.4))
    s2 = text_img("Link in the description: CurseForge and GitHub", 50, TX, False)
    els.append(El(s2, W / 2 - s2.width / 2, 430, 0.4, 0.4))
    v = text_img("Version 1.0.1 · Cobblemon 1.8.4 · Fabric, Minecraft 1.21.1", 38, MU, False)
    els.append(El(v, W / 2 - v.width / 2, 530, 0.7, 0.4))
    lg = logo_img(8)
    els.append(El(lg, W / 2 - lg.width / 2, 640, 0.9, 0.4))
    m = text_img("Music: \u201cJRPG Epic Rock Battle Theme #1\u201d by HydroGene (CC0)", 28, MU, False)
    els.append(El(m, W / 2 - m.width / 2, 880, 1.1))
    n = text_img("Fan-made Cobblemon mod. Not affiliated with Nintendo, Game Freak, The Pokémon Company, Mojang or the Cobblemon team.", 22, MU, False)
    els.append(El(n, W / 2 - n.width / 2, 930, 1.2))
    return 6.0, els


def build_hook(shot_path, footage):
    clip = lambda start, length, cap=None, hook=None: {"clip": (footage, start, length), "cap": cap, "hook": hook}
    idea_len, idea_els = scene_idea()
    shot = scene_screenshot(shot_path)
    return [
        # 0-9 s: the hook. Action first, the promise in big words.
        clip(35.5, 3.0, hook=["Online Pokémon battles", "in your own Minecraft world"]),
        clip(38.5, 3.0, hook=["No server.", "No host. Anyone."]),
        clip(27.6, 3.3, hook=None),                                   # the VS intro
        {"slide": scene_brand()},
        # How a match starts.
        clip(3.0, 4.5, "Press N, Find match: a stadium builds itself"),
        clip(15.0, 4.0, "Both trainers walk out"),
        clip(42.0, 4.0, "Real Cobblemon battles, Level 50 for both sides"),
        # Why you can trust it, each point over footage.
        {"slide": (5.0, idea_els)},
        clip(47.5, 3.8, "Every move is locked in before it's shown. No peeking."),
        clip(64.5, 4.0, "Only caught, bred or traded Pokémon go ranked"),
        clip(70.5, 4.0, "Results signed by both players: a public ranked ladder"),
        clip(86.5, 4.0, "Team preview, standard clauses, a turn timer"),
        clip(92.5, 4.0, "Singles and Doubles, Level 50 or 100"),
        {"slide": (4.0, shot[1], shot[2])},
        clip(102.5, 4.5, "Battle your friends, or queue for ranked"),
        {"slide": scene_cta()},
    ]


def build(shot_path, footage_path=None):
    scenes = [scene_title(),
              scene_list("The problem", "Online Cobblemon battles today", [
                  ("You need a shared server", "Someone has to host it, pay for it, and be trusted by everyone on it."),
                  ("Anyone can spawn a perfect team", "Nothing tells a caught Pokémon from one typed into a command."),
                  ("There is no real ladder", "No ratings, no seasons, no way to know who is actually good."),
              ], 8.0),
              scene_idea(),
              scene_list("Fair play", "Nobody can cheat the battle", [
                  ("Moves are locked in before they are shown", "Each game commits to its move first, so nobody can react to yours."),
                  ("Both games must agree", "If the two copies of the battle ever differ, it is called off. No faked wins."),
                  ("No stalling", "60 seconds a turn: run out and a move is picked for you. 7 minutes a battle: run out and you lose."),
              ], 8.0),
              scene_list("Legit Pokémon", "Stats don't matter. Origin does.", [
                  ("Register your team", "Each Pokémon is checked: who caught it, how, and where."),
                  ("Caught, bred or traded: ranked", "Perfect IVs and EVs are fine. Breeding and training are the point."),
                  ("Spawned in or admin-made: casual only", "Commands and edits can't reach the ladder."),
              ], 8.0, accent_first=True),
              scene_list("The ladder", "Ranked, with nothing hosted", [
                  ("Signed by both players", "Every result is signed by both players' Minecraft accounts."),
                  ("Shared over the BitTorrent DHT", "No database, no server: the same network torrents use to find peers."),
                  ("A public Glicko-2 ladder", "Rebuilt every hour on a public page. Tiers from Wood up, named after Minecraft materials."),
              ], 9.0),
              scene_list("Competitive", "Built like real competitive play", [
                  ("Team preview", "See both teams, pick your lead. They can't see your pick until both are in."),
                  ("Singles and Doubles", "Doubles is bring 6, pick 4, like VGC. Level 50, Level 100 or as registered."),
                  ("Standard clauses", "Species, Item, Sleep, OHKO, Evasion and Moody clauses. No Mythicals on the ladder."),
              ], 9.0),
              scene_list("The show", "Every battle gets an entrance", [
                  ("A stadium builds itself around you", "Block by block, then both trainers walk out."),
                  ("VS intro with your partner", "Your favourite Pokémon stands beside you on the split screen."),
                  ("Battle music", "Its own volume slider, or drop in your own Note Block song."),
              ], 7.0)]
    if footage_path:
        scenes.append(scene_footage(footage_path))
    scenes += [scene_screenshot(shot_path),
              scene_outro()]
    return scenes


# ---------------------------------------------------------------- background and render loop

def make_bg():
    bg = Image.new("RGBA", (W, H), BG + (255,))
    d = ImageDraw.Draw(bg)
    for x in range(0, W, 64):
        d.line((x, 0, x, H), fill=(19, 21, 26, 255))
    for y in range(0, H, 64):
        d.line((0, y, W, y), fill=(19, 21, 26, 255))
    return bg


random.seed(7)
SQUARES = [(random.uniform(0, W), random.uniform(0, H), random.choice([8, 12, 16]), random.uniform(10, 30), random.random() < 0.12)
           for _ in range(40)]


def draw_squares(frame, t):
    d = ImageDraw.Draw(frame)
    for x, y, s, v, red in SQUARES:
        yy = (y - t * v) % (H + 40) - 20
        c = (60, 30, 34, 255) if red else (30, 34, 41, 255)
        d.rectangle((x, yy, x + s, yy + s), fill=c)


def main():
    ffmpeg, shot, out, music = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
    footage = sys.argv[5] if len(sys.argv) > 5 else None
    if footage and "--old" not in sys.argv:
        return render_timeline(ffmpeg, build_hook(shot, footage), out, music)
    scenes = build(shot, footage)
    total = sum(s[0] for s in scenes)
    bg = make_bg()
    proc = subprocess.Popen([ffmpeg, "-y", "-loglevel", "error",
                             "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
                             "-i", music,
                             "-filter_complex", f"[1:a]volume=0.85,afade=t=in:d=1.5,afade=t=out:st={total - 3:.2f}:d=3[a]",
                             "-map", "0:v", "-map", "[a]", "-t", f"{total:.2f}",
                             "-c:v", "libx264", "-preset", "medium", "-crf", "18", "-pix_fmt", "yuv420p",
                             "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", out], stdin=subprocess.PIPE)
    start = 0.0
    n = 0
    for sc in scenes:
        length, els = sc[0], sc[1]
        if len(sc) > 3 and sc[3]:
            path, clips = sc[3]
            for (cs, cl, ctext) in clips:
                card = caption_card(ctext)
                for i, fr in enumerate(footage_frames(ffmpeg, path, cs, cl)):
                    t = i / FPS
                    frame = fr.convert("RGBA")
                    # caption slides in after a beat; a short fade at each cut
                    k = ease((t - 0.3) / 0.5)
                    if k > 0:
                        c = card.copy()
                        c.putalpha(c.getchannel("A").point(lambda a: int(a * k)))
                        frame.alpha_composite(c, (60, H - 190 + int(24 * (1 - k))))
                    fa = max(0.0, min(1.0, t / 0.25, (cl - t) / 0.25))
                    if fa < 1:
                        frame = Image.blend(bg, frame, fa)
                    proc.stdin.write(frame.convert("RGB").tobytes())
                    n += 1
            start += length
            print(f"footage done at {start:.1f}s ({n} frames)", flush=True)
            continue
        shot_img = sc[2] if len(sc) > 2 else None
        frames = int(round(length * FPS))
        for i in range(frames):
            t = i / FPS
            # fade the scene in and out (0.4 s each)
            sa = min(1.0, t / 0.4, (length - t) / 0.4)
            sa = max(0.0, sa)
            frame = bg.copy()
            draw_squares(frame, start + t)
            if shot_img is not None:
                z = 0.86 + 0.06 * (t / length)
                sh = int(H * z)
                sw = int(shot_img.width * sh / shot_img.height)
                im = shot_img.resize((sw, sh), Image.LANCZOS).convert("RGBA")
                card = Image.new("RGBA", (sw + 8, sh + 8), LINE + (255,))
                card.alpha_composite(im, (4, 4))
                frame.alpha_composite(card, ((W - sw) // 2 - 4, (H - sh) // 2 + 30))
                cap = text_img("The Nexus screen, in game: Battle tab", 34, TX)
                frame.alpha_composite(cap, (W // 2 - cap.width // 2, 12))
                if sa < 1:
                    frame = Image.blend(bg, frame, sa)
            for e in els:
                e.draw(frame, t, sa)
            proc.stdin.write(frame.convert("RGB").tobytes())
            n += 1
        start += length
        print(f"scene done at {start:.1f}s ({n} frames)", flush=True)
    proc.stdin.close()
    proc.wait()
    print("exit", proc.returncode)


def item_length(it):
    return it["clip"][2] if "clip" in it else it["slide"][0]


def draw_slide(sc, t, start, bg):
    length, els = sc[0], sc[1]
    shot_img = sc[2] if len(sc) > 2 else None
    sa = max(0.0, min(1.0, t / 0.25, (length - t) / 0.25))
    frame = bg.copy()
    draw_squares(frame, start + t)
    if shot_img is not None:
        z = 0.86 + 0.06 * (t / length)
        sh = int(H * z)
        sw = int(shot_img.width * sh / shot_img.height)
        im = shot_img.resize((sw, sh), Image.LANCZOS).convert("RGBA")
        card = Image.new("RGBA", (sw + 8, sh + 8), LINE + (255,))
        card.alpha_composite(im, (4, 4))
        frame.alpha_composite(card, ((W - sw) // 2 - 4, (H - sh) // 2 + 30))
        cap = text_img("The Nexus screen, in game", 34, TX)
        frame.alpha_composite(cap, (W // 2 - cap.width // 2, 12))
        if sa < 1:
            frame = Image.blend(bg, frame, sa)
    for e in els:
        e.draw(frame, t, sa)
    return frame


def make_hook_band():
    """A soft dark band behind the hook lines, so they read over a busy battle screen."""
    band = Image.new("RGBA", (W, 340), (0, 0, 0, 0))
    d = ImageDraw.Draw(band)
    for y in range(340):
        a = int(150 * math.sin(math.pi * y / 340))
        d.line((0, y, W, y), fill=(8, 9, 12, a))
    return band


HOOK_BAND = make_hook_band()


def render_timeline(ffmpeg, items, out, music):
    total = sum(item_length(i) for i in items)
    bg = make_bg()
    proc = subprocess.Popen([ffmpeg, "-y", "-loglevel", "error",
                             "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
                             "-i", music,
                             "-filter_complex", f"[1:a]volume=0.9,afade=t=out:st={total - 2.5:.2f}:d=2.5[a]",
                             "-map", "0:v", "-map", "[a]", "-t", f"{total:.2f}",
                             "-c:v", "libx264", "-preset", "medium", "-crf", "18", "-pix_fmt", "yuv420p",
                             "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", out], stdin=subprocess.PIPE)
    start, n = 0.0, 0
    for it in items:
        length = item_length(it)
        if "clip" in it:
            path, cs, cl = it["clip"]
            card = caption_card(it["cap"]) if it["cap"] else None
            hook = hook_img(it["hook"]) if it["hook"] else None
            for i, fr in enumerate(footage_frames(ffmpeg, path, cs, cl)):
                t = i / FPS
                frame = fr.convert("RGBA")
                if hook is not None:
                    k = ease((t - 0.05) / 0.25)
                    if k > 0:
                        frame.alpha_composite(HOOK_BAND.point(lambda v: v) if k >= 1 else
                                              Image.blend(Image.new("RGBA", HOOK_BAND.size, (0, 0, 0, 0)), HOOK_BAND, k), (0, 240))
                        hk = hook.copy()
                        hk.putalpha(hk.getchannel("A").point(lambda a: int(a * k)))
                        frame.alpha_composite(hk, ((W - hook.width) // 2, 300 + int(30 * (1 - k))))
                if card is not None:
                    k = ease((t - 0.15) / 0.3)
                    if k > 0:
                        c = card.copy()
                        c.putalpha(c.getchannel("A").point(lambda a: int(a * k)))
                        frame.alpha_composite(c, (60, H - 190 + int(24 * (1 - k))))
                proc.stdin.write(frame.convert("RGB").tobytes())
                n += 1
        else:
            sc = it["slide"]
            for i in range(int(round(length * FPS))):
                proc.stdin.write(draw_slide(sc, i / FPS, start, bg).convert("RGB").tobytes())
                n += 1
        start += length
        print(f"{start:5.1f}s  {n} frames", flush=True)
    proc.stdin.close()
    proc.wait()
    print("exit", proc.returncode)


if __name__ == "__main__":
    main()
