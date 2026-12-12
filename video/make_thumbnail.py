"""YouTube thumbnail (1280x720) from a real frame of the recording: python video/make_thumbnail.py <frame.png> <out.png>"""
import sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont, ImageEnhance

W, H = 1280, 720
RED, LIGHT, TX, INK = (229, 72, 77), (236, 239, 243), (241, 243, 246), (10, 11, 14)
FONT = "C:/Windows/Fonts/bahnschrift.ttf"


def font(size, bold=True):
    f = ImageFont.truetype(FONT, size)
    try:
        f.set_variation_by_name("Bold" if bold else "Regular")
    except Exception:
        pass
    return f


def mark(cell):
    """The Battle Nexus mark: two pixel chevrons clashing, red and white."""
    im = Image.new("RGBA", (16 * cell, 16 * cell), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    def px(x, y, c):
        d.rectangle((x * cell, y * cell, (x + 1) * cell - 1, (y + 1) * cell - 1), fill=c)
    for row in range(3, 13):
        dd = int(abs(row - 7.5) - 0.5)
        for k in range(3):
            px(4 - dd + k, row, RED)
            px(11 + dd - k, row, LIGHT)
    for x in (7, 8):
        px(x, 6, RED); px(x, 9, RED); px(x, 7, LIGHT); px(x, 8, LIGHT)
    return im


def outlined(text, size, fill, stroke=10):
    f = font(size)
    box = f.getbbox(text, stroke_width=stroke)
    im = Image.new("RGBA", (box[2] - box[0] + 8, box[3] - box[1] + 8), (0, 0, 0, 0))
    ImageDraw.Draw(im).text((4 - box[0], 4 - box[1]), text, font=f, fill=fill, stroke_width=stroke, stroke_fill=INK)
    return im


def main():
    src = Image.open(sys.argv[1]).convert("RGB")
    # Strip the "Press R to move around" hint above Charizard's head: repaint it from the stands just above.
    strip = src.crop((560, 196, 1240, 214)).resize((680, 34))
    src.paste(strip, (560, 212))
    # Tight on Charizard, away from the battle interface; Charizard sits right of centre.
    shot = src.crop((140, 150, 1100, 690)).resize((W, H), Image.LANCZOS)
    shot = ImageEnhance.Contrast(ImageEnhance.Color(shot).enhance(1.25)).enhance(1.1)
    canvas = shot.convert("RGBA")
    # Dark from the left, so the words pop.
    shade = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(shade)
    for x in range(W):
        a = int(max(0, 215 * (1 - x / 760)) ** 1.0)
        d.line((x, 0, x, H), fill=(8, 9, 12, min(215, a)))
    canvas.alpha_composite(shade)
    # Words: a small red tag, then NO / SERVER huge.
    tag = Image.new("RGBA", (0, 0))
    t = font(40)
    label = "ONLINE POKÉMON BATTLES"
    tb = t.getbbox(label)
    tag = Image.new("RGBA", (tb[2] + 36, 62), RED + (255,))
    ImageDraw.Draw(tag).text((18, 9 - tb[1] + 6), label, font=t, fill=TX)
    canvas.alpha_composite(tag, (52, 70))
    no = outlined("NO", 220, TX)
    sv = outlined("SERVER", 178, RED)
    canvas.alpha_composite(no, (40, 140))
    canvas.alpha_composite(sv, (40, 140 + no.height - 20))
    # The mark and the name, bottom left.
    m = mark(6)
    canvas.alpha_composite(m, (52, H - m.height - 34))
    name = outlined("BATTLE NEXUS", 54, TX, 6)
    canvas.alpha_composite(name, (52 + m.width + 16, H - 34 - m.height // 2 - name.height // 2 - 4))
    # A thin red frame line at the bottom, like the mod's accent bar.
    ImageDraw.Draw(canvas).rectangle((0, H - 10, W, H), fill=RED + (255,))
    canvas.convert("RGB").save(sys.argv[2], quality=95)


if __name__ == "__main__":
    main()
