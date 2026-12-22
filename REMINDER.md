# Where we are, and what to do next

The entry point for a fresh session. History: git and `archive/`; where it is going: `final_form.md`; the order of
work: `REPLAN.md`.

## On the glasses

- The fork's `anim2` build (pin `d2424e9e…18d4`, features `0x13fdff`: C4's text rows and Pulse, bits 14–17 and 20)
  on both lenses since 2026-12-20; ladder stage 7 stored since that evening (his word). The sitting: `FORK.md` §7.
- **The stored stage is 2 since 2026-12-21, 15:04** (his phone's journal; 7 was stored until then). Both lenses were
  out of the phone's reach twice that afternoon (Adam: he had stepped away with his phone, the glasses in the case);
  LEFT's link timed out first each time and the phone's keeper took each end for a restart: the first held stage 7
  back to 3 for the day, the second lowered the stored stage to 2. Only `python3 tools/ladder.py 7`, on his word,
  stores 7 again. The keeper's rule is cured on `main` (an absence of 60 s or more holds nothing back); the phone
  has it from the next release.
- The rollback image is C3's `58741c4a…`, kept in `fws/`.
- Another stage without a session: `python3 tools/ladder.py N` (`DAILY.md`; from stage 0 it rests 105 s, Next 3).

## On the PC and the phone

- 0.88 on both since 2026-12-20 (his word): the PC from tree `79c89b01` (21:57), his phone its `release` variant
  (read from his phone's journal at 22:20; the APK checked to hold the PC's token).
- New on his devices with it: popover P5–P8b and K5S, Music's visualizers played by the glasses, Melt, Wobble, Fire,
  Squeeze-pop, Shatter on the fall, `Trails`, the scrolled documents on text rows (S2–S4b), KPR-1, the small cures.
- Backups in `~/.damage/backup/`: 0.87's jar (`damage-0.87-predeploy088.jar`) and APK (`damage-wm-0.87.apk`), the
  record files in `pre-0.88/`. The way back: `DAILY.md`.

## Ahead of his devices

- TILES (verb 9, bit 18: specks) in the offline model, the DSL and the encoders, and three transitions on it in the
  shell, Swarm, Dust and Hologram: offered and played where the session reports bit 18. The image on his glasses does
  not report it, and 0.88 does not hold them. TILES' 30 vectors and the transitions' 13 are filled by the fork's bit-18
  host build (`anim3`, `544cfaf`, local, twice reviewed); the model equals the C on each (simulator and host harness,
  measured).
- LINES (verb 10, bit 19: the lines behind Vector 3D, Lightning and Arc) with TILES' streak, overlay and bolt column, in
  the offline model, the DSL and the encoders, twice reviewed. Its 23 vectors are filled by the fork's host build
  with both bits (`anim3x`, `2fa8f60`, local, twice reviewed). No effect uses it yet.
- ROWS' `scale` (bit 25): modeled, its 5 vectors filled by the fork; no program the phone sends names it.
- BEATS (bit 26): encoder, model, the transport's gates, 5 filled vectors; nothing the phone sends is one yet.
- Vectors: 490 files; of the 426 before LINES' 23, 391 run on the installed build's host harness and none differs (29
  need bit 18, six keep older lists by design, `FIRMWARE.md` §12.13).
- The fork's branches `damage`, `c1`–`c4`, `c4p` and `anim1` are on his fork repository; `anim2` (the installed
  image's), `anim3` and `anim3x` are local. The seven fuzz files where the simulator and the C
  disagreed (no case the shell sends) and the readings of Crush, Flip, Matrix, Scramble, the wheel and OM are closed:
  only an instrument or the glass reopens them.

## Waiting on Adam

- His look goes on (2026-12-20: "Other than the specific issues mentioned, the rest looks pretty good!"): the new
  transitions, Shatter, `Trails`, the scrolled documents, the first notches after a window opens.
- `final_form.md` §15's open points; his other calls and looks: `REPLAN.md`, Open, not ordered.

## Next

0. Machine jobs the cleanup left: the suite with two test processes, each desktop check's CPU against its wall
   time.
1. His findings of 2026-12-20 on glass, not yet diagnosed: (a) Global Pulse reads as a regular interval, not as
   the song, and it and Music's visualizers come after the beat; (b) after the Scroll effect is changed in
   Settings, a notch plays the new effect over the rows as the earlier effect staged them (Crush after Depth or
   Scramble; others too); (c) Crush slides and does not crush. His phone's journal of that evening is kept.
2. `REPLAN.md` step 5, built ahead: the other effects on TILES and LINES with his clips, §14's row effects. Then the rest
   of `REPLAN.md`.
3. `tools/ladder.py`: built. Raised from stage 0 to 5 or more it rests 105 s, so that the first session may have the
   256 KiB cache its bound lists need; where the phone's log does not tell the stage it says what that session lacks.
   Proven with its socket replaced; its first run on his phone is his.

## Counts

- The sitting of 2026-12-20 (glass, measured): six components verified on each lens, 0 block resends (LEFT 240 s,
  RIGHT 146 s; why LEFT ran slower is not known); `DamageCaps contract 2 features 0x13fdff`; at stage 7 flags 0xfc,
  the 256 KiB cache, Main on text rows (25,008 B, 16 records), telemetry 41 at 776 (the gate is 132), the general
  heap 60 KiB free, largest block 56. Pulse and the new effects: seen by him (Next 1), no figure measured.
- The battery of 2026-12-20 on tree `d86edfbc` (measured on the PC): green in every part, 109 min; core 2,990 / 0,
  desktop 126 / 0, conformance 302 / 0, all 127 scenes equal, the popover check's 11 lines the open set on file
  (`REPLAN.md`, Open, not ordered). 0.88's tree differs from it in this document alone.
- The mutation list's whole sweep (2026-12-12, measured on the PC): 1,440 rows, 1,394 caught, 46 open (39 with no
  pin, 5 not caught, 2 did not compile). The list holds 2,142 rows now; all apply.

## Pointers

- Measured on glass and still unmeasured (cited as `REMINDER.md` item N): `CLAIMS.md`, last section.
- Operations (deploys, the ladder, logs, the machines), the standing rules and traps, the resume crib: `DAILY.md`.
