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

## Step 0. Before the freeze: done

P7n landed on 2026-12-15 (`8d1afded`). The staging check came with step 1.

## Step 1. The gate's selector, and the tests' names: landed; the battery job has run

Landed 2026-12-15 (`2ca66871`; `main` `c659b1e3`).
- `tools/gate_steps.py BASE` prints one line of steps for `private/tools/gate` from what a branch changed (`--why`,
  `--lane`, `--list`, `--selftest`). It is full by default. Nine `Shell.kt` sections are lean (input, exclusive, menu,
  keyboard, modes, switcher, compose, slides, chrome); the full-path files are listed in it with a reason each; a
  changed test file adds its classes and a changed tool its selftest. No selection by package or import: every core
  test is in one package, and P7n turned `ConformanceVectorTest` red by changing two files under `shell/`.
- `tools/check_apk_wiring.py --for-staging`: the APK holds the PC's token (compared, never printed).
  `:phone:stageApk` runs it first and stops on anything but a match.
- The thirteen test files named after review rounds are classes named by feature; 2,905 tests before and after.
- **The battery between releases.** `private/tools/battery` (the lead's, from 0.87's battery job) runs the whole
  battery on `main` inside the capped group and writes one result file; it does not start when under 8 GiB is
  available. The lead starts it as one machine job at the close of a session that landed code on the full path. Its
  first run, over steps 2 and 3 on 2026-12-15, was green (measured on the PC; `REMINDER.md`, Counts). A schedule on
  his PC is his call and is not asked for here. `stagegate` taking its line from the selector is the lead's too.

## Step 2. Virtual time for the shell's tests: landed

Landed 2026-12-15 (`be02451b`, with two tests put back on real time after it). `Shell` reads one clock,
`util/TimeBase` (`millis()`, `nanos()`, default the system's), at its 100 reads; the journal and the transport's event
stamps take the same clock; `MusicGlasses` takes its `io` dispatcher. `MainLocalShellTest`, `WindowListShellTest` and
`MusicLaneShellTest` run on `runTest` with a stepped scheduler (`VirtualRig.kt`: `settle` and `until` make one
evaluation a step; `advanceUntilIdle()` is not used, because with the shell's periodic jobs it returns at once or
never). Of their 159 tests, 151 run on the stepped clock. Eight stay on real time, each with a one-line comment
saying why: two time the loop or a handler (`MainLocalShellTest` BI, DI); one reads a file Persistence's thread
writes (AF3); two bound a loop that a defect could make spin (AL1, BP: the first finding below); two wait for a state
lasting no virtual time (`WindowListShellTest`'s two D6); one takes a run's start from the first poll that sees it
(K12S3a).

**The proof** (measured on the PC): each class alone 608 s to 20–22 s, 256 to 14.6, 257 to 8.2, each green 20 of 20;
the 181 mutation rows naming the three classes 164 caught, 15 with no pin, 2 not caught, the same verdict row for row
as the last whole sweep; the scenes (127 on the PC, 127 on the phone side) from the landed tree and from an
export of `main` before it, 0 pixels apart outside the mask; the whole core suite 2,790 tests in 306 classes in 58.7
minutes, 0 failed (on step 1's tree: 2,788 tests, 76.7 minutes); the slow list from 186 tests to 132. The review (one
reader): on the default clock every swapped read gives what it gave (checked line for line by a script), and no
assertion was removed or weakened.

**The go:** the plan's three conditions (those rows caught as before, the scenes identical, the stage's gate green)
were met, and the lead took it as a go on 2026-12-15, with the stepped clock's limit below. The clock change is on the
flush path, so the landing took the whole battery (step 1). `OracleWalkTest` is still to measure
(`private/build087/probe-cpu.sh`): at 1,002 s it is over a quarter of the suite now (measured, the whole run of
2026-12-15), and if it computes rather than waits it will not shrink.

What the trial found, and step 4 inherits:
- Three green runs had hidden a test that was red 9 of 20 (it read `state.json`, which Persistence writes on a thread
  of its own). A moved class is counted twenty times.
- `kotlinx-coroutines-test` keeps every uncaught coroutine exception of the JVM from the first test scope on, and
  fails the scope that is running or the next to start. A test that lets a coroutine fail on purpose takes its own
  out (`UncaughtRecordTest`). A red of this kind names the wrong test and its suppressed trace names the origin; it
  shows only in a whole run, so a moved batch's gate is a whole run.
- Threads the scheduler cannot see: Persistence's writer and the memory record's shared executor.
- **The stepped clock's limit.** A defect that makes the shell loop without pause does not fail a stepped test, it
  stalls it: no virtual time passes while the shell spins, so a wait never gives up (two mutation rows ran to their
  2,400 s bound). Until the rig has a guard (step 4, item 0), a test whose job is to bound or time a loop stays on
  real time (AL1, BP).
- A stepped wait looks once a step. A test that takes the start of a window from the first poll that sees a state
  misses what was written at that state's start (K12S3a caught its row on real time and not on the stepped clock).
- With the collector on, a whole run found two leftovers of other classes, each counted twenty times on both trees
  before it was read: a product defect (`LocalTmuxProvider` started its two loops before three of its fields were
  set; cured, pinned by `TmuxProviderStartTest`) and `TmuxScrollTest`'s rig, which ended its loop's executor before
  the window's coroutines (test code, cured). Main's 18 earlier whole runs showed one such trace. The whole run after
  both cures: 0 failed.

## Step 3. Cut `Shell.kt`: landed

Landed 2026-12-15 (`ccf95797`; figures measured on the PC). `tools/move_functions.py` (table `tools/move_shell.tsv`)
moved 312 private functions (6,746 lines) of `Shell.kt`, by section, into thirteen files of the package as extensions
on `Shell`: `ShellAtlas`, `ShellCompose`, `ShellInput`, `ShellLedger`, `ShellLink`, `ShellMotion`, `ShellNotices`,
`ShellPower`, `ShellProbe`, `ShellPump`, `ShellTransitions`, `ShellTypography`, `ShellWheel` (`.kt`; each file's
header says what it holds). `Shell.kt` went from 11,643 lines to 4,630 and keeps the state, the set-up, the loop, the
nested types, the companion, every non-private function, and every section marker with a line saying where its
functions went. This cuts the file, not the class: 203 moved functions are `internal`, 109 stay `private`, and 312
declarations of `Shell.kt` were widened (236 of them properties). `tools/move_only_diff.py` proved the commit
move-only, and the lead ran the cut again from the commit before it and got the same commit. The step selector knows
the new files; `LoopWatch` counts their classes as the shell's (pinned in `LoopWatchTest`); `.git-blame-ignore-revs`
names the cut; 232 mutation rows were re-pointed by script, and 1,442 of 1,442 apply.

Not done, on purpose: `CfwTransportBase.kt` (its moved code would need 12 `protected` names at 146 places: Declined);
`ShellLists.kt` (K4c's marker sits inside a nested type, so its functions stay, and the rest of the list's movable
code is under 100 lines); the log-repeat flags (Declined).

The cut's own sweep, the 349 rows that were on `Shell.kt`, runs after the landing as a machine job; its result is
recorded here when it is in.

## Step 4. Move the tests to virtual time (step 2's go given 2026-12-15)

0. First, before any class moves, a guard in the rig: the tasks run within one step are counted, and past a limit the
   wait fails and names the test (step 2, the stepped clock's limit). With it AL1 and BP may return to the stepped
   clock; their two mutation rows are the proof.
1. The two executors: Persistence's writer (`shell/Persistence.kt`) and the memory record's shared executor
   (`app/MemoryRecord.kt`) take one the rig supplies. Until then a test that reads what they write stays on real time.
2. The same `TimeBase` reaches everything a shell rig builds (the compositor, the transports, the window cores'
   clocks: 144 wall reads remain in core main after the spike). One clock per rig: a rig with two clocks measures
   nonsense. A window core whose shell classes move needs what Music got in the spike, its dispatcher and its clock
   passed in (dispatcher sites: Feed 22, Files 11, Reader 8, Torrents 7, Tmux 5, Games 1); else its classes stay on
   real time. A batch that passes a dispatcher or a clock into `RemoteBastion`, `FeedNet`, `TorrentsNet`, `MusicNet`
   or `LocalTorrentsProvider` checks that each starts its loops after every field they read is set: today a comment
   alone holds that order (the Tmux provider's defect, step 2).
3. One shared rig, grown from the spike's `VirtualRig.kt` and the rigs that exist (`LaneRig`, `LocalHarness`: read
   first), with `settle` and `advance`. The 60 files' own `settle` copies go.
4. The files move in batches by the rig they use (`AppLaneRig`, `FilesRig`, `LaneRig`, `LocalHarness`, `ReaderRig`,
   `RecordRig`, `StartRig`, `WebRig`, the fakes, the plain shell tests), one lane a batch. A test that turns red is a
   finding and is triaged; an expected value is never changed to make it pass. Each batch's proof is step 2's: the
   mutation rows naming its classes, before and after, each moved class green twenty times of twenty, and a whole
   run of the suite.
5. **A set stays on real threads on purpose**, because the shipped shell runs on a thread pool and a race shows only
   there: `LocalSequenceFuzzTest` at its three timings, the stress classes, anything with a socket or a real server,
   and any test that measures the loop's or a handler's own time; until the guard (item 0), a test whose job is to
   bound a loop. A test that waits for a state lasting no virtual time, or that takes the start of a window from the
   first poll that sees a state, gets a line or a hook it awaits, or stays. Step 2's eight name the kinds.
6. The desktop tools' rigs (`Snapshot.kt`, `SceneWorld.kt`, `PopoverCheck.kt`) are the same kind of rig. They move
   only if a measurement says their runs mostly wait; their gate is byte-identical output.
7. Then, measured: the suite's new time; `maxParallelForks = 2` tried inside the capped group and kept only if faster
   and under the cap.

## Step 5. Take the history out of the comments (last, and piloted)

Last, so the shell's code is done once, in its new places (`Shell.kt` held 3,755 comment lines before the cut, which
moved each once).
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
- `.git-blame-ignore-revs` lists these commits beside step 3's cut.

## Step 6. Close

`CLAUDE.md`: the gate names `tools/gate_steps.py`; one line says where the shell's code lives. `REMINDER.md`: the new
counts and the suite's time. `DAILY.md`: the notes that name moved files or renamed tests. This file and the two move
tools are removed. Then features: K5S, P7d, the flash sitting's work.

## Adam's calls

- After step 4: whether the fast/slow split and the count of twenty for a red class still earn their place for tests
  that run on virtual time (his rulings of 2026-11-29; a test on a controlled clock gives the same result every run).
- A schedule for the battery on his PC, if he wants one.

## Sizes (modeled, coarse; about $20 of lane work is 1 % of his week)

Step 1 about 1 %; the spike 1–2 %; the cut 2–3 %; the tests' move 12–15 %; the comments 8–10 %. In all about a
third of a week, most of it steps 4 and 5; roughly two weeks without feature work. Spent (measured, lanes; the lead's
own share not counted): step 1 $15; step 2 about $20 (pack 2.2, build 11.3, review 3.8, fixes 2.9); step 3 about $27
(pack 7.8, build 10.6, review 4.3, fixes 3.9); the Tmux provider's cure $3. What he gets: a merge's gate shorter by
about 50 minutes (modeled; measured so far, 18 minutes from step 2's three classes: 1,121 s alone before, 46 s in the
whole run of 2026-12-15), files a lane can read whole, and comments that say why.

## Declined, and what changed from the outside plan

- **A new `tools/gate.py` and test selection by package or import:** the gate tool exists; the selection is unsafe
  here (1a).
- **Cutting `CfwTransportBase.kt`** (in this plan until 2026-12-15): an extension in another file cannot use the
  base's `protected` members: 12 names at 146 places in 51 of the functions that would move. The cure is a renamed
  wrapper at each place, a change inside bodies of wire code, for a file of 5,031 lines that a lane reads whole.
- **Removing the log-repeat flags:** nearly all are reset at a session's start or kept per key by design; by the
  rule this plan set (off the flush path, at most once a process) at most three of 39 could go.
- **`advanceUntilIdle()`; turning `Thread.sleep` into `delay`; `nowMs` replaced as part of the split:** see step 2.
- **The comments before the cuts:** after them.
- **Extension functions for every moved function:** the non-private ones stay members, so no caller changes.
- **"A deliberate break per file" as the proof:** the mutation list is the stronger instrument and is already built.
- **Classes that own their state (`AtlasGrow`, `CacheLedger`):** they share most of what they touch (the cached text
  uses 61 of the shell's properties and only 19 are its own; the ledger 58 and 17; the wheel block 84 and 18). That is
  a design job with its own spec, for after the glasses work, if it is wanted at all.
- **A backup of `private/` off the PC:** he declined it on 2026-12-14. **Staging 0.87:** done that day.
