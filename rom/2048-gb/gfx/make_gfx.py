#!/usr/bin/env python3
"""Generates all graphics for 2048-gb from scratch. CC0 1.0 (public domain): see LICENSE-CC0.txt.

Outputs (next to this script): tiles.2bpp, sprites.2bpp, title.2bpp, title_tilemap.inc,
plus tiles.png / sprites.png / title.png previews.

Layout contracts with 2048.asm (do not change without changing the asm):
  tiles.2bpp   tile id 0x10+16*k .. +15 : 4x4-tile block for value k (0=empty, 1=2, 2=4 ... 12=4096)
               0xE0..0xE2 "SCORE", 0xE3..0xE7 "HIGH SCORE", 0xE8..0xF1 digits 0-9, id 0 = background
  sprites.2bpp 8x16 sprites: glyph k = tiles 2k (top), 2k+1 (bottom)
               k 0..9 "Game over!", k 10..18 "You win!", k 24..29 pill A, k 32..37 pill B,
               tile 96+2d digit d, tile 116 '+'
  title.2bpp   144 tiles, referenced by title_tilemap.inc (20x18)
Colour indices: BG tiles 0=white 1=light 2=mid 3=dark; sprites 0=transparent 1=white(outline) 3=black.
"""
import os, sys

HERE = os.path.dirname(os.path.abspath(__file__))

# ---------- 5x7 bitmap font (own design); rows top->bottom, '#' = on ----------
F = {}
def g(ch, *rows):
    rows = list(rows) + ["....."] * (8 - len(rows))
    assert len(rows) == 8 and all(len(r) == 5 for r in rows), ch
    F[ch] = rows

g("0", ".###.", "#...#", "#..##", "#.#.#", "##..#", "#...#", ".###.")
g("1", "..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###.")
g("2", ".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####")
g("3", ".###.", "#...#", "....#", "..##.", "....#", "#...#", ".###.")
g("4", "...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#.")
g("5", "#####", "#....", "####.", "....#", "....#", "#...#", ".###.")
g("6", "..##.", ".#...", "#....", "####.", "#...#", "#...#", ".###.")
g("7", "#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#...")
g("8", ".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###.")
g("9", ".###.", "#...#", "#...#", ".####", "....#", "...#.", ".##..")
g("C", ".###.", "#...#", "#....", "#....", "#....", "#...#", ".###.")
g("G", ".###.", "#...#", "#....", "#.###", "#...#", "#...#", ".####")
g("H", "#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#")
g("O", ".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###.")
g("P", "####.", "#...#", "#...#", "####.", "#....", "#....", "#....")
g("R", "####.", "#...#", "#...#", "####.", "#.#..", "#..#.", "#...#")
g("S", ".####", "#....", "#....", ".###.", "....#", "....#", "####.")
g("T", "#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#..")
g("Y", "#...#", "#...#", ".#.#.", "..#..", "..#..", "..#..", "..#..")
g("a", ".....", ".....", ".###.", "....#", ".####", "#...#", ".####")
g("b", "#....", "#....", "####.", "#...#", "#...#", "#...#", "####.")
g("c", ".....", ".....", ".###.", "#....", "#....", "#...#", ".###.")
g("e", ".....", ".....", ".###.", "#...#", "#####", "#....", ".###.")
g("g", ".....", ".....", ".####", "#...#", "#...#", ".####", "....#", ".###.")
g("h", "#....", "#....", "####.", "#...#", "#...#", "#...#", "#...#")
g("i", "..#..", ".....", ".##..", "..#..", "..#..", "..#..", ".###.")
g("l", ".##..", "..#..", "..#..", "..#..", "..#..", "..#..", ".###.")
g("m", ".....", ".....", "##.#.", "#.#.#", "#.#.#", "#.#.#", "#.#.#")
g("n", ".....", ".....", "####.", "#...#", "#...#", "#...#", "#...#")
g("o", ".....", ".....", ".###.", "#...#", "#...#", "#...#", ".###.")
g("p", ".....", ".....", "####.", "#...#", "#...#", "####.", "#....", "#....")
g("q", ".....", ".....", ".####", "#...#", "#...#", ".####", "....#", "....#")
g("r", ".....", ".....", "#.##.", "##..#", "#....", "#....", "#....")
g("s", ".....", ".....", ".####", "#....", ".###.", "....#", "####.")
g("t", ".#...", ".#...", "####.", ".#...", ".#...", ".#..#", "..##.")
g("u", ".....", ".....", "#...#", "#...#", "#...#", "#...#", ".####")
g("v", ".....", ".....", "#...#", "#...#", "#...#", ".#.#.", "..#..")
g("w", ".....", ".....", "#...#", "#...#", "#.#.#", "#.#.#", ".#.#.")
g("y", ".....", ".....", "#...#", "#...#", "#...#", ".####", "....#", ".###.")
g("!", "..#..", "..#..", "..#..", "..#..", "..#..", ".....", "..#..")
g("-", ".....", ".....", ".....", ".###.")
g(".", ".....", ".....", ".....", ".....", ".....", ".....", "..#..")
g(" ")

# 3x5 caps for the score labels
S3 = {
    "S": ("###", "#..", "###", "..#", "###"), "C": ("###", "#..", "#..", "#..", "###"),
    "O": ("###", "#.#", "#.#", "#.#", "###"), "R": ("###", "#.#", "##.", "#.#", "#.#"),
    "E": ("###", "#..", "##.", "#..", "###"), "H": ("#.#", "#.#", "###", "#.#", "#.#"),
    "I": ("###", ".#.", ".#.", ".#.", "###"), "G": ("###", "#..", "#.#", "#.#", "###"),
}

# ---------- tiny canvas ----------
class Img:
    def __init__(self, w, h, fill=0):
        self.w, self.h = w, h
        self.p = [[fill] * w for _ in range(h)]
    def set(self, x, y, v):
        if 0 <= x < self.w and 0 <= y < self.h: self.p[y][x] = v
    def get(self, x, y):
        return self.p[y][x] if 0 <= x < self.w and 0 <= y < self.h else None
    def rect(self, x0, y0, x1, y1, v):
        for y in range(y0, y1 + 1):
            for x in range(x0, x1 + 1): self.set(x, y, v)
    def frame(self, x0, y0, x1, y1, v):
        for x in range(x0, x1 + 1): self.set(x, y0, v); self.set(x, y1, v)
        for y in range(y0, y1 + 1): self.set(x0, y, v); self.set(x1, y, v)
    def round_corners(self, x0, y0, x1, y1, v):
        for (x, y) in ((x0, y0), (x1, y0), (x0, y1), (x1, y1)): self.set(x, y, v)
    def tile(self, tx, ty):
        return [row[tx * 8:tx * 8 + 8] for row in self.p[ty * 8:ty * 8 + 8]]

def glyph_mask(ch, sx=1, sy=1, bold=False):
    """-> set of (x,y) lit pixels of a glyph scaled by sx,sy (7 rows unless descender), and its (w,h)."""
    rows = F[ch]
    pts = set()
    for y, r in enumerate(rows):
        for x, c in enumerate(r):
            if c == "#":
                for dx in range(sx):
                    for dy in range(sy):
                        pts.add((x * sx + dx, y * sy + dy))
                        if bold: pts.add((x * sx + dx + 1, y * sy + dy))
    return pts

def text_mask(s, sx=1, sy=1, bold=False, adv=None, gap=1):
    """lay a string out left to right; returns (pts, width)."""
    adv = adv or (5 * sx + gap * sx + (1 if bold else 0))
    pts, x = set(), 0
    for ch in s:
        for (px, py) in glyph_mask(ch, sx, sy, bold): pts.add((px + x, py))
        x += adv
    return pts, x - gap * sx

def paint(img, pts, ox, oy, v):
    for (x, y) in pts: img.set(ox + x, oy + y, v)

def dilate(pts):
    out = set(pts)
    for (x, y) in pts:
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1): out.add((x + dx, y + dy))
    return out

def bbox_w(pts): return max(x for x, _ in pts) - min(x for x, _ in pts) + 1 if pts else 0

# ---------- 2bpp ----------
def encode(img, tiles_w, tiles_h):
    out = bytearray()
    for ty in range(tiles_h):
        for tx in range(tiles_w):
            for row in img.tile(tx, ty):
                lo = hi = 0
                for v in row:
                    lo = (lo << 1) | (v & 1); hi = (hi << 1) | ((v >> 1) & 1)
                out += bytes((lo, hi))
    return bytes(out)

def encode_tiles(tiles):
    out = bytearray()
    for t in tiles:
        for row in t:
            lo = hi = 0
            for v in row:
                lo = (lo << 1) | (v & 1); hi = (hi << 1) | ((v >> 1) & 1)
            out += bytes((lo, hi))
    return bytes(out)

def save_png(img, path, pal):
    from PIL import Image
    im = Image.new("RGB", (img.w, img.h))
    im.putdata([pal[v] for row in img.p for v in row])
    im.save(path)

BG_PAL = {0: (255, 255, 255), 1: (170, 170, 170), 2: (102, 102, 102), 3: (27, 27, 27)}
SPR_PAL = {0: (254, 255, 252), 1: (199, 201, 198), 2: (120, 120, 120), 3: (0, 1, 0)}

# ============================ tiles.2bpp ============================
def make_tiles():
    img = Img(32, 66 * 8, 1)                    # 4 tiles wide x 66 tile rows, background = index 1
    # card styles per value index k: (fill, border, digit colour)
    def style(k):
        if k == 0: return (1, 2, None)
        if k <= 2: return (0, 2, 3)      # 2, 4
        if k <= 5: return (1, 0, 3)      # 8, 16, 32
        if k <= 8: return (2, 3, 0)      # 64, 128, 256
        return (3, 2, 0)                 # 512 .. 4096
    for k in range(13):
        blk = Img(32, 32, 1)
        fill, border, dig = style(k)
        blk.rect(1, 1, 30, 30, fill)
        blk.frame(1, 1, 30, 30, border)
        blk.round_corners(1, 1, 30, 30, 1)
        if dig is not None:
            s = str(2 ** k)
            n = len(s)
            if n == 1:   pts, w = text_mask(s, 3, 3, False, adv=18); hh = 21
            elif n == 2: pts, w = text_mask(s, 2, 2, False, adv=12); hh = 14
            else:        pts, w = text_mask(s, 1, 2, True, adv=7); hh = 14
            ox = (32 - w) // 2 - min((x for x, _ in pts), default=0)
            oy = (32 - hh) // 2
            paint(blk, pts, ox, oy, dig)
        top = (4 + 4 * k) * 8
        for y in range(32):
            for x in range(32): img.set(x, top + y, blk.p[y][x])
    # labels: ids E0.. -> tile rows 56.., 4 tiles per row
    def strip(s, tiles):
        st = Img(8 * tiles, 8, 1)
        x = 0
        for ch in s:
            if ch == " ": x += 2; continue
            for yy, r in enumerate(S3[ch]):
                for xx, c in enumerate(r):
                    if c == "#": st.set(x + xx, 1 + yy, 3)
            x += 4
        return st
    def put_tiles(st, first_id):
        for i in range(st.w // 8):
            tid = first_id + i; tx, ty = tid % 4, tid // 4
            for y in range(8):
                for x in range(8): img.set(tx * 8 + x, ty * 8 + y, st.p[y][i * 8 + x])
    put_tiles(strip("SCORE", 3), 0xE0)
    put_tiles(strip("HIGH SCORE", 5), 0xE3)
    for d in range(10):
        cell = Img(8, 8, 1)
        paint(cell, glyph_mask(str(d)), 1, 0, 3)
        put_tiles(cell, 0xE8 + d)
    return img

# ============================ sprites.2bpp ============================
def make_sprites():
    img = Img(128, 64, 0)
    def glyph_cell(k, ch):
        if ch == " ": return
        body = glyph_mask(ch, 1, 2, True)          # 6 wide x 14 tall; shifted by 1 so the outline fits
        cell = Img(8, 16, 0)
        paint(cell, {(x + 1, y + 1) for (x, y) in dilate(body)}, 0, 0, 1)   # outline: index 1 (shown white)
        paint(cell, {(x + 1, y + 1) for (x, y) in body}, 0, 0, 3)
        put_glyph(k, cell)
    def put_glyph(k, cell):
        for half in (0, 1):
            t = 2 * k + half; tx, ty = (t % 16) * 8, (t // 16) * 8
            for y in range(8):
                for x in range(8):
                    if cell.p[half * 8 + y][x]: img.set(tx + x, ty + y, cell.p[half * 8 + y][x])
    for k, ch in enumerate("Game over!"): glyph_cell(k, ch)
    for k, ch in enumerate(" You win!", start=10): glyph_cell(k, ch)
    def pill(k0, s):
        p = Img(48, 16, 0)
        p.rect(0, 0, 47, 15, 3)
        for c in ((0, 0), (1, 0), (0, 1), (46, 0), (47, 0), (47, 1), (0, 14), (0, 15), (1, 15), (47, 14), (47, 15), (46, 15)):
            p.set(*c, 0)
        pts, w = text_mask(s)
        paint(p, pts, (48 - w) // 2, 4, 1)
        for i in range(6):
            cell = Img(8, 16, 0)
            for y in range(16):
                for x in range(8): cell.p[y][x] = p.p[y][i * 8 + x]
            put_glyph(k0 + i, cell)
    pill(24, "Retry")
    pill(32, "Go on")
    def put8(tile, rows):
        tx, ty = (tile % 16) * 8, (tile // 16) * 8
        for (x, y) in rows: img.set(tx + x, ty + y, 3)
    for d in range(10): put8(96 + 2 * d, {(x + 1, y) for (x, y) in glyph_mask(str(d))})
    plus = {(1, 3), (2, 3), (3, 3), (4, 3), (5, 3), (3, 1), (3, 2), (3, 4), (3, 5)}
    put8(116, plus)
    return img

# ============================ title ============================
def make_title():
    scr = Img(160, 144, 1)
    # logo "2048-gb": big, black with 1px white outline
    s = "2048-gb"
    pts, w = text_mask(s, 3, 3, False, adv=18)
    # '-' and letters share the advance; trim to look even
    ox = (160 - w) // 2 - min(x for x, _ in pts)
    oy = 14
    paint(scr, dilate(pts), ox, oy, 0)
    paint(scr, pts, ox, oy, 3)
    def line(text, y):
        p, w = text_mask(text)
        paint(scr, p, (160 - w) // 2, y, 3)
    line("Port by Sanqui", 64)
    line("Original game by", 80)
    line("Gabriele Cirulli", 92)
    line("Press Start!", 120)
    return scr

def build_title(scr):
    tiles, ids, order = [], [], {}
    blank = tuple(tuple(r) for r in [[1] * 8] * 8)
    order[blank] = 0; tiles.append([list(r) for r in blank])
    for ty in range(18):
        for tx in range(20):
            t = scr.tile(tx, ty); key = tuple(tuple(r) for r in t)
            if key not in order: order[key] = len(tiles); tiles.append(t)
            ids.append(order[key])
    if len(tiles) > 144:
        sys.exit(f"title needs {len(tiles)} tiles, limit is 144")
    while len(tiles) < 144: tiles.append([list(r) for r in blank])
    return tiles, ids

def main():
    tiles = make_tiles()
    open(os.path.join(HERE, "tiles.2bpp"), "wb").write(encode(tiles, 4, 66))
    sprites = make_sprites()
    open(os.path.join(HERE, "sprites.2bpp"), "wb").write(encode(sprites, 16, 8))
    scr = make_title()
    ttiles, ids = build_title(scr)
    open(os.path.join(HERE, "title.2bpp"), "wb").write(encode_tiles(ttiles))
    with open(os.path.join(HERE, "title_tilemap.inc"), "w") as f:
        f.write("; generated by gfx/make_gfx.py -- 20x18 title screen tilemap\n")
        for r in range(18):
            f.write("    db " + ", ".join("$%02x" % i for i in ids[r * 20:(r + 1) * 20]) + "\n")
    try:
        save_png(tiles, os.path.join(HERE, "tiles.png"), BG_PAL)
        save_png(sprites, os.path.join(HERE, "sprites.png"), SPR_PAL)
        save_png(scr, os.path.join(HERE, "title.png"), BG_PAL)
    except ImportError:
        print("Pillow not installed: skipped PNG previews")
    print("unique title tiles:", len(set(ids)))

if __name__ == "__main__":
    main()
