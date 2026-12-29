#!/usr/bin/env python3
"""Deterministic procedural asset pipeline for RustCore GP.

Generates all runtime models (glTF 2.0 binary .glb), 2048x2048 PNG textures
and 48 kHz 16-bit PCM audio banks using only the Python standard library.
Every byte is deterministic (fixed integer seeds, no timestamps). Parallel
work is done with multiprocessing so CI asset generation stays fast.

Usage:
    python3 tools/gen_assets.py [--out DIR] [--jobs N]
    python3 tools/gen_assets.py --verify [--out DIR]
"""

import argparse
import array
import hashlib
import json
import math
import multiprocessing as mp
import os
import struct
import sys
import time
import wave
import zlib
from functools import partial

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_OUT = os.path.join(ROOT, "android-app", "app", "src", "main", "assets")

CIRCUITS = ["parkland", "figure8", "mountain", "harbor", "desert", "sunset"]
TEAM_NAMES = [
    "Scuderia Rosso", "Silberpfeil GP", "Toro Volt", "Papaya Aero", "Alpine Bleu",
    "Aston Verde", "Williams Bleu", "Haas Weiss", "Sauber Quadrifoglio", "Apex Racing",
]
TEAM_NUMBERS = ["01", "02", "03", "04", "05", "06", "07", "08", "09", "10"]
TEAM_COLORS = [
    (220, 28, 22), (200, 210, 220), (28, 46, 120), (246, 116, 16), (26, 92, 200),
    (16, 108, 76), (28, 78, 220), (228, 230, 236), (184, 16, 22), (6, 154, 160),
]
TEX_SIZE = 2048
TILE = 128
LIVERY_TILE = 512

# ---------------------------------------------------------------------------
# Low-level PNG writer
# ---------------------------------------------------------------------------
def _png_chunk(tag, data):
    return (struct.pack(">I", len(data)) + tag + data +
            struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

def write_png(path, width, height, rows, level=3):
    """rows: iterable of bytes objects each width*3 bytes (RGB)."""
    raw = bytearray()
    for row in rows:
        raw.append(0)
        raw.extend(row)
    data = zlib.compress(bytes(raw), level)
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    png = b"\x89PNG\r\n\x1a\n" + _png_chunk(b"IHDR", ihdr) + _png_chunk(b"IDAT", data) + _png_chunk(b"IEND", b"")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(png)
    return len(png)

def tile_to_rows(tile, tile_w, tile_h, size=TEX_SIZE):
    """Repeat a tile of RGB bytes to a square image of `size`."""
    reps = size // tile_w
    full_rows = []
    for y in range(tile_h):
        row = bytes(tile[y * tile_w * 3:(y + 1) * tile_w * 3])
        full_rows.append(row * reps)
    yreps = size // tile_h
    rows = []
    for yr in range(yreps):
        rows.extend(full_rows)
    return rows

def upscale_rows(tile, tile_w, tile_h, scale, size=TEX_SIZE):
    """Nearest-neighbour integer upscale of RGB bytes."""
    out = []
    for y in range(tile_h):
        row = tile[y * tile_w * 3:(y + 1) * tile_w * 3]
        exp = bytearray(tile_w * scale * 3)
        for x in range(tile_w):
            r, g, b = row[x * 3], row[x * 3 + 1], row[x * 3 + 2]
            base = x * scale * 3
            for k in range(scale):
                exp[base + k * 3] = r
                exp[base + k * 3 + 1] = g
                exp[base + k * 3 + 2] = b
        eb = bytes(exp)
        for _ in range(scale):
            out.append(eb)
    if len(out) != size:
        out = out[:size]
    return out

# ---------------------------------------------------------------------------
# Deterministic hashing / tiling noise helpers
# ---------------------------------------------------------------------------
def ihash(x, y, seed):
    h = (x * 374761393 + y * 668265263 + seed * 2147483647) & 0xFFFFFFFF
    h = (h ^ (h >> 13)) * 1274126177 & 0xFFFFFFFF
    h ^= h >> 16
    return h

def noise01(x, y, seed):
    return (ihash(x, y, seed) & 0xFFFF) / 65535.0

def _clamp8(v):
    return 0 if v < 0 else (255 if v > 255 else int(v))

def _norm_texel(r, g, b):
    s = math.sqrt(r * r + g * g + b * b) or 1.0
    r, g, b = r / s, g / s, b / s
    return (_clamp8((r * 0.5 + 0.5) * 255), _clamp8((g * 0.5 + 0.5) * 255), _clamp8((b * 0.5 + 0.5) * 255))

def _tile_from_fn(T, fn):
    buf = bytearray(T * T * 3)
    i = 0
    for y in range(T):
        for x in range(T):
            r, g, b = fn(x, y)
            buf[i] = _clamp8(r); buf[i + 1] = _clamp8(g); buf[i + 2] = _clamp8(b)
            i += 3
    return bytes(buf)

def _normal_from_height(T, hfn, strength):
    buf = bytearray(T * T * 3)
    i = 0
    for y in range(T):
        for x in range(T):
            hx1 = hfn((x + 1) % T, y); hx0 = hfn((x - 1) % T, y)
            hy1 = hfn(x, (y + 1) % T); hy0 = hfn(x, (y - 1) % T)
            dx = (hx1 - hx0) * strength
            dy = (hy1 - hy0) * strength
            r, g, b = _norm_texel(-dx, -dy, 1.0)
            buf[i] = r; buf[i + 1] = g; buf[i + 2] = b
            i += 3
    return bytes(buf)

# ---------------------------------------------------------------------------
# Texture recipes
# ---------------------------------------------------------------------------
CIRCUIT_PALETTE = {
    "parkland": {"grass": (42, 122, 38), "grass2": (22, 78, 28), "asphalt": (70, 72, 76), "runoff": (88, 84, 72), "kerb_a": (212, 24, 24), "kerb_b": (238, 238, 232), "wall": (226, 226, 220), "stripe": (190, 24, 28)},
    "figure8": {"grass": (86, 136, 48), "grass2": (48, 98, 34), "asphalt": (64, 66, 72), "runoff": (110, 96, 72), "kerb_a": (24, 72, 190), "kerb_b": (242, 242, 236), "wall": (34, 62, 150), "stripe": (240, 200, 24)},
    "mountain": {"grass": (34, 104, 54), "grass2": (18, 62, 34), "asphalt": (58, 62, 68), "runoff": (92, 88, 82), "kerb_a": (232, 96, 16), "kerb_b": (238, 238, 230), "wall": (196, 202, 204), "stripe": (20, 80, 54)},
    "harbor": {"grass": (64, 108, 88), "grass2": (36, 70, 58), "asphalt": (52, 56, 64), "runoff": (110, 112, 114), "kerb_a": (236, 196, 26), "kerb_b": (28, 28, 32), "wall": (86, 124, 168), "stripe": (236, 236, 240)},
    "desert": {"grass": (170, 132, 72), "grass2": (126, 94, 46), "asphalt": (58, 54, 58), "runoff": (174, 136, 84), "kerb_a": (232, 48, 24), "kerb_b": (246, 240, 228), "wall": (238, 186, 72), "stripe": (120, 42, 22)},
    "sunset": {"grass": (98, 144, 58), "grass2": (58, 104, 44), "asphalt": (72, 64, 72), "runoff": (160, 134, 106), "kerb_a": (226, 64, 44), "kerb_b": (244, 240, 232), "wall": (224, 140, 86), "stripe": (44, 92, 128)},
}

def _puddle(x, y, T, seed):
    # periodic multi-octave smooth value noise
    def layer(scale, sd):
        gx = x * scale / T
        gy = y * scale / T
        x0 = int(math.floor(gx)) % scale
        y0 = int(math.floor(gy)) % scale
        x1 = (x0 + 1) % scale
        y1 = (y0 + 1) % scale
        fx = gx - math.floor(gx); fy = gy - math.floor(gy)
        u = fx * fx * (3 - 2 * fx); v = fy * fy * (3 - 2 * fy)
        a = noise01(x0, y0, sd); b = noise01(x1, y0, sd)
        c = noise01(x0, y1, sd); d = noise01(x1, y1, sd)
        return (a * (1 - u) + b * u) * (1 - v) + (c * (1 - u) + d * u) * v
    return 0.58 * layer(4, seed) + 0.29 * layer(8, seed + 1) + 0.13 * layer(16, seed + 2)

def _tex_circuit(kind, cid, pal, idx):
    """Return (tile_bytes, T). All circuit tiles loop seamlessly."""
    T = TILE
    cseed = (cid + 1) * 977 + idx * 131
    if kind == "asphalt_albedo":
        base = pal["asphalt"]
        def fn(x, y):
            n = noise01(x, y, cseed) * 0.55 + noise01(x // 2, y // 2, cseed + 5) * 0.45
            speck = 22 if noise01(x % 17, y % 13, cseed + 9) > 0.93 else 0
            seam = -14 if (y % 32 == 0) or (x % 64 == 0 and noise01(x, y, cseed + 3) > 0.4) else 0
            v = (n - 0.5) * 34 + speck + seam
            return (base[0] + v, base[1] + v, base[2] + v * 1.04)
        return _tile_from_fn(T, fn), T
    if kind == "asphalt_normal":
        h = lambda x, y: noise01(x, y, cseed) * 0.6 + noise01(x // 2, y // 2, cseed + 4) * 0.4
        return _normal_from_height(T, h, 1.8), T
    if kind == "asphalt_roughness":
        def fn(x, y):
            n = 0.54 + 0.26 * noise01(x // 2, y // 2, cseed + 2)
            g = _clamp8(n * 255)
            return g, g, g
        return _tile_from_fn(T, fn), T
    if kind == "wet_mask":
        seed = cseed + 40
        def fn(x, y):
            p = _puddle(x, y, T, seed)
            val = max(0.0, min(1.0, (p - 0.42) * 2.4))
            g = _clamp8(val * 255)
            return g, g, g
        return _tile_from_fn(T, fn), T
    if kind == "runoff_albedo":
        base = pal["runoff"]
        def fn(x, y):
            n = noise01(x, y, cseed + 7)
            speck = 30 if n > 0.85 else (-18 if n < 0.16 else 0)
            band = 10 * math.sin((x + y) * math.tau * 8 / T)
            return (base[0] + speck + band, base[1] + speck * 0.92 + band, base[2] + speck * 0.8 + band)
        return _tile_from_fn(T, fn), T
    if kind == "runoff_normal":
        h = lambda x, y: noise01(x, y, cseed + 11) * 0.7 + noise01(x // 2, y // 2, cseed + 12) * 0.3
        return _normal_from_height(T, h, 2.6), T
    if kind == "runoff_roughness":
        def fn(x, y):
            n = 0.78 + 0.16 * noise01(x, y, cseed + 13)
            g = _clamp8(n * 255)
            return g, g, g
        return _tile_from_fn(T, fn), T
    if kind == "grass_albedo":
        g1, g2 = pal["grass"], pal["grass2"]
        def fn(x, y):
            t = noise01(x // 2, (y * 2) % T, cseed + 19)
            blade = noise01(x, y, cseed + 20)
            f = 0.25 + 0.55 * t + 0.20 * blade
            return (g2[0] + (g1[0] - g2[0]) * f, g2[1] + (g1[1] - g2[1]) * f, g2[2] + (g1[2] - g2[2]) * f)
        return _tile_from_fn(T, fn), T
    if kind == "grass_normal":
        h = lambda x, y: noise01(x, y, cseed + 21) * 0.8 + noise01(x // 2, y, cseed + 22) * 0.2
        return _normal_from_height(T, h, 3.2), T
    if kind == "grass_roughness":
        def fn(x, y):
            n = 0.86 + 0.10 * noise01(x, y, cseed + 23)
            g = _clamp8(n * 255)
            return g, g, g
        return _tile_from_fn(T, fn), T
    if kind == "kerb_albedo":
        a, b = pal["kerb_a"], pal["kerb_b"]
        def fn(x, y):
            stripe = ((x // 16) + (y // 32)) % 2
            base = a if stripe == 0 else b
            wear = (noise01(x, y, cseed + 29) - 0.5) * 26
            grime = 0 if (y % 63) > 6 else -30
            return (base[0] + wear + grime, base[1] + wear + grime, base[2] + wear + grime)
        return _tile_from_fn(T, fn), T
    if kind == "kerb_normal":
        h = lambda x, y: (1.0 if (x // 16) % 2 == 0 else 0.6) + noise01(x, y, cseed + 31) * 0.15
        return _normal_from_height(T, h, 1.9), T
    if kind == "kerb_roughness":
        def fn(x, y):
            n = 0.58 + 0.18 * noise01(x, y, cseed + 33) + (0.10 if (x // 16) % 2 else 0)
            g = _clamp8(n * 255)
            return g, g, g
        return _tile_from_fn(T, fn), T
    if kind == "wall_albedo":
        base = pal["wall"]; stripe = pal["stripe"]
        def fn(x, y):
            band = ((x // 32) % 4)
            c = stripe if band == 1 else base
            if band == 3 and (y // 16) % 2 == 0:
                c = (236, 236, 240) if base[0] < 200 else (24, 26, 32)
            n = (noise01(x, y, cseed + 37) - 0.5) * 20
            panel = -16 if y % 64 == 0 else 0
            return (c[0] + n + panel, c[1] + n + panel, c[2] + n + panel)
        return _tile_from_fn(T, fn), T
    if kind == "wall_normal":
        h = lambda x, y: (1.0 if y % 64 > 2 else 0.55) + noise01(x, y, cseed + 39) * 0.12
        return _normal_from_height(T, h, 1.4), T
    if kind == "wall_roughness":
        def fn(x, y):
            n = 0.46 + 0.24 * noise01(x, y, cseed + 41)
            g = _clamp8(n * 255)
            return g, g, g
        return _tile_from_fn(T, fn), T
    if kind == "tunnel_albedo":
        def fn(x, y):
            row = (y // 16) % 2
            col = (x // 24) % 2
            base = 92 if row == col else 78
            n = (noise01(x, y, cseed + 47) - 0.5) * 18
            seam = -30 if (x % 48 < 2 or y % 32 < 2) else 0
            lamp = 40 if (y % 64) < 6 else 0
            v = base + n + seam + lamp
            return (v * 0.92, v * 0.98, v * 1.08)
        return _tile_from_fn(T, fn), T
    if kind == "tunnel_normal":
        h = lambda x, y: (1.0 if (x % 48 > 2 and y % 32 > 2) else 0.5) + noise01(x, y, cseed + 49) * 0.1
        return _normal_from_height(T, h, 1.5), T
    if kind == "tunnel_roughness":
        def fn(x, y):
            n = 0.38 + 0.18 * noise01(x, y, cseed + 51)
            g = _clamp8(n * 255)
            return g, g, g
        return _tile_from_fn(T, fn), T
    if kind == "tarmac_night_albedo":
        def fn(x, y):
            n = noise01(x, y, cseed + 53) * 0.6 + noise01(x // 2, y // 2, cseed + 54) * 0.4
            base = 40 + (n - 0.5) * 22
            sparkle = 24 if noise01(x % 19, y % 23, cseed + 55) > 0.95 else 0
            lane = 26 if ((x // 64) % 3 == 1 and y % 32 < 4) else 0
            return (base * 0.88 + sparkle + lane, base * 0.92 + sparkle + lane, base * 1.18 + sparkle + lane)
        return _tile_from_fn(T, fn), T
    if kind == "tarmac_night_normal":
        h = lambda x, y: noise01(x, y, cseed + 57) * 0.55 + noise01(x // 2, y // 2, cseed + 58) * 0.45
        return _normal_from_height(T, h, 2.0), T
    if kind == "tarmac_night_roughness":
        def fn(x, y):
            n = 0.34 + 0.20 * noise01(x // 2, y // 2, cseed + 59)
            g = _clamp8(n * 255)
            return g, g, g
        return _tile_from_fn(T, fn), T
    raise ValueError("unknown circuit texture kind: " + kind)

CIRCUIT_TEXTURE_KINDS = [
    "asphalt_albedo", "asphalt_normal", "asphalt_roughness", "wet_mask",
    "runoff_albedo", "runoff_normal", "runoff_roughness",
    "grass_albedo", "grass_normal", "grass_roughness",
    "kerb_albedo", "kerb_normal", "kerb_roughness",
    "wall_albedo", "wall_normal", "wall_roughness",
]
SPECIAL_TEXTURE_KINDS = {
    "harbor": ["tunnel_albedo", "tunnel_normal", "tunnel_roughness"],
    "desert": ["tarmac_night_albedo", "tarmac_night_normal", "tarmac_night_roughness"],
}

# 5x7 pixel font for racing numbers drawn into liveries.
DIGITS = {
    "0": ["01110", "10001", "10011", "10101", "11001", "10001", "01110"],
    "1": ["00100", "01100", "00100", "00100", "00100", "00100", "01110"],
    "2": ["01110", "10001", "00001", "00010", "00100", "01000", "11111"],
    "3": ["11110", "00001", "00001", "01110", "00001", "00001", "11110"],
    "4": ["00010", "00110", "01010", "10010", "11111", "00010", "00010"],
    "5": ["11111", "10000", "11110", "00001", "00001", "10001", "01110"],
    "6": ["00110", "01000", "10000", "11110", "10001", "10001", "01110"],
    "7": ["11111", "00001", "00010", "00100", "01000", "01000", "01000"],
    "8": ["01110", "10001", "10001", "01110", "10001", "10001", "01110"],
    "9": ["01110", "10001", "10001", "01111", "00001", "00010", "01100"],
}

def _accent_for(team):
    table = [
        (245, 200, 40), (18, 24, 30), (236, 196, 30), (18, 42, 84), (240, 72, 104),
        (212, 232, 60), (236, 236, 240), (196, 24, 28), (236, 236, 240), (242, 242, 246),
    ]
    return table[team % len(table)]

def _livery_tile(team):
    T = LIVERY_TILE
    base = TEAM_COLORS[team]
    acc = _accent_for(team)
    dark = (22, 24, 28)
    buf = bytearray(T * T * 3)
    # background base with subtle panel shading
    for y in range(T):
        shade = 0.86 + 0.20 * (y / T)
        for x in range(T):
            i = (y * T + x) * 3
            buf[i] = _clamp8(base[0] * shade); buf[i + 1] = _clamp8(base[1] * shade); buf[i + 2] = _clamp8(base[2] * shade)
    def rect(x0, y0, x1, y1, c):
        x0 = max(0, x0); y0 = max(0, y0); x1 = min(T, x1); y1 = min(T, y1)
        cr, cg, cb = c
        for y in range(y0, y1):
            off = (y * T + x0) * 3
            row = bytes((cr, cg, cb)) * (x1 - x0)
            buf[off:off + len(row)] = row
    variant = team % 5
    # Distinct stripe motifs per team.
    if variant == 0:      # twin horizontal race stripes
        rect(0, 150, T, 206, acc); rect(0, 222, T, 236, dark); rect(0, 372, T, 400, acc)
    elif variant == 1:    # diagonal slash bands
        for y in range(T):
            for band in range(3):
                cx = int((y * 0.62 + band * 190) % T)
                for x in range(cx, cx + 52):
                    if 110 < y < 420:
                        i = (y * T + (x % T)) * 3
                        c = acc if band % 2 == 0 else dark
                        buf[i] = c[0]; buf[i + 1] = c[1]; buf[i + 2] = c[2]
    elif variant == 2:    # vertical center split + chevrons
        rect(0, 0, 96, T, acc); rect(T - 96, 0, T, T, acc)
        for y in range(90, 430, 68):
            for dx in range(-64, 65):
                x = T // 2 + dx
                yy = y + abs(dx) // 2
                if 0 <= yy < T:
                    i = (yy * T + x) * 3
                    buf[i] = acc[0]; buf[i + 1] = acc[1]; buf[i + 2] = acc[2]
    elif variant == 3:    # cockpit hood block + pinstripes
        rect(0, 40, T, 92, dark); rect(0, 100, T, 112, acc)
        for x in range(0, T, 28):
            rect(x, 360, x + 12, T - 40, acc)
        rect(T // 2 - 150, 130, T // 2 + 150, 350, (236, 238, 242))
    else:                 # side swoosh + checker blocks
        for y in range(80, 440):
            w = int(40 + 90 * abs(math.sin(y * 0.022)))
            x0 = (T // 2 - w) % T
            rect(x0, y, min(T, x0 + 36), y + 1, acc)
            x1 = (T // 2 + w) % T
            rect(max(0, x1 - 36), y, x1, y + 1, dark)
        rect(0, 300, T, 360, base)
    # Carbon fibre checker on lower sill / top edge.
    cs = 16
    for yy in range(T):
        in_carbon = yy < 48 or yy >= T - 72
        if not in_carbon:
            continue
        for xx in range(T):
            check = ((xx // cs) + (yy // cs)) & 1
            v = 34 if check else 16
            i = (yy * T + xx) * 3
            buf[i] = v; buf[i + 1] = v; buf[i + 2] = v + 3
    # White number panel for readability.
    rect(T // 2 - 144, 144, T // 2 + 144, 344, (242, 242, 244))
    rect(T // 2 - 144, 144, T // 2 + 144, 152, dark)
    rect(T // 2 - 144, 336, T // 2 + 144, 344, dark)
    # Racing number digits (blocky 5x7 font scaled x8).
    txt = TEAM_NUMBERS[team]
    scale = 10
    cw = 5 * scale + scale * 2
    total_w = len(txt) * cw - scale * 2
    start_x = T // 2 - total_w // 2
    start_y = 170
    num_color = base if (base[0] + base[1] + base[2]) < 540 else dark
    for k, ch in enumerate(txt):
        glyph = DIGITS[ch]
        ox = start_x + k * cw
        for gy, line in enumerate(glyph):
            for gx, bit in enumerate(line):
                if bit == "1":
                    rect(ox + gx * scale, start_y + gy * scale, ox + (gx + 1) * scale, start_y + (gy + 1) * scale, num_color)
    # Team initials band.
    return bytes(buf)

# ---------------------------------------------------------------------------
# HDR environment cubemaps (prefiltered RGB half-float .rcenv)
# ---------------------------------------------------------------------------
ENV_SIZE = 256
ENV_LEVELS = 9
ENV_MAGIC = b"RCENV1\x00\x00"

ENV_THEMES = {
    "parkland": {
        "sun": (0.45, 0.82, 0.35), "sun_col": (1.22, 1.12, 0.96),
        "top": (0.09, 0.34, 0.76), "horizon": (0.66, 0.81, 0.96),
        "fog": (0.62, 0.75, 0.88), "ground": (0.20, 0.22, 0.15),
        "bounce": (0.30, 0.27, 0.18), "strip": (0.92, 0.94, 0.98),
        "strip_gain": 1.7, "night": 0.0,
    },
    "figure8": {
        "sun": (-0.55, 0.66, 0.45), "sun_col": (1.28, 1.06, 0.80),
        "top": (0.18, 0.40, 0.76), "horizon": (0.92, 0.83, 0.70),
        "fog": (0.80, 0.78, 0.72), "ground": (0.24, 0.25, 0.17),
        "bounce": (0.34, 0.28, 0.19), "strip": (1.0, 0.94, 0.84),
        "strip_gain": 1.6, "night": 0.0,
    },
    "mountain": {
        "sun": (0.25, 0.88, -0.30), "sun_col": (0.72, 0.78, 0.88),
        "top": (0.33, 0.39, 0.49), "horizon": (0.68, 0.72, 0.78),
        "fog": (0.62, 0.66, 0.72), "ground": (0.19, 0.21, 0.19),
        "bounce": (0.26, 0.27, 0.24), "strip": (0.90, 0.93, 0.98),
        "strip_gain": 1.4, "night": 0.0,
    },
    "harbor": {
        "sun": (0.60, 0.72, 0.25), "sun_col": (1.18, 1.08, 0.94),
        "top": (0.12, 0.38, 0.78), "horizon": (0.71, 0.83, 0.93),
        "fog": (0.66, 0.76, 0.86), "ground": (0.20, 0.22, 0.22),
        "bounce": (0.28, 0.28, 0.25), "strip": (0.94, 0.96, 1.0),
        "strip_gain": 1.9, "night": 0.0,
    },
    "desert": {
        "sun": (-0.25, 0.70, 0.40), "sun_col": (0.20, 0.25, 0.42),
        "top": (0.012, 0.016, 0.045), "horizon": (0.060, 0.070, 0.125),
        "fog": (0.035, 0.040, 0.075), "ground": (0.026, 0.024, 0.028),
        "bounce": (0.075, 0.062, 0.045), "strip": (1.0, 0.95, 0.86),
        "strip_gain": 7.5, "night": 1.0,
    },
    "sunset": {
        "sun": (-0.85, 0.22, 0.35), "sun_col": (1.45, 0.78, 0.42),
        "top": (0.16, 0.22, 0.54), "horizon": (0.99, 0.56, 0.29),
        "fog": (0.78, 0.48, 0.36), "ground": (0.21, 0.18, 0.18),
        "bounce": (0.38, 0.27, 0.18), "strip": (1.0, 0.82, 0.64),
        "strip_gain": 1.8, "night": 0.0,
    },
}

def _env_prepare(circuit):
    t = ENV_THEMES[circuit]
    sx, sy, sz = t["sun"]
    sl = math.sqrt(sx * sx + sy * sy + sz * sz) or 1.0
    out = dict(t)
    out["sun"] = (sx / sl, sy / sl, sz / sl)
    return out

def _env_radiance(t, dx, dy, dz):
    sl = math.sqrt(dx * dx + dy * dy + dz * dz) or 1.0
    dx /= sl; dy /= sl; dz /= sl
    sx, sy, sz = t["sun"]
    sc = t["sun_col"]
    top = t["top"]; hor = t["horizon"]; fog = t["fog"]
    ground = t["ground"]; bounce = t["bounce"]; strip = t["strip"]
    night = t["night"]
    if dy >= 0.0:
        k = dy ** 0.55
        r = hor[0] + (top[0] - hor[0]) * k
        g = hor[1] + (top[1] - hor[1]) * k
        b = hor[2] + (top[2] - hor[2]) * k
        # Horizon haze band.
        band = math.exp(-dy * 11.0) * 0.30
        hr = (fog[0] * 0.45 + hor[0] * 0.55)
        hg = (fog[1] * 0.45 + hor[1] * 0.55)
        hb = (fog[2] * 0.45 + hor[2] * 0.55)
        r += (hr - r) * band; g += (hg - g) * band; b += (hb - b) * band
        # Sun disc, corona and forward Mie halo.
        ct = dx * sx + dy * sy + dz * sz
        if ct > 0.0:
            ct2 = ct * ct
            halo = (ct2 * ct2 * ct2 * ct2 * ct2 * ct2) * 0.24
            inner = (ct ** 48.0) * 1.9
            disc = 0.0
            if ct > 0.99953:
                disc = (ct - 0.99953) / 0.00033
                if disc > 1.0: disc = 1.0
            low = max(0.0, min(1.0, 1.0 - sy * 2.4))
            gain = halo + inner + disc * (18.0 + 16.0 * low) * (1.0 - night * 0.55)
            r += sc[0] * gain; g += sc[1] * gain; b += sc[2] * gain
            # Broad warm solar scattering.
            scat = ct2 * ct2 * 0.055
            r += sc[0] * scat; g += sc[1] * scat; b += sc[2] * scat
        # Bright overhead softbox strips (stadium lights / reflections).
        if dy > 0.55:
            az = math.atan2(dx, dz)
            bar = 0.5 + 0.5 * math.cos(az * 10.0)
            bars = max(0.0, (dy - 0.86) / 0.14) * bar * bar
            band2 = (dy ** 8.0) * (0.55 + 0.45 * math.cos(dx * 7.0 + dz * 3.0))
            sg = (bars * 2.4 + band2 * 0.8) * t["strip_gain"]
            r += strip[0] * sg; g += strip[1] * sg; b += strip[2] * sg
        # Subtle cloud variation.
        cl = (math.sin(dx * 9.0 + dz * 5.0) * 0.5 + 0.5) * (math.sin(dz * 14.0 - dx * 4.0) * 0.5 + 0.5)
        cl *= 0.22 * (1.0 - night) * min(1.0, dy * 3.0)
        r += cl * 0.12; g += cl * 0.12; b += cl * 0.13
        # Night stars.
        if night > 0.5:
            h = (math.sin(dx * 127.1 + dy * 311.7 + dz * 74.7) * 43758.5453) % 1.0
            if h > 0.9982 and dy > 0.06:
                st = 0.55 + 0.45 * math.sin(h * 8000.0)
                r += 0.55 * st * night; g += 0.62 * st * night; b += 0.78 * st * night
    else:
        # Warm ground bounce with a soft transition through the horizon.
        k = min(1.0, -dy * 2.1)
        k = k * k * (3.0 - 2.0 * k)
        r = (hor[0] * 0.55 + bounce[0] * 0.6) * (1.0 - k) + (bounce[0] + ground[0]) * 0.5 * k
        g = (hor[1] * 0.55 + bounce[1] * 0.6) * (1.0 - k) + (bounce[1] + ground[1]) * 0.5 * k
        b = (hor[2] * 0.55 + bounce[2] * 0.6) * (1.0 - k) + (bounce[2] + ground[2]) * 0.5 * k
        # Ground receives a little extra bounced sunlight/strip spill.
        ct = dx * sx + dz * sz
        if ct > 0.0:
            spill = ct ** 4.0 * 0.10
            r += sc[0] * spill; g += sc[1] * spill; b += sc[2] * spill
        if night > 0.5:
            sg = (dy ** 2.0) * 0.16 * t["strip_gain"]
            r += strip[0] * sg; g += strip[1] * sg; b += strip[2] * sg
    if r < 0.0: r = 0.0
    if g < 0.0: g = 0.0
    if b < 0.0: b = 0.0
    return r, g, b

def _env_face_dir(face, sc, tc):
    if face == 0:   return 1.0, -tc, -sc      # +X
    if face == 1:   return -1.0, -tc, sc      # -X
    if face == 2:   return sc, 1.0, tc        # +Y
    if face == 3:   return sc, -1.0, -tc      # -Y
    if face == 4:   return sc, tc, 1.0        # +Z
    return -sc, -tc, -1.0                     # -Z

def _env_radical_inv(v):
    v = (v << 16) | (v >> 16)
    v = (((v & 0x55555555) << 1) | ((v & 0xAAAAAAAA) >> 1)) & 0xFFFFFFFF
    v = (((v & 0x33333333) << 2) | ((v & 0xCCCCCCCC) >> 2)) & 0xFFFFFFFF
    v = (((v & 0x0F0F0F0F) << 4) | ((v & 0xF0F0F0F0) >> 4)) & 0xFFFFFFFF
    v = (((v & 0x00FF00FF) << 8) | ((v & 0xFF00FF00) >> 8)) & 0xFFFFFFFF
    return v * 2.3283064365386963e-10

def _env_prefilter_texel(t, nx, ny, nz, rough, samples):
    # Build tangent basis around N.
    if abs(ny) < 0.95:
        ux, uy, uz = 0.0, 1.0, 0.0
    else:
        ux, uy, uz = 1.0, 0.0, 0.0
    tx = uy * nz - uz * ny; ty = uz * nx - ux * nz; tz = ux * ny - uy * nx
    tl = math.sqrt(tx * tx + ty * ty + tz * tz) or 1.0
    tx /= tl; ty /= tl; tz /= tl
    bx = ny * tz - nz * ty; by = nz * tx - nx * tz; bz = nx * ty - ny * tx
    a = rough * rough
    a2 = max(a * a, 1e-6)
    sr = sg = sb = 0.0
    wsum = 0.0
    for i in range(samples):
        u1 = (i + 0.5) / samples
        u2 = _env_radical_inv(i)
        phi = u1 * 6.28318530718
        ct = math.sqrt((1.0 - u2) / (1.0 + (a2 - 1.0) * u2))
        st = math.sqrt(max(0.0, 1.0 - ct * ct))
        hx = st * math.cos(phi); hz = st * math.sin(phi)
        hdx = tx * hx + nx * ct + bx * hz
        hdy = ty * hx + ny * ct + by * hz
        hdz = tz * hx + nz * ct + bz * hz
        ndoth = hdx * nx + hdy * ny + hdz * nz
        ldx = 2.0 * ndoth * hdx - nx
        ldy = 2.0 * ndoth * hdy - ny
        ldz = 2.0 * ndoth * hdz - nz
        w = max(0.0, ldx * nx + ldy * ny + ldz * nz)
        if w <= 0.0:
            continue
        r, g, b = _env_radiance(t, ldx, ldy, ldz)
        sr += r * w; sg += g * w; sb += b * w
        wsum += w
    if wsum <= 1e-6:
        return _env_radiance(t, nx, ny, nz)
    return sr / wsum, sg / wsum, sb / wsum

def _env_build_levels(circuit):
    t = _env_prepare(circuit)
    size0 = ENV_SIZE
    # Base level: analytic radiance per texel, stored as float lists.
    levels = []
    base_faces = []
    nat = None
    for face in range(6):
        buf = [0.0] * (size0 * size0 * 3)
        o = 0
        for y in range(size0):
            tc = 2.0 * (y + 0.5) / size0 - 1.0
            for x in range(size0):
                sc = 2.0 * (x + 0.5) / size0 - 1.0
                dx, dy, dz = _env_face_dir(face, sc, tc)
                r, g, b = _env_radiance(t, dx, dy, dz)
                buf[o] = r; buf[o + 1] = g; buf[o + 2] = b
                o += 3
        base_faces.append(buf)
    levels.append((size0, base_faces))

    # Level 1 and 2: box-filter prefilter approximation (cheap, preserves HDR).
    prev_size, prev_faces = size0, base_faces
    for _ in range(2):
        nsize = prev_size // 2
        faces = []
        for face in range(6):
            src = prev_faces[face]
            dst = [0.0] * (nsize * nsize * 3)
            sw = prev_size * 3
            o = 0
            for y in range(nsize):
                r0 = (y * 2) * sw
                r1 = r0 + sw
                for x in range(nsize):
                    x0 = r0 + x * 6
                    x1 = r1 + x * 6
                    for c in range(3):
                        dst[o] = 0.25 * (src[x0 + c] + src[x0 + 3 + c] +
                                         src[x1 + c] + src[x1 + 3 + c])
                        o += 1
            faces.append(dst)
        levels.append((nsize, faces))
        prev_size, prev_faces = nsize, faces

    # Levels 3..8: true hemisphere/GGX prefiltered roughness chain.
    prefilter_spec = [(32, 0.34, 18), (16, 0.48, 28), (8, 0.62, 40),
                      (4, 0.76, 56), (2, 0.88, 72), (1, 1.0, 96)]
    for nsize, rough, samples in prefilter_spec:
        faces = []
        for face in range(6):
            buf = [0.0] * (nsize * nsize * 3)
            o = 0
            for y in range(nsize):
                tc = 2.0 * (y + 0.5) / nsize - 1.0
                for x in range(nsize):
                    sc = 2.0 * (x + 0.5) / nsize - 1.0
                    dx, dy, dz = _env_face_dir(face, sc, tc)
                    l = math.sqrt(dx * dx + dy * dy + dz * dz) or 1.0
                    dx /= l; dy /= l; dz /= l
                    r, g, b = _env_prefilter_texel(t, dx, dy, dz, rough, samples)
                    buf[o] = r; buf[o + 1] = g; buf[o + 2] = b
                    o += 3
            faces.append(buf)
        levels.append((nsize, faces))
    return levels

def write_rcenv(full, circuit):
    levels = _env_build_levels(circuit)
    pack = struct.Struct("<3e").pack_into
    out = bytearray(ENV_MAGIC + struct.pack("<II", ENV_SIZE, len(levels)))
    for nsize, faces in levels:
        nbytes = nsize * nsize * 6
        for face in range(6):
            buf = faces[face]
            data = bytearray(nbytes)
            off = 0
            for i in range(0, len(buf), 3):
                pack(data, off, buf[i], buf[i + 1], buf[i + 2])
                off += 6
            out.extend(data)
    os.makedirs(os.path.dirname(full), exist_ok=True)
    with open(full, "wb") as f:
        f.write(out)
    return len(out)

def _task_env(relpath, circuit, out_dir):
    full = os.path.join(out_dir, relpath)
    size = write_rcenv(full, circuit)
    with open(full, "rb") as f:
        data = f.read()
    return {
        "path": relpath, "bytes": size, "sha256": hashlib.sha256(data).hexdigest(),
        "kind": "env_cube", "face_size": ENV_SIZE, "levels": ENV_LEVELS,
        "faces": 6, "circuit": circuit,
    }

def _task_texture(relpath, kind, params, out_dir):
    full = os.path.join(out_dir, relpath)
    if kind == "env_cube":
        return _task_env(relpath, params["circuit"], out_dir)
    if kind == "livery":
        buf = _livery_tile(params["team"])
        rows = upscale_rows(buf, LIVERY_TILE, LIVERY_TILE, TEX_SIZE // LIVERY_TILE)
        width = TEX_SIZE
    else:
        cid = params["cid"]
        pal = CIRCUIT_PALETTE[params["circuit"]]
        buf, T = _tex_circuit(kind, cid, pal, params["idx"])
        rows = tile_to_rows(buf, T, T, TEX_SIZE)
        width = TEX_SIZE
    size = write_png(full, width, width, rows)
    h = hashlib.sha256()
    with open(full, "rb") as f:
        h.update(f.read())
    return {"path": relpath, "bytes": size, "sha256": h.hexdigest(), "w": width, "h": width, "kind": kind}

# ---------------------------------------------------------------------------
# Minimal glTF 2.0 binary (.glb) builder + procedural mesh helpers
# ---------------------------------------------------------------------------
def geom_box(cx, cy, cz, sx, sy, sz):
    hx, hy, hz = sx / 2.0, sy / 2.0, sz / 2.0
    pos, nrm, idx = [], [], []
    faces = [
        ((1, 0, 0), [(hx, -hy, -hz), (hx, hy, -hz), (hx, hy, hz), (hx, -hy, hz)]),
        ((-1, 0, 0), [(-hx, -hy, hz), (-hx, hy, hz), (-hx, hy, -hz), (-hx, -hy, -hz)]),
        ((0, 1, 0), [(-hx, hy, -hz), (-hx, hy, hz), (hx, hy, hz), (hx, hy, -hz)]),
        ((0, -1, 0), [(-hx, -hy, hz), (-hx, -hy, -hz), (hx, -hy, -hz), (hx, -hy, hz)]),
        ((0, 0, 1), [(-hx, -hy, hz), (hx, -hy, hz), (hx, hy, hz), (-hx, hy, hz)]),
        ((0, 0, -1), [(hx, -hy, -hz), (-hx, -hy, -hz), (-hx, hy, -hz), (hx, hy, -hz)]),
    ]
    for n, quad in faces:
        base = len(pos)
        for p in quad:
            pos.append((p[0] + cx, p[1] + cy, p[2] + cz))
            nrm.append(n)
        idx.extend([base, base + 1, base + 2, base, base + 2, base + 3])
    return pos, nrm, idx

def geom_cyl_x(center, radius, half_w, segs=16):
    cx, cy, cz = center
    pos, nrm, idx = [], [], []
    ring_l, ring_r = [], []
    for i in range(segs):
        a = i * math.tau / segs
        y, z = math.cos(a) * radius, math.sin(a) * radius
        ring_l.append((cx - half_w, cy + y, cz + z))
        ring_r.append((cx + half_w, cy + y, cz + z))
    for i in range(segs):
        j = (i + 1) % segs
        a = (i + 0.5) * math.tau / segs
        n = (0.0, math.cos(a), math.sin(a))
        b = len(pos)
        pos.extend([ring_l[i], ring_l[j], ring_r[j], ring_r[i]])
        nrm.extend([n, n, n, n])
        idx.extend([b, b + 1, b + 2, b, b + 2, b + 3])
    # end caps
    for side, x, nx in [(-1, cx - half_w, -1.0), (1, cx + half_w, 1.0)]:
        cidx = len(pos)
        pos.append((x, cy, cz)); nrm.append((nx, 0.0, 0.0))
        base = len(pos)
        for i in range(segs):
            a = i * math.tau / segs
            pos.append((x, cy + math.cos(a) * radius, cz + math.sin(a) * radius))
            nrm.append((nx, 0.0, 0.0))
        for i in range(segs):
            j = (i + 1) % segs
            if side < 0:
                idx.extend([cidx, base + j, base + i])
            else:
                idx.extend([cidx, base + i, base + j])
    return pos, nrm, idx

def geom_frustum_y(cx, cy, cz, rb, rt, height, segs=10):
    """Cone/cylinder along Y. cy is bottom y."""
    pos, nrm, idx = [], [], []
    bot, top = [], []
    for i in range(segs):
        a = i * math.tau / segs
        ca, sa = math.cos(a), math.sin(a)
        bot.append((cx + ca * rb, cy, cz + sa * rb))
        top.append((cx + ca * rt, cy + height, cz + sa * rt))
    slope = 1.0 if rb == rt else (rb - rt) / height
    for i in range(segs):
        j = (i + 1) % segs
        a = (i + 0.5) * math.tau / segs
        l = math.hypot(math.cos(a), slope, math.sin(a)) or 1.0
        n = (math.cos(a) / l, slope / l, math.sin(a) / l)
        b = len(pos)
        pos.extend([bot[i], bot[j], top[j], top[i]])
        nrm.extend([n, n, n, n])
        idx.extend([b, b + 1, b + 2, b, b + 2, b + 3])
    # caps
    for ring, y, ny in [(bot, cy, -1.0), (top, cy + height, 1.0)]:
        cidx = len(pos)
        pos.append((cx, y, cz)); nrm.append((0.0, ny, 0.0))
        base = len(pos)
        for p in ring:
            pos.append(p); nrm.append((0.0, ny, 0.0))
        for i in range(segs):
            j = (i + 1) % segs
            if ny < 0:
                idx.extend([cidx, base + j, base + i])
            else:
                idx.extend([cidx, base + i, base + j])
    return pos, nrm, idx

def geom_sphere(center, radius, rings=6, segs=10):
    cx, cy, cz = center
    pos, nrm, idx = [], [], []
    for r in range(rings + 1):
        phi = math.pi * r / rings
        sp, cp = math.sin(phi), math.cos(phi)
        for s in range(segs + 1):
            th = math.tau * s / segs
            nx, ny, nz = sp * math.cos(th), cp, sp * math.sin(th)
            pos.append((cx + nx * radius, cy + ny * radius, cz + nz * radius))
            nrm.append((nx, ny, nz))
    for r in range(rings):
        for s in range(segs):
            a = r * (segs + 1) + s
            b = a + segs + 1
            idx.extend([a, b, a + 1, a + 1, b, b + 1])
    return pos, nrm, idx

def geom_merge(geoms):
    pos, nrm, idx = [], [], []
    for p, n, i in geoms:
        base = len(pos)
        pos.extend(p); nrm.extend(n)
        idx.extend([base + k for k in i])
    return pos, nrm, idx

class GLB:
    def __init__(self):
        self.materials = []
        self.meshes = []
        self.nodes = []
        self.accessors = []
        self.views = []
        self.bin = bytearray()
        self.animations = []

    def material(self, name, base, metallic=0.0, roughness=0.6, emissive=None):
        self.materials.append({
            "name": name,
            "pbrMetallicRoughness": {
                "baseColorFactor": [base[0], base[1], base[2], 1.0],
                "metallicFactor": metallic,
                "roughnessFactor": roughness,
            },
            **({"emissiveFactor": list(emissive)} if emissive is not None else {}),
        })
        return len(self.materials) - 1

    def _add_view(self, data, target=None):
        while len(self.bin) % 4:
            self.bin.append(0)
        off = len(self.bin)
        self.bin.extend(data)
        v = {"buffer": 0, "byteOffset": off, "byteLength": len(data)}
        if target is not None:
            v["target"] = target
        self.views.append(v)
        return len(self.views) - 1

    def _accessor(self, data, comp_type, count, typ, target, minmax=False):
        view = self._add_view(data, target)
        acc = {"bufferView": view, "componentType": comp_type, "count": count, "type": typ}
        if minmax:
            if typ == "VEC3":
                acc["min"] = [min(data[i] for i in range(0, len(data), 3)),
                              min(data[i] for i in range(1, len(data), 3)),
                              min(data[i] for i in range(2, len(data), 3))]
                acc["max"] = [max(data[i] for i in range(0, len(data), 3)),
                              max(data[i] for i in range(1, len(data), 3)),
                              max(data[i] for i in range(2, len(data), 3))]
            elif typ == "SCALAR":
                acc["min"] = [min(data)]; acc["max"] = [max(data)]
        self.accessors.append(acc)
        return len(self.accessors) - 1

    def mesh(self, name, prims):
        """prims: list of (geom, material_index)."""
        out_prims = []
        for (pos, nrm, idx), mat in prims:
            pflat = array.array("f")
            for p in pos:
                pflat.extend(p)
            nflat = array.array("f")
            for n in nrm:
                nflat.extend(n)
            iflat = array.array("I", idx)
            pacc = self._accessor(pflat.tobytes(), 5126, len(pos), "VEC3", 34962, minmax=True)
            nacc = self._accessor(nflat.tobytes(), 5126, len(nrm), "VEC3", 34962)
            iacc = self._accessor(iflat.tobytes(), 5125, len(idx), "SCALAR", 34963)
            out_prims.append({"attributes": {"POSITION": pacc, "NORMAL": nacc}, "indices": iacc, "material": mat})
        self.meshes.append({"name": name, "primitives": out_prims})
        return len(self.meshes) - 1

    def node(self, name, mesh=None, translation=None, rotation=None, extras=None, children=None):
        n = {"name": name}
        if mesh is not None:
            n["mesh"] = mesh
        if translation is not None:
            n["translation"] = list(translation)
        if rotation is not None:
            n["rotation"] = list(rotation)
        if extras is not None:
            n["extras"] = extras
        if children is not None:
            n["children"] = children
        self.nodes.append(n)
        return len(self.nodes) - 1

    def animate_rotation_x(self, node_idx, angle_rad, name="DRS_Open"):
        # time accessor
        tdata = array.array("f", [0.0, 1.0]).tobytes()
        tacc = self._accessor(tdata, 5126, 2, "SCALAR", None, minmax=True)
        q1 = (math.sin(angle_rad / 2.0), 0.0, 0.0, math.cos(angle_rad / 2.0))
        qdata = array.array("f", [0.0, 0.0, 0.0, 1.0, q1[0], q1[1], q1[2], q1[3]]).tobytes()
        qacc = self._accessor(qdata, 5126, 2, "VEC4", None)
        self.animations.append({
            "name": name,
            "samplers": [{"input": tacc, "output": qacc, "interpolation": "LINEAR"}],
            "channels": [{"sampler": 0, "target": {"node": node_idx, "path": "rotation"}}],
        })

    def write(self, path):
        while len(self.bin) % 4:
            self.bin.append(0)
        doc = {
            "asset": {"version": "2.0", "generator": "RustCore GP deterministic gen_assets.py"},
            "scene": 0,
            "scenes": [{"name": "Scene", "nodes": list(range(len(self.nodes)))}],
            "nodes": self.nodes,
            "meshes": self.meshes,
            "materials": self.materials,
            "accessors": self.accessors,
            "bufferViews": self.views,
            "buffers": [{"byteLength": len(self.bin)}],
        }
        if self.animations:
            doc["animations"] = self.animations
        jbytes = json.dumps(doc, separators=(",", ":"), sort_keys=True).encode("utf-8")
        while len(jbytes) % 4:
            jbytes += b" "
        binbytes = bytes(self.bin)
        total = 12 + 8 + len(jbytes) + 8 + len(binbytes)
        out = bytearray()
        out.extend(struct.pack("<III", 0x46546C67, 2, total))
        out.extend(struct.pack("<II", len(jbytes), 0x4E4F534A)); out.extend(jbytes)
        out.extend(struct.pack("<II", len(binbytes), 0x004E4942)); out.extend(binbytes)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as f:
            f.write(out)
        return total

# ---------------------------------------------------------------------------
# F1 car GLB: multi-part chassis, damage submeshes, animated DRS, 4 wheels...
# ---------------------------------------------------------------------------
def _add_part(g, name, mat, boxes=None, geoms=None, extras=None, translation=None):
    parts = []
    if boxes:
        parts.extend(geom_box(*b) for b in boxes)
    if geoms:
        parts.extend(geoms)
    geom = geom_merge(parts)
    mesh = g.mesh(name + "_mesh", [(geom, mat)])
    return g.node(name, mesh, translation=translation, extras=extras)

def build_f1_car(path):
    g = GLB()
    m_livery = g.material("livery", (0.86, 0.10, 0.08), metallic=0.35, roughness=0.26)
    m_carbon = g.material("carbon_fibre", (0.045, 0.048, 0.055), metallic=0.30, roughness=0.38)
    m_tyre = g.material("tyre_compound", (0.032, 0.032, 0.036), metallic=0.0, roughness=0.88)
    m_rim = g.material("wheel_rim", (0.70, 0.72, 0.76), metallic=0.92, roughness=0.22)
    m_helmet = g.material("helmet_shell", (0.92, 0.92, 0.95), metallic=0.25, roughness=0.28)
    m_visor = g.material("helmet_visor", (0.035, 0.055, 0.11), metallic=0.85, roughness=0.06)
    m_rain = g.material("rain_light", (0.70, 0.02, 0.02), metallic=0.0, roughness=0.25, emissive=(1.0, 0.03, 0.02))
    m_metal = g.material("suspension_metal", (0.36, 0.37, 0.40), metallic=0.88, roughness=0.30)
    m_drs = g.material("drs_flap", (0.055, 0.058, 0.064), metallic=0.42, roughness=0.32)

    # Main survival cell / monocoque.
    _add_part(g, "chassis", m_livery, boxes=[
        (0.0, 0.40, -0.10, 0.92, 0.34, 3.10),
        (0.0, 0.31, 1.85, 0.44, 0.20, 1.45),
        (0.0, 0.24, 2.62, 0.24, 0.12, 0.55),
    ], extras={"role": "chassis"})
    # Floor and diffuser.
    _add_part(g, "floor", m_carbon, boxes=[
        (0.0, 0.135, -0.25, 1.68, 0.075, 3.75),
        (0.0, 0.30, -2.30, 1.42, 0.30, 0.55),
    ], extras={"role": "floor_damage"})
    # Sidepods with undercut shape approximated by layered boxes.
    _add_part(g, "sidepod_left", m_livery, boxes=[
        (-0.66, 0.44, -0.42, 0.44, 0.34, 1.75),
        (-0.55, 0.55, -1.10, 0.34, 0.20, 1.20),
        (-0.68, 0.46, 0.55, 0.34, 0.26, 0.32),
    ], extras={"role": "sidepod_left"})
    _add_part(g, "sidepod_right", m_livery, boxes=[
        (0.66, 0.44, -0.42, 0.44, 0.34, 1.75),
        (0.55, 0.55, -1.10, 0.34, 0.20, 1.20),
        (0.68, 0.46, 0.55, 0.34, 0.26, 0.32),
    ], extras={"role": "sidepod_right"})
    # Engine cover, airbox and shark fin.
    _add_part(g, "engine_cover", m_livery, boxes=[
        (0.0, 0.64, -1.10, 0.62, 0.46, 1.55),
        (0.0, 0.86, -1.72, 0.34, 0.34, 1.00),
        (0.0, 0.95, -0.30, 0.36, 0.38, 0.72),
        (0.0, 0.98, -1.10, 0.075, 0.26, 0.95),
    ], extras={"role": "engine_cover"})
    # Halo safety structure.
    _add_part(g, "halo", m_carbon, boxes=[
        (0.0, 0.83, 0.64, 0.075, 0.38, 0.09),
        (0.0, 1.00, 0.20, 0.84, 0.07, 0.09),
        (-0.42, 0.95, 0.18, 0.07, 0.07, 0.62),
        (0.42, 0.95, 0.18, 0.07, 0.07, 0.62),
        (-0.36, 0.86, -0.10, 0.06, 0.22, 0.10),
        (0.36, 0.86, -0.10, 0.06, 0.22, 0.10),
    ], extras={"role": "halo"})
    # Helmet + visor + cockpit padding.
    _add_part(g, "helmet", m_helmet, geoms=[geom_sphere((0.0, 0.92, -0.04), 0.175, rings=6, segs=10)],
              extras={"role": "helmet"})
    _add_part(g, "visor", m_visor, boxes=[(0.0, 0.945, 0.115, 0.25, 0.08, 0.055)], extras={"role": "visor"})
    _add_part(g, "cockpit_padding", m_carbon, boxes=[
        (0.0, 0.63, 0.15, 0.58, 0.10, 0.62),
        (-0.24, 0.73, -0.22, 0.10, 0.26, 0.55),
        (0.24, 0.73, -0.22, 0.10, 0.26, 0.55),
    ], extras={"role": "cockpit"})
    # Steering wheel (renderer rotates this node).
    _add_part(g, "steering_wheel", m_carbon, boxes=[
        (0.0, 0.72, 0.36, 0.30, 0.15, 0.055),
        (-0.14, 0.72, 0.35, 0.055, 0.18, 0.06),
        (0.14, 0.72, 0.35, 0.055, 0.18, 0.06),
    ], extras={"role": "steering_wheel"})
    # Front wing main plane and detachable left/right sections.
    _add_part(g, "front_wing_main", m_carbon, boxes=[
        (0.0, 0.18, 2.78, 1.74, 0.055, 0.46),
        (0.0, 0.29, 2.48, 0.12, 0.20, 0.34),
        (0.0, 0.22, 2.98, 1.70, 0.04, 0.14),
    ], extras={"role": "front_wing_main"})
    _add_part(g, "front_wing_left", m_livery, boxes=[
        (-0.94, 0.20, 2.70, 0.36, 0.045, 0.50),
        (-1.115, 0.28, 2.70, 0.055, 0.28, 0.54),
        (-0.94, 0.255, 2.94, 0.33, 0.035, 0.12),
    ], extras={"role": "front_wing_damage", "side": "left"})
    _add_part(g, "front_wing_right", m_livery, boxes=[
        (0.94, 0.20, 2.70, 0.36, 0.045, 0.50),
        (1.115, 0.28, 2.70, 0.055, 0.28, 0.54),
        (0.94, 0.255, 2.94, 0.33, 0.035, 0.12),
    ], extras={"role": "front_wing_damage", "side": "right"})
    # Rear wing + endplates + beam wing.
    _add_part(g, "rear_wing", m_livery, boxes=[
        (0.0, 0.87, -2.62, 1.72, 0.075, 0.40),
        (-0.89, 0.78, -2.62, 0.075, 0.68, 0.56),
        (0.89, 0.78, -2.62, 0.075, 0.68, 0.56),
        (0.0, 0.52, -2.55, 0.12, 0.68, 0.13),
        (0.0, 0.50, -2.68, 1.50, 0.055, 0.22),
    ], extras={"role": "rear_wing"})
    # Animated DRS flap: pivot node at trailing edge of rear wing.
    drs_local = geom_merge([
        geom_box(0.0, 0.0, 0.0, 1.62, 0.045, 0.30),
        geom_box(-0.81, -0.02, -0.04, 0.045, 0.18, 0.34),
        geom_box(0.81, -0.02, -0.04, 0.045, 0.18, 0.34),
    ])
    drs_mesh = g.mesh("drs_flap_mesh", [(drs_local, m_drs)])
    drs_node = g.node("drs_flap", drs_mesh, translation=(0.0, 0.955, -2.72),
                      extras={"role": "drs_flap", "pivot": "x"})
    g.animate_rotation_x(drs_node, 0.72, "DRS_Open")
    # Rear rain light.
    _add_part(g, "rain_light", m_rain, boxes=[
        (0.0, 0.57, -2.79, 0.15, 0.13, 0.055),
        (0.0, 0.43, -2.79, 0.09, 0.07, 0.05),
    ], extras={"role": "rain_light"})
    # Mirrors.
    _add_part(g, "mirrors", m_carbon, boxes=[
        (-0.66, 0.76, 0.52, 0.18, 0.075, 0.11),
        (0.66, 0.76, 0.52, 0.18, 0.075, 0.11),
        (-0.55, 0.73, 0.50, 0.06, 0.04, 0.22),
        (0.55, 0.73, 0.50, 0.06, 0.04, 0.22),
    ], extras={"role": "mirrors"})
    # Suspension wishbones and driveshafts.
    susp = []
    for sx in (-1, 1):
        for sz, z in ((-1, -1.62), (1, 1.62)):
            for dy in (-0.06, 0.07):
                for dx in (-0.10, 0.10):
                    susp.append(geom_box(sx * 0.62, 0.39 + dy, z + dx * 1.8, 0.48, 0.028, 0.035))
    _add_part(g, "suspension", m_metal, geoms=susp, extras={"role": "suspension"})
    # Four wheels share one mesh (tyre + rim multi-primitive).
    tyre_geom = geom_cyl_x((0.0, 0.0, 0.0), 0.36, 0.165, 18)
    rim_geom = geom_cyl_x((0.0, 0.0, 0.0), 0.235, 0.172, 14)
    wheel_mesh = g.mesh("wheel_mesh", [(tyre_geom, m_tyre), (rim_geom, m_rim)])
    for name, x, z in [("wheel_fl", -0.86, 1.62), ("wheel_fr", 0.86, 1.62),
                       ("wheel_rl", -0.86, -1.62), ("wheel_rr", 0.86, -1.62)]:
        g.node(name, wheel_mesh, translation=(x, 0.36, z), extras={"role": "wheel", "spin_axis": "x"})
    # Front/rear brake ducts and detail strakes.
    _add_part(g, "brake_ducts", m_carbon, boxes=[
        (-0.80, 0.38, 1.62, 0.22, 0.18, 0.30), (0.80, 0.38, 1.62, 0.22, 0.18, 0.30),
        (-0.80, 0.38, -1.62, 0.22, 0.18, 0.30), (0.80, 0.38, -1.62, 0.22, 0.18, 0.30),
    ], extras={"role": "brake_ducts"})
    return g.write(path)

def build_safety_car(path):
    g = GLB()
    m_body = g.material("safety_white", (0.88, 0.90, 0.92), metallic=0.45, roughness=0.25)
    m_dark = g.material("safety_carbon", (0.04, 0.045, 0.05), metallic=0.25, roughness=0.40)
    m_tyre = g.material("tyre", (0.03, 0.03, 0.034), metallic=0.0, roughness=0.9)
    m_rim = g.material("rim", (0.62, 0.64, 0.68), metallic=0.9, roughness=0.25)
    m_glass = g.material("glass", (0.03, 0.06, 0.09), metallic=0.55, roughness=0.08)
    m_amber = g.material("amber_lightbar", (1.0, 0.48, 0.04), metallic=0.0, roughness=0.22, emissive=(1.0, 0.42, 0.02))
    m_head = g.material("headlight", (0.95, 0.96, 1.0), metallic=0.0, roughness=0.15, emissive=(1.0, 0.95, 0.82))
    m_tail = g.material("taillight", (0.75, 0.02, 0.02), metallic=0.0, roughness=0.2, emissive=(1.0, 0.04, 0.02))
    m_metal = g.material("metal", (0.42, 0.44, 0.48), metallic=0.85, roughness=0.32)

    _add_part(g, "safety_body", m_body, boxes=[
        (0.0, 0.62, 0.0, 1.86, 0.48, 4.65),
        (0.0, 0.82, 1.20, 1.66, 0.38, 1.60),
        (0.0, 0.84, -1.55, 1.72, 0.36, 1.25),
        (0.0, 0.42, 2.32, 1.80, 0.20, 0.35),
    ], extras={"role": "safety_body"})
    _add_part(g, "safety_cabin", m_dark, boxes=[
        (0.0, 1.22, -0.15, 1.46, 0.56, 2.05),
        (0.0, 1.41, -0.55, 1.30, 0.16, 1.15),
    ], extras={"role": "cabin"})
    _add_part(g, "safety_glass", m_glass, boxes=[
        (0.0, 1.29, 0.91, 1.36, 0.40, 0.055),
        (0.0, 1.29, -1.20, 1.34, 0.36, 0.055),
        (-0.745, 1.29, -0.15, 0.04, 0.34, 1.50),
        (0.745, 1.29, -0.15, 0.04, 0.34, 1.50),
    ], extras={"role": "glass"})
    _add_part(g, "roof_lightbar", m_amber, boxes=[
        (0.0, 1.58, -0.15, 1.35, 0.13, 0.34),
        (-0.52, 1.66, -0.15, 0.26, 0.12, 0.28),
        (0.0, 1.67, -0.15, 0.26, 0.13, 0.28),
        (0.52, 1.66, -0.15, 0.26, 0.12, 0.28),
    ], extras={"role": "amber_lightbar"})
    _add_part(g, "headlights", m_head, boxes=[
        (-0.66, 0.72, 2.28, 0.42, 0.15, 0.08), (0.66, 0.72, 2.28, 0.42, 0.15, 0.08),
    ], extras={"role": "headlight"})
    _add_part(g, "taillights", m_tail, boxes=[
        (-0.68, 0.76, -2.33, 0.38, 0.16, 0.07), (0.68, 0.76, -2.33, 0.38, 0.16, 0.07),
    ], extras={"role": "taillight"})
    _add_part(g, "safety_rear_wing", m_dark, boxes=[
        (0.0, 1.18, -1.85, 1.70, 0.08, 0.34),
        (-0.84, 1.08, -1.85, 0.07, 0.35, 0.42), (0.84, 1.08, -1.85, 0.07, 0.35, 0.42),
    ], extras={"role": "rear_wing"})
    _add_part(g, "safety_mirrors", m_body, boxes=[
        (-0.95, 1.12, 0.55, 0.20, 0.10, 0.16), (0.95, 1.12, 0.55, 0.20, 0.10, 0.16),
    ], extras={"role": "mirrors"})
    _add_part(g, "safety_diffuser", m_dark, boxes=[
        (0.0, 0.26, -2.25, 1.65, 0.26, 0.35), (0.0, 0.22, 2.35, 1.72, 0.18, 0.25),
    ], extras={"role": "diffuser"})
    wheel_mesh = g.mesh("safety_wheel_mesh", [
        (geom_cyl_x((0.0, 0.0, 0.0), 0.37, 0.17, 16), m_tyre),
        (geom_cyl_x((0.0, 0.0, 0.0), 0.23, 0.177, 12), m_rim),
    ])
    for name, x, z in [("safety_wheel_fl", -0.95, 1.48), ("safety_wheel_fr", 0.95, 1.48),
                       ("safety_wheel_rl", -0.95, -1.48), ("safety_wheel_rr", 0.95, -1.48)]:
        g.node(name, wheel_mesh, translation=(x, 0.37, z), extras={"role": "wheel", "spin_axis": "x"})
    _add_part(g, "safety_suspension", m_metal, boxes=[
        (-0.72, 0.46, 1.48, 0.42, 0.06, 0.10), (0.72, 0.46, 1.48, 0.42, 0.06, 0.10),
        (-0.72, 0.46, -1.48, 0.42, 0.06, 0.10), (0.72, 0.46, -1.48, 0.42, 0.06, 0.10),
    ], extras={"role": "suspension"})
    return g.write(path)

# ---------------------------------------------------------------------------
# Unique circuit prop scenes (.glb)
# ---------------------------------------------------------------------------
def build_circuit_props(circuit, path):
    cid = CIRCUITS.index(circuit)
    g = GLB()
    m_concrete = g.material("prop_concrete", (0.56, 0.57, 0.59), metallic=0.05, roughness=0.82)
    m_dark = g.material("prop_dark", (0.09, 0.10, 0.12), metallic=0.20, roughness=0.55)
    m_steel = g.material("prop_steel", (0.34, 0.36, 0.40), metallic=0.78, roughness=0.34)
    m_roof = g.material("prop_roof", (0.80, 0.82, 0.84), metallic=0.25, roughness=0.42)
    m_seat = g.material("prop_seating", (0.14 + 0.04 * cid, 0.20, 0.38 + 0.05 * cid), metallic=0.05, roughness=0.72)
    m_accent = g.material("prop_accent", [(0.86, 0.12, 0.10), (0.12, 0.28, 0.72), (0.08, 0.42, 0.28), (0.90, 0.68, 0.10), (0.86, 0.35, 0.08), (0.90, 0.42, 0.20)][cid], metallic=0.25, roughness=0.36)
    m_glass = g.material("prop_glass", (0.07, 0.15, 0.22), metallic=0.55, roughness=0.10)
    m_door = g.material("prop_garage_door", (0.12, 0.15, 0.19), metallic=0.35, roughness=0.40)
    m_trunk = g.material("prop_tree_trunk", (0.24, 0.15, 0.08), metallic=0.0, roughness=0.90)
    m_leaf = g.material("prop_foliage", [(0.10, 0.42, 0.12), (0.14, 0.44, 0.16), (0.06, 0.28, 0.13), (0.10, 0.36, 0.08), (0.28, 0.36, 0.12), (0.16, 0.42, 0.20)][cid], metallic=0.0, roughness=0.86)
    m_rock = g.material("prop_rock", (0.36, 0.35, 0.34), metallic=0.0, roughness=0.92)
    m_red_light = g.material("start_light", (0.72, 0.02, 0.02), metallic=0.0, roughness=0.25, emissive=(1.0, 0.03, 0.02))
    m_flood = g.material("floodlight_lamp", (1.0, 0.94, 0.82), metallic=0.0, roughness=0.18, emissive=(1.0, 0.90, 0.72))
    m_tunnel_lamp = g.material("tunnel_lamp", (1.0, 0.86, 0.62), metallic=0.0, roughness=0.2, emissive=(1.0, 0.74, 0.42))
    m_city = g.material("prop_city_wall", (0.30, 0.36, 0.46), metallic=0.12, roughness=0.60)
    m_water = g.material("prop_water", (0.08, 0.30, 0.44), metallic=0.35, roughness=0.12)
    m_sand = g.material("prop_sandstone", (0.72, 0.54, 0.32), metallic=0.0, roughness=0.86)

    def add_node(name, mat, geoms, kind, s_frac, lat, extra=None):
        geom = geom_merge(geoms)
        mesh = g.mesh(name + "_mesh", [(geom, mat)])
        ex = {"kind": kind, "s_frac": s_frac, "lat": lat, "circuit": circuit}
        if extra:
            ex.update(extra)
        return g.node(name, mesh, extras=ex)

    def shared_node(name, mesh_idx, kind, s_frac, lat, extra=None):
        ex = {"kind": kind, "s_frac": s_frac, "lat": lat, "circuit": circuit}
        if extra:
            ex.update(extra)
        return g.node(name, mesh_idx, extras=ex)

    # --- Start gantry with 5 start lights on every circuit ---
    span = 13.0
    gantry = geom_merge([
        geom_box(-span, 4.7, 0, 0.72, 9.4, 0.72),
        geom_box(span, 4.7, 0, 0.72, 9.4, 0.72),
        geom_box(0, 9.1, 0, span * 2 + 1.2, 0.80, 1.30),
        geom_box(0, 8.25, 0, span * 1.30, 0.85, 0.28),
        geom_box(0, 4.7, 0, span * 2, 0.16, 0.16),
    ])
    gantry_mesh = g.mesh("start_gantry_mesh", [(gantry, m_steel), (geom_box(0, 8.25, 0.20, span * 1.18, 0.62, 0.10), m_accent)])
    g.node("start_gantry", gantry_mesh, extras={"kind": "start_gantry", "s_frac": 0.0, "lat": 0.0, "circuit": circuit})
    # 5 distinct red start light node props.
    light_geom = geom_box(0, 0, 0, 0.62, 0.62, 0.26)
    light_mesh = g.mesh("start_light_mesh", [(light_geom, m_red_light)])
    for i in range(5):
        g.node("start_light_%d" % (i + 1), light_mesh,
               translation=(-2.6 + i * 1.3, 7.42, 0.74),
               extras={"kind": "start_light", "index": i, "s_frac": 0.0, "lat": 0.0, "circuit": circuit})

    # Shared tree mesh builder.
    def make_tree(name, leaf_scale=1.0):
        geoms = [
            geom_frustum_y(0.0, 0.0, 0.0, 0.30, 0.18, 3.2, 8),
            geom_frustum_y(0.0, 2.1, 0.0, 2.05 * leaf_scale, 0.15, 4.2 * leaf_scale, 9),
            geom_frustum_y(0.0, 4.5 * leaf_scale, 0.0, 1.45 * leaf_scale, 0.10, 3.1 * leaf_scale, 9),
        ]
        return g.mesh(name, [(geom_merge(geoms), m_leaf)])
    tree_mesh = make_tree("tree_mesh", 1.0)

    def make_stand(prefix, s_frac, lat, color_mat=m_seat):
        geoms = []
        for r in range(5):
            geoms.append(geom_box(-3.0 + r * 1.2, 0.30 * (r + 1), 0.0, 1.2, 0.60 * (r + 1), 26.0))
        # roof + pillars
        geoms.append(geom_box(0.0, 5.35, 0.0, 7.8, 0.18, 27.5))
        for z in (-11.5, 11.5):
            for x in (-3.0, 3.0):
                geoms.append(geom_box(x, 2.7, z, 0.28, 5.4, 0.28))
        mesh = g.mesh(prefix + "_mesh", [(geom_merge(geoms), color_mat), (geom_box(0.0, 5.48, 0.0, 7.9, 0.10, 27.6), m_roof)])
        g.node(prefix, mesh, extras={"kind": "grandstand", "s_frac": s_frac, "lat": lat, "circuit": circuit})

    def make_garages(prefix, s_frac, lat):
        geoms = [
            geom_box(0.0, 2.25, 0.0, 6.0, 4.5, 34.0),
            geom_box(3.25, 4.62, 0.0, 7.4, 0.24, 35.2),
            geom_box(3.34, 4.15, 0.0, 0.36, 0.42, 34.4),
        ]
        doors = []
        for i in range(8):
            z = -14.0 + i * 4.0
            doors.append(geom_box(3.04, 1.75, z, 0.10, 2.75, 3.10))
        mesh = g.mesh(prefix + "_mesh", [(geom_merge(geoms), m_concrete), (geom_merge(doors), m_door),
                                          (geom_box(3.05, 3.62, 0.0, 0.12, 0.80, 31.0), m_glass),
                                          (geom_box(3.35, 4.16, 0.0, 0.38, 0.34, 34.0), m_accent)])
        g.node(prefix, mesh, extras={"kind": "garage_block", "s_frac": s_frac, "lat": lat, "circuit": circuit})

    # --- Shared pit/garage building and at least two grandstands ---
    make_garages(circuit + "_garages", 0.82, -22.0)
    make_stand(circuit + "_grandstand_main", 0.08, -26.0)
    make_stand(circuit + "_grandstand_back", 0.38, 28.0)
    make_stand(circuit + "_grandstand_far", 0.70, -28.0)
    # Scatter trees for natural circuits (all except harbor/desert use at least 2; desert uses palms below).
    if circuit in ("parkland", "figure8", "mountain", "sunset"):
        for i, (sf, lat, sc) in enumerate([(0.16, 24.0, 1.0), (0.24, -25.0, 0.8), (0.50, 30.0, 1.2), (0.61, -31.0, 0.9), (0.88, 26.0, 1.1)]):
            shared_node("%s_tree_%d" % (circuit, i), tree_mesh, "tree", sf, lat, {"scale": sc})

    if circuit == "parkland":
        # Parkland: lake, bridge, horticultural pavilion, sponsor towers.
        for name, sf, lat, sx, sy, sz in [("parkland_lake", 0.27, 38.0, 28.0, 0.12, 54.0),
                                           ("parkland_lake_far", 0.62, -42.0, 22.0, 0.12, 40.0)]:
            add_node(name, m_water, [geom_box(0, 0.05, 0, sx, sy, sz)], "lake", sf, lat)
        add_node("parkland_footbridge", m_concrete, [
            geom_box(0, 2.4, 0, 16.0, 0.35, 3.2),
            geom_box(-7.5, 1.2, 0, 0.5, 2.4, 0.5), geom_box(7.5, 1.2, 0, 0.5, 2.4, 0.5),
            geom_box(0, 2.9, 1.5, 16.0, 0.65, 0.12), geom_box(0, 2.9, -1.5, 16.0, 0.65, 0.12),
        ], "footbridge", 0.33, 30.0)
        add_node("parkland_pavilion", m_accent, [
            geom_box(0, 2.2, 0, 10, 4.4, 16), geom_box(0, 4.8, 0, 12, 0.5, 18),
        ], "pavilion", 0.52, -35.0)
        add_node("parkland_pavilion_roof", m_roof, [geom_frustum_y(0, 5.0, 0, 7.5, 0.2, 3.8, 6)], "pavilion_roof", 0.52, -35.0)
        add_node("parkland_sponsor_tower", m_steel, [
            geom_box(0, 6, 0, 2.2, 12, 2.2), geom_box(0, 12.5, 0, 4.8, 1.2, 4.8),
        ], "sponsor_tower", 0.92, 20.0)
        # Classic parkland floral bed (colored ground panel).
        add_node("parkland_flower_bed", m_accent, [geom_box(0, 0.10, 0, 14, 0.2, 26)], "flower_bed", 0.44, -18.0)

    elif circuit == "figure8":
        # Signature crossover bridge, support towers and observation deck.
        add_node("figure8_crossover_bridge", m_concrete, [
            geom_box(0, 7.2, 0, 22.0, 0.9, 9.0),
            geom_box(0, 8.05, 4.2, 22.0, 0.85, 0.30), geom_box(0, 8.05, -4.2, 22.0, 0.85, 0.30),
            geom_box(-9.5, 3.6, 0, 1.4, 7.2, 1.4), geom_box(9.5, 3.6, 0, 1.4, 7.2, 1.4),
            geom_box(-9.5, 7.2, 0, 2.2, 0.8, 2.2), geom_box(9.5, 7.2, 0, 2.2, 0.8, 2.2),
        ], "crossover_bridge", 0.50, 0.0)
        add_node("figure8_bridge_rail", m_accent, [
            geom_box(0, 8.55, 4.35, 22.2, 0.35, 0.18), geom_box(0, 8.55, -4.35, 22.2, 0.35, 0.18),
        ], "bridge_rail", 0.50, 0.0)
        add_node("figure8_observation_tower", m_steel, [
            geom_box(0, 8, 0, 1.8, 16, 1.8), geom_box(0, 16.4, 0, 8.0, 1.0, 8.0),
            geom_box(0, 17.2, 0, 6.4, 0.6, 6.4),
        ], "observation_tower", 0.24, 34.0)
        add_node("figure8_footbridge", m_steel, [
            geom_box(0, 4.0, 0, 18, 0.3, 2.6), geom_box(-8.5, 2.0, 0, 0.4, 4, 0.4), geom_box(8.5, 2.0, 0, 0.4, 4, 0.4),
        ], "footbridge", 0.68, 22.0)
        add_node("figure8_scoreboard", m_dark, [
            geom_box(0, 5.5, 0, 8.5, 4.2, 0.5), geom_box(0, 3.1, 0, 0.5, 3.2, 0.5),
        ], "scoreboard", 0.12, -19.0)

    elif circuit == "mountain":
        # Alpine rock outcrops, pines and cable-car station.
        for i, (sf, lat, r, h) in enumerate([(0.12, 34.0, 4.5, 8.0), (0.20, 26.0, 3.0, 5.0), (0.30, -35.0, 5.5, 9.0),
                                             (0.58, 32.0, 4.0, 7.0), (0.66, -30.0, 3.5, 6.0), (0.90, 40.0, 6.0, 11.0)]):
            add_node("mountain_rock_%d" % i, m_rock, [
                geom_frustum_y(0, 0, 0, r, r * 0.42, h, 7), geom_frustum_y(r * 0.55, 0, 0.4, r * 0.5, r * 0.22, h * 0.6, 6),
            ], "rock", sf, lat, {"scale": 1.0})
        add_node("mountain_cable_station", m_steel, [
            geom_box(0, 4.2, 0, 9.0, 8.4, 12.0), geom_box(0, 8.9, 0, 11.0, 0.8, 14.0),
            geom_box(0, 11.0, 0, 2.0, 4.0, 2.0),
        ], "cable_station", 0.46, -39.0)
        add_node("mountain_cable_tower", m_steel, [
            geom_box(0, 10, 0, 1.0, 20, 1.0), geom_box(0, 19.5, 0, 8.0, 0.8, 1.4),
            geom_box(-3.8, 19.0, 0, 0.3, 1.2, 1.4), geom_box(3.8, 19.0, 0, 0.3, 1.2, 1.4),
        ], "cable_tower", 0.72, 42.0)
        add_node("mountain_cable_line", m_dark, [
            geom_box(0, 16.5, 0, 0.12, 0.12, 70.0), geom_box(1.4, 16.5, 0, 0.12, 0.12, 70.0),
        ], "cable_line", 0.72, 42.0)
        for i, sf in enumerate((0.05, 0.26, 0.47, 0.80)):
            add_node("mountain_marker_%d" % i, m_accent, [
                geom_box(0, 1.6, 0, 0.35, 3.2, 0.35), geom_box(0, 3.4, 0, 1.6, 0.7, 0.12),
            ], "elevation_marker", sf, -(17.0 + i))

    elif circuit == "harbor":
        # Harbor tunnel segments, entry/exit portals, city blocks, crane, water.
        for i, sf in enumerate((0.565, 0.592, 0.619, 0.646, 0.673)):
            geoms = [
                geom_box(-7.2, 3.0, 0, 0.75, 6.0, 28.0), geom_box(7.2, 3.0, 0, 0.75, 6.0, 28.0),
                geom_box(0, 6.35, 0, 15.2, 0.70, 28.0),
            ]
            lamps = [geom_box(0, 5.86, z, 0.7, 0.18, 2.0) for z in (-10.5, -3.5, 3.5, 10.5)]
            extra = [geom_box(-6.78, 2.4, -9.0, 0.10, 1.2, 2.4), geom_box(6.78, 2.4, -9.0, 0.10, 1.2, 2.4),
                     geom_box(-6.78, 2.4, 5.0, 0.10, 1.2, 2.4), geom_box(6.78, 2.4, 5.0, 0.10, 1.2, 2.4)]
            mesh = g.mesh("harbor_tunnel_%d_mesh" % i, [(geom_merge(geoms), m_concrete), (geom_merge(lamps), m_tunnel_lamp), (geom_merge(extra), m_dark)])
            g.node("harbor_tunnel_segment_%d" % i, mesh, extras={"kind": "tunnel_segment", "s_frac": sf, "lat": 0.0, "circuit": circuit, "tunnel": True})
        for nm, sf in [("harbor_tunnel_portal_entry", 0.554), ("harbor_tunnel_portal_exit", 0.688)]:
            geoms = [geom_box(-7.6, 3.4, 0, 1.3, 6.8, 1.5), geom_box(7.6, 3.4, 0, 1.3, 6.8, 1.5), geom_box(0, 7.1, 0, 16.6, 1.3, 1.7)]
            mesh = g.mesh(nm + "_mesh", [(geom_merge(geoms), m_concrete), (geom_box(0, 6.5, 0.86, 12.8, 0.55, 0.14), m_accent)])
            g.node(nm, mesh, extras={"kind": "tunnel_portal", "s_frac": sf, "lat": 0.0, "circuit": circuit, "tunnel": True})
        # City skyline blocks.
        for i, (sf, lat, w, h, d) in enumerate([(0.20, 38, 10, 22, 14), (0.25, 42, 8, 16, 12), (0.36, -40, 12, 28, 16),
                                                (0.75, 40, 10, 20, 14), (0.90, -38, 9, 18, 12), (0.95, 36, 11, 24, 15)]):
            geoms = [geom_box(0, h / 2, 0, w, h, d), geom_box(0, h + 0.5, 0, w * 0.75, 1.0, d * 0.75)]
            wins = [geom_box(w / 2 + 0.03, y, z, 0.10, 0.55, d * 0.80) for y in (h * 0.25, h * 0.5, h * 0.75) for z in (-d * 0.18, d * 0.18)]
            mesh = g.mesh("harbor_city_%d_mesh" % i, [(geom_merge(geoms), m_city), (geom_merge(wins), m_glass)])
            g.node("harbor_city_block_%d" % i, mesh, extras={"kind": "city_block", "s_frac": sf, "lat": lat, "circuit": circuit})
        add_node("harbor_crane_tower", m_accent, [
            geom_box(0, 10, 0, 2.0, 20, 2.0), geom_box(7.0, 19.5, 0, 18.0, 1.0, 1.4),
            geom_box(15.0, 18.5, 0, 0.5, 2.0, 0.5), geom_box(-2.0, 11, 0, 3.0, 2.0, 3.0),
        ], "harbor_crane", 0.45, -46.0)
        add_node("harbor_water", m_water, [geom_box(0, 0.04, 0, 90, 0.10, 140)], "harbor_water", 0.45, 55.0)
        add_node("harbor_pier", m_concrete, [
            geom_box(0, 0.8, 0, 6.0, 1.6, 70.0), geom_box(-2.5, 1.7, 0, 0.4, 0.4, 70.0), geom_box(2.5, 1.7, 0, 0.4, 0.4, 70.0),
        ], "pier", 0.45, 41.0)
        add_node("harbor_lighthouse", m_concrete, [
            geom_frustum_y(0, 0, 0, 3.0, 2.0, 15.0, 12), geom_frustum_y(0, 15.0, 0, 2.6, 2.6, 2.2, 12),
            geom_frustum_y(0, 17.2, 0, 3.0, 0.2, 2.6, 12),
        ], "lighthouse", 0.78, 47.0)

    elif circuit == "desert":
        # Desert night: floodlight gantries, palms, sandstone walls and dunes.
        for i, sf in enumerate((0.10, 0.30, 0.52, 0.74, 0.92)):
            geoms = [
                geom_box(-12.5, 7.0, 0, 0.48, 14.0, 0.48), geom_box(12.5, 7.0, 0, 0.48, 14.0, 0.48),
                geom_box(0, 13.7, 0, 25.5, 0.42, 0.52), geom_box(0, 13.15, 0, 14.5, 0.35, 0.95),
            ]
            lamps = [geom_box(x, 12.9, 0.28, 1.65, 0.62, 0.42) for x in (-5.0, -3.0, -1.0, 1.0, 3.0, 5.0)]
            mesh = g.mesh("desert_floodlight_%d_mesh" % i, [(geom_merge(geoms), m_steel), (geom_merge(lamps), m_flood)])
            g.node("desert_floodlight_gantry_%d" % i, mesh, extras={"kind": "floodlight_gantry", "s_frac": sf, "lat": 0.0, "circuit": circuit})
        # Palm trees with fronds.
        palm = geom_merge([
            geom_frustum_y(0, 0, 0, 0.32, 0.20, 5.6, 8),
        ])
        fronds = []
        for a in range(6):
            ang = a * math.tau / 6
            fronds.append(geom_box(math.cos(ang) * 1.4, 5.6 + 0.25 * (a % 2), math.sin(ang) * 1.4, 2.8, 0.16, 0.50))
        palm_mesh = g.mesh("desert_palm_mesh", [(palm, m_trunk), (geom_merge(fronds), m_leaf)])
        for i, (sf, lat) in enumerate([(0.06, 22), (0.18, -23), (0.40, 24), (0.62, -24), (0.84, 25), (0.97, -22)]):
            shared_node("desert_palm_%d" % i, palm_mesh, "palm_tree", sf, lat, {"scale": 1.0 + 0.08 * (i % 3)})
        for i, (sf, lat, w) in enumerate([(0.14, -36, 34), (0.44, 38, 40), (0.80, -38, 36)]):
            add_node("desert_dune_%d" % i, m_sand, [
                geom_box(0, 1.2, 0, 38, 2.4, w), geom_box(8, 2.2, 0, 18, 1.4, w * 0.55),
            ], "dune", sf, lat)
        add_node("desert_oasis", m_water, [geom_box(0, 0.08, 0, 18, 0.14, 26)], "oasis", 0.48, 42.0)
        add_node("desert_control_tower", m_sand, [
            geom_box(0, 5, 0, 5.0, 10.0, 5.0), geom_box(0, 10.6, 0, 7.5, 1.8, 7.5),
            geom_box(0, 12.4, 0, 5.4, 1.8, 5.4),
        ], "control_tower", 0.53, -34.0)
        for i, sf in enumerate((0.22, 0.68)):
            add_node("desert_billboard_%d" % i, m_accent, [
                geom_box(0, 7.0, 0, 13.0, 4.0, 0.4), geom_box(-4.5, 3.5, 0, 0.5, 7, 0.5), geom_box(4.5, 3.5, 0, 0.5, 7, 0.5),
            ], "billboard", sf, 21.0 if i == 0 else -21.0)

    elif circuit == "sunset":
        # Coastal sunset: hotel, boardwalk, palm trees, beach bar and pier.
        add_node("sunset_hotel", m_accent, [
            geom_box(0, 8.0, 0, 16.0, 16.0, 30.0), geom_box(0, 16.6, 0, 12.0, 1.2, 24.0),
            geom_box(-4.0, 19.0, -8.0, 5.0, 3.6, 8.0), geom_box(4.0, 18.0, 7.0, 4.0, 3.0, 6.0),
        ], "hotel", 0.34, -36.0)
        add_node("sunset_hotel_glass", m_glass, [
            geom_box(8.03, 4.0, 0, 0.10, 1.1, 27.0), geom_box(8.03, 8.0, 0, 0.10, 1.1, 27.0), geom_box(8.03, 12.0, 0, 0.10, 1.1, 27.0),
        ], "hotel_glass", 0.34, -36.0)
        add_node("sunset_boardwalk", m_trunk, [
            geom_box(0, 0.35, 0, 8.0, 0.55, 115.0), geom_box(-3.8, 1.1, 0, 0.28, 0.35, 115.0), geom_box(3.8, 1.1, 0, 0.28, 0.35, 115.0),
        ], "boardwalk", 0.58, 24.0)
        palm = geom_merge([geom_frustum_y(0, 0, 0, 0.34, 0.20, 6.2, 8)])
        fronds = [geom_box(math.cos(a * math.tau / 7) * 1.6, 6.2 + 0.2 * (a % 2), math.sin(a * math.tau / 7) * 1.6, 3.2, 0.16, 0.55) for a in range(7)]
        palm_mesh = g.mesh("sunset_palm_mesh", [(palm, m_trunk), (geom_merge(fronds), m_leaf)])
        for i, (sf, lat) in enumerate([(0.05, 22), (0.20, -23), (0.42, 23), (0.66, -23), (0.88, 22)]):
            shared_node("sunset_palm_%d" % i, palm_mesh, "palm_tree", sf, lat, {"scale": 1.0 + 0.06 * (i % 2)})
        add_node("sunset_beach_bar", m_accent, [
            geom_box(0, 2.0, 0, 8.0, 4.0, 12.0), geom_box(0, 4.4, 0, 10.0, 0.45, 14.0),
            geom_box(0, 5.0, 0, 6.0, 1.2, 8.0),
        ], "beach_bar", 0.46, 34.0)
        add_node("sunset_pier", m_concrete, [
            geom_box(0, 1.1, 0, 5.0, 0.4, 64.0), geom_box(-2.2, 0.5, 0, 0.4, 1.0, 64.0), geom_box(2.2, 0.5, 0, 0.4, 1.0, 64.0),
        ], "pier", 0.62, 38.0)
        add_node("sunset_lifeguard_tower", m_roof, [
            geom_box(0, 2.3, 0, 3.0, 0.3, 3.0), geom_box(-1.2, 1.15, -1.2, 0.25, 2.3, 0.25), geom_box(1.2, 1.15, -1.2, 0.25, 2.3, 0.25),
            geom_box(-1.2, 1.15, 1.2, 0.25, 2.3, 0.25), geom_box(1.2, 1.15, 1.2, 0.25, 2.3, 0.25),
            geom_box(0, 2.7, 0, 2.4, 0.4, 2.4), geom_box(0, 3.4, 0, 3.2, 0.18, 3.2),
        ], "lifeguard_tower", 0.80, 24.0)
        add_node("sunset_sea", m_water, [geom_box(0, 0.04, 0, 120, 0.10, 170)], "sea", 0.55, 62.0)
        add_node("sunset_sunshade", m_accent, [
            geom_box(0, 4.0, 0, 0.3, 4.0, 0.3), geom_frustum_y(0, 4.0, 0, 3.6, 0.1, 1.2, 8),
        ], "sunshade", 0.72, -24.0)

    return g.write(path)

# ---------------------------------------------------------------------------
# Audio bank synthesis (48 kHz, 16-bit PCM mono WAV)
# ---------------------------------------------------------------------------
SAMPLE_RATE = 48000

def _wav_write(path, samples):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    arr = array.array("h")
    for s in samples:
        if s > 1.0: s = 1.0
        elif s < -1.0: s = -1.0
        arr.append(int(s * 32760.0))
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SAMPLE_RATE)
        w.writeframes(arr.tobytes())
    return len(arr)

def _engine_samples(bank, mode, n):
    rpm_map = {"idle": 4200.0, "low": 7000.0, "mid": 9600.0, "uppermid": 12100.0, "high": 13900.0, "limiter": 14800.0}
    rpm = rpm_map[mode]
    tune = [0.92, 1.00, 1.07, 1.15][bank % 4]
    dur = n / SAMPLE_RATE
    # Quantise fundamentals so every component closes the loop exactly.
    f0 = max(1.0, round((rpm / 60.0 * 2.0 * tune) * dur) / dur)
    harm = [(1, 0.52), (2, 0.30), (3, 0.22), (4, 0.14), (6, 0.11), (8, 0.07), (11, 0.045)]
    # Slight amplitude roughness from incommensurate loop-safe LFO frequencies.
    lfo1 = round(round(23.0 * tune * dur) / dur * 100) / 100.0
    lfo2 = round(round(61.0 * tune * dur) / dur * 100) / 100.0
    if lfo1 < 1.0 / dur: lfo1 = 1.0 / dur
    if lfo2 < 1.0 / dur: lfo2 = 1.0 / dur
    out = []
    limiter = mode == "limiter"
    for i in range(n):
        t = i / SAMPLE_RATE
        ph = math.tau * f0 * t
        v = 0.0
        for k, a in harm:
            v += a * math.sin(ph * k + 0.21 * k * bank + (0.04 * k if limiter else 0.0))
        if limiter:
            v *= 0.65 + 0.35 * math.tanh(math.sin(math.tau * round(25.0 * dur) / dur * t) * 3.0)
        v *= 0.88 + 0.08 * math.sin(math.tau * lfo1 * t) + 0.04 * math.sin(math.tau * lfo2 * t)
        # soft saturation + exhaust character
        v = math.tanh(v * 1.25) * 0.52
        out.append(v)
    # one-pole smoothing without changing loop periodicity noticeably
    return out

def _synth_effect(kind, n):
    dur = n / SAMPLE_RATE
    out = []
    seed = sum(ord(c) for c in kind) * 7919
    if kind == "turbo_spool":
        f_a, f_b = 620.0, 2400.0
        for i in range(n):
            u = i / max(1, n - 1)
            t = i / SAMPLE_RATE
            f = f_a + (f_b - f_a) * (u ** 1.5)
            # integrate phase analytically
            phase = math.tau * (f_a * t + (f_b - f_a) * (t * (u ** 1.5) / 2.5))
            v = 0.34 * math.sin(phase) + 0.18 * math.sin(phase * 2.01) + 0.10 * (noise01(i, 3, seed) - 0.5) * u
            out.append(v * (0.30 + 0.70 * u))
    elif kind == "turbo_wastegate":
        for i in range(n):
            u = i / n
            t = i / SAMPLE_RATE
            env = (1.0 - u) ** 2.4
            hiss = (noise01(i // 2, 7, seed) - 0.5) * 0.8
            flutter = 0.5 + 0.5 * math.sin(math.tau * 34.0 * t)
            out.append((hiss * flutter + 0.16 * math.sin(math.tau * 420.0 * t)) * env * 0.55)
    elif kind == "upshift":
        for i in range(n):
            u = i / n
            t = i / SAMPLE_RATE
            env = math.exp(-u * 9.0)
            click = (noise01(i, 11, seed) - 0.5) * math.exp(-u * 30.0) * 0.8
            f = 880.0 * math.exp(-u * 2.5)
            out.append((0.38 * math.sin(math.tau * f * t) + click) * env * 0.9)
    elif kind == "downshift":
        for i in range(n):
            u = i / n
            t = i / SAMPLE_RATE
            env = math.sin(math.pi * min(1.0, u * 1.15)) ** 1.3
            f = 520.0 + 980.0 * (u ** 0.8)
            phase = math.tau * (520.0 * t + 980.0 * t * (u ** 0.8) / 1.8)
            blip = 0.38 * math.sin(phase) + 0.15 * math.sin(phase * 2.0)
            click = (noise01(i, 13, seed) - 0.5) * math.exp(-u * 40.0) * 0.5
            out.append((blip + click) * env * 0.85)
    elif kind == "tunnel_reverb":
        for i in range(n):
            u = i / n
            t = i / SAMPLE_RATE
            env = math.exp(-u * 4.2)
            v = (0.20 * math.sin(math.tau * 140.0 * t) + 0.12 * math.sin(math.tau * 281.0 * t) +
                 0.10 * (noise01(i // 3, 5, seed) - 0.5))
            slap = 0.14 * math.sin(math.tau * 74.0 * t) * (0.5 + 0.5 * math.sin(math.tau * 12.0 * t))
            out.append((v + slap) * env * 0.65)
    elif kind == "kerb":
        for i in range(n):
            u = i / n
            t = i / SAMPLE_RATE
            env = min(1.0, u * 20.0) * min(1.0, (1.0 - u) * 20.0)
            rumble = (noise01(i // 4, 17, seed) - 0.5)
            v = 0.30 * math.sin(math.tau * 72.0 * t) + 0.20 * math.sin(math.tau * 144.0 * t) + rumble * 0.35
            out.append(v * env * 0.72)
    elif kind == "gravel_spray":
        for i in range(n):
            u = i / n
            env = math.sin(math.pi * min(1.0, u)) ** 0.8
            nz = noise01(i // 2, 19, seed) - 0.5
            grain = 1.0 if noise01(i // 5, 23, seed) > 0.45 else 0.45
            out.append(nz * grain * env * 0.62 + 0.08 * math.sin(math.tau * 95.0 * (i / SAMPLE_RATE)) * env)
    elif kind == "lockup":
        for i in range(n):
            u = i / n
            t = i / SAMPLE_RATE
            env = min(1.0, u * 30.0) * math.exp(-u * 2.2)
            wob = 1.0 + 0.05 * math.sin(math.tau * 17.0 * t)
            v = (0.34 * math.sin(math.tau * 1050.0 * wob * t) + 0.22 * math.sin(math.tau * 1580.0 * t) +
                 0.10 * (noise01(i // 2, 29, seed) - 0.5))
            out.append(v * env * 0.7)
    elif kind == "pit_gun":
        for i in range(n):
            u = i / n
            t = i / SAMPLE_RATE
            env = min(1.0, u * 60.0) * min(1.0, (1.0 - u) * 12.0)
            pulse = 1.0 if (t * 48.0) % 1.0 < 0.18 else 0.12
            v = (0.38 * math.sin(math.tau * 1900.0 * t) * pulse + (noise01(i // 2, 31, seed) - 0.5) * 0.55 * pulse +
                 0.12 * (noise01(i, 37, seed) - 0.5))
            out.append(v * env * 0.72)
    elif kind == "start_tone_low":
        f = 880.0
        for i in range(n):
            t = i / SAMPLE_RATE
            env = min(1.0, t * 40.0) * min(1.0, (dur - t) * 30.0)
            v = 0.46 * math.sin(math.tau * f * t) + 0.16 * math.sin(math.tau * f * 2.0 * t) + 0.08 * math.sin(math.tau * f * 3.0 * t)
            out.append(v * env * 0.72)
    elif kind == "start_tone_high":
        f = 1320.0
        for i in range(n):
            t = i / SAMPLE_RATE
            env = min(1.0, t * 40.0) * min(1.0, (dur - t) * 30.0)
            v = 0.46 * math.sin(math.tau * f * t) + 0.16 * math.sin(math.tau * f * 2.0 * t)
            out.append(v * env * 0.72)
    elif kind == "start_lights_out":
        for i in range(n):
            u = i / n
            t = i / SAMPLE_RATE
            env = (1.0 - u) ** 1.4
            f = 660.0 + 660.0 * u
            phase = math.tau * (660.0 * t + 660.0 * t * u / 2.0)
            v = 0.35 * math.sin(phase) + 0.20 * math.sin(phase * 1.5) + 0.12 * math.sin(phase * 2.0) + 0.10 * (noise01(i // 2, 41, seed) - 0.5)
            out.append(v * env * 0.8)
    elif kind == "drs_chime":
        for i in range(n):
            u = i / n
            t = i / SAMPLE_RATE
            f = 988.0 if u < 0.45 else 1318.5
            local = t if u < 0.45 else t - dur * 0.45
            env = min(1.0, local * 90.0) * math.exp(-local * 6.5)
            v = 0.44 * math.sin(math.tau * f * local) + 0.18 * math.sin(math.tau * f * 2.0 * local)
            out.append(v * env * 0.8)
    elif kind == "alert_beep":
        f = 1040.0
        for i in range(n):
            t = i / SAMPLE_RATE
            env = min(1.0, t * 80.0) * min(1.0, (dur - t) * 60.0)
            out.append((0.42 * math.sin(math.tau * f * t) + 0.12 * math.sin(math.tau * f * 2 * t)) * env * 0.75)
    elif kind == "alert_high":
        f = 1560.0
        for i in range(n):
            t = i / SAMPLE_RATE
            env = min(1.0, t * 80.0) * min(1.0, (dur - t) * 60.0)
            gate = 1.0 if (t * 9.0) % 1.0 < 0.62 else 0.08
            out.append((0.42 * math.sin(math.tau * f * t) + 0.16 * math.sin(math.tau * f * 1.5 * t)) * env * gate * 0.78)
    else:
        raise ValueError("unknown effect " + kind)
    return out

EFFECT_SPECS = {
    "turbo_spool": 1.25, "turbo_wastegate": 0.55, "upshift": 0.20, "downshift": 0.24,
    "tunnel_reverb": 1.10, "kerb": 0.55, "gravel_spray": 0.95, "lockup": 0.70,
    "pit_gun": 0.60, "start_tone_low": 0.42, "start_tone_high": 0.42,
    "start_lights_out": 1.05, "drs_chime": 0.48, "alert_beep": 0.20, "alert_high": 0.34,
}
ENGINE_MODES = ["idle", "low", "mid", "uppermid", "high", "limiter"]
ENGINE_DUR = {"idle": 1.6, "low": 1.2, "mid": 1.0, "uppermid": 1.0, "high": 1.0, "limiter": 0.9}

def _audio_meta(samples_n):
    return {"sample_rate": SAMPLE_RATE, "bits": 16, "channels": 1, "samples": samples_n, "duration": samples_n / SAMPLE_RATE}

def _task_audio(relpath, spec, out_dir):
    full = os.path.join(out_dir, relpath)
    if spec["type"] == "engine":
        n = round(ENGINE_DUR[spec["mode"]] * SAMPLE_RATE)
        samples = _engine_samples(spec["bank"], spec["mode"], n)
    else:
        n = round(EFFECT_SPECS[spec["kind"]] * SAMPLE_RATE)
        samples = _synth_effect(spec["kind"], n)
    count = _wav_write(full, samples)
    with open(full, "rb") as f:
        data = f.read()
    return {"path": relpath, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(), "audio": _audio_meta(count)}

def _task_model(relpath, spec, out_dir):
    full = os.path.join(out_dir, relpath)
    if spec["type"] == "f1_car":
        size = build_f1_car(full)
    elif spec["type"] == "safety_car":
        size = build_safety_car(full)
    else:
        size = build_circuit_props(spec["circuit"], full)
    with open(full, "rb") as f:
        data = f.read()
    doc = _glb_json(full)
    return {"path": relpath, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(),
            "nodes": [n.get("name", "") for n in doc.get("nodes", [])]}

def _glb_json(path):
    with open(path, "rb") as f:
        data = f.read()
    magic, ver, length = struct.unpack("<III", data[:12])
    if magic != 0x46546C67 or ver != 2 or length != len(data):
        raise ValueError("invalid GLB header: " + path)
    jlen, jtype = struct.unpack("<II", data[12:20])
    if jtype != 0x4E4F534A:
        raise ValueError("missing JSON chunk: " + path)
    return json.loads(data[20:20 + jlen].decode("utf-8"))

# ---------------------------------------------------------------------------
# Plan, worker dispatch, manifest and verification
# ---------------------------------------------------------------------------
REQUIRED_CAR_NODES = ["chassis", "front_wing_left", "front_wing_right", "front_wing_main",
                      "drs_flap", "wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr",
                      "halo", "helmet", "visor", "rain_light", "rear_wing", "steering_wheel"]
REQUIRED_SAFETY_NODES = ["safety_body", "roof_lightbar", "safety_wheel_fl", "safety_wheel_fr",
                         "safety_wheel_rl", "safety_wheel_rr", "headlights", "taillights"]
REQUIRED_PROP_KINDS = {
    "parkland": ["start_gantry", "start_light", "grandstand", "garage_block", "tree", "lake", "pavilion"],
    "figure8": ["start_gantry", "start_light", "grandstand", "garage_block", "tree", "crossover_bridge", "observation_tower"],
    "mountain": ["start_gantry", "start_light", "grandstand", "garage_block", "tree", "rock", "cable_station"],
    "harbor": ["start_gantry", "start_light", "grandstand", "garage_block", "tunnel_segment", "tunnel_portal", "city_block", "harbor_crane", "harbor_water"],
    "desert": ["start_gantry", "start_light", "grandstand", "garage_block", "floodlight_gantry", "palm_tree", "dune", "control_tower"],
    "sunset": ["start_gantry", "start_light", "grandstand", "garage_block", "palm_tree", "hotel", "boardwalk", "sea"],
}

def build_plan():
    tasks = []
    tasks.append(("model", "models/f1_car.glb", {"type": "f1_car"}))
    tasks.append(("model", "models/safety_car.glb", {"type": "safety_car"}))
    for cid in CIRCUITS:
        tasks.append(("model", "models/circuits/%s_props.glb" % cid, {"type": "props", "circuit": cid}))
    for team in range(10):
        rel = "textures/teams/livery_%d.png" % team
        tasks.append(("texture", rel, {"kind": "livery", "params": {"team": team}}))
    for cid, circuit in enumerate(CIRCUITS):
        kinds = CIRCUIT_TEXTURE_KINDS + SPECIAL_TEXTURE_KINDS.get(circuit, [])
        for idx, kind in enumerate(kinds):
            rel = "textures/circuits/%s/%s.png" % (circuit, kind)
            tasks.append(("texture", rel, {"kind": kind, "params": {"cid": cid, "circuit": circuit, "idx": idx}}))
        rel = "textures/circuits/%s/env_cube.rcenv" % circuit
        tasks.append(("texture", rel, {"kind": "env_cube", "params": {"circuit": circuit}}))
    for bank in range(4):
        for mode in ENGINE_MODES:
            rel = "audio/banks/engine_%d_%s.wav" % (bank, mode)
            tasks.append(("audio", rel, {"type": "engine", "bank": bank, "mode": mode}))
    for kind in EFFECT_SPECS:
        rel = "audio/banks/%s.wav" % kind
        tasks.append(("audio", rel, {"type": "effect", "kind": kind}))
    tasks.sort(key=lambda t: t[1])
    return tasks

def _run_task(task, out_dir):
    typ, rel, spec = task
    if typ == "model":
        entry = _task_model(rel, spec, out_dir)
    elif typ == "texture":
        entry = _task_texture(rel, spec["kind"], spec["params"], out_dir)
    elif typ == "audio":
        entry = _task_audio(rel, spec, out_dir)
    else:
        raise ValueError(typ)
    entry["category"] = typ
    return entry

def verify_frontmatter(data):
    """Parse GLB header/JSON, PNG IHDR, or WAV metadata without full decode."""
    if data[:4] == b"glTF":
        magic, ver, length = struct.unpack("<III", data[:12])
        if magic != 0x46546C67 or ver != 2 or length != len(data):
            raise ValueError("bad GLB header/length")
        jlen, jtype = struct.unpack("<II", data[12:20])
        if jtype != 0x4E4F534A:
            raise ValueError("GLB missing JSON chunk")
        doc = json.loads(data[20:20 + jlen].decode("utf-8"))
        blen, btype = struct.unpack("<II", data[20 + jlen:28 + jlen])
        if btype != 0x004E4942 or 28 + jlen + blen != len(data):
            raise ValueError("GLB BIN chunk invalid")
        return {"format": "glb", "json": doc}
    if data[:8] == b"\x89PNG\r\n\x1a\n":
        if data[12:16] != b"IHDR":
            raise ValueError("PNG missing IHDR")
        w, h, depth, color = struct.unpack(">IIBB", data[16:26])
        if (w, h, depth, color) != (TEX_SIZE, TEX_SIZE, 8, 2):
            raise ValueError("PNG must be 2048x2048 8-bit RGB, got %sx%s depth=%s color=%s" % (w, h, depth, color))
        if data[-8:-4] != b"IEND":
            raise ValueError("PNG missing IEND")
        return {"format": "png", "width": w, "height": h}
    if data[:4] == b"RIFF" and data[8:12] == b"WAVE":
        with _BytesWave(data) as w:
            ch, sw, sr, nf = w.getnchannels(), w.getsampwidth(), w.getframerate(), w.getnframes()
        if (ch, sw, sr) != (1, 2, SAMPLE_RATE) or nf <= 0:
            raise ValueError("WAV must be mono 16-bit 48kHz, got ch=%s sw=%s sr=%s frames=%s" % (ch, sw, sr, nf))
        return {"format": "wav", "sample_rate": sr, "bits": sw * 8, "frames": nf}
    if data[:6] == b"RCENV1":
        if len(data) < 16:
            raise ValueError("rcenv header truncated")
        face_size, levels = struct.unpack("<II", data[8:16])
        if face_size != ENV_SIZE or levels != ENV_LEVELS:
            raise ValueError("rcenv must be %dx%d with %d mip levels, got %sx%s lv=%s" % (
                ENV_SIZE, ENV_SIZE, ENV_LEVELS, face_size, face_size, levels))
        total = 16
        for lv in range(levels):
            n = max(1, face_size >> lv)
            total += 6 * n * n * 3 * 2
        if total != len(data):
            raise ValueError("rcenv payload size %d != expected %d" % (len(data), total))
        return {"format": "rcenv", "face_size": face_size, "levels": levels, "faces": 6}
    raise ValueError("unrecognised asset format")

class _BytesWave:
    """Tiny in-memory context wrapper so verify can inspect bytes from disk."""
    def __init__(self, data):
        import io
        self._bio = io.BytesIO(data)
        self._w = wave.open(self._bio, "rb")
    def __enter__(self):
        return self._w
    def __exit__(self, *a):
        self._w.close(); self._bio.close()

def verify_assets(out_dir):
    manifest_path = os.path.join(out_dir, "asset_manifest.json")
    if not os.path.isfile(manifest_path):
        print("VERIFY FAILED: missing %s (run generator first)" % manifest_path)
        return False
    with open(manifest_path, "r", encoding="utf-8") as f:
        manifest = json.load(f)
    entries = manifest.get("outputs", [])
    expected = {rel for _, rel, _ in build_plan()}
    got = {e["path"] for e in entries}
    errors = []
    missing = sorted(expected - got)
    extra = sorted(got - expected)
    if missing: errors.append("manifest missing assets: %s" % missing[:8])
    if extra: errors.append("manifest has unexpected assets: %s" % extra[:8])
    if len(entries) != len(expected): errors.append("manifest count %d != expected %d" % (len(entries), len(expected)))
    glb_cache = {}
    for e in entries:
        rel = e["path"]
        full = os.path.join(out_dir, rel)
        if not os.path.isfile(full):
            errors.append("missing file %s" % rel); continue
        with open(full, "rb") as f:
            data = f.read()
        if len(data) != e.get("bytes"):
            errors.append("size mismatch %s" % rel)
        if hashlib.sha256(data).hexdigest() != e.get("sha256"):
            errors.append("sha256 mismatch %s" % rel)
        if len(data) < 44:
            errors.append("too small %s" % rel); continue
        try:
            meta = verify_frontmatter(data)
        except Exception as ex:
            errors.append("%s: %s" % (rel, ex)); continue
        if rel.endswith(".glb"):
            glb_cache[rel] = meta["json"]
        if rel.endswith(".png"):
            if e.get("w") != TEX_SIZE or e.get("h") != TEX_SIZE:
                errors.append("texture metadata size wrong %s" % rel)
        if rel.endswith(".rcenv"):
            if (meta.get("format") != "rcenv" or e.get("face_size") != ENV_SIZE or
                    e.get("levels") != ENV_LEVELS or e.get("faces") != 6):
                errors.append("environment cubemap metadata wrong %s" % rel)
        if rel.endswith(".wav"):
            if e.get("audio", {}).get("sample_rate") != SAMPLE_RATE:
                errors.append("audio metadata wrong %s" % rel)
    # Structural checks on models.
    f1 = glb_cache.get("models/f1_car.glb", {})
    names = {n.get("name") for n in f1.get("nodes", [])}
    for rn in REQUIRED_CAR_NODES:
        if rn not in names:
            errors.append("f1_car.glb missing node %s" % rn)
    if not f1.get("animations"):
        errors.append("f1_car.glb missing DRS animation")
    else:
        targets = [c.get("target", {}).get("node") for a in f1["animations"] for c in a.get("channels", [])]
        target_names = {f1.get("nodes", [])[i].get("name") for i in targets if isinstance(i, int) and i < len(f1.get("nodes", []))}
        if "drs_flap" not in target_names:
            errors.append("f1_car.glb animation does not target drs_flap")
    sc = glb_cache.get("models/safety_car.glb", {})
    snames = {n.get("name") for n in sc.get("nodes", [])}
    for rn in REQUIRED_SAFETY_NODES:
        if rn not in snames:
            errors.append("safety_car.glb missing node %s" % rn)
    for circuit in CIRCUITS:
        rel = "models/circuits/%s_props.glb" % circuit
        doc = glb_cache.get(rel, {})
        if not doc:
            errors.append("missing prop GLB %s" % rel); continue
        kinds = {n.get("extras", {}).get("kind") for n in doc.get("nodes", [])}
        for rk in REQUIRED_PROP_KINDS[circuit]:
            if rk not in kinds:
                errors.append("%s missing prop kind %s" % (rel, rk))
        # start gantry must carry 5 distinct light nodes
        lights = [n.get("name") for n in doc.get("nodes", []) if n.get("extras", {}).get("kind") == "start_light"]
        if len(lights) != 5 or len(set(lights)) != 5:
            errors.append("%s must contain 5 named start lights" % rel)
    if errors:
        print("VERIFY FAILED (%d issues):" % len(errors))
        for err in errors[:40]:
            print("  - " + err)
        return False
    counts = manifest.get("counts", {})
    print("VERIFY OK: %d assets (%d models, %d textures, %d audio files), all 2048x2048 PNGs, 256x256 HDR env cubemaps and 48kHz/16-bit WAVs valid" % (
        len(entries), counts.get("model", 0), counts.get("texture", 0), counts.get("audio", 0)))
    return True

def generate(out_dir, jobs):
    tasks = build_plan()
    os.makedirs(out_dir, exist_ok=True)
    t0 = time.time()
    entries = []
    ctx = mp.get_context("fork") if hasattr(os, "fork") else mp.get_context("spawn")
    if jobs <= 1:
        for task in tasks:
            entries.append(_run_task(task, out_dir))
    else:
        with ctx.Pool(processes=jobs) as pool:
            func = partial(_run_task, out_dir=out_dir)
            for i, entry in enumerate(pool.imap_unordered(func, tasks, chunksize=1), 1):
                entries.append(entry)
                if i % 25 == 0 or i == len(tasks):
                    print("  generated %d/%d assets..." % (i, len(tasks)), flush=True)
    entries.sort(key=lambda e: e["path"])
    counts = {}
    bytes_by_cat = {}
    for e in entries:
        c = e.pop("category")
        counts[c] = counts.get(c, 0) + 1
        bytes_by_cat[c] = bytes_by_cat.get(c, 0) + e.get("bytes", 0)
    manifest = {
        "version": 1,
        "generator": "tools/gen_assets.py",
        "deterministic": True,
        "counts": counts,
        "bytes": bytes_by_cat,
        "outputs": entries,
    }
    manifest_path = os.path.join(out_dir, "asset_manifest.json")
    with open(manifest_path, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=1, sort_keys=True)
        f.write("\n")
    total_bytes = sum(e.get("bytes", 0) for e in entries)
    print("Generated %d assets (%.1f MB) in %.1fs -> %s" % (len(entries), total_bytes / (1024 * 1024), time.time() - t0, out_dir))
    for c in sorted(counts):
        print("  %-8s %3d files  %7.2f MB" % (c, counts[c], bytes_by_cat[c] / (1024 * 1024)))
    return manifest

def main(argv=None):
    ap = argparse.ArgumentParser(description="Generate deterministic RustCore GP 3D/audio assets")
    ap.add_argument("--out", default=DEFAULT_OUT, help="assets output directory")
    ap.add_argument("--jobs", type=int, default=min(8, os.cpu_count() or 2))
    ap.add_argument("--verify", action="store_true", help="verify previously generated assets and manifest")
    args = ap.parse_args(argv)
    if args.verify:
        ok = verify_assets(args.out)
        return 0 if ok else 1
    generate(args.out, max(1, args.jobs))
    return 0

if __name__ == "__main__":
    sys.exit(main())
