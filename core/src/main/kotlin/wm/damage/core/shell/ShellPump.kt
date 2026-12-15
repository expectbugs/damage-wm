// The shell's flush pump, and the shell's four doors to the transport: a flush, a notice's PLAY alone, a cache write and local input alone.
// Extensions of `Shell`, cut from Shell.kt by tools/move_functions.py: the state they read and write, the nested
// types and the companion stay in Shell.kt.
package wm.damage.core.shell

import wm.damage.core.transport.DisplayOp
import wm.damage.core.comp.Compositor
import wm.damage.core.comp.Journal
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.transport.FlushRequest
import wm.damage.core.wire.CfwModes
import wm.damage.core.transport.draw2
import wm.damage.core.transport.bind
import wm.damage.core.util.Log
import wm.damage.core.shell.Shell.FrontOfTurn
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg

// ------------------------------------------------------------------ build C4 K5: Global Pulse (`FIRMWARE.md` §8.6, §8.9; D84)
/** The one door of the shell's flushes. Throws as [Transport.submit] does. */
internal suspend fun Shell.submitFlush(flush: FlushRequest): Long = transport.submit(flush).also { flushesOut += it }

// ------------------------------------------------------------------ build C2: local input (`FIRMWARE.md` §6.7)
/** Build K1-4a: the notice's PLAY alone (an input with nothing else to draw: the restart is its whole flush). */
private suspend fun Shell.submitNoticeOnly(play: ByteArray) {
    try {
        noticePlayFlush = submitFlush(FlushRequest(emptyList(), comp.epoch, "NOTICE", tail = listOf(play)))
    } catch (e: Exception) {
        noticeFallback("its PLAY was not submitted (${e.message ?: e::class.simpleName})")
    }
}

/** A flush of the rules' messages alone (nothing to draw): one sub-message as its own image, more as a batch. */
/** The flush's id, or null when nothing went (an empty tail, or a submit the ended link refused). */
/**
 * C3 X6T (decisions AW; the 44 of 45, `C3-X5T-compare.md`): the ONE door for a cache write — the atlas's chunks, the
 * stage lane's pieces (page staging, Main's records, its programs-only re-make, the notice's programs) and a transition's records' and lists'
 * writes. Each goes as a flush of its own under the atlas's writer tag and is booked on the count's ledger at its send,
 * which voids a reading on its way; [completeFlush] counts it at its completion (restarting the settle window), and no
 * reading is launched while any is open ([CacheLedger]'s two rules). Throws as [Transport.submit] does.
 */
internal suspend fun Shell.submitCacheWrite(op: DisplayOp, label: String, atlas: Boolean): Long {
    require(op is DisplayOp.CacheWrite || op is DisplayOp.CacheWrite2) { "not a cache write: $op" }
    return submitFlush(FlushRequest(listOf(op), comp.epoch, label, writer = atlasTag)).also { cacheLedger.writeSent(it, atlas) }
}

internal suspend fun Shell.submitLocalOnly(tail: List<ByteArray>, label: String): Long? {
    if (tail.isEmpty()) return null
    return try {
        val id = submitFlush(FlushRequest(emptyList(), comp.epoch, label, tail = tail))
        localOnlyFlushes += id
        localTailFlushes += id
        tailSubmitted(id)
        id
    } catch (e: Exception) {
        // the link ended between the pump's gate and the submit: the next session's start sends the whole table
        journal.note("local", "a flush of local-input messages was not submitted: ${e.message ?: e::class.simpleName}")
        null
    }
}

// ------------------------------------------------------------------ pump
/** On the idle tick: the reserve holding on two ticks in a row with no completion of any kind between them →
 *  this tick's pump takes the whole window. A send, decided by pacing; the ack decides the rest. */
internal fun Shell.reserveCheck() {
    val st = transport.state.value                                  // ONE read for the decision
    val held = !glassesSilent && st.started && st.window > 1 &&
        st.inFlight >= st.window - 1 && st.inFlight < st.window
    if (!held) { reserveHeldAt = -1L; return }
    if (reserveHeldAt != completionsSeen) { reserveHeldAt = completionsSeen; return }   // the first such tick
    reserveHeldAt = -1L                                             // two in a row: yield, then count afresh
    reserveYield = true
    if (reserveSaidAt != completionsSeen) {
        reserveSaidAt = completionsSeen
        journal.note("link", "the input reserve yields: ${st.inFlight} image message(s) un-acked over two idle ticks " +
            "with no completion between them — this pump may take the whole window; its ack releases the earlier ones")
    }
}

internal suspend fun Shell.pump() {
    frontOfTurn = FrontOfTurn(windowFrontNow())      // K1-2 stage 4i: the turn's front, once ([windowFront])
    try { pumpTurn() } finally { frontOfTurn = null }
}

private suspend fun Shell.pumpTurn() {
    // C3 X4T item 4: the first pump after a glyph hold's period is the one that lets its writes go
    if (glyphHoldPumpOwed && time.millis() >= glyphHoldUntilMs) glyphHoldPumpOwed = false
    val yieldReserve = reserveYield                 // P5 item 5: decided by this message's idle tick only
    reserveYield = false
    // ONE read (2026-09-16 review — the §62.3 item 9 / §63.3 item 8 class, in the hottest
    // path): a lapse landing between two of the three reads this used to take left
    // `comp.v2` true while `st.draw2` was already false, and the frame was assembled with
    // fills, per-lens draws and a hint for lenses that no longer had DRAW2 in force.
    val st = transport.state.value
    comp.v2 = st.draw2 && !v2RefusedThisSession   // contract 2 (`FIRMWARE.md` §4): fills, the reseed, the hint
    // package G (G-design §1): a session with no carrier (a start that rested in Silent Mode) takes no frame
    if (!running || !st.started || !st.carrierUp) return
    // the `hold=on` dev probe: a hand-played test program's picture stays on the lenses until the hold ends
    if (testHold) return
    if (pumpHeldForTest) return             // tests only: a link with no room at all (a transition stays owed)
    // a cache write that was not this shell's landed in the live cache mid-session (the self-test's
    // `live:` writes, 2026-09-15 review): the atlas's bytes on the glasses are no longer what it
    // packed, so nothing draws from them — pixels until the next session or a Cached text toggle
    if (atlas != null && st.cacheWriter.isNotEmpty() && st.cacheWriter != atlasTag && st.cacheWriter != atlasForeignWriter) {
        atlasForeignWriter = st.cacheWriter
        noticeReset()                         // build K1-4a: the notice's programs are cache bytes another writer may have
        emblemReset()                         // stage A1: so is the emblem block
        lanes.reset("another writer touched the cache")   // stage L: so are the lanes' areas
        txb.end("another writer touched the cache")        // C3 stage TXB: and the probe's records
        journal.note("atlas", "the texture cache was written by '${st.cacheWriter}' mid-session — the atlas is dropped, cached text is pixels until the next session or a Cached text toggle")
        atlasReset()
    }
    // decisions BF (G4): a period the measured steps call for, set with no burst open (before the offer below)
    for (h in lists) h.listPeriodApply()
    // build C2, stage DM2: what Main offers the rules is decided before anything below asks for it — K1-2 stage 3: and
    // what a window's list offers (after Main's: a Main staging laid over it drops it here, before any write of Main's)
    mainList.listBindPoll(st)
    windowList.toFront(); windowList.parkedPoll(st)            // C4 K4c: the lists resident beside Main
    windowList.listBindPoll(st)
    wheelPoll(st)                                 // C3 DW-1a: the wheel's block against the registry and Main's staging; DW-1b-1: the offer
    // G4 item 1: the wrap's PLAY goes now, alone and small, ahead of this pump's frame (whose assemble behind the held
    // cells took 100–170 ms on his phone) and whatever the window holds — the transport queues it in stream order
    mainWrapFirst(st, time.millis())
    // One slot is RESERVED for the response to input (2026-09-05,
    // `HANDOFF.md` §32): animation frames, poll-driven repaints and the
    // visualizer may keep at most window-1 flushes in flight, so a
    // gesture's first flush never queues behind three of them (each
    // 150–1,200 ms on the phone's measured curve, §31.1). The pump that
    // follows a ring event may fill the window; every other pump stops one
    // short. An instant transport never sees the difference — nothing
    // stays in flight — and a window of 1 keeps its one slot.
    val cap = if (pumpPriority || yieldReserve) st.window else maxOf(1, st.window - 1)
    val room = st.inFlight < cap && noRoomAfterPollForTest?.invoke() != true
    if (!room) {              // FlushDone re-pumps; §5.13 coalescing happens here
        if (pumpPriority) {
            inputAwaitsSlot = true      // §73: the flush that follows is still this gesture's
            if (inputWaitSince < 0) inputWaitSince = loopSince     // package G (E3): when the gesture began to wait
        }
        return
    }

    var animated = false
    slidesNs = 0L; chromeNs = 0L; overlaysNs = 0L
    var phaseT0 = time.nanos()

    // 1. slides move the content UNDER everything — lifting a floating
    //    notification box out of the band first (#A4; step 3 repaints it)
    if (slides.any { it.active }) liftNotificationBox()
    for (s in slides) if (s.active) {
        // §40: a strip the last frame left blank lands first, then the
        // next translation — the split's second half rides this flush
        s.fillDeferred(comp.composed)
        if (s.offsetPx != 0) s.step(comp.composed)
        animated = true
    }
    slidesNs = time.nanos() - phaseT0; phaseT0 = time.nanos()

    // 2. switcher spin, painted OVER the slid content
    if (switcher.open) {
        if (switcher.spinning) {
            switcher.stepSpin()
            animated = true
        }
        if (animated) paintSwitcherFrame()
    }

    // 3. notification unfurl/furl, always on top; the furl restores the
    //    content beneath from the under snapshot, strip by strip
    if (notifications.animating) {
        val silent = quiet
        val n0 = notifications.current
        if (n0 != null) {
            val full = notifications.surface.fullRect(n0, layout, silent)
            notifications.surface.captureUnder(comp.composed, full)
        }
        val more = notifications.stepUnfurl(layout, silent)
        notifications.lastVacated?.let { strip ->
            if (!notifications.surface.restoreUnder(comp.composed, strip)) {
                // snapshot invalidated (content repainted beneath): repaint
                // the whole surface under it once, loudly correct
                composeContent()
            } else retire(strip)       // the box's lines of this frame that stood in the strip
            comp.damage(strip)
        }
        if (notifications.consumeFurlFinished()) {
            // the old box is gone: put back what it covered BEFORE any next
            // box paints (queue-advance included); the plane-map diff in
            // updatePlanes re-renders its region and cleans its old seams
            if (quiet) {
                notifications.surface.invalidateUnder()
                if (mode == Mode.EXCLUSIVE) paintExclusiveFull()
                else {
                    val c = wallClock()
                    retire(Rect(0, 0, comp.width, comp.height))
                    SilentMode.paintAll(comp.composed, layout, c.hh, c.mm, settings.silentClock, silentSmallPainter(c))
                    comp.damageAll()
                }
            } else {
                val restored = notifications.surface.restoreUnderFinished(comp.composed)
                if (restored != null) { retire(restored); comp.damage(restored) } else composeContent()
            }
            updatePlanes()
        }
        if (notifications.current != null) {
            if (!more && !notifications.focused && !quiet) scheduleGrace()
            // build K1-4a: the next box of a queue shown at once (no unfurl) starts its timer here
            if (notifications.current !== n0 && !notifications.animating) scheduleGrace()
            if (notifications.current !== n0) {
                updatePlanes()
                if (quiet) scheduleSilentDismiss()
            }
            paintNotification()
        }
        boxLifted = false
        animated = true
    } else if ((animated || boxLifted) && notifications.active) {
        paintNotification()   // overlays stay on top of slide frames
        boxLifted = false
    }

    overlaysNs = time.nanos() - phaseT0; phaseT0 = time.nanos()

    // POP P6d (D217 ruling 4): an open card's picture lands a line a flush, once the flush before it has gone — the card's own
    // flush, and a notch's, carry its text alone; P6e: the first owed line in sight first, a line kept by a notch stays drawn
    // ([MenuSurface.landNext])
    val landing = menu.open && !quiet && !comp.hasPending && !comp.needsKeyframe && menu.landNext(layout)
    if (landing) paintMenu()
    pictureOwed = menu.open && !quiet && menu.owes(layout)

    // 4. chrome rides along with content, or flushes alone on the idle tick.
    //    Telemetry (the throughput readout, the link cell) only on a
    //    gesture's own flush, an animation frame or the idle tick — never
    //    on a content-neutral repaint (§8.3, `HANDOFF.md` §40)
    // §41: never on a gesture's FIRST flush — a later frame of the same
    // gesture, or the idle tick, carries the readout instead
    refreshStatusWord(st)
    val firstOfGesture = pumpPriority && inputFlushPending
    val allowTelemetry = !firstOfGesture && (pumpPriority || animated || chromeIdleFlush)
    var idleChromeSynced = false              // D15: an idle tick's sync damaged a cell; the flush that carries it records it
    if ((chromeDirty || allowTelemetry) && !quiet && (comp.hasPending || animated || chromeIdleFlush)) {
        // One rect per BAR, never one per cell (§2.4 rule 2). A sync with
        // nothing dirty paints only the cells that changed — the readout
        // on the flush it may ride, a repeated gesture's included.
        // decisions D7 (C4-spec §2.3): a flush's ack moves the readout's two EMAs, so an idle tick that repainted it
        // made the next one do so again — 992 chrome-only flushes in 48 h. The readout stays as shown on the idle tick
        // while every flush since its repaint was one an idle tick made (its own, the minute's, a battery's): only
        // content, a gesture or an animation sends traffic worth reading. The link bars and dBm still move here.
        val idleOnly = chromeIdleFlush && !pumpPriority && !animated
        val held = if (idleOnly && flushesSubmitted <= idleChromeFlush) chromeThru else null
        val s0 = chromeState()
        val cells = chrome.sync(comp.composed, layout, if (held != null) s0.copy(thru = held) else s0, allowTelemetry)
        idleChromeSynced = idleOnly && cells.isNotEmpty()
        val top = cells.filter { it.y < layout.topDivider.bottom }
        val bottom = cells.filter { it.y >= layout.bottomDivider.y }
        if (top.isNotEmpty()) comp.damage(top.reduce(Rect::union))
        if (bottom.isNotEmpty()) comp.damage(bottom.reduce(Rect::union))
        chromeDirty = false
        chromeIdleFlush = false
    }
    chromeNs = time.nanos() - phaseT0

    // 5. the one atomic flush per frame — the project's thesis.
    //    §36: while the glasses are silent the surface above stays
    //    current (slides settle, the notice unfurls, chrome syncs) and
    //    NOTHING is sent; the wake keyframe carries all of it.
    if (glassesSilent) {
        inputAwaitsSlot = false; inputWaitSince = -1L
        if (animated || slides.any { it.active } || switcher.spinning || notifications.animating) post(Msg.Pump)
        return
    }
    if (haltedEpoch != null) {
        if (haltedEpoch == comp.epoch) return       // undisplayable frame, unchanged
        haltedEpoch = null
    }
    // build C2 (§6.7): the list in front told to the rules in the pump that draws its change; their tail (answers,
    // table messages, the idle SETTLE) rides this flush — only while BIND is in force and the lease held (P9)
    val frontBefore = localFrontNow
    val placeBefore = localPlaceNow
    syncLocalFront()
    val localOn = local.active && st.bind && st.leaseHeld
    if (local.active && !st.bind) local.bindInForce(false)
    val localNow = time.millis()
    // decisions AW.3: a window over the list cuts the adopted motion — the list left the front because another window's
    // frame (which repaints the whole content area: every cell of the slot's areas) is about to go, while a COMMITted
    // instance still draws there. A CLOSE of the slot goes first, alone, in stream order ahead of that frame (§5.6: it
    // presents the shadow, which holds END); the held cells are dropped and the areas made unknown, so the frame
    // repaints them from the truth now instead of after the motion's end. A notice box, the menu, the keyboard and the
    // switcher cover part of the list or keep Main under them: their cells still wait (AF.7). The silent clock repaints
    // every cell as a window does (X2P2: the class of the first review pass's finding 1 — AW.3 left it out). Build C3
    // (DP2): with a transition owed none of this — its out PLAY, the act's first visible image, ends the same instance in
    // its close pass, and `transitionFirst` cuts the held cells there (the review's findings 1 and 3).
    // K1-2 stage 3: the class swept — the list in front changed to ANOTHER list (Main's to a window's kept one, a window's
    // to Main's) is the same case: the arriving screen's frame repaints the whole content area; a window's list leaving
    // for Main too. Below stage 5 only Main's list is ever in front, so this is today's condition there. K1-2 stage 3b
    // (decisions CY, the first review of 3a's finding B): a window's list leaves the front under a cover, the adjust level,
    // a withdrawal or a drop of its own view with the window still in front — those cells wait as Main's do (AF.7); only
    // another window or level in front (or none that is a list) cuts its motion
    // C4 K4c: and one resident list straight to another, both glasses list 1
    if (frontBefore != null && (localFrontNow?.list != frontBefore.list || frontBefore.list == windowList.listNo && localPlaceNow != placeBefore) &&
        (mode == Mode.WINDOW || mode == Mode.EXCLUSIVE || mode == Mode.SILENT || (mode == Mode.MAIN && frontBefore.list != ListStaging.LIST)) &&
        (mode != Mode.WINDOW || frontBefore.list != windowList.listNo || windowList.screenLeft(placeBefore)) &&
        transition?.phase != TransitionRun.Phase.OWED && st.bind && st.leaseHeld && comp.deferring && comp.deferUntilMs > localNow) {
        submitLocalOnly(listOf(CfwModes.motionClose(frontBefore.slot)), "CLOSE")
        comp.cutDeferral()
        journal.note("local", "${if (mode == Mode.SILENT) "the silent clock" else if (mode == Mode.MAIN) "Main" else "a window"} over the list: slot ${frontBefore.slot}'s adopted motion closed ahead of its frame — its cells go now")
    }
    // build C3, stage DP2 (`FIRMWARE.md` §7.11): a transition's out half goes now, ahead of the arriving frame's assemble —
    // the records' write, then alone the rules' CLEARs, the out PLAY and their answers. Nothing waits behind it: every
    // flush from the out PLAY to the run's end is held by both owners and shows at the in half's next step or at LAND
    transitionFirst(st, localOn, localNow)
    lanesBefore(st)                       // stage L: the held lanes' step — before the frame, whose cells it holds or releases
    // decisions AF.7: the cells held behind a COMMIT go once the adopted motion has ended on the glasses — the loop is
    // asked back then (pacing, never a wait on a send)
    comp.releaseDeferred(localNow)
    if (comp.deferring && comp.deferUntilMs > localNow && comp.deferUntilMs != deferWakeAt) {
        deferWakeAt = comp.deferUntilMs; pumpAfter(comp.deferUntilMs - localNow)
    }
    if (localOn) scheduleLocalSettle()
    var pulseAsked = false
    if (localOn && local.settleDue(localNow) && !local.owed && !comp.hasPending && !comp.needsKeyframe) {
        submitLocalOnly(local.loneSettle(localRow(), localNow), "SETTLE")       // P7: alone, Q after the burst
    } else if (comp.hasPending || comp.needsKeyframe || (localOn && local.owed) || noticeOwed != null) {
        val noticeProg = noticeResolve()      // fix A1: before the frame is assembled, after the input acted
        comp.placements = stagePlacements()   // §66: what this frame may draw from the reserve
        // build C1's B-N5: room for the transport's CLOSE — asked of the mirror (and its lock) only while ENGINE is
        // in force, the one state in which the transport adds a CLOSE (ruling B-N4); elsewhere, today's firmware
        // included, the assemble path is what it was
        comp.motionOpen = st.flagsInForce and wm.damage.core.wire.DamageMsg.FLAG_ENGINE != 0 && transport.mirror.motionOpen()
        // build C2, stage DI: no delta is merged across the bound list's areas (chrome's ink beside Main's rail thumb)
        comp.keepOut = (if (localOn) local.front?.areas else null) ?: lanes.hold     // stage L: or a held lane's (no list in front)
        val assembleT0 = time.nanos()
        // build C2 (P3, P10): each planned COMMIT's END applied to the model before the diff; denied when a drawing
        // sub then meets its slot's areas
        val plans = if (localOn) local.plan(localRow()) else emptyList()
        // decisions AZ.4: an edge at an end of Main's wrapping list — the pan across the wrap, a phone PLAY in a free slot
        // whose END goes into the model as a COMMIT's does, its areas held until it ends
        val wrap = if (localOn) mainWrapPlan(localNow) else null
        assembleCalls++
        var denied: Set<Int> = emptySet()
        val assembled = try {
            if (plans.isEmpty() && wrap == null) comp.assembleFlush(Geometry.rectBudget(st.window))
            else comp.assembleWithEnds(Geometry.rectBudget(st.window), plans.map { c ->
                wm.damage.core.comp.Compositor.EndPlan(c.slot, c.areas, c.list.paintEnd?.let { pe -> { left: Boolean, g: Gray8 -> pe(left, c.prog4, c.p, g) } }, c.motionEndsMs)
            } + listOfNotNull(wrap?.end), localNow).let { (a, d) -> denied = d; a }
        } catch (e: Exception) {
            Log.e("shell", "flush assembly failed", e)
            journal.note("assemble-error", e.toString())
            raiseFault("assemble", "a flush could not be assembled: ${e.message ?: e::class.simpleName} — keyframing", urgent = true, source = "compositor")
            // a throw mid-assembly can leave shadows seeded with nothing
            // on the wire (R3s#7): a keyframe re-grounds belief — cheap
            // insurance on a path that should never run
            comp.requestKeyframe("a flush could not be assembled")
            null
        }
        // the wrap's PLAY goes ahead of the rules' answers (the DISCARD naming the wrapped row); a keyframe's batch
        // denies it (it closes every instance) and the row is drawn as today
        val wrapPlay = wrap?.takeIf { it.end.slot !in denied }?.also { wrapSent(it) }?.play
        // B083 fix stage (the focused read's 1): no answer waits for the wrap's held cells — a DISCARD held with them let
        // the next notch fire from the wrap's row and be adopted, a notch of an edge burst lost; a tap inside the wait
        // acting on a row the panel does not show yet is the declared residual (his taps come ≥ 696 ms after a scroll
        // message, `FIRMWARE.md` §6.1)
        val localTail = if (localOn) listOfNotNull(wrapPlay) + local.tail(localRow(), localNow, denied, frame = assembled != null, wrapped = wrapPlay != null)
            else emptyList()
        // build K1-4a: the notice's PLAY after every drawing sub (the box's END picture is in the shadow when it is
        // captured) — this frame's, an input's own; never into a batch that leaves part of the frame for the next.
        // (0.83 integration: none is owed while a transition is in hand — the act requeues the box, so
        // [noticeResolve] finds no current box, and a notice arriving under the run waits for its end)
        val noticeTail = noticeTakePlay(noticeProg, leavesPending = (assembled != null && comp.hasPending) || comp.deferring)
        if (assembled == null && localTail.isNotEmpty()) {
            val id = submitLocalOnly(localTail + listOfNotNull(noticeTail), "LOCAL")
            if (noticeTail != null) { if (id != null) noticePlayFlush = id else noticeFallback("its PLAY's flush was not submitted") }
        } else if (assembled == null && noticeTail != null) submitNoticeOnly(noticeTail)
        if (assembled == null) transitionAlone()
        if (assembled != null) {
            val assembleMs = (time.nanos() - assembleT0) / 1_000_000
            // the loop stamped loopSince when it took the message this
            // pump follows: everything between is the paints it caused
            val handleMs = time.millis() - loopSince
            val label = "$mode${if (switcher.open) "+switcher" else ""}"
            try {
                // build C3 (DP2): the arriving frame is held by the out half's owner; the flush that leaves nothing
                // pending carries the in half's PLAY-AFTER after its drawing subs
                val tr = transition
                val playAfter = tr?.takeIf { it.phase == TransitionRun.Phase.FRAME && !transitionHoldInHalfForTest && !assembled.keyframe && !comp.hasPending && !comp.needsKeyframe }?.playAfter
                val id = submitFlush(FlushRequest(assembled.ops, assembled.epoch, label,
                    wide = assembled.wide, tail = localTail + listOfNotNull(noticeTail) + listOfNotNull(playAfter),
                    held = (tr?.held() ?: emptySet()) + lanes.heldSlots))     // stage L: a held lane's owners stay open
                if (noticeTail != null) noticePlayFlush = id
                transitionSubmitted(id, assembled.keyframe, playAfter != null)
                if (assembled.keyframe) lanes.keyframed()          // stage L: it closed every instance
                if (assembled.keyframe) txb.end("a keyframe closed every instance")   // C3 stage TXB
                if (localTail.isNotEmpty()) { localTailFlushes += id; tailSubmitted(id) } else if (!local.burstOpen) residents.submitted(id)
                inflightFlushes[id] = assembled
                flushesSubmitted++
                if (idleChromeSynced) idleChromeFlush = flushesSubmitted   // D15: never for a pump that sent nothing
                cachedRectsShipped += comp.cachedRectsThisAssemble
                stagedRectsShipped += comp.stagedRectsThisAssemble
                if (pumpPriority) inputFlushPending = false
                journal.flushSubmitted(id, assembled, label, st.transportName, Journal.Timing(
                    handleMs = handleMs, handlerMs = handlerNsThisMsg / 1_000_000, mirrorMs = mirrorNsThisMsg / 1_000_000,
                    assembleMs = assembleMs, truthMs = comp.lastTruthNs / 1_000_000,
                    compressMs = comp.lastCompressNs / 1_000_000, compressN = comp.lastCompressN,
                    cached = comp.cachedRectsThisAssemble, cacheMiss = comp.cacheMissSummary(),
                    staged = comp.stagedRectsThisAssemble,
                    unpacked = (cachedText?.unpackedDrawn ?: 0L).let { now -> (now - unpackedAtLastFlush).also { unpackedAtLastFlush = now } },
                    input = (if (pumpPriority || inputAwaitsSlot) 1 else 0).also { inputAwaitsSlot = false },
                    // package G (E3, E4): the gesture's wait in the shell for a slot, and what was on screen
                    inWaitMs = (if (pumpPriority || inputWaitSince >= 0) (if (inputWaitSince >= 0) time.millis() - inputWaitSince else 0L)
                        else -1L).also { inputWaitSince = -1L },
                    win = current?.id ?: "", mode = mode.name,
                    slidesMs = slidesNs / 1_000_000, chromeMs = chromeNs / 1_000_000, overlaysMs = overlaysNs / 1_000_000,
                    textMs = (wm.damage.core.text.TextProfile.drawNs.get() - textNsAtMsgStart) / 1_000_000))
            } catch (e: IllegalStateException) {
                // the link ended between the pump's gate and the submit
                // (§41: seen once on 2026-09-06 as `submit before
                // start()`, nine seconds before an arm rebuild): the flush
                // rolls back and the keeper's new session keyframes — a
                // note, not an error
                journal.note("link", "flush dropped: ${e.message} — the session is restarting")
                comp.rollback(assembled)
                mirrorWhole = true                     // P6 item 5: a rolled-back flush — the next check is whole
                if (noticeTail != null) noticeFallback("its PLAY's flush was not submitted (${e.message})")   // fix B4
            } catch (e: Exception) {
                Log.e("shell", "submit failed", e)
                journal.note("submit-error", e.toString())
                raiseFault("submit", "a flush could not be submitted: ${e.message ?: e::class.simpleName}", urgent = true, source = "transport")
                comp.rollback(assembled)
                mirrorWhole = true                     // P6 item 5
                if (noticeTail != null) noticeFallback("its PLAY's flush was not submitted (${e.message})")   // fix B4
            }
        }
    } else {
        // room, and nothing to send: a gesture that met a full window painted nothing after
        // all (or its paint went out with an earlier flush) — the flag is not left standing
        // for whatever flushes next (an idle tick, a push), which no ring event started
        inputAwaitsSlot = false; inputWaitSince = -1L
        transitionAlone()                 // build C3 (DP2): a frame that drew nothing still gets its in half
        // C4 K5 (K5G): ahead of the pieces below — each is submitted in the pump that finds the link idle, so a due
        // stretch asked after them would wait for the whole run
        pulseAfter(st); pulseAsked = true
        // 6. nothing pending: the lowest-priority work — the cache count's reading
        //    (0.64), the atlas's next chunk (§40), then a staged strip (§66), then
        //    the preview settle
        // the wheel's preview over Main before Main's staging step (decisions AL.1): a staging's paint turns are not
        // what the preview waits for
        if (!animated && !pumpLedger(st) && !pumpAtlas(st) && !settlePreview() && !pumpStagePiece(st) && !mainList.pumpLane(st) &&
            !pumpEmblemStage(st) && !pumpNoticeStage(st) && !pumpLaneStage(st) && !pumpTxbStage(st) && !pumpWheel(st) && !pumpWindowList(st)) pumpStage(st)
    }
    lanesAfter()                          // stage L: the chain's PLAY or PLAY-AFTER alone, after the frame
    txbAfter(st)                          // C3 stage TXB: the probe's next PLAY alone, after the frame
    if (!pulseAsked) pulseAfter(st)       // C4 K5: Global Pulse's next stretch or its end, alone, after the frame; once a pump

    // animations continue on the next completion or message; make sure one
    // arrives even in instant-transport tests
    if (animated || slides.any { it.active } || switcher.spinning || notifications.animating) {
        post(Msg.Pump)
    }
    // POP P6dF (the review's 2): a picture's line that landed and sent nothing (a band as dark as its place held blank) leaves
    // no flush whose completion pumps the next line: the pump asks for itself — only after a line landed, so it repeats at
    // most once a line in sight, and never while a deferral holds the paint (no line lands then)
    if (landing && pictureOwed && inflightFlushes.isEmpty()) post(Msg.Pump)
}
