# POPOVER.md — the popover family, and the Claude path that rides it

**Spec, designed with Adam 2026-09-11/12; built in part:** the one record for notices and asks, the
modal stack with its dim, the notice on it with a bus alert's rows, the one CONFIRM for every window, decks, an ask answered on the glasses,
the Claude path (a card or an ask from a Claude Code session on the PC, the card opened from its notice, a chart and
pictures on a card, the `Claude` Settings category and Files' `Claude` location), a notch inside a box's body sent
as one copy and a fill with a picture's landed lines kept through it, the boxes' width (the `Popover width` rows) and a
notice header that always fits, every box priced on the simulator by `desktop --popover-check` (which stages, and the state today:
`REMINDER.md`). Verdict 7 asked for one pass;
it was built in stages, each landed on `main` (§8 as built), and which build carries which stage is `REMINDER.md`'s. Its place in the order: the glasses kit's K1
(`REPLAN.md` §4 K, §16.1; `CONTRACT.md` §11.2), built beside the lists' end design and on the general notice-and-ask
shape of `final_form.md` §2.5 (his ruling of 2026-11-29, `REPLAN.md` §18.3 step 3). The notice the glasses' engine plays (`HANDOFF.md` §100) is not this
family. Precedence as always: `overview.md`
on facts, `CLAUDE.md` on rules, `DESIGN.md` on shell design (§4.11 is the design summary; this file
is the record). `HANDOFF.md` §46 is the session record.

## 1. Verdicts (Adam)

| # | verdict | date |
|---|---|---|
| 1 | Claude-session content goes to the glasses as a **popover over the active window**, not a dedicated window | 09-11 |
| 2 | The popover is a **general tool for every window and app**; notifications become one popover type; it replaces the notification spawner's presentation | 09-12 |
| 3 | **No dimming** of the content behind a popover — *"if dimming the background would cause 0.5 s higher latency, that's a nope"* → **replaced 2026-11-13** (`MOTION.md` §6 B2, ruled as recommended): the dim is allowed, one step with the popover's open, not animated — the fork's mode 22 does it inside the popover's own flush, so the 0.5 s repaint is gone; built with the family | 09-11 |
| 4 | **Banners / timed popovers OUT** | 09-12 |
| 5 | **Width**: whatever makes sense per app, set by the app at spawn, plus a Settings row | 09-12 |
| 6 | **Stacking: yes** — the top popover always nearest, depth done properly | 09-12 |
| 7 | **Built all at once** — *"it all is"*; no staging | 09-12 |
| 8 | Content: text, lists, images, charts, **selectable options that report back** to the owner | 09-11/12 |
| 9 | Decks and answers **saved to a directory** Files can list and Claude can read back | 09-11 |
| 10 | Image generation is **not the architecture** (accepted after pricing, §2.3); an `image` block only | 09-11 |
| 11 | Any Claude Code session pushes through a **skill + CLI**; the session that has the context writes the content | 09-11 |

Standing constraint behind 3 and 4: *less latency, not more.*

## 2. Facts the design stands on

### 2.1 What exists (code, read 2026-09-11)
- `MenuSurface`: a 248-wide hole at plane 0, cursor on the first row that can act, scroll wraps, tap
  commits, double-tap cancels, a pan window for long menus, save-under and restore, ordinary notices
  defer behind it, an emergency cancels it, `Spec.onClose` runs on the loop after the restore. (As built since: in
  `shell/Popover.kt`, 248 wide grown with its face's measured words, §3.3.)
- `Notifications`: takes focus after the `DESIGN.md` §4.5 grace (not when clearing a queue); dim on arrival,
  full on focus; a queue with `+N`; coalescing by `thread`; persisted and re-enqueued at start; tap
  = commit + activate + `open(target)`; double-tap = dismiss + read; silent-mode variant display-only
  5 s (a display duration, not a wait — `DESIGN.md` §4.5); emergency: tap dismisses, cancels menus.
- `Shell`: an open overlay suspends the window's paint (`Shell.kt` ≈2973; since the cut, `ShellCompose.kt`,
  `paintOptimisticLens`, on `stack.open`); about thirty
  `menu.open || keyboard.open || switcher.open` gates. `CanvasShift.detect` works on a region.
- `ClaudeOneShot` (Music): a `claude -p` one-shot with the env scrub. `SetupServer` (:7300):
  loopback or Tailscale plus token. The window channel's push slice (`WinService.Push`, `wpush`).
- G2CC `docs/SCOUT.md` (2026-07-09): `g2img`/`chart` fenced blocks, `scout_show.py` over loopback
  HTTP + Bearer, exit codes that never claim "seen", a 560 B / 6-row gate on live frames.

### 2.2 Firmware (source: `zlib_glue.c`, `texture_cache.c`)
- No dim-in-place operation on `a5d1c31`: modes 3/6 fill pixels, 9 copies a rect, 13/14 draw from the
  cache through a LUT. Dimming what is on the panel = repainting it. The fork's builds from Phase 2 on
  add mode 22, a LUT over a rect (`FIRMWARE.md` §4; verdict 3's note).
- Cached draws are FLAT (plane 0). The LUT `top` (0–15) scales a draw's levels; our recorder already
  dims text with it. A plane change of an existing rect can go as a per-lens
  mode-9 copy pair, which the compositor prices at 35 B (modeled).
- Only mode 3 burns a fid; the budget is 5 per flush.

### 2.3 Costs (modeled: the firmware's RLE + zlib 6; phone path ≈ 70 ms + 120 ms/KB)
| what | bytes | time |
|---|---:|---:|
| open a text popover (hole + marks) | few hundred B cached · < 1 KB pixels | ~0.15–0.2 s |
| dismiss (restore the under-pixels) | a menu's close 49 B median, 106 B p90 (measured on the glasses, n = 61, APK 0.63's journals); the dim's hand-back 1.1–1.2 KB (simulator) | ~71 ms a flush under 500 B, ~193 ms at 1.5–3 KB (modeled, LE 2M) |
| dim the surroundings by repaint (verdict 3; mode 22 replaces it) | 1.5–3.5 KB draws · 2.5–6.3 KB pixels, ×2 | +0.5 s each way |
| a 564×160 photo band | 14 KB | 1.7 s |
| an image OF a text table (564×416) | 8.4 KB | 1.1 s |
| the same table as cached text | ~1.5 KB | 0.3 s |
| an 8-bar chart, flat fills, 564×240 | 2 KB | 0.3 s |
| a plane step of a popover (the recede, in a menu's open; a box of 104 rows, a menu of 78) | +155 B (measured on the simulator; a copy pair 35 B, modeled) | — |

### 2.4 Elsewhere
- Claude Code's Bash tool caps one call at 10 min (default 2) → an answer must be durable.
- Comfortable disparity is UNMEASURED (`CLAIMS.md` unmeasured item 3) → the stack step is a setting.
- Chars per line at 17 px Clear Sans (modeled): ~43 at 400 px · ~52 at 480 · ~64 at 596.

## 3. The surface

### 3.1 One family, one stack
The family is **MENU** (`MenuSurface`) · **NOTICE** (a notice record's box) · **CONFIRM** (a MENU form,
`ConfirmSpec`) · **DECK** (rich read-only content, `DeckSpec`; a card from Claude is one) · **ASK** (a notice record
with check/radio/text rows and Done); **PEEK** (a window level presented as a popover) is not built. The switcher and the
keyboard keep their own presentations but sit on the same **modal stack**; `Shell` asks `stack.top()`
where it asked three flags. Reverses `DESIGN.md` §0's "no generic overlay abstraction" (recorded there).

### 3.2 Spawn
As built there is no one spawn type: a menu opens with `MenuSurface.Spec` (`shell/Popover.kt`: title, items, `onCommit`,
`onClose`, a body of blocks), a confirm with `openConfirm` (`ConfirmSpec`), a deck with `DeckSpec` or a card by its
address (`openCard`); a NOTICE and an ASK are records on the PC (`app/Notices.kt`). There is no `widthCap` field (a
box's width: §3.3). The spec's fields, for their notes:

| field | notes |
|---|---|
| `owner` | window id, `shell`, or `claude` — receives the result |
| `type` | one of §3.1 |
| `title` | optional; short by design (`DESIGN.md` §4.1); the band's height is the title face's measured ink |
| `blocks` | body: `heading` · `text` · `bullets` · `kv` rows · `table` (reflows to kv cards when wider than the box) · `chart` (bars / line / gauge; flat fills; real digits) · `image` (path or blob ref) · `rule` · `page` |
| `rows` | optional: `action` · `check` · `radio` · `text` (opens the `DESIGN.md` §4.8 keyboard; shows the draft) · `done` |
| `widthCap` | per-app default → the app's `Popover width` row → the value passed here; ×4; 248 ≤ w ≤ 608 |
| `persistent` | default by type: NOTICE/DECK/ASK yes · MENU/CONFIRM/PEEK no |
| `thread` · `target` · `urgent` | the `EXPLOSION.md` §16.5 notification signature; `thread` also supersedes an open popover of the same thread |
| `onResult` | loop-only callback (`EXPLOSION.md` §16.11) |

**Not parameters:** height (measured from ink, every band — the `HANDOFF.md` §27 rule), coordinates (the focal
axis, §3.3), a timer (verdict 4), dimming (verdict 3).

### 3.3 Geometry
Inherits `DESIGN.md` §4.5/§4.7: a **hole, not a card** — cleared to level 0, two horizontal rules, no vertical
bars, no fills; ink ≤ 25 %. `w`: a deck its widest line up to Global `Popover width` (a card from Claude the `Claude`
category's row) and never narrower than its widest picture + 16 (the cap gives, the picture never), a confirm min(320,
measured), a menu 248 grown with its face, a notice and an ask 248; ×4, the width giving and never the depth — at most
608 − 2 × the box's own plane, no step reserved beneath it (`MenuSurface.widest`, `Shell.boxLimits`); `h` = the sum
of measured bands, capped at the content area less an 8 px margin (400 at height 480, 208 at 288;
the body scrolls beyond); centred on x 320 and on y 242 by its own height. x/w ×4, y/h ×2. The box
plus its disparity stays inside x 16–624. Works at all four heights (`WINDOWS.md` §1).

### 3.4 Depth and stacking
- Content at the Global `Depth` plane (default 8; the selection bar one notch nearer). **The focused popover owns plane 0** (flat: cached text lands there for free).
- A second popover: the first **recedes** one step (`PopoverStack.STEP`, 4; there is no `Popover step` row), the new one takes plane 0. The step goes as
  deltas of the box's visible parts and the content beside it, not as a copy pair: +155 B in a menu's open at a box of
  104 rows and a menu of 78 (measured on the simulator; that geometry's price). Dismissing the top brings the one
  beneath back (its focus: §3.5).
- **At most a menu over one box.** A notice arriving over an ask waits beneath it with the `+1` badge on the notice band (snapshot `08g`).
- Global `Depth` moves everything together (`DESIGN.md` §3.1 ladder). The step is one notch (4 px), fixed;
  whether it reads is §10's, on glass.

### 3.5 Focus and grammar (the ring grammar is unchanged)
- The top of the stack has focus. Scroll moves the row cursor (wrapping onto Done / the actions) or
  scrolls the body. Tap: MENU/CONFIRM commit and close; `check` toggles; `radio` selects; `text`
  opens the keyboard; `done` returns the answer; NOTICE opens its target. Double-tap dismisses
  (NOTICE marks read, as today). Long-press per `DESIGN.md` §1.2.
- Cursor rest: the first row that can act, never an irreversible one, never Done (`DESIGN.md` §1.7).
- **An ask's rows on the glasses** (ladder stage 6; `FIRMWARE.md` §6.7, §8.9 "An ask's rows"): from its focus, with
  nothing drawn over it, the rows wholly in sight are glasses list 3, staged in the grace. The glasses draw a notch
  between two of them at once — the leaving row at rest, the entering row in its cursor form, nothing else of the box
  moving — and the phone adopts the row from the report. The body's hidden lines, a tall row's stops, a row partly in
  sight and the wrap onto Done stay the phone's notches. A tap is reported, never depicted; the act is the phone's, on
  its own row. A tick, the typed line, a row's new words (the card row's, when the card is not here or arrives) or a
  moved pan stages the rows again (the phone draws meanwhile). A menu's rows are
  not bound; below stage 6 every notch is the phone's.
- **An arrival never steals focus from an interactive popover** (rows or a text draft): it waits beneath
  the top, one step back and without focus, and takes focus at the grace after the top's close — `DESIGN.md` §4.5's arrival/focus language. The §4.5
  grace applies when a popover appears over a window. **A box beneath a menu** gets its grace from the menu's close
  and focus at the grace's end, when the menu is cancelled and when a row is committed alike: until then taps and
  scrolls go to the window. An emergency closes a menu, a confirm and a deck as it closes
  any menu; over an ask it does nothing new (nothing raises one there).
- The window's paint stays suspended under an open popover (as today; banners out means no layered
  repaint). Close restores the under-pixels; the compositor's diff ships only what changed.
- Check marks are DRAWN (`Icons`), never glyphs (SYM002 refuses ☑; the Hold'em mark trap).
- **A notch in a body that pans** (a CONFIRM's body, a DECK, a card) is a copy and a fill in one mode-8 batch: the lines
  kept move in ONE copy inside the body's rect, detected from the frames before and after the paint (never a field);
  the line that enters is the fill; the frame, the title and the rows are not sent, and the scroll rule's thumb, which
  follows the scroll, is the diff's. The copy goes over a box beneath the card as well (an ask whose card row opened it,
  a notice on screen at Files' open): a copy is refused only where the body's pieces resolve to different disparities
  (`Compositor.declareShift`). A picture's lines kept by a notch stay drawn; a picture line that enters lands after it
  (§3.6). A notch at the body's end sends nothing.

### 3.6 Rendering
Text runs through the owner's `styledText` (its Font / Size / Style rows); decks from Claude use
the `Claude` Settings category (§6). Images are strips through the existing decoder/`Strips` path,
painted in a LATER flush behind a placeholder line (the first-flush rule, `DESIGN.md` §8.6). Charts
are `Draw` primitives. Every string is linted at spawn (the SYM002 coverage check as a runtime
function): our own words with a glyph the locked faces cannot draw refuse the spawn loudly; a deck's data and typed
lines show `?` for it, and the PC refuses an author's deck with such a glyph (exit 2).

### 3.7 Result protocol
An ASK's answer is an op on `notices` through `AppHost.act` (one door, recorded with who and when); a MENU and a
CONFIRM keep the loop callbacks (`onCommit`, `onClose`, the confirm's act) after the restore. There is no `PopoverResult`.
ASK answers are also written to the history sidecar (§5.4). A new spec with the same `thread`
supersedes the open one (its result is `superseded`).

### 3.8 Persistence and continuity
Persistent types survive a restart (the notification queue's re-enqueue path, generalized). An open
ASK's checked set and its typed line are this device's view state; only the answer is an op on the PC's question
record (`CONTRACT.md` §3.2, §2.4).
The replica shows every popover (it mirrors the frame); input arrives through `injectInput`.

### 3.9 Latency targets (the per-gesture rows on the glasses: §8, still spec)
| gesture | first flush | target |
|---|---:|---:|
| open, text only | ≤ 1 KB | ≤ 250 ms |
| a notch inside | ≤ 500 B | ≤ 120 ms |
| dismiss | ≤ 3 KB | ≤ 500 ms |
| a plane step (stack) | +155 B (simulator; §2.3's geometry) | in the same flush |
| an image block | its strips, later flush | stated as the pixels cost |

Measured on the simulator (POP P6e and P6eF, 352 and 480): a notch inside a box's body 100–173 B (a text card 140 / 165 B,
a chart card 143 / 142, a deck 161 / 147, a confirm's body 118 / 118, a card over a picture 100–173 B; over a box beneath
it 107–162 B at the four heights); scrolling past a 304×192 picture, nine notches, 973–1,093 / 950 B. Modeled with `CLAIMS.md`'s table (Measured on glass) (LE 2M medians): under 500 B is ~71 ms a
flush.

Measured on the simulator by `desktop --popover-check` (POP P7, P7G, P7c: the four heights; each flush whole as the
transport writes it — the batch, the bars, the tail: his journal's bytes — with the link's readout held; judged on contract 2
with Cached text on; contract 1 and Cached text off printed, not judged). Within the targets: a menu's open 955–963 B, a
notice's 622, an ask's 308–341, a confirm's second step 304; a confirm from a menu's row, the menu's close and its open in
one flush 1,206–1,237 B (judged as a dismiss) with its own rect 230 B (judged as an open); a deck from a menu's row, the
menu's close 438–732 B and its own first flush 938–943; every dismiss but one 438–732 B; a notch inside a body 51–163 B
(51: the status bar's echo alone, where the body fits); a cursor's notch 124–210 B (a menu's 126, a notice's rows 130, an
ask's checks 164, a radio ask's 210, a confirm's 124: since P7c a box's row pitch is never under its face's ink, so a row's
text goes as draws). The kinds with no target: a chart's open 886–1,970 B; a picture card's open 810–854 B, its picture
641–705 B in later flushes; the flushes after a notice's or an ask's open 1,102–1,288 B. The cases over their targets
are the check's open set (`REPLAN.md`, Open, not ordered): a card closed over the ask it came from, 3,246–4,279 B (4,077 at 352;
a cached rect's growth stops at a nearer plane's lens boxes, so at the lifted dim the content's rects go as draws). Still open
there, at 352 (the simulator's figures): the ask's own planned rect goes as pixels, 1,378 B (each lens's box of it runs 4×60 px
into the cursor row's band, a nearer plane), and the content rects ship bases of 783 and 1,102 B (chiefly the rows whose
records the ask's repaint drops, still lit beside its box; also one record the growth rule leaves in the base, and two
fills); and the opens over 1,024 B at 416 / 480, each the same planned-rect case (for a card, the cursor row's strip
beside it goes as pixels: on the content's plane one lens's box of it runs under the card's nearer plane): a card over
its ask and a text card 1,040 / 1,070 B, a long deck 1,068 / 1,145, Files' card's first flush 1,035 at 480. A notice's
timer steps send its strings as draws, a scrolled body's too: the bottom rule's scroll mark stands inside the bar's
inset, as the top rule's timer does (POP P7cF; `NoticeTimerRenderTest`). The plane
step is pinned by `OverlayCachedPaintTest`, not judged by the check. Modeled (LE 2M medians): 0.5–1.5 KB ~98 ms a flush, 3–6 KB ~276 ms.

## 4. Migration of the existing surfaces (inside the one build)
1. **MENU** — `MenuSurface` becomes the MENU type; Files' whole grammar is the regression suite.
2. **NOTICE** — `Notifications.kt` keeps the POLICY (queue, `+N`, coalescing, persistence,
   emergency, silent-mode 5 s variant, mark-read, deep-link tap); only the presentation moves.
   (Amended by `CONTRACT.md` §7.2: from S1 the policy — gating, coalescing, read state — lives in
   the PC's one notice record; the shell keeps the presentation.)
   History (the Notices window, `EXPLOSION.md` §7) remains a property of this type.
3. **CONFIRM** — one shape for every irreversible act (title, body, Cancel at rest, the act second);
   replaces the per-window shapes (Tmux TYPE_CONFIRM, Torrents' double confirm, Feed's Mark all read).
4. **PEEK** (not built) — a window level may declare `presentation = POPOVER`; the shell honours it when the
   content fits the cap and falls back to FULL when it does not. Long reading stays FULL (§2.4).
5. **DECK / ASK** — new; §5.

## 5. The Claude path

### 5.1 The deck (`deck.v1`, JSON; a `markdown` block for prose)
```json
{"id":"shortlist-0912","thread":"van-shortlist","title":"Shortlist · 9 Prevosts",
 "blocks":[{"t":"markdown","md":"**#16 1996 Marathon XL40** · $109,500 · TX\n- Series 60 · Allison · batteries 2025"},
           {"t":"chart","kind":"bars","unit":"$k","rows":[["#16",109.5],["#12",89.9]]},
           {"t":"image","path":"/home/user/van/coaches/16-1996-prevost-marathon-xl40/01.jpg"}],
 "rows":[{"t":"check","id":"16","label":"#16 Marathon"},{"t":"text","id":"other","label":"Other…"},{"t":"done"}]}
```
`rows` present ⇒ ASK, else DECK. Every deck is raised as a NOTICE (thread = the deck's) whose tap opens it; a
`widthCap` or a `notify` field is refused (`DeckParse`, in words). The `markdown` subset: headings, paragraphs, bullets, bold; tables reflow; links render as text.

### 5.2 The CLI — `damage-show` (stdlib Python, `~/.local/bin`, tracked under `tools/`)
`damage-show deck FILE|-` pushes and prints the id and a truthful status · `damage-show ask FILE`
pushes and blocks for the answer, printing it as JSON · `--wait ID` resumes a wait after the harness
cap · `--result ID` reads a stored answer · `damage-show list`. Exit codes (the Scout discipline):
0 shown or answered · 3 recorded, the phone not in reach now (never a word about the glasses) · 2 refused
(the lint reason on stderr) · 1 transport. It never claims Adam saw it. As built it
is one action, `decks show`, on loopback as the device `local`, raised as `claude`; the card goes by its address
(`decks/<id>`) and each presenter fetches it (`DeckFetch`); nothing new arrives without the PC (Claude runs there).

### 5.3 The skill — `~/.claude/skills/glass/SKILL.md` (a copy tracked under `tools/skill/`)
When to push (results, comparisons, a question with options); the deck format; the truths of the
display (≈52 chars per line at 480 wide, four heights, 16 grays, no colour); images 2–3 at most,
bright and landscape, each priced at seconds; **never invent a number in a chart**; ask through
`damage-show ask` instead of the terminal prompt when Adam is on glass; exit codes mean what they
say. Whether a Claude Code hook can route the built-in question tool to `damage-show ask` is a probe, not built.

### 5.4 History
`~/.damage/decks/<id>.json` and `<id>.answer.json`. Files lists the directory as a location
(`Claude`); opening a deck there spawns it as a DECK/ASK popover (the same renderer). Claude reads
answers back through `--result` or the file.

## 6. Settings
- **Global:** `Popover width` 248 · 320 · 400 · 480 · 608 (default 480), a deck's cap. No `Popover step` row (§3.4).
- **Claude** (a category owned by the shell's deck service, not a window): Font · Font size · Font style · Depth ·
  `Popover width` (`global` = Global's) · `Notify · deck` (per the notification-toggles rule). No `Ask on glass`.
- No per-app `Popover width`. Widths by kind: §3.3.

## 7. Tests, harnesses, gates
As built: `OverlayCachedPaintTest` over a real shell (the stack, the plane step in the open's flush, a notch as one
copy, over a box beneath and under a notice in its grace) · `PopoverDimTest` · `PopoverBlocksTest` · `FirstFlushTest`
· `ShellAskTest`, `ShellNoticeRecordTest`, `NoticeCoreTest`, `NoticeMirrorTest` · `DecksTest` · desktop
`ConfirmBoxTest`, `DeckParseTest`, `DeckPicturesTest`, `NoticeActionsTest` · the truth oracle on every settle ·
`OracleWalkTest` (a deck notched; a confirm of two steps opened over its menu, moved to its act and cancelled at its
first step; under the oracle at four heights) · the selfcheck's popover leg (a menu, a confirm that asks twice and is
cancelled at its second step, a card from Claude from its notice with a notch, an ask with a notice
arriving beneath it) · the snapshot's `08*` scenes · `desktop --popover-check DIR` (every box at four heights, both
contracts, Cached text on and off, priced against §3.9; `PopoverCheckTest`: two runs byte-equal, the FAILED cases
exactly the open list) · `tools/damage-show --selftest` (the CLI's exit codes 0–3 and its words against a stand-in
service on a loopback port it binds itself, in a temp data directory) · `python3 tools/lint.py` exits 0 · the
batteries per `CLAUDE.md` · `AskBoundShellTest` (an ask's notch drawn by the glasses at every height with no pixel of
the phone's in its rows, glass = truth; the list beneath CLEARed in the grace and named at the return; a tap acting on the
phone's row, the notch after each tick drawn from the new block; the card row's new words staged again before the next
notch, every frame of it on both lenses the picture before or the truth after; an ask taller than its box, its pan moved
at the list's edge, a notch inside the moved pan adopted at the lit row and a tap acting on it; the keyboard over the ask
a cover) · `RollbackAndBatchCapTest` (a lost flush's rollback under slide copies; a refused flush over a box body's notch
copy — the flush that carries it, or an earlier one while the copy is declared or after it landed — and a declared copy
in a round the hold loop takes back under a bound ask's held rows; boxes at disparity 0 and 4, glass = truth on both
lenses).

## 8. Build order (as built)
Built in stages, each landed on `main` with its record in `HANDOFF.md`, not in one pass: P1–P3 the modal stack, its
dim and the notice on it, the plane step; P4 the one confirm and decks; P5 an ask answered on the glasses; P6 the
Claude path (a card or an ask from a session on the PC, the card from its notice, its chart and pictures, the `Claude`
category, Files' `Claude` location, a notch inside a box as one copy); P7w the boxes' width and the notice's header;
P7 this record, `desktop --popover-check` and the selfcheck's leg; P7c a box's row pitch never under its face's ink (§3.9's
cursor and notch lines); P7d a cached rect's growth stopped at a nearer plane's lens boxes (§3.9: the close over an ask lower,
still over its bound); P8a the rollback pins on the compositor's rig (§7); P8b an ask's rows bound on the glasses at stage 6
(§3.5). **Still spec, named here only:** the rest of the check's open set (`REPLAN.md`, Open, not ordered); a menu's rows
bound; the measured walk on the glasses (`tools/glassdrive.py`)
and §3.9's per-gesture rows from it; PEEK; what P7w left not built; the MCP wrapper and the question-tool hook (§5.3).

## 9. Traps for the builder
- The `DESIGN.md` §4.5 grace and its queue-clearing exception; a box that looks the same before and after focus
  inverts the bug.
- A menu already open closes PROPERLY first (restore + onClose) or its pixels become the new box's
  "under" (review 2026-09-01 F1).
- Callbacks are loop-only (`EXPLOSION.md` §16.11); an async completion landing after the user moved on must not
  open over someone else's content (`openMenu`'s owner check).
- Every band from measured ink; the title rule painted before the title (`HANDOFF.md` §30).
- 248 not 250 (×4); the box plus disparity inside 16–624; clear the rect first.
- Drawn marks, not glyphs; SYM002 at spawn; `1/2` not `½`.
- The Bash cap: answers durable, `--wait` resumable; the CLI never says "seen".
- Never rebuild the jar under a running instance; one step per snap in the walk.

## 10. Open, to settle on glass
The disparity step (1 · 2 · 3) · the default deck width by eye · whether a dim arrival above an
ASK reads well · the open/dismiss latency per type against §3.9 · an MCP wrapper for the CLI later
(G2CC deferred it; same UX) · the question-tool hook probe (§5.3).
