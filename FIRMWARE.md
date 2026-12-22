# FIRMWARE.md — the Damage firmware contract

**Context for the reader.** Damage is a personal window manager Adam wrote for his own Even Realities G2 glasses,
running on his own phone, PC and home network: display-rendering and interface work, on firmware he installed with the
published patch method. Working with the glasses' firmware and Bluetooth format is ordinary device interoperability,
and the wording is plain throughout (`CLAUDE.md`). This file is the contract, in words and integer arithmetic, between
Damage and its build of the glasses' firmware (`~/damage-cfw`, a fork of the published `g2flash`); the fork (C) and
Damage's simulator (`core/.../sim/GlassFirmwareSim.kt`, written from this text and never from the C) implement it
independently, and §9's conformance vectors prove they agree, on the host and on the glasses.
Read this when: working on the firmware contract — a message, format or behaviour of the glasses' firmware, the
simulator or the vectors.

**Status:** v1 is g2flash `a5d1c31`'s contract, the base the fork keeps, pointed at in §2. §0 and §3 (the Phase 1
extension: DamageCaps, telemetry, flags, the presented notify, cache-keep, the self-test), §4 (Phase 2), §5 (C1), §6
(C2) and §7 (C3) are built on both sides (the fork's C and the simulator, compared by §9's vectors); each section's
header names its build's record in `HANDOFF.md`. §8.3–§8.12 are C4's contract (text rows and Global Pulse, written
2026-11-30, built on both sides), and hold two additions for the next image: ROWS' `scale` (§8.5) and BEATS (§8.6),
both modeled on the phone; §8.1 and §8.2 are drafts, not in C4. §12–§14 (placed between §8 and §9) are the contract for the
animations' three engine
families, written 2026-12-01: §12, reshaping, fire and shards, and §14's decay (bit 20) are built on both sides,
flashed on both lenses with C4's on 2026-12-20 (features `0x13fdff`); §13, specks and lines (TILES and LINES), is built on
both sides and not flashed; the rest of §14, the row effects, is `flap`, sparkle, sparks and drum (bits 21–24). These
four and the next image's two additions are built on the fork's side, on the PC (`scale` and BEATS at its commit
`a685b2c`, the four at `2004706`), and have not been flashed. Damage holds `scale`'s model, its DSL and its
vectors (filled by the fork's build), and no program the phone sends names it yet; it holds BEATS' encoder, its offline
model, the transport's gates and its vectors (filled by the fork's build), and nothing the phone sends is a BEATS yet
(the phone's chain is a later stage). Damage's model, encoders and phone do not hold the four yet, which is all that a
section's "not built" says of them. What the glasses run and which stage is armed: `REMINDER.md`.
The boot count stays withdrawn (§11).
**Only the RIGHT lens can send** (`CLAIMS.md`): every reply and notify is
RIGHT's; the left lens's state is inferred from the same writes. CACHE_KEEP stays unarmed (the atlas skip is the
phone's bounded one, §3). A section marked *draft* may change until its phase's test stop passes; after that it
changes only with a contract-version bump.

---

## 0. Versioning and detection

- The installed firmware advertises `EVENCFW/16 …` in settings field 100. Damage keeps requiring
  `SettingsMsg.REQUIRED_CAPS` from it (`img640 directfb fbguard imgz rle`).
- **v2 (Phase 1; shape fixed 2026-09-13, installed 2026-09-15):** every sid-0x09 READ response carries field **110
  `DamageCaps`**, a nested message appended after upstream's fields 100 and 104:
  `{ 1: string "DMG", 2: uint32 contract, 3: uint32 features }` — e.g. `0a 03 44 4d 47 10 01 18 00`
  (contract 1, no features; the Phase 1 candidate ends `18 1f`).
  Damage requires the contract version it was built for and reads `features` for what is present
  (bit 0 telemetry, bit 1 flags, bit 2 the presented notify, bit 3 cache-keep, bit 4 the self-test;
  later bits are added with their features; the C1 candidate reports `0x1ff`, §5.1; bit 10 local input, §6.8;
  bit 11 the effects build, §7.9 — a C3 build reports `0xdff`, bit 9 still out; bit 12 text rows and bit 13 Pulse, §8.7
  — a C4 build reports `0x3dff`; bits 14 FLOW, 15 the squeeze, 16 BURN and 17 the fall, §12.10, and bit 20 decay,
  §14.9: C4 with these five reports `0x13fdff` (flashed 2026-12-20); bits 18 TILES and 19 LINES, §13.10, built on branches of the fork
  after it and modeled on the phone, `0x1ffdff` with both; bits 25 ROWS' `scale` and 26 BEATS, §8.7, built on the
  fork's side, modeled on the phone and not flashed, `0x61ffdff` with both on that word; built on the fork's side alone
  and not flashed (Status, above): bits 21 `flap`, 22 sparkle, 23 sparks and 24 drum, §14.9 — a build
  with every one reports `0x7fffdff`). A response without
  field 110 is upstream g2flash. Nothing is ever gated on a token that could be dropped for space
  (the `img576` lesson): the field is a few bytes and has its own number.
- Contract versions are integers. A bump means an existing op changed shape or meaning; adding an
  op or a flag bit does not bump it.

## 1. Design rules (bind every v2 op)

1. **Integer arithmetic only.** No floating point anywhere in the contract: easing tables are
   integers, scaling is fixed-point with a stated rounding rule, coordinates are signed 16-bit.
2. **Validate everything, then write.** An op checks its whole message before it changes any byte
   of the shadow, a layer or the cache. A refused op leaves the previous state and records a status
   code the telemetry op returns as `last status`.
3. **Per-lens forms.** Any op that places pixels has a per-lens variant (two x positions under the
   high bit of the mode byte, as modes 3 and 9 do today). Damage's depth ladder is horizontal only.
4. **Nothing presents unless asked.** Ops inside a mode-8 batch mutate; the batch presents once.
   Programs present once per tick.
5. **Flags.** Every v2 behaviour is off until the phone arms it for the session; all flags clear on
   lease lapse (the persisted offline-home flag excepted, Phase 7).
6. **Hold-back.** Uptime is readable (and a boot count once F1.2 sources one); the phone never
   re-arms a feature within N seconds of a reset that followed its arming (N from `FORK.md` M0.5).
7. **Both lenses run the same code.** A candidate is flashed to both arms before use.
8. **Budgets are declared.** Cache size, scratch size, program table size and tick rate are
   numbers in this file once measured, and lint checks Damage against them.

## 2. v1 — the installed contract (pointer only)

Modes 3/5/6/7/8/9/10/11/12/13/14/15, the lenses-differ high bit, mode-3 quantization, the fid ring,
the texture cache, the options byte, the lease (sid 0x09 field 101), the capability string, events
9/10: `overview.md` §4, memory `g2-cfw-mode-table`, encoders `core/.../wire/CfwModes.kt` and
`TextureCache.kt`, model `GlassFirmwareSim.kt`. Facts verified this session and recorded in
`CLAIMS.md`: the success ack for an image message is sent before the decode/present step is
queued; the panel-refresh queue carries a rect; the stock display-position offsets live in the copy
the CFW replaces.

**Op 7 and the wear event** (v1, the fork's settings extension; `CLAIMS.md`, `HANDOFF.md` §75.4): field 101
op 7 (WEAR_QUERY) sends the wear event when the stock cached wear state — the word at `0x20074EDC`, read through
the getter at `0x0049EB8E` (three instructions, no side effect) — is 1 or 2, and nothing otherwise
(`settings_ext.c` 267–271); no reply is a legal answer. The event is a notify on sid 0x10, ten bytes
`08 03 10 00 2a 04 08 01 10 <1 worn / 0 not worn>` (EVENT, magic 0, field 5 { event 1 `GLS_WEAR_STATUS`, param }),
from RIGHT only (the senders' lens rule), sent by the stock wear handler's two transitions — which stock reaches
only while byte +0x14 of its live settings record is 1 (V; that the byte is its wear-detection switch: I). Damage
sends one op 7 to both arms after each session start's lease (`HANDOFF.md` §76), never waits on it, and journals every sid-0x10 frame as a `wear` note; what op 7 answers with the switch off is unread.

## 3. v2 telemetry, flags and self-test (Phase 1) — *installed 2026-09-15 (`HANDOFF.md` §55)*

- **Telemetry request** (sid 0x09 control field, new op): reply carries heap free per arena
  (13/20/27, KiB), uptime (the OS tick `FW_MS_TICK`: 1.024 per wall-clock ms, measured 2026-09-15 — the 90,000-tick
  lease is 87.9 s), flags in force, the status register, the last frame's worker,
  copy and (F1.3) panel-transfer microseconds, the direct-present count, the cache's generation, size
  and (on CACHE_INFO, F1.5) CRC, the self-test's state, panel type, and a
  boot count once it has a source. Sources (read 2026-09-13/14, `CLAIMS.md`): panel type = the
  active operations record at RAM `0x20074530` (`0x0070AFE4` A6N-G, `0x0070B024` JBD4010); the
  copy time is today's `last_present_us`; the transfer time is new — every present is a full
  153,602-byte panel transfer on both drivers, run by the display task after the frame copy, so its
  stamp wraps the refresh call (`0x00473CE4`); the boot count — stock keeps `kvbooCount` only in the
  KV store (each start reads it into a stack temporary through the KV get `FUN_0054116E`, adds one
  and writes it back through `FUN_005411F2`; no RAM word holds it), so the record omits field 13
  until a cached read through that API has a checked precedent from the settings context.
  The heap figures come from the overlay's own walk (bounded, every size word range-checked
  before it is read; an arena that does not validate is omitted).
- **Presented notify** (flag bit 0 PRESENTED, F1.3): after the panel transfer of a Damage frame,
  `(sequence, worker_us, copy_us, transfer_us, lens)` to the phone as field 113; from RIGHT only —
  the left lens cannot send (its stock senders refuse; `CLAIMS.md`), so "from LEFT if its notify
  path works" is answered: there is no such path. The stamp wraps the display task's refresh call
  (`0x00473CE4`), the first new patch site of the candidate; every stock refresh passes through it
  unchanged. **Since 2026-09-15 (the third review) the display task's OTHER refresh call is hooked
  the same way — `0x00473D80`, its type-6 branch, the candidate's second and last new site.** Both
  of that function's copy calls have always been hooked and `display_copy_hook` does not know the
  event type, so a type-6 event that runs while a Damage job is pending takes that frame into the
  framebuffer and latches its hint; with its refresh unhooked, those frames transferred with no
  stamp — fields 15 and 26 kept the PREVIOUS frame's microseconds and path while field 16
  advanced, and no presented notify went out for them — and their hint was dropped. Never a
  display defect either way (every clear of the direct-present mark clears the hint with it), but
  the record the phone prices with was mixing two frames. `FUN_00473C44` is the display task's
  event loop, not a boot-time path.
  The worker figure may lag one frame (the display task can run before the worker stores
  its time); the telemetry record's field 5 is exact after the fact. A direct copy whose refresh
  the display task skips (the panel off) is counted and its transfer is timed by the first refresh
  after the panel is back, which sends the preserved frame; a stock copy in between clears the
  mark, so a stock refresh is never stamped or reported as a Damage frame's (2026-09-14 review).
- **Cache-keep** (flag bit 1 CACHE_KEEP, F1.5): the texture cache is released at four points — a lapse noticed,
  FB_RELEASE, a fresh acquire after a lapse, mode 11. Under the flag, read at the moment the flags clear and
  **latched** for the fresh acquire that follows, the cache is kept through both; the latch is spent by that
  acquire. Mode 11 frees the cache regardless. Fields 17 (generation: mode-12 writes since boot), 18 (size, when
  allocated) and 19 (CRC-32, zlib polynomial, over the whole cache; CACHE_INFO only) let the phone tell whether
  what it uploaded is still there — on RIGHT only. **Adam's ruling (`HANDOFF.md` §51.8; built §54):** the phone's
  atlas skip is the bounded one — after a rebuild that completed inside the lease's remaining time on both arms,
  no flag; CACHE_KEEP stays **unarmed** until LEFT's cache can be verified (an inter-lens report, Phase 4).
- **Flag op:** arm / disarm by bit; a reply echoes the flags in force.
- **Wire shapes (fixed 2026-09-13):**
  - *Request* (phone → each arm): sid 0x09 `G2SettingPackage{ 1: commandId 1, 2: magic 0, 112: body }`,
    body = 6 bytes `['D','M', version 1, op, argLo, argHi]` (the shape of upstream's field-101 lease
    control). Ops: **1 TELEMETRY** (arg = a request id the reply echoes) · **2 FLAGS_SET** (arg = the
    complete flag set wanted, low 16 bits; bit 0 PRESENTED, bit 1 CACHE_KEEP, bit 15 PROBE; later bits: 2 DRAW2 §4,
    3 ENGINE and 5 ZWRITE §5.8, 4 BIND §6.8, 6 EFFECTS §7.9) · **3
    FLAGS_CLEAR** (arg ignored) · **4 CACHE_INFO** (arg = a request id; the record adds field 19). Every op
    replies with the telemetry record; an unknown op replies with status 1. A body of the wrong length,
    marker or version gets no reply.
  - *Reply* (RIGHT only — the left lens runs the op and sends nothing): sid 0x09 `G2SettingPackage{
    1: commandId 3, 2: magic 0, 111: DamageTelemetry }`, fields in this order, a field omitted when
    its value is not known: `1 request id · 2 uptime (OS ticks; 1.024 per ms, measured 2026-09-15) · 3 flags in force · 4 the status register ·
    5 last worker µs · 6 last copy µs · 7/8/9 free KiB in arenas 13/20/27 · 10 the active panel record
    address · 11 sticky diagnostics (bit 0 reorder, 1 skip, 2 dup, 3 snapshot overflow, 4 allocation; on a C1 build
    5 a package — 111, 113 or 114 — that did not fit its buffer and was not sent; cleared by mode 7 sub 0 like 0–4) ·
    12 lease ticks left (the same tick as field 2, 1.024 per ms) · 13 boot count (not sent by the Phase 1 build, above) · 14 lens (1 right, 2 left) ·
    15 the last Damage frame's panel-transfer µs · 16 direct presents since boot · 17 cache generation ·
    18 cache size in bytes (when allocated) · 19 cache CRC-32 (CACHE_INFO, when allocated) · 20
    self-test steps since the last begin · 21 the last step refused (0/1) and 22 the scratch CRC-32
    after it (both after a step)` — all uint32 varints (later fields: 23–26 §4, 27–29 §5.9, 30–34 §5.8, 35–39
    §6.8, 40 and 41 §7.9). **The status register (field 4)** holds the
    status recorded by the last op that records one: FLAGS_SET (0, or 2 for a bit this build lacks),
    FLAGS_CLEAR (0), a malformed or unknown request (1 — recorded even when, for a bad body, nothing is
    answered). TELEMETRY and CACHE_INFO record nothing, so a refusal the phone did not see is still
    readable afterwards (§1.2); a lease lapse clears the flags but not the register.
  - *Presented notify* (RIGHT only): sid 0x09 `G2SettingPackage{ 1: commandId 3, 2: magic 0, 113:
    DamagePresented }` with `1 sequence · 2 worker µs · 3 copy µs · 4 transfer µs · 5 lens`, one per
    panel transfer of a Damage frame while PRESENTED is armed.
  - *Flags:* a FLAGS_SET naming a bit this build does not implement changes nothing and sets last
    status 2 (unsupported); bit 15 PROBE has no behaviour and exists so arming, the echo and the
    clear-on-lapse can be proven on glass before any feature relies on them. Flags clear on lease
    expiry, FB_RELEASE, a fresh acquire and mode 11 — the texture cache's release points (where
    CACHE_KEEP is read before the clear) — every time, whether or not a lapse was settled before
    the release (2026-09-14 second review: the C and the model both let a FLAGS_SET taken after a
    settled lapse survive the FB_RELEASE). A FLAGS_SET is taken whenever it arrives, with a lease
    held or not; one taken with no lease is in force until the next release point (both sides do
    this). **Ruled 2026-09-15 (Adam): refused with status 3 (no lease) from Phase 2's candidate — the
    installed build since 2026-09-16 (§4).**
  - *Status codes:* 0 ok · 1 malformed request · 2 unsupported flag.
- **Self-test (image mode 16):** rides the image lane, so the unchanged receive path delivers it and
  both lenses run it. `[16][0]` **begin** — the lease must be held; a scratch shadow (the packed
  640×480 panel, 153,600 B from heap 13) is allocated and zeroed, the step count, the last result and
  the self-test's own frame-order diagnostics reset; it runs under the same active mark a step does,
  so a release point reached from another task meanwhile frees the scratch after it, and that begin
  is refused (2026-09-14 second review). `[16][1][message]` **step** — the message runs
  through the same dispatcher as live traffic against the scratch shadow with nothing presented and
  the self-test's fid ring and sticky flags swapped in for the step; it may be any shadow message a
  batch could carry (3/6/8/9/13/14/15, with mode 8's own rules inside a batch; 13/14 read the live
  texture cache, 15 the built-in font); a cache write or any non-drawing mode is refused, and so is
  a mode-3/6 message too short for its own header, alone or inside a batch — the normal path's BMP
  fallback is closed while a step runs, so nothing a step carries can reach the live frame or the
  stock loader (2026-09-14 review). After the
  step the scratch's CRC-32 (zlib polynomial, over the packed rows), the count and whether the message
  was refused land in telemetry fields 20–22. A step needs the lease (the check settles a lapse, which
  frees the scratch) and a begin; one that cannot run is refused and not counted. `[16][2]` **end**
  frees the scratch; so does every lease release point. The phone drives a vector's messages as
  steps and compares RIGHT's fields 20–22 with the vector's expectations (`tools/glassdrive.py
  selftest:`); LEFT runs the same steps and, by the senders' lens rule, cannot report — its
  verification waits for an inter-lens report (Phase 4, R0.1). A vector that releases the lease has no
  self-test form (a tick cannot be set on the glasses); a step carrying a cache write is refused, so since
  Phase 2 the runners send a vector's cache writes LIVE (§4), and the phone's shell drops its atlas for the
  session at the first such write.
- **Status codes:** one byte; the table grows with each op that can refuse (above).

## 4. v2 drawing ops (Phase 2) — *built 2026-09-15 (`HANDOFF.md` §60), installed 2026-09-16 (§65); T2 open; changes only with a contract bump once it passes*

Design pass `HANDOFF.md` §57, Adam's word on its eleven decisions as recommended. Every op below rides the image
lane (both lenses run it), needs the lease, needs flag bit 2 **DRAW2** armed, and inside a mode-8 batch mutates
without presenting. **The order of an op's checks is part of the contract, since the reason recorded (fields 23–25)
is:** length (1) → not in a batch (10, modes 20 and 24) → the lease (3; the check settles a lapse) → DRAW2 (9) →
the op's own (bounds 2, record 5, code 6, scratch 7, value 12, no memory 11, in the order each row below gives; the
draw ops 17/18/21/22/23 find no shadow buffer (4) before any of it). A per-lens form takes the first rect
or x on LEFT and the second on RIGHT (`FW_SIDE`). The mode byte's high bit means
"lenses differ" exactly as modes 3 and 9: the left lens takes the first rect or x, the right the second, one
payload. v1 modes 3–15 stay untouched (D8: the pipeline still diffs against upstream). Numbers are little-endian;
a rect is `l u16 · t u16 · w u16 · h u16` in pixels, unquantized, inside the panel and not empty (else 2); **a per-lens
pair is checked whole on both lenses** — both rects inside the panel and not empty, the two the same size — before either
lens takes its own, and a pair that fails is refused (2) on both, so the lenses cannot decide one message differently
(the left lens cannot report). On a mode with no per-lens form (19, 24, 23's subs 1 and 2) the high bit is ignored.
Cache offsets are **u16 in 4-byte units** (`off4`, reach 256 KiB); the phone keeps records 4-byte aligned.

| mode | payload after the mode byte | semantics |
|---|---|---|
| **17** image draw (`0x91` per-lens) | `off4 u16 · x s16 (or xL s16 · xR s16) · y s16 · options u8` | draws a **v2 image record** at (x, y); anything outside the panel or the clip is dropped, negative x and y allowed — a progressive blit or a scroll inside a tall record is a clip plus an offset; options as v1 (top nibble, bit 4 transparent, bit 5 inverse) |
| **18** string draw (`0x92`) | `font off4 u16 · x s16 (or xL · xR) · y s16 · options u8 · len u8 · bytes` | mode 14 with the **224-entry table** (codes 32..255, Latin-1, entry `code − 32`); glyphs are v1 records, advance = glyph width; bytes 1..31 = x adjust `b − 11` (the phone computes pair kerning and emits adjusts), 0 refused; the whole string validated before a pixel |
| **19** cache write v2 | `{ off4 u16 · len u16 · data }…` | mode 12 with `off4` offsets over the session's cache size (op 5); the whole list validated first, in this order: every entry's shape inside the message (1), the lease (3), DRAW2 (9), every entry inside the cache (5); a list with no data is then accepted, writes nothing and does NOT bump the generation (the handler returns before the bump — mode 12 the same; read 2026-11-09, `HANDOFF.md` §73); a list with data allocates the cache on its first write (11), is written in order as plain copies — a later entry, or a later message, may overwrite bytes written earlier, which is how a font table is patched in place — and bumps the generation once per message |
| **20** clip (`0x94`) | `rect` (or `rectL · rectR`) | only inside a batch: the v2 draws, fills and LUTs (17/18/21/22) after it in the same batch stay inside it — a later clip replaces it; the batch's end resets it (the clip is batch context on the worker's stack, so it cannot leak); outside a batch refused (10); the v1 ops and mode 23 ignore it |
| **21** fill (`0x95`) | `rect` (or pair) `· level u8` | nibble-exact fill 0..15, no fid, no zlib — the strip after a copy, a popover's hole, a background |
| **22** LUT over rect (`0x96`) | `rect` (or pair) `· lut 8 B` (16 nibbles, entry i in nibble i, the high nibble of a byte first — the packed rows' order) | every pixel p becomes lut[p]: dim, brighten, invert in place — the dim behind a deck that `POPOVER.md` verdict 3 priced at +0.5 s is ~20 B in the deck's own batch |
| **23** save-under (`0x97` for a capture) | sub 0 `[0][slot][rect (or pair)]` · sub 1 `[1][slot]` · sub 2 `[2][slot]` | four slots, 48 KiB between them; sub 0 **capture** copies the shadow's rect into the slot as tight packed rows ((w+1)/2 bytes per row, from arena 13; a capture into a used slot replaces it, the old bytes not counted against the budget); sub 1 **restore** writes it back at the captured rect (an empty slot refused, 7); sub 2 **free** (an empty slot: nothing). The length is sub 0's (11, or 19 under the high bit) or 3 for any other sub (1); then the lease (3), DRAW2 (9), sub > 2 (12), slot ≥ 4 (7), an empty slot on restore (7), the rect or pair (2), the budget (7, a pair priced from its one size), the allocation (11). Every slot is freed at every release point and by mode 11; each lens keeps its own by construction; a self-test step uses the self-test's own slots **and its own 48 KiB pool** (the live slots are not priced against a step's, and a step never frees them) |
| **24** present hint | `y0 u16 · y1 u16` | inside a batch only (10); rows inclusive, 0 ≤ y0 ≤ y1 ≤ 479 (else 2); a later hint replaces it. The batch's present transfers rows y0..y1 through the JBD4010's per-row partial entry (`+0x2C`, called from the Phase 1 refresh hook as `(0, 0, 0, y0, 640, y1)` — a Damage job's own arguments whatever job carries the refresh, since a stock job queues 576×288 and the entry sizes each row from x1; `CLAIMS.md`) instead of the full refresh (F1.7); on any other panel record the full refresh runs, and so it does **whenever the panel does not already show the whole previous frame** — the rule is that a partial refresh only ever adds its own rows. The panel counts as stale, and the next present goes whole, when: the previous Damage frame was never transferred (its refresh skipped with the panel off: its hinted rows are not this frame's); **a message that held the display gate ended without presenting** (a batch refused part-way has already changed the shadow, and a present the display queue would not take leaves the same gap); **stock content reached the framebuffer** (a stock copy, a framebuffer the copy could not use) **or a lease release point ran** (the stock compositor repaints after it); or the diagnostic overlay is drawn into the framebuffer — the frame that carries it goes whole, and so does the first one after it is hidden, whose rows still show it. Field 26 (and the presented notify's field 6) says which ran (0 full, 1 rows) and the F1.3 stamp times it, so the phone A/Bs per flush. **The rows must cover every pixel the batch changed: the panel shows nothing else until the next full refresh** — the simulator's panel keeps only the hinted rows too, so a short hint fails the oracle before it reaches glass |

**v2 image record:** `[w u16][h u16][RLE of w·h pixels]`, w 1..640, h 1..2048, the v1 token format, no row pad,
validated at draw. A glyph stays a v1 record (`[w u8][h u8]…`). **Font table v2:** 224 × `off4 u16` = 448 B.

**Control ops (sid 0x09, §3's body):** **5 CACHE_SIZE** (arg = KiB, 64..160 — modes 12/13/14 bound their records by the
first 64 KiB of whatever the cache is, so a smaller one would put those bounds past its end) sets the size the cache is allocated at
by its first write (mode 12 or 19); status 3 with no lease, 5 below 64 or over 160, 4 once the cache is
allocated (the size stands); field 18 reports the allocated size, field 19's CRC covers all of it; the size asked
for goes at every release point, whether the cache went or CACHE_KEEP kept it (the next session asks again). A
request is only that: the allocation keeps its own size, and every bound reads the allocated one. **The phone's session
size** (build C1-Q): the smaller of RIGHT's field 18 and what the start asked — a lens may carry a bigger cache from an
earlier session while the other, fresh, allocates at the ask, and only RIGHT reports — and a start asks more than the last
session's size only when both lenses are known to hold no cache — a lease lapsed on both arms by the phone's own record
of its acquires (a release is not counted: one the phone's stack took may never reach a lens) — so each lens holds at
least the session's size. **The last session's size is kept on the phone's storage across a restart of its process**
(with the ladder's stage; ruled 2026-11-19, decisions AD.1 and AH.1, read twice): before op 5 goes out the stored
value becomes the smaller of itself and the ask, after the answer the session's size, written only when it changes —
at every instant the process can end, each lens that carries a cache holds at least the stored value — and a new
process's first start, which is never known fresh, asks at most it (160 KiB for a record without the line). The v1
window addressed by modes
12/13/14 stays the first 64 KiB; a v2 record or table may lie anywhere in the allocated size. **FLAGS_SET with no
lease → status 3** (Adam's ruling), and so CACHE_SIZE. Status codes: 0 ok · 1 malformed · 2 unsupported flag · 3 no
lease · 4 cache allocated · 5 outside 64..160 KiB. **Contract version 2** (FLAGS_SET's meaning changed); DamageCaps features
bit 5 = the v2 drawing ops, bit 6 = the link edits below (the Phase 2 build answers `18 7f`).

**Refusals become readable (§1.2 for the image lane):** the dispatcher records every image-lane refusal, v1 modes
included, as telemetry fields **23** the mode byte as received · **24** reason · **25** the copy sequence at the time,
sticky until the next refusal or mode 7 sub 0. Reasons: 1 length (a message, entry or sub-message not its shape) ·
2 bounds (a rect, box, clip or row range outside its range, an empty rect, a per-lens pair not one size) · 3 no lease · 4 no shadow buffer · 5 a record,
offset or table outside the cache or malformed (a v1 write past the 64 KiB window too) · 6 a string byte that is
neither an adjust nor a glyph · 7 scratch (a slot out of range, empty on restore, over budget; the self-test's scratch
missing) · 8 a mode with no handler, or one not allowed where it sits (a nested batch, a cache write in a batch, a
non-drawing self-test step) · 9 DRAW2 not armed · 10 a clip or hint outside a batch · 11 an allocation failed · 12
a value outside its range (a fill's level, a sub-op) · 13 a zlib or RLE stream that does not decode to its size (an inflate whose state the heap would not give it reads the same way) · 14 the display was still busy with the previous frame when the gate came free: the message is dropped whole and nothing of it reaches the shadow; on a C1 build also a message that must claim the engine's busy word and cannot — a cache write (12, 19, 25), a mode 26, a live mode 6 over an open slot (§5.11; on a healthy boot it does not happen: the copy hook never blocks while it holds the word; a word left held is §5.9's survival case). Later reasons: 15 and 16 (§5.8), 17 and 18 (§6.8), 19 a fire whose
close set holds an owning instance (§7.3). The
v1 modes' order as built (upstream's checks, each now recording its reason): mode 12 checks each entry's shape (1) and
the 64 KiB window (5) entry by entry, accepts a list with no data, then the lease (3) and the allocation (11); modes 13,
14 and 15: no shadow (4) → the header's length (1) → the lease (3) → the string's own length (1; 14 and 15) → the table
or font (5) → byte by byte, a code (6) or a glyph record (5) — mode 15 reads every code of the string first and only then
every glyph, so a glyph refusal there follows all of its code refusals; modes 3, 6 and 9 need no lease — 3: length (1; under 3 bytes it is the same check mode 6 fails, before anything else) → the
boxes (2) → a duplicate fid skipped unrecorded → no shadow (4) → the stream (13); 6: under 3 bytes, recorded
as length (1) on the way to the BMP path and before the fid ring is touched → no shadow (4) → the stream (13); 9: length (1) → sizes and bounds (2) → no
shadow (4) — its length check is "at least": a message longer than its one or two rect sets is accepted and the bytes
after them are not read. Mode 16: alone (1) · a begin without the lease (3), whose scratch allocation fails (11) or that a release
point ended (7) · an unknown sub (12) · a step shorter than 3 (1), without the lease (3), without a begin (7), carrying
what a step may not (8), then its message's own reason. Mode 10 (upstream's compass) needs no lease: no argument (1),
then an argument other than 0 (stop) or 1 (start) (12). Mode 8's own checks each record length (1): a batch over
153,718 B (`Geometry.MODE8_MAX`), no count byte, and a sub-message whose 2-byte length is 0 or whose header or bytes run
past the message (the sub-messages before it have already applied); bytes after the last counted sub-message are not
read, and a batch counting 0 sub-messages is accepted and presents. A batch is not all-or-nothing: it records its own structural
refusals (1/8), a refused sub-message ends it and leaves that sub-message's record standing, the sub-messages before
it have already changed the shadow, and nothing presents until the next present; a mode this build has no handler for records 8, then the stock BMP path runs as before; after such a message at the top
level the direct-frame mark (`direct_active`) is clear, so the next refresh takes the stock path though the lease is live —
measured on the host build of the fork's C (the panel after the next refresh is §9's stock pattern, CRC `cb00284c`, in the
differential fuzz's files 9602, 9920 and 9941); what the glasses' own stock path does to the mark, a `B` message and such a
sub-message inside a batch are not read, and the shell sends none of them. A duplicate
fid stays a silent skip (v1). Field **26** is the last Damage transfer's path (0 full, 1 rows). The ack still precedes
the decode, so the shell reads them at its next telemetry read and journals a `glass` refusal note. The DWT µs figures
are calibrated against one OS tick and read ~2.4 % low (§3's tick note).

**Budget (arena 13, measured 2026-09-15: 322 KiB free with the 64 KiB cache and the shadow up).** The
self-test's OWN 48 KiB save-under pool is priced beside the live one (§4's mode-23 row says each set has
its own), so a build running a step with both pools full wants 48 KiB more than the rows below — a
refusal with reason 11, never a write past anything (2026-09-15, the third review). A cache 160 KiB +
save-under 48 KiB → 178 KiB free in daily use, the self-test's 150 KiB scratch fits with both allocated; B 192 + 48 →
146 free, the self-test fits only if `begin` frees the pool; C 256 + 32 → 98 free, the self-test cannot run with the
cache up. Sizing input: a Reader page as a v2 record ≈ 22 KB raw RLE (modeled from the 1× render), two resident pages +
nine fonts (~50 KB) + icons (16 KB) ≈ 110 KB; a 640×150 band under a deck is 48,000 B. Phases 3 and 7 re-budget
from the same 322 KiB.

**The phone side (built 2026-09-15 evening, `HANDOFF.md` §60; gated on DamageCaps bit 5 with DRAW2 in force):**
the transport's start takes the cache size (op 5, 160 KiB; up to 256 KiB at ladder stage 2 and above on a riders
build, §5.8) and arms DRAW2 before the shell paints; the atlas is a
v2 layout over that size (records 4-byte aligned, 224-entry tables with Latin-1 glyphs, icons as v2 records,
mode-19 chunks); **since `HANDOFF.md` §73 a table names real glyphs only for the characters its face
has drawn, plus the digits, the space and — for running text — the capitals (`CachedText.codesFor`)** — every other entry names one shared tofu record, and the phone never sends a string holding an
unpacked code — **and a face gains glyphs in place**: one mode-19 message (more when the new records exceed a chunk; the table's units ride in the last) appends the new records at the end of the
packed bytes and rewrites the 4-byte units of the table that hold their entries (on contract 1, mode 12 rewrites
the 2-byte entries themselves, at byte offsets); the compositor ships a rect of cached text on a depth plane as one stereo base delta at each
lens's box plus the draws placed per lens by modes 17/18 — no widening, no `CopyPair`, no context retry, so the
`edge` and context-caused `proof` misses go; a black box is a mode-21 fill (no fid); a reseed (the height switch,
the exclusive exit, a font-scale relayout) is a whole-panel fill plus the diff's draws, never a keyframe; a flush
whose changed rows span at most 240 carries a mode-24 hint (the model keeps only the hinted rows on its panel, so
a short hint fails the oracle); kerning is the platform's pair measure as adjust bytes (Android; AWT none); the
`present` records carry the path and `tools/journal_report.py` splits the transfer by it. DRAW2 is the session's, not
the wish's: a hold-back that catches it keeps it off at later starts until a hand-set flag set asks for bit 2 (the
session then draws with v1 shapes over a 64 KiB atlas), a lease that ends drops it from the link state at once and, on a
Damage build, the shell rebuilds the session to arm it again, and an atlas of the other contract is never drawn from
(2026-09-15 review, `HANDOFF.md` §61). **Page staging (built 2026-09-16, `HANDOFF.md` §66; no wire change):** the top
64 KiB of the session's cache — 32 KiB on a 256 KiB session with BIND in force, Main's own 128 KiB region below it
(§6.9; `CfwModes.STAGE_RESERVE_BOUND`, `MAIN_REGION`) — is a reserve the atlas never lays out over; the focused document's next and previous
strips go there as v2 image records (mode 19, 3,064 B messages, off the gesture path), are proven by field 17 — the
phone counts its acked non-empty writes and a reading must show exactly that many bumps — and a notch then ships
one mode-17 pair under a mode-20 clip (and a clip reset) instead of the strip's pixels.

**Vectors (the v2 set, built; expectations from the C, the simulator equal on every step):** `v2-perlens` (17/18
with two x's, negative x and y) · `v2-image16` (300×300 and 640×600 records across the 64 KiB line in a 160 KiB
cache, clipped four ways, one wholly off the panel) · `v2-clip` (a clip's scope, its end with the batch, refused
outside one, per-lens, past the panel, a later clip winning) · `v2-fill` (odd edges, per-lens, the last cell, a bad
level, past the panel, empty) · `v2-lut` (dim, invert, brighten, per-lens, past the bottom, under a clip) ·
`v2-saveunder` (19 steps: capture, draw over, restore, per-lens, free, every refusal, the budget's edges) · `v2-font224`
(both halves of the table, adjusts −10 and +20, a 0 byte, a zero record, a table past the cache, an empty string) ·
`v2-cachesize` (op 5's statuses, a write and draw past 64 KiB, the v1 window unchanged, the size gone with a fresh
lease) · `v2-refusals` (a reason per step, v1 modes among them, the record sticky) · `v2-flags` (no lease 3, unarmed 9,
armed, disarmed, with PROBE, released, a fresh lease) · `v2-hint` (rows, the whole panel, y0 > y1, past the panel, a
later hint winning; the partial path itself is `test_damage_ext.py`'s, against the shim's JBD4010 and A6N-G records) ·
`v2-edges` (the Phase 2 review, 2026-09-15: transparency tested on the source, records one column and one row too big, a
refused write leaving its good entry unwritten, per-lens pairs refused whole on both lenses, the save-under pool's exact
edge, a refused capture keeping its slot, a restore and a v1 copy ignoring the clip, length before batch, the high bit
ignored on 24/23/19) · `v2-lifecycle` (`[16]` alone, op 5 below 64 KiB, DRAW2 before bounds and records, mode 19's lease
and empty list, the size asked for gone under a latched CACHE_KEEP, the slots freed by a release and by mode 11, mode 7
sub 0 clearing the record) · `v2-tablepatch` (`HANDOFF.md` §73, 11 steps: a 224-entry table whose unpacked entries
all name one tofu record; one message that appends a record and rewrites the unit holding its entry and its
neighbour's; a patch with nothing appended, naming a record already there; the table's last entry, code 255; per-lens
draws; a two-entry message whose last entry leaves the cache refused whole, the table entry before it not applied) ·
`v2-shape` (2026-11-12, the vector pass: 29 steps — each v2 op's length a byte long or a byte short, the per-lens forms
under the high bit, mode 23's capture rect past the panel, empty and a pair of two sizes, mode 24's length before the
batch, a zero glyph record refusing a string before any glyph is drawn, mode 19's whole list checked before a byte is
written) · `v2-window` (the vector pass, 3 steps: mode 14's table at the last offset the v1 window admits in a 128 KiB
cache, and one byte later refused).
A step's expectation now carries `ref` = [mode, reason, sequence, status] beside the CRCs and return codes. The
self-test form runs every drawing vector (v1-cache too): a cache write is sent live, the control ops before the begin,
a vector that releases the lease has none, and the refusal's sequence (the live count) is not compared.

**The link (in Phase 2's candidate — Adam, 2026-09-15, trusting upstream's public release; `HANDOFF.md` §58):**
three in-place edits ported from g2flash `c63710c`: the startup "Set Local Feature" command's byte 1 `0x7c` → `0x7d`
(link-layer feature bit 8, LE 2M PHY; our site `0x004B4C92`), both fast profile records to min = max = 6 (7.5 ms),
latency 0 (`0x00784EB4`, `0x00784EC4`), and the 0xA4 slow request bound to the fast record (pool word `0x004786C8` →
`0x00784EB0`). DamageCaps features bit 6 says so; the phone then requests 2M at connect and journals the grant and
the parameters. Not a wire op. Measured by ms/KB, a capture (`research/perevent.py`), the battery and the earbud's
A2DP margin; upstream measured ~41 KiB/s on his phone.

> **Standing of §5 and §6 (2026-11-13).** Written to contract form by one writer from `MOTION.md` §6 as Adam ruled it
> that day, with new instruction-level reads; **not yet challenged by a second reader** — that challenge is the
> design pass of the flash each section belongs to (`CLAUDE.md`, the protocol), together with the reads each section
> marks as blocking. Three calls are Adam's before those flashes and are not taken here: the second flash's input
> hook runs on every touch from the start (`FORK.md` §3.1 read as "an event loop is not a boot path", as Phase 2 read
> it — or not); the first flash's link item is a new call site on the connection path (carried, or left out); a
> local gesture the phone rejects returns to its place about one round trip after it showed. The local-latency
> target the second flash is judged against (`FORK.md` D7) is not among his rulings yet.
> **§5 since then:** challenged 2026-11-14 (`HANDOFF.md` §81) and built by C1, whose rulings are written into it
> (2026-11-17). The link item is left out of C1 (the lead's recommendation in §81, which Adam's "continue" followed).

## 5. v2 motion programs (the first flash, C1) — *contract 2026-11-13, from `MOTION.md` §6 as ruled; built with C1, its rulings written in 2026-11-17; flashed on both lenses 2026-11-18 (`HANDOFF.md` §88)*

Grades as `CLAIMS.md`: **V** read (instruction level or the decompile of bytes that hash SAME, `fwread.py sha`), **M**
measured on Adam's pair, **I** inferred, **U** unknown. "Read 11-13" = `research/fwread.py` this sitting. A tag such as
(R1.4) or (A.9) names the build's ruling that filled the gap: `C1-R1-decisions.md` … `C1-R6-decisions.md` and
`C1-decisions.md` §A (A.n), with the stage reports, in the gitignored `private/build068/` ("the meeting's row n" is
`C1-meeting.md` §3, accepted by R1 §C). `REPLAN.md`'s own R-numbers are cited with its name.

### 5.1 What C1 carries, and what it does not

- **The engine** (§5.2–§5.8): image mode 26 (play, retarget, close), program records in the texture cache, the verbs
  FILL · DRAW (a cached record or the area's own pixels, moved per lens, its brightness ramped) · REVEAL (wipe or
  slide-in from an edge) · WAIT, two built-in eases plus uploaded tables, flag bit 3 ENGINE, the notify field 114,
  telemetry 30–34. "Move a rect per lens" (A1) is DRAW from the area's own pixels (`self`); no separate code.
- **The riders (§5.9):** op 5 up to 256 KiB · telemetry 27–29, the largest free block per arena · mode 25, the deflated
  cache write (flag bit 5 ZWRITE) · the fork's three owed items: the cache pointer released by one exchange, the
  context-survival check, the stock "already fast" link test replaced (the last is not in C1, below).
- **Not in C1:** the vertical-scale draw (A2 → C2, §6.6) · a horizontal-scale op (A3: a card flip is three cached
  images swapped) · any op for fading content that is not cached (B1; a cached fade is DRAW's ramp) · dimming behind
  a popover (B2: mode 22 as built) · banners (B3) · anything that moves on its own (B4, B5; C1 "motion answers input"
  is the phone's policy, not a firmware rule) · Phase 5's cells (only if W4/W5 says they pay, `REPLAN.md` R7).
- **Patch sites:** the engine adds **none** (it renders inside the inherited copy hook, `display_copy_hook`, and runs
  a thread of its own, created at the first accepted PLAY — not on a boot path). The copy hook itself runs from boot
  on every stock refresh: the engine's code in it is reached only past peek's checks with an instance open (which
  needs ENGINE armed), and the hook's stock path stays a tail call (§5.2). **C1 leaves the link item out**: its
  candidate's site list is the installed build's, with none new, and it reports features `0x1ff` (bit 9 unset). As
  designed, the link test is **one new site**: the call
  at `0x004774AE` (in `FUN_0047720C`'s 0xA3 branch) to `FUN_00476DB8`, whose test is at `0x00476F4E` (§5.9, V) — on
  the connection path, after the link is up and (I) before a session's first Damage message, and **unflagged**, like
  Phase 2's three link edits (`REPLAN.md` §5's C1 row, ruled with R6). Contract version stays 2 (§0: added ops and
  bits do not bump it); DamageCaps bit 7 ENGINE, bit 8 the riders, bit 9 the link test.

### 5.2 Where the engine runs (decided at instruction level as far as the image allows)

| fact | grade, basis |
|---|---|
| Every osTimer callback runs on the FreeRTOS timer task "Tmr Svc", priority 54, stack depth 0x1000 **words** (16 KiB). The engine uses no osTimer (Decision, below) | V: `FUN_0047E674` creates it at `0x0047E6B6` (`xTaskCreateStatic`; priority `0x36` at `0x0047E6A6`, name `0x0078EBCC`, depth from `FUN_004D3610`) |
| The display task `FUN_00473C44` ("displaydrv_mgr_task") runs at priority 45, stack 0x800 | V: attr `0x0075381C`, created at `0x00473962` |
| The input handler and the image worker's thread "ui_task" (`FUN_004437E0`) runs at priority 44, stack 0xC000, queue 96 × 12 B | V: attr `0x0075378C`, created at `0x00444842`; queue `FUN_00449A32(0x60, 0xC)` in `FUN_00444720` |
| The image worker runs on the ui_task | I (strong): the deferred consumer (`0x00496A0E`, in `FUN_00496544`) is called only from `0x004E16EC`, kind 3 of `FUN_004E1490`, the UI handler of registry entry `0x006A4520` {0xE0, data `0x004E1193`, UI `0x004E1491`}; the ui_task runs the registry's UI handlers (`research/fork-reads-2026-09-13.md` R0.5) |
| The display gate (`*0x0047390C` = `0x200746BC`, its only literal) is a binary semaphore — created by `0x00441636(1, 0, 3)` at `0x004738B2` and given once at `0x004738D8` — with no owner: any task may give it. It is held by whoever queues a type-3 refresh and given by the display task after the copy hook (`0x00473C92`, before the panel-on test at `0x00473C96`). Its takers are the worker (register call), the LVGL flush `FUN_004736F4` (`0x00473742`, paired with its own give at `0x00473752`; `0x00473762`, left held over a put whose failure it ignores) and three offset setters (`0x0046C98A`, `0x0046C9B0`, `0x0046C9F4`) — not the EvenHub container teardown. **The type-6 path gives it with no take:** a periodic osTimer (2,000 ticks while the panel is on: created `0x00473AE2`, started `0x00473B40`, stopped `0x00473B4E`) queues type 6 (`0x00473B54`); the display task runs the panel's status check (`FUN_004CA5BE(1)`, the record's `+0x30`) and, when it returns 0 (JBD4010: after "status is abnormal, recovery"; or no panel record), the copy hook and a give (`0x00473D68`, `0x00473D6C`) — the hook runs with nobody holding the gate. **The gate does not exclude the hook.** | V 2026-11-14 for every site named (the semaphore type by shape: I); I for the teardown (none of them is on it); how often the recovery path runs on his pair: U |
| `FUN_0047381E` takes the gate through `FUN_00441C44(*[0x0047390C], 1000)`, only logs a failure and returns no usable value (`pop {r0,pc}`); it logs and skips a null handle, but `FUN_00441C44` itself on a null handle raises BASEPRI to 0x30 (`FUN_005FA0A4`), stores to `0xFFFFFFFF` and branches to itself; it returns 1 when it took the gate, 0 otherwise (`0x00441D66`, `0x00441D6E`; V 2026-11-15). `FUN_00474066` queues a 36-B type-3 message through `FUN_00449ABE` with a 1,000-tick put and returns −1 on failure; the LVGL flush ignores that result (`0x0047377A`), so a full display queue can leave the gate held with nothing queued. The display queue is 96 × 36 B | V 2026-11-14 (`0x00473842`; `0x00441C52`–`0x00441C5E`; `0x0047409E`–`0x004740AA`; `0x00473A0A`) |
| CMSIS-RTOS2 wrappers: osThreadNew `0x004490E2` (static control block ≥ 0x70 B; `stack_size` in bytes, passed on as words), osTimerNew `0x004493B0` (periodic iff type ≠ 0; mallocs an 8-B callback record unless `cb_size` ≥ 0x34), osTimerStart `0x00449498` (no wait; −3 when the timer task's command queue is full, −4 for a zero period), osTimerStop `0x004494D8`, osEventFlagsNew `0x00449590` (static ≥ 0x20 B), Set `0x004495E4` (from a task it sets the bits directly, `0x00449638` → `0x0047ED76`; only the ISR form goes through the timer queue), Wait `0x0044969C` (the fourth argument is the wait in ticks; −2 when it expires with a non-zero wait, −3 with a wait of 0, −4 for a null id or a flag above bit 23: `0x004496A6`–`0x00449716`); the gate's give `FUN_0047386A` from a task is `xQueueGenericSend` with a wait of 0 (`0x0047389A`–`0x004738A2`) | V (shapes, SAME; the additions at instruction level 2026-11-14 and 11-15); I (names). Upstream's `seq_tick` uses the timer four on glass |
| The display task's frame at the copy call is 56 B (`push {r4,lr}; sub sp,#0x30`; the task entry is `FUN_00473C44` itself). The installed hook's frame is 152 B (9 registers pushed + `0x74`); its stock path is a tail call (`add sp,#0x74; pop.w {…,lr}; bx r0` to `0x0046CA15`); its one in-frame stock copy is the `fb == 0` path. On the C1 candidate the hook's frame is 40 B (`cfw_draw_flags` out of line, 144 B, counted on the direct path) | V (stock image; the installed image `48172b62…`, disassembled read-only, 2026-11-14); the candidate's by `tools/verify.py` step 7 |
| The stock copy's deepest static chain is ≈ 1,512 B (through an 832-B log formatter, `FUN_0044D25C`, on an error path); with ≈ 210 B of exception and context frames, today's worst on the display task is ≈ 1.78 KiB of its 2 KiB | I (a static walk of BL and tail branches; `blx` through registers not followed; the frames modeled) |

**Decision.** The engine draws only on the display task, inside the copy hook, and only the image worker writes the
shadow, as today (the container's buffer is freed and rebuilt without the gate: I, above). Per lens: one event-flags
object and one **engine thread** (priority 44; 2 KiB stack — its static worst with the stock code it calls walked (the
give's error-path logger) is 1,248 B, 1,458 B with the exception frame, of 2,040 usable (I; a build check, §5.10);
both control blocks and the stack inside the context, so nothing is allocated, and creation from
static memory cannot fail for memory; a null handle still refuses that PLAY, 11), created flags first, then the thread,
by the first accepted PLAY or bound fire of a boot, never deleted. **No osTimer: the thread is its own tick.** It waits
on its flag (`osEventFlagsWait(flags, bit, osFlagsWaitAny, w)`: the fourth argument is the wait in OS ticks, the tick
`FW_MS_TICK` reads — `xTickCount`, V) with w planned at every wake from each drawing instance's t0, P, T and **d, the
last step the hook drew** (written by the hook under the engine word, read here without it; a slot whose P reads outside
16..128 is skipped, and one with d ≥ T has nothing left to draw and gives no due time). With
`k = min(T, 1 + ⌊(now − t0) / P⌋)`, `now − t0` an unsigned 32-bit difference (the tick wraps
after ≈ 48.5 days), an instance with k > d is **due now**; otherwise its next due time is `t0 + d·P`, never past step T.
*(C3, §7.7: on a bit-11 build a slot whose t0 is ahead of now — `(int32_t)(now − t0) < 0` — has nothing due and its
due time is t0; after t0, a slot that waits on a PLAY-AFTER's recorded instance has nothing due and its due time is now
plus its own P. Only PLAY-AFTER makes such a slot; with none, the rule changes nothing. The plan's wait stays the
earliest due time over all slots, a waiting slot's included — §7.7 states what W is then.)*
When one is due now and no engine refresh is outstanding, the thread tries the gate and queues (below), then plans
again and waits that plan's w — one refresh per wake (R1.13) *(C3, §7.10: on a bit-11 build with EFFECTS armed, when
the present that followed the put drew a step and the second plan finds every due slot exactly one step late with
nothing outstanding, the wait is 1 tick instead of one period; with EFFECTS clear the wait is this paragraph's)*; when
one is due now but a refresh is still outstanding,
or the try or the put failed, w is one period (the smallest P among the due instances); otherwise
`w = max(1, (int32_t)(due − now))` over the earliest due time — signed, so a time already passed gives one tick,
never a wait of 0 nor one of ≈ 2³² ticks (a guard only: k > d is tested first); with nothing drawing,
`osWaitForever`. A thread whose context the survival check has since refused also waits without limit (R1.13). The
wait's expiry is the scheduled step (pacing), not a bound on an operation: nothing is given up when it expires, and
step T stays due until the hook draws it. A set that lands between the plan and the wait stays in the
flag and ends the wait at once (the bits are tested before blocking, V `0x0047EC6A`). A PLAY, RETARGET or bound fire
sets the flag after it opens its instance (from a task the set cannot fail on a queue: V, above), so the thread replans
whether or not that message's own present was queued. On a wake with a step due, the thread checks the gate handle
(`*0x0047390C`) is not null (a null handle is a failed try), tries the gate with `FUN_00441C44(h, 0)` (wait 0: a
try) and reads the result, then queues
a type-3 refresh **with no direct job** through `FUN_00474066` (its 1,000-tick put is stock's, inherited as the worker
inherits it). A try that fails, or a put that fails (the gate given back), is a fold, counted (33), and the next wait is
one period. The copy hook draws each drawing instance's due step into the framebuffer (§5.3) **only when it wins the
engine's busy word** (§5.11). The display gate does not exclude the hook — the type-6 recovery redraw runs it with
nobody holding the gate (V, above) — so the ui_task and the hook claim that word by a compare-exchange from IDLE before
they write or read what the hook reads (the instance table, the cache pointer, cache bytes an open instance reads), and
a release point decides against it inside a short masked section (§5.11); the ui_task lets it down **before** it queues
any present (else that present's hook would fold and show END mid-motion) and on every exit; the hook, finding the word
held, folds the step (clearing the outstanding mark) and never waits, and it never blocks while it holds the word (no
send, no allocation, no free inside it). The engine's drawing, its claim and its deferred settlement are one `noinline`
function reached from the hook's direct and preserve paths, and for the flip (§5.3) from its stock path, returning
before the stock copy; the hook's stock path stays a tail call and its frame stays within the room its in-frame stock
copy leaves (V for today's 152 B; a build check, §5.10). The display task's whole stack is 0x800 B (V): the engine
path's depth is bounded and checked at build.

### 5.3 The tick

- **Time base:** the OS tick, 1.024 per ms (M, §3). Each instance carries its own period **P in OS ticks, 16..128**
  (≈ 64 Hz .. 8 Hz), from its PLAY; A4's 30 Hz is **P = 34** (33.2 ms), a phone constant moved at the feel session.
- **Steps:** an instance of T steps — T = its longest track's total of segment steps, WAIT included, 1..255 after
  substitution (a longer total is refused, 12) — has step k due at `t0 + (k−1)·P`, t0 = the OS tick at which this lens
  handled the PLAY. **Step 1 is drawn by the PLAY's own present** *(C3: not by a PLAY-AFTER's while its t0 is ahead or it
waits, §7.7)*. At every present while an instance draws — an engine
  refresh or any phone frame — the copy hook draws `k = min(T, 1 + ⌊(now − t0) / P⌋)`: on the direct path whenever an
  instance draws (k ≤ d again, since the phone frame's copy covered it — *C3: not an owning instance, whose owned rect is
not copied: it draws only at k > d, §7.3; and a slot with nothing due and nothing drawn yet, a PLAY-AFTER's whose t0 is
ahead or that waits, is not drawn on any path, §7.7*), on the preserve path only when k > d; steps
  passed over are **folded** (not drawn, counted); step T is always drawn (a fold of step T leaves it due). The hook
  arms nothing; it records d, the last step it drew, which the thread plans from (§5.2); a PLAY or RETARGET sets d = 0
  with t0. **A present on the hook's stock path** (no live lease, `direct_active` 0, a failed copy — and a phone frame on
  the direct path with the lease lapsed, whose refresh goes whole, R1.20) draws no step and turns every drawing instance
  done, with no notify, before the stock copy — the tail call, or on the `fb == 0` path the in-frame copy — so nothing
  plans a step that cannot be drawn. The flip claims the engine word; when the word is held it is left to the next
  present (the thread's next wake queues one) or to the release point; a phone frame whose hook loses the claim on the
  direct path goes whole (R1.13). With no context it costs nothing (the hook's existing `ctx` test); with a context and
  no PLAY accepted this boot, one load and compare; after the first, the outstanding mark's store and four loads per
  present (R1.13).
- **Overrun:** nothing queues. At most one engine refresh is outstanding (the flag coalesces; the thread queues only
  when none is pending; the copy hook clears the mark). A slow present folds the next step; so does a present whose hook
  finds the engine word held (that present still clears the outstanding mark); the end time holds.
- **What a present costs (M):** a full transfer 2.0 ms median / 5.3 p90 (Phase 1 build, n = 2,996, `HANDOFF.md` §65)
  and 4.4 ms median / 8.5 max (Phase 2 first light, n = 28); the copy 0.55–0.63 ms; a partial ≈ 1.6 ms + 66 µs/row.
  **The step's own drawing time** (field 34; U until C1's flash, M since, `CLAIMS.md`: 3.2–17.6 ms at the largest step
  of C1's four test programs at P = 34, none folded; 37.2–39.4 ms for Main's whole list at height 352, §6.9): it, not
  the panel, sets the floor under P. At P = 34 the panel
  path uses ≈ 3–5 ms of 33 (from the measured parts). **It has no bound in the firmware (R2 A-N4):** one nibble write
  per pixel of each track's area, two passes for a `self` backdrop under a `self` DRAW, on the display task at priority
  45; a step longer than P leaves the ui_task (44) only the transfer gaps, so phone messages wait, a CLOSE among them.
  The phone chooses P and the areas from field 34.
- **Refresh rules:** a present that draws a step goes whole (a mode-24 hint is ignored for it). The **panel-stale
  mark** (§4) is set by the present that draws an instance's last step (A.12), so the next present goes whole, and by
  every close of an open instance — a CLOSE, a PLAY's own closes, a live mode 6's closes, a cache write's close-on-meet
  (R1.1, R2 B-N13) — so the present of that message goes whole. `v3-play` pins the preserve path's last-step mark and
  `v3-rulings3` step 5 the direct path's. Engine refreshes are not stamped as
  Damage frames: fields 15/16 and the presented notify (113) ignore them; field 32 counts them.
- **Both lenses:** the PLAY rides the image lane; each lens runs it in its own deferred handler (RIGHT emits the
  completion both run on, `CLAIMS.md`), so t0 differs between the lenses by the deferred path's own inter-lens delay
  (U: the UART rate is unread; sub-millisecond is modeled only) plus each lens's scheduling. Nothing else is added:
  each lens then runs on its own clock (the drift over 255 steps is I, negligible). `MOTION.md` §6 row C2's "no visible
  mismatch" is judged by eye at the feel session and by the 240 fps video (`FORK.md` M0.2); LEFT cannot report.

### 5.4 Program records (in the texture cache; uploaded by mode 19 or 25)

A program is a record at a 4-byte-aligned offset: uploaded, chunked and proven (field 17) exactly as atlas records
are, sharing the cache's budget. Little-endian; s16 coordinates; a per-lens pair as §4.

| part | bytes | fields |
|---|---|---|
| header | 4 | `version u8 = 1 · tracks u8 (1..8) · length u16` (the whole record; parsing must end exactly there) |
| track | 12 or 20, then its segments | `segments u8 (1..8) · backdrop u8 (0..15 a level · 0x20 self · 0xFF none) · perLens u8 (0/1) · 0 · area rect (8) or pair (16)` |
| segment | 32 | `verb u8 (0 WAIT · 1 FILL · 2 DRAW · 3 REVEAL) · steps u8 (1..255) · ease u8 (0 linear · 1 ease-out · 2 table) · kind u8 · src u16 · xL s16 · xR s16 · y s16 · dxL s16 · dxR s16 · dy s16 · lvl0 u8 · lvl1 u8 · opt u8 · 0 · table u16 · h0 u16 · h1 u16 · anchor u8 · 0 · pref0 u8 · pref1 u8` |
| easing table | 2 + 2n | `n u8 (1..255) · 0 · E[1..n] s16`, E[n] = 4096 |
| header, version 2 (C3) | 8 | `version u8 = 2 · tracks u8 · length u16 · flags u8 (bit 0 OWN, bit 1 LAND) · 0 u8 · 0 u16` — a version-2 record is malformed (5) unless EFFECTS is armed; §7.2 |
| segment, version 2 (C3) | 40 | the 32 B above, then `w0 u16 · w1 u16 · aux0 u16 · aux1 u16`; verbs 4 PIECES · 5 SHRINK · 6 GLYPHS, source kind 4 `new`, backdrop 0x21 `new`, pref fields 14–17: §7.2 |

- **kind / src:** FILL — kind is the level (0..15). DRAW — kind 0 a v2 image record at `src` (off4) · 2 `self`. REVEAL —
  0 a record · 2 `self` · 3 a solid level `src` (0..15) of width dxL and height dy (dxL on both lenses, a per-lens
  track too: R1.20). `self` = this track's area as it was in the shadow when the PLAY ran, captured then, per lens, as
  tight packed rows ((w+1)/2 bytes per row, high nibble first) **into the cache at the PLAY's `cap` offset** — only a
  track whose backdrop or any segment is `self` has a capture; the captures lie back to back in track order, each
  starting 4-byte aligned, and the capture range is `[cap·4, the end of the last)` (A.5). Nothing is allocated for a
  capture; its size is bounded by the cache space the phone reserves for it (a 640-wide band is 320 B a row), and
  LEFT's capture bytes differ from RIGHT's wherever the two shadows do. Capture bytes are per lens: the phone never names a region a capture has written as a program, record or table until it
  rewrites that region (the lenses would walk different bytes and could decide one message apart, which LEFT cannot
  report). A capture is not counted in field 17 (the generation counts the phone's write messages) and is covered by
  RIGHT's field-19 CRC, which the model computes from its RIGHT copy. Non-per-lens tracks use xL/dxL on both lenses.
  **h0, h1, anchor must be 0 in C1** (§6.6 gives them meaning). **A field a verb does not use is ignored** (WAIT's
  kind, src and coordinates; FILL's src; lvl0/lvl1 off DRAW; xR/dxR on a track that is not per-lens; a pref without
  bit 7), but the zeros §5.5 requires still bind (the meeting's row 5).
- **Eases:** `ease` is checked on every segment (0..2, else 5); **ease 2 names a table whatever the verb** — walked (5)
  and in the first read range — though a FILL or WAIT uses no eased value (R1.3). E[0] = 0 always. Linear
  `E[j] = ⌊4096·j / n⌋`; ease-out `E[j] = 4096 − ⌊4096·(n−j)² / n²⌋` (u32 arithmetic, no overflow at n ≤ 255); table:
  the record at `table` (off4), whose n must equal the segment's steps (else 5). An eased value:
  `v(j) = v0 + ((D · E[j] + 2048) >> 12)` on a signed 32-bit product that wraps at 32 bits, `>>` arithmetic, so
  `v(n) = v0 + D` exactly. Bounces and overshoot are uploaded tables (E may leave 0..4096).
- **Parameters:** a PLAY carries P0..P3 (s16). `pref` bit 7 = used, bits 0–1 = which parameter, bits 2–6 = the field
  it replaces: 0 src · 1 xL · 2 xR · 3 xL and xR · 4 y · 5 dxL · 6 dxR · 7 dxL and dxR · 8 dy · 9 lvl0 · 10 lvl1 ·
  11 h0 · 12 h1 · 13 steps (u8 fields take the low byte; every check runs after substitution); in a version-2 record
  also 14 w0 · 15 w1 · 16 aux0 · 17 aux1 (u16 fields take the whole value; a field above 13 in a version-1 record and
  above 17 in a version-2 record is 5, §7.2).
- **Per step, per track:** a track paints **its whole area at every step 1..T**: first its backdrop (a level fill;
  `self` = the capture; none = nothing), then its segment's state, clipped to the area. A track holds the state it
  reached: before its first non-WAIT segment, that segment's state at j = 0; after a segment, its final state; tracks
  shorter than T hold to the end. Tracks paint in order; instances in slot order (0..3).
  - DRAW at local step j: the source at `(x + off(dx), y + off(dy))` (per lens), options = `(opt & 0x30) | lvl(j)`
    with `lvl(j)` eased from lvl0 to lvl1 — the v1 LUT (§2: level in bits 0–3, bit 4 transparent tested on the
    source, bit 5 inverse) applies to records and `self` alike.
  - REVEAL: extent `e(j)` eased from 0 to F (F = the source's height for edge 0 top / 1 bottom, its width for
    2 left / 3 right; `opt` bits 0–1 edge, bit 2 slide; bits 3–7 must be 0, else 5). The source is drawn as stored —
    no level, no LUT; lvl0 and lvl1 are not read (the meeting's row 6). Wipe: the source at rest (x, y), visible only
    in the e rows or columns at that edge of its rect. Slide: the source moved in from the edge by F − e (top: drawn at
    y − (F − e), visible [y, y + e); bottom: at y + (F − e), visible [y + F − e, y + F); left and right alike).
  - FILL: the area filled with its level.
- **The declared end state END(prog, P)** = every track's state at step T painted in track order. It is defined by
  the record and the parameters; the phone does not send it. In §4's vocabulary it is a fill (mode 21) per level
  backdrop, then per DRAW a mode-17 draw of the record (or of the capture) at its final position and level under a
  mode-20 clip of the area (for `self`, the capture bytes, which the model writes into its per-lens copy of the cache
  at `cap` as the lens does), per REVEAL the whole source at rest — so the phone's model applies exactly these ops.

### 5.5 Mode 26 — motion control (image lane; both lenses run it; takes the display gate)

`[26][sub]…`; allowed alone or as a mode-8 sub-message; refused inside a self-test step (8), at the step's top level or
in a batch the step carries. The mode byte's high bit is ignored; a sub byte of 3..255 (0x80 included) is an unknown
sub (R1.8). **Inside a batch or a self-test step the container's own list decides first, whatever the message's length
(R1.4):** a message the batch does not allow (a nested batch, 12, 19, 25) is refused 8 with the batch's byte; one the
step does not allow (25, 26) 8 with the message's own byte — so is a 26 that a batch inside a step carries (R6 B6-1;
`v3-rulings3` step 1), while a 25 there meets the batch's list first (8, the batch's byte). The check orders below and
in §5.9 start at a message reached alone or admitted by its container.

| sub | payload after `[26][sub]` | what it does |
|---|---|---|
| 0 PLAY | `slot u8 (0..3) · period u8 (16..128) · prog u16 (off4) · tag u16 · cap u16 (off4; read only for a track whose backdrop or any segment is `self`) · P0..P3 s16` (16 B) | closes the slot's instance, every open instance whose areas meet this one's, and every open instance whose read ranges meet the capture range (one pass, in slot order: R1.20); writes the `self` captures into the cache at `cap`; **writes END into the shadow**; keeps the CRC; opens the instance and sets the engine's flag; step 1 drawn by this message's present |
| 1 RETARGET | `slot u8 · P0..P3 s16` (9 B) | for an open instance (drawing or done): writes END(prog, new P) into the shadow; restarts the instance at step 1 now, each moving segment from the state this lens last drew (with nothing drawn yet, each track's start state: its first non-WAIT segment at j = 0 under the old parameters, A.13) to the new final state; a track with a leading WAIT runs the WAIT's steps again holding that state, then moves from it (R1.2); on this restart path a level is clamped to 0..15 and an extent to 0..F, so an overshoot never wraps (R1.10; the extent's lower clamp is reached by no input the checks accept, R3.1, and stays a guard); END ordinal + 1. Only for programs every track of which has the shape [W], [X] or [W, X] — one optional leading WAIT, at most one other segment, no trailing WAIT (else 12; R1.9) |
| 2 CLOSE | `slot u8` (0xFF all) (1 B) | empties the slot whatever this lens was drawing (its captures are cache bytes: nothing is freed); a drawing instance's notify says outcome 1, a done one sends none — only the notify depends on timing; an accepted CLOSE presents like every gated message — alone its own present, in a batch the batch's — and a CLOSE that ends an open instance marks the panel stale, so that present shows the shadow, which holds END, whole (R1.1); an empty slot: nothing |
| 3–5 | COMMIT · DISCARD · SETTLE | §6.5 (a bit-10 build) |
| 8 PLAY-AFTER | `slot u8 · period u8 · prog u16 · tag u16 · after u8 · P0..P3 s16` (15 B) | a bit-11 build: an owning program's PLAY that starts when the owning instance in `after` has drawn its last step — §7.7; subs 6, 7 and 9..255 stay unknown |

**Check order (the reason recorded is part of the contract):** no shadow (4; A.6) → length (1; an unknown sub must be
3 bytes, R1.8) → the lease (3) → the engine's busy word claimed (14 if it cannot be, R1.15; the flags are read under
it) → DRAW2 (9) → ENGINE (15) → slot and period (12; P0..P3 are not checked here, A.10; an unknown sub is refused 12
here, R1.8) → for RETARGET an empty slot (16), then the RETARGET row's shape rule on the instance's already validated
program (12; R1.9) → the program record and every record and table it names, inside the cache and well formed (5;
the walk yields the instance's first read range, §5.6) → areas inside the panel, not empty, a pair one size and one
row range — **every pair checked whole on both lenses** (2) → a `none` backdrop's area (both rects) inside one earlier
track's area whose backdrop is not `none` (2) → every step's values in range after substitution: levels 0..15, extents
0..F, h0/h1 = 0, each segment's steps 1..255, T ≤ 255, a level source's level 0..15 and its width and height above 0
(12) → for a PLAY with a track whose backdrop or any segment is `self`, the capture range — `cap` and the captures'
total size inside the cache, not meeting this PLAY's own first read range (5) → for a RETARGET, the new first range
not meeting the instance's capture range (5) → the thread and flags at first use (11: a null handle; both are made from
static memory). Only then is anything closed, captured or written. *(C3: on a bit-11 build the order of a PLAY,
PLAY-AFTER and RETARGET is §7.2's, the step budget after the values, §7.12.)* **Inside the walk (A.9):** structure, enumerations
and reserved bytes are 5 — every reserved byte, `anchor` and a verb's unused `opt` bits must be 0, `src` of `self` is
ignored, a table's E[n] ≠ 4096 or n ≠ steps is 5; numeric values are 12, at the values position. "Meets" = the
bounding box of any track's pair in one instance intersects that of any track's pair in the other, the same decision
on both lenses (the meeting's row 11).

### 5.6 The end-state rule, the region, and the cases

- **END is written into the shadow when the PLAY (or RETARGET) is handled** *(C3: an OWN program writes none, §7.3)*, in stream order on both lenses; steps
  draw only into the framebuffer, over the copied shadow. The phone's model applies exactly END at the same message
  — so the shadow and the model never depend on timing. RIGHT's CRC-32 of its shadow over the instance's areas
  (each area's tight packed rows, `(w+1)/2` bytes, high nibble first, in track order), taken right after that END
  write, is reported in the instance's notify (§5.8); the phone compares it with its model's, keyed on (slot, tag,
  ordinal): **a mismatch is a `divergence` note and a keyframe, never silent.** So is a refusal notify for a play the
  phone's mirror took — matched by that play's record (slot, tag; R5 B-N2), an untagged one by the slot being open in
  the mirror (R2 B-S2). One cap of two keyframes per instance, keyed by (slot, tag), covers refusals and CRC mismatches
  together, so a refusal is never answered by an unbounded run of images. The panel is not timing-free: whether a phone
  frame's present draws a step, which step, and whether a hinted present after a last step goes whole depend on
  timing. The simulator's panel treats a drawing instance's areas as unknown from its PLAY until RIGHT's notify for
  that (slot, tag, ordinal) or the nominal end (a signed 32-bit compare), whichever is later, and until the phone's own
  mirror has drawn the instance to its end (R2 B-S1); it applies hints as written (vectors, which carry the clock, stay
  exact).
- **A phone write inside a drawing instance's area** lands in the shadow at once (the model agrees), but the lens
  keeps painting the instance over it: after a last step drawn by an engine refresh the framebuffer holds step T, and
  nothing in the firmware presents the shadow again — the write reaches the lens at the first present after that
  lens's instance has stopped. **The phone's rule:** a write that meets an open instance's area CLOSEs that instance
  first, in the same batch, so the batch's own present shows it. (A phone that wants a write held to the motion's end
  sends it, or an empty batch, after RIGHT's last-step notify instead; the firmware is the same either way.) **As the
  phone builds it (C1):** "open" is the mirror's, drawing or done, compared per lens; a write the transport cannot
  bound (a mode-14/18 glyph run, a v1 cached image) counts from its origin to the panel's right and bottom edges; a
  flush that carries a keyframe adds no CLOSE (the keyframe closes every instance); more CLOSEs than the batch's count
  holds become one CLOSE 0xFF; a CLOSE is added only while ENGINE is in force, and the compositor keeps one sub back
  while an instance is open (R2 B-N5).
- **The cases:** a phone flush touching a running area — as above. A live **keyframe** (mode 6, not a self-test step's)
  closes every instance once it has passed its length and no-shadow checks, before the inflate — decided from the
  message's bytes alone, so both lenses decide alike (A.8) — and each close of a drawing instance notifies outcome 1
  (the meeting's row 19). **Mode 11 (A.7), a lease lapse, FB_RELEASE, a fresh acquire** (and so Silent Mode, where the
  shell releases on purpose) are release points: every instance ends, nothing is drawn after, no notify is sent; the
  copy hook draws only over a Damage frame it copied or preserves (`direct_active` with a live lease, on the direct
  path too, §5.3), so stock content is never drawn over. **A lapse nothing has noticed yet** (it becomes a release
  point only inside `cfw_fb_lease_active`, which only a message or a gesture calls) meets the hook's own deadline
  test: that present takes the stock path, draws nothing and turns every drawing instance done with no notify (§5.3), so nothing replans; the
  release point that follows settles the rest. **The link dropping:** the lease runs on (≤ 87.9 s), the instance ends by
  itself (T ≤ 255 at P ≤ 128 is ≤ 32.6 s, inside one lease period while renewals arrive), its notify is lost; the next
  session's acquire ends what is left. **A retarget after the last step** re-aims from the final state (a new motion to
  the new END); after a CLOSE or a release point it is refused (16) — the phone tracks closes in stream order, so it
  sends none. **A second PLAY over a busy area** closes the first (its END is already the shadow the second captures
  from). **A record, table, program or capture overwritten:** a cache write (12, 19, 25) whose entries meet an open
  instance's read ranges closes that instance first, under the engine word. A write of several entries is applied
  entry by entry, in the message's order: before an entry is written, every open instance whose read ranges that entry
  meets is closed, lowest slot first, and a closed instance takes its notify sequence number at that moment — two
  instances closed by one message are therefore numbered in the order of the entries that closed them. Their bodies
  are sent as §5.8 says. Such a close presents nothing: the panel stays as it was last drawn until the next present. An
  instance has two read ranges:
  `[lowest, highest)` over its program record (its `length`), every v2 image record it names (from `off` to the end of
  its RLE stream, as the validator's walk finds it) and every easing table (`2 + 2n`); and its capture range. The
  phone's model computes the same two and keeps a program's records and tables together, so the first stays tight; a
  write between two of its records closes it (deterministic; a planning cost only). A RETARGET's walk replaces the
  instance's first range (its parameters may substitute `src`), and a first range that meets the instance's capture
  range is refused (5), as a PLAY's is. **A cache write while an earlier present still waits** (R2 A-S1; not built): a
  cache write can hold the engine word while a present queued before it still waits for the display task; that
  present's copy hook loses the claim and folds, its refresh goes whole with the shadow's END in the instance's area,
  and the lens shows END for about one period mid-motion, until the next engine refresh draws the due step. The fold
  is counted (field 33). A gate take around the cache write would close it; it is a new wait on the upload path and is
  not built. The feel session reads field 33 while a test program plays with uploads in flight.

### 5.7 Memory (what must be measured first, and what happens when it is short)

- **Fixed:** the instance table (4 slots, ≈ 0.56 KiB each as built), the thread's 2 KiB stack and its two control
  blocks (the thread's, the flags') live in the context (allocated once, from the stock malloc's arena, our 20: I from
  upstream's labels, `HANDOFF.md` §67); the context was 6,152 B in all as the fork's stage F2a built it. Nothing per
  tick. **Per PLAY:** nothing allocated — the `self` captures are written into the cache at the PLAY's `cap`, in space
  the phone reserves (the save-under pool stays mode 23's alone). **Per mode 25:** a transient inflate (§5.9).
- **Measured before C1's budget is fixed:** arena 13's free memory (fields 7–9) before the carrier CREATE, after it
  and after the first frame (an APK change, `REPLAN.md` §5; built in APK 0.66 as the journal's `heap3` notes at four
  points of a start — `pre-create`, `lease`, `atlas`, `first-frame` — none read in Silent Mode, `HANDOFF.md` §79.2),
  then fields 27–29 on the candidate with the cache at 160 and at 256. Modeled today (`HANDOFF.md` §67): ≈ 130 KiB free at 256, ≈ 82 with the pool full, before a mode-25
  decode's ≈ 40–56 KiB; the self-test's 150 KiB scratch needs a session at ≤ 160.
- **The phone's layout on the 256 KiB rung (C1, R1.19):** the shell's atlas lays out over 192 KiB, and the top 64 KiB
  is kept for the test programs' records; a session in which the probe writes a program drops the shell's atlas for
  that session (the cache has another writer).
- **Short:** a refusal and nothing written, with notify outcome 2 at once; the phone draws that motion as today's
  frames. A PLAY has no memory refusal of its own (a capture region the cache cannot hold is 5, decided alike on both
  lenses); mode 25's inflate has one (11). No op ever writes past an allocation.
- **Refusals one lens alone can make (a class; I):** an allocation made separately on each lens can fail on one of
  them, and LEFT cannot report it — the v1 inflate of modes 3 and 6 (per message), the cache's first allocation (12,
  19; once per session), mode 23's capture, mode 16's scratch and mode 25's inflate (per message, new in C1). A
  LEFT-only refusal leaves LEFT's shadow or cache behind RIGHT's until the phone rewrites that region, unreported. C1
  adds no per-PLAY allocation. Ordering does the same (R2 A-N6): FLAGS_SET runs on each lens's settings task in no
  fixed order with that lens's image lane, so a PLAY (or a DRAW2 op) sent soon after the arming can be refused 15 (or
  9) on LEFT while RIGHT takes it, leaving LEFT's shadow without END, unreported, until the phone rewrites the area; the
  phone arms inside the session start, before any PLAY, as it does for DRAW2. Closing the class waits on an inter-lens
  report (§5.12).

### 5.8 Notify, telemetry, flags, capabilities

- **Notify field 114 DamageMotion (RIGHT only)**, `G2SettingPackage{1: 3, 2: 0, 114: …}`: `1 sequence (since boot) · 2
  slot · 3 tag · 4 outcome (0 drew its last step · 1 closed before it · 2 refused) · 5 END ordinal (0 the PLAY, n the
  n-th RETARGET) · 6 steps drawn · 7 steps folded · 8 the END CRC · 9 the largest step-drawing µs · 10 the reason
  (outcome 2) · 11 uptime`. Sent each time an instance stops drawing (its last step, or closed while drawing), with the
  last END written, and once per refusal — a mode 26 the step's list refuses, or one the busy gate drops (14), sends
  its outcome-2 body too (the meeting's row 22). **Bodies (A.2):** outcomes 0 and 1 carry fields 1–11; an outcome-2
  body carries 1, 2 and 3 when the message holds them (an unknown sub's carries no slot, R1.8), 4, 10 and 11, none of
  5–9. The sequence of the first body since boot is 1 (row 16). Fields 6 and 7 count per END ordinal, so a RETARGET
  restarts them (row 17): 6 the distinct steps drawn, 7 the steps passed over at drawing presents, so drawn + folded = T
  at outcome 0 (A.11); an instance played and closed within one message reports 0 drawn (row 18). Field 9 is the
  instance's own largest step-drawing µs, field 34 the last present's. **Where from:** a last step's notify from
  `damage_refresh_hook`, after the gate is given back and outside the engine word (field 113's precedent, in daily
  use) — the copy hook builds the body at the last step, under the engine word, into an owed record per slot (a slot played again before the next refresh
  cannot change it; a second owed body for one slot before a refresh replaces the first, which the phone sees as a
  sequence gap), because the stock sender can wait: on its branch that posts the 0xA3 link request (`FUN_0047564E` calls
  `FUN_00478160` at `0x00475754` when the message type is 1 and the link mode byte is not 0xA3), `FUN_0047697E` polls
  `osDelay(10)` while a global is 0 and posts with a wait of `0xFFFFFFFF` (`0x00476988`–`0x004769E2`); the rest of the
  path to the transmit queue is not read. The refresh hook today passes through unless a direct copy happened, so it
  reads the owed mark too; the refresh runs only with the panel on, so a last step drawn with the panel off is sent at
  the next refresh, and a body owed before a release point is still sent at the next refresh (row 23). A refusal's or
  a close's notify from the ui_task, after it lets the engine word down: it keeps one capture per slot plus one refusal
  per message (a second close of one slot in a message replaces the first — a sequence gap, as with the owed record),
  takes each sequence at capture by one atomic add, and sends at the end of `image_worker`, after the present is queued
  or the gate given back, slots in order, then the refusal (A.2); so the two tasks' notifies may reach the phone out of
  sequence order. **A lost notify** costs pacing only: END is already in the shadow; the
  phone's scheduler resumes on its own clock at the instance's nominal end and reads field 30 at its next telemetry
  read; a sequence that has not arrived by the next telemetry read (field 31 at or past it) is journaled as a gap (a
  notify still in flight then is journaled as a gap and again when it arrives: row 48).
- **Telemetry:** `30` open slots (bits 0–3), drawing (4–7), the engine thread exists (8) · `31` the last notify-114
  sequence · `32` engine frames since boot (the thread's successful puts, A.11) · `33` steps folded since boot (steps
  passed over + failed gate tries + failed puts + lost claims, A.11; *C3: `present_shadow`'s claim is made, and so
  counted, only while a slot owns, §7.3*; a fold rhythm near 2 s would point at the stock
  panel status check — type 6, every 2,000 ticks while the panel is on, V `0x00473B40` — whose duration is U: expected,
  not shown; the rhythm is read on the glasses after the flash. It also counts folds that are not real ones (R2 A-N5):
  a PLAY sets the engine flag before its own present is queued — mid-batch in a batch — and a time slice that hands the
  CPU to the thread in that gap finds the gate held by the worker, counts a fold and waits one period, while the PLAY's
  present still draws step 1) · `34` the last present's step-drawing µs (the DWT figure, §4's calibration), omitted
  until a step is drawn this boot; 30–33 are always sent (A.11).
- **Flags:** bit 3 **ENGINE** (needs DRAW2 armed too: a FLAGS_SET of ENGINE alone is taken, status 0, and a PLAY
  is then refused 9 — the meeting's row 20), bit 5 **ZWRITE**; both clear at every release point (§3) and
  are refused without the lease (status 3). The keeper arms one new bit per soak (ZWRITE, the 256 KiB size, then
  ENGINE) and its hold-back drops the bit armed last (the ladder, below). **A disarm closes
  nothing:** FLAGS_SET runs on the settings task, unordered with the image lane, so clearing ENGINE (or DRAW2) leaves
  open instances to run to their end, and a PLAY, RETARGET or CLOSE handled after it is refused (15, or 9); the phone
  CLOSEs all (0xFF) and lets that reach both lenses before it disarms ENGINE, DRAW2 or *(C3, §7.9)* EFFECTS, as it arms DRAW2 inside the start today — built
  on the probe path, the only mid-session FLAGS_SET that can clear ENGINE: the CLOSE is waited on to its ack, and
  without one the disarm is not sent and a note says so. **The start's exception (R1.17):** at a session start on a
  carried lease, the start's first FLAGS_SET clears ENGINE with no CLOSE first — no PLAY is in flight, a disarm closes
  nothing, and the warmup keyframe (a live mode 6) closes every instance.
- **The phone's ladder (as built in C1; A.17):** a stage 0..3 (0 nothing · 1 ZWRITE · 2 and op 5 at 256 KiB · 3 and
  ENGINE), kept in the transport across sessions and in one small file in the app's data directory, so a restart of
  the process keeps it, a hold-back's lowering included (build C1-P; the hold-back's clocks are not kept: the first
  start after a restart cannot blame a reset from before it; an unreadable file reads as 0; a run that ended on an
  uncaught error steps it down to 0 at the phone's next process start, said as a `holdback` fault), set only by hand
  (`probe c1=N`), never advanced by itself; stage 0, the default, sends today's bytes, and a hand `flags=` probe cannot
  arm bit 3 or 5 beyond the stage. The 256 KiB size goes out only at a start where both lenses are known to hold no
  cache — a lease lapsed on both arms (87.9 s and a 15 s margin since the last acquire attempted; build C1-Q, §4's op
  5): in daily use the first start after a night in the case — so a stored or probed stage 2 asks no more than the last
  session's size at a renewal, after a Silent Mode wake, after a lens restarted alone and at a process's first start
  (there the size stored by the last process, §4's op 5 — so an app install after a 256 KiB session asks 256 again;
  160 KiB for a record that holds none), says why in the start's `cache size:` note, and records no size rung
  until then;
  a lowered stage takes effect at once (the session is the smaller size asked, RIGHT keeping its bigger cache until
  its next release point). Every rung records itself — the time and the stage this build can arm (a build
  without the engine records 2 at stage 3) — before its first byte (R2 B-M1, B-N4): op 5's rung before it goes out, a
  FLAGS_SET at its first send after its session check, so a call whose session has ended records nothing (R6 B6-3).
  The hold-back is decided at a start, before op 5, and blames the ladder only if the last start armed some of it
  (otherwise §10's rule decides): RIGHT's reset within `HOLD_BACK_MS` (120 s) of the last arming, or — while a rung is
  armed — a reboot-like link end of LEFT (not one the phone made) in that window after the last arming (R5 B-S1) that is
  under 60 s old at the start (60 s or more is an absence, §6.8, and drops nothing), drops one stage and keeps the rest,
  said as a `keeper` note and a `holdback` fault with its reason. What drops is the STORED stage where 1–3 is stored, and
  on a build without bit 10 whatever is stored; on a bit-10 build with 4–7 stored it is §6.8's. The start reads each end
  once (R6 B6-2), and one LEFT end holds back once. A reset seen only by the arming's own read drops one
  stage, and that session arms nothing. Each start re-arms and re-stamps, so the window runs from the last
  reconnect: a link that drops twice inside two minutes costs a stage each time, down to 0, each said, and a short
  radio drop of LEFT (back within 60 s) reads like a restart — the feel session reads LEFT's end reasons before taking a drop for a lens
  restart (focused read B). A LEFT end that comes with a reboot-like end of RIGHT and no RIGHT reset counts as LEFT's
  restart; whether it should count as a radio drop instead is left for the glasses to show after the flash (R6 B6-4).
- **Reasons:** 14 the engine's busy word not claimed (§4) · 15 the op's own flag not armed (ENGINE for 26, ZWRITE for
  25) · 16 no such instance.

### 5.9 The riders

- **Op 5 CACHE_SIZE: 64..256 KiB** on a bit-8 build (status 5 outside it); the v1 window stays the first 64 KiB.
- **Fields 27/28/29:** the largest free block of arenas 13/20/27 in KiB (the same bounded, range-checked walk as 7–9;
  omitted when an arena does not validate) — a cache must be one block.
- **Mode 25, the deflated cache write:** `[25][zlib stream]`, inflating to exactly a mode-19 entry list (no mode
  byte), at most 16,384 B. In a batch or a self-test step the container's list refuses it first, whatever its length
  (8: in a batch with the batch's byte, in a step with its own byte, 25; R1.4, §5.5). Order for a message reached
  alone: length ≥ 3 (1) → the lease (3) → DRAW2 (9) → ZWRITE (15) → the inflate: its state and the 16 KiB output from arena 13 (11, also
  an `inflateInit2` that fails or a `Z_MEM_ERROR` mid-stream), a stream that does not end cleanly or runs past 16,384 B
  (13); bytes after the stream's end are not read (the meeting's row 21) → then mode 19's own checks and semantics on
  the list: the entries' shape (1), the lease again (3), DRAW2 again (9), ZWRITE again (15), the entries inside the
  cache (5) (R2 A-N1, R5 A-N8). A release point during the inflate is seen by the lease, and a release and a fresh
  acquire by the flags, until the new session arms DRAW2 and ZWRITE again: a release, a fresh acquire and its
  FLAGS_SET all inside one inflate write the old session's list into the new session (no known path does this;
  closing it needs a session identity, not built — R6 A6-3). An empty list writes nothing and does not bump; one bump
  per message. Cache writes were 61 % of the image lane's bytes and per-message deflate took them
  to 57 % (M, `HANDOFF.md` §68, v1-era traffic). **The phone (as built):** it sends a mode 25 in place of every
  mode-19 message while ZWRITE is in force and the deflated form is smaller, never from the motion API. Field 17's
  count is the only judge of a mode 25 (R1.18): a refused one is a missing write, which the shell's count finds short
  (pending, short, shortfall). The staged records and first-time atlas messages of that interval are written again; an
  atlas message that was itself a re-send is not sent a third time (`cache/lost` says so), and a transition's write is
  not written again (RIGHT's END CRC keyframes). A refusal record that newly names 25 turns mode 25 off for the
  session, said once (R2 B-N6), so what is written again goes as mode 19; the phone sends nothing again on the record
  itself, which cannot say which write it names (C3 OM-1F).
- **The cache pointer's release:** claimed by one exchange like the slots and the scratch (FBW-2, `HANDOFF.md` §76);
  a release point withdraws it inside its masked section or, finding the engine's busy word held (by the copy
  hook or the ui_task), leaves the withdrawal to the holder's settlement (§5.11). No wire change.
- **The context-survival check:** after a lens restarts, nothing of a previous boot's Damage state is used — flags, the
  cache, slots, instances, bindings, the engine's handles; fields 16, 17, 31–33 restart at 0. A stale context would hand
  the engine a thread handle from the last boot, so this is **a precondition for ENGINE**. First the free check: a
  `keeper: the glasses reset` note followed by field 16 continuing rather than restarting means the context survived
  (`HANDOFF.md` §74 item 9). **Constraints on any mechanism:** peek runs from boot on every stock refresh (the copy
  hook), and after a restart the old block may already belong to stock's allocator, so peek only refuses (returns 0) and
  writes nothing; get creates a new context — which gets this boot's tick as its record at creation (R1.12) — and
  writes nothing into the old block, nor frees it; the recorded value is read before the OS tick, so a later record
  written by another task in between cannot make a live context look stale (a live context judged stale would start a
  second engine thread and leave a cache of up to 256 KiB allocated). **The
  test:** a boot-unique value recorded at creation was looked for offline and none is held in RAM (`HANDOFF.md` §81), so
  the uptime-ahead shape stands, with its miss stated (R2 A-S2): it accepts a stale context once this boot's uptime
  passes the previous boot's last record, unless a get came first — peek keeps no record of a refusal, so a peek or get
  after that point accepts the old context, and get then writes this boot's tick into it. That needs RAM and the slot
  word to survive a warm restart (U) and no get for longer than the previous boot's uptime at its last message (the
  phone away; a wear event calls get). **Time (R3.2, R5 A-N4):** a live context reads as stale when more than 2³¹ ticks
  (about 24.3 days) pass with no get; the tick's 32-bit wrap itself changes nothing while gets keep arriving (a signed
  compare). Then peek refuses it, the next get makes a new context beside it and the phone rebuilds its session; the
  old context's cache (up to 256 KiB), slots, scratch and engine thread stay allocated until a restart, and the old
  cache and the new session's must each fit heap 13's arena as one block, or the new session's cache writes are
  refused 11 until a restart. With the phone attached a get arrives every minute, so this needs the glasses untouched
  by any phone for about 24 days (a host test pins today's behaviour at that point). **Open (R3.3, R5 A-N5): whether a
  context survives a restart at all.** The records on the PC lean to "not followed" for the one restart with a reading
  after it (RIGHT, 2026-09-15, an older build; one case, grade low to moderate). The settling read is informative only
  on the installed build — on the C1 candidate the telemetry read before the acquire is itself a get, which refuses a
  surviving block, so the counter reads 0 either way — so it belongs before C1's first flash: at a restart of RIGHT on
  today's firmware, the record before and the record after compared (uptime, cache generation). A restart made for it
  is Adam's call; the first flashing conversation names this point. **If it does survive (R5 A-S1):** a restart that
  lands while the engine's busy word is held (a fault inside a held section) leaves the adopted context's word held,
  and nothing in the new boot lets it down: every cache write (12, 19, 25), every keyframe over an open slot and every
  mode 26 (PLAY, RETARGET, CLOSE) is refused 14, every phone present goes whole, field 33 keeps rising, and every
  release point only marks the word PENDING, so the cache is never withdrawn and op 5 answers ALLOCATED; only a
  restart of the glasses clears it (R6 A6-4's wording). The phone's half: reason 14 on three cache writes in a row is
  said once per session as a notice in plain words (the glasses are refusing uploads and need a restart) and
  journaled; nothing is re-sent because of it. It reads RIGHT's record only (a word held on LEFT alone is not seen,
  §5.7's class), restarts its run at each session, counts two refusals with no present between them as one (a lower
  bound), journals a notice due during a link change and says it again only in the next session, does not count a
  keyframe or a mode 26 refused 14, and says nothing on a build without the engine bit (focused read B; R6 B6-5).
- **The link:** the stock test that counts any link under 31.25 ms as already fast, ignoring latency (the call at
  `0x004774AE`, in `FUN_0047720C`'s 0xA3 branch, to `FUN_00476DB8`, whose test is `ldrh r0,[r4,#0x18]; cmp r0,#0x19` at
  `0x00476F4E`; latency `[r4,#0x1A]` is only logged; V 2026-11-14) is replaced, by retargeting that one call, with a
  test that counts a link fast only at ≤ 11.25 ms with latency 0 (upstream `845f665`'s rule). On 0xA3 stock records the
  mode and asks nothing; otherwise it asks, or reschedules itself 10,000 ticks later while a request for the same mode
  is pending (`0x004775A8`), so a phone that keeps > 11.25 ms or a nonzero latency is asked again at each later fast
  request. It is a new site on the connection path and unflagged (§5.1). **Read offline 2026-11-14 (`HANDOFF.md` §81):**
  the stock update handler `FUN_00477ADC` asks again whenever the granted interval classes differently from the request
  (2,000 ticks after a grant for 0xA3, 4,000 for 0xA4; 10,000 after another error) and 30,000 ticks after a rejection
  (status 0x0C or 0x3B) (V `0x00477E04`–`0x00477FCE`). So, as read, edit (3) already asks again without bound on the
  installed build — its 0xA4 case binds the fast record but records 0xA4 as requested (`0x0047859C`), and a fast grant
  classes 0xA3 — and this item adds one case of its own: a phone that rejects the 7.5-ms request is asked again every
  30,000 ticks (≈ 29 s); a grant of 15–30 ms classes 0xA3 and ends it. Whether either runs on his pair (a rejection; an
  update event for an unchanged grant) is glass-only. **C1 does not carry this item** (§5.1); still not decided: the
  correction edit (3) needs. DamageCaps bit 9; the phone journals every parameter change.

### 5.10 Vectors (§9's form), and what no vector can prove

New ops: `{"wake": true}` = one engine wake at the clock the last `{"tick": n}` op set (§9; the hook reads that
clock as `now`, so every engine message and every wake follows a `tick` op): the thread's try and queue, then the
display task's copy hook and refresh, synchronously. A vector's clock never goes backward, nor forward by 2³¹ ticks
or more, after a get — the survival check would make a fresh context (R1.12); every vector and fuzz set complies.
`{"stock": true}` runs the copy hook too: with a live lease and a Damage frame up, a drawing instance's due step is
drawn and that refresh goes whole. Expectations gain `N`, `W` and `G`, and a vector the `features` key (§9's shape);
within one step `N` lists the refresh hook's bodies before the ui_task's — the host's order, a convention of the two
harnesses (R1.20; on glass they are two tasks, §5.8). Engine vectors carry `"panel": true`: `L`/`R` prove END in the
shadow, `P` the step on the lens. **No self-test form** (a step presents nothing, and a PLAY in a step is refused,
8); END on glass is proven by each notify's END CRC (RIGHT); mode 25 runs live. Inputs from `make_vectors.py`,
expectations from the C (`--write`), the simulator equal.

`v3-play` (one FILL and one DRAW track: END in the shadow at the PLAY, step 1 on the panel, wakes at chosen ticks,
the last step, the stale mark it sets (A.12); the thread's next due time from the table; a phone write into a
drawing area without a CLOSE — `P` keeps step T after a last step by a wake, until the next present) · `v3-draw` (record and
`self` sources — the captures written into the cache at `cap`, per lens — per-lens x and dx, the ramp, transparent
and inverse, clipping at the area, a late wake folding three steps) · `v3-reveal` (wipe and slide, four edges, a
level source, F = 1) · `v3-ease` (linear and ease-out at n = 1, 2, 7, 255; an uploaded overshoot table; E[n] ≠ 4096
and n ≠ steps refused) · `v3-params` (each pref field, a u8 field taking the low byte, a substituted value out of
range, substituted steps making T > 255) · `v3-retarget` (drawing, done, after CLOSE → 16, a multi-segment program →
12, a PLAY and a RETARGET in one batch, A.13) · `v3-close` (CLOSE one and all — of a drawing instance too, which
empties the slot — a PLAY into the slot and over an area, a live mode 6, a self-test step's mode 6 closing nothing,
mode 11, a cache write over a drawn record, over a capture, inside an instance's first range between two of its records (closes) and beside it (does not)) ·
`v3-order` (one refusal per reason in the stated order, both rects of a pair checked on both lenses, T over 255, a
capture range outside the cache or meeting the PLAY's own first range) · `v3-lifecycle` (ENGINE before and after
DRAW2, release points ending instances, nothing drawn over stock content, a lapse no message has noticed — the next
present takes the stock path, draws nothing, every drawing instance turns done with no notify, no wake follows —
ENGINE disarmed while an instance draws: it runs to its end, the next PLAY refused 15) · `v3-hint` (a phone frame
with a mode-24 hint while an instance draws goes whole) · `v3-zwrite` (mode 25 equal to the same list as mode 19, one
bump, an empty list, 16,384 B and one more, a broken stream) · `v3-cache256` (op 5 at 256, a record past 160 KiB, the
v1 window unchanged; 161 KiB → 0 moved here from `v2-cachesize`, whose over-budget request is now 257, and
`v2-refusals`' unknown mode is now 120, so the v1/v2 set answers alike on either build, A.1) · `v3-mech` (the clock's
wrap, a RETARGET replacing the first range, a backdrop-only capture, two last steps on one wake, per-slot ui_task
captures with a sequence gap, captures leaving `G` unchanged, the capture alignment at the cache's end) ·
`v3-rulings` (R1's latent rows: unknown subs of 3, 2 and 5 bytes and sub 0x80, a CLOSE in a hinted batch, short 25s
and 26s in a batch and in steps, ease checked on FILL and WAIT, RETARGET's shapes and an overshoot clamped, R1.20's
rows) · `v3-lease` (R1.7: steps 88,000, 89,999 and 90,000 ticks after an acquire, across the clock's wrap and away
from it) · `v3-rulings2` (R2: the stale mark at a close-on-meet and at a keyframe's close, a three-segment RETARGET,
a level below 0, a v1 frame 90,001 ticks or more after the acquire while an instance draws) · `v3-rulings3` (R5 B-N7 and R4.3: a mode 26 in
a batch inside a step, refused 8 by the step's list before its own length — step 1; the direct path's last-step stale
mark — step 5).

**The set at the end of C1 (2026-11-17):** 51 vectors (34 v1/v2, 17 v3) and 1,560 lens-steps; the self-test form 27
vectors and 522 lens-steps; v1/v2 also at features `0x1ff`, 34 and 684; two differential fuzz sets of 40 vectors
(`firmware/fuzz_vectors.py OUT 40 25 --c1`, seeds 1 and 1001; 2,344 and 2,348 lens-steps; filled by the C, not
committed). The simulator matches the C on every one of them.

**No vector can prove** what needs time, threads or two radios — the host harness has one thread and no real
clock: the thread's paced wake, the gate shared with the ui_task, LVGL's flush and the type-6 recovery redraw (which
runs the hook with nobody holding the gate), the engine word under preemption, the copy hook's drawing time, the
display task's stack (a build check, below), the lens skew, memory fragmentation, a context across a real restart (a
host test can plant a stale one), LEFT's END and LEFT's refusals (LEFT cannot report), the step pixels on the lens,
the notify reaching the phone. Nor do the vectors reach, though the checks exist, a release point during mode 25's
inflate (host pins through the shim's inflate door: R2 A-N1's lapse, R5 A-N8's release and acquire), the extent's
lower clamp on a RETARGET (R3.1; a host pin through a planted state) and a lapsed direct refresh going whole (R4.3;
host pins). **What proves them:** the notify's END CRC equal to the model's on glass (RIGHT's shadow only — never
LEFT, never a step); fields 32–34 over a soak day (they count; they do not judge);
`glassdrive.py` scripted plays (they snapshot the phone's mirror, its model, not a lens); the feel session — lens
match by eye and the 240 fps video, the only proof of the steps and of LEFT; the journal (no hold-back, the folded
count); and **the build's checks** (`~/damage-cfw/tools/verify.py`, whose `--selftest` keeps the tool's own planted
cases; R1 D.5–D.6, R2 A-N2–A-N3, R5 A-S2/A-N6/A-N7, R6 A6-1/A6-2 and notes 5a–5e). *Step 6, the sites:* every site
is the installed build's (a new one FAILs); a branch site lands on the function its description names and stays a
direct call or branch of the kind it was; a non-branch site whose bytes differ from the installed build's FAILs unless
the tool names it with its reason (none today); every call and branch in the built object has its target read.
*Step 7, the stacks:* the call graph is read with relocations, and a call through a register counts as resolved only
when every path gives it one constant — unresolved under the engine thread or either display-task hook, it FAILs. The
hook's frame (40 B on the candidate) against the room its in-frame stock copy leaves (≈ 270 B), its stock path ending
in `bx r0` to `0x0046CA15`; Damage's chain under the copy hook within the stock copy's ≈ 1,512 B (§5.2, an estimate);
each hook's walked depth within 0x800 − 56 − 210 = 1,782 B (the candidate: copy hook 1,472, refresh hook 948); the
engine thread's 1,248 B plus the 210-B exception frame within its 2,040 usable. *Step 8, the masked section:* raised
to 0x30 and restored to the saved value on every path, entered only through its raise, holding the load and the store
of the busy word and no call; the word named in the sources only in the claim, the let-down and the decision, its
address taken only as a compare-exchange's first argument and never left in an argument register a callee reads;
every store of the word's width resolved and listed; every claim and let-down a compare-exchange (an exclusive load, a
compare with IDLE or ACTIVE, the other value stored on the equal side).

### 5.11 The failure envelope (`FORK.md` §3.8)

| new state, wait or guard | (a) cleared at | (b) a write that never lands | (c) keyed on | (d) other tasks, the other lens | (e) one read | (f) siblings checked |
|---|---|---|---|---|---|---|
| instance slots (state word, prog, params, tag, t0, period, T, ordinal, last drawn values, two read ranges) | every release point, a live mode 6 and mode 11, CLOSE, a PLAY into the slot, a present on the hook's stock path (drawing → done, no notify), a restart (survival check) | END is in the shadow whatever happens; a lost notify is pacing only (§5.8) | slot + tag + ordinal; bytes by the instance's two off4 ranges (§5.6), closed when a cache write meets them | written on the ui_task while it holds the engine word, which it lets down before any present it queues; read, and the drawn values written, by the copy hook only when it wins the word (else it folds); the thread reads t0, P, T, d and the state word without the word (a torn read costs one early or late wake); a release point decides against the word in a masked section and, finding it held, leaves the settlement to the holder (row 3) | the copy hook reads each state word once per present; the thread once per plan | PLAY, RETARGET and C2's COMMIT share one validator; alone and in a batch; both rects of every pair on both lenses |
| `self` captures (cache bytes at the PLAY's `cap`) | with the cache (release points, mode 11), or overwritten by a cache write that meets them, which closes the instance first | none: nothing is allocated; a region the cache cannot hold is refused (5) before anything is written | the instance's capture range (off4) | written on the ui_task under the engine word; read by the copy hook under it; LEFT's bytes differ from RIGHT's (the model keeps both) | the hook reads the cache pointer once per present | the records and tables an instance reads (the same guard); mode 23's slots keep their own heap allocations (§5.7's class) |
| the engine's busy word (IDLE · ACTIVE · PENDING): held by the copy hook while it draws or flips (§5.3), and by the ui_task around a mode-26 message's handling (after its lease check), a live mode 6 or mode 11's closes, and a cache write's close-on-meet test and write | the holder's epilogue, on every exit (refusals included): a compare-exchange ACTIVE → IDLE; when it fails the word reads PENDING, and the holder settles while it still holds the word — ends every instance and, if a release point recorded that the cache goes, takes the cache pointer by exchange — then sets IDLE, then frees what it took; the settlement decides inside the same masked section as a release point's decision (one function, `damage_engine_decide`; R1.11), so a release point cannot land between its reading the owed record and its setting IDLE (heap 13's lock is stock's unbounded wait, V `0x004842A8`; never taken while the word is held) | — | the word's three values; a byte "cache release owed" written by a release point | **every claim is a compare-exchange IDLE → ACTIVE** (an exchange would overwrite PENDING); a holder reads the cache pointer only after its claim; the hook, losing the claim, folds the step — still clearing the outstanding-refresh mark — and never waits; the hook never blocks while it holds the word (no send, no allocation, no free), so the ui_task's claim cannot fail; the ui_task sends its notifies after its let-down and lets the word down before it queues any present. **A release point** (FB_RELEASE and a fresh acquire on the settings path, a lapse noticed by `cfw_fb_lease_active` on whatever task calls it, mode 11) decides inside one short section with interrupts masked to the RTOS level (BASEPRI 0x30, as `ulPortRaiseBASEPRI` at `0x005FA0A4` sets it; no call inside): the word IDLE → it ends every instance and, if it releases the cache, takes the pointer, then frees after the section; ACTIVE → it records whether the cache goes and sets PENDING; PENDING → it adds its record. The result does not depend on the task's priority or on what it waits on elsewhere | the word read once, inside the section; one compare-exchange to claim, one to let down | the scratch's and the slots' words (one claimer each; their release window, `cfw_context.h` 237–240, closes the same way if the section is applied to them — not applied in C1, A.14); the cache pointer (the rider, which becomes the withdrawal inside the section); today's modes 13/14/17/18 — and C2's mode 28 — still read the cache without it |
| engine thread and flags (no osTimer) | never deleted; the thread waits forever with nothing drawing | made from static memory in the context (cannot fail for memory); a null handle refuses that PLAY (11) and the next tries again, flags first, then the thread | per lens, per boot | the flag is set by the PLAY, RETARGET or fire handler on the ui_task (from a task the set cannot fail on a queue: V); the thread only plans, tries the gate and queues | one plan per wake (each slot's t0, P, T, d read once) | upstream's `seq_tick` keeps its own osTimer |
| the thread's gate try and queue put | — | a failed try (`FUN_00441C44(h, 0)`, the handle checked non-null first, its result read) or put (the gate given back): a fold, counted (33), the next wait one period; a gate a stock caller left held (the LVGL flush ignores its own put's result, V `0x0047377A`) stalls the engine until the next phone frame's present, counted | — | the ui_task (worker, C2's hook), the LVGL flush and three offset setters take the same gate; the type-6 path gives it with no take (V) | the try's own result | the worker's inference (`HANDOFF.md` §74 item 9), unchanged in C1: an engine refresh never reads the shadow, and the engine word covers what it does read |
| one outstanding engine refresh | cleared by the copy hook | a refresh the display task drops (panel off: the stock gate at `0x00473C96`) still ran the hook, so the mark clears | — | set by the thread, cleared on the display task | — | — |
| close-on-meet guards | — | — | pair bounding boxes; each instance's two off4 ranges (§5.6) | decided on the ui_task in stream order, under the engine word, so both lenses decide alike | the slot list read once per message | modes 12, 19, 25; modes 6, 11; PLAY over PLAY; a PLAY's capture write |
| drawing only over a Damage frame | a present on the stock path turns every drawing instance done (no notify) | — | `direct_active` and a live lease, as the copy hook already decides | display task | one read of the copy hook's own decision | the diagnostic overlay stays on top; a mode-24 hint is ignored; an unnoticed lapse (§5.6) |
| mode 25's inflate and output | the end of the message | refused (11/13); the ledger re-sends as mode 19 — on RIGHT's refusal only: a LEFT-only refusal is §5.7's class | — | ui_task only | — | mode 19's own checks reused, not copied; the lease, DRAW2 and ZWRITE checked again after the inflate (R2 A-N1, R5 A-N8) |
| notify 114: two senders — the refresh hook (display task) for a last step, the ui_task for a refusal or a CLOSE while drawing | the owed mark, by the refresh hook's send | a lost or late notify is pacing only; a last step drawn with the panel off (no refresh) is sent at the next refresh | one sequence, taken by one atomic add | an owed record per slot for the refresh hook (§5.8), one body buffer for the ui_task, which sends after its let-down (the stock sender copies before it returns); the two may reach the phone out of sequence order | the owed mark read once per refresh | field 113's sender, the same refresh hook |
| the context-survival check | — | peek only refuses (returns 0) and writes nothing; get creates a new context and writes nothing into the old block, nor frees it | the uptime-ahead shape, its miss stated (§5.9; the offline read found no boot-unique value) | runs wherever peek or get runs — from boot on every stock refresh through the copy hook | the recorded value read once, before the OS tick | every reader of the context pointer (peek's callers, get's callers) |

**A cache with no lease (stated, not built; R3.4, R5 A-N3, R6 A6-4).** A release point between a cache write's lease
check and the publication of its cache pointer (modes 12, 19, 25) leaves a cache allocated with no lease until the
next fresh acquire, mode 11 or a restart; a release and a fresh acquire both inside that window publish the cache into
the new session (the old session's size and write; its op 5 answers ALLOCATED) until its next release point. The
window is, on a session's first (allocating) write, heap 13's malloc (its mutex taken with no time limit) and the
zeroing of the whole cache — about the inflate's length for 256 KiB (modeled) — plus the entries' check pass on every
write. Under CACHE_KEEP the next acquire carries that cache, holding exactly the write the phone sent. Closing it
takes the allocation under the engine word, which heap 13's lock forbids.

### 5.12 Not in this contract yet

The default P (the phone's P comes from its step fit, §6.9, §7.12) · a hint for small
step areas (after field 34's numbers) · a string source for DRAW (draw the text, then DRAW from `self`; C3's
GLYPHS draws text cells from the atlas as a verb of its own, §7.6) · more than 4 instances, 8 tracks or 255 steps · LEFT's verification
(an inter-lens report: LEFT's END, its cache, and §5.7's one-lens refusals) · the pool and cache numbers (after §5.7's
readings; the cache plan now includes the phone's capture reservation) · a compression context kept across messages
(`HANDOFF.md` §68: re-measure first; it would also take mode 25's per-message inflate out of §5.7's class) ·
on-glasses compaction (§74 item 8) · a session identity on the image lane (it would close §5.9's mode-25 case and
§5.11's release-and-acquire case; new state) · a gate take around a cache write (§5.6's case; a new wait) · the
masked section for the scratch's and the slots' release windows (A.14).

## 6. v2 local input and bindings (the second flash, C2) — *contract 2026-11-18, from the C2 design pass as ruled; built by C2 and flashed on both lenses 2026-11-19 (`HANDOFF.md` §94)*

Grades as §5: **V** read at instruction level (an address given) or in the decompile of bytes that hash SAME, **V-src**
read in the fork's source (branch `c1`), **M** measured on Adam's pair or counted in his journal, **I** inferred, **U**
unknown. The design pass's records (the challenge, the prep, the focused read, the rulings) are in the gitignored
`private/c2-design/`.

**The amendment of 2026-11-18 from the stock input model and its focused read (`C2-rulings.md` §9) is in the text
below** (change log, 2026-11-18). A sentence marked (D0) filled a detail the rulings left open; the lead ruled each as written on 2026-11-18. The focused read of the report-only entry owed before any fork stage (`C2-rulings.md` §12, subject B) and the rulings on its stage's report (`C2-rulings.md` §13) are in the text too (change log, stage D1); a sentence marked (D1) filled a detail those rulings left open; the lead ruled each as written on 2026-11-18 (`C2-rulings.md` §13, §15).

**What C2 carries, in six lines.** (1) A scroll — ids 4 and 5, ring swipes and temple slides alike — runs a bound
program on both lenses at once; a ring single tap sends a report too when the phone's `Taps` setting says `report`,
and draws a press picture as well when it says `glasses` (`phone` binds no tap). (2) A local fire draws a **local
instance** on the panel and never writes the shadow; the shadow changes only by the phone's messages in stream order.
(3) The glasses' list cursor only predicts the next fire; the phone overwrites it. (4) The phone moves its own row only
by handling a report it received, and answers the reports per list, once per batch, with COMMIT (it agrees: END written
into both shadows) or DISCARD plus its own frame (it does not). (5) SETTLE, sent after every burst and inside every idle
batch, ends local pictures the phone never heard of — the only correction that reaches a gesture LEFT alone handled. (6) Nothing on the glasses decides what a tap acts on; the act is always the
phone's, on its own row. Plus the vertical-scale draw (A2, §6.6). One new patch site (`0x00443FB0`, §6.2); contract
version stays 2; DamageCaps bit 10 (§6.8).

### 6.1 What reaches the hook (read 11-13 to 11-18 unless cited)

| fact | grade, basis |
|---|---|
| Every input event reaches the ui_task as a type-7 queue message; the loop calls `FUN_00442D86(record 0x2034DC30, len)` at `0x00443FB0`, its only caller. The loop clears its 10 KiB body buffer and refills it for every message, so the hook copies the record's 10 bytes and keeps no pointer | V (`0x00443FA4`–`0x00443FB0`, `fwread.py calls`; the refill `0x00443942`–`0x00443974`) |
| The record is `{u16 devType @0, u32 eventId @2, u32 value @6}` (10 B), after RIGHT's input manager's de-bounce and 1 s cross-device lockout. **LEFT's sync listener `FUN_0045B850` (registered on the slave branch, `0x0045EA82`–`0x0045EA88`) answers (`0x0045B9C6`) and then injects (`0x0045B9D2`); RIGHT injects its own copy only from the response listener `0x0045DD68`, on an answer whose first byte is 8 (`0x0045DE08`–`0x0045DE0E`, inject `0x0045DE5E`), and when the answer does not come it releases the record and never injects (`0x0045DD6C`–`0x0045DD70`).** So LEFT handles every gesture about one inter-lens answer before RIGHT, and a lost answer leaves a gesture that LEFT alone handled | V (`FUN_004445A4`; the listeners 2026-11-16). The answer's wait before RIGHT drops: U. How often answers are lost on his pair: U |
| **The temple touchpads' slides are event ids 4 and 5**: the gesture processor's dispatch (`0x00503172`–`0x00503226`) posts, per mask bit, id 0xD (bit 0), 0xE (1), 0 (2; ≥ 10 taps → 0x1010), 1 (3), 3 (4), **5 (5) and 4 (6)** with diffX and speed, devType 1 on RIGHT else 0 (`FUN_004C5874`) | V (bit 5 → id 5 at `0x005031E6`–`0x005031FA`, bit 6 → id 4 at `0x005031FE`–`0x00503212`). The bit names (5 SLIDE_L, 6 SLIDE_R) from the name table at `0x00503250`: I |
| **The ring's swipes are ids 5 and 4 too**: `FUN_0047269E` maps ring report type 0 → 3, 1 → 0, 2 → 1, **4 → 5, 5 → 4**, 8 → 0xE, devType 4. It drops a report whose own stamp (+7) is within 100 units of the last accepted one, as an unsigned difference, a release (type 8) exempt | V (decompile, SAME). The filter's unit: U |
| Stock's names: 0 SINGLE_CLICK · 1 DOUBLE_CLICK · 3 LONG_PRESS · **4 UPROLL · 5 DOWNROLL** · 0xD PRESS · 0xE RELEASE · 0x1010 DECA_CLICK; devType 0 TOUCH_BAR_LEFT · 1 TOUCH_BAR_RIGHT · 4 RING_TOUCH_SENSOR. 0x1010 never reaches the ui_task (the input manager sends it as `0x109`, R0.1) | V (`0x004C5892`, `0x004C58EE`, the strings) |
| **Id 4 sends the scroll message's direction 2, id 5 direction 1.** The dispatcher posts LVGL 0x44 for id 4 and 0x45 for id 5; on RIGHT the text-container adapter `0x004961E4` forwards only these two to LEFT (`0x0049632A`–`0x00496330`; `FUN_004DA382` at `0x00496396`, `FUN_00464BB2`); both lenses' `FUN_00496544` map 0x44 → 0 and 0x45 → 1 for a text container (`0x004967FE`–`0x00496810`) into the callback `FUN_00494A78`, which sends kind 2 with direction 1 for 1 and 2 for 0 (`0x00494B12`–`0x00494B30`). The message carries id, name and direction — **no source**. It is built in a later ui_task turn, after the exchange with LEFT; it is not made on LEFT (the adapter returns, "slave role", `0x004961F0`–`0x004961F6`), while the adapter's context reads "animating" (`0x0049628E`–`0x004962DA`), or when its own put fails | V (2026-11-16). It reads "animating" after every delivered notch (next row) |
| **The carrier is stock's non-scrolling text capture, and its rubber band paces the scroll message and gates the single tap.** A notch that reaches the container while its byte +0x13 is clear (content not scrollable, +0x12 = 0) calls the callback (kind 2 sent) and starts a rubber band, `FUN_004DFE50`: an LVGL animation of the container's y by ±16 px, duration 100 and reverse duration 100, that sets +0x13 ("animating") until its ready callback clears it and re-injects one queued record. While +0x13 is set RIGHT's adapter forwards nothing — **that notch has no scroll message** — and a forwarded message that meets the band at the container is pushed into its FIFO (5-byte records) and sent at a band's end, one per band end. **A single tap on RIGHT inside the band sends no click — dropped, not queued:** the page handler sends the click only when `FUN_00494610` returns 1; that function returns the adapter's result, and the adapter tests +0x13 before the event code. The double tap and the long press are sent without the adapter, so the band does not gate them. **The hook runs before all of it:** it replaces the loop's only call to the dispatcher (`0x00443FA4`–`0x00443FB0`: the type-7 test, then `bl 0x00442D86`); a tap's event 10 is handled synchronously inside that call (`0x00443028`–`0x0044302E`, `0x0045F908`, `0x004516E4`: the row below), and stock's click gate (`0x004E0F3E`–`0x004E0F44`) and the click's send (`0x004E0F68`) come after it. So it sees every record RIGHT injects, a notch with no scroll message and a tap whose click stock then drops included. Under the lease the band is not seen; LVGL runs it | V: the hook ahead of the gate — the loop's only call and the synchronous chain to the gate, settled by the focused read before F1 (`C2-F-focus.md` B, answer 4) and re-read by stage D1, 2026-11-18; whichever handler event 10 reaches, it is reached through that call, so the hook's place does not rest on the I below. The band's fields (`lv_anim_init` `0x004503E2`–`0x004503F8`; duration `0x004DFF7A`–`0x004DFF7E`, reverse duration `0x004DFF96`–`0x004DFF9A`, reverse delay 0 `0x004DFF9E`–`0x004DFFA2`); the start for 0x45 `0x004E06F2`–`0x004E0754`, for 0x44 `0x004E0838`–`0x004E0896`; the set `0x004DFFC0`, the clear `0x004DFD66`, the re-inject `0x004DFD6C`–`0x004DFE32`; the push when the band cannot be extended (`0x004E056A`, `0x004E061C`); the adapter's test `0x0049628E`–`0x004962DA` and its first argument the container (`FUN_00494610` `0x004947C6`–`0x004947D0`, the bind `0x004943BE`–`0x004943C0`, `0x004952B8`–`0x004952C2`); the click's gate `0x004E0F3E`–`0x004E0F44` (re-read 2026-11-18); the double tap `0x004E0FF8`–`0x004E10BE`, 0x42 and 0x43 `0x004E0E14`, `0x004E0E38`. `FUN_00494610` returns the adapter's result (`0x004947D2`): for a tap on RIGHT 1 (`0x0049637A`), 0 while the band runs (`0x004962D8`), on LEFT 0 (`0x0049623C`). **I:** the band's length, ≈ 200 ms plus one LVGL timer period (the LVGL tick read as 1 ms, not read; not measured on any build); that the k-th queued record goes k bands later; that `FUN_004E0D3A` is the callback (as the row below). **M** (his phone log `private/journal/phone-log-masked.txt`, two days, APK 0.67; until 2026-11-18 the log line did not tell a gesture made on the phone app's own screen from one from the glasses, so these counts are of both): no scroll-to-scroll gap under 224 ms in 565 scroll messages — still a floor for the glasses' pacing, since a drag on the phone's screen gives notches 17–50 ms apart; 0 of 467 taps within 690 ms after a scroll message (the least 696 ms), so the tap gate has not been reached in his use so far. **No scroll message from the glasses has been timed on the C1 build yet.** Grades and the claim: `CLAIMS.md` Input |
| **A single tap's report is the page's SysEvent, sent inside the hook's own turn.** Id 0 posts LVGL event 10 synchronously: `add r2,sp,#0x14; movs r1,#0xa; bl 0x0045F8FC` at `0x00443028`–`0x0044302E`; `FUN_0045F8FC` calls `FUN_00451670` (`0x0045F906`–`0x0045F908`), which builds the event on its stack and calls `FUN_00451A6C` directly (`0x004516E4`) — no queue. The page handler `FUN_004E0D3A` answers code 10 with `FUN_004DA16A(0, 0, 0, 0, 0, src)` at `0x004E0F68`, the source a u16 read through the event data's `+0x10` (`0x004E0F46`–`0x004E0F5A`), gated on the page's `+0x34 == 1` and `FUN_00494610` returning 1 (`0x004E0F30`–`0x004E0F44`). The phone receives it as a gesture of type 0 with a source | V for the path and the handler (SAME). That `FUN_004E0D3A` is the callback event 10 reaches on the carrier: I (no BL caller, no literal reference). `FUN_00494610`'s answers, and the click it withholds inside a rubber band: the row above |
| **One transmit queue, one 500-tick put.** A Damage package (`FUN_00475B14(1, 9, …)` → `FUN_0047564E(0, 0, …)` at `0x00475C10`–`0x00475C14`), the scroll message and the click (`FUN_004DA16A` → `0x00475C1A` → `FUN_0047564E(0, 1, …)` at `0x00475D54`–`0x00475D58`) each allocate a block and put it into one queue with a 500-tick wait (`mov.w r3,#0x1F4` at `0x004759BA`, put `0x004759C4`). A failed put frees the block and returns −1 (`0x00475A18`–`0x00475A20`); success returns 0 (`0x004757C0`); `FUN_00475B14` returns that result (`0x00475C14`–`0x00475C18`), or 8 on its own early refusal (`0x00475BFE`). So a report put in the hook precedes its gesture's scroll message by at least one inter-lens exchange, and a tap's click by being put first in the same turn, whenever its own put succeeds (and when stock sends that message at all: the rubber band row above) | V (2026-11-16; the return values 2026-11-18). One early path returns 0 without reaching the put (`0x00475B66`, when `FUN_004487AC` returns non-zero; read in part): whether a task can take it, U |
| The EvenHub page is in front when `FW_MODE(UI_CTX)` reads 0xE0 (`APP_EVENHUB`) — the test the inherited `ring_release` makes inside the dispatcher | V-src (`gesture_fwd.c` 76–79). That the read is safe before the dispatcher runs: V (2026-11-18, the fork's first review pass: `FUN_0045F8E6` stores nothing, and the dispatcher makes the same call first) |
| **The test reads 0xE0 on LEFT whenever it does on RIGHT.** EvenHub's record (RAM `0x20000B38`; its initial bytes recovered from the image by `research/rwinit.py`: id 0xE0, type byte 0, handler `FUN_004E0D3A`) becomes the page manager's background record only by being created — the registration `FUN_0045F3C8` stores it at `0x0045F568`–`0x0045F56E`, in the ui_task's start handling (`0x00443A58`). RIGHT's start for an app comes only from its reply handler (`0x0045E0D4` → `0x0045E148`), which fires when LEFT's slave listener `FUN_0045ADF4` answers the start command, and LEFT posts its own start for the same app id before it answers (`0x0045AEF0`); stops keep the same order (`0x0045E370`). A stock page pushed on top changes the record on both lenses alike | V at instruction level (2026-11-18, the fix round's read after the first review pass); that both lenses are in the same display state when a start arrives: I. Named for the feel session all the same: LEFT's step 1 is watched once (240 fps video of both lenses) |
| The hook, every image message (modes 26, 27, 28, the cache writes) and the stock dispatcher run on the ui_task, one message at a time (priority 44, §5.2), so a fire and a phone message can race in order and across the phone's round trip, never mid-instruction on one lens. Time slicing is on at 44 | V (`FUN_004437E0`'s loop: `0x00443934`, `0x00443F1C`, `0x00443FB0`; time slicing `0x0045516E`, `HANDOFF.md` §81) |
| The long press (3) and its release keep the inherited sites inside the dispatcher (`0x00442E92`, `0x004431C2`); the hook wraps the dispatcher and leaves them as they are | V |

### 6.2 The hook and the fire

- **Site:** `bl 0x00442D86` at `0x00443FB0` → `damage_input_hook(record, len)`, C2's one new site, on the ui_task's
  event loop. It runs on every touch from boot (accepted 2026-11-17; `FORK.md` §3.1: an event loop is not a boot path,
  as `0x00473D80` was read). It finds the context with **peek, never get** (get creates a context and writes it), so
  before the first Damage message it is one lookup and the stock call.
- **It never consumes:** every path ends in `FUN_00442D86` with the unchanged record and length, as a tail call
  returning its result, after its own work — so the stock path and the phone's scroll message and click stay exactly
  as today.
- **The fire, in order** (each lens, on its ui_task, inside the hook):
  1. `peek`; no context → the stock call.
  2. Copy the record's 10 bytes. A hint read without the engine word: BIND (flag bit 4) armed, `bind_live` set (§6.3),
     and an entry matching the record — id 4 or 5 against a scroll entry (devType any), or id 0 with devType 4 against
     a tap entry — the lowest-numbered matching entry (at most 8 compares). Otherwise the stock call, no report.
  3. The EvenHub page in front (§6.1). Otherwise the stock call, no report: the gesture belongs to a stock page.
  4. **S := S + 1**, one atomic add on the lens's u16 sequence (it wraps): every matched event on the EvenHub page
     takes one, whatever follows, so both lenses number every matched event alike while their tables agree.
  5. The lease (`cfw_fb_lease_active`; a lapse it notices is a release point on this task, §5.6). Lapsed → report
     refused **3**, then the stock call.
  6. Claim the engine word (compare-exchange IDLE → ACTIVE, §5.11 row 3). Fails → report refused **14**, then the stock
     call. A guard only: the display task never blocks while it holds the word and at priority 45 is never preempted
     by the ui_task, and the stock start-up zeroes the context's slot word at every reset (`HANDOFF.md` §87).
  7. Under the word, each read once: DRAW2, ENGINE, BIND and `bind_live` — any clear → refused **15**; the entry and
     its list (item table, count, cursor, pitch, mark, the S of its newest fire, and on a bit-11 build its RING flag,
     §7.8). On a bit-11 build a RING list, or an entry with a kind-3 parameter, with EFFECTS clear (read in the same
     once) → refused **15**.
  8. The list's cursor lost (0xFFFF, §6.3) → refused **18**, nothing drawn.
  9. The new cursor c' = cursor + step (step 0 for a tap). Outside 0..count−1 → **edge** (§6.4). The parameters:
     Pi = arg (kind 0) · the item table's entry at c' + arg (kind 1; no table, or c' + arg outside 0..count−1 → edge)
     · c' × pitch + arg (kind 2, computed in s32; outside s16 → refused **12**) · on a bit-11 build, cursor + arg
     (kind 3: the cursor **before** the move; computed in s32, outside s16 → **12**). A RING list (§7.8) moves the
     cursor modulo its count and takes kinds 1 and 2 at the virtual row instead. The parameters are evaluated in index
     order, and the first that gives an edge or 12 decides the fire.
  10. §5.5's checks from the walk onward, on (the entry's period, prog, P): the program record and every record and
      table it names inside the cache and well formed, no `self` source or backdrop (**5**; on a bit-11 build also
      §7.2's rules for a bound program: no OWN, no `new`, no in-place track, a version-2 record only with EFFECTS armed, and
      §7.12's step budget after the values) → areas (**2**) → a `none`
      backdrop's area (**2**) → every step's values after substitution (**12**; with §6.6's H rule) → the thread and
      flags at first use (**11**: a null handle; both are made from static memory, §5.2).
  11. The close set: the slot's instance and every open instance whose areas meet, in slot order. *(C3, §7.3: on a
      bit-11 build a fire whose close set holds an owning instance is refused **19**, nothing closed — tested before
      17's test; a report-only fire closes nothing and is not tested.)* **A tap fire whose
      close set holds a local instance is refused 17, nothing closed** (closing an uncommitted scroll would show the
      old row around the press). A local instance here is any open slot flagged local — drawing, holding at d = T,
      or done: a present on the stock path turns it done and leaves the flag (§5.3), which only its slot's emptying
      or a COMMIT's adoption clears — so a done local refuses a tap fire 17 as a drawing one does, and the
      report-only fire's test below reads it the same way (D1). Otherwise each is closed — a drawing one's outcome-1 body captured for the ui_task's
      send (§5.8), a done one silently, **and a local instance of this fire's own slot silently whatever its state**
      (this fire's 115 names the slot; nothing waits on a local body, §6.5) — and each close sets the panel-stale mark
      (§5.3). A fire presents nothing for its closes: what a closed instance had drawn outside the new program's areas
      stays on the panel until the next present, which the stale mark makes whole (the phone's answer brings one; a
      gate take on the input path to do it sooner is not built).
  12. Open the local instance (§6.4): tag S, t0 now, d 0, the entry's period, its first read range from step 10's walk,
      no capture range, the hook's entry stamp (field 37). The list's newest S := S; its cursor := c'.
  13. Let the word down, settling a PENDING release point as every holder does (§5.11 row 3).
  14. Set the engine flag (from a task the set cannot fail on a queue, §5.2): C1's thread draws step 1 by its own try
      of the gate (§5.2) — the fire never takes the display gate.
  15. Send (RIGHT only; LEFT's sender sends nothing): the captured 114 bodies, then the report (§6.5). A non-zero
      result of the report's send adds 1 to field 38; nothing is retried.
  16. The stock call (tail call) with the unchanged record and length.
  Every exit after step 6 lets the word down before its send (refusals 15, 18, 12, 5, 11, 17 and the edge alike); the
  word is down before the sends and before the stock call (a lease check inside the stock long-press site can run a
  release point on this task). No send, allocation or free while the word is held.
- **A report-only tap entry's fire** (§6.3, `Taps · report`) runs steps 1–8 as a tap fire's, so it has a tap's
  refusals before its program would be read (3, 14, 15, 18), and step 11's test: a local instance in its slot (a
  done one included) → refused 17. Otherwise it computes no parameters, walks nothing, closes and opens nothing, leaves the list as it is
  (cursor and newest S) and sets no engine flag (steps 9, 10, 12, 14 do nothing); it lets the word down and sends its
  report, outcome 0 with no fields 10–14 (D0).
- **Waits:** none of its own. Inherited: each send's 500-tick put (stock makes the same put for every gesture's scroll
  message and click); a release point's heap free at step 5 (stock's heap lock, an unbounded wait, `0x004842A8`, outside
  the word); the stock handler's own inter-lens send after the hook.
- **Cost:** a fire walks its program and every record it names to their ends (an RLE walk, proportional to the record;
  field 16 measures it); the phone keeps staged records small. Before BIND is armed the hook costs a lookup, a flag
  test and the stock call — read at instruction level in the candidate image (the flash review of 2026-11-19): about
  twenty instructions a touch, nothing written but the stack (the fire's 728-byte frame is taken before its flag test:
  2,122 B at the deepest of the input task's 48 KiB); its time on glass is not measured.
- **What never runs on the glasses:** a draw for a double tap, a long press, 0xD, 0xE or a temple tap; a write of the
  shadow by a fire; a take of the display gate; an allocation; a `self` capture; a fire outside the EvenHub page, the
  lease, BIND, ENGINE and DRAW2; any decision about what a tap acts on.

### 6.3 Lists and bindings — image mode 27

`[27][sub]…` on the image lane; both lenses run it in stream order; alone or as a mode-8 sub-message; refused 8 inside
a self-test step (at the step's top level or in a batch the step carries) — the container's own list decides first,
whatever the message's length, as §5.5 states for mode 26. **Not gated:** it takes no display gate and presents nothing
(in a batch the batch's present is the batch's); it burns no fid. The mode byte's high bit is ignored.

| sub | message body after `[27][sub]` | what it does |
|---|---|---|
| 0 SET | `entry u8 (0..7) · devType u8 · eventId u8 · list u8 (0..3) · step s8 · slot u8 (0..3) · period u8 (16..128) · prog u16 (off4) · 4 × {kind u8 (0..2; 0..3 on a bit-11 build while EFFECTS is armed, §7.8), arg s16}` (21 B) | writes one entry. **Two shapes only:** a scroll entry — eventId 4 or 5, devType 0xFF (any), step ≠ 0; a tap entry — eventId 0, devType 4 (the ring), step 0. Anything else is refused 12. A tap entry whose prog is 0xFFFF (LIST's "none") is **report-only**: it names no program and its fire draws nothing (§6.2); its period and parameters are checked as any SET's and not used (D0). **An entry's presence is its own mark, never `prog`:** a report-only entry is a live tap entry whose `prog` is 0xFFFF, read under the word. Parameters as §6.2 step 9. **One slot per list:** an entry whose list another entry binds to a different slot is refused 12 (a tap entry shares its list's slot) |
| 1 CLEAR | `entry u8` (0..7, 0xFF all) (1 B) | removes the entry (0xFF every entry); lists stay |
| 2 LIST | `list u8 (0..3) · items u16 (off4 of a table of count u16 off4 entries, or 0xFFFF none) · count u16 (1..1024) · shift s16 · pitch s16 · mark u8` (10 B) | the staged range, **always applied**: items, count, pitch and mark replaced; the cursor becomes old + shift when that is inside 0..count−1, else **lost (0xFFFF)** — old is the list's cursor (0 for a list that is not live, count 0); a lost cursor stays lost. A fire on a lost cursor is refused 18 (§6.2 step 8); DISCARD and SETTLE set an absolute cursor and clear it (§6.5). The newest S is not touched. There is no absolute form: a resync is DISCARD's job |
| 4 LIST-RING | LIST's body, then `flags u8` (bit 0 RING) (11 B) | a bit-11 build: LIST as above, and the list rings — its shift and its fires move the cursor modulo the count (§7.8); a plain LIST clears the flag. Sub 3 and 5..255 stay unknown subs |

**Check order (the reason recorded is part of the contract):** the container's list (8) → length (1; SET 23 B, CLEAR
3 B, LIST 12 B with the two header bytes; an unknown sub, 3..255, must be 3 B; on a bit-11 build LIST-RING 13 B and the
unknown subs are 3 and 5..255) → the lease (3) → **the engine's busy
word claimed (14)** → DRAW2 (9) → ENGINE (15) → BIND (15) → *(a bit-11 build, LIST-RING only)* EFFECTS (15) → values (12: every range in the table above, the two entry shapes, one slot
per list, LIST-RING's flag bits 1–7 zero, SET's kind 3 only while EFFECTS is armed; an unknown sub here) → LIST and
LIST-RING: the item table `[items·4, items·4 + 2·count)` inside the cache (5) → SET: the
program record's own structure — §5.4's header, tracks and segments, enumerations and reserved bytes — and no track's
backdrop or segment `self` (5; on a bit-11 build also §7.2's rules for a bound program: no OWN flag, no `new` source or
backdrop, no PIECES kind 0 or SHRINK, a version-2 record only while EFFECTS is armed); none for a report-only tap entry, while a scroll entry naming 0xFFFF fails this check
(5: no program fits there) (D0). What depends on the parameters (the records they name, areas, step values) is checked
at every fire (§6.2 step 10), so a local draw depends only on the cursor and the cache. Only then is anything written.

- **Mode 27 claims the engine word** and makes its writes under it; it lets the word down on every exit (refusals
  included). It joins §5.6's fold case (R2 A-S1) with COMMIT, DISCARD, SETTLE and the fire (§6.4).
- **The empty table.** `bind_live` (1 B in the context) is 0 when the context is made and after every release point:
  one store inside the masked section's IDLE branch and in the holder's settlement (`damage_engine_decide`, §5.11
  row 3), beside the store that sets S to 0. **The first mode 27 accepted while `bind_live` is 0 first empties every
  entry and every list** (count 0, cursor 0, mark 0, no newest S), then applies, then sets `bind_live` to 1. A refused
  mode 27 changes nothing. Arming or disarming BIND clears nothing (the table and S stay; with BIND clear every input
  passes through). **While `bind_live` is 0 the table is empty for every reader:** a mode 27's checks that read
  entries or lists (one slot per list, the entry shapes against what is held) read none — what a release point left
  in the bytes is not a table, or a re-staging that assigns slots differently could never be accepted — and a COMMIT,
  DISCARD or SETTLE that names a list reads count 0 (its cursor is not below it: 12) and writes no cursor (ruled on
  the two build stages' readings, 2026-11-18).
- **A refusal of mode 27 sends no notify:** it is recorded in telemetry 23–25 (§4), sticky until the next refusal; the
  phone re-sends the table when it reads it (§6.7 P1).
- The entries, lists, `bind_live` and S live in the context, per lens; each lens applies mode 27 in its own order
  against its input (§6.4, both lenses).

### 6.4 The local instance

- **What it is:** one slot of C1's instance table (§5.2–§5.3) flagged **local**, tag S, t0 the fire's OS tick, d 0, the
  entry's period P, the program's T, a first read range and no capture range. The thread plans it and the copy hook
  draws it under the engine word exactly as any instance; **it writes nothing into the shadow** — no END at the fire.
  Its 114 bodies carry tag S, END ordinal 0 and field 8 = 0 (no END was written for it) until a COMMIT adopts it.
- **HOLD.** At step T a local instance **stays drawing at d = T and owes no 114**: the thread's plan skips it (d ≥ T);
  the preserve path skips it (k ≤ d) and leaves the framebuffer holding it; the direct path redraws step T at every
  phone frame's present, so while one is open every phone present goes whole (a whole transfer, 2.0 ms median / 5.3
  p90, M §5.3, plus step T's drawing time, field 34). Field 30 counts it as drawing.
- **What ends a local instance:**
  - COMMIT with its S (§6.5): it becomes ordinary — a drawing one runs on to step T and sends its own outcome-0 body; a
    holding one turns done, no body;
  - DISCARD or SETTLE whose rule names it (§6.5): stopped, outcome 1;
  - the next fire in its slot (closed with no body, §6.2 step 11), or a fire from another slot, a PLAY or a COMMIT
    whose areas meet it (their close pass, outcome 1) — except that a tap fire never closes a local instance (refused
    17, §6.2 step 11) and a report-only fire closes nothing;
  - a phone PLAY or CLOSE of its slot, a live keyframe (mode 6), a cache write meeting its first read range: outcome 1,
    as for any drawing instance (§5.6);
  - mode 11 and every release point: emptied, no notify (the settlement);
  - a present on the hook's stock path: turned done, no notify, before the stock copy (§5.3) — never drawn over stock
    content.
  With no phone renewals the lease lapses within 87.9 s and the next present takes the stock path, so nothing needs a
  hand action.
- **The fold** (§5.6's R2 A-S1, wider): a present queued before a ui_task message that holds the word — a cache write,
  mode 27, COMMIT, DISCARD, SETTLE, a fire — and run while it holds it, folds on the direct path: the copy put the
  shadow there, so the lens shows the **pre-gesture row**, and since the plan skips a HOLD nothing redraws it until the
  next present that draws: COMMIT's (whose END is the same picture), the answer's frame, or SETTLE's — about one round
  trip, at most Q (§6.7). Counted in field 33. A gate take around the word's holders would close it; it is a new wait
  and is not built.
- **The staged edge:** a new cursor outside 0..count−1, or a kind-1 parameter naming an item outside the list (or a
  list with no item table): nothing is drawn (no bounce: the end of what is staged), the cursor stays, the report says
  `edge`, the stock path delivers the gesture and the phone refills the list or ends there. **Main's wrap is this
  edge:** a notch across it draws nothing on the glasses, and the move from its top row to Settings is drawn by the
  phone a round trip later, as today (§6.12) — below stage 5, and at stage 5 where Main's paint does not wrap; where it
  wraps, stage 5 binds a ring list and the wrap notch fires on the glasses (§7.8, §7.11). Past each end Main's strip carries what Main paints there — the other
  end's rows where Main has more rows than it shows (heights 288 and 352 with its 8 rows), blanks where it has not
  (416, 480) — so a program's END is Main's own paint at every cursor (V-src `ListStaging.kt`, `ContentKit.wrapIndex`).
  **A document's end is this edge too** (§7.11 "A document"): a notch of s lines from a top line fewer than s lines
  from the last one LIST counts lands outside the count — nothing is drawn, the cursor stays, and the phone draws that
  notch as today, its own step moving only the lines that are left (decisions D114 A; V-src `ShellInput.scrollFocused`).
- **The tap press.** A tap entry has step 0, so **the cursor never moves.** Its program draws a press over the row at
  the lens's cursor (kind 2 = cursor × pitch, the row's place in the staged strip; kind 1 its item), two or three steps,
  then HOLD until the phone's answer or a SETTLE ends it. **It depicts "pressed" only — never the act's result** (no
  opened, sent, deleted or toggled picture): the program is the phone's, and this is its rule. A report-only tap
  entry draws nothing and leaves the cursor and the list as they are (§6.2).
- **Both lenses.** LEFT fires about one inter-lens answer before RIGHT (§6.1; the onset skew, U in ms; t0 differs by
  that). A lost answer leaves a fire on LEFT that RIGHT and the phone never hear of: LEFT's cursor one ahead and its S
  one ahead for the rest of the lease, and a local picture RIGHT lacks — **from the dropped answer to the next SETTLE
  the two lenses can show different rows.** SETTLE ends it (§6.5); LEFT cannot report it, and a counter of RIGHT's
  dropped answers is not built (§6.12). LEFT's S can fall behind RIGHT's too — a SET that landed between the two lenses'
  handling of one gesture, a mode 27 lost on LEFT alone — so DISCARD and SETTLE name their S 0x4000 below the phone's
  (§6.7 P3, P7), which reaches a lens ahead or behind. **Decisions one lens alone can make in a fire** join §5.7's
  class: the lease deadline (each lens's own), the flags (FLAGS_SET runs on each lens's settings task, unordered with
  its ui_task), a mode 27 refused on one lens for a shared reason (1, 3, 14, 15), the order of input against image
  messages after a lost answer. The phone arms BIND inside the session start, before any mode 27, as it arms DRAW2
  (§5.7).
- **Latency.** Step 1 is drawn by the copy hook at the engine refresh the thread queues after the fire's flag: the
  thread runs at the ui_task's priority, so it waits for a time slice (about one tick, I), and a try that finds the gate
  held folds and waits one period (§5.2). **The guide:** median ≤ 10 ms and p90 ≤ 20 ms from the hook's entry to step 1
  drawn (field 37), modeled until measured; the verdict is his use in the trial week, with the figures read beside it.
  The guide holds for the first notch, not inside a fast burst: on Main's whole-list pan a step takes 37–39 ms at
  height 352 (M, §6.9), and a fire's hook entry can wait up to one step behind the display task — a wait in front of
  the hook, which field 37 does not contain (§6.9 says what the trial reads instead).

### 6.5 The applied-state report and the phone's answers

**Notify field 115 DamageApplied (RIGHT only)**, `G2SettingPackage{1: 3, 2: 0, 115: …}`, uint32 varints:

| field | meaning |
|---|---|
| 1 | S (§6.2 step 4) |
| 2, 3 | devType, eventId (the record's) |
| 4 | the entry |
| 5 | outcome: 0 drew · 1 edge · 2 refused (a report-only tap entry's fire that is not refused says 0, nothing drawn; D0) |
| 6 | reason (outcome 2): 3, 5, 11, 12, 14, 15, 17, 18; on a bit-11 build also 19 |
| 7 | the list |
| 8 | the cursor after the fire (unchanged unless drew on a scroll; 0xFFFF lost) |
| 9 | the slot |
| 10–13 | P0..P3 (their 16 bits) |
| 14 | prog (off4) |
| 15 | uptime (OS ticks) at the fire |
| 16 | the fire's µs inside the hook: from its entry to the let-down (the sends and the stock call excluded) |
| 17 | the list's mark (the last LIST this lens applied) |
| 18 | on a bit-11 build, 1 when a RING list's fire wrapped (the virtual row differs from the new cursor, §7.8); omitted otherwise |

**Bodies:** refused 3 or 14 (decided before the read under the word) carry fields 1, 2, 3, 5, 6 and 15 only. Every
other report carries 1–9 and 15–17 — **16 is left out when the cycle counter was not running at the fire's end**
(stock stops it in a power path; a figure across a stop would be wrong, so none is sent; the hook starts the counter
at a matched entry as upstream's own timing start does, so in practice the cold first notch carries its figure too) —
fields 10–14 only for outcome drew and reason 17 (on a bit-11 build also 19, §7.3) of an entry with a program (the
parameters were computed; a report-only entry's never carry them).
One report per S, sent after the let-down and after the fire's captured 114 bodies (§6.2 step 15). 115s come from one
task through one FIFO; 114 bodies from the display task may interleave with them — the phone keys 115s on S and 114s on
(slot, tag, ordinal). The vectors' `"N"` masks fields 15 and 16.

**Notify 114 gains outcome 3, committed** (§5.8's fields): one body at a COMMIT, from the ui_task after its let-down
(the ui_task's send order for one message: the closes' bodies in slot order, then the outcome-3 bodies in slot order,
then the refusal, if any),
carrying fields 1–11 — 3 the tag = S, 5 END ordinal 0, 6 and 7 the adopted local instance's steps drawn and passed over
so far (0 and 0 when none was adopted), 8 the END CRC (§5.6), 9 its largest step µs, 10 = 0. An adopted instance with
6 + 7 below T sends its own outcome-0 body at step T, as any instance, carrying the COMMIT's CRC; the phone matches it
by (slot, S, 0) and waits for no body (a missing one is pacing only, §5.8).

**Mode 26 gains three subs** (a bit-10 build; an unknown sub is now 6..255, R1.8's rule). Check order, the prefix as
§5.5 for every mode-26 sub: the container's list (8) → no shadow (4) → length (1; COMMIT 18 B, DISCARD 8 B, SETTLE 10 B
with the two header bytes) → the lease (3) → the engine's busy word (14) → DRAW2 (9) → ENGINE (15; BIND is not
checked) → values (12: slot 0..3, also 0xFF for DISCARD and SETTLE; list 0..3, also 0xFF none for DISCARD and SETTLE;
a named list's cursor below its count) → COMMIT only: the program walk (5; `self` 5; on a bit-11 build §7.2's rules for a bound program, and §7.12's step budget after the values) → areas (2) → a `none` backdrop's
area (2) → step values (12). A refusal sends its outcome-2 114 body as every mode-26 refusal does (§5.8): field 2 the
slot when the message holds one (0xFF as sent), and field 3 for COMMIT only — its S names one instance's tag; a
DISCARD's or SETTLE's S is a bound, not a tag, and is not carried (ruled 2026-11-18).

| sub | message body after `[26][sub]` | what it does |
|---|---|---|
| 3 COMMIT | `slot u8 · S u16 · list u8 · cursor u16 · prog u16 · P0..P3 s16` (16 B) | PLAY's close pass over the **other** slots (instances whose areas meet); **END(prog, P) into the shadow, always**, and RIGHT's CRC of the areas right after it; in its slot: the local instance tagged S becomes ordinary (§6.4), a local one tagged newer (`(int16_t)(tag − S) > 0`) is left drawing, anything else is closed (outcome 1 if drawing); **the list's cursor := COMMIT's cursor only if S is that list's newest fire**; one 114 outcome 3; presents; a close or an adoption sets the stale mark, so that present goes whole |
| 4 DISCARD | `slot u8 (0xFF all) · S u16 · list u8 (0xFF none) · cursor u16` (6 B) | in each named slot, **stops every local instance tagged at or after S** (`(int16_t)(tag − S) ≥ 0`), drawing or holding, outcome 1 each (a done one is emptied silently); ordinary instances are untouched; sets the named list's cursor (clearing lost); presents; a stop sets the stale mark |
| 5 SETTLE | `slot u8 (0xFF all) · S u16 · list u8 (0xFF none) · cursor u16 · age u16` (8 B) | in each named slot, stops each local instance tagged at or after S **that has held its last step for at least `age` OS ticks** — d = T and `now − (t0 + (T−1)·P)` ≥ age as an unsigned 32-bit difference — outcome 1 each; drawing ones, younger ones and ordinary ones are untouched; then sets the named list's cursor (clearing lost) **unless a local instance tagged at or after S is still drawing in a named slot after the pass**; it presents only when it stopped one (alone, a SETTLE that stopped nothing queues no present, so the image worker marks the panel stale, §4, and the next hinted present goes whole). It holds no state of its own: t0, P and T are the slot's |

**Batch order.** In every batch the phone sends, mode-26 subs 3–5 and mode 27 come **after every drawing sub-message**,
and every COMMIT, DISCARD or SETTLE that names a list comes after that list's LIST with shift 0 (its current staging and
mark; the batch's own LIST when it carries one; §6.7 P9): a refused sub-message ends its batch with no present (§4;
V-src `zlib_glue.c` 626, 629), so a refusal of theirs loses only the batch's present — which RIGHT's refusal body
reports — and never the frame, which is then in both shadows. A cache write (12, 19, 25) cannot ride a batch at all
(mode 8 refuses it, 8), which fixes the stream order of §6.7 P9. Because END lands after the frame, the phone sends a
COMMIT only in a batch none of whose drawing subs meets the slot's areas (§6.7 P3's per-batch answer). **This closes a
defect of the text as first placed on 2026-11-18:** it answered each adopted report with a COMMIT in the next batch, so
a COMMIT riding a batch whose drawing subs met its areas wrote END over that frame — Main's list over a window just
opened, or over a modal — on the lens and in the phone's model alike.

**Why a lost, late, duplicated or reordered message cannot move what a tap acts on to a row the phone does not hold.**
The act is always the phone's, on its own row (§6.7 P11). Its row moves only when it handles a report it received or
acts on its own. A lost 115 leaves its row; a later 115 or the stock message, when stock sends one (§6.1's rubber band),
is handled by P3 and P5, and the answer's DISCARD or SETTLE ends the lens's orphan. A lost COMMIT or DISCARD is a
missing ack or a refusal body: a divergence and a keyframe (§5.6); one not run on RIGHT behind a mode 27 refused there
is P1's keyframe, and one lost on RIGHT alone is reported by nothing (§6.11's COMMIT row). A 115 cannot arrive after its
own gesture's stock message (§6.1). On the glasses COMMIT, DISCARD and SETTLE are keyed by S, so the two lenses applying
one on different sides of a fire reach the same shadow, and DISCARD's and SETTLE's absolute cursor realigns them. With
the tap option, a tap is acted on only when its report names the list in front and the mark the phone holds and its
cursor is the phone's row, or differs from it only by steps the reports the phone knows it missed explain (§6.7); a
click acted on as today (`Taps · phone`, or `report` with the tap's 115 lost) acts on the phone's row, and the residual
is stated there.

### 6.6 The vertical-scale draw (A2, carried by C2)

- **Mode 28** (`0x9C` per lens): `off4 u16 · x s16 (or xL · xR) · y s16 · options u8 · H u16` (9 B, or 11 B per lens, after the mode byte: the
  message is 10 or 12 B)
  — the v2 record drawn `H` rows tall (1..2048): output row r takes source row `⌊(2r + 1)·h / (2H)⌋` (fits u32 for
  r < 2,048 and h < 65,536), columns as they are; clip, options and transparency as mode 17; it takes the gate as mode
  17 does (it joins the gated modes, the batch's list and the step's list). Order: no shadow (4) → length (1) → the
  lease (3) → DRAW2 (9) → H (12) → the record (5). Allowed in a batch and in a self-test step.
- **DRAW's h0, h1, anchor** (zero in C1, §5.4): the output height eased from h0 to h1 (both 1..2048, or both 0 =
  unscaled); anchor 0 top · 1 centre (`y + ((h − H) >> 1)`) · 2 bottom (`y + h − H`), h the source's height. On a
  bit-10 build §5.5's "h0/h1 = 0" becomes: h0 and h1 both 0, or both inside 1..2048 and every step's eased H (after
  substitution) inside 1..2048, else 12 (h0 = 0 with h1 ≠ 0, or the reverse, is 12: ruled 2026-11-18); a scaled DRAW's
  source is a record *(C3, §7.5: a version-2 DRAW also scales `new` and a record's source window)* — `self` with h0/h1 ≠ 0 is 12 at a PLAY and at a RETARGET whose parameters scale it; a COMMIT
  and a fire refuse ANY `self` earlier in their order, with 5 (§6.5, §6.2 step 10) (ruled on the fork's first review
  pass: no use asks for a scaled capture; `v4-scaled-self` pins the four sites) — at a PLAY, a COMMIT and a fire alike; on RETARGET's restart path H is clamped to 1..2048 as levels
  are (R1.10). The wheel's drum (`MOTION.md` W1/W2) uses it; the icon grow (M2) was cut on 2026-11-18 (Adam:
  no size change in Main's focus motion). `tools/verify.py` step 7 is run again on the grown engine function.

### 6.7 The phone's rules (built in its transport and shell; none of them is firmware)

**Scrolls.**
- **P1 start.** At a session start with stage 4 in force (§6.8), BIND is armed inside the start before any image-lane
  message that needs it (its rung recorded first). Then, in stream order after the warmup keyframe, one batch (a start
  gate like the warmup): CLEAR 0xFF, one SET per entry of the list in front, one LIST per list with a fresh mark.
  S_heard := 0 on a fresh acquire, := field 36 on a carried lease (the start's own read); the arming uptime := field 2
  of the reply to the FLAGS_SET that armed BIND. The warmup keyframe closes every instance, local ones too (§5.6). **A
  refusal record naming mode 27** (fields 23–25, read once per telemetry record) makes the phone re-send the whole table
  — CLEAR 0xFF, the SETs, the LISTs with a fresh mark — in its next batch, journaled, and ask for ONE keyframe: a
  refused mode 27 sends no notify and ends its batch on that lens, so what followed it — the answer that rides behind
  its LIST among it — did not run there. The record is read with each telemetry record, once a minute at rest; so
  that a refusal on RIGHT is seen within about Q, **at a burst's lone SETTLE a COMMIT sent since the last SETTLE that
  has had no outcome-3 body from RIGHT asks for one telemetry read** (the existing read; a lost body costs one read
  and nothing else; decisions AA.2). **A flush that carried the rules' messages** (COMMIT, DISCARD, SETTLE, SET,
  CLEAR or LIST) **and was refused** — its image ack failed (in Damage's rig, `LocalHarness`, which fails a refused flush
  by its own choice; on the glasses the success ack goes out before the decode, so a refusal at the decode fails no ack
  on either lens: RIGHT's reaches the phone through its refusal record, LEFT's by no path); the transport cannot say on
  which lens or at which sub (I) — sends the whole table again the same way, journaled, beside the shell's usual repaint of what a failed flush drew: a
  lens that refused one of them ends its batch there, and on LEFT nothing else is heard of it. **A refusal record naming
  a batch dropped whole** (mode 8, reason 14: recorded so, never as 27, §4) re-sends each table object a batch carried
  since the previous telemetry read — or less than 2 × the cache count's settle window (4 s) before this read, since
  RIGHT can handle a batch after the read that followed it was answered (the lead's ruling A1 on FR-083) — in its current
  form — a held entry's SET, a cleared one's CLEAR — since the record does not say which batch (ruled on the fork's first
  review pass). It re-sends no LIST (C3 X3M0, decisions BB (1)): the LIST riding before the next answer and the idle
  SETTLE (P9) carries the list's current mark, and their absolute cursor sets the cursor a dropped re-staging's shift
  would have moved; a LIST of its own in that batch made an adopted notch's COMMIT a DISCARD (P3).
  **A refusal record naming mode 26** (decisions BS.3, 2026-11-20) gets the repair one naming 27 gets — the whole
  table again and ONE keyframe — when a message the phone wrote since the read before the last, or less than 2 × the
  cache count's settle window (4 s) before this read (A1: the count re-reads every 500 ms while RIGHT catches up, and
  RIGHT handles a batch up to about a second after LEFT's ack), carried a mode 26 with another sub-message after it (a
  CLOSE the close-first rule put at a batch's head, §5.6; the wrap's PLAY ahead of the rules' tail; an answer with the
  SETTLE or the notice's PLAY behind it): the refused sub-message ended its batch on RIGHT, so what followed did not run
  there. With no such message in that span (a mode 26 alone in its message, or last in its batch) only that message and
  its batch's present were lost, the next present goes whole, and nothing is sent. The repair always asks its keyframe;
  one a refusal's own outcome-2 body asked (§5.6) and not yet sent is the same keyframe (A2). **None of these three
  repairs** (a record naming 27, one naming 26, a batch dropped whole) **is made at a read whose own flags show BIND
  gone** — a release point on RIGHT (a lapse, a release, mode 11): the session that follows starts with its warmup
  keyframe and P1's batch; a `repair` note says what was not repaired (A3). **Against a standing refusal** (the lead's
  ruling on B083-rr, 2026-11-20), both repairs a refusal record asks — this one and the one for a record naming 27 —
  share one rule: after a repair, a new record naming 26 or 27 at a later read, with no read between showing the
  record unchanged, is journaled and not repaired; a read with the record unchanged, or a session start, re-arms it.
  One latch serves both modes: either repair re-sends the whole table, and a condition that refuses a 26 refuses a 27
  too, so a 27 at the read after a 26's repair is that repair's own table refused. (Without it, a table message the
  phone builds wrongly — refused at every whole-table re-send — was a keyframe at every read; a table left not as
  believed on RIGHT is already the rules': a fire on the old table is judged by P3 or the tap rule and DISCARDed.)
  **Its cost, declared** (decisions BV; FX-083 A8): an independent refusal at the read after a repair, with no read clean
  between, is not repaired; on the firmware a mode 27 or 26 refused for a reason the two share is refused again at the
  next such message — 14 needs the engine word left held, 15, 3 and 9 come with a release point, 12, 5 and 1 recur with
  the same message — so two independent transient refusals inside one read span are the model's induced ones; the
  sequence fuzz counts that exact shape apart and fails every other.
  Each case is a `local` note naming the record and the messages sent. Without DamageCaps bit 10, or below stage 4,
  the phone sends no mode 27, no COMMIT, DISCARD or SETTLE and applies scroll messages and clicks as today: byte for
  byte today's start. The start's bytes are pinned per stage and per `Taps` value.
- **P2 one ordered flow.** A 115 enters the shell through the same ordered event flow as the stock input events, in
  arrival order, so a stock message is handled after every 115 that preceded it on the link.
- **P3 a scroll that drew.** The phone adopts the 115 only if all hold: it is fresh (P8); field 7 is the list in front
  with no modal or popover over it; field 17 equals the phone's current mark for that list; fields 10–14 equal the
  phone's own prediction (the entry's program and P0..P3 from its own staged list at the 115's cursor), or its
  prediction from a staging it still holds — the old records of a row switched into fresh space (P9; decisions X; DM2:
  as ruled; the built form may add detail); and the 115's cursor differs from the phone's row by at most (n + 1) ×
  |step|, n the owes this 115 added for missing reports (P5). **Adopted:** row := the 115's cursor (one working-copy
  op). **Otherwise:** it applies the gesture itself as today. **The answer goes per bound slot, once per batch** (not
  per report). A slot is answered in a batch when a report of it was handled since its last answer or something else
  moved its row since (D0). The answer is **COMMIT(slot, S, list, cursor, prog, P) of the newest adopted report only
  when every report of the slot handled since its last answer was adopted, nothing else moved the phone's row since
  (P4's application, P5's unreported scroll message, a refused report applied as today) — and then the batch carries
  only the drawing subs that do NOT meet the slot's areas once END is applied to the model: the cells inside the areas
  that still differ from the truth stay dirty and go in a LATER batch, over the adopted picture — **not before the
  adopted fire's motion has ended on the glasses: the phone holds them until the newest adopted report's arrival plus
  (T + 1) × P** (ruled 2026-11-19, decisions AF.7, AL.2: sent earlier, the instance's remaining steps paint over them
  and nothing presents them again; a draw that reaches into the areas during the wait is held whole and goes with
  them; a keyframe or reseed ends the wait; pacing on the shell's loop, never a wait on a send) (ruled 2026-11-18,
  decisions AA.1: with the whole list moving, the earlier form — a DISCARD whenever a drawing sub met the areas — made
  every notch over a row whose staged picture was merely older than Main's a snap-back; nothing inside the areas is
  drawn before the END, so the defect that form guarded, END written over a frame, cannot occur; a keyframe or reseed
  batch is still answered by DISCARD); otherwise DISCARD(slot, A + 1 − 0x4000, list, row) after the
  drawing subs**, A the last S the slot's previous answer covered (S_heard at the session start); the lens's compare is
  signed 16-bit, so the bound also reaches a lens numbered behind RIGHT (a SET that landed between the two lenses'
  handling of one gesture, a mode 27 lost on LEFT alone) — the frame that draws its row rides the same batch, so the
  lens goes from the local picture straight to the phone's, never back through the old one. **Every report handled
  before a batch is answered by that batch's answer.** DISCARD from A + 1 − 0x4000 stops every local instance opened
  since the last answer on both lenses, whatever each lens did with the later fires and however its numbering stands —
  one whose report was lost included — and writes nothing into the shadow; on RIGHT every local older than A + 1 is
  already answered. A tap's report is never committed: a batch that answers one sends the slot's DISCARD (the tap rule
  below) (D0). A batch that also carries a LIST for the slot's list of its own — a new staging's, or one P1's re-sends
  put there — and not only the LIST with shift 0 that rides before every answer (P9), answers with DISCARD, placed after
  the LIST and naming the row in the LIST's staging (D0; V-src `LocalRules.tail`). This rule replaces P4's and P5's own
  DISCARDs for a bound slot.
- **P4 edge and refused.** The gesture is applied as today, so the slot's answer in that batch is a DISCARD (P3); a
  LIST rides the batch when the phone refills the list. A refusal 5 or 12 of a fire is journaled with its reason.
- **P5 the echo, counted.** Every 115 the phone handles owes one stock message of its kind (a scroll message for ids 4
  and 5, a click for id 0). **An owe of either kind may never be paid:** stock sends no scroll message for a notch
  inside its rubber band and sends a queued one at a band's end, and sends no click for a single tap inside it (§6.1).
  A 115 showing g missing S since S_heard adds max(0, g − u) owes of either kind, where u counts the stock messages
  applied with no owe since S_heard (each already stood for one missing report) — except a click from a tap that
  matched no entry, which stood for none (the click, below; D1); then u := 0 and S_heard := S. A stock
  message consumes an owe of its kind — a scroll message one of its kind and direction (a 115's own owe takes its id's
  direction: 4 the next row, 5 the one before) — else one of either kind; a scroll message of the other direction is no
  echo of that report. **With none it may pay, it is unreported** while the phone holds an
  entry of its kind for the list in front (SET sent, no CLEAR since): a scroll message is applied as today and u += 1 —
  it moved the phone's row, so the bound slot's answer in its frame's batch is a DISCARD (P3); a click, see the `Taps`
  setting below. With no such entry it is unbound and applied as today, nothing more. **Click owes clear at every SETTLE
  sent. Scroll owes and owes of either kind clear at an idle SETTLE and at a session start; at a burst's lone SETTLE,
  with the bound list in front, they are carried**: they stay open, by direction, for 250 ms each after that SETTLE
  (the rubber band sends one queued scroll message per band end, §6.1 — on his glasses the queued messages of a fast
  burst came 194–240 ms apart, up to 2.3 s after the burst's last report, measured on APK 0.81), so a scroll message
  the band held back past the SETTLE pays its owe instead of being applied as an unreported notch (that session: 13
  such in 355 notches, each a second move of the row and a jump of both lenses — `HANDOFF.md` §98.6). A carry ends
  when it runs out (read at the next stock message, the next burst's first report and the next SETTLE), when the
  list leaves the front — with no burst open, and inside a burst once that burst has joined a carry (a tap's report
  opens a burst and its act opens a window, whose own notches the joined owes would otherwise swallow; the cost: a
  scroll burst that joined a carry and is covered mid-burst loses its own scroll owes with it, and under a notice
  without focus echoes still queued in the band then reach Main with no owe; a burst that joined no carry keeps its
  owes through a cover) — at BIND read off and at a session start. **A withdrawal under the list's own place** (its
  count, a row's form, the wheel's block meeting it, the poll dropping its staging, a height or depth change: the list
  unbound while its place — Main, the open wheel, the window's list level — stays in front with nothing over it) **is no
  leaving:** the owes and the carry are kept as if the list were in front — the lone SETTLE carries them — until that
  place changes or is covered (another window, a Select into a level, Back within the window, Settings' adjust level,
  the switcher, a cover: they end then as at a leaving) or the list is bound again (they stay with it in front); while
  kept they are paid or run out as a carry's (decisions D6; a notch adopted just before a withdrawal, its stock message
  after it, moved the row twice). What is kept is the place, not the owes open at the withdrawal (decisions D19): it
  lasts exactly as long as the place, and owes running out or paid end nothing of it. So **the mirrored order is
  covered too**: after a withdrawal with no owe open, a notch RIGHT still draws on the old entries before their CLEARs
  land is reported with no list in front and applied as today with its owe; that burst's lone SETTLE carries the owe as
  a kept one, and its stock message, held by the band past that SETTLE, pays it (`LocalRulesTest`'s
  `aNotchOnAListWithdrawnAtRestIsCarriedPastItsSettle_D12`, the fuzz's seeded S39). The residual is every carry's: an
  owe whose message never comes takes the window's or Main's next notch on the unbound list inside
  its 250 ms, one notch at most an owe. A carry still running when a new burst opens joins
  that burst's owes: they do not run out inside that burst, and its lone SETTLE carries what is left again for
  250 ms each from then. The carry's length is not capped and is counted (`carryMaxMs`; decisions BO, BR). u clears at a session start and when S_heard advances. Until an owe clears, an unpaid one can swallow
  one later unowed stock message — an unreported scroll message, which the next report's cursor (P3) or the SETTLE
  repairs; inside a carry, the message of a notch the lens did not report, which is then lost (none in that session
  against the 13 late echoes) — under a withdrawn list's kept owes, the window's own next notch, whose list is
  unbound; or a click whose 115 was lost, which is then neither acted on nor journaled
  `no-report`. **A gesture made on the phone's or the PC's screen** (the mirror, the preview) enters as the ring's
  but is marked so: it is no stock message, the rules do not read it, it is applied as today, and the slot's answer
  names the row it moved (P3: something else moved the row). The phone never waits for a stock message after a 115.
- **P6 gaps** are P3's bound: a jump larger than the missing reports can explain is not adopted.
- **P7 SETTLE.** A burst is open from a report until the SETTLE sent alone **Q after the last report with every 115
  answered** (P3): SETTLE(0xFF, S_heard + 1 − 0x4000, the bound list in front or 0xFF, its row, age), behind that
  list's LIST with shift 0 when it names one (P9). **SETTLE's S lies 0x4000 below the next S**, so every local
  instance held at least `age` is reached, on a lens numbered behind RIGHT too; `age` alone protects a fresh fire. (A
  lower bound kept since the last SETTLE decided no outcome in 2,000 fuzzed sequences once the bound was wide, and was
  removed: stage DP2's fix round.) While BIND is in force and no burst is open, **every batch the
  phone sends carries one SETTLE** with the same fields — under a cover too, where it names no list (12 B with its
  length; the compositor keeps one sub back for it, as for a CLOSE while an instance is open, R2 B-N5) — so a gesture
  LEFT alone handled at idle is ended by the next frame. Constants: `age` ≥ the round trip's p90 plus one period; Q ≥
  `age` plus the longest bound program's (T − 1)·P (values after §6.9). A scroll message the band holds back past the SETTLE meets a carried owe (P5), so Q has no
  floor for it. A fresh fire crossing a SETTLE has held for less than `age`, so it is
  untouched and gets its own P3 answer.
- **P8 stale reports.** A 115 whose S is not after S_heard (signed 16-bit), or whose uptime precedes this session's
  arming, is dropped and journaled.
- **P9 writes, in stream order.** No PLAY into a bound slot. Cache writes cannot share a batch (§6.5), so: records a
  LIST will name are written first, into free cache space; a record or program a live list or entry names is not
  overwritten in place while a burst is open; a row whose index or identity changes moves through fresh space and a LIST
  with a new mark, a program through fresh space and a SET, and the old space is reused only after that LIST or SET in
  stream order (both lenses apply it before the reuse). **Staged rows kept current** (decisions X; DM2: as ruled; the
  built form may add detail): a row whose picture changes is re-staged into fresh space and switched by the one table
  update that names it, its mark kept, never rewritten under a table that still points at it — so the phone can always
  tell from a report which staged pictures its fire drew; the old records stay a staging a report may name (P3) while
  the phone holds them, never past its writing over them; a staged row merely older than the window's truth is not a
  reason to discard: the phone's END for the fire is taken from its own copy of the staged records (P10), the answer is
  a COMMIT, and the ordinary repaint brings the changed cell; a report naming a staging the phone no longer holds is the
  only discard keeping rows current causes (`snapback cause=restaged`). The re-staging is paced by the row: one is
  written again no sooner than 5 s after its own last write, whatever the others do, the row owed longest first — so
  a row that changes by itself takes its list off offer for one write in 5 s and no more, and a row changed once is
  written at once; a row a return holds (§8.9 "A return") waits for no pace, as its list is off offer already — only while the list's window is in front, no burst is open and nothing is in flight (below ladder
  stage 5, where only Main's list is bound, 5 s after the last write of any row); with another motion asked the pans
  are re-made before a further row is written; **Main's base staging** — the atlas first, then its records, counted — **goes while BIND is in force and Main is
  in front, or behind the shell's own clock screen** (which always wakes to Main; never behind a window's exclusive
  screen, never asleep), painted for the layout the wake brings; **behind the clock the list stays unbound** — no
  SET, LIST or entry — and no row is re-staged there; the wake's first flush binds it by the return rule, so the
  first notch after the wake is local once that flush has landed (APK 0.83; his first notches after a session start
  were phone-drawn for 12 s on 0.82, `HANDOFF.md` §99.3); its bytes are journaled (`mainstage` notes). **A change of a row's form in the strip** (its text or icon as
  every row shows it): at every cache size the list is withdrawn (CLEAR), the row written and the list bound again
  (about two flushes unbound; the return names the row, above) — one strip (decisions BC O1). A window's list (§7.11)
  has no band forms: its row whose form changes goes the same way, its strip segments alone (every strip row that
  shows the row), its mark kept. On a 256 KiB session
  the atlas keeps 96 KiB, less the 4 KiB transition region with EFFECTS in force; the bound lists' region is 128 KiB,
  the stage reserve 32 (decisions AU.1); Main's band slots are sized per row, with two spare slots of the largest size. At stage 5 the
  switcher's wheel keeps its pictures and programs resident as the region's first tenant from its end (at most 20 KiB,
  a cell per registered window): staged in idle after Main's staging, after a window's list in front is staged and
  counted (the block's place reserved by its size first, so the list is laid out under it; decisions DF finding 2), after
  the first wanted strip of a document Page staging serves in front is written or refused (its place reserved the same
  way; decisions DM 3, DP 9), and before Page staging's other strips; rewritten in place record by record while the
  wheel is not bound — closed, or open before its offer holds, when only what the offer needs is written (the block
  where none is placed, the item table for this open's order, the programs for its geometry; CK A5) — not placed past
  20 KiB, and dropped when Main's staging is laid out over it. While the switcher is open it is bound as glasses list 2
  once every condition of the offer holds (its item table this open's order, its programs this open's geometry, timing
  and `Switcher` choice, every write counted); the `wheel` note at each close says whether it was bound at the open, or
  after how long, and who drew each notch. Records that only an unbound list names (the switcher's wheel while it is not
  bound) may be rewritten in place; the list is offered again only once field 17 counts every such write. A staging that did not fit is tried again at each session start and when the rows' drawn content changes
  (decisions AF.6, AL.1: the key is what the rows draw, never a value that moves without the picture). COMMIT, DISCARD and SETTLE only while the lease is held and BIND is in force — never in Silent Mode, never
  into a released lease. Each of them that names a list rides behind that list's LIST with shift 0 (12 B, idempotent),
  so a lens that missed a LIST — lost, or refused there — holds the current count and mark whenever an answer is checked
  and is never refused for a stale count; the miss heals at the next answer with no evidence (decisions U). Before a
  mid-session disarm of BIND (the probe path): DISCARD(0xFF, S_heard + 1 − 0x4000 as it stands at the disarm, 0xFF, 0)
  after every 115 heard is answered, waited to its ack (it reaches every local instance either lens can still hold;
  decisions AA.3); without one the disarm is not
  sent and a note says so (§5.8's rule for ENGINE). At a carried-lease start the start's FLAGS_SET may clear BIND with
  no DISCARD (the warmup keyframe closes every instance, R1.17). **The cache count (field 17) sees every write.** Every
  cache write the phone sends — an atlas chunk, a staged record's piece, a transition's records' or lists' write — is
  booked at its send and counted at its acknowledgement, and every such acknowledgement restarts the window in which a
  short reading counts for nothing. A count reading is sent only when no booked write is unacknowledged; a cache write
  sent while a reading is on its way voids that reading — its answer is dropped whole and the reading is asked again —
  so no answer can hold a write its counts lack (C3 X6T, decisions AW). **An atlas write acknowledged and not yet judged
  is never dropped unsent** (FX-083 B1): when the count re-bases after a lost write, and at a rebuild that keeps the
  atlas, those writes go once more through the shortfall's re-send, and the keyframe that follows a counted re-send
  follows them too — a write LEFT acknowledged may never have reached RIGHT, and no later reading would call it short.
- **P10 the mirror.** A bound list's areas are unknown on the panel from the first report of a burst to the SETTLE that
  ends it; the model applies COMMIT's END only, in stream order, painted from the phone's own copy of the staged
  records the COMMIT's program and P0..P3 name — the pictures the fire drew, current or older than the window's truth
  (P9, decisions X); **the batch's diff is taken with COMMIT's END applied**, so an adopting batch does not send the
  list's area again; the truth oracle on the shadow stays exact. A bound program's area pair holds only pixels whose END
  the phone paints from staged records. A surface whose plane regions give different lens footprints row by row clears a
  margin of its disparity beside itself, so that one rectangle per lens is wholly its own (the switcher's wheel at stage
  5: a d-px black margin either side of its panel, `DESIGN.md` §4.3).
- **The bound list is the list in front.** The phone keeps entries bound only to the list in front: it CLEARs a list's
  entries in the batch that draws anything over it or in its place (another window, a modal, a popover, the keyboard)
  and SETs them again in the batch that brings it back. A fire that lands before the CLEAR fails P3's "in front" and is
  answered with DISCARD. A notice box on screen is a cover whether or not it holds the focus (decisions AF.1).
  **Every return of a list to the front — a cover's, a withdrawal's (P9), the first offer after a start — names the
  phone's CURRENT row in the batch that binds it again:** after its SETs and LIST that batch carries DISCARD(slot,
  A + 1 − 0x4000, list, row), a burst open or not, because a gesture applied as today while the list was away moved
  the phone's row and not the lens's cursor (ruled 2026-11-19, decisions AF.2; counted `rebind`, not a snap-back; a
  DISCARD of a slot with no instance stops nothing and sets the cursor, §6.5). At a start the idle SETTLE follows it.
  A surface that draws over a bound list and is itself bound — the switcher's wheel (`DESIGN.md` §4.3), glasses list 2
  — is the list in front while it is open and offered: the list under it is CLEARed as under any cover, and the wheel's
  entries (6 and 7 for its notches, the report-only tap at the first entry number it does not use, 0) are SET in the
  same batch, after its LIST-RING; the return rule names the row of whichever list comes back. Two lists may share one
  slot, one bound at a time; the slot's answer (P3) spans the change. An open wheel that is not offered is still a
  cover: no list is in front under it.
  **An ask's rows** (`POPOVER.md` §3.5; at stage 6 only, §8.9 "An ask's rows") are the other surface of that kind: while
  the ask holds the focus with nothing drawn over it or in its place and its staging is offered, it is the list in front,
  glasses list 3 in slot 0. The list under it was CLEARed in the batch that drew the box (a cover from its arrival); the
  ask's entries are SET at its focus: 3 (down), 4 (up) and the report-only tap 5 — a window's list's numbers, one bound
  at a time. A notice box without the focus stays a cover
  (decisions AF.1); a focused ask not offered is one too.

**Taps.**
- **P11 the act is the phone's,** on a row of its own staging, always. Every irreversible act opens a CONFIRM worded by
  the phone from its own data, Cancel at rest (`CONTRACT.md` §4.3, `DESIGN.md` §1.7); taps on a confirm go through the
  phone exactly as today.
- **The `Taps` setting:** a Settings row beside `Long-press` — `phone` · `report` · `glasses` — kept on the PC record
  with the phone's working copy; **its default is `report`** (Adam, 2026-11-18, on the lead's recommendation), `phone` the other candidate. It has effect only on a bit-10 build at stage 4. **`phone`:** no tap entry is
  SET; a click acts on the phone's row as today. The residual: a tap inside the window between a lost scroll report and
  its correction acts on the phone's row, one before what the lens showed; an irreversible row still opens a confirm
  naming its target. **`report`:** one report-only tap entry (eventId 0, devType 4, step 0, the list's slot, prog
  0xFFFF; §6.3) beside the scroll entries: the lens draws nothing, the phone acts by the tap rule on the 115, and the
  click is its echo. **`glasses`:** one tap entry with the press program (eventId 0, devType 4, step 0, the list's slot,
  the press program): the press picture too. A list that stages no press program takes the report-only tap entry under
  `glasses` as under `report` (the switcher's wheel: its centre is already at the screen plane, where a press would hold
  the row in place, §6.9). **Switching** mid-session sends, in stream order, SET of the tap entry in
  its new form (on, or between `report` and `glasses`) or CLEAR of it (off); nothing else changes — no FLAGS_SET, no
  re-arm, no keyframe. A switch whose message does not land is repaired from the next tap 115's form (the table
  repair, below).
- **What a dropped tap shows.** Under `glasses` the press going out is the signal. Under `report` — and under `phone`,
  as today — a tap the phone does not act on shows nothing on the glasses; under `phone` a tap inside a rubber band
  does not reach the phone at all. No notice is built (§6.12): `tapdrop` carries the `Taps` value (D1), so the trial
  week counts the drops the phone sees per value. Whether a dropped tap may show nothing on `report` is Adam's, put
  to him with the default.
- **A tap inside a rubber band** (§6.1: stock sends no click; the hook still fires). Under `phone` it does nothing —
  no act, no note, as on stock. Under `report` and `glasses` its 115 carries it and the tap rule acts on it; its click
  owe is never paid (P5). Under C2 the highlight moves within the guide's 10–20 ms, so a tap about one band after a
  scroll becomes natural — the reason for the recommended default.
- **The tap rule.** A tap's 115 that carries fields 7, 8 and 17 (every outcome but refused 3 and 14) is acted on —
  the act on row R of list L, the phone's own — **only if all hold:** (1) it is fresh (P8); (2) field 7 is the list in
  front, with no modal or popover over it (the phone's focus, not the lens's); (3) field 17 equals the phone's current
  mark for L; (4) field 8 is not lost and equals the phone's row index in L, **or differs from it by at most n × |step|
  — n the owes this 115 added for missing reports (P5), |step| the largest of L's bound scroll entries — and then
  R := field 8 (one working-copy op) before the act**; (5) when fields 10–14 are carried, they equal the phone's own
  prediction of the tap entry's program and parameters at that cursor — a difference here with 1–4 holding is a
  divergence (a `divergence` note and a keyframe, §5.6). Then the phone acts on R, and the slot's answer in that batch
  is its DISCARD (P3), after the act's first frame (a keyframe needs none). **If any fails, the phone acts on
  nothing:** the slot's DISCARD, with the frame that draws its row when the lens's cursor differed (alone otherwise),
  one `tapdrop` note with its cause, and the press goes out — the tap is lost, said once, never applied to another row.
  A tap 115 refused 3 or 14 is dropped (`tapdrop`, `refused-3` / `refused-14`). Sequence gaps enter only through n: on
  RIGHT a gap is a lost 115, and a lost scroll that drew moved the lens by its step, which n allows; a scroll the phone
  heard and refused leaves no gap, so (4) fails and the tap is dropped; an unheard tap moved nothing; after a
  re-staging the same index names another row until the LIST lands, which 3 catches.
- **The click** is consumed as its tap 115's echo (P5, kind click), whether that 115 was acted on or dropped. A click
  with no owe is read against **`tapsLive`**: true when RIGHT has shown it holds the tap entry this session (a tap 115
  has arrived from an entry the phone holds for that 115's list, or a telemetry read shows field 39 bit 0) and BIND is
  in the flags in force (field 3); false at each session start, at any release point the phone causes, at a tap 115 from
  an entry the phone does not hold for its list (C3 DW-2c), when it sends CLEAR of the tap entry, and at a telemetry read
  without that bit or without BIND in force — field 39 keeps its bit across a hand disarm of BIND, which clears nothing
  (§6.8), while every tap then passes through unmatched (ruled on the fork's first review pass). **While false**, the
  click came from a tap that matched no entry — `bind_live` 0 after a release point the phone has not yet answered, the
  tap entry's SET not yet confirmed, or BIND disarmed — so it stands for no missing report: it is acted on as today and
  is not counted in u (P5) (D1). **While true:** under `report` it is acted on as today, since the lens pressed nothing,
  and counts in u (P5); under `glasses` it is dropped (`tapdrop`, `no-report`: its 115 was lost and the lens may have
  pressed another row), and the slot's answer in that batch is a DISCARD (P3) (D0). A tap fired before a switch lands is
  judged by the tap rule if it produced a 115, whatever the setting is by then; a click with no 115, by the rule of the
  setting in force when it arrives (D0).
- **A scroll fired within a round trip after a tap** that the phone answers is stopped by that DISCARD (its tag is
  after the tap's) and drawn again by its own COMMIT: move, stop, land. Rare in the trial week, where only Main's list
  is bound and its taps open windows.

**The table repair** (the class, ruled 2026-11-18). A mode 27 that did not land — lost, or refused on one lens —
leaves the lens's table different from the phone's belief. The phone converges on the evidence a later 115 or stock
message gives, **by re-sending the one object the evidence names**: journaled, in the next batch, after its drawing
subs as every mode 27 (§6.5). Each re-send is idempotent — a SET writes its entry whole, a CLEAR removes one — so a
spurious one, from a report fired before a real change landed, changes nothing. No firmware change, no new message.
**A LIST that did not land needs no evidence:** the LIST with shift 0 that rides before every answer naming its list
(P9) heals it at the next answer — it replaced this repair's own LIST re-send (decisions U). The evidence for a 115,
tested in this order (the first that holds decides; a second difference shows at the next report), then the stock
message's:
- **A 115 from an entry the phone does not hold for the report's list** (field 4 against field 3: never SET this
  session, or CLEARed since — a cover, a switch to `phone` — or held for another list: two lists hold one entry number
  over time, the wheel's report-only tap entry being Main's 0, so a batch lost on RIGHT leaves the old list's entry
  there, C3 DW-2c) → that entry's CLEAR; or, when the phone holds the entry for the list in front, that entry's SET in
  the front's form, which replaces the lens's entry whole and is idempotent where the report only predates a change
  that landed (a CLEAR there would remove the new front's entry). Under `phone` that is any tap 115; under a cover, a
  fire whose CLEAR was lost, which otherwise draws the list's motion over the cover at every notch (D1).
- **A 115 whose mark** (field 17) is not the phone's current mark for its list → no re-send of its own: the slot's
  answer is a DISCARD (P3), which carries the list's LIST with shift 0 before it (P9); the report's other fields are
  not read as evidence (they come from another staging).
- **A tap 115 whose form disagrees with `Taps`** — fields 10–14 carried under `report`, absent under `glasses`, read
  only on outcome 0 and refused 17, the two bodies that carry them for an entry with a program (D1) → the tap entry's
  SET in its current form.
- **A 115 whose fields 10–14 differ from the phone's prediction** (P3's for a scroll, of any staging it still holds,
  read only on outcome drew — a refused fire leaves field 8 the old cursor while 10–14 were computed at the new one
  (§6.5), so a scroll refused 19 under a transition's owner is no evidence, C3 X3M0, decisions BB (2); the tap rule's (5)
  for a tap),
  **or whose fire was refused 5 or 12**, with its mark and its form agreeing → the SET of the entry field 4 names: a
  SET that changed an entry's program and did not land leaves the old one on the lens, so every notch snaps back and
  every press tap is dropped (D1).
- **A stock scroll message applied as unreported** (P5: no owe, a scroll entry held for the list in front) **when no
  scroll 115 of that list has been handled since the last SETTLE sent** → that list's scroll entries' SETs, in the
  batch that carries the next SETTLE (D1). A notch whose list holds no live scroll entry on RIGHT takes no S and sends
  no 115, so P5 applies every such notch as today and none is ever adopted. The bound is the text's own: a notch's
  own 115 always precedes its stock message (§6.1), so waiting finds no later one; what waiting can bring is another
  notch's 115 showing the entry live. Inside a burst the next SETTLE goes Q after the last report (P7); at idle it rides
  the message's own frame batch (every idle batch carries one), so a single notch whose 115 was lost re-sends
  spuriously.
The evidence never changes how its report is judged: P3 and the tap rule judge it as any other. So until the
re-sent object lands, a notch meeting the old entry snaps back, a tap meeting the old press form is dropped (`item`),
and one meeting the old report-only form under `glasses` is acted on without a press. A batch that already carries a
message for the object (a SET or CLEAR of that entry, a cover's or a return's) sends no re-send: that message stands.
A SET is never re-sent for a list that is not in front: the batch that brings the list back SETs its entries (D1). A
refused re-send takes P1's paths (the refusal record naming 27 or a batch dropped whole, the refused flush); a lost
one repeats at the next evidence. **Not built:** a re-send of a
tap entry whose SET did not land at a start or a return. No 115 names it; its taps act as today's clicks (`tapsLive`
false), and the list's next return from a cover or the next start SETs it. Field 39 shows it, and nothing reads that
for a re-send.

**Counting** (so the snap-back and drop rates are measured numbers; one note per event, a fixed `key=value` detail
that `tools/journal_report.py` counts by cause):
- **`snapback`** — every DISCARD the phone sends as a slot's answer for a scroll (P3, P4, P5), every SETTLE that RIGHT
  reports stopping something (a 114 outcome 1 for a local tag; a same-slot fire's close sends none, §6.2 step 11):
  `cause=` `lost-report` (P5, or an S gap) · `restaged` (mark or prediction differed: the report names a staging the
  phone no longer holds — never a row merely older than the window's truth, P9) · `focus` (list not in front, a
  modal) · `link` (a start's keyframe closed local instances) · `owner` (a fire refused 19: a transition's owner in its
  close set, §7.3; C3 X3M0) · `burst-end` (SETTLE stopped one on RIGHT) · `refused`
  (COMMIT, DISCARD or SETTLE refused → keyframe) · `edge`; with `S`, `list`, `cursor`, `row`, `mark`/`markNow`, `ms`
  (115 receipt to answer), `frame` (yes/no).
- **`tapdrop`** — every tap not acted on: `cause=` `stale` (1) · `focus` (2) · `restaged` (3) · `moved` (4: a
  difference the missing reports do not explain) · `lost` (field 8 0xFFFF) · `item` (5, with its divergence note) ·
  `no-report` · `refused-3` / `refused-14`; with `S`, `list`, `cursor`, `row`, `mark`/`markNow`, `taps` (the setting
  in force, D1).
- **`local`** at each telemetry read: fields 35, 36, 38, 39 and the session's counts — taps acted, taps acted after a
  correction (4), taps acted without a press (17), drops and snap-backs by cause, SETTLEs sent, echo owes left at each
  SETTLE. LEFT's stops are not visible (LEFT cannot report); the count of SETTLEs sent bounds them.

### 6.8 Flags, telemetry, capabilities, the ladder

- **Flag bit 4 BIND** (needs ENGINE and DRAW2; checked at every fire and mode 27 under the word, so a FLAGS_SET of BIND
  alone is taken, status 0, and every fire is then refused 15 and every mode 27 refused 9 — DRAW2 comes first in
  its order, §6.3 — or 15 when DRAW2 is armed and ENGINE is not, as §5.8 states for ENGINE). It clears at
  every release point (§3), with `bind_live` and S; it is refused without the lease (status 3). A disarm closes nothing
  and clears nothing.
- **Telemetry:** `35` matched events since boot (every S taken, whatever its outcome) · `36` the last S (0 after a
  release point) · `37` the last fire that drew: its µs from the hook's entry to the end of the copy hook's drawing
  of its first drawn step — step 1, or the first one drawn when step 1 was passed over (a DWT difference, §4's
  calibration; omitted until one this boot; not updated by a fire whose counter was found stopped at its end; a report-only fire draws nothing and
  leaves it) · `38` reports whose send returned non-zero since
  boot · `39` the event ids with a live entry on this lens, bit n for event id n (bit 0 the tap entry of either form,
  4 and 5 the scroll entries), 0 while `bind_live` is clear — computed at each read from the table without the word (a torn read
  costs one wrong `tapsLive`, set right at the next tap 115). 35, 36, 38 and 39 are always sent on a bit-10 build; the
  record's compile-time bound grows with them (R1.19).
- **Reasons:** 17 a tap fire whose close set holds a local instance (nothing closed) · 18 a fire on a list whose cursor
  is lost. 14 and 15 extend to mode 27, the fire and mode 26's subs 3–5 (15: BIND, and `bind_live` at a fire).
- **DamageCaps bit 10:** the hook, mode 27 (the report-only tap entry included), mode 26's subs 3–5, notify 115 and
  114's outcome 3, mode 28 and DRAW's h0, h1 and anchor, telemetry 35–39, reasons 17 and 18, flag bit 4. The phone
  sends none of them without it.
- **Stage 5 = EFFECTS** (flag bit 6, with stage 4's flags) is §7.9's; its hold-back is stage 4's below.
- **The ladder gains stage 4 = BIND** (with stage 3's ENGINE and the rest), set by hand as C1's stages are (`probe
  c1=N`), never advanced by itself; a hand `flags=` probe cannot arm bit 4 beyond the stage. Its rung is recorded before
  its FLAGS_SET (R2 B-M1's shape). The tap entry is SET at stage 4 only: report-only with `Taps · report`, with its
  press program with `Taps · glasses`.
- **What the phone persists** (on its own storage, written before the arming it records; not held in transport memory,
  so a restart of the phone's process — every APK install, M — loses nothing): the ladder stage (0..5, §7.9; 0..7 with §8.7), the `Taps`
  row, the time of the last session in which stage 4 was armed, the last `case` note with `in case 1`, and the
  hold-back (its time and reason). Each start re-arms what is persisted. **This extends §5.8's stored stage (build
  C1-P) with the rest of this list.**
- **The hold-back for stage 4** (a fault in the hook comes at a gesture, any time, so C1's 120-s window does not apply
  to this stage): at a start the phone holds stage 4 back — it arms stage 3 and says so once, as a `keeper` note and a
  `holdback` fault ("local input held back until tomorrow's first start: a lens restarted at HH:MM while it was on;
  Settings · Local input re-arms it") — when, since the last session in which stage 4 was armed, it has seen **RIGHT's
  reset** (the `the glasses reset` note; the reset placed at now − uptime on the phone's clock) or **LEFT's
  reboot-like link end** (not one the phone made) **less than 60 s before that start, and no `case` note with `in case 1` came between the last arming
  of ANY rung and the reset: a case-in excuses nothing once an arming followed it.** It is lifted at the first start after a `case` note with `in case 1` received after the hold-back was
  set (the evening case-in), or failing that at the first start on a later calendar day (04:00 local), or by the
  Settings row `Local input · re-arm` on the glasses or `probe c1=4` by hand (the same act at a stored stage 4; at a stored 5 the row keeps the stage, §7.9). A reset that follows a case-in, with no arming between, holds nothing back; a flash
  restarts the glasses outside the case and holds stage 4 back for that day (or until the row). It arms
  stage 3 and leaves the stored stage as it is; stages 1–3 keep §5.8's rule. The overnight charge does not restart the
  glasses (708 h of unbroken uptime across five nights, M): the day's first start re-arms stage 4 with no hand action.
- **Under the hold-back a further restart lowers the stage ARMED, never the stored one.** By §5.8's window (within 120 s
  after an arming that left stage 1–3): RIGHT's reset, or an end of LEFT's link under 60 s before the start, takes one
  from what the last arming left — six restarts of LEFT, each 10 s after its arming, arm 3, 2, 1, 0, 0, 0 with a stored
  7 — said as §5.8's hold-back is, with the stored stage named. Under one hold-back the stage never goes up: RIGHT's reset
  first seen by the arming's own read of its first start, while the last arming is still the one from before it, leaves 3.
  The end of LEFT that SET the hold-back arms 3; RIGHT's reset in the middle of an arming both sets it and takes the rung
  it followed. The lowered stage is the phone's memory only, and belongs to this one hold-back: what lifts the hold-back
  ends it, and a restart of the phone's process begins at 3 again. A restart weighed at the very start that would lift the hold-back is weighed first: that session arms the
  lower stage, the next start lifts. A further end of LEFT that lowers nothing (an absence, or later than the 120 s) is
  one `keeper` note at its start: the seconds, which of the two it was, the stage armed now, the stage stored.
- **What still lowers a STORED 4–7** on a build with bit 10: RIGHT's reset within 120 s of an arming that left stage 1–3
  while NO hold-back is in force — a start that ended between its first rung and BIND, the reset excused by a case-in that
  came after that rung, or no BIND arming on record yet — by §5.8's rule (a stored 7 becomes 2 after ENGINE's rung); an uncaught error of the app (to 0); `probe c1=N`. An end of
  LEFT's link never does. On a build without bit 10, §5.8's rule as it stands.
- **An absence is not a restart.** LEFT cannot report its uptime, so its link's end says only that the lens MAY have
  restarted: the note at the end says so (the hold-back is written then, so a restart of the phone's process does not
  lose it), and the next start decides. A start 60 s or more after the end, with no reset of RIGHT, lifts it and arms the
  stored stage; under 60 s it holds back. One `keeper` note says which, with the seconds. The 60 s (`LEFT_ABSENCE_MS`)
  stands between two figures from the glass: a restarted lens in reach was back in about 9 s (`CLAIMS.md`, September's
  link ends: 8.2–15.3 s; two at 35–38 s, where the first try failed), and four absences out of the phone's reach on 2026-12-20 and 12-21 took
  180 s to 19 min from the end to the start. They are counted on a clock that no wall-clock step moves and that runs on
  while the phone sleeps, from the FIRST end since a start last weighed one. RIGHT's reset is certain: it holds back
  however long the absence was. Two limits: a drop of LEFT under 60 s still reads as a restart; and a real restart of LEFT
  alone whose start comes 60 s later or more is armed again, and is held back only when it comes again within reach. A
  fault that restarts LEFT alone at every start BEFORE BIND goes out is held back at the second start and stepped down
  after it, whatever case-in came before the first: every start's rungs follow that case-in. (Not while the record holds
  no BIND arming at all: nothing is held back then, and the way back is `probe c1=0`, `tools/ladder.py 0`.)
  Where the phone's process ended during the absence, the hold-back stands until one of its lifts.

### 6.9 What waits on C1's measured numbers

C2's code and the phone's rules are built with P, Q and `age` as constants. C1's numbers on the glasses have set the
staged strip's shape and the period (the first two rows, below); the rest wait for C1's soaks and C2's trial
(`HANDOFF.md` §85's checklist):

| number | what it decides |
|---|---|
| field 34, the step's drawing µs by area — **read** (M, `CLAIMS.md`; the 114's fields 6, 7 and 9 on his pair, height 352, real text): the band and one row each side 25.3–28.5 ms a step, none folded; two rows each side 31.2–34.4 ms, one step of six folded on every notch; the whole list, 152,832 px a step per lens, 37.2–39.4 ms, one folded on every notch (each at P = 34); fitted, step ms ≈ 14.4 + 0.156 per 1,000 area pixels | the strip covers every row Main shows, at a period a step fits (below); still read in the trial: how long the ui_task waits behind a step (R2 A-N4) |
| the period P — **set** for Main by height (below): 39 / 46 / 52 / 59 ticks at 288 / 352 / 416 / 480; C1's four test programs at 34 drew every step (M, `HANDOFF.md` §91.7) | T × P of the list motion (the `Scroll length`); the one-period cost when step 1's try folds (the guide's tail) |
| fields 27–29 at 256 KiB | how many rows a list stages; the free space beside Main's staged records and the atlas (below) |
| field 33 under a working shell | how often step 1 folds at the thread's try → the guide's p90 |
| the 114 sequence gaps over the soak days | the loss rate of a notify sent from the ui_task on his link — the 115's sender path → the `no-report` and `lost-report` rates |
| the round trip's p90 (the journal's WAIT column, §5.8's notifies) | `age`, then Q |
| the lens-skew verdict for PLAY (eye, 240 fps video) | an upper bound on what he tolerates; a fire's skew (LEFT leads by one answer) is measured in C2's own feel session |
| the ladder on glass (hold-back, LEFT's end reasons) | how stage 4's hold-back reads them |
| the fast-spin probe (`CLAIMS.md`, still unmeasured #2) | the highest fire rate → the ui_task's load per fire and the COMMIT rate; scroll messages per notch at a fast spin — how the rubber band paces them on this build (§6.1; its length I) |

**Main on the trial surface** (Adam, 2026-11-18). **The strip covers every row Main shows** — the band and 2 rows each
side at height 288, 3 at 352, 4 at 416, 5 at 480 (blanks past its ends where Main has fewer rows than it shows, §6.4)
— so the whole list moves at every notch. His verdict after the scroll test on the glasses, which played the band
with one row each side, two each side and the whole list: "Both the first and second tests looked janky and
disjointed, due to not everything on the screen moving together. Only the third test looked good, but it did look
good." His rule for every later motion: what moves, moves together.

**The period is chosen so a step fits:** the fitted step time is 15.66 ms + 0.156 per 1,000 area pixels (the field-34
slope, its base from the first trial's own steps at stage 4; decisions AU.3), P = ⌈⌈ms × 1.024⌉ × 1.10⌉ ticks inside
16..128, and with `Scroll frames` Auto T is the most steps the `Scroll length` holds at P (`ListStaging.timing`,
`timingOf`; §7.12 for the fast path). At heights 288 / 352 / 416 / 480 the moving area is 114,688 / 152,832 / 190,976
/ 229,120 px a step per lens, the fitted step time 33.6 / 39.5 / 45.5 / 51.4 ms (M at 352, I at the other three), P
39 / 46 / 52 / 59 ticks and, at the default 300 ms, T 7 / 6 / 5 / 5; the press plays T 3 at the same P (stage DM2;
decisions V and X).

**What it costs** (I, from the measured step and §5.2's priorities): the display task draws a step at priority 45 and
the ui_task (44) — the hook, every image message, the stock dispatcher — runs between steps. At 352 a step is about
39.5 ms of a 44.9 ms period (P 46), so while a notch's motion plays a burst's next fire can wait up to one step behind the display
task before its hook runs (about 39.5 ms at 352, 51.4 at 480), and the phone's answer is applied between steps or after
the motion; the spec's budget of two thirds of P (R2 A-N4) is not met by design. No field measures that wait. The
trial reads telemetry 34 (a step's drawing µs: the wait's bound), 33 (folds at the thread's try) and 37 (the guide);
the 115's fields 15 (the uptime at each fire: a burst's spacing against the ring's least scroll gap of 224–282 ms, M)
and 16 (the fire's µs inside the hook); the 114's fields 6, 7 and 9 for each instance a later fire closes; and the
`snapback` and `local` notes' `ms` (115 receipt to answer). A cheaper whole-list pan is the motion kit's (§6.12).

**The motion and the press** (the look is the phone's program, not this contract): the selected row comes forward in
depth — a per-lens x step, which C1's DRAW expresses with dxL ≠ dxR over a segment — and takes the highlight and
brightness it has in today's design; the row it leaves goes back. **No size change of any kind** (a grow of the
selected row was considered and cut). The press continues forward until the window's first frame replaces it (the
tap entry's program, holding until the slot's DISCARD after the act's first frame; his call E2, 2026-11-18), and stops
at the screen plane: at Global Depth 4 or less the band row is already there and the press holds it in place, at his
Depth 8 it comes forward (`DESIGN.md` §3.1; decisions X).

**Where the records live** (stage DM2; bytes M on the PC's renderer, I on the phone): the strip, one band form per row,
the item table and the programs, 35.6–43.7 KB at the four heights (43,700 B at 352), inside 64 KiB at every height —
at 160 KiB in the shared stage reserve (from byte 98,304, staged when Main comes to the front; Reader stages again on
its return), at 256 KiB in a region of Main's own below the reserve (bytes [98,304, 229,376), with the atlas over the
96 KiB below it, decisions AU.1, `CfwModes.mainRegion`; an atlas made before BIND was armed leaves Main in the shared
reserve). With Matrix or Scramble in force (stage 5) the effect's records lie last, past the pan slots, and are given
up first where the staging does not fit (the effect then plays Depth, said): Matrix's — its noise glyphs, their font
table, the alphabet and the rain record, 1,892 B at every height with the PC's face (I: counted offline by
`--local-check`, not on his pair); Scramble's — the noise glyphs, one private font per face the rows' text uses (its own
copies of the glyphs that text names), the alphabet, each strip row's cells in chunks of strip rows and the seven cell
tables that pick a chunk by the cursor before the move (kind 3), 33,612 B at 352 with the PC's face (I: counted offline
by `--local-check`, not on his pair). Scramble's cells are the rows' text runs recorded while the rows are painted for the staging (cached text off:
Depth, said); a row's text that changes later keeps its old cells until the next full staging — the settled picture is
the row's paint. The list is offered — its
SETs sent — only after field 17 counts every write; the first staging is about 44 KB, about 5–6 s on the phone's link
before the first local notch (I); with Scramble's records at 256 KiB, stage 5, 56,956–78,312 B with the PC's faces (I:
counted offline by `--local-check`), about 7–10 s at that rate (modeled). Rows are kept current as P9 says. **A window's list** (glasses list 1, §7.11; ladder
stage 5 on a 256 KiB session only) lies in the same region above Main's records: its strip, then its pan slots, laid
out downward so that its last byte is the base of the wheel's block (P9; the region's end, byte 229,376, where no block
is placed) and refused where its first byte would lie below the end of Main's staging (the region's start where Main
has none there) — Main wins an overlap, and with Main in the shared reserve no window's list is staged.

### 6.10 Vectors, and what only the glasses can show

New op `{"input": [devType, eventId, value]}` (after a `tick`, §5.10): the record through the hook on both lenses;
`"only": "L"` delivers it to LEFT alone (a dropped answer). The stock handler on the host only counts calls; a `wake`
after it draws step 1. `"N"` gains field-115 bodies (15 and 16 masked) and 114's outcome 3. Every v4 vector carries
`features` with bit 10, and the v1/v2/v3 sets answer alike on a bit-10 build — once three v3 inputs are made
build-neutral (`v3-rulings`' unknown mode-26 sub, `v3-params`' h0/h1 step, `v3-order`'s anchor step take values both
builds answer alike on; what only a bit-10 build answers moves to v4; an anchor outside the build's range is refused 5,
as C1 refuses anchor 1). `v4-bind` adds to the format the op `{"page": true|false}` (`true`: the EvenHub page is in front, the state in which
the hook acts; `false`: a stock page is in front; every v4 vector sets it at its start) and the per-step
key `"K"` (`{L, R}`: the stock dispatcher's calls counted in the step) (ruled on the build spec, 2026-11-18). Inputs from `make_vectors.py`,
expectations from the C (`--write`), the simulator equal; the differential fuzz gains `--c2` (random inputs, LEFT-only
among them, between messages).

`v4-bind` (pass-through unarmed and unbound with the stock call counted; a fire drawing on the panel and leaving the
shadow; at SET: ids 1, 3, 0xD, 0xE refused, 4/5 with devType ≠ 0xFF or step 0 refused, id 0 with devType ≠ 4 or step ≠
0 refused; a tap entry with prog 0xFFFF taken, a scroll entry naming 0xFFFF refused 5 (D0), and one with prog
0xFFFF whose period is outside 16..128 or a parameter's kind outside 0..2 refused 12; one slot per list; the
lowest matching entry; a stock page in front: no fire, no 115) · `v4-edge` (both edges, a kind-1 item past the list,
the cursor unmoved; a kind-2 parameter outside s16 refused 12) · `v4-commit` (adopt;
END unconditional; a COMMIT older than the newest fire keeps the cursor; a newer local left drawing; outcome 3 then the
adopted instance's outcome 0; a holding local adopted turns done; the close pass over the other slots) · `v4-discard`
(≥ S across the 16-bit wrap; slot 0xFF; a holding local stopped with its body; a done local emptied silently; the
cursor set, clearing lost) · `v4-settle` (a held local older than `age` stopped, a younger one and a drawing one left
with the cursor kept; a LEFT-only input then SETTLE; no present when nothing stopped) · `v4-list` (the mark; a shift; a
new list from 0; out of range → lost; a fire then 18; DISCARD and SETTLE restore it; a lost cursor stays lost across a
LIST; the first mode 27 after a release point empties the lists too) · `v4-local` (`input` then `wake` draws step 1;
HOLD redrawn on a direct present, skipped on preserve; a stock-path present turns it done; a keyframe, a cache write
meeting its first range, a phone PLAY into its slot each close it; a fire closing a phone instance sends its 114 before
its 115; a fire closing its own slot's local instance sends none) · `v4-tap` (a ring tap presses with the cursor
unmoved; a temple tap passes through with no 115; 17 with an uncommitted scroll in the slot, nothing closed; a press
after COMMIT; field 17 carried; a scroll closing a press; a report-only entry's fire: outcome 0 with no fields 10–14,
nothing drawn, the cursor untouched, 17 with an uncommitted scroll in its slot — D0; it closes nothing: an ordinary
instance in its slot (a committed scroll still drawing) keeps drawing and sends no 114; 18 before 17 (a lost cursor
and an uncommitted scroll in its slot); the newest S untouched, read through a COMMIT of the preceding scroll sent
after the fire and naming a cursor other than the lens's: written, since the scroll is still the list's newest
fire, which the next fire's field 8 shows (D1)) ·
`v4-fail` (no context; lapsed at the fire → 3 carrying S; BIND without ENGINE → 15; a rewritten program → 5; the word
held → 14; mode 27 refused 14, 15, and 8 in a step) · `v4-lens` (a LEFT-only input, then SETTLE realigning LEFT's
cursor; both lenses numbering alike) · `v4-batch` (a DISCARD after the frame, refused: the frame in the shadow, no
present; mode 27 in a batch after the drawing subs) · `v4-vscale` (mode 28 at H = 1, h, 2h and 2048, per lens, clipped;
DRAW scaled with each anchor; H clamped on RETARGET and refused out of range).

**The phone's rules are phone code:** D3's unit tests carry the tap rule's condition 4 at n = 0, 1, 2 and after a
refused scroll; the per-batch answer (COMMIT of the newest only when every report since the slot's last answer was
adopted, nothing else moved the row and no drawing sub meets the areas; DISCARD from A + 1 − 0x4000 otherwise; a tap's
report never committed; every answer naming a list behind that list's LIST with shift 0); SETTLE from S_heard + 1 −
0x4000; a delayed scroll message after a SETTLE.

**The sequence fuzz — a build condition on the phone's rules (D3).** Three passes each corrected the one before, so
the instrument ends the regress, not a further general read of §6. It drives random interleavings of notches, taps,
lost, duplicated and late reports, LEFT handling a gesture alone, re-stagings, covers, link drops and SETTLEs — and the
stock messages a rubber band drops or delays (§6.1) (D0), `Taps` switches between every pair of values, lost
mode-27 messages (SET, CLEAR, LIST), and answers that do not land (a COMMIT, DISCARD or SETTLE lost or refused on one
lens or both) — through the phone's rules against the simulator's two lenses, and checks after
every sequence eight invariants: (1) no act on a row other than one the phone staged and RIGHT showed pressed (or its
open local, on 17) — on `report`, the row at RIGHT's cursor, and for a click acted on as today (`phone`, or `report`
with the tap's 115 lost) the stated residual, the phone's row (D0); (2) no picture on a lens that no later message
corrects — read as the truth comparison at rest: each lens's panel equals the phone's belief of it once nothing is
outstanding; (3) both lenses on the phone's row after a SETTLE; (4) owes, u and S_heard back at rest; (5) no message
§6.2–§6.6 would refuse; (6) **a fresh tap whose 115 arrives is acted on** — liveness, which (1)–(5) cannot see (a
state in which no tap is ever acted on passes all five): after the sequence, with nothing lost from then on and the
list in front uncovered, of two ring taps a round trip apart the second is acted on (the first may meet a repair the
phone makes in its own batch, §6.7's table repair) (D1); (7) **scroll liveness:** under the same conditions, of two
notches a round trip apart, away from the staged edge and with nothing else moving the list, the second leaves the
row moved by its own report — adopted (P3) and committed, so its local picture is the one that stays and is never stopped before its
COMMIT (D1: P3 and P5
move the phone's row as today when a notch is not adopted, so the row moving alone would pass with no notch ever
adopted); (8) **one move per gesture:** each notch or tap moves the phone's row at most once (a notch applied twice —
one row past his input — breaks none of the other seven; ruled on the build spec, 2026-11-18). **Each defect of the design pass's two focused reads (`C2-focus.md`, `C2-amend-focus.md`) is a seeded
case that must fail on the rule as it stood** — a pin watched to fail on the old rule. So is each shape of the table
repair without its re-send: the read before F1's switch whose SET is lost (`C2-F-focus.md` B1), which fails (6); a
lost scroll-entry SET, which fails (7); a lost SET that changed an entry's program, which fails (7) and, for the press,
(6) (D1); a lost cover CLEAR, which fails none of the eight and is pinned by its count of locals drawn under the cover
(D1). So are the rules stage DP2 added: without the riding LIST a re-stage's batch lost whole on RIGHT alone (nothing
recorded on RIGHT, LEFT's ack arriving) leaves RIGHT on the old list, so its notches are never adopted again — the case
that holds the riding LIST end to end (C3 X4M0); a LIST refused on one lens is repaired by RIGHT's refusal record or,
in Damage's rig (`LocalHarness`, seed S21L), by the refused flush — on the glasses a refusal fails no ack on either lens
(the success ack precedes the decode, `CLAIMS.md`), so there the riding LIST is LEFT's only cure too; with the
old S a SET landing between the two lenses' handling of one notch, or lost on LEFT alone, fails (2); without P1's
keyframe a riding LIST refused 14 on RIGHT with a COMMIT behind it fails (2). **Three seeded cases are declared
without a pin** (`LocalSequenceFuzzTest`), each with its reason: S4, an S taken after the lease and the claim — the
bound 0x4000 below now reaches the lens a lagging numbering leaves behind, so the phone no longer shows it, and the
firmware's S at the entry match is proved by `v4-fail` (3 and 14 carry S); S6, the empty table clearing entries
only — no phone path reaches it (every re-made table goes through the start's bind batch, whose LIST and SETTLE
replace the list before a fire can read it), and it is proved on the firmware's side (its host pin, `v4-list`); S21L,
a LIST lost on LEFT alone — in Damage's own rig (`LocalHarness`, `LocalSequenceFuzzTest.listLostOn`) it heals without
the riding LIST, since the rig fails the refused flush (its choice, not the glasses') and the table goes again (P1); on
the glasses the image ack goes out before the decode, so a refusal on LEFT fails no ack and reaches the phone by no path today (LEFT sends
nothing; there is no inter-lens report) — read in the fork's source on 2026-11-26, the ack's order not re-checked at
instruction level that day.

**No vector can prove** (one thread, one lens at a time, no UART): the inter-lens answer-and-drop order, a lost 115 or
stock message, LVGL holding the gate, a release point on another task during a fire, step 1 within a time slice, the
onset skew, the click's SysEvent order on the link and the callback it reaches, the fold rate with HOLD.

**What only the glasses can show,** and what reads it: the 115 loss rate (C1's soak gives the 114 gaps on the same
sender path; then field 38 and the S gaps the echo count records) · that a tap's click follows its 115 through
`FUN_004E0D3A` (the first armed session's journal: each tap 115 followed by its click, **except a tap inside a rubber
band, which sends none** (§6.1) — so the check expects no click for a tap 115 that comes within a band of the last
scroll message, and counts such taps apart rather than as missing clicks (D0)) · the rubber band's length on this
build and Q's floor (the fast-spin probe; the trial's journal: the p99 of a burst's last 115 → its last scroll
message) · the guide's figures (field 37, the 240 fps video) and the verdict (his use in the trial week) · the
snap-back rate and the tap-drop rate by cause (the
trial week's notes) · the onset skew and LEFT-only rows (the feel session by eye, the video; SETTLE bounds how long one
lasts) · whether the ring holds a single tap until its double-tap window has passed (the video, tap to press; the ring
reports types 1 and 2 itself, V `FUN_0047269E`) · the fold rate with HOLD (field 33 in the feel session) · the crossing
window's width (the trial's 115 receipt times against SETTLE and DISCARD acks) · that a `case` frame arrives at every
case-in (the journal; the calendar fallback covers a miss) · COMMIT CRCs equal to the model's over the trial week
(RIGHT's shadow only, never LEFT, never a step). `glassdrive.py` sees the phone's mirror, never a lens.

### 6.11 The failure envelope (`FORK.md` §3.8)

| new state, wait or guard | (a) cleared at | (b) a write that never lands | (c) keyed on | (d) other tasks, the other lens | (e) one read | (f) siblings checked |
|---|---|---|---|---|---|---|
| `bind_live`, 8 entries, 4 lists (items, count, cursor, pitch, mark, newest S) | a release point (`bind_live`, one store in the masked section); the next accepted mode 27 empties entries and lists first; CLEAR (entries); a restart. Not at arming or disarming | a lost SET, CLEAR or LIST: the lens fires with the old table (P3 or the tap rule finds the mark or prediction differs → DISCARD) or passes through; a lost or refused LIST heals at the next answer (its LIST rides before it, §6.7 P9); a SET or CLEAR the evidence re-sends (§6.7, the table repair); a refused one is re-sent on RIGHT's refusal record, or in Damage's rig (`LocalHarness`) when the refused flush's ack fails (on the glasses a refusal fails no ack: LEFT's reaches the phone by no path, and a LIST is repaired by the riding LIST); every start re-sends | entry, list; the program by off4, walked at every fire | written on the ui_task under the word (mode 27, the fire, COMMIT, DISCARD, SETTLE); `bind_live` cleared by a release point on any task inside the masked section. Each lens applies mode 27 in its own order against input: P3 judges RIGHT's result; SETTLE and DISCARD realign LEFT | the fire reads each once after its claim | SET's shapes and PLAY's walk; the three writers of the cursor (COMMIT, DISCARD/SETTLE, LIST) and the fire's edge test; the simulator's copy |
| S (u16) | a release point (one store beside `bind_live`), a restart | a lost 115 is a gap: P5's owes, P3's bound | per lens, taken at the entry match; LEFT ahead after a dropped answer, behind after a SET that landed between the two lenses' handling of one gesture or a mode 27 lost on LEFT alone — DISCARD's and SETTLE's S, 0x4000 below, reach it either way | one atomic add on the ui_task; the clear inside the masked section (an add crossing it gives old + 1, read as a gap) | one add per matched event | `eng_seq` (the same shape) |
| the local instance (C1 slot + local flag + HOLD at d = T; tag S, t0, P, T, d, first range, entry stamp) | §6.4's list | an unanswered one: SETTLE, a keyframe or the lease's lapse; the shadow never held it | slot + tag S; bytes by its first range | opened on the ui_task under the word; drawn by the copy hook under the word (display task, 45); planned by the thread without it (C1's torn-read rule); emptied by release points; LEFT opens it one answer earlier and may hold one RIGHT never had | as §5.11 | C1's instances; the plan's skip; the three present paths; a keyframe's close; a cache write's close-on-meet |
| the fire's claim and let-down | every exit lets down, refusals and the edge included | a failed claim → refused 14 → today's path | the word's three values | §5.11 row 3; the let-down precedes the sends and the stock call | one compare-exchange each | every ui_task holder: mode 26, a live mode 6, mode 11's closes, cache writes, mode 27 |
| the engine flag set by a fire | — | the thread replans whether or not anything follows (§5.2) | — | set on the ui_task, waited on by the thread | — | PLAY, RETARGET |
| the 115 send; field 38 | counters at a restart | a non-zero result is counted; no retry; P3, P5 and SETTLE recover | S | only the ui_task sends 115s (one FIFO); 114s from the display task may interleave | the send's result once | the two 114 senders; stock's scroll-message and click puts (the same queue, 500 ticks) |
| COMMIT | — | refused or unacked: a divergence and a keyframe (§5.6), capped per (slot, tag); not run on RIGHT because a mode 27 before it was refused there (no notify): RIGHT's refusal record names 27 and the phone keyframes once (P1); lost on RIGHT alone (the inter-lens forward; U): nothing reports it — the next COMMIT's END rewrites the areas, the rest stays until it is next drawn | slot + S; the cursor by the list's newest S | ui_task under the word | the slot's state and the list's newest S once | PLAY's validator and close pass |
| DISCARD | — | lost or refused: a divergence and a keyframe; SETTLE also ends the instance; not run on RIGHT behind a refused mode 27: P1's keyframe | slot + S (signed 16-bit), list | ui_task under the word | each named slot once | CLOSE, SETTLE |
| SETTLE | — | lost: the next idle batch carries another; refused: a divergence and a keyframe | slot + S + the held age from t0, P, T | ui_task under the word | each named slot's state and t0 once | DISCARD, CLOSE |
| the lost cursor (0xFFFF) | DISCARD, SETTLE, the empty table | the next SETTLE or DISCARD sets it | list | ui_task only | once per fire | LIST, COMMIT's cursor write, the fire's edge test |
| the tap guards: SET's two shapes, a tap entry with a program or report-only (prog 0xFFFF); refused 17. `Taps` is no state on the glasses: the entry's prog carries it | as every entry | a lost SET: no tap entry → `tapsLive` false → today's path (on `report` a click with no 115 is acted on as today anyway). **A switch whose SET or CLEAR does not land** leaves the old form on the lens; RIGHT's next tap 115 shows it (§6.7's table repair: the form under `report` and `glasses`, an entry not held under `phone`), that tap is judged by the tap rule, and the next batch re-sends the entry, journaled — so at most the taps before the re-sent message lands meet the old form | entry; the close set's local flags (a done local counts, D1); for a report-only entry its slot's local flag | ui_task under the word; one lens may press while the other refuses 17 — the phone's DISCARD reaches both; a report-only entry draws on neither lens. A switch refused on one lens alone (§6.4's class) leaves the lenses on different forms, which RIGHT's 115 cannot show when LEFT is the one behind: each tap then presses on one eye only, ended by the slot's DISCARD — under `phone` (LEFT's CLEAR refused) by an idle batch's SETTLE, LEFT's extra fires putting its S ahead as a dropped answer does (§6.4) — until the list's next return from a cover SETs the entry again (`report`, `glasses`) or the next start's CLEAR 0xFF | once, in the close pass, before any close | the close pass of PLAY, COMMIT and scroll fires (a scroll may close a press); the report-only fire's skipped steps (§6.2) |
| a same-slot local close sends no 114 | — | the newer 115 lost: nothing waits on the closed local's body (§6.5) | closer a fire, closed instance local, same slot | ui_task under the word | one test in the close pass | every other close keeps its body; the simulator's close pass |
| BIND (flag bit 4) | every release point; refused without the lease | a FLAGS_SET that does not land: the reply shows BIND not armed → the phone binds nothing | — | settings task writes; read once under the word; unordered with the image lane per lens (§5.7's class) | once | DRAW2, ENGINE, ZWRITE |
| the hook's pass-through and page test | — | — | devType + eventId | runs on both lenses' ui_tasks from boot; peek only; `FW_MODE(UI_CTX)` read before the dispatcher (I) | one context read | the inherited long-press and release sites stay inside the dispatcher |
| telemetry 39 | computed per read | — | — | the settings worker reads the table without the word (a torn read costs one wrong `tapsLive`) | one pass per read | fields 35–38 |
| mode 28, the scaled DRAW | no state | — | — | worker, under the gate as mode 17 | — | mode 17; DRAW's eased fields; RETARGET's clamps |
| phone: S_heard, the arming uptime | each session start (P1) | — | session | the transport's reader thread only | once per 115 | C1's 114 sequence |
| phone: echo owes and u (P5) | click owes: every SETTLE sent; scroll owes: an idle SETTLE, a session start, and — carried past a burst's lone SETTLE — 250 ms each after it, the list leaving the front (a withdrawal under the list's own place is no leaving: kept until that place changes or is covered, or the list is bound again, §6.7, D6), BIND read off; u: a session start, S_heard advancing | an owe of either kind may never be paid (stock sends no scroll message for a notch inside its rubber band and no click for a single tap inside it, §6.1) and a paid scroll owe may come a band late; until the next SETTLE an unpaid owe can swallow one later unowed stock message — an unreported scroll message (repaired by the next report's cursor, P3, or the SETTLE), under a withdrawn list's kept owes — those open at the withdrawal and those a later report opens under the kept place (the mirrored order, covered: §6.7, D19) — the window's own next notch on the unbound list, inside the carry, or a click whose 115 was lost (that tap is then neither acted on nor journaled `no-report`) | kind (scroll, click) | reader thread | once per message | P3's bound |
| phone: the per-slot answer (P3): A, the reports handled since the slot's last answer and whether each was adopted, whether anything else moved its row | A at each answer (the last S it covered), := S_heard at a session start; the rest at each answer | a lost COMMIT or DISCARD: a missing ack or a refusal → a divergence and a keyframe; SETTLE ends what is left | slot; S (signed 16-bit); on a RING list the cursor's distance modulo the count and the prediction at v (field 18, §7.11) | the shell's loop composes it after the frame's drawing subs (and after a LIST of its list); the reader thread hands it the reports in order (P2) | once per slot per batch | P4's and P5's DISCARDs, the tap rule's answer and the unowed click's, now this one message; P10's diff with END applied |
| phone: the entries and lists it holds, its marks, the staged records' places and the stagings it still holds (P9) | each start; each change of the list in front; a staging it switched away from, at the latest when it writes over that space (P9; DM2: as ruled; the built form may add detail) | a lost SET or CLEAR: P3 or the tap rule judge the report; the table repair re-sends the object its evidence names; a lost or refused LIST heals at the next answer (its LIST rides before it; LIST-RING on a ring list, from the one writer of every LIST, §7.11); a batch dropped whole → its entries' SETs and CLEARs again, never a LIST (C3 X3M0); the refusal record → the whole table again and one keyframe | entry, list, mark | the shell's loop builds them; the transport sends | — | the atlas planner (never overwrites a bound record in place while a burst is open) and the re-staging of a changed row (into fresh space, never under a table that still points at it, P9) |
| phone: SETTLE's pacing (the last report's time, a burst open) | each report; each SETTLE sent alone | — (pacing: nothing waits on it). a scroll message the band holds back past the lone SETTLE meets a carried owe (P5); Q has no floor for it | — | the shell's loop | — | C1's motion scheduler's nominal-end resume |
| phone: `tapsLive` | session start; a release point it causes; CLEAR of the tap entry sent; a read without field 39 bit 0 or without BIND in field 3's flags in force | — | session | set by the reader thread; read by the shell once per unowed click on `report` and `glasses` (false: acted on, not counted in u, D1) | once per click | P8's session test |
| phone: the tap rule and its DISCARD answer | — | a lost DISCARD: a missing ack → keyframe; SETTLE also ends the press | S, list, mark, cursor, the owes n | the shell's loop | each field once | P3 |
| phone: the bound-list CLEAR/SET around covers (modals, popovers, other windows) | — | a lost CLEAR: a fire under the cover fails "in front" → DISCARD, and its 115 (an entry not held) re-sends the CLEAR; a lost SET: its scroll entries come back at the first unreported scroll message — one a carried owe paid (P5) is no evidence — (the table repair), the tap entry at the next return or start (taps act as today's clicks meanwhile) | entry | built in the cover's own batch | — | every cover: confirm, popover, keyboard, window switch |
| phone: the table repair (§6.7): the objects owed a re-send; per bound list, whether a scroll 115 was handled since the last SETTLE sent | the owed objects at the batch that carries them; the per-list mark at each SETTLE sent; all at a session start | a re-send that does not land: the next evidence re-sends again; refused: P1's paths | list (the scroll entries), entry (SET, CLEAR); a stale LIST is the riding LIST's (P9); a scroll's fields 10–14 are evidence only on outcome drew (a fire refused 19 is none, C3 X3M0) | the reader thread hands the evidence over in order (P2); the shell's loop composes the re-sends after the batch's drawing subs and skips one whose object the batch already carries | once per 115 or unreported stock message | P1's re-sends (the refusal record naming 27 or a batch dropped whole, the refused flush); the cover's CLEAR and the return's SET; P3's and the tap rule's tests, which name the evidence |
| phone: the refusal records' gate (§6.7 P1, decisions BS.3): each message carrying a mode 26 with a sub-message after it, over the last two read spans and at least 4 s after it was written (A1); one latch against a standing refusal, for records naming 26 and 27 | each session start, with the record's baseline; a message leaves the span at the first RIGHT record that finds two reads and 4 s passed since it was written; the latch clears at a read with the record unchanged | nothing waits; a repair that does not land takes P1's paths, and a new refusal at the next read meets the latch; the rules repair nothing at a read whose flags show BIND gone (A3) | the read count and the transport's clock; the record's (mode, reason, sequence) for "new" | written by the image writer, read by the notify thread, one lock; RIGHT's record only (LEFT cannot report) | once per record | P1's repair for 27 and its batch-14 re-send (not under the latch); B-S2's keyframe; the refused flush's re-send |
| phone: batch order (26/27 after the drawing subs; a LIST before its slot's answer, D0) | — | a refused sub loses the present only | — | both lenses alike | — | every flush carrying COMMIT, DISCARD, SETTLE, SET, CLEAR or LIST; the LIST with shift 0 before every answer naming a list (LIST-RING on a ring list, §7.11) |
| phone: the persisted stage, `Taps`, the last stage-4 arming, the last case-in, the hold-back; in memory, the stage armed under it | never by a restart of the process (the stage under it: then 3 again); the hold-back at its lifting, the stage under it with it | the record is written before the rung's first byte (R2 B-M1) | the restart reads: RIGHT's uptime, LEFT's end reasons and the time from that end to the start (60 s or more: an absence) | the transport | each end read once (R6 B6-2) | C1's stages 1–3 |
| phone: unknown bound areas (P10); the batch's diff taken with COMMIT's END applied | the SETTLE that ends the burst | — | slot | mirror lock (C1's) | — | C1's unknown drawing areas; the per-slot answer's "no drawing sub meets the areas" |

### 6.12 Not in this contract

- **Double-tap bindings** — back's result is a whole new picture; a local press buys nothing there.
- **The long press** (never) — it is unattributed (`CLAUDE.md`).
- **Temple taps** (devType 0 or 1) — the phone ignores them today (ring-only taps, `DESIGN.md` §1).
- **A local tap that depicts its act's result** (never) — the act is the phone's.
- **The glasses deciding what a tap acts on** (never) — the act is on a row of the phone's own staging; a tap's report
  moves the phone's row only by steps the reports it knows it missed explain (P3's bound), so a late report or a
  refused move never moves the act's target.
- **Per-source scroll bindings** — the scroll message carries no source, so "unbound" and "lost" would look alike.
- **The binding epoch** — the mark and P3's compare of the program and parameters do its work.
- **Field 30's "local" bits** — SETTLE is blind; field 36 gives RIGHT's last S.
- **Per-burst reports** — a clock on the input path, and a lost report would cost a burst.
- **A wrap motion on Main** (the whole list sliding from the wrapped cursor) *(C3: the phone's PLAY at the edge report
  since APK 0.80; the ring list fired by the glasses is §7.8)* — a feel question for after the trial
  week; until then Main's wrap is the staged edge (§6.4).
- **A local bounce at a real list end** — Main has no real end (it wraps); lists with ends are bound in K.
- **The hook consuming bound scrolls** — the dispatcher's other work for ids 4/5 is unread; field 33 first.
- **A counter of RIGHT's dropped inter-lens answers** — a new site on the sync listener's path.
- **LEFT's report** — an inter-lens message (it would also close §5.7's class).
- **A start message between the lenses** — only if the skew is visible.
- **The fire queuing step 1 itself** — a gate take on the input path (§6.2).
- **A gate take around the word's holders** (§6.4's fold, R2 A-S1 with HOLD) — a new wait.
- **A notice on the glasses for each dropped tap** — on `glasses` the press going out is the signal; on `report` a
  dropped tap shows nothing (§6.7, what a dropped tap shows); the journal counts both, per `Taps` value.
- **Local input with the phone away** — the offline home (step G, §8.2).
- **K's programs** beyond Main's pan and press (`MOTION.md` §7; those built — the notice's timer and arrivals, Main's
  scroll effects, the transitions — are phone programs on §5's and §7's ops, `HANDOFF.md` §100).
- **A cheaper whole-list pan** *(C3: the fast DRAW path, §7.12; in-place verbs stay out of bound programs)* (a framebuffer row-copy verb: a pan by whole rows is whole-byte row moves) — new
  firmware; the motion kit's, not C2's (decisions V).
- **C1's carried items** — a session identity on the image lane; the masked section for the scratch's and slots'
  release windows (A.14).

## 7. v2 effects (the third flash, C3) — *contract 2026-11-19, from the C3 design pass as ruled (`private/c3-design/C3-design.md`, `C3-decisions.md` A–C); built by C3 and flashed on both lenses 2026-11-20 (`HANDOFF.md` §99)*

Grades as §5 and §6: **V** read at instruction level (an address given), **V-src** read in the fork's source (branch
`c2`), **M** measured on Adam's pair, **I** inferred or modeled, **U** unknown. This section is the only thing the
fork's lane and Damage's lane share: every rule below is meant to be decided from the text alone. Where it extends a
rule of §4–§6, the rule there carries a pointer to the paragraph here, and the rest of that rule stands.

**What C3 carries, in eight lines.** (1) Program records of **version 2** (§7.2): an 8-B header with two flags and
40-B segments, three new verbs, a source and a backdrop that read the shadow. (2) **The owning instance** (§7.3): a
program flagged OWN holds its area of the panel; while it is open a phone frame's present leaves that area as it is,
and with LAND its last step copies the shadow in — the transition between the panel's picture and the picture drawn
behind it, with no staged copy of either. (3) **PIECES**, **SHRINK**, the **two-axis DRAW** and **the source window** (§7.4,
§7.5): moves, slices, tiles and nested shrinks of the panel's picture **in place** (OWN programs only), the shadow drawn
moved, ramped, sliced, tiled or scaled in both axes, and one row of a record drawn scaled or not. (4) **GLYPHS** (§7.6): text cells and rain columns drawn from the atlas, with a stateless hash
for randomness. (5) **PLAY-AFTER** (§7.7): an in half that starts on each lens when the out half has drawn its last
step. (6) **The ring list** and SET's **kind 3** (§7.8). (7) **The plan's late step** (§7.10). (8) **The step budget and the fast DRAW path** (§7.12): a
version-2 program is refused when the steps of every instance that could then draw would cost more than the largest
period (about 125 ms) together, and DRAW reaches its pixels without walking a record whole at every step. One flag bit (6
EFFECTS), one ladder stage (5), DamageCaps bit 11, refusal 19, telemetry 40 and 41, the 115's field 18. **One new patch
site, `0x00493DAC`, not on a start path** (the container's destroy, §7.3); contract version stays 2.

### 7.1 Facts C3 rests on

| fact | grade, basis |
|---|---|
| Two full pictures exist per lens: the **shadow** (the container's display buffer A, 153,600 B packed 4bpp, written only by the image worker while it holds the display gate) and the **framebuffer** (`*0x200007B8`, the same size, written only on the display task by the copy hook: the copy, the engine's steps, the overlay, a data-cache clean). No third full-size buffer fits beside a 256 KiB cache (arena 13: 130 KiB free, largest block 114 KiB) | V-src `zlib_glue.c` 223, 779–799, 1013–1104; M (`HANDOFF.md` §94) |
| Per type-3 message the display task runs the copy (the hook) at `0x00473C8E`, **gives the gate at `0x00473C92`**, tests the panel, then refreshes at `0x00473CE4` (the JBD4010's full refresh `0x00592DEA`, the record word `0x0070B04C`) | V |
| The full refresh starts the transfer (`0x00592E2A` → `0x0059CE1E`) and waits on a semaphore-acquire-shaped call (`0x0059CEB2` → `FUN_0044994E`, 0xBB8 ticks), then calls an osDelay-shaped `FUN_00449376(2)` (`0x00592E92`): during every transfer and for 2 ticks after it the priority-44 tasks run | V for the instructions; the names: I |
| `present_shadow` publishes the mode-24 hint with the shadow pointer while the worker holds the gate; the copy hook latches it once | V-src `zlib_glue.c` 785–798, 1074–1080 |
| The fire stamps c0 after the match, walks the program at step 10 and sets t0 at step 12 | V-src `damage_input.c` 340, 361, 381 |
| A record DRAW is walked whole every step (validation, then the render), one nibble written per pixel through a clip test; a full-panel byte copy with its cache clean measures 0.54–0.62 ms | V-src `damage_draw.c` 120–145, 194–235; M (telemetry field 6) |
| **Buffer A's one free, and the one new site.** Stock allocates buffer A in one place (`common_image_create` at `0x004DBEDE`: A = malloc at `0x004DC23E`, kept at the state's +0x8) and frees it in one (`common_image_destroy` `FUN_004DCA3C`: free(+0x8) at `0x004DCB24`), whose one caller is `evenhub_container_list_destroy` `FUN_00493D02`, by the call at **`0x00493DAC`**. Five ways lead there: the page rebuild and the cleanup of a failed build (`FUN_00493AB6`: `0x00493B0E`, `0x00493B86`, `0x00493C34`, `0x00493CAC`), the reflash path (`0x00496BA6`: while not shutting down the handler destroys the container list and creates the page again; when shutting down it returns without a destroy — the flash-readiness review, 2026-11-20), the timeout page (`0x00496D2E`) and the main event handler (`0x004E1896`) — **the last three started by stock with the phone not involved**. No gate or lock covers the free, nothing the copy hook reads shows it, and a changed pointer is no test (the allocator hands a freed block back). The call at `0x00493DAC` is C3's one new site, on a page rebuild or exit only — not a start path (`FORK.md` §3.1); it acts only while an owning instance is open (§7.3). The image worker's gate take waits up to 1,000 ticks and reads its result (`0x0047383C`) | V (`private/c3-design/C3-F2-facts.md` points 1–4, 6, 7; the take at `0x0047383C` as the fork lane read it, `C3-F2-built.md`); I: every destroy runs on the ui_task (point 5); not every store at +0x8 in the image traced (point 2) |

### 7.2 Program records version 2, and where each program may run

**Header** (8 B): `version u8 = 2 · tracks u8 (1..8) · length u16 · flags u8 · 0 u8 · 0 u16`; the reserved byte (offset
5) and u16 (offsets 6–7) must be 0, else 5, as a track header's reserved byte. Flags: bit 0 **OWN** (§7.3), bit 1
**LAND** (needs OWN), bits 2–7 zero. **Track:** as §5.4. **Segment** (40 B): §5.4's 32 B, then `w0 u16 ·
w1 u16 · aux0 u16 · aux1 u16`. A version-2 record is **malformed (5) unless EFFECTS (flag bit 6) is armed**; a
message or a fire reads EFFECTS once, at its first use, and every later test in it uses that value. A version-1 record
keeps §5.4's and §6.6's enumerations and rules exactly.

**Verbs, kinds, backdrops, parameters.** Verbs 0 WAIT · 1 FILL · 2 DRAW · 3 REVEAL (§5.4, §6.6, extended below) ·
**4 PIECES** (§7.4) · **5 SHRINK** (§7.5) · **6 GLYPHS** (§7.6); above 6: 5. Kinds — FILL: the level, checked as version
1's (0..15, 12 at the values position) · DRAW: 0 a record, 2 `self`, **4 `new`** · REVEAL: 0 a record, 2 `self`, 3 a
level, **4 `new`** · PIECES: **0 old** (in place), **4 new** · SHRINK: **0** only · GLYPHS: **0 CELLS**, **1 RAIN** (**2 ROWS** on a bit-12 build, §8.4); any
other kind of DRAW, REVEAL, PIECES, SHRINK or GLYPHS: 5. Backdrops: 0..15 · 0x20 `self` · **0x21 `new`** (this lens's
track area of the live shadow) · 0xFF none; any other: 5. `pref` field codes: §5.4's 0..13, then **14 w0 · 15 w1 · 16
aux0 · 17 aux1** (u16 fields take the whole value); above 17: 5.

**Which fields each verb uses** (a field not listed for verbs 4–6, and w0, w1, aux0, aux1 for every verb that does
not list them, must be 0, else 5; for verbs 0–3, §5.4's "a field a verb does not use is ignored" stands — REVEAL's lvl0
and lvl1 among them, which the phone writes as 0). **These
rules are decided on the segment after substitution:** a pref that writes a parameter into such a field (pref 14–17 on
any verb, any code on verbs 4–6) is 5 at a PLAY, PLAY-AFTER, RETARGET, fire or COMMIT whose parameter there is not 0;
a SET, which has no parameters, decides with every parameter 0. (The phone's builders never write a parameter into a
field its verb does not use; the rule is the glasses'.)

| verb | uses (besides verb, steps, ease, table, pref0, pref1) | opt bits allowed |
|---|---|---|
| DRAW | kind, src, xL/xR, y, dxL/dxR, dy, lvl0, lvl1, h0, h1, **w0, w1**, anchor (bits 0–1 vertical, **bits 2–3 horizontal**), **aux0, aux1** (kind 0: the source window, §7.5) | 4 transparent, 5 inverse |
| REVEAL | kind, src, xL/xR, y, dxL (a level source's width), dy (its height) | 0–2 as §5.4 |
| PIECES | kind, src (the vacate level, layer old), xL/xR, y, dxL/dxR, dy, lvl0, lvl1, h0 (the seed), w0, w1 (read as s16: the factor's ends), aux0, aux1 | 4 transparent (layer new), 6 reseed every step (layer new), 7 mix the tag |
| SHRINK | src (the vacate level), lvl0, lvl1, h0, h1, w0, w1, anchor (bits 0–3) | none |
| GLYPHS | kind, src (a record), xL/xR, y, dxL/dxR, dy (offsets), lvl0, lvl1, h0 (the seed), aux0 (CELLS: the list's index; RAIN: must be 0, 5, decided after substitution as an unused field); kind 2: §8.4 | 7 mix the tag |

An anchor of 3 on either axis, or anchor bits 4–7, is 5. **§6.6's H rule binds DRAW only**, and C1's "h0 and h1 are
0" binds FILL, REVEAL and WAIT (12 there, as built); PIECES' and GLYPHS' h0 is a seed (any value; their h1 must be 0,
5; GLYPHS kind 2: §8.4), SHRINK's h0 and h1 follow §7.5. **Every eased level** of DRAW, PIECES, SHRINK and GLYPHS is 0..15 at every j = 0..n
after substitution (12) — SHRINK's levels feed G (§7.4). **On a track that is not per-lens no rule reads xR or dxR:**
for every verb of a version-2 record they are ignored before any verb's own rule — the track uses xL and dxL on both
lenses (§5.4); every "dxR must be 0" below holds on a per-lens track only. **The seed** of a PIECES or GLYPHS segment is its h0 after substitution, exclusive-or the instance's
tag when opt bit 7 is set (a local fire's tag is its S). **Every product** in §7.4–§7.6 is a 32-bit product that wraps,
as §5.4's eased value: computed unsigned, read as s32, `>>` arithmetic. (§7.12's step budget is the exception: its
terms and sums are 64-bit and never wrap.)

**In-place tracks — OWN programs only.** A track is *in place* when any of its segments is PIECES kind 0, SHRINK, or
GLYPHS kind 1 whose rain record has reveal 1 or 2; its ease is its non-WAIT segment's. **An in-place track runs only in
an OWN program:** a PIECES kind 0 or SHRINK segment in a program without OWN is 5 at a SET, a fire, a COMMIT, a PLAY and
a PLAY-AFTER; a rain record with reveal 1 or 2 in such a program is 5 wherever the rain record is walked (a fire, a
COMMIT, a PLAY, a PLAY-AFTER — a SET walks no named record). Bound programs therefore stay absolute: every pixel a
bound step paints is a function of its records, parameters and step alone (one exception, on a bit-20 build: a decay
backdrop before step T, which §14.3 bounds). An in-place track's rules: its backdrop is
none (5); its segments are WAITs and exactly one non-WAIT segment (12); it is the program's **first** track and the only
in-place track (12); its ease is non-decreasing — ease 0 or 1, or a table whose E[0..n] never falls — checked at the
walk on **every** non-WAIT segment of the track (5), before the one-non-WAIT-segment shape (12, at the values); a rain track in
place has dxL = dy = 0 and, on a per-lens track, dxR = 0 (12); and **no later track of the program meets its area while it moves pixels (12)** — it
moves pixels unless it is PIECES with f1 = 0, PIECES uniform or random with dxL = dy = 0 (and dxR = 0 on a per-lens track), SHRINK with both axes
unscaled, or a rain track.

**Where a program may run** (each 5, checked in the walk):
- an **OWN** program only by PLAY or PLAY-AFTER — a SET naming one, a fire, a COMMIT: 5 (RETARGET: 12, below);
- `self` (source or backdrop) never in an OWN program;
- `new` (source or backdrop), and a rain record with reveal 1, only in an OWN program;
- an in-place track only in an OWN program (above).

**The base.** An in-place track (always in an OWN program) at a present that draws step k starts from **base step
b = d**: its owned rect holds the picture the instance left after step d, because no present copies the shadow into an
owned rect (§7.3). At the first drawn step b = 0 and the base is what the framebuffer holds in the owned rect when that
step is drawn: for a PLAY, the picture its own present found there; for a PLAY-AFTER, the out half's last pose where
the out half owned (its step T, or what it last drew if the phone closed it), and elsewhere the picture the PLAY-AFTER's
present found (§7.11: an in half's tracks cover its out half's owned rect). No buffer holds a base: it is the
framebuffer itself. A fold therefore needs no rule of its own: an in-place track's result at step k is a function of the base
picture, b and k (§7.4–§7.6 define it so), equal to the result of drawing every step between. **Fold-independence with
later tracks:** the pixels a later track painted at step t inside the in-place track's area are part of the base at
t + 1; the program is fold-independent when those pixels, carried by the in-place track's move from t to t + 1, lie
inside what that track paints at step t + 1 (with no move: the same pixels). The walk refuses what it can decide breaks
that — a later track meeting an in-place track that moves pixels (12, above); the rest — a later track over a still
in-place track (a dim, a rain) repainting at every step what it painted at the step before — is the phone's (§7.11), and
the differential fuzz `--c3` generates only programs that keep it.

**The none-backdrop rule for a version-2 record** (replaces §5.5's at its position, 2). A track *paints its whole area*
when its backdrop is a level, `self` or `new`, or it is in place. A track whose backdrop is none and which does not paint
its whole area must lie inside **one** earlier track that does — each of its rects inside that track's rect on the same
lens (§5.5's form) — except, in an OWN program, **a track
whose segments are WAITs and exactly one REVEAL, whose ease never falls** (ease 0 or 1, or a table whose E[0..n] never
falls): its uncovered part is the panel's picture the instance keeps. Otherwise 2. (Two REVEAL segments in one such
track are not excepted: the second's uncovered part would be the first's result, which a fold past the first's last
step never drew — the lens would show what its fold pattern left.)

**END** (§5.4): an OWN program writes no END (§7.3). A bound program has no in-place track, so its END is §5.4's: every
track's state at step T painted in track order, a GLYPHS track's included — by the engine's own renderers (the two-axis
DRAW, a source window, GLYPHS' settled cells and rain at step T), not by §4's ops; `new` never appears in it (a bound
program cannot name it). The phone's model paints it with the model's renderers.

**RETARGET on a bit-11 build:** its shape rule (12) also refuses an instance whose program is OWN or carries a PIECES,
SHRINK or GLYPHS segment or a `new` source or backdrop. A DRAW's W is clamped to 1..2048 on its restart path as H is
(R1.10), restarting from the width it last drew (§7.5); a source window's first row may be substituted by its new
parameters and is checked again by its walk (5).

**The check order of a PLAY, PLAY-AFTER and RETARGET on a bit-11 build** (§5.5's, with C3's checks in place): no
shadow (4) → length (1; PLAY-AFTER 17 B with the two header bytes) → the lease (3) → the engine's busy word (14) →
DRAW2 (9) → ENGINE (15) → *PLAY-AFTER:* EFFECTS (15) → slot and period (12; *PLAY-AFTER:* `after` 0..3 and not
`slot`, 12) → *RETARGET:* an empty slot (16), then the shape rule (12, above) → the walk (5): the header (version 2
needs EFFECTS; flags), each segment's verb, kind, unused fields, anchor and opt bits, pref codes, the context rules
above, the in-place backdrop and ease, then every record and table the program names inside the cache and well formed
(§7.4–§7.6 name them; everything inside a named record, and every check that needs one — a source window, a cell
table's index — is the walk's, 5) → areas (2) → the none-backdrop rule (2) → values (12): *PLAY-AFTER:* the program
carries OWN; the in-place track's shape, place, still offsets and later tracks; then every segment field's range after
substitution and every step's values (§5.5's list, §6.6's H rule for DRAW, §7.4–§7.6's) → **the step budget (12,
§7.12)** → the capture range (5) → *RETARGET:* the new first range (5) → the thread and flags at first use (11).
**A SET** (§6.3) checks only what the program record's own bytes decide: header and flags, verbs, kinds, backdrops,
unused fields, anchor and opt bits, pref codes, no OWN, no `new`, no PIECES kind 0 or SHRINK, a version-2 record only
with EFFECTS armed (5). **A fire** (§6.2 step 10) **and a COMMIT** (§6.5) apply every rule of this section at their own
walk (5) and values (12) positions, the step budget after their values.

### 7.3 The owning instance, the source `new`, and the held present

- **Owning.** An instance opened by a PLAY or PLAY-AFTER of an OWN program carries an **owns** mark (meaningful only
  while its slot is not empty). Its **owned rect** on each lens is the bounding box of its tracks' rects on that lens.
  The mark is cleared by LAND (below), by every close or emptying of the instance (CLOSE, a close pass, a PLAY into its
  slot, a live keyframe, a cache write that meets its read ranges, PLAY-AFTER's deferred empty), on the stock path
  (§5.3: every instance turns done and owns nothing), at mode 11 and at every release point (the settlement). **The
  stock path ends done owners too:** it claims the engine word whenever a slot owns, drawing or not; a claim lost there
  counts in field 33 as every lost claim of the hook does (A.11), though no step is passed over, and the marks end at
  the next stock-path present.
- **Meeting: one box over both lenses.** An owning instance's **meeting box** is the bounding box of all its tracks'
  pairs: for each track, the columns from the lesser of its two rects' left edges to the greater of their right edges,
  over its one row range (a pair is one size and one row range, §5.5) — equally, the bounding box of its two owned
  rects; a track with one rect counts it for both lenses. An owning instance meets another when its meeting box
  intersects the bounding box of any track's pair of the other (§5.5's form); **two owning instances meet when their
  meeting boxes intersect**. Every meeting decision uses the box — a PLAY's and a PLAY-AFTER's close pass, a COMMIT's
  close pass, close-on-meet's area test, and the fire's close set (and so its 19) — so both lenses decide alike, and
  **an OWN program being opened meets by its own meeting box** in its PLAY's or PLAY-AFTER's close pass (it owns from
  that close pass on), and a box never
  closes less than either lens's own rect would. **The held copy and LAND use each lens's own owned rect** (below).
- **The held present.** `present_shadow` (the image worker, holding the gate) first reads each slot's owns mark once
  without the engine word. **When no slot owns** it claims nothing and queues the present exactly as C2 does (no rects;
  the copy is `copy_panel`'s) — that read is exact, because owners are made only by PLAY and PLAY-AFTER, on the task
  that runs `present_shadow`. **When a slot owns** it claims the engine word, reads each slot's owns mark and this
  lens's owned rect once under it and records the rect of every slot that owns — drawing, waiting or done — lets the
  word down, then queues the present with the rects (they ride the job as the hint does). A claim that fails records no
  rect and the copy is whole; **field 33 counts only such claims** — made while a slot owns (§5.8; by §5.11 the
  ui_task's claim does not fail). **The copy hook's direct path copies the shadow into the framebuffer except inside
  the job's rects**, read once. So a phone frame that lands while an instance owns is written into the shadow and shown
  everywhere but its owned rect. Nothing new is sent for it.
  **The held copy does not read the lease:** with the lease lapsed and no message yet noticing it (a v1 frame reads no
  lease), the copy still leaves the rects out, and only the instances take the stock path (§5.3) — the text's own reading,
  measured on the host build of the fork's C (the differential fuzz's files 11059, 20172 and 25140; the vector
  `v5-fzs-held-lapse`, filled by the fork's runner).
- **Steps.** An owning instance draws a step only when k > d, on every path (its owned rect still holds step d). A
  present on the direct path that draws no step may carry its mode-24 hint as §4 allows (the owned rect's rows show what
  the panel already shows). **As built** (the second review pass, 2026-11-20): a present whose copy left an owned rect
  out leaves the panel's stale mark set, so while any instance owns, every later present's copy is whole whatever
  its hint says — 2.0 ms median, 5.3 ms p90 on the display task (§5.3's measured transfer), no byte more on the radio,
  and bounded by the owners' lives (a transition; a done owner without LAND until the phone's CLOSE).
- **No END.** A PLAY or PLAY-AFTER of an OWN program writes nothing into the shadow. Its 114 bodies carry END ordinal 0
  and, in field 8, RIGHT's CRC-32 of the shadow over the instance's areas (§5.6's form) taken right after the message's
  closes.
- **Step T.** The last step's notify is owed as for any instance (outcome 0). **With LAND** the hook copies the shadow
  into this lens's owned rect in place of painting step T's tracks, clears the owns mark, and the instance is done; the present
  that drew it goes whole and marks the panel stale (A.12). (A type-6 recovery redraw that lands on step T copies the
  shadow as it then is — possibly while the worker writes it — and nothing presents again until the phone does.)
  **Without LAND** the instance is done and keeps owning: the plan skips it, no path redraws it, its owned rect keeps
  step T until something ends the mark.
- **What each close does.** Every close of an owning instance clears the mark and marks the panel stale (§5.3), so the
  closing message's present — taken after its closes — copies the shadow into what was owned, **except inside the rects
  of instances that own at that present** (a new out half's PLAY that closes an earlier owner over the same area holds
  it again). A close by a cache write presents nothing; it takes effect at the next present —
  and when a present's job was already pending at that close, that job's copy still leaves the rect out (the ended
  owner's pose shows once more) and, the mark staying set through such a copy, the present after it is whole.
- **The fire.** A fire whose close set holds an owning instance is refused **19**, nothing closed (§6.2 step 11, tested
  before 17's test; a report-only fire closes nothing and is not tested). A COMMIT's close pass closes an owning
  instance as any other.
- **The shadow an owner reads is always the live one, and a rebuild or teardown of the container ends every owning
  instance — through C3's one new patch site.** Stock frees buffer A in one place, reached only by the call at
  `0x00493DAC` (§7.1); that call goes to `damage_container_destroy`, which runs where stock runs the destroy (the
  ui_task, on an EvenHub page rebuild or exit). It first reads every slot's owns mark once, as `present_shadow` does
  (exact for "none open": owners are made only on that task — I, `C3-F2-facts.md` point 5). **It keys on an owning
  instance being open, not on EFFECTS. With none open** it does nothing more and passes to the stock function — every
  destroy on a build never armed, so a C3 image at stages 0–4 destroys a container exactly as C2 does, **C2's own window
  included**: a free can land between a job's publication and its copy while the display task waits out a panel
  transfer (point 5), and with no owner open that window is not closed. **With one open, whatever flag bit 6 says** —
  so an owner left open by a hand disarm, or by a clear that landed on one lens, is ended here instead of reading a
  freed block later (the phone's CLOSE-all before a disarm, §5.8, stays the first line) — it takes the display gate as
  the image worker's take does: it waits up to 1,000 ticks (the installed take at `0x0047383C`) and reads the result;
  **had or not, a pending job is withdrawn** (the gate can be free with a job still pending — the second review pass,
  2026-11-20; the copy hook never waits between its first and its last read of the shadow and the display task
  outranks the ui_task, so the ui_task does not run while a copy is under way), so no job copies the old block. Then it
  claims the engine word, ends every owning instance — the owns mark cleared, the panel's stale mark set, the 114 body
  a close gives (outcome 1 if it was drawing; a done owner sends none) — withdraws the published shadow pointer, lets
  the word and the gate (when had) go, and calls the stock function: owners end and the stock destroy runs either way.
  So at every present, direct or preserve, the
  copy hook reads the shadow (`new`, LAND's copy, rain's reveal 1) only through the pointer `present_shadow` last
  published, which names a live buffer A whenever it is read; after a withdrawal nothing reads the shadow until the next
  `present_shadow` publishes the new one. **The model's form:** §9's format has no op for a container rebuild (its ops
  are `tick`, `lease`, `msg`, `wake`, `stock`, `input` and `page`), so no vector carries one and no `v5` expectation
  depends on it. The fork's host pin covers the site (§7.13). The simulator: `GlassFirmwareSim`'s EvenHub CREATE
  handling, and REBUILD's (acked unmodeled today), end every owning instance on both lenses as the site does; its shadow is one array a CREATE does not replace, so nothing there reads a freed buffer.
- **The source `new`** (DRAW, REVEAL, PIECES kind 4) and **the backdrop `new`**: this lens's track area of the live
  shadow, read by the copy hook under the engine word at every step it draws, as a source of the area's width and
  height whose pixel (c, r) is the shadow's pixel (l + c, t + r) of this lens's rect. A DRAW of `new` at rest (x, y = the
  rect's corner, no move, level 15, unscaled) paints the shadow's own picture. The type-6 recovery redraw runs the hook
  with nobody holding the gate (§5.2): a step drawn there may read a shadow the worker is writing — one picture, which
  the next present replaces (I).

### 7.4 PIECES (verb 4)

The track's area on this lens (l, t, w, h) is cut into a grid: **gw = aux0 & 0xFF, gh = aux0 >> 8**, each 1..64,
gw·gh ≤ 256 (12). Piece p = j·gw + i (column i, row j) has its **home rect** columns `[l + ⌊i·w/gw⌋, l + ⌊(i+1)·w/gw⌋)`
and rows `[t + ⌊j·h/gh⌋, t + ⌊(j+1)·h/gh⌋)`, and its centre c = ((left + right) >> 1, (top + bottom) >> 1) of the home
rect. **model = aux1 & 3** (0 uniform · 1 radial · 2 random; 3: 5), aux1 bits 2–7 zero (5), **stagger = aux1 >> 8**.

**The displacement at local step t** (e = E[t] at the segment's local step t; x, dx per lens as §5.4; every product as
§7.2: 32-bit, wrapping, `>>` arithmetic).
The **factor** f = f0 + (((f1 − f0)·e + 2048) >> 12) in 1/4096, with f0 = w0 and f1 = w1 read as s16 (f0 = 0, f1 = 4096
moves from home to the full displacement; f0 = 4096, f1 = 0 from the full displacement home):
- *uniform* (aux0 must be 0x0101, else 12): D = ((dx·f + 2048) >> 12, (dy·f + 2048) >> 12) for the area as one piece.
- *radial* (dxL and dy must be 0, and dxR on a per-lens track, else 12): D_p = (((c.x − x)·f + 2048) >> 12, ((c.y − y)·f + 2048) >> 12), (x, y)
  this lens's anchor.
- *random:* r = H3(seed, p, 0), or H3(seed, p, t) with opt bit 6; rx = r & 0xFFFF and ry = r >> 16, each read as s16;
  DX = (dx·f + 2048) >> 12, DY = (dy·f + 2048) >> 12; D_p = ((rx·DX) >> 15, (ry·DY) >> 15).
- *stagger* (layer new only; else 12): n' = steps − stagger ≥ 1 (12); δ_p = H3(seed, p, 1) mod (stagger + 1); the
  piece's local step t_p = min(max(t − δ_p, 0), n') and e = the segment's ease at t_p over n' steps (ease 0 and 1 by
  §5.4's formulas at n'; ease 2: the table's n must equal n', else 5). With stagger, §5.4's table check reads n = steps −
  stagger on **either layer** (so a layer-old segment with stagger and a table of n = steps is 5 at the walk, before
  stagger's own 12 at the values); when stagger ≥ steps only that n comparison is skipped — the table is still walked (inside the cache,
  E[n] = 4096 at its own n, 5) — and stagger ≥ steps is 12 at the values position. With stagger 0, e = E[t]
  over the segment's steps. Opt bit 6's t is the segment's local step, not t_p.

**Layer new (kind 4; OWN programs only).** Over the track's backdrop, pieces in index order: the shadow's home rect
of piece p (this lens) drawn at its home rect moved by D_p at its local step (t_p under stagger), clipped to the track's area, through the level ramp
`make_lut(lvl(t))` with lvl(t) eased from lvl0 to lvl1 as DRAW's — at the segment's local step t over its steps; under
stagger, ease 2 (whose table holds n' entries) reads E at min(t, n'), E[n'] = 4096 standing for every later step, and
every other read of that table (the values' level check) the same; a source pixel of 0 is not drawn when opt bit 4 is
set. `src` must be 0 (12).

**Layer old (kind 0; in place; OWN programs only, §7.2).** `src` is the vacate level (0..15, 12). Opt bits 4 and 6 are 5. f0 = 0, and f1 ≥ 0 for
the radial model (12): the displacement starts at home and only grows. Model random only with gw = 1 and dy = 0 (12) — and for it the equality with every step drawn (§7.2) holds only
while the displacement's product does not wrap: |dx·f| ≤ 2^28 at every step (§7.2's wrapped arithmetic; a dx near
32,767 with a factor above 2 passes it, and D_p is then not monotone). The values do not bound that product (no 12):
no designed program comes near it, and the phone's programs keep it. From base step b (§7.2) to step k, with Δ_p = D_p(k) − D_p(b) and the **base rect** of piece p =
its home rect moved by D_p(b) (the home rect when b = 0), clipped to the area: every pixel q of the area becomes
- if q lies in the home rect of some piece p moved by D_p(k) (clipped to the area) and q − Δ_p lies in p's base rect:
  **G(b → k)** of the base picture's pixel at q − Δ_p (when two pieces' moved rects contain q — no accepted input makes
  that — q takes the highest-indexed piece whose moved rect contains q **and** whose base rect contains q − Δ_p);
- otherwise `src`.
**G(b → k)** = g_k ∘ … ∘ g_(b+1) (the identity when b = k; built once per present as a 16-entry table), with L_t the track's level at instance step t (§5.4's
state rule; L_0 = 15) and g_t(v) = 0 when L_(t−1) = 0, else min(15, ⌊v·L_t / L_(t−1)⌋). The vacate level is not passed
through G. *(Informative, the in-place order the C can use, which the result above does not depend on: radial pieces
moved in decreasing ring |i − ia| + |j − ja| from the piece holding the anchor clamped to the grid, ties in index
order, each piece's rows in the order that never reads a row already written; since every displacement grows with the
distance from the anchor and the floors are monotone, a piece's destination meets only its own source and the sources of
pieces farther out, which have moved.)*

**Read range:** the program record and its table, as §5.6. **Cost (I):** layer old ≈ three row passes over the area
(the copy into the row buffer, the vacate fill, the byte-table pass) plus, on each destination row, about 11
instructions for each piece of its band — a piece's displacement is computed once per row band into 384 B of
call-scoped scratch a lens (the fix round after the first review pass; before it ≈ 160 instructions and 10 divisions
a piece a row, which no term carried). The earlier "≈ 0.6 ms for the whole panel" was never measured and is
withdrawn: field 34 on the glasses gives the figure. Layer new ≈ a copy and the table, 1–2 ms.

### 7.5 SHRINK (verb 5), the two-axis DRAW and the source window

**SHRINK** (in place; kind 0; OWN programs only, §7.2). With Wa, Ha the track's area size: **w0 = w1 = 0** leaves the
width unscaled (W(t) = Wa at every step), else **0 ≤ w1 ≤ w0 ≤ Wa** (12); the same for h0, h1 against Ha. W(t) = w0 +
(((w1 − w0)·e + 2048) >> 12), H(t) likewise, with e = E[t] at the segment's local step t; at instance step 0 the size is
(Wa, Ha). `src` the vacate level (0..15, 12). Anchor bits 0–1 vertical (0 top · 1 centre · 2 bottom), bits 2–3
horizontal (0 left · 1 centre · 2 right).
- **The drop order** of a size n ≥ 1: with m the least integer such that 2^m ≥ n, for t = 0 .. 2^m − 1, i = t with its m
  low bits reversed; each i < n is the next index (n = 5: 0, 4, 2, 1, 3; n = 6: 0, 4, 2, 1, 5, 3; n = 12: 0, 8, 4, 2, 10, 6,
  1, 9, 5, 3, 11, 7). **The rows kept at height H** are the first H indices of the order for Ha; the columns kept at
  width W, the first W of the order for Wa (nested as the size falls).
- **Placement** at size (W, H): the r-th kept row in increasing original index lies at area row a + r, with a = 0 (top),
  (Ha − H) >> 1 (centre) or Ha − H (bottom); columns likewise.
- **From base step b to step k:** every pixel q of the area becomes G(b → k) (§7.4) of the base picture's pixel at the
  place, at size (W(b), H(b)), of the kept row and column q is the place of at size (W(k), H(k)); every pixel that is no
  such place becomes `src`. *(Informative: rows moving up first in ascending order, then the rest in descending order;
  columns through a 320-B row buffer per row.)*

**DRAW, version 2 — two axes.** **w0, w1** both 0 (unscaled) or both 1..2048 with every step's W(t) in 1..2048 (12; one
0 and one not: 12), W(t) eased as H. Output column c of a drawn width W takes source column ⌊(2c + 1)·w / (2W)⌋ (u32),
w the source's width — the row map's form (§6.6); the horizontal anchor places the drawn rect at x (left), x + ((w −
W) >> 1) (centre) or x + w − W (right), the vertical as §6.6. A source pixel (by both maps) is drawn through the level
ramp, its transparency tested on the source, clipped to the area. Sources: a record (each output row's source row
decoded from the stream; a version-2 instance always runs the fast path, which decodes each source row a step
shows once and reuses it for every output row that takes it, §7.12), its source window (below), `new`; `self` only unscaled in
both axes (12). RETARGET's restart path clamps W to 1..2048 and restarts it from the width the track last drew — the
source's own width when it drew unscaled, as C2's H from the source's height (the track's drawn state gains it, as C2
added H). "The source" is the one the track DREW FROM: when the RETARGET's parameters name another record, W and H
still start from what was last drawn on that lens, and on an axis the new segment does not scale the new source is
drawn at its own size from the first restarted step (ruled from both sides' answers, 2026-11-20). **The wheel's sideways icons** are a DRAW v2 of their records with
w0 → w1 at the centre anchor.

**The source window** (DRAW v2 of a record, kind 0): **aux0** the window's first source row, **aux1** its height in rows
(both after substitution; aux1 = 0 means the whole record, and then aux0 must be 0). The window must lie inside the
record, aux0 + aux1 ≤ its height computed in 32 bits (5). **Both window rules are decided in the walk at the record**
— a PLAY, PLAY-AFTER, RETARGET, fire or COMMIT — **never at a SET**, which walks no named record; with kind 2 or 4, aux0
and aux1 must be 0 (5). The source is then the record's rows aux0 .. aux0 + aux1 − 1: w × aux1 pixels whose row r is the
record's row aux0 + r — drawn at (x, y) as any source, its height h = aux1 for the row map and the anchors (§6.6's H
rule does not read h). The read range is the
whole record's (§5.6). With a kind-2 parameter (c'·pitch + arg, §6.2) substituted into aux0 (pref 16), a bound program
draws one row of a strip — the leaving or entering row of a list, scaled or not (Main's Crush drawn from pictures, its
leaving row parked
and then grown from one pixel row; a window's list for every effect, its leaving and entering rows in the band,
unscaled, §7.11; Crush on text rows uses ROWS' `scale` instead, §8.5). Flip draws no source window: on Main it turns the
band forms, and a window's list plays Depth for it.

No immediate mode for the two-axis draw or the window is added (mode 28 stands as §6.6 has it).

### 7.6 GLYPHS (verb 6) and the hash

**The hash** (u32, wrapping): h(x): x ^= x >> 16; x *= 0x7FEB352D; x ^= x >> 15; x *= 0x846CA68B; x ^= x >> 16.
H2(s, a) = h(s ^ h(a ^ 0x9E3779B9)); H3(s, a, b) = h(H2(s, a) ^ h(b ^ 0x85EBCA6B)). Values both models must give:
h(0) = 0, h(1) = 0x688990C0, h(0xFFFFFFFF) = 0x6768824A, h(0x12345678) = 0xF5E71C96; H2(0, 0) = 0xAE6F80F1, H2(1, 0) =
0xA07C7A97, H2(0x10001, 7) = 0x2EC199FE; H3(0, 0, 0) = 0xB015CF54, H3(5, 3, 9) = 0x848366AC, H3(0xBEEF, 12, 1) =
0xB056A444. "mod" below is the unsigned remainder.

**Positions.** A GLYPHS segment's x, y are **offsets**: X(t) = x + ((dx·e + 2048) >> 12) for this lens (x_L/dx_L,
or x_R/dx_R on a per-lens track's right lens), Y(t) = y + ((dy·e + 2048) >> 12). Everything it draws is clipped to the track's area. **Glyphs.** A font is a
224-entry v2 table (§4, 448 B at an off4); code c (32..255) names entry c − 32, an off4 to a v1 glyph record
`[w u8][h u8][RLE]`. **A glyph record is walked once, at the walk that opens the instance; a step does not validate
it again** (decisions F: a write over it closes the instance first, §5.6). Without a per-step walk the glyph renderer
reads only inside the record as walked and writes only inside the track's area: a stream that runs out ends that
glyph's draw. A glyph is drawn at its box's corner through the cell's LUT, a source pixel of 0 not drawn.

**Codes 0 and 32 — one rule for CELLS and RAIN.** Wherever a code appears (a cell's old or new code, an alphabet), 0
and 32 **draw nothing and name no glyph record**: their font entries are never read or walked (a font need not hold
them — entry 0's off4 may be anything), they add nothing to the read range, and they add nothing to §7.12's terms. A
cell or a lit rain cell that shows one shows its box's fill only (CELLS: by phase, when fill is not 0xFF; RAIN:
fillLvl). An alphabet may hold 32 (its codes are 32..255); only a cell's old and new codes may be 0.

**Kind 0 CELLS.** `src` names a **cell table**: `n u16 (1..1024, the largest list count) · 0 u16 · off4[n] u16`, padded to 4 B (the
reserved u16 must be 0, 5; the padding is not read and not in the read range); **aux0** (after
substitution) is the index; an index at or past n is 5, decided in the walk at the cell table. The **cell list** it names: `count u16 (1..512) · alphabet off4 u16 · noise u8 · 0
· 0 · 0` (the three reserved bytes must be 0, 5), then count × `{ bx s16 · by s16 · bw u8 · bh u8 · font off4 u16 · old u8 · new u8 · fill u8 · opt u8 }` (12 B a
cell); old and new 0 or 32..255; fill 0..15 or 0xFF (none); the cell's opt: level bits 0–3, bit 5 inverse, bits 4, 6
and 7 zero (a glyph's 0 pixels are never drawn, so they leave the box as filled). The **alphabet**: `n u8 (1..224) · codes`
(each 32..255), padded to 4 B. Any of these out of its range, or outside the cache: 5 (the walk's). With n the segment's
steps after substitution and N = noise, n − N ≥ 1 (12). **The schedule** of cell c: s_c = 1 + (H2(seed, c) mod (n − N));
at local step t the cell shows its **old** code for t < s_c, **alphabet[H3(seed, c, t) mod n_alpha]** for s_c ≤ t <
s_c + N, its **new** code from s_c + N on. Each step, cells in list order: when fill is not 0xFF, the box `[bx + X, bx + X + bw) × [by + Y, by + Y + bh)`
is filled with `fill` unless t ≥ s_c + N and new ≠ 0 (by phase, not by the code shown); then, unless the code shown is 0
or 32 (above), its glyph is drawn at (bx + X, by + Y) through the cell's LUT `make_lut((opt & 0x20) | ⌊(opt & 15)·lvl(t) / 15⌋)`,
lvl(t) eased from lvl0 to lvl1.

**Kind 1 RAIN.** `src` names a **rain record** (16 B): `cols u8 (1..128) · trail u8 (1..32) · cw u8 (1..255) · ch u8
(1..255) · font off4 u16 · alphabet off4 u16 · headLvl u8 · tailLvl u8 · reveal u8 (0..2) · fillLvl u8 · spread u8 ·
flicker u8 (1..255) · 0 u16` (levels 0..15; out of range or reserved bytes: 5). With the track's area (l, top, Wa, Ha) on this lens, R = ⌈Ha / ch⌉.
Column c lies at x_c = l + X(t) + c·cw, its cell row r at y_r = top + Y(t) + r·ch, its start offset o_c = H2(seed, c) mod (spread + 1)
and its head at local step t `head_c = −o_c + (((R + o_c + trail)·e) >> 12)` (e = E[t], `>>` arithmetic). **Lit cells** r with head_c −
trail < r ≤ head_c and 0 ≤ r < R, u = head_c − r: the box `[x_c, x_c + cw) × [y_r, y_r + ch)` filled with fillLvl, then
the glyph alphabet[H3(seed, c, r·256 + ⌊t / flicker⌋) mod n_alpha] drawn at (x_c, y_r), **clipped to its cell's box**
(code 32 draws nothing — the rule above), through `make_lut(⌊L_u·lvl(t) /
15⌋)` with L_u = (headLvl·(trail − 1 − u) + tailLvl·u) / (trail − 1) (headLvl when trail = 1). **Above the trail**
(0 ≤ r < R and r ≤ head_c − trail): reveal 1 paints the column's cell boxes from the shadow (`new`, OWN programs only), reveal 2
fills them with fillLvl, reveal 0 leaves them. Below the head nothing is painted. With reveal 1 or 2 the track is in
place (§7.2: its base below the head is the picture it keeps).

**Read range:** the program, the cell table and the list aux0 selects — no other list of the table is followed or read —
(or the rain record), the alphabet (its n + 1 bytes; its padding is not read), **every font from which the walk reads a
glyph entry, counted whole (its 448 B)** — a font named only through codes 0 and 32 is not read and not in the range —
and every glyph record a cell's codes or the alphabet name in each of those fonts, codes 0 and 32 excepted (above)
— all walked at the PLAY, the COMMIT or the fire (5), each (font, code) pair once a walk for a program's first four fonts (a font past the fourth is walked once a segment: the same answers, a longer walk; the designed programs name one or two). A cache write that meets it closes the instance (§5.6). **Cost (I):** ≈ 200 cells × (a box fill
and a glyph of ≈ 200 px at the DRAW rate, its record decoded once) ≤ 15 ms a step at §7.12's rates; rain ≈ cols × trail glyphs, ≈ 13 ms for
53 × 8; the walk at a fire ≈ 1–3 ms more in field 16.

### 7.7 PLAY-AFTER (mode 26 sub 8)

`[26][8] slot u8 · period u8 · prog u16 · tag u16 · after u8 · P0..P3 s16` (15 B after the two header bytes) on a
bit-11 build; allowed alone and in a batch, refused 8 in a self-test step; its order is §7.2's. A refusal sends its outcome-2 114 body as a PLAY's does: field 2
the slot and **field 3 the tag**, read from the same bytes, whenever the message holds them (§5.8's A.2). **What it does:** PLAY's
close pass, except that an owning instance in slot `after` is not closed. **If slot `after` holds an owning instance,
drawing or done**, the new instance records that instance's (slot, tag, ordinal) and takes t0 = the later (signed 32-bit
compare) of now and t0_a + T_a·P_a (that instance's own t0, T and P) when it is drawing, and t0 = now when it is done;
otherwise t0 = now and nothing is recorded. The rest is PLAY's (no END: the program is OWN; the END CRC; opens the
instance, owning; sets the engine's flag; the message's present).
- **When it is due:** while its t0 is ahead of now (`(int32_t)(now − t0) < 0`), nothing is due and its due time is t0
  (§5.2); after t0, while its `after` slot holds the recorded (slot, tag, ordinal) in state drawing, nothing is due and
  its due time is now plus its own P. The plan reads both without the word (a torn read costs a wake). **The plan's W
  (§5.2; the vectors' `W`) is the earliest due time over all slots, a waiting slot's included, and 0 when any slot has a
  step due with nothing outstanding** — so a waiting slot's own due time decides W only when no other slot is due
  earlier. After t0 its recorded instance, while drawing, always has its step T due (that step fell due at
  t0_a + (T_a − 1)·P_a, before t0), so W is 0 there, set by the late out half; once the recorded instance is done, a
  future t0 is the waiting slot's due time (W = t0 − now when nothing else is due earlier: the in half one period after
  the out half's last step). **The copy hook
  decides each slot's waiting test on the slot states as they stood when the present began**, so an out half's step T
  and its in half's first step are never drawn by one present, whatever their slots.
- **At its first drawn step** the hook empties the recorded instance — when the `after` slot still holds that same
  triple and it was done when the present began — silently (its notify went at its step T) and **with no stale mark**
  (an emptying, not a close: the in half covers the out half's owned rect and this present draws a step, so it goes
  whole), then draws. k is computed
  from t0 as for any instance, so a late start folds. A recorded instance the phone closed in between is not there to
  empty.
- **A close of a waiting instance** (one that has drawn nothing) is a close of a drawing instance: outcome 1.
- Telemetry 40 bits 4–7 show the slots in state drawing, opened by a PLAY-AFTER, with d = 0 (§7.9).

### 7.8 The ring list and the cursor parameter

- **Mode 27 sub 4 LIST-RING** (bit-11 build; §6.3's table and order carry it): LIST's body, then `flags u8` (bit 0
  RING; bits 1–7 zero, 12). **With EFFECTS clear a LIST-RING is refused 15** — §6.3's order: … → BIND (15) → EFFECTS
  (15, LIST-RING only) → values (12) — and changes nothing. It applies LIST and sets the list's RING flag to flags bit 0; a plain LIST clears it; the empty table
  (§6.3) clears it. With RING the shift is applied modulo the count: cursor := (old + shift) mod count, mod Euclidean
  (never negative), never lost by the shift; a lost cursor stays lost (DISCARD and SETTLE restore it).
- **A fire on a RING list** (§6.2 step 9): count 1 with a step ≠ 0 → the edge (a tap on a one-item list is not an edge); else c' = (cursor + step) mod count (Euclidean) and the
  **virtual cursor** v = cursor + step (unwrapped). Parameters: kind 1 the item table's entry at (v + arg) mod count
  (Euclidean; no item table → the edge); kind 2 v·pitch + arg (s32, outside s16 → 12); kinds 0 and 3 as on any list. The
  list's cursor := c'. The 115 carries **field 18 = 1** when v ≠ c' (outcome drew only); otherwise it carries no field 18. EFFECTS clear at a fire on a
  RING list → 15 (step 7). COMMIT, DISCARD and SETTLE are unchanged (absolute cursors; COMMIT's cursor below the count).
- **SET's kind 3** (bit-11 build, while EFFECTS is armed; else 12): the parameter is cursor + arg, the cursor **before**
  the move (s32, outside s16 → 12), on any list — the index a per-cursor record needs (a local Encode's cell list). A
  fire on an entry with a kind-3 parameter while EFFECTS is clear (a hand disarm leaves entries) → 15 (step 7).
- **The phone's staging guarantee** (§7.11): past each end the strip holds the other end's rows, so the picture at the
  virtual row equals the picture at c', and the COMMIT of the fire's parameters writes the bytes the phone's model holds.

### 7.9 Flags, telemetry, capabilities, reasons, the ladder

- **Flag bit 6 EFFECTS** (needs DRAW2 and ENGINE; LIST-RING and kind 3 also BIND, as every mode 27 does): read once
  per message or fire, at its first use, under the word where §7.2, §7.7 and §7.8 name it. A FLAGS_SET of it alone is taken (status 0). It clears at every
  release point and is refused without the lease (status 3). **A disarm closes nothing**, as a clear of ENGINE or BIND
  closes nothing on the installed build (V-src `damage_ext.c` 532–540: FLAGS_SET writes the flag word and nothing else;
  §5.8, §6.8): open instances run on to their end, each on the renderer its walk chose (§7.12: the path is the
  instance's), and the next version-2 PLAY is refused 5. The phone CLOSEs all before it disarms EFFECTS (§5.8's rule,
  §7.11).
- **Nothing of C3 is taken with flag bit 6 clear:** a version-2 record is 5 wherever it is walked (a PLAY, RETARGET,
  fire, COMMIT or SET); PLAY-AFTER (26/8) is 15; LIST-RING (27/4) is 15; SET's kind 3 is 12; a fire on a RING list or on
  an entry with a kind-3 parameter is 15 (§6.2 step 7). What is not a message follows: an instance opened with bit 6
  clear runs C2's renderers (§7.12), the wake waits as C2's (§7.10), and the destroy site acts only while an owner is
  open, which no message can open with bit 6 clear (§7.3).
- **DamageCaps bit 11:** version-2 records, OWN and LAND, PIECES, SHRINK, GLYPHS, `new`, the two-axis DRAW, the source
  window, the step budget, the fast DRAW path, PLAY-AFTER,
  LIST-RING, kind 3, refusal 19, field 18 of the 115, telemetry 40 and 41, the plan's late step (§7.10). Features `0xdff`.
- **Telemetry 40:** bits 0–3 the slots that own, bits 4–7 the slots in state drawing, opened by a PLAY-AFTER, with
  d = 0 (a closed or emptied slot never shows); computed at each read
  without the word (a torn read costs one wrong bit); always sent on a bit-11 build; the record's compile-time bound
  grows by one two-byte-tag field.
- **Telemetry 41:** the bytes of the display task's own 2,048-B stack that were never written, as that task last
  read them (it reads its own stack only, upward from the stack's base to the first byte that is not the fill, and
  only while bit 6 is armed); sent once it has been read this boot and kept at its last value after a disarm or a
  release, as 34 and 37 are (a stale figure after a disarm is not a fault; the next armed read replaces it); a
  second two-byte-tag field in the record's bound. It is the glasses' own reading of the stack figure of §7.12 (the
  display task's worst path on the candidate is 1,916 B by `tools/verify.py` step 7 — the path through the copy hook's
  in-frame stock copy with an estimated stock chain; on the paths real use takes it is 1,116 B with bit 6 clear and
  1,320 B with it armed, the flash-readiness review, 2026-11-20: a reading under 132 is a finding).
- **Reason 19:** a fire whose close set holds an owning instance (§7.3).
- **Ladder stage 5 = EFFECTS** with stage 4's flags (flags 0x7c), set by hand as every stage (`probe c1=5`), never
  advanced by itself; a hand `flags=` probe cannot arm bit 6 beyond the stage; its rung is recorded before its
  FLAGS_SET. **Its hold-back is stage 4's (§6.8) and lands where stage 4's does** — a reset after stage 5 was armed
  holds it back to **stage 3** (no input hook) until the next case-in or calendar day, the row or `probe c1=5`: on a
  bit-11 build stage 4 already runs this build's fire path (the budget's C at every fire, refusal 19's test, the RING
  and kind-3 checks), so a fault there would come again at every bound gesture were BIND left armed (the first
  review pass of the phone's wire, D-1, 2026-11-20). The stored stage stays 5; the lifts restore it. Persisted as
  §6.8's record. **On a build that cannot arm stage 5** (no DamageCaps bit 11) a stored stage 5 arms stage 4 and
  writes stage 4's record, and its hold-back arms stage 3 alike. **The Settings row `Local input · re-arm` lifts the
  hold-back and keeps the stored stage** (a stored 5 arms 5 again); **`probe c1=4`** with a stored, held-back
  stage 5 lifts the hold-back as `probe c1=5` does (§6.8's "`c1=4` lifts") and sets stage 4. While a hold-back is in
  force the row and the keeper's note say the stage the session arms (3) and what is held back. **EFFECTS is armed after BIND:** stage 5's
  start is stage 4's with one rung appended — each arm's FLAGS_SET `0x7c` after its `0x3c`.

### 7.10 The plan's late step

On a bit-11 build, after the thread's successful put, the wait is **1 tick** — in place of §5.2's one period — when all
of these hold, each decided from what one wake reads: (1) **EFFECTS** is armed (flag bit 6, read once by the wake,
without the engine word, before its first plan); (2) **the present that followed the put drew a step:** some slot that
was due in the plan before the put has a larger d in the plan after it (both plans read each slot's state and d once
without the word, §5.2; the wake keeps the first plan's d values for the comparison — nothing is kept across wakes);
(3) in the plan after the put a step is due with nothing outstanding, and **every** due slot's k is exactly d + 1. In
every other case §5.2's rule stands: with EFFECTS clear the wake waits exactly as C2's; a put whose present drew nothing
— the hook lost the engine word, the panel was off, the stock path, or the display task had not yet run the copy hook
when the put returned — keeps the one-period wait (or §5.2's outstanding rule), so a word held elsewhere never turns into
a present every few ticks; a slot at k ≥ d + 2 (a real overrun) keeps the one-period wait, which yields to the ui_task. A
torn read of d costs one wrong wait (one tick or one period), never a wait of 0. The pure plan, and so the vectors' `W`,
are unchanged. **Host pins** (the shim's synchronous `wake` runs the try, the put, the copy hook and the refresh, then
the second plan; a host-only door returns the wake's wait): the 1-tick wait with progress and every due slot at d + 1;
one period with no progress (a door makes the copy hook lose the engine word); one period at k ≥ d + 2; §5.2's wait with
EFFECTS clear. Why (`C3-design.md` §7.1): a step that ends a few ms past the next due time was passed over by the
one-period wait; with this it is drawn a few ms late.

### 7.11 The phone's rules (phone code; none of it is firmware)

- **Owners in the mirror.** The mirror holds every owning instance and its owned rects per lens; a write that meets an
  owner's **meeting box** (§7.3: both lenses' owned rects, as the glasses' own closes decide) CLOSEs the owner in the same
  batch first (C1's rule for a write meeting an open instance) — **except the writes of a transition**, from its out half's PLAY to its end (RIGHT's body of the in half, or the
  phone's CLOSEs of both slots): the arriving frame's batches are written under the out half on purpose and the
  held present keeps them off the panel; a write under the in half — his next input's frame, a chrome tick, the
  window's own repaint — shows at the in half's next step where it draws from `new` (the live shadow, read at every
  step) and at LAND otherwise, so nothing waits and **a transition plays in full** (`MOTION.md` §7; the first review
  pass of the transitions, 2026-11-20). They leave both owners open; a write meeting any OTHER owner's box closes
  that one first, as before; a second act replaces the run (its out PLAY's close pass ends what is left: the latest
  input wins). **No wrap PLAY meets a transition: at stage 5 no staging holds a wrap record** (where Main's paint wraps
  its list is a ring list, below; where it does not, there is no wrap to play), so a notch at Main's end under a
  transition is a ring fire refused 19 (§7.14) and applied as today — the row shows at the in half's next step or at
  LAND, and the transition plays in full (C3 X2M0, decisions AZ (2); were a PLAY sent there, its close pass would end
  the run as a second act's does);
  the panel model leaves an owned rect as it is through every held present, and takes the shadow there at LAND or at a
  close. **An owned rect stays out of the phone's agreement scan while its mark stands** — a done owner (an out
  half, the freeze) holds step T there while belief moves on beneath it; the scan reads the rect again after LAND or
  a close.
- **A transition** is an out half (OWN, no LAND) played when the phone acts, the arriving frame in as many batches as it
  takes, and the in half (OWN + LAND) by PLAY-AFTER naming the out half's slot in the last of them; **an in half's tracks
  cover its out half's owned rect**; an in half with no out half and a frame of several batches is preceded by a
  one-step freeze (PIECES uniform, dx = dy = 0, T 1, OWN) — a form no shipped effect needs (each has an out half at
  every height, length and frame count), so the phone does not build it. The cover's CLEAR of a bound list rides the out half's batch
  (§6.7). **After RIGHT's outcome-0 body of an in half, the phone's next batch CLOSEs the out half's slot** (empty on
  RIGHT; it ends an owner a lens kept after losing the in half, which LEFT cannot report) — **unless the phone has PLAYed
  that slot again since** (that PLAY's close pass ended any leftover on both lenses). **With no in-half body by the
  backstop** (counted from RIGHT's out-half body: "Phone rules added or changed on 2026-11-21" below,
  `TransitionRun.deadlineMs`), the phone CLOSEs both slots (the one rule that ends a waiter if one ever stays).
  **A tag is not reused in a slot while a PLAY-AFTER names that slot** (a later instance matching a recorded triple
  would be waited on and then emptied).
- **Pacing.** No PLAY-AFTER before the arriving frame is complete in the shadow; no cache write into an open owning or
  GLYPHS instance's read ranges — each is one interval from the lowest to the highest byte it reads (§5.6), so an atlas
  patch of any face stored between two faces a GLYPHS instance reads waits for its end. An alphabet names only codes
  packed as real glyphs in every font its cells use (an unpacked code draws the shared tofu record). Before a disarm of
  EFFECTS, ENGINE or DRAW2 the phone CLOSEs all and lets that reach both lenses (§5.8's rule, EFFECTS added: a disarm
  mid-transition would otherwise refuse the in half and leave the out half owning).
- **Later tracks over a still in-place track** (a dim under Encode's cells, a rain) repaint at every step what they
  painted at the step before (§7.2's fold condition; a cell that settles to a non-zero code over a dim keeps its fill,
  or settles to 0).
- **The ring list:** LIST-RING only while EFFECTS is in force; the strip's margins hold the other end's rows; without
  EFFECTS the wrap stays the phone's PLAY at the edge report (APK 0.80's). **LIST-RING is offered only for a list whose
  own paint wraps; a list that paints blanks past its ends keeps LIST and its staged edge, and its wrap stays the
  phone's (the PLAY where the staging holds a wrap record, else the shell's frames)** — Main's eight rows wrap at 288
  and 352 (margins of k + 1 rows of the other end each side, so that a program at v = −1 or n reads only the strip; no
  wrap record), and at 416 and 480 its wrap stays as it is below stage 5 (decisions AD, S2). A list whose programs read
  only kind-1 parameters needs no margins: the guarantee holds when the list's paint at cursor c shows item
  (c + k) mod count at every place k its programs draw. The switcher's wheel does so at three entries or more and is
  not bound at one or two (at two its paint shows the other entry above only). **On a RING list the phone
  measures a report's cursor against its row modulo the count (the shorter way round), in P3's bound and in the tap
  rule's condition 4, and predicts fields 10–14 at v = ((field 8 − step) mod count) + step when field 18 is 1** (S4); the
  answer is the COMMIT of the report's own parameters, naming the absolute cursor (field 8). **On a RING list the message
  that rides before every answer naming it, and the whole table's LIST (P1), is LIST-RING with shift 0 and flags 1** (S5: a plain
  LIST clears RING) — on the phone one writer makes every LIST, so the start's, a front change's, the whole table again
  (a refusal record naming 27, one naming 26, a refused flush) and the riding LIST all carry the list's form (a batch
  dropped whole re-sends no LIST, P1). **When a ring list's message does not land:** a new staging's batch from a
  change of the front carries its LIST-RING ahead of its SETs, so a LIST-RING refused there leaves the SETs unrun too (a
  refused sub-message ends its batch, §4); the start's batch and the whole table again carry [CLEAR 0xFF, SETs,
  LIST-RING], so a LIST-RING refused there leaves the SETs run under the list the lens held — the same ring list, or
  count 0 after a release point, where every notch is an edge — until the LIST-RING riding before the next answer heals
  it (C3 X3M0, decisions BB (5)); the phone writes no plain LIST for a ring list and stages no wrap record at stage 5,
  so an edge reported at a ring list's end is applied as today and its row drawn by the shell's frames, as at 416 and
  480, and the LIST-RING riding before that answer sets RING again with the cursor kept (§7.8: shift 0 over a plain
  list). A wrap notch is a notch for P5 (its 115 owes one scroll message of its id's direction, which stock sends
  outside its rubber band (§6.1) whatever the hook did) and for the carry.
- **Version 2 only at stage 5**: a build or a session without EFFECTS keeps version-1 programs (today's pan and press).
  The transport gates PLAY-AFTER, LIST-RING and kind 3; a version-2 program record travels in a cache write the transport
  cannot tell from an image, so the builders keep version-2 records out below stage 5.
  EFFECTS is armed at the session start, before any PLAY, so every instance the phone opens at stage 5 runs the fast
  DRAW path (§7.12).
- **A transition's records' and lists' writes are cache writes under §6.7 P9's count rule.**
- **A list whose programs use a source window** (Main's while Crush plays from pictures; a window's list for every
  effect, below)
  stages with pitch = +row height and draws its strip tracks as windows at fixed y's; the strip carries margins (blank
  rows, or on a ring list the other end's rows, §7.8) so that no window leaves the record (5). Main's other effects
  stage with pitch = −row height. **An effect change keeps the list's staging,** except into or out of Matrix or
  Scramble, whose records are part of the staging: that change is staged again whole — with Main in front (made while
  Settings covers Main it waits for the return, so a pass through Matrix or Scramble to another effect re-makes the
  programs alone). Scramble's noise N = max(1, ⌊T/3⌋) is part of its records: his change of `Scroll length` or `Scroll
  frames` under them is a programs-only re-make where the T it gives keeps the noise, and staged again whole where it
  changes it — with Main in front, or at his return when a cover is up (so a pass through such a value to one that
  keeps the noise, or back to the staging's own motion, stages nothing). A re-make whose pans come back as the fallback
  (the version-2 check refusing them at the new T) drops the staging at once, cover or not, and Main is staged again
  whole with Main in front. Auto's steps under Scramble's records are floored at its noise + 1, so the period in force
  alone never leaves the noise no step; the period note says when the floor is in force and the notch's length against
  the length asked. A staging that gave the effect's records up (it then plays Depth, said) keeps
  Depth's pans while the motion it was made for is asked: Auto's re-makes re-make its programs alone, as does a change to
  an effect without records; a change back into the effect, of `Scroll length` or of `Scroll frames` stages again (the
  records tried once more, one full staging per change), as do the rows, the cache, the layout, the depth setting, the
  effects mode and a session start. Otherwise its programs alone are re-made into the spare pan slot, counted (field 17)
  and then SET; where the change moves Main between the two pitches its LIST carries the new pitch ahead of those SETs
  (the pitch switch, S6, below); a window's list keeps +row height for every effect, so its SETs go alone. A staging
  with no spare pan slot is staged again whole.
- **A window's list** (decisions BC, CV, DA): a window's list of two rows or more is staged and bound only at stage 5
  on a 256 KiB session — at 160 KiB and below stage 5 nothing of it is sent — as glasses list 1 in slot 0, entries
  3–5 (Main's list is list 0, entries 0–2, in the same slot: the list in front holds it, §6.7). A list of more rows
  than a list holds, or whose strip would be taller than a record (2,048 px), is not bound, and its notches go as
  today. Its staging is the strip — one fixed segment per strip row and, past each end, the list's own paint: k + 1
  rows of the other end where it wraps (LIST-RING), k blank rows where it does not — and two pan slots (one where the
  space is short), laid out as §6.9 says; no band forms, no item table (LIST's items 0xFFFF), no press (its tap entry
  is report-only under `report` and `glasses`), no wrap record. Pitch +row height, every track drawing the strip as a
  source window: P0 the first strip row of the window both row tracks draw (kind 2, argument (M − k − 1) × rowH a
  notch down, (M − k) × rowH up; M the strip's rows before row 0, k the rows shown above the band), P1 the entering
  row (kind 2, M × rowH), P2 the leaving row (kind 2, (M − step) × rowH), each read into its DRAW's aux0; P3 kind 0.
  The band tracks' area is the band less its two 2-px rules; they draw the leaving and the entering row's row form
  (None the entering one alone) 4 px below the band's top, so at END the band area holds the entering row's row
  form, and the band itself goes with the cells P3 holds to the motion's end. It plays None, Depth, Slide and Fall;
  asked for Crush it plays Slide (this form, the strip's; on text rows: §8.9, "Crush on text rows"), for any other
  effect Depth. It is kept while Main, the clock or a screen that is not a list is
  in front — the batch that brings it back carries its SETs and §6.7's DISCARD naming the row, no LIST and no record —
  and is replaced when another window's list is in front (a document's staging also goes when its own window, at the
  staged level, shows a document of another model with no list in front, §7.11); a change of its own view's row count, of the layout or of
  its planes makes a new staging with a new mark. A staging of Main's that reaches into its space drops it (Main
  wins); one already staged where the wheel's block is laid out yields: its entries are CLEARed in a flush before any
  write of the block's, and it is staged again below the block.
- **A document** (decisions D111–D114; the sizing read's form): a window's scrolled body (`DocView`) is a list whose rows
  are its lines and whose cursor is its top line. It is bound only on text rows (§8.9 "A document on text rows"), as
  glasses list 1 in slot 0 like a window's list: entries 3 and 4 its scroll entries, step +s and −s with s the window's
  lines a notch, entry 5 its tap, report-only (the tap opens the window's actions on the phone). LIST's count is the
  staged lines − the visible lines + 1, so every cursor shows staged lines only. A pan is one track over the body (the
  content less its pad and the rail, the visible lines tall, at the window's plane) over a level-0 backdrop (the decay
  0x22 with `Trails` in force, §14.9): one ROWS
  segment of the row table, visible + s rows from the upper of the two top lines (P0 kind 3, arg min(0, step)), moving
  −step line heights over T; P1..P3 kind 0. END is the window's own paint at the moved top line. It plays None (one
  step) and Slide (the ease-out); asked for any other effect it plays Slide, said (the body's own effect is his to
  rule). A notch past a staged end is the staged edge (§6.4). With the window's scroll acceleration on (Reader's
  `Accel`) the document is not bound — a SET's step is one number — and the phone draws every notch, said. So too where
  the window gives a reason (`unbound`): Files' image and PDF page (its lines are strips of a picture) and Torrents'
  details (a moving transfer's numbers change at each snapshot, faster than its lines are staged again) and Tmux's live
  pane while it changed within Tmux's own pace (its output changes faster than its lines are staged again; one constant
  of Tmux's, never the shared re-stage pace); the reason is said once while it stands, naming the window by its id.
  Reader, Files' text (its text and its PDF text), Games' character, bankroll and hand history, Music's track info,
  Torrents' tracker page and Tmux's live pane (the normal screen, its top line following the end; a document only while
  the shell says bound lists are in force, `ShellServices.boundListsInForce`, the canvas below) and history may be
  bound (where their lines run past the visible ones and a notch). **A document with an end hook** (Tmux's history: the notch toward
  the end that reaches its last top line returns to the live pane, `onPastEnd`) is a list of its lines less the last:
  its last line is never staged, so its last top line lies outside every window's count, and the notch that reaches it
  is the staged edge (§6.4); the phone runs the hook as below stage 6, and the glasses never draw the last top line.
  From the live pane until the PC's answer has been laid out or has ended (the capture or its layout failed, or its
  lines did not join), the live pane and its history are one document — one model, one level, every line counted, no
  end hook: its lines freeze at the first notch up, and the notch back to their end is the glasses' pan, then the live
  pane — unless the pane changed meanwhile: the glasses take that notch and the phone's next batch ends it before a
  step is drawn (a DISCARD, the entries cleared: the staging is another capture's), then draws the newer capture.
  Entered from a pane that changed within the pace, or from the alternate screen's canvas, that history is
  `unbound` "the PC's lines are not in yet", so the phone draws its notches as at stage 5 and an entry is staged once.
  Once the answer stands the history is a document of its own (a fresh model, its level), with the end hook above. A
  site opens a fresh `DocModel` for each document it shows (another file, character, hand, release, track, history or
  pane content): the staging is keyed on the model,
  so another document with the same line count is a new staging, never the last one's rows offered again. Reader opens one
  for each book and for each layout of it, from the moment the layout is asked for.
  **A figure's coarse picture** (decisions D108; the sizing read's form, 4×4 blocks of 16 levels): where the phone
  draws a notch or composes the body and a line it paints as a picture enters that the glasses do not already show and
  no staged record holds — a strip of 12,000 px or more, as the split of `Slide fill` — the first flush carries that
  line coarse (each 4×4 block, anchored at the line's corner, the mean of its pixels at 16 levels) and the next flush
  the full picture. At `Slide frames` = off a notch is one flush, the translation with the entering figure coarse, and
  the next flush the full picture (824 B, then 10,202 B: a 7-line figure 200 px wide at 352, simulator, measured); at
  more frames each frame's strip goes out coarse and the next frame fills it. Never staged on the glasses, and never sent where the glasses draw the notch (inside a bound
  document's window they draw it from its records, and a compose while it is bound makes nothing coarse); a notch the
  phone draws at a bound document's staged edge sends an entering figure coarse, and the fill follows. A compose that
  sends it coarse does not compare the document's staged lines with what it drew (§8.9) — a return from Reader's
  actions level to a figure filling the view would otherwise drop the staging and stage it again whole — and the
  fill's compose does, unless a notch's slide is under way when the fill's message runs: no compose follows then, the
  compare waits for the next compose of the content, and the document is on offer meanwhile, its pans the ones asked. Never
  with `Slide fill` = whole or a surface floating on the content; a figure not yet decoded keeps its frame.
- **A window's list under a transition** (decisions DA (c) 1, DK 1, GC 1–3, 5): from the act to the run's end a
  window's list that has no counted staging is painted a row per idle turn (the atlas takes the characters its rows
  draw under the Pacing rule above); under a run whose effect does not hold the cache it is then laid out and its
  records are written as every other writer's are (the Pacing rule; they lie in Main's region, which a path effect does
  not read), and its count is first read at the last record's acknowledgement, never between two of its records; under
  Encode and Matrix and the one in-half period after them it is only painted and its records follow. Its LIST and its
  SETs follow the run's end — a staging counted in the run is offered at the first poll after it — and nothing of a
  counted one is re-staged before it. **A Select from a bound list into a new level:** the CLEARs of entries 3–5 ride the out half's batch (the
  cover's CLEAR, above) and nothing of list 1 is SET before the run's end, so a notch in the in half matches no entry —
  the stock path (§6.2), no 115 — and the phone applies it as today, shown as any write under the in half is (above);
  the new level is bound after the run at the phone's row (§6.7's return rule). **An arrival at a kept staging** (Settings → Main → Settings): its SETs ride the held frame,
  so a notch in the in half fires on list 1, is refused 19 (the in half's owner, §7.14) and is applied as today; the
  staging and its mark are kept. Both are modeled (the simulator's rules).

**Phone rules added or changed on 2026-11-21** (`HANDOFF.md` §101; the stages' reports carry the detail):
- **The transitions' backstop counts from what RIGHT reported.** Once RIGHT's out-half body is in, the phone ends a
  run whose in-half body has not come by `max(out body, PLAY-AFTER's ack) + T·P + 500 ms`; without the out body, by
  the acks' rule plus 750 ms (the acks it reads are the ends of the phone's own write calls). Measured on his
  glasses the in half follows the out half on time, but the out half ends about 195 ms later than a rule counted
  from the out PLAY's ack: the old rule ("its nominal end plus one period") fired on six transitions in seven.
- **Matrix's out half may end on a step that paints nothing.** Its rain brings the drops in over the old screen no
  further than one trail and, as a rain segment must end at E[n] = 4096, its step T lights nothing: the out half's
  last picture is step T − 1's, so "later tracks over a still in-place track repaint at every step what they
  painted at the step before" does not hold at that one step — a lens that folds step T − 1 shows step T − 2's
  shorter trails for one period, inside the owned area; the in half's first step covers every cell either drew.
  Both halves' grid sits at one plane: the nearest of the leaving screen's, the arriving screen's and Global `Depth`
  (the two bars' plane) — a window's own Depth row set further back than Global keeps the rain at Global, and the
  Lock Screen's 0 holds both ways. Where none of 16 seeds from the act's own gives each drawn out step a picture of
  its own, the phone leaves Matrix out of the act's pick with that reason (never reached in the sweeps, modeled).
- **The pitch switch (S6).** A change between a scroll effect of pitch −rowH and one of pitch +rowH (Crush drawn from
  pictures) goes as
  the programs-only re-make with the LIST (LIST-RING on a ring list) carrying the new pitch ahead of the SETs in
  one image; the fresh mark and the report's own program and parameters both refuse a report computed at the old
  pitch. The switch is Main's alone: a window's list is at +rowH for every effect (above). On text rows no parameter
  reads the pitch (§8.9: every one is kind 3 or kind 0), so a change to or from Crush there needs no switch.

### 7.12 Costs, the step budget and the fast DRAW path

**Renderers visit only the output pixels inside their area.** Every renderer of §5, §6 and §7 clips its output rect
to the track's area before it walks it — a scaled or two-axis draw never visits an output pixel outside the area, so a
track's pixel work is bounded by its area (on a bit-11 build, every path).

**The path is the instance's.** The walk that opens an instance — a PLAY, a PLAY-AFTER or a fire — chooses its renderer
by the EFFECTS value that message or fire reads (§7.2): armed, the **fast DRAW path** below; clear, exactly C2's path.
The instance keeps that choice to its end — through a FLAGS_SET (a disarm closes nothing, §7.9) and through a RETARGET
(which walks again on the instance's path, below); a COMMIT opens no instance, and the local instance it adopts keeps its
path. A version-2 instance always runs the fast path (version 2 needs EFFECTS); a version-1 instance runs it when it was
opened with EFFECTS armed. The display task reads no flag to choose: the choice is the instance's. The fast path's
pixels are C2's pixels by definition — every v1–v4 vector answers alike with it forced on or off, and a host
differential test compares the two paths on random records, clips, offsets, scales, windows, levels, transparency and
inversion. What it changes is how a DRAW or REVEAL of a record reaches its pixels:
- **One walk stands for the instance's life.** A track's record is walked at the PLAY, PLAY-AFTER or fire that opens
  the instance, and **again at a RETARGET**, which walks the records its new parameters name (5 as at a PLAY) and
  recomputes everything kept for the values it sets; each record's width, height, stream start and length are kept in
  the instance and not walked again at each step. What the per-step walk guarded is guarded by the contract already:
  every writer of the cache (12, 19, 25 and a PLAY's capture) closes an instance whose read range it meets before it
  writes (§5.6, R1.20), and a release point withdraws the cache under the engine word, ending every instance. **Without
  a per-step walk a renderer reads only inside the kept stream and writes only inside its area: a stream that runs out
  ends that draw** (decisions F).
- **A kept start and an early stop.** Each DRAW or REVEAL segment of a record keeps a start (8 B): the stream position —
  a byte offset and the pixels of that token already passed — of the first source row any of its steps can show inside
  its area (over j = 0..n, the row map and the window included). **At a RETARGET the start covers every state the
  restarted steps can paint, from the state this lens last drew to the new final** (RETARGET's shape gives a track one
  moving segment, §5.5). Each step decodes from the segment's start and stops after the last source row its output
  inside the area takes.
- **A source row is decoded once a step.** A scaled draw decodes each source row it shows once into the 320-B row
  buffer (only the columns its output inside the area takes) and writes every output row that takes that row from the
  buffer.
- **Runs, not pixels.** An unscaled draw writes a run of one level as whole bytes, with at most one nibble at each end,
  through the level's table, transparency tested once per run; a draw from the row buffer whose width is unscaled writes
  two pixels a byte through the byte table below; a draw whose width scales writes a pixel at a time (the column map).

**How the other renderers write on a bit-11 build** (their pixels are §7.3–§7.6's; the budget's byte rates are for
these forms):
- FILL, a level backdrop, REVEAL of a level, a cell's box, rain's fills and every vacate fill: whole bytes with a
  nibble at each odd edge — C2's fill (V-src `damage_motion.c` 778–791).
- The backdrop `new`, REVEAL of `new`, rain's reveal 1 and LAND's copy: a byte copy from the shadow at the same place,
  a nibble at each odd edge.
- DRAW of `new` whose width is unscaled, PIECES (both layers) and SHRINK's rows: two pixels a byte through a 256-entry
  **byte table** built for the track at the step from its level ramp (or G, §7.4), transparency by a mask computed from
  the source byte, an odd horizontal offset by combining two source bytes, a nibble only at an odd edge; the table lives
  in the context (256 B a lens).
- Glyphs (CELLS and RAIN; ROWS on a bit-12 build): a token at a time — each RLE token is decoded once and cut at the
  glyph's row ends, a token of level 0 is passed with no write, and each lit piece inside the clip is written as one run
  of whole bytes with a nibble at an odd edge through the cell's LUT (`damage_run_fill`); the walk stops at the first
  row at or below the clip and passes the rows above it with no write (V-src `damage_effects.c` 602–627,
  `damage_draw.c` 329–335). The 10·g term below stays an upper bound for it.
- `self` (the capture blit), SHRINK's columns and every draw whose width scales: a pixel at a time, at C2's rate.
G (§7.4) is built once per present as a 16-entry table; GLYPHS walks each (font, code) pair once a walk for a program's first four fonts (§7.6).

**The step budget** (12, after the values, §7.2's order). At a **PLAY, a PLAY-AFTER, a RETARGET and a fire** on a
bit-11 build the walk computes the opened or restarted instance's cost **C** and, for a version-2 program, judges the
**sum** below (**a SET judges no budget**: it has no parameters, and a cost can hang on them — a CELLS index by kind 3;
the fire judges the program with its own); a **COMMIT** of a version-2 program, which opens no instance, judges its program's own C against the
cap. C is in units u (1 u ≈ 1/64 µs of the display task). **Every term is computed from both lenses' rects** — A is the larger of a track's two areas in pixels (one rect
counts for both), Wa and Ha the larger widths and heights — so both lenses decide alike. C is the sum over the program's
tracks of 1,024 + the backdrop's term + the largest of its segments' terms:
- backdrop: a level or `new` A; `self` 10·A; none 0;
- WAIT 0; FILL A; REVEAL of a level or of `new` A; DRAW or REVEAL of `self` 10·A;
- DRAW or REVEAL of a record: 26·L + 4·A, and 26·L + 10·A + w·Ha when a DRAW's width scales (w the record's width) —
  **L the bytes of the tokens that hold a pixel of the source's rows** (the window's rows; the whole record without
  one), as the walk measured it;
- DRAW of `new`: 3·A, and 10·A when its width scales;
- PIECES (either layer): 3·A; SHRINK: 3·A, and 10·A more when its width scales;
- GLYPHS CELLS: Σ over its cells of (min(bw, Wa)·min(bh, Ha) + 16·Lg_c + 10·g_c + 64), with Lg_c the longest RLE length
  and g_c the largest w·h among the glyph records the cell's old code, new code and the alphabet's codes name in its font
  (codes 0 and 32 name none, §7.6; a cell that names none counts its box and 64);
- GLYPHS RAIN: A + cols·trail·(cw·ch + 64 + G), with G = 16·Lg + 10·cw·ch when the alphabet holds a code other than 32,
  else 0, and Lg the longest RLE length among the glyph records the alphabet's codes other than 32 name in its font
  (§7.6). **This bound ignores which codes the hash picks:** it counts every lit cell as drawing the longest of those
  glyphs (a rain glyph is clipped to its cell, so 10·cw·ch bounds its pixels);
- GLYPHS ROWS (a bit-12 build): §8.5's term;
- a glyph record's **RLE length** is its token bytes after `[w][h]`; a width **scales** when w0 or w1 is not 0 (DRAW:
  both are, §7.5; SHRINK: w0 = w1 = 0 is unscaled), whatever W comes to;
- a program with LAND adds its owned rect's area (the larger lens's): LAND's copy at step T.

**The cap is 8,000,000 u — the largest period (128 ticks, 125 ms) — and it bounds the sum over every instance that can
draw after the message or fire**: every slot of this lens in state drawing once the operation's closes are done (a
waiting PLAY-AFTER included; a done instance draws nothing, and one a RETARGET restarts is judged by that RETARGET), each
by the C its own walk kept, the opened or restarted instance by its new C — **except where waits join them**: an instance *waits on* another when it is a PLAY-AFTER whose `after` slot still
holds that other's recorded triple. Each instance counts **f(i) = max(C_i, Σ f(w) over the instances w that wait on
i)**, and the sum runs over the instances that wait on none. An instance and every instance waiting on it, directly or
through others, never draw in one present (§7.7's waiting test); instances waiting on one instance draw together once
it is done, so they add. (Should the records form a cycle — only a reused tag can, which the phone never sends, §7.11 —
it is cut before f is taken: for i = 0, 1, 2, 3 in order, if following *waits on* from slot i, with the cuts made so
far, comes back to i, slot i's own wait is dropped — i then waits on none. So only a cycle's lowest-numbered member
is cut, and the cycle with everything waiting on it counts as one group by f — the largest C of a plain ring. Its
members never draw until a close ends the cycle, so this sum costs no step time; ruled from both sides' answers,
2026-11-20.) Over the cap: 12, nothing opened or
changed (a refused RETARGET leaves the instance as it was). **Every term, each C and the sum are unsigned 64-bit** (no
legal input brings a C near 2^40); a walk may stop and refuse as soon as what it has added of that total passes the
cap — the same answer, since no term is negative. A 32-bit sum is wrong: legal inputs wrap it into an accept (`C3-contract-read.md` A'1, under the terms as they then
stood: 4,296,298,453 read as 1,331,157). Each instance keeps its C (8 B). **Version-1 programs are not refused by the budget** (C1's and C2's
rule stands), but a version-1 instance's C is computed at its walk and counts in the sum; one on C2's path costs more
than its terms (the phone arms EFFECTS before it plays, §7.11).

**The rates**, each an upper bound of the form the text requires above: 10 u = 0.156 µs a pixel written a pixel at a
time (M, the step fit's slope); 16 u = 0.25 µs a walked byte (M-derived: 0.80's strip, 3.8 KB longer, cost 3.8 ms more
over four walks a step); 26 u a byte of a record = its walk and at most one run's setup at a pixel's cost (I); 1 u a
pixel of a byte fill or copy, about eight times the measured copy's rate (I); 3 u a pixel of the byte-table pass (I);
1,024 u a track's setup — its clip, ease, levels and tables (I). Field 34 on the glasses checks them.

**The phone's fit of a fast-path step** (phone code, `ListStaging.fastStepMs`; none of it is firmware, and none of
its six figures is a rate of this budget — the rates above are upper bounds, not a step's time): for a list's bound
programs staged with EFFECTS in force, the phone takes a step's drawing time as **0.5 ms + 0.036 µs a pixel of the
tracks' areas + 0.156 µs a pixel written a pixel at a time + 0.20 µs a byte the step decodes + 33.1 µs a lit rain cell +
33.1 µs a drawn cell** (k + 1 strip rows a
row track, one band form a band track — on a window's list one strip row, its row form, a band track, whose area is
the band less its two rules; a pixel at a time is a draw whose width scales, Flip's turn — Depth, Slide, Fall, None
and Crush have none, C3 DM-1; rain cells Matrix's alone, C3 DM-2a; drawn cells Scramble's alone, its cells a step at the
worst cursor, C3 DM-2b), then the period P = ⌈⌈ms × 1.024⌉ × 1.10⌉ ticks inside 16..128 (the
phone's rule since the first trial at stage 4: the fitted step plus 10 %, as on C2's path, §6.9) and, for `Scroll
frames` Auto, ⌊length × 1.024 / P⌋ steps. The first two figures are modeled (I: calibrated on the table's one modeled
figure below, Main's pan at 352 ≈ 8 ms) and the fourth too; the third is C2's measured step slope; the sixth is
measured on his glasses (stage FIT: the text-rate probe of 2026-11-30, a glyph drawn and its box filled, 33.01 µs a
cell, rounded up to the tenth), and the fifth is that text cell applied to a rain cell (I: taken equal to it; a rain
cell's box is wider). With
them Main's Depth
comes to 6.9 / 8.8 / 10.8 / 12.7 ms a step at 288 / 352 / 416 / 480, P 16 and 19 steps at a 300-ms length at all four
(C2's fit: P 39–59, 7–5 steps); Slide and Fall the same, at 480 P 17 and 18 steps. **The glasses correct it:** the
114's field 9 (a step's measured time) raises the period for the staging in force, Auto's step count follows in idle,
and a period is never lowered under the staging's own. Below stage 5, and for a staging made before EFFECTS was in
force, C2's fit (§6.9) unchanged.

**The phone's fit of a transition's step** (phone code, `Transitions.timingFor`): Warp's and Flip's step is the one
his glasses measured at 352 (58.8 and 60.3 ms, APK 0.83, 2026-11-21, the larger half's), carried to the area at
0.5 ms + a rate per pixel (modeled at the other heights). For the four effects on the fit (Warp, Flip, Encode,
Matrix) the frames give only to a longer period, and where they give the period is max(fit, ⌊length × 1.024 /
frames⌋) ticks, at most 128 — **the length holds, frames give**: a transition plays its length less under a tick a
step (Warp and Flip 3 × 76 ticks at 352 and 2 × 115 at 480 at a 450-ms tier of 10 frames; a dense Encode page there
3 × 76). At the period's limit a half plays T × 128 ticks, short of its length (Warp and Flip at 300 ms at 416 and
480: one step a half, 250 ms; Encode on pages of about 1,000 cells or more at 300 ms, 1,350 at 600 and 800 ms,
1,550 at 450 ms). Where one step a half at the fit already passes the length, the period stays the fit. Both halves
and the end rule's backstop share one period.

**What the terms do not carry** (the first review pass of the built code, 2026-11-20): each term bounds its verb's
pixel and byte work at these rates; work per element that no term names is outside the budget. RAIN visits every
cell of its cols × R grid, lit or not and inside the track's area or not (a column outside the area is walked row by
row and skipped; at cells of a few pixels, or columns far wider than the area, that passes the area's term; the
designed cells of 12×20 over their own area do not); a fill, a cell box or a piece one pixel wide costs a row's setup
at every pixel (boxes and rain fills 1 px wide reach 4–5 times their term, layer-new pieces 1 px wide 3–4 times; the
designed boxes and pieces are wider); PIECES layer new sets up each piece (≤ 256 a track); SHRINK builds its drop marks; GLYPHS walks a (font,
code) pair once a walk only for a program's first four fonts (below). Layer old's destination row makes three row
passes (5 u a pixel at these rates against the term's 3) and a SHRINK with its width unscaled two (4 against 3):
both sit inside the copy rate's eightfold slack. This budget is the glasses' backstop against a step longer than
the largest period; the phone may refuse more than it does, from field 34 per verb, and never sends what it refuses.

**The worst legal step per verb** (one instance at the cap; ≤ 125 ms at the budget's rates; modeled):

| verb | the most one instance's step can hold |
|---|---|
| DRAW / REVEAL of records, width unscaled | ≈ 1.9 M output px at 4 u (about six full panels across tracks), less 26 u a byte of each source |
| two-axis DRAW of `new` | two full-panel tracks, the first over a level backdrop (3.38 M + 3.07 M) |
| PIECES | six full-panel layer-new tracks over level backdrops (1.23 M each) |
| SHRINK, both axes, whole panel | one (3.99 M; one in-place track) |
| CELLS | 512 cells of 240-px glyphs (RLE ≤ 150 B) in 300-px boxes: 2.64 M a track, three tracks; at the largest glyph (255 × 255, a byte a pixel) four cells |
| RAIN | ≈ 1,500 lit cells of 12 × 20 with 150-B glyphs (128 × 32 = 4,096 such cells: refused) |

**The designed programs** (I: Main's moving area per height as §6.9 has it, M at 352; Main's strip 21 KB, M-derived on
0.80; band forms 3 KB; the band 640 × 64; a window list's area (height − 32) × 640 at 2 KB a row; Encode's cells 160 /
200 / 240 / 280 of 12 × 20 with 150-B glyphs; Matrix 53 × 8 of those; `private/c3-design/work/py/budget_g.py`):

| program | 288 | 352 | 416 | 480 | headroom (worst) |
|---|---|---|---|---|---|
| Main's pan (version 1; counted in a sum) | 1.75 M | 1.94 M | 2.13 M | 2.32 M | 71 % |
| Main's pan, strip 30 KB | 2.21 M | 2.41 M | 2.60 M | 2.79 M | 65 % |
| Main's Crush (the strip windows counted whole) | 2.19 M | 2.46 M | 2.72 M | 2.99 M | 62 % |
| Main's Crush, strip 30 KB | 2.66 M | 2.92 M | 3.19 M | 3.46 M | 56 % |
| a window list's pan in Main's form (the strip walked whole; a window's list is never staged so), strip 40 KB | 3.94 M | 4.15 M | 4.35 M | 4.56 M | 43 % |
| a window list's pan, window form | 1.81 M | 2.22 M | 2.64 M | 3.05 M | 61 % |
| a window list's Crush in the window form (the picture form; none is made: a window's list plays Crush on text rows where DamageCaps bit 25 is reported, §8.9, and Slide for it elsewhere, §7.11) | 2.33 M | 2.82 M | 3.32 M | 3.81 M | 52 % |
| Warp out (SHRINK both axes) / in (DRAW `new`, two axes) | 2.40 / 2.03 M | 2.93 / 2.48 M | 3.46 / 2.93 M | 3.99 / 3.38 M | 50 % |
| Encode out (dim + cells) / in (cells over `new`) | 1.37 / 1.00 M | 1.70 / 1.25 M | 2.03 / 1.49 M | 2.35 / 1.74 M | 70 % |
| Encode out at 512 cells | 3.17 M | 3.29 M | 3.41 M | 3.54 M | 55 % |
| Matrix out / in (53 × 8) | 2.35 M | 2.39 M | 2.43 M | 2.47 M | 69 % |

Every designed program keeps at least 20 % of the cap at every height. A transition's two halves count as the larger
(the chain rule above); summed, Warp at 480 would be 7.37 M, 8 % short of the cap. A window list's pan in Main's form
(the strip walked whole) would keep 20 % up to a strip of ≈ 64 KB at 480; the window form, the one a window's list is
staged in, does not grow in cost with the list's length.

**What a step costs (modeled from the measured figures above):**

| piece | code | context | stack (display task) | a step |
|---|---|---|---|---|
| OWN, LAND, `new`, the job's rects, PLAY-AFTER | 3–5 KB | 64 B of rects, 4 × 6 B of PLAY-AFTER records, the owns marks | ≈ 64 B | the direct path's copy less the owned part; DRAW `new` at rest ≈ 0.6 ms (M for the copy) |
| PIECES, the byte table | 4–6 KB | the 256-B byte table (a lens) | ≈ 100 B | 0.6–2 ms whole panel |
| SHRINK, the two-axis DRAW, the window | 4–7 KB | the drawn width per track | a 320-B row buffer (shared with the fast path's scaled draw) and two 80-B bit marks | rows ≈ 0.6 ms; columns and two-axis 10–25 ms at full size |
| GLYPHS | 5–8 KB | — | ≈ 100 B | ≤ 15 ms for 200 cells at the budget's rates |
| the fast DRAW path | 3–5 KB | the path bit per instance; a kept start per DRAW or REVEAL segment of a record (8 B; at most 64 an instance, 2 KiB a lens for four slots) | ≈ 32 B and the row buffer when scaled | Main's pan at 352: ≈ 8 ms against 39.8 (0.79) and 43.6 (0.80) measured |
| LIST-RING, kind 3, field 18; the budget | ≈ 1 KB | a flag byte per list; each instance's C (8 B × 4) | — | the budget's terms at the walk and the sum over four slots: µs |

The engine's chain under the copy hook grows from 572 B to ≈ 1,000–1,200 B against `tools/verify.py` step 7's ≈ 1,512-B
bound (as built: 916 B, and the display task's worst path 1,916 of its 2,048 B, V by step 7 on the candidate; telemetry
41 reads it on the glasses, §7.9; the destroy site's root on the ui_task 5,524 of 49,152 B, the stock frames above
its event handler not read; the context as built is 14,716 B a lens); the appended block grows ≈ 24–36 KB (≈ 250 KB stays below `0x7F0000`); the context grows ≈ 2.5 KB a lens (arena 20:
69 KiB free with today's 6,684 B, M, `HANDOFF.md` §94). Field 34 per verb on the glasses decides the periods.

### 7.13 Vectors, and what only the glasses can show

**The model** keeps the framebuffer beside the panel as it has since C1 (§9 states its rules), now read by the in-place
verbs, and gains the job's owned rects. **The v5 set** (`"features"` a list with bit 11, `"panel": true`, `N`, `W`, `G`,
`K`; inputs from `make_vectors.py`, expectations from the C, the simulator equal): `v5-own` (a phone frame shown outside
the owned rect and held inside it; LAND; done-and-owning; CLOSE, a close pass, a keyframe, mode 11, a release point,
`stock`, a cache write (taking effect at the next present) each ending the mark; a new out half closing an earlier
owner and holding the area; meeting by the meeting box — a per-lens owner (xL ≠ xR) and a PLAY meeting only one
lens's owned rect, closed on both; a fire meeting one lens's only, 19 on both — two owners by their boxes; a fire refused 19 with fields 10–14; OWN at a SET, a fire and a
COMMIT 5; RETARGET 12; the END CRC; the hint with an owner open) · `v5-after` (t0 from a drawing out half; a done owner
recorded and emptied; a late out half (`W` 0 after t0: its own step T is due); `W` = t0 − now once the out half is done
and before t0; its step T and the in half's step 1 in separate
presents whatever the slots; a slot played over in between; a close of a waiting instance; an in-place in half (rain,
reveal 1) starting from the out half's last pose) · `v5-new` (DRAW and REVEAL
of `new`, the backdrop `new`, per lens, `new` outside OWN 5; the REVEAL exception — a REVEAL between WAITs over
backdrop none accepted, two REVEAL segments in one such track 2) · `v5-pieces-old` (uniform per-lens dx with the vacate
level; radial 4×3 and 8×6 tiles outward; random slices (gw 1); odd and even Δ; G with the vacate not dimmed; a fold and
its `"pair"`; a later track over a moving in-place track 12; a dim with cells over it; PIECES kind 0 in a bound program 5
at SET, fire and COMMIT) · `v5-pieces-new` (tiles with f0 4096 → f1 0, stagger 3 with its table at n − 3, stagger ≥ steps
12, stagger ≥ steps with its table outside the cache 5, reseed every step at the local step, transparency, per lens) · `v5-shrink` (rows, columns, both; every anchor pair;
to 0; the drop orders at n = 1, 5, 6, 12; a fold `"pair"`; SHRINK in a bound program 5) · `v5-draw2` (W on a record and
on `new`, each anchor, W with H, W = 1, w, 2w, 2048; `self` scaled 12; RETARGET's W clamp; a RETARGET whose restarted steps show rows the opening steps never showed (the
fast path's start recomputed: the twice-run compares); **the source window**: a
window by a kind-2 parameter, scaled and not, past the record 5, aux1 0 with aux0 ≠ 0 5, on `new` 5) · `v5-cells` (the
schedule at N = 0 and n = N + 1; the fill by phase; codes 0 and 32; fill none; a settled cell over backdrop `new`; the
index by a kind-3 parameter, past n 5; per lens; a cache write over a glyph record closing it; a cell whose old code is 32 in a font whose code-32 entry lies
outside the cache taken — code 32 is not walked) · `v5-rain` (reveal 0, 1,
2; reveal 1 outside OWN 5; trail 1; spread 0; flicker; rows only below R; a glyph clipped to its cell; moving offsets
in place 12; code 32 skipped; a fold `"pair"`) · `v5-ring` (wraps both ways at kinds 1 and 2; count 1 with a step →
edge, a tap on a one-item ring list not an edge; RING := bit 0; LIST-RING's modular shift; a plain LIST clearing RING;
EFFECTS cleared → 15; field 18; kind 3 at both ends, without EFFECTS 12, a hand disarm then a fire 15) · `v5-budget` (for
each verb's term a sum of exactly 8,000,000 accepted and one unit over refused 12; a second instance taking the sum one
unit over refused, a done one not counted, a waiting PLAY-AFTER and its out half counted as the larger; a RETARGET over
the cap refused 12 with the instance unchanged; A'1's cells, whose 32-bit sum wraps, refused; per-lens rects of
different sizes judged by the larger on both lenses; codes 0 and 32 not counted, in CELLS and in RAIN (a rain
alphabet `[32, 67]` whose code-32 glyph is the longest: the at/over pair exact without 32 answers taken/12, the pair
exact with 32 answers taken/taken); a source window's L; a version-1
instance counted and never refused) · `v5-order` (a refusal per reason
in §7.2's order; a version-2 record without EFFECTS 5; each unused field 5; a FILL level 16 12; an eased level past 15
12; a seed of 5,000 accepted; the header's reserved byte and u16 5; a version-2 PLAY with a `self` backdrop whose
capture range passes the cache 5 (v3-order's three capture steps pass `cap` in the tag's place and never reach that
rule; v1–v4 stay frozen); a pref 15 into a FILL's w1 — taken at a SET,
5 at a fire and a PLAY whose parameter is not 0, taken at a PLAY whose parameter is 0; EFFECTS cleared mid-motion: the open instance draws on to step T, the next version-2
PLAY refused 5). **The fast path's own proof:** the fork's runner runs every v3, v4 and v5 engine vector
twice — the fast path forced on, then off, by a host door over the walk's choice — and both must equal the filled expectation; and the host differential test
above. **Build-neutral:** every v1–v4 vector answers alike on a bit-11 build (27/3, 26/6 and 26/7 stay unknown subs; a
version-2 record and kind 3 are refused as before while EFFECTS is clear); Damage's tooling adds `0xdff` to every v3 and
v4 vector's `features` list (`make_vectors.py`), so the fork's runner runs them on the C3 build, and their expectations
must come back byte-identical. **No self-test form** for v5. **No vector carries a container rebuild** (§7.3). **The site's host pin:** the shim runs the
destroy path — `damage_container_destroy`, then a stand-in for the stock function that overwrites the old buffer A with
a marker before freeing it. **No owner open**, with EFFECTS set and with it clear: the stock call alone — no gate take,
no claim (the shim counts both). **An owner open**, with EFFECTS set and with it clear, once before a direct present and
once before a preserve-path step: the owner ends at the destroy (its close's 114, the stale mark), the pointer is
withdrawn before the free and no byte of the old block is read; and a gate take that a host door makes fail: the pending
job withdrawn (it copies nothing), the owner ended, the stock call made; and the gate had with a job pending: withdrawn
as well, and with nothing pending nothing changed. Each watched to fail one variant at a time. **The fold
invariant** (both harnesses' own tests and the `"pair"` vectors): for every in-place program of the fuzz — generated to
keep §7.2's fold condition — two wake schedules that draw different steps between the same two steps end with the same
`P`. The differential fuzz gains `--c3`.

**What only the glasses can show:** each effect's look at his settings; field 34 per verb against P, and the fast path's
step on Main against today's 39.8–43.6 ms; LEFT's in-place out half beside RIGHT's (the 240 fps video); the out pose held
exactly one period under PLAY-AFTER; the fold rate with the late-step rule (field 33); Encode's legibility.

### 7.14 The failure envelope (`FORK.md` §3.8)

| new state, wait or guard | (a) cleared at | (b) a write that never lands | (c) keyed on | (d) other tasks, the other lens | (e) one read | (f) siblings checked |
|---|---|---|---|---|---|---|
| the owns mark, the owned rect (per lens) and the meeting box (both lenses) | LAND, every close or emptying, PLAY-AFTER's deferred empty, a keyframe, mode 11, release points (the settlement), the stock path, a container rebuild, a restart | a lost in-half PLAY: the out pose holds until the phone's CLOSE (its rule after every in half), a keyframe or a session; with no phone the lease lapses within 87.9 s and the stock path ends it | slot + tag + ordinal; the rect by the tracks' rects per lens; the box by both lenses' | written on the ui_task under the word; read by the worker first without the word (exact for "none owns": only that task makes an owner), then under it when one owns | once per job | the hint's publication; the three present paths; close-on-meet and the close passes (by the meeting box); the fire's close set (19, by the box) |
| the job's owned rects | consumed with the job | a claim that fails (made only while a slot owns): no rect, a whole copy, counted (33) | the job | written by the worker under the gate and the word, read once by the copy hook; a release point between them skips the copy in a rect once, then its stale mark and the stock repaint follow | once | the mode-24 hint, the direct-shadow pointer |
| LAND's copy | — | a folded step T stays due (C1) and lands at the next drawing present | the instance | display task under the word | once | A.12's stale mark |
| the destroy site `damage_container_destroy` (`0x00493DAC`) and the published shadow pointer | no state of its own: the pointer is withdrawn at each armed destroy and published again by the next `present_shadow` | the site always runs before the stock free (the redirect calls the stock function last); its gate take waits as the image worker's does (up to 1,000 ticks, `0x0047383C`) and reads the result — had or not: a pending job is withdrawn (it never copies the old block), owners still end and the stock destroy still runs; a close's 114 that does not fit its buffer sets sticky bit 5 as any close's | an owning instance open (the owns marks read once at entry; none open: straight to the stock function) — not EFFECTS | the ui_task, holding the gate when had (no copy is under way while the ui_task runs: the hook does not wait between its reads of the shadow; a pending job is withdrawn either way) and the engine word; each lens ends its own owners — a stock-started destroy on one lens alone leaves the other's, which RIGHT's close bodies or the keyframe after the page's restart reach (§5.6's divergence path) | the owns marks once without the word, then once under it | the image worker's gate take (the same take); the stock path's ending of owners (§5.3); release points (the settlement); a close's body and stale mark (§7.3) |
| PLAY-AFTER's t0 and recorded triple | the first drawn step, a close, release points | lost: the out half holds until the phone's CLOSE; the phone's divergence path | (slot, tag, ordinal) | the thread reads t0 and the `after` slot's state without the word (a torn read costs a wake); the hook decides on the states as the present began | once per plan; once per present | the plan's k, the hook's k, PLAY's close pass, the stock path |
| the in-place base (b = d, OWN only) | with the instance | — | d | display task under the word; each lens moves its own picture | once per present | the overlay (carried along when shown); later tracks (§7.2's fold rule) |
| G(b → k) | built per present | — | (b, k) and the levels | — | once | DRAW's ramp |
| GLYPHS: the schedule (stateless), the read range | with the instance | a write over a named record closes it | the read range | written by the ui_task under the word, read by the hook under it | once per step; each (font, code) walked once a walk for the first four fonts (§7.6) | mode 18's glyph check (reused); the atlas planner (phone) |
| the seed and the tag | — | — | h0 after substitution, the tag | LEFT's S ahead after a dropped answer draws other noise on LEFT on every later fire until a release point or a restart (a SETTLE ends only the picture then on the lens) | once | the fire's S |
| the instance's path bit; the kept start per record segment and the kept record geometry | with the instance; the start and geometry recomputed at RETARGET (the path kept) | — (the walk that keeps them is the opening message's or the RETARGET's) | the instance; its record bytes are closed on meet | written on the ui_task under the word, read by the hook under it; a FLAGS_SET never touches them | once per present | every renderer of a record; an instance opened with EFFECTS clear runs C2's path to its end |
| the byte table | built per track and step | — | the track's level ramp or G | display task only, under the word | once per track and step | the 16-entry LUT and G |
| the step budget and each instance's C | C with the instance (written at its walk, replaced at a RETARGET) | — (a refusal changes nothing) | the program, its parameters and its records as walked; both lenses' rects; the slots drawing after the closes and the recorded triples | ui_task under the word | once per walk; each slot's C read once per sum | the values checks before it; PLAY-AFTER's waiting test (the chain rule reads the same triple) |
| the RING flag, the modular cursor, kind 3 | a plain LIST, release points (the empty table), a restart | a lost LIST-RING: the lens keeps the list it held (on a plain one a wrap notch is the edge); the LIST-RING riding before the next answer heals it, the cursor kept (§7.11) | list + mark | ui_task only | once per fire | LIST's shift, COMMIT/DISCARD/SETTLE's cursors, the fire's edge test |
| refusal 19 | — | the notch goes the stock path | the close set's owns marks | ui_task under the word | once | refusal 17's place |
| EFFECTS | every release point; refused without the lease | not armed: the reply shows it; the phone plays version 1 | — | the settings task writes, unordered with the image lane (§5.7's class) | once per message or fire, at its first use | DRAW2, ENGINE, BIND |
| the late-step wait | — (decided per wake; nothing kept across wakes) | a present that drew nothing (the word lost, the panel off, the stock path, the hook not yet run): one period, as §5.2 | EFFECTS; each due slot's d in the plans before and after the put; k = d + 1 | the thread alone decides; d and the state words read without the word (a torn read costs one wrong wait, never 0); EFFECTS read once per wake | each plan reads each slot once | the failed try's wait and the outstanding rule (unchanged); C2's wait with EFFECTS clear |

### 7.15 Not in this contract

A capture of the panel at any size (the out half stays in place) · a build without the destroy site (§7.3): its preserve
path could never read the shadow, so arriving halves would be drawn only on the phone's frames, as cuts — not built · **in-place verbs in a bound program** (a bound
in-place pan would start from what the panel holds and end short after a notch that closes a motion mid-way, B1 of the
contract read; bound programs stay absolute, the scroll's speed comes from the fast DRAW path) · two in-place tracks in
one program · a crossfade, a dissolve, a zoom into the old picture, any upward re-sampling of it · per-step randomness
of the old picture · rotation of pieces; more than 256 pieces · RETARGET of OWN, in-place, PIECES or GLYPHS instances ·
text layout on the glasses (cells come from the phone) · an immediate two-axis or windowed draw mode · a row index in the
record format (the fast path keeps its start in the instance) · a budget refusal of version-1 programs (they count in the sum, never refused) · a close of open instances when EFFECTS
is cleared (a disarm closes nothing, as ENGINE's and BIND's) · a Select out half
started by the tap on the glasses (§6.12) · popover-tier verbs · a gate take around the engine word's holders · a change
to stock's scroll adapter (a notch inside the rubber band has no scroll message, V `0x0049628E`–`0x004962D8`; the phone
counts it, G3) · the failed try's wait (unchanged).

## 8. C4: text rows and Global Pulse (contract 2026-11-30, flashed on both lenses 2026-12-20), and the drafts

C4 is the fork's build after C3 (Adam's go, 2026-11-30, `private/build087/decisions.md` D7; the plan
`private/build087/C4-spec.md`, the text-row design `private/c3-design/TX-spec.md`). Its contract is §8.3–§8.12: **ROWS**
(GLYPHS kind 2: lists drawn as text rows by the glasses, with Scramble's two roles), **the tighter glyph walk** (the
same pixels, fewer operations) and **Global Pulse** (mode 26 sub 9: the panel's brightness swelled or dipped on the
beat, by the stock's own brightness call). §8.1 and §8.2 are drafts and are not in C4.

Two additions for the next image are written here beside what they extend: **`scale`**, a ROWS option that draws one row
squeezed in height (§8.5; DamageCaps bit 25; **modeled on the phone**, its vectors filled by the fork's build; not on the
glasses), through which Crush plays on text rows (§8.9), and **BEATS**, a Pulse schedule with a time and a depth for
each beat (§8.6; bit 26; **modeled on the phone**, its vectors filled by the fork's build; not on the glasses, and nothing
the phone sends is one yet). §8.7–§8.12 hold their lines.

### 8.1 v2 firmware-owned chrome — *drafted, not in C4*

**Not in C4** (Adam, 2026-11-30, D7: no firmware clock and no other firmware chrome in this build; decided with the
offline home). No capability bit, flag, telemetry field, ladder stage or item type is given to it; §8.12 lists what
stays free. The measurement `REPLAN.md` R7 asked for is `C4-spec.md` §2.3 (60 fewer flushes an hour on the silent
page, nothing measurable elsewhere), and its clock design (a VALUE item, a CHROME sub, the blank-under rule) is kept
there, not here.

Rects the phone declares firmware-owned (the status bar's clock, battery and link cells; the
silent-mode clock): the glasses draw them after the frame copy from cached fonts at the Global depth
the phone sets; they are outside the shadow and the phone never paints them. RTC and fuel-gauge
sources are stock functions (`FORK.md` R0.5). The track timer needs no cell: the phone repaints its
digits once a second (`MUSIC.md` §14.2 A). Global `Pulse`, drafted here before, is §8.6.

### 8.2 v2 offline home (Phase 7; step G, decided again, `REPLAN.md` §4) — *draft*

Placeholder: display ownership outside the EvenHub page, local input, the persisted flag, saved
content, the stock override gesture, stock fallback on any failure. Written after the Phase 7 research.

### 8.3 What C4 carries, and the facts it stands on

| piece | what it is | gate | where |
|---|---|---|---|
| ROWS | GLYPHS (verb 6) kind 2: m consecutive records of a row table drawn at a pitch, culled by band, through a two-stage LUT; roles 1 and 2 play Scramble on them | DamageCaps bit 12; flag bit 6 EFFECTS (version 2), as every C3 verb | §8.4, §8.5 |
| the tighter walk | `damage_glyph_draw` counts rows and columns and passes the rows above the clip by count | none: the same pixels | §8.8 |
| PULSE | mode 26 sub 9: a beat schedule each lens plays on its engine thread through the stock brightness post | DamageCaps bit 13; flag bit 3 ENGINE (mode 26) and flag bit 7 PULSE | §8.6 |

**The facts** (read 2026-11-30 for this contract; the `CLAIMS.md` rows "C4"):
| fact | grade | where |
|---|---|---|
| The phone's brightness write lands in the stock settings handler `0x0046C1C8`, which clamps the level to 2..100, rounds it to even and stores it at `0x20072DA8 + 1` (`strb r4,[r5,#1]` at `0x0046C208`; literal `0x0046C6A8`; the floor 2 at `0x0046C1D4`–`0x0046C1D8`), then calls `0x0046C18C` (at `0x0046C20A`) | V (instructions) | `research/fwread.py dis` |
| `0x0046C18C` posts that byte: when `0x00443484` returns 1 (the byte at `0x20074F2C`, the literal at `0x004437D0`, reads 1) it loads the display API table (`0x0047394C` returns `0x00776A3C`) and calls entry `+0x14` with r0 = the byte (`ldrb r0,[r0,#1]`, `blx` at `0x0046C1B6`); otherwise, when `0x0045A568` returns 1, it calls `0x00466890` instead. The ui_task (`FUN_004437E0`) zeroes that byte and the next at its start (`bl 0x0043C0E4`, `__aeabi_memset` with 2 and 0, at `0x0044383E`; literal `0x004442C4`): the stock display thread's state — 0 closed, 1 an app started, 2 closing (§8.6's gate) | V (instructions) | `dis 0x0046C18C`, `dis 0x00443484`; `private/build087/GATE-read.md` Q1 |
| Entry `+0x14` is `0x00473FF6` (table word `0x00776A50` = `0x00473FF7`): it posts a type-4 message carrying the level (u32 at +0x1C) to the display task's queue (96 × 36 B) with the stock's own 1,000-tick put (`0x0047400E`), and returns nothing the caller uses | V (instructions) | `dis`, `word` |
| The display task's type 4 runs `FUN_0046C410` (clamps 2..100; lum and current from the level), then the panel's operation `+0x18`; on his JBD4010 (`0x0070B024`) that is `0x00592E9C`: seven panel commands, then `0x004910F4(1)` → `0x004807A0(1000)` (the call at `0x00592F92`) | V (instructions); the formula from the decompile | `C4-spec.md` §2.2, rechecked |
| `0x004807A0` is a busy wait: it turns its argument (µs) into a count of core cycles (the clock setting read from `0x40021000` bits 3–4; VFP arithmetic), takes off its own overhead (24 or 15) and calls the routine at `0x00000040` (outside the image, not read) with the count; it makes no RTOS call, so **each Pulse write holds the display task ≥ 1,000 µs** after its seven panel commands | V (its instructions); that `0x00000040` spins, I | `dis 0x004807A0 0x00480800` (the VFP lines decode as unknown; `fn` read with them) |
| No direct call on that path, at any level read, is the KV store (`FUN_005411F2`) or FlashDB: a Pulse write stores nothing; the panel command writer `0x005926EE` and the logger were not followed into | I (the calls read level by level) | `C4-spec.md` §2.2 |
| Mode-26 subs in use: 0–5 and 8 (V-src `damage_motion.c` 142–148). Subs 6 and 7 are refused by C3 (12 from the sub check, `damage_motion.c` 1551; 1 from the length check first) and **committed vectors pin those answers** (`v4-fail` step 26 `1a0600` → 12; `v3-rulings` step 3 `1a07010203` → 1). No committed vector sends sub 9. So **PULSE is sub 9** | V-src, V (the vector files) | — |
| Flag bits in use: 0–6 and 15 PROBE (V-src `damage_ext.c` 171–181); capability bits 0–8, 10, 11, bit 9 out (153–170); telemetry fields 16..41 the tag-2 range (`cfw_context.h` 229–231); reasons 1–19 (59–81) | V-src | — |
| M0, his glasses at 352, 2026-11-30: one-track intercept 646 µs; a kind-0 cell 27.19 µs inside the area, 19.23 µs wholly above it (walked, no write), 2.81 µs below it; a box fill 5.8 µs (2,255 µs over 389 boxes); text against the same ink as one image record 1.144 | M (glass) | `private/build087/M0-result.md` |

### 8.4 ROWS: the segment, the row table, the row record

**The segment** (verb 6, kind 2, on a bit-12 build; on a build without bit 12 kind 2 is 5, as on C3). §7.2's table row
for GLYPHS gains: **kind 2 uses** kind, src (the row table), xL/xR, y, dxL/dxR, dy (offsets, §7.6's X(t), Y(t)), lvl0,
lvl1, h0 (the seed, §7.2), **h1** (bits 0–7 N, the noise steps; bits 8–15 zero, 5; with role 0 the whole h1 is 0, 5),
**aux0** (the first row, read as s16, after substitution) and **aux1** (bits 0–5 **m**, the rows drawn, 1..32, else 5;
bits 8–9 the **role**: 0 plain, 1 out, 2 in, 3 → 5; bits 6–7 and 10–15 zero, 5); w0, w1 and every other field 0 (5);
opt bit 7 (mix the tag) and bit 3 (**`box`**, §8.5) only — bit 3 is reserved for `box`, which F2 builds: a ROWS build
without it refuses bit 3 with 5, as every other opt bit (opt bit 0, **`scale`**, takes w0, w1 and anchor as its fields
on a build with bit 25: §8.5; modeled on the phone). With role 1 or 2, n − N ≥ 1 with n the segment's steps
after substitution (12, as kind 0).
These are decided on the segment after substitution, as §7.2's rules: a SET decides them with every parameter 0 and
walks no named record — so a segment whose aux1 comes from a parameter (pref 17) has m = 0 at a SET: 5 there.

**The row table** at src (off4): `n u16 (1..1024) · pitch s16 · alphabet off4 u16 (0xFFFF none) · flags u8 (bit 0 RING;
bits 1–7 zero) · 0 u8 · off4[n] u16`, padded to 4 B (the padding is not read and not in the read range). n out of range,
a reserved bit or byte not 0, or the header and its n entries not inside the cache: 5. Only the entries of the rows
the segment names are followed, and only their records are checked (outside the cache or malformed: 5). The alphabet
is read and checked only with role 1 or 2 and N ≥ 1 (with role 0 its off4 is not read): then it must be named
(0xFFFF: 5) and is §7.6's form (`n u8 (1..224) · codes`, each 32..255).

**The rows a segment names.** For i = 0..m − 1, r_i = aux0 + i (s32). On a RING table row i is **q_i = r_i mod n**
(Euclidean, never negative); on a plain table q_i = r_i when 0 ≤ r_i < n, and otherwise row i names nothing — it is
not walked, not drawn, not in the read range and adds nothing to the budget. Row i's origin on this lens is
(X(t), Y(t) + i·pitch) (32-bit products, §7.2).

**The row record** at off4[q]: `len u16 · top s8 · h u8`, then items, in order, filling exactly len bytes (len ≥ 4;
an item cut by len, or bytes left over: 5). The **band** of row i is [Y(t) + i·pitch + top, … + h). Items (type byte
first; types other than 1..3: 5):
| item | bytes | form | rules (5 unless marked) |
|---|---|---|---|
| **RUN** | 10 + 2n | `1 · opt u8 · font off4 u16 · x s16 · y s16 · n u8 · 0 u8 · n × { code u8 · adv s8 }` | n 1..255; the reserved byte 0; opt bits 0–3 the level L, bits 4–7 zero; each code 0 or 32..255; the font a 224-entry v2 table (§7.6). Glyph k sits at the pen p_k: p_0 = x, p_(k+1) = p_k + adv_k; its glyph's corner is (origin x + p_k, origin y + y) |
| **PIECE** | 8 | `2 · opt u8 · rec off4 u16 · x s16 · y s16` | opt as RUN's; rec a v2 image record (`w u16 · h u16 · RLE`, §4's form, every token decoding inside the cache, as `damage_image2_at`, V-src `damage_draw.c` 120–147), drawn unscaled with its corner at (origin x + x, origin y + y) by the glyph writer (§8.8's walk, `damage_glyph_draw`) reading w and h as u16 |
| **FILL** | 10 | `3 · opt u8 · x s16 · y s16 · w u16 · h u8 · 0 u8` | opt bits 0–3 L, every other bit zero; w ≥ 1, h ≥ 1; the reserved byte 0. The rect [origin x + x, + w) × [origin y + y, + h) |

Every item is an even number of bytes, so every u16 and s16 field of a record sits at an even offset from the
record's start. **The ink stays in the band** (5, at the walk): for each item, [y, y + ih) lies inside [top, top + h),
where ih is a RUN's glyph heights (every glyph record its codes name, and with role 1 or 2 and N ≥ 1 every glyph record
the alphabet's codes name in the RUN's font), a PIECE's record height, a FILL's h. A RUN whose codes are all 0 or 32
names no glyph record: its font is not read, the alphabet is not walked in it, and its y is not bound by the band.
Nothing binds an item horizontally: everything is clipped to the track's area. Codes 0 and 32 are §7.6's: they draw
nothing, name no glyph record, add nothing to the read range or the budget — and in ROWS they draw nothing in every
role (no noise).

### 8.5 Drawing a row; the walk, the read range, the budget

**Each step**, on this lens, rows i = 0..m − 1 in order; **the cull:** a row whose band does not meet the track's
area rows [area top, area top + Ha) is skipped before any other work (no state; one compare a row a step). Otherwise
its items are drawn in record order and a RUN's glyphs in pen order, each clipped to the track's area; a later item
draws over an earlier one (a kerned neighbour, as the paint). **The two-stage LUT** of an item with level L, at the
step's eased lvl(t) (lvl0 → lvl1, §7.6): for a source level s ≠ 0, **lut[s] = ⌊⌊s·L / 15⌋·lvl(t) / 15⌋**; **a source 0
is never drawn**. A RUN's glyphs and a PIECE's pixels go through it; a FILL writes ⌊L·lvl(t) / 15⌋ over its rect. At
lvl(t) = 15 a row's pixels are those of the same row painted into a picture (`CachedText.blitImage` writes ⌊s·L / 15⌋
for every s ≠ 0; no surface paints inverse text or icons) and DRAWn at level 15; at any lvl(t) they
are that picture DRAWn at lvl(t) (DRAW writes ⌊p·v / 15⌋) — over a level-0 backdrop, which every list track has or lies
inside (§8.9). The vector `v6-rows-pic` holds it (§8.10): its picture and its rows answer alike at every step, in the
fork's C and in the model (M, on the PC; not read on the glasses).

**The roles** (Scramble). Role 0 draws every code. With role 1 or 2 each glyph has a **place** (i, j): i the row's
index in the segment (r_i − aux0, 0..m − 1: the band's index within the segment, never the table index q_i, so another
first row or a RING wrap does not move it) and j its ordinal in row i's record (the codes of the record's RUNs in record
order from 0, codes 0 and 32 included). Its key is **κ = (i << 16) | j** (u32), and its schedule is §7.6's cell's with κ
for c: **s = 1 + (H2(seed, κ) mod (n − N))**, the noise at local step t **alphabet[H3(seed, κ, t) mod n_alpha]** (§7.6's
H2, H3; n the segment's steps, N its h1 bits 0–7, the seed h0 mixed with the tag under opt bit 7 as kind 0's), and one
time between kind 0's two, **h = s + ⌈N / 2⌉** (⌈N / 2⌉ = (N + 1) >> 1; h = s when N is 0). At local step t the glyph
draws, at its own pen, in its RUN's font and through its RUN's LUT:

| step | role 1 (**out**, the leaving row) | role 2 (**in**, the arriving row) |
|---|---|---|
| t < s | its code | nothing |
| s ≤ t < h | the noise | nothing |
| h ≤ t < s + N | nothing | the noise |
| t ≥ s + N | nothing | its code |

**One place, one schedule.** The two roles are the two halves of one kind-0 cell (§7.6): role 1 the old code and the
first ⌈N / 2⌉ noise steps, role 2 the last ⌊N / 2⌋ noise steps and the new code. So where a role-1 and a role-2 segment
have equal seeds (h0, and opt bit 7 alike: the tag is the instance's), n and N, and the same local step — the phone's
leaving and arriving tracks over one area (§8.9) — a place (i, j) at which both rows have a glyph (a code other than 0
and 32 in each) has exactly one glyph drawn by the two at every step: old → noise → new, as a kind-0 cell, never both
and never neither (a noise code 32 is that step's glyph and draws nothing, as kind 0's). The noise is drawn at the old
glyph's pen up to h and at the new glyph's from h (each role reads only its own record); with N = 1 it is all role 1's,
and role 2's walk still walks the alphabet in its fonts (§8.4; an upper bound). **A glyph with no partner** — the other
row is shorter, has code 0 or 32 at that place, names nothing (a plain table's row past an end) or is not there — runs
its own role's half alone: an old glyph goes old → noise (⌈N / 2⌉ steps) → nothing, a new one nothing → noise
(⌊N / 2⌋ steps) → new. **A role-1 segment with no role-2 segment over its area** is drawn by the same table: every
glyph has no partner, and what the leaving row leaves shows what lies under its track (the track's backdrop, or an
earlier track's pixels under a none backdrop); **a role-2 segment with no role-1 segment** likewise, its row arriving
over what lies under it. Neither role reads the other segment or keeps anything between steps: the two halves meet
only through equal keys and parameters, which the phone gives them (§8.9); with other parameters each segment is still
drawn by this table, and its places are simply not one schedule with the other's. Codes 0 and 32 draw nothing in
either role (§8.4). PIECEs and FILLs: role 1 draws none of them; role 2 draws them at every step. **No box is filled
unless the segment sets `box`** (below; kind 0's cells fill one so that a noise glyph wider than the code is cleared at
the next step, which a ROWS track's level backdrop does for the whole area every step, §8.9).

**Against today's Main:** this is kind 0's rule (V-src `damage_effects.c` 655–656: s_c = 1 + H2(seed, c) mod (n − N),
then the same three phases) with the cell's list index c replaced by κ and the cell's two codes drawn by two segments;
Main's seed (`SCRAMBLE_SEED`, no tag; each pair of tracks adds its index, §8.9), n and N (max(1, ⌊T / 3⌋),
`ScrollEffects.kt` 591) carry over, so each place's step is drawn from the same uniform 1..n − N with the same N noise
steps. **It is not the same step at a place:** today c is a cell's place in the list the cursor's chunk names (the
chunk's new-role cells first, then its old-role ones, `ScrollEffects.kt` 704–708), so a glyph's step changes with the
chunk and with the glyph counts of the rows before it, and no key of (band, ordinal) reproduces it. Today a place's
old letter and the mask over its new letter are two cells of that list with two schedules (707–708), so a place can
show the mask's empty box between the old letter's last noise step and the mask's first; a ROWS place runs one
schedule. With Main's seed, which has no tag, a place's steps are the same at every notch; opt bit 7 varies them with
the fire's tag (the phone's choice). **Without `box` an out-row glyph no longer hides the arriving row under it:**
today an old letter's level-0 box hides the arriving row's noise and letters under it until it settles
(`ScrollEffects.kt` 704–708, 800–803; `damage_effects.c` 657); `box` gives that look back for the arriving glyphs of
other places (at its own place the arriving glyph draws nothing while the old one draws). (Kind 1, RAIN, is Matrix's
and keys a column's head by its column, 670–671: unchanged.)

**`box`** (segment opt bit 3; F2). **Why bit 3 is free:** no verb allows it, in either version — §7.2's table (DRAW 4–5,
REVEAL 0–2, PIECES 4, 6, 7, SHRINK none, GLYPHS 7) and version 1's masks (DRAW 0x30, REVEAL 0x07; WAIT and FILL 0) —
V-src `damage_motion.c` 178–179, 533, 539–542, 670–672; so it has one meaning wherever it is read. **Where it has
meaning:** ROWS with role 1. With role 0 or 2 it is 5, decided with the role after substitution (§8.4); on kinds 0
and 1 it stays 5 (533); a build without `box` refuses it 5 (§8.4); on a build without bit 12 kind 2 is 5 already.
**Which glyphs:** with role 1 and `box`, each glyph whose code is not 0 or 32 gets a box at the steps role 1 draws at
its place — t < h: its code, then its half of the noise — by phase, not by the code shown (a noise code 32 keeps its
box), as kind 0's fill (§7.6); from h on it has none, so a place's box is never filled while its own arriving glyph
draws. Codes 0 and 32 get none (in Main a space is never a cell, `CellLists.kt` 115), nor do PIECEs and FILLs
(role 1 draws none), nor a culled row. **The box** of glyph k of a RUN in row i is [X(t) + p_k, X(t) + p_k + adv_k)
× [Y(t) + i·pitch + top, Y(t) + i·pitch + top + h) — the glyph's pen over its advance (§8.4: p_0 is the RUN's x), by
the row's band (the band the cull and the ink rule use); a glyph with adv_k ≤ 0 has no box. It is filled with
**level 0**, written as 0 at every lvl(t) (not through the LUT), clipped to the track's area. **The order:** a glyph's
box is filled immediately before that glyph (or its noise) is drawn — box, then glyph, glyph by glyph in record and pen
order, rows in order — as kind 0 fills a cell's box and then draws its glyph (V-src `damage_effects.c` 655–662). So a
later glyph's box covers what an earlier glyph of the segment drew where they meet (a kerned pair's overlap, a glyph
or a noise glyph wider than its advance, a band that meets the next row's), as a later kind-0 cell's box does today.
**What it is for:** the arriving rows' track (role 2) is drawn first and the leaving rows' track (role 1, `box`) after
it over the same place (the phone's order, §8.9), so an old letter, and its noise up to h, hides under its advance what
the arriving row draws there for other places — the neighbouring places' glyphs, which overlap where the two rows' pens
differ — today's order (`ScrollEffects.kt` 800–803: the masks first, then the old letters over their
boxes). The box adds no state: it is a function of the role, the bit, the schedule (seed, κ, t) and the record. **Two
differences from today's Main:** Main's box is max(w, the widest noise glyph) wide and max(lineH, the tallest noise
glyph) high from the glyph's run y (`ScrollEffects.kt` 687–692); ROWS' is the advance by the band (D13). And Main's
arriving letters sit under the same boxes (its masks: old and new code 32, fill 0, `ScrollEffects.kt` 691–692, 707),
which role 2 does not draw.

**`scale`** (segment opt bit 0; DamageCaps bit 25; modeled on the phone, its vectors filled by the fork's build; not on the
glasses). The segment's one row is drawn squeezed in height. The scale is vertical only and never above 1; the row's
columns, pens and levels do not change. The row table and the row record do not change either.
- **Where it may stand:** on a build with bits 12 and 25, a ROWS segment (kind 2) with role 0 and m = 1, in
  any program ROWS may stand in. Of the other opt
  bits only bit 7 may be set beside it, and it changes nothing (role 0 reads no seed).
- **Its fields:** **w0** (u16) the row's height in panel rows at local step 0; **w1** (u16) its height at the segment's
  last step n; **anchor** bits 0–1 the edge that stays (0 top, 1 centre, 2 bottom, as §6.6). Every other field is
  §8.4's for role 0 (h1 is 0).
- **What a lens draws at local step t** (0..n). P is the row table's pitch. The row's **box** is the P panel rows
  [Y(t), Y(t) + P): box row r is panel row Y(t) + r. With E the segment's ease, the drawn height is
  **H(t) = w0 + (((w1 − w0)·E[t] + 2048) >> 12)** (§5.4's eased value; the product fits s32). The drawn rows are
  [Y_H, Y_H + H), where **Y_H = Y(t)** (top), **Y(t) + ((P − H) >> 1)** (centre) or **Y(t) + P − H** (bottom). **Drawn
  row o (0 ≤ o < H), at panel row Y_H + o, shows box row ρ(o) = ⌊(2o + 1)·P / (2H)⌋** (§6.6's map; it fits u32). So the
  row's items are drawn in record order and by the rules above, and a pixel an item has on box row ρ(o) is written at
  panel row Y_H + o instead, in its own column, clipped to the track's area: a RUN's glyphs and a PIECE's pixels through
  the two-stage LUT (a source 0 never drawn), a FILL's as ⌊L·lvl(t) / 15⌋, written at 0 too. A box row that no o names
  is not drawn at that step, and ink outside the box (above its row 0 or below its row P − 1) is never drawn. **With H
  = 0 the step draws nothing.** With H = P the pixels are those of the same segment without opt bit 0, for a row whose
  ink lies in its box.
- **The cull** compares [Y_H, Y_H + H), in place of the band, with the area's rows, before any other work.
- **No state:** every step is a function of the record, the table, the segment's fields and t; a folded or a repeated
  step draws what that t draws.
- **The refusals, in this order,** at their places in §14.8's order; the fields are decided after substitution (§8.4).
  **At the walk, each 5:** (1) opt bit 0 on a build without bit 25, or on kinds 0 and 1; (2) opt bit 0 beside any of opt
  bits 2, 3, 4, 5 and 6; (3) a role other than 0; (4) m other than 1; (5) anchor bits 0–1 = 3, or any of anchor bits 2–7
  set; (6) w0 = w1 = 0; then §8.4's other fields, and the walk of the table and the record as below, unchanged (the ink
  rule binds the band, not the box). **Then the areas (2) and the none-backdrop rule (2). Then, among the values, 12:**
  P < 1, or H(t) outside 0..P at any t of 0..n (an ease table that leaves 0..4096 included); both are decided from the
  table's header, whether or not the segment's row names a record. **Then the step budget (12).** A SET decides (1)–(6)
  with every parameter 0, so a segment that takes both w0 and w1 from parameters is 5 there, and it decides no value. A
  RETARGET of a ROWS instance stays 12.
- **Without opt bit 0** nothing changes: w0, w1 and anchor are 0 (5) but where an option of §14 uses w0 and w1, and
  every segment is walked, priced and drawn as before, byte for byte.
- *(Informative.)* The map is exact; how the C steps it is its own. Its row writer takes the map as a parameter, so that
  Drum's (§14.7) comes on the same writer.

**The walk** (5), at a PLAY, a PLAY-AFTER, a fire and a COMMIT that names a ROWS segment (a RETARGET of an instance
with a GLYPHS track is 12, as on C3: V-src `damage_motion.c` 1449, 1559): the row table (its header and n entries
inside the cache; the entries of the rows named followed, §8.4),
every record the segment names (whole: every item and its fields), every font a RUN reads a glyph entry from (counted
whole, 448 B; a font named only through codes 0 and 32 is not read), every glyph record a RUN's codes name and, with
role 1 or 2 and N ≥ 1, every glyph record the alphabet's codes name in each RUN's font, every PIECE's record (every
token), and the band rule above. Each (font, code) pair is walked once a walk for a program's first four fonts, as
§7.6 (the five slots `eng_glyph`, `cfw_context.h` 109, 513). What the walk finds is kept as kind 0's is: a step reads
a table entry and a record header once a row, never walks them again, and **a write that meets the read range closes
the instance first** (§5.6).

**The read range** (one interval, §5.6): the program, the row table (8 + 2n B), every record the segment names, the
alphabet when role ≠ 0 and N ≥ 1 (its n + 1 bytes), every font read, every glyph record and PIECE record named. On a
RING list fired with a kind-3 parameter the records named are this fire's (the walk at each fire computes them).

**The budget term** (§7.12's sum and cap, 12): **GLYPHS ROWS** costs Σ over the rows the segment names (counted at
every row it names, the cull not counted) of 64 + Σ over its items of —
- RUN: 64 + Σ over its codes other than 0 and 32 of (16·Lg + 10·g + 64), Lg the longest RLE length and g the largest
  w·h among the glyph records the code names in the RUN's font and, with role 1 or 2 and N ≥ 1, the alphabet's codes
  name in that font;
- PIECE: 16·L + 10·w·h + 64, L its record's RLE length and w·h its size (the glyph writer's rate: it draws a PIECE,
  §8.4);
- FILL: min(w, Wa)·min(h, Ha) + 64;
- with `box` (role 1), each code of a RUN other than 0 and 32 adds min(max(adv, 0), Wa)·min(h, Ha) + 372, adv its
  advance and h the record's band height: its pixels at §7.12's fill rate (1 u a pixel, as a kind-0 cell's box and a
  FILL count theirs) plus M0's measured box fill as its setup — 5.8 µs a box (2,255 µs over 389 glyph-sized boxes,
  M, `private/build087/M0-result.md`), 371.2 u at §7.12's 64 u a µs, rounded up — so the term bounds a box of M0's
  size and grows with its area.
With `scale`, the segment's row adds **64 + 4·min(P, Ha)** for the map (I), P the table's pitch, once and whatever the
heights are; its items' terms stand, since each token is decoded once and no more pixels are written than unscaled. A
row that names nothing adds nothing, as above. The first image with it reads field 34 and the 114's field 9, and the
term is corrected if they say so.
Roles change no term but `box`'s (PIECE and FILL count in role 1 too: an upper bound). §7.12's rules stand: unsigned
64-bit, the walk may stop at the cap, a SET judges nothing.

**Placement and the bindings.** ROWS is allowed in any version-2 program — played or bound, OWN or not — and is never
in place (§7.2's list does not name it). A bound list uses it as TX-spec §2.1 does: a window list's pan is three tracks
(the rows above, the rows below, the band with the leaving look going back and the entering one coming forward), the
rows tracks name the row table and the band track the band table; aux0 comes from a parameter through pref 16 — SET's
kind 3 (the cursor before the move, plus the entry's arg: ±1 for the entering look, −k for the first row above).
A RING list's tables carry RING, so the virtual cursor (§7.8) and the table's own wrap name the same rows; a plain
list's row past an end names nothing. LIST, LIST-RING, SET, COMMIT, DISCARD and SETTLE are unchanged; a COMMIT of a
program with ROWS judges its C with the fire's parameters, as every version-2 COMMIT.

### 8.6 PULSE (mode 26 sub 9), and BEATS (sub 10)

**The message** (bit-13 build): `[26][9] t0 s32 · period u32 · count u16 · depth s8 · attack u8 · decay u16` (14 B
after the two header bytes), sent to both arms as PLAY is; allowed alone and in a batch; refused 8 in a self-test
step. **Its order** is §6.5's prefix for every mode-26 sub — the container's list (8) → no shadow (4) → length (1; 16 B
with the two header bytes) → the lease (3) → the engine's busy word (14) → DRAW2 (9) → ENGINE (15) — then flag bit 7
**PULSE** (15, read under the word) → the values (12) → the thread and its flags at first use (11), as a PLAY's (§5.2;
V-src `damage_engine_start`, `damage_motion.c` 274–288, a PLAY's last check at 1586, a bound fire's at
`damage_input.c` 391): a PULSE makes the engine thread when it is the first engine message of a boot. On a build
without bit 13, sub 9 is an unknown sub (R1.8: 1 unless the message is 3 B long, then 12). **Values:** count 0..256;
with count ≥ 1: t0 in −65,536..65,536 ticks; period 87,552..1,048,576 (ticks × 256: 342..4,096 ticks a beat, at most
three beats a second, `MUSIC.md` §14.2 E's limit); depth −25..−1 or 1..25 (0: 12); decay ≥ 1; attack + decay ≤
⌊period / 256⌋ (a swell ends before the next beat); and **t0 + ⌊(count − 1)·period / 256⌋ + attack + decay ≤ 90,000**
(a schedule ends within one lease period of its handling, so a phone that goes away leaves the stock level within 90 s,
`FORK.md` §3.1, and nothing reads the lease on the engine thread). With count 0 the other fields are not read (out of
range, it is taken). A refusal is a 114 outcome 2 with its reason, its body carrying fields 1, 4, 10 and 11 (the
message holds no slot or tag: as an unknown sub's today, V-src `damage_motion.c` 361–364; `v4-fail` step 26 →
`08042002500c`), and changes nothing. PULSE draws nothing and asks for no present. Beside §5's refresh rules: an
accepted top-level PULSE leaves the panel-stale mark as it was (§4), so the next present's hint stands unless an
earlier message set it; inside a batch it rides the batch's present and hint; a refused one marks the panel as any
refused gated message does (V-src, `c4` `df4de13`: `damage_motion.c` 1846–1849, its refusals returning before at
1831–1840; `zlib_glue.c` 390–399).

**The schedule, its writers and its one reader.** Each lens keeps one schedule (T0, period, count, depth, attack,
decay) and a **generation byte**. Count ≥ 1 **replaces** the schedule whole: T0 = the handling's tick + t0 (u32,
wrapping; every later comparison a signed 32-bit difference, as the engine's), the fields as sent; a schedule that
replaces one mid-swell continues from the panel's level (the post rule's E), and while its T0 is still ahead the panel
goes back to b (L = b, below). Count 0 and every release point **clear** it (count 0). Its two writers are serialized by the engine word: the PULSE handling (the
ui_task, holding the word) and a release point's clear, one more store of `damage_engine_decide`'s ending branch
beside the instances' (inside its masked section, or at the holder's settlement when the word is held: V-src
`damage_motion.c` 82–103). **Every write** is: the generation + 1 (odd), the fields, the generation + 1 (even). **The
one reader** is the engine thread, which **never takes the engine word**: at each wake, after the survival check and
before the slots' plan (V-src `damage_motion.c` 1900, 1904–1906, so no early return of the plan or a fold skips it), it reads
the generation, copies the schedule, and reads the generation again; when the two differ or the first is odd, that
wake posts nothing,
changes nothing, and Pulse is due again 32 ticks later. The byte is read and written as the word is (sequentially
consistent atomics, `damage_motion.c` 75), and the copy's fields are read through volatile, or with an acquire fence
before the second read, so that no load of the copy moves after it (an acquire load alone allows that, C11). This is
not the slots' hand-off: the plan reads a slot's state, t0, P, T and
d one by one without the word and takes a torn read as one early or late wake (V-src `damage_motion.c` 1770,
1880–1888; a P out of range is skipped, 1849) — those fields only time a wake, while Pulse's also make the level, and a
mix of two valid schedules can break attack + decay ≤ ⌊period / 256⌋. **The swelled mark and the last posted level**
have one writer, the engine thread: a PULSE and a release point write only the schedule and give the thread's wake (a
PULSE after its let-down, as a PLAY, `damage_motion.c` 1759; a release point after its masked section, and a holder's
settlement after its own — where a held word's clear is made, 82–103 — when the thread exists; with none there is no
schedule). The thread reads no flag for Pulse. **Pulse's due time** has the same one writer (the plan, below).

**The timeline** (each lens plays its own copy; LEFT cannot report). Beat k (0 ≤ k < count) starts at s_k = T0 +
⌊k·period / 256⌋ (32-bit: k·period < 2^28). **The grid** is t_G = T0 + 32·G ticks (G ≥ 0). A wake at `now` with a
schedule and now − T0 ≥ 0 (signed) **evaluates the latest grid point not after now**, G = ⌊(now − T0) / 32⌋. No count
of evaluations is kept: a late wake skips the points it missed, and a second wake at the same point evaluates it again,
which by the post rule posts nothing new. **The end is decided first** (below): an ended schedule has L = b at every
wake that evaluates it (every wake, the slots' included), and k is sought only before the end, where u < 155,536 (t0
≥ −65,536 and the end bound), so 256·u fits u32. At grid time t with u = t − T0, take the latest beat k with ⌊k·period / 256⌋
≤ u and v = u − ⌊k·period / 256⌋; the envelope (Q12) is env = ⌊4096·v / attack⌋ for v < attack, 4096 − ⌊4096·(v −
attack) / decay⌋ for attack ≤ v < attack + decay, and 0 after. **b** is the stock byte at `0x20072DA8 + 1` read at this
wake (never a copy: a Settings change mid-swell is followed). **The level** is signed by depth — a swell up on the beat
for depth > 0, a dip down for depth < 0, the same code: **L = b** when env = 0 or nothing is under way (no schedule,
now before T0, or past the last beat's swell); otherwise **L = min(100, b + ⌊b·depth·env / 409,600⌋)** for depth > 0
and **L = max(2, b − ⌊b·|depth|·env / 409,600⌋)** for depth < 0, 2 being the lowest level the entry's stock caller
passes (`0x0046C1C8` clamps to 2..100 — `movs r4,#2` at `0x0046C1D8` — and calls `0x0046C18C` at `0x0046C20A`; V).
b·25·4,096 ≤ 10,240,000 fits u32. At b = 100 a swell posts nothing and a dip does; b − ⌊b / 4⌋ ≥ 2 for every b ≥ 2,
so the floor binds only on a byte outside 2..100. **The post rule** (both signs, and the restore): with E = the last
posted level when the swelled mark is set, else b — when L ≠ E, Pulse posts L (below), the last posted level := L and
the mark := (L ≠ b); when L = E = b the mark clears without a post. At most one post a wake; L changes only at a grid
point or with b. **The next due time** after a wake: after a torn read, 32 ticks later; otherwise the earliest that
applies of — T0's grid point while now is before T0; t_(G+1) while beat k's swell is under way (v < attack + decay);
between swells the first grid point at or after the next beat's start s_(k+1) (k + 1 < count; the thread does not wake
between swells). When none applies, Pulse has no due time (a restore the gate held back is not retried: the panel's
next INIT sets b, below).

**The post** is a call of the stock entry `0x00473FF6` with r0 = the level, **from the engine thread only** — the
display task consumes the queue the entry puts into, so a post from it would wait on itself. It is made as the fork
calls every stock entry, through a constant Thumb address with its source comment (as `DMG_OS_FLAGS_SET`,
`0x004495E5`, V-src `damage_motion.c` 219): here **`0x00473FF7`**, the table word at `0x00776A50` (entry `+0x14` of
the table `0x0047394C` returns; V). `tools/verify.py`'s Thumb-bit audit (its step 4) checks `0x00473FF7`; `FORK.md`
§3.1: an existing thread calling a stock function, no new site. The post is made **only when the stock's own gate
holds: the byte at `0x20074F2C` reads 1** at that wake — the byte `0x00443484` tests (`ldr` of the literal at
`0x004437D0`, `ldrb`, compare with 1; the test `0x0046C18C` makes before it calls the entry; V), read here directly as
a volatile byte at a constant address with its source comment, as the fork reads the UI context word (V-src
`damage_input.c` 232–235): no second stock call, so `0x00473FF7` is the audit's only new address. **Pulse never calls
`0x0046C18C`:** its other branch is the master role (`0x0045A568`), and on the master lens with the display closed it
asks for a stock page start (`0x00466890` → `0x00464B2E`; V, GATE-read Q2). When the gate does not hold the wake posts
nothing and changes neither the mark nor the last posted level.
**What the gate is** (`private/build087/GATE-read.md`, V for each fact below, I for the conclusion). The byte is the
stock display thread's state (`FUN_004437E0`, dispatch `0x00443984`–`0x00443994`): **0 closed**; **1 from an app's
start** (stored at `0x004439B2`, then POWER_UP and INIT are posted, `0x004439BC`–`0x004439C6`) **to its close**; **2
closing** (stored at `0x00443DBA`, `0x00443EA0`, `0x00444002`, `0x004441AA`; the close at `0x00443DC0` posts
CLEAR_SCREEN and POWER_DOWN, then stores 0); no other writer was found. A type-4 message runs only while the display
driver's word `0x200744EC` is 1 (`0x00473D24`–`0x00473D2C`; dropped without a log line otherwise), which only INIT sets
(`0x00473CF2`–`0x00473CF8`) and POWER_DOWN clears (`0x00473CFC`–`0x00473D10`); Damage's presents (type 3) need the same
word (`0x00473CCA`–`0x00473CD2`) and pass the same pre-filter (`0x0046B238`). INIT is posted only while the byte is 1,
and every way the byte leaves 1 posts POWER_DOWN; so **whenever Damage's frames show, the byte reads 1 and a post
reaches the panel** (I; `CLAIMS.md`'s measured row on the brightness write, "the panel follows" a Settings step during
a session, agrees). Two edges each lose one post, neither visible: a post between `0x004439B2` and `0x004439C6` is
queued ahead of POWER_UP and INIT and dropped; a forced power-down (Deinit_Force `0x0047432C`, the byte still 1) drops
it at `0x00473D2C`. **The panel's INIT re-applies the stock byte** (V, instructions, read 2026-11-30 for this
contract): the display task's type 1 (`0x00473CEA`) calls `0x004CA010`, which calls the panel record's `+0xC`
(`0x004CA068`); on his JBD4010 (record `0x0070B024`, `+0xC` = `0x005926B5`) that is `0x005926B4`, which calls
`0x005927CA` on every path (`0x005926C4`); `0x005927CA` reads `0x20072DA8 + 1` (`0x0046BFE8`: `ldrb r0,[r0,#1]`,
literal `0x0046C6A8`), converts it by `0x0046C410` and sends panel commands 0x36 (2 B) and 0x46 (1 B) from its two
outputs, then 0x31, 0xA3, 0x97 and the 1 ms wait (`0x00592A44`–`0x00592A8E`) — the commands the type-4 operation
`0x00592E9C` sends, in that order and from the same outputs (`0x00592F50`–`0x00592F92`; the type-4 branch passes them
at `0x00473D3C`–`0x00473D46`). Both INIT senders put type 1 on the queue the type-4 entry puts into (`[0x004742F8] +
0xC`): the table's `+8` (`0x00473EA0`, the ui_task's call at `0x004439C2`) and Init_Force (`0x00474246`–`0x00474254`,
after its POWER_UP). Pulse never writes the stock byte, so after any power-down the panel comes back at b.
The entry's 1,000-tick put is the stock's own; Pulse adds no wait of its own and sees no failure (the entry returns
nothing it uses): a lost post is corrected by the next wake whose L differs; a lost restore, or one whose put lands
after a stock write that came between its read of b and its put (a window of microseconds, I), waits for the next
brightness write of any writer. Each post adds 1 to telemetry 43 and sets 42.

**The end and the restore.** A schedule has ended once a wake's grid point is at or after s_(count−1) + attack + decay;
that is derived at each wake and nothing records it (the ended schedule stays in the context until a PULSE replaces it
or a release point clears it; signed differences hold for 2^31 ticks, ≈ 24 days, and every session's fresh acquire
clears it long before). It is cleared by a PULSE with count 0, by every release point (§5.6: FB_RELEASE, a fresh
acquire, mode 11, a lapse when a message notices it) and by a reset. **The restore is derived, not owed:** a wake with
nothing under way has L = b, so with the mark set the post rule posts b as read then and clears the mark. An end at an
evaluation restores at that wake; a count 0 or a release point at the wake its writer gives. A restore is posted only
while the gate holds; while it does not, the panel is down or going down and the INIT that brings it back sets b
(above): nothing is retried — the mark stays set, and the next wake that evaluates (any wake) posts b once more and
clears it. **A
FLAGS_SET that clears bit 7 ends nothing** (as every disarm, §7.9): the schedule runs to its end; the phone sends count
0 first.

**The plan.** Pulse's next due time is one more due time of the engine thread's plan (§5.2): the thread waits for the
earliest over the slots and Pulse, and the pure plan's W (the vectors' `W`) is that earliest — Pulse's part is its due
time less the step's last clock, a signed 32-bit difference, 0 when that is ≤ 0; with no due time Pulse adds none.
Pulse's due time is the one its last wake computed (a tick, or none), kept by the thread beside the mark and the last
posted level and read by the plan: none from boot until a wake first evaluates a schedule (any wake that copies one,
T0 ahead or not); a PULSE that replaces a schedule, a count 0 and a release point leave the last wake's due time until
the wake they give, which computes it again.
§7.10's late step reads slots only.

**BEATS (mode 26 sub 10; DamageCaps bit 26): a schedule whose beats each have a time and a depth.**
`[26][10] t0 s32 · count u16 · attack u8 · 0 u8 · decay u16 · count × beat u32`, little-endian: t0 at byte 2, count at
byte 6, attack at byte 8, a zero byte at byte 9, decay at byte 10, and beat word k (k = 0..count − 1) at byte 12 + 4k.
**A beat word** holds **start_k** in bits 0–23 (unsigned, ticks after T0) and **depth_k** in bits 24–31 (an s8): in the
message, start_k's low, middle and high byte, then depth_k's byte. A batch may put the message at any byte, so no
alignment of the words is assumed.

BEATS is PULSE in every respect the paragraphs below do not change: it is sent to both arms, alone or in a batch; it
uses flag bit 7 and stage 7; it has the same grid, envelope, level, post rule, gate, end, restore and release points and
the same telemetry 42 and 43; it draws nothing and asks for no present, and the panel-stale mark, the batch's present
and its hint are as PULSE's. Sub 9's bytes and answers do not change.

**Its refusals, in PULSE's order; the first that applies is the answer:** the container's list (8, in a self-test step)
→ no shadow (4) → length (1) → the lease (3) → the engine's busy word (14) → DRAW2 (9) → ENGINE (15) → flag bit 7 PULSE
(15, read under the word) → the values (12) → the thread and its flags at first use (11).
- **Length (1):** the message is shorter than 12 B, or its length is not exactly 12 + 4·count for the count at byte 6.
  This test does not judge the count: 12 B with count 0, and 1,040 B with count 257, pass it and are refused by the
  values. A message that is taken is 16..1,036 B long.
- **Values (12), unless all of these hold:** count is 1..256 (a count 0 of sub 9 is the one clear, of a schedule in
  either form) · t0 is −65,536..65,536 · the byte at 9 is 0 · decay ≥ 1 (attack may be any value) · every depth_k is
  −25..−1 or 1..25, the two signs mixed freely · **start_k ≥ start_(k−1) + max(342, attack + decay)** for every k ≥ 1
  (at most three beats a second, `MUSIC.md` §14.2 E's limit, and a swell ends by the time the next begins) · **t0 +
  start_(count−1) + attack + decay ≤ 90,000** (PULSE's end bound: one lease period). start_0 has no rule of its own: it
  is 0 or more, as far as the end bound allows. Every sum fits s32.

One beat word out of range refuses the whole message. A refusal is a 114 outcome 2 as PULSE's (its reason, and fields 1,
4, 10 and 11) and changes nothing. On a build without bit 26, sub 10 is an unknown sub, as sub 9 is without bit 13.

**One schedule a lens, in either form.** A PULSE with count ≥ 1 or a BEATS **replaces** the schedule whole, whichever
form stood, by the write above: the generation + 1 (odd), the fields with the form and the beat words, the generation +
1 (even). T0 = the handling's tick + t0. Beat k starts at **s_k = T0 + start_k** and has **depth_k**, where PULSE has
T0 + ⌊k·period / 256⌋ and its one depth; attack and decay are the message's one pair. A count 0 of sub 9 and every
release point clear either form.

**At a wake** with a BEATS schedule and now − T0 ≥ 0 (signed), u = 32·⌊(now − T0) / 32⌋, the latest grid point less T0:
1. the end first: with u ≥ start_(count−1) + attack + decay the schedule has ended, L = b;
2. otherwise k is the greatest with start_k ≤ u; with none (u < start_0) nothing is under way, L = b;
3. otherwise v = u − start_k, and env and L are PULSE's with depth_k and its sign (env = 0 for v ≥ attack + decay: L =
   b).

Before T0, L = b. k comes from u and the beat words alone and nothing is kept between wakes: a late wake, or one folded
with a slot's step, evaluates the latest grid point, passes over the points and the whole swells it missed, and makes
none up. **The next due time:** after a torn read, 32 ticks later; otherwise T0 while now is before T0; the next grid
point, T0 + u + 32, while beat k's swell is under way (v < attack + decay); and between swells the first grid point at
or after the next beat's start, T0 + 32·⌈start_j / 32⌉, where j is 0 in case 2 and k + 1 in case 3 when k + 1 < count.
When none applies there is no due time.

**A read is whole or not used:** the generation is read before and after everything this wake uses of the schedule, the
beat words included, and every load between the two is bound by the ordering rule of PULSE's copy (above). When the two
reads differ or the first is odd, the wake posts nothing and changes nothing, and Pulse is due again 32 ticks later. A
wake need not copy the words it does not use.

*(Informative: inside a lens, the fork's to choose.)* The beats may lie in one table of 256 words in the context: +1,024
B a lens, the largest free block then about 50 KiB at stage 7 (modeled, not measured). The fork's table added 1,020 B,
the context then 22,048 B a lens (measured, its PC build at `a685b2c`; not read on the glasses). Sub 9 may fill the same
table (start_k = ⌊k·period / 256⌋, one depth), so that a wake has one evaluation; its posts stay those of this section.

### 8.7 Flags, telemetry, capabilities, the ladder

- **Flag bit 7 PULSE** (needs ENGINE, checked where it is used, so a FLAGS_SET of it alone is taken, status 0): read
  once per PULSE message under the word; refused without the lease (status 3); clears at every release point. A
  disarm ends nothing (§8.6).
- **DamageCaps bit 12 ROWS:** GLYPHS kind 2 with its walk, cull, two-stage LUT, roles, `box` and budget term. **Bit 13
  PULSE:** mode 26 sub 9, flag bit 7, telemetry 42 and 43. A C4 build reports **features `0x3dff`** (bit 9 still out).
- **Telemetry 42:** the last level this lens posted (0: none this boot); **43:** this lens's posts since boot (u32,
  wrapping). Both always sent on a bit-13 build, computed at the read without the word (a torn read costs one stale
  value); the record's compile-time bound grows by two two-byte-tag fields (`cfw_context.h` 229–231: 16..43).
- **DamageCaps bit 25 (`scale`; modeled on the phone):** ROWS opt bit 0 with w0, w1 and anchor (§8.5); it needs bit 12
  and no other bit. **Bit 26 (BEATS; modeled on the phone):** mode 26 sub 10 (§8.6); it needs bit 13 and no other bit.
  Neither has a flag bit, a telemetry field, a reason or a ladder stage of its own: `scale` is gated by EFFECTS and
  staged from stage 6, as ROWS; BEATS by flag bit 7 at stage 7, as PULSE, and below 7 the phone sends neither form. A
  build with TILES and LINES (`0x1ffdff`, §13.10) and these two reports **features `0x61ffdff`**; with §14's bits 21–24
  beside them, `0x7fffdff`.
- **Reasons:** none new. ROWS refuses with 5 (malformed) and 12 (values, the budget); PULSE with the prefix's reasons
  (§6.5: 8, 4, 1, 3, 14, 9, 15), then 15 (flag bit 7), 12 (the values) and 11 (the thread at first use).
- **Ladder stage 6 = ROWS:** stage 5's flags (0x7c; ROWS is gated by EFFECTS, as every C3 verb); what stage 6 adds is
  the phone's: it stages lists as text rows (§8.9). Below 6 every list keeps C3's picture forms. **Stage 7 = PULSE:**
  flags 0xfc — each arm's FLAGS_SET 0xfc after its 0x7c, one rung appended to stage 6's start; below 7 the phone sends
  no PULSE and the Global row says why. Set by hand as every stage (`probe c1=6`, `c1=7`), never advanced by itself;
  the phone's persisted stage (§6.8's list) is 0..7, and a hand `flags=` probe cannot arm bit 7 beyond the stage.
  **On a build that cannot arm a stage** a stored stage arms the highest one its bits allow (no bit 13: a stored 7
  arms 6; no bit 12 either: 5), and writes that stage's record, as §7.9's rule for stage 5. **The hold-back** is
  stage 5's form (§7.9): a reset after stage 6 or 7 was armed lands at stage 3, as stages 4 and 5 do, until the next
  case-in or calendar day, the row or `probe c1=N`; the stored stage stays and the lifts restore it. It needs no new
  state.

### 8.8 The tighter glyph walk, and the costs with M0's rates

**The walk** (F1; no contract change): `damage_glyph_draw` (V-src `damage_effects.c` 602–627) computes `idx % w` and
`idx / w` for every run piece (616–617) and walks the tokens of rows above the clip with no write (619). C4 keeps the
row and column as counters and passes the rows above the clip's top by counting pixels, with no per-piece work. **The
pixels are C3's:** every vector answers byte-identically, and a host differential compares the two walks on every
vector's glyph draws and on random glyphs, clips, offsets and LUTs. It serves CELLS, RAIN and ROWS alike. Its gain is
not modeled (the MCU's clock is unread): the probe's re-run on a C4 image measures it (B0–B5; X_text reads the new
walk; the baseline of 2026-11-30: `CLAIMS.md`, Measured on glass).

**Costs** (M = M0 on his glasses at 352; I = modeled; `C4-spec.md` §1, `private/build087/work-C0/rows_budget.py`):
| item | figure |
|---|---|
| a glyph in ROWS | ≈ 24.9 µs (I: 27.19 M less 0.8 of the 2.81 µs per-cell overhead); with `box`, + 5.8 µs a boxed glyph at M0's glyph-sized boxes (M), more for a band-high box (I) |
| the walk at each fire (a bound pan's records named again) | ≈ 1.5–4 ms (I: 60–100 distinct (font, code) pairs × M0's 19.23 µs a glyph walked with no write; more with a role's alphabet in each font); the notch's first step waits for it, and telemetry 37 measures it |
| a glyph culled above the area / below it | saves 19.23 / 2.81 µs a glyph (M) — 0.42 ms a row above at Global's ≈ 22 glyphs (I) |
| a step, Global at 352, fit / glass base | 11.4 / 9.2 ms, against the 13.67 ms of P 16 (I); every list holds P 16 T 19 at 288 and 352, categories and app rows at every height; Global at 480 only on the glass base |
| the budget term, the designed pans (two rows tracks and the band, k rows above and below) | 0.33–1.06 M u, 4–13 % of the 8,000,000-u cap at 288–480 (I, with Lg 40–80 B and 8×16 glyphs); the term is 1,984–2,624 u a glyph against the 1,740 u (27.19 µs) a kind-0 cell measured — an upper bound, as §7.12 requires |
| a Pulse post | the display task ≥ 1,000 µs busy (V) plus seven panel commands: ≈ 1.1 ms (I); ≤ 32 posts a second, ≤ 3.5 % of the display task at three swells a second (I); one post between two list steps adds ≈ 1.1 ms to that step, inside 352's Global margin of 2.3–4.5 ms (I); at 416 on the fit base Global's margin is 0.1 ms (`C4-spec.md` §1.1), so a post there folds a step — a stated cost (the length holds, frames give), no mechanism |
| image | ROWS +3–6 KB, Pulse +0.5–1 KB (I), against 244,136 B of headroom on C3 (V, `TX-spec.md` §5.1) |
| the next image's two additions (built on the fork's side, both modeled on the phone too; not flashed; I but where measured: the fork's PC build at `a685b2c`, not read on the glasses) | `scale`: 0.5–1 KB of code, no context byte, no cache byte beyond the pans. BEATS: 0.3–0.6 KB of code and, with its beat words in the context, 1,024 B a lens (§8.6); 1,020 B measured. The code of the two together: 2,528 B measured (0.8–1.6 KB modeled), 200,648 B of room left |
| context a lens | ROWS +0–64 B (the walk's slots are kind 0's), Pulse ≈ 32 B (I), on 14,716 B (V) |
| stacks | ROWS' paint at kind 0's depth with a frame no larger than kind 0's (`verify.py` step 7 pins it; telemetry 41 ≥ 132 on glass) — C4's own; the bound for ROWS' path on a later image is §14.13's; Pulse's call from the engine thread inside its 2 KiB stack's walked worst (step 7) |

### 8.9 The phone's rules (phone code; none of it is firmware)

- **ROWS is staged** only with DamageCaps bit 12, a stored stage ≥ 6 in force and Global `Cached text` on; otherwise
  the list keeps C3's pictures, said in the journal. Every track that draws ROWS has a level-0 backdrop, or lies
  inside an earlier one that has (the leaving rows over the arriving ones, below): the pixel rule of §8.5 holds over
  it, and it clears a role's noise each step. Records are laid out [program, tables, faces]
  [rows] so the one read range stays tight; a cache write that meets an open ROWS instance's read range — the whole
  interval, which with [faces][rows] spans every resident row between the face block and the farthest row named, not
  only the rows it names — waits for it (≤ one motion, ≈ 0.3 s; TX-spec §2.4's P9).
- **Main's staging on text rows** — where ROWS is staged for Main (the condition above, a 256 KiB session with BIND) and
  the asked effect plays on rows: None, Depth, Slide, Fall, Scramble, Matrix, and Crush where DamageCaps bit 25 is
  reported ("Crush on text rows", below). It lies in one piece from the start of Main's
  region (§6.9: byte 98,304): the row table (a record per row form, pitch the row height) and the band table (a record
  per band form, pitch the band's height), both RING where the list is a ring list (§7.8); the face block; the records,
  every row form's, then every band form's, each in a room its words can grow into; the press; two pan slots of one
  size, the pans in force in one and the other free for a change of the scroll rows. **Nothing else of Main's is
  staged there:** no strip, no band pictures, no spare band slots, no item table (LIST's items 0xFFFF). Every parameter
  of the pans and of the press is kind 3 (§7.8) or kind 0. **The press** (§6.4) is one ROWS segment of the band table,
  m 1, role 0, its first row the cursor (kind 3, arg 0 — a tap's step is 0), from the band's plane one depth notch
  forward over 3 steps on the ease-out, over a level-0 backdrop of the band's area, then HOLD. The phone keeps its own
  picture of every row form and band form, unsent: each record was checked against it pixel for pixel when it was made,
  belief's END is painted from it, and a row painted again is compared with it. **A changed row:** the record of each
  form that draws otherwise is written in place, in its room, with no entry live (P9), and nothing else; a record past
  its room stages Main again whole.
- **What later parts read of it is one bound: the END of Main's staging** (the last byte of its second pan slot,
  4-byte aligned). It comes from the layout in force — the rows' words, the atlas, the height — and is no constant of
  the map. The wheel's block is laid down from the end of Main's region (byte 229,376, P9) and has its place
  first; resident lists live between Main's end and the wheel's base; Main wins an overlap with one of them.
- **A window's list on text rows** — every list other than Main's, where ROWS is staged (the condition above, a 256 KiB
  session with BIND). The one in front is bound as glasses list 1, entries 3–5, slot 0, its tap report-only (no press);
  the others stay staged beside it ("Resident lists", below). **What is staged**, in one piece: the row table and the band
  table (both RING where the list is a ring list, §7.8), **the list's own face block**, the records — every row form's,
  then every band form's, the band as the window's lens paints it with its rules, each in its room —, two pan slots of one
  size; nothing else (no strip, no item table). The pans are Main's: the rows above, the rows below and the band, each
  naming its first row by a kind-3 parameter, at the planes the window is drawn at; a notch's END is the window's own
  paint at the moved cursor, the band with it. **Which effects play:** None, Depth, Slide, Fall, Scramble and Matrix on
  every list as asked (Scramble's alphabet named by the list's own two tables, its roles and `box` as below; Matrix below);
  Crush plays where DamageCaps bit 25 is reported ("Crush on text rows", below) and Slide plays for it where it is not,
  said; Flip plays Depth, said. **Where it lies:** between the END of Main's staging and the wheel block's base, in the
  place the map gives it ("Resident lists"): the first one ends at the wheel block's base.
- **The face block of a window's list** holds, beside the codes its rows draw: every ASCII character of its **line
  faces** — the face that draws the most characters of its row forms, and the one of its band forms — and, of every
  other face, the digits and the formats' characters (`%.,:;+-/()` and the units' letters of a size, a rate and a time),
  but of a face a single row names (a preview of a font) only what it draws. So a changed count, rate, time or ASCII
  title is codes; any other character is a PIECE in its record's own room. **The room** of a record is the larger of
  the room its own size asks and the room the longest record of its form in the list asks, and never less than 160 B past
  its own size: one such character with its picture. A line whose glyph boxes the form's edge cuts is a PIECE (§8.4: the
  ink stays in the band), another one at every change: its record has that picture's bytes once more.
- **A document on text rows** (§7.11 "A document"; decisions D114 A): staged as a window's list is — in one piece in
  the resident lists' area, a holder of the map as any list — with these differences. *No band:* the row table alone
  (pitch the line height, never RING), the face block, one record per staged line, two pan slots; no band table, no
  band forms, no press. *Its face block* is a window's list's, its line face the one that draws the most characters of
  its lines; any other character is a PIECE in its record's own room, the room a window's list's records have.
  *Its lines are always a window* (*A long list*, below): at most 64 consecutive lines (48, then 32, where the space is
  short, each said; the size reached is kept, as a long list's, while the layout, the line count, the region and the
  list in front stand — for Reader, the book — across sessions too: a session start does not clear it, and no window
  steps back up), never counted round the end. Where 32 lines do not fit either, that window is not bound: said once in
  `liststage`, and the phone draws its notches, a figure coarse first (§7.11 "A figure's coarse picture"). The refusal's
  key says whether the window holds a picture line: the windows over that figure share it (nothing is painted or tried
  again a notch), and the first window of text past the figure, or before it, is tried at the held size and bound;
  coming back onto the figure is one new attempt, said again. The key does not say which figures a window holds, so a
  window over a smaller figure that would fit, reached from the refused one with no window of text bound between, is
  not tried until a window of text has been bound. *A figure's line*
  that the view paints as a picture with its pixels is staged as one PIECE of its painted line (§8.4), its picture in
  the face block as every PIECE's (its record names it, so the rooms are a window's list's). A line the view draws as a frame (a
  figure not yet decoded) or as a failed decode's words is not staged: the window lies inside the run of staged lines
  round the top line, cut at such a line and at the document's ends, and a run of fewer than the visible lines + its
  lines a notch is not bound (the glasses could draw no notch inside it). The window keeps the size it was asked at: in
  each run it holds that many lines or
  the whole run, so after a short run between two figures the next run's window is of 64 lines again. *The rebase* is
  the long list's, its window clamped to the run, and a document's margin is at least its lines a notch (a notch inside
  the bound lines never meets the staged edge before the window moves). A move that gains a picture line is a new
  staging, never a write in place (a picture does not fit a text line's room; the window is unbound until it lands): at
  64 lines once for each figure that enters a window (a whole staging: 62,964 B for 64 lines holding a 7-line figure
  200 px wide at 352; a move at 32 onto four figure lines 360 px wide, 55,424 B; simulator, measured,
  `DocumentFiguresShellTest`); at a smaller size each move that gains one. A top line with no window round it (a line in view
  the glasses may not stage, or its run is too short) is no list in front — nothing waits for it, the wheel's block and its
  writes included — and leaves the staging as it stands and unbound, its notches the phone's, as today, until the top
  line is back inside the window or in a run the window moves to; a run that holds another size is a new staging —
  with the top line inside the window too: a figure decoded beside the window (a frame become a picture) grows its run,
  and a new staging takes it in. A landing never changes a staged line, so it is never written into a read interval.
  Reader keeps the pixels of every line a window can stage (its kept reach is at least 64 lines + the visible ones).
  *Its key* is its window, level and `DocModel` (§7.11): another document is another model, so a new staging (Reader
  makes a model for each layout of a book, one when the layout is asked for and one when it lands); a document whose line count changes is not offered from that turn on, and is a new staging
  of its new length.
  Below ladder stage 6 a document is never a list in front.
  *The 80 % check* (§7.12) runs on each pan at every cursor of the window, at the staging, at each rebase and at each
  re-make; a window over it is not staged, said (a re-make refused: the staging is dropped, the next staging is refused
  and said, and the phone draws its notches). A smaller window does not lower a step's cost, so none is tried for it.
  The fit (§7.12) prices a step's pictures: the PIECE record bytes of the visible + s lines with the most, at the walk's
  rate. Page staging (contract 2) goes on beside it, for the notches the phone draws (the
  staged edge, a rebase's withdrawal, a figure in view not yet decoded).
- **A window's changed row** is Main's: the record of each form that draws otherwise is written in place, each row at
  its own pace (P9; at a return at once), with no entry live; a data window's rows in another order are a new list. After the staging a band
  form is painted again only for a row whose row form changed or for the row under the cursor. A record past its room stages
  the list whole, once while that list stays in front, said; a later one keeps its staged record, and the phone
  repaints that row after a notch.
- **Where a window's list gives text rows up** — a row or a pan refused from records (the 80 % check at every cursor
  included), a face its atlas lacks, the space too short for a list of 32 rows or fewer — it is staged as at stage 5
  (§6.9, the strip), the reason said in the journal, and unbound where that form refuses it too. The space too short for
  a longer list: a window of its rows (*A long list*, below), and unbound, said, where no window fits.
- **Where text rows are given up, Main is staged as at stage 5, whole** (§6.9, §7.11): Flip chosen, or Crush where
  DamageCaps bit 25 is not reported; a session below 256 KiB or without BIND; a row, a pan or the press that cannot be
  drawn from records; the region too
  short — the reason said in the journal. With Cached text off Main is not staged at any stage.
- **An ask's rows** (stage 6 only; a menu's rows are not bound). **What is bound:** the rows of a focused ask wholly in
  sight in its pan (`POPOVER.md` §3.5), as glasses list 3, slot 0, entries 3 (down, step +1) and 4 (up, step −1), its
  tap report-only at 5 (P11: the act is the phone's; a tap never depicts it, §6.12). **When:** from its focus (gestures
  reach the box only then) while nothing is drawn over it or in its place — the keyboard, a card, a menu, an emergency,
  Silent Mode, Done or a dismiss ends it, and the return rule SETs the list that comes back; a notice arriving beneath
  it does not. Below stage 6, and wherever it is not offered, the phone draws the notch as before.
  **What is staged**, in one piece, by the stage lane in idle before the focus (in the grace), never in the open's
  flush: the two programs, the item table (each bound row's top y), the row table and the row records with their
  pictures. The row table's first records are the rows' area line by line with no cursor (the rest form); after them
  one record per bound row in its cursor form — a level-0 FILL of its lines, then its picture. Every picture is the
  phone's own paint of the box cropped to its ink, and the cursor's paint is checked to differ from the rest only inside
  its own row; so a notch's END is the phone's paint at the moved cursor. **The program** (one, both entries name it:
  the step is in the parameters; a new
  shape — `make_vectors.py` gives its vector's inputs, the fork fills the expectations): two tracks over the rows' area
  at the box's plane (0: a focused box); the first a level-0 backdrop and one ROWS segment drawing every line at rest
  (m the lines in sight, from 0); the second, inside it, one ROWS segment of m 1 — the press's shape — whose first row
  is the entering row's cursor form (kind 3, arg the step plus the lines in sight) at its top (kind 1, arg 0), one
  step at level 15. The leaving row is drawn at rest, the entering row in its cursor form; nothing else of the box
  moves (`MOTION.md` P5). **The edges are the phone's:** a notch past the first or last bound row — onto the body's
  hidden lines, a stop of a row taller than the pan, a row partly in sight, the wrap onto Done — is the list's edge,
  drawn by the phone; where its pan moved, the list is staged again. Any row's picture changed (a row's words — the card
  row's among them, which change in place when the card is not here or cannot open, and when it arrives —, a tick, the
  typed line, Done lit) is a new staging, the list withdrawn until it is counted: the block is keyed on the ask, its
  rows' words as wrapped, the picked set, whether Done takes an answer, the layout and the pan's top. After a tick, a
  card row's new words or a pan move the rows are staged again (a CLEAR and one write of about 2,000 B), and a notch in
  that time waits for it, about 0.29 s at 6.9 KB/s (modeled from the journal's measured link rate; not measured on the
  glasses). **Where it lies:** a holder in the resident map (below), placed and evicting as a window's list; it leaves
  the map with its ask.
- **Resident lists** (a window's list, at stage 6). *The area* is the bytes of Main's region from the END of Main's staging
  to the wheel block's base (the region's start while Main has no staging there; the place reserved for the block while
  it is not placed): both bounds are read from the layouts in force each time, and neither is a constant of the map.
  The wheel's block has its place first and Main wins an overlap: a list that either one's new layout meets leaves the
  map and is staged again when it is next in front. *What is resident:* every window's list staged since the session's
  start that has not left the map, each in one piece with its own face block; a holder in the map is a key, a byte range
  and its last use, and is placed by its need in bytes, so a holder need not be a list. *A return* to a resident list
  — from another list, Main, the clock or an adjust level — is compared by the act's own compose before it is offered.
  Every row on screen as its record has it, and its pans the ones asked: nothing is written into the cache and its
  staging is offered as it stands once every record of it is counted (field 17), LIST names it under a new mark, the
  entries are SET and the cursor is named by the batch's answer; its other rows are painted again in idle and one that
  changed is written in place (below). A row on screen that draws otherwise holds the list off offer until it is
  written — at once, or as soon as its own last write is counted, with no pace (P9) — and pans of another motion than the
  one asked until they are re-made and counted: the
  notches until then are the phone's. Each such row is written once at most in a return, as it is at the write: a later
  change goes at the row's pace with the list on offer. The hold ends with the last such write, a park, a drop or a new
  staging; a write that is lost or counted short ends the staging, which is staged whole. A document is not away while it
  stands in front in its own window and level, bound or not: a return at a line the glasses may not stage is compared
  by no compose, nor is one sent coarse whose fill a notch takes away. The phone's notch off that line offers it again
  with no compose, whatever page it was parked on, and with the pans asked: while such a line is in view it is off offer
  as long as its pans are another motion's, until they are re-made and counted. A list is found by its window, level
  and model, and several lists can share one (Settings' categories, Files' folders of one depth): the resident keeps the
  title its window had while it was in front, and at a return under another title it is offered only after a compose
  has compared it, and any row or band compared that draws otherwise makes it leave: the list is staged anew. A document
  is known by its model alone, since its title may name its page: every way into a document makes a fresh model, and in
  Reader every layout of a book, so a parked one is offered with the lines it was staged with or never found again. It
  leaves the map once another document of its window and level is staged.
  *Placing and eviction:* a list goes into the highest gap that holds it; where none does, the fewest lists whose removal
  makes one leave the map. The list used last is kept wherever any other choice exists; among choices of equal number
  that one goes whose most recently used list is the oldest. Never in a choice: a list whose motion may draw; where only
  that stands in the way the new list waits for the motion's end. A list larger than the whole area evicts nothing and is
  refused, or staged as a window of its rows (below), said.
- **When a write waits** (stage 6, the hold). A motion of a list whose report said it drew may draw from its staging's
  bytes until RIGHT's 114 body says its end (outcome 0 or 1, or outcome 3 with every step drawn), until the next fire of
  its slot, or until the ack of a flush submitted with no burst open (the lone SETTLE's, or any later one). Every cache
  write of the stage lane that meets those bytes, a record's first piece or a later one, stays with the phone until
  then; nothing on the phone's clock releases it. A session start and a sleep also end it; a lapse, an atlas reset and
  Cached text turned off do not: there the next fire of the slot or a later ack does. A list's own rows are written with
  no entry live besides (P9). **A retired record** — one no table names any more (the rows a rebase loses) — waits as a
  named one does: it lies inside the motion's one read interval, and a write into any byte of it ends that motion half
  way on the glasses (decisions D114 A1), so the phone writes over it only once that motion may no longer draw.
- **After a session's start or any release point** the cache is empty and the map with it. The list in front is staged
  first. The window lists that were resident are staged again only while Main is in front with nothing over it, after
  Main's staging and the wheel's block, the most recently used first, each from its window's view as it then is, and a
  staging behind Main evicts nothing and keeps its list's own last use; one whose window shows another list by then, or
  whose place would need an eviction, is left out, and is staged when it is opened.
- **A long list** (more than 64 rows, or more than 32 that do not fit the area whole): its staging holds a window of 64
  consecutive rows, counted round the list's end (a list this long wraps in its paint) — of 48, then of 32, where the
  larger ones do not fit the area or the list has no more rows than that, said. The space alone makes a window smaller; a
  row or a pan refused ends the attempt. The tables are plain, not RING, and LIST's count is the window's inner rows: the
  rows the paint shows above and below the cursor stay inside the table at every cursor the list can hold, each kind-3
  argument moved by the rows above. A notch past an inner end is the staged edge (§6.4) and the phone's. *The rebase:* when
  the cursor stands within 12 rows of an inner end (a quarter of the inner rows in a window of fewer) with no burst open, the window moves so that the cursor stands in
  its middle. The rows it gains are painted one a loop turn; then the list is withdrawn (its entries CLEARed), and in
  one re-stage the records of the rows it loses are written over by those of the rows it gains, and the two tables are
  written in place in the new order; the face block and the pans stay. The pans are checked at every cursor of the new
  window (the 80 % of §7.12) before anything is sent. Once the write is counted the list is offered under a new mark:
  LIST, the SETs, and an answer that names the cursor in the moved window. A notch between the withdrawal and the offer
  is the phone's, said. A row gained that passes its record's room stages the list whole round the cursor, said.
- **`box`** (D13, D16): with Scramble on text rows the phone draws the arriving rows' track (role 2) first and the
  leaving rows' track (role 1) after it over the same place, inside the arriving track's level-0 backdrop with backdrop
  none (§7.2's none-backdrop rule). The two segments have equal seeds (h0, opt bit 7 alike), n and N, the same
  origin, pitch and motion, and start together, so that band i of each is one place and runs one schedule (§8.5's key
  counts bands from each segment's own aux0). Each pair of tracks has its own h0 (Main's seed plus the pair's index), so
  the band and the rows above and below, whose bands all count from 0, never run one schedule. It sets `box` on the
  leaving rows of every text-row Scramble or of none — one constant, never per list and never from the fit; where the
  fit is short, frames give. The constant starts on (the nearer look to today's Main); he sees both looks in the
  simulator before the flash and on glass after it. The fit (K3) prices a band-high box only from a measured play,
  never at M0's glyph-sized 5.8 µs (§8.8): `txbench` gains a boxed play beside B5 (K1's second stage), run at the
  flash sitting.
- **Matrix on text rows** (Main's and every window's list): the rows move one place under the rain, as at stage 5 (§7.11).
  Five tracks: the list's whole area at level 0 under a WAIT of T; Depth's rows above and below (ROWS, level-0 backdrop);
  the rain (GLYPHS kind 1, §7.6, reveal 0, backdrop none, linear over T) at the area's corner on each lens; Depth's band
  over it. The rain's h0 comes from P3 (kind 3: the cursor before the move and the step), which both lenses compute alike,
  and no tag is mixed in; no parameter is added. Its table (224 entries over the alphabet's noise glyphs) and its record
  stand in the list's face block behind the alphabet, in every staging, so a change to or from Matrix writes the pans
  alone. At step T no cell is lit: END is Depth's. Where a cursor's C passes 80 % of the cap (§7.12) the list gives text
  rows up, said.
- **Crush on text rows** (contract, not built; DamageCaps bit 25, §8.5's `scale`): where the bit is reported and a list
  is staged on text rows, Crush plays on them, on Main's list and on every window's list alike (a document's lines play
  None and Slide alone, §7.11). Its pan is five tracks, version 2, every segment at level 15. T is the pan's steps; n1
  the step of an ease-out over T nearest half its travel, n2 = T − n1, each phase on its own one of Crush's two uploaded
  ease tables. E is the side the next row comes from (the rows below the band at a notch down, those above it at a notch
  up), F the other side; c is the cursor before the move, kA and kB the rows shown above and below the band. In order:
  1. E, level-0 backdrop: E's rows one pitch over n1, then held.
  2. F, level-0 backdrop: a WAIT of n1, then F's rows one pitch over n2 — **without row c** (a notch down: rows c − kA
     to c − 1; a notch up: c + 1 to c + kB), since ROWS draws no source 0 and nothing would cover it.
  3. The band, level-0 backdrop: row c's band form with `scale` from the band table's pitch to 0 over n1, anchored to
     the edge that faces F (a notch down 0 top, a notch up 2 bottom).
  4. The band, backdrop none: the entering row's band form, slid in from E's side by the band table's pitch over n1.
  5. F, backdrop none: row c's row form, out of sight over n1, then with `scale` from 0 to the row table's pitch over
     n2, anchored to the band's edge (a notch down 2 bottom, a notch up 0 top).

  At step T the picture is the window's own paint at the moved cursor. **The lowest height on text rows is 0, which
  draws nothing** (from pictures it is one pixel row, §6.6's least). With `Trails` the level-0 tracks take the decay and
  tracks 4 and 5 stay none (§14.9). Crush's pan counts in a staging's pan-slot size only where the bit is reported, so a
  staging without it is unchanged, byte for byte. The fit prices a scaled row at the glyph rate of §8.8 (I) until the
  first image with `scale` has read field 34 and field 9. **In Settings**, where text rows are in force (the
  condition at the head of this section) and the bit is reported, an app's `Scroll effect` row offers Crush and the
  Global row names no other effect as the apps'. **Elsewhere** Main keeps its pictures for Crush and a window's list
  plays Slide for it; a stored Crush stays stored, and the row says that Slide plays.
- **Flip** stays on pictures (`TX-spec.md` §0.5): ROWS has no horizontal scale. Main keeps its pictures for Flip and a
  window's list plays Depth for it, said.
- **PULSE** is sent only with bit 13, stage 7 in force and flag 7 armed, never while Global Brightness is `auto` (the
  ALS posts its own levels; the row says so); one PULSE per stretch of a few seconds from the PC's beats. Each
  stretch's PULSE is sent to land between swells where it can, its t0 (≤ 0: a schedule whose T0 is ahead drops the
  panel to b, §8.6) naming the start of the beat whose swell has ended, taken against the handling the phone expects
  (`MUSIC.md` §14.1's placement of the lens's clock); one that lands mid-swell moves that swell by the error of that
  estimate (§8.6: T0 is placed at the handling). A stretch never begins inside one of its own swells: where a beat's
  swell would be under way at the handling, or at §8.6's latest grid point not after it ((−t0) mod 32 ticks before) (a seek or a start inside it, a first stretch), the stretch names the next
  beat ahead instead, whatever the last swell was, so the glasses show whole swells only, each from its beat — on the
  handling the phone expects: a later one, behind a busy link, can still land inside a swell (no margin). Where that
  beat's stretch would start its first swell less than 342 ticks
  after the last swell the phone started (by the phone's clock, whatever played before: a seam between stretches, a
  seek, another track, a stop), that swell is left out and the stretch names a later beat ahead instead (t0 ≥ 0, the level
  at its base until then; the schedule before has ended by then, as the phone asks only once the last swell has ended
  or after a count 0), so no two swells are nearer than three a second (`MUSIC.md` §14.2 E). Count 0 at a pause, a seek or a track change, when Brightness
  becomes `auto`, when the row is turned off, and before any FLAGS_SET that clears bit 7. The Global row is off by
  default.
- **BEATS** (contract, not built; DamageCaps bit 26) is sent in PULSE's place under every condition PULSE has (above),
  where the bit is reported and the Global row `Pulse follows` is `Each beat`. That row stands under `Pulse`, whose five
  values stay and are read as the greatest depth; its values are `Each beat` (the default) and `Loudness`. With
  `Loudness`, or without the bit, PULSE is sent, each stretch's one depth then following the song's loudness; without
  the bit the default reads "Each beat (plays Loudness)". The row's words are as given here (or the nearest words that
  fit the row). One BEATS carries one stretch of at most 4 s. **Its entries** are the stretch's beats whose own depth
  shows at least one panel step at the stock brightness; a beat less than 342 ticks after the entry before it is left
  out. **Its first entry** is the beat PULSE's rules above name, with t0 naming that beat's start and start_0 = 0;
  where that beat is a rest (it shows no panel step), the first entry is the next beat ahead that plays (t0 ≥ 0, the
  level at its base until then): no stretch begins inside a swell, and none starts its first swell less than 342 ticks
  after the last swell the phone started. Count 0 is sub 9's, sent where PULSE's is.
- **MotionSim** models ROWS, the roles, the two-stage LUT and Pulse's levels from this text; the mirrors and the truth
  oracle draw ROWS from it as every other verb. `scale` and BEATS are modeled the same way.

### 8.10 Conformance vectors: the v6 set (inputs from `make_vectors.py`; expectations from the fork's `run_vectors.py --write`)

Every v6 vector's `"features"` list names `0x3dff` beside later builds' sets (§12.13), and every v1–v5 vector answers on a C4 build exactly as on C3:
`make_vectors.py` adds `0x3dff` to the `features` list of every v3–v5 vector, as C3 did (E.4 A16; a vector runs only on
a build whose bits equal one of its sets, §9), and their expectations come back byte-identical (no expectation is
edited by hand: the runner fills the v6 set, and every vector not touched comes back byte-identical). No v1–v5
vector sets flag bit 7 or reads telemetry, so 42 and 43 change no v1–v5 expectation.
That includes `make_vectors.py` 2861's GLYPHS kind 2 with aux1 0, which a C4 build refuses 5 for m = 0, as C3 refuses
kind 2 — the same 114 body. **The harness gains** one op and one key, both for PULSE: `{"brightness": n}` sets both
lenses' stock byte to n, any byte 0..255 (the stored byte is stock's: §8.6 reads whatever a stock writer left, and its
floor (2) binds only on a stored 0 or 1; V-src `host/run_vectors.py` 207–212 on `c4` `df4de13`; the host's stand-in
for `0x20072DA8 + 1`, reset to 50 at `start`, the gate held) and posts nothing (the stock's own post is not in `B`);
and a step's `"B"` (`{L, R}`: the levels the lens posted during the step, in order — telemetry 43 is their count,
42 the last). A step's `wake` runs Pulse's part as part of the engine thread's wake.
| vector | what it exercises |
|---|---|
| `v6-rows-plain` | a plain table, m rows inside the area, RUN only, role 0, one font; at rest and every step; a per-lens track (xL ≠ xR); ROWS in a played OWN program and in a PLAY-AFTER |
| `v6-rows-edges` | aux0 = −1 and n − 1 on a plain table (the rows past each end name nothing) and on a RING table (they wrap); m > n on RING |
| `v6-rows-cull` | rows partly above, wholly above, partly below and wholly below the area, by the band; a band whose items reach its edge |
| `v6-rows-lut` | the two-stage LUT at levels 1, 3, 8, 12, 15 with lvl(t) eased |
| `v6-rows-items` | PIECE and FILL with RUNs in one record, overlapping, in record order; a kerned (negative adv) pen; a RUN of only code 32 whose font off4 lies outside the cache (taken: it names no glyph) |
| `v6-rows-pic` | the cross-vector: the same rows as one v2 image record DRAWn and as ROWS, equal CRCs at rest and at every step (§8.5's claim); `run_vectors.py` and `ConformanceVectorTest` fail it when the two plays' CRCs differ at any step |
| `v6-rows-roles` | role 1 and role 2, N 0, N 1, an even N and an odd N ≥ 3 (the split h), opt bit 7 with a tag, the key's band part on a RING table read from a first row other than 0 (the same record at two places, two schedules; a place's key is its band index, so some row's table index differs from it) and on a plain table, first rows below 0, so bands that name nothing come before named ones; codes 32 (no noise), PIECE and FILL in each role |
| `v6-rows-fail` | each malformed field, one a step (5): table n 0 and 1025, a reserved bit or byte, an entry outside the cache, len cut or long, an item type 0 and 4, RUN n 0, a code 1..31, opt bits 4–7 (bit 5 among them), a FILL w or h 0, a PIECE record that does not decode, ink outside the band (a glyph only the alphabet names among it: 5 with role 1, the same record taken with role 0), role 3, m 0 and 33, h1 with role 0, a missing alphabet with N ≥ 1; n − N = 0 (12) and 1 (taken, every step); a RETARGET of a ROWS instance (12) |
| `v6-rows-cap` | a ROWS program just under and just over the cap (12), m 32 rows of 255 large glyphs; pairs where a PIECE, a FILL, the role's alphabet, a plain row past an end (it adds nothing) and RING m > n (a row counted at each row it names) decide the cap |
| `v6-rows-close` | a cache write that meets a record, a glyph, a font and the alphabet of an open ROWS instance (each closes it); one that misses all |
| `v6-rows-bound` | a bound three-track pan (rows above, rows below, the band with two looks through kind 3) fired mid-list and across both RING wraps, the COMMIT and a DISCARD; a SET with role bits out of range; a SET whose aux1 comes from a parameter (pref 17: m = 0 there, 5); rows that carry a PIECE record, which a fire's walk reads as §8.5 says (its record in the read range, its term in the budget) — PIECE records are not counted by the phone's offline walk bound (C3 decisions AF, `Motion.kt` 66–69; for ROWS, D26: the glyph bytes of every RUN of a table a parameter may name); the firmware has no such bound, its one bound on a walk being §7.12's cap. **OPEN** (D26's "the walk-bound vector"): this vector, whose table a parameter names whole, the table that offline bound counts; or `v6-rows-cap`, the one at the cap, where a PIECE pair already decides it, so it gains nothing |
| `v6-rows-box` | the same play with and without `box` (opt bit 3): a leaving row (role 1) over an arriving one (role 2) at the same place, their first rows one apart (the pan's), every step from 0 to n, an odd N ≥ 3 (each box ends at h, where its place's arriving noise starts); a glyph whose noise is wider than its advance; a kerned pair (an overlap a later box covers, and an advance ≤ 0, no box); code 32 in the row and a noise code 32 (box by phase); a row partly outside the area; a PIECE and a FILL in role 1 (no box); `box` with role 0 and with role 2 (5); a pair just under and just over the cap decided by the box's term (12) |
| `v6-rows-place` | one schedule a place (§8.5): one program, the arriving track (role 2, level-0 backdrop) and the leaving track (role 1, backdrop none) over one area, with equal seeds, n, N (odd) and origin and first rows that differ (on a RING table, one of them wrapping); two bands whose two rows differ in length both ways and in pens (other advances, a kerned pair), and a code 32 against a glyph; every step from 0 to n, without and with `box`; then each segment alone over the area (role 1 with no role 2, and the reverse). A `same` pair as `v6-rows-pic`'s: one band whose two rows are rows one apart of one table, first row other than 0 (so a key by table index differs from c), in one font, with equal pens and glyph y, a glyph at every place, and every glyph the codes and the alphabet name no wider than the narrowest advance, against a kind-0 cell list of the same glyphs (old the leaving code, new the arriving one, fill none, levels 15, the same seed, n, N and alphabet: at band 0 κ is the cell's c) — equal answers at every step, so the runner checks the key and that no step shows neither; a half that runs long draws the same pixels at equal pens, so h is the C against the model (the other bands, `v6-rows-box`). A second `same` pair shows h on the leaving half: role 1 alone against kind-0 cells of n − ⌊N/2⌋ steps and noise ⌈N/2⌉, new 32, no motion, lvl0 = lvl1, the rest as the first pair's (n − N is unchanged, so s and the noise are equal) — equal answers at every step |
| `v6-pulse-play` | its first engine message is a PULSE (the host pin checks it); a two-beat schedule played by wakes on and off the grid, a late wake that skips grid points, the post rule's E, the end's restore and `B`; a PULSE inside a batch; a dip at `brightness` 100 played through its end (`B`: its levels, then 100 once), and one at 2 that posts nothing; `W` with a schedule and a drawing instance; a swell at 90 that asks for more than 100 (the ceiling: 100 once, then down) and the same at 100 (nothing posted); a dip at a stored 1 (the floor: 2, then 1); the limits played: 256 beats from t0 −65,536, woken in the 192nd, the last and at the end, and two beats of period 1,048,576 from t0 65,536 |
| `v6-pulse-replace` | a PULSE that replaces a schedule mid-swell; count 0 mid-swell (the restore at the next wake); a `brightness` change mid-swell followed; a `brightness` equal to the posted level, so that the end posts nothing and the mark clears (a later change posts nothing) |
| `v6-pulse-release` | a lapse noticed by a message (a FILL; a PULSE, refused 3), FB_RELEASE, a fresh acquire, mode 11: each ends the schedule, and the wake it gives posts the restore once with the flags clear; a renewal and a page rebuild's live keyframe mid-schedule end nothing (it plays on) |
| `v6-pulse-fail` | length short and long (1), ENGINE clear and PULSE clear (15), each value at its limit and one past (12: depth 0 among them, and the end bound at 90,000 and 90,001), count 0 with every other field out of range (taken), sub 9 in a self-test step (8), a FLAGS_SET of bit 7 without the lease (status 3); mid-schedule two refused PULSEs, one by a value (12) and one by its length (1), and a disarm: none changes it (it plays on) |
| `v6-pulse-ahead` | t0 on both sides of the handling, the phone's swell (attack 32, decay 192) on a period of no whole number of ticks (157,627): a first beat named ahead with nothing running (no level before T0); the next stretch naming the beat whose swell has ended (t0 < 0: not played again); a t0 > 0 that replaces a schedule mid-swell (b until its T0, then a dip); a count 0 before a schedule's T0 (nothing plays); a schedule that lands after some of its beats, and one wholly past at its handling |
| `v6-rows-ask` | an ask's rows bound as list 3 (§8.9 "An ask's rows"): slot 0, entries 3 and 4, the report-only tap 5, over four lines at pitch 20, three rows (the last two lines tall); one program for both entries, a level-0 backdrop and every rest line with one ROWS segment inside it, of one row (the cursor's, at its item table's y); fires down to the last row, an edge past it, back up, an edge past the first; a COMMIT adopts a drawn fire, a DISCARD names a row; written by `make_vectors.py` |
| `v6-pan-page-352` | a scrolled body bound as a list (§7.11 "A document", §8.9 "A document on text rows"): list 1 in slot 0, entries 3 and 4 stepping the top line, one track and one ROWS segment of the visible lines plus a step's over a level-0 backdrop; a page at 352; features `0x3dff`, `0x11fdff`, `0x13fdff`; no writer for the eight `v6-pan-*` inputs is in the tree |
| `v6-pan-pane-480` | the same: a pane at 480 |
| `v6-pan-fig-under-480` | the same: a figure just under the step budget |
| `v6-pan-fig-over-480` | the same: a figure just over the step budget |
| `v6-pan-edge-352` | the same: the staged ends |
| `v6-pan-rebase-352` | the same: a rebase on a plain table |
| `v6-pan-ring-352` | the same: a rebase on a RING table |
| `v6-pan-live-480` | the same: a live pane |
| `v6-doc-reader-text-352` | a scrolled document as the shell stages and binds it (§7.11 "A document", §8.9 "A document on text rows"): Reader's text at 352, `Trails` off — the session's staging (the row table, the face block, a record a line, the pan slots) and its rebase where the top line is set to the act's place (the entries withdrawn, the moved rows written in place, offered again under a new mark; the rebase a notch reaches while the list is bound is not played), a notch down, a burst of two whose second meets the document's end while the first draws (the edge, outcome 1), two notches up, each COMMIT and SETTLE; inputs recorded from the real shell and Reader over a book of test text (`DocShipVectorsTest`), features `0x3dff`, `0x11fdff`, `0x13fdff` |
| `v6-doc-reader-fig-352` | the same with a figure (§8.9): the rebase stopped at the figure's lines while they are undecoded, then a new staging with the decoded lines as PIECEs of the painted lines, the picture's records in the face block; two notches that bring it into view and two that take it out |
| `v6-doc-tmux-hist-352` | Tmux's history at his 18-px line (14 shown, 5 a notch): the first notch up drawn on the live pane's staging, the PC's lines joining (the history's own staging, written in the act: its lines less the last, the end hook), a notch up, a notch down, and the notch that meets the live edge (outcome 1) |
| `v6-doc-tmux-live-352` | Tmux's live pane as a document: a quiet pane's staging written and bound, its first notch up drawn from it, a capture while the pane is held in the history (nothing sent), the notch back to the frozen end taken by the glasses and ended by the phone's next batch before a step is drawn (outcome 1: a DISCARD, the entries cleared, the phone's frame of the newer capture, which is unbound), and the staging of the newer capture once quiet |
The differential fuzz (`firmware/fuzz_vectors.py`) gains ROWS records and PULSE messages; the host differential
compares ROWS with kind-0 cells of the same glyphs at level 15 — at rest, and for the two roles over one band of equal
pens at every step (`v6-rows-place`'s pair) — and the new walk with C3's. §8.6's gate byte is held
by both harnesses: the gate's failing branch is a host pin, not a vector, and so is the generation's retry (a host
door makes the first read odd, then the two reads differ). Telemetry 42 and 43 are pinned by a host test (no vector
key holds telemetry). A PULSE as a boot's first engine message makes the flags and the thread (`engos`); with
`engnull` 1 or 2 it is refused 11 and changes no schedule (with 2 the flags it made are kept), and the next PULSE
makes what is missing — a host pin, as a PLAY's (`host/test_damage_ext.py` 246–253); no vector key sees the thread.

**The next image's files.** `scale`'s five, `v7-rows-scale*`, are filled by the fork's build with features `0x61ffdff`, and
its later build answers alike (measured on the PC's host harness, not on the glasses); BEATS' five, `v8-beats-*`, are
filled by the fork's build too; the ship acts are not recorded. Each carries `[0x61ffdff]` alone, the word of the first build that
holds its piece, but for the two refusal-only files, which list the words of the builds without the bit and are not run
on a build with it. Later words join these lists, and the new word joins the earlier files', in a pass of its own, every
expectation coming back byte-identical. They need no new harness op or key (`brightness` and `B` serve).
| vector | what it exercises |
|---|---|
| `v8-beats-play` | three beats at uneven gaps with unlike depths and both signs; wakes on and off the grid, at a start, at a peak, between swells and at the end, and one late enough to miss a whole swell; a first start above 0; `brightness` 100 and 2; in a batch with a fill; `W` beside a drawing instance; the phone's own form (t0 < 0, attack 32, decay 192) |
| `v8-beats-replace` | a BEATS over a PULSE and a PULSE over a BEATS, each mid-swell; a BEATS over a BEATS; sub 9's count 0 over a BEATS; the stock byte changed mid-swell |
| `v8-beats-release` | each release point of §5.6 mid-swell; a disarm, a renewal and a live keyframe, which end nothing |
| `v8-beats-fail` | length 11, one byte short, one long, and a count that does not match the length (1); 12 B with count 0, and count 257 in its 1,040 B (12); count 256 (taken); every other value at its limit (taken) and one past it (12): t0, the byte at 9, decay 0, a gap of 342 and of 341, a gap of attack + decay above 342 and one tick less, the last word's depth 0, 25 and 26, the end at 90,000 and 90,001; a first start of 1 (taken); flag bit 7 clear (15) |
| `v8-beats-none` | refusal only: sub 10 on the builds without bit 26 (1); sub 10 in a 3-byte message there (12, as every unknown sub, R1.8; a build with bit 26 answers its length, 1) |
| `v7-rows-scale` | every anchor; P even and odd; H at 0, at 1, at P and rising; an ease that overshoots with every H inside 0..P; RUN, PIECE and FILL, a level-0 FILL among them; ink outside the box; a row partly outside the area; a WAIT before a segment with w0 = 0, and its hold after the segment's end (Crush's fifth track); RING and plain tables; a per-lens track; every step, and steps folded |
| `v7-rows-scale-pic` | a scaled row beside the picture of the same row's box DRAWn with the same h0, h1 and anchor, at heights of 1 and more (§6.6): equal CRCs at every step, a `same` pair as `v6-rows-pic`'s |
| `v7-rows-scale-order` | each refusal of §8.5's list, one a step, with its status; a row that names nothing with H above P (12) |
| `v7-rows-scale-c5f` | refusal only: opt bit 0 with fields a bit-25 build takes, on the builds without the bit (5) |
| `v7-rows-scale-budget` | the map's term: four programs of exactly 8,000,000 taken, each beside one refused (12) — one unit over with P below the area's height, and with P above it; 128 over, the taken row at its whole pitch with the option on (the whole term); 1,808 over, the taken row past a plain table's end on a RING table instead (the term and that row's items) |
| ship acts of Crush on text rows | a window's Crush at 352 and 480, down and up, with a wrap; inputs recorded from the shell |

`v6-rows-fail`'s step with opt bit 0 has w0 = w1 = 0 and keeps its answer, 5, on a build with `scale` (§8.5's sixth
refusal). The differential fuzz gains both, each under a switch of its own (`scale`'s: `fuzz_vectors.py --c5r`), every older
switch's output byte-identical: random P, heights, anchors and eases, with `scale` at H = P equal to plain ROWS; beat lists at every limit, cut, long and
mismatched with their count, and the two forms replacing each other. Host pins: the gate's failing branch under a BEATS,
the torn read across the beat words, telemetry 42 and 43, and a BEATS as a boot's first engine message (it makes the
thread).

### 8.11 The failure envelope (`FORK.md` §3.8: a clears · b releases · c keyed on · d who else · e read once · f siblings)

| piece | a | b | c | d | e | f |
|---|---|---|---|---|---|---|
| ROWS' walk results (records, lengths and fonts found at the walk, used for the instance's life) | instance close; every release point; a reset; a page rebuild's warmup keyframe (it closes every instance) | no wait | the instance (slot, tag, ordinal) and its read range: a write that meets it closes first (§5.6) | the ui_task writes (12, 19, 25) and walks under the engine word; the display task paints under its claim; LEFT runs the same code and cannot report | each step reads a table entry and a record header once a row; a write closes first | kind 0's walk and paint, a fire's re-walk, COMMIT's judge of C, SET's field check, the budget, MotionSim's twin, the fuzz generator |
| the cull | no state | — | the record's band, held to its items at the walk | — | — | kind 0 and RAIN (they cull nothing; unchanged) |
| the roles' schedule and `box` | no state (seed, κ, t; the role, opt bit 3, the record): κ's two parts are the paint's own row index and code count | — | the place — the band's index in the segment and the glyph's ordinal in its row — never the table index; two segments share a place's schedule only through equal parameters the phone sets (§8.9) | the display task paints the two tracks one after the other under its claim; neither reads the other | — | kind 0's H2/H3, its three phases and its box fill; the bit's refusal beside every opt bit's (§7.2) |
| bit 12, and the EFFECTS gate on version 2 | flag bit 6 clears at every release point | — | the build's capability | the settings task (FLAGS_SET) against the image lane: a disarm closes nothing (§7.9) | — | every C3 verb's gate |
| Pulse's schedule (a lens) and its generation byte | count 0; every release point (FB_RELEASE; a fresh acquire; mode 11; a lapse when a message notices it); a reset. Past its last swell it is read as ended (derived at each wake; nothing records it). Kept over a renewal, a page rebuild with the lease held and a disarm | no firmware wait: its due time is pacing; a lost PULSE is replaced whole by the next stretch's; a torn read is due again 32 ticks later | this lens's tick at handling (T0, signed differences); the end bound keeps a schedule inside one lease period | two writers, serialized by the engine word: the PULSE handling (the ui_task, holding it) and a release point's clear (`damage_engine_decide`'s ending branch, in its masked section or at the holder's settlement); one reader, the engine thread, which never takes the word; LEFT plays its own copy | copied once a wake between two reads of the generation; a copy whose first read was odd or whose two reads differ is not used | the slots' hand-off (fields read one by one, a torn read one wake: not this one's), `damage_engine_decide`'s other stores, every release point, both lenses, MotionSim's twin, the fuzz generator, the hold-back |
| the swelled mark, the last posted level and Pulse's due time | the mark: a post of b (the restore, or a level back at base), or an evaluation with L = E = b; the due time: each wake computes it (none from boot until a wake first evaluates a schedule; a PULSE that replaces a schedule, a count 0 and a release point leave the last wake's due time until the wake they give) | the restore is the post rule at a wake with nothing under way (L = b); while the gate fails the panel is down or going down and its next INIT sets b (§8.6): no retry, the mark stays set until the next evaluation | the stock byte read at each wake, never a copy | one writer, the engine thread; a PULSE and a release point write only the schedule and give the wake. The settings task's and the ALS's own type-4 posts share the one FIFO queue: the last post wins, and the next wake whose L differs, or the restore, converges — but for a restore whose put lands after a stock write that came between its read of b and its put: it waits for the next brightness write | the byte and the gate read once a wake | every stock brightness writer (`0x0046C1C8`, the ALS, boot); none reads Pulse's state; Pulse writes neither the stock byte nor storage (I, §8.3) |
| the stock post's own put | the stock's: 1,000 ticks | Pulse adds no wait; the engine thread's wake is late by that put at most | — | the display task drains the queue | — | the engine thread's own puts (§5.2) |
| PULSE's validation, flag bit 7 | no state; bit 7 clears at every release point | — | — | the settings task's FLAGS_SET against the image lane: a disarm ends nothing | read once a message | every field-range refusal (12); EFFECTS' and BIND's flag rules; a PLAY's start of the thread (11) |
| telemetry 42, 43 | never (kept over releases, as 34, 37, 41) | — | this lens's posts | written by the engine thread, read by the settings task without the word | read once a telemetry read | telemetry 40, 41 |
| **phone:** the resident-list map | every release point and session start (the cache is freed), a process restart: re-staged in the background, the front list first | a lost write: field 17 does not count it, the list is not offered; the pacing tick asks again | session generation and cache size | the shell loop only | the offer reads it once | Main's region, the wheel's block, the atlas, transitions' writes, the window-list space |
| **phone:** the face block | as the map | a lost append: the list that needs the glyph is not offered until proved | (face, code), session generation | loop only | — | the atlas, Matrix's noise font |
| **phone:** a cache write over an open ROWS instance | as the map | held while it meets an open ROWS instance's read range (the whole interval); lost: re-sent by the stage check | (list, row, slot generation) | loop only | one read of what may still draw | Main's restage, the window list's re-stage |
| **phone:** Pulse's stretch chain and the row | session start: nothing sent until the player plays with the row on, stage 7 in force and Brightness not `auto`; a process restart leaves the glasses' schedule to run its count (≤ 90 s, §8.6) | the next stretch re-sends | (track, stretch index); the last swell's start by the phone's clock alone (a whole swell's: no stretch begins inside one), kept across them (a stop pulls it back to its count 0's handling; a session start and a stretch not sent, to then) | the shell loop only | — | the bar's and Scope's chains and their end events (`MUSIC.md` §14.2) |
| `scale`'s draw (modeled on the phone) | no state: a function of the segment, the table, the record and t; a close, a lapse or a keyframe leaves nothing of it | no wait | — | the display task under the engine word, as every ROWS step; each lens computes H and ρ alike | H once a step | §6.6's map (DRAW's height), Drum's row map (§14.7), the unscaled ROWS writer |
| BEATS' words and the schedule's form (modeled on the phone) | as Pulse's schedule above: sub 9's count 0, every release point, a reset, a replacing schedule of either form; kept over a renewal, a page rebuild and a disarm | no firmware wait; a lost message is replaced whole by the next stretch's; a torn read is due again 32 ticks later | T0, signed differences; the end bound keeps the schedule inside one lease period; the form is written with the fields, so no read pairs one form's count with the other's words | writers: the handling (the ui_task, holding the word) and a release point's clear; one reader, the engine thread, which never takes the word; LEFT plays its own copy and cannot report | the fields and the words used, between the two reads of the generation; the stock byte and the gate once a wake | sub 9's handling, clear, wake and plan; the no-present and stale-mark exemptions; MotionSim's twin; the vector and fuzz generators; the hold-back |
| **phone:** Crush in the pan slots, and its two ease tables (contract, not built) | the staging's own life; a session start stages again | a pan not acknowledged: the list's rule keeps the phone drawing, as for every pan | the staging's key, which gains what bit 25 changes: the slot's size | LEFT walks the same bytes | the bit once a staging, from the link's capabilities | every effect that plays on text rows, §14's four among them |
| **phone:** what plays for Crush (contract, not built) | computed, not kept | — | the asked effect, the list's form, the bit in force | the shell loop only | once a build of the rows or the note | the journal's note, the Global row's words, the app row's default, the PC's page, Main's answer |
| **phone:** a change between Crush and another effect on a bound text-row list (contract, not built) | the re-make's own rule: the pans, then their proof | the re-make is asked again on the poll | the staging in force | the shell loop only | once a poll | the records' rule and the re-make of every other effect |
| **phone:** BEATS' list and `Pulse follows` (contract, not built) | a session start, another track, a seek or a stop ends the run as PULSE's; the beats' strengths go with the track's data | a stretch not sent clears the run and the next one goes; a lost count 0 costs at most one stretch | (track, place, the row's depth, what plays); the strengths are made once a track | the shell loop alone; Music offers its beats to it | the features word and the flags once a step: a stretch is wholly PULSE or wholly BEATS | PULSE's gate, its held tail, its count 0, the message's length by sub, the journal's note |

C4 adds no timeout, no allocation and no new call site, nor do `scale` and BEATS. Every refusal is a 114 outcome 2 with
its reason, as now.

### 8.12 Not in this contract; what stays free

**Not built:** the firmware clock, the VALUE item, CHROME and every firmware chrome cell (§8.1); Flip on
text rows (it stays on pictures, §8.9) and a horizontal scale of a row; a `scale` (§8.5) with a role, with m above 1,
above the pitch or with rows averaged; accents by one PULSE a beat on a build without BEATS; a box in role 2; a role
that reads its partner (a glyph with no partner runs its own half of
the schedule; its whole noise would need the other row); a horizontal cull; an inverse bit on a row item; RETARGET of a ROWS
instance; a per-verb step field (field 9 per instance is the speed gate); Pulse over auto brightness, and any
arbitration with the ALS; Pulse writes deduplicated on the panel's own (lum, current) pair; a Pulse stop on a disarm; a
lease check on the engine thread (the end bound replaces it, §8.6); any 3-a-second rule beyond the validation; the
brightness byte written by Pulse; an RTC read. **Free after C4:** DamageCaps bits 14 and up (bit 9
still out); flag bits 8–14; telemetry fields 44 and up; ladder stage 8; mode-26 subs 10 and up (6 and 7 only with a
re-cut of the vectors that pin them, §8.3); row item types 4 and up; GLYPHS kinds 3 and up.
**§12 takes** (2026-12-01): DamageCaps bits 14–17, verbs 7 and 8, PIECES model 3, `src` 0x10 and 0x11 with the ramp
byte on the in-place verbs and BURN, SHRINK opt bits 0 and 1; no flag bit, telemetry field, reason or ladder stage.
**§13 takes** (2026-12-01): DamageCaps bits 18 and 19 (a build with both on the second image's word reports `0x1ffdff`, §13.10), verbs 9 and 10; no flag bit, telemetry field, reason or ladder stage.
**§14 takes** (2026-12-01): DamageCaps bits 20–24 (the build that adds bits 21–24 has bits 25 and 26 as well and reports
`0x7fffdff`), backdrop 0x22 with the track
header's reserved byte under it, ROWS opt bits 2, 4, 5 and 6 with their h1, w0 and w1 fields (the Dust scroll sets opt bit 7 as C4 gave it, §8.4's
tag mix); no flag bit, telemetry field, reason or ladder stage.
**`scale` (§8.5) and BEATS (§8.6), both modeled on the phone, take:** DamageCaps bits 25 and 26, ROWS opt bit 0 with the
segment's w0, w1 and anchor, mode-26 sub 10; no flag bit, telemetry field, reason or ladder stage. **Free after all of
these:** DamageCaps bits 27 and up (bit 9 still out); ROWS opt bit 1; mode-26 subs 11 and up (6 and 7 as above).

## 12. Reshaping, fire and shards (contract 2026-12-01, the animations' first engine family; bits 14–17 built, modeled on the phone and flashed on both lenses 2026-12-20 (features `0x13fdff`), played as Melt, Wobble, Fire, Squeeze-pop and Shatter)

§12 is the contract for the first engine family of the animations Adam ruled on 2026-11-30 (`private/build087/decisions.md`
D23, D25, D28; the design `private/build087/ANIM-B1-spec.md` §1–§2.5 and `ANIM-A-spec.md` §2.3): Melt, Wobble, Fire,
Shatter and Squeeze-pop whole. It adds two verbs — **FLOW** (7: the picture's lines moved along one axis by a profile)
and **BURN** (8: a fire front rising from the bottom) — and extends three of C3's pieces: the **vacated part** of an
in-place verb may show the new screen (`src` 0x10 at rest, 0x11 attached, with a ramp up from black); **SHRINK** gains a
carry, a row profile and a quiver, and writes its columns through a column map (the same pixels); **PIECES** gains model
3, the fall, with slanted cuts, edge lines and a stagger by band on layer old. One rule of §7.2 widens: a later track may
meet a moving in-place track when it **waits out the move** (§12.8). Every piece is a version-2 verb of an OWN program,
gated by EFFECTS as C3's are: four capability bits (14–17), no flag bit, telemetry field, reason or ladder stage, no new
call site, thread, allocation or kept state. Grades as §7: **V-src** read in the fork's C (`private/wt/cfw-c4`, branch
`c4` at `958075f`), **I** inferred or modeled; nothing here is measured but §12.15's model 3 row. §12.12's examples are not normative bytes.

### 12.1 What §12 carries, and the facts it stands on

| piece | what it is | capability | where |
|---|---|---|---|
| the vacated part's new screen; the line profile; FLOW; the later track that waits out the move | `src` 0x10 / 0x11 and the ramp on SHRINK, PIECES layer old and FLOW; a profile record; verb 7; §7.2's later-track rule widened | bit 14 | §12.2–§12.4, §12.8 |
| the squeeze | SHRINK's carry, row profile and quiver | bit 15 (needs 14) | §12.5 |
| the column-map path | SHRINK's columns two pixels a byte | none: the same pixels | §12.5 |
| BURN | verb 8 | bit 16 (needs 14) | §12.6 |
| the fall | PIECES model 3 on both layers: cuts, edges, the stagger by band | bit 17 (needs 14) | §12.7 |

| fact | grade | where (the lines at `958075f`) |
|---|---|---|
| SHRINK writes a width-scaled row a pixel at a time (`damage_put_nibble`), each column tested against two drop marks rebuilt once a present; layer old and SHRINK fill every vacated pixel with `src`'s one level; their paint is called with the live shadow pointer in hand and passes it only to layer new | V-src | `damage_effects.c` 185–240, 242–250, 270–315, 317–335 |
| §7.2's later-track refusal is decided from the two tracks' boxes over both lenses, with no regard to their steps | V-src | `damage_effects.c` 395–424 (`damage_effects_track_ok`) |
| The call-scoped scratch (`eng_marks` 160 B on a build with §12 — 320 B at `958075f` —, `eng_rowbuf` 320 B, `eng_piece` 384 B) is used under the engine word by one draw at a time and outlives no call | V-src; the 160 B M (the target object, `ANIM-AF1X-built.md` §3) | `cfw_context.h` 495–530 |
| A transition's tracks start at column 0 and row 0 of the panel | V (Damage's code) | `Shell.kt` 9495 at the reading; now `ShellTransitions.kt`, `transitionAct` (`CLAIMS.md`, C4) |

### 12.2 The vacated part: `src` on the in-place verbs and on BURN

**`src`** (bit 14). On SHRINK, PIECES layer old, FLOW layer old (§12.4) and BURN (§12.6) `src` names what the **vacated
part** shows — the pixels the verb paints that hold none of the moved picture (§7.4's and §7.5's "otherwise `src`";
BURN's part below the fire). Its low byte **v**: 0..15 a level, as C3; **0x10 `new` at rest** — the live shadow's pixel at
the same place (§7.3's source `new`: this lens's track area of the live shadow); **0x11 `new` attached** — the shadow's
pixel displaced with the moving edge, as each verb defines it (FLOW §12.4, SHRINK §12.5; on PIECES and BURN 0x11 is 12);
any other v: 12. Its high byte **r**: with a level, 0 (12 — C3's "0..15, 12" unchanged); with 0x10 or 0x11, **the
ramp's steps**, 0 .. n with n the segment's steps after substitution (12 past n). A vacated pixel whose source value is s
(s = 0 where its source lies outside the track's area) is drawn at the segment's local step j as s when r = 0 or j ≥ r,
else as `make_lut(ρ)`[s] with **ρ = ⌊15·j / r⌋** (§2's v1 LUT, as PIECES layer new's ramp): the new screen comes up
from black over r steps and is at full level from step r on — so at the segment's end, and so at LAND. The vacate never
passes through G (§7.4), whatever v; j is §5.4's (0 before the segment, n after it).

**It reads nothing of the base.** Every vacated pixel at step k is computed from the shadow (or the level) at step k, and
no pixel vacated at step b is read as moved picture at a later step: each verb's moved picture at k comes only from its
moved picture at b (§12.4, §12.5, §12.7). So a fold needs no rule beyond §7.2's, and a phone frame written under the in
half shows in the vacated part at the in half's next step (§7.11). The vacate reads `new` only in OWN programs, where
every in-place track and BURN already run; the phone names 0x10 and 0x11 only in in halves (§12.11). With no shadow
published the source reads 0 — a state no owner meets (§7.3: every owner ends before the pointer is withdrawn).

### 12.3 The line profile

A record at an off4 (bit 14): `n u8 (1..128) · 0 u8 · P[n] u16` (each 0..4095), 2 + 2n bytes, padded to 4 B (the padding is
not read and not in the read range); n out of range, the reserved byte not 0, an entry above 4095, or the record not
inside the cache: 5 (the walk's, at the record). It is spread over the **NL lines** its verb names (FLOW §12.4; SHRINK the
area's rows; BURN its column pairs): line λ (0 .. NL − 1) takes **P(λ) = P[0]** when n = 1 or NL = 1; otherwise, with
u = λ·(n − 1), i = u / (NL − 1) and ν = u mod (NL − 1) (u32), P(λ) = P[n − 1] when i = n − 1, else
**⌊(P[i]·(NL − 1 − ν) + P[i + 1]·ν) / (NL − 1)⌋** (u32) — linear between entries, the first on line 0 and the last on
line NL − 1. It is in the instance's read range (a cache write that meets it closes the instance, §5.6), is walked once
at the walk that opens the instance, and is evaluated once a line a step. A flat profile is n = 1.

### 12.4 FLOW (verb 7)

**The segment** (bit 14; without it verb 7 is 5). Kinds **0 old** (in place, §7.2's list gains it) and **4 new** (draws
the shadow); any other kind 5. It uses kind, `src` (kind 0 the vacate, §12.2; kind 4: 0, else 12), ease and table, lvl0,
lvl1, **h1** (the line profile's off4, always named), **w0, w1** (read as s16: the factor's ends f0, f1 in 1/4096) and
**aux0** (bit 0 the **axis**: 0 **V**, the lines are column pairs moving down; 1 **H**, the lines are rows moving
sideways; bits 1–15 zero, 5); every other field 0 (5); no opt bit (5). FLOW runs only in an OWN program (5 at a SET, a
fire, a COMMIT, a PLAY and a PLAY-AFTER, as PIECES kind 0). Kind 0 moves pixels (§7.2) unless f1 = f0.

**Lines.** Axis V: the area's columns paired from its left edge, **λ = (x − l) >> 1**, NL = (Wa + 1) >> 1 (the last line
one pixel wide when Wa is odd); every rect's left edge must be even (12), so a line is a framebuffer byte, except the
last line of an odd Wa: one pixel, written as a nibble; the pixel past the area is not written. Axis H:
**λ = y − t**, NL = Ha. **The offset** at local step j (e = E[j]): **F = f0 + (((f1 − f0)·e + 2048) >> 12)**, then
**O_λ = (P(λ)·F) >> 12** (every product as §7.2: 32-bit, wrapping, `>>` arithmetic).

**Kind 0 (layer old; axis V only — axis H is 12).** f0 ≥ 0 and f1 ≥ f0 (12); with §7.2's non-decreasing ease (5) O_λ
never falls (P ≤ 4095 and F ≤ 32,767: no product wraps). With **Ō_λ = min(O_λ, Ha)**, line λ's picture is the area's first
Ha − Ō_λ rows of that line moved down by Ō_λ: it occupies rows [t + Ō_λ, t + Ha). At instance step 0 the base is at
F = f0 (j = 0): **f0 > 0 states that the base already holds the lines moved by O at f0** — the in half that carries an out
half on (§12.11). From base step b to step k, with **Δ_λ = Ō_λ(k) − Ō_λ(b)** ≥ 0, every pixel (x, Y) of the area becomes:
- when Y ≥ t + Ō_λ(k): **G(b → k)** (§7.4) of the base pixel (x, Y − Δ_λ) — a row at or above Y, inside the line's
  picture at b;
- otherwise the vacate (§12.2): v a level; 0x10 the shadow's (x, Y); **0x11 the shadow's (x, Y + Ha − Ō_λ(k))** — the new
  screen's bottom edge on the line's moving top edge, and at Ō_λ = Ha the shadow at rest.
lvl0 and lvl1 feed G as PIECES layer old's (every eased level 0..15, 12; L_0 = 15). *(Informative: each line's rows
bottom-up read only rows at or above the one written, so no row buffer is needed; both pixels of a byte move alike, and
the last line of an odd Wa is a nibble.)*

**Kind 4 (layer new; axis V or H).** Over the track's backdrop, the shadow's lines drawn displaced by O_λ through
`make_lut(lvl(t))` (lvl eased lvl0 → lvl1): axis V, the pixel (x, Y) takes the shadow's (x, Y − O_λ); axis H, (X, y)
takes (X − O_λ, y); a pixel whose source lies outside the area is not drawn (the backdrop shows). F may take any value (a
table may leave 0..4096, §5.4), so the lines sway both ways. Every rect's left edge even with axis V (12). Stateless.

**Read range:** the program, its table and the profile. **Cost (I):** kind 0 one pass over the area (moved pixels through
G's byte table, vacated ones a fill, a copy or the ramp's table), ≈ 2.0–2.5 ms a step on the copy form and 8.8–11.7 ms on
the phone's fit form at 352–480 (`ANIM-B1-spec.md` §2.1); kind 4 as PIECES layer new, 1–2 ms. Each line's offsets at b
and k are computed once a step, as the line is reached, with no scratch (§12.15).

### 12.5 SHRINK: the carry, the row profile, the quiver; the column-map path

**On a bit-15 build** SHRINK takes opt bits 0 and 1 and the fields aux0 and dxL; with them 0 it is §7.5's exactly.
- **The carry (opt bit 0).** At instance step 0 the size is the segment's own at j = 0 — w0 on a scaled width, h0 on a
  scaled height, the area's on an unscaled axis — in place of (Wa, Ha): the base already holds the picture at that size
  (the in half that carries an out half's squeeze on).
- **The row profile (opt bit 1).** aux0 names a line profile (§12.3; its lines the area's rows, NL = Ha; without bit 1
  aux0 is 0, 5); the width scaled and the height unscaled (12). Row r (0 .. Ha − 1) is **W_r = min(Wa, W + ((W·P(r) +
  2048) >> 12))** wide, W the segment's width at the step (§7.5; at instance step 0 the carry's or Wa): a row with
  P(r) = 0 follows W, a larger P(r) resists in proportion to W, and every W_r reaches 0 with W. W_r never grows while W
  falls (P(r) ≥ 0), so §7.5's nested drop order holds row by row. From base step b to step k row r is §7.5's columns at
  the widths W_r(b) and W_r(k) — its kept columns the first W_r of the drop order for Wa, placed by the horizontal anchor
  — and every other pixel of the row is the vacate. Without a profile every row is W: §7.5.
- **0x11 attached** (bit 14; on SHRINK exactly one axis scaled and its anchor 0 or 2, else 12). The vacated pixel shows
  the shadow displaced away from the anchor by the kept size and the quiver J: width, anchor left the shadow's
  (X − A_r, y), anchor right (X + A_r, y), **A_r = W_r(k) + J**; height, anchor top (x, Y − A), bottom (x, Y + A),
  A = H(k) + J. The new screen's edge rides the kept picture's edge, and with a profile it bows with it. A source outside
  the area reads 0.
- **The quiver J** (dxL, 0..63, 12; not 0 only with 0x11, 12; dxR 0 on a per-lens track, 12). At an instance step inside
  the segment's own steps (local step j, 1 ≤ j ≤ n) where E[j] = E[j − 1], with c the count of consecutive such steps
  ending at j (counted back while E[i] = E[i − 1], i ≥ 1), **J = dxL when c is odd, else 0**; at every other step 0. So a
  flat run of the table — a hold — shakes the new screen's edge back and forth while the kept picture holds; the gap it
  opens reads 0. The phone places flat runs only at a hold (§12.12, Squeeze-pop).

**The column-map path (no capability: the same pixels).** A SHRINK whose width scales writes its kept columns two pixels
a byte: the drop order's position of every column index (a 640-entry table in the scratch, §12.15) is built once a
track a present, each destination row is one pass over its columns that pairs the c-th kept column at W_r(k) with its
place at W_r(b), and each destination byte is assembled from its two source nibbles through G's 16-entry table, a nibble
only at an odd edge. Its pixels are §7.5's (and the profile's above) by definition. **How the vectors prove it:** the
fork's runner runs every `v5-shrink` vector, Warp's out half and `v7-shrink-path` twice — today's pixel-at-a-time writer
forced by a host door, then the column map — and both must equal the filled expectation (the v5 ones byte-identical to
C3's), as §7.12's fast path is proven; a host differential compares the two writers on §7.5's inputs: random areas (odd
and even l and Wa), anchors, sizes and levels — no profile, carry, 0x11 or quiver. `v7-shrink-profile` runs once, on the
column map. The pixel-at-a-time writer stays only under the host build. The budget's term does not change (§12.9): the step gets
faster, the bound stays. Warp's out half gains by it (I: its worst step ≈ 36–49 ms today, ≈ 10–24 ms on the map at
352–480, `ANIM-B1-spec.md` §0 item 4; field 34 decides).

### 12.6 BURN (verb 8)

**The segment** (bit 16; without it verb 8 is 5): kind 0 (else 5). It uses `src` (what lies below the fire, §12.2's form:
a level, or 0x10 with its ramp; 0x11 is 12), **y** (H0, the burnt height at j = 0; ≥ 0, 12), **dy** (D, the rise; ≥ 0,
12), **h0** (the seed σ, §7.2; opt bit 7 mixes the tag), **h1** (the ragged edge: a line profile, §12.3, over the column
pairs), **w0** (bits 0–3 the hot level, 4–7 the tip level, 8–11 the scorch level, 12–15 the ember level), **w1** (bits
0–7 the ember density, 8–11 the char level, 12–15 zero, 5), **aux0** (bits 0–7 **Tmax**, the tongues' bound; bits 8–15
**kw**, the knot spacing in column pairs), **aux1** (bits 0–7 **S**, the scorch rows; bits 8–15 **fl**, the flicker period
in steps); every other field 0 (5); opt bit 7 only (5). BURN runs only in an OWN program (5, as FLOW); its ease never
falls (5, at the walk, as an in-place track's); kw ≥ 1 when Tmax ≥ 1, and fl ≥ 1 (12); every rect's left edge even (12).
It is not in place: it reads no base.

**The paint.** Lines are column pairs, λ = (x − l) >> 1, NL = (Wa + 1) >> 1; rows count up from the area's bottom row,
d = t + Ha − 1 − Y. At local step j, with e = E[j] and **φ = ⌊j / fl⌋**:
- line λ's burnt height **h_λ = y + ((dy·e + 2048) >> 12) + R(λ)**, R the ragged edge's P(λ);
- the knots' tongues **T_κ = H3(σ, κ, φ) mod (Tmax + 1)** (§7.6's H3; κ ≥ 0), and line λ's
  **T_λ = (T_κ·(kw − ν) + T_(κ+1)·ν) / kw** with κ = λ / kw, ν = λ mod kw (u32); T_λ = 0 when Tmax = 0;
- the pixel (x, Y) of line λ is **below** when d < h_λ − S: the below source (§12.2); **scorch** when h_λ − S ≤ d < h_λ: the
  ember level when (H3(σ, 0x01000000 + ((Y − t) << 12) + λ, φ) & 0xFF) < the density, else the scorch level; **flame**
  when h_λ ≤ d < h_λ + T_λ: with u = d − h_λ, the level (hot·(T_λ − u) + tip·u) / T_λ (u32); **char** when
  h_λ + T_λ ≤ d < h_λ + Tmax: the char level; **above** when d ≥ h_λ + Tmax: **not painted** — the panel keeps what the
  instance found there (the old screen).
Every band is decided per line, so a pair takes one band; each band writes whole bytes, the below part copies or ramps
the shadow's pair, and the last line of an odd Wa is a nibble (the pixel past the area is not written). No product wraps
(dy ≤ 32,767, e ≤ 4,096).

**Folds and the none-backdrop rule.** h_λ never falls, so each line's painted part only grows, and every painted pixel is
a function of the program, its parameters, σ, the shadow and j: a present that folds draws what every step would have
left. §7.2's exception widens: in an OWN program a track whose segments are WAITs and exactly one REVEAL **or BURN**,
whose ease never falls, leaves its uncovered part to the panel's picture (two such segments in a track: 2). A later track
over a BURN track is §7.2's (it repaints what it painted, §7.11). **Read range:** the program, its table, the ragged edge.
**Cost (I):** the below part a fill, copy or ramp; the bands ≈ Wa·(S + Tmax) pixels two a byte, a hash a pair a row in the
scorch band and a division a pixel in the flame band: 11.3 / 14.3 ms a step at 352 / 480 on the fit form
(`ANIM-B1-spec.md` §2.4).

### 12.7 PIECES model 3: the fall

**Model 3** (aux1 & 3 = 3; bit 17; without it 5, as on C3). The grid gw × gh is §7.4's (aux0); band j is the rows
[y_j, y_(j+1)), y_j = t + ⌊j·h/gh⌋, its middle row m_j = (y_j + y_(j+1)) >> 1. The fields keep §7.4's meanings except:
**x** this lens's drift centre (xL / xR), **y** the cut offset bound **B** (0..255, 12), **dxL** the drift gain in 1/4096
(dxR 0 on a per-lens track, 12), **dy** the fall at factor 4096, **h1** bits 0–7 the slant bound **A** (1/256 px a row),
bits 8–11 the crack level, bits 12–15 the edge level (models 0–2 keep h1 0, 5), **aux1** bit 7 **edges**, bits 2–6 **m**,
the crack steps (0..31; 0 without bit 7, 5; models 0–2 keep bits 2–7 zero, 5), bits 8–15 the stagger **s**. Its products
are §7.2's.
- **The cuts.** Cut i (1 ≤ i ≤ gw − 1) of band j, key c = (j << 8) | i: slant **a = (H3(σ, c, 2) mod (2A + 1)) − A**,
  offset **o = (H3(σ, c, 3) mod (2B + 1)) − B** (σ the seed, §7.2); on home row y of the band
  **X_i(y) = l + ⌊i·w/gw⌋ + o + ((a·(y − m_j)) >> 8)**, clamped to [l, l + w]; X_0(y) = l, X_gw(y) = l + w, and for
  i = 1 .. gw − 1 in order X_i(y) := max(X_i(y), X_(i−1)(y)). Piece p = j·gw + i holds, on home row y, the columns
  **[X_i(y), X_(i+1)(y))** (possibly none): each row of a band is cut into its pieces exactly, the cuts slanted, offset
  and never crossing (trapezoids).
- **The band's step.** n' = steps − s ≥ 1 (12; §7.4's table rule reads n'); **δ_j = ⌊(gh − 1 − j)·s / (gh − 1)⌋** on layer
  old (the bottom band first), **⌊j·s / (gh − 1)⌋** on layer new (the top band first), 0 when gh = 1;
  **t_j = min(max(t − δ_j, 0), n')**, e the ease at t_j over n' steps, **f_j = f0 + (((f1 − f0)·e + 2048) >> 12)**. The
  pieces of a band move on one step. (On layer old a stagger is allowed with model 3 only; models 0–2 keep §7.4's 12.)
  On either layer a staggered table (ease 2) is read for the level as §7.4's layer new reads it: at min(t, n'), t the
  segment's local step, E[n'] = 4096 standing for every later step — the level and the values' level check alike.
- **The move.** **Dy_j = (dy·f_j + 2048) >> 12** for the whole band; **Dx_p = ((cx_p − x)·((dxL·f_j + 2048) >> 12) + 2048)
  >> 12**, cx_p = l + ((⌊i·w/gw⌋ + ⌊(i + 1)·w/gw⌋) >> 1): the band falls as one and its pieces drift away from x in
  proportion to their distance.
- **Edges** (aux1 bit 7). The home edge pixels of piece p on home row y, where its columns there are not empty: its first
  column if i ≥ 1, its last if i ≤ gw − 2, and every column on the band's top row if j ≥ 1 and on its bottom row if
  j ≤ gh − 2 (the first column of i = 0, the last of i = gw − 1, the top row of band 0 and the bottom row of band gh − 1
  are no edge; a cut clamped to the border is one). Layer old draws them at a step where t_j ≥ 1, at the crack level while
  t_j < m, else at the edge level; layer new at every step, at the crack level while t_j > n' − m, else the edge level;
  never through G or the LUT. An edge pixel is the same home pixel at every step, so what an earlier step drew there is
  overwritten whenever its band draws edges: a fold equals every step.

**Layer old** (in place): f0 = 0, f1 ≥ 0, 0 ≤ dxL ≤ 4096, dy ≥ 0, x inside [l, l + w] on its lens (12) — so no product
wraps and Dy_j and |Dx_p| never fall. A lower band's t_j is never smaller than an upper one's, so it falls at least as far
and the bands' moved rows never meet; in a band Dx_p grows with cx_p, so drift only separates neighbours. From base step
b to step k every pixel q = (X, Y) of the area becomes: when Y lies in a band j's moved rows [y_j + Dy_j(k),
y_(j+1) + Dy_j(k)), X lies in the moved columns [X_i(y) + Dx_p(k), X_(i+1)(y) + Dx_p(k)) of a piece p of that band on its
home row y = Y − Dy_j(k), and the source (X − (Dx_p(k) − Dx_p(b)), Y − (Dy_j(k) − Dy_j(b))) lies in the area: the edge's
level when (X − Dx_p(k), y) is an edge pixel drawn at this step, else **G(b → k)** of the base pixel at the source;
otherwise the vacate (§12.2; its j is the segment's local step, not the band; 0x11 is 12). No accepted input puts q in
two pieces. *(Informative: rows bottom-up read only
rows at or above the one written; a row's pieces through the row buffer, as §7.4's.)*

**Layer new:** over the track's backdrop, pieces in index order, piece p's home pixels of the shadow drawn at their moved
places through `make_lut(lvl(t))`, clipped to the area (opt bit 4 as §7.4), its edges after it; f0, f1, dxL, dy any.
Layer new is in no designed effect; it stays in the contract for a clip on the simulator (D35).
**Cost (I):** layer old ≈ §7.4's passes, gw cuts a row and the edges a pixel at a time: 3.0 / 3.7 ms a step on the copy
form, 9.8 / 12.9 ms on the fit form at 352 / 480 (`ANIM-B1-spec.md` §2.5).

### 12.8 A later track that waits out the move

§7.2 refuses (12) a later track that meets an in-place track's area while that track moves pixels. On a bit-14 build
such a track is taken when it is a **waiting track**: a later track that meets, by the box, an in-place track that moves
pixels, and whose segments begin with WAITs whose steps, after substitution, sum to at least **s_e** — the in-place
track's leading WAITs' steps plus its non-WAIT segment's steps. A waiting track paints nothing — no backdrop, no segment
state — at instance steps 1 .. s_e, and from s_e + 1 on as §5.4 says (a meaning C3 gives no accepted program: each such
program is refused 12 there). Every other track — one that meets no in-place track that moves pixels, or one over a
still in-place track, long WAITs or not — paints as §5.4 says, as on C3. **For the none-backdrop rule (2) a waiting track
does not paint its whole area.** Only track 0 of §7.2's shape makes a later track a waiting one (where that shape is not
met, no track waits at the none-backdrop rule), and a waiting track is itself subject to that rule only where its own
backdrop is none. The refusal §12.8 lifts is decided at the values position (12), where the in-place shape
rules are. **Why it folds:** from s_e on the in-place track is still — its sizes, offsets and level hold, so its moved
picture copies itself (G the identity, or 0 throughout when its last level is 0), and its vacated part is drawn again
from the shadow each step at full level (r ≤ n); the quiver is 0 from s_e + 1 (at s_e it may still be dxL, on a vacate
drawn from the shadow, so nothing of it is carried) — so a later track that repaints at every step what it painted at the
step before (§7.11, the phone's rule) leaves the same pixels whether a present draws every step or folds. Wobble's sway and Squeeze-pop's burst use it (§12.12), each after its in-place track has vacated its whole
area (Ō = Ha, W = 0): that track then reads nothing of the base, so no pixel the later track drew is carried on.

### 12.9 The walk's refusals in order, the budget's terms, the largest accepted case

**The order** is §7.2's, each new check at its place: no shadow (4) → length (1) → the lease (3) → the busy word (14) →
DRAW2 (9) → ENGINE (15) → EFFECTS (15, PLAY-AFTER) → slot and period (12) → **the walk (5):** the header; each segment's
verb (7 without bit 14, 8 without bit 16, above 8: 5), kind (FLOW 0 or 4, BURN 0, PIECES model 3 without bit 17), the
fields its verb does not use (below), opt bits, reserved bits (FLOW aux0 bits 1–15; BURN w1 bits 12–15; PIECES aux1 bits
2–6 without bit 7 and bits 2–7 on models 0–2, h1 on models 0–2), pref codes; the context rules (FLOW and BURN only in an
OWN program); the in-place backdrop (none) and every non-WAIT segment's ease (FLOW kind 0 among them; BURN's ease alike);
every record — the ease table and the line profile (§12.3) → **areas (2)** → **the none-backdrop rule (2)**, BURN's
exception → **the values (12)** in §7.2's order: the in-place shape (§7.2) with §12.8's waiting track taken, then each
segment's values as below → **the step budget (12)** → the capture range (5) → the thread and flags at first use (11). A RETARGET is refused by its shape
rule (12) for every program of §12 (all are OWN). A SET, a fire and a COMMIT naming FLOW or BURN: 5 (OWN only).

| verb | uses (besides verb, steps, ease, table, pref0, pref1) | opt bits |
|---|---|---|
| FLOW | kind, src, lvl0, lvl1, h1, w0, w1, aux0 | none |
| BURN | kind, src, y, dy, h0, h1, w0, w1, aux0, aux1 | 7 |
| SHRINK, bit 15 | §7.2's, and dxL (the quiver), aux0 (the profile, with opt bit 1) | 0 carry, 1 profile |
| PIECES, model 3 | §7.2's, and h1 | §7.2's |

**The values (12)**, in this order: FLOW — axis H with kind 0; an odd left edge with axis V; kind 0's f0 < 0 or f1 < f0;
`src` (kind 0 §12.2's form, kind 4 not 0); an eased level past 0..15. SHRINK — §7.5's, then opt bit 1 with the height
scaled or the width unscaled; 0x11 without exactly one scaled axis anchored 0 or 2; dxL above 63, or not 0 without
0x11; dxR not 0 on a per-lens track; `src` (§12.2's form). BURN — y < 0 or dy < 0 (as s16); kw = 0 with Tmax ≥ 1; fl = 0;
an odd left edge; `src` (0x11, a level with a ramp byte, r past n). PIECES model 3 — §7.4's grid; on layer old f0 ≠ 0,
f1 < 0, dxL outside 0..4096, dy < 0, x outside [l, l + w] on its lens; y outside 0..255; dxR not 0 on a per-lens track;
stagger ≥ steps; `src` (layer old a level or 0x10 with r ≤ n, layer new 0). And on a bit-14 build layer old's `src` of
§12.2's form on models 0–2.

**The budget's terms** (§7.12's sum and cap; A, Wa and Ha the larger lens's; unsigned 64-bit):
- FLOW (either kind): **3·A + 64·NL**;
- SHRINK: §7.12's (3·A, and 10·A more when the width scales), and **64·Ha** more with a profile — the column-map path
  changes no term;
- BURN: **3·A + 10·Wa·min(S + Tmax, Ha) + 64·(NL + ⌈NL / kw⌉ + 1)** (kw read as 1 when Tmax is 0);
- PIECES model 3: **3·A + 16·gw·Ha**, and **20·(gw·Ha + gh·Wa)** more with edges (at most two edge pixels a piece a
  row and the bands' top and bottom rows, a pixel at a time).
A pixel is moved or vacated, each at most at the byte table's rate, so the vacate's copy and ramp sit inside its verb's
3·A. The setups (64 u a line or row, 16 u a cut a row) are modeled (I), as §7.12's 1,024; field 34 checks them.

**The largest accepted cases** (one instance at the cap, the panel 640 × 480; I): FLOW old 0.94 M (one in-place track
a program); FLOW new over a level backdrop 1.26 M a track, six tracks; SHRINK with a profile 4.03 M, one; BURN with
its bands the whole height (S + Tmax ≥ 480, kw 1) 4.04 M, one beside smaller tracks; PIECES model 3 with edges at
64 × 4 2.08 M, three tracks.

**The designed programs** (I; §12.12's two halves, full width, LAND counted in the in half; the burst a 524-B record
in a 64 × 64 area, a two-axis scaled DRAW at 26·L + 10·A + w·Ha; `private/build087/work-ac187/budget12.py`, the burst's
term `work-ACF/acf.py`):

| program | 288 | 352 | 416 | 480 | headroom (worst) |
|---|---|---|---|---|---|
| Melt out / in | 0.57 / 0.76 M | 0.70 / 0.92 M | 0.82 / 1.09 M | 0.94 / 1.25 M | 84 % |
| Wobble out / in | 0.57 / 1.52 M | 0.70 / 1.85 M | 0.82 / 2.18 M | 0.94 / 2.51 M | 69 % |
| Fire out / in (S 8, Tmax 40, kw 8) | 0.88 / 1.07 M | 1.01 / 1.23 M | 1.13 / 1.40 M | 1.25 / 1.56 M | 80 % |
| Shatter out / in (8 × 6, edges) | 0.71 / 0.90 M | 0.86 / 1.08 M | 1.00 / 1.26 M | 1.14 / 1.44 M | 82 % |
| Squeeze-pop out / in (profiled) | 2.42 / 2.66 M | 2.95 / 3.24 M | 3.49 / 3.81 M | 4.03 / 4.39 M | 45 % |

Every designed program keeps at least 20 % of the cap at every height; a transition's halves count as the larger (§7.12's
chain rule).

### 12.10 Capabilities, flags, telemetry, the ladder

- **DamageCaps bit 14 (FLOW):** verb 7, the line profile, `src` 0x10 and 0x11 with the ramp on SHRINK, PIECES layer old
  and FLOW, the later track that waits out the move. **Bit 15 (the squeeze):** SHRINK's carry, row profile and quiver.
  **Bit 16 (BURN):** verb 8. **Bit 17 (the fall):** PIECES model 3 on both layers with its cuts, edges and stagger. Bits
  15–17 each need bit 14 (they read its profile and its vacate): no build reports one of them without it. Each can ship
  without the other two: a piece late for one image goes in the next. A build with all four reports **features
  `0x3fdff`**; one with bits 14–16 and decay (bit 20, §14.9) **`0x11fdff`**, and with the fall beside them
  **`0x13fdff`**. The column-map path has no bit.
- **No flag bit:** every piece is a version-2 verb gated by EFFECTS (flag bit 6), as C3's are; a disarm closes nothing
  (§7.9). **No telemetry field** (field 34 and the 114's field 9 time the steps), **no reason** (5 and 12 as §12.9), **no
  ladder stage**: the phone offers an effect at stage 5 and above when its bits are reported (§12.11). Flag bits 8–14 and
  telemetry fields 44 and up stay free.
- **Without its bit** the image refuses the piece as C4 does — a verb, kind, model, opt bit or field 5; a `src` above 15
  and a later track over a moving in-place track 12 — and the phone never sends it.

### 12.11 The phone's rules (phone code; none of it is firmware)

- **Two halves; the out half reads nothing of `new`.** Each effect of §12 is an out half (OWN, no LAND) played when the
  phone acts and an in half (OWN + LAND, by PLAY-AFTER, its tracks covering the out half's owned rect), as §7.11. An out
  half's vacated part and BURN's below are a level, never 0x10 or 0x11 — the arriving frame is being written into the
  shadow then (§7.11's Pacing: no PLAY-AFTER before it is complete); only an in half names `new`.
- **The in half carries the motion on** from the out half's step T — the pose a late in half finds (§7.7; a folded out
  half ends exactly at T, E[n] = 4096 giving its final factor, size or height exactly). It names the same profile, seed
  (h0; opt bit 7 is never set on either half: the halves' tags differ), grid, slants and levels and starts where the
  out half ended: FLOW's f0 = the out half's f1; SHRINK's carry with w0 = the
  out half's w1; BURN's y = the out half's y + dy; PIECES model 3's out half does not move (f1 = 0), its in half starts
  at f0 = 0. Its ease continues the out half's curve: the phone splits one curve between the two tables.
- **What the vacated part shows before the frame is in** is the out half's level — 0 (no light on the panel) or a dark
  pusher — and the phone keeps it small by the share of the length and the ease it gives the out half (§12.12 gives each
  effect's figure). The in half brings the new screen up into it over r steps (the ramp) and from then on uncovers it
  through the motion: one motion, no cover and no second beat (`MOTION.md` §7's amendment).
- **Gates.** An effect is offered in a tier's lists only with its bits — Melt and Wobble 14; Squeeze-pop 14 and 15; Fire
  14 and 16; Shatter 14 and 17 — at stage 5 and above; otherwise it is not offered and the journal says why. Its programs,
  tables and profiles are written into the act's 2 KiB slot as C3's (§7.11's Pacing, §6.7 P9's count rule); the
  pop-burst record lies in the emblem block (D27). Back plays the forward form of every §12 effect: Melt, Fire and Wobble
  (D28), Shatter (D35) and Squeeze-pop.
- **The fit:** each effect's step from §12.4–§12.7's figures (I) until the 114's field 9 corrects it (§7.12); `Auto`
  frames by D27 (1); both halves share one period. **MotionSim** models FLOW, BURN, the vacate and its ramp, the line
  profile, SHRINK's carry, profile and quiver, model 3 and §12.8's rule from this text; the mirrors and the truth oracle
  draw them as every verb. The profiles are made per act from the act's seed (phone code).

### 12.12 The effects as worked examples (both halves each; not normative bytes)

Sized at 352 for the 450-ms tier at P 16 (28 frames, ⌊450 × 1.024 / 16⌋); the area the panel's full width; levels 15 → 15
(G the identity) unless said. Costs: §12.9's table. A late in half finds the out half done at step T (§7.7) — each in
half below starts from exactly that pose.

**Melt** (Select, Back, Lock; "runny and curvy … deforming as it runs down", D21). One drip profile per act from its seed:
n = 64 over the 320 column pairs, P between 2,048 (the sag) and 4,095 (deep, narrow drips). One gravity curve over the
28 frames, F(s) = 704·(s/28)² (704 = 352·4096 / 2048: the sag's column leaves exactly at the end). *Out half* (7 frames):
OWN, one track, FLOW kind 0, axis V, f0 = 0 → f1 = 44 (the curve at s = 7) with its table, `src` level 0. The picture
starts to sag and its drips to run; above each column the part it has left is empty: 22 rows over the sag, 43 over the
deepest drip — what shows before the frame is in, and while the out half holds. *In half* (21 frames): OWN + LAND, FLOW
kind 0, the same profile, f0 = 44 → f1 = 704 with the curve's other part as its table (E_i = 4096·(F(7 + i) − 44) / 660),
`src` 0x10 with r = 4: the empty parts fill with the new screen coming up from black over four frames while the picture
keeps running off — the drips leave at frame ≈ 20, the sag at 28. Every pixel column pair moves rigidly (no stretch:
§12.16).

**Wobble** (Select, Back, Lock; the drop, D28). *Out half* (6 frames): FLOW kind 0, axis V, a flat profile (n = 1,
P = 4,095), f0 = 0 → f1 = 36 with an ease-in table, `src` level 0: the screen starts to drop; 36 rows are empty above it
before the frame is in. *In half* (22 frames): track 1, FLOW kind 0, the same profile, f0 = 36 → f1 = 353 (Ō = 352) over 8
frames, the ease-in's other part, `src` 0x11 with r = 3, then a WAIT of 14: the new screen comes down on the old one's top
edge, brightening, and pushes it off the bottom; track 2 (waits out the move, §12.8: WAIT 8), backdrop level 0, FLOW kind
4, axis H, profile n = 2 (P = 4,095 at the top row, 0 at the bottom), f0 = 24, f1 = 0, a 14-entry damped-oscillation
table (the top row's sway ≈ +10, +24, −14, +8, −5, +3, … 0 px): the landed screen wobbles like jelly, its base still, and
settles; LAND. Both tracks' terms count (the budget is an upper bound).

**Fire** (Select, Back, Lock; "burns away from the bottom up", D21). A ragged edge per act (n = 32, R 0..16 rows); Tmax 40,
kw 8 (a knot every 16 px), S 8, fl 2; hot 15, tip 5, scorch 3, ember 11, density 24 (≈ 9 %), char 0; one seed for both
halves. *Out half* (7 frames): OWN, BURN, y = 0, dy = 24, ease-in, `src` level 0: the fire catches along the bottom edge
and starts up; below its scorch band 16–32 rows are black before the frame is in (on his fit the bottom rows are often out
of view). *In half* (21 frames): BURN, y = 24 (the carry), dy = 336 (every line's h − S reaches 352), `src` 0x10 with r = 4:
the black below the scorch fills with the new screen coming up, and the front with its flickering tongues and char
burns up through the old screen and off the top; LAND. The tongues flicker inside the burnt part (D28).

**Shatter** (Select, Back, Lock). Grid 8 × 6, A = 96 (≤ ± 0.375 px a row), B = 24 px, edges on, crack level 15,
edge level 5, one seed for both halves (the same cuts). *Out half* (6 frames): PIECES kind 0, model 3, f0 = f1 = 0 (no
move), stagger 4 over n' = 2 (linear), m = 31, `src` level 0: the cracks light band by band from the bottom up and hold;
nothing moves, so nothing is vacated — the cracked screen is what shows before the frame is in. *In half* (22 frames):
model 3, f0 = 0 → f1 = 4,096, dy = 352, dxL = 1,024, x = 320 (the edge pieces drift out by about 70 px), stagger 10 over
n' = 12 (a gravity table), m = 2 (on layer old one step at the crack level, §12.7), `src` 0x10 with r = 4: band by band
from the bottom the shards break off, drift apart and fall away, the new screen coming up behind them — the cracks are
already at 15 from the out half, each band's edges stay at 15 on its first moving step and are at 5 from the next
(modeled); LAND. Trapezoid shards, no tumbling (D28).

**Squeeze-pop whole** (Select, Back, Lock; D22, `ANIM-A-spec.md` §2.3 (a)–(d)). A bell profile over the rows (n = 9: 0,
600, 1,500, 2,200, 2,458, 2,200, 1,500, 600, 0), anchor left. *Out half* (8 frames): OWN, SHRINK width, opt bit 1, w0 = 640
→ w1 = 384, `src` level 2, an ease-in table: a dark pusher comes in from the right and squeezes the screen in place to
0.6 of its width, its middle rows bulging (614 px at mid-height) — what shows before the frame is in. *In half* (20
frames): track 1, SHRINK width, opt bits 0 and 1 (the carry: w0 = 384), w1 = 0, `src` 0x11 with r = 4, dxL = 2, 14 frames:
its table slows from E 0 to 2,389 over 9 (W 384 → 160, a quarter; the middle rows 614 → 256, the balloon) — (a), (b): the
pusher brightens into the new window, its edge bowing with the bulge (the ramp starts from black, ρ = 3 at j = 1, so
where the new screen is dark the level-2 pusher goes dark first: a look for the clip), and the squeeze slows as the resistance builds —
holds flat for 2 (the hold; J = 2 px then 0 — (c): the quiver drawn on the new screen's side) and reaches 4,096 in 3
(W 160 → 80 → 24 → 0 — (d): the launch, the strip squeezed out at the left edge with the new screen following it home),
then a WAIT of 6; track 2 (waits out the move: WAIT 14), backdrop none, a 64 × 64 area at the left edge at mid-height (inside track 1's, so §7.2's
none-backdrop rule holds): a DRAW of the 40 × 40 pop-burst record (opt bit 4), two-axis 16 → 56 px at the centre
anchor, levels 15 → 0 over 6 frames — the small burst flashing where it popped; LAND. Step T is LAND, which copies the
shadow in place of painting the last step (§7.3), and track 2 paints nothing while it waits (§12.8), so the record's
first and last sizes never reach the screen: the burst shows pop − 1 frames (modeled: under Auto at 352 rows and 450 ms,
the in half split 6/2/2/5, 4 frames, 24 → 48 px at levels 12 → 3; at Frames 10, split 3/1/1/2, one frame, 36 px at
level 8; at Frames 4, and at Frames 6 for some lengths, none). The launch is a squeeze-out; his
eye on the clip decides (D35). Step (I): the profiled column map's first step 17.8 ms at 352 on the fit form (`ANIM-B1-spec.md`
§2.3) — P 21 and 21 frames at 450 ms there; frames give, the length holds.

### 12.13 Vectors: the v7 set (inputs from `make_vectors.py`, and `V7ActsVectorsTest` for `v7-acts`; expectations from the fork's `run_vectors.py --write`)

Every v7 vector carries the feature sets of the builds it can run on: `0x3fdff`, and the sets the fork's builds report
as its stages land — `0xfdff` (bits 14 and 15), `0x1fdff` (with bit 16), `0x11fdff` (with bit 16 and decay, bit 20,
§14.9), `0x13fdff` (with the fall, bit 17, too). `make_vectors.py` adds those sets to every v3–v6 vector (`0x11fdff` and
`0x13fdff` once each, as the sets an image reports, not build by build), whose expectations come back byte-identical (nothing of §12 is reachable without its bits, and the column
map draws §7.5's pixels) — **except `v5-pieces-old` and `v5-shrink`**: each sends `src` 16 as a refused value, and bit 14
gives that value a meaning (§12.2), so those two keep the sets of the builds without bit 14, and a v7 input carries the
same refusal with a `src` no bit defines (`0x12`). The ship acts' and the lanes' files (`v5-ship-*`, `v6-ship-*`,
`v5-mml-*`, written by `ShipVectors` and `LaneRig` in `core`'s tests) list `0x11fdff` and `0x13fdff` beside their own
build, and four v7 inputs list only the builds without a bit they answer otherwise on (`v7-after-c4` and `v7-order-c4`
bit 14, `v7-order-c5a` bit 16, `v7-order-fall-c5d` bit 17): every other list in `firmware/vectors/` names `0x13fdff`, and
every one but the fall's (§12.7's model 3, `0x13fdff` alone) names `0x11fdff` (`ConformanceVectorTest` holds both). The `v7-acts-*` inputs are
written by `V7ActsVectorsTest` in `core`'s tests (through `TransitionRehearsal` and `Transitions.build`), not by
`make_vectors.py`; so are the `v7-tl-acts-*` inputs (§13.13), whose grid, steps and `sb` are the phone's pick over the two pictures. Each vector below is played at
every step and, where it is in place, as a `"pair"` (two wake schedules, the same `P`).

| vector | what it exercises |
|---|---|
| `v7-vacate` | `src` 0x10 and 0x11 on SHRINK (rows, columns), PIECES layer old (uniform, radial, slices) and FLOW old, r = 0, 1 and n; a level unchanged (C3's pixels); a shadow written under the in half shown in the vacated part at the next step; 0x11 on PIECES, at a centre anchor and with both axes scaled; a ramp byte with a level; r past n (each 12) |
| `v7-profile` | P(λ) at n = 1, 2, 128, NL = 1, n > NL; an entry of 4,095 taken and 4,096 refused; n 0 and 129, the reserved byte, the record past the cache (each 5); a cache write over the profile closing the instance |
| `v7-flow-old` | axis V with a flat and a drip profile, eases 0, 1, 2, G dimming; the vacate's three forms; odd Wa; a per-lens track (both edges even); Ō reaching Ha; the carry: an out half (f0 0 → f1) and a PLAY-AFTER in half (f0 = the out half's f1) on time and late; f1 = 32,767 with P 4,095 (the largest accepted offset); refusals: an odd left edge, f1 < f0, f0 < 0, axis H, an eased level past 15 (12), a falling table, aux0 bits 1–15, an opt bit (5), a later track over it (12), FLOW without OWN and in a SET (5) |
| `v7-flow-new` | axes V and H with offsets from an oscillating table (signed), the level ramp, the backdrop where the source leaves the area; per lens; F past s16 with P 4,095 (O saturated, §12.15); `src` not 0 (12) |
| `v7-after` | §12.8 over FLOW old, SHRINK and PIECES old: a later track waiting exactly s_e (taken; nothing painted at 1 .. s_e) and s_e − 1 (12); s_e reached by substituted steps (pref 13); a fold across s_e; the same program on a build without bit 14 (12) |
| `v7-shrink-path` | the column map against the pixel-at-a-time writer (the host door): every `v5-shrink` input and Warp's out half at 288, 352, 416 and 480; odd l, odd Wa, every anchor, W = 1 and Wa − 1, G dimming |
| `v7-shrink-profile` | a bell and a ramp profile; the clamp at Wa; W → 0; the carry in a PLAY-AFTER continuing an out half; 0x11 at anchors left and right with the bowing edge, and on the height axis; the quiver at flat runs of 1, 2 and 3 steps, two runs in one table, dxL 0, outside the segment's steps; folds across the hold; refusals: a profile with the height scaled or the width unscaled, dxL 64, dxL without 0x11, dxR on a per-lens track (12), opt bits 2–7, aux0 without opt bit 1 (5) |
| `v7-burn` | the five bands at every step; embers at density 0 and 255; fl 1 and 2 across a φ boundary; Tmax 0; S 0; kw 1 and past NL; a ragged edge; the carry in a PLAY-AFTER; the below source 0x10 with its ramp; per lens; odd Wa (the last line a nibble); y = dy = 32,767 with R 4,095 (h 69,629, held in 32 bits, §12.15); the none-backdrop exception taken and two BURN segments in a track (2); refusals: kind 1, BURN without OWN and in a SET, a falling ease, w1 bits 12–15, an opt bit other than 7 (5), 0x11, a level with a ramp byte, fl 0, kw 0 with Tmax ≥ 1, an odd left edge, y or dy < 0 (12) |
| `v7-fall-old` | model 3 layer old: A 0 and 255, B 0 and 255, cuts clamped and crossing (an empty span), gh 1, 2 and 6, s 0 and steps − 1, dxL 0 and 4,096, x at and off the centre, edges off and on, m 0, 1 and 31, the vacate 0x10 with its ramp, folds across m and across a band's start; a staggered gravity table with a level ramp (the level read at min(t, n')); f1 = 0 (no move: a later track taken); the out-half / in-half pair; dy = f1 = 32,767 with dxL 4,096 and x at an area edge (Dy past s16, saturated, §12.15); refusals: aux1 bits 2–6 without bit 7, h1 and aux1 bits 2–7 on model 2 (5); f0 ≠ 0, f1 < 0, dxL 4,097, dxL < 0, dy < 0, x outside the area (either lens's), y 256, dxR on a per-lens track, stagger ≥ steps, a later track over a move that does not wait it out (12). Model 3 without bit 17 (5) is `v7-order-fall-c5d`'s, on the builds without it: a file listing `0x13fdff` alone cannot hold it |
| `v7-fall-new` | model 3 layer new: f0 4,096 → f1 0, the top band first, edges at the last m steps and on a level ramp, over a level backdrop, per lens; f0, f1, dxL and dy at s16's ends (Dy past s16, saturated, §12.15); `src` not 0 (12) |
| `v7-order` | one refusal per reason in §12.9's order, each new check at its place; verbs 7 and 8 and model 3 on builds without their bits (5); each unused field of FLOW and BURN (5) |
| `v7-budget` | for each new term (FLOW old, FLOW new, BURN, SHRINK with a profile, model 3 with and without edges) a sum of exactly 8,000,000 taken and one unit over refused (12); a per-lens track of one size at two x (two sizes are refused 2, §5.5, before the budget is judged) |
| `v7-table-close` | §5.4's table rule after substitution and §5.6's entry-by-entry close: a BURN and a PIECES (layer new, stagger 0) whose steps a parameter sets, each against a table of 4 — P0 = 4 taken, 0, 256 and 3 refused (5); one cache write closing two drawing instances entry by entry (within an entry the slots ascending), the entries both ways round, then one entry over both — RIGHT's two notify bodies numbered in the entries' order and sent lowest slot first (§5.6, §5.8) |
| `v7-acts` | §12.12's five built effects (Melt, Wobble, Fire, Squeeze-pop, Shatter; Shatter's four list `0x13fdff` alone), both halves at 352 and at 480: the out PLAY, the arriving frame in three batches, the PLAY-AFTER on time and late (the out half done at T), every step, the vacated part before and after the frame, LAND |

The host differential compares the column map with the pixel-at-a-time writer on §7.5's inputs (§12.5); the differential fuzz
(`firmware/fuzz_vectors.py --c3`) gains FLOW, BURN, the vacate, SHRINK's profile, carry and quiver, model 3 and §12.8's
tracks, generated to keep the fold condition (§7.2) — the fold invariant (§7.13) is pinned on every one.

### 12.14 The failure envelope (`FORK.md` §3.8: a clears · b a write that never lands · c keyed on · d other tasks, the other lens · e one read · f siblings)

| piece | a | b | c | d | e | f |
|---|---|---|---|---|---|---|
| the vacate `new` and its ramp | no state: read from the live shadow at each step | a frame not yet complete is never read (no PLAY-AFTER before it, §7.11); a write under the in half shows at its next step | the pointer `present_shadow` last published (§7.3) | the display task under the word; each lens reads its own shadow | once a step | every other reader of `new` (DRAW, REVEAL, layer new, the backdrop, LAND) |
| the line profile | its read range closes the instance on a meeting write (§5.6) | a profile not written: the walk refuses the play (5), the act lands at once with its note (§7.11) | walked once at the opening walk | the ui_task walks under the word; the display task reads under its claim; LEFT walks the same bytes | once a line a step | the ease table, the cell table, the read range |
| the carry (FLOW f0, SHRINK's opt bit 0, BURN y; model 3's still out half) | parameters, no state | a lost in half: the out pose holds until the phone's CLOSE (§7.14's owns row) | the out half's slot, tag and ordinal (PLAY-AFTER's triple) | each lens folds its own out half to T | — | PLAY-AFTER's recorded triple; the out half's fold to T |
| the quiver, BURN's bands, model 3's cuts and edges, the column map | no state: functions of the table, σ, the grid and j; the map and the drop positions built once a track a present | — | the segment's parameters and seed | the display task only | once a step | §7.6's hash; §7.4's grid and stagger; the drop marks |
| §12.8's waiting track | no state: decided at the walk from step counts | — | the in-place track's s_e | the ui_task decides; the display task paints | once a walk | §7.2's later-track rule; the fold rule |
| the scratch (1,280 B a lens) | dies with the call | — | — | the engine word's holder, one draw at a time | — | `eng_marks`, `eng_rowbuf`, `eng_piece` |

§12 adds no timeout, no allocation, no new call site and no thread. Every refusal is a 114 outcome 2 with its reason.

### 12.15 The engine's room

| piece | code (I) | context a lens | cache (an act's slot) | paint frame |
|---|---|---|---|---|
| the vacate, the ramp, §12.8's rule | 0.8–1.3 KB | the scratch: PIECES layer old's ramp table | — | inside each verb's paint |
| the line profile | 0.3–0.5 KB | — | 2 + 2n ≤ 258 B a profile | — |
| FLOW | 3–5 KB | — (each line's offsets worked out as the line is reached) | — | a `noinline` sibling of `damage_pieces_old` under `damage_effects_paint`, its frame no larger than the deepest sibling's |
| SHRINK's carry, profile, quiver; the column map | 1.5–2.5 KB | the scratch: the drop positions (640 × 2 B) | — | as above (`damage_shrink`'s own) |
| BURN | 3–4 KB | — (each line's h and T worked out as the line is reached, h in 32 bits) | — | as above |
| PIECES model 3 | 4,404 B measured (the appended block 147,648 → 152,052 B, 223,976 B of headroom left; modeled 2–3.5 KB) | `eng_piece` (C3's) for a band's cuts a row; the context unchanged at 15,876 B (measured) | — | functions of its own (measured): layer old 320 B, layer new 240 B, the cut helper 100 B; the deepest chain under the copy hook 968 B (936 B on the build before it); the display task's worst path stays 1,916 of 2,048 B, the engine thread's 1,588 B |
| **§12** | **≈ 11–17 KB** of the 236,972 B headroom (C4 F2, `C4-F2-built.md` §6) | **+1,120 B** (one scratch of 1,280 B, less 160 B of `eng_marks`: 14,756 → 15,876 B, M in the target object, `ANIM-AF1X-built.md` §3) | an act's programs, tables and profiles ≈ 0.4–1.0 KB inside its 2 KiB slot | the display task's worst stays the stock copy's 1,916 of 2,048 B (`tools/verify.py` step 7 pins it; telemetry 41 ≥ 132 on glass) |

An offset kept in a 2-byte entry is saturated (O, Dx and Dy to s16): a saturated value lies past the area as the exact
one does, so it draws the same pixels. BURN's h is held in 32 bits (at most 69,629) and is not saturated.

Model 3's row is measured on the fork's build with bit 17 (its two reviews; the host build at `-O2`); the other rows
are modeled. All inside `ANIM-B1-spec.md` §1's ceiling (code ≤ 24 KB, context ≤ +1.5 KB a lens, the paint path ≤ 1,100 B, every
designed program ≥ 20 % under the cap, an act inside its slot). The heap's fields 8 and 28 as read at the sitting of
2026-12-20 (D28): `CLAIMS.md`, Measured on glass. Field 34 per verb on the glasses decides the periods.

### 12.16 Not built

**Not built:** FLOW layer old on axis H, and any FLOW or BURN motion up or to the left (Back plays the forward form,
D28, D35); two-axis FLOW; Melt's stretch (a second step after his clip, D28); 0x11 on PIECES and on BURN, at a centre
anchor, with both axes scaled; a ramp on a level vacate; a rigid launch for Squeeze-pop; a reversed Shatter for Back
(nothing holds the leaving screen behind moving shards, §7.1); tongues that give back the old screen (no copy of it
exists, §7.1); rotating, tumbling or free-polygon shards; FLOW, BURN or model 3 in a bound program (OWN only; bound
programs stay absolute); a RETARGET of any of them; a firmware curve table (every curve is the phone's, in the program's
bytes); a flag bit, telemetry field, reason or ladder stage for §12.

## 13. Specks and lines (contract 2026-12-01, the animations' second engine family; TILES — bit 18's walk, grid, mask, schedule, tile pass and specks, §13.3–§13.7 — modeled on the phone, its inputs filled by the fork's bit-18 host build and committed, and named by three transitions, Swarm, Dust and Hologram; LINES — bit 19's line, MESH, BOLT, and TILES' streak, overlay and bolt column, §13.2, §13.5, §13.7, §13.8 — built on the fork and modeled on the phone; neither flashed)

§13 is the contract for the second engine family of the animations Adam ruled on 2026-11-30 (`private/build087/decisions.md`
D23, D25, D28; the design `private/build087/ANIM-B2-spec.md` §2, §4, §5): Swarm, Dust, Hologram, Vector 3D, Hyperspace,
Lightning and the Arc scroll effect. It adds two verbs — **TILES** (9: the old screen dissolved tile by tile, the new one
landed tile by tile, and specks flying between them) and **LINES** (10: anti-aliased lines — a spinning wireframe and a
lightning bolt) — one piece of kept state, **the mask** of the old screen's lit tiles (§13.4), and a sine table in the
image. TILES is in place and OWN-only, as C3's in-place verbs are; LINES is absolute and runs in any program, and is
also TILES' overlay. Two capability bits (18, 19); no flag bit, telemetry field, reason or ladder stage; no new call
site, thread or allocation. Grades as §7: **V-src** read in the fork's C (`private/wt/cfw-c4`, branch `c4` at
`958075f`), **I** inferred or modeled; nothing here is measured but §13.15's starting figures (the context and the
headroom of the `anim2` image, read on the PC). §13.12's examples are not normative bytes.

### 13.1 What §13 carries, and the facts it stands on

| piece | what it is | capability | where |
|---|---|---|---|
| TILES | verb 9: the grid, the mask (TAKE, USE), the schedule, the tile pass, the specks (four paths; the dot and the fragment), per-lens depth | bit 18 | §13.3–§13.7 |
| LINES | verb 10: the line, MESH and its projection, BOLT; inside TILES the streak draw and the overlay | bit 19 | §13.2, §13.8 |
| the sine table | S, sin, cos and sm, read by the specks' flock, drift and radial paths and by MESH | bit 18 or 19: a build with either holds it | §13.2 |

| fact | grade | where |
|---|---|---|
| No copy of the old screen exists beside the shadow and the framebuffer, so a speck drawn over a standing old tile could never be erased: specks and lines pass behind what is left of the old text (D28) | V-src (§7.1's row) | `zlib_glue.c` 223, 779–799 |
| PLAY-AFTER empties the out half at the in half's first drawn step, so state the in half reads of the out half's cannot live in the out half's instance: the mask is a lens's | the contract's text | §7.7 |
| The engine's call-scoped scratch today: `eng_marks` 2 × 80 B, `eng_rowbuf` 320 B, `eng_piece` 384 B (C3's three, 864 B) and §12's 1,280 B, each used under the engine word by one draw at a time | V-src (`d27c1a8`, `anim2`'s head) | `cfw_context.h` 514, 522, 526, 558 |
| A transition's tracks start at column 0 and row 0 of the panel, so every TILES area's left edge is even | V (Damage's code) | `Shell.kt` 9495 at the reading; now `ShellTransitions.kt`, `transitionAct` (`CLAIMS.md`, C4) |

### 13.2 The arithmetic, the sine table and the line

**Arithmetic.** In §13 every product and sum of positions, offsets, fractions and keys is computed in signed 64 bits (C
`int64_t`, Kotlin `Long`); `>>` is arithmetic (the floor); `/` truncates toward zero (C's and Kotlin's signed
division); a hash is §7.6's (u32, wrapping) and "mod" of a hash is §7.6's unsigned remainder. Angles are in 1/1024 turn
and are taken mod 1024 (`& 1023` of the 64-bit value). **Positions** are in 1/16 px relative to the track's area origin
(l, t) on this lens — the pixel (X, Y) of the panel has its centre at (16·(X − l) + 8, 16·(Y − t) + 8) — and every
position is clamped to −2^24..2^24 when it is formed. A position is formed where the text gives a point by a formula —
for the lines an endpoint, MESH's projected points, BOLT's nodes and branch ends; an offset added at the draw (BOLT's
halo of ±16, the depth's shift, bd) forms no new one and is not clamped again. A C that proves a 32-bit form exact may
use it: the pixels are the text's. The 64-bit quotients (the line's g, a projected point's two) are the text's values
as well, and the fork takes them from one routine that its host build and its image both run.

**The sine table** (in the image of a build with bit 18 or 19, §13.10; 514 B, Q14 s16): **S[i] = ⌊16,384·sin(π·i
/ 512) + ½⌋**, i = 0..256 — S[0] = 0, S[1] = 101, S[2] = 201, S[128] = 11,585, S[171] = 14,206, S[256] = 16,384.
Computed in IEEE double no entry lies within 0.0003 of a half, so every correct double `sin` gives the same
table; its 514 bytes (little-endian s16) have **CRC-32 0x38A3AE55**, pinned on both sides (`v7-lines-table`).
**sin(a)**, with a' = a & 1023, q = a' >> 8, i = a' & 255: q = 0 S[i] · 1 S[256 − i] · 2 −S[i] · 3 −S[256 − i];
**cos(a) = sin(a + 256)**. **sm(u)** (u 0..4096) = (((u·u) >> 12)·(12,288 − 2u)) >> 12: sm(0) = 0, sm(4096) =
4096.

**The line** from P0 to P1 (1/16 px, made panel-absolute by adding (16·l, 16·t)) at level ℓ (ℓ = 0 draws nothing),
clipped to a rect (the track's area). It is **x-major** when |x1 − x0| ≥ |y1 − y0|, else **y-major**, drawn by the same
rule with the roles of x and y exchanged. For an x-major line: order the endpoints so that x0 ≤ x1; dx = x1 − x0, dy =
y1 − y0, **g = dx > 0 ? (dy·65,536) / dx : 0**. For each column X from max(x0 >> 4, the clip's left) to min(x1 >> 4,
the clip's right − 1), in increasing X — each one **visit**: xs = min(max(16·X + 8, x0), x1); **yc = y0 + ((g·(xs −
x0)) >> 16)**; u = yc − 8, Y = u >> 4, f = u − 16·Y (0..15); the pixel (X, Y) takes ink **((16 − f)·ℓ + 8) >> 4** and
(X, Y + 1) ink **(f·ℓ + 8) >> 4**, each written, when its ink is not 0 and it lies inside the clip (inside TILES: and on
no standing tile, §13.6), as **max(its value, the ink)** — so lines glow over black and over a picture with no dark
fringe, and their order changes no pixel. Equal endpoints draw one visit. A visit is counted whether or not it writes.

### 13.3 TILES (verb 9): the segment, the tile record, the grid

**The segment** (bit 18; without it verb 9 is 5): kind 0 (else 5). It uses `src` (the tile record, off4), **h0** (the
seed σ, §7.2; opt bit 7 mixes the tag), **lvl0, lvl1** (the free stars' level, eased as DRAW's; every eased level 0..15,
12), **w0** (the density, 0..256, 12 above), **w1** (S, the free stars, 0..255, 12 above) and **aux0** (τ0, u16); every
other field 0 (5); opt bit 7 only (5). **TILES is in place** (§7.2's list gains it): OWN only (5 at a SET, a fire, a
COMMIT, a PLAY and a PLAY-AFTER), backdrop none (5), an ease that never falls (5), the program's first and only
in-place track, of WAITs and one TILES segment (12); every rect's left edge even (12). **It moves pixels at every step:**
a later track that meets its area is 12, and §12.8's waiting track is not taken over it (its specks and overlay draw on
after its segment's steps). **The clock:** **τ = τ0 + j**, j the segment's local step (§5.4: 0 before the segment, n
after it). The schedule and the paths read τ, never an eased value; e = E[j] feeds only lvl(j) and the overlay (§13.8).

**The tile record** (48 B at `src`, inside the cache, every rule 5 at the walk):

| offset | field |
|---|---|
| 0 · 1 | **tw** u8 · **th** u8: each 2, 4 or 8, tw·th ≥ 16 |
| 2 | **flags** u8: bit 0 **TAKE** · 1 **USE** (not both) · 2 **LAND** (tiles land from `new`) · 3 **OLD** (specks of the old screen's tiles) · 4 **NEW** (specks of the new screen's tiles; needs LAND) · 5 **GLOW** · 6 **GLOW ALL** (needs GLOW) · 7 zero |
| 3 | **form** u8: bits 0–1 the schedule (0 random · 1 sweep · 2 radial · 3 bolt column) · bits 2–3 the path (0 flock · 1 drift · 2 radial · 3 twinkle) · bits 4–5 the draw (0 dot · 1 streak · 2 fragment; 3 is 5) · bits 6–7 zero |
| 4 · 6 | **lift0** u16 · **land0** u16 |
| 8–11 | **span** u8 · **jit** u8 · **lag** u8 · **lspan** u8 |
| 12 · 14 | **cx** s16 · **cy** s16: the schedule's direction (sweep: each −128..127), centre (radial, area px) or weights (bolt column: each ≥ 0); random: each 0 (else 5) |
| 16–19 | **life** u8 · **nlife** u8 · **flight** u8 (each 1..255) · **lv** u8 (bits 0–3 hi, 4–7 lo: the specks' levels) |
| 20–23 | **sw** u8 · **sh** u8 (each 1..4) · **m** u8 (1..4 with twinkle, else 1) · **slag** u8 (1..255 with streak, else 0) |
| 24 · 25 | **dep** u8 (bits 0–3 D in px, read by modes 1 and 2 — mode 0 takes it unread, with no rule; bits 4–5 the mode 0..2 (3 is 5), bits 6–7 zero) · **G** u8 (1..15 with GLOW, else 0) |
| 26 | **ov** u16: the overlay segment's off4 (§13.8), 0xFFFF none |
| 28 · 30 | **sb** u16 (the specks a step may draw) · **vb** u16 (the streaks' visits a step, in 16s; 0 without streak) |
| 32 | **P[8]** s16: the path's parameters (§13.7) |

Twinkle takes only the dot; the fragment needs NEW and no OLD; the streak and the bolt-column schedule need bit 19 and
the overlay needs it (each 5 without). Every P a path does not use is 0, radial's P3 is 0..4096 and its P5 0 or 1 (each
5). **The read range:** the tile record, its overlay segment and that segment's record, and a LINES segment's MESH or
BOLT record are in the instance's first read range (§5.6); each is walked once at the opening walk, and a cache write
that meets one closes the instance. **The grid** on this lens, over the area (l, t, Wa, Ha): cols = ⌈Wa / tw⌉, rows
= ⌈Ha / th⌉, T_n = cols·rows (≤ 19,200: tw·th ≥ 16 inside 640 × 480). Tile **p = r·cols + c** (column c, row r) is the
pixels [l + c·tw, l + (c + 1)·tw) × [t + r·th, t + (r + 1)·th) inside the area; its **home** H_p = (16·c·tw + 8·tw,
16·r·th + 8·th) and its centre in px (cx_p, cy_p) = (c·tw + tw/2, r·th + th/2), both area-relative. With an even l
every tile starts on a byte; a nibble only at an odd right edge. A tile is **lit** in a picture when any of its pixels
there is not 0: **old** lit is the mask's (§13.4); **new** lit is the live shadow's (§7.3's `new`) at the step.

### 13.4 The mask: TAKE and USE

Each lens keeps **one mask** in the context: a bit a tile (≤ 19,200 bits, 2,400 B) and the **grid it was taken on**
(l, t, tw, th, cols, rows) with a **taken** mark. **TAKE** (flags bit 0): at the instance's first drawn step — base
b = 0, whichever k that step draws (§7.2) — before the step writes anything, each tile's bit is set to whether the tile
is lit in the base picture (the framebuffer over the area), the grid is stored and the mask marked taken; a later TAKE
on this lens overwrites it whole. **The old-lit bit** a step reads: with TAKE or USE (bit 1), the mask's bit of tile p
when the mask is taken and its grid equals this track's on this lens, else 0; with neither, 0. **A USE with no TAKE** —
nothing taken since the last release point, or a grid that differs — therefore reads every tile as unlit: no tile
stands, and the track paints its whole area from the shadow, σ and τ from its first step. **Cleared** (taken := false)
at every release point, in the settlement beside the instances' ending (FB_RELEASE, a fresh acquire, mode 11, a lapse
when noticed), and at boot; **not** at a close, a keyframe or LAND: a USE reads the last TAKE, which in real use is its
own out half's (a second act's out half closes the first act's in half in its close pass, then takes again). Each lens
takes from its own framebuffer; LEFT cannot report it. Its six answers are §13.14's first row.

### 13.5 The schedule

Tile p has a **key ζ_p** (0..4095), a **lift** and a **land** step, functions of σ, p, the grid and the record — never
of the step. With **jit_p = H3(σ, p, 1) mod (jit + 1)**: **lift_p = lift0 + ((ζ_p·span) >> 12) + jit_p** and **land_p =
max(lift_p + lag, land0 + ((ζ_p·lspan) >> 12) + jit_p)** — so land_p ≥ lift_p. The forms:
- **random (0):** ζ_p = H3(σ, p, 0) & 4095.
- **sweep (1):** π_p = cx_p·cx + cy_p·cy; πmin, πmax the least and greatest π of the four corner tiles (c ∈ {0, cols −
  1}, r ∈ {0, rows − 1}); ζ_p = 0 when πmax = πmin, else ((π_p − πmin)·4095) / (πmax − πmin).
- **radial (2):** with dx = |cx_p − cx|, dy = |cy_p − cy|, **ρ_p = max(dx, dy) + ((3·min(dx, dy)) >> 3)**; ρmax the
  greatest ρ of the four corner tiles; ζ_p = 0 when ρmax = 0, else (ρ_p·4095) / ρmax.
- **bolt column (3):** the overlay is a BOLT whose start does not move (its dx = dy = 0, and dxR = 0 on a per-lens track;
  else 5). The schedule's channel is the overlay's main channel (§13.8) at flicker phase 0 and whole — the same for the
  act. On tile row r, rows [r·th, (r + 1)·th) (area px), the channel's range [xlo, xhi] is the least and greatest x
  (px, a node's x >> 4) of the endpoints of every channel segment whose y range (its endpoints' y >> 4, inclusive)
  meets the tile row's; a row no segment meets is off the channel. On the right lens the channel's x is taken after the
  bd shift (§13.8). **ζ_p = min(4095, cx·(r·th) + cy·δ_p)**, δ_p = 0
  when xlo ≤ cx_p ≤ xhi, else the distance to the nearer of xlo and xhi; on a row off the channel ζ_p = 4095.

**Standing** = old lit and τ < lift_p. It is the only state that keeps the base, and it never returns: τ only grows, and
an in half continues the out half's τ (§13.11).

### 13.6 A step, from base b to k

At step k (τ = τ0 + j(k)), on this lens:
1. **TAKE** when b = 0 (§13.4).
2. **The tile pass**, tiles in index order. Each is **standing** (none of its pixels written), **landed** (LAND and τ ≥
   land_p: its pixels take the shadow's at the same place, a byte copy; with GLOW and the tile new lit, or with GLOW ALL,
   while α = τ − land_p < G each pixel v becomes **v + ((15 − v)·(G − α)) / G**, a pixel at a time through a 16-entry
   table built from α for the tile) or **cleared** (every pixel 0).
3. **The specks** (§13.7), **then the overlay** (§13.8): each pixel they write lies inside the area and on no standing
   tile, and is written as max(its value, the ink).

**Fold.** A tile standing at k stood at every earlier step of the act (its old-lit bit is fixed and τ < lift_p held for
every smaller τ), so none of its pixels has been written since the act's first step: it holds the base at any b. Every
other pixel is written at k from the mask, the shadow at k, σ and τ alone. So a present that draws k from any b draws
what drawing every step would have left — §7.2's rule needs no new condition — and a phone frame written under the in
half shows in the landed tiles at the next step (§7.11). The base at an in half's first step is the out half's last pose
(§7.2): with the halves' parameters equal (§13.11), a tile standing there stood through the out half and holds the old
screen; any other tile is rewritten.

### 13.7 Specks: which tiles, their paths, draws and depth; the bounds

**At most one old and one new speck a tile.** kept_p = (H3(σ, p, 3) & 255) < density (256 keeps all, 0 none). An **old
speck** when OLD, old lit, kept and 0 ≤ τ − lift_p < life: its age **a = τ − lift_p**. A **new speck** when NEW, new lit,
kept and −nlife ≤ τ − land_p < 0: **a = τ − land_p** (negative; it reaches home as its tile lands). Both may draw at one
step. **Free stars** q =
0..S − 1 use the key p* = 0x40000000 + q in place of p: **a = (τ + (H3(σ, p*, 1) mod life)) mod life**.
**The level** (hi = lv & 15, lo = lv >> 4): an old speck or a star **(hi·(life − a) + lo·a) / life**, a new speck
**(hi·(nlife + a) − lo·a) / nlife** — old ones fade as they age, new ones brighten toward home; a star's is then
⌊ℓ·lvl(j) / 15⌋. A speck whose ℓ is 0 draws nothing.

**The paths** give the position Q(a); h = H3(σ, p, 4) (a star: p*), and **s(a) = sm(min(|a|, flight)·4096 / flight)**:
- **flock** (P0, P1 the cloud's centre, px · P2 its orbit, px · P3 the orbit's rate · P4 the cloud's radius, px · P5 its
  spin at the rim · P6 the swirl, Q12 · P7 the breath, Q12): **C** = (16·P0 + ((16·P2·cos(P3·τ)) >> 14), 16·P1 + ((8·P2·
  sin(2·P3·τ)) >> 14)) — a figure eight; β = (P7·sin(2·P3·τ)) >> 14, Rx = (16·P4·(4096 + β)) >> 12, Ry = (16·P4·(4096 −
  β)) >> 12 — the cloud breathes, wide then tall; ρ = h & 4095, α = (h >> 12) & 1023, **θ = α + ((τ·P5·(4096 + ((P6·(4096
  − ρ)) >> 12))) >> 12)** — the inside swirls faster; the target **T** = (Cx + ((((Rx·ρ) >> 12)·cos θ) >> 14), Cy +
  ((((Ry·ρ) >> 12)·sin θ) >> 14)). A tile's speck **Q = H_p + (((T − H_p)·s(a)) >> 12)** (each coordinate): it leaves
  home into the cloud over `flight` steps, or flies home out of it; a star Q = T.
- **drift** (P0, P1 the wind, 1/16 px a step · P2 the speed's spread, Q12 · P3 the rise, 1/256 px a step² · P4 the
  turbulence, 1/16 px · P5 its rate · P6 = P7 = 0): κ = 4096 + ((P2·((h & 4095) − 2048)) >> 11), φ = (h >> 16) & 1023,
  θ = a·P5 + φ; **Q = H + (((a·P0·κ) >> 12) + ((P4·(sin θ − sin φ)) >> 14), ((a·P1·κ) >> 12) − ((P3·a·a) >> 4) +
  ((P4·(cos θ − cos φ)) >> 15))** — Q(0) = H exactly; a new speck (a < 0) rides in along the same path. A star's home: (16·((g &
  0xFFFF) mod Wa) + 8, 16·((g >> 16) mod Ha) + 8), g = H3(σ, p*, 2).
- **radial** (P0, P1 the centre, px · P2 the outward acceleration, Q12 a step² · P3 where an arriving speck starts, Q12
  of the way out from the centre, 0..4096 · P4 the stars' birth radius, px · P5 the direction, 0 out or 1 in · P6 = P7 =
  0): C = (16·P0, 16·P1), R = H − C, **out(a) = H + ((R·P2·a·a) >> 12)**, **in(a, L) = C + ((R·(4096 − ((4096 − P3)·a·a)
  / (L·L))) >> 12)**. P5 = 0: an old speck or a star out(a) (accelerating away), a new speck in(a, nlife) (from near the
  centre, slowing into home); P5 = 1 (Back's form): an old speck or a star in(a, life), a new speck out(a). A star's
  home: C + ((((16·P4·(g & 4095)) >> 12)·cos(g >> 12)) >> 14, (((16·P4·(g & 4095)) >> 12)·sin(g >> 12)) >> 14), g =
  H3(σ, p*, 2).
- **twinkle** (P0..P7 = 0; m spots a speck): spot q (0..m − 1) at g = H3(σ_t, p, (τ << 2) | q), σ_t = H2(σ, 0x7A11):
  **Q = (16·(c·tw + (g & (tw − 1))) + 8, 16·(r·th + ((g >> 8) & (th − 1))) + 8)** — a new spot in its tile each step; a
  star: one spot at (16·((g & 0xFFFF) mod Wa) + 8, 16·((g >> 16) mod Ha) + 8), g = H3(σ_t, p*, τ << 2).

**The draws** (form bits 4–5), each pixel max-blended, inside the area, on no standing tile:
- **dot:** at each position a sw × sh block at level ℓ whose top-left pixel is (l + (Qx >> 4) − ((sw − 1) >> 1), t +
  (Qy >> 4) − ((sh − 1) >> 1)).
- **streak:** the line (§13.2) from Q(a_t) to Q(a) at ℓ, **a_t = max(a − slag, 0)** for an old speck or a star and
  **max(a − slag, −nlife)** for a new one: the tail behind where it came from.
- **fragment** (new specks; S = 0, 12): the shadow's tile p, its pixels inside the area, drawn with its top-left at
  (l + (Qx >> 4) − tw/2, t + (Qy >> 4) − th/2) through `make_lut(ℓ)`, a source 0 not drawn — the new picture's own
  piece flying home.

**Depth** (dep): the **right lens** adds 16·δ to every x of a speck (its positions and its streak's tail); the left lens
none: horizontal offsets only, the same content (`CLAUDE.md`). Mode 0 δ = 0; **1** δ = (H3(σ, p, 5) mod (2D + 1)) − D (a
star: p*) — each speck on its own plane within ±D; **2** δ = −(D·|a|) / L, L = nlife for a new speck, else life — it
comes toward him as it ages (Damage's sign: a smaller disparity is nearer, `Transport.kt` 234).

**The order and the bounds.** Stars q = 0..S − 1 first, then tiles in index order, a tile's old speck before its new
one. Each speck that draws (ℓ ≥ 1) counts one — a tile's old and new speck two, so a step draws at most 2·T_n + S
(38,655 at 480 and 4 × 4: sb's u16 holds every count); once **sb** have drawn, no further speck draws this step. Each visit of a streak counts one; once **16·vb** have been
made, no further streak visit is made this step (a line may stop part-way). Both bounds are the phone's to set (§13.11):
its model counts what every step draws on each lens and sets them at or above the largest, so in its programs no bound
stops a draw. They are what make the budget's term bound a step by its content rather than by every tile (§13.9).

### 13.8 LINES (verb 10): MESH, BOLT, and the overlay

**The segment** (bit 19; without it verb 10 is 5): kinds **0 MESH**, **1 BOLT** (else 5). It uses `src` (the record),
xL/xR, y, dxL/dxR, dy (the anchor (X(j), Y(j)), area-relative px, as GLYPHS' offsets, §7.6), lvl0, lvl1 (the level ℓ,
eased; 0..15 at every step, 12), h0 (σ; opt bit 7 mixes the tag), w0, w1, aux0, aux1; every other field 0 (5); opt
bit 7 only. **Absolute:** every pixel it writes is a function of its record, parameters, σ and step, so it runs in any
version-2 program — played or bound, OWN or not; it is not in place and does not paint its whole area (a level backdrop
makes it a track that does); its lines max-blend onto what the earlier tracks of the step left. A LINES track that meets
an in-place track's area is 12, waiting out its move or not (§12.8): it never repaints what it drew. TILES' overlay is
TILES' own. A LINES track's clock is j, and through its WAITs it follows §5.4; a
RETARGET of an instance with a LINES track is 12 (§7.2's shape rule); END paints its state at step T with this renderer,
as GLYPHS' (§7.2). Its lines count visits against the record's **vb** (16·vb a step).

**MESH.** The scale **s = w0 + (((w1 − w0)·e + 2048) >> 12)** (Q8, 256 = 1; 0..8,192 at every step, 12); the angle about
Y **θ = aux0 + (((aux1 − aux0)·e + 2048) >> 12)** (aux0, aux1 read as s16; mod 1024). The record (inside the cache, 5):

| offset | field |
|---|---|
| 0 · 1 | **type** u8 (0 CONTOURS · 1 EDGES) · **cstep** u8 (CONTOURS: a connector at every cstep-th point, 0 none; EDGES 0) |
| 2–15 | **f** u16 (1..4096, px) · **near** u16 (1..32,767) · **dist** s16 · **eye** u16 (0..1024) · **tilt** u16 (0..1023, about X) · **depth** u16 (CONTOURS: the half-thickness, 0..32,767; EDGES 0) · **vb** u16 |
| 16 · 18 | **count** u16 (CONTOURS: the loops ≥ 1; EDGES: the vertices ≥ 2) · **ne** u16 (EDGES: the edges ≥ 1; CONTOURS 0) |
| 20 | CONTOURS: count × `{ n u16 (2..1024) · n × (x s16 · y s16) }`; EDGES: count × `(x s16 · y s16 · z s16)`, then ne × `(a u16 · b u16)`, each index below count |

Model units; y grows downward. **A point** (X, Y, Z) on this lens, with cθ, sθ, cψ, sψ the table's cos and sin of θ and
of ψ = tilt: X1 = (X·cθ + Z·sθ + 8192) >> 14, Z1 = (Z·cθ − X·sθ + 8192) >> 14; Y2 = (Y·cψ − Z1·sψ + 8192) >> 14, Z2 =
(Y·sψ + Z1·cψ + 8192) >> 14; Xs = (X1·s + 128) >> 8, Ys = (Y2·s + 128) >> 8, Zs = (Z2·s + 128) >> 8; **Zc = Zs + dist**.
**Each lens projects from its own eye:** Xe = Xs + eye on the left lens, Xs − eye on the right; the point lies at
**(16·X(j) + 8 + (16·f·Xe) / Zc, 16·Y(j) + 8 + (16·f·Ys) / Zc)** — true stereo by horizontal offsets alone, one model.
A point with **Zc < near** is behind: every line that uses it is skipped. **The lines**, in this order (it decides
which of them `vb` leaves undrawn): CONTOURS, loop
by loop, with the front points F_i = (x_i, y_i, −depth) and back points B_i = (x_i, y_i, +depth), for i = 0..n − 1: F_i →
F_(i+1 mod n); with depth > 0 then B_i → B_(i+1 mod n), and, when cstep ≥ 1 and i mod cstep = 0, F_i → B_i (with depth 0
the front loop alone). EDGES: edge k = 0..ne − 1 from vertex a to vertex b. Each at level ℓ. No point buffer: a loop is walked
once, each point projected once and carried to the next line; an EDGES line projects both its ends (I).

**BOLT** (the record, 16 B, inside the cache, 5): `d u8 (1..5) · br u8 (0..3) · fl u8 (1..255) · halo u8 (bits 0–3 hl,
4–7 zero) · amp u16 (0..16,383, 1/16 px) · bd s8 (−16..16, px) · 0 u8 · vb u16 · 0 × 6`. **The start** S = (X(j), Y(j))
(eased, px), **the end** E = (aux0, aux1) read as s16 (area-relative px, fixed), **the leader's progress** Pr = w0 +
(((w1 − w0)·e + 2048) >> 12) (0..4096 at every step, 12), the phase **φ = ⌊clock / fl⌋** (the clock j; inside TILES, τ).
- **The main channel:** 2^d + 1 nodes, N_0 = 16·S + 8 and N_(2^d) = 16·E + 8 (each coordinate). The **offset axis** is x
  when |E.y − S.y| ≥ |E.x − S.x|, else y. For λ = 1..d, with h = 2^(d − λ), each m = h, 3h, 5h, … below 2^d: N_m = the
  midpoint ((N_(m−h) + N_(m+h)) >> 1, each coordinate) moved on the offset axis by **((amp >> (λ − 1))·w) >> 15**, w =
  H3(σ, m, φ) & 0xFFFF read as s16 — the shape re-rolls every fl steps.
- **Branches** b = 1..br: the fork f_b = 1 + (H3(σ, 0x100 + b, 0) mod (2^d − 1)); the end E_b = N_(f_b) + ((16·E + 8 −
  N_(f_b)) >> 1) (each coordinate), moved on the offset axis by +amp when H3(σ, 0x100 + b, 1) & 1, else −amp; its nodes
  by the same displacement at depth d_b = max(d − 2, 1) from N_(f_b) to E_b, with the key 0x100·b + m in place of m.
- **Drawn:** u = Pr·2^d, g = u >> 12, fr = u & 4095; main segments k < g whole (N_k → N_(k+1)), then, when g < 2^d and
  fr > 0, N_g → N_g + (((N_(g+1) − N_g)·fr) >> 12); then each branch whose fork f_b ≤ g, whole. Each segment is the core
  line at ℓ, then, when **ℓ_h = ⌊hl·ℓ / 15⌋** ≥ 1, the same line moved −16 and then +16 on the offset axis at ℓ_h (a
  halo). The right lens adds 16·bd to every x.

**The overlay** (TILES' `ov`). A 40-B version-2 segment (§7.2's layout) in the cache: verb 10, its steps, ease, table,
pref0 and pref1 all 0, every other field a LINES segment's — every rule on it 5 at the TILES walk (nothing substitutes
into it, so its eased ranges are decided over TILES' j = 0..n there: it has no j of its own, and a value out of range at
any of them refuses the tile record, 5). It is drawn after the specks, at TILES' j with
TILES' e = E[j] over TILES' n: its eased values run from its own start values to its end values and may fall (lvl1
below lvl0: Lightning's strike, §13.12); its clock is TILES' τ (a flicker runs on across the halves); σ its own h0 (opt
bit 7 mixes the tag); its anchor relative to TILES' area on this lens (xR on a per-lens TILES track); its pixels skip
standing tiles. It and its record are in the instance's read range (§13.3).

### 13.9 The walk's refusals in order, the budget's terms, the largest accepted case

**The order** is §7.2's, each new check at its place: … slot and period (12) → **the walk (5):** the header; each
segment's verb (9 without bit 18, 10 without bit 19, above 10: 5), kind (TILES 0; LINES 0 or 1), unused fields, opt bits,
pref codes; the context rules (TILES only in an OWN program); TILES' backdrop (none) and ease (never falls); every
record — the tile record (§13.3's table and rules), its overlay segment and that segment's record, a LINES segment's
MESH or BOLT record (§13.8), each inside the cache and well formed → **areas (2)** → **the none-backdrop rule (2)** →
**the values (12)** in §7.2's order: the in-place shape (§7.2) with TILES among the in-place tracks, §12.8 not taken over
it and a LINES track that meets an in-place track's area refused; then per segment: TILES — w0 above 256, w1 above 255,
S ≥ 1 with a fragment, an odd left edge, an eased level past 0..15; LINES — an eased level past 0..15, MESH's scale past
0..8,192, BOLT's progress past 0..4096 → **the step budget (12)** → the
capture range (5) → the thread and flags at first use (11). A SET naming TILES, a fire and a COMMIT naming TILES: 5;
LINES is taken wherever a version-2 verb is (a SET walks no named record). RETARGET: 12 for both (§7.2's shape rule).

| verb | uses (besides verb, steps, ease, table, pref0, pref1) | opt bits |
|---|---|---|
| TILES | kind, src, h0, lvl0, lvl1, w0, w1, aux0 | 7 |
| LINES | kind, src, xL/xR, y, dxL/dxR, dy, lvl0, lvl1, h0, w0, w1, aux0, aux1 | 7 |

**The terms** (§7.12's sum and cap; A, Wa, Ha and T_n the larger lens's; unsigned 64-bit):
- **TILES: 4·A + 128·T_n** (beside §7.12's 1,024 a track, which every track carries), **+ 10·A with GLOW**, plus the
  specks' (sb counts a tile's old and new speck two) — dot **sb·(192 + 12·m·sw·sh)** · streak **sb·512 + 24·16·vb** ·
  fragment **sb·(192 + 12·tw·th)** — plus the overlay's (below, at 24 u a visit), plus with the bolt column **256·(2^d +
  1) + 16·2^d·rows**.
- **LINES: MESH 1,024 + 512·Np + 128·Ne + 20·16·vb**, Np the points projected a step (CONTOURS Σn, twice with depth > 0;
  EDGES 2·ne) and Ne the lines (CONTOURS 3·Σn with depth > 0, else Σn; EDGES ne) · **BOLT 1,024 + 256·Nb + 128·Ne +
  20·16·vb**, Nb = (2^d + 1) + br·(2^(d_b) + 1) and Ne = 3·(2^d + br·2^(d_b)).
- **The 1,024** in LINES' two terms is §7.12's own, written out and not added a second time: a LINES track carries one.
  An overlay carries one of its own beside its TILES track's, and its visits are charged at 24 u: it adds 1,024 +
  512·Np + 128·Ne + 24·16·vb for a MESH, 1,024 + 256·Nb + 128·Ne + 24·16·vb for a BOLT.
The rates (I, as §7.12's): 4 u a pixel of the area (the TAKE's read, the tile pass's copy or fill, the shadow's lit
tests); 64 u a tile in each of the step's two passes over the tiles (its key, lift, land and keep); 192 u a speck's path (a
streak's twice, Q(a_t) and Q(a), with its line's 128-u setup: 512 u); 10 u a pixel written a pixel at a time (GLOW's among them) and 2 u its standing test, so 12 u a speck pixel and 24 u a visit inside TILES,
20 u outside; 128 u a line's setup (its division); 512 u a projected point; 256 u a bolt node. **Why the bounds:** a term
that counts every tile a speck refuses Swarm at 480 on every page (8.3 M at 4 × 4), and an edge's projected length is not
bounded by its model length (an off-axis edge near the near plane spreads without limit), so a term from the mesh alone
must count each line its clip's whole extent — 7.5 M for the logo; the bounds the phone sets from its model make the
terms tight (§13.7).

**The largest accepted cases** (one instance at the cap, 640 × 480, 4 × 4; I): TILES' fixed part is 3.69 M (4·A +
128·T_n = 3,686,400, and the track's 1,024), leaving (8,000,000 − 3,687,424) / 240 = 17,969 specks of 2 × 2 dots (1 × 1
dots, / 204: 21,140, every tile's old speck and 1,940 more); LINES alone about 400,000 visits (800,000 pixels), or a mesh
of about 11,000 points with no visit.

**The designed programs** (I; the larger half with LAND counted, full width; lit tiles from `ANIM-B2-spec.md` §2.9; at
4 × 4, and where 4 × 4 passes 80 % of the cap at 8 × 4, else 8 × 8 — by the share alone; the phone's per-act pick asks
for 19 frames too and may play a coarser grid, §13.11;
`private/build087/work-ac387/budget13.py` with the streak's and GLOW's terms, `work-ACF/acf.py`):

| program | 352: median · p90 · book page | 480: median · p90 · book page |
|---|---|---|
| Swarm (2 × 2 dots) | 3.86 · 4.60 · 4.66 (8 × 4) M | 5.21 · 6.08 · 5.98 (8 × 4) M |
| Dust (2 × 1 dots) | 3.35 · 3.68 · 5.24 M | 4.54 · 4.93 · 4.21 (8 × 4) M |
| Hologram (twinkle, 2 spots) | 3.77 · 4.44 · 4.39 (8 × 4) M | 5.08 · 5.87 · 5.66 (8 × 4) M |
| Vector 3D (the logo, 324 points) | 3.55 M | 4.62 M |
| Hyperspace (12-px streaks, 48 stars) | 4.53 · 5.76 · 3.87 (8 × 8) M | 6.05 · 5.05 (8 × 4) · 5.01 (8 × 8) M |
| Lightning (d 5, three branches, GLOW) | 5.37 M | 6.04 (8 × 4) M |
| Arc (a bolt over the band, beside the pan's own) | + 0.05 M | + 0.05 M |

Every designed program keeps at least 20 % of the cap at the grid the phone picks; a transition's halves count as the
larger (§7.12's chain rule).

### 13.10 Capabilities, flags, telemetry, the ladder

- **DamageCaps bit 18 (TILES):** verb 9 — the grid, the mask, the schedule's random, sweep and radial forms, the tile
  pass with LAND and GLOW, the specks' four paths, the dot and the fragment, depth, the bounds. **Bit 19 (LINES):** verb
  10 — the line, MESH, BOLT — and, with bit 18, the streak, the overlay and the bolt column. **The sine table** with sin,
  cos and sm (§13.2) is in a build with either bit: the specks' flock, drift and radial paths and s(a) read it, and so
  does MESH. Verb 9 needs bit 18 alone and verb 10 bit 19 alone: no other capability bit, bit 14 among them, beyond what
  every version-2 verb under EFFECTS already asks. Each ships alone: a TILES build without bit 19 refuses those three
  (5), a LINES build without bit 18 runs LINES alone. A build with TILES on the second image's word (`0x13fdff`,
  §12.10) reports **features `0x17fdff`**, and one with TILES and LINES **`0x1ffdff`**.
- **No flag bit** (both are version-2 verbs gated by EFFECTS, as C3's; a disarm closes nothing, §7.9), **no telemetry
  field, no reason, no ladder stage**: the phone offers them at stage 5 and above when the bits are reported.
- **Without its bit** the image refuses the verb as C4 does (5) and the phone never sends it.

### 13.11 The phone's rules (phone code; none of it is firmware)

- **Two halves; the out half reads nothing of `new`.** An out half's TILES has TAKE and none of LAND, NEW, GLOW or the
  fragment: what it vacates shows 0 (no light) and its specks and overlay; only the in half (PLAY-AFTER, after the
  arriving frame is complete, §7.11) lands tiles from `new`. Its tracks cover the out half's owned rect (§7.11).
- **The in half carries the motion on** from the out half's step T: the same area, tile size, σ in h0 (**opt bit 7
  never set on a transition's TILES or overlay**: the halves' tags differ), schedule (form, lift0, span, jit, cx, cy),
  life, nlife, flight, levels, path and its parameters, draw and depth; **τ0 = the out half's τ0 + its TILES steps**;
  USE (TAKE stays the out half's), unless the out half leaves no tile standing at its T (Hyperspace); the overlay from
  the out half's end values — both forms: x = its x + dx, y = its y + dy (dx, dy 0 on a bolt column), w0 = its w1, its
  seed; MESH: aux0 = its aux1 (the angle), lvl0 = its lvl1; BOLT: aux0 and aux1 (E) unchanged, and its level its own,
  lvl0 to lvl1 (Lightning's strike, §13.12) — with TILES' table continuing the out half's curve where a value carries.
  So standing tiles stand on, lifted ones stay lifted, old specks fly on at
  their ages, the overlay moves on, and new tiles land through the same motion.
- **The bounds:** sb and vb (the tile record's, the overlay's and LINES' record's) are set at or above the largest count
  its model draws on either lens at any step; the model logs any step a bound would stop (none should).
- **The per-act pick** (D28): the tile size from the panel mirror and the frame it writes — the first of 4 × 4, 8 × 4
  and 8 × 8 whose term keeps 20 % of the cap and whose act plays 19 frames at the tier's length under `Auto`
  (`MOTION.md` §7); where none does both, of those that keep the 20 % the one that plays the most frames, the finer on a
  tie. An in half with OLD and NEW counts a tile lit in both pictures twice (D35). An act that does not keep the 20 % even
  on 8 × 8 leaves the effect out of its pick. `sb` is the count of the fullest step and an eighth more, where the term
  holds it; what the phone has not painted yet when it counts (the bars' rows, what a notice box covers) is in `sb` as
  fully lit and not in the step's time.
- **Behind the standing text** (D28): a mesh needs a hole ahead of its projected radius (Vector 3D's radial schedule);
  a bolt needs its own channel lifted as the leader reaches it (Lightning's bolt column).
- **Gates:** Swarm, Dust and Hologram need bit 18; Vector 3D, Hyperspace and Lightning bits 18 and 19; Arc bit 19; each
  at stage 5 and above, else not offered and the journal says why. Records in the act's 2 KiB slot (≈ 100–250 B a half);
  the logo's mesh in the +1 KiB resident block beside the emblem block (D27, D28), written and read back as that block;
  no cache write into an open instance's read range (§7.11's Pacing). The first read range is one interval (§5.6), so
  an act in the slot farther from the logo's block spans the nearer slot, and the next act's record write there waits
  for its in half to end — unless the block lies between the two slots (the cache map's choice).
- **Back:** Dust's wind from the other side, Vector 3D's spin reversed, Hyperspace inward (radial P5 = 1); Swarm,
  Hologram and Lightning play their forward form.
- **The fit:** each half's step from the term's content at the measured rates once the 114's field 9 has them (§7.12);
  `Auto` frames by D27 (1). **MotionSim** models TILES, the mask, LINES and the overlay from this text; the mirrors and
  the truth oracle draw them as every verb.

### 13.12 The effects as worked examples (both halves each; not normative bytes)

At 352 for the 450-ms tier at P 16 (28 frames); the area the panel's full width; 4 × 4 tiles; σ the act's seed in h0;
the in half's τ0 the out half's steps. A late in half finds the out half done at step T (§7.7) and starts from that pose.
What shows before the frame is in is the out half's last pose, held for as long as the frame takes past its T: Swarm's
specks and Hyperspace's stars stopped mid-flight on black; Vector 3D's logo stopped mid-turn on black; Dust's and
Hologram's part-dissolved text with its dust or glitter stopped; Lightning's bolt in its black channel.

**Swarm** (Select, Back, Lock). *Out* (9): TAKE, OLD, flock, 2 × 2 dots, a sweep left to right (cx 127, cy 0) with lift0
1, span 6, jit 2 — every old tile lifted by τ 9; life 20, flight 6, levels 15 → 0, depth mode 1 with D 3; the cloud at
(320, 176) on a 60-px figure eight (P3 24), radius 90, spin 40 at the rim, swirl 4096, breath 1,200. The old text peels
off left to right into a drifting, folding flock; **by T the flock is on black** — what shows before the frame is in.
*In* (19): USE, LAND, OLD and NEW, the same schedule; land0 10 with lspan 14 on the same sweep; nlife 19. The old specks
fly on in the same flock, fading with age, while each new lit tile's speck brightens in it and flies home, its tile
landing as it arrives, left to right (a tile lit in both pictures has both specks: its old one flies on while its new
one leaves the cloud for home); LAND. **Through the motion:** the flock the old text became settles into the new
text — one cloud, one motion, its population turning over inside it. (D28's other landing form, the new tiles' own pieces
flying home, is the fragment draw; it draws no old specks, so in that form the out half's flock is spent by its T: his
look on the first clip decides.)

**Dust** (Select, Back, Lock). *Out* (8): TAKE, OLD, drift (wind P0 = 40, 2.5 px a step; spread 1,024; rise 24;
turbulence 24 at rate 96), 2 × 1 dots, life 8, levels 15 → 0; a sweep from the windward edge, lift0 1, span 22, jit 3: a
ragged front crosses about a quarter of the screen, the lifted text blown off as dust that rises and fades over eight
steps **behind** the standing text, the swept tiles black. *In* (20): USE, LAND, OLD, the same; land0 11, lspan 13: the
front crosses the rest while a second front starts at the windward edge and catches up, the new screen developing behind
the storm; the last tiles land by about τ 26; LAND. *Back:* the direction negated.

**Hologram** (Select, Back, Lock). Per tile old → sparkle → new (Scramble's one-place schedule, D24 A). Random keys,
lift0 1, span 18, lag 6; twinkle with m 2, 1 × 1 dots, life = nlife = 6, levels 15 → 6. *Out* (9): TAKE, OLD: about
two-fifths of the tiles turn to glitter (cleared, two dots a step in the tile). *In* (19): USE, LAND, OLD, NEW: the
rest turn, and each tile glitters for six steps and lands as new — lag 6 = life = nlife puts a tile's old and new
windows on the same steps, so a tile lit in both pictures shows both glitters at once (the same spots, at the brighter
of the two levels; old then new would need lag ≥ life + nlife); all landed by τ 25; LAND. Drawn on the glasses from a seed for one transition, standing in for no
picture's levels, so not the forbidden dithering (`CLAUDE.md`).

**Vector 3D** (Select, Back, Lock). The logo (CONTOURS, 162 points in 16 loops, depth 24, cstep 4; f = dist = 1,000,
near 100, eye 3: about 6 px of disparity across the logo; tilt 40). *Out* (10): TAKE, a radial schedule from (320, 176),
lift0 1, span 9, jit 1: a hole opens from the centre; the overlay spins one turn (aux0 0 → aux1 1,024) and grows from
0.2 to 1 (w0 51 → w1 256), kept inside the hole by the phone's model; by T the logo spins alone on black. *In* (18): USE, LAND, land0 11, lspan 10 on the same radial keys: the new screen lands from
the centre outward behind the logo while it spins on (1,024 → 2,048) and flies past him (256 → 2,560, out past the
area's edges), its level 15 → 0; LAND. *Back:* aux1 below aux0.

**Hyperspace** (Select, Back, Lock). *Out* (10): TAKE, OLD, radial path (acceleration 40) and radial schedule (lift0 1,
span 3), streaks with slag 2, life 6, depth mode 2 (D 6), 48 stars born within 40 px of the centre at level 15: the old
text itself becomes stars that streak outward and come toward him, all gone by τ 10. *In* (18): LAND, NEW, the radial
path in (P3 400), nlife 10, land0 11, lspan 12: new tiles' streaks start near the centre and slow into their homes, the
screen landing from the centre outward; the stars run on and fade (lvl 15 → 0); LAND. *Back:* P5 = 1, inward.

**Lightning** (Select, Back, Lock). The overlay a BOLT from (320, 0) to (300, 351), d 5, three branches, flicker 2, amp
960 (60 px), hl 6. *Out* (8): TAKE, the bolt column (cx 8 per row px, cy 64 per px from the channel), lift0 1, span 10,
jit 1: the leader grows top to bottom (Pr 0 → 4096) at level 8 and the tiles on its channel lift as it reaches their row,
so it always draws in its own cleared channel. *In* (20): USE, LAND, GLOW (G 4), lag 3, land0 8, lspan 16, the same keys; the overlay the
same bolt (its end points, its seed and its whole leader, w0 = w1 = 4096) at its own level 15 → 0, on a TILES table that
holds the first step (E[1] ≤ 136) and reaches E[19] ≥ 3,960: the first step is the strike — the whole bolt at 15 with
its halo, up from the out half's 8 — the channel widens as tiles farther from it lift and land, each landing
tile glowing white and cooling over four steps, the bolt flickering and fading to 0 by τ 27; LAND. **On the beat:** the
film tool cues the act (`FILM-spec.md` §1.5); the engine knows no music.

**Arc** (Scroll; Main's bound pan at 352, Depth, P 16, T 19). One more track after the band's, over the band's per-lens
rects (its plane), backdrop none — inside the band track, which paints its whole area every step (§7.2's none-backdrop
rule) — a LINES BOLT of ⌈19/2⌉ = 10 steps then a WAIT of 9: from the leaving row's left edge (x 16; its y following the
row by the pan's first ten steps' displacement and ease) to the band's centre (aux0, aux1), d 4, no branch, flicker 1,
amp 64, hl 4, Pr 4096 throughout, level 15 → 0, opt bit 7 (each notch's tag a new bolt). It is clipped to the band
(D35). END paints level 0: nothing — step T is the rest picture exactly, as the truth oracle reads it.

### 13.13 Vectors: §13's part of the v7 set (inputs from `make_vectors.py`; expectations from the fork's `run_vectors.py --write`)

Every vector below carries the features words of the builds it can run on: a `v7-tiles-*` input and TILES' rows of the
`v7-tl-*` files **`[0x17fdff]` alone**, and every `v7-lines-*` input the build with both bits' **`[0x1ffdff]` alone**; `make_vectors.py` adds those sets to every earlier vector, whose expectations come back byte-identical
(nothing of §13 is reachable without its bits). `v7-tiles-overlay` carries `[0x1ffdff]` alone, accepted overlays and
their rules; an overlay on a build without bit 19 (5) is pinned at `[0x17fdff]` among TILES' record cases, with the
streak's and the bolt column's. Each is played at every step and, where it is in place, as a `"pair"`.

| vector | what it exercises |
|---|---|
| `v7-tiles-grid` | tw × th of {2, 4, 8} with tw·th ≥ 16, and 2 × 4 (5); odd Wa and Ha (part tiles, a nibble at the right edge); a per-lens track (each lens its grid); the largest grid (640 × 480 at 4 × 4; at 2 × 8 and 8 × 2 in `v7-tiles-largest`: 19,200 bits); an odd left edge (12) |
| `v7-tiles-record` | each tile-record rule refused (5): flags bit 7, NEW without LAND, GLOW ALL without GLOW; form bits 6–7, draw 3, twinkle with a streak or the fragment, the fragment with OLD; sw or sh 0 or 5, m, slag, vb not 0 without a streak, dep mode 3, G; ov outside the cache; a sweep's cx or cy outside −128..127, a bolt column's weights below 0, a bolt column with a MESH or with no overlay; a P a path does not use not 0, radial's P3 4,097 and P5 2; a cache write over the tile record, over the overlay segment and over its record, each closing the instance. The bolt column's cases, `ov` and the overlay's writes need bit 19: `v7-tiles-overlay`; twinkle with a streak too: `v7-lines-streak`; GLOW ALL without GLOW alone and the cache writes over the tile record: `v7-tiles-walk` |
| `v7-tiles-mask` | TAKE at the first drawn step on time and at a late first step (the same mask); USE in a PLAY-AFTER on time and late; USE with no TAKE (after FB_RELEASE, after mode 11: the whole area painted) and with a grid that differs; a second TAKE overwriting; TAKE with USE (5); both lenses' pictures different (the late first step and the lenses' different pictures: `v7-tiles-take`) |
| `v7-tiles-sched` | each form at every step — random; sweep in four directions and a zero one; radial with the centre inside and outside; the bolt column; jit 0 and 255; land by lag and by land0 + lspan; GLOW and GLOW ALL over α = 0..G. The bolt column needs bit 19: `v7-tiles-overlay`; jit 255: `v7-tiles-walk` |
| `v7-tiles-fold` | a `"pair"` for each schedule form, and one for each path with specks (`v7-tiles-specks-fold-*`); a phone frame written under the in half shown in its landed tiles at the next step. The streak, the overlay and the bolt column need bit 19: `v7-lines-fold-*` |
| `v7-tiles-specks` | each path (flock; drift; radial out and in, P5 0 and 1; twinkle, m 1 and 4) with each draw a TILES build takes (dots 1 × 1 to 4 × 4, the fragment), for old, new and star specks; density 0, 1, 128 and 256; life, nlife and flight 1; the level ramps, the stars' eased level and ℓ 0; specks over standing tiles skipped; max-blend over landed pixels; a tile lit in both pictures drawing its old and its new speck at one step; USE, τ0 and σ with the tag; a phone frame under the motion (new lit and the fragment read it); a `"pair"` a path with specks (`v7-tiles-specks-fold-*`). The streak needs bit 19: `v7-lines-streak` |
| `v7-tiles-depth` | modes 0 (D 9, taken unread), 1 (D 0 and 15) and 2 (D 7, 10 and 15), on one rect and per lens, with the fragment and twinkle; the left lens unshifted |
| `v7-tiles-bounds` | sb reached mid-step (below S, at S, between a tile's old and new speck, at the count) and one above the count (nothing stopped); specks of level 0 not counted; the whole panel at the cap with old specks of 2 × 2 dots drawn (sb 17,969 taken, 17,970 refused 12). vb's stop and a streak stopped part-way need bit 19: `v7-lines-streak` |
| `v7-tiles-edges` | specks past the panel's edges over (0, 0, 640, 48): drift with the wind to the left and a rise, flock with its cloud past the right edge, twinkle's 4 × 4 dots whose top-left falls at −1 on row 0 and column 0, depth 1 and 2 with D 15 (the right lens past both edges), the fragment at depth 1; every pixel inside the area (§13.6) |
| `v7-tiles-largest` | the whole panel at 2 × 8 and at 8 × 2 (19,200 bits each, TAKE) over a picture whose unlit blocks follow no row or column period |
| `v7-tiles-waits` | §13.3's clock through WAITs: wait 2, TILES 6 (S 3, τ0 4: the stars drawn at j 0), wait 3; a phone frame written during the trailing WAITs, shown in the landed tiles |
| `v7-tiles-walk` | one rule a case: GLOW ALL without GLOW with G 0, verb 10 on a build without bit 19, dxL, and xR and dxR on a per-lens track (5); jit 255; a cache write over the tile record's first word, over its last and over the TILES segment, each closing the instance |
| `v7-tiles-take` | TAKE at a late first drawn step (an in half by PLAY-AFTER, steps 1–3 passed over), reading its out half's last pose; lenses whose pictures differ at the TAKE, then USE (each lens its own mask) |
| `v7-tiles-overlay` | a MESH and a BOLT overlay inside TILES skipping standing tiles, at TILES' ease, per lens (xR, dxR) and on one rect set (not read), its anchor moving, its level rising and falling (lvl1 below lvl0); its own seed, with the tag and without; its own vb, after sb and a streak's vb have stopped the specks; the bolt column by both weights, by each alone, with bd ≠ 0 (the right lens's channel after the shift) and from a start of its own on each lens, its key reaching 4,095, under a leader still growing; its two halves by PLAY-AFTER, on time and late, with E, the clock and the seed carried (the same keys, the strike's step up); refused (5): each rule of the overlay's segment, its record's, `ov` and the record past the cache, the eased level, scale and progress out of range at either end, a bolt column with a MESH, with no overlay, under a moving start (the right lens's too) and with a weight below 0; the overlay's record, its segment and the tile record naming it, each with its last 4 B past the cache's end, every value before them good (5), and each whole to the cache's end (taken); a cache write over the overlay's first and last words and over its record's, each closing the instance, with the word written at an end of the read range |
| `v7-lines-table` | the 257 entries (CRC-32 0x38A3AE55): a MESH turned to a = 0..128 on two tracks, one edge at x = S[256 − a] and one at x = S[a], placed so that one unit of an entry moves its edge by more than a sixteenth; sin and cos at a = 0, 255, 256, 511, 512, 768, 1023, 1024, −1 |
| `v7-lines-wu` | x-major, y-major and |dx| = |dy|; equal endpoints; both slopes, both orders of the ends; endpoints at sixteenths 0, 7, 8, 15; lines across and past each edge of the clip and of the panel; an odd clip; endpoints at the clamp (±2^24); max-blend over a picture and over black; levels 1, 8 and 15; vb stopping a line, with a line that has no column inside before it; WAITs before and after |
| `v7-lines-mesh` | CONTOURS (three of the logo's letters; cstep 0, 1, 4; depth 0 and 24) and EDGES (the cube) at angles over a turn, each way, a tilt, scales 0, 51, 256 and 8,192, eye 0, 3 and 1,024 per lens, an ease, WAITs, an edge behind the near plane skipped, the logo flown through it; a turn back through 0; each record field out of range (5); a record whose head, a loop's n, a loop's last point or the last edge alone lies past the cache's end (5), and one of each type whole to the end (taken); a scale of 8,193 (12); a cache write over the record's first and last words, each at an end of the read range, closing the instance |
| `v7-lines-bolt` | d 1 to 5, br 0 to 3, fl 1 and 2 across a phase, the leader at 0, mid-segment and 4096, hl 0 to 15, bd ±16 per lens, vertical and horizontal channels and |dx| = |dy|, a moving start, coordinates at their range's ends, vb stopping the core and its halo part-way; each record field and reserved byte (5); a record whose last word alone lies past the cache's end (5) and one whole to the end (taken); progress 4,097 (12); a cache write over the record's first and last words, each at an end of the read range, closing the instance |
| `v7-lines-bound` | Arc over a bound pan — the band's track, backdrop none, inside the band — fired across a notch and both RING wraps, a COMMIT and a DISCARD, steps passed over, END (nothing at T); LINES with a level backdrop; MESH then BOLT in one track; LINES in played programs without OWN, END's picture in the shadow; a RETARGET (12) |
| `v7-lines-streak` | the streak on flock, drift and radial out and in, for old, new and star specks: slag 1, 3, 8 and 255 (the tail at the speck's birth), depth 1 and 2 on both ends, per lens, over the panel's edges, heads past the clamp, WAITs with τ0, a phone frame written under it; vb stopping the step's streaks part-way; slag 0 with a streak, slag or vb without one, twinkle with a streak and draw 3 (5) |
| `v7-lines-fold-*` | a `"pair"` for MESH, BOLT, Arc's two tracks, the streak, a MESH overlay and the bolt column under its BOLT |
| `v7-lines-order` | verb 10 at each place of §13.9's order: the kind, opt, h1, the anchor, a reserved byte and the record (5) before the areas and the none-backdrop rule (2), these before the values (12); a LINES track over a still in-place track, over a moving one, waiting it out, under its level or no backdrop, and over TILES (12), and beside each (taken); a SET, a fire and a COMMIT of a program without OWN |
| `v7-lines-budget` | a sum of exactly 8,000,000 taken and one unit over refused (12) for each of bit 19's terms: MESH (flat, with depth and connectors, EDGES), BOLT (d 5 with three branches; d 1 with two), a per-lens track, the streak, the overlay's MESH and BOLT, the bolt column |
| `v7-lines-readings` | five programs, each for a rule the files above answer alike when it is read otherwise: a contour mesh of two loops with depth and a connector at every point, vb stopping its lines (front, back, connector, loop by loop); a bolt of three branches, vb stopping inside the second; a channel along x 0 (a midpoint's `>> 1` of a negative odd sum); a start that crosses |dx| = |dy| (the offset axis from this step's start); a scale that a table takes past 8,192 at a middle step alone (12) |
| `v7-tl-order-c5t` | verb 10 (MESH, BOLT; a PLAY and a SET) and TILES with the streak, an overlay and the bolt column, each well formed, on the builds without bit 19 (5; `[0xfdff, 0x1fdff, 0x11fdff, 0x13fdff, 0x3fdff, 0x17fdff]`) |
| `v7-tl-order` | one refusal per reason in §13.9's order; verbs 9 and 10 on builds without their bits (5; verb 10: `v7-tiles-walk`); TILES at a SET, a fire, a COMMIT and without OWN (5); a later track over TILES and one waiting out its steps (12); each unused field (5). LINES' own: `v7-lines-order` |
| `v7-tl-budget` | for each of bit 18's terms — the dot, the fragment, GLOW — a sum of exactly 8,000,000 taken and one unit over refused (12); a per-lens track of one size at two x (as `v7-budget`) |
| `v7-tl-acts` | §13.12's six transitions, both halves at 352 and 480: the out PLAY, the arriving frame in three batches, the PLAY-AFTER on time and late, every step, LAND, and Dust's Back at 352 on time (Swarm's, Dust's and Hologram's inputs are `V7ActsVectorsTest`'s, `0x17fdff` alone; Swarm's 352 pair over two sparse screens, so on 4 × 4 tiles); Arc on Main's pan |

Damage's differential fuzz (`firmware/fuzz_vectors.py`) gains TILES (with its halves' equal parameters) under a new
switch beside `--c5f` (`--c5t`), and LINES records (with TILES' streak, overlay and bolt column) under one of their own (`--c5l`) —
every older switch's output byte-identical —, generated to keep the fold condition (§7.2); the fold invariant (§7.13) is
pinned on every one. The fork's own host test gains random TILES programs under the fold invariant (§7.13).

### 13.14 The failure envelope (`FORK.md` §3.8: a clears · b a write that never lands · c keyed on · d other tasks, the other lens · e one read · f siblings)

| piece | a | b | c | d | e | f |
|---|---|---|---|---|---|---|
| **the mask** (a lens) and the grid it was taken on | a TAKE overwrites it whole; every release point (the settlement) and boot clear its taken mark; not a close, a keyframe or LAND | a lost out half (no TAKE): the in half's USE reads the last TAKE whose grid matches, or nothing — its standing tiles keep what the panel shows until they lift, and LAND ends it | nothing: the last TAKE on this lens, read only when its grid equals the reader's (a key guard is not built, §13.16) | one writer, TILES' TAKE on the display task under the engine word; the release point's clear in the settlement; readers, TILES' steps on the display task; two TAKE instances open at once would share it — never sent, one act at a time; each lens takes its own, LEFT cannot report it | taken once (b = 0); a bit read once a tile a pass | the `self` capture (§5.4); PLAY-AFTER's emptying (§7.7: per-instance state could not carry it); the owns mark's release-point clear |
| the standing bitmap and the bolt's nodes (call-scoped, each in a field of its own, §13.15) | die with the draw | — | — | the engine word's holder, one draw at a time | built once a step | `eng_marks`, `eng_rowbuf`, `eng_piece`, §12's scratch |
| the bounds' counts (sb, vb) | per track and step | a bound below the step's count stops the rest of that step's draw; the model draws the same and the phone logs it | the record's sb and vb | the display task | — | the budget's terms (§13.9) |
| the schedule, specks, lines, mesh and bolt | no state: functions of the record, σ, p, τ (or j), the mask and the shadow at k | — | the segment's parameters and seed | the display task under the word | once a step | §7.6's hash; §7.4's grid; §12's line profile |
| the tile record, the overlay segment and its record, a LINES segment's record | the read range closes the instance on a meeting write (§5.6) | a record not written: the walk refuses the play (5), the act lands at once with its note (§7.11) | walked once at the opening walk | the ui_task walks under the word; the display task reads under its claim; LEFT walks the same bytes | a field read once a step | the ease table, §12's line profile, the read range |
| the sine table | in the image, constant | — | — | read only | — | — |

§13 adds no timeout, no allocation, no new call site and no thread. Every refusal is a 114 outcome 2 with its reason.

### 13.15 The engine's room

| piece | code (I) | context a lens | cache | paint frame |
|---|---|---|---|---|
| TILES: the mask, the schedule, the tile pass, the specks (paths, dot, fragment), depth; the table (514 B) with sin, cos and sm, which a LINES build holds as well | 6.5–9.5 KB | the mask 2,400 B and its grid 16 B; the standing bitmap ≤ 2,400 B, a field of its own (built and read inside one step's draw) | the tile record, 48 B a half, in the act's slot | ≤ 240 B, a `noinline` sibling under `damage_effects_paint` |
| LINES: the line, MESH, BOLT; the streak and the overlay | 4–6 KB | the bolt's nodes ≤ 336 B, a field of its own (inside one draw) | an overlay segment 40 B and a BOLT record 16 B in the slot; the logo ≈ 700 B in the +1 KiB resident block (D28) | ≤ 160 B, under TILES' |
| **§13** | **20,800 B** (measured, PC build; modeled 11–16 KB before it was built) of the 223,976 B the `anim2` image leaves below 0x007F0000 (measured on the PC; §12's bits 14–17 and bit 20 are inside it) | **+2,416 B** kept and **+2,400 B** for the standing bitmap: **+4,816 B**, from 15,876 B (measured on the PC: `cfw_malloc`'s argument in the `anim2` image) to about **20,692 B** with TILES (modeled; the first build with bit 18 measures its own); LINES' bolt nodes ≤ 336 B more, ≤ 21,028 B (modeled) | ≈ 100–250 B an act, and 1 KiB resident | the paint path 1,380 B (measured, PC build; modeled 908 + 400 = 1,308 B before it was built), under the stock copy's 1,512: the display task's worst stays 1,916 of 2,048 B (`tools/verify.py` step 7; telemetry 41 ≥ 132 on glass) |

The standing bitmap and the bolt's nodes are fields of the context of their own, beside C3's three buffers and §12's
scratch (each a field of `cfw_context.h`): no field moves or is folded, and no user of one changes. The context's layout
changes, so its magic changes with it: an image of the earlier layout may run on the glasses before one with §13.
**Not built:** one union of C3's, §12's and §13's call-scoped scratch. TILES and LINES run inside no draw that holds the
others' buffers, so it would keep C3's 864 B and §12's 1,280 B inside §13's 2,400 B (2,736 B with the bolt's nodes):
2,144 B a lens less, 18,548 B with TILES and 18,884 B with both (modeled). It is the way back if the heap's fields 8 and
28, read before the sitting (D28), ask for those bytes. Inside `ANIM-B2-spec.md` §5's ceilings for
the paint path (≤ 1,400 B), the engine thread (0) and the region for the act and the resident blocks (≤ 7 KiB). Its
+20 KB for the code (read as 20,480 B) was a planning figure, not a limit: the code is 20,800 B (measured, PC build),
320 B above it, and what binds is the image's room (§14.13). The context passes its +3 KB a lens
(read as 3,072 B): +4,816 B with TILES, 1,744 B over, and +5,152 B with both, 2,080 B
over (modeled). **The stack with both bits** (measured on the PC, `-fstack-usage` on the fork's build, by both reviews):
the deepest path is 1,380 B of the 1,400 allowed, with `damage_tiles`' frame at 336 B and `damage_mesh`'s at 296 B, each
over the table's ceiling for its piece (240 and 160 B); a further piece under the speck needs a split first. Field 34 per
verb on the glasses decides the periods.

### 13.16 Not built

**Not built:** specks or lines over the standing old text (no copy of it, §7.1); per-pixel specks (≈ 8× the work of
tiles, `ANIM-B2-spec.md` §9); a whole-screen flash for Lightning, or a PULSE swell with it (D28: the glow); old-screen
fragments in flight (no tile's old picture survives leaving the panel); a textured cube carrying both screens; a key
guard on the mask (the grid check is all); rotating about Z, a mesh of more than one object, clipping a line at the near
plane (a line with a point behind it is skipped); per-effect options; scroll forms of Swarm, Vector 3D, Hyperspace or
Lightning (D23); a run-time logo trace; TILES in a bound program (OWN only; bound programs stay absolute); a RETARGET of
either verb; Arc's bolt outside the band; one union of C3's, §12's and §13's call-scoped scratch (§13.15: the way back if
the heap asks for the bytes); a flag bit, telemetry field, reason or ladder stage for §13.

## 14. The row effects (contract 2026-12-01, the animations' third engine family; not built but for bit 20's decay, which the phone models and offers as Trails, flashed on both lenses 2026-12-20)

§14 is the contract for the row family of the animations Adam ruled on 2026-11-30 (`private/build087/decisions.md` D23,
D25, D28; the design `private/build087/ANIM-B1-spec.md` §2.6–§2.8 and `ANIM-B2-spec.md` §3's Shimmer and Dust scroll):
the Phosphor trails layer and four Scroll effects, Split-flap, Shimmer, the Dust scroll and Drum. It adds one backdrop —
**decay** (0x22: the area's last picture dimmed through a table, a level-0 fill at step T) — and four option bits on C4's
text rows (§8.4–§8.5 as they stand, the place key included): **`flap`** (opt bit 2), **sparkle** (4), **sparks** (5) and
**drum** (6, with a drum record). Each is a version-2 piece gated by EFFECTS as C3's are; five capability bits (20–24);
no flag bit, telemetry field, reason or ladder stage, no new call site, thread, allocation or context byte. The decay
backdrop is the one piece whose step reads more than (the program, its parameters, the seed, the step): it reads the
picture the panel holds, and §14.3 bounds what that may change — before step T only. Grades as §7: **V-src** read in the
fork's C (`private/wt/cfw-c4`, branch `c4` at `958075f`), **M** measured (where), **I** inferred or modeled; nothing here
is measured on the glasses. §14.10's designs are not normative bytes. These are Scroll effects, not transitions: §7.11's
two halves do not apply (each notch is one bound or played program, and nothing reads `new`).

### 14.1 What §14 carries, and the facts it stands on

| piece | what it is | capability | where |
|---|---|---|---|
| decay | backdrop 0x22 on a version-2 track that is not in place; its (f, s) in the track header's reserved byte | bit 20 | §14.2, §14.3 |
| `flap` | ROWS opt bit 2: a place flips, the new code's top half over the old code's bottom half, on a half tile | bit 21 | §14.4 |
| sparkle | ROWS opt bit 4: a place's noise steps draw k dots in its glyph's box in place of a noise glyph | bit 22 | §14.5 |
| sparks | ROWS opt bit 5: a glyph place may shed one spark that drifts and fades before the segment ends | bit 23 | §14.6 |
| drum | ROWS opt bit 6: rows squashed, moved and dimmed by their distance from a centre row, the amount eased in and out by the pan's progress; the drum record | bit 24 | §14.7 |

| fact | grade | where |
|---|---|---|
| One painter draws a step into the framebuffer and END into the shadow (k = T): each track's backdrop (a level fill, the capture, the shadow's copy), then its segment's state, tracks in order | V-src | `damage_motion.c` 1253–1268 (`damage_motion_paint`) |
| The copy hook's engine call knows its present's path (direct, preserve or stock) at the call; on the direct path the copy has already put the shadow in the framebuffer, on the preserve path the framebuffer holds what the last present left | V-src | `damage_motion.c` 2255–2300 (`damage_engine_present`) |
| The byte table (`eng_bytetab`, 256 B a lens) is call-scoped scratch under the engine word, built for a track at its step | V-src | `cfw_context.h` 495 |
| `damage_rows_paint`'s frame is 224 B against kind 0's 240 B; ROWS' deepest paint path 120 + 224 + 56 = 400 B against kind 0's 416 B; the display task's worst 1,916 of 2,048 B | M (`-fstack-usage` and `tools/verify.py` step 7 at F2) | `private/build087/C4-F2-built.md` §6 |
| A committed vector input sends backdrop 0x22 in a version-2 PLAY without OWN, reserved byte 0, and expects 5 | V (Damage's code) | `firmware/make_vectors.py` 2862 |

### 14.2 The decay backdrop (0x22)

**The backdrop** (bit 20; on a build without it 0x22 is 5, as every unnamed backdrop). A version-2 track's backdrop may be
**0x22 decay**; in a version-1 record it is 5 (§5.4's enumeration stands). The track header's reserved byte (§5.4, offset
3), 0 with every other backdrop (5), is with 0x22 the **decay byte**: **f** = bits 4–7 (1..15; 0 is 5), **s** = bits 0–3
(0..15). Its one map is **D(v) = max(0, ⌊v·f / 16⌋ − s)** for a level v (0..15); D(v) < v for every v ≥ 1 (f ≤ 15), so a
pixel left to the decay reaches 0 in at most 15 steps, and D(15) is the brightest a trail can be (f 10, s 1: 15 → 8 → 4 → 1
→ 0, D(15) = 8).

**Where it may stand.** A track with 0x22 is not in place (an in-place track's backdrop is none, 5, §7.2) and **paints
its whole area** (§7.2's none-backdrop rule: a track with backdrop none may lie inside it). 0x22 is **never in an OWN
program** (5, a context rule beside `self`'s, §7.2): Scroll effects are bound or played programs; an owned rect's base
would make the decay read a picture no other rule names. It may stand in any other version-2 program — played (a PLAY
writes its END) or bound (a SET, a fire, a COMMIT) — over any verb a level backdrop may.

**What it paints** at the instance's step k, on this lens, over the track's area (its rect on this lens, every pixel,
nibble edges included):
- **at k < T, on a present that did not copy the shadow into the framebuffer at this present** (the preserve path: the
  engine's own refresh; §5.3): every pixel's level v becomes **D(v)**, v being what the framebuffer holds there when the
  track paints — after the tracks before it in this program and the instances of lower slots have drawn this present;
- **at k = T, and at every step drawn by a present that copied the shadow first** (the direct path: the present of a
  phone message — a frame, a PLAY, any gated message — whose copy, whole or outside owned rects (§7.3), put the shadow's
  picture in the framebuffer before the step is drawn): **a level-0 fill**, as backdrop 0.
Then the track's segment paints as over any backdrop. END(prog, P) is step T (§5.4), so its backdrop is a level-0 fill:
the shadow, the phone's model, END's CRC and the truth oracle see today's level-0 backdrop exactly; a local instance's
HOLD redraws step T (§6.4), the same. **The pass** is two pixels a byte through the byte table built once a step from D
(entry b = D(b >> 4) << 4 | D(b & 15)), a nibble at an odd edge — the backdrop `new`'s form (§7.12) through a table; the
table is the engine's call-scoped `eng_bytetab`, built before the segment builds its own.

**A step's pixels** at k < T: a pixel the track's segment (or a later track, or a later slot) writes is what it would be
over a level backdrop, whatever lay under it. A pixel nothing paints shows D(x), x the framebuffer's level there before
the step; one that only a max-blend paints (sparkle's dots and sparks, §14.5, §14.6; §13's lines) shows max(D(x), v).
So the trail is the previous drawn picture, dimmed once per drawn step, under whatever the step draws. ROWS never draws a
source 0 (§8.5), so moved rows land over the dimmed last pose; a picture strip leaves its ground to the trail only when
its DRAW sets opt bit 4 (a source 0 not drawn, §7.4) — the phone's choice (§14.9).

### 14.3 The exception to "bound programs stay absolute", and its bound

§7.2: "every pixel a bound step paints is a function of its records, parameters and step alone". A track with 0x22 is the
one exception, and only before step T. **The state beyond (program, parameters, seed, step) is the framebuffer's picture
in the track's area on this lens before the step**: no bytes of its own, no context field. For one program with one set of
parameters, **any two histories of presents** give, at a step k < T, the same pixels everywhere but in the pixels of a
0x22 track's area that nothing paints at step k, or that only a max-blend paints; there each shows D(x), or max(D(x), v)
with the same v, for some level x (a level-0 fill is D(0) = 0), so the two differ by at most **D(15)** levels. The histories that differ so:
- **a fold** (a step passed over, §5.3) and **two lenses folding differently** (each lens draws on its own clock, §5.3):
  the trail has fewer dimmings, or more, where the steps between were not drawn;
- **a phone message's present mid-notch** (its copy puts the shadow in the area): that step is a level-0 fill there, so
  it shows no trail, and the next refresh's trail starts from it; **a step drawn again on the direct path** (k ≤ d) the
  same;
- **a phone message's present that lost the claim** (§5.6): it draws no step, but its copy has put the shadow in the
  area, and the next refresh decays that picture (under a PLAY, END);
- **the first drawn step:** a fire's, on the engine's refresh, decays the panel as the fire found it; a PLAY's step 1,
  drawn by its own present after the copy, has no trail — a PLAY whose own display job does not queue has its first step
  drawn by the next refresh, which decays the panel as it found it (M on the host, `ANIM-AF2bR2.md`: 378 of the area's
  828 pixels; inside the bound, gone by step T); **a RETARGET's** step 1, drawn by its own present, has no trail
  (its DRAW restarts from what it last drew, §7.2).
- **Step T does not differ:** the backdrop is a level-0 fill, and every other pixel is §7.2's absolute picture — on every
  history, on both lenses, in END, in HOLD's redraw and for the truth oracle. **Nothing remains once the list has
  settled.**
- Every other piece of §14 is absolute: §14.4–§14.7 are functions of (the record, the parameters, the seed, the step).
The phone's mirror treats a drawing instance's areas as unknown until its end (§5.6), so the exception changes no phone
model of the panel; the vectors, which carry the clock, pin the decay's pixels exactly (§14.11).

### 14.4 Split-flap: `flap` (ROWS opt bit 2)

**Fields** (bit 21; kind 2 with role 1 or 2, else 5): h1 bits 0–7 N as §8.4, **bits 8–11 the tile level** Lt (0..15),
bits 12–15 zero (5); w0 = w1 = 0 (5). **The schedule:** §8.5's, with one change — **s = 1 + (H2(seed, κ) mod (n − N −
1))**, and **n − N ≥ 2** (12, at the values, in place of §8.5's n − N ≥ 1); h = s + ⌈N / 2⌉ as §8.5. So a place's last
flip is at s + N ≤ n − 1 and every place is whole by step n. The phone sets `flap` on both segments of a pair or on
neither (§14.9): one place, one schedule (§8.5) needs both to use this s.

**A place's code** at local step t: C(t) = its old code for t < s; the noise alphabet[H3(seed, κ, t) mod n_alpha] for
s ≤ t < s + N; its new code for t ≥ s + N (§8.5's). **Step t is the owner's of C(t):** role 1 for t < h, role 2 for t ≥ h.
**A flip step** is s ≤ t ≤ s + N: the place shows **C(t)'s top half over C(t − 1)'s bottom half** — the next card falling
— and at t > s + N its new code whole. With N = 0 the one flip is at s: new over old.

**What each role draws** at a place where its row has a glyph (a code other than 0 and 32), at its own pen and through its
RUN's LUT, rows i in order and glyphs in record and pen order (§8.5):
| step | role 1 (out) | role 2 (in) |
|---|---|---|
| t < s | its code whole (with `box`: §8.5's level-0 box first) | nothing |
| s ≤ t ≤ s + N | the top half of C(t) when t < h; the bottom half of C(t − 1) when t ≤ h | the top half of C(t) when t ≥ h; the bottom half of C(t − 1) when t ≥ h + 1 |
| t > s + N | nothing | its new code whole |

With the band [y_b, y_b + hb) of row i (y_b = Y(t) + i·pitch + top, hb the record's h) and **the hinge row y_m = y_b +
(hb >> 1)**, and the glyph's **box columns** [X(t) + p_k, X(t) + p_k + adv_k) (`box`'s, §8.5; none when adv_k ≤ 0):
- **a top half** is: the box columns × rows [y_b, y_m) filled with **⌊Lt·lvl(t) / 15⌋**, the box columns × row y_m
  filled with **0**, then the code's glyph drawn as §8.5 draws it, clipped to the track's area and to rows [y_b, y_m);
- **a bottom half** is: the box columns × rows [y_m + 1, y_b + hb) filled with ⌊Lt·lvl(t) / 15⌋, then the code's glyph
  clipped to the area and to rows [y_m + 1, y_b + hb);
- top before bottom when one role draws both; every fill clipped to the area; a noise code 32 draws its half's tile
  and hinge and no glyph (the tile by phase, as `box`'s); a glyph's pixels overwrite the tile (a source 0 not drawn).
A top half and a bottom half lie on disjoint rows, so the two roles' halves at one place never cover each other, whatever
their pens; where pens differ a half's tile covers a neighbouring place's pixels on its own rows, as `box` does. **With
`box`** (role 1) the level-0 box is filled only at t < s; at a flip step the half tiles stand in for it. PIECEs and FILLs:
as §8.5 (role 1 none, role 2 every step). A glyph with no partner runs its own role's cells of the table alone (§8.5): an
old glyph alone flips through its half of the noise and its last bottom half at h, then nothing.

**At rest:** a place's steps before s and after s + N are drawn as without `flap` (with this s); **step n is ROWS' step
n without `flap`** (role 2's new codes whole, role 1 nothing, no tile), so a bound list's step T is its rest picture.
**The paint:** the half draws are `damage_glyph_draw` with a narrower row clip (its 56-B frame); the tiles and the hinge
a leaf beside `damage_rows_box` (40 B); the flip decision beside `damage_rows_phase` (24 B) — sizes to aim at, inside
§14.13's bound on ROWS' path. The leaf for the tiles and the hinge is 68 B against the 40 B aimed at, and the flip
decision 48 B, with a 16-B leaf under it, against 24 B (measured, the fork's PC build at `2004706`; not read on the
glasses).

### 14.5 Shimmer: sparkle noise (ROWS opt bit 4)

**Fields** (bit 22; role 1 or 2, else 5): h1 as §8.4 (N in bits 0–7, bits 8–15 zero); **w0** bits 0–3 **k** (1..8, else
5), bits 4–5 **z − 1** (the dot's side z, 1..4 px), bits 6–7 zero, bits 8–11 **ℓ0** (the lowest dot level, 0..15), bits
12–15 zero (5); w1 = 0 (5). **The alphabet is not read:** with sparkle its off4 is not read, walked, counted in the read
range or the budget, whatever it holds (0xFFFF and an off4 outside the cache are taken).

**A noise step** of a place (s ≤ t < s + N, §8.5's schedule unchanged) is drawn by its owner (role 1 for t < h, role 2
from h), at a place where its row has a glyph (a code other than 0 and 32; §8.4: no noise), as **k dots** in that
role's glyph box [X(t) + p_k, X(t) + p_k + adv_k) × [y_b, y_b + hb) (no dots when adv_k ≤ 0; hb ≥ 1 there, §8.4's ink
rule), in place of the noise glyph. Dot d (0..k − 1): r = **H3(seed, κ, (d << 8) | t)**; its corner x = X(t) + p_k + ((r &
0xFFFF) mod adv_k), y = y_b + (((r >> 16) & 0xFFF) mod hb); its level **ℓ = ℓ0 + ((r >> 28) mod (16 − ℓ0))**; the
square [x, x + z) × [y, y + z), clipped to the box and the track's area, each pixel written **max(pixel, lut[ℓ])** (lut
the RUN's two-stage LUT at lvl(t), §8.5; lut[0] = 0 leaves the pixel). Dots are drawn d = 0 .. k − 1, in the glyph's place
in the record and pen order; with `box` (role 1, t < h) after the level-0 box. Every other step is §8.5's.

**At rest:** the dots are drawn only in noise steps, all before s + N ≤ n: **step n is ROWS' step n without sparkle.**
With N = 0 nothing changes. **The paint:** one `noinline` leaf for a place's dots (a byte read and write a pixel), ≤ 40 B
as the size to aim at; it is 104 B (measured, the fork's PC build at `2004706`; not read on the glasses; §14.13).

### 14.6 The Dust scroll: sparks (ROWS opt bit 5)

**Fields** (bit 23; role 0, else 5): h1 bits 0–7 zero, bits 8–9 **z − 1** (the spark's side, 1..4 px), bits 10–15 zero
(5); **w0** bits 0–7 **ρ** (the chance a place sheds a spark, in 256ths), bits 8–15 **life** (1..255; 0 is 5); **w1**
bits 0–7 **dx**, bits 8–15 **dy** (each s8, a quarter pixel a step), any value. **n − life ≥ 1** (12, at the values).

**The places.** With sparks each glyph of a role-0 segment has §8.5's place (i, j) and key κ = (i << 16) | j (j counting
the record's RUN codes, 0 and 32 included). For a place whose code is not 0 or 32: r1 = **H2(seed, κ)**, r2 =
**H3(seed, κ, 256)**, r3 = **H3(seed, κ, 257)**. It **sheds a spark** when (r1 & 0xFF) < ρ (hb ≥ 1 there: §8.4's ink rule, so the moduli below are defined), born at local step **b = 1 +
((r1 >> 8) mod (n − life))** and alive at b ≤ t < b + life (so b + life ≤ n). Its offset in the glyph's box: ox = (r2 &
0xFFFF) mod max(adv_k, 1), oy = (r2 >> 16) mod hb; its speed σ = 4 + (r3 & 7) (eighths). At a live step t, with age
a = t − b: its corner **x = X(t) + p_k + ox + ((dx·σ·a) >> 5)**, **y = Y(t) + i·pitch + top + oy + ((dy·σ·a) >> 5)**
(32-bit, `>>` arithmetic: it rides with its row and drifts from it), its level **v = lut[⌊15·(life − a) / life⌋]** (the
RUN's two-stage LUT at lvl(t)); the square [x, x + z) × [y, y + z) clipped to the track's area, each pixel written
**max(pixel, v)**. A place's spark is drawn right after its glyph (whatever the glyph drew).

**The cull with sparks:** a row is skipped when its band **grown by R rows above and R + z rows below** does not meet the
area's rows, with R = ((|dy|·11·(life − 1)) >> 5) + 1 (a spark's farthest drift, rounded out) — so the cull still drops
nothing that would be drawn. **At rest:** b + life ≤ n, so **no spark is drawn at step n**: step n is ROWS' step n
without sparks. **The paint:** one `noinline` leaf for a spark, ≤ 40 B as the size to aim at; it is 84 B (measured, the
fork's PC build at `2004706`; not read on the glasses; §14.13).

### 14.7 Drum: the row map and the drum record (ROWS opt bit 6)

**Fields** (bit 24; role 0, else 5): h1 = 0 (5); **w0** the drum record's off4; **w1** **yc** read as s16, the drum's centre
as a panel row (a pair has one row range, so both lenses share it). **The drum record** at w0
(walked at a PLAY, PLAY-AFTER, fire and COMMIT, never at a SET; inside the instance's read range):
`n u8 (1..33) · c u8 (0..n − 1) · sh u8 (0..7) · 0 u8 · A[0..16] u16 (each 0..4096; A[0] = A[16] = 0) · 0 u16 · n × { dy
s16 · sq u8 · dim u8 }` — 40 + 4n bytes; any field out of range, a reserved byte or the u16 not 0, or the record not
inside the cache: 5.

**The amount** at local step t: e = E[t] (the segment's eased value, as X(t) and Y(t) use it, §7.6), **e' = min(max(e, 0),
4096)**, i = e' >> 8, ν = e' & 255; **α = 0 when i = 16, else (A[i]·(256 − ν) + A[i + 1]·ν) >> 8**. E[0] = 0 and E[n] =
4096 (§5.4), so α = 0 at the segment's steps 0 and n whatever the curve between.

**A row's entry.** Row i's centre offset **δ = Y(t) + i·pitch + top + (hb >> 1) − yc** (Y(t) and yc
are panel rows, §8.4), q = δ + (c << sh) (s32). For each field F of the entries (dy, sq, dim): F(q) = F[0] when q ≤ 0; F[n − 1]
when q ≥ (n − 1) << sh; else, with i0 = q >> sh and ν = q & ((1 << sh) − 1), **F(q) = (F[i0]·((1 << sh) − ν) + F[i0 +
1]·ν) >> sh** (32-bit, `>>` arithmetic). Then **DY = (dy(q)·α) >> 12**, **SQ = (sq(q)·α) >> 12** (0..255) and **DM =
(dim(q)·α) >> 12** (0..255).

**The row map.** The row's drawn height **H' = hb − ((hb·SQ) >> 8)** (1..hb; a band of 0 rows draws nothing), its drawn band top **y' = y_b + ((hb − H')
>> 1) + DY**; output row o (0 ≤ o < H') at panel row y' + o shows band row **ρ(o) = ⌊(2o + 1)·hb / (2·H')⌋** (u32; the
row map's form, §6.6) — one source row at most for each, never one twice (H' ≤ hb). Row i's items are drawn as §8.5
draws them — record order, pen order, a source 0 never drawn — with each pixel that would lie on band row ρ placed on panel
row y' + o for the o whose ρ(o) is ρ, and not drawn when there is none; columns unchanged; clipped to the track's area.
**The dim** is a third factor of the LUT: **lut_D[s] = ⌊lut[s]·(255 − DM) / 255⌋**, and a FILL writes ⌊⌊L·lvl(t) / 15⌋·
(255 − DM) / 255⌋. **The cull** is on the drawn band [y', y' + H'). At α = 0, H' = hb, y' = y_b, ρ is the identity and
DM = 0: **ROWS' own pixels**, so steps 0 and n — a bound list's step T — are the flat list exactly.

**Not §8.5's `scale`**, through which Crush plays on text rows: Drum maps the rows of the record's band by the drum
record and the pan's progress, `scale` the rows of the pitch's box by the segment's two heights. Drum's squeeze too is
vertical, never above 1, and reads no other row; Flip stays on pictures (§8.12). **The paint:** the row-mapped writer
(`scale`'s, the map its parameter) is a `noinline` sibling of `damage_glyph_draw` (decoding every source
row, writing the kept ones as runs), its frame ≤ 56 B; the entry, the amount and the map's parameters a leaf ≤ 24 B —
sizes to aim at; that leaf is 36 B (measured, the fork's PC build at `2004706`; not read on the glasses; §14.13).

### 14.8 The walk's refusals in order, the budget's terms, the largest accepted case

**The order** is §7.2's, with §8.4–§8.5's ROWS checks at the walk; §14's checks at their places: no shadow (4) → length
(1) → the lease (3) → the busy word (14) → DRAW2 (9) → ENGINE (15) → EFFECTS (15, PLAY-AFTER) → slot and period (12) →
**the walk (5):** the header; **each track's backdrop** (0x22 without bit 20, or in a version-1 record) and **reserved
byte** (with 0x22, f = 0; with any other backdrop, not 0); each segment's verb and kind; **ROWS' opt bits** — bit 0
without bit 25 (§8.5's `scale`), 2 without 21, 4 without 22, 5 without 23, 6 without 24, bit 1, and every one of bits 0,
2, 4, 5 and 6 on kinds 0 and 1 — then **more than one of bits 0, 2, 4, 5 and 6, or bit 3 beside bit 0**, then **each
bit's role** (2 and 4 need role 1 or 2; 0, 5 and 6 need role 0, and 0 needs m = 1; `box` stays §8.5's), then **the
fields each bit uses** (§8.5's `scale`: anchor, w0, w1; §14.4–§14.7: h1, w0, w1, decided after substitution, so a
SET of a segment whose w0 comes from a parameter decides sparks' life 0 there: 5), then §8.4's other fields; the pref
codes; **the context rules** (0x22 in an OWN program: 5); every record — §8.5's walk, then **the drum record** (§14.7) →
**areas (2)** → **the none-backdrop rule (2)** (0x22 paints its whole area) → **the values (12)**: §8.5's (`scale`'s
pitch and heights among them), with **n − N ≥
2 under `flap`** and **n − life ≥ 1 under sparks** → **the step budget (12)** → the capture range (5) → the thread and
flags at first use (11). A RETARGET of a ROWS instance stays 12 (§8.5); a RETARGET of a DRAW-only program with 0x22 is
taken (its DRAW restarts from what it last drew, §7.2; its step 1 has no trail, §14.3).

**The budget's terms** (§7.12's sum and cap; A, Wa and Ha the larger lens's; unsigned 64-bit; I):
- **backdrop 0x22: 3·A** (the byte table's rate, §7.12; the table's build inside the track's 1,024);
- **`flap`:** each code of a RUN other than 0 and 32 adds **16·Lg + 10·g + min(max(adv, 0), Wa)·min(hb, Ha) + 1,116** — a
  second (half) glyph draw at §8.5's rates, the two half tiles and the hinge at the fill rate, and three fills' setup at
  M0's box fill (372 u each, §8.5);
- **sparkle:** each such code adds **k·(10·z² + 64)** (a dot a pixel at a time), and Lg and g count the codes' glyph
  records only (the alphabet is not read);
- **sparks:** each such code adds **10·z² + 64**;
- **drum:** each row the segment names adds **64 + 4·min(hb, Ha)** (the entry, the amount and the map); the items' terms
  stand (the row-mapped writer decodes each token once and writes no more pixels than the glyph has).
These sit beside §8.5's ROWS term (§8.8's rates, M0's measured box fill); field 34 and the 114's field 9 check them on
the glasses.

**The largest accepted cases** (one instance at the cap, I): decay over the whole panel 0.92 M (11.5 % of the cap) with
the rest of the program free; `flap` at Lg 40 and 8 × 16 glyphs about 1,520 flipping places in one track, at Lg 80 about
1,220 (m ≤ 32 rows of ≤ 255 codes names more; the cap decides, 12); sparkle at k 8 and z 4 adds 1,792 u a code; sparks
with z 4 224 u a code; drum 1,084 u a row of 255.

**The designed programs** (I; Main's and a window list's bound pan as `private/build087/work-C0/rows_budget.py` models it,
Global's 22 glyphs a row, glyphs 8 × 16, Lg 40 / 80 B, a band 28 rows high, Scramble as three pairs of tracks;
`private/build087/work-ac287/budget14.py`):

| program | 288 | 352 | 416 | 480 |
|---|---|---|---|---|
| the pan alone (C4) | 0.48 / 0.59 M | 0.60 / 0.75 M | 0.73 / 0.90 M | 0.86 / 1.06 M |
| the pan with trails | 0.72 / 0.83 M | 0.93 / 1.07 M | 1.14 / 1.31 M | 1.35 / 1.55 M |
| Split-flap (`box`) | 1.84 / 2.23 M | 2.37 / 2.87 M | 2.90 / 3.52 M | 3.43 / 4.16 M |
| Split-flap with trails | 2.08 / 2.48 M | 2.69 / 3.20 M | 3.31 / 3.93 M | 3.92 / 4.65 M |
| Shimmer (k 3, z 2, `box`) | 0.93 / 1.13 M | 1.20 / 1.45 M | 1.47 / 1.78 M | 1.74 / 2.11 M |
| the Dust scroll (z 2) | 0.49 / 0.61 M | 0.63 / 0.77 M | 0.76 / 0.93 M | 0.89 / 1.09 M |
| Drum (three rows more at each end) | 0.74 / 0.94 M | 0.87 / 1.10 M | 1.00 / 1.25 M | 1.13 / 1.41 M |
| Drum with trails | 0.99 / 1.18 M | 1.20 / 1.42 M | 1.41 / 1.66 M | 1.62 / 1.90 M |

Every designed program keeps at least 40 % of the cap (Split-flap with trails at 480 and Lg 80, 4.65 M, the tightest).

**Step times** (I, `ANIM-B1-spec.md` §2.6–§2.8 and `ANIM-B2-spec.md` §3, on §8.8's M0 rates; the glasses' field 34
decides): the decay pass +0.8 / 1.2 ms a step on a window list's area at 352 / 480 — Global keeps P 16, T 19 at 352, P 17
at 416 on the fit base, P 18–19 at 480; `flap` ≈ +15.5 µs a flipping glyph, about a third of a Global row's glyphs a step
at N 6 of T 19: +1.2 ms, P 16 at 352, 17 at 416, 19 at 480; sparkle ≈ 1 µs a dot in place of a 24.9-µs noise glyph
(cheaper than Scramble); sparks +0.1–0.3 ms a step on Global; Drum +1.1–2.2 ms (Global at 352 12.5–13.6 ms on the fit
form, P 16 just; P 18–20 at 416–480). Where the fit is short, frames give (the length holds).

### 14.9 Capabilities, flags, telemetry, the ladder; the phone's rules

- **DamageCaps bit 20 (decay):** backdrop 0x22 and its byte. **Bit 21 (`flap`)**, **bit 22 (sparkle)**, **bit 23
  (sparks)**, **bit 24 (drum, with its record):** ROWS opt bits 2, 4, 5 and 6 with their fields, terms and rules. Each can
  ship without the others and without §12's and §13's bits; bits 21–24 sit on ROWS (bit 12), bit 20 on EFFECTS alone. A
  build with every bit of §12, §13 and §14 has §8.7's bits 25 and 26 as well and reports **features `0x7fffdff`**; one
  with bits 14–16 and 20 **`0x11fdff`**, and
  with Shatter's fall (bit 17) beside them **`0x13fdff`**. **No flag bit** (every piece is a version-2
  piece gated by EFFECTS, flag bit 6; a disarm closes nothing, §7.9), **no telemetry field** (field 34 and the 114's
  field 9 time the steps), **no reason** (5 and 12 as §14.8), **no ladder stage**. **Without its bit** the image refuses
  the piece as C4 does (a backdrop, a reserved byte or an opt bit: 5) and the phone never sends it.
- **Trails** (Adam's "Phosphor trails": one row in the Scroll tier's sub menu, `MOTION.md` §7's amendment; its default
  is his, D28 — off until he has seen a sequence): with the row on, bit 20 reported and stage 5 or above, every list track the phone would give a
  level-0 backdrop gets 0x22 instead, with one (f, s) constant (10, 1 to start; his look on the six-notch clip); the tracks
  that lie inside it keep backdrop none, and a level-0 track inside another takes none, so each pixel passes D once a step
  (Matrix: its whole-list WAIT track alone, its rows and the band's rows inside it none, the columns the band's rects reach
  past it, where the planes differ, a decay track of their own drawing the band). A picture strip drawn over a decay backdrop sets DRAW's opt bit 4 so its ground
  leaves the trail (at step T it lands over the level-0 fill, so END is unchanged). Every Scroll effect takes it,
  including Arc's bolt (§13.12) and the four below, where its pan is a version-2 program: every window's list at stage
  5, Crush, Flip's width turn, Matrix and Scramble on Main at stage 5, and every list's text-row pan at stage 6 — a
  scrolled document's too (§7.11 "A document"): its one track over the body takes 0x22, its fit the body's area once,
  and a change of the row, `Scroll length` or `Frames` with it in front re-makes its pans in their staging on that fit.
  A document whose pan with the decay is past the 80 % check (§7.12, §8.9) is not staged, said, as any pan the check
  refuses, and the phone draws its notches; no plain pan stands in for it. Main's
  version-1 picture pans at stage 5 (None, Depth, Slide, Fall, Flip's height turn) play as they are, and the press and
  the wheel's drum take none. As built: the row in the Scroll tier's sub menu and on the PC's page (`scrollTrails`,
  off), (10, 1) (`ScrollEffects.TRAILS`).
- **Split-flap, Shimmer, the Dust scroll and Drum** are `ScrollEffect` entries (Global and each app's row, one effect an
  app, never random), offered on text rows only — their bit reported, stage 6 or above, Global `Cached text` on (§8.9).
  Where a list is drawn as pictures they play their nearest picture form — Split-flap and Shimmer as Scramble's, the Dust
  scroll and Drum as the plain pan (Slide) — and the journal says why. **Pairs:** a Split-flap or Shimmer pair sets the
  bit on both segments with equal seeds, n, N and parameters (§8.9's pairs; `flap` changes s); N is Scramble's, max(1, ⌊n / 3⌋), at most n − 2 under `flap`, and with n < 3
  Split-flap plays Scramble's form. **Drum:** the drum record
  lies with the list's resident records (Main's region, re-staged as they are, §8.9), two to four more rows named at each
  end (m ≤ 32) to fill the squashed edges, one record and one yc (the band's centre, a panel row) on all three tracks of the pan, so
  what moves moves together. **The Dust scroll:** dx and dy against the pan's direction (the notch's sign), ρ and z
  constants and life = min(the constant, n − 1) (his look; with n < 2 it plays the plain pan); its segments set opt bit 7
  and each track adds its index to h0, as §8.9's pairs do, so no two notches and no two tracks shed alike. **Shimmer:**
  k, z and ℓ0 constants.
- **The fit:** each effect's step from §14.8's figures (I) until field 9 corrects it (§7.12); where it is short, frames
  give. As built for the decay: one rate a pixel of its tracks' areas, each pixel once, fitted to the +0.8 / 1.2 ms at 352 / 480
  (`ListStaging.FAST_US_PER_DECAY_PX`, I); Matrix's second band track as any DRAW (one band form's walk, the band's
  glyphs on text rows). **MotionSim** models the decay (built) and, when built, the four bits and the drum record, from this text (from
  the picture its own panel holds, the path of each present included); the mirrors and the truth oracle draw them as every verb, and the oracle
  reads step T, which §14.3 leaves absolute.

### 14.10 The effects as designed (not normative bytes)

Main's bound pan at 352, P 16, T 19, Depth or Slide on text rows (§8.9's three tracks); each step's figure in §14.8.
| effect | tracks and bits | parameters (his look on the six-notch clip) | at T |
|---|---|---|---|
| Trails | the three tracks' level-0 backdrops → 0x22 (f 10, s 1) | three steps of afterglow, ≈ 47 ms at P 16 | level-0 fill: the rest picture |
| Split-flap | Scramble's three pairs (role 2 with 0x22 or level 0, role 1 inside it), `flap` and `box` on each | N 6 (Scramble's at n 19), Lt 3 | every place's new code whole (s + N ≤ 18) |
| Shimmer | Scramble's three pairs, sparkle on each | N 6 (Scramble's at n 19), k 3, z 2, ℓ0 8 | the new codes (noise steps end by n) |
| the Dust scroll | the pan's rows tracks and band, sparks on each | ρ 64, life 6, dx 0, dy −8 on a downward notch, z 2 | no spark (b + life ≤ n) |
| Drum | the pan's three tracks, drum on each, m + 3 rows at each end | n 33, c 16, sh 4, sq 0 → 160, dim 0 → 140, dy toward the centre ≤ 12, A a hump peaking at e 2048 | α 0: the flat list |

### 14.11 Vectors: §14's part of the v7 set (inputs from `make_vectors.py`; expectations from the fork's `run_vectors.py --write`)

Every §14 vector carries the feature sets of the builds it can run on (for bits 21–24 `0x7fffdff` alone, the word of
the first build that holds them, but for the refusals of a build without a bit, which go in refusal-only files that
list those builds' words, as §8.10's; the decay's carry `0x11fdff` and `0x13fdff` today, and the second word's vectors
come with the image that offers it); `make_vectors.py` adds those sets to every v3–v6 vector and to §12's and §13's,
whose expectations come back byte-identical: nothing of §14 is reachable without its bits. Two inputs are named so that this holds:
`make_vectors.py` 2987's backdrop 0x22 (reserved byte 0, so f = 0: 5 on a bit-20 build as on C4), and `v6-rows-fail`'s
step with a segment opt bit, which sends bit 0 alone with w0 = w1 = 0, a form every build refuses 5 (§8.5; its ROWS
segments send none of bits 2, 4, 5 and 6). Each vector below is played at every step; the decay's as a `"pair"` too.

| vector | what it exercises |
|---|---|
| `v7-decay` | a ROWS pan and a DRAW strip pan (opt bit 4) with 0x22 at every step on the engine's refresh: each step's unpainted pixels D(the last step's); (f, s) = (10, 1), (15, 0), (1, 15); odd area edges; a per-lens track; step T and END equal to the same program with a level-0 backdrop (the runner compares the CRCs); a played program (its END a level-0 fill) and a bound fire with its COMMIT and a DISCARD; a none-backdrop track inside it; a done instance's last pose under the area, closed by the PLAY or the fire |
| `v7-decay-order`, `v7-decay-budget` | 0x22's refusals in §14.8's order on builds with and without bit 20, and its 3·A term at the cap and one unit over (12) — this stage's own files; `v7-rows-order` and `-budget` keep the other bits' cases |
| `v7-decay-fold` | the same program on two wake schedules, every step and with steps folded (each schedule's pixels pinned); a phone frame mid-notch (its step a level-0 fill, the next refresh's trail from it); a step drawn again on the direct path; a phone message's present that lost the claim, where the host can make one fail (the next refresh decays the shadow's picture); a RETARGET of a DRAW-only program mid-motion; equal at T on every schedule |
| `v7-decay-doc-page-352`, `v7-decay-doc-pane-480` | a scrolled document's bound pans with Trails (§7.11 "A document"): one ROWS track over the body with 0x22 (10, 1), kind 3 P0, ±5 lines — a page at 352 (a notch committed while it draws, a burst of two, a COMMIT at the HOLD) and a pane at 480 (five notches, each committed while it draws; its wakes are one period apart, so no step is passed over); every step on the engine's refresh, END and every COMMIT the window's own paint. Inputs from the shell's own `docPan` programs (`DocDecayVectorsTest`'s writer), features `0x11fdff` |
| `v7-rows-flap` | role 1 over role 2 at one area with `flap`, N 0, 1, an even and an odd N ≥ 3, every step 0..n, with and without `box`, Lt 0 and 9; pens equal and different; a kerned pair and adv ≤ 0 (no tile); code 32 in a row and a noise code 32 (the tile by phase); a glyph with no partner each way; band heights odd and even (the hinge row); a row partly outside the area; lvl eased; step n equal to the pair without `flap`; n − N = 2 taken, 1 refused (12) |
| `v7-rows-sparkle` | k 1 and 8, z 1 and 4, ℓ0 0 and 15; dots at the box's edges clipped; over a lit glyph (max); with `box`; adv ≤ 0 (no dots); a code 32 in a row, and a place whose other row has code 32 (no dots from the row with the space); N 0; the alphabet's off4 0xFFFF and outside the cache (taken); step n equal to the pair without sparkle |
| `v7-rows-sparks` | ρ 0, 128 and 255; life 1 and n − 1; dx and dy at −128, 0 and 127; z 1 and 4; a spark across the area's edge; a row culled only when its grown band misses the area, and one kept by it; RING and plain tables; opt bit 7 with a tag; no spark at step n; n − life = 0 (12) |
| `v7-rows-drum` | SQ 0, 128 and 255 (H' = hb, about half, 1); sh 0 and 7; δ before the first entry, past the last, on one and between; A at its points and between, an overshoot ease (e clamped); DM 0 and 255; a FILL and a PIECE in a drummed row; one yc on the three tracks of a pan (three area tops, one centre); rows culled by the drawn band; steps 0 and n equal to the plain pan; per lens |
| `v7-rows-order` | one refusal per check in §14.8's order, each on a build with and without its bit (those without it in refusal-only files, as above): 0x22 in a version-1 record, in an OWN program, with f 0, the reserved byte with another backdrop; each opt bit without its bit and on kinds 0 and 1; two of bits 0, 2, 4, 5, 6; each bit with the wrong role; each field's reserved bits; k 0 and 9; life 0; the drum record's every malformation and past the cache; a cache write over the drum record closing the instance |
| `v7-rows-budget` | each new term (0x22, `flap`, sparkle, sparks, drum) with a sum of exactly 8,000,000 taken and one unit over refused (12); a per-lens track of one size at two x (as `v7-budget`) |
| `v7-rows-acts` | §14.10's five on Main's bound pan at 352 and 480, fired across a notch and both RING wraps, COMMIT and DISCARD; each Scroll effect with trails; the rest picture at T equal to the plain pan's |

The differential fuzz (`firmware/fuzz_vectors.py`) gains 0x22 (on fixed tick lists, both sides deterministic), the four
bits and the drum record; the host differential compares `flap`, sparkle, sparks and drum at step n, and drum at α = 0
at every step, with plain ROWS.

### 14.12 The failure envelope (`FORK.md` §3.8: a clears · b a write that never lands · c keyed on · d other tasks, the other lens · e one read · f siblings)

| piece | a | b | c | d | e | f |
|---|---|---|---|---|---|---|
| the decay's read of the framebuffer (the state beyond the step's inputs, §14.3) | holds no bytes: a level-0 fill at step T and at every present that copied the shadow resets the trail; a close, a keyframe or a release point leaves the framebuffer to the next copy | no wait; a lost present is a fold (§14.3's bound) | this lens's framebuffer in the track's area at the moment the track paints | the display task only, under its claim; the image worker writes the shadow, never the framebuffer; LEFT folds on its own clock and cannot report | once a step, a pixel once | the in-place base (§7.2), the copy and the held copy (§7.3), LAND, END's painter (k = T), HOLD's redraw (§6.4) |
| the decay byte and its table | parameters; the table is call-scoped (`eng_bytetab`) | — | the track header | the engine word's holder, one draw at a time | built once a step | the byte table's other users (DRAW of `new`, PIECES, SHRINK), built after it |
| `flap`'s halves, sparkle's dots, sparks, the drum's map | no state: functions of (seed, κ, t, the record, the parameters) | — | the place (§8.5) and the segment's fields | the display task only | once a step | §8.5's schedule and `box`, §7.6's hash, the cull, the row map's form (§6.6) |
| the drum record | its read range closes the instance on a meeting write (§5.6) | a record not written: the walk refuses the fire (5), the phone's list plays without the drum until it is proved (field 17) | walked once at the opening walk | the ui_task walks under the word; the display task reads under its claim; LEFT walks the same bytes | an entry a row a step | the row table, the alphabet, the ease table, the read range |
| **phone:** the Trails row and the four effects' choices | settings, persisted with the Scroll tier's | — | the setting | the shell loop only | read at each notch's build | every Scroll effect's row |
| **phone:** the drum record in Main's region | as §8.11's resident-list map: every release point and session start, re-staged with the list | a lost write: the list is not offered the drum until field 17 counts it | (list, height, session generation) | the shell loop only | — | the resident lists, the face block |

§14 adds no timeout, no allocation, no new call site, no thread and no context byte. Every refusal is a 114 outcome 2
with its reason.

### 14.13 The engine's room

Where no build is named, a measured figure below is from the fork's PC build at `2004706`. Nothing here is read on the
glasses, and none of `2fa8f60`, `a685b2c` and `2004706` has been flashed.

| piece | code (modeled, I; measured, M) | context a lens | cache | paint frame (to aim at, I; measured, M) |
|---|---|---|---|---|
| decay | 0.3–0.6 KB | 0 (`eng_bytetab`, call-scoped) | 0 | a `noinline` leaf of `damage_motion_paint` beside the level fill, no deeper than the path through `damage_effects_paint` it sits beside |
| `flap` | 1–1.5 KB; 1,260 B measured | 0 | 0 | the half draws in `damage_glyph_draw` (56 B), the tiles beside `damage_rows_box` (40 B; the leaf for the tiles and the hinge 68 B measured), the decision beside `damage_rows_phase` (24 B, M: `-fstack-usage`, `ANIM-AFXR.md`; the decision 48 B measured, with a 16-B leaf under it) |
| sparkle | 0.4–0.8 KB; 1,004 B measured | 0 | 0 | a leaf ≤ 40 B; 104 B measured |
| sparks | 0.5–1 KB; 940 B measured | 0 | 0 | a leaf ≤ 40 B; 84 B measured |
| drum | 1.5–2 KB; 1,044 B measured | 0 | the drum record, 40 + 4n ≤ 172 B, with a list's resident records | the row-mapped writer ≤ 56 B, the entry's leaf ≤ 24 B; that leaf 36 B measured |
| **§14** | **≈ 3.7–5.9 KB** modeled, the decay's part with it; **4,248 B** measured for bits 21–24 (the decay's part was built before them). **196,400 B of room left** below 0x007F0000, the engine's block 179,628 B (measured; 203,176 B left at `2fa8f60`, 200,648 B at `a685b2c`; §12's and §13's code already taken off) | **0** (15,876 B with §12, measured on the PC at the build with §12 alone; about 20,692 B with §13's TILES and ≤ 21,028 B with LINES, modeled; 22,048 B with BEATS, §8.6, measured at `a685b2c`, and the same with bits 21–24 at `2004706`) | ≤ 172 B a list height | **ROWS' whole path on the display task's stack ≤ 1,000 B** (counted as below; 936 B measured); the display task's worst stays the stock copy's 1,916 of 2,048 B (measured; `-fstack-usage` and `tools/verify.py` step 7 decide on the candidate) |

**The stack bound:** ROWS' whole path on the display task's stack is at most 1,000 B, counted over the path's five
frames: the engine's present, the motion paint, the effects' paint, the rows' paint and the deepest leaf below it.
Measured on the fork's PC builds:
- `2fa8f60`: 176 + 248 + 120 + 224 + 56 = 824 B; the last three are §14.1's 400 B, from the effects' paint down;
- `a685b2c`, with BEATS and `scale`: 176 + 248 + 120 + 272 + 56 = 872 B; the rows' paint grew by 48 B for `scale`;
- `2004706`, with bits 21–24: 176 + 248 + 120 + 288 + 104 = 936 B; the deepest leaf is sparkle's dots
  (`damage_rows_dots`). 64 B are left under the bound.

The frame figures of §14.4–§14.7 and of the table above are sizes to aim at (I), not limits. Five measured frames are
above theirs (`flap`'s leaf for the tiles and the hinge, its flip decision, sparkle's dots, sparks' and the drum's
entry) and stand: the path is what is bounded.

Inside `ANIM-B1-spec.md` §1's ceiling for P7–P9 (≈ 2.8–4.1 KB of it here) and `ANIM-B2-spec.md` §5's for the ROWS bits
(+1–2 KB; its +16 B of frame is a size to aim at too). The heap's fields 8 and 28 are read before the sitting (D28).

### 14.14 Not built

**Not built:** a decay in an OWN program or on an in-place track; a decay table in the cache (D's two nibbles carry the
look); a stateless trail (ghost redraws, 2–3× a step: `ANIM-B1-spec.md` §5 e); a flip animated within a step (the falling
flap squashed); `flap`, sparkle, sparks or drum on kinds 0 and 1 or on pictures (the phone plays their nearest picture
form); two of the four bits on one segment; sparks or drum with roles; Drum as a list at rest (the notch form, D28); a
scale above 1 or a horizontal scale (Flip stays on pictures, §8.12; Crush plays through §8.5's `scale`); one of the four
bits beside `scale`; a RETARGET of any ROWS instance; a flag bit,
telemetry field, reason or ladder stage for §14.

## 9. Conformance vectors (Phase 1)

- **Location:** `damagewm/firmware/vectors/*.json` (data, no code). Inputs are written by
  `firmware/make_vectors.py` (Damage, clean-room, from the documented message formats).
- **Shape (as built 2026-09-13):** `{ "name", "contract": <version>, "start": "zero", "steps":
  [ { "ops": [ {"tick": n} | {"lease": "acquire"|"release"} | {"msg": "<hex>"} … ],
  "expect": { "L": "<crc32 hex>", "R": "<crc32 hex>", "rc": { "L": [..], "R": [..] } } } ] }`. A
  `msg` is one completed image message as the deferred handler receives it; `rc` lists each
  message's return (0 accepted, −1 refused) in order; `tick` sets the firmware's clock in OS ticks (§3's uptime,
  1.024 per ms; a uint32 as the clock reads it, so a vector may cross the wrap) and the lease deadlines run on it:
  90,000 ticks, a signed 32-bit compare (R1.7). Later phases add ops (program upload and play, §5.10) and
  `"scratch"` expectations; the self-test form is below. **C1 added** (A.3): the op `{"wake": true}` (§5.10); a
  vector-level `"features"` key, the DamageCaps bits it was written for (the C runs it only on a build with exactly
  those bits, the model runs at them; since C2 the key may be a list of such sets — the builds the vector answers
  alike on — and the C runs it on a build whose bits equal one of them, the model at each); and, only in vectors with that key, per step `"N"` (RIGHT's notify-114 bodies,
  hex, in send order, fields 9 and 11 removed — tag and value, not zeroed), `"W"` (`{L, R}`: the pure plan's wait at
  the step's last clock, −1 for ever, 0 when a step is due now with nothing outstanding) and `"G"` (`{L, R}`: field
  17). A step with no expectation in `firmware/vectors/` fails `ConformanceVectorTest` (R1.21); a directory given in
  its place may hold unfilled steps, which the model runs and reports.
- **CRC:** CRC-32, zlib polynomial `0xEDB88320`, over the packed 4bpp shadow rows in order (320
  bytes per row, 480 rows), per lens; scratch and layers the same way over their own bytes.
- **The panel (2026-09-15, the second Phase 2 review):** a vector may also carry `"panel": true`, and
  then every step's expectation adds `"P"` — the same CRC over **what the lens shows**, which is not the
  shadow: a full refresh transfers the whole frame to it, a partial refresh (mode 24) only its own rows,
  and a stock repaint replaces it. Both implementations model it as 153,600 zero bytes at the start, a
  full refresh copying the frame whole, and a partial copying rows y0..y1 (inclusive). A lease release
  point marks the panel STALE and leaves its pixels alone on both sides: the firmware paints nothing
  there, and the stock compositor's own repaint is a later event each harness issues for itself (a stock
  copy plus a refresh in the C's; `stockRepaint` in the model). Read the other way round — the model
  repainting at the release itself — the two would have disagreed on the panel CRC the moment a released
  vector carried the key (2026-09-15, the third review). **`{"stock": true}` is that event**
  (2026-09-16): the host harness answers it with a stock copy plus a refresh, the model with
  `stockRepaint`. It is not unconditional on either side — while the lease is held and a Damage frame is
  up, the copy hook preserves the direct frame and the panel does not change; only once the direct path is
  not active does stock content reach the framebuffer, which is §4's stale condition. What the stock
  compositor actually paints is its own widgets, which no offline model predicts, so the two harnesses
  follow a **convention** for it as they do for the all-zero panel they start from: **every byte 0x5A**.
  `v2-panel` compares it, and a vector carrying the op has no self-test form (a step cannot repaint the
  panel). Until then `stockRepaint` had no caller anywhere, so §4's "stock content reached the
  framebuffer" was the one stale condition the two implementations were never compared on.
  This is where a hint that misses a row the batch
  changed becomes visible, so the C and the model are compared on it rather than on the shadow alone. A
  vector without the key is compared on the shadow as before. The diagnostic overlay is drawn by the
  firmware's own font, which no offline model predicts: a `"panel": true` vector never shows it.
- **Who runs them:** the fork's host build (`~/damage-cfw/host/run_vectors.py`: the unchanged patch
  sources compiled for 32-bit x86 with the firmware's addresses mapped; `--write` fills the
  expectations), the Kotlin simulator (`ConformanceVectorTest` in `core`, which also runs the v1/v2 set at features
  `0x1ff`, A.1), and — from Phase 1's
  flash — the glasses through the self-test (mode 16). All three must agree before a flash is called
  good. For v1 (the installed firmware) the C wrote the expectations; a disagreement is a finding about
  the simulator or the docs, never a reason to edit an expectation by hand.
- **The self-test form (2026-09-14; cache writes sent live since Phase 2, §4, mode 25 too):** a drawing vector (every
  vector but `v1-lease`, those that release the lease and C1's engine vectors, §5.10)
  also runs as `[16][0]`, then each step's messages as `[16][1][message]`; the scratch CRC after each
  step must equal the step's `L`/`R` expectation and the refusal its last `rc`. The host C runs it
  (`host/run_self_test.py`), the simulator runs it (`ConformanceVectorTest`, the self-test form), and
  the glasses run it through `tools/glassdrive.py selftest:FILE` — RIGHT reported, LEFT blind.
- **v1 set (2026-09-13):** 7 vectors, 35 steps — keyframes, mono and stereo deltas at the panel's
  edges, overlapping and odd-coordinate copies, a batch, refusals (out of bounds, a repeated fid, a
  batch with a non-shadow sub-message that has already changed the shadow), the texture cache
  (options, clipping, an x-adjust byte, a refused string), the lease (renewal keeps the cache, a
  lapse refuses and frees it). **The simulator matches the C on every step, both lenses.** Since then
  `v1-stream` (§64) and `v1-tablepatch` (`HANDOFF.md` §73, 11 steps: the v1 twin of `v2-tablepatch` — a 96-entry
  table at an ODD byte offset, a record and its 2-byte entry in one mode-12 message, a patch-only entry, code 126,
  a two-entry message refused whole). The vector pass (2026-11-12) added four: `v1-shape` (26 steps: modes 13, 14 and 9
  a byte long and a byte short, mode 9's sizes, the per-lens mode 3 without its stream and with two box sizes, mode 8's own structure — no count, a zero or
  overlong sub-message length, a count past the bytes, bytes after the last sub-message, an empty batch — and mode 12
  checked whole before a byte is written), `v1-gates` (19 steps: every v1 cache op without the lease and the order of
  its length check against it, a draw after a fresh lease, mode 10, mode 16's sub and step checks), `v1-mode15` (3
  steps: only what mode 15 refuses before the font is read — its header's length, the lease, the string's own length;
  a well-formed mode 15 with the lease held is never in a vector, the PC's host has no font) and `v1-batchmax` (3
  steps: a batch of exactly 153,718 B accepted, one byte more refused).
- **v3 set (C1, 2026-11-15 → 17):** §5.10, with the counts at the build's end and the two fuzz sets.
- **v4 set (C2):** §6.10. **v5 set (C3, contract 2026-11-19):** §7.13. **v6 set (C4, contract 2026-11-30):** §8.10.
  **v7 set:** §12.13, §13.13, §14.11, and §8.10 for `scale` (filled by the fork's build with features
  `0x61ffdff`; its later build answers alike). **v8 set (BEATS; filled by the fork's build):** §8.10. Both harnesses have
  modelled **the framebuffer
  beside the panel** since C1 (the host's `HOST_FB`, the simulator's `fb`); from C3 the in-place verbs read it, so its
  rules are the contract's: it starts at 153,600 zero bytes as the panel does, the copy hook writes it (the shadow,
  outside a job's owned rects, then the steps), a full refresh copies it to the panel and a partial one its hinted rows,
  and the `stock` op's repaint writes 0x5A into it before its refresh.
- **The set on `main`** (its count and the last comparison: `REMINDER.md`): v1, v2 (§4's list, `v2-panel`, and the
  review sets' `v2-badrec`, `v2-gates`, `v2-order`, `v2-reach`), v3, v4 (§6.10's twelve, `v4-param-order`,
  `v4-scaled-self`, `v4-vscale-draw`), v5: §7.13's twelve, four fold pairs (`v5-fold-*`), the fix rounds' `v5-x2-*`
  and `v5-x3-hint`, and the `v5-ship-*` files — the shipped programs played as acts (transitions, scroll effects, the
  notice, the ring list; C3 X3D and SVR; a window's list bound as list 1, the `v5-ship-list1-*` acts, K1-2 stage 4;
  the app switcher's wheel, five `v5-ship-wheel-*` acts — opening with notches, a yield, Main's late report, a commit
  to a window, a cancel — C3 DW-3; every act captured again after OM-1, each cache write that shrinks sent as mode
  25, §5.9 — C3 OM-V), the wheel's hand-made `v5-dw-fire` (both wheel programs bound on ring lists: fires
  mid-list and at both wraps, the COMMITs of the reports, the report-only tap), Main's hand-made `v5-dm-rain-fire`
  (Matrix's pans with their rain fired mid-list, at both wraps and in a burst, a reveal-1 rain refused 5 — C3 DM-2a)
  and `v5-dm-cells-fire` (Scramble's pans with their cells fired mid-list and at both wraps, a pan over the cell cap
  refused 12 — C3 DM-2b), and Music's held lanes (`v5-mml-*`, 23 files: the bar and its chain, stage L; Scope and its chain, stage S; the
  strip's pictures and the lyric Wipe, alone, chained and beside the Wipe; a write passing under a lane), all
  filled by the fork's runner.
  The differential fuzz (`firmware/fuzz_vectors.py`; each switch's text is its docstring) has a switch per build —
  `--c1` (§5.10), `--c2` (§6.10), `--c3` (§7.13) with its widening `--c3x` — and `--dw` (with `--c3`) for the app
  switcher's shapes `--c3` never draws: version-2 records bound on list 2 as a ring with its scroll entries 6 and 7,
  and one report-only tap entry held by two lists in turn. Its sets are written outside the repository and filled by
  the fork's runner; on `--dw`'s seeds 3..42 and 1003..1042 (80 vectors, 2,558 steps, 5,116 lens-steps) the model
  answers as the C does on every step, refusals included.

## 10. Lifecycle

Session start: capability read → flags armed one at a time (hold-back rule: the transport's
`armFeatures` reads RIGHT's uptime first and compares it with what the last reading plus the phone
time since predicts — a shortfall past the slack is a reset; a reset within `HOLD_BACK_MS` of the
last arming disarms the wanted set, journals it and raises a `holdback` fault — on a C1 build the ladder drops one
stage instead when its own rungs are to blame, §5.8; a bit the build
refuses as unsupported is dropped from the wish with a fault and the rest are still armed) → self-test when a new image is flashed →
normal traffic. Lease lapse: flags clear, programs stop (owning instances own nothing, §7.3), bindings clear, the cache is kept if
`CACHE_KEEP` was armed (its generation and CRC say whether it is still good; the latch carries the
decision to the fresh acquire). Reset: uptime restarts (a boot count once it has a source); the
phone's keeper applies the hold-back rule before re-arming.

## 11. Change log

- 2026-09-12 — skeleton written with `FORK.md`.
- 2026-09-13 — §3: telemetry sources named from the Phase 0 reads (boot count, panel type, the
  panel-transfer stamp); the presented notify carries the transfer time. §9: the vector shape as
  built, the two runners, the v1 set (the simulator matches the C). §0/§3: the DamageCaps field and
  the control/telemetry wire shapes fixed for Phase 1.
- 2026-09-14 — the review of the Phase 0/1 work (`HANDOFF.md` §50). §3 field 4 is the status
  register §1.2 already required (TELEMETRY records nothing; a malformed body records 1 without a
  reply); the C, the simulator and both test sets follow (fork pin `f9211ea2…`). Field 13 (boot
  count) withdrawn from the Phase 1 build: stock keeps the counter only in the KV store, and the RAM
  word openCFW names is referenced by nothing in the image. The record carries the last frame's
  timings, not the last N.
- 2026-09-14 (evening) — Phase 1's candidate built on both sides (`HANDOFF.md` §51). §3: the transfer
  stamp and the presented notify (field 113, flag bit 0), cache-keep (flag bit 1, the latch, fields
  17–19, op 4 CACHE_INFO), the self-test as image mode 16 (begin / step / end, fields 20–22; replaces
  the "uploaded in chunks like cache writes" sketch — the image lane already delivers to both lenses
  and needs no upload buffer); §0 features `18 1f`. **The senders' lens rule** read at instruction
  level: only RIGHT can answer or notify, so LEFT is blind everywhere a reply was hoped for; Adam chose
  the bounded skip for the atlas (no flag; CACHE_KEEP unarmed until LEFT can be verified). §9: the
  self-test form of the vectors and its three runners. §10: the keeper's arm / hold-back protocol as built.
- 2026-09-14 (late evening) — the review of the evening's work (`HANDOFF.md` §52). §3: a self-test step
  carrying a mode-3/6 message shorter than its header is refused and counted (the C fell through to the
  BMP loader; fixed, fork pin `70e47938…`); the F1.3 mark is cleared by a stock copy, so a stock refresh is
  never reported as a Damage frame's transfer. §10: the keeper's reset detection compares the uptime read
  with the one the elapsed phone time predicts (the two readings alone missed a reset after a short
  uptime — the post-flash case); a bit the build refuses as unsupported is dropped from the wish and the
  bits above it are still armed. No wire shape changed.
- 2026-09-14 (night) — the second review (`HANDOFF.md` §53). §3: the flags clear at every release point
  whether or not a lapse was settled before it (the C's `damage_lease_ended` returned early once settled and
  the model's `leaseEnded` did the same, so a FLAGS_SET taken after a settled lapse survived an FB_RELEASE;
  the model also cleared the flags on a lease check that had no lease, which the C never did — fixed on
  both sides, fork pin `c5e4f8b7…`); a FLAGS_SET with no lease held is taken and in force until the next
  release point on both sides, refusing it instead left open for Adam; a begin runs under the self-test's
  active mark. No wire shape changed.
- 2026-09-15, 04:38 — **the Phase 1 candidate (pin `c5e4f8b7…`) is the installed firmware** (`HANDOFF.md` §55): §0's
  DamageCaps answered on glass (`features 0x1f`), §3's telemetry, flags and self-test all exercised (21 vector
  steps equal on the glasses), the panel JBD4010, a present's transfer 1.2–6.6 ms. §2's "installed contract" is
  now v1 plus §3; CACHE_KEEP unarmed.
- 2026-09-15 — the bounded atlas skip built on the Damage side (`HANDOFF.md` §54; §3's F1.5 paragraph):
  a per-arm lease log in the transport, the decision at the rebuild's acquire, the shell's kept path.
  No firmware change, no wire shape changed; CACHE_KEEP stays unarmed.
- 2026-09-15 (noon) — Adam's ruling: a FLAGS_SET with no lease is refused (status 3) from Phase 2's candidate
  (`HANDOFF.md` §56); §3's uptime is a 1.024-per-ms tick (annotated). No wire shape changed yet.
- 2026-09-15 (afternoon) — §4 drafted for the Phase 2 refinery (`HANDOFF.md` §57): modes 17–24, the v2 image record,
  the 224 table, op 5 CACHE_SIZE, status 3–5, refusal fields 23–25, the budget options, the v2 vectors. Contract 2.
- 2026-09-15 (afternoon, 2) — Adam's ruling: upstream's three link edits join Phase 2's candidate (§4, the link
  paragraph; `HANDOFF.md` §58); the status head and §3's cache-keep paragraph trimmed to the contract.
- 2026-09-15 (evening) — §4 built on both sides and stated as built (`HANDOFF.md` §60): the checks' order per op; mode
  23's three shapes and its pool; mode 24's inclusive rows, the partial entry's call and field 26; the clip's scope;
  the LUT's nibble order; op 5's lease rule and the v1 window; reasons 11–13 and the v1 modes' order; features `18 7f`.
  §0's status: contract 2 not flashed. §9: the `ref` expectation and the self-test form's rules for the v2 set.
- 2026-09-15 (night, 2) — a second review of Phase 2 (`HANDOFF.md` §62), fork and simulator changed together:
  §4's mode 24 now states the whole rule for a partial refresh — it only ever ADDS its rows, so the frame goes
  whole whenever the panel does not already show the previous one (a message that held the display gate and
  presented nothing, stock content in the framebuffer, a release point, the overlay and the first frame after it
  is hidden); reason **14** added (the display was still busy: the message is dropped whole); reason 13 covers an
  inflate the heap could not give its state; the v1 orders state mode 3/6's under-3-byte check and mode 15's
  codes-then-glyphs order; mode 23's self-test slots have their own pool. §9: a vector may carry `"panel": true`
  and compare the CRC of what the LENS SHOWS, which is where a short hint is visible; three vectors added
  (`v2-panel`, `v2-reach`, `v2-order`), four corrected. Contract version unchanged (not flashed).
- 2026-09-16 — a fourth review of Phase 2 (`HANDOFF.md` §64), fork and simulator changed together.
  §4: a mode-3/6 stream refusal is **not a rollback** — v1 streams the decode into the shadow and a
  refused message leaves the complete runs it had already written (found by a differential fuzz of
  the C against the simulator; the model rolled back, the glasses cannot; `v1-stream` pins it, and
  the model now does the same). §4's DWT note had the calibration's direction inverted: the figures
  read 2.4 % HIGH, and the firmware scales for the 1.024-per-ms tick so they no longer do. §9: the
  `{"stock": true}` op, the 0x5A convention for stock content, and the rule that the stock repaint
  preserves a live direct frame — `stockRepaint` had no caller, so "stock content reached the
  framebuffer" was the one stale condition the two implementations were never compared on. Two
  vectors added (`v1-stream`, `v2-gates` — the lease and DRAW2 checks were dead for six of the
  eight v2 modes) and `v2-panel` extended to 16 steps. Contract version unchanged (not flashed).
- 2026-09-16 (evening) — page staging built on the phone side (`HANDOFF.md` §66): the cache's top 32 KiB as the
  staged-record reserve, the proof by counting field 17. No wire shape changed; contract version unchanged.
- 2026-09-15 (night) — the review of Phase 2 (`HANDOFF.md` §61), fork and simulator changed together, the vectors
  regenerated from the C (every existing expectation unchanged) plus `v2-edges` and `v2-lifecycle`: op 5 takes 64..160 KiB
  (a smaller cache put the v1 modes' bounds past its end) and a request no longer shares the allocated size's field; a
  per-lens pair is checked whole on both lenses; mode 19's order is length → lease → DRAW2 → record; mode 16's refusals
  are recorded; mode 24's partial call is a Damage job's own (0, 0, 0, y0, 640, y1), and the refresh is full after a frame
  the panel-off path never transferred or while the overlay shows; §4 states each op's order, the v1 modes' order as
  built, the ignored high bit, and that a batch is not all-or-nothing. Contract version unchanged (not flashed).
- 2026-11-09 — the phone code packs a face with the characters it has drawn and patches its table in place
  (`HANDOFF.md` §73; APK 0.63, installed 2026-11-10; `v2-tablepatch` ran on glass that day, 11 of 11 on RIGHT). No wire shape changed and nothing was flashed; contract version unchanged. §4 states what
  the handlers already did: a cache write is a plain copy that may overwrite, a list is refused whole, and a list
  with no data is accepted without a generation bump (§65 had read the last as a message lost on the glass; it
  was the self-test driver's expectation). Two vectors added (`v1-tablepatch`, `v2-tablepatch`; 28 in all), the
  other 26 byte-identical from the C.
- 2026-11-11 — §2 gains op 7 and the wear event, which had no line here (APK 0.64 sends one op 7 per session
  start, `HANDOFF.md` §76). No wire shape changed and nothing was flashed; contract version unchanged.
- 2026-11-13 — §5 (motion programs, the first flash) and §6 (local input and bindings, the second flash) taken
  from draft to contract form on `MOTION.md` §6 as ruled that day: one writer, new instruction-level reads (where the
  engine can run; the gesture ids 4 and 5), not yet challenged — see the note above §5. Nothing built, nothing
  flashed; contract version unchanged.
- 2026-11-17 — §5 built on both sides by build C1 and every gap its rounds ruled written in (tagged A.n and R1–R6 in
  §5; the build's record is its `HANDOFF.md` section): the container's list first for 25 and 26 (R1.4), CLOSE's
  present and the stale mark, RETARGET's restart state and shapes, the notify bodies and counters, the phone's
  ladder, mode 25's re-checks, the survival check's true miss, its time and its open point, the cache-with-no-lease
  window, the build's checks. §0 features `0x1ff` on the candidate; §3 field 11 bit 5; §4 reason 14's engine-word
  case; §9 the C1 keys and the OS-tick clock. The link item is left out of C1. Fork candidate `0dab2154…`, not
  flashed; contract version unchanged.
- 2026-11-18 — §6: a dated note of the amendment from the stock input model as ruled (the rubber band's pacing and the tap gate read at instruction level; the per-batch answer; the report-only tap entry; the sequence fuzz); the text itself is amended by C2's first documents stage.
- 2026-11-18 — §6 rewritten from C2's design pass as ruled (the challenge, the rulings prep, the focused read, Adam's
  answers of 2026-11-17): local scrolls, local taps as a setting (`Taps`, default through the phone), the
  applied-state report with COMMIT / DISCARD / SETTLE, LIST as a shift that always applies, what the phone persists,
  the failure envelope and the Not-built list. Not built: nothing of C2 is built before C1 is flashed.
- 2026-11-18 — §6: the amendment from the stock input model worked into the text (C2's first documents stage, D0; the
  dated note removed): the rubber band and the single-tap gate in §6.1 (V; the band's length I), CLAIMS rows beside;
  P3's answer per slot once per batch, which closes the text's COMMIT-over-the-frame defect; P5's owes that may never
  be paid; SETTLE from the lowest S since the last SETTLE; P10's diff with END applied; no 114 for a same-slot local
  close; the tap rule's n-step bound; the report-only tap entry and `Taps`' three values; Main's wrap as the staged
  edge; Q's floor; Main's focus motion as Adam ruled it the same day (depth and today's highlight, no size change; the
  icon grow M2 cut, §6.6); the sequence fuzz as a build condition; the envelope's rows. Sentences marked (D0) are this stage's fillings, ruled as written the same day. Nothing built; contract
  version unchanged.
- 2026-11-18 — §6: the focused read of the report-only tap entry worked in (C2's documents stage D1, `C2-rulings.md`
  §12 B, and §13 on its report): the hook ahead of stock's click gate settled at instruction level (§6.1); the table
  repair in §6.7 — a mode 27 that did not land is re-sent as the one object a later 115 or stock message names (a
  tap 115's form, a 115's mark, an entry not held, a differing prediction, an unreported scroll message), with its
  §6.11 row; the fuzz's `Taps` switches and lost mode 27s, its sixth and seventh invariants (tap and scroll
  liveness) and the repair's seeded cases; an entry's presence is its own mark; what a dropped tap shows per `Taps` value (§6.7, §6.12);
  field 37 the last fire that drew; the report-only vectors; a done local counts for 17; a click from a tap that
  matched no entry not counted in u. Sentences marked (D1) are this stage's fillings, each ruled as written on 2026-11-18. Adam's calls of that day are in
  the text: `Taps` defaults to `report`, the press keeps coming forward until the window's first frame, and under
  `report` a tap the phone does not act on shows nothing. Nothing built; contract version unchanged.
- 2026-11-18 — §6.10, §6.8, §9: ruled on C2's build spec (`private/build072/C2-decisions.md`) — the sequence fuzz's
  eighth invariant (one move per gesture) and the readings of (2) and (7); three v3 inputs made build-neutral, a
  vector's `features` as a list, the op `page` and the key `K`; `probe c1=4` lifts stage 4's hold-back as the Settings
  row does. Nothing built; contract version unchanged.
- 2026-11-18 — §6.2, §6.3, §6.8, §6.10: three places the vector stage found silent or at odds, ruled — the op `page`'s
  values; mode 27's check order names ENGINE (15) between DRAW2 (9) and BIND (15), and §6.8's sentence follows it; a
  fire's parameters are evaluated in index order, the first edge or 12 deciding. Nothing built.
- 2026-11-18 — §6.3, §6.5, §6.6, §6.8: the readings the two build stages (the fork's F1, the simulator's DS) each made
  where the text was silent, ruled before their meeting — the table is empty for every reader while `bind_live` is 0;
  the ui_task's send order with outcome-3 bodies; a refusal body's field 3 for COMMIT only; h0 and h1 both 0 or both
  1..2048; mode 28's length counts from after the mode byte; field 37 at the first drawn step.
- 2026-11-18 — §6.2, §6.6: from the first review pass of the fork's C2 code — a fire presents nothing for its closes
  (said in step 11); a scaled DRAW's source is never `self` (12).
- 2026-11-18 — §6.1: the page test on LEFT settled at instruction level (it reads 0xE0 whenever RIGHT's does; the
  initialised data recovered by `research/rwinit.py`); the read before the dispatcher is V.
- 2026-11-18 — §6.5, §6.8, §5.11: from the fork's second review pass — a 115's field 16 and telemetry 37 are left out
  when the cycle counter was not running (the hook starts it at a matched entry, as upstream's timing start does);
  mode 28 named among the modes that read the cache without the engine word.
- 2026-11-18 — §6.6: a scaled `self` is 12 at a PLAY and a RETARGET, 5 at a COMMIT and a fire (their order refuses
  any `self` first); two vectors added and filled, `v4-scaled-self` and `v4-param-order` (66 in all).
- 2026-11-18 — §6.4, §6.5, §6.7, §6.9–§6.12, §5.3: the phone's rulings of C2's build worked in (documents stage D2,
  `private/build072/C2-decisions.md` U–X) — every answer naming a list rides behind its LIST with shift 0, which
  replaces the table repair's LIST re-send; DISCARD and SETTLE name their S 0x4000 below, and the lower bound kept
  since the last SETTLE is removed; P1's keyframe on a refusal record naming 27, the table again after a refused flush,
  the re-send after a batch dropped whole (8 / 14); `tapsLive` needs BIND in force; Main's strip covers every row it
  shows, at a period by height that a step fits (the step times measured on his pair, M), with what it costs in a
  burst; staged rows kept current by re-staging into fresh space, never by a discard for age; Main's wrap rows read
  from the code; the fuzz's answers that do not land and three seeded cases declared. Nothing built.
- 2026-11-19 — §6.7: three phone-side rulings from the walk of the text against decisions U–X (P3: a COMMIT stands
  and the drawing subs that meet its areas wait for the next batch; P1: a telemetry read at a burst's SETTLE when a
  COMMIT has had no outcome-3 body; P9: the disarm's DISCARD from S_heard + 1 − 0x4000 at the disarm). The compositor
  does not merge two rects into one that reaches into a bound list's area where neither did (stage DI).
- 2026-11-19 — §6.7: the phone-side rulings of the fix rounds after the two review passes of the phone's half
  (decisions AF, AD.2, AL): every return of a list to the front names the phone's current row (a DISCARD after the
  SETs in the batch that binds it again); the cells held back behind a COMMIT wait for the adopted motion's end; on
  a 256 KiB session a row-form change is switched to a second strip with no withdrawal; a notice on screen is a
  cover; the re-stage pace is one row per 5 s in all. §6.2: the hook's cost with BIND not armed as read at
  instruction level in the candidate image (the flash-readiness review).
- 2026-11-19 — §4 (op 5), §5.8: the last session's cache size is kept across a restart of the phone's process as a
  lower bound of every lens's cache (decisions AD.1, AH.1); a new process's first start asks at most it.
- 2026-11-19 — **§7 written: the effects build C3** in contract form from the C3 design pass as ruled
  (`private/c3-design/C3-design.md`, `C3-decisions.md` A–C): program records of version 2 (an 8-B header with OWN and
  LAND, 40-B segments), the owning instance and the held present, the source and backdrop `new`, PIECES, SHRINK, the
  two-axis DRAW, GLYPHS with its hash, PLAY-AFTER (mode 26 sub 8), LIST-RING (mode 27 sub 4) and SET's kind 3, flag bit 6
  EFFECTS, DamageCaps bit 11 (`0xdff`), refusal 19, telemetry 40, the 115's field 18, ladder stage 5, the plan's late
  step. Updated where they live: §0 (bit 11), §3 (the flag and field indexes), §4 (the reason index), §5.2 (a future t0;
  the late step), §5.4 (the version-2 rows, pref 14–17), §5.5 (subs 3–5 and 8), §6.2 (steps 7, 9, 10, 11), §6.3 (SET's
  kind 3, LIST-RING, the order), §6.5 (field 18), §6.8 (stage 5), §6.12 (two pointers), §9 (the v5 set, the framebuffer
  in the model), §10. The drafts that were §7 and §8 are §8.1 and §8.2 (§9–§11 keep their numbers). Nothing built.
- 2026-11-19 — §7 rewritten on the independent read of the contract (`private/c3-design/C3-contract-read.md`) as ruled
  (`C3-decisions.md` E, E0): in-place verbs for OWN programs only (bound programs stay absolute; the base is b = d; the
  base-reset mark, the local in-place direct path and END on the shadow for an in-place COMMIT removed); the fold
  condition restated, a later track meeting a moving in-place track refused (12); PLAY-AFTER records a done owner too,
  its due time after t0, its waiting test on the states as a present began; a SET checks only the record's own bytes;
  §6.6's H rule scoped to DRAW; the cell index, the stagger table, wrapping products, LIST-RING's bit, the fill by phase,
  rain's bounds, a rain glyph clipped to its cell, rain in place with still offsets, version-2 FILL and eased levels;
  meeting by the owned rect; the closing present's exception and a cache write's close; the phone CLOSEs the out half
  after the in half; **the source window on DRAW version 2**; **renderers clipped to their area and the step budget**
  (≤ 6,400,000 u ≈ 100 ms, 12); **the fast DRAW path** (one walk per instance, a kept start, runs; behind EFFECTS, its
  pixels C2's); pointers in §5.2, §5.3, §5.6, §6.2, §6.3, §6.5, §6.6, §6.12. Nothing built.
- 2026-11-19 — §7 on the reader's second pass as ruled (`C3-decisions.md` G): **the step budget's cap is 8,000,000 u
  (the largest period) over the sum of every instance that can draw**, a PLAY-AFTER and the instance it waits on counted
  as the larger, terms 64-bit and computed from both lenses' rects, RETARGET budgeted, every term an upper bound of the
  form §7.12 now requires (the run blit, the byte table, a byte fill or copy, the glyph walk by record bytes, a source
  window's L by its rows), the designed programs at four heights; **the renderer is the instance's** (chosen at its
  walk; a disarm of EFFECTS closes nothing, as ENGINE's and BIND's on the installed build); a RETARGET walks again and
  recomputes the kept start; the kept start per record segment; a source row decoded once a step; glyph records
  walked once (decisions F); a PLAY-AFTER's base is its out half's last pose; the phone's CLOSE after an in half not
  sent over a slot PLAYed again, its stuck-waiter CLOSE and the tag rule; two owners meet by their rects; the stagger
  table still walked at stagger ≥ steps; the window's wording; §5.8's CLOSE-all names EFFECTS. Nothing built.
- 2026-11-19 — §7 on the fork lane's F0 + F1 report as ruled (`C3-decisions.md` H): **every meeting decided by one box
  over both lenses' owned rects** (the held copy and LAND stay per lens); `present_shadow` reads the owns marks first and
  claims the word only when a slot owns, field 33 counting only such claims (§5.8 pointer); **the shadow an owner reads
  is always the live one, and a container rebuild ends every owning instance** (the model's and the vectors' form named);
  the version-2 header's reserved bytes 0 (5); the field rules decided after substitution; the none-backdrop rule's
  REVEAL exception narrowed to exactly one REVEAL between WAITs (the lane's "every non-WAIT segment" accepts two, which a
  fold makes lens-dependent); telemetry 40 bits 4–7 count drawing slots only. Nothing built here.
- 2026-11-19 — §7 on the vector lane's three two-way readings as ruled: **codes 0 and 32 draw nothing, name no glyph
  record, are never walked and add nothing to the budget, in CELLS and RAIN alike** (§7.6, pointed to from the draw, the
  read range and §7.12); RAIN's term counts every lit cell by the longest glyph among the alphabet's other codes (a
  bound that ignores which codes are drawn); RLE length and "its width scales" defined; **the plan's W while a slot
  waits is the earliest due time over all slots** — 0 behind a late out half, t0 − now once it is done (§7.7, §5.2);
  `v5-order` gains a version-2 capture range past the cache. Nothing built.
- 2026-11-19 — §7.3's live-shadow paragraph corrected on `C3-F2-facts.md`: the display gate does not exclude stock's free
  of buffer A and nothing the copy hook reads shows it, so the rule needs one new patch site at `0x00493DAC` (Adam's
  word); the no-site form the fork builds until then, and its effect on the vectors, stated for the lead's ruling.
- 2026-11-19 — **the one new patch site** as ruled (`C3-decisions.md` I): the call at `0x00493DAC` to
  `damage_container_destroy`, inert below stage 5 (C2's window between a job's publication and its copy stays there),
  armed: the gate, the word, every owner ended, the published pointer withdrawn, then the stock destroy. §7.1's facts,
  §7.3's rule (the no-site form removed; §7.15 says why it is not built), §7.13's host pin, §7.14's row; "no new patch
  site" became "one new site, `0x00493DAC`, not on a start path".
- 2026-11-19 — the site as the fork built it, ruled (`C3-decisions.md` K): **it keys on an owning instance being open,
  not on EFFECTS** (none open: straight to the stock function, so stages 0–4 stay C2's; one open: ended whatever bit 6
  says); its gate take waits as the image worker's (1,000 ticks, `0x0047383C`) and, not had, withdraws the pending job
  while owners still end and the stock destroy still runs. §7.1, §7.3, §7.13's pin, §7.14's row.
- 2026-11-19 — the simulator lane's seventeen two-way readings decided (`C3-D2-report.md`, "The seventeen"): an
  opening OWN program meets by its box; a refused PLAY-AFTER's body carries its tag; the deferred empty sets no stale
  mark; the stock path ends done owners and a lost claim there counts in field 33; the budget's waits counted as
  f(i) = max(C_i, Σ f(waiters)); GLYPHS' reserved bytes 0 and RAIN's aux0 0 (5); xR/dxR ignored off per-lens tracks;
  the stagger table check on either layer; a staggered table's level read at min(t, n'); SHRINK's eased levels 0..15;
  every non-WAIT segment's ease of an in-place track at the walk; the none-backdrop rule's one containing track;
  overlapping pieces by both tests; RETARGET's W from the source's width; no field 18 when v = c'; the window's rules
  at the record walk only. Nothing built.
- 2026-11-20 — the phone lane's seven readings and part N's (`C3-decisions.md` N; `C3-D2-report.md` "The seven"):
  REVEAL's levels ignored in version 2 (the phone writes 0); the GLYPHS read range counts each font a glyph entry is read
  from whole, not a 0/32-only font, not an alphabet's padding, no other list of a cell table; a SET judges no budget;
  END painted by the engine's renderers; stage 5 on a build that cannot arm it, `probe c1=4` lifting its hold-back,
  EFFECTS after BIND; the phone's CLOSE before a write reads the meeting box. Nothing built.
- 2026-11-20 — the meeting's two causes as ruled (`C3-decisions.md` R): on a track that is not per-lens no rule reads xR
  or dxR (§7.2 says it once; §7.4's radial rule, the in-place rain and "moves pixels" tests and GLYPHS' positions read the
  R side on a per-lens track only); §7.8 repeats §6.3's check — a LIST-RING with EFFECTS clear is refused 15; §7.9 lists
  every C3 sub, kind and record form with its refusal when bit 6 is clear. Nothing built.
- 2026-11-20 — the two review passes of the built code and their fix rounds (`C3-decisions.md` T–AH): §7.9 telemetry 41
  and the hold-back to stage 3; §7.11 "a transition plays in full" (its writes leave both owners open; the phone
  sends no wrap PLAY while one is in hand); §7.12 what the budget's terms do not carry and the cycle's cut at its
  lowest slot; §7.4 the fold bound for random pieces; §7.3 and §7.14 as built after the second fix round — the destroy
  withdraws any pending job, a copy that left an owned rect out keeps the stale mark, so presents are whole while an
  instance owns.
- 2026-11-21 — the DM spec's S2, S4, S5 and S6 as ruled (`C3-decisions.md` AD), built with stage DM-0: §7.11 the ring
  list offered only where the list's own paint wraps (Main's eight rows at 288 and 352), P3's and the tap rule's
  distance modulo the count with the prediction at v, LIST-RING at every writer of the list's LIST (the riding one
  included), the fallback PLAY from the ring strip, a pitch-form change as one batch with the mark kept; §6.4's wrap
  sentence and §6.11's phone rows point there; §7.14's RING row says the riding LIST-RING heals a lost one (no table
  repair re-sends a LIST).
- 2026-11-21 — DM-0's first review pass as ruled (`C3-decisions.md` AZ), stage X2M0: §7.11 the fallback PLAY on a ring
  staging goes (no staging holds a wrap record at stage 5; an edge reported at a ring list's end goes as the shell's
  frames), with it the empty-list sentence, replaced by what the phone does when a ring list's message does not land;
  "no wrap PLAY while a transition is in hand" replaced by why none meets one (a notch at Main's end under a transition
  is a ring fire refused 19, applied as today); the wrap notch's owe "outside its rubber band (§6.1)"; the pitch-form
  sentence (S6) back to its text before DM-0 (it comes with the stage that builds Crush); §7.14's RING row keeps the
  part the ring vectors back.
- 2026-11-21 — DM-0's second review pass as ruled (`C3-decisions.md` BB), stage X3M0: §6.7 P1 — a batch dropped whole
  re-sends its entries' SETs and CLEARs and no LIST (the riding LIST carries the mark; a LIST of its own made an adopted
  notch's COMMIT a DISCARD); the table repair reads a scroll's fields 10–14 only on outcome drew (a fire refused 19 is
  no evidence); the counting gains the cause `owner` (a fire refused 19); §6.11's two phone rows follow; §7.11 the
  start's and the whole table's order [CLEAR, SETs, LIST-RING] and what a LIST-RING refused there leaves.
- 2026-11-21 — the fast-path fit, the focused read and its fix (`C3-decisions.md` BE, BI; stages FF, X4M0): §7.12 gains
  the phone's fit of a fast-path step (three modeled figures, the period rule as the phone has applied it since the
  first trial, what the 114's field 9 corrects); §6.10's riding-LIST sentence says the case that now holds it end to
  end (a re-stage's batch lost whole on RIGHT alone) and that on glass a refusal on LEFT fails no ack. No rule's text
  changes for X4M0's first item: a report handled while a cover is up is "not in front" by §6.7's own words (the
  phone's focus); the code now reads the shell's answer and not what the last pump told the rules.
- 2026-11-21 — his first stage-5 session and the build after it (`HANDOFF.md` §101): §7.11 gains the transitions'
  backstop counted from RIGHT's out-half body, Matrix's one bent step with its reason, and the pitch switch; no
  firmware change — every sentence is phone code against the installed C3 build.
- 2026-11-22 — §8.1: two candidates for the same build from Music's motion update (`MUSIC.md` §14.2 E), not designed.
- 2026-11-23 — the documents' audit and trim (no rule's text changed): the phone's figures follow the code's later
  rulings (§6.7 P9, §6.8, §6.9, §7.11, §7.12); which build is flashed and the vector set's count are `REMINDER.md`'s.
- 2026-11-24 — §6.7 P9: one strip at every cache size (a row-form change withdraws the list); Main's band slots per
  row with two spares (K1-2 stage 1; decisions BC O1, O12).
- 2026-11-24 — §7.11: Matrix's plane includes Global `Depth`, and its last fallback is a refusal; §7.12: the fit
  of a transition's step, with the period stretched to the tier's length for the four effects on the fit (X2MX2).
- 2026-11-24 — §6.7 P9: the switcher wheel's block as a resident tenant of the region, and in-place writes to
  records only an unbound list names (DW-1a).
- 2026-11-26 — §8.1: one candidate from Music's motion update (the timer's digits need no cell); §9: Music's four
  held-lane shapes (stages L and S).
- 2026-11-26 — §5.9, the phone's half: every cache write that shrinks goes as mode 25 while ZWRITE is in force; a
  refused one is a missing write that field 17's count finds and the shell writes again, and nothing is sent again on
  the refusal record itself (C3 OM-1, OM-1F, OM-1P). §6.9 and §7.11: Matrix as Main's scroll effect at stage 5, its
  records part of Main's staging (C3 DM-2a, DM-2aF). §6.10: on the glasses a refusal on LEFT fails no ack; §7.14: a
  lens's S stays ahead until a release point or a restart. §9: every ship act captured again after OM-1, and
  `v5-dm-rain-fire` (C3 OM-V, DM-2aV).
- 2026-11-27 — §6.9 and §7.11: Scramble as Main's scroll effect at stage 5, its records (the noise glyphs, a private
  font per face, the rows' cells and their tables) part of Main's staging; its noise is part of the records, so a
  change of length or frames that changes it stages again, and Auto's steps are floored at the noise + 1; §7.12: a
  drawn cell in a step's cost (C3 DM-2b, DM-2bF, DM-2bG). §6.7, §6.10 and §6.11: on the glasses a refusal at the
  decode fails no ack on either lens; a failed flush on a refusal is Damage's rig's own choice (DM-2bF). §9:
  `v5-dm-cells-fire` (DM-2bL).
- 2026-11-27 — §7.11 (phone rules): a window's list arriving under a transition whose effect does not hold the cache is
  laid out and its records written in the run, its count first read at the last record's acknowledgement, never between
  two of its records, and it is offered at the first poll after the run's end; under Encode and Matrix it is painted
  only, as before (LO-1, decisions GC).
- 2026-11-30 — §8 is C4's contract (Adam's go, `private/build087/decisions.md` D7): ROWS (GLYPHS kind 2, caps bit 12,
  ladder stage 6), the tighter glyph walk, PULSE (mode 26 sub 9, flag bit 7, caps bit 13, telemetry 42–43, stage 7),
  the v6 vector list, the failure envelope; the firmware clock and chrome stay a draft, not in C4 (§8.1). §7.12's glyph
  line corrected to the token-at-a-time writer the C runs. §0's caps line gains bits 12–13.
- 2026-11-30 — §8.3–§8.12 after the contract's read (`private/build087/CR-read.md`, the lead's D9): Pulse's schedule
  handed to the engine thread with a generation byte, the thread never taking the engine word; the restore derived;
  no lapse check on the engine thread (an end bound of 90,000 ticks instead); a PULSE makes the thread at first use
  (11); depth signed (a dip); the post through the constant `0x00473FF7`; no inverse bit on row items; the hold-back
  lands at stage 3; the v6 list completed; Scramble's key against today's Main stated.
- 2026-12-01 — §12 written (the animations' first engine family, `private/build087/ANIM-AC-brief.md`, D28): the
  vacated part's new screen (`src` 0x10 / 0x11 and its ramp), the line profile, FLOW (verb 7), SHRINK's carry, row
  profile, quiver and column-map path, BURN (verb 8), PIECES model 3, a later track that waits out the move; bits
  14–17; the v7 set; Melt, Wobble, Fire, Shatter and Squeeze-pop as worked examples; two points open (§12.16).
- 2026-12-01 — §13 written (specks and lines: TILES, verb 9, with the mask, the schedule, the specks and the overlay; LINES, verb 10, with the line, the sine table, MESH and BOLT; bits 18 and 19; the contract only, not built): two points open (§13.16).
- 2026-12-01 — §14 written (the row effects: the decay backdrop 0x22 and its bounded exception before step T; ROWS opt
  bits 2 `flap`, 4 sparkle, 5 sparks and 6 drum with the drum record; bits 20–24; the contract only, not built): two
  points open (§14.14).
- 2026-12-01 — §12–§14 after their reads (`private/build087/ANIM-ACQ12.md`, `-ACQ13.md`, `-ACQ14.md`), as D35 rules
  them: an odd width's last line a nibble; the waiting track a defined term that paints no whole area for the
  none-backdrop rule; offsets and heights in 2-byte entries saturated; the column map proved twice on §7.5's inputs
  alone, the pixel-at-a-time writer host-only; TILES' and LINES' records in the read range; Lightning's in half carries
  the bolt and runs its own level; one old and one new speck a tile; the bolt column after bd; the path parameters, a
  LINES track over an in-place track, the streak's and GLOW's terms; Drum's centre a panel row; no sparkle at a space; N
  and life from n; the values in §7.2's order; the open points ruled (§12.16, §13.16 and §14.14 list what is not built).
- 2026-12-21 — two additions for the next image, the contract only, not built: §8.5 gains `scale` (ROWS opt bit 0, bit
  25: one row squeezed in height) and §8.6 BEATS (mode 26 sub 10, bit 26: a Pulse schedule with a time and a depth for
  each beat), their lines in §0 and §8.7–§8.12; §8.9: Crush plays on text rows through `scale`, Flip stays on pictures.
  §14.8 holds one order of refusals for `scale` and §14's four bits, whose vectors list `0x7fffdff` (§14.11). §14.13: one
  bound on ROWS' whole stack path, 1,000 B, in place of a limit a frame. §13.15 and §14.13: the measured figures of the
  build with TILES and LINES (PC build). §9 points to the v7 and v8 sets.
- 2026-12-21 — §6.8 and §5.8 (phone rules): an absence is not a restart — an end of LEFT's link 60 s old or more at the
  start, with no reset of RIGHT, holds nothing back; the note at the end says "may have restarted" and the start gives the
  verdict; an end of LEFT never lowers a stored 4–7 on a build with bit 10; under a hold-back a further restart, RIGHT's
  reset included, lowers the stage armed and not the stored one; a case-in excuses no reset once any rung was armed after
  it (KPR-2).
