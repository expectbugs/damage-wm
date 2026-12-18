// The shell's motion on the glasses: the emblem block, the held lanes, Global Pulse and local input.
// Extensions of `Shell`: the state they read and write, the nested types and the companion are in Shell.kt.
package wm.damage.core.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.add
import wm.damage.core.transport.LinkState
import wm.damage.core.gfx.Gray8
import wm.damage.core.motion.PopupPrograms
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.draw2
import wm.damage.core.transport.bind
import wm.damage.core.transport.pulse
import wm.damage.core.transport.emblemBlock
import wm.damage.core.transport.TransportEvent
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.shell.Shell.EmblemStageKey
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg
import wm.damage.core.shell.Shell.SleepReason
import wm.damage.core.shell.Shell.Companion.REFUSALS_TO_SLEEP
import wm.damage.core.shell.Shell.Companion.WHEEL_LIST

// ------------------------------------------------------------------ the emblem block
internal fun Shell.emblemReset() { emblemRec = null; emblemRefused = null }

/** Some tier checks an effect that draws from the block — the Batman, or Squeeze-pop where [features] offer it (else
 *  the block is not written: nothing would draw from it). */
internal fun Shell.emblemWanted(features: Int): Boolean = wm.damage.core.motion.Transitions.Tier.entries.any { t ->
    wm.damage.core.motion.Transitions.Effect.entries.any { it.resident && it.id in settings.effectsOf(t) && wm.damage.core.motion.Transitions.offers(it, features) } }

/** The block's lane (idle, after the atlas, Main's staging pieces and the list lane, ahead of the notice's programs —
 *  after a wake the block waits for one count of its own, not for the notice's three to
 *  nine): its one layout ([wm.damage.core.motion.Emblem.block]: the emblem, then the pop-burst) at the block's first
 *  byte, written whole through the stage lane's own door ([stageOwnRecord]) and counted by the ledger. Not while a glyph run holds the cache writes:
 *  the block lies between the atlas's fonts and the slots, inside an Encode or Matrix run's read range (§7.11, Pacing). */
internal suspend fun Shell.pumpEmblemStage(st: LinkState): Boolean {
    val block = st.emblemBlock ?: return false
    if (emblemRefused != null || !emblemWanted(st.damageFeatures) || cacheWritesHeld()) return false
    if (stageFailed || glassesSilent || !st.draw2 || !st.leaseHeld || !ledgerReadable(st)) return false
    val rec = emblemRec ?: try {
        StagedRecord(EmblemStageKey(), Gray8(1, 1), wm.damage.core.motion.Emblem.block).also { it.off = block.first; emblemRec = it }
    } catch (e: wm.damage.core.geom.LintError) {
        emblemRefused = e.message ?: "unreadable"
        journal.note("transition", "the emblem block is not written: ${e.message} — the Batman and Squeeze-pop leave every act's pick this session")
        return false
    }
    if (rec.state == StagedRecord.State.SENT && stageInFlightRec !== rec) rec.state = StagedRecord.State.WANTED
    if (rec.state != StagedRecord.State.WANTED) return false
    return stageOwnRecord(rec, st)
}

/** The record a resident [effect] draws from the block — the Batman's emblem, Squeeze-pop's pop-burst — refused
 *  ([wm.damage.core.geom.LintError], so the effect leaves the act's pick with the reason) until the block's write is
 *  counted this session. ONE read of the record's state. */
internal fun Shell.emblemSource(st: LinkState, effect: wm.damage.core.motion.Transitions.Effect): wm.damage.core.motion.Motion.Source.Record {
    val who = effect.label
    val block = st.emblemBlock ?: throw wm.damage.core.geom.LintError("$who: no emblem block below stage 5")
    emblemRefused?.let { throw wm.damage.core.geom.LintError("$who: the emblem block's records are not readable ($it)") }
    val rec = emblemRec
    // the cause where the lane cannot write — the notice's sibling's words
    if (rec == null && !ledgerReadable(st))
        throw wm.damage.core.geom.LintError("$who: the emblem block's write cannot be counted on the glasses (Cached text off, or no count on this build)")
    val state = rec?.state
    if (rec == null || rec.off != block.first || state != StagedRecord.State.PROVEN)
        throw wm.damage.core.geom.LintError("$who: the emblem block's write is " + (if (rec == null) "not made yet" else "not counted yet (${state?.name?.lowercase()})"))
    return if (effect == wm.damage.core.motion.Transitions.Effect.SQUEEZEPOP)
        wm.damage.core.motion.Motion.Source.record((block.first + wm.damage.core.motion.Emblem.BURST_AT) / 4, wm.damage.core.motion.Emblem.burst)
    else wm.damage.core.motion.Motion.Source.record(block.first / 4, wm.damage.core.motion.Emblem.record)
}

/** The arrival a box about to show takes ([Notifications.arrivalFor]): a random pick among the `Popup ·` rows that are
 *  on (none on: at once); the engine's styles only where their program is counted, else the phone's unfurl. */
internal fun Shell.noticeArrival(n: Notifications.Notice): Notifications.Arrival {
    if (quiet || n.emergency) return Notifications.Arrival.UNFURL
    val on = listOfNotNull(Notifications.Arrival.UNFURL.takeIf { settings.popupUnfurl },
        Notifications.Arrival.FADE.takeIf { settings.popupFade }, Notifications.Arrival.SLIDE.takeIf { settings.popupSlide })
    if (on.isEmpty()) return Notifications.Arrival.NONE
    val ok = on.filter { a -> when (a) {
        Notifications.Arrival.FADE -> noticeProg(PopupPrograms.Style.FADE, n) != null
        Notifications.Arrival.SLIDE -> noticeProg(PopupPrograms.Style.SLIDE, n) != null
        else -> true
    } }
    // an engine style that cannot run gives what he left on — the unfurl if it is on, else at once
    return ok.randomOrNull() ?: if (settings.popupUnfurl) Notifications.Arrival.UNFURL else Notifications.Arrival.NONE
}

// ------------------------------------------------------------------ Music's held lanes
/** The stage lane's own books beside the registry — the notice's programs and the lanes' areas — for the ledger. */
internal fun Shell.ownRecs(): List<StagedRecord> = noticeProgs.map { it.rec } + lanes.records + txb.records +   // the probe's
    listOfNotNull(emblemRec)                                                                              // the emblem block

// ------------------------------------------------------------------ Global Pulse (`FIRMWARE.md` §8.6, §8.9)
/** Why no PULSE may be sent now, whatever plays (the row's words); null: it may. */
internal fun Shell.pulseHeld(st: LinkState): String? = settings.let { s ->
    when {
        !st.pulse -> PulseChain.NO_STAGE
        s.brightnessAuto -> PulseChain.AUTO
        s.pulse.depth > 0 && s.brightness >= 100 -> PulseChain.FULL
        s.pulse != PulseLook.OFF && !PulseFit.shows(s.brightness, s.pulse.depth) -> PulseChain.LOW
        !st.leaseHeld -> PulseChain.NO_LEASE
        else -> null
    }
}

/** After the frame: the chain's PULSE or count 0, alone, and the pump owed when the next is due. */
internal suspend fun Shell.pulseAfter(st: LinkState) {
    val s = settings
    if (s.pulse == PulseLook.OFF && !pulseChain.running && pulseChain.why == null) return
    val now = time.millis()
    val held = pulseHeld(st)
    val play = if (s.pulse == PulseLook.OFF || held != null) null else beatsOffer?.invoke()
    // the expected way to the glasses: half the link's floor, the midpoint the lanes read an answer by
    pulseChain.step(now, s.pulse, held, pulseCanSend(st), flushesOut.isEmpty(), play, Math.round(st.floorMsEma / 2))
        ?.let { pulseSubmit(it) }
    val at = pulseChain.wakeAt
    if (at != null && at != pulseWakeAt) { pulseWakeAt = at; pumpAfter(maxOf(0L, at - now)) }
    if (pulseChain.why != pulseWhyShown) {
        pulseWhyShown = pulseChain.why
        if (contentWindow() === settingsWindow) post(Msg.Invalidate(settingsWindow.id))      // the row says it where he looks
    }
}

/** A count 0 may go out: the gate's conditions, the lease (a link that ended, or a session to be rebuilt, holds neither),
 *  a shell that is awake. */
private fun Shell.pulseCanSend(st: LinkState): Boolean = st.pulse && st.leaseHeld && !glassesSilent

private suspend fun Shell.pulseSubmit(msg: ByteArray) {
    val what = if (msg[10].toInt() == 0 && msg[11].toInt() == 0) "the count 0" else "the PULSE"      // the body's count, at +8
    try {
        val id = submitFlush(FlushRequest(emptyList(), comp.epoch, "PULSE", tail = listOf(msg)))
        pulseFlushes[id] = what
        pulseChain.submitted(id)
    }
    catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { pulseChain.notSent("$what was not submitted (${e.message ?: e::class.simpleName})", time.millis()) }
}

/** Count 0 NOW, ahead of what the caller does next (Brightness to `auto`): submitted before this returns — a submit
 *  queues and does not wait. Nothing where no schedule runs; said where none may go out. Not at a sleep:
 *  the lease's release is a release point on both lenses, and Silent Mode refuses images. */
internal fun Shell.pulseStopNow(why: String) {
    val st = transport.state.value
    // handled where [pulseAfter]'s step places a message: half the link's floor on
    val msg = pulseChain.stop(why, pulseCanSend(st), time.millis() + Math.round(st.floorMsEma / 2)) ?: return
    scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { pulseSubmit(msg) }
}

/** A Pulse message's flush was answered: a failure is said, never sent again. A refused one is a refused
 *  frame: it counts in the streak that puts the shell to sleep, as content does. */
internal fun Shell.pulseFlushDone(ev: TransportEvent.FlushDone) {
    val what = pulseFlushes.remove(ev.id) ?: return
    if (ev.ok) { refusalStreak = 0; return }
    journal.note("pulse", "$what failed (${ev.error}) — not sent again")
    if (glassesSilent || ev.error?.contains("ImgResCmd") != true) return
    if (++refusalStreak >= REFUSALS_TO_SLEEP) enterSleep(SleepReason.SILENT, "the glasses refused $refusalStreak frames in a row")
}

/** RIGHT's motion body: one of a lane's stretches drew, was closed or refused. */
internal fun Shell.laneNotify(detail: String) {
    val n = MotionNotify.parse(detail) ?: return
    if (n.tag and 0xF000 != WindowLanes.TAG) return
    lanes.notify(n.tag, n.outcome, n.drawn, n.folded, n.stepUs)
    post(Msg.Pump)
}

/** The idle pump's step for the lanes' areas: as the notice's programs are written ([pumpNoticeStage]). */
internal suspend fun Shell.pumpLaneStage(st: LinkState): Boolean {
    val rec = lanes.wanted() ?: run {
        for (r in lanes.records) if (r.state == StagedRecord.State.SENT && stageInFlightRec !== r) r.state = StagedRecord.State.WANTED
        lanes.wanted()
    } ?: return false
    if (pagingInFront() || cacheWritesHeld()) return false
    if (stageFailed || glassesSilent || !st.draw2 || !st.leaseHeld || !ledgerReadable(st)) return false
    return stageOwnRecord(rec, st, whole = true)
}

internal fun Shell.scheduleSilentDismiss() {
    val gen = ++silentDismissGen
    scope.launch { delay(5_000); if (running) post(Msg.SilentTick(gen)) }
}

internal fun Shell.scheduleSave() {
    val gen = ++saveGen
    scope.launch { delay(2_000); if (running) post(Msg.SaveTick(gen)) }
}

// ------------------------------------------------------------------ local input (`FIRMWARE.md` §6.7)
/** ONE telemetry read of RIGHT, launched (nothing waits on it); its record reaches the rules as every
 *  record does (`TransportEvent.LocalRead`: a refusal record naming mode 27 sends the table again and keyframes). A
 *  read that ends without an answer is said; the minute's read still comes. */
internal fun Shell.localTelemetryRead(why: String) {
    journal.note("local", "telemetry read asked: $why")
    scope.launch {
        val failed = try { if (transport.telemetry("local check") == null) "no record (the session ended, or this build has none)" else null }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: wm.damage.core.transport.ReadingEnded) { e.message ?: "ended" }
            catch (e: Exception) { e.message ?: e.toString() }
        if (failed != null) post(Msg.Run { journal.note("local", "the telemetry read asked at a burst's SETTLE was not answered: $failed") })
    }
}

/** The surface that offers a bound list while it is in front and staged: the slot-0 holder's ([slot0]). */
private fun Shell.boundSurface(): wm.damage.core.local.BoundSurface? = slot0()

/**
 * WHICH LIST HOLDS SLOT 0 — decided here alone, and asked by Main's
 * holder, a window's and the wheel's: the bound list in front with nothing drawn over it (§6.7). No menu,
 * switcher or keyboard, and no notice up at all — focused, floating, unfurling or furling (its box lies
 * over the list's rows); then Main in front, or a window whose list is staged for the view in front ([windowListMatches]:
 * a `ListView` of two rows or more) with Settings not adjusting (the adjust level is a cover: its notch changes a value,
 * not the list). A window's list with no staging of its own is no list in front: its row is not read.
 * The wheel's case first — with the switcher open the
 * wheel's list while it is offered ([wheelBind]), else none: an open wheel is a cover, so neither Main's list nor a
 * window's is in front under it. Then a focused ask with nothing over it ([askInFront]): its rows while they are offered
 * ([askBind], at stage 6), else none — the box is a cover. It returns the surface, the one thing every caller reads (the rules' [BoundSurface]).
 */
internal fun Shell.slot0(): wm.damage.core.local.BoundSurface? = when {
    switcher.open -> wheelBind.takeIf { it.offered != null }
    askInFront() -> askBind.takeIf { it.offered != null }
    listCovered() -> null
    mode == Mode.MAIN -> mainList.surface
    mode == Mode.WINDOW && !(current === settingsWindow && settingsWindow.isAdjusting) && windowListMatches() -> windowList.surface
    else -> null
}

/** A cover over any list but the wheel (decisions AF.1): a menu, the keyboard, a notice up at all — focused, floating,
 *  unfurling or furling (its box lies over the list's rows). [slot0] and [localPlace] read it. */
internal fun Shell.listCovered(): Boolean = stack.modal || notifications.active || notifications.animating

/** The glasses list [slot0]'s surface binds — by identity with the three holders' surfaces — or −1 (none in front). */
internal fun Shell.slot0List(): Int = when (slot0()) { mainList.surface -> mainList.listNo; windowList.surface -> windowList.listNo; wheelBind -> WHEEL_LIST; askBind -> Shell.ASK_LIST; else -> -1 }

/** A bound list in front with nothing drawn over it (§6.7): [slot0] has one. */
private fun Shell.localUncovered(): Boolean = slot0() != null

/** The bound list in front with nothing drawn over it: the surface's own while it is uncovered and offered. */
internal fun Shell.localFront(): Pair<wm.damage.core.local.BoundSurface, wm.damage.core.local.BoundList>? {
    if (!localUncovered()) return null
    val sfc = boundSurface() ?: return null
    val b = sfc.bound() ?: return null
    return sfc to b
}

/** The row the rules read: the surface's own whenever it is uncovered, offered or not — a withdrawn list's row stays
 *  current, so a DISCARD naming it is right (decisions AF.2) — and −1 under a cover, where it cannot move. */
internal fun Shell.localRow(): Int = if (localUncovered()) boundSurface()?.row() ?: -1 else -1

/** Where a bound list stands — the switcher's wheel, Main, or the window's list view in front (its
 *  window, level and model, whatever its count or staging) — with nothing drawn over it; null under a cover or in front
 *  of nothing a list stands in. [slot0] without its offered and staged clauses: a list withdrawn while its own place
 *  stays (a count change, a row's form, the wheel's block) keeps the place it was bound in. */
internal fun Shell.localPlace(): Any? = when {
    switcher.open -> wheelBind
    askInFront() -> askBind
    listCovered() -> null
    mode == Mode.MAIN -> mainList.surface
    mode == Mode.WINDOW && !(current === settingsWindow && settingsWindow.isAdjusting) -> windowFront()?.id
    else -> null
}

/** The list in front, told to the rules in the pump that draws its change (a cover's CLEAR, a return's SET) — and
 *  whether a list withdrawn with none in front stays in its own place, told again when that ends. */
internal fun Shell.syncLocalFront() {
    if (!local.active) return
    val f = localFront()
    val b = f?.second
    val kept = b == null && (localFrontNow != null || localKept) && localPlace().let { it != null && it == localPlaceNow }
    if (b === localFrontNow && kept == localKept) return
    val was = localFrontNow
    // one resident list straight to another (both glasses list 1) is a leaving and an arriving, as Main's list to a
    // window's is: the rules are told both, so the owes of the list left end and the answer names the new row (a re-bind)
    val moved = b != null && (localKept || was?.list == b.list) && localPlace() != localPlaceNow
    localFrontNow = b; localKept = kept
    if (b != null) localPlaceNow = localPlace()
    if (moved) local.front(null, -1)
    local.front(b, f?.first?.row() ?: -1, if (b != null && was != null && was.list == b.list && !moved) f.first.shift(was, b) else 0, kept)
}

/** What the shell does with one report or stock message (P3, P5, the tap rule). */
/** [eventId]: the report's (a verdict on a 115), which says an adopted notch's direction. */
internal fun Shell.localVerdict(v: wm.damage.core.local.LocalRules.Verdict, eventId: Int? = null) {
    localVerdictsForTest?.add("$mode $v")
    when (v) {
        wm.damage.core.local.LocalRules.Verdict.Nothing -> {}
        is wm.damage.core.local.LocalRules.Verdict.Apply -> { asInput(); edgeAssembleMark = assembleCalls; edgeAtMs = time.millis(); handleInput(v.type, EvenHubMsg.SRC_RING) }
        is wm.damage.core.local.LocalRules.Verdict.Adopt -> {
            // an adopted notch is a gesture as any other (decisions AF.3): the same bookkeeping as `handleInput`'s, the
            // cursor saved to the record; its picture is the lens's own, so no slide and no input slot (its COMMIT
            // needs none)
            val was = boundSurface()?.row() ?: v.row
            if (boundSurface() === wheelBind) wheelLocalNotches++          // for the open's `wheel` note
            boundSurface()?.setRow(v.row)
            // the echo's direction is the report's event's (R5: a correction may leave the row where it was)
            gestureBookkeeping(eventId?.let { wm.damage.core.local.BoundList.stockEvent(it) }
                ?: if (v.row < was) EvenHubMsg.EV_SCROLL_TOP else EvenHubMsg.EV_SCROLL_BOTTOM)
            scheduleSave()
            // the wheel's adopted notch paints what the phone's own wheel notch paints — the panel, the
            // preview following at its settle — never the window behind it
            // an ask's: its box at the moved cursor, as its own notch paints it
            if (boundSurface() === wheelBind) paintSwitcherFrame() else if (boundSurface() === askBind) paintNotification() else composeContent()
        }
        is wm.damage.core.local.LocalRules.Verdict.Act -> {
            asInput()
            val sfc = boundSurface()
            if (sfc != null && sfc.row() != v.row) sfc.setRow(v.row)
            handleInput(EvenHubMsg.EV_CLICK, EvenHubMsg.SRC_RING)
        }
    }
    post(Msg.Pump)
}

/** Decisions AF.8: an act or a gesture applied from a 115 (not from the stock message, which is an input message of
 *  its own) is input — its first flush may take the reserved slot, and the journal marks it so the trial prices it. */
private fun Shell.asInput() { pumpPriority = true; inputFlushPending = true }

/** P1: a session start — S_heard, the arming uptime, the start's bind batch owed to the first flush (the keyframe's
 *  tail, in stream order after it). */
internal fun Shell.localSessionStart() {
    val st = transport.state.value
    wheelBind.offered = null                  // the wheel is offered again only once its block is counted again
    askBind.offered = null                    // so is an ask's rows
    val f = localFront()
    localFrontNow = f?.second
    // load-bearing, not hygiene — after a start `syncLocalFront` returns while the same list stays in front, so the
    // place told with it is set only here; left as it was, a start in front of another place than the last one bound
    // keeps the old place, and the first withdrawal there is taken for a leaving
    localKept = false; localPlaceNow = if (f != null) localPlace() else null
    localOnlyFlushes.clear(); localTailFlushes.clear(); for (h in lists) h.listBind.tailsForgotten()
    transitionEnd("a session start"); transitionCloses = emptyList()      // the start's keyframe ends every instance
    glyphHoldUntilMs = 0L                                       // so nothing is left to land on either lens
    glyphHoldPumpOwed = false
    for (h in lists) { h.stepWindow.clear(); h.periodSamplesSinceChange = 0 }          // decisions BF: the measured window is the session's
    reportListByTag.clear()
    residents.motionsForgotten()
    localNoteSaid = null
    localSettleAt = Long.MAX_VALUE
    for (h in lists) {
        h.listBindRefusedFor = null                         // AF.6: a staging that did not fit is tried again at every start
        h.listBindBlockedSaid = null
        h.listBindRefusalSaid = null
    }
    local.sessionStart(st.bind && st.leaseHeld, st.bindSHeard0, st.bindArmUptime, f?.second, f?.first?.row() ?: -1, settings.taps)
    if (st.bind) journal.note("local", "session start: S_heard ${st.bindSHeard0}, armed at uptime ${st.bindArmUptime}, " +
        "list in front ${f?.second?.list ?: "none"}, Taps ${settings.taps.word}")
}

/** A flush [id] went with the rules' messages: re-made pans wait for their SETs in it; the wire mark of the
 *  list they now hold in front names its staging's bytes. */
internal fun Shell.tailSubmitted(id: Long) {
    for (h in lists) {
        h.listBind.tailSent(id, h.listBindEntriesSent())
        val ms = h.listBind.staging?.takeIf { it.textRows != null } ?: continue
        val l = h.surface.offered ?: continue
        if (local.front === l && l.entries.all { e -> e.isTap || local.heldFor(l.list, e.eventId)?.prog4 == e.prog4 })
            residents.listed(l.list, local.markOf(l.list), ResidentRows.Sent(ms.start until ms.end, ms.t, l.mark))
    }
    for (p in windowList.parked) p.bind.tailSent(id, false)
    // an ask's block too: a write of the stage lane that meets it waits for a motion that may draw from it (§8.9)
    val al = askBind.offered
    val ab = askBind.block
    if (al != null && ab != null && local.front === al && al.entries.all { e -> e.isTap || local.heldFor(al.list, e.eventId)?.prog4 == e.prog4 })
        residents.listed(al.list, local.markOf(al.list), ResidentRows.Sent(ab.base until ab.end, wm.damage.core.motion.AskRows.T, al.mark))
    if (!local.burstOpen) residents.submitted(id)
}

/** The lone SETTLE's moment (P7): one pump posted for it, on the loop's clock. */
internal fun Shell.scheduleLocalSettle() {
    val at = local.settleAt() ?: return
    if (at >= localSettleAt && localSettleAt > time.millis()) return
    localSettleAt = at
    scope.launch { delay(maxOf(1L, at - time.millis())); if (running) post(Msg.Pump) }
}
