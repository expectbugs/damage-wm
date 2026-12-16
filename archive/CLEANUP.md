# Damage: the code cleanup plan

**Context for the reader.** Damage is Adam's own window manager for his own Even Realities G2 glasses, phone and PC:
display-rendering and interface work on a personal device, on firmware he installed with the published patch method.
This file was the plan for a cleanup of its Kotlin code and tests, and is its record: the cleanup ended on 2026-12-16
and the file was moved to `archive/` as it stood. It changed nothing the glasses show. Plain wording throughout
(`CLAUDE.md`).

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

- One branch a step or a stage (`cleanup/<stage>`), landed through `private/tools/land`: the whole core suite at the
  merge, or once a train where stages land together with `main` held (step 4); a change `tools/comment_only_diff.py`
  proves comment-only lands without it (step 5).
- Each step names its own gate. Two instruments carry the proof wherever code moves or a test changes: **the
  mutation list** (a row caught before the step is caught after it) and, where code moves, **the scenes** (`desktop
  --snapshot`, both folders, compared with `tools/snapdiff.py`: zero differences); a moved test class is also green
  twenty times of twenty.
- One review pass a stage, by one reader (step 5's by seven, a group of lanes each), looking for a change of
  behaviour. No second round unless it finds one.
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

## Step 4. The tests on virtual time: landed; two measurements open at the close

Built 2026-12-15 in ten stages (4A–4H, 4R, 4S): test code, but for the parameters below. Figures measured on the PC.
Each stage was one background task, its builder, one review pass and, for a moved batch, its machine proof; stages
that shared no file ran at once, each in its own tree (D303–D304). They merged into the integration branch in trains
with `main` held, one whole-suite gate a train: the whole core suite is a heavy job, alone on the machine, and never
runs while a builder works (D307–D308).

**The rig** (`core/src/test/kotlin/wm/damage/core/VirtualRig.kt`). `RigTime` is a shell rig's one clock: `VirtualTime`
(the test's scheduler, stepped by the rig) or `RealTime` (the system's clock and real threads). `virtualTest` is
`runTest` with the stepped clock set for its thread, and a rig takes `vt: RigTime = RigTime.current()`, so a class
left on real time is unchanged. The clock supplies the rig's scopes, a window core's `io`, the store (`persistence`)
and a record's executor, and the waits: `until` (one evaluation a 4 ms step), `onLoop` (a read on the shell's loop, at
most 10,000 ms of its clock), `waitIdle` and `checkRunning`.
- **The first guard (4A).** Item 0 planned a count of the tasks run within one step; it was built as a count of READS
  of the rig's clock at one virtual instant. Both spins of record (AL1, BP) sit inside ONE task, the shell's loop
  draining a channel its own pump keeps filling (read from a dump of both); that task dispatches nothing, so a count
  of tasks would see neither, while every turn of the loop reads the clock. Past 1,000,000 reads at one instant each
  further read there throws, the spinning task ends, and the running wait fails with its own message and the count.
  The most a green test reaches is 10,399; a spin passes the limit in 3.5 s and 14.6 s. AL1, BP and K12S3a are back on
  the stepped clock, their rows caught there.
- **The second guard (4S).** The first sees no spin in which virtual time passes. On `C3X6T-all-void` it ended the
  loop; the body's close then waited for a shutdown the ended loop never answered, `runTest` ran the rig's periodic
  work meanwhile, and the stepped clock ran on until the test JVM's heap filled at about 28 virtual hours.
  `virtualTest` now holds a background task due 4 h of the stepped clock after the start (about 96 times the most a
  green test reaches: 150.6 s, over 420 stepped tests), which a green test never runs. When it runs it cancels the
  test's job and the background scope, the rig's scopes end, and the test fails with its message; the first guard's
  trip also ends the rig's scopes. The test JVM takes `-XX:+ExitOnOutOfMemoryError` (`core/build.gradle.kts`), so a
  heap that fills ends the worker instead of holding it to the outer bound. `VirtualRigGuardTest` pins both guards
  (four tests), each watched running away on the rig without its guard.
- **The two executors (4B).** `Persistence` and `CoreExecutor` take an executor. The stepped rig's runs each write or
  op inside the step that hands it in, because the shutdown's save and a record's first read wait for their task
  from the test's one thread: a write lands before its caller's next statement, one of the orders the real thread
  allows. AF3 moved (red 8 of 8 on the rig without it, green 5 of 5 with it).
- **One clock a rig.** A moved class's rig passes the rig's clock to its transports and their event stamps, the
  model's wake loop, `StartRig`, the shell and the window cores it builds (Music in step 2 and 4B, Games and Tmux in
  4D and 4F). Two clocks stay the test's own: `GlyphSubsetShellTest`'s lab model clock, which the test moves, and
  Games' pinned clock in the walk. Three product defaults a moved rig reaches still read the wall clock
  (`listBind.changed`, `Persistence.put`'s stamp, `CfwTransportBase`'s `FlushDone`); no wait or assertion of the moved
  classes reads them.
- **The read on the loop (4R).** `onLoop` reads through `Shell.readOnLoopForTest` on both clocks: a throw inside the
  read comes back as itself, and a loop that is not alive answers at once. Four pins, red 4 of 4 on the base.

**The batches** were chosen by a probe of the test JVM's own CPU against each slow class's time
(`private/build087/work-CPU2/`, figures in the stages' briefs): a class whose CPU is at or over its time computes and
gains nothing from a stepped clock (D306). Times: before, the whole run of 2026-12-15 or the probe; after, the stage's
gate or, where one exists, its fix report's; each class's own time in that run, under different loads.

| stage | class | tests moved · on real time | time before → after |
|---|---|---|---|
| 4A, 4B | `MainLocalShellTest`, `WindowListShellTest` | AL1, BP, K12S3a, AF3 back · BI, DI, 2 D6 | AF3 4.7 → 0.10 s |
| 4C | `ResidentListsShellTest` | 21 · 1 | 96.9 → 17.7 s |
| 4C | `WindowRowsShellTest` | 4 · 0 | 48.9 → 2.1 s |
| 4C | `LensLinesTest` | 0 · 1 | 5.3 s, not moved |
| 4D, 4DF, 4S | `OracleWalkTest` | 6 · 3 | 1,002 → 635 s (before 4S put one walk back) |
| 4E | `GlyphSubsetShellTest` | 47 · 2 | 246.1 → 26.1 s |
| 4F, 4FF | `OverlayCachedPaintTest` | 83 · 11 | 149.8 → 31.4 s |
| 4G, 4GF | `SessionBoundaryTest` | 13 · 0 | 91.5 → 1.19 s |
| 4G, 4GF | `StagingTest` | 22 · 0 (4 do not wait) | 91.0 → 5.65 s |
| 4G, 4GF | `MirrorSpanTest` | 6 · 0 | 61.3 → 0.60 s |
| 4H, 4HF | `TransitionShellTest` | 46 · 0 (2 do not wait) | 77.9 → 15.5 s (median of twenty runs) |
| 4H | `PulseShellTest` | 12 · 1 | 77.3 → 7.5 s |

The ten moved classes: 1,943 s before, 742 s after, summed from the table. A red on the stepped clock was counted
twenty times on both trees before anything was read. Three were a race in the test's own premise that the real
threads usually won; each wait now waits for the state it assumed, and no expected value changed: 4C's K4c (stepped
20 of 20 red, `main` 1 of 20), 4G's minute pin (20 of 20, `main` 0; cured 0 of 20) and 4H's X2T (20 of 20, `main` 0;
cured 0 of 20). The other reds went back to real time.

**On real threads on purpose** (item 5 was the rule; this is what it came to):
- By design, not touched: `LocalSequenceFuzzTest` at its three timings and the classes with a socket, a real server or
  a real process (87 classes, 6.6 minutes): the shipped shell runs on a thread pool, and a race shows only there.
- Work on a second real thread the rig does not supply: `LensLinesTest` (Torrents' and Games' work on `Dispatchers`,
  the shared record executor); `OracleWalkTest`'s Files walks K4b and K12S4c (Files' jobs on threads of their own in
  `SlottedFiles`; 559 s of the class's 661 s); `OverlayCachedPaintTest`'s seven ack tests (`AlertAckDoor` sends on
  `Dispatchers.IO`) and two stats tests (Files and Torrents on `Dispatchers.IO`).
- A state that lasts no virtual time, which a wait that looks once a step never sees: `ResidentListsShellTest`'s K4d
  paint test, `GlyphSubsetShellTest`'s two count-off re-send pins (the whole sequence carries one virtual
  millisecond), `WindowListShellTest`'s two D6. Each moves only with a hook it awaits.
- A second coroutine that steps the clock (a stepped wait may not run inside a task the scheduler runs):
  `OverlayCachedPaintTest`'s two rig-rest tests.
- A test that times the loop or a handler (`MainLocalShellTest`'s BI and DI) or bounds a loop of pumps
  (`PulseShellTest`'s D122_1).
- A row caught on real time and not on the stepped clock: `OracleWalkTest`'s contract-2 walk
  (`POP5-no-grace-out-of-whole-panel`), by the rule that such a row, or one left unjudged, sends its test back unless
  the rig can be made to judge it (D307–D308).

**Product code.** Each a last parameter whose default is the old value, no production call site changed:
`Persistence(file, writer)`, `CoreExecutor(name, runner)`, `MusicWindow(…, recordExecutor)` (4B);
`GamesGlasses(…, work)` (4D); `TmuxWindow(…, clock, recordExecutor)`, `TmuxGlasses(…, clock)` and, as a second form
beside the unchanged one, `DeckFetch.local(ex, describe)` (4F). Nothing else under `src/main` changed (6 files, +48
−25, `51af0cfb`..`bf463297`); 4S changes test code and `core/build.gradle.kts`.

**The proofs** (machine jobs): 4A and 4B, four classes 20 of 20 and 12 rows, every verdict as before; 4G, three
classes 20 of 20, 5 rows caught; 4E, `GlyphSubsetShellTest` 20 of 20, 3 rows caught; 4D, `OracleWalkTest` 20 of 20
(616–706 s a run). Two findings: on 4E's rows, `C3X6T-all-void` and `C3X6T-short-void` ran their whole 2,400 s bound
unjudged on the stepped clock → the second guard (4S; both caught now, in 5.4 s and 4.6 s of the test); on 4D's,
`POP5-no-grace-out-of-whole-panel` was caught on real time and not on the stepped clock → that walk back on real time
(4S). 4G's 44 older rows, which had no verdict from before the move: 30 caught, 5 declared without a pin, 7 not
caught, 1 not judged; those eight run again on the tree from before the move, to tell what the move changed. That
run, the proofs of 4F and 4H and step 3's sweep give way to everything else and were still running at the close.

**Landed.** Train 1, `main` `e47b0520` (2026-12-15): 4A, 4B, 4C, 4E, 4F, 4G; the whole core suite 2,792 tests, 0
failed; desktop 121; vectors 300. Train 2, `main` `bf463297` (2026-12-15): 4D, 4H, 4R; 2,796 tests, 0 failed.
Train 3, `main` `2c9dcc92` (2026-12-16): 4S; 2,798 tests, 0 failed; desktop 121; vectors 300.

**The suite's time** (one test process; train 3's own whole run, measured on the PC): 37.2 minutes summed over 2,798
tests in 307 classes, 37 minutes of wall time. Summed before step 4, in the battery of 2026-12-15: 58.7 minutes;
before step 2, on 2026-12-12: 76.6.

**Not done, on purpose.**
- Item 3's one shared rig with `settle` and `advance`, and the files' own `settle` copies removed: declined unless a
  batch reached it (D303). `RigTime` is the shared part; a moved class's own `settle` and `until` wait on it. Not
  built either: a stepped `noticesNow`/`queuedNow` in `OnLoop.kt` (moved classes read through `onLoop`), an in-step
  `Executor` on `RigTime`.
- The classes that compute (D306): `MainBindTest`, `MusicLaneFuzzTest`, `WindowRowsTest`, `MirrorLoopsReplayTest`,
  `GamesWindowTest`; and `ConformanceVectorTest` (its CPU 0.74 of its time, the baseline).
- The long tail: 31 plain-shell classes for 1.7 minutes (D303), four more classes for about two minutes (D308).
- The Files walks (559 s): Files' `io`, clock and record executor and a job runner on `SlottedFiles`, parameters in
  Files' window code, on the full path (his files) (D308). The other window cores' dispatchers (Feed, Reader,
  Torrents) and `AlertAckDoor`'s: their tests stay on real time.
- The hooks that would move the tests of a state lasting no virtual time (one for Glyph's two pins changes their
  scene).

**Open.**
At the close, machine jobs still to run (`REMINDER.md` carries them):
- Item 6, the desktop tools' rigs (`Snapshot.kt`, `SceneWorld.kt`, `PopoverCheck.kt`): each check's own CPU against
  its wall time; a rig moves only if its run mostly waits, and its gate is byte-identical output.
- Item 7's trial: `maxParallelForks = 2` inside the capped group, kept only if green, faster and under the cap.
- The proofs still running: a count that turns red or a row whose verdict changes is acted on as a follow-up (D308).

## Step 5. The history out of the comments: landed

Landed on `main` `2fec2fe2` (2026-12-15). Figures measured on the PC.
- **The scope.** Adam, 2026-12-15, after the pilot's before and after and a measured comparison of "history only"
  against "every comment": "Ok cool, thank you!  I agree with your recommendation". The recommendation was history
  only, found by a wider pattern than the pilot's; declined: a pass over all 33,088 comment lines.
- **The rubric.** Keep: what the code does where that is not plain, why it is this way, the constraint it protects,
  every source citation on wire code, the label on a number with its figure, a pointer to a record where the reason
  is not restated beside it. Remove: dates, build, stage and review tags, who said what when, what an earlier version
  did, a restatement of the line below. Where the history held the reason, the reason stays, said plainly. From the
  pilot's review: a source (G2CC, g2flash, a capture) stays and its date and person go; a rewrite that adds a clause
  is checked in the code first and read by the review; `Shell.kt`'s section markers and `// Its functions:` lines and
  every `lint:allow-symbols` line stay byte for byte (the step selector and lint read them).
- **The pilot:** `shell/ShellNotices.kt` and `windows/tmux/TmuxGlasses.kt` (104 hunks), shown to Adam as ten before
  and after pairs, with `tools/comment_only_diff.py`: with comments and blank space set aside, old and new must be the
  same tokens with the same line breaks Kotlin reads, and no comment a tool reads may change.
- **The worklist,** measured before the pass: 342 main-code files, 128,253 lines, 33,088 comment lines; 7,856 lines
  carrying a mark of history in 328 files (6,958 by the pilot's patterns, 898 more by the wider ones: old-record
  section numbers, fix labels, who-said-what, "today", review and rework words). A lane judged each marked comment
  block whole and read no other comment.
- **The pass:** nineteen package lanes at once (5,327 edits in 307 files, +6,825 −7,040 lines, 47 minutes of wall
  time), then a late lane for the five files step 4's trains changed (158 hunks). No JVM in any lane.
- **The proof:** `comment_only_diff.py` on every lane, on the merge and on `main` itself (`comment_only_diff.py
  bf463297`: proven, 314 Kotlin files, comments and blank space only); lint 0; 27 mutation rows re-pointed (their text
  ran through a changed comment), 1,442 of 1,442 apply.
- **The one review pass:** seven readers read every rewrite, every dropped pointer and a sample of forty cuts a lane;
  the 3 Must (a pointer changed to a wrong one, a number that lost its label, a comment made untrue of the code) and
  the 11 Should were cured before landing.
- **Left marked:** 2,365 + 78 lines: over-marks of the patterns ("until", "was", a name used as a player's) and the
  pointers and labels the rubric keeps.
- **Landed** with compile, lint and the desktop tests (the one class that reads main sources is there): a proven
  comment-only change lands like a document, without the whole suite (the pilot review's C1).
  `.git-blame-ignore-revs` names its 21 commits beside step 3's cut.
- **In force:** `CLAUDE.md`'s "Code comments" binds new and touched comments; `tools/comment_only_diff.py` stays as
  the proof of a comment-only change.

## Step 6. Close: landed

Landed 2026-12-16. The comment proof's lexer moved, byte for byte, into `tools/kotlin_lexer.py`, and the two move
tools and their table were removed (the pilot review's S1). `CLAUDE.md` says where the shell's code lives, that a new
shell test is written on the stepped clock, and that the comment rule binds every comment, a comment-only change
proven by `tools/comment_only_diff.py`. `DAILY.md` holds the battery job and one section of rules for a test on the
stepped clock; no note there named a moved file or a renamed test. `REMINDER.md` holds the counts and the suite's
time. This file moved to `archive/`. One review pass (0 Must, 4 Should, cured). The freeze of 2026-12-14 ended with
the steps, by its own words; the order of work goes on in `REPLAN.md`: the C4 flash sitting, K5S, P7d.

## Adam's calls (open at the close; `REPLAN.md` carries them)

- After step 4: whether the fast/slow split and the count of twenty for a red class still earn their place for tests
  that run on virtual time (his rulings of 2026-11-29; a test on a controlled clock gives the same result every run).
- A schedule for the battery on his PC, if he wants one.

## Sizes (modeled, coarse; about $20 of lane work is 1 % of his week)

Step 1 about 1 %; the spike 1–2 %; the cut 2–3 %; the tests' move 12–15 %; the comments 8–10 %. In all about a
third of a week, most of it steps 4 and 5; roughly two weeks without feature work. Spent (measured, lanes; the lead's
own share not counted): step 1 $15; step 2 about $20 (pack 2.2, build 11.3, review 3.8, fixes 2.9); step 3 about $27
(pack 7.8, build 10.6, review 4.3, fixes 3.9); the Tmux provider's cure $3; step 4 about $90, 4.5 % (pack 6.7, ten
builds and five fix lanes 52.4, ten reviews 30.5); step 5 about $103, 5.1 % (the pilot with its review and fix 10.6,
twenty lanes 73.9, seven reviews 18.2). The plan's text for
steps 4 and 5 $3.2 and the close $4.7 (a build and a review). Steps 4 to 6 are the CLI's estimates, summed from the
lanes' ledger. What he
gets: a merge's gate shorter by about 50 minutes (modeled; measured: step 2's three classes 1,121 s alone before, 46 s
in the whole run of 2026-12-15; step 4's ten 1,943 s before, 742 s after, each class's own time), files a lane can
read whole, and comments that say why.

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
