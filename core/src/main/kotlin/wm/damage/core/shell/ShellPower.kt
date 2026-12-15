// The power side of the shell: the queue while the link is down, the low-battery latch, the power notes and the shell asleep.
// Extensions of `Shell`, cut from Shell.kt by tools/move_functions.py: the state they read and write, the nested
// types and the companion stay in Shell.kt.
package wm.damage.core.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.add
import wm.damage.core.transport.LinkState
import wm.damage.core.comp.Compositor
import wm.damage.core.transport.bind
import wm.damage.core.transport.TransportEvent
import wm.damage.core.util.Log
import wm.damage.core.shell.Shell.BatterySaid
import wm.damage.core.shell.Shell.MainWrap
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg
import wm.damage.core.shell.Shell.SleepReason
import wm.damage.core.shell.Shell.Companion.PERIOD_WINDOW
import wm.damage.core.shell.Shell.Companion.SILENT_CHECKS_PER_NOTE
import wm.damage.core.shell.Shell.Companion.WRAP_START_MS
import wm.damage.core.shell.Shell.Companion.WRAP_TAG

// ---------------------------------------------------------------- §72: the queue while down
/** The session is up: keyed pushes run as they come, and what was held while it was down is
 *  posted now — one action per key, in the order of their last update. Called on the start
 *  path just before the loop launches, so the loop runs them after the restore and the first
 *  compose, as it ran every queued push before §72. */
internal fun Shell.releaseHeldPushes(unanswered: List<Long> = emptyList()) {
    val n: Int
    val superseded: Int
    synchronized(heldLock) {
        windowsLive = true
        n = held.size
        // posted UNDER the lock (non-blocking: the channel is unlimited), so a keyed push
        // arriving now lands behind every held one, never ahead of an older value
        for ((k, a) in held) post(Msg.Run(tag = k, action = a))
        held.clear()
        superseded = supersededWhileDown
        supersededWhileDown = 0
    }
    val trans = transEventsDroppedWhileDown.getAndSet(0)
    if (superseded > 0 || trans > 0 || n > 0)
        journal.note("queue", "while down: $n held push(es) run now, $superseded superseded by a newer one, " +
            "$trans stale transport event(s) dropped")
    // P5 item 4: counted until the start had its session ([starting] false); a failed start's are said here too
    val inputs = inputDroppedDuringStart.getAndSet(0)
    if (inputs > 0) journal.note("queue", "$inputs ring event(s) that came during the start dropped")
    // P5 item 1: the flushes of the last session with no answer handled — an answer kept while down is one of
    // them (it waits in the queue behind this start), a late one from a lane is another
    if (unanswered.isNotEmpty())
        journal.note("queue", "${unanswered.size} flush(es) of the last session not answered when this session started " +
            "(id ${unanswered.joinToString(",")}): an answer that comes is journaled, not judged")
}

/** Under [heldLock]: keep [action] as the latest for [key], moved to the end. */
internal fun Shell.holdLatestLocked(key: String, action: () -> Unit) {
    if (held.remove(key) != null) supersededWhileDown++
    held[key] = action
}

/** §72: a transport event that arrives with no session running, by kind. True = queue it for
 *  the next session, as before. Everything else is handled here and NOT queued:
 *  - FlushDone stays queued: it completes the in-flight, atlas and page-staging bookkeeping,
 *    which would otherwise never empty (the second review's finding).
 *  - Text stays queued: a typed line must never vanish (handleTypedText).
 *  - Battery: the low-battery latch judges the reading NOW, at its arrival (0.64 — the phone's
 *    half needs no link and no session), and only the chrome's part is held, the latest only:
 *    the next session's chrome wants the newest level. The latch is not replayed: a held
 *    reading is posted BEHIND the readings the next start itself queues, so a replayed
 *    "19 %, not charging" could follow a live "19 %, charging" and say it a second time.
 *  - Note, Presented, Link and Fault are facts for the journal, journaled now. Package G (E2): each carries the
 *    time the transport built it (`atMs`), which the line's `t` is — during a start the events wait for the
 *    loop or for a failure's drain, up to the whole start (500 s on 2026-11-12), so "now" was not their time.
 *  - Input, Lease, SilentMode, DiagFlags and Wear describe a session that is gone. The
 *    next start re-reads the transport's state. Delivered late, a stale `Lease(held=false)`
 *    raised "lease lost" and requested a rebuild in the new session, and a stale
 *    `SilentMode(false)` woke it; a late "not worn" must not act on the next session either.
 *    Dropped, counted, said at the next start.
 *  Every kind is named: a new event kind does not compile until it is decided here. */
internal fun Shell.keepWhileDown(m: Msg.Trans): Boolean {
    when (val ev = m.ev) {
        is TransportEvent.FlushDone, is TransportEvent.Text -> return true
        is TransportEvent.Battery -> {
            // no session runs, so nothing can be painted: the host's own path is the only one
            val said = batteryReading(ev, canPaint = false)
            if (said.verdict == BatteryLatch.Verdict.SAY)
                journal.note("lowbatt", "said at ${ev.glassesPct}% — " + lowbattWhere(said, canPaint = false, asleep = false, down = true), ev.atMs)
            synchronized(heldLock) {
                // a session went live meanwhile: queue it as usual. `handleTransport` judges it a
                // second time, which is NONE for the latch on the same reading — nothing repeats
                if (windowsLive) return true
                holdLatestLocked("shell.battery") { if (!batterySeenThisSession) applyBatteryToChrome(ev) }
            }
        }
        // package G (E2): each with the time the transport built it — the line is written now, and says `late`
        is TransportEvent.Note -> journal.note(ev.kind, ev.detail, ev.atMs)
        is TransportEvent.Presented -> journal.present(ev.seq, ev.workerUs, ev.copyUs, ev.transferUs, ev.path, ev.atMs)
        is TransportEvent.Link -> journal.note("link", if (ev.connected) "up: ${ev.detail}" else "DOWN: ${ev.detail}", ev.atMs)
        is TransportEvent.Fault -> journal.note("fault", "${ev.what}: ${ev.detail} (no session running)", ev.atMs)
        is TransportEvent.Input, is TransportEvent.Lease, is TransportEvent.SilentMode,
        is TransportEvent.DiagFlags, is TransportEvent.Wear,
        is TransportEvent.Applied, is TransportEvent.LocalRead, is TransportEvent.LocalBody -> transEventsDroppedWhileDown.incrementAndGet()
    }
    return false
}

// ---------------------------------------------------------------- 0.64: the low-battery latch
/** One glasses battery reading through the latch (`BatteryLatch`), from any thread. The hook is read
 *  ONCE: that one read decides whether anybody can be told (`canTell`), whether the hook is called,
 *  and what the caller's note may say. On SAY the hook hears `(true, pct)`; on REOPENED `(false, pct)`
 *  and the journal says it. A ring reading (no glasses level) is not a glasses reading.
 *
 *  Two threads can judge at once — the loop and the event collector, or a failed start's drain beside
 *  the collector (`dropTransportEventsOfFailedStart`) — so an older "not charging" can be judged after a
 *  newer "charging" and say it once more; the next reading (a minute on) opens the latch again and the
 *  host withdraws what it showed. The latch itself is locked; the ORDER of two readings is not kept. */
internal fun Shell.batteryReading(ev: TransportEvent.Battery, canPaint: Boolean): BatterySaid {
    val pct = ev.glassesPct ?: return BatterySaid(BatteryLatch.Verdict.NONE, hookSet = false, hookRan = false, shown = false)
    val hook = onGlassesBattery
    val charging = ev.glassesCharging == true
    val v = batteryLatch.reading(pct, charging, canTell = hook != null || canPaint)
    var ran = false
    var shown = false
    if (v != BatteryLatch.Verdict.NONE && hook != null) {
        // a host's hook that throws must not end the loop's message or, with no session running, the
        // collector that delivers every transport event
        try { shown = hook(v == BatteryLatch.Verdict.SAY, pct); ran = true } catch (t: Throwable) {
            Log.e("shell", "the host's glasses-battery hook failed at $pct%", t)
            journal.note("lowbatt", "the host's hook failed at $pct%: ${t.message ?: t::class.simpleName}")
        }
    }
    if (v == BatteryLatch.Verdict.REOPENED)
        journal.note("lowbatt", "open again — " + (if (charging) "a charging reading" else "$pct%"))
    return BatterySaid(v, hookSet = hook != null, hookRan = ran, shown = shown)
}

/** Who was told, for the `lowbatt` note of a SAY — from what the caller already read, nothing re-read. */
internal fun Shell.lowbattWhere(said: BatterySaid, canPaint: Boolean, asleep: Boolean, down: Boolean): String {
    val why = when { down -> "no session running"; asleep -> "asleep"; else -> "the link is not steady" }
    // R2 (RG-3): the phone is claimed only when the hook answered that it showed it
    val wontShow = "the phone will not show it — notifications are off for Damage or for its Glasses battery channel"
    return when {
        said.hookRan && said.shown && canPaint -> "the phone and the glasses"
        said.hookRan && said.shown -> "the phone only ($why)"
        said.hookRan && canPaint -> "the glasses only ($wontShow)"
        said.hookRan -> "nowhere ($wontShow; $why)"
        canPaint && said.hookSet -> "the glasses only (the phone's hook failed)"
        canPaint -> "the glasses only (this host has no phone path)"
        // reachable only through a hook that threw: with no hook and no paint the latch does not say
        // (a hook that answered "not shown" is the `nowhere` above: the latch counted the hook as a teller)
        else -> "nowhere (the phone's hook failed; $why)"
    }
}

/** The chrome's part of a battery reading — chrome never justifies its own flush (§8.3): the new
 *  value rides the next content flush or the idle chrome tick. LOOP-ONLY. `ev.ringPct` is ignored:
 *  the ring battery has no source and no cell (`CLAIMS.md`); the relay listener stays only to log
 *  a frame if a future CFW ever pushes one. */
internal fun Shell.applyBatteryToChrome(ev: TransportEvent.Battery) {
    ev.glassesPct?.let { glassesBattery = Chrome.Battery(it) }
    chromeDirty = true
}

/** The session is over (or never started): keyed pushes are held from now on. Every place a
 *  session ends reaches this, each with `running` already false — so it is also where the `power`
 *  note says `down` (0.64), AFTER the lock: the journal takes its own. */
internal fun Shell.holdPushes() {
    synchronized(heldLock) { windowsLive = false }
    // P5 item 3 (review 1b RH-5, its fix 2 — the root): a sleep's release coroutine and its pacing loop are keyed
    // on `silentGen`; bumped where every session ends, one that runs late fails its guard instead of turning the
    // lease off under the next start (or writing a real RELEASE into the next session). No pin from outside: it
    // needs a coroutine held between its launch and its first line.
    silentGen++
    notePower()
}

// ---------------------------------------------------------------- 0.64: the `power` notes
/**
 * 0.64 (`HANDOFF.md` §75.4): one `power` note whenever the shell's power state CHANGES, so
 * `tools/journal_report.py` can charge each percent of the glasses' battery to the state it was
 * lost in: `lit` (painting), `shell-silent` (the shell's own silent clock screen), `rest`,
 * `fw-silent` (asleep for the firmware's Silent Mode, a refusal streak included) and `down` (no
 * session). A live state carries the glasses' level when one has been read (` 61%`); a session's
 * first note may have none — the start's call runs before the loop has handled a reading.
 *
 * ONE derived state, read where it can change: after every loop message, on the start path just
 * before the loop launches, and at every session end ([holdPushes]) — so the `mode =` sites and
 * the sleep's transitions need no hook each. The envelope: (a) `down` at every session end,
 * re-derived at every start; a process that ends without writing one is closed in the report by
 * the next process start's notes. (b) No wait. (c) The token itself; nothing is keyed on an older
 * value. (d) The loop, the start path and the stop paths: the compare, the set and the write are
 * under one lock, so the notes are in the order of the changes; `mode` is read only while a
 * session runs, which is the loop's or the start path's own thread. (e) `running` and `sleep`
 * are each read once. (f) Every `mode =` site and every sleep transition — the per-message call;
 * every session end — [holdPushes].
 */
internal fun Shell.notePower() {
    val live = running
    val s = sleep                                           // one read (it is `@Volatile`)
    val now = when {
        !live -> "down"
        s == SleepReason.REST -> "rest"
        s == SleepReason.SILENT -> "fw-silent"
        mode == Mode.SILENT -> "shell-silent"
        else -> "lit"
    }
    synchronized(powerLock) {
        if (now == lastPower) return
        lastPower = now
        journal.note("power", if (live) now + (glassesBattery?.let { " ${it.pct}%" } ?: "") else now)
    }
}

/** §72: a start that failed before this session's loop launched. Its transport events go
 *  through [keepWhileDown], the same decision as one arriving with no session; every other
 *  message stays queued, in its order, for the next session as before (a completion, a
 *  notice). The loop is not running, so nothing else drains the channel meanwhile. A post
 *  from another thread during the drain can land ahead of the re-posted ones (accepted:
 *  each window's completions carry their own sequence guards). */
internal fun Shell.dropTransportEventsOfFailedStart() {
    val keep = ArrayList<Msg>()
    while (true) {
        val m = msgs.tryReceive().getOrNull() ?: break
        queued.decrementAndGet()
        if (m !is Msg.Trans || keepWhileDown(m)) keep.add(m)
    }
    for (m in keep) enqueue(m)   // decided above: a kept Trans is not judged a second time (R2, RH-N1)
}

/** The word the status cell shows, from the pump's ONE link-state snapshot; a change marks
 *  the chrome dirty and rides the next flush or the idle tick like any other cell (§8.3). */
internal fun Shell.refreshStatusWord(st: LinkState) {
    val w = ShellState.of(
        connected = st.connected, silent = glassesSilent, rebuilding = restartRequested,
        leaseHeld = st.leaseHeld, halted = haltedEpoch != null,
        faultOpen = faults.anyOpen(time.millis()) || lastDivergence != null,
        linkSlow = linkParamsSlowShown).word
    if (w != statusWord) { statusWord = w; chromeDirty = true }
}

/**
 * An EVENT — a fault of class [cls] — becomes a notice, never a status-bar line (Adam,
 * 2026-09-16; `HANDOFF.md` §66.2, §69). LOOP-ONLY. One notice per class per episode
 * ([FaultEpisodes]): a repeat updates the one box's count at ×2, ×4, ×8 … — unless Adam
 * dismissed it ([dismissNotice] mutes the episode), and then it stays dismissed until the
 * class has been quiet for a minute; the phone hears an [urgent] class once per episode. A
 * fault notice ignores Global `Notify · Damage` (that row gates the WM's own courtesy notices;
 * an app's notices are gated by its own rows, `noticeAllowed`). It is POSTED,
 * never painted from here: this runs inside the loop's own catch blocks, and whatever the
 * box's paint does it does as an ordinary message, under the same catch — so it cannot
 * throw out of one either. The journal and the log are the caller's, as before.
 */
internal fun Shell.raiseFault(cls: String, body: String, urgent: Boolean = false, source: String = cls) {
    try {
        val v = faults.raise(cls, urgent, time.millis())
        if (v.ring) onUrgent?.invoke(source, body)
        val src = "DAMAGE · $source"
        val text = when (v.action) {
            FaultEpisodes.Action.POST -> body
            FaultEpisodes.Action.UPDATE -> "$body (×${v.count})"
            FaultEpisodes.Action.NONE -> null
        }
        if (text != null) post(Msg.Notice(Notifications.Notice(src, cls, text, wallClock().hhmm, fault = true)))
        if (v.action == FaultEpisodes.Action.POST) scheduleFaultClose()
    } catch (t: Throwable) {
        Log.e("shell", "raising the '$cls' fault notice failed — the log and the journal hold the fault itself", t)
    }
}

/** Whether a fault of the link's own traffic is news: with the link down, the session not
 *  started or a rebuild asked for, the cell's word already says so, and the fault belongs to
 *  a session that is ending — as a notice it would only wait in the queue as a stale box. */
internal fun Shell.linkUpAndSteady(): Boolean = linkUpAndSteady(transport.state.value)

/** The same rule from a link state the caller already read (ONE read per decision). */
internal fun Shell.linkUpAndSteady(st: LinkState): Boolean = st.connected && st.started && !restartRequested

/** The `fault` word clears itself: look again once the oldest open episode may have closed. */
private fun Shell.scheduleFaultClose() {
    val at = faults.nextCloseAt() ?: return
    val gen = ++faultCloseGen
    scope.launch {
        delay(maxOf(50L, at - time.millis() + 50L))
        if (running) post(Msg.Run { if (gen == faultCloseGen && faults.anyOpen(time.millis())) scheduleFaultClose() })
    }
}

// ------------------------------------------------------ the shell asleep (§36, §37.0; 0.64: the reason)
/** The journal kind of a note about the sleep itself: `rest` under a rest, `silent` otherwise —
 *  `REMINDER.md` reads Adam's Silent Mode presses from the `silent` notes, so a rest writes none. */
internal fun Shell.sleepKind(): String = if (sleep == SleepReason.REST) "rest" else "silent"

/** The once-per-session notice that the firmware's Silent Mode is on (and the phone's ring). */
private fun Shell.saySilentOnce(why: String) {
    if (silentNoticeShown) return
    silentNoticeShown = true
    services.notifyInternal("glasses",
        "the glasses are in Silent Mode ($why) — long-press both temples to wake them; the display rebuilds by itself",
        urgent = true)
}

/** The shell goes to sleep for [reason]. LOOP-ONLY (and the start path, before the loop launches).
 *  Already asleep for the same reason: nothing. A rest asked for under the firmware's Silent Mode:
 *  a note, nothing else — that mode is the stronger sleep and its exit ends the firmware's page.
 *  Silent Mode coming on during a rest: the SAME sleep under the stronger reason — nothing is
 *  released twice, this episode's pacing loop goes on under the Silent rule, the Silent notice is
 *  said; the rest is over as a rest (the push OFF wakes into a painting session).
 *  [notice] false: the Silent notice is not said (fix round 2, R2.2: a start that rested). */
internal fun Shell.enterSleep(reason: SleepReason, why: String, notice: Boolean = true) {
    val was = sleep                                         // ONE read: every branch decides from it
    if (was == reason) return
    if (was == SleepReason.SILENT) {
        journal.note("rest", "not taken — asleep for the firmware's Silent Mode already ($why)")
        return
    }
    sleep = reason
    residents.motionsForgotten()                                // C4 K4c: no motion outlives the lease
    if (menu.open) cancelMenu("the glasses sleep")              // D110 item 2: no box takes a tap on a dark panel; no frame goes out
    transitionEnd("the shell went to sleep ($why)")             // build C3 (DP2): the session's end or the wake re-grounds
    if (was == SleepReason.REST) {
        restWakeWanted = false
        chromeDirty = true
        journal.note("silent", "resting, and the firmware's Silent Mode came on — $why; its push off or the READ is the wake now")
        Log.w("shell", "resting, and the glasses are silent ($why): the same sleep, the firmware's wake")
        saySilentOnce(why)
        return                                              // the lease is released already and this episode's pacing runs
    }
    stageClear(if (reason == SleepReason.SILENT) "the glasses are silent — the lease goes, and the wake rebuilds the session"
        else "the shell rests — the lease goes, and the wake rebuilds the session")
    ledgerDropReading()            // a reading on its way is not applied while asleep (no verdict, no notice, no lane held)
    // 0.64 (P4 Q7), as [atlasLapsed] does: the release frees the glasses' cache ON PURPOSE, so a
    // cache write still in flight and a read-back still on its way must not be judged against it —
    // the write's ack read as "this layout's upload finished" and its read-back then found no
    // cache ("the glasses hold no texture cache"), or the firmware's Silent Mode refused the
    // chunk ("the glasses refused a cache write"): a fault notice and cached text off for a sleep
    // that was asked for. The completion now takes the plain path ([completeFlush]: asleep, a
    // refusal is rolled back and otherwise ignored), the read-back's answer is dropped by its
    // epoch, and the wake's session start resets everything this touches ([atlasAtSessionStart]).
    // NO keyframe is asked for here, unlike every other caller: nothing may be sent into a
    // sleeping pair (§36 — a refused image is never answered with more images; a rest has no
    // lease to paint into), and every wake is a session rebuild whose start keyframes by itself.
    atlasInFlight = null
    atlasCheckOwed("the shell went to sleep", keyframe = false)
    silentChecks = 0
    val gen = ++silentGen
    keyframeFailStreak = 0; flushFailStreak = 0; haltedEpoch = null
    chromeDirty = true
    if (reason == SleepReason.SILENT) {
        journal.note("silent", "glasses asleep — $why; no frames until they wake")
        Log.w("shell", "the glasses are silent ($why): frames stop, the lease is released; a check every ${silentPacingMs / 1000} s")
        if (notice) saySilentOnce(why)
    } else {
        // a rest paints nothing by definition and posts no notice: a box posted here could only
        // be seen after the wake, when it is no longer true
        journal.note("rest", "resting — $why; frames stop, the lease is released, the page traffic sleeps")
        Log.w("shell", "resting ($why): frames stop, the lease is released; a check every ${silentPacingMs / 1000} s")
    }
    scope.launch {
        // the wake may have rebuilt the session before this ran: a release written into the NEW
        // session frees the glasses' texture cache, clears DRAW2 and stops the renewal loop —
        // one spurious rebuild and a whole atlas again (2026-09-15, the third review). The
        // generation this episode owns is the guard, as the pacing loop below uses it.
        if (gen != silentGen || sleep == null) return@launch
        try { transport.setLeaseWanted(false) } catch (e: Exception) { Log.e("shell", "lease release while asleep", e) }
    }
    scope.launch {
        while (running && gen == silentGen) {
            delay(silentPacingMs)
            if (running && gen == silentGen) post(Msg.Run { silentTick("pacing") })
        }
    }
}

/** The asleep shell's check, on the pacing tick and on a ring event.
 *  While the glasses THEMSELVES say Silent Mode is on (the last push or
 *  READ, `LinkState.glassesSilent`) there is nothing to do: the push OFF
 *  is the wake — the 60 s poll's READ wakes too, but only on an explicit
 *  field-14 zero, and whether the glasses send one is unread
 *  (`SettingsMsg.parseSilentRestored`). When they say it is off and the
 *  shell sleeps all the same — a refusal streak: the page ended and no
 *  push came, §37.0's 22:04:28 — the session is rebuilt over a fresh
 *  connect, at most once per pacing (a ring spun twice must not ask twice). 0.64: the transport's
 *  watchdog stands down for that sleep too (`pageTrafficWanted`), so this
 *  check — or an input event — is its one way back. A REST has its own
 *  check ([restCheck]). */
internal fun Shell.silentTick(why: String) {
    val s = sleep                                           // one read
    if (s == null || restartRequested) return
    // R2 (RG-6): a link that is down, or a session not started, says nothing about the glasses — the
    // flags a link end clears read "awake" — and the keeper is already on its way (it polls `started`
    // and stops and starts the shell; the new session starts awake). Asked here, the transport refused
    // the rebuild ("no session is started") and a `rebuild` notice followed about the link being down.
    val st = transport.state.value                          // one snapshot for this check
    if (!st.connected || !st.started) return
    if (s == SleepReason.REST) { restCheck(); return }
    if (st.glassesSilent) {
        // §42: the pacing tick is counted, not journaled — ten hours asleep
        // wrote 600 identical lines. The first check, a ring event and
        // every hour's worth still land; the wake note carries the count.
        silentChecks++
        if (why != "pacing" || silentChecks == 1 || silentChecks % SILENT_CHECKS_PER_NOTE == 0)
            journal.note("silent", "still silent per the glasses ($why, check $silentChecks) — waiting for the push or the READ")
        return
    }
    val now = time.millis()
    if (now - lastRebuildAskMs < silentPacingMs) return
    lastRebuildAskMs = now
    // stage BWF (`BL-decisions.md` Part G item 1): this rebuild ends the link — kept, frames refused after an
    // answered start would be kept again at every pacing, and only a hand action ended that
    requestRebuild("the glasses say they are awake and refused the last frames ($why)", endLink = true)
}

/** A rest's paced check. Build 1 READS only: one wear query (op 7) per check, never waited on — no
 *  reply is a legal answer, and an answer is the transport's `wear` note; it acts on nothing here
 *  (`DESIGN.md` §0). A wake the transport refused is asked again instead, at most once per pacing. */
private fun Shell.restCheck() {
    silentChecks++
    if (restWakeWanted) {
        val now = time.millis()
        if (now - lastRebuildAskMs >= silentPacingMs) { lastRebuildAskMs = now; requestRebuild("the rest's wake, asked again") }
        return
    }
    val asked = transport.queryWear()                       // false = nothing went out; the note says which
    if (silentChecks == 1 || silentChecks % SILENT_CHECKS_PER_NOTE == 0)
        journal.note("rest", "still resting (check $silentChecks) — " +
            (if (asked) "wear query sent" else "no wear query sent: this transport has no session of its own to ask with"))
}

internal fun Shell.wakeGlasses(why: String) {
    if (sleep != SleepReason.SILENT || restartRequested) return
    journal.note("silent", "glasses awake after $silentChecks check(s) — $why; rebuilding the session (leaving Silent Mode ends the firmware's page)")
    Log.i("shell", "the glasses are awake ($why): session rebuild")
    lastRebuildAskMs = time.millis()
    requestRebuild(why)
}

/** A rest ends: the same session rebuild the Silent Mode wake is (the release took the flags and the
 *  glasses' cache with it). A second ask while the first is on its way (a repeated `rest=off`, a ring
 *  spun twice), or inside the pacing after a refused one (a ring spun twice asks once: the paced check
 *  asks next), asks nothing more and SAYS so — the P4 review's finding 9. A [probe] is answered every
 *  time; of the input events of one wake (a ring spun on a dark panel) only the first is, so the
 *  notes are bounded by the asks, not by the ring. */
internal fun Shell.wakeFromRest(why: String, probe: Boolean = false) {
    if (sleep != SleepReason.REST) return
    val now = time.millis()
    val notTaken = when {
        restartRequested -> "the wake is on its way already — not asked again"
        restWakeWanted && now - lastRebuildAskMs < silentPacingMs ->
            "the wake was refused a moment ago — the paced check asks again, not this one"
        else -> null
    }
    if (notTaken != null) {
        if (probe || !restAskNotTakenSaid) journal.note("rest", "$notTaken ($why)")
        if (!probe) restAskNotTakenSaid = true
        return
    }
    restWakeWanted = true
    restAskNotTakenSaid = false
    journal.note("rest", "awake after $silentChecks check(s) — $why; rebuilding the session (the release took the flags and the cache)")
    Log.i("shell", "the rest ends ($why): session rebuild")
    lastRebuildAskMs = now
    requestRebuild(why)
}

internal fun Shell.holdProbe(value: String) {
    when (value) {
        // decisions AF.3: refused while BIND is in force — a hold would keep the rules' answers and SETTLEs from going
        "on" -> if (transport.state.value.bind) journal.note("hold", "hold=on not taken — BIND is in force (stage 4)")
        else if (testHold) journal.note("hold", "hold=on — already holding") else {
            testHold = true
            journal.note("hold", "holding — no frame is submitted until hold=off, an input event or the session's end")
        }
        "off" -> if (testHold) releaseHold("probe hold=off") else journal.note("hold", "hold=off — not holding")
        else -> journal.note("hold", "hold=$value not taken — on | off")
    }
}

internal fun Shell.releaseHold(why: String) {
    testHold = false
    journal.note("hold", "released — $why; the shell repaints its own picture")
    pumpAfter(0)
}

/**
 * G4 item 1 (his glasses, 0.80: the wrap's slide began a median 555 ms after the edge's report). Its PLAY rode the
 * batch of the pump that drew the wrap's frame, after that frame's assemble — Main's whole list repainted behind the
 * held cells, 100–170 ms of the phone's loop — and was sent after it. Now the PLAY and the rules' answer (the DISCARD
 * naming the wrapped row, the riding LIST, whatever table messages are owed) go first, in a flush of their own, before
 * the frame is assembled: the model takes END and holds the areas as the batch path did. Not when a COMMIT is planned
 * (the batch path applies its END first) or a keyframe is owed (it closes every instance; the row is drawn as today).
 */
internal suspend fun Shell.mainWrapFirst(st: LinkState, nowMs: Long): Boolean {
    if (!(local.active && st.bind && st.leaseHeld) || comp.needsKeyframe) return false
    // B082 (the focused read's W2): only once the rules know what is in front — this runs before the pump's
    // `syncLocalFront`, and asking them earlier, in the pump where a cover appears, made a false DISCARD and a
    // `snapback cause=moved` record (their `observe` saw the covered row −1 against the list still in front)
    if (localFront()?.second !== localFrontNow) return false
    if (local.plan(localRow()).isNotEmpty()) return false
    val wrap = mainWrapPlan(nowMs) ?: return false
    // B082 (the focused read's L1): a throw from the END paint is said, keyframes (a half-applied END on the lens
    // painted first is re-grounded by it) and leaves the answer to the batch path, which denies the wrap under the
    // owed keyframe and answers with the DISCARD — so it cannot repeat at every pump
    try { comp.holdEnds(listOf(wrap.end), nowMs) }
    catch (e: Exception) {
        Log.e("shell", "the wrap's END could not be painted", e)
        journal.note("assemble-error", "the wrap's END: $e")
        raiseFault("assemble", "the wrap's END could not be painted: ${e.message ?: e::class.simpleName} — keyframing", urgent = true, source = "compositor")
        comp.requestKeyframe("the wrap's END could not be painted")
        return false
    }
    val tail = listOf(wrap.play) + local.tail(localRow(), nowMs, emptySet(), frame = false, wrapped = true)
    lastWrapAssemblesBefore = assembleCalls - edgeAssembleMark
    val id = submitLocalOnly(tail, "WRAP")
    // the focused read's N8: the note names the flush, so its `done` row prices the wrap's start against the report
    journal.note("local", "the wrap's PLAY went ahead of its frame as flush ${id ?: "(not submitted)"}: ${tail.size} message(s), " +
        "${tail.sumOf { it.size }} B, ${nowMs - edgeAtMs} ms after the edge's report reached the shell")
    wrapSent(wrap)
    afterWrapSubmitForTest?.invoke()
    return true
}

internal fun Shell.periodRecheck(inMs: Long) {
    val gen = ++periodRecheckGen
    scope.launch { delay(inMs); if (running) post(Msg.Run(dropped = {}) { if (gen == periodRecheckGen) post(Msg.Pump) }) }
}

internal fun Shell.localBodyRead(ev: TransportEvent.LocalBody) {
    // B083 (2c; his edge bursts): the wrap drew its last step — what Main holds behind it (the row a burst of edges
    // reached) goes now, not at the end of the wrap's start allowance, unless a later motion holds those cells too.
    // Pacing on a report; a lost body leaves the allowance's end, as before
    if (ev.slot == ListStaging.WRAP_SLOT && ev.tag == wrapTagOut && ev.outcome == wm.damage.core.wire.DamageMsg.OUTCOME_DREW &&
        comp.deferring && comp.deferUntilMs <= wrapHeldUntil) {
        val early = comp.deferUntilMs - time.millis()
        if (comp.releaseDeferred(Long.MAX_VALUE)) {
            journal.note("local", "the wrap's last step came: the cells held behind it go now, $early ms before its allowance ended")
            post(Msg.Pump)
        }
    }
    // K1-2 stage 3 (the spec §6's BF row, pin 14): a body is the list's whose report named its tag (field 7) — a late
    // body of Main's fire after a window's list came in front moves Main's period, never the window list's; the wrap's
    // (slot 1) is Main's; a slot-0 body whose report did not arrive is Main's only while no window's list has been staged
    // this process (below stage 5, as before) — else whose it was is not known, and it is used for nothing (decisions CY,
    // the first review of 3a's finding C: credited to Main, a window list's step raised Main's period)
    val known = reportListByTag[ev.tag]?.takeIf { ev.slot != ListStaging.WRAP_SLOT }
    val b = if (known == null) mainList.takeIf { ev.slot == ListStaging.WRAP_SLOT || windowList.listBind.stagings == 0 } ?: return
        else lists.firstOrNull { it.listNo == known } ?: return
    val ms = b.listBind.staging ?: return
    val list = b.listBind.list ?: return
    if (ev.slot != list.slot && ev.slot != ListStaging.WRAP_SLOT) return
    // C4 K4c: of the list whose LIST the report named — a late body of one resident never moves another's period
    if (residents.firedFrom(ev.tag)?.let { it.phoneMark != list.mark } == true) return
    val steps = (ev.drawn ?: 0L) + (ev.folded ?: 0L)
    // G4 item 2: a local instance's own body (no END written) closed by RIGHT — counted, never a keyframe. Every step
    // drawn: at END. Short of them, the partial step on the panel goes at the next present, which the close makes
    // whole (the stale mark): the answer's — the COMMIT writes END and presents, the DISCARD presents — or, with the
    // report lost, the frame of its stock message applied as today; a COMMIT that never lands is a failed flush whose
    // rollback repaints, a session's end a keyframe (B082, the focused read's W3: the repaint here repaired nothing)
    if (ev.outcome == wm.damage.core.wire.DamageMsg.OUTCOME_CLOSED && ev.endCrc == 0L && ev.slot == list.slot) {
        if (steps >= ms.t) local.counts.merge("localClosedAtEnd", 1, Int::plus)
        else {
            local.counts.merge("localClosedShort", 1, Int::plus)
            journal.note("local", "slot ${ev.slot} tag 0x%04x closed on the glasses after $steps of ${ms.t} steps".format(ev.tag))
        }
    }
    if (steps > ms.t) journal.note("local", "slot ${ev.slot} tag 0x%04x outcome ${ev.outcome} reported $steps steps against T ${ms.t}: above it, not a period sample".format(ev.tag))
    val us = ev.stepUs ?: return
    if (steps != ms.t.toLong() || us <= 0L) return
    b.stepWindow.addLast(us)
    while (b.stepWindow.size > PERIOD_WINDOW) b.stepWindow.removeFirst()
    b.periodSamplesSinceChange++
    if (b.listPeriodWanted() != null) post(Msg.Pump)
}

internal fun Shell.wrapSent(w: MainWrap) { wrapTagOut = w.tag; wrapHeldUntil = w.end.untilMs }

/**
 * Decisions AZ.4: the pan across Main's wrap, when the rules found an edge at an end of the bound list with the row now
 * the other end ([LocalRules.wrapPlan]) and the staging wraps. The same pan as a notch's (the bound entry's program,
 * period and T: the `Animations` rows), its parameters for the row just past the end ([ListStaging.wrapParams]), in
 * [ListStaging.WRAP_SLOT]: END is Main's paint at the wrapped row; the model takes it, and holds what Main repaints
 * inside the areas until the motion has ended — its start a flush after this one, so one allowance
 * ([WRAP_START_MS]) past the steps. The mirror holds the instance, so a later flush that meets it CLOSEs it first.
 * None on a ring staging (stage 5 where Main's paint wraps: no wrap record, [ListStaging.wrapPan] null), and no
 * other staging at stage 5 holds a wrap record, so no wrap PLAY meets a transition (C3 X2M0, decisions AZ (2)).
 */
internal fun Shell.mainWrapPlan(nowMs: Long): MainWrap? {
    val w = local.wrapPlan(localRow()) ?: return null
    val ms = mainList.listBind.staging ?: return null
    if (w.list.list != ListStaging.LIST || mainList.listBind.list?.mark != w.list.mark) return null
    val pan = ms.wrapPan(w.step) ?: return null
    val p = ms.wrapParams(pan, w.cPrime) ?: return null
    // B082: the wrap draws its own record, which a re-stage in pieces may be writing: no PLAY while a piece written or
    // on its way meets its read range (§5.6) — until the re-stage is booked the edge goes as today (SPLIT2). K1-2 stage 2
    // (decisions CP): a re-stage while the list is in front writes only inside that range (a band form's move: the
    // spare slots and the item table lie between the wrap's record and its program), and one that writes the strip goes
    // only withdrawn, when the rules hold no list in front and plan no wrap — so no wrap plays during any re-stage
    val c = stageCursor
    if (c != null && c.rec.key is ListStageKey) {
        val range = pan.program.firstRange(p)
        val sent = c.pieces.take(c.next + (if (stageInFlightRec === c.rec) 1 else 0))
        if (sent.any { pc -> pc.ranges.any { it.first <= range.last && range.first <= it.last } }) return null
    }
    val tag = WRAP_TAG + (wrapTags++ and 0xFFF)
    val play = try { wm.damage.core.motion.Motion.play(pan.program, ListStaging.WRAP_SLOT, ms.periodInForce, tag, 0, p) }
        catch (e: wm.damage.core.geom.LintError) { journal.note("local", "the wrap's PLAY is refused offline (${e.message}) — the row is drawn as today"); return null }
    val until = nowMs + (ms.t + 1L) * ms.periodInForce * 1000L / 1024 + WRAP_START_MS
    return MainWrap(play, Compositor.EndPlan(ListStaging.WRAP_SLOT, pan.program.tracks.map { it.areaL to it.areaR },
        { left, g -> if (!left && wrapPaintFailsForTest) throw wm.damage.core.geom.LintError("a test: the wrap's END paint fails"); ms.paintEnd(pan, p, left, g) }, until), tag)
}
