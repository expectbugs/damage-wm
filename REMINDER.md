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

- The version is 0.88 (versionCode 88): not built for him, not staged.
- Popover P5–P7c (the Claude path, `Popover width`, `desktop --popover-check`), P7n (three body lines: his "3 is
  good"), P7d, P8a, P8b (an ask's rows bound at stage 6: a notch 164 / 210 → 78 / 76 B a lens; simulator,
  measured). K5S (Global `Pulse` in whole swells).
- Music's visualizers played by the glasses: Bars, Mirror bars, Meter, Pulse, Depth spectrum, Rain in tempo, Speaker
  ring.
- AK1b-2: Melt, Wobble, Fire, Squeeze-pop (bits 14–16); `Trails` (off; bit 20), on a scrolled document's pan too
  (TRD). AK2a, AK2b: the fall (bit 17) and Shatter on it, offered only with bits 14 and 17 (no glasses report 17).
- At stage 6: S2, a window's scrolled document on text rows (Files' text at 352, a notch 3,331 → 130 B: simulator,
  measured); S3, its figures, the coarse picture first; S4a, Tmux's history; S4b, its live pane bound while quiet.
- Vectors: 426 files: the 396 of 2026-12-19 (356 lists name `0x13fdff`) and TILES' 30 (29 on `0x17fdff` alone, one
  refusal file on the words without bit 18).
- KPR-1: the phone's radio waits end on the lens's link-down report too (the stop of 2026-12-16, cause not known).
  With the next APK; until then a force stop clears such a stop.
- Small cures: the music check, a held alert's release, the Tmux provider's start order; `tools/ladder.py` takes `0`.
  The code cleanup (`archive/CLEANUP.md`).
- TILES (verb 9, bit 18: the specks behind Swarm, Dust and Hologram) in the offline model, the DSL and the encoders;
  nothing the phone sends names it. Its 30 vectors are filled by the fork's bit-18 host build (`anim3`, `544cfaf`,
  local, twice reviewed), and the model equals the C on each (simulator and host harness, measured). LINES (bit 19)
  is built on the fork alone (`anim3x`, local; each of its two reviews holds one finding to fix before a flash).
- Two firmware images stand ready, the choice his at the sitting. Neither is in `fws/`; nothing is prepared for
  flashing; none of it is measured on the glasses (below: the PC's host harness, measured):
  - the candidate, the fork's `anim1`: image `7c856db8…01b5` (4,448,875 B, features `0x11fdff`), the same bytes at
    every build (last 12-19); `tools/verify.py` 46 of 46, its `--selftest` 120 of 120; 382 of the 426 vector files
    run at it, none differing (of the others, 29 need bit 18, ten bit 17 and five keep older
    lists by design, `FIRMWARE.md` §12.13). Pushed head `4ddb8eb5`; the local head `168c138` adds host-harness
    commits only;
  - the candidate plus the fall (bit 17, for Shatter), the fork's `anim2` (`d27c1a8`, local): image `d2424e9e…18d4`
    (4,453,279 B, `0x13fdff`), five builds to the same bytes; verify 46 of 46, selftest 120 of 120; every range that
    differs from the candidate's image read and explained; 391 of the 426 vector files run
    at it, none differing; of the 840 kept fuzz files one differs, by bit 17 alone;
  - `c4` (`0bfb369f`, `0x3dff`) beside them; the fork's branches `damage`, `c1`–`c4`, `c4p` and `anim1` are on his
    fork repository (2026-12-14, his word). The seven fuzz files where the simulator and the C disagreed (no case the
    shell sends) and the readings of Crush, Flip, Matrix, Scramble, the wheel and OM are closed: only an instrument
    or the glass reopens them.

## Waiting on Adam

- The C4 flash sitting (`REPLAN.md` step 1; he has watched the clips): his in-the-moment go and his choice of
  image, one lens at a time; any change of the ladder's stage; staging and installing 0.88 after his use of the image.
- His look at the first notches after a window opens; `final_form.md` §15's open points; his other calls and looks:
  `REPLAN.md`, Open, not ordered.

## Next

0. Machine jobs the cleanup left: the suite with two test processes, each desktop check's CPU against its wall
   time.
1. The C4 flash sitting; what is built ahead and needs the glasses (stage 6, the new transitions, Trails, the
   visualizers) is judged after it, stage 6 armed on his word; the release from `main` follows his use of the image.
   Nothing of `REPLAN.md` step 6 is left to build ahead; step 5's families are built ahead of the flash (TILES here,
   LINES and the effects next). The rest: `REPLAN.md`.

## Counts

- 0.87's battery (2026-12-08, measured on the PC) on tree `59f806f2`: core 2,672 tests in 80 min, desktop 100 / 0,
  node 219 / 219.
- The battery of 2026-12-20 on the integration head `d86edfbc` (measured on the PC) against `main` at `b96d5507`:
  green in every part, 109 min. Core 2,990 / 0, desktop 126 / 0, conformance 302 / 0, every check and selftest of
  the full path; all 127 scenes equal to the base's outside what two renders of the base differ in; the popover
  check's 11 lines are the open set on file (`REPLAN.md`, Open, not ordered).
- The mutation list's whole sweep (2026-12-12, measured on the PC): 1,440 rows, 1,394 caught, 46 open (39 with no
  pin, 5 not caught, 2 did not compile). The list holds 1,757 rows now; all apply.

## Pointers

- Measured on glass and still unmeasured (cited as `REMINDER.md` item N): `CLAIMS.md`, last section.
- Operations (deploys, the ladder, logs, the machines), the standing rules and traps, the resume crib: `DAILY.md`.
