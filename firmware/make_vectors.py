#!/usr/bin/env python3
"""Write the INPUTS of the v1 and v2 conformance vectors (`FIRMWARE.md` §9) into firmware/vectors/.

Context: Damage draws on Adam's G2 glasses through a custom firmware build (`FORK.md`).
Two implementations of the drawing contract must agree byte for byte: the firmware's
C (run on the PC by the fork's host harness, `~/damage-cfw/host/`) and Damage's Kotlin
simulator (`core/.../sim/GlassFirmwareSim.kt`). A vector is a message sequence and,
after each step, the CRC-32 of each lens's 640x480 packed shadow.

This script is clean-room Damage code: every message is built from the documented
v1 formats (`memory g2-cfw-mode-table`, `overview.md` §4, `core/.../wire/CfwModes.kt`),
never from the firmware C. It writes the steps with EMPTY expectations; the fork's
`host/run_vectors.py --write` fills them from the C, and `ConformanceVectorTest`
checks the simulator against them. v1 is the installed firmware, so for v1 the C is
the reference; a disagreement is a finding about the simulator or about the docs.

    python3 firmware/make_vectors.py                 # writes every vector's inputs (v1-*, v2-*, v3-*)
    python3 firmware/make_vectors.py --only v3       # writes only the v3-* files; the rest are left as they are
    python3 firmware/make_vectors.py --only v5       # C3's set (FIRMWARE.md §7.13): the v5-* inputs alone
    python3 firmware/make_vectors.py --check         # the C1 builders' self-check; writes nothing

A plain run writes a vector whose file is not yet in firmware/vectors/ there unfilled (and an unfilled file there turns
ConformanceVectorTest red), so a run before that vector's fill uses --out or --only.

A file that already exists keeps the expectations of the longest prefix of steps whose inputs (and vector-level
keys) did not change: those are the C's answers to the same input. Every step from the first changed one on is
written with an empty expectation, for the fork's `host/run_vectors.py --write` to fill. A `features` list widened
to more builds keeps them too. Every list names 0x13fdff (FEATURES_C5F) but six (NO_BIT14, the -c4, -c5a and -c5d v7
inputs), and 0x11fdff (FEATURES_C5D) but five of those six (not -c5d) and the fall's (V7_FALL_SETS).

Ops in a step: {"tick": ms} sets the firmware clock, {"lease": "acquire"|"release"}
sends the framebuffer lease op, {"msg": HEX} is one completed image message; Phase 2
(`FIRMWARE.md` §4): {"flags": N} is a FLAGS_SET of the whole set N, {"cachesize": KiB} the
CACHE_SIZE op. A step's expectation holds each lens's shadow CRC, the return codes, and the
refusal record (fields 23-25) and the status register (field 4) after the step, as
`"ref": {"L": [mode, reason, seq, status], "R": [...]}`.

C1 (`FIRMWARE.md` §5.10, the v3-* set): {"wake": true} is one engine wake at the clock the last `tick` op set; a
vector's "features" key is the DamageCaps features of the build it is for (0x1ff). The C adds the expectations
"N" (RIGHT's notify-114 bodies, fields 9 and 11 dropped), "W" (each lens's planned wait) and "G" (field 17).
"""
import json, math, pathlib, struct, zlib
from itertools import combinations_with_replacement

W, H = 640, 480
OUT = pathlib.Path(__file__).resolve().parent / "vectors"

def lcg(seed):
    x = seed & 0xFFFFFFFF
    while True:
        x = (x * 1664525 + 1013904223) & 0xFFFFFFFF
        yield x >> 16

def pattern(w, h, seed):
    """Levels 0..15 mixing long runs (every RLE token size) and noise."""
    g = lcg(seed)
    out = []
    while len(out) < w * h:
        r = next(g)
        if r % 5 == 0:
            out.extend([r % 16] * (1 + next(g) % 900))        # runs up to 900: the 2- and 4-byte tokens
        elif r % 5 == 1:
            out.extend([r % 16] * (1 + next(g) % 15))         # the 1-byte token
        else:
            out.extend(next(g) % 16 for _ in range(1 + next(g) % 12))
    return out[:w * h]

def nibbles_packed(levels, w, h):
    """Row-packed 4bpp as a nibble stream, high nibble = left pixel, a pad nibble
    ending each row when the width is odd (the modes 3/6 layout)."""
    out = []
    for y in range(h):
        row = levels[y * w:(y + 1) * w]
        out.extend(row)
        if w % 2: out.append(0)
    return out

def rle(nibs):
    """[cnt4|color4] 1..15 · [0|color4][cnt8] 1..255 · [0|color4][0][lo][hi] 1..65535."""
    out = bytearray()
    i = 0
    while i < len(nibs):
        c = nibs[i]
        j = i
        while j < len(nibs) and nibs[j] == c and j - i < 65535:
            j += 1
        n = j - i
        if n <= 15: out.append((n << 4) | c)
        elif n <= 255: out += bytes([c, n])
        else: out += bytes([c, 0, n & 0xFF, n >> 8])
        i = j
    return bytes(out)

def z(b): return zlib.compress(b, 6)
def u16(v): return bytes([v & 0xFF, (v >> 8) & 0xFF])

def keyframe(levels): return bytes([6]) + z(rle(nibbles_packed(levels, W, H)))

def delta(l, t, w, h, fid, levels):
    assert l % 4 == 0 and w % 4 == 0 and t % 2 == 0 and h % 2 == 0
    return bytes([3, l // 4, t // 2, w // 4, h // 2]) + u16(fid) + z(rle(nibbles_packed(levels, w, h)))

def delta_stereo(lL, lR, t, w, h, fid, levels):
    box = lambda l: bytes([l // 4, t // 2, w // 4, h // 2])
    return bytes([0x83]) + box(lL) + box(lR) + u16(fid) + z(rle(nibbles_packed(levels, w, h)))

def copy(s, d):
    return bytes([9]) + b"".join(u16(v) for v in (*s, *d))

def copy_stereo(sL, dL, sR, dR):
    return bytes([0x89]) + b"".join(u16(v) for v in (*sL, *dL, *sR, *dR))

def batch(*subs):
    return bytes([8, len(subs)]) + b"".join(u16(len(s)) + s for s in subs)

def cache_image(w, h, levels):
    """[w:u8][h:u8][RLE of exactly w*h pixels] — no row pad nibble."""
    return bytes([w, h]) + rle(levels)

def cache_write(*entries):
    return bytes([12]) + b"".join(u16(off) + u16(len(data)) + data for off, data in entries)

def draw_image(off, x, y, options): return bytes([13]) + u16(off) + u16(x) + u16(y) + bytes([options])

def draw_string(font, x, y, options, text):
    return bytes([14]) + u16(font) + u16(x) + u16(y) + bytes([options, len(text)]) + text

# ---- Phase 2, the drawing contract v2 (`FIRMWARE.md` §4) --------------------------------
def s16(v):
    assert -32768 <= v <= 32767
    return u16(v & 0xFFFF)
def rect(l, t, w, h): return b"".join(u16(v) for v in (l, t, w, h))
def image2(w, h, levels):
    """A v2 image record: [w u16][h u16][RLE of exactly w*h pixels], no row pad."""
    return u16(w) + u16(h) + rle(levels)
def draw2(off4, x, y, options): return bytes([17]) + u16(off4) + s16(x) + s16(y) + bytes([options])
def draw2_pair(off4, xL, xR, y, options): return bytes([0x91]) + u16(off4) + s16(xL) + s16(xR) + s16(y) + bytes([options])
def string2(font4, x, y, options, text): return bytes([18]) + u16(font4) + s16(x) + s16(y) + bytes([options, len(text)]) + text
def string2_pair(font4, xL, xR, y, options, text):
    return bytes([0x92]) + u16(font4) + s16(xL) + s16(xR) + s16(y) + bytes([options, len(text)]) + text
def cache_write2(*entries): return bytes([19]) + b"".join(u16(off4) + u16(len(data)) + data for off4, data in entries)
def clip(r): return bytes([20]) + r
def clip_pair(rL, rR): return bytes([0x94]) + rL + rR
def fill(r, level): return bytes([21]) + r + bytes([level])
def fill_pair(rL, rR, level): return bytes([0x95]) + rL + rR + bytes([level])
def lut_bytes(table):
    """16 entries packed two per byte, entry i in nibble i, high nibble first."""
    assert len(table) == 16
    return bytes([(table[i] << 4) | table[i + 1] for i in range(0, 16, 2)])
def lut(r, table): return bytes([22]) + r + lut_bytes(table)
def lut_pair(rL, rR, table): return bytes([0x96]) + rL + rR + lut_bytes(table)
def capture(slot, r): return bytes([23, 0, slot]) + r
def capture_pair(slot, rL, rR): return bytes([0x97, 0, slot]) + rL + rR
def restore(slot): return bytes([23, 1, slot])
def free_slot(slot): return bytes([23, 2, slot])
def hint(y0, y1): return bytes([24]) + u16(y0) + u16(y1)
DRAW2 = 0x0004
def flags(n): return {"flags": n}
def cachesize(kib): return {"cachesize": kib}

def runs_pattern(w, h, seed):
    """Levels 0..15 in long runs (40..300 px) with a few noisy patches: a big image whose
    RLE stays small enough for one message."""
    g = lcg(seed)
    out = []
    while len(out) < w * h:
        r = next(g)
        if r % 7 == 0:
            out.extend(next(g) % 16 for _ in range(1 + next(g) % 6))
        else:
            out.extend([r % 16] * (40 + next(g) % 260))
    return out[:w * h]

class Cache2:
    """Packs v2 records 4-byte aligned; offsets come back in 4-byte units (off4)."""
    def __init__(self, start=64): self.buf = bytearray(start); self.entries = []
    def add(self, data):
        while len(self.buf) % 4: self.buf.append(0)
        off = len(self.buf)
        self.buf += data
        self.entries.append((off // 4, bytes(data)))
        return off // 4
    def reserve(self, n):
        while len(self.buf) % 4: self.buf.append(0)
        off = len(self.buf); self.buf += bytes(n); return off // 4
    def put(self, off4, data):
        self.buf[off4 * 4:off4 * 4 + len(data)] = data
        self.entries.append((off4, bytes(data)))
    def messages(self, chunk=3000):
        """Mode-19 messages writing every entry, in order, each under `chunk` bytes of data."""
        out, cur, size = [], [], 0
        for off4, data in self.entries:
            pos = 0
            while pos < len(data):
                n = min(chunk, len(data) - pos)
                if size + n > chunk and cur:
                    out.append(cache_write2(*cur)); cur, size = [], 0
                cur.append((off4 + pos // 4, data[pos:pos + n])); size += n
                pos += n
                assert pos == len(data) or n % 4 == 0
        if cur: out.append(cache_write2(*cur))
        return out

def stock(): return {"stock": True}          # the stock compositor's own repaint (`FIRMWARE.md` §9)
def step(*ops): return {"ops": list(ops), "expect": {}}
def msg(b): return {"msg": b.hex()}

def vectors():
    v = []
    kf = keyframe(pattern(W, H, 1))
    box = lambda w, h, s: pattern(w, h, s)

    v.append({"name": "v1-keyframe", "steps": [
        step({"tick": 1000}, msg(kf)),
        step(msg(keyframe(pattern(W, H, 2)))),
    ]})
    v.append({"name": "v1-delta", "steps": [
        step({"tick": 1000}, msg(kf)),
        step(msg(delta(40, 60, 200, 100, 1, box(200, 100, 3)))),
        step(msg(delta(0, 0, 640, 2, 2, box(640, 2, 4)))),               # the full-width top row pair
        step(msg(delta(636, 478, 4, 2, 3, box(4, 2, 5)))),               # the last cell
        step(msg(delta_stereo(100, 108, 300, 120, 40, 4, box(120, 40, 6)))),
    ]})
    v.append({"name": "v1-copy", "steps": [
        step({"tick": 1000}, msg(kf)),
        step(msg(copy((40, 100, 320, 200), (40, 104, 320, 200)))),     # overlapping, downward
        step(msg(copy((40, 104, 320, 200), (40, 100, 320, 200)))),     # overlapping, upward
        step(msg(copy((1, 3, 333, 77), (6, 5, 333, 77)))),             # odd coordinates: the nibble path
        step(msg(copy_stereo((0, 200, 600, 80), (8, 200, 600, 80), (32, 200, 600, 80), (24, 200, 600, 80)))),
    ]})
    v.append({"name": "v1-batch", "steps": [
        step({"tick": 1000}, msg(kf)),
        step(msg(batch(copy((0, 40, 640, 400), (0, 0, 640, 400)), delta(0, 400, 640, 40, 1, box(640, 40, 7))))),
        step(msg(batch(delta(200, 100, 40, 20, 2, box(40, 20, 8)),
                       delta(300, 100, 40, 20, 3, box(40, 20, 9)),
                       copy((200, 100, 40, 20), (400, 300, 40, 20))))),
    ]})
    v.append({"name": "v1-refusals", "steps": [
        step({"tick": 1000}, msg(kf)),
        step(msg(delta(600, 0, 80, 20, 1, box(80, 20, 10)))),          # out of bounds: refused, shadow kept
        step(msg(copy((0, 0, 100, 100), (600, 0, 100, 100)))),         # copy out of bounds
        step(msg(delta(8, 8, 16, 8, 2, box(16, 8, 11)))),              # fid 2
        step(msg(delta(8, 8, 16, 8, 2, box(16, 8, 12)))),              # fid 2 again: skipped
        # a batch whose second sub-message is not a shadow op: the first sub has already
        # changed the shadow when the batch is refused
        step(msg(batch(delta(80, 80, 40, 40, 3, box(40, 40, 13)), bytes([5, 2])))),
    ]})
    # A stream that does not decode to its size: the firmware inflates and RLE-decodes STRAIGHT
    # INTO the shadow (or into the box), so a refusal leaves the pixels it had already written —
    # it is not a rollback, whatever "the old frame is kept" suggests. Three shapes, each with a
    # different cause: the zlib stream cut short, an RLE that ends before the box is full, and one
    # that runs past it. The step after each shows the shadow carrying on from the partial state.
    # (2026-09-16 review: a differential fuzz of the C against the simulator found the model
    # rolling back where the glasses cannot.)
    bx = pattern(80, 40, 21)
    good = delta(100, 100, 80, 40, 1, bx)
    short_rle = bytes([3, 100 // 4, 100 // 2, 80 // 4, 40 // 2]) + u16(2) + z(rle(nibbles_packed(bx, 80, 40))[:60])
    long_rle = bytes([3, 100 // 4, 100 // 2, 80 // 4, 40 // 2]) + u16(3) + z(rle(nibbles_packed(bx + bx, 80, 80)))
    kf_short = bytes([6]) + z(rle(nibbles_packed(pattern(W, H, 22), W, H))[:4000])
    v.append({"name": "v1-stream", "steps": [
        step({"tick": 1000}, msg(kf)),
        step(msg(good[:len(good) - 12])),                                # the zlib stream cut short
        step(msg(delta(300, 200, 40, 20, 4, box(40, 20, 23)))),          # the shadow carries on
        step(msg(short_rle)),                                            # decodes short of the box
        step(msg(long_rle)),                                             # runs past the box
        step(msg(kf_short)),                                             # a keyframe cut short
        step(msg(keyframe(pattern(W, H, 24)))),                          # and a whole one after it
    ]})
    glyphs = {ch: cache_image(6 + (ch % 5), 12, pattern(6 + (ch % 5), 12, 100 + ch)) for ch in range(32, 128)}
    table_off, pos = 1000, 1000 + 96 * 2
    table, images = bytearray(), []
    for ch in range(32, 128):
        table += u16(pos)
        images.append((pos, glyphs[ch]))
        pos += len(glyphs[ch])
    icon = cache_image(40, 30, pattern(40, 30, 14))
    v.append({"name": "v1-cache", "steps": [
        step({"tick": 1000}, msg(kf), {"lease": "acquire"}),
        step(msg(cache_write((0, icon), (table_off, bytes(table)), *images))),
        step(msg(draw_image(0, 100, 100, 0x0F))),                      # identity ramp
        step(msg(draw_image(0, 150, 100, 0x18))),                      # top 8, source 0 transparent
        step(msg(draw_image(0, 200, 100, 0x2C))),                      # top 12, reversed
        step(msg(draw_image(0, 620, 470, 0x0F))),                      # clipped at the right and bottom
        step(msg(draw_string(table_off, 20, 300, 0x1F, b"Damage 0.45" + bytes([13]) + b"!"))),   # x adjust +2
        step(msg(draw_string(table_off, 20, 320, 0x0F, b"bad\x80"))),  # a byte above 127: nothing drawn
    ]})
    # `HANDOFF.md` §73, the v1 twin of `v2-tablepatch`: a face packed with only the glyphs it draws,
    # gaining more IN PLACE on the upstream contract — a mode-12 offset is a byte offset, so one
    # 2-byte table entry is rewritten on its own, wherever the table starts (here an ODD offset).
    # Every entry the face does not pack names one shared tofu record.
    ptofu = cache_image(7, 12, [15 if (x in (0, 6) or y in (0, 11)) else 0 for y in range(12) for x in range(7)])
    pg = {ch: cache_image(5 + (ch % 7), 12, pattern(5 + (ch % 7), 12, 400 + ch)) for ch in b"ABCD~"}
    ptable = 1001                                                       # odd: an entry is two unaligned bytes
    ppos = ptable + 96 * 2
    poff = {}
    for ch in b"AB":
        poff[ch] = ppos; ppos += len(pg[ch])
    def pentry(ch, off): return (ptable + (ch - 32) * 2, u16(off))
    c_off = ppos; tilde_off = c_off + len(pg[ord("C")])
    v.append({"name": "v1-tablepatch", "steps": [
        step({"tick": 1000}, msg(kf), {"lease": "acquire"}),
        step(msg(cache_write((0, ptofu), (ptable, b"".join(u16(poff.get(ch, 0)) for ch in range(32, 128))),
                             *[(poff[ch], pg[ch]) for ch in b"AB"]))),
        step(msg(draw_string(ptable, 20, 20, 0x0F, b"AB"))),             # the two packed glyphs
        step(msg(draw_string(ptable, 20, 40, 0x0F, b"ABC"))),            # C is not packed: its entry names the tofu, and the tofu is drawn
        step(msg(cache_write((c_off, pg[ord("C")]), pentry(ord("C"), c_off)))),   # ONE message: C's record appended and its 2-byte entry rewritten
        step(msg(draw_string(ptable, 20, 60, 0x0F, b"ABC"))),            # C from its own record; A and B exactly as before
        step(msg(cache_write(pentry(ord("D"), poff[ord("A")])))),        # nothing appended: D's entry names A's record, already in the cache
        step(msg(draw_string(ptable, 20, 80, 0x1F, b"DAD"))),
        step(msg(cache_write((tilde_off, pg[ord("~")]), pentry(ord("~"), tilde_off)))),   # the last code a run may hold (126), its record in the same message
        step(msg(draw_string(ptable, 20, 100, 0x0F, b"A~B"))),
        step(msg(cache_write(pentry(ord("A"), 0), (65530, bytes(8)))),   # a message whose last entry leaves the 64 KiB cache is refused WHOLE (5): its table patch is not applied...
             msg(draw_string(ptable, 20, 120, 0x0F, b"AB"))),            # ...so A still draws its glyph
    ]})
    v.append({"name": "v1-lease", "steps": [
        step({"tick": 1000}, msg(kf), {"lease": "acquire"}),
        step(msg(cache_write((0, icon)))),
        step(msg(draw_image(0, 10, 10, 0x0F))),
        step({"tick": 60000}, {"lease": "acquire"}, msg(draw_image(0, 60, 10, 0x0F))),   # a renewal keeps the cache
        step({"tick": 200000}, msg(draw_image(0, 110, 10, 0x0F))),     # lapsed: refused, cache freed
        step({"lease": "acquire"}, msg(draw_image(0, 160, 10, 0x0F))), # a fresh lease: the cache is gone
    ]})

    # ---- the vector pass (2026-11-12, APK 0.65; the design in the build's scratch notes) ----------
    # The mutation sweep of 2026-11-10 found refusal guards no gate proved: the v1 ops' lengths, the
    # batch's own structure, the v1 cache ops without the lease, modes 10 and 16's sub checks, mode
    # 15's checks before the font, the batch's size limit. Each step below is written from
    # `FIRMWARE.md` §4 ("the v1 modes' order as built") and asks one of them; the C's answers come
    # from the fork's `run_vectors.py --write`. Rules kept: a vector with a no-lease step carries a
    # release and so has no self-test form; a zero record is WRITTEN, never assumed (the glasses' live
    # cache is not zeroed — `v2-badrec`); no step's answer depends on bytes after its message.
    sv_icon2 = cache_image(40, 30, pattern(40, 30, 15))                 # icon's size, other pixels: what a refused write must not leave
    sv_gl = {ch: cache_image(6 + (ch % 5), 12, pattern(6 + (ch % 5), 12, 500 + ch)) for ch in b"AB"}
    t_off = 1000
    sv_pos = t_off + 96 * 2
    sv_goff = {}
    for ch in b"AB":
        sv_goff[ch] = sv_pos; sv_pos += len(sv_gl[ch])
    zero_off = sv_pos                                                   # a record of w 0, written below
    sv_table = b"".join(u16(sv_goff.get(ch, zero_off)) for ch in range(32, 128))   # A and B name glyphs, every other code the zero record
    v1cache = cache_write((0, icon), (t_off, sv_table), *[(sv_goff[ch], sv_gl[ch]) for ch in b"AB"], (zero_off, bytes(4)))
    sub = copy((0, 0, 64, 64), (320, 200, 64, 64))
    sub3 = copy((0, 0, 64, 64), (400, 300, 64, 64))
    cp = copy((0, 0, 100, 100), (200, 200, 100, 100))
    sbox = pattern(120, 40, 6)
    stereo = delta_stereo(100, 108, 300, 120, 40, 1, sbox)
    stereo_sizes = (bytes([0x83, 100 // 4, 300 // 2, 120 // 4, 40 // 2, 108 // 4, 300 // 2, 124 // 4, 40 // 2])
                    + u16(1) + z(rle(nibbles_packed(sbox, 120, 40))))   # the right box 4 px wider
    # The v1 ops' lengths, the batch's own structure, and "checked whole before a byte is written or a
    # pixel drawn" for modes 12 and 14. Lease held throughout: it has a self-test form.
    v.append({"name": "v1-shape", "steps": [
        step({"tick": 1000}, msg(kf), {"lease": "acquire"}, msg(v1cache)),
        # mode 13: exactly 7 bytes after the mode byte
        step(msg(draw_image(0, 100, 100, 0x0F) + b"\x00")),                 # 1  one byte long: 1, nothing drawn
        step(msg(draw_image(0, 100, 100, 0x0F)[:-1])),                      # 2  one byte short: 1
        step(msg(draw_image(0, 100, 100, 0x0F))),                           # 3  whole: lands
        # mode 14: the header, then exactly the declared string; every glyph checked before a pixel
        step(msg(draw_string(t_off, 20, 300, 0x0F, b"AB") + b"A")),         # 4  a byte after the declared string: 1
        step(msg(draw_string(t_off, 20, 300, 0x0F, b"AB")[:-1])),           # 5  a byte short of it: 1
        step(msg(draw_string(t_off, 20, 300, 0x0F, b"AB")[:6])),            # 6  shorter than the header: 1
        step(msg(draw_string(t_off, 20, 300, 0x0F, b"AZ"))),                # 7  Z names the zero record: 5, and A is not drawn
        step(msg(draw_string(t_off, 20, 300, 0x0F, b"AB"))),                # 8  whole: lands
        # mode 9: at least its rects; one size; not empty
        step(msg(cp[:-1])),                                                 # 9  one byte short: 1
        step(msg(bytes([0x89]) + cp[1:])),                                  # 10 the per-lens form with one rect set: 1 on both lenses
        step(msg(cp + b"\x00")),                                            # 11 one byte long: accepted (the check is "at least")
        step(msg(copy((0, 0, 100, 100), (300, 200, 100, 90)))),             # 12 two sizes: 2
        step(msg(copy((0, 0, 0, 10), (300, 200, 0, 10)))),                  # 13 an empty rect: 2
        # mode 3, the per-lens form
        step(msg(stereo[:11])),                                             # 14 both boxes and the fid, no stream: 1
        step(msg(stereo_sizes)),                                            # 15 two box sizes: 2, before the fid is taken
        step(msg(stereo)),                                                  # 16 whole, the same fid: lands (the refusals left the fid ring alone)
        # mode 8: the batch's own structure
        step(msg(bytes([8]))),                                              # 17 no count: 1
        step(msg(bytes([8, 1, 0, 0]))),                                     # 18 a sub-message of length 0: 1
        step(msg(bytes([8, 1]) + u16(len(sub) + 5) + sub)),                 # 19 a length running past the message: 1, the sub not applied
        step(msg(bytes([8, 2]) + u16(len(sub)) + sub)),                     # 20 count 2, one sub: the sub lands, then 1
        step(msg(bytes([8, 1]) + u16(len(sub3)) + sub3 + b"\xEE" * 3)),     # 21 bytes after the last counted sub: not read, the sub lands
        step(msg(bytes([8, 0]))),                                           # 22 an empty batch: accepted
        # mode 12: the whole list is checked before a byte is written
        step(msg(cache_write((0, sv_icon2)) + b"\x00\x00\x00"),             # 23 a sound entry, then 3 bytes of a header: 1 ...
             msg(draw_image(0, 300, 100, 0x0F))),                           #    ... and the sound entry was not written: the first icon draws
        step(msg(cache_write((0, sv_icon2)) + u16(4000) + u16(100) + bytes(4)),   # 24 a sound entry, then data running past the message: 1
             msg(draw_image(0, 360, 100, 0x0F))),                           #    the first icon again
        step(msg(cache_write((0, sv_icon2))), msg(draw_image(0, 420, 100, 0x0F))),   # 25 the entry alone: written, the second icon draws
    ]})
    # The v1 twin of `v2-gates`: every v1 cache op with no lease, the order of its length check against
    # the lease, a draw after a fresh lease (the cache went with the release), and the two modes that
    # draw nothing (10 and 16). Two releases: no self-test form.
    v.append({"name": "v1-gates", "steps": [
        step({"tick": 1000}, msg(kf), {"lease": "acquire"}, msg(v1cache)),
        step(msg(draw_string(t_off, 20, 20, 0x0F, b"AB"))),                 # 1  the lease held: draws
        step({"lease": "release"}, msg(cache_write((0, sv_icon2)))),        # 2  mode 12 with data, no lease: 3
        step(msg(cache_write((0, b"")))),                                   # 3  a list with no data: accepted before the lease is asked
        step(msg(cache_write((0, sv_icon2)) + b"\x00")),                    # 4  its shape (1) before the lease
        step(msg(cache_write((65530, bytes(8))))),                          # 5  the window (5) before the lease
        step(msg(draw_image(0, 10, 10, 0x0F))),                             # 6  mode 13: 3 (v1-lease asks it after a lapse; this is a release)
        step(msg(draw_image(0, 10, 10, 0x0F) + b"\x00")),                   # 7  its length (1) before the lease
        step(msg(draw_string(t_off, 20, 40, 0x0F, b"AB"))),                 # 8  mode 14: 3
        step(msg(draw_string(t_off, 20, 40, 0x0F, b"AB")[:6])),             # 9  its header's length (1) before the lease
        step(msg(draw_string(t_off, 20, 40, 0x0F, b"AB") + b"A")),          # 10 the string's own length is asked after the lease: 3
        step({"lease": "acquire"}, msg(draw_string(t_off, 20, 40, 0x0F, b"AB"))),   # 11 a fresh lease, the cache went with the release: 5
        step(msg(bytes([10]))),                                             # 12 mode 10 with no argument: 1
        step(msg(bytes([10, 2]))),                                          # 13 neither stop nor start: 12
        step(msg(bytes([16, 3]))),                                          # 14 mode 16, an unknown sub: 12
        step(msg(bytes([16, 1]))),                                          # 15 a step with no message: 1 (the lease held, no begin)
        step(msg(bytes([16, 1]) + copy((0, 0, 8, 8), (8, 8, 8, 8)))),       # 16 a step with the lease held and no begin: 7
        step({"lease": "release"}, msg(bytes([16, 1]))),                    # 17 and before the lease is asked: 1
        step(msg(bytes([16, 1]) + copy((0, 0, 8, 8), (8, 8, 8, 8)))),       # 18 a step with no lease: 3
    ]})
    # Mode 15 draws with the firmware's own font: Damage never sends it and no offline model draws it.
    # These are only what it refuses BEFORE the font is read — the header's length (1), the lease (3),
    # the string's own length (1), in §4's order — so they are the same on the PC and on the glasses.
    # NEVER add a well-formed mode 15 with the lease held: the PC's host has no font and refuses it for a
    # reason the glasses do not have. A release inside: no self-test form.
    m15 = lambda text, declared=None: (bytes([15]) + u16(20) + u16(60)
                                       + bytes([0x0F, len(text) if declared is None else declared]) + text)
    v.append({"name": "v1-mode15", "steps": [
        step({"tick": 1000}, msg(kf), {"lease": "acquire"},
             msg(m15(b"AB", declared=5))),                                  # 0  the lease held, 2 bytes for a declared 5: 1
        step({"lease": "release"}, msg(m15(b"AB"))),                        # 1  well-formed, no lease: 3
        step(msg(m15(b"AB")[:5])),                                          # 2  shorter than its header, no lease: 1 before 3
    ]})
    # Mode 8's size limit at its exact edge (`Geometry.MODE8_MAX`, 153,718 B): two ~154 KB messages, the
    # costliest vector in the set (the fork's host reads a message's hex in one pass since 2026-11-12).
    batch_max = 118 + 320 * 480
    bm_ok = bytes([8, 1]) + u16(len(sub)) + sub
    bm_ok += bytes(batch_max - len(bm_ok))                              # the bytes after the counted sub are not read (v1-shape step 21)
    bm_sub2 = copy((0, 0, 64, 64), (100, 300, 64, 64))
    bm_big = bytes([8, 1]) + u16(len(bm_sub2)) + bm_sub2
    bm_big += bytes(batch_max + 1 - len(bm_big))
    v.append({"name": "v1-batchmax", "steps": [
        step({"tick": 1000}, msg(kf)),
        step(msg(bm_ok)),                                                   # 1  exactly the limit: accepted, its sub lands
        step(msg(bm_big)),                                                  # 2  one byte more: 1, its sub does not land
    ]})
    for vec in v:
        vec["contract"] = 1
        vec["start"] = "zero"
    return v + vectors_v2(kf)

def vectors_v2(kf):
    """The v2 set (`FIRMWARE.md` §4): every op, its per-lens form, a refusal per reason."""
    v = []
    # The lease and the flags come BEFORE the keyframe, as a session does it: a fresh acquire is a
    # release point, so arming after the keyframe left the panel stale and the NEXT present went
    # whole whatever hint it carried — which is why `v2-hint` took the partial path on none of its
    # steps (2026-09-15, the third review).
    arm = [{"tick": 1000}, {"lease": "acquire"}, flags(DRAW2), msg(kf)]

    # a cache: two images, a 224-entry font, a v1 record for the v1 window checks
    c = Cache2()
    icon = c.add(image2(40, 30, pattern(40, 30, 21)))
    tall = c.add(image2(24, 100, pattern(24, 100, 22)))
    glyphs = {ch: cache_image(5 + (ch % 7), 14, pattern(5 + (ch % 7), 14, 200 + ch)) for ch in range(32, 256)}
    table4 = c.reserve(224 * 2)
    goff = {ch: c.add(glyphs[ch]) for ch in range(32, 256)}
    c.put(table4, b"".join(u16(goff[ch]) for ch in range(32, 256)))
    bad_table4 = c.reserve(224 * 2)                      # every entry points at off4 0, written below as a zero record
    c.put(bad_table4, bytes(224 * 2))                    # written, not assumed: on glass the cache holds what was there
    c.put(0, bytes(8))                                   # off4 0 = a record of w 0: every bad entry is refused (5)
    writes = [msg(m) for m in c.messages()]

    v.append({"name": "v2-perlens", "steps": [
        step(*arm, *writes),
        step(msg(draw2(icon, 100, 100, 0x0F))),                                   # one x
        step(msg(draw2_pair(icon, 200, 216, 100, 0x0F))),                         # two x's: L at 200, R at 216
        step(msg(draw2_pair(icon, -8, 8, 200, 0x1F))),                            # a negative x on the left lens, transparent
        step(msg(draw2(tall, 300, -50, 0x0F))),                                   # a negative y
        step(msg(string2(table4, 20, 300, 0x0F, b"Damage 2"))),
        step(msg(string2_pair(table4, 20, 36, 340, 0x1F, b"Damage 2 \xe9\xff" + bytes([21]) + b"!"))),   # Latin-1, an adjust of +10
        step(msg(string2_pair(table4, -12, -4, 380, 0x0F, b"A"))),
    ]})

    big = Cache2(start=61440)                                      # the records straddle the v1 window's end
    mid = big.add(image2(300, 300, runs_pattern(300, 300, 31)))
    huge = big.add(image2(640, 600, runs_pattern(640, 600, 32)))
    assert len(big.buf) > 65536, len(big.buf)                        # the 160 KiB cache is what makes it fit
    v.append({"name": "v2-image16", "steps": [
        step(*arm, cachesize(160), *[msg(m) for m in big.messages()]),
        step(msg(draw2(mid, 100, 50, 0x0F))),
        step(msg(draw2(mid, 500, 300, 0x0F))),                                     # clipped right and bottom
        step(msg(draw2(huge, 0, -100, 0x0F))),                                     # a 640x600 record scrolled up 100 rows
        step(msg(draw2(huge, -300, -200, 0x2F))),                                  # clipped on two sides, inverse ramp
        step(msg(draw2(mid, 700, 0, 0x0F))),                                       # wholly off the panel: accepted, draws nothing
    ]})

    v.append({"name": "v2-clip", "steps": [
        step(*arm, *writes),
        step(msg(batch(clip(rect(50, 50, 100, 60)), draw2(icon, 40, 40, 0x0F), fill(rect(0, 0, 640, 480), 3),
                       string2(table4, 30, 90, 0x0F, b"clipped")))),
        step(msg(batch(fill(rect(0, 200, 640, 20), 9)))),                          # the clip died with its batch
        step(msg(clip(rect(0, 0, 64, 64)))),                                       # outside a batch: refused (10)
        step(msg(batch(clip_pair(rect(0, 300, 200, 100), rect(400, 300, 200, 100)), fill(rect(0, 0, 640, 480), 12)))),
        step(msg(batch(clip(rect(600, 0, 41, 10)), fill(rect(0, 0, 8, 8), 1)))),    # a clip past the panel: refused (2), the batch with it
        step(msg(batch(clip(rect(100, 100, 50, 50)), clip(rect(120, 120, 50, 50)), fill(rect(0, 0, 640, 480), 15)))),   # the later clip wins
    ]})

    v.append({"name": "v2-fill", "steps": [
        step(*arm),
        step(msg(fill(rect(1, 3, 333, 77), 15))),                                  # odd edges: the nibble path
        step(msg(fill_pair(rect(0, 200, 300, 40), rect(16, 200, 300, 40), 7))),
        step(msg(fill(rect(636, 476, 4, 4), 0))),                                  # the last cell
        step(msg(fill(rect(0, 0, 8, 8), 16))),                                     # level 16: refused (12)
        step(msg(fill(rect(600, 0, 41, 10), 5))),                                  # past the panel: refused (2)
        step(msg(fill(rect(0, 0, 0, 10), 5))),                                     # empty: refused (2)
        step(msg(batch(fill(rect(0, 400, 640, 80), 4), fill(rect(0, 0, 640, 480), 2)))),
    ]})

    dim = [i // 2 for i in range(16)]
    inv = [15 - i for i in range(16)]
    bright = [min(15, i + 4) for i in range(16)]
    v.append({"name": "v2-lut", "steps": [
        step(*arm),
        step(msg(lut(rect(0, 0, 640, 480), dim))),
        step(msg(lut(rect(100, 100, 201, 101), inv))),
        step(msg(lut_pair(rect(0, 300, 320, 100), rect(320, 300, 320, 100), bright))),
        step(msg(lut(rect(0, 470, 640, 20), inv))),                                # past the bottom: refused (2)
        step(msg(batch(clip(rect(50, 50, 100, 100)), lut(rect(0, 0, 640, 480), inv)))),   # under a clip
    ]})

    v.append({"name": "v2-saveunder", "steps": [
        step(*arm),
        step(msg(capture(0, rect(100, 100, 201, 55)))),                            # capture slot 0 (odd width)
        step(msg(fill(rect(0, 0, 640, 480), 9))),
        step(msg(restore(0))),                                                     # the shadow's rect comes back
        step(msg(capture_pair(1, rect(0, 300, 320, 100), rect(320, 300, 320, 100)))),
        step(msg(fill(rect(0, 280, 640, 140), 3))),
        step(msg(batch(restore(1), fill(rect(0, 0, 8, 8), 0)))),
        step(msg(free_slot(1))),
        step(msg(restore(1))),                                                     # empty: refused (7)
        step(msg(restore(4))),                                                     # no such slot: refused (7)
        step(msg(capture(2, rect(0, 0, 640, 160)))),                               # 51,200 B: over the 49,152 B pool: refused (7)
        step(msg(capture(2, rect(0, 0, 640, 120)))),                               # 38,400 B with slot 0's 5,555 = 43,955: fits
        step(msg(capture(0, rect(0, 0, 640, 40)))),                                # replacing slot 0: 38,400 + 12,800 = 51,200: refused (7)
        step(msg(capture(0, rect(0, 0, 640, 17)))),                                # replacing slot 0: 38,400 + 5,440 = 43,840 fits (49,395 if the old bytes counted)
        step(msg(capture(3, rect(0, 0, 640, 2)))),                                 # 640 B more: 44,480, fits
        step(msg(capture(3, rect(0, 0, 640, 16)))),                                # replacing slot 3: 43,840 + 5,120 = 48,960, fits
        step(msg(capture(1, rect(0, 0, 640, 1)))),                                 # 320 B more: 49,280, refused (7)
        step(msg(bytes([23, 3, 0]))),                                              # sub 3: refused (12)
        step(msg(free_slot(1))),                                                   # an empty slot's free: fine
    ]})

    v.append({"name": "v2-font224", "steps": [
        step(*arm, *writes),
        step(msg(string2(table4, 10, 10, 0x0F, bytes(range(32, 128))))),           # the ASCII half, one line
        step(msg(string2(table4, 10, 40, 0x0F, bytes(range(128, 256))))),          # the Latin-1 half
        step(msg(string2(table4, 10, 70, 0x0F, b"A" + bytes([1]) + b"B" + bytes([31]) + b"C"))),   # adjusts -10 and +20
        step(msg(string2(table4, 10, 100, 0x0F, b"A\x00B"))),                     # a 0 byte: refused (6)
        step(msg(string2(bad_table4, 10, 130, 0x0F, b"A"))),                       # an entry at a zero record: refused (5)
        step(msg(string2(0xFFF0, 10, 160, 0x0F, b"A"))),                           # a table past the cache: refused (5)
        step(msg(string2(table4, 10, 190, 0x0F, b""))),                            # an empty string: nothing drawn, accepted
    ]})

    # `HANDOFF.md` §73: a face packed with only the glyphs it draws, gaining more IN PLACE — a new
    # record appended at the cache's end and the table's entry rewritten where it is, in ONE message
    # (the phone's atlas does exactly this since §73; before it, every production cache write was a
    # single entry at a fresh offset). Every entry the face does not pack names one shared tofu record.
    s = Cache2()
    tofu = s.add(cache_image(7, 14, [15 if (x in (0, 6) or y in (0, 13)) else 0 for y in range(14) for x in range(7)]))
    sg = {ch: cache_image(5 + (ch % 7), 14, pattern(5 + (ch % 7), 14, 300 + ch)) for ch in b"ABCD\xff"}
    stable4 = s.reserve(224 * 2)
    soff = {ch: s.add(sg[ch]) for ch in b"AB"}
    s.put(stable4, b"".join(u16(soff.get(ch, tofu)) for ch in range(32, 256)))
    swrites = [msg(m) for m in s.messages()]
    def entry_unit(ch, value4, other4):
        """The 4-byte unit of the table that holds `ch`'s entry — an offset is in 4-byte units and an
        entry is two bytes, so the unit's OTHER entry rides along (`other4`: what it already holds)."""
        i = ch - 32
        lo, hi = (value4, other4) if i % 2 == 0 else (other4, value4)
        return (stable4 + i // 2, u16(lo) + u16(hi))
    def padded(rec): return rec + bytes(-len(rec) % 4)
    c_off4 = (len(s.buf) + 3) // 4
    ff_off4 = c_off4 + len(padded(sg[ord("C")])) // 4
    v.append({"name": "v2-tablepatch", "steps": [
        step(*arm, *swrites, msg(fill(rect(0, 0, 640, 480), 2))),
        step(msg(string2(stable4, 10, 10, 0x0F, b"AB"))),                          # the two packed glyphs
        step(msg(string2(stable4, 10, 40, 0x0F, b"ABC"))),                         # C is not packed: its entry names the tofu, and the tofu is drawn (accepted — the phone never sends an unpacked code)
        step(msg(cache_write2((c_off4, padded(sg[ord("C")])), entry_unit(ord("C"), c_off4, soff[ord("B")])))),   # ONE message: C's record appended, and the unit holding B's and C's entries rewritten (C is the odd one)
        step(msg(string2(stable4, 10, 70, 0x0F, b"ABC"))),                         # C from its own record; A and B exactly as before
        step(msg(string2_pair(stable4, 20, 36, 100, 0x1F, b"CAB"))),               # and per lens
        step(msg(cache_write2(entry_unit(ord("D"), soff[ord("A")], tofu)))),       # nothing appended: D's entry (the even one; E's stays the tofu) names A's record, already in the cache
        step(msg(string2(stable4, 10, 130, 0x0F, b"DAD"))),
        step(msg(cache_write2((ff_off4, padded(sg[0xff])), entry_unit(0xff, ff_off4, tofu)))),   # the table's LAST entry (code 255), its record in the same message
        step(msg(string2(stable4, 10, 160, 0x0F, b"A\xffB"))),
        step(msg(cache_write2(entry_unit(ord("A"), tofu, tofu), (0xFFFF, bytes(8)))),             # a message whose last entry leaves the cache is refused WHOLE (5): its table patch is not applied...
             msg(string2(stable4, 10, 190, 0x0F, b"AB"))),                         # ...so A still draws its glyph
    ]})

    far = Cache2(start=80000)
    faroff = far.add(image2(40, 30, pattern(40, 30, 41)))
    v1rec = cache_image(20, 20, pattern(20, 20, 42))
    v.append({"name": "v2-cachesize", "steps": [
        step({"tick": 1000}, msg(kf), cachesize(128)),                             # no lease: status 3, nothing set
        step({"lease": "acquire"}, flags(DRAW2), cachesize(0)),                    # zero: status 5
        step(cachesize(257)),                                                      # over the budget on every build: status 5 (161 moved to v3-cache256, C1 decision A.1)
        step(cachesize(128)),                                                      # ok: status 0
        step(*[msg(m) for m in far.messages()]),                                   # a write at 80,000: inside the 128 KiB
        step(msg(draw2(faroff, 10, 10, 0x0F))),
        step(cachesize(64)),                                                       # allocated already: status 4
        step(msg(cache_write((65500, v1rec)))),                                    # a v1 write ending past the v1 window: refused (5)
        step(msg(cache_write((100, v1rec))), msg(draw_image(100, 60, 10, 0x0F))),  # the v1 window works as before
        step(msg(cache_write2((65500 // 4, v1rec))), msg(draw_image(65500, 10, 200, 0x0F))),   # a record at byte 65,500, written by mode 19 inside the 128 KiB: the v1 draw is bounded by the first 64 KiB, so it is refused (5)
        step({"lease": "release"}, {"lease": "acquire"}, flags(DRAW2), *[msg(m) for m in far.messages()]),   # a fresh lease: 64 KiB again, refused (5)
    ]})

    v.append({"name": "v2-refusals", "steps": [
        step(*arm, *writes),
        step(msg(bytes([17, 0, 0]))),                                              # short: 1
        step(msg(fill(rect(632, 0, 16, 16), 1))),                                  # bounds: 2
        step(msg(draw2(0xFFFF, 0, 0, 0x0F))),                                      # a record past the cache: 5
        step(msg(string2(table4, 0, 0, 0x0F, b"\x00"))),                          # code: 6
        step(msg(restore(2))),                                                     # scratch: 7
        step(msg(batch(fill(rect(0, 0, 8, 8), 1), cache_write2((0, b"\x00" * 4))))),   # a cache write in a batch: 8, the fill already applied
        step(msg(bytes([120, 0, 0, 0]))),                                          # an unknown mode (one no build plans; 25 is C1's, decision A.1): 8, then the stock BMP path
        step(msg(hint(0, 10))),                                                    # outside a batch: 10
        step(msg(bytes([23, 5, 0]))),                                              # value: 12
        step(msg(bytes([3, 0, 0, 4, 4, 9, 0, 0x78, 0x9c, 0, 0, 0, 0]))),           # a mode-3 whose stream does not decode: 13
        step(msg(copy((0, 0, 100, 100), (600, 0, 100, 100)))),                     # v1: a copy out of bounds: mode 9 reason 2
        step(msg(cache_write((0, b"\x01\x02")) + b"\x00")),                     # v1: a truncated mode-12 entry: 1
        step(msg(batch(fill(rect(0, 0, 640, 480), 6), bytes([5, 2])))),            # a batch with a sound sub-message: 8
        step(msg(batch(bytes([17, 0, 0])))),                                       # a batch whose sub is short: the sub's 1
        step(msg(fill(rect(0, 0, 8, 8), 2))),                                      # accepted: the record stays the last refusal
    ]})

    v.append({"name": "v2-flags", "steps": [
        step({"tick": 1000}, msg(kf), flags(DRAW2)),                               # no lease: status 3, nothing armed
        step(msg(fill(rect(0, 0, 100, 100), 15))),                                 # no lease: 3
        step({"lease": "acquire"}, msg(fill(rect(0, 0, 100, 100), 15))),           # DRAW2 unarmed: 9
        step(flags(DRAW2), msg(fill(rect(0, 0, 100, 100), 15))),                   # armed: draws
        step(flags(0), msg(fill(rect(0, 200, 100, 100), 15))),                     # disarmed: 9
        step(flags(DRAW2 | 0x8000), msg(fill(rect(0, 200, 100, 100), 15))),        # with PROBE: draws
        step({"lease": "release"}, msg(fill(rect(0, 300, 100, 100), 15))),         # released: the flags cleared, no lease: 3
        step({"lease": "acquire"}, msg(fill(rect(0, 300, 100, 100), 15))),         # a fresh lease: still unarmed: 9
    ]})

    # `"panel": true` (`FIRMWARE.md` §9): a hint changes what the LENS SHOWS and nothing else, so
    # without the panel CRC every claim below was unobservable — narrowing the hint of step 1 left
    # every expectation byte for byte identical (2026-09-15, the third review).
    v.append({"name": "v2-hint", "panel": True, "steps": [
        step(*arm),
        step(msg(batch(hint(100, 139), fill(rect(0, 100, 640, 40), 8)))),          # the rows the fill touched
        step(msg(batch(fill(rect(0, 0, 640, 480), 2), hint(0, 479)))),             # a whole-panel hint (the order in the batch is free)
        step(msg(batch(hint(200, 100), fill(rect(0, 0, 8, 8), 1)))),               # y0 > y1: refused (2)
        step(msg(batch(hint(0, 480), fill(rect(0, 0, 8, 8), 1)))),                 # y1 past the panel: refused (2)
        # the two refusals above changed the shadow and presented nothing, so the panel is stale:
        # one whole frame first, or "a later hint wins" would be proven against a full refresh
        step(msg(batch(fill(rect(0, 0, 640, 480), 3)))),                           # no hint: the panel is whole again
        step(msg(batch(hint(10, 20), hint(30, 40), fill(rect(0, 0, 640, 480), 5)))),   # the later hint wins: rows 30..40 only
    ]})
    # the Phase 2 review (2026-09-15): the check orders, the per-lens pair rule, and behaviours §4 states
    # that no vector pinned — `v2-edges` keeps a self-test form (no release, no control op mid-run)
    edge = Cache2()
    dot = edge.add(image2(2, 1, [1, 0]))                                          # source 1, then source 0
    w641 = edge.add(u16(641) + u16(1) + rle([5] * 641))                            # a record one column too wide
    h2049 = edge.add(u16(1) + u16(2049) + rle([5] * 2049))                         # and one row too tall
    unwritten = edge.reserve(8)                                                   # a record the refused write below never fills
    edge.put(unwritten, bytes(8))                                                 # written as zeros: refused (5) whatever was there before
    inv = [15 - i for i in range(16)]
    v.append({"name": "v2-edges", "steps": [
        step(*arm, *[msg(m) for m in edge.messages()]),
        step(msg(fill(rect(0, 0, 640, 480), 15)), msg(draw2(dot, 10, 10, 0x14))),     # transparency tests the SOURCE: 1 lands as 1*4/15 = 0, 0 is skipped
        step(msg(draw2(w641, 0, 0, 0x0F))),                                       # w 641: refused (5)
        step(msg(draw2(h2049, 0, 0, 0x0F))),                                      # h 2049: refused (5)
        step(msg(cache_write2((unwritten, image2(2, 2, [7, 7, 7, 7])), (0xFFFF, bytes(8)))),   # the second entry past the cache: refused (5) whole
             msg(draw2(unwritten, 20, 10, 0x0F))),                                # so the first was never written: refused (5)
        step(msg(fill_pair(rect(0, 0, 10, 10), rect(635, 0, 10, 10), 7))),        # the right rect past the panel: refused (2) on BOTH lenses
        step(msg(fill_pair(rect(0, 0, 10, 10), rect(0, 0, 20, 10), 7))),          # two sizes: refused (2) on both
        step(msg(batch(clip_pair(rect(0, 0, 100, 100), rect(600, 0, 100, 100)), fill(rect(0, 0, 640, 480), 3)))),   # a clip pair past the panel: refused (2)
        step(msg(lut_pair(rect(0, 0, 10, 10), rect(0, 0, 11, 10), inv))),         # two sizes: refused (2)
        step(msg(capture_pair(0, rect(0, 0, 512, 192), rect(8, 0, 512, 192)))),  # exactly the 49,152 B pool: taken
        step(msg(capture(1, rect(0, 0, 1, 1)))),                                  # one byte more: refused (7)
        step(msg(capture(0, rect(0, 0, 640, 480))), msg(fill(rect(0, 0, 640, 480), 1)), msg(restore(0))),   # a refused capture into a used slot keeps it
        step(msg(fill(rect(0, 0, 640, 480), 2)), msg(batch(clip(rect(0, 0, 10, 10)), restore(0)))),   # a restore ignores the clip
        step(msg(batch(clip(rect(0, 0, 10, 10)), copy((0, 0, 100, 100), (200, 200, 100, 100))))),     # and so does a v1 copy
        step(msg(clip(rect(0, 0, 64, 64)) + b"\x00")),                          # a clip the wrong length at the top level: length (1) before batch (10)
        step(msg(batch(bytes([0x98]) + u16(0) + u16(479), fill(rect(8, 0, 8, 8), 6)))),   # the high bit on a mode with no per-lens form: ignored (inside both captured rects, so the restore below shows on both lenses)
        step(msg(bytes([0x97, 1, 0]))),                                           # a restore under the high bit: ignored, restores
        step(msg(bytes([0x93]) + u16(unwritten) + u16(5) + image2(2, 1, [3, 3])), msg(draw2(unwritten, 30, 30, 0x0F))),   # 0x93: a mode-19 write, drawn
    ]})
    far2 = Cache2(start=80000)
    far2off = far2.add(image2(8, 8, [9] * 64))
    v.append({"name": "v2-lifecycle", "steps": [
        step({"tick": 1000}, msg(kf), msg(bytes([16]))),                          # a mode-16 message with no sub-op: refused (1), recorded
        step({"lease": "acquire"}, cachesize(63)),                                # below 64 KiB: status 5
        step(cachesize(64)),                                                      # 64 KiB: status 0
        step(msg(fill(rect(600, 0, 41, 10), 5))),                                 # past the panel, DRAW2 unarmed: DRAW2 (9) before bounds (2)
        step(*[msg(m) for m in far2.messages()]),                                 # a write past the cache, DRAW2 unarmed: 9 before record (5)
        step({"lease": "release"}, msg(cache_write2((4, bytes(4))))),              # no lease: 3
        step({"lease": "acquire"}, msg(bytes([19]))),                             # an empty list, DRAW2 unarmed: 9
        step(flags(0x0002)),                                                      # CACHE_KEEP armed: status 0
        step(cachesize(128)),                                                     # 128 KiB asked: status 0
        step({"lease": "release"}, {"lease": "acquire"}, flags(DRAW2),
             *[msg(m) for m in far2.messages()]),                                 # CACHE_KEEP latched, no cache up: the 128 KiB asked went with the release — 64 KiB, refused (5)
        step(msg(capture(0, rect(0, 0, 100, 100))), {"lease": "release"}, {"lease": "acquire"}, flags(DRAW2), msg(restore(0))),   # the release freed the slot: 7
        step(msg(capture(1, rect(0, 0, 100, 100))), msg(bytes([11])), {"lease": "acquire"}, flags(DRAW2), msg(restore(1))),     # so does mode 11
        step(msg(fill(rect(0, 0, 8, 8), 16)), msg(bytes([7, 0]))),                # a refusal, then mode 7 sub 0 clears the record
    ]})
    # ---- 2026-09-16 review: the two gates §4 opens with, on every op that has them -----------
    # A mutation sweep over the fork's C found the lease check (3) and the DRAW2 check (9) DEAD
    # for six of the eight v2 modes: only 19 and 21 were pinned, so a build that dropped either
    # for mode 17 — the image draw, the most-used v2 op — would have shipped with every gate
    # green. §4's first sentence is "needs the lease, needs flag bit 2 DRAW2 armed", and the
    # ORDER is part of the contract (3 before 9, both after length), so each op is asked twice.
    # Modes 20 and 24 are batch-only, so theirs are asked inside a batch; mode 24's length check
    # comes before the batch check, which is why it is sent well-formed.
    def no_lease_then_unarmed(m, label):
        return [step({"lease": "release"}, msg(m)),        # no lease: 3, whatever the flags were
                step({"lease": "acquire"}, msg(m))]        # lease back, DRAW2 not re-armed: 9
    lease_steps = [step({"tick": 1000}, {"lease": "acquire"}, flags(DRAW2), msg(kf)),
                   step(*[msg(m) for m in c.messages()])]
    for m, label in ((draw2(icon, 10, 10, 0x0F), "17 image draw"),
                     (string2(table4, 10, 40, 0x0F, b"ok"), "18 string draw"),
                     (cache_write2((4, bytes(4))), "19 cache write"),
                     (batch(clip(rect(0, 0, 100, 100)), fill(rect(0, 0, 8, 8), 5)), "20 clip in a batch"),
                     (fill(rect(0, 0, 8, 8), 5), "21 fill"),
                     (lut(rect(0, 0, 8, 8), list(range(16))), "22 LUT"),
                     (capture(0, rect(0, 0, 8, 8)), "23 save-under capture"),
                     (batch(hint(0, 9), fill(rect(0, 0, 8, 8), 5)), "24 present hint in a batch")):
        lease_steps += no_lease_then_unarmed(m, label)
    v.append({"name": "v2-gates", "steps": lease_steps})
    # ---- the second Phase 2 review (2026-09-15) --------------------------------------------
    # What the LENS shows, not just the shadow: a partial refresh (mode 24) adds its own rows and
    # leaves the rest of the panel as it was, so a hint that misses a row the batch changed is a
    # stale row on glass. `"panel": true` makes every step's expectation carry the panel's CRC too
    # (`FIRMWARE.md` §9), so the C and the simulator are compared on it. No release and no overlay
    # here: both would put content on the panel that neither side models byte for byte.
    pc = Cache2()
    pic = pc.add(image2(40, 30, pattern(40, 30, 61)))
    pglyphs = {ch: cache_image(5 + (ch % 7), 14, pattern(5 + (ch % 7), 14, 300 + ch)) for ch in range(32, 256)}
    ptable = pc.reserve(224 * 2)
    pgoff = {ch: pc.add(pglyphs[ch]) for ch in range(32, 256)}
    pc.put(ptable, b"".join(u16(pgoff[ch]) for ch in range(32, 256)))
    bad_draw = draw2(0xFFFF, 0, 0, 0x0F)                                           # a record past any cache: refused (5)
    v.append({"name": "v2-panel", "panel": True, "steps": [
        step(*arm, *[msg(m) for m in pc.messages()]),                              # the keyframe's full refresh: panel = shadow
        step(msg(batch(hint(100, 139), fill(rect(0, 100, 640, 40), 8)))),          # the hint covers the fill: panel = shadow
        step(msg(batch(hint(100, 109), fill(rect(0, 100, 640, 10), 5), fill(rect(0, 300, 640, 10), 9)))),   # a SHORT hint: rows 300..309 change in the shadow and not on the panel
        step(msg(batch(fill(rect(0, 420, 640, 20), 6)))),                          # no hint: the full refresh brings the panel back
        step(msg(batch(fill(rect(0, 100, 640, 10), 2), bad_draw)),                 # refused part-way: changed, presented nothing
             msg(batch(hint(200, 209), fill(rect(0, 200, 640, 10), 3)))),          # so this frame goes whole, not its rows
        step(msg(batch(hint(479, 479), fill(rect(0, 479, 640, 1), 15)))),          # the last row, inclusive
        step(msg(batch(hint(0, 0), fill(rect(0, 0, 640, 1), 1)))),                 # the first row
        step(msg(batch(hint(0, 479), fill_pair(rect(0, 60, 320, 40), rect(320, 60, 320, 40), 11),
                       draw2_pair(pic, 100, 116, 200, 0x1F),
                       string2_pair(ptable, 40, 56, 260, 0x0F, b"Panel" + bytes([13]) + b"2"),
                       delta_stereo(96, 104, 340, 120, 40, 1, pattern(120, 40, 62))))),   # a phone-shaped flush: fills, per-lens draws, a stereo delta, one hint
        step(msg(batch(delta_stereo(96, 104, 340, 120, 40, 1, pattern(120, 40, 63)),      # fid 1 again: skipped, the batch goes on
                       fill(rect(0, 460, 640, 10), 4), hint(340, 469)))),
        step(msg(batch(hint(100, 109), capture(0, rect(0, 100, 640, 10)), fill(rect(0, 100, 640, 10), 13)))),   # a capture presents nothing of its own
        step(msg(batch(hint(100, 109), restore(0)))),                              # the restore's rows are the hinted ones
        # ...and the third stale condition, which nothing compared until now (2026-09-16 review):
        # the stock compositor repaints, so the panel is no longer the previous Damage frame and
        # the next hinted flush must go WHOLE. `stockRepaint` had no caller on the Kotlin side at
        # all, so the C and the model had never been compared here.
        # while the lease is held the copy hook preserves the direct frame, so this changes nothing
        step(stock()),
        step(msg(batch(hint(300, 319), fill(rect(0, 300, 640, 20), 9)))),          # still the rows path
        # ...but once the lease is gone the stock compositor's content reaches the framebuffer and
        # the panel is no longer the previous Damage frame: the next hinted flush must go WHOLE
        step({"lease": "release"}, stock()),
        step({"lease": "acquire"}, flags(DRAW2),
             msg(batch(hint(340, 359), fill(rect(0, 340, 640, 20), 10)))),         # the hint is ignored: a full refresh
        step(msg(batch(hint(380, 399), fill(rect(0, 380, 640, 20), 11)))),         # and the panel is whole again: the rows path
    ]})

    # Records and font tables ABOVE the v1 window in a 160 KiB cache — what the phone's own atlas
    # does with nine faces. A build that bounded v2 records by the first 64 KiB, as the v1 modes
    # are, would refuse every one of these while the model drew them.
    hi = Cache2(start=150000)
    hipic = hi.add(image2(40, 30, pattern(40, 30, 71)))
    higlyphs = {ch: cache_image(4 + (ch % 5), 12, pattern(4 + (ch % 5), 12, 400 + ch)) for ch in range(32, 256)}
    hitable = hi.reserve(224 * 2)
    higoff = {ch: hi.add(higlyphs[ch]) for ch in range(32, 256)}
    hi.put(hitable, b"".join(u16(higoff[ch]) for ch in range(32, 256)))
    # A TALL record for the page-turn step: 300 x 900 in 8-row bands, so it is a handful of RLE
    # runs and the scroll offset is visible in the bands the clip shows (2026-09-15, the third
    # review: the step used the 40x30 icon at y = -20 under a clip starting at row 40, so the two
    # never met and it drew nothing)
    hitall = hi.add(image2(300, 900, [((y // 8) % 15) + 1 for y in range(900) for _ in range(300)]))
    assert len(hi.buf) < 160 * 1024, len(hi.buf)
    edge_end = Cache2(start=163840 - 12)                                           # a record ending exactly at the cache's end
    last = edge_end.add(image2(8, 8, [9] * 64))
    v.append({"name": "v2-reach", "steps": [
        step(*arm, cachesize(160), *[msg(m) for m in hi.messages()]),
        step(msg(draw2(hipic, 10, 10, 0x0F))),                                     # a record above 64 KiB draws
        step(msg(string2(hitable, 10, 60, 0x0F, bytes(range(32, 128))))),          # a table above 64 KiB, the ASCII half
        step(msg(string2_pair(hitable, 10, 26, 90, 0x1F, bytes(range(160, 256))))), # and the Latin-1 half, per lens
        step(*[msg(m) for m in edge_end.messages()], msg(draw2(last, 20, 300, 0x0F))),   # a record ending exactly at 160 KiB
        step(msg(cache_write2((163840 // 4 - 1, bytes(8))))),                      # an entry running one byte past the end: refused (5)
        step(msg(batch(clip_pair(rect(0, 100, 60, 40), rect(8, 100, 60, 40)),
                       draw2_pair(hipic, -12, -4, 90, 0x1F),
                       string2_pair(hitable, -3, 5, 110, 0x0F, b"Ag")))),          # a clip and negative per-lens x together
        step(msg(batch(clip(rect(0, 40, 640, 400)), draw2(hitall, 0, -60, 0x0F)))),   # a TALL record scrolled up under a clip (Reader's page turn):
                                                                                      # rows 60..459 of it land in the clip, the 60 above it are dropped
    ]})

    # Check orders and edges one message at a time: what the phone never sends, but a defect would.
    v.append({"name": "v2-order", "steps": [
        step(*arm, *writes),
        step(msg(fill(rect(600, 0, 41, 10), 16))),                                 # a bad rect AND a bad level: bounds (2) first
        step(msg(bytes([18]) + u16(0) + s16(0) + s16(0) + bytes([0x0F, 2]) + b"A")),   # mode 18 one byte short: length (1)
        step(msg(bytes([23, 3, 7]))),                                              # sub 3 with slot 7: the sub (12) before the slot (7)
        step(msg(capture(5, rect(0, 0, 0, 0)))),                                   # slot 5 with an empty rect: the slot (7) before the rect (2)
        step(msg(capture(0, rect(1, 3, 333, 77))), msg(fill(rect(0, 0, 640, 480), 9)), msg(restore(0))),   # an odd left edge through the save-under path
        step(msg(lut(rect(1, 1, 333, 77), inv))),                                  # an odd left edge through the LUT
        step(msg(batch(clip(rect(0, 0, 10, 10)), draw_image(0, 100, 100, 0x0F), draw_string(0, 100, 130, 0x0F, b"v1")))),   # the v1 draws ignore the clip
        step(msg(bytes([19]))),                                                    # an empty list with DRAW2 armed: accepted, writes nothing
        step(msg(cache_write2((0xFFFF, b"")))),                                    # an empty entry past the cache: refused (5)
        step(msg(bytes([3, 0, 0, 4, 4]))),                                         # a mode-3 message with no fid and no stream: length (1)
        step(msg(bytes([6]))),                                                     # a mode-6 message with no stream: length (1), before the fid ring
        step(msg(delta(8, 8, 16, 8, 9, pattern(16, 8, 81)))),                      # fid 9 after them: not a skip if the ring stayed clean
    ]})
    # records whose RLE does not decode to their size: the draw is refused (5) and nothing of the
    # record reaches the shadow. The zero-length run is the one that must also TERMINATE — it
    # advances the stream without filling a pixel, so the validation ends when the bytes run out.
    # Every record here is written PADDED to its 4-byte boundary with explicit zeros. A v2 record has no
    # length field — the decoder reads tokens until the pixel count is met — so a record that is short
    # reads on into the bytes after it. The host and the simulator start from a zeroed cache, but the
    # glasses' live cache holds the shell's atlas at these offsets: on glass (2026-09-16, the first
    # self-test of Phase 2, `HANDOFF.md` §65) `short` read the atlas's bytes and DREW where both models
    # refused. The vector's claim must not depend on what a cache held before it.
    pad4 = lambda b: b + bytes((-len(b)) % 4)
    bad = Cache2()
    over = bad.add(pad4(u16(4) + u16(1) + bytes([0x35, 0x25])))                    # 3 + 2 pixels for a 4-pixel record
    short = bad.add(pad4(u16(8) + u16(1) + bytes([0x35])))                         # 3 pixels for an 8-pixel record
    zero = bad.add(pad4(u16(4) + u16(1) + bytes([0x05, 0x00, 0x00, 0x00]) + bytes([0x35])))   # a zero-length 16-bit run, then 3
    # A valid glyph and a table in the SAME cache, so the last step measures what it claims: a draw
    # after three refused records still lands. (Until 2026-09-16 it drew through `table4`, which this
    # cache never wrote, and was refused with reason 5 under a comment saying the opposite — §64.5.)
    glyph = bad.add(pad4(cache_image(4, 14, pattern(4, 14, 23))))
    tbl = bad.reserve(224 * 2)
    bad.put(tbl, b"".join(u16(glyph) for _ in range(224)))
    v.append({"name": "v2-badrec", "steps": [
        step(*arm, *[msg(m) for m in bad.messages()], msg(fill(rect(0, 0, 640, 480), 4))),
        step(msg(draw2(over, 10, 10, 0x0F))),                                      # more pixels than the record holds: 5
        step(msg(draw2(short, 10, 20, 0x0F))),                                     # fewer: the stream ends first: 5
        step(msg(draw2(zero, 10, 30, 0x0F))),                                      # a run of zero length: 5, and it ends
        step(msg(string2(tbl, 10, 40, 0x0F, b"ok"))),                              # a valid draw from the same cache still lands
    ]})

    # ---- the vector pass (2026-11-12, APK 0.65): the v2 twins of `v1-shape` --------------------------
    # Every v2 op's length (`FIRMWARE.md` §4's layouts), "checked whole" for modes 18 and 19, and mode
    # 23's capture rect — a sweep operator that removed the rect read with its check called it caught;
    # with the read kept and only the refusal dropped no gate reacted. Lease held: a self-test form.
    sc = Cache2()
    sv_pic = sc.add(image2(40, 30, pattern(40, 30, 91)))
    sv_pic2 = image2(40, 30, pattern(40, 30, 92))                                  # same size, other pixels
    zrec = sc.add(bytes(4))                                                        # a record of w 0, WRITTEN
    sv_g2 = {ch: cache_image(5 + (ch % 7), 14, pattern(5 + (ch % 7), 14, 600 + ch)) for ch in b"AB"}
    stab = sc.reserve(224 * 2)
    sv_g2off = {ch: sc.add(sv_g2[ch]) for ch in b"AB"}
    sc.put(stab, b"".join(u16(sv_g2off.get(ch, zrec)) for ch in range(32, 256)))
    inv = [15 - i for i in range(16)]
    s2 = string2(stab, 10, 200, 0x0F, b"AB")
    v.append({"name": "v2-shape", "steps": [
        step(*arm, *[msg(m) for m in sc.messages()], msg(fill(rect(0, 0, 640, 480), 2))),
        # mode 21: 10 bytes, 18 under the high bit
        step(msg(fill(rect(0, 0, 64, 64), 9) + b"\x00")),                   # 1  one byte long: 1
        step(msg(fill(rect(0, 0, 64, 64), 9)[:-1])),                        # 2  no level: 1
        step(msg(bytes([0x95]) + rect(0, 0, 64, 64) + bytes([9]))),         # 3  one rect under the high bit: 1
        # mode 22: 17 bytes, 25 under the high bit
        step(msg(lut(rect(0, 0, 64, 64), inv) + b"\x00")),                  # 4  one byte long: 1
        step(msg(bytes([0x96]) + rect(0, 0, 64, 64) + lut_bytes(inv))),     # 5  one rect under the high bit: 1
        # mode 23
        step(msg(capture(0, rect(100, 100, 60, 40))), msg(fill(rect(0, 0, 640, 480), 7))),   # 6
        step(msg(restore(0) + b"\x00")),                                    # 7  a restore one byte long: 1, nothing restored
        step(msg(bytes([23]))),                                             # 8  no sub: 1
        step(msg(bytes([23, 1]))),                                          # 9  no slot: 1
        step(msg(capture(1, rect(0, 0, 8, 8))[:-1])),                       # 10 a capture one byte short: 1
        step(msg(bytes([0x97, 0, 1]) + rect(0, 0, 8, 8))),                  # 11 one rect under the high bit: 1
        step(msg(capture(1, rect(600, 0, 41, 10)))),                        # 12 a capture past the panel: 2
        step(msg(capture(1, rect(0, 0, 0, 10)))),                           # 13 an empty rect: 2
        step(msg(capture_pair(1, rect(0, 0, 10, 10), rect(0, 0, 20, 10)))), # 14 a pair of two sizes: 2 on both lenses
        step(msg(free_slot(0) + b"\x00")),                                  # 15 a free one byte long: 1
        step(msg(restore(0))),                                              # 16 so slot 0 is still held: restores
        step(msg(restore(1))),                                              # 17 and slot 1 never took a capture: 7
        # mode 24
        step(msg(hint(0, 9) + b"\x00")),                                    # 18 top level, one byte long: length (1) before batch (10)
        step(msg(batch(hint(0, 9) + b"\x00", fill(rect(0, 0, 640, 10), 5)))),   # 19 in a batch: 1, the fill after it does not land
        step(msg(batch(hint(0, 9)[:-1], fill(rect(0, 0, 640, 10), 5)))),    # 20 one byte short: 1
        # mode 18
        step(msg(s2[:5])),                                                  # 21 shorter than its header: 1
        step(msg(string2_pair(stab, 10, 26, 200, 0x0F, b"AB")[:10])),       # 22 the per-lens header one byte short: 1
        step(msg(s2 + b"A")),                                               # 23 a byte after the declared string: 1
        step(msg(string2(stab, 10, 200, 0x0F, b"AZ"))),                     # 24 Z names the zero record: 5, and A is not drawn
        step(msg(s2)),                                                      # 25 whole: lands
        # mode 19: the whole list is checked before a byte is written
        step(msg(cache_write2((sv_pic, sv_pic2)) + b"\x00\x00\x00"),        # 26 a sound entry, then 3 bytes of a header: 1 ...
             msg(draw2(sv_pic, 300, 100, 0x0F))),                           #    ... the sound entry was not written: the first picture draws
        step(msg(cache_write2((sv_pic, sv_pic2)) + u16(2000) + u16(100) + bytes(4)),   # 27 a sound entry, then data running past the message: 1
             msg(draw2(sv_pic, 360, 100, 0x0F))),
        step(msg(cache_write2((sv_pic, sv_pic2))), msg(draw2(sv_pic, 420, 100, 0x0F))),   # 28 the entry alone: written, the second picture draws
    ]})
    # Mode 14's table must lie in the first 64 KiB whatever the cache's size (§4: "the v1 window
    # addressed by modes 12/13/14 stays the first 64 KiB"). `v2-cachesize` asks it of a mode-13 record;
    # this asks it of the mode-14 table, at the exact edge, with every byte past the window written.
    win_ga = 0x0808                            # a glyph offset whose two bytes are equal: a table of it reads the same at any alignment
    win_glyph = cache_image(9, 12, pattern(9, 12, 700))
    win_edge = 65536 - 96 * 2                  # 65,344: the last table offset the window admits
    v.append({"name": "v2-window", "steps": [
        step(*arm, cachesize(128),
             msg(cache_write((win_ga, win_glyph), (win_edge, bytes([8]) * 192))),   # the glyph, and a table ending exactly at the window's end
             msg(cache_write2((65536 // 4, bytes([8]) * 4)))),              # the same bytes carried on past the window, inside the 128 KiB
        step(msg(draw_string(win_edge, 20, 20, 0x0F, b"AB"))),              # 1  the last offset: draws
        step(msg(draw_string(win_edge + 1, 20, 40, 0x0F, b"AB"))),          # 2  one byte later: 5 — every entry it would read is in the cache and names a sound record
    ]})

    for vec in v:
        vec["contract"] = 2
        vec["start"] = "zero"
    return v

# ---- C1: motion programs and the riders (`FIRMWARE.md` §5, build C1's decisions) -------------------------
# Written from §5.4 (records), §5.5 (mode 26), §5.9 (mode 25, op 5) and §5.10 (the vector form) alone. The
# vector form adds (C1 decisions A.3): the op {"wake": true} — one engine wake at the clock the last `tick`
# op set — and a vector-level "features" key, the DamageCaps features the build under test answers. The
# expectations it adds ("N" notify bodies, "W" planned waits, "G" field 17 per lens) are the C's to fill.
ENGINE, ZWRITE = 0x0008, 0x0020            # §5.8: flag bits 3 and 5
FEATURES_C1 = 0x1FF                        # §5.1: today's 0x7f plus bit 7 ENGINE and bit 8 the riders (bit 9 not in C1)
WAIT, FILL, DRAW, REVEAL = 0, 1, 2, 3      # §5.4 segment verbs
LINEAR, EASE_OUT, TABLE = 0, 1, 2          # §5.4 eases
K_RECORD, K_SELF, K_LEVEL = 0, 2, 3        # §5.4 DRAW / REVEAL source kinds
BD_SELF, BD_NONE = 0x20, 0xFF              # §5.4 backdrops (0..15 a level)
(F_SRC, F_XL, F_XR, F_X, F_Y, F_DXL, F_DXR, F_DX, F_DY,
 F_LVL0, F_LVL1, F_H0, F_H1, F_STEPS) = range(14)   # §5.4 pref fields
TOP, BOTTOM, LEFT, RIGHT, SLIDE = 0, 1, 2, 3, 4      # §5.4 REVEAL opt: bits 0-1 the edge, bit 2 slide
WELL_FORMED, BAD_SHAPE = set(), set()      # the self-check's registry: programs that must walk; messages built malformed on purpose

def seg(verb, steps, ease=LINEAR, kind=0, src=0, xL=0, xR=0, y=0, dxL=0, dxR=0, dy=0, lvl0=0, lvl1=0,
        opt=0, table=0, h0=0, h1=0, anchor=0, pref0=0, pref1=0, res0=0, res1=0):
    """One 32-byte segment (§5.4): verb steps ease kind · src u16 · xL xR y dxL dxR dy s16 · lvl0 lvl1 opt 0 ·
    table u16 · h0 h1 u16 · anchor 0 · pref0 pref1. Unused fields stay 0 (`res0`/`res1` are the two reserved bytes)."""
    b = (bytes([verb, steps, ease, kind]) + u16(src) + s16(xL) + s16(xR) + s16(y) + s16(dxL) + s16(dxR) + s16(dy)
         + bytes([lvl0, lvl1, opt, res0]) + u16(table) + u16(h0) + u16(h1) + bytes([anchor, res1, pref0, pref1]))
    assert len(b) == 32
    return b
def wait(n): return seg(WAIT, n)
def fillseg(n, level): return seg(FILL, n, kind=level)
def drawrec(n, src, x, y, dx=0, dy=0, lvl=(15, 15), opt=0, ease=LINEAR, xR=None, dxR=None, **kw):
    """DRAW of a cached v2 image record; give xR/dxR only on a per-lens track (a non-per-lens track uses xL/dxL)."""
    return seg(DRAW, n, ease, K_RECORD, src, x, xR or 0, y, dx, dxR or 0, dy, lvl[0], lvl[1], opt, **kw)
def drawself(n, x, y, dx=0, dy=0, lvl=(15, 15), opt=0, ease=LINEAR, xR=None, dxR=None, **kw):
    """DRAW of the track's own capture (`self`); src is ignored (decision A.9) and sent 0."""
    return seg(DRAW, n, ease, K_SELF, 0, x, xR or 0, y, dx, dxR or 0, dy, lvl[0], lvl[1], opt, **kw)
def reveal(n, edge, kind, x, y, src=0, w=0, h=0, xR=None, ease=LINEAR, lvl=(15, 15), **kw):
    """REVEAL (wipe, or slide with SLIDE in `edge`): a record (src = off4), `self`, or a level source
    (src = the level, w = its width carried in dxL, h = its height carried in dy)."""
    return seg(REVEAL, n, ease, kind, src, x, xR or 0, y, w, 0, h, lvl[0], lvl[1], edge, **kw)
def pref(param, field): return 0x80 | (field << 2) | param          # §5.4: bit 7 used, bits 0-1 P, bits 2-6 the field

def track(area, backdrop, *segs, per_lens=None, nseg=None, res=0):
    """A track: segments backdrop perLens 0 · a rect, or a pair given as (rectL, rectR) · its segments."""
    pair = isinstance(area, tuple)
    pl = (1 if pair else 0) if per_lens is None else per_lens
    return bytes([len(segs) if nseg is None else nseg, backdrop, pl, res]) + (area[0] + area[1] if pair else area) + b"".join(segs)

def prog(*tracks, version=1, ntracks=None, length=None, tail=b"", bad=False, reg=True):
    """A program record (§5.4): version 1 · tracks · length u16 (the whole record), then the tracks. `reg` False: bytes
    no message is expected to name (v5-budget's trial programs)."""
    body = b"".join(tracks) + tail
    rec = bytes([version, len(tracks) if ntracks is None else ntracks]) + u16(4 + len(body) if length is None else length) + body
    if reg: (BAD_SHAPE if bad else WELL_FORMED).add(rec)
    return rec

def easing(E, n=None):
    """An easing table (§5.4): n u8 · 0 · E[1..n] s16."""
    return bytes([len(E) if n is None else n, 0]) + b"".join(s16(e) for e in E)

def cap_total(*wh):
    """The capture range's length for the `self` tracks' areas (w, h) in track order (decision A.5): each capture
    (w+1)/2 bytes a row, each starting 4-byte aligned; the range ends at the end of the last."""
    off = 0
    for i, (w, h) in enumerate(wh):
        if i: off = (off + 3) & ~3
        off += ((w + 1) // 2) * h
    return off

def _p4(P):
    P = tuple(P)
    assert len(P) <= 4
    return b"".join(s16(p) for p in P + (0,) * (4 - len(P)))
def play(slot, period, prog4, tag, cap4=0, P=()):                     # §5.5 sub 0: 16 B after [26][0]
    return bytes([26, 0, slot, period]) + u16(prog4) + u16(tag) + u16(cap4) + _p4(P)
def retarget(slot, P=()): return bytes([26, 1, slot]) + _p4(P)        # §5.5 sub 1: 9 B
def close(slot): return bytes([26, 2, slot])                          # §5.5 sub 2: 1 B (0xFF all)
def zwrite(*entries):
    """Mode 25 (§5.9): [25] + the zlib stream of a mode-19 entry list without its mode byte."""
    return bytes([25]) + z(cache_write2(*entries)[1:])
def bad(m):
    """A message built malformed on purpose: the self-check does not hold it to its builder's length."""
    BAD_SHAPE.add(bytes(m))
    return m
def wake(): return {"wake": True}
def tk(t): return {"tick": t}

def vectors_v3(kf):
    """The C1 set (`FIRMWARE.md` §5.10, spec §4): engine vectors carry "panel"; every engine message and every
    wake follows a `tick` op in its step (the hook reads that clock as now). Every vector answers features 0x1ff."""
    v = []
    P = 34                                                        # §5.3: A4's 30 Hz is P = 34
    arm = [tk(1000), {"lease": "acquire"}, flags(DRAW2 | ENGINE), msg(kf)]
    def writes(c): return [msg(m) for m in c.messages()]
    def vec(name, steps, panel=True):
        d = {"name": name, "steps": steps}
        if panel: d["panel"] = True
        v.append(d)

    # v3-play — §5.6 "END is written into the shadow when the PLAY is handled"; §5.3 "Step 1 is drawn by the
    # PLAY's own present", steps passed over are folded, step T always drawn; §5.3 "the present after an
    # instance's last step marks the panel stale" as decision A.12 rules it (the present that draws the last
    # step sets it, so the NEXT present goes whole, not the one after); §5.6 "a phone write inside a drawing
    # instance's area ... after a last step drawn by an engine refresh the framebuffer holds step T".
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 301)))
    A, B = rect(100, 100, 240, 60), rect(110, 110, 200, 40)
    pp = c.add(prog(track(A, 2, fillseg(8, 5)),
                    track(B, BD_NONE, drawrec(8, pic, 110, 115, dx=150))))      # a `none` backdrop inside track 1's area
    inA = rect(150, 120, 40, 20)
    vec("v3-play", [
        step(*arm, *writes(c)),
        step(tk(2000), msg(play(0, P, pp, 0x0101))),                    # 1  END in the shadow; step 1 on the panel; W = P
        step(tk(2000 + P), wake()),                                     # 2  step 2
        step(tk(2000 + 2 * P), wake()),                                 # 3  step 3
        step(tk(2000 + 5 * P), wake()),                                 # 4  k = 6: steps 4 and 5 folded
        step(tk(2000 + 7 * P), wake()),                                 # 5  k = 8 = T: the last step, notify outcome 0; W forever
        step(tk(2300), msg(batch(fill(inA, 9), fill(rect(0, 400, 640, 10), 6), hint(400, 409)))),   # 6  stale: whole (the fill in the area reaches the lens)
        step(tk(2400), msg(batch(fill(inA, 10), fill(rect(0, 420, 640, 10), 7), hint(420, 429)))),  # 7  the mark is spent: rows only (level 10 stays off the lens)
        step(tk(3000), msg(play(0, P, pp, 0x0102))),                    # 8  a second PLAY: END over both fills, step 1
        step(tk(3000 + P), wake()),                                     # 9  step 2
        step(tk(3000 + 3 * P + 10), msg(fill(inA, 12))),                # 10 a write into the drawing area, no CLOSE: its present draws k = 4 over it
        step(tk(3000 + 7 * P), wake()),                                 # 11 the last step by a wake: the panel holds step T, not the write
        step(tk(3000 + 9 * P), wake()),                                 # 12 nothing drawing: nothing presents, the panel keeps step T
        step(tk(3400), msg(batch(fill(rect(0, 440, 640, 10), 4), hint(440, 449)))),   # 13 a phone frame elsewhere: whole (stale), the write reaches the lens
    ])

    # v3-draw — §5.4 DRAW: "the source at (x + off(dx), y + off(dy)) (per lens), options = (opt & 0x30) | lvl(j)",
    # "the v1 LUT ... applies to records and `self` alike", "clipped to the area"; `self` captured "per lens ...
    # into the cache at the PLAY's cap offset — the tracks' captures back to back in track order, each starting
    # 4-byte aligned"; §5.3 folds (a wake late by three steps).
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 311)))
    T1 = (rect(100, 200, 160, 60), rect(116, 200, 160, 60))          # per lens, over different shadow content
    T3 = (rect(100, 300, 200, 50), rect(108, 300, 200, 50))
    T5 = (rect(10, 420, 21, 9), rect(14, 420, 21, 9))
    pd = c.add(prog(
        track(T1, BD_SELF, drawself(6, 100, 200, dx=40, dy=12, xR=116, dxR=56, lvl=(15, 6), opt=0x10, ease=EASE_OUT)),
        track(rect(320, 200, 200, 80), 1, drawrec(6, pic, 300, 210, dx=210, lvl=(3, 15), opt=0x20)),   # enters from left of the area, leaves past its right edge
        track(T3, 5, drawrec(4, pic, 100, 310, dx=100, dy=-5, xR=108, dxR=124, opt=0x30)),            # shorter than T: holds its end
        track(rect(401, 321, 33, 11), 0, drawself(6, 401, 321, dx=-6, dy=3)),                          # an odd-width capture
        track(T5, BD_SELF, drawself(3, 10, 420, dx=4, xR=14, dxR=4))))                                  # starts aligned after the odd one
    dcap = c.reserve(cap_total((160, 60), (33, 11), (21, 9)))
    vec("v3-draw", [
        step(*arm, *writes(c), msg(fill_pair(rect(100, 200, 40, 20), rect(150, 200, 40, 20), 15))),   # the lenses' areas now differ
        step(tk(2000), msg(play(0, P, pd, 0x0201, dcap))),              # 1  captures at cap per lens; END; step 1
        step(tk(2000 + 4 * P), wake()),                                 # 2  late by three steps: 2, 3 and 4 folded, step 5 drawn
        step(tk(2000 + 5 * P), wake()),                                 # 3  step 6 = T: the notify says 3 drawn, 3 folded
        step(tk(2300), msg(batch(fill(rect(0, 470, 8, 8), 1)))),        # 4  a phone frame: the panel shows the shadow whole
    ])

    # v3-reveal — §5.4 REVEAL: "extent e(j) eased from 0 to F (F = the source's height for edge 0 top / 1 bottom,
    # its width for 2 left / 3 right ...). Wipe: the source at rest (x, y), visible only in the e rows or columns
    # at that edge of its rect. Slide: the source moved in from the edge by F − e"; sources: a record, `self`, a
    # solid level `src` of width dxL and height dy; F = 1.
    c = Cache2()
    ra = c.add(image2(40, 30, pattern(40, 30, 321)))
    col1 = c.add(image2(1, 20, pattern(1, 20, 322)))                  # F = 1 on a left/right edge
    row1 = c.add(image2(30, 1, pattern(30, 1, 323)))                  # F = 1 on a top/bottom edge
    g = lambda i, j: rect(20 + 100 * i, 20 + 100 * j, 80, 60)
    r1 = c.add(prog(
        track(g(0, 0), 2, reveal(5, TOP, K_RECORD, 40, 35, src=ra)),
        track(g(1, 0), 4, reveal(5, BOTTOM, K_SELF, 120, 20)),
        track(g(2, 0), 0, reveal(5, LEFT, K_LEVEL, 230, 30, src=11, w=50, h=40)),
        track(g(3, 0), 6, reveal(5, RIGHT, K_RECORD, 340, 35, src=ra)),
        track(g(0, 1), 3, reveal(5, SLIDE | TOP, K_SELF, 20, 120)),
        track(g(1, 1), 1, reveal(5, SLIDE | BOTTOM, K_LEVEL, 130, 130, src=13, w=60, h=40)),
        track(g(2, 1), 5, reveal(5, SLIDE | LEFT, K_RECORD, 240, 135, src=ra)),
        track(g(3, 1), 7, reveal(5, SLIDE | RIGHT, K_SELF, 320, 120))))
    rcap = c.reserve(cap_total((80, 60), (80, 60), (80, 60)))
    r3 = c.add(prog(
        track(rect(20, 220, 80, 20), 2, reveal(4, TOP, K_LEVEL, 30, 225, src=15, w=40, h=1)),      # a level source one row high
        track(rect(120, 220, 80, 30), 3, reveal(4, SLIDE | LEFT, K_RECORD, 150, 225, src=col1)),  # a record one column wide
        track(rect(220, 220, 80, 30), 4, reveal(3, RIGHT, K_LEVEL, 250, 225, src=9, w=1, h=20)),  # a level source one column wide
        track(rect(320, 220, 80, 30), 1, reveal(4, SLIDE | BOTTOM, K_RECORD, 340, 230, src=row1))))
    vec("v3-reveal", [
        step(*arm, *writes(c)),
        step(tk(2000), msg(play(0, P, r1, 0x0301, rcap)), tk(2000), msg(play(1, P, r3, 0x0302))),   # 1  both at one tick
        step(tk(2000 + P), wake()),                                     # 2
        step(tk(2000 + 2 * P), wake()),                                 # 3
        step(tk(2000 + 3 * P), wake()),                                 # 4  slot 1's last step (T = 4)
        step(tk(2000 + 4 * P), wake()),                                 # 5  slot 0's last step (T = 5)
        step(tk(2300), msg(batch(fill(rect(0, 470, 8, 8), 1)))),        # 6  the shadow whole: END of both
    ])

    # v3-ease — §5.4: "E[0] = 0 always. Linear E[j] = ⌊4096·j / n⌋; ease-out E[j] = 4096 − ⌊4096·(n−j)² / n²⌋;
    # table: the record at `table` (off4), whose n must equal the segment's steps (else 5). An eased value:
    # v(j) = v0 + ((D · E[j] + 2048) >> 12) ... so v(n) = v0 + D exactly. Bounces and overshoot are uploaded
    # tables (E may leave 0..4096)"; a table's E[n] must be 4096 (decision A.9: else 5).
    c = Cache2()
    bar = c.add(image2(10, 20, pattern(10, 20, 331)))
    over = c.add(easing([800, 1800, 3000, 4300, 4700, 4400, 4000, 4096]))       # overshoot
    under = c.add(easing([-400, -200, 600, 2000, 3600, 4500, 4200, 4096]))      # undershoot first, then over
    notend = c.add(easing([1000, 2000, 3000, 4000, 4500, 4200, 4000, 4000]))    # E[n] = 4000: 5
    def eprog(n, ease, tab=0, ramp=True):
        lv = (2, 15) if ramp else (15, 15)
        return c.add(prog(
            track(rect(0, 40, 640, 24), 1, drawrec(n, bar, 4, 42, dx=600, ease=ease, table=tab)),
            track(rect(0, 70, 640, 24), 1, drawrec(n, bar, 610, 72, dx=-597, lvl=lv, ease=ease, table=tab)),   # a negative D: the arithmetic shift
            track(rect(0, 100, 640, 60), 1, drawrec(n, bar, 300, 100, dx=7, dy=37, lvl=(15, 15), ease=ease, table=tab))))
    eps = [(n, e, eprog(n, e)) for n in (1, 2, 7, 255) for e in (LINEAR, EASE_OUT)]
    p_over, p_under = eprog(8, TABLE, over, ramp=False), eprog(8, TABLE, under, ramp=False)
    p_notend = eprog(8, TABLE, notend, ramp=False)
    p_short = eprog(7, TABLE, over, ramp=False)                         # a table of 8 for a 7-step segment: 5
    st = [step(*arm, *writes(c))]
    t, tag = 2000, 0x0400
    def run(prog4, n, period, at):
        nonlocal t, tag
        tag += 1
        out = [step(tk(t), msg(play(0, period, prog4, tag)))]
        t0 = t
        for j in at:                                                    # a wake on the step each j is due
            out.append(step(tk(t0 + (j - 1) * period), wake()))
        t = t0 + n * period + 100
        return out
    for n, e, p4 in eps:
        at = range(2, n + 1) if n <= 8 else (2, 3, 128, 254, 255)
        st += run(p4, n, P if n <= 8 else 16, at)
    st += run(p_over, 8, P, range(2, 9))
    st += run(p_under, 8, P, range(2, 9))
    st += [step(tk(t), msg(play(0, P, p_notend, 0x04F0))),               # E[n] ≠ 4096: 5
           step(tk(t + 10), msg(play(0, P, p_short, 0x04F1)))]           # n ≠ steps: 5
    vec("v3-ease", st)

    # v3-params — §5.4 "Parameters: a PLAY carries P0..P3 (s16) ... 0 src · 1 xL · 2 xR · 3 xL and xR · 4 y ·
    # 5 dxL · 6 dxR · 7 dxL and dxR · 8 dy · 9 lvl0 · 10 lvl1 · 11 h0 · 12 h1 · 13 steps (u8 fields take the low
    # byte; every check runs after substitution)"; §5.5 "every step's values in range: levels 0..15, ... h0/h1 = 0,
    # T ≤ 255 (12)". Static values a check would refuse are substituted to good ones (the record past the cache,
    # level 16, steps 0), so "every check runs after substitution" is proven by acceptance.
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 341)))
    pic2 = c.add(image2(24, 24, pattern(24, 24, 342)))
    pair = lambda l, t_, w, h, d=16: (rect(l, t_, w, h), rect(l + d, t_, w, h))
    pB = c.add(prog(
        track(rect(0, 20, 300, 80), 2, seg(DRAW, 6, kind=K_RECORD, src=0xFFFF, xL=10, y=0, dxL=200, lvl0=15, lvl1=15,
                                           pref0=pref(0, F_SRC), pref1=pref(1, F_Y))),
        track(rect(320, 20, 300, 80), 3, seg(DRAW, 6, kind=K_RECORD, src=pic, xL=330, y=30, dxL=100, lvl0=16, lvl1=15,
                                             pref0=pref(2, F_DY), pref1=pref(3, F_LVL0)))))
    pC = c.add(prog(
        track(pair(0, 120, 300, 60), 4, seg(DRAW, 6, kind=K_RECORD, src=pic, xL=-30000, xR=30000, y=130, dxL=80, dxR=80,
                                            lvl0=15, lvl1=15, pref0=pref(0, F_XL), pref1=pref(1, F_XR))),
        track(pair(320, 120, 300, 60), 5, seg(DRAW, 6, kind=K_RECORD, src=pic, xL=330, xR=346, y=130, lvl0=15, lvl1=15,
                                              pref0=pref(2, F_DXL), pref1=pref(3, F_DXR)))))
    pD = c.add(prog(
        track(pair(0, 200, 300, 60), 6, seg(DRAW, 0, kind=K_RECORD, src=pic, y=210, lvl0=15, lvl1=0,
                                            pref0=pref(3, F_STEPS), pref1=pref(0, F_X))),            # steps 0 and lvl1 0 as sent
        track(pair(320, 200, 300, 60), 7, seg(DRAW, 5, kind=K_RECORD, src=pic, xL=330, xR=346, y=210, lvl0=4, lvl1=0,
                                              pref0=pref(1, F_DX), pref1=pref(2, F_LVL1)))))
    pE = c.add(prog(track(rect(0, 280, 300, 60), 8, drawrec(4, pic, 10, 290, dx=50, pref0=pref(0, F_H0), pref1=pref(1, F_H1)))))
    pF = c.add(prog(track(rect(320, 280, 300, 60), 9, wait(200), drawrec(1, pic, 330, 290, dx=40, pref0=pref(0, F_STEPS)))))
    vec("v3-params", [
        step(*arm, *writes(c)),
        step(tk(2000), msg(play(0, P, pB, 0x0501, P=(pic2, 40, 25, 0x0109)))),    # 1  src, y, dy, lvl0 (the low byte: 9)
        step(tk(2010), msg(play(1, P, pC, 0x0502, P=(20, 40, 150, 170)))),        # 2  xL, xR, dxL, dxR on a per-lens pair
        step(tk(2020), msg(play(2, P, pD, 0x0503, P=(30, 120, 0x7F0C, 0x0105)))), # 3  x both, dx both, lvl1 = 12, steps = 5
        step(tk(2030), msg(play(3, P, pE, 0x0504, P=(0, 0)))),                    # 4  h0 = h1 = 0: accepted
        step(tk(2068), wake()),                                                   # 5
        step(tk(2136), wake()),                                                   # 6
        step(tk(2300), wake()),                                                   # 7  every instance's last step
        step(tk(2400), msg(play(0, P, pB, 0x0505, P=(pic2, 40, 25, 16)))),        # 8  lvl0 = 16 after substitution: 12
        step(tk(2410), msg(play(0, P, pB, 0x0506, P=(pic2, 40, 25, 0x0110)))),    # 9  the low byte 0x10 = 16: 12
        step(tk(2420), msg(play(0, P, pB, 0x0507, P=(0x7FFF, 40, 25, 9)))),       # 10 src substituted past the cache: 5
        step(tk(2430), msg(play(3, P, pE, 0x0508, P=(1, 0)))),                    # 11 h0 = 1: 12
        step(tk(2440), msg(play(3, P, pE, 0x0509, P=(0, 3000)))),                 # 12 h1 = 3000: 12 (build-neutral since C2, B.2: past 2048 on a bit-10 build too)
        step(tk(2450), msg(play(0, 16, pF, 0x050A, P=(56,)))),                    # 13 200 + 56: T = 256: 12
        step(tk(2460), msg(play(0, 16, pF, 0x050B, P=(0x0137,)))),                # 14 the low byte 55: T = 255, accepted
        step(tk(2460 + 16), wake()),                                              # 15
    ])

    # v3-retarget — §5.5 RETARGET "for an open instance (drawing or done): writes END(prog, new P) into the
    # shadow; restarts the instance at step 1 now, each moving segment from the state this lens last drew to the
    # new final state (a leading WAIT restarts whole); END ordinal + 1. Only for programs whose tracks have at most
    # one non-WAIT segment after an optional leading WAIT (else 12)"; §5.6 "after a CLOSE ... refused (16)";
    # decision A.13: with nothing drawn yet (a PLAY and a RETARGET in one batch) each track's start state.
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 351)))
    rt1 = c.add(prog(track(rect(0, 40, 640, 120), 2, drawrec(8, pic, 100, 50, ease=EASE_OUT,
                                                              pref0=pref(0, F_DXL), pref1=pref(1, F_DY)))))
    rt2 = c.add(prog(track(rect(0, 200, 640, 60), 3, drawrec(3, pic, 0, 210, dx=100), drawrec(3, pic, 100, 210, dx=100))))
    rt3 = c.add(prog(track(rect(0, 300, 640, 60), 4, wait(3), drawrec(5, pic, 50, 310, pref0=pref(0, F_DXL)))))
    rt4 = c.add(prog(track(rect(0, 380, 300, 60), 5, drawrec(6, pic, 10, 390, pref0=pref(0, F_DXL))),
                     track(rect(320, 380, 300, 60), 6, wait(2), drawrec(4, pic, 330, 390, pref0=pref(1, F_DXL)))))
    vec("v3-retarget", [
        step(*arm, *writes(c)),
        step(tk(2000), msg(play(0, P, rt1, 0x0601, P=(300, 20)))),      # 1
        step(tk(2000 + P), wake()),                                     # 2  step 2
        step(tk(2000 + 2 * P), wake()),                                 # 3  step 3
        step(tk(2080), msg(retarget(0, (450, 50)))),                    # 4  drawing: END(new P); step 1 again from step 3's state; ordinal 1
        step(tk(2080 + P), wake()),                                     # 5
        step(tk(2080 + 7 * P), wake()),                                 # 6  its last step: the notify carries ordinal 1
        step(tk(2500), msg(retarget(0, (-60, -10)))),                   # 7  done: a new motion from the final state; ordinal 2
        step(tk(2500 + P), wake()),                                     # 8
        step(tk(2500 + 7 * P), wake()),                                 # 9  ordinal 2's last step
        step(tk(2800), msg(close(0)), tk(2800), msg(retarget(0, (10, 10)))),       # 10 after a CLOSE: 16
        step(tk(2900), msg(play(1, P, rt2, 0x0602)), tk(2900), msg(retarget(1))),  # 11 two non-WAIT segments in a track: 12
        step(tk(3000), msg(play(2, P, rt3, 0x0603, P=(200,)))),         # 12 a leading WAIT, then a DRAW
        step(tk(3000 + 4 * P), wake()),                                 # 13 step 5: the DRAW's second step
        step(tk(3000 + 4 * P + 10), msg(retarget(2, (400,)))),          # 14 a leading WAIT restarts whole
        step(tk(3000 + 4 * P + 10 + 3 * P), wake()),                    # 15 step 4: the DRAW's first again
        step(tk(3000 + 4 * P + 10 + 7 * P), wake()),                    # 16 step 8 = T
        step(tk(3500), msg(batch(play(3, P, rt4, 0x0604, P=(200, 250)), retarget(3, (-100, 100))))),   # 17 nothing drawn yet (A.13)
        step(tk(3500 + P), wake()),                                     # 18
        step(tk(3500 + 5 * P), wake()),                                 # 19 T = 6
    ])

    # v3-close — §5.5 CLOSE "empties the slot whatever this lens was drawing ...; a drawing instance's notify says
    # outcome 1, a done one sends none"; §5.5 PLAY "closes the slot's instance, every open instance whose areas
    # meet this one's"; §5.6 "A live keyframe (mode 6, not a self-test step's) or mode 11 closes every instance";
    # decision A.7 (mode 11 a release point, no notify), A.8 (mode 6 decided from the bytes); §5.6 "a cache write
    # (12, 19, 25) whose entries meet an open instance's read ranges closes that instance first ... a write between
    # two of its records closes it". Read ranges are half-open: a write at the first range's end meets nothing.
    c = Cache2()
    px = c.add(image2(30, 20, pattern(30, 20, 361)))
    c1 = c.add(prog(track(rect(0, 20, 200, 60), 2, drawrec(8, px, 10, 30, dx=150))))
    c2 = c.add(prog(track(rect(220, 20, 200, 60), 3, drawrec(8, px, 230, 30, dx=150))))
    c3 = c.add(prog(track(rect(440, 20, 180, 60), 4, drawrec(2, px, 450, 30, dx=100))))
    c4 = c.add(prog(track(rect(100, 40, 200, 60), 5, drawrec(8, px, 110, 50, dx=150))))    # meets c1's area
    recA = c.add(image2(20, 20, pattern(20, 20, 362)))
    filler_bytes = image2(20, 20, pattern(20, 20, 363))
    filler = c.add(filler_bytes)                                        # named by no program: between recA and recB
    recB = c.add(image2(20, 20, pattern(20, 20, 364)))
    c5 = c.add(prog(track(rect(0, 120, 300, 60), 6, drawrec(8, recA, 10, 130, dx=200)),
                    track(rect(320, 120, 300, 60), 7, drawrec(8, recB, 330, 130, dx=200))))
    assert len(c.buf) % 4 == 0
    beside = c.reserve(8)                                               # starts exactly at c5's end: outside its first range
    assert beside * 4 == c5 * 4 + len(c.entries[-1][1])
    recC_bytes = image2(20, 20, pattern(20, 20, 365))
    recC = c.add(recC_bytes)
    c7 = c.add(prog(track(rect(220, 200, 200, 60), 8, drawrec(8, recC, 230, 210, dx=100))))
    c6 = c.add(prog(track(rect(0, 200, 200, 60), BD_SELF, drawself(8, 0, 200, dx=80))))
    ccap = c.reserve(cap_total((200, 60)))
    assert recC * 4 + len(recC_bytes) <= 65536                          # mode 12 reaches it (the v1 window)
    vec("v3-close", [
        step(*[flags(DRAW2 | ENGINE | ZWRITE) if "flags" in o else o for o in arm], *writes(c)),
        step(tk(2000), msg(play(0, P, c1, 0x0701)), tk(2000), msg(play(1, P, c2, 0x0702)), tk(2000), msg(play(2, P, c3, 0x0703))),   # 1
        step(tk(2000 + P), wake()),                                     # 2  c3's last step (T = 2): done
        step(tk(2050), msg(close(0))),                                  # 3  drawing: outcome 1; the shadow (END) shown whole
        step(tk(2060), msg(close(2))),                                  # 4  done: no notify
        step(tk(2070), msg(close(0xFF))),                               # 5  all: c2 drawing, outcome 1
        step(tk(2080), msg(close(1))),                                  # 6  an empty slot: nothing
        step(tk(2100), msg(play(0, P, c1, 0x0704))),                    # 7
        step(tk(2110), msg(play(1, P, c4, 0x0705))),                    # 8  over c1's area: c1 closes (outcome 1)
        step(tk(2120), msg(play(1, P, c2, 0x0706))),                    # 9  into c4's slot: c4 closes (outcome 1)
        step(tk(2130), msg(play(0, P, c1, 0x0707)), msg(kf)),           # 10 a live mode 6 closes every instance
        step(tk(2200), msg(play(0, P, c1, 0x0708)), msg(bytes([16, 0])), msg(bytes([16, 1]) + kf), msg(bytes([16, 2]))),   # 11 a self-test step's mode 6 closes nothing
        step(tk(2200 + P), wake()),                                     # 12 c1 still draws: step 2
        step(tk(2300), msg(play(0, P, c5, 0x0709)), tk(2300), msg(play(1, P, c6, 0x070A, ccap)),
             tk(2300), msg(play(2, P, c7, 0x070B))),                    # 13
        step(tk(2310), msg(cache_write2((beside, bytes(8))))),          # 14 at c5's first range's end: closes nothing
        step(tk(2300 + P), wake()),                                     # 15 c5, c6, c7 all still draw
        step(tk(2340), msg(cache_write2((filler, filler_bytes)))),      # 16 between c5's two records: c5 closes
        step(tk(2350), msg(cache_write((recC * 4, recC_bytes)))),       # 17 mode 12 over c7's record (the same bytes): c7 closes
        step(tk(2360), msg(zwrite((ccap + 10, bytes(16))))),            # 18 mode 25 inside c6's capture: c6 closes
        step(tk(2300 + 2 * P), wake()),                                 # 19 nothing drawing: nothing presents
        step(tk(2400), msg(play(0, P, c1, 0x070C)), msg(bytes([11]))),  # 20 mode 11: a release point, no notify
    ])

    # v3-order — §5.5 "Check order (the reason recorded is part of the contract): length (1) → a self-test step (8)
    # → the lease (3) → DRAW2 (9) → ENGINE (15) → slot, period, P values (12) → for RETARGET an empty slot (16) →
    # the program record and every record and table it names, inside the cache and well formed (5) → areas ... (2)
    # → a `none` backdrop's area ... (2) → every step's values in range (12) → ... the capture range (5) → for a
    # RETARGET, the new first range not meeting the instance's capture range (5)"; decisions A.6 (no shadow first:
    # host only, the vectors always hold one), A.9 (the 5/12 split), A.10 (no range on P0..P3). Each refusal also
    # carries a later check's fault, so only the stated order records its reason, and each is followed by an
    # accepted PLAY whose present draws step 1 (a refusal exit that kept the engine word would fold that step).
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 371)))
    tbl = c.add(easing([1000, 2000, 3000, 4096]))
    ovt = c.add(easing([1500, 3500, 4600, 4096]))                       # E above 4096: an extent past F, a level past 15
    ok = c.add(prog(track(rect(0, 400, 300, 40), 2, drawrec(4, pic, 10, 405, dx=200))))   # T = 4, step 1 differs from END
    good_t = lambda **extra: track(rect(0, 40, 200, 40), 3, drawrec(4, pic, 10, 45, dx=100, **extra))
    def bp(*tr, **kw): return c.add(prog(*tr, bad=True, **kw))
    def gp(*tr): return c.add(prog(*tr))
    offp = rect(600, 40, 100, 40)                                       # off the panel
    lvl16 = drawrec(4, pic, 10, 45, lvl=(15, 16))
    refusals = [
        # (ops before, the refused message, what it proves)
        ([], bad(play(9, 15, 0xFFFF, 0)[:-1])),                         # length (1) before slot, period, record
        ([], bad(play(0, P, ok, 0) + b"\x00")),                         # one byte long: 1
        ([], bad(bytes([26]))),                                         # no sub: 1
        ([], bad(retarget(9)[:-1])),                                    # 1 before slot (12)
        ([], bad(close(9) + b"\x00")),                                  # 1
        ([], bad(bytes([26, 2]))),                                      # a CLOSE with no slot: 1
        ([msg(bytes([16, 0]))], bytes([16, 1]) + play(9, 15, 0xFFFF, 0)),   # in a self-test step (8) before slot and record
        ([{"lease": "release"}], play(9, 15, 0xFFFF, 0)),               # the lease (3) before DRAW2, ENGINE, slot
        ([flags(ENGINE)], play(9, 15, 0xFFFF, 0)),                      # DRAW2 (9) before ENGINE and slot
        ([flags(DRAW2)], play(9, 15, 0xFFFF, 0)),                       # ENGINE (15) before slot
        ([flags(DRAW2)], retarget(9)),                                  # 15 for RETARGET
        ([flags(DRAW2)], close(0)),                                     # 15 for CLOSE
        ([], play(4, P, 0xFFFF, 0)),                                    # slot (12) before the record (5)
        ([], play(0, 15, 0xFFFF, 0)),                                   # period 15: 12
        ([], play(0, 129, ok, 0)),                                      # period 129: 12
        ([], retarget(4)),                                              # slot (12) before an empty slot (16)
        ([], close(4)),                                                 # 12
        ([], retarget(3)),                                              # an empty slot: 16
        ([], play(0, P, 0xFFFF, 0)),                                    # the program past the cache: 5
        ([], play(0, P, bp(track(offp, 2, lvl16), version=2), 0)),      # version 2: 5 before areas (2) and values (12)
        ([], play(0, P, bp(ntracks=0), 0)),                             # no tracks: 5
        ([], play(0, P, bp(*[good_t()] * 9), 0)),                       # 9 tracks: 5
        ([], play(0, P, bp(good_t(), length=4 + 44 - 4), 0)),           # its length 4 short: 5
        ([], play(0, P, bp(good_t(), length=4 + 44 + 4, tail=bytes(4)), 0)),   # 4 bytes past its tracks: 5
        ([], play(0, P, bp(track(offp, 2, nseg=0)), 0)),                # a track of 0 segments: 5
        ([], play(0, P, bp(track(offp, 2, drawrec(4, pic, 10, 45), per_lens=2)), 0)),   # perLens 2: 5
        ([], play(0, P, bp(track(offp, 16, drawrec(4, pic, 10, 45))), 0)),             # backdrop 16: 5 (A.9)
        ([], play(0, P, bp(track(offp, 0x21, drawrec(4, pic, 10, 45))), 0)),           # backdrop 0x21: 5
        ([], play(0, P, bp(track(offp, 2, seg(4, 4))), 0)),                            # verb 4: 5
        ([], play(0, P, bp(track(offp, 2, drawrec(4, pic, 10, 45, ease=3))), 0)),      # ease 3: 5
        ([], play(0, P, bp(track(offp, 2, seg(DRAW, 4, kind=1, src=pic, lvl0=15, lvl1=15))), 0)),   # DRAW kind 1: 5 (A.9)
        ([], play(0, P, bp(track(offp, 2, seg(REVEAL, 4, kind=1, src=pic, lvl0=15, lvl1=15))), 0)), # REVEAL kind 1: 5
        ([], play(0, P, bp(track(offp, 2, drawrec(4, 0x3FF0, 10, 45))), 0)),           # a record past the cache: 5
        ([], play(0, P, bp(track(offp, 2, drawrec(4, tbl, 10, 45))), 0)),              # a "record" that is a table (w 4, h 1000): 5
        ([], play(0, P, bp(track(offp, 2, drawrec(4, pic, 10, 45, ease=TABLE, table=0x3FF0))), 0)),   # a table past the cache: 5
        ([], play(0, P, bp(track(offp, 2, drawrec(3, pic, 10, 45, ease=TABLE, table=tbl))), 0)),      # n 4 for 3 steps: 5
        ([], play(0, P, bp(track(offp, 2, drawrec(4, pic, 10, 45), res=1)), 0)),       # a track's reserved byte: 5 (A.9)
        ([], play(0, P, bp(track(offp, 2, drawrec(4, pic, 10, 45, res0=1))), 0)),      # a segment's first reserved byte: 5
        ([], play(0, P, bp(track(offp, 2, drawrec(4, pic, 10, 45, res1=1))), 0)),      # its second: 5
        ([], play(0, P, bp(track(offp, 2, drawrec(4, pic, 10, 45, anchor=3))), 0)),    # anchor 3: 5 (A.9; outside 0..2 on a bit-10 build too, C2 B.2)
        ([], play(0, P, bp(track(offp, 2, drawrec(4, pic, 10, 45, opt=0x01))), 0)),    # an opt bit DRAW does not use: 5
        ([], play(0, P, gp(track((rect(0, 40, 100, 40), rect(560, 40, 100, 40)), 2, drawrec(4, pic, 10, 45, xR=560))), 0)),   # one lens off the panel: 2 on both
        ([], play(0, P, gp(track((rect(0, 40, 100, 40), rect(16, 40, 100, 41)), 2, drawrec(4, pic, 10, 45, xR=16))), 0)),     # a pair of two sizes: 2
        ([], play(0, P, gp(track((rect(0, 40, 100, 40), rect(16, 42, 100, 40)), 2, drawrec(4, pic, 10, 45, xR=16))), 0)),     # two row ranges: 2
        ([], play(0, P, gp(track(rect(0, 40, 0, 40), 2, drawrec(4, pic, 10, 45))), 0)),                # empty: 2
        ([], play(0, P, gp(track(rect(0, 460, 100, 40), 2, lvl16)), 0)),                              # past the bottom (and level 16): 2 before 12
        ([], play(0, P, gp(track(rect(0, 40, 100, 40), BD_NONE, drawrec(4, pic, 10, 45))), 0)),        # the first track's backdrop none: 2
        ([], play(0, P, gp(good_t(), track(rect(150, 40, 100, 40), BD_NONE, lvl16)), 0)),              # none, not inside track 1 (and level 16): 2 before 12
        ([], play(0, P, gp(track((rect(0, 40, 200, 40), rect(16, 40, 200, 40)), 3, drawrec(4, pic, 10, 45, xR=26)),
                         track((rect(10, 45, 50, 20), rect(170, 45, 50, 20)), BD_NONE, drawrec(4, pic, 10, 45, xR=170))), 0)),   # none: LEFT inside, RIGHT not: 2
        ([], play(0, P, gp(good_t(lvl=(15, 16))), 0)),                  # lvl1 16: 12
        ([], play(0, P, gp(track(rect(0, 40, 200, 40), 3, fillseg(4, 16))), 0)),                      # FILL level 16: 12 (A.9: levels)
        ([], play(0, P, gp(track(rect(0, 40, 200, 40), 3, reveal(4, TOP, K_LEVEL, 10, 45, src=16, w=20, h=10))), 0)),   # a level source of 16: 12
        ([], play(0, P, gp(track(rect(0, 40, 200, 40), 3, reveal(4, TOP, K_LEVEL, 10, 45, src=5, w=0, h=10))), 0)),     # its width 0: 12
        ([], play(0, P, gp(track(rect(0, 40, 200, 40), 3, reveal(4, LEFT, K_RECORD, 10, 45, src=pic, ease=TABLE, table=ovt))), 0)),   # an extent past F: 12
        ([], play(0, P, gp(track(rect(0, 40, 200, 40), 3, drawrec(4, pic, 10, 45, lvl=(0, 15), ease=TABLE, table=ovt))), 0)),       # a level past 15: 12
        ([], play(0, P, gp(good_t(h0=1)), 0)),                          # h0 1: 12
        ([], play(0, P, gp(good_t(h1=1)), 0)),                          # h1 1: 12
        ([], play(0, P, gp(track(rect(0, 40, 200, 40), 3, wait(200), drawrec(56, pic, 10, 45))), 0)),   # T 256: 12
    ]
    sc = gp(track(rect(0, 300, 41, 20), BD_SELF, wait(4)), good_t())    # one `self` track: a 21 x 20 capture
    sc16 = gp(track(rect(0, 300, 41, 20), BD_SELF, wait(4)), good_t(lvl=(15, 16)))
    capsz = cap_total((41, 20))
    refusals += [
        ([], play(0, P, sc16, 0xFFFF)),                                 # a capture past the cache with level 16: 12 before 5
        ([], play(0, P, sc, (65536 - capsz) // 4 + 1)),                 # the capture range 4 bytes past 64 KiB: 5
        ([], play(0, P, sc, sc)),                                       # cap = the program itself: meets its first range: 5
    ]
    # the RETARGET case: [program][old record][capture][new record] — the new first range spans the capture
    mr = c.add(prog(track(rect(0, 300, 40, 20), BD_SELF, wait(6)),
                    track(rect(100, 300, 200, 40), 4, drawrec(6, 0, 110, 305, dx=100, pref0=pref(0, F_SRC)))))
    mr_old = c.add(image2(20, 10, pattern(20, 10, 372)))
    mr_cap = c.reserve(cap_total((40, 20)))
    mr_new = c.add(image2(20, 10, pattern(20, 10, 373)))
    st = [step(*arm, *writes(c))]
    t = 2000
    for pre, m in refusals:
        if pre and "lease" in pre[0]:                                   # the release took the cache and the flags
            after = [{"lease": "acquire"}, flags(DRAW2 | ENGINE), msg(kf), *writes(c)]
        elif pre and "flags" in pre[0]:
            after = [flags(DRAW2 | ENGINE)]
        elif pre:                                                       # the self-test begin: end it
            after = [msg(bytes([16, 2]))]
        else:
            after = []
        st.append(step(*pre, tk(t), msg(m), *after, tk(t + 5), msg(play(0, P, ok, 0x0800 + len(st)))))
        st.append(step(tk(t + 5 + 3 * P), wake()))                     # its last step: the next PLAY closes a done one
        t += 200
    st.append(step(tk(t), msg(play(0, 16, ok, 0x08A0)), tk(t), msg(play(0, 128, ok, 0x08A1))))   # periods 16 and 128: accepted
    st.append(step(tk(t + 10), msg(play(1, P, mr, 0x08A2, mr_cap, P=(mr_old,)))))                 # accepted: its first range ends before the capture
    st.append(step(tk(t + 20), msg(retarget(1, (mr_new,))), tk(t + 25), msg(play(0, P, ok, 0x08A3))))   # the new first range meets the capture range: 5
    st.append(step(tk(t + 20 + P), wake()))
    vec("v3-order", st)

    # v3-lifecycle — §5.8 "bit 3 ENGINE (needs DRAW2 armed too)", "A disarm closes nothing ... a PLAY ... handled
    # after it is refused (15)"; §5.6 "A lease lapse, FB_RELEASE, a fresh acquire ... are release points: every
    # instance ends, nothing is drawn after, no notify is sent; ... stock content is never drawn over. A lapse
    # nothing has noticed yet ... meets the hook's own deadline test: that present takes the stock path, draws
    # nothing and turns every drawing instance done with no notify"; decision A.7 (mode 11).
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 381)))
    l1 = c.add(prog(track(rect(0, 40, 300, 60), 2, drawrec(8, pic, 10, 50, dx=200))))
    l2 = c.add(prog(track(rect(320, 40, 300, 60), 3, drawrec(8, pic, 330, 50, dx=200))))
    rearm = lambda: [flags(DRAW2 | ENGINE), msg(kf), *writes(c)]
    vec("v3-lifecycle", [
        step(tk(1000), {"lease": "acquire"}, flags(DRAW2), msg(kf), *writes(c), flags(ENGINE)),   # 0  ENGINE without DRAW2
        step(tk(1100), msg(play(0, P, l1, 0x0901))),                    # 1  DRAW2 (9) before ENGINE
        step(flags(DRAW2 | ENGINE), tk(1200), msg(play(0, P, l1, 0x0902)), tk(1200), msg(play(1, P, l2, 0x0903))),   # 2  both armed
        step(tk(1200 + P), wake()),                                     # 3
        step({"lease": "release"}),                                     # 4  FB_RELEASE: both end, no notify
        step(tk(1200 + 2 * P), wake()),                                 # 5  nothing drawing
        step(stock()),                                                  # 6  the stock repaint
        step(tk(1200 + 3 * P), wake()),                                 # 7  nothing drawn over it
        step(tk(2000), {"lease": "acquire"}, *rearm(), tk(2000), msg(play(0, P, l1, 0x0904)), tk(2000), msg(play(1, P, l2, 0x0905))),   # 8
        step(tk(2000 + P), wake()),                                     # 9
        step(tk(2050), msg(bytes([11]))),                               # 10 mode 11: both end, no notify
        step(tk(2000 + 2 * P), wake()),                                 # 11 nothing drawing
        step(tk(2100), {"lease": "acquire"}, *rearm(), tk(2100), msg(play(0, P, l1, 0x0906))),   # 12
        step(tk(2100 + 90000 + 50), wake()),                            # 13 a lapse nothing noticed: the stock path, l1 done, no notify, W forever
        step(stock()),                                                  # 14
        step(tk(2100 + 90000 + 100), wake()),                           # 15 nothing drawing
        step(tk(100000), {"lease": "acquire"}, *rearm(), tk(100000), msg(play(0, P, l1, 0x0907)), tk(100000), msg(play(1, P, l2, 0x0908))),   # 16
        step(tk(100000 + P), wake()),                                   # 17
        step(tk(100000 + 90000 + 1000), {"lease": "acquire"}),          # 18 a fresh acquire after an unnoticed lapse, instances drawing: they end, no notify
        step(*rearm(), tk(191100), msg(play(0, P, l1, 0x0909))),        # 19
        step(tk(191100 + P), flags(DRAW2)),                             # 20 ENGINE disarmed while l1 draws: closes nothing
        step(tk(191100 + 2 * P), wake()),                               # 21 l1 runs on
        step(tk(191100 + 7 * P), wake()),                               # 22 its last step: outcome 0
        step(tk(191400), msg(play(1, P, l2, 0x090A))),                  # 23 refused: 15
    ])

    # v3-hint — §5.3 "a present that draws a step goes whole (a mode-24 hint is ignored for it)".
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 391)))
    h1 = c.add(prog(track(rect(0, 100, 640, 60), 2, drawrec(8, pic, 10, 110, dx=500))))
    vec("v3-hint", [
        step(*arm, *writes(c)),
        step(tk(2000), msg(play(0, P, h1, 0x0A01))),                    # 1
        step(tk(2000 + P), wake()),                                     # 2
        step(tk(2050), msg(batch(fill(rect(0, 300, 640, 10), 5), fill(rect(0, 400, 640, 10), 9), hint(300, 309)))),   # 3  draws step 2 again: whole (rows 400.. reach the lens)
        step(tk(2000 + 2 * P), wake()),                                 # 4
        step(tk(2090), msg(batch(fill(rect(0, 420, 640, 10), 3), hint(0, 0)))),   # 5  draws step 3 again: whole
        step(tk(2000 + 7 * P), wake()),                                 # 6  the last step
        step(tk(2300), msg(batch(fill(rect(0, 440, 640, 10), 6), hint(440, 449)))),   # 7  stale: whole
        step(tk(2400), msg(batch(fill(rect(0, 450, 640, 10), 7), fill(rect(0, 300, 640, 10), 1), hint(450, 459)))),   # 8  nothing drawing, not stale: rows only
    ])

    # v3-zwrite — §5.9 mode 25: "inflating to exactly a mode-19 entry list (no mode byte), at most 16,384 B. Order:
    # length ≥ 3 (1) → not in a batch or a step (8) → the lease (3) → DRAW2 (9) → ZWRITE (15) → the inflate ...
    # a stream that does not end cleanly or runs past 16,384 B (13) → then mode 19's own checks and semantics on
    # the list (an empty list writes nothing and does not bump; one bump per message)". The same list goes once
    # by mode 19 and once by mode 25 (mode 11 between: a fresh cache), and the same draws follow each.
    c = Cache2()
    zpic = c.add(image2(40, 30, pattern(40, 30, 401)))
    tofu = c.add(cache_image(7, 14, [15 if (x in (0, 6) or y in (0, 13)) else 0 for y in range(14) for x in range(7)]))
    zg = {ch: c.add(cache_image(5 + (ch % 7), 14, pattern(5 + (ch % 7), 14, 410 + ch))) for ch in b"DamgeC1 "}
    ztab = c.reserve(224 * 2)
    c.put(ztab, b"".join(u16(zg.get(ch, tofu)) for ch in range(32, 256)))
    X = list(c.entries)
    assert len(cache_write2(*X)) - 1 <= 16384
    draws = [msg(draw2(zpic, 100, 100, 0x0F)), msg(string2(ztab, 100, 160, 0x0F, b"Damage C1")),
             msg(draw2_pair(zpic, 300, 316, 200, 0x1F))]
    big = bytes((i * 7) & 0xFF for i in range(16381))                   # 4 + 16,380 = 16,384 B inflated; one more is 16,385
    zarm = [{"lease": "acquire"}, flags(DRAW2 | ZWRITE), msg(kf)]
    vec("v3-zwrite", [
        step(tk(1000), *zarm),
        step(msg(cache_write2(*X))),                                    # 1  run 1: the list by mode 19 (one bump)
        step(*draws),                                                   # 2
        step(msg(bytes([11])), *zarm),                                  # 3  mode 11: the cache and the flags go; a fresh keyframe
        step(msg(zwrite(*X))),                                          # 4  run 2: the same list by mode 25 (one bump)
        step(*draws),                                                   # 5  the same shadow as step 2
        step(msg(bytes([25]) + z(b""))),                                # 6  an empty list: accepted, nothing written, no bump
        step(msg(zwrite((4096, big[:16380])))),                         # 7  exactly 16,384 B: accepted
        step(msg(zwrite((4096, big)))),                                 # 8  16,385 B: 13
        step(msg(bad(zwrite((4096, big[:2000]))[:40]))),                # 9  a stream cut short: 13
        step(msg(bad(bytes([25, 0x00]) + zwrite((4096, bytes(64)))[2:]))),   # 10 a bad zlib header: 13
        step(msg(bad(bytes([25]) + z(u16(4096) + u16(100) + bytes(10))))),   # 11 an entry whose data runs past the list: mode 19's 1
        step(msg(zwrite((0xFFFF, bytes(8))))),                          # 12 an entry past the cache: mode 19's 5
        step(msg(bad(bytes([25]))), msg(bad(bytes([25, 0x78])))),       # 13 shorter than 3: 1
        step(msg(batch(fill(rect(0, 0, 8, 8), 3), zwrite((4096, bytes(8)))))),   # 14 in a batch: 8 (the fill already applied)
        step(flags(DRAW2), msg(zwrite((4096, bytes(8))))),              # 15 ZWRITE unarmed: 15
        step(flags(ZWRITE), msg(zwrite((4096, bytes(8))))),             # 16 DRAW2 unarmed: 9
        step(flags(DRAW2 | ZWRITE), msg(bytes([16, 0])), msg(bytes([16, 1]) + zwrite((4096, bytes(8)))), msg(bytes([16, 2]))),   # 17 in a step: 8
        step({"lease": "release"}, msg(zwrite((4096, bytes(8))))),      # 18 no lease: 3
    ], panel=False)

    # v3-cache256 — §5.9 "Op 5 CACHE_SIZE: 64..256 KiB on a bit-8 build (status 5 outside it); the v1 window stays
    # the first 64 KiB". 161 moved here from `v2-cachesize` (decision A.1): on a bit-8 build it is status 0.
    hi = Cache2(start=200000)                                           # past 160 KiB
    hip = hi.add(image2(40, 30, pattern(40, 30, 421)))
    end = Cache2(start=262144 - 8)                                      # a record ending exactly at 256 KiB
    endp = end.add(image2(20, 15, [9] * 300))                           # 4 B of header + one 4-byte run token
    assert len(end.buf) == 262144
    v1g = cache_image(9, 12, pattern(9, 12, 422))
    v1rec = cache_image(20, 20, pattern(20, 20, 423))
    v1end = 65536 - len(v1rec)                                          # a v1 record ending exactly at the window's end
    win_edge = 65536 - 96 * 2
    vec("v3-cache256", [
        step(tk(1000), {"lease": "acquire"}, flags(DRAW2), msg(kf), cachesize(161)),   # 0  161 on a bit-8 build: status 0
        step(cachesize(257)),                                           # 1  past 256: status 5
        step(cachesize(256)),                                           # 2  status 0 (nothing allocated yet)
        step(*[msg(m) for m in hi.messages()], msg(draw2(hip, 10, 10, 0x0F))),        # 3  a record at 200,000 B written and drawn
        step(*[msg(m) for m in end.messages()], msg(draw2(endp, 60, 10, 0x0F))),      # 4  a record ending exactly at 256 KiB
        step(msg(cache_write2((262144 // 4 - 1, bytes(8))))),           # 5  one entry running past 256 KiB: 5
        step(cachesize(128)),                                           # 6  allocated already: status 4
        step(msg(cache_write((0x0808, v1g), (win_edge, bytes([8]) * 192)))),          # 7  mode 12: a table ending exactly at the window's end
        step(msg(draw_string(win_edge, 20, 100, 0x0F, b"AB"))),         # 8  mode 14 at the last offset: draws
        step(msg(draw_string(win_edge + 1, 20, 130, 0x0F, b"AB"))),     # 9  one byte later: 5
        step(msg(cache_write((v1end, v1rec))), msg(draw_image(v1end, 100, 200, 0x0F))),   # 10 mode 13 of a record ending at the window's end: draws
        step(msg(cache_write((v1end + 1, v1rec)))),                     # 11 a mode-12 write one byte past the window: 5
        step(msg(cache_write2((v1end // 4 + 1, v1rec))), msg(draw_image((v1end // 4 + 1) * 4, 100, 260, 0x0F))),   # 12 a v1 record crossing the window's end, written by mode 19: the mode-13 draw refused (5)
    ], panel=False)

    # v3-mech — the focused read's cases (`HANDOFF.md` §81; spec §4): §5.2 "k = min(T, 1 + ⌊(now − t0) / P⌋),
    # now − t0 an unsigned 32-bit difference (the tick wraps ...)" and "w = max(1, (int32_t)(due − now))" (the
    # tick values are uint32 as the firmware's clock reads them, so the wrap is written as the clock shows it);
    # §5.6 "A RETARGET's walk replaces the instance's first range (its parameters may substitute src)"; §5.4 a
    # capture "is not counted in field 17"; decision A.5 (only tracks that use `self` capture, a backdrop alone
    # included; each 4-byte aligned); A.2 (one ui_task capture per slot, the sequence taken at capture, slot order
    # then the refusal; the copy hook's owed record per slot).
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 431)))
    m1 = c.add(prog(track(rect(0, 20, 640, 50), 2, drawrec(8, pic, 10, 30, dx=500))))
    old = c.add(image2(30, 20, pattern(30, 20, 432)))                  # before m2: outside m2's first range once retargeted
    m2 = c.add(prog(track(rect(0, 100, 300, 60), 3, drawrec(8, 0, 10, 110, dx=150, pref0=pref(0, F_SRC)))))
    new = c.add(image2(30, 20, pattern(30, 20, 433)))
    m3 = c.add(prog(track(rect(320, 100, 100, 40), BD_SELF, wait(6)),                     # a backdrop-only `self` track
                    track(rect(440, 100, 180, 60), 4, drawrec(6, 0, 450, 110, dx=100, pref0=pref(0, F_SRC)))))
    rec3 = c.add(image2(30, 20, pattern(30, 20, 434)))
    cap3 = c.reserve(cap_total((100, 40)))
    m4a = c.add(prog(track(rect(0, 200, 300, 40), 5, drawrec(4, pic, 10, 205, dx=200))))
    m4b = c.add(prog(track(rect(320, 200, 300, 40), 6, drawrec(4, pic, 330, 205, dx=200))))
    m6 = c.add(prog(*[track(rect(600 + 10 * i, 300, 3, 3), BD_SELF, wait(2)) for i in range(3)]))   # three 6-byte captures: 22 B aligned, 18 packed
    assert cap_total((3, 3), (3, 3), (3, 3)) == 22
    t0 = 0xFFFFFF00
    vec("v3-mech", [
        step(tk(0xFFFFF000), {"lease": "acquire"}, flags(DRAW2 | ENGINE), msg(kf), *writes(c)),
        step(tk(t0), msg(play(0, 64, m1, 0x0B01))),                     # 1  t0 = 0xFFFFFF00, P = 64: step 5 falls on the wrap
        step(tk(t0 + 64), wake()),                                      # 2  step 2
        step(tk(0xFFFFFFF0), wake()),                                   # 3  k = 4 (3 folded); due t0 + 256 = 0 wraps: W = 16
        step(tk(0x00000005), wake()),                                   # 4  now − t0 = 261 unsigned: k = 5, drawn across the wrap
        step(tk(0x000000C0), wake()),                                   # 5  now − t0 = 448: k = 8 = T
        step(tk(1000), msg(play(1, P, m2, 0x0B02, P=(old,)))),          # 6
        step(tk(1000 + P), wake()),                                     # 7
        step(tk(1050), msg(retarget(1, (new,)))),                       # 8  src → new: the first range becomes [m2, new's end)
        step(tk(1060), msg(cache_write2((old, image2(30, 20, pattern(30, 20, 432)))))),   # 9  over the old record: closes nothing
        step(tk(1050 + P), wake()),                                     # 10 still drawing
        step(tk(1090), msg(cache_write2((new, image2(30, 20, pattern(30, 20, 433)))))),   # 11 over the new one: closes (outcome 1)
        step(tk(1050 + 2 * P), wake()),                                 # 12 nothing drawing
        step(tk(1200), msg(play(2, P, m3, 0x0B03, cap3, P=(rec3,)))),   # 13 the backdrop-only track captures; G unchanged
        step(tk(1210), msg(retarget(2, (cap3 + 2,)))),                  # 14 src into the capture range: 5
        step(tk(1200 + P), wake()),                                     # 15 still drawing
        step(tk(1300), msg(play(3, P, m4a, 0x0B04)), tk(1300), msg(play(0, P, m4b, 0x0B05))),   # 16 slot 3 first, then slot 0
        step(tk(1300 + 3 * P), wake()),                                 # 17 last steps of slots 0, 2 and 3 on one wake: bodies in slot order
        step(tk(1500), msg(play(3, P, m4a, 0x0B06)), tk(1500), msg(play(0, P, m4b, 0x0B07))),   # 18
        step(tk(1520), msg(batch(close(3), play(3, P, m4a, 0x0B08), close(3), play(3, P, m4a, 0x0B09),
                                 close(0), play(4, P, m4a, 0x0B0A)))),  # 19 slot 3 captured twice (the second replaces: a sequence gap), slot 0, then the refusal (12)
        step(tk(1520 + P), wake()),                                     # 20 0x0B09 draws on
        step(tk(1600), msg(play(1, P, m6, 0x0B0B, 65536 // 4 - 5))),   # 21 aligned the captures run 2 bytes past 64 KiB: 5 (packed they would fit)
        step(tk(1610), msg(play(1, P, m6, 0x0B0C, 65536 // 4 - 6))),   # 22 ends at 65,534: accepted; G unchanged
    ])

    # v3-rulings — the lead's rulings on the first meeting (build C1, `C1-R1-decisions.md`), each case no earlier
    # vector reaches: R1.1 "a CLOSE that ends an open instance sets the stale mark, so that present goes whole" (in a
    # hinted batch; a CLOSE of an empty slot ends nothing); R1.3 "ease is checked on every segment; ease 2 names a
    # table whatever the verb (walked, refused 5 when bad, counted in the first read range)"; R1.4 "a mode 25 or 26
    # inside a batch or a self-test step is refused by the container's own list first, whatever its length: in a
    # batch 8 with the batch's byte, in a step 8 with the message's byte"; R1.8 "an unknown mode-26 sub (3..255):
    # length 3, else refused 1; then refused 12; no slot in the notify body"; R1.9 "RETARGET's shape rule is checked
    # right after reason 16 ... the shapes are [W], [X], [W,X] only"; R1.10 "a RETARGET overshoot that takes a level
    # out of 0..15 is clamped" (and an extent out of 0..F); R1.20 "a PLAY's own closes run in slot order; a level
    # source's width on a per-lens track is dxL on both lenses; ... the order of sends within one message is the
    # host's order".
    c = Cache2()
    solid = c.add(image2(8, 4, [15] * 32))
    q1 = c.add(prog(track(rect(0, 20, 60, 10), 4, fillseg(2, 9))))
    f3 = c.add(prog(track(rect(0, 40, 60, 10), 4, seg(FILL, 4, ease=3, kind=9))))                 # ease 3 on a FILL: 5
    t3bad = c.add(easing([1000, 2000, 4096]))                                                   # n = 3
    w3 = c.add(prog(track(rect(0, 40, 60, 10), 4, seg(WAIT, 4, ease=TABLE, table=t3bad), fillseg(1, 9))))   # n ≠ steps: 5
    tab3_bytes = easing([1000, 2000, 3000, 4096])
    tab3 = c.add(tab3_bytes)                                                                    # before g3: only its table puts it in g3's first range
    g3 = c.add(prog(track(rect(0, 60, 60, 10), 4, seg(FILL, 4, ease=TABLE, kind=9, table=tab3))))
    rA = c.add(prog(track(rect(0, 80, 200, 10), 4, drawrec(2, 0, 10, 80, dx=10, pref0=pref(0, F_SRC)),
                          drawrec(2, 0, 20, 80, dx=10, pref0=pref(0, F_SRC)))))                  # two moving segments
    rB = c.add(prog(track(rect(0, 100, 200, 10), 4, drawrec(2, solid, 10, 100, dx=10), wait(2))))   # a trailing WAIT
    rC = c.add(prog(track(rect(0, 120, 200, 10), 4, wait(2), wait(2))))                         # [W, W]
    rD = c.add(prog(track(rect(0, 140, 200, 10), 4, wait(3))))                                  # [W]
    ov = c.add(easing([900, 2300, 3500, 4300, 4620, 4600, 4420, 4096]))                          # overshoot past 4233: 0 → 15 reaches 16 and 17
    pL = c.add(prog(track(rect(0, 160, 200, 10), 0, drawrec(8, solid, 10, 163, lvl=(0, 0), ease=TABLE, table=ov,
                                                          pref0=pref(0, F_LVL0), pref1=pref(1, F_LVL1)))))
    pE = c.add(prog(track(rect(300, 160, 100, 40), 0, seg(REVEAL, 5, LINEAR, K_LEVEL, src=11, xL=310, y=165, dxL=30, dy=20,
                                                          lvl0=15, lvl1=15, opt=SLIDE | TOP, pref0=pref(0, F_DY)))))
    s0 = c.add(prog(track(rect(400, 20, 60, 10), 4, fillseg(50, 9))))
    s2 = c.add(prog(track(rect(480, 20, 60, 10), 4, fillseg(50, 10))))
    s1b = c.add(prog(track(rect(560, 20, 40, 10), 4, fillseg(50, 11))))
    s1 = c.add(prog(track(rect(450, 20, 40, 10), 4, fillseg(50, 12))))                          # meets s0's and s2's areas
    pl = c.add(prog(track((rect(20, 200, 100, 20), rect(36, 200, 100, 20)), 2,
                          seg(REVEAL, 3, LINEAR, K_LEVEL, src=12, xL=30, xR=46, y=205, dxL=30, dxR=50, dy=6, lvl0=15, lvl1=15, opt=LEFT))))
    t1b = c.add(prog(track(rect(400, 80, 40, 10), 5, fillseg(40, 7))))
    t1 = c.add(prog(track(rect(400, 60, 40, 10), 5, fillseg(1, 7))))                            # T = 1: the PLAY's present draws its last step
    st26_short, st25_short = bad(bytes([26, 0])), bad(bytes([25, 0x78]))
    rt = 2039                                                                                   # pL's RETARGET tick (t0 of the restart)
    re_ = 2500 + 2 * P + 5                                                                      # pE's RETARGET tick
    vec("v3-rulings", [
        step(*arm, *writes(c)),
        # sub 0x40, not 3: unknown on a bit-10 build too, where 3..5 are COMMIT, DISCARD, SETTLE (C2 B.2; v4-fail has sub 3)
        step(tk(1100), msg(bad(bytes([26, 0x40, 0])))),                  # 1  R1.8 an unknown sub of length 3: 12, no slot in the body
        step(tk(1110), msg(bad(bytes([26, 0x40])))),                     # 2  of length 2: 1
        step(tk(1120), msg(bad(bytes([26, 7, 1, 2, 3])))),               # 3  of length 5: 1, no slot in the body
        step(tk(1130), msg(bad(bytes([26, 0x80, 2])))),                  # 4  sub 0x80, length 3: 12, no slot
        step(flags(DRAW2), tk(1140), msg(bad(bytes([26, 0x40, 0]))), flags(DRAW2 | ENGINE)),   # 5  ENGINE not armed: 15 before the 12
        step(tk(1200), msg(batch(fill(rect(0, 220, 8, 2), 3), st25_short))),  # 6  R1.4 a short mode 25 in a batch: 8, the batch's byte
        step(tk(1210), msg(bytes([16, 0])), msg(bytes([16, 1]) + st26_short), msg(bytes([16, 1]) + st25_short), msg(bytes([16, 2]))),  # 7  short 26 and 25 in steps: 8, the message's byte
        step(tk(1300), msg(play(0, P, q1, 0x0D01))),                     # 8  R1.1
        step(tk(1300 + P), wake()),                                     # 9  its last step: the stale mark
        step(tk(1400), msg(batch(fill(rect(0, 400, 640, 4), 3), hint(400, 403)))),   # 10 whole: the mark is spent
        step(tk(1410), msg(batch(fill(rect(0, 300, 8, 8), 9), fill(rect(0, 410, 640, 2), 4), hint(410, 411)))),   # 11 rows only: level 9 stays off the lens
        step(tk(1420), msg(batch(close(0), fill(rect(0, 420, 640, 2), 5), hint(420, 421)))),   # 12 a CLOSE that ends a done instance: whole, level 9 reaches the lens
        step(tk(1430), msg(batch(fill(rect(0, 300, 8, 8), 11), close(1), fill(rect(0, 430, 640, 2), 6), hint(430, 431)))),   # 13 a CLOSE of an empty slot: rows only, 11 stays off
        step(tk(1500), msg(play(0, P, f3, 0x0D02))),                     # 14 R1.3 ease 3 on a FILL: 5
        step(tk(1510), msg(play(0, P, w3, 0x0D03))),                     # 15 ease 2 on a WAIT names a table of 3 for 4 steps: 5
        step(tk(1520), msg(play(0, P, g3, 0x0D04))),                     # 16 ease 2 on a FILL, a good table: accepted
        step(tk(1530), msg(cache_write2((tab3, tab3_bytes)))),          # 17 a write over the table: in the first range, closes (outcome 1)
        step(tk(1600), msg(play(1, P, rA, 0x0D05, P=(solid,)))),        # 18 R1.9
        step(tk(1610), msg(retarget(1, (0x7FFF,)))),                     # 19 two moving segments, the new P's walk failing too: 12 (the shape first)
        step(tk(1620), msg(play(2, P, rB, 0x0D06)), tk(1620), msg(retarget(2))),   # 20 a trailing WAIT: 12
        step(tk(1630), msg(play(3, P, rC, 0x0D07)), tk(1630), msg(retarget(3))),   # 21 [W, W]: 12
        step(tk(1640), msg(play(0, P, rD, 0x0D08)), tk(1640), msg(retarget(0))),   # 22 [W]: accepted, ordinal 1
        step(tk(1700), msg(batch(close(0xFF)))),                         # 23 every instance closed (outcome 1 for the drawing ones)
        step(tk(2000), msg(play(0, P, pL, 0x0D09, P=(0, 0)))),           # 24 R1.10 a level held at 0
        step(tk(2000 + P), wake()),                                     # 25 step 2: drawn at level 0
        step(tk(rt), msg(retarget(0, (15, 15)))),                       # 26 0 → 15 by the overshoot table: step 1 at level 3
        step(tk(rt + 3 * P), wake()),                                   # 27 step 4: 16, clamped to 15
        step(tk(rt + 4 * P), wake()),                                   # 28 step 5: 17, clamped to 15
        step(tk(rt + 7 * P), wake()),                                   # 29 step 8 = T
        step(tk(2500), msg(play(1, P, pE, 0x0D0A, P=(20,)))),            # 30 a level source sliding in, F = 20
        step(tk(2500 + 2 * P), wake()),                                 # 31 step 3: e = 12
        step(tk(re_), msg(retarget(1, (4,)))),                          # 32 F = 4 now: step 1 eases from 12 to 4 — 10, clamped to 4
        step(tk(re_ + P), wake()),                                      # 33 step 2: 9, clamped to 4
        step(tk(re_ + 4 * P), wake()),                                  # 34 step 5 = T
        step(tk(3000), msg(play(0, P, s0, 0x0D0B)), tk(3000), msg(play(2, P, s2, 0x0D0C)), tk(3000), msg(play(1, P, s1b, 0x0D0D))),   # 35 R1.20
        step(tk(3010), msg(play(1, P, s1, 0x0D0E))),                     # 36 closes slots 0, 1 and 2 in one pass in slot order: the sequences
        step(tk(3020), msg(batch(close(0xFF)))),                         # 37
        step(tk(3100), msg(play(0, P, pl, 0x0D0F))),                     # 38 a level source on a per-lens track: width dxL on both lenses
        step(tk(3100 + 2 * P), wake()),                                 # 39 T = 3
        step(tk(3200), msg(play(3, P, t1b, 0x0D10))),                    # 40
        step(tk(3210), msg(play(3, P, t1, 0x0D11))),                     # 41 closes t1b (the ui_task's body) and draws its own last step (the hook's): the host's order
    ])

    # v3-lease — ruling R1.7: the lease on the vectors' OS-tick clock is the firmware's 90,000 ticks with a signed
    # 32-bit compare (`FIRMWARE.md` §3: "the 90,000-tick lease is 87.9 s"): a message 88,000 and 89,999 ticks after
    # an acquire finds it live, one 90,000 ticks after it lapsed — across the tick's wrap too. Ruling R1.20: "the
    # direct path needs a live lease, as §5.6 words it" (§5.6: the copy hook draws only over a Damage frame it copied
    # or preserves, "`direct_active` with a live lease"): a lapse no message has noticed, then a v1 frame (which reads
    # no lease), draws no step and turns the instance done with no notify (§5.3). No panel key: the panel after a
    # present without a live lease is outside these rulings.
    c = Cache2()
    lp = c.add(prog(track(rect(100, 100, 200, 40), 3, fillseg(200, 9))))   # T = 200 at P = 128: 25,472 ticks
    a0 = 0xFFFF0000
    M32 = 0xFFFFFFFF
    rearm = lambda t: (tk(t), {"lease": "acquire"}, flags(DRAW2 | ENGINE), msg(kf), *writes(c))
    vec("v3-lease", [
        step(*rearm(a0)),                                               # 0  the deadline wraps: 24,464
        step(tk((a0 + 88000) & M32), msg(fill(rect(0, 400, 8, 2), 3))),  # 1  88,000 ticks on, across the wrap: live
        step(tk((a0 + 89999) & M32), msg(fill(rect(0, 404, 8, 2), 4))),  # 2  89,999: live
        step(tk((a0 + 90000) & M32), msg(fill(rect(0, 408, 8, 2), 5))),  # 3  90,000: lapsed (3), a release point
        step(*rearm(30000)),                                            # 4  a fresh acquire: the deadline 120,000
        step(tk(30000 + 88000), msg(fill(rect(8, 400, 8, 2), 6))),       # 5  88,000 ticks on: live (past 87,891)
        step(tk(30000 + 89999), msg(fill(rect(8, 404, 8, 2), 7))),       # 6  89,999: live
        step(tk(30000 + 90000), msg(fill(rect(8, 408, 8, 2), 8))),       # 7  90,000: lapsed (3)
        step(*rearm(130000)),                                           # 8  the deadline 220,000
        step(tk(210000), msg(play(0, 128, lp, 0x0E01))),                 # 9  would end at 235,472
        step(tk(210000 + 5 * 128), wake()),                             # 10 step 6, the lease live
        step(tk(220100), msg(copy((0, 440, 8, 2), (8, 440, 8, 2)))),     # 11 R1.20 a v1 copy after the unnoticed lapse: no step, done, no notify
        step(tk(220200), wake()),                                       # 12 nothing drawing: nothing presents
        step(tk(220300), msg(fill(rect(0, 412, 8, 2), 9))),              # 13 a v2 op notices the lapse: 3
    ], panel=False)

    # v3-rulings2 — the lead's rulings on review pass 1 (build C1, `C1-R2-decisions.md` §B, §C), each case no earlier
    # vector reaches. B-N13: "every close of an open instance sets the stale mark (CLOSE, a PLAY's own closes, a live
    # mode 6's closes, a cache write that meets an instance)" — a cache write that meets a drawing instance, then a
    # hinted batch with nothing else drawing (the panel still shows step 1 there; whole, it shows END); the same over
    # a done instance (a level written outside the hint reaches the lens only when the batch goes whole); a live
    # keyframe inside a hinted batch closing a drawing instance. R1.9's shapes "[W], [X], [W,X] only": two
    # three-segment tracks, [W, X, W] and [W, W, X], refused 12. R1.10's clamp below 0: a RETARGET from level 15 to
    # level 0 by an overshooting table (§5.4 `v(j) = v0 + ((D·E[j] + 2048) >> 12)`: steps 4 to 7 fall to −1 or −2,
    # clamped to 0). R1.20's direct path with a live lease, the panel compared this time: a v1 frame 90,001 ticks
    # after the acquire while an instance draws (`C1-R2-decisions.md` §A: "the lapsed direct path's whole refresh
    # stands as built"). No extent-below-0 step: no accepted message reaches one (§5.5's value check bounds the
    # program's own path from 0, and a restart's extent stays between it and its end — the stage's report).
    c = Cache2()
    solid = c.add(image2(8, 4, [15] * 32))
    mv_bytes = prog(track(rect(0, 20, 200, 10), 4, drawrec(4, solid, 10, 22, dx=120)))      # step 1 at x 40, END at x 130
    mv = c.add(mv_bytes)
    t1_bytes = prog(track(rect(300, 20, 60, 10), 5, fillseg(1, 7)))                          # T = 1
    t1 = c.add(t1_bytes)
    kd = c.add(prog(track(rect(0, 60, 200, 10), 4, drawrec(4, solid, 10, 62, dx=120))))
    r3a = c.add(prog(track(rect(0, 100, 200, 10), 4, wait(2), drawrec(2, solid, 10, 102, dx=40), wait(2))))   # [W, X, W]
    r3b = c.add(prog(track(rect(0, 120, 200, 10), 4, wait(2), wait(2), drawrec(2, solid, 10, 122, dx=40))))   # [W, W, X]
    ov = c.add(easing([900, 2300, 3500, 4300, 4620, 4600, 4420, 4096]))                          # 15 → 0: 12 7 2 −1 −2 −2 −1 0
    # a source of mixed levels: at level 0 (clamped) every pixel draws 0; a level of −1 or −2 taken as an options byte
    # would set §2's inverse and transparent bits and draw 15 − c (a solid 15 source draws 0 either way, unseen)
    mixed = c.add(image2(8, 4, pattern(8, 4, 43)))
    lv = c.add(prog(track(rect(0, 160, 200, 10), 0, drawrec(8, mixed, 10, 163, lvl=(15, 15), ease=TABLE, table=ov,
                                                          pref0=pref(0, F_LVL0), pref1=pref(1, F_LVL1)))))
    kf7 = keyframe(pattern(W, H, 7))
    c2 = Cache2()
    lp = c2.add(prog(track(rect(100, 300, 200, 40), 3, fillseg(200, 9))))  # T = 200 at P = 128: 25,472 ticks
    rt = 2039                                                             # lv's RETARGET tick (t0 of the restart)
    ta = 300000                                                           # the last acquire: its deadline ta + 90,000
    vec("v3-rulings2", [
        step(*arm, *writes(c)),
        step(tk(1100), msg(play(0, P, mv, 0x0F01))),                     # 1  B-N13 step 1 drawn (x 40), END in the shadow
        step(tk(1105), msg(cache_write2((mv, mv_bytes)))),               # 2  a write that meets it: closed (outcome 1), the stale mark
        step(tk(1110), msg(batch(fill(rect(0, 440, 640, 2), 5), hint(440, 441)))),   # 3  nothing drawing: whole, the lens shows END at x 130
        step(tk(1200), msg(play(1, P, t1, 0x0F02))),                     # 4  T = 1: the PLAY's present draws its last step (A.12's mark)
        step(tk(1210), msg(batch(fill(rect(0, 444, 640, 2), 6), hint(444, 445)))),   # 5  whole: the mark is spent
        step(tk(1220), msg(batch(fill(rect(0, 300, 8, 8), 9), fill(rect(0, 448, 640, 2), 7), hint(448, 449)))),   # 6  rows only: level 9 stays off the lens
        step(tk(1230), msg(cache_write2((t1, t1_bytes)))),               # 7  a write that meets the done instance: closed, no notify, the mark
        step(tk(1240), msg(batch(fill(rect(0, 452, 640, 2), 8), hint(452, 453)))),   # 8  whole: level 9 reaches the lens
        step(tk(1300), msg(play(0, P, kd, 0x0F03))),                     # 9
        step(tk(1305), msg(batch(kf7, hint(0, 1)))),                     # 10 a live keyframe in a hinted batch closes it (outcome 1): whole
        step(tk(1400), msg(play(1, P, r3a, 0x0F04)), tk(1400), msg(retarget(1))),   # 11 R1.9 [W, X, W]: 12
        step(tk(1410), msg(play(2, P, r3b, 0x0F05)), tk(1410), msg(retarget(2))),   # 12 [W, W, X]: 12
        step(tk(1420), msg(batch(close(0xFF)))),                         # 13 both closed (outcome 1 each)
        step(tk(2000), msg(play(0, P, lv, 0x0F06, P=(15, 15)))),         # 14 R1.10 a level held at 15
        step(tk(2000 + P), wake()),                                     # 15 step 2: drawn at level 15
        step(tk(rt), msg(retarget(0, (0, 0)))),                         # 16 15 → 0 by the overshoot table: step 1 at level 12
        step(tk(rt + 3 * P), wake()),                                   # 17 step 4: −1, clamped to 0
        step(tk(rt + 4 * P), wake()),                                   # 18 step 5: −2, clamped to 0
        step(tk(rt + 7 * P), wake()),                                   # 19 step 8 = T: 0
        step(tk(ta), {"lease": "acquire"}, flags(DRAW2 | ENGINE), msg(kf), *writes(c2)),   # 20 a fresh acquire
        step(tk(ta + 80000), msg(play(0, 128, lp, 0x0F07))),             # 21 would end at ta + 105,472
        step(tk(ta + 80000 + 5 * 128), wake()),                         # 22 step 6, the lease live
        step(tk(ta + 90001), msg(copy((0, 440, 8, 2), (8, 440, 8, 2)))),  # 23 R1.20 a v1 copy 90,001 ticks on: no step, done, no notify
        step(tk(ta + 90100), wake()),                                   # 24 nothing drawing: nothing presents
        step(tk(ta + 90200), msg(fill(rect(0, 412, 8, 2), 9))),          # 25 a v2 op notices the lapse: 3
    ])

    # v3-rulings3 — review pass 2's two inputs (build C1, `C1-R5-decisions.md` §B B-N7; `C1-R4-decisions.md` item 3).
    # B-N7: R1.4 "a mode 25 or 26 inside a batch or a self-test step is refused by the container's own list first,
    # whatever its length: in a batch 8 with the batch's byte, in a step 8 with the message's byte" — a mode 26 inside a
    # batch inside a self-test step is both at once, and no ruling or vector says which list and which length check
    # come first there: a short one (one byte: 1 by its own length) and a CLOSE of its own length (3 B), each after a
    # fill in the batch. R4 item 3: decision A.12's stale mark at the direct path's latch (§5.3: "the present after an
    # instance's last step marks the panel stale"; A.12: "the present that draws an instance's last step sets it, so
    # the next present goes whole") — a PLAY of a 2-step program; at step 2's due time a top-level fill inside its area,
    # whose own present draws step 2 = T over the fill on the direct path (the copy hook's latch); then a hinted batch
    # elsewhere, whole only if that present set the mark (the fill reaches the lens: the panel equals the shadow; rows
    # only, the lens keeps step T over it); then a second, the mark spent: rows only (level 13 stays off the lens).
    c = Cache2()
    p2 = c.add(prog(track(rect(200, 200, 120, 40), 4, fillseg(2, 11))))  # T = 2: step T paints the area 11
    vec("v3-rulings3", [
        step(*arm, *writes(c)),
        step(tk(1100), msg(bytes([16, 0])), msg(bytes([16, 1]) + batch(fill(rect(0, 380, 8, 2), 3), bad(bytes([26])))),
             msg(bytes([16, 2]))),                                     # 1  B-N7 a one-byte mode 26 in a batch in a step
        step(tk(1110), msg(bytes([16, 0])), msg(bytes([16, 1]) + batch(fill(rect(8, 380, 8, 2), 4), close(1))),
             msg(bytes([16, 2]))),                                     # 2  a CLOSE of its own length in a batch in a step
        step(tk(1200), msg(play(0, P, p2, 0x1001))),                     # 3  R4.3 step 1 drawn by the PLAY's present
        step(tk(1200 + P), msg(fill(rect(220, 210, 40, 20), 9))),        # 4  at step 2's due time: the fill's present draws step T over it
        step(tk(1300), msg(batch(fill(rect(0, 440, 640, 2), 5), hint(440, 441)))),   # 5  whole if the latch set the mark: level 9 reaches the lens
        step(tk(1310), msg(batch(fill(rect(0, 300, 8, 8), 13), fill(rect(0, 444, 640, 2), 6), hint(444, 445)))),   # 6  the mark spent: rows only
    ])

    for vec_ in v:
        vec_["contract"] = 2                                            # §5.1: added ops and bits do not bump the contract
        vec_["start"] = "zero"
        vec_["features"] = [FEATURES_C1, FEATURES_C2, FEATURES_C3, FEATURES_C4] + V7_SETS   # C2 B.2, C3 E.4 A16, §8.10, §12.13: build-neutral, run at each
    return v

# ---- C2: local input (`FIRMWARE.md` §6; build C2's spec §3 DV and §4, `C2-decisions.md` B.2, B.7) ---------------
# Written from §6.2-§6.6 and §6.10 alone. The vector form adds (§6.10, §9): the op {"input": [devType, eventId,
# value]} — the record through the hook on both lenses, {"input": …, "only": "L"} on LEFT alone (a dropped inter-lens
# answer) — after a `tick` op in its step; the op {"page": on} (true: the EvenHub page in front, false: a stock page);
# a vector's "features" as a list of the builds it answers alike on (v3 since C2); and the expectations "N" (115
# bodies too), "K" (the stock dispatcher's calls per lens in the step), the C's to fill. Every v4 vector sets the page
# explicitly in its first step, so none depends on a harness's default.
BIND = 0x0010                              # §6.8 flag bit 4
FEATURES_C2 = 0x5FF                        # §6.8: C1's 0x1ff plus bit 10 (bit 9, the link item, still out)
FEATURES_C3 = 0xDFF                        # §7.9: C2's 0x5ff plus bit 11 (the v3/v4 sets answer alike on it, §7.13)
FEATURES_C4 = 0x3DFF                       # §8.7: C3's 0xdff plus bit 12 ROWS and bit 13 PULSE (bit 9 still out); §8.10: every
                                           # v3–v5 vector answers on a C4 build exactly as on C3, so each lists it
FEATURES_C5A = 0xFDFF                      # §12.10, §12.13: C4's 0x3dff plus bit 14 (FLOW, the profile, the vacate, §12.8)
                                           # and bit 15 (the squeeze) — the fork's first §12 build
FEATURES_C5B = 0x1FDFF                     # §12.13: with bit 16 (BURN) too
FEATURES_C5 = 0x3FDFF                      # §12.10: a build with all four §12 bits (14–17)
FEATURES_C5F = 0x13FDFF                     # §12.10: 0x11fdff with bit 17 (the fall) — the set a build with bit 17 reports;
                                           # every file of vectors/ but six answers on it as stored (the fork's host build, its
                                           # filter off), so every list names it but those six (NO_BIT14, three v7, -c5d)
FEATURES_C5D = 0x11FDFF                    # §12.13 (the lead, D60 (3)): 0x1fdff with bit 20 (decay, §14) — the image planned for
                                           # his glasses: every file of vectors/ but five and the fall's answers on it as stored (the
                                           # fork's host build, its filter off), so every list names it but those five (NO_BIT14,
                                           # three v7) and the fall's (V7_FALL_SETS: model 3 is refused without bit 17, §12.10)
V7_SETS = [FEATURES_C5A, FEATURES_C5B, FEATURES_C5D, FEATURES_C5F, FEATURES_C5]   # §12.13: the sets every v7 input carries, added to every v3–v6 list
V7_BURN_SETS = [FEATURES_C5B, FEATURES_C5D, FEATURES_C5F, FEATURES_C5]   # AK1b-1: a v7 input that holds BURN — the builds with bit 16 (§12.6)
V7_FALL_SETS = [FEATURES_C5F]              # a v7 input that holds model 3 (§12.7): the build with bit 17
V7_NOFALL_SETS = [FEATURES_C3, FEATURES_C4, FEATURES_C5A, FEATURES_C5B, FEATURES_C5D]   # `-c5d`: model 3 on the builds without bit 17 (5)
V7_DECAY_SETS = [FEATURES_C5D, FEATURES_C5F]   # §14.11: a v7 input that takes the backdrop 0x22 — the builds with bit 20 (§14.9)
FEATURES_C5T = 0x17FDFF                    # §13.10 (ruled): 0x13fdff with bit 18 (TILES) — the set a TILES build reports
V7_TILES_SETS = [FEATURES_C5T]             # a v7 input that holds TILES (§13.3): the build with bit 18 (verb 9 is 5 without it)
FEATURES_C5L = 0x1FFDFF                    # §13.10: 0x17fdff with bit 19 (LINES) — the set a build with both bits reports
V7_LINES_SETS = [FEATURES_C5L]             # a v7 input that holds LINES (§13.8), or TILES with its streak, overlay or bolt column
V7_NOLINES_SETS = [FEATURES_C5A, FEATURES_C5B, FEATURES_C5D, FEATURES_C5F, FEATURES_C5, FEATURES_C5T]   # `-c5t`: the verbs refused on the builds without bit 19 (5)
FEATURES_ROWSCALE = 0x61FFDFF              # §8.10: 0x1ffdff with bits 25 (ROWS' scale) and 26 (BEATS) — the first build that reports them
V7_SCALE_SETS = [FEATURES_ROWSCALE]        # a v7 input that holds ROWS' scale (§8.5): the build with bit 25
V7_NOSCALE_SETS = V7_NOLINES_SETS + [FEATURES_C5L]   # `v7-rows-scale-c5f`: opt bit 0 on the builds without bit 25 (5)
FEATURES_NX = 0x61FFDFF                    # §8.7, §8.10: 0x1ffdff with bit 25 (`scale`) and bit 26 (BEATS) — the next image's word
V8_SETS = [FEATURES_NX]                    # §8.10: a v8 input (BEATS, §8.6) lists the word of the first build that holds it alone
V8_NONE_SETS = [FEATURES_C4] + V7_SETS + [FEATURES_C5T, FEATURES_C5L]   # `v8-beats-none`: the builds with bit 13 (it arms flag bit 7) and without bit 26
NO_BIT14 = ("v5-pieces-old", "v5-shrink")  # §12.13: each sends `src` 16 as a refused value bit 14 defines: they keep the
                                           # sets of the builds without bit 14 (a v7 input carries the refusal with 0x12)
TAP, DOUBLE, LONG, UP, DOWN, PRESS, RELEASE = 0, 1, 3, 4, 5, 0xD, 0xE    # §6.1 stock's event ids (4 UPROLL, 5 DOWNROLL)
TOUCH_L, TOUCH_R, RING, ANY = 0, 1, 4, 0xFF                              # §6.1 devTypes; 0xFF a scroll entry's "any" (§6.3)
NONE = 0xFFFF                              # §6.3 LIST's "none"; a tap entry's prog for the report-only form
K_ARG, K_ITEM, K_PITCH = 0, 1, 2           # §6.2 step 9: arg · the item table at c' + arg · c' × pitch + arg
M32 = 0xFFFFFFFF
PAST = 0x4000                              # off4 of byte 65,536: just past the 64 KiB cache every v4 vector allocates

def bind_set(entry, dev, ev, lst, stp, slot, period, prog4, params=()):
    """Mode 27 SET (§6.3): entry devType eventId list u8 · step s8 · slot period u8 · prog u16 · 4 × {kind u8, arg s16}."""
    pr = list(params) + [(0, 0)] * (4 - len(params))
    assert len(pr) == 4 and -128 <= stp <= 127
    return (bytes([27, 0, entry, dev, ev, lst, stp & 0xFF, slot, period]) + u16(prog4)
            + b"".join(bytes([k]) + s16(a) for k, a in pr))
def bind_clear(entry): return bytes([27, 1, entry])                   # §6.3 sub 1: 1 B (0xFF every entry)
def bind_list(lst, items, count, shift, pitch, mark):                 # §6.3 sub 2: 10 B
    return bytes([27, 2, lst]) + u16(items) + u16(count) + s16(shift) + s16(pitch) + bytes([mark])
def commit(slot, S, lst, cursor, prog4, P=()):                        # §6.5 mode 26 sub 3: 16 B
    return bytes([26, 3, slot]) + u16(S) + bytes([lst]) + u16(cursor) + u16(prog4) + _p4(P)
def discard(slot, S, lst, cursor): return bytes([26, 4, slot]) + u16(S) + bytes([lst]) + u16(cursor)          # sub 4: 6 B
def settle(slot, S, lst, cursor, age): return bytes([26, 5, slot]) + u16(S) + bytes([lst]) + u16(cursor) + u16(age)   # sub 5: 8 B
def vscale(off4, x, y, options, Hh): return bytes([28]) + u16(off4) + s16(x) + s16(y) + bytes([options]) + u16(Hh)    # §6.6: 9 B
def vscale_pair(off4, xL, xR, y, options, Hh):                        # §6.6 `0x9C` per lens: 11 B
    return bytes([0x9C]) + u16(off4) + s16(xL) + s16(xR) + s16(y) + bytes([options]) + u16(Hh)
def inp(dev, ev, value=0, only=None):
    d = {"input": [dev, ev, value]}
    if only: d["only"] = only
    return d
def page(on): return {"page": bool(on)}

class Seq:
    """The S a lens takes at each matched event (§6.2 step 4), counted by the vector's author only to address a
    COMMIT, DISCARD or SETTLE — an input of the vector, never an expectation."""
    def __init__(self): self.n = 0
    def fire(self): self.n = (self.n + 1) & 0xFFFF; return self.n

A0, A1 = rect(100, 100, 120, 80), rect(300, 100, 120, 80)   # the bands of lists 0 and 1 (slots 0 and 1)
MEET0 = rect(200, 150, 60, 20)                             # meets A0 and not A1

def c2_fixture():
    """The cache the v4 vectors share: a strip of 8 rows at pitch 10, 8 item records and their table, a press bar,
    the programs Main's shapes stand for (a pan of T 6 and a press of T 3, `C2-decisions.md` B.10), phone programs
    and the malformed ones the refusals name."""
    class F: pass
    f, c = F(), Cache2()
    f.rows_bytes = image2(120, 80, pattern(120, 80, 401)); f.rows = c.add(f.rows_bytes)
    f.items = [c.add(image2(40, 10, pattern(40, 10, 410 + i))) for i in range(8)]
    f.itab = c.add(b"".join(u16(o) for o in f.items))                         # §6.3: count u16 off4 entries
    f.bar = c.add(image2(120, 10, [15] * 1200))
    f.pan0_bytes = prog(track(A0, 2, drawrec(6, f.rows, 100, 0, lvl=(4, 15), pref0=pref(0, F_Y))))   # y = P0
    f.pan0 = c.add(f.pan0_bytes)
    f.pan1 = c.add(prog(track(A1, 3, drawrec(6, f.rows, 300, 0, lvl=(4, 15), pref0=pref(0, F_Y)))))
    f.itemp = c.add(prog(track(A1, 3, drawrec(6, 0, 300, 110, lvl=(4, 15), pref0=pref(0, F_SRC)))))  # src = P0
    f.press0 = c.add(prog(track(A0, 2, drawrec(3, f.bar, 100, 0, lvl=(6, 15), pref0=pref(0, F_Y)))))
    f.ph0 = c.add(prog(track(A0, 7, fillseg(8, 11))))                          # phone programs: slot 0's band,
    f.ph2 = c.add(prog(track(MEET0, 5, fillseg(8, 9))))                        # an area meeting it,
    f.ph3 = c.add(prog(track(rect(0, 300, 60, 20), 6, fillseg(8, 12))))         # one apart
    f.lvlp = c.add(prog(track(A0, 2, drawrec(4, f.rows, 100, 100, pref0=pref(0, F_LVL1)))))   # lvl1 = P0
    f.srcp = c.add(prog(track(A0, 2, drawrec(4, 0, 100, 100, pref0=pref(0, F_SRC), pref1=pref(1, F_LVL1)))))
    f.offl16 = c.add(prog(track(rect(600, 40, 100, 40), 2, drawrec(4, f.rows, 600, 40, lvl=(15, 16)))))
    f.nonel16 = c.add(prog(track(rect(100, 100, 60, 40), 3, drawrec(4, f.rows, 100, 100)),
                           track(rect(250, 100, 60, 40), BD_NONE, drawrec(4, f.rows, 250, 100, lvl=(15, 16)))))
    f.selfbd = c.add(prog(track(rect(0, 300, 40, 20), BD_SELF, wait(4))))
    f.selfdraw = c.add(prog(track(rect(0, 300, 40, 20), 2, drawself(4, 0, 300))))
    f.v2prog = c.add(prog(track(A0, 2, drawrec(4, f.rows, 100, 100)), version=2, bad=True))
    return c, f

def vectors_v4(kf):
    """The C2 set (`FIRMWARE.md` §6.10, spec §4): every vector carries "panel" and features 0x5ff; every input, engine
    message and wake follows a `tick` op in its step. Only `v4-vscale` has a self-test form."""
    v = []
    P = 34                                                        # §6.9's starting P
    full = DRAW2 | ENGINE | BIND
    kf7 = keyframe(pattern(W, H, 7))
    def writes(c): return [msg(m) for m in c.messages()]
    def vec(name, steps): v.append({"name": name, "steps": steps})
    def arm(c, t=1000, frame=True, fl=full):
        return step(tk(t), {"lease": "acquire"}, flags(fl), page(True), *([msg(kf)] if frame else []), *writes(c))
    def up_e(f, e=0, arg=100, lst=0, slot=0, prog4=None):        # a scroll entry: id 4, step +1, y = c' × pitch + arg
        return bind_set(e, ANY, UP, lst, 1, slot, P, f.pan0 if prog4 is None else prog4, [(K_PITCH, arg)])
    def dn_e(f, e=1, arg=100, lst=0, slot=0, prog4=None):        # id 5, step −1
        return bind_set(e, ANY, DOWN, lst, -1, slot, P, f.pan0 if prog4 is None else prog4, [(K_PITCH, arg)])
    def tap_e(prog4, e=2, arg=100): return bind_set(e, RING, TAP, 0, 0, 0, P, prog4, [(K_PITCH, arg)])
    def table(f, t=1010, mark=1): return step(tk(t), msg(bind_list(0, f.itab, 8, 0, 10, mark)), msg(up_e(f)), msg(dn_e(f)))
    def pan_p(cur): return (10 * cur + 100,)                    # the P a COMMIT names for pan0 at a cursor (pitch 10, arg 100)
    def fire_at(t, *ops): return [step(tk(t), *ops), step(tk(t), wake())]   # an input, then the wake that draws step 1
    probe = lambda f, mark=9: msg(bind_list(0, f.itab, 8, 0, 10, mark))     # claims the word: a refusal exit that kept it reads 14 here

    # v4-bind — §6.2 step 2 "BIND armed, `bind_live` set, and an entry matching the record — id 4 or 5 against a scroll
    # entry (devType any), or id 0 with devType 4 against a tap entry — the lowest-numbered matching entry. Otherwise
    # the stock call, no report"; step 3 "The EvenHub page in front. Otherwise the stock call, no report"; step 4 "every
    # matched event on the EvenHub page takes one [S]" (the first fire's S 1 shows that nothing before it took one);
    # §6.4 "it writes nothing into the shadow"; §6.3 SET "Two shapes only: a scroll entry — eventId 4 or 5, devType
    # 0xFF (any), step ≠ 0; a tap entry — eventId 0, devType 4 (the ring), step 0. Anything else is refused 12. A tap
    # entry whose prog is 0xFFFF ... is report-only ...; its period and parameters are checked as any SET's" (D0);
    # "One slot per list: an entry whose list another entry binds to a different slot is refused 12"; the check order
    # "length (1; SET 23 B, CLEAR 3 B, LIST 12 B ...; an unknown sub, 3..255, must be 3 B) → ... → values (12: every
    # range in the table above, the two entry shapes, one slot per list; an unknown sub here) → ... SET: the program
    # record's own structure ... and no track's backdrop or segment `self` (5); ... a scroll entry naming 0xFFFF fails
    # this check (5)"; "A refused mode 27 changes nothing"; "The mode byte's high bit is ignored". The refused
    # scroll-shaped SETs name entries 0..5, below the entries that fire later: one that wrote would take the match.
    c, f = c2_fixture()
    refused = [
        bind_set(0, ANY, DOUBLE, 0, 1, 0, P, f.pan0),            # id 1 as a scroll entry: 12
        bind_set(0, RING, DOUBLE, 0, 0, 0, P, f.press0),         # id 1 as a tap entry: 12
        bind_set(0, RING, LONG, 0, 0, 0, P, f.press0),           # id 3: 12
        bind_set(0, ANY, PRESS, 0, 1, 0, P, f.pan0),             # 0xD: 12
        bind_set(0, RING, RELEASE, 0, 0, 0, P, f.press0),        # 0xE: 12
        bind_set(0, RING, UP, 0, 1, 0, P, f.pan0),               # id 4 with devType 4, not 0xFF: 12
        bind_set(0, TOUCH_L, DOWN, 0, -1, 0, P, f.pan0),         # id 5 with devType 0: 12
        bind_set(0, ANY, UP, 0, 0, 0, P, f.pan0),                # id 4 with step 0: 12
        bind_set(1, TOUCH_R, TAP, 0, 0, 0, P, f.press0),         # id 0 with devType 1: 12
        bind_set(1, ANY, TAP, 0, 0, 0, P, f.press0),             # id 0 with devType 0xFF: 12
        bind_set(1, RING, TAP, 0, 1, 0, P, f.press0),            # id 0 with step 1: 12
        bind_set(8, ANY, UP, 0, 1, 0, P, f.pan0),                # entry 8: 12
        bind_set(0, ANY, UP, 4, 1, 0, P, f.pan0),                # list 4: 12
        bind_set(0, ANY, UP, 0, 1, 4, P, f.pan0),                # slot 4: 12
        bind_set(0, ANY, UP, 0, 1, 0, 15, f.pan0),               # period 15: 12
        bind_set(0, ANY, UP, 0, 1, 0, 129, f.pan0),              # period 129: 12
        bind_set(0, ANY, UP, 0, 1, 0, P, f.pan0, [(K_PITCH, 100), (3, 0)]),   # a kind 3: 12
        bind_set(0, ANY, UP, 0, 1, 1, P, f.pan0),                # list 0, which entry 7 binds to slot 0, in slot 1: 12
        bind_set(1, RING, TAP, 0, 0, 2, P, NONE),                # a tap entry shares its list's slot: 12
        bind_set(0, ANY, UP, 0, 1, 0, P, NONE),                  # a scroll entry naming 0xFFFF: 5 (D0)
        bind_set(2, RING, TAP, 0, 0, 0, 15, NONE),               # report-only, period 15: 12 (D0)
        bind_set(2, RING, TAP, 0, 0, 0, 129, NONE),              # report-only, period 129: 12
        bind_set(2, RING, TAP, 0, 0, 0, P, NONE, [(3, 0)]),      # report-only, a kind 3: 12
        bind_set(0, ANY, UP, 0, 1, 0, P, f.v2prog),              # a program of version 2: 5
        bind_set(0, ANY, UP, 0, 1, 0, P, f.selfbd),              # a track's backdrop `self`: 5
        bind_set(0, ANY, UP, 0, 1, 0, P, f.selfdraw),            # a DRAW of `self`: 5
        bind_set(0, ANY, UP, 0, 1, 0, P, PAST),                # a program past the cache: 5
        bind_set(8, ANY, UP, 0, 1, 0, P, f.v2prog),              # entry 8 and a bad program: 12 before 5
        bad(bind_set(0, ANY, UP, 0, 1, 0, P, f.pan0)[:-1]),      # 22 B: 1
        bad(bind_set(8, ANY, UP, 0, 1, 0, P, f.pan0) + b"\0"),   # 24 B and entry 8: 1 before 12
        bad(bind_clear(0)[:-1]), bad(bind_clear(8) + b"\0"),     # CLEAR of 2 B, of 4 B: 1
        bind_clear(8),                                           # CLEAR entry 8: 12
        bad(bytes([27, 3, 0])), bad(bytes([27, 0x80, 0])),       # unknown subs of 3 B: 12
        bad(bytes([27, 3, 0, 0])), bad(bytes([27, 0xFF])),       # of 4 B, of 2 B: 1
    ]
    st = [arm(c, fl=DRAW2 | ENGINE),                                                       # 0  BIND not armed
          step(tk(1100), inp(RING, UP), inp(TOUCH_L, DOWN, 30), inp(RING, TAP)),           # 1  not armed: the stock call (K 3), no 115
          step(tk(1110), flags(full), inp(RING, UP), inp(TOUCH_R, DOWN, 30), inp(RING, TAP)),   # 2  armed, `bind_live` 0: the same
          step(tk(1120), msg(bind_list(0, f.itab, 8, 0, 10, 1)), msg(dn_e(f, e=7))),       # 3  the table: list 0, one entry (7, id 5)
          step(tk(1130), inp(RING, UP), inp(RING, TAP), inp(TOUCH_R, DOUBLE), inp(RING, LONG), inp(TOUCH_L, TAP))]   # 4  no entry matches: K 5, no 115
    st += [step(tk(1200 + i), msg(m)) for i, m in enumerate(refused)]                     # 5..  each refused, nothing written
    t = 1300
    st += [
        step(tk(t), msg(bytes([0x9B]) + bind_list(0, f.itab, 8, 0, 10, 2)[1:])),           # the mode byte's high bit ignored: a LIST (mark 2)
        step(tk(t + 10), msg(up_e(f, e=6)), msg(tap_e(NONE))),                              # entry 6 (id 4) and the report-only tap entry: taken
        step(tk(t + 20), msg(up_e(f, e=5, lst=1, slot=1)), msg(up_e(f, e=5, lst=1, slot=2))),   # one slot per list counts OTHER entries: a re-SET of the only entry on list 1 to slot 2 is taken
        step(tk(t + 30), msg(bind_clear(5))),
        step(tk(t + 40), page(False), inp(RING, UP), inp(TOUCH_L, DOWN, 30), inp(RING, TAP)),   # a stock page in front: the stock call, no S, no 115
        step(tk(t + 50), page(True), inp(TOUCH_R, UP, 40)),                                # S 1: entry 6 (field 4; devType 1 matches "any"), c' 1
        step(tk(t + 50), wake()),                                                          # step 1 on the panel; the shadow unchanged (L, R as before)
        step(tk(t + 60), msg(up_e(f, e=4, arg=60))),                                       # a lower entry for id 4
        step(tk(t + 70), inp(RING, UP)), step(tk(t + 70), wake()),                         # S 2: the lowest matching entry, 4 (P0 = 2 × 10 + 60)
        step(tk(t + 80), inp(TOUCH_L, DOWN, 30)), step(tk(t + 80), wake()),                # S 3: entry 7 (id 5, step −1), c' 1
        step(tk(t + 90), msg(bind_clear(4))),
        step(tk(t + 100), inp(RING, UP)), step(tk(t + 100), wake()),                       # S 4: entry 6 again, c' 2
        step(tk(t + 110), msg(bind_clear(0xFF))),                                          # every entry; the lists stay
        step(tk(t + 120), inp(RING, UP), inp(TOUCH_L, DOWN, 30), inp(RING, TAP)),          # no entry: the stock call, no 115
        step(tk(t + 130), msg(up_e(f, e=3))), step(tk(t + 140), inp(RING, UP)),             # S 5, c' 3: the list kept its cursor across CLEAR 0xFF
    ]
    vec("v4-bind", st)

    # v4-edge — §6.2 step 9 "The new cursor c' = cursor + step (step 0 for a tap). Outside 0..count−1 → edge (§6.4).
    # The parameters: Pi = arg (kind 0) · the item table's entry at c' + arg (kind 1; no table, or c' + arg outside
    # 0..count−1 → edge) · c' × pitch + arg (kind 2, computed in s32; outside s16 → refused 12)"; §6.4 "The staged
    # edge: ... nothing is drawn (no bounce ...), the cursor stays, the report says `edge`"; §6.5 field 5 "1 edge" and
    # "fields 10–14 only for outcome drew and reason 17". An edge exits before the close set: an open local draws on.
    c, f = c2_fixture()
    st = [arm(c), step(tk(1010), msg(bind_list(0, f.itab, 3, 0, 10, 1)), msg(up_e(f)), msg(dn_e(f)))]
    st += [step(tk(2000), inp(RING, DOWN)), step(tk(2000), wake())]                       # 2  c' −1: edge, the cursor 0 (field 8); nothing drawn
    st += fire_at(2100, inp(RING, UP)) + fire_at(2200, inp(TOUCH_R, UP, 40))              # 4..7  c' 1, c' 2 (the last row)
    st += [step(tk(2250), inp(RING, UP)),                                                 # 8  c' 3 = count: edge, the cursor stays 2
           step(tk(2200 + 2 * P), wake())]                                                # 9  the local of c' 2 draws on: step 3
    # kind 1 (entries 0 and 1 move to list 1, slot 1): the item at c' + arg
    st += [step(tk(3000), msg(bind_list(1, f.itab, 4, 0, 10, 2)),
                msg(bind_set(0, ANY, UP, 1, 1, 1, P, f.itemp, [(K_ITEM, 0)])),
                msg(bind_set(1, ANY, DOWN, 1, -1, 1, P, f.itemp, [(K_ITEM, 2)])))]
    st += fire_at(3100, inp(RING, UP)) + fire_at(3200, inp(RING, UP)) + fire_at(3300, inp(RING, UP))   # c' 1, 2, 3: items 1..3
    st += [step(tk(3400), inp(RING, DOWN)),                                               # c' 2, the item at 2 + 2: past the list: edge, the cursor 3
           step(tk(3500), msg(bind_set(1, ANY, DOWN, 1, -1, 1, P, f.itemp, [(K_ITEM, -3)])), inp(RING, DOWN)),   # c' 2, item −1: edge
           step(tk(3600), msg(bind_set(1, ANY, DOWN, 1, -1, 1, P, f.itemp, [(K_ITEM, 0)])),
                msg(bind_list(1, NONE, 4, 0, 10, 3)), inp(RING, DOWN)),                   # no item table: edge
           step(tk(3650), wake())]                                                        # the local of c' 3 at T (due 3470): the edges closed nothing
    # kind 2 in s32, refused 12 outside s16 (entries 0 and 1 back on list 0, slot 0; pitch ±20000)
    st += [step(tk(4000), msg(bind_list(0, NONE, 8, -2, 20000, 4)), msg(up_e(f, arg=12767)), msg(dn_e(f, arg=7231)))]   # cursor 0
    st += fire_at(4100, inp(RING, UP))                                                    # c' 1: 32,767 drew (cursor 1)
    st += [step(tk(4200), msg(up_e(f, arg=-7232)), inp(RING, UP))]                        # c' 2: 32,768: 12, the cursor stays 1
    st += fire_at(4300, msg(up_e(f, arg=-7233)), inp(RING, UP))                           # c' 2: 32,767 drew (cursor 2)
    st += [step(tk(4400), msg(bind_list(0, NONE, 8, 0, -20000, 5)), msg(up_e(f, arg=27232)), inp(RING, UP)),   # c' 3: −32,768 drew
           step(tk(4500), inp(RING, UP)),                                                 # c' 4: −52,768: 12
           step(tk(4600), inp(RING, DOWN)),                                               # c' 2: −40,000 + 7,231 = −32,769: 12
           step(tk(4700), wake())]
    vec("v4-edge", st)

    # v4-commit — §6.5 COMMIT "PLAY's close pass over the other slots (instances whose areas meet); END(prog, P) into
    # the shadow, always, and RIGHT's CRC of the areas right after it; in its slot: the local instance tagged S becomes
    # ordinary (§6.4), a local one tagged newer ((int16_t)(tag − S) > 0) is left drawing, anything else is closed
    # (outcome 1 if drawing); the list's cursor := COMMIT's cursor only if S is that list's newest fire; one 114
    # outcome 3; presents; a close or an adoption sets the stale mark"; §6.4 "a drawing one runs on to step T and sends
    # its own outcome-0 body; a holding one turns done, no body"; "114 gains outcome 3 ... 6 and 7 the adopted local
    # instance's steps drawn and passed over so far (0 and 0 when none was adopted) ... carrying the COMMIT's CRC"; the
    # check order "the container's list (8) → no shadow (4) → length (1) → the lease (3) → the engine's busy word (14)
    # → DRAW2 (9) → ENGINE (15; BIND is not checked) → values (12: slot 0..3 ...; list 0..3 ...; a named list's cursor
    # below its count) → COMMIT only: the program walk (5; `self` 5) → areas (2) → a `none` backdrop's area (2) → step
    # values (12)". 4 and 14 reach no vector (C1's A.6; nothing holds the word between two host messages): host pins.
    c, f = c2_fixture(); s = Seq()
    st = [arm(c), step(tk(1010), msg(bind_list(0, f.itab, 8, 0, 10, 1)), msg(up_e(f)), msg(dn_e(f)),
                       msg(bind_list(1, f.itab, 8, 0, 10, 1)))]                          # list 1: live, no entry (a COMMIT names it)
    a = s.fire()
    st += fire_at(2000, inp(RING, UP)) + [                                                # S 1, c' 1
        step(tk(2000 + P), wake()),                                                       # step 2
        step(tk(2000 + P + 10), msg(commit(0, a, 0, 1, f.pan0, pan_p(1)))),               # adopts the drawing local: END in the shadow, outcome 3 (6 = 2), the stale mark
        step(tk(2000 + 5 * P), wake())]                                                   # step 6 = T: the adopted instance's outcome 0 (tag 1, ordinal 0), COMMIT's CRC
    b = s.fire()
    st += fire_at(3000, inp(TOUCH_R, UP, 40)) + [                                         # S 2, c' 2
        step(tk(3000 + 5 * P), wake()),                                                   # step T: HOLD, no 114
        step(tk(3000 + 5 * P + 40), msg(commit(0, b, 0, 2, f.pan0, pan_p(2)))),           # a holding local adopted: done, no body; outcome 3 (6 + 7 = T)
        step(tk(3300), wake())]                                                           # nothing drawing: nothing presents
    c3 = s.fire(); s.fire()
    st += fire_at(4000, inp(RING, UP)) + fire_at(4010, inp(RING, UP)) + [                 # S 3 (c' 3), S 4 (c' 4; S 3's local closed silently)
        step(tk(4020), msg(commit(0, c3, 0, 7, f.pan0, pan_p(3)))),                       # older than the newest fire: END written, S 4's local left drawing, the cursor kept (4); 6, 7 = 0, 0
        step(tk(4010 + 2 * P), wake())]                                                   # S 4 draws on: step 3
    d = s.fire()
    st += fire_at(4100, inp(RING, UP)) + [                                                # S 5, c' 5 (field 8: the cursor was kept)
        step(tk(4110), msg(play(2, P, f.ph2, 0x2001))),                                   # a phone PLAY over MEET0: its close pass closes S 5's local (outcome 1, field 8 = 0)
        step(tk(4120), msg(commit(0, d, 0, 5, f.pan0, pan_p(5)))),                        # slot 0 empty: END; the close pass closes slot 2 (outcome 1); S 5 newest: the cursor := 5
        step(tk(4200), msg(play(0, P, f.ph0, 0x2002))),                                   # an ordinary instance in slot 0
        step(tk(4210), msg(commit(0, d, 0, 5, f.pan0, pan_p(5)))),                        # anything else is closed: outcome 1
        step(tk(4300), flags(DRAW2 | ENGINE), msg(commit(0, d, 0, 6, f.pan0, pan_p(6))), flags(full))]   # BIND is not checked: taken, the cursor := 6
    s.fire()
    st += fire_at(4400, inp(RING, UP)) + [                                                # S 6, c' 7
        step(tk(4420), msg(play(1, P, f.ph0, 0x2003)))]                                   # slot 1 over slot 0's band: closes S 6's local (outcome 1)
    st += [step(tk(4500), msg(commit(1, 0x1234, 1, 0, f.pan1, pan_p(0))))]               # a COMMIT into slot 1 for an S never fired: END; its own slot's ordinary closed
    n = s.n
    refusals = [                                                                          # (ops before, the refused message, ops after)
        ([], bad(commit(4, n, 0, 6, NONE)[:-1]), []),                                     # 17 B and slot 4: 1
        ([], bad(commit(4, n, 0, 6, NONE) + b"\0"), []),                                  # 19 B: 1
        ([flags(ENGINE | BIND)], commit(4, n, 0, 6, NONE), [flags(full)]),                 # DRAW2 clear: 9 before 15 and 12
        ([flags(DRAW2 | BIND)], commit(4, n, 0, 6, NONE), [flags(full)]),                  # ENGINE clear: 15 before 12
        ([], commit(4, n, 0, 6, NONE), []),                                               # slot 4: 12 before 5
        ([], commit(0, n, 4, 6, NONE), []),                                               # list 4: 12
        ([], commit(0, n, 0xFF, 6, NONE), []),                                            # list 0xFF (DISCARD's and SETTLE's none): 12
        ([], commit(0, n, 0, 8, NONE), []),                                               # cursor 8 = count: 12
        ([], commit(0, n, 2, 0, f.pan0, pan_p(0)), []),                                   # list 2, not live (count 0): 12
        ([], commit(0, n, 0, 6, NONE), []),                                               # the program past the cache: 5
        ([], commit(0, n, 0, 6, f.selfbd), []),                                           # a `self` backdrop: 5
        ([], commit(0, n, 0, 6, f.offl16), []),                                           # an area off the panel (and level 16): 2 before 12
        ([], commit(0, n, 0, 6, f.nonel16), []),                                          # a `none` backdrop outside track 1 (and level 16): 2
        ([], commit(0, n, 0, 6, f.lvlp, (16,)), []),                                      # level 16 after substitution: 12
    ]
    t = 5000
    for pre, m, post in refusals:
        st.append(step(*pre, tk(t), msg(m), *post, probe(f)))                            # the probe LIST taken: the word was let down
        t += 10
    st += [step(tk(t), {"lease": "release"}, msg(commit(0, n, 0, 6, f.pan0, pan_p(6))))]  # no lease: 3
    vec("v4-commit", st)

    # v4-discard — §6.5 DISCARD "in each named slot, stops every local instance tagged at or after S ((int16_t)(tag −
    # S) ≥ 0), drawing or holding, outcome 1 each (a done one is emptied silently); ordinary instances are untouched;
    # sets the named list's cursor (clearing lost); presents; a stop sets the stale mark"; values "slot 0..3, also 0xFF
    # ...; list 0..3, also 0xFF none ...; a named list's cursor below its count". The first part runs before the
    # session's first Damage frame: (I) a present then takes the copy hook's stock path (§5.3: `direct_active` 0), which
    # turns a drawing local done and leaves its flag (§6.2 step 11) — the one vector route to a done local found under a
    # live lease (report §0).
    c, f = c2_fixture(); s = Seq()
    st = [arm(c, frame=False), step(tk(1010), msg(bind_list(0, f.itab, 8, 0, 10, 1)), msg(up_e(f)),
                                    msg(bind_list(1, f.itab, 8, 4, 10, 1)), msg(dn_e(f, lst=1, slot=1, prog4=f.pan1)))]
    a = s.fire()
    st += fire_at(2000, inp(RING, UP)) + [                                                # S 1; (I) the wake's present takes the stock path: done, no notify
        step(tk(2010), msg(discard(0, a, 0, 0))),                                         # a done local emptied silently (no 114); the cursor := 0
        step(tk(2020), msg(kf))]                                                          # the session's first frame
    b = s.fire()
    st += fire_at(2100, inp(RING, UP)) + [                                                # S 2, c' 1
        step(tk(2110), msg(discard(0, (b + 1) & 0xFFFF, 0, 4))),                          # tag − S = −1: untouched; the cursor := 4 regardless
        step(tk(2120), msg(discard(0, (b - 0x8000) & 0xFFFF, 0, 4))),                     # tag − S = 0x8000 = −32,768: untouched
        step(tk(2100 + 2 * P), wake()),                                                   # S 2 draws on: step 3
        step(tk(2180), msg(discard(0, (b - 11) & 0xFFFF, 0, 4)))]                         # S 0xFFF7, across the wrap: tag − S = 11: stopped (outcome 1)
    c3 = s.fire()
    st += fire_at(2300, inp(RING, UP)) + [step(tk(2310), msg(discard(0, c3, 0, 1)))]      # S 3 (c' 5); S = tag: stopped (the ≥ boundary)
    d = s.fire()
    st += fire_at(2400, inp(RING, UP)) + [step(tk(2410), msg(discard(0, (d - 0x7FFF) & 0xFFFF, 0, 1)))]   # S 4 (c' 2); tag − S = 0x7FFF: stopped
    e5 = s.fire(); s.fire()
    st += fire_at(2600, inp(RING, UP)) + fire_at(2610, inp(TOUCH_L, DOWN, 30)) + [       # S 5 slot 0 (c' 2), S 6 slot 1 (list 1: c' 3)
        step(tk(2610 + 5 * P), wake()),                                                   # both at T: HOLD
        step(tk(2800), msg(discard(0xFF, e5, 0xFF, 0)))]                                  # slot 0xFF: both stopped with their bodies; list none: no cursor set
    s.fire()
    st += [step(tk(2900), msg(play(3, P, f.ph3, 0x3001)))] + fire_at(2910, inp(RING, UP)) + [   # an ordinary instance in slot 3; S 7 (c' 3: the cursor was kept)
        step(tk(2920), msg(discard(0xFF, 1, 0xFF, 0))),                                   # S 7's local stopped; slot 3's ordinary one untouched
        step(tk(2900 + 2 * P), wake())]                                                   # slot 3 draws on
    s.fire(); g = s.fire()
    st += [step(tk(3000), msg(bind_list(0, f.itab, 8, -100, 10, 2))), step(tk(3010), inp(RING, UP)),   # lost; S 8: 18
           step(tk(3020), msg(discard(0, (g + 1) & 0xFFFF, 0, 3)))]                       # the cursor := 3, lost cleared
    st += fire_at(3030, inp(RING, UP))                                                    # S 9: c' 4
    n = s.n
    t = 3100
    for m in [bad(discard(0, n, 0, 1)[:-1]), bad(discard(0, n, 0, 1) + b"\0"),            # 7 B, 9 B: 1
              discard(4, n, 0, 1), discard(0, n, 4, 1), discard(0, n, 0, 8), discard(0, n, 2, 0)]:   # slot 4, list 4, cursor 8, list 2 not live: 12
        st.append(step(tk(t), msg(m), probe(f))); t += 10
    vec("v4-discard", st)

    # v4-settle — §6.5 SETTLE "in each named slot, stops each local instance tagged at or after S that has held its
    # last step for at least `age` OS ticks — d = T and now − (t0 + (T−1)·P) ≥ age as an unsigned 32-bit difference —
    # outcome 1 each; drawing ones, younger ones and ordinary ones are untouched; then sets the named list's cursor
    # (clearing lost) unless a local instance tagged at or after S is still drawing in a named slot after the pass; it
    # presents only when it stopped one (alone, a SETTLE that stopped nothing queues no present, so the image worker
    # marks the panel stale, §4, and the next hinted present goes whole)"; §6.4 "At step T a local instance stays
    # drawing at d = T"; §6.4 "Both lenses ... SETTLE ends it". The clock starts 4,096 ticks before its 32-bit wrap, so
    # held + age wraps before now does (step 26) and now wraps after (step 27).
    c, f = c2_fixture(); s = Seq()
    T0 = 0xFFFFF000
    def tt(d): return (T0 + d) & M32
    st = [arm(c, t=tt(0)), step(tk(tt(10)), msg(bind_list(0, f.itab, 8, 0, 10, 1)), msg(up_e(f)),
                                msg(bind_list(1, f.itab, 8, 4, 10, 1)), msg(dn_e(f, lst=1, slot=1, prog4=f.pan1)))]
    a = s.fire()
    st += fire_at(tt(1000), inp(RING, UP)) + [                                            # S 1, c' 1
        step(tk(tt(1170)), wake()),                                                       # step 6 = T: HOLD from t0 + 5P
        step(tk(tt(1170 + 255)), msg(settle(0, a, 0, 0, 256))),                           # held 255 < 256: untouched; it still draws (HOLD): the cursor kept
        step(tk(tt(1170 + 256)), msg(settle(0, a, 0, 0, 256))),                           # held 256: stopped (outcome 1), the cursor := 0, presents
        step(tk(tt(1500)), msg(settle(0, a, 0, 2, 256))),                                 # nothing to stop: no present; the cursor := 2
        step(tk(tt(1510)), msg(batch(fill(rect(0, 440, 640, 2), 5), hint(440, 441)))),     # whole: the SETTLE that ended without presenting left the panel stale
        step(tk(tt(1520)), msg(batch(fill(rect(0, 300, 8, 8), 9), fill(rect(0, 444, 640, 2), 6), hint(444, 445))))]   # rows only: level 9 stays off the lens
    b = s.fire()
    st += fire_at(tt(2000), inp(RING, UP)) + [                                            # S 2, c' 3 (the cursor was 2)
        step(tk(tt(2010)), msg(settle(0, b, 0, 5, 0))),                                   # drawing (d 1 < T): untouched at age 0; the cursor kept (3)
        step(tk(tt(2170)), wake()),                                                       # step T: HOLD
        step(tk(tt(2180)), msg(settle(0, (b + 1) & 0xFFFF, 0, 5, 0))),                    # tagged below S: untouched, and it does not hold the cursor: := 5
        step(tk(tt(2190)), msg(settle(0, b, 0, 6, 0)))]                                   # held 20 ≥ 0: stopped, the cursor := 6
    st += [step(tk(tt(2300)), msg(bind_list(0, f.itab, 8, -6, 10, 2)))]                   # the cursor 0
    x = s.fire(); s.fire()
    st += fire_at(tt(3000), inp(RING, UP))                                                # S 3 slot 0 (c' 1)
    st += fire_at(tt(3100), inp(TOUCH_L, DOWN, 30)) + [                                   # S 4 slot 1 (list 1, c' 3)
        step(tk(tt(3170)), wake()),                                                       # S 3 at T: HOLD; S 4 at step 3: drawing
        step(tk(tt(3200)), msg(settle(0xFF, x, 0, 4, 0))),                                # slot 0's held: stopped; slot 1's still draws (tag 4 ≥ 3): list 0's cursor kept (1)
        step(tk(tt(3210)), msg(settle(0, x, 0, 4, 0)))]                                   # slot 0 alone: nothing draws there: the cursor := 4; nothing stopped: no present
    y = s.fire()
    st += fire_at(tt(3500), inp(RING, UP)) + [                                            # S 5, c' 5; HOLD from 3670 = 0xFFFFFE56
        step(tk(tt(3670)), wake()),
        step(tk(tt(3670 + 300)), msg(settle(0, y, 0, 0, 0x200))),                         # held 300 < 512 (held + age wraps, now does not): untouched
        step(tk(tt(3670 + 520)), msg(settle(0, y, 0, 0, 0x200)))]                         # now past the wrap, held 520: stopped
    # a LEFT-only input (a dropped answer, §6.1): LEFT one ahead, then a SETTLE from RIGHT's S + 1 realigns it
    r_next = (s.n + 1) & 0xFFFF
    st += [step(tk(tt(5000)), inp(RING, UP, only="L")), step(tk(tt(5000)), wake()),       # LEFT alone: its S 6, its c' 1; RIGHT: K 0, no 115
           step(tk(tt(5170)), wake()),                                                    # LEFT's local at T: HOLD
           step(tk(tt(5200)), msg(settle(0, r_next, 0, 0, 0)))]                           # LEFT's local (tag 6 ≥ 6) stopped, LEFT's cursor := 0; RIGHT: cursor := 0
    st += fire_at(tt(5300), inp(RING, UP))                                                # RIGHT S 6, LEFT S 7: both c' 1, the same row on both panels
    n = s.n + 1
    t = 5400
    for m in [bad(settle(0, n, 0, 1, 0)[:-1]), bad(settle(0, n, 0, 1, 0) + b"\0"),        # 9 B, 11 B: 1
              settle(4, n, 0, 1, 0), settle(0, n, 4, 1, 0), settle(0, n, 0, 8, 0), settle(0, n, 3, 0, 0)]:   # 12
        st.append(step(tk(tt(t)), msg(m), probe(f))); t += 10
    vec("v4-settle", st)

    # v4-list — §6.3 LIST "the staged range, always applied: items, count, pitch and mark replaced; the cursor becomes
    # old + shift when that is inside 0..count−1, else lost (0xFFFF) — old is the list's cursor (0 for a list that is
    # not live, count 0); a lost cursor stays lost. A fire on a lost cursor is refused 18 (§6.2 step 8); DISCARD and
    # SETTLE set an absolute cursor and clear it (§6.5). The newest S is not touched"; "LIST: the item table [items·4,
    # items·4 + 2·count) inside the cache (5)"; count 1..1024 (12); §6.5 field 17 "the list's mark (the last LIST this
    # lens applied)"; "The empty table. `bind_live` ... is 0 ... after every release point ... The first mode 27
    # accepted while `bind_live` is 0 first empties every entry and every list (count 0, cursor 0, mark 0, no newest
    # S), then applies, then sets `bind_live` to 1. A refused mode 27 changes nothing. Arming or disarming BIND clears
    # nothing (the table and S stay ...)".
    c, f = c2_fixture()
    st = [arm(c), step(tk(1010), msg(up_e(f)), msg(dn_e(f)))]                            # entries, no LIST: list 0 not live
    st += [step(tk(1100), inp(RING, UP)),                                                 # S 1: c' 1 outside 0..−1: edge, field 17 = 0
           step(tk(1200), msg(bind_list(0, f.itab, 8, 0, 10, 1)))]                        # a new list from 0: the cursor 0
    st += fire_at(1210, inp(RING, UP))                                                    # S 2: c' 1, field 17 = 1
    st += [step(tk(1300), msg(bind_list(0, f.itab, 8, 2, 10, 2)))]                        # the mark 2, the shift: 1 + 2 = 3
    st += fire_at(1310, inp(RING, UP))                                                    # S 3: c' 4, field 17 = 2
    st += [step(tk(1400), msg(bind_list(0, f.itab, 8, -5, 10, 3))),                       # 4 − 5: lost
           step(tk(1410), inp(RING, UP)),                                                 # S 4: 18, field 8 = 0xFFFF; S 3's local not closed
           step(tk(1500), msg(bind_list(0, f.itab, 8, 5, 10, 4))),                        # a lost cursor stays lost
           step(tk(1510), inp(TOUCH_L, DOWN, 30)),                                        # S 5: 18
           step(tk(1600), msg(discard(0, 6, 0, 2)))]                                      # DISCARD sets 2, clearing lost (S 3's local, tag 3 < 6, untouched)
    st += fire_at(1610, inp(RING, UP))                                                    # S 6: c' 3
    st += [step(tk(1700), msg(bind_list(0, f.itab, 8, 100, 10, 5))),                      # lost
           step(tk(1710), msg(settle(0, 7, 0, 1, 0)))]                                    # SETTLE sets 1 (S 6's local is tagged below 7)
    st += fire_at(1720, inp(RING, UP))                                                    # S 7: c' 2
    st += [step(tk(1800), msg(bind_list(2, f.itab, 4, 5, 10, 6)), msg(bind_list(1, f.itab, 4, 3, 10, 7)),   # not live: 0 + 5 lost; 0 + 3 = 3
                msg(up_e(f, lst=2, slot=2)), msg(dn_e(f, lst=1, slot=1, prog4=f.pan1))),
           step(tk(1810), inp(RING, UP))]                                                 # S 8: list 2 lost at its first LIST: 18
    st += fire_at(1820, inp(RING, DOWN))                                                  # S 9: list 1, c' 2, field 17 = 7
    t = 1900
    for m in [bind_list(0, f.itab, 0, 0, 10, 8), bind_list(0, f.itab, 1025, 0, 10, 8),    # count 0, 1025: 12
              bind_list(4, f.itab, 8, 0, 10, 8),                                          # list 4: 12
              bind_list(0, 0x3FFC, 9, 0, 10, 8),                                          # the table [0xFFF0, 0x10002) past 64 KiB: 5
              bind_list(0, 0x3FFC, 1025, 0, 10, 8),                                       # count 1025 and past the cache: 12 before 5
              bad(bind_list(0, f.itab, 8, 0, 10, 8)[:-1]), bad(bind_list(0, f.itab, 8, 0, 10, 8) + b"\0")]:   # 11 B, 13 B: 1
        st.append(step(tk(t), msg(m))); t += 10
    st += [step(tk(t), msg(bind_list(1, 0x3FFC, 8, 0, 10, 9)), msg(bind_list(3, NONE, 1024, 1, 10, 9)))]   # [0xFFF0, 0x10000) inside; count 1024: taken
    st += fire_at(t + 10, inp(TOUCH_R, UP, 40))                                           # S 10: list 2 still lost: 18 (a refused LIST changed nothing)
    st += fire_at(t + 20, msg(up_e(f)), inp(RING, UP))                                    # S 11: list 0, c' 3 (its cursor 2 kept through the refusals)
    # the empty table after a release point
    rearm = [{"lease": "acquire"}, flags(full), msg(kf), *writes(c)]
    st += [step(tk(3000), {"lease": "release"}, *rearm),                                  # a release point: `bind_live` 0, S 0
           step(tk(3010), inp(RING, UP), inp(RING, DOWN)),                                # `bind_live` 0: the stock call, no 115
           step(tk(3020), msg(bind_list(0, f.itab, 0, 0, 10, 8))),                        # refused (12): changes nothing, `bind_live` stays 0
           step(tk(3030), inp(RING, UP)),                                                 # still the stock call
           step(tk(3040), msg(up_e(f))),                                                  # the first accepted: empties every entry and list, then applies
           step(tk(3050), inp(RING, UP)),                                                 # S 1 (S cleared): list 0 emptied (count 0): edge, field 17 = 0
           step(tk(3060), inp(RING, DOWN)),                                               # entry 1 emptied: the stock call, no 115
           step(tk(3070), msg(bind_list(0, f.itab, 8, 0, 10, 9)))]                        # from cursor 0, not the old 3
    st += fire_at(3080, inp(RING, UP))                                                    # S 2: c' 1
    st += [step(tk(3090), flags(DRAW2 | ENGINE), inp(RING, UP)),                          # BIND disarmed: the stock call, nothing cleared
           step(tk(3100), flags(full))]
    st += fire_at(3110, inp(RING, UP))                                                    # S 3: c' 2 — the table and S stayed
    st += [step(tk(3200), {"lease": "release"}, *rearm),                                  # another release point
           step(tk(3210), msg(bind_list(1, f.itab, 8, 2, 10, 10)), msg(dn_e(f, lst=1, slot=1, prog4=f.pan1)))]   # a LIST first: empties entries too
    st += fire_at(3220, inp(RING, UP)) + fire_at(3230, inp(RING, DOWN))                   # id 4: no entry, the stock call; S 1: list 1 from 0 + 2: c' 1
    vec("v4-list", st)

    # v4-local — §6.4 "one slot of C1's instance table flagged local ... it writes nothing into the shadow"; "HOLD. At
    # step T a local instance stays drawing at d = T and owes no 114: the thread's plan skips it (d ≥ T); the preserve
    # path skips it (k ≤ d) and leaves the framebuffer holding it; the direct path redraws step T at every phone frame's
    # present, so while one is open every phone present goes whole"; "Its 114 bodies carry tag S, END ordinal 0 and
    # field 8 = 0"; "What ends a local instance: ... the next fire in its slot (closed with no body, §6.2 step 11) ...;
    # a phone PLAY or CLOSE of its slot, a live keyframe (mode 6), a cache write meeting its first read range: outcome 1
    # ...; a present on the hook's stock path: turned done, no notify"; §6.2 step 15 "the captured 114 bodies, then the
    # report"; §6.2 step 11 "a local instance of this fire's own slot silently whatever its state".
    c, f = c2_fixture()
    st = [arm(c), table(f)]
    st += fire_at(2000, inp(RING, UP)) + [                                                # S 1: step 1 on the panel; the shadow unchanged
        step(tk(2000 + P), wake()),                                                       # step 2
        step(tk(2000 + 5 * P), wake()),                                                   # step 6 = T: HOLD, no 114
        step(tk(2200), wake()),                                                           # the plan skips a HOLD: nothing presents
        step(tk(2210), stock()),                                                          # the preserve path: k = T ≤ d, nothing drawn
        step(tk(2220), msg(batch(fill(rect(0, 440, 640, 2), 5), hint(440, 441)))),        # a phone frame: the direct path redraws step T, whole
        step(tk(2300), msg(kf7))]                                                         # a live keyframe: outcome 1 (tag 1, ordinal 0, field 8 = 0)
    st += fire_at(2400, inp(RING, UP)) + [step(tk(2410), msg(cache_write2((f.rows, f.rows_bytes))))]   # S 2; a write over its record: outcome 1
    st += fire_at(2500, inp(RING, UP)) + [step(tk(2510), msg(play(0, P, f.ph0, 0x4001)))]               # S 3; a phone PLAY into its slot: outcome 1
    st += [step(tk(2600), msg(play(2, P, f.ph2, 0x4002)))]                                # slot 2 over MEET0 (closes slot 0's PLAY: they meet)
    st += fire_at(2610, inp(RING, UP))                                                    # S 4: closes slot 2's instance: its 114 before the 115
    st += fire_at(2700, inp(RING, UP))                                                    # S 5: closes S 4's local silently: the 115 alone
    st += fire_at(90500, inp(RING, UP)) + [                                               # S 6, the lease (acquired at 1000) still live
        step(tk(91100), msg(copy((0, 440, 8, 2), (8, 440, 8, 2)))),                       # a v1 copy after the unnoticed lapse: the stock path, S 6 done, no notify
        step(tk(91200), wake()),                                                          # nothing drawing: nothing presents
        step(tk(91300), msg(fill(rect(0, 412, 8, 2), 9)))]                                # a v2 op notices the lapse: 3, a release point
    vec("v4-local", st)

    # v4-tap — §6.2 step 2 "id 0 with devType 4 against a tap entry"; step 9 "step 0 for a tap"; step 11 "A tap fire
    # whose close set holds a local instance is refused 17, nothing closed ... a done local refuses a tap fire 17 as a
    # drawing one does"; "A report-only tap entry's fire ... runs steps 1–8 as a tap fire's ... and step 11's test: a
    # local instance in its slot (a done one included) → refused 17. Otherwise it computes no parameters, walks
    # nothing, closes and opens nothing, leaves the list as it is (cursor and newest S) and sets no engine flag ...;
    # it lets the word down and sends its report, outcome 0 with no fields 10–14 (D0)"; §6.4 "The tap press. A tap
    # entry has step 0, so the cursor never moves ... then HOLD"; §6.10 v4-tap's list (D1: "the newest S untouched,
    # read through a COMMIT of the preceding scroll sent after the fire and naming a cursor other than the lens's").
    # The first part runs before the session's first frame, for a done local (I, as v4-discard).
    c, f = c2_fixture(); s = Seq()
    st = [arm(c, frame=False), step(tk(1010), msg(bind_list(0, f.itab, 8, 0, 10, 5)), msg(up_e(f)), msg(tap_e(NONE)))]
    s.fire()
    st += fire_at(2000, inp(RING, UP)) + [                                                # S 1 (c' 1); (I) the stock path turns it done
        step(tk(2010), inp(RING, TAP)),                                                   # S 2 report-only: 17 (a done local in its slot)
        step(tk(2020), msg(tap_e(f.press0)), inp(RING, TAP)),                             # S 3 press entry: 17 (the done local)
        step(tk(2030), msg(kf))]                                                          # the first frame (closes the done local, no notify)
    s.fire(); s.fire(); s.fire()                                                          # S 2, S 3 above; S 4 below
    st += fire_at(2100, inp(RING, TAP)) + [                                               # S 4: a press at the cursor (1), unmoved (field 8 = 1); field 17 = 5
        step(tk(2100 + 2 * P), wake()),                                                   # step 3 = T: HOLD
        step(tk(2200), inp(TOUCH_R, TAP), inp(TOUCH_L, TAP))]                             # temple taps: no entry matches, the stock call, no 115
    sc5 = s.fire(); s.fire()
    st += fire_at(2300, inp(RING, UP)) + [                                                # S 5: a scroll closes the press silently, c' 2
        step(tk(2310), inp(RING, TAP)),                                                   # S 6: 17, nothing closed; fields 10–14 carried
        step(tk(2300 + P), wake()),                                                       # S 5's local draws on
        step(tk(2320 + P), msg(commit(0, sc5, 0, 2, f.pan0, pan_p(2))))]                  # S 5 adopted: ordinary
    pr7 = s.fire()
    st += fire_at(2400, inp(RING, TAP))                                                   # S 7: a press after COMMIT: the ordinary one closed (its 114 first), the press opens
    st += [step(tk(2500), msg(discard(0, pr7, 0, 2)), msg(tap_e(NONE)))]                  # the press stopped; the report-only form
    sc8 = s.fire()
    st += fire_at(2600, inp(RING, UP)) + [step(tk(2610), msg(commit(0, sc8, 0, 3, f.pan0, pan_p(3))))]   # S 8 (c' 3), adopted: ordinary, drawing
    s.fire()
    st += fire_at(2620, inp(RING, TAP)) + [step(tk(2600 + 2 * P), wake())]                # S 9: outcome 0, no 10–14, nothing drawn; the ordinary one draws on, no 114
    sc10 = s.fire(); s.fire(); s.fire()
    st += fire_at(2700, inp(RING, UP)) + [step(tk(2710), inp(RING, TAP)),                 # S 10 (c' 4); S 11: 17 (an uncommitted scroll)
           step(tk(2720), msg(bind_list(0, f.itab, 8, -100, 10, 6))),                     # lost
           step(tk(2730), inp(RING, TAP)),                                                # S 12: 18 before 17
           step(tk(2800), msg(discard(0, sc10, 0, 2)))]                                   # stops S 10's local; the cursor := 2
    sc13 = s.fire(); s.fire(); s.fire()
    st += fire_at(2810, inp(RING, UP)) + [                                                # S 13: c' 3, the list's newest S
        step(tk(2820), msg(close(0))),                                                    # its slot emptied (outcome 1)
        step(tk(2830), inp(RING, TAP)),                                                   # S 14: outcome 0; the newest S stays 13
        step(tk(2840), msg(commit(0, sc13, 0, 6, f.pan0, pan_p(6))))]                     # S 13 still the newest: the cursor := 6 (not the lens's 3)
    st += fire_at(2850, inp(RING, UP))                                                    # S 15: c' 7 shows it
    vec("v4-tap", st)

    # v4-fail — §6.2 step 1 "`peek`; no context → the stock call"; step 5 "The lease ... Lapsed → report refused 3"
    # and §6.5 "refused 3 or 14 ... carry fields 1, 2, 3, 5, 6 and 15 only"; step 7 "DRAW2, ENGINE, BIND and
    # `bind_live` — any clear → refused 15"; step 10 "§5.5's checks from the walk onward ...: the program record and
    # every record and table it names inside the cache and well formed, no `self` ... (5) → areas (2) → a `none`
    # backdrop's area (2) → every step's values after substitution (12 ...)"; §6.3 "SET: the program record's own
    # structure ... What depends on the parameters (the records they name, areas, step values) is checked at every
    # fire"; §6.3 mode 27's order "the container's list (8) → length (1) → the lease (3) → the engine's busy word claimed
    # (14) → DRAW2 (9) → BIND (15) → values (12 ...)"; §6.5 "an unknown sub is now 6..255"; §6.8 "a FLAGS_SET of BIND
    # alone is taken, status 0, and every fire and mode 27 is then refused 15"; "it is refused without the lease (status
    # 3)"; step 4 with §6.3 "`bind_live` ... after every release point ... beside the store that sets S to 0". "The word
    # held → 14" reaches no vector (no op holds the word between host messages): F1's host pin.
    c, f = c2_fixture()
    lapsed = 1000 + 90000 + 10
    st = [step(tk(500), inp(RING, UP)),                                                   # 0  no context yet: the stock call (K 1), nothing else
          arm(c), table(f)]
    st += fire_at(1100, inp(RING, UP))                                                    # S 1: nothing took one at step 0
    st += [step(tk(1200), flags(DRAW2 | BIND), inp(RING, UP)),                            # status 0; S 2: 15 (ENGINE clear), the full body
           step(tk(1210), flags(ENGINE | BIND), inp(RING, UP)),                           # S 3: 15 (DRAW2 clear)
           step(tk(1220), flags(DRAW2 | ENGINE), inp(RING, UP)),                          # BIND clear: no match, the stock call, no S
           step(tk(1230), flags(full)),
           step(tk(1300), msg(cache_write2((f.pan0, bytes([2]) + f.pan0_bytes[1:]))), inp(RING, UP)),   # a rewritten program (version 2): S 4: 5
           step(tk(1310), msg(cache_write2((f.pan0, f.pan0_bytes))))]
    t = 1400
    for e in [bind_set(0, ANY, UP, 0, 1, 0, P, f.offl16, [(K_PITCH, 100)]),               # S 5: an area off the panel (and level 16): 2 before 12
              bind_set(0, ANY, UP, 0, 1, 0, P, f.nonel16, [(K_PITCH, 100)]),              # S 6: a `none` backdrop outside track 1: 2
              bind_set(0, ANY, UP, 0, 1, 0, P, f.lvlp, [(K_ARG, 16)]),                    # S 7: level 16 after substitution: 12
              bind_set(0, ANY, UP, 0, 1, 0, P, f.srcp, [(K_ARG, PAST), (K_ARG, 16)]),   # S 8: a record past the cache (and level 16): 5 before 12
              bind_set(0, ANY, UP, 0, 1, 0, P, f.lvlp, [(K_ARG, 15)])]:                   # S 9: level 15: drew
        st += [step(tk(t), msg(e), inp(RING, UP))]; t += 10
    st += [step(tk(t), wake()), step(tk(1500), msg(up_e(f)))]
    t = 1600
    pairs = [([msg(bytes([16, 0]))], bytes([16, 1]) + bad(bind_list(0, f.itab, 0, 0, 10, 1)[:-1]), [msg(bytes([16, 2]))]),   # in a step, 11 B and count 0: 8
             ([msg(bytes([16, 0]))], bytes([16, 1]) + batch(fill(rect(0, 300, 8, 8), 3), bind_list(0, f.itab, 8, 0, 10, 1)),
              [msg(bytes([16, 2]))]),                                                     # in a batch the step carries: 8
             ([], bad(bind_list(4, f.itab, 0, 0, 10, 1)[:-1]), []),                       # 11 B, list 4: 1 before 12
             ([flags(ENGINE | BIND)], bind_list(4, f.itab, 0, 0, 10, 1), [flags(full)]),   # DRAW2 clear: 9 before 15, 12
             ([flags(DRAW2 | ENGINE)], bind_list(4, f.itab, 0, 0, 10, 1), [flags(full)]),  # BIND clear: 15 before 12
             ([flags(DRAW2 | BIND)], bind_list(4, f.itab, 0, 0, 10, 1), [flags(full)]),    # ENGINE clear, BIND set (report §0: §6.8 reads 15)
             ([], bad(bytes([26, 3, 0])), []),                                            # sub 3 is COMMIT here: 3 B: 1 (from v3-rulings, B.2)
             ([], bad(bytes([26, 4, 0])), []),                                            # DISCARD of 3 B: 1
             ([], bad(bytes([26, 6, 0])), []),                                            # an unknown sub is 6..255: 12, no slot in the body
             ([], bad(bytes([26, 0xFF, 0])), [])]                                         # 12
    for pre, m, post in pairs:
        st.append(step(*pre, tk(t), msg(m), *post)); t += 10
    st += [step(tk(lapsed), inp(RING, UP)),                                               # S 10 then the lapse: 3 carrying S 10 (fields 1, 2, 3, 5, 6, 15); a release point
           step(tk(lapsed + 10), msg(bind_list(4, f.itab, 0, 0, 10, 1)), flags(full)),     # no lease: 3 before 12; FLAGS_SET: status 3
           step(tk(lapsed + 20), {"lease": "acquire"}, flags(full), msg(kf), *writes(c), inp(RING, UP)),   # `bind_live` 0: the stock call, no S
           step(tk(lapsed + 30), msg(bind_list(0, f.itab, 8, 0, 10, 2)), msg(up_e(f)))]
    st += fire_at(lapsed + 40, inp(RING, UP))                                             # S 1: S was cleared with `bind_live`
    vec("v4-fail", st)

    # v4-lens — §6.4 "Both lenses. LEFT fires about one inter-lens answer before RIGHT ... A lost answer leaves a fire on
    # LEFT that RIGHT and the phone never hear of: LEFT's cursor one ahead and its S one ahead for the rest of the lease
    # ... SETTLE ends it (§6.5)"; §6.2 step 4 "both lenses number every matched event alike while their tables agree";
    # §6.5 "On the glasses COMMIT, DISCARD and SETTLE are keyed by S, so the two lenses applying one on different sides
    # of a fire reach the same shadow, and DISCARD's and SETTLE's absolute cursor realigns them". (S as RIGHT counts it.)
    c, f = c2_fixture()
    st = [arm(c), table(f)]
    st += fire_at(2000, inp(RING, UP))                                                    # S 1 on both, c' 1 on both
    st += fire_at(2100, inp(RING, UP, only="L"))                                          # LEFT alone: S 2, c' 2; RIGHT: K 0, no 115
    st += fire_at(2200, inp(RING, UP)) + [                                                # RIGHT S 2 (c' 2), LEFT S 3 (c' 3)
        step(tk(2210), msg(commit(0, 2, 0, 2, f.pan0, pan_p(2)))),                        # RIGHT adopts; LEFT's tag 3 > 2 left drawing, its cursor kept (3); END on both
        step(tk(2200 + 5 * P), wake()),                                                   # RIGHT's adopted at T (outcome 0); LEFT's local at T: HOLD
        step(tk(2400), msg(settle(0, 3, 0, 2, 0)))]                                       # S_low 3: LEFT's local stopped, both cursors := 2
    st += fire_at(2500, inp(RING, UP)) + [                                                # RIGHT S 3, LEFT S 4: both c' 3, one row on both panels
        step(tk(2510), msg(discard(0, 3, 0, 3)))]                                         # both stopped (LEFT's tag 4 ≥ 3); both on row 3
    st += fire_at(2600, inp(TOUCH_L, DOWN, 30)) + fire_at(2610, inp(RING, UP))            # RIGHT S 4, 5; LEFT S 5, 6: both c' 2, then 3
    vec("v4-lens", st)

    # v4-batch — §6.5 "Batch order. ... a refused sub-message ends its batch with no present (§4 ...), so a refusal of
    # theirs loses only the batch's present ... and never the frame, which is then in both shadows ... Because END lands
    # after the frame ..."; §6.3 "alone or as a mode-8 sub-message ... Not gated ... (in a batch the batch's present is
    # the batch's)"; "A refusal of mode 27 sends no notify".
    c, f = c2_fixture()
    st = [arm(c), table(f)]
    st += fire_at(2000, inp(RING, UP)) + [                                                # S 1
        step(tk(2010), msg(batch(fill(rect(0, 400, 640, 4), 6), discard(4, 1, 0, 0)))),    # DISCARD refused (slot 4): the fill in both shadows, no present, the local untouched
        step(tk(2000 + P), wake()),                                                       # S 1 draws on (the fill reaches the lens with this whole present)
        step(tk(2050), msg(batch(fill(rect(0, 404, 640, 4), 7), discard(0, 1, 0, 0)))),    # accepted after the frame: S 1 stopped, one present
        step(tk(2060), msg(batch(fill(rect(0, 408, 640, 4), 8), bind_list(0, f.itab, 8, 1, 10, 2), up_e(f)))),   # mode 27 after the drawing subs: taken, one present
        step(tk(2070), msg(batch(fill(rect(0, 412, 640, 4), 9), bind_list(0, f.itab, 0, 0, 10, 3))))]   # refused (count 0): the fill in the shadow, no present, no notify
    st += fire_at(2100, inp(RING, UP)) + [                                                # S 2: c' 2 (field 17 = 2: the refused LIST changed nothing)
        step(tk(2110), msg(batch(fill(rect(0, 416, 640, 4), 10), commit(0, 2, 0, 2, f.pan0, pan_p(2)))))]   # COMMIT after a frame elsewhere: END, one present
    st += fire_at(2200, inp(RING, UP)) + [                                                # S 3
        step(tk(2210), msg(batch(fill(rect(110, 110, 40, 20), 3), commit(0, 3, 0, 3, f.pan0, pan_p(3)))))]   # a frame inside the slot's band: END lands over it
    st += [step(tk(2300), msg(batch(fill(rect(0, 420, 640, 4), 11), settle(0xFF, 4, 0xFF, 0, 0))))]   # a SETTLE that stops nothing: the batch presents
    vec("v4-batch", st)

    # v4-vscale — §6.6 "Mode 28 (`0x9C` per lens): off4 u16 · x s16 (or xL · xR) · y s16 · options u8 · H u16 (9 B, or 11
    # B per lens) — the v2 record drawn H rows tall (1..2048): output row r takes source row ⌊(2r + 1)·h / (2H)⌋ ...,
    # columns as they are; clip, options and transparency as mode 17 ... Order: no shadow (4) → length (1) → the lease
    # (3) → DRAW2 (9) → H (12) → the record (5). Allowed in a batch and in a self-test step." No lease op after the
    # first and no engine op, so the self-test form runs it (in a step); 3 and 9 are in `v4-vscale-draw`, 4 is host only.
    c = Cache2()
    r30 = c.add(image2(40, 30, pattern(40, 30, 451)))
    tall = c.add(image2(8, 200, runs_pattern(8, 200, 452)))
    holes = c.add(image2(20, 10, [0 if (i % 7) < 3 else 12 for i in range(200)]))
    st = [step(tk(1000), {"lease": "acquire"}, flags(DRAW2), msg(kf), *writes(c))]
    for m in [vscale(r30, 10, 10, 0x0F, 1),                                               # H 1: the source's middle row
              vscale(r30, 60, 10, 0x0F, 30),                                              # H = h
              vscale(r30, 110, 10, 0x0F, 60),                                             # H = 2h
              vscale(r30, 160, 10, 0x0F, 7),                                              # H 7: the rounding of the row map
              vscale(r30, 210, 100, 0x0F, 2048),                                          # H 2048: clipped at the bottom
              vscale(tall, 260, 0, 0x0F, 400),                                            # (2r + 1)·h past 16 bits
              vscale_pair(r30, 300, 316, 50, 0x0F, 45),                                   # per lens
              vscale(r30, -20, -10, 0x0F, 50), vscale(r30, 620, 470, 0x0F, 50),           # clipped at the panel's four edges
              vscale(holes, 360, 50, 0x1A, 25), vscale(holes, 390, 50, 0x27, 25),         # transparent at level 10; inverse at 7
              batch(fill(rect(420, 0, 100, 100), 3), clip(rect(430, 10, 50, 50)), vscale(r30, 420, 0, 0x0F, 90), hint(0, 99)),   # in a batch, clipped
              batch(fill(rect(530, 0, 100, 100), 4), vscale_pair(r30, 530, 546, 20, 0x0C, 15)),
              bad(vscale(r30, 0, 0, 0x0F, 30)[:-1]), bad(vscale(r30, 0, 0, 0x0F, 30) + b"\0"),   # 9 B, 11 B: 1
              bad(vscale_pair(r30, 0, 0, 0, 0x0F, 30)[:-1]),                              # 0x9C of 11 B: 1
              vscale(PAST, 0, 0, 0x0F, 0), vscale(r30, 0, 0, 0x0F, 2049),               # H 0 (and a record past the cache): 12 before 5; H 2049: 12
              vscale(PAST, 0, 0, 0x0F, 30),                                             # a record past the cache: 5
              batch(fill(rect(0, 460, 640, 4), 5), vscale(r30, 0, 0, 0x0F, 0))]:           # refused in a batch: the fill in the shadow, no present
        st.append(step(msg(m)))
    vec("v4-vscale", st)

    # v4-vscale-draw — §6.6 "DRAW's h0, h1, anchor (zero in C1, §5.4): the output height eased from h0 to h1 (both
    # 1..2048, or both 0 = unscaled); anchor 0 top · 1 centre (y + ((h − H) >> 1)) · 2 bottom (y + h − H), h the source's
    # height. On a bit-10 build §5.5's 'h0/h1 = 0' becomes: h0 and h1 both 0, or every step's eased H (after
    # substitution) inside 1..2048, else 12 — at a PLAY, a COMMIT and a fire alike; on RETARGET's restart path H is
    # clamped to 1..2048 as levels are (R1.10)"; §6.10 "an anchor outside the build's range is refused 5"; the two
    # bit-10 answers moved from v3 (B.2: `v3-params`' P = (0, 2) and `v3-order`'s anchor 1); mode 28's 9 and 3.
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 461)))
    ov = c.add(easing([900, 2300, 3500, 4300, 4620, 4600, 4420, 4096]))                   # an overshoot past E 4096
    sc = [c.add(prog(track(rect(20 + 150 * k, 40, 120, 120), 2, drawrec(4, pic, 30 + 150 * k, 60, h0=10, h1=60, anchor=k))))
          for k in range(3)]                                                              # anchors 0, 1, 2: 10 → 60 rows
    sc_out = c.add(prog(track(rect(470, 40, 120, 120), 2, drawrec(6, pic, 480, 60, ease=EASE_OUT, h0=30, h1=1, anchor=1))))
    sc_un = c.add(prog(track(rect(20, 200, 120, 60), 2, drawrec(4, pic, 30, 210, anchor=2))))       # h0 = h1 = 0: unscaled, anchor taken
    v3p = c.add(prog(track(rect(0, 280, 300, 60), 8, drawrec(4, pic, 10, 290, dx=50, pref0=pref(0, F_H0), pref1=pref(1, F_H1)))))
    v3a = c.add(prog(track(rect(170, 200, 100, 40), 2, drawrec(4, pic, 180, 205, anchor=1))))        # `v3-order`'s anchor 1, on the panel
    an3 = c.add(prog(track(rect(300, 200, 100, 40), 2, drawrec(4, pic, 310, 205, anchor=3)), bad=True))   # anchor 3: 5
    hp = c.add(prog(track(rect(320, 280, 300, 120), 4, drawrec(6, pic, 330, 290, pref0=pref(0, F_H0), pref1=pref(1, F_H1)))))
    rt = c.add(prog(track(rect(20, 300, 120, 160), 4, drawrec(8, pic, 30, 300, ease=TABLE, table=ov, pref0=pref(0, F_H0), pref1=pref(1, F_H1)))))
    bads = [c.add(prog(track(rect(400, 200, 100, 40), 2, drawrec(4, pic, 410, 205, h0=h0, h1=h1)))) for h0, h1 in
            [(0, 3000), (0, 1), (1, 0), (2049, 2049), (0, 2048)]]                          # 12, 12, 12, 12; (0, 2048): H 512.. — taken
    st = [step(tk(1000), {"lease": "acquire"}, flags(full), page(True), msg(kf), *writes(c))]
    t = 2000
    for k, p_ in enumerate(sc + [sc_out, sc_un]):
        st += [step(tk(t), msg(play(k % 4, P, p_, 0x5001 + k))), step(tk(t + P), wake()), step(tk(t + 5 * P), wake())]
        t += 300
    st += [step(tk(t), msg(play(0, P, v3p, 0x5010, P=(0, 2)))),                          # h0 0, h1 2 over 4 linear steps: H 1, 1, 2, 2: taken
           step(tk(t + 10), msg(play(1, P, v3a, 0x5011))),                                # anchor 1, unscaled: taken
           step(tk(t + 20), msg(play(2, P, an3, 0x5012)))]                                # anchor 3: 5
    t += 100
    for k, b_ in enumerate(bads):
        st.append(step(tk(t + 10 * k), msg(play(3, P, b_, 0x5020 + k))))
    t += 100
    # the H rule at a COMMIT and at a fire (list 0 bound to `hp`: h0 = P0, h1 = P1)
    st += [step(tk(t), msg(bind_list(0, NONE, 8, 0, 100, 1)),
                msg(bind_set(0, ANY, UP, 0, 1, 0, P, hp, [(K_ARG, 30), (K_PITCH, 0)])),    # h1 = c' × 100: c' 1 → 100
                msg(bind_set(1, ANY, DOWN, 0, -1, 0, P, hp, [(K_ARG, 3000), (K_ARG, 3000)])))]   # H 3000
    st += fire_at(t + 10, inp(RING, UP))                                                  # S 1: H 30 → 100, drew
    st += [step(tk(t + 20), msg(commit(0, 1, 0, 1, hp, (3000, 3000)))),                   # the H rule at a COMMIT: 12
           step(tk(t + 30), msg(commit(0, 1, 0, 1, hp, (30, 100)))),                      # taken: adopted
           step(tk(t + 40), inp(RING, DOWN)),                                             # S 2: the H rule at a fire: 12
           step(tk(t + 50), msg(play(1, P, hp, 0x5030, P=(0, 3000))))]                    # and at a PLAY: 12
    t += 400
    # RETARGET's restart path clamps H to 1..2048 (the overshoot table: 100 → 2040 passes 2048; 2040 → 5 passes 1)
    st += [step(tk(t), msg(play(2, P, rt, 0x5040, P=(100, 100)))), step(tk(t + P), wake()),
           step(tk(t + 2 * P), msg(retarget(2, (2040, 2040)))),
           step(tk(t + 6 * P), wake()), step(tk(t + 9 * P), wake()),
           step(tk(t + 10 * P), msg(retarget(2, (5, 5)))),
           step(tk(t + 14 * P), wake()), step(tk(t + 17 * P), wake())]
    t += 1000
    st += [step(tk(t), flags(ENGINE | BIND), msg(vscale(PAST, 0, 0, 0x0F, 0)), flags(full)),   # mode 28 with DRAW2 clear: 9 before 12
           step(tk(t + 10), {"lease": "release"}, msg(vscale(PAST, 0, 0, 0x0F, 0)))]          # no lease: 3 before 12
    vec("v4-vscale-draw", st)

    # v4-scaled-self — §6.6 "a scaled DRAW's source is a record — `self` with h0/h1 ≠ 0 is 12 (ruled on the fork's first
    # review pass: no use asks for a scaled capture, and no vector compared one) — at a PLAY, a COMMIT and a fire alike"
    # (C2-decisions M.2), at the place each check order puts step values: §5.5 "→ every step's values in range after
    # substitution ... (12) → for a PLAY with a track whose backdrop or any segment is `self`, the capture range ... (5)"
    # — and RETARGET runs the same checks from the walk on with its new parameters; §6.5 COMMIT "the program walk (5;
    # `self` 5) → areas (2) → a `none` backdrop's area (2) → step values (12)"; §6.2 step 10 "no `self` source or
    # backdrop (5) → areas (2) → ... → every step's values after substitution (12; with §6.6's H rule)". So at a COMMIT
    # and a fire the walk's `self` 5 comes before the values: those steps show which reason the order gives. The
    # look-alike that stays taken: the same DRAW unscaled (§6.6 "both 0 = unscaled"). A new vector, after DX: no
    # earlier file changes.
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 471)))
    SA, SB = rect(100, 100, 60, 40), rect(300, 100, 60, 40)                               # the two `self` areas (slots 0, 1)
    ss_b = prog(track(SA, 2, drawself(4, 100, 100, lvl=(4, 15), h0=10, h1=30)))           # scaled: H 10 → 30 (all in range)
    su_b = prog(track(SA, 2, drawself(4, 100, 100, lvl=(4, 15))))                         # the same DRAW unscaled
    ss, su = c.add(ss_b), c.add(su_b)
    sp = c.add(prog(track(SB, 2, drawself(4, 300, 100, lvl=(4, 15), pref0=pref(0, F_H0), pref1=pref(1, F_H1)))))   # h0 = P0, h1 = P1
    rp_b = prog(track(rect(100, 300, 120, 60), 2, drawrec(4, pic, 100, 0, pref0=pref(0, F_Y))))   # a record DRAW, y = P0
    rp = c.add(rp_b)
    assert len(rp_b) == len(ss_b) == len(su_b)                                            # the fire's record is overwritten in place
    cap0, cap1 = c.reserve(cap_total((60, 40))), c.reserve(cap_total((60, 40)))
    st = [step(tk(1000), {"lease": "acquire"}, flags(full), page(True), msg(kf), *writes(c))]
    t = 2000
    st += [step(tk(t), msg(play(0, P, ss, 0x6001, cap0))),                                # §6.6 at a PLAY: `self` with h0/h1 ≠ 0 → 12
           step(tk(t + 10), msg(play(0, P, ss, 0x6002, PAST))),                           # §5.5: the values (12) before the capture range (5): 12
           step(tk(t + 20), msg(play(0, P, su, 0x6003, PAST))),                           # the look-alike reaches the capture range: 5
           step(tk(t + 30), msg(play(0, P, su, 0x6004, cap0))),                           # the look-alike, unscaled ("both 0"): taken, step 1 drawn
           step(tk(t + 30 + P), wake()), step(tk(t + 30 + 3 * P), wake())]               # steps 2, 4 = T of the capture
    t = 2400
    st += [step(tk(t), msg(play(1, P, sp, 0x6010, cap1, (10, 30)))),                      # §6.6 "(after substitution)": scaled by P0, P1 → 12
           step(tk(t + 10), msg(play(1, P, sp, 0x6011, cap1, (0, 0)))),                   # the same program, unscaled by P: taken
           step(tk(t + 10 + P), wake()),
           step(tk(t + 20 + P), msg(retarget(1, (10, 30)))),                              # §5.5's checks at a RETARGET, new P scaling `self` → 12
           step(tk(t + 30 + P), msg(retarget(1, (0, 0)))),                                # the look-alike RETARGET: taken, restarted
           step(tk(t + 30 + 2 * P), wake())]
    t = 3000
    st += [step(tk(t), msg(bind_list(0, NONE, 8, 0, 10, 1)),                              # list 0 live (cursor 0), slot 2, prog rp:
                msg(bind_set(0, ANY, UP, 0, 1, 2, P, rp, [(K_PITCH, 300)]))),             # y = c' × 10 + 300 (the SET walks rp: no `self`)
           step(tk(t + 10), msg(commit(2, 1, 0, 0, ss))),                                 # §6.5 at a COMMIT: the walk's `self` 5 before step values
           step(tk(t + 20), msg(commit(2, 1, 0, 0, su))),                                 # the look-alike at a COMMIT: 5 as well (any `self`)
           step(tk(t + 30), msg(commit(2, 1, 0, 0, rp, (310,))))]                         # a record program: taken (END, outcome 3; no newest S: the cursor stays 0)
    t = 3200
    st += [step(tk(t), msg(cache_write2((rp, ss_b))), inp(RING, UP)),                     # §6.2 step 10 at a fire (S 1): rp's bytes now the scaled `self`: 5
           step(tk(t + 10), msg(cache_write2((rp, su_b))), inp(RING, UP)),                # the look-alike at a fire (S 2): 5 as well
           step(tk(t + 20), msg(cache_write2((rp, rp_b))), inp(RING, UP)),                # the record program back (S 3): drew, c' 1
           step(tk(t + 20), wake())]                                                      # step 1 of the local
    vec("v4-scaled-self", st)

    # v4-param-order — §6.2 step 9 "The parameters: Pi = arg (kind 0) · the item table's entry at c' + arg (kind 1; no
    # table, or c' + arg outside 0..count−1 → edge) · c' × pitch + arg (kind 2, computed in s32; outside s16 → refused
    # 12). The parameters are evaluated in index order, and the first that gives an edge or 12 decides the fire"
    # (C2-decisions G.3); §6.5 field 5 "1 edge", field 6 "reason (outcome 2)", "fields 10–14 only for outcome drew and
    # reason 17". The cursor stays at 0 through every edge and 12 (§6.4 "the cursor stays"), so each scroll fire has
    # c' 1: kind 1 with arg 10 names item 11 of 4 (edge), kind 2 with arg 32767 gives 10 + 32767 (12); arg 0 is inside
    # either way. The program names no parameter, so only step 9 decides. A new vector, after DX.
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 481)))
    itab = c.add(b"".join(u16(pic) for _ in range(4)))                                   # §6.3: count u16 off4 entries
    op_ = c.add(prog(track(rect(100, 300, 120, 60), 2, drawrec(4, pic, 100, 310))))       # no parameter in the program
    E, T12, OK1, OK2 = (K_ITEM, 10), (K_PITCH, 32767), (K_ITEM, 0), (K_PITCH, 0)          # an edge, a 12, and each kind inside
    def up(*params): return msg(bind_set(0, ANY, UP, 0, 1, 0, P, op_, list(params)))
    def tap(*params): return msg(bind_set(2, RING, TAP, 0, 0, 0, P, op_, list(params)))
    st = [step(tk(1000), {"lease": "acquire"}, flags(full), page(True), msg(kf), *writes(c)),
          step(tk(1010), msg(bind_list(0, itab, 4, 0, 10, 1)))]                           # list 0: 4 items, pitch 10, cursor 0
    t = 2000
    for k, (params, why) in enumerate([
            ((E, T12), "P0 an edge, P1 a 12: the first decides — edge"),
            ((T12, E), "P0 a 12, P1 an edge: the first decides — 12"),
            ((E, OK2), "the look-alike: only the edge (P1 inside) — edge"),
            ((OK1, T12), "the look-alike: only the 12 (P0 inside) — 12"),
            (((K_ARG, 7), (K_ARG, -7), E, T12), "the pair at P2, P3 behind two kind-0 values: edge"),
            (((K_ARG, 7), (K_ARG, -7), T12, E), "the pair at P2, P3 reversed: 12"),
            ((OK1, E, OK2, T12), "an edge at P1, a 12 at P3, inside values around them: edge"),
            ((OK2, T12, OK1, E), "a 12 at P1, an edge at P3: 12")]):
        st.append(step(tk(t + 10 * k), up(*params), inp(RING, UP)))                      # step 9's index order, as `why` says
    t = 2200
    st += [step(tk(t), msg(bind_list(0, NONE, 4, 0, 10, 2))),                             # no item table: kind 1 is an edge whatever its arg
           step(tk(t + 10), up(OK1, T12), inp(RING, UP)),                                 # "no table ... → edge" at P0 before P1's 12: edge
           step(tk(t + 20), up(T12, OK1), inp(RING, UP)),                                 # P0's 12 before P1's no-table edge: 12
           step(tk(t + 30), msg(bind_list(0, itab, 4, 1, 10, 3))),                        # the table back, the cursor 0 + 1 = 1 (§6.3 LIST's shift)
           step(tk(t + 40), tap(E, T12), inp(RING, TAP)),                                 # a tap (step 0, c' 1): P0's edge before P1's 12 — edge
           step(tk(t + 50), tap(T12, E), inp(RING, TAP)),                                 # a tap: P0's 12 before P1's edge — 12
           step(tk(t + 60), up(OK1, OK2), inp(RING, UP)),                                 # neither (c' 2: item 2, 20): drew, P0..P3 in fields 10–13
           step(tk(t + 60), wake())]                                                      # step 1 of the local
    vec("v4-param-order", st)

    for vec_ in v:
        vec_["contract"] = 2
        vec_["start"] = "zero"
        vec_["panel"] = True
        vec_["features"] = [FEATURES_C2, FEATURES_C3, FEATURES_C4] + V7_SETS   # C3 E.4 A16 (§7.13), §8.10, §12.13: build-neutral on a bit-11, a C4 and a §12 build
    return v

# ---- C3: effects (`FIRMWARE.md` §7; build C3's spec §3 DV and §4, `C3-decisions.md` A–G) -----------------------------
# Written from §7.2–§7.12 alone, with §5 and §6 where §7 extends them and §9's form. The v5 set adds no op: every v5
# vector carries "features": [0xdff], "panel": true and, per step, the C's "N", "W", "G" and "K" (spec §4). Two vectors
# that share a "pair" key hold the same messages under two wake schedules drawing different steps between the same two
# steps — §7.2 "The base", the fold invariant: both harnesses compare the pair's final "P" (spec §3 DV, §5).
EFFECTS = 0x0040                                   # §7.9 flag bit 6
FULL5 = DRAW2 | ENGINE | BIND | ZWRITE | EFFECTS   # 0x7c, ladder stage 5's flags (§7.9)
PIECES, SHRINK, GLYPHS = 4, 5, 6                   # §7.2 verbs
K_OLD, K_NEW = 0, 4                                # §7.2: PIECES kind 0 old (in place) · kind 4 `new` (DRAW, REVEAL, PIECES)
CELLS, RAIN = 0, 1                                 # §7.2 GLYPHS kinds
ROWS = 2                                           # §8.4 (C4): GLYPHS kind 2, text rows (DamageCaps bit 12)
BD_NEW = 0x21                                      # §7.2 backdrop `new`
BD_DECAY = 0x22                                    # §14.2 (DamageCaps bit 20): backdrop decay, its (f, s) the track header's reserved byte
OWN, LAND = 0x01, 0x02                             # §7.2 header flags
F_W0, F_W1, F_AUX0, F_AUX1 = 14, 15, 16, 17        # §7.2 pref codes 14..17 of a version-2 record
K_CUR = 3                                          # §7.8 SET's kind 3: cursor + arg, the cursor before the move
UNIFORM, RADIAL, RANDOM = 0, 1, 2                  # §7.4 model = aux1 & 3
FALL, FALL_EDGES = 3, 0x80                         # §12.7 (bit 17): model 3, the fall; aux1 bit 7 its edges
CAP = 8_000_000                                    # §7.12 the step budget's cap, in u

def anc(v=0, h=0): return v | h << 2               # §7.2 anchor: bits 0-1 vertical (0 top · 1 centre · 2 bottom), 2-3 horizontal
def seg2(verb, steps, w0=0, w1=0, aux0=0, aux1=0, **kw):
    """One 40-byte version-2 segment (§7.2): §5.4's 32 B, then w0 w1 aux0 aux1 u16 (PIECES reads w0, w1 as s16)."""
    return seg(verb, steps, **kw) + b"".join(u16(x & 0xFFFF) for x in (w0, w1, aux0, aux1))
def w2(n, **kw): return seg2(WAIT, n, **kw)
def f2(n, level, **kw): return seg2(FILL, n, kind=level, **kw)
def d2(n, src, x, y, dx=0, dy=0, lvl=(15, 15), opt=0, kind=K_RECORD, xR=None, dxR=None, **kw):
    """DRAW v2 (§7.5): a record (kind 0), `self` (2) or `new` (4); w0 w1 (the width), h0 h1, anchor, aux0 (the source
    window's first row) and aux1 (its height) through **kw."""
    return seg2(DRAW, n, kind=kind, src=src, xL=x, xR=xR or 0, y=y, dxL=dx, dxR=dxR or 0, dy=dy,
                lvl0=lvl[0], lvl1=lvl[1], opt=opt, **kw)
def dnew(n, x, y, **kw): return d2(n, 0, x, y, kind=K_NEW, **kw)
def r2(n, edge, kind, x, y, src=0, w=0, h=0, xR=None, **kw):
    """REVEAL v2: a record, `self`, a level (src; its width in dxL, its height in dy) or `new` (kind 4: the area's size)."""
    return seg2(REVEAL, n, kind=kind, src=src, xL=x, xR=xR or 0, y=y, dxL=w, dy=h, opt=edge, **kw)
def pc(n, kind, grid=(1, 1), model=UNIFORM, stagger=0, x=0, y=0, dx=0, dy=0, xR=None, dxR=None, lvl=(15, 15), seed=0,
       f=(0, 4096), vacate=0, opt=0, slant=0, crack=0, edge=0, edges=False, m=0, **kw):
    """PIECES (§7.4): aux0 = gw | gh << 8, aux1 = model | stagger << 8, w0 = f0 and w1 = f1 (s16, in 1/4096), h0 the
    seed, src the vacate level (layer old; layer new's src must be 0). §12.7 model 3 (FALL): y the cut offset bound B,
    x the drift centre, dx the drift gain, dy the fall; h1 = A | crack << 8 | edge << 12 (an `h1` in kw wins), aux1 bits
    2-6 m and bit 7 edges."""
    h1 = kw.pop("h1", slant | crack << 8 | edge << 12)
    return seg2(PIECES, n, kind=kind, src=vacate, xL=x, xR=xR or 0, y=y, dxL=dx, dxR=dxR or 0, dy=dy,
                lvl0=lvl[0], lvl1=lvl[1], opt=opt, h0=seed, h1=h1, w0=f[0], w1=f[1],
                aux0=grid[0] | grid[1] << 8, aux1=model | m << 2 | (FALL_EDGES if edges else 0) | stagger << 8, **kw)
def sh(n, w=(0, 0), h=(0, 0), an=0, vacate=0, lvl=(15, 15), **kw):
    """SHRINK (§7.5): w0 w1 and h0 h1 (both 0 = that axis unscaled), anchor bits 0-3, src the vacate level."""
    return seg2(SHRINK, n, src=vacate, lvl0=lvl[0], lvl1=lvl[1], h0=h[0], h1=h[1], w0=w[0], w1=w[1], anchor=an, **kw)
def gly(n, kind, src, aux0=0, x=0, y=0, dx=0, dy=0, xR=None, dxR=None, lvl=(15, 15), seed=0, opt=0, **kw):
    """GLYPHS (§7.6): CELLS (src a cell table, aux0 the list's index) or RAIN (src a rain record, aux0 0); x, y, dx, dy
    are offsets; h0 the seed."""
    return seg2(GLYPHS, n, kind=kind, src=src, xL=x, xR=xR or 0, y=y, dxL=dx, dxR=dxR or 0, dy=dy,
                lvl0=lvl[0], lvl1=lvl[1], opt=opt, h0=seed, aux0=aux0, **kw)
def prog2(*tracks, fl=0, ntracks=None, length=None, tail=b"", bad=False, res=(0, 0), reg=True):
    """A version-2 program record (§7.2): version 2 · tracks · length u16 · flags (bit 0 OWN, bit 1 LAND) · 0 · 0 u16.
    `reg` False builds bytes the self-check does not expect a message to name (the budget's trial programs)."""
    body = b"".join(tracks) + tail
    rec = (bytes([2, len(tracks) if ntracks is None else ntracks]) + u16(8 + len(body) if length is None else length)
           + bytes([fl, res[0]]) + u16(res[1]) + body)
    if reg: (BAD_SHAPE if bad else WELL_FORMED).add(rec)
    return rec
FLOW = 7                                           # §12.4 (DamageCaps bit 14): verb 7
VAC_NEW, VAC_ATT = 0x10, 0x11                      # §12.2 (bit 14): `src`'s low byte — `new` at rest · attached (the high byte the ramp)
AXIS_H = 1                                         # §12.4: FLOW aux0 bit 0 (0 V, the column pairs · 1 H, the rows)
SH_CARRY, SH_PROFILE = 0x01, 0x02                  # §12.5 (bit 15): SHRINK opt bit 0 the carry, bit 1 the row profile (aux0)
def profile(Pl, n=None, res=0):
    """§12.3 (bit 14): a line profile — n u8 (1..128) · 0 u8 · P[n] u16 (each 0..4095), padded to 4 B."""
    return pad4(bytes([len(Pl) if n is None else n, res]) + b"".join(u16(x) for x in Pl))
def fl2(n, kind, prof4, f=(0, 4096), axis=0, vacate=0, lvl=(15, 15), **kw):
    """FLOW (§12.4): kind 0 old (in place, axis V) or 4 new; h1 the profile, w0 w1 f0 f1 (s16, in 1/4096), aux0 the axis,
    src the vacate (kind 0; 0 on kind 4)."""
    return seg2(FLOW, n, kind=kind, src=vacate, lvl0=lvl[0], lvl1=lvl[1], h1=prof4, w0=f[0], w1=f[1], aux0=axis, **kw)
BURN = 8                                           # §12.6 (DamageCaps bit 16): verb 8
def bn(n, edge4, y=0, dy=0, tmax=0, kw=1, s=0, fl=1, hot=15, tip=5, scorch=3, ember=11, dens=0, char=1, below=0, seed=0, w1=0, **kws):
    """BURN (§12.6): y H0, dy D, h1 the ragged edge (a line profile), w0 hot | tip << 4 | scorch << 8 | ember << 12, w1 the
    ember density | char << 8 (`w1` adds its reserved bits), aux0 Tmax | kw << 8, aux1 S | fl << 8, h0 the seed, src the below."""
    return seg2(BURN, n, src=below, y=y, dy=dy, h0=seed, h1=edge4, w0=hot | tip << 4 | scorch << 8 | ember << 12, w1=dens | char << 8 | w1,
                aux0=tmax | kw << 8, aux1=s | fl << 8, **kws)
TILES = 9                                          # §13.3 (DamageCaps bit 18): verb 9
T_TAKE, T_USE, T_LAND, T_OLD, T_NEW, T_GLOW, T_GLOWALL = 1, 2, 4, 8, 0x10, 0x20, 0x40   # §13.3 the tile record's flags
SC_RANDOM, SC_SWEEP, SC_RADIAL, SC_BOLT = 0, 1, 2, 3   # §13.3 form bits 0-1 the schedule
PA_FLOCK, PA_DRIFT, PA_RADIAL, PA_TWINKLE = 0, 1, 2, 3   # bits 2-3 the path
DR_DOT, DR_STREAK, DR_FRAG = 0, 1, 2                # bits 4-5 the draw (3 is 5)
def tile_rec(tw=4, th=4, flags=0, sched=0, path=0, draw=0, form=None, lift0=0, land0=0, span=0, jit=0, lag=0, lspan=0, cx=0, cy=0,
             life=1, nlife=1, flight=1, lv=0, sw=1, sh=1, m=1, slag=0, dep=0, G=0, ov=0xFFFF, sb=0, vb=0, P=(0,) * 8):
    """§13.3: a tile record (48 B) — tw th flags form u8 · lift0 land0 u16 · span jit lag lspan u8 · cx cy s16 · life nlife
    flight lv sw sh m slag dep G u8 · ov sb vb u16 · P[8] s16; `form` (when given) replaces sched | path << 2 | draw << 4."""
    f = sched | path << 2 | draw << 4 if form is None else form
    return (bytes([tw, th, flags, f]) + u16(lift0) + u16(land0) + bytes([span, jit, lag, lspan]) + s16(cx) + s16(cy)
            + bytes([life, nlife, flight, lv, sw, sh, m, slag, dep, G]) + u16(ov) + u16(sb) + u16(vb) + b"".join(s16(x) for x in P))
def tl(n, rec4, seed=0, lvl=(15, 15), dens=0, S=0, tau0=0, **kw):
    """TILES (§13.3): src the tile record, h0 σ, lvl0 lvl1 the specks' level, w0 the density, w1 S, aux0 τ0."""
    return seg2(TILES, n, src=rec4, h0=seed, lvl0=lvl[0], lvl1=lvl[1], w0=dens, w1=S, aux0=tau0, **kw)
def tiles_term(buf, s, A, Wa, Ha):
    """§13.9's TILES term (ruled: §7.12's 1,024 a track, no second): 4·A + 128·T_n, 10·A more with GLOW, the specks' — dot
    sb·(192 + 12·m·sw·sh), streak sb·512 + 24·16·vb, fragment sb·(192 + 12·tw·th) —, an overlay's own 1,024 with its record's
    term at 24 u a visit, and the bolt column's 256·(2^d + 1) + 16·2^d·rows."""
    o = s["src"] * 4
    tw, th, fl, form = buf[o:o + 4]
    sw, sh_, m = buf[o + 20], buf[o + 21], buf[o + 22]
    ov, sb, vb = rd16(buf, o + 26), rd16(buf, o + 28), rd16(buf, o + 30)
    draw, rows = form >> 4 & 3, -(-Ha // th)
    specks = {DR_DOT: sb * (192 + 12 * m * sw * sh_), DR_STREAK: sb * 512 + 24 * 16 * vb, DR_FRAG: sb * (192 + 12 * tw * th)}[draw]
    over = 0
    if ov != 0xFFFF:
        r4 = rd16(buf, ov * 4 + 4)
        over = 1024 + lines_term(buf, r4, buf[ov * 4 + 3], 24)
        if form & 3 == SC_BOLT: over += 256 * (2 ** buf[r4 * 4] + 1) + 16 * 2 ** buf[r4 * 4] * rows
    return 4 * A + 128 * (-(-Wa // tw) * rows) + (10 * A if fl & T_GLOW else 0) + specks + over
LINES = 10                                         # §13.8 (DamageCaps bit 19): verb 10
L_MESH, L_BOLT = 0, 1                              # its kinds
CONTOURS, EDGES = 0, 1                             # §13.8 MESH: byte 0 of its record
def mesh_rec(loops=(), verts=(), edges=(), type=None, cstep=0, f=1000, near=100, dist=1000, eye=0, tilt=0, depth=0, vb=600, count=None, ne=None):
    """§13.8's MESH record: type cstep u8 · f near u16 · dist s16 · eye tilt depth vb count ne u16, then CONTOURS' `loops`
    (each n u16, then n × x y s16) or EDGES' `verts` (x y z s16) and `edges` (a b u16); padded to 4 B."""
    t = (EDGES if verts else CONTOURS) if type is None else type
    n_ = (len(verts) if t == EDGES else len(loops)) if count is None else count
    return pad4(bytes([t, cstep]) + u16(f) + u16(near) + s16(dist) + u16(eye) + u16(tilt) + u16(depth) + u16(vb) + u16(n_) + u16(len(edges) if ne is None else ne)
                + b"".join(u16(len(l)) + b"".join(s16(q) for p_ in l for q in p_) for l in loops)
                + b"".join(s16(q) for v_ in verts for q in v_) + b"".join(u16(q) for e_ in edges for q in e_))
def bolt_rec(d=4, br=0, fl=1, halo=0, amp=200, bd=0, vb=600, z7=0, tail=bytes(6)):
    """§13.8's BOLT record (16 B): d br fl halo u8 · amp u16 (1/16 px) · bd s8 · 0 · vb u16 · 0 × 6."""
    return bytes([d, br, fl, halo]) + u16(amp) + bytes([bd & 0xFF, z7]) + u16(vb) + tail
def ln(n, kind, rec4, x, y, dx=0, dy=0, xR=None, dxR=None, lvl=(15, 15), w=(256, 256), a=(0, 0), seed=0, opt=0, **kw):
    """LINES (§13.8): src the MESH or BOLT record, (x, y) → (x + dx, y + dy) the anchor, w0 w1 MESH's scale (Q8) or BOLT's
    progress (Q12), aux0 aux1 MESH's angles (1/1024 turn) or BOLT's end (px), both s16, h0 the seed."""
    return seg2(LINES, n, kind=kind, src=rec4, xL=x, xR=xR or 0, y=y, dxL=dx, dxR=dxR or 0, dy=dy, lvl0=lvl[0], lvl1=lvl[1], opt=opt, h0=seed,
                w0=w[0], w1=w[1], aux0=a[0], aux1=a[1], **kw)
def lmesh(n, rec4, x, y, **kw): return ln(n, L_MESH, rec4, x, y, **kw)
def lbolt(n, rec4, x, y, to, w=(4096, 4096), **kw): return ln(n, L_BOLT, rec4, x, y, a=to, w=w, **kw)
def lines_term(buf, src, kind, rate):
    """§13.9's m of the record at off4 `src`: MESH 512·Np + 128·Ne (CONTOURS Np = Σn, twice with depth > 0, and Ne = Σn, or 3·Σn
    with depth; EDGES 2·ne and ne), BOLT 256·Nb + 128·Ne (Nb = 2^d + 1 + br·(2^db + 1), Ne = 3·(2^d + br·2^db), db = max(d − 2,
    1)), each with `rate`·16·vb — 20 u a visit on a LINES track, 24 u in an overlay."""
    o = src * 4
    if kind == L_BOLT:
        d, br, db = buf[o], buf[o + 1], max(buf[o] - 2, 1)
        return 256 * (2 ** d + 1 + br * (2 ** db + 1)) + 128 * 3 * (2 ** d + br * 2 ** db) + rate * 16 * rd16(buf, o + 8)
    deep, vb, count, ne = rd16(buf, o + 12) > 0, rd16(buf, o + 14), rd16(buf, o + 16), rd16(buf, o + 18)
    if buf[o] == EDGES: np_, lines = 2 * ne, ne
    else:
        n, q = 0, o + 20
        for _ in range(count): k = rd16(buf, q); n += k; q += 2 + 4 * k
        np_, lines = (2 * n, 3 * n) if deep else (n, n)
    return 512 * np_ + 128 * lines + rate * 16 * vb
# Three pieces of the logo (`design/brand/damage-logo.png`, its drawing scaled to 600 × 74 px: each piece's outline traced on
# the pixel edges and simplified to 1.5 px), x and y of the drawing: pieces at x 157..231, 241..313 and 324..376.
LETTERS = [[(188, 13), (198, 13), (199, 19), (214, 36), (219, 45), (228, 51), (232, 60), (218, 60), (195, 29), (190, 32), (183, 42), (170, 60), (157, 60),
            (164, 51), (162, 49), (168, 46), (178, 30), (181, 29), (189, 18), (187, 15), (160, 14)],
           [(256, 15), (262, 18), (264, 24), (270, 31), (275, 33), (274, 35), (278, 40), (287, 33), (300, 17), (314, 17), (314, 33), (304, 34), (301, 31),
            (286, 46), (288, 49), (283, 49), (278, 53), (270, 48), (271, 45), (259, 33), (255, 32), (254, 61), (241, 61), (241, 47), (243, 47), (242, 17), (255, 17)],
           [(354, 15), (365, 15), (365, 18), (372, 24), (377, 33), (364, 33), (360, 28), (352, 36), (342, 52), (336, 60), (324, 59), (331, 51), (330, 48),
            (343, 36), (349, 24), (356, 18)]]
def letters(): return [[(x - 267, y - 37) for x, y in l] for l in LETTERS]                 # about their own centre
CUBE = [(x, y, z) for z in (-40, 40) for y in (-40, 40) for x in (-40, 40)]
CUBE_E = [(a, a | b) for a in range(8) for b in (1, 2, 4) if not a & b]
def glyph(w, h, levels): return bytes([w, h]) + rle(levels)           # a v1 glyph record (§4)
def pad4(b): return b + bytes(-len(b) % 4)
def font224(entries): return b"".join(u16(o) for o in entries)         # §7.6, §4: 224 × off4, code c → entry c − 32
def alphabet(codes, n=None): return pad4(bytes([len(codes) if n is None else n]) + bytes(codes))
def cell(bx, by, bw, bh, font, old, new, fill=0xFF, opt=15):
    """One cell (§7.6, 12 B): bx by s16 · bw bh u8 · font off4 u16 · old new fill opt u8."""
    return s16(bx) + s16(by) + bytes([bw, bh]) + u16(font) + bytes([old, new, fill, opt])
def cell_list(alpha, noise, cells, count=None, res=0):
    """A cell list (§7.6): count u16 · alphabet off4 u16 · noise u8 · 0 · 0 · 0, then the cells."""
    return u16(len(cells) if count is None else count) + u16(alpha) + bytes([noise, res, 0, 0]) + b"".join(cells)
def cell_table(lists, n=None, res=0):
    """A cell table (§7.6): n u16 · 0 u16 · off4[n] u16, padded to 4 B."""
    return pad4(u16(len(lists) if n is None else n) + u16(res) + b"".join(u16(o) for o in lists))
def rain_rec(cols, trail, cw, ch, font, alpha, head=15, tail=3, reveal=0, fill=0, spread=0, flicker=1, res=0):
    """A rain record (§7.6, 16 B): cols trail cw ch u8 · font alphabet off4 u16 · headLvl tailLvl reveal fillLvl spread
    flicker u8 · 0 u16."""
    return (bytes([cols, trail, cw, ch]) + u16(font) + u16(alpha) + bytes([head, tail, reveal, fill, spread, flicker])
            + u16(res))
def play_after(slot, period, prog4, tag, after, P=()):                 # §7.7 mode 26 sub 8: 15 B after [26][8]
    return bytes([26, 8, slot, period]) + u16(prog4) + u16(tag) + bytes([after]) + _p4(P)
def bind_ring(lst, items, count, shift, pitch, mark, fl=1):            # §7.8 mode 27 sub 4: LIST's 10 B, then flags u8
    return bytes([27, 4, lst]) + u16(items) + u16(count) + s16(shift) + s16(pitch) + bytes([mark, fl])

# ---- the program reader and §7.12's budget calculator (spec §3 DV: "a budget calculator for v5-budget"; DM's
# `Motion.kt` calculator is its twin). It reads the bytes a vector writes, so the self-check also decodes every
# program a PLAY, PLAY-AFTER, SET or COMMIT names through it.
SEG_NAMES = ("verb", "steps", "ease", "kind", "src", "xL", "xR", "y", "dxL", "dxR", "dy", "lvl0", "lvl1", "opt", "res0",
             "table", "h0", "h1", "anchor", "res1", "pref0", "pref1")
SEG_FMT = struct.Struct("<4BH6h4B3H4B")            # §5.4's 32-byte segment
PREF_FIELDS = {0: ("src",), 1: ("xL",), 2: ("xR",), 3: ("xL", "xR"), 4: ("y",), 5: ("dxL",), 6: ("dxR",), 7: ("dxL", "dxR"),
               8: ("dy",), 9: ("lvl0",), 10: ("lvl1",), 11: ("h0",), 12: ("h1",), 13: ("steps",), 14: ("w0",), 15: ("w1",),
               16: ("aux0",), 17: ("aux1",)}
def rd16(b, p): return b[p] | b[p + 1] << 8
def parse_prog(buf, off):
    """Walk a program record at byte `off` (§5.4, §7.2) → (version, flags, length, tracks); a track is (backdrop,
    (rectL, rectR), segments) with a rect (l, t, w, h) and a segment a dict of its fields. ValueError when it does not
    end at its length."""
    if off + 4 > len(buf): raise ValueError("header past the cache")
    ver, nt, ln = buf[off], buf[off + 1], rd16(buf, off + 2)
    hdr, ss = (8, 40) if ver == 2 else (4, 32)
    fl = buf[off + 4] if ver == 2 and off + 5 <= len(buf) else 0
    p, tracks = off + hdr, []
    for _ in range(nt):
        if p + 4 > len(buf): raise ValueError("track past the cache")
        ns, bd, pl = buf[p], buf[p + 1], buf[p + 2]
        if p + 4 + (16 if pl else 8) > len(buf): raise ValueError("track past the cache")
        rL = struct.unpack_from("<4H", buf, p + 4)
        rR = struct.unpack_from("<4H", buf, p + 12) if pl else rL
        p += 4 + (16 if pl else 8)
        segs = []
        for _ in range(ns):
            if p + ss > len(buf): raise ValueError("segment past the cache")
            d = dict(zip(SEG_NAMES, SEG_FMT.unpack_from(buf, p)))
            if ver == 2: d.update(zip(("w0", "w1", "aux0", "aux1"), struct.unpack_from("<4H", buf, p + 32)))
            segs.append(d); p += ss
        tracks.append((bd, (rL, rR), segs))
    if p - off != ln: raise ValueError(f"walked {p - off} B, the header says {ln}")
    return ver, fl, ln, tracks
def subst(sg, P):
    """A segment's fields after §5.4's substitution (u8 fields take the low byte, u16 fields the whole value)."""
    d = dict(sg)
    for pr in (sg["pref0"], sg["pref1"]):
        if pr & 0x80:
            val = tuple(P)[pr & 3] if (pr & 3) < len(P) else 0
            for name in PREF_FIELDS.get((pr >> 2) & 0x1F, ()):
                d[name] = val & 0xFF if name in ("lvl0", "lvl1", "steps") else val & 0xFFFF if name in (
                    "src", "h0", "h1", "w0", "w1", "aux0", "aux1") else val
    return d
def rle_walk(buf, p, npix):
    """The tokens of an RLE stream at byte p (the v1 token format) up to npix pixels → [(first pixel, count, bytes)]."""
    out, px = [], 0
    while px < npix:
        b0 = buf[p]
        if b0 >> 4: n, nb = b0 >> 4, 1
        elif buf[p + 1]: n, nb = buf[p + 1], 2
        else: n, nb = rd16(buf, p + 2), 4
        if n == 0: raise ValueError("a token of 0 pixels")
        out.append((px, n, nb)); px += n; p += nb
    return out
def rec_L(buf, off4, a0=0, a1=0, memo=None):
    """A v2 record's width, height and L (§7.12): the bytes of the tokens that hold a pixel of the source's rows — the
    window's rows a0 .. a0 + a1 − 1, or every row when a1 = 0."""
    memo = {} if memo is None else memo
    if ("L", off4, a0, a1) not in memo:
        off = off4 * 4
        w, h = rd16(buf, off), rd16(buf, off + 2)
        lo, hi = (a0, a0 + a1) if a1 else (0, h)
        memo["L", off4, a0, a1] = w, h, sum(nb for px, n, nb in rle_walk(buf, off + 4, w * h)
                                            if px // w < hi and (px + n - 1) // w >= lo)
    return memo["L", off4, a0, a1]
def glyph_at(buf, font4, code, memo):
    """(w·h, the RLE's bytes) of the v1 glyph record a code names in a font (§7.6: entry code − 32)."""
    g = rd16(buf, font4 * 4 + 2 * (code - 32)) * 4
    if ("g", g) not in memo:
        w, h = buf[g], buf[g + 1]
        memo["g", g] = w * h, sum(nb for _, _, nb in rle_walk(buf, g + 2, w * h))
    return memo["g", g]
def cells_term(buf, s, Wa, Ha, memo):
    """§7.12 GLYPHS CELLS: Σ over the list's cells of min(bw, Wa)·min(bh, Ha) + 16·Lg_c + 10·g_c + 64, Lg_c the longest
    RLE and g_c the largest w·h (each its own maximum) among the glyphs the cell's old, new and alphabet codes name in
    its font — codes 0 and 32 name none; a cell that names none counts its box and 64."""
    lst = rd16(buf, s["src"] * 4 + 4 + 2 * s["aux0"]) * 4
    alpha = rd16(buf, lst + 2) * 4
    codes = list(buf[alpha + 1:alpha + 1 + buf[alpha]])
    t = 0
    for i in range(rd16(buf, lst)):
        c = lst + 8 + 12 * i
        bw, bh, font = buf[c + 4], buf[c + 5], rd16(buf, c + 6)
        gs = [glyph_at(buf, font, x, memo) for x in [buf[c + 8], buf[c + 9]] + codes if x not in (0, 32)]
        t += min(bw, Wa) * min(bh, Ha) + 64 + (16 * max(g[1] for g in gs) + 10 * max(g[0] for g in gs) if gs else 0)
    return t
def rain_term(buf, s, A, count32, memo):
    """§7.12 GLYPHS RAIN (as ruled, C3-decisions Y, C-5): A + cols·trail·(cw·ch + 64 + G), with G = 16·Lg + 10·cw·ch when
    the alphabet holds a code other than 32, else 0, and Lg the longest RLE length among the glyph records the alphabet's
    codes other than 32 name in its font (§7.6: code 32 names no glyph). `count32` builds the reading the contract did
    not take — code 32 naming its glyph like any code — which v5-budget's second rC pair still carries."""
    r = s["src"] * 4
    cols, trail, cw, ch, font, alpha = buf[r], buf[r + 1], buf[r + 2], buf[r + 3], rd16(buf, r + 4), rd16(buf, r + 6) * 4
    codes = [x for x in buf[alpha + 1:alpha + 1 + buf[alpha]] if count32 or x != 32]
    G = 16 * max(glyph_at(buf, font, x, memo)[1] for x in codes) + 10 * cw * ch if codes else 0
    return A + cols * trail * (cw * ch + 64 + G)
def sx16(b, p): v = rd16(b, p); return v - 0x10000 if v & 0x8000 else v
def rows_named(buf, s):
    """§8.4: the (q, record byte offset) of each row a ROWS segment names — r_i = aux0 (s16) + i for i < m (aux1 bits
    0–5); on a RING table (flags bit 0) q = r_i mod n, never negative; on a plain one a row outside 0..n − 1 names
    nothing (left out)."""
    t = s["src"] * 4
    n, ring = rd16(buf, t), buf[t + 6] & 1
    a0 = s["aux0"] - 0x10000 if s["aux0"] & 0x8000 else s["aux0"]
    out = []
    for i in range(s["aux1"] & 0x3F):
        r = a0 + i
        if ring: r %= n
        elif not 0 <= r < n: continue
        out.append((r, rd16(buf, t + 8 + 2 * r) * 4))
    return out
def row_items(buf, rec):
    """§8.4 the items of the row record at byte `rec` (`len u16 · top s8 · h u8`, then items filling len): RUN (1, opt,
    font4, x, y, [(code, adv)]), PIECE (2, opt, rec4, x, y), FILL (3, opt, x, y, w, h). ValueError when they do not fill
    len exactly or a type is not 1..3."""
    end, p, out = rec + rd16(buf, rec), rec + 4, []
    while p < end:
        ty, opt = buf[p], buf[p + 1]
        if ty == 1:
            n = buf[p + 8]
            out.append((1, opt, rd16(buf, p + 2), sx16(buf, p + 4), sx16(buf, p + 6),
                        [(buf[p + 10 + 2 * k], buf[p + 11 + 2 * k] - (256 if buf[p + 11 + 2 * k] & 0x80 else 0)) for k in range(n)]))
            p += 10 + 2 * n
        elif ty == 2: out.append((2, opt, rd16(buf, p + 2), sx16(buf, p + 4), sx16(buf, p + 6))); p += 8
        elif ty == 3: out.append((3, opt, sx16(buf, p + 2), sx16(buf, p + 4), rd16(buf, p + 6), buf[p + 8])); p += 10
        else: raise ValueError(f"row item type {ty}")
    if p != end: raise ValueError("row items past len")
    return out
def rows_noise(buf, s):
    """§8.4: the alphabet's codes a ROWS segment walks — only with role 1 or 2 (aux1 bits 8–9) and N ≥ 1 (h1 bits 0–7)."""
    if not ((s["aux1"] >> 8) & 3 and s["h1"] & 0xFF): return []
    a = rd16(buf, s["src"] * 4 + 4) * 4
    return list(buf[a + 1:a + 1 + buf[a]])
def rows_term(buf, s, Wa, Ha, memo):
    """§8.5 GLYPHS ROWS: Σ over the rows the segment names (the cull not counted) of 64 + its items' terms — RUN 64 + Σ
    over its codes other than 0 and 32 of 16·Lg + 10·g + 64 (Lg the longest RLE, g the largest w·h among the code's glyph
    and, with role 1 or 2 and N ≥ 1, the alphabet's codes' in the RUN's font), PIECE 16·L + 10·w·h + 64, FILL
    min(w, Wa)·min(h, Ha) + 64. Roles change no term. With opt bit 3 (box) each such code adds min(max(adv, 0), Wa)·
    min(h, Ha) + 372, h the row record's; with opt bit 0 (scale) the row adds 64 + 4·min(P, Ha), P the table's pitch."""
    alpha = [x for x in rows_noise(buf, s) if x != 32]
    box = s["opt"] & 8
    total = 0
    for _, rec in rows_named(buf, s):
        total += 64
        if s["opt"] & 1: total += 64 + 4 * min(sx16(buf, s["src"] * 4 + 2), Ha)
        h = buf[rec + 3]
        for it in row_items(buf, rec):
            if it[0] == 1:
                total += 64
                for code, adv in it[5]:
                    if code in (0, 32): continue
                    gs = [glyph_at(buf, it[2], x, memo) for x in [code] + alpha]
                    total += 16 * max(g[1] for g in gs) + 10 * max(g[0] for g in gs) + 64
                    if box: total += min(max(adv, 0), Wa) * min(h, Ha) + 372
            elif it[0] == 2:
                w, h, L = rec_L(buf, it[2], memo=memo)
                total += 16 * L + 10 * w * h + 64
            else: total += min(it[4], Wa) * min(it[5], Ha) + 64
    return total
def cost(buf, off4, P=(), count32=False, memo=None):
    """§7.12's C of the program at `off4` under parameters P, unsigned and unbounded (Python ints): per track 1,024 + the
    backdrop's term + the largest of its segments' terms, from both lenses' rects (A the larger area, Wa and Ha the larger
    width and height); a LAND program adds its owned rect's area, the larger lens's. `memo` caches record and glyph
    walks for one cache whose records do not move."""
    memo = {} if memo is None else memo
    ver, fl, _, tracks = parse_prog(buf, off4 * 4)
    total = 0
    for bd, (rL, rR), segs in tracks:
        A, Wa, Ha = max(rL[2] * rL[3], rR[2] * rR[3]), max(rL[2], rR[2]), max(rL[3], rR[3])
        bdt = A if bd <= 15 or bd == BD_NEW else 10 * A if bd == BD_SELF else 3 * A if bd == BD_DECAY else 0   # §14.8: 0x22 3·A
        terms = [0]
        for sg in segs:
            s = subst(sg, P)
            vb, k = s["verb"], s["kind"]
            wide = ver == 2 and bool(s["w0"] or s["w1"])           # "when its width scales"
            if vb == FILL: t = A
            elif vb in (DRAW, REVEAL) and k == K_RECORD:
                a0, a1 = (s["aux0"], s["aux1"]) if ver == 2 and vb == DRAW else (0, 0)
                rw, _, L = rec_L(buf, s["src"], a0, a1, memo)
                t = 26 * L + (10 * A + rw * Ha if vb == DRAW and wide else 4 * A)
            elif vb in (DRAW, REVEAL) and k == K_SELF: t = 10 * A
            elif vb == REVEAL: t = A                               # a level or `new`
            elif vb == DRAW: t = 10 * A if wide else 3 * A          # `new`
            elif vb == PIECES:                                     # §12.9: model 3 3·A + 16·gw·Ha, + 20·(gw·Ha + gh·Wa) with edges
                gw, gh = s["aux0"] & 0xFF, s["aux0"] >> 8
                t = 3 * A + ((16 * gw * Ha + (20 * (gw * Ha + gh * Wa) if s["aux1"] & FALL_EDGES else 0)) if s["aux1"] & 3 == FALL else 0)
            elif vb == SHRINK: t = (13 * A if wide else 3 * A) + (64 * Ha if s["opt"] & SH_PROFILE else 0)   # §12.9: 64·Ha with a profile
            elif vb == FLOW: t = 3 * A + 64 * (Ha if s["aux0"] & AXIS_H else (Wa + 1) >> 1)             # §12.9: 3·A + 64·NL
            elif vb == BURN:                                       # §12.9: 3·A + 10·Wa·min(S + Tmax, Ha) + 64·(NL + ⌈NL / kw⌉ + 1)
                tm, nl = s["aux0"] & 0xFF, (Wa + 1) >> 1
                k_ = s["aux0"] >> 8 if tm else 1                    # "kw read as 1 when Tmax is 0"
                t = 3 * A + 10 * Wa * min((s["aux1"] & 0xFF) + tm, Ha) + 64 * (nl + (nl + k_ - 1) // k_ + 1)
            elif vb == TILES: t = tiles_term(buf, s, A, Wa, Ha)
            elif vb == LINES: t = lines_term(buf, s["src"], k, 20)
            elif vb == GLYPHS and k == CELLS: t = cells_term(buf, s, Wa, Ha, memo)
            elif vb == GLYPHS and k == RAIN: t = rain_term(buf, s, A, count32, memo)
            elif vb == GLYPHS and k == ROWS: t = rows_term(buf, s, Wa, Ha, memo)
            elif vb == GLYPHS: raise ValueError(f"GLYPHS kind {k}")
            else: t = 0
            terms.append(t)
        total += 1024 + bdt + max(terms)
    if fl & LAND:
        def box(i):
            rs = [r[i] for _, r, _ in tracks]
            return ((max(q[0] + q[2] for q in rs) - min(q[0] for q in rs))
                    * (max(q[1] + q[3] for q in rs) - min(q[1] for q in rs)))
        total += max(box(0), box(1))
    return total
def pcost(c, rec, P=(), count32=False, memo=None):
    """`cost` of a record not yet in the cache `c` (Cache2): laid after the cache's bytes, 4-byte aligned."""
    buf = bytearray(c.buf) + bytes(-len(c.buf) % 4)
    off4 = len(buf) // 4
    return cost(buf + rec, off4, P, count32, memo)
def walk_glyphs(buf, off):
    """The self-check's reader for what a GLYPHS segment names (§7.6): for each GLYPHS segment of a program whose src
    and aux0 no pref replaces, the cell table, the list aux0 picks, its alphabet and cells, or the rain record and its
    alphabet, every field in its range, and every glyph a code names decoding to its w·h. Returns the structures read."""
    ver, _, _, tracks = parse_prog(buf, off)
    n = 0
    def glyphs(font4, codes):
        for x in codes:
            if x in (0, 32): continue
            g = rd16(buf, font4 * 4 + 2 * (x - 32)) * 4
            assert g + 2 <= len(buf) and buf[g] and buf[g + 1], f"glyph {x} of font {font4}"
            rle_walk(buf, g + 2, buf[g] * buf[g + 1])
    def alpha_codes(a4):
        a = a4 * 4
        assert 1 <= buf[a] <= 224 and all(32 <= x <= 255 for x in buf[a + 1:a + 1 + buf[a]]), f"alphabet {a4}"
        return list(buf[a + 1:a + 1 + buf[a]])
    for _, _, segs in tracks:
        for s in segs:
            if ver != 2 or s["verb"] != GLYPHS or any(pr & 0x80 and (pr >> 2) & 0x1F in (0, 16) for pr in (s["pref0"], s["pref1"])):
                continue
            if s["kind"] == ROWS:                   # §8.4: the table, the rows named, their items, the band rule
                t = s["src"] * 4
                assert 1 <= rd16(buf, t) <= 1024 and not buf[t + 6] & 0xFE and buf[t + 7] == 0, f"row table {s['src']}"
                assert 1 <= s["aux1"] & 0x3F <= 32 and (s["aux1"] >> 8) & 3 != 3 and not s["aux1"] & 0xFCC0, f"ROWS aux1 {s['aux1']:#x}"
                noise = rows_noise(buf, s)
                if noise: alpha_codes(rd16(buf, t + 4))
                for _, rec in rows_named(buf, s):
                    top, h = buf[rec + 2] - (256 if buf[rec + 2] & 0x80 else 0), buf[rec + 3]
                    assert rd16(buf, rec) >= 4, f"row record at {rec}"
                    for it in row_items(buf, rec):
                        assert not it[1] & 0xF0, f"row item opt {it[1]:#x}"
                        if it[0] == 1:
                            codes = [c_ for c_, _ in it[5]]
                            assert 1 <= len(codes) and all(c_ == 0 or c_ >= 32 for c_ in codes), f"RUN at {rec}"
                            named = [c_ for c_ in codes + noise if c_ not in (0, 32)] if any(c_ not in (0, 32) for c_ in codes) else []
                            glyphs(it[2], named)
                            ih = max([buf[rd16(buf, it[2] * 4 + 2 * (c_ - 32)) * 4 + 1] for c_ in named], default=None)
                        elif it[0] == 2:
                            w, h_, _ = rec_L(buf, it[2]); ih = h_
                        else:
                            assert it[4] and it[5], f"FILL at {rec}"; ih = it[5]
                        assert ih is None or top <= it[4 if it[0] != 3 else 3] and it[4 if it[0] != 3 else 3] + ih <= top + h, f"ink outside the band at {rec}"
            elif s["kind"] == CELLS:
                t = s["src"] * 4
                assert 1 <= rd16(buf, t) <= 1024 and rd16(buf, t + 2) == 0 and s["aux0"] < rd16(buf, t), f"cell table {s['src']}"
                lst = rd16(buf, t + 4 + 2 * s["aux0"]) * 4
                cnt = rd16(buf, lst)
                assert 1 <= cnt <= 512 and buf[lst + 5:lst + 8] == bytes(3), f"cell list at {lst}"
                codes = alpha_codes(rd16(buf, lst + 2))
                for i in range(cnt):
                    q = lst + 8 + 12 * i
                    old, new, fil, opt = buf[q + 8:q + 12]
                    assert all(x == 0 or 32 <= x for x in (old, new)) and (fil <= 15 or fil == 0xFF) and not opt & 0xD0, f"cell {i}"
                    glyphs(rd16(buf, q + 6), [old, new] + codes)
            else:
                r = s["src"] * 4
                cols, trail, cw, ch = buf[r:r + 4]
                head, tail, rev, fil, _, flick = buf[r + 8:r + 14]
                assert 1 <= cols <= 128 and 1 <= trail <= 32 and cw and ch and max(head, tail, fil) <= 15 and rev <= 2 \
                    and flick and rd16(buf, r + 14) == 0, f"rain record {s['src']}"
                glyphs(rd16(buf, r + 4), alpha_codes(rd16(buf, r + 6)))
            n += 1
    return n

def vectors_v5(kf):
    """The C3 set (`FIRMWARE.md` §7.13, spec §4): every vector carries "panel" and features [0xdff]; every input, engine
    message and wake follows a `tick` op in its step. No v5 vector has a self-test form. Each step's comment names the
    §7 sentence it exercises."""
    v = []
    P = 34                                                        # §5.3's starting period
    def writes(c): return [msg(m) for m in c.messages()]
    def vec(name, steps, **extra): v.append({"name": name, "steps": steps, **extra})
    def arm(c, t=1000, frame=True, fl=FULL5, size=None):
        return step(tk(t), {"lease": "acquire"}, *([cachesize(size)] if size else []), flags(fl), page(True),
                    *([msg(kf)] if frame else []), *writes(c))
    def font(c, seed, sizes=((6, 10), (7, 12), (5, 9), (8, 11), (4, 8), (9, 13))):
        """Six glyph records and a 224-entry font naming them in turn (code c → glyph (c − 32) mod 6)."""
        gs = [c.add(glyph(w, h, pattern(w, h, seed + i))) for i, (w, h) in enumerate(sizes)]
        return c.add(font224([gs[k % len(gs)] for k in range(224)])), gs
    def play_to_end(slot, prog4, tag, t, T, Pp=P, every=True, Pv=()):
        """A PLAY at t, then wakes at each step (or only at step T) to its last step."""
        out = [step(tk(t), msg(play(slot, Pp, prog4, tag, P=Pv)))]
        out += [step(tk(t + k * Pp), wake()) for k in (range(1, T) if every else [T - 1]) if k]
        return out
    def refusal_run(st, refusals, ok, t, tag0, c):
        """v3-order's form: each refused message, then an accepted PLAY of `ok` in slot 0 whose present draws step 1
        (a refusal exit that kept the engine word would fold it), then a wake at its last step (T 4)."""
        for i, (pre, m, post) in enumerate(refusals):
            if post == "rearm": post = [{"lease": "acquire"}, flags(FULL5), msg(kf), *writes(c)]
            st.append(step(*pre, tk(t), msg(m), *post, tk(t + 5), msg(play(0, P, ok, tag0 + i))))
            st.append(step(tk(t + 5 + 3 * P), wake()))
            t += 200
        return t

    # ---------------------------------------------------------------------------------------------------------------
    # v5-order — §7.2 "The check order of a PLAY, PLAY-AFTER and RETARGET on a bit-11 build (§5.5's, with C3's checks in
    # place): no shadow (4) → length (1; PLAY-AFTER 17 B with the two header bytes) → the lease (3) → the engine's busy
    # word (14) → DRAW2 (9) → ENGINE (15) → PLAY-AFTER: EFFECTS (15) → slot and period (12; PLAY-AFTER: after 0..3 and
    # not slot, 12) → RETARGET: an empty slot (16), then the shape rule (12) → the walk (5) ... → areas (2) → the
    # none-backdrop rule (2) → values (12): PLAY-AFTER: the program carries OWN; the in-place track's shape, place, still
    # offsets and later tracks; then every segment field's range ... → the step budget (12) → the capture range (5) →
    # RETARGET: the new first range (5)"; "A SET checks only what the program record's own bytes decide ... A fire and a
    # COMMIT apply every rule of this section at their own walk (5) and values (12) positions"; §7.9 EFFECTS. Each refusal
    # carries a later check's fault where one fits, so only the stated order records its reason. 4, 14 and 11 reach no
    # vector (C1's A.6: nothing holds the word between two host messages; the handles are static): host pins.
    c = Cache2(); fnt, _ = font(c, 501)
    pic = c.add(image2(40, 30, pattern(40, 30, 502)))
    ovt = c.add(easing([1500, 3500, 4600, 4096]))                     # E above 4096: a level past 15
    fall = c.add(easing([1500, 1200, 3000, 4096]))                    # E falls (1500 → 1200): an in-place ease's 5
    rise = c.add(easing([300, 1200, 3000, 4096]))                     # never falls: taken in place
    alpha = c.add(alphabet(range(65, 75)))
    ctab = c.add(cell_table([c.add(cell_list(alpha, 1, [cell(110, 50, 8, 12, fnt, 65, 66, 3), cell(120, 50, 8, 12, fnt, 67, 68, 3)]))]))
    rain1 = c.add(rain_rec(4, 3, 8, 12, fnt, alpha, reveal=1))
    rain2 = c.add(rain_rec(4, 3, 8, 12, fnt, alpha, reveal=2))
    ok = c.add(prog2(track(rect(0, 400, 300, 40), 2, d2(4, pic, 10, 405, dx=200))))   # T 4, version 2: step 1 differs from END
    offp, R1, OA = rect(600, 40, 100, 40), rect(0, 40, 200, 40), rect(100, 40, 200, 80)
    def bp(*tr, **kw): return c.add(prog2(*tr, bad=True, **kw))
    def gp(*tr, **kw): return c.add(prog2(*tr, **kw))
    inpl = lambda area=OA, bd=BD_NONE, **kw: track(area, bd, pc(4, K_OLD, dx=20, vacate=3, **kw))   # moves pixels
    own_ok = gp(inpl(), fl=OWN)
    NE = flags(DRAW2 | ENGINE | BIND | ZWRITE)                        # EFFECTS clear
    E5 = [flags(FULL5)]
    refusals = [
        # PLAY-AFTER: length, lease, DRAW2, ENGINE, EFFECTS, slot / period / after, then the walk, areas, values
        ([], bad(play_after(4, P, 0xFFFF, 0, 4)[:-1]), []),                          # 16 B: 1 before slot, after, the walk
        ([], bad(play_after(0, P, own_ok, 0, 1) + b"\0"), []),                        # 18 B: 1
        ([], bad(bytes([26, 8])), []),                                                # 2 B: 1
        ([{"lease": "release"}], play_after(4, 15, 0xFFFF, 0, 4), "rearm"),          # the lease (3) first
        ([flags(ENGINE | BIND | EFFECTS)], play_after(4, 15, 0xFFFF, 0, 4), E5),      # DRAW2 (9)
        ([flags(DRAW2 | BIND | EFFECTS)], play_after(4, 15, 0xFFFF, 0, 4), E5),       # ENGINE (15)
        ([NE], play_after(4, 15, 0xFFFF, 0, 4), E5),                                  # EFFECTS (15) before slot, period, after
        ([], play_after(4, P, 0xFFFF, 0, 1), []),                                    # slot 4: 12 before the walk's 5
        ([], play_after(0, 15, 0xFFFF, 0, 1), []),                                   # period 15: 12
        ([], play_after(0, 129, own_ok, 0, 1), []),                                  # period 129: 12
        ([], play_after(0, P, 0xFFFF, 0, 4), []),                                    # after 4: 12
        ([], play_after(1, P, 0xFFFF, 0, 1), []),                                    # after = slot: 12
        ([], play_after(0, P, 0xFFFF, 0, 1), []),                                    # the program past the cache: 5
        ([], play_after(0, P, bp(inpl(offp, 4), fl=OWN), 0, 1), []),                 # in place with a level backdrop (5) off the panel (2): 5
        ([], play_after(0, P, gp(track(offp, 2, d2(4, pic, 610, 45))), 0, 1), []),   # not OWN (12) and off the panel (2): 2
        ([], play_after(0, P, gp(track(R1, 2, d2(4, pic, 10, 45))), 0, 1), []),      # not OWN: 12 ("the program carries OWN")
        ([], play_after(0, P, gp(track(R1, 2, f2(4, 16)), fl=OWN), 0, 1), []),       # OWN, a FILL level 16: 12
        ([msg(bytes([16, 0]))], bytes([16, 1]) + play_after(0, P, own_ok, 0, 1), [msg(bytes([16, 2]))]),   # in a self-test step: 8 (§7.7)
        # PLAY of a version-2 record: the walk's 5s
        ([NE], play(0, P, gp(track(offp, 2, d2(4, pic, 610, 45))), 0), E5),         # version 2 with EFFECTS clear: 5 before areas (2)
        ([], play(0, P, bp(track(R1, 2, d2(4, pic, 10, 45)), fl=0x04), 0), []),     # header flag bit 2: 5
        ([], play(0, P, bp(track(R1, 2, d2(4, pic, 10, 45)), fl=LAND), 0), []),     # LAND without OWN: 5
        ([], play(0, P, bp(track(R1, 2, d2(4, pic, 10, 45)), res=(1, 0)), 0), []),  # the header's reserved byte: 5
        ([], play(0, P, bp(track(R1, 2, d2(4, pic, 10, 45)), res=(0, 1)), 0), []),  # its reserved u16: 5
        ([], play(0, P, bp(track(R1, 2, seg2(7, 4))), 0), []),                      # verb 7: 5
        ([], play(0, P, bp(track(R1, 2, d2(4, pic, 10, 45, kind=1))), 0), []),      # DRAW kind 1: 5
        ([], play(0, P, bp(track(R1, 2, d2(4, pic, 10, 45, kind=3))), 0), []),      # DRAW kind 3: 5
        ([], play(0, P, bp(track(R1, 2, r2(4, TOP, 1, 10, 45, src=pic))), 0), []),  # REVEAL kind 1: 5
        ([], play(0, P, bp(track(OA, 2, pc(4, 1)), fl=OWN), 0), []),                # PIECES kind 1: 5
        ([], play(0, P, bp(track(OA, 2, pc(4, 2)), fl=OWN), 0), []),                # PIECES kind 2: 5
        ([], play(0, P, bp(track(OA, BD_NONE, seg2(SHRINK, 4, kind=1)), fl=OWN), 0), []),    # SHRINK kind 1: 5
        ([], play(0, P, bp(track(OA, 2, gly(4, 2, ctab)), fl=OWN), 0), []),         # GLYPHS kind 2: 5
        ([], play(0, P, bp(track(R1, 0x22, d2(4, pic, 10, 45))), 0), []),           # backdrop 0x22: 5
        ([], play(0, P, bp(track(R1, 2, d2(4, pic, 10, 45, pref0=pref(0, 18)))), 0), []),   # pref 18 in version 2: 5
        ([], play(0, P, c.add(prog(track(R1, 2, drawrec(4, pic, 10, 45, pref0=pref(0, F_W0))), bad=True)), 0), []),   # pref 14 in version 1: 5
        # unused fields (verbs 0–3: w0, w1, aux0, aux1 only; verbs 4–6: every field not listed), anchors, opt bits
        ([], play(0, P, bp(track(R1, 2, f2(4, 3, w0=1))), 0), []),                  # FILL w0: 5
        ([], play(0, P, bp(track(R1, 2, w2(4, aux1=1))), 0), []),                   # WAIT aux1: 5
        ([], play(0, P, bp(track(R1, 2, r2(4, TOP, K_LEVEL, 10, 45, src=5, w=20, h=10, aux0=1))), 0), []),   # REVEAL aux0: 5
        ([], play(0, P, bp(track(OA, BD_NONE, sh(4, h=(80, 40), xL=1)), fl=OWN), 0), []),          # SHRINK xL: 5
        ([], play(0, P, bp(track(OA, BD_NONE, sh(4, h=(80, 40), aux0=1)), fl=OWN), 0), []),        # SHRINK aux0: 5
        ([], play(0, P, bp(track(OA, BD_NONE, sh(4, h=(80, 40), dy=1)), fl=OWN), 0), []),          # SHRINK dy: 5
        ([], play(0, P, bp(track(OA, BD_NONE, pc(4, K_OLD, dx=20, h1=1)), fl=OWN), 0), []),        # PIECES h1: 5
        ([], play(0, P, bp(track(OA, BD_NONE, pc(4, K_OLD, dx=20, anchor=1)), fl=OWN), 0), []),    # PIECES anchor: 5
        ([], play(0, P, bp(track(R1, 2, gly(4, CELLS, ctab, w0=1))), 0), []),       # GLYPHS w0: 5
        ([], play(0, P, bp(track(R1, 2, gly(4, CELLS, ctab, aux1=1))), 0), []),     # GLYPHS aux1: 5
        ([], play(0, P, bp(track(R1, 2, gly(4, CELLS, ctab, h1=1))), 0), []),       # GLYPHS h1: 5
        ([], play(0, P, bp(track(R1, 2, gly(4, CELLS, ctab, anchor=1))), 0), []),   # GLYPHS anchor: 5
        ([], play(0, P, bp(track(R1, 2, d2(4, pic, 10, 45, anchor=anc(0, 3)))), 0), []),   # DRAW horizontal anchor 3: 5
        ([], play(0, P, bp(track(R1, 2, d2(4, pic, 10, 45, anchor=0x10))), 0), []),        # anchor bit 4: 5
        ([], play(0, P, bp(track(OA, BD_NONE, sh(4, h=(80, 40), an=anc(3, 0))), fl=OWN), 0), []),  # SHRINK vertical anchor 3: 5
        ([], play(0, P, bp(track(OA, BD_NONE, sh(4, h=(80, 40), an=0x40)), fl=OWN), 0), []),       # SHRINK anchor bit 6: 5
        ([], play(0, P, bp(track(OA, 2, pc(4, K_NEW, opt=0x01)), fl=OWN), 0), []),                 # PIECES layer new opt bit 0: 5
        ([], play(0, P, bp(track(OA, BD_NONE, pc(4, K_OLD, dx=20, opt=0x10)), fl=OWN), 0), []),    # layer old opt 4: 5
        ([], play(0, P, bp(track(OA, BD_NONE, pc(4, K_OLD, dx=20, opt=0x40)), fl=OWN), 0), []),    # layer old opt 6: 5
        ([], play(0, P, bp(track(OA, BD_NONE, sh(4, h=(80, 40), opt=0x80)), fl=OWN), 0), []),      # SHRINK opt 7: 5
        ([], play(0, P, bp(track(R1, 2, gly(4, CELLS, ctab, opt=0x10))), 0), []),                  # GLYPHS opt 4: 5
        # the context rules (5)
        ([], play(0, P, bp(track(R1, BD_SELF, w2(4)), fl=OWN), 0), []),             # `self` backdrop in OWN: 5
        ([], play(0, P, bp(track(R1, 2, d2(4, 0, 0, 40, kind=K_SELF)), fl=OWN), 0), []),   # DRAW `self` in OWN: 5
        ([], play(0, P, bp(track(R1, 2, dnew(4, 0, 40))), 0), []),                  # DRAW `new` outside OWN: 5
        ([], play(0, P, bp(track(R1, BD_NEW, w2(4))), 0), []),                      # backdrop `new` outside OWN: 5
        ([], play(0, P, bp(track(R1, BD_NONE, r2(4, TOP, K_NEW, 0, 40))), 0), []),  # REVEAL `new` outside OWN: 5
        ([], play(0, P, bp(track(OA, 2, pc(4, K_NEW))), 0), []),                    # PIECES layer new outside OWN: 5
        ([], play(0, P, bp(inpl()), 0), []),                                        # PIECES layer old outside OWN: 5
        ([], play(0, P, bp(track(OA, BD_NONE, sh(4, h=(80, 40)))), 0), []),         # SHRINK outside OWN: 5
        ([], play(0, P, bp(track(OA, BD_NONE, gly(4, RAIN, rain1))), 0), []),       # rain reveal 1 outside OWN: 5
        ([], play(0, P, bp(track(OA, BD_NONE, gly(4, RAIN, rain2))), 0), []),       # rain reveal 2 (in place) outside OWN: 5
        ([], play(0, P, bp(inpl(bd=4), fl=OWN), 0), []),                            # an in-place backdrop not none: 5
        ([], play(0, P, bp(inpl(ease=TABLE, table=fall), fl=OWN), 0), []),          # an in-place table that falls: 5
        ([], play(0, P, bp(inpl(offp, bd=4), fl=OWN), 0), []),                      # the walk's 5 before areas (2)
        # the none-backdrop rule (2) and values (12)
        ([], play(0, P, gp(track(OA, BD_NONE, dnew(4, 100, 40)), fl=OWN), 0), []),  # DRAW `new`, none, first: 2
        ([], play(0, P, gp(track(OA, BD_NONE, r2(4, TOP, K_NEW, 100, 40, ease=TABLE, table=fall)), fl=OWN), 0), []),   # REVEAL in OWN, an ease that falls: 2
        ([], play(0, P, gp(track(R1, BD_NONE, r2(4, TOP, K_LEVEL, 10, 45, src=5, w=20, h=10))), 0), []),   # REVEAL, none, not OWN: 2
        ([], play(0, P, gp(inpl(), inpl(rect(320, 40, 200, 80)), fl=OWN), 0), []),  # two in-place tracks: 12
        ([], play(0, P, gp(track(rect(320, 40, 100, 40), 2, w2(4)), inpl(), fl=OWN), 0), []),   # an in-place track not first: 12
        ([], play(0, P, gp(track(OA, BD_NONE, pc(2, K_OLD, dx=20), pc(2, K_OLD, dx=10)), fl=OWN), 0), []),   # two non-WAIT segments in place: 12
        ([], play(0, P, gp(track(OA, BD_NONE, gly(4, RAIN, rain2, dx=10)), fl=OWN), 0), []),   # rain in place with dx: 12
        ([], play(0, P, gp(inpl(), track(rect(250, 60, 100, 20), 5, f2(4, 7)), fl=OWN), 0), []),   # a later track meeting a moving in-place track: 12
        ([], play(0, P, gp(track(R1, 2, f2(4, 16))), 0), []),                       # a FILL level 16: 12
        ([], play(0, P, gp(track(R1, 2, d2(4, pic, 10, 45, lvl=(0, 15), ease=TABLE, table=ovt))), 0), []),   # DRAW's eased level past 15: 12
        ([], play(0, P, gp(track(OA, 2, pc(4, K_NEW, lvl=(0, 15), ease=TABLE, table=ovt)), fl=OWN), 0), []),   # PIECES' eased level past 15: 12
        ([], play(0, P, gp(track(R1, 2, gly(4, CELLS, ctab, lvl=(0, 15), ease=TABLE, table=ovt))), 0), []),   # GLYPHS' eased level past 15: 12
        ([], play(0, P, gp(track(R1, 2, f2(4, 3, h0=1))), 0), []),                  # C1's "h0 and h1 are 0" binds FILL: 12
        ([], play(0, P, gp(track(R1, 2, r2(4, TOP, K_LEVEL, 10, 45, src=5, w=20, h=10, h1=1))), 0), []),   # and REVEAL: 12
        ([], play(0, P, gp(track(R1, 2, w2(4, h0=1))), 0), []),                     # and WAIT: 12
    ]
    sc16 = gp(track(rect(0, 300, 41, 20), BD_SELF, w2(4)), track(R1, 2, f2(4, 16)))   # a `self` capture and a FILL level 16
    sc = gp(track(rect(0, 300, 41, 20), BD_SELF, w2(4)), track(R1, 2, f2(4, 3)))
    refusals += [
        ([], play(0, P, sc16, 0x5090, 0xFFFF), []),                                   # values (12) before the capture range (5): 12
        ([], play(0, P, sc, 0x5091, 0xFFFF), []),                                     # the capture range past the cache: 5
    ]
    taken = [gp(track(OA, 2, pc(4, K_NEW, seed=5000)), fl=OWN),               # "a seed of 5,000" (PIECES' h0): taken
             gp(track(R1, 2, gly(4, CELLS, ctab, seed=5000))),                      # GLYPHS' h0 5,000: taken
             gp(track(R1, 2, f2(4, 3, src=9))),                                     # FILL's src, a field verbs 0–3 ignore: taken
             gp(track(OA, BD_NONE, w2(2), pc(4, K_OLD, dx=20, vacate=3)), fl=OWN),  # WAITs and one non-WAIT in place: taken
             gp(track(OA, BD_NONE, pc(4, K_OLD, dx=20, ease=TABLE, table=rise)), fl=OWN),   # an in-place table that never falls: taken
             gp(inpl(), track(rect(320, 60, 100, 20), 5, f2(4, 7)), fl=OWN),        # a later track apart from the moving one: taken
             gp(track(OA, BD_NONE, pc(4, K_OLD)), track(rect(250, 60, 40, 20), 5, f2(4, 7)), fl=OWN),   # over a still in-place track: taken
             gp(track(OA, BD_NONE, r2(4, TOP, K_NEW, 100, 40, ease=EASE_OUT)), fl=OWN)]   # REVEAL `new` in OWN, none, non-decreasing: taken
    # RETARGET: an empty slot (16), then the shape rule (12), the walk (5), values (12)
    wnd = gp(track(rect(0, 200, 120, 40), 2, d2(4, pic, 0, 200, aux1=10, pref0=pref(0, F_AUX0))))     # window first row = P0
    wid = gp(track(rect(0, 260, 120, 40), 2, d2(4, pic, 0, 260, pref0=pref(0, F_W0), pref1=pref(1, F_W1))))   # w0, w1 = P0, P1
    celp = gp(track(rect(320, 200, 120, 40), 2, gly(4, CELLS, ctab)))
    # SET, fire and COMMIT (bound programs: list 0, slot 1)
    A0b = rect(100, 300, 120, 40)
    sp_b = prog2(track(A0b, 2, d2(4, pic, 100, 0, pref0=pref(0, F_Y))))           # the fire's program, rewritten in place below
    sp = c.add(sp_b)
    sp_own_b = prog2(track(A0b, 2, d2(4, pic, 100, 0, pref0=pref(0, F_Y))), fl=OWN, reg=False)
    sp_inpl_b = prog2(track(A0b, BD_NONE, pc(4, K_OLD, dx=20, pref0=pref(0, F_Y))), reg=False)
    assert len(sp_b) == len(sp_own_b) == len(sp_inpl_b)
    s_own = gp(track(A0b, 2, d2(4, pic, 100, 0)), fl=OWN)
    s_new = gp(track(A0b, 2, dnew(4, 100, 300)))
    s_pcs = bp(track(A0b, BD_NONE, pc(4, K_OLD, dx=20)))
    s_shr = bp(track(A0b, BD_NONE, sh(4, h=(40, 20))))
    s_past = gp(track(A0b, 2, d2(4, PAST, 100, 0, pref0=pref(0, F_Y))))           # a record past the cache: the SET does not walk it
    s_l16 = gp(track(A0b, 2, f2(4, 16)))                                          # a level 16: values, not the SET's
    s_idx = bp(track(A0b, 2, gly(4, CELLS, ctab, aux0=5)))                        # a cell table's index past n: the walk's
    s_r1 = gp(track(A0b, BD_NONE, gly(4, RAIN, rain1)))                            # rain reveal 1 outside OWN: the rain record's walk
    s_r2 = gp(track(A0b, BD_NONE, gly(4, RAIN, rain2)))
    v2e = gp(track(rect(0, 200, 640, 60), 3, d2(6, pic, 0, 210, dx=500)))         # T 6
    v1e = c.add(prog(track(rect(0, 300, 640, 40), 4, drawrec(6, pic, 0, 305, dx=500))))
    pw1 = c.add(prog2(track(A0b, 2, f2(4, 3, pref0=pref(0, F_W1)))))             # §7.2 (b24a110): a pref 15 into a FILL's w1
    ph1 = c.add(prog2(track(OA, 2, pc(4, K_NEW, pref0=pref(0, F_H1))), fl=OWN))   # and a pref 12 into PIECES' h1 (unused there)
    st = [arm(c)]
    t = refusal_run(st, refusals, ok, 2000, 0x5000, c)
    st += [step(tk(t + 10 * i), msg(play(0, P, p_, 0x5100 + i))) for i, p_ in enumerate(taken)]   # each taken: its present draws step 1
    t += 200
    st += [step(tk(t), msg(retarget(3, (0,)))),                                     # an empty slot: 16
           step(tk(t + 10), msg(play(1, P, own_ok, 0x5110)), tk(t + 10), msg(retarget(1))),   # an OWN instance: the shape rule's 12
           step(tk(t + 20), msg(play(1, P, celp, 0x5111)), tk(t + 20), msg(retarget(1))),     # a GLYPHS segment: 12
           step(tk(t + 30), msg(play(1, P, wnd, 0x5112, P=(0,))), tk(t + 30), msg(retarget(1, (25,)))),   # window rows 25..34 of 30: the walk's 5
           step(tk(t + 40), msg(retarget(1, (20,)))),                               # rows 20..29: taken (§7.2 "checked again by its walk")
           step(tk(t + 50), msg(play(2, P, wid, 0x5113, P=(40, 40))), tk(t + 50), msg(retarget(2, (0, 50)))),   # w0 0, w1 50: values 12
           step(tk(t + 60), msg(close(0xFF)))]
    t += 200
    # §7.9 "A FLAGS_SET of it alone is taken (status 0) ... refused without the lease (status 3)"; "A disarm closes
    # nothing ...: open instances run on to their end ... and the next version-2 PLAY is refused 5"; it clears at
    # every release point
    st += [step(tk(t), flags(EFFECTS), msg(play(0, P, ok, 0x5120))),               # EFFECTS alone: status 0; the PLAY 9 (DRAW2 clear)
           step(tk(t + 10), flags(FULL5), msg(play(0, P, v2e, 0x5121))),            # armed: taken, step 1
           step(tk(t + 10 + P), wake()),                                            # step 2
           step(tk(t + 10 + P + 5), NE),                                            # EFFECTS cleared mid-motion: closes nothing
           step(tk(t + 10 + 2 * P), wake()),                                        # runs on: step 3
           step(tk(t + 10 + 5 * P), wake()),                                        # step 6 = T: outcome 0
           step(tk(t + 300), msg(play(1, P, ok, 0x5122))),                          # the next version-2 PLAY: 5
           step(tk(t + 310), msg(play_after(2, P, own_ok, 0x5123, 1))),             # a PLAY-AFTER: 15
           step(tk(t + 320), msg(play(1, P, v1e, 0x5124))),                         # a version-1 PLAY: taken
           step(tk(t + 330), {"lease": "release"}, flags(EFFECTS)),                 # no lease: status 3
           step(tk(t + 340), {"lease": "acquire"}, NE, msg(kf), *writes(c), tk(t + 340), msg(play(0, P, ok, 0x5125))),   # cleared at the release point: 5
           step(tk(t + 350), flags(FULL5), msg(play(0, P, ok, 0x5126)))]            # armed again: taken
    t += 600
    # the SET's narrower check, then the fire's and the COMMIT's full walk (§7.2; §6.2 step 10; §6.5)
    up = lambda p4, e=0: msg(bind_set(e, ANY, UP, 0, 1, 1, P, p4, [(K_PITCH, 300)]))
    st += [step(tk(t), msg(bind_list(0, NONE, 8, 0, 10, 1)), up(sp), msg(bind_set(1, ANY, DOWN, 0, -1, 1, P, sp, [(K_PITCH, 300)])))]
    for i, p_ in enumerate([s_own, s_new, s_pcs, s_shr]):                           # OWN, `new`, PIECES kind 0, SHRINK at a SET: 5
        st.append(step(tk(t + 10 + i), up(p_)))
    st += [step(tk(t + 20), NE, tk(t + 20), up(ok), flags(FULL5))]                            # a version-2 record with EFFECTS clear at a SET: 5
    t += 100
    for i, (p_, why) in enumerate([(s_past, "5"), (s_l16, "12"), (s_idx, "5"), (s_r1, "5"), (s_r2, "5")]):
        st.append(step(tk(t + 20 * i), up(p_), inp(RING, UP)))                      # the SET takes it; the fire refuses it (`why`)
    t += 200
    st += [step(tk(t), up(sp), msg(cache_write2((sp, sp_own_b))), inp(RING, UP)),   # OWN at a fire: 5 (the entry names rewritten bytes)
           step(tk(t + 10), msg(cache_write2((sp, sp_inpl_b))), inp(RING, UP)),      # an in-place track at a fire (not OWN): 5
           step(tk(t + 20), msg(cache_write2((sp, sp_b))), inp(RING, UP)),           # the program back: drew
           step(tk(t + 20), wake())]
    for i, p_ in enumerate([s_own, s_new, s_pcs, s_shr]):                           # OWN, `new`, PIECES kind 0, SHRINK at a COMMIT: 5
        st.append(step(tk(t + 30 + i), msg(commit(2, 0x7777, 0, 0, p_))))
    st.append(step(tk(t + 40), msg(commit(2, 0x7777, 0, 0, sp, (300,)))))            # the look-alike: taken
    # §7.2 (b24a110) "These rules are decided on the segment after substitution: a pref that writes a parameter into
    # such a field (pref 14–17 on any verb, any code on verbs 4–6) is 5 at a PLAY, PLAY-AFTER, RETARGET, fire or COMMIT
    # whose parameter there is not 0; a SET, which has no parameters, decides with every parameter 0"
    t += 200
    st += [step(tk(t), msg(bind_set(0, ANY, UP, 0, 1, 1, P, pw1, [(K_ARG, 5)])), inp(RING, UP)),   # taken at the SET; the fire (P0 5): 5
           step(tk(t + 10), msg(bind_set(0, ANY, UP, 0, 1, 1, P, pw1, [(K_ARG, 0)])), inp(RING, UP)),   # P0 0: drew
           step(tk(t + 10), wake()),
           step(tk(t + 20), msg(play(2, P, pw1, 0x5130, P=(5,)))),                 # a PLAY whose parameter is not 0: 5
           step(tk(t + 30), msg(play(2, P, pw1, 0x5131, P=(0,)))),                 # 0: taken
           step(tk(t + 40), msg(play(3, P, ph1, 0x5132, P=(3,)))),                 # PIECES' h1 by a pref, not 0: 5
           step(tk(t + 50), msg(play(3, P, ph1, 0x5133, P=(0,)))),                 # 0: taken
           step(tk(t + 60), msg(commit(2, 0x7777, 0, 0, pw1, (5,)))),              # at a COMMIT, not 0: 5
           step(tk(t + 70), msg(close(0xFF)))]
    vec("v5-order", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-own — §7.3 "Owning. An instance opened by a PLAY or PLAY-AFTER of an OWN program carries an owns mark ... Its
    # owned rect on each lens is the bounding box of its tracks' rects on that lens. The mark is cleared by LAND, by every
    # close or emptying of the instance (CLOSE, a close pass, a PLAY into its slot, a live keyframe, a cache write that
    # meets its read ranges ...), on the stock path ..., at mode 11 and at every release point"; "Meeting ... two owning
    # instances meet when their owned rects intersect"; "The held present ... the copy hook's direct path copies the
    # shadow into the framebuffer except inside the job's rects"; "Steps. An owning instance draws a step only when k > d
    # ... A present on the direct path that draws no step may carry its mode-24 hint"; "No END ... field 8, RIGHT's CRC-32
    # of the shadow over the instance's areas"; "Step T ... With LAND the hook copies the shadow into the owned rect in
    # place of painting step T's tracks ... Without LAND the instance is done and keeps owning"; "What each close does ...
    # except inside the rects of instances that own at that present ... A close by a cache write presents nothing"; "The
    # fire. A fire whose close set holds an owning instance is refused 19, nothing closed ... a report-only fire closes
    # nothing and is not tested ... A COMMIT's close pass closes an owning instance as any other"; §7.2 RETARGET's 12.
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 511)))
    OA, OB = rect(100, 80, 200, 120), rect(360, 80, 160, 100)
    out_ = c.add(prog2(track(OA, BD_NONE, pc(5, K_OLD, dx=60, dy=-10, lvl=(15, 6), vacate=2)), fl=OWN))   # an out half: uniform, dimmed
    inl = c.add(prog2(track(OA, BD_NONE, r2(4, LEFT, K_NEW, 100, 80)), fl=OWN | LAND))                     # an in half: the shadow wiped in
    hold_b = prog2(track(OB, 5, w2(3)), fl=OWN)
    hold = c.add(hold_b)                                                    # done and owning: holds level 5 over OB
    split = c.add(prog2(track(rect(20, 300, 60, 40), 3, w2(3)), track(rect(400, 300, 60, 40), 4, w2(3)), fl=OWN))   # owned rect [20, 460) × [300, 340)
    mid = c.add(prog(track(rect(200, 305, 60, 20), 6, fillseg(3, 9))))      # inside split's owned rect, meeting neither track
    beside = c.add(prog(track(rect(200, 350, 60, 20), 7, fillseg(3, 10))))  # outside it
    ownA = c.add(prog2(track(rect(20, 380, 40, 30), 8, w2(3)), track(rect(300, 455, 40, 25), 9, w2(3)), fl=OWN))     # [20, 340) × [380, 480)
    ownB = c.add(prog2(track(rect(200, 300, 40, 30), 10, w2(3)), track(rect(400, 420, 40, 30), 11, w2(3)), fl=OWN))  # [200, 440) × [300, 450)
    out2 = c.add(prog2(track(OB, BD_NONE, pc(4, K_OLD, dx=-30, vacate=1)), fl=OWN))     # a new out half over OB
    ph_ob = c.add(prog(track(rect(380, 100, 40, 30), 12, fillseg(3, 13))))  # a phone PLAY meeting OB
    apart = c.add(prog(track(rect(560, 400, 60, 40), 6, fillseg(3, 2))))   # a phone PLAY apart from every owner
    band = c.add(prog(track(rect(120, 90, 120, 40), 2, drawrec(3, pic, 120, 0, pref0=pref(0, F_Y)))))   # a list program meeting OA
    own_pl = c.add(prog2(track((rect(100, 260, 80, 40), rect(160, 260, 80, 40)), 3, w2(3)), fl=OWN))   # owned: L [100, 180), R [160, 240); box [100, 240)
    m_left = c.add(prog(track(rect(110, 270, 30, 20), 6, fillseg(3, 9))))   # meets LEFT's owned rect only
    m_right = c.add(prog(track(rect(200, 270, 30, 20), 2, drawrec(3, pic, 200, 0, pref0=pref(0, F_Y)))))   # RIGHT's only (a list program)
    st = [arm(c)]
    t = 2000
    st += [step(tk(t), msg(batch(fill(rect(110, 90, 80, 40), 12), play(0, P, out_, 0x7001)))),   # 1  owns OA: step 1 from the panel's picture, the fill held; no END
           step(tk(t + 10), msg(batch(fill(rect(150, 120, 60, 30), 13), fill(rect(0, 420, 640, 20), 4)))),   # 2  k = 1 = d: no step; held in OA, shown outside
           step(tk(t + P), wake()),                                         # 3  step 2
           step(tk(t + 2 * P + 5), msg(batch(fill(rect(120, 150, 40, 20), 14)))),   # 4  k = 3 > d: this frame's present draws step 3, the fill held
           step(tk(t + 4 * P), wake()),                                     # 5  step 5 = T: done, owning (no LAND)
           step(tk(t + 4 * P + 10), msg(batch(fill(rect(200, 100, 30, 30), 3)))),   # 6  done and owning: held (present 1)
           step(tk(t + 4 * P + 20), msg(batch(fill(rect(0, 400, 640, 8), 5)))),     # 7  (present 2)
           step(tk(t + 4 * P + 30), msg(batch(fill(rect(130, 170, 50, 20), 9)))),   # 8  (present 3)
           step(tk(t + 4 * P + 40), msg(play(1, P, inl, 0x7002))),          # 9  closes slot 0 and holds OA again: the wipe starts from the out half's pose
           step(tk(t + 5 * P + 40), wake()),                                # 10 step 2: `new` read live
           step(tk(t + 5 * P + 50), msg(batch(fill(rect(250, 160, 40, 30), 1)))),   # 11 k = 2 = d: held, no step
           step(tk(t + 7 * P + 40), wake()),                                # 12 step 4 = T: LAND copies the shadow into OA; done, owns cleared; whole
           step(tk(t + 7 * P + 50), msg(batch(fill(rect(140, 100, 20, 20), 6), hint(100, 119))))]   # 13 nothing owns: the frame shows
    t = 3000
    st += play_to_end(0, hold, 0x7010, t, 3) + [                            # each end of the mark, the next present copying OB:
        step(tk(t + 2 * P + 10), msg(batch(fill(rect(370, 90, 40, 40), 11)))),   # held
        step(tk(t + 2 * P + 20), msg(close(0)))]                           # CLOSE (a done owner: no notify); its present copies OB
    t += 300
    st += play_to_end(0, hold, 0x7011, t, 3) + [
        step(tk(t + 2 * P + 10), msg(batch(fill(rect(380, 120, 40, 40), 12)))),
        step(tk(t + 2 * P + 20), msg(play(0, P, apart, 0x7012)))]           # a PLAY into its slot (apart from OB)
    t += 300
    st += play_to_end(1, hold, 0x7013, t, 3) + [
        step(tk(t + 2 * P + 10), msg(play(2, P, ph_ob, 0x7014)))]           # a close pass: a phone PLAY meeting OB
    t += 300
    st += play_to_end(1, hold, 0x7015, t, 3) + [step(tk(t + 2 * P + 10), msg(kf))]   # a live keyframe
    t += 300
    st += play_to_end(1, hold, 0x7016, t, 3) + [
        step(tk(t + 2 * P + 10), msg(cache_write2((hold, hold_b)))),        # a cache write over its program: closed, nothing presents
        step(tk(t + 2 * P + 20), msg(batch(fill(rect(0, 470, 8, 8), 1))))]  # the next present copies OB
    t += 300
    st += play_to_end(0, split, 0x7020, t, 3) + [
        step(tk(t + 2 * P + 10), msg(play(1, P, beside, 0x7021))),          # outside the owned rect: split keeps owning
        step(tk(t + 2 * P + 20), msg(play(2, P, mid, 0x7022)))]             # inside it, meeting neither track: closes split
    t += 300
    st += play_to_end(0, ownA, 0x7023, t, 3) + [
        step(tk(t + 2 * P + 10), msg(play(1, P, ownB, 0x7024))),            # two owners meet by their owned rects: ownA closed, ownB's rect held
        step(tk(t + 3 * P + 10), wake()), step(tk(t + 4 * P + 10), wake()),
        step(tk(t + 4 * P + 20), msg(close(0xFF)))]
    t += 400
    st += play_to_end(0, hold, 0x7030, t, 3) + [
        step(tk(t + 2 * P + 10), msg(play(1, P, out2, 0x7031))),            # a new out half over OB closes hold and holds OB: its base is hold's step T
        step(tk(t + 3 * P + 10), wake()), step(tk(t + 5 * P + 10), wake()), # to its T, one step folded
        step(tk(t + 5 * P + 20), msg(retarget(1))),                         # RETARGET of an OWN instance: 12 (§7.2)
        step(tk(t + 5 * P + 30), msg(close(0xFF)))]
    t += 400
    st += [step(tk(t), msg(bind_list(0, NONE, 8, 0, 10, 1)),
                msg(bind_set(0, ANY, UP, 0, 1, 2, P, band, [(K_PITCH, 90)])),        # y = c' × 10 + 90, slot 2
                msg(bind_set(1, RING, TAP, 0, 0, 2, P, NONE))),                     # report-only (one slot per list: 2)
           step(tk(t + 10), msg(play(0, P, out_, 0x7040))),                         # out_ owns OA; band meets it
           step(tk(t + 20), inp(RING, UP)),                                         # S 1: 19, nothing closed, fields 10–14 carried
           step(tk(t + 10 + P), wake()),                                            # out_ draws on: step 2
           step(tk(t + P + 20), msg(play(2, P, hold, 0x7041))),                     # an owner in the list's slot
           step(tk(t + P + 30), inp(RING, TAP)),                                    # S 2: report-only, not tested: outcome 0, nothing closed
           step(tk(t + P + 40), inp(TOUCH_R, UP, 30)),                              # S 3: the slot's owner in the close set: 19
           step(tk(t + 10 + 4 * P), wake()),                                        # out_'s T and hold's: both done and owning
           step(tk(t + 4 * P + 20), msg(commit(3, 3, 0, 0, band, (90,)))),         # a COMMIT's close pass meeting OA closes out_ as any other
           step(tk(t + 4 * P + 30), msg(close(0xFF)))]
    t += 400
    st += play_to_end(0, hold, 0x7050, t, 3) + [
        step(tk(t + 2 * P + 10), msg(batch(fill(rect(0, 440, 640, 10), 6), hint(440, 449)))),   # whole (the last step's mark)
        step(tk(t + 2 * P + 20), msg(batch(fill(rect(370, 100, 60, 10), 2), fill(rect(0, 100, 40, 10), 8), hint(100, 109)))),   # rows 100–109 with an owner open: OB's part keeps step T
        step(tk(t + 2 * P + 30), msg(close(0)))]
    t += 400
    st += play_to_end(0, hold, 0x7060, t, 3) + [
        step(tk(t + 2 * P + 10), msg(bytes([11]))),                          # mode 11: a release point, no notify
        step(tk(t + 2 * P + 20), {"lease": "acquire"}, flags(FULL5), *writes(c)),   # a fresh session, no frame yet
        step(tk(t + 2 * P + 30), msg(play(0, P, hold, 0x7061))),             # its present takes the stock path (no Damage frame): done, owning nothing
        step(tk(t + 2 * P + 40), msg(batch(fill(rect(0, 470, 8, 8), 3)))),   # the session's first frame: copied whole, OB included
        step(tk(t + 3 * P + 40), wake()),
        step(tk(t + 3 * P + 50), msg(kf))]
    t += 400
    st += play_to_end(0, hold, 0x7062, t, 3) + [
        step(tk(t + 2 * P + 10), {"lease": "release"}),                     # FB_RELEASE: ended, no notify
        step(stock()),
        step(tk(t + 2 * P + 20), {"lease": "acquire"}, flags(FULL5), msg(kf), *writes(c), tk(t + 2 * P + 20), msg(play(0, P, out_, 0x7063))),
        step(tk(t + 3 * P + 20), wake())]
    # §7.3 (b24a110) "Meeting: one box over both lenses ... Every meeting decision uses the box — a PLAY's and a
    # PLAY-AFTER's close pass, a COMMIT's close pass, close-on-meet's area test, and the fire's close set (and so its 19) —
    # so both lenses decide alike"; "The held copy and LAND use each lens's own owned rect"
    t += 400
    st += play_to_end(0, own_pl, 0x7070, t, 3) + [
        step(tk(t + 2 * P + 10), msg(batch(fill(rect(100, 262, 140, 30), 13)))),   # held per lens: LEFT's rect on LEFT, RIGHT's on RIGHT
        step(tk(t + 2 * P + 20), msg(play(1, P, m_left, 0x7071)))]               # meets LEFT's owned rect only: closed on both lenses
    t += 300
    st += play_to_end(0, own_pl, 0x7072, t, 3) + [
        step(tk(t + 2 * P + 10), page(True), msg(bind_list(1, NONE, 8, 4, 10, 2)),
             msg(bind_set(2, ANY, DOWN, 1, -1, 3, P, m_right, [(K_ARG, 270)]))),   # the lowest DOWN entry; slot 3
        step(tk(t + 2 * P + 20), inp(RING, DOWN)),                                 # its area meets RIGHT's owned rect only: 19 on both
        step(tk(t + 2 * P + 30), msg(close(0xFF)))]
    vec("v5-own", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-new — §7.3 "The source `new` (DRAW, REVEAL, PIECES kind 4) and the backdrop `new`: this lens's track area of the
    # live shadow, read by the copy hook under the engine word at every step it draws, as a source of the area's width and
    # height whose pixel (c, r) is the shadow's pixel (l + c, t + r) of this lens's rect. A DRAW of `new` at rest (x, y =
    # the rect's corner, no move, level 15, unscaled) paints the shadow's own picture"; §7.2 the none-backdrop rule's
    # exception "a REVEAL in an OWN program with a non-decreasing ease, whose uncovered part is the panel's picture the
    # instance keeps"; "`new` ... only in an OWN program" (5). Each PLAY rides a batch whose fills land in the shadow
    # first and are held by the owner, so only a step reading the live shadow shows them.
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 521)))
    NA, PL = rect(40, 60, 160, 100), (rect(300, 200, 160, 100), rect(316, 200, 160, 100))
    nrest = c.add(prog2(track(NA, 0, dnew(3, 40, 60)), fl=OWN))                                   # at rest
    progs = [(c.add(prog2(track(NA, 3, dnew(5, 40, 60, dx=-60, dy=30, lvl=(2, 15))), fl=OWN)), 5),    # moved, ramped
             (c.add(prog2(track(NA, 6, dnew(4, 40, 60, dx=20, opt=0x30)), fl=OWN)), 4),              # transparent, inverse
             (c.add(prog2(track(NA, BD_NONE, r2(4, TOP, K_NEW, 40, 60)), fl=OWN)), 4),               # a wipe; none: the panel kept
             (c.add(prog2(track(NA, 4, r2(5, SLIDE | LEFT, K_NEW, 40, 60, ease=EASE_OUT)), fl=OWN | LAND)), 5),   # a slide, LAND
             (c.add(prog2(track(NA, BD_NONE, r2(4, BOTTOM, K_NEW, 40, 60, ease=EASE_OUT)), fl=OWN)), 4),
             (c.add(prog2(track(NA, BD_NEW, d2(4, pic, 50, 70, dx=100)), fl=OWN)), 4),               # backdrop `new` under a record
             (c.add(prog2(track(PL, BD_NEW, dnew(4, 300, 200, xR=316, dx=30, dxR=10)), fl=OWN)), 4), # per lens
             (c.add(prog2(track(PL, BD_NONE, r2(4, RIGHT, K_NEW, 300, 200, xR=316)), fl=OWN)), 4),
             (c.add(prog2(track(NA, 0, dnew(4, 40, 60, dy=-40)), fl=OWN | LAND)), 4)]
    nout = c.add(prog2(track(NA, 0, dnew(3, 40, 60)), bad=True))                                  # `new` outside OWN: 5
    nrw = c.add(prog2(track(NA, BD_NONE, w2(1), r2(3, TOP, K_NEW, 40, 60), w2(1)), fl=OWN))       # one REVEAL between WAITs, none: taken
    n2r = c.add(prog2(track(NA, BD_NONE, r2(2, TOP, K_NEW, 40, 60), r2(2, LEFT, K_NEW, 40, 60)), fl=OWN))   # two REVEALs in one such track: 2
    st = [arm(c), step(tk(1500), msg(fill_pair(rect(310, 210, 60, 40), rect(380, 230, 60, 40), 15)))]   # the two shadows differ in PL
    t = 2000
    st += [step(tk(t), msg(batch(fill(rect(50, 70, 60, 40), 12), play(0, P, nrest, 0x7101)))),   # at rest: step 1 is the shadow's picture
           step(tk(t + P), wake()),
           step(tk(t + 2 * P - 4), msg(batch(fill(rect(120, 100, 50, 40), 5)))),               # into the shadow, held (k = 2 = d)
           step(tk(t + 2 * P), wake()),                                                         # step 3 reads the live shadow: it shows
           step(tk(t + 2 * P + 10), msg(close(0))),
           step(tk(t + 2 * P + 20), msg(play(1, P, nout, 0x7102)))]
    for i, (p_, T_) in enumerate(progs):
        t = 2400 + 400 * i
        st += [step(tk(t), msg(batch(fill(rect(60 + 7 * i, 80, 40, 20), 3 + i),
                                     fill_pair(rect(320 + 3 * i, 220, 30, 30), rect(400, 240 - 3 * i, 30, 30), 1 + i),
                                     play(i % 4, P, p_, 0x7110 + i))))]
        st += [step(tk(t + k * P), wake()) for k in range(1, T_)]
        st += [step(tk(t + T_ * P), msg(close(i % 4)))]
    t += 400                                                                     # §7.2 (b24a110): the none-backdrop rule's exception
    st += [step(tk(t), msg(batch(fill(rect(70, 90, 50, 30), 8), play(0, P, nrw, 0x7120)))),     # taken: WAIT, REVEAL, WAIT
           *[step(tk(t + k * P), wake()) for k in range(1, 5)],
           step(tk(t + 5 * P), msg(play(1, P, n2r, 0x7121))),                      # two REVEAL segments: 2
           step(tk(t + 5 * P + 10), msg(close(0xFF)))]
    vec("v5-new", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-pieces-old — §7.4 "Layer old (kind 0; in place; OWN programs only) ... From base step b to step k, with Δ_p =
    # D_p(k) − D_p(b) and the base rect ... every pixel q of the area becomes G(b → k) of the base picture's pixel at q −
    # Δ_p ... otherwise `src`"; "G(b → k) = g_k ∘ … ∘ g_(b+1) ... g_t(v) = 0 when L_(t−1) = 0, else min(15, ⌊v·L_t /
    # L_(t−1)⌋). The vacate level is not passed through G"; the models (uniform with aux0 0x0101, radial with dx = dy = 0,
    # random with gw = 1 and dy = 0), the factor; §7.2 "The base ... b = d", "no later track of the program meets its area
    # while it moves pixels (12)", the still forms. Every step drawn here; the folds are the pair vectors below.
    c = Cache2(); fnt, _ = font(c, 531)
    alpha = c.add(alphabet(range(65, 91)))
    ctab = c.add(cell_table([c.add(cell_list(alpha, 1, [cell(80 + 14 * i, 60, 12, 16, fnt, 65 + i, 70 + i, 2, 12) for i in range(6)]))]))
    PA = rect(300, 40, 200, 100)
    po = [(c.add(prog2(track((rect(60, 40, 200, 100), rect(76, 40, 200, 100)), BD_NONE,
                             pc(5, K_OLD, dx=40, dxR=56, dy=10, vacate=3)), fl=OWN)), 5),                # uniform, per-lens dx, vacate 3
          (c.add(prog2(track(PA, BD_NONE, pc(5, K_OLD, dx=33, vacate=9)), fl=OWN)), 5),                # Δ 7, 6, 7, 6, 7: odd and even
          (c.add(prog2(track(rect(60, 180, 240, 120), BD_NONE, pc(6, K_OLD, grid=(4, 3), model=RADIAL, x=180, y=240,
                                                                    f=(0, 2048), vacate=1)), fl=OWN)), 6),   # radial 4×3 about the centre
          (c.add(prog2(track(rect(320, 180, 288, 144), BD_NONE, pc(6, K_OLD, grid=(8, 6), model=RADIAL, x=320, y=180,
                                                                     f=(0, 3000), ease=EASE_OUT)), fl=OWN)), 6),   # radial 8×6 about a corner
          (c.add(prog2(track(rect(60, 320, 300, 120), BD_NONE, pc(5, K_OLD, grid=(1, 12), model=RANDOM, dx=80,
                                                                    seed=0x1234, vacate=4)), fl=OWN)), 5),   # random slices (gw 1)
          (c.add(prog2(track(rect(380, 340, 200, 100), BD_NONE, pc(4, K_OLD, dx=-24, lvl=(15, 4), vacate=12)), fl=OWN)), 4),   # G dims; the vacate 12 not dimmed
          (c.add(prog2(track(rect(380, 340, 200, 100), BD_NONE, pc(4, K_OLD, dx=-24, lvl=(6, 0), vacate=7)), fl=OWN)), 4),     # a level that reaches 0 (g_t = 0 after it)
          (c.add(prog2(track(rect(60, 40, 200, 100), BD_NONE, pc(5, K_OLD, lvl=(15, 5))),
                       track(rect(80, 56, 90, 24), BD_NONE, gly(5, CELLS, ctab, 0, seed=4)), fl=OWN)), 5),   # a dim with cells over it
          (c.add(prog2(track(PA, BD_NONE, w2(2), pc(3, K_OLD, dx=-20, dy=6, vacate=5)), fl=OWN)), 5)]       # a leading WAIT: b = 0 until it moves
    bad_po = [c.add(prog2(track(PA, BD_NONE, pc(4, K_OLD, **{"dx": 20, **kw})), fl=OWN, bad=bd)) for kw, bd in [
        (dict(f=(100, 4096)), False),                      # f0 ≠ 0 on layer old: 12
        (dict(grid=(4, 3), model=RADIAL, dx=0, f=(0, -100)), False),   # radial f1 < 0: 12
        (dict(grid=(2, 4), model=RANDOM), False),          # random with gw 2: 12
        (dict(grid=(1, 4), model=RANDOM, dy=5), False),    # random with dy: 12
        (dict(vacate=16), False),                          # the vacate level 16: 12
        (dict(grid=(0, 4), model=RANDOM), False),          # gw 0: 12
        (dict(grid=(65, 1), model=RADIAL, dx=0), False),   # gw 65: 12
        (dict(grid=(16, 17), model=RADIAL, dx=0), False),  # 272 pieces: 12
        (dict(model=3), True),                             # model 3: 5
        (dict(model=UNIFORM | 0x04), True),                # aux1 bit 2: 5
        (dict(grid=(2, 1)), False),                        # uniform with aux0 0x0102: 12
        (dict(grid=(2, 2), model=RADIAL), False),          # radial with dx: 12
        (dict(stagger=1), False)]]                         # stagger on layer old: 12
    st = [arm(c)]
    t = 2000
    for i, (p_, T_) in enumerate(po):
        st += play_to_end(i % 2, p_, 0x7200 + i, t, T_)
        t += 300
    st += [step(tk(t + 10 * i), msg(play(2, P, b_, 0x7220 + i))) for i, b_ in enumerate(bad_po)]
    vec("v5-pieces-old", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-pieces-new — §7.4 "Layer new (kind 4; OWN programs only). Over the track's backdrop, pieces in index order: the
    # shadow's home rect of piece p (this lens) drawn at its home rect moved by D_p at its local step (t_p under stagger),
    # clipped to the track's area, through the level ramp ...; a source pixel of 0 is not drawn when opt bit 4 is set.
    # `src` must be 0 (12)"; "stagger (layer new only ...): n' = steps − stagger ≥ 1 (12); δ_p = H3(seed, p, 1) mod
    # (stagger + 1); ... ease 2: the table's n must equal n', else 5 ... when stagger ≥ steps only that n comparison is
    # skipped — the table is still walked (inside the cache, E[n] = 4096 at its own n, 5) — and stagger ≥ steps is 12 at
    # the values position"; "random: r = H3(seed, p, 0), or H3(seed, p, t) with opt bit 6 ... Opt bit 6's t is the
    # segment's local step, not t_p"; §7.2 "The seed ... exclusive-or the instance's tag when opt bit 7 is set".
    c = Cache2()
    stab = c.add(easing([600, 1500, 2600, 3500, 4096]))          # n 5 = 8 − 3
    stab4 = c.add(easing([900, 2100, 3300, 4096]))               # n 4
    badE = c.add(easing([900, 2100, 3300, 4000]))                # E[n] 4000
    pn = [(c.add(prog2(track(rect(40, 40, 240, 180), 1, pc(6, K_NEW, grid=(4, 3), model=RANDOM, dx=120, dy=60,
                                                           f=(4096, 0), lvl=(6, 15), seed=77)), fl=OWN)), 6),   # tiles assembling: f0 4096 → f1 0
          (c.add(prog2(track(rect(300, 40, 240, 120), 2, pc(8, K_NEW, grid=(6, 4), model=RANDOM, stagger=3, dx=-80, dy=40,
                                                            f=(4096, 0), ease=TABLE, table=stab, seed=9)), fl=OWN)), 8),   # stagger 3, the table at n − 3
          (c.add(prog2(track(rect(40, 240, 200, 100), BD_NEW, pc(5, K_NEW, grid=(5, 4), model=RANDOM, dx=30, dy=30,
                                                                 opt=0x40, seed=3)), fl=OWN)), 5),   # reseeded every step (local step)
          (c.add(prog2(track(rect(260, 240, 160, 100), 7, pc(4, K_NEW, grid=(2, 2), model=RADIAL, x=340, y=290,
                                                             opt=0x10)), fl=OWN)), 4),   # transparency
          (c.add(prog2(track(rect(260, 360, 160, 100), 7, pc(4, K_NEW, grid=(4, 2), model=RADIAL, x=340, y=410,
                                                             f=(0, -2048))), fl=OWN)), 4),   # layer new radial inward (no f1 ≥ 0 rule)
          (c.add(prog2(track((rect(440, 240, 160, 100), rect(456, 240, 160, 100)), 3, pc(4, K_NEW, dx=20, dxR=-20, dy=8)),
                       fl=OWN)), 4),                                                         # per lens, uniform
          (c.add(prog2(track(rect(40, 360, 200, 100), 0, pc(5, K_NEW, grid=(3, 3), model=RANDOM, dx=50, dy=50, opt=0x80,
                                                            seed=0x5A5A)), fl=OWN)), 5)]     # the tag mixed into the seed
    bad_pn = [c.add(prog2(track(rect(300, 360, 120, 80), 2, pc(n_, K_NEW, grid=(2, 2), model=RANDOM, dx=10, **kw)), fl=OWN, bad=bd))
              for n_, kw, bd in [
                  (4, dict(stagger=4), False),                                  # stagger ≥ steps: 12
                  (4, dict(stagger=5, ease=TABLE, table=PAST), True),           # stagger ≥ steps, the table outside the cache: 5
                  (4, dict(stagger=6, ease=TABLE, table=badE), True),           # stagger ≥ steps, E[n] ≠ 4096: 5
                  (4, dict(stagger=4, ease=TABLE, table=stab4), False),         # stagger ≥ steps, a table of any n: 12
                  (6, dict(stagger=2, ease=TABLE, table=stab), True),           # stagger 2 of 6: the table's n 5 ≠ 4: 5
                  (4, dict(vacate=1), False)]]                                  # src ≠ 0: 12
    st = [arm(c)]
    t = 2000
    for i, (p_, T_) in enumerate(pn):
        st += play_to_end(i % 2, p_, 0x7300 + i, t, T_)
        t += 400
    st += [step(tk(t + 10 * i), msg(play(2, P, b_, 0x7320 + i))) for i, b_ in enumerate(bad_pn)]
    vec("v5-pieces-new", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-shrink — §7.5 "SHRINK (in place; kind 0; OWN programs only). With Wa, Ha the track's area size: w0 = w1 = 0 leaves
    # the width unscaled ..., else 0 ≤ w1 ≤ w0 ≤ Wa (12) ...; at instance step 0 the size is (Wa, Ha). `src` the vacate
    # level (0..15, 12). Anchor bits 0–1 vertical ..., bits 2–3 horizontal"; "The drop order of a size n ≥ 1 ... (n = 5:
    # 0, 4, 2, 1, 3; n = 6: 0, 4, 2, 1, 5, 3; n = 12: ...). The rows kept at height H are the first H indices of the order
    # for Ha ... (nested as the size falls)"; "Placement ... a + r, with a = 0 (top), (Ha − H) >> 1 (centre) or Ha − H
    # (bottom)"; "From base step b to step k".
    c = Cache2()
    sp_ = [(c.add(prog2(track(rect(40, 40, 120, 12), BD_NONE, sh(6, h=(12, 0), vacate=2)), fl=OWN)), 6),        # rows, n = 12, to 0
           (c.add(prog2(track(rect(200, 40, 6, 60), BD_NONE, sh(6, w=(6, 1), vacate=3)), fl=OWN)), 6),         # columns, n = 6
           (c.add(prog2(track(rect(260, 40, 200, 120), BD_NONE, sh(6, w=(200, 40), h=(120, 30), an=anc(1, 1), lvl=(15, 8))), fl=OWN)), 6),   # both, centre, G
           (c.add(prog2(track(rect(40, 70, 100, 1), BD_NONE, sh(2, h=(1, 0), vacate=9)), fl=OWN)), 2),         # n = 1
           (c.add(prog2(track(rect(40, 80, 100, 5), BD_NONE, sh(4, h=(5, 1), vacate=9)), fl=OWN)), 4),         # n = 5
           (c.add(prog2(track(rect(40, 90, 100, 6), BD_NONE, sh(5, h=(6, 1), an=anc(2, 0), vacate=9)), fl=OWN)), 5),   # n = 6, bottom
           (c.add(prog2(track(rect(480, 40, 5, 40), BD_NONE, sh(5, w=(5, 0), h=(40, 0), an=anc(1, 2), vacate=14)), fl=OWN)), 5),   # both to 0
           (c.add(prog2(track(rect(40, 180, 100, 40), BD_NONE, w2(2), sh(3, w=(60, 20), vacate=6)), fl=OWN)), 5)]   # w0 < Wa after a WAIT
    anchors = [c.add(prog2(track(rect(20 + 70 * i, 400, 60, 50), BD_NONE, sh(3, w=(60, 20), h=(50, 16), an=anc(i // 3, i % 3), vacate=i)),
                           fl=OWN)) for i in range(9)]                                # every anchor pair
    bad_sh = [c.add(prog2(track(rect(300, 200, 100, 40), bd_, sh(4, **kw)), fl=f_, bad=b_)) for bd_, kw, f_, b_ in [
        (BD_NONE, dict(w=(50, 60)), OWN, False),           # w1 > w0: 12
        (BD_NONE, dict(w=(101, 20)), OWN, False),          # w0 > Wa: 12
        (BD_NONE, dict(h=(0, 3)), OWN, False),             # h0 0, h1 3: 12
        (BD_NONE, dict(h=(41, 3)), OWN, False),            # h0 > Ha: 12
        (BD_NONE, dict(h=(40, 3), vacate=16), OWN, False), # vacate 16: 12
        (BD_NONE, dict(h=(40, 3), an=anc(0, 3)), OWN, True),   # horizontal anchor 3: 5
        (BD_NONE, dict(h=(40, 3), kind=1), OWN, True),     # kind 1: 5
        (BD_NONE, dict(h=(40, 3), xL=4), OWN, True),       # an unused field: 5
        (2, dict(h=(40, 3)), OWN, True),                   # a backdrop: 5
        (BD_NONE, dict(h=(40, 3)), 0, True)]]              # not OWN: 5
    st = [arm(c)]
    t = 2000
    for i, (p_, T_) in enumerate(sp_):
        st += play_to_end(i % 2, p_, 0x7400 + i, t, T_)
        t += 300
    for g in range(0, 9, 4):                                                        # four at a time, one in each slot
        st.append(step(*[o for k, a_ in enumerate(anchors[g:g + 4]) for o in (tk(t), msg(play(k, P, a_, 0x7410 + g + k)))]))
        st += [step(tk(t + P), wake()), step(tk(t + 2 * P), wake())]
        t += 200
    st += [step(tk(t + 10 * i), msg(play(0, P, b_, 0x7430 + i))) for i, b_ in enumerate(bad_sh)]
    vec("v5-shrink", st)

    # ---------------------------------------------------------------------------------------------------------------
    # the fold pairs — §7.2 "The base ... an in-place track's result at step k is a function of the base picture, b and
    # k ..., equal to the result of drawing every step between. Fold-independence with later tracks: the pixels a later
    # track painted at step t inside the in-place track's area are part of the base at t + 1"; §7.13 "two wake schedules
    # that draw different steps between the same two steps end with the same P"; §7.11 "a cell that settles to a
    # non-zero code over a dim keeps its fill, or settles to 0". Each pair: the same messages; "-a" wakes at every step,
    # "-b" at a few (the rest folded); both end at step T, and their final P must be equal on both sides (the "pair" key).
    def fold_pair(name, build, T, wakes_b):
        for sfx, wk in (("a", range(1, T)), ("b", wakes_b)):
            c, p_ = build()
            st = [arm(c), step(tk(1500), msg(batch(fill(rect(0, 0, 640, 8), 3), fill(rect(0, 470, 640, 10), 12))))]
            st += [step(tk(2000), msg(play(0, P, p_, 0x7F01)))] + [step(tk(2000 + k * P), wake()) for k in wk]
            vec(f"{name}-{sfx}", st, pair=name)
    def fb_pieces():
        c = Cache2()
        return c, c.add(prog2(track((rect(40, 40, 400, 300), rect(56, 40, 400, 300)), BD_NONE,
                                    pc(8, K_OLD, grid=(4, 3), model=RADIAL, x=240, xR=256, y=190, f=(0, 3000), lvl=(15, 7),
                                       vacate=2, ease=EASE_OUT)), fl=OWN))
    def fb_shrink():
        c = Cache2()
        return c, c.add(prog2(track(rect(100, 60, 300, 200), BD_NONE, sh(8, w=(300, 30), h=(200, 20), an=anc(1, 2), vacate=5,
                                                                           lvl=(15, 9))), fl=OWN))
    def fb_rain():
        c = Cache2(); fnt, _ = font(c, 541)
        rr = c.add(rain_rec(30, 5, 10, 14, fnt, c.add(alphabet(range(48, 58))), head=15, tail=4, reveal=2, fill=1, spread=6, flicker=3))
        return c, c.add(prog2(track(rect(20, 30, 300, 200), BD_NONE, gly(9, RAIN, rr, x=3, seed=0xC0DE)), fl=OWN))
    def fb_dim():
        c = Cache2(); fnt, _ = font(c, 545)
        al = c.add(alphabet(range(65, 80)))
        ct = c.add(cell_table([c.add(cell_list(al, 2, [cell(60 + 16 * i, 80, 13, 16, fnt, 65 + i, 0, 1 + i % 4, 15) for i in range(10)]))]))
        return c, c.add(prog2(track(rect(40, 60, 300, 120), BD_NONE, pc(8, K_OLD, lvl=(15, 3))),
                              track(rect(50, 70, 280, 40), BD_NONE, gly(8, CELLS, ct, 0, seed=8)), fl=OWN))
    fold_pair("v5-fold-pieces", fb_pieces, 8, [3, 6, 7])
    fold_pair("v5-fold-shrink", fb_shrink, 8, [2, 7])
    fold_pair("v5-fold-rain", fb_rain, 9, [4, 8])
    fold_pair("v5-fold-dim", fb_dim, 8, [1, 5, 7])

    # ---------------------------------------------------------------------------------------------------------------
    # v5-draw2 — §7.5 "DRAW, version 2 — two axes. w0, w1 both 0 (unscaled) or both 1..2048 with every step's W(t) in
    # 1..2048 (12; one 0 and one not: 12), W(t) eased as H. Output column c of a drawn width W takes source column ⌊(2c +
    # 1)·w / (2W)⌋ ...; the horizontal anchor places the drawn rect at x (left), x + ((w − W) >> 1) (centre) or x + w − W
    # (right) ... Sources: a record ..., its source window, `new`; `self` only unscaled in both axes (12). RETARGET's
    # restart path clamps W to 1..2048 and restarts it from the width the track last drew"; "The source window (DRAW v2
    # of a record, kind 0): aux0 the window's first source row, aux1 its height in rows (both after substitution; aux1 =
    # 0 means the whole record, and then aux0 must be 0). The window must lie inside the record, aux0 + aux1 ≤ its height
    # computed in 32 bits (5, decided in the walk at the record); with kind 2 or 4, aux0 and aux1 must be 0 (5) ... With a
    # kind-2 parameter (c'·pitch + arg, §6.2) substituted into aux0 (pref 16), a bound program draws one row of a strip";
    # §7.12 "At a RETARGET the start covers every state the restarted steps can paint" (the fast path's twice-run).
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 561)))
    strip = c.add(image2(60, 200, runs_pattern(60, 200, 562)))
    ov = c.add(easing([900, 2300, 3500, 4300, 4620, 4600, 4420, 4096]))   # an overshoot past E 4096
    dw = [c.add(prog2(track(rect(20 + 150 * k, 40, 140, 80), 2, d2(4, pic, 30 + 150 * k, 50, w0=10, w1=80, anchor=anc(0, k)))))
          for k in range(3)]                                                         # W 10 → 80 at each horizontal anchor
    dw += [c.add(prog2(track(rect(20 + 150 * k, 130, 140, 110), 3, d2(5, pic, 40 + 150 * k, 140, dx=20, w0=80, w1=20, h0=15, h1=60,
                                                                     anchor=anc(k, k), lvl=(6, 15), ease=EASE_OUT))))
           for k in range(3)]                                                        # W with H: (top, left), (centre, centre), (bottom, right)
    dw += [c.add(prog2(track(rect(20, 250, 600, 30), 4, d2(3, pic, 20, 250, w0=1, w1=1)),                    # W = 1
                       track(rect(20, 285, 600, 30), 4, d2(3, pic, 20, 285, w0=40, w1=40)),                  # W = w
                       track(rect(20, 320, 600, 30), 4, d2(3, pic, 20, 320, w0=80, w1=80, opt=0x10)),        # 2w, transparent
                       track(rect(20, 355, 600, 30), 4, d2(3, pic, -700, 355, w0=2048, w1=2048, opt=0x20)))),   # 2048, clipped; inverse
           c.add(prog2(track(rect(300, 400, 200, 70), 2, dnew(4, 300, 400, w0=200, w1=50, h0=70, h1=30, anchor=anc(1, 1))), fl=OWN)),   # W and H on `new`
           c.add(prog2(track(rect(60, 400, 200, 70), BD_NEW, dnew(4, 60, 400, w0=100, w1=400, anchor=anc(0, 2))), fl=OWN | LAND))]   # `new` widened, right anchor
    selfw = c.add(prog2(track(rect(520, 400, 60, 40), 2, d2(4, 0, 520, 400, kind=K_SELF, w0=20, w1=20))))   # `self` scaled: 12
    rtw = c.add(prog2(track(rect(20, 300, 160, 120), 4, d2(8, pic, 30, 300, ease=TABLE, table=ov, pref0=pref(0, F_W0), pref1=pref(1, F_W1)))))
    unseen = c.add(prog2(track(rect(400, 300, 60, 60), 2, d2(6, strip, 400, 300, pref0=pref(0, F_DY)))))   # the strip panned by P0
    win = c.add(prog2(track(rect(200, 430, 60, 10), 2, d2(4, strip, 200, 430, aux1=10, pref0=pref(0, F_AUX0)))))   # one 10-row window
    winsc = c.add(prog2(track(rect(280, 400, 120, 40), 2, d2(4, strip, 280, 400, aux1=10, h0=10, h1=30, w0=60, w1=120,
                                                             anchor=anc(1, 1), pref0=pref(0, F_AUX0)))))   # the window scaled both ways
    wlast = c.add(prog2(track(rect(500, 40, 60, 40), 2, d2(4, pic, 500, 40, aux0=20, aux1=10))))         # the record's last rows: taken
    bad_w = [c.add(prog2(track(rect(500, 100, 100, 60), bd_, seg_), fl=f_, bad=b_)) for bd_, seg_, f_, b_ in [
        (2, d2(4, pic, 500, 100, aux0=3), 0, True),                                  # aux1 0 with aux0 ≠ 0: 5
        (2, d2(4, pic, 500, 100, aux0=21, aux1=10), 0, True),                        # past the record (31 > 30): 5
        (2, d2(4, pic, 500, 100, aux0=0xFFF0, aux1=0x20), 0, True),                  # past it in 32 bits (16 bits would wrap to 16): 5
        (2, dnew(4, 500, 100, aux1=5), OWN, True),                                   # a window on `new`: 5
        (2, d2(4, 0, 500, 100, kind=K_SELF, aux0=1), 0, True),                       # on `self`: 5
        (2, d2(4, pic, 500, 100, w0=0, w1=50), 0, False),                            # one 0 and one not: 12
        (2, d2(4, pic, 500, 100, w0=2049, w1=2049), 0, False),                       # 2049: 12
        (2, d2(8, pic, 500, 100, w0=100, w1=2000, ease=TABLE, table=ov), 0, False),  # an eased W past 2048: 12
        (2, d2(4, pic, 500, 100, w0=40, w1=40, anchor=anc(0, 3)), 0, True)]]          # horizontal anchor 3: 5
    wcap = c.reserve(cap_total((60, 40)) + cap_total((100, 60)))
    st = [arm(c)]
    t = 2000
    for i, p_ in enumerate(dw):
        st += play_to_end(i % 4, p_, 0x7500 + i, t, (4, 4, 4, 5, 5, 5, 3, 4, 4)[i])
        t += 300
    st += [step(tk(t), msg(play(0, P, selfw, 0x7510, wcap))),                       # `self` scaled: 12
           step(tk(t + 10), msg(play(1, P, rtw, 0x7511, P=(100, 100)))), step(tk(t + 10 + P), wake()),
           step(tk(t + 10 + 2 * P), msg(retarget(1, (2040, 2040)))),                # the restart passes 2048: clamped
           step(tk(t + 10 + 6 * P), wake()), step(tk(t + 10 + 9 * P), wake()),
           step(tk(t + 10 + 10 * P), msg(retarget(1, (5, 5)))),                     # the restart passes 1: clamped
           step(tk(t + 10 + 14 * P), wake()), step(tk(t + 10 + 17 * P), wake())]
    t += 1000
    st += [step(tk(t), msg(play(2, P, unseen, 0x7512, P=(-20,)))), step(tk(t + P), wake()),   # rows 0..~66 of the strip
           step(tk(t + P + 5), msg(retarget(2, (-130,)))),                         # its restart shows rows the opening steps never did
           step(tk(t + 2 * P + 5), wake()), step(tk(t + 6 * P + 5), wake())]
    t += 400
    st += [step(tk(t + 10 * i), msg(play(3, P, b_, 0x7520 + i))) for i, b_ in enumerate(bad_w)]
    st += [step(tk(t + 100), msg(play(3, P, wlast, 0x7530)))]
    t += 300
    st += [step(tk(t), msg(bind_list(0, NONE, 24, 0, 10, 1)),
                msg(bind_set(0, ANY, UP, 0, 1, 1, P, win, [(K_PITCH, 0)])),         # aux0 = c' × 10: the row c'
                msg(bind_set(1, ANY, DOWN, 0, -1, 1, P, winsc, [(K_PITCH, 0)])))]   # scaled, the same slot
    st += [step(tk(t + 10), inp(RING, UP)), step(tk(t + 10), wake()),             # c' 1: rows 10..19
           step(tk(t + 20), inp(RING, UP)), step(tk(t + 20), wake()),             # c' 2
           step(tk(t + 30), inp(RING, DOWN)), step(tk(t + 30), wake()),           # c' 1, scaled
           step(tk(t + 40), msg(bind_list(0, NONE, 24, 17, 10, 2))),               # the cursor 1 + 17 = 18
           step(tk(t + 50), inp(RING, UP)), step(tk(t + 50), wake()),             # c' 19: rows 190..199, the record's last
           step(tk(t + 60), inp(RING, UP)),                                       # c' 20: rows 200..209 past the record: 5
           step(tk(t + 60 + 3 * P), wake())]
    vec("v5-draw2", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-cells — §7.6 "Kind 0 CELLS. src names a cell table ...; aux0 (after substitution) is the index; an index at or
    # past n is 5 ... The cell list ...; old and new 0 or 32..255; fill 0..15 or 0xFF (none); the cell's opt: level bits
    # 0–3, bit 5 inverse, bits 4, 6 and 7 zero ... The alphabet ... Any of these out of its range, or outside the cache: 5
    # ... With n the segment's steps after substitution and N = noise, n − N ≥ 1 (12). The schedule of cell c: s_c = 1 +
    # (H2(seed, c) mod (n − N)); at local step t the cell shows its old code for t < s_c, alphabet[H3(seed, c, t) mod
    # n_alpha] for s_c ≤ t < s_c + N, its new code from s_c + N on. Each step, cells in list order: when fill is not
    # 0xFF, the box ... is filled with fill unless t ≥ s_c + N and new ≠ 0 (by phase, not by the code shown); then, unless
    # the code shown is 0 or 32, its glyph is drawn ... through the cell's LUT make_lut((opt & 0x20) | ⌊(opt & 15)·lvl(t)
    # / 15⌋)"; "Positions ... offsets"; "Read range: ... A cache write that meets it closes the instance"; §7.8 SET's kind 3.
    c = Cache2(); fnt, gl = font(c, 551)
    alpha = c.add(alphabet(range(65, 73)))
    cl0 = c.add(cell_list(alpha, 0, [cell(50 + 14 * i, 50, 12, 16, fnt, 65 + i, 80 + i, 2, 15) for i in range(10)]))   # N = 0
    cl5 = c.add(cell_list(alpha, 5, [cell(50 + 14 * i, 120, 12, 16, fnt, 48 + i, 97 + i, 3, 10) for i in range(8)]))    # N 5 of n 6
    clp = c.add(cell_list(alpha, 2, [cell(60, 190, 14, 18, fnt, 65, 32, 4),        # settles to 32: by phase, not filled; 32 draws nothing
                                     cell(80, 190, 14, 18, fnt, 66, 0, 4),         # settles to 0: filled to the end
                                     cell(100, 190, 14, 18, fnt, 0, 67, 0xFF),     # old 0: nothing drawn; fill none
                                     cell(120, 190, 14, 18, fnt, 32, 68, 6, 0x28), # old 32; inverse at level 8
                                     cell(140, 190, 14, 18, fnt, 69, 70, 0, 7)]))  # fill 0 (a level, not none)
    ctab = c.add(cell_table([cl0, cl5, clp]))
    pcl = [(c.add(prog2(track(rect(40, 40, 200, 60), 1, gly(6, CELLS, ctab, 0, seed=11)))), 6),                 # not OWN: END written
           (c.add(prog2(track(rect(40, 110, 200, 60), 1, gly(6, CELLS, ctab, 1, seed=12, lvl=(4, 15))))), 6),   # n = N + 1; the ramp
           (c.add(prog2(track(rect(40, 180, 200, 60), 9, w2(6)),
                        track(rect(50, 186, 140, 30), BD_NONE, gly(6, CELLS, ctab, 2, seed=13)))), 6),            # the fill by phase
           (c.add(prog2(track(rect(300, 40, 200, 60), BD_NEW, gly(5, CELLS, ctab, 0, x=250, y=-10, seed=14)), fl=OWN)), 5),   # over backdrop `new`
           (c.add(prog2(track((rect(300, 120, 200, 60), rect(316, 120, 200, 60)), 3,
                              gly(5, CELLS, ctab, 0, x=250, xR=266, y=70, dx=10, dxR=-10, dy=4, seed=15, opt=0x80)))), 5)]   # per lens, moving, the tag mixed
    pk3 = c.add(prog2(track(rect(300, 300, 200, 60), 1, gly(4, CELLS, ctab, 0, x=250, y=250, pref0=pref(0, F_AUX0)))))   # the index by kind 3
    def bcell(**kw):
        d = dict(bx=60, by=50, bw=12, bh=16, font=fnt, old=65, new=66, fill=2, opt=15); d.update(kw)
        return cell(**d)
    bad_tabs = [cell_table([c.add(cell_list(alpha, 1, [], count=0))]),             # count 0
                cell_table([c.add(cell_list(alpha, 1, [bcell()], count=513))]),     # count 513
                cell_table([c.add(cell_list(alpha, 1, [bcell(old=5)]))]),           # old 5
                cell_table([c.add(cell_list(alpha, 1, [bcell(new=31)]))]),          # new 31
                cell_table([c.add(cell_list(alpha, 1, [bcell(fill=16)]))]),         # fill 16
                cell_table([c.add(cell_list(alpha, 1, [bcell(opt=0x1F)]))]),        # opt bit 4
                cell_table([c.add(cell_list(c.add(alphabet([], n=0)), 1, [bcell()]))]),   # an alphabet of 0 codes
                cell_table([c.add(cell_list(c.add(alphabet([65, 31])), 1, [bcell()]))]),  # an alphabet code 31
                cell_table([cl0], n=0),                                             # a table of n 0
                cell_table([cl0], n=1025),                                          # n 1025
                cell_table([PAST]),                                                 # a list outside the cache
                cell_table([c.add(cell_list(alpha, 1, [bcell(font=PAST)]))]),       # a font outside the cache
                cell_table([c.add(cell_list(alpha, 1, [bcell()], res=1))]),         # the list header's reserved byte
                cell_table([cl0], res=1)]                                           # the table's reserved u16
    gpast = c.add(font224([PAST if k == 33 else gl[k % 6] for k in range(224)]))    # code 65's glyph record outside the cache
    bad_tabs.append(cell_table([c.add(cell_list(alpha, 1, [bcell(font=gpast, old=66, new=65)]))]))
    bad_c = [c.add(prog2(track(rect(40, 260, 200, 60), 1, gly(4, CELLS, c.add(t_))), bad=True)) for t_ in bad_tabs]
    bad_c.append(c.add(prog2(track(rect(40, 260, 200, 60), 1, gly(4, CELLS, ctab, 3)), bad=True)))   # index 3 of n 3: 5
    nN = c.add(prog2(track(rect(40, 260, 200, 60), 1, gly(5, CELLS, c.add(cell_table([c.add(cell_list(alpha, 5, [bcell()]))]))))))   # n − N = 0: 12
    g32past = c.add(font224([PAST] + [gl[k % 6] for k in range(1, 224)]))           # code 32's entry outside the cache (two-way: is 32 walked?)
    w32 = c.add(prog2(track(rect(40, 330, 200, 60), 1, gly(4, CELLS, c.add(cell_table([c.add(cell_list(alpha, 1, [bcell(font=g32past, old=32)]))]))))))
    st = [arm(c)]
    t = 2000
    for i, (p_, T_) in enumerate(pcl):
        st += play_to_end(i % 2, p_, 0x7600 + i, t, T_)
        t += 300
    gk = gl[(66 - 32) % 6]                                                           # the glyph code 66 names (cl0's first new code is 80; 66 is an alphabet code)
    st += [step(tk(t), msg(play(2, P, pcl[0][0], 0x7610))), step(tk(t + P), wake()),
           step(tk(t + P + 5), msg(cache_write2((gk, dict(c.entries)[gk])))),        # a cache write over a glyph record it reads: closed (outcome 1)
           step(tk(t + 2 * P), wake()),
           step(tk(t + 2 * P + 5), msg(play(2, P, pcl[0][0], 0x7611))),
           step(tk(t + 2 * P + 10), msg(cache_write2((alpha, dict(c.entries)[alpha])))),   # over its alphabet: closed
           step(tk(t + 2 * P + 20), msg(close(0xFF)))]
    t += 400
    st += [step(tk(t), msg(bind_list(0, NONE, 4, 0, 10, 1)),
                msg(bind_set(0, ANY, UP, 0, 1, 1, P, pk3, [(K_CUR, 0)])),            # index = the cursor before the move
                msg(bind_set(1, ANY, DOWN, 0, -1, 1, P, pk3, [(K_CUR, 2)])))]       # cursor + 2
    for k in range(3):                                                               # UP at cursors 0, 1, 2: lists 0, 1, 2
        st += [step(tk(t + 10 + 10 * k), inp(RING, UP)), step(tk(t + 10 + 10 * k), wake())]
    st += [step(tk(t + 50), inp(RING, DOWN)),                                       # cursor 3: index 5, past n 3: 5
           step(tk(t + 60), msg(bind_set(1, ANY, DOWN, 0, -1, 1, P, pk3, [(K_CUR, -1)])), inp(RING, DOWN)), step(tk(t + 60), wake()),   # index 2: drew
           step(tk(t + 60 + 3 * P), wake())]
    t += 400
    st += [step(tk(t + 10 * i), msg(play(3, P, b_, 0x7620 + i))) for i, b_ in enumerate(bad_c + [nN, w32])]
    vec("v5-cells", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-rain — §7.6 "Kind 1 RAIN. src names a rain record (16 B) ... (levels 0..15; out of range or reserved bytes: 5).
    # With the track's area (l, top, Wa, Ha) on this lens, R = ⌈Ha / ch⌉. Column c lies at x_c = l + X(t) + c·cw, its cell
    # row r at y_r = top + Y(t) + r·ch, its start offset o_c = H2(seed, c) mod (spread + 1) and its head ... head_c = −o_c
    # + (((R + o_c + trail)·e) >> 12) ... Lit cells r with head_c − trail < r ≤ head_c and 0 ≤ r < R ...: the box filled
    # with fillLvl, then the glyph alphabet[H3(seed, c, r·256 + ⌊t / flicker⌋) mod n_alpha] drawn at (x_c, y_r), clipped
    # to its cell's box (code 32 draws nothing ...), through make_lut(⌊L_u·lvl(t) / 15⌋) with L_u = (headLvl·(trail − 1 −
    # u) + tailLvl·u) / (trail − 1) (headLvl when trail = 1). Above the trail ...: reveal 1 paints the column's cell boxes
    # from the shadow (`new`, OWN programs only), reveal 2 fills them with fillLvl, reveal 0 leaves them. Below the head
    # nothing is painted"; §7.2 "a rain track in place has dxL = dxR = dy = 0 (12)".
    c = Cache2(); fnt, gl = font(c, 571)
    al = c.add(alphabet(range(65, 75)))
    al32 = c.add(alphabet([32, 66, 32, 67]))
    rr = [c.add(rain_rec(14, 4, 8, 12, fnt, al, 15, 3, reveal=0, fill=1, spread=3, flicker=1)),     # reveal 0
          c.add(rain_rec(14, 4, 8, 12, fnt, al, 15, 2, reveal=1, fill=0, spread=5, flicker=2)),     # reveal 1
          c.add(rain_rec(14, 6, 8, 12, fnt, al, 14, 4, reveal=2, fill=5, spread=2, flicker=4)),     # reveal 2, flicker 4
          c.add(rain_rec(14, 1, 8, 12, fnt, al, 12, 3, reveal=0, fill=2, spread=0, flicker=1)),     # trail 1, spread 0
          c.add(rain_rec(24, 3, 5, 7, fnt, al, 15, 6, reveal=0, fill=3, spread=1, flicker=1)),      # glyphs up to 9 × 13 in 5 × 7 cells
          c.add(rain_rec(16, 3, 8, 12, fnt, al32, 15, 5, reveal=2, fill=0, spread=4, flicker=1))]   # code 32 skipped
    prn = [(c.add(prog2(track(rect(20, 20, 112, 50), 2, gly(8, RAIN, rr[0], seed=21)))), 8),                       # not OWN: END written; R = 5
           (c.add(prog2(track(rect(150, 20, 112, 50), BD_NONE, gly(8, RAIN, rr[1], x=2, seed=22)), fl=OWN | LAND)), 8),   # in place: the shadow above the trail
           (c.add(prog2(track(rect(280, 20, 112, 50), BD_NONE, gly(10, RAIN, rr[2], seed=23)), fl=OWN)), 10),
           (c.add(prog2(track(rect(410, 20, 112, 50), 4, gly(8, RAIN, rr[3], y=3, seed=24)))), 8),
           (c.add(prog2(track(rect(20, 100, 100, 70), 0, gly(8, RAIN, rr[4], seed=25, lvl=(15, 6))))), 8),   # 24 columns of 5 past the area's 100
           (c.add(prog2(track(rect(150, 100, 128, 60), BD_NONE, gly(8, RAIN, rr[5], seed=26)), fl=OWN)), 8),
           (c.add(prog2(track(rect(300, 100, 112, 50), 1, gly(8, RAIN, rr[0], dx=30, dy=8, seed=27)))), 8),   # moving offsets (not in place)
           (c.add(prog2(track((rect(420, 100, 112, 50), rect(436, 100, 112, 50)), 2, gly(8, RAIN, rr[0], seed=28, opt=0x80)))), 8)]   # per lens
    def brain(**kw):
        d = dict(cols=4, trail=3, cw=8, ch=12, font=fnt, alpha=al); d.update(kw)
        return c.add(rain_rec(**d))
    bad_r = [c.add(prog2(track(rect(20, 200, 112, 50), BD_NONE, gly(8, RAIN, rr[1])), bad=True)),               # reveal 1 outside OWN: 5
             c.add(prog2(track(rect(20, 200, 112, 50), BD_NONE, gly(8, RAIN, rr[2], dy=5)), fl=OWN)),           # in place, moving offsets: 12
             c.add(prog2(track((rect(20, 200, 112, 50), rect(36, 200, 112, 50)), BD_NONE, gly(8, RAIN, rr[2], xR=16, dxR=5)), fl=OWN))]   # per lens, dxR: 12
    bad_r += [c.add(prog2(track(rect(20, 200, 112, 50), 2, gly(8, RAIN, brain(**kw))), bad=True)) for kw in [
        dict(cols=0), dict(cols=129), dict(trail=0), dict(trail=33), dict(cw=0), dict(ch=0), dict(reveal=3), dict(head=16),
        dict(tail=16), dict(fill=16), dict(flicker=0), dict(res=1), dict(alpha=PAST), dict(font=PAST)]]
    st = [arm(c)]
    t = 2000
    for i, (p_, T_) in enumerate(prn):
        st += play_to_end(i % 2, p_, 0x7700 + i, t, T_)
        t += 400
    st += [step(tk(t + 10 * i), msg(play(2, P, b_, 0x7720 + i))) for i, b_ in enumerate(bad_r)]
    vec("v5-rain", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-after — §7.7 "PLAY's close pass, except that an owning instance in slot `after` is not closed. If slot `after`
    # holds an owning instance, drawing or done, the new instance records that instance's (slot, tag, ordinal) and takes t0
    # = the later (signed 32-bit compare) of now and t0_a + T_a·P_a ... when it is drawing, and t0 = now when it is done;
    # otherwise t0 = now and nothing is recorded"; "When it is due: while its t0 is ahead of now ..., nothing is due and
    # its due time is t0; after t0, while its `after` slot holds the recorded (slot, tag, ordinal) in state drawing,
    # nothing is due and its due time is now plus its own P ... The copy hook decides each slot's waiting test on the slot
    # states as they stood when the present began, so an out half's step T and its in half's first step are never drawn
    # by one present, whatever their slots"; "At its first drawn step the hook empties the recorded instance — when the
    # `after` slot still holds that same triple and it was done when the present began — silently"; "A close of a waiting
    # instance ... is a close of a drawing instance: outcome 1"; §7.2 "for a PLAY-AFTER, the out half's last pose where the
    # out half owned".
    c = Cache2(); fnt, _ = font(c, 581)
    al = c.add(alphabet(range(65, 75)))
    R1r = c.add(rain_rec(30, 4, 8, 12, fnt, al, 15, 3, reveal=1, spread=4, flicker=1))
    OA = rect(100, 100, 240, 120)
    oh = c.add(prog2(track(OA, BD_NONE, pc(4, K_OLD, dx=-80, lvl=(15, 8))), fl=OWN))                   # the out half, T 4
    ih = c.add(prog2(track(OA, BD_NONE, r2(4, RIGHT, K_NEW, 100, 100)), fl=OWN | LAND))                 # the in half, T 4
    ihr = c.add(prog2(track(OA, BD_NONE, gly(5, RAIN, R1r, seed=31)), fl=OWN | LAND))                   # in place: rain reveal 1, T 5
    ih2 = c.add(prog2(track(rect(100, 100, 240, 200), BD_NONE, r2(4, TOP, K_NEW, 100, 100)), fl=OWN | LAND))   # wider than OA
    other = c.add(prog(track(rect(400, 300, 100, 40), 4, fillseg(4, 9))))
    near = c.add(prog(track(rect(120, 240, 60, 30), 5, fillseg(4, 10))))                                # meets ih2, not OA
    nonown = c.add(prog2(track(rect(400, 360, 100, 40), 5, f2(4, 8))))
    st = [arm(c)]
    st += [step(tk(2000), msg(play(2, P, oh, 0x8001))),                             # the out half: t0_a 2000, steps due 2000 .. 2102
           step(tk(2010), msg(batch(fill(rect(110, 110, 100, 40), 11), play_after(3, P, ih, 0x8002, 2)))),   # t0 = 2000 + 4·34 = 2136 (W: a future t0)
           step(tk(2034), wake()), step(tk(2068), wake()),
           step(tk(2102), wake()),                                                  # the out half's T: done, owning; the in half's t0 ahead
           step(tk(2136), wake()),                                                  # t0: the in half's step 1; the done out half emptied silently
           step(tk(2170), wake()), step(tk(2238), wake())]                          # its T: LAND
    st += [step(tk(3000), msg(play(3, P, oh, 0x8003))),                             # the slots the other way round: out in 3, in in 0
           step(tk(3010), msg(play_after(0, P, ih, 0x8004, 3))),                    # t0 = 3136
           step(tk(3140), wake()),                                                  # a late out half: its step T now; the in half waits (states as the present began)
           step(tk(3140), wake()),                                                  # the in half's step 1 in the next present
           step(tk(3140 + 3 * P), wake())]
    st += play_to_end(1, oh, 0x8005, 4000, 4) + [
           step(tk(4120), msg(play_after(2, P, ih, 0x8006, 1))),                    # a done owner: t0 = now, recorded; its own present draws step 1, empties slot 1
           step(tk(4120 + P), wake()), step(tk(4120 + 3 * P), wake())]
    st += [step(tk(5000), msg(play(1, P, oh, 0x8007))),
           step(tk(5010), msg(play_after(2, P, ih, 0x8008, 1))),                    # t0 = 5136
           step(tk(5034), wake()),
           step(tk(5050), msg(play(1, P, other, 0x8009))),                          # slot 1 played over: the out half closed (outcome 1); the in half's rect held (it owns)
           step(tk(5136), wake()),                                                  # t0: the in half draws; `other` (another triple) neither waited on nor emptied
           step(tk(5136 + 3 * P), wake())]
    st += [step(tk(5600), msg(play(0, P, oh, 0x800A))),
           step(tk(5610), msg(play_after(1, P, ih, 0x800B, 0))),
           step(tk(5620), msg(close(1))),                                           # a waiting instance: outcome 1
           step(tk(5600 + 3 * P), wake())]                                          # the out half to its T, untouched
    st += [step(tk(6000), msg(play(0, P, oh, 0x800C))),
           step(tk(6005), msg(batch(fill(rect(150, 120, 120, 60), 14), play_after(1, P, ihr, 0x800D, 0)))),   # the rain's base: the out half's last pose
           *[step(tk(6000 + k * P), wake()) for k in range(1, 9)]]
    st += [step(tk(6600), msg(close(0xFF)), tk(6600), msg(play(2, P, nonown, 0x800E))),
           step(tk(6610), msg(play_after(3, P, ih, 0x800F, 2))),                    # slot 2 not owning: t0 = now, nothing recorded; step 1 now
           step(tk(6610 + 3 * P), wake())]
    st += [step(tk(7000), msg(close(0xFF)), tk(7000), msg(play(0, P, oh, 0x8010))),
           step(tk(7010), msg(play(1, P, near, 0x8011)), tk(7010), msg(play(3, P, other, 0x8012))),
           step(tk(7020), msg(play_after(3, P, ih2, 0x8013, 0))),                   # closes its own slot's `other` and `near` (meets), not the owner in slot 0
           step(tk(7102), wake()), step(tk(7136), wake()), step(tk(7238), wake())]
    w0 = 0xFFFFFFA0                                                                 # across the clock's wrap (§7.7 "signed 32-bit compare")
    st += [step(tk(0x7FFFFFF0), {"lease": "acquire"}, flags(FULL5), msg(kf), *writes(c)),
           step(tk(0xFFFFFF80), {"lease": "acquire"}, flags(FULL5), msg(kf), *writes(c)),
           step(tk(w0), msg(play(0, P, oh, 0x8020))),                               # t0_a + 4·34 wraps to 0x28
           step(tk(w0 + 16), msg(play_after(1, P, ih, 0x8021, 0))),                 # the later by a signed compare: 0x28, not now
           *[step(tk((w0 + k * P) & M32), wake()) for k in (1, 2, 3, 4, 7)]]       # the out half's 2, 3, T; the in half's 1 and T after the wrap
    vec("v5-after", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-ring — §7.8 "Mode 27 sub 4 LIST-RING ...: LIST's body, then flags u8 (bit 0 RING; bits 1–7 zero, 12). It applies
    # LIST and sets the list's RING flag to flags bit 0; a plain LIST clears it ... With RING the shift is applied modulo
    # the count: cursor := (old + shift) mod count, mod Euclidean ..., never lost by the shift; a lost cursor stays lost";
    # "A fire on a RING list: count 1 with a step ≠ 0 → the edge (a tap on a one-item list is not an edge); else c' =
    # (cursor + step) mod count (Euclidean) and the virtual cursor v = cursor + step (unwrapped). Parameters: kind 1 the
    # item table's entry at (v + arg) mod count (Euclidean; no item table → the edge); kind 2 v·pitch + arg (s32, outside
    # s16 → 12); kinds 0 and 3 as on any list ... The 115 carries field 18 = 1 when v ≠ c' ... EFFECTS clear at a fire on
    # a RING list → 15"; "SET's kind 3 (bit-11 build, while EFFECTS is armed; else 12): the parameter is cursor + arg, the
    # cursor before the move (s32, outside s16 → 12) ... A fire on an entry with a kind-3 parameter while EFFECTS is clear
    # ... → 15"; §6.3's order with LIST-RING 13 B and EFFECTS (15) after BIND.
    c, f = c2_fixture(); s = Seq()
    kp = c.add(prog2(track(A0, 2, d2(4, f.rows, 100, 0, lvl=(4, 15), pref0=pref(0, F_Y)))))       # y = P0
    NE = flags(DRAW2 | ENGINE | BIND | ZWRITE)
    def fire(t_, *ops): s.fire(); return [step(tk(t_), *ops), step(tk(t_), wake())]
    def miss(t_, *ops): s.fire(); return [step(tk(t_), *ops)]                     # a matched event that draws nothing
    ent = lambda e, ev, lst, slot, p4, prm: msg(bind_set(e, ANY, ev, lst, 1 if ev == UP else -1, slot, P, p4, prm))
    st = [arm(c), step(tk(1010), msg(bind_ring(0, f.itab, 4, 0, 10, 1)),
                       ent(0, UP, 0, 0, f.pan0, [(K_PITCH, 100)]), ent(1, DOWN, 0, 0, f.pan0, [(K_PITCH, 100)]))]   # y = v × 10 + 100
    st += fire(2000, inp(RING, DOWN))                                              # at 0: c' 3, v −1: y 90; field 18
    st += fire(2100, inp(RING, UP))                                                # at 3: c' 0, v 4: y 140; field 18
    st += fire(2200, inp(RING, UP))                                                # at 0: c' 1, no wrap: no field 18
    st += [step(tk(2300), ent(0, UP, 0, 0, f.itemp, [(K_ITEM, 0)]), ent(1, DOWN, 0, 0, f.itemp, [(K_ITEM, 2)]))]   # kind 1
    st += fire(2400, inp(RING, DOWN))                                              # at 1: c' 0, v 0: item 2
    st += fire(2500, inp(TOUCH_R, DOWN, 30))                                       # at 0: c' 3, v −1: item (−1 + 2) mod 4 = 1; field 18
    st += [step(tk(2600), ent(0, UP, 0, 0, f.itemp, [(K_ITEM, -7)]))]
    st += fire(2610, inp(RING, UP))                                                # at 3: c' 0, v 4: item (4 − 7) mod 4 = 1 (Euclidean)
    st += [step(tk(2700), msg(bind_ring(0, NONE, 4, 0, 10, 2)))] + miss(2710, inp(RING, UP))   # no item table: the edge
    st += [step(tk(2800), msg(bind_ring(0, f.itab, 4, 6, 10, 3))),                 # the shift modulo the count: 0 + 6 → 2
           step(tk(2810), msg(bind_ring(0, f.itab, 4, -9, 10, 4))),                # 2 − 9 → 1 (Euclidean)
           step(tk(2820), msg(bind_ring(0, f.itab, 4, 0, 10, 5, 2))),              # flags bit 1: 12, nothing applied
           step(tk(2830), msg(bind_ring(0, f.itab, 4, 0, 10, 5, 0)))]              # flags 0: RING := 0 (cursor 1)
    st += fire(2840, inp(RING, DOWN))                                              # c' 0: drew
    st += miss(2900, inp(RING, DOWN))                                              # c' −1 on a plain list: the edge
    st += [step(tk(2910), msg(bind_ring(0, f.itab, 4, 0, 10, 6)))]                 # RING again (cursor 0)
    st += fire(2920, inp(RING, DOWN))                                              # wraps: c' 3
    st += [step(tk(3000), msg(bind_list(0, f.itab, 4, 0, 10, 7)))] + miss(3010, inp(RING, UP))   # a plain LIST clears RING: at 3, the edge
    st += [step(tk(3020), msg(bind_list(0, f.itab, 4, 100, 10, 8))),               # lost by a plain shift
           step(tk(3030), msg(bind_ring(0, f.itab, 4, 1, 10, 9)))]                 # a lost cursor stays lost under LIST-RING
    st += miss(3040, inp(RING, UP))                                                # 18
    st += [step(tk(3050), msg(discard(0xFF, (s.n + 1 - 0x4000) & 0xFFFF, 0, 2)))]   # DISCARD restores it: 2
    st += fire(3060, inp(RING, UP))                                                # c' 3
    st += [step(tk(3100), msg(bind_clear(0)), msg(bind_clear(1)), msg(bind_ring(2, f.itab, 1, 0, 10, 1)),   # a one-item ring, slot 3
                ent(4, UP, 2, 3, f.press0, [(K_PITCH, 100)]), msg(bind_set(5, RING, TAP, 2, 0, 3, P, f.press0, [(K_PITCH, 100)])))]
    st += miss(3110, inp(TOUCH_L, UP, 20))                                         # count 1 with a step: the edge
    st += fire(3120, inp(RING, TAP))                                               # a tap on a one-item list is not an edge: drew
    st += [step(tk(3200), msg(bind_clear(4)), msg(bind_clear(5)), msg(bind_ring(3, NONE, 2, 0, 20000, 1)),
                ent(6, UP, 3, 3, f.press0, [(K_PITCH, 0)]))]                       # kind 2 at v: v × 20,000
    st += fire(3210, inp(RING, UP))                                                # at 0: c' 1, v 1: 20,000 drew
    st += miss(3220, inp(RING, UP))                                                # at 1: c' 0, v 2: 40,000 outside s16: 12 (c' × pitch fits)
    st += [step(tk(3300), msg(bind_clear(6)), msg(bind_ring(0, f.itab, 4, 0, 10, 10)),   # list 0 rings again at 3
                ent(0, UP, 0, 0, kp, [(K_CUR, 0)]), ent(1, DOWN, 0, 0, kp, [(K_CUR, 100)]))]   # kind 3: the cursor before the move
    st += fire(3310, inp(RING, UP))                                                # at 3: c' 0, y = 3
    st += fire(3320, inp(RING, DOWN))                                              # at 0: c' 3, y = 0 + 100
    st += [step(tk(3330), ent(0, UP, 0, 0, kp, [(K_CUR, 32765)]))] + miss(3340, inp(RING, UP))   # 3 + 32,765 = 32,768: 12
    st += [step(tk(3400), ent(1, DOWN, 0, 0, kp, [(K_PITCH, 100)]), msg(bind_list(1, f.itab, 4, 0, 10, 2)),
                ent(2, UP, 1, 2, kp, [(K_CUR, 0)]), msg(bind_clear(0)))]           # list 0 a ring with a kind-2 entry; list 1 plain with a kind-3 one
    st += [step(tk(3410), NE, tk(3410), msg(bind_ring(0, f.itab, 4, 0, 10, 11)),    # a hand disarm: LIST-RING 15
                msg(bind_set(3, ANY, UP, 1, 1, 2, P, kp, [(K_CUR, 1)])))]          # kind 3 at a SET with EFFECTS clear: 12
    st += miss(3420, inp(RING, DOWN))                                              # a fire on a RING list with EFFECTS clear: 15
    st += miss(3430, inp(RING, UP))                                                # a kind-3 entry on a plain list with EFFECTS clear: 15
    st += [step(tk(3440), flags(FULL5))]
    st += fire(3450, inp(RING, UP))                                                # armed again: list 1 at 0, y = 0
    st += [step(tk(3500), msg(bad(bind_ring(0, f.itab, 4, 0, 10, 12)[:-1]))),      # 12 B: 1
           step(tk(3510), msg(bad(bind_ring(0, f.itab, 4, 0, 10, 12) + b"\0"))),   # 14 B: 1
           step(tk(3520), msg(bind_ring(0, PAST, 4, 0, 10, 12))),                   # the item table outside the cache: 5
           step(tk(3530), msg(bind_ring(0, f.itab, 4, 0, 10, 13, 0x80))),          # flags bit 7: 12
           step(tk(3540), msg(commit(0, s.n, 0, 4, kp, (3,))))]                    # COMMIT's cursor 4 = count on a ring list: 12
    vec("v5-ring", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-budget — §7.12 "The step budget (12, after the values ...). At a PLAY, a PLAY-AFTER, a RETARGET and a fire on a
    # bit-11 build the walk computes the opened or restarted instance's cost C and, for a version-2 program, judges the
    # sum ...; Every term is computed from both lenses' rects ... C is the sum over the program's tracks of 1,024 + the
    # backdrop's term + the largest of its segments' terms" (the term list), "a program with LAND adds its owned rect's
    # area (the larger lens's)"; "The cap is 8,000,000 u ... and it bounds the sum over every instance that can draw
    # after the message or fire: every slot of this lens in state drawing once the operation's closes are done (a waiting
    # PLAY-AFTER included; a done instance draws nothing ...) — except that an instance waiting on another ... and that
    # other count as the larger of the two ..., and a chain of such waits as its largest member. Over the cap: 12, nothing
    # opened or changed (a refused RETARGET leaves the instance as it was). Every term, each C and the sum are unsigned
    # 64-bit ... A 32-bit sum is wrong"; "Version-1 programs are not refused by the budget ..., but a version-1
    # instance's C is computed at its walk and counts in the sum". Each case: its tracks, then filler tracks (a level
    # backdrop over a WAIT or a record DRAW) that bring C, with whatever else draws, to exactly 8,000,000 — accepted — and
    # to 8,000,001 — refused 12 —, each sum asserted by this file's calculator (`cost`).
    c = Cache2()
    alt = lambda w, h: [(i + i // w) & 1 for i in range(w * h)]                    # one byte-token a pixel
    heavy = c.add(image2(640, 100, alt(640, 100)))                                 # L 64,000
    big = c.add(image2(200, 100, alt(200, 100)))                                   # L 20,000
    stripe = c.add(image2(60, 120, runs_pattern(60, 120, 591)))                    # long runs across rows: a window's edge tokens
    small = c.add(image2(20, 10, pattern(20, 10, 592)))
    gsol = c.add(glyph(40, 40, [9] * 1600))                                        # the largest w·h, one 4-byte token
    gnoi = c.add(glyph(20, 20, alt(20, 20)))                                       # a smaller glyph, the longest RLE (400 B)
    g32 = c.add(glyph(30, 30, alt(30, 30)))                                        # code 32's glyph (900 B)
    g6 = c.add(glyph(6, 10, pattern(6, 10, 593)))
    fb = c.add(font224([g32] + [g6] * 32 + [gsol, gnoi] + [g6] * 189))            # 32 → g32 · 65 → gsol · 66 → gnoi · else g6
    alB, alD, alN, alC = (c.add(alphabet(x)) for x in ([65, 66, 67], [67], [32], [32, 67]))
    clB = c.add(cell_list(alB, 1, [cell(16 * i, 40, 30, 30, fb, 67, 66, 2) for i in range(40)]))   # each: Lg 400 (66's), g 1,600 (65's)
    clW = c.add(cell_list(alD, 1, [cell(0, 0, 255, 255, fb, 67, 67, 3)] * 3))     # boxes larger than their area
    cl32 = c.add(cell_list(alD, 1, [cell(20 * i, 100, 16, 16, fb, 0, 32, 1) for i in range(30)]))   # codes 0 and 32 name no glyph
    clN = c.add(cell_list(alN, 1, [cell(10 * i, 300, 8, 8, fb, 0, 32, 4) for i in range(20)]))      # names none: its box and 64
    ctB = c.add(cell_table([clB, clW, cl32, clN]))
    rB = c.add(rain_rec(20, 6, 10, 14, fb, alB, 15, 4, fill=1, spread=3, flicker=2))
    rC = c.add(rain_rec(10, 4, 8, 12, fb, alC, 15, 4, fill=1, spread=2, flicker=1))     # its alphabet holds 32
    gA = c.add(glyph(255, 255, alt(255, 255)))                                     # A'1: 65,025 byte-tokens
    fA = c.add(font224([gA] * 224))
    alA = c.add(alphabet([65]))
    cellA = cell(0, 0, 255, 255, fA, 65, 65, 1)
    FULLR, TOPR = rect(0, 0, 640, 480), rect(0, 0, 640, 240)
    M = {}                                                                         # the calculator's memo: this cache's records do not move
    def exact(verb, fl=0, region=(0, 0, 640, 480), v1=False, Pv=(), others=0, count32=False):
        """The offsets of two programs: `verb`'s tracks and fillers inside `region` with C + others = CAP, and CAP + 1."""
        l0, t0, Wr, Hr = region
        R = lambda w, h: rect(l0, t0, w, h)
        if v1: segs = (drawrec(4, heavy, l0, t0), drawrec(4, big, l0, t0), fillseg(4, 6), wait(4))
        else: segs = (d2(4, heavy, l0, t0), d2(4, big, l0, t0), f2(4, 6), w2(4))
        mk = (lambda tr, reg: prog(*tr, reg=reg)) if v1 else (lambda tr, reg: prog2(*tr, fl=fl, reg=reg))
        opts = [track(R(Wr, hh), 2 if k < 3 else 1, segs[k]) for hh in {Hr, max(1, Hr // 2), max(1, Hr // 4)} for k in range(4)]
        unit = lambda tr: pcost(c, (prog(tr, reg=False) if v1 else prog2(tr, reg=False)), memo=M)
        opts = sorted(((unit(o), o) for o in opts), key=lambda x: -x[0])
        base = pcost(c, mk(verb, False), Pv, count32, memo=M) + others
        out = []
        for target in (CAP, CAP + 1):
            rest, pair_max = target - base, Wr * Hr + Wr + 2048
            hit = next(cb for n in range(0, 7 - len(verb)) for cb in combinations_with_replacement(opts, n)
                       if 2050 <= rest - sum(u for u, _ in cb) <= pair_max)     # the fewest fillers that leave the last two a remainder
            tr = list(verb) + [o for _, o in hit]
            r = rest - sum(u for u, _ in hit) - 2048
            h1 = next(h for h in range(Hr, 0, -1) if 1 <= r - min(Wr, (r - 1) // h) * h <= Wr and (r - 1) // h >= 1)
            w1 = min(Wr, (r - 1) // h1)
            tr += [track(R(w1, h1), 1, segs[3]), track(R(r - w1 * h1, 1), 1, segs[3])]
            assert len(tr) <= 8, f"{len(tr)} tracks"
            rec = mk(tr, True)
            got = pcost(c, rec, Pv, count32, memo=M) + others
            assert got == target, (target, got)
            out.append(c.add(rec))
        return out
    cases = [                                                                      # (what, the verb's tracks, exact's keywords)
        ("a record DRAW: 26·L + 4·A", [track(FULLR, 2, d2(4, big, 0, 0, dx=300))], {}),
        ("a record DRAW, its source window: L of the window's rows", [track(FULLR, 2, d2(4, stripe, 0, 0, aux0=37, aux1=20))], {}),
        ("a record DRAW whose width scales: 26·L + 10·A + w·Ha", [track(FULLR, 2, d2(4, big, 0, 0, w0=300, w1=600))], {}),
        ("a record REVEAL", [track(FULLR, 2, r2(4, TOP, K_RECORD, 0, 0, src=big))], {}),
        ("DRAW `new`: 3·A", [track(FULLR, 2, dnew(4, 0, 0, dx=40))], dict(fl=OWN)),
        ("DRAW `new` whose width scales: 10·A", [track(FULLR, 2, dnew(4, 0, 0, w0=320, w1=640))], dict(fl=OWN)),
        ("REVEAL of a level, of `new`: A", [track(FULLR, 2, r2(4, TOP, K_LEVEL, 0, 0, src=7, w=300, h=200)),
                                            track(FULLR, 3, r2(4, LEFT, K_NEW, 0, 0))], dict(fl=OWN)),
        ("FILL: A; the backdrop `new`: A", [track(FULLR, 2, f2(4, 6)), track(FULLR, BD_NEW, w2(4))], dict(fl=OWN)),
        ("PIECES layer new: 3·A", [track(FULLR, 2, pc(4, K_NEW, grid=(8, 8), model=RANDOM, dx=40, dy=40))] * 2, dict(fl=OWN)),
        ("PIECES layer old: 3·A", [track(TOPR, BD_NONE, pc(4, K_OLD, dx=40, vacate=1))], dict(fl=OWN, region=(0, 240, 640, 240))),
        ("SHRINK: 3·A", [track(TOPR, BD_NONE, sh(4, h=(240, 60)))], dict(fl=OWN, region=(0, 240, 640, 240))),
        ("SHRINK whose width scales: 13·A", [track(TOPR, BD_NONE, sh(4, w=(640, 100), h=(240, 60)))], dict(fl=OWN, region=(0, 240, 640, 240))),
        ("CELLS: Lg and g each its own largest; a box over its area", [track(FULLR, 2, gly(4, CELLS, ctB, 0)),
                                                                       track(rect(0, 0, 100, 80), 2, gly(4, CELLS, ctB, 1))], {}),
        ("CELLS: codes 0 and 32 not counted", [track(FULLR, 2, gly(4, CELLS, ctB, 2))], {}),
        ("CELLS: a cell naming none counts its box and 64", [track(FULLR, 2, gly(4, CELLS, ctB, 3))], {}),
        ("RAIN: A + cols·trail·(11·cw·ch + 16·Lg + 64)", [track(FULLR, 2, gly(4, RAIN, rB))], {}),
        ("RAIN, code 32 in the alphabet, read as naming no glyph (two-way, §7.12)", [track(FULLR, 2, gly(4, RAIN, rC))], dict(count32=False)),
        ("RAIN, code 32 in the alphabet, read as naming its glyph", [track(FULLR, 2, gly(4, RAIN, rC))], dict(count32=True)),
        ("LAND: the owned rect of the larger lens", [track(rect(0, 0, 340, 480), 2, dnew(4, 0, 0, w0=200, w1=340)),
                                                     track((rect(340, 0, 100, 480), rect(440, 0, 100, 480)), 2, f2(4, 5))],
         dict(fl=OWN | LAND, region=(0, 0, 340, 480))),
        ("a version-1 program counted alone (never refused)", [track(TOPR, 2, drawrec(4, big, 0, 0))], dict(v1=True)),
    ]
    built = [(what, *exact(tr, **kw)) for what, tr, kw in cases]
    selfp = exact([track(rect(0, 0, 200, 100), BD_SELF, d2(4, 0, 0, 0, kind=K_SELF, dx=20)),
                   track(rect(0, 100, 200, 100), 3, r2(4, LEFT, K_SELF, 0, 100))])    # `self`: 10·A (backdrop, DRAW, REVEAL)
    rtsel = [track(FULLR, 2, d2(4, 0, 0, 0, pref0=pref(0, F_SRC)))]                 # src = P0: RETARGET re-walks it
    rt_at, rt_over = exact(rtsel, Pv=(heavy,))
    X = c.add(prog2(track(TOPR, 2, d2(4, heavy, 0, 0))))                            # another instance, drawing in slot 0
    CX = cost(c.buf, X, memo=M)
    y_at, y_over = exact([track(rect(0, 240, 640, 240), 3, f2(4, 9))], region=(0, 240, 640, 240), others=CX)
    Z = c.add(prog2(track(rect(0, 0, 640, 100), 2, d2(4, heavy, 0, 0)), track(rect(0, 0, 640, 100), 2, d2(4, big, 0, 0))))
    CZ = cost(c.buf, Z, memo=M)
    R1, R2, RI = rect(0, 200, 300, 280), rect(340, 200, 300, 280), rect(0, 200, 640, 280)
    O = c.add(prog2(track(R1, 2, dnew(4, 0, 200, w0=150, w1=300)), fl=OWN))         # the out half (slot 2)
    i_at, i_over = exact([track(RI, BD_NONE, r2(4, TOP, K_NEW, 0, 200))], fl=OWN, region=(0, 200, 640, 280), others=CZ)
    j_at, j_over = exact([track(R2, 2, w2(4))], fl=OWN, region=(340, 200, 300, 280), others=CZ)   # meets I's area, not O's
    assert cost(c.buf, O, memo=M) < cost(c.buf, i_at, memo=M) == cost(c.buf, j_at, memo=M)   # the chain's largest: CAP − C_Z
    v1big = c.add(prog(*[track(TOPR, 2, drawrec(4, heavy, 0, 0))] * 4))             # C over the cap: a version-1 PLAY is never refused
    assert cost(c.buf, v1big, memo=M) > CAP
    v1s = c.add(prog(track(TOPR, 2, drawrec(4, big, 0, 0))))
    v2s_at, v2s_over = exact([track(rect(0, 240, 640, 240), 3, f2(4, 9))], region=(0, 240, 640, 240), others=cost(c.buf, v1s, memo=M))
    one = c.add(prog2(track(rect(0, 300, 100, 40), 3, f2(4, 9))))                   # a small version-2 program apart from TOPR
    bf_at, bf_over = exact([track(FULLR, 2, d2(4, big, 0, 0, pref0=pref(0, F_Y)))])  # bound-shaped: at a fire and a COMMIT (P0 = 0)
    lA = c.add(cell_list(alA, 1, [cellA] * 512))
    def wrap_parts(cc, m):                                                         # four tracks of 512 such cells and one of m
        lm = cc.add(cell_list(alA, 1, [cellA] * m)); ct = cc.add(cell_table([lA, lm]))
        return [track(FULLR, 0, gly(4, CELLS, ct, 0))] * 4 + [track(FULLR, 0, gly(4, CELLS, ct, 1))]
    def wrap_trial(m):
        tmp = Cache2(); tmp.buf = bytearray(c.buf)
        return pcost(tmp, prog2(*wrap_parts(tmp, m), reg=False), memo=M)
    lo_, hi_ = 1, 512                                                              # the fewest cells whose sum reaches 2^32
    assert wrap_trial(lo_) < 1 << 32 <= wrap_trial(hi_)
    while hi_ - lo_ > 1:
        mid_ = (lo_ + hi_) // 2
        lo_, hi_ = (mid_, hi_) if wrap_trial(mid_) < 1 << 32 else (lo_, mid_)
    wrap = c.add(prog2(*wrap_parts(c, hi_)))
    SA = cost(c.buf, wrap, memo=M)
    assert (1 << 32) <= SA < (1 << 32) + CAP and SA % (1 << 32) < CAP, SA          # A'1: the 64-bit sum refuses; a 32-bit one wraps under the cap
    scap = c.reserve(cap_total((200, 100), (200, 100)))                             # after every program: outside each first range
    st = [arm(c, size=256)]
    t = 2000
    for i, (what, at, over) in enumerate(built + [("`self`", *selfp)]):
        cap4 = scap if what == "`self`" else 0
        st += [step(tk(t), msg(play(0, P, at, 0x7800 + 2 * i, cap4))),             # `what` at exactly 8,000,000: taken, step 1
               step(tk(t + 10), msg(play(0, P, over, 0x7801 + 2 * i, cap4))),      # one unit over: 12, the first draws on (version 1: taken)
               step(tk(t + 20), msg(close(0xFF)))]
        t += 100
    st += [step(tk(t), msg(play(0, P, rt_over, 0x7840, P=(small,)))), step(tk(t + P), wake()),    # under the cap with the small record
           step(tk(t + P + 5), msg(retarget(0, (heavy,)))),                         # the heavy record: one over: 12, unchanged
           step(tk(t + 2 * P), wake()),                                             # its own step 3
           step(tk(t + 2 * P + 5), msg(close(0)), tk(t + 2 * P + 5), msg(play(0, P, rt_at, 0x7841, P=(small,)))),
           step(tk(t + 2 * P + 10), msg(retarget(0, (heavy,)))),                    # exactly the cap: restarted
           step(tk(t + 3 * P + 10), wake()), step(tk(t + 3 * P + 20), msg(close(0xFF)))]
    t += 400
    st += [step(tk(t), msg(play(0, P, X, 0x7850))),                                 # X draws (slot 0)
           step(tk(t + 5), msg(play(1, P, y_at, 0x7851))),                          # X + Y = 8,000,000: taken
           step(tk(t + 10), msg(play(1, P, y_over, 0x7852))),                       # a second instance one over: 12 (slot 1's own closed first)
           step(tk(t + 3 * P), wake()),                                             # X's last step: done
           step(tk(t + 3 * P + 10), msg(play(1, P, y_over, 0x7853))),               # a done one is not counted: taken
           step(tk(t + 3 * P + 20), msg(close(0xFF)))]
    t += 400
    st += [step(tk(t), msg(play(0, P, Z, 0x7860))),
           step(tk(t + 5), msg(play(2, P, O, 0x7861))),                             # the out half
           step(tk(t + 10), msg(play_after(3, P, i_over, 0x7862, 2))),              # waiting on O: Z + max(O, I) one over: 12
           step(tk(t + 15), msg(play_after(3, P, i_at, 0x7863, 2))),                # exactly the cap (the sum of all three is not): taken
           step(tk(t + 20), msg(play_after(1, P, j_over, 0x7864, 3))),              # a chain O ← I ← J as its largest: one over: 12
           step(tk(t + 25), msg(play_after(1, P, j_at, 0x7865, 3))),                # taken
           step(tk(t + 30), msg(close(0xFF)))]
    t += 400
    st += [step(tk(t), msg(play(0, P, v1big, 0x7870))),                             # a version-1 program over the cap: taken
           step(tk(t + 10), msg(play(1, P, one, 0x7871))),                          # it counts: the sum over: 12
           step(tk(t + 20), msg(close(0)), tk(t + 20), msg(play(0, P, v1s, 0x7872))),
           step(tk(t + 30), msg(play(1, P, v2s_at, 0x7873))),                       # version 1 + version 2 = 8,000,000: taken
           step(tk(t + 40), msg(play(1, P, v2s_over, 0x7874))),                     # one over: 12
           step(tk(t + 50), msg(close(0xFF))),
           step(tk(t + 60), msg(play(0, P, wrap, 0x7875)))]                         # A'1's cells: 64-bit, over: 12
    t += 200                                                                        # §7.12 "at a PLAY, a PLAY-AFTER, a RETARGET and a fire";
    st += [step(tk(t), page(True), msg(bind_list(0, NONE, 8, 0, 10, 1)),           # "a COMMIT ... judges its program's own C against the cap"
                msg(bind_set(0, ANY, UP, 0, 1, 0, P, bf_over, [(K_ARG, 0)])), inp(RING, UP)),   # a fire one over: 12
           step(tk(t + 10), msg(bind_set(0, ANY, UP, 0, 1, 0, P, bf_at, [(K_ARG, 0)])), inp(RING, UP)),   # exactly the cap: drew
           step(tk(t + 10), wake()),
           step(tk(t + 20), msg(commit(1, 0x7777, 0, 0, bf_over, (0,)))),          # a COMMIT one over: 12
           step(tk(t + 30), msg(commit(1, 0x7777, 0, 0, bf_at, (0,))))]            # exactly the cap: taken
    vec("v5-budget", st)

    for vec_ in v:
        vec_["contract"] = 2
        vec_["start"] = "zero"
        vec_["panel"] = True
        vec_["features"] = [FEATURES_C3, FEATURES_C4] + ([] if vec_["name"] in NO_BIT14 else V7_SETS)   # §8.10, §12.13: a C4 and a §12 build answer as C3
    return v

def vectors_v5_x2(kf):
    """Stage X2D's C3 inputs (`C3-decisions.md` W and Y; the X2D brief's item 8 and C-6): NEW files `v5-x2-*` only — the
    86 earlier files stay byte-identical. Each case is shaped so that the rule absent, or read the other way, answers
    differently; each step's comment names the §7 sentence and the other answer. The forms are `vectors_v5`'s: features
    [0xdff], "panel", contract 2, every engine message, input and wake after a `tick` op in its step."""
    v = []
    P = 34                                                        # §5.3's starting period
    def writes(c): return [msg(m) for m in c.messages()]
    def vec(name, steps): v.append({"name": name, "steps": steps})
    def arm(c, t=1000, fl=FULL5):
        assert len(c.buf) < 60 * 1024, f"{len(c.buf)} B: past a 64 KiB session's cache"
        return step(tk(t), {"lease": "acquire"}, flags(fl), page(True), msg(kf), *writes(c))
    def gp(c, *tr, **kw): return c.add(prog2(*tr, **kw))
    def bp(c, *tr, **kw): return c.add(prog2(*tr, bad=True, **kw))
    def owner(c): return c.add(prog2(track(rect(600, 440, 20, 20), 5, w2(8)), fl=OWN))   # an out half: 1,124 u, T 8, apart
    def tune(c, region, target, tracks=(), fl=OWN):
        """An OWN program of `tracks` and fillers inside `region` (l, t, w, h) whose §7.12 C is exactly `target`, T 8:
        n tracks of the region and one of w × q0, each backdrop `new` under a two-axis DRAW of `new` (1,024 + 11·A), then
        two level backdrops over a WAIT (1,024 + A) of w × q2 and k2 × 1 (EffectsSimTest's `heavy`, the same form)."""
        l, t0, w, h = region
        base = pcost(c, prog2(*tracks, fl=fl, reg=False)) if tracks else 0
        A = w * h
        unit = 1024 + 11 * A
        def big(hh): return track(rect(l, t0, w, hh), BD_NEW, dnew(8, l, t0, w0=1, w1=1))
        def lvl(ww, hh): return track(rect(l, t0, ww, hh), 2, w2(8))
        rest = target - base
        n = (rest - 3 * 1024 - 12 * w - 1) // unit
        assert 0 <= n <= 5 - len(tracks), (target, n)
        m = rest - n * unit - 3 * 1024
        q0 = min(h, (m - w - 1) // (11 * w))
        rem = m - 11 * w * q0
        q2, k2 = (rem - 1) // w, rem - (rem - 1) // w * w
        assert 1 <= q0 <= h and 1 <= q2 <= h and 1 <= k2 <= w, (q0, q2, k2)
        rec = prog2(*tracks, *([big(h)] * n), big(q0), lvl(w, q2), lvl(k2, 1), fl=fl)
        assert pcost(c, rec) == target, (pcost(c, rec), target)
        return c.add(rec)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-x2-budget — §7.12 "The cap ... bounds the sum over every instance that can draw after the message or fire: every
    # slot of this lens in state drawing once the operation's closes are done ... an instance *waits on* another when it is
    # a PLAY-AFTER whose `after` slot still holds that other's recorded triple. Each instance counts f(i) = max(C_i, Σ f(w)
    # over the instances w that wait on i), and the sum runs over the instances that wait on none ... instances waiting on
    # one instance draw together once it is done, so they add. (Should the records form a cycle — only a reused tag can
    # ... — it is cut before f is taken: for i = 0, 1, 2, 3 in order, if following *waits on* from slot i, with the cuts
    # made so far, comes back to i, slot i's own wait is dropped ...)" (ruled from both sides' answers, 2026-11-20); §7.3 "an OWN program being opened meets by its own meeting box in its
    # PLAY's or PLAY-AFTER's close pass"; §6.2 step 10's budget before step 11's 19; the terms "DRAW or REVEAL of a record:
    # 26·L + 4·A" (a DRAW scaled in H only stays there) and "GLYPHS RAIN: A + cols·trail·(cw·ch + 64 + G), with G = ... 0"
    # for an alphabet of only code 32. Every program here is T 8, so each stays drawing through its group's messages.
    c = Cache2()
    O = owner(c)
    X = c.add(prog(track(rect(290, 100, 60, 200), 2, fillseg(8, 4))))  # version 1, in G's gap: 1,024 + 2·12,000 = 25,024
    assert cost(c.buf, X) == 25_024
    right = track(rect(360, 0, 280, 480), BD_NEW, dnew(8, 360, 0, w0=1, w1=1))   # G's right side; its left side the fillers
    G_at, G_over = (tune(c, (0, 0, 280, 480), CAP + k, tracks=[right]) for k in (0, 1))   # a gap [280, 360) inside G's box
    W4 = tune(c, (0, 0, 320, 480), 4_000_000)                           # an in half over the left half
    X4, X4o = (tune(c, (320, 0, 320, 400), 4_000_000 + k) for k in (0, 1))   # an OWN PLAY apart from W4
    A4 = tune(c, (0, 0, 320, 240), 4_000_000)
    Z4 = tune(c, (320, 0, 320, 400), 4_000_000)                         # apart from A4, N4 and the owner
    N4, N4o = (tune(c, (0, 240, 320, 240), 4_000_000 + k) for k in (0, 1))
    A2 = tune(c, (0, 0, 320, 240), 2_000_000)
    H4 = tune(c, (320, 0, 320, 400), 4_000_000)
    N2, N2o = (tune(c, (0, 240, 320, 240), 2_000_000 + k) for k in (0, 1))
    Lb = c.add(prog2(track(rect(0, 300, 100, 50), 2, f2(3, 9))))       # a fire's bound program: 1,024 + 2·5,000 = 11,024
    CL = cost(c.buf, Lb)
    assert CL == 11_024
    Z19, Z12 = (tune(c, (320, 0, 320, 240), CAP + k - 4_000_000 - CL) for k in (0, 1))
    Z4b = tune(c, (0, 240, 600, 240), 4_000_000)                        # beside the owner (its x 600 is outside)
    W2b, W2bo = (tune(c, (320, 0, 320, 240), 2_000_000 + k) for k in (0, 1))
    img = c.add(image2(40, 30, pattern(40, 30, 7101)))
    hdraw = [track(rect(0, 0, 640, 240), 2, d2(8, img, 10, 10, h0=30, h1=60))]          # H scaled, the width not
    H_at, H_over = (tune(c, (0, 240, 640, 240), CAP + k, tracks=hdraw) for k in (0, 1))
    g6 = c.add(glyph(6, 10, pattern(6, 10, 7102)))
    f32 = c.add(font224([g6] * 224))
    al32 = c.add(alphabet([32]))
    r32 = c.add(rain_rec(10, 4, 8, 12, f32, al32, fill=2))
    rain32 = [track(rect(0, 0, 640, 240), 2, gly(8, RAIN, r32))]       # 153,600 + 40·(96 + 64) = 160,000 by the term
    R_at, R_over = (tune(c, (0, 240, 640, 240), CAP + k, tracks=rain32) for k in (0, 1))
    st = [arm(c)]
    t = 2000
    st += [step(tk(t), msg(play(0, P, X, 0x7A00))),                         # X draws in what will be G's gap
           step(tk(t + 5), msg(play(1, P, G_at, 0x7A01))),                 # G meets X by its own box: X closed (its body), G alone
                                                                           # at the cap: taken. Budget judged before that close: 12
           step(tk(t + 10), msg(close(0xFF))),
           step(tk(t + 20), msg(play(0, P, X, 0x7A02))),
           step(tk(t + 25), msg(play(1, P, G_over, 0x7A03))),              # G alone one over: 12, X left open
           step(tk(t + 30), msg(close(0xFF)))]
    t += 300
    for i, (x_, tag) in enumerate(((X4, 0x7A13), (X4o, 0x7A23), (X4o, 0x7A31))):
        b = 0x7A11 + 16 * i
        st += [step(tk(t), msg(play(0, P, O, b))),                          # O, an out half, in slot 0
               step(tk(t + 5), msg(play_after(1, P, W4, b + 1, 0))),       # W waits on O: records (0, O's tag, 0)
               step(tk(t + 10), msg(play(0, P, x_, tag))),                 # X replaces O: W waits on none and counts its own C —
                                                                           # 4,000,000 + X: X at 4,000,000 taken, one over 12; with O's
                                                                           # tag reused W waits on X (the larger): taken
               step(tk(t + 15), msg(close(0xFF)))]
        t += 100
    t += 200
    for i, n_ in enumerate((N4, N4o)):
        b = 0x7A41 + 16 * i
        st += [step(tk(t), msg(play(0, P, O, b))),                          # B in slot 0
               step(tk(t + 5), msg(play_after(1, P, A4, b + 1, 0))),       # A waits on B
               step(tk(t + 6), msg(play(2, P, Z4, b + 2))),                # f(B) = 4,000,000 with Z's: exactly the cap, taken
               step(tk(t + 10), msg(play_after(0, P, n_, b + 3, 1))),      # N replaces B: A waits on none, N waits on A — f(A) +
                                                                           # Z: N 4,000,000 taken, one over 12 (with A read as still
                                                                           # waiting on slot 0, A and N count nothing: taken)
               step(tk(t + 15), msg(close(0xFF)))]
        t += 100
    for i, n_ in enumerate((N4, N4o)):
        b = 0x7A61 + 16 * i
        st += [step(tk(t), msg(play(0, P, O, b))),
               step(tk(t + 5), msg(play_after(1, P, A4, b + 1, 0))),
               step(tk(t + 10), msg(play_after(0, P, n_, b, 1))),          # N with B's tag: slot 0 holds A's triple again, A waits
                                                                           # on N and N on A — a cycle, cut at slot 0 (N): the larger,
                                                                           # taken at the cap and one over (each member by its own
                                                                           # C, 4,000,000 + N: one over 12)
               step(tk(t + 15), msg(close(0xFF)))]
        t += 100
    for i, n_ in enumerate((N2, N2o)):
        b = 0x7A81 + 16 * i
        st += [step(tk(t), msg(play(0, P, O, b))),
               step(tk(t + 5), msg(play_after(1, P, A2, b + 1, 0))),       # A (2,000,000) waits on B
               step(tk(t + 6), msg(play_after(2, P, H4, b + 2, 1))),       # H (4,000,000) waits on A: f(B) = 4,000,000, taken
               step(tk(t + 10), msg(play_after(0, P, n_, b, 1))),          # the cycle A–N with H waiting on A (H neither a root nor a
                                                                           # member): cut at slot 0 (N), A waits on N, H on A — one
                                                                           # group by f, 4,000,000: N 2,000,000 and one over taken
                                                                           # (H and the members each by own C, 2,000,000 + H + N:
                                                                           # one over 12)
               step(tk(t + 15), msg(close(0xFF)))]
        t += 100
    st += [step(tk(t), page(True), msg(bind_list(0, NONE, 8, 0, 10, 1)),
                msg(bind_set(0, ANY, UP, 0, 1, 0, P, Lb)))]                 # an entry on slot 0, its program Lb
    for i, z_ in enumerate((Z19, Z12)):
        b = 0x7AA1 + 16 * i
        st += [step(tk(t + 5), msg(play(0, P, O, b))),                      # an owner in the entry's slot
               step(tk(t + 7), msg(play_after(1, P, A4, b + 1, 0))),       # W (4,000,000) waits on it
               step(tk(t + 9), msg(play(2, P, z_, b + 2))),                # Z apart from W and Lb
               step(tk(t + 11), inp(RING, UP)),                            # the close set closes the owner, so W waits on none:
                                                                           # W + Z + 11,024 at the cap passes the budget and step 11
                                                                           # refuses 19; one over: 12 (W folded under the local: 19)
               step(tk(t + 15), msg(close(0xFF)))]
        t += 100
    for i, w_ in enumerate((W2b, W2bo)):
        b = 0x7AC1 + 16 * i
        st += [step(tk(t), msg(play(3, P, Z4b, b))),                        # Z (4,000,000) beside them
               step(tk(t + 3), msg(play(0, P, O, b + 1))),                 # the out half
               step(tk(t + 6), msg(play_after(1, P, A2, b + 2, 0))),       # two waiters on it: 2,000,000 ...
               step(tk(t + 9), msg(play_after(2, P, w_, b + 3, 0))),       # ... and 2,000,000 add: with Z exactly the cap, taken; the
                                                                           # second one over: 12 (as the larger: taken)
               step(tk(t + 15), msg(close(0xFF)))]
        t += 100
    for i, (at, over) in enumerate(((H_at, H_over), (R_at, R_over))):
        b = 0x7AE1 + 16 * i
        st += [step(tk(t), msg(play(0, P, at, b))),                         # at the cap with 26·L + 4·A for the H-scaled DRAW, or
                                                                           # G = 0 for the rain of only code 32: taken (10·A + w·Ha,
                                                                           # or a G counted: 12)
               step(tk(t + 5), msg(close(0xFF))),
               step(tk(t + 10), msg(play(0, P, over, b + 1))),             # one over: 12
               step(tk(t + 15), msg(close(0xFF)))]
        t += 100
    vec("v5-x2-budget", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-x2-meet — §7.3 "Every meeting decision uses the box — a PLAY's and a PLAY-AFTER's close pass, a COMMIT's close
    # pass, close-on-meet's area test, and the fire's close set"; "two owning instances meet when their meeting boxes
    # intersect" — here two per-lens owners whose own rects meet on neither lens.
    c = Cache2()
    OAg = gp(c, track(rect(100, 80, 60, 40), 3, w2(8)), track(rect(300, 80, 60, 40), 4, w2(8)), fl=OWN)   # box [100, 360) × [80, 120)
    band = c.add(prog(track(rect(200, 90, 40, 20), 6, fillseg(3, 9))))      # in OAg's gap: meets its box, neither track
    P1 = gp(c, track((rect(100, 300, 40, 30), rect(180, 300, 40, 30)), 3, w2(8)), fl=OWN)   # box [100, 220)
    P2 = gp(c, track((rect(190, 300, 40, 30), rect(230, 300, 40, 30)), 4, w2(8)), fl=OWN)   # box [190, 270); apart on each lens
    st = [arm(c)]
    t = 2000
    st += [step(tk(t), page(True), msg(bind_list(0, NONE, 8, 0, 10, 1))),
           step(tk(t + 5), msg(play(0, P, OAg, 0x7B01))),
           step(tk(t + 10), msg(commit(3, 1, 0, 0, band))),                # the COMMIT's close pass meets OAg by its box: closed (its
                                                                           # outcome-1 body); by its tracks: left open
           step(tk(t + 10 + P), wake()),
           step(tk(t + 20 + P), msg(close(0xFF))),
           step(tk(t + 100), msg(play(0, P, P1, 0x7B02))),
           step(tk(t + 105), msg(play(1, P, P2, 0x7B03))),                 # the boxes meet: P1 closed on both lenses (by each lens's
                                                                           # own rects: P1 left open)
           step(tk(t + 105 + P), wake()),
           step(tk(t + 115 + P), msg(close(0xFF)))]
    vec("v5-x2-meet", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-x2-stagger — §7.4 "Layer new ... through the level ramp `make_lut(lvl(t))` with lvl(t) eased from lvl0 to lvl1 as
    # DRAW's — at the segment's local step t over its steps; under stagger, ease 2 (whose table holds n' entries) reads E
    # at min(t, n'), E[n'] = 4096 standing for every later step". A level ramp 2 → 15 under stagger 3 of 8, at ease 0, 1
    # and 2, a wake at every step: the panel shows each step's level (read over n' = 5 for ease 0 and 1: other panels).
    c = Cache2()
    stab = c.add(easing([600, 1500, 2600, 3500, 4096]))                      # n 5 = 8 − 3
    sg = [gp(c, track(rect(40 + 300 * (k % 2), 40 + 220 * (k // 2), 240, 160), 2,
                      pc(8, K_NEW, grid=(4, 3), model=RANDOM, stagger=3, dx=-60, dy=30, f=(4096, 0), lvl=(2, 15), seed=21 + k, **kw)), fl=OWN)
          for k, kw in enumerate(({}, dict(ease=EASE_OUT), dict(ease=TABLE, table=stab)))]
    st = [arm(c)]
    t = 2000
    for i, p_ in enumerate(sg):
        st += [step(tk(t), msg(play(i, P, p_, 0x7C01 + i)))] + [step(tk(t + k * P), wake()) for k in range(1, 8)]
        st += [step(tk(t + 7 * P + 10), msg(close(0xFF)))]
        t += 400
    vec("v5-x2-stagger", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-x2-effects — §7.9 "Nothing of C3 is taken with flag bit 6 clear: a version-2 record is 5 wherever it is walked (a
    # PLAY, RETARGET, fire, COMMIT or SET)"; "A disarm closes nothing". The RETARGET, the fire and the COMMIT with EFFECTS
    # clear (each taken were EFFECTS not read there), then the same three after EFFECTS is armed again: taken.
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 7201)))
    Rv = gp(c, track(rect(0, 400, 300, 40), 2, d2(4, pic, 10, 405, dx=200)))           # version 2, retargetable
    Fv = gp(c, track(rect(0, 300, 300, 40), 3, d2(3, pic, 10, 305, dx=100)))           # version 2, an entry's
    Cv = gp(c, track(rect(320, 300, 300, 40), 4, f2(3, 9)))                            # version 2, a COMMIT's
    NE = DRAW2 | ENGINE | BIND | ZWRITE                                                 # 0x3c: EFFECTS clear
    st = [arm(c)]
    t = 2000
    st += [step(tk(t), page(True), msg(bind_list(0, NONE, 8, 0, 10, 1)), msg(bind_set(0, ANY, UP, 0, 1, 1, P, Fv))),
           step(tk(t + 5), msg(play(0, P, Rv, 0x7D01))),
           step(flags(NE)),                                                # EFFECTS cleared: the instance draws on
           step(tk(t + 10), msg(retarget(0))),                             # its walk: version 2 without EFFECTS, 5 (taken: unread)
           step(tk(t + 15), inp(RING, UP)),                                # the fire's walk: 5
           step(tk(t + 20), msg(commit(2, 0x7D10, 0, 0, Cv))),             # the COMMIT's walk: 5
           step(tk(t + 25), wake()),
           step(flags(FULL5)),
           step(tk(t + 30), msg(retarget(0))),                             # EFFECTS armed again: restarted
           step(tk(t + 35), inp(RING, UP)),                                # drew
           step(tk(t + 40), msg(commit(2, 0x7D11, 0, 0, Cv))),             # taken
           step(tk(t + 40 + P), wake()),
           step(tk(t + 50 + P), msg(close(0xFF)))]
    vec("v5-x2-effects", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-x2-order — §7.2 rules no earlier vector answers differently without: "Every eased level of DRAW, PIECES, SHRINK
    # and GLYPHS is 0..15 ... (12)" (SHRINK's); "On a track that is not per-lens no rule reads xR or dxR: for every verb of a
    # version-2 record they are ignored" (each verb with an R side, the radial PIECES among them: per-lens readings draw
    # other pictures on RIGHT or refuse 12 or 5); pref 17 substituted into aux1; "a pref that writes a parameter into such a
    # field ... is 5 at a PLAY, PLAY-AFTER, RETARGET ... whose parameter there is not 0"; "a PIECES kind 0 or SHRINK segment
    # in a program without OWN is 5 at ... a PLAY-AFTER" (before "the program carries OWN", 12); "its ease is
    # non-decreasing ... checked at the walk on every non-WAIT segment of the track (5), before the one-non-WAIT-segment
    # shape (12)"; "it moves pixels unless it is PIECES with f1 = 0 ... SHRINK with both axes unscaled" (still forms under a
    # later track: taken); §7.5 "Both window rules are decided in the walk at the record ... never at a SET".
    c = Cache2()
    pic = c.add(image2(40, 30, pattern(40, 30, 7301)))
    strip = c.add(image2(60, 20, pattern(60, 20, 7302)))
    fall = c.add(easing([1500, 1200, 3000, 4096]))                           # E falls 1500 → 1200
    gA = c.add(glyph(6, 10, pattern(6, 10, 7303)))
    fA = c.add(font224([gA] * 224))
    alA = c.add(alphabet([65, 66, 67]))
    ctab = c.add(cell_table([c.add(cell_list(alA, 1, [cell(0, 0, 8, 12, fA, 65, 66, 3), cell(20, 0, 8, 12, fA, 67, 65, 5)]))]))
    rain2 = c.add(rain_rec(6, 3, 8, 12, fA, alA, reveal=2, fill=4))
    O = owner(c)
    sh_bad = gp(c, track(rect(100, 100, 200, 100), BD_NONE, sh(4, h=(100, 40), lvl=(15, 16))), fl=OWN)   # SHRINK's level 16: 12
    sh_ok = gp(c, track(rect(100, 100, 200, 100), BD_NONE, sh(4, h=(100, 40), lvl=(15, 15))), fl=OWN)
    rside = [
        gp(c, track(rect(20, 20, 200, 60), 2, d2(4, pic, 30, 30, dx=60, xR=150, dxR=-40))),                    # DRAW
        gp(c, track(rect(240, 20, 200, 60), 3, r2(4, LEFT, K_RECORD, 250, 30, src=pic, xR=380, dxR=7))),        # REVEAL
        gp(c, track(rect(460, 20, 160, 60), 4, pc(4, K_NEW, dx=20, dxR=-30, dy=5, xR=9)), fl=OWN),             # PIECES uniform
        gp(c, track(rect(20, 100, 160, 80), 2, pc(4, K_NEW, grid=(4, 2), model=RADIAL, x=100, y=140, xR=60, dxR=12,
                                                    f=(0, 2048))), fl=OWN),                                    # PIECES radial (12)
        gp(c, track(rect(200, 100, 160, 80), BD_NONE, pc(4, K_OLD, dxR=9, vacate=3)),
           track(rect(250, 120, 40, 20), 6, f2(4, 9)), fl=OWN),                                                # still: dxR (12)
        gp(c, track(rect(380, 100, 200, 80), 1, gly(4, CELLS, ctab, 0, x=4, xR=40, dx=10, dxR=-20, seed=5))),  # CELLS
        gp(c, track(rect(20, 200, 200, 80), BD_NONE, gly(4, RAIN, rain2, xR=15, dxR=7, seed=6)), fl=OWN),      # rain in place (12)
        gp(c, track(rect(240, 200, 160, 80), BD_NONE, sh(4, h=(80, 30), xR=11, dxR=-5)), fl=OWN)]              # SHRINK (5)
    p17 = gp(c, track(rect(20, 300, 200, 40), 2, d2(4, strip, 30, 305, pref0=pref(0, F_AUX1))))   # aux1 = P0: the window's height
    pa_own = gp(c, track(rect(300, 300, 100, 40), 2, f2(4, 3, pref0=pref(0, F_W1))), fl=OWN)    # P0 into FILL's w1 (unused)
    rt_f = gp(c, track(rect(420, 300, 100, 40), 2, f2(4, 3, pref0=pref(0, F_W1))))
    npa = bp(c, track(rect(100, 380, 200, 60), BD_NONE, pc(4, K_OLD, dx=20, vacate=3)))         # in place, no OWN
    f2s = bp(c, track(rect(320, 380, 200, 60), BD_NONE, pc(4, K_OLD, dx=20, vacate=3),
                      pc(4, K_OLD, dx=20, ease=TABLE, table=fall, vacate=3)), fl=OWN)          # the second segment's ease falls
    still_f = gp(c, track(rect(100, 100, 200, 100), BD_NONE, pc(4, K_OLD, dx=40, f=(0, 0), vacate=2)),
                 track(rect(150, 120, 60, 30), 6, f2(4, 9)), fl=OWN)                            # PIECES with f1 = 0 is still
    still_s = gp(c, track(rect(100, 100, 200, 100), BD_NONE, sh(4)), track(rect(150, 120, 60, 30), 6, f2(4, 9)), fl=OWN)   # SHRINK unscaled
    wpast = bp(c, track(rect(20, 300, 200, 40), 2, d2(4, strip, 30, 305, aux0=15, aux1=10)))    # rows 15..24 of 20: past it
    wzero = bp(c, track(rect(20, 300, 200, 40), 2, d2(4, strip, 30, 305, aux0=3, aux1=0)))      # aux1 0 with aux0 3
    st = [arm(c)]
    t = 2000
    st += [step(tk(t), msg(play(0, P, sh_bad, 0x7E01))),                   # 12
           step(tk(t + 5), msg(play(0, P, sh_ok, 0x7E02))),                # taken
           step(tk(t + 5 + 3 * P), wake()),
           step(tk(t + 15 + 3 * P), msg(close(0xFF)))]
    t += 300
    for i, p_ in enumerate(rside):
        st += [step(tk(t), msg(play(1, P, p_, 0x7E10 + i)))] + [step(tk(t + k * P), wake()) for k in (1, 3)]
        st += [step(tk(t + 3 * P + 10), msg(close(0xFF)))]
        t += 200
    st += [step(tk(t), msg(play(0, P, p17, 0x7E20, P=(5,)))),              # the window's rows 0..4 (aux1 left 0: the whole record)
           step(tk(t + 3 * P), wake()),
           step(tk(t + 3 * P + 10), msg(close(0xFF)))]
    t += 200
    st += [step(tk(t), msg(play(0, P, O, 0x7E30))),
           step(tk(t + 5), msg(play_after(1, P, pa_own, 0x7E31, 0, P=(3,)))),   # a parameter into an unused field: 5
           step(tk(t + 10), msg(play_after(1, P, pa_own, 0x7E32, 0, P=(0,)))),  # its parameter 0: taken
           step(tk(t + 15), msg(play_after(2, P, npa, 0x7E33, 0))),        # in place without OWN: 5 (the OWN test's 12 comes later)
           step(tk(t + 20), msg(close(0xFF))),
           step(tk(t + 25), msg(play(2, P, rt_f, 0x7E34, P=(0,)))),
           step(tk(t + 30), msg(retarget(2, (3,)))),                       # a RETARGET's parameter into the unused field: 5, unchanged
           step(tk(t + 35), msg(retarget(2, (0,)))),                       # 0: restarted
           step(tk(t + 40), msg(close(0xFF))),
           step(tk(t + 45), msg(play(0, P, f2s, 0x7E35))),                 # the second segment's falling ease: 5 (the shape's 12 later)
           step(tk(t + 50), msg(play(0, P, still_f, 0x7E36))),             # a later track over PIECES with f1 = 0: taken (moving: 12)
           step(tk(t + 50 + 3 * P), wake()),
           step(tk(t + 60 + 3 * P), msg(play(0, P, still_s, 0x7E37))),     # over SHRINK unscaled: taken (moving: 12)
           step(tk(t + 60 + 6 * P), wake()),
           step(tk(t + 70 + 6 * P), msg(close(0xFF)))]
    t += 600
    st += [step(tk(t), page(True), msg(bind_list(1, NONE, 8, 0, 10, 2)),
                msg(bind_set(2, ANY, UP, 1, 1, 3, P, wpast))),             # a window past its record: taken at the SET
           step(tk(t + 5), inp(RING, UP)),                                 # the fire's walk: 5
           step(tk(t + 10), msg(bind_set(2, ANY, UP, 1, 1, 3, P, wzero))), # aux1 0 with aux0 3: taken at the SET
           step(tk(t + 15), inp(RING, UP))]                                # 5
    vec("v5-x2-order", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-x2-cells — §7.6 "Read range: the program, the cell table and the list aux0 selects — no other list of the table is
    # followed or read — ... every font from which the walk reads a glyph entry ... — a font named only through codes 0
    # and 32 is not read and not in the range ... A cache write that meets it closes the instance (§5.6)"; §5.6's range
    # `[lowest, highest)`. The list aux0 does not select and a font named only through codes 0 and 32 lie below every
    # byte the instance reads: a write over each leaves it drawing to its step T (in the range: closed, outcome 1); a
    # write over the font it reads closes it.
    c = Cache2()
    g2 = c.add(glyph(6, 10, pattern(6, 10, 7401)))
    F2 = c.add(font224([g2] * 224))                                          # named by a cell only through codes 0 and 32
    al1 = c.add(alphabet([66]))
    l1_b = cell_list(al1, 1, [cell(0, 0, 8, 12, F2, 66, 66, 2)])
    l1 = c.add(l1_b)                                                         # the list aux0 does not select
    g1 = c.add(glyph(6, 10, pattern(6, 10, 7402)))
    F1_b = font224([g1] * 224)
    F1 = c.add(F1_b)
    al = c.add(alphabet([32]))
    l0 = c.add(cell_list(al, 1, [cell(0, 0, 8, 12, F1, 65, 66, 3), cell(12, 0, 8, 12, F2, 0, 32, 4)]))
    ct = c.add(cell_table([l0, l1]))
    cp = gp(c, track(rect(100, 100, 120, 40), 1, gly(6, CELLS, ct, 0, x=4, y=4, seed=9)))
    F2_b = font224([g2] * 224)
    st = [arm(c)]
    t = 2000
    st += [step(tk(t), msg(play(0, P, cp, 0x7F01))),
           step(tk(t + 5), msg(cache_write2((l1, l1_b)))),                  # the other list: not read, the instance draws on
           step(tk(t + 10), msg(cache_write2((F2, F2_b)))),                 # the font of codes 0 and 32: not read, draws on
           *[step(tk(t + k * P), wake()) for k in range(1, 6)],            # to its step T: outcome 0
           step(tk(t + 6 * P), msg(close(0xFF))),
           step(tk(t + 300), msg(play(0, P, cp, 0x7F02))),
           step(tk(t + 305), msg(cache_write2((F1, F1_b)))),                # the font it reads: closed (outcome 1)
           step(tk(t + 305 + P), wake())]
    vec("v5-x2-cells", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-x2-ring — §7.8 "a plain LIST clears it; the empty table (§6.3) clears it": a ring list wraps; after a release point
    # the first mode 27 empties the table (§6.3: count 0); a fire on the list it names is the edge (c' = 1 is not below a
    # count of 0). Read with RING kept, the fire takes c' modulo a count of 0. (This row tells the readings apart by a
    # fault on the other side only.)
    c = Cache2()
    rp = gp(c, track(rect(100, 100, 200, 40), 2, f2(3, 7)))
    st = [arm(c)]
    t = 2000
    st += [step(tk(t), page(True), msg(bind_ring(0, NONE, 4, 0, 10, 1)), msg(bind_set(0, ANY, UP, 0, 1, 0, P, rp)))]
    st += [step(tk(t + 10 * k), inp(RING, UP)) for k in range(1, 5)]       # cursor 1, 2, 3, then 0: wrapped (field 18)
    st += [step(tk(t + 50), {"lease": "release"}),                          # a release point: the table empty, RING with it
           step(stock()),
           step(tk(t + 60), {"lease": "acquire"}, flags(FULL5), page(True), msg(kf), *writes(c)),
           step(tk(t + 70), msg(bind_set(0, ANY, UP, 0, 1, 0, P, rp))),    # the first mode 27: the table emptied (list 0's count 0)
           step(tk(t + 75), inp(RING, UP))]                                # the edge
    vec("v5-x2-ring", st)

    # ---------------------------------------------------------------------------------------------------------------
    # v5-x2-retarget — §7.5 "RETARGET's restart path clamps W to 1..2048 and restarts it from the width the track last
    # drew — the source's own width when it drew unscaled, as C2's H from the source's height". A DRAW drawn unscaled
    # (w0 = w1 = 0 by its parameters), then a RETARGET to w0 5, w1 20: W eases from the record's 40 to 20 (from w0's 5: other
    # panels). The form whose RETARGET also changes the record (src by a parameter) is not here: a segment holds two prefs,
    # and the unscaled-to-scaled change needs both for w0 and w1.
    c = Cache2()
    rec = c.add(image2(40, 20, pattern(40, 20, 7501)))
    rw = gp(c, track(rect(100, 100, 300, 60), 2, d2(6, rec, 110, 110, dx=120, pref0=pref(0, F_W0), pref1=pref(1, F_W1))))
    st = [arm(c)]
    t = 2000
    st += [step(tk(t), msg(play(0, P, rw, 0x7F11, P=(0, 0)))),             # unscaled
           step(tk(t + P), wake()), step(tk(t + 2 * P), wake()),
           step(tk(t + 2 * P + 5), msg(retarget(0, (5, 20))))] + \
          [step(tk(t + 2 * P + 5 + k * P), wake()) for k in range(1, 6)] + \
          [step(tk(t + 8 * P + 20), msg(close(0xFF)))]
    vec("v5-x2-retarget", st)

    for vec_ in v:
        vec_["contract"] = 2
        vec_["start"] = "zero"
        vec_["panel"] = True
        vec_["features"] = [FEATURES_C3, FEATURES_C4] + V7_SETS        # §8.10, §12.13: a C4 and a §12 build answer as C3
    return v

def vectors_v5_x3(kf):
    """Stage X3D's hand-made C3 input (`C3-decisions.md` AP (2); the X3D brief's item 2): one NEW file, `v5-x3-hint` — the
    94 earlier files stay byte-identical (the shipped programs, `v5-ship-*`, come from the Kotlin `ShipVectors`). §7.3
    Steps, as built (the second review pass, 2026-11-20): "a present whose copy left an owned rect out leaves the panel's
    stale mark set, so while any instance owns, every later present's copy is whole whatever its hint says". v5-own's
    hinted steps hint exactly the rows they change, so a whole and a hinted present gave the same P there; here each
    hint misses the rows its fill changed, so the two readings give different panels while the owner is open, and the
    same once it is closed. The forms are `vectors_v5`'s."""
    v = []
    P = 34                                                        # §5.3's starting period
    c = Cache2()
    hold = c.add(prog2(track(rect(360, 80, 160, 100), 5, w2(3)), fl=OWN))   # T 3, no LAND: done and owning, level 5 held in rows 80–179
    st = [step(tk(1000), {"lease": "acquire"}, flags(FULL5), page(True), msg(kf), *[msg(m) for m in c.messages()])]
    t = 2000
    st += [step(tk(t), msg(play(0, P, hold, 0x7301))),                     # 1  owns its rect; this present draws step 1
           step(tk(t + P), wake()),                                         # 2  step 2
           step(tk(t + 2 * P), wake()),                                     # 3  step 3 = T: done and owning; its present marks the panel stale
           step(tk(t + 2 * P + 10), msg(batch(fill(rect(0, 200, 640, 10), 3), hint(200, 209)))),   # 4  whole in either reading (the last step's mark); its copy leaves the owned rect out
           step(tk(t + 2 * P + 20), msg(batch(fill(rect(0, 300, 640, 10), 7), hint(400, 409)))),   # 5  the hint misses rows 300–309: whole while an instance owns (as built), so they reach the lens (honoured: they would not)
           step(tk(t + 2 * P + 30), msg(batch(fill(rect(0, 320, 640, 10), 9), hint(420, 429)))),   # 6  every later present: whole again (honoured: rows 320–329 off the lens too)
           step(tk(t + 2 * P + 40), msg(close(0))),                         # 7  the owner closed (a done owner: no notify); its present copies the shadow whole
           step(tk(t + 2 * P + 50), msg(batch(fill(rect(0, 340, 640, 10), 11), hint(440, 449))))]  # 8  nothing owns: the hint is honoured (C2's rule) — rows 340–349 stay off the lens
    v.append({"name": "v5-x3-hint", "steps": st})
    for vec_ in v:
        vec_["contract"] = 2
        vec_["start"] = "zero"
        vec_["panel"] = True
        vec_["features"] = [FEATURES_C3, FEATURES_C4] + V7_SETS        # §8.10, §12.13: a C4 and a §12 build answer as C3
    return v

def vectors_v5_fzs(kf):
    """Stage FZS's hand-made C3 input (decisions D168 A; the reader's `C4-FZR.md` A): one NEW file, `v5-fzs-held-lapse` —
    every earlier file stays byte-identical. §7.3 "The held present": "the copy hook's direct path copies the shadow into
    the framebuffer except inside the job's rects", and the held copy does not read the lease. The differential fuzz's
    files 11059, 20172 and 25140 reduced: a version-2 OWN program done without LAND, the lease's 90,000 ticks passed with
    no message noticing it, then a top-level mode 3 (a v1 frame reads no lease) over the owned rect and around it: the
    panel is the new shadow outside the rect and the old picture inside; the hook's stock path (§5.3, R1.20) ends the done
    owner, so the next frame's copy is whole. The forms are `vectors_v5_x3`'s."""
    v = []
    P = 34                                                        # §5.3's starting period
    c = Cache2()
    hold = c.add(prog2(track(rect(360, 80, 160, 100), 5, w2(3)), fl=OWN))   # T 3, no LAND: done and owning, level 5 held in rows 80–179
    st = [step(tk(1000), {"lease": "acquire"}, flags(FULL5), page(True), msg(kf), *[msg(m) for m in c.messages()])]
    t, lapsed = 2000, 1000 + 90000                                # the lease acquired at 1000 lapses at 91,000
    st += [step(tk(t), msg(play(0, P, hold, 0x7401))),                     # 1  owns its rect; this present draws step 1
           step(tk(t + P), wake()),                                         # 2  step 2
           step(tk(t + 2 * P), wake()),                                     # 3  step 3 = T: done and owning (no LAND)
           step(tk(lapsed + 100), msg(delta(340, 60, 200, 140, 1, pattern(200, 140, 741)))),   # 4  lapsed, nothing noticed it: the new shadow outside the owned rect, the old picture inside; the stock path ends the owner
           step(tk(lapsed + 200), msg(delta(0, 0, 8, 2, 2, pattern(8, 2, 742))))]              # 5  no owner: the copy is whole
    v.append({"name": "v5-fzs-held-lapse", "steps": st})
    for vec_ in v:
        vec_["contract"] = 2
        vec_["start"] = "zero"
        vec_["panel"] = True
        vec_["features"] = [FEATURES_C3, FEATURES_C4] + V7_SETS        # §8.10, §12.13: a C4 and a §12 build answer as C3
    return v

# ---- C3 DW-3: the wheel (the app switcher bound on the glasses as list 2; the DW spec §2.1–§2.5, §7.2) ----------------
WHEEL_GEO = {"panel": [200, 154, 240, 176], "d": 8, "bandTop": 198, "bandBot": 286, "hN": 20, "yA": 158, "yB": 306}
"""The wheel at rest at layout height 480, Depth 8 — read off the shell's own down program in the committed
`v5-ship-list1-select-level-depth-480` (step 0): the panel (x, y, w, h), the neighbour rows' disparity d, the centre band
[bandTop, bandBot) with its rules, the neighbour form's height hN and the neighbour rows' tops yA (above), yB (below)."""
WHEEL_SWAP_CENTRE = 4          # the DW spec §2.1 (decisions BK (3)): a swapping centre form scaled to the neighbour form's level
WHEEL_RULE_LEVEL = 3           # the rules' level (the switcher's inner rules)

def jround(x):
    """Java's `Math.round` of a double: the nearest integer, a tie toward +∞ (⌊x + ½⌋ at these magnitudes)."""
    import math
    return math.floor(x + 0.5)

def wheel_tables(t):
    """The drum's two ease tables over t steps (the DW spec §2.1): n1 the first step 1..t−1 whose ease-out reaches 2048
    (else t − 1); E1 the ease-out's first n1 values rescaled to end at 4096, E2 its last t − n1 rescaled from 0."""
    eo = [0] + [4096 - (4096 * (t - j) * (t - j)) // (t * t) for j in range(1, t + 1)]     # §5.4's ease-out E[j]
    n1 = next(j for j in range(1, t) if eo[j] >= 2048 or j == t - 1)
    e1 = [jround(4096.0 * eo[i + 1] / eo[n1]) for i in range(n1)]
    e2 = [jround(4096.0 * (eo[n1 + i + 1] - eo[n1]) / (4096 - eo[n1])) for i in range(t - n1)]
    return e1, e2

def wheel_prog(g, cell4, rule4, stp, t, tables):
    """One notch's program (the DW spec §2.2, track by track): stp +1 down (event 4), −1 up (event 5, the mirror); seven
    per-lens tracks over t steps, the swapping centre and neighbour on the tables (off4, values) E1 then E2. Every DRAW
    of a cell takes its record from a kind-1 parameter (P0 the row leaving, P1 the centre leaving, P2 the row arriving
    in the centre, P3 the row entering) through a constant source window (the centre form's rows 0..hC−1 or the
    neighbour form's hC..hC+hN−1); x per lens is left / right: the panel's plane at p.x ∓ d, the screen plane at p.x."""
    px, py, pw, ph = g["panel"]
    d, top, bot, hN, yA, yB = g["d"], g["bandTop"], g["bandBot"], g["hN"], g["yA"], g["yB"]
    hC = bot - top - 2
    y0, y1 = py + 2, py + ph - 2                                   # inside the outer rules
    area = (rect(px - d, y0, pw + d, y1 - y0), rect(px, y0, pw + d, y1 - y0))
    xl, xr = px - d, px + d
    down = stp > 0
    TR = 0x10                                                      # DRAW opt bit 4: a source 0 not drawn
    def src(i): return pref(i, F_SRC)
    cTop = top + 2
    toY, fromY = (yA, yB) if down else (yB, yA)
    tr = []
    # W: the row leaving, squashed into the outer rule and faded to 0 (anchors 0 / 2); the level-0 backdrop paints the area
    tr.append(track(area, 0, d2(t, cell4, xl, yA, dy=y0 - yA, lvl=(15, 0), opt=TR, xR=xr, ease=EASE_OUT, pref0=src(0),
                                h0=hN, h1=1, anchor=0, aux0=hC, aux1=hN) if down else
                    d2(t, cell4, xl, yB, dy=(y1 - hN) - yB, lvl=(15, 0), opt=TR, xR=xr, ease=EASE_OUT, pref0=src(0),
                       h0=hN, h1=1, anchor=2, aux0=hC, aux1=hN)))
    # Z: the row entering, grown out of the other outer rule from level 0
    tr.append(track(area, BD_NONE, d2(t, cell4, xl, y1 - hN, dy=yB - (y1 - hN), lvl=(0, 15), opt=TR, xR=xr, ease=EASE_OUT,
                                      pref0=src(3), h0=1, h1=hN, anchor=2, aux0=hC, aux1=hN) if down else
                    d2(t, cell4, xl, y0, dy=yA - y0, lvl=(0, 15), opt=TR, xR=xr, ease=EASE_OUT, pref0=src(3),
                       h0=1, h1=hN, anchor=0, aux0=hC, aux1=hN)))
    (e1o, e1), (e2o, e2) = tables
    n1, n2 = len(e1), len(e2)
    eo = [0] + [4096 - (4096 * (t - j) * (t - j)) // (t * t) for j in range(1, t + 1)]
    f = eo[n1] / 4096.0
    dx1 = jround(d * f)
    cC = cTop + hC // 2                                            # the centres at the swap, as one ease-out over t puts them
    mX = jround(cC + (toY + hN // 2 - cC) * f)
    mY = jround(fromY + hN // 2 + (cC - (fromY + hN // 2)) * f)
    # X: the centre flattens (anchor 1) and dims to the neighbour form's level, back in depth; at the swap its neighbour form
    tr.append(track(area, BD_NONE,
                    d2(n1, cell4, px, cTop, dx=-dx1, dy=(mX - hC // 2) - cTop, lvl=(15, WHEEL_SWAP_CENTRE), opt=TR, xR=px,
                       dxR=dx1, ease=TABLE, table=e1o, pref0=src(1), h0=hC, h1=hC // 2, anchor=1, aux0=0, aux1=hC),
                    d2(n2, cell4, px - dx1, mX - hN // 2, dx=-(d - dx1), dy=toY - (mX - hN // 2), lvl=(15, 15), opt=TR,
                       xR=px + dx1, dxR=d - dx1, ease=TABLE, table=e2o, pref0=src(1), aux0=hC, aux1=hN)))
    # Y: the neighbour rises to the centre; at the swap its centre form grows (anchor 1), comes forward and brightens
    tr.append(track(area, BD_NONE,
                    d2(n1, cell4, xl, fromY, dx=dx1, dy=(mY - hN // 2) - fromY, lvl=(15, 15), opt=TR, xR=xr, dxR=-dx1,
                       ease=TABLE, table=e1o, pref0=src(2), aux0=hC, aux1=hN),
                    d2(n2, cell4, xl + dx1, mY - hC // 2, dx=d - dx1, dy=cTop - (mY - hC // 2), lvl=(WHEEL_SWAP_CENTRE, 15),
                       opt=TR, xR=xr - dx1, dxR=-(d - dx1), ease=TABLE, table=e2o, pref0=src(2), h0=hC // 2, h1=hC, anchor=1,
                       aux0=0, aux1=hC)))
    if down:   # A: the top inner rule leaves into the outer rule, clipped out of the area at step t; B rises; C comes up
        tr += [track(area, BD_NONE, d2(t, rule4, px, top, dx=-d, dy=(y0 - 2) - top, lvl=(15, 0), opt=TR, xR=px, dxR=d, ease=EASE_OUT)),
               track(area, BD_NONE, d2(t, rule4, xl, bot, dx=d, dy=top - bot, opt=TR, xR=xr, dxR=-d, ease=EASE_OUT)),
               track(area, BD_NONE, d2(t, rule4, xl, y1, dy=bot - y1, lvl=(0, 15), opt=TR, xR=xr, ease=EASE_OUT))]
    else:      # A': the bottom inner rule leaves into the bottom edge; B' sinks; C' comes down from the outer rule (from y0 − 2)
        tr += [track(area, BD_NONE, d2(t, rule4, xl, bot, dy=y1 - bot, lvl=(15, 0), opt=TR, xR=xr, ease=EASE_OUT)),
               track(area, BD_NONE, d2(t, rule4, px, top, dx=-d, dy=bot - top, opt=TR, xR=px, dxR=d, ease=EASE_OUT)),
               track(area, BD_NONE, d2(t, rule4, xl, y0 - 2, dx=d, dy=top - (y0 - 2), lvl=(0, 15), opt=TR, xR=xr, dxR=-d, ease=EASE_OUT))]
    return prog2(*tr)

def wheel_cell(i, w, hC, hN):
    """Item i's cell (w × (hC + hN)): its centre form over its neighbour form, each a bar whose width and level name it."""
    px = [0] * (w * (hC + hN))
    def bar(x0, y0, bw, bh, lvl):
        for y in range(y0, y0 + bh): px[y * w + x0:y * w + x0 + bw] = [lvl] * bw
    bar(16, 20, 60 + 16 * i, 40, 15 - i % 8)
    bar(24, hC + 4, 30 + 10 * i, 12, 4 + i % 3)
    return px

def vectors_v5_dw(kf):
    """C3 stage DW-3's hand-made input (decisions DQ (7); the DW spec §7.2): one NEW file, `v5-dw-fire` — the earlier
    files stay byte-identical (the wheel's shipped acts, `v5-ship-wheel-*`, come from the Kotlin `ShipVectors`). SETs of
    both wheel programs on LIST-RING lists of count 9 and 3: fires mid-list and at both wraps, a burst of three closing
    each other, the COMMIT of each report's parameters (END in the shadow), a report-only tap at both ends, a tap refused
    17 after an uncommitted notch, a LEFT-only input then SETTLE. The programs are `wheel_prog`'s, written from the DW
    spec's tracks; the vector's "wheel" key names each one's `Wheel.program` parameters, and `Version2MotionTest` pins
    that the product's builder called with them gives these bytes (a difference is a finding, never an edit). S as RIGHT
    counts it; cursors and parameters as §7.8 computes them, for the COMMITs' addresses only."""
    v = []
    P, T = 16, 19                                    # the DW spec §2.5 (modeled): 16 ticks, 19 steps at 480
    g = WHEEL_GEO
    hC, hN, w = g["bandBot"] - g["bandTop"] - 2, g["hN"], g["panel"][2]
    c, s = Cache2(), Seq()
    rule4 = c.add(image2(w, 2, [WHEEL_RULE_LEVEL] * (2 * w)))
    cells = [c.add(image2(w, hC + hN, wheel_cell(i, w, hC, hN))) for i in range(9)]
    items9 = cells
    items3 = [cells[4], cells[7], cells[1]]
    itab9 = c.add(b"".join(u16(o) for o in items9))
    itab3 = c.add(b"".join(u16(o) for o in items3))
    e1, e2 = wheel_tables(T)
    e1o, e2o = c.add(easing(e1)), c.add(easing(e2))
    down4 = c.add(wheel_prog(g, cells[0], rule4, 1, T, ((e1o, e1), (e2o, e2))))
    up4 = c.add(wheel_prog(g, cells[0], rule4, -1, T, ((e1o, e1), (e2o, e2))))
    rec_len = lambda o4: next(len(d) for a, d in c.entries if a == o4)
    wheel = {"geo": g, "programs": [
        {"at4": at4, "step": stp, "t": T, "cell4": cells[0], "cellBytes": rec_len(cells[0]), "rule4": rule4,
         "ruleBytes": rec_len(rule4), "tables": [e1o, e2o], "none": False} for at4, stp in ((down4, 1), (up4, -1))]}
    ARGS = {1: (-2, -1, 0, 1), -1: (2, 1, 0, -1)}    # the DW spec §2.2: every parameter kind 1
    def params(items, cur, stp):
        """§7.8 on a ring list: v = cursor + step, c' = v mod n, Pi = the item at (v + arg) mod n."""
        vv = cur + stp
        return vv % len(items), tuple(items[(vv + a) % len(items)] for a in ARGS[stp])
    def sets(lst, slot):
        return [msg(bind_set(6, ANY, UP, lst, 1, slot, P, down4, [(K_ITEM, a) for a in ARGS[1]])),
                msg(bind_set(7, ANY, DOWN, lst, -1, slot, P, up4, [(K_ITEM, a) for a in ARGS[-1]])),
                msg(bind_set(0, RING, TAP, lst, 0, slot, P, NONE))]          # the report-only tap (`Taps · report`, §6.3)
    def run(t_, ev, wakes=(T // 2, T - 1), only=None):
        """A matched event at t_ (S + 1 on the lenses it reaches), the wake that draws step 1, then wakes at those steps."""
        if only is None: s.fire()
        return ([step(tk(t_), inp(RING, ev, only=only)), step(tk(t_), wake())]
                + [step(tk(t_ + k * P), wake()) for k in wakes])
    st = [step(tk(1000), {"lease": "acquire"}, flags(FULL5), page(True), msg(kf), *[msg(m) for m in c.messages()])]
    # list 2 in slot 0, count 9, a ring from cursor 0 shifted to 4; its two scroll entries and the tap (the shell's order:
    # LIST-RING, then the SETs)
    st += [step(tk(1010), msg(bind_ring(2, itab9, 9, 4, 0, 1)), *sets(2, 0))]
    cur = 4
    # fires mid-list, each answered by the COMMIT of its report's parameters: after T (END over the held last step), and
    # while it draws (adopted: it runs on to T)
    cur, p = params(items9, cur, 1)                                        # at 4: v 5, c' 5 — items 3..6
    st += run(2000, UP) + [step(tk(2000 + T * P + 20), msg(commit(0, s.n, 2, cur, down4, p)))]
    cur, p = params(items9, cur, -1)                                       # at 5: v 4, c' 4 — items 6, 5, 4, 3
    st += run(2600, DOWN, wakes=(4,)) + [step(tk(2600 + 5 * P), msg(commit(0, s.n, 2, cur, up4, p))),
                                         step(tk(2600 + (T - 1) * P), wake())]
    # both wraps: the cursor moved to the last row by a riding LIST-RING's shift, then down past it and back up past row 0
    st += [step(tk(3200), msg(bind_ring(2, itab9, 9, 4, 0, 1)))]            # 4 + 4 = 8
    cur = 8
    cur, p = params(items9, cur, 1)                                        # at 8: v 9, c' 0 — items 7, 8, 0, 1; field 18
    st += run(3300, UP) + [step(tk(3300 + T * P + 20), msg(commit(0, s.n, 2, cur, down4, p)))]
    cur, p = params(items9, cur, -1)                                       # at 0: v −1, c' 8 — items 1, 0, 8, 7; field 18
    st += run(3900, DOWN) + [step(tk(3900 + T * P + 20), msg(commit(0, s.n, 2, cur, up4, p)))]
    # a burst of three closing each other (each fire's close set holds the slot's instance), the last answered
    st += run(4500, DOWN, wakes=())                                        # at 8: c' 7
    st += run(4500 + 2 * P, DOWN, wakes=())                                # c' 6: closes the first at step 2
    cur, p = params(items9, 6, -1)                                         # c' 5: closes the second at step 2 — items 7, 6, 5, 4
    st += run(4500 + 4 * P, DOWN) + [step(tk(4500 + 4 * P + T * P + 20), msg(commit(0, s.n, 2, cur, up4, p)))]
    # count 3: a fresh LIST-RING (a new mark, the item table of three) — (5 − 5) mod 3 = 0
    st += [step(tk(5200), msg(bind_ring(2, itab3, 3, -5, 0, 2)))]
    cur = 0
    st += run(5300, TAP, wakes=())                                         # a report-only tap at row 0: no draw, no parameters
    cur, p = params(items3, cur, -1)                                       # at 0: v −1, c' 2 — items3 1, 0, 2, 1; field 18
    st += run(5400, DOWN) + [step(tk(5400 + T * P + 20), msg(commit(0, s.n, 2, cur, up4, p)))]
    st += run(6000, TAP, wakes=())                                         # a report-only tap at the last row (2)
    cur, p = params(items3, cur, 1)                                        # at 2: v 3, c' 0 — items3 1, 2, 0, 1; field 18
    st += run(6100, UP) + [step(tk(6100 + T * P + 20), msg(commit(0, s.n, 2, cur, down4, p)))]
    # a tap refused 17 after an uncommitted notch: the slot holds a done local; the DISCARD ends it, then the tap reports
    cur, p = params(items3, cur, 1)                                        # at 0: v 1, c' 1 — no answer
    st += run(6700, UP)
    st += run(6700 + T * P + 20, TAP, wakes=())                            # refused 17: nothing drawn, the list as it is
    st += [step(tk(7400), msg(discard(0, (s.n + 1 - PAST) & 0xFFFF, 2, cur)))]   # the local stopped, the cursor := 1
    st += run(7500, TAP, wakes=())                                         # report-only again at row 1
    # a LEFT-only input (a dropped answer, §6.4): LEFT one ahead; the idle SETTLE from RIGHT's S + 1 ends it and realigns
    r_next = (s.n + 1) & 0xFFFF
    st += run(7600, UP, only="L")                                          # LEFT alone: its S one ahead, its c' 2; RIGHT: no 115
    st += [step(tk(7600 + T * P + 20), msg(settle(0, r_next, 2, cur, 0)))]   # LEFT's local (at T, held) stopped; both cursors := 1
    v.append({"name": "v5-dw-fire", "steps": st, "contract": 2, "start": "zero", "panel": True, "features": [FEATURES_C3, FEATURES_C4] + V7_SETS,
              "wheel": wheel})
    return v

DM_GEO = {"lens": [16, 146, 608, 64], "rowH": 32, "cx": 16, "rowW": 596, "listD": 8, "bandD": 4, "kA": 3, "kB": 3,
          "rows": 8, "margin": 4}
"""Main's list at layout height 352 with his eight rows (a ring list at stage 5, pitch −rowH), read off the product's own
staging (`MainLocalCheck.MainRig(BoxFace, 352)`, Matrix at stage 5): the band (x, y, w, h), the row height, the content's x
and the rows' width (content less the rail), the list's and the band's disparities, the rows above and below the band a
whole-list pan draws, the count, and the ring's margin (rows above + 1). `Version2MotionTest` checks them against the
staging."""
DM_LVL_BACK = 8                # `MainPan.LVL_BACK`: the leaving band form's level at the swap (Depth's band, K1-1)

def dm_matrix_prog(g, strip4, band4, rain4, step, T, swap):
    """Main's Matrix pan (the DM-2 spec §1.5; decisions DR (b), DW 5): five per-lens tracks, version 2, no OWN — T0 the
    rows' and band's whole area W at level 0, waiting T (the backdrop T3 needs); T1 and T2 Depth's rows above and below
    the band (the strip at y ← P0 and y ← P3, one pitch over T, ease 1); T3 a reveal-0 rain over W, backdrop none, its
    seed h0 ← P1 (the entering row's band form, kind 1: both lenses compute it from the cursor) and no tag mixed in (C3
    DM-2aF, decisions EV 1: a local fire's tag is each lens's own S, §6.4); T4 Depth's band — the leaving form (src ← P2) at the band's plane to the list's
    and level 15 → 8 over the swap's steps, then the entering one (src ← P1) from the list's plane to the band's and 8 → 15."""
    lx, ly, lw, lh = g["lens"]
    rh, cx, rw, dL, dB, kA, kB = g["rowH"], g["cx"], g["rowW"], g["listD"], g["bandD"], g["kA"], g["kB"]
    shift, bandW = dL - dB, rw + abs(dL - dB)
    W = (rect(cx - dL, ly - kA * rh, rw, (kA + kB) * rh + lh), rect(cx + dL, ly - kA * rh, rw, (kA + kB) * rh + lh))
    A = (rect(cx - dL, ly - kA * rh, rw, kA * rh), rect(cx + dL, ly - kA * rh, rw, kA * rh))
    B = (rect(cx - dL, ly + lh, rw, kB * rh), rect(cx + dL, ly + lh, rw, kB * rh))
    N = (rect(cx - max(dL, dB), ly, bandW, lh), rect(cx + min(dL, dB), ly, bandW, lh))
    rows = lambda pr: d2(T, strip4, cx - dL, 0, dy=-step * rh, xR=cx + dL, ease=EASE_OUT, pref0=pref(pr, F_Y))
    return prog2(
        track(W, 0, w2(T)),
        track(A, 0, rows(0)),
        track(B, 0, rows(3)),
        track(W, BD_NONE, gly(T, RAIN, rain4, pref0=pref(1, F_H0))),
        track(N, 0, d2(swap, band4, cx - dB, ly, dx=-shift, xR=cx + dB, dxR=shift, lvl=(15, DM_LVL_BACK), ease=EASE_OUT,
                       pref0=pref(2, F_SRC)),
                    d2(T - swap, band4, cx - dL, ly, dx=shift, xR=cx + dL, dxR=-shift, lvl=(DM_LVL_BACK, 15), ease=EASE_OUT,
                       pref0=pref(1, F_SRC))))

def vectors_v5_dm(kf):
    """C3 stage DM-2a's hand-made input (decisions DW 6, 7; the DM spec §5's vector): one NEW file, `v5-dm-rain-fire` —
    every earlier file stays byte-identical (Main's Matrix ship act, `v5-ship-ring-matrix-352`, comes from the Kotlin
    `ShipVectors`). Main's own Matrix pans at 352 on its ring list of eight (pitch −rowH, P 29, T 10 — the staging's fast-path
    fit, modeled): a reveal-0 rain inside a WAIT-only level track over moving DRAW tracks, fired and COMMITted — mid-list
    after T (the last step drawn: it lights nothing), while it draws (adopted), both wraps, a burst of two closing each
    other — then a SET of the same pan naming a reveal-1 rain record, accepted (a SET walks no named record) and refused
    5 at the fire (an in-place track outside OWN), and the real pan SET again and fired. The strip, band forms and glyphs
    are the vector's own pixels at the staging's sizes; the "matrix" key names the parameters, and `Version2MotionTest`
    pins that the product's builder called with them gives these program and rain bytes (a difference is a finding,
    never an edit). S as RIGHT counts it; cursors and parameters as §7.8 computes them on a ring, for the COMMITs only."""
    v = []
    g = DM_GEO
    P, T, swap = 29, 10, 4                           # the staging's period and steps at 352 (FIT, modeled) and `ListStaging.swapOf(10)`
    lx, ly, lw, lh = g["lens"]
    rh, rw, n, mg = g["rowH"], g["rowW"], g["rows"], g["margin"]
    c, s = Cache2(), Seq()
    # the strip: the eight rows with the ring's margins (4 + 8 + 4 rows), each a level with a mark that moves along x
    # arbitrary test pixels, not §7.8's staging guarantee: a margin row is not the other end's row, so cursor 0 by a step and by the wrap end in two pictures
    sh_ = (n + 2 * mg) * rh
    strip_px = []
    for y in range(sh_):
        r, iy = y // rh, y % rh
        row = [0] * rw if iy >= rh - 6 else [2 + r % 12] * rw
        if iy < rh - 6:
            for x in range(20 + 30 * r, 60 + 30 * r): row[x] = 15
        strip_px += row
    strip4 = c.add(image2(rw, sh_, strip_px))
    def band_form(i):
        px = []
        for y in range(lh):
            row = [4 + i] * rw
            if 16 <= y < 48:
                for x in range(30 * i, 30 * i + 100): row[x] = 15
            px += row
        return image2(rw, lh, px)
    items = [c.add(band_form(i)) for i in range(n)]
    itab = c.add(b"".join(u16(o) for o in items))
    codes = b"0123456789ABCDEF"
    gs = [c.add(glyph(11, 27, pattern(11, 27, 900 + i))) for i in range(len(codes))]
    ent = [gs[0]] * 224
    for i, ch in enumerate(codes): ent[ch - 32] = gs[i]
    font4 = c.add(font224(ent))
    alpha4 = c.add(alphabet(list(codes)))
    cols = -(-rw // 24)                              # ⌈rowW / cw⌉
    spread = -(-((g["kA"] + g["kB"]) * rh + lh) // 27)   # ⌈the rain's height / ch⌉
    rain4 = c.add(rain_rec(cols, 6, 24, 27, font4, alpha4, head=15, tail=3, reveal=0, fill=0, spread=spread, flicker=2))
    rain1 = c.add(rain_rec(cols, 6, 24, 27, font4, alpha4, head=15, tail=3, reveal=1, fill=0, spread=spread, flicker=2))
    down4 = c.add(dm_matrix_prog(g, strip4, items[0], rain4, 1, T, swap))
    up4 = c.add(dm_matrix_prog(g, strip4, items[0], rain4, -1, T, swap))
    rev4 = c.add(dm_matrix_prog(g, strip4, items[0], rain1, 1, T, swap))
    def rules(stp):                                  # P0, P3 kind 2 (y = v × pitch + arg), P1 the entering row's form, P2 the leaving one's
        return [(K_PITCH, ly + (stp - mg) * rh), (K_ITEM, 0), (K_ITEM, -stp), (K_PITCH, ly + lh + (stp - 1 - mg) * rh)]
    rec_len = lambda o4: next(len(d) for a, d in c.entries if a == o4)
    matrix = {"height": 352, "geo": g, "period": P,
              "strip": [strip4, rw, sh_, rec_len(strip4)], "band": [items[0], rw, lh, rec_len(items[0])], "items": items,
              "rain4": rain4, "font4": font4, "alpha4": alpha4,
              "programs": [{"at4": at4, "step": stp, "t": T, "rain4": r4, "rules": [list(x) for x in rules(stp)]}
                           for at4, stp, r4 in ((down4, 1, rain4), (up4, -1, rain4), (rev4, 1, rain1))]}
    def params(cur, stp):
        """§7.8 on a ring list: v = cursor + step, c' = v mod n; kind 1 the item at (v + arg) mod n, kind 2 v × pitch + arg."""
        vv = cur + stp
        return vv % n, tuple(items[(vv + a) % n] if k == K_ITEM else vv * -rh + a for k, a in rules(stp))
    def sets(down=down4):
        return [msg(bind_set(0, ANY, UP, 0, 1, 0, P, down, rules(1))),
                msg(bind_set(1, ANY, DOWN, 0, -1, 0, P, up4, rules(-1))),
                msg(bind_set(2, RING, TAP, 0, 0, 0, P, NONE))]          # the report-only tap (`Taps · report`)
    def run(t_, ev, wakes=(T // 2, T - 1, T)):
        """A matched event at t_ (S + 1 on both lenses), the wake that draws step 1, then wakes at those steps."""
        s.fire()
        return ([step(tk(t_), inp(RING, ev)), step(tk(t_), wake())]
                + [step(tk(t_ + k * P), wake()) for k in wakes])
    st = [step(tk(1000), {"lease": "acquire"}, flags(FULL5), page(True), msg(kf), *[msg(m) for m in c.messages()])]
    # Main's list in slot 0: LIST-RING of eight at pitch −rowH from cursor 0, then its SETs (the shell's order)
    st += [step(tk(1010), msg(bind_ring(0, itab, n, 0, -rh, 1)), *sets())]
    cur = 0
    # mid-list: a notch down answered after T (the last step drawn and held: the rain gone, END), one up answered while
    # it draws (adopted: it runs on to T)
    cur, p = params(cur, 1)                                                # at 0: v 1, c' 1
    st += run(2000, UP) + [step(tk(2000 + T * P + 20), msg(commit(0, s.n, 0, cur, down4, p)))]
    cur, p = params(cur, -1)                                               # at 1: v 0, c' 0
    st += run(2600, DOWN, wakes=(4,)) + [step(tk(2600 + 5 * P), msg(commit(0, s.n, 0, cur, up4, p))),
                                         step(tk(2600 + (T - 1) * P), wake()), step(tk(2600 + T * P), wake())]
    # both wraps: up past row 0 to the last row (v −1), then down past it back to row 0 (v 8)
    cur, p = params(cur, -1)                                               # at 0: v −1, c' 7; field 18
    st += run(3300, DOWN) + [step(tk(3300 + T * P + 20), msg(commit(0, s.n, 0, cur, up4, p)))]
    cur, p = params(cur, 1)                                                # at 7: v 8, c' 0; field 18
    st += run(3900, UP) + [step(tk(3900 + T * P + 20), msg(commit(0, s.n, 0, cur, down4, p)))]
    # a burst of two: the second closes the first at step 2, and is answered
    st += run(4500, UP, wakes=(1,))                                        # at 0: c' 1
    cur, p = params(1, 1)                                                  # c' 2
    st += run(4500 + 2 * P, UP) + [step(tk(4500 + 2 * P + T * P + 20), msg(commit(0, s.n, 0, cur, down4, p)))]
    # the same pan naming a reveal-1 rain record: the SET is accepted (it walks no named record); the fire is 5 (§7.2: an
    # in-place track outside OWN) and the cursor stays; the real pan SET again, then fired and answered
    st += [step(tk(5200), msg(bind_set(0, ANY, UP, 0, 1, 0, P, rev4, rules(1))))]
    st += run(5300, UP, wakes=(1,))                                        # at 2: S + 1, refused 5, nothing drawn
    st += [step(tk(5400), msg(bind_set(0, ANY, UP, 0, 1, 0, P, down4, rules(1))))]
    cur, p = params(cur, 1)                                                # at 2: v 3, c' 3
    st += run(5500, UP) + [step(tk(5500 + T * P + 20), msg(commit(0, s.n, 0, cur, down4, p)))]
    v.append({"name": "v5-dm-rain-fire", "steps": st, "contract": 2, "start": "zero", "panel": True, "features": [FEATURES_C3, FEATURES_C4] + V7_SETS,
              "matrix": matrix})
    return v

DM_SCRAMBLE_SEED = 0x5343      # the product's `ScrollEffects.SCRAMBLE_SEED`: a constant of ours (decisions EP 7); the vector pins the bytes

def dm_scramble_prog(g, strip4, band4, above4, below4, band_new4, band_old4, step, T):
    """Main's Scramble pan (the DM spec §1.4; the DM-2 spec §1): seven per-lens tracks, version 2, no OWN — T1 and T2 the
    rows above and below the band at level 0 (the strip at y ← P0 and y ← P3, one pitch in ONE step, then held); T3 the
    band at level 0 (the entering form, src ← P1, at the band's plane, one step); T4 and T5 the rows' cells (backdrop
    none, inside T1 and T2: aux0 ← P2, the cursor before the move by kind 3, and y ← P0 / P3) over T; T6 and T7 the band's
    new-role then old-role cells (aux0 ← P2) over T — every cell track seeded with DM_SCRAMBLE_SEED alone, no tag mixed
    in (C3 DM-2bF: opt bit 7 clear, as every program a bound list fires)."""
    lx, ly, lw, lh = g["lens"]
    rh, cx, rw, dL, dB, kA, kB = g["rowH"], g["cx"], g["rowW"], g["listD"], g["bandD"], g["kA"], g["kB"]
    bandW = rw + abs(dL - dB)
    A = (rect(cx - dL, ly - kA * rh, rw, kA * rh), rect(cx + dL, ly - kA * rh, rw, kA * rh))
    B = (rect(cx - dL, ly + lh, rw, kB * rh), rect(cx + dL, ly + lh, rw, kB * rh))
    N = (rect(cx - max(dL, dB), ly, bandW, lh), rect(cx + min(dL, dB), ly, bandW, lh))
    rows = lambda pr: d2(1, strip4, cx - dL, 0, dy=-step * rh, xR=cx + dL, pref0=pref(pr, F_Y))
    rcells = lambda tb4, pr: gly(T, CELLS, tb4, x=cx - dL, xR=cx + dL, seed=DM_SCRAMBLE_SEED,
                                 pref0=pref(2, F_AUX0), pref1=pref(pr, F_Y))
    bcells = lambda tb4: gly(T, CELLS, tb4, x=cx - dB, y=ly, xR=cx + dB, seed=DM_SCRAMBLE_SEED, pref0=pref(2, F_AUX0))
    return prog2(
        track(A, 0, rows(0)),
        track(B, 0, rows(3)),
        track(N, 0, d2(1, band4, cx - dB, ly, xR=cx + dB, pref0=pref(1, F_SRC))),
        track(A, BD_NONE, rcells(above4, 0)),
        track(B, BD_NONE, rcells(below4, 3)),
        track(N, BD_NONE, bcells(band_new4)),
        track(N, BD_NONE, bcells(band_old4)))

def vectors_v5_dm2b(kf):
    """C3 stage DM-2b's hand-made input (decisions EP 4; the standing pattern of DQ (7); the DM-2 spec §1's vector): one
    NEW file, `v5-dm-cells-fire` — every earlier file stays byte-identical (Main's Scramble ship act,
    `v5-ship-ring-scramble-352`, comes from the Kotlin `ShipVectors`). Main's own Scramble pans at 352 on its ring list of
    eight (pitch −rowH; P and T the staging's fast-path fit, modeled): CELLS whose list is chosen by kind 3 (the cursor
    before the move) and placed by kind 2 at −rowH, old = code / new = 32 cells and old = new = 32 masks over level-0
    record tracks, every cell settled on 32 at T — so END at a COMMIT is the record tracks' — fired and COMMITted: mid-list
    after T, one cursor whose down pan names three 512-cell lists (over the cap: refused 12 at the fire, nothing drawn,
    the cursor kept) and the up pan at that cursor drawn (adopted while it draws), both wraps. The strip, band forms,
    glyphs and cells are the vector's own at the staging's sizes; the "scramble" key names the parameters, and
    `Version2MotionTest` pins that the product's builder called with them gives these programs (a difference is a finding,
    never an edit). S as RIGHT counts it; cursors and parameters as §7.8 computes them on a ring, for the COMMITs only."""
    v = []
    g = DM_GEO
    P, T = 29, 10                                    # the staging's period and steps at 352 (FIT, modeled; `Version2MotionTest` pins them)
    noise = max(1, T // 3)                           # the product's N = max(1, ⌊T / 3⌋)
    lx, ly, lw, lh = g["lens"]
    rh, rw, n, mg, kA, kB = g["rowH"], g["rowW"], g["rows"], g["margin"], g["kA"], g["kB"]
    c, s = Cache2(), Seq()
    sh_ = (n + 2 * mg) * rh                          # the strip: as v5-dm-rain-fire's (4 + 8 + 4 rows), a level and a mark a row
    strip_px = []
    for y in range(sh_):
        r, iy = y // rh, y % rh
        row = [0] * rw if iy >= rh - 6 else [2 + r % 12] * rw
        if iy < rh - 6:
            for x in range(20 + 30 * r, 60 + 30 * r): row[x] = 15
        strip_px += row
    strip4 = c.add(image2(rw, sh_, strip_px))
    def band_form(i):
        px = []
        for y in range(lh):
            row = [4 + i] * rw
            if 16 <= y < 48:
                for x in range(30 * i, 30 * i + 100): row[x] = 15
            px += row
        return image2(rw, lh, px)
    items = [c.add(band_form(i)) for i in range(n)]
    itab = c.add(b"".join(u16(o) for o in items))
    codes = b"0123456789ABCDEF"
    grecs = [glyph(14, 27, pattern(14, 27, 1300 + i)) for i in range(len(codes))]
    gs = [c.add(r) for r in grecs]
    ent = [gs[0]] * 224
    for i, ch in enumerate(codes): ent[ch - 32] = gs[i]
    font4 = c.add(font224(ent))
    alpha4 = c.add(alphabet(list(codes)))
    code = lambda r, j: codes[(3 * (r % n) + j) % len(codes)]          # row r's three letters
    def row_cells(srow, d):
        """Strip row srow's three letters: masks (old = new = 32) at its final place, then old = code / new = 32 at its start."""
        r = srow - mg
        xs = [20 + 30 * (r % n) + 13 * j for j in range(3)]
        return ([cell(x, (srow - d) * rh + 2, 14, 27, font4, 32, 32, 0) for x in xs],
                [cell(x, srow * rh + 2, 14, 27, font4, code(r, j), 32, 0, 15) for j, x in enumerate(xs)])
    def window_list(srows, d):
        masks, olds = [], []
        for sr in srows:
            m_, o_ = row_cells(sr, d); masks += m_; olds += o_
        return c.add(cell_list(alpha4, noise, masks + olds))
    def big_list(i0):
        """512 cells over the area (the cap's cursor): each counts its box, 16 × the longest alphabet RLE and 10 × its glyph."""
        return c.add(cell_list(alpha4, noise, [cell(4 + 15 * (k % 38), 2 + 3 * (k // 38), 14, 27, font4, codes[(k + i0) % 16], 32, 0)
                                               for k in range(512)]))
    BIG = 1                                          # the cursor whose down pan is over the cap
    tables = {}
    for d in (1, -1):
        above = [big_list(0) if (d == 1 and cur == BIG) else
                 window_list(range(cur + mg - kA - (1 if d < 0 else 0), cur + mg - kA - (1 if d < 0 else 0) + kA + 1), d) for cur in range(n)]
        below = [big_list(5) if (d == 1 and cur == BIG) else
                 window_list(range(cur + mg + (1 if d > 0 else 0), cur + mg + (1 if d > 0 else 0) + kB + 1), d) for cur in range(n)]
        tables[d] = (c.add(cell_table(above)), c.add(cell_table(below)))
    def band_list(r, old):
        xs = [10 + 30 * r + 13 * j for j in range(3)]
        return c.add(cell_list(alpha4, noise, [cell(x, 16, 14, 27, font4, code(r, j) if old else 32, 32, 0) for j, x in enumerate(xs)]))
    band_old4 = c.add(cell_table([band_list(r, True) for r in range(n)]))
    band_new = {d: c.add(cell_table([big_list(9) if (d == 1 and cur == BIG) else band_list((cur + d) % n, False) for cur in range(n)]))
                for d in (1, -1)}
    # the cap's cursor, a lower bound of C from §7.12's CELLS term alone (three lists of 512): past the cap
    lg = max(len(r) - 2 for r in grecs)
    assert 3 * 512 * (64 + 10 * 14 * 27 + 16 * lg) > CAP, "the cap's cursor is not over the cap"
    progs = {d: c.add(dm_scramble_prog(g, strip4, items[0], tables[d][0], tables[d][1], band_new[d], band_old4, d, T)) for d in (1, -1)}
    def rules(stp):                                  # P0, P3 kind 2 (Depth's), P1 the entering row's form, P2 the cursor before the move
        return [(K_PITCH, ly + (stp - mg) * rh), (K_ITEM, 0), (K_CUR, 0), (K_PITCH, ly + lh + (stp - 1 - mg) * rh)]
    rec_len = lambda o4: next(len(dd) for a, dd in c.entries if a == o4)
    scramble = {"height": 352, "geo": g, "period": P, "noise": noise,
                "strip": [strip4, rw, sh_, rec_len(strip4)], "band": [items[0], rw, lh, rec_len(items[0])], "items": items,
                "font4": font4, "alpha4": alpha4, "bandOld4": band_old4, "big": BIG,
                "programs": [{"at4": progs[stp], "step": stp, "t": T, "above4": tables[stp][0], "below4": tables[stp][1],
                              "bandNew4": band_new[stp], "rules": [list(x) for x in rules(stp)]} for stp in (1, -1)]}
    def params(cur, stp):
        """§7.8 on a ring list: v = cursor + step, c' = v mod n; kind 1 the item at (v + arg) mod n, kind 2 v × pitch +
        arg, kind 3 the cursor before the move + arg."""
        vv = cur + stp
        return vv % n, tuple(items[(vv + a) % n] if k == K_ITEM else (cur + a) if k == K_CUR else vv * -rh + a for k, a in rules(stp))
    def run(t_, ev, wakes=(T // 2, T - 1, T)):
        """A matched event at t_ (S + 1 on both lenses), the wake that draws step 1, then wakes at those steps."""
        s.fire()
        return ([step(tk(t_), inp(RING, ev)), step(tk(t_), wake())]
                + [step(tk(t_ + k * P), wake()) for k in wakes])
    st = [step(tk(1000), {"lease": "acquire"}, flags(FULL5), page(True), msg(kf), *[msg(m) for m in c.messages()])]
    # Main's list in slot 0: LIST-RING of eight at pitch −rowH from cursor 0, then its SETs (the shell's order)
    st += [step(tk(1010), msg(bind_ring(0, itab, n, 0, -rh, 1)),
                msg(bind_set(0, ANY, UP, 0, 1, 0, P, progs[1], rules(1))),
                msg(bind_set(1, ANY, DOWN, 0, -1, 0, P, progs[-1], rules(-1))),
                msg(bind_set(2, RING, TAP, 0, 0, 0, P, NONE)))]                 # the report-only tap (`Taps · report`)
    cur = 0
    cur, p = params(cur, 1)                                                # at 0: index 0, v 1, c' 1 — answered after T
    st += run(2000, UP) + [step(tk(2000 + T * P + 20), msg(commit(0, s.n, 0, cur, progs[1], p)))]
    st += run(2700, UP, wakes=(1,))                                        # at 1: the down pan's index 1 names three lists of 512 — refused 12, nothing drawn, the cursor kept
    cur, p = params(cur, -1)                                               # at 1: the up pan's index 1 — drawn, answered while it draws (adopted)
    st += run(3000, DOWN, wakes=(4,)) + [step(tk(3000 + 5 * P), msg(commit(0, s.n, 0, cur, progs[-1], p))),
                                         step(tk(3000 + (T - 1) * P), wake()), step(tk(3000 + T * P), wake())]
    cur, p = params(cur, -1)                                               # at 0: index 0, v −1, c' 7; field 18
    st += run(3700, DOWN) + [step(tk(3700 + T * P + 20), msg(commit(0, s.n, 0, cur, progs[-1], p)))]
    cur, p = params(cur, 1)                                                # at 7: index 7, v 8, c' 0; field 18
    st += run(4400, UP) + [step(tk(4400 + T * P + 20), msg(commit(0, s.n, 0, cur, progs[1], p)))]
    v.append({"name": "v5-dm-cells-fire", "steps": st, "contract": 2, "start": "zero", "panel": True, "features": [FEATURES_C3, FEATURES_C4] + V7_SETS,
              "scramble": scramble})
    return v

TXB_AREA = (0, 352, 640, 128)                    # the probe's area: rows 352..479, full width (TX spec §1.2)
TXB_NAMES = ("B0", "B1", "B1a", "B2", "B3", "B4")

def txb_layout(faces, glyph_seq):
    """`TxBench.cells` in Python: the cells of the probe from glyphs in paint order (face, code, level), taken in turn,
    each at its own size, set like text across the area (a line one tallest glyph high) until the next glyph would not
    fit below the last line, or 512 — one layer (C3 TXBF): no two boxes meet. faces[f] maps a code to its (w, h, levels).
    (Both of the vector's faces have cells, so `TxBench.cells`' dropping of a face with none never applies here.)"""
    ax, ay, aw, ah = TXB_AREA
    pitch = max(faces[f][code][1] for f, code, _ in glyph_seq)
    out, x, y = [], ax, ay
    while len(out) < 512:
        for f, code, lvl in glyph_seq:
            if len(out) == 512: break
            w, h, _ = faces[f][code]
            if x + w > ax + aw: x, y = ax, y + pitch
            if y + h > ay + ah: return out              # the area is full: one layer
            out.append((x, y, f, code, lvl)); x += w
    return out

def txb_picture(faces, cells):
    """`TxBench.picture`: the cells' ink as drawn lit (a source level v at a level-L cell is ⌊v·L/15⌋, 0 never drawn)."""
    ax, ay, aw, ah = TXB_AREA
    px = [0] * (aw * ah)
    for x, y, f, code, lvl in cells:
        w, h, lv = faces[f][code]
        for yy in range(h):
            for xx in range(w):
                v = lv[yy * w + xx]
                qx, qy = x + xx - ax, y + yy - ay
                if v and 0 <= qx < aw and 0 <= qy < ah: px[qy * aw + qx] = v * lvl // 15
    return px

def vectors_v5_txb(kf):
    """C3 stage TXB's hand-made input (the TX spec §1.2; DM-W's form): one NEW file, `v5-txb-bench` — every earlier file
    stays byte-identical. The probe `txbench`'s six programs, laid as `TxBench.lay` lays them in two phases from one
    offset (phase A: per face its glyph copies and 224-entry table, the alphabet {32}, the three cell lists — the cells
    (one layer over the area) fill none, the same with fill 0, one cell of code 32 — their table, B0–B3; phase B, written over phase A once B3 has
    played: the cells' ink as one v2 image, B4), each version 2 with one track over rows
    352..479 at backdrop level 0 (§5.5 refuses a lone `none`), T 8, lvl0 = lvl1 = 0: B0 the one cell, B1 the cells one
    area's height down, B1a one up, B2 in place, B3 with fill 0, B4 the image DRAWn at the area's corner. Each PLAYed
    once in slot 2 at P 128 (the probe plays each five times; one is the shape), woken over its T steps, the next after
    the last step. The faces and cells are the vector's own (two faces, twelve glyphs); the "txb" key names them, and
    `TxBenchTest` pins that the product's builder called with them gives these bytes (a difference is a finding, never
    an edit). The area holds level 0 before the first PLAY (the keyframe's ink stops at row 352), as the probe requires;
    `kf` is not sent."""
    v = []
    T, P = 8, 128
    sizes = [(9, 20), (11, 20), (7, 20), (13, 20), (10, 20), (8, 20), (12, 26), (14, 26), (10, 26), (16, 26), (11, 26), (13, 26)]
    faces = [{}, {}]
    for i, (w, h) in enumerate(sizes):
        faces[i // 6][65 + i] = (w, h, pattern(w, h, 2100 + i))
    seq = [(i // 6, 65 + i, 4 + i) for i in range(12)]
    cells = txb_layout(faces, seq)
    c = Cache2()
    at = len(c.buf)
    fonts = []
    for f in faces:
        codes = sorted(f)
        own = {code: c.add(glyph(*f[code])) for code in codes}
        first = own[codes[0]]
        fonts.append(c.add(font224([own.get(k + 32, first) for k in range(224)])))
    alpha4 = c.add(alphabet([32]))
    def cl(fill): return c.add(cell_list(alpha4, 0, [cell(x, y, faces[f][code][0], faces[f][code][1], fonts[f], code, code, fill, lvl)
                                                       for x, y, f, code, lvl in cells]))
    lists = [cl(0xFF), cl(0), c.add(cell_list(alpha4, 0, [cell(TXB_AREA[0], TXB_AREA[1], 0, 0, fonts[0], 32, 32, 0xFF, 15)]))]
    table4 = c.add(cell_table(lists))
    ax, ay, aw, ah = TXB_AREA
    area = rect(*TXB_AREA)
    dy = {"B1": ah, "B1a": -ah}
    progs = [c.add(prog2(track(area, 0, gly(T, CELLS, table4, aux0={"B0": 2, "B3": 1}.get(n, 0), y=dy.get(n, 0), lvl=(0, 0)))))
             for n in TXB_NAMES[:5]]
    end_a = len(c.buf)
    cb = Cache2(at)                                  # phase B: from the same offset, over phase A
    image4 = cb.add(image2(aw, ah, txb_picture(faces, cells)))
    progs.append(cb.add(prog2(track(area, 0, d2(T, image4, ax, ay, lvl=(0, 0))))))
    end_b = len(cb.buf)
    top = pattern(W, H, 1)[:W * ay] + [0] * (W * (H - ay))         # ink above the area, level 0 in it (the probe's condition)
    st = [step(tk(1000), {"lease": "acquire"}, flags(FULL5), page(True), msg(keyframe(top)), *[msg(m) for m in c.messages()])]
    t0 = 2000
    for i, p4 in enumerate(progs):
        if i == 5:                                   # phase B's records, once B3 has drawn its last step
            st.append(step(tk(t0 - P), *[msg(m) for m in cb.messages()]))
        st.append(step(tk(t0), msg(play(2, P, p4, 0x9000 + i))))
        st += [step(tk(t0 + k * P), wake()) for k in range(1, T + 1)]
        t0 += (T + 2) * P
    v.append({"name": "v5-txb-bench", "steps": st, "contract": 2, "start": "zero", "panel": True, "features": [FEATURES_C3, FEATURES_C4] + V7_SETS,
              "txb": {"at": at, "endA": end_a, "endB": end_b, "period": P, "t": T, "slot": 2, "area": list(TXB_AREA),
                      "faces": [[[code, f[code][0], f[code][1], bytes(f[code][2]).hex()] for code in sorted(f)] for f in faces],
                      "cells": [list(x) for x in cells], "programs": progs, "table4": table4, "image4": image4}})
    return v

# ---- the self-check (spec §3 D1): every message decodes by its builder's inverse, every program walks to its
# own length. It proves the encoders' lengths, not the semantics (that is the C's and the simulator's).
def walk_prog(buf, off):
    """Walk a program record at byte `off` (§5.4; a version-2 record's 8-B header and 40-B segments, §7.2); return its
    length, raise ValueError when it does not end there."""
    return parse_prog(buf, off)[2]

def entries19(body):
    """A mode-19 entry list without its mode byte → [(off4, data)]; ValueError when an entry runs past it."""
    out, p = [], 0
    while p < len(body):
        if p + 4 > len(body): raise ValueError("an entry header cut short")
        off4, n = body[p] | body[p + 1] << 8, body[p + 2] | body[p + 3] << 8
        if p + 4 + n > len(body): raise ValueError("an entry's data runs past the list")
        out.append((off4, body[p + 4:p + 4 + n])); p += 4 + n
    return out

def walk_msgs(m):
    """Every message a message carries, itself first: a batch's sub-messages and a self-test step's message, read
    leniently (a malformed batch yields what its lengths reach)."""
    yield m
    if len(m) >= 3 and m[0] == 16 and m[1] == 1:
        yield from walk_msgs(m[2:])
    elif len(m) >= 2 and m[0] == 8:
        p = 2
        for _ in range(m[1]):
            if p + 2 > len(m): return
            ln = m[p] | m[p + 1] << 8
            if p + 2 + ln > len(m): return
            yield from walk_msgs(m[p + 2:p + 2 + ln]); p += 2 + ln

def check_neutral(vecs):
    """C2 B.2 / `FIRMWARE.md` §6.10: the v1/v2/v3 sets answer alike on a bit-10 build only while none of them sends
    what bit 10 gives a meaning — mode 27, mode 28 (0x9C included), mode-26 subs 3..5, flag bit 4 — at any depth."""
    n = 0
    for vec in vecs:
        for si, st in enumerate(vec["steps"]):
            for op in st["ops"]:
                where = f"{vec['name']} step {si}"
                assert not ("flags" in op and op["flags"] & BIND), f"{where}: a FLAGS_SET with bit 4"
                assert not ({"input", "page"} & op.keys()), f"{where}: a C2 op"
                if "msg" not in op: continue
                for m in walk_msgs(bytes.fromhex(op["msg"])):
                    n += 1
                    if not m: continue
                    assert m[0] & 0x7F not in (27, 28), f"{where}: mode {m[0]:#x}"
                    assert not (m[0] & 0x7F == 26 and len(m) >= 2 and m[1] in (3, 4, 5)), f"{where}: mode-26 sub {m[1]}"
    return n

def check_neutral_c3(vecs):
    """C3 E.4 A16 / `FIRMWARE.md` §7.13: the v1–v4 sets answer alike on a bit-11 build (their `features` lists carry
    0xdff) only while none of them sends what bit 11 gives a meaning at any depth — mode 26 sub 8, mode 27 sub 4, flag
    bit 6 (a version-2 record and kind 3 stay refused as before while EFFECTS is clear; 27/3, 26/6, 26/7 stay unknown)."""
    n = 0
    for vec in vecs:
        for si, st in enumerate(vec["steps"]):
            for op in st["ops"]:
                where = f"{vec['name']} step {si}"
                assert not ("flags" in op and op["flags"] & 0x0040), f"{where}: a FLAGS_SET with bit 6"
                if "msg" not in op: continue
                for m in walk_msgs(bytes.fromhex(op["msg"])):
                    n += 1
                    assert not (len(m) >= 2 and m[0] & 0x7F == 26 and m[1] == 8), f"{where}: mode-26 sub 8"
                    assert not (len(m) >= 2 and m[0] & 0x7F == 27 and m[1] == 4), f"{where}: mode-27 sub 4"
    return n

def check_v3(vecs, c2=False, c3=False, c4=False, c5=False, nx=False):
    """Raise AssertionError on the first message, op or program that does not decode as built (C1's set, or with
    `c2` C2's: modes 26 subs 3..5, 27 and 28, the ops `input` and `page`, the programs SET and COMMIT name; with `c3`
    C3's too: mode 26 sub 8 (17 B), mode 27 sub 4 (13 B), version-2 records walked by their 8-B header and 40-B
    segments, and what each GLYPHS segment of a program built well formed names — `walk_glyphs`; with `nx` the v8 set's:
    C4's, and mode 26 sub 10 as long as its count says, §8.6)."""
    c4 = c4 or c5 or nx
    c3 = c3 or c4
    c2 = c2 or c3
    LEN26 = {0: 18, 1: 11, 2: 3, **({3: 18, 4: 8, 5: 10} if c2 else {}), **({8: 17} if c3 else {}), **({9: 16} if c4 else {})}   # §8.6: PULSE, 16 B
    LEN27 = {0: 23, 1: 3, 2: 12, **({4: 13} if c3 else {})}   # §6.3, §7.8, the two header bytes included
    n_msgs = n_progs = n_glyphs = 0
    found = set()                                   # the records a PLAY, SET or COMMIT found at its prog offset
    for vec in vecs:
        cache = bytearray(262144)
        def subs(m):
            if m[0] == 8 and len(m) >= 2:
                p, out = 2, []
                for _ in range(m[1]):
                    ln = m[p] | m[p + 1] << 8; out.append(m[p + 2:p + 2 + ln]); p += 2 + ln
                assert p == len(m), f"{vec['name']}: a batch's sub-messages do not end at its end"
                return out
            if m[0] == 16 and len(m) > 2 and m[1] == 1: return [m[2:]]
            return [m]
        def named(off4):                            # the program a message names: recorded, and walked when built well formed
            nonlocal n_progs, n_glyphs
            off = off4 * 4
            ln = cache[off + 2] | cache[off + 3] << 8 if off + 4 <= len(cache) else 0
            rec = bytes(cache[off:off + ln])
            found.add(rec)
            if rec in WELL_FORMED:
                assert walk_prog(cache, off) == len(rec); n_progs += 1
                if c3 and rec[0] == 2: n_glyphs += walk_glyphs(cache, off)
        if c5:                                          # §12.13: the v7 sets — those with bit 16 where the vector holds BURN
            fall = vec["name"].startswith(("v7-fall", "v7-order-fall", "v7-budget-fall"))
            tiles = vec["name"].startswith(("v7-tiles", "v7-tl-"))
            lines = vec["name"].startswith(("v7-lines-", "v7-tiles-overlay"))   # §13.8: LINES, and TILES with its bit-19 pieces
            scale = vec["name"].startswith("v7-rows-scale")                     # §8.5's scale
            want = (V7_NOSCALE_SETS if scale and vec["name"].endswith("-c5f") else V7_SCALE_SETS if scale else V7_LINES_SETS if lines else V7_NOLINES_SETS if tiles and vec["name"].endswith("-c5t") else V7_SETS if tiles and vec["name"].endswith("-c5f") else V7_TILES_SETS if tiles else V7_NOFALL_SETS if fall and vec["name"].endswith("-c5d") else V7_FALL_SETS if fall
                    else [FEATURES_C3, FEATURES_C4] if vec["name"].endswith("-c4") else [FEATURES_C3, FEATURES_C4, FEATURES_C5A] if vec["name"].endswith("-c5a")
                    else V7_SETS if vec["name"] == "v7-decay-order" else V7_DECAY_SETS if vec["name"].startswith("v7-decay")
                    else V7_BURN_SETS if vec["name"].startswith(("v7-burn", "v7-order", "v7-budget", "v7-table-close")) else V7_SETS)
            assert vec["features"] == want and vec["panel"] is True, f"{vec['name']}: features or panel"
        elif nx:                                        # §8.10: the next image's word alone; `-none` the builds without bit 26
            assert vec["features"] == (V8_NONE_SETS if vec["name"].endswith("-none") else V8_SETS) and vec["panel"] is True, f"{vec['name']}: features or panel"
        elif c4:
            assert vec["features"] == [FEATURES_C4] + V7_SETS and vec["panel"] is True, f"{vec['name']}: features or panel"
        elif c3:
            assert vec["features"] == [FEATURES_C3, FEATURES_C4] + ([] if vec["name"] in NO_BIT14 else V7_SETS) and vec["panel"] is True, f"{vec['name']}: features or panel"
        elif c2:
            assert vec["features"] == [FEATURES_C2, FEATURES_C3, FEATURES_C4] + V7_SETS and vec["panel"] is True, f"{vec['name']}: features or panel"
            assert any("page" in op for op in vec["steps"][0]["ops"] + vec["steps"][1]["ops"]) or \
                not any("input" in op for st in vec["steps"] for op in st["ops"]), f"{vec['name']}: no page op at its start"
        if c4:
            for i, j in vec.get("same", []):            # §8.10 v6-rows-pic: two steps of this vector whose answers are equal
                assert 0 <= i < j < len(vec["steps"]), f"{vec['name']}: same {i, j}"
        last = None
        for si, st in enumerate(vec["steps"]):
            clock_set = False
            where = f"{vec['name']} step {si}"
            assert st["expect"] == {}, f"{where}: an expectation written by this script"
            for op in st["ops"]:
                if "tick" in op:                    # §5.10: never backward, nor forward by 2^31 or more (mod 2^32)
                    assert last is None or (op["tick"] - last) & M32 < 1 << 31, f"{where}: the clock goes back to {op['tick']}"
                    last, clock_set = op["tick"], True
                    continue
                if "wake" in op:
                    assert clock_set, f"{where}: a wake with no tick op before it in its step"
                    continue
                if "input" in op:                   # §6.10: [devType, eventId, value] after a tick; "only": "L"
                    assert c2 and clock_set, f"{where}: an input with no tick op before it in its step"
                    d, e, val = op["input"]
                    assert 0 <= d <= 0xFFFF and 0 <= e <= M32 and 0 <= val <= M32 and op.keys() <= {"input", "only"}
                    assert op.get("only", "L") == "L", f"{where}: only {op.get('only')}"
                    n_msgs += 1
                    continue
                if "page" in op:
                    assert c2 and isinstance(op["page"], bool) and len(op) == 1, f"{where}: page {op}"
                    continue
                if "brightness" in op:              # §8.10: the stock byte, both lenses
                    assert c4 and isinstance(op["brightness"], int) and 0 <= op["brightness"] <= 255 and len(op) == 1, f"{where}: {op}"
                    continue
                if op.get("lease") == "release": cache[:] = bytes(len(cache)); continue
                if "msg" not in op: continue
                for m in subs(bytes.fromhex(op["msg"])):
                    if not m: continue
                    mode = m[0] & 0x7F
                    if m in BAD_SHAPE: continue
                    if mode in (27, 28): assert c2, f"{where}: mode {mode} in a C1 vector"
                    if mode == 27:                  # §6.3
                        n_msgs += 1
                        assert clock_set, f"{where}: mode 27 with no tick op before it in its step"
                        assert len(m) >= 2 and m[1] in LEN27 and len(m) == LEN27[m[1]], f"{where}: mode 27 of {len(m)} B"
                        if m[1] == 0 and (m[9] | m[10] << 8) != NONE: named(m[9] | m[10] << 8)
                    elif mode == 28:                # §6.6
                        n_msgs += 1
                        assert len(m) == (12 if m[0] & 0x80 else 10), f"{where}: mode {m[0]:#x} of {len(m)} B"
                    elif mode == 26:
                        n_msgs += 1
                        assert clock_set, f"{where}: an engine message with no tick op before it in its step"
                        if nx and m[1] == 10:       # §8.6 BEATS: 12 B and 4 a beat
                            assert len(m) >= 12 and len(m) == 12 + 4 * (m[6] | m[7] << 8), f"{where}: a BEATS of {len(m)} B"
                            continue
                        assert len(m) >= 2 and m[1] in LEN26 and len(m) == LEN26[m[1]], f"{where}: mode 26 of {len(m)} B"
                        if m[1] in (0, 8): named(m[4] | m[5] << 8)
                        if m[1] == 3: named(m[8] | m[9] << 8)
                    elif mode in (19, 25):
                        if mode == 25:
                            n_msgs += 1
                            body = zlib.decompress(m[1:])
                            assert len(body) <= 16384 or vec["name"] == "v3-zwrite", f"{vec['name']}: mode 25 inflates past 16 KiB"
                        else:
                            body = m[1:]
                        for off4, data in entries19(body):
                            if off4 * 4 + len(data) <= len(cache): cache[off4 * 4:off4 * 4 + len(data)] = data
                    elif mode == 12:
                        for off, data in [(o, d) for o, d in entries19(m[1:])]:
                            cache[off:off + len(data)] = data
                    elif mode == 11:
                        cache[:] = bytes(len(cache))
    return n_msgs, n_progs, found, n_glyphs

def check_found(found):
    """Every program built well formed walks, and every program built (well formed or not) was found by a PLAY, SET or
    COMMIT at the offset it names: an offset the builders got wrong reads some other bytes and fails here."""
    for rec in WELL_FORMED:
        assert walk_prog(bytearray(rec), 0) == len(rec)
    progs_bad = {r for r in BAD_SHAPE if len(r) >= 4 and r[0] in (1, 2) and (r[2] | r[3] << 8) == len(r)}
    missed = (WELL_FORMED | progs_bad) - found
    assert not missed, f"{len(missed)} program(s) built but never found where a PLAY, SET or COMMIT names them"

# ---- C4: the builders of text rows (§8.4) and PULSE (§8.6), used by the v6 inputs below and by `fuzz_vectors.py --c4` ----
# §8.4's bytes: the row table, a row record, its three items, the segment
def tab_(recs, pitch=16, alpha=NONE, ring=False, n=None, fl=None, res=0):
    return pad4(u16(len(recs) if n is None else n) + s16(pitch) + u16(alpha) + bytes([(1 if ring else 0) if fl is None else fl, res])
                + b"".join(u16(o) for o in recs))
def rec_(top, h, *items, ln=None, tail=b""):
    body = b"".join(items) + tail
    return u16(4 + len(body) if ln is None else ln) + bytes([top & 0xFF, h]) + body
def run_(font4, x, y, codes, L=15, n=None, res=0):
    return (bytes([1, L]) + u16(font4) + s16(x) + s16(y) + bytes([len(codes) if n is None else n, res])
            + b"".join(bytes([cd, a & 0xFF]) for cd, a in codes))
def piece_(rec4, x, y, L=15): return bytes([2, L]) + u16(rec4) + s16(x) + s16(y)
def fill_(x, y, w, h, L=15, res=0): return bytes([3, L]) + s16(x) + s16(y) + u16(w) + bytes([h, res])
def rws(n, tab, m, first=0, role=0, noise=0, x=0, y=0, dx=0, dy=0, xR=None, dxR=None, lvl=(15, 15), seed=0, opt=0, aux1=None, **kw):
    return seg2(GLYPHS, n, kind=ROWS, src=tab, xL=x, xR=xR or 0, y=y, dxL=dx, dxR=dxR or 0, dy=dy, lvl0=lvl[0], lvl1=lvl[1],
                opt=opt, h0=seed, h1=noise, aux0=first & 0xFFFF, aux1=(m | role << 8) if aux1 is None else aux1, **kw)
def fillers(S):
    """FILL items whose terms (w·h + 64 each) sum to S exactly, the last one row high and under 640 wide."""
    for k in range(0, 80):
        w = (S - 64 - 64 * k) % 640
        H_ = (S - 64 - w - 64 * k) // 640
        if w == 0 or H_ < 0: continue
        hs = [255] * (H_ // 255) + ([H_ % 255] if H_ % 255 else [])
        if len(hs) == k: return [(640, h_) for h_ in hs] + [(w, 1)]
    raise ValueError(S)
PF = 0x80                                                               # §8.7 flag bit 7: Pulse
def pulse(t0, period, count, depth, attack, decay):
    return bytes([26, 9]) + struct.pack("<iIHbBH", t0, period, count, depth, attack, decay)
PULSE_END = pulse(0, 0, 0, 0, 0, 0)                                     # §8.6 count 0: the one clear, of a schedule in either form
def beats(t0, attack, decay, bs, zero=0, count=None):
    """§8.6 BEATS: `t0 s32 · count u16 · attack u8 · 0 u8 · decay u16 · count × beat u32` — [bs] is (start, depth) a beat,
    the start in bits 0-23 and the depth (s8) in bits 24-31."""
    return (bytes([26, 10]) + struct.pack("<iHBBH", t0, len(bs) if count is None else count, attack, zero, decay)
            + b"".join(struct.pack("<I", s_ | (d & 0xFF) << 24) for s_, d in bs))

def vectors_v6_rows(kf):
    """Build C4 stage K1 (`FIRMWARE.md` §8.10): the `v6-rows-*` inputs — GLYPHS kind 2 ROWS (§8.4 the table, the records
    and their items, the segment; §8.5 the cull, the two-stage LUT, the roles, the read range and the budget term). Every
    vector carries "panel" and features [0x3dff]; every input, engine message and wake follows a `tick` op in its step.
    `v6-rows-pic` carries a vector-level key "same": pairs of step indices whose answers (L, R, P) must be equal — the
    DRAWn picture and the ROWS of the same rows (§8.5's claim); `v6-rows-box` is K1's second stage (C0Y)."""
    import copy
    v = []
    P = 34
    def writes(c): return [msg(m) for m in c.messages()]
    def vec(name, steps, **extra): v.append({"name": name, "steps": steps, **extra})
    def arm(c, t=1000):
        return step(tk(t), {"lease": "acquire"}, flags(FULL5), page(True), msg(kf), *writes(c))
    SIZES = ((6, 10), (7, 12), (5, 9), (8, 11), (4, 8), (9, 13))
    def font(c, seed, sizes=SIZES):
        """Six glyph records and a 224-entry font naming them in turn (code c → glyph (c − 32) mod 6); their levels."""
        lv = [pattern(w, h, seed + i) for i, (w, h) in enumerate(sizes)]
        gs = [c.add(glyph(w, h, lv[i])) for i, (w, h) in enumerate(sizes)]
        return c.add(font224([gs[k % len(gs)] for k in range(224)])), gs, lv
    def adv(ch, kern=1): return 4 if ch == " " else SIZES[(ord(ch) - 32) % 6][0] + kern
    def text(s, kern=1): return [(ord(ch), adv(ch, kern)) for ch in s]
    def play_to_end(slot, prog4, tag, t, T, rest=True):
        """A PLAY at t, a wake at each step to its last, and (rest) one more after it."""
        return [step(tk(t), msg(play(slot, P, prog4, tag)))] + [step(tk(t + k * P), wake()) for k in range(1, T + (1 if rest else 0))]

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-plain — §8.4 "kind 2 ROWS ... src names a row table ... aux0 the first row (s16), aux1 bits 0–5 m"; §8.5 "rows
    # i = 0..m − 1 in order at (X(t), Y(t) + i·pitch)" — a plain table, RUN only, role 0, one font: a moving play at every
    # step and at rest, a per-lens track (xL ≠ xR), ROWS in a played OWN program and in a PLAY-AFTER behind it.
    c = Cache2(); fnt, gl, _ = font(c, 601)
    recs = [c.add(rec_(0, 14, run_(fnt, 2, 0, text(s_)))) for s_ in ("ABCDEF", "FED CBA", "BAD", "CAFE BEAD", "DEAF", "ACE")]
    tb = c.add(tab_(recs))
    pp = [(c.add(prog2(track(rect(20, 20, 300, 100), 1, rws(8, tb, 4, x=24, y=24, dx=6, dy=10, lvl=(4, 15), ease=EASE_OUT)))), 8),
          (c.add(prog2(track((rect(340, 20, 280, 100), rect(356, 20, 280, 100)), 2,
                             rws(8, tb, 5, first=1, x=344, xR=360, y=22, dx=8, dxR=-8, dy=6)))), 8)]
    own = c.add(prog2(track(rect(20, 160, 300, 90), BD_NEW, rws(6, tb, 4, first=2, x=24, y=164, dy=8)), fl=OWN))
    aft = c.add(prog2(track(rect(340, 160, 280, 90), BD_NEW, rws(6, tb, 3, x=344, y=164, lvl=(15, 6))), fl=OWN))
    st = [arm(c)]
    t = 2000
    for i, (p_, T_) in enumerate(pp):
        st += play_to_end(i, p_, 0x7900 + i, t, T_)
        t += 400
    st += [step(tk(t), msg(play(2, P, own, 0x7910))), step(tk(t + 5), msg(play_after(3, P, aft, 0x7911, 2)))]
    st += [step(tk(t + k * P), wake()) for k in range(1, 14)]               # 6 steps of OWN, then 6 of the one behind it, at rest
    vec("v6-rows-plain", st)

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-edges — §8.4 "row r_i = aux0 + i ... on a RING table (flags bit 0) the entry (r_i mod n) (Euclidean); on a
    # plain one a row outside 0..n − 1 names nothing": aux0 = −1 and n − 1 on a plain and a RING table of n 5; m 7 > n on RING.
    c = Cache2(); fnt, gl, _ = font(c, 611)
    recs = [c.add(rec_(0, 14, run_(fnt, 2, 0, text(s_)))) for s_ in ("AB", "CDE", "FA C", "BEEF", "DAB")]
    plain, ring = c.add(tab_(recs)), c.add(tab_(recs, ring=True))
    pe = [c.add(prog2(track(rect(20, 20, 400, 130), 1, rws(4, tb_, m_, first=f_, x=24, y=24, dy=4))))
          for tb_, f_, m_ in ((plain, -1, 3), (plain, 4, 3), (ring, -1, 3), (ring, 4, 3), (ring, 0, 7), (ring, -6, 7))]
    st = [arm(c)]
    t = 2000
    for i, p_ in enumerate(pe):
        st += play_to_end(0, p_, 0x7920 + i, t, 4)
        t += 300
    vec("v6-rows-edges", st)

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-cull — §8.5 "a row whose band [Y + i·pitch + top, + h) misses the area's rows is skipped" — rows moving down
    # through an area 60 high: wholly above, partly above, inside, partly below and wholly below; a band whose items reach
    # both its edges (a FILL from top to top + h).
    c = Cache2(); fnt, gl, _ = font(c, 621)
    recs = [c.add(rec_(-2, 16, run_(fnt, 2, 0, text(s_)))) for s_ in ("ABC", "DEF", "CAB", "FED", "BAD", "ACE", "DAB", "FACE")]
    recs[3] = c.add(rec_(-2, 16, fill_(0, -2, 30, 16, L=6), run_(fnt, 34, 0, text("ED"))))
    tb = c.add(tab_(recs))
    pc_ = [c.add(prog2(track(rect(20, 100, 300, 60), 2, rws(6, tb, 8, x=24, y=40, dy=40)))),
           c.add(prog2(track(rect(340, 100, 280, 60), 2, rws(6, tb, 8, x=344, y=120, dy=-60, lvl=(15, 9)))))]
    st = [arm(c)]
    t = 2000
    for i, p_ in enumerate(pc_):
        st += play_to_end(i, p_, 0x7930 + i, t, 6)
        t += 400
    vec("v6-rows-cull", st)

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-lut — §8.5 "lut[s] = ⌊⌊s·L / 15⌋·lvl(t) / 15⌋ ... a source 0 is never drawn ... a FILL writes ⌊L·lvl(t) / 15⌋":
    # RUNs at L 1, 3, 8, 12, 15, a FILL at 8 and a PIECE at 12, with lvl(t) eased up and falling.
    c = Cache2(); fnt, gl, _ = font(c, 631)
    pic = c.add(image2(10, 12, pattern(10, 12, 632)))
    r0 = c.add(rec_(0, 14, *[run_(fnt, 2 + 58 * k, 0, text("ABCD"), L=L_) for k, L_ in enumerate((1, 3, 8, 12, 15))],
                    fill_(300, 2, 30, 8, L=8), piece_(pic, 340, 1, L=12)))
    r1 = c.add(rec_(0, 14, run_(fnt, 2, 0, text("FED CAB"), L=13), fill_(60, 0, 3, 14, L=1), run_(fnt, 70, 0, text("E"), L=2)))
    tb = c.add(tab_([r0, r1]))
    pl = [c.add(prog2(track(rect(20, 20, 400, 40), 1, rws(6, tb, 2, x=24, y=22, lvl=(2, 15), ease=EASE_OUT)))),
          c.add(prog2(track(rect(20, 100, 400, 40), 0, rws(6, tb, 2, x=24, y=102, lvl=(15, 1)))))]
    st = [arm(c)]
    t = 2000
    for i, p_ in enumerate(pl):
        st += play_to_end(i, p_, 0x7940 + i, t, 6)
        t += 400
    vec("v6-rows-lut", st)

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-items — §8.4 "items in record order (a later item draws over an earlier one) ... p_(k+1) = p_k + adv_k (adv
    # s8)"; "A RUN of only codes 0 and 32 reads no font": PIECE and FILL with RUNs in one record, overlapping; a kerned pen
    # (adv < 0); a RUN of only code 32 whose font lies outside the cache (taken).
    c = Cache2(); fnt, gl, _ = font(c, 641)
    pic = c.add(image2(9, 11, pattern(9, 11, 642)))
    r0 = c.add(rec_(0, 14, fill_(0, 0, 60, 14, L=4), run_(fnt, 2, 0, text("ABCAB")), piece_(pic, 10, 1),
                    fill_(30, 4, 20, 4, L=9), run_(fnt, 70, 0, [(65, -3), (66, -2), (67, 2), (68, 4)]),
                    run_(PAST, 120, 0, [(32, 4), (32, 4)])))
    r1 = c.add(rec_(0, 14, run_(fnt, 0, 0, [(69, 0), (70, 0), (65, 9)]), piece_(pic, 4, 2, L=7), run_(fnt, 30, 0, [(0, 6), (66, -1), (0, -1), (67, 8)])))
    tb = c.add(tab_([r0, r1]))
    pi = [c.add(prog2(track(rect(20, 20, 300, 40), 2, rws(4, tb, 2, x=24, y=24, dy=2)))),
          c.add(prog2(track(rect(20, 100, 300, 40), 0, rws(4, tb, 2, first=1, x=200, y=104, dx=-150, lvl=(6, 15)))))]
    st = [arm(c)]
    t = 2000
    for i, p_ in enumerate(pi):
        st += play_to_end(i, p_, 0x7950 + i, t, 4)
        t += 300
    vec("v6-rows-items", st)

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-pic — §8.5 "at any lvl(t) they are that picture DRAWn at lvl(t) (DRAW writes ⌊p·v / 15⌋) — over a level-0
    # backdrop": two rows painted here into one v2 image record (each item in record order, ⌊s·L / 15⌋ for s ≠ 0, a FILL
    # L), DRAWn, and the same rows as ROWS, under one ease, place and lvl(t); the keyframe again between the two plays.
    # The vector's "same" key names each pair of steps whose answers must be equal.
    c = Cache2(); fnt, gl, lv = font(c, 651)
    pimg = pattern(6, 5, 652)
    prec = c.add(image2(6, 5, pimg))
    R0 = [("F", 0, 2, 12, 6, 5), ("R", 1, 0, text("ABC"), 15), ("P", 30, 1, 9)]
    R1 = [("R", 0, 0, [(68, 5), (69, -2), (70, 6)], 11), ("F", 25, 3, 8, 8, 13), ("R", 28, 1, text("BE"), 7)]
    def item(it):
        if it[0] == "F": return fill_(it[1], it[2], it[3], it[4], L=it[5])
        if it[0] == "R": return run_(fnt, it[1], it[2], it[3], L=it[4])
        return piece_(prec, it[1], it[2], L=it[3])
    rr = [c.add(rec_(0, 14, *[item(i_) for i_ in R])) for R in (R0, R1)]
    tb = c.add(tab_(rr, pitch=14))
    PW, PH = 48, 28
    cv = [0] * (PW * PH)
    def blit(px, w, h, x0, y0, L):
        for yy in range(h):
            for xx in range(w):
                s_ = px[yy * w + xx]
                if s_ and 0 <= x0 + xx < PW and 0 <= y0 + yy < PH: cv[(y0 + yy) * PW + x0 + xx] = s_ * L // 15
    for i_, R in enumerate((R0, R1)):
        oy = 14 * i_
        for it in R:
            if it[0] == "F":
                for yy in range(it[4]):
                    for xx in range(it[3]): cv[(oy + it[2] + yy) * PW + it[1] + xx] = it[5]
            elif it[0] == "R":
                pen = it[1]
                for cd, a in it[3]:
                    if cd not in (0, 32):
                        k = (cd - 32) % 6
                        blit(lv[k], SIZES[k][0], SIZES[k][1], pen, oy + it[2], it[4])
                    pen += a
            else: blit(pimg, 6, 5, it[1], oy + it[2], it[3])
    assert PW >= 28 + 12 + 6 and max(cv) <= 15
    picrec = c.add(image2(PW, PH, cv))
    area = rect(100, 100, 80, 50)
    pdraw = c.add(prog2(track(area, 0, d2(6, picrec, 104, 108, dy=3, lvl=(15, 2), ease=EASE_OUT))))
    prows = c.add(prog2(track(area, 0, rws(6, tb, 2, x=104, y=108, dy=3, lvl=(15, 2), ease=EASE_OUT))))
    st = [arm(c)]
    a0 = len(st); st += play_to_end(0, pdraw, 0x7960, 2000, 6)
    st += [step(tk(2400), msg(kf))]                                         # the panel and the shadow as before the first play
    b0 = len(st); st += play_to_end(0, prows, 0x7961, 2500, 6)
    vec("v6-rows-pic", st, same=[[a0 + k, b0 + k] for k in range(7)])

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-roles — §8.5 "the k-th glyph place of the band i ... κ = (i << 16) | j ... s = 1 + (H2(seed, κ) mod (n − N)),
    # h = s + ⌈N / 2⌉; out shows its code for t < s, the noise for s ≤ t < h, nothing from h; in shows nothing before h,
    # the noise for h ≤ t < s + N, its code from s + N ... codes 0 and 32 draw nothing in every role ... role 1 draws no
    # PIECE or FILL; role 2 draws them every step": roles 1 and 2 with N 0, N 1, an even N and an odd N ≥ 3 (the split h);
    # opt bit 7 with a tag; a RING table read from row 2 (band 0 is row 2, band 2 row 0: one record at two places, two
    # schedules, and the band index differs from the table index); a plain table from row −2 (bands 0 and 1 name nothing,
    # then bands 2 and 3 named); code 32 in a row and in an alphabet; PIECE and FILL in each role.
    c = Cache2(); fnt, gl, _ = font(c, 661)
    al = c.add(alphabet(range(65, 71)))
    al32 = c.add(alphabet([32, 65, 32, 66]))
    pic = c.add(image2(8, 10, pattern(8, 10, 662)))
    q0 = c.add(rec_(0, 14, fill_(0, 1, 40, 10, L=3), run_(fnt, 2, 0, text("AB CDE F")), piece_(pic, 80, 1, L=10)))
    q1 = c.add(rec_(0, 14, run_(fnt, 0, 0, text("FACE BAD"))))
    ta, ta32 = c.add(tab_([q0, q1, q0, q1], alpha=al, ring=True)), c.add(tab_([q0, q1, q0, q1], alpha=al32, ring=True))
    tp = c.add(tab_([q0, q1, q0], alpha=al))
    cases = ((ta, 2, 3, 1, 0, 0), (ta, 2, 3, 2, 1, 0), (tp, -2, 4, 1, 4, 0), (tp, -2, 4, 2, 3, 0x80),
             (ta32, 2, 3, 1, 3, 0x80), (ta, 2, 3, 2, 4, 0), (tp, -2, 4, 1, 1, 0), (ta, 2, 3, 2, 0, 0))
    pr = []
    for k, (tb_, f_, m_, ro, N_, o_) in enumerate(cases):
        X0, Y0 = 20 + 310 * (k % 2), 10 + 76 * (k // 2)
        pr.append(c.add(prog2(track(rect(X0, Y0, 300, 70), 1, rws(10, tb_, m_, first=f_, role=ro, noise=N_, x=X0 + 4, y=Y0 + 2,
                                                                 seed=0x5100 + k, opt=o_)))))
    st = [arm(c)]
    t = 2000
    for i, p_ in enumerate(pr):
        st += play_to_end(i % 4, p_, 0x7970 + i, t, 10)
        t += 500
    vec("v6-rows-roles", st)

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-box — §8.5 "opt bit 3 (box), role 1 only ... each glyph place whose code is not 0 or 32 fills [X + p_k,
    # X + p_k + adv_k) × the band with level 0 at t < h ... immediately before the glyph; adv_k ≤ 0 none; the term
    # min(max(adv, 0), Wa)·min(h, Ha) + 372": a leaving row (role 1) over an arriving one (role 2) at one place, first rows
    # one apart, N 3, with and without box, every step; a glyph whose noise is wider than its advance ('B' 4 px, adv 5,
    # against 'C' 9 px); a kerned pair (adv −2: no box, its overlap covered by the next box) and an adv 0; code 32 in a row
    # and in the alphabet (box by phase); the third band partly outside the area; a PIECE and a FILL in role 1; box with
    # role 0 and role 2 (5); a pair at the cap and one pixel column over it, decided by the box's term (12).
    c = Cache2(); fnt, gl, _ = font(c, 721)
    al = c.add(alphabet([32, 67, 65]))
    pic = c.add(image2(8, 10, pattern(8, 10, 722)))
    r0 = c.add(rec_(0, 14, run_(fnt, 2, 0, [(65, 9), (66, -2), (67, 10), (68, 0), (32, 4), (69, 8), (66, 5), (70, 6)])))
    r1 = c.add(rec_(0, 14, fill_(0, 1, 30, 10, L=3), run_(fnt, 34, 0, text("CAB FED")), piece_(pic, 100, 1, L=10)))
    r2 = c.add(rec_(0, 14, run_(fnt, 0, 0, text("BEAD BC", kern=0))))
    tb = c.add(tab_([r0, r1, r2, r1, r0], alpha=al, ring=True))
    area = rect(40, 200, 200, 40)
    def pan(box):
        return c.add(prog2(track(area, 0, rws(9, tb, 3, first=2, role=2, noise=3, x=44, y=202, seed=0x7400)),
                           track(area, BD_NONE, rws(9, tb, 3, first=1, role=1, noise=3, x=44, y=202, seed=0x7400, opt=8 if box else 0))))
    p0, p1 = pan(False), pan(True)
    b0 = c.add(prog2(track(area, 0, rws(9, tb, 3, first=1, role=0, x=44, y=202, opt=8)), bad=True))                 # box, role 0: 5
    b2 = c.add(prog2(track(area, 0, rws(9, tb, 3, first=1, role=2, noise=3, x=44, y=202, opt=8)), bad=True))      # box, role 2: 5
    full = rect(0, 0, 640, 480)
    row = run_(fnt, 0, 0, [(65 + k % 3, 8) for k in range(200)])
    def boxed(cc, fills, last_adv=8):
        r_ = row[:-1] + bytes([last_adv])
        rc = cc.add(rec_(0, 255, r_, *[fill_(0, 0, w_, h_) for w_, h_ in fills]))
        return cc.add(prog2(track(full, 0, rws(4, cc.add(tab_([rc])), 1, role=1, opt=8)), reg=cc is c))
    cc = copy.deepcopy(c)
    fl_ = fillers(CAP - cost(cc.buf, boxed(cc, [])))
    under = boxed(c, fl_)
    assert cost(c.buf, under) == CAP, cost(c.buf, under)
    over = boxed(c, fl_, last_adv=9)                                         # the last code's box one column wider: 255 more
    assert cost(c.buf, over) == CAP + 255, cost(c.buf, over)
    st = [arm(c)]
    a0 = len(st); st += play_to_end(0, p0, 0x7A00, 2000, 9)
    st += [step(tk(2400), msg(kf))]
    st += play_to_end(0, p1, 0x7A01, 2500, 9)
    st += [step(tk(2900), msg(play(1, P, b0, 0x7A02))), step(tk(2910), msg(play(1, P, b2, 0x7A03))),
           step(tk(3000), msg(play(1, P, under, 0x7A04))), step(tk(3000 + P), wake()),
           step(tk(3200), msg(play(2, P, over, 0x7A05)))]
    vec("v6-rows-box", st)

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-place — §8.5 one schedule a place: the arriving track (role 2, level-0 backdrop) and the leaving track (role 1,
    # backdrop none) over one area, equal seeds, n 9, N 3, one origin; first rows 1 and 3 of a RING table of 4 (the leaving
    # rows 3, 0 wrap); band 0's leaving row is longer (5 places against 4) and band 1's arriving one (6 against 4), with
    # other pens, a kerned pair and a code 32 against a glyph; every step, without and with box; then each segment alone.
    # Two `same` pairs (as v6-rows-pic's): (1) one band, rows 1 and 2 of a plain table, equal pens of 10 (wider than every
    # glyph), a glyph at every place, against a kind-0 cell list of the same glyphs (old the leaving code, new the arriving
    # one, fill none, levels 15, the same seed, n, N and alphabet; at band 0 κ is the cell's c); (2) role 1 alone against
    # cells of n − ⌊N/2⌋ steps and noise ⌈N/2⌉, new 32 (n − N unchanged: s and the noise equal) — h on the leaving half.
    c = Cache2(); fnt, gl, _ = font(c, 731)
    al = c.add(alphabet(range(65, 71)))
    rA = c.add(rec_(0, 14, run_(fnt, 2, 0, text("CAFE"))))
    rB = c.add(rec_(0, 14, run_(fnt, 2, 0, text("B DE", kern=2))))
    rC = c.add(rec_(0, 14, run_(fnt, 0, 0, [(65, 6), (66, -1), (67, 10), (68, 7), (69, 8), (70, 6)])))
    rD = c.add(rec_(0, 14, run_(fnt, 2, 0, text("FACED"))))
    tP = c.add(tab_([rA, rB, rC, rD], alpha=al, ring=True))
    area = rect(60, 120, 200, 40)
    def place(box, arrive=True, leave=True):
        trs = []
        if arrive: trs.append(track(area, 0, rws(9, tP, 2, first=1, role=2, noise=3, x=64, y=122, seed=0x7300)))
        if leave: trs.append(track(area, BD_NONE if arrive else 0, rws(9, tP, 2, first=3, role=1, noise=3, x=64, y=122, seed=0x7300,
                                                                     opt=8 if box else 0)))
        return c.add(prog2(*trs))
    pl = [place(False), place(True), place(False, arrive=False), place(True, arrive=False), place(False, leave=False)]
    # the pairs: a plain table whose rows 1 and 2 are the two rows; every code and alphabet glyph ≤ 9 px wide < adv 10
    lv_ = [(ord(ch), 10) for ch in "ABCDEF"]
    ar_ = [(ord(ch), 10) for ch in "FDBECA"]
    tS = c.add(tab_([c.add(rec_(0, 14, run_(fnt, 2, 0, text("AAA")))), c.add(rec_(0, 14, run_(fnt, 2, 0, lv_))),
                     c.add(rec_(0, 14, run_(fnt, 2, 0, ar_)))], alpha=al))
    sA, X_, Y_ = rect(100, 300, 120, 30), 104, 302
    def cells(n_, N_, new):
        cl = c.add(cell_list(al, N_, [cell(2 + 10 * j, 0, 10, 14, fnt, lv_[j][0], new[j], fill=0xFF, opt=15) for j in range(6)]))
        return c.add(prog2(track(sA, 0, gly(n_, CELLS, c.add(cell_table([cl])), x=X_, y=Y_, seed=0x7310))))
    q_rows = c.add(prog2(track(sA, 0, rws(9, tS, 1, first=2, role=2, noise=3, x=X_, y=Y_, seed=0x7310)),
                         track(sA, BD_NONE, rws(9, tS, 1, first=1, role=1, noise=3, x=X_, y=Y_, seed=0x7310))))
    q_cells = cells(9, 3, [cd for cd, _ in ar_])
    h_rows = c.add(prog2(track(sA, 0, rws(9, tS, 1, first=1, role=1, noise=3, x=X_, y=Y_, seed=0x7310))))
    h_cells = cells(9 - 1, 2, [32] * 6)
    st = [arm(c)]
    t = 2000
    for i, p_ in enumerate(pl):
        st += play_to_end(i % 4, p_, 0x7B00 + i, t, 9)
        t += 500
    same = []
    for k_, (pa, pb) in enumerate(((q_rows, q_cells), (h_rows, h_cells))):
        st += [step(tk(t), msg(kf))]
        a0 = len(st); st += play_to_end(0, pa, 0x7B10 + 2 * k_, t + 100, 9)
        st += [step(tk(t + 600), msg(kf))]
        b0 = len(st); st += play_to_end(0, pb, 0x7B11 + 2 * k_, t + 700, 9)
        same += [[a0 + k, b0 + k] for k in range(10)]
        t += 1500
    vec("v6-rows-place", st, same=same)

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-fail — §8.4's refusals, one a step: each malformed field of the table, a record or its items (5, at the
    # walk), each segment field (5), n − N = 0 (12) and a RETARGET of a ROWS instance (12, verb ≥ PIECES). At its end, from
    # records written then: an alphabet's glyph taller than the band, which no RUN names (5 with role 1; taken with role 0,
    # whose walk does not read the alphabet), and n − N = 1 (taken) at every step.
    c = Cache2(); fnt, gl, _ = font(c, 671)
    al = c.add(alphabet(range(65, 71)))
    pic = c.add(image2(6, 8, pattern(6, 8, 672)))
    badimg = c.add(u16(2) + u16(2) + bytes([0x59]))                         # five pixels of four: does not decode
    good = c.add(rec_(0, 14, run_(fnt, 2, 0, text("ABC")), piece_(pic, 40, 1), fill_(60, 2, 8, 8)))
    ok_tab = c.add(tab_([good, good], alpha=al))
    ok = c.add(prog2(track(rect(20, 300, 300, 60), 1, rws(6, ok_tab, 2, x=24, y=302))))
    def r_(*items, **kw): return c.add(rec_(0, 14, *items, **kw))
    one = run_(fnt, 2, 0, text("AB"))
    bad_recs = [r_(one, ln=len(rec_(0, 14, one)) - 2),                     # len cut: the RUN runs past it
                r_(one, ln=len(rec_(0, 14, one)) + 2, tail=bytes([3, 15])),   # len long: a FILL cut by it
                r_(ln=3),                                                   # len 3
                r_(bytes([0, 15]) + bytes(8)),                              # an item type 0
                r_(bytes([4, 15]) + bytes(8)),                              # type 4
                r_(run_(fnt, 2, 0, [])),                                    # RUN n 0
                r_(run_(fnt, 2, 0, text("A"), res=1)),                      # RUN's reserved byte
                r_(run_(fnt, 2, 0, [(65, 6), (5, 6)])),                     # a code 5
                r_(run_(fnt, 2, 0, [(31, 6)])),                             # a code 31
                *[r_(run_(fnt, 2, 0, text("A"), L=0x0F | b_)) for b_ in (0x10, 0x20, 0x40, 0x80)],   # opt bits 4–7
                r_(piece_(pic, 2, 1, L=0x2F)),                              # PIECE opt bit 5
                r_(fill_(2, 2, 4, 4, L=0x1F)),                              # FILL opt bit 4
                r_(fill_(2, 2, 0, 4)), r_(fill_(2, 2, 4, 0)), r_(fill_(2, 2, 4, 4, res=1)),   # FILL w 0, h 0, its reserved byte
                r_(piece_(badimg, 2, 1)),                                   # a PIECE record that does not decode
                r_(piece_(PAST, 2, 1)),                                     # a PIECE record outside the cache
                r_(run_(PAST, 2, 0, text("A"))),                            # a RUN's font outside the cache
                c.add(rec_(0, 9, run_(fnt, 2, 0, text("A")))),              # ink outside the band: code 65 (11 rows) in 9
                c.add(rec_(0, 14, piece_(pic, 2, -1))),                     # a PIECE above it
                c.add(rec_(0, 14, fill_(2, 0, 4, 15)))]                     # a FILL past it
    bad_tabs = [tab_([good], n=0), tab_([good], n=1025), tab_([good], fl=0x02), tab_([good], res=1), tab_([PAST]),
                tab_([good], alpha=PAST)] + [tab_([r]) for r in bad_recs]
    bad_p = [c.add(prog2(track(rect(20, 20, 300, 60), 1, rws(4, c.add(tb_), 1, role=1 if k == 5 else 0, noise=1 if k == 5 else 0, x=24, y=22)), bad=True))
             for k, tb_ in enumerate(bad_tabs)]
    noal = c.add(tab_([good]))
    bad_p += [c.add(prog2(track(rect(20, 20, 300, 60), 1, s_), bad=True)) for s_ in (
        rws(4, ok_tab, 1, role=3, x=24, y=22),                              # role 3
        rws(4, ok_tab, 0, x=24, y=22), rws(4, ok_tab, 33, x=24, y=22),      # m 0 and 33
        rws(4, ok_tab, 1, noise=1, x=24, y=22),                             # h1 with role 0
        rws(4, noal, 1, role=1, noise=2, x=24, y=22),                       # no alphabet with N ≥ 1
        rws(4, ok_tab, 1, role=1, noise=0x102, x=24, y=22),                 # h1 bits 8–15
        rws(4, ok_tab, 1, aux1=1 | 0x40, x=24, y=22),                       # aux1 bit 6
        rws(4, ok_tab, 1, aux1=1 | 0x400, x=24, y=22),                      # aux1 bit 10
        rws(4, ok_tab, 1, x=24, y=22, w0=1), rws(4, ok_tab, 1, x=24, y=22, w1=1),   # w0, w1
        rws(4, ok_tab, 1, x=24, y=22, anchor=1),                            # the anchor
        rws(4, ok_tab, 1, x=24, y=22, opt=0x01))]                           # opt bit 0
    nN = c.add(prog2(track(rect(20, 20, 300, 60), 1, rws(3, ok_tab, 2, role=2, noise=3, x=24, y=22))))   # n − N = 0: 12
    st = [arm(c)]
    t = 2000
    st += [step(tk(t + 10 * i), msg(play(3, P, b_, 0x7980 + i))) for i, b_ in enumerate(bad_p + [nN])]
    t += 10 * len(bad_p) + 100
    st += [step(tk(t), msg(play(0, P, ok, 0x79A0))), step(tk(t + P), wake()),
           step(tk(t + P + 5), msg(retarget(0))),                           # a RETARGET of a ROWS instance: 12
           step(tk(t + 2 * P), wake())]
    t += 20 * P
    held = len(c.entries)                                                   # what the steps above were sent stays as it was
    low = c.add(tab_([c.add(rec_(0, 9, run_(fnt, 2, 0, text("B"))))], alpha=al))   # code 66 (8 rows) in 9; the alphabet's 67 has 13
    inkA = c.add(prog2(track(rect(20, 20, 300, 60), 1, rws(4, low, 1, role=1, noise=1, x=24, y=22)), bad=True))
    ink0 = c.add(prog2(track(rect(20, 20, 300, 60), 1, rws(4, low, 1, x=24, y=22))))
    nN1 = c.add(prog2(track(rect(20, 20, 300, 60), 1, rws(4, ok_tab, 2, role=2, noise=3, x=24, y=22))))
    st += [step(tk(t), msg(cache_write2(*c.entries[held:]))), step(tk(t + 10), msg(play(3, P, inkA, 0x79A1))),   # 5
           step(tk(t + 20), msg(play(3, P, ink0, 0x79A2))), step(tk(t + 20 + P), wake())]                          # taken
    st += play_to_end(3, nN1, 0x79A3, t + 20 * P, 4)                                                               # taken
    vec("v6-rows-fail", st)

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-cap — §8.5's term against §7.12's cap (C ≤ 8,000,000 taken, over it 12): m 32 rows of 255 glyphs each; pairs
    # at exactly the cap and over it, decided by a FILL (one more pixel), a PIECE (one column more), the role's alphabet
    # (a larger glyph among its codes), and a plain row past an end (it adds nothing) against the same rows on a RING
    # table (the row past the end wraps and is counted).
    c = Cache2()
    flat = [7] * 40 + [12] * 40
    gk = [c.add(glyph(8, 10, flat)), c.add(glyph(8, 10, flat[::-1]))]
    big = c.add(glyph(9, 13, pattern(9, 13, 681)))
    fnt = c.add(font224([big if k == 70 - 32 else gk[k % 2] for k in range(224)]))   # code 70 → the larger glyph
    alA, alB = c.add(alphabet([65, 66])), c.add(alphabet([65, 70]))
    pA, pB = c.add(image2(6, 4, pattern(6, 4, 682))), c.add(image2(7, 4, pattern(7, 4, 682)))
    row255 = run_(fnt, 0, 0, [(65 + k % 2, 8) for k in range(255)])
    G = c.add(rec_(0, 16, row255))
    full = rect(0, 0, 640, 480)
    def build(cc, extra, fills, n_rows=32, m=32, ring=False, alpha=NONE, role=0, noise=0, reg=True):
        last = cc.add(rec_(0, 255, row255, *extra, *[fill_(0, 0, w_, h_) for w_, h_ in fills]))
        tb_ = cc.add(tab_([G] * (n_rows - 1) + [last], alpha=alpha, ring=ring))
        return cc.add(prog2(track(full, 0, rws(4, tb_, m, role=role, noise=noise, y=0)), reg=reg))
    def at_cap(extra=(), **kw):
        cc = copy.deepcopy(c)
        p0 = build(cc, extra, [], reg=False, **kw)
        fl_ = fillers(CAP - cost(cc.buf, p0))
        p_ = build(c, extra, fl_, **kw)
        assert cost(c.buf, p_) == CAP, cost(c.buf, p_)
        return p_, fl_
    pairs = []
    p_, fl_ = at_cap()                                                       # a FILL one pixel wider: over
    pairs.append((p_, build(c, (), fl_[:-1] + [(fl_[-1][0] + 1, 1)])))
    p_, fl_ = at_cap([piece_(pA, 0, 0)])                                     # a PIECE one column wider: over
    pairs.append((p_, build(c, [piece_(pB, 0, 0)], fl_)))
    p_, fl_ = at_cap(alpha=alA, role=1, noise=1)                             # the alphabet's 65, 66 add nothing; 70 is larger: over
    pairs.append((p_, build(c, (), fl_, alpha=alB, role=1, noise=1)))
    p_, fl_ = at_cap(n_rows=31, m=32)                                        # the 32nd row is past the end of 31: nothing
    pairs.append((p_, build(c, (), fl_, n_rows=31, m=32, ring=True)))        # on RING it is row 0 again: over
    for a_, o_ in pairs: assert cost(c.buf, o_) > CAP == cost(c.buf, a_)
    assert cost(c.buf, pairs[0][1]) == CAP + 1
    st = [arm(c)]
    t = 2000
    for i, (a_, o_) in enumerate(pairs):
        st += [step(tk(t), msg(play(0, P, a_, 0x79B0 + 2 * i))), step(tk(t + P), wake()),
               step(tk(t + P + 5), msg(play(0, P, o_, 0x79B1 + 2 * i))), step(tk(t + 2 * P), wake())]
        t += 200
    vec("v6-rows-cap", st)

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-close — §8.5 "the read range ... the table, the records it names, the alphabet (role 1 or 2 and N ≥ 1), the
    # fonts and glyph records the RUNs name, and the PIECE records ... a cache write that meets it closes the instance": a
    # write meeting a record, a glyph, the font, the alphabet and the table of an open ROWS instance (each closes it), one
    # past the range (it stays open).
    c = Cache2(); fnt, gl, _ = font(c, 691)
    al = c.add(alphabet([65, 66, 67]))
    pic = c.add(image2(6, 8, pattern(6, 8, 692)))
    r0 = c.add(rec_(0, 14, run_(fnt, 2, 0, text("ABC")), piece_(pic, 40, 1)))
    tb = c.add(tab_([r0, r0], alpha=al))
    pcl = c.add(prog2(track(rect(20, 20, 300, 60), 1, rws(8, tb, 2, role=1, noise=2, x=24, y=22, seed=0x6161))))
    miss = c.reserve(16)
    ents = dict(c.entries)
    st = [arm(c)]
    t = 2000
    for i, o4 in enumerate((r0, gl[(66 - 32) % 6], fnt, al, tb, pic, miss)):
        data = ents.get(o4, bytes(16))
        st += [step(tk(t), msg(play(1, P, pcl, 0x79C0 + i))), step(tk(t + P), wake()),
               step(tk(t + P + 5), msg(cache_write2((o4, data)))),          # a write over what it reads: closed (outcome 1)
               step(tk(t + 2 * P), wake()), step(tk(t + 3 * P), wake())]
        t += 300
    vec("v6-rows-close", st)

    # -------------------------------------------------------------------------------------------------------------------
    # v6-rows-bound — §8.4 "aux0 ... a parameter may name it (pref 16)"; "A SET decides with params 0" — a bound
    # three-track pan over a RING table of 8: rows above (P0 = c − 3), the band with two looks through kind 3 (the old
    # row out, P1 = c, then the new row in, P2 = c ± 1) and rows below (P3), fired mid-list and across both RING wraps; a
    # COMMIT and a DISCARD; a SET with role bits 3 (5) and a SET whose aux1 comes from a parameter (pref 17: m 0, 5). The
    # band pair's seeds are equal (one schedule a place, §8.9); every row carries a PIECE record a fire's walk reads (D26).
    c = Cache2(); fnt, gl, _ = font(c, 701)
    al = c.add(alphabet(range(65, 71)))
    words = ("ACE", "BED", "CAFE", "DAB", "EBB", "FADE", "BEAD", "FACE")
    pcs = [c.add(image2(8, 6, pattern(8, 6, 702 + k))) for k in range(2)]  # PIECE records the walk reads (§8.10, D26: not in the offline bound)
    tR = c.add(tab_([c.add(rec_(0, 14, run_(fnt, 2, 0, text(w_), L=9), piece_(pcs[k % 2], 120, 3, L=7))) for k, w_ in enumerate(words)], ring=True))
    tB = c.add(tab_([c.add(rec_(0, 16, fill_(0, 0, 200, 16, L=2), run_(fnt, 4, 1, text(w_)), piece_(pcs[k % 2], 180, 4))) for k, w_ in enumerate(words)],
                    alpha=al, ring=True))
    A_, B_, C_ = rect(20, 40, 300, 48), rect(20, 90, 300, 18), rect(20, 110, 300, 48)
    pk = c.add(prog2(track(A_, 1, rws(8, tR, 3, x=24, y=42, dy=-16, pref0=pref(0, F_AUX0))),
                     track(B_, 3, rws(4, tB, 1, role=1, noise=2, x=24, y=91, seed=0x7171, pref0=pref(1, F_AUX0)),
                           rws(4, tB, 1, role=2, noise=2, x=24, y=91, seed=0x7171, pref0=pref(2, F_AUX0))),
                     track(C_, 1, rws(8, tR, 3, x=24, y=112, dy=-16, pref0=pref(3, F_AUX0)))))
    pk3 = c.add(prog2(track(B_, 3, rws(4, tB, 1, role=3, noise=2, x=24, y=91)), bad=True))                 # role 3: 5 at the SET
    pk17 = c.add(prog2(track(B_, 3, rws(4, tB, 1, role=1, noise=2, x=24, y=91, pref0=pref(0, F_AUX1))), bad=True))   # aux1 from P0: m 0, 5
    up = [(K_CUR, -3), (K_CUR, 0), (K_CUR, 1), (K_CUR, 2)]
    dn = [(K_CUR, -4), (K_CUR, 0), (K_CUR, -1), (K_CUR, 1)]
    s = Seq()
    st = [arm(c), step(tk(1010), msg(bind_list(0, NONE, 8, 0, 16, 1)),
                       msg(bind_set(0, ANY, UP, 0, 1, 0, P, pk, up)), msg(bind_set(1, ANY, DOWN, 0, -1, 0, P, pk, dn)))]
    t = 2000
    for k in range(7):                                                      # UP from 0 to 7: P0 wraps below 0, P3 past 7
        s.fire()
        st += [step(tk(t), inp(RING, UP)), step(tk(t), wake()), step(tk(t + P), wake())]
        t += 3 * P if k % 2 else 9 * P                                      # every other fire lands mid-play (the next fire closes it)
    a = s.fire()
    st += [step(tk(t), inp(RING, DOWN)), step(tk(t), wake()), step(tk(t + P), wake()),
           step(tk(t + P + 10), msg(commit(0, a, 0, 6, pk, (3, 7, 6, 8)))),        # adopts the drawing local
           step(tk(t + 2 * P), wake())]
    t += 10 * P
    b = s.fire()
    st += [step(tk(t), inp(RING, DOWN)), step(tk(t), wake()),
           step(tk(t + 10), msg(discard(0, b, 0, 6))), step(tk(t + P), wake())]
    t += 10 * P
    st += [step(tk(t), msg(bind_set(2, ANY, UP, 0, 1, 0, P, pk3, up))),            # role 3 at the SET: 5
           step(tk(t + 10), msg(bind_set(2, ANY, UP, 0, 1, 0, P, pk17, up)))]      # aux1 = P0 = 0 at the SET: m 0, 5
    vec("v6-rows-bound", st)

    # ===================================================================================================================
    # v6-rows-ask — §8.9 "An ask's rows": an ask's rows bound as list 3 (slot 0, entries 3 and 4, the report-only tap 5)
    # over an area of 4 lines at pitch 20, three rows (the last two lines tall). The row table: the 4 rest lines (a PIECE
    # each), then each row's cursor form (a level-0 FILL of its lines, then a PIECE); the item table each row's top y. ONE
    # program for both entries: a level-0 backdrop and every rest line (m 4, from 0); inside it one ROWS segment of m 1
    # whose first row is P0 (kind 3: the cursor before + the step + 4) at y P1 (kind 1: the item table at c'). Fires down
    # to the last row, an edge past it, back up, an edge past the first; a COMMIT adopts a drawn fire, a DISCARD names a row.
    c = Cache2()
    LN, PT, AX, AY, AW = 4, 20, 40, 200, 300
    tops = [AY, AY + PT, AY + 2 * PT]
    heights = [1, 1, 2]                                                      # each row's lines
    rest_pics = [c.add(image2(120, 12, pattern(120, 12, 801 + k))) for k in range(LN)]
    cur_pics = [c.add(image2(140, 12 + 20 * (heights[k] - 1), pattern(140, 12 + 20 * (heights[k] - 1), 811 + k))) for k in range(3)]
    rest = [c.add(rec_(0, PT, piece_(rest_pics[k], 16, 4))) for k in range(LN)]
    curs = [c.add(rec_(0, PT * heights[k], fill_(0, 0, AW, PT * heights[k], L=0), piece_(cur_pics[k], 4, 4))) for k in range(3)]
    tA = c.add(tab_(rest + curs, pitch=PT))
    items = c.add(b"".join(u16(y_) for y_ in tops) + bytes(2))               # padded to 4 B
    A_ = rect(AX, AY, AW, LN * PT)
    pk = c.add(prog2(track(A_, 0, rws(1, tA, LN, x=AX, y=AY)),
                     track(A_, BD_NONE, rws(1, tA, 1, x=AX, y=AY, pref0=pref(0, F_AUX0), pref1=pref(1, F_Y)))))
    dn = [(K_CUR, 1 + LN), (K_ITEM, 0), (K_ARG, 0), (K_ARG, 0)]
    up = [(K_CUR, -1 + LN), (K_ITEM, 0), (K_ARG, 0), (K_ARG, 0)]
    s = Seq()
    st = [arm(c), step(tk(1010), msg(bind_list(3, items, 3, 0, PT, 1)),
                       msg(bind_set(3, ANY, UP, 3, 1, 0, P, pk, dn)), msg(bind_set(4, ANY, DOWN, 3, -1, 0, P, pk, up)),
                       msg(bind_set(5, RING, TAP, 3, 0, 0, P, NONE)))]
    t = 2000
    for ev in (UP, UP, UP, DOWN, DOWN, DOWN):                                # 0→1→2, the edge at 2; 2→1→0, the edge at 0
        s.fire()                                                             # every matched fire takes an S, an edge too
        st += [step(tk(t), inp(RING, ev)), step(tk(t), wake()), step(tk(t + P), wake())]
        t += 10 * P
    a = s.fire()
    st += [step(tk(t), inp(RING, UP)), step(tk(t), wake()), step(tk(t + P), wake()),
           step(tk(t + P + 10), msg(commit(0, a, 3, 1, pk, (LN + 1, AY + PT, 0, 0))))]   # adopts the drawn notch (0 → 1)
    t += 10 * P
    b = s.fire()
    st += [step(tk(t), inp(RING, UP)), step(tk(t), wake()),
           step(tk(t + 10), msg(discard(0, b, 3, 1))), step(tk(t + P), wake()),       # the phone's row stays 1
           step(tk(t + 20 * P), inp(RING, TAP))]                                       # report-only: a 115, nothing drawn
    vec("v6-rows-ask", st)

    # ===================================================================================================================
    # v6-pulse-* — §8.6 PULSE (mode 26 sub 9, DamageCaps bit 13, flag bit 7): `[26][9] t0 s32 · period u32 · count u16 ·
    # depth s8 · attack u8 · decay u16` (16 B). Each step's `B` is the levels each lens posted; the stock byte is the
    # harness's `brightness` op (50 at reset). Every engine message and wake follows a tick op in its step.
    def arm_p(t, c=None, acquire=True):
        return step(tk(t), *([{"lease": "acquire"}] if acquire else []), flags(FULL5 | PF), page(True), msg(kf), *(writes(c) if c else []))
    def wakes(*ts): return [step(tk(t_), wake()) for t_ in ts]

    # v6-pulse-play — its first engine message is a PULSE (§8.10's host pin); a two-beat schedule (400 ticks a beat, attack
    # 64, decay 128) woken on and off the grid, a late wake that skips grid points, the post rule's E, the end's restore;
    # a PULSE in a batch with a fill; a dip at brightness 100 through its end (its levels, then 100 once) and one at 2
    # that posts nothing; W with a schedule beside a drawing instance; a swell at brightness 90 that asks for more than
    # 100 (100 posted once, then down to 90), the same at 100 (nothing posted); a dip at a stock byte of 1 (the floor's 2,
    # then 1); the limits played: 256 beats with t0 -65,536, woken in the 192nd, in the last and at the end, and two beats
    # of the longest period with t0 65,536. The lease is renewed before each of those two, and T0 stays above tick 0.
    c = Cache2(); fnt, gl, _ = font(c, 801)
    tb = c.add(tab_([c.add(rec_(0, 14, run_(fnt, 2, 0, text(w_)))) for w_ in ("FACE", "BEAD")]))
    pd = c.add(prog2(track(rect(20, 20, 200, 40), 1, rws(6, tb, 2, x=24, y=22, dy=4))))
    st = [arm_p(1000, c), step(tk(2000), msg(pulse(0, 102_400, 2, 10, 64, 128)))]
    st += wakes(2000, 2032, 2050, 2096, 2250, 2416, 2500, 2700, 2800)
    st += [step(tk(3000), msg(batch(fill(rect(300, 300, 40, 20), 5), pulse(0, 102_400, 1, -8, 32, 64))))]
    st += wakes(3032, 3064, 3128, 3200)
    st += [step(tk(4000), {"brightness": 100}), step(tk(4000), msg(pulse(0, 102_400, 1, -20, 64, 64)))]
    st += wakes(4000, 4032, 4064, 4096, 4128, 4160)
    st += [step(tk(5000), {"brightness": 2}), step(tk(5000), msg(pulse(0, 102_400, 1, -25, 64, 64)))]
    st += wakes(5032, 5064, 5128)
    st += [step(tk(6000), {"brightness": 50}), step(tk(6000), msg(pulse(0, 102_400, 3, 15, 100, 200)), msg(play(0, P, pd, 0x7C00)))]
    st += wakes(*[6000 + P * k for k in range(1, 8)], 6300, 6420, 6900, 7300)
    st += [step(tk(8000), {"brightness": 90}), step(tk(8000), msg(pulse(0, 102_400, 1, 25, 64, 128)))]
    st += wakes(8032, 8064, 8096, 8160, 8224)
    st += [step(tk(9000), {"brightness": 100}), step(tk(9000), msg(pulse(0, 102_400, 1, 25, 64, 128)))]
    st += wakes(9032, 9064, 9224)
    st += [step(tk(10_000), {"brightness": 1}), step(tk(10_000), msg(pulse(0, 102_400, 1, -25, 64, 128)))]
    st += wakes(10_032, 10_064, 10_224)
    st += [step(tk(70_000), {"brightness": 50}, {"lease": "acquire"}), step(tk(70_000), msg(pulse(-65_536, 87_807, 256, 25, 32, 192)))]
    st += wakes(*[70_000 + d for d in (0, 128, 160, 21_952, 21_984, 22_176)])
    st += [step(tk(100_000), {"lease": "acquire"}), step(tk(100_000), msg(pulse(65_536, 1_048_576, 2, 25, 32, 192)))]
    st += wakes(*[100_000 + d for d in (65_568, 65_792, 69_664, 69_888)])
    vec("v6-pulse-play", st)

    # v6-pulse-replace — a PULSE that replaces a schedule mid-swell; count 0 mid-swell (the restore at the next wake); a
    # brightness change mid-swell, followed by the next wakes; a stock byte that becomes the posted level, so that the end's
    # wake posts nothing and the mark clears without a post: the byte changed again, the next wake posts nothing.
    st = [arm_p(1000), step(tk(2000), msg(pulse(0, 102_400, 3, 10, 64, 128)))]
    st += wakes(2032, 2064)
    st += [step(tk(2070), msg(pulse(0, 128_000, 2, -15, 32, 64)))]
    st += wakes(2102, 2134)
    st += [step(tk(2140), msg(pulse(0, 0, 0, 0, 0, 0)))]
    st += wakes(2166, 2200)
    st += [step(tk(3000), msg(pulse(0, 102_400, 2, 20, 64, 128)))]
    st += wakes(3064)
    st += [step(tk(3070), {"brightness": 80})]
    st += wakes(3096, 3160, 3200, 3432, 3600)
    st += [step(tk(5000), {"brightness": 50}), step(tk(5000), msg(pulse(0, 102_400, 1, 20, 64, 128)))] + wakes(5064)
    st += [step(tk(5070), {"brightness": 60})] + wakes(5200) + [step(tk(5300), {"brightness": 70})] + wakes(5300)
    vec("v6-pulse-replace", st)

    # v6-pulse-release — §8.6 "every release point clears the schedule": a lapse noticed by a message, FB_RELEASE, a fresh
    # acquire (after a lapse no message noticed), mode 11 — each ends it, and the wake after it posts the restore once with
    # the flags clear; the lapse noticed by a PULSE (refused 3: neither schedule plays); a renewal and a page rebuild's live
    # keyframe mid-schedule end nothing. Each case: a PULSE at T0
    # (attack 64, decay 192, depth 25), a wake in its swell, the act, then wakes where a schedule that plays on posts
    # another level and one that ended posts b.
    def case(T0, act, w=(32,), after=(64, 96)):
        return ([step(tk(T0), msg(pulse(0, 102_400, 10, 25, 64, 192)))] + wakes(*[T0 + d for d in w]) + [act]
                + wakes(*[T0 + d for d in after]))
    st = [arm_p(1000)]
    st += case(2100, step(tk(2140), {"lease": "acquire"}), after=(64, 96, 420))             # a renewal: plays on
    st += case(3100, step(tk(3140), msg(kf)), after=(64, 96, 420))                          # a live keyframe: plays on
    st += case(4100, step(tk(4140), {"lease": "release"}))                                 # FB_RELEASE: ends
    st += [arm_p(5000)]
    st += case(5100, step(tk(5140), msg(bytes([11]))))                                     # mode 11: ends
    st += [arm_p(7000)]
    st += case(96_900, step(tk(97_050), msg(fill(rect(0, 0, 8, 8), 3))), (32, 64), (160, 192))                    # the lapse (7,000 + 90,000) noticed by a message: ends
    st += [arm_p(100_000)]
    st += case(189_900, step(tk(190_050), {"lease": "acquire"}), (32, 64), (160, 192))                           # a fresh acquire after an unnoticed lapse: ends
    st += [arm_p(200_000)]
    st += case(289_900, step(tk(290_050), msg(pulse(0, 102_400, 10, -25, 64, 192))), (32, 64), (160, 192))          # the lapse noticed by a PULSE: 3, ends
    vec("v6-pulse-release", st)

    # v6-pulse-fail — length short and long (1); ENGINE clear and PULSE clear (15); each value at its limit (taken) and
    # one past (12), depth 0 among them and the end bound at 90,000 and 90,001; count 0 with every other field out of
    # range (taken); sub 9 in a self-test step (8); a FLAGS_SET of bit 7 without the lease (status 3); two refused PULSEs
    # mid-swell, one by its depth (12) and one by its length (1), then a disarm: the schedule plays on through all three.
    ok_ = pulse(0, 102_400, 1, 5, 10, 10)
    st = [arm_p(1000), step(tk(2000), msg(bad(ok_[:15]))), step(tk(2010), msg(bad(ok_ + b"\0")))]
    st += [step(tk(2100), flags((FULL5 & ~ENGINE) | PF)), step(tk(2110), msg(ok_)),
           step(tk(2200), flags(FULL5)), step(tk(2210), msg(ok_)), step(tk(2300), flags(FULL5 | PF))]
    lim = ((0, 87_552, 256, 1, 0, 1), (0, 87_552, 257, 1, 0, 1),
           (65_536, 102_400, 1, 5, 10, 10), (65_537, 102_400, 1, 5, 10, 10),
           (-65_536, 102_400, 1, 5, 10, 10), (-65_537, 102_400, 1, 5, 10, 10),
           (0, 87_551, 1, 5, 10, 10), (0, 1_048_576, 1, 5, 10, 10), (0, 1_048_577, 1, 5, 10, 10),
           (0, 102_400, 1, 25, 10, 10), (0, 102_400, 1, -25, 10, 10), (0, 102_400, 1, 26, 10, 10),
           (0, 102_400, 1, -26, 10, 10), (0, 102_400, 1, 0, 10, 10),
           (0, 102_400, 1, 5, 10, 0), (0, 102_400, 1, 5, 200, 200), (0, 102_400, 1, 5, 200, 201),
           (2_100, 102_400, 220, 5, 100, 200), (2_101, 102_400, 220, 5, 100, 200),
           (0x7FFFFFFF, 0, 0, 0, 255, 0))
    st += [step(tk(2400 + 10 * k), msg(pulse(*a_))) for k, a_ in enumerate(lim)]
    st += [step(tk(2700), msg(bytes([16, 0]))), step(tk(2700), msg(bytes([16, 1]) + ok_)), step(tk(2700), msg(bytes([16, 2])))]
    st += [step(tk(2800), {"lease": "release"}), step(tk(2810), flags(PF)), arm_p(2900)]
    st += [step(tk(3000), msg(pulse(0, 102_400, 3, 10, 64, 128)))] + wakes(3032)
    st += [step(tk(3034), msg(pulse(0, 102_400, 3, -26, 64, 128))), step(tk(3036), msg(bad(pulse(0, 102_400, 3, -10, 64, 128) + b"\0")))]
    st += [step(tk(3040), flags(FULL5))] + wakes(3064, 3096, 3432, 3800, 4000)                 # disarmed: it plays on
    vec("v6-pulse-fail", st)

    # v6-pulse-ahead (K5; decisions D84 item 1) — the phone's own swell (attack 32, decay 192) on a period that is no
    # whole number of ticks (157,627 = 615.73). Not every step is a stretch the phone sends: one with t0 -1,900 and one
    # wholly past are legal cases of the contract, for the glasses' side of the comparison. A first beat named AHEAD of the handling with nothing running (t0 > 0: no
    # level before T0); the next stretch naming the beat whose swell has ended (t0 < 0: that swell is not played again);
    # a t0 > 0 that replaces one mid-swell (back to b until its T0, then a dip); a count 0 before a schedule's T0 (nothing
    # ever plays); one that lands after some of its beats, and one whose every swell is past at its handling.
    ph = lambda t0, n, d: pulse(t0, 157_627, n, d, 32, 192)
    st = [arm_p(1000), step(tk(2000), msg(ph(700, 4, 20)))]
    st += wakes(2000, 2400, 2699, 2700, 2732, 2764, 2860, 2924, 2956, 3315, 3340, 3372, 3580, 4547, 4590, 4771, 4803)
    st += [step(tk(4805), msg(ph(-258, 6, 20)))] + wakes(4805, 4840, 5162, 5187, 5219)
    st += [step(tk(5240), msg(ph(300, 3, -20)))] + wakes(5240, 5272, 5540, 5572, 5604, 5764, 5796)
    st += [step(tk(9000), msg(ph(1000, 3, 10)))] + wakes(9000) + [step(tk(9100), msg(pulse(0, 0, 0, 0, 0, 0)))]
    st += wakes(9100, 10_000, 10_032)
    st += [step(tk(12_000), msg(ph(-1_900, 6, -10)))] + wakes(12_000, 12_032, 12_600, 12_632, 12_664)
    st += [step(tk(15_000), msg(ph(-4_000, 2, 25)))] + wakes(15_000, 15_032)
    vec("v6-pulse-ahead", st)

    for vec_ in v:
        vec_["contract"] = 2
        vec_["start"] = "zero"
        vec_["panel"] = True
        vec_["features"] = [FEATURES_C4] + V7_SETS                     # §8.10: every v6 vector carries 0x3dff; §12.13 the §12 builds
    return v

def warp_out(c, H):
    """Warp's out half as `Transitions` builds it (core/…/motion/Transitions.kt: `paths` Effect.WARP, `build`, `timingFor`,
    `tableFor`) at the Select tier's defaults (ShellSettings.kt: selectLength 450, selectFrames 10) over Rect(0, 0, 640, H):
    its ease table (EaseKind.IN, E[j] = 4096·(j + 1)² / n²) at the returned off4, then the program right after it, as
    `build` lays them out. Returns (the table's off4, the program's off4, the steps). ConformanceVectorTest compares the
    bytes with `Transitions.build` (the vector's "warp" key)."""
    import math
    L, frames = 450, 10
    steps = max(1, frames // 2)                                                      # stepsOf
    base_p = min(max(math.floor(L / 2.0 / steps * 1.024 + 0.5), 16), 128)            # unclamped, MOTION_PERIODS 16..128
    ms = 0.5 + (58.8 - 0.5) * (640.0 * H) / (640.0 * 352)                            # WARP_STEP_MS_352, MEASURED_PX
    fit = min(max(math.ceil(math.ceil(ms * 1.024) * 1.10), 16), 128)
    if fit > base_p:
        steps = max(min(steps * 2, math.floor(L * 1.024 / fit)) // 2 * 2, 2) // 2
    n = steps
    tab = c.add(easing([(4096 * (j + 1) * (j + 1)) // (n * n) for j in range(n)]))
    prog = c.add(prog2(track(rect(0, 0, 640, H), BD_NONE, sh(n, w=(640, max(1, 640 // 8)), h=(H, max(1, H // 8)), an=anc(1, 1),
                                                            lvl=(15, 4), ease=TABLE, table=tab)), fl=OWN))
    return tab, prog, n

def vectors_v7(kf, v5):
    """Build C5 stage AK1a (`FIRMWARE.md` §12.13): the v7 inputs of bits 14 and 15 — the vacate and its ramp (§12.2), the
    line profile (§12.3), FLOW (§12.4), the waiting track (§12.8), SHRINK's carry, row profile, 0x11 and quiver (§12.5),
    and the bit-14/15 cases of `v7-order` and `v7-budget` (§12.9; model 3's are AK2's). Every vector carries "panel" and the
    features [0xfdff, 0x1fdff, 0x11fdff, 0x13fdff, 0x3fdff] (a `-c4` vector: [0xdff, 0x3dff], the builds without bit 14). AK1b-1 adds
    BURN (§12.6): `v7-burn`, its fold pair and its cases of `v7-order` and `v7-budget` — the three list the builds with bit 16
    alone ([0x1fdff, 0x11fdff, 0x13fdff, 0x3fdff]: verb 8 is 5 without it) — and `v7-order-c5a`, verb 8 on the builds without bit 16
    ([0xdff, 0x3dff, 0xfdff]). §14's backdrop decay (0x22, bit 20) adds `v7-decay`, its fold pair and `v7-decay-budget`, which
    list the builds with bit 20 ([0x11fdff, 0x13fdff]), and `v7-decay-order`, refusals every build answers 5 (the v7 sets). §13's
    TILES (bit 18) adds `v7-tiles-*` and `v7-tl-*` ([0x17fdff]); LINES (bit 19) `v7-lines-*` and `v7-tiles-overlay` ([0x1ffdff]) and
    `v7-tl-order-c5t`, the verbs refused on the builds without the bit. §8.5's scale (bit 25) adds `v7-rows-scale*` ([0x61ffdff],
    `-c5f` the builds without the bit); its two files with steps that must answer alike carry `v6-rows-pic`'s "same" key. Every
    input, engine message and wake follows a `tick` op in its step; an in-place case is also a "pair" (`-a`
    every step, `-b` folded). `v5` is vectors_v5's output (`v7-shrink-path` replays v5-shrink's inputs).
    AK1aF: every vector carries an "intent" key — one entry for each engine message (modes 26 and 27): its step and op,
    the code it is meant to get ("code": 0 taken, else the refusal's reason) and, for a taken PLAY or PLAY-AFTER, the
    last step of its changed-pixel window ("to"; ConformanceVectorTest fails where such a case changes no pixel of the picture, unless
    the entry says why it is meant to draw nothing: "still"). "to" is the window of that changed-pixel check, not a claim
    about where the program ends (a write inside the program is a step of its own and moves the end past it). Every case
    `plays` runs is seeded first: a one-step program paints the shadow's picture (the keyframe's pattern) over the panel,
    so no case plays into an area the case before it left uniform."""
    v = []
    P = 34                                                        # §5.3's starting period
    SEED_WHY = "the seed: paints the shadow's picture before the next case (no change where the panel already shows it)"
    def writes(c): return [msg(m) for m in c.messages()]
    def em(m, code=0, span=1, still=None):
        """An engine message and its intent (taken, or refused with `code`; a taken case's steps)."""
        o = msg(m); o["_i"] = (code, span, still); return o
    def vec(name, steps, feats=None, intent0=(), **extra):
        intent = list(intent0)
        for i, st_ in enumerate(steps):
            for j, op in enumerate(st_["ops"]):
                if "_i" not in op: continue
                code, span, still = op.pop("_i")
                e = {"step": i, "op": j, "code": code}
                if code == 0 and span: e["to"] = i + span - 1
                if still: e["still"] = still
                intent.append(e)
        named = {(e["step"], e["op"]) for e in intent}
        bare = [(i, j) for i, st_ in enumerate(steps) for j, op in enumerate(st_["ops"])
                if "msg" in op and op["msg"][:2] in ("1a", "1b") and (i, j) not in named]
        assert not bare, f"{name}: engine messages with no intent at (step, op) {bare[:5]}"
        v.append({"name": name, "steps": steps, "contract": 2, "start": "zero", "panel": True,
                  "features": list(V7_SETS if feats is None else feats), "intent": intent, **extra})
    def arm(c, t=1000):
        return step(tk(t), {"lease": "acquire"}, flags(FULL5), page(True), msg(kf), *writes(c))
    def seedp(c):
        """The seed (AK1aF): one step of a track over the whole panel whose backdrop is `new` (§7.2) — the shadow's picture."""
        return c.add(prog2(track(rect(0, 0, 640, 480), BD_NEW, w2(1)), fl=OWN))
    def plays(items, t=2000, tag=0x7100, seed=None, code=0):
        """Each (prog4, T[, P]) played in slot 0 at t (its present draws step 1), then a wake at each later step to T —
        after `seed`'s one step (the shadow's picture over the panel); every PLAY meant to get `code`."""
        st = []
        for i, it in enumerate(items):
            p4, T, Pv = (tuple(it) + ((),))[:3]
            if seed is not None:
                st += [step(tk(t), em(play(0, P, seed, tag + 0x40 + i), still=SEED_WHY))]; t += 50
            st += [step(tk(t), em(play(0, P, p4, tag + i, P=Pv), code, T))] + [step(tk(t + k * P), wake()) for k in range(1, T)]
            t += T * P + 100
        return st, t
    def refused(ok, ms, t, tag=0x7200, codes=None):
        """v5-order's form: each refused message (its code from `codes`), then an accepted PLAY of `ok` (T 4) and a wake at
        its last step."""
        assert codes is not None and len(codes) == len(ms), "every refused message names its code"
        st = []
        for i, m in enumerate(ms):
            st += [step(tk(t), em(m, codes[i]), tk(t + 5), em(play(0, P, ok, tag + i), 0, 2)), step(tk(t + 5 + 3 * P), wake())]
            t += 200
        return st, t
    def after(out, inn, t, late, tag):
        """§12.4, §12.5 the carry: an out half (T 6) in slot 2, its in half (T 6) by PLAY-AFTER in slot 3 — on time (named
        at the out half's step 3) or late (named after the out half's end); a wake at every step of both."""
        k0 = 3 if not late else 7
        st = [step(tk(t), em(play(2, P, out, tag), 0, k0))] + [step(tk(t + k * P), wake()) for k in range(1, k0)]
        st += [step(tk(t + k0 * P - 10), em(play_after(3, P, inn, tag + 1, 2), 0, 11))]
        st += [step(tk(t + k * P), wake()) for k in range(k0, k0 + 10)]
        return st, t + (k0 + 10) * P + 100
    def pair(name, build, T, wakes_b, Pv=(), feats=None):
        """§7.13: the same messages, "-a" waking at every step and "-b" at a few; both end at step T (the "pair" key)."""
        for sfx, wk in (("a", range(1, T)), ("b", wakes_b)):
            c, p_ = build()
            st = [arm(c), step(tk(2000), em(play(0, P, p_, 0x7F01, P=Pv), 0, 1 + len(wk)))] + [step(tk(2000 + k * P), wake()) for k in wk]
            vec(f"{name}-{sfx}", st, feats, pair=name)
    OA, OA_R = rect(100, 60, 300, 200), rect(116, 60, 300, 200)      # even left edges (§12.4)
    DRIP = [0, 4095, 1000, 3000, 500]
    def okp(c): return c.add(prog2(track(rect(0, 400, 300, 40), 2, f2(2, 9), f2(2, 12))))   # T 4: step 1 differs from its end

    # ---------------------------------------------------------------------------------------------------------------
    # v7-vacate — §12.2 "Its low byte v: 0..15 a level, as C3; 0x10 `new` at rest ...; 0x11 `new` attached ... (on PIECES
    # and BURN 0x11 is 12); any other v: 12. Its high byte r: with a level, 0 (12 ...); with 0x10 or 0x11, the ramp's
    # steps, 0 .. n (12 past n)"; "a phone frame written under the in half shows in the vacated part at the in half's next
    # step"; §12.13: the refusal v5-pieces-old and v5-shrink sent with 16 carried with a src no bit defines (0x12).
    c = Cache2(); ok = okp(c); drip = c.add(profile(DRIP)); sd = seedp(c)
    own = lambda *segs, area=OA: c.add(prog2(track(area, BD_NONE, *segs), fl=OWN))
    good = [own(sh(8, w=(300, 0), vacate=VAC_NEW)),                                    # SHRINK rows (the width), 0x10, r 0
            own(sh(8, w=(300, 20), an=anc(0, 2), vacate=VAC_ATT | 8 << 8)),            # the width, anchor right, 0x11, r = n
            own(sh(8, h=(200, 0), an=anc(2), vacate=VAC_ATT | 1 << 8)),                # columns (the height), anchor bottom, r 1
            own(sh(8, w=(300, 0), vacate=5)),                                          # a level: C3's pixels
            own(pc(8, K_OLD, dx=60, vacate=VAC_NEW | 4 << 8)),                         # PIECES uniform (1 × 1, §7.4), r 4
            own(pc(8, K_OLD, grid=(4, 3), model=RADIAL, x=250, y=160, f=(0, 3000), vacate=VAC_NEW | 1 << 8)),   # radial, r 1
            own(pc(8, K_OLD, grid=(1, 8), model=RANDOM, dx=120, vacate=VAC_NEW | 8 << 8)),   # slices (random, 1 × 8), r = n
            own(fl2(8, K_OLD, drip, vacate=VAC_NEW)),                                  # FLOW old, 0x10
            own(fl2(8, K_OLD, drip, vacate=VAC_ATT | 3 << 8))]                         # FLOW old, 0x11, r 3
    st, t = plays([(p_, 8) for p_ in good], seed=sd)
    under = own(sh(8, w=(300, 0), vacate=VAC_NEW | 2 << 8))
    st += [step(tk(t), em(play(0, P, under, 0x7180), 0, 8)), step(tk(t + P), wake()),
           step(tk(t + P + 5), msg(delta(300, 100, 80, 40, 1, pattern(80, 40, 71))))]
    st += [step(tk(t + k * P), wake()) for k in range(2, 8)]; t += 8 * P + 100
    bad = [own(pc(8, K_OLD, dx=60, vacate=VAC_ATT)),                       # 0x11 on PIECES (12)
           own(sh(8, w=(300, 0), an=anc(0, 1), vacate=VAC_ATT)),                       # 0x11 at a centre anchor (12)
           own(sh(8, w=(300, 0), h=(200, 0), vacate=VAC_ATT)),                         # 0x11 with both axes scaled (12)
           own(sh(8, w=(300, 0), vacate=5 | 1 << 8)),                                  # a ramp byte with a level (12)
           own(sh(8, w=(300, 0), vacate=VAC_NEW | 9 << 8)),                            # r past n (12)
           own(fl2(8, K_OLD, drip, vacate=VAC_ATT | 9 << 8)),                          # r past n on FLOW (12)
           own(pc(8, K_OLD, dx=60, vacate=0x12)),                         # §12.13 v5-pieces-old's refusal (12)
           own(sh(8, w=(300, 0), vacate=0x12)),                                        # §12.13 v5-shrink's (12)
           own(fl2(8, K_OLD, drip, vacate=0x12))]                                      # and FLOW's (12)
    s2, t = refused(ok, [play(0, P, b, 0x7190 + i) for i, b in enumerate(bad)], t, codes=[12] * len(bad))
    vec("v7-vacate", [arm(c)] + st + s2)
    def b_vac():
        c = Cache2()
        return c, c.add(prog2(track(OA, BD_NONE, sh(8, w=(300, 0), an=anc(0, 2), vacate=VAC_ATT | 4 << 8, lvl=(15, 9))), fl=OWN))
    pair("v7-vacate-fold", b_vac, 8, (2, 5, 7))

    # ---------------------------------------------------------------------------------------------------------------
    # v7-profile — §12.3 "n u8 (1..128) · 0 u8 · P[n] u16 (each 0..4095) ... n out of range, the reserved byte not 0, an
    # entry above 4095, or the record not inside the cache: 5"; P(λ) = P[0] when n = 1 or NL = 1, else linear; "It is in
    # the instance's read range (a cache write that meets it closes the instance, §5.6)".
    c = Cache2(); ok = okp(c); sd = seedp(c)
    one, two = c.add(profile([300])), c.add(profile([0, 4095]))           # n 1: O = (300·F) >> 12, 50 a step, inside Ha at 1–3
    big = c.add(profile([(k * 4095) // 127 for k in range(128)]))
    lone = c.add(profile([3000, 500]))                                    # NL = 1 reads P[0], never the last entry
    newp = lambda prof4, area=OA, **kw: c.add(prog2(track(area, 2, fl2(6, K_NEW, prof4, **kw)), fl=OWN))
    good = [newp(one), newp(two), newp(big), newp(big, area=rect(100, 60, 40, 200)),    # n 1, 2, 128; n > NL (NL 20)
            newp(lone, area=rect(100, 60, 300, 1), axis=AXIS_H), newp(big, axis=AXIS_H)]   # NL = 1; n 128 over 200 rows
    st, t = plays([(p_, 6) for p_ in good], seed=sd)
    bads = [c.add(profile([0, 4096])), c.add(profile([], n=0)), c.add(profile([0] * 129)), c.add(profile([7], res=1))]
    st += [step(tk(t), msg(cache_write2((16383, bytes([2, 0, 0, 0])))))]; t += 50      # n 2 at a 64 KiB cache's last word
    s2, t = refused(ok, [play(0, P, newp(b), 0x7290 + i) for i, b in enumerate(bads + [16383])], t, codes=[5] * 5)
    cl = newp(two, f=(-4096, 4096))
    s3 = [step(tk(t), em(play(0, P, cl, 0x72A0), 0, 5)), step(tk(t + P), wake()),
          step(tk(t + P + 5), msg(cache_write2((two, profile([0, 4095]))))), step(tk(t + 2 * P), wake()), step(tk(t + 3 * P), wake())]
    vec("v7-profile", [arm(c)] + st + s2 + s3)

    # ---------------------------------------------------------------------------------------------------------------
    # v7-flow-old — §12.4 kind 0: "Ō_λ = min(O_λ, Ha), line λ's picture is the area's first Ha − Ō_λ rows of that line moved
    # down by Ō_λ"; the vacate's three forms; odd Wa (the last line a nibble); per lens; the carry ("f0 > 0 states that the
    # base already holds the lines moved by O at f0"); f1 = 32,767 with P 4,095; §12.9's refusals.
    c = Cache2(); ok = okp(c); sd = seedp(c)
    flat, drip, full = c.add(profile([2048])), c.add(profile(DRIP)), c.add(profile([4095]))
    rise = c.add(easing([300, 1200, 1200, 2600, 3000, 3900, 4000, 4096]))
    fall = c.add(easing([1500, 1200, 3000, 4096]))
    own = lambda *tr, fl=OWN: c.add(prog2(*tr, fl=fl))
    good = [own(track(OA, BD_NONE, fl2(8, K_OLD, flat, f=(0, 400)))),                                # flat, ease 0: O = F/2 → Ha at step 8
            own(track(OA, BD_NONE, fl2(8, K_OLD, drip, f=(0, 240), ease=EASE_OUT, lvl=(15, 6)))),   # a drip, ease 1, G dimming
            own(track(OA, BD_NONE, fl2(8, K_OLD, drip, ease=TABLE, table=rise, vacate=VAC_NEW | 4 << 8))),   # ease 2, 0x10
            own(track(OA, BD_NONE, fl2(8, K_OLD, drip, vacate=VAC_ATT))),                            # 0x11
            own(track(rect(100, 60, 301, 200), BD_NONE, fl2(8, K_OLD, drip, vacate=7))),             # odd Wa, a level
            own(track((OA, OA_R), BD_NONE, fl2(8, K_OLD, drip, vacate=VAC_ATT | 8 << 8))),          # per lens, both edges even
            own(track(OA, BD_NONE, fl2(8, K_OLD, full, f=(0, 300), vacate=VAC_ATT))),               # Ō reaching Ha
            own(track(OA, BD_NONE, fl2(8, K_OLD, full, f=(0, 32767), vacate=VAC_NEW | 8 << 8)))]    # the largest accepted offset, ramped
    st, t = plays([(p_, 8) for p_ in good], seed=sd)
    out = own(track(OA, BD_NONE, fl2(6, K_OLD, drip, f=(0, 1000))))
    inn = own(track(OA, BD_NONE, fl2(6, K_OLD, drip, f=(1000, 4096), vacate=VAC_ATT | 2 << 8)))
    s_, t = after(out, inn, t, False, 0x7310); st += s_
    s_, t = after(out, inn, t, True, 0x7312); st += s_
    one = lambda s, area=OA, fl=OWN: own(track(area, BD_NONE, s), fl=fl)
    bad = [one(fl2(8, K_OLD, drip), area=rect(101, 60, 300, 200)),                    # an odd left edge (12)
           one(fl2(8, K_OLD, drip, f=(2000, 1000))), one(fl2(8, K_OLD, drip, f=(-1, 4096))),   # f1 < f0, f0 < 0 (12)
           one(fl2(8, K_OLD, drip, axis=AXIS_H)), one(fl2(8, K_OLD, drip, lvl=(15, 16))),       # axis H, a level past 15 (12)
           one(fl2(4, K_OLD, drip, ease=TABLE, table=fall)),                         # a falling table (5)
           one(fl2(8, K_OLD, drip, axis=2)), one(fl2(8, K_OLD, drip, opt=1)),        # aux0 bit 1, an opt bit (5)
           own(track(OA, BD_NONE, fl2(8, K_OLD, drip)), track(OA, 3, f2(2, 9))),     # a later track over it (12)
           one(fl2(8, K_OLD, drip), fl=0)]                                             # without OWN (5)
    ms = [play(0, P, b, 0x7390 + i) for i, b in enumerate(bad)] + [bind_set(0, RING, TAP, 0, 0, 0, P, good[0])]   # in a SET (5)
    s2, t = refused(ok, ms, t, codes=[12, 12, 12, 12, 12, 5, 5, 5, 12, 5, 5])
    vec("v7-flow-old", [arm(c)] + st + s2)
    def b_flow():
        c = Cache2(); d_ = c.add(profile(DRIP))
        return c, c.add(prog2(track(OA, BD_NONE, fl2(8, K_OLD, d_, f=(0, 240), ease=EASE_OUT, vacate=VAC_ATT | 3 << 8, lvl=(15, 10))), fl=OWN))
    pair("v7-flow-old-fold", b_flow, 8, (2, 5, 7))

    # ---------------------------------------------------------------------------------------------------------------
    # v7-flow-new — §12.4 kind 4: "the shadow's lines drawn displaced by O_λ through make_lut(lvl(t)) ... a pixel whose source
    # lies outside the area is not drawn (the backdrop shows). F may take any value"; §12.15 an offset kept in 2 bytes is
    # saturated and draws the same pixels; `src` not 0 (12).
    c = Cache2(); ok = okp(c); sd = seedp(c)
    drip, hump, full = c.add(profile(DRIP)), c.add(profile([0, 4095, 0])), c.add(profile([4095]))
    osc = c.add(easing([2048, 4096, 2048, 0, -2048, 0, 2048, 4096]))
    wide = c.add(easing([8192, -8192, 8192, 4096]))
    near = c.add(easing([8192, 8200, 6144, 4096]))     # f (0, 32767), P 4095: O 65,518, 65,581, 49,139, 32,759 — s16 −18, 45, …
    nw = lambda *tr: c.add(prog2(*tr, fl=OWN))
    good = [(nw(track(OA, 3, fl2(8, K_NEW, drip, f=(-2048, 2048), ease=TABLE, table=osc))), 8),                # axis V, signed offsets
            (nw(track(OA, 3, fl2(8, K_NEW, drip, f=(-2048, 2048), lvl=(0, 15)))), 8),       # the level ramp (a signed ease takes it past 0..15: 12)
            (nw(track(OA, 3, fl2(8, K_NEW, hump, f=(-4096, 4096), ease=TABLE, table=osc, axis=AXIS_H))), 8),     # axis H
            (nw(track((OA, OA_R), 5, fl2(8, K_NEW, drip, lvl=(15, 8)))), 8),                                     # per lens
            (nw(track(OA, 3, fl2(4, K_NEW, full, f=(-32768, 32767), ease=TABLE, table=wide))), 4),              # F past s16, O saturated
            (nw(track(OA, 3, fl2(4, K_NEW, full, f=(-32768, 32767), ease=TABLE, table=wide, axis=AXIS_H))), 4),
            (nw(track(OA, 3, fl2(4, K_NEW, full, f=(0, 32767), ease=TABLE, table=near))), 4)]                 # saturated, not wrapped
    st, t = plays(good, seed=sd)
    s2, t = refused(ok, [play(0, P, nw(track(OA, 3, fl2(8, K_NEW, drip, vacate=1))), 0x7490)], t, codes=[12])   # src not 0 (12)
    vec("v7-flow-new", [arm(c)] + st + s2)

    # ---------------------------------------------------------------------------------------------------------------
    # v7-after — §12.8 "a later track that meets, by the box, an in-place track that moves pixels, and whose segments begin
    # with WAITs whose steps, after substitution, sum to at least s_e ... paints nothing ... at instance steps 1 .. s_e";
    # "each such program is refused 12" on C3/C4 (`v7-after-c4`).
    def after_progs(c, with_new=True):
        d_ = c.add(profile(DRIP))
        prg = lambda ip, later: c.add(prog2(track(OA, BD_NONE, *ip), track(OA, 5, *later), fl=OWN))
        so = [w2(2), sh(4, w=(300, 0))]                                       # s_e 2 + 4
        po = [pc(6, K_OLD, dx=60, vacate=3)]                     # s_e 6
        fo = [fl2(6, K_OLD, d_)]                                              # s_e 6
        later = lambda n: [w2(n), f2(2, 12)]
        good = [prg(so, later(6)), prg(po, later(6)), prg(so, [w2(3), w2(3), f2(2, 9)])]
        bad = [prg(so, later(5)), prg(po, later(5))]
        if with_new:
            good += [prg(fo, later(6)), prg([w2(2), sh(4, w=(300, 0), vacate=VAC_NEW | 4 << 8)], later(6)),
                     c.add(prog2(track(OA, BD_NONE, *so), track(rect(300, 60, 200, 200), 5, *later(6)), fl=OWN))]   # §7.2's subject: backdrop none only
            bad += [prg(fo, later(5))]
        sub = prg(so, [w2(1, pref0=pref(0, F_STEPS)), f2(2, 12)])            # s_e reached by a substituted WAIT (pref 13)
        return good, bad, sub
    # `v7-after-c4` keeps the builds without bit 14: each waiting program it plays is refused 12 there and taken with bit 14
    for name, feats, wn in (("v7-after", None, True), ("v7-after-c4", [FEATURES_C3, FEATURES_C4], False)):
        c = Cache2(); ok = okp(c); sd = seedp(c)
        good, bad, sub = after_progs(c, wn)
        st, t = plays([(p_, 8) for p_ in good] + [(sub, 8, (6,))], seed=sd, code=0 if wn else 12)   # C3/C4: each waiting program 12
        s2, t = refused(ok, [play(0, P, b, 0x7590 + i) for i, b in enumerate(bad)] + [play(0, P, sub, 0x759F, P=(5,))], t,
                        codes=[12] * (len(bad) + 1))
        vec(name, [arm(c)] + st + s2, feats=feats)
    def b_after():
        c = Cache2()
        return c, c.add(prog2(track(OA, BD_NONE, w2(2), sh(4, w=(300, 0), an=anc(0, 2), vacate=VAC_ATT)),
                              track(rect(140, 100, 200, 120), 6, w2(6), f2(2, 11)), fl=OWN))   # inside: a waiting track paints not its whole area
    pair("v7-after-fold", b_after, 8, (3, 6, 7))

    # ---------------------------------------------------------------------------------------------------------------
    # v7-shrink-path — §12.5 "the fork's runner runs every `v5-shrink` vector, Warp's out half and `v7-shrink-path` twice":
    # v5-shrink's inputs (its src 16 now §12.2's 0x10), then two-axis SHRINKs at the four heights (full width, READING: for
    # Warp's out half), odd l and odd Wa at every anchor, W = 1 and Wa − 1, G dimming.
    import copy
    st = copy.deepcopy(next(x for x in v5 if x["name"] == "v5-shrink")["steps"])
    for s_ in st: s_["expect"] = {}
    t = max(op["tick"] for s_ in st for op in s_["ops"] if "tick" in op) + 1000
    # the replayed steps' intents: v5-shrink's own answers as the C filled them (C4), but its `src` 16 case, now §12.2's
    # 0x10 and taken (the fill: drawn one step, closed by the next acquire)
    shr = json.loads((OUT / "v5-shrink.json").read_text())
    assert [x["ops"] for x in shr["steps"]] == [x["ops"] for x in st], "v5-shrink's committed inputs are the generator's"
    rintent = []
    for i, x in enumerate(shr["steps"]):
        k = 0
        for j, op in enumerate(x["ops"]):
            if "msg" not in op: continue
            rc, ref = x["expect"]["rc"]["L"][k], x["expect"]["ref"]["L"]; k += 1
            if op["msg"][:2] not in ("1a", "1b"): continue
            code = 0 if rc == 0 else ref[1]
            if i == 53: assert code == 12; code = 0                  # §12.13: "src 16 now §12.2's 0x10"
            rintent.append({"step": i, "op": j, "code": code})
    c = Cache2(); sd = seedp(c)
    own = lambda area, s: c.add(prog2(track(area, BD_NONE, s), fl=OWN))
    warp, items = [], []
    for H in (288, 352, 416, 480):
        at4, p4, n = warp_out(c, H)
        warp.append([H, at4, p4]); items.append((p4, n))
    items += [(own(rect(101, 61, 301, 201), sh(6, w=(301, 1) if (va + ha) % 2 == 0 else (301, 300),
                                               h=(201, 200) if va % 2 == 0 else (201, 1), an=anc(va, ha), lvl=(15, 4))), 6)
              for va in range(3) for ha in range(3)]
    s_, t2 = plays(items, t + 100, seed=sd)
    st += [step(tk(t), {"lease": "acquire"}, flags(FULL5), msg(kf), *writes(c))] + s_
    vec("v7-shrink-path", st, intent0=rintent, warp=warp)

    # ---------------------------------------------------------------------------------------------------------------
    # v7-shrink-profile — §12.5 "W_r = min(Wa, W + ((W·P(r) + 2048) >> 12))"; the carry ("At instance step 0 the size is the
    # segment's own at j = 0"); 0x11 "A_r = W_r(k) + J"; the quiver "J = dxL when c is odd, else 0; at every other step 0";
    # §12.9's SHRINK refusals.
    c = Cache2(); ok = okp(c); sd = seedp(c)
    bell, ramp = c.add(profile([0, 1000, 3000, 4095, 3000, 1000, 0])), c.add(profile([0, 4095]))
    q = c.add(easing([500, 500, 1500, 1500, 1500, 2500, 2500, 2500, 2500, 4096]))   # flat runs of 1, 2 and 3 steps
    own = lambda *tr: c.add(prog2(*tr, fl=OWN))
    one = lambda s, area=OA: own(track(area, BD_NONE, s))
    items = [(one(sh(8, w=(300, 0), opt=SH_PROFILE, aux0=bell)), 8),                                  # a bell; W → 0
             (one(sh(8, w=(300, 150), opt=SH_PROFILE, aux0=ramp, lvl=(15, 9))), 8),                   # a ramp; the clamp at Wa
             (one(sh(8, w=(300, 0), opt=SH_PROFILE, aux0=bell, vacate=VAC_ATT)), 8),                  # 0x11 left, the bowing edge
             (one(sh(8, w=(300, 0), an=anc(0, 2), opt=SH_PROFILE, aux0=bell, vacate=VAC_ATT | 4 << 8)), 8),   # right
             (one(sh(8, h=(200, 0), vacate=VAC_ATT)), 8),                                             # 0x11 on the height (top)
             (one(sh(8, h=(200, 10), an=anc(2), vacate=VAC_ATT, dxL=7)), 8),                          # bottom, dxL with no flat run
             (one(sh(10, w=(300, 0), ease=TABLE, table=q, vacate=VAC_ATT, dxL=5)), 10),                # the quiver
             (one(sh(10, w=(300, 0), ease=TABLE, table=q, vacate=VAC_ATT)), 10),                       # dxL 0
             (own(track(OA, BD_NONE, w2(2), sh(10, w=(300, 0), ease=TABLE, table=q, an=anc(0, 2), vacate=VAC_ATT, dxL=63,
                                                opt=SH_PROFILE, aux0=ramp)), track(rect(0, 400, 200, 40), 2, f2(14, 6))), 14)]   # outside its steps
    st, t = plays(items, seed=sd)
    out = one(sh(6, w=(300, 150), opt=SH_PROFILE, aux0=bell))
    inn = one(sh(6, w=(150, 0), opt=SH_CARRY | SH_PROFILE, aux0=bell, vacate=VAC_ATT | 2 << 8))
    s_, t = after(out, inn, t, False, 0x7610); st += s_
    s_, t = after(out, inn, t, True, 0x7612); st += s_
    bad = [one(sh(8, h=(200, 0), opt=SH_PROFILE, aux0=bell)),                       # a profile with the height scaled (12)
           one(sh(8, opt=SH_PROFILE, aux0=bell)),                                   # with the width unscaled (12)
           one(sh(8, w=(300, 0), vacate=VAC_ATT, dxL=64)),                          # dxL 64 (12)
           one(sh(8, w=(300, 0), vacate=VAC_NEW, dxL=2)),                           # dxL without 0x11 (12)
           own(track((OA, OA_R), BD_NONE, sh(8, w=(300, 0), vacate=VAC_ATT, dxL=2, dxR=2))),   # dxR on a per-lens track (12)
           one(sh(8, w=(300, 0), opt=4)), one(sh(8, w=(300, 0), opt=0x80)),         # opt bits 2–7 (5)
           one(sh(8, w=(300, 0), aux0=bell))]                                       # aux0 without opt bit 1 (5)
    s2, t = refused(ok, [play(0, P, b, 0x7690 + i) for i, b in enumerate(bad)], t, codes=[12, 12, 12, 12, 12, 5, 5, 5])
    vec("v7-shrink-profile", [arm(c)] + st + s2)
    def b_quiver():
        c = Cache2(); q_ = c.add(easing([500, 500, 1500, 1500, 1500, 2500, 2500, 2500, 2500, 4096])); r_ = c.add(profile([0, 4095]))
        return c, c.add(prog2(track(OA, BD_NONE, sh(10, w=(300, 0), ease=TABLE, table=q_, vacate=VAC_ATT, dxL=5, opt=SH_PROFILE,
                                                      aux0=r_)), fl=OWN))
    pair("v7-shrink-profile-fold", b_quiver, 10, (2, 4, 6, 9))

    # ---------------------------------------------------------------------------------------------------------------
    # v7-burn — §12.6 the five bands ("below when d < h_λ − S ... scorch ... flame ... char ... above: not painted — the panel
    # keeps what the instance found there"); "T_κ = H3(σ, κ, φ) mod (Tmax + 1)", φ = ⌊j / fl⌋; the embers' density; the carry
    # (y = the out half's y + dy); the below source; §7.2's exception with one BURN, 2 with two; §12.15 h saturated; §12.9's
    # refusals.
    c = Cache2(); ok = okp(c); sd = seedp(c)
    rag, one_, full = c.add(profile([0, 16, 5, 12, 2, 9])), c.add(profile([7])), c.add(profile([4095]))
    rise = c.add(easing([300, 1200, 1200, 2600, 3000, 3900, 4000, 4096]))
    fall = c.add(easing([1500, 1200, 3000, 4096]))
    sat = c.add(easing([0, 500, 3591, 4096]))     # y = dy = 32,767, R 4,095: h 36,862, 40,862, 65,589, 69,629 — kept in 16 bits unsaturated 53 at step 3, 4,093 at step 4
    own = lambda *tr, fl=OWN: c.add(prog2(*tr, fl=fl))
    one = lambda *segs, area=OA, bd=BD_NONE, fl=OWN: own(track(area, bd, *segs), fl=fl)
    fire = dict(tmax=40, kw=8, s=8, fl=2, dens=24)                                    # Fire's own values (MOTION.md, the pack)
    good = [(one(bn(8, rag, dy=200, **fire)), 8),                                     # the five bands over the panel, to a burnt area
            (one(bn(8, rag, dy=100, seed=0x1234, opt=0x80, **fire)), 8),              # the seed mixed with the tag
            (one(bn(8, rag, dy=100, tmax=30, kw=8, s=30, fl=1, dens=0)), 8),          # density 0: no ember; a new flame a step
            (one(bn(8, rag, dy=100, tmax=30, kw=8, s=30, fl=1, dens=255)), 8),        # density 255: an ember but where the hash's byte is 255
            (one(bn(8, rag, dy=100, tmax=30, kw=8, s=8, fl=3, dens=128)), 8),         # φ 0, 0, 1, 1, 1, 2, 2, 2: two boundaries
            (one(bn(8, rag, dy=100, tmax=0, kw=0, s=8, dens=24)), 8),                 # Tmax 0: no flame, no char (kw 0 is taken)
            (one(bn(8, rag, dy=100, tmax=40, kw=8, s=0, fl=2, dens=255)), 8),         # S 0: no scorch
            (one(bn(8, one_, dy=100, tmax=40, kw=1, s=8, fl=2, dens=24)), 8),         # a knot every pair; an edge of one entry
            (one(bn(8, rag, dy=100, tmax=255, kw=200, s=255, fl=2, dens=24)), 8),     # kw past NL (150): one ramp from knot 0 to knot 1; S past h
            (one(bn(8, rag, dy=100, below=VAC_NEW | 4 << 8, **fire)), 8),             # the below 0x10 with a ramp of 4
            (one(bn(8, rag, y=20, dy=100, ease=TABLE, table=rise, below=9, **fire)), 8),   # y 20, a level, a table with a flat step
            (own(track((OA, OA_R), BD_NONE, bn(8, rag, dy=100, below=VAC_NEW, **fire))), 8),   # per lens, both edges even
            (one(bn(8, rag, dy=100, hot=14, tip=2, scorch=4, ember=12, char=3, **fire), area=rect(100, 60, 301, 200)), 8),   # odd Wa: the last line a nibble
            (one(bn(4, full, y=32767, dy=32767, ease=TABLE, table=sat, below=6, **fire)), 4),   # the largest h: all below at every step
            (one(w2(2), bn(6, rag, y=30, dy=60, **fire)), 8),                         # WAITs first: the state at j = 0 (φ 0, h = y + R)
            (one(bn(4, rag, dy=60, **fire), bn(4, rag, y=60, dy=60, **fire), bd=4), 8),   # two BURNs over a level backdrop
            (own(track(OA, BD_NONE, bn(8, rag, dy=100, **fire)), track(rect(120, 80, 60, 160), 5, f2(8, 12))), 8),   # a later track over it (§7.2's: taken)
            (own(track(OA, BD_NONE, sh(4, w=(300, 0), vacate=2)), track(OA, BD_NONE, w2(4), bn(4, rag, dy=100, **fire))), 8)]   # BURN in a waiting track (§12.8): it lies inside the in-place track, so it is taken with or without §12.6's exception
    st, t = plays(good, seed=sd)
    under = one(bn(8, rag, y=60, dy=100, below=VAC_NEW | 2 << 8, **fire))             # a phone frame under the fire shows below it
    st += [step(tk(t), em(play(0, P, under, 0x7490), 0, 8)), step(tk(t + P), wake()),
           step(tk(t + P + 5), msg(delta(300, 200, 80, 40, 1, pattern(80, 40, 72))))]
    st += [step(tk(t + k * P), wake()) for k in range(2, 8)]; t += 8 * P + 100
    out = one(bn(6, rag, dy=90, below=2, **fire))
    inn = one(bn(6, rag, y=90, dy=150, below=VAC_NEW | 2 << 8, **fire))
    s_, t = after(out, inn, t, False, 0x74A0); st += s_
    s_, t = after(out, inn, t, True, 0x74A2); st += s_
    b1 = lambda **kw: one(bn(8, rag, **{**dict(dy=100, **fire), **kw}))
    bad = [(b1(kind=1), 5), (one(bn(8, rag, dy=100, **fire), bd=3, fl=0), 5),                                   # kind 1, without OWN
           (one(bn(4, rag, dy=100, ease=TABLE, table=fall, **fire)), 5), (one(bn(4, rag, dy=100, ease=TABLE, table=fall, **fire), bd=3), 5),   # a falling table, over the panel and over a level
           (b1(w1=0x1000), 5), (b1(w1=0x8000), 5), (b1(opt=1), 5), (b1(opt=0x40), 5),                           # w1 bits 12 and 15, opt bits 0 and 6
           (b1(below=VAC_ATT), 12), (b1(below=5 | 1 << 8), 12), (b1(below=VAC_NEW | 9 << 8), 12),                # 0x11, a level with a ramp byte, r past n
           (b1(fl=0), 12), (b1(tmax=1, kw=0), 12), (b1(y=-1), 12), (b1(dy=-1), 12),                             # fl 0, kw 0 with a tongue, y and dy below 0
           (one(bn(8, rag, dy=100, **fire), area=rect(101, 60, 300, 200)), 12),                                  # an odd left edge
           (own(track((OA, rect(117, 60, 300, 200)), BD_NONE, bn(8, rag, dy=100, **fire))), 12),                 # on RIGHT alone
           (one(bn(4, rag, dy=60, **fire), bn(4, rag, y=60, dy=60, **fire)), 2),                                 # two BURNs over the panel
           (one(bn(4, rag, dy=60, **fire), r2(4, 0, K_LEVEL, 100, 60, src=5, w=300, h=200)), 2)]                 # a BURN and a REVEAL
    ms = [play(0, P, b, 0x74C0 + i) for i, (b, _) in enumerate(bad)] + [bind_set(0, RING, TAP, 0, 0, 0, P, bad[1][0])]   # BURN in a SET, by a program that is not OWN (5)
    s2, t = refused(ok, ms, t, codes=[k for _, k in bad] + [5])
    vec("v7-burn", [arm(c)] + st + s2, feats=V7_BURN_SETS)
    def b_burn():
        c = Cache2(); r_ = c.add(profile([0, 16, 5, 12, 2, 9]))
        return c, c.add(prog2(track(OA, BD_NONE, bn(8, r_, y=10, dy=150, ease=EASE_OUT, below=VAC_NEW | 4 << 8, seed=7, opt=0x80, **fire)), fl=OWN))
    pair("v7-burn-fold", b_burn, 8, (2, 5, 7), feats=V7_BURN_SETS)

    # v7-table-close — pins §5.4's table rule after substitution and §5.6's entry-by-entry close:
    # §5.4 "the table's n must equal the steps, else 5", every check after substitution — a BURN and a PIECES (layer new,
    # stagger 0: no stagger, §7.4) whose steps a parameter sets, each against its table of 4: P0 = 4 taken, 0 and 256 (its
    # low byte 0) and 3 refused 5; and §5.6 one cache write closing two drawing instances, entry by entry (within an
    # entry the slots ascending): its first entry meets slot 3's program and its second slot 1's, then the entries the
    # other way round, then one entry meeting both — RIGHT's two notify bodies numbered in the entries' order and sent
    # lowest slot first (§5.6, §5.8).
    c = Cache2(); ok = okp(c); sd = seedp(c)
    rag, t4 = c.add(profile([0, 16, 5, 12, 2, 9])), c.add(easing([600, 1800, 3000, 4096]))
    by_p = dict(ease=TABLE, table=t4, pref0=pref(0, F_STEPS))
    burn_p = c.add(prog2(track(OA, BD_NONE, bn(4, rag, dy=100, **by_p, **fire)), fl=OWN))
    pcs_p = c.add(prog2(track(OA, 3, pc(4, K_NEW, grid=(4, 4), model=RADIAL, x=250, y=160, f=(4096, 0), lvl=(4, 15), **by_p)), fl=OWN))
    st, t = plays([(burn_p, 4, (4,)), (pcs_p, 4, (4,))], seed=sd)
    s2, t = refused(ok, [play(0, P, p_, 0x7520 + 2 * i + j, P=(v,)) for i, p_ in enumerate((burn_p, pcs_p)) for j, v in enumerate((0, 256, 3))],
                    t, tag=0x7540, codes=[5] * 6)
    st += s2
    lo_rec, hi_rec = prog2(track(rect(0, 300, 200, 40), 2, *[f2(1, v) for v in (9, 12, 5, 14, 7, 11, 3, 13)])), \
        prog2(track(rect(300, 300, 200, 40), 3, *[f2(1, v) for v in (8, 13, 4, 15, 6, 10, 2, 12)]))
    lo, hi = c.add(lo_rec), c.add(hi_rec)
    for k, entries in enumerate([((hi, hi_rec[:4]), (lo, lo_rec[:4])), ((lo, lo_rec[:4]), (hi, hi_rec[:4])), None]):
        if entries is None:                                       # one entry over both records (they lie one after the other)
            a, b_ = min(lo, hi), max(lo, hi)
            entries = ((a, bytes(c.buf[a * 4:b_ * 4 + 4])),)
        st += [step(tk(t), em(play(1, P, lo, 0x7560 + 2 * k), 0, 2)), step(tk(t + 5), em(play(3, P, hi, 0x7561 + 2 * k), 0, 2)),
               step(tk(t + P), wake()), step(tk(t + P + 10), msg(cache_write2(*entries))), step(tk(t + 2 * P), wake())]
        t += 4 * P + 100
    vec("v7-table-close", [arm(c)] + st, feats=V7_BURN_SETS)

    # ---------------------------------------------------------------------------------------------------------------
    # v7-order (bits 14 and 15, and AK1b-1's BURN; AK2 appends model 3's) — §12.9 "each new check at its place": the walk (5)
    # before areas (2) before the none-backdrop rule (2) before the values (12); every unused field of FLOW (5; xR and dxR
    # on a per-lens track, where a rule reads them). `v7-order-c4`: verb 7, SHRINK's bit-15 fields and 0x10 on the builds
    # without bit 14 (5, 5, 12) and the waiting track (12). BURN: the edge's record (5), the context (5), kind and the ease (5)
    # and w1's reserved bits (5) each before a later group's fault; `v7-order-c5a`: verb 8 without bit 16 (5).
    c = Cache2(); ok = okp(c); drip = c.add(profile(DRIP)); zero = c.add(profile([], n=0))
    nw = lambda s, area=OA, bd=3, fl=OWN: c.add(prog2(track(area, bd, s), fl=fl))
    off = rect(600, 60, 100, 200)                                                    # past the panel's right edge (2)
    ms = [nw(fl2(8, K_NEW, zero), area=off),                                          # the profile (5) before areas (2)
          nw(fl2(8, K_NEW, drip, f=(0, 4096), vacate=1), area=rect(601, 60, 100, 200)),   # areas (2) before values (12)
          nw(fl2(8, K_NEW, drip, vacate=1), bd=BD_NONE),                              # the none rule (2) before values (12)
          nw(fl2(8, K_OLD, drip, f=(2000, 1000)), bd=BD_NONE, fl=0),                  # the context (5) before values (12)
          nw(fl2(8, 1, drip, vacate=1))]                                              # kind 1 (5) before values (12)
    ms += [nw(fl2(8, K_NEW, drip, **{k: 2})) for k in ("xL", "y", "dxL", "dy", "h0", "aux1", "opt")]   # unused fields (5)
    ms += [c.add(prog2(track((OA, OA_R), 3, fl2(8, K_NEW, drip, **{k: 2})), fl=OWN)) for k in ("xR", "dxR")]
    ms += [nw(fl2(8, K_NEW, drip, axis=0x8000))]                                      # aux0 bit 15 (5)
    codes = [5, 2, 2, 5, 5] + [5] * 10
    fall = c.add(easing([1500, 1200, 3000, 4096]))
    fire = dict(dy=100, tmax=40, kw=8, s=8, fl=2)
    ms += [nw(bn(8, zero, **fire), area=off),                                         # the edge (5) before areas (2)
           nw(bn(4, drip, ease=TABLE, table=fall, **fire), area=off),                 # the ease (5) before areas (2)
           nw(bn(8, drip, **{**fire, "fl": 0}), area=off),                            # areas (2) before values (12)
           c.add(prog2(track(OA, BD_NONE, bn(4, drip, **{**fire, "fl": 0}), bn(4, drip, **fire)), fl=OWN)),   # the none rule (2) before values (12)
           nw(bn(8, drip, **{**fire, "y": -1}), fl=0),                                # the context (5) before values (12)
           nw(bn(8, drip, kind=1, **{**fire, "y": -1})),                              # kind 1 (5) before values (12)
           nw(bn(8, drip, w1=0x1000, **{**fire, "y": -1}))]                           # w1 bit 12 (5) before values (12)
    ms += [nw(bn(8, drip, **fire, **{k: 2})) for k in ("xL", "dxL", "lvl0", "lvl1", "anchor", "opt")]   # BURN's unused fields (5)
    ms += [c.add(prog2(track((OA, OA_R), 3, bn(8, drip, **fire, **{k: 2})), fl=OWN)) for k in ("xR", "dxR")]
    codes += [5, 5, 2, 2, 5, 5, 5] + [5] * 8
    s2, t = refused(ok, [play(0, P, m_, 0x7790 + i) for i, m_ in enumerate(ms)], 2000, codes=codes)
    vec("v7-order", [arm(c)] + s2, feats=V7_BURN_SETS)
    c = Cache2(); ok = okp(c); drip = c.add(profile(DRIP))
    ms = [nw(fl2(8, K_NEW, drip)), nw(sh(8, w=(300, 0), opt=SH_CARRY), bd=BD_NONE),   # verb 7, opt bit 0 (5)
          nw(sh(8, w=(300, 0), opt=SH_PROFILE, aux0=drip), bd=BD_NONE),               # opt bit 1, aux0 (5)
          nw(sh(8, w=(300, 0), vacate=VAC_ATT, dxL=2), bd=BD_NONE),                   # dxL (5)
          nw(sh(8, w=(300, 0), vacate=VAC_NEW), bd=BD_NONE),                          # 0x10 (12)
          c.add(prog2(track(OA, BD_NONE, sh(8, w=(300, 0))), track(OA, 5, w2(8), f2(2, 12)), fl=OWN))]   # a waiting track (12)
    s2, t = refused(ok, [play(0, P, m_, 0x77A0 + i) for i, m_ in enumerate(ms)], 2000, codes=[5, 5, 5, 5, 12, 12])
    vec("v7-order-c4", [arm(c)] + s2, feats=[FEATURES_C3, FEATURES_C4])   # the builds without bit 14: each value is one bit 14 defines
    c = Cache2(); ok = okp(c); drip = c.add(profile(DRIP))                             # verb 8 without bit 16 (5), over the panel and over a level
    ms = [nw(bn(8, drip, dy=100, tmax=40, kw=8, s=8, fl=2), bd=bd) for bd in (BD_NONE, 3)]
    s2, t = refused(ok, [play(0, P, m_, 0x77B0 + i) for i, m_ in enumerate(ms)], 2000, codes=[5, 5])
    vec("v7-order-c5a", [arm(c)] + s2, feats=[FEATURES_C3, FEATURES_C4, FEATURES_C5A])   # the builds without bit 16: verb 8 is 5 there alone

    # ---------------------------------------------------------------------------------------------------------------
    # v7-budget (bits 14 and 15, and AK1b-1's BURN; AK2 appends model 3's) — §12.9 "FLOW (either kind): 3·A + 64·NL; SHRINK ...
    # 64·Ha more with a profile"; BURN "3·A + 10·Wa·min(S + Tmax, Ha) + 64·(NL + ⌈NL / kw⌉ + 1) (kw read as 1 when Tmax is
    # 0)"; "A, Wa and Ha the larger lens's": each term in a program of exactly 8,000,000 (taken)
    # and 8,000,001 (12), the in-place tracks over the top 120 rows and the fillers below them (v5-budget's construction).
    from itertools import combinations_with_replacement
    c = Cache2(); M = {}
    prof = c.add(profile([0, 4095]))
    TOP = rect(0, 0, 640, 120)
    def exact(verb, region=(0, 120, 640, 360)):
        l0, t0, Wr, Hr = region
        R = lambda w, h: rect(l0, t0, w, h)
        segs = (dnew(4, l0, t0, w0=Wr // 2, w1=Wr), f2(4, 6), w2(4))
        opts = [track(R(Wr, hh), 2, segs[k]) for hh in sorted({Hr, max(1, Hr // 2), max(1, Hr // 4)}) for k in range(3)]
        unit = lambda tr: pcost(c, prog2(tr, fl=OWN, reg=False), memo=M)
        opts = sorted(((unit(o), o) for o in opts), key=lambda x: -x[0])
        base = pcost(c, prog2(*verb, fl=OWN, reg=False), memo=M)
        out = []
        for target in (CAP, CAP + 1):
            rest, pair_max = target - base, Wr * Hr + Wr + 2048
            hit = next(cb for n in range(0, 7 - len(verb)) for cb in combinations_with_replacement(opts, n)
                       if 2050 <= rest - sum(u for u, _ in cb) <= pair_max)
            tr = list(verb) + [o for _, o in hit]
            r = rest - sum(u for u, _ in hit) - 2048
            h1 = next(h for h in range(Hr, 0, -1) if 1 <= r - min(Wr, (r - 1) // h) * h <= Wr and (r - 1) // h >= 1)
            w1 = min(Wr, (r - 1) // h1)
            tr += [track(R(w1, h1), 1, segs[2]), track(R(r - w1 * h1, 1), 1, segs[2])]
            assert len(tr) <= 8, f"{len(tr)} tracks"
            rec = prog2(*tr, fl=OWN)
            assert pcost(c, rec, memo=M) == target, (target, pcost(c, rec, memo=M))
            out.append(c.add(rec))
        return out
    cases = [[track(TOP, BD_NONE, fl2(4, K_OLD, prof))],                                    # FLOW old: 3·A + 64·(Wa + 1 >> 1)
             [track(TOP, 2, fl2(4, K_NEW, prof, axis=AXIS_H))],                             # FLOW new, axis H: 3·A + 64·Ha
             [track((rect(0, 0, 600, 120), rect(40, 0, 600, 120)), 2, fl2(4, K_NEW, prof))], # per lens, one size (§7.2; READING)
             [track(TOP, BD_NONE, sh(4, w=(640, 100), opt=SH_PROFILE, aux0=prof))],        # SHRINK, a profile: 13·A + 64·Ha
             [track(TOP, BD_NONE, bn(4, prof, dy=60, tmax=40, kw=7, s=8))],                  # BURN: S + Tmax 48 of 120 rows, ⌈320 / 7⌉ 46
             [track(TOP, BD_NONE, bn(4, prof, dy=60, tmax=100, kw=255, s=100))],             # S + Tmax 200, held to Ha
             [track(rect(0, 0, 639, 120), BD_NONE, bn(4, prof, dy=60, tmax=0, kw=9, s=8))]]  # an odd Wa (NL 320); Tmax 0: kw read as 1
    items = [o for cs in cases for o in exact(cs)]
    sd = seedp(c)
    st = []; t = 2000
    for i in range(0, len(items), 2):                                # (CAP taken, CAP + 1 refused 12) a case
        s_, t = plays([(items[i], 4)], t, 0x7800 + i, seed=sd); st += s_
        s_, t = plays([(items[i + 1], 4)], t, 0x7801 + i, code=12); st += s_
    vec("v7-budget", [arm(c)] + st, feats=V7_BURN_SETS)
    # ---------------------------------------------------------------------------------------------------------------
    # §14 (bit 20): the backdrop decay — §14.2 "at k < T, on a present that did not copy the shadow ... every pixel's level v
    # becomes D(v) ... at k = T, and at every step drawn by a present that copied the shadow first ...: a level-0 fill";
    # §14.11's `v7-decay` and `v7-decay-fold` (a "pair"), and the decay's refusals and budget term in files of their own.
    DA = (101, 60, 300, 120)                                         # an odd left edge, the last pixel even (400)
    STRIP = [((i % 60) // 4 + i // 60) % 16 for i in range(60 * 40)]   # every level, level 0 among them (opt bit 4's ground)
    def dpan(c, strip, fs, n=8, bd=BD_DECAY, area=DA, right=None):
        """A DRAW strip pan with opt bit 4 on a decay track (or `bd`), moving 160 right and 40 down over n steps, and a `none`
        track inside it filling level 9 — what the later track writes lands over the trail as over a level (§14.2)."""
        l, t_, w, h = area
        a_ = rect(*area) if right is None else (rect(*area), rect(*right))
        return c.add(prog2(track(a_, bd, d2(n, strip, l + 10, t_ + 20, dx=160, dy=40, opt=0x10,
                                            xR=None if right is None else right[0] + 10, dxR=None if right is None else 160),
                                 res=fs if bd == BD_DECAY else 0),
                           track(rect(l + 200, t_ + 4, 31, 9), BD_NONE, f2(n, 9))))
    c = Cache2(); ok = okp(c); sd = seedp(c); sq = Seq()
    strip = c.add(image2(60, 40, STRIP))
    gs = [c.add(glyph(w_, h_, pattern(w_, h_, 1420 + i))) for i, (w_, h_) in enumerate(((6, 10), (7, 12), (5, 9)))]
    fnt = c.add(font224([gs[k % 3] for k in range(224)]))
    tb = c.add(tab_([c.add(rec_(0, 14, run_(fnt, 2, 0, [(ord(ch), 8) for ch in s_]))) for s_ in ("DECAY", "TRAILS", "PHOSPHOR", "GLOW")]))
    rowsp = c.add(prog2(track(rect(21, 200, 300, 100), BD_DECAY, rws(8, tb, 4, x=24, y=204, dy=12, ease=EASE_OUT), res=0xA1)))
    items = [(dpan(c, strip, fs), 8) for fs in (0xA1, 0xF0, 0x1F)]                 # (f, s) = (10, 1), (15, 0), (1, 15)
    items += [(dpan(c, strip, 0xA1, right=(117, 60, 300, 120)), 8), (rowsp, 8)]    # a per-lens track; a ROWS pan
    st, t = plays(items, seed=sd)
    # a done instance's last pose under the area (slot 1), closed by the PLAY in slot 0 over it
    under = c.add(prog2(track(rect(150, 100, 200, 60), 6, d2(4, strip, 160, 105, dx=100))))
    st += [step(tk(t), em(play(1, P, under, 0x7A30), 0, 4))] + [step(tk(t + k * P), wake()) for k in range(1, 4)]; t += 4 * P + 50
    s_, t = plays([(dpan(c, strip, 0xA1, n=7), 7)], t, 0x7A38); st += s_
    # step T and END equal to the same program with a level-0 backdrop: the shadow and the panel at each one's step T
    s_, t = plays([(dpan(c, strip, 0xA1, n=6), 6)], t, 0x7A40, seed=sd); st += s_; i_d = len(st)
    s_, t = plays([(dpan(c, strip, 0, n=6, bd=0), 6)], t, 0x7A41, seed=sd); st += s_; i_l = len(st)
    # a bound fire on the engine's refresh (its step 1 dims the panel as the fire found it — here a done instance's last
    # pose), answered by its COMMIT after T; then a fire stopped mid-motion by its DISCARD
    bound = c.add(prog2(track(rect(101, 280, 300, 120), BD_DECAY, d2(6, strip, 111, 290, dx=160, dy=40, opt=0x10), res=0xA1)))
    itab = c.add(b"".join(u16(strip) for _ in range(8)))
    st += [step(tk(t), em(play(1, P, under, 0x7A31), 0, 4))] + [step(tk(t + k * P), wake()) for k in range(1, 4)]; t += 4 * P + 50
    st += [step(tk(t), em(bind_list(0, itab, 8, 0, 10, 1), 0, 0), em(bind_set(0, ANY, UP, 0, 1, 0, P, bound), 0, 0))]
    a_ = sq.fire(); t += 20
    st += [step(tk(t), inp(RING, UP)), step(tk(t), wake())] + [step(tk(t + k * P), wake()) for k in range(1, 6)]
    st += [step(tk(t + 6 * P + 20), em(commit(0, a_, 0, 1, bound), 0, 0))]; t += 7 * P + 50
    b_ = sq.fire()
    st += [step(tk(t), inp(RING, UP)), step(tk(t), wake()), step(tk(t + P), wake()), step(tk(t + 2 * P), wake()),
           step(tk(t + 2 * P + 10), em(discard(0, b_, 0, 2), 0, 0))]; t += 3 * P + 100
    # a `none` track that is not inside the decay track (the none-backdrop rule, 2) on the builds that take 0x22
    s2, t = refused(ok, [play(0, P, c.add(prog2(track(rect(*DA), BD_DECAY, w2(4), res=0xA1),
                                                     track(rect(90, 100, 20, 4), BD_NONE, f2(4, 9)))), 0x7A60)], t, codes=[2])
    vec("v7-decay", [arm(c)] + st + s2, feats=V7_DECAY_SETS, same=[[i_d, i_l]])
    # v7-decay-fold: one program on two wake schedules, with the same messages in both — a phone frame mid-notch (its step a
    # level-0 fill, the next refresh's trail from it), a frame one tick after a wake (that step drawn again on the direct
    # path), a RETARGET mid-motion (its step 1 drawn by its own present, no trail); equal at the RETARGET's T
    for sfx, pre, post in (("a", range(1, 7), range(1, 10)), ("b", (2, 5), (2, 5, 9))):
        c = Cache2(); strip = c.add(image2(60, 40, STRIP)); p_ = dpan(c, strip, 0xA1, n=10)
        t0, t1 = 2000, 2000 + 6 * P + 5
        ev = [(t0 + k * P, wake()) for k in pre] + [(t1 + k * P, wake()) for k in post]
        ev += [(t0 + 3 * P + 5, msg(delta(152, 90, 80, 40, 1, pattern(80, 40, 1431)))),
               (t0 + 4 * P + 9, msg(delta(260, 120, 60, 30, 1, pattern(60, 30, 1432)))),
               (t1, em(retarget(0), 0, 0))]
        ev.sort(key=lambda e: e[0])
        st = [arm(c), step(tk(t0), em(play(0, P, p_, 0x7F22), 0, 1 + len(ev)))] + [step(tk(tt), o) for tt, o in ev]
        vec(f"v7-decay-fold-{sfx}", st, V7_DECAY_SETS, pair="v7-decay-fold")
    # v7-decay-order — §14.8 "each track's backdrop (0x22 without bit 20, or in a version-1 record) and reserved byte (with
    # 0x22, f = 0; with any other backdrop, not 0) ... the context rules (0x22 in an OWN program: 5)" at the walk, before areas
    # (2) and the values (12): 5 on every build, with bit 20 or without it
    c = Cache2(); ok = okp(c)
    off_ = rect(601, 60, 100, 120)                                                   # past the panel's right edge (2)
    ms = [c.add(prog(track(rect(*DA), BD_DECAY, wait(4), res=0xA1), bad=True)),      # in a version-1 record
          c.add(prog2(track(rect(*DA), BD_DECAY, w2(4), res=0x01))),                 # f 0, s 1
          c.add(prog2(track(rect(*DA), BD_DECAY, w2(4), res=0x00))),                 # f 0, s 0
          c.add(prog2(track(rect(*DA), BD_DECAY, w2(4), res=0xA1), fl=OWN)),         # in an OWN program
          c.add(prog2(track(rect(*DA), 3, w2(4), res=0xA1))),                        # the reserved byte with a level
          c.add(prog2(track(off_, BD_DECAY, w2(4), res=0x01))),                      # f 0 (5) before areas (2)
          c.add(prog2(track(off_, BD_DECAY, w2(4), res=0xA1), fl=OWN)),              # OWN (5) before areas (2)
          c.add(prog2(track(rect(*DA), BD_DECAY, f2(4, 16), res=0x01)))]             # f 0 (5) before the values (a level 16: 12)
    s2, t = refused(ok, [play(0, P, m_, 0x7A70 + i) for i, m_ in enumerate(ms)], 2000, codes=[5] * len(ms))
    vec("v7-decay-order", [arm(c)] + s2, feats=V7_SETS)
    # v7-decay-budget — §14.8 "backdrop 0x22: 3·A": a program of exactly 8,000,000 taken and one over refused (12), the
    # decay track over the top 120 rows and v7-budget's fillers below it (DRAW of a record with its width scaled in place of
    # `new`: these programs are not OWN)
    c = Cache2(); M = {}; rec8 = c.add(image2(8, 8, [5] * 64))
    def exact_bound(verb, region=(0, 120, 640, 360)):
        l0, t0, Wr, Hr = region
        R = lambda w, h: rect(l0, t0, w, h)
        segs = (d2(4, rec8, l0, t0, w0=Wr // 2, w1=Wr), f2(4, 6), w2(4))
        opts = [track(R(Wr, hh), 2, segs[k]) for hh in sorted({Hr, max(1, Hr // 2), max(1, Hr // 4)}) for k in range(3)]
        opts = sorted(((pcost(c, prog2(o, reg=False), memo=M), o) for o in opts), key=lambda x: -x[0])
        base = pcost(c, prog2(*verb, reg=False), memo=M)
        out = []
        for target in (CAP, CAP + 1):
            rest, pair_max = target - base, Wr * Hr + Wr + 2048
            hit = next(cb for n in range(0, 7 - len(verb)) for cb in combinations_with_replacement(opts, n)
                       if 2050 <= rest - sum(u for u, _ in cb) <= pair_max)
            tr = list(verb) + [o for _, o in hit]
            r = rest - sum(u for u, _ in hit) - 2048
            h1 = next(h for h in range(Hr, 0, -1) if 1 <= r - min(Wr, (r - 1) // h) * h <= Wr and (r - 1) // h >= 1)
            w1 = min(Wr, (r - 1) // h1)
            tr += [track(R(w1, h1), 1, segs[2]), track(R(r - w1 * h1, 1), 1, segs[2])]
            assert len(tr) <= 8, f"{len(tr)} tracks"
            rec = prog2(*tr)
            assert pcost(c, rec, memo=M) == target, (target, pcost(c, rec, memo=M))
            out.append(c.add(rec))
        return out
    cases = [[track(rect(0, 0, 640, 120), BD_DECAY, w2(4), res=0xA1)],                               # 0x22: 3·A
             [track((rect(0, 0, 600, 120), rect(40, 0, 600, 120)), BD_DECAY, w2(4), res=0xA1)],        # per lens, one size at two x
             [track(rect(1, 0, 639, 120), BD_DECAY, w2(4), res=0x1F)]]                                 # an odd edge and width
    items = [o for cs in cases for o in exact_bound(cs)]
    sd = seedp(c)
    st = []; t = 2000
    for i in range(0, len(items), 2):                                # (CAP taken, CAP + 1 refused 12) a case
        s_, t = plays([(items[i], 4)], t, 0x7A80 + i, seed=sd); st += s_
        s_, t = plays([(items[i + 1], 4)], t, 0x7A81 + i, code=12); st += s_
    vec("v7-decay-budget", [arm(c)] + st, feats=V7_DECAY_SETS)

    # ---------------------------------------------------------------------------------------------------------------
    # §12.7 (bit 17), PIECES model 3, the fall — model 3's own files, the older ones byte-identical; each lists the build
    # with bit 17 (0x13fdff) but `v7-order-fall-c5d`, model 3 on the builds without it (5). §12.13's `v7-fall-old`: "A 0
    # and 255, B 0 and 255, cuts clamped and crossing (an empty span), gh 1, 2 and 6, s 0 and steps − 1, dxL 0 and 4,096,
    # x at and off the centre, edges off and on, m 0, 1 and 31, the vacate 0x10 with its ramp, folds across m and across a
    # band's start; a staggered gravity table with a level ramp (the level read at min(t, n')); f1 = 0 (no move: a later
    # track taken); the out-half / in-half pair; dy = f1 = 32,767 with dxL 4,096 and x at an area edge (Dy past s16,
    # saturated, §12.15); refusals"; and §7.2's "moves pixels" read from its text (model 3 is neither uniform nor random):
    # f1 ≠ 0 with dy = dxL = 0 moves pixels, so a later track meeting it is 12 unless it waits out the move (§12.8).
    def fo(n, grid, f=(0, 4096), **kw):
        """Model 3 layer old (in place)."""
        return pc(n, K_OLD, grid=grid, model=FALL, f=f, **kw)
    CR = dict(edges=True, crack=15, edge=5)                                         # Shatter's levels (§12.12)
    c = Cache2(); ok = okp(c); sd = seedp(c)
    own = lambda *tr, fl=OWN: c.add(prog2(*tr, fl=fl))
    one = lambda *segs, area=OA, bd=BD_NONE, fl=OWN: own(track(area, bd, *segs), fl=fl)
    sat = c.add(easing([1, 2, 3000, 4096]))                                         # f_j 8, 16, 24,000, 32,767: Dy 64, 128, then past s16
    grav = c.add(easing([100, 400, 900, 1600, 2500, 4096]))                         # a gravity table over n' = 6
    good = [(one(fo(8, (4, 1), x=250, dy=120)), 8),                                 # gh 1, A 0, B 0, s 0, dxL 0, x at the centre, no edges
            (one(fo(8, (6, 2), x=100, slant=255, y=255, dx=4096, dy=100, seed=0x2B2B, **CR)), 8),   # A 255, B 255 (clamped, crossing: empty spans), x at l, dxL 4,096, m 0
            (one(fo(8, (8, 6), x=250, slant=96, y=24, dx=1024, dy=200, stagger=7, m=1, seed=0x5A5A, **CR)), 8),   # Shatter's cuts, s = steps − 1 (n' 1), m 1
            (one(fo(10, (5, 6), x=180, slant=40, y=10, dx=2048, dy=150, stagger=4, m=31, vacate=VAC_NEW | 4 << 8, seed=7, edges=True, crack=12, edge=3)), 10),   # off centre, m 31, 0x10 with a ramp of 4
            (one(fo(8, (3, 2), x=250, slant=20, y=30, dy=60, m=1, vacate=6, lvl=(15, 9), seed=0x0F0F, **CR)), 8),   # gh 2, G dimming, a level vacate
            (one(fo(4, (4, 2), x=400, slant=60, y=12, dx=4096, dy=32767, f=(0, 32767), ease=TABLE, table=sat, seed=3, **CR)), 4),   # dy = f1 = 32,767, x at l + w: Dy past s16
            (one(w2(2), fo(6, (4, 3), x=250, slant=30, y=20, dx=512, dy=90, stagger=2, m=2, seed=0x1111, **CR)), 8),   # WAITs first: the state at j = 0
            (one(fo(8, (4, 3), x=300, slant=50, y=16, dx=1500, dy=80, stagger=2, seed=0x4321, opt=0x80, **CR)), 8),   # the seed mixed with the tag
            (one(fo(9, (5, 4), x=250, slant=80, y=20, dx=800, dy=140, stagger=3, m=2, ease=TABLE, table=grav, seed=0x6E6E, **CR)), 9),   # a gravity table over n' = 6
            (one(fo(9, (5, 4), x=250, slant=80, y=20, dx=800, dy=140, stagger=3, m=2, ease=TABLE, table=grav, lvl=(15, 9), seed=0x6F6F, **CR)), 9),   # staggered, a level ramp: the level reads E at min(t, n') (§12.7)
            (own(track((OA, OA_R), BD_NONE, fo(8, (4, 3), x=250, xR=266, slant=40, y=20, dx=2048, dy=100, stagger=2, seed=0x2222, **CR))), 8),   # per lens, x at each lens's centre
            (own(track(OA, BD_NONE, fo(6, (8, 6), f=(0, 0), x=250, slant=96, y=24, stagger=4, m=31, seed=0x5A5A, **CR)),
                 track(rect(150, 100, 80, 40), 7, f2(6, 12))), 6),                  # f1 = 0: still, the cracks only — a later track over it is taken
            (own(track(OA, BD_NONE, fo(6, (4, 3), x=250, slant=40, y=20, stagger=2, m=2, seed=0x3333, **CR)),
                 track(rect(150, 100, 80, 40), 7, w2(6), f2(2, 12))), 8)]            # f1 ≠ 0, dy = dxL = 0: moves pixels (§7.2's text) — a later track that waits it out is taken
    st, t = plays(good, seed=sd)
    under = one(fo(8, (4, 3), x=250, slant=40, y=20, dx=1024, dy=120, stagger=2, vacate=VAC_NEW | 2 << 8, seed=0x7777, **CR))   # a phone frame under the fall shows in the vacated part
    st += [step(tk(t), em(play(0, P, under, 0x7B90), 0, 8)), step(tk(t + P), wake()),
           step(tk(t + P + 5), msg(delta(300, 200, 80, 40, 1, pattern(80, 40, 73))))]
    st += [step(tk(t + k * P), wake()) for k in range(2, 8)]; t += 8 * P + 100
    out = one(fo(6, (8, 6), f=(0, 0), x=250, slant=96, y=24, stagger=4, m=31, seed=0x5A5A, **CR))          # Shatter's out half: no move, the cracks light
    inn = one(fo(6, (8, 6), x=250, slant=96, y=24, dx=1024, dy=200, stagger=3, m=2, vacate=VAC_NEW | 4 << 8, seed=0x5A5A, **CR))   # its in half: the same cuts
    s_, t = after(out, inn, t, False, 0x7BA0); st += s_
    s_, t = after(out, inn, t, True, 0x7BA2); st += s_
    b1 = lambda area=OA, **kw: one(fo(8, (4, 3), **{**dict(x=250, slant=40, y=20, dx=1024, dy=120, stagger=2, seed=9, **CR), **kw}), area=area)
    bad = [(b1(m=3, edges=False), 5),                                                # aux1 bits 2–6 without bit 7
           (one(pc(8, K_OLD, grid=(1, 4), model=RANDOM, dx=60, h1=0x0F60)), 5),       # h1 on model 2
           (one(pc(8, K_OLD, grid=(1, 4), model=RANDOM, dx=60, m=1, edges=True)), 5),   # aux1 bits 2–7 on model 2
           (b1(f=(1, 4096)), 12), (b1(dx=4097), 12), (b1(dx=-1), 12), (b1(dy=-1), 12),   # f0 ≠ 0, dxL 4,097, dxL < 0, dy < 0
           (b1(x=401), 12), (b1(x=99), 12), (b1(y=256), 12), (b1(stagger=8), 12),      # x past l + w and before l, B 256, stagger ≥ steps
           (b1(f=(0, -1)), 12),                                                         # f1 < 0
           (own(track((OA, OA_R), BD_NONE, fo(8, (4, 3), x=250, xR=266, dx=1024, dxR=1024, dy=120, slant=40, y=20, seed=9, **CR))), 12),   # dxR on a per-lens track
           (own(track((OA, OA_R), BD_NONE, fo(8, (4, 3), x=250, xR=250 + 167, dx=1024, dy=120, slant=40, y=20, seed=9, **CR))), 12),   # x outside RIGHT's area alone
           (own(track(OA, BD_NONE, fo(6, (4, 3), x=250, slant=40, y=20, stagger=2, m=2, seed=0x3333, **CR)),
                track(rect(150, 100, 80, 40), 7, f2(6, 12))), 12)]                      # f1 ≠ 0, dy = dxL = 0, a later track over it that does not wait: 12
    s2, t = refused(ok, [play(0, P, b, 0x7BC0 + i) for i, (b, _) in enumerate(bad)], t, codes=[k for _, k in bad])
    vec("v7-fall-old", [arm(c)] + st + s2, feats=V7_FALL_SETS)
    def b_fall():
        c = Cache2()
        return c, c.add(prog2(track(OA, BD_NONE, fo(10, (5, 3), x=220, slant=70, y=18, dx=1536, dy=160, stagger=4, m=3, ease=EASE_OUT,
                                                vacate=VAC_NEW | 3 << 8, lvl=(15, 11), seed=0x0A0A, **CR)), fl=OWN))
    pair("v7-fall-old-fold", b_fall, 10, (2, 6, 9), feats=V7_FALL_SETS)               # band 1 starts at step 3, band 0 at 5; m 3

    # v7-fall-new — §12.13 "model 3 layer new: f0 4,096 → f1 0, the top band first, edges at the last m steps and on a level
    # ramp, over a level backdrop, per lens; f0, f1, dxL and dy at s16's ends (Dy past s16, saturated, §12.15); `src` not 0 (12)".
    def fn(n, grid, **kw): return pc(n, K_NEW, grid=grid, model=FALL, **kw)
    c = Cache2(); ok = okp(c); sd = seedp(c)
    own = lambda *tr: c.add(prog2(*tr, fl=OWN))
    good = [(own(track(OA, 3, fn(8, (4, 3), x=250, slant=40, y=20, dx=2048, dy=120, f=(4096, 0), stagger=3, m=2, seed=0x1F1F, **CR))), 8),   # home from the full move, the top band first, edges at the last m
            (own(track(OA, 3, fn(8, (4, 3), x=250, slant=40, y=20, dx=2048, dy=120, f=(4096, 0), stagger=3, m=2, lvl=(15, 6), seed=0x7A7A, **CR))), 8),   # edges on a level ramp: never through the LUT
            (own(track(OA, 3, fn(8, (6, 6), x=150, slant=96, y=24, dx=-1024, dy=-80, f=(0, 4096), stagger=5, m=3, seed=0x2E2E, **CR))), 8),   # a negative drift and fall
            (own(track((OA, OA_R), 2, fn(8, (4, 2), x=250, xR=266, slant=30, y=10, dx=1024, dy=90, seed=0x3D3D, **CR))), 8),   # per lens
            (own(track(OA, 3, fn(6, (4, 3), x=250, slant=60, y=30, dx=32767, dy=-32768, f=(-32768, 32767), seed=0x4C4C, **CR))), 6),   # s16's ends: Dy past s16 (|Dx| up to 7,232, modeled)
            (own(track(OA, 1, fn(8, (5, 4), x=250, slant=20, y=8, dx=600, dy=100, stagger=2, lvl=(15, 6), opt=0x10, seed=0x5B5B))), 8),   # no edges, a level ramp, opt bit 4
            (own(track(OA, 4, w2(2), fn(6, (3, 3), x=250, slant=40, y=12, dx=800, dy=70, m=2, seed=0x6A6A, opt=0x80, **CR))), 8)]   # WAITs first, the tag mixed in
    st, t = plays(good, seed=sd)
    s2, t = refused(ok, [play(0, P, own(track(OA, 3, fn(8, (4, 3), x=250, dy=60, vacate=1, seed=1, **CR))), 0x7BE0)], t, codes=[12])   # src not 0
    vec("v7-fall-new", [arm(c)] + st + s2, feats=V7_FALL_SETS)

    # v7-order-fall — §12.9 "each new check at its place": the walk (5) before areas (2) before the none-backdrop rule (2)
    # before the values (12). `v7-order-fall-c5d`: §12.13's "model 3 on builds without their bits (5)", on the builds
    # without bit 17.
    c = Cache2(); ok = okp(c)
    nw = lambda s, area=OA, bd=BD_NONE, fl=OWN: c.add(prog2(track(area, bd, s), fl=fl))
    off = rect(600, 60, 100, 200)                                                    # past the panel's right edge (2)
    f3 = lambda **kw: fo(8, (4, 3), **{**dict(x=250, slant=40, y=20, dx=1024, dy=120, seed=9, **CR), **kw})
    ms = [nw(f3(m=3, edges=False, y=256), area=off),                                  # aux1 bits 2–6 without bit 7 (5) before areas (2) and values (12)
          nw(pc(8, K_OLD, grid=(1, 4), model=RANDOM, dx=60, h1=0x0F60), area=off),   # h1 on model 2 (5) before areas (2)
          nw(f3(y=256), area=rect(601, 60, 100, 200)),                                # areas (2) before values (12)
          nw(fn(8, (4, 3), x=250, dy=60, y=256, seed=1, **CR)),                       # layer new over `none`: the none rule (2) before values (12)
          nw(f3(y=256), fl=0),                                                        # the context (5) before values (12)
          nw(f3(opt=0x10, y=256))]                                                    # layer old's opt bit 4 (5) before values (12)
    s2, t = refused(ok, [play(0, P, m_, 0x7C00 + i) for i, m_ in enumerate(ms)], 2000, codes=[5, 5, 2, 2, 5, 5])
    vec("v7-order-fall", [arm(c)] + s2, feats=V7_FALL_SETS)
    c = Cache2(); ok = okp(c)
    ms = [nw(fo(8, (4, 3), x=250, dy=120)), nw(fo(8, (4, 3), x=250, slant=40, y=20, dx=1024, dy=120, **CR)),   # model 3 layer old, without and with h1
          nw(fn(8, (4, 3), x=250, dy=60), bd=3)]                                      # and layer new
    s2, t = refused(ok, [play(0, P, m_, 0x7C10 + i) for i, m_ in enumerate(ms)], 2000, codes=[5, 5, 5])
    vec("v7-order-fall-c5d", [arm(c)] + s2, feats=V7_NOFALL_SETS)               # the builds without bit 17: model 3 is 5 there alone

    # v7-budget-fall — §12.9 "PIECES model 3: 3·A + 16·gw·Ha, and 20·(gw·Ha + gh·Wa) more with edges": each in a program of
    # exactly 8,000,000 (taken) and 8,000,001 (12), v7-budget's construction.
    c = Cache2(); M = {}
    cases = [[track(TOP, BD_NONE, fo(4, (8, 6), x=320, slant=96, y=24, dx=1024, dy=120, **CR))],          # layer old with edges
             [track(TOP, BD_NONE, fo(4, (64, 4), x=320, slant=20, y=4, dy=60))],                           # without edges, the widest grid
             [track(TOP, 2, fn(4, (64, 4), x=320, slant=20, y=4, dy=60, **CR))],                           # layer new with edges at 64 × 4
             [track((rect(0, 0, 600, 120), rect(40, 0, 600, 120)), BD_NONE, fo(4, (8, 6), x=300, xR=340, dy=80, **CR))]]   # per lens, one size at two x
    items = [o for cs in cases for o in exact(cs)]
    sd = seedp(c)
    st = []; t = 2000
    for i in range(0, len(items), 2):                                # (CAP taken, CAP + 1 refused 12) a case
        s_, t = plays([(items[i], 4)], t, 0x7C40 + i, seed=sd); st += s_
        s_, t = plays([(items[i + 1], 4)], t, 0x7C41 + i, code=12); st += s_
    vec("v7-budget-fall", [arm(c)] + st, feats=V7_FALL_SETS)

    # ---------------------------------------------------------------------------------------------------------------
    # §13.3–§13.6 (bit 18), TILES, verb 9 — the frame: the grid, the tile record's walk, the mask (§13.4), the schedule
    # (§13.5), the tile pass (§13.6), the fold, and TILES' rows of the order and the budget (§13.9). Each lists the build with
    # bit 18 (0x17fdff, ruled) but `v7-tl-order-c5f`, verb 9 on the builds without it (5). No input asks for a speck
    # (§13.7): OLD and NEW come only with the density 0, and S is 0.
    def tl_cache():
        c = Cache2(); ok = okp(c); sd = seedp(c)
        one = lambda *segs, area=OA, bd=BD_NONE, fl=OWN: c.add(prog2(track(area, bd, *segs), fl=fl))
        R = lambda **kw: c.add(tile_rec(**kw))
        return c, ok, sd, one, R
    TL = T_TAKE | T_LAND

    # v7-tiles-grid — §13.3 "cols = ⌈Wa / tw⌉, rows = ⌈Ha / th⌉": each legal side, whole and part tiles at the right and
    # bottom edges, one part tile, the whole panel (19,200 tiles), per lens, WAITs first (TAKE at the first drawn step).
    c, ok, sd, one, R = tl_cache()
    good = [(one(tl(8, R(flags=TL, lift0=1, land0=4))), 8),                                                       # 4 × 4 over 300 × 200: 75 × 50 whole tiles
            (one(tl(8, R(tw=8, th=8, flags=T_LAND, land0=3, lspan=255, jit=2), seed=0x1357), area=rect(100, 60, 297, 203)), 8),   # 8 × 8: 38 × 26, the last column 1 px wide, the last row 3 rows
            (one(tl(8, R(tw=2, th=8, flags=T_TAKE, lift0=2, span=128)), area=rect(102, 61, 299, 199)), 8),        # 2 × 8: the last column 1 px, the last row 7
            (one(tl(8, R(tw=8, th=2, flags=TL, lift0=1, land0=5, span=64, lspan=64)), area=rect(0, 0, 637, 131)), 8),   # 8 × 2 at the panel's corner: 80 × 66, part tiles at both edges
            (one(tl(6, R(tw=8, th=4, flags=TL, land0=2)), area=rect(320, 200, 6, 3)), 6),                           # one part tile (6 × 3 of 8 × 4)
            (one(tl(8, R(flags=TL, lift0=1, land0=3, span=255, lspan=255)), area=rect(0, 0, 640, 480)), 8),         # the whole panel: 160 × 120 = 19,200 tiles
            (c.add(prog2(track((OA, OA_R), BD_NONE, tl(8, R(tw=4, th=8, flags=TL, lift0=1, land0=4, span=200, lspan=200))), fl=OWN)), 8),   # per lens: a grid on each
            (one(w2(2), tl(6, R(flags=TL, lift0=2, land0=4))), 8)]                                                  # WAITs first: TAKE at the first drawn step
    st, t = plays(good, seed=sd)
    vec("v7-tiles-grid", [arm(c)] + st, feats=V7_TILES_SETS)

    # v7-tiles-record — §13.3's walk (every rule 5, in the table's order), with each rule's taken edge; §13.10: the streak,
    # the bolt column, an overlay, slag and vb (ruled) refused on a build without bit 19.
    c, ok, sd, one, R = tl_cache()
    base = dict(flags=TL, land0=2)
    b1 = lambda **kw: one(tl(8, R(**{**base, **kw})))
    good = [(b1(tw=2, th=8), 8), (b1(tw=8, th=2, life=255, nlife=255, flight=255, lv=255), 8),                       # tw·th 16 both ways; the bytes at 255
            (b1(flags=T_USE | T_LAND | T_OLD | T_NEW, sw=4, sh=4), 8),                                                # USE, OLD and NEW (density 0: no speck), sw = sh = 4
            (b1(flags=T_LAND | T_NEW, draw=DR_FRAG, sb=10), 8),                                                      # the fragment: NEW, no OLD
            (b1(path=PA_TWINKLE, m=4, dep=0x2F), 8),                                                                  # twinkle with m 4; dep mode 2 with bits 0–3
            (b1(path=PA_DRIFT, P=(40, -40, 1024, 24, 300, -5, 0, 0)), 8),                                             # drift: P0–P5, P6 = P7 = 0
            (b1(path=PA_RADIAL, P=(320, 240, 2048, 4096, 9, 1, 0, 0)), 8), (b1(path=PA_RADIAL, P=(0, 0, 0, 0, 0, 0, 0, 0)), 8),   # radial: P3 4,096, P5 1; and 0
            (b1(P=(1, -1, 32767, -32768, 5, 6, 7, 8)), 8),                                                            # flock: all eight
            (b1(flags=TL | T_GLOW, G=15), 8), (b1(flags=TL | T_GLOW | T_GLOWALL, G=1), 8)]                            # G 15 and 1 with GLOW
    st, t = plays(good, seed=sd)
    bad = [b1(tw=3), b1(tw=16, th=8), b1(tw=2, th=4), b1(tw=0),                                                        # tw, th 2/4/8 with tw·th ≥ 16
           b1(flags=TL | 0x80), b1(flags=T_TAKE | T_USE | T_LAND), b1(flags=T_TAKE | T_NEW), b1(flags=TL | T_GLOWALL, G=1),   # bit 7, TAKE with USE, NEW without LAND, GLOW ALL without GLOW
           b1(form=0x40), b1(form=0x80), b1(sched=SC_BOLT), b1(form=0x30), b1(draw=DR_STREAK, slag=1),               # form bits 6–7, the bolt column, draw 3, the streak (bit 19)
           b1(path=PA_TWINKLE, draw=DR_FRAG, flags=T_LAND | T_NEW), b1(draw=DR_FRAG), b1(draw=DR_FRAG, flags=T_LAND | T_NEW | T_OLD),   # twinkle with the fragment; the fragment without NEW, with OLD
           b1(sched=SC_SWEEP, cx=128), b1(sched=SC_SWEEP, cy=-129), b1(cx=1), b1(cy=-1),                             # a sweep's cx/cy past −128..127; random's not 0
           b1(life=0), b1(nlife=0), b1(flight=0),                                                                    # life, nlife, flight 1..255
           b1(sw=0), b1(sh=5), b1(m=2), b1(path=PA_TWINKLE, m=0), b1(path=PA_TWINKLE, m=5), b1(slag=1),              # sw, sh 1..4; m 1 (1..4 with twinkle); slag 0
           b1(dep=0x40), b1(dep=0x30), b1(flags=TL | T_GLOW), b1(flags=TL | T_GLOW, G=16), b1(G=1),                  # dep bits 6–7, mode 3; G with and without GLOW
           b1(ov=0), b1(ov=0xFFFE), b1(vb=1),                                                                        # an overlay (bit 19); vb 0 without streak (§13.3)
           b1(path=PA_DRIFT, P=(0, 0, 0, 0, 0, 0, 1, 0)), b1(path=PA_TWINKLE, P=(1, 0, 0, 0, 0, 0, 0, 0)),           # a P the path does not use
           b1(path=PA_RADIAL, P=(0, 0, 0, 4097, 0, 0, 0, 0)), b1(path=PA_RADIAL, P=(0, 0, 0, -1, 0, 0, 0, 0)), b1(path=PA_RADIAL, P=(0, 0, 0, 0, 0, 2, 0, 0)),   # radial's P3, P5
           one(tl(8, PAST)), one(tl(8, PAST - 11))]                                                                  # a record past the cache, one ending 4 B past it
    s2, t = refused(ok, [play(0, P, b, 0x7D00 + i) for i, b in enumerate(bad)], t, codes=[5] * len(bad))
    vec("v7-tiles-record", [arm(c)] + st + s2, feats=V7_TILES_SETS)

    # v7-tiles-mask — §13.4: TAKE at the first drawn step overwrites the lens's mask whole; USE reads it; the old-lit bit
    # needs the mask taken and its grid equal to this track's. TAKE's half then USE's half by PLAY-AFTER (on time) and by a
    # PLAY after the end (late); a grid that differs; kept across a close, a keyframe (mode 6) and LAND; cleared by a
    # release (FB_RELEASE, then the fresh acquire that re-arms) and by mode 11.
    c, ok, sd, one, R = tl_cache()
    tk4 = one(tl(6, R(flags=TL, lift0=1, land0=4)))                                                                   # TAKE: the lit tiles stand a step, then all clear and land by T
    tkl = one(tl(6, R(flags=TL, lift0=1, land0=4)), fl=OWN | LAND)                                                    # the same with the program's LAND
    us4 = one(tl(6, R(flags=T_USE | T_LAND, lift0=2, span=255, land0=3, lspan=255)))                                   # USE: the old lit stand to their lift
    us8 = one(tl(6, R(tw=8, th=8, flags=T_USE | T_LAND, lift0=2, span=255, land0=3, lspan=255)))                      # USE on another grid
    st, t = [], 2000
    s_, t = after(tk4, us4, t, False, 0x7D80); st += s_                                                               # on time
    s_, t = after(tk4, us4, t, True, 0x7D82); st += s_                                                                # late
    s_, t = after(tk4, us8, t, True, 0x7D84); st += s_                                                                # the grid differs: no tile old lit
    for i, between in enumerate(([em(close(0xFF), 0, 0)], [msg(kf)], [])):                                                  # a close, a keyframe, LAND: kept
        s_, t = plays([(tkl if i == 2 else tk4, 6)], t, 0x7D90 + 2 * i, seed=sd); st += s_
        st += [step(tk(t), *between)]; t += 50
        s_, t = plays([(us4, 6)], t, 0x7D91 + 2 * i); st += s_
    s_, t = plays([(tk4, 6)], t, 0x7DA0, seed=sd); st += s_
    st += [step(tk(t), {"lease": "release"})]; t += 50
    st += [arm(c, t)]; t += 50                                                                                         # FB_RELEASE, a fresh acquire: cleared
    s_, t = plays([(us4, 6)], t, 0x7DA1, seed=sd); st += s_
    s_, t = plays([(tk4, 6)], t, 0x7DA2, seed=sd); st += s_
    st += [step(tk(t), msg(bytes([11])))]; t += 50
    st += [arm(c, t)]; t += 50                                                                                         # mode 11 (the cache with it), re-armed: cleared
    s_, t = plays([(us4, 6)], t, 0x7DA3, seed=sd); st += s_
    vec("v7-tiles-mask", [arm(c)] + st, feats=V7_TILES_SETS)

    # v7-tiles-sched — §13.5: the random key, the sweep (both signs, the extremes, cx = cy = 0: one π), radial (from the
    # area's centre, from far outside it, a lone tile at its centre: ρmax 0); jit, lag, lspan; τ0; σ and τ0 by parameters;
    # σ with the tag; §13.6: GLOW (G 4) over new lit tiles and GLOW ALL; the program's LAND.
    c, ok, sd, one, R = tl_cache()
    good = [(one(tl(12, R(flags=TL, lift0=1, land0=2, span=255, jit=3, lag=2, lspan=200), seed=0xACE1)), 12),
            (one(tl(12, R(flags=TL, sched=SC_SWEEP, cx=127, span=255, land0=4, lspan=255))), 12),                     # left to right
            (one(tl(12, R(tw=8, th=4, flags=TL, sched=SC_SWEEP, cx=-128, cy=-128, span=200, lag=3, lspan=100))), 12),   # up and left, the extremes
            (one(tl(12, R(tw=4, th=8, flags=TL, sched=SC_SWEEP, cy=127, span=255, jit=1, land0=6))), 12),             # top to bottom
            (one(tl(10, R(flags=TL, sched=SC_SWEEP, lift0=3, land0=6))), 10),                                         # cx = cy = 0: every π equal, ζ 0
            (one(tl(12, R(flags=TL, sched=SC_RADIAL, cx=150, cy=100, span=255, lspan=255, land0=2))), 12),            # radial from the area's centre
            (one(tl(12, R(tw=8, th=8, flags=TL, sched=SC_RADIAL, cx=-2000, cy=3000, span=8, jit=3, lag=1))), 12),   # from far outside the area
            (one(tl(8, R(flags=TL, sched=SC_RADIAL, cx=2, cy=2, span=255, land0=3)), area=rect(200, 100, 4, 4)), 8),   # one tile, the centre on it: ρmax 0
            (one(tl(10, R(flags=TL | T_GLOW, land0=2, span=128, lspan=128, G=4))), 10),                               # GLOW over the new lit tiles
            (one(tl(10, R(flags=TL | T_GLOW | T_GLOWALL, land0=1, lspan=255, G=15))), 10),                            # GLOW ALL, G 15
            (one(tl(10, R(flags=TL, lift0=4, land0=8, span=255), tau0=6)), 10),                                       # τ0 6
            (one(tl(10, R(flags=TL, span=128, lag=2, lspan=128), pref0=0xAC, pref1=0xC1)), 10, (0x2468, 3)),                 # σ = P0 (h0), τ0 = P1 (aux0)
            (one(tl(8, R(flags=TL, land0=3), opt=0x80, seed=0x55)), 8),                                               # σ with the tag
            (one(tl(8, R(flags=T_TAKE, lift0=2, span=255)), fl=OWN | LAND), 8)]                                       # the program's LAND: step T the shadow
    st, t = plays(good, seed=sd)
    vec("v7-tiles-sched", [arm(c)] + st, feats=V7_TILES_SETS)

    # v7-tiles-fold — §7.2's fold invariant over TILES (pairs: every step, a few), one a schedule form; `-frame`: a phone
    # frame written under the motion shows in the tiles that land after it.
    for form, kw in (("random", {}), ("sweep", dict(sched=SC_SWEEP, cx=90, cy=-40)), ("radial", dict(sched=SC_RADIAL, cx=160, cy=40))):
        def b_tl(kw=kw):
            c = Cache2()
            r4 = c.add(tile_rec(flags=TL, lift0=1, land0=3, span=200, jit=2, lag=1, lspan=200, **kw))
            return c, c.add(prog2(track(OA, BD_NONE, tl(10, r4, seed=0x0D0D)), fl=OWN))
        pair(f"v7-tiles-fold-{form}", b_tl, 10, (3, 7, 9), feats=V7_TILES_SETS)
    c, ok, sd, one, R = tl_cache()
    under = one(tl(10, R(flags=TL, lift0=1, land0=4, span=255, lspan=255)))
    st = [step(tk(2000), em(play(0, P, sd, 0x7DF0), still=SEED_WHY)),
          step(tk(2050), em(play(0, P, under, 0x7DF1), 0, 10)), step(tk(2050 + P), wake()),
          step(tk(2050 + P + 5), msg(delta(160, 100, 80, 40, 1, pattern(80, 40, 77))))]
    st += [step(tk(2050 + k * P), wake()) for k in range(2, 10)]
    vec("v7-tiles-fold-frame", [arm(c)] + st, feats=V7_TILES_SETS)

    # v7-tl-order — §13.9 "each new check at its place": verb 9's walk (kind 0, the record, opt bit 7 only) (5) before areas
    # (2) before the values (12); OWN only (5 at a PLAY, a PLAY-AFTER, a SET and a COMMIT; never 12); in place: backdrop
    # none and an ease that never falls (5), one non-WAIT segment and the first in-place track (12); the values (12):
    # w0 > 256, w1 > 255, S with the fragment, an odd left edge (either lens), an eased level past 0..15, a later track
    # meeting it — §12.8's waiting track is not taken over TILES. `-c5f`: verb 9 on the builds without bit 18 (5).
    c, ok, sd, one, R = tl_cache()
    r = R(flags=TL, land0=2); rf = R(flags=T_LAND | T_NEW, draw=DR_FRAG); rbad = R(flags=TL, life=0)
    fallt = c.add(easing([1500, 1200, 3000, 4096]))
    offa = rect(600, 60, 100, 200)
    ms = [(one(tl(8, r, kind=1), area=offa), 5), (one(tl(8, rbad), area=offa), 5), (one(tl(8, r, opt=0x01), area=offa), 5),   # kind, the record, opt bit 0 (5) before areas (2)
          (one(tl(8, r, dens=257), area=rect(620, 60, 30, 20)), 2), (one(tl(8, r, dens=257), fl=0), 5),             # areas (2), the context (5) before values (12)
          (one(tl(8, r), fl=0), 5), (one(tl(8, r), bd=3), 5), (one(tl(4, r, ease=TABLE, table=fallt)), 5),           # without OWN; a backdrop; a falling ease
          (one(tl(8, r, xL=2), area=offa), 5), (one(tl(8, r, h1=1), area=offa), 5), (one(tl(8, r, aux1=1), area=offa), 5),   # unused fields (5)
          (one(tl(8, r, y=1), area=offa), 5), (one(tl(8, r, dy=1), area=offa), 5), (one(tl(8, r, anchor=1), area=offa), 5),
          (one(tl(4, r), tl(4, r)), 12), (c.add(prog2(track(OA, 3, f2(8, 9)), track(OA, BD_NONE, tl(8, r)), fl=OWN)), 12),   # two in one track; not the first track
          (one(tl(8, r, dens=257)), 12), (one(tl(8, r, S=256)), 12), (one(tl(8, rf, S=1)), 12),                       # w0, w1, S with the fragment
          (one(tl(8, r), area=rect(101, 60, 300, 200)), 12), (c.add(prog2(track((OA, rect(117, 60, 300, 200)), BD_NONE, tl(8, r)), fl=OWN)), 12),   # an odd left edge, on RIGHT alone
          (one(tl(8, r, lvl=(15, 16))), 12),                                                                        # an eased level past 15
          (c.add(prog2(track(OA, BD_NONE, tl(6, r)), track(rect(150, 100, 80, 40), 7, f2(6, 12)), fl=OWN)), 12),       # a later track over it
          (c.add(prog2(track(OA, BD_NONE, tl(6, r)), track(rect(150, 100, 80, 40), 7, w2(6), f2(2, 12)), fl=OWN)), 12)]   # one that waits out its steps: not taken over TILES
    s2, t = refused(ok, [play(0, P, m_, 0x7E00 + i) for i, (m_, _) in enumerate(ms)], 2000, codes=[k for _, k in ms])
    nonown, owned = one(tl(8, r), fl=0), one(tl(8, r))
    s3, t = refused(ok, [bind_set(0, RING, TAP, 0, 0, 0, P, nonown), bind_set(0, RING, TAP, 0, 0, 0, P, owned)], t, 0x7E40, codes=[5, 5])
    st = [step(tk(t), em(bind_list(0, PAST - 64, 8, 0, 10, 1), 0, 0)), step(tk(t + 10), em(commit(0, 0x1234, 0, 0, nonown), 5)),
          step(tk(t + 20), em(commit(0, 0x1235, 0, 0, owned), 5))]; t += 100
    st += [step(tk(t), em(play(2, P, owned, 0x7E50), 0, 3))] + [step(tk(t + k * P), wake()) for k in range(1, 3)]
    st += [step(tk(t + 3 * P - 10), em(play_after(3, P, nonown, 0x7E51, 2), 5))] + [step(tk(t + k * P), wake()) for k in range(3, 9)]
    vec("v7-tl-order", [arm(c)] + s2 + s3 + st, feats=V7_TILES_SETS)
    c, ok, sd, one, R = tl_cache()
    r = R(flags=TL, land0=2)
    s2, t = refused(ok, [play(0, P, one(tl(8, r)), 0x7E60), play(0, P, one(tl(8, r), fl=0), 0x7E61), bind_set(0, RING, TAP, 0, 0, 0, P, one(tl(8, r), fl=0))],
                    2000, codes=[5, 5, 5])
    vec("v7-tl-order-c5f", [arm(c)] + s2, feats=V7_SETS)                                  # the builds without bit 18: verb 9 is 5 there

    # v7-tl-budget — §13.9 "4·A + 128·T_n, 10·A more with GLOW, the specks' (dot sb·(192 + 12·m·sw·sh), fragment
    # sb·(192 + 12·tw·th))", one 1,024 a track (ruled): each in a program of exactly 8,000,000 (taken) and 8,000,001 (12),
    # v7-budget's construction; and the whole panel at 2 × 2 dots with sb 17,969 taken, 17,970 refused, 1 × 1 at 21,140 / 21,141.
    c = Cache2(); M = {}
    Rb = lambda **kw: c.add(tile_rec(**kw))
    cases = [[track(TOP, BD_NONE, tl(4, Rb(flags=TL, land0=2, sb=300)))],                                              # 4 × 4 dots
             [track(TOP, BD_NONE, tl(4, Rb(tw=8, th=8, flags=TL | T_GLOW, land0=2, G=4, sw=3, sh=2, sb=900)))],         # 8 × 8, GLOW, 3 × 2 dots
             [track(TOP, BD_NONE, tl(4, Rb(tw=2, th=8, flags=T_LAND | T_NEW, land0=2, draw=DR_FRAG, sb=1000)))],        # the fragment: 12·tw·th
             [track(TOP, BD_NONE, tl(4, Rb(flags=TL, land0=2, path=PA_TWINKLE, m=4, sw=4, sh=4, sb=120)))],             # twinkle m 4 of 4 × 4
             [track((rect(0, 0, 601, 120), rect(38, 0, 601, 120)), BD_NONE, tl(4, Rb(tw=8, th=4, flags=TL, land0=2, sb=50)))]]   # per lens, an odd Wa (601: 76 columns)
    items = [o for cs in cases for o in exact(cs)]
    whole = rect(0, 0, 640, 480)
    for sw_, sb_ in ((2, 17969), (1, 21140)):
        for sb2 in (sb_, sb_ + 1):
            items.append(c.add(prog2(track(whole, BD_NONE, tl(4, Rb(flags=TL, land0=2, sw=sw_, sh=sw_, sb=sb2))), fl=OWN)))
    sd = seedp(c)
    st = []; t = 2000
    for i in range(0, len(items), 2):                                # (taken, refused 12) a case
        s_, t = plays([(items[i], 4)], t, 0x7E80 + i, seed=sd); st += s_
        s_, t = plays([(items[i + 1], 4)], t, 0x7E81 + i, code=12); st += s_
    vec("v7-tl-budget", [arm(c)] + st, feats=V7_TILES_SETS)

    # ---------------------------------------------------------------------------------------------------------------
    # §13.7 (bit 18), TILES' specks: the four paths with each draw they take, old, new and star specks, depth, sb (§13.13's
    # v7-tiles-specks, -depth, -bounds), and a pair a path with specks (the fold invariant, §7.2). Each lists the build with
    # bit 18 alone (0x17fdff). The streak and vb need bit 19 (LINES' files).
    TS = T_TAKE | T_LAND
    FLK = (150, 100, 40, 30, 60, 150, 1500, 900)            # flock: centre (150, 100) px, orbit 40 at rate 30, radius 60, spin, swirl, breath
    DRF = (16, -6, 2500, 30, 40, 80, 0, 0)                  # drift: wind (16, −6)/16 px a step, spread, rise, turbulence 40 at rate 80
    ROUT = (150, 100, 500, 800, 60, 0, 0, 0)                # radial out (P5 0): centre, acceleration, arrival at 800/4096, stars' radius 60
    RIN = (150, 100, 300, 2500, 40, 1, 0, 0)                # radial in (P5 1, Back's form)
    def sk(**kw):
        """A speck record over OA (75 × 50 tiles at 4 × 4): lifts over steps 1..~16, lands 2 steps after, sb 8,000 (≥ every
        step's count: 2·T_n + S), the level ramp hi 15 → lo 2."""
        d = dict(flags=TS | T_OLD | T_NEW, lift0=1, land0=4, span=60, jit=2, lag=2, lspan=60, life=6, nlife=5, flight=3, lv=0x2F, sb=8000)
        d.update(kw)
        return tile_rec(**d)

    # v7-tiles-specks — §13.7: each path with each draw it takes, for old, new and star specks; density 0, 1 and 256;
    # life, nlife and flight 1; the level ramps and ℓ 0; specks over standing tiles skipped and over landed pixels
    # max-blended (every TAKE | LAND record here has both); a tile drawing its old and its new speck at one step (land0 9);
    # the stars' level eased (lvl0 → lvl1); a phone frame under the motion (the new picture differs from the old one:
    # new lit and the fragment read it).
    c, ok, sd, one, R = tl_cache()
    F = dict(flags=TS | T_NEW, draw=DR_FRAG)
    good = [(one(tl(14, c.add(sk(P=FLK)), seed=0x1234, lvl=(6, 15), dens=256, S=6)), 14),   # flock, dots 1 × 1
            (one(tl(14, c.add(sk(P=FLK, sw=4, sh=4, lv=0xF5)), seed=0x2345, dens=128, S=3)), 14),                    # flock, dots 4 × 4, density 128
            (one(tl(14, c.add(sk(P=FLK, nlife=6, flight=4, **F)), seed=0x3456, dens=256)), 14),                       # flock, the fragment
            (one(tl(14, c.add(sk(path=PA_DRIFT, P=DRF, sw=2, sh=3)), seed=0x4567, lvl=(15, 9), dens=256, S=5)), 14),  # drift, dots 2 × 3
            (one(tl(14, c.add(sk(tw=8, th=4, path=PA_DRIFT, P=DRF, nlife=7, **F)), seed=0x5678, dens=256)), 14),      # drift, the fragment, 8 × 4
            (one(tl(14, c.add(sk(path=PA_RADIAL, P=ROUT, sw=2, sh=2)), seed=0x6789, dens=256, S=7)), 14),             # radial out, dots
            (one(tl(14, c.add(sk(path=PA_RADIAL, P=RIN, sw=3)), seed=0x789A, dens=256, S=4)), 14),                    # radial in (P5 1), dots
            (one(tl(14, c.add(sk(path=PA_RADIAL, P=ROUT, **F)), seed=0x89AB, dens=256)), 14),                         # radial out, the fragment
            (one(tl(14, c.add(sk(path=PA_RADIAL, P=RIN, **F)), seed=0x9ABC, dens=256)), 14),                          # radial in, the fragment
            (one(tl(14, c.add(sk(path=PA_TWINKLE, sw=3, sh=3)), seed=0xABCD, dens=256, S=5)), 14),                    # twinkle m 1, dots 3 × 3
            (one(tl(14, c.add(sk(tw=2, th=8, path=PA_TWINKLE, m=4)), seed=0xBCDE, dens=256, S=2)), 14),               # twinkle m 4, 2 × 8 tiles
            (one(tl(10, c.add(sk(path=PA_DRIFT, P=DRF)), seed=0x0F0F, lvl=(15, 0), dens=0, S=9)), 10),                # density 0: the stars alone, fading out
            (one(tl(10, c.add(sk(P=FLK, sw=2, sh=2)), seed=0x1F1F, dens=1, S=1)), 10),                                # density 1
            (one(tl(10, c.add(sk(P=FLK, life=1, nlife=1, flight=1, lv=0xF8)), seed=0x2F2F, dens=256, S=2)), 10),      # life, nlife and flight 1
            (one(tl(12, c.add(sk(P=FLK, lv=0x20, sw=2, sh=2)), seed=0x3F3F, dens=256, S=6)), 12),                     # hi 0, lo 2: young specks at ℓ 0
            (one(tl(8, c.add(sk(P=FLK, lv=0)), seed=0x4F4F, dens=256, S=4)), 8),                                      # lv 0: no speck draws
            (one(tl(14, c.add(sk(P=ROUT, path=PA_RADIAL, land0=9, sw=2, sh=2)), seed=0x5F5F, dens=256, S=3)), 14),    # land0 9: old and new speck at one step
            (one(tl(10, c.add(sk(flags=T_USE | T_LAND | T_OLD | T_NEW, P=FLK)), seed=0x6F6F, dens=256)), 10),         # USE after a TAKE act's end: its mask
            (one(tl(10, c.add(sk(P=FLK, sw=2, sh=2)), seed=0x7F7F, dens=256, S=3, tau0=9)), 10),                      # τ0 9
            (one(tl(10, c.add(sk(P=FLK)), opt=0x80, seed=0x55, dens=256, S=3)), 10)]                                  # σ with the tag
    st, t = plays(good, tag=0x7C00, seed=sd)
    under = one(tl(10, c.add(sk(P=FLK, sw=2, sh=2, **F)), seed=0x8F8F, dens=256))
    old = one(tl(10, c.add(sk(P=FLK, sw=2, sh=2)), seed=0x9F9F, dens=256, S=2))
    for i, pr in enumerate((under, old)):                                                    # a phone frame written under step 2
        st += [step(tk(t), em(play(0, P, sd, 0x7C40 + 2 * i), still=SEED_WHY)), step(tk(t + 50), em(play(0, P, pr, 0x7C41 + 2 * i), 0, 10)),
               step(tk(t + 50 + P), wake()), step(tk(t + 50 + P + 5), msg(delta(160, 100, 80, 40, 1 + i, pattern(80, 40, 77 + i))))]
        st += [step(tk(t + 50 + k * P), wake()) for k in range(2, 10)]
        t += 50 + 10 * P + 100
    vec("v7-tiles-specks", [arm(c)] + st, feats=V7_TILES_SETS)

    # v7-tiles-depth — §13.7 "the right lens adds 16·δ to every x of a speck; the left lens none": mode 0 (D 9 taken unread),
    # 1 (D 0 and 15: each speck its own plane), 2 (D 7 and 15: nearer as it ages), on one rect and on a per-lens track (its
    # x per lens); the fragment and twinkle under depth.
    c, ok, sd, one, R = tl_cache()
    PL = (OA, OA_R)
    good = [(one(tl(10, c.add(sk(P=FLK, dep=0x09, sw=2, sh=2)), seed=0x0D01, dens=256, S=4)), 10),            # mode 0, D 9: unread
            (one(tl(10, c.add(sk(P=FLK, dep=0x10, sw=2, sh=2)), seed=0x0D02, dens=256, S=4)), 10),            # mode 1, D 0
            (one(tl(10, c.add(sk(P=FLK, dep=0x1F, sw=2, sh=2)), seed=0x0D03, dens=256, S=4)), 10),            # mode 1, D 15
            (one(tl(10, c.add(sk(path=PA_DRIFT, P=DRF, dep=0x27)), seed=0x0D04, dens=256, S=4)), 10),         # mode 2, D 7
            (one(tl(10, c.add(sk(path=PA_RADIAL, P=ROUT, dep=0x2F, sw=2)), seed=0x0D05, dens=256, S=4)), 10), # mode 2, D 15
            (one(tl(10, c.add(sk(P=FLK, dep=0x1F, sw=2, sh=2)), seed=0x0D06, dens=256, S=4), area=PL), 10),   # per lens, mode 1, D 15
            (one(tl(10, c.add(sk(path=PA_RADIAL, P=RIN, dep=0x2F)), seed=0x0D07, dens=256, S=4), area=PL), 10),   # per lens, mode 2, D 15
            (one(tl(10, c.add(sk(P=FLK, dep=0x1F, flags=TS | T_NEW, draw=DR_FRAG)), seed=0x0D08, dens=256)), 10),  # the fragment, mode 1
            (one(tl(10, c.add(sk(path=PA_TWINKLE, m=3, dep=0x2A)), seed=0x0D09, dens=256, S=3)), 10)]          # twinkle, mode 2, D 10
    st, t = plays(good, tag=0x7C60, seed=sd)
    vec("v7-tiles-depth", [arm(c)] + st, feats=V7_TILES_SETS)

    # v7-tiles-bounds — §13.7 "once sb have drawn, no further speck draws this step": over 2 × 4 tiles made lit in both pictures
    # (a frame of levels 1..15 first, which the seed puts on the panel too), every tile lifting at step 1 and landing at 6 —
    # at steps 1..5 three stars, then each tile's old speck and its new one (19 specks a step): sb 0, below S, S, between the
    # first tile's old and new speck (4), between the second's (6), between the last's (18), the count (19) and one above
    # (20); level-0 specks not counted (hi 0, lo 2); the whole panel at the cap with old specks of 2 × 2 dots drawn (sb 17,969
    # taken, 17,970 refused 12).
    c, ok, sd, one, R = tl_cache()
    BA = rect(100, 60, 16, 8)
    fb = lambda sb, lv=0x2F: c.add(tile_rec(flags=TS | T_OLD | T_NEW, lift0=1, land0=6, life=8, nlife=5, flight=3, lv=lv, sw=2, sh=2, sb=sb,
                                            P=(8, 4, 2, 30, 5, 150, 1500, 900)))
    good = [(one(tl(6, fb(sb), seed=0x0B0B, dens=256, S=3), area=BA), 6) for sb in (0, 1, 2, 3, 4, 5, 6, 18, 19, 20)]
    good += [(one(tl(6, fb(sb, 0x20), seed=0x0B0C, dens=256, S=3), area=BA), 6) for sb in (2, 5)]
    st = [step(tk(1500), msg(delta(100, 60, 16, 8, 1, [1 + (i * 7) % 15 for i in range(16 * 8)])))]
    s_, t = plays(good, 2000, 0x7C80, seed=sd); st += s_
    whole = rect(0, 0, 640, 480)
    for sb_, code in ((17969, 0), (17970, 12)):
        p_ = c.add(prog2(track(whole, BD_NONE, tl(4, c.add(tile_rec(flags=TS | T_OLD, lift0=1, land0=4, span=60, life=3, lv=0xF, sw=2, sh=2, sb=sb_,
                                                                    P=(320, 240, 40, 30, 80, 100, 0, 0))), seed=0x0C0C, dens=256)), fl=OWN))
        s_, t = plays([(p_, 4)], t, 0x7CA0 + code, seed=sd if code == 0 else None, code=code); st += s_
    vec("v7-tiles-bounds", [arm(c)] + st, feats=V7_TILES_SETS)

    # v7-tiles-specks-fold-{path} — §7.2's fold invariant with specks (pairs: every step, a few), one a path.
    for name, kw, S_ in (("flock", dict(P=FLK, sw=2, sh=2), 4), ("drift", dict(path=PA_DRIFT, P=DRF, flags=TS | T_NEW, draw=DR_FRAG), 0),
                         ("radial", dict(path=PA_RADIAL, P=RIN, dep=0x2F), 3), ("twinkle", dict(path=PA_TWINKLE, m=4, dep=0x1F), 2)):
        def b_sk(kw=kw, S_=S_):
            c = Cache2()
            r4 = c.add(sk(**kw))
            return c, c.add(prog2(track(OA, BD_NONE, tl(10, r4, seed=0x0E0E, dens=256, S=S_)), fl=OWN))
        pair(f"v7-tiles-specks-fold-{name}", b_sk, 10, (3, 7, 9), feats=V7_TILES_SETS)

    # ---------------------------------------------------------------------------------------------------------------
    # TILES' cases the files above do not play (after AK3's two reviews), each in a file of its own, `[0x17fdff]` alone.

    # v7-tiles-edges — §13.6 "every pixel written lies inside the area": specks carried past the panel's edges over the top
    # 48 rows at full width (a designed act's tracks start at column 0 and row 0; span and lspan 8: every tile lifts and lands
    # inside the ten steps) — drift with the wind to the left and a rise; flock with its cloud past the right edge; twinkle's
    # 4 × 4 dots, whose top-left falls at −1 on row 0 and on column 0; depth 1 with D 15 and depth 2 with D 15 (the right
    # lens's x past both edges); the fragment at depth 1.
    c, ok, sd, one, R = tl_cache()
    EDGE = rect(0, 0, 640, 48)
    ske = lambda **kw: c.add(sk(span=8, lspan=8, **kw))
    FLK_E = (320, 24, 40, 30, 60, 150, 1500, 900)                                    # flock over the band's middle
    good = [(one(tl(10, ske(path=PA_DRIFT, P=(-40, -8, 2000, 30, 40, 80, 0, 0), sw=2, sh=2), seed=0x0E01, dens=256, S=4), area=EDGE), 10),   # drift: wind left, a rise
            (one(tl(10, ske(P=(700, 24, 20, 30, 60, 150, 1500, 900), sw=2, sh=2), seed=0x0E02, dens=256, S=4), area=EDGE), 10),           # flock: cloud at x 700
            (one(tl(10, ske(path=PA_TWINKLE, m=4, sw=4, sh=4, sb=4000), seed=0x0E03, dens=256, S=3), area=EDGE), 10),                     # twinkle m 4, 4 × 4 dots
            (one(tl(10, ske(P=FLK_E, dep=0x1F, sw=2, sh=2), seed=0x0E04, dens=256, S=4), area=EDGE), 10),                                 # depth 1, D 15
            (one(tl(10, ske(path=PA_DRIFT, P=DRF, dep=0x2F, sw=2, sh=2), seed=0x0E05, dens=256, S=4), area=EDGE), 10),                    # depth 2, D 15
            (one(tl(10, ske(P=FLK_E, dep=0x1F, flags=TS | T_NEW, draw=DR_FRAG, nlife=6), seed=0x0E06, dens=256), area=EDGE), 10)]          # the fragment, depth 1
    st, t = plays(good, tag=0x7B00, seed=sd)
    vec("v7-tiles-edges", [arm(c)] + st, feats=V7_TILES_SETS)

    # v7-tiles-largest — §13.3 the largest grid by its other two sides: the whole panel at 2 × 8 (320 × 60 tiles) and at 8 × 2
    # (80 × 240), 19,200 bits each (TAKE, the lit tiles standing to their lift), over a keyframe whose unlit 8 × 8 blocks follow
    # no row or column period, so that a mask read with any other column count reads other bits.
    c, ok, sd, one, R = tl_cache()
    unlit = lambda bx, by: (bx * 7 + by * 13 + (bx * by) % 5) % 4 == 0
    frame = [0 if unlit(x // 8, y // 8) else 1 + (x * 5 + y * 3) % 15 for y in range(H) for x in range(W)]
    good = [(one(tl(8, R(tw=tw_, th=th_, flags=TL, lift0=1, land0=3, span=255, lspan=255)), area=rect(0, 0, 640, 480)), 8) for tw_, th_ in ((2, 8), (8, 2))]
    st = [step(tk(1500), msg(keyframe(frame)))]                                       # the shadow's picture; the seed puts it on the panel
    s_, t = plays(good, 2000, 0x7B20, seed=sd); st += s_
    vec("v7-tiles-largest", [arm(c)] + st, feats=V7_TILES_SETS)

    # v7-tiles-waits — §13.3's clock (ruled): TILES draws at every step of its track, at τ = τ0 through the leading WAITs and
    # τ0 + n through the trailing ones — wait 2, TILES 6 (S 3 and τ0 4: the stars drawn at j 0), wait 3; a phone frame written
    # after step 9 (the first trailing WAIT), which the landed tiles show at steps 10 and 11 only if TILES draws there.
    c, ok, sd, one, R = tl_cache()
    pw = one(w2(2), tl(6, c.add(sk(P=FLK, sw=2, sh=2, lift0=1, land0=3, span=20, lspan=20)), seed=0x0F01, dens=256, S=3, tau0=4), w2(3))
    st = [step(tk(2000), em(play(0, P, sd, 0x7B40), still=SEED_WHY)), step(tk(2050), em(play(0, P, pw, 0x7B41), 0, 12))]
    for k in range(1, 11):                                                            # the wake at 2050 + k·P draws step k + 1 (T 11)
        st += [step(tk(2050 + k * P), wake())]
        if k == 8: st += [step(tk(2050 + k * P + 5), msg(delta(160, 100, 80, 40, 1, pattern(80, 40, 79))))]
    vec("v7-tiles-waits", [arm(c)] + st, feats=V7_TILES_SETS)

    # v7-tiles-walk — one rule a case: jit 255 (taken: jit + 1 is 256); a cache write over the tile record's first word, over
    # its last (the record's 48 B are in the instance's first read range) and over the TILES segment, each closing the
    # instance; refused (5): GLOW ALL without GLOW with G 0 (G's own rule holds), verb 10 on a build without bit 19, and the
    # unused fields dxL (one rect), xR and dxR (a per-lens track, where they are read), each alone.
    c, ok, sd, one, R = tl_cache()
    st, t = plays([(one(tl(8, R(flags=TL, jit=255, land0=2), seed=0x0C00)), 8)], tag=0x7B60, seed=sd)
    for i, where in enumerate(("the record's first word", "its last word", "the segment")):
        kw = dict(flags=TL, lift0=1, land0=3, span=40, lspan=40)
        r4 = R(**kw); sg = tl(8, r4, seed=0x0C01 + i); p4 = one(sg)
        assert bytes(c.buf[p4 * 4 + 20:p4 * 4 + 60]) == sg                            # the program's one segment at byte 20
        rb = tile_rec(**kw)
        w = ((r4, rb[:4]), (r4 + 11, rb[44:48]), (p4 + 5, sg[:4]))[i]                # the same bytes again: the write meets the range
        st += [step(tk(t), em(play(0, P, sd, 0x7B70 + 2 * i), still=SEED_WHY)), step(tk(t + 50), em(play(0, P, p4, 0x7B71 + 2 * i), 0, 5)),
               step(tk(t + 50 + P), wake()), step(tk(t + 55 + P), msg(cache_write2(w))),    # over ``where``, after step 2: closed
               step(tk(t + 50 + 2 * P), wake()), step(tk(t + 50 + 3 * P), wake())]
        t += 50 + 4 * P + 100
    r = R(flags=TL, land0=2)
    bad = [one(tl(8, R(flags=TL | T_GLOWALL, land0=2))),                              # GLOW ALL without GLOW, G 0
           one(seg2(10, 8, src=r)),                                                   # verb 10 (LINES, bit 19)
           one(tl(8, r, dxL=1)),                                                      # dxL, one rect
           c.add(prog2(track((OA, OA_R), BD_NONE, tl(8, r, xR=2)), fl=OWN)),         # xR, per lens
           c.add(prog2(track((OA, OA_R), BD_NONE, tl(8, r, dxR=1)), fl=OWN))]        # dxR, per lens
    s2, t = refused(ok, [play(0, P, b, 0x7B80 + i) for i, b in enumerate(bad)], t, codes=[5] * len(bad))
    vec("v7-tiles-walk", [arm(c)] + st + s2, feats=V7_TILES_SETS)

    # v7-tiles-take — §13.4 "TAKE: at the instance's first drawn step — base b = 0, whichever k that step draws": an in half
    # with TAKE by PLAY-AFTER, named at its out half's step 3 and first woken three periods after its t0, so that its first
    # drawn step is 4 (steps 1–3 passed over); the out half (a level 11 over a block the frame before it left 0) leaves the
    # last pose that TAKE reads, its block lit there and not in the base. Then lenses whose pictures differ at the TAKE (a
    # stereo frame 8 px apart): TAKE on one rect, then USE by a PLAY after its end — each lens its own mask.
    c, ok, sd, one, R = tl_cache()
    out = c.add(prog2(track(rect(200, 100, 64, 48), 11, w2(6)), fl=OWN))              # T 6: level 11 over the block
    inn = one(tl(8, R(flags=TL, lift0=4, span=255, land0=6, lspan=255)))              # TAKE at its first drawn step
    st = [step(tk(1500), msg(delta(200, 100, 64, 48, 1, [0] * (64 * 48))))]           # the block unlit in the base
    t = 2000
    st += [step(tk(t), em(play(0, P, sd, 0x7BA0), still=SEED_WHY))]; t += 50
    st += [step(tk(t), em(play(2, P, out, 0x7BA1), 0, 3))] + [step(tk(t + k * P), wake()) for k in (1, 2)]
    st += [step(tk(t + 3 * P - 10), em(play_after(3, P, inn, 0x7BA2, 2), 0, 9))]
    st += [step(tk(t + k * P), wake()) for k in (3, 4, 5)]                            # the out half's steps 4..6; the in half's t0 at 6·P
    st += [step(tk(t + k * P), wake()) for k in range(9, 14)]                         # the in half's steps 4..8 (1–3 passed over)
    t += 14 * P + 100
    blocks = [0 if (x // 4 + y // 4) % 3 == 0 else 1 + (x + 2 * y) % 15 for y in range(40) for x in range(120)]
    st += [step(tk(t), msg(delta_stereo(160, 168, 100, 120, 40, 2, blocks)))]; t += 50   # LEFT at x 160, RIGHT at 168
    tk6 = one(tl(6, R(flags=TL, lift0=1, span=255, land0=4, lspan=255)))
    us6 = one(tl(6, R(flags=T_USE | T_LAND, lift0=1, span=255, land0=4, lspan=255)))
    s_, t = plays([(tk6, 6)], t, 0x7BB0, seed=sd); st += s_
    s_, t = plays([(us6, 6)], t, 0x7BB1); st += s_
    vec("v7-tiles-take", [arm(c)] + st, feats=V7_TILES_SETS)

    # ---------------------------------------------------------------------------------------------------------------
    # §13.8 (bit 19), LINES, verb 10 — the line, MESH and BOLT — and TILES' pieces that need the bit: the streak, the overlay
    # and the bolt column. Each lists the build with both bits alone (0x1ffdff) but `v7-tl-order-c5t`, the verbs refused (5) on
    # the builds without bit 19. A LINES track here paints the shadow's picture (backdrop `new`) and its lines over it at every
    # step; lines run past each side of the clip and of the panel, ends lie at sixteenths and at the clamp (±2^24).
    WHOLE = rect(0, 0, 640, 480)
    PL = (OA, OA_R)
    def ln_cache():
        c = Cache2(); ok = okp(c); sd = seedp(c)
        over = lambda *segs, area=OA, bd=BD_NEW, fl=OWN: c.add(prog2(track(area, bd, *segs), fl=fl))
        return c, ok, sd, over
    def closing(st, t, sd, p4, w, tag):
        """`p4` played over a seed, a cache write `w` after its step 2 (the same bytes again: the write meets the read range and
        closes the instance), then the wakes of two more steps, which draw nothing."""
        return st + [step(tk(t), em(play(0, P, sd, tag), still=SEED_WHY)), step(tk(t + 50), em(play(0, P, p4, tag + 1), 0, 4)), step(tk(t + 50 + P), wake()),
                     step(tk(t + 55 + P), msg(cache_write2(w))), step(tk(t + 50 + 2 * P), wake()), step(tk(t + 50 + 3 * P), wake())], t + 50 + 4 * P + 100
    def laid(c, parts):
        """`parts` (name → its size and its bytes, given where every part lies) in the cache in this order; name → off4. The read
        range runs from the lowest part to the highest: a part's own bytes decide an end of it only where it lies first or last."""
        at = {k: c.reserve(n) for k, (n, _) in parts.items()}
        for k, (n, f) in parts.items(): b = f(at); assert len(b) == n, k; c.put(at[k], b)
        return at
    def at_end(st, t, ok, items, tag):
        """Each (bytes, p4 of their off4): the bytes written to end exactly with the cache, then the PLAY naming them. A record or
        segment without its last bytes: only its end lies past the cache (5), every value before it is good."""
        for i, (b, p4) in enumerate(items):
            o4 = PAST - len(b) // 4
            s2, t2 = refused(ok, [play(0, P, p4(o4), tag + i)], t + 50, codes=[5])
            st = st + [step(tk(t), msg(cache_write2((o4, b))))] + s2; t = t2
        return st, t
    def to_the_end(st, t, sd, b, p4, T, tag):
        """`b` whole, written to end exactly with the cache, and `p4` of its off4 played over a seed: taken."""
        s2, t2 = plays([(p4(PAST - len(b) // 4), T)], t + 50, tag, seed=sd)
        return st + [step(tk(t), msg(cache_write2((PAST - len(b) // 4, b))))] + s2, t2

    # v7-lines-table — §13.2 "S[i] = ⌊16,384·sin(π·i / 512) + ½⌋, i = 0..256": a MESH turned to the angles 0..128 and to 0, 255,
    # 256, 511, 512, 768, 1,023, 1,024 and −1 — cos reads S[256 − a], sin S[a], so the first 129 read every entry — a step an
    # angle, eight a program, one a track: the left track shows the edge that starts at (16,384, y, 0), the right one the edge at
    # (0, y, 16,384), each under an anchor that brings it onto its half: with f 4,096 and dist 32,767 a unit of an entry moves
    # its edge by about 2/16 px or 1.3/16 px, which changes the two inks of nearly every row.
    c, ok, sd, over = ln_cache()
    QX = c.add(mesh_rec(verts=[(16384, -9000, 0), (16384, 9000, 0)], edges=[(0, 1)], f=4096, near=1, dist=32767, vb=60))
    QZ = c.add(mesh_rec(verts=[(0, -9000, 16384), (0, 9000, 16384)], edges=[(0, 1)], f=4096, near=1, dist=32767, vb=60))
    def px_of(a, z):                                             # the edge's x in px, to place the anchor only (an input, no expectation)
        ct, st_ = math.cos(a * math.pi / 512), math.sin(a * math.pi / 512)
        x1, z1 = (16384 * st_, 16384 * ct) if z else (16384 * ct, -16384 * st_)
        return round(4096 * x1 / (z1 + 32767))
    angles = list(range(129)) + [0, 255, 256, 511, 512, 768, 1023, 1024, -1]
    good = []
    for i in range(0, len(angles), 8):
        part = angles[i:i + 8]
        good.append((c.add(prog2(track(rect(20, 60, 300, 40), 0, *[lmesh(1, QX, 100 - px_of(a, False), 20, a=(a, a)) for a in part]),
                                 track(rect(320, 120, 300, 40), 1, *[lmesh(1, QZ, 100 - px_of(a, True), 20, a=(a, a)) for a in part]), fl=OWN)), len(part)))
    st, t = plays(good, tag=0x7300, seed=sd)
    vec("v7-lines-table", [arm(c)] + st, feats=V7_LINES_SETS)

    # v7-lines-wu — §13.2's line, its ends given in 1/16 px: with f 1, dist 16 and θ 0 a vertex projects to 16·x + 8 + X. Both
    # majors, both slopes, both orders of the ends, |dx| = |dy|, equal ends, the ends' sixteenths 0, 7, 8 and 15, lines across and
    # past each side of the clip and of the panel, ends at the clamp (f 4,096, Zc 1: 16·f·X past ±2^24), max-blend over the
    # picture, levels 1, 8 and 15, `vb` stopping a step's lines part-way through one.
    c, ok, sd, over = ln_cache()
    def wu(lines, vb=2000):
        """An EDGES record whose edges are `lines`, each (x0, y0, x1, y1) in 1/16 px from the anchor's (0, 0)."""
        ends = [q for x0, y0, x1, y1 in lines for q in ((x0 - 8, y0 - 8, 0), (x1 - 8, y1 - 8, 0))]
        return c.add(mesh_rec(verts=ends, edges=[(2 * i, 2 * i + 1) for i in range(len(lines))], f=1, near=1, dist=16, vb=vb))
    six = [0, 7, 8, 15]
    fan = [(1600, 1600, 1600 + x, 1600 + y) for x, y in ((1200, 300), (1200, -300), (-1200, 300), (-1200, -300), (300, 1200), (300, -1200), (-300, 1200), (-300, -1200), (800, 800), (-800, 800))]
    flat = [(320, 480, 4000, 480), (4000, 960, 320, 960), (480, 320, 480, 2880), (960, 2880, 960, 320), (2000, 1000, 2000, 1000), (2007, 1207, 2007, 1207), (2400, 1100, 2415, 1100), (2400, 1300, 2400, 1315)]
    ones = [(640 + 400 * i + a, 400 + b, 960 + 400 * i + b, 640 + 90 * i + a) for i, (a, b) in enumerate((a, b) for a in six for b in six) if i < 9]
    twos = [(400 + 30 * i + a, 300 + b, 700 + 60 * i + b, 2500 + a) for i, (a, b) in enumerate((a, b) for a in six for b in six)]
    sides = [(-800, 400, 1200, 900), (4000, 500, 6000, 1100), (900, -700, 1500, 1300), (2000, 2400, 2700, 4200), (-900, -900, 5600, 4000), (-600, -200, 5400, -90), (-300, 100, -290, 3000), (4900, 100, 4810, 3000), (100, 3260, 4600, 3300)]
    panel = [(-900, 3000, 900, 3400), (9800, 3000, 11000, 3500), (3000, -900, 3500, 900), (3000, 7300, 3600, 8600), (-4000, -3000, 14000, 10000), (10239, 0, 10239, 7679), (0, 7679, 10239, 7679), (0, 7680, 10239, 7670), (10240, 40, 10230, 7600)]
    # the clamp: an end 32,000 away (16·4,096·X / 32,001) and one at Zc 1 past ±2^24
    CL = [(1000, 400, 32000), (300, 90, 0), (900, 700, 32000), (-300, 280, 0), (700, 200, 32000), (100, 400, 0), (800, 600, 32000), (-20, -500, 0), (-257, -256, 0), (256, 257, 0)]
    clampr = c.add(mesh_rec(verts=CL, edges=[(0, 1), (2, 3), (5, 4), (7, 6), (8, 9)], f=4096, near=1, dist=1))
    at0 = lambda n, r, **kw: lmesh(n, r, 0, 0, w=(256, 256), **kw)
    good = [(over(at0(2, wu(fan))), 2), (over(at0(2, wu(flat), lvl=(8, 8)), bd=0), 2), (over(at0(2, wu(ones))), 2), (over(at0(2, wu(twos), lvl=(15, 1)), bd=0), 2),
            (over(at0(2, wu(sides))), 2), (over(at0(2, wu(sides), lvl=(1, 1)), bd=0), 2),                              # level 1 over black
            (over(at0(2, wu(panel, vb=4000)), area=WHOLE), 2),                                                         # past each side of the panel
            (over(lmesh(3, wu(fan), 0, 0, dx=-9, dy=5), area=rect(101, 61, 297, 199)), 3),                                # an odd clip
            (over(lmesh(2, clampr, -20, 30)), 2), (over(lmesh(2, clampr, -20, 30, lvl=(4, 4)), area=WHOLE), 2),              # ends at the clamp
            (over(w2(2), at0(2, wu(fan[:3])), w2(2)), 6)]                                                              # WAITs before and after: the first and the last step's lines
    for vb in (0, 1, 2, 5, 9, 11):                                                                                     # `fan`'s first line has 76 columns inside: 80 visits stop in the second
        if vb: good.append((over(at0(2, wu(fan, vb=vb))), 2))
    good.append((over(at0(2, wu([(-2000, -900, -100, -800)] + sides[:3], vb=8)), area=OA), 2))                        # a first line with no column inside: no visit
    good.append((over(at0(2, wu([(100, 4000, 4000, 4100)] + fan, vb=17)), area=OA), 2))                               # one below the clip: its columns are visits
    st, t = plays(good, tag=0x7340, seed=sd)
    vec("v7-lines-wu", [arm(c)] + st, feats=V7_LINES_SETS)

    # v7-lines-mesh — §13.8 MESH: CONTOURS (three of the logo's letters) flat and with depth, cstep 0, 1 and 4; EDGES (a cube); a
    # turn each way, a tilt, scales 0, 51, 256 and 8,192, eye 0 and 3, a per-lens track, a line with an end behind the near plane
    # skipped, the letters flown through him; the record's rules, each alone (5); the scale 8,193 (12); a write over the record.
    c, ok, sd, over = ln_cache()
    LT = lambda **kw: c.add(mesh_rec(letters(), **{**dict(tilt=40, vb=900), **kw}))
    CU = lambda **kw: c.add(mesh_rec(verts=CUBE, edges=CUBE_E, **{**dict(f=300, near=30, dist=300, vb=600), **kw}))
    deep = LT(depth=24, cstep=4, eye=3)
    good = [(over(lmesh(9, LT(), 150, 100, a=(0, 1024))), 9),                                                            # flat, a whole turn
            (over(lmesh(8, LT(depth=24, cstep=1, eye=3), 150, 100, a=(0, 512))), 8),                                       # depth 24, a connector at every point, eye 3
            (over(lmesh(8, deep, 150, 100, w=(51, 256), a=(0, 1024))), 8),                                                 # 0.2 to 1 over a turn
            (over(lmesh(8, LT(depth=24, cstep=0), 150, 100, a=(1024, 256), lvl=(15, 4))), 8),                              # no connector; the other way, fading
            (over(lmesh(10, deep, 150, 100, w=(256, 8192), a=(1024, 2048), lvl=(15, 6))), 10),                             # flown through: ends pass the near plane
            (over(lmesh(3, LT(depth=24, cstep=4), 150, 100, w=(0, 0))), 3),                                                # scale 0: one point
            (over(lmesh(8, CU(), 150, 100, dx=-40, dy=30, a=(-300, 300))), 8),                                             # the cube, its anchor moving
            (over(lmesh(8, CU(eye=3, tilt=1023), 150, 100, xR=140, dx=9, dxR=-9, a=(100, 700)), area=PL), 8),              # per lens: xR and dxR read
            (over(lmesh(8, CU(eye=3, dist=60, near=30), 150, 100, a=(0, 500))), 8),                                        # some of its lines with an end behind the near plane
            (over(lmesh(8, CU(eye=1024, f=8, dist=100, near=30), 150, 100, a=(0, 500))), 8),                               # eye 1,024: the lenses some 160 px apart
            (over(w2(2), lmesh(5, CU(), 150, 100, dx=50, a=(30, 200), lvl=(9, 15)), w2(2)), 9),                            # WAITs: j 0 and j n
            (over(lmesh(6, CU(), 150, 100, a=(0, 90), ease=EASE_OUT, xR=9)), 6),                                            # an ease; xR on one rect set, not read
            (over(lmesh(6, CU(), 150, 100, a=(200, -260))), 6)]                                                             # through 0 the other way: the angles are s16
    st, t = plays(good, tag=0x7380, seed=sd)
    sq = [[(-20, -20), (20, -20), (20, 20), (-20, 20)]]
    M1 = lambda **kw: over(lmesh(4, c.add(mesh_rec(sq, **kw)), 150, 100))
    E1 = lambda **kw: over(lmesh(4, c.add(mesh_rec(verts=CUBE, edges=kw.pop("edges", CUBE_E), **kw)), 150, 100))
    bad = [M1(type=2), M1(f=0), M1(f=4097), M1(near=0), M1(near=32768), M1(eye=1025), M1(tilt=1024), M1(depth=32768), M1(ne=1), M1(count=0),
           over(lmesh(4, c.add(mesh_rec([[(3, 3)]])), 150, 100)), over(lmesh(4, c.add(mesh_rec([[(i % 90, i % 70) for i in range(1025)]])), 150, 100)),   # a loop of 1 and of 1,025
           over(lmesh(4, c.add(mesh_rec(sq + [[(1, 1)]])), 150, 100)),                                                    # the second loop
           E1(cstep=1), E1(depth=1), over(lmesh(4, c.add(mesh_rec(verts=[(0, 9, 0)], edges=[(0, 0)])), 150, 100)), E1(edges=[]), E1(edges=CUBE_E + [(0, 8)]), E1(edges=[(9, 0)]),
           over(lmesh(4, PAST, 150, 100))]                                                                                    # past the cache
    edge_ok = [M1(f=4096, near=32767, dist=-1, eye=1024, tilt=1023, depth=32767, cstep=255), M1(f=1, near=1)]
    s2, t = plays([(edge_ok[1], 2)], t, 0x73C0, seed=sd); st += s2
    st += [step(tk(t), em(play(0, P, sd, 0x73C2), still=SEED_WHY)), step(tk(t + 50), em(play(0, P, edge_ok[0], 0x73C3), 0, 1, "every line has an end behind the near plane: the backdrop alone"))]; t += 200
    s2, t = refused(ok, [play(0, P, b, 0x7D00 + i) for i, b in enumerate(bad)] + [play(0, P, over(lmesh(4, deep, 150, 100, w=(256, 8193))), 0x7D40)], t,
                    codes=[5] * len(bad) + [12]); st += s2
    rb, cu = mesh_rec(sq), mesh_rec(verts=CUBE, edges=CUBE_E)
    m4 = lambda o4: over(lmesh(4, o4, 150, 100, a=(0, 200)))
    st, t = at_end(st, t, ok, [(rb[:16], m4), (rb[:20], m4), (rb[:36], m4), (cu[:-4], m4)], 0x7D50)                          # the head, a loop's n, its last point, the last edge
    for i, b in enumerate((rb, cu)): st, t = to_the_end(st, t, sd, b, m4, 4, 0x73D8 + i)
    parts = {"r": (len(rb), lambda at: rb), "p": (60, lambda at: prog2(track(OA, BD_NEW, lmesh(6, at["r"], 150, 100, a=(0, 200))), fl=OWN))}
    for i, names in enumerate(("rp", "pr")):
        at = laid(c, {k: parts[k] for k in names})
        st, t = closing(st, t, sd, at["p"], ((at["r"], rb[:4]), (at["r"] + len(rb) // 4 - 1, rb[-4:]))[i], 0x73D0 + 2 * i)   # over the head, over the last point
    vec("v7-lines-mesh", [arm(c)] + st, feats=V7_LINES_SETS)

    # v7-lines-bolt — §13.8 BOLT: d 1 and 5, br 0 and 3, fl 1 and 2 across a phase, the leader at 0, inside a segment and whole,
    # hl 0 and 15, bd on the right lens, channels down, up, across and with |dx| = |dy|, a moving start, the ends' lines past the
    # clip and the panel, amp 0 and 16,383; the record's rules, each alone (5); progress 4,097 (12); a write over the record.
    c, ok, sd, over = ln_cache()
    BR = lambda **kw: c.add(bolt_rec(**kw))
    good = [(over(lbolt(4, BR(d=1, amp=300), 150, 0, (160, 199), seed=0x1111)), 4),                                       # d 1, no branch, down
            (over(lbolt(6, BR(d=5, br=3, fl=2, halo=15, amp=500), 160, 0, (140, 199), seed=0x2222, lvl=(15, 9))), 6),      # d 5, three branches, a phase of 2, a full halo
            (over(lbolt(8, BR(d=5, br=3, fl=1, halo=6, amp=400), 20, 180, (290, 40), w=(0, 4096), seed=0x3333)), 8),       # across and up, the leader growing: its offsets in y
            (over(lbolt(4, BR(d=4, br=2, fl=3, amp=260, bd=16), 280, 190, (30, 10), w=(1000, 1001), seed=0x4444)), 4),     # the leader inside a segment; bd 16; up and left
            (over(lbolt(4, BR(d=3, br=1, amp=200, halo=4, bd=-16), 150, 60, (190, 100), seed=0x5555), area=PL), 4),        # |dx| = |dy|: the axis is x; per lens, xR 0
            (over(lbolt(5, BR(d=4, br=1, fl=2, amp=200, halo=9), 150, 10, (150, 190), xR=130, dx=30, dxR=-20, dy=12, seed=0x6666, opt=0x80), area=PL), 5),   # the start moving, per lens; σ with the tag
            (over(lbolt(3, BR(d=5, br=3, amp=16383, halo=15, vb=4000), 150, 100, (160, 110), seed=0x7777)), 3),            # amp's edge
            (over(lbolt(3, BR(d=2, br=0, amp=0, halo=2, vb=900), -500, -300, (900, 700), seed=0x8888), area=WHOLE), 3),     # amp 0, a straight line past the panel's corners
            (over(lbolt(3, BR(d=1, br=3, amp=300, vb=3000), -32768, 100, (32767, 120), seed=0x9999)), 3),                  # the ends' largest coordinates
            (over(w2(2), lbolt(5, BR(d=4, br=2, fl=2, amp=200, halo=5), 150, 0, (150, 199), w=(800, 4096), seed=0xAAAA), w2(2)), 9),   # WAITs
            (over(lbolt(4, BR(d=4, br=2, fl=1, amp=200, halo=7, vb=6), 150, 0, (150, 199), seed=0xBBBB)), 4)]               # vb stopping the core or a halo's line part-way
    st, t = plays(good, tag=0x7400, seed=sd)
    grow = [(over(lbolt(1, BR(d=5, br=3, amp=300, halo=5), 150, 0, (150, 199), w=(q, q), seed=0xCCCC)), 1) for q in (1, 128, 129, 2048, 4095, 4096)]
    s2, t = plays(grow, t, 0x7420, seed=sd); st += s2
    zero = over(lbolt(1, BR(d=5, br=3, amp=300, halo=5), 150, 0, (150, 199), w=(0, 0), seed=0xCCCC))
    st += [step(tk(t), em(play(0, P, sd, 0x7430), still=SEED_WHY)), step(tk(t + 50), em(play(0, P, zero, 0x7431), 0, 1, "progress 0 draws nothing over the shadow's picture"))]; t += 200
    B1 = lambda **kw: over(lbolt(4, BR(**kw), 150, 0, (150, 199)))
    bad = [B1(d=0), B1(d=6), B1(br=4), B1(fl=0), B1(halo=0x10), B1(halo=0x80), B1(amp=16384), B1(bd=17), B1(bd=-17), B1(z7=1)] + \
          [B1(tail=bytes(i) + b"\1" + bytes(5 - i)) for i in range(6)] + [over(lbolt(4, PAST, 150, 0, (150, 199)))]
    s2, t = refused(ok, [play(0, P, b, 0x7D80 + i) for i, b in enumerate(bad)] + [play(0, P, over(lbolt(4, BR(), 150, 0, (150, 199), w=(0, 4097))), 0x7DC0)], t,
                    codes=[5] * len(bad) + [12]); st += s2
    rb = bolt_rec(d=3, br=1, halo=4)
    b4 = lambda o4: over(lbolt(4, o4, 150, 0, (150, 199), seed=0xDDDD))
    st, t = at_end(st, t, ok, [(rb[:12], b4)], 0x7DD0)
    st, t = to_the_end(st, t, sd, rb, b4, 4, 0x7448)
    parts = {"r": (len(rb), lambda at: rb), "p": (60, lambda at: prog2(track(OA, BD_NEW, lbolt(6, at["r"], 150, 0, (150, 199), w=(500, 4096), seed=0xDDDD)), fl=OWN))}
    for i, names in enumerate(("rp", "pr")):
        at = laid(c, {k: parts[k] for k in names})
        st, t = closing(st, t, sd, at["p"], ((at["r"], rb[:4]), (at["r"] + 3, rb[12:]))[i], 0x7440 + 2 * i)
    vec("v7-lines-bolt", [arm(c)] + st, feats=V7_LINES_SETS)

    # v7-lines-bound — §13.8 in the programs an input fires: Arc (§13.12) over a bound pan — a band of three 24-px rows of six,
    # panned by one (T 19), per lens (its plane), and one more track over the band's rects, backdrop none, inside it: a BOLT of
    # ten steps from the leaving row's left edge to the band's centre, level 15 → 0, σ with the tag (each notch its own bolt),
    # then a WAIT of nine. Fired both ways, across a notch still drawing and both wraps of a ring list, answered by COMMITs and a
    # DISCARD, stepped at every step and with steps passed over; then in played programs without OWN, LINES on a level backdrop,
    # END (LAND's shadow shown by a later `new`), and a RETARGET (12).
    c, ok, sd, over = ln_cache()
    BW, RH, BL = 280, 24, (rect(100, 120, 280, 72), rect(112, 120, 280, 72))
    strip = c.add(image2(BW, 10 * RH, runs_pattern(BW, 10 * RH, 19)))                       # rows −2..7 of the ring of six
    Epan = [round(4096 * (1 - (1 - j / 19) ** 2)) for j in range(1, 20)]
    epan = c.add(easing(Epan)); earc = c.add(easing([round(4096 * Epan[j] / Epan[9]) for j in range(10)]))
    ten = Epan[9]
    arcr = BR(d=4, br=0, fl=1, amp=64, halo=4, vb=300)
    def arc(sign, fl=0):
        """The pan by one row (`sign` +1 a step down the list: the rows move up) with Arc over it; P0 the strip's first y."""
        pan = d2(19, strip, 0, 0, dy=-sign * RH, ease=TABLE, table=epan, pref0=0x80 | 4 << 2)
        go = round(-sign * RH * ten / 4096)
        return c.add(prog2(track(BL, 0, pan), track(BL, BD_NONE, lbolt(10, arcr, 16, RH + RH // 2, (BW // 2, 36), xR=16, dy=go, ease=TABLE, table=earc, lvl=(15, 0), opt=0x80, seed=0x4A2C), w2(9)), fl=fl))
    up4, down4 = arc(1), arc(-1)
    pre = {1: 0, -1: -2 * RH}                                                               # P0 = c' × −RH + arg: the pose the notch leaves
    p0 = lambda cur, sign: (cur * -RH + pre[sign],)
    s_ = Seq()
    st = [step(tk(1010), msg(bind_ring(0, NONE, 6, 2, -RH, 1)), em(bind_set(0, ANY, UP, 0, 1, 0, 16, up4, [(K_PITCH, pre[1])]), 0, 0),
               em(bind_set(1, ANY, DOWN, 0, -1, 0, 16, down4, [(K_PITCH, pre[-1])]), 0, 0))]
    st[0]["ops"][1] = em(bind_ring(0, NONE, 6, 2, -RH, 1), 0, 0)
    def fired(t_, ev, wakes):
        s_.fire()
        return [step(tk(t_), inp(RING, ev)), step(tk(t_), wake())] + [step(tk(t_ + (k - 1) * 16), wake()) for k in wakes]
    every, few = range(2, 20), (6, 10, 19)
    st += fired(1200, UP, every) + [step(tk(1540), em(commit(0, s_.n, 0, 3, up4, p0(3, 1)), 0, 0))]             # 2 → 3, every step; its COMMIT: END
    st += fired(1700, UP, few) + [step(tk(2040), em(commit(0, s_.n, 0, 4, up4, p0(4, 1)), 0, 0))]               # 3 → 4, steps passed over
    st += fired(2200, UP, (2, 3, 4)) + fired(2264, UP, every) + [step(tk(2620), em(commit(0, s_.n, 0, 0, up4, p0(0, 1)), 0, 0))]   # 4 → 5 still drawing, then 5 → 0 across the wrap
    st += fired(2800, DOWN, every) + [step(tk(3140), em(commit(0, s_.n, 0, 5, down4, p0(5, -1)), 0, 0))]        # 0 → 5, the other wrap
    st += fired(3300, DOWN, (2, 5)) + [step(tk(3380), em(discard(0, s_.n, 0, 5), 0, 0))]                        # 5 → 4, discarded while it draws
    st += [step(tk(3500), msg(kf))]
    t = 4000
    lone = c.add(prog2(track(OA, 2, lbolt(6, arcr, 16, 20, (200, 180), lvl=(15, 15), seed=0x0A0A))))                # without OWN, a level backdrop, held at 15
    fade = c.add(prog2(track(OA, 0, lbolt(6, arcr, 16, 20, (200, 180), lvl=(15, 0), seed=0x0B0B))))                # its last step draws nothing
    both = c.add(prog2(track(OA, 1, lmesh(6, c.add(mesh_rec(verts=CUBE, edges=CUBE_E, f=300, near=30, dist=300)), 150, 100, a=(0, 90)), lbolt(6, arcr, 16, 20, (200, 180), seed=0x0C0C))))   # MESH then BOLT in one track
    for i, (p_, T_) in enumerate(((lone, 6), (fade, 6), (both, 12))):
        s2, t = plays([(p_, T_)], t, 0x7480 + 2 * i, seed=sd); st += s2
        st += [step(tk(t), em(play(0, P, sd, 0x7490 + 2 * i), still="END wrote the last step's picture into the shadow: `new` shows it again"))]; t += 100
    s2, t = plays([(up4, 19, p0(3, 1))], t, 0x74A0, seed=sd); st += s2                                         # Arc's program in a PLAY
    st += [step(tk(t), em(play(0, P, sd, 0x74A2), still=SEED_WHY)), step(tk(t + 50), em(play(0, P, lone, 0x74A3), 0, 6)), step(tk(t + 50 + P), wake()),
           step(tk(t + 60 + P), em(retarget(0, (1, 2, 3, 4)), 12))] + [step(tk(t + 50 + k * P), wake()) for k in range(2, 6)]
    vec("v7-lines-bound", [arm(c)] + st, feats=V7_LINES_SETS)

    # v7-lines-order — §13.9 "each new check at its place", verb 10: the kind, opt, h1, the anchor and the record (5) before the
    # areas (2), the none-backdrop rule (2) before the values (12); an eased level past 0..15; a LINES track that meets an
    # in-place track refused (12) — over a still one, over a moving one, waiting it out, under its level backdrop, over TILES —
    # and taken beside it; a SET, a PLAY without OWN, a fire and a COMMIT taken.
    c, ok, sd, over = ln_cache()
    rb4, rm4, bad4 = BR(d=3, br=1, halo=3), c.add(mesh_rec(verts=CUBE, edges=CUBE_E, f=300, near=30, dist=300)), BR(fl=0)
    offa, inn = rect(600, 60, 100, 200), rect(150, 100, 80, 40)
    b_ = lambda n=4, r=rb4, **kw: lbolt(n, r, 40, 0, (40, 39), **kw)
    still, moving = sh(4, lvl=(15, 8)), sh(4, w=(300, 200))
    under = lambda ip, *segs, bd=3, area=inn: c.add(prog2(track(OA, BD_NONE, ip), track(area, bd, *segs), fl=OWN))
    tiles4 = tl(4, c.add(tile_rec(flags=TL, land0=2)))
    ms_ = [(over(ln(4, 2, rb4, 40, 0, w=(0, 0)), area=offa), 5), (over(b_(opt=1), area=offa), 5), (over(b_(opt=0x40), area=offa), 5), (over(b_(h1=1), area=offa), 5),
           (over(b_(anchor=1), area=offa), 5), (over(b_(r=bad4), area=offa), 5), (over(b_(res0=1), area=offa), 5),
           (over(lmesh(4, rm4, 40, 0, opt=1), area=offa), 5), (over(lmesh(4, rm4, 40, 0, h1=1), area=offa), 5),
           (over(b_(lvl=(15, 16)), area=offa), 2), (over(b_(lvl=(15, 16)), bd=BD_NONE), 2), (over(b_(), bd=BD_NONE), 2),                       # areas, then the none-backdrop rule, before the values
           (over(b_(lvl=(15, 16))), 12), (over(lmesh(4, rm4, 40, 0, lvl=(16, 0))), 12), (over(b_(w=(4097, 0))), 12), (over(lmesh(4, rm4, 40, 0, w=(8193, 0))), 12),
           (under(still, b_()), 12), (under(moving, b_()), 12), (under(moving, w2(4), b_()), 12), (under(still, w2(4), lmesh(4, rm4, 40, 0)), 12), (under(moving, b_(), bd=BD_NONE), 12),
           (under(moving, f2(2, 9), b_()), 12), (under(tiles4, b_()), 12), (under(tiles4, w2(4), b_()), 12)]
    s2, t = refused(ok, [play(0, P, m_, 0x7E80 + i) for i, (m_, _) in enumerate(ms_)], 2000, codes=[k for _, k in ms_])
    beside = [(under(still, b_(), area=rect(420, 60, 80, 40)), 4), (under(moving, b_(), area=rect(420, 60, 80, 40)), 4), (under(tiles4, b_(), area=rect(420, 60, 80, 40)), 4)]
    s3, t = plays(beside, t, 0x7EC0, seed=sd)
    nonown = c.add(prog2(track(OA, 3, b_(n=6))))
    st = s2 + s3 + [step(tk(t), em(bind_list(0, NONE, 8, 0, 10, 1), 0, 0), em(bind_set(0, RING, TAP, 0, 0, 0, P, nonown), 0, 0)),
                    step(tk(t + 50), inp(RING, TAP)), step(tk(t + 50), wake())] + [step(tk(t + 50 + k * P), wake()) for k in range(1, 6)]
    st += [step(tk(t + 50 + 7 * P), em(commit(0, 1, 0, 0, nonown), 0, 0))]
    vec("v7-lines-order", [arm(c)] + st, feats=V7_LINES_SETS)

    # v7-lines-budget — §13.9's terms with bit 19, each in a program of exactly 8,000,000 (taken) and 8,000,001 (12): a LINES track's
    # MESH (contours flat and with depth, edges) and BOLT, 20 u a visit beside the track's one 1,024; the streak's sb·512 +
    # 384·vb; an overlay's own 1,024 with its MESH or BOLT at 24 u a visit; the bolt column's nodes and rows.
    c = Cache2(); M = {}
    Rb = lambda **kw: c.add(tile_rec(**kw))
    mr = lambda **kw: c.add(mesh_rec(letters(), **{**dict(tilt=40, vb=3000), **kw}))
    ovl = lambda kind, r, **kw: c.add(ln(0, kind, r, 320, 0, **kw))
    col = dict(sched=SC_BOLT, cx=8, cy=64, flags=TL, land0=2, lift0=1)
    cases = [[track(TOP, 2, lmesh(4, mr(), 320, 60, a=(0, 90)))], [track(TOP, 2, lmesh(4, mr(depth=9, cstep=1), 320, 60, a=(0, 90)))],
             [track(TOP, 2, lmesh(4, c.add(mesh_rec(verts=CUBE, edges=CUBE_E, f=300, near=30, dist=300, vb=9000)), 320, 60, a=(0, 90)))],
             [track(TOP, 2, lbolt(4, BR(d=5, br=3, vb=9000), 320, 0, (300, 119)))], [track(TOP, 2, lbolt(4, BR(d=1, br=2, vb=1), 320, 0, (300, 119)))],
             [track((rect(0, 0, 601, 120), rect(38, 0, 601, 120)), 2, lbolt(4, BR(d=4, br=1, vb=500), 320, 0, (300, 119), xR=300))],        # per lens, one size
             [track(TOP, BD_NONE, tl(4, Rb(flags=TL, land0=2, draw=DR_STREAK, slag=3, sb=900, vb=2000)))],
             [track(TOP, BD_NONE, tl(4, Rb(flags=TL, land0=2, ov=ovl(L_MESH, mr(depth=9), w=(256, 256)))))],
             [track(TOP, BD_NONE, tl(4, Rb(flags=TL, land0=2, ov=ovl(L_BOLT, BR(d=5, br=3, vb=3000), a=(300, 119), w=(4096, 4096)))))],
             [track(TOP, BD_NONE, tl(4, Rb(**col, th=8, ov=ovl(L_BOLT, BR(d=3, br=0, vb=700), a=(300, 119), w=(4096, 4096)))))]]
    items = [o for cs in cases for o in exact(cs)]
    sd = seedp(c); st = []; t = 2000
    for i in range(0, len(items), 2):                                # (taken, refused 12) a case
        s2, t = plays([(items[i], 4)], t, 0x7F20 + i, seed=sd); st += s2
        s2, t = plays([(items[i + 1], 4)], t, 0x7F21 + i, code=12); st += s2
    vec("v7-lines-budget", [arm(c)] + st, feats=V7_LINES_SETS)

    # v7-lines-streak — §13.7's streak: the line from Q(a_t) to Q(a) on each path for old, new and star specks, slag 1 and 8 (past
    # a young speck's age: the tail at its birth), depth on both ends, on one rect and per lens, a phone frame under it, `vb`
    # stopping the step's streaks part-way, ends at the clamp; slag 0 with a streak, twinkle with one, `vb` and slag without (5).
    c, ok, sd, over = ln_cache()
    tone = lambda *segs, area=OA: c.add(prog2(track(area, BD_NONE, *segs), fl=OWN))
    ks = lambda **kw: c.add(sk(**{**dict(draw=DR_STREAK, slag=2, vb=4000), **kw}))
    good = [(tone(tl(12, ks(P=FLK, slag=1), seed=0x5101, lvl=(6, 15), dens=256, S=6)), 12),                                   # flock, slag 1
            (tone(tl(12, ks(P=FLK, slag=8, dep=0x16), seed=0x5102, dens=256, S=6)), 12),                                      # flock, slag 8 past the age; depth 1, D 6
            (tone(tl(12, ks(path=PA_DRIFT, P=DRF, slag=8, dep=0x2F, life=9), seed=0x5103, dens=200, S=5)), 12),               # drift, depth 2, D 15
            (tone(tl(12, ks(path=PA_RADIAL, P=ROUT, dep=0x26), seed=0x5104, lvl=(15, 0), dens=256, S=48)), 12),               # radial out, 48 stars fading
            (tone(tl(12, ks(path=PA_RADIAL, P=RIN, slag=255), seed=0x5105, dens=256, S=9)), 12),                              # radial in, slag 255
            (tone(tl(10, ks(path=PA_DRIFT, P=DRF, dep=0x1F, slag=3), seed=0x5106, dens=256, S=4), area=(OA, OA_R)), 10),      # per lens, depth 1, D 15
            (tone(tl(10, c.add(sk(draw=DR_STREAK, slag=3, vb=4000, span=8, lspan=8, path=PA_DRIFT, P=(-90, -30, 2000, 30, 40, 80, 0, 0))), seed=0x5107, dens=256, S=4), area=rect(0, 0, 640, 48)), 10),   # past the panel's edges
            (tone(tl(8, ks(path=PA_DRIFT, P=(32767, 9000, 32767, 0, 0, 0, 0, 0), slag=1, life=250, nlife=250, land0=200, sb=60), seed=0x5108, dens=256, S=9)), 8),   # heads past ±2^24
            (tone(w2(2), tl(6, ks(P=FLK, span=20, lspan=20), seed=0x5109, dens=256, S=5, tau0=4), w2(2)), 10)]                # WAITs, τ0 4
    good += [(tone(tl(8, ks(path=PA_RADIAL, P=ROUT, slag=3, vb=vb_), seed=0x5110 + vb_, dens=256, S=6)), 8) for vb_ in (1, 7, 60)]   # vb's stop
    st, t = plays(good, tag=0x7500, seed=sd)
    st += [step(tk(t), em(play(0, P, sd, 0x7540), still=SEED_WHY)), step(tk(t + 50), em(play(0, P, tone(tl(10, ks(P=FLK, slag=4), seed=0x5120, dens=256, S=3)), 0x7541), 0, 10)),
           step(tk(t + 50 + P), wake()), step(tk(t + 55 + P), msg(delta(160, 100, 80, 40, 1, pattern(80, 40, 78))))] + [step(tk(t + 50 + k * P), wake()) for k in range(2, 10)]
    t += 50 + 10 * P + 100
    bad = [ks(slag=0), ks(path=PA_TWINKLE), c.add(sk(slag=1)), c.add(sk(vb=1)), ks(draw=3)]
    s2, t = refused(ok, [play(0, P, tone(tl(8, r_, dens=256)), 0x7DD0 + i) for i, r_ in enumerate(bad)], t, codes=[5] * len(bad)); st += s2
    vec("v7-lines-streak", [arm(c)] + st, feats=V7_LINES_SETS)

    # v7-tiles-overlay — §13.8's overlay and §13.5's bolt column: a MESH and a BOLT over the specks, their pixels on no standing
    # tile, at TILES' j with the clock τ, their own seed (with and without the tag), their level falling, per lens; the bolt column by
    # both weights and with `bd` (the right lens's channel after the shift); an act's two halves — by PLAY-AFTER on time and late — with E,
    # the flicker and the seed carried, the strike's step up; refused (5): each rule of the overlay's segment, its record and `ov`
    # itself, its level, scale and progress out of range at a j, the bolt column with a MESH, with none, under a moving start and
    # with a weight below 0; a write over the segment and over its record, each closing the instance.
    c, ok, sd, over = ln_cache()
    BO = bolt_rec(d=5, br=3, fl=2, halo=6, amp=500, vb=900)
    r_bolt, r_mesh = c.add(BO), c.add(mesh_rec(letters(), tilt=40, depth=24, cstep=4, eye=3, vb=900))
    ob = lambda r=None, x=150, y=0, to=(140, 199), **kw: c.add(ln(0, L_BOLT, r_bolt if r is None else r, x, y, a=to, **{**dict(w=(4096, 4096), seed=0x6A09), **kw}))
    om = lambda x=150, y=100, **kw: c.add(ln(0, L_MESH, r_mesh, x, y, **{**dict(w=(51, 256), a=(0, 1024)), **kw}))
    tr = lambda ov, **kw: c.add(tile_rec(**{**dict(flags=TL | T_OLD, lift0=1, land0=6, span=10, lspan=8, jit=1, lag=2, life=5, lv=0x2F, sb=3000, ov=ov, P=FLK), **kw}))
    colm = lambda ov, **kw: tr(ov, **{**dict(sched=SC_BOLT, cx=4, cy=40, span=40, lspan=30), **kw})
    good = [(tone(tl(12, tr(om()), seed=0x6101, dens=256)), 12),                                                              # a MESH growing over a turn
            (tone(tl(12, tr(om(lvl=(15, 0), w=(256, 2560), a=(1024, 2048)), flags=T_USE | T_LAND), seed=0x6102)), 12),          # its level falling as it passes him
            (tone(tl(12, tr(ob(w=(0, 4096), lvl=(8, 8))), seed=0x6103, dens=128, S=4, tau0=5)), 12),                            # a BOLT's leader; τ0 5 under its flicker
            (tone(tl(10, tr(ob(opt=0x80, lvl=(15, 3))), seed=0x6104)), 10),                                                     # σ with the tag
            (tone(tl(10, tr(ob(dx=60, dy=20)), seed=0x6105)), 10),                                                              # its start moving
            (tone(tl(10, tr(ob(xR=120, dx=-30, dxR=30)), seed=0x6106), area=PL), 10),                                           # per lens: xR and dxR read
            (tone(tl(10, tr(ob(r=c.add(bolt_rec(d=4, br=2, halo=6, amp=500, vb=12)))), seed=0x6107)), 10),                       # its own vb, part-way
            (tone(tl(10, tr(ob(), sb=0), seed=0x6108, dens=256)), 10),                                                          # after sb has stopped the specks
            (tone(tl(10, tr(ob(), draw=DR_STREAK, slag=3, vb=40), seed=0x6109, dens=256)), 10),                                 # after a streak's vb
            (tone(tl(12, colm(ob(lvl=(8, 8), w=(0, 4096))), seed=0x610A)), 12),                                                 # the bolt column: down by row and out by distance
            (tone(tl(12, colm(ob(r=c.add(bolt_rec(d=4, br=1, fl=1, halo=4, amp=300, bd=12))), cx=0, cy=90), seed=0x610B)), 12),   # cy alone; bd 12: the right lens's channel shifted
            (tone(tl(12, colm(ob(xR=90, to=(150, 120), y=40), cx=9, cy=0), seed=0x610C), area=PL), 12),                         # cx alone; per lens; rows the channel does not reach
            (tone(tl(14, colm(ob(xR=60), cx=2, cy=60, span=8, lspan=6), seed=0x6111), area=PL), 14),                            # per lens, by distance: each lens's own channel; the key held at 4,095 past some 68 px
            (tone(w2(2), tl(8, colm(ob(lvl=(15, 6))), seed=0x610D), w2(2)), 12)]                                                # WAITs
    st, t = plays(good, tag=0x7580, seed=sd)
    lead = tone(tl(6, colm(ob(lvl=(8, 8), w=(0, 4096)), flags=T_TAKE), seed=0x610E))                                            # the out half: the leader at 8 in its cleared channel
    hold = c.add(easing([136, 1500, 3000, 3700, 3960, 4096]))
    strike = tone(tl(6, colm(ob(lvl=(15, 0)), flags=T_USE | T_LAND | T_GLOW, G=4, land0=7), seed=0x610E, tau0=6, ease=TABLE, table=hold))   # the in half: whole at 15, then fading
    s2, t = after(lead, strike, t, False, 0x75A0); st += s2
    s2, t = after(lead, strike, t, True, 0x75A2); st += s2
    OF = lambda **kw: c.add(ln(kw.pop("n", 0), kw.pop("kind", L_BOLT), kw.pop("r", r_bolt), 150, 0, a=(140, 199), w=kw.pop("w", (4096, 4096)), **kw))
    ovs = [OF(n=1), OF(ease=EASE_OUT), OF(table=9), OF(pref0=0x80 | 9 << 2), OF(pref1=0x80 | 10 << 2), OF(kind=2), OF(opt=1), OF(opt=0x40), OF(h1=1), OF(anchor=1), OF(res0=1), OF(res1=1),
           c.add(seg2(TILES, 0, kind=L_BOLT, src=r_bolt, xL=150, lvl0=15, lvl1=15, w0=4096, w1=4096, aux0=140, aux1=199)), OF(r=c.add(bolt_rec(fl=0))), OF(r=PAST), PAST, 0xFFFE,                               # verb 9; its record's own rule; a record and a segment past the cache
           OF(lvl=(15, 16)), OF(lvl=(16, 15)), OF(w=(4096, 4097)), OF(kind=L_MESH, r=r_mesh, w=(8193, 256))]                       # out of range at j n, at j 0
    bad = [tr(o) for o in ovs] + [colm(om()), colm(0xFFFF), colm(ob(dx=1)), colm(ob(dy=1)), colm(ob(), cx=-1), colm(ob(), cy=-1)]
    bads = [play(0, P, tone(tl(8, r_)), 0x7E00 + i) for i, r_ in enumerate(bad)] + [play(0, P, tone(tl(8, colm(ob(xR=150, dxR=1))), area=PL), 0x7E3F)]
    s2, t = refused(ok, bads, t, codes=[5] * len(bads)); st += s2
    s2, t = plays([(tone(tl(8, colm(ob(xR=9, dxR=1)), seed=0x610F)), 8)], t, 0x75B0, seed=sd); st += s2                            # one rect set: xR and dxR not read
    SG = lambda r4: ln(0, L_BOLT, r4, 150, 0, a=(140, 199), w=(4096, 4096))
    TR = lambda o4: tile_rec(flags=TL | T_OLD, lift0=1, land0=6, span=10, lspan=8, jit=1, lag=2, life=5, lv=0x2F, sb=3000, ov=o4, P=FLK)
    ends = [(BO, lambda o4: tone(tl(8, c.add(TR(c.add(SG(o4)))), seed=0x6120))), (SG(r_bolt), lambda o4: tone(tl(8, c.add(TR(o4)), seed=0x6121))),
            (TR(ob()), lambda o4: tone(tl(8, o4, seed=0x6122)))]                                                                # the overlay's record, its segment, the tile record naming it
    st, t = at_end(st, t, ok, [(b[:-4], p) for b, p in ends], 0x7E50)
    for i, (b, p) in enumerate(ends): st, t = to_the_end(st, t, sd, b, p, 8, 0x75B8 + i)
    parts = {"r": (16, lambda at: BO), "s": (40, lambda at: SG(at["r"])), "t": (48, lambda at: TR(at["s"])),
             "p": (60, lambda at: prog2(track(OA, BD_NONE, tl(8, at["t"], seed=0x6110)), fl=OWN))}
    for i, names in enumerate(("srtp", "rtps", "rstp", "stpr")):
        at = laid(c, {k: parts[k] for k in names})
        w = ((at["s"], SG(at["r"])[:4]), (at["s"] + 9, SG(at["r"])[36:]), (at["r"], BO[:4]), (at["r"] + 3, BO[12:]))[i]         # over the segment's ends, over its record's
        st, t = closing(st, t, sd, at["p"], w, 0x75C0 + 2 * i)
    vec("v7-tiles-overlay", [arm(c)] + st, feats=V7_LINES_SETS)

    # v7-lines-fold-* — §7.2's fold invariant (pairs: every step, a few): MESH, BOLT, Arc's two tracks, the streak, an overlay (a MESH) and
    # the bolt column (its BOLT over it).
    def f_line(what):
        def build():
            c = Cache2()
            if what == "arc":
                strip = c.add(image2(200, 90, runs_pattern(200, 90, 23)))
                r4 = c.add(bolt_rec(d=4, amp=64, halo=4, vb=300))
                return c, c.add(prog2(track((rect(100, 120, 200, 60), rect(110, 120, 200, 60)), 0, d2(10, strip, 0, 0, dy=-24, ease=EASE_OUT)),
                                      track((rect(100, 120, 200, 60), rect(110, 120, 200, 60)), BD_NONE, lbolt(6, r4, 16, 36, (100, 30), xR=16, dy=-16, lvl=(15, 0), opt=0x80, seed=0x4A2C), w2(4))))
            if what in ("mesh", "bolt"):
                sg = lmesh(10, c.add(mesh_rec(letters(), tilt=40, depth=24, cstep=4, eye=3, vb=900)), 150, 100, w=(51, 400), a=(0, 900), lvl=(6, 15)) if what == "mesh" else \
                    lbolt(10, c.add(bolt_rec(d=5, br=3, fl=2, halo=6, amp=500, bd=3, vb=900)), 150, 0, (140, 199), w=(500, 4096), seed=0x7001)
                return c, c.add(prog2(track(OA, BD_NEW, sg), fl=OWN))
            if what == "streak": r4 = c.add(sk(path=PA_RADIAL, P=ROUT, draw=DR_STREAK, slag=3, dep=0x26, vb=4000))
            else:
                kind = L_MESH if what == "overlay" else L_BOLT
                rec = c.add(mesh_rec(letters(), tilt=40, depth=24, cstep=4, eye=3, vb=900) if kind == L_MESH else bolt_rec(d=5, br=3, fl=2, halo=6, amp=500, bd=3, vb=900))
                o4 = c.add(ln(0, kind, rec, 150, 100 if kind == L_MESH else 0, a=(0, 900) if kind == L_MESH else (140, 199), w=(51, 256) if kind == L_MESH else (0, 4096), lvl=(15, 5), seed=0x7002))
                r4 = c.add(sk(ov=o4, P=FLK) if kind == L_MESH else sk(ov=o4, P=FLK, sched=SC_BOLT, cx=4, cy=40, span=40, lspan=30))
            return c, c.add(prog2(track(OA, BD_NONE, tl(10, r4, seed=0x7003, dens=256, S=4)), fl=OWN))
        return build
    for what in ("mesh", "bolt", "arc", "streak", "overlay", "column"):
        pair(f"v7-lines-fold-{what}", f_line(what), 10, (3, 7, 9), feats=V7_LINES_SETS)

    # v7-lines-readings — five programs, each for a rule of §13.8 (and §13.9's values) that the files above answer alike when it is
    # read otherwise: the order of CONTOURS' lines, seen where `vb` stops them (loop by loop: a point's front line, its back line,
    # its connector); the order of BOLT's branches, `vb` stopping inside the second of three; a midpoint's `>> 1` of a negative odd
    # sum (a channel along x 0: the floor, not the quotient); the offset axis from this step's start, not the first step's (the
    # start crosses |dx| = |dy| at its fourth step: x, then y); the scale checked at every step (a table past 8,192 at its middle
    # alone, both ends inside: 12).
    c, ok, sd, over = ln_cache()
    TWO = [[(-60, -40), (10, -46), (-4, 30), (-52, 38)], [(20, -40), (70, -30), (58, 36), (16, 28)]]
    CO = lambda vb: c.add(mesh_rec(TWO, f=1000, near=100, dist=1000, eye=3, tilt=40, depth=24, cstep=1, vb=vb))
    good = [(over(lmesh(6, CO(44), 150, 100, a=(40, 200))), 6),
            (over(lbolt(6, c.add(bolt_rec(d=4, br=3, amp=160, bd=2, vb=21)), 150, 0, (140, 199), seed=0x7F83)), 6),
            (over(lbolt(6, c.add(bolt_rec(d=4, br=1, amp=201, vb=900)), 0, 0, (0, 199), seed=0x5A2C)), 6),
            (over(lbolt(6, c.add(bolt_rec(d=4, br=1, fl=2, halo=3, amp=160, vb=900)), 150, 10, (160, 120), dx=-120, dy=90, seed=0x5A01)), 6)]
    st, t = plays(good, tag=0x7600, seed=sd)
    s2, t = refused(ok, [play(0, P, over(lmesh(4, CO(900), 150, 100, w=(0, 8000), ease=TABLE, table=c.add(easing([2000, 5000, 4500, 4096])))), 0x7E78)], t, codes=[12]); st += s2
    vec("v7-lines-readings", [arm(c)] + st, feats=V7_LINES_SETS)

    # v7-tl-order-c5t — §13.10 on the builds without bit 19: verb 10 (a MESH, a BOLT) and TILES with a streak, an overlay and the bolt
    # column, each well formed, refused (5).
    c, ok, sd, over = ln_cache()
    rb4 = c.add(bolt_rec(d=3, br=1, halo=3)); o4 = c.add(ln(0, L_BOLT, rb4, 150, 0, a=(140, 199), w=(4096, 4096)))
    five = [over(lmesh(6, c.add(mesh_rec(verts=CUBE, edges=CUBE_E, f=300, near=30, dist=300)), 150, 100)), over(lbolt(6, rb4, 150, 0, (140, 199))),
            c.add(prog2(track(OA, 3, lbolt(6, rb4, 150, 0, (140, 199)))))] + \
           [c.add(prog2(track(OA, BD_NONE, tl(8, c.add(r_))), fl=OWN)) for r_ in (sk(P=FLK, draw=DR_STREAK, slag=2, vb=900), sk(P=FLK, ov=o4), sk(P=FLK, sched=SC_BOLT, cx=4, cy=40, ov=o4))]
    s2, t = refused(ok, [play(0, P, p_, 0x7E70 + i) for i, p_ in enumerate(five)] + [bind_set(0, RING, TAP, 0, 0, 0, P, five[2])], 2000, codes=[5] * 7)
    vec("v7-tl-order-c5t", [arm(c)] + s2, feats=V7_NOLINES_SETS)

    # -------------------------------------------------------------------------------------------------------------------
    # §8.5's `scale` (DamageCaps bit 25): ROWS opt bit 0, one plain row at a height H(t) of its pitch P.
    from copy import deepcopy
    RS_SIZES = ((6, 10), (7, 12), (5, 9), (8, 11), (4, 8), (9, 13))
    def rs_font(c, seed):
        """Six glyph records and the font naming them in turn (code c → glyph (c − 32) mod 6), and their levels."""
        lv = [pattern(w, h, seed + i) for i, (w, h) in enumerate(RS_SIZES)]
        gs = [c.add(glyph(w, h, lv[i])) for i, (w, h) in enumerate(RS_SIZES)]
        return c.add(font224([gs[k % 6] for k in range(224)])), lv
    def rs_text(s_): return [(ord(ch), 4 if ch == " " else RS_SIZES[(ord(ch) - 32) % 6][0] + 1) for ch in s_]
    def scaled(n, tab, w, an=0, m=1, opt=0, **kw): return rws(n, tab, m, opt=opt | 1, w0=w[0], w1=w[1], anchor=an, **kw)
    OVER = [-700, 600, 2100, 4400, 4900, 4096]                              # below 0 at its first step and past 4,096 before its last

    # v7-rows-scale — §8.5 "H(t) = w0 + (((w1 − w0)·E[t] + 2048) >> 12) ... drawn row o (0 ≤ o < H) stands at panel row Y_H + o and
    # shows the box's row ρ(o) = ⌊(2o + 1)·P / (2H)⌋": the three anchors over an even and an odd pitch, rising and falling, H at 0, 1
    # and P; an ease that leaves 0..4,096 with every H inside 0..P; RUNs, a PIECE and FILLs (one of level 0 over ink) in record order;
    # ink above and below the box (rows −3..−1 and P and on: not drawn); a row partly outside the area on each of its sides and one
    # that crosses it; a pitch of 101; a WAIT before a segment with w0 = 0 and its hold after the end (Crush's row by itself); RING,
    # plain, and a row past a plain table's end (nothing); a per-lens track; a height from a parameter; opt bit 7 beside it; an OWN
    # program. Then one play at every step and the same folded: "same" names each step both make.
    c = Cache2(); fnt, _ = rs_font(c, 801); sd = seedp(c)
    pc4, big4 = c.add(image2(14, 12, pattern(14, 12, 811))), c.add(image2(70, 90, runs_pattern(70, 90, 812)))
    ra = c.add(rec_(-3, 26, fill_(0, 0, 90, 16, L=5), run_(fnt, 2, 1, rs_text("ABC DEF")), piece_(pc4, 60, 2, L=12), fill_(20, 4, 9, 5, L=0),
                    run_(fnt, 80, -3, rs_text("BE"), L=9), fill_(100, 10, 30, 13, L=11)))      # rows −3..−1 and 17..22 lie outside a box of 16 or 17
    rb = c.add(rec_(0, 14, run_(fnt, 0, 0, rs_text("CAFE")), fill_(3, 6, 40, 1, L=14)))
    rc = c.add(rec_(0, 120, piece_(big4, 4, 6), fill_(90, 0, 8, 101, L=7), fill_(100, 100, 40, 1, L=13), run_(fnt, 80, 44, rs_text("DAB"))))
    t16, t17, t101 = c.add(tab_([ra, rb], pitch=16)), c.add(tab_([ra, rb], pitch=17)), c.add(tab_([rc], pitch=101))
    r17 = c.add(tab_([ra, rb], pitch=17, ring=True))
    ov = dict(ease=TABLE, table=c.add(easing(OVER)))
    A8 = rect(40, 100, 260, 60)
    one = lambda *segs, area=A8, bd=3, fl=0: c.add(prog2(track(area, bd, *segs), fl=fl))
    rise = one(scaled(9, t17, (0, 17), 2, x=50, y=120, ease=EASE_OUT))
    good = [(one(scaled(8, t16, (0, 16), 0, x=50, y=120)), 8), (one(scaled(8, t16, (16, 0), 1, x=50, y=120)), 8), (one(scaled(8, t16, (1, 16), 2, x=50, y=120)), 8),
            (one(scaled(8, t17, (17, 1), 0, x=50, y=120, lvl=(15, 4))), 8), (one(scaled(8, t17, (0, 17), 1, x=50, y=120, ease=EASE_OUT)), 8), (rise, 9),
            (one(scaled(6, t17, (3, 14), 1, x=50, y=120, **ov)), 6),                                                            # 1 at E −700, 16 at 4,900
            (one(scaled(5, t16, (16, 16), 2, x=50, y=120, dx=30, dy=-9)), 5), (one(scaled(5, t17, (1, 1), 1, x=50, y=120, dy=9)), 5),
            (one(scaled(8, t17, (4, 17), 0, x=20, y=90, dx=40, dy=4), area=rect(40, 100, 90, 12)), 8),                       # cut on every side
            (one(scaled(8, t17, (17, 5), 2, first=1, x=50, y=70, dy=90)), 8),                                                 # in at the top, out at the bottom
            (one(scaled(7, t101, (0, 101), 1, x=60, y=300), area=rect(40, 290, 200, 120)), 7),
            (one(scaled(7, t101, (90, 33), 2, x=60, y=-40), area=rect(40, 0, 200, 50)), 7),                                   # past the panel's top
            (one(w2(3), scaled(5, t17, (0, 17), 0, x=50, y=120, ease=EASE_OUT), w2(2)), 10),
            (one(scaled(4, t17, (0, 17), 1, x=50, y=120), scaled(4, t17, (17, 6), 1, x=50, y=120)), 8),                       # two in one track
            (one(scaled(4, r17, (6, 17), 0, first=-1, x=50, y=120)), 4), (one(scaled(4, r17, (6, 17), 0, first=2, x=50, y=120)), 4),
            (one(scaled(4, t17, (6, 17), 0, first=2, x=50, y=120)), 4),
            (one(scaled(8, t17, (2, 17), 1, x=50, xR=62, y=120, dx=20, dxR=-20), area=(A8, rect(52, 100, 260, 60))), 8),
            (one(scaled(6, t17, (9, 2), 0, x=50, y=120, pref0=pref(1, F_W0))), 6, (0, 17)), (one(scaled(6, t17, (0, 0), 2, x=50, y=120, pref0=pref(0, F_W0), pref1=pref(1, F_W1))), 6, (12, 0)),
            (one(scaled(6, t17, (0, 17), 1, x=50, y=120, opt=0x80, seed=9)), 6), (one(scaled(6, t17, (0, 17), 2, x=50, y=120), bd=BD_NEW, fl=OWN), 6)]
    st, t = plays(good, tag=0x7A00, seed=sd)
    st = [arm(c)] + st
    runs = []
    for wk in (range(1, 9), (3, 7, 8)):
        st += [step(tk(t), em(play(0, P, sd, 0x7A7E), still=SEED_WHY)), step(tk(t + 50), em(play(0, P, rise, 0x7A7F), 0, 1 + len(wk)))]
        runs.append({k: len(st) + i for i, k in enumerate(wk)})
        st += [step(tk(t + 50 + k * P), wake()) for k in wk]
        t += 10 * P + 200
    vec("v7-rows-scale", st, feats=V7_SCALE_SETS, same=[[runs[0][k], runs[1][k]] for k in runs[1]])

    # v7-rows-scale-pic — §6.6's reading of §8.5's box: over a level-0 backdrop a scaled row is its box's P rows, painted here into one
    # v2 record (each item in record order, ⌊s·L / 15⌋ for a source other than 0, a FILL L; rows outside 0..P − 1 left out), DRAWn with
    # the same heights, anchor, ease, place and lvl(t). The keyframe again between two plays; "same" names each pair of steps.
    c = Cache2(); fnt, lv = rs_font(c, 821)
    pimg = pattern(9, 7, 831); prec = c.add(image2(9, 7, pimg))
    BOXW = 70
    R = [("F", 0, 1, 20, 9, 5), ("R", 1, 0, rs_text("ABC"), 15), ("P", 30, 9, 9), ("F", 4, 5, 9, 3, 0), ("R", 40, -4, rs_text("BD"), 13), ("F", 60, 10, 8, 14, 10)]
    rrec = c.add(rec_(-4, 30, *[fill_(i[1], i[2], i[3], i[4], L=i[5]) if i[0] == "F" else run_(fnt, i[1], i[2], i[3], L=i[4]) if i[0] == "R"
                                else piece_(prec, i[1], i[2], L=i[3]) for i in R]))
    def box_picture(P_):
        cv = [0] * (BOXW * P_)
        def put(x_, y_, v_):
            assert 0 <= x_ < BOXW
            if 0 <= y_ < P_: cv[y_ * BOXW + x_] = v_
        def ink(px, w_, h_, x0, y0, L):
            for k in range(w_ * h_):
                if px[k]: put(x0 + k % w_, y0 + k // w_, px[k] * L // 15)
        for i in R:
            if i[0] == "F":
                for k in range(i[3] * i[4]): put(i[1] + k % i[3], i[2] + k // i[3], i[5])
            elif i[0] == "P": ink(pimg, 9, 7, i[1], i[2], i[3])
            else:
                pen = i[1]
                for cd, a_ in i[3]:
                    if cd != 32: ink(lv[(cd - 32) % 6], *RS_SIZES[(cd - 32) % 6], pen, i[2], i[4])
                    pen += a_
        return cv
    st, same, t = [arm(c)], [], 2000
    for i, (P_, w_, an_, kw) in enumerate(((16, (1, 16), 0, dict(ease=EASE_OUT)), (16, (16, 3), 1, {}), (16, (5, 14), 2, dict(ease=TABLE, table=c.add(easing(OVER)), lvl=(12, 3))),
                                           (17, (17, 1), 0, {}), (17, (2, 17), 1, dict(ease=EASE_OUT)), (17, (16, 7), 2, {}))):
        at = {**dict(x=104, y=112, dx=6, dy=5, lvl=(15, 3)), **kw}
        pic4, tb4 = c.add(image2(BOXW, P_, box_picture(P_))), c.add(tab_([rrec], pitch=P_))
        for j, s_ in enumerate((d2(6, pic4, h0=w_[0], h1=w_[1], anchor=an_, **at), scaled(6, tb4, w_, an_, **at))):
            p_ = c.add(prog2(track(rect(100, 100, 80, 40), 0, s_)))
            st += [step(tk(t), msg(kf)), step(tk(t + 50), em(play(0, P, p_, 0x7A80 + 2 * i + j), 0, 6))] + [step(tk(t + 50 + k * P), wake()) for k in range(1, 7)]
            t += 400
        n_ = len(st)
        same += [[n_ - 15 + k, n_ - 7 + k] for k in range(7)]
    st[0] = arm(c)                                                          # the cache with every record of the pairs
    vec("v7-rows-scale-pic", st, feats=V7_SCALE_SETS, same=same)

    # v7-rows-scale-order — §8.5 "Its refusals, in order": (1) opt bit 0 on kinds 0 and 1; (2) beside opt bits 1–6; (3) role 1 and 2;
    # (4) m 0, 2 and 33; (5) an anchor of 3 or with one of bits 2–7; (6) both heights 0 — each 5, a SET deciding them with every
    # parameter 0; then the areas and `none` (2); then a pitch below 1 and a height outside 0..P at the first step, at the last, and
    # between them, on both sides (12), a row that names nothing too; each of the first two before what follows it; a RETARGET (12).
    c = Cache2(); fnt, _ = rs_font(c, 841); ok = okp(c)
    al = c.add(alphabet(range(65, 71)))
    rec4 = c.add(rec_(0, 14, run_(fnt, 2, 0, rs_text("ABC"))))
    tb16 = c.add(tab_([rec4, rec4], pitch=16, alpha=al))
    cells4 = c.add(cell_table([c.add(cell_list(al, 0, [cell(4, 4, 9, 13, fnt, 65, 66)]))])); rain4 = c.add(rain_rec(4, 2, 9, 13, fnt, al))
    sg = lambda w_=(0, 16), an_=0, n=4, tab=None, **kw: scaled(n, tb16 if tab is None else tab, w_, an_, **{**dict(x=24, y=22), **kw})
    p5 = lambda s_, **kw: c.add(prog2(track(kw.pop("area", rect(20, 20, 300, 60)), kw.pop("bd", 1), s_), bad=True, **kw))
    shapes = [gly(4, CELLS, cells4, opt=1), gly(4, RAIN, rain4, opt=1)] + [sg(opt=1 << b_) for b_ in range(1, 7)] + \
        [sg(role=1), sg(role=2), sg(role=1, opt=8), sg(role=1, noise=2), sg(m=0), sg(m=2), sg(m=33), sg(an_=3)] + [sg(an_=1 << b_) for b_ in range(2, 8)] + \
        [sg((0, 0)), sg((0, 0), 1), sg(noise=1), sg(aux1=1 | 0x40), sg(tab=c.add(tab_([rec4], n=0)))]
    ms = [(play(3, P, p5(s_), 0x7AA0 + i), 5) for i, s_ in enumerate(shapes)]
    both = p5(sg((0, 0), pref0=pref(0, F_W0), pref1=pref(1, F_W1)))          # both heights from parameters: 5 at a SET, taken by a PLAY
    ms += [(bind_set(0, RING, TAP, 0, 0, 0, P, both, [(0, 16), (0, 16)]), 5), (play(3, P, both, 0x7AC6), 5)]
    off = rect(600, 20, 100, 60)
    ms += [(play(3, P, p5(sg((0, 0)), area=off), 0x7AC7), 5), (play(3, P, p5(sg((0, 17)), area=off), 0x7AC8), 2), (play(3, P, p5(sg((0, 17)), bd=BD_NONE), 0x7AC9), 2)]
    flat, neg = c.add(tab_([rec4], pitch=0, alpha=al)), c.add(tab_([rec4], pitch=-16, alpha=al))
    ez = lambda *E: dict(n=len(E), ease=TABLE, table=c.add(easing(list(E))))
    vals = [sg((0, 1), tab=flat), sg((1, 0), tab=neg), sg((0, 17)), sg((17, 0)), sg((17, 17)), sg((0, 0xFFFF)), sg((0xFFF0, 4)), sg((0x8000, 0x8000)),
            sg((0, 16), **ez(2000, 4400, 4096)), sg((8, 4), **ez(-9000, 2000, 4096)), sg((4, 8), **ez(-5000, 2000, 4096)), sg((0, 16), **ez(-300, 2000, 4096)),
            sg((0, 17), first=2), sg((0, 17), first=-1), sg((0, 1), first=5, tab=flat)]
    ms += [(play(3, P, p5(s_), 0x7AD0 + i), 12) for i, s_ in enumerate(vals)]
    ms += [(play(3, P, both, 0x7AE0, P=(17, 3)), 12), (play(3, P, both, 0x7AE1, P=(3, -1)), 12)]
    st, t = refused(ok, [m_ for m_, _ in ms], 2000, tag=0x7B00, codes=[k_ for _, k_ in ms])
    st += [step(tk(t), em(play(0, P, c.add(prog2(track(rect(20, 20, 300, 60), 1, sg((3, 16), 1, n=6)))), 0x7AE8), 0, 2)), step(tk(t + P), wake()),
           step(tk(t + P + 5), em(retarget(0), 12)), step(tk(t + 2 * P), wake()),
           step(tk(t + 300), em(play(0, P, both, 0x7AE9, P=(4, 16)), 0, 2)), step(tk(t + 300 + P), wake())]
    vec("v7-rows-scale-order", [arm(c)] + st, feats=V7_SCALE_SETS)

    # v7-rows-scale-c5f — §8.7 on the builds without bit 25: opt bit 0 with fields a bit-25 build takes, played and SET (5).
    c = Cache2(); fnt, _ = rs_font(c, 851); ok = okp(c)
    tb16 = c.add(tab_([c.add(rec_(0, 14, run_(fnt, 2, 0, rs_text("ABC"))))], pitch=16))
    ps = [c.add(prog2(track(rect(20, 20, 300, 60), 1, scaled(4, tb16, w_, an_, x=24, y=22, opt=o_)))) for w_, an_, o_ in (((0, 16), 0, 0), ((16, 1), 1, 0), ((16, 16), 2, 0x80))]
    ms = [play(3, P, p_, 0x7AF0 + i) for i, p_ in enumerate(ps)] + [bind_set(0, RING, TAP, 0, 0, 0, P, ps[0])]
    st, t = refused(ok, ms, 2000, tag=0x7B80, codes=[5] * len(ms))
    vec("v7-rows-scale-c5f", [arm(c)] + st, feats=V7_NOSCALE_SETS)

    # v7-rows-scale-budget — §8.5 "the segment's row, when it names a record, adds 64 + 4·min(P, Ha) once, whatever the heights":
    # programs of exactly 8,000,000 (taken), each beside one refused (12) — one unit over, a FILL one pixel wider, with P below the
    # area's height and above it; 128 over, the same row at its whole pitch without the option and with it (the whole term); 1,808
    # over, a scaled row past a plain table's end (nothing) and wrapped (the term and the row's items).
    c = Cache2(); fnt, _ = rs_font(c, 861)
    full = rect(0, 0, 640, 480)
    G4 = c.add(rec_(0, 14, run_(fnt, 2, 0, rs_text("AB"))))
    def capped(cc, fills, pitch, scale=True, second=None, reg=True):
        r_ = cc.add(rec_(0, 255, run_(fnt, 2, 0, rs_text("ABC")), *[fill_(0, 0, w_, h_) for w_, h_ in fills]))
        tb_ = cc.add(tab_([r_], pitch=pitch))
        tr = [track(full, 0, scaled(4, tb_, (3, min(pitch, 480)), 1) if scale else rws(4, tb_, 1))]
        if second is not None: tr.append(track(rect(20, 20, 300, 60), 1, scaled(4, second, (0, 16), first=1)))
        return cc.add(prog2(*tr, reg=reg))
    def at_cap(pitch, **kw):
        cc = deepcopy(c)
        fl_ = fillers(CAP - cost(cc.buf, capped(cc, [], pitch, reg=False, **kw)))
        p_ = capped(c, fl_, pitch, **kw)
        assert cost(c.buf, p_) == CAP, cost(c.buf, p_)
        return p_, fl_
    wider = lambda fl_: fl_[:-1] + [(fl_[-1][0] + 1, 1)]
    pairs = []
    for pitch in (16, 600):
        p_, fl_ = at_cap(pitch); pairs.append((p_, capped(c, wider(fl_), pitch)))
        assert cost(c.buf, pairs[-1][1]) == CAP + 1
    p_, fl_ = at_cap(16, scale=False); pairs.append((p_, capped(c, fl_, 16)))
    assert cost(c.buf, pairs[-1][1]) == CAP + 64 + 4 * 16
    past, wrap = c.add(tab_([G4], pitch=16)), c.add(tab_([G4], pitch=16, ring=True))
    p_, fl_ = at_cap(16, second=past); pairs.append((p_, capped(c, fl_, 16, second=wrap)))
    assert cost(c.buf, pairs[-1][1]) > CAP
    st, t = [arm(c)], 2000
    for i, (a_, o_) in enumerate(pairs):
        st += [step(tk(t), em(play(0, P, a_, 0x7BE0 + 2 * i), 0, 2)), step(tk(t + P), wake()),
               step(tk(t + P + 5), em(play(0, P, o_, 0x7BE1 + 2 * i), 12)), step(tk(t + 2 * P), wake())]
        t += 300
    vec("v7-rows-scale-budget", st, feats=V7_SCALE_SETS)
    return v

def vectors_v8(kf):
    """The v8 inputs (`FIRMWARE.md` §8.10): `v8-beats-*` — §8.6 BEATS (mode 26 sub 10, DamageCaps bit 26, flag bit 7), a Pulse
    schedule with a start and a depth for each beat. Four list the next image's word alone (V8_SETS); `v8-beats-none`, the
    refusals of the builds without bit 26, lists those (V8_NONE_SETS). Each step's `B` is the levels each lens posted; the stock
    byte is the `brightness` op's (50 at reset); every engine message and wake follows a tick op in its step. Every vector
    carries an "intent" key as the v7 set's: one entry a message — its step and op, the code it is meant to get and, for a
    taken PULSE or BEATS, the last step of the window in which it posts a level ("to"; ConformanceVectorTest fails where it
    posts none, unless the entry says why: "still")."""
    v = []
    P = 34                                                        # §5.3's starting period
    def em(m, code=0, span=1, still=None):
        o = msg(m); o["_i"] = (code, span, still); return o
    END = lambda: em(PULSE_END, still="count 0: a clear")
    def vec(name, steps, feats=V8_SETS):
        intent = []
        for i, st_ in enumerate(steps):
            for j, op in enumerate(st_["ops"]):
                if "_i" not in op:
                    assert "msg" not in op or op["msg"][:2] != "1a", f"{name}: an engine message with no intent at {i, j}"
                    continue
                code, span, still = op.pop("_i")
                e = {"step": i, "op": j, "code": code}
                if code == 0: e["to"] = i + span - 1
                if still: e["still"] = still
                intent.append(e)
        v.append({"name": name, "steps": steps, "contract": 2, "start": "zero", "panel": True, "features": list(feats), "intent": intent})
    def arm(t, *more):
        return step(tk(t), {"lease": "acquire"}, flags(FULL5 | PF), page(True), msg(kf), *more)
    def wakes(*ts): return [step(tk(t_), wake()) for t_ in ts]
    def played(t, m, at, *before, still=None):
        """A message taken at t, a wake at each t + d of `at`; its window is all of them."""
        return [step(tk(t), *before, em(m, span=1 + len(at), still=still))] + wakes(*[t + d for d in at])

    # v8-beats-play — its first engine message is a BEATS (it makes the thread: a host pin). Three beats at uneven gaps with
    # unlike depths and both signs: wakes at a start, on and off the grid, at a peak, twice at one grid point, at the swell's
    # end, between swells and past the end. The same shape woken so late that a whole swell is missed (none is made up). A
    # first start above 0. Attack 0 (the peak at the start itself) and attack 255. `brightness` 100 (a swell posts nothing, a
    # dip does), 2 (neither), 90 (25 above it is over 100: 100 posted, then a dip) and a stored 1 (the floor's 2). In a batch
    # with a fill. W beside a drawing instance: the earlier of the two. The phone's own form: t0 < 0 names the beat whose
    # swell has ended, attack 32, decay 192. The limits played: 256 beats 342 ticks apart from t0 -65,536, woken in the
    # 192nd, in the last and at the end, and starts past 65,535 and past 131,071 (the word's third byte). The lease is
    # renewed before each of those two.
    THREE = [(0, 10), (500, -20), (1_400, 25)]
    c = Cache2()
    pd = c.add(prog2(track(rect(20, 20, 200, 40), 1, f2(6, 9))))
    st = [arm(1000, *[msg(m) for m in c.messages()])]
    st += played(2000, beats(0, 64, 128, THREE), (0, 32, 50, 64, 70, 130, 192, 300, 512, 560, 700, 1_408, 1_470, 1_580, 1_600, 1_700))
    st += played(4000, beats(0, 64, 128, THREE), (64, 1_470, 1_600))                          # beat 1's swell missed whole
    st += played(6000, beats(0, 64, 128, [(300, -15), (900, 15)]), (0, 128, 319, 320, 384, 500, 928, 960, 1_100))
    st += played(8000, beats(0, 0, 200, [(0, 10), (342, -10)]), (0, 96, 224, 352, 576))
    st += played(9000, beats(0, 255, 87, [(0, 10), (342, 20)]), (128, 256, 320, 352, 608, 700))
    st += played(10_000, beats(0, 64, 64, [(0, 20), (400, -20)]), (64, 128, 416, 448, 544), {"brightness": 100})
    st += played(11_000, beats(0, 64, 64, [(0, -25), (400, 25)]), (64, 128, 448, 544), {"brightness": 2}, still="2 · 25 / 100 rounds to 0")
    st += played(12_000, beats(0, 64, 64, [(0, 25), (400, -25)]), (32, 64, 96, 128, 448, 544), {"brightness": 90})
    st += played(13_000, beats(0, 64, 64, [(0, -25)]), (64, 128), {"brightness": 1})
    st += [step(tk(14_000), {"brightness": 50}, em(batch(fill(rect(300, 300, 40, 20), 5), beats(0, 32, 64, [(0, -8), (350, 12)])), span=5))]
    st += wakes(14_032, 14_064, 14_384, 14_448)
    st += [step(tk(16_000), em(beats(0, 100, 200, [(0, 15), (500, -15)]), span=12), em(play(0, P, pd, 0x7C00), span=6))]
    st += wakes(*[16_000 + P * k for k in range(1, 6)], 16_200, 16_310, 16_512, 16_600, 16_700, 16_830)
    st += played(18_000, beats(-258, 32, 192, [(0, 18), (613, 9), (1_230, -14), (1_846, 22)]),
                 (0, 100, 382, 414, 478, 600, 990, 1_022, 1_200, 1_598, 1_630, 1_800, 1_840))
    st += played(70_000, beats(-65_536, 32, 192, [(342 * k, 25 if k % 2 else -25) for k in range(256)]),
                 (0, 15, 47, 21_700, 21_728, 21_900), {"lease": "acquire"})
    st += played(100_000, beats(-65_536, 32, 192, [(0, 5), (66_000, -20), (155_000, 25)]), (0, 464, 512, 800, 89_472, 89_504, 89_700), {"lease": "acquire"})
    vec("v8-beats-play", st)

    # v8-beats-replace — each form over the other mid-swell, a BEATS over a BEATS mid-swell, one whose T0 is still ahead over
    # a swelled panel (back to b until its first beat); count 0 of sub 9 over a BEATS mid-swell (the restore at the next
    # wake, and nothing after it); the stock byte changed mid-swell, followed by the next wakes; a stock byte that becomes
    # the posted level, so that the end's wake posts nothing and the mark clears: the byte changed again, nothing posted.
    TWO = [(0, 15), (600, -15)]
    st = [arm(1000)]
    st += played(2000, pulse(0, 102_400, 6, 10, 64, 128), (32, 64))
    st += played(2070, beats(0, 32, 64, TWO), (0, 32, 64, 128, 416, 620, 650, 720))             # none of the PULSE's beats at 400, 800
    st += played(3000, beats(0, 64, 128, [(0, 20), (450, -20), (1_000, 20)]), (64,))
    st += played(3080, pulse(0, 102_400, 2, -10, 64, 128), (0, 64, 200, 416, 464, 640, 1_000))  # none of the BEATS' beats at 370, 920
    st += played(5000, beats(0, 64, 128, [(0, 20), (450, -20)]), (64,))
    st += played(5070, beats(-64, 64, 128, [(0, -25), (342, 25)]), (0, 60, 150, 282, 342, 500))
    st += played(6000, beats(0, 64, 128, [(0, 12)]), (64,))
    st += played(6070, beats(200, 64, 128, [(100, 12)]), (0, 200, 330, 370, 500))
    st += played(7000, beats(0, 64, 128, TWO), (64,))
    st += [step(tk(7080), END())] + wakes(7080, 7090, 7664)
    st += played(8000, beats(0, 64, 128, [(0, 20), (400, 20)]), (64,)) + [step(tk(8070), {"brightness": 80})] + wakes(8096, 8160, 8200, 8464, 8600)
    st += played(9000, beats(0, 64, 128, [(0, 20)]), (64,), {"brightness": 50}) + [step(tk(9070), {"brightness": 60})] + wakes(9200)
    st += [step(tk(9300), {"brightness": 70})] + wakes(9300)
    vec("v8-beats-replace", st)

    # v8-beats-release — §5.6's release points mid-swell, as `v6-pulse-release`: a lapse noticed by a fill and by a BEATS
    # (each refused 3), FB_RELEASE, a fresh acquire after a lapse no message noticed, mode 11 — each ends the schedule, and
    # the wake after it posts the restore once with the flags clear; a renewal, a page rebuild's live keyframe and a disarm
    # of flag bit 7 end nothing. Each case: beats at 0 and 400 with unlike depths, a wake in the first swell, the act, then
    # wakes where a schedule that plays on posts another level and one that ended posts b.
    def case(T0, act, w=(32,), after=(64, 96, 464, 700)):
        return played(T0, beats(0, 64, 192, [(0, 25), (400, -25)]), w) + [act] + wakes(*[T0 + d for d in after])
    st = [arm(1000)]
    st += case(2100, step(tk(2140), {"lease": "acquire"}))                                      # a renewal: plays on
    st += case(3100, step(tk(3140), msg(kf)))                                                   # a live keyframe: plays on
    st += case(4100, step(tk(4140), flags(FULL5)))                                              # a disarm of bit 7: plays on
    st += [step(tk(4900), flags(FULL5 | PF))]
    st += case(5100, step(tk(5140), {"lease": "release"}))                                      # FB_RELEASE: ends
    st += [arm(6000)]
    st += case(6100, step(tk(6140), em(bytes([11]), still="mode 11: a release point")))         # mode 11: ends
    st += [arm(8000)]
    LATE = (160, 192, 464, 700)
    st += case(97_900, step(tk(98_050), em(fill(rect(0, 0, 8, 8), 3), 3)), (32, 64), LATE)      # the lapse (8,000 + 90,000), a fill
    st += [arm(100_000)]
    st += case(189_900, step(tk(190_050), {"lease": "acquire"}), (32, 64), LATE)                # a fresh acquire, the lapse unnoticed
    st += [arm(200_000)]
    st += case(289_900, step(tk(290_050), em(beats(0, 64, 192, [(0, -25)]), 3)), (32, 64), LATE)   # the lapse, a BEATS
    vec("v8-beats-release", st)

    # v8-beats-fail — length (1): 3 B, 11 B, one byte short, one long, a count of one beat more and one less than the message
    # holds; ENGINE clear and flag bit 7 clear (15), each for a good message and for one whose values are out too; no lease
    # (3); a self-test step (8). The values (12, or taken at the limit): count 0 in 12 B, 257 in 1,040 B, 256; t0; the byte at
    # 9; decay 0; a gap of 342 and 341; a gap of attack + decay above 342 and one tick less; the last word's depth; the end at
    # 90,000 and 90,001; a first start of 1. A taken one is woken where it posts a level, then cleared and restored, all in
    # its own step. Last, mid-swell, one refused by its last word (12) and one by its length (1): the schedule plays on.
    ok_ = beats(0, 0, 20, [(0, 10)])
    two = beats(0, 0, 20, [(0, 10), (400, -10)])
    st = [arm(1000)]
    for k, m in enumerate((ok_[:3], two[:11], two[:19], two + b"\0", beats(0, 0, 20, [(0, 10), (400, -10)], count=3), beats(0, 0, 20, [(0, 10), (400, -10)], count=1))):
        st += [step(tk(2000 + 10 * k), em(bad(m), 1))]
    over = beats(0, 0, 0, [(0, 26)])                                     # the values' 12, were the flags to pass
    st += [step(tk(2100), flags((FULL5 & ~ENGINE) | PF)), step(tk(2110), em(ok_, 15)), step(tk(2120), em(over, 15)),
           step(tk(2200), flags(FULL5)), step(tk(2210), em(ok_, 15)), step(tk(2220), em(over, 15)), step(tk(2300), flags(FULL5 | PF))]
    lim = [(beats(0, 0, 20, []), 12), (beats(0, 0, 1, [(342 * k, 2) for k in range(257)]), 12), (beats(0, 0, 1, [(342 * k, 2) for k in range(256)]), 0),
           (beats(65_536, 0, 20, [(0, 10)]), "its T0 is 65,536 ticks ahead"), (beats(65_537, 0, 20, [(0, 10)]), 12),
           (beats(-65_536, 0, 20, [(65_536, 10)]), 0), (beats(-65_537, 0, 20, [(65_537, 10)]), 12),
           (beats(0, 0, 20, [(0, 10)], zero=1), 12), (beats(0, 0, 20, [(0, 10)], zero=0x80), 12),
           (beats(0, 0, 0, [(0, 10)]), 12), (beats(0, 0, 1, [(0, 10)]), 0),
           (beats(0, 0, 20, [(0, 10), (342, 10)]), 0), (beats(0, 0, 20, [(0, 10), (341, 10)]), 12),
           (beats(0, 0, 20, [(0, 10), (400, 10), (742, 10)]), 0), (beats(0, 0, 20, [(0, 10), (400, 10), (741, 10)]), 12),
           (beats(-96, 100, 300, [(0, 10), (400, 10)]), 0), (beats(-96, 100, 300, [(0, 10), (399, 10)]), 12),
           (beats(0, 0, 20, [(0, 10), (400, 0)]), 12), (beats(0, 0, 20, [(0, 10), (400, 25)]), 0), (beats(0, 0, 20, [(0, 10), (400, 26)]), 12),
           (beats(0, 0, 20, [(0, 10), (400, -25)]), 0), (beats(0, 0, 20, [(0, 10), (400, -26)]), 12), (beats(0, 0, 20, [(0, 0), (400, 10)]), 12),
           (beats(0, 0, 200, [(0, 10), (89_800, 10)]), 0), (beats(0, 0, 200, [(0, 10), (89_801, 10)]), 12),
           (beats(-32, 0, 200, [(1, 10)]), 0)]
    for k, (m, code) in enumerate(lim):
        t = 2400 + 10 * k
        if code == 12: st += [step(tk(t), em(m, 12))]
        else: st += [step(tk(t), em(m, still=code or None), wake(), END(), wake())]
    st += [step(tk(2700), msg(bytes([16, 0]))), step(tk(2700), em(bytes([16, 1]) + ok_, 8)), step(tk(2700), msg(bytes([16, 2])))]
    st += [step(tk(2800), {"lease": "release"}), step(tk(2810), em(ok_, 3)), arm(2900)]
    st += [step(tk(3000), em(beats(0, 64, 128, [(0, 10), (500, -20)]), span=2))] + wakes(3032)
    st += [step(tk(3034), em(beats(0, 64, 128, [(0, -10), (500, -26)]), 12)), step(tk(3036), em(bad(beats(0, 64, 128, [(0, -10), (500, 20)]) + b"\0"), 1))]
    st += wakes(3064, 3096, 3250, 3564, 3700)
    vec("v8-beats-fail", st)

    # v8-beats-none — on the builds without bit 26 sub 10 is an unknown sub (§8.6, R1.8): every length but 3 B is 1 — one beat's 16
    # B, which is a PULSE's length, two beats', 12 B with count 0, a BEATS in a batch — and 3 B is 12. They arrive mid-swell of
    # a PULSE, which plays on.
    st = [arm(1000), step(tk(2000), em(pulse(0, 102_400, 2, 10, 64, 128), span=2))] + wakes(2032)
    for k, (m, code) in enumerate(((ok_, 1), (two, 1), (beats(0, 0, 20, []), 1), (bad(ok_[:3]), 12), (batch(two), 1))):
        st += [step(tk(2034 + 2 * k), em(m, code))]
    st += wakes(2064, 2096, 2200, 2464, 2700)
    vec("v8-beats-none", st, V8_NONE_SETS)
    return v

def check_pairs(vecs):
    """Spec §3 DV: a "pair" key names exactly two vectors that send the same messages and differ only in their wakes
    (ticks and wake ops), so both harnesses can compare their final P."""
    pairs = {}
    for vec in vecs:
        if "pair" in vec: pairs.setdefault(vec["pair"], []).append(vec)
    for name, vs in pairs.items():
        assert len(vs) == 2, f"pair {name}: {len(vs)} vectors"
        msgs = lambda v: [op for st in v["steps"] for op in st["ops"] if "msg" in op or "flags" in op or "lease" in op]
        assert msgs(vs[0]) == msgs(vs[1]), f"pair {name}: the messages differ"
        assert vs[0]["steps"][-1]["ops"] != vs[1]["steps"][-1]["ops"] or len(vs[0]["steps"]) != len(vs[1]["steps"]), name
    return len(pairs)

def _merged(p, vec):
    """The vector to write at `p`: its inputs, and the expectations the file already holds for the longest prefix of
    steps whose inputs (and every vector-level key) are unchanged — the C's own answers for the same input, never
    an expectation of ours. From the first changed step on, every expectation is empty, for the C to fill."""
    if not p.exists(): return vec
    old = json.loads(p.read_text())
    meta = lambda d: {k: x for k, x in d.items() if k not in ("steps", "features")}
    feats = lambda d: set(d["features"]) if isinstance(d.get("features"), list) else {d.get("features")}
    # `features` widened to a list holding the old value (C2 B.2) keeps the expectations: they are the C's answers on
    # a build the vector is still for; any other change of a vector-level key empties them all
    if meta(old) != meta(vec) or not feats(old) <= feats(vec): return vec
    for new_st, old_st in zip(vec["steps"], old["steps"]):
        if new_st["ops"] != old_st["ops"]: break
        new_st["expect"] = old_st.get("expect", {})
    return vec

def main():
    import argparse
    ap = argparse.ArgumentParser(description="Write the conformance vectors' inputs (FIRMWARE.md §9, §5.10).")
    ap.add_argument("--only", metavar="PREFIXES", help="write only vectors whose name starts with one of these "
                    "comma-separated prefixes (e.g. v3 or v2-cachesize,v2-refusals); every other file is left as it is")
    ap.add_argument("--check", action="store_true", help="run the self-check of the C1 builders and write nothing")
    ap.add_argument("--out", metavar="DIR", help="write into DIR instead of firmware/vectors/ (inputs no runner has "
                    "filled yet, kept outside the tree: an unfilled file there turns ConformanceVectorTest red)")
    a = ap.parse_args()
    kf = keyframe(pattern(W, H, 1))
    v12, v3, v4, v5 = vectors(), vectors_v3(kf), vectors_v4(kf), vectors_v5(kf)
    v5x = vectors_v5_x2(kf)                          # stage X2D: new files only (`v5-x2-*`); the 86 above stay as they are
    v5x += vectors_v5_x3(kf)                         # stage X3D: one new file (`v5-x3-hint`); `v5-ship-*` are ShipVectors' (Kotlin)
    v5x += vectors_v5_dw(kf)                         # C3 stage DW-3: one new file (`v5-dw-fire`); `v5-ship-wheel-*` are ShipVectors'
    v5x += vectors_v5_dm(kf)                         # C3 stage DM-2a: one new file (`v5-dm-rain-fire`); `v5-ship-ring-matrix-352` is ShipVectors'
    v5x += vectors_v5_dm2b(kf)                       # C3 stage DM-2b: one new file (`v5-dm-cells-fire`); `v5-ship-ring-scramble-352` is ShipVectors'
    v5x += vectors_v5_txb(kf)                        # C3 stage TXB: one new file (`v5-txb-bench`), the probe's six programs
    v5x += vectors_v5_fzs(kf)                        # C4 stage FZS: one new file (`v5-fzs-held-lapse`), the held copy with the lease lapsed
    v6 = vectors_v6_rows(kf)                         # C4 stage K1: the `v6-rows-*` inputs (§8.10)
    v7 = vectors_v7(kf, v5)                          # C5 stage AK1a: the `v7-*` inputs of bits 14 and 15 (§12.13)
    v8 = vectors_v8(kf)                              # the next image: the `v8-beats-*` inputs (§8.10)
    n_msgs, n_progs, found3, _ = check_v3(v3)
    m4, p4, found4, _ = check_v3(v4, c2=True)
    m5, p5, found5, g5 = check_v3(v5 + v5x, c3=True)
    m6, p6, found6, g6 = check_v3(v6, c4=True)
    m7, p7, found7, _ = check_v3(v7, c5=True)
    m8, p8, found8, _ = check_v3(v8, nx=True)
    n_pairs = check_pairs(v5)
    n_pairs7 = check_pairs(v7)
    check_found(found3 | found4 | found5 | found6 | found7 | found8)
    n_neutral = check_neutral(v12 + v3)
    n_neutral3 = check_neutral_c3(v12 + v3 + v4)
    # every input names its contract and start: without them a runner plays contract 1, where modes 17-28 are refused 8
    # and every feature set answers alike by refusing (AK1a's first v7 cut)
    bare = [v_["name"] for v_ in v12 + v3 + v4 + v5 + v5x + v6 + v7 + v8 if v_.get("contract") not in (1, 2) or v_.get("start") != "zero"]
    assert not bare, f"vectors with no contract or start: {bare}"
    for build, got in ((vectors_v3, v3), (vectors_v4, v4), (vectors_v5, v5), (lambda k: vectors_v5_x2(k) + vectors_v5_x3(k) + vectors_v5_dw(k) + vectors_v5_dm(k) + vectors_v5_dm2b(k) + vectors_v5_txb(k) + vectors_v5_fzs(k), v5x), (vectors_v6_rows, v6), (lambda k: vectors_v7(k, vectors_v5(k)), v7), (vectors_v8, v8)):
        assert json.dumps(build(kf)) == json.dumps(got), f"{build.__name__} is not deterministic"
    print(f"self-check: {len(v3)} C1 vectors, {n_msgs} mode-25/26 messages decoded, {n_progs} named programs walked; "
          f"{len(v4)} C2 vectors, {m4} mode-26/27/28 messages and inputs decoded, {p4} named programs walked; "
          f"{len(v5)} + {len(v5x)} C3 vectors ({n_pairs} fold pairs), {m5} mode-26/27/28 messages and inputs decoded, {p5} named programs "
          f"walked, {g5} GLYPHS segments' tables, lists, alphabets, rain records and glyphs read; "
          f"{len(v6)} C4 vectors, {m6} messages and inputs decoded, {p6} named programs walked, {g6} GLYPHS segments read; "
          f"{len(v7)} v7 vectors ({n_pairs7} fold pairs), {m7} messages and inputs decoded, {p7} named programs walked; "
          f"{len(v8)} v8 vectors, {m8} messages decoded, {p8} named programs walked; "
          f"{n_neutral} v1/v2/v3 messages build-neutral; {n_neutral3} v1–v4 messages neutral on a bit-11 build; "
          f"{len(WELL_FORMED)} programs built well formed, "
          f"{len(BAD_SHAPE)} malformed on purpose")
    if a.check: return
    prefixes = tuple(x for x in a.only.split(",") if x) if a.only else None
    out = pathlib.Path(a.out) if a.out else OUT
    out.mkdir(parents=True, exist_ok=True)
    for vec in v12 + v3 + v4 + v5 + v5x + v6 + v7 + v8:
        if prefixes and not vec["name"].startswith(prefixes): continue
        p = out / f"{vec['name']}.json"
        vec = _merged(p, vec)
        p.write_text(json.dumps(vec, indent=1) + "\n")
        kept = sum(1 for s in vec["steps"] if s["expect"])
        print(f"wrote {p.name}: {len(vec['steps'])} steps ({kept} expectations kept), {p.stat().st_size:,} B")

if __name__ == "__main__":
    main()
