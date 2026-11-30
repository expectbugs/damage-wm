# final_form.md — Bastion OS: the end state this project is built towards

**Context for the reader.** Damage is a personal window manager Adam wrote for his own Even Realities G2 glasses, on
firmware he installed with the published patch method; it runs on his own phone, PC and home network. This file says
where the whole project is going: one home system for one person — the same windows on more screens, his own
home-automation hub read and asked to act through capped and confirmed actions, his own mail, messages and calls on
his own accounts, and language models that keep his lists, watch his gauges and act inside limits he sets. It is
design work on user interfaces, records, schedules and automation rules for hardware and accounts he owns. It builds
nothing and touches no device. Plain wording throughout (`CLAUDE.md`).

**What this file is.** The design Adam and the lead worked out on 2026-11-29, written down the same day on his word:
"I love it! I think this design is perfect! Please write this up, in full, every final detail … so future sessions
know exactly what we are building towards." It holds the plan, not the conversation: what he approved, his rulings,
and — where the talk only named a mechanism — the lead's working-out of it (the schema outlines of §2.5, the
Runner's rules of §4.7, the station levels of §4.2), which follows the approved design and is his to change.
**It wins on WHERE THE SYSTEM IS GOING.** It changes no
order of work (`REPLAN.md`), no rule (`CLAUDE.md`), no part of the app contract (`CONTRACT.md`) and no interface's
own design (`DESIGN.md` is the glasses'). A build of any part still gets its own spec, its size said first and his
go, and the three tests of `CLAUDE.md` ("What is worth building") judge every piece of it. Nothing here is built
unless `REMINDER.md` says so.

**Grades, and what is left out.** A figure is *measured* (with where), *modeled* (the lead's arithmetic), *read* (a
document or a product page, with the date) or *to be tried* (nobody has run it on his hardware). The repository is
public, so this file names kinds of things only; what is specific to his home (which devices, their names and
places, his numbers, the findings owed on his hub) is in the private annex `private/final_form-annex.md`, and the
three cited packs the design was written from are `private/swarm/aria2-pack.md`, `bus-pack.md` and `damage-pack.md`.
The private files are on his PC only; this file is written to stand without them.

**Sections.** 0 his words · 1 the design in one page · 2 organization: kernel, modules, data · 3 the world model ·
4 the crew · 5 autonomy · 6 senses and hands · 7 apps · 8 faces · 9 the Bastion phone · 10 two walkthroughs, and more
of what it does · 11 the budget · 12 from the old assistant · 13 today's code against this · 14 the route · 15 open
with him · 16 his alone, and never.

## 0. His words

### 0.1 The brief (2026-11-29)

- **The ask.** His scrapped project `aria2` "was intended to become basically the ultimate swarm-style AI system";
  Damage is "a sort of everything-system that runs my home (a converted bus) with multiple interfaces". "… help me
  design the ultimate end-stage of DamageWM's eventual intended AI swarm systems. I want the best end result
  possible … take anything from aria2 that is worth keeping, and improve it a lot until we have the ultimate design."
- **Cost.** "Cost is irrelevant. Once built, I'll have the full $200 subscription plus the $200 monthly API credits
  available for this, and won't need them for building this because it's built already. The priority is maximum
  usefulness, not cost."
- **Scope.** "The scope is basically everything possible … I want this system to be my full everything system, from
  email and SMS and phone calls to music and games and grocery tracking and supply tracking and upkeep and
  maintenance tracking and awareness and more. The full Monty." One context window cannot hold that, "hence the
  swarm/specialist idea, though if you have better ideas that would be more useful and effective and awesome please
  include them."
- **Autonomy.** "combine everything I use into one system, and also make it very autonomous. Including stuff like
  the cameras catching someone knocking while I'm at work and the system acting appropriately in response, etc.
  eventually it should know when I'm likely to run out of coffee and automatically add that to the correct list".
- **The aim.** "the most awesome Bastion System known to man (but actually still buildable in reality)".
- **Organization.** "carefully consider, in every aspect and form and feature, the best overall organization of the
  system and all its parts. It might be best to keep it very modular, so it can be cleanly implemented, upgraded,
  fixed, tweaked, etc."
- **The name, and the place of the glasses.** "DamageWM on the glasses is just one interface, not the whole system,
  the system itself will probably be called Bastion OS or something". "Bastion OS" is the working name until he
  settles it; "Bastion" is the working name of its one voice.

### 0.2 His six rulings (2026-11-29; the lead's question, then his words)

| # | the question put to him | his ruling |
|---|---|---|
| 1 | May a model act inside a play's envelope, the free and bounded classes without asking? (§5) | "Yes." |
| 2 | Does the crew speak outward under its own name, and as him only on his tap? | "No, the entire bus system, Bastion OS, or whatever, speaks with one coherent voice, as if it's one super intelligent do-everything mega AI, even if it runs differently under the hood. However, it can speak as me when I specifically ask it to." |
| 3 | May a play ever spend money under a cap; a read-only card feed? | "Yes, eventually, after serious testing." |
| 4 | Calls: an answering service first, outbound calls later — wanted at all? | "Yes and yes, I bought a Google Pixel 7 just for Bastion, so it can have its own number also, and so that it also has a backup link in case [the home's two internet links] both go down." |
| 5 | Indoor cameras as sensors, and a small always-on box for the brain? | "Yes and eventually yes." |
| 6 | Does "everything" reopen the 2026-09-01 axe list? | "Yes, as mentioned above." (§0.3) |

Ruled in the same message: "Chat bridges will be going back in, even on glasses." And a fact for the design: "The TV
is not touch screen, so that can only be affected by voice interface or phone or glasses or tablet etc, not direct
input to the TV. Unless you have a good suggestion for something to buy or build for that purpose." (§8.2)

### 0.3 A ruling has a scope

His words: "Stuff like the 'axe list' and other limitations/rejections you read from the DamageWM pages were meant
specifically for the glasses interface, not the system entire. I axed stuff from the older G2CC system that seemed
redundant or less useful on my glasses specifically, as it was built back then. For the system entire, I am
reconsidering everything, to maximize usefulness, so nothing is off the table quite yet. Feel free to suggest
awesome forms of things that were skipped or left out in previous docs." And: "rulings and decisions meant for the
specific DamageWM interfaces are not necessarily global."

So every ruling is read with its scope:
- **Global:** the three absolute rules, the three tests, security in proportion, what is his alone (§16).
- **One face:** `DESIGN.md` and its §0, `MOTION.md` §7, `POPOVER.md`'s verdicts and the window verdicts of
  `EXPLOSION.md` §20 are the glasses'. There an old verdict stands until he reopens it (chat bridges: reopened).
- **One app:** a window's own verdicts (`MUSIC.md` §1, `FEED.md` §1, `TORRENTS.md` §1 …).
- For the whole system, a thing an older document left out is an open question brought to him in its best form
  (§7.2), never a closed door.

What the day's rulings change in older text (the lead's reading; the later statement wins, the older text is not
rewritten):
- "A model never switches anything on the bus nor words a confirm" (`REPLAN.md` §7 and §14.4, `CONTRACT.md` §4.3,
  `REMINDERS.md` H-19) is now: a model may choose a play; a free or bounded play runs without asking (a bounded one
  after its ghost period), a guarded one waits for his tap until he promotes it, and nothing in the Never class is
  offered at all (§5). The bus action tiers of `REPLAN.md` §15 D1 map onto the classes action by action, with him;
  tier C is Never.
- "No model call in the firing path" (`REMINDERS.md` L-45) stays whole for protective paths and timed deliveries
  (§5.6). A play is a new kind of thing, where a model does choose.
- The end named in `REPLAN.md` §1 and `CLAUDE.md` (four more interfaces, a bus control system, then new windows, and
  later agents) is this file's end seen from 2026-11-12: all of it is inside this design.

## 1. The design in one page

Not a swarm. More minds do not fix the limit of one context window; memory does. So the centre of the design is what
the minds share, and a specialist is a named context pack, not a process that talks to its peers. No mind debates
another and none judges another's prose; where independence is needed, two separate runs must agree (§5.2).

- **One world model.** Five shapes hold everything known: the Log, Gauges, Threads, Pages and Standing Orders (§3).
- **A crew over it.** One always-on mind, the Watch; about a dozen stations, each with its own pages, gauges, tools
  and plays; readers with no tools for text that comes from outside; a night shift; a weekly Council (§4). Stations
  never talk to each other. They work through the record.
- **One voice.** Whatever runs underneath, he and everyone else meet one persona (§4.5).
- **Autonomy inside envelopes.** Each kind of situation has a playbook. A model judges the situation and picks a
  play; the door enforces the play's limits whatever the model thinks (§5).
- **Constant sensing, reflexes in code.** Senses write everything to the Log all the time at no model cost. Rules,
  detectors and forecasts are code. Protective paths never wait for a model or for a budget.
- **A small kernel and modules.** Parts meet only in the kernel, so any one of them can be built, replaced, repaired
  or removed alone (§2).
- **Many faces.** The glasses (DamageWM), the phone, the kitchen TV, any browser, the desktop, voice, buttons; and
  outward the door, the phone line, mail. Each face has its own design rules and none owns state (§8).

What keeps it honest (each is a mechanism, not an intention):
1. **One door.** Every action by anyone goes through it and is recorded with who and when.
2. **A claim cites its rows.** A mind's statement that something happened or was done carries the ids of the rows
   that show it; code refuses one that does not. No model judges another model's prose, and no pattern is matched
   over prose to decide what happened.
3. **Numbers are filled in by code.** A mind writes a reference to a fact row; code puts in the value and its age,
   or refuses.
4. **Every forecast is scored.** A prediction is a row that code settles later; a station's standing is its record.
5. **Every rule proposal comes with its replay:** what it would have done over the last thirty days, case by case.
   The same replay shows a rule that can never fire.
6. **Text from outside is data,** never an instruction (§5.5).
7. **Ghost before trust.** Every play, every new station and every new automatic rule starts as "would have done"
   lines he can read.
8. **Protective paths are code.** A model can add to an alert; it cannot hold one back.
9. **Silence is the default.** A run that found nothing he needs says nothing.
10. **It keeps running or comes back by itself** (`CLAUDE.md`, "Robust means"); a state only a manual restart clears
    is a defect here too.

## 2. Organization: a kernel, six kinds of module, and data

### 2.1 The kernel

No domain, no interface and no model lives in it.

| part | what it is | what exists today (`private/swarm/damage-pack.md` §3) |
|---|---|---|
| **Record** | the current state: every item with its value, who set it and when; the latest real input wins | `~/.damage/record.json` behind `AppHost` (`CONTRACT.md` §2) |
| **Log** | everything that happened, in one history a query can read (§3.1) | split: the op log, the PC's journal, the phone's journal; nothing serves history |
| **Door** | the one way to act: actors, classes, caps, undo, evidence ids (§5) | `AppHost.act(op, gate, reply)` with levels view · control · full; no agent actor, no class, no `inverse` |
| **Registry** | every module's manifest: one description of what exists and what can be done | a `desc/…` scope per window, each with its own action shape; no single list |
| **Clock** | schedules and occurrences: timed deliveries, deferred work, wakes (§2.5) | none: each feature paces its own loop |
| **Supervisor** | health lines, restarts, the governor of money and attention (§4.7), the pause row | the health record (`IMPLEMENTATION.md`, "The health view"), the service's respawn; no governor |

### 2.2 The modules, one contract per kind

- **Senses** emit typed events with the source's time, and never act. Each says its own health in the contract's
  `value` shape (live · stale · last known, since when, why): a value that stops updating goes stale by its age and
  never stays "available". Ingestion is atomic and idempotent (the same event twice is one row).
- **Hands** register actions (id, class, caps, inverse) and run one only when the Door grants it. A hand reports
  what happened in five words: pending · delivered · failed · partial · **unverified** — the honest state where a
  surface gives no confirmation, and never read as consent or as done.
- **Reflexes** are rules, detectors and the gauge forecaster: deterministic code over the Log. A rule is data, kept
  with its replay. The protective ones never wait for a model, a budget or a quiet hour meant for chatter. The first
  ones: the alert watcher as built, then forecasts beside it — days until the fresh tank reaches its line, days
  until a waste tank needs emptying, hours of battery runway when outside power is lost, freeze risk — and the
  detection of a controller that restarted with its outputs off.
- **Apps** are headless cores: state on the Record, actions through the Door, a description in the Registry, no
  drawing code. A window on the glasses is a face's presenter of an app (`CONTRACT.md` §11 began this split).
- **Faces** present what the Registry describes, each in its own way, and turn input into Door calls. A face holds
  no state of record (a working copy at most) and has its own design contract (§8).
- **Minds** are the Watch, the stations, the readers, the night shift and the Council (§4): packs run by one Runner.
  At the Door a mind is an actor like any other, with its own limits.
- **The Voice** is the one module that may address him or anyone outside (§4.5). Stations hand it content.

### 2.3 Data, not code

Standing Orders, playbooks, rules, gauge definitions, packs and Pages are files in a private versioned store: every
change is a diff with an author (him, a station, the lead) and can be reverted. Changing how the system behaves is
mostly an edit there, proposed on the sheet (§4.6) and ruled by him. Nothing of his home goes into the public
repository.

### 2.4 Six rules that keep it modular

1. Modules meet only in the kernel: events in, actions through the Door. No module imports another.
2. Take any module out and the rest runs; what it fed goes stale with its age and a health line.
3. One versioned schema each for event, action, description, notice and ask, gauge, thread, page, play, standing
   order, run and forecast (§2.5).
4. Every ruling has a scope: global, one face, one app or one station (§0.3).
5. Every module brings its manifest, its Settings category, its health line and its replays. Because the Log holds
   everything, a module is tested by playing last week through it; a change to a pack must still pass the situations
   he has ruled on (the minds' conformance set, as the firmware has its vectors).
6. Build boundaries enforce it: separate build modules and a lint rule of RO001's kind. Other languages (speech,
   vision, the old assistant's Python helpers) run as supervised sidecars behind the same local contract;
   `DESIGN.md` §10 still binds the shell.

### 2.5 The schemas, in outline

- **event** — id, source module, kind, the source's time, arrival time, a typed body, quality.
- **action** — id, label, target kinds, typed parameters, **class** (free · bounded · guarded · never), **caps** (per
  day, duration, amount), **inverse** (the action that undoes it, or none), the evidence it requires. One use of it
  is an **op**: actor, action, targets, parameters, result, the time of the input; answered sent · seen · refused
  with a reason (`CONTRACT.md` §4.4), then its delivery state (§2.2).
- **description** — `CONTRACT.md` §3's vocabulary, one shape for every app, actions included.
- **notice and ask** — source, thread, body, urgency, state (raised · read · dismissed · answered). A notice may
  carry actions (Talk · Light · Ignore). An ask carries options and reports the answer to its owner; a sheet is a
  batch of asks with recommended answers. An unanswered ask waits and never defaults on a clock. The glasses'
  popover family (`POPOVER.md`: menu · notice · confirm · peek · deck · ask) is that face's form of these, and the
  contract's `question` kind (`CONTRACT.md` §3) is the ask's first written form.
- **timed delivery** (the Clock) — fire time, face, the content frozen when it was composed, one plain line of
  intent (so it can be found and cancelled in words), status, what replaced it. It fires with no model. **Deferred
  work** is a row with one runner at a time; a wait ends in an explicit "not observed", never in silence; what was
  missed while down runs once, late, and says so ("may repeat" over a miss, `REMINDERS.md` L-06, L-44, L-47).
- **gauge, thread, page, standing order** — §3. **play, run, forecast** — §5 and §4.7.

### 2.6 Where it runs

- **The PC is the system** (`REPLAN.md` §14.1 R3): the kernel, the apps, the reflexes, the Runner, the Log.
- **His phone** drives the glasses, is a face, a sense and a hand, and carries a working copy for when the PC is out
  of reach (`CONTRACT.md` §2.5).
- **The Bastion phone** is the system's own number, second link and on-board witness (§9).
- **The hub** keeps the time limits and interlocks of every home action in its own scripts, which he reviews and
  applies (`REPLAN.md` §14.4); a hand calls a script by name and nothing else.
- **A witness outside:** the PC checks in each minute with a small service off the premises, and silence sends him a
  text. The PC and the hub share one supply, so neither can report that it stopped.
- **Later, a small always-on box** for the kernel and the Watch, with the tower as the GPU's muscle (ruling 5). The
  PC is not up on travel days. The module boundary is what makes that move cheap.
- **What a model needs, the system must survive without:** every model run leans on the link and on Anthropic's
  service. Reflexes, protective paths, timed deliveries and the phone's working copy work with neither.

## 3. The world model: five shapes for everything

### 3.1 The Log

One history: every sense's events; every op through the Door with its actor; every notice and what he did with it;
what he opens, acts on and dismisses, on which face and when (`REPLAN.md` §17.4 R-e); every run of a mind (its
pack's hash, model, effort, cost, its outputs and the rows each output cites); every forecast and how it settled.
Minds read it with read-only SQL — their main sense. Full-text search first, a vector index where a question needs
one, no graph database until a named question needs it. A result too long to hand over raises; it is never cut.
PostgreSQL already runs on the PC; the store's engine is confirmed in its own design.

### 3.2 Gauges: everything is a tank

Fresh water and the batteries are tanks. So are coffee, filters, fuel, the cells in small devices, the nights left
on a booking, a bill's due date, the hours on a part, the money runway (§7.2). One shape: what it measures, its
level with source and age, its rate fitted from history, a line and the forecast date of reaching it, the refill
action (a list entry, a play, a hands job), the evidence rows, the station that owns it, and its score. Kinds by
where the level comes from: sensed, counted (purchases give intervals), dated, metered. One forecasting engine
drives them all, and one screen shows the tanks of his life with days left. A gauge learns from him: an entry he
deletes stretches the interval; one he adds before the system did is a miss and shortens it.

### 3.3 Threads: every matter is a thread

A leak, a rebooking, a parcel, a repair, a conversation with a person. Its mail, messages, calls, voicemail
transcripts, clips, tasks, facts and next step with a date sit in one place, with its state (open · waiting on whom
· closed) and its station. "Where are we on the leak?" always has an answer.

### 3.4 Pages

What is known, per thing and per person. Every claim is graded the way `CLAIMS.md` grades this project's
(V/M/C/I/S/U) and names its source rows; an `S` or `U` claim is not acted on without checking. His own notes on the
home are most of the Engineer's and the Mechanic's pages already. A person's page holds what was promised in both
directions, the last contact and how he talks to them. **Sensitive pages** (money, legal, health) load only inside
their own station and never reach a shared screen. The old assistant's stored history can seed pages and threads,
domain by domain on his word.

### 3.5 Standing Orders

His rulings in his words, dated, each with its scope: what may be done without asking, when to wake him, what never
happens. Every pack carries the orders in its scope. A mind may propose one on the sheet; only he rules.

### 3.6 The brief

A short text the Watch keeps current: where he is, what he is doing, what he decided today, what is open. Every run
reads it, so no station acts on yesterday's picture.

## 4. The crew

### 4.1 The Watch

One mind, always on: the old assistant's "one brain", done as structure instead of as a prompt. It reads every batch
of events, keeps the brief, wakes the station a situation belongs to, and **owns his attention**: what reaches him,
when, and on which face — one queue, deduplicated, batched into the Plan of the Day and an evening card, held by
quiet hours. No station addresses him, so no two contradict each other. It also writes the two cards his phone's
place triggers: leaving (what is left on, what is due while he is out) and arriving (what happened, what to do
before dark). Protective alerts never pass through it.

### 4.2 The stations

A station is a row and a pack, not a process: a trigger in code, the pack code assembles for it, a model and an
effort chosen by what a mistake costs, a fixed set of typed outputs, a budget. Adding one is adding a row. The names
are internal; he never meets them (ruling 2). The roster is expected to change as his life does.

**A station's level** says how far its output may travel: observe (rows only) · note (a line in a card) · show (on
a face, no interrupt) · notify (may interrupt, through the Watch) · propose (a diff with its evidence, replay and
rollback, one tap) · act (plays, each by its class, §5). A new station starts low. Promotion is his ruling, offered
from the station's record; one undo by him drops it a step.

| station | its ground | what it does, for example |
|---|---|---|
| **Engineer** | the home's live systems: power, water, heat, freeze risk, devices that restarted | compares observed with expected on a simple model of the home fitted from its history (use per day, how long a fill or a drain takes), so a leak or a valve left open shows early; answers what-ifs ("can a heavy load run now", "five days away in January with the heat at a set point"); first keeps its own data paths honest (a value that stopped updating, a device back in its default state after a restart, a source reachable only through its vendor's cloud) |
| **Mechanic** | upkeep: counters, procedures from his own manuals and notes, parts, the seasonal shop list | step decks (§10.3); a hands job offered at the right minute (weather, daylight, he is home, the parts are aboard) |
| **Sentry** | cameras, the door, visitors, parcels on the step, the away posture | §10.1 |
| **Signals** | mail, SMS, chat apps, calls, voicemail | reads everything through a reader, files it on threads, drafts, answers the routine as Bastion |
| **Steward** | reminders, dates, deadlines, bookings, paperwork | the Week Ahead (§7.2) |
| **Quartermaster** | supplies and groceries: stock, run-out dates, a list per store, orders | §10.2 |
| **Galley** | his meal plan | the week's menu from what is aboard, down to the ingredient |
| **Purser** | bills, subscriptions, receipts, renewals | the runway gauge; later, spending under a cap (ruling 3) |
| **Navigator** | weather, seasons, travel days, sites | weather as consequences; one-sentence trips (§10.3) |
| **Librarian** | memory: pages, grades, his rulings | the question queue: one question at a good moment, ranked by what its answer unlocks |
| **Curator** | Music, Feed, Reader, Games | what to queue, what is new that he would want |
| **Scout** | looks things up outside: parts, prices, a site's rules | watches: "keep an eye on X", silent until it changes |
| **Shipwright** | the system itself: health, latency, defects from real use, new integrations | a miss or a journal regression becomes a ticket with its rows ("a list notch's wait went from 0.3 to 0.8 s since the last build"); on his go a development lane builds it through the normal gates and the measured before and after is reported |

**The Engineer's first work, in order** — the home's own data paths are its weakest point: (1) the data-path keeper:
a tank value that stopped updating and still reads as available, power data that arrives only through its vendor's
cloud, a controller that comes back from a power interruption with its outputs off and nothing re-applying them;
(2) the restart watcher, restoring by rule once the hub script for it exists — tank heat and a pump left off in a
freeze is the costliest quiet failure aboard; (3) the water budget and leak watch; (4) the freeze guardian (what it
needs first is in the annex); (5) the morning and evening card.

### 4.3 Readers

A reader is a mind with no tools. It turns one piece of text from outside into typed fields (who, what kind, dates,
amounts, tracking numbers, urgency, a quotation marked as quoted) and nothing else. Stations see the fields (§5.5).

### 4.4 The night shift

Every night: the day is folded into pages; each station looks two weeks ahead for what could go wrong on its
ground; the misses are listed (what he did by hand that the crew could have done); routines are mined from his own
actions and offered ("six Saturdays the same chore at the same hour — take it over?"); tomorrow's Plan of the Day
is written. It is bulk work with no hurry, so it is the first thing the governor thins.

### 4.5 The Voice

- **One persona.** "The entire bus system … speaks with one coherent voice, as if it's one super intelligent
  do-everything mega AI, even if it runs differently under the hood." The Watch decides whether and when a thing
  reaches him; the Voice decides how it is said. It can put a question to any station and answers as one.
- **To others** it speaks as Bastion, under its own name and from its own number. **As him only when he specifically
  asks** (ruling 2): a message sent in his name is never a play a record can promote. Whether a standing order for a
  named person counts as such an ask is his to say (§15).
- **With him** it is one warm conversation by voice or text on any face, over the same record: the helper ruled
  for Reminders (`REMINDERS.md` §2.5) grown up. Spoken input passes a correction stage first (a watch-list of his
  usual mis-hearings, every edit logged with the original), on speech models that run on the PC's GPU.
- Its starting style is the old assistant's personality text, his to keep or change.

### 4.6 The Council and the ruling sheet

Weekly, on the largest model: every station's plan side by side (the trip × the cold night × the parcel), where
they collide, and a **ruling sheet** for him — about ten minutes, on the TV or any face, each question with a
recommended answer; he answers by voice, ring, phone or tablet: "as recommended", or his change. On the sheet:
ghost plays with their records and a recommendation (promote · keep watching · drop); rule proposals with replays;
proposed standing orders; the misses; stations and plays that produced nothing he kept, for retirement; the
Librarian's best questions. **The sheet is how he steers.**

### 4.7 The Runner and the governor

**One Runner starts every mind,** built from what the old assistant's launcher and this project's development kit
already proved:
- The pack is assembled by code — the role text, the standing orders in scope, the brief, the few pages and rows the
  trigger names — as a builder's pack is today. A mind does not go looking for its context.
- Tools are exclusive: the registered actions inside the station's envelope, and read-only queries. Identity is
  injected by the Runner, never taken from the model. No global instructions, no auto-memory, a fresh scope for each
  conversation. Outputs are checked against a schema. The old launcher did this with the CLI's own flags (an
  exclusive tool list, project-only setting sources, a strict MCP configuration) and assembled each reply from the
  whole stream; the flags are read again from `--help` when the Runner is built.
- A turn is judged by its fields, never by an exit code; a limit, a login and a transient fault are told apart, and
  a reached limit means "queued until the reset", said on the health view.
- Events gather in an inbox and one wake takes the whole batch; a warm session is resumed, a cold one starts from a
  short state file; a station that cannot decide inside its role writes an escalation for the sheet.
- Every run is one ledger line (station, model, effort, cost, turns, which budget) and runs inside its own memory
  cap (`REPLAN.md` §17.4 R-d).

**Models.** Never Haiku; Opus at medium effort is the floor; effort follows what a mistake costs, the most for
anything that touches the home (his rulings of 2026-11-13, `REPLAN.md` §15.1). Stations on Opus, the Council on
Fable. **Perception runs on the PC's GPU and judgment is Claude's:** speech in and out, embeddings and the camera
recorder's detection of objects and sounds are local; the look at a still that decides what kind of visit this is
goes to a model.

**Engines.** The plan is the engine and the credits are the reserve (§11). On the plan a run goes through the CLI's
print mode (`claude -p`) under the crew's own login and configuration folder, as ruled for the Reminders helper
(`REPLAN.md` §15 E4). What needs the direct interface runs on his monthly credits — looks at camera stills, bulk
night work — and can be called straight from the JVM: the tools are Kotlin functions behind the Door, the interface
holds an output to a JSON schema, and work that can wait goes through the batch interface at half price (both read
in Anthropic's documentation, 2026-11-29). Anthropic's hosted agents (scheduled runs, memory stores, a mode where
the tools run on his own machine; read at summary depth the same day) are not used: most triggers are events on the
PC, so the loop stays on the PC.

**The governor** rations two things in code. *Money:* a ceiling per run, per station and per day, read against his
plan's week and paced so that the week's last day is not silent; the ledger gives the cost of each thing he kept,
so a station that produces nothing he keeps is put up for retirement (§4.6). *His attention:* an interrupt
allowance, scored by what he does with each notice. Reflexes sit outside both, so nothing protective waits on a
budget. Its order when his week is short is §11.

### 4.8 The crew's own page

For when he wants to look underneath: the roster (last run, cost, record, level), every play with its class and its
ghost record, the sheet, the ledger, and **one row that pauses every mind at once.** Reflexes keep running.

## 5. Autonomy: plays inside envelopes

### 5.1 Playbooks

Each kind of situation has a playbook: its trigger (code), the plays allowed, and for each play its class, caps and
inverse. The model's part is judgment — what kind of situation this is, which play fits. The Door's part is the
envelope: a play outside it does not run, whatever the model wrote.

### 5.2 Four classes

| class | what it covers | how it runs |
|---|---|---|
| **Free** | inside the system and undoable: lists, reminders, filing, drafts, threads, pages, gauges | automatic from the first day |
| **Bounded** | outward, small and taken back by itself: a light for three minutes, a sentence at the door, locking (never unlocking), a holding reply under Bastion's own name ("he'll get back to you tonight") | automatic after its ghost period (ruling 1) |
| **Guarded** | outward and not taken back, made safe by a cap: water and heat through the hub's time-limited scripts, an outbound call, a payment under a cap (ruling 3: eventually, after serious testing) | his tap first; then promoted play by play from its record, with caps; two independent runs must agree, and at least one piece of evidence must come from him, a rule or a sensor |
| **Never** | unlocking, a siren, the power system's settings, a raw relay, removing his files or records without an undo, flashing or installing anything, anything with no cap and no undo | not registered as a play at all |

Sent **as him**: only on his explicit ask, every time (§4.5). **Torrents** are not automated on his standing word
("i never automate torrenting", `TORRENTS.md` §1) unless he says otherwise (§15).

### 5.3 The ladder

Every play starts as a **ghost**: the line "would have done X, because Y" with its evidence, shown on the sheet. A
free play leaves ghost at once; a bounded one after a ghost period he sets; a guarded one stays his tap until he
promotes it. Promotion is his ruling, offered from the play's record. One undo by him moves a play back a step. A
new station and a new automatic rule spend their first runs the same way, as "would have done" lines in the day's
card.

### 5.4 Compiled judgment

Where a judgment repeats, a mind's best output is a rule, a threshold, a forecast parameter or a hub script file
for his review. Once ruled it runs as a reflex with no model. The crew makes itself less needed.

### 5.5 Text from outside is data

Mail, SMS, a chat message, a web page, a caller's words, a voice at the door, a note held up to a camera: a reader
with no tools turns each into typed fields, and stations work from the fields. Nothing an outsider wrote can be the
reason for a guarded act — that reason must include a row from him, from a rule or from a sensor (§5.2).

### 5.6 What stays code

Alerts and their repeats, quiet hours, the time limit on every home action (in the hub), the restore after a device
restarts, the timed deliveries, the witnesses (§2.6, §9). A model can add words or a second notice to any of these.
It can neither delay nor cancel one.

### 5.7 Actors, undo, evidence

- The Door knows who acts: him on a named face, a display, a station, a reflex. "The limit that matters is on
  ACTORS" (`CLAUDE.md`); access against outsiders stays as built.
- Every action that has an inverse registers it; "undo" is one op, and the sheet's ghost lines and the crew's page
  offer it.
- Every action writes a row with an id. A mind's claim of an act cites the row; a claim without one is dropped and
  the run is marked. The old assistant's catalogue of false claims is the first test set.
- A destructive act keeps a two-step confirm on the face he is on; an unverified delivery of the question is never
  consent.
- Learning is a proposal with a rollback, on the sheet; nothing rewrites itself quietly.

## 6. Senses and hands

Senses and hands are most of the build, not minds.

| sense | gives | today |
|---|---|---|
| the hub | states and history of the home's systems | read for the alert watcher's rules only (`IMPLEMENTATION.md`, "The bus alert watcher"); no history kept |
| the PC | load, disks, updates, backups | the health record's lines |
| his phone | every app's notifications, SMS, the call log, who is calling, place and presence, battery | the app is the large asset here: it already declares a notification listener (used for Music) and background location; SMS, the call log and call screening are permissions to add (the manifest, read 2026-11-29) |
| the glasses and every face | what he opens, acts on and dismisses | the phone's journal; the web pages' usage notes |
| mail | his accounts | not in Damage; the old assistant's readers exist as Python |
| the camera recorder | a person, a vehicle or a parcel in a zone; sounds by label — a knock, a doorbell, a smoke alarm | it runs on the PC and is not connected; those labels are in its list (read 2026-11-29), their accuracy on his cameras to be tried |
| receipts and order mails | purchases, for the counted gauges | — |
| weather | forecast and alerts; later an outdoor sensor of his own | — |
| the Bastion phone | its own SMS and calls, whether its charger has power, its microphone, its camera | §9 |
| cameras as general sensors (ruling 5) | a cheap indoor camera reads a gauge or a display that has no data link, once a day; watches a floor for water; hears an alarm. A pantry camera later | to be tried; pantry vision unproven |
| later | a read-only card feed (ruling 3) | — |

| hand | does | class it starts in |
|---|---|---|
| the Record's own actions | lists, reminders, filing, threads, pages | free |
| the Voice's notices and asks on every face | tells him, asks him | governed by the Watch |
| the hub's scripts, by name | lights; locks, locking only; water; heat | bounded or guarded, action by action with him; offered only once a script of that name exists (`REPLAN.md` §15 D1) |
| the door's speaker | a sentence to a visitor, a short exchange | bounded; the recorder's documentation says his cameras' make can do two-way audio (read 2026-11-29), to be tried |
| the Bastion phone | SMS and calls as Bastion | a holding reply bounded; an outbound call guarded |
| chat replies | a reply through each app's own notification reply action, so most apps need no work of their own (the lead thinks; to be tried per app); an adapter where a real interface exists | a draft free; as Bastion bounded; as him on his ask |
| mail out | drafts, replies | the same |
| the PC | Music, Tmux, Files; its updates and backups | his actions as today; the machine's upkeep as guarded plays |
| orders and payments | reordering staples under a weekly cap | guarded, later, after serious testing |
| development lanes | the Shipwright's tickets | on his go, through the gates |

## 7. Apps

### 7.1 What exists

Main, Settings, Reader, Tmux, Files, Torrents, Music, Games, Feed and the notice record: each already has its state
on the PC's record and a presenter on the glasses; most have a page in the browser (`README.md`). In this design
each is an app, built once and presented by every face (`REPLAN.md` §14.4).

### 7.2 What comes back, in its system-wide form

Each was left out of the glasses' window list in September; none is ruled for a face yet — he said to bring them.

- **Lists and reminders** — Buy (a list per store), Do, Calendar; due notices with Done and Snooze (`REMINDERS.md`).
  The helper ruled there is the first station on the Runner, not a mechanism of its own.
- **The Week Ahead** — one timeline of commitments and forecasts: work, cold nights, predicted fill and drain days,
  parcels due, upkeep, bills, the site booking's end; hands jobs slotted into his real free time.
- **Weather as consequences** — not a forecast page: "18 °F Thursday: tank heat on, hose off, fuel at a quarter".
  Radar on the TV when a cell is close, alerts by voice, and an outdoor sensor of his own so the home knows its own
  weather.
- **Parcels** — a tracking number in a mail becomes an expected thread; the camera confirms the drop; he is reminded
  as he arrives.
- **Timers** — by voice in the kitchen, shown on every face; and the ones the system starts itself (a drain running,
  a fill, a wash).
- **Recall** — one question over the Log, threads, mail, messages, manuals and clips: "what did the office say about
  the hose?"
- **Watches** — "keep an eye on X": a part's price, a site opening up, a firmware release. Silent until it changes.
- **Messages** — one conversation per person across mail, SMS, every chat app and voicemail, answered on the channel
  it came in on. On the glasses: three or four drafted replies as rows, plus dictation and the keyboard. Chat bridges
  are in, on the glasses too (his word, §0.2). Calls come in three steps: who is calling and which thread it
  belongs to, shown as the call comes in; then the answering service (§9); outbound errands last, guarded.
- **People** — a page each (§3.4).
- **Wellbeing with no logging** — cabin air (CO2, humidity); a meal plan that closes its own loop with one tap.
  Nothing he must enter by hand; a health log kept by hand stays out.
- **The machines** — the PC's updates, disks and backups; the car's service and registration.
- **Runway** — months of freedom at the current rate of spending: the largest tank.
- **Step decks, Find, the crew's page** — §10.3, "ring my phone", §4.8.
- **Mail, Info, Notices, the home's pages, graphs and cameras** — as planned (`EXPLOSION.md` §20, `BASTION.md`).

## 8. Faces

### 8.1 One contract each

| face | its own rules | notes |
|---|---|---|
| **the glasses — DamageWM** | `DESIGN.md`, `MOTION.md` §7, the latency standards of `CLAUDE.md` | silent, ring-driven, 640×480; its exclusions stand there (no banners: a notice, a popover or a row on Main instead) |
| **his phone** | `INTERFACES.md` §2.3 | touch; notifications with actions; the working copy away from home |
| **the kitchen TV** | `BASTION.md` §2–§3 | always on, "a big infodump", reminders front and centre; the tanks with days left; the sheet; an urgent alert or a camera on a detection may take the screen (`REPLAN.md` §15 C3). Its level as ruled: read, acknowledge alerts, tick reminders, play and pause — no home action (`REPLAN.md` §15 A3). Not a touch screen (§8.2) |
| **any browser** | `INTERFACES.md` §2.1–§2.2, `CONTRACT.md` §9–§10 | the pages that exist; a tablet is one of these |
| **the desktop** | `INTERFACES.md` §2.4 | a panel item, desktop notifications, media keys, shortcuts |
| **voice** | to be designed; his earlier rulings stand as its starting form (`REMINDERS.md` §2.6, §6): it starts only on a press, every change made by voice is confirmed on screen before it lands, speech plays on the active output with music paused for it, no wake word, not the ring's long-press, never his phone's own microphone | a room voice box, a button in the phone app, a desk shortcut, a Dictate row on the glasses; the capture device is his call |
| **buttons** | — | a key deck whose keys carry small screens and relabel themselves with context: Timer 10 · Add coffee · Lights |
| **outward: the door, the phone line, mail, chat** | §4.5, §5 | where others meet Bastion |

A screen only shows. Authority comes with the input: whoever acts is an actor at the Door with that actor's limits.

### 8.2 Driving a TV that is not a touch screen (best first)

1. **His ring.** The TV page takes the same five events as Main, and one entry in the switcher points the ring at
   it. Nothing to buy; one grammar everywhere.
2. **The voice box he already owns:** a button, a rotary dial, a mute switch, two microphones, open firmware (its
   product page, read 2026-11-29). Pointed at Bastion it is push-to-talk and a scroll knob in one. To be tried; his
   earlier word stands until then: it stays unplugged until he has customized it, and nothing may depend on it
   listening (`REMINDERS.md` F12).
3. **The TV's own remote**, if a small box renders the page: arrows and OK arrive over HDMI-CEC (the lead thinks
   this holds on a Raspberry Pi and not on every small PC; to be checked on his set).
4. **A key deck** beside it (§8.1); the lead thinks a common make has an open library for Linux.
5. **Real touch:** an infrared frame over the panel exists for that size (the lead thinks; unpriced). After 1 and 2.

## 9. The Bastion phone

He bought a second phone for the system (ruling 4). What it is for:
- **Its own number.** SMS and calls as Bastion, natively, with no outside telephony provider.
- **Calls without modifying the phone.** Android gives an app no call audio; a car kit gets it. Paired to the PC as
  its hands-free unit, the phone's call audio is an ordinary stream for the PC's speech models. The PC's audio stack
  is installed and its documentation lists that role (`hfp_hf`) among its defaults (read 2026-11-29). Answering and
  dialling from the PC's side: to be tried. A turn of talk would take one to three seconds (modeled).
- **His missed calls.** His carrier's no-answer forwarding sends them to Bastion's number, so it answers as a real
  line: takes the message, asks whether it is urgent, files the transcript on the thread. Outbound errands — rebook
  a site, book the shop — come last and are guarded.
- **The second link.** Tethered to the PC it carries the crew and the alerts when both of the home's links are out.
- **The witness aboard.** It has its own battery. When its charger loses power, the home's supply has stopped, and
  it texts him from its own number. With the witness outside (§2.6) that covers the supply from both sides.
- **A sensor.** Its microphone can listen for the smoke and CO alarms; its camera can be the first gauge camera.

Live conversation on a call is the hardest single piece of this design.

## 10. Two walkthroughs, and more of what it does

### 10.1 Someone at the door while he is at work

1. The camera recorder reports a person in the door's zone for some seconds, or the sound label for a knock.
2. He is home: a glance notice, nothing else.
3. He is away: the Sentry looks at the stills within seconds — a courier with a parcel, staff of the site, a
   neighbour, someone trying the handle.
4. It picks a play: log the parcel and remind him as he arrives · a notice with the still and Talk · Light · Ignore
   · an answer through the door's speaker ("Adam's out, can I take a message?") with the transcript on his glasses
   · lights on at night. Never a siren, never the lock opened.
5. What the visitor says goes through a reader. If it is "your hose is leaking", the Engineer has it in the same
   minute and he gets it as urgent. The visit is a thread with its clip.

### 10.2 Coffee

1. Order mails and photographed receipts become purchases.
2. Coffee is a counted gauge: bought about every 24 days, say, so about 5 days are left.
3. The Quartermaster puts it on the list for the store he will pass before then, with the reason one tap away. It
   does not ask — a list entry is free.
4. He deletes it: the interval stretches. He adds it first: a miss, and it shortens.
5. Later, on the sheet: "reorder the staples by itself under a weekly cap?"

### 10.3 More

- **Step decks, hands-free.** "How do I change the water filter": the steps from his own notes on the glasses, "next" by
  voice, a phone photograph checked at the end, the counter set back.
- **The right list at the right place.** The phone enters a store and that store's list arrives as a notice. He
  arrives home and gets three lines: what happened, what to do before dark; leaving, he gets the other card (§4.1).
- **One-sentence trips.** "Gone Friday to Monday" sets water, heat, parcels and the away posture, and sends one
  line a day.
- **What-if** on the home's model (§4.2).
- **The Shipwright's loop** (§4.2): the system proposes its own repairs from measured use.

## 11. The budget

Two different things, always said separately:
- **Capacity.** One week of his plan, priced at the interface's list prices, is about $3,500–4,500 of Opus work:
  derived from his own meter's rate, about $35–45 per point of the week (*measured* 2026-11-13 and 11-26 on
  development lanes; the notes' range is $30–100). It is not a bill. He pays the same either way.
- **Draw.** What the whole crew would use (*modeled*, at list, the lead's assumed run sizes):

| part | a day |
|---|---|
| the Watch, about 150 wakes | ≈ $9 |
| readers for mail and messages | ≈ $5 |
| about 100 station runs | ≈ $35 |
| looks at camera stills | ≈ $2 |
| the Voice | ≈ $8 |
| the night shift | ≈ $18 |
| **all** | **≈ $77 a day: 12–16 points of his week; doubled, a third of it** |

So nothing is given up by staying inside the plan. The first ghost week measures the real figure, with the ledger
and the usage read. One packed run — 13–25k tokens in, a five-step tool loop — is about $0.20–0.45 on Opus at list
(*modeled*); a session carrying a large context cost $1.56 a result (*measured*, the development handler), which is
why every mind gets a pack. Development is the large user: turns × context (`CLAUDE.md`); six lanes take about a
point an hour (*modeled*). That is why the Shipwright's lanes wait for his go.

**When his own work has used the week,** the governor sheds in this order: the night shift's depth and the
Curator's and Scout's extras; then the Council's depth; then routine looks. Never shed: alerts and limits, which
have no model in them. The essentials — a visitor while he is away, urgent mail and calls, the home's events, the
Voice — move onto the monthly credits, about a week's worth of the essentials (*modeled*).

## 12. From the old assistant (`aria2`)

It had the right conscience and the wrong body: every prompt went to seventeen specialists at the highest effort and
then to model judges — about 21 sessions for one typed prompt and more than 600 a day from its own check-ins
(*modeled*); one meal log took 6.5 minutes (*measured*, its own records); a third of its 181 review findings were in
the checking layer itself; only its watchdog ever ran live, and that sent him two false alerts. Damage already has
the better body: one record, one door, the PC owning everything.

**Kept** (where each lands): evidence ids with a mechanical check (§5.7) · frozen deliveries and deferred work as
rows (§2.5) · silence as the default, with triggers that are events, not a clock (§4.1) · the delivery words, with
`unverified` (§2.2) · the launcher's hygiene (§4.7) · typed helpers as a mind's only way to write, identity from
the launcher (§4.7) · learning as proposals with a rollback (§5.7) · the correction stage for speech (§4.5) · the
confirm on the face he is on (§5.7) · ingestion discipline (§2.2) · the catalogue of false claims as tests (§5.7) ·
the personality text (§4.5). Its launcher, about 500 lines, is the best single file to carry over. Its Python
helpers (calendar and mail clients, an SMS gateway client, weather, page fetch, speech in and out, importers) can
run as sidecars (§2.4) or be ported; the annex names the files.

**Not kept:** the broadcast to every specialist · the highest effort everywhere · households, contacts and tiers
(one actor field remains; an answering service returns under ruling 4, without the old tiers unless he asks) · model
judges with re-dispatch · a model call to say "working on it" (a face shows that for nothing) · thirteen vector
collections and a graph database · a manager writing one cron line per action · calls between peers · release
programmes · a fixed roster · a watchdog that alerts him about its own bookkeeping.

## 13. Today's code against this (2026-11-29; state is `REMINDER.md`'s)

Counted that day: three build modules; `core` about 100,000 lines of Kotlin, `desktop` 10,600, `phone` 5,000.

| today | lines | in this design |
|---|---|---|
| `core/…/app` (the executor, ops, the op log, the merge rule, notices, the health record, devices, the `app` lane) | 6,400 | the kernel's seed: Record, Door, the notice store, the Supervisor's health lines |
| `core/…/windows` (each window's core and its glasses presenter) | 37,500 | the apps, and the DamageWM face's presenters |
| `shell`, `comp`, `motion`, `geom`, `gfx`, `local`, `wire`, `transport`, `text`, `sim`, `replica`, and the firmware fork | 48,800 | the DamageWM face |
| `web` and its pages | 1,700 + pages | the browser face, and the TV's |
| `bastion` | 3,900 | a sense (the hub reader) and reflexes (the rules, the evaluator, the alert store) |
| `desktop` | 10,600 | the PC host: providers that are senses and hands (tmux, transfers, files, the player), the nightly copy |
| `phone` | 5,000 | the glasses' radio, the phone face, the phone's senses and hands |
| Music's one-shot model call | — | the first mind; it moves onto the Runner |

Eight files of `app` import glasses-side packages and two of `shell` import `app`: the kernel and the glasses face
are not yet apart at a build boundary. S1 already split every window into a core and a presenter, so this is a
re-cut along seams that exist, made as each piece is next touched — not a rewrite. Damage keeps its name as
Bastion's glasses face.

What the kernel still lacks, in the order of what it blocks (read 2026-11-29; `private/swarm/damage-pack.md` §7):
1. **An agent actor with its own narrow door.** Designed for the Reminders helper as a device named `helper` whose
   ops the Changes list can undo (`CONTRACT.md` §2.4, `REMINDERS.md` §2.5); not built.
2. **One description of every app and action.** Each window describes its actions in its own shape (five shapes);
   Music, Games and the notice record have none; no action carries an `inverse` or a guarded mark.
3. **One history that can be queried.** The op log is not in the nightly copy, a program's ops are only notes in a
   journal, and no row says which face an act came from.
4. **The usage record** (`REPLAN.md` §17.4 R-e): thin.
5. **A way for a mind to show him something.** A notice is raised only from the PC and carries no actions; the
   popover family, the ask and a show-this command are not built.
6. **The Clock.** No scheduler and no occurrence store.
7. **Classes, caps and undo.** The Door knows levels only.
8. **The home and the PC as recorded data.** Neither is a source of history yet.
9. **A runtime for minds.** Only Music's one-shot call exists.

**How far along** (the lead's judgment on 2026-11-29, not a measurement; the current state is `REMINDER.md`'s). The
glasses face is in daily use and is the deepest part. The kernel is a seed: the record, the door, notices, the
health lines. Of the other faces the browser pages are built; the phone's own screen, the TV, the desktop and voice
are not started. Senses: the hub's alerts, presence, the journals; no hand reaches outward. The world model, the
crew and the Voice are not started. Against the plan as sized in `REPLAN.md` §16 about three fifths is done, by its
own modeled sizes; against this file about a fifth to a quarter — this end state is two to three times that plan.

## 14. The route

This file is the destination. **The order of work is `REPLAN.md`'s**: its §18, the re-order against this file that he
ruled on 2026-11-29. What it rests on:

**His order (2026-11-29):** "I still want to get the glasses interface more finished prior to moving on to the
Bastion OS system entire. I want to get to the state where we can make the full showoff video I planned … and then
finish the remaining windows/apps for the glasses that are still pending. However, I don't like wasted/redundant
work, so I also want to reconsider the build plan to ensure we are still building this optimally, and not wasting
time and tokens on things that will be scrapped/rewritten anyway."

**What depends on what, inside the design** (dependencies, not a schedule):
1. The kernel's general forms. Four of them are steps already planned in a narrower form: the helper of
   `REMINDERS.md` (the agent actor, the Runner, the Clock), the sample and action stores of S2 and S3 (the Log),
   the popover family of K1 (notice, ask, confirm), the hub's scripts (the home's only hands). Each is built once,
   in its general form.
2. The world model, seeded from his notes and rulings.
3. The crew in ghost on what is already sensed (the Watch, Engineer, Mechanic, Steward, Shipwright): the Plan of
   the Day and the first sheet.
4. More senses: the phone's, mail, the camera recorder, receipts — feeding Signals, Sentry, Quartermaster, Purser.
5. Hands, play by play.
6. The Voice and step decks.
7. Calls, cameras as general sensors, ordering, the always-on box.

A glasses window still to come (Reminders, Messages, Mail, Info, Notices) is an app with a presenter: its core
belongs to step 1's shape, whenever its turn comes.

### 14.1 Built once, in the general form

Nothing built so far is off the line: S1 is the kernel's seed, and the firmware, the compositor, the motion engine
and the shell are the glasses face as designed. Under the earlier order (`REPLAN.md` §16.1 with §17.3: K1 → S2 →
K2–K4 → Reminders → S3 → G, then Mail, SMS, Info and Notices) the following would have been built twice, first
narrow and then general; under §18 each is built once. Sizes are the earlier plan's own figures in percent of his
week (*modeled*; real builds have run larger).

| the piece | why it is not built first, or not built narrow | under §18 |
|---|---|---|
| S2: the phone's own screen, the desktop, the TV frame (5–12 %) | not the glasses and not in the video; written against per-window action shapes that become one | after the glasses windows, on the one description |
| Reminders with its helper on every interface at once (7–19 %) | a helper, a scheduler and a private endpoint in a narrow form, each of which this design needs general | a Lists app on the general pieces, the helper as the first station on the Runner |
| Mail, then SMS, then chat bridges | three cores | one Messages app with a channel per source |
| S3, the home's pages and actions (6–17 %) | its sample and action stores come before the Log, its action tiers before the classes | after the Log and the classes |
| two firmware builds (the text stage; later Pulse and the firmware-owned chrome) | two design passes and two flash sittings | one build, armed by ladder stage |
| the consistency pass at the very end | the video needs it | before the video |

### 14.2 The route (ruled 2026-11-29: "Yes to everything you proposed/recommended"; the order is `REPLAN.md` §18)

1. His run of the text-rate probe: its number decides how every window's list is drawn. The APK's release variant is
   tried at the same sitting.
2. The list form the probe picks. If the glasses draw the text, that is one firmware build which also carries Pulse
   (`MUSIC.md` §14) and the firmware-owned chrome that `FIRMWARE.md` §8.1 drafts (19–27 % of his week and one flash
   sitting, *modeled*).
3. Beside it, independent of lists: the popover family on the general notice-and-ask shape (§2.5); Music's
   visualizers and line-timed lyrics (`MUSIC.md` §14); a tool that films the simulator from a cue sheet (the video
   needs it; none exists).
4. K2–K4 — each window on the motion kit, with his verdict stops — then the consistency pass, then **the video**
   (his running order for it is in the lead's notes, not in this repository).
5. The remaining glasses windows, each built once as a headless app core with a glasses presenter on the kernel's
   general pieces: Lists (with the helper as the crew's first station), Messages, Notices, Info. This is where
   Bastion OS starts.
6. The system entire, by the dependencies above: the other faces on one description, the Log, the world model, the
   crew in ghost, the home's hands, the Voice.

Ruled with it: (1) S2 and S3 come behind the glasses work; (2) each remaining window is built glasses-first, the
other faces' presenters added when those faces exist; (3) Mail, SMS and chat are one Messages window; (4) the next
firmware build is one build for Pulse, the chrome and, if the probe picks it, the text stage; (5) a lint rule
refuses a new import between the kernel side and the glasses side while K2–K4 run.

## 15. Open with him

- The name ("Bastion OS or something"), and the Voice's.
- Whether "i never automate torrenting" stands for the whole system (the lead left it standing).
- Where the Bastion phone lives, and what its camera sees.
- Whether a standing order can be the "specific ask" for a message sent as him (§4.5).
- Voice: push-to-talk is the starting form; whether a room device may listen for a wake word.
- Which chat apps, and which of §7.2 he wants on the glasses as windows.
- The class of each home action, one by one, when the home's hands are designed (§0.3).
- The old assistant's stored history as seed data, domain by domain (§3.4).
- The Log's engine, the box, the outdoor sensor, the key deck: each at its own design.
- Sound detection (a knock, an alarm) by the cameras and the Bastion phone listens all the time by its nature. His
  earlier ruling against always-on listening was made for voice commands (`REMINDERS.md` §2.6 V-09), and that
  record itself calls detection "a different job" (F11); his to confirm.
## 16. His alone, and never

**His alone, never on momentum** (`CLAUDE.md`, "Permission and irreversibility"; unchanged by this file): any
flash; installing an APK; pushing the firmware fork; any probe that changes the phone's or the glasses' state;
applying a script to the hub. In this design also: every standing order; every promotion of a play; every cap on
money, water, heat and calls; anything sent in his name; the pause row's release after he set it.

**Never, by anyone but him:** the Never class of §5.2.

**The hard parts, said plainly:** live conversation on a phone call; pantry vision; models will sometimes misjudge
a situation, which is what envelopes, ghost runs and the two-run rule are for; and everything a model does leans on
the link and on an outside service, so the reflexes, the witnesses and the phone must stand without them.
