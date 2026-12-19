# REPLAN.md — the order of work

Rewritten 2026-12-14 as one current plan. A section number other files cite (§1–§18, of the version at commit
3a67f734) is found by searching this file for it: it is a tag on the heading or paragraph that now holds that content,
or a line of the index at the end ("Old § → where it is now").

**Context for the reader.** Planning for display-rendering and user-interface work on Adam's own G2 glasses (firmware
he installed with the published patch method), phone, PC and home network. Plain wording throughout (`CLAUDE.md`).
State today: `REMINDER.md`.

## Where it is going (§1)

The PC is the system: it owns every window's state and serves every surface; the phone keeps a working copy and
bridges to the glasses away from home. First the glasses interface, to the state of his showoff video; then the
remaining glasses windows; then the system entire (the other interfaces, the Log, the world model, the agents, the bus
system, the voice) on one description of every window and action. The end state: `final_form.md`.

## Adam's rulings in force (§11's R rows, §14.1, §14.3, §14.4, §15.1, §17.2, §17.3, §17.6, §18.2)

Word for word from this file at 3a67f734, or `REMINDER.md` where named (`HANDOFF.md` in a ruling is now
`archive/HANDOFF.md`). Rulings replaced or carried out are left out; git keeps them.

**2026-11-12** (§14)

- **R3 (§14.1):** yes, and further: the owner is always the PC. "I want one complete persistent system, with the
  various endpoints merely interacting with it" — a book read on the glasses continues on the phone and then on the PC
  from the same place, "from one central server, rather than three different apps being at three different places in
  the same book". "The PC is the main DamageWM system, and everything connects to it. My phone acts as a bridge to my
  glasses when away, and I do want to retain as much functionality as possible if I happen to lose connection to my
  home PC while away, or if my phone dies, but in optimal regular day to day usage, the PC should be the main system
  and control the state and serve it to the various endpoints."
- **R4 (§14.1):** as recommended: each interface keeps its own focus and cursor; "continue here" is a deliberate
  action
- **R8 (§11's row; his answer "yes", §14.1):** "The offline home moves last and is decided again with the bus system
  in view".
- **§14.3 (items 3, 6, 7 and 8; 1, 2 and 4 at the end):** Reach: his tailnet and the bus network only. Never the
  public internet. · R9 agreed: one web interface for the browser, the TV and the phone app; XFCE as a panel item,
  notifications, shortcuts and that interface in a window. · (amended by rulings 2 and 3 of 2026-11-29) R13: "For now,
  yes" — new windows after, in his recorded order. · The PC is always on. A nightly copy of its state goes to
  `/mnt/lilhomie`.
- **§14.4, Home Assistant's own configuration:** guarded actions need their time limits there. The lead writes those
  scripts as files; he reviews and applies them. Nothing in this project writes to Home Assistant.

**2026-11-13** (§15.1)

- **The first refinery sheet:** "Yes to all your recommendations except one... Never Haiku. That model sucks. Opus at
  Medium effort is the lowest I'd go for anything." All nineteen rows are ruled as recommended, with one change: E3,
  the helper's model: Claude Opus at medium effort, never Haiku. (The rows: §15 at 3a67f734; the design documents'
  Decisions sections.)
- **The hub's token:** "Just use the tokens in the credentials file in the van/bus directory, no need for a new one"
- **Proportion:** "Again this system is just me. Nobody else has access to my network or PC" — the access rules of
  rows A1 to A3 are built in their leanest form; nothing is added to protect read-only, low-value content; what the
  rules are for is keeping a stray request (a web page open in his own browser needs nobody else on his network) from
  typing into Tmux, writing a file or running a bus action.
- **(~11:05)** Music stays at low effort: "it won't need deep thought the way the bus systems might. If it makes a
  mistake on the music, no big deal. A mistake on bus control stuff can really matter though." So: never Haiku; how
  much thought a Claude path gets follows what a mistake would cost — low for Music, medium at least for the helper,
  and the most for anything that touches the bus.

**2026-11-17 to 11-23, the lean correction** (§17)

- **2026-11-17 (§17.3 item 0):** "make sure part of the plan is to clean up what has been written already to bring it
  in line with our goals and methods and lessons"
- **§17.2:** Latest real input wins. No new expectation, loss notice or ledger is built; the ones that exist are
  frozen. · Deployed together. The PC and the phone are one deploy; a mismatch is said and that window waits. Nothing
  more is built for mixed builds, downgrades or deploy orders. · Access is frozen as built. No further pairing, secret
  or policy work; a policy that blocks a thing he would use gives way … · Robustness work is planned, not left to
  reviews (the items: Open, not ordered).
- **2026-11-18 (§17.3 item 6):** New firmware features are armed and tested at once, not one stage per day of soak
  ("enable all the stuff, we need to test this new stuff asap"). His priority: "smooth quick animations for all the
  movements and transitions".
- **2026-11-19 (§17.3 item 7; it replaces §17.2 item 6):** "I'll prep for C2 install, but also you should be working
  on whatever future work is safe to start working on regardless of C2. Let's waste no time. ABC, always be coding".
  So 17.2's item 6 reads: what goes ONTO his phone and PC still goes one build at a time, in order (the lead's
  reading, so that a fault is attributable); the next planned work that does not depend on the waiting build is built
  and reviewed ahead on its own branch. **Music's five questions are answered the same day: "All recommendations"**
  (S1-4's spec §10 items 1–5: the output stays the phone until he chooses the PC's, which plays to one device he
  names; away with the output on the PC, Play on the phone takes the output and says on return until when the PC
  played; a service restart stops the PC's output; earbud taps go to the PC's output while it is chosen; lossless,
  stereo, the player at 100 %, boost dim). [Kept on 2026-12-14: "Keep my 11-19 ruling", below.]
- **2026-11-19 and 11-22 (§17.3 items 8 and 9):** the animation plan: Polish by his word ("none of it is super
  critical"): it does not jump the order. Music's motion update: It does not jump the order.
- **2026-11-23 (§17.3 item 10):** "All your recommendations above are good." Hold'em's page in the browser waits until
  he asks (Games still moves onto the PC's record); the desk pieces (side by side, search, shortcuts, send to,
  continue here) wait until he has used the pages.
- **His subscription is a budget (§17.6):** Adam, 2026-11-17: "keep keeping an eye on usage of my subscription limit
  like we have been, so we don't go back to wasting my whole subscription on very little practical value like we
  started when I had to use 3 resets in one day".
  - Before any run: its size in percent of his week, and what he will see or be able to do for it. A run whose honest
    answer is "nothing he would notice" is put to him first.
  - Both meters are read before and after every run and the change is reported in percent of his week, with the rate
    when lanes run side by side. A build gets a budget in percent at its start; passing it is REPORTED with the
    reason, and the work goes on (Adam, 2026-11-17, midday: "Dont stop for budget just keep going and working and
    checking your work until we have the ultimate system built"). What still stops a run for him: a flash, anything
    sent to the glasses, and an install. A build over its planned SIZE no longer stops (Adam, 2026-11-18: "as for the
    stop line, I don't care about that. Absolute size is irrelevant to me (within reason), as long as it has purpose
    and isn't just useless bloat or abstractions that will never realistically be useful"): it is reported with what
    the extra lines are for, and the three tests judge them.
  - The lead's own turns count (measured 2026-11-22: several times an Opus lane's, turn for turn): few turns, small
    context, no status message that carries no decision.
  - Near a reset nothing may be cut off at 100 %: the last starts are sized so that what is running can finish.

**2026-11-27 to 12-02** (§18, `REMINDER.md`)

- **2026-11-27 (§18.3 step 2):** his rule of 11-27: every window as good as Main, no interim form.
- **2026-11-29, the order (§18):** "I still want to get the glasses interface more finished prior to moving on to the
  Bastion OS system entire. I want to get to the state where we can make the full showoff video I planned … and then
  finish the remaining windows/apps for the glasses that are still pending. However, I don't like wasted/redundant
  work, so I also want to reconsider the build plan to ensure we are still building this optimally, and not wasting
  time and tokens on things that will be scrapped/rewritten anyway." That evening: "Yes to everything you
  proposed/recommended." His rulings of that evening (§18.2; ruling 4, on the next firmware build, is replaced by his
  go for C4 below):
  1. S2 and S3 come behind the glasses work. The phone's own screen, the desktop, the TV frame, and the bus pages and
     actions are built after the remaining glasses windows (18.3 step 6), on one description of every window and
     action.
  2. A new window is built glasses-first: once, as a headless core with its glasses presenter, on the kernel's general
     pieces. The other interfaces' presenters are added when those interfaces exist. For the windows still to come
     this replaces "each built once for every interface" (§4, §14.4, §16.5 #3).
  3. Mail, SMS and chat are one Messages window: one conversation per person, a channel per source (`final_form.md`
     §7.2). It takes the places of Mail (#6) and SMS (#7) in `EXPLOSION.md` §20's order, and chat bridges are in it
     (his word of the same day).
  5. A lint rule refuses a new import between the kernel side and the glasses side while K2–K4 run (`final_form.md`
     §13: eight files of `app` import glasses-side packages today, two of `shell` import `app`). (Built: IMP001.)
- **2026-11-30 (`REMINDER.md`):** C4, the one firmware build it selects, has his go (2026-11-30): text rows on every
  window with Scramble on every list, a faster glyph walk and Global Pulse. The firmware clock and the rest of the
  firmware chrome are left out of this build … and are decided with the offline home. The staged APK is the `release`
  variant from now on (his word of 11-30; the change rides with the next release). No release for small changes (his
  word of 11-30): what lands between releases is staged with the next larger one, which is C4's APK (0.87, on `main`).
  [0.87 is on his PC and phone since 2026-12-14: `REMINDER.md`.]
- **2026-12-02 (`REMINDER.md`, Next):** After the flash, by his ruling of 2026-12-02: the remaining animation
  families, Music's visualizers and Pulse → the scrolled bodies' stages S2–S5 (Reader and Tmux scrolling: "essential,
  they must be smooth and responsive") → the consistency pass → his video → the lyrics upgrade and the remaining
  windows.
- **2026-12-14, on the two cleanup plans** (said to the outside reviewer and recorded by its pull request; qualified
  the same day, below): "I read the document for your suggested unbloating/fixes, and I agree."
- **2026-12-14, three choices** among options the lead put to him, in his words:
  - On feature work and the cleanup: "Land P7n, then freeze" — P7n's fix lands first; after it no feature work until
    the code cleanup's steps are done; K5S and P7d wait.
  - On building ahead: "Keep my 11-19 ruling" — building ahead is wanted and lands on `main`; only one build goes onto
    his devices ahead of what he has used (§17.3 item 7 above).
  - On the gate: "Lean, plus vectors and desktop tests" — the lean path with `ConformanceVectorTest` and
    `:desktop:test` (`CLAUDE.md`, Gates).
- **2026-12-14, on the outside review of the documents' pull request** (his own sentence): "treat all that as
  suggestions by an outside observer and go with your own recommendations and experience whereever you disagree."

Also in force: R7, R10, R12; §14.3 items 1, 2 and 4; §14.4's PC-direct Bluetooth, one user, the kitchen TV and
Reminders; §17.2 item 4; §17.3 items 8 and 9. Their full text is at the end of this file.

## The order from here (§18.3; before it §18, §17.3 and §4)

Until a step below reaches them: no new windows, no Feed polish, no popover build outside this plan. Window conversion
resumes after the video.

0. **The cleanup** (his word of 2026-12-14: "Land P7n, then freeze"; its record is `archive/CLEANUP.md`): done. P7n's
   fix (a notice keeps three body lines at the 100 % face, his "3 is good" of 2026-12-12) and all six of the code
   cleanup's steps have landed: the gate's selector, a whole battery between releases and the tests' names; the
   shell's slow test classes on a stepped clock, with two guards in the rig; `Shell.kt` cut into fourteen files by a script; the
   history taken out of the comments of main code; the close, which removed the move tools. The freeze ends with them
   by its own words ("no feature work until the code cleanup's steps are done"), and the order goes on with the items
   below: the C4 flash sitting, K5S and P7d.
1. **The C4 flash sitting.** 0.87, C4's phone side, is on his PC and phone since 2026-12-14 (`REMINDER.md`, with the
   candidate's evidence). Two images stand ready, and which is flashed is his choice at the sitting: the candidate
   (`anim1`, image `7c856db8`, features `0x11fdff`: capability bits 14–16 and 20) and the same plus bit 17, the fall
   Shatter plays on (`anim2`, image `d2424e9e`, features `0x13fdff`; built and read on the PC's host harness, nothing on
   glass). The feature word no host build runs (`0x3fdff`) is closed by the lead's ruling of 2026-12-19: no build
   reports exactly that set and none will, and every one of the 103 vector files that list it also lists `0x11fdff` and
   runs at the candidate (host harness, measured: 376 of 381 files run, 5 not run by design, 0 otherwise). The lists
   for the image after C4 are done for the candidate, and those naming `0x13fdff` (342 files, measured to answer as
   stored at the second image) are on `main`. The clips of the candidate's new effects (the
   new transitions, Trails) and of Music's three own visualizers are
   shot in the simulator and sent to him, and he has watched them (2026-12-18: "I did watch the videos of the
   animations. They are great!"), so the sitting does not wait for a look. Still before the flash, on the PC's side:
   host-only housekeeping on the candidate's branch (the image's bytes unchanged) and the sitting's sheet
   (`private/build087/SITTING-candidate.md`), both done. Then the flash: his in-the-moment go, one lens at a time
   (`FORK.md` §7). After it the image is used with the installed phone and PC builds (text rows at stage 6, Pulse at
   stage 7; stages 6 and 7 armed only on his word); the release from `main` (the new transitions, Trails, the
   visualizers, the scrolled bodies, the phone's reconnect cure) follows his use of the flashed image.
2. **K5S, landed:** Global `Pulse` (stage 7) shows whole swells only and never starts two less than a third of a
   second apart; at 165–178 beats a minute with uneven beats about 1 swell in 13 is left out (rig, measured: 7.4 %).
3. **P7d, landed:** a cached rect's growth stops at a nearer plane's lens boxes. A card closed over its ask: 3,246 /
   4,077 / 4,177 / 4,279 B at 288 / 352 / 416 / 480 (simulator, measured; bound 3,072); the open set: Open, not ordered.
4. **P8** (`POPOVER.md` §8; its condition, "after C4's K3", is met: K3 is in 0.87): P8a and P8b, an ask's rows bound
   on the glasses, are built ahead on `main`; judged on the glasses after the flash, at stage 6.
5. **The remaining animation families** (`MOTION.md` §7; each ends in a simulator clip he sees before its engine code
   is frozen), Music's own visualizers (`MUSIC.md` §14 C) and Pulse. AK1b-2, the Trails twin, AK2a, AK2b (Shatter,
   offered only where the glasses report bits 14 and 17) and Trails on a scrolled document's pan are built, and so are
   Music's own visualizers (Depth spectrum, Rain in tempo, Speaker ring) — ahead of his look at the first visualizers
   on the glasses, on his word of 2026-12-18: "I would build them now, I trust you, and if they are problematic we can
   still revisit them." The fork's stage for bit 17 (PIECES model 3, the fall) is built ahead on a branch of the fork
   of its own; its image is built and read (host harness, measured), and the eleven vectors of the fall and of Shatter,
   filled from it by the fork's runner, are on `main`. It is not part of the candidate image (`0x11fdff`,
   unchanged): it is the second of the two images step 1 names, so it reaches the glasses at the sitting if he
   chooses that image, else with the image after the candidate; until glasses report bit 17,
   Shatter is offered nowhere. What remains of the families is §13's and the rest of §14's (`FIRMWARE.md` §13, §14:
   contract, not built).
6. **The scrolled bodies, S2–S5** (Reader and Tmux; `private/build087/SCR-size.md`), all on `main`: S2, a window's
   scrolled document bound on text rows; S3, a document's figures staged at stage 6, the coarse picture first; S4a,
   Tmux's history bound on text rows; S4b, Tmux's live pane offered as a document and bound on the glasses while the
   pane is quiet (the canvas below stage 6); S5, the scrolled document's ship acts at 352 as four conformance vectors.
   Nothing of this step is left to build ahead; what remains is judged on the glasses at ladder stage 6 after the
   flash. For his eye at stage 6: a notch onto a figure that fits (the glasses draw it), a dense full-page figure (the
   phone's notch, coarse first), the text after a tall figure (bound again), a history's entry read in the journal
   by its gaps — the entry, then `scrollback: … laid out` (the phone draws), then `liststage`'s `staged` (the glasses
   draw) — and Tmux's live pane as a document: 14 lines at 352, the 5 s pace, a busy pane's first notch drawn by the
   phone, and a capture or the PC's lines joining before a notch's report (the pan, a short hold, a jump back, then
   the phone's slide: read from the simulator and the rules).
   What needs the glasses (stage 6, the new transitions, Trails, the visualizers) is judged after the flash; stage 6
   is armed on his word.
7. **The windows' verdict stops** (§18.3 step 4; §16.1's K2–K4, each verdict taken once on glass: K2 Files, Torrents
   with the keyboard; K3 Music with the grants (`DAILY.md`), Tmux, Feed with its polish; K4 Games, `HOLDEM.md` §17.4),
   then **the consistency pass** (`FORK.md` Phase 8).
8. **His video** (`desktop --film`; the choreography is his).
9. **The lyrics upgrade** (`MUSIC.md` §14 D) and **the remaining glasses windows** (§18.3 step 5), his verdicts first:
   Lists (its helper the first station on a general runner), Messages, Notices, Info; FF1 first if he says so; the
   kernel's general pieces cut where a window needs them (`final_form.md` §13).
10. **The system entire** (§18.3 step 6; `final_form.md` §14): S2's interfaces, the Log, the world model, the crew in
    ghost, S3's bus pages and actions, the Voice, the offline home (its purpose, §14.2: what the glasses still do when
    the phone is not there; R8). Each its own spec, size first, his go.

## Suspended work, and what keeps its place

- **Reddit in Feed:** stale since 11-17 (Reddit ended its public RSS feeds 2026-11-13; HTTP 404, measured). His word
  on a replacement, then the change.
- **Music's second half (S1-4 half B)** after his sitting on the first.
- **Owed with other changes:** the rate job for `WindowListShellTest`'s K12S3a; the whole sweep's 46 open rows
  (2026-12-12, `REMINDER.md`, Counts), sorted with the flake list as one batch.
- **Held:** DM-W (`wip/085-dmw`); the one-form rebuild (`OF-spec.md`) shelved.
- **Feed polish** at its verdict stop (`FEED.md` §8.3); `FEED.md` §1's verdicts are never reopened (verdict 15 amended
  by `CONTRACT.md` §14 (a) row 1).
- **Unplaced:** the Reader legacy-offsets dual-write; the icon-quality pass. **Watched:** the left-lens seam residue
  after a handover; the ~20 s seam silent-loss window; the media endpoint logging nothing on success; `slappy`
  offline.
- **Open design:** where system-state detail lives (Info, `EXPLOSION.md` §9; `BASTION.md` T-33); undesigned windows
  inherit Clear Sans; B612 never a default.

## Open, not ordered

- **From the audit of 2026-11-23** (code against a ruled design). His: `Slide frames`, `Slide fill` in Global;
  `DESIGN.md` §6.2's transition-cost rule. The lead's: `Quiet hours` covers only PC-raised notices; Tmux and Torrents
  keys not dimmed while the PC is away (`CONTRACT.md` §12); `CONTRACT.md` §3.1's vocabulary; the moved-book alias; the
  switcher's centre title and 56 px icon; the notice's source icon.
- **Robustness** (§17.4): R-c, a hardware watchdog for the PC (his call); R-e, a usage record for the later agents.
  (R-a, R-b and R-d: the index at the end.)
- **The popover check's open set** (9 cases, 11 lines; `POPOVER.md` §3.9), parked by the lead: at 352 a card's close over
  its ask is about 1,000 B over on one gesture (simulator), modeled inside the 500 ms dismiss target. The cures are new
  mechanisms, about 1.5–2 % of his week: a planned rect cut at a nearer plane's lens boxes, a straddled row's clipped draw.
- **A bound ask:** a shell pin for a bound ask over a canvas that scrolls inside a notch's hold (the compositor's pin
  covers the mechanism; with the next change to the canvas rig); on the glasses, the wait of a notch right after a tick
  in an ask (modeled 0.29 s).
- **Global `Pulse`'s limit of three swells a second as a Settings option** — his word of 2026-12-16: "We'll keep it as
  is for now and see how it looks on the glasses … it may be worthwhile to make it configurable via settings later";
  parked, not ordered.
- **Owed from 0.85:** a row that differs between the eyes and stays (the sign that a cache write was lost on one
  lens: LEFT reports nothing, `FIRMWARE.md` §5.7); Matrix and Scramble judged from sequences; whether a row that
  scrambles or rains the same way each time reads as repetition; Scramble's noise after a row's text changes.
- **His looks owed on built items:** S1-5 and the health view (0.85); Feed's and Tmux's pages; no browser approved yet.
- **His calls, besides `CLAUDE.md`'s:** location "Allow all the time"; the wear-detection switch; a phone-side Silent
  Mode write; rotating the token; the lead's
  calls at §84.2, §80, §79 and S1-3's four at §89.5; the private claude.ai page (§79.8); the TV check; the helper's
  token; the appliances back on the hub; §77.10 items 2–10, §76.10; the Feed tapper; the fork's records to `c1`; which
  alerts are urgent; the phone's old `feed/` folder; from the code cleanup: whether the fast/slow split and the count
  of twenty for a red class still earn their place for tests on a stepped clock, and a schedule for the battery on
  his PC. (§ = `archive/HANDOFF.md`.)

### Owed on glass, and the open reads

Copied from `REMINDER.md` at 3a67f734, text unchanged (§ = `archive/HANDOFF.md`; "item N" of the unmeasured table =
`CLAIMS.md`, last section).

- **Owed on glass from his earlier looks:** his answer to §97.1's question (in very fast scrolling, are the lenses
  a whole row apart, or the same row at different positions); at his next fast-scroll session the phone's `/log`
  pulled early (the late echoes' cause, §98.6, is inferred until a stock message's arrival is read there); C2's
  trial reads (§94–§97): the feel of Main's scroll and tap, fields 16, 33, 34, 37, 38, `tapdrop`, `snapback`, the
  114 and 115 gaps, LEFT's first step on 240 fps video; C1's numbers as he uses the glasses (the 114 gap counts,
  field 33 under a working shell, the round trip's p90) for C2's constants (`FIRMWARE.md` §6.9); of `FORK.md` §7's
  stage-5 checks, a page rebuild and a both-temple long press during a transition are in no record yet (§101.1
  read telemetry 40 and 41; no reset).
- **For his eye on 0.84** (each modeled): Warp and Flip play 3 even steps a half at his Select (they were about 4
  uneven ones); Matrix's drops gather for a few frames, hold one, then fall; in his fastest bursts (about 120 ms
  between notches) Crush's far rows jump about 23 px at each notch — the installed firmware starts every notch
  from the rest before it; at stage 5 the switcher's panel has a black margin of its depth. **Said at 0.83's
  staging for stage 5** (each modeled, none seen on glass): LEFT may lag RIGHT by more than a step; with `Popup ·
  Fade` or `Slide` checked a notice arriving right at a transition's end may cut LEFT's last step or two; Encode's
  boxes are black on light backgrounds, text in a face the glasses do not hold and the default clock's bars do not
  scramble, an Encode Select's first image comes about 69 ms later on a dense page; the period clamp (600 or 800 ms
  at 4 frames plays 500; 800 at 6 plays 750; 225 at 16 plays 250) and the Frames row showing the set count where a
  dense page plays fewer; Slide and Fall at 5 frames against Depth's 6, Fall's overshoot, the band travelling 64 px
  while rows travel 32; Warp, Flip and Explode centred on the larger height; a notice arriving within about 2 s
  after a fast burst can still double-move Main.

**Open reads, by the old item numbers** (cited elsewhere). **1** the status cell (§69): his eye on legibility at 140 px;
the first real notice. **2** page staging's second read (§66.1): arm PRESENTED (`probe:flags=0x8005`, his word; in
force 0x4), open a book, read `stage`, `count`, `page staging:`, the notch WAIT by shape, the worker µs of a staged notch,
the atlas churn; his eye: a notch that lands whole, no stale rows, no lens disagreement. **3** T2 (§79.5 read part of
it): the ack curve on 2M over a painted workday; cacheMiss (exit `proof` at zero); battery %/h on 2M against 7.4–7.8
(0.64: 8.0); in-case reboots against §65 (none in 25.3 days); **the §62.7 retention check** (into the case a minute and
out: is the first frame whole?). **10** rest mode (§75.4; read §74 first): build 2 waits on build 1's reads and **the
timed rest hour** (his; `DAILY.md`); `DESIGN.md` §0's "wear / unwear not wanted" carries the rest-mode exception of his
09-21 ruling — his to confirm. **12** the estimator's edges (65 / 35 ms/KB) held for days of regime notes; his eye on a
Reader page. **13** a Silent Mode the phone was never told of (§73 addendum, `CLAIMS.md`): on this build it can go
unreported (I); open: (a) the first press after the case at home; (b) why the push was missing (§74 A2; a probe, his
word); (c) a second cue — not built (§79.7); 0.66's `cue` notes read field 14 in unasked blocks and every sid-0x0d frame
while silent. (d) The slow link outside is CLOSED (§75.1). Closed: 4, 5–7, 9 (→ C1's and W's riders), 11. **Without
him:** the seam race (`SeamSessionTest.kt:82`); the RTC getter; the TinyFrame role byte; a capture with the ring asleep.
Parked: temple bursts (§54.8).

## Sizes (§16.2, §17.5, §18.4)

Units are weighted usage (per million tokens: cache reads 0.1, cache writes 1.25, output 5); measured 2026-12-01:
about $20 of Opus lane work is 1 % of his week (6.4–6.7 units a point, all models; `archive/HANDOFF.md`). [It replaces
the figure of 11-29, about 17 Opus units a point.] The old rows (K1–K4 165–440, S3 110–290 …) are §16.2 at 3a67f734.
Each run's size is said first, in percent of his week with what he will see for it (§17.6 above); the last two steps
are sized at their own specs, each with his go.

## Also in force, word for word

Copied unchanged from `REPLAN.md` at 3a67f734 (2026-12-14), because they are rulings still in force. Section
numbers and file pointers inside them are as they stood then. A bracketed note marks a sentence replaced since, or
an as-built sentence left out, with what replaced it and when.

**R7, R10, R12** (§11 and §14.1, 2026-11-12):

| ruling | text |
|---|---|
| R7 | Phase 5 (firmware-drawn cells, the silent clock): measure first — a day's chrome-only flushes from 0.65's journal, a silent hour without minute flushes — and build only what pays [his answer: yes. Measured since: a firmware clock would save one small flush a minute on the silent page and nothing else; the chrome is out of C4 and decided with the offline home, his go of 2026-11-30] |
| R10 | Music is wanted on any or all outputs: the PC's own (a TV and a soundbar), a pair of Bluetooth speakers, the phone and whatever it is connected to (earbuds, other devices). The kitchen TV is mounted portrait and has no audio of its own. A voice device comes back later, only once he has customized it |
| R12 | the battery: **no limit.** "By default the system should be as nice as possible, but have various settings for power saving in case the default uses too much to get through a day." The usage figure was not answered; each step is still sized and put to him first |

**§14.3 items 1, 2 and 4** (2026-11-12, ~21:00):

1. **The phone keeps a working copy** — it runs the same windows, draws the glasses itself as today and follows
   the PC's record. Not a relay with the PC composing every frame (`--transport remote`, the arrangement his
   2026-08-31 correction retired). One mode: out of reach means the PC has not confirmed yet.
2. **Away from home with the PC out of reach:** Reader works fully (the whole shelf is kept on the phone — 73
   books, 50 MB); Music plays what is on the phone (the prefetched tracks, and playlists he pins); Main,
   Settings, Games and the phone's notifications work fully; Files, Torrents, Tmux and Feed show their last
   state with its age; changes made meanwhile go to the PC on return. His addition: when the tracks on the
   phone run out and home is still out of reach, Music goes to Spotify on the phone if the phone has internet —
   which is what is built (`PlayerCore.libraryStalled`; `MUSIC.md` verdicts 3, 20, 25; the way back is
   deliberate) and is carried over unchanged.
4. **Audio: one output at a time, chosen and moved.** "I will never intentionally output music to two sources
   at the same time in sync" — nothing is built to keep two outputs in step. Two players: the PC's own output,
   and the phone with whatever it is connected to (earbuds; the room speakers over its Bluetooth, which works
   today because Damage does not care where the phone sends its audio).

**§14.4** (2026-11-12, ~21:50):

- **PC-direct BLE is a manual choice, never automatic.** The PC's Bluetooth is switched off on purpose: it kept
  connecting to the glasses again and again, and he almost never drives them from the PC. "I want the option to
  drive glasses from PC directly, but I don't want it automatic." This replaces `HANDOFF.md` §19.1's rule 4.
  [An as-built sentence on the service's standby is left out: since build W the PC never takes the glasses on its
  own (`StandbyPolicy.kt`; `IMPLEMENTATION.md`).]
- **One user.** Only Adam uses any interface or the bus network. A new device on the bus network is still
  approved once from a trusted interface (the lead's recommendation, not objected to).
- **The kitchen TV's job:** "a big infodump" — a dashboard of every bus system, the four camera feeds, graphs
  (energy use; the PC's load, usage and temperatures), and **reminders front and centre**: things to buy,
  things to do, calendar events.
- **(~22:10) Reminders — things to buy, things to do, calendar events — do not exist anywhere yet and are created in
  Damage:** designed in step A so the TV keeps their place front and centre, **built as the first new window**, once
  for every interface. [Replaced 2026-11-29 by rulings 2 and 3: the window is Lists, built glasses-first after the
  video, its helper the first station on a general runner — The order from here, step 9.] He wants an always-on Claude
  Code session on the PC (stream-json) that keeps the lists populated and current, connected later to the voice
  system, which will run on the PC's own speech-to-text and text-to-speech stack (two earlier projects of his hold it;
  read in step A, read-only). The lead's design notes, for step A's sheet and not yet ruled: the lists live in
  Damage's state on the PC and the session edits them through a narrow set of operations, so the window works whenever
  the session is not available; the session wakes on his input and on a schedule rather than running in a loop;
  anything it asks of the bus goes through the same guarded path as a tap. `POPOVER.md`'s Claude path is the precedent
  to read.

**§17.2 item 4** (2026-11-17):

4. **The app layer's process is lean** (`CLAUDE.md`, protocol item 7): one review pass, the three tests, no mutation
   lists, removal as welcome as addition. A build over its planned size says so, with what the extra lines are for, and goes on (Adam, 2026-11-18:
   absolute size is irrelevant within reason as long as it has purpose); the three tests judge the lines, not their count.

**§17.3 items 8 and 9** (2026-11-19 and 11-22):

8. **The animation plan, ruled by Adam on 2026-11-19** (`MOTION.md` §7; "Let's set this one in stone!"): five tiers
   (Scroll, Select, Close/Back, Lock Screen, Popups), each with None and its own length and frames; one Scroll effect
   per app, no randomness; checkbox-random elsewhere; a transition always plays in full; Select is a full-screen
   transition; the switcher a wheel or gear. It is built with the motion kit's shell part (item 6's K1): first what
   today's engine draws, then ONE firmware build and flash for Scramble/Encode, Matrix, Explode, Warp, sideways
   scaling and the list's ring cursor [carried out: C3, on his glasses since 2026-11-20]. Polish by his word ("none of
   it is super critical"): it does not jump the order.

9. **Music's motion update, asked by Adam on 2026-11-22** (`MUSIC.md` §14): the progress bar and timer, the
   visualizers and the lyrics become programs the glasses play on their own clock, sent ahead of the playhead; new
   visualizers; lyric effects by the line and by the word; a Global beat pulse. Its place: Music's turn in the kit
   (§16.1's K3), after S1-4's first half is merged; on his word of 2026-11-24 the bar with its timer and Scope
   (stages L and S) were built ahead of it. The PC's precompute (strips, the beat schedule, word times) depends on
   no device and may be built ahead (item 7). Its one firmware item, the pulse's brightness schedule, rides the next
   firmware build beside `FIRMWARE.md` §8.1's chrome [the chrome is out of C4 (his go of 2026-11-30); the pulse is in
   it as Global `Pulse`, stage 7], with that build's design pass and his go for the flash; the
   timer's digits need none. It does not jump the order.

## Old § → where it is now

For the sections other files cite whose content has left this file; the text of each is at 3a67f734.

- §1 Where Damage is going: Where it is going, above; `final_form.md`.
- §2 (F1–F3) and §3, the findings that led to the re-plan: at 3a67f734 only; `CONTRACT.md` is what was built on them.
- §4 The re-plan (steps A–G): The order from here; step A's sheet is §15 (below); step G is steps 7 and 10.
- §5 Flashes: the fork's builds C1–C4 (`FORK.md`; the installed one: `REMINDER.md`).
- §6 The interfaces: `INTERFACES.md`; `final_form.md` §14.
- §7 The bus system: `BASTION.md`; `final_form.md`.
- §11 Rulings asked (R1–R13): Adam's rulings in force; R7, R10, R12 under Also in force.
- §14.3 item 5 (the priority of 11-12): carried out; item 9 (the alert watcher, "yes to all"): built in W
  (`IMPLEMENTATION.md`; its design `BASTION.md`).
- §14.2 What the rulings changed in the documents: each document carries it (Music's state on the PC: `MUSIC.md`,
  `CONTRACT.md` §2.7); the offline home's purpose: step 10.
- §15 The first refinery sheet (ruled 2026-11-13, §15.1 above), row by row:
  - A1 listener reach: `CONTRACT.md` §10 item 9; `BASTION.md` F9.
  - A2 device levels: `INTERFACES.md` §4, §5; `CONTRACT.md` §10.
  - A3 the TV's level: `final_form.md` §8.1; `BASTION.md` §3.
  - B1 side by side: `INTERFACES.md` W-03. B2 "send to": W-10; `BASTION.md` T-32. B3 a notice dismissed once:
    `CONTRACT.md` §7.2. B4 Tmux in a browser: `INTERFACES.md` W-32; `TMUX.md`. B5 Feed's link, no video: W-48;
    `FEED.md` §1 verdict 14.
  - C1 the TV check: `BASTION.md` §2, §11. C2 the TV with the bus step: `BASTION.md` §3 (T-16). C3 takeovers:
    `BASTION.md` T-25, T-26.
  - D1 action tiers: `BASTION.md` B-24, B-25. D2 cameras: B-16. D3 graph history: B-08. D4 alert severity:
    `CONTRACT.md` §7.3.
  - E1 lists: `REMINDERS.md` L-02. E2 what the helper does without asking: `REMINDERS.md` §2.3, §2.5. E3 its wakes and
    model: H-05, H-15 (Opus at medium, never Haiku: §15.1 above). E4 its login: H-14.
- §16 The sized build plan: carried out or replaced; what is left is The order from here, steps 5–10.
- §16.1 The builds in order: K1 and S1-1 to S1-5 are built (`IMPLEMENTATION.md`); K2–K4's verdict stops are step 7.
- §17.4 R-a, a supervisor for every "until a restart" state: the shell loop's (`LoopWatch`) and the Files job slot's
  (`FilesJobs.supervise`) are built (`IMPLEMENTATION.md`); R-b, the health view: `IMPLEMENTATION.md`, "The health
  view"; R-d, the core kept apart from heavy work: the `claude-work` group for build work (`DAILY.md`), the agents in
  `final_form.md`. R-c and R-e: Open, not ordered.
- §18.2 ruling 4 (the next firmware build): replaced by his go for C4, 2026-11-30 (rulings in force).
