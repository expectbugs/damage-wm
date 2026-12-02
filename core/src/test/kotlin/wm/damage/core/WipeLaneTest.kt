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
}
