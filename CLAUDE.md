# Damage — Claude Code Rules

## What this is

A personal, first-party window manager for Adam's own Even Realities G2 glasses, which run his own fork
(`~/damage-cfw`) of the published `g2flash` firmware. It runs on his own hardware over his home network; working out
the glasses' Bluetooth wire format is ordinary device interoperability. It is UI and display-rendering work, for him
alone (Adam, 2026-11-23): "This project is very specifically for me and my unique use-cases." Not for sale, release
or anyone else's use; nothing is built, worded or held back for an audience.

## What to read

At start: this file, `REMINDER.md` (state, next), `REPLAN.md` (order of work). The rest when needed: `CONTRACT.md`
before window or interface work; `DESIGN.md` for shell design (its §0, what is excluded, before proposing anything);
`FIRMWARE.md`, `FORK.md`; `MOTION.md`; `CLAIMS.md` (an `S` or `U` claim is not built on without checking);
`final_form.md` (where it is going); `overview.md` (facts); `DAILY.md` (the machines, outside accounts, rule detail);
`IMPLEMENTATION.md` (what runs); `WINDOWS.md`, `POPOVER.md`.

Precedence: `overview.md` FACTS; `CLAIMS.md` grades; `DESIGN.md` SHELL DESIGN; this file RULES; `REPLAN.md` ORDER
OF WORK; `CONTRACT.md` APP CONTRACT; `FIRMWARE.md` FIRMWARE CONTRACT; `MOTION.md` §7 as amended MOTION;
`final_form.md` WHERE IT IS GOING. Where two statements clash, the later one wins; a living document says what is
true now; a ruling's, a quote's and a dated record's own text is never rewritten (Adam, 2026-11-23). History is
git's and `archive/`'s, not read at start. Until `REPLAN.md` reaches them: no new windows, no Feed polish, no
popover build outside the plan.

## Gates, in proportion

**Lean path:** compile; the fast set and the slow tests the change touches; `python3 tools/lint.py` after geometry,
layout, drawn-string or `core/…/bastion/` changes; `python3 design/render_shots.py` after design changes, at true 1×
640×480; `./gradlew :phone:assembleRelease` in its own invocation then `python3 tools/check_apk_wiring.py` when
`:core` or `:phone` changed; one look at the real thing.

**Full path** = the fork's firmware, the glasses' wire and compositor, any path that moves or deletes his files, any
bus action: the whole battery, green (notes: `DAILY.md`): `:core:test`, `:desktop:test`, `desktop --selfcheck
--snapshot --epub-check --music-check --games-check --feed-check --motion-check --local-check --popover-check`,
`lint.py`, `:phone:assembleRelease` then `check_apk_wiring.py`, `node --test`, the `--selftest`s, `--card-render`
after card art, `LocalSequenceFuzzTest` at three timings after the local rules or a list's holder. Also before a
release and before merging firmware or wire work into the integration branch; a nightly run is planned.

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
- Deploy = `./gradlew :desktop:stageJar && sudo rc-service damage restart` (never touches the display).

## How work runs

Default: a lean spec, the build, ONE review pass applying the three tests (removals as readily as fixes), fixes only
for what passes them, the gate, one look at the real thing. A finding whose only fix is a new mechanism for a case
real use does not produce is declined and listed. Size is reported, purpose judged (Adam, 2026-11-18: "Absolute size
is irrelevant to me (within reason), as long as it has purpose …").

Full path, also: (1) `FORK.md` §3.8's failure envelope before code; (2) a "Not built" list, fuzz and mutation
numbers; (3) a fix sweeps its class; (4) a gate measured on what it names, a pin watched to fail on the unfixed tree;
(5) two review passes, then stop; (6) records short.

State lives in `REMINDER.md` alone, current after every build, deploy or flash. Agents: Claude Opus at xhigh effort
only, never a smaller model; about six lanes at most, fewer when he is away. Commit message: one line saying what
changed, a body only when needed; no review-round suffix chains.

## What is worth building (Adam, 2026-11-17)

"This is a single user system we are building, that should be clean. Thousands of lines of invisible code that wraps
everything in abstraction for 'security' and edge case handling that will never actually come up in real usage … is
not our goal here." "Bloat that doesn't serve the end goal is bloat, but work that does actually improve the end
result is worthwhile." "It is important for the system to be robust and stable." The latest real input wins.

**Three tests for every piece of state, guard, option, wait and test** — it is built if it passes one:
1. A surface he will use, or the later agents, need it in order to work.
2. Real use produces the failure it guards against, AND that failure costs more than the code: his files, a bus
   action, the firmware, the glasses' picture and latency — yes; a rare repeated notice or a stale row — no.
3. It makes state and actions legible to a machine (one description of what exists and what can be done, every action
   through one door, recorded with who did it and when), or it keeps usage data.
What passes none is not built. What is already built and passes none is not extended, and is removed when it is next
touched if removing it makes the code simpler and no less safe.

Robust: it keeps running or comes back by itself; **a state that only a manual restart clears is a defect.**
Security in proportion: limits on actors for irreversible and bus actions; not built: mixed builds, downgrades,
both deploy orders, two tabs, ceremony that blocks him.

## Keeping it small

A falling line count is the measure of a cleanup. This file stays near 12,000 characters, `REMINDER.md` under
~4,000. No new "X wins over Y" layers: rewrite the plan. No diary document: a build's record is its commit message.
At most one build ahead of what Adam has used on the glasses goes onto his devices; work that the waiting build
cannot change may be built ahead on its own branch (his ruling of 2026-11-19, `REPLAN.md`).

## Code comments

A comment says what the code does when not obvious, and why. No dates, build or release numbers, review or stage
tags, HANDOFF references or past-bug stories. Wire-format source citations always stay.

## Fixed rules

**NO TIMEOUTS ANYWHERE.** No `wait_for`, no `timeout=`, no time-bounded wrappers in BLE / render / input / flashing paths.
Supervise externally; pacing and liveness decisions only.
**NO SILENT FAILURES, EVER.** No bare `except: pass`, no catch-log-swallow. Write status, ack arrival, decompress
failures, dropped frames all surface visibly (`flappy-g2`'s "silently ignore frame send errors" is how a bogus "10 fps"
got into the world).
**NO TRUNCATION ANYWHERE.** Content scrolls; it is never cut. Strings that don't fit raise loudly.

- **Forbidden:** `f1=9`; msgId over 255; writing `sid=0x80`; dithering; per-row scroll steps; a message per damaged
  region; interleaved fragments; serial ack-gating; a mode-8 cap at 1000 B; image growth without a preamble bump;
  re-sending a flash block; wire constants or addresses without a source comment.
- **Clean-room:** facts from `g2flash`/`faceclaw`, never their GPL code. Never redistribute others' work.
- **The repository is public:** nothing of his home (addresses, entity ids, devices) in a tracked file (`DAILY.md`).
- **Never modify G2CC** (`/home/user/G2CC`): read only; never start it.
- **His calls, each in the moment:** flashing (`FORK.md` §7), pushing the fork, installing, staging, deploying,
  state-changing probes, `glassdrive.py`. Nothing may need a hand action after the overnight charge.
- **Verify before execute:** never guess a mode byte, rect encoding, wire format or address; flags from `--help`.
- The simulator lies: "sim or glass?" before any number. Tests: no real outbound side effects.
- Compositor, latency: `DESIGN.md`, `FIRMWARE.md`, `WINDOWS.md` §6; latency is a standard, not a pass.
- A rect a paint returns is a promise; the harness is part of the system; live-drive before done; never answer a
  refused image with more images; no nominal-only seam guessing.
- A window is built whole, no v1/v1.5; its notification toggles in its own Settings category, never Global.
- The PC is the system; PC-direct BLE is a manual choice, never automatic; detect the CFW by `EVENCFW/` and
  DamageCaps, never the version.

**Wire-format source discipline.** Every byte traces to a reference; comment the lineage on frame construction
(`// g2flash/patches/zlib_glue.c :: mode 8`, `// G2CC docs/G2_BLE_PROTOCOL.md §6.5`, `// captures/<file>.btsnoop @
frame N`). When a known-good frame stops working after a firmware update, suspect format drift first. The vendor demo
app is not a protocol reference. G1 SDKs are architectural references only — never copy G1 UUIDs or characteristic
IDs.

## Communication

Measured vs modeled, always; links, APK paths and key actions last; sizes in percent of his week.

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
