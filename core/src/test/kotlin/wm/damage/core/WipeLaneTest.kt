package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.motion.Motion
import wm.damage.core.shell.WindowLanes
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.windows.music.LyricsSync
import wm.damage.core.windows.music.MusicMotion
import wm.damage.core.windows.music.WipeRehearsal

/**
 * Music stage W (MUS-spec §3, D54): the lyric Wipe's planner ([MusicMotion.wipePieces], [MusicMotion.wipeLanes]) and what the
 * lanes' kernel gained for it, against the firmware model on a virtual clock ([LaneRig]) — made-up lines, no font, no player.
 */
class WipeLaneTest {
    private val stepMs = 34 * 1000.0 / 1024.0
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xDFF), LaneRig.FLAGS)
    private val region = CfwModes.musicRegion(CfwModes.CACHE2_MAX_RIDERS, true)!!
    private val bar = MusicMotion.BarLane(LaneRig.MM_BAR, 12, 1, 200_000L)
    private fun lines(vararg t: Long) = t.map { LyricsSync.Line(it, "") }
    private fun pieces(l: List<LyricsSync.Line>, h: Long, room: (List<MusicMotion.WipePiece>) -> Boolean = { true }) =
        MusicMotion.wipePieces(l, h, stepMs, room).map { Triple(it.i, it.n, it.from) }
    /** Steps between two places. */
    private fun st(ms: Long) = Math.round(ms / stepMs).toInt()

    /** A line's row with [bytes] of noise (about the record's size), full-height and to the right edge. */
    private fun lane(l: List<LyricsSync.Line>, bytes: (Int) -> Int) = MusicMotion.LineLane("t", Rect(16, 224, 608, 26), l) { i ->
        Gray8(608, 26).also { g -> val r = java.util.Random(i.toLong())
            if (i >= 0) { g.fillRect(Rect(0, 2, 608, 20), Level.of(12)); repeat(bytes(i) / 2) { g.pix[r.nextInt(g.pix.size)] = Level.of(1 + r.nextInt(14)).toByte() } } }
    }

    /** Whole lines, each changed on the step nearest its stamp counted from the stretch's start; the 8-s cap, then it stands;
     *  a line that stands is cut where 255 steps end, never leaving a short rest; the last line wipes 8 s and stands. */
    @Test
    fun aStretchIsWholeLinesAndTheirChangesFollowTheStamps() {
        val l = lines(0, 3_000, 5_000, 20_000)
        assertEquals(listOf(Triple(0, st(3_000), 0), Triple(1, st(5_000) - st(3_000), 0)), pieces(l, 0), "two whole lines; the third's 8 s do not fit the 255 steps")
        assertEquals(listOf(Triple(2, st(8_000), 0), Triple(2, 255 - st(8_000), 4096)), pieces(l, 5_000), "8 s of wipe, then it stands")
        val rest = 20_000L - 5_000 - Math.round(255 * stepMs)
        assertEquals(Triple(2, st(rest), 4096), pieces(l, 20_000 - rest).first(), "the rest of its time")
        assertEquals(listOf(Triple(3, st(8_000), 0), Triple(3, 255 - st(8_000), 4096)), pieces(l, 20_000), "the last line: the 8-s cap (D54 item 3)")
        assertEquals(listOf(Triple(3, 255, 4096)), pieces(l, 60_000), "long after it")
        // a rest of 10 steps after 255: this stretch is cut so that the next has its 30
        assertEquals(listOf(Triple(0, 235, 4096)), pieces(lines(0, 100_000), 100_000 - Math.round(265 * stepMs)), "no stretch of 10 steps is left")
        // before the first line: nothing sung, held until it
        assertEquals(listOf(Triple(-1, st(2_000), 4096), Triple(0, st(3_000) - st(2_000), 0)), pieces(lines(0, 1_000, 60_000), -2_000).take(2))
        // many short lines: five at most, and no error adds up
        val many = (0 until 40).map { LyricsSync.Line(it * 510L, "") }
        val p = pieces(many, 0)
        assertEquals(5, p.size); assertEquals(st(5 * 510L), p.sumOf { it.second }, "the sum is the stamp's own step")
        // two lines at one stamp: the later shows
        assertEquals(1, pieces(lines(0, 0, 2_000), 0)[0].first)
    }

    /** MUS-V1aF (b7; D204 ruling 2): where the room holds no whole standing part, the part that stands is cut shorter — to
     *  [WIPE_MIN_STEPS] at the least — and the stretch ends there; below that the stretch ends with the wipe. */
    @Test
    fun aStandingPartIsCutShorterToTheRoomAndNeverBelowThirtySteps() {
        val l = lines(0, 100_000)
        val wipe = Triple(0, st(1_000), Math.round(4096 * 7_000.0 / 8_000).toInt())
        assertEquals(listOf(wipe, Triple(0, 255 - st(1_000), 4096)), pieces(l, 7_000), "room for all: the rest of the 255 steps stands")
        assertEquals(listOf(wipe, Triple(0, 100 - st(1_000), 4096)), pieces(l, 7_000) { ps -> ps.sumOf { it.n } <= 100 }, "room for 100 steps: it stands to the 100th")
        assertEquals(listOf(wipe), pieces(l, 7_000) { ps -> ps.sumOf { it.n } <= st(1_000) + 29 }, "room for less than 30 standing steps: the stretch ends with the wipe")
    }

    /** Mid-line (D54 item 7): what was sung is bright at once and the rest takes the time left; within 100 ms of a stamp the
     *  line is at its start. */
    @Test
    fun aStretchFromTheMiddleOfALineStartsItPartSung() {
        val l = lines(0, 4_000, 60_000)
        val p = pieces(l, 1_000)
        assertEquals(Triple(0, st(3_000), 1_024), p[0], "a quarter sung")
        assertEquals(Triple(0, st(3_920), 0), pieces(l, 80)[0], "80 ms past the stamp: the start")
        assertEquals(1, pieces(l, 3_950)[0].first, "50 ms before a stamp: the next line")
    }

    /** What a stretch's area holds: as many whole lines as their records and tables have room for, at least one; a line that
     *  fits no area gives no plan (not a strike), and the window is told before ([MusicMotion.LineLane.fits]). Every program is
     *  inside its declared bytes and the firmware's step budget at 80 %. */
    @Test
    fun anAreaHoldsWholeLinesWhileTheirRecordsFit() {
        val l = (0 until 10).map { LyricsSync.Line(it * 2_000L, "") }
        for (b in listOf(bar, null)) for (bytes in listOf(300, 1_400, 3_000)) {
            val line = lane(l) { bytes }
            val spec = MusicMotion.wipeLanes("k", line, b) { it }
            val (plan, blob) = WindowLanes.area(spec, region.first, 8, fx, 0, stepMs)
            val room = WindowLanes.tableRoom(spec.statics, emptyMap(), spec.programBytes)
            fun need(n: Int) = (0 until n).sumOf { (line.pic(it).record.size + 3) / 4 * 4 + 124 }          // a 60-step line's table: 122 B
            assertEquals((1..4).last { need(it) <= room }, plan.pictures.size, "records of ${line.pic(0).record.size} B: the lines there is room for (four are 8 s)")
            val cost = plan.program.cost(plan.p)
            println("WipeLaneTest: records of ${line.pic(0).record.size} B${if (b != null) " with the bar" else ""}: ${plan.pictures.size} line(s) a stretch, the area ${blob.size} B of ${WindowLanes.AREA_BYTES} (made-up pictures, modeled), program ${plan.program.bytes.size} of ${spec.programBytes} B, T ${plan.program.T}, cost $cost of ${Motion.BUDGET_CAP}")
            assertTrue(cost <= Motion.BUDGET_CAP * 8 / 10, "a step's cost $cost is at most 80 % of the cap")
        }
        val fat = lane(l) { if (it == 1) 20_000 else 600 }
        val spec = MusicMotion.wipeLanes("k", fat, bar) { it }
        assertEquals(1, WindowLanes.area(spec, region.first, 8, fx, 0, stepMs).first.pictures.size, "the stretch ends before the line that does not fit")
        assertNull(WindowLanes.stretch(spec, region.first, 8, fx, 2_000, stepMs), "none can be planned there")
        assertTrue(fat.fits(0, bar) && !fat.fits(2_100, bar) && fat.fits(4_100, bar), "the window's own question")
    }

    /** The same stretch asked again a few ms off gives the same bytes (its area is written once), a first stretch waits for
     *  the place it was laid for, and one missed is laid again with twice the lead. */
    @Test
    fun aStretchAskedAgainHasTheSameBytesAndAFirstOneWaitsForItsPlace() {
        val line = lane((0 until 10).map { LyricsSync.Line(it * 2_000L, "") }) { 600 }
        var zero = 0L
        val spec = MusicMotion.wipeLanes("k", line, bar) { it - zero }
        fun ask(at: Long, first: Boolean) = assertNotNull(WindowLanes.stretch(spec, region.first, 8, fx, at, stepMs, first))
        val (p0, b0) = ask(1_000, true)
        assertEquals(1_000 + MusicMotion.WIPE_LEAD_MS - WindowLanes.SEND_MS, p0.notBefore, "laid a lead ahead: its PLAY goes a send before that place")
        val (p1, b1) = ask(1_340, true)
        assertContentEquals(b0, b1, "asked again while its area is written"); assertEquals(p0.notBefore, p1.notBefore, "and for the same moment")
        assertContentEquals(b0, ask(1_600 + MusicMotion.WIPE_KEEP_MS, true).second, "a little late still goes")
        val (late, _) = ask(1_601 + MusicMotion.WIPE_KEEP_MS, true)
        assertEquals(1_601 + MusicMotion.WIPE_KEEP_MS + 2 * MusicMotion.WIPE_LEAD_MS - WindowLanes.SEND_MS, late.notBefore, "missed: laid again, twice as far ahead")
        val (n0, c0) = ask(4_000, false); assertEquals(0L, n0.notBefore, "a next stretch's PLAY-AFTER has the engine's own start")
        zero = 30; assertContentEquals(c0, ask(4_000, false).second, "30 ms of the place's rounding: the same bytes")
        zero = -70; assertTrue(!c0.contentEquals(ask(4_000, false).second), "70 ms: planned again")
    }

    /** The chain on the model over a minute and a half of lines, with the bar and without: at every 50 ms both lenses show the
     *  line heard then, bright as far as it is sung (`WipeRehearsal.miss`); each stretch written once, drawn whole, the areas'
     *  ring never met, and no end but those a line shorter than a link allows. */
    @Test
    fun theGlassesShowTheLineHeardAsFarAsItIsSung() {
        for (joined in listOf(true, false)) {
            val song = ArrayList<Pair<Long, Int>>(); var t = 400L
            for ((k, d) in listOf(2_400L, 3_100, 1_500, 4_200, 12_000, 900, 1_100, 2_600, 5_000, 1_300, 1_200, 1_400, 9_500, 3_000, 2_000, 700, 2_900, 3_300, 8_100, 2_500, 2_500, 2_500).withIndex()) { song += t to (if (k == 8) 0 else 1 + k % 4); t += d }
            val r = LaneRig(41, 34, 120, fixed = true, wipe = true, joined = joined, song = song)
            r.pump()
            while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
            r.runUntil(r.nowMs + 100)
            val from = r.nowMs; val miss = ArrayList<String>(); var seen = 0
            while (r.nowMs < from + 90_000) { r.runUntil(r.nowMs + 50); seen++; r.wipeMiss()?.let { if (r.lanes.open) miss += "[${r.nowMs}] $it" } }
            assertEquals(emptyList(), miss.take(5), "${miss.size} of $seen samples (joined $joined) — ${r.notes.takeLast(6)}")
            assertEquals(emptyList(), r.notes.filter { "ends" in it }, "one chain over the minute and a half")
            assertTrue(r.areasWritten().size <= r.sent.size + 1, "an area a stretch at most (the same bytes are not written again): ${r.areasWritten().size} writes, ${r.sent.size} stretches")
            assertEquals(emptyList(), r.ringMeets)
            val drew = r.bodies.filter { it[1] and 0xF000 == WindowLanes.TAG && it[2] == 0 }
            assertTrue(drew.size >= 10, "RIGHT said ${drew.size} stretches drew")
            for (b in drew) assertEquals(r.tagT[b[1]], b[3] + b[4], "drawn + folded = T for tag 0x%04x".format(b[1]))
            if (joined) for (a in Arm.entries) assertNotNull(r.sim.motionTagIn(a, 0) ?: r.sim.motionTagIn(a, 1), "open on $a")
        }
    }

    /** Music Mode's own case: a line's record fills an area (one line a stretch) and many lines are short, on a link whose area
     *  write is proven 400 ms late — the next stretch is written and sent early enough ([LaneSpec.ahead]) that one chain holds. */
    @Test
    fun shortLinesWithARecordAnAreaKeepOneChain() {
        val song = ArrayList<Pair<Long, Int>>(); var t = 400L
        for (k in 0 until 40) { song += t to 40; t += listOf(2_400L, 1_000, 1_300, 900, 2_200, 1_100)[k % 6] }
        val r = LaneRig(43, 34, 120, fixed = true, wipe = true, joined = true, song = song)
        r.proofExtra = 400
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 10_000) r.runUntil(r.nowMs + 10)
        r.runUntil(r.nowMs + 100)
        val from = r.nowMs; val miss = ArrayList<String>()
        while (r.nowMs < from + 40_000) { r.runUntil(r.nowMs + 50); r.wipeMiss()?.let { miss += "[${r.nowMs}] $it" } }
        println("WipeLaneTest: lines of 0.9-2.4 s, records of ${r.line.pic(0).record.size} B: ${r.sent.size} stretches in ${(r.nowMs - from) / 1000} s, area writes ${r.writeBytes.take(6).joinToString { "${it[0]} B (${it[1]} B deflated)" }} (modeled)")
        assertEquals(emptyList(), r.notes.filter { "ends" in it }, "one chain")
        assertEquals(emptyList(), miss.take(5), "${miss.size} samples — ${r.notes.takeLast(6)}")
    }

    /** The next stretch cannot be there in time (its area's proof held past the two stretches the lenses have by then): the
     *  chain ends as soon as that is known, so no finished line is held; the next starts again, and the lead doubles until one is in time. */
    @Test
    fun aSlowLinkEndsTheChainAndAnotherStarts() {
        val r = LaneRig(42, 34, 120, fixed = true, wipe = true, joined = true, song = (0 until 60).map { it * 2_300L to 2 })
        r.pump(); r.runUntil(r.nowMs + 3_000)
        assertTrue(r.lanes.open, "running: ${r.notes}")
        r.proofExtra = 30_000
        r.runUntil(r.nowMs + 32_000)
        assertTrue(r.notes.any { "its next stretch was not ready" in it }, "ended for it: ${r.notes}")
        r.proofExtra = 900                                    // longer than the first lead: the doubled one is in time
        r.runUntil(r.nowMs + 45_000)
        assertTrue(r.lanes.open && r.lanes.off == null, "running again: ${r.notes.takeLast(8)}")
    }

    // ------------------------------------------------------------------------------------------------ stage WF: the fix stage
    /** Runs [r] until its first message has been answered and its Wipe shows (or 10 s have gone), then samples the row each 50 ms for
     *  [ms]: what was wrong, with its time. */
    private fun sampled(r: LaneRig, ms: Long): List<String> {
        val out = ArrayList<String>()
        val until = r.nowMs + ms
        while (r.nowMs < until) { r.runUntil(r.nowMs + 50); if (r.wipeShown()) r.wipeMiss()?.let { out += "[${r.nowMs}] $it" } }
        return out
    }

    /** Review b 1: a first stretch is laid for one place. Its PLAY held 400 ms behind another flush would show its words that late
     *  for up to 8.5 s: the chain ends as soon as the answer says so, and the next first stretch shows them at the right place.
     *  Held 100 ms, it plays; the PLAY's journal line says how late it landed either way. */
    @Test
    fun aFirstPlayThatLandsLateEndsTheChainAndTheNextShowsTheWordsInTheirPlace() {
        val miss = ArrayList<String>()
        for ((held, late) in listOf(100L to false, 400L to true)) {
            val r = LaneRig(44, 34, 120, fixed = true, wipe = true, joined = true, song = (0 until 40).map { it * 2_300L to 2 })
            r.upExtraNext = held
            r.pump()
            while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
            r.runUntil(r.lastUp + 60)                          // landed and answered
            if (r.notes.none { "its PLAY landed" in it }) miss += "held $held ms: the journal does not say how late the PLAY landed: ${r.notes.takeLast(3)}"
            if (r.notes.count { "the chain ends after 1 stretch(es) — its PLAY landed" in it } != (if (late) 1 else 0)) miss += "held $held ms: ended ${r.notes.count { "ends" in it }} time(s), open ${r.lanes.open}"
            miss += sampled(r, 12_000).take(3).map { "held $held ms: $it" }
            if (!r.wipeShown()) miss += "held $held ms: the Wipe does not show 12 s on: ${r.notes.takeLast(4)}"
            val plays = r.sent.count { it[3] == 0L }
            if (plays != (if (late) 2 else 1)) miss += "held $held ms: $plays first stretches"
            if (r.notes.any { "a strike" in it }) miss += "held $held ms: ${r.notes.filter { "a strike" in it }}"
        }
        assertEquals(emptyList(), miss)
    }

    /** An area proven just past the place its stretch was laid for (142 ms: its PLAY would land as late): laid again, twice as far
     *  ahead — not sent to be ended for it ([MusicMotion.WIPE_KEEP_MS] against [WindowLanes.LATE_MS]). */
    @Test
    fun anAreaProvenPastItsPlaceIsLaidAgainAndNotSentLate() {
        val r = LaneRig(49, 34, 120, fixed = true, wipe = true, joined = true, song = (0 until 40).map { it * 2_300L to 2 })
        r.proofExtra = 695                                     // proven at 1,780; the stretch was laid for a PLAY at 1,600
        r.pump()
        r.runUntil(1_700); assertEquals(0, r.sent.size)
        r.proofExtra = 0
        r.runUntil(3_400)
        assertEquals(emptyList(), r.notes.filter { "ends" in it }, "no late start")
        assertEquals(1, r.sent.count { it[3] == 0L }, "one first stretch: ${r.notes}")
        assertEquals(emptyList(), sampled(r, 6_000).take(3))
    }

    /** The same rule on a link that is slow for minutes: each late first PLAY lets the next be twice as late, so a chain runs after
     *  a few (here the third: 312 ms against 100, 200, 400), never an unbounded row of first stretches; the first that lands in
     *  time again takes the measure back. */
    @Test
    fun onALinkSlowForMinutesAFewFirstStretchesReachAStart() {
        val r = LaneRig(45, 34, 120, fixed = true, wipe = true, joined = true, song = (0 until 90).map { it * 2_300L to 2 })
        r.laneExtra = 350
        r.pump(); r.runUntil(r.nowMs + 60_000)
        fun lateEnds() = r.notes.count { "the chain ends after 1 stretch(es) — its PLAY landed" in it }
        assertEquals(2, lateEnds(), "late starts in a minute — ${r.notes.filter { "PLAY landed" in it }}")
        assertEquals(3, r.sent.count { it[3] == 0L }, "first stretches in a minute")
        assertTrue(r.lanes.open && r.sent.size >= 8 && r.lanes.off == null, "the third start's chain runs on: ${r.sent.size} messages, ${r.notes.takeLast(3)}")
        r.laneExtra = 0; r.seek(1_000)
        r.runUntil(r.nowMs + 4_000)                            // a PLAY in time
        assertEquals(2, lateEnds()); assertTrue(r.lanes.open)
        r.upExtraNext = 250; r.seek(1_000)                     // 212 ms late: past 100, inside the 400 the slow link had reached
        r.runUntil(r.nowMs + 4_000)
        assertEquals(3, lateEnds(), "judged by the first measure again: ${r.notes.takeLast(4)}")
        assertTrue(r.lanes.open && r.lanes.off == null, "and running again")
    }

    /** A seek, a pause or a session start between a first PLAY's submit and its answer: the late answer meets no chain of its own —
     *  no second end, no strike — and the Wipe shows the right words afterwards. */
    @Test
    fun aSeekAPauseOrASessionStartWhileAFirstPlayIsLate() {
        for (what in listOf("seek", "pause", "session")) {
            val r = LaneRig(46, 34, 120, fixed = true, wipe = true, joined = true, song = (0 until 40).map { it * 2_300L to 2 })
            r.upExtraNext = 600
            r.pump()
            while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
            r.runUntil(r.nowMs + 200)                          // its PLAY is on its way
            when (what) { "seek" -> r.seek(5_000); "pause" -> { r.pause(); r.runUntil(r.nowMs + 300); r.play() }; else -> r.session() }
            r.runUntil(r.nowMs + 1_500)
            val miss = sampled(r, 8_000)
            assertEquals(emptyList(), miss.take(3), what)
            assertTrue(r.wipeShown() && r.notes.none { "a strike" in it }, "$what: ${r.notes.takeLast(5)}")
            assertEquals(0, r.notes.count { "its PLAY landed" in it && "ends" in it }, "$what: the ended chain's late answer ends nothing: ${r.notes}")
        }
    }

    /** Review a F4: once the next stretch's area is proven nothing is planned again until its message may go — over one stretch of
     *  2.4 s, pumped each 20 ms (a visualizer's frames pump as often), a handful of plans and not three a pump. */
    @Test
    fun whileTheNextStretchsMessageMayNotGoYetItIsNotPlannedAgain() {
        val r = LaneRig(47, 34, 120, fixed = true, wipe = true, joined = true, song = (0 until 40).map { it * 2_400L to 40 })
        r.pump()
        val stop = r.nowMs + 30_000
        while (r.sent.size < 3 && r.nowMs < stop) r.runUntil(r.nowMs + 10)
        assertEquals(3, r.sent.size, "a PLAY and two PLAY-AFTERs: ${r.notes}")
        r.runUntil(r.lastUp + 30)                              // the third's answer in hand
        val from = r.nowMs; val plans = r.plans; var pumps = 0
        while (r.sent.size < 4 && r.nowMs < stop) { r.runUntil(r.nowMs + 20); r.pump(); pumps++ }
        println("WipeLaneTest: one stretch of ${r.nowMs - from} ms: ${r.plans - plans} plans in $pumps pumps of the test's own (modeled)")
        assertTrue(r.nowMs - from > 2_000 && pumps > 100, "a whole stretch: ${r.nowMs - from} ms, $pumps pumps")
        assertTrue(r.plans - plans <= 24, "${r.plans - plans} plans over one stretch")
        assertEquals(emptyList(), r.notes.filter { "ends" in it })
    }

    /** Review b 5: what the early send is for ([WindowLanes.AHEAD_MS]): the PLAY-AFTER behind a stretch of 2.2 s held 1,400 ms by
     *  another flush is still there in time (sent at half of the stretch it lands 330 ms late). */
    @Test
    fun aPlayAfterHeldBehindALongStretchIsStillInTime() {
        val song = ArrayList<Pair<Long, Int>>(); var t = 400L
        for (k in 0 until 40) { song += t to 40; t += listOf(2_400L, 1_000, 1_300, 900, 2_200, 1_100)[k % 6] }
        val r = LaneRig(43, 34, 120, fixed = true, wipe = true, joined = true, song = song)
        r.pump()
        val stop = r.nowMs + 60_000; var held = 0; var seen = 0
        while (held < 3 && r.nowMs < stop) {
            r.runUntil(r.nowMs + 10)
            if (r.sent.size > seen) { seen = r.sent.size; if (seen > 1 && r.tagT[r.sent.last()[0].toInt()] in 65..68) { held++; r.upExtraNext = 1_400 } }
        }
        r.runUntil(r.nowMs + 6_000)
        assertEquals(3, held, "three stretches of 2.2 s: ${r.sent.map { r.tagT[it[0].toInt()] }}")
        assertEquals(emptyList(), r.notes.filter { "ends" in it }, "one chain")
    }

    /** Review b 6: the next stretch's area is written as soon as the last message landed, not when its own message may go: with the
     *  proof 700 ms late and one line an area, only so is a line of 0.9 s there in time. */
    @Test
    fun theNextAreaIsWrittenBeforeItsMessageMayGo() {
        val song = ArrayList<Pair<Long, Int>>(); var t = 400L
        for (k in 0 until 40) { song += t to 40; t += listOf(2_400L, 1_000, 1_300, 900, 2_200, 1_100)[k % 6] }
        val r = LaneRig(43, 34, 120, fixed = true, wipe = true, joined = true, song = song)
        r.proofExtra = 700
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 10_000) r.runUntil(r.nowMs + 10)
        r.runUntil(r.nowMs + 40_000)
        assertEquals(emptyList(), r.notes.filter { "ends" in it }, "one chain: ${r.sent.size} messages")
        assertTrue(r.sent.size > 20, "${r.sent.size} messages")
    }

    /** The short-first rule (`v5-mml-wipe`'s song of stage W): the line heard then has 28 steps left and the next has no room beside
     *  it, so the first stretch is laid from the next line's start — that line alone, for its place. */
    @Test
    fun aFirstStretchTooShortToFollowStartsAtTheNextLine() {
        val r = LaneRig(18, 34, 60, fixed = true, wipe = true, joined = true, song = listOf(0L to 2, 1_500L to 1, 2_600L to 3, 12_000L to 1))
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        val tag = r.sent[0][0].toInt()
        assertEquals(1 to 253, r.tagPics[tag] to r.tagT[tag], "one picture, 253 steps")
        assertTrue(r.sent[0][2] in 2_400..2_640, "its PLAY goes for the second line's end, not at 1,600: ${r.sent[0][2]}")
        r.runUntil(r.sent[0][2] + 1_000)
        assertNull(r.wipeMiss())
    }

    /** Review a F2: Music Mode with Bars at 12 a second beside the Wipe on a timed link (modeled: [LaneRig.Link]). At LE 2M's medians
     *  one chain holds over twenty lines and the words are in their place; on a link twice as slow the figures are said (what it
     *  does there is the lead's to rule). */
    @Test
    fun theChainHoldsBesideAMovingVisualizerOnATimedLink() {
        for ((what, link) in listOf("LE 2M" to LaneRig.Link.LE2M, "1.5 times as slow" to LaneRig.Link.LE2M.slower(1.5), "twice as slow" to LaneRig.Link.LE2M.slower(2.0))) {
            val song = ArrayList<Pair<Long, Int>>(); var t = 400L
            for (k in 0 until 40) { song += t to 1 + k % 4; t += listOf(2_600L, 3_100, 1_800, 4_200, 2_300, 3_600)[k % 6] }
            val r = LaneRig(48, 34, 120, fixed = true, wipe = true, joined = true, song = song)
            r.link = link
            r.pump(); r.visualizer(12)
            while (r.sent.isEmpty() && r.nowMs < 20_000) r.runUntil(r.nowMs + 10)
            val from = r.nowMs; val lines = song.count { it.first > r.nowMs }.let { song.size - it }
            val miss = ArrayList<String>(); var shown = 0; var samples = 0
            while (r.nowMs < 20_000 || song.count { it.first <= r.nowMs } < lines + 21) {
                r.runUntil(r.nowMs + 50); samples++
                if (r.wipeShown()) { shown++; r.wipeMiss(250)?.let { miss += "[${r.nowMs}] $it" } }
            }
            val ends = r.notes.filter { "the chain ends" in it }
            println("WipeLaneTest: beside Bars at 12/s, $what (${link.frameMs.toInt()} ms a frame, modeled): ${song.count { it.first <= r.nowMs } - lines} lines in ${(r.nowMs - from) / 1000} s, " +
                "${r.sent.size} stretches sent, ${r.vizFrames} frames of the visualizer, ${r.areasWritten().size} areas placed, ${r.writeBytes.size} of them sent, the Wipe shown in $shown of $samples samples, ${miss.size} wrong, ${ends.size} chain end(s)" +
                ends.groupingBy { it.substringAfter("— ").replace(Regex("[0-9]+"), "N") }.eachCount().entries.joinToString("") { "\n    ×${it.value} ${it.key}" })
            if (what == "LE 2M") {
                assertEquals(emptyList(), ends, "one chain over twenty lines")
                assertEquals(emptyList(), miss.take(5), "${miss.size} of $shown samples")
                assertTrue(shown > samples * 9 / 10, "shown in $shown of $samples samples")
            }
        }
    }
}
