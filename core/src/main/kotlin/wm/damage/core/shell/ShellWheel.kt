// The wheel's block, resident in Main's region.
// Extensions of `Shell`, cut from Shell.kt by tools/move_functions.py: the state they read and write, the nested
// types and the companion stay in Shell.kt.
package wm.damage.core.shell

import kotlinx.coroutines.launch
import kotlinx.serialization.json.add
import wm.damage.core.transport.LinkState
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.transport.Arm
import wm.damage.core.transport.floorMeasured
import wm.damage.core.transport.transferMeasured
import wm.damage.core.transport.bind
import wm.damage.core.transport.effects
import wm.damage.core.transport.TransportEvent
import wm.damage.core.util.Log
import wm.damage.core.shell.Shell.LoopCost
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg
import wm.damage.core.shell.Shell.SleepReason
import wm.damage.core.shell.Shell.SlowFrom
import wm.damage.core.shell.Shell.WheelKey
import wm.damage.core.shell.Shell.WheelMotion
import wm.damage.core.shell.Shell.WheelWant
import wm.damage.core.shell.Shell.Companion.DIVERGE_EPISODES_MAX
import wm.damage.core.shell.Shell.Companion.DIVERGE_QUIET_CHECKS
import wm.damage.core.shell.Shell.Companion.FLOOR_ALERT_MINUTES
import wm.damage.core.shell.Shell.Companion.FLOOR_ALERT_MS
import wm.damage.core.shell.Shell.Companion.LEVEL
import wm.damage.core.shell.Shell.Companion.MIRROR_WHOLE_EVERY_NS
import wm.damage.core.shell.Shell.Companion.REGIME_DWELL_FLUSHES
import wm.damage.core.shell.Shell.Companion.SLOW_LINK_MS_PER_KB
import wm.damage.core.shell.Shell.Companion.SLOW_PARAMS_MS

// ------------------------------------------------------ C3 DW-1a: the wheel's block resident in Main's region
/**
 * Why the wheel is not offered now (null: it is) — the amendment's §3.3, read once a poll: stage 5 (EFFECTS in force), a
 * 256 KiB session with Main's own region, Main's lane's conditions (BIND, the link, awake, DRAW2 and the lease, the count
 * readable); the block placed (Main's staging never over it: [wheelPoll]); n ≥ 3 and the programs' shape; every part the
 * lane last built sent and adopted as the block, its item table this open's order and its programs this open's geometry
 * and timing ([WheelKey]); every record counted. Not a cell's picture (CK A4).
 */
private fun Shell.wheelNotOffered(st: LinkState): String? {
    if (!st.effects) return "below stage 5 (EFFECTS is not in force)"
    WheelResident.sessionRefusal(st.cacheSize, mainList.listBindRegion(st).last + 1)?.let { return it }
    mainList.listBindBlocked(st, front = false)?.let { return it }
    val b = wheel.block ?: return "the block is not placed${wheel.notPlacedSaid?.let { " (${it.removePrefix("not placed — ")})" } ?: " yet"}"
    wm.damage.core.motion.Wheel.refusal(b.geo, switcher.entryCount)?.let { return it }
    val k = wheel.wantFor as? WheelKey
    if (k == null || b !== wheel.want || wheel.sent.size != b.cells.size + 3) return "a write of the block is owed"
    val order = switcher.entriesInOrder.map { e -> wheel.regs.indexOfFirst { it === e.window } }
    if (k.order != order) return "the item table is not this open's order"
    if (k.g != wheelGeo(st).toString() || k.motion != wheelMotion()) return "the programs are not this open's geometry and timing"
    if (wheel.record?.state != StagedRecord.State.PROVEN || wheel.patches.isNotEmpty()) return "a write of the block is not counted yet"
    return null
}

/** Each poll, after the block's: the offer ([wheelNotOffered]) while the switcher is open, none while it is closed; and the
 *  open's `wheel` note, said once at its close (bound after how long, or why not; its notches by who drew them). */
private fun Shell.wheelOfferPoll(st: LinkState) {
    val now = time.millis()
    if (switcher.open && wheelOpenAtMs == 0L) { wheelOpenAtMs = now; wheelBoundAtMs = -1L; wheelOpenWhy = null; wheelLocalNotches = 0; wheelPhoneNotches = 0 }
    val why = if (switcher.open) wheelNotOffered(st) else null
    val offer = if (switcher.open && why == null) wheelBind.listFor(wheel.block!!) else null
    if (switcher.open && wheelBoundAtMs < 0L && wheelOpenWhy == null) wheelOpenWhy = why
    if (offer != null && wheelBoundAtMs < 0L) wheelBoundAtMs = now
    wheelBind.offered = offer
    if (!switcher.open && wheelOpenAtMs != 0L) {
        journal.note("wheel", "closed — " + (if (wheelBoundAtMs < 0L) "never bound (${wheelOpenWhy ?: "the offer did not hold"})"
            else if (wheelOpenWhy == null) "bound at the open (${wheelBoundAtMs - wheelOpenAtMs} ms after the chord)"
            else "bound ${wheelBoundAtMs - wheelOpenAtMs} ms after the chord, mid-open (at the open: $wheelOpenWhy)") +
            "; $wheelLocalNotches notch(es) drawn by the glasses, $wheelPhoneNotches by the phone; open ${now - wheelOpenAtMs} ms")
        wheelOpenAtMs = 0L
    }
}

/** THE BLOCK'S BASE (decisions CK A10: K1-2 stage 3's window list is laid out from here down): the lowest byte of Main's
 *  region the wheel's block holds this session, else the place reserved for it (C3 DW-1b-2, decisions DF finding 2:
 *  [WheelResident.reserved]), else the region's end. */
internal fun Shell.wheelBase(st: LinkState): Int = wheel.baseIn(mainList.listBindRegion(st).last + 1)

/** C3 DW-1b-2 (decisions DF finding 2, amending CK A3's order of lanes): a window's list in front whose lane has its
 *  staging still to lay out, write or count — the wheel's block's placement and its in-place writes wait behind it
 *  (LO-1F, decisions GJ 1), its place reserved above it. Not
 *  under an open switcher (the window list's lane writes nothing then, decisions DA (c) 4, and the wheel's lane writes
 *  what the offer needs, CK A5), nor for a list refused for space, a list covered or adjusting, or no list in front. */
private fun Shell.windowListFirst(): Boolean {
    if (switcher.open || !windowList.inFront()) return false
    val b = windowList.listBind
    val ms = b.staging
    if (ms == null) return windowList.listBindRefusedFor == null
    return !(b.counted && windowList.stagedFront() != null)
}

/** The disparity the wheel would open with next — [switcherMargin]'s; behind the shell's clock Main's, which its wake
 *  brings; on an exclusive screen (where the chord never arms) its window's, which the double tap returns to (V1-DW1a F3). */
private fun Shell.wheelOpenD(st: LinkState): Int = if (!st.effects) 0 else if (settings.depth != 0) settings.depth
    else (if (mode == Mode.WINDOW || mode == Mode.EXCLUSIVE) current?.let { appDepth(it) } else null) ?: settings.depth

/** What one cell would be painted for now (no paint). */
private fun Shell.wheelCellKey(w: DamageWindow?): WheelResident.CellKey {
    val e = switcher.entryFor(w)
    val names = wm.damage.core.gfx.IconNames.forKind(e.icon)
    return WheelResident.CellKey(w, e.name, e.icon, e.dirty, wm.damage.core.gfx.IconPaint.answer(iconSource, names, 56),
        wm.damage.core.gfx.IconPaint.answer(iconSource, names, 20))
}

internal fun Shell.wheelWant(st: LinkState): WheelWant {
    val regs = listOf<DamageWindow?>(null) + windows
    val lay = wheelLayout()
    // `openSwitcher`'s order: Main, the current window in a window, the rest by recency
    val order = switcher.order(if (mode == Mode.WINDOW) current else null, recency).map { w -> regs.indexOfFirst { it === w } }.toIntArray()
    return WheelWant(regs, lay, wm.damage.core.motion.Wheel.geo(switcher, lay, wheelOpenD(st)), regs.map { wheelCellKey(it) }, order,
        wheelMotion(), mainList.listBindRegion(st).last + 1)
}

/** The layout, geometry and motion the wheel would open with now (its programs' key, [WheelKey]). */
private fun Shell.wheelLayout(): Layout = if (mode == Mode.SILENT) effectiveLayout() else layout

private fun Shell.wheelGeo(st: LinkState) = wm.damage.core.motion.Wheel.geo(switcher, wheelLayout(), wheelOpenD(st))

private fun Shell.wheelMotion() = WheelMotion(ListStaging.ScrollMotion(settings.scrollLength, settings.frames), settings.switcher == "none")

/** Each pump, after Main's poll: the block's records against the registry, the count, and Main's staging against the
 *  block's bytes (Main wins, decisions BD); then the offer (DW-1b-1). */
internal fun Shell.wheelPoll(st: LinkState) {
    wheelPollBlock()
    wheelOfferPoll(st)
}

private fun Shell.wheelPollBlock() {
    val rec = wheel.record ?: return
    val b = wheel.block ?: return
    if (stage.records[rec.key] !== rec) { wheelDrop("its write left the stage registry (the stage notes say why)", keepCells = false); return }
    for (p in wheel.patches.toList()) {
        val r = p.second
        if (stage.records[r.key] !== r) {
            // what that record's bytes on the glasses hold is not known: it is written again in place
            wheel.patches.remove(p); wheel.sent.remove(p.first)
            journal.note("wheel", "the ${p.first}'s write in place left the stage registry before it was counted (the stage notes say why) — written again")
        } else if (r.state == StagedRecord.State.PROVEN) { wheel.patches.remove(p); stage.remove(r); stageRecount() }
    }
    if (rec.state == StagedRecord.State.PROVEN && !wheel.countedSaid) {
        wheel.countedSaid = true
        journal.note("wheel", "counted — the block's ${rec.encoded.size} B at ${b.base}..${b.end} proven on the glasses (field 17)")
    }
    val ms = mainList.listBind.staging
    if (ms != null && ms.end > b.base)
        wheelDrop("Main's staging ends at ${ms.end}, past the block's base ${b.base} (Main wins)", keepCells = true)
}

/** The block leaves the registry and the books ([WheelResident.drop]); a piece of its write still to go is abandoned by
 *  the stage lane (its record is no longer owned). */
private fun Shell.wheelDrop(why: String, keepCells: Boolean) {
    for (r in wheel.drop(keepCells)) if (stage.records[r.key] === r) stage.remove(r)
    stageRecount()
    journal.note("wheel", "dropped — $why; placed again in idle")
    post(Msg.Pump)
}

/** Not placed for [why] (said once per change of it); [refusedFor]: the want's key it is not tried again for. */
private fun Shell.wheelNotPlaced(why: String, refusedFor: Any?) {
    wheel.refusedFor = refusedFor
    val note = "not placed — $why; the switcher's wheel stays as today"
    if (note != wheel.notPlacedSaid) { wheel.notPlacedSaid = note; journal.note("wheel", note) }
}

/** The idle chain's step for the wheel's block (after Main's lane and the notice's, before Page staging — CK A3): one
 *  cell painted, the block placed with its write begun, or one record rewritten in place. Its placement and its in-place
 *  writes wait for a window's list in front still to be staged or counted ([windowListFirst]; LO-1F, decisions GJ 1: the
 *  first notch after an open meets no wheel write). True when it did something. */
internal suspend fun Shell.pumpWheel(st: LinkState): Boolean {
    // DW-1b-1: nothing of the block goes while the wheel is bound (the open's entries are a snapshot, the amendment's §3.4);
    // open and not bound, only what the offer needs (CK A5, below); below stage 5 no version-2 record is written, and a
    // block already counted stays (§5)
    if (!st.effects || wheelBind.offered != null || transition != null) return false
    if (mainList.listBindBlocked(st, front = false) != null) return false
    if (mainList.listBindRegion(st).last + 1 >= st.cacheSize) return false     // no region of Main's own (160 KiB; an atlas over it)
    if (cacheWritesHeld()) return false
    if (atlasInFlight != null || atlasQueue.isNotEmpty() || atlasLapsedOwed || atlasCheckInFlight) return false
    if (stageInFlight != null || stageCursor != null || ledgerReadInFlight) return false
    if (st.inFlight != 0 || comp.hasPending || comp.needsKeyframe) return false
    if (ledgerBaseOwed(st)) return tryLedgerRead(st)
    if (atlasResendMissing > 0L) return false
    // CK A3, Main's staging first where Main stages — the atlas, then its records, counted (P9): Main's lane runs before
    // this one, shares every gate above and does something in every pump while it owes a write (a row painted, the
    // staging laid out, a base record written); and while a base record of Main's is written and not yet counted this
    // lane holds (V1-DW1a F1: in the pace after a pending reading the block's pieces went first, and the next reading
    // waited for all of them). A record Main cannot write (a window in front) holds nothing.
    if (mainList.listBind.records.any { it.state == StagedRecord.State.SENT || it.state == StagedRecord.State.ACKED }) return false
    val w0 = wheelWant(st)
    if (w0.face != wheel.face || w0.regs != wheel.regs) {
        if (wheel.block != null) { wheelDrop(if (w0.face != wheel.face) "the cells' face changed (${wheel.face} → ${w0.face})" else "the registered windows changed", keepCells = false); return true }
        wheel.painted.clear(); wheel.paintedAgain = null; wheel.face = w0.face; wheel.regs = w0.regs
    }
    // DW-1b-1 (CK A4, A5): with the switcher open and the wheel not bound the lane writes what the offer needs — the block
    // when none is placed, the item table for this open's order, the programs for its geometry — and a placed block keeps
    // the cells it was last built with (a cell merely older than the truth is written after the close)
    val built = (wheel.wantFor as? WheelKey)?.takeIf { switcher.open && wheel.block != null && wheel.want != null && it.cells.size == w0.keys.size }
    val w = if (built != null) w0.withKeys(built.cells) else w0
    if (wheel.refusedFor == w.key) return false
    // one cell painted a pump (AF.8's pace), through the shell's cached-text relay, the atlas first when it drew
    // characters the atlas does not hold (§73's rule, as Main's staging)
    if (built == null) w.keys.indices.firstOrNull { wheel.painted[it]?.first != w.keys[it] }?.let { i -> return wheelPaint(i, w) }
    val cells = if (built != null) wheel.want!!.cells else w.keys.indices.map { wheel.painted.getValue(it).second }
    val fx = effectsToken(st) ?: return false
    val b = wheel.block ?: return wheelPlace(st, w, cells, fx)
    // LO-1F (decisions GJ 1): its in-place writes (the item table, the programs, a cell) wait for a window's list in front
    // still to be staged or counted, as its first placement does ([wheelPlace], after the place is reserved)
    if (windowListFirst()) return false
    // current: nothing changed since the last pump that found every record as sent (a lost write takes its record out
    // of [WheelResident.sent], so the comparison runs again)
    if (wheel.wantFor == w.key && b === wheel.want && wheel.sent.size == b.cells.size + 3) return false
    // kept current in place (§3.4): the block for the keys now on the placed block's offsets, record by record
    val want = if (wheel.wantFor == w.key) wheel.want else try { b.rebuilt(w.g, cells, w.order, fx, w.motion.scroll, w.motion.none) }
        catch (e: wm.damage.core.geom.LintError) { wheelDrop("it cannot be kept current: ${e.message}", keepCells = true); return true }
    wheel.wantFor = w.key; wheel.want = want
    if (want == null) {
        val why = cells.indices.firstOrNull { (cells[it].encoded.size + 3) / 4 * 4 > b.cellSlots[it] }
            ?.let { "the cell of '${w.keys[it].name}' (${cells[it].encoded.size} B) passes its slot of ${b.cellSlots[it]} B" }
            ?: "the programs at ${w.g.panel} d ${w.g.d} pass their slot of ${b.progSlot} B"
        wheelDrop("re-placed: $why", keepCells = true)
        return true
    }
    // every part sent: the block is what was built (with the switcher open the poll may offer it now: asked back)
    val part = want.parts().firstOrNull { !it.same(wheel.sent[it.name]) } ?: run { wheel.block = want; if (switcher.open) post(Msg.Pump); return false }
    val rec = StagedRecord(WheelStageKey(wheel, wheel.serial++, part.name), Gray8(1, 1), concat(part.writes)).also { it.off = part.writes.first().first }
    stage.records[rec.key] = rec
    wheel.patches += part.name to rec
    wheel.sent[part.name] = part
    wheel.kept++; wheel.keptBytes += part.bytes
    stageSubmit(rec, st, part.writes)
    stageRecount()
    val what = when {
        part.name == wm.damage.core.motion.Wheel.Block.ITEMS -> "the item table (${want.n} of ${cells.size} entries: ${w.order.joinToString(" ") { w.keys[it].name }})"
        part.name == wm.damage.core.motion.Wheel.Block.PROGRAMS -> "the programs (P ${want.period} T ${want.t}${if (want.none) ", Switcher None" else ""} at ${w.g.panel} d ${w.g.d})"
        part.name.startsWith("cell ") -> "the ${part.name} (${w.keys[part.name.removePrefix("cell ").toInt()]})"
        else -> "the ${part.name}"
    }
    journal.note("wheel", "kept — $what rewritten in place: ${part.bytes} B at ${part.writes.first().first}; ${wheel.kept} in-place write(s), ${wheel.keptBytes} B this process")
    return true
}

/** Cell [i] painted for [w]'s key (the switcher's own painters at the rest band, `Wheel.cell`). */
private fun Shell.wheelPaint(i: Int, w: WheelWant): Boolean {
    val ct = cachedText
    val v0 = ct?.wantVersion to ct?.seenVersion
    val cell = try { wm.damage.core.motion.Wheel.cell(switcher, w.lay, w.g, switcher.entryFor(w.regs[i]), listBindRelay()) }
        catch (e: wm.damage.core.geom.LintError) { wheelNotPlaced("the cell of '${w.keys[i].name}' cannot be painted: ${e.message}", w.key); return false }
    if (ct != null && (ct.wantVersion to ct.seenVersion) != v0 && wheel.paintedAgain != w.keys[i]) {
        wheel.paintedAgain = w.keys[i]          // the atlas goes first (its lane on the next pump), then this cell once more
        post(Msg.Pump)
        return true
    }
    wheel.painted[i] = w.keys[i] to cell
    post(Msg.Pump)
    return true
}

/** The block laid out as the first tenant from the region's end and its write begun — unless past the cap or met by
 *  Main's staging (said, and tried again when the want or Main's staging changes). */
private suspend fun Shell.wheelPlace(st: LinkState, w: WheelWant, cells: List<wm.damage.core.motion.Wheel.Cell>, fx: wm.damage.core.motion.Motion.Effects): Boolean {
    val size = wheel.sized?.takeIf { it.first == w.key }?.second ?: try {
        wm.damage.core.motion.Wheel.block(0, w.g, cells, fx, w.motion.scroll, w.motion.none, w.order).size.also { wheel.sized = w.key to it }
    } catch (e: wm.damage.core.geom.LintError) { wheelNotPlaced("${e.message}", w.key); return false }
    val ms = mainList.listBind.staging
    WheelResident.refusal(w.regionEnd, size, ms?.end)?.let { why ->
        // past the cap: not tried again until the want changes; met by Main: tried again as Main's staging changes
        wheel.reserved = null
        wheelNotPlaced(why, if (size > WheelResident.CAP) w.key else null)
        return false
    }
    // C3 DW-1b-2 (decisions DF finding 2): the block's place reserved by its size; a window's list in front still to be
    // staged goes first, laid out under that place ([wheelBase]), and the block's write follows its count. C3 DW-2
    // (decisions DM 3): so does a document's first strip, which lies in the stage reserve above Main's region
    wheel.reserved = size
    if (windowListFirst() || pageStagingFirst(st)) return false
    val base = WheelResident.baseFor(w.regionEnd, size)
    // K1-2 stage 3 (decisions BD O5, CV): a window's list staged where the block goes yields — its staging drops (its
    // entries are CLEARed in the flush that follows, before any write of the block's: the idle step never runs in a
    // pump that flushes) and it is staged again below the block; the block is placed in a later pump
    fun over(ms: ListStaging?) = ms != null && ms.end > base && ms.start < w.regionEnd
    fun yields(l: ListStaging) = "the wheel's block goes at $base..${w.regionEnd}, over its records at ${l.start}..${l.end}: the list yields, and is staged again below the block"
    windowList.parked.filter { over(it.bind.staging) }.forEach { windowList.parkedDrop(it, yields(it.bind.staging!!)) }     // C4 K4c
    windowList.listBind.staging?.takeIf { over(it) }?.let { l -> windowList.listBindDrop(yields(l)); return true }
    val b = wm.damage.core.motion.Wheel.block(base, w.g, cells, fx, w.motion.scroll, w.motion.none, w.order)
    val parts = b.parts()
    val writes = parts.flatMap { it.writes }
    val rec = StagedRecord(WheelStageKey(wheel, wheel.serial++, "block"), Gray8(1, 1), concat(writes)).also { it.off = base }
    wheel.block = b; wheel.record = rec; wheel.wantFor = w.key; wheel.want = b
    for (p in parts) wheel.sent[p.name] = p
    wheel.notPlacedSaid = null; wheel.refusedFor = null
    wheel.placements++; wheel.placedBytes += rec.encoded.size
    stage.records[rec.key] = rec
    stageSubmit(rec, st, writes)
    stageRecount()
    val from = ms?.end ?: (mainList.listBindRegion(st).first)
    journal.note("wheel", "placed — ${b.describe()}; at $base..${b.end} of Main's region (its end ${w.regionEnd}): a cell per registered window, " +
        "the item table ${w.order.joinToString(" ") { w.keys[it].name }}; ${if (ms != null) "Main's staging ends at ${ms.end}" else "no staging of Main's"}, " +
        "${base - from} B free below the block; ${rec.encoded.size} B written in ${stageCursor?.takeIf { it.rec === rec }?.pieces?.size ?: 1} piece(s); " +
        "${wheel.placements} placement(s), ${wheel.placedBytes} B this process")
    return true
}

private fun Shell.concat(writes: List<Pair<Int, ByteArray>>): ByteArray {
    val out = ByteArray(writes.sumOf { it.second.size })
    var o = 0
    for ((_, b) in writes) { b.copyInto(out, o); o += b.size }
    return out
}

internal fun Shell.restProbe(value: String) {
    val s = sleep                                           // one read
    when (value) {
        "on" -> when {
            s == SleepReason.REST -> journal.note("rest", "rest=on — already resting")
            s == SleepReason.SILENT -> journal.note("rest", "rest=on not taken — asleep for the firmware's Silent Mode")
            !linkUpAndSteady() -> journal.note("rest", "rest=on not taken — the link is down or the session is rebuilding")
            // R2 (RH-7): a rest says "the lease is released" and its `power` note charges the hour to `rest`;
            // through the seam's client the release is a log line and the owner keeps the lease lit
            !transport.leaseOnDemand -> journal.note("rest",
                "rest=on not taken — this host's transport cannot release the lease (the seam): rest from the host that owns the radio")
            else -> enterSleep(SleepReason.REST, "probe rest=on")
        }
        "off" -> when (s) {
            SleepReason.REST -> wakeFromRest("probe rest=off", probe = true)
            SleepReason.SILENT -> journal.note("rest", "rest=off — not resting: asleep for the firmware's Silent Mode, its push off is the wake")
            null -> journal.note("rest", "rest=off — not resting")
        }
        else -> journal.note("rest", "rest=$value — expected on | off")
    }
}

/** The one way out of the sleep (§37.0): the transport ends the session (keeping its radio link where it can,
 *  stage BW, unless [endLink]) and reports it, the keeper stops this shell (state saved) and starts it
 *  again, and the new start adopts the glasses' state — asleep or
 *  painting — from the session's READ. A transport that cannot (nothing
 *  started, or a seam whose far end did not take it) leaves a loud status
 *  and the next tick asks again; the manual recovery is the host's
 *  (Target → SIM → glasses). */
internal fun Shell.requestRebuild(why: String, endLink: Boolean = false) {
    restartRequested = true
    chromeDirty = true
    // P5 item 3, RH-5's second site: the coroutine ran with no guard of the session it was asked in — run after
    // that session ended and the next had started, it ended the new one. Keyed on `tickGen`, which moves only at
    // a start's first lines; captured here, on the loop or on the start path after that bump.
    val gen = tickGen
    scope.launch {
        if (gen != tickGen || !running) {
            journal.note("keeper", "a session rebuild asked in a session that has ended is not run ($why)")
            Log.w("shell", "session rebuild of an ended session not run: $why")
            return@launch
        }
        val ok = try { transport.restartSession(why, endLink) } catch (e: Exception) { Log.e("shell", "session restart", e); false }
        if (!ok) post(Msg.Run {
            restartRequested = false
            // The kind follows the sleep's reason (the P4 review's finding 11): a rest writes no
            // `silent` note. Awake — a lapse on a Damage build, an adopted session with no lease —
            // no paced check runs, so the words do not promise a second ask; and an awake shell
            // writes no `silent` note either (the P4 verify pass, the same class: `REMINDER.md`
            // reads the firmware's Silent Mode from that kind) — it is a `keeper` note, the kind
            // of the adopted-session note beside it and one `tools/journal_report.py` lists.
            val s = sleep                                   // one read for the kind and both texts
            val again = if (s != null) "still asleep; asking again on the next check"
                else "not asleep, so no check asks again: the session goes on as it is"
            val kind = when (s) { SleepReason.REST -> "rest"; SleepReason.SILENT -> "silent"; null -> "keeper" }
            journal.note(kind, "session rebuild refused by the transport ($why) — $again")
            // asked again every pacing tick, and the pacing IS the episodes' quiet period: said
            // once per sleep (the journal takes each refusal), or a dismissed box came back every minute
            if (!rebuildRefusalShown) {
                rebuildRefusalShown = true
                raiseFault("rebuild", "the transport refused a session rebuild ($why)" +
                    (if (s != null) " — asking again on every check" else ""), source = "transport")
            }
        })
    }
}

/** [st] is the caller's ONE read of the link state (`HANDOFF.md` §73): the note that follows a
 *  decision prints the numbers the decision used. */
private fun Shell.linkSlow(st: LinkState = transport.state.value): Boolean {
    // §47 (2026-09-12): the connection parameters decide AT ONCE, no dwell —
    // 105 ms / latency 4 is ~525 ms before a packet can even leave, and the
    // EMA took ten flushes to say so on glass
    if (paramsSlow(st)) return true
    val ema = st.transferMsPerKbEma
    val want = if (linkSlowState) ema > SLOW_LINK_MS_PER_KB * 0.7 else ema > SLOW_LINK_MS_PER_KB * 1.3
    if (want != linkSlowState && flushesSubmitted - linkSlowFlipAt >= REGIME_DWELL_FLUSHES) {
        linkSlowState = want
        linkSlowFlipAt = flushesSubmitted
    }
    return linkSlowState
}

/** The worst wait the parameters allow before the peripheral must listen:
 *  interval × (latency + 1). 15 ms / 1 = 30, 48.75 / 0 = 49, 105 / 4 = 525. */
private fun Shell.paramsSlow(st: LinkState): Boolean =
    st.linkIntervalMs > 0 && st.linkIntervalMs * (st.linkLatency + 1) >= SLOW_PARAMS_MS

internal fun Shell.spinFrames(slow: Boolean = linkSlow()): Int = if (slow) 2 else 4

/** §73: a session start measures its own link. The transport's estimator starts over there;
 *  the regime decided on the last session's readings goes with them, and the dwell counts
 *  from here (the flush counter itself is the process's — harnesses read it). An ADOPTED
 *  start (a pause and resume, a takeover) is the exception: the transport did not start,
 *  its readings stand, and the regime starts from them — reset to "fast" behind the dwell,
 *  a link measured slow read fast for ten flushes beside its own numbers. */
internal fun Shell.linkRegimeSessionStart(adopted: Boolean) {
    val st = transport.state.value
    linkSlowState = adopted && st.transferMeasured && st.transferMsPerKbEma > SLOW_LINK_MS_PER_KB
    linkSlowFlipAt = flushesSubmitted
    lastLinkSlow = null
    lastLinkParams = ""
    slowFloorMinutes = 0
    linkMeasuredSaid = false
}

/** Journal the link regime when it flips and the connection parameters
 *  when the platform reports them — so the phone's journal carries the
 *  answer to "was the priority request granted" (no adb needed). Since
 *  §47 also the status cell and one notice per episode: slow parameters
 *  are a state the wearer should see, not a journal line to find later. */
internal fun Shell.noteLinkRegime() {
    val st = transport.state.value
    val slow = linkSlow(st)
    if (slow != lastLinkSlow) {
        lastLinkSlow = slow
        // §73: a term that is still its default says so — "fast" on a link nothing has timed
        // yet is not a measurement, and a journal that cannot tell the two apart misled a read
        fun n(samples: Int, measured: Boolean) = if (samples < 0) "" else if (measured) " (n=$samples)" else " (unmeasured, n=$samples)"
        journal.note("link", "transfer %.0f ms/KB%s, floor %.0f ms%s — %s regime (wheel spins in %d frames)%s"
            .format(st.transferMsPerKbEma, n(st.transferSamples, st.transferMeasured), st.floorMsEma, n(st.floorSamples, st.floorMeasured),
                if (slow) "SLOW" else "fast", spinFrames(slow),
                if (st.linkParams.isEmpty()) "" else " · ${st.linkParams}"))
    }
    // §73: a session whose link is fast flips nothing, so its only regime line was the first
    // one, "unmeasured" — said once when the transfer term first stands on real readings
    if (!linkMeasuredSaid && st.transferSamples >= wm.damage.core.transport.LinkEstimator.MIN_SAMPLES) {
        linkMeasuredSaid = true
        journal.note("link", "measured — transfer %.0f ms/KB (n=%d), floor %.0f ms (n=%d): %s"
            .format(st.transferMsPerKbEma, st.transferSamples, st.floorMsEma, st.floorSamples, if (slow) "SLOW" else "fast"))
    }
    if (st.linkParams != lastLinkParams) {
        lastLinkParams = st.linkParams
        if (st.linkParams.isNotEmpty()) journal.note("link", "connection parameters: ${st.linkParams}")
    }
    val ps = paramsSlow(st)
    if (ps && !linkParamsSlowShown) {
        linkParamsSlowShown = true
        services.notifyInternal("link", "the glasses slowed the link to %.0f ms / latency %d — asking for the %s parameters again"
            .format(st.linkIntervalMs, st.linkLatency, settings.linkPriority))
    } else if (!ps && linkParamsSlowShown) {
        linkParamsSlowShown = false
        services.notifyInternal("link", "link parameters back to %.0f ms / latency %d".format(st.linkIntervalMs, st.linkLatency))
    }
}

/** §47: the ack floor watched on the minute — two ticks above
 *  [FLOOR_ALERT_MS] raise one notice, the fall below it another. The floor
 *  is the median of the last (up to nine) isolated small flushes, so it moves
 *  only with those: an idle link keeps its reading, and the notice clears
 *  once the median reads under the line — about five of nine. A pacing decision on a
 *  measurement, never a timeout: nothing is cancelled. */
internal fun Shell.watchFloor() {
    val st = transport.state.value
    if (!st.started) { slowFloorMinutes = 0; return }
    // §73: the floor starts over with each session and reads its 60 ms default until three
    // small flushes have been timed — a default is neither "slow" nor "back"
    if (!st.floorMeasured) return
    if (st.floorMsEma > FLOOR_ALERT_MS) {
        slowFloorMinutes++
        if (slowFloorMinutes >= FLOOR_ALERT_MINUTES && !floorAlerted) {
            floorAlerted = true
            journal.note("link", "floor %.0f ms for %d min (parameters %s)".format(st.floorMsEma, slowFloorMinutes, st.linkParams.ifEmpty { "unreported" }))
            services.notifyInternal("link", "every flush is waiting ~%.0f ms on the radio (%d min) — parameters %s"
                .format(st.floorMsEma, slowFloorMinutes, st.linkParams.ifEmpty { "unreported" }))
        }
    } else {
        slowFloorMinutes = 0
        if (floorAlerted) {
            floorAlerted = false
            journal.note("link", "floor back to %.0f ms".format(st.floorMsEma))
            services.notifyInternal("link", "radio floor back to %.0f ms".format(st.floorMsEma))
        }
    }
}

/** E4 (2026-11-12 21:27:52: one ring event held the loop 1,140 ms, and ten handlers of 382-1,241 ms in a day; the
 *  journal named no window): one `slow` note for a message that held the loop [SLOW_HANDLER_NS] or more — what it
 *  was (a transport event's kind, a `Run`'s tag), the window and mode before → after, the thread's CPU time
 *  against the wall (CPU close to wall = computation; far under = waiting), the collector's time during it, and
 *  the faces rendered. Journal only; no fix rides on it. LOOP-ONLY. */
internal fun Shell.noteSlow(m: Msg, ns: Long, from: SlowFrom) {
    val ms = ns / 1_000_000
    val sameThread = Thread.currentThread() === from.thread
    val cpuNow = from.clock?.threadCpuNs() ?: -1L
    val cpuMs = if (from.cpuNs >= 0 && cpuNow >= 0 && sameThread) (cpuNow - from.cpuNs) / 1_000_000 else -1L
    val gcNow = from.clock?.gcMs() ?: -1L
    val gcMs = if (from.gcMs >= 0 && gcNow >= 0) gcNow - from.gcMs else -1L
    if ((from.cpuNs < 0 || gcNow < 0) && !slowClockSaid) {
        slowClockSaid = true
        journal.note("slow", "this host's clocks do not answer (" + (if (from.clock == null) "none set" else
            listOfNotNull("thread CPU".takeIf { from.cpuNs < 0 }, "collector".takeIf { gcNow < 0 }).joinToString(" and ")) +
            "): the figure reads -1 in every slow note of this process")
    }
    val what = when (m) {
        is Msg.Trans -> "transport ${m.ev.javaClass.simpleName}"
        is Msg.Run -> "Run " + m.tag.ifEmpty { "(untagged)" }
        else -> m.javaClass.simpleName
    }
    val faces = wm.damage.core.text.TextProfile.faceRenders.get() - from.faces
    val facesMs = (wm.damage.core.text.TextProfile.faceRenderNs.get() - from.facesNs) / 1_000_000
    journal.note("slow", "handler $ms ms: $what · window ${from.win ?: "-"} → ${current?.id ?: "-"} · mode ${from.mode} → $mode · " +
        "thread CPU $cpuMs ms of $ms wall" + (if (!sameThread) " (the handler moved threads: no CPU figure)" else "") +
        " · collector $gcMs ms · faces rendered $faces in $facesMs ms")
}

internal fun Shell.checkMirrorAgreement() {
    val t0 = time.nanos()
    mirrorCompared = false
    try { checkMirrorAgreementInner() } finally {
        val ns = time.nanos() - t0
        mirrorNsThisMsg += ns
        if (mirrorCompared) mirrorCost.add(ns)
    }
}

/** P6 item 1 (LC-7): one `loop` note when anything ran since the last one. A local journal line, no page
 *  traffic. The `done` line is not moved behind the scan: the report's WAIT column is `done.t − submit.t`. */
internal fun Shell.noteLoopCost() {
    if (loopCost.isEmpty() && pumpCost.n == 0) return
    val now = time.millis()
    val parts = loopCost.entries.sortedByDescending { it.value.totalNs }.joinToString("; ") { (k, c) ->
        (if (TransportEvent::class.java.isAssignableFrom(k)) "Trans." else "") + k.simpleName + " " + c
    }
    journal.note("loop", "over ${(now - loopCostSince) / 1000} s: $parts; pump $pumpCost; mirror $mirrorCost " +
        "rows=$mirrorRowsCompared (ms; handler time per message class, the mirror scan inside its FlushDone; rows " +
        "compared, both lenses)")
    loopCost.clear(); pumpCost = LoopCost(); mirrorCost = LoopCost(); loopCostSince = now; mirrorRowsCompared = 0
}

private fun Shell.checkMirrorAgreementInner() {
    val m = transport.mirror
    if (!m.exact) return
    // §37.0: with the lease released on purpose the mirror shows the
    // stock pattern — nothing of ours is on the glass to agree with, and
    // the report it raised at 22:04:02 was a false alarm that stuck
    if (glassesSilent) return
    if (inflightFlushes.isNotEmpty() || comp.hasPending || comp.needsKeyframe) return
    mirrorCompared = true                  // P6 item 1: a scan the `loop` note counts
    val stride = m.stride
    var report: String? = null
    // P6 item 5 (LC-2): since the last agreeing check only the rows the model's panel was written in and the rows
    // our completed flushes touched can differ; those are compared, read in place under the model's monitor. Every
    // row: the session's first check, after a failed or rolled-back flush, while a disagreement stands, and once
    // a minute. Each arm's span is taken at every compare, so the next starts from here.
    val now = time.nanos()
    val whole = mirrorWhole || lastDivergence != null || now - mirrorWholeAtNs >= MIRROR_WHOLE_EVERY_NS
    for (arm in Arm.entries) {
        val belief = comp.expectedLens(arm == Arm.LEFT)
        val model = m.takeChangedRows(arm)
        val lo = if (whole) 0 else maxOf(0, minOf(if (model.isEmpty()) Int.MAX_VALUE else model.first, mirrorSpanLo))
        val hi = if (whole) comp.height - 1 else minOf(comp.height - 1, maxOf(if (model.isEmpty()) -1 else model.last, mirrorSpanHi))
        if (lo > hi) continue
        mirrorRowsCompared += hi - lo + 1
        val said = m.readPanel(arm) { panel ->
            // build C1 (spec §6.5): a motion instance's areas, from its PLAY to the later of RIGHT's notify and its
            // nominal end, are the lens's own to draw — not compared (none: every pixel, as before)
            // ...nor the cells the compositor holds behind an adopted motion's end (G1 item 5: a rolled-back sub's
            // pixels sit in belief there, unknown and unsent, until the release repaints them from the truth)
            val skip = m.unknownAreas(arm) + comp.heldRects(arm == Arm.LEFT)
            val first = firstDisagreement(belief, panel, stride, lo, hi, skip) ?: return@readPanel null
            if (report != null) return@readPanel ""
            val diffs = countDisagreements(belief, panel, stride, lo, hi, skip)
            "$arm: $diffs px differ, first at (${first.first},${first.second}) belief " +
                "${belief[first.first, first.second]} (level ${LEVEL[belief[first.first, first.second]]}) mirror level ${nibble(panel, stride, first.first, first.second)}"
        }
        if (said != null && report == null) report = said
    }
    if (report == null) {
        mirrorSpanLo = Int.MAX_VALUE; mirrorSpanHi = -1; mirrorWhole = false
        if (whole) mirrorWholeAtNs = now
        if (lastDivergence != null) {
            journal.note("divergence", "agreement restored")
        }
        lastDivergence = null
        if (++agreeingChecks >= DIVERGE_QUIET_CHECKS) divergenceRun = 0
        return
    }
    agreeingChecks = 0
    val newEpisode = lastDivergence == null
    lastDivergence = report
    if (!newEpisode) return          // still the same episode: one report, one keyframe
    divergencesReported++
    divergenceRun++
    journal.note("divergence", "episode $divergenceRun: $report")
    if (divergenceRun > DIVERGE_EPISODES_MAX) {
        // recurring: no more keyframes or notices until agreement has held for a
        // while — the journal counts the episodes, and the cell says `fault` for
        // as long as the two disagree ([refreshStatusWord] reads lastDivergence)
        return
    }
    // the flood guard above IS this class's episode rule (Adam's ruling 3, §66.2): its
    // notices coalesce on one thread and skip [FaultEpisodes]' quiet minute
    onUrgent?.invoke("mirror", "belief and mirror disagree — $report")
    post(Msg.Notice(Notifications.Notice("DAMAGE · mirror", "mirror",
        "belief and mirror disagree — $report — keyframing" +
            (if (divergenceRun == DIVERGE_EPISODES_MAX) " (last notice: further episodes go to the journal until agreement holds)" else ""),
        wallClock().hhmm, fault = true)))
    comp.requestKeyframe("the mirror disagreed with belief")
}

private fun Shell.nibble(panel: ByteArray, stride: Int, x: Int, y: Int): Int {
    val b = panel[y * stride + (x shr 1)].toInt() and 0xFF
    return if (x and 1 == 0) b shr 4 else b and 0x0F
}

/** The first pixel whose quantised belief differs from the panel, or null
 *  — a cheap early-out scan (a lookup table replaces the per-pixel divide). */
private fun Shell.firstDisagreement(belief: Gray8, panel: ByteArray, stride: Int, lo: Int, hi: Int,
                              skip: List<Rect> = emptyList()): Pair<Int, Int>? {
    val w = comp.width
    if (skip.isNotEmpty()) {
        // build C2 (C2-decisions F, stage DP1): under an open motion the skipped areas are taken out of each row as
        // spans, once per row, and the rest of the row is compared straight — the per-pixel area test made this scan
        // about ten times the cost of the plain one on every FlushDone while a motion was open (365 ms seen on his
        // phone, 2026-11-18 16:21:12)
        for (y in lo..hi) {
            val n = openSpans(skip, y, w)
            val row = y * stride
            for (k in 0 until n) {
                val x1 = spanBuf[2 * k + 1]
                var x = spanBuf[2 * k]
                while (x < x1) {
                    val b = panel[row + (x shr 1)].toInt() and 0xFF
                    if (LEVEL[belief[x, y]] != (if (x and 1 == 0) b shr 4 else b and 0x0F)) return x to y
                    x++
                }
            }
        }
        return null
    }
    for (y in lo..hi) {
        val row = y * stride
        var x = 0
        while (x < w) {
            val b = panel[row + (x shr 1)].toInt() and 0xFF
            if (LEVEL[belief[x, y]] != (b shr 4)) return x to y
            if (LEVEL[belief[x + 1, y]] != (b and 0x0F)) return (x + 1) to y
            x += 2
        }
    }
    return null
}

/** Build C2 (stage DP1): the x-spans of row [y] in [0, w) that no rect of [skip] covers, merged and in order, into
 *  [spanBuf] as (start, end) pairs; the count of spans. Loop thread only (the agreement check's own buffer). */
private fun Shell.openSpans(skip: List<Rect>, y: Int, w: Int): Int {
    var m = 0
    for (r in skip) {
        if (y < r.y || y >= r.bottom) continue
        val s = maxOf(0, r.x); val e = minOf(w, r.right)
        if (s >= e) continue
        // insertion by start: a handful of areas (four slots, eight tracks each at most)
        var i = m++
        if (2 * m > coverBuf.size) coverBuf = coverBuf.copyOf(4 * m)
        while (i > 0 && coverBuf[2 * (i - 1)] > s) { coverBuf[2 * i] = coverBuf[2 * (i - 1)]; coverBuf[2 * i + 1] = coverBuf[2 * i - 1]; i-- }
        coverBuf[2 * i] = s; coverBuf[2 * i + 1] = e
    }
    var n = 0
    var at = 0
    fun open(s: Int, e: Int) {
        if (2 * (n + 1) > spanBuf.size) spanBuf = spanBuf.copyOf(4 * (n + 1))
        spanBuf[2 * n] = s; spanBuf[2 * n + 1] = e; n++
    }
    for (i in 0 until m) {
        val s = coverBuf[2 * i]; val e = coverBuf[2 * i + 1]
        if (s > at) open(at, s)
        if (e > at) at = e
    }
    if (at < w) open(at, w)
    return n
}

private fun Shell.countDisagreements(belief: Gray8, panel: ByteArray, stride: Int, lo: Int, hi: Int,
                               skip: List<Rect> = emptyList()): Int {
    var diffs = 0
    val w = comp.width
    for (y in lo..hi) {
        if (skip.isEmpty()) {
            for (x in 0 until w) if (LEVEL[belief[x, y]] != nibble(panel, stride, x, y)) diffs++
            continue
        }
        val n = openSpans(skip, y, w)                     // build C2 (stage DP1): as [firstDisagreement]
        for (k in 0 until n) for (x in spanBuf[2 * k] until spanBuf[2 * k + 1])
            if (LEVEL[belief[x, y]] != nibble(panel, stride, x, y)) diffs++
    }
    return diffs
}
