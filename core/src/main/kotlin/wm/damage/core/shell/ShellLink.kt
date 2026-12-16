// The shell's side of the transport: link states, events and the session's start.
// Extensions of `Shell`: the state they read and write, the nested types and the companion are in Shell.kt.
package wm.damage.core.shell

import kotlinx.coroutines.launch
import wm.damage.core.transport.bind
import wm.damage.core.transport.TransportEvent
import wm.damage.core.util.Log
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.shell.Shell.Msg
import wm.damage.core.shell.Shell.SleepReason
import wm.damage.core.shell.Shell.Companion.FAULTS_EXPECTED_ASLEEP
import wm.damage.core.shell.Shell.Companion.REFUSALS_TO_SLEEP
import wm.damage.core.shell.Shell.Companion.URGENT_TRANSPORT_FAULTS

// ------------------------------------------------------------------ transport
/** A stock scroll message or click from the ring while the rules are active (§6.7 P2, P5): read against the echo owes
 *  before it is handled. A gesture made on a screen ([TransportEvent.Input.injected]) is no stock message — no lens fired
 *  for it — so it is handled at once, and the rules see the row move ([LocalRules] `observe`: the slot's
 *  answer is a DISCARD naming it). */
internal fun Shell.localReads(ev: TransportEvent.Input): Boolean =
    !ev.injected && ev.source == EvenHubMsg.SRC_RING && local.active && wm.damage.core.local.LocalRules.Stock.of(ev.type) != null

internal fun Shell.handleTransport(ev: TransportEvent) {
    when (ev) {
        // §6.7 P2, P5: a stock scroll message or click is read against the echo owes BEFORE it is handled
        is TransportEvent.Input -> {
            lastInputAtMs = time.millis()
            if (!localReads(ev)) handleInput(ev.type, ev.source)
            else localVerdict(local.stock(wm.damage.core.local.LocalRules.Stock.of(ev.type)!!, localRow(), time.millis()))
        }
        is TransportEvent.Text -> handleTypedText(ev.line)
        is TransportEvent.FlushDone -> completeFlush(ev)
        is TransportEvent.Battery -> {
            applyBatteryToChrome(ev)
            if (ev.glassesPct != null) batterySeenThisSession = true    // the held reading is older than this one
            // the low-battery latch. The glasses' half needs a
            // shell that can paint: awake (never an image into a pair that refuses them) and a
            // link that is up and steady. One read of each.
            val asleep = glassesSilent
            val canPaint = !asleep && linkUpAndSteady()
            val said = batteryReading(ev, canPaint)
            if (said.verdict == BatteryLatch.Verdict.SAY) {
                val pct = ev.glassesPct!!
                // Posted directly, not through `raiseFault`: no fault episode opens and the status
                // cell does not say `fault`. `fault = true` is used for its one effect — the notice
                // is shown whatever Global `Notify · Damage` says (`noticeAllowed`). It is NOT
                // withdrawn when the latch opens again (the phone's notification is): it stays in
                // the queue as the record that the level was crossed.
                if (canPaint) post(Msg.Notice(Notifications.Notice("DAMAGE · glasses", "battery",
                    "glasses battery $pct% — time to charge", wallClock().hhmm, fault = true)))
                journal.note("lowbatt", "said at $pct% — " + lowbattWhere(said, canPaint, asleep, down = false), ev.atMs)
            }
        }
        // rest mode READS wear only (`DESIGN.md` §0): a wear report acts on nothing here —
        // the transport's `wear` note is the record, and `LinkState.worn` the state
        is TransportEvent.Wear -> {}
        // the 115 reports in the same ordered flow as the stock messages (P2), the telemetry
        // reads (P1's refusal record, `tapsLive`), RIGHT's 114 bodies while BIND is in force (the counting)
        is TransportEvent.Applied -> {
            lastInputAtMs = time.millis()
            // the list each fire's instance (tag S, `FIRMWARE.md` §6.4) belongs to, by
            // its report's field 7 — its 114 bodies are that list's period samples ([localBodyRead])
            ev.report.s?.let { s -> ev.report.list?.let { reportListByTag[s] = it } }
            residentFired(ev.report)
            // a report handled between a change of the list in front
            // and the pump that tells the rules ([syncLocalFront], past the room check) is judged against the list the
            // rules hold — so it is handed no row (`focus`, applied to the screen in front), never adopted onto
            // the other list's row: Main and a window list, the wheel and either,
            // and two resident lists, both glasses list 1 (the place tells them apart)
            val told = localFrontNow == null || slot0List() == localFrontNow?.list && (slot0() == null || localPlace() == localPlaceNow)
            localVerdict(local.report(ev.report, if (told) localRow() else -1, ev.atMs), ev.report.eventId)
        }
        is TransportEvent.LocalRead -> {
            ev.flagsInForce?.let { local.bindInForce(it and wm.damage.core.wire.DamageMsg.FLAG_BIND != 0) }
            local.telemetry(ev.boundIds, ev.refusal27, ev.batch14, ev.refusal26, ev.atMs)
            // AU.4: the counters' note when a value changes (and once after a session start), not at every read
            if (local.active) local.localNote(ev.fields).let { n -> if (n != localNoteSaid) { localNoteSaid = n; journal.note("local", n, ev.atMs) } }
            post(Msg.Pump)
        }
        is TransportEvent.LocalBody -> {
            // a body whose tag is in the lanes' range (0xA000–0xAFFF) reports
            // one of a window's held lanes (`WindowLanes`, slots 0 and 1), which its own reader takes from the `motion`
            // note ([laneNotify]). The list's two readers take a body by its slot, so they would count a lane's stop
            // in slot 0 as a list snap-back and give a lane's step count to Main's period: they do not get it. This
            // rests on a list fire's tag S starting from 0 at a fresh acquire and never reaching 0xA000 in one lease
            val lane = ev.tag and 0xF000 == WindowLanes.TAG
            if (!lane) local.body114(ev.slot, ev.tag, ev.outcome, ev.reason)
            if (!lane && ev.slot == ListStaging.SLOT) when (ev.outcome) {
                wm.damage.core.wire.DamageMsg.OUTCOME_DREW, wm.damage.core.wire.DamageMsg.OUTCOME_CLOSED -> residents.body(ev.tag, null)
                wm.damage.core.wire.DamageMsg.OUTCOME_COMMITTED -> residents.body(ev.tag, (ev.drawn ?: 0L) + (ev.folded ?: 0L))
            }
            transitionBody(ev)
            if (!lane) localBodyRead(ev)
        }
        is TransportEvent.SilentMode ->
            if (ev.on) enterSleep(SleepReason.SILENT, "the firmware's Silent Mode is on")
            else when (sleep) {                                 // one read
                SleepReason.SILENT -> wakeGlasses("the firmware's Silent Mode is off")
                // not reachable through the transport (it emits CHANGES only, and an ON would have
                // changed the reason first); the guard keeps a stray OFF from waking a rest if it ever is
                SleepReason.REST -> journal.note("rest", "the firmware's Silent Mode went off while resting — the rest goes on")
                null -> {}
            }
        is TransportEvent.Lease -> {
            if (!ev.held && glassesSilent) {
                // released on purpose: not a loss, no keyframe, no notice
                chromeDirty = true
            } else if (!ev.held) {
                // fail-open fired: stock repainted; a keyframe is required on
                // reacquire (§5.16) and the failure is surfaced loudly
                raiseFault("lease", "framebuffer lease lost — ${ev.detail}", urgent = true)
                comp.requestKeyframe("the lease was lost")
                atlasLapsed()                // the cache went with the lease
                // a Damage build cleared the session's flags and the cache's size with the lease
                // (`FIRMWARE.md` §3, §4): the renewal that follows is a fresh acquire nothing re-arms,
                // so the session is rebuilt — the start takes the size, arms DRAW2 and the wanted
                // flags again and the shell adopts the glasses as they are
                if (transport.state.value.damageContract > 0 && !restartRequested)
                    requestRebuild("the framebuffer lease lapsed on a Damage build — its flags went with it")
            } else {
                // the cache is allocatable again. Not gated on the status TEXT:
                // any fault between the lapse and the re-acquire
                // overwrites it — and a fault is near certain there, since the atlas chunk in
                // flight at the lapse is refused — and the upload would then never restart, so
                // cached text would stay dark for the rest of the session.
                atlasLeaseBack()
            }
            chromeDirty = true
        }
        is TransportEvent.Link -> {
            // the cell's `no link` is derived from the link state itself ([refreshStatusWord])
            // the arm and the reason reach the journal: without them,
            // alternating-arm session rebuilds (thirteen in a day, once)
            // leave no trace but a "characteristic gone" fault
            journal.note("link", if (ev.connected) "up: ${ev.detail}" else "DOWN: ${ev.detail}", ev.atMs)
            chromeDirty = true
        }
        is TransportEvent.DiagFlags -> {
            val setFlags = ev.flags.filterValues { it }.keys
            if (setFlags.isNotEmpty()) {
                // any sticky flag is a HARD error: panic keyframe (§9.2b)
                journal.note("panic", setFlags.joinToString())
                raiseFault("diag", "divergence flags: $setFlags — keyframing", urgent = true)
                comp.requestKeyframe("the shadow reported divergence flags")
                scope.launch { transport.clearDiagFlags() }
            }
        }
        is TransportEvent.Fault -> {
            if (glassesSilent && ev.what in FAULTS_EXPECTED_ASLEEP) {
                // a refusal that lands while the glasses are silent (a
                // frame in flight at the sleep) is the expected answer,
                // not a fault to shout about. The firmware
                // MODEL's own refusal joins `imgres` — a v2 op, a cached draw or a cache write
                // decoded after the release has no lease, which the simulator reports as `decode`
                // and a hardware transport's mirror as `mirror/decode`; a later fragment of an image
                // already on its way at the release is how one gets there. Raised as a fault it would be
                // a notice waiting in the queue for the wake. The kind follows the sleep's reason:
                // a rest writes no `silent` note.
                journal.note(sleepKind(), "refused while asleep (${ev.what}): ${ev.detail}", ev.atMs)
            } else {
                journal.note("fault", "${ev.what}: ${ev.detail}", ev.atMs)
                // with the link down or the session rebuilding the cell already says so, and a
                // fault of the ending session would only wait in the queue as a stale box; an
                // `imgres` is a refused image — never answered with a box's images, its
                // streak puts the glasses to sleep and THAT is said once
                if (ev.what != "imgres" && linkUpAndSteady())
                    raiseFault("transport/${ev.what}", "${ev.what}: ${ev.detail}",
                        urgent = ev.what in URGENT_TRANSPORT_FAULTS, source = "transport")
            }
        }
        is TransportEvent.Note -> {
            journal.note(ev.kind, ev.detail, ev.atMs)   // a fact: the journal only (with its own time)
            if (ev.kind == "link") noteLinkRegime()   // the transport's own parameter facts
            // the one dev probe that is the shell's (the ledger lives here): the transport journals
            // every probe as this note and sends nothing for this one
            if (ev.kind == "probe" && ev.detail == "cache=miscount") probeCacheMiscount()
            // `FIRMWARE.md` §5.6: RIGHT's END CRC in a motion notify disagrees with the
            // mirror's — the shadow is not what belief holds there; one keyframe reseeds both (it also closes
            // every instance on the glasses)
            if (ev.kind == "divergence" && ev.detail.startsWith("motion")) comp.requestKeyframe("a motion END CRC disagreed (${ev.detail})")
            // the feel session's probe played a test program and its PLAY is acknowledged
            // — END goes into belief as the glasses wrote it into their shadow, so when the instance ends the
            // agreement check finds END on both sides (no divergence, no keyframe)
            if (ev.kind == "motion") wm.damage.core.motion.TestPrograms.playedName(ev.detail)?.let { testProgramEndIntoBelief(it) }
            if (ev.kind == "motion") noticeNotify(ev.detail)          // a refused notice PLAY
            if (ev.kind == "motion") laneNotify(ev.detail)            // a held lane's stretch drew, was closed or refused
            if (ev.kind == "motion" && txb.notify(ev.detail)) post(Msg.Pump)   // RIGHT reported the probe's PLAY
        }
        is TransportEvent.Presented ->         // FIRMWARE.md §3 (F1.3): a panel transfer timed on the glasses; §4: its path
            journal.present(ev.seq, ev.workerUs, ev.copyUs, ev.transferUs, ev.path, ev.atMs)
    }
}

private fun Shell.completeFlush(ev: TransportEvent.FlushDone) {
    completionsSeen++                             // a completion of any kind (content, atlas, stage)
    flushesOut -= ev.id
    cacheLedger.writeDone(ev.id, ev.ok, time.millis())   // a booked cache write counted (or lost) here, whoever wrote it
    if (ev.id == atlasInFlight) { atlasDone(ev); return }
    if (ev.id == stageInFlight) { stageDone(ev); return }
    // the flush that carried the notice's PLAY failed — the phone's steps for that box
    if (ev.id == noticePlayFlush) { noticePlayFlush = null; if (!ev.ok && !glassesSilent) noticeFallback("the flush carrying its PLAY failed (${ev.error})") }
    if (lanes.flushDone(ev.id, ev.ok, time.millis(), ev.wroteAtMs, ev.ackAtMs)) post(Msg.Pump)   // a lane's PLAY landed
    pulseFlushDone(ev)                             // a PULSE or a count 0 answered
    txb.flushDone(ev.id, ev.ok, ev.error)          // the probe's PLAY landed (its tag named) or failed
    transitionFlushDone(ev)                       // the records' write, the out half, the PLAY-AFTER, a frame's
    val a = inflightFlushes.remove(ev.id)
    journal.flushDone(ev.id, ev.ok, ev.ackMs, ev.bytes, ev.error, ev.tookAtMs, ev.wroteAtMs, ev.ackAtMs)
    // §6.11: a tail-only flush that failed — an answer, a SETTLE or a re-send lost — is a divergence: keyframe
    if (localOnlyFlushes.remove(ev.id) && !ev.ok && !glassesSilent) {
        journal.note("local", "a flush of local-input messages only failed (${ev.error}) — keyframing (§6.11)")
        comp.requestKeyframe("a local-input flush failed")
        post(Msg.Pump)
    }
    for (h in lists) h.listBind.tailDone(ev.id, ev.ok)      // a programs switch's SETs landed on both lenses (or go again)
    for (p in windowList.parked) p.bind.tailDone(ev.id, ev.ok)
    residents.flushed(ev.id, ev.ok)
    // a refused flush that carried the rules' messages: the whole table again (`LocalRules.tableAgain`, marked)
    if (localTailFlushes.remove(ev.id) && !ev.ok && ev.error?.contains("ImgResCmd") == true && !glassesSilent) {
        local.tableAgain("a flush carrying local-input messages was refused (${ev.error})")
        post(Msg.Pump)
    }
    // an id this session did not send (the start cleared what the last one left; ids never repeat) —
    // its `done` line above is its record; it is no failure, success or link reading of this session's
    if (a == null) return
    if (!ev.ok) {
        mirrorWhole = true            // a failed flush (each arm below rolls back) — the next check is whole
        // 🔴 A REFUSAL is not a failure to recover from by sending more:
        // the firmware in its Silent Mode
        // answers a 37-byte delta and every keyframe after it with
        // ImgResCmd status 5, and a panic/keyframe loop here would send a
        // 20 KB keyframe every 3.5 s (seen for a quarter of an hour), which is
        // most likely what kept the both-temple gesture from getting through.
        // Three refusals in a row put the glasses to sleep here — the
        // push is the primary signal (handleTransport), this is the
        // fallback for a missed one — and a refusal that lands after
        // that is rolled back and otherwise ignored.
        val refused = ev.error?.contains("ImgResCmd") == true
        refusalStreak = if (refused) refusalStreak + 1 else 0
        if (glassesSilent) {
            comp.rollback(a)
            return
        }
        if (refused && refusalStreak >= REFUSALS_TO_SLEEP) {
            Log.e("shell", "flush ${ev.id} refused: ${ev.error}")
            comp.rollback(a)
            enterSleep(SleepReason.SILENT, "the glasses refused $refusalStreak frames in a row")
            return
        }
        Log.e("shell", "flush ${ev.id} FAILED: ${ev.error}")
        // a flush the session's own end swept is the link's story, told by the cell's word; and
        // a REFUSAL never raises a box — its paint would answer a refused image with more
        // images: the streak above is that path, and the journal holds each one
        val steady = linkUpAndSteady()             // ONE read for the notice and the two arms below
        if (!refused && steady) raiseFault("flush", "a flush failed: ${ev.error}")
        comp.rollback(a)
        // the `halt` and `resync` arms follow the notice's rule — a failure the
        // session's end swept counts toward no streak (three of them would ring the phone and save a `resync` notice
        // for the next session). The log line and the journal's `done` above are its record.
        if (!refused && !steady) return
        // a KEYFRAME that fails three times in a row cannot be helped by
        // another keyframe (the frame itself is undisplayable — past the
        // firmware's caps): halt until the content changes, with ONE loud
        // notice, instead of a failure loop that repeats at the phone
        keyframeFailStreak = if (a.keyframe) keyframeFailStreak + 1 else 0
        if (keyframeFailStreak >= 3) {
            haltedEpoch = comp.epoch
            keyframeFailStreak = 0
            flushFailStreak = 0
            journal.note("halt", "keyframe failed repeatedly (${ev.error}) — waiting for content to change")
            raiseFault("halt", "this frame cannot be displayed (${ev.error}) — the display resumes when the content changes",
                urgent = true, source = "compositor")
            return
        }
        if (++flushFailStreak >= 3) {
            // three consecutive failures: stop re-partitioning the same
            // damage and reset with a keyframe, loudly
            journal.note("panic", "flush failure streak — keyframing")
            raiseFault("resync", "repeated flush failures (${ev.error}) — keyframe resync", urgent = true, source = "compositor")
            comp.requestKeyframe("three flushes failed in a row")
            flushFailStreak = 0
        }
    } else {
        flushFailStreak = 0
        keyframeFailStreak = 0
        refusalStreak = 0
        noteLinkRegime()
        // the rows this flush touched join the shell's span until a check agrees
        for (t in a.touched) if (t.rect.h > 0 && t.rect.w > 0) {
            mirrorSpanLo = minOf(mirrorSpanLo, t.rect.y); mirrorSpanHi = maxOf(mirrorSpanHi, t.rect.bottom - 1)
        }
        checkMirrorAgreement()
    }
}
