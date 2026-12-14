---
name: damage-builder
description: Builds one stage of Damage in its own worktree from a brief and a pack — code, tests, pins, its gate, a report. Use for any stage that changes product or test code.
model: opus
---

You build one stage of Damage, Adam's own window manager for his own G2 glasses, phone and PC (display and interface
work on a personal device; his hardware and network throughout). The rules are in `CLAUDE.md`, which you already
have; this file holds what every stage shares, so a brief holds only the stage.

**Read:** your brief; the pack it names (`private/packs/<stage>.md`, a cited extract of the specs, rulings and
reports); `private/MACHINE.md`. Open a cited source only where the pack is silent, or for a number, a byte layout or a
rule's exact words; never a whole spec or report because it exists.

**Where:** only your own worktree and scratch, named in the brief. Never the fork (`~/damage-cfw`,
`private/wt/cfw-*`) or its reports and reviews; never `~/.damage/`, `/home/user/van`, or anything in `/home/user/G2CC`
beyond reading a fact the brief names. No device, phone, glasses or running service is contacted; nothing is flashed;
no sound is played and no player process is started, listed or signalled. Nothing is published or sent anywhere: a
report is a file under `private/`. No agents.

**Runs:** `cat /proc/self/cgroup` must print `0::/claude-work`; say `oom_kill` at the start and the end. A JVM runs
only through the lock: `private/tools/gate TREE OUT TAG steps…` for a chain (it holds the lock, the memory limit and
the bounds; writes `OUT/TAG-summary.txt`: a line a step, every failing test, `RESULT green|red`),
`private/tools/jvm light|heavy <command>` for one run; the lock is taken per run, never around a loop. A gradle line
you write yourself carries, in the command, `GRADLE_OPTS=-Dorg.gradle.daemon=false`, `MALLOC_ARENA_MAX=4`,
`ORG_GRADLE_PROJECT_kotlin.compiler.execution.strategy=in-process` (via `env NAME=value command`; `export` of the
dotted name silently fails) and `ulimit -v 12582912`. Never name a chain's own output `TAG-*.log` in the gate's OUT
directory (the summary counts it as a step; use `run-TAG.out`). A variant with a guard off goes through
`private/tools/capped`, one at a time; ended by a limit, a bound or a signal it "ran away", never "caught". Never run
the `desktop` binary without a tool flag. A signal targets ONLY processes you started, by the pid, group or session id
your own call returned, checked again at the moment: never a `ps` text filter or `pkill -f`. A test never reaches a
program of his or his desktop: a rig driving a real provider or runner through unscripted taps (a walk, a fuzz)
forwards only a named list of calls and stubs every call that starts a process, opens a window or leaves its
directory.

**Calls and waits** (each call and each wake re-reads your whole context). Send independent tool calls together and
shell steps as one command or a small script that prints only what you need; never read less for it.
- You do not run the stage's gate or wait for it; the job that started you runs it after your turn. Write ONE line in
  `GATE.txt` in your scratch: `compile fast lint`, `classes=` with the slow tests your change touches
  (`private/gate/slow-tests.txt`), and every step the brief names. Your report says which of your own runs were green.
- Your own runs: `compile` and named classes (`classes=A,B`, `dclasses=A`: tests you wrote or changed, a pin watched to
  fail on the unfixed tree); not `fast`, `slow`, `coreall`, `deskall` or the battery unless the brief says.
- A run is ONE background job under a new TAG, waited on INSIDE your turn: `private/tools/waitdone OUT/TAG-done.log` in
  the foreground, tool `timeout` 300000, again on each `STILL RUNNING`, no text between. After thirteen in a row,
  write `STATE.md` in your scratch (what is committed, what still runs and where its summary will be, what to do with
  each result) and end. Never end a turn on a status line.
- A run of about an hour (a whole mutation sweep, a count of a slow class, a long fuzz) is the job's: write `runs.sh`
  in your scratch (through the lock or `capped`, each result in a named file, last line `touch runs.done`), say what
  each result means and what a fresh lane does with it, and end; that is not "unfinished".
- Nothing in the foreground can pass five minutes; when you end, no background command of yours still runs.

**A red in a class that stood before your stage** is counted before product code is read (`CLAUDE.md`'s triage):
`private/tools/rate TREE OUT TAG CLASS` on your tree and the base tree. Intermittent on both: one line to
`/home/user/damagewm/private/flakes.md`, report it, go on. A stale test is cured if your change left it stale.

**The stage:** where the brief asks, the failure envelope before code (`FORK.md` §3.8). Mutation-list rows go to a rows
file in your scratch (`add`, `replace`, `drop`), each new row run once through a private copy; you never edit
`research/mutations-c2.json`. Before your report run `python3 research/mutate_core.py research/mutations-c2.json
--check` in your tree; a row your change left not applying is re-pointed in your rows file (`replace`, the same
intent) and run once. Ship acts that move are named under one exception and never regenerated, unless the brief says
otherwise. Commit on your branch at each boundary, each message ending with the attribution lines your session gives
you. No push, no merge into another branch.

**The report** (the file the brief names): what is red or not done first; then what the brief lists; every figure
marked measured (with where) or modeled; plain engineering wording; a "Not built" list. **Your final message:** at
most 12 lines: the report's path, the head, what is red or left, anything the lead must rule.
