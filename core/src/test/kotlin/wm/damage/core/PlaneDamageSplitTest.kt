package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.add
import wm.damage.core.comp.Compositor
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.transport.DisplayOp
import wm.damage.core.windows.music.*

/** The compositor's damage split keeps every delta on its own plane, and a plane change alone still renders. */
class PlaneDamageSplitTest {
    // ------------------------------------------------------------------ F1
    private fun shellPlanes(d: Int = 8): List<Compositor.PlaneRegion> {
        val l = Layout()
        val cd = minOf(d + 4, Layout.CONTENT_INSET_X)
        return listOf(
            Compositor.PlaneRegion(Rect(l.topBar.x, l.topBar.y, l.topBar.w, Layout.TOP_H + Layout.DIV_H), cd),
            Compositor.PlaneRegion(Rect(l.statusBar.x, l.bottomDivider.y, l.statusBar.w, Layout.DIV_H + Layout.STATUS_H), cd),
            Compositor.PlaneRegion(l.content, d),
            Compositor.PlaneRegion(l.lens, 0),
        )
    }

    /** Every pixel a delta covers must belong to the delta's own plane. */
    private fun assertOnItsOwnPlane(comp: Compositor, op: DisplayOp.Delta, where: String) {
        for (y in op.box.y until op.box.bottom step Geometry_Y) for (x in op.box.x until op.box.right step Geometry_X) {
            var pd = 0
            for (p in comp.planes.asReversed()) if (p.rect.contains(Rect(x, y, Geometry_X, Geometry_Y))) { pd = p.disparity; break }
            assertEquals(op.disparity, pd,
                "$where: delta ${op.box} ships d=${op.disparity} but ($x,$y) is plane d=$pd — " +
                    "those pixels land at the wrong shift on BOTH lenses, outside the scanned area, " +
                    "with belief and glass agreeing on the wrong thing")
        }
    }

    private fun drain(comp: Compositor, where: String, budget: Int = 5) {
        var n = 0
        while ((comp.hasPending || comp.needsKeyframe) && n++ < 40) {
            val f = comp.assembleFlush(budget) ?: break
            for (op in f.ops) if (op is DisplayOp.Delta) assertOnItsOwnPlane(comp, op, "$where flush$n")
        }
    }

    /** partition() step 1 merged the two plane-0 GUTTER rects into one
     *  full-width delta that carried the content plane at d=0. */
    @Test
    fun aFlatDeltaNeverCarriesAnotherPlanesPixels() {
        val l = Layout()
        val comp = Compositor()
        comp.planes = shellPlanes()
        comp.damageAll(); drain(comp, "seed")
        val g = comp.composed
        // both gutters + both bars + content + lens at once, over the budget
        g.fillRect(0, 60, 8, 100, 200); comp.damage(Rect(0, 60, 8, 100))
        g.fillRect(632, 60, 8, 100, 200); comp.damage(Rect(632, 60, 8, 100))
        g.fillRect(l.titleCell, 100); comp.damage(l.titleCell)
        g.fillRect(l.opCell, 100); comp.damage(l.opCell)
        g.fillRect(l.content.x + 20, l.content.y + 20, 200, 40, 130)
        comp.damage(Rect(l.content.x + 20, l.content.y + 20, 200, 40))
        g.fillRect(l.lens.x + 20, l.lens.y + 8, 200, 20, 200)
        comp.damage(Rect(l.lens.x + 20, l.lens.y + 8, 200, 20))
        drain(comp, "gutter+content")
    }

    /** coarsen() unions REMAINDER rects by row bands and knew nothing about
     *  the plane map: scattered gutter damage produced full-width d=0 bands. */
    @Test
    fun coarseningTheRemainderNeverCrossesAPlane() {
        val comp = Compositor()
        comp.planes = shellPlanes()
        comp.damageAll(); drain(comp, "seed")
        val g = comp.composed
        for (i in 0 until 40) {
            val y = 40 + i * 8
            g.fillRect(0, y, 8, 2, 200); comp.damage(Rect(0, y, 8, 2))
            g.fillRect(632, y, 8, 2, 200); comp.damage(Rect(632, y, 8, 2))
        }
        drain(comp, "scattered gutter")
    }

    private companion object {
        const val Geometry_X = 4
        const val Geometry_Y = 2
    }

    /** C2: a region whose PLANE changes re-renders even though not one nominal
     *  byte moved — the live depth preview depends on it. */
    @Test
    fun planeChangeWithoutPixelChangeStillRenders() {
        val comp = Compositor()
        val l = Layout()
        comp.composed.fillRect(l.content, 5 * 17)
        comp.planes = listOf(Compositor.PlaneRegion(l.content, 8), Compositor.PlaneRegion(l.lens, 0))
        comp.requestKeyframe("test")
        while (comp.hasPending || comp.needsKeyframe) assertNotNull(comp.assembleFlush(5))
        assertEquals(null, comp.assembleFlush(5), "clean after the keyframe")

        // depth notch: same pixels, new disparity for the content plane
        comp.planes = listOf(Compositor.PlaneRegion(l.content, 12), Compositor.PlaneRegion(l.lens, 0))
        assertTrue(comp.hasPending, "a plane change must schedule work")
        val deltas = ArrayList<DisplayOp.Delta>()
        val pairs = ArrayList<DisplayOp.StereoPair>()
        while (comp.hasPending) {
            val a = assertNotNull(comp.assembleFlush(5))
            for (op in a.ops) when (op) {
                is DisplayOp.Delta -> deltas.add(op)
                is DisplayOp.StereoPair -> pairs.add(op)
                else -> {}
            }
        }
        assertTrue(deltas.any { it.disparity == 12 }, "content must re-render at the new disparity: $deltas")
        assertTrue(deltas.none { it.disparity == 8 }, "nothing may still render at the old disparity")
        assertTrue(pairs.isNotEmpty(), "the old render's ghost columns need seam cleanup")
        // the stale columns [612,616) on L / [24,28) on R lie inside a black
        // pair (the whole seam strip is painted; black over black is a no-op)
        assertTrue(pairs.any { it.left.x <= 612 && it.left.right >= 616 && it.left.y <= 34 },
            "left ghost columns not cleaned: $pairs")
        assertTrue(pairs.any { it.right.x <= 24 && it.right.right >= 28 && it.right.y <= 34 },
            "right ghost columns not cleaned: $pairs")
        assertTrue(pairs.all { it.left.w <= 16 && it.right.w <= 16 }, "a seam strip wider than the shift budget: $pairs")
    }
}
