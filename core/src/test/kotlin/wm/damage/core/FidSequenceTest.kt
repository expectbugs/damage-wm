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
import wm.damage.core.transport.Arm
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.TransportEvent

/** The fid sequence: a wrap inside a flush, a keyframe within the ring, a resync, and convergence after a lost flush. */
class FidSequenceTest {
    private fun fidCount(ops: List<DisplayOp>) =
        ops.count { it is DisplayOp.Delta || it is DisplayOp.StereoPair }

    /** D2: a flush must never span the 0xFFFE -> 1 fid wrap. Seeded three fids
     *  short of the wrap, a 3-rect flush and everything after it must still
     *  complete — before the fix every later flush failed FID001 forever. */
    @Test
    fun fidWrapInsideAFlushDoesNotWedgeTheTransport(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val sim = GlassFirmwareSim()
            val t = SimTransport(sim, scope, SimTransport.Timing(instant = true))
            t.seedFidsForTest(Geometry.FID_MAX - 2)
            val done = ArrayList<TransportEvent.FlushDone>()
            val faults = ArrayList<TransportEvent.Fault>()
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                t.events.collect {
                    if (it is TransportEvent.FlushDone) synchronized(done) { done.add(it) }
                    if (it is TransportEvent.Fault && it.what != "warmup") synchronized(faults) { faults.add(it) }
                }
            }
            // P5 item 15 (IG-1's pin 2): the wrap is reached — the model's mode-7 sub-0 events per arm, counted from
            // after the session's first keyframe (the start's own ring clear is dispatched before it). An allocator
            // restarted at the start would run these five deltas from fid 1 and every assertion below would still pass.
            val ringClears = java.util.concurrent.ConcurrentHashMap<String, Int>()
            sim.attachListener(object : GlassFirmwareSim.SimDiag {
                override fun event(kind: String, detail: String) {
                    if (kind == "diag" && "mode-7 sub-0" in detail) ringClears.merge(detail.substringBefore(' '), 1, Int::plus)
                }
                override fun notify(arm: Arm, packet: ByteArray) {}
                override fun panelChanged(arm: Arm) {}
            })
            val g = Gray8(640, 480)
            val full = Zl.encodeCfw(Pack.rect(g, Rect(0, 0, 640, 480)))
            t.start(full)
            val key = t.submit(FlushRequest(listOf(DisplayOp.Keyframe(full)), 1, wide = true))
            waitUntil(10_000, message = { "the keyframe was not answered: $done" }) { synchronized(done) { done.any { it.id == key } } }
            val clearsBefore = synchronized(sim) { HashMap(ringClears) }     // the model's write call is over
            g.fillRect(100, 100, 40, 20, 8 * 17)
            val p = Zl.encodeCfw(Pack.rect(g, Rect(100, 100, 40, 20)))
            // 3 rects with 3 fids left: the whole flush must move past the wrap
            t.submit(FlushRequest(listOf(
                DisplayOp.Delta(Rect(100, 100, 40, 20), p),
                DisplayOp.Delta(Rect(200, 100, 40, 20), p),
                DisplayOp.Delta(Rect(300, 100, 40, 20), p),
            ), 2))
            // and life goes on after the wrap
            t.submit(FlushRequest(listOf(DisplayOp.Delta(Rect(100, 200, 40, 20), p)), 3))
            t.submit(FlushRequest(listOf(DisplayOp.Delta(Rect(200, 200, 40, 20), p)), 4))
            val t0 = System.currentTimeMillis()
            while (synchronized(done) { done.size } < 4 && System.currentTimeMillis() - t0 < 10_000) delay(10)
            val all = synchronized(done) { done.toList() }
            assertEquals(4, all.size, "not every flush completed: $all")
            assertTrue(all.all { it.ok }, "a flush failed after the fid wrap: ${all.filter { !it.ok }}")
            assertEquals(emptyList(), synchronized(faults) { faults.toList() })
            for (arm in Arm.entries) {
                assertTrue(sim.flags(arm).none { it.value }, "sticky flags on $arm after the wrap: ${sim.flags(arm)}")
                val wrapClears = synchronized(sim) { (ringClears[arm.toString()] ?: 0) - (clearsBefore[arm.toString()] ?: 0) }
                assertTrue(wrapClears >= 1, "$arm: the wrap was reached — no mode-7 sub-0 after the first keyframe (all: $ringClears, before: $clearsBefore)")
            }
            t.stop()
        } finally {
            scope.cancel()
        }
    }

    /** C1: a keyframe of a busy plane map needs more per-lens ops than the
     *  16-fid ring holds. It must complete over several flushes, never emit a
     *  flush over the ring, and end with nothing pending. */
    @Test
    fun keyframeOfABusyPlaneMapDrainsWithinTheFidRing() {
        val comp = Compositor()
        val l = Layout()
        comp.composed.fillRect(l.content, 6 * 17)
        val box = Rect(l.notificationMax.x, l.notificationMax.y, l.notificationMax.w, 104)
        // the shell's busiest map, plus rows of small islands at DIFFERENT
        // depths: deltas only merge within one disparity and every far island
        // owes its own seam pair, so the per-lens work provably exceeds one
        // wide flush — the residual path must carry the rest
        val islands = (0 until 14).map { i ->
            val d = intArrayOf(4, 12, 16, 0)[i % 4]
            Compositor.PlaneRegion(Rect(l.content.x + 24 + (i % 7) * 80, l.content.y + 40 + (i / 7) * 60, 40, 20), d)
        }
        comp.planes = listOf(
            Compositor.PlaneRegion(l.content, 8),
            Compositor.PlaneRegion(l.lens, 0),
            Compositor.PlaneRegion(l.switcherPanel, 8),
            Compositor.PlaneRegion(Rect(l.switcherPanel.x, l.switcherPanel.y + 44, l.switcherPanel.w, 88), 0),
            Compositor.PlaneRegion(box, 8),
        ) + islands
        comp.requestKeyframe("test")
        var flushes = 0
        var fidTotal = 0
        var sawKeyframe = false
        while (comp.hasPending || comp.needsKeyframe) {
            val a = assertNotNull(comp.assembleFlush(Geometry.rectBudget(3)), "pending work assembled to nothing")
            flushes++
            if (a.ops.any { it is DisplayOp.Keyframe }) sawKeyframe = true
            val fids = fidCount(a.ops)
            assertTrue(fids <= Geometry.CFW_FID_RING, "flush $flushes carries $fids fids (> ring)")
            // wide exactly when the window must drain: a keyframe, leftover
            // dirt, or more rects than the pipelined budget (§8.2 #4)
            assertTrue(a.wide || fids <= Geometry.rectBudget(3),
                "flush $flushes carries $fids fids past the pipelined budget but is not wide")
            fidTotal += fids
            assertTrue(flushes < 10, "keyframe did not drain")
        }
        assertTrue(sawKeyframe)
        assertTrue(flushes >= 2, "this map was chosen to overflow one flush (got $flushes)")
        assertTrue(fidTotal > Geometry.CFW_FID_RING, "the per-lens work should exceed the ring, was $fidTotal")
    }

    /** F1: the diag-flag clear resets the firmware's fid baseline; the host
     *  must resync with it, or the next delta manufactures an f_skip. */
    @Test
    fun clearDiagFlagsResyncsTheHostFidSequence(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val sim = GlassFirmwareSim()
            val t = SimTransport(sim, scope, SimTransport.Timing(instant = true))
            val done = ArrayList<TransportEvent.FlushDone>()
            val flags = ArrayList<Map<String, Boolean>>()
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                t.events.collect {
                    if (it is TransportEvent.FlushDone) synchronized(done) { done.add(it) }
                    if (it is TransportEvent.DiagFlags) synchronized(flags) { flags.add(it.flags) }
                }
            }
            val g = Gray8(640, 480)
            val full = Zl.encodeCfw(Pack.rect(g, Rect(0, 0, 640, 480)))
            t.start(full)
            t.submit(FlushRequest(listOf(DisplayOp.Keyframe(full)), 1, wide = true))
            g.fillRect(100, 100, 40, 20, 8 * 17)
            val p = Zl.encodeCfw(Pack.rect(g, Rect(100, 100, 40, 20)))
            repeat(4) { i -> t.submit(FlushRequest(listOf(DisplayOp.Delta(Rect(100 + 48 * i, 100, 40, 20), p)), 2L + i)) }
            waitFor { synchronized(done) { done.size } >= 5 }
            t.clearDiagFlags()
            // deltas after the clear must continue the FIRMWARE's sequence
            repeat(3) { i -> t.submit(FlushRequest(listOf(DisplayOp.Delta(Rect(100 + 48 * i, 200, 40, 20), p)), 10L + i)) }
            waitFor { synchronized(done) { done.size } >= 8 }
            assertTrue(synchronized(done) { done.all { it.ok } }, "a flush failed: ${done.filter { !it.ok }}")
            for (arm in Arm.entries) {
                assertTrue(sim.flags(arm).none { it.value }, "sticky flags on $arm after clearDiagFlags: ${sim.flags(arm)}")
            }
            assertTrue(synchronized(flags) { flags.none { f -> f.any { it.value } } }, "DiagFlags raised: $flags")
            t.stop()
        } finally {
            scope.cancel()
        }
    }

    /** Rollback marks what a lost flush touched UNKNOWN instead of restoring
     *  bytes: with flush A lost and a later flush B landed, the glass must
     *  still end equal to the truth once everything drains. */
    @Test
    fun lostFlushBetweenLandedOnesConvergesToTruth(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val sim = GlassFirmwareSim()
            val t = SimTransport(sim, scope, SimTransport.Timing(instant = true))
            val done = HashSet<Long>()
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                t.events.collect { if (it is TransportEvent.FlushDone) synchronized(done) { done.add(it.id) } }
            }
            t.start(Zl.encodeCfw(Pack.rect(Gray8(640, 480), Rect(0, 0, 640, 480))))
            val l = Layout()
            val comp = Compositor()
            comp.planes = listOf(Compositor.PlaneRegion(l.content, 8), Compositor.PlaneRegion(l.lens, 0))
            comp.composed.fillRect(l.content, 4 * 17)
            comp.composed.fillRect(l.lens, 12 * 17)
            comp.requestKeyframe("test")
            suspend fun ship(a: Compositor.Assembled) {
                val id = t.submit(FlushRequest(a.ops, a.epoch, "", wide = a.wide))
                waitFor { synchronized(done) { id in done } }
            }
            while (comp.hasPending || comp.needsKeyframe) ship(assertNotNull(comp.assembleFlush(5)))

            // A: a row highlight — assembled but LOST (never reaches the sim)
            comp.composed.fillRect(l.content.x, l.content.y + 40, l.content.w, 16, 15 * 17)
            comp.damage(Rect(l.content.x, l.content.y + 40, l.content.w, 16))
            val a = assertNotNull(comp.assembleFlush(5))
            // B: a slide of the band below the lens — LANDS
            val band = Rect(l.content.x, l.lens.bottom, l.content.w - Layout.RAIL_W, l.rowsBelow * Layout.ROW_H)
            val src = Rect(band.x, band.y + 32, band.w, band.h - 32)
            val dst = Rect(band.x, band.y, band.w, band.h - 32)
            comp.composed.fillRect(band.x, band.y + 64, band.w, 16, 9 * 17)   // something to move
            comp.damage(Rect(band.x, band.y + 64, band.w, 16))
            val moved = Gray8(src.w, src.h); moved.blit(comp.composed, src, 0, 0)
            comp.composed.blit(moved, Rect(0, 0, src.w, src.h), dst.x, dst.y)
            comp.composed.fillRect(band.x, band.bottom - 32, band.w, 32, 2 * 17)
            comp.declareShift(src, dst)
            comp.damage(Rect(band.x, band.bottom - 32, band.w, 32))
            val b = assertNotNull(comp.assembleFlush(5))
            ship(b)
            comp.rollback(a)          // A reported lost AFTER B landed
            while (comp.hasPending || comp.needsKeyframe) ship(assertNotNull(comp.assembleFlush(5)))

            // the glass must show the truth of the CURRENT frame
            for (left in booleanArrayOf(true, false)) {
                val glass = lens(sim, left)
                val expected = comp.expectedLens(left)
                for (y in 0 until 480) for (x in 0 until 640) {
                    assertEquals(expected[x, y], glass[x, y], "${if (left) "L" else "R"} ($x,$y) belief != glass")
                }
                val d = if (left) -8 else 8
                // the lost highlight row, at the content shift
                for (x in l.content.x + 16 until l.content.right - 16) {
                    assertEquals(15 * 17, glass[x + d, l.content.y + 44], "${if (left) "L" else "R"} highlight row missing at ${x + d}")
                }
            }
            t.stop()
        } finally {
            scope.cancel()
        }
    }

    private fun lens(sim: GlassFirmwareSim, left: Boolean): Gray8 {
        val ctx = if (left) sim.left else sim.right
        val g = Gray8(640, 480)
        for (y in 0 until 480) for (x in 0 until 640) {
            val b = ctx.panel[y * ctx.stride + (x shr 1)].toInt() and 0xFF
            val n = if (x and 1 == 0) b shr 4 else b and 0x0F
            g[x, y] = n * 17
        }
        return g
    }

    private suspend fun waitFor(cond: () -> Boolean) {
        waitUntil(10_000, 5, { "condition never became true" }) { cond() }
    }
}
