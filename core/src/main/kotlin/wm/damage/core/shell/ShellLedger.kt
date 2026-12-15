// Page staging and the cache count's reader: what the glasses' cache holds, read and kept by the shell.
// Extensions of `Shell`, cut from Shell.kt by tools/move_functions.py: the state they read and write, the nested
// types and the companion stay in Shell.kt.
package wm.damage.core.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.add
import wm.damage.core.comp.CachedText
import wm.damage.core.comp.GlyphAtlas
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.LinkState
import wm.damage.core.comp.Compositor
import wm.damage.core.comp.Journal
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.TextureCache
import wm.damage.core.transport.draw2
import wm.damage.core.transport.bind
import wm.damage.core.transport.effects
import wm.damage.core.transport.TransportEvent
import wm.damage.core.util.Log
import wm.damage.core.shell.Shell.AtlasWrite
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg
import wm.damage.core.shell.Shell.StageCursor
import wm.damage.core.shell.Shell.StagePiece
import wm.damage.core.shell.Shell.StagePlan
import wm.damage.core.shell.Shell.Companion.NO_RECORDS
import wm.damage.core.shell.Shell.Companion.STAGE_CHUNK
import wm.damage.core.shell.Shell.Companion.STAGE_FAILURES_MAX

// ---- the count's one reader (0.64). The envelope, `FORK.md` §3.8: (a) [ledgerReset] at a session
internal fun Shell.stageRecount() {
    // Main's staged records (build C2, stage DMS) and the wheel's block (C3 DW-1a) are never drawn by the compositor:
    // not counted as drawable
    stagedProvenCount = stage.records.values.count { it.state == StagedRecord.State.PROVEN && it.key !is RegionStageKey }
    stagedResidentCount = stage.records.size
    stagedProvenLines = stage.records.values.filter { it.state == StagedRecord.State.PROVEN && it.key !is RegionStageKey }
        .map { it.firstLine until it.firstLine + it.lines }
}

internal fun Shell.stageSessionStart() {
    stageClear(null)
    ledgerReset()
    stageFailed = false; stageWriteFailures = 0; stageShortfalls = 0
    cacheOffSaid = false
    stageRefused.clear(); stageFullSaid = false
    stageForeignBumps = 0L
    stage.ring = null                  // sized from the session's cache at the first strip
}

/** Decisions AU.2: Page staging's records go, Main's own staging stays — for a reason that concerns Page staging only.
 *  C3 DW-1a: the wheel's block, the region's other tenant, stays too. */
internal fun Shell.stagePagesClear(why: String) {
    val gone = stage.records.values.filter { it.key !is RegionStageKey }
    for (r in gone) stage.remove(r)
    // a write of one in flight completes as any other: its ack is counted, its record is no longer in the registry
    stageClears++                                  // harnesses count a boundary by it
    comp.placements = emptyList()
    stageRecount()
    if (gone.isNotEmpty()) journal.note("stage", "dropped ${gone.size} record(s) — $why")
}

/** Every record and placement goes: nothing draws from the reserve until a strip is staged and
 *  proven again. [why] null = a session boundary (the start's own notes say so). */
internal fun Shell.stageClear(why: String?) {
    val had = stage.records.size
    stage.clear()
    stageInFlight = null; stageInFlightRec = null
    stageCursor = null                 // build SPLIT: a part-written record goes with the registry, never named
    // 0.64: NOT the count's reading. It is the cache's, about every acked write, and a clear of
    // the registry (the row off, a live-set change, a reset) leaves it valid; dropping its flag
    // here released both write lanes under a reading still on its way.
    stageClears++
    comp.placements = emptyList()
    stageRecount()
    if (why != null && had > 0) journal.note("stage", "dropped $had record(s) — $why")
}

private fun Shell.stageOff(why: String) {
    stageFailed = true
    stageClear(why)
    journal.note("stage", "off for the session — $why")
}

/** The rows a DocView's lines occupy — the region `startDocSlide` slides. */
internal fun Shell.docRegion(v: WindowView.DocView): Rect {
    val lines = kit.visibleLines(layout, v)
    return Rect(layout.content.x, layout.content.y + Layout.CONTENT_PAD, layout.content.w - Layout.RAIL_W, lines * v.lineHeight)
}

/** The document staging serves: the focused window's DocView, in WINDOW mode, glasses awake. */
internal fun Shell.stagedDoc(): WindowView.DocView? {
    if (mode != Mode.WINDOW || glassesSilent) return null
    return focusedView() as? WindowView.DocView
}

private fun Shell.stagePlan(v: WindowView.DocView): StagePlan? {
    val key = v.contentKey() ?: return null
    val region = docRegion(v)
    val lineH = v.lineHeight
    if (lineH <= 0 || region.w <= 0 || region.w > CfwModes.MAX_IMAGE2_W) return null
    val step = v.stepLines().coerceAtLeast(1)
    if (step * lineH > CfwModes.MAX_IMAGE2_H) return null     // a record is at most 2048 rows tall
    val visible = kit.visibleLines(layout, v)
    val top = v.model.topLine
    val count = v.lineCount()
    // the strips the next notches expose: ahead first (reading forward), one behind, then further ahead
    val wanted = listOf(top + visible, top + visible + step, top - step, top + visible + 2 * step)
        .filter { it >= 0 && it < count }
        .map { StageKey(key, it, step, lineH, region.w) }
    return StagePlan(key, region, lineH, top, visible, wanted)
}

/**
 * C3 DW-2 (decisions DM 3, DP 9; amending CK A3's order of lanes as DF finding 2 did for a window's list): a document
 * Page staging serves in front whose first wanted strip ([stagePlan]) is not written yet — the wheel's block waits
 * behind it, its place reserved. It ends when that strip's record is in the registry, or at any lasting refusal or
 * failure of Page staging: the row off, staging off for the session, DRAW2, the lease or the cache check not in force,
 * no cached text or its atlas failed or absent, no document served, no content key, a region or a step no record
 * takes, no wanted line, the strip refused for size. A reserve that holds only pinned records does not end it: a
 * scroll unpins records, and an open lifts it (C3 DWF-V finding 1, decisions EL 1). Not while the switcher is open
 * ([windowListFirst]'s rule: Page staging writes nothing then at stage 5, and the wheel's lane writes what the offer
 * needs). Every transient return of [pumpStage] is also a gate of [pumpWheel] ahead of the
 * placement (the C3 DW-2b report lists each return and what ends the hold for it).
 */
internal fun Shell.pageStagingFirst(st: LinkState): Boolean {
    if (switcher.open || settings.pageStaging != "on" || stageFailed || !st.draw2 || !st.leaseHeld || !transport.cacheCheckSupported) return false
    if (cachedText == null || settings.cachedText != "on" || atlasFailed || atlas == null) return false
    val k = stagedDoc()?.let { stagePlan(it) }?.wanted?.firstOrNull() ?: return false
    return !stage.records.containsKey(k) && k !in stageRefused
}

/** The idle pump's staging step, after the atlas's: one reading launched, or one strip rendered
 *  and written. True when it did something. */
internal suspend fun Shell.pumpStage(st: LinkState): Boolean {
    if (settings.pageStaging != "on" || stageFailed || glassesSilent || !st.draw2 || !st.leaseHeld) return false
    if (cacheWritesHeld()) return false     // C3 DM-T: D6's hold (an Encode run's lists lie in the stage reserve)
    // C3 DW-1b-1 (the amendment's §4.5): at stage 5 no write step while the switcher is open — the document behind the
    // wheel is not in front, and a strip would sit on the link ahead of the wheel's answers and void the count reading an
    // unbound open's bind waits for (P9); a strip already in pieces completes ([pumpStagePiece]). Below stage 5, today's
    if (switcher.open && st.effects) return false
    if (!transport.cacheCheckSupported) return false     // no proof possible, so nothing is ever drawn from a record
    val ct = cachedText ?: return false
    if (settings.cachedText != "on" || atlasFailed || atlas == null) return false
    if (atlasInFlight != null || atlasQueue.isNotEmpty() || atlasLapsedOwed || atlasCheckInFlight) return false
    if (stageInFlight != null || stageCursor != null || ledgerReadInFlight) return false
    if (st.inFlight != 0 || comp.hasPending || comp.needsKeyframe) return false
    val v = stagedDoc() ?: return false
    noticeYield("page staging in front")          // build K1-4a (a): before any strip goes where the notice's programs are
    lanes.yieldSlice("page staging in front")     // stage L: and the held lanes' areas (his answer 6: Reader's in front)
    val plan = stagePlan(v) ?: return false
    val region = plan.region
    val gone = stage.retain(plan.key, plan.lineH, region.w)
    if (gone.isNotEmpty()) { stageRecount(); journal.note("stage", "dropped ${gone.size} record(s) of another layout") }
    val ring = stage.ring ?: StageRing(st.cacheSize - CfwModes.stageReserve(st.cacheSize, st.bind), st.cacheSize).also { stage.ring = it }
    // the count's base is owed before anything goes out (the backstop, as in `pumpAtlas`); the
    // reading of acked strips is [pumpLedger]'s, and staging writes nothing while a strip is
    // unproven — an unproven record is never drawn
    if (ledgerBaseOwed(st)) return tryLedgerRead(st)
    if (stage.count(StagedRecord.State.ACKED) > 0) return false
    // 0.64 R1 (review 1a, RC-3): no new strip while a shortfall's re-send is owed or unjudged. The
    // lanes above hold it while the re-send is queued or in flight; this is the stretch after its
    // ack, while its reading is pending or short (the bump lands up to a second after the ack on
    // glass). A strip written there is read in ONE interval with the re-send, and a strip the
    // glasses dropped was then said as "short again after a re-send" (`cache/lost`) about a
    // re-send that had been counted. A pace, never a latch — read afresh on every pump; every
    // verdict of the re-send clears it (counted, late, short again, a re-base), and so do the
    // count going off (with the re-send still queued: at its last message's ack, R2 item 31), a
    // repack, a reset, a sleep, a lapse and a session start ([atlasResendMissing]'s own clears).
    // The pump that follows the verdict brings staging back.
    if (atlasResendMissing > 0L) return false
    val wanted = plan.wanted
    val pinned: (StagedRecord) -> Boolean = { r -> r.key in wanted || (r.firstLine < plan.top + plan.visible && r.firstLine + r.lines > plan.top) }
    for (k in wanted) {
        if (stage.records.containsKey(k) || k in stageRefused) continue
        val want0 = ct.wantVersion; val seen0 = ct.seenVersion
        val rec = renderStrip(v, k, region, ct)
        if (ct.wantVersion != want0 || ct.seenVersion != seen0) {
            // §73: this render showed a face characters it had not drawn (or a face, an icon,
            // new to the session). The render is the atlas's cue, and the atlas goes first —
            // `pumpAtlas` on the next pump, staging held while its bytes are on their way — then
            // the strip is rendered again with the glyphs packed. Written now, with the host's
            // pixels for them, the record stops matching the page the moment they are promoted:
            // the notch falls back, the stale record stays resident, its cache writes were for
            // nothing (three ~14 KB strips per promotion of the book's face on the simulator).
            // Bounded by what is new: a character the atlas cannot give is not new on the
            // second render, so the strip is written then — one extra render, never a wait.
            post(Msg.Pump)
            return true
        }
        if (rec.size4 > ring.capacity) {
            stageRefused += k
            journal.note("stage", "$k is ${rec.encoded.size} B — larger than the ${ring.capacity / 1024} KiB reserve, stays pixels")
            continue
        }
        val evicted = ring.place(rec, pinned)
        if (evicted == null) {
            if (!stageFullSaid) { stageFullSaid = true; journal.note("stage", "the reserve holds only pinned records (${ring.bytesHeld} B) — $k waits") }
            continue
        }
        stageFullSaid = false
        for (e in evicted) stage.records.remove(e.key)
        stage.records[k] = rec
        stageSubmit(rec, st)
        stageRecount()
        return true
    }
    return false
}

/** Paint the strip's lines the way a live repaint paints them — through the recorder's relay with
 *  nothing recorded, so a font the glasses hold blits from the atlas here too — and encode the
 *  record. On the loop: a strip is a few lines, one notch's own strip's worth. */
private fun Shell.renderStrip(v: WindowView.DocView, key: StageKey, region: Rect, ct: CachedText): StagedRecord {
    val g = Gray8(region.w, key.lines * key.lineH)
    val count = v.lineCount()
    for (i in 0 until key.lines) {
        val idx = key.firstLine + i
        if (idx !in 0 until count) continue
        val tmp = Gray8(region.w, key.lineH)
        ct.via(tmp, 0, 0, NO_RECORDS) { v.paintLine(tmp, idx, Rect(0, 0, region.w, key.lineH)) }
        g.blit(tmp, Rect(0, 0, region.w, key.lineH), 0, i * key.lineH)
    }
    val levels = ByteArray(g.pix.size) { Pack.level(g.pix[it].toInt() and 0xFF).toByte() }
    val enc = TextureCache.Image2(g.w, g.h, levels).encode()
    // padded to its 4-byte boundary with explicit zeros (§65: the live cache is not zeroed)
    val padded = if (enc.size % 4 == 0) enc else enc.copyOf((enc.size + 3) / 4 * 4)
    return StagedRecord(key, g, padded)
}

/** [rec]'s write, piece by piece (build SPLIT: one piece per flush, the idle pump between them, input first);
 *  [parts] (build C2, stage DM2: a row of Main's re-staged) are its writes at their own offsets — by default the
 *  record whole at its place. [namesLast]: the last part names the rest (a band switch's item word) and goes alone,
 *  after every other piece was acknowledged. [mayGo]: whether a piece after the first may go now (the record's
 *  owner's gate, read afresh on every pump). [onBooked]: what makes the record nameable — run when the naming piece
 *  is submitted, else at the last piece's ack. [chunk]: a message's data at most (Music stage SF2: the held lanes'
 *  area as one message where it may go deflated, [stageOwnRecord]). The first piece goes now. */
internal suspend fun Shell.stageSubmit(rec: StagedRecord, st: LinkState, parts: List<Pair<Int, ByteArray>> = listOf(rec.off to rec.encoded),
                                namesLast: Boolean = false, mayGo: () -> Boolean = { true }, chunk: Int = STAGE_CHUNK,
                                onBooked: (() -> Unit)? = null) {
    val c = StageCursor(rec, stagePieces(parts, namesLast, st.cacheSize, chunk), mayGo, onBooked)
    stageCursor = c
    if (stageHeld(c)) return                 // its first piece goes from [pumpStagePiece], after the motion's end
    stageSendPiece(st)
}

/**
 * C4 K4c (§8.9 "When a write waits"): the cursor's next piece meets the bytes of a list whose motion may still draw from
 * them — it stays with the phone until RIGHT's 114 says the motion's end, the next fire of its slot or the ack of a flush
 * sent with no burst open ([ResidentRows]); nothing on the phone's clock. Said once a record. Its record stays WANTED
 * while its first piece waits, the cursor standing: whoever asks "was it submitted" asks [stageTaken].
 */
private fun Shell.stageHeld(c: StageCursor): Boolean {
    val (tag, at) = residents.holds(c.pieces[c.next].ranges) ?: return false
    if (!c.heldSaid) {
        c.heldSaid = true
        journal.note("stage", "${c.rec.key} waits at piece ${c.next + 1} of ${c.pieces.size}: the motion of S $tag may still draw from ${at.first}..${at.last + 1} (§8.9)")
    }
    return true
}

internal fun Shell.stageTaken(rec: StagedRecord): Boolean = rec.state == StagedRecord.State.SENT || stageCursor?.rec === rec

/** [parts] as pieces of one mode-19 message each: consecutive data parts packed at their own offsets, split so a
 *  message carries at most [chunk] bytes of data (its entries' 4-byte headers beside them; parts are 4-byte
 *  aligned, so a split keeps every offset aligned); with [namesLast] the last part alone, last. */
private fun Shell.stagePieces(parts: List<Pair<Int, ByteArray>>, namesLast: Boolean, cacheSize: Int, chunk: Int = STAGE_CHUNK): List<StagePiece> {
    val out = ArrayList<StagePiece>()
    var entries = ArrayList<CfwModes.CacheWrite2>()
    var room = chunk + 4                                        // header + data of the message's entries
    fun close(names: Boolean) {
        if (entries.isEmpty()) return
        out += StagePiece(DisplayOp.CacheWrite2(CfwModes.cacheUpdate2(entries, cacheSize)), entries.sumOf { it.data.size }, names,
            entries.map { it.off4 * 4 until it.off4 * 4 + it.data.size })
        entries = ArrayList(); room = chunk + 4
    }
    for ((i, part) in parts.withIndex()) {
        val (off, bytes) = part
        val naming = namesLast && i == parts.size - 1
        if (naming) close(false)
        var pos = 0
        while (pos < bytes.size) {
            if (room < 4 + 4) close(false)
            val len = minOf(room - 4, bytes.size - pos)
            entries += CfwModes.CacheWrite2((off + pos) / 4, bytes.copyOfRange(pos, pos + len))
            room -= 4 + len
            pos += len
        }
        if (naming) close(true)
    }
    close(false)
    return out
}

/** The cursor's next piece as one STAGE flush; at the naming piece the record is booked. */
private suspend fun Shell.stageSendPiece(st: LinkState) {
    val c = stageCursor ?: return
    val rec = c.rec
    val p = c.pieces[c.next]
    val id = try {
        submitCacheWrite(p.op, "STAGE", atlas = false)
    } catch (e: Exception) {
        Log.e("shell", "staged record submit failed", e)
        stageCursor = null
        stage.remove(rec)
        stageRecount()
        listRestageEndedUnbooked(c, "could not be submitted")
        if (++stageWriteFailures >= STAGE_FAILURES_MAX) stageOff("$stageWriteFailures writes in a row could not be submitted, the last: ${e.message}")
        else journal.note("stage", "${rec.key} could not be submitted (${e.message}) at piece ${c.next + 1} of ${c.pieces.size} — it goes again later")
        return
    }
    rec.state = StagedRecord.State.SENT
    stageInFlight = id; stageInFlightRec = rec
    journal.flushSubmitted(id, comp.epoch, listOf(p.op), "STAGE", st.transportName,
        Journal.Timing(win = current?.id ?: "", mode = mode.name))     // package G (E4): on every submit record
    if (c.next == 0) journal.note("stage", "${rec.key} (${rec.encoded.size} B at ${rec.off}) submitted as flush $id — piece 1 of ${c.pieces.size} (${p.bytes} B)")
    else journal.note("stage", "${rec.key}: piece ${c.next + 1} of ${c.pieces.size} (${p.bytes} B${if (p.names) ", naming the rest" else ""}) as flush $id")
    if (p.names && !c.booked) { c.booked = true; c.onBooked?.invoke() }
}

/** The idle pump's step for a part-written record (build SPLIT): its next piece, once the lane is idle — nothing in
 *  flight, nothing pending (a gesture's flush goes first), no reading on its way — and its owner lets it go. True when
 *  it did something. A record that left the registry meanwhile is abandoned: nothing names it. */
internal suspend fun Shell.pumpStagePiece(st: LinkState): Boolean {
    val c = stageCursor ?: return false
    if (!stageOwns(c.rec)) {
        stageCursor = null
        journal.note("stage", "${c.rec.key} left the registry after ${c.next} of ${c.pieces.size} piece(s) — its write ends there, nothing names it")
        listRestageEndedUnbooked(c, "left the registry")
        return false
    }
    if (stageFailed || glassesSilent || !st.draw2 || !st.leaseHeld) return false
    if (cacheWritesHeld()) return false     // C3 DM-T: D6's hold (an Encode run's lists lie in the stage reserve)
    if (atlasInFlight != null || atlasCheckInFlight || stageInFlight != null || ledgerReadInFlight) return false
    if (st.inFlight != 0 || comp.hasPending || comp.needsKeyframe) return false
    if (ledgerBaseOwed(st)) return tryLedgerRead(st)
    if (atlasResendMissing > 0L || !c.mayGo() || stageHeld(c)) return false
    stageSendPiece(st)
    return true
}

/** Build SPLIT: a part-written record the count can no longer vouch for (its acked pieces fall in what a reading
 *  re-based or called short) goes — abandoned, never named; its owner writes it again. */
private fun Shell.stagePartialDropped(why: String) {
    val c = stageCursor ?: return
    stageCursor = null
    if (stage.records[c.rec.key] === c.rec) stage.remove(c.rec)
    journal.note("stage", "${c.rec.key} dropped after ${c.next} of ${c.pieces.size} piece(s) — $why; it goes again")
    listRestageEndedUnbooked(c, "was dropped by the count")
}

/** The focused read of B082 (F1): a Main re-stage that ends before it is booked — a piece that failed or could not be
 *  submitted, a partial the count dropped, a record that left the registry — may have left bytes on the glasses that
 *  the phone's copy does not hold (it takes the re-stage only at the booking), so a retry that finds the row back at
 *  its old picture would write nothing over them. The staging is dropped and the next one writes whole. */
private fun Shell.listRestageEndedUnbooked(c: StageCursor?, why: String) {
    val k = c?.rec?.key as? ListStageKey ?: return
    // K1-2 stage 3: the holder whose staging the key names (Main's or the window list's)
    if (c.booked || k.firstLine < ListBinding.PATCH_KEY) return
    val said = "${if (k.firstLine == ListBinding.REBASE_KEY) "the window's move" else "row ${k.firstLine - ListBinding.PATCH_KEY}'s re-stage"} $why before it was booked (its record may hold bytes the phone's copy does not)"
    windowList.parked.firstOrNull { it.bind.staging === k.content }?.let { windowList.parkedDrop(it, said) }      // C4 K4c
    lists.firstOrNull { it.listBind.staging === k.content }?.listBindDrop(said)
}

/** The stage lane's record [r] is still owned: Page staging's or Main's (the registry), or one of the notice's programs
 *  (build K1-4a: written through this lane, kept in their own books). */
private fun Shell.stageOwns(r: StagedRecord): Boolean = stage.records[r.key] === r || ownRecs().any { it === r }   // stage L: and the lanes' areas

internal fun Shell.stageDone(ev: TransportEvent.FlushDone) {
    val rec = stageInFlightRec
    stageInFlight = null; stageInFlightRec = null
    journal.flushDone(ev.id, ev.ok, ev.ackMs, ev.bytes, ev.error, ev.tookAtMs, ev.wroteAtMs, ev.ackAtMs)
    val c = stageCursor?.takeIf { it.rec === rec }
    if (!ev.ok) {
        // booked as lost at [completeFlush] (X6T)
        // a failed piece fails its record: which earlier bytes survived is not known (a refusal for a lapse, a lost
        // ack), so the record goes again whole — its owner's rule, as for a record written in one flush
        if (c != null) stageCursor = null
        if (rec != null) {
            stage.remove(rec)
            stageRecount()
        }
        listRestageEndedUnbooked(c, "failed (${ev.error})")
        if (++stageWriteFailures >= STAGE_FAILURES_MAX) stageOff("$stageWriteFailures writes in a row failed, the last: ${ev.error}")
        else journal.note("stage", "${rec?.key ?: "a record"}'s write ${ev.id}${c?.let { " (piece ${it.next + 1} of ${it.pieces.size})" } ?: ""} failed (${ev.error}) — it goes again later")
        post(Msg.Pump)
        return
    }
    stageWriteFailures = 0
    // counted, and the settle window restarted, at [completeFlush] (X6T)
    var more = false
    if (c != null) {
        c.next++
        c.lastAckedAt = cacheLedger.acked
        if (!stageOwns(c.rec)) { stageCursor = null; listRestageEndedUnbooked(c, "left the registry") }   // abandoned, never named
        else if (c.next < c.pieces.size) more = true                         // the next piece on the idle pump, input first
        else stageCursor = null
    }
    if (!more && rec != null && rec.state == StagedRecord.State.SENT && stageOwns(rec)) {
        rec.state = StagedRecord.State.ACKED
        rec.ackedAt = cacheLedger.acked
        if (c != null && !c.booked) { c.booked = true; c.onBooked?.invoke() }
    }
    stageRecount()
    countStateChanged(transport.state.value)
    post(Msg.Pump)                     // the reading follows on the idle pump
}

// ------------------------------------------------------ the cache count's one reader (0.64)
/** The count can judge cache writes at all this session: a Damage build, a transport with a
 *  radio of its own, and readings that answer. */
internal fun Shell.ledgerJudges(st: LinkState) = !ledgerOff && st.damageContract > 0 && transport.cacheCheckSupported

/** A reading may be asked now: cached text on and up, the glasses awake, the cache there. */
internal fun Shell.ledgerReadable(st: LinkState) = cachedText != null && settings.cachedText == "on" && !atlasFailed &&
    !glassesSilent && !atlasLapsedOwed && st.leaseHeld && ledgerJudges(st)

/** No base to count from (a new session, a lost write, a replaced layout): one is read before the next cache write. */
internal fun Shell.ledgerBaseOwed(st: LinkState) = ledgerReadable(st) && (cacheLedger.baseGen == null || cacheLedger.unsure)

/** Launch one reading if both write lanes are still by the shell's OWN books. True when launched.
 *  (The atlas read-back, op 4, may be out at the same time: it no longer touches the count, and
 *  each read has its own request id and waiter.) */
internal fun Shell.tryLedgerRead(st: LinkState): Boolean {
    if (!ledgerReadable(st) || ledgerReadInFlight) return false
    // 0.64 R1 (review 1a, RC-2): an unanswered reading is asked again one pace later, not on the
    // next pump — the loop pumps after every message, the unanswered reading's own included, and
    // three in a row (the bound that ends the asking for the session) were then one event
    if (time.millis() < ledgerRetryNotBeforeMs) return false
    if (atlasInFlight != null || stageInFlight != null || st.inFlight != 0) return false
    // X6T (decisions AW): and by the count's own books — every cache write sent has completed, whoever sent it (the
    // transport's in-flight count falls at the ack, before the shell has counted it)
    if (cacheLedger.writesOpen > 0) return false
    launchLedgerRead()
    return true
}

/** The count's reading wherever the shell is — at Main, in a list, in the Reader: cache writes are
 *  acked past the last agreed reading, the batch has ended, nothing else is waiting to go, and
 *  the pace of a pending or short reading has passed. An interval is the batches since the last
 *  agreed reading (a grow cued at a batch's last ack refills the queue before this runs). With
 *  no base and writes already acked it asks the base itself; with nothing acked yet the base
 *  is the writing lane's to ask ([pumpAtlas], [pumpStage]). */
internal fun Shell.pumpLedger(st: LinkState): Boolean {
    countStateChanged(st)
    if (cacheLedger.unjudged == 0L) return false                          // nothing acked past the last agreed reading
    val based = cacheLedger.baseGen != null && !cacheLedger.unsure
    if (based && atlasQueue.isNotEmpty()) return false                    // a batch is read at its end
    // B083 (the focused read of 0.82, S4): so is a record in pieces — a reading between two of them judges none of it
    // (it stays SENT to its last ack) and cost a RIGHT round trip per piece, lengthening the re-stage
    if (based && stageCursor?.let { it.next in 1 until it.pieces.size } == true) return false
    // LO-1 (decisions GC 5): so is a list's staging between two of its base records while its lane can write the next
    if (based && lists.any { it.baseRecordsOpen(st) }) return false
    if (comp.hasPending || comp.needsKeyframe) return false               // yields to content, as a chunk does
    // the pace; a base counts nothing short and ignores it
    if (based && time.millis() < ledgerReadNotBeforeMs) return false
    return tryLedgerRead(st)
}

/** What harnesses wait on: the writes a reading will still judge (0 where none will be asked). */
internal fun Shell.countStateChanged(st: LinkState) {
    cacheCountUnjudged = if (ledgerReadable(st)) cacheLedger.unjudged else 0L
}

/** The count starts over: a session start, a lapse. A reading on its way is dropped when it lands. */
internal fun Shell.ledgerReset() {
    cacheLedger.reset()
    ledgerEpoch++
    ledgerReadInFlight = false
    ledgerReadNotBeforeMs = 0L
    ledgerRetryNotBeforeMs = 0L
    ledgerReadFailures = 0
    ledgerOff = false
    atlasUnproven.clear()
    atlasResendMissing = 0L
    atlasLastAcked = null
    cacheCountUnjudged = 0L
}

/** The shell goes to sleep (the firmware's Silent Mode, or a rest): a reading on its way is dropped
 *  when it lands and holds no lane meanwhile. Nothing is asked while asleep ([ledgerReadable]); what
 *  was unjudged is never read — the atlas's messages leave the books at the same entry
 *  ([atlasCheckOwed] with no keyframe, 0.64 P4), a staged strip's with its record ([stageClear]) —
 *  and the wake's session start resets the count. ONE owner of this drop: [enterSleep], the one
 *  entry of every sleep. */
internal fun Shell.ledgerDropReading() {
    ledgerEpoch++
    ledgerReadInFlight = false
    cacheLedger.readingDropped()
    cacheCountUnjudged = 0L
}

/** One reading of the cache generation (op 1, RIGHT) — off the loop, applied on it against the
 *  epoch. The counts it speaks for are captured here, with both lanes still. */
private fun Shell.launchLedgerRead() {
    ledgerReadInFlight = true
    val epoch = ledgerEpoch
    val sendAcked = cacheLedger.acked
    val sendAtlasAcked = cacheLedger.atlasAcked
    val settled = cacheLedger.settled(time.millis())
    cacheLedger.readingSent()                  // X6T: a cache write sent from here to the answer voids it
    // the journal's subject is true to what the reading is for: a strip acked and unproven
    // makes it the stage check (its notes are kind `stage`); otherwise it is the cache count's
    val staged = stage.count(StagedRecord.State.ACKED) > 0
    val label = if (staged) "stage check" else "cache count"
    scope.launch {
        var why: String? = null
        // R3 (review 2, 2A-2): the transport's word for a reading it ended — not asked (its first write
        // failed), or asked this many times and not answered. Null: no answer and no cause given.
        var ended: wm.damage.core.transport.ReadingEnded? = null
        val t = try { transport.telemetry(label) }
            catch (e: wm.damage.core.transport.ReadingEnded) { ended = e; why = e.message; null }
            catch (e: Exception) { why = e.message ?: e.toString(); null }
        post(Msg.Run {
            // the epoch FIRST: an answer clears only its own flag (a stale one landing after a
            // newer reading was launched used to clear the newer one's, and the lanes were then
            // not held under it); every epoch bump clears the flag itself
            if (epoch != ledgerEpoch || !running) return@Run
            ledgerReadInFlight = false
            val st = transport.state.value
            val gen = t?.cacheGen
            if (gen == null) {
                cacheLedger.readingDropped()       // X6T: nothing of an unanswered reading is judged
                val because = why?.let { " ($it)" } ?: ""
                if (++ledgerReadFailures >= STAGE_FAILURES_MAX) {
                    ledgerOff = true
                    // 0.64 R1 (RC-1's class): a re-send ACKED and still unjudged leaves the books here
                    // with the rest — as at the re-base that swallows one ([ledgerVerdict], Base), the
                    // lens is put right by a keyframe. One still QUEUED is not this: its keyframe
                    // comes at its own ack ([atlasDone]), after its bytes have landed.
                    val reSendAcked = atlasUnproven.any { it.done?.resend == true }
                    atlasUnproven.clear()
                    // R2 (item 31, `R1-verify.md` §5.1): a re-send still QUEUED keeps the field until its last
                    // message's ack ([atlasDone]) — or until what drops it ([atlasDisable] after a refusal or
                    // three undelivered, [atlasCheckOwed] at a repack, a reset, a sleep) says so and keyframes.
                    // Cleared here, a re-send that was then never acked left with no note and no keyframe.
                    if ((atlas?.resendsQueued ?: 0) == 0) atlasResendMissing = 0L
                    // a build whose capabilities carry no telemetry bit has no count to read: the
                    // transport answers null without asking. A capability, not a failure
                    val hasCount = st.damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_TELEMETRY != 0
                    journal.note("atlas", "count off — the cache generation read did not answer $ledgerReadFailures times$because; " +
                        "cache writes are not judged by the count for the rest of this session" +
                        (if (hasCount) "" else " (this build's capabilities carry no telemetry: there is no count to read)") +
                        (if (reSendAcked) "; a re-send was acked and not yet judged: keyframing" else ""))
                    if (reSendAcked) comp.requestKeyframe("atlas: the count went off")
                    if (!stageFailed) stageOff("the cache generation read did not answer $ledgerReadFailures times$because")
                    // 0.64 R1 (the lead's ruling on review 1a, RC-2): SAID, once per session. With the
                    // count off Page staging is off and the one check that says a cache write was not
                    // applied is gone — a state the journal alone held. Only on a link that is up and
                    // steady by THIS handler's one read of it (a session that is ending answers null
                    // three times by itself; its box would wait in the queue about a session that is
                    // over — the `flush` notice's rule), and only on a build that has a count.
                    if (hasCount && !cacheOffSaid && linkUpAndSteady(st)) {
                        cacheOffSaid = true
                        // R3 (review 2, 2A-2): the body says the cause the last reading had, and names Page
                        // staging only where its row is on (with the row off there was nothing to switch off)
                        val e = ended
                        val cause = when {
                            e != null && e.asks == 0 -> "the cache count could not be asked ($why)"
                            e != null -> "the glasses did not answer the cache count (asked ${e.asks} times)"
                            why != null -> "the cache count could not be read ($why)"
                            else -> "the glasses did not answer the cache count"
                        }
                        raiseFault("cache/off", "$cause — cache writes go unchecked" +
                            (if (settings.pageStaging == "on") " and Page staging is off until the next session" else ""),
                            source = "cache")
                    }
                } else {
                    // the note, THEN the clock for the pace, THEN the pump at its end — in that
                    // order, so the pace is never read before the note's own stamp (RD-4's order)
                    journal.note(if (staged) "stage" else "atlas",
                        (if (staged) "" else "count unread — ") + "the cache generation read did not answer$because — asked again in ${CacheLedger.UNANSWERED_PACE_MS} ms")
                    ledgerRetryNotBeforeMs = time.millis() + CacheLedger.UNANSWERED_PACE_MS
                    pumpAfter(CacheLedger.UNANSWERED_PACE_MS)
                }
                countStateChanged(st)
                return@Run
            }
            ledgerReadFailures = 0
            ledgerVerdict(cacheLedger.answer(gen, sendAcked, sendAtlasAcked, settled), "the $label", t, staged)
            countStateChanged(st)
            post(Msg.Pump)
        })
    }
}

/** What a generation reading means for the staged records and for the atlas (`CacheLedger`).
 *  [staged]: a strip was acked and unproven at the reading's launch — its pending, short and
 *  over-count notes are staging's (kind `stage`); otherwise they are the count's own (kind `atlas`). */
internal fun Shell.ledgerVerdict(v: CacheLedger.Verdict, from: String, t: wm.damage.core.wire.DamageMsg.Telemetry?, staged: Boolean) {
    val gen = cacheLedger.baseGen
    when (v) {
        is CacheLedger.Verdict.Base -> {
            // nothing before this reading can be proven by counting: an acked record goes again
            val unproven = stage.records.values.filter { it.state == StagedRecord.State.ACKED }
            for (r in unproven) stage.remove(r)
            // fix A2: the notice's programs too — written again, never proven by a count that cannot see them
            for (r in ownRecs()) if (r.state == StagedRecord.State.ACKED) r.state = StagedRecord.State.WANTED   // stage L: the lanes' areas too
            if (unproven.isNotEmpty()) journal.note("stage", "$from re-based the generation count at ${v.gen} — ${unproven.size} acked record(s) go again")
            // build SPLIT: a part-written record's acked pieces cannot be counted either
            if ((stageCursor?.lastAckedAt ?: -1L) >= 0L) stagePartialDropped("$from re-based the count under its acked pieces")
            // the atlas's half: the messages acked before it leave the books unjudged; a re-send
            // among them can no longer be read, so the lens is put right by a keyframe instead
            val dropped = atlasUnproven.toList()
            atlasUnproven.clear()
            // R3 (review 2, item 31's sibling): a re-send still QUEUED keeps the field — under the new base it
            // is judged like any write (its verdict clears it), or what drops it says so and keyframes
            // ([atlasDisable], [atlasCheckOwed]). Cleared here, a re-send then refused left unnamed.
            if ((atlas?.resendsQueued ?: 0) == 0) atlasResendMissing = 0L
            if (dropped.isNotEmpty()) {
                val resent = dropped.any { it.done?.resend == true }
                // B1 (the lead's ruling on FR-083): after a lost write a first-time message among them may be one LEFT
                // acked and RIGHT never took — nothing would ever call it short — so it goes again as a shortfall's do
                val (again, bytes) = if (v.first) 0 to 0 else atlasResendUnjudged(dropped)
                journal.note("atlas", "count re-based — ${dropped.size} atlas message(s) acked before it are not judged (" +
                    (if (v.first) "the session's first reading" else "a write was lost before the reading") + ", generation ${v.gen})" +
                    (if (again > 0) "; $again first-time message(s), $bytes B, go once more (the keyframe follows their count)" else "") +
                    (if (resent) "; a re-send among them: keyframing" else ""))
                if (resent) comp.requestKeyframe("atlas: the count was re-based")
            }
        }
        is CacheLedger.Verdict.Proven -> {
            var n = 0
            for (r in stage.records.values + ownRecs()) if (r.state == StagedRecord.State.ACKED && r.ackedAt <= v.upTo) { r.state = StagedRecord.State.PROVEN; n++ }
            if (n > 0) journal.note("stage", "$from proved $n record(s) — ${stage.count(StagedRecord.State.PROVEN)} drawable, ${stage.ring?.bytesHeld ?: 0} B in the reserve")
            val counted = atlasUnproven.filter { it.ledgerAt <= v.upTo }
            atlasUnproven.removeAll { it.ledgerAt <= v.upTo }
            val again = counted.count { it.done?.resend == true }
            if (counted.size > again) journal.note("atlas", "count ok — ${counted.size - again} atlas message(s) counted by RIGHT, generation $gen")
            if (again > 0) {
                // the re-send was counted: with an interval of one message the first send had not
                // landed (the note claims no more than the count shows). Draws made meanwhile used
                // bytes the glasses did not hold, and belief already equals the truth there — a
                // repaint would send nothing, so the lens is put right by one keyframe
                atlasResendMissing = 0L
                journal.note("atlas", "re-send counted — $again atlas message(s) sent a second time were counted by RIGHT; keyframing")
                comp.requestKeyframe("atlas: a re-send was counted")
            }
        }
        is CacheLedger.Verdict.Pending -> {
            // the acked writes have not had their settle window: counts for nothing, asked again paced.
            // LO-1F (decisions GG 2, GJ 2): for staged records the first pending answer after an ack is asked
            // again once EARLY_REREAD_MS on, and every later re-ask falls on that answer + n × REREAD_PACE_MS
            // (today's grid, never a whole pace after the early answer); keyed on the last ack's clock, so a new
            // ack starts it again. The atlas count's pending answers are asked again REREAD_PACE_MS on.
            // The note FIRST, then the clock for the pace, then the pump at its end (0.64 R1, review 1a
            // RD-4): with the clock read before the note, the note's stamp could come after it and a
            // re-read launched by some other pump was then less than the pace after the NOTE — the
            // one fact a journal reader (and `StagingTest`'s bound) has. (The clock read before the note
            // only sizes the pace the note gives.) The pump stays last: launched before the pace it would
            // arrive early after a stall, and the re-read would wait for the idle tick.
            val now = time.millis()
            val ack = cacheLedger.lastAckMs
            val early = staged && ledgerEarlyFor != ack
            if (early) { ledgerEarlyFor = ack; ledgerFirstPendingMs = now }
            val pace = if (!staged) CacheLedger.REREAD_PACE_MS else if (early) CacheLedger.EARLY_REREAD_MS
                else CacheLedger.REREAD_PACE_MS - (now - ledgerFirstPendingMs) % CacheLedger.REREAD_PACE_MS
            if (staged) journal.note("stage", "$from read the generation ${v.missing} short inside the settle window — pending, asked again in $pace ms")
            else journal.note("atlas", "count pending — $from read the generation ${v.missing} short inside the settle window, asked again in $pace ms")
            ledgerReadNotBeforeMs = time.millis() + pace
            pumpAfter(pace)
        }
        is CacheLedger.Verdict.Short -> {
            // §73: paced at the settle window, not the re-read pace — the second settled reading
            // is the one that makes a shortfall, and until the pump below existed it came with
            // the 5 s idle tick; at 500 ms a decode 2.5 s behind its ack would have been called lost.
            // The note, then the clock, then the pump — the order of the branch above, for its reason.
            if (staged) journal.note("stage", "$from read the generation ${v.missing} short after the settle window (settled reading ${v.reads}) — asked again in ${CacheLedger.SETTLE_MS} ms")
            else journal.note("atlas", "count short (settled reading ${v.reads}) — $from read the generation ${v.missing} short after the settle window, asked again in ${CacheLedger.SETTLE_MS} ms")
            ledgerReadNotBeforeMs = time.millis() + CacheLedger.SETTLE_MS
            pumpAfter(CacheLedger.SETTLE_MS)
        }
        is CacheLedger.Verdict.Shortfall -> {
            val lost = stage.records.values.filter { it.state == StagedRecord.State.ACKED && it.ackedAt > v.fromAcked && it.ackedAt <= v.toAcked }
            for (r in lost) stage.remove(r)
            // fix A2: a notice program of the short interval goes again
            for (r in ownRecs()) if (r.state == StagedRecord.State.ACKED && r.ackedAt > v.fromAcked && r.ackedAt <= v.toAcked)
                r.state = StagedRecord.State.WANTED          // stage L: the lanes' areas too
            // build SPLIT: a part-written record with a piece acked in the short interval may miss that piece
            if ((stageCursor?.lastAckedAt ?: -1L) > v.fromAcked) stagePartialDropped("$from called the interval of an acked piece short")
            // the atlas is NOT switched off on a shortfall (2026-09-16 21:xx, §66.1): the 0.57 ledger took
            // cached text down for the evening on three lagged readings forty minutes apart. 0.64 (Adam's
            // ruling, §75.1): no gate either — a shortfall is SAID, the atlas messages of its interval are
            // written once more, and staging keeps its own rule (the strips dropped and staged again)
            val stageWrites = (v.toAcked - v.fromAcked) - v.atlasWrites
            if (stageWrites > 0) journal.note("stage", "$from: the generation says ${v.missing} of the cache writes since the last reading never landed — " +
                "${lost.size} record(s) dropped" + (if (v.atlasInvolved) "; atlas messages were among the writes (the atlas note says what goes again)" else ""))
            // staging's three count only a shortfall whose interval held a stage write — BEFORE the
            // notice is worded, which says "staging is off" in place of "staged again" when this fired
            var stagingOff = false
            if (stageWrites > 0 && ++stageShortfalls >= STAGE_FAILURES_MAX) {
                stageOff("$stageShortfalls shortfalls this session")
                stagingOff = true
            }
            atlasShortfall(v, lost.size, stagingOff,
                t?.refusal?.let { "; the last refusal on record: ${it.describe()} (sticky)" } ?: "; no refusal on record")
        }
        // X6T (decisions AW): a cache write went out while this reading was on its way — its generation may or may not
        // hold that write, so nothing of it is used (no base moves, nothing proven, nothing short); the next pump asks
        // again once every write sent has completed ([tryLedgerRead])
        CacheLedger.Verdict.Void ->
            journal.note(if (staged) "stage" else "atlas", (if (staged) "" else "count void — ") +
                "$from was voided: a cache write went out while it was on its way — asked again")
        is CacheLedger.Verdict.Foreign -> {
            // more bumps than this shell's acked writes: the count is re-based and the acked records
            // stand — an extra bump does not make them bad, and another writer's bytes are the
            // transport's writer tag to catch (§66.1: seen once on glass, cause unread)
            stageForeignBumps += v.extra
            var n = 0
            for (r in stage.records.values + ownRecs()) if (r.state == StagedRecord.State.ACKED && r.ackedAt <= v.toAcked) { r.state = StagedRecord.State.PROVEN; n++ }
            // with no strip acked at the reading's launch this is the count's own note (kind `atlas`,
            // like its pending and short notes): a `stage` note means a strip was involved
            if (staged) journal.note("stage", "$from: ${v.extra} more generation bump(s) than this shell's writes since the last reading ($stageForeignBumps this session) — re-based; $n acked record(s) taken as landed")
            else journal.note("atlas", "count over — $from read ${v.extra} more generation bump(s) than this shell's writes since the last agreed reading " +
                "($stageForeignBumps this session); re-based, nothing is called lost")
            val counted = atlasUnproven.filter { it.ledgerAt <= v.toAcked }
            atlasUnproven.removeAll { it.ledgerAt <= v.toAcked }
            val again = counted.count { it.done?.resend == true }
            if (again > 0) {
                val missing = atlasResendMissing
                atlasResendMissing = 0L
                if (v.extra >= missing) {
                    // every write the shortfall missed has bumped since: the first sends were applied
                    // after all (a decode slower than two settle windows); the image lane decodes in
                    // order, so nothing was drawn ahead of them — no keyframe
                    journal.note("atlas", "re-send landed late — ${v.extra} more bump(s) than writes after a re-send: the write(s) called short were counted after all; nothing was lost")
                } else {
                    // fewer late bumps than the shortfall missed: one write was absent until the
                    // re-send wrote it, and the lens keeps what was drawn meanwhile — the keyframe
                    journal.note("atlas", "re-send counted — $again atlas message(s) sent a second time were counted by RIGHT, " +
                        "and ${v.extra} of the $missing write(s) called short bumped late; keyframing")
                    comp.requestKeyframe("atlas: a re-send was counted")
                }
            }
        }
    }
    stageRecount()
}

/**
 * 0.64 (Adam's ruling, `HANDOFF.md` §75.1 — no proof gate; the re-read everywhere, a shortfall
 * notice and ONE re-send): the count is short by `v.missing` of the `k` messages acked since
 * the last agreed reading. It cannot say which, so every first-time atlas message of the
 * interval is written once more — a cache write is a plain copy, and one that did land is
 * rewritten with its own bytes — through the existing queue, with the fonts left live. Nothing
 * else happens: no font leaves the live set, no promotion is taken back, cached text stays on.
 *
 * The bound is on the message's own record ([GlyphAtlas.Acked.resend]): a message that was
 * itself a re-send is never queued again. When the re-sent messages alone can account for what
 * is missing they are taken as the ones not counted, and the first-time messages read with
 * them (the notice's own faces gaining glyphs, typically) are not sent again; that is stated as
 * fact only when the interval held nothing else.
 */
private fun Shell.atlasShortfall(v: CacheLedger.Verdict.Shortfall, strips: Int, stagingOff: Boolean, ref: String) {
    val k = v.toAcked - v.fromAcked
    val gen = cacheLedger.baseGen
    val cand = atlasUnproven.filter { it.ledgerAt > v.fromAcked && it.ledgerAt <= v.toAcked }
    atlasUnproven.removeAll { it.ledgerAt <= v.toAcked }
    val a = atlas                                                     // ONE read
    val mine = cand.mapNotNull { it.done }                            // null: a cut since replaced — its bytes went again already
    val again = mine.filter { it.resend }
    val first = if (again.isNotEmpty() && v.missing <= again.size) emptyList() else mine.filter { !it.resend }
    atlasResendMissing = 0L
    val parts = ArrayList<String>()
    if (first.isNotEmpty() && a != null) {
        val bytes = a.resend(first.flatMap { it.writes })
        atlasWritesChosenAgain += first.size
        atlasResendMissing = v.missing
        atlasWantVersion = -1          // the grow's cue, as after a rewind: takeUpload -> atlasQueue -> pumpAtlas
        journal.note("atlas", "count short — RIGHT's generation is $gen, ${v.missing} short of $k cache write(s) acked since the last agreed reading " +
            "(${v.atlasWrites} of the atlas); ${first.size} atlas message(s), $bytes B, go once more$ref")
        parts += "${first.size} sent once more"
    } else if (v.atlasWrites > 0 && again.isEmpty())
        journal.note("atlas", "count short — RIGHT's generation is $gen, ${v.missing} short of $k cache write(s); ${v.atlasWrites} atlas message(s) " +
            "in the interval, none of the layout that stands — nothing to send again$ref")
    val alone = k == again.size.toLong()                             // the interval held the re-sent messages and nothing else
    if (again.isNotEmpty()) journal.note("atlas", if (alone)
        "count short again — ${again.size} atlas message(s) sent twice were not counted either time; nothing more is sent for them and the atlas stays live$ref"
    else "count short again — the count is ${v.missing} short after a re-send (${again.size} re-sent, ${k - again.size} other write(s) read with it); " +
        "nothing more is sent for the re-sent message(s) and the atlas stays live$ref")
    if (!linkUpAndSteady()) return                                    // a session that is ending: the journal has it
    if (stagingOff) parts += (if (strips > 0) "$strips staged strip(s) not staged again: " else "") + "staging is off for this session"
    else if (strips > 0) parts += "$strips staged strip(s) staged again"
    // 0.64 R1 (review 1a, RC-3): the verdict that switches staging off is raised under a class of its
    // own, IN PLACE of `cache/short` — one box per verdict. Three strip shortfalls a few seconds
    // apart are one episode of `cache/short` (posted, updated at the second, and the third — not a
    // power of two — shown nowhere; a dismissed box mutes the rest), so the body that says
    // "staging is off for this session" was only ever in the journal. Staging goes off once per
    // session, so this class is raised at most once per session.
    if (first.isNotEmpty() || strips > 0 || stagingOff || again.isEmpty())
        raiseFault(if (stagingOff) "cache/staging" else "cache/short",
            "the glasses acknowledged $k cache write(s) and counted ${maxOf(0L, k - v.missing)} — " +
            (if (parts.isEmpty()) "nothing to send again" else parts.joinToString(", ")), source = "cache")
    // "for the re-sent message(s)": the same verdict's other box may say "N sent once more" for the
    // first-time messages read with them — the two must not read as contradicting each other
    if (again.isNotEmpty())
        raiseFault("cache/lost", if (alone)
            "a cache write sent twice was not counted either time — it is not sent again; text from the cache may draw wrong until the next session"
        else "the count is short again after a re-send (${again.size} re-sent, ${k - again.size} other write(s) read with it) — nothing more is sent for the re-sent message(s)",
            source = "cache")
}

/**
 * B1 (the lead's ruling on FR-083; older than X6T): [dropped] — atlas messages acked and never judged — leave the books
 * at a re-base after a lost write or at a carried rebuild, and one of them may be a message LEFT acked and RIGHT never
 * took: no later reading would call it short, and RIGHT would draw its glyphs from bytes it does not hold. The
 * first-time ones are queued once more through the shortfall's re-send ([atlasShortfall]: a plain copy of the layout
 * that stands, cut into messages of their own, never queued a third time); their count's verdict keyframes as a
 * counted re-send does ([ledgerVerdict], Proven). A message that was itself a re-send is not queued again (the same
 * bound). Returns the messages queued and their bytes.
 */
internal fun Shell.atlasResendUnjudged(dropped: List<AtlasWrite>): Pair<Int, Int> {
    val a = atlas ?: return 0 to 0
    val first = dropped.mapNotNull { it.done }.filter { !it.resend }
    if (first.isEmpty()) return 0 to 0
    val bytes = a.resend(first.flatMap { it.writes })
    atlasWritesChosenAgain += first.size
    atlasResendMissing = maxOf(atlasResendMissing, first.size.toLong())      // none known landed: as many as went again
    atlasWantVersion = -1          // the grow's cue, as after a shortfall
    return first.size to bytes
}

/** Build C1's ruling R1.16: END of the test program [name] — played by the `motion=NAME` dev probe, its PLAY
 *  acknowledged — painted into belief on both lenses. END's pixels do not depend on where in the cache the
 *  program's records sit, so the program is built for any contract-2 cache. */
internal fun Shell.testProgramEndIntoBelief(name: String) {
    val tp = wm.damage.core.motion.TestPrograms.build(name, CfwModes.CACHE2_MAX) ?: return
    comp.paintBelief { left, belief -> tp.paintEnd(left, belief) }
    journal.note("motion", "test program $name: END put into belief on both lenses (its PLAY is acknowledged)")
}

/** The `cache=miscount` dev probe (sent only on Adam's word, `tools/glassdrive.py probe:cache=miscount`):
 *  one atlas ack the glasses never saw is added to the ledger, with the last acked message as
 *  what it wrote. The count then reads one short and the real path runs end to end on glass —
 *  the short readings, the notice, a re-send of bytes the glasses already hold (a plain copy of
 *  identical bytes), the agreed reading, one keyframe. Nothing new goes on the wire. */
internal fun Shell.probeCacheMiscount() {
    val st = transport.state.value
    val last = atlasLastAcked
    val why = when {
        !ledgerReadable(st) -> "the count is not being read (cached text off or not up, the glasses asleep, or a build or transport that cannot answer)"
        cacheLedger.baseGen == null || cacheLedger.unsure -> "the count has no base yet"
        last == null -> "no atlas message has been acked on this layout this session (draw a character a face has not drawn, then send it again)"
        else -> null
    }
    if (why != null || last == null) { journal.note("probe", "cache=miscount not run — $why"); return }
    cacheLedger.writeAcked(1, atlas = true, nowMs = time.millis())   // as a real ack would: the settle window runs from here
    atlasUnproven.addLast(AtlasWrite(cacheLedger.acked, GlyphAtlas.Acked(last.n, last.writes, resend = false)))
    countStateChanged(st)
    journal.note("probe", "cache=miscount — one atlas ack the glasses never saw is on the ledger (the last acked message, ${last.bytes} B): the count reads one short from here")
    post(Msg.Pump)
}

/**
 * §73: one pump when a paced re-read comes due. The verdicts above only set
 * [ledgerReadNotBeforeMs]; nothing ran when it passed, so on a quiet link the re-read waited
 * for the 5 s idle tick and a strip sat acked and not drawable that long — on glass the
 * first reading after a write is normally short (the bump lands up to a second after the
 * ack). A pace, not a bound: nothing is given up when the delay ends, and a pump that
 * arrives in any other state (silent, a session later) finds nothing to do; a stopped shell is
 * sent none.
 */
internal fun Shell.pumpAfter(ms: Long) {
    scope.launch {
        delay(ms + 20)
        // only to a running shell: a counted message must be delivered, and a stopped shell's
        // queue has no reader (staged records never cross a session, so there is no re-read to make)
        if (running) post(Msg.Pump)
    }
}

/** The placements the next assemble may draw from: every PROVEN record of the focused document at
 *  its nominal position under the document's current displacement (`Slide.offsetPx`), clipped to
 *  the region. Rebuilt on every pump that assembles, never carried across frames. */
internal fun Shell.stagePlacements(): List<Compositor.StagedPlacement> {
    if (stage.records.isEmpty() || stageFailed || settings.pageStaging != "on") return emptyList()
    val v = stagedDoc() ?: return emptyList()
    val key = v.contentKey() ?: return emptyList()
    val region = docRegion(v)
    val lineH = v.lineHeight
    val top = v.model.topLine
    val offset = slides.firstOrNull { it.region == region }?.offsetPx ?: 0
    val out = ArrayList<Compositor.StagedPlacement>()
    for (r in stage.records.values) {
        if (r.state != StagedRecord.State.PROVEN || r.off < 0) continue
        if (r.key.content !== key || r.key.lineH != lineH || r.key.w != region.w) continue
        val y0 = region.y + (r.firstLine - top) * lineH + offset
        val vis = Rect(region.x, y0, r.w, r.h).intersect(region) ?: continue
        if (vis.w <= 0 || vis.h <= 0) continue
        out.add(Compositor.StagedPlacement(vis, r.off / 4, r.w, r.h, region.x, y0, r.pixels))
    }
    return out
}
