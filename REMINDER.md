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
  word. His phone runs its `release` variant since 2026-12-14 (read from the PC's log); the one installed, staged at
  14:22, was checked to hold the PC's token.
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
  before its rows scroll (at 352: 3 + 6).
- K5S: Global `Pulse` (stage 7) shows whole swells only, never two starting less than a third of a second apart; at
  165–178 beats a minute with uneven beats about 1 swell in 13 is left out (rig, measured: 7.4 %).
- P7d: a cached rect's growth stops at a nearer plane's lens boxes; a card closed over its ask 3,246 / 4,077 / 4,177 /
  4,279 B at 288 / 352 / 416 / 480 (simulator, measured; bound 3,072).
- The code cleanup, done 2026-12-16 (its record: `archive/CLEANUP.md`; scenes unchanged, measured on the PC).
- The Tmux provider's cure: its loops start after every field is set (one that ran first could leave Tmux views still
  until a restart; read from the code).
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

- The C4 flash: his in-the-moment go, one lens at a time, and whether it waits for his look at the clips of the
  candidate's bits 14–16 and 20 (`REPLAN.md` step 1); any change of the ladder's stage.
- 2026-12-16: the phone stopped reconnecting after a lens reset loop in the case (a disconnect wait with no end; a
  force stop cleared it). The cure is proposed and waits for his go; the loop's cause is not known.
- His look at the first notches after a window opens, and `final_form.md` §15's open points.
- From 0.85: a row that differs between the eyes and stays (the sign that a cache write was lost on one lens: LEFT
  reports nothing, `FIRMWARE.md` §5.7); Matrix and Scramble judged from sequences; whether a row that scrambles or
  rains the same way each time reads as repetition; Scramble's noise after a row's text changes.
- His looks owed on built items: S1-5 and the health view (0.85); Feed's and Tmux's pages; no browser approved yet.
- His other calls and the reads owed on glass: `REPLAN.md`, Open, not ordered.

## Next

0. Machine jobs the cleanup left: the suite with two test processes, each desktop check's CPU against its wall
   time.
1. The C4 flash sitting (0.87 is on his devices).

Being built ahead since 2026-12-16: AK1b-2 part A, the Trails twin, S2a, P8a, P8b (packs only: Music's own
visualizers, AK2); what needs the glasses is judged after the flash. The rest: `REPLAN.md`, The order from here.

## Counts

- 0.87's battery (2026-12-08, measured on the PC) on tree `59f806f2`, the product code of the staged `665a873c`:
  core 2,672 tests in 80 min, desktop 100 / 0, node 219 / 219; against 0.86, 17 scenes a side differ, each intended
  (D190).
- The battery of 2026-12-15 on `main` (the first between releases; measured on the PC): green. Core 2,790 / 0 in
  306 classes, 58.7 min (the slow set: 132 tests), desktop 121 / 0, conformance 300 / 0, every check and selftest of
  the full path; the popover check's 11 lines are the open set on file (`REPLAN.md`, Open, not ordered). 342 vector
  files. After the cleanup (2026-12-16, one test process): core 2,798 / 0 in 307 classes, 37.2 min summed, 37 min of
  wall time.
- The battery of 2026-12-16 on K5S and P7d together (measured on the PC): green but for a recording of the
  switcher's stage-4 bytes that P7d left stale (re-made: the picture held, no frame larger) and the music check's
  random sample of his library (12 of 20 runs on both builds: the rig's). Core 2,815; 127 scenes equal to `main`'s;
  no first flush larger.
- The mutation list's whole sweep (2026-12-12, measured on the PC): 1,440 rows, 1,394 caught, 46 open (39 with no
  pin, 5 not caught, 2 did not compile), sorted with the flake list as one batch. The list holds 1,459 rows now; all
  apply.

## Pointers

- Measured on glass and still unmeasured (cited as `REMINDER.md` item N): `CLAIMS.md`, last section.
- Operations (deploys, the ladder, logs, the machines), the standing rules and traps, the resume crib: `DAILY.md`.
