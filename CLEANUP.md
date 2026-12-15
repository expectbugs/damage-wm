# Damage: the code cleanup plan

**Context for the reader.** Damage is Adam's own window manager for his own Even Realities G2 glasses, phone and PC:
display-rendering and interface work on a personal device, on firmware he installed with the published patch method.
This file is the plan for a cleanup of its Kotlin code and tests. It changes nothing the glasses show. Plain wording
throughout (`CLAUDE.md`). **It is removed when the cleanup ends**; `REPLAN.md`'s step 0 points here until then.

Written 2026-12-14 by the lead. It began as an outside review's plan, made from the public repository alone; every
claim in it was checked against `main` `3a67f734` and on the PC, and it is rewritten here where the check or the
project's own tooling said otherwise (the last section says what changed and why). Line numbers are that commit's;
a lane finds a place by its section marker or function name, never by a line number.

## What Adam ruled (2026-12-14)

- "Land P7n, then freeze": P7n's fix lands first; after it no feature work until the steps below are done. K5S and
  P7d wait with their packs.
- "Lean, plus vectors and desktop tests": the default gate (`CLAUDE.md`, Gates). The whole core suite still gates
  every merge.
- "Keep my 11-19 ruling": building ahead lands on `main`; one build at a time goes onto his devices.
- Not covered by any go here, as always: a flash, an install, a push of the fork, a stage, a deploy, a job scheduled
  on his PC.

## The baseline (measured on the PC, `main` `3a67f734`)

- Size: app code 127,814 lines, test code 123,689 lines in 331 files; `shell/Shell.kt` 11,634 lines,
  `transport/CfwTransportBase.kt` 5,031. Comment-only lines in main code: 31,294 (24 % of lines).
- The whole core run of 2026-12-12: 296 classes, 2,786 tests, 76.6 minutes summed, one test JVM. 187 tests of five
  seconds or more hold 61.5 minutes; the median test is 24 ms. 22 classes hold 62.6 minutes: `OracleWalkTest` 1,003 s,
  `MainLocalShellTest` 609, `MusicLaneShellTest` 257, `WindowListShellTest` 256, `GlyphSubsetShellTest` 242,
  `ConformanceVectorTest` 236.
- Where that time goes (the work group's CPU counter sampled beside one run, 2026-12-14): `MainLocalShellTest` 608 s
  of wall time for 102 s of CPU (0.17), `WindowListShellTest` 256 s for 65 s (0.25), `ConformanceVectorTest` 235 s for
  174 s (0.74). The shell's rigs mostly wait on the real clock; the vectors mostly compute. `OracleWalkTest` is not
  measured yet.
- Tests: 425 scopes on `Dispatchers.Default`; 60 files carry their own `settle`; the commonest waits are `delay(300)`
  (92), `delay(5)` (50), `delay(200)` (47), `delay(10)` (45). All 282 core test classes sit in one package.
- The mutation list (`research/mutations-c2.json`): 1,440 rows; 348 edit `Shell.kt`, 94 `CfwTransportBase.kt`. The
  whole sweep of 2026-12-12: 1,394 caught, 46 open.

## How it runs

- One branch a step (`cleanup/<step>`), landed through `private/tools/land`: the whole core suite at the merge.
- Each step names its own gate. Two instruments carry the proof wherever code moves or a test changes: **the
  mutation list** (a row caught before the step is caught after it) and **the scenes** (`desktop --snapshot`, both
  folders, compared with `tools/snapdiff.py`: zero differences).
- One review pass a step, by one reader, looking for a change of behaviour. No second round unless it finds one.
- Lanes are Opus at xhigh, one turn each (`CLAUDE.md`, This machine and his usage). A move of code is done by a
  script and proven by a checker; no model retypes a function.
- Each step's report: app lines, test lines, the test count, and the core suite's time where it ran. The measure is
  time and lines going down with the test count holding.
- Older unmerged branches are not carried across the splits; what is wanted from one later is applied again by hand.

## Step 0. Before the freeze

1. P7n's fix lands (a feature already built: a notice keeps three body lines; its gate is red on one ship act).
2. `tools/check_apk_wiring.py` learns `--for-staging`: the APK must hold a token, and it must equal the PC's (compared
   as a hash, never printed). Every staging script calls it. Without the flag the tool says "no token: not for his
   phone" and passes, so a gate build in a worktree stays green. (2026-12-14: an APK staged without the token could
   not reach the PC.)

## Step 1. The gate's selector, and the tests' names

**1a. No second gate tool.** The machine's gate exists: `private/tools/gate` (the build lock, the memory bound, one
summary a run), with `stagegate` and `land` on it. What is missing is only the choice of steps for a diff. Add
`tools/gate_steps.py BASE` (Python, standard library): it reads `git diff --name-only BASE...HEAD` and prints one
line of steps:
- documents only (`*.md`, `.claude/**`): nothing; `lint` if `DESIGN.md` changed;
- the full path — anything under `core/…/core/` `transport/`, `sim/`, `wire/`, `comp/`, `motion/`, `local/`; the
  shell's files that hold the flush pump, the text cache, the cache ledger and the bound lists; `firmware/`; the
  phone's and the desktop's transports; `windows/files/`, `windows/torrents/`; `bastion/`: the whole battery;
- everything else: `compile fast vec deskall lint`, plus the slow tests the lane names in `GATE.txt` as today, plus
  the APK build and its wiring check when `:core` or `:phone` changed.
`stagegate` takes its step line from it; a lane may add steps, never remove one. Its `--selftest` runs it over three
real commits (a documents one, a settings-row one, a transport one). **Not built:** choosing tests by package or by
import. Every core test is in one package, and P7n turned `ConformanceVectorTest` red by changing two files under
`shell/` — a selection by import would have skipped it.

**1b. A whole battery between releases.** `tools/battery.sh` runs the battery on `main` inside the capped group and
writes one result file; it does not start when under 8 GiB is available. The lead starts it as a machine job at the
close of a session that landed code. A schedule on his PC is his call and is not asked for here.

**1c. Thirteen test files are named after review rounds** (`Round6Test`, `Review20260903Test`, …). Each is renamed
for what it checks, or its tests move to the existing class for that feature. With it: the mutation list's `tests`
field (one row names `Round9Test`), the slow list, `DAILY.md`'s rule that names four of them. Gate: those tests
green, the count unchanged.

## Step 2. Virtual time for the shell's tests: a spike first, go or no-go

The measurement above supports it for the shell's rigs (modeled: the suite from 77 minutes to 20–25). The spike says
whether it holds, on the three hardest cases, before any wide change.

What is true in the code. `Shell` takes its `scope` and uses no dispatcher of its own, so its `delay` calls follow the
scope's dispatcher; it reads the system clock at 101 places. `CfwTransportBase` reads time through `nowMs()` (52
uses), which `SimTransport` and four test subclasses override. The first step of a controlled clock (the rig's clock
read inside the lock) is on `main`; build on it. The shipped shell runs on `Dispatchers.Default` (desktop
`Main.kt:1146`, phone `ShellService.kt:90`), and that does not change.

The spike, one lane:
1. `kotlinx-coroutines-test` 1.9.0 as a test dependency of `core` and `desktop`. A `TimeSource` (`millis()`,
   `nanos()`) passed to `Shell`, default the system's; its 101 reads go through it. `wallClock` stays what it is.
2. Three classes move to `runTest` on the test scheduler: `MainLocalShellTest`, `WindowListShellTest`, and
   `MusicLaneShellTest` — the last on purpose, because its window core starts work on a real dispatcher.
3. **`advanceUntilIdle()` is not the wait.** It returns when no foreground task is left, so with the shell's periodic
   jobs it either returns at once or never. The rig's `settle` steps the clock (`advanceTimeBy` a few ms, then
   `runCurrent`) until `shell.isQuiescent()`, and fails with `quiescenceReport()` at a bound of virtual time.
4. `runTest`'s own 60-second bound is real time and is raised per rig; the gate's outer bound supervises the run.
5. What does not run on the scheduler is found here, not later: the window cores' real dispatchers (about 70 sites:
   Feed 17, Files 11, Music 9) need a dispatcher passed in, or their tests stay on real time; the simulator's thread
   for the duplicated control reply (`GlassFirmwareSim.kt:2144`, `:2200`); the shell's checks of the current thread.
   None of the six `Thread.sleep` calls in main code becomes a `delay`: each runs on a thread of its own by design
   (`LoopWatch` watches the loop from outside it).
6. `OracleWalkTest` is measured with `private/build087/probe-cpu.sh` (a machine job): at 1,003 s it is a fifth of the
   suite, and if it computes rather than waits it will not shrink.
7. The proof that a moved test still tests: every mutation row whose `tests` name a moved class is run before and
   after. Caught before, caught after.

**Go** if the three classes' time falls to near their CPU time, every such row is still caught, and the scenes are
byte-identical. Otherwise the spike's branch is dropped and the numbers go to Adam. `Shell`'s clock change is on the
flush path, so its landing takes the whole battery.

## Step 3. Cut the two large files (one quiet window; nothing else lands on them meanwhile)

**What it is.** Each file's functions move, by group, into new files in the same package as extension functions. The
state stays where it is. This cuts the FILE, not the class: of `Shell`'s 673 private members, 639 are used by at least
one group that moves, so nearly all of them become `internal`. That is the price, and it is said here so nobody reads
the result as a new design. Classes that own their state are not in this plan (see Declined).

**What Kotlin 2.0.21 does and does not allow** (compiled as a probe, JDK 17). An extension in another file cannot:
name a companion constant unqualified (76 uses: `Shell.NAME`), test `::x.isInitialized` (1), assign a `private set`
property (16: `internal set`), use `this@Shell` (1), or be called from another package without an import. So:
- **The 72 non-private functions in the moved ranges stay members.** They are called as `shell.name()` from 102 files
  outside the package (94 of them tests). A short one stays whole; a long one keeps a one-line member that calls its
  moved body. No caller changes, and no test file changes.
- `TransitionShellTest.kt:467` reads the field `settingsWindow` by reflection; state does not move, so it holds.
- `tools/lint.py:667` allows `("shell/Shell.kt", "app")` by name; the new files join that list.

**By script, with a checker.** `tools/move_functions.py` takes a table (function → file), cuts each function by its
braces and applies only the rewrites above. `tools/move_only_diff.py` then proves the move: every function body of
the old file is found once in the new files, token for token with comments and blank space set aside, but for those
rewrites; its `--selftest` shows a one-token change failing. Both tools are removed with this file.

**The groups** follow the files' own section markers and are named by job, never by a build tag.
`Shell.kt`: `ShellInput.kt` (input, exclusive, menu, keyboard, modes, switcher) · `ShellPower.kt` (the queue while
down, the low-battery latch, power notes, the shell asleep) · `ShellNotices.kt` · `ShellMotion.kt` (Music's held
lanes, Global Pulse, local input) · `ShellTransportLink.kt` · `AtlasGrow.kt` (the cached text) · `CacheLedger.kt`
(page staging and the count's readers) · `ResidentLists.kt` (Main's bound list, the window list, the resident lists)
· `WheelBlock.kt` · `ShellTypography.kt` (compose, typography, slides) · `FlushPump.kt` · `ShellTransitions.kt`.
`Shell.kt` keeps the state, the set-up, the loop, the nested types, the companion and the members above.
`CfwTransportBase.kt`: `TransportTelemetry.kt` · `TransportHoldBack.kt` · `TransportWear.kt` ·
`TransportWatchdog.kt` · `TransportLanes.kt` (the image lane, the control lane). The queues, the lease log, the wire
seam and the lifecycle stay in the base. A `protected` hook a moved function needs (`writeArm`, `nowMs`, …) gets one
`internal` function in the base that calls it; the subclasses in `desktop`, `phone` and the tests do not change.

**Gate, each file:** compile; `move_only_diff.py`; the mutation rows on the file re-pointed by script to where the
code went, `mutate_core.py --check` at 1,440; the scenes byte-identical; `ConformanceVectorTest`; then, as one
machine job, the sweep of that file's rows — every row caught before is caught after. The transport is wire code:
the whole battery. One reader each; the checker and the instruments carry the rest.

**The log-repeat flags** (52 fields that exist so a line is written once; 20 in `Shell.kt`, 9 in the transport) are
looked at here, as one small commit after each cut — it changes code, so the checker does not cover it and it takes
the lean gate. A flag goes only if every use is "not said yet: write the line, set it" AND the line is off the flush
path and at most once a process (`slowClockSaid`). A flag on a per-flush or per-cursor path stays (`heldSaid`):
without it the phone writes a line a flush. No rate limiter is added. The report lists removed and kept.

## Step 4. Move the tests to virtual time (only on step 2's go)

1. The same `TimeSource` reaches everything a shell rig builds (the compositor, the transports, the window cores'
   clocks: 245 reads in core main). One clock per rig: a rig with two clocks measures nonsense.
2. One shared rig, grown from the ones that exist (`LaneRig`, `LocalHarness`: read first), with `settle` and
   `advance`. The 60 files' own `settle` copies go.
3. The files move in batches by the rig they use (`AppLaneRig`, `FilesRig`, `LaneRig`, `LocalHarness`, `ReaderRig`,
   `RecordRig`, `StartRig`, `WebRig`, the fakes, the plain shell tests), one lane a batch. A test that turns red is a
   finding and is triaged; an expected value is never changed to make it pass. Each batch's proof is step 2's: the
   mutation rows naming its classes, before and after.
4. **A set stays on real threads on purpose**, because the shipped shell runs on a thread pool and a race shows only
   there: `LocalSequenceFuzzTest` at its three timings, the stress classes, anything with a socket or a real server.
   The spike's report names the set.
5. The desktop tools' rigs (`Snapshot.kt`, `SceneWorld.kt`, `PopoverCheck.kt`) are the same kind of rig. They move
   only if a measurement says their runs mostly wait; their gate is byte-identical output.
6. Then, measured: the suite's new time; `maxParallelForks = 2` tried inside the capped group and kept only if faster
   and under the cap.

## Step 5. Take the history out of the comments (last, and piloted)

Last, so the two large files are done once, in their new places (`Shell.kt` alone holds 3,755 comment lines).
- **Keep:** what the code does where that is not plain, why it is this way, the constraint it protects, every source
  citation on wire code, the label on a number (measured or modeled, glass or simulator) with its figure, and a
  pointer to a record where the reason is not restated beside it.
- **Remove:** dates, build and stage tags, review-round tags, who said what when, what an earlier version did, a
  restatement of the line below.
- `tools/comment_only_diff.py`: with comments and blank space set aside, old and new are the same tokens, or the
  commit fails (its `--selftest`: a code change fails, a comment change passes). Also in the gate: `mutate_core.py
  --check` (a row's text may span a comment) and `tools/lint.py` (its markers are comments).
- **A pilot first:** one window core and one of the shell's new files, read by one reader against the rubric and
  shown to Adam as a before and after. The other packages follow only after it; one lane a package.
- `.git-blame-ignore-revs` lists these commits and step 3's moves.

## Step 6. Close

`CLAUDE.md`: the gate names `tools/gate_steps.py`; one line says where the shell's code lives. `REMINDER.md`: the new
counts and the suite's time. `DAILY.md`: the notes that name moved files or renamed tests. This file and the two move
tools are removed. Then features: K5S, P7d, the flash sitting's work.

## Adam's calls

- After step 4: whether the fast/slow split and the count of twenty for a red class still earn their place for tests
  that run on virtual time (his rulings of 2026-11-29; a test on a controlled clock gives the same result every run).
- A borderline result of the spike.
- A schedule for the battery on his PC, if he wants one.

## Sizes (modeled, coarse; about $20 of lane work is 1 % of his week)

Step 1 about 1 %; the spike 1–2 %; the two cuts 3–4 %; the tests' move 12–15 %; the comments 8–10 %. In all about a
third of a week, most of it steps 4 and 5; roughly two weeks without feature work. What he gets: a merge's gate
shorter by about 50 minutes (modeled), files a lane can read whole, and comments that say why.

## Declined, and what changed from the outside plan

- **A new `tools/gate.py` and test selection by package or import:** the gate tool exists; the selection is unsafe
  here (1a).
- **Removing the log-repeat flags as a step of its own, all of them:** folded into step 3, hot paths excluded.
- **`advanceUntilIdle()`; turning `Thread.sleep` into `delay`; `nowMs` replaced as part of the split:** see step 2.
- **The comments before the cuts:** after them.
- **Extension functions for every moved function:** the non-private ones stay members, so no caller changes.
- **"A deliberate break per file" as the proof:** the mutation list is the stronger instrument and is already built.
- **Classes that own their state (`AtlasGrow`, `CacheLedger`):** they share most of what they touch (the cached text
  uses 61 of the shell's properties and only 19 are its own; the ledger 58 and 17; the wheel block 84 and 18). That is
  a design job with its own spec, for after the glasses work, if it is wanted at all.
- **A backup of `private/` off the PC:** he declined it on 2026-12-14. **Staging 0.87:** done that day.
