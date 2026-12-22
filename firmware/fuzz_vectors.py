#!/usr/bin/env python3
"""Differential fuzz for the drawing contract: random message sequences as conformance vectors.

Context: two implementations follow `FIRMWARE.md` independently — the fork's C
(`~/damage-cfw`) and Damage's Kotlin simulator. The vectors in `firmware/vectors/` prove they
agree on what someone thought to write down; this writes sequences nobody thought of. It found
the one class they disagreed on (`HANDOFF.md` §64.2 item 1: v1 does not roll back a mode-3/6
stream refusal), and it confirmed agreement everywhere else — which is worth having too.

Clean-room Damage code, as `make_vectors.py` is: every message is built from the documented
formats through that file's builders, never from the firmware C.

    python3 firmware/fuzz_vectors.py OUT_DIR 40 25            # 40 vectors, 25 random steps each
    python3 firmware/fuzz_vectors.py OUT_DIR 40 25 --seed 1000 --corrupt
    python3 firmware/fuzz_vectors.py OUT_DIR 40 25 --c1       # C1's set: modes 25 and 26 too (`FIRMWARE.md` §5)
    python3 firmware/fuzz_vectors.py OUT_DIR 40 25 --c2       # C2's set: local input too (`FIRMWARE.md` §6)
    python3 firmware/fuzz_vectors.py OUT_DIR 40 25 --c3       # C3's set: effects too (`FIRMWARE.md` §7)
    python3 firmware/fuzz_vectors.py OUT_DIR 40 25 --c3 --c4  # C4's set: text rows and Pulse too (`FIRMWARE.md` §8)
    python3 firmware/fuzz_vectors.py OUT_DIR 40 120 --beats   # Pulse's schedule alone, in both forms (`FIRMWARE.md` §8.6)

    (cd ~/damage-cfw && python3 host/run_vectors.py --dir OUT_DIR --write)   # the C answers
    DAMAGE_VECTOR_DIR=OUT_DIR ./gradlew :core:cleanTest :core:test \
        --tests '*ConformanceVectorTest*'                                    # the simulator agrees?

`--corrupt` truncates or flips a byte in one message in eight, and writes what it changed to `OUT_DIR.changes.tsv`, beside
the folder (file, step, the op's index in it, the change). **It has one KNOWN false
positive**, so read a corrupted-set disagreement before believing it: a mode-3/6 stream whose
data inflates completely and fails only its trailing adler check makes the C write the whole box
(zlib hands back the bytes and the error together) where `Zl.inflateRleInto` writes nothing for
that last call — `java.util.zip.Inflater` returns either the bytes or the exception, never both,
and the limit is stated on that function. Recognise it by decompressing the step's message: an
"incorrect data check" from `zlib` is this case. The shapes that are EXACT on both sides, and the
ones a defect on our own side produces, are a truncated stream and an RLE that decodes short of
or past its rect — `v1-stream` pins all three as a permanent vector.

A disagreement is a finding about the simulator or about the docs, never a reason to edit an
expectation (`FIRMWARE.md` §9). Write the reduced case up as a vector in `make_vectors.py`.

`--c1` (build C1, spec §5) adds, among the same messages: programs from random tracks (1..8) and segments
(1..8, every verb and ease, kinds 0/2/3, random pref words) with some wild areas (off the panel, empty, a pair of
two sizes); PLAY / RETARGET / CLOSE with random slots (0..4, 0xFF), periods (15..129), P values (s16 edges) and
`cap` (inside the reserved region, past the cache, over the program); cache writes (12, 19, 25) over the
programs' and records' bytes; mode 25 near its 16,384-byte limit; `{"wake": true}` at step boundaries and
between them; mode 11, the lease, `{"stock": true}`. Every engine message and every wake follows a `tick` op in
its step; every vector carries a wake, so none has a self-test form, and "features": 0x1ff. Without `--c1` the
generator is unchanged: a seed writes the vector it wrote before.

`--c2` (build C2, spec §5) is `--c1`'s set with BIND armed and a table bound at every session's start, and among the
same messages: mode 27 (SET in both entry shapes and report-only, CLEAR, LIST; valid and invalid; lists 0..4, shifts
past both ends, marks), mode 26's COMMIT / DISCARD / SETTLE (slots 0..4 and 0xFF, S near RIGHT's last fire and across
the 16-bit wrap, cursors in and out of range, ages 0..0xFFFF), mode 28 and DRAWs with h0 / h1 / anchor, `input` ops
(ids 0, 1, 3, 4, 5, 0xD, 0xE; devTypes 0, 1, 4; one in five `"only": "L"`) and `page` switches between messages, each
input after a `tick`; "features": 0x5ff. `--c1` keeps every draw it made: its seeds write the vectors they wrote
before. C2's sets are written under `private/build072/fuzz-c2/`, never into the repository.

`--c3` (build C3, spec §5) is `--c2`'s set with EFFECTS armed (most sessions) and, among the same messages: version-2
programs over every verb and source — DRAW of a record (scaled in both axes, a source window), of `new`; REVEAL of a
level, a record, `new`; FILL; PIECES layer new (grids 1..64, the three models, f0/f1, stagger, seeds, opt bits);
CELLS (cell lists of 1–40 cells, alphabets with and without 32) and RAIN (reveal 0, 1, 2) — OWN and LAND, a first
in-place track (PIECES layer old, SHRINK, RAIN reveal 1 or 2) in shapes that keep §7.2's fold condition (a later
track apart from a moving one, or painting its whole area every step), and one in three programs perturbed into an
invalid shape; PLAY-AFTER into the slot of the last owning PLAY (drawing or done) and into others; LIST-RING and SET's
kind 3 among mode 27, a ring list and kind-3 entries in the start's table; phone frames under owners (the same
drawing messages); wakes at and between step boundaries; "features": 0xdff. Its sets are written under
`private/c3-design/fuzz-c3/` (seeds 1 and 1001, 40 vectors of 25 steps), never into the repository.

`--c3x` (with `--c3`; stage X2D, `C3-decisions.md` Y, C-2) adds the shapes `--c3` never made, every draw behind the
switch so that `--c3` seeds write the vectors they wrote before: programs whose §7.12 costs straddle the cap in twos and
threes (OWN two-axis DRAWs of `new`, or bound two-axis DRAWs of a record, inside halves, thirds and the whole of the
panel, at exactly the cap's share and one unit past it); ease-2 tables for every step count, never falling and falling
once; later tracks with backdrop none (a lone REVEAL in an OWN program, one inside an earlier whole-area track); per-lens
version-2 tracks; prefs 14–17 (and into unused fields) with parameters near the fields' ranges; GLYPHS at their limits (a
512-cell list, a 224-code alphabet, a 1,024-entry cell table, rain of 128 columns and a trail of 32); a source window and
a cell index set by a parameter (also as list programs a SET's kind 2 or 3 drives). Its sets are written under
`private/c3-design/fuzz-c3x/` (seeds 2 and 1002), never into the repository.

`--c5a` (with `--c3`; stage AK1a, `FIRMWARE.md` §12.13) adds §12's bits 14 and 15 — FLOW of both kinds over line
profiles, the vacate 0x10 and 0x11 with its ramp, SHRINK's carry, row profile, 0x11 and quiver, PIECES layer old's 0x10,
and §12.8's waiting tracks — generated to keep the fold condition (§7.2): a later track lies apart from a moving in-place
track, or waits it out (its leading WAITs ≥ s_e) and then paints its whole area (a level backdrop). Stage AK1b-1 adds
bit 16's BURN (§12.6) in three files of four: over the panel (backdrop none, one BURN) or a level (one or two), in a waiting
track, under a later track, its carry, on a per-lens track, held by a trailing WAIT, y, dy or the steps by a parameter; its
heights keep the fire inside the area for some steps, one program in seven takes the values' edges (stage AK1b-1F). Bit
20's backdrop decay (§14.2) comes in three files of five: a DRAW, FILL or WAITs over 0x22 with its decay byte, a
`none` track inside, per lens, played and retargeted on the file's fixed tick list (each step on the engine's refresh
reads the picture the panel holds, so both sides draw it from the same history), with f = 0, OWN and a version-1 record
among them. Every draw is behind the switch, after `--c3`'s, so `--c3` seeds write the vectors they wrote before;
"features": the v7 inputs' sets, those with bit 16 where the file holds BURN, the builds with bit 20 ([0x11fdff, 0x13fdff]) where
it holds 0x22. Its sets are written under the stage's scratch; the fork's runner fills
them (`build087/decisions.md` D50 item 4).

`--c5f` (with `--c3 --c5a`; `FIRMWARE.md` §12.7, §12.13) adds bit 17's PIECES model 3, the fall, in two to four
programs a file (`rnd_prog_fall`), drawn behind its switch after `build_c5a`'s programs (the per-step `--c5a` draws come
later, from the same stream), so that `--c5a` seeds write the vectors they wrote before: layer old in place two times in three, else layer new over a level or `new`; per lens one in four; grids to
16 × 16 and 64 × 4; the slant, the cut offset, both levels, edges with m or none, a stagger, a table over n'; layer old's
f1 = 0 one in six (still); later tracks kept to §7.2's fold condition as `--c5a`'s, with model 3 moving unless f1 = 0;
one program in five with one byte of its first segment changed. "features": [0x13fdff], the build with bit 17. `--c5t` (with
`--c3 --c5a --c5f`; §13.3–§13.7) adds bit 18's TILES in two to four programs a file (`rnd_prog_tiles`), after `--c5f`'s, so
`--c5f` seeds write the vectors they wrote before; with the specks (density, S, the paths, the draws, depth, sb); areas flush
with a panel edge, WAITs around the TILES segment, and one file in two the first program's TAKE/USE twin on its grid;
"features": [0x17fdff]. Its sets
are written under the stage's scratch.

`--c5l` (with `--c3 --c5a --c5f --c5t`) adds bit 19's LINES (`FIRMWARE.md` §13.8), every draw behind the switch and after
`--c5t`'s, so that every older switch writes the vectors it wrote before: 3–5 programs a file with one or two LINES
segments in a track — MESH over contours and edges, flat and with depth, BOLT with branches, a leader and a halo, the
visit budget small or large, WAITs around them, per-lens tracks — in OWN programs (over `new`, a level, or with no backdrop
inside an earlier track) and without OWN, these also among the SETs' and COMMITs' programs; and 2–4 TILES programs whose
record takes the streak, an overlay or the bolt column, one file in two with a TAKE/USE twin that names the same overlay.
One record or segment in about ten has one byte changed. "features": [0x1ffdff]. Its sets are written under the stage's
scratch.

`--c5r` (with `--c3 --c5a --c5f --c5t --c5l`) adds bit 25's scale of ROWS (`FIRMWARE.md` §8.5), every draw behind the switch
and after `--c5l`'s, so that every older switch writes the vectors it wrote before: a font, five row records and six row
tables of random pitch (1..60, one of 61..129), plain and RING, whose ink leaves the box on both sides; 4–7 programs a file
with one or two scaled rows in a track — heights from 0, 1, the pitch and between, the three anchors, eases 0 and 1 and
tables that leave 0..4,096, places past each side of the area, WAITs, per-lens tracks — in OWN programs and without OWN, these
also among the SETs' and COMMITs' programs; one segment in eight has one byte changed. Each file ends with a row whose ink lies
in its box played plain and then scaled from its pitch to its pitch, each from the keyframe: the vector-level key "same" names
each pair of steps that must answer alike. "features": [0x61ffdff]. Its sets are written under the stage's scratch.

`--dw` (with `--c3`; stage DW-3h, `C3-decisions.md` EB) adds the app switcher's shapes `--c3` never made, every draw
behind the switch so that `--c3` seeds write the vectors they wrote before: version-2 records bound on a list (§7.2: a
SET, a fire and a COMMIT may name one that is not OWN) — the wheel's down and up programs, `make_vectors.wheel_prog`'s
seven per-lens tracks over a level-0 backdrop whose DRAWs take their source from kind-1 parameters, over 2..19 steps;
list 2 bound as a ring over an item table of 1–10 cells, with entries 6 (event 4, step +1) and 7 (event 5, step −1)
in the start's table, either behind Main's entries 0 and 1 (the lowest-numbered match fires, §6.2 step 3) or with the
wheel open (entries 1 and 2 not bound, entry 0 the report-only tap on list 2); and among the messages SETs of those
entries, the report-only tap SET for list 2 and back for list 0 or 1 (one entry held by two lists in turn), LIST-RINGs
of list 2 with a new mark, CLEARs of entries 0–2, 6 and 7, the item table rewritten in place (mode 19) and COMMITs of a
wheel program with item parameters. Its sets are written under `private/c3-design/fuzz-dw/` (seeds 3 and 1003),
never into the repository.

`--c4` (with `--c3`; stage FZ, `FIRMWARE.md` §8.10) adds build C4's engine pieces, every draw behind the switch and after
`--c3`'s, so that `--c3` seeds write the vectors they wrote before:
- ROWS (§8.4, §8.5): row tables plain and RING (1..40 rows) over records of RUNs in two fonts, PIECEs and FILLs;
  programs with role 0, 1 or 2 alone, the arriving and leaving tracks on one schedule with and without `box`, m 1..32,
  per-lens tracks, OWN (over `new`, beside a moving in-place track, over a still one) and not, a first row and an m from
  a parameter; a pair of programs at exactly the cap and one unit past it; list programs (the three-track pan, the
  body's pan) bound at the start on entries 0 and 1 with a step of ±1, ±3, ±5 or ±7 and kind-3 parameters; the phone's
  own bound form (stage FZ2, `phone_list`): every track per lens, Scramble's three role pairs with N = max(1, n // 3),
  Depth's two segments in a track with a level fade, an ease from a table; and `BAD_ROWS`, one malformed field each,
  five a file in turn, each played once after the start and again among the messages; one program a file played to its
  end with a wake a step, and three row lists fired on entries 0 and 1 the same way, each with its COMMIT;
- PULSE (§8.6): schedules of every depth, t0 and length, count 0, each value at its limit (with a swell long enough to
  post) and one past it, a message cut or long, alone, in a batch and in a self-test step; the `brightness` op; wakes
  aimed at the grid of the running schedule, and while one runs a renewal, a live keyframe, a disarm and every release
  point, the lapse among them.
A session that is down (released, lapsed, disarmed) is brought back sooner than under `--c3`, or a long file would play
little. Every file lists "features" `[0x3dff, 0x11fdff]`, except one in which a message names a program in a form only
one of those two builds knows (a byte `--c3` or `--corrupt` changed: `one_build`), which lists `0x3dff` alone.
With `--corrupt` three in ten of its messages of modes 19 and 26 are changed, the others as ever; and one bit is flipped
in one to three of the records a ROWS program reads (`changed_rows`: a record, its table, alphabet, font entry, glyph or
picture), messages name that program while it stands, and the sound bytes come back; three PULSEs a file are changed at
the start. `--c4` with `--c5a` is an error. Its sets are written under the stage's scratch, never into the repository.

`--beats` (`FIRMWARE.md` §8.6 "BEATS", §8.10) is a set of its own, drawn by its own generator (`gen_beats`), so every other
switch writes what it wrote before; its files list "features" `[0x61ffdff]`. Pulse's one schedule in either form: BEATS and
PULSEs inside the limits — even and uneven gaps, the least gap, depths of both signs, a first start above 0, t0 on both
sides of the handling and at ±65,536, 1 to 256 beats — each value at its limit and one past it, a message cut, long or
with a count that does not match its length, one byte changed, a decay of 40,000 or 65,535; alone, in a batch (at an even
byte after a fill, at an odd one after a CLOSE) and in a self-test step; the forms replacing each other mid-swell, count 0
over either; wakes aimed at the running schedule's grid points and ticks between them, along a long swell, late ones that
miss whole swells, and at random ticks; the `brightness` op, a renewal, a live keyframe, a disarm, a lapse and every
release point; a drawing instance beside it (`W`); one file in six starts under the clock's u32 wrap.
"""
import argparse, json, pathlib, random, struct, sys, zlib
from copy import deepcopy                         # `copy` is make_vectors' mode-9 builder
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from make_vectors import (  # noqa: E402
    W, H, u16, rect, rle, nibbles_packed, pattern,
    keyframe, delta, delta_stereo, copy, copy_stereo, batch,
    cache_image, cache_write, draw_image, draw_string,
    image2, draw2, draw2_pair, string2, string2_pair, cache_write2,
    clip, clip_pair, fill, fill_pair, lut, lut_pair,
    capture, capture_pair, restore, free_slot, hint, step, msg, Cache2,
    seg, track, prog, easing, play, retarget, close, zwrite, wake,
    ENGINE, ZWRITE, FEATURES_C1,
    drawrec, pref, F_Y, bind_set, bind_clear, bind_list, commit, discard, settle, vscale, vscale_pair,
    BIND, FEATURES_C2, NONE,
    prog2, d2, dnew, r2, pc, sh, gly, w2, f2, glyph, font224, alphabet, cell, cell_list, cell_table, rain_rec,
    play_after, bind_ring, anc, EFFECTS, FEATURES_C3, K_OLD, K_NEW, CELLS, RAIN, BD_NEW, OWN, LAND, K_CUR,
    UNIFORM, RADIAL, RANDOM, F_AUX0, TOP, BOTTOM, LEFT, RIGHT, SLIDE, K_LEVEL,
    TABLE, F_W0, F_W1, F_AUX1, pcost, CAP, F_DY, F_STEPS,
    WHEEL_GEO, wheel_prog, wheel_tables, wheel_cell, K_ITEM, ANY, RING, TAP, UP, DOWN,
    tab_, rec_, run_, piece_, fill_, rws, fillers, pulse, PF, FEATURES_C4, cost, entries19, parse_prog, subst, walk_msgs,
    fl2, profile, VAC_NEW, VAC_ATT, AXIS_H, SH_CARRY, SH_PROFILE, V7_SETS, bn, V7_BURN_SETS, FALL, V7_FALL_SETS,
    FEATURES_C5D, V7_DECAY_SETS, BD_DECAY, wait,
    tile_rec, tl, T_TAKE, T_USE, T_LAND, T_OLD, T_NEW, T_GLOW, T_GLOWALL, SC_SWEEP, SC_RADIAL, PA_DRIFT, PA_RADIAL, PA_TWINKLE,
    DR_DOT, DR_FRAG, V7_TILES_SETS,
    s16, SC_BOLT, DR_STREAK, L_MESH, L_BOLT, mesh_rec, bolt_rec, ln, V7_LINES_SETS, V7_SCALE_SETS,
    beats, PULSE_END, V8_SETS, FULL5,
)

DRAW2, PROBE = 0x0004, 0x8000
CORRUPT = False
CHANGED = []                                      # --corrupt: (the op, what was changed), read by main() for the .changes.tsv
C1 = False
C2 = False
C3 = False
C3X = False
DW = False
C4 = False
C5A = False
C5F = False
C5T = False
C5L = False
C5R = False
def rnd_rect(r, wild=False):
    if wild and r.random() < 0.35:
        l = r.choice([0, 1, 639, 640, 641, 65535])
        t = r.choice([0, 1, 479, 480, 481, 65535])
        w = r.choice([0, 1, 2, 640, 641])
        h = r.choice([0, 1, 2, 480, 481])
        return rect(l, t, w, h)
    l = r.randrange(0, 640); t = r.randrange(0, 480)
    w = r.randrange(1, 640 - l + 1); h = r.randrange(1, 480 - t + 1)
    return rect(l, t, w, h)

def rnd_levels(r, n):
    out = []
    while len(out) < n:
        if r.random() < 0.5: out.extend([r.randrange(16)] * r.randrange(1, 40))
        else: out.extend(r.randrange(16) for _ in range(r.randrange(1, 10)))
    return out[:n]

def build_cache(r):
    """A v2 cache image: some records, a 224-entry font table, some glyphs."""
    c = Cache2(start=64)
    recs, glyphs = [], []
    for _ in range(r.randrange(1, 4)):
        w = r.randrange(1, 60); h = r.randrange(1, 40)
        recs.append(c.add(image2(w, h, rnd_levels(r, w * h))))
    for _ in range(8):
        gw = r.randrange(1, 20); gh = r.randrange(1, 20)
        glyphs.append(c.add(bytes([gw, gh]) + rle(rnd_levels(r, gw * gh))))
    table_off4 = c.reserve(448)
    table = bytearray()
    for i in range(224):
        table += u16(glyphs[i % len(glyphs)])
    c.put(table_off4, bytes(table))
    return c, recs, table_off4

def corrupt(r, b):
    """The changed message as an op; `CHANGED` says what was changed."""
    b, n = bytearray(b), len(b)
    k = r.random()
    if k < 0.4 and n > 1: b = b[:r.randrange(1, n)]; what = f"cut to {len(b)} of {n} B"
    elif k < 0.7 and b:
        i = r.randrange(n); bit = r.randrange(8)
        b[i] ^= 1 << bit; what = f"bit {bit} of byte {i} flipped"
    else: b += bytes(r.randrange(1, 8)); what = f"{len(b) - n} B appended"
    return changed(b, what)

def changed(b, what):
    op = msg(bytes(b))
    CHANGED.append((op, what))
    return op

def gen(seed, nsteps):
    if C1 or C2 or C3: return gen_c1(seed, nsteps, c2=C2 or C3, c3=C3)
    r = random.Random(seed)
    c, recs, table_off4 = build_cache(r)
    steps = [step({"tick": 1000}, {"lease": "acquire"},
                  {"cachesize": r.choice([64, 96, 160])},
                  {"flags": DRAW2 | (PROBE if r.random() < 0.3 else 0)})]
    for m in c.messages(chunk=2500):
        steps.append(step(msg(m)))
    steps.append(step(msg(keyframe(pattern(W, H, seed)))))
    now = 1000
    fid = 1
    for _ in range(nsteps):
        ops = []
        for _ in range(r.randrange(1, 3)):
            k = r.random()
            if k < 0.05:
                # inside the lease's 90,000 ticks, deliberately: the self-test FORM acquires once
                # and holds it (`FIRMWARE.md` §9), so a vector that ticks past the deadline has no
                # faithful form and every step after it reads as "no lease" there while the normal
                # path carries on. The normal path itself is happy with any clock; it is the form
                # that cannot follow. A vector that means to test the lapse is written by hand
                # (`v1-lease`), where the runners skip it knowingly.
                now += r.randrange(1, 20_000); ops.append({"tick": now}); continue
            if k < 0.08:
                ops.append({"lease": r.choice(["acquire", "release"])}); continue
            if k < 0.11:
                ops.append({"cachesize": r.choice([32, 63, 64, 100, 160, 161, 300])}); continue
            if k < 0.14:
                ops.append({"flags": r.choice([0, DRAW2, PROBE, DRAW2 | PROBE, 0xFFFF])}); continue
            m = rnd_msg(r, recs, table_off4, fid)
            if any(x[0] == 3 for x in [m]): pass
            if m[:1] == b"\x03" or m[:1] == b"\x83": fid += 1
            ops.append(corrupt(r, m) if CORRUPT and r.random() < 0.12 else msg(m))
        steps.append(step(*ops))
    return {"name": f"fuzz-{seed:04d}", "contract": 2, "panel": True, "steps": steps}

def rnd_msg(r, recs, table_off4, fid, depth=0, cc=None):
    if cc is not None and r.random() < 0.4:           # --c1: two in five messages are C1's (a PLAY the likeliest)
        return rnd_c1(r, r.choice(([22, 22, 23, 24, 25, 26, 26, 27, 27, 28] + ([29, 29, 29, 30] if cc.get("c3") else [])
                                   + ([29, 29, 29, 29] if cc.get("c3x") else []) + ([31, 31, 31] if cc.get("dw") else [])
                                   + ([29] * 6 + [32] * 5 + [33] * 5 if cc.get("c4") else [])
                                   + ([29] * 6 if cc.get("c5a") else []))      # --c5a: §12's programs' PLAYs weigh more
                                  if cc.get("c2") else [22, 22, 23, 24, 25]), cc, depth)
    k = r.randrange(22)
    wild = r.random() < 0.3
    if k == 0:   # mode 3 delta (aligned)
        l = r.randrange(0, 160) * 4; t = r.randrange(0, 240) * 2
        w = r.randrange(1, (640 - l) // 4 + 1) * 4; h = r.randrange(1, (480 - t) // 2 + 1) * 2
        return delta(l, t, w, h, fid, rnd_levels(r, w * h))
    if k == 1:   # mode 3 stereo
        w = r.randrange(1, 40) * 4; h = r.randrange(1, 40) * 2
        lL = r.randrange(0, (640 - w) // 4 + 1) * 4; lR = r.randrange(0, (640 - w) // 4 + 1) * 4
        t = r.randrange(0, (480 - h) // 2 + 1) * 2
        return delta_stereo(lL, lR, t, w, h, fid, rnd_levels(r, w * h))
    if k == 2:   # mode 6 keyframe
        return keyframe(rnd_levels(r, W * H))
    if k == 3:   # mode 9 copy
        sw = r.randrange(1, 300); sh = r.randrange(1, 200)
        sx = r.randrange(0, 640 - sw); sy = r.randrange(0, 480 - sh)
        dx = r.randrange(0, 640 - sw); dy = r.randrange(0, 480 - sh)
        return copy((sx, sy, sw, sh), (dx, dy))
    if k == 4:   # mode 9 stereo
        sw = r.randrange(1, 200); sh = r.randrange(1, 150)
        f = lambda: (r.randrange(0, 640 - sw), r.randrange(0, 480 - sh))
        return copy_stereo((*f(), sw, sh), f(), (*f(), sw, sh), f())
    if k == 5:   # mode 13 v1 draw
        return draw_image(r.randrange(0, 0x4000), r.randrange(0, 700), r.randrange(0, 520), r.randrange(256))
    if k == 6:   # mode 14 v1 string
        n = r.randrange(0, 12)
        return draw_string(r.randrange(0, 0x4000), r.randrange(0, 700), r.randrange(0, 520),
                           r.randrange(256), bytes(r.randrange(1, 130) for _ in range(n)))
    if k == 7:   # mode 12 v1 cache write
        n = r.randrange(1, 3)
        return cache_write(*[(r.randrange(0, 0x10000), bytes(r.randrange(256) for _ in range(r.randrange(1, 40)))) for _ in range(n)])
    if k == 8:   # mode 17 v2 draw
        return draw2(r.choice(recs), r.randrange(-100, 700), r.randrange(-100, 520), r.randrange(256))
    if k == 9:   # mode 17 per-lens
        return draw2_pair(r.choice(recs), r.randrange(-100, 700), r.randrange(-100, 700),
                          r.randrange(-100, 520), r.randrange(256))
    if k == 10:  # mode 18 v2 string
        n = r.randrange(0, 14)
        return string2(table_off4, r.randrange(-50, 700), r.randrange(-50, 520), r.randrange(256),
                       bytes(r.choice([r.randrange(1, 32), r.randrange(32, 256), 0]) for _ in range(n)))
    if k == 11:  # mode 18 per-lens
        n = r.randrange(0, 10)
        return string2_pair(table_off4, r.randrange(-50, 700), r.randrange(-50, 700),
                            r.randrange(-50, 520), r.randrange(256),
                            bytes(r.randrange(1, 256) for _ in range(n)))
    if k == 12:  # mode 19 v2 cache write
        n = r.randrange(0, 3)
        ent = []
        for _ in range(n):
            ln = r.randrange(0, 60)
            ent.append((r.randrange(0, 0x9000), bytes(r.randrange(256) for _ in range(ln))))
        return cache_write2(*ent)
    if k == 13:  return clip(rnd_rect(r, wild))
    if k == 14:  return clip_pair(rnd_rect(r, wild), rnd_rect(r, wild))
    if k == 15:  return fill(rnd_rect(r, wild), r.randrange(0, 18))
    if k == 16:  return fill_pair(rnd_rect(r, wild), rnd_rect(r, wild), r.randrange(0, 18))
    if k == 17:  return lut(rnd_rect(r, wild), [r.randrange(16) for _ in range(16)])
    if k == 18:  return lut_pair(rnd_rect(r, wild), rnd_rect(r, wild), [r.randrange(16) for _ in range(16)])
    if k == 19:  # mode 23 save-under
        s = r.randrange(0, 6)
        sub = r.random()
        if sub < 0.45: return capture(s, rnd_rect(r, wild)) if r.random() < 0.7 else capture_pair(s, rnd_rect(r, wild), rnd_rect(r, wild))
        if sub < 0.8: return restore(s)
        return free_slot(s)
    if k == 20:  # mode 24 hint (only meaningful in a batch)
        return hint(r.randrange(0, 520), r.randrange(0, 520))
    # k == 21: a batch
    if depth >= 1: return fill(rnd_rect(r, False), r.randrange(16))
    subs = [rnd_msg(r, recs, table_off4, fid + i, depth + 1, cc) for i in range(r.randrange(1, 5))]
    return batch(*subs)

# ---- --c1: modes 25 and 26 (`FIRMWARE.md` §5.4, §5.5, §5.9), built through make_vectors' C1 builders ---------------
S16_EDGES = [-32768, -1, 0, 1, 32767]

def rnd_pref(r, tame=False):
    if r.random() < (0.85 if tame else 0.6): return 0
    field = r.randrange(14) if r.random() < 0.95 else r.randrange(14, 32)
    return 0x80 | (field << 2) | r.randrange(4)

def rnd_seg(r, recs, tables, tame, pair, c2=False):
    verb = r.randrange(4)
    steps = r.randrange(1, 9) if tame else r.choice([1, 2, r.randrange(1, 13), r.randrange(1, 40), 255, r.randrange(256)])
    ease = r.choice([0, 1, 2]) if tame else r.choice([0, 1, 2, 2, r.randrange(256)])
    table = r.choice(tables) if (ease == 2 and r.random() < 0.85) else r.randrange(0x10000)
    if ease != 2 and tame: table = 0
    kind = src = 0
    if verb == 1: kind = r.randrange(16) if tame else r.randrange(18)
    elif verb == 2: kind = r.choice([0, 0, 2]) if tame else r.choice([0, 2, 1, r.randrange(256)])
    elif verb == 3: kind = r.choice([0, 2, 3]) if tame else r.choice([0, 2, 3, 1])
    if verb in (2, 3) and kind == 0: src = r.choice(recs) if r.random() < 0.9 else r.randrange(0x10000)
    if verb == 3 and kind == 3: src = r.randrange(16) if tame else r.randrange(18)
    xy = lambda: r.randrange(-100, 700)
    d = lambda: r.randrange(-300, 301)
    lv = lambda: r.randrange(16) if tame else r.randrange(17)
    opt = 0
    if verb == 2: opt = r.choice([0, 0x10, 0x20, 0x30]) if tame else r.choice([0, 0x10, 0x30, r.randrange(256)])
    if verb == 3: opt = r.randrange(8) if tame else r.randrange(256)
    odd = (lambda: 0) if tame else (lambda: 1 if r.random() < 0.05 else 0)
    if verb == 0:
        return seg(0, steps, pref0=rnd_pref(r) if not tame else 0)
    lo = 1 if tame else 0
    w = r.randrange(lo, 80) if (verb == 3 and kind == 3) else 0
    h = r.randrange(lo, 60) if (verb == 3 and kind == 3) else 0
    xL, xR, y = xy(), xy(), xy()
    dxL, dxR, dy = (d(), d(), d()) if verb == 2 else (w, 0, h)
    if tame and not pair: xR = dxR = 0                # a track with one rect uses xL and dxL on both lenses
    l0, l1 = lv(), lv()                               # the C1 draws, in C1's order
    h0, h1, an = odd(), odd(), odd()
    p0, p1 = rnd_pref(r, tame), rnd_pref(r, tame)
    q0, q1 = odd(), odd()
    if c2 and verb == 2 and r.random() < 0.35:        # --c2: a scaled DRAW (§6.6), inside and outside the H rule
        if tame:
            h0, h1 = (0, 0) if r.random() < 0.2 else (r.randrange(1, 120), r.randrange(1, 120))
            an = r.randrange(3)
        else:
            hh = lambda: r.choice([0, 1, 2, 30, 2048, 2049, r.randrange(1, 300), r.randrange(0x10000)])
            h0, h1 = hh(), hh()
            an = r.choice([0, 1, 2, 3, r.randrange(256)])
    return seg(verb, steps, ease, kind, src, xL, xR, y, dxL, dxR, dy, l0, l1, opt, table, h0, h1, an, p0, p1, q0, q1)

def rnd_area(r, pair, tame):
    if not tame and r.random() < 0.3:
        a = rnd_rect(r, wild=True)
        return (a, rnd_rect(r, wild=True)) if pair else a
    w = r.randrange(1, 200); h = r.randrange(1, 120)
    l = r.randrange(0, 640 - w + 1); t = r.randrange(0, 480 - h + 1)
    if not pair: return rect(l, t, w, h)
    l2 = min(639 - w + 1, max(0, l + r.randrange(-24, 25)))
    if not tame and r.random() < 0.15: return (rect(l, t, w, h), rect(l2, t, w + 1 if w < 640 else w - 1, h))   # two sizes
    return (rect(l, t, w, h), rect(l2, t, w, h))

def rnd_prog(r, recs, tables, tame, c2=False):
    tracks = []
    for i in range(r.randrange(1, 4) if tame else r.randrange(1, 9)):
        pair = r.random() < 0.3
        bd = r.choice([r.randrange(16), r.randrange(16), 0x20]) if tame else \
            r.choice([r.randrange(16), 0x20, 0xFF, r.randrange(256)])
        segs = [rnd_seg(r, recs, tables, tame, pair, c2) for _ in range(r.randrange(1, 3) if tame else r.randrange(1, 9))]
        tracks.append(track(rnd_area(r, pair, tame), bd, *segs))
    return prog(*tracks)

def build_cache_c1(r, c2=False):
    """The v1/v2 cache of `build_cache`, then easing tables, programs and a region reserved for captures; with `c2`
    also list programs (a band whose DRAW takes y from P0: what a binding draws, `FIRMWARE.md` §6.2 step 9) and an
    item table of 8 records (§6.3)."""
    c, recs, table_off4 = build_cache(r)
    tables = []
    for _ in range(r.randrange(1, 4)):
        n = r.randrange(1, 17)
        E = [r.randrange(-1000, 6000) for _ in range(n - 1)] + [4096 if r.random() < 0.85 else r.randrange(5000)]
        tables.append(c.add(easing(E)))
    progs = []
    for _ in range(r.randrange(2, 6)):
        rec = rnd_prog(r, recs, tables, tame=r.random() < 0.6, c2=c2)
        progs.append((c.add(rec), rec))
    capreg = c.reserve(r.randrange(64, 8192))
    cc = {"recs": recs, "tables": tables, "progs": progs, "cap": capreg}
    if c2:
        cc["lprogs"] = []
        for _ in range(r.randrange(1, 4)):
            w, h = r.randrange(20, 200), r.randrange(10, 100)
            l, t = r.randrange(0, 640 - w + 1), r.randrange(0, 480 - h + 1)
            rec = prog(track(rect(l, t, w, h), r.randrange(16),
                             drawrec(r.choice([1, 3, 6, r.randrange(1, 12)]), r.choice(recs), l, 0, lvl=(r.randrange(16), 15),
                                     pref0=pref(0, F_Y))))
            cc["lprogs"].append(c.add(rec))
        cc["itab"] = c.add(b"".join(u16(r.choice(recs)) for _ in range(8)))
        cc["c2"], cc["seq"] = True, 0
    cc["rec_bytes"] = {o4: d for o4, d in c.entries}
    return c, recs, table_off4, cc

# ---- --c2: mode 27, mode 26 subs 3..5, mode 28 (`FIRMWARE.md` §6.3, §6.5, §6.6), through make_vectors' C2 builders ------
def rnd_bind(r, cc):
    """A mode-27 message: SET in both shapes and none, CLEAR, LIST — valid and invalid, lists 0..4."""
    lst = r.choice([0, 0, 1, 1, 2, 3, 4])
    k = r.random()
    if k < 0.5:
        shape = r.random()
        if shape < 0.5: dev, ev, stp = 0xFF, r.choice([4, 5]), r.choice([1, -1, 1, -1, 2, -3])     # a scroll entry
        elif shape < 0.75: dev, ev, stp = 4, 0, 0                                                 # a tap entry
        else: dev, ev, stp = r.choice([0, 1, 4, 0xFF, 7]), r.choice([0, 1, 2, 3, 4, 5, 0xD, 0xE]), r.choice([0, 1, -1, 127, -128])
        if ev == 0 and r.random() < 0.4: p4 = NONE                                                # report-only
        elif cc.get("c5a") and r.random() < 0.2: p4 = r.choice(cc["v2"])[0]                        # --c5a: a version-2 program (5 in a SET)
        elif r.random() < 0.7: p4 = r.choice(cc["lprogs"])
        elif r.random() < 0.8: p4 = r.choice(cc["progs"])[0]
        else: p4 = r.choice([NONE, r.randrange(0x10000)])
        params = [(r.choice([0, 1, 2, 2, 2, 0]) if r.random() < 0.95 else r.choice([3, 255]),
                   r.choice(S16_EDGES + [0, 0, 10, 100, -100, r.randrange(-200, 700)])) for _ in range(r.randrange(0, 5))]
        return bind_set(r.randrange(8) if r.random() < 0.95 else r.choice([8, 0xFF]), dev, ev, lst, stp,
                        r.choice([0, 0, 1, 1, 2, 3]) if r.random() < 0.95 else 4,
                        r.choice([34, 34, 16, 128, r.randrange(16, 129)]) if r.random() < 0.9 else r.choice([0, 15, 129, 255]),
                        p4, params)
    if k < 0.62: return bind_clear(r.choice([0, 1, 2, 3, 7, 0xFF, 0xFF, 8]))
    items = cc["itab"] if r.random() < 0.7 else r.choice([NONE, r.randrange(0x10000)])
    return bind_list(lst, items, r.choice([1, 2, 4, 8, 8, 8, 0, 1024, 1025, r.randrange(1, 9)]),
                     r.choice([0, 0, 1, -1, 3, -3, 8, -8, 2000, -2000, 32767, -32768]),
                     r.choice([10, -10, 0, 34, 20000, -20000]), r.randrange(256))

def rnd_answer(r, cc, slot, pv):
    """COMMIT, DISCARD or SETTLE (§6.5): S near the last fire RIGHT counted and across the 16-bit wrap, cursors in and
    out of range, any age."""
    n = cc["seq"]
    S = ((n + r.choice([-2, -1, 0, 0, 1, 2])) if r.random() < 0.8 else r.choice([n + 0x8000, n - 0x7FFF, r.randrange(0x10000)])) & 0xFFFF
    lst = r.choice([0, 0, 1, 2, 3, 0xFF, 4])
    cur = r.choice([0, 1, 3, 7, r.randrange(10), 1023, 1024, 0xFFFF])
    k = r.random()
    if k < 0.4:
        p4 = r.choice(cc["lprogs"]) if r.random() < 0.7 else r.choice(cc["progs"])[0]
        return commit(slot(), S, lst, cur, p4, [pv() for _ in range(4)])
    if k < 0.7: return discard(slot(), S, lst, cur)
    return settle(slot(), S, lst, cur, r.choice([0, 1, 34, 256, 450, 0xFFFF, r.randrange(0x10000)]))

def rnd_vscale(r, cc):
    """Mode 28 (§6.6), alone or per lens: H at 0, 1, the record's height and past 2048, clipped at every edge."""
    rec = r.choice(cc["recs"]) if r.random() < 0.9 else r.randrange(0x10000)
    Hh = r.choice([0, 1, 2, 7, 30, 64, 480, 2048, 2049, r.randrange(1, 600), r.randrange(0x10000)])
    x, y, opt = r.randrange(-100, 700), r.randrange(-100, 520), r.randrange(256)
    if r.random() < 0.3: return vscale_pair(rec, x, r.randrange(-100, 700), y, opt, Hh)
    return vscale(rec, x, y, opt, Hh)

def rnd_c1(r, k, cc, depth):
    progs = cc["progs"]
    slot = lambda: r.choice([0, 1, 2, 3, 0, 1, 2, 3, 4, 0xFF])
    pv = lambda: r.choice(S16_EDGES + [r.randrange(-200, 700), r.randrange(-200, 700), r.choice(cc["recs"])])
    if k == 22:                                       # PLAY
        p4, rec = r.choice(progs) if r.random() < 0.9 else (r.randrange(0x10000), b"")
        cap = r.choice([cc["cap"], cc["cap"], cc["cap"] + r.randrange(0, 64), 0xFFF0, p4, r.randrange(0x10000)])
        period = r.choice([15, 16, 34, 34, 50, 128, 129, r.randrange(15, 130)])
        return play(slot(), period, p4, r.randrange(0x10000), cap, [pv() for _ in range(4)])
    if k == 23:                                       # RETARGET or CLOSE
        if r.random() < 0.5: return retarget(slot(), [pv() for _ in range(4)])
        return close(slot())
    if k == 24:                                       # mode 25 near its limit, or a small one
        if depth: return zwrite((cc["cap"], bytes(r.randrange(256) for _ in range(r.randrange(0, 40)))))
        if r.random() < 0.5:
            total = 16384 + r.choice([0, 0, -1, -4, -8, 1, 4])
            data = bytes((i * 13 + r.randrange(3)) & 0xFF for i in range(total - 4))
            return zwrite((0x2000, data))             # byte 32,768: past build_cache's content in any cache size
        return zwrite(*[(o4, d) for o4, d in r.sample(sorted(cc["rec_bytes"].items()), min(2, len(cc["rec_bytes"])))])
    if k == 26: return rnd_bind(r, cc)                # --c2's three kinds
    if k == 27: return rnd_answer(r, cc, slot, pv)
    if k == 28: return rnd_vscale(r, cc)
    if k == 29: return rnd_play2(r, cc, slot, pv)     # --c3's two kinds
    if k == 30: return rnd_ring(r, cc)
    if k == 31: return rnd_dw(r, cc)                  # --dw's wheel messages
    if k == 32: return rnd_rows(r, cc, slot)          # --c4's two kinds
    if k == 33: return rnd_pulse(r, depth)
    # k == 25: a cache write over what an open instance reads, or mode 11
    if r.random() < 0.15 and not depth: return bytes([11])
    o4, d = r.choice(sorted(cc["rec_bytes"].items()))
    kind = r.random()
    if kind < 0.5: return cache_write2((o4, d))       # the same bytes: the instance closes, the record stays sound
    if kind < 0.75 and o4 * 4 + len(d) <= 65536: return cache_write((o4 * 4, d))
    return cache_write2((cc["cap"] + r.randrange(0, 16), bytes(r.randrange(256) for _ in range(r.randrange(1, 24)))))

# ---- --c3: version-2 programs, OWN and LAND, PLAY-AFTER, LIST-RING and kind 3 (`FIRMWARE.md` §7.2–§7.8), built through
# make_vectors' C3 builders. Only gen_c1's c3 path reaches them.
def build_c3(r, c, cc):
    """C3's records beside C2's: a font, alphabets (one holding 32), a cell table of 1–3 lists of 1–40 cells, rain
    records of each reveal, a strip for source windows, and version-2 programs (`rnd_prog2`)."""
    gs = [c.add(glyph(w, h, rnd_levels(r, w * h))) for w, h in ((5, 9), (7, 11), (6, 10), (9, 12))]
    fnt = c.add(font224([gs[k % 4] for k in range(224)]))
    alphas = [c.add(alphabet(sorted(r.sample(range(33, 127), r.randrange(1, 12))))) for _ in range(2)]
    alphas.append(c.add(alphabet([32, 65, 66])))
    lists = []
    for _ in range(r.randrange(1, 4)):
        bx0, by0 = r.randrange(0, 560), r.randrange(0, 420)
        cells = [cell(bx0 + r.randrange(-20, 120), by0 + r.randrange(-10, 60), r.randrange(1, 20), r.randrange(1, 24), fnt,
                      r.choice([0, 32, r.randrange(33, 127)]), r.choice([0, 32, r.randrange(33, 127)]),
                      r.choice([0xFF, r.randrange(16)]), r.choice([15, 8, 0x2F, r.randrange(16)])) for _ in range(r.randrange(1, 41))]
        lists.append(c.add(cell_list(r.choice(alphas), r.randrange(0, 4), cells)))
    cc["ctab"], cc["nlists"] = c.add(cell_table(lists)), len(lists)
    cc["font"], cc["lists"], cc["alphas"] = fnt, lists, alphas         # --c3x builds at the limits beside them (no draw here)
    cc["rains"] = [c.add(rain_rec(r.randrange(1, 40), r.randrange(1, 9), r.randrange(4, 14), r.randrange(6, 16), fnt,
                                  r.choice(alphas), r.randrange(16), r.randrange(16), rv, r.randrange(16), r.randrange(8),
                                  r.randrange(1, 6))) for rv in (0, 1, 2)]
    cc["strip"] = c.add(image2(60, 120, rnd_levels(r, 60 * 120)))
    cc["v2"] = []
    for _ in range(r.randrange(3, 8)):
        rec = rnd_prog2(r, cc, tame=r.random() < 0.67)
        cc["v2"].append((c.add(rec), rec))
    cc["c3"], cc["own_slot"] = True, None
    cc["rec_bytes"] = {o4: d for o4, d in c.entries}  # C3's records too, for the cache writes over what instances read

def rnd_area2(r, avoid=None):
    """A rect inside the panel, apart from `avoid` when given (None after twenty tries)."""
    for _ in range(20):
        w, h = r.randrange(8, 320), r.randrange(4, 240)
        a = (r.randrange(0, 640 - w + 1), r.randrange(0, 480 - h + 1), w, h)
        if avoid is None or not (a[0] < avoid[0] + avoid[2] and avoid[0] < a[0] + a[2] and a[1] < avoid[1] + avoid[3] and avoid[1] < a[1] + a[3]):
            return a
    return None

def rnd_seg2(r, cc, own, area, pair=None):
    """One version-2 segment of a track that is not in place (§7.2's verbs, kinds and fields; values mostly in range).
    --c3x: [pair] (the right rect's shift on a per-lens track) gives the segment its R side; an ease-2 table of the
    segment's own n (`rnd_ease`); a pref 14–17 now and then (`rnd_pref2`)."""
    l, t, w, h = area
    n, lv, ease = r.randrange(1, 9), (r.randrange(16), r.randrange(16)), r.choice([0, 0, 1])
    v = r.choice(["wait", "fill", "draw", "draw", "reveal", "cells", "rain"] + (["new", "pieces", "pieces", "rnew"] if own else []))
    xy = dict(x=l + r.randrange(-40, 41), y=t + r.randrange(-30, 31))
    if cc.get("c3x"): return rnd_seg2x(r, cc, own, area, pair, n, lv, ease, v, xy)
    if v == "wait": return w2(n)
    if v == "fill": return f2(n, r.randrange(16))
    if v in ("draw", "new"):
        kw = dict(dx=r.randrange(-120, 121), dy=r.randrange(-60, 61), lvl=lv, opt=r.choice([0, 0x10, 0x20, 0x30]), ease=ease)
        if r.random() < 0.3: kw.update(w0=r.randrange(1, 300), w1=r.randrange(1, 300), anchor=anc(r.randrange(3), r.randrange(3)))
        if r.random() < 0.3: kw.update(h0=r.randrange(1, 200), h1=r.randrange(1, 200), anchor=anc(r.randrange(3), r.randrange(3)))
        if v == "new": return dnew(n, l, t, **kw)
        if r.random() < 0.35:                         # a source window of the strip (§7.5)
            a1 = r.randrange(1, 40)
            return d2(n, cc["strip"], **xy, aux0=r.randrange(0, 121 - a1), aux1=a1, **kw)
        return d2(n, r.choice(cc["recs"]), **xy, **kw)
    if v in ("reveal", "rnew"):
        edge = r.randrange(4) | r.choice([0, SLIDE])
        if v == "rnew": return r2(n, edge, K_NEW, l, t, ease=ease)
        if r.random() < 0.5: return r2(n, edge, K_LEVEL, **xy, src=r.randrange(16), w=r.randrange(1, 80), h=r.randrange(1, 60), ease=ease)
        return r2(n, edge, 0, **xy, src=r.choice(cc["recs"]), ease=ease)
    if v == "pieces":
        model = r.choice([UNIFORM, RADIAL, RANDOM])
        grid = (1, 1) if model == UNIFORM else (r.randrange(1, 17), r.randrange(1, 17))
        stg = r.choice([0, 0, 0, 1, 3]) if n > 3 else 0
        return pc(n, K_NEW, grid=grid, model=model, stagger=stg, x=l + r.randrange(w), y=t + r.randrange(h),
                  dx=0 if model == RADIAL else r.randrange(-100, 101), dy=0 if model == RADIAL else r.randrange(-60, 61),
                  lvl=lv, seed=r.randrange(0x10000), f=r.choice([(0, 4096), (4096, 0), (0, -2048), (1024, 3000)]),
                  opt=r.choice([0, 0x10, 0x40, 0x80, 0xD0]), ease=ease)
    if v == "cells":
        return gly(max(n, 4), CELLS, cc["ctab"], r.randrange(cc["nlists"]), x=r.randrange(-30, 31), y=r.randrange(-20, 21),
                   dx=r.randrange(-20, 21), dy=r.randrange(-10, 11), lvl=lv, seed=r.randrange(0x10000), opt=r.choice([0, 0x80]), ease=ease)
    return gly(n, RAIN, cc["rains"][0], x=r.randrange(-5, 6), y=r.randrange(-5, 6), dx=r.randrange(-20, 21), dy=r.randrange(-10, 11),
               lvl=lv, seed=r.randrange(0x10000), ease=ease)

def rnd_ease(r, cc, n):
    """--c3x: an ease-2 table of n entries (`build_c3x_tables`) one segment in three — the falling one one time in four —
    or None."""
    if r.random() < 0.33:
        rise, fall = cc["etab"][n]
        return fall if fall is not None and r.random() < 0.25 else rise
    return None

def rnd_pref2(r, fields, P_unused=True):
    """--c3x: a pref writing a parameter into one of [fields] (§7.2's 14–17 among them), or into a field the verb does
    not use one time in six (5 when the parameter is not 0); 0 (none) two times in three."""
    if r.random() < 0.67: return 0
    f = r.choice(fields) if fields and not (P_unused and r.random() < 0.17) else r.choice([F_W1, F_AUX1, 12])
    return pref(r.randrange(4), f)

def rnd_seg2x(r, cc, own, area, pair, n, lv, ease, v, xy):
    """`rnd_seg2` under --c3x: the same verbs, with ease 2, the R side of a per-lens track and prefs 14–17."""
    l, t, w, h = area
    tab = rnd_ease(r, cc, n)
    ez = dict(ease=TABLE, table=tab) if tab is not None else dict(ease=ease)
    rk = {} if pair is None else dict(xR=xy["x"] + pair + r.choice([0, 0, 1, -2]))
    if v == "wait": return w2(n)
    if v == "fill": return f2(n, r.randrange(16), pref0=rnd_pref2(r, []))
    if v in ("draw", "new"):
        kw = dict(dx=r.randrange(-120, 121), dy=r.randrange(-60, 61), lvl=lv, opt=r.choice([0, 0, 0x10, 0x20, 0x30]), **ez)
        if pair is not None: kw["dxR"] = kw["dx"] + r.choice([0, 0, 3, -5])
        if r.random() < 0.3: kw.update(w0=r.randrange(1, 300), w1=r.randrange(1, 300), anchor=anc(r.randrange(3), r.randrange(3)),
                                       pref0=rnd_pref2(r, [F_W0, F_W1]))
        if r.random() < 0.3: kw.update(h0=r.randrange(1, 200), h1=r.randrange(1, 200), anchor=anc(r.randrange(3), r.randrange(3)))
        if v == "new": return dnew(n, l, t, **({"xR": l + pair} if pair is not None else {}), **kw)
        if r.random() < 0.35:                         # a source window of the strip (§7.5), its rows by a parameter now and then
            a1 = r.randrange(1, 40)
            return d2(n, cc["strip"], **xy, **rk, aux0=r.randrange(0, 121 - a1), aux1=a1, pref1=rnd_pref2(r, [F_AUX0, F_AUX1]), **kw)
        return d2(n, r.choice(cc["recs"]), **xy, **rk, **kw)
    if v in ("reveal", "rnew"):
        edge = r.randrange(4) | r.choice([0, SLIDE])
        if v == "rnew": return r2(n, edge, K_NEW, l, t, xR=None if pair is None else l + pair, **ez)
        if r.random() < 0.5: return r2(n, edge, K_LEVEL, **xy, **rk, src=r.randrange(16), w=r.randrange(1, 80), h=r.randrange(1, 60), **ez)
        return r2(n, edge, 0, **xy, **rk, src=r.choice(cc["recs"]), **ez)
    if v == "pieces":
        model = r.choice([UNIFORM, RADIAL, RANDOM])
        grid = (1, 1) if model == UNIFORM else (r.randrange(1, 17), r.randrange(1, 17))
        stg = r.choice([0, 0, 0, 1, 3]) if n > 3 else 0
        if tab is not None: ez = dict(ease=TABLE, table=cc["etab"][n - stg][0 if r.random() < 0.85 or n - stg < 3 else 1])
        dx = 0 if model == RADIAL else r.randrange(-100, 101)
        pk = {} if pair is None else dict(xR=l + r.randrange(w) + pair, dxR=0 if model == RADIAL else dx + r.choice([0, 4, -7]))
        return pc(n, K_NEW, grid=grid, model=model, stagger=stg, x=l + r.randrange(w), y=t + r.randrange(h),
                  dx=dx, dy=0 if model == RADIAL else r.randrange(-60, 61), **pk,
                  lvl=lv, seed=r.randrange(0x10000), f=r.choice([(0, 4096), (4096, 0), (0, -2048), (1024, 3000)]),
                  opt=r.choice([0, 0x10, 0x40, 0x80, 0xD0]), pref0=rnd_pref2(r, [F_W0, F_W1, F_AUX1]), **ez)
    if v == "cells":
        n = max(n, 4)
        if tab is not None: ez = dict(ease=TABLE, table=cc["etab"][n][0])
        ck = {} if pair is None else dict(xR=r.randrange(-30, 31), dxR=r.randrange(-20, 21))
        return gly(n, CELLS, cc["ctab"], r.randrange(cc["nlists"]), x=r.randrange(-30, 31), y=r.randrange(-20, 21), **ck,
                   dx=r.randrange(-20, 21), dy=r.randrange(-10, 11), lvl=lv, seed=r.randrange(0x10000), opt=r.choice([0, 0x80]),
                   pref0=rnd_pref2(r, [F_AUX0]), **ez)
    rk = {} if pair is None else dict(xR=r.randrange(-5, 6), dxR=r.randrange(-20, 21))
    return gly(n, RAIN, cc["rains"][0], x=r.randrange(-5, 6), y=r.randrange(-5, 6), dx=r.randrange(-20, 21), dy=r.randrange(-10, 11),
               **rk, lvl=lv, seed=r.randrange(0x10000), **ez)

def rnd_prog2(r, cc, tame):
    """A version-2 program (§7.2): OWN (a third with LAND) or bound-shaped. A first in-place track (PIECES layer old,
    SHRINK, RAIN reveal 1 or 2) only in OWN, in a shape that keeps the fold condition: when it moves pixels every later
    track lies apart from it, and a later track meeting a still one paints its whole area (a level or `new` backdrop).
    Untamed, one field is then perturbed (header flags, a verb, a kind, a reserved or unused byte, a range)."""
    own = r.random() < 0.6
    fl = (OWN | (LAND if r.random() < 0.35 else 0)) if own else 0
    tracks, moving, A = [], False, None
    if own and r.random() < 0.5:
        A = rnd_area2(r)
        l, t, w, h = A
        n, kind = r.randrange(1, 9), r.randrange(3)
        lead = [w2(r.randrange(1, 3))] if r.random() < 0.2 else []
        if kind == 0:
            model = r.choice([UNIFORM, RADIAL, RANDOM])
            grid = (1, 1) if model == UNIFORM else ((1, r.randrange(1, 17)) if model == RANDOM else (r.randrange(1, 9), r.randrange(1, 9)))
            dx = 0 if model == RADIAL else r.randrange(-80, 81)
            dy = r.randrange(-40, 41) if model == UNIFORM else 0
            f1 = r.choice([0, 1024, 2048, 4096, 6000])
            sg = pc(n, K_OLD, grid=grid, model=model, x=l + r.randrange(w), y=t + r.randrange(h), dx=dx, dy=dy,
                    lvl=(15, r.randrange(16)), seed=r.randrange(0x10000), f=(0, f1), vacate=r.randrange(16), ease=r.choice([0, 1]))
            moving = bool(f1) and (model == RADIAL or bool(dx) or bool(dy))
        elif kind == 1:
            wsc = (w, r.randrange(0, w + 1)) if r.random() < 0.6 else (0, 0)
            hsc = (h, r.randrange(0, h + 1)) if r.random() < 0.6 or wsc == (0, 0) else (0, 0)
            sg = sh(n, w=wsc, h=hsc, an=anc(r.randrange(3), r.randrange(3)), vacate=r.randrange(16), lvl=(15, r.randrange(16)),
                    ease=r.choice([0, 1]))
            moving = wsc != (0, 0) or hsc != (0, 0)
        else:
            sg = gly(n, RAIN, cc["rains"][r.choice([1, 2])], x=r.randrange(-4, 5), seed=r.randrange(0x10000),
                     lvl=(r.randrange(16), 15), ease=r.choice([0, 1]))
        tracks.append(track(rect(*A), 0xFF, *lead, sg))
    whole = []                                        # --c3x: single-rect tracks that paint their whole area
    for _ in range(r.randrange(0 if tracks else 1, 4)):
        area = rnd_area2(r, A if moving else None)
        if area is None: continue
        bd = r.choice([r.randrange(16), r.randrange(16), r.randrange(16)] + ([BD_NEW] if own else []))
        if cc.get("c3x") and r.random() < 0.3:        # a per-lens track: one size, one row range, the right rect shifted
            l, t, w, h = area
            lR = min(640 - w, max(0, l + r.randrange(-24, 25)))
            if not (A is not None and moving and overlaps((lR, t, w, h), A)):
                tracks.append(track((rect(*area), rect(lR, t, w, h)), bd,
                                    *[rnd_seg2(r, cc, own, area, pair=lR - l) for _ in range(r.randrange(1, 3))]))
                continue
        tracks.append(track(rect(*area), bd, *[rnd_seg2(r, cc, own, area) for _ in range(r.randrange(1, 3))]))
        whole.append(area)
    if cc.get("c3x") and len(tracks) < 8 and r.random() < 0.4:
        # backdrop none (§7.2's rule for a version-2 record): a lone REVEAL between WAITs in an OWN program (its ease never
        # falls), or a track inside an earlier one that paints its whole area — apart from any in-place track either way
        if own and (not whole or r.random() < 0.5):
            area = rnd_area2(r, A)
            if area is not None:
                l, t, w, h = area
                n_ = r.randrange(1, 9)
                tab = cc["etab"][n_][0] if r.random() < 0.3 else None
                ez = dict(ease=TABLE, table=tab) if tab is not None else dict(ease=r.choice([0, 1]))
                kind = r.choice([K_LEVEL, 0, K_NEW])
                rv = (r2(n_, r.randrange(4) | r.choice([0, SLIDE]), K_NEW, l, t, **ez) if kind == K_NEW else
                      r2(n_, r.randrange(4), K_LEVEL, l, t, src=r.randrange(16), w=r.randrange(1, w + 1), h=r.randrange(1, h + 1), **ez)
                      if kind == K_LEVEL else r2(n_, r.randrange(4), 0, l, t, src=r.choice(cc["recs"]), **ez))
                tracks.append(track(rect(*area), 0xFF, *([w2(r.randrange(1, 3))] if r.random() < 0.3 else []), rv))
        elif whole:
            l, t, w, h = r.choice(whole)
            w2_, h2_ = r.randrange(1, w + 1), r.randrange(1, h + 1)
            inner = (l + r.randrange(0, w - w2_ + 1), t + r.randrange(0, h - h2_ + 1), w2_, h2_)
            if A is None or not overlaps(inner, A):
                tracks.append(track(rect(*inner), 0xFF, rnd_seg2(r, cc, own, inner)))
    rec = bytearray(prog2(*tracks, fl=fl, reg=False))
    if not tame:                                      # one field perturbed
        k = r.random()
        if k < 0.15: rec[4] = r.choice([LAND, 0x04, 0x80, OWN | 0x08])
        elif k < 0.25: rec[r.choice([5, 6, 7])] = r.randrange(1, 256)
        elif len(rec) > 12:
            seg0 = 8 + 4 + (16 if rec[10] else 8)     # the first track's first segment
            off = seg0 + r.choice([0, 3, 4, 14, 15, 16, 20, 25, 28, 30, 32, 34, 36, 38])
            if off < len(rec): rec[off] = r.randrange(256)
    return bytes(rec)

def rnd_play2(r, cc, slot, pv):
    """A PLAY of a version-2 program, or a PLAY-AFTER (§7.7) — after the slot of the last owning PLAY two times in three."""
    p4, rec = r.choice(cc["v2"]) if r.random() < 0.93 else (r.randrange(0x10000), b"")
    if cc.get("c5a") and r.random() < 0.6: p4, rec = r.choice(cc["v2c5"])       # --c5a: §12's programs most of the time
    period = r.choice([16, 34, 34, 50, 128, r.randrange(15, 130)])
    P = [pv() for _ in range(4)] if r.random() < 0.3 else [0, 0, 0, 0]
    if cc.get("c3x"):
        if r.random() < 0.6: p4, rec = r.choice(cc["heavy"])                # a program priced at its share of the cap
        if r.random() < 0.5: P = [r.choice([0, 0, 1, 2, 3, 5, 10, 20, 60, 100, 119, 120, 300, 2048, 4096, -1]) for _ in range(4)]
    if cc.get("c4") and r.random() < 0.6:              # --c4: a program with text rows, with the parameters it was drawn for
        p4, rec, P0 = r.choice(cc["rows"])
        if P0 is not None and r.random() < 0.8: P = P0
    if p4 in cc.get("burnP", ()) and r.random() < 0.75: P = cc["burnP"][p4]     # --c5a: the P its program was drawn with
    tag = r.randrange(0x10000)
    owning = len(rec) > 4 and rec[0] == 2 and rec[4] & OWN
    if r.random() < 0.4:
        after = cc["own_slot"] if cc["own_slot"] is not None and r.random() < 0.67 else r.choice([0, 1, 2, 3, 4])
        sl = r.choice([s_ for s_ in range(4) if s_ != after] + ([after] if r.random() < 0.05 else []))
        if owning: cc["own_slot"] = sl
        return play_after(sl, period, p4, tag, after, P)
    sl = slot()
    if owning and sl < 4: cc["own_slot"] = sl
    return play(sl, period, p4, tag, cc["cap"], P)

def rnd_ring(r, cc):
    """LIST-RING (§7.8: valid and invalid flags, shifts past both ends) or a SET with a kind-3 parameter."""
    lst = r.choice([0, 0, 1, 2, 3, 4])
    if r.random() < 0.55:
        return bind_ring(lst, cc["itab"] if r.random() < 0.8 else r.choice([NONE, r.randrange(0x10000)]),
                         r.choice([1, 2, 4, 8, 8, 0, 1025]), r.choice([0, 0, 1, -1, 7, -9, 2000, -32768]),
                         r.choice([10, -10, 0, 20000]), r.randrange(256), r.choice([1, 1, 1, 0, 2, 0x80]))
    ev = r.choice([4, 5])
    return bind_set(r.randrange(8), 0xFF, ev, lst, 1 if ev == 4 else -1, r.choice([0, 0, 1, 2, 3]), 34,
                    r.choice(cc["lprogs"]), [(K_CUR, r.choice([0, 0, 1, -1, 32767, -32768]))] + [(2, 0)] * r.randrange(0, 3))

# ---- --c5a (with --c3; stages AK1a and AK1b-1, `FIRMWARE.md` §12.13): bits 14 to 16's forms. Only gen_c1's c3 path with C5A reaches it.
def build_c5a(r, c, cc):
    """Line profiles (n 1..8, one flat at 4095), a table with flat runs (the quiver) and a signed one (FLOW new), and 3–6
    OWN programs of §12's pieces (`rnd_prog_c5a`), kept apart in cc["v2c5"] and also among cc["v2"]. Both tables hold 6
    entries, the steps of the segments that name them: §5.4 refuses a table whose n is not the segment's steps (5)
    (review AK1a-V1 b, gap 1: with 7 entries every table-eased segment was refused at the walk)."""
    cc["c5a"] = True
    profs = [c.add(profile([r.randrange(4096) for _ in range(r.randrange(1, 9))])) for _ in range(3)] + [c.add(profile([4095]))]
    flat, osc = c.add(easing([1000, 1000, 2000, 2000, 3000, 4096])), c.add(easing([2048, 4096, 0, -2048, 0, 4096]))
    cc["v2c5"] = []
    for _ in range(r.randrange(3, 7)):
        rec = rnd_prog_c5a(r, profs, flat, osc)
        cc["v2c5"].append((c.add(rec), rec))
    if r.random() < 0.75:                             # AK1b-1: 2–4 programs with BURN (§12.6), its edges low (R 0..40) or any profile
        cc["burn"] = True
        cc["burnP"] = {}                              # a program with a parameter: the P its PLAY mostly carries
        edges = [c.add(profile([r.randrange(41) for _ in range(r.randrange(1, 12))])) for _ in range(2)] + profs
        for _ in range(r.randrange(2, 5)):
            rec, P = rnd_prog_burn(r, edges, flat)
            o4 = c.add(rec)
            cc["v2c5"].append((o4, rec))
            if P is not None: cc["burnP"][o4] = P
    if r.random() < 0.6:                              # 2–4 programs with the backdrop decay (§14.2, bit 20)
        cc["decay"] = True
        for _ in range(r.randrange(2, 5)):
            rec = rnd_prog_decay(r, cc)
            cc["v2c5"].append((c.add(rec), rec))
    if C5F:                                           # --c5f: 2–4 programs with PIECES model 3 (§12.7, bit 17), after --c5a's programs
        cc["fall"] = True
        for _ in range(r.randrange(2, 5)):
            rec = rnd_prog_fall(r, flat)
            cc["v2c5"].append((c.add(rec), rec))
    if C5T:                                           # --c5t: 2–4 programs with TILES (§13.3, bit 18), after --c5f's programs
        cc["tiles"] = True
        twin = r.random() < 0.5                      # one file in two: the first program's TAKE/USE twin beside it
        for i in range(r.randrange(2, 5)):
            for rec in rnd_prog_tiles(r, c, twin=twin and i == 0):
                cc["v2c5"].append((c.add(rec), rec))
    if C5L:                                           # --c5l: 3–5 programs with LINES (§13.8, bit 19) and 2–4 with TILES' bit-19 pieces
        cc["lines"] = True
        for _ in range(r.randrange(3, 6)):
            rec, own = rnd_prog_lines(r, c)
            o4 = c.add(rec)
            cc["v2c5"].append((o4, rec))
            if not own: cc["lprogs"] += [o4] * 2      # one without OWN also among the SETs' and COMMITs' programs
        twin = r.random() < 0.5
        for i in range(r.randrange(2, 5)):
            for rec in rnd_prog_tiles(r, c, twin=twin and i == 0, more=True):
                cc["v2c5"].append((c.add(rec), rec))
    if C5R:                                           # --c5r: 4–7 programs with ROWS' scale (§8.5, bit 25), and the pair a file ends with
        build_scale(r, c, cc)
    cc["v2"] += cc["v2c5"]
    cc["rec_bytes"] = {o4: d for o4, d in c.entries}

def rnd_prog_c5a(r, profs, flat, osc):
    """An OWN program (a third with LAND): an in-place track (FLOW old, SHRINK with bit 15's fields, PIECES layer old with
    0x10) three times in four, each with a vacate of §12.2's form; then 0–3 later tracks — a waiting track over the
    in-place area (its WAITs ≥ s_e, then FILL or FLOW new over a level backdrop) or a FLOW new track apart from it. One in
    five has one byte of its first segment perturbed (a refusal at the walk or the values)."""
    def area():
        a = rnd_area2(r)
        return (a[0] & ~1, a[1], a[2], a[3])          # an even left edge (§12.4's axis V)
    def vac(n, att):
        return r.choice([r.randrange(16), VAC_NEW | r.randrange(0, n + 1) << 8] + ([VAC_ATT | r.randrange(0, n + 1) << 8] if att else []))
    def flow_new(a):
        n = r.choice([r.randrange(1, 9), 6])
        ez = dict(ease=TABLE, table=osc) if n == 6 and r.random() < 0.5 else dict(ease=r.choice([0, 1]))
        return fl2(n, K_NEW, r.choice(profs), f=(r.randrange(-4096, 4097), r.randrange(-4096, 4097)), axis=r.choice([0, AXIS_H]),
                   lvl=(r.randrange(16), r.randrange(16)), **ez)
    tracks, A, se, moving = [], None, 0, False
    k = r.randrange(4)
    if k < 3:
        A = area(); l, t, w, h = A
        lead = [w2(r.randrange(1, 3))] if r.random() < 0.3 else []
        if k == 0:                                    # FLOW old (§12.4): axis V, f0 ≥ 0, f1 ≥ f0, an ease that never falls
            n = r.randrange(1, 9)
            f0 = r.choice([0, 0, r.randrange(0, 2000)])
            f1 = f0 + r.choice([0, r.randrange(1, 6000), 32767 - f0])
            sg = fl2(n, K_OLD, r.choice(profs), f=(f0, f1), vacate=vac(n, True), lvl=(15, r.randrange(16)), ease=r.choice([0, 1]))
            moving = f1 != f0
        elif k == 1:                                  # SHRINK on bit 15 (§12.5): the carry, the row profile, 0x11, the quiver
            n = 6 if r.random() < 0.4 else r.randrange(1, 9)
            ez = dict(ease=TABLE, table=flat) if n == 6 else dict(ease=r.choice([0, 1]))
            carry, wide = r.random() < 0.3, r.random() < 0.7
            w0 = (r.randrange(1, w + 1) if carry else w) if wide else 0
            wsc = (w0, r.randrange(0, w0 + 1)) if wide else (0, 0)
            h0 = (r.randrange(1, h + 1) if carry else h) if not wide or r.random() < 0.3 else 0
            hsc = (h0, r.randrange(0, h0 + 1)) if h0 else (0, 0)
            one_axis = wide != bool(h0)
            prof = wide and not h0 and r.random() < 0.6
            att = one_axis and r.random() < 0.6
            an = anc(r.choice([0, 2]) if att and not wide else r.randrange(3), r.choice([0, 2]) if att and wide else r.randrange(3))
            opt = (SH_CARRY if carry else 0) | (SH_PROFILE if prof else 0)
            sg = sh(n, w=wsc, h=hsc, an=an, vacate=(VAC_ATT | r.randrange(0, n + 1) << 8) if att else vac(n, False),
                    lvl=(15, r.randrange(16)), opt=opt, aux0=r.choice(profs) if prof else 0,
                    dxL=r.choice([0, r.randrange(1, 64)]) if att else 0, **ez)
            moving = True
        else:                                         # PIECES layer old (§7.4) with §12.2's 0x10
            n = r.randrange(1, 9)
            model = r.choice([UNIFORM, RADIAL, RANDOM])           # §7.4's grids: uniform 1 × 1, random 1 × gh
            grid = (1, 1) if model == UNIFORM else ((1, r.randrange(1, 17)) if model == RANDOM else (r.randrange(1, 9), r.randrange(1, 9)))
            sg = pc(n, K_OLD, grid=grid, model=model, x=l + r.randrange(w), y=t + r.randrange(h),
                    dx=0 if model == RADIAL else r.randrange(-80, 81), dy=r.randrange(-40, 41) if model == UNIFORM else 0,
                    f=(0, r.choice([1024, 4096])), lvl=(15, r.randrange(16)), vacate=vac(n, False), ease=r.choice([0, 1]))
            moving = True
        tracks.append(track(rect(*A), 0xFF, *lead, sg))
        se = sum(sg_[1] for sg_ in lead) + n
    for _ in range(r.randrange(0 if tracks else 1, 4)):
        if A is not None and moving and r.random() < 0.5:   # §12.8: a waiting track over the in-place area
            waits = [w2(se)] if r.random() < 0.6 else [w2(se - se // 2), w2(se // 2)] if se > 1 else [w2(se)]
            tracks.append(track(rect(*A), r.randrange(16), *waits, r.choice([f2(r.randrange(1, 5), r.randrange(16)), flow_new(A)])))
            continue
        a = rnd_area2(r, A if A is not None else None)
        if a is None: continue
        a = (a[0] & ~1, a[1], a[2], a[3])
        if A is not None and overlaps(a, A): continue
        tracks.append(track(rect(*a), r.randrange(16), flow_new(a)))
    rec = bytearray(prog2(*tracks, fl=OWN | (LAND if r.random() < 0.3 else 0), reg=False))
    if r.random() < 0.2 and len(rec) > 12:
        seg0 = 8 + 4 + (16 if rec[10] else 8)
        off = seg0 + r.choice([3, 4, 5, 20, 26, 27, 36, 37])
        if off < len(rec): rec[off] = r.randrange(256)
    return bytes(rec)

def rnd_prog_fall(r, flat):
    """An OWN program (a third with LAND) with PIECES model 3 (§12.7): its first track layer old in place (backdrop none)
    two times in three, else layer new over a level or `new`; one in four per lens (dxR 0, x inside each lens's area on
    layer old); grids to 16 × 16, 64 × 4 and 1 × 1; the slant, the cut offset, the crack and edge levels, edges with m
    0..31 or none, a stagger below the steps, a table over n' = steps − stagger when n' is 6; layer old's drift and fall in
    their ranges and f1 = 0 one in six (still), layer new's any s16. Then 0–3 later tracks kept to §7.2's fold condition
    (model 3 moves pixels unless f1 = 0): over a moving layer old a track waits it out (its WAITs ≥ s_e) and paints its
    whole area, or lies apart; over a still one it may meet it at once. One in five has one byte of its first segment
    changed (a refusal at the walk or the values, or a form still taken)."""
    A = rnd_area2(r); l, t, w, h = A
    old, per = r.random() < 2 / 3, r.random() < 0.25
    d = max(0, min(r.randrange(0, 9), 640 - (l + w)))
    n = r.randrange(1, 13)
    s = r.choice([0, 0, r.randrange(0, n)])
    grid = r.choice([(r.randrange(1, 17), r.randrange(1, 17)), (r.randrange(1, 17), r.randrange(1, 17)), (64, 4), (1, 1), (16, 16)])
    edges = r.random() < 0.6
    kw = dict(grid=grid, model=FALL, stagger=s, slant=r.randrange(256), y=r.randrange(256), crack=r.randrange(16),
              edge=r.randrange(16), edges=edges, m=r.randrange(32) if edges else 0, seed=r.randrange(65536),
              lvl=(r.randrange(16), r.randrange(16)), opt=r.choice([0, 0, 0x80]))
    kw.update(dict(ease=TABLE, table=flat) if n - s == 6 and r.random() < 0.5 else dict(ease=r.choice([0, 1])))
    if old:
        x = l + r.randrange(w + 1)
        f1 = 0 if r.random() < 1 / 6 else r.choice([4096, r.randrange(1, 32768)])
        sg = pc(n, K_OLD, x=x, xR=x + d if per else None, dxR=0 if per else None, dx=r.choice([0, 4096, r.randrange(4097)]),
                dy=r.choice([0, r.randrange(400), r.randrange(32768)]), f=(0, f1),
                vacate=r.choice([r.randrange(16), VAC_NEW | r.randrange(0, n + 1) << 8]), **kw)
        bd, moving = 0xFF, f1 != 0
    else:
        x = r.randrange(-32768, 32768) if r.random() < 0.2 else l + r.randrange(w + 1)
        sg = pc(n, K_NEW, x=x, xR=x + d if per else None, dxR=0 if per else None, dx=r.randrange(-32768, 32768),
                dy=r.randrange(-32768, 32768), f=(r.randrange(-32768, 32768), r.randrange(-32768, 32768)), **kw)
        bd, moving = r.choice([r.randrange(16), BD_NEW]), False
    AR = (l + d, t, w, h)
    tracks = [track((rect(*A), rect(*AR)) if per else rect(*A), bd, sg)]
    for _ in range(r.randrange(0, 4)):
        if old and moving and r.random() < 0.5:      # §12.8: a waiting track over the in-place area, then a FILL over a level
            tracks.append(track(rect(*A), r.randrange(16), w2(n), f2(r.randrange(1, 5), r.randrange(16))))
            continue
        if old and not moving and r.random() < 0.5:  # a still fall: a later track may meet it at once
            tracks.append(track(rect(l, t, max(1, w // 2), max(1, h // 2)), r.randrange(16), f2(r.randrange(1, 9), r.randrange(16))))
            continue
        a = rnd_area2(r, A if old else None)
        if a is None or (old and (overlaps(a, A) or overlaps(a, AR))): continue
        tracks.append(track(rect(*a), r.randrange(16), f2(r.randrange(1, 9), r.randrange(16))))
    rec = bytearray(prog2(*tracks, fl=OWN | (LAND if r.random() < 0.3 else 0), reg=False))
    if r.random() < 0.2:
        seg0 = 8 + 4 + (16 if rec[10] else 8)
        rec[seg0 + r.choice([3, 10, 11, 12, 13, 16, 17, 26, 27, 33, 35, 36, 37, 38, 39])] = r.randrange(256)
    return bytes(rec)

def rnd_lines_rec(r, kind):
    """A MESH or BOLT record (§13.8), each field drawn over its range or at its edges: CONTOURS of 1–3 loops (2–12 points; flat
    or with depth, cstep 0–4) or EDGES of 3–10 vertices, `near` before or inside the object, scales that may pass an end over
    the clamp; `vb` 0, a few visits (a step stopped part-way) or up to 1,500. One in ten has one byte changed."""
    vb = r.choice([0, r.randrange(1, 60), r.randrange(1500), r.randrange(1500), 1500])
    if kind == L_BOLT:
        rec = bolt_rec(d=r.randrange(1, 6), br=r.randrange(4), fl=r.choice([1, 2, 3, 255]), halo=r.randrange(16), amp=r.choice([0, 64, 200, 600, 16383]),
                       bd=r.choice([0, 0, r.randrange(-16, 17)]), vb=vb)
    else:
        size, d3 = r.choice([10, 60, 200, 4000]), r.randrange(-60, 61)
        pt = lambda: r.randrange(-size, size + 1)
        kw = dict(f=r.choice([1, 60, 300, 1000, 4096]), near=r.choice([1, 30, 200]), dist=r.choice([200, 300, 1000, r.randrange(-50, 400), 32767]),
                  eye=r.choice([0, 0, 3, r.randrange(20)]), tilt=r.choice([0, 40, r.randrange(1024)]), vb=vb)
        if r.random() < 0.5:
            rec = mesh_rec(loops=[[(pt(), pt()) for _ in range(r.randrange(2, 13))] for _ in range(r.randrange(1, 4))], depth=r.choice([0, 0, 24, r.randrange(200)]),
                           cstep=r.randrange(5), **kw)
        else:
            n = r.randrange(3, 11)
            rec = mesh_rec(verts=[(pt(), pt(), r.choice([d3, pt()])) for _ in range(n)], edges=[(r.randrange(n), r.randrange(n)) for _ in range(r.randrange(1, 16))], **kw)
    if r.random() < 0.1:
        rec = bytearray(rec); rec[r.randrange(min(len(rec), 24))] = r.randrange(256)
    return bytes(rec)

def rnd_lines_fields(r, kind, area):
    """A LINES segment's fields but src and n (§13.8): the anchor in or near `area` (screen px), its move, the scale or the
    progress, the angles or the bolt's end, a level ramp; now and then a coordinate at its range's edge."""
    l, t, w, h = area
    at = lambda a, n: r.randrange(a - 20, a + n + 21)
    kw = dict(x=at(0, w), y=at(0, h), dx=r.choice([0, 0, r.randrange(-60, 61)]), dy=r.choice([0, 0, r.randrange(-60, 61)]), xR=at(0, w), dxR=r.choice([0, r.randrange(-60, 61)]),
              lvl=(r.randrange(16), r.randrange(16)), seed=r.randrange(65536), opt=r.choice([0, 0, 0x80]))
    if kind == L_BOLT: kw.update(w=r.choice([(4096, 4096), (0, 4096), (r.randrange(4097), r.randrange(4097))]), a=(at(0, w), at(0, h)))
    else: kw.update(w=r.choice([(256, 256), (51, 256), (0, 400), (r.randrange(8193), r.randrange(8193))]), a=(r.randrange(-1100, 1100), r.choice([0, 1024, r.randrange(-1100, 1100)])))
    if r.random() < 0.08: kw[r.choice(["x", "y", "dx", "dy"])] = r.choice([32767, -32768])
    return kw

def rnd_prog_lines(r, c):
    """A program with 1–2 LINES segments (§13.8) in one track, WAITs before, between or after them, over a level, or in an OWN
    program over `new`, or with no backdrop inside an earlier track's area (a FILL's, as Arc's over its pan); one in four per
    lens; now and then a level or a scale past its range, or a byte of the segment changed. Returns it and whether it owns."""
    area = rnd_area2(r); l, t, w, h = area
    per = r.random() < 0.25
    d = max(0, min(2 * r.randrange(0, 5), 640 - (l + w)))
    own = r.random() < 0.6
    segs = []
    for _ in range(r.randrange(1, 3)):
        if r.random() < 0.3: segs.append(w2(r.randrange(1, 4)))
        kind = r.choice([L_MESH, L_BOLT])
        sg = bytearray(ln(r.randrange(1, 13), kind, c.add(rnd_lines_rec(r, kind)), ease=r.choice([0, 1]), **rnd_lines_fields(r, kind, area)))
        if r.random() < 0.08: sg[r.choice([1, 2, 3, 6, 10, 18, 19, 20, 24, 28, 29, 30, 31, 32, 34, 36, 38])] = r.randrange(256)
        segs.append(bytes(sg))
    if r.random() < 0.3: segs.append(w2(r.randrange(1, 4)))
    bd = r.choice(([0x21] if own else []) + [r.randrange(16), r.randrange(16), 0xFF])
    rects = (rect(l, t, w, h), rect(l + d, t, w, h)) if per else rect(l, t, w, h)
    first = [track(rects, r.randrange(16), f2(sum(s_[1] for s_ in segs), r.randrange(16)))] if bd == 0xFF and r.random() < 0.9 else []
    return prog2(*first, track(rects, bd, *segs), fl=(OWN | (LAND if r.random() < 0.3 else 0)) if own else 0, reg=False), own

def build_scale(r, c, cc):
    """`--c5r`'s records and programs: `cc["scaled"]` the (table, pitch) pairs, `cc["whole"]` a program of one plain row whose ink
    lies in its box and the same with the option from the pitch to the pitch."""
    cc["scale"] = True
    gs = [c.add(glyph(w, h, rnd_levels(r, w * h))) for w, h in ((4, 8), (8, 11), (6, 10))]
    fnt = c.add(font224([gs[k % 3] for k in range(224)]))
    pics = [(c.add(image2(w, h, rnd_levels(r, w * h))), h) for w, h in [(r.randrange(2, 24), r.randrange(2, 30)) for _ in range(3)]]
    def items(lo, hi):                                # each item's rows inside lo..hi, ink past a box of fewer rows
        its = [run_(fnt, r.randrange(-6, 30), r.randrange(lo, hi - 10), rnd_codes(r, r.randrange(1, 12)), L=r.choice([15, 15, r.randrange(16)])) for _ in range(r.randrange(1, 3))]
        p4, ph = r.choice(pics)
        if ph <= hi - lo: its.append(piece_(p4, r.randrange(-10, 100), r.randrange(lo, hi - ph + 1), L=r.choice([15, r.randrange(16)])))
        for _ in range(r.randrange(3)):
            fh = r.randrange(1, min(hi - lo, 120) + 1)
            its.append(fill_(r.randrange(-10, 60), r.randrange(lo, hi - fh + 1), r.choice([1, 200, 700, r.randrange(1, 90)]), fh, L=r.choice([0, r.randrange(16)])))
        r.shuffle(its)
        return its
    recs = [c.add(rec_(-20, 150, *items(-20, 130 if k == 0 else 60))) for k in range(5)]
    cc["scaled"] = []
    for P_ in [r.randrange(1, 61) for _ in range(5)] + [r.randrange(61, 130)]:
        cc["scaled"].append((c.add(tab_([r.choice(recs) for _ in range(3)], pitch=P_, ring=r.random() < 0.5)), P_))
    for _ in range(r.randrange(4, 8)):
        rec, own = rnd_prog_scale(r, c, cc)
        o4 = c.add(rec)
        cc["v2c5"].append((o4, rec))
        if not own: cc["lprogs"] += [o4] * 2          # one without OWN also among the SETs' and COMMITs' programs
    P_ = r.randrange(12, 70)
    tab = c.add(tab_([c.add(rec_(0, P_, *items(0, P_)))], pitch=P_))
    l, t, w, h = rnd_area2(r)
    n, kw = r.randrange(2, 9), dict(x=l + r.randrange(-20, 21), y=t + r.randrange(-P_, h), dx=r.randrange(-30, 31), dy=r.randrange(-30, 31), lvl=(r.randrange(16), r.randrange(16)), ease=r.choice([0, 1]))
    bd = r.randrange(16)
    cc["whole"] = [c.add(prog2(track(rect(l, t, w, h), bd, s_), reg=False)) for s_ in (rws(n, tab, 1, **kw), rws(n, tab, 1, opt=1, w0=P_, w1=P_, anchor=r.randrange(3), **kw))], n

def rnd_prog_scale(r, c, cc):
    """A program with 1–2 scaled rows (§8.5) in one track, WAITs before, between or after them, over a level or, OWN, over `new`;
    one in four per lens; one segment in eight with a byte changed. Returns it and whether it owns."""
    l, t, w, h = rnd_area2(r)
    d = max(0, min(r.randrange(0, 9), 640 - (l + w))) if r.random() < 0.25 else None
    own = r.random() < 0.4
    segs = []
    for _ in range(r.randrange(1, 3)):
        if r.random() < 0.3: segs.append(w2(r.randrange(1, 4)))
        tab, P_ = r.choice(cc["scaled"])
        n = r.randrange(1, 13)
        w0, w1 = r.choice([(0, P_), (P_, 0), (P_, P_), (1, P_), (r.randrange(P_ + 1), r.randrange(1, P_ + 1))])
        kw = dict(x=l + r.randrange(-30, 31), y=t + r.randrange(-P_, h + 1), dx=r.choice([0, r.randrange(-60, 61)]), dy=r.choice([0, r.randrange(-60, 61)]),
                  lvl=r.choice([(15, 15), (r.randrange(16), r.randrange(16))]), ease=r.choice([0, 1]))
        if r.random() < 0.3:
            kw.update(ease=TABLE, lvl=(r.randrange(16),) * 2, table=c.add(easing([r.randrange(-150, 4300) for _ in range(n - 1)] + [4096])))
        if d is not None: kw.update(xR=kw["x"] + d + r.choice([0, 1, -2]), dxR=kw["dx"] + r.choice([0, 3, -5]))
        sg = bytearray(rws(n, tab, 1, first=r.choice([0, 0, 1, 2, -1, 3]), opt=r.choice([1, 1, 0x81]), w0=w0, w1=w1, anchor=r.randrange(3), **kw))
        if r.random() < 0.125: sg[r.choice([1, 2, 3, 6, 10, 18, 19, 20, 20, 26, 28, 28, 30, 32, 32, 33, 34, 34, 35, 36, 38, 39])] = r.randrange(256)
        segs.append(bytes(sg))
    if r.random() < 0.3: segs.append(w2(r.randrange(1, 4)))
    rects = rect(l, t, w, h) if d is None else (rect(l, t, w, h), rect(l + d, t, w, h))
    return prog2(track(rects, r.choice(([0x21] if own else []) + [r.randrange(16)] * 2), *segs), fl=(OWN | (LAND if r.random() < 0.3 else 0)) if own else 0, reg=False), own

def whole_pair(steps, now, full, kf, writes, whole):
    """The end of a `--c5r` file: a new session, then the row plain and the row at its whole pitch, each from the keyframe and at
    every step → the "same" key's pairs."""
    (plain, scaled_), n = whole
    steps += [step({"lease": "release"}, {"tick": now + 10}, {"lease": "acquire"}, {"cachesize": 256}, {"flags": full}), step(*writes)]
    at = []
    for i, p4 in enumerate((plain, scaled_)):
        t = now + 1000 * (i + 1)
        steps += [step({"tick": t}, kf), step({"tick": t + 40}, msg(play(0, 34, p4, 0x7C00 + i)))]
        at.append(len(steps) - 1)
        steps += [step({"tick": t + 40 + k * 34}, wake()) for k in range(1, n + 2)]
    return [[at[0] + k, at[1] + k] for k in range(n + 2)]

def rnd_prog_tiles(r, c, twin=False, more=False):
    """An OWN program (a third with LAND) whose first track is TILES (§13.3) in place, backdrop none, over an area with an
    even left edge (one in four per lens), its tile record added to the cache first: each side, flags drawn from the taken
    forms (TAKE, USE or neither; LAND; GLOW with G 1..15, GLOW ALL; OLD, or NEW with LAND); the three schedules (a sweep's
    cx and cy in range, radial's centre anywhere); every path with the dot, or the fragment (NEW and LAND, no OLD); the
    bytes in range. The specks (§13.7): the density 0, 1, 64, 200 or 256, S 0..7 (0 with the fragment), the depth modes
    0–2 with D 0, 5, 7 and 15, sb small (a step stopped part-way) or up to 2,000. One area in four lies flush with a panel
    edge (specks past it are clipped); one track in four has WAITs before the TILES segment, one in four after it. Then 0–2
    later tracks apart from it. One in five has one byte of its record or segment changed (a refusal at the walk or the
    values, or a form still taken). Returns the program in a list; with [twin] the record takes TAKE, and its twin follows —
    the same program and record with TAKE changed to USE, on the same grid (area, tw, th) and σ — so that a later PLAY or
    PLAY-AFTER of the twin reads the first one's mask (§13.4). With [more] (--c5l) the record takes one or more of bit 19's
    pieces: the streak (slag 1–8, or 255; vb a few visits or many), an overlay, the bolt column with its overlay's BOLT (cx, cy
    from 0); the twin's record names the same overlay."""
    l, t, w, h = rnd_area2(r); l &= ~1
    if r.random() < 0.25:                             # flush with an edge: left, right (its left edge kept even), top, bottom
        e = r.randrange(4)
        if e == 0: l = 0
        elif e == 1: l = (640 - w) & ~1; w = 640 - l
        elif e == 2: t = 0
        else: t = 480 - h
    per = r.random() < 0.25
    d = max(0, min(2 * r.randrange(0, 5), 640 - (l + w)))
    sched, path = r.randrange(3), r.randrange(4)
    draw = DR_DOT if path == PA_TWINKLE or r.random() < 0.6 else DR_FRAG
    fl = r.choice([0, T_TAKE, T_TAKE, T_USE]) | (T_LAND if r.random() < 0.8 else 0)
    if twin: fl = fl & ~T_USE | T_TAKE
    if r.random() < 0.4: fl |= T_GLOW | (T_GLOWALL if r.random() < 0.3 else 0)
    if draw == DR_FRAG: fl |= T_LAND | T_NEW
    elif r.random() < 0.3: fl |= T_OLD
    elif fl & T_LAND and r.random() < 0.3: fl |= T_NEW
    cxy = (lambda: r.randrange(-128, 128)) if sched == SC_SWEEP else (lambda: r.randrange(-3000, 3000)) if sched == SC_RADIAL else (lambda: 0)
    used = 8 if path == 0 else 6 if path in (PA_DRIFT, PA_RADIAL) else 0
    P = [r.randrange(-600, 600) if i < used else 0 for i in range(8)]
    if path == PA_RADIAL: P[3], P[5] = r.randrange(0, 4097), r.randrange(2)
    tw, th = r.choice([(2, 8), (8, 2), (4, 4), (4, 8), (8, 4), (8, 8)])
    rec = bytearray(tile_rec(tw, th, fl, sched, path, draw, lift0=r.randrange(20), land0=r.randrange(24), span=r.randrange(256),
                             jit=r.randrange(8), lag=r.randrange(6), lspan=r.randrange(256), cx=cxy(), cy=cxy(), life=r.randrange(1, 256),
                             nlife=r.randrange(1, 256), flight=r.randrange(1, 256), lv=r.randrange(256), sw=r.randrange(1, 5), sh=r.randrange(1, 5),
                             m=r.randrange(1, 5) if path == PA_TWINKLE else 1, dep=r.choice([0, 0x05, 0x10, 0x1F, 0x20, 0x27, 0x2F]),
                             G=r.randrange(1, 16) if fl & T_GLOW else 0, sb=r.randrange(8) if r.random() < 0.25 else r.randrange(2000), P=P))
    if more:                                          # bytes of the drawn record rewritten: no draw of the lines above moves
        what = r.choice(["streak", "overlay", "bolt", "bolt", "both", "all"])
        if what in ("streak", "both", "all") and path != PA_TWINKLE:
            rec[3] = rec[3] & 0x0F | DR_STREAK << 4
            rec[23], rec[30:32] = r.choice([1, 2, 3, 8, 255]), u16(r.choice([0, 5, 60, r.randrange(1500)]))
            if draw == DR_FRAG: draw = DR_STREAK
        if what != "streak":
            kind = L_BOLT if what in ("bolt", "all") else r.choice([L_MESH, L_BOLT])
            kw = rnd_lines_fields(r, kind, (l, t, w, h))
            if what in ("bolt", "all"):
                kw.update(dx=0, dy=0, dxR=0)
                rec[3] = rec[3] & 0xFC | SC_BOLT
                rec[12:16] = s16(r.randrange(0, 60)) + s16(r.randrange(0, 200))
            rec[26:28] = u16(c.add(ln(0, kind, c.add(rnd_lines_rec(r, kind)), **kw)))
    n = r.randrange(1, 13)
    sg = bytearray(tl(n, 0, seed=r.randrange(65536), lvl=(r.randrange(16), r.randrange(16)), tau0=r.choice([0, 0, r.randrange(30)]),
                      ease=r.choice([0, 1]), opt=r.choice([0, 0, 0x80]), dens=r.choice([0, 1, 64, 200, 256, 256]),
                      S=0 if draw == DR_FRAG else r.randrange(8)))
    if r.random() < 0.2:
        if r.random() < 0.6: rec[r.randrange(48)] = r.randrange(256)
        else: sg[r.choice([0, 1, 3, 6, 10, 16, 18, 19, 20, 24, 26, 28, 32, 33, 34, 36, 37, 38, 39])] = r.randrange(256)
    r4 = c.add(bytes(rec))
    sg[4:6] = u16(r4)
    A, AR = (l, t, w, h), (l + d, t, w, h)
    pre = [w2(r.randrange(1, 4))] if r.random() < 0.25 else []
    post = [w2(r.randrange(1, 4))] if r.random() < 0.25 else []
    area = (rect(*A), rect(*AR)) if per else rect(*A)
    later = []
    for _ in range(r.randrange(0, 3)):
        a = rnd_area2(r, A)
        if a is None or overlaps(a, AR): continue
        later.append(track(rect(*a), r.randrange(16), f2(r.randrange(1, 9), r.randrange(16))))
    pfl = OWN | (LAND if r.random() < 0.3 else 0)
    out = [prog2(track(area, 0xFF, *pre, bytes(sg), *post), *later, fl=pfl, reg=False)]
    if twin:                                          # TAKE → USE in a record of its own; everything else the same
        rec[2] = rec[2] & ~T_TAKE | T_USE
        sg[4:6] = u16(c.add(bytes(rec)))
        out.append(prog2(track(area, 0xFF, *pre, bytes(sg), *post), *later, fl=pfl, reg=False))
    return out

def rnd_prog_burn(r, edges, flat):
    """An OWN program with BURN (§12.6; a third with LAND) and the P it is played with, None when no field takes one. Its
    track keeps the fold condition whatever lies over it: h never falls, so each step paints every place an earlier one
    painted. Four shapes: over the panel (backdrop none, WAITs and one BURN), over a level (one or two BURNs, the second
    from the first's height), in a waiting track (§12.8) over a SHRINK or FLOW layer old, under a later FILL track that lies
    inside it. Three in ten stand on per-lens tracks, three in ten hold after the BURN (a trailing WAIT), three in ten take
    y, dy or the steps from a parameter. y and dy keep the fire inside the area for some steps, over a low edge (`edges`'
    first two); one program in seven is `wild`: any edge, y and dy up to 32,767 (review AK1b1-V1 b, finding 1: those
    values in every fourth program showed the below part alone). One in five has one byte of a BURN segment perturbed."""
    l, t, w, h = rnd_area2(r)
    l &= ~1
    shift = (min(640 - w, max(0, l + 2 * r.randrange(-12, 13))) & ~1) - l if r.random() < 0.3 else None      # the right rect's, even
    at = lambda x, y, w_, h_: rect(x, y, w_, h_) if shift is None else (rect(x, y, w_, h_), rect(x + shift, y, w_, h_))
    A, wild = at(l, t, w, h), r.random() < 0.15
    P = [0, 0, 0, 0] if r.random() < 0.3 else None
    def burn(n, y, pr=0, steps_param=False):
        tmax = r.choice([0, r.randrange(1, 60), r.randrange(1, 60), 255])
        # no table where the steps come from a parameter: a value other than n against the table's 6 is refused (5) at the walk
        ez = dict(ease=TABLE, table=flat) if n == 6 and not steps_param and r.random() < 0.6 else dict(ease=r.choice([0, 1]))
        dy = r.choice([0] + [r.randrange(1, h + 40) for _ in range(5)] + [32767] * wild)
        sg = bn(n, r.choice(edges if wild else edges[:2]), y=y, dy=dy, tmax=tmax, kw=r.choice([1, r.randrange(1, 30), r.randrange(1, 30), 255]) if tmax else r.choice([0, 8]),
                s=r.choice([0, r.randrange(1, 30), r.randrange(1, 30), 255]), fl=r.choice([1, 2, 3, 255]), dens=r.choice([0, 24, 128, 255]),
                hot=r.randrange(16), tip=r.randrange(16), scorch=r.randrange(16), ember=r.randrange(16), char=r.randrange(16),
                below=r.choice([r.randrange(16), VAC_NEW | r.randrange(0, n + 1) << 8]), seed=r.randrange(0x10000), opt=r.choice([0, 0x80]), pref0=pr, **ez)
        return sg, min(y + dy, 32767)
    n, pr = r.choice([r.randrange(1, 9), 6]), 0
    if P is not None:                                 # §12.6's fields the DSL offers by a parameter: Y, DY, the steps
        k, (f, v) = r.randrange(4), r.choice([(F_Y, r.randrange(0, h + 1)), (F_DY, r.randrange(1, h + 40)), (F_STEPS, r.choice([m for m in range(1, 9) if m != n]))])
        P[k], pr = v, pref(k, f)                      # the steps a parameter gives: never n itself (the segment's own steps change)
    y0 = r.choice([0, 0, r.randrange(0, h + 1)] + [32767] * wild)
    sg, y1 = burn(n, y0, pr, steps_param=P is not None and f == F_STEPS)
    k = r.randrange(4)
    lead, hold = [w2(r.randrange(1, 3))] if r.random() < 0.3 else [], [w2(r.randrange(1, 4))] if r.random() < 0.3 else []
    if k == 0: tracks = [track(A, 0xFF, *lead, sg, *hold)]
    elif k == 1: tracks = [track(A, r.randrange(16), *lead, sg, *([burn(r.randrange(1, 9), y1)[0]] if r.random() < 0.5 else []), *hold)]
    elif k == 2:
        m = r.randrange(1, 5)
        ip = sh(m, w=(w, r.randrange(w)), vacate=r.randrange(16)) if r.random() < 0.5 else fl2(m, K_OLD, r.choice(edges), f=(0, 4096), vacate=r.randrange(16))
        tracks = [track(A, 0xFF, ip), track(A, r.choice([0xFF, r.randrange(16)]), w2(m), sg, *hold)]
    else:
        iw, ih = r.randrange(1, w + 1), r.randrange(1, h + 1)
        tracks = [track(A, 0xFF, *lead, sg, *hold), track(at(l + r.randrange(w - iw + 1), t + r.randrange(h - ih + 1), iw, ih), r.randrange(16), f2(r.randrange(1, 9), r.randrange(16)))]
    rec = bytearray(prog2(*tracks, fl=OWN | (LAND if r.random() < 0.3 else 0), reg=False))
    off = bytes(rec).find(sg)
    if r.random() < 0.2: rec[off + r.choice([3, 4, 5, 6, 11, 17, 18, 20, 26, 27, 28, 33, 35, 35, 36, 37, 39])] = r.randrange(256)
    return bytes(rec), P

def rnd_prog_decay(r, cc):
    """A program with the backdrop decay (§14.2, bit 20): its first track over an area with 0x22 and the decay byte — a DRAW of
    a record moving across it (opt bit 4 in half), a FILL or WAITs, after a leading WAIT in one in five — and in half a
    `none` track inside it filling a level; one in four per lens. Mostly a form the glasses take (played, bound by the
    fuzz's SETs never: its lists bind version-1 programs); f = 0 in one in eight, an OWN program in one in ten and a
    version-1 record in one in ten (each 5). Its steps on the engine's refresh dim what the panel holds, so the vector's
    tick list decides each step's picture, on both sides alike."""
    l, t, w, h = rnd_area2(r)
    shift = min(640 - w, max(0, l + r.randrange(-24, 25))) - l if r.random() < 0.25 else None
    at = lambda x, y, w_, h_: rect(x, y, w_, h_) if shift is None else (rect(x, y, w_, h_), rect(x + shift, y, w_, h_))
    fs = (r.randrange(1, 16) << 4 | r.randrange(16)) if r.random() < 0.875 else r.randrange(16)
    n, k = r.randrange(1, 9), r.randrange(3)
    if k == 0:
        x, dx = l + r.randrange(-20, w), r.randrange(-80, 81)
        sg = d2(n, r.choice(cc["recs"]), x, t + r.randrange(-10, h), dx=dx, dy=r.randrange(-40, 41), opt=r.choice([0, 0x10]),
                lvl=(r.randrange(16), 15), xR=None if shift is None else x + shift, dxR=None if shift is None else dx, ease=r.choice([0, 1]))
    elif k == 1: sg = f2(n, r.randrange(16))
    else: sg = w2(n)
    tracks = [track(at(l, t, w, h), BD_DECAY, *([w2(r.randrange(1, 3))] if r.random() < 0.2 else []), sg, res=fs)]
    if r.random() < 0.5:
        iw, ih = r.randrange(1, w + 1), r.randrange(1, h + 1)
        tracks.append(track(rect(l + r.randrange(w - iw + 1), t + r.randrange(h - ih + 1), iw, ih), 0xFF, f2(r.randrange(1, 9), r.randrange(16))))
    u = r.random()
    if u < 0.1: return prog(track(rect(l, t, w, h), BD_DECAY, wait(n), res=fs), reg=False)
    return prog2(*tracks, fl=OWN if u < 0.2 else 0, reg=False)

# ---- --c3x (stage X2D, `C3-decisions.md` Y, C-2): what `--c3` never made. Only gen_c1's c3 path with C3X reaches it.
def overlaps(a, b):
    return a[0] < b[0] + b[2] and b[0] < a[0] + a[2] and a[1] < b[1] + b[3] and b[1] < a[1] + a[3]

def build_c3x_tables(r, c, cc):
    """Ease-2 tables (§5.4: n entries, E[n] = 4096) for every step count 1..8: one whose E never falls and, from n = 3,
    one that falls once — a segment of n steps (n' under stagger) names one of its own n."""
    cc["etab"] = {}
    for n in range(1, 9):
        rise = sorted(r.randrange(0, 4097) for _ in range(n - 1)) + [4096]
        fall = None
        if n >= 3:
            f = list(rise)
            k = r.randrange(1, n - 1)                 # E[k + 1] below E[k]
            f[k - 1] = max(f[k - 1], 600)
            f[k] = f[k - 1] - r.randrange(1, f[k - 1] + 1)
            fall = c.add(easing(f))
        cc["etab"][n] = (c.add(easing(rise)), fall)

def tune_x(c, region, target, own, rec4=None):
    """A program inside `region` (l, t, w, h) whose §7.12 C is exactly `target`, T 8: tracks of the region and one of
    w × q0 — OWN two-axis DRAWs of `new` over backdrop `new` (1,024 + 11·A), or bound two-axis DRAWs of the record
    `rec4` over a level (1,024 + 26·L + Ha·(11·w + its width)) — then two level backdrops over a WAIT (1,024 + A) of
    w × q2 and k2 × 1. None when the region cannot hold it in eight tracks."""
    l, t, w, h = region
    fl = OWN if own else 0
    def big(hh): return (track(rect(l, t, w, hh), BD_NEW, dnew(8, l, t, w0=1, w1=1)) if own else
                         track(rect(l, t, w, hh), 3, d2(8, rec4, l, t, w0=1, w1=1)))
    def lvl(ww, hh): return track(rect(l, t, ww, hh), 2, w2(8))
    cost1 = lambda tr: pcost(c, prog2(tr, fl=fl, reg=False))
    b0 = cost1(big(2)) - cost1(big(1)); a0 = cost1(big(1)) - b0; unit = cost1(big(h))
    assert unit == a0 + b0 * h
    n = (target - 2048 - a0 - b0 - w - 1) // unit
    if not 0 <= n <= 5: return None
    m = target - n * unit
    q0 = min(h, (m - 2048 - a0 - w - 1) // b0)
    rem = m - 2048 - a0 - b0 * q0
    q2 = (rem - 1) // w; k2 = rem - q2 * w
    if not (1 <= q0 <= h and 1 <= q2 <= h and 1 <= k2 <= w): return None
    rec = prog2(*([big(h)] * n), big(q0), lvl(w, q2), lvl(k2, 1), fl=fl, reg=False)
    assert pcost(c, rec) == target, (pcost(c, rec), target)
    return rec

def build_c3x(r, c, cc):
    """The programs priced at the cap's shares (`cc["heavy"]`); GLYPHS at their limits; a source window and a cell index
    set by a parameter, in `cc["v2"]` and as list programs. `cc["rec_bytes"]` is taken again at the end."""
    cc["heavy"] = []
    half, third = CAP // 2, CAP // 3
    plan = [((0, 0, 320, 480), half), ((320, 0, 320, 480), CAP - half), ((320, 0, 320, 480), CAP - half + 1),
            ((0, 0, 213, 480), third), ((213, 0, 214, 480), third), ((427, 0, 213, 480), CAP - 2 * third),
            ((427, 0, 213, 480), CAP - 2 * third + 1), ((0, 0, 640, 480), CAP), ((0, 0, 640, 480), CAP + 1)]
    for region, target in plan:
        own = r.random() < 0.6
        rec = tune_x(c, region, target, own, r.choice(cc["recs"]))
        if rec is None: rec = tune_x(c, region, target, True)
        if rec is not None: cc["heavy"].append((c.add(rec), rec))
    fnt = cc["font"]
    al224 = c.add(alphabet(list(range(32, 256))))     # every code an alphabet may hold
    big = c.add(cell_list(al224, r.randrange(0, 4), [cell(r.randrange(-10, 630), r.randrange(-10, 470), r.randrange(1, 20),
                r.randrange(1, 24), fnt, r.choice([0, 32, r.randrange(33, 256)]), r.choice([0, 32, r.randrange(33, 256)]),
                r.choice([0xFF, r.randrange(16)]), r.choice([15, 8, 0x2F, r.randrange(16)])) for _ in range(512)]))
    t1024 = c.add(cell_table([big] + [r.choice(cc["lists"] + [big]) for _ in range(1023)]))
    rv = r.choice([0, 0, 2])                          # reveal 2: in place, so OWN, first, over no backdrop (§7.2)
    rain = c.add(rain_rec(128, 32, r.choice([1, 2, 4, 5]), r.choice([2, 3, 6, 8]), fnt, r.choice([al224] + cc["alphas"]),
                          r.randrange(16), r.randrange(16), rv, r.randrange(16), r.randrange(8), r.randrange(1, 6)))
    win = prog2(track(rect(40, 300, 240, 40), r.randrange(16), d2(r.randrange(1, 9), cc["strip"], 50, 305, aux1=r.randrange(1, 40),
                                                                     pref0=pref(0, F_AUX0))), reg=False)      # rows by P0
    idx = prog2(track(rect(0, 0, 640, 480), r.randrange(16), gly(r.randrange(4, 9), CELLS, t1024, 0, pref0=pref(1, F_AUX0),
                                                                    seed=r.randrange(0x10000))), reg=False)   # index by P1
    lim = [prog2(track(rect(0, 0, 640, 480), r.randrange(16), gly(r.randrange(4, 9), CELLS, t1024, r.randrange(1024),
                                                                 seed=r.randrange(0x10000))), reg=False),
           prog2(track(rect(0, 0, 640, 480), 0xFF if rv == 2 else r.randrange(16), gly(r.randrange(1, 9), RAIN, rain, seed=r.randrange(0x10000))),
                 fl=OWN if rv == 2 or r.random() < 0.5 else 0, reg=False)]
    for rec in [win, idx] + lim:
        o4 = c.add(rec)
        cc["v2"].append((o4, rec))
        if rec in (win, idx): cc["lprogs"].append(o4)  # a SET's kind 2 or 3 parameter drives them on a list
    cc["rec_bytes"] = {o4: d for o4, d in c.entries}

# ---- --dw (with --c3; stage DW-3h, `C3-decisions.md` EB): the app switcher's shapes `--c3` never made. Only gen_c1's c3
# path with DW reaches it.
DW_ARGS = {1: (-2, -1, 0, 1), -1: (2, 1, 0, -1)}   # the wheel's kind-1 arguments (the DW spec §2.2; `vectors_v5_dw`)

def dw_set(entry, lst, stp, slot, period, p4, args):
    """A wheel scroll entry: devType any, event 4 (step +1) or 5 (step −1), every parameter kind 1 (§6.3, §7.8)."""
    return bind_set(entry, ANY, UP if stp > 0 else DOWN, lst, stp, slot, period, p4, [(K_ITEM, a) for a in args])

def build_dw(r, c, cc):
    """The wheel's records at its geometry at 480 (`make_vectors.WHEEL_GEO`): its rule, 2–5 item cells, an item table of
    1–10 of them, the drum's two ease tables and the down and up programs (`wheel_prog`: version-2, not OWN, seven
    per-lens tracks over a level-0 backdrop, each DRAW's source a kind-1 parameter) over 2..19 steps."""
    g, t = WHEEL_GEO, r.choice([19, 19, 15, 8, 3, 2])
    hC, hN, w = g["bandBot"] - g["bandTop"] - 2, g["hN"], g["panel"][2]
    rule4 = c.add(image2(w, 2, [r.randrange(16)] * (2 * w)))
    cells = [c.add(image2(w, hC + hN, wheel_cell(r.randrange(10), w, hC, hN))) for _ in range(r.randrange(2, 6))]
    cc["dw_items"] = [r.choice(cells) for _ in range(r.choice([1, 2, 3, 4, 4, 9, 10]))]
    cc["dw_itab"] = c.add(b"".join(u16(o) for o in cc["dw_items"]))
    e1, e2 = wheel_tables(t)
    tabs = ((c.add(easing(e1)), e1), (c.add(easing(e2)), e2))
    cc["dw_prog"] = {s_: c.add(wheel_prog(g, cells[0], rule4, s_, t, tabs)) for s_ in (1, -1)}
    cc["dw"] = True
    cc["rec_bytes"] = {o4: d for o4, d in c.entries}  # the wheel's records too, for the cache writes over what instances read

def dw_table(r, cc, table):
    """The start's table under --dw: list 2 a ring over the wheel's items with entries 6 and 7 — behind Main's entries 0
    and 1 (closed: the lowest-numbered match fires, §6.2 step 3), or the wheel open (Main's entries 0–2 not bound, entry 0
    the report-only tap on list 2, as the open's batch leaves them)."""
    n = len(cc["dw_items"])
    wheel = [msg(bind_ring(2, cc["dw_itab"], n, r.randrange(n), 0, r.randrange(256), 1)),
             msg(dw_set(6, 2, 1, 0, 16, cc["dw_prog"][1], DW_ARGS[1])), msg(dw_set(7, 2, -1, 0, 16, cc["dw_prog"][-1], DW_ARGS[-1]))]
    if r.random() < 0.5: return table[:2] + wheel + [msg(bind_set(0, RING, TAP, 2, 0, 0, 16, NONE))]
    return table + wheel

def rnd_dw(r, cc):
    """A wheel message: a SET of a wheel program (entry 6 down on event 4, entry 7 up on event 5, mostly on list 2 with the
    phone's kind-1 arguments), the report-only tap SET for list 2 or back for list 0 or 1 (one entry held by two lists in
    turn), LIST-RING of list 2 over the wheel's item table with a new mark, a CLEAR of the cover's entries or of 6 and 7,
    the item table rewritten in place (mode 19, the items in another order), or the COMMIT of a wheel program with item
    parameters (S near the last fire RIGHT counted, the cursor in range or one past it)."""
    k, items = r.random(), cc["dw_items"]
    if k < 0.3:
        stp = r.choice([1, -1])
        e = (6 if stp > 0 else 7) if r.random() < 0.8 else r.randrange(8)
        args = DW_ARGS[stp] if r.random() < 0.8 else [r.choice([-3, -2, -1, 0, 1, 2, 3, 9, -10]) for _ in range(4)]
        return dw_set(e, r.choice([2, 2, 2, 0, 1]), stp, r.choice([0, 0, 0, 1]), r.choice([16, 16, 34]),
                      cc["dw_prog"][stp if r.random() < 0.9 else -stp], args)
    if k < 0.5: return bind_set(r.choice([0, 0, 2]), RING, TAP, r.choice([2, 2, 0, 1]), 0, 0, 16, NONE)
    if k < 0.7:
        n = len(items)
        return bind_ring(2 if r.random() < 0.85 else r.choice([0, 1]), cc["dw_itab"], n if r.random() < 0.85 else r.choice([1, 3, 4, 9, 10]),
                         r.choice([0, 0, 1, -1, 4, -5, n]), 0, r.randrange(256), 1)
    if k < 0.8: return bind_clear(r.choice([0, 1, 2, 6, 7]))
    if k < 0.9:
        moved = items[:]
        r.shuffle(moved)
        return cache_write2((cc["dw_itab"], b"".join(u16(o) for o in moved)))
    S = (cc["seq"] + r.choice([-1, 0, 0, 1])) & 0xFFFF
    return commit(0, S, 2, r.randrange(len(items) + 1), cc["dw_prog"][r.choice([1, -1])], [r.choice(items) for _ in range(4)])

# ---- --c4 (with --c3; stage FZ): ROWS (`FIRMWARE.md` §8.4, §8.5), PULSE (§8.6). Only gen_c1's c3 path with C4 reaches it.
def build_c4(r, c, cc, seed):
    """C4's records beside C3's: two fonts (glyphs at most 12 rows high), three PIECE records, ten row records and the row
    tables over them (n 1, 3, 8 and 40, plain and RING, all but one with an alphabet); `cc["rows"]` the programs with text
    rows and the P each is drawn for (`rnd_rprog`, one of each form), `cc["rlist"]` the list programs (`rnd_rlist`),
    `cc["rbad"]` the cap's pair in every other file and five of `BAD_ROWS`, in turn by the file's seed."""
    cc["c4"] = True
    gs = [c.add(glyph(w, h, rnd_levels(r, w * h))) for w, h in ((4, 8), (8, 11), (6, 10))]
    cc["fonts"] = (cc["font"], c.add(font224([gs[k % 3] for k in range(224)])))
    cc["pics"] = [(c.add(image2(w, h, rnd_levels(r, w * h))), h) for w, h in [(r.randrange(2, 24), r.randrange(2, 13)) for _ in range(3)]]
    rr = [c.add(rnd_row(r, cc)) for _ in range(10)]
    cc["rtabs"] = []                                  # (off4, n, RING, whether it names an alphabet)
    for n, ring, al in ((1, r.random() < 0.5, True), (3, False, True), (3, True, True), (8, True, True), (8, False, True),
                        (40, True, True), (40, False, True), (8, r.random() < 0.5, False)):
        cc["rtabs"].append((c.add(tab_([r.choice(rr) for _ in range(n)], pitch=r.choice([14, 16, 16, 18, r.randrange(-20, 30)]),
                                       alpha=r.choice(cc["alphas"]) if al else NONE, ring=ring)), n, ring, al))
    cc["rrec"] = rr + [t[0] for t in cc["rtabs"]] + [cc["fonts"][1], gs[0], cc["pics"][0][0]]        # what a cache write over rows meets
    cc["rows"] = []
    for kind in ("one", "one", "mix", "pair", "box", "lens", "par", "own", "own", "own"):
        rec, P = rnd_rprog(r, cc, kind)
        cc["rows"].append((c.add(rec), rec, P))
    cc["rlist"] = [rnd_rlist(r, c, cc, k) for k in ("pan", "body", "body")] + [
        phone_list(r, c, cc, f) for f in ("scramble", ("depth", "fall", "depth", "slide", "none")[seed % 5])]
    cc["lprogs"] += [p[0] for p in cc["rlist"]]       # the older draws' SETs and COMMITs name them too, with any parameters
    cc["rbad"] = rows_cap(r, c, cc) if seed % 2 else []
    for i in range(5):
        name = list(BAD_ROWS)[(5 * seed + i) % len(BAD_ROWS)]
        rec, P, how = (BAD_ROWS[name](r, c, cc) + ((0, 0, 0, 0), "play"))[:3]
        cc["rbad"].append((c.add(rec), P, how, name))
    assert len(c.buf) <= 0x8000                       # below `rnd_c1`'s large mode-25 write
    cc["rec_bytes"], cc["buf"] = {o4: d for o4, d in c.entries}, bytes(c.buf)

def rnd_codes(r, n):
    """n codes of a RUN with their advances: mostly letters a little apart, code 32 and 0, kerned, far and s8's ends now and then."""
    return [(r.choice([32, 32, 0, 255, r.randrange(128, 256)]) if r.random() < 0.15 else r.randrange(33, 127),
             r.choice([-3, -1, 0, 20, 127, -128]) if r.random() < 0.12 else r.randrange(4, 11)) for _ in range(n)]

def rnd_row(r, cc):
    """A row record whose ink stays in its band with any alphabet: RUNs in either font, a PIECE, a FILL, in any order."""
    top, h = r.choice([(0, 14), (0, 14), (-2, 16), (0, 12), (3, 13), (-20, 40)])
    run = lambda: run_(r.choice(cc["fonts"]), r.randrange(-6, 30), top + r.randrange(0, h - 11), rnd_codes(r, r.randrange(1, 15)), L=r.choice([15, 15, r.randrange(16)]))
    its = [run()] if r.random() < 0.9 else []
    if r.random() < 0.3: its.append(run())
    if r.random() < 0.5:
        p4, ph = r.choice(cc["pics"])
        its.append(piece_(p4, r.randrange(-10, 120), top + r.randrange(0, h - ph + 1), L=r.choice([15, r.randrange(16)])))
    if r.random() < 0.4:
        fh = r.randrange(1, h + 1)
        its.append(fill_(r.randrange(-10, 60), top + r.randrange(0, h - fh + 1), r.choice([1, 200, 700, r.randrange(1, 90)]), fh, L=r.randrange(16)))
    r.shuffle(its)
    return rec_(top, h, *its)

def rnd_rseg(r, cc, area, n=None, role=0, N=0, tab=None, m=None, box=0, shift=None, **kw):
    """One ROWS segment over `area`, every field in its range; `shift` (the right rect's) gives it its R side."""
    l, t, w, h = area
    n = n or r.randrange(2, 9)
    tab = tab or r.choice([x for x in cc["rtabs"] if x[3] or not N])
    m = m or r.choice([1, 2, 3, 4, 5, r.randrange(6, 32), r.randrange(6, 32), 32])
    d = dict(first=r.randrange(-tab[1] - 2, 2 * tab[1] + 2) if tab[2] else r.randrange(-min(m, 4) + 1, tab[1]),
             x=l + r.randrange(-30, 31), y=t + r.randrange(-40, 21), dx=r.choice([0, 0, r.randrange(-60, 61)]),
             dy=r.choice([0, r.randrange(-90, 91), r.randrange(-90, 91)]), lvl=r.choice([(15, 15), (r.randrange(16), r.randrange(16))]),
             seed=r.randrange(0x10000) if role else 0, opt=r.choice([0, 0x80]) if role else 0, ease=r.choice([0, 1]))
    if shift is not None: d.update(xR=d["x"] + shift + r.choice([0, 1, -2]), dxR=d["dx"] + r.choice([0, 3, -5]))
    d.update(kw)
    d["opt"] |= box
    return rws(n, tab[0], m, role=role, noise=N, **d)

def rnd_role(r, n):
    """A role and its N for a segment of n steps (n − N ≥ 1)."""
    role = r.choice([0, 0, 1, 2])
    return dict(role=role, N=min(n - 1, r.choice([0, 1, 2, 3, r.randrange(n)])) if role else 0)

def rnd_rprog(r, cc, kind):
    """A version-2 program with text rows and the P it is drawn for (None: none). `one`: one or two ROWS segments, or ROWS
    and a WAIT, over a level; `mix`: ROWS beside any other verb in one track; `pair` and `box`: the arriving and the leaving
    track over one area on one schedule (§8.5), first rows up to 5 apart; `lens`: a per-lens track; `par`: the first row
    and m with the role from parameters; `own`: OWN (a third with LAND) over `new`, beside a moving in-place track, or over
    a still one (RAIN, the rows painting its whole area at every step: §7.2's fold condition)."""
    area = rnd_area2(r)
    n = r.randrange(2, 9)
    box = lambda kw: dict(box=8 if kw["role"] == 1 and r.random() < 0.5 else 0, **kw)
    seg_ = lambda a=area, **kw: rnd_rseg(r, cc, a, n=n, **{**box(rnd_role(r, n)), **kw})
    lv = r.randrange(16)
    if kind == "one": return prog2(track(rect(*area), lv, seg_(), *r.choice([(), (w2(2),), (seg_(),)])), reg=False), None
    if kind == "mix": return prog2(track(rect(*area), lv, *r.choice([(seg_(), rnd_seg2(r, cc, False, area)), (rnd_seg2(r, cc, False, area), seg_())])), reg=False), None
    if kind == "lens":
        lR = min(640 - area[2], max(0, area[0] + r.randrange(-24, 25)))
        return prog2(track((rect(*area), rect(lR, *area[1:])), lv, seg_(shift=lR - area[0])), reg=False), None
    if kind == "par":
        P, role = [r.randrange(-3, 12), 0, 0, 0], r.randrange(3)
        P[r.randrange(1, 4)] = v = r.randrange(1, 33) | role << 8
        tab = r.choice(cc["rtabs"][:-1])
        return prog2(track(rect(*area), lv, seg_(tab=tab, role=0, N=0, box=0, m=1, pref0=pref(0, F_AUX0), pref1=pref(P.index(v, 1), F_AUX1))), reg=False), P
    if kind in ("pair", "box"):
        tab, N = r.choice(cc["rtabs"][:-1]), min(n - 1, r.choice([0, 1, 2, 3]))
        a = r.randrange(tab[1])
        kw = dict(tab=tab, N=N, m=r.choice([1, 2, 3, 4, 5, r.randrange(6, 33)]), x=area[0] + 2, y=area[1] + 1, seed=r.randrange(0x10000),
                  opt=r.choice([0, 0, 0x80]), ease=r.choice([0, 1]), dy=r.choice([0, 0, -16, 80]), dx=0, lvl=(15, 15))
        tr = [track(rect(*area), 0, seg_(role=2, first=a, **{**kw, "box": 0})),
              track(rect(*area), 0xFF, seg_(role=1, first=a + r.choice([1, -1, 5, -5]), **{**kw, "box": 8 if kind == "box" else 0}))]
        return prog2(*tr, fl=r.choice([0, 0, OWN]), reg=False), None
    fl, (l, t, w, h) = OWN | (LAND if r.random() < 0.35 else 0), area
    k = r.random()
    if k < 0.4: return prog2(track(rect(*area), r.choice([BD_NEW, lv]), seg_()), *([track(rect(*area), 0xFF, seg_())] if r.random() < 0.3 else []), fl=fl, reg=False), None
    other = rnd_area2(r, area)
    if k < 0.7 and other is not None:
        ip = (sh(n, w=(w, r.randrange(w)), an=anc(0, r.randrange(3)), vacate=r.randrange(16)) if r.random() < 0.5 else
              pc(n, K_OLD, grid=(1, 1), model=UNIFORM, dx=r.randrange(1, 60), vacate=r.randrange(16)))
        return prog2(track(rect(*area), 0xFF, ip), track(rect(*other), r.choice([BD_NEW, lv]), seg_(other)), fl=fl, reg=False), None
    ip = gly(n, RAIN, cc["rains"][r.choice([1, 2])], seed=r.randrange(0x10000), lvl=(r.randrange(16), 15))
    return prog2(track(rect(*area), 0xFF, ip), track(rect(*area), r.choice([BD_NEW, lv]), seg_()), fl=fl, reg=False), None

def rnd_rlist(r, c, cc, kind):
    """A list program over a table of 8 or 40 rows → (off4, n, RING, the kind-3 args of a step st): `pan`, §8.9's three
    tracks (the rows above, the band's leaving and arriving rows, the rows below; the band's pair on one schedule); `body`,
    the body's pan: one track of m 5..32 rows moving by `by` rows over the level its page has."""
    tab = r.choice([x for x in cc["rtabs"][:-1] if x[1] >= 8])
    n, pitch = r.randrange(2, 7), 16
    if kind == "body":
        m, by = r.choice([5, 12, 22, r.randrange(6, 33), 32]), r.choice([5, 5, -5, 1])
        rec = prog2(track(rect(20, 40, 600, r.choice([200, 352])), r.choice([0, 0, 3]),
                          rws(n, tab[0], m, x=24, y=42 - (by * pitch if by < 0 else 0), dy=-by * pitch, ease=1, pref0=pref(0, F_AUX0))), reg=False)
        return c.add(rec), tab[1], tab[2], lambda st: [(K_CUR, min(0, st))] + [(r.choice([0, 2]), 0)] * 3
    N, ox, s_, k = min(n - 1, 2), r.choice([0, 8]), r.randrange(0x10000), r.randrange(1, 4)
    A, B, C = rect(20, 40, 300, 16 * k + 2), rect(20, 60 + 16 * k, 300, 18), rect(20, 80 + 16 * k, 300, 50)
    rec = prog2(track(A, 1, rws(n, tab[0], k + 1, x=24, y=42, dy=-16, pref0=pref(0, F_AUX0))),
                track(B, 0, rws(n, tab[0], 1, role=2, noise=N, x=24, y=61 + 16 * k, seed=s_, pref0=pref(2, F_AUX0))),
                track(B, 0xFF, rws(n, tab[0], 1, role=1, noise=N, x=24, y=61 + 16 * k, seed=s_, opt=ox, pref0=pref(1, F_AUX0))),
                track(C, 1, rws(n, tab[0], 4, x=24, y=82 + 16 * k, dy=-16, pref0=pref(3, F_AUX0))), reg=False)
    return c.add(rec), tab[1], tab[2], lambda st: [(K_CUR, -k - 1), (K_CUR, 0), (K_CUR, st), (K_CUR, 1 + st)]

def phone_list(r, c, cc, form):
    """A bound list in the phone's own form (`ScrollEffects.rowsPan` at ce4368a3, its structure; the numbers are drawn): every
    track per lens, the rows at one depth and the band at another, first rows from kind-3 parameters, a row table and a band
    table of one length. `scramble`: up to three pairs (the rows above, the rows below, the band), the arriving rows over
    level 0 and the leaving ones over none, with or without `box`, N = max(1, n // 3), a seed a pair. The others: the rows
    above and below moving one pitch, and the band — `depth` two ROWS segments (dx and dxR opposed, a level fade), `fall` and
    `slide` a leaving and an entering track, `none` one step. Fall's ease is a table, Depth's and Slide's may be one
    → what `rnd_rlist` gives."""
    count, ring, pitch = r.choice([8, 12, 40]), r.random() < 0.5, r.choice([14, 16, r.randrange(12, 30)])
    tabs = [c.add(tab_([r.choice(cc["rrec"][:10]) for _ in range(count)], pitch=pitch, alpha=r.choice(cc["alphas"]), ring=ring)) for _ in range(2)]
    n = r.choice([r.randrange(2, 9), 9, 10, 11, r.randrange(12, 21)]) if form == "scramble" else 1 if form == "none" else r.randrange(2, 13)
    kA, kB = r.randrange(0, 6), r.randrange(0, 6)
    if r.random() < 0.6: kA, kB = max(1, kA), max(1, kB)
    up, bh, w = r.choice([1, -1]), r.randrange(14, 40), r.randrange(60, 560)
    dL, dB = r.randrange(-12, 13), r.randrange(-12, 13)
    cx, y = r.randrange(12, 640 - 24 - w + 1), kA * pitch + r.randrange(0, 480 - (kA + kB) * pitch - bh + 1)
    two = lambda xL, xR, t, w_, h: (rect(xL, t, w_, h), rect(xR, t, w_, h))
    above, below = two(cx - dL, cx + dL, y - kA * pitch, w, kA * pitch), two(cx - dL, cx + dL, y + bh, w, kB * pitch)
    band = two(cx - max(dL, dB), cx + min(dL, dB), y, w + abs(dL - dB), bh)
    at = lambda d, t, i, **kw: dict(x=cx - d, xR=cx + d, y=t, pref0=pref(i, F_AUX0), **kw)
    tr = []
    if form == "scramble":
        N, tag, ease, seed = max(1, n // 3), r.choice([0, 0, 0x80]), r.choice([0, 0, 1]), r.randrange(0x10000)
        def pair(a, tab, m, d, t, new, old):
            kw = dict(noise=N, seed=seed + len(tr) // 2 & 0xFFFF, ease=ease)
            tr.extend([track(a, 0, rws(n, tab, m, role=2, opt=tag, **at(d, t, new), **kw)),
                       track(a, 0xFF, rws(n, tab, m, role=1, opt=tag | box, **at(d, t, old), **kw))])
        box = r.choice([8, 8, 0])
        if kA: pair(above, tabs[0], kA, dL, y - kA * pitch, 1, 0)
        if kB: pair(below, tabs[0], kB + 1, dL, y + bh - pitch, 3, 2)
        pair(band, tabs[1], 1, dB, y, 3, 2)
        return c.add(prog2(*tr, reg=False)), count, ring, lambda st: [(K_CUR, -kA), (K_CUR, st - kA), (K_CUR, 0), (K_CUR, st)]
    by_table = form == "fall" or form != "none" and r.random() < 0.5
    lo, hi = (0, 4097) if form == "depth" else (-600, 5000)                       # a level fade stays inside 0..15
    def ez(k): return dict(ease=TABLE, table=c.add(easing([r.randrange(lo, hi) for _ in range(k - 1)] + [4096]))) if by_table else dict(ease=0 if form == "none" else 1)
    e = ez(n)
    if kA: tr.append(track(above, 0, rws(n, tabs[0], kA + 1, dy=-up * pitch, **at(dL, y - (kA + (up < 0)) * pitch, 0), **e)))
    if kB: tr.append(track(below, 0, rws(n, tabs[0], kB + 1 + (up > 0), dy=-up * pitch, **at(dL, y + bh - pitch, 2), **e)))
    if form == "depth":
        k, far, sh_ = r.randrange(1, n), r.choice([8, r.randrange(16)]), dL - dB
        tr.append(track(band, 0, rws(k, tabs[1], 1, dx=-sh_, dxR=sh_, lvl=(15, far), **at(dB, y, 2), **ez(k)),
                        rws(n - k, tabs[1], 1, dx=sh_, dxR=-sh_, lvl=(far, 15), **at(dL, y, 3), **ez(n - k))))
    elif form == "none": tr.append(track(band, 0, rws(1, tabs[1], 1, **at(dB, y, 3))))
    else: tr += [track(band, 0, rws(n, tabs[1], 1, dy=-up * bh, **at(dB, y, 2), **e)), track(band, 0xFF, rws(n, tabs[1], 1, dy=-up * bh, **at(dB, y + up * bh, 3), **e))]
    return c.add(prog2(*tr, reg=False)), count, ring, lambda st: [(K_CUR, -kA - (st < 0)), (0, 0), (K_CUR, 0), (K_CUR, st)]

def rows_cap(r, c, cc):
    """§8.5's term at the cap (§7.12): two programs of m 17 or 32 rows over the panel, the last row's FILLs bringing the
    first to exactly 8,000,000 (taken where nothing else draws) and the second one pixel over it (12)."""
    m, n = r.choice([17, 32]), r.randrange(1, 5)
    codes = [(r.randrange(33, 127), 8) for _ in range(255)]
    def build(cc_, q, fills):
        row = run_(cc["font"], 0, 0, codes[:q])
        G = cc_.add(rec_(0, 16, row))
        last = cc_.add(rec_(0, 255, row, *[fill_(0, 0, w_, h_) for w_, h_ in fills]))
        return cc_.add(prog2(track(rect(0, 0, 640, 480), 0, rws(n, cc_.add(tab_([G] * (m - 1) + [last])), m, y=0)), reg=False))
    price = lambda q, fills: (lambda x: cost(x.buf, build(x, q, fills)))(deepcopy(c))
    q = min(255, int(CAP * 0.97 // (price(40, []) / 40)))
    while True:                                       # fillers() has no form for some sums: a glyph less changes the sum
        base = price(q, [])
        try: fl = fillers(CAP - base)
        except ValueError: q -= 1; continue
        break
    at, over = build(c, q, fl), build(c, q, fl[:-1] + [(fl[-1][0] + 1, 1)])
    assert cost(c.buf, at) == CAP and cost(c.buf, over) == CAP + 1
    return [(at, (0, 0, 0, 0), "play", "at the cap"), (over, (0, 0, 0, 0), "play", "one over the cap")]

# One malformed or out-of-range field each (§8.4, §8.5): name → f(r, c, cc) → (record[, P[, how it is named: play · set ·
# retarget]]). 5 unless the name says another code.
def _b(*segs, area=(20, 20, 300, 60), bd=1, **kw): return prog2(track(rect(*area), bd, *segs), reg=False, **kw)
def _good(r, c, cc): return c.add(rec_(0, 14, run_(cc["font"], 2, 0, rnd_codes(r, 4)), fill_(60, 2, 8, 8)))
def _tab(f, **kw):                                    # a program of role 0 (or kw's) over the table f makes of a sound record's off4
    return lambda r, c, cc: (_b(rws(4, c.add(f(r, c, cc, _good(r, c, cc))), 1, x=24, y=22, **kw)),)
def _rec(f, **kw): return _tab(lambda r, c, cc, g: tab_([c.add(f(r, c, cc))], alpha=cc["alphas"][0]), **kw)
def _seg(m=1, n=4, **kw):                             # a program of one segment over a sound table; a callable is drawn
    return lambda r, c, cc: (_b(rws(n, cc["rtabs"][4][0], m, x=24, y=22, **{k: v(r) if callable(v) else v for k, v in kw.items()})),)
def _one(r, cc, **kw): return run_(cc["font"], 2, 0, [(65, 6), (66, 6)], **kw)
def _cut(d): return lambda r, c, cc: rec_(0, 14, _one(r, cc), ln=len(rec_(0, 14, _one(r, cc))) + d, tail=bytes([3, 15]) if d > 0 else b"")
PAST4 = 0xFFFE                                        # off4 of the last 8 B of the largest cache: zeros, or past a smaller one
BAD_ROWS = {
    "table n 0": _tab(lambda r, c, cc, g: tab_([g], n=0)),
    "table n 1025": _tab(lambda r, c, cc, g: tab_([g], n=1025)),
    "table flags bits 1-7": _tab(lambda r, c, cc, g: tab_([g], fl=2 << r.randrange(7))),
    "table reserved byte": _tab(lambda r, c, cc, g: tab_([g], res=r.randrange(1, 256))),
    "table past the cache": lambda r, c, cc: (_b(rws(4, 0xFFFF, 1, x=24, y=22)),),
    "table entry past the cache": _tab(lambda r, c, cc, g: tab_([PAST4])),
    "alphabet none, N 1": _tab(lambda r, c, cc, g: tab_([g]), role=1, noise=1),
    "alphabet past the cache": _tab(lambda r, c, cc, g: tab_([g], alpha=PAST4), role=2, noise=1),
    "alphabet n 0": _tab(lambda r, c, cc, g: tab_([g], alpha=c.add(alphabet([65], n=0))), role=1, noise=1),
    "alphabet n 225": _tab(lambda r, c, cc, g: tab_([g], alpha=c.add(alphabet([65] * 225))), role=1, noise=2),
    "alphabet code 31": _tab(lambda r, c, cc, g: tab_([g], alpha=c.add(alphabet([65, 31]))), role=2, noise=2),
    "record len cut": _rec(_cut(-2)), "record len long": _rec(_cut(2)), "record len 3": _rec(lambda r, c, cc: rec_(0, 14, ln=3)),
    "item type 0 or 4": _rec(lambda r, c, cc: rec_(0, 14, bytes([r.choice([0, 4, 255]), 15]) + bytes(8))),
    "RUN n 0": _rec(lambda r, c, cc: rec_(0, 14, run_(cc["font"], 2, 0, []))),
    "RUN n past len": _rec(lambda r, c, cc: rec_(0, 14, _one(r, cc, n=9))),
    "RUN reserved byte": _rec(lambda r, c, cc: rec_(0, 14, _one(r, cc, res=1))),
    "RUN code 1-31": _rec(lambda r, c, cc: rec_(0, 14, run_(cc["font"], 2, 0, [(65, 6), (r.choice([1, 5, 31]), 6)]))),
    "RUN opt bits 4-7": _rec(lambda r, c, cc: rec_(0, 14, _one(r, cc, L=15 | 16 << r.randrange(4)))),
    "RUN font past the cache": _rec(lambda r, c, cc: rec_(0, 14, run_(0xFF90, 2, 0, [(65, 6)]))),
    "PIECE opt bits 4-7": _rec(lambda r, c, cc: rec_(0, 14, piece_(cc["pics"][0][0], 2, 0, L=15 | 16 << r.randrange(4)))),
    "PIECE does not decode": _rec(lambda r, c, cc: rec_(0, 14, piece_(c.add(u16(2) + u16(2) + bytes([0x59])), 2, 1))),
    "PIECE past the cache": _rec(lambda r, c, cc: rec_(0, 14, piece_(PAST4, 2, 1))),
    "FILL opt bits 4-7": _rec(lambda r, c, cc: rec_(0, 14, fill_(2, 2, 4, 4, L=15 | 16 << r.randrange(4)))),
    "FILL w 0": _rec(lambda r, c, cc: rec_(0, 14, fill_(2, 2, 0, 4))), "FILL h 0": _rec(lambda r, c, cc: rec_(0, 14, fill_(2, 2, 4, 0))),
    "FILL reserved byte": _rec(lambda r, c, cc: rec_(0, 14, fill_(2, 2, 4, 4, res=1))),
    "ink: a RUN below its band": _rec(lambda r, c, cc: rec_(0, 14, run_(cc["font"], 2, 6, [(64, 6), (65, 6)]))),
    "ink: a PIECE above its band": _rec(lambda r, c, cc: rec_(0, 14, piece_(cc["pics"][0][0], 2, -1))),
    "ink: a FILL past its band": _rec(lambda r, c, cc: rec_(0, 14, fill_(2, 0, 4, 15))),
    "ink: the alphabet's glyph": lambda r, c, cc: (_b(rws(4, tight(c, cc), 1, role=r.choice([1, 2]), noise=1, x=24, y=22)),),
    "taken: that text alone, role 0": lambda r, c, cc: (_b(rws(4, tight(c, cc), 1, x=24, y=22)),),
    "taken: that text alone, N 0": lambda r, c, cc: (_b(rws(4, tight(c, cc), 1, role=r.choice([1, 2]), x=24, y=22)),),
    "m 0": _seg(m=0), "m 33": _seg(m=33), "m 63": _seg(m=63),
    "role 3": _seg(role=3), "h1 with role 0": _seg(noise=lambda r: r.choice([1, 0x100])),
    "h1 bits 8-15": _seg(role=1, noise=lambda r: 1 | 0x100 << r.randrange(8)),
    "aux1 bits 6-7, 10-15": _seg(aux1=lambda r: 1 | 1 << r.choice([6, 7, 10, 11, 12, 13, 14, 15])),
    "w0": _seg(w0=1), "w1": _seg(w1=1), "the anchor": _seg(anchor=lambda r: r.choice([1, 4])),
    "opt bits 0-2, 4-6": _seg(opt=lambda r: 1 << r.choice([0, 1, 2, 4, 5, 6])),
    "box with role 0": _seg(opt=8), "box with role 2": _seg(role=2, opt=8),
    "taken: xR on one rect": _seg(xR=3),
    "n - N 0 (12)": _seg(role=1, noise=4), "n - N below 0 (12)": _seg(role=2, noise=lambda r: r.choice([5, 255])),
    "lvl0 16 (12)": _seg(lvl=(16, 15)),
    "backdrop none alone (2)": lambda r, c, cc: (_b(rws(4, cc["rtabs"][4][0], 2, x=24, y=22), bd=0xFF),),
    "an area past the panel (2)": lambda r, c, cc: (_b(rws(4, cc["rtabs"][4][0], 2, x=24, y=22), area=(400, 20, 300, 60)),),
    "role 3 at a SET": lambda r, c, cc: (_b(rws(4, cc["rtabs"][4][0], 1, role=3, x=24, y=22)), (0, 0, 0, 0), "set"),
    "m from a parameter at a SET": lambda r, c, cc: (_b(rws(4, cc["rtabs"][4][0], 1, x=24, y=22, pref0=pref(0, F_AUX1))), (1, 0, 0, 0), "set"),
    "taken: m from a parameter at a PLAY": lambda r, c, cc: (_b(rws(4, cc["rtabs"][4][0], 1, x=24, y=22, pref0=pref(0, F_AUX1))), (1, 0, 0, 0)),
    "OWN at a SET": lambda r, c, cc: (_b(rws(4, cc["rtabs"][4][0], 1, x=24, y=22), fl=OWN), (0, 0, 0, 0), "set"),
    "a RETARGET of its instance (12)": lambda r, c, cc: (_b(rws(8, cc["rtabs"][4][0], 1, x=24, y=22)), (0, 0, 0, 0), "retarget"),
}
def tight(c, cc):
    """A table of one row whose band is its text's 9 rows alone, with an alphabet that names a higher glyph."""
    return c.add(tab_([c.add(rec_(0, 9, run_(cc["font"], 2, 0, [(64, 6), (68, 6)])))], alpha=c.add(alphabet([64, 65]))))

def bad_msg(r, b):
    """The message that names one of cc["rbad"]: a PLAY, or a SET of entry 5 (list 3, slot 3)."""
    p4, P, how, _ = b
    if how == "set": return bind_set(5, ANY, UP, 3, 1, 3, 34, p4)
    return play(3, 34, p4, r.randrange(0x10000), 0, P)

def rbind(r, cc, rl, st):
    """A row list on list 0: LIST or LIST-RING as its table is, the cursor anywhere in it, and entries 0 and 1 (the events 4
    and 5, so that they match first) with the steps st and −st and their kind-3 parameters."""
    p4, n, ring, args = rl
    per, sft = r.choice([16, 34]), r.choice([0, n // 2, n // 2, n - 1])
    return [bind_ring(0, NONE, n, sft, 16, 1, 1) if ring else bind_list(0, NONE, n, sft, 16, 1),
            bind_set(0, ANY, UP, 0, st, 0, per, p4, args(st)), bind_set(1, ANY, DOWN, 0, -st, 0, per, p4, args(-st))]

def c4_table(r, cc, table):
    """The start's table under --c4: seven files in ten have a row list on list 0 (`rbind`) in place of C3's."""
    if r.random() < 0.3: return table
    return table[1:2] + [msg(m) for m in rbind(r, cc, r.choice(cc["rlist"]), r.choice([1, 5, 5, 5, 3, 7]))] + table[4:]

def c4_doors(r, cc, steps, now, seed):
    """Before the first keyframe, in one file of eight, a PULSE (the shadow stands with the lease). After the start, a step each: every program of
    cc["rbad"] named once (a RETARGET after its PLAY); one program with rows, in turn by the file's seed, with a wake a
    step to its end; three row lists fired and played through (`c4_fires`); under --corrupt three rounds of changed row
    records and three changed PULSEs; two of `PULSE_LIMITS`, in turn (`limit_steps`); in one file of four a PULSE inside a
    self-test step (8)."""
    if seed % 8 == 3: steps.insert(1, step({"tick": 1000}, msg(pulse(*rnd_sched(r)))))
    for b in cc["rbad"]:
        now += r.randrange(1, 60)
        ops = [{"tick": now}, msg(bad_msg(r, b))]
        if b[2] == "retarget": ops += [{"tick": now + 1}, msg(retarget(3))]; now += 1
        if b[3] == "at the cap": ops += [{"tick": now + 34}, wake()]; now += 34
        steps.append(step(*ops))
    p4, rec, P0 = cc["rows"][seed % len(cc["rows"])]
    _, _, _, tracks = parse_prog(rec, 0)
    now += 200
    steps.append(step({"tick": now}, msg(play(1, 34, p4, seed, cc["cap"], P0 or (0, 0, 0, 0)))))
    for _ in range(max(sum(s["steps"] for s in ss) for _, _, ss in tracks)):
        now += 34
        steps.append(step({"tick": now}, wake()))
    todo = [x for rl in (cc["rlist"][3], cc["rlist"][4], cc["rlist"][seed % 3]) for x in c4_fires(r, cc, rl)]
    if CORRUPT:
        for how in ("play", "list", "either"): todo += changed_rows(r, cc, how)
        for k in range(3):
            m = bytearray(pulse(*rnd_sched(r)))
            i, b = r.randrange(2, 16), r.randrange(8)
            if k == 0: o = changed(m[:i], f"PULSE cut to {i} of 16 B")
            elif k == 1: o = changed(m + bytes([r.randrange(256)]), "PULSE 1 B long")
            else: m[i] ^= 1 << b; o = changed(m, f"PULSE bit {b} of byte {i} flipped")
            todo += [(20, [o]), (64, [wake()])]
    for i in (0, 1): todo += limit_steps(r, cc, PULSE_LIMITS[(2 * seed + i) % len(PULSE_LIMITS)])
    for d, ops in todo:
        now += d
        steps.append(step({"tick": now}, *ops))
        if any("lease" in o for o in ops): cc["acq"] = now
    if r.random() < 0.25:
        steps.append(step({"tick": now}, msg(bytes([16, 0])), msg(bytes([16, 1]) + pulse(*rnd_sched(r))), msg(bytes([16, 2]))))
    return now

def c4_fires(r, cc, rl, fires=(UP, DOWN), st=None):
    """A row list bound on entries 0 and 1 with its cursor in the middle, each entry fired and played through (a wake at every
    step's due tick up to T), then a COMMIT of the last fire — after its end, or with half of its steps due
    → [(ticks to pass, ops)]."""
    p4, count, ring, args = rl
    mid, st = count // 2, st or r.choice([1, -1, 1, 5] if count > 11 else [1, -1, 3, -3])
    lst, *sets = rbind(r, cc, rl, st)
    per, T = sets[0][8], max(sum(s["steps"] for s in ss) for _, _, ss in parse_prog(cc["rec_bytes"][p4], 0)[3])
    out = [(r.randrange(1, 60), [msg(lst), msg(discard(0xFF, cc["seq"] + 1 & 0xFFFF, 0, mid)), *[msg(m) for m in sets]])]
    for ev in fires:
        cc["seq"] += 1                                # RIGHT's S, as `gen_c1` counts it
        out += [(r.randrange(1, 60), [{"input": [RING, ev, r.randrange(200)]}]), (0, [wake()])] + [(per, [wake()])] * (T - 1)
    before, a = (mid + st * (len(fires) - 1), args(-st if fires[-1] == DOWN else st))
    if ring: before %= count
    done = (before + (-st if fires[-1] == DOWN else st)) % count
    cm = (0, [msg(commit(0, cc["seq"] & 0xFFFF, 0, done, p4, [before + v if k == K_CUR else 0 if k else v for k, v in a]))])
    out.insert(len(out) if r.random() < 0.5 else len(out) - T // 2, cm)
    return out + [(per, [wake()])]

def rows_read(buf, size, o4, P):
    """What the ROWS segments of the program at o4 read under P, from the sound cache `buf` (size: its entries' lengths by
    off4) → {(what, first byte, end)}: of §8.5's read range, the header, the entries and the records that are followed."""
    out, rd = set(), lambda p: buf[p] | buf[p + 1] << 8
    for s in (subst(s, P) for _, _, ss in parse_prog(buf, o4 * 4)[3] for s in ss):
        if s["verb"] != 6 or s["kind"] != 2: continue
        t, first = s["src"] * 4, s["aux0"] - 65536 if s["aux0"] > 32767 else s["aux0"]
        n, al = rd(t), None
        out.add(("table", t, t + 8))
        if s["aux1"] >> 8 & 3 and s["h1"] & 255: a = rd(t + 4) * 4; al = buf[a + 1:a + 1 + buf[a]]; out.add(("alphabet", a, a + 1 + buf[a]))
        for i in range(first, first + (s["aux1"] & 63)):
            if buf[t + 6] & 1: i %= n
            elif not 0 <= i < n: continue
            o = rd(t + 8 + 2 * i) * 4
            out |= {("table", t + 8 + 2 * i, t + 10 + 2 * i), ("record", o, o + rd(o))}
            q, e = o + 4, o + rd(o)
            while q < e:
                if buf[q] == 1:
                    codes = {buf[q + 10 + 2 * k] for k in range(buf[q + 8])} - {0, 32}
                    for p in {rd(q + 2) * 4 + 2 * (k - 32) for k in (codes | set(al or ()) if codes else ()) if k > 32}:
                        out |= {("font", p, p + 2), ("glyph", rd(p) * 4, rd(p) * 4 + size[rd(p)])}
                elif buf[q] == 2: g = rd(q + 2); out.add(("picture", g * 4, g * 4 + size[g]))
                q += {1: 10 + 2 * buf[q + 8], 2: 8, 3: 10}[buf[q]]
    return out

def changed_rows(r, cc, how):
    """--corrupt: one bit of one byte flipped in one to three of the records a ROWS program reads, by a mode-19 write the
    lens takes; then messages that name the program while the changed bytes stand — a PLAY and a PLAY of it again in
    another slot, or a row list's SETs, a fire and its COMMIT (`c4_fires`) —; then the sound bytes again
    → [(ticks to pass, ops)]."""
    play_ = how == "play" or how == "either" and r.random() < 0.5
    buf, size = cc["buf"], {o4: len(d) for o4, d in cc["rec_bytes"].items()}
    if play_: p4, _, P = r.choice(cc["rows"]); P = P or (0, 0, 0, 0)
    else:
        rl, st = r.choice(cc["rlist"]), r.choice([1, -1]); p4 = rl[0]
        P = [rl[1] // 2 + a if k == K_CUR else 0 if k else a for k, a in rl[3](st)]
    whole = sorted(rows_read(buf, size, p4, P))
    new, flips, words = bytearray(buf), [], set()
    for _ in range(r.choice([1, 1, 2, 3])):
        kind = r.choice(sorted({w for w, _, _ in whole}))
        what, lo, hi = r.choice([w for w in whole if w[0] == kind])
        i, b = r.randrange(lo, hi), r.randrange(8)
        if new[i] != buf[i]: continue                 # one flip a byte: two could cancel
        new[i] ^= 1 << b; words.add(i // 4); flips.append(f"{what}: bit {b} of cache byte {i}")
    put = lambda src: cache_write2(*[(w, bytes(src[w * 4:w * 4 + 4])) for w in sorted(words)])
    write = changed(put(new), "a row record flipped (" + "; ".join(flips) + f"), read by the program at off4 {p4}")
    if play_:
        per = r.choice([16, 34])
        out = [(r.randrange(1, 60), [write]), (1, [msg(play(1, per, p4, r.randrange(0x10000), cc["cap"], P))]), (per, [wake()]), (2 * per, [wake()]),
               (1, [msg(play(2, per, p4, r.randrange(0x10000), cc["cap"], P))]), (per, [wake()])]
    else: out = [(r.randrange(1, 60), [write])] + c4_fires(r, cc, rl, (UP,), st)
    return out + [(1, [msg(put(buf))])]

def sched_ok(t0, per, cnt, dep, at, de):
    """§8.6's values: whether a PULSE of them is taken (count 0: yes, and it is no schedule)."""
    return cnt == 0 or (cnt <= 256 and abs(t0) <= 65_536 and 87_552 <= per <= 1_048_576 and 1 <= abs(dep) <= 25 and de >= 1
                        and at + de <= per // 256 and t0 + (cnt - 1) * per // 256 + at + de <= 90_000)

def limit_steps(r, cc, v):
    """One of `PULSE_LIMITS` with a stock byte at which its levels show, a wake near the top of the first swell that is ahead
    (T0's where t0 is ahead) and one after it, the lease renewed where the clock went far → [(ticks to pass, ops)]."""
    t0, per, cnt, dep, at, de = v
    b = {1: 200, -1: 100, 25: 90}.get(dep) or r.choice([50, 50, 90])
    out = [(20, [{"brightness": b}, msg(pulse(*v))])]
    if not cnt or not sched_ok(*v): return out + [(64, [wake()])]
    s = t0 if t0 >= 0 else t0 + (-t0 * 256 + per - 1) // per * per // 256
    return out + [(s + 96, [wake()] + ([{"lease": "acquire"}] if s > 9_000 else [])), (at + de - 64, [wake()])] + ([(1, [{"brightness": 50}])] if b > 99 else [])

def rnd_rows(r, cc, slot):
    """A message about rows that is not a good program's PLAY (`rnd_play2` draws those): a malformed program, a row list's
    LIST or SETs, a COMMIT of a list program near its cursor, a RETARGET, a cache write over what an open instance reads."""
    k = r.random()
    rl = cc["rcur"] = r.choice(cc["rlist"]) if r.random() < 0.3 or "rcur" not in cc else cc["rcur"]
    if k < 0.2: return bad_msg(r, r.choice(cc["rbad"]))
    if k < 0.55: return r.choice(rbind(r, cc, rl, r.choice([1, 5, 5, 5, 3, 7, -5])))
    if k < 0.72:
        cur = r.randrange(rl[1])
        return commit(0, (cc["seq"] + r.choice([-1, 0, 0, 0, 1])) & 0xFFFF, 0, cur, rl[0], [cur + a if kd == K_CUR else 0 for kd, a in rl[3](r.choice([5, -5, 1]))])
    if k < 0.78: return retarget(slot())
    o4 = r.choice(cc["rrec"])
    return cache_write2((o4, cc["rec_bytes"][o4]))    # the same bytes: the instance closes, the record stays sound

def rnd_sched(r):
    """A schedule PULSE takes (§8.6's values)."""
    per = r.choice([87_552, 102_400, 102_400, 128_000, r.randrange(87_552, 300_000), 1_048_576])
    at = r.choice([0, r.randrange(1, 100), r.randrange(1, 100), r.randrange(256)])
    de = r.choice([1, per // 256 - at, r.randrange(1, 200 if at < 140 else 87), r.randrange(1, 80)])
    t0 = r.choice([0, 0, 0, r.randrange(1, 400), -r.randrange(1, 900), -65_536, 65_536, r.randrange(-3000, 3000)])
    cnt = min(256, (90_000 - t0 - at - de) * 256 // per + 1)          # the end bound's largest count
    return t0, per, min(cnt, r.choice([1, 2, 3, 5, 20, cnt])), r.choice([1, -1]) * r.choice([1, 25, r.randrange(1, 26), r.randrange(10, 26)]), at, de

# each value at its limit (taken) and one past it (12), count 0 with the others out of range (taken): `v6-pulse-fail`'s, with
# an attack and a decay long enough for a grid point inside the swell (t0 -65,536 with the beats that reach now)
PULSE_LIMITS = ((0, 87_552, 256, 5, 100, 100), (0, 87_552, 257, 5, 100, 100), (65_536, 102_400, 1, 5, 100, 100), (65_537, 102_400, 1, 5, 100, 100),
                (-65_536, 102_400, 170, 5, 100, 100), (-65_537, 102_400, 170, 5, 100, 100), (0, 87_551, 1, 5, 100, 100), (0, 1_048_576, 1, 5, 100, 100),
                (0, 1_048_577, 1, 5, 100, 100), (0, 102_400, 1, 25, 100, 100), (0, 102_400, 1, -25, 100, 100), (0, 102_400, 1, 26, 100, 100),
                (0, 102_400, 1, -26, 100, 100), (0, 102_400, 1, 0, 100, 100), (0, 102_400, 1, 1, 100, 100), (0, 102_400, 1, -1, 96, 100),
                (0, 102_400, 1, 5, 100, 0), (0, 102_400, 1, 5, 100, 1), (0, 102_400, 1, 5, 200, 200),
                (0, 102_400, 1, 5, 200, 201), (2_100, 102_400, 220, 5, 100, 200), (2_101, 102_400, 220, 5, 100, 200),
                (0x7FFFFFFF, 0, 0, 0, 255, 0))

def rnd_pulse(r, depth):
    """A PULSE: a sound schedule, count 0, a limit, or a message cut or long; at the top level one in four in a batch."""
    k = r.random()
    m = pulse(*(rnd_sched(r) if k < 0.6 else (r.randrange(-9, 9), 0, 0, 0, 0, 0) if k < 0.7 else r.choice(PULSE_LIMITS)))
    if k > 0.95: m = r.choice([m[:r.randrange(2, 16)], m + bytes(r.randrange(1, 4))])
    return m if depth or r.random() < 0.75 else batch(fill(rnd_rect(r), r.randrange(16)), m)

class Session4:
    """What the ops left, as a phone would count it (roughly): the lease's last acquire, the flags, whether the cache holds
    the file's records, and the schedule a PULSE last wrote. The generator aims wakes at it, acts inside a swell, and brings
    back a session that is down."""
    def __init__(self, r, cc, full, kf, writes, table, armed):
        self.r, self.cc, self.full, self.kf, self.writes, self.table = r, cc, full, kf, writes, table
        self.acq, self.fl, self.up, self.sw, self.t = cc.get("acq", 1000), armed, True, None, 1001
    def ran(self, ops, now):
        for o in ops:
            if "tick" in o: self.t = o["tick"]
            elif "lease" in o:
                if o["lease"] == "release" or self.acq is None or self.t - self.acq >= 90_000: self.fl, self.up, self.sw = 0, False, None
                self.acq = self.t if o["lease"] == "acquire" else None
            elif "flags" in o: self.fl = o["flags"] if self.acq is not None else self.fl
            elif o is self.writes[0]: self.up = True
            elif o.get("msg") == "0b": self.acq, self.fl, self.up, self.sw = None, 0, False, None
        self.t = now
    def sent(self, m, now):
        """A PULSE in m: the schedule it writes where its values hold one (count 0: none)."""
        for s in walk_msgs(m):
            if len(s) == 16 and s[0] & 0x7F == 26 and s[1] == 9:
                t0, per, cnt, _, at, de = struct.unpack("<iIHbBH", s[2:])
                self.sw = (now + t0, per, cnt, at + de) if 1 <= cnt <= 256 and 87_552 <= per <= 1_048_576 and abs(t0) <= 65_536 else None
    def due(self, now):
        """A wake's tick for the schedule: the swell's next grid points, the next beat's first, T0's, or soon (the restore)."""
        r = self.r
        d = now + r.choice([1, 8, 32, 60])
        if self.sw:
            T0, per, cnt, dur = self.sw
            if now < T0: d = T0 + 32 * r.randrange(4) if T0 - now < 2000 or self.acq is not None and T0 - self.acq < 89_000 and r.random() < 0.2 else d
            else:
                u = now - T0
                k = min(cnt - 1, (256 * u + 255) // per)
                if u - k * per // 256 < dur: d = T0 + (u // 32 + r.choice([1, 1, 1, 2, 3])) * 32
                elif k + 1 < cnt: d = T0 + ((k + 1) * per // 256 // 32 + r.choice([1, 2, 3])) * 32
        return max(now, d + (r.randrange(32) if r.random() < 0.3 else 0))
    def again(self):
        self.cc["seq"] = 0
        return [{"lease": "release"}, {"lease": "acquire"}, {"flags": self.full}, self.kf, *self.writes, {"page": True}, *self.table]
    def back(self, now):
        """A session that is down comes back one step in five; a lease past two thirds of its life is renewed now and then."""
        lapsed = self.acq is None or now - self.acq >= 90_000
        if not lapsed and self.up and self.fl & self.full == self.full:
            return [(now, [{"lease": "acquire"}])] if now - self.acq > 60_000 and self.r.random() < 0.15 else None
        if self.r.random() >= 0.2: return None
        return [(now, [{"flags": self.full}] if not lapsed and self.up else self.again())]
    def event(self, now):
        """A schedule, wakes in its first swell, one act inside it (§8.6's ends and what ends nothing) and wakes after it →
        [(tick, ops)]. A lapse's schedule starts just before the lease's deadline."""
        r = self.r
        act = r.choice(["renewal", "keyframe", "disarm", "count 0", "replace", "brightness", "release", "mode 11", "lapse", "lapse", "lapse"])
        if act == "lapse" and (self.acq is None or now - self.acq >= 89_000): act = "replace"
        if act == "lapse": now = self.acq + 89_940
        per, t0, at, de = r.choice([87_552, 102_400, 128_000]), r.choice([0, 0, -20, 40]), r.randrange(20, 120), r.randrange(80, 200)
        T0 = now + t0
        out = [(now, [msg(pulse(t0, per, r.randrange(2, 30), r.choice([-25, -10, 10, 25]), at, de))])]
        out += [(T0 + d, [wake()]) for d in r.choice([(32,), (32, 64), (50, 64), (64,)])]
        t = T0 + r.randrange(65, 90)
        if act == "lapse":
            t = max(t, self.acq + 90_000 + r.randrange(3))
            o = r.choice([[msg(fill(rnd_rect(r), r.randrange(16)))], [{"lease": "acquire"}], [{"input": [4, 4, 0]}],
                          [wake(), {"tick": t + 9}, msg(fill(rnd_rect(r), r.randrange(16)))], [wake(), {"tick": t + 9}, {"lease": "acquire"}],
                          [wake(), {"tick": t + 9}, {"input": [4, 5, 0]}]])
        else: o = {"renewal": [{"lease": "acquire"}], "keyframe": [self.kf], "disarm": [{"flags": self.full & ~PF}], "count 0": [msg(pulse(0, 0, 0, 0, 0, 0))],
                   "replace": [msg(pulse(r.choice([0, 100]), 128_000, 2, r.choice([-15, 15]), 32, 64))], "brightness": [{"brightness": r.choice([0, 2, 30, 80, 90, 100])}],
                   "release": [{"lease": "release"}], "mode 11": [msg(bytes([11]))]}[act]
        return out + [(t, o)] + [(t + 10 + d, [wake()]) for d in (32, 64, r.choice([96, 400]))]
    def take(self, steps, todo, now):
        """Each (tick, ops) of `todo` a step of its own; returns the clock after them."""
        for t, ops in todo:
            now = max(now, t)
            steps.append(step({"tick": now}, *ops))
            now = max([now] + [o["tick"] for o in ops if "tick" in o])
            for o in ops:
                if "msg" in o: self.sent(bytes.fromhex(o["msg"]), now)
            self.ran([{"tick": t}] + ops, now)
        return now

def one_build(steps):
    """Whether a message names a version-2 program in a form that only one of 0x3dff and 0x11fdff knows (§12.9's pieces and
    §14.2's backdrop, which a changed byte can make): verbs 7 and 8, the vacate 0x10 and 0x11, SHRINK's opt bits, dxL and
    aux0, a later track that waits over an in-place one (§12.8), backdrop 0x22. The cache is the messages' writes in order."""
    cache = bytearray(262144 + 4)
    def apart(o4, P):
        try: ver, _, _, tracks = parse_prog(cache, o4 * 4)
        except (ValueError, IndexError, struct.error): return False              # malformed: 5 on both
        still = [rr for _, rr, ss in tracks[:1] if any(s["verb"] == 5 or s["verb"] == 4 and s["kind"] == 0 for s in ss)]
        for i, (bd, rr, ss) in enumerate(tracks):
            if bd == 0x22 or i and still and ss and ss[0]["verb"] == 0 and any(overlaps(rr[q], still[0][q]) for q in (0, 1)): return ver == 2
            for s in ss:
                s = subst(s, P)
                if s["verb"] in (7, 8) or s["verb"] == 5 and (s["opt"] & 3 or s["dxL"] or s["aux0"]): return ver == 2
                if (s["verb"] == 5 or s["verb"] == 4 and s["kind"] == 0) and s["src"] & 0xFF in (0x10, 0x11): return ver == 2
        return False
    for st in steps:
        for op in st["ops"]:
            if "msg" not in op or int(op["msg"][:2], 16) & 0x7F not in (8, 12, 16, 19, 25, 26, 27): continue
            for s in walk_msgs(bytes.fromhex(op["msg"])):
                md = s[0] & 0x7F
                try:
                    if md == 12:
                        p = 1
                        while p + 4 <= len(s):
                            o, ln = s[p] | s[p + 1] << 8, s[p + 2] | s[p + 3] << 8
                            cache[o:o + ln] = s[p + 4:p + 4 + ln].ljust(ln, b"\0"); p += 4 + ln
                    elif md in (19, 25):
                        for o4, d in entries19(zlib.decompress(s[1:]) if md == 25 else s[1:]):
                            if o4 * 4 + len(d) <= 262144: cache[o4 * 4:o4 * 4 + len(d)] = d
                    elif md == 26 and len(s) == 18 and s[1] in (0, 3) or md == 26 and len(s) == 17 and s[1] == 8:
                        o4 = s[8] | s[9] << 8 if s[1] == 3 else s[4] | s[5] << 8
                        if apart(o4, struct.unpack("<4h", s[-8:])): return True
                    elif md == 27 and len(s) == 23 and s[1] == 0 and apart(s[9] | s[10] << 8, (0, 0, 0, 0)): return True
                except (ValueError, zlib.error): continue                        # a write that does not decode writes nothing
    return False


def is_engine(m):
    """Mode 26 at the top level, inside a batch or inside a self-test step."""
    if not m: return False
    if m[0] & 0x7F == 26: return True
    if m[0] == 16 and len(m) > 2: return is_engine(m[2:])
    if m[0] == 8 and len(m) >= 2:
        p = 2
        for _ in range(m[1]):
            if p + 2 > len(m): return False
            ln = m[p] | m[p + 1] << 8
            if is_engine(m[p + 2:p + 2 + ln]): return True
            p += 2 + ln
    return False

def carries(m, mode):
    """`mode` at the top level, inside a batch or inside a self-test step (`is_engine`'s walk, for any mode)."""
    if not m: return False
    if m[0] & 0x7F == mode: return True
    if m[0] == 16 and len(m) > 2: return carries(m[2:], mode)
    if m[0] == 8 and len(m) >= 2:
        p = 2
        for _ in range(m[1]):
            if p + 2 > len(m): return False
            ln = m[p] | m[p + 1] << 8
            if carries(m[p + 2:p + 2 + ln], mode): return True
            p += 2 + ln
    return False

def gen_c1(seed, nsteps, c2=False, c3=False):
    """C1's set; with `c2` C2's (`FIRMWARE.md` §6.10, spec §5): BIND armed and a table bound at the start (and after
    every session that comes back), inputs (ids 0, 1, 3, 4, 5, 0xD, 0xE; devTypes 0, 1, 4; one in five on LEFT alone)
    and page switches between messages, modes 27 and 28 and mode 26's subs 3..5 among them. Without `c2` every
    random draw is C1's, so a seed writes the vector it wrote before."""
    r = random.Random(seed)
    c, recs, table_off4, cc = build_cache_c1(r, c2)
    if c3 and C3X:                                    # every --c3x draw behind its switch: --c3 seeds keep their vectors
        cc["c3x"] = True
        build_c3x_tables(r, c, cc)
    if c3: build_c3(r, c, cc)                         # every draw for C3 behind its flag: --c1 and --c2 seeds keep their vectors
    if c3 and C3X: build_c3x(r, c, cc)
    if c3 and DW: build_dw(r, c, cc)                  # every --dw draw behind its switch: --c3 seeds keep their vectors
    if c3 and C4: build_c4(r, c, cc, seed)            # every --c4 draw behind its switch, after --c3's: --c3 seeds keep theirs
    if c3 and C5A: build_c5a(r, c, cc)                # every --c5a draw behind its switch, after --c3's: --c3 seeds keep theirs
    full =DRAW2 | ENGINE | ZWRITE | (BIND if c2 else 0) | (EFFECTS if c3 else 0) | (PF if c3 and C4 else 0)
    armed = full if r.random() < 0.85 else r.choice([DRAW2 | ENGINE, DRAW2 | ZWRITE, ENGINE | ZWRITE]) | (BIND if c2 else 0)
    if c3 and armed != full and r.random() < 0.5: armed |= EFFECTS
    if c3 and C4 and armed != full and r.random() < 0.5: armed |= PF
    prelude = [{"tick": 1000}, {"lease": "acquire"}, {"cachesize": r.choice([64, 96, 160, 256])}, {"flags": armed}]
    writes = [msg(m) for m in c.messages(chunk=2500)]
    kf = msg(keyframe(pattern(W, H, seed)))
    table = []
    if c2:
        prelude.append({"page": True})
        lp = cc["lprogs"]
        table = [msg(bind_list(0, cc["itab"], 8, 0, 10, 1)), msg(bind_list(1, cc["itab"], 8, 4, -10, 1)),
                 msg(bind_set(0, 0xFF, 4, 0, 1, 0, 34, lp[0], [(2, 0)])),
                 msg(bind_set(1, 0xFF, 5, 1, -1, 1, 34, r.choice(lp), [(2, 0)])),
                 msg(bind_set(2, 4, 0, 0, 0, 0, 34, r.choice([NONE, r.choice(lp)]), [(2, 0)]))]
        if c3:                                        # list 0 a ring (§7.8), entry 0 by the cursor before the move (kind 3)
            if r.random() < 0.7: table[0] = msg(bind_ring(0, cc["itab"], 8, 0, 10, 1, 1))
            if r.random() < 0.5: table[2] = msg(bind_set(0, 0xFF, 4, 0, 1, 0, 34, lp[0], [(K_CUR, r.choice([0, 0, 10, 32767]))]))
        if c3 and DW: table = dw_table(r, cc, table)
        if c3 and C4: table = c4_table(r, cc, table)
    steps = [step(*prelude), *[step(w) for w in writes], step(kf), step({"tick": 1001}, *table, wake())]
    now, fid = 1001, 1
    if c3 and C4: now = c4_doors(r, cc, steps, now, seed)
    last = (now, 34)                                  # the last PLAY's (or fire's) tick and period: wakes aim at its steps
    s4 = Session4(r, cc, full, kf, writes, table, armed) if c3 and C4 else None
    for _ in range(nsteps):
        if s4:
            back = s4.back(now)
            if back is not None: now = s4.take(steps, back, now); continue
            if r.random() < 0.08: now = s4.take(steps, s4.event(now), now); continue
            if CORRUPT and r.random() < 0.05:         # changed row records among the messages too
                t = now; todo = [(t := t + d, ops) for d, ops in changed_rows(r, cc, "either")]
                now = s4.take(steps, todo, now); continue
        ops = []
        for _ in range(r.randrange(1, 4)):
            if c2:
                x = r.random()
                if x < 0.22:                          # an input between messages (§6.10), after a tick
                    ev, dev = r.choice([0, 0, 1, 3, 4, 4, 5, 5, 0xD, 0xE]), r.choice([0, 1, 4, 4])
                    now += r.choice([0, 1, r.randrange(1, 60)])
                    o = {"input": [dev, ev, r.randrange(200)]}
                    if r.random() < 0.2: o["only"] = "L"
                    elif ev in (4, 5) or (ev == 0 and dev == 4): cc["seq"] += 1      # RIGHT's S, as the phone would count it (roughly)
                    if ev in (4, 5, 0): last = (now, 34)
                    ops += [{"tick": now}, o]; continue
                if x < 0.25:
                    ops.append({"page": r.random() < 0.65}); continue
            k = r.random()
            if k < 0.03:
                now += r.randrange(1, 20_000); ops.append({"tick": now}); continue
            if k < 0.05:
                ev = r.choice(["acquire", "release"])
                ops.append({"lease": ev})
                if ev == "release" and r.random() < 0.7:          # most sessions come back: a fresh lease, armed, its cache
                    ops += [{"lease": "acquire"}, {"flags": full}, kf, *writes]
                    if c2: ops += [{"tick": now}, *table]          # and its table: the release point emptied it
                if c2 and ev == "release": cc["seq"] = 0
                continue
            if k < 0.07:
                ops.append({"cachesize": r.choice([32, 63, 64, 160, 161, 256, 257])}); continue
            if k < 0.10:
                fl = [0, DRAW2, full, DRAW2 | ENGINE, DRAW2 | ZWRITE, ENGINE, full | PROBE, 0xFFFF]
                if c2: fl += [DRAW2 | BIND, DRAW2 | ENGINE | ZWRITE, ENGINE | BIND, full, full]
                if c3: fl += [full & ~EFFECTS, EFFECTS, full, full]
                if s4: fl += [full & ~PF, full & ~PF, PF, full & ~ENGINE, full & ~DRAW2] + [full] * 8
                ops.append({"flags": r.choice(fl)}); continue
            if k < 0.12:
                ops.append({"stock": True}); continue
            if k < 0.32:                              # a wake on a step boundary of the last PLAY, or between two
                t0, per = last
                j = r.randrange(1, 12)
                due = t0 + j * per + (0 if r.random() < 0.6 else r.randrange(1, per))
                now = max(now, due); ops += [{"tick": now}, wake()]; continue
            if s4 and r.random() < 0.25:              # --c4: a wake on Pulse's grid, or the stock brightness byte
                if r.random() < 0.12: ops += [{"tick": now}, {"brightness": r.choice([0, 1, 2, 3, 50, 50, 90, 100, 255, r.randrange(256)])}]
                else: now = s4.due(now); ops += [{"tick": now}, wake()]
                continue
            m = rnd_msg(r, recs, table_off4, fid, cc=cc)
            if m[:1] == b"\x03" or m[:1] == b"\x83": fid += 1
            if m == bytes([11]) and r.random() < 0.7:
                extra = [{"lease": "acquire"}, {"flags": full}, kf, *writes] + ([{"tick": now}, *table] if c2 else [])
            else:
                extra = []
            o = msg(m)
            if CORRUPT and r.random() < (0.3 if s4 and m[0] in (19, 26) else 0.12):                        # --c4: more of its own messages
                o = corrupt(r, m); m = bytes.fromhex(o["msg"])
            if is_engine(m) or (c2 and carries(m, 27)):
                now += r.choice([0, 1, r.randrange(1, 60)])
                ops.append({"tick": now})
                if m[0] & 0x7F == 26 and len(m) > 4 and m[1] == 0: last = (now, max(1, m[3]))
                if c3 and m[0] & 0x7F == 26 and len(m) == 17 and m[1] == 8: last = (now + 4 * max(1, m[3]), max(1, m[3]))
            ops.append(o)
            ops += extra
            if s4: s4.sent(m, now)
        steps.append(step(*ops))
        if s4: s4.ran(ops, now)
    if s4: return {"name": f"fuzzc4-{seed:04d}", "contract": 2, "panel": True,
                   "features": [FEATURES_C4] if one_build(steps) else [FEATURES_C4, FEATURES_C5D], "steps": steps}
    same = {"same": whole_pair(steps, now, full, kf, writes, cc["whole"])} if cc.get("scale") else {}
    return {"name": f"fuzz{'dw' if c3 and DW else 'c5r' if c3 and C5R else 'c5l' if c3 and C5L else 'c5t' if c3 and C5T else 'c5f' if c3 and C5F else 'c5a' if c3 and C5A else 'c3' if c3 else 'c2' if c2 else 'c1'}-{seed:04d}", "contract": 2,
            "panel": True, "features": list(V7_SCALE_SETS if cc.get("scale") else V7_LINES_SETS if cc.get("lines") else V7_TILES_SETS if cc.get("tiles") else V7_FALL_SETS if cc.get("fall") else V7_DECAY_SETS if cc.get("decay") else V7_BURN_SETS if cc.get("burn") else V7_SETS) if c3 and C5A else FEATURES_C3 if c3 else FEATURES_C2 if c2 else FEATURES_C1,
            **same, "steps": steps}

# ---- --beats: Pulse's one schedule in both forms (`FIRMWARE.md` §8.6), a generator of its own ----
def rnd_beats(r):
    """The fields of a BEATS §8.6 takes: (t0, attack, decay, [(start, depth)])."""
    at = r.choice([0, 32, r.randrange(1, 100), r.randrange(256)])
    de = r.choice([1, 192, r.randrange(1, 200), r.randrange(1, 900)])
    t0 = r.choice([0, 0, 0, r.randrange(1, 400), -r.randrange(1, 900), -65_536, 65_536, r.randrange(-3000, 3000)])
    st = r.choice([0, 0, r.randrange(1, 900)]) + (r.choice([0, 65_536 - r.randrange(2000)]) if t0 == -65_536 else 0)
    n, wide = r.choice([1, 2, 3, 5, 20, 256]), r.choice([1, 2, 700])
    bs = []
    while len(bs) < n and t0 + st + at + de <= 90_000:
        bs.append((st, r.choice([1, -1]) * r.choice([1, 25, r.randrange(1, 26), r.randrange(10, 26)])))
        st += max(342, at + de) + r.randrange(wide)
    return t0, at, de, bs

def edge_beats(r):
    """A BEATS with one value at its limit (taken) or one past it (12)."""
    t0, at, de, bs = rnd_beats(r)
    k, d = r.randrange(len(bs)), r.choice([1, -1])
    e = r.randrange(9)
    if e == 0: return beats(t0, at, de, [])
    if e == 1: return beats(-65_536, 32, r.choice([1, 100, 310]), [(342 * j, d * (5 + j % 21)) for j in range(r.choice([256, 257]))])
    if e == 2: return beats(d * r.choice([65_536, 65_537]), 32, 192, [(0, 10), (600, -10)])
    if e == 3: return beats(t0, at, de, bs, zero=r.choice([1, 0x80, r.randrange(1, 256)]))
    if e == 4: return beats(t0, at, 0, bs) if r.random() < 0.5 else beats(0, 0, r.choice([40_000, 65_535]), [(0, d * 20)])      # no decay, or a long one
    if e == 5: return beats(t0, at, de, bs[:k] + [(bs[k][0], r.choice([0, 25, -25, 26, -26, 127, -128]))] + bs[k + 1:])
    if e == 6:                                                              # one gap at the least, or a tick under it
        g = max(342, at + de) - r.randrange(2)
        return beats(0, at, de, [(st, d * 12) for st in ((0, g) if d > 0 else (0, 1000, 1000 + g))])
    if e == 7: return beats(0, at, de, [(0, 15), (90_000 - at - de + r.randrange(2), -15)])        # the end at 90,000 or 90,001
    return beats(-r.randrange(400), at, de, [(r.choice([0, 1, 2]), d * 20)])                       # a first start of 0, 1 or 2

def rnd_schedule(r):
    """A message of either form: taken, at or past a limit, count 0, or of a wrong length → its bytes."""
    k = r.random()
    if k < 0.42: return beats(*rnd_beats(r))
    if k < 0.60: return pulse(*rnd_sched(r))
    if k < 0.76: return edge_beats(r)
    if k < 0.81: return pulse(*r.choice(PULSE_LIMITS))
    if k < 0.87: return PULSE_END
    t0, at, de, bs = rnd_beats(r)
    m = beats(t0, at, de, bs)
    if k < 0.91: return m[:r.choice([2, 3, 7, 8, 11, 12, len(m) - 4, len(m) - 1, r.randrange(2, len(m))])]
    if k < 0.93: return m + bytes(r.randrange(1, 5))
    if k < 0.96: return beats(t0, at, de, bs, count=r.choice([len(bs) - 1, len(bs) + 1, 0, 0xFFFF, len(bs) | 0x100]))
    i = r.randrange(2, len(m))                                              # one byte changed
    return m[:i] + bytes([r.randrange(256)]) + m[i + 1:]

def schedule_of(m):
    """The schedule a sound message leaves, (t0, its beats' starts, attack + decay), None for count 0; False where it holds none —
    for the wakes' aim alone, never an expectation."""
    if m == PULSE_END: return None
    if m[1] == 9 and len(m) == 16:
        t0, per, cnt, _, at, de = struct.unpack("<iIHbBH", m[2:])
        return (t0, [k * per // 256 for k in range(cnt)], at + de) if sched_ok(t0, per, cnt, _, at, de) and cnt else False
    if m[1] == 10 and len(m) >= 16 and len(m) == 12 + 4 * (m[6] | m[7] << 8):
        t0, _, at, _, de = struct.unpack("<iHBBH", m[2:12])
        return t0, [w & 0xFFFFFF for w, in struct.iter_unpack("<I", m[12:])], at + de
    return False

def gen_beats(seed, nsteps):
    r = random.Random(seed)
    c = Cache2()
    prog_ = c.add(prog2(track(rect(20, 20, 200, 40), 1, f2(6, 9)), reg=False))
    full, kf = FULL5 | PF, msg(keyframe(pattern(W, H, seed)))
    up = lambda: [{"lease": "acquire"}, {"flags": full}, {"page": True}, kf, *[msg(m) for m in c.messages()]]
    now = (1 << 32) - r.randrange(20_000) if r.random() < 1 / 6 else r.randrange(1000, 1 << 20)
    steps = [step({"tick": now & 0xFFFFFFFF}, *up())]
    acq, live, sw = now, True, None                                         # the lease's last acquire, the session whole, the schedule
    def aim():
        """A wake's tick: the running schedule's next grid points, the next beat's first, past a whole swell, or at random."""
        d = now + r.choice([1, 8, 32, 60, r.randrange(1, 600)])
        if sw and r.random() < 0.85:
            T0, at, dur = sw
            u = now - T0
            if u < 0: d = T0 + 32 * r.randrange(4) if -u < 2000 else d
            else:
                k = max((i for i, st in enumerate(at) if st <= u), default=-1)
                if k >= 0 and u - at[k] < dur: d = T0 + (u // 32 + r.choice([1, 1, 1, 2, 3, 9] if dur < 40_000 else [1, 3, dur // 400, dur // 100])) * 32     # a long swell: along it too
                elif k + 1 < len(at) and at[k + 1] - u < 9000:
                    d = T0 + (at[min(k + r.choice([1, 1, 1, 1, 2]), len(at) - 1)] // 32 + r.choice([0, 1, 2, 3])) * 32
            d += r.randrange(32) if r.random() < 0.3 else 0
        return max(now, d)
    while len(steps) <= nsteps:
        k = r.random()
        ops, wakes = [], 0
        lapsed = now - acq >= 90_000
        if (lapsed or not live) and r.random() < 0.4:
            ops, acq, live, sw = [{"lease": "release"}, *up()], now, True, None
        elif not lapsed and now - acq > 60_000 and r.random() < 0.5: ops, acq = [{"lease": "acquire"}], now
        elif k < 0.55:
            m = rnd_schedule(r)
            form = r.random()
            if form < 0.05: ops = [msg(bytes([16, 0])), msg(bytes([16, 1]) + m), msg(bytes([16, 2]))]                # a self-test step: 8
            else:
                first = lambda: close(r.randrange(4)) if r.random() < 0.5 else fill(rnd_rect(r), r.randrange(16))        # 3 B or 10 B: m at an odd byte or an even one
                ops = [msg(batch(first(), m) if form < 0.25 else m)]
                s_ = schedule_of(m)
                if s_ is None: sw = None
                elif s_ and s_[1] and live and not lapsed: sw = (now + s_[0], s_[1], s_[2])
            wakes = r.randrange(1, 7)
        elif k < 0.80: wakes = r.randrange(1, 5)
        elif k < 0.86: ops, wakes = [{"brightness": r.choice([0, 1, 2, 30, 50, 80, 90, 99, 100, 100, 200, 255])}], 2
        elif k < 0.89: ops, wakes = [{"flags": r.choice([full, FULL5, full & ~ENGINE])}], 2
        elif k < 0.91: ops = [{"flags": full}]
        elif k < 0.93: ops, acq, wakes = [{"lease": "acquire"}], now if not lapsed else acq, 2
        elif k < 0.94: ops, wakes = [kf], 2
        elif k < 0.96: ops, live, sw, wakes = r.choice([[{"lease": "release"}], [msg(bytes([11]))]]), False, None, 2
        elif k < 0.97 and not lapsed: now, wakes = acq + 90_000 + r.randrange(-40, 40), 1                             # the lapse, a wake before it is noticed
        else: ops, wakes = [msg(play(r.randrange(4), r.choice([20, 34, 100]), prog_, r.randrange(1, 1 << 15)))], 4
        if ops: steps.append(step({"tick": now & 0xFFFFFFFF}, *ops))
        for _ in range(wakes):
            now = aim()
            steps.append(step({"tick": now & 0xFFFFFFFF}, wake()))
        now += r.choice([0, 1, 7, 40])
    return {"name": f"fuzzbeats-{seed:04d}", "contract": 2, "panel": True, "features": list(V8_SETS), "steps": steps}

def main():
    global CORRUPT, C1, C2, C3, C3X, DW, C4, C5A, C5F, C5T, C5L, C5R
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("out", help="directory to write the vectors into")
    ap.add_argument("count", type=int, help="how many vectors")
    ap.add_argument("steps", type=int, help="random steps per vector (a prelude and a keyframe precede them)")
    ap.add_argument("--seed", type=int, default=1, help="the first vector's seed; each one after it is seed+i")
    ap.add_argument("--corrupt", action="store_true", help="truncate or flip a byte in one message in eight")
    ap.add_argument("--c1", action="store_true", help="C1's set: modes 25 and 26, wakes, mode 11 (FIRMWARE.md §5)")
    ap.add_argument("--c2", action="store_true", help="C2's set: C1's, plus modes 27 and 28, mode 26 subs 3..5, inputs "
                    "and page switches, BIND (FIRMWARE.md §6)")
    ap.add_argument("--c3", action="store_true", help="C3's set: C2's, plus version-2 programs over every verb, OWN and "
                    "LAND, PLAY-AFTER, LIST-RING and kind 3, EFFECTS (FIRMWARE.md §7)")
    ap.add_argument("--c3x", action="store_true", help="with --c3: the shapes --c3 never made — costs at the cap's shares, "
                    "ease-2 tables, backdrop-none later tracks, per-lens tracks, prefs 14-17, GLYPHS at their limits, "
                    "windows and cell indexes by a parameter (stage X2D)")
    ap.add_argument("--dw", action="store_true", help="with --c3: the app switcher's shapes --c3 never made — the wheel's "
                    "version-2 programs bound as entries 6 and 7 on list 2 as a ring, the report-only tap held by two "
                    "lists in turn, the item table rewritten in place (stage DW-3h)")
    ap.add_argument("--c4", action="store_true", help="with --c3: build C4's engine pieces — text rows (ROWS) with the roles "
                    "and box, played, owning and bound with steps of up to 7, PULSE, each refused form beside the taken ones "
                    "(FIRMWARE.md §8; stage FZ)")
    ap.add_argument("--c5a", action="store_true", help="with --c3: §12's bits 14 and 15 — FLOW over line profiles, the "
                    "vacate 0x10/0x11 and its ramp, SHRINK's carry, row profile and quiver, waiting tracks (stage AK1a) — bit 16's "
                    "BURN (stage AK1b-1) and bit 20's backdrop decay")
    ap.add_argument("--c5f", action="store_true", help="with --c3 --c5a: bit 17's PIECES model 3, the fall (FIRMWARE.md "
                    "§12.7), on both layers")
    ap.add_argument("--c5t", action="store_true", help="with --c3 --c5a --c5f: bit 18's TILES (FIRMWARE.md §13.3–§13.7), "
                    "the frame and the specks")
    ap.add_argument("--c5l", action="store_true", help="with --c3 --c5a --c5f --c5t: bit 19's LINES (FIRMWARE.md §13.8), MESH and "
                    "BOLT, with and without OWN, and TILES with the streak, an overlay and the bolt column")
    ap.add_argument("--c5r", action="store_true", help="with --c3 --c5a --c5f --c5t --c5l: bit 25's scale of ROWS (FIRMWARE.md §8.5), "
                    "and at each file's end a row at its whole pitch beside the plain row")
    ap.add_argument("--beats", action="store_true", help="Pulse's schedule in both forms, a set of its own: BEATS (FIRMWARE.md "
                    "§8.6, bit 26) and PULSE inside and outside the limits, each replacing the other, wakes at random ticks")
    a = ap.parse_args()
    CORRUPT = a.corrupt
    C4 = a.c4
    if C4 and not a.c3: ap.error("--c4 extends --c3; give both")
    if C4 and getattr(a, "c5a", False): ap.error("--c4 and --c5a are two sets; give one")      # --c5a comes with the animations' branch
    C5A = a.c5a
    if C5A and not a.c3: ap.error("--c5a extends --c3; give both")
    C5F = a.c5f
    if C5F and not C5A: ap.error("--c5f extends --c5a; give --c3 --c5a --c5f")
    C5T = a.c5t
    if C5T and not C5F: ap.error("--c5t extends --c5f; give --c3 --c5a --c5f --c5t")
    C5L = a.c5l
    if C5L and not C5T: ap.error("--c5l extends --c5t; give --c3 --c5a --c5f --c5t --c5l")
    C5R = a.c5r
    if C5R and not C5L: ap.error("--c5r extends --c5l; give --c3 --c5a --c5f --c5t --c5l --c5r")
    C1, C2, C3, C3X, DW = a.c1, a.c2, a.c3, a.c3x, a.dw
    if C1 + C2 + C3 > 1: ap.error("--c1, --c2 and --c3 are three sets; give one")
    if C3X and not C3: ap.error("--c3x extends --c3; give both")
    if DW and not C3: ap.error("--dw extends --c3; give both")
    if a.beats and (CORRUPT or C1 or C2 or C3): ap.error("--beats is a set of its own; give it alone")
    out = pathlib.Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    rows = []
    for i in range(a.count):
        CHANGED.clear()
        v = gen_beats(a.seed + i, a.steps) if a.beats else gen(a.seed + i, a.steps)
        (out / f"{v['name']}.json").write_text(json.dumps(v, indent=1) + "\n")
        what = {id(op): w for op, w in CHANGED}
        rows += [f"{v['name']}\t{si}\t{oi}\t{what[id(op)]}\n" for si, st in enumerate(v["steps"]) for oi, op in enumerate(st["ops"]) if id(op) in what]
    if CORRUPT:                                       # beside the folder: the fork's runner reads every file in it as a vector
        out = out.resolve()
        out.with_name(out.name + ".changes.tsv").write_text("file\tstep\top\tchange\n" + "".join(rows))
    print(f"wrote {a.count} vector(s) of {a.steps} random step(s) to {out}"
          + (" (one message in eight corrupted)" if CORRUPT else ""))


if __name__ == "__main__":
    main()
