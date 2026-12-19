# Where we are, and what to do next

The entry point for a fresh session. History: git and `archive/`; where it is going: `final_form.md`; the order of
work: `REPLAN.md`.

## On the glasses

- The fork's C3 build (pin `58741c4a…`) on both lenses since 2026-11-20, at ladder stage 5 (the transitions,
  armed 2026-11-21 on his word).
- The rollback image is C2's `b3f04453…`, kept in `fws/`.
- Back from stage 5 without a session: `python3 tools/ladder.py 4` (`DAILY.md`).

## On the PC and the phone

- 0.87 (C4's phone side) on both since 2026-12-14: the PC from tree `665a873c` (13:22, deployed on his word), his
  phone its `release` variant (read from the PC's log; the APK staged at 14:22, checked to hold the PC's token).
- In 0.87: every list on text rows (stage 6) and Global Pulse (stage 7), built and not armed; Music L2, animation
  family A1, the lyric Wipe, popover P1–P4b, AK1.
- Backups in `~/.damage/backup/`: 0.86's jar (`damage-0.86-8edbfb1d.jar`) and APK (`damage-wm-0.86.apk`), the record
  files in `pre-0.87/`, the first 0.87 APK (`damage-wm-0.87-no-token.apk`). The way back: `DAILY.md`.

## On `main`, not on his devices

- Popover P5–P7c (the Claude path, `Popover width`, `desktop --popover-check`), P7n (three body lines in a notice
  and an ask: his "3 is good"), P7d, P8a, P8b (an ask's rows bound at stage 6: a notch 164 / 210 → 78 / 76 B a lens;
  simulator, measured). K5S (Global `Pulse` in whole swells).
- Music's visualizers played by the glasses: Bars, Mirror bars, Meter, Pulse, and MUS V2's Depth spectrum, Rain in
  tempo and Speaker ring.
- AK1b-2: Melt, Wobble, Fire, Squeeze-pop, offered with their bits (14–16); the `Trails` row (off), bit 20's decay
  behind version-2 pans, and TRD on a scrolled document's pan. AK2a, AK2b: the fall (bit 17) in the model, and
  Shatter on it, offered only with bits 14 and 17 (no glasses report 17).
- At stage 6: S2, a window's scrolled document on text rows (Files' text at 352, a notch 3,331 → 130 B: simulator,
  measured); S3, its figures staged, the coarse picture first; S4a, Tmux's history once the PC's lines have joined.
- KPR-1: the phone's radio waits end on the lens's link-down report too (the stop of 2026-12-16 after a lens reset
  loop, cause not known). With the next APK; until then a force stop clears such a stop.
- Small cures: the music check counts the whole library; a held alert's release after quiet hours said and journaled
  once as its release; the Tmux provider's start order. The code cleanup (`archive/CLEANUP.md`).
- Two firmware images stand ready, the choice his at the sitting. Neither is in `fws/`; nothing is prepared for
  flashing; none of it is measured on the glasses (below: the PC's host harness, measured):
  - the candidate, the fork's `anim1`: image `7c856db8…01b5` (4,448,875 B, features `0x11fdff`), the same bytes at
    every build (last 12-19); `tools/verify.py` 46 of 46, its `--selftest` 120 of 120; 376 of the 381 vector files
    run at it, none differing (342 name `0x11fdff`, the 34 of contracts 1 and 2 carry no list; five keep older
    lists by design, `FIRMWARE.md` §12.13). Pushed head `4ddb8eb5`; the local head `168c138` adds host-harness
    commits only;
  - the candidate plus the fall (bit 17, for Shatter), the fork's `anim2` (`d27c1a8`, local): image `d2424e9e…18d4`
    (4,453,279 B, `0x13fdff`), five builds to the same bytes; verify 46 of 46, selftest 120 of 120; every range that
    differs from the candidate's image read and explained; with the next batch's lists 386 of 392 vector files run
    at it, none differing; of the 840 kept fuzz files one differs, by bit 17 alone;
  - `c4` (`0bfb369f`, `0x3dff`) beside them; the fork's branches `damage`, `c1`–`c4`, `c4p` and `anim1` are on his
    fork repository (2026-12-14, his word). The seven fuzz files where the simulator and the C disagreed (no case the
    shell sends) and the readings of Crush, Flip, Matrix, Scramble, the wheel and OM are closed: only an instrument
    or the glass reopens them.

## Waiting on Adam

- The C4 flash sitting (`REPLAN.md` step 1; he has watched the clips): his in-the-moment go and his choice of
  image, one lens at a time; any change of the ladder's stage.
- His look at the first notches after a window opens; `final_form.md` §15's open points; his other calls and looks:
  `REPLAN.md`, Open, not ordered.

## Next

0. Machine jobs the cleanup left: the suite with two test processes, each desktop check's CPU against its wall
   time.
1. The C4 flash sitting; what is built ahead and needs the glasses (stage 6, the new transitions, Trails, the
   visualizers) is judged after it, stage 6 armed on his word; the release from `main` follows his use of the image.
   Landing with the next batch: Shatter's vectors as the fork filled them, the lists naming `0x13fdff`. Being built
   ahead: S4b (Tmux's live pane bound while quiet), small cures. To build: S5. The rest: `REPLAN.md`.

## Counts

- 0.87's battery (2026-12-08, measured on the PC) on tree `59f806f2`, the product code of the staged `665a873c`:
  core 2,672 tests in 80 min, desktop 100 / 0, node 219 / 219; against 0.86, 17 scenes a side differ, each intended
  (D190).
- The battery of 2026-12-19 on the batch of 12-18/19 (TRD to MUS V2 above; measured on the PC), tree `b82903fe`
  against `main` at `fec6cf0d`: green in every part, 108 min. Core 2,952 / 0, desktop 126 / 0, conformance 301 / 0,
  every check and selftest of the full path; all 127 scenes equal to the base's outside what two renders of the base
  differ in; the popover check's 11 lines are the open set on file (`REPLAN.md`, Open, not ordered). 381 vector files.
- The mutation list's whole sweep (2026-12-12, measured on the PC): 1,440 rows, 1,394 caught, 46 open (39 with no
  pin, 5 not caught, 2 did not compile). The list holds 1,672 rows now; all apply.

## Pointers

- Measured on glass and still unmeasured (cited as `REMINDER.md` item N): `CLAIMS.md`, last section.
- Operations (deploys, the ladder, logs, the machines), the standing rules and traps, the resume crib: `DAILY.md`.
