# Where we are, and what to do next

The entry point for a fresh session. History is in git and `archive/`; where it is going is `final_form.md`; the
order of work is `REPLAN.md`.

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

- The popover stages P5–P7c (the Claude path through `tools/damage-show`, `Popover width`,
  `desktop --popover-check`) and Music's Bars, Mirror bars, Meter and Pulse, played by the glasses.
- P7n (his "3 is good" of 2026-12-12): three body lines again in a notice at Clear Sans 85/100 % and Fira Sans
  115 %, and in an ask (at 352: 3 + 6). K5S (Global `Pulse` in whole swells) and P7d (a cached rect's growth stopped
  at a nearer plane's lens boxes): `REPLAN.md` steps 2–3.
- P8a, P8b: an ask's rows bound at stage 6 (a notch 164 / 210 → 78 / 76 B a lens; simulator, measured).
- AK1b-2: Melt, Wobble, Fire and Squeeze-pop as transitions, offered only with their bits (14–16). The Trails twin:
  the `Trails` row (off), bit 20's decay behind version-2 pans.
- AK2a: the fall (bit 17) in the model, the DSL, the encoders and the fuzz; nothing plays it, no fork build reports it.
- S2: a window's scrolled document on text rows at stage 6 (Reader and the other document sites; Files' text at 352,
  a notch 3,331 → 130 B: simulator, measured).
- The code cleanup (done 2026-12-16, `archive/CLEANUP.md`; scenes unchanged, measured) and the Tmux provider's
  start-order cure.
- The firmware candidate is the fork's `anim1` (`4ddb8eb5`, features `0x11fdff`), `c4` (`0bfb369f`, `0x3dff`)
  beside it; the fork's branches `damage`, `c1`–`c4`, `c4p` and `anim1` are on his fork repository (2026-12-14, his
  word). Not in `fws/`; nothing is prepared for flashing. The evidence (measured on the PC):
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
- His look at the first notches after a window opens; `final_form.md` §15's open points; the looks owed from 0.85 and
  on built items, his other calls and the reads owed on glass: `REPLAN.md`, Open, not ordered.

## Next

0. Machine jobs the cleanup left: the suite with two test processes, each desktop check's CPU against its wall
   time.
1. The C4 flash sitting; what is built ahead and needs the glasses (stage 6, the new transitions, Trails) is judged
   after it, stage 6 armed on his word. To build: AK2b (Shatter, after the fork's stage for bit 17), Trails on a
   document's pan, S3–S5; the new effects' clips are the lead's to shoot. The rest: `REPLAN.md`.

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
