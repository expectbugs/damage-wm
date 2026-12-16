# Where we are, and what to do next

The entry point for a fresh session. History is in git and `archive/` (the old record: `archive/HANDOFF.md`); where
it is going is `final_form.md`; the order of work is `REPLAN.md`.

## On the glasses

- The fork's C3 build (pin `58741c4a…`) on both lenses since 2026-11-20, at ladder stage 5 (the transitions,
  armed 2026-11-21 on his word).
- The rollback image is C2's `b3f04453…`, kept in `fws/`.
- Back from stage 5 without a session: `python3 tools/ladder.py 4` (`DAILY.md`).

## On the PC and the phone

- 0.87 (C4's phone side) on both. The PC since 2026-12-14 13:22, staged from tree `665a873c` and deployed on his
  word. His phone runs its `release` variant since 2026-12-14 (read from the PC's log: the APK was fetched and the
  PC's refusals ended); the one installed, staged at 14:22, was checked to hold the PC's token.
- In 0.87: every list on text rows (stage 6) and Global Pulse (stage 7), built and not armed; Music L2, animation
  family A1, the lyric Wipe, popover P1–P4b, AK1.
- Backups in `~/.damage/backup/`: 0.86's jar (`damage-0.86-8edbfb1d.jar`) and APK (`damage-wm-0.86.apk`), the record
  files in `pre-0.87/`, the first 0.87 APK (`damage-wm-0.87-no-token.apk`). The way back: `DAILY.md`.

## On `main`, not on his devices

- The popover stages P5–P7c (asks answered on the glasses, cards and asks from Claude Code through
  `tools/damage-show`, charts and pictures in a card, `Popover width`, `desktop --popover-check`) and Music's Bars,
  Mirror bars (V1a), Meter (V1b) and Pulse (V1c), played by the glasses.
- P7n (his ruling of 2026-12-12: "3 is good"): a notice shows three body lines again at Clear Sans 85/100 % and Fira
  Sans 115 % (the box still 104 px: `DESIGN.md`), and an ask there three body lines with one row line fewer in sight
  before its rows scroll (at 352: 3 + 6, was 2 + 7).
- The code cleanup, done 2026-12-16 (its record: `archive/CLEANUP.md`): the gate's selector, the staging check, the
  shell on one clock with 13 test classes on a stepped one, `Shell.kt` in fourteen files, the history out of the
  comments (proven comment-only). Scenes unchanged by steps 2–3 (measured on the PC); the later steps changed
  tests, comments, tools and documents.
- The Tmux provider's cure: its loops start after every field is set (a loop that ran first ended with a fault, and
  Tmux views stayed still until a restart; read from the code, no such line in the PC's log). A PC deploy brings it,
  on his word.
- The firmware candidate is the fork's `anim1` (`4ddb8eb5`, features `0x11fdff`), `c4` (`0bfb369f`, `0x3dff`)
  beside it. The fork's branches `damage`, `c1`–`c4`, `c4p` and `anim1` were pushed to his own fork repository on
  2026-12-14 on his word. Not in `fws/`; nothing is prepared for flashing. The evidence (measured on the PC):
  - its image (sha256 `7c856db8…01b5`, 4,448,875 B) builds to the same bytes (12-01, twice on 12-08);
    `tools/verify.py` 46 of 46, its `--selftest` 120 of 120; the fork's three host runners exit 0 over `main`'s vectors;
  - the last comparison: 337 of the 342 vector files run on `0x11fdff` (303 name it; the 34 of contracts 1 and 2 carry
    no list), five keep older lists by design (`FIRMWARE.md` §12.13); the simulator and the candidate's host build
    answered the 329 of 12-08 alike (VW); since then 8 lane files and 24 re-recorded ship acts, filled by the fork's
    runner;
  - the seven fuzz files the simulator and the C disagreed on: three causes, none a case the shell sends, nothing holds
    the flash. The reading of Crush, Flip, Matrix, Scramble, the wheel and OM is closed: only an instrument or the
    glass reopens it. None of it is measured on the glasses.

## Waiting on Adam

- The C4 flash: his in-the-moment go, one lens at a time; any change of the ladder's stage.
- His look at the first notches after a window opens, and `final_form.md` §15's open points.
- From 0.85: a row that differs between the eyes and stays (the sign that a cache write was lost on one lens: LEFT
  reports nothing, `FIRMWARE.md` §5.7); Matrix and Scramble judged from sequences; whether a row that scrambles or
  rains the same way each time reads as repetition; Scramble's noise after a row's text changes.
- His looks owed on built items: S1-5 and the health view (0.85); Feed's and Tmux's pages; no browser approved yet.
- His other calls and the reads owed on glass: `REPLAN.md`, Open, not ordered.

## Next

0. Machine jobs the cleanup left: the suite with two test processes, each desktop check's CPU against its wall
   time, the row proofs still running.
1. The C4 flash sitting (0.87 is on his devices).
2. K5S (Global Pulse can place two swells 263–291 ms apart; cured before stage 7 is armed) and P7d (a card closed
   over its ask, of the popover check's nine over-budget cases): building since 2026-12-16.

The rest: `REPLAN.md`, The order from here.

## Counts

- 0.87's battery (2026-12-08, measured on the PC) on tree `59f806f2`, the product code of the staged `665a873c`:
  core 2,672 tests in 80 min, desktop 100 / 0, node 219 / 219; against 0.86, 17 scenes a side differ, each intended
  (D190).
- The battery of 2026-12-15 on `main` (the first between releases; measured on the PC): green. Core 2,790 / 0 in
  306 classes, 58.7 min (the slow set: 132 tests), desktop 121 / 0, conformance 300 / 0, every check and selftest of
  the full path; the popover check's 11 lines are P7d's open set. 342 vector files. After the cleanup (2026-12-16,
  one test process): core 2,798 / 0 in 307 classes, 37.2 min summed, 37 min of wall time.
- The mutation list's whole sweep (2026-12-12, measured on the PC): 1,440 rows, 1,394 caught, 46 open (39 with no
  pin, 5 not caught, 2 did not compile), sorted with the flake list as one batch. The list holds 1,442 rows now; all
  apply.

## Pointers

- Measured on glass, and what is still unmeasured (rows cited elsewhere as `REMINDER.md` item N): `CLAIMS.md`, last
  section.
- Operations (deploys, the ladder, logs, the machines): `DAILY.md`.
- Standing technical rules (public repository, upstream pins, what is not to be undone, traps) and the resume crib:
  `DAILY.md`, Standing rules and traps.
