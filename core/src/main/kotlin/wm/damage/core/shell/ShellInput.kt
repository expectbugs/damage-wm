// The shell's input: gestures and typed text, exclusive mode, the menu, the keyboard, the modes and the switcher.
// Extensions of `Shell`, cut from Shell.kt by tools/move_functions.py: the state they read and write, the nested
// types and the companion stay in Shell.kt.
package wm.damage.core.shell

import kotlinx.serialization.json.add
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.transport.effects
import wm.damage.core.util.Log
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg
import wm.damage.core.shell.Shell.SleepReason
import wm.damage.core.shell.Shell.Companion.CARD

// ------------------------------------------------------------------ input
/** A typed line from a replica (Transport.injectText). Offered to the
 *  FOCUSED window only; a window that accepts stages it behind its own
 *  confirm. Anything else is refused LOUDLY — a typed line must never
 *  vanish or park invisibly (the G2CC F10 lesson). */
internal fun Shell.handleTypedText(line: String) {
    val trimmed = line.trim()
    if (trimmed.isEmpty()) return
    // the menu owns the screen like the wheel does — a typed line landing
    // under it would open confirm surfaces OVER it (review 2026-09-01 F3)
    // the keyboard is open (§4.8): the replica's line IS the draft — a real
    // keyboard beat the ring to it — and it commits through the same path
    if (keyboard.open) {
        keyboard.setDraft(trimmed)
        commitKeyboard(trimmed)
        return
    }
    // POP P5F (review item 7): a focused ask takes the line, never the window under it — as its draft where it takes text
    // (painted; nothing is sent before Done), refused in words as a menu refuses it where it takes none
    val asked = notifications.current?.takeIf { it.ask != null && notifications.active && notifications.focused && !notifications.furlingOut }
    if (asked?.ask?.text != null) {
        asked.typed = trimmed
        paintNotification()
        scheduleSave()
        return
    }
    val w = if (mode == Mode.WINDOW && !switcher.open && !stack.box && asked == null) current else null
    val accepted = try {
        w?.onTypedText(trimmed) ?: false
    } catch (e: Exception) {
        Log.e("shell", "typed-text handler of ${w?.id} failed", e)
        false
    }
    if (!accepted) {
        val where = when {
            mode == Mode.SILENT -> "the shell is in silent mode"
            mode == Mode.EXCLUSIVE -> "${current?.name ?: "a window"} owns the screen (double-tap leaves it)"
            switcher.open -> "the switcher is open"
            menuConfirm != null -> "a confirm is open — answer it first"
            stack.top() == PopoverKind.DECK -> "${menu.current()?.title} is open — close it first"   // D144: the box by its own title
            menu.open -> "a menu is open — close it first"
            asked != null -> "an ask is open — answer it first"
            w == null -> "no window is focused"
            else -> "${w.name} does not accept typed text"
        }
        services.notifyInternal("type",
            "typed line not delivered — $where (focus a window that types, like Tmux)", answer = true)
        return
    }
    composeContent()
    scheduleSave()
}

internal fun Shell.handleInput(type: Int, source: Int) {
    if (testHold) releaseHold("an input event")     // the `hold=on` dev probe never outlives a gesture
    txb.end("an input event")                       // C3 stage TXB: nor does the txbench probe (the latest real input wins)
    // a ring event while the glasses are silent: the person is there —
    // check now rather than at the next pacing tick (§36, §37.0); the
    // input itself is handled normally, the surface stays current.
    // 0.64: an input event during a REST is its WAKE, and the waking event is CONSUMED (the P4
    // review's finding 2) — the panel is dark, so a ring tap would otherwise commit whatever the
    // cursor sits on, unseen (`DESIGN.md` §1.7's stray tap). Any input wakes: the ring, a temple, a
    // replica's key — tested here, before the ring-only filter. SILENT's path is as it was.
    when (sleep) {
        SleepReason.SILENT -> silentTick("input")
        SleepReason.REST -> {
            wakeFromRest("an input event (type $type, source $source) — the event is not delivered")
            return
        }
        null -> {}
    }
    // §1: the R1 ring is the ONLY input device — a temple brush must not
    // select or scroll. Text-region scroll events carry no source and
    // arrive as SRC_RING from the transport (G2_BLE_PROTOCOL.md §6.6).
    // 🔴 EXCEPT events 9/10: `Sys_ItemEvent.EventSource` is ABSENT for
    // them by firmware design (verified at instruction level — CLAUDE.md
    // "a long-press is UNATTRIBUTED"), so they always arrive source 0 and
    // this filter was discarding every real long-press: the switcher was
    // unreachable by either route while LongPressTest passed, because the
    // test harness supplied them with the flattering SRC_RING default
    // (found live 2026-08-31 — Adam: "I have yet to see the switcher at
    // all"). The bare-long-press-is-a-no-op default (§1.2) is what keeps
    // the temple, the second unattributed source, harmless here.
    val unattributed = type == EvenHubMsg.EV_RING_LONG_PRESS ||
        type == EvenHubMsg.EV_RING_LONG_PRESS_RELEASE
    if (!unattributed && source != EvenHubMsg.SRC_RING) {
        Log.i("shell", "non-ring gesture $type from source $source ignored (§1)")
        return
    }
    gestureBookkeeping(type)

    // EXCLUSIVE (§4.9): the same law as silent — everything swallowed
    // except double-tap, which returns to the window; the chord never arms
    if (mode == Mode.EXCLUSIVE) {
        chordArmedAtMs = 0L
        if (type == EvenHubMsg.EV_DOUBLE_CLICK) exitExclusiveMode()
        return
    }
    // SILENT: everything swallowed except double-tap (§1.5 — the gloves
    // fix). A long-press never arms the chord here (Adam, 2026-08-30):
    // gloves-on is exactly where accidental presses are the most common,
    // and double-tap must always mean wake.
    if (mode == Mode.SILENT) {
        chordArmedAtMs = 0L
        if (type == EvenHubMsg.EV_DOUBLE_CLICK) {
            val before = screenKey(wm.damage.core.motion.Transitions.Tier.LOCK)   // build C3 (DP2): leaving the silent clock is the Lock tier, reversed
            exitSilent()
            transitionAct(before, wm.damage.core.motion.Transitions.Tier.LOCK, reversed = true)
        }
        return
    }
    // §1.2/§1.3 revised 2026-08-30: with long-press OFF (the default) a
    // bare long-press is a no-op everywhere — it only ARMS the chord, the
    // release refreshes the window, and a double-tap inside it opens the
    // switcher. The ARMING event is the rare one, so no common gesture is
    // delayed or re-meant; a mistimed chord degrades to plain back.
    // Inside the open wheel §1.3's own grammar applies below (long-press
    // still cancels), so the chord never re-arms from the cancel.
    if (settings.longPress == ShellSettings.LongPress.OFF && !switcher.open) {
        when (type) {
            EvenHubMsg.EV_RING_LONG_PRESS -> {
                chordArmedAtMs = time.millis()
                return
            }
            EvenHubMsg.EV_RING_LONG_PRESS_RELEASE -> {
                // the window runs from letting go, when the release arrives
                if (chordArmedAtMs != 0L) chordArmedAtMs = time.millis()
                return
            }
            EvenHubMsg.EV_DOUBLE_CLICK -> {
                val armed = chordArmedAtMs != 0L &&
                    time.millis() - chordArmedAtMs <= chordWindowMs
                chordArmedAtMs = 0L
                if (armed) {
                    openSwitcher()
                    return
                }
                // not armed: an ordinary double-tap, routed below
            }
            else -> chordArmedAtMs = 0L    // any other gesture ends the chord
        }
    }
    // POP P5F (review item 4; D110 item 2's class: no box takes a tap on a dark panel), as ruled in D215: in the firmware's
    // Silent Mode a focused notice box of ANY kind — an ask, a notice's action rows, a deck's notice, a plain one — takes no
    // gesture, however it came to be up there (an arrival in the sleep shows the queue's head again): nothing he cannot see
    // is answered, started, dismissed or marked read. It waits as it is for the wake. Nor the keyboard (POP P6bF: over an ask
    // or a window, a tap types and its send key sends the line) or a menu (the sleep closed any that was up; one opened in the
    // sleep — an async completion, a window's own tap — would commit a row unseen). The chord's wheel, above, is a view change
    if (sleep != null && (keyboard.open || menu.open || notifications.active && notifications.focused)) {
        val box = if (keyboard.open) "the keyboard" else if (menu.open) "the menu" else "the box"
        journal.note("notice", "a gesture on the dark panel (type $type): $box takes none until the wake")
        return
    }
    // Notification holds focus: its own gesture table (§4.5) — unless the keyboard is open over it (POP P5: an ask's text row)
    if (notifications.active && notifications.focused && !keyboard.open) {
        handleNotificationGesture(type)
        return
    }
    // Floating context menu open (§16.11): scroll/tap/cancel — the chord
    // block above still runs first, so the wheel opens OVER a menu (which
    // cancels) and a bare long-press stays a no-op
    if (menu.open) {
        when (type) {
            EvenHubMsg.EV_SCROLL_TOP -> notchMenu(-1)
            EvenHubMsg.EV_SCROLL_BOTTOM -> notchMenu(1)
            EvenHubMsg.EV_CLICK -> if (stack.top() == PopoverKind.DECK) cancelMenu("his tap") else commitMenu()
            EvenHubMsg.EV_DOUBLE_CLICK, EvenHubMsg.EV_RING_LONG_PRESS -> cancelMenu("his cancel")
        }
        return
    }
    // The keyboard open (§4.8): row/key stages — the chord block above
    // still runs first, so the wheel opens OVER it (a cancel, draft kept)
    if (keyboard.open) {
        when (type) {
            EvenHubMsg.EV_SCROLL_TOP -> { keyboard.scroll(-1); paintKeyboard() }
            EvenHubMsg.EV_SCROLL_BOTTOM -> { keyboard.scroll(1); paintKeyboard() }
            EvenHubMsg.EV_CLICK -> tapKeyboard()
            EvenHubMsg.EV_DOUBLE_CLICK -> if (keyboard.back()) paintKeyboard() else cancelKeyboard()
            // reachable only with long-press ENABLED (the chord block ran
            // first): the menu's meaning, a cancel — the draft is kept
            EvenHubMsg.EV_RING_LONG_PRESS -> cancelKeyboard()
        }
        return
    }
    // Switcher open: §1.3 grammar
    if (switcher.open) {
        when (type) {
            EvenHubMsg.EV_SCROLL_TOP -> { switcher.scroll(-1, spinFrames()); paintSwitcherFrame(); wheelPhoneNotches++ }
            EvenHubMsg.EV_SCROLL_BOTTOM -> { switcher.scroll(1, spinFrames()); paintSwitcherFrame(); wheelPhoneNotches++ }
            EvenHubMsg.EV_CLICK -> commitSwitcher()
            EvenHubMsg.EV_RING_LONG_PRESS, EvenHubMsg.EV_DOUBLE_CLICK -> cancelSwitcher()
        }
        return
    }
    when (type) {
        // reachable only with long-press ENABLED; the default path to the
        // wheel is the chord block above (§1.3, 2026-08-30)
        EvenHubMsg.EV_RING_LONG_PRESS -> openSwitcher()
        EvenHubMsg.EV_SCROLL_TOP -> scrollFocused(-1)
        EvenHubMsg.EV_SCROLL_BOTTOM -> scrollFocused(1)
        EvenHubMsg.EV_CLICK -> tapFocused()
        EvenHubMsg.EV_DOUBLE_CLICK -> backFocused()
        EvenHubMsg.EV_RING_LONG_PRESS_RELEASE -> {}      // banked, unused (§1.2)
    }
}

/** What every gesture does before its own effect (decisions AF.3: one function, called by `handleInput` and by an
 *  adopted 115): the dev probes end, the input echo, the rest and the notice's grace restart, Main wakes, and a scroll
 *  or a tap ends the long-press chord. */
internal fun Shell.gestureBookkeeping(type: Int) {
    if (testHold) releaseHold("an input event")     // the `hold=on` dev probe never outlives a gesture
    txb.end("an input event")                       // C3 stage TXB: nor does the txbench probe (the latest real input wins)
    if (type == EvenHubMsg.EV_SCROLL_TOP || type == EvenHubMsg.EV_SCROLL_BOTTOM || type == EvenHubMsg.EV_CLICK) chordArmedAtMs = 0L
    val newEcho = when (type) {
        // a FIXED vocabulary (`InputEcho`): the status cell is measured for it
        EvenHubMsg.EV_CLICK -> InputEcho.TAP
        EvenHubMsg.EV_DOUBLE_CLICK -> InputEcho.DOUBLE
        EvenHubMsg.EV_SCROLL_TOP -> InputEcho.UP
        EvenHubMsg.EV_SCROLL_BOTTOM -> InputEcho.DOWN
        EvenHubMsg.EV_RING_LONG_PRESS -> InputEcho.HOLD
        // a bare release means "a touch ended" and follows almost every
        // swipe (HANDOFF.md §11): echoing it would permanently overwrite
        // the last real gesture, so it echoes only when a chord is armed
        EvenHubMsg.EV_RING_LONG_PRESS_RELEASE ->
            if (chordArmedAtMs != 0L) InputEcho.RELEASE else inputEcho
        else -> InputEcho.unknown(type)
    }
    if (newEcho != inputEcho) {
        inputEcho = newEcho          // input echo rides the next flush (§9.2)
        chromeDirty = true
    }
    // input restarts the grace and the rest transition (§4.5, §4.2)
    restGen++
    scheduleRest()
    if (main.resting) {
        main.resting = false
        if (mode == Mode.MAIN) composeContent()
    }
    if (notifications.active && !notifications.focused && !quiet) scheduleGrace()
}

private fun Shell.handleNotificationGesture(type: Int) {
    // POP P3b (D54 item 9; `POPOVER.md` §3.5): a box with rows takes the row cursor — scroll walks the body's hidden
    // lines and the rows, a tap on an action row starts it. The first row, and a tap on the body, are today's tap (below). A
    // box without rows keeps today's grammar exactly, and one folding away has no rows any more (D80 item 4)
    val shown = notifications.current
    // POP P5: an ask's box — scroll walks its body and rows, a tap acts on the row, a double tap dismisses it (ruling 2).
    // Nothing lands on it while it folds away: one Done is one answer
    if (shown?.ask != null) {
        if (notifications.furlingOut) return
        when (type) {
            EvenHubMsg.EV_SCROLL_TOP -> { notifications.moveCursor(-1, layout); paintNotification() }
            EvenHubMsg.EV_SCROLL_BOTTOM -> { notifications.moveCursor(1, layout); paintNotification() }
            EvenHubMsg.EV_CLICK -> askTap(shown)
            EvenHubMsg.EV_DOUBLE_CLICK -> dismissNotice(markRead = true)
            EvenHubMsg.EV_RING_LONG_PRESS -> dismissNotice(markRead = false)
        }
        return
    }
    if (shown != null && notifications.rowsOf(shown) > 0 && !notifications.furlingOut) {
        when (type) {
            EvenHubMsg.EV_SCROLL_TOP -> { notifications.moveCursor(-1, layout); paintNotification(); return }
            EvenHubMsg.EV_SCROLL_BOTTOM -> { notifications.moveCursor(1, layout); paintNotification(); return }
            EvenHubMsg.EV_CLICK -> if (notifications.row > 0) { actOnRow(shown, shown.actions[notifications.row - 1]); return }
        }
    }
    when (type) {
        EvenHubMsg.EV_CLICK -> {
            val n = notifications.current
            if (n != null && !n.emergency && n.doc != null) {
                openDeckNotice(n)                                       // POP P6b (ruling 1)
            } else if (n != null && !n.emergency && n.appId != null) {
                // opening the app is not clearing the queue: the next box
                // keeps its grace (§4.5 rule 1), so the tap meant for the
                // app just entered does not land on it (round 2, d2-10)
                dismissNotice(markRead = true, clearing = false, op = wm.damage.core.app.Notices.MARK_READ)
                val w = windows.firstOrNull { it.id == n.appId }
                if (w == null) {
                    // NO SILENT FAILURES: the notice is gone (read) — say
                    // why nothing opened instead of swallowing the tap
                    Log.w("shell", "notice tap: window '${n.appId}' is not registered here")
                    services.notifyInternal("shell",
                        "that notice's app (${n.appId}) is not available on this device", answer = true)
                } else {
                    commitWindow(w, ActivationSource.DEEP_LINK)
                    // §16.1: tap = commit + activate + open AT the item
                    n.target?.let { tryOpenTarget(w, it) }
                }
            } else {
                // emergencies and app-less notices: tap = dismiss (§4.5 —
                // "there's no app to switch to for those")
                dismissNotice(markRead = true)
            }
        }
        EvenHubMsg.EV_DOUBLE_CLICK -> dismissNotice(markRead = true)
        // reachable only with long-press ENABLED (§1.2 revised 2026-08-30):
        // by default the chord block consumed the event, and "park it
        // unread" is the chord (the wheel requeues the box, decision 6)
        EvenHubMsg.EV_RING_LONG_PRESS -> dismissNotice(markRead = false)
        EvenHubMsg.EV_SCROLL_TOP -> { notifications.scrollBody(-1, layout); paintNotification() }
        EvenHubMsg.EV_SCROLL_BOTTOM -> { notifications.scrollBody(1, layout); paintNotification() }
    }
}

/** POP P3b: a tap on an action row of the focused box — one start through the host's door; the row is dim and does not
 *  act until the answer ([noticeActionAnswered]). Nothing waits here and nothing is retried. */
private fun Shell.actOnRow(n: Notifications.Notice, a: Notifications.HostAction) {
    if (a.id in notifications.rowInert) return        // in flight, or done: the dim row is a visible no-op
    val door = noticeActions
    if (door == null) {
        Log.w("shell", "notice action '${a.id}' (${n.thread}): no door on this device — nothing sent")
        notifications.rowWords[a.id] = Notifications.NOT_HERE
        paintNotification()
        return
    }
    notifications.rowInert += a.id
    notifications.rowWords -= a.id                    // in flight: the last failure's words are not this tap's
    paintNotification()
    try {
        door.start(n, a) { done, words -> post(Msg.Run { noticeActionAnswered(n, a, done, words) }) }
    } catch (e: Exception) {
        Log.e("shell", "notice action '${a.id}' (${n.thread}) did not start", e)
        noticeActionAnswered(n, a, false, Notifications.NOT_SENT)
    }
}

/** POP P5: a tap on the focused ask's row — a choice ticks (a radio: the one), the text row opens the keyboard over the box,
 *  Done answers. On the body nothing happens. */
private fun Shell.askTap(n: Notifications.Notice) {
    val ask = n.ask ?: return
    val card = if (n.doc != null) 1 else 0                   // POP P6b (ruling 5): the card's row is the first
    val i = notifications.row - card
    when {
        notifications.row < 0 -> {}
        i < 0 -> askCard(n)
        i < ask.choices.size -> {
            val id = ask.choices[i].id
            n.picked = if (!ask.multi) setOf(id) else if (id in n.picked) n.picked - id else n.picked + id
            paintNotification()
            scheduleSave()
        }
        ask.text != null && i == ask.choices.size -> askKeyboard(n, ask.text)
        else -> askDone(n)
    }
}

/**
 * POP P6b (D209 ruling 1): a tap on a deck's notice. Its card here: the occurrence ends OPENED — his input on the record through
 * the notice's one door, sent once: the box leaves as a tap-through's does and does not come back — and the DECK form opens
 * with the card. Not here (on its way, the PC out of reach, refused): the box says so in words, nothing opens and nothing is
 * sent, and the card is asked for again.
 */
private fun Shell.openDeckNotice(n: Notifications.Notice) {
    val doc = n.deck ?: return deckNotHere(n)
    val spec = cardSpec(doc)
    dismissNotice(markRead = true, clearing = false, op = wm.damage.core.app.Notices.OPEN)
    if (!services.openMenu(spec, null)) {
        // not reached while a box takes taps (Main or a window, no keyboard, no wheel): said, never silent
        Log.w("shell", "the card ${n.doc} did not open after its notice's tap")
        services.notifyInternal("claude", "the card did not open here; the deck is kept on the PC", answer = true)
    }
}

/** POP P6b (ruling 5): the ask's card row — the card over the ask, which stays beneath it with its draft (the menu family's
 *  rule: the box beneath comes up at the card's close, its grace from there); nothing is sent. Not here: the row says so. */
private fun Shell.askCard(n: Notifications.Notice) {
    val doc = n.deck ?: return deckNotHere(n)
    if (!services.openMenu(cardSpec(doc), null)) {
        Log.w("shell", "the card ${n.doc} did not open over its ask")
        n.say = "The card cannot open here"
        composeContent()
    }
}

/** POP P6b: the card as the DECK form takes it — its title in the band where the title fits there whole, else (a title wider
 *  than the widest box) the band says [CARD] and the title is the card's first heading: nothing is cut. */
internal fun Shell.cardSpec(doc: DeckDoc): DeckSpec {
    for (b in doc.blocks) if (b is Block.Image && b.pixels == null) b.say = pictureWords(b)
    val spec = DeckSpec(doc.title, doc.blocks, data = true)
    return try { menu.requireFits(spec, layout); spec } catch (e: IllegalStateException) {
        Log.i("shell", "a card's title does not fit its band (${e.message}): drawn as its first heading")
        DeckSpec(CARD, listOf(Block.Heading(doc.title)) + doc.blocks, data = true)
    }
}

/** POP P6b (ruling 2): the card is not here — why, in words on the box (an ask's card row), and the card asked for again. */
private fun Shell.deckNotHere(n: Notifications.Notice) {
    val doc = n.doc ?: return
    n.say = deckFetch?.why(doc) ?: "This device fetches no cards from the PC"
    if (n.ask == null) notifications.scrollBody(-notifications.scroll, layout)   // the words are the body's first line
    if (n === notifications.current && !notifications.furlingOut) composeContent()   // the box's height may change: as a coalesce
}

/** POP P5 (ruling 7): the keyboard ON TOP of the ask, which stays where it is (beneath it, [PopoverStack.noticeBeneath]).
 *  Its commit puts the text in the ask's draft, and so does every cancel (POP P5F: `DESIGN.md` §4.8, "the draft is kept on
 *  cancel", his verdict — his double tap, the wheel, an emergency, the sleep, a new session, a new height); nothing is sent
 *  before Done. */
private fun Shell.askKeyboard(n: Notifications.Notice, label: String) {
    val ref = n.record
    settleSlidesForOverlay()
    keyboard.openWith(KeyboardSurface.Spec(label, n.typed, onCommit = { t -> askTyped(ref, t) }, onCancel = { t -> askTyped(ref, t) }),
        settings.keyboardLayout)
    updatePlanes()
    paintKeyboard()
}

/** The keyboard's text for the ask [ref] — into its box's draft (every close of that keyboard runs before anything requeues
 *  the box beneath it); one gone is said, not dropped. */
private fun Shell.askTyped(ref: wm.damage.core.app.NoticeRef?, text: String) {
    val n = notifications.current?.takeIf { it.ask != null && it.record == ref }
    if (n == null) {
        services.notifyInternal("ask", "the typed text was not used — that ask is no longer asked", answer = true)
        return
    }
    n.typed = text
}

/** POP P5: Done — one `answer` (the ticked choices in the ask's order, the typed text where it takes some), stamped with
 *  this input's time; the box folds away as a dismissal does and sends nothing else. Dim (no answer yet): a visible no-op. */
private fun Shell.askDone(n: Notifications.Notice) {
    val ask = n.ask ?: return
    val ref = n.record ?: return
    if (!NoticeSurface.answerable(n)) return
    val input = noticeInput
    if (input == null) {
        Log.w("shell", "answer to ${ref.id}: no notice record on this device — nothing sent")
        services.notifyInternal("ask", "your answer was not sent — this device has no notice record", answer = true)
        return
    }
    input.answer(ref, wm.damage.core.app.NoticeAnswer(ask.choices.map { it.id }.filter { it in n.picked },
        n.typed.takeIf { ask.text != null && it.isNotBlank() }), time.millis())
    dismissNotice(markRead = true, op = null)
}

/** POP P3b: the answer of [a], started on [n]'s box — on its row while that box (its thread, coalesced or shown again,
 *  with the same action) is up and draws its rows (a quiet form does not); otherwise not done is said as an answer notice,
 *  and done is in the log. */
private fun Shell.noticeActionAnswered(n: Notifications.Notice, a: Notifications.HostAction, done: Boolean, words: String) {
    Log.i("shell", "notice action '${a.id}' (${n.thread}): ${if (done) "done" else "not done"} — $words")
    val cur = notifications.current
    if (cur != null && cur.source == n.source && cur.thread == n.thread && a in cur.actions && !notifications.furlingOut && !quiet) {
        notifications.rowWords[a.id] = words
        if (done) notifications.rowInert += a.id else notifications.rowInert -= a.id
        paintNotification()
        return
    }
    // the words first: a quiet form shows one line, and the row's label alone took it (P3b-V2 finding 1)
    if (!done) services.notifyInternal(n.source.substringAfter('·').trim(), "$words · ${a.label}", answer = true)
}

private fun Shell.scrollFocused(delta: Int) {
    // C3 SC1 (the lead's part CD): a row that applies per notch goes through [applySettings], which composes the
    // content with the new value — the notch's one composition; a row that stages (Size, a host row: applied on the
    // tap) changes only its own text, composed here. Composing after both painted every applied notch twice (his
    // stage-5 session: an adjust notch's handler 56 ms against 28–30 for the acts that paint once, measured)
    if (mode == Mode.WINDOW && current === settingsWindow) {
        val staged = settingsWindow.adjustingStages
        if (settingsWindow.onScrollAdjust(delta)) {
            if (staged) composeContent()
            scheduleSave()
            return
        }
    }
    when (val v = focusedView()) {
        is WindowView.ListView -> {
            val n = v.rowCount()
            if (n <= 1) return
            v.model.cursor = (v.model.cursor + delta).mod(n)
            liftNotificationBox()
            startListSlide(delta)
        }
        is WindowView.DocView -> {
            val lines = kit.visibleLines(layout, v)
            val maxTop = maxOf(0, v.lineCount() - lines)
            val old = v.model.topLine
            val step = v.stepLines().coerceAtLeast(1) * docAccelFactor(v, delta)
            val top = (old + delta * step).coerceIn(0, maxTop)
            if (delta > 0 && top == maxTop && v.onPastEnd != null) { liftNotificationBox(); v.onPastEnd.invoke(); composeContent(); scheduleSave(); return }
            if (top == old) return
            v.model.topLine = top
            liftNotificationBox()
            startDocSlide(v, (top - old) * v.lineHeight)
        }
        is WindowView.CanvasView -> {
            val h = v.onScroll ?: return
            liftNotificationBox()
            h(delta)
            composeContent()
        }
        null -> {}
    }
    scheduleSave()
}

private fun Shell.docAccelFactor(v: WindowView.DocView, dir: Int): Int {
    if (!v.accel()) return 1
    val now = time.millis()
    val gap = now - docNotchMs
    docNotchMult = when {
        dir != docNotchDir -> 1
        gap <= 250 -> minOf(docNotchMult + 1, 6)
        gap > 500 -> 1
        else -> docNotchMult
    }
    docNotchMs = now
    docNotchDir = dir
    return docNotchMult
}

/** A fully-shown notification box floats ON the sliding band: putting the
 *  under snapshot back FIRST means the slide's blit-shift cannot smear box
 *  pixels through the band, and the furl cannot later restore pre-scroll
 *  content (review round 2 #A4). The box repaints on top after the step
 *  (pump step 3), re-capturing the freshly slid content. A null snapshot
 *  means the box is not currently painted over a captured base — nothing
 *  to lift. */
internal fun Shell.liftNotificationBox() {
    // an UNFURLING box is lifted like a shown one (round 3 S1) — only a
    // furl owns its snapshot strip by strip and must not be disturbed
    if (!notifications.active || notifications.furlingOut) return
    val lifted = notifications.surface.restoreUnderFinished(comp.composed) ?: return
    // the box's strings of this frame go with its pixels: a lift is followed by a slide that
    // moves the records under it, or by a requeue that never paints this rect again
    retire(lifted)
    comp.damage(lifted)
    boxLifted = true
}

private fun Shell.tapFocused() {
    if (mode == Mode.WINDOW && current === settingsWindow && settingsWindow.onTapAdjust()) {
        composeContent()
        scheduleSave()
        return
    }
    // build C3 (DP2): a tap that changes the screen is a Select. C3 X3 (decisions CD (b)): a tap Settings says changes no
    // screen (a row entering its adjust level, a row with nothing to open) plays no transition, so nothing is recorded
    val before = screenKey(wm.damage.core.motion.Transitions.Tier.SELECT,
        record = !(mode == Mode.WINDOW && current === settingsWindow && !settingsWindow.tapChangesScreen()))
    when (val v = focusedView()) {
        is WindowView.ListView -> v.onCommit(v.model.cursor)
        is WindowView.DocView -> v.onTap()
        is WindowView.CanvasView -> v.onTap?.invoke()
        else -> {}
    }
    composeContent()
    transitionAct(before, wm.damage.core.motion.Transitions.Tier.SELECT, reversed = false)
    scheduleSave()
}

private fun Shell.backFocused() {
    // build C3 (DP2): leaving a window or a level is a Back (Select reversed in time); entering the shell's silent
    // clock and leaving it are the Lock tier, leaving it reversed. C3 X4T item 3 (`C3-V2T-review.md` 3, decisions
    // AT (3)): no tier in Exclusive mode — no act follows there, so nothing is picked or recorded. C3 X3 (decisions CD
    // (b)): a Back that leaves Settings' adjust level changes one row, not the screen — nothing is recorded for it
    val before = screenKey(when (mode) {
        Mode.WINDOW -> wm.damage.core.motion.Transitions.Tier.BACK
        Mode.MAIN, Mode.SILENT -> wm.damage.core.motion.Transitions.Tier.LOCK
        Mode.EXCLUSIVE -> null
    }, record = !(mode == Mode.WINDOW && current === settingsWindow && settingsWindow.adjustingNow()))
    backFocusedInner()
    when (before.mode) {
        Mode.WINDOW -> transitionAct(before, wm.damage.core.motion.Transitions.Tier.BACK, reversed = true)
        Mode.MAIN -> transitionAct(before, wm.damage.core.motion.Transitions.Tier.LOCK, reversed = false)
        Mode.SILENT -> transitionAct(before, wm.damage.core.motion.Transitions.Tier.LOCK, reversed = true)
        Mode.EXCLUSIVE -> {}
    }
}

private fun Shell.backFocusedInner() {
    when (mode) {
        Mode.WINDOW -> {
            val w = current ?: return
            if (!w.back()) {
                val ret = backTarget?.takeIf { it !== w && it in windows }
                backTarget = null
                if (ret != null) {
                    // the §16.2 promise: back from a handed-off window's
                    // root returns to the CALLER (Files → Reader → back
                    // lands in Files), not Main — a RESUME of the caller,
                    // which is sitting exactly where it handed off
                    commitWindow(ret, ActivationSource.SWITCHER)
                    return
                }
                w.onDeactivate()
                mode = Mode.MAIN
                current = null
                syncLayout()  // §2: back to the global height with Main
            }
            composeContent()
        }
        Mode.MAIN -> enterSilent()
        Mode.SILENT -> exitSilent()
        Mode.EXCLUSIVE -> exitExclusiveMode()
    }
    scheduleSave()
}

internal fun Shell.focusedView(): WindowView? = when (mode) {
    Mode.MAIN -> main.view()
    Mode.WINDOW -> current?.view()
    Mode.SILENT, Mode.EXCLUSIVE -> null
}

// ------------------------------------------------------------------ exclusive (§4.9)
/** The focused window paints the WHOLE panel; one flush of everything. */
internal fun Shell.paintExclusiveFull() {
    val w = current ?: return
    // an entry from a menu commit or a deep link paints the whole panel twice in one frame
    // (the handler enters the mode, then the commit path composes the content)
    retire(Rect(0, 0, comp.width, comp.height))
    comp.composed.fillRect(Rect(0, 0, comp.width, comp.height), Level.BG)
    try {
        w.paintExclusive(comp.composed, layout.safe, full = true)
    } catch (e: Exception) {
        Log.e("shell", "paintExclusive of ${w.id} failed", e)
        raiseFault("window", "${w.id}: the exclusive paint failed: ${e.message ?: e::class.simpleName}", urgent = true)
    }
    comp.planes = emptyList()
    comp.damageAll()
    if (notifications.active) { notifications.surface.invalidateUnder(); paintNotification() }
}

/** Only the surfaces that moved — one rect each (the fid budget). */
internal fun Shell.paintExclusiveDelta() {
    val w = current ?: return
    // the frame this one replaces, for the same translation rule the
    // canvas path takes (§31): exclusive mode is the OTHER surface that
    // owns its damage, and a band that scrolls there — Music Mode's synced
    // lyrics advancing a line — is a translation like any other. One
    // buffer, one copy per frame; the detector only looks at bands big
    // enough for a copy to beat the diff.
    val safe = layout.safe
    val prev = exclusivePrev?.takeIf { it.w == safe.w && it.h == safe.h }
        ?: Gray8(safe.w, safe.h).also { exclusivePrev = it }
    prev.blit(comp.composed, safe, 0, 0)
    // 0.64 R1: what this frame has recorded so far. The window fills the bands it repaints and
    // only says which afterwards, so the drop that every other painter here makes BEFORE its
    // fill ([retire]) is made after this one, on the records that were there before it
    val rec = cachedText
    val olderDraws = rec?.frameDraws() ?: emptyList()
    val olderImages = rec?.frameImageDraws() ?: emptyList()
    val rects = try {
        w.paintExclusive(comp.composed, layout.safe, full = false)
    } catch (e: Exception) {
        Log.e("shell", "paintExclusive of ${w.id} failed", e)
        raiseFault("window", "${w.id}: the exclusive paint failed: ${e.message ?: e::class.simpleName}", urgent = true)
        emptyList()
    }
    if (rects.isEmpty()) return
    exclusiveRepaints++
    // with the window full two repaints of one band share a frame (modeled: the visualizer's
    // eight a second against a flush of 70 ms and up): the earlier paint's records under a rect this
    // paint returned are stale — a string that changed fails the band's proof, one that did not
    // ships twice
    rec?.dropOlderRecords(olderDraws, olderImages, rects)
    for (r in rects) comp.damage(r)
    for (r in rects) {
        if (r.h < 64 || !safe.contains(r)) continue
        declareTranslation(prev, Rect(r.x - safe.x, r.y - safe.y, r.w, r.h), r)
    }
    // the small notice box rides on top; its under-snapshot is only ever
    // used by a furl, which the quiet modes follow with a full repaint
    if (notifications.active) paintNotification()
}

internal fun Shell.enterExclusiveMode(w: DamageWindow): Boolean {
    if (mode != Mode.WINDOW || switcher.open || current !== w) {
        Log.w("shell", "enterExclusive('${w.id}') refused: mode=$mode switcher=${switcher.open} focused=${current?.id}")
        return false
    }
    dropKeyboard()
    dropMenu("a whole-panel mode")
    settleSlidesForOverlay()
    slides = emptyList()
    notifications.requeueCurrent()   // the small form shows it again, auto-dismissing (§1.5)
    mode = Mode.EXCLUSIVE
    try { w.onExclusive(true) } catch (e: Exception) { Log.e("shell", "onExclusive(true) of ${w.id}", e) }
    paintExclusiveFull()
    if (notifications.showNextIfIdle()) {
        paintNotification()
        scheduleSilentDismiss()
    }
    scheduleSave()
    return true
}

internal fun Shell.exitExclusiveMode() {
    if (mode != Mode.EXCLUSIVE) return
    mode = Mode.WINDOW
    current?.let { w -> try { w.onExclusive(false) } catch (e: Exception) { Log.e("shell", "onExclusive(false) of ${w.id}", e) } }
    notifications.requeueCurrent()
    composeFullSurface()
    comp.requestReseed("exclusive mode ended")
    if (notifications.showNextIfIdle()) {
        updatePlanes()
        paintNotification()
        scheduleGrace()
    }
    noticeInput?.reshowAsks()     // POP P5 (ruling 3): the small form's 5 s drop dropped them
    scheduleSave()
}

// ------------------------------------------------------------------ menu
/**
 * [r] of the composed surface is about to be painted over whole — an overlay's box, a region's
 * repaint, a restore from an under-snapshot. What this frame recorded there no longer describes
 * the surface, and a record that only reaches into it goes too: a cached draw cannot be clipped.
 * `Slide.paintInto` has done this for a strip since §41; until 0.64 every other painter left its
 * predecessor's records behind, and a frame that painted a region twice either refused the rect
 * (the context menu's box: pixels on 52 of 52 first paints on glass, `HANDOFF.md` §75.3) or
 * shipped each string twice. The rule for a painter in this file: a fill of a region that is
 * then painted again has a `retire` of that region before it.
 *
 * On the shell's own recorder ([cachedText], there whenever the host wrapped its rasterizer in
 * one), not `comp.cachedText`, which is null while no font is live. A null [r] is a surface
 * that is not up: nothing to drop.
 */
internal fun Shell.retire(r: Rect?) { if (r != null) cachedText?.dropRecords(r) }

/**
 * Stage P2, A1 site (a): the content behind the menu dims in the open's own flush (`POPOVER.md` §1 verdict 3 as
 * replaced; D15: ONE content rect, before the box is drawn, the bars not dimmed). The truth is mapped through
 * [PopoverDim.TABLE] and the compositor told ([Compositor.declareLut]): one mode-22 op on a contract-2 session, the
 * shadows replayed, so the diff after it sends the box alone. The text records under the rect are retired — their
 * pixels no longer match. `menu.dim` records the rect for site (b) and for a compose under the open box (which maps
 * the fresh content again, with no second op: the shadow already holds the first). With this call gone it stays null
 * and both of those do nothing. P2F: a dim already in force (a box replacing a box over it: a commit's confirm, an
 * async menu over an open one) is not declared again — a second table over the dimmed shadow halved it twice, and the
 * diff sent the whole content as pixels.
 */
internal fun Shell.dimUnderMenu() {
    // no mode 22 below contract 2 (or without DRAW2): the dim would be the whole content's repaint, twice — the
    // 0.5 s his verdict removed ("less latency, not more") — so there is none
    if (menu.dim != null || !comp.v2) return
    val r = layout.content
    retire(r)
    PopoverDim.apply(comp.composed, r)
    comp.declareLut(r, PopoverDim.TABLE)
    menu.dim = r
}

internal fun Shell.paintMenu() {
    retire(menu.rect(layout))          // the rows under the box, and the menu's own earlier paint of this frame
    menu.paint(comp.composed, layout)?.let { comp.damage(it) }
    chromeDirty = true
}

/**
 * POP P6e (ruling 2): one notch of the open box. A body that pans goes as a copy and a fill, the way a canvas does
 * ([paintCanvasOf]): its lines in sight ([MenuSurface.bodyRect]) are read before the paint and the translation DETECTED after it
 * ([declareTranslation]) — the kept lines, a picture's among them, travel in the copy; the line that enters is the diff's fill; an
 * entering picture line lands after it (the pump). The box's frame, title, rows and scroll rule are outside the rect. A cursor
 * that moves over fixed rows moves no body: the detector finds no shift (an unmoved frame matches best where it is), its diff
 * is the notch.
 */
private fun Shell.notchMenu(delta: Int) {
    val before = menu.bodyRect(layout)?.let { r ->
        r to (menuPrev?.takeIf { it.w == r.w && it.h == r.h } ?: Gray8(r.w, r.h).also { menuPrev = it }).also { it.blit(comp.composed, r, 0, 0) } }
    menu.scroll(delta, layout)
    paintMenu()
    before?.let { (body, prev) -> declareTranslation(prev, Rect(0, 0, body.w, body.h), body) }
}

/** Close + restore what the menu covered; the box beneath it comes up, or a box that waited in the queue shows, with
 *  its grace (P3a). [keepDim] (P2F): the dim stays in force for the
 *  box that follows over it — the box's own capture, the content as dimmed, is put back, and the caller composes. */
internal fun Shell.closeMenuSurface(restore: Boolean, keepDim: Boolean = false): MenuSurface.Spec? {
    if (!menu.open) return null
    // P3a (D67, grace rule 1 whole): every close brings the box beneath up with its grace from this flush — at the
    // content's plane, focus at the grace's end — as any box that appears over a window. A close that keeps the dim
    // for a box over it (a commit's, a cancel-first) leaves it beneath: [commitMenu] arms the grace after the handler
    val beneath = stack.noticeBeneath && !keepDim
    val dimmed = menu.dim?.takeIf { !keepDim }
    val s = menu.close(keepDim)
    if (restore && dimmed != null) {
        // A1 site (b): the dismiss's repaint — a dim table merges levels, so it cannot be undone on the glasses; the
        // content is composed again and the diff sends what differs from the dimmed shadow (P8/K4 may swap this one
        // call for a draw by the glasses: `POP-P0-design.md` §4). Removing the dim deletes this branch.
        menu.invalidateUnder()
        composeContent()
    } else if (restore) {
        val r = menu.restoreUnderFinished(comp.composed)
        // the content's pixels are back; the menu's strings of this frame are not on them
        if (r != null) { retire(r); comp.damage(r) } else composeContent()
    } else {
        menu.invalidateUnder()
    }
    updatePlanes()
    if (beneath || notifications.showNextIfIdle()) {
        updatePlanes()
        paintNotification()
        if (!quiet) scheduleGrace()
    }
    chromeDirty = true
    return s
}

private fun Shell.commitMenu() {
    val s = menu.current() ?: return
    val idx = menu.selected()
    if (s.items.getOrNull(idx)?.enabled != true) return   // a dim row is a visible no-op
    val beneath = stack.noticeBeneath
    // P2F (the first review of P2, finding 2): the dim stays over the handler's run — a confirm it opens (Files' trash,
    // Torrents' delete chain, Feed's "Mark all read") goes over the same table, its open the box alone
    closeMenuSurface(restore = true, keepDim = true)
    if (s is ConfirmSpec) confirmNote(s, when {
        idx != ConfirmSpec.ACT -> "cancelled — nothing done"
        s.confirm.double && !s.second -> "the act tapped — asked again"
        else -> "the act tapped"
    })
    try {
        s.onCommit(idx)
    } catch (e: Exception) {
        Log.e("shell", "menu commit failed", e)
        raiseFault("menu", "action failed: ${e.message}")      // P7 item 2: a failure, shown whatever the row says
    }
    if (!menu.open) menu.dim = null   // no box follows: this compose is the dismiss's repaint (site (b)), undimmed
    composeContent()
    askHeldRender()                   // what it asked for may be a new height, which this compose does not lay out (P4a-V2 note 3)
    // P3a (D67): the box that sat beneath, with no menu after the handler, is up in this compose — its grace from this
    // flush, focus at its end. A confirm the handler opened keeps it beneath; the keyboard it opened, or the whole-panel
    // mode it entered, sent it back to the queue
    if (beneath) scheduleGrace()     // [graceRuns] holds the rest: up, unfurled, no focus, not furling, not quiet, not beneath
    scheduleSave()
}

internal fun Shell.cancelMenu(why: String, keepDim: Boolean = false) {
    menuDropped(closeMenuSurface(restore = true, keepDim = keepDim) ?: return, why)
    scheduleSave()
}

private fun Shell.askHeldRender() { heldRender?.let { heldRender = null; post(Msg.Invalidate(it)) } }

/** The box's end where the caller repaints the panel itself. */
internal fun Shell.dropMenu(why: String) {
    if (!menu.open) return
    val s = menu.close()
    menu.invalidateUnder()
    menuDropped(s, why)
}

/** After every close that is not a commit ([why]): a confirm's end is said in the journal, then the spec's own handler. */
internal fun Shell.menuDropped(s: MenuSurface.Spec?, why: String) {
    if (s == null) return
    askHeldRender()
    if (s is ConfirmSpec) confirmNote(s, "closed — $why: nothing done")
    try {
        s.onClose?.invoke()
    } catch (e: Exception) {
        Log.e("shell", "menu close handler failed ($why)", e)
    }
}

/** P4a: a confirm's line in the journal — its title and its end, never its body (a typed line can be in it). */
private fun Shell.confirmNote(s: ConfirmSpec, what: String) =
    journal.note("confirm", "'${s.title}'${if (s.second) ", second step" else ""}: $what")

// ------------------------------------------------------------------ keyboard (§4.8)
internal fun Shell.paintKeyboard() {
    retire(keyboard.rect(layout))
    keyboard.paint(comp.composed, layout)?.let { comp.damage(it) }
    chromeDirty = true
}

/** Close + restore what the keyboard covered; a box that waited behind it
 *  shows with its grace (the menu's decision-6 shape). */
private fun Shell.closeKeyboardSurface(restore: Boolean): KeyboardSurface.Spec? {
    if (!keyboard.open) return null
    val beneath = stack.noticeBeneath       // POP P5: an ask's box under it (its text row's keyboard) comes up
    val s = keyboard.close()
    if (restore) {
        val r = keyboard.restoreUnderFinished(comp.composed)
        if (r != null) { retire(r); comp.damage(r) } else composeContent()
    } else {
        keyboard.invalidateUnder()
    }
    updatePlanes()
    if (beneath || notifications.showNextIfIdle()) {
        updatePlanes()
        paintNotification()
        if (!quiet) scheduleGrace()
    }
    chromeDirty = true
    return s
}

private fun Shell.tapKeyboard() {
    when (val t = keyboard.tap()) {
        is KeyboardSurface.Tap.Commit -> commitKeyboard(t.text)
        is KeyboardSurface.Tap.Extra -> {
            val s = keyboard.current()
            try {
                s?.onExtra?.invoke(t.id)
            } catch (e: Exception) {
                Log.e("shell", "keyboard live key failed", e)
                raiseFault("keyboard", "key failed: ${e.message}")   // P7 item 2, as `commitMenu`
            }
            paintKeyboard()
        }
        KeyboardSurface.Tap.None -> paintKeyboard()
    }
    scheduleSave()
}

private fun Shell.commitKeyboard(text: String) {
    val s = closeKeyboardSurface(restore = true) ?: return
    try {
        s.onCommit(text)
    } catch (e: Exception) {
        Log.e("shell", "keyboard commit failed", e)
        raiseFault("keyboard", "typed text failed: ${e.message}")   // P7 item 2, as `commitMenu`
    }
    composeContent()
    scheduleSave()
}

/** The cancel path (double-tap at ROW, the wheel, an emergency): the
 *  draft goes back to the requester — kept, per Adam's verdict. */
internal fun Shell.cancelKeyboard() {
    val draft = keyboard.draft
    val s = closeKeyboardSurface(restore = true) ?: return
    try {
        s.onCancel?.invoke(draft)
    } catch (e: Exception) {
        Log.e("shell", "keyboard cancel handler failed", e)
    }
    scheduleSave()
}

/** Drop the keyboard WITHOUT restoring (the whole surface repaints —
 *  silent entry, a relayout): the draft still goes back. */
internal fun Shell.dropKeyboard() {
    if (!keyboard.open) return
    val draft = keyboard.draft
    val s = keyboard.close()
    keyboard.invalidateUnder()
    try {
        s?.onCancel?.invoke(draft)
    } catch (e: Exception) {
        Log.e("shell", "keyboard cancel handler failed", e)
    }
}

/** §16.1: run [w].open(target) on the commit path; unresolvable or
 *  unsupported targets are reported LOUDLY, never swallowed. */
internal fun Shell.tryOpenTarget(w: DamageWindow, target: String) {
    val ok = try {
        w.open(target)
    } catch (e: Exception) {
        Log.e("shell", "open('$target') in ${w.id} failed", e)
        false
    }
    if (!ok) {
        services.notifyInternal(w.id, "couldn't open the requested item ($target) — it may be gone", answer = true)
    }
    composeContent()
    scheduleSave()
}

// ------------------------------------------------------------------ modes
/** Focus [w]. [from] carries WHY (§HOLDEM.md §3, Adam 2026-09-04): the
 *  switcher and a hand-off RESUME, Main asks for the window's root list. */
internal fun Shell.commitWindow(w: DamageWindow, from: ActivationSource) {
    // an EXPLICIT navigation ends any pending hand-off return (§16.2);
    // openWindow re-sets it right after when IT is the caller
    backTarget = null
    val leftWhole = mode == Mode.EXCLUSIVE   // POP P5 (D144): a box shown there in the small form takes its grace here
    if (leftWhole) noticeInput?.reshowAsks()  // POP P5 (ruling 3): and the asks its 5 s drop dropped come again
    if (mode == Mode.EXCLUSIVE) {
        // a commit from under exclusive mode (a synced hand-off): leave it first
        mode = Mode.WINDOW
        current?.let { c -> try { c.onExclusive(false) } catch (e: Exception) { Log.e("shell", "onExclusive(false)", e) } }
    }
    if (switcher.open) {
        switcher.close()
        previewPainted = null
    }
    // a window change repaints the whole content — no under-restore
    if (menu.open) menuDropped(closeMenuSurface(restore = false), "a window opened")
    dropKeyboard()                    // never carried into another window (§4.8)
    if (w === current && mode == Mode.WINDOW) {
        // already focused: no re-activation (§4.3) — but Main still MEANS
        // "show me the root list", so the navigation happens either way
        if (from == ActivationSource.MAIN) w.onActivate(services, from)
        composeContent()      // e.g. committing the switcher to the current
        if (leftWhole && notifications.active && !notifications.focused) scheduleGrace()   // POP P5 (D144), as below
        return                // window must still erase the panel
    }
    current?.onDeactivate()
    current = w
    mode = Mode.WINDOW
    recency.remove(w)
    recency.add(0, w)
    w.dirty = false
    w.onActivate(services, from)
    // activation auto-marks that app's notifications read (§4.5) — commit
    // only; preview never does this
    activated(w, from)
    syncLayout()              // §2: the window's preferred height, on FOCUS
    composeContent()
    // POP P5 (D144): a box the whole-panel mode showed in its small form is up in the window form now, unfocused —
    // its grace starts here, as at any other way out of that mode ([exitExclusiveMode])
    if (leftWhole && notifications.active && !notifications.focused) scheduleGrace()
    scheduleSave()
}

private fun Shell.enterSilent() {
    mode = Mode.SILENT
    dropKeyboard()                    // silent repaints everything itself (§4.8)
    dropMenu("silent mode")           // silent repaints everything itself
    settleSlidesForOverlay()
    slides = emptyList()
    // an on-screen box goes back to the queue UNREAD; silent shows its own
    // smaller form, one at a time, auto-dismissing (§1.5/§4.5)
    notifications.requeueCurrent()
    val c = wallClock()
    retire(Rect(0, 0, comp.width, comp.height))
    SilentMode.paintAll(comp.composed, layout, c.hh, c.mm, settings.silentClock, silentSmallPainter(c))
    comp.planes = emptyList()
    comp.damageAll()
    if (notifications.showNextIfIdle()) {
        paintNotification()
        scheduleSilentDismiss()
    }
    scheduleSave()
}

private fun Shell.exitSilent() {
    mode = Mode.MAIN
    main.resting = false
    syncLayout()              // §2: silent kept the old window's layout
    composeFullSurface()
    if (notifications.active && !notifications.focused) scheduleGrace()
    noticeInput?.reshowAsks()     // POP P5 (ruling 3): the silent clock's 5 s drop dropped them
    scheduleSave()
}

// ------------------------------------------------------------------ switcher
private fun Shell.openSwitcher() {
    if (menu.open) cancelMenu("the wheel")   // the wheel displaces the menu (§16.11)
    if (keyboard.open) cancelKeyboard()   // … and the keyboard (§4.8, draft kept)
    settleSlidesForOverlay()
    // decision 6 (HANDOFF.md §8.1): the wheel owns the screen. A box on
    // screen goes back to the queue unread, unshown until the wheel closes;
    // a box mid-furl finishes at once and stays dismissed.
    if (notifications.active) {
        if (notifications.furlingOut) {
            notifications.surface.restoreUnderFinished(comp.composed)?.let { retire(it); comp.damage(it) }
            notifications.abandonFurl()
        } else {
            liftNotificationBox()
            notifications.requeueCurrent()
        }
        boxLifted = false
    }
    switcher.openWith(if (mode == Mode.WINDOW) current else null, recency)
    previewPainted = null
    updatePlanes()
    paintSwitcherFrame()
}

private fun Shell.commitSwitcher() {
    val sel = switcher.selected() ?: return cancelSwitcher()
    val target = sel.window
    switcher.close()
    previewPainted = null
    if (target == null) {
        backTarget = null     // explicit navigation ends a pending hand-off
        current?.onDeactivate()
        current = null
        mode = Mode.MAIN
        syncLayout()          // §2: back to the global height with Main
        composeContent()      // §4.3: the preview already painted the rest;
    } else {                  // this erases the panel region
        commitWindow(target, ActivationSource.SWITCHER)  // marks notices read (§4.5) BEFORE
    }                         // the queue is shown: a box for the app just
    // entered is not shown as new (round 1, f6)
    val shown = notifications.showNextIfIdle()   // a box that waited behind the wheel
    if (shown) {
        updatePlanes()
        paintNotification()
        scheduleGrace()
    } else {
        updatePlanes()
    }
    scheduleSave()
}

internal fun Shell.cancelSwitcher() {
    switcher.close()
    previewPainted = null
    val shown = notifications.showNextIfIdle()   // a box that waited behind the wheel
    updatePlanes()
    composeContent()          // restore what we came from (the expensive path)
    if (shown) scheduleGrace()
}

internal fun Shell.paintSwitcherFrame() {
    val margin = switcherMargin()
    retire(switcher.hole(layout, margin))   // the previewed window's rows under the panel (and its margins), the last spin frame's names
    val panel = switcher.paint(comp.composed, layout, margin, stage5 = transport.state.value.effects)
    comp.damage(panel)
    chromeDirty = true        // the top bar previews too, snapping (§4.3)
}

/** C3 DW-0 (the DW spec §2.6, decisions BD's O2): at stage 5 ([LinkState.effects]) the black margin the open wheel
 *  clears either side of its panel — the panel's disparity (Global `Depth`, or the content's plane when Global is 0),
 *  so one rect per lens over the panel holds only the wheel; 0 below stage 5 and with no planes (today's hole and plane
 *  map). Read by the hole ([paintSwitcherFrame]) and the plane map ([updatePlanes]) alike, once per compose each. */
internal fun Shell.switcherMargin(): Int {
    if (!transport.state.value.effects || quiet) return 0
    return if (settings.depth != 0) settings.depth else contentDepth()
}

/** The content's plane: the FOCUSED app's own depth when it set one, else the Global row; Main is always the Global row. */
internal fun Shell.contentDepth(): Int = (if (mode == Mode.WINDOW) current?.let { appDepth(it) } else null) ?: settings.depth

/** Live preview (§4.3): the window BEHIND the panel becomes the selected
 *  one — a RENDER, never an activation; lowest-priority, runs on settle. */
/** The wheel's preview of the selected window, once per selection when the spin has stopped. True when it painted. */
internal fun Shell.settlePreview(): Boolean {
    if (!switcher.open || switcher.spinning) return false
    // C3 DW-1b-1 (the DW spec §4.3): with the wheel bound the spin is on the glasses — the preview waits while its burst
    // is open or its motion may still draw (the held cells' wait), and goes after the burst's SETTLE (lowest priority)
    if (wheelBind.offered != null && (local.burstOpen || listMotionMayDraw())) return false
    val sel = switcher.selected() ?: return false
    val key = sel.window?.id ?: "@main"
    if (previewPainted == key) return false
    previewPainted = key
    notifications.surface.invalidateUnder()     // preview repaints beneath the box
    paintContentOf(sel.window)          // no lifecycle hooks — render only
    paintSwitcherFrame()
    // the box (grace holds while the wheel is open) goes back on top with
    // a fresh capture of the previewed content (review round 2 #A5)
    if (notifications.active) paintNotification()
    // the settle runs in the pump's NOTHING-PENDING branch, so its damage
    // has no flush behind it — without this pump the preview waits for
    // the next incidental message, up to the 5 s idle tick (R3s#5)
    post(Msg.Pump)
    return true
}
