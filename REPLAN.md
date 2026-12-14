# REPLAN.md — the order of work

Rewritten 2026-12-14 as one current plan; section numbers cited elsewhere (§1–§18) refer to the version at commit 3a67f734.

**Context for the reader.** Planning for display-rendering and user-interface work on Adam's own G2 glasses (firmware
he installed with the published patch method), phone, PC and home network. State today: `REMINDER.md`.

## Where it is going

The PC is the system: it owns every window's state and serves every surface; the phone keeps a working copy and
bridges to the glasses away from home. First the glasses interface, to the state of his showoff video; then the
remaining glasses windows; then the system entire (the other interfaces, the Log, the world model, the agents, the bus
system, the voice) on one description of every window and action. The end state: `final_form.md`.

## Adam's rulings in force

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
- **§14.3:** Reach: his tailnet and the bus network only. Never the public internet. · R9 agreed: one web interface
  for the browser, the TV and the phone app; XFCE as a panel item, notifications, shortcuts and that interface in a
  window. · (amended by rulings 2 and 3 of 2026-11-29) R13: "For now, yes" — new windows after, in his recorded order.
  · The PC is always on. A nightly copy of its state goes to `/mnt/lilhomie`.
- **§14.4, Home Assistant's own configuration:** guarded actions need their time limits there. The lead writes those
  scripts as files; he reviews and applies them. Nothing in this project writes to Home Assistant.

**2026-11-13** (§15.1)

- **The first refinery sheet:** "Yes to all your recommendations except one... Never Haiku. That model sucks. Opus at
  Medium effort is the lowest I'd go for anything." All nineteen rows are ruled as recommended, with one change: E3,
  the helper's model: Claude Opus at medium effort, never Haiku. (The rows: §15 at 3a67f734; the design documents'
  Decisions sections.)
- **The hub's token:** "Just use the tokens in the credentials file in the van/bus directory, no need for a new one"
- **Proportion:** "Again this system is just me. Nobody else has access to my network or PC" — the access rules of
  rows A1 to A3 are built in their leanest form.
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
  and reviewed ahead on its own branch.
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
- **2026-12-02 (`REMINDER.md`, Next):** After the flash, by his ruling of 2026-12-02: the remaining animation
  families, Music's visualizers and Pulse → the scrolled bodies' stages S2–S5 (Reader and Tmux scrolling: "essential,
  they must be smooth and responsive") → the consistency pass → his video → the lyrics upgrade and the remaining
  windows.
- **2026-12-14, on the two cleanup plans:** "I read the document for your suggested unbloating/fixes, and I agree."

Also in force, worded at 3a67f734 and held where the work reads them: R7 (`FORK.md`); §14.3 #1, #2, #4, R10, R12
(`CONTRACT.md`, `MUSIC.md`, `MOTION.md`); §14.4's PC-direct Bluetooth and one user, §17.2 item 4 (`CLAUDE.md`);
§14.4's TV and Reminders (`BASTION.md`, `REMINDERS.md`); §17.3 items 8, 9 (`MOTION.md` §7, `MUSIC.md` §14).

## The order from here

Until a step below reaches them: no new windows, no Feed polish, no popover build outside this plan. Window conversion
resumes after the video.

0. **The cleanup** (2026-12-14): this documents pass, then the code cleanup — a gate script, flags for repeated log
   lines, simulated time in tests, the comment cleanup (the init script's old-standby comment with it), and the splits
   of `Shell.kt` and the transport. No new features while it runs.
1. **C4 to his devices.** On his word: stage 0.87 (the `release` APK) and deploy the PC; whether the popover stages
   since 0.87 ride along is his (`POPOVER.md` §8, his verdict 7). Before the flash: the feature word no host build on
   hand runs (`0x3fdff`) and the lists for the image after C4. Then the flash: his in-the-moment go, one lens at a
   time (`FORK.md` §7); stages 6 and 7 armed only on his word.
2. **K5S:** Global `Pulse` (stage 7) can place two swells 263–291 ms apart at a hand-over between stretches of beats
   (measured on the simulator, `private/build087/MUS-V1cH-built.md`); cured before stage 7 is armed.
3. **P7d:** the popover check's open set (simulator, contract 2): a card closed over the ask it came from 4,188 /
   5,890 / 6,132 / 6,362 B at 288 / 352 / 416 / 480 (bound 3,072; its open at 416 and 480 over too, 1,040 / 1,070), a
   text card's open 1,040 / 1,070 B and a long deck's 1,068 / 1,145 at 416 / 480 (bound 1,024), Files' card's own
   first flush 1,035 B at 480 — 9 cases. Design pass first.
4. **After the flash:** P8 (`POPOVER.md` §8).
5. **The remaining animation families** (`MOTION.md` §7; each ends in a simulator clip he sees before its engine code
   is frozen), Music's own visualizers (`MUSIC.md` §14 C) and Pulse.
6. **The scrolled bodies, S2–S5** (Reader and Tmux; `private/build087/SCR-size.md`).
7. **The windows' verdict stops** (§16.1's K2–K4: Files, Torrents; Music, Tmux, Feed with its polish; Games), then
   **the consistency pass** (`FORK.md` Phase 8).
8. **His video** (`desktop --film`; the choreography is his).
9. **The lyrics upgrade** (`MUSIC.md` §14 B) and **the remaining glasses windows**, his verdicts first: Lists (its
   helper the first station on a general runner), Messages, Notices, Info; FF1 first if he says so; the kernel's
   general pieces cut where a window needs them (`final_form.md` §13).
10. **The system entire** (`final_form.md` §14): S2's interfaces, the Log, the world model, the crew in ghost, S3's
    bus pages and actions, the Voice, the offline home. Each its own spec, size first, his go.

## Suspended work, and what keeps its place

- **Reddit in Feed:** stale since 11-17 (Reddit ended its public RSS feeds 2026-11-13; HTTP 404, measured). His word
  on a replacement, then the change.
- **Music's second half (S1-4 half B)** after his sitting on the first.
- **Owed with other changes:** the rate job for `WindowListShellTest`'s K12S3a.
- **Held:** DM-W (`wip/085-dmw`); the one-form rebuild (`OF-spec.md`) shelved.
- **Feed polish** at its verdict stop (`FEED.md` §8.3); `FEED.md` §1's verdicts are never reopened.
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
- **His calls, besides `CLAUDE.md`'s:** location "Allow all the time"; the wear-detection switch; a phone-side Silent
  Mode write; rotating the token; the three firmware calls at their flashes (`FIRMWARE.md`, above §5); the lead's
  calls at §84.2, §80, §79 and S1-3's four at §89.5; the private claude.ai page (§79.8); the TV check; the helper's
  token; the appliances back on the hub; §77.10 items 2–10, §76.10; the Feed tapper; the fork's records to `c1`; which
  alerts are urgent; the phone's old `feed/` folder. (§ = `archive/HANDOFF.md`.)
- **Reads owed on glass**, and the open reads by their old item numbers (1, 2, 3, 10, 12, 13, and those without him):
  listed in `REMINDER.md` at 3a67f734 (Where we are; Next).

## Sizes

Units are weighted usage (per million tokens: cache reads 0.1, cache writes 1.25, output 5); about 17 Opus units are
1 % of his week. The old rows (K1–K4 165–440, S3 110–290 …) are §16.2 at 3a67f734. Each run's size is said first, in
percent of his week with what he will see for it (§17.6 above); the last two steps are sized at their own specs, each
with his go.
