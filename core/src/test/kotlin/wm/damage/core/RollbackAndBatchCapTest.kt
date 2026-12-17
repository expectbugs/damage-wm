package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import wm.damage.core.comp.Compositor
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.gfx.Zl
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.TransportEvent

/** A refused or lost flush's rollback under copies (slide steps, a box body's notch, a round the hold loop takes back),
 *  and the batch byte cap. */
class RollbackAndBatchCapTest {

    private class Rig(scope: CoroutineScope) {
        val sim = GlassFirmwareSim()
        val t = SimTransport(sim, scope, SimTransport.Timing(instant = true))
        val comp = Compositor()
        val done = HashSet<Long>()
        val failed = ArrayList<String>()

        init {
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                t.events.collect {
                    if (it is TransportEvent.FlushDone) synchronized(done) {
                        if (!it.ok) failed.add("flush ${it.id}: ${it.error}")
                        done.add(it.id)
                    }
                }
            }
        }

        suspend fun start() = t.start(Zl.encodeCfw(Pack.rect(Gray8(640, 480), Rect(0, 0, 640, 480))))

        suspend fun ship(a: Compositor.Assembled) {
            val id = t.submit(FlushRequest(a.ops, a.epoch, "", wide = a.wide))
            val t0 = System.currentTimeMillis()
            while (synchronized(done) { id !in done } && System.currentTimeMillis() - t0 < 10_000) delay(5)
            assertTrue(synchronized(done) { id in done }, "flush $id never completed")
        }

        suspend fun drain(label: String, maxFlushes: Int = 40): Int {
            var n = 0
            while (comp.hasPending || comp.needsKeyframe) {
                val a = comp.assembleFlush(Geometry.rectBudget(3)) ?: break
                n++
                ship(a)
                assertTrue(n <= maxFlushes, "$label: did not converge in $maxFlushes flushes")
            }
            return n
        }

        fun lens(left: Boolean): Gray8 {
            val ctx = if (left) sim.left else sim.right
            val g = Gray8(640, 480)
            for (y in 0 until 480) for (x in 0 until 640) {
                val b = ctx.panel[y * ctx.stride + (x shr 1)].toInt() and 0xFF
                val n = if (x and 1 == 0) b shr 4 else b and 0x0F
                g[x, y] = n * 17
            }
            return g
        }

        /** Pixels the glasses draw by themselves (a motion's END): [src]'s inside [r] written into the lens's shadow (the
         *  display allocation a step draws in) and presented on its panel. */
        fun paintPanel(left: Boolean, r: Rect, src: Gray8) = synchronized(sim) {
            val ctx = if (left) sim.left else sim.right
            for (buf in listOf(ctx.shadow, ctx.panel)) for (y in r.y until r.bottom) for (x in r.x until r.right) {
                val i = y * ctx.stride + (x shr 1)
                val v = Pack.level(src[x, y]) and 0x0F
                val b = buf[i].toInt() and 0xFF
                buf[i] = (if (x and 1 == 0) (b and 0x0F) or (v shl 4) else (b and 0xF0) or v).toByte()
            }
        }

        fun assertBeliefMatchesGlass(label: String) {
            for (left in booleanArrayOf(true, false)) {
                val e = comp.expectedLens(left); val g = lens(left)
                for (y in 0 until 480) for (x in 0 until 640) {
                    assertEquals(e[x, y], g[x, y], "$label: ${if (left) "L" else "R"} ($x,$y) belief != glass")
                }
            }
        }
    }

    /** A lost flush followed by many landed slide copies: the rollback must
     *  stay cheap (the frontier coalesces) and the repair must converge. */
    @Test
    fun rollbackAfterManyCopiesStaysBounded(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val rig = Rig(scope); rig.start()
            val l = Layout()
            val comp = rig.comp
            comp.composed.fillRect(l.content, 3 * 17)
            comp.planes = listOf(Compositor.PlaneRegion(l.content, 8), Compositor.PlaneRegion(l.lens, 0))
            comp.requestKeyframe("test")
            rig.drain("keyframe")
            val band = Rect(l.content.x, l.lens.bottom, l.content.w - Layout.RAIL_W, l.rowsBelow * Layout.ROW_H)
            // the lost flush: a row inside the band
            val row = Rect(band.x, band.y + band.h - 48, band.w, 16)
            comp.composed.fillRect(row, 14 * 17)
            comp.damage(row)
            val lost = assertNotNull(comp.assembleFlush(5))
            // thirty landed slide steps
            val src = Rect(band.x, band.y + 32, band.w, band.h - 32)
            val dst = Rect(band.x, band.y, band.w, band.h - 32)
            repeat(30) { i ->
                val moved = Gray8(src.w, src.h); moved.blit(comp.composed, src, 0, 0)
                comp.composed.blit(moved, Rect(0, 0, src.w, src.h), dst.x, dst.y)
                comp.composed.fillRect(band.x, band.bottom - 32, band.w, 32, ((i % 5) + 1) * 17)
                comp.declareShift(src, dst)
                comp.damage(Rect(band.x, band.bottom - 32, band.w, 32))
                rig.ship(assertNotNull(comp.assembleFlush(5)))
            }
            val t0 = System.nanoTime()
            comp.rollback(lost)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue(ms < 200, "rollback after 30 copies took $ms ms")
            val n = rig.drain("repair", maxFlushes = 6)
            assertTrue(n <= 6, "repair took $n flushes")
            rig.assertBeliefMatchesGlass("after rollback")
            assertEquals(emptyList(), rig.failed)
        } finally {
            scope.cancel()
        }
    }

    /**
     * A box over the content (the content's plane at 8, the box's at [bd]) whose body pans one line a notch, as `notchMenu`
     * declares it: the frame repainted, the box damaged (the paint's own damage), then the move declared with
     * `movePending = false` — the lines kept go as one copy, the line that enters is the diff's fill. Every pixel of a body
     * line is a function of its line, column and row, so a line one row off, or at the other lens's offset, shows. The
     * judges: belief = glass, and glass = the independent per-lens truth ([LensOracleTest.truthOf]) on both lenses.
     */
    private class BoxScene(val rig: Rig, val bd: Int, val body: Rect, val pitch: Int) {
        val l = Layout()
        val box = Rect(168, 120, 304, 224)                // on the grid, as a box is ([Geometry.snapX], [Geometry.snapY])
        val planes = listOf(Compositor.PlaneRegion(l.content, 8), Compositor.PlaneRegion(box, bd))
        val comp get() = rig.comp
        var top = 0
        val ticked = HashSet<Int>()

        suspend fun start(): BoxScene {
            rig.start()
            comp.planes = planes
            val g = comp.composed
            for (y in l.content.y until l.content.bottom step 4) for (x in l.content.x until l.content.right step 8)
                g.fillRect(x, y, 4, 2, ((x / 8 + y / 4) % 7 + 1) * 17)
            g.fillRect(box, 2 * 17)
            paintBody()
            comp.requestKeyframe("test")
            rig.drain("keyframe bd=$bd")
            judge("keyframe bd=$bd")
            return this
        }

        fun paintBody() {
            for (i in 0 until body.h / pitch) {
                val k = top + i
                for (yIn in 0 until pitch) for (x in body.x until body.right) {
                    val v = if (k in ticked && x < body.x + 16) 15 else (k * 5 + x / 8 + yIn) % 14 + 1
                    comp.composed[x, body.y + i * pitch + yIn] = v * 17
                }
            }
        }

        /** One notch down: the lines move up a line, the next one enters at the bottom. */
        fun notch() {
            top++
            paintBody()
            comp.damage(box)
            comp.declareShift(Rect(body.x, body.y + pitch, body.w, body.h - pitch), Rect(body.x, body.y, body.w, body.h - pitch), movePending = false)
        }

        /** Line [k] takes a mark (a choice ticked): a change inside the body, no move. */
        fun tick(k: Int) { ticked += k; paintBody(); comp.damage(box) }

        fun assemble(what: String): Compositor.Assembled = assertNotNull(comp.assembleFlush(Geometry.rectBudget(3)), "$what: a flush")

        fun copies(a: Compositor.Assembled) = a.ops.count { it is DisplayOp.Copy }

        fun judge(label: String) {
            rig.assertBeliefMatchesGlass(label)
            for (left in booleanArrayOf(true, false)) {
                val bad = LensOracleTest.firstDiff(LensOracleTest.truthOf(comp.composed, planes, left), rig.lens(left))
                assertEquals(null, bad, "$label: ${if (left) "LEFT" else "RIGHT"} glass != truth at $bad")
            }
        }

        /** Everything pending drained through the simulator, then judged. */
        suspend fun repair(label: String) {
            rig.drain("$label: repair", maxFlushes = 8)
            judge(label)
            assertEquals(emptyList(), rig.failed, "$label: the transport refused a batch")
        }
    }

    /** A box's body as `MenuSurface.bodyRect` places it: on the 4 × 2 cell grid (x a snapped box's + 8, y even), its
     *  pitch even (`BodyText.pitch`) — at the smallest pitch and a larger one. A copy off that grid is not declared:
     *  the canvas's detector refuses such a region (`CanvasShift.detect`), and at a disparity the firmware refuses
     *  the copy (GEO001, measured on the simulator). */
    private val bodies = listOf(Rect(176, 140, 288, 144) to 24, Rect(176, 142, 288, 156) to 26)

    /**
     * `POPOVER.md` §7: a refused flush over a notch's copy in a box's body — the flush that CARRIES the copy is refused.
     * [Compositor.rollback] marks what the flush touched unknown on each lens (the copy's destination on that lens with
     * it) and turns its copies into damage; the next flushes repaint from the truth. Three ways it goes: refused whole
     * (applied on neither lens); refused while the next two notches' flushes, each a copy, landed (three in flight — the
     * marks travel through the later copies); landed whole but answered refused. Each at the box's two disparities, 0
     * and 4 (the content at 8): after the repair belief = glass and glass = the truth on both lenses.
     */
    @Test
    fun aRefusedFlushThatCarriesABoxNotchsCopyLeavesBothLensesTheTruth_P8a(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            for (bd in intArrayOf(0, 4)) for ((body, pitch) in bodies) {
                val at = "bd=$bd body=$body"
                run {
                    val s = BoxScene(Rig(scope), bd, body, pitch).start()
                    s.notch()
                    val a = s.assemble("the notch")
                    assertEquals(1, s.copies(a), "$at: the refused flush carries the notch's copy: ${a.ops}")
                    s.comp.rollback(a)
                    s.repair("refused whole, $at")
                }
                run {
                    val s = BoxScene(Rig(scope), bd, body, pitch).start()
                    s.notch()
                    val a = s.assemble("the first notch")
                    assertEquals(1, s.copies(a), "$at: the refused flush carries the notch's copy: ${a.ops}")
                    repeat(2) { i ->
                        s.notch()
                        val b = s.assemble("notch ${i + 2}")
                        assertEquals(1, s.copies(b), "$at: notch ${i + 2} is a copy: ${b.ops}")
                        s.rig.ship(b)
                    }
                    s.comp.rollback(a)
                    s.repair("refused behind two landed notches, $at")
                }
                run {
                    val s = BoxScene(Rig(scope), bd, body, pitch).start()
                    s.notch()
                    val a = s.assemble("the notch")
                    s.rig.ship(a)
                    s.comp.rollback(a)
                    s.repair("landed but answered refused, $at")
                }
            }
        } finally {
            scope.cancel()
        }
    }

    /**
     * `POPOVER.md` §7, the other reading: an EARLIER flush is refused while the notch's copy is declared — a change inside
     * the body (a line's mark) is in flight, the notch moves that line. Refused before the copy is assembled, the marks
     * [Compositor.rollback] sets are moved by the copy's replay with the pixels (the declared copy is not read by the
     * rollback); refused after the copy's flush landed, the rollback carries them through the applied copy. The copy still
     * goes as a copy. Each at the box's two disparities: after the repair belief = glass and glass = the truth on both
     * lenses.
     */
    @Test
    fun aRefusedFlushBeforeABoxNotchsCopyLeavesBothLensesTheTruth_P8a(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            for (bd in intArrayOf(0, 4)) for ((body, pitch) in bodies) {
                val at = "bd=$bd body=$body"
                run {
                    val s = BoxScene(Rig(scope), bd, body, pitch).start()
                    s.tick(3)
                    val f = s.assemble("the mark")
                    assertEquals(0, s.copies(f), "$at: the mark's flush moves nothing: ${f.ops}")
                    s.notch()
                    s.comp.rollback(f)
                    val a = s.assemble("the notch")
                    assertEquals(1, s.copies(a), "$at: the declared copy goes as a copy after the rollback: ${a.ops}")
                    s.rig.ship(a)
                    s.repair("refused with the copy declared, $at")
                }
                run {
                    val s = BoxScene(Rig(scope), bd, body, pitch).start()
                    s.tick(3)
                    val f = s.assemble("the mark")
                    s.notch()
                    val a = s.assemble("the notch")
                    assertEquals(1, s.copies(a), "$at: the notch is a copy: ${a.ops}")
                    s.rig.ship(a)
                    s.comp.rollback(f)
                    s.repair("refused after the copy landed, $at")
                }
            }
        } finally {
            scope.cancel()
        }
    }

    /**
     * A declared copy in a round the hold loop takes back ([Compositor.assembleHolding]), the hold a bound ask's END: the
     * glasses draw the ask's rows (its last two lines here; the END in belief and on the glass) and the rows are held until
     * the motion's end; in the same frame the box's text column pans a line, the move declared as one copy, its destination
     * meeting the held rows. Real use takes this route when a canvas (Tmux scrolling, say) moves under a bound ask inside a
     * notch's hold: the canvas is painted before the box and the box cuts only the copy's source, so the copy's destination
     * can land inside the box's rows (read from the paint order, not run). The first round carries the copy and meets the
     * held cells, so it is rolled back: the copy goes no further (no flush carries it), its destination is unknown and held
     * with the rows, and the release repaints them from the truth. At the box's two disparities and both bodies: belief =
     * glass and glass = the truth on both lenses.
     */
    @Test
    fun aDeclaredCopyInARoundTheHoldLoopTakesBackLeavesBothLensesTheTruth_P8b(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            for (bd in intArrayOf(0, 4)) for ((body, pitch) in bodies) {
                val at = "bd=$bd body=$body"
                val s = BoxScene(Rig(scope), bd, body, pitch).start()
                val rows = Rect(body.x, body.bottom - 2 * pitch, body.w, 2 * pitch)
                val areas = listOf(rows.translate(-bd, 0) to rows.translate(bd, 0))
                s.notch()
                val truth = listOf(true, false).associateWith { LensOracleTest.truthOf(s.comp.composed, s.planes, it) }
                fun area(left: Boolean) = if (left) areas[0].first else areas[0].second
                // the glasses' END: the rows' new picture, drawn by the lens and painted into belief by the assemble
                for (left in listOf(true, false)) s.rig.paintPanel(left, area(left), truth.getValue(left))
                val end = Compositor.EndPlan(0, areas, { left: Boolean, g: Gray8 ->
                    val r = area(left); val t = truth.getValue(left)
                    for (y in r.y until r.bottom) for (x in r.x until r.right) g[x, y] = t[x, y]
                }, untilMs = 100)
                val (a, denied) = s.comp.assembleWithEnds(Geometry.rectBudget(3), listOf(end), nowMs = 0)
                assertEquals(emptySet(), denied, "$at: the END taken")
                assertEquals(0, a?.let { s.copies(it) } ?: 0, "$at: the copy went in the round the hold loop took back, not in a flush: ${a?.ops}")
                assertTrue(s.comp.deferring, "$at: the rows held until the motion's end")
                if (a != null && a.ops.isNotEmpty()) s.rig.ship(a)
                assertTrue(s.comp.releaseDeferred(100), "$at: the held cells released at the motion's end")
                s.repair("the hold loop took back the copy's round, $at")
            }
        } finally {
            scope.cancel()
        }
    }

    /** More bytes than one mode-8 batch may carry (bmp_max): the compositor
     *  must spread them over flushes, never hand the transport a batch it
     *  refuses. */
    @Test
    fun batchBytesAreCappedAtAssembly(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val rig = Rig(scope); rig.start()
            val l = Layout()
            val comp = rig.comp
            val rnd = java.util.Random(5)
            fun grain() {
                comp.composed.clear(0)
                for (y in l.content.y until l.content.bottom) for (x in l.content.x until l.content.right)
                    comp.composed[x, y] = rnd.nextInt(16) * 17
            }
            grain()
            comp.planes = listOf(Compositor.PlaneRegion(l.content, 8), Compositor.PlaneRegion(l.lens, 0))
            comp.requestKeyframe("test")
            rig.drain("grain keyframe", maxFlushes = 60)
            rig.assertBeliefMatchesGlass("grain keyframe")
            // a whole-content change under a lowered batch cap (a displayable
            // frame's own diff rarely exceeds the real one) — must take more
            // than one flush, every batch accepted by the firmware model
            comp.batchMax = 60_000
            grain()
            comp.damageAll()
            val n = rig.drain("grain change", maxFlushes = 60)
            assertTrue(n >= 2, "a change past the batch cap must span flushes (took $n)")
            rig.assertBeliefMatchesGlass("grain change")
            assertEquals(emptyList(), rig.failed, "the transport refused a batch: ${rig.failed}")
        } finally {
            scope.cancel()
        }
    }
}
