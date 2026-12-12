# Where we are, and what to do next

**The entry point for a fresh session**: what is true now, what is next, where the records are; history lives in
`HANDOFF.md`; where the whole system is going is `final_form.md`. Read `CLAUDE.md` → this file → **`HANDOFF.md` §106** (12-07 → 12-08, no build: the K line, the popover line and AK1 brought onto `main` in two landings) → **§105** (11-30 → 12-03, no build: C4's phone side built on branches) → **§104** (11-29, no build: the end state designed and written down, the order of work re-ordered against it, the old sessions that used his credits) → **§103** (0.86, staged 11-28: a window's list loaded during its opening transition, the text-rate probe) → **§102** (0.85) → **§101** (stage 5 on his glasses; APK 0.84) →
**§100** (APK 0.83: the scroll rules, Main's scroll effects, the notice on the engine and the transitions in one
build; the ring list built and read once) → **§99** (C3 flashed on both lenses, the first sessions and the stage-4
trial) → **§98** (C3's final candidate and its flash-readiness review; the transitions; his fast-scroll session read
against the rules: late echoes, not lost reports) → **§97** (APK 0.82, his look at 0.81, C3's fork package with its
model and vectors, Music's first half complete) → earlier by number (§84.2 and §89.5 the lead's calls he may reverse,
§83 his lean correction, §65 Phase 2 and the protocol, §48 the fork) → **`REPLAN.md`** (§18 the order of work, as
re-ordered on 11-29; §17 the lean correction; §14 his rulings) → **`CONTRACT.md`** (before any window or interface work) → `FIRMWARE.md` / `FORK.md`
for firmware. Firmware facts: `CLAIMS.md` → `research/fork-reads-2026-09-13.md`.

## Where we are

- **Where it is going is written** (2026-11-29, no build): `final_form.md` is the end state, and `REPLAN.md` §18 is
  the order of work re-ordered against it on his ruling of that day (`HANDOFF.md` §104).
- **The glasses run the fork's C3 build at ladder stage 5.** C3 (pin `58741c4a…`) is on both lenses since
  2026-11-20 12:33 (`HANDOFF.md` §99); the rollback is C2's `b3f04453…`, kept in `fws/`. Stage 5 (the transitions)
  is armed since 2026-11-21 12:41 on his word (§101.1). The way back from stage 5 without a session: `python3
  tools/ladder.py 4` (`DAILY.md`).
- **The PC runs 0.86 and the staged APK is 0.86** (§103.5; versionCode 86, staged 2026-11-28 03:29–03:32 from `main`
  `8edbfb1d`, on his words of 11-27 and 11-28): the PC since 03:31 (the record opened with its epoch kept, 138 entries;
  no migration, no error line). **His phone runs 0.86** (its journal: sessions on `apk 0.86 (86)` at 11-29 12:04 and
  11-30 14:24; his word of 11-30); since 11-30 15:58 it is the APK's `release` variant (the same code, version and
  key; staged 15:52 on his "Ready"; the debug APK is `~/.damage/backup/damage-wm-0.86-debug.apk`). Measured that
  day, 3 minutes of release against two days of debug: the mirror's scan 23.1 → 7.8 µs a row, the truth check a
  flush 8 → 2 ms (medians), a flush of 200–2,000 B inside the write call 49 → 25 ms, a played program applied to the
  mirror 33 → 17 ms (means). The debug build was about a factor of 3 of the phone's distance from the PC on those
  loops (recorded as 70–93 times, §100); the rest is not measured. 0.85's jar and APK, and the record files as they stood at the stop, are in
  `~/.damage/backup/` (`pre-0.86/`; the way back: `DAILY.md`).
- **What 0.86 carries beyond 0.85** (the code of `main` `8edbfb1d`; the whole battery was green on that tree on
  2026-11-28 between 01:40 and 03:28, the counts below): a window's own list is written and counted while its opening
  transition runs (LO-1; on 0.85 the list was offered a median 1.96 s after the act, measured on his glasses over 14
  opens; on 0.86 a median 0.94 s over 22 opens of lists with path effects, 0.24 s after the transition's end, and
  1.78 s over 3 opens of lists with glyph-run effects — measured 2026-11-30 from two days of his journal), and the probe
  `txbench` (TXB: six test programs, about 35 s, run only on his word; its number decides the end design of the
  windows' lists, `private/c3-design/TX-spec.md` §1.3). No picture differs from 0.85 (the snapshot judge: 0 px).
- **The text-rate probe ran on his glasses on 2026-11-30 15:46** (on his word; 30 of 30 plays reported, height 352;
  measured): a text cell on today's renderer costs 27.2 µs (X_text), the per-cell overhead 2.8 µs, text against the
  picture path for the same ink 1.14; a cell walked with no write 19.2 µs. By `private/c3-design/TX-spec.md` §1.3
  that is the band "text rows everywhere at 288–352": at his height every list holds the 16 ms step as text rows
  drawn by the glasses (the densest list holds up to 36–47 µs, modeled). **C4, the one firmware
  build it selects, has his go (2026-11-30):** text rows on every window with Scramble on every list, a faster glyph
  walk and Global Pulse. The firmware clock and the rest of the firmware chrome are left out of this build
  (measured: a firmware clock would save one small flush a minute on the silent page and nothing else) and are
  decided with the offline home. The plan is `private/build087/C4-spec.md`; where it
  stands is the next point. One flash sitting at its end, on his in-the-moment go.
- **`main` holds 0.87** (versionCode 87, versionName "0.87"; `ea9a92b5`, 2026-12-08; `HANDOFF.md` §105, §106; the
  lead's records `private/build087/decisions.md` D185–D193). **Nothing of it is staged, deployed or installed:**
  staging its APK (the `release` variant) and the PC deploy wait for his word, installing is his, the flash his
  in-the-moment go. C4's phone side is in it whole: K1 and K2 since 12-01; since 12-07 Music L2 (Scope and the card's bar
  in one chain), the first animation family A1 (The Batman, CRT off/on, the emblem block) and the lyric Wipe; since
  12-08 the engine's twin for C4 (K3), every list on text rows at ladder stage 6 with Matrix on rows among it (K4),
  Global Pulse at stage 7 (K5), the differential fuzz's C4 pieces (FZ) with the simulator brought to the contract in
  two places (FZS), the popover line to the deck (P2–P4b) and the second animation family's simulator side (AK1:
  `FIRMWARE.md` §12's additions in the simulator and the Motion DSL, the v7 vectors). Stages 6 and 7 are built and
  not armed: the ladder changes only on his word. **Since 12-09 to 12-12 `main` also holds the popover family's
  stages P5, P6a + P6b, P6d, P6c, P6e, P7w, P7 and P7c** (the family's stages on `main` are P1–P7c, P1–P4b of them in
  0.87; P8 is to come. What they add: an ask answered on the glasses: its choices, a typed line, `Done`; the Claude
  path: a card or an ask from a Claude Code session on his PC through `tools/damage-show`, the card opened from its
  notice on the glasses; a card that draws a chart — bars, a line, a gauge — and pictures, its text first and a
  picture's lines after; the `Claude` Settings category, Files' `Claude` location, a card that arrives late kept for
  his next open; a notch inside a box's body — a confirm's, a deck's, a card's — sent as one copy and a fill, a
  picture's landed lines kept through it; the `Popover width` rows (Global and the Claude category) and a notice header
  that always fits; every box priced on the simulator by `desktop --popover-check DIR`; a box's rows 2 px further apart
  on the faces whose ink is odd (measured on the PC's rasterizer: Clear Sans at every Font size, Fira at 130 %,
  JetBrains Mono at 115 and 130 %), so a cursor's notch goes as text — a card at 352 shows 8 body lines, not 9, and a
  notice at the 100 % face 2, not 3: its third line scrolls, the bottom rule's mark saying so; a menu and an ask
  lose a row the same way (modeled from the faces' metrics, not measured: at 352 a menu 8 rows, not 9, an ask 9
  lines, not 10; at 416 a menu 11, not 12; at 480 a menu or a deck 13, not 14). **The check's open set**
  (its FAILED cases, exactly what `PopoverCheckTest` requires; simulator, contract 2, Cached text on): a card closed over
  the ask it came from 4,188 / 5,890 / 6,132 / 6,362 B at 288 / 352 / 416 / 480 (bound 3,072; its open at 416 and 480
  over too, 1,040 / 1,070), a text card's open 1,040 / 1,070 B and a long deck's 1,068 / 1,145 at 416 / 480 (bound
  1,024), Files' card's own first flush 1,035 B at 480 — 9 cases. Their cures are a stage of its own (P7d: the cached
  path at a nearer plane's edge, or the depth of the cursor row's band under a box — not designed yet).) **and Music's Bars,
  Mirror bars, Meter and Pulse as programs the glasses play** (stages V1a, V1b and V1c; the whole core suite at the last
  landing, 12-12, 2,786 / 0), **none of which is in 0.87:**
  the battery ran before them, and what is staged on his word is the battery's product tree with documents and test code (`665a873c`). Also on `main` since 12-01 and 12-03: the race cure, the popover's
  first stage, the film tool (`desktop --film`, a cue sheet and a verdict on every take) and the scrolled bodies'
  first stage (Tmux's scrollback on the kernel's slide with 100 context lines; Reader laid out from its images'
  headers). The seven fuzz files on which the simulator and the firmware's C disagreed in no known form are judged
  against the contract: three causes, none a case the shell sends, nothing holds the flash (§106.4). The firmware
  candidate is the fork's local branch `anim1` (head `4ddb8eb`, features `0x11fdff`; its patch sources equal
  `2fd0fd0`'s, the newer commits are host lists and a README sentence), with `c4` (`0bfb369`, `0x3dff`) beside it;
  neither is pushed. The candidate's image (sha256 `7c856db8…01b5`, 4,448,875 B) builds to the same bytes (12-01, and
  twice on 12-08), `tools/verify.py` 46 of 46 and its `--selftest` 120 of 120, and the fork's three host runners exit
  0 over `main`'s vector folder; it is not in `fws/` and nothing is prepared for flashing. **The vectors:** 342 files
  on `main`; 337 run on `0x11fdff`, the candidate's feature word (303 name it; the 34 of contracts 1 and 2 carry no
  list), and five keep older builds' lists by design (the rule: `FIRMWARE.md` §12.13); on the PC the simulator and the
  candidate's host build answered the 329 of 12-08 alike (stage VW). Since then V1a's four, V1b's two and V1c's two lane
  files were added and the 14 ship acts that P6c's `Claude` row moved and the ten that P7w's `Popover width` row moved
  were recorded again, all filled by the fork's runner
  (no firmware change). Nothing of this is measured on the glasses. The steps left: Next.
- **Owed with other changes** (§103.6): the rate job for `WindowListShellTest`'s K12S3a. The local-rules race that could leave the cursor on two rows and the test rig's wake loop
  reading its clock outside the model's lock are cured and on `main`. The two rigs FLK2B corrected (`MusicHostsTest`,
  `GlyphSubsetShellTest`) are on `main`; their forty-run rates, each class alone on `wip/087-flk2` `1b02cbc1`:
  `MusicHostsTest` 40 runs, 0 red; `GlyphSubsetShellTest` 40 runs, 0 red (`private/build087/work-FLK2B/rate/`). Their
  lines in `private/flakes.md` are closed.
- **What 0.85 carries beyond 0.84** (the code of `main` `e2147fac`: the whole battery was green on that tree on
  2026-11-27 between 09:23 and 11:14, the counts below, and the upgrade check on a fresh copy of his PC data held 23
  checks of 23 against it): at stage 5, a window's own list bound on the glasses beside Main's (K1-2: Main on one strip with band
  slots per row, its region about 100 → 65 KB on the test rows, measured; the rows kept current; each app's `Scroll
  effect` row), the switcher's wheel drawn by the glasses from a block resident in Main's region (DW; the `Switcher`
  row, Drum or None), and Matrix and Scramble as Main's scroll effects (DM-2a, DM-2b); every cache write that shrinks
  sent deflated (OM: about 1.1 s less link time at each session start and each wake on his records, modeled); every
  transition filling its tier's length, the rain's plane never behind Global `Depth`, a scroll effect stepped
  through several values at once no longer coming back as the first for a moment,
  Encode's costs once an act; Music's first half (S1-4: on the PC's record, the PC as an output) and its progress bar
  and Scope played by the glasses at stage 5; Games and Settings on the PC's record with a Settings page, and the old
  phone–PC sync removed (S1-5; `Profiler`, `Diag overlay` and `Head tracking` removed, `Battery alert` hidden); the
  health view (R-b); a lens the phone still holds a link to connected by its remembered address (BL) and a wake from
  Silent Mode that keeps the links (BW); the test rigs' fixes and the "Open on PC" opener a required argument; a journal
  note where a play's body is counted above its planned steps (`DAILY.md`). Every vector file is filled by the fork's
  runner and the model agrees with it at 0 mismatches.
- **The whole mutation list was swept on 2026-12-03 → 12-05** (`research/mutations-c2.json` on `main`
  `82e2748a`, machine time only; `HANDOFF.md` §105.5): 823 of 867 rows caught, 32 declared without a pin, 2 that no
  longer compile, 10 not caught; of K3's and K4's 164 rows on K4's final tree, 154 caught and 10 not. With K5's 3,
  one of the confirm stage's, one of the lyric Wipe's and AK1's 3, 31 rows no sweep caught; the rows stage (ROWS, on
  `main` since 12-08) settled 30 of them on the merged tree, and a corrected act of `ResidentListsShellTest` the last
  (`K4c-a-resident-judged-by-the-number`, 12-09: the late report now names the row beside the other list's cursor,
  where the place clause alone decides): none is open. The reading of Crush, Flip, Matrix (the transition and the scroll
  effect), Scramble, the wheel and OM is closed (no defect open): only an instrument or the glass reopens it.
- **Owed on glass from his earlier looks:** his answer to §97.1's question (in very fast scrolling, are the lenses
  a whole row apart, or the same row at different positions); at his next fast-scroll session the phone's `/log`
  pulled early (the late echoes' cause, §98.6, is inferred until a stock message's arrival is read there); C2's
  trial reads (§94–§97): the feel of Main's scroll and tap, fields 16, 33, 34, 37, 38, `tapdrop`, `snapback`, the
  114 and 115 gaps, LEFT's first step on 240 fps video; C1's numbers as he uses the glasses (the 114 gap counts,
  field 33 under a working shell, the round trip's p90) for C2's constants (`FIRMWARE.md` §6.9); of `FORK.md` §7's
  stage-5 checks, a page rebuild and a both-temple long press during a transition are in no record yet (§101.1
  read telemetry 40 and 41; no reset).
- **For his eye on 0.84** (each modeled): Warp and Flip play 3 even steps a half at his Select (they were about 4
  uneven ones); Matrix's drops gather for a few frames, hold one, then fall; in his fastest bursts (about 120 ms
  between notches) Crush's far rows jump about 23 px at each notch — the installed firmware starts every notch
  from the rest before it; at stage 5 the switcher's panel has a black margin of its depth. **Said at 0.83's
  staging for stage 5** (each modeled, none seen on glass): LEFT may lag RIGHT by more than a step; with `Popup ·
  Fade` or `Slide` checked a notice arriving right at a transition's end may cut LEFT's last step or two; Encode's
  boxes are black on light backgrounds, text in a face the glasses do not hold and the default clock's bars do not
  scramble, an Encode Select's first image comes about 69 ms later on a dense page; the period clamp (600 or 800 ms
  at 4 frames plays 500; 800 at 6 plays 750; 225 at 16 plays 250) and the Frames row showing the set count where a
  dense page plays fewer; Slide and Fall at 5 frames against Depth's 6, Fall's overshoot, the band travelling 64 px
  while rows travel 32; Warp, Flip and Explode centred on the larger height; a notice arriving within about 2 s
  after a fast burst can still double-move Main.
- **No browser of his is approved yet;** he has not said he has used the pages, or looked at Feed and Tmux on 0.70.
- **The counts** (simulator; the last full battery, on 0.87's tree `59f806f2` — `main` `ea9a92b5` adds only the fuzz
  pin's cure, test code — 2026-12-08 16:58–19:33, measured on the PC; `private/build087/work-B087/`): the whole core
  suite 2,672 tests in 80 minutes, one red (below); desktop 100 / 0; the conformance step 300 / 0; the
  sequence fuzz 61 / 0 at the default and stage-5 timings and at the gate's size, 61 / 1 at the stage-4
  timing (below); the oracle walk twice (9 and 9); `--selfcheck` twice, ALL CHECKS PASS; `--local-check` and
  `--motion-check` ALL HOLD; the snapshot judge twice against 0.86 (`8edbfb1d`, whose own two renders agree at 0 px,
  99 PC and 98 phone scenes): the two runs agree, and 17 scenes a side differ outside the mask, each an intended change
  since 0.86 (D190 names them); `--games-check`, `--feed-check`, `--music-check` and `--epub-check` pass; the release
  APK and its wiring check exit 0; node 219 / 219; the five selftests (46, 34, 31, 40, 22 cases); the mutation list
  1,340 rows, all applying; the upgrade check on a fresh copy of his PC data, no check failed; lint 0; no `oom_kill`.
  **The two reds:** (a) `LocalSequenceFuzzTest.seededDW2a_aCloseOntoMainLeavesNoEntryOfTheWheel` at the stage-4
  timing only — the test's own defect (its seed is the default timing's, and no wheel rides the stage-4 timing),
  cured in the test (`8c6a13f5`) and landed with the class green at its three timings and the gate's size (61 / 0
  each); (b) `ShipRowsListTest.aWindowsListUnderMatrixPlaysOnTheModelAndIsInputsOnly_K4dG` once in the whole core run
  — alone, twenty times, 0 red on the battery's tree and 0 on `0c216605`. A reader found the cause in the test rig
  (`private/build087/FLK3.md`): the wait read the shell's quiescence right behind its own message to the shell's loop,
  so a notch the product ended in 575 ms was seen after seconds, and that once not within the wait's 30 s. Cured as
  a class in test code (stage FLK3B, on `main`: eleven such waits decide in one sample on the loop); the class alone,
  twenty times, 0 red, and ten more classes on the changed rigs twenty times each, 0 red. Neither cure changes a
  product file: the battery's result on 0.87's product tree stands. **In the tree:** 342 vector files; the mutation
  list 1,440 rows, all applying (since the battery: P5's nine, V1a's fifteen, P6's nineteen, P6d's four, P6c's one,
  V1b's sixteen, P6e's eleven, V1c's twenty, P7w and P7's four, P7c's one). The slow set, made from the whole run of P7c's
  landing: 187 of 2,786 tests, 61.5 of 76.6 minutes. At P7c's landing (12-12; the merge's gate, measured on the PC): the whole
  core suite 2,786 / 0, the desktop suite 119 / 0, the shell's set 201 / 0, the conformance step 300 / 0, the sequence fuzz
  61 / 0, the oracle walk twice (9 and 9), `--local-check` and `--motion-check` ALL HOLD, lint 0.

## Open from the documents' audit (2026-11-23)

Where the code does not do what a ruled design or the contract says; each document says so at the place.
- **His to decide** (put to him 11-23): `Slide frames` and `Slide fill` still sit in Global beside `Animations`
  (they drive the phone-drawn slides); `DESIGN.md` §6.2's rule on what a transition may cost reads as general while
  the engine's effects exist. **Answered the same day** ("All your recommendations above are good"; `REPLAN.md`
  §17.3 item 10): of the four Global rows with no reader (`DESIGN.md` §4.2), `Profiler`, `Diag overlay` and `Head
  tracking` are removed and `Battery alert` is hidden until the battery cell's pulse at 20 % or below (§4.1, never
  driven; the lead would build it when the status cells go to the firmware) exists — done by S1-5's Settings stage
  (0.85).
- **The lead's to place:** `Quiet hours` holds only the notices raised on the PC (Torrents, Feed, Tmux, the
  watcher, "home unreachable") — it closes as Music, Games, Reader and the shell's own notices move (S1-4, S1-5) ·
  Tmux and Torrents do not dim their keys and actions while the PC is out of reach (`CONTRACT.md` §12, `REPLAN.md`
  §14.3 #2), a press is sent and fails — with S1-5's cross-window pieces unless he wants it sooner · `CONTRACT.md`
  §3.1's vocabulary against what the cores send (`min`; `availability` loading · waiting · away; no window sends
  `stale{since}` or `attention`) — ruled at S1's close · the moved-book alias (`CONTRACT.md` §5, §14 (b)) was never
  built: a moved book gets a new id — placed or dropped at S1's close · the switcher's centre title is cut with the
  drawn mark where the design says marquee, its icon is 56 px where §4.3 says 64, the notice's source icon is not
  drawn — with DW-1 and K1's notice.
- **Small, for whoever next touches the code:** the comment in the service's init script that describes the old
  standby.

## Next

The order is `REPLAN.md` §18 (his ruling of 2026-11-29: the glasses interface to the state of his video, then the
remaining glasses windows, then the system entire; every run sized first and both meters read, §17.6).
**From here** (2026-12-08; `HANDOFF.md` §106): (a) the rows stage and (b) the documents stage are done (Where we
are). (c) The full battery on 0.87 is done (the counts); what is left of it is his word for staging C4's APK (the
`release` variant) and for the PC deploy, the one feature word no host build on hand runs (`0x3fdff`) and the lists
for the image after C4. (d) The flash sitting: his in-the-moment go, one lens at a time (`FORK.md` §7); the
reader's verdict on `ShipRowsListTest` is in (the rig's, cured: the counts). **Beside it:** the popover family's stages
since 0.87 are on `main` (which: Where we are), as are Music's Bars and Mirror bars (V1a, 12-09), Meter (V1b,
12-10) and Pulse (V1c, 12-11). Next: K5S, the cure of a known defect: Global `Pulse`'s own chain (stage 7, in the
build that waits for his word, not armed) can place two swells 263–291 ms apart where one stretch of beats hands over
to the next, on tracks at 165–178 beats a minute with uneven beat times (measured on the real chain on the simulator,
`private/build087/MUS-V1cH-built.md`) — a small stage of its own, before stage 7 is armed; P7d after it (the popover check's open
set, Where we are: its design pass first); P8 after the flash; Music's
own visualizers (`MUSIC.md` §14 C). **After the flash, by his ruling of 2026-12-02:** the
remaining animation families, Music's visualizers and Pulse → the scrolled bodies' stages S2–S5 (Reader and Tmux
scrolling: "essential, they must be smooth and responsive") → the consistency pass → his video →
the lyrics upgrade and the remaining windows.
0. **How the work is run, from his rulings of 2026-11-29** (`CLAUDE.md`, Gates and "Running builds"; `HANDOFF.md`
   §104.6) — the first items after the reset: **TE**, the tooling for the test rules (the gate's `fast` and `slow`
   steps from a measured list, the triage count, the flake list `private/flakes.md`, the lane's state file; brief:
   `private/build087/TE-brief.md`); **the readers' count is made** (2026-12-01, 24 review passes since 11-26: on the
   two-reader passes the second reader alone raised 33 of 51 accepted findings — it stays); **the sizing read for a controlled clock in
   the test rig** (his word: "possibly 4 if it doesn't take too much time or tokens or saves a significant amount of
   either" — put to him with its size and its saving, built only if it pays; its first step, the rig's clock read
   inside the lock, is on `main`).
1. **His sitting: done on 2026-11-30** (the probe's number and the `release` variant's figures: Where we are).
   The staged APK is the `release` variant from now on (his word of 11-30; the change rides with the next release).
   **No release for small changes** (his word of 11-30): what lands between releases is staged with the next
   larger one, which is C4's APK (0.87, on `main`).
2. **The list form the probe picks, on every window** (`private/c3-design/TX-spec.md` §1.3: text rows drawn by the
   glasses, band cells, or pictures kept). The one-form rebuild (`OF-spec.md`) is shelved and DM-W (`wip/085-dmw`)
   held until that number. **C4 is that one firmware build and one flash sitting** (`REPLAN.md` §18.2
   ruling 4; his go of 2026-11-30): text rows on every window (ladder stage 6) and Global `Pulse` (stage 7); the
   firmware clock and chrome are not in it. Its phone side is on `main` (Where we are; the steps: From here).
3. **Beside it:** the lint rule that refuses a new import between the kernel side and the glasses side (the first
   code item, §18.2 ruling 5); the rest of the popover family (`POPOVER.md`, K1-4; which stages are on `main`: Where we are) on
   the general notice-and-ask shape of `final_form.md` §2.5; Music's visualizers and line-timed lyrics (`MUSIC.md` §14 B and C; the bar with its timer
   and Scope are in 0.85; Bars, Mirror bars, Meter and Pulse are on `main`, our own are next).
4. **K2–K4** with his verdict stops, the consistency pass, then **his video**. **S1-4's** half B follows his sitting
   on half A (in 0.85, §97.5). Built and in 0.85, his look owed: S1-5, and the health view (R-b).
5. **After the video:** the remaining glasses windows (Lists with the helper, Messages, Notices, Info), each a
   headless core with its glasses presenter; then the system entire (S2, S3, the crew: `final_form.md` §14).
6. **Reddit in Feed** (§91.5, §100.9): stale since 11-17 11:45, and not his network — Reddit ended its public RSS
   feeds on 2026-11-13; measured 11-21 on both of the PC's network paths: HTTP 404. The service still asks every 15
   minutes and logs the refusal. His word on what replaces the source, then the change.

**What waits on him:** his word for staging 0.87 (the `release` APK) and the PC deploy; whether the popover stages
0.87 holds (Where we are) ride it ahead of `POPOVER.md` §8's last milestone (his verdict 7, `POPOVER.md`'s head);
whether a notice at the 100 % face keeps three body lines (two since P7c; 6 px less padding gives the third back; not built); his look at the first notches after a window opens, and the open points of `final_form.md` §15; still open from 0.85 — text or a row that differs between the
eyes and stays (the sign that a cache write was lost on one lens: LEFT reports nothing, `FIRMWARE.md` §5.7), Matrix and
Scramble judged from sequences, whether a row that scrambles or rains the same way each time reads as repetition, and
Scramble's noise on a row's earlier letters after its text changes (a song's title, a transfer's rate: they stay until
Main is staged again; the settled row is exact). Any change of the ladder's stage and any flash, per lens. Also his,
whenever he likes: S1-3's four calls in §89.5 (each reversible); a hardware watchdog for the PC (R-c); the fork's
records' move to `c1`; which alerts are urgent; deleting the phone's old `feed/` folder.

**His calls** (list kept here once): installing an APK; granting location "Allow all the time"; every
`tools/glassdrive.py` line; the wear-detection switch; a phone-side Silent Mode write; any flash; rotating the token;
the fork's push; the three firmware calls at their flashes (`FIRMWARE.md`, the note above §5). Also his: the lead's
calls at §84.2, §80's head and §79's head; the removal of the private claude.ai page (§79.8); the TV check (`REPLAN.md`
§15 C1); the helper's token; re-adding the appliances to the hub; §77.10 items 2–10, §76.10's open calls; the Feed
tapper.

**Open reads, by the old item numbers** (cited elsewhere). **1** the status cell (§69): his eye on legibility at 140 px;
the first real notice. **2** page staging's second read (§66.1): arm PRESENTED (`probe:flags=0x8005`, his word; in
force 0x4), open a book, read `stage`, `count`, `page staging:`, the notch WAIT by shape, the worker µs of a staged notch,
the atlas churn; his eye: a notch that lands whole, no stale rows, no lens disagreement. **3** T2 (§79.5 read part of
it): the ack curve on 2M over a painted workday; cacheMiss (exit `proof` at zero); battery %/h on 2M against 7.4–7.8
(0.64: 8.0); in-case reboots against §65 (none in 25.3 days); **the §62.7 retention check** (into the case a minute and
out: is the first frame whole?). **10** rest mode (§75.4; read §74 first): build 2 waits on build 1's reads and **the
timed rest hour** (his; `DAILY.md`); `DESIGN.md` §0's "wear / unwear not wanted" carries the rest-mode exception of his
09-21 ruling — his to confirm. **12** the estimator's edges (65 / 35 ms/KB) held for days of regime notes; his eye on a
Reader page. **13** a Silent Mode the phone was never told of (§73 addendum, `CLAIMS.md`): on this build it can go
unreported (I); open: (a) the first press after the case at home; (b) why the push was missing (§74 A2; a probe, his
word); (c) a second cue — not built (§79.7); 0.66's `cue` notes read field 14 in unasked blocks and every sid-0x0d frame
while silent. (d) The slow link outside is CLOSED (§75.1). Closed: 4, 5–7, 9 (→ C1's and W's riders), 11. **Without
him:** the seam race (`SeamSessionTest.kt:82`); the RTC getter; the TinyFrame role byte; a capture with the ring asleep.
Parked: temple bursts (§54.8).

## Measured on glass (grade M)

First ACK per gesture, the phone's journal. **The ack is the link's share of the wait** (§64.4) and precedes the panel
refresh (§48.1, verified): price a window against the report's `first wait ms` (a notch: 230 / 1,004 ms median / p90;
ack 75 / 523). `input->done ms` beside it adds the wait in the shell behind a full window.

| gesture | first flush | first ack | source |
|---|---|---:|---|
| window notch, 0.40 → 0.42 (2026-09-07 → 12, n=5,257) | 437 B / 1.2 KB / 3.7 KB (median / p75 / p90) | 105 / 204 / 522 ms | §48.1 |
| Main notch, 0.40 | 716 B / 1.9 KB | 117 / 247 ms | §42.0 |
| whole window gesture (burst) | — | 342 ms median, 3.0 s p90 | §48.1 |
| window notch, 0.40 → 0.44 bursts (to 2026-09-13, n=10,367) | 391 B / 3.2 KB (median / p90) | 89 / 494 ms | §49.1 |
| Main notch, 0.40 → 0.44 bursts (n=7,346) | 106 B / 228 B | 68 / 96 ms | §49.1 |
| WINDOW first wait, 0.64 (11-12, n=509) / 0.65 (n=219); seven ≥ 0.8 s on 0.65, none on 0.64 | — | wait 108 / 293 · 128 / 395 ms | §79.5 |
| the bounded atlas skip (2026-09-15): a Bluetooth-toggle rebuild kept 9 fonts and 16 icons (60 KB), gaps 63.1 / 63.0 s inside the 80 s window | 0 B re-uploaded (was ~60 KB, ~7 s of link) | — | §54.1 |
| the link (M0.3, 2026-09-14 captures): two full 247 B packets per served connection event on LEFT, every 60 ms in two of three sessions | — | 8.2 KB/s while the phone has more queued | §54.4, `research/perevent.py` |
| Phase 2's first hour on LE 2M (2026-09-16): partial refresh 2.8 ms median vs full 4.4 (n=162/28); break-even ≈40 rows, `hintMaxRows` 240 too high | 0.5–1.5 KB / 1.5–3 KB / 3–6 KB | 98 / 193 / 276 ms (n=65/9/76) | §65 |
| the link per KB by place (2026-11-10): 60–72 ms/KB at work against 32–38 at home, floor 55–58 ms (n=21 / 10) — I: place, pocket and music not separated | — | — | §73's last block, §75.1 |

**To price with** — the PHONE's path, isolated flushes, LE 1M (§33.1, §35.2): under 100 B acks in ~60 ms, each KB adds
~140 ms, the tail is pixel bytes (§48.1); phone CPU per flush 17 ms median / 66 p90 (§42.0). Median ack < 500 B 72–77
ms · 0.5–1.5 KB 203–275 · 1.5–3 KB 329–358 · 3–6 KB 543–667 · 6 KB + 1,036–1,140 (p90 221–231 · 411–815 · 495–851 ·
708–838 · 1,295–1,543). **On Phase 2 (LE 2M; the first hour, n=270; §65): < 500 B 71 · 0.5–1.5 KB 98 · 1.5–3 KB 193 ·
3–6 KB 276 ms median** — the per-KB term about halved, the floor unchanged. `overview.md` §5.2's `ms ≈ 60 + bytes/50`
is PC-direct only — price nothing with it.

## 🔴 Still unmeasured on glass (row numbers are cited elsewhere)

| # | what | why it matters |
|---|---|---|
| 1 | **Safe area** — draw a border, shrink until fully visible, store it | `DESIGN.md` §2.2b: 480 vs 288 is a *calibrated setting* |
| 2 | Ring **fast-spin coalescing + event-rate ceiling** — a report under 100 ring ticks after the last is dropped (§74); the tick's unit and the daily effect are not read | the focus model's limits; local input (C2) |
| 3 | **Comfortable disparity** — ramp 0/4/8/12/16 | stock FAR does NOT stack (§48.1, verified); the ramp: `FORK.md` T3/T4 |
| 4 | **The rect budget of 5** (graded I) | derived from `cfw_diag()`, never observed; failure is silent |
| 5 | **A two-arm BTSnoop capture spanning a drop, and one with the ring asleep** | one drop from the radio's side (§42.2); the 60 ms cadence |
| 7 | **msgId-255 behaviour under CFW** | it ends the link on stock |
| 8 | **Chrome legibility** at the real faces on glass | renders cannot answer it |
| 9 | **WEA/CMAS visibility to a normal Android app** | `DESIGN.md` §4.5's emergency promise rides on it |
| 10 | **Connected RSSI** on glass | the status bar's link cell |
| 15 | **Is the sid-0x01 prelude required** before CREATE? (U) — a CREATE is dropped while app 0xE0 is still registered (§74); what clears it is unread | three eaten CREATEs per cold start ≈ 6 s (§34.3) |
| 21 | **Temple long-press accident rate** (gloves) | §1.2's bare-long-press no-op guards it |
| 24 | **Does the firmware enter Silent Mode by itself** (wear detection, idle)? | the journal will say |
| 25 | **The arm rebuilds' cause** (§42.2) — REBOOTS (§65: five on 09-16, all in the case); none in 25.3 days to 11-13 (§79.5) | the case's top-up cycle (I, §70) |
| 26 | **The wake loop's cause** (§42.3) | the `keeper: start failed: …` notes name it |
| 28 | **True user-perceived latency** (ring press → visible change; the ack is a lower bound) | `FORK.md` M0.2 |
| — | **0.66's in-case start and wake, Android's position rate; `Go there` on glass; 0.68 on his devices: the desk browser approving itself, the Reader page following, Torrents' and Files' pages, notices across surfaces; 0.70: Feed's and Tmux's pages, the terminal in Chromium, typing over ssh** | §79.9, §80.10, §84, §89 |
| — | **Cheap probes nobody has run:** the CFW logger service (sid 0x0F — M0.5); the file-export service (sid 198/199) | `NOT_SUPPORT` is a safe answer |

## Standing rules (pointers)

The rules are `CLAUDE.md`'s. Not there: `handleMs` in the journal INCLUDES the assemble (§35.1); in a live walk never
scroll in Music's root, and the tmux pane's SECOND tap is the keys list (a third sends a key); the report's per-gesture
section judges every window (§42). **Not to be undone:** `IMPLEMENTATION.md` "Review hardening" (builds W's, S1-1's
and L1's lists included) and its cache's §73 list; `FORK.md` Phase 2's envelope (a)–(f); the phone's and the PC's own firmware
model is told the build's contract (§62.3 item 1); the atlas recovers from the lapse itself, never from a status string
(§64.2 item 3); op 5's success from op 5's OWN reply, never the sticky status register (§63.3 item 3); only statuses 2
and 3 answer a flag arming (§62.3 item 2); a mode-24 partial refresh only while the panel shows the whole previous frame
(§62.1); `make_vectors.py`'s `arm` takes the lease and arms DRAW2 BEFORE the keyframe (§63.4). §73's traps: a pin that
WAITS lets an unrelated cue do the mutated code's job — decide by frames; the desktop has no kerning; **a `--transport
sim` instance is NOT isolated** (the service's ports, the real qBittorrent, music database, tmux, files): beside the
live service only by §73's recipe. §79.8's: a wait on a side effect written under a lock does not order a value decided
after it. §80.9's: a judge's base carries the command behind its shelf hash; a clock-relative age is a declared live
cell. §89.6's: a judge's world is pinned whole — a scene that reaches a real provider reads the machine. **The repository is public:** nothing of his home (the hub's address, entity ids, rules, devices, positions) or
his shelf's titles in a tracked file; tests use made-up ids such as `sensor.fresh_tank`. **Upstream** (§58, §67–§68, §74): **D1 stands, the fork stays on 2.2.6.10**;
**never update the R1 ring past 2.2.x while the glasses are on 2.2.6.10; never move `reference/g2flash` (a pull breaks
`verify_cfw.py`).**

## Suspended work (each resumes at its step in `REPLAN.md`)

- **On-glass verdicts owed**, taken once at K's stops (§16.1: K2 Files, Torrents; K3 Music, Tmux, Feed; K4 Games):
  Torrents + the keyboard; Files; Games (`HOLDEM.md` §17.4); Music (the grants, `DAILY.md`); Tmux. **Feed polish**
  (§43.6, `FEED.md` §8.3) → K3; never re-open `FEED.md` §1's verdicts (verdict 15 amended by `CONTRACT.md` §14 (a) row
  1). `POPOVER.md`: built in part (which stages: Where we are), the rest in K1 on the general notice-and-ask shape (`REPLAN.md` §18.3 step 3). **Next windows,
  after the video** (§18.3 step 5): Lists (Reminders, its helper as the first station), Messages (Mail, SMS and chat
  as one window), Notices, Info — each a headless core with its glasses presenter, the other interfaces' presenters
  added when those interfaces exist; FF1 (§10.9) first if he says so.
- The Reader legacy-offsets dual-write · the icon-quality pass · **watch-items:**
  the left-lens seam residue after a handover, the ~20 s seam silent-loss window, the media endpoint logging nothing on
  success, `slappy` (tmux host) offline. **Open design:** where system-state detail lives (Info, `EXPLOSION.md` §9; the PC's figures on the TV,
  `BASTION.md` T-33); undesigned windows inherit Clear Sans; B612 never a default.

## System changes made for this project

- Fonts: `/etc/portage/package.accept_keywords/damage-fonts` (`~amd64`, eight packages), 56 `media-fonts/*`; locked
  faces Clear Sans, Fira Sans, Alegreya, JetBrains Mono (`design/fonts.json`; `lint.py` checks coverage against them).
  `net-p2p/qbittorrent-5.1.4` USE `webui` (`/etc/portage/package.use/60-qbittorrent`), OpenRC `qbittorrent`.
- `/etc/init.d/damage` (§44.1): after `postgresql-17` / `qdrant` / `qbittorrent`, `~/.local/bin` on PATH,
  `--enable-native-access=ALL-UNNAMED`; since §72 `-XX:+ExitOnOutOfMemoryError -Xmx2g` (respawned after 5 s, no limit),
  `retry="SIGTERM/30/SIGKILL/5"`; the original is `~/.damage/backup/init.d-damage.pre-72` (never in `/etc/init.d`).
- `/etc/local.d/tailscale-bypass.start` (§47): Tailscale's marked traffic (fwmark 0x80000) via the LAN gateway (table
  100, pref 5200), not the VPN; after a change `sudo rc-service tailscale restart`. `~/damage-cfw` (`FORK.md` §10 and its
  remotes; `origin` = upstream, fetch only, never pushed to) is from `reference/g2flash` at `a5d1c31`, branch `damage`
  (then one per build: `c1`, `c2`, `c3`); its `g2_2.2.6.10.bin` links to `fws/2.2.6.10/e287…bin`. `~/.local/bin/yt-dlp` updates itself (`-U`).

## How to resume

**`aphone` does not resolve on beardos: use the phone's Tailscale address (`tailscale status | grep aphone`). Every
`glassdrive.py` line drives or writes to his glasses through his phone: only when he asked or is there to watch. The
`curl` reads are read-only.** "Scanning forever" while the OS shows Connected: toggle the phone's Bluetooth. Gates:
`CLAUDE.md`; the ops crib, the watcher, the web listener and the drive lines: `DAILY.md`. Kept builds: `~/.damage/backup/`
(the jar and APK of each deploy since 0.62–0.63; the data files as they stood before 0.68's first start in `pre-068/`;
from the 0.70 sitting the 0.69 ones and `pre-070/`). **`private/RESUME.md` is the working handoff;** the briefs,
rulings and reports of every stage are in the gitignored `private/` folders (`build066` … `build085` — C2:
`build072/C2-decisions.md`, S1-4: `build078/`, K1: `build081/K1-spec.md`, S1-5: `build084/` —, `lean`, `c1-design`,
`c2-design`, `c3-design/C3-decisions.md`).

```
ps -C java -o pid,lstart,rss,args | grep damage.jar   # the service's JVM — never `pgrep -f 'java.*damage.jar'` (it matches your shell)
TOKEN=$(python3 -c "import json;print(json.load(open('/home/user/.damage/config.json'))['token'])")
curl -s "http://aphone:7403/journal?token=$TOKEN&tail=2000000" | python3 tools/journal_report.py -   # --since DATE, --glasslog; keep &tail=
python3 tools/journal_pull.py --live                  # the archives and the live file → ~/.damage/phone-journal/
grep -E ' (bastion|presence|reach|record|web|migrate): ' ~/.damage/damage.log | tail -40   # the watcher, presence, refusals, the record, the web listener, the migration
java -jar ~/.damage/damage.jar --devices              # approved browsers and waiting codes (asks the running service)
python3 firmware/fuzz_vectors.py OUT 40 25          # §64's fuzz; its header gives the C's and the simulator's steps
(cd ~/damage-cfw && python3 tools/mutate.py --list)   # the refusal guards and which gates prove them (the whole sweep ~12 min)
python3 research/perevent.py  ·  python3 research/flushdecomp.py   # packets per event (§54.4) · flush decompression (§68)
```
