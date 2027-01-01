#!/usr/bin/env python3
"""Generates every HomeDrop icon (Android adaptive/legacy/round, Windows png/ico) from one geometric "D".
Run from the repo root:  python3 tools/make_icons.py
"""
from PIL import Image, ImageDraw
import os

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RES = os.path.join(ROOT, "android/app/src/main/res")
WIN = os.path.join(ROOT, "windows/src-tauri/icons")

C1 = (26, 160, 255)   # top-left
C2 = (10, 63, 214)    # bottom-right
SS = 8                # supersampling


def d_mask(h=1000):
    """White D on black, drawn at 8x then reduced. Height = h px. Returns (mask, optical_shift_px)."""
    H = h * SS
    t = 0.215 * H            # stem / bowl thickness
    W = 0.86 * H             # overall width
    big = Image.new("L", (int(W) + 4, H + 4), 0)
    d = ImageDraw.Draw(big)
    # outer: full semicircle on the right, small radius on the left
    d.rounded_rectangle([W * 0.3, 0, W, H], radius=H / 2, corners=(False, True, True, False), fill=255)
    d.rounded_rectangle([0, 0, W * 0.6, H], radius=0.07 * H, corners=(True, False, False, True), fill=255)
    # counter
    d.rounded_rectangle([t, t, W - t, H - t], radius=H / 2 - t, corners=(False, True, True, False), fill=0)
    m = big.crop(big.getbbox()).resize((int(W / SS), h), Image.LANCZOS)
    # optical centre: a D is heavier on the left (stem). Move it half-way towards its centre of mass.
    px = m.load(); w, hh = m.size
    tot = sx = 0
    for y in range(0, hh, 2):
        for x in range(w):
            v = px[x, y]
            tot += v; sx += v * x
    centroid = sx / tot
    shift = 0.5 * (w / 2 - centroid)
    return m, shift


def place_d(canvas_size, height_frac, mask_cache=[]):
    if not mask_cache:
        mask_cache.append(d_mask())
    m, shift = mask_cache[0]
    ch = int(canvas_size * height_frac)
    s = ch / m.size[1]
    mm = m.resize((max(1, round(m.size[0] * s)), ch), Image.LANCZOS)
    layer = Image.new("L", (canvas_size, canvas_size), 0)
    x = round((canvas_size - mm.size[0]) / 2 + shift * s)
    y = round((canvas_size - ch) / 2)
    layer.paste(mm, (x, y))
    return layer


def gradient(size):
    g = Image.new("RGB", (size, size))
    px = g.load()
    for y in range(size):
        for x in range(size):
            t = (x + y) / (2 * (size - 1))
            px[x, y] = tuple(round(C1[i] + (C2[i] - C1[i]) * t) for i in range(3))
    return g


def full_icon(size, shape):
    """Gradient tile with white D. shape: 'rounded' | 'round'."""
    S = size * 4
    img = gradient(S).convert("RGBA")
    white = Image.new("RGBA", (S, S), (255, 255, 255, 255))
    img.paste(white, (0, 0), place_d(S, 0.50))
    mask = Image.new("L", (S, S), 0)
    dr = ImageDraw.Draw(mask)
    if shape == "round":
        dr.ellipse((0, 0, S - 1, S - 1), fill=255)
    else:
        dr.rounded_rectangle((0, 0, S - 1, S - 1), radius=int(S * 0.22), fill=255)
    img.putalpha(mask)
    return img.resize((size, size), Image.LANCZOS)


def adaptive_fg(size):
    S = size * 4
    layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    white = Image.new("RGBA", (S, S), (255, 255, 255, 255))
    layer.paste(white, (0, 0), place_d(S, 0.36))
    return layer.resize((size, size), Image.LANCZOS)


def main():
    dens = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
    for k, v in dens.items():
        d = os.path.join(RES, f"mipmap-{k}")
        os.makedirs(d, exist_ok=True)
        adaptive_fg(round(108 * v)).save(os.path.join(d, "ic_launcher_foreground.png"))
        full_icon(round(48 * v), "rounded").save(os.path.join(d, "ic_launcher.png"))
        full_icon(round(48 * v), "round").save(os.path.join(d, "ic_launcher_round.png"))
    full_icon(512, "rounded").save(os.path.join(WIN, "icon.png"))
    sizes = [16, 24, 32, 48, 64, 128, 256]
    base = full_icon(256, "rounded")
    base.save(os.path.join(WIN, "icon.ico"), sizes=[(s, s) for s in sizes])


if __name__ == "__main__":
    main()
