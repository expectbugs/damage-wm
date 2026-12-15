// The probe `txbench`: its runs, one at a time.
// Extensions of `Shell`, cut from Shell.kt by tools/move_functions.py: the state they read and write, the nested
// types and the companion stay in Shell.kt.
package wm.damage.core.shell

import kotlinx.serialization.json.add
import wm.damage.core.transport.LinkState
import wm.damage.core.geom.Rect
import wm.damage.core.transport.Arm
import wm.damage.core.transport.FlushRequest
import wm.damage.core.wire.CfwModes
import wm.damage.core.transport.draw2
import wm.damage.core.transport.bind
import wm.damage.core.transport.effects
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg

// ------------------------------------------------------------------ C3 stage TXB: the probe `txbench`
/** Why the probe may not run now — §1.2's conditions, read again at every pump while it runs (null: it may). */
private fun Shell.txbBlocked(st: LinkState): String? = when {
    !linkUpAndSteady(st) -> "the link is down or the session is rebuilding"
    glassesSilent -> "the glasses are asleep (Silent Mode or a rest)"
    !st.effects -> "stage 5 is not in force (EFFECTS)"
    !st.bind || st.cacheSize != CfwModes.CACHE2_MAX_RIDERS -> "the session's cache is ${st.cacheSize} B${if (st.bind) "" else " without BIND"}, not 256 KiB with Main's own region"
    !st.draw2 || !st.leaseHeld -> "DRAW2 or the lease is not in force"
    stageFailed || !ledgerReadable(st) -> "the stage lane or the cache count is not available this session"
    mode != Mode.MAIN -> "Main is not in front"
    stack.open -> "an overlay is open"
    transition != null -> "a transition is in hand (slot 2 is its out half's)"
    notifications.active -> "a notice is up (slot 2 is its)"
    else -> null
}

/** What the probe's room is made of, by identity: Main's staging and a kept window list's. */
private fun Shell.txbFingerprint(): List<Any?> = listOf(mainList.listBind.staging) + windowList.stagings()

/** The probe's room (C3 TXBF, GI 1): from the end of Main's staging in its own region to the lowest of the cache's top
 *  64 KiB, a kept window list's START (a window's list is laid from the wheel's base down, so one is kept behind Main
 *  from the first window he opens with a list) and, with none kept, the wheel's base. The 64 KiB cap stays: the wheel's
 *  block is not in [txbFingerprint] and is placed at 208,896 or higher. With the room, the words naming its bounds;
 *  else why there is none, naming the list that set the top and Main's Scroll effect. */
private fun Shell.txbRoom(st: LinkState): Pair<IntRange?, String> {
    val own = mainList.listBindRegion(st)
    if (own.last + 1 >= st.cacheSize) return null to "Main has no region of its own this session (the atlas lies over it)"
    val ms = mainList.listBind.staging?.takeIf { it.regionStart == own.first } ?: return null to "Main's list is not staged in its region"
    val floor = (ms.end + 3) and 3.inv()
    val cap = st.cacheSize - CfwModes.STAGE_RESERVE
    val ws = windowList.stagings().minByOrNull { it.start }      // C4 K4c: the lowest of the lists resident
    val (top, by) = when {
        ws != null && ws.start < cap -> ws.start to "the kept list of ${windowList.stagedWords(ws)} at ${ws.start}..${ws.end}"
        ws == null && wheelBase(st) < cap -> wheelBase(st) to "the wheel's base at ${wheelBase(st)}"
        else -> cap to "the cache's top 64 KiB at $cap"
    }
    return if (top > floor) (floor until top) to "the room $floor..$top (from Main's staging's end to $by)"
        else null to "no room: ${txbMainWords(ms)} ends at ${ms.end}, at or past $by" + txbChooseAnother(ms)
}

/** Main's staging named with its Scroll effect, for the probe's refusals: "Main's staging (Scroll effect Scramble, its
 *  records 30736 B last)". */
private fun Shell.txbMainWords(ms: ListStaging): String = "Main's staging (Scroll effect " +
    (ms.recordEffect?.let { "${it.word}, its records ${ms.blobs.last().bytes.size} B last" }
        ?: (wm.damage.core.motion.ScrollEffect.byId(settings.scrollEffect) ?: wm.damage.core.motion.ScrollEffect.DEFAULT).word) + ")"

/** Where Main's staging carries its effect's records (Scramble's are about 30 KB on his glasses), the cure: another effect. */
private fun Shell.txbChooseAnother(ms: ListStaging): String =
    if (ms.recordEffect == null) "" else " — choose another Scroll effect for Main and send the probe again"

/** Why the area is not level 0 on both lenses as the mirror holds them (null: it is) — [open] also refuses a motion
 *  instance open over it (at the start; between its own PLAYs the mirror may hold the last one's area a little longer). */
private fun Shell.txbLevelZero(open: Boolean): String? {
    val m = transport.mirror
    if (!m.exact) return "the mirror here is not exact: it cannot vouch for the area"
    val a = wm.damage.core.motion.TxBench.AREA
    for (arm in Arm.entries) {
        val why = m.readPanel(arm) { p ->
            if (open && m.unknownAreas(arm).any { it.overlaps(a) }) "a motion instance is open over the area on the ${arm.name.lowercase()} lens"
            else (a.y until a.bottom).firstOrNull { y -> (y * m.stride until (y + 1) * m.stride).any { p[it].toInt() != 0 } }
                ?.let { "the ${arm.name.lowercase()} lens holds ink in row $it (rows ${a.y}..${a.bottom - 1} must be level 0)" }
        }
        if (why != null) return why
    }
    return null
}

/** `probe txbench=<list>`: a second while one runs ends it; else §1.2's conditions, the list's rows painted (their text
 *  runs surveyed, nothing counted: the atlas learns nothing from it), the records laid in the room, and the run begun.
 *  Every refusal is a `txbench` note with its reason. Loop-confined. */
internal fun Shell.txbStart(list: String) {
    if (txb.running) { txb.end("a second probe txbench=$list (send it again to start one)"); return }
    fun no(why: String) = journal.note("txbench", "txbench=$list not started — $why")
    val st = transport.state.value
    txbBlocked(st)?.let { return no(it) }
    val (room, roomWords) = txbRoom(st)
    if (room == null) return no(roomWords)
    txbLevelZero(open = true)?.let { return no(it) }
    val view = (if (list.equals("main", ignoreCase = true)) mainList.surface.view() else settingsWindow.categoryView(list))
        ?: return no("no list '$list' (main, or a Settings category: ${settingsWindow.categoryNames().joinToString(", ")})")
    val ct = cachedText ?: return no("cached text is off: no text runs are recorded")
    val fx = effectsToken(st) ?: return no("the version-2 gate refuses (the mainstage note says why)")
    // C4 K1: B5 (the cells as ROWS) only where the glasses report DamageCaps bit 12 — kind 2 is refused 5 without it
    val rows = st.damageContract >= wm.damage.core.wire.DamageMsg.CONTRACT && st.damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_ROWS != 0
    val bench = try { TxBenchRun.bench(view, kit, layout, ct, room.first, room.last + 1, fx, rows) }
        catch (e: wm.damage.core.geom.LintError) {
            val ms = mainList.listBind.staging
            return no("its records cannot be made: ${e.message} ($roomWords${if (ms == null) "" else "; ${txbMainWords(ms)}"})" + (ms?.let { txbChooseAnother(it) } ?: ""))
        }
    txb.start(list, bench, txbFingerprint(), roomWords)
    post(Msg.Pump)
}

/** The idle pump's step for the probe's records (as the lanes' areas are written, [pumpLaneStage]) — only while the
 *  room is the one the run began with, so a record never goes over a staging made since. */
internal suspend fun Shell.pumpTxbStage(st: LinkState): Boolean {
    if (!txb.running) return false
    val rec = txb.wanted() ?: run {
        for (r in txb.records) if (r.state == StagedRecord.State.SENT && stageInFlightRec !== r) r.state = StagedRecord.State.WANTED
        txb.wanted()
    } ?: return false
    if (cacheWritesHeld() || txbBlocked(st) != null || !txb.roomHolds(txbFingerprint())) return false
    return stageOwnRecord(rec, st, whole = true)
}

/** After the frame: the probe's checks (each a reason it ends) and its next PLAY alone. */
internal suspend fun Shell.txbAfter(st: LinkState) {
    if (!txb.running) {
        // an ended run hands slot 2 back: one CLOSE where RIGHT's slot 2 still holds a tag of the probe's, only on a
        // live link with the engine in force (else there is nothing to close, or a later session starts clean).
        // C3 TXBF (GI 3): none while a transition or a notice is in hand — their own PLAY in slot 2 closes the probe's
        // instance (§5.5), and a CLOSE queued now could reach RIGHT after that PLAY (the mirror is fed at the write, not
        // the submit) and end the out half or the notice's arrival; it stays owed, and the next pump after they end
        // reads the mirror again
        if (!txb.closeOwed || transition != null || notifications.active) return
        txb.closeOwed = false
        val tag = transport.mirror.motionTagIn(Arm.RIGHT, wm.damage.core.motion.TxBench.SLOT)
        if (!TxBenchRun.ownTag(tag) || !linkUpAndSteady(st) || glassesSilent || !st.effects) return
        try {
            submitFlush(FlushRequest(emptyList(), comp.epoch, "TXB", tail = listOf(CfwModes.motionClose(wm.damage.core.motion.TxBench.SLOT))))
            journal.note("txbench", "slot ${wm.damage.core.motion.TxBench.SLOT} handed back: its last instance (tag 0x%04x) closed".format(tag))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { journal.note("txbench", "slot ${wm.damage.core.motion.TxBench.SLOT}'s CLOSE was not submitted (${e.message}): its last instance stays until a write meets it") }
        return
    }
    val msg = txb.pump(txbBlocked(st), txbFingerprint(), transport.mirror.motionTagIn(Arm.RIGHT, wm.damage.core.motion.TxBench.SLOT)) {
        txbLevelZero(open = false) } ?: return
    try { txb.sent(submitFlush(FlushRequest(emptyList(), comp.epoch, "TXB", tail = listOf(msg)))) }
    catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { txb.notSent(e.message ?: e::class.simpleName ?: "the submit failed") }
}

/** The session can run held lanes (the look a window paints follows it: [ShellServices.lanesInForce]). MUS-V1b ruling 5 (pass 2's
 *  finding 6): not once the stage lane is off for the session — its writer ([pumpLaneStage]) refuses every area then, and a set
 *  laid ahead would be laid again every few seconds for nothing; the window's own frames show instead. */
internal fun Shell.lanesInForce(st: LinkState): Boolean = lanes.off == null && !stageFailed && st.effects && st.draw2 && st.leaseHeld &&
    CfwModes.musicRegion(st.cacheSize, st.bind) != null && transport.mirror.modelsMotion && ledgerReadable(st)

internal fun Shell.laneSay(why: String) { if (laneSaid.add(why)) journal.note("lane", why) }

/** What the front asks of the lanes now: the window in front's set, or null and why (null where nothing is said). */
private fun Shell.laneWanted(inForce: Boolean): Pair<LaneSpec?, String?> {
    if (!inForce) return null to null
    val w = current ?: return null to "no window in front"
    val why = when {
        glassesSilent || sleep != null -> "Silent Mode"
        mode != Mode.WINDOW && mode != Mode.EXCLUSIVE -> "the window is not in front"
        switcher.open -> "the wheel is open"
        stack.modal -> "an overlay is open"
        transition != null -> "a transition is in hand"
        local.front != null -> "a list is bound in front"
        pagingInFront() -> "page staging in front"
        else -> null
    }
    if (why != null) return null to why
    // the window's area: its content, or in its exclusive mode the safe rect it paints whole (stage S: Music Mode's strip
    // sits in the status band's rows)
    val area = if (mode == Mode.EXCLUSIVE) layout.safe else layout.content
    val spec = try { w.lanes(area) } catch (e: wm.damage.core.geom.LintError) { laneSay("${w.id}'s lanes are refused: ${e.message}"); null }
        ?: return null to "${w.id} wants no lanes now"
    for (r in spec.rects) {
        if (!area.contains(r) || r != r.alignOut() || !comp.laneInOnePlane(r)) {
            laneSay("${w.id}'s lane $r is refused: it must lie on the damage grid, inside the window's area and inside one plane")
            return null to "a lane off the grid"
        }
    }
    // a notice box over the lanes' box: its paint goes there, and its PLAY's close pass would end its own timer (spec
    // §4.1) — the notice at its nearer depth and the lanes at theirs, each widened by the largest shift (32 px) either
    // way. The lanes' BOX (Music stage L2, MUS-spec §4): with more than one lane the chain owns their bounding box, and
    // a notice between them would lie under the owner
    val n = notifications.current
    if (notifications.active && n != null) {
        val box = notifications.surface.fullRect(n, layout, false)
        val wide = Rect(box.x - 32, box.y, box.w + 64, box.h)
        if (spec.box.let { Rect(it.x - 32, it.y, it.w + 64, it.h) }.overlaps(wide)) return null to "a notice box over a lane"
    }
    return spec to null
}

/** Before the frame: the slice for the lanes (Page staging's strips there dropped, his answer 6), the chain's step,
 *  and the cells the compositor holds or releases. */
internal fun Shell.lanesBefore(st: LinkState) {
    val inForce = lanesInForce(st)
    if (inForce != laneInForceWas) { laneInForceWas = inForce; current?.let { w -> post(Msg.Invalidate(w.id)) } }  // its look follows
    val region = CfwModes.musicRegion(st.cacheSize, st.bind)
    val (spec, why) = laneWanted(inForce)
    if (spec != null && region != null) stagePagesDropUnder(region, "the held lanes take the stage reserve's lower 16 KiB (his answer 6); " +
        "Reader stages them again when it is next in front")
    val d = spec?.let { comp.laneDisparity(it.rects[0]) } ?: 0
    lanes.pump(WindowLanes.Env(time.millis(), spec, why, d, if (inForce) region else null, if (inForce) effectsToken(st) else null,
        written = { (l, r) -> comp.laneWritten(l, r) }) { slot ->
        transport.mirror.motionTagIn(Arm.RIGHT, slot)
    })
    lanes.takeRelease()?.let {
        comp.laneRelease(it)
        // Music stage SF2 (`MM-S-V2-review.md` 1): in Exclusive mode the window paints now, in the pump that takes the
        // release and before its frame — the released cells are written from the place shown now, not from the strip's
        // last once-a-second paint (which went out for one flush at every chain end). The notice's furl paints here too
        if (mode == Mode.EXCLUSIVE) paintExclusiveDelta()
    }
    comp.laneHold = lanes.hold                    // empty whenever a list is in front: the gate ends the chain first
}

/** After the frame: the chain's PLAY or PLAY-AFTER alone, and the pump owed when the next stretch is due. */
internal suspend fun Shell.lanesAfter() {
    lanes.takeSend()?.let { msg ->
        try { lanes.sent(submitFlush(FlushRequest(emptyList(), comp.epoch, "LANE", tail = listOf(msg)))) }
        catch (e: Exception) { lanes.notSent(e.message ?: e::class.simpleName ?: "the submit failed") }
    }
    val at = lanes.wakeAt
    if (at != null && at != laneWakeAt) { laneWakeAt = at; pumpAfter(maxOf(0L, at - time.millis())) }
}
