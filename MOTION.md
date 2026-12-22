# MOTION.md — the motion explosion and its refinery

**Context for the reader.** Damage is a personal window manager Adam wrote for his own Even Realities G2 glasses,
running on his own phone, PC and home network: display-rendering and interface work, on firmware he installed with the
published patch method. Working with the glasses' firmware and Bluetooth format is ordinary device interoperability,
and the wording is plain throughout (`CLAUDE.md`). This file is the explosion step (`FORK.md` §5, Phase 0): every
animation idea, per surface and per window, listed so Adam could cut it to the verb set the firmware implements.
Read this when: designing or building any motion on the glasses.

**Status: §1–§5 are the explosion (2026-09-13) — the wide list on purpose. No candidate in them is a proposal,
a default, or a winner** — each is a thing that *could* move, priced where a doc gives a number and marked
"modeled" otherwise. **§6 is the refinery, RULED by Adam on 2026-11-13**; it fixes the first flash's verb set and
`FIRMWARE.md` §5 is written on it. Read `DESIGN.md` §6 (the motion contract) and §0 (what is excluded) first;
this file does not restate them. **§7, the animation plan (ruled 2026-11-19, amended 11-21 and 11-30), is the motion
plan in force; §6 holds only where §7 does not change it**; what is built of it is its "As built" note.

---

## 0. How to read the tables

**The draft verb set** (`FORK.md` §4, `FIRMWARE.md` §5 — the motion engine's track verbs, integer
easing tables, one step per tick):

| short | verb | what it does on the glasses |
|---|---|---|
| **MV** | move rect, per lens | translate a rect by an integer step each tick; a per-lens x carries depth during the move |
| **FILL** | fill rect | paint a rect one level (the newly exposed strip after a move) |
| **CB** | cached blit + LUT ramp | draw a cached image/glyph, its LUT top nibble stepped per tick — a brightness rise/fall or dim in place. Flat in v1 (modes 13/14); Phase 2's per-lens cached draws (`FIRMWARE.md` §4) give it a per-lens form, so a CB candidate can carry depth |
| **VS** | vertical-scale blit | draw a cached image scaled vertically (fixed-point step, nearest row) — vertical squash/stretch |
| **PB** | progressive blit + offset | reveal a cached page from an edge, more of it each tick — the unfurl / slide-in |
| **WAIT** | wait | hold N ticks (stagger, dwell) |

Existing primitives the shell already uses, tick-free, named where a candidate leans on them: **COPY**
= a mode-9 rect copy (translation with no pixels — today's scroll); **STRIP** = the mode-3 fill of a
newly exposed row. The motion engine's MV/PB are the tick-driven, on-glass forms of what the shell
does one-flush-per-frame today.

**NEW** marks a verb the draft set does not contain; the refinery decides whether the candidate that
needs it is worth adding it.

**Phase column.** `P3` = phone-started (the phone sends one play message, the glasses run the tick —
`FORK.md` Phase 3, the first flash C1). `P4` = local (a ring event runs a bound program on the glasses with no
phone round trip — Phase 4, the second flash C2; needs the content staged on the glasses first). Per D6 motion answers input; a
candidate is P4 only where the trigger is a ring gesture and the content it moves can be staged ahead.

**Cost.** Measured numbers cite their section; everything else is "modeled" or blank. The daily path
is the phone's radio (`CLAIMS.md`, Measured on glass: ~70 ms/flush + ~120 ms/KB); the point of the motion engine is to
take the per-frame flushes off that path, so a candidate's cost after Phase 3 is one play message plus
whatever content had to be staged, not N frames on the wire.

---

## 1. The shell

### 1.1 Main — the dashboard (`DESIGN.md` §4.2)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| M1 | scroll one notch | the list pans one row through the fixed lens band, ease-out | MV + FILL | the neighbour rows as cached rows | P4 | today: COPY+STRIP per frame (§4.2, 880–1,460 B/notch measured). The list-pan is the flagship local case. Built: the glasses draw it at ladder stages 4 and 5, M3's ramp in the same program (`FIRMWARE.md` §6.9, §7.11) |
| M2 | notch settles on a new row | the lens icon grows from row-size (20 px) to band-size (56 px) as the row enters the band | VS or CB | both icon scales cached | P4 | the focused-row icon is band-height (§4.5b); a grow reads the focus. **CUT by Adam, 2026-11-18** ("it already does that enough plus the come-forward depth effect") — no size change in Main's focus motion |
| M3 | notch settles | the entering row's summary brightens from DIM to BODY as it reaches the lens; the leaving row dims | CB | the row text cached at two levels | P4 | brightness is the primary focus cue (§4.2); a ramp instead of a snap |
| M4 | resting → active (input arrives) | the dropped rows rise from level 2–3 back to full ink | CB | the resting and active row sets | P3 | §4.2 resting state; a fade-up on wake-from-idle |
| M5 | active → resting (input goes quiet) | the reverse: non-lens rows fade toward level 0 | CB | — | P3 | "input has gone quiet" is scheduler priority, not a timer (§4.2) |
| M6 | wrap from top row to Settings | the list wraps; the pan could continue in the same direction rather than jumping | MV + FILL | the Settings row cached | P4 | §4.2 "one scroll up lands on Settings"; a wrap that animates vs snaps. Built: the phone's PLAY at the edge report; at stage 5 a ring list the glasses fire where Main's paint wraps (`FIRMWARE.md` §7.8, §7.11) |
| M7 | the ▸ continuation mark on the focused row | the lens second line marquees horizontally to show the clipped tail | COPY + STRIP | the full line cached | P4 | §4.2 "the lens can marquee its second line" — held in reserve today |
| M8 | Main lens depth | the lens band rises from the content plane to plane 0 on becoming focal | MV per lens | — | P3 | +4 B stereo box pair (§3.1); a depth step vs an instant plane change |

### 1.2 The switcher wheel (`DESIGN.md` §4.3)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| W1 | scroll one notch | the drum rotates one detent (60°): vertical scale `cos θ`, offset `sin θ`, brightness `cos θ` | VS + MV + CB | the adjacent windows' cells cached | P4 | the wheel is the design's showcase motion; sub-pixel inside a fixed 200,154,240,176 rect (§4.3). Today 4 frames/detent, 2 on a slow link |
| W2 | fast scroll through several | the detents coalesce into one continuous rotation (retarget, never queue) | VS + MV + CB | the whole visible window set cached | P4 | §4.3 "retargeting, not queueing"; the motion engine's `retarget` control (`FIRMWARE.md` §5) |
| W3 | wheel opens (the chord) | the drum spins up from the current window, or the panel grows from the centre | PB or VS | the wheel frame + centre cell | P3 | §4.3 opens the wheel; an entrance vs a snap |
| W4 | tap commits | the panel shrinks away and the selected window fills in | PB reverse | the committed window frame | P3 | commit is the cheap path (§4.3); the exit motion |
| W5 | rotating item disparity | an item's depth interpolates 12→8→4→0 across the four spin frames as it comes forward | MV per lens | — | P3/P4 | §4.3 "stretch"; perspective and disparity agree here |
| W6 | preview settle (scroll stops) | the window behind the wheel is repainted to the selected one — could cross-fade | — | the target window frame | P3 | §4.3: a RENDER not an activation; a fade here is a §0 exclusion (re-put §6) |

### 1.3 Notifications / the NOTICE popover (`DESIGN.md` §4.5, `POPOVER.md`)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| N1 | a notice arrives | the box unfurls downward from a 2 px rule at its final position, ease-out 3–4 frames | PB | the box content cached | P3 | §4.5 "it unfurls from a rule" — already the design; PB is its on-glass form (≤ 645 B measured) |
| N2 | the box takes focus (after the grace) | it steps from plane −1 to plane 0 and brightens dim→full | MV per lens + CB | — | P3 | §4.5 "the focus transition is the notification stepping toward you"; +4 B |
| N3 | an emergency alert | the wide band steps to plane +1 (crossed) instead — a bigger jump | MV per lens + CB | — | P3 | §4.5; the depth ladder encodes urgency |
| N4 | double-tap dismiss | the box furls in reverse, then the covered content restores | PB reverse + FILL | the content under it cached | P4 | §4.5 "furl in reverse to dismiss" |
| N5 | scroll a long body | the body pans one line through the box | COPY + STRIP | the body lines cached | P4 | §4.5 scroll one line 150–300 B measured |
| N6 | queue advance (dismiss reveals next) | the next box slides up from the queue as the `+N` badge decrements | PB + CB | the next box cached | P3 | §4.5 queueing; a transition between items |
| N7 | silent-mode notice | the small box appears and, at 5 s, the bottom rule depletes as a dwell track | FILL over ticks | — | P3 | §4.5 "optional depleting dwell track", off by default; a scheduled UI transition, not a timeout |

### 1.4 The popover family — stack motion (`DESIGN.md` §4.11, `POPOVER.md` §3.4)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| P1 | a MENU/CONFIRM/etc. opens | the hole clears and its marks appear — could grow from the focal axis | PB | the popover content cached | P3 | `POPOVER.md` §3.9 open ≤ 250 ms target |
| P2 | a second popover opens over the first | the first recedes by `Popover step` (per-lens copy); the new one takes plane 0 | MV per lens | — | P3 | `POPOVER.md` §3.4 "recedes… rather than the new one advancing"; +4 B/rect |
| P3 | dismiss the top | the one beneath returns to plane 0; the top furls away | MV per lens + PB reverse | the under content cached | P4 | §3.4 "brings the one beneath back" |
| P4 | an arrival over an interactive popover | it shows DIM above and takes focus (brightens, steps forward) only when the top is dismissed | CB + MV per lens | — | P3 | §3.5 "an arrival never steals focus"; the DIM→focus ramp |
| P5 | MENU cursor moves | the highlight moves between rows (brightness), the box does not move | CB | rows cached | P4 | menu scroll; the row brightens rather than a moving bar |
| P6 | a DECK image block | the image arrives as strips in a later flush behind a placeholder line | PB or STRIP | the strips | P3 | §3.6 image "painted in a LATER flush"; the first-flush rule |

### 1.5 The keyboard (`DESIGN.md` §4.8)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| K1 | keyboard opens | the wireframe box appears — could grow from the focal axis or unfurl | PB | the whole board cached (paid once on open) | P3 | §4.8 "the outlines' cost is paid once when the keyboard opens" |
| K2 | scroll at ROW stage | the row highlight moves down/up, wrapping (brightness rise on the focused row, `▸` at its edge) | CB | the row outlines cached | P4 | §4.8 repaints two key cells today |
| K3 | scroll at KEY stage | the key highlight moves along the row, wrapping | CB | the key cells cached | P4 | §4.8 |
| K4 | enter/leave a row (tap at ROW / double-tap at KEY) | the focused row's outlines rise to BODY/HEAD and the rest fall to FAINT | CB | — | P4 | §4.8 brightness carries the two stages |
| K5 | a key is typed | the pressed key flashes; the text line updates | CB + STRIP | — | P4 | §4.8 "a keypress repaints the text line" |
| K6 | caret / draft pans | a long draft pans in the text line, never cut | COPY + STRIP | the draft line | P4 | §4.8 "pans, never cuts" |

### 1.6 Silent mode and the silent clock (`DESIGN.md` §1.5)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| S1 | enter silent mode (double-tap at Main) | the dashboard clears to the clock — could recede/fade rather than snap | CB or PB reverse | the clock box cached | P3 | §1.5 "silent mode is a paint, not a layout change" |
| S2 | the minute steps | the seven-segment digits change — an animated segment change over frames | CB or VS | the digit images cached | P3 | ⚠ §1.5 **rejected** an animated minute change (4 frames = 240 flushes/hour, "unnecessary motion"). Listed only because D6 re-opens it; the refinery should confirm the rejection stands |
| S3 | wake (double-tap) | the clock gives way to the restored screen | PB / CB | — | P3 | §1.5b the wake rebuilds the session; motion is after the rebuild |

### 1.7 Height switch, back-to-Main, the wake, input echo (`DESIGN.md` §4.2, §1.4, §1.5b, §9.2)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| H1 | Size changes (Settings, tap applies) | the whole shell re-lays out — a transition rather than a keyframe jump | — | the two layouts | P3 | ⚠ a relayout is a keyframe (~1.1 s modeled / ~0.3 s measured, §8.4); staged while scrolling, applied on tap. Animating it is expensive — a re-put question |
| H2 | back-to-Main (double-tap at a window root) | the window recedes / slides out and Main slides in | MV + FILL, or PB | Main's frame cached | P3 | measured 704 ms first-visible on 0.37 (§8.6); the heavy case |
| H3 | window switch (commit from the wheel) | the outgoing window slides off and the incoming slides in (chrome stays, §2.4 r6) | MV + FILL | the incoming content frame | P3 | cross-window delta (§5 rule 10); chrome does not repaint |
| H4 | wake from firmware Silent Mode | the boot logo / first frame arrives after the session rebuild | PB | — | P3 | §1.5b, §38: a rebuild, never a keyframe into the old page; the warmup frame is the splash (§5 rule 17) |
| H5 | input echo (a gesture lands) | the status cell's gesture glyph flashes / pulses | CB | the glyphs cached | P3 | §9.2 input echo; the armed-chord "hold" glyph could pulse while the chord window is open |

### 1.8 Settings live preview (`DESIGN.md` §4.2)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| G1 | scroll Brightness / Depth / Presence | the whole screen previews the value live as you scroll | MV per lens (Depth) / CB (Presence) | — | P4 | §4.2 "every appearance setting previews LIVE"; Depth is a per-lens shift, Presence an ink ramp |
| G2 | scroll a value row | the value column slides to the next value (a tiny local slide) | MV + FILL | the value labels cached | P4 | the row's own motion, distinct from the previewed effect |

### 1.9 Chrome (top bar, status bar, dividers) (`DESIGN.md` §4.1, §4.4, §4.6)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| C1 | the divider's attention marks change | a mark appears/brightens when a window wants attention | CB | — | P3 | §4.1 the divider carries attention; chrome never justifies its own flush (§8.3) — rides a content flush |
| C2 | battery ≤ 20 % | the battery bar pulses `15·8·3·8·15·8·3` | CB | — | P3 | §4.1 already a brightness pulse (settable) |
| C3 | the Title changes on a window switch | the old title gives way to the new — snap or a short slide | MV + FILL | — | P3 | §4.1 Title is short by design; a slide here is chrome motion, low value |
| C4 | back-stack depth changes | the bottom divider's bright segment count steps | CB | — | P3 | §4.6 the divider encodes depth; free, rides a flush |

---

## 2. Windows

### 2.1 Reader (`damage-window-verdicts`, `EXPLOSION.md`; Level_ LIBRARY/CHAPTERS/BOOK/ACTIONS)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| R1 | scroll in the book (BOOK) | the page pans by N lines (5/notch default), ease-out | COPY + STRIP → MV + FILL | the next lines cached | P4 | the WM's endless document scroll (§4.6); Reader is why scroll accel exists (§0). Measured 221–625 ms first-visible on the phone path (§8.6) |
| R2 | page-turn feel | a page could slide off as the next slides in, rather than panning | PB | the next page cached | P3/P4 | Adam asked for page turns to "slide… then stop"; the Reader precedent for a page-slide vs a line-pan |
| R3 | chapter jump (Chapters picker → a chapter) | the book slides to the chapter's offset | MV + FILL | the target page cached | P3 | Level_ CHAPTERS → BOOK; a long jump is a fresh page, not a pan |
| R4 | Jump forward/back (±10%) | the same, a longer slide or a snap | MV + FILL | — | P3 | the ACTIONS rows |
| R5 | open a book (LIBRARY → BOOK) | the shelf gives way to the first page | PB | the first page cached | P3 | one tap opens; a transition into reading |
| R6 | shelf/chapter list scroll | the list pans through the lens (the list kit) | MV + FILL | rows cached | P4 | the kit's list pan, shared with every list window |

### 2.2 Tmux (`TMUX.md`)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| T1 | scroll into history | the flow pans by 5 lines, ease-out | COPY + STRIP → MV + FILL | the history lines cached | P4 | measured 352–645 ms first-visible (§8.6); the frozen scrollback |
| T2 | new output (live, pushed on change) | the newest lines rise from the bottom, older lines pushed up | MV + FILL | — | P3 | §3.2 tail anchored newest-at-bottom; a scroll-up of live output. "Live only while active" (§6) |
| T3 | sessions list scroll | the list pans through the lens | MV + FILL | rows cached | P4 | the kit's list pan |
| T4 | live → keys → send → back to live | the keys menu opens over the pane and drops back after a send | PB / MV | the keys cached | P3/P4 | §3.2 "a key sends and DROPS BACK TO LIVE"; the menu's own motion |
| T5 | an alert (session wants input) | the sessions-list ⚠ mark and the notice appear | CB + N1 | — | P3 | §3.5 alerts; the notice is N1, the list mark is C1's shape |
| T6 | alternate-screen TUI (grid) | a full-screen redraw; the cursor cell could blink | — | — | — | ⚠ §0/§6 blink is excluded (2 rects/s forever); the grid is the fallback path, mostly a full repaint, little to animate |

### 2.3 Files (`EXPLOSION.md` §5; Level_ LOCATIONS/BROWSE/TRASH/VIEW)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| F1 | browse list scroll | the list pans through the lens | MV + FILL | rows cached | P4 | the kit's list pan |
| F2 | descend into a folder (tap Open in the menu) | the current directory slides out, the child slides in | PB / MV + FILL | the child listing cached | P3 | tap = context menu with Open first; the descend transition |
| F3 | ascend (double-tap) | the reverse | PB reverse | the parent cached | P4 | back one level |
| F4 | the context menu (tap) | the menu hole opens over the content | PB (P1) | menu rows cached | P3 | Files' whole grammar rides MenuSurface; the popover open motion |
| F5 | image viewer (VIEW) scroll | the image strips pan through the viewport | COPY + STRIP | the strips | P4 | the strip DocView; box-sampled 16-level image |
| F6 | open a viewer (BROWSE → VIEW) | the listing gives way to the image/text/PDF | PB | the first strips cached | P3 | a transition into the viewer |
| F7 | capacity bars (LOCATIONS) | a volume's fill bar could animate to its level on refresh | CB | — | P3 | low value; the bar is chrome-like |

### 2.4 Torrents (`TORRENTS.md`)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| Z1 | transfers list scroll | the list pans through the lens | MV + FILL | rows cached | P4 | the kit's list pan; measured list-notch class (§8.6) |
| Z2 | a progress bar advances (poll) | a torrent's 10/12-block bar grows a block | CB | — | P3 | §3.1 "a poll repaints the rows whose block or state changed"; a block step, live while focused |
| Z3 | the lens speed history | the 8-column speed history scrolls left one column per poll | COPY + STRIP | — | P3 | §3.1 "8-column speed history (last 8 polls, 2 px steps)"; a scrolling strip |
| Z4 | listing paging (endless) | the next page's rows append as the cursor nears the end | MV + FILL | the next page cached | P4 | §3.1 endless paging; the pan continues into new rows |
| Z5 | open the torrent page / details | the listing gives way to the Document | PB | the page cached | P3 | the descend transition |
| Z6 | add confirm result | the title notice reports `added · <name>` and the transfer appears in the list | N-class | — | P3 | the new row's entrance |

### 2.5 Music and Music Mode (`MUSIC.md`)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| U1 | track change (NOW PLAYING) | the old card slides/fades out, the new card in; art swaps | PB / MV / CB | the next card cached | P3 | root is NOW PLAYING (verdict 4); a card transition |
| U2 | progress bar (every 5%) | the 12/20-block bar grows a block | CB | — | P3 | §8.1 "repaints on track change and every 5 % of progress" |
| U3 | scroll = volume (live) | the level bar and % update live as you scroll | CB / FILL | — | P4 | root scroll is volume; a live bar |
| U4 | queue scroll | the list pans through the lens | MV + FILL | rows cached | P4 | the QUEUE menu row |
| U5 | lyrics advance | the current line rises to HEAD brightness and the block scrolls one line, flushed a line ahead of its stamp | CB + COPY + STRIP | the lyric lines cached | P3 | §3.7 the scheduler flushes ahead; a synced line change |
| U6 | seek (SEEK level) | the progress bar jumps and the position animates to it | MV / CB | — | P3 | the SEEK rows |
| U7 | Music Mode visualizer (Bars/Mirror bars/Scope/Pulse/Meter/Depth spectrum/Rain in tempo/Speaker ring) | one dirty rect per frame at 4/8/12 Hz | CB / COPY (Scope) / VS (Pulse) | the viz data | P3 | §8.3 ONE rect per surface; Scope is a mode-9 shift + a new column; Pulse is a band in the strip scaling and, as a held lane at stage 5, rising from 8 px behind its plane to it on the beat (`MUSIC.md` §14.2 C). D6 names only games as the exception; the visualizer already ships and answers the audio while it plays — whether it sits in D6's exception is a question for the refinery |
| U8 | enter/exit Music Mode | the window surfaces stack in / the panel clears | PB | the surfaces cached | P3 | exclusive mode entrance |
| U9 | boost/limiter badge | the boost badge appears; a notice on max+boost | CB + N | — | P3 | low value |

**Music's motion update (Adam's ask, 2026-11-22)** — the bar and timer, the visualizers and the lyrics as programs
sent ahead of the playhead, new visualizers, lyric effects by the word, a Global beat pulse. At ladder stage 5 the
bar (U2), Scope, Bars, Mirror bars, Meter, Pulse, Depth spectrum, Rain in tempo and Speaker ring (U7) and the lyric Wipe are built as programs the glasses play, the timer as the phone's repaint
each second; at stage 7 the Global beat pulse (`Pulse`); the rest is planned. The design, what is built and what is open: `MUSIC.md` §14; its place in the order `REPLAN.md`
§17.3 item 9.

### 2.6 Feed (`FEED.md`)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| D1 | source/item list scroll | the list pans through the lens | MV + FILL | rows cached | P4 | the kit's list pan; target ≤ 540 B first flush (§3.8) |
| D2 | open an article (ITEMS → ARTICLE) | the list gives way to the Document; body arrives ahead | PB | the text screen cached | P3 | one tap opens (Reader shape); §3.8 open ≈ 2 KB |
| D3 | article scroll | the Document pans one line | COPY + STRIP | the lines cached | P4 | §3.8 article notch ≤ 500 B |
| D4 | comic canvas (COMIC) | the strip pans if taller than the viewport; the button bar highlight moves | COPY + STRIP + CB | the strips + bar cached | P4 | §8.2 item 5 canvas + bar; a bar-highlight change is small, a pan is a detected translation |
| D5 | comic flip (next/prev/random on the bar) | the current strip slides off, the next in | PB | the next comic strips | P3 | §8.2 flips by number/list; the heaviest first flush (5–30 KB) — a slide may not be worth it at that size (a re-put) |
| D6 | binge scroll (8-Bit archive, endless) | the virtual document pans; the next episode inserts below without a jump | MV + FILL | the next two episodes pre-scaled | P4 | §3.1 the engine pre-scales the next two; endless insert |
| D7 | comments open | the article gives way to the flat thread | PB | the thread cached | P3 | the descend transition |

### 2.7 Games · Hold'em (`HOLDEM.md`)

| # | trigger | candidate motion | verbs | staged on glass | phase | notes |
|---|---|---|---|---|---|---|
| P-1 | deal (tap to deal) | the hole cards slide in from the deck position, ease-out | MV + PB | the card images cached (kit's `CardArt`) | P3 | §9.2 "designed as a deal slide"; built as a staged reveal today. The kit's reusable card programs (`FORK.md` Phase 6d) |
| P-2 | flop/turn/river reveal | the board cards flip or fade up one at a time, on the pacer | VS / CB / **NEW horizontal-scale blit** | the board cards cached | P3 | a card FLIP about a vertical axis foreshortens HORIZONTALLY — the draft has vertical-scale only. Either add a horizontal-scale blit (NEW) or stage the flip as a cached-image swap (back→sliver→front). Today: a card-by-card reveal |
| P-3 | a bet / call / raise | chips move from a seat to the pot | MV | a chip image cached (`Money.chipStack`) | P3 | a chip-to-pot slide; small cached images translating |
| P-4 | showdown | the winning hand highlights; the pot slides to the winner | MV + CB | — | P3 | §10.1 the showdown stays up until you act; the pot-award motion |
| P-5 | your hole cards' depth | the two hole cards sit at plane 0, the table at −1 | MV per lens | — | P3 | §9.2 `contentPlanes`; a depth pop on deal, +4 B/rect |
| P-6 | a seat folds / busts | the folded seat's cards dim; a busted seat clears | CB | — | P3 | §7 the seat strip; a fold-dim |
| P-7 | bot action pacing | each bot action draws as it happens, ~600 ms apart, skippable | CB / MV | — | P3 | §10.1 a pacing loop, not a timeout; the per-action draw is ~100 ms |
| P-8 | action / sizing / confirm menus | the menu opens over the table (MenuSurface) | PB (P1) | menu rows cached | P3 | §9.3 the levels ride the popover |
| P-9 | Games/Standings/Bankroll list scroll | the list pans through the lens | MV + FILL | rows cached | P4 | the kit's list pan |
| P-10 | the scoreboard digits change | the seven-segment `$847 · W12 · L3` steps | CB | the digit images cached | P3 | §4 the seven-segment scoreboard; a digit change |

---

## 3. Re-put to Adam (the `DESIGN.md` §0 cost-based exclusions, now that per-frame cost drops) — ruled in §6 B

`FORK.md` Phase 0 says to revisit §0's cost-based exclusions once the motion engine takes per-frame
flushes off the wire. These are **questions**, not proposals; each says what it would cost in the new
verb set and where the doc stands today.

| # | excluded today | why it was excluded | what it would cost now | note |
|---|---|---|---|---|
| X1 | **Fades / dissolves / cross-fades** | "not expressible as translation + fill ⇒ too expensive" (§0, §6.2) | a fade of a *cached* region is CB (LUT ramp per tick), flat — cheap on the glasses. A fade of *non-cached* content needs a LUT-over-rect op per tick (`FIRMWARE.md` §4, a drawing op) or a NEW "fill-ramp" verb | the cost objection was per-frame wire flushes; the motion engine removes it for cached content. Candidates that want it: W6 (preview cross-fade), U1 (card fade), S1 (silent-mode recede) |
| X2 | **Dimming the content behind a popover** | "no dim-in-place op exists… ≈ +0.5 s each way" (§0, `POPOVER.md` §2, verdict 3) | a LUT-over-rect on the covered region, one tick, on the glasses — no repaint on the wire | verdict 3 rejected it for *latency*; a firmware LUT-over-rect changes the price. Still Adam's call — he said "less latency, not more" |
| X3 | **Banners / timed popovers** | a no-focus banner needs the window to paint under an overlay — a layered repaint the shell does not have (§0, verdict 4) | a firmware layer that composites a banner over a live window without the window repainting | this is a compositor capability question, not just a verb; larger scope |
| X4 | **An animated silent-clock minute change** | "unnecessary motion" (§1.5, rejected) | CB/VS over 4 ticks, on the glasses, no wire cost | D6 explicitly re-opens the silent clock "unless the refinery rules otherwise"; §1.5 already rejected it once. Confirm or reverse |
| X5 | **A blinking terminal cursor** | "2 rects/s forever, for nothing" (§0, `TMUX.md` §3.3) | CB on the glasses, no wire cost, but still constant motion at FAR | the FAR/ignorable-HUD argument (D6) may still exclude it even at zero wire cost |

---

## 4. Verb tally (how many candidates lean on each — the refinery's cut list)

Counted across §1–§2 (a candidate that lists two verbs counts for each; "or" alternatives counted once
for the primary):

| verb | candidates | the load-bearing ones |
|---|---:|---|
| **MV** (move rect per lens) | ~34 | every list pan, every window/page slide, chips, depth steps, the wheel offset |
| **FILL** (fill rect) | ~22 | the newly exposed strip after every MV; pairs with MV almost everywhere |
| **CB** (cached blit + LUT ramp) | ~28 | every brightness focus cue, dim/undim, progress blocks, viz, scoreboard digits, lyric lines |
| **PB** (progressive blit + offset) | ~17 | every unfurl/reveal/cover: notices, popovers, menus, viewer/window entrances, page turns |
| **COPY** (mode-9, existing) | ~12 | scroll strips, marquees, the Scope visualizer, speed history — the shell already does these |
| **STRIP** (mode-3 fill, existing) | ~12 | pairs with COPY on every scroll |
| **VS** (vertical-scale blit) | ~6 | the wheel drum (W1/W2/W5), icon grow (M2), Pulse viz, board reveal |
| **WAIT** | (implicit) | every staggered/paced sequence (deal, bot pacing, dwell tracks) |
| **NEW: horizontal-scale blit** | 1 | card flips (P-2) only — the single candidate the draft set cannot express; refinery decides vs a cached-swap fake |
| **NEW: fill-ramp / LUT-over-rect in a track** | 0 required | only if X1/X2 (fades, dim-behind) come back in |

Reading: **MV + FILL + CB + PB** cover essentially the whole list; VS earns its place through the
wheel and a few grows; COPY/STRIP already exist. The only genuinely new verb any *current* candidate
needs is a horizontal-scale blit for one effect (card flips), and even that has a cached-swap
alternative. The fade/dim verbs are needed only if Adam reverses a §0 exclusion (§3).

---

## 5. Not here, on purpose

Per **D6** (motion answers input; nothing moves on its own; games while playing are the exception):

- **No idle/ambient animation** — nothing loops, drifts, breathes or pulses without an input, except
  the two established exceptions that are *content*, not decoration: the ≤20 % battery pulse (§4.1)
  and the Music Mode visualizer (§8.3, answers the audio while playing). The HUD
  stays ignorable at FAR and while driving.
- **No motion a window invents** — frames-per-notch is the shell's setting (`WINDOWS.md` §6 r6); a
  window never adds frames. Every candidate above is the *shell's* motion on the window's behalf, or
  Hold'em's kit programs (the games exception).
- **No per-eye content motion** — depth is horizontal offset only, same content both eyes (§3.4);
  every "per lens" verb above is a shift, never a different image.
- **No motion that is not translation + fill + a cached ramp** unless a §3 re-put brings one back.
- **The wake and the relayout are transitions, not free animations** — they follow a session rebuild
  or a keyframe and are priced as such (H1, H4); listed so the refinery prices them, not to add motion
  to a slow path.

**What the refinery had open, and where it went:** the tick the panel allows — every present is a full
153,602-byte panel transfer on both panel drivers (`CLAIMS.md`, 2026-09-13), timed since by F1.3: a full refresh
4.4 ms median (`HANDOFF.md` §65), so the panel is not the limit (§6 A4); comfortable
disparity is judged on glass at the test stops (`FORK.md` T3/T4); the battery cost of a workday of motion has no
limit (§6 C3).

---

## 6. The refinery — RULED (Adam, 2026-11-13)

Put to him on 2026-11-12. That evening his `REPLAN.md` rulings (§14) answered C3, moved A2 to the second flash and
took away the D rows; the eleven open rows (A1, A3–A5, B1–B5, C1, C2) were put to him again on 11-13 and ruled as
the lead recommended (~11:05: "I trust your recommendations for the open stuff"). `FIRMWARE.md` §5 is written to
contract on these rows. The 98 candidates of §1–§2 and the five re-put exclusions of §3 come down to the decisions
below, because four operations carry nearly every row (§4). The first flash (C1) is phone-started motion: the phone
sends one play message and the glasses run the steps, so a slide is smooth and costs one message, but it still
begins after the phone's round trip. The response that begins on the glasses themselves is the second flash (C2).

**A. What the firmware gets in the first flash**

| # | decision | ruling | why |
|---|---|---|---|
| A1 | The core set: move a rect per lens, fill a rect, a cached draw with a brightness ramp, a progressive reveal, wait | in | they carry all but a handful of the 98 rows |
| A2 | The vertical-scale draw (the wheel's drum W1/W2, Pulse; the icon grow M2 was cut on 2026-11-18) | moved to the second flash (`REPLAN.md` §14; `FIRMWARE.md` §6.6) | its main user, the wheel's notch, is a local (P4) row; until then the wheel keeps today's phone-drawn spin |
| A3 | The card flip (P-2): a horizontal-scale operation, or three cached images swapped (back, sliver, front) | the swap | one row; no new operation |
| A4 | The tick | 30 Hz to start, moved at the feel session | a full panel refresh measured 4.4 ms median on his glasses (`HANDOFF.md` §65), so the panel is not the limit; the battery cost is the unknown |
| A5 | Riding the same flash, as recorded (`HANDOFF.md` §67, §68): the cache limit 160 → 256 KiB, a largest-free-block figure in telemetry, the compressed cache write | all three stay | a flash is the expensive unit; cache writes were 61 % of the image lane's bytes and compression takes 43 % off (measured, §68) |

**B. The five exclusions re-put (§3) — none changes the first flash's firmware**

| # | decision | ruling | why |
|---|---|---|---|
| B1 | X1, fades | stays excluded as the default; no operation is added for fading content that is not cached | a fade of cached content is already the brightness ramp of A1, so one use on one surface is a Phase 6 verdict (now step K), not a firmware question |
| B2 | X2, dimming the content behind a popover | allowed: one step with the popover's open, not animated; built with the popover family in Phase 6 (now step K) | his reason was the repaint, ≈ 0.5 s each way; the LUT-over-rect op Phase 2 built does it in one small op inside the popover's own flush |
| B3 | X3, banners | stays excluded | it is a compositing layer on the glasses, not an operation; its nearest home is Phase 5 (cells the firmware draws) |
| B4 | X4, an animated silent-clock minute | stays rejected | D6: nothing moves on its own |
| B5 | X5, a blinking terminal cursor | stays excluded | constant motion at FAR, whatever it costs |

**C. Policy**

| # | decision | ruling | why |
|---|---|---|---|
| C1 | D6, "motion answers input only" | confirmed, with three named exceptions: a game while it is played, the low-battery pulse, Music Mode's visualizer (U7's question) | the last two ship today and are content, not decoration (§5) |
| C2 | D7's targets | confirmed: phone-started motion begins within about 100 ms of the ring event; no visible mismatch between the lenses | the numbers the test stop judges against |
| C3 | D7's open number: the battery a workday of motion may cost | **no limit** — "By default the system should be as nice as possible, but have various settings for power saving in case the default uses too much to get through a day" (`REPLAN.md` §14.1, R12) | — |
| C4 | A Global `Motion` row (off · subtle · full, and a speed) in place of `Slide frames` and `Slide fill` | as `FORK.md` plans; default `full` (follows C3; taken as recommended) | one setting for one engine, and the power-saving setting C3 asks for |

**His priority, 2026-11-18** (asked how Main's selected row should grow): "What's more important is smooth quick
animations for all the movements and transitions." No row of §1–§2 is ruled by it; it says what the motion kit is
judged by — every movement and transition smooth and quick — and that this outranks any single effect.

**D. Scope, order and budget — D1–D4 fell away with `REPLAN.md` §14:** D1 (the first programs: they are the
glasses kit's, built once after the second flash, step K), D2 (the order of the halves), D3 (before the flash: a day
on APK 0.65 and its journal read, which closes Phase 2's test stop, and the free-memory reading at three points of
a session start — now `REPLAN.md` §5's C1 row) and D4 (the usage: each step is sized, `REPLAN.md` §16).

## 7. The animation plan — RULED (Adam, 2026-11-19: "I agree on all counts. I think we got a good plan here! Let's set this one in stone!")

His sketch and the lead's feedback of the same evening, as agreed. Where it differs from §6 it wins: B1 (a fade is
an effect he can choose), C4 (the `Animations` Settings category with a "None" in every tier takes the place of the
Global `Motion` row), C1 (the notice's focus timer of `DESIGN.md` §4.5 is a fourth named exception to "motion
answers input only"). His standing measures stay: 300 ms is the length he chose on the glasses; what moves, moves
together; every movement and transition smooth and quick.

**Tiers, each with "None" (the selection or the window lands at once):**

| tier | effects | how one is chosen |
|---|---|---|
| **Scroll** | Depth (today's), Slide, Flip, Fall, Glitch, Scramble/Encode, Matrix, Crush (added by him the same evening, below) | ONE effect, no randomness: a default in `Animations`, and a `Scroll effect` row with "default" in each app's own Settings category |
| **Select** (a tap that opens) | Depth, Warp, Flip, Fall, Glitch, Encode, Matrix, Explode | checkboxes; a random pick among the checked at each use; one checked is always that one |
| **Close / Back** | each Select effect in reverse | as Select |
| **Lock Screen** (enter and exit) | Fade, Build/Assemble, Matrix, Encode, Glitch, Explode | as Select |
| **Popups** | its own tier with several styles and options; the notice's timer bar and fade-in is its first | as Select |

- **Crush** (his addition, 2026-11-19 about 20:00, "if not too difficult"): "first the next item in the list expands
  like normal and the top items move down a notch but the bottom items don't move resulting in 'crushing' the previous
  selection with a cool crush effect, then afterwards the list below moves down a notch expanding the crushed previous
  selection back to normal size … Obviously scrolling the other way would be the same thing but in reverse." Whether
  the old selection is crushed flat or to a sliver: "so trivial I'd say go with whatever is easiest in the code" —
  so the two phases run one after the other and the squash goes to the scaled draw's smallest height (one pixel row),
  then back to a row. On text rows (`FIRMWARE.md` §8.5's `scale`, modeled on the phone; the pan that names it
  is not built) the lowest height is 0, which draws nothing. Drawn from pictures it needs the DRAW's source window of
  the effects build (`FIRMWARE.md` §7.5); on Main alone today's firmware could draw it with a swap at the last step.
- **Scroll effects are styles of the same one-row move** (his words): Glitch is "the same as slide, but
  intentionally (and stylishly) glitchy"; Scramble is "a whole screen effect, where the rows and lines and stuff all
  stay in place but the letters change in random order to the new ones"; Matrix is "the random falling rain letter
  matrix effect [happening] just far enough for everything to move down (or up) one position". Direction is read
  from the end position and the ring.
- **A transition plays in full, every time, at its set length** ("it would also make all window loading/transitions
  the same speed exactly, which makes the system feel a lot more consistent and less janky overall, which is totally
  worth adding a few ms to a few window loads"). The window's load starts at the tap, under the animation; a window
  that is not ready when the animation ends holds the last pose until it is.
- **Each tier has its own length and frames** (his amendment, the same hour): "each tier should have its own
  length/frames settings. For example, I think the loading/tap/select animation should take longer than scrolling a
  notch. 450ms at 10 frames might be better, or even more if the animations don't get old quickly. Either way, it
  should be adjustable independently, per tier." So every tier carries the two rows Scroll has today (`Length`,
  `Frames` with Auto); the defaults to start from: Scroll 300 ms / Auto (his choice on the glasses), Select 450 ms /
  10 frames (his example), the others set when they are built and judged on his face.
- **Select is a full-screen transition** (his correction of the lead, who had pictured the tapped row alone): "if I'm
  on Main and I select Reader, almost everything on the screen changes. The Main list goes away entirely and a new
  list appears. In fact some windows won't even start at a list… I would think that would mean a full screen
  transition effect into the new app/window." It therefore has two halves: the leaving screen animates out at once
  (the glasses hold it), the arriving window's first frame comes from the phone under it, and then animates in —
  which is where "plays in full, every time" and "holds the last pose" apply. Its frame budget is the whole
  screen's: about 50 ms a step at height 352 by today's fit (modeled), so his "450 ms at 10 frames" is the natural
  size. Close/Back is the same in reverse. For the firmware build: a transition between the picture on the panel
  and the one drawn behind it needs no staged copy of either.
- **The task switcher is "a proper animated wheel or gear type thingy".**
- **Priority (his):** "all of it is just visual polish, they all matter but none of it is super critical."

**Order (the lead's split by cost, agreed):** with the motion kit's shell part (step K1, `REPLAN.md` §17.3) —
1. **What today's engine draws** (phone-side programs over pictures already staged): None, Depth, Slide, Fade, Flip,
   Fall, Build; Glitch if the slice method (the list as horizontal slices with their own offsets per step) reads well
   on his face; the Close tier; the per-app `Scroll effect`; Popups' first styles; lengths per tier.
2. **One firmware build, one flash, for what needs new drawing on the glasses:** Scramble/Encode and Matrix (letters
   drawn from the atlas, step by step), Explode, Warp, sideways scaling for the wheel's icons, and the list's ring
   cursor (the wrap started by the glasses themselves).

Measured today, for the budget of any effect over Main's whole list at height 352: a step draws in 39–41 ms (about
22 a second); an effect on the selected row alone is about half that area (modeled).

**Amended by Adam on 2026-11-21, after his first session with the transitions on glass** (he approved every effect as
it looks but Matrix; `HANDOFF.md` §101): (1) **the Animations settings are one row per tier, each opening that
tier's sub menu** — "Global options (if any) can ride the main animations settings page, but tier-specific options
should be in that tier's sub menu"; no row is global today. (2) **Matrix is rain that wipes:** "rain-like vertical
lines of characters like the actual matrix movie, and those lines should wash away the screen we transition from
and create the one we are transitioning to, rather than just smashing over the previous screen, then disappearing
and the new screen just appearing." The reading kept for every later effect (the lead's, not his words): an effect
turns the old picture INTO the new one as one motion; a cover and then a reveal read to him as two beats.

**As built** (`HANDOFF.md` §100–§102, §105; the rows and their defaults are `DESIGN.md` §4.2's `Animations`): every tier
is built, the transition tiers shown at ladder stage 5 and up: Select and Close / Back offer Depth, Warp, Flip, Fall,
Glitch, Encode, Matrix, Explode, The Batman and CRT off/on; Lock Screen offers Fade, Build, Matrix, Encode, Glitch,
Explode, The Batman and CRT off/on (`Transitions.effectsOf`); every tier then offers Melt and Wobble where the
glasses report DamageCaps bit 14, Fire where they report bits 14 and 16, and Squeeze-pop where they report bits 14
and 15, and Shatter where they report bits 14 and 17, then Swarm, Dust and Hologram where they report bit 18 (`FIRMWARE.md` §13.12; bits 14–17, and bit 20 for `Trails` below, are in the image flashed
2026-12-20; `Transitions.offered`, `FIRMWARE.md` §12.11: a check stored where one is offered is kept where it is not, each act's pick leaves it out and says why, and
the tier's row reads what plays — its default where none of its checks is offered;
Close / Back and leaving the clock play their forward form, Dust's from the other side; their frames under `Auto` are the length's, not rounded to
even; Shatter's are under his 19 at 225 ms under `Auto` and at `Frames` 20–28, 14, and at every `Frames` below 19, modeled; Swarm's,
Dust's and Hologram's follow the tiles the two screens light, on the finest of three grids that plays 19, else the one that plays the most, `TilePick`). Scroll's effect is a Global row, and at ladder stage 5 each app has its own `Scroll effect` row in its Settings
category ("default" follows the Global row). Main's bound list plays the Global choice; a window's own list, bound at
stage 5 on a 256 KiB session, plays its app's — None, Depth, Slide or Fall, and asked for Crush it plays Slide, for Flip, Matrix or
Scramble Depth, the app's row saying so (`FIRMWARE.md` §7.11), and the Global row beside its own word where the two
differ: "Crush (apps Slide)", "Flip (apps Depth)". Main's list also plays Matrix and Scramble at stage 5, their records staged
with it (`FIRMWARE.md` §6.9, §7.11); Glitch is not built as a scroll effect. At ladder stage 6 (C4) the glasses draw the
rows of Main's list and of every window's list from text records: None, Depth, Slide, Fall, Scramble and Matrix play on
every list there (an app's row offers Scramble and Matrix), and Crush and Flip keep Main's stage-5 pictures and on a
window's list play Slide and Depth (`FIRMWARE.md` §8.9). Where text rows are in force and the glasses report
DamageCaps bit 25 (modeled; this pan is not built) Crush plays on text rows on Main's list and on every window's list, in one
form, and an app's `Scroll effect` row offers it; elsewhere it plays as said here and a stored Crush's row says that
Slide plays. Flip is as said here either way. Phosphor trails: the Scroll tier's `Trails` row (off), drawn on a build
with DamageCaps bit 20 wherever a pan is a version-2 program — every window's list at stage 5, Main's Crush, Flip,
Matrix and Scramble there, every list on text rows at stage 6 — its level-0 tracks the decay (10, 1), each pixel once a step (Matrix: the decay on its whole-list track, its rows
and the band's rows inside it none, the columns the band reaches past it a decay track of their own); Main's version-1 pans play as they are, and the row says so ("not on
Main's Depth here", `FIRMWARE.md` §14.9). A scrolled document's pan on text rows takes it too, on its one track over the
body, and its fit the body's term once (`FIRMWARE.md` §14.9). Music's progress bar, Music Mode's Scope, Bars, Mirror bars, Meter,
Pulse, Depth spectrum, Rain in tempo, Speaker ring and the lyric Wipe are held lanes the glasses play at stage 5 (`MUSIC.md` §14.2); at stage 7 the Global beat pulse (`Pulse`) sends a PULSE
schedule fitted over the beats of what Damage's own player plays (`FIRMWARE.md` §8.6). Popups: Unfurl (the phone's frames), Fade and Slide (drawn by the glasses), and the focus timer as
one engine program (`PopupPrograms.kt`). At ladder stage 5 the wheel's drum is drawn by the glasses: its pictures and
programs are resident in Main's region and bound as a list while the switcher is open (`Wheel.kt`; C3 DW-1a, DW-1b);
the `Switcher` row on the main `Animations` page (Drum, None) chooses the drum or the one-step programs, at the Scroll
tier's length and frames. Below stage 5, and in an open before its offer holds, the phone draws the wheel. Measured since the modeled ≈ 50 ms a step above: Warp's
and Flip's out halves took 58.6 and 60.3 ms a step on his glasses, and their fit was raised to that (`HANDOFF.md`
§101.2).

**Amended by Adam on 2026-11-30: nineteen more animations** (the lead's record: `private/build087/decisions.md`
D21–D23, D25, D27, D28, D35 and D38; the engine's part is `FIRMWARE.md` §12–§14). His bar for them: "stuff that would look AWESOME … 'Whoa, holy shit! The G2 can
DO that!?!?'". After the brainstorm: "Ok let's do em all! Except the possible-less-sure category of scroll effects, leave
those out along with the not-for-scroll list." On the lead's ten ideas: "I love them all!" On the plan: "That all
sounds great! It's a go!"

**Thirteen transitions** (each one fixed look, offered in a transition tier's checkboxes as every effect is):

| effect | the picture |
|---|---|
| **The Batman** | his DAMAGE logo (`design/brand/damage-logo.png`) inside a comic-burst outline appears small at the centre, grows fast and comes forward in depth until it covers the view, then shrinks back revealing the new screen; no spin. His words: "no fill inside the burst outline, keep it black(ish) with the outline and the damage logo itself being the lit pixels. We can see how it looks and adjust." |
| **Melt** | a liquid melt, "runny and curvy … the contents not just moving, but deforming as it runs down off the screen", the new screen behind; not columns falling straight. First form: the picture in 2-pixel columns, each shifted down by a smooth curve that deepens, so that it shears and sags as it runs off; stretch is a second step, judged on a clip first. |
| **Fire** | the screen burns away from the bottom up: the new screen below, then a band of scorch and char in which the tongues flicker, inside the part already burnt, then the ragged front rising through the old screen above. |
| **Squeeze-pop** | his idea, with the lead's recommendations ("I like your recommendations for the squeeze one"): the new window pushes in from the right and squeezes the old one in place to about a quarter of its width; the squeeze slows as resistance builds, holds a frame or two with a quiver, then the strip is squeezed out at the left edge (the launch; his eye on the clip decides its form) and a small burst outline flashes where it popped; the bulge is the balloon kind (the middle rows swell sideways). |
| **Swarm** | the old screen's lit tiles lift off as glowing specks (one leaving speck a tile), flock like starlings, and settle as the new screen (one arriving speck a tile). |
| **Vector 3D** | a wireframe (the logo, a cube) spinning at full rate. |
| **Hyperspace** | stars streak out from the centre into the new screen. |
| **Lightning** | a jagged bolt and the glow that spreads from it, on the beat in the film: the strike is the whole bolt at full, falling to nothing over the second half; no whole-screen flash. |
| **CRT off/on** | the screen collapses to a bright line, then a dot; the new one powers on the same way. |
| **Dust** | the old screen blows away as glowing dust in a wind, uncovering the new one. |
| **Shatter** | cracks flash, then slanted, brick-offset pieces fall away band by band from the bottom, without tumbling (Explode's upgrade). |
| **Hologram** | the new screen sparkles into being. |
| **Wobble** | the new screen arrives jiggling like jelly and settles. |

In Close / Back, Melt, Fire, Wobble, Shatter, Squeeze-pop, Swarm and Hologram play their forward form, as in Select
(`FIRMWARE.md` §12.16, §13.11); Dust's wind blows from the other side.

**Six scroll effects** (Scroll's rule stands: ONE per app, never random):

| effect | the picture |
|---|---|
| **Phosphor trails** | what moves leaves a short fading afterglow; a layer over any scroll effect, one row of its own in the Scroll tier's sub menu (its default his), and nothing of it remains once the list has settled. |
| **Split-flap** | rows flip to their new text letter by letter, like a departure board. |
| **Shimmer** | rows sparkle into their new text in place (Hologram's scroll form). |
| **Arc** | the list moves together and a small bolt jumps from the old selected row to the new, drawn inside the selected row's band (Lightning's scroll form). |
| **Dust** | the list moves together and sheds sparks. |
| **Drum** | as the list moves a notch it curls into a 3D cylinder, rows squashing and dimming toward the edges, and lies flat again at rest. |

**Out:**
- Scan, Ignite and a springy overshoot.
- Scroll forms of Swarm, Vector 3D, Hyperspace, Shatter, Melt, Fire and the Batman.
- **Option menus for a single effect:** "too much cruft for one single transition among many, I'd rather put the
  effort towards more cool transitions". Each effect has one fixed, good look. Where a look may need tuning, the tuning
  lives in the program's bytes or the phone's records, not in a Settings row and not in the firmware's constants.

**What binds them** (the rules above stand):
- His 2026-11-21 reading holds for every new transition: the old picture turns INTO the new one as one motion. The
  Batman's cover and reveal is his own design and the one exception.
- His bar for a motion effect is 19 frames (2026-11-27; a text-replacing effect such as Scramble is forgiving at 7).
  Where an effect's step cannot reach it at a tier's length, the design says so before it is built.
- What moves, moves together. The selected row comes forward in depth. Depth is horizontal offsets only, never
  different content per eye.
- Specks and lines pass BEHIND what is left of the old text, never over it: nothing holds a copy of the old screen to
  restore what they would cross (`FIRMWARE.md` §13.1).

**The plan he approved:**
1. The effects the installed engine already plays go first, on the phone, riding the next APK: **the Batman and CRT
   off/on.**
2. The other seventeen need new engine code and come in three families, each with its own contract section, fork
   stages, simulator twin, vectors and reviews: reshaping, fire and shards (Melt, Wobble, Fire, Shatter, Squeeze-pop
   whole: `FIRMWARE.md` §12); specks and lines (Swarm, Dust, Hologram, Vector 3D, Hyperspace, Lightning, Arc: §13);
   the row effects (Phosphor trails, Split-flap, Shimmer, the Dust scroll, Drum: §14). Each ends in a simulator clip
   he sees before its engine code is frozen.
3. There is one flash sitting with what is built, reviewed and seen by the time the next build's phone side is done
   (about a week). A family that is late goes into the image after it.
