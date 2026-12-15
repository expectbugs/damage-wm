// The shell's transitions: a window's opening and closing as motion on the glasses.
// Extensions of `Shell`, cut from Shell.kt by tools/move_functions.py: the state they read and write, the nested
// types and the companion stay in Shell.kt.
package wm.damage.core.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.LinkState
import wm.damage.core.comp.Journal
import wm.damage.core.geom.Rect
import wm.damage.core.text.Face
import wm.damage.core.wire.CfwModes
import wm.damage.core.transport.bind
import wm.damage.core.transport.effects
import wm.damage.core.transport.transitionRegion
import wm.damage.core.transport.TransportEvent
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg
import wm.damage.core.shell.Shell.ScreenKey
import wm.damage.core.shell.Shell.Companion.ATLAS_BUSY

// ------------------------------------------------------------------ build C3, stage DP2: transitions
/** [tier]: the act this key stands before — its effect is picked now, before the handler paints, and the leaving
 *  screen's cells are recorded only when that pick is Encode (one paint into a scratch, [screenRuns]). C3 X3 (decisions
 *  CD (b)): [record] false for an act known to change no screen (it plays no transition: [transitionAct] finds the same
 *  key after it) — the pick is made as always, so the picks' draws stay in step, and nothing is recorded. */
internal fun Shell.screenKey(tier: wm.damage.core.motion.Transitions.Tier? = null, record: Boolean = true): ScreenKey {
    val w = if (mode == Mode.WINDOW) current else null
    return ScreenKey(mode, w?.id, w?.let { if (it === settingsWindow) settingsWindow.listLevel() else it.levelDepth() } ?: 0)
        .also { k ->
            k.bottom = layout.safe.bottom
            k.plane = if (quiet) 0 else contentDepth()
            if (tier != null) transitionPick(tier, k, record)
        }
}

/**
 * C3 X2T item 4 (the review's 5, decisions AQ (4)): the act's pick, made before anything is painted — a random pick
 * among the tier's checked effects (`MOTION.md` §7). An Encode this session cannot play ([encodeUnplayable]) leaves the
 * pick with its reason and the pick is made again; when the pick is Encode the leaving screen is recorded, and only
 * then. Nothing at all below stage 5. C3 X4T item 1 (`C3-V2T-review.md` 1, decisions AT (1)): a text run the notice box
 * covers is not one of the leaving screen's cells — the box is on the panel the out half dims, and a cell would draw
 * the hidden text over it for the out half; the box goes dark with the rest of the picture. (The arriving screen keeps
 * its runs under the box: the box is lifted at the act, so the in half shows that text.)
 */
private fun Shell.transitionPick(tier: wm.damage.core.motion.Transitions.Tier, k: ScreenKey, record: Boolean) {
    val st = transport.state.value
    if (st.transitionRegion == null) return                          // below stage 5: no pick, no recording
    val pool = settings.effectsOf(tier).mapNotNull { wm.damage.core.motion.Transitions.Effect.of(it) }.toMutableList()
    while (pool.isNotEmpty()) {
        val e = pool[transitionRandom.nextInt(pool.size)]
        if (e == wm.damage.core.motion.Transitions.Effect.ENCODE) {
            val why = encodeUnplayable(st)
            if (why != null) { pool.remove(e); k.leftOut += e to why; continue }
            // the box's own rect, not its plane: with Global and the window's Depth both 0 there is no plane map
            val box = notifications.current?.let { notifications.surface.fullRect(it, layout, silent = mode == Mode.SILENT) }
            if (record) k.cells = screenCells(screenRuns().filter { box == null || !it.rect.overlaps(box) }, Rect(0, 0, comp.width, layout.safe.bottom))
        }
        k.pick = e
        return
    }
}

/** Why this session cannot play Encode now (null: it can): a 256 KiB cache with BIND (the stage reserve holds its
 *  lists, the DM spec's D5), cached text on, no atlas chunk queued or in flight (the fonts it reads could move). Read at
 *  the pick (no recording for an Encode that cannot play) and again at the act, on the act's one read of the state. */
private fun Shell.encodeUnplayable(st: LinkState): String? = when {
    st.cacheSize < CfwModes.CACHE2_MAX_RIDERS || !st.bind ->
        "Encode plays on a 256 KiB session with BIND only (this one: ${st.cacheSize / 1024} KiB${if (st.bind) "" else ", no BIND"})"
    atlas == null || cachedText == null -> "cached text is off"
    atlasInFlight != null || atlasQueue.isNotEmpty() || atlasBusyForTest -> ATLAS_BUSY
    else -> null
}

/**
 * An act changed the screen ([before] → now): with ladder stage 5 in force and an effect checked in [tier], the
 * transition is owed — a random pick among the checked, both programs built (refused offline as the glasses would:
 * then the screen lands at once and the note names the half refused), the records laid out in the act's slot of the
 * region (two, taken in turn), a box on screen requeued unread (it returns after). Anywhere else nothing happens: the
 * screen lands at once, as it always has.
 */
internal fun Shell.transitionAct(before: ScreenKey, tier: wm.damage.core.motion.Transitions.Tier, reversed: Boolean) {
    val after = screenKey()
    if (after == before || before.mode == Mode.EXCLUSIVE || after.mode == Mode.EXCLUSIVE) return
    val st = transport.state.value                                   // ONE read for the decision
    val region = st.transitionRegion ?: return                       // below stage 5: today's cut, byte for byte
    if (!st.bind || !st.leaseHeld || glassesSilent || sleep != null || switcher.open) return
    val ids = settings.effectsOf(tier)
    if (ids.isEmpty()) return                                        // None: the screen lands at once
    val k = transitionActs++
    val area = Rect(0, 0, comp.width, maxOf(before.bottom, layout.safe.bottom))
    val at4 = (region.first + (k and 1) * CfwModes.TRANSITION_SLOT) / 4
    val tagOut = TransitionRun.TAG_OUT + (k and 0xFFF)
    val tagIn = TransitionRun.TAG_IN + (k and 0xFFF)
    // C3 X1MX2 item 2 (decisions CB (2)): ONE plane for both halves, the nearer of the two screens' (the hand-over
    // between the halves needs one grid) — the silent clock's 0 both ways. C3 X2MX2 item 2 (decisions CJ (3)): and never
    // behind Global `Depth`, the two bars' plane (an app's own row set further back keeps the rain at Global)
    val plane = minOf(before.plane, after.plane, settings.depth)
    // C3 DM-T (`MOTION.md` §7: a random pick among the checked): an Encode or Matrix whose preconditions this act does not
    // meet leaves the pick, said once with its reason, and the pick is made again among the rest; when nothing checked is
    // left, the tier's defaults play — never a refusal he sees
    // X2T item 4: the pick made before the handler goes first ([transitionPick]); what left it then stays out
    val pool = ids.mapNotNull { wm.damage.core.motion.Transitions.Effect.of(it) }.toMutableList()
    val leftOut = ArrayList<String>()
    for ((e, why) in before.leftOut) if (pool.remove(e)) leftOut += "${e.label} ($why)"
    var next = before.pick
    var run: TransitionRun? = null
    var what = ""
    while (run == null) {
        val effect = next?.takeIf { it in pool }
            ?: if (pool.isNotEmpty()) pool[transitionRandom.nextInt(pool.size)] else wm.damage.core.motion.Transitions.defaultsOf(tier).first()
        next = null
        what = "${tier.word} ${effect.label}${if (reversed) " reversed" else ""}"
        try {
            run = transitionRunOf(st, tier, effect, reversed, area, at4, k, tagOut, tagIn, before, plane)
        } catch (e: wm.damage.core.geom.LintError) {
            // stage A1: and the Batman, whose emblem block is not counted yet
            if ((effect.glyphs || effect.resident) && pool.remove(effect)) { leftOut += "${effect.label} (${e.message})"; continue }
            if (leftOut.isNotEmpty()) journal.note("transition", "left out of this act's pick: ${leftOut.joinToString("; ")}")
            journal.note("transition", "$what is refused offline (${e.message}) — the screen lands at once, as without stage 5")
            return
        }
    }
    if (leftOut.isNotEmpty()) journal.note("transition", "left out of this act's pick: ${leftOut.joinToString("; ")} — $what plays")
    transition?.let { journal.note("transition", "a new act replaces ${it.tier.word}'s (${it.phase}): its PLAY closes what is left of it") }
    // X2T item 3: an Encode run's lists overwrite only the page-staging strips whose bytes they meet; nothing writes the
    // reserve while the run holds ([cacheWritesHeld])
    run.built.listsRange?.let { lists ->
        stagePagesDropUnder(lists)
        // 0.83 integration (K1-4a's slice meets X2T's lists): the notice's programs and capture lie in the reserve's top
        // 16 KiB; lists that reach them overwrite counted programs, so the programs leave the books (as a page strip's
        // record does above) and the notice lane writes them again once the run lets cache writes go
        CfwModes.noticeRegion(st.cacheSize, st.bind)?.takeIf { it.first <= lists.last && lists.first <= it.last }
            ?.let { noticeYield("an Encode transition's cell lists take bytes ${lists.first}..${lists.last}") }
        // stage L: and the held lanes' areas in the reserve's lower 16 KiB, likewise
        CfwModes.musicRegion(st.cacheSize, st.bind)?.takeIf { it.first <= lists.last && lists.first <= it.last }
            ?.let { lanes.yieldSlice("an Encode transition's cell lists take bytes ${lists.first}..${lists.last}") }
    }
    // K1 §9: a box on screen goes back to the queue unread, and returns after the transition
    if (notifications.active) {
        if (notifications.furlingOut) {
            notifications.surface.restoreUnderFinished(comp.composed)?.let { retire(it); comp.damage(it) }
            notifications.abandonFurl()
        } else {
            liftNotificationBox()
            notifications.requeueCurrent()
        }
        boxLifted = false
        stopGrace()
        updatePlanes()
    }
    transition = run
    transitionDeadlineGen++
    journal.note("transition", "owed: ${run.describe()}")
    post(Msg.Pump)
}

/**
 * An act's run for [effect]: both programs built (each refusal names its half), the PLAY and the PLAY-AFTER judged
 * offline. C3 DM-T, Encode and Matrix (the DM spec §3, §4): refused here — and so left out of the act's pick — when an
 * atlas chunk is queued or in flight (the fonts it reads could move), on a session without 256 KiB and BIND (Encode:
 * the stage reserve holds its lists), when a screen's lists do not fit, or when a half passes 80 % of the step budget;
 * their period and frames follow "the length holds, frames give" ([wm.damage.core.motion.Transitions.timingFor]).
 * C3 X1MX2 item 2: [plane] is the act's one plane (the nearer of the two screens' and, since C3 X2MX2, Global `Depth`),
 * which Matrix's rain takes in both halves; the Depth effect keeps Global `Depth` (its push back inside the 16-px budget, bytes as before).
 */
private fun Shell.transitionRunOf(st: LinkState, tier: wm.damage.core.motion.Transitions.Tier, effect: wm.damage.core.motion.Transitions.Effect,
                            reversed: Boolean, area: Rect, at4: Int, k: Int, tagOut: Int, tagIn: Int, before: ScreenKey, plane: Int): TransitionRun {
    val fx = wm.damage.core.motion.Motion.effects(wm.damage.core.wire.DamageMsg.Caps(st.damageContract, st.damageFeatures), st.flagsInForce)
    val glyphs = if (!effect.glyphs) null else {
        if (atlasInFlight != null || atlasQueue.isNotEmpty() || atlasBusyForTest) throw wm.damage.core.geom.LintError(ATLAS_BUSY)
        if (effect == wm.damage.core.motion.Transitions.Effect.MATRIX) wm.damage.core.motion.Transitions.Glyphs(rain = rainFace())
        else {
            encodeUnplayable(st)?.let { throw wm.damage.core.geom.LintError(it) }
            // X2T item 4: recorded only when Encode was the pick made before the handler (the arriving screen is not
            // recorded for an Encode that cannot play)
            val leaving = before.cells ?: throw wm.damage.core.geom.LintError("Encode: the leaving screen was not recorded (Encode was not this act's first pick, " +
                "or the act was taken for one that changes no screen)")
            val arriving = screenCells(screenRuns(), Rect(0, 0, comp.width, layout.safe.bottom))
            // X2T item 3: the lists go where they meet the fewest bytes of page staging's strips
            val reserve = CfwModes.stageReserve(st.cacheSize, st.bind)
            val res = (st.cacheSize - reserve) until st.cacheSize
            val at = encodeListsAt(res, wm.damage.core.motion.CellLists.bytes(leaving) + wm.damage.core.motion.CellLists.bytes(arriving))
            wm.damage.core.motion.Transitions.Glyphs(leaving = leaving, arriving = arriving, reserveAt4 = at / 4, reserveRoom = res.last + 1 - at)
        }
    }
    val timing = wm.damage.core.motion.Transitions.timingFor(effect, settings.lengthOf(tier), settings.framesOf(tier), area, glyphs?.cells ?: 0)
    val emblem = if (effect.resident) emblemSource(st) else null           // stage A1: counted this session, or left out
    val b = wm.damage.core.motion.Transitions.build(fx, effect, reversed, area, timing, at4, CfwModes.TRANSITION_SLOT,
        settings.depth, seed = k and 0xFFFF, glyphs = glyphs, plane = plane, emblem = emblem)
    if (effect.glyphs && (!b.withinShare || maxOf(b.outCost, b.inCost) * 100 > wm.damage.core.motion.Motion.BUDGET_CAP * transitionShareForTest))
        throw wm.damage.core.geom.LintError("a half costs ${maxOf(b.outCost, b.inCost)} u, past " +
            "${minOf(wm.damage.core.motion.Transitions.SHARE_MAX_PERCENT, transitionShareForTest)} % of the step budget's cap")
    // C3 X3 (decisions CD (a)): both halves' C as the plan keeps them (worked out once an act)
    val out = try { wm.damage.core.motion.Motion.play(b.out, TransitionRun.OUT_SLOT, timing.period, tagOut, 0, IntArray(4), cost = b.outCost) }
        catch (e: wm.damage.core.geom.LintError) { throw wm.damage.core.geom.LintError("the out half's PLAY: ${e.message}") }
    // the step budget (§7.12): the in half waits on the out half, which may still be drawing
    val inn = try {
        wm.damage.core.motion.Motion.playAfter(b.inn, TransitionRun.IN_SLOT, timing.period, tagIn, TransitionRun.OUT_SLOT,
            IntArray(4), listOf(wm.damage.core.motion.Motion.Drawing(b.outCost)), 0, cost = b.inCost)
    } catch (e: wm.damage.core.geom.LintError) { throw wm.damage.core.geom.LintError("the in half's PLAY-AFTER: ${e.message}") }
    // Encode: the out half's lists ride the records' write (one message). X2T item 2 (the review's 2, decisions AQ (2)):
    // the in half's ride it too when the three fit one compressed message (the list within mode 25's inflate); past
    // that they go after the out PLAY, above the out lists, as before. No new wait either way. C3 X4T item 2
    // (`C3-V2T-review.md` 2, decisions AT (2)): and only when the transport says a write submitted now goes deflated —
    // ZWRITE in force, mode 25 not withdrawn this session ([Transport.nextListDeflates]); a raw combined message ahead
    // of the out PLAY is worse than the separate writes
    val outAndRecords = listOfNotNull(CfwModes.CacheWrite2(at4, b.blob), b.outLists?.let { CfwModes.CacheWrite2(it.at4, it.bytes) })
    val inWrite = b.inLists?.let { CfwModes.CacheWrite2(it.at4, it.bytes) }
    val together = inWrite?.let { CfwModes.cacheUpdate2(outAndRecords + it, st.cacheSize) }
        ?.takeIf { it.size - 1 <= CfwModes.ZWRITE_MAX && transport.nextListDeflates() }
    return TransitionRun(tier, b, together ?: CfwModes.cacheUpdate2(outAndRecords, st.cacheSize), out, inn, tagOut, tagIn, time.millis(),
        listWrite = if (together != null) null else inWrite?.let { CfwModes.cacheUpdate2(listOf(it), st.cacheSize) })
}

/** Matrix's face: of the faces the glasses hold, the one that packs the most of A–Z a–z 0–9 (the DM spec §3); a tie
 *  goes to the first in [atlasFaceOrder]. */
private fun Shell.rainFace(): wm.damage.core.motion.CellLists.Face? {
    val ct = cachedText ?: return null
    val a = atlas ?: return null
    return ct.live.sortedWith(atlasFaceOrder).filter { a.isAcked(it) }.mapNotNull { s -> a.entry(s)?.let { s to it } }
        .maxByOrNull { (_, e) -> wm.damage.core.motion.CellLists.ALNUM.count { e.packs(it.toChar()) } }
        ?.let { (s, e) -> wm.damage.core.motion.CellLists.face(s, e) }?.takeIf { it.alphabet.isNotEmpty() }
}

/** C3 DM-T, the DM spec's D6: no other cache write while an Encode or Matrix run is in hand — their read range runs from
 *  the atlas's fonts to their records (Encode's to its lists in the stage reserve, above Main's region), and a write
 *  that meets it closes the half on the glasses. The five writers read it ([pumpAtlas], [pumpListBind],
 *  [pumpStagePiece], [pumpStage], and K1-4a's [pumpNoticeStage] since the 0.83 integration); every end of a run goes through [transitionEnd] or a new act, each posting a pump.
 *  C3 X2T item 1 (the review's 1, decisions AQ (1)): and for one in-half period past RIGHT's in-half body of such a run
 *  ([glyphHoldUntilMs]) — LEFT reports nothing, and a write released in the pump that sends the CLOSE could reach LEFT
 *  before its in half has landed there (a close by a cache write, §7.3); the period's end posts a pump. */
internal fun Shell.cacheWritesHeld(): Boolean = transition?.holdsCache == true || time.millis() < glyphHoldUntilMs

/** C3 X2T item 3 (the review's 3, decisions AQ (3)): where an Encode act's lists of [need] bytes go in the stage reserve
 *  [res] — the 4-aligned start whose span meets the fewest bytes of page staging's strips (a strip met is counted
 *  whole: it is written again whole), the lowest on a tie; the candidates are the reserve's start and the end of each
 *  strip. */
private fun Shell.encodeListsAt(res: IntRange, need: Int): Int {
    val strips = stage.records.values.filter { it.key !is RegionStageKey && it.off >= 0 && it.off in res }
    fun met(at: Int) = strips.filter { it.off < at + need && at < it.off + it.size4 }.sumOf { it.size4 }
    return (listOf(res.first) + strips.map { it.off + it.size4 }).filter { it % 4 == 0 && it + need <= res.last + 1 }
        .distinct().sorted().minByOrNull { met(it) } ?: res.first
}

/** X2T item 3: an Encode act's lists, laid over [lists] (bytes), drop the page-staging strips whose bytes they meet —
 *  staged again when their document is in front and idle; every other strip stays proven and drawable (nothing
 *  writes the reserve while the run holds, [cacheWritesHeld]). */
internal fun Shell.stagePagesDropUnder(lists: IntRange, why: String = "an Encode transition's cell lists take bytes ${lists.first}..${lists.last}") {
    val met = stage.records.values.filter { it.key !is RegionStageKey && it.off >= 0 && it.off <= lists.last && lists.first < it.off + it.size4 }
    if (met.isEmpty()) return
    val from = met.minOf { it.off }
    for (r in met) stage.remove(r)
    stage.ring?.rewind(from)                        // written back where they lay once the document is idle in front
    comp.placements = emptyList()                   // rebuilt from the registry at the next assemble
    stageRecount()
    journal.note("stage", "dropped ${met.size} record(s) — $why (${met.joinToString { it.key.toString() }})")
}

/** The pump's first step for an owed transition: the records' write (one mode-19 message, this shell's tag), then
 *  alone the rules' CLEARs (the cover), the out half's PLAY and the rest of their tail (the tap's answer). Not with
 *  stage 5, BIND or the lease gone since the act, or a keyframe owed (it would end every instance): then nothing of it
 *  goes and the frame lands as a cut. */
internal suspend fun Shell.transitionFirst(st: LinkState, localOn: Boolean, now: Long) {
    if (transitionCloses.isNotEmpty()) {
        val c = transitionCloses; transitionCloses = emptyList()
        val id = submitLocalOnly(c, "TRANSITION")
        journal.note("transition", "${c.size} CLOSE(s) sent alone as flush ${id ?: "(not submitted)"}")
    }
    val tr = transition ?: return
    if (tr.phase != TransitionRun.Phase.OWED) return
    // the review's finding 1 (AW.3's own form): every act is a whole-panel change, so the out PLAY's close pass ends every
    // instance in its area — an adopted motion whose cells the compositor holds included; when the run is not sent, its
    // reason ends the instance itself (a keyframe, a lease release, the CLOSE-all before a disarm, a new session).
    // Nothing is left to wait for, and those cells go with the arriving frame
    val cut = comp.cutDeferral()
    if (!st.effects || !st.bind || !st.leaseHeld || comp.needsKeyframe || st.transitionRegion?.let { r -> tr.built.at4 * 4 in r } != true) {
        transitionEnd("not sent: stage 5, BIND or the lease is no longer in force, a keyframe is owed, or the session changed — the screen lands at once")
        return
    }
    tr.writeId = try {
        submitCacheWrite(DisplayOp.CacheWrite2(tr.write), "TRANSITION", atlas = false)
    } catch (e: Exception) {
        transitionEnd("its records could not be submitted (${e.message}) — the screen lands at once")
        return
    }
    val tail = if (localOn) local.tail(localRow(), now, emptySet(), frame = false) else emptyList()
    val clears = tail.takeWhile { it.size == 3 && it[0].toInt() == CfwModes.BIND_MODE && it[1].toInt() == CfwModes.BIND_CLEAR }
    tr.outId = submitLocalOnly(clears + listOf(tr.playOut) + tail.drop(clears.size), "TRANSITION")
    tr.phase = TransitionRun.Phase.FRAME
    tr.outSentAtMs = now
    // C3 DM-T, Encode: the in half's lists after the out PLAY, above the out lists (they meet no range the out half
    // reads), ahead of the frame and the PLAY-AFTER in stream order
    tr.listWrite?.let { lw ->
        tr.listId = try {
            submitCacheWrite(DisplayOp.CacheWrite2(lw), "TRANSITION", atlas = false)
        } catch (e: Exception) {
            transitionEnd("its in half's lists could not be submitted (${e.message})", close = true)
            return
        }
    }
    tr.outId?.let { id ->
        // the out PLAY is what he sees first: journaled as the gesture's first flush (`in`, the wait for a slot), so
        // `tools/journal_report.py`'s WAIT column prices it; the frame under it no longer counts as the first
        journal.flushSubmitted(id, comp.epoch, emptyList(), "TRANSITION+${tr.tier.word.lowercase()}", st.transportName, Journal.Timing(
            input = (if (pumpPriority || inputAwaitsSlot) 1 else 0).also { inputAwaitsSlot = false },
            inWaitMs = (if (pumpPriority || inputWaitSince >= 0) (if (inputWaitSince >= 0) time.millis() - inputWaitSince else 0L)
                else -1L).also { inputWaitSince = -1L },
            win = current?.id ?: "", mode = mode.name))
        if (pumpPriority) inputFlushPending = false
    }
    journal.note("transition", "out half sent: the records' write as flush ${tr.writeId} (${tr.write.size} B raw; its size on the wire is noted at its ack), then the out PLAY as flush ${tr.outId} " +
        "(${clears.size} CLEAR(s), the PLAY, ${tail.size - clears.size} answer(s)) — the act's first visible image — ${now - tr.actAtMs} ms after the act" +
        if (cut) "; the cells held behind an adopted motion go with the frame" else "")
}

/** A frame flush was submitted while a transition is in hand ([keyframe]: it ends every instance on the glasses;
 *  [carried]: it carried the PLAY-AFTER). A flush in the in half — his input, a repaint, a chrome tick — is held by both
 *  owners and ends nothing: it shows at the in half's next step or at LAND (§7.11). */
internal fun Shell.transitionSubmitted(id: Long, keyframe: Boolean, carried: Boolean) {
    val tr = transition ?: return
    when {
        keyframe && tr.phase != TransitionRun.Phase.OWED -> transitionEnd("a keyframe went: it ends every instance, the frame shows whole")
        carried -> { tr.phase = TransitionRun.Phase.IN; tr.inId = id; tr.inSentAtMs = time.millis()
            journal.note("transition", "in half's PLAY-AFTER rides flush $id, ${tr.inSentAtMs - tr.outSentAtMs} ms after the out half's") }
    }
}

/** The arriving frame drew nothing more and no flush carried the in half: its PLAY-AFTER goes alone. */
internal suspend fun Shell.transitionAlone() {
    val tr = transition ?: return
    if (tr.phase != TransitionRun.Phase.FRAME || transitionHoldInHalfForTest || comp.hasPending || comp.needsKeyframe) return
    val id = submitLocalOnly(listOf(tr.playAfter), "TRANSITION") ?: return transitionEnd("its PLAY-AFTER could not be submitted", close = true)
    transitionSubmitted(id, keyframe = false, carried = true)
}

internal fun Shell.transitionFlushDone(ev: TransportEvent.FlushDone) {
    // the records' and lists' writes are the ledger's whether or not their act is still in hand: booked at their send
    // ([submitCacheWrite]) and counted at [completeFlush] (X6T)
    val tr = transition ?: return
    val inFrame = tr.phase == TransitionRun.Phase.FRAME || tr.phase == TransitionRun.Phase.IN
    when (ev.id) {
        // C3 X4T item 5 (`C3-V2T-review.md` 6): the wire's size beside the raw list's — the transport deflates it as mode
        // 25 when it can, so the submit's note (the raw size) is not what the link carried
        tr.writeId -> if (!ev.ok) transitionEnd("its records' write failed (${ev.error})", close = true)
            else journal.note("transition", "the records' write (flush ${ev.id}) took ${ev.bytes} B on the wire (${tr.write.size} B raw)")
        tr.listId -> if (!ev.ok) transitionEnd("its in half's lists' write failed (${ev.error})", close = true)
            else journal.note("transition", "the in half's lists' write (flush ${ev.id}) took ${ev.bytes} B on the wire (${tr.listWrite?.size} B raw)")
        // the deadline is armed at whichever of the two acks comes second (the review's finding 4: from the out PLAY's
        // ack, not its submit, so a busy link cannot make it fall inside the in half)
        tr.outId -> if (!ev.ok) transitionEnd("its out half's flush failed (${ev.error})", close = true)
            else { tr.outDoneAtMs = time.millis(); transitionDeadlineArm(tr) }
        tr.inId -> if (!ev.ok) transitionEnd("the flush carrying its PLAY-AFTER failed (${ev.error})", close = true)
            else { tr.inDoneAtMs = time.millis(); transitionDeadlineArm(tr) }
        else -> if (!ev.ok && inFrame && ev.id in inflightFlushes) transitionEnd("a flush written under it failed (${ev.error}) — its repaint goes now", close = true)
    }
}

/** §7.11: with no in-half body by the in half's nominal end plus its allowance ([TransitionRun.deadlineMs]), the phone
 *  CLOSEs both slots — the one rule that ends a waiter, so no pose is held until he acts. Pacing on the loop, never a
 *  wait on a send. C3 TR1: armed again at each fact that moves the end (each ack, RIGHT's out-half body); each arm
 *  supersedes the one before. */
private fun Shell.transitionDeadlineArm(tr: TransitionRun) {
    val at = tr.deadlineMs() ?: return
    val gen = ++transitionDeadlineGen
    val from = if (tr.outBodyAtMs != 0L) "RIGHT's out-half body plus ${tr.steps} periods and ${TransitionRun.BODY_ALLOWANCE_MS} ms"
        else "its acks plus one period and ${TransitionRun.ACKS_ALLOWANCE_MS} ms (no out-half body yet)"
    scope.launch {
        delay(maxOf(1L, at - time.millis()))
        if (running) post(Msg.Run(dropped = {}) {
            if (transition === tr && gen == transitionDeadlineGen)
                transitionEnd("no in-half body by its nominal end from $from — both slots are CLOSEd, the frame shows whole", close = true)
        })
    }
}

/** RIGHT's notify-114 bodies: the in half's outcome-0 body ends the transition, and the phone CLOSEs the out half's
 *  slot (empty on RIGHT; it ends an owner LEFT kept after losing the in half). A body of an earlier act's in half (a
 *  newer act PLAYed slot 2 since) is not this run's and CLOSEs nothing (§7.11, B'3). */
internal fun Shell.transitionBody(ev: TransportEvent.LocalBody) {
    val tr = transition ?: return
    // C3 TR1: RIGHT's out half drew its last step — the in half's nominal end is measured from here (the backstop moves)
    if (ev.slot == TransitionRun.OUT_SLOT && ev.tag == tr.tagOut && ev.outcome == wm.damage.core.wire.DamageMsg.OUTCOME_DREW &&
        tr.outBodyAtMs == 0L) {
        tr.outBodyAtMs = time.millis()
        transitionDeadlineArm(tr)
        return
    }
    if (ev.slot != TransitionRun.IN_SLOT || ev.tag != tr.tagIn || transitionBodyLostForTest) return
    when (ev.outcome) {
        wm.damage.core.wire.DamageMsg.OUTCOME_DREW -> {
            journal.note("transition", "in half's last step drawn on RIGHT (${ev.drawn ?: "?"} drawn, ${ev.folded ?: "?"} folded), " +
                "${time.millis() - tr.actAtMs} ms after the act")
            transitionsWhole++
            transitionsWholeBy.merge(tr.built.effect.id, 1, Int::plus)
            transitionEnd(null, closeOut = true)
        }
        // the second review pass's finding 2: a refusal whose body comes before its flush's failed ack closes both
        // slots here, as the ack would (the out half, done and owning, holds its far pose until something ends it);
        // a closed in half (outcome 1) met both boxes in its close pass
        else -> transitionEnd("its in half ended on RIGHT with outcome ${ev.outcome}${ev.reason?.let { " (reason $it)" } ?: ""}",
            close = ev.outcome == wm.damage.core.wire.DamageMsg.OUTCOME_REFUSED)
    }
}

/** The transition ends: [why] said (null: it ran whole), [close] both slots or [closeOut] the out half's in one flush
 *  of their own, the writes that waited and the queued notices let go. */
internal fun Shell.transitionEnd(why: String?, close: Boolean = false, closeOut: Boolean = false) {
    val tr = transition ?: return
    transition = null
    transitionDeadlineGen++
    if (why != null) journal.note("transition", "${tr.tier.word} ${tr.built.effect.label} ended in ${tr.phase}: $why")
    // X2T item 1: RIGHT's in-half body of a glyph run holds the other cache writes one in-half period more (LEFT may
    // land later and reports nothing); its end is asked back as a pump. Every other end releases the run's hold here
    // (a period an earlier body set lapses by itself, its pump already asked).
    if (why == null && tr.holdsCache) {
        val p = Math.ceil(tr.built.timing.period * 1000.0 / 1024).toLong()
        glyphHoldUntilMs = maxOf(glyphHoldUntilMs, time.millis() + p)
        glyphHoldPumpOwed = true
        pumpAfter(p)
    }
    val owners = tr.phase == TransitionRun.Phase.FRAME || tr.phase == TransitionRun.Phase.IN
    val closes = when {
        !owners || glassesSilent -> emptyList()
        close -> listOf(CfwModes.motionClose(TransitionRun.OUT_SLOT), CfwModes.motionClose(TransitionRun.IN_SLOT))
        closeOut -> listOf(CfwModes.motionClose(TransitionRun.OUT_SLOT))
        else -> emptyList()
    }
    transitionCloses = transitionCloses + closes
    // the notices that waited behind it (not behind the wheel, a menu or the keyboard, which keep them)
    if (!stack.open && notifications.showNextIfIdle()) {
        updatePlanes(); paintNotification()
        if (quiet) scheduleSilentDismiss() else scheduleGrace()
    }
    post(Msg.Pump)
}
