// The shell's notices: their lanes, the ticks, and the notice's timer on the engine.
// Extensions of `Shell`, cut from Shell.kt by tools/move_functions.py: the state they read and write, the nested
// types and the companion stay in Shell.kt.
package wm.damage.core.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.add
import wm.damage.core.transport.LinkState
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.motion.PopupPrograms
import wm.damage.core.wire.CfwModes
import wm.damage.core.transport.draw2
import wm.damage.core.transport.bind
import wm.damage.core.util.Log
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg
import wm.damage.core.shell.Shell.NoticePhase
import wm.damage.core.shell.Shell.NoticeProg
import wm.damage.core.shell.Shell.NoticeStageKey
import wm.damage.core.shell.Shell.Companion.NOTICE_TAG
import wm.damage.core.shell.Shell.Companion.STAGE_CHUNK

// ------------------------------------------------------------------ notices
internal fun Shell.handleNotice(n: Notifications.Notice) {
    if (!noticeAllowed(n)) {
        Log.i("shell", "notification from '${n.source}' filtered by settings (§4.5)")
        return
    }
    // silent AND exclusive: the small form, auto-dismissing (verdict 23); behind a transition it waits as in every mode
    // (K1 §9; the branch below queues it)
    if (quiet && transition == null) {
        val shown = notifications.current
        notifications.post(n, layout)
        notifications.showNextIfIdle()
        if (notifications.active) {
            paintNotification()      // repaint covers the queue badge too
            // a notice QUEUING behind the shown box must not reset its 5 s
            // clock — only a new or replaced box does (review round 2 #A9)
            if (notifications.current !== shown) scheduleSilentDismiss()
        }
        return
    }
    if (stack.open && n.emergency) {
        // §4.5: "an emergency alert cancels any pending confirm rather
        // than stacking on it" — a menu can sit open indefinitely, so an
        // emergency must not wait behind it (review 2026-09-01 F8); the
        // WHEEL has no auto-close either, so the same rationale covers it
        // (R3s#3). Losing a surface is safe, a missed alert is not.
        if (switcher.open) cancelSwitcher()
        if (menu.open) cancelMenu("an emergency alert")
        if (keyboard.open) cancelKeyboard()   // losing a draft's surface is safe; it comes back pre-filled
        // and the close must not seat a QUEUED ordinary box ahead of the
        // alert — park it back unread; post() seats emergencies at the
        // queue HEAD (R2#3), so the alert really does show next
        if (notifications.active && notifications.current?.emergency == false) {
            liftNotificationBox()
            notifications.requeueCurrent()
            boxLifted = false
        }
    } else if (transition != null || (stack.open && !stack.box)) {
        // decision 6: wait behind the wheel, and behind the keyboard (§4.8) — queued unshown until the surface closes;
        // build C3 (DP2, K1 §9): behind a transition until its end
        notifications.post(n, layout, show = false)
        return
    } else if (stack.open) {
        // P3a (D54 items 3 and 7): over an open menu a notice shows beneath it — whole at once (no unfurl, no arrival
        // of the glasses'), no focus, its timer waiting, one step back and dimmed with the content — and comes up
        // when the menu closes. Taps and scrolls stay with the menu
        notifications.post(n, layout)
        notifications.beneath()      // a new box, or the one already beneath (the same state again)
        paintNotification()          // the content composed again: the box under the menu (a new box, its `+N`, a new body)
        return
    }
    val shownBefore = notifications.current
    val replacedRect = notifications.post(n, layout)
    if (replacedRect != null) {
        // same-thread coalesce replaced the visible box: its size may have
        // changed — repaint content under the union, then the new box
        // (its timer runs on: a new body is not an input)
        composeContent()
    } else {
        // a box beginning its unfurl over a mid-flight slide would capture
        // a moving base — motion yields to the overlay (§6.3, round 2 #A4)
        settleSlidesForOverlay()
        // a NEW box: no step is owed for it until its unfurl ends. One queued behind a shown box leaves that
        // box's timer alone — a reset he sees must be one his input made (2026-11-19)
        if (notifications.current !== shownBefore) scheduleGrace()   // a box shown at once starts now (K1-4a)
        updatePlanes()
        paintNotification()
    }
}

/** §4.5: the source filter is load-bearing, not hygiene — every allowed
 *  notification interrupts, so the filter is what buys the box its focus. */
private fun Shell.noticeAllowed(n: Notifications.Notice): Boolean {
    if (n.emergency || n.fault || n.ask != null) return true      // POP P5: an ask waits for his answer — never filtered away
    val kind = n.source.substringBefore('·').trim().uppercase()
    return when (kind) {
        // MUSIC is NOT gated here: the window owns its six Notify rows
        // (WINDOWS.md §1), and the Global "Notify · Music" row that APKs up
        // to 0.17 carried could have persisted a false that no row could
        // undo — a hidden gate (docs audit 2026-09-02)
        // `Notify · Damage` is the WM's own events (`DESIGN.md` §4.5): a notice that names its app
        // is gated by that app's own rows in its own Settings category, never by a Global row
        // (P7 item 1, OS-1); S1-5 S removed the hidden SMS and MAIL gate (no row set it). An answer to Adam's own gesture
        // (`Notice.answer`, P7 item 2) is not a courtesy event either. A host category's notice
        // (`Notice.gatedBy`, build W: the bus watcher's "Bastion") was gated by that category's own rows. R-b H2 (the
        // lead's ruling, `RB-decisions.md` Part B): a notice that names Global (the health record's) is Damage's own,
        // and Global's row for those is this one.
        "DAMAGE" -> n.appId != null || n.answer || (n.gatedBy != null && n.gatedBy != Notifications.GLOBAL) ||
            settings.notifyDamage
        else -> true
    }
}

/** Every caller is a gesture on the box (S1-2 Q3, §5 N4): a record notice sends [op] — `dismiss` for a double-tap,
 *  a long-press or an app-less tap, `read` for the tap-through, nothing (null) for an ask's Done. */
internal fun Shell.dismissNotice(markRead: Boolean, clearing: Boolean = true, op: String? = wm.damage.core.app.Notices.DISMISS) {
    settleSlidesForOverlay()      // the furl restores from a snapshot:
    val n = notifications.dismiss(markRead, clearing)  // settle the base
    stopGrace()                   // a box folding away owes no step
    if (n?.fault == true) faults.mute(n.thread)        // a dismissed fault stays dismissed for its episode (§69)
    n?.record?.let { ref ->
        when (op) {
            null -> {}                                          // POP P5: an ask's Done sent its answer
            wm.damage.core.app.Notices.MARK_READ -> noticeInput?.read(ref)
            wm.damage.core.app.Notices.OPEN -> noticeInput?.open(ref)       // POP P6b (ruling 1): his tap opened its card
            else -> noticeInput?.dismiss(ref)
        }
    }
    scheduleSave()
    // the furl animation runs via pump, restoring from the under snapshot
}

/** An overlay animation (unfurl/furl) is about to own the frame while a
 *  slide is mid-flight: lift the painted box off the band, snap the bands
 *  to target, and let the overlay recapture a settled base (§6.3). Lifting
 *  FIRST matters — snapping over a painted box would bake box pixels into
 *  the band while the stale snapshot kept restoring pre-snap rows. */
internal fun Shell.settleSlidesForOverlay() {
    if (slides.none { it.active }) return
    liftNotificationBox()
    snapSlides()
}

/** Paint the current box; captures the under-content first so the furl can
 *  restore it strip by strip (§4.5 "furl in reverse ... then restore"). P3a: beneath an open menu the content is
 *  composed again instead — the box, then the menu over it ([composeContent]). */
internal fun Shell.paintNotification() {
    if (stack.noticeBeneath) { composeContent(); return }
    paintNoticeBox()
}

/** The box into the frame over whatever is there, its capture taken first. Beneath a menu (P3a) the dim in force maps
 *  it as it mapped the content around it (its strings' records go with its pixels) and the menu is painted after it
 *  ([composeContent]). */
internal fun Shell.paintNoticeBox() {
    val n = notifications.current ?: return
    val silent = quiet
    val w = notifications.surface.wrapped(n, layout, silent)   // POP P5F (review item 8): its words wrapped once for this paint
    val full = notifications.surface.fullRect(n, layout, silent, w)
    notifications.surface.captureUnder(comp.composed, full)
    retire(notifications.boxRect(layout, silent, w))      // the box at its current unfurl step: what `paint` fills
    val box = notifications.paint(comp.composed, layout, silent, w) ?: return
    if (stack.noticeBeneath && menu.dim != null) { retire(box); PopoverDim.apply(comp.composed, box) }
    comp.damage(box)
}

/**
 * One step of the notice's focus timer (§4.5, Adam 2026-11-19): the top rule grows by an eighth and the ink rises
 * a step; the eighth step makes the bar whole and gives the box focus. A step paints into the frame and the pump
 * that follows this message sends it — never in the input's reserved slot (`pumpPriority` is an input's). The
 * timer ends here when there is nothing for it to do: no box, a box with focus, one folding away, a quiet form
 * (rule 4), a box still unfurling (the unfurl's end starts it).
 */
internal fun Shell.handleGrace(gen: Int) {
    if (gen != graceGen) return
    graceJob = null
    if (!graceRuns()) return
    if (switcher.open) { scheduleGrace(); return }   // never steal the wheel's gestures: it waits, from empty
    if (notifications.engine) {
        // build K1-4a: the glasses run the steps; the phone's one tick is the arrival's end (the timer's PLAY goes)
        // or the timer's end (focus, the program's END already on the glass)
        if (noticePhase == NoticePhase.ARRIVAL) { noticeTimerStart(); return }
        while (!notifications.advanceGrace()) { /* the bar whole */ }
    }
    if (notifications.advanceGrace()) {
        notifications.takeFocus()
        updatePlanes()        // the box steps FORWARD (§4.5); the plane-map
        paintNotification()   // diff re-renders it and cleans its old seams
    } else {
        paintNotification()   // this step's eighth of the bar and its ink
        armGraceStep()
    }
}

/** A box the timer runs for: up, fully unfurled, without focus, not folding away, in the window form, and not beneath
 *  a menu (P3a: its timer waits there; the menu's close starts it). */
private fun Shell.graceRuns(): Boolean = notifications.active && !notifications.focused && !notifications.animating && !quiet &&
    !stack.noticeBeneath

internal fun Shell.handleSilentTick(gen: Int) {
    if (gen != silentDismissGen || !quiet || !notifications.active) return
    // silent boxes auto-dismiss after 5 s and STAY UNREAD (§4.5 —
    // deliberate divergence from G2CC's mark-at-display)
    notifications.dropSilent()
    repaintAfterSilentDrop()
}

/** The quiet surface after its small box left (the 5 s drop; S1-2 Q3: a withdraw), the next box shown fresh. */
internal fun Shell.repaintAfterSilentDrop() {
    if (mode == Mode.EXCLUSIVE) { paintExclusiveFull(); if (notifications.active) scheduleSilentDismiss(); return }
    val c = wallClock()
    retire(Rect(0, 0, comp.width, comp.height))
    SilentMode.paintAll(comp.composed, layout, c.hh, c.mm, settings.silentClock, silentSmallPainter(c))
    comp.damageAll()
    if (notifications.active) {
        paintNotification()
        scheduleSilentDismiss()
    }
}

/**
 * An activation's notice effect (§4.5): the app's notices read — the shown box stays, the queued ones leave. S1-2
 * Q3 (§5 N4): from input only, so a record notice of the app sends `read`; a RESTORE is no input and does neither
 * (a restore that sent `read` would be a write no input made).
 */
internal fun Shell.activated(w: DamageWindow, from: ActivationSource) {
    if (from == ActivationSource.RESTORE) return
    noticeInput?.let { input ->
        val all = listOfNotNull(notifications.current) + notifications.queued()
        for (n in all) if (n.appId == w.id && !n.read) n.record?.let(input::read)
    }
    notifications.markAppRead(w.id)
}

// ------------------------------------------------------------------ ticks
internal fun Shell.handleMinute() {
    noticeInput?.minute()     // S1-2 Q3: held records whose end has passed pop together (on the mirror's executor)
    noteLoopCost()            // P6 item 1 (LC-7): the minute's loop time, before any early return below
    noteLinkRegime()          // §47: a parameter change while idle shows within the minute
    watchFloor()
    if (mode == Mode.EXCLUSIVE) { paintExclusiveDelta(); return }   // the window's own clock surface
    if (mode == Mode.SILENT) {
        val c = wallClock()
        SilentMode.paintClock(comp.composed, layout, c.hh, c.mm, settings.silentClock, silentSmallPainter(c))
        comp.damage(SilentMode.clockRect(layout, settings.silentClock))    // the 60-per-hour flush
    } else {
        chromeDirty = true                           // rides or waits for idle
    }
}

/** One loop per session (not a self-rescheduling chain — see [tickGen]):
 *  fire on each minute boundary, then step 1 s past it so the next wait is
 *  a full minute even when the timer wakes a hair early. */
internal fun Shell.scheduleMinuteTick(gen: Int) {
    scope.launch {
        while (isActive && running && gen == tickGen) {
            delay(60_000 - (time.millis() % 60_000))
            if (running && gen == tickGen) post(Msg.MinuteTick)
            delay(1_000)
        }
    }
}

internal fun Shell.scheduleRest() {
    val gen = ++restGen
    scope.launch { delay(12_000); if (running) post(Msg.RestTick(gen)) }
}

/**
 * The grace starts again (§4.5 rule 1): an input on an unfocused box, a box's unfurl ending, a box shown again
 * after a surface closed. The bar goes back to empty and the ink to its arrival level AT ONCE — painted into the
 * frame being composed, so an input's own flush carries it (his words: "showing the bar reset on inputs") — and
 * the first step is owed 250 ms on. Arms nothing for a box the timer does not run for ([graceRuns]).
 */
internal fun Shell.scheduleGrace() {
    stopGrace()
    if (!graceRuns()) return
    // build K1-4a: the glasses' timer where it can run (one PLAY in this frame's flush: an input's own, a start's,
    // the arrival's), the phone's steps (build NT) where it cannot
    val n = notifications.current!!
    val arrival = notifications.takeArrival()
    val style = when (arrival) { Notifications.Arrival.FADE -> PopupPrograms.Style.FADE; Notifications.Arrival.SLIDE -> PopupPrograms.Style.SLIDE
        else -> PopupPrograms.Style.TIMER }
    val prog = noticeProg(style, n) ?: if (style != PopupPrograms.Style.TIMER) noticeProg(PopupPrograms.Style.TIMER, n) else null
    if (prog != null) {
        if (!notifications.engine) { notifications.engine = true; paintNotification() }   // the box as the program's END
        noticePhase = if (prog.style == PopupPrograms.Style.TIMER) NoticePhase.TIMER else NoticePhase.ARRIVAL
        // fix A1: a style is owed, not bytes — the PLAY is built in the pump that sends it, after the input's own
        // act (a window with its own height, a depth change moves the box; the programs are the layout's)
        noticeOwed = prog.style
        noticeArrivalMs = prog.periodMs * prog.f
        graceT0Ns = time.nanos()
        armGraceStep()
        return
    }
    // the programs went (a new layout, the slice yielded): the phone's steps — one chain, armed below (fix B3)
    if (notifications.engine) { notifications.engine = false; noticeOwed = null; paintNotification() }
    if (notifications.resetGrace()) paintNotification()
    graceT0Ns = time.nanos()
    armGraceStep()
}

/** The next step of the running grace, due at its place on the 250 ms grid from [graceT0Ns]. */
private fun Shell.armGraceStep() {
    val gen = graceGen
    if (graceByHand) { graceJob = kotlinx.coroutines.Job(); return }
    val dueMs = when {
        !notifications.engine -> (notifications.graceStep + 1) * Notifications.GRACE_STEP_MS
        noticePhase == NoticePhase.ARRIVAL -> noticeArrivalMs
        else -> Notifications.GRACE_STEPS * Notifications.GRACE_STEP_MS
    }
    val due = graceT0Ns + dueMs * 1_000_000L
    graceJob = scope.launch {
        delay(maxOf(0L, (due - time.nanos()) / 1_000_000L))
        if (running) post(Msg.GraceTick(gen))
    }
}

/** No step owed: the box was dismissed, the session ends, or a new grace is about to start. */
internal fun Shell.stopGrace() {
    graceGen++
    graceJob?.cancel()
    graceJob = null
}

// ------------------------------------------------------------------ build K1-4a: the notice's timer on the engine
/** What the programs are laid out for now; null where the notice has no engine timer (no region, ENGINE not in force). */
internal fun Shell.noticeLayoutKey(st: LinkState): List<Any>? {
    if (st.flagsInForce and wm.damage.core.wire.DamageMsg.FLAG_ENGINE == 0) return null
    val region = CfwModes.noticeRegion(st.cacheSize, st.bind) ?: return null
    // The boxes themselves (their line counts, pitch and padding follow the face), not their count alone — two faces of one
    // count and one source band lay out different boxes (Fira Sans and Clear Sans at 100 %: three lines each, pitches 24 and
    // 26, measured on the PC's rasterizer); a Font change between them re-lays nothing else
    return listOf(region.first, layout.notificationMax, layout.content, notifications.surface.ruleOffset(),
        (1..notifications.surface.maxLines(layout)).map { notifications.surface.windowBox(it, layout) }, settings.depth, settings.popupFade, settings.popupSlide, settings.popupLength, settings.popupFrames)
}

/** The counted program for [style] and the box of [n], or null — and then why, said once a session. */
internal fun Shell.noticeProg(style: PopupPrograms.Style, n: Notifications.Notice): NoticeProg? {
    if (quiet || n.emergency || n === noticeEngineOff) return null
    val st = transport.state.value
    val why = when {
        st.flagsInForce and wm.damage.core.wire.DamageMsg.FLAG_ENGINE == 0 -> return null     // no engine: NT, nothing to say
        CfwModes.noticeRegion(st.cacheSize, st.bind) == null -> "no notice region in a ${st.cacheSize / 1024} KiB cache without BIND"
        // the coordinator's ruling (a): a notice costs Reader nothing — the slice is Page staging's while it pages
        pagingInFront() -> "page staging in front"
        noticeCover(n) > NoticeSurface.BAR_INSET -> "a nearer plane covers ${noticeCover(n)} of the box's edge columns (the bar's run starts ${NoticeSurface.BAR_INSET} in)"
        sliceHeld(CfwModes.noticeRegion(st.cacheSize, st.bind)!!) -> "page staging's strips hold the slice"
        !st.draw2 || !st.leaseHeld || glassesSilent || sleep != null -> return null
        !ledgerReadable(st) -> "its programs cannot be counted on the glasses (Cached text off, or no count on this build)"
        noticeProgsFor != noticeLayoutKey(st) -> "its programs are not laid out for this layout yet"
        else -> null
    }
    // Every box of the face, an ask's too, has the face's padding ([NoticeSurface.bodyPad]), so a box of [lines] lines is
    // the box the program of that count was laid out for
    val lines = notifications.surface.linesFor(n, layout)
    val p = if (why == null) noticeProgs.firstOrNull { it.style == style && it.lines == lines } else null
    if (p != null && p.rec.state == StagedRecord.State.PROVEN) return p
    if (style == PopupPrograms.Style.TIMER) noticeStepsSay(why ?: if (p == null) "no program is laid out for a box of $lines lines" else "its program is not counted on the glasses yet")
    return null
}

private fun Shell.noticeStepsSay(why: String) {
    if (noticeStepsSaid.add(why)) journal.note("notice", "the focus timer is the phone's steps — $why")
}

/** The PLAY of [p] in slot 2, the box captured into the notice region after the programs. */
private fun Shell.noticePlayOf(p: NoticeProg): ByteArray? {
    val st = transport.state.value
    val region = CfwModes.noticeRegion(st.cacheSize, st.bind) ?: return null
    val tag = NOTICE_TAG + (noticeTags++ and 0xFFF)
    return try {
        wm.damage.core.motion.Motion.play(p.program, PopupPrograms.SLOT, p.period, tag,
            (region.first + CfwModes.NOTICE_PROGRAMS) / 4, IntArray(4)).also { noticeTag = tag }
    } catch (e: wm.damage.core.geom.LintError) { noticeFallback("its PLAY is refused offline (${e.message})"); null }
}

/** The arrival's end: the timer's PLAY (it closes the arrival — same slot — and captures the END the arrival wrote). */
private fun Shell.noticeTimerStart() {
    val n = notifications.current ?: return
    val p = noticeProg(PopupPrograms.Style.TIMER, n) ?: run { noticeFallback("its timer program left the glasses during the arrival"); return }
    noticePhase = NoticePhase.TIMER
    noticeOwed = PopupPrograms.Style.TIMER
    graceT0Ns = time.nanos()
    armGraceStep()
}

/** The engine's timer cannot run for the box up: the phone's steps from the start, said once a session with [why]
 *  (null: said where it was decided). */
internal fun Shell.noticeFallback(why: String?) {
    noticeOwed = null
    val n = notifications.current
    if (why != null) { noticeEngineOff = n; noticeStepsSay(why) }
    if (n == null || !notifications.engine) return
    notifications.engine = false
    if (!graceRuns()) return
    stopGrace()
    notifications.resetGrace()
    paintNotification()
    graceT0Ns = time.nanos()
    armGraceStep()
}

/** The PLAY to put at the end of the batch about to go, or null: one is owed, and the batch leaves nothing of the
 *  frame behind (a split frame would capture half the box). */
/**
 * Fix A1: the owed PLAY's program, resolved for the box as it is now — after the input's own act — before the frame
 * is assembled (so a fallback's repaint rides this frame): the owed style's program, an arrival's falling to the
 * timer's (its tick re-armed for the timer), or none — then the phone's steps from here, with the reason said.
 */
internal fun Shell.noticeResolve(): NoticeProg? {
    val owed = noticeOwed ?: return null
    val n = notifications.current
    if (n == null || !notifications.engine || !graceRuns()) { noticeOwed = null; return null }
    val p = noticeProg(owed, n) ?: if (owed != PopupPrograms.Style.TIMER) noticeProg(PopupPrograms.Style.TIMER, n) else null
    if (p == null) { noticeFallback("its program for the box as it is now is not on the glasses"); return null }
    if (p.style != owed) {                              // the arrival cannot play: the timer at once, its tick for 2.0 s
        noticePhase = NoticePhase.TIMER; noticeOwed = PopupPrograms.Style.TIMER
        stopGrace(); graceT0Ns = time.nanos(); armGraceStep()
    }
    return p
}

/** The PLAY of the resolved program, or null: none, or the batch leaves part of the frame behind (a split frame, or
 *  cells held behind a local motion — fix B2 — would capture something other than the box). */
internal fun Shell.noticeTakePlay(p: NoticeProg?, leavesPending: Boolean): ByteArray? {
    if (p == null || leavesPending) return null
    noticeOwed = null
    return noticePlayOf(p)
}

/** RIGHT's motion notify ([detail], the transport's note): a refusal of the box's PLAY ends the engine's timer for it. */
internal fun Shell.noticeNotify(detail: String) {
    val n = MotionNotify.parse(detail) ?: return
    if (n.tag != noticeTag) return                      // an older PLAY's (a restart's own PLAY closed it)
    if (n.outcome.startsWith("refused")) { noticeFallback("RIGHT refused its PLAY (${n.outcome.removePrefix("refused: ")})"); return }
    // fix B1: a phone write into the box closed the live timer on the glasses (a scroll's slide frames, a badge, a
    // coalesced body, cached text beside it — the transport's CLOSE, §5.6): the box shows its END, full ink. The
    // phone's steps take the rest of the grace from the step the timer had reached, on the same grid: focus at the
    // same 2.0 s. (A restart's own PLAY closes an older tag; the focus CLOSE comes after the grace.)
    if (n.outcome == "closed" && notifications.engine && graceRuns() && noticeOwed == null) {
        val elapsedMs = (time.nanos() - graceT0Ns) / 1_000_000
        stopGrace()
        notifications.engine = false
        if (noticePhase == NoticePhase.ARRIVAL) { graceT0Ns = time.nanos(); notifications.graceStepAt(0) }
        else notifications.graceStepAt((elapsedMs / Notifications.GRACE_STEP_MS).toInt())
        paintNotification()
        armGraceStep()
        // fix B-1: the rest of this box's grace stays on the phone's steps — the next input's write would close an
        // engine timer again (a scroll's cached text beside the box on every notch): one hand-over a box at most
        noticeEngineOff = notifications.current
        noticeStepsSay("a write into the box closed its timer (the phone's steps take the rest of the grace)")
    }
}

/**
 * The notice's programs (idle lane, after the atlas and the emblem block's lane, before Page staging): laid out again when the box's
 * geometry, the depth, the cache or the arrival rows change, and each written into its slot of the notice region by
 * the stage lane and counted by the ledger as a staged strip is. A record a cleared lane left SENT goes again.
 */
internal suspend fun Shell.pumpNoticeStage(st: LinkState): Boolean {
    val key = noticeLayoutKey(st) ?: return false
    val region = CfwModes.noticeRegion(st.cacheSize, st.bind) ?: return false
    if (pagingInFront()) { noticeYield("page staging in front"); return false }
    if (sliceHeld(region)) { noticeYield("page staging's strips hold the slice"); return false }
    if (cacheWritesHeld()) return false     // C3 DM-T (D6), 0.83 integration: the notice's programs wait for a glyph run's end
    if (stageFailed || glassesSilent || !st.draw2 || !st.leaseHeld || !ledgerReadable(st)) return false
    if (key != noticeProgsFor) noticeLayout(st, key)
    for (p in noticeProgs) if (p.rec.state == StagedRecord.State.SENT && stageInFlightRec !== p.rec) p.rec.state = StagedRecord.State.WANTED
    val rec = noticeProgs.firstOrNull { it.rec.state == StagedRecord.State.WANTED }?.rec ?: return false
    return stageOwnRecord(rec, st)
}

/** One record of the stage lane's own books ([ownRecs]: the notice's programs, the held lanes' areas) written, after
 *  Page staging's holds, every one (fix A2): the atlas's lane, the count's reading, a re-send owed, one unproven
 *  record at a time. [whole] (Music stage SF2, `MM-S-V2-review.md` 2; the held lanes' areas): the record goes as ONE
 *  message when its entry list fits mode 25's inflate (`FIRMWARE.md` §5.9: 16,384 B) and the transport says a write
 *  submitted now goes deflated (ZWRITE in force, mode 25 not withdrawn this session — the transitions' rule,
 *  [Transport.nextListDeflates]). Otherwise today's pieces. */
internal suspend fun Shell.stageOwnRecord(rec: StagedRecord, st: LinkState, whole: Boolean = false): Boolean {
    if (atlasInFlight != null || atlasQueue.isNotEmpty() || atlasLapsedOwed || atlasCheckInFlight) return false
    if (stageInFlight != null || stageCursor != null || ledgerReadInFlight || st.inFlight != 0 || comp.hasPending || comp.needsKeyframe) return false
    if (ledgerBaseOwed(st)) return tryLedgerRead(st)
    if (stage.count(StagedRecord.State.ACKED) > 0 || ownRecs().any { it.state == StagedRecord.State.ACKED }) return false
    if (atlasResendMissing > 0L) return false
    val one = whole && rec.encoded.size + 4 <= CfwModes.ZWRITE_MAX && transport.nextListDeflates()
    stageSubmit(rec, st, chunk = if (one) CfwModes.ZWRITE_MAX - 4 else STAGE_CHUNK)
    return true
}

private fun Shell.noticeLayout(st: LinkState, key: List<Any>) {
    val region = CfwModes.noticeRegion(st.cacheSize, st.bind) ?: return
    val out = ArrayList<NoticeProg>()
    for (lines in 1..notifications.surface.maxLines(layout)) {
        val geo = PopupPrograms.Geo(notifications.surface.windowBox(lines, layout), notifications.surface.ruleOffset(), NoticeSurface.BAR_INSET, settings.depth)
        val (pa, fa) = ListStaging.timing(geo.areaPx, ListStaging.ScrollMotion(settings.popupLength, settings.popupFrames))
        val hold = (wm.damage.core.motion.Motion.MAX_STEPS - fa - 1).coerceAtLeast(1)
        for (style in PopupPrograms.Style.entries) {
            if (style == PopupPrograms.Style.FADE && !settings.popupFade || style == PopupPrograms.Style.SLIDE && !settings.popupSlide) continue
            val slot = (lines - 1) * PopupPrograms.Style.entries.size + style.ordinal
            val off = region.first + slot * PopupPrograms.SLOT_BYTES
            val prog = try {
                if (style == PopupPrograms.Style.TIMER) PopupPrograms.timer(off / 4, geo) else PopupPrograms.arrival(off / 4, geo, style, fa, hold)
            } catch (e: wm.damage.core.geom.LintError) { noticeStepsSay("its ${style.name.lowercase()} program cannot be built (${e.message})"); continue }
            val rec = StagedRecord(NoticeStageKey(slot, style), Gray8(1, 1), prog.bytes.copyOf((prog.bytes.size + 3) / 4 * 4)).also { it.off = off }
            out += NoticeProg(style, lines, prog, if (style == PopupPrograms.Style.TIMER) PopupPrograms.TIMER_PERIOD else pa, fa, rec)
        }
    }
    noticeProgs = out
    noticeProgsFor = key
    journal.note("notice", "the notice's ${out.size} program(s) laid out (${out.sumOf { it.rec.encoded.size }} B at ${region.first}, " +
        "the capture at ${region.first + CfwModes.NOTICE_PROGRAMS})")
}

/**
 * The coordinator's ruling (2026-11-19, form (a)): a notice costs Reader nothing it has today. Page staging keeps its
 * whole stage reserve; the notice's slice of it is the notice's only while no window that stages pages is in front
 * and none of Page staging's strips lies in it — strips stay in the ring when their window leaves, and are not
 * written over.
 */
internal fun Shell.pagingInFront(): Boolean = settings.pageStaging == "on" && stagedDoc() != null

/**
 * Fix A3: how many of the box's edge columns a nearer plane covers on a lens at the depths in force — a region nearer
 * than the box (disparity below the Global depth it sits at until focus) on its rows, within the depth's reach of its
 * sides: its pieces beside the box render nearer and win over the box's shifted columns (Main's selection band covers
 * 4 at the defaults; a nearer app depth or a window's own plane more). Only the `self` tracks reproduce what is there;
 * the bar's run (8 in from each end) must not reach it.
 */
private fun Shell.noticeCover(n: Notifications.Notice): Int {
    val d = settings.depth
    if (d <= 0) return 0
    val box = notifications.surface.fullRect(n, layout, false)
    var near = d
    // the box's neighbourhood on each side, as far as its shift reaches: every REGION there (fix C-1: the remainder,
    // plane 0 with no region, is the base the compositor copies first and paints every region over — it never
    // covers the box's shifted columns)
    for (strip in listOf(Rect(box.x - d, box.y, d, box.h), Rect(box.right, box.y, d, box.h))) {
        for (p in comp.planes) {
            if (p.rect == box || p.rect.intersect(strip) == null) continue
            near = minOf(near, p.disparity)
        }
    }
    return maxOf(0, d - near)
}

internal fun Shell.sliceHeld(region: IntRange): Boolean =
    stage.ring?.resident.orEmpty().any { it.off >= 0 && it.off <= region.last && it.off + it.size4 > region.first }

/**
 * The slice goes back to Page staging: the notice's programs leave the books (an owed PLAY naming them with them)
 * before Page staging writes there. A timer still drawing from them ends on the glasses at the first write over the
 * slice (close-on-meet, `FIRMWARE.md` §5.6), the box showing the shadow — its END, full ink — until its focus tick, so
 * the picture never stays dim; a restart then takes NT's steps from the start. Said once each time.
 */
internal fun Shell.noticeYield(why: String) {
    if (noticeProgs.isEmpty() && noticeProgsFor == null) return
    noticeProgs = emptyList(); noticeProgsFor = null
    journal.note("notice", "the notice's programs leave the slice — $why")
}

/** A new session (a fresh lease frees the cache), a cache another writer touched: every program goes again. */
internal fun Shell.noticeReset() {
    noticeProgs = emptyList(); noticeProgsFor = null
    noticeOwed = null; noticePlayFlush = null; noticeEngineOff = null
}
