"""Builds docs/readme/themes-strip.jpg and docs/readme/avatars.jpg from the app's real themes and avatars.

Run from anywhere: python tools/readme/make_readme_images.py   (needs Pillow; ffmpeg on PATH for Lumen's own theme)
Theme names, light/dark and colours are read from SelenePalettes.kt / SeleneSwatches.kt, wallpapers from
SeleneWallpapers.kt, so the images follow the app.
"""
import os, re, subprocess, tempfile
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
THEME = os.path.join(ROOT, "app/src/main/kotlin/dev/odinportal/lumen/home/theme")
ASSETS = os.path.join(ROOT, "app/src/main/assets/third_party")
FONTS = os.path.join(ROOT, "app/src/main/res/font")
OUT = os.path.join(ROOT, "docs/readme")
BG = (8, 11, 20)


def read(name):
    with open(os.path.join(THEME, name), encoding="utf-8") as f:
        return f.read()


def themes():
    pal = re.findall(r'LumenPalette\(\s*"([^"]+)",\s*"([^"]+)",\s*light\s*=\s*(true|false)', read("SelenePalettes.kt"))
    sw = {k: [tuple(int(h[i:i + 2], 16) for i in (2, 4, 6)) for h in re.findall(r"0x(FF[0-9A-Fa-f]{6})", v)]
          for k, v in re.findall(r'"([a-z0-9-]+)" to listOf\((Color\(0x[^)]*\)(?:, Color\(0x[^)]*\))*)\)', read("SeleneSwatches.kt"))}
    # each palette's accent (the first colour after its light flag), as the theme picker shows it
    acc = dict(re.findall(r'LumenPalette\(\s*"([^"]+)"(?:(?!LumenPalette\().)*?accent = Color\(0x[0-9A-Fa-f]{2}([0-9A-Fa-f]{6})', read("SelenePalettes.kt"), re.S))
    wp = dict(re.findall(r'"([a-z0-9-]+)" to listOf\("([^"]+)"', read("SeleneWallpapers.kt")))
    out = []
    for tid, name, light in pal:
        colours = list(sw[tid])
        if tid in acc:
            colours[3] = tuple(int(acc[tid][i:i + 2], 16) for i in (0, 2, 4))
        out.append((tid, name, light == "true", colours, wp.get(tid)))
    return out


def wallpaper(tid, path):
    if path:
        return Image.open(os.path.join(ASSETS, "wallpapers", path)).convert("RGB")
    # Lumen's own theme has no wallpaper: a frame of its looping backdrop video.
    tmp = os.path.join(tempfile.gettempdir(), "lumen-backdrop-frame.png")
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-ss", "2", "-i",
                    os.path.join(ASSETS, "backdrop", "selene-background.mp4"), "-frames:v", "1", tmp], check=True)
    return Image.open(tmp).convert("RGB")


def cover(im, w, h):
    s = max(w / im.width, h / im.height)
    im = im.resize((round(im.width * s), round(im.height * s)), Image.LANCZOS)
    l, t = (im.width - w) // 2, (im.height - h) // 2
    return im.crop((l, t, l + w, t + h))


def pill(d, x, y, w, h, c):
    d.rounded_rectangle((x, y, x + w, y + h), radius=h // 2, fill=c)


def mix(a, b, t):
    return tuple(round(a[i] * (1 - t) + b[i] * t) for i in range(3))


def themes_strip():
    # Lumen's own theme stays out so the 22 wallpapers sit in two even rows of 11, as in Selene
    ts = [t for t in themes() if t[1] != "Lumen"]
    per_row = (len(ts) + 1) // 2
    S = 2  # supersample for clean slanted edges
    cw, ch, slant, gap = 136 * S, 248 * S, 26 * S, 2 * S
    label_h, pad, row_gap = 50 * S, 14 * S, 10 * S
    W = pad * 2 + per_row * (cw + gap) + slant
    H = pad * 2 + 2 * (ch + label_h) + row_gap
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    bold = ImageFont.truetype(os.path.join(FONTS, "noto_sans_semibold.ttf"), 15 * S)
    small = ImageFont.truetype(os.path.join(FONTS, "noto_sans_regular.ttf"), 11 * S)
    for i, (tid, name, light, sw, wp) in enumerate(ts):
        r, c = divmod(i, per_row)
        x0 = pad + c * (cw + gap)
        y0 = pad + r * (ch + label_h + row_gap)
        tile = cover(wallpaper(tid, wp), cw + slant, ch)
        td = ImageDraw.Draw(tile)
        bg, step, text, accent = sw[0], sw[1], sw[2], sw[3]
        # the theme's colour chips: accent and a muted control, then text and a dim line
        py = ch - 64 * S
        pill(td, slant // 2 + 14 * S, py, 46 * S, 20 * S, accent)
        pill(td, slant // 2 + 66 * S, py, 46 * S, 20 * S, mix(step, text, 0.35) if not light else text)
        pill(td, slant // 2 + 14 * S, py + 30 * S, 30 * S, 7 * S, text if light else mix(text, bg, 0.25))
        pill(td, slant // 2 + 50 * S, py + 30 * S, 22 * S, 7 * S, mix(text, bg, 0.6) if not light else text)
        mask = Image.new("L", tile.size, 0)
        ImageDraw.Draw(mask).polygon([(slant, 0), (cw + slant, 0), (cw, ch), (0, ch)], fill=255)
        img.paste(tile, (x0, y0), mask)
        ty = y0 + ch + 14 * S
        d.text((x0 + 4 * S, ty), name, font=bold, fill=(235, 238, 245))
        nw = d.textlength(name, font=bold)
        tag = "light" if light else "dark"
        if nw + 7 * S + d.textlength(tag, font=small) <= cw - 2 * S:  # like Selene, drop the tag when it doesn't fit
            d.text((x0 + 4 * S + nw + 7 * S, ty + 4 * S), tag, font=small, fill=(130, 138, 155))
    img = img.resize((W // S, H // S), Image.LANCZOS)
    img.save(os.path.join(OUT, "themes-strip.jpg"), quality=86, optimize=True, progressive=True)
    return len(ts), img.size


def avatars(cols=12, rows=3):
    d0 = os.path.join(ASSETS, "avatars")
    files = sorted(f for f in os.listdir(d0) if f.endswith(".jpg"))
    n = cols * rows
    pick = [files[round(i * (len(files) - 1) / (n - 1))] for i in range(n)]
    S, size, gap, pad = 2, 118, 20, 18
    W = pad * 2 + cols * size + (cols - 1) * gap
    H = pad * 2 + rows * size + (rows - 1) * gap
    img = Image.new("RGB", (W * S, H * S), BG)
    mask = Image.new("L", (size * S, size * S), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, size * S - 1, size * S - 1), fill=255)
    d = ImageDraw.Draw(img)
    for i, f in enumerate(pick):
        r, c = divmod(i, cols)
        x, y = (pad + c * (size + gap)) * S, (pad + r * (size + gap)) * S
        a = Image.open(os.path.join(d0, f)).convert("RGB").resize((size * S, size * S), Image.LANCZOS)
        img.paste(a, (x, y), mask)
        d.ellipse((x, y, x + size * S - 1, y + size * S - 1), outline=(230, 232, 240), width=2)
    img = img.resize((W, H), Image.LANCZOS)
    img.save(os.path.join(OUT, "avatars.jpg"), quality=86, optimize=True, progressive=True)
    return n, img.size


if __name__ == "__main__":
    print("themes-strip.jpg", themes_strip())
    print("avatars.jpg", avatars())
