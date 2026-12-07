package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import wm.damage.core.motion.Motion
import wm.damage.core.shell.WindowLanes
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.windows.music.MusicMotion
import wm.damage.core.windows.music.ScopeRehearsal

/**
 * Music's motion update, stage S: Scope's lane planner (`MusicMotion.scopeLanes`) and its rehearsal, with no shell —
 * T from the room at every height (ruling 4), the anchor that keeps a stretch's bytes while its place moves within the
 * slack (ruling 6), the step budget, and each rehearsal scene played on the firmware model: every step on both lenses
 * today's Scope panned, at the song's place (`ScopeRehearsal`'s checks).
 */
class ScopeLaneTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xDFF), 0x7C)
    private val region = CfwModes.musicRegion(CfwModes.CACHE2_MAX_RIDERS, true)!!
    private val stepMs = 34 * 1000.0 / 1024

    /** T at each height's strip: what fits the room with every column drawn — over 2 s of play at every height, so the
     *  tables are not narrowed (ruling 4); from stage L2 the engine's 255 — and the worst stretch's step budget under 80 % of the cap (§7.12: every
     *  designed program keeps 20 %). Printed for the report. */
    @Test
    fun tIsWhatTheRoomGivesAtEveryHeight() {
        val loud = ScopeRehearsal.envelope(IntArray(30_000) { 15 })
        for (h in listOf(288, 352, 416, 480)) {
            val strip = ScopeRehearsal.strip(h)
            val spec = MusicMotion.scopeLanes(0, strip, loud) { it }
            val (plan, blob) = WindowLanes.area(spec, region.first, 8, fx, 60_000, stepMs)
            val cost = plan.program.cost(plan.p)
            println("ScopeLaneTest: height $h, strip $strip: T ${spec.steps} (${"%.0f".format(spec.steps * stepMs)} ms a stretch), " +
                "a loud stretch's area ${blob.size} B of ${WindowLanes.AREA_BYTES}, its step cost $cost u (${cost * 100 / Motion.BUDGET_CAP} % of the cap), " +
                "walk ${plan.program.walkBytes()} B, room for tables ${WindowLanes.tableRoom(spec.statics, spec.glyphs, spec.programBytes)} B")
            // stage L2 (MUS-spec §1 point 1, §5 point 9): the area reserves the program's own declared size, not the largest
            // version-2 program's 2,728 B, so a stretch is the engine's longest at every height (87 before)
            assertEquals(Motion.MAX_STEPS, spec.steps, "height $h: T ${spec.steps}, not the engine's longest stretch")
            assertTrue(cost <= Motion.BUDGET_CAP * 8 / 10, "height $h: $cost u past 80 % of the cap")
            assertTrue(blob.size <= WindowLanes.AREA_BYTES, "height $h: the area holds it")
        }
    }

    /** The anchor (ruling 6): plans whose place moves within the slack give the same bytes (the place rides in P0 / P1,
     *  a pixel each 5 ms, ∓ the disparity on the two lenses); past it, or back before it, the cells are laid again. */
    @Test
    fun theAnchorKeepsAStretchsBytesWithinTheSlack() {
        val data = ScopeRehearsal.envelope(IntArray(30_000) { 1 + it % 15 })
        var place = 12_345L
        val spec = MusicMotion.scopeLanes(0, ScopeRehearsal.strip(480), data) { place }
        fun plan(at: Long): Pair<IntArray, ByteArray> { place = at; return WindowLanes.area(spec, region.first, 8, fx, 0, stepMs).let { it.first.p to it.second } }
        val (p0, b0) = plan(12_345)
        val (p1, b1) = plan(12_345 + 500)
        assertContentEquals(b0, b1, "half a second on: the same bytes")
        assertEquals(-100, (p1[0] + 8) - (p0[0] + 8), "the place 500 ms on moves the field 100 px left: P0 $p0 → $p1")
        assertEquals(16, p1[1] - p1[0], "P1 is P0 plus twice the disparity")
        val (p2, b2) = plan(12_345 + MusicMotion.SCOPE_SLACK_MS + 100)
        assertFalse(b0.contentEquals(b2), "past the slack: laid again")
        assertTrue(p2[0] + 8 in -8..0, "the new anchor is the 40-ms grid point at or before the place: x ${p2[0] + 8}")
        val (_, b3) = plan(12_000)
        assertFalse(b2.contentEquals(b3), "a place before the anchor (a seek back): laid again")
    }

    /** Stage L2 (MUS-spec §1 points 1–2): Scope with the card's bar at every height — T the engine's 255 with the bar's
     *  record and track in the same area, the step budget under 80 % of the cap with the pass-through's term, the program's
     *  first track the pass-through (backdrop `new`, one WAIT) over the two lanes' box on each lens, then the strip's two,
     *  then the bar's placed by P2 / P3 at the bar's own place; the program within the bytes its set declares. */
    @Test
    fun scopeWithTheCardsBarPlaysThePassThroughOverTheirBoxFirst() {
        val loud = ScopeRehearsal.envelope(IntArray(30_000) { 15 })
        val bar = wm.damage.core.geom.Rect(100, 120, 200, 6)
        for (h in listOf(288, 352, 416, 480)) {
            val strip = ScopeRehearsal.strip(h)
            val b = if (bar.bottom <= strip.y) bar else bar.translate(0, -60)
            val lane = MusicMotion.BarLane(b, 6, 1, 180_000)
            val spec = MusicMotion.scopeLanes(0, strip, loud, lane) { it }
            val (plan, blob) = WindowLanes.area(spec, region.first, 8, fx, 60_000, stepMs)
            val prog = plan.program
            val cost = prog.cost(plan.p)
            println("ScopeLaneTest: height $h, Scope with the bar: T ${spec.steps}, area ${blob.size} B, program ${prog.bytes.size} B of " +
                "${spec.programBytes} declared, step cost $cost u (${cost * 100 / Motion.BUDGET_CAP} % of the cap)")
            assertEquals(Motion.MAX_STEPS, spec.steps, "height $h: T")
            assertTrue(blob.size <= WindowLanes.AREA_BYTES && prog.bytes.size <= spec.programBytes, "height $h: the area and the declaration hold it")
            assertTrue(cost <= Motion.BUDGET_CAP * 8 / 10, "height $h: $cost u past 80 % of the cap")
            assertEquals(listOf(strip, b), spec.rects, "height $h: the strip, then the bar")
            val box = strip.union(b)
            assertEquals(listOf(box.translate(-8, 0), box.translate(8, 0)), listOf(prog.tracks[0].areaL, prog.tracks[0].areaR), "height $h: the pass-through's box")
            assertTrue(prog.tracks[0].backdrop is Motion.Backdrop.New && prog.tracks[0].segments.single().verb == Motion.WAIT, "height $h: backdrop new, one WAIT")
            assertEquals(4, prog.tracks.size, "height $h: the box, the strip's two, the bar's")
            assertEquals(b.translate(-8, 0), prog.tracks[3].areaL, "height $h: the bar's track last")
            val grow = MusicMotion.barGrowth(b.w, 180_000, MusicMotion.SCOPE_PERIOD, spec.steps)
            val want = MusicMotion.barParams(b, 8, 60_000, 180_000, grow, spec.steps)
            assertEquals(listOf(want[0], want[1]), listOf(plan.p[2], plan.p[3]), "height $h: P2 / P3 place the bar")
            // the bar grows at the chain's period, not its own (MUS-spec §5 point 5): the stretch's song time in pixels
            assertEquals(listOf(grow, grow), prog.tracks[3].segments.single().let { listOf(it.dxL, it.dxR) }, "height $h: the bar's growth over a stretch at P ${MusicMotion.SCOPE_PERIOD}")
            assertEquals(spec.box, box)
        }
    }

    /** Stage L2's two refusals at the layout (MUS-spec §4's (e): the bound read at the layout): a program longer than the
     *  set declares (its tables would lie under it), and a set of two rects whose program does not play the pass-through
     *  over their box first. Each is a [wm.damage.core.geom.LintError] — the chain takes a strike and ends. */
    @Test
    fun aProgramPastItsDeclarationOrASetWithoutThePassThroughIsRefused() {
        val a = wm.damage.core.geom.Rect(100, 120, 200, 6); val c = wm.damage.core.geom.Rect(100, 300, 400, 10)
        fun spec(rects: List<wm.damage.core.geom.Rect>, declared: List<Int>, pass: Boolean) =
            wm.damage.core.shell.LaneSpec(0, rects, 34, 30, declared, rects.map { MusicMotion.barRecord(it.w, it.h, 8) }) { at ->
                wm.damage.core.shell.LanePlan(Motion.program2(at.at4, at.fx, own = true, records = at.statics) {
                    if (pass) WindowLanes.passThrough(this, at.box!!, at.steps)
                    for (i in rects.indices) MusicMotion.barTrack(this, at.statics[i], rects[i], at.d, 1, 4, at.steps, 2 * i)
                }, IntArray(4))
            }
        WindowLanes.area(spec(listOf(a, c), listOf(1, 1), true), region.first, 8, fx, 0, stepMs)        // as declared: built
        val long = kotlin.test.assertFailsWith<wm.damage.core.geom.LintError> { WindowLanes.area(spec(listOf(a), listOf(1), false).let { s ->
            wm.damage.core.shell.LaneSpec(0, s.rects, 34, 30, listOf(1), s.statics) { at -> s.plan(at)!!.let { p ->
                wm.damage.core.shell.LanePlan(Motion.program2(at.at4, at.fx, own = true, records = at.statics) {
                    MusicMotion.barTrack(this, at.statics[0], a, at.d, 1, 4, at.steps, 0)
                    MusicMotion.barTrack(this, at.statics[0], a, at.d, 1, 4, at.steps, 2)
                }, p.p) } }
        }, region.first, 8, fx, 0, stepMs) }
        assertTrue("passes the" in long.message!!, long.message)
        val bare = kotlin.test.assertFailsWith<wm.damage.core.geom.LintError> { WindowLanes.area(spec(listOf(a, c), listOf(1, 1, 1), false), region.first, 8, fx, 0, stepMs) }
        assertTrue("pass-through" in bare.message!!, bare.message)
    }

    /** Each scene the lead looks at (`desktop --motion-check`, `music-scope-*`) holds on the model. */
    @Test
    fun theRehearsalHoldsForEveryScene() {
        for (sc in ScopeRehearsal.scenes()) {
            val r = ScopeRehearsal.play(sc)
            println("ScopeLaneTest: ${sc.name}: ${r.checked} steps checked; ${r.notes.joinToString("; ")}")
            assertEquals(emptyList(), r.failures.take(8), "${sc.name}: ${r.failures.size} failure(s)")
            assertTrue(r.checked >= 2 * r.steps, "${sc.name}: ${r.checked} steps checked")
        }
    }
}
