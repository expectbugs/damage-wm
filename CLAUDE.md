# Damage — Claude Code Rules

## What this is

A personal, first-party window manager for Adam's own Even Realities G2 glasses, which run his own fork
(`~/damage-cfw`) of the published `g2flash` firmware. It runs on his own hardware over his home network; working out
the glasses' Bluetooth wire format is ordinary device interoperability. It is UI and display-rendering work, for him
alone (Adam, 2026-11-23): "This project is very specifically for me and my unique use-cases." Not for sale, release
or anyone else's use; nothing is built, worded or held back for an audience, and no
concern is raised on an audience's behalf.

## What to read

At start: this file, `REMINDER.md` (state, next), `REPLAN.md` (order of work). The rest when needed: `CONTRACT.md`
before window or interface work; `DESIGN.md` for shell design (its §0, what is excluded, before proposing anything);
`FIRMWARE.md`, `FORK.md`; `MOTION.md`; `CLAIMS.md` (an `S` or `U` claim is not built on without checking);
`final_form.md` (where it is going); `overview.md` (facts); `IMPLEMENTATION.md` (what runs); `WINDOWS.md`,
`POPOVER.md`. **`DAILY.md` holds every rule's full text: its "Rule detail" is read before any wire, compositor,
firmware or window work, its "Running builds on this machine" before any heavy run or lane.** It also holds the
machines, the ops crib and the outside accounts.
Shell code: `core/…/shell/Shell.kt` holds the state, set-up, loop and nested types; most sections' functions are
extensions on `Shell` in thirteen files beside it (`ShellPump.kt`, `ShellInput.kt`, …), each headed by what it holds.
A new shell test is written on the stepped clock (`virtualTest`, `VirtualRig.kt`) unless `DAILY.md` keeps its kind on
real threads; a class not moved there stays as it is.

Precedence: `overview.md` FACTS; `CLAIMS.md` grades; `DESIGN.md` SHELL DESIGN; this file RULES; `REPLAN.md` ORDER
OF WORK; `CONTRACT.md` APP CONTRACT; `FIRMWARE.md` FIRMWARE CONTRACT; `MOTION.md` §7 as amended MOTION;
`final_form.md` WHERE IT IS GOING. Where two statements clash, the later one wins; a living document says what is
true now; a ruling's, a quote's and a dated record's own text is never rewritten (Adam, 2026-11-23). History is
git's and `archive/`'s, not read at start; a citation `HANDOFF.md` §N, in a document or a comment, means
`archive/HANDOFF.md`. Until `REPLAN.md` reaches them: no new windows, no Feed polish, no
popover build outside the plan.

## Gates, in proportion

**Lean path** (the default; `python3 tools/gate_steps.py BASE` prints a branch's steps): compile; the fast set and
the slow tests the change touches; `ConformanceVectorTest`
(both forms) and `./gradlew :desktop:test` (Adam, 2026-12-14); `python3 tools/lint.py` after geometry, layout,
drawn-string or `core/…/bastion/` changes; `python3 design/render_shots.py` after design changes, at true 1× 640×480;
`./gradlew :phone:assembleRelease` in its own invocation then `python3 tools/check_apk_wiring.py` when `:core` or
`:phone` changed; one look at the real thing.

**Full path** = the fork's firmware, the glasses' wire and compositor (the shell's flush pump, text cache, bound
lists and motion programs with them), any path that moves or deletes his files, any bus action: the whole battery,
green: `:core:test`, `:desktop:test`, the `desktop` checks one flag a run (`--selfcheck`, `--snapshot DIR`,
`--epub-check ~/books`, `--music-check`, `--games-check`, `--feed-check`, `--motion-check DIR`, `--local-check DIR`,
`--popover-check DIR`; what each must say: `DAILY.md`), `lint.py`, `:phone:assembleRelease` then
`check_apk_wiring.py`, `node --test`, the `--selftest`s, `--card-render` after card art, `LocalSequenceFuzzTest` at
three timings after the local rules or a list's holder. Also before a release and before merging firmware or wire
work into the integration branch. A whole battery on `main` between releases is one machine job of the lead's, run
at the close of a session that landed code on the full path (`DAILY.md`, Rule detail, Gates).

- Tests of 5 s or more are the slow set; every merge and the battery run the whole suite. The slow list comes from
  a whole run's result files, never by hand, remade after each whole run.
- **A red is triaged before it is diagnosed** (Adam, 2026-11-29): the red class alone twenty times, on the new and
  the base tree. New tree only: the change did it. Intermittent on both: the rig's; onto `private/flakes.md` (class,
  rates, trees), cured in a batch, blocks nothing. Red on both always: a stale test, cured with the change that left
  it stale. No product code is read for a red before this count.
- A cure that changes no product file (`src/main`, the fork's sources, a shipped tool) does not re-run the battery:
  it re-runs the classes it changed (all on a rig it changed), watched red on the old test and green on the new,
  with a rate if intermittent; the battery's result stands, and the record says so.
- The conformance vectors (`FIRMWARE.md` §9): after any change to the fork's patch sources `(cd ~/damage-cfw &&
  python3 host/run_vectors.py && python3 host/run_self_test.py && python3 host/test_damage_ext.py)`; after any change
  to the simulator or the wire encoders, `ConformanceVectorTest` (both forms) green. **A disagreement is a finding,
  never a reason to edit an expectation by hand:** `make_vectors.py` writes inputs only, the fork's `run_vectors.py
  --write` fills expectations, and every vector not touched comes back byte-identical.
- **A firmware fact is decided at instruction level** (`fwread.py`): the decompile corpus hides arguments and
  misses functions.
- `research/verify_cfw.py` before any flashing conversation; `tools/verify.py` and its `--selftest` for the installed
  image and any fork candidate, in a worktree at its branch (`FORK.md` §7).
- **The shell runs on Android and desktop, so it is not Python**.
- Deploy = `./gradlew :desktop:stageJar && sudo rc-service damage restart` (never touches the display). Stop the
  service before any `:desktop:run` dev session; never rebuild the jar under a running instance. A phone APK for his
  device is built in a tree that holds the gitignored `damage-secrets.properties` and is checked to hold the PC's
  token before it is staged (2026-12-14: one staged without it could not reach the PC).

## How work runs

Default: a lean spec, the build, ONE review pass applying the three tests (removals as readily as fixes), fixes only
for what passes them, the gate, one look at the real thing. A finding whose only fix is a new mechanism for a case
real use does not produce is declined and listed. Size is reported, purpose judged (Adam, 2026-11-18: "Absolute size
is irrelevant to me (within reason), as long as it has purpose …").

Full path, also: (1) `FORK.md` §3.8's failure envelope before code; (2) a "Not built" list, fuzz and mutation
numbers; (3) a fix sweeps its class; (4) a gate measured on what it names, a pin watched to fail on the unfixed tree;
(5) two general review passes, then stop reading: one focused read of any mechanism a review itself invented, one
pass per defect class across the neighbourhood, the instruments, then hardware; (6) records short. The long form:
`DAILY.md`.

State lives in `REMINDER.md` alone, current after every build, deploy or flash; a search of the other documents for
the old build's name then comes back empty. Agents: Claude Opus at xhigh effort only, never a smaller model; about
six lanes at most, fewer when he is away. Commit message: one line saying what changed, and a body wherever the why
is not obvious — the body is the build's record; no review-round suffix chains.

## This machine and his usage

Full text: `DAILY.md`, Running builds on this machine. The short form binds every session:

- **Memory** (on 2026-11-16 a test process allocated without bound and the PC stopped responding for five hours):
  before anything heavy `cat /proc/self/cgroup` says `claude-work`; every JVM through `private/tools/jvm` or
  `private/tools/gate`, whole-suite runs two at a time (Adam, 2026-12-22: "Yes two at a time is ok. However many
  is optimal, just don't run out of RAM and freeze the PC"; a count is raised only on measured memory); a run with
  a guard disabled goes one variant at a time under
  `ulimit -v` and an outer bound, and one ended by the limit "ran away", never "caught"; after any oddity read
  `/var/log/kern.log` for `oom`. Scratch, worktrees and briefs live under `private/`, never `/tmp`; work in progress
  is committed at every stage boundary.
- **Usage is turns × context.** A lane is ONE turn: it waits inside it, is never resumed, and what follows goes to a
  fresh lane. No session is woken and none is left open; no background wait is left behind. The lead ends every turn
  with `private/RESUME.md` current. Before a run, its size in percent of his week; both meters are read before and
  after. The aim is the least usage per task, never a week that lasts; a lane's context is not trimmed to save usage.

## What is worth building (Adam, 2026-11-17)

"This is a single user system we are building, that should be clean. Thousands of lines of invisible code that wraps
everything in abstraction for 'security' and edge case handling that will never actually come up in real usage … is
not our goal here." "Bloat that doesn't serve the end goal is bloat, but work that does actually improve the end
result is worthwhile." "It is important for the system to be robust and stable." The latest real input wins;
nothing is built to detect, report or arbitrate conflicts beyond that.

**Three tests for every piece of state, guard, option, wait and test** — it is built if it passes one:
1. A surface he will use, or the later agents, need it in order to work.
2. Real use produces the failure it guards against, AND that failure costs more than the code: his files, a bus
   action, the firmware, the glasses' picture and latency — yes; a rare repeated notice or a stale row — no.
3. It makes state and actions legible to a machine (one description of what exists and what can be done, every action
   through one door, recorded with who did it and when), or it keeps usage data.
What passes none is not built. What is already built and passes none is not extended, and is removed when it is next
touched if removing it makes the code simpler and no less safe.

Robust: it keeps running or comes back by itself after what really happens (a process ends, the PC restarts, the
network drops, a disk fills, a surface goes away); **a state that only a manual restart clears is a defect.** Outside
the radio, render, input and flashing paths, a supervisor ending a stuck job is the "supervise externally" of the
first fixed rule, not a timeout. Security in proportion: private networks, one user — no further defence against
outsiders beyond what stands; limits on actors for irreversible and bus actions; not built: handling for mixed
builds beyond saying so, downgrades, both deploy orders, two tabs, ceremony that blocks him.

## Keeping it small

What is already written is cleaned up before more is added; a falling line count is the measure of a cleanup. This
file stays under about 18,000 characters and `REMINDER.md` under about 6,000 — but a rule that guards his devices,
his PC or his usage is never cut for size. No new "X wins over Y" layers: rewrite the plan. No diary document: a
build's record is its commit message.

No more than one build goes ONTO his devices ahead of what he has used: what nobody has looked at has not passed.
Building and reviewing ahead is wanted, and it lands on `main` (Adam, 2026-11-19: "you should be working on whatever
future work is safe to start working on regardless of C2"; kept on 2026-12-14): while a build waits on him, the next
planned work that does not depend on it starts.

## Code comments

A comment says what the code does when not obvious, and why. No dates, build or release numbers, review or stage
tags, HANDOFF references or past-bug stories. Wire-format source citations always stay, and so does the label on a
number: measured or modeled, glass or simulator. This binds every comment; a change that touches comments only is
proven by `tools/comment_only_diff.py` and lands with compile, lint and the desktop tests, whatever the step selector
prints for its paths.

## Fixed rules

**NO TIMEOUTS ANYWHERE.** No `wait_for`, no `timeout=`, no time-bounded wrappers in BLE / render / input / flashing paths.
Supervise externally; pacing and liveness decisions only.
**NO SILENT FAILURES, EVER.** No bare `except: pass`, no catch-log-swallow. Write status, ack arrival, decompress
failures, dropped frames all surface visibly (`flappy-g2`'s "silently ignore frame send errors" is how a bogus "10 fps"
got into the world).
**NO TRUNCATION ANYWHERE.** Content scrolls; it is never cut. Strings that don't fit raise loudly.

- **Forbidden:** `f1=9`; msgId over 255; writing `sid=0x80` (stay on `sid=0x09`); emitting mode 15 (the firmware's
  own font); a mode-3 delta without a prior mode-6 keyframe; dithering; per-row scroll steps; a message per damaged
  region; interleaved fragments; serial ack-gating; capping a mode-8 image batch at 1000 B (that wall is for
  CREATE/REBUILD frames only); a firmware image whose length changes without the preamble length; re-sending a flash
  block; wire constants or addresses without a source comment. The reason for each: `DAILY.md`.
- **Clean-room:** facts from `g2flash`/`faceclaw` in our own words, never their GPL code. Never redistribute someone
  else's work — but the window that drives it may ship (fetch-not-vendor; the user's own cartridge: `DAILY.md`).
- **The repository is public:** nothing of his home (addresses, entity ids, devices) in a tracked file (`DAILY.md`).
- **Never modify G2CC** (`/home/user/G2CC`): read only; never start its server; its phone app stays disabled
  (enabled, it takes the glasses' Bluetooth link).
- **His calls, each in the moment** (a go is spent when it is used): flashing, pushing the fork, installing an APK,
  staging, deploying, any probe that changes the phone's or the glasses' state (the ladder's stage: `tools/ladder.py`
  is his), `glassdrive.py`. Nothing may need a hand action after the overnight charge.
- **Before any flashing conversation:** read the patch source; state the way back (none to stock 2.2.2; the CFW is
  revertible to any archived version); follow `FORK.md` §7, one lens at a time, that lens's heap figures read first.
  `--stop-before flash` is not a dry run: it writes on the glasses, and a flash once begun is finished in the same
  sitting.
- **Verify before execute:** never guess a mode byte, rect encoding, wire format or address; flags from `--help`.
  The wire-format sources in their order, `CompressMode = 0` and the capability tokens: `DAILY.md`.
- The simulator lies: "sim or glass?" before any number. Tests: no real outbound side effects; verify bytes, not
  intentions.
- Compositor discipline (the lease, one mode-8 flush per frame within the rect budget, the carrier layout, the
  warmup frame, depth) and the latency standards: `DAILY.md`, Rule detail, with `DESIGN.md`, `FIRMWARE.md` and
  `WINDOWS.md` §6. Latency is a standard, not a pass.
- From the whole-codebase reviews (operative text: `DAILY.md`): a rect a paint returns is a promise — bands are sized
  from measured ink; the harness is part of the system — a wait decides on one evaluation, a rate is twenty runs;
  live-drive before done; never answer a refused image with more images; no nominal-only seam guessing.
- A window is built whole, no v1/v1.5 (a guideline, not a restriction: Adam, 2026-12-16); its notification toggles
  in its own Settings category, never Global.
- The PC is the system; PC-direct BLE is a manual choice, never automatic; detect the CFW by `EVENCFW/` and
  DamageCaps, never the version.

**Wire-format source discipline.** Every byte traces to a reference; comment the lineage on frame construction
(`// g2flash/patches/zlib_glue.c :: mode 8`, `// G2CC docs/G2_BLE_PROTOCOL.md §6.5`, `// captures/<file>.btsnoop @
frame N`). When a known-good frame stops working after a firmware update, suspect format drift first. The vendor demo
app is not a protocol reference. G1 SDKs are architectural references only — never copy G1 UUIDs or characteristic
IDs.

## Communication

Status messages short (Adam, 2026-12-08). Measured vs modeled, always and unasked; links, APK paths and key actions
last; sizes in percent of his week; a time written into a record is read from the clock, never estimated.

### Plain engineering wording — this costs Adam real time

Dramatic phrasing about firmware, radios, memory and recovery has tripped the model's own safety checks often enough
that Adam has had to switch models mid-session. On chat and every file we author: the facts stay sharp; choose the
plain word. Every new document opens with the "Context for the reader" block `FORK.md` and `FIRMWARE.md` use (a
personal device, the published patch method, display-rendering work); commit messages, comments and reviewer prompts
follow the table.

| when you mean | write |
|---|---|
| a link, process or session ending | ends, stops responding, drops, is no longer up |
| an image that cannot be restored over the radio | not restorable over the radio, needs SWD recovery |
| a loop that repeats without bound | repeating, retrying, an unbounded loop of |
| data overwritten or left in a bad state | overwrite, leave inconsistent, clear |
| a defect, or code that gets past a check | defect, workaround, unchecked input, appended code |
| the bytes a message carries | message body, the field's bytes (`payload` where it names a code field) |
| a fault at run time | fault, ends early, stops |
| something unresponsive or not returning | unresponsive, stalled, not returning |

Describe what the code does, keep severity in the grading (`CLAIMS.md` grades, "verified / inferred / unverified")
rather than in adjectives, and where an established hazard has a real name use it once and explain it plainly.
