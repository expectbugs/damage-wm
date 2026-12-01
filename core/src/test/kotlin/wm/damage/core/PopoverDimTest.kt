package wm.damage.core

import wm.damage.core.comp.Compositor
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Pack
import wm.damage.core.shell.PopoverDim
import wm.damage.core.transport.DisplayOp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage P2, the compositor's half of the dim (`Compositor.declareLut`; `FIRMWARE.md` §4, mode 22): one op, replayed on
 * both shadows by the truth's own function, so nothing else ships; a refused flush comes back from the truth; a dim
 * declared while cells are held waits with them and goes as one op at their release. The shell's half is
 * `OverlayCachedPaintTest`'s dim pins.
 */
class PopoverDimTest {
    private val content = Rect(0, 48, 640, 384)

    /** Sixteen blocks, one of each level, inside the content rect; keyframed and drained. */
    private fun fresh(): Compositor {
        val c = Compositor()
        c.v2 = true
        for (i in 0 until 16) c.composed.fillRect(Rect(i * 40, 100, 40, 40), i * 17)
        c.requestKeyframe("test")
        assertNotNull(c.assembleFlush(Geometry.rectBudget(3)), "the keyframe")
        var n = 0
        while (c.assembleFlush(Geometry.rectBudget(3)) != null) assertTrue(++n < 20, "the keyframe's follow-ups end")
        return c
    }

    private fun dim(c: Compositor) {
        PopoverDim.apply(c.composed, content)
        c.declareLut(content, PopoverDim.TABLE)
    }

    private fun levelsAgree(c: Compositor, what: String) {
        for (left in booleanArrayOf(true, false)) {
            val s = c.shadowForTest(left)
            for (y in content.y until content.bottom) for (x in content.x until content.right) {
                val want = Pack.level(c.composed[x, y]); val got = Pack.level(s[x, y])
                if (want != got) throw AssertionError("$what: ${if (left) "L" else "R"} ($x,$y) believes level $got, the truth is $want")
            }
        }
    }

    @Test
    fun aDeclaredDimShipsAsOneLutAndNothingElse() {
        val c = fresh()
        dim(c)
        val a = assertNotNull(c.assembleFlush(Geometry.rectBudget(3)), "the dim's flush")
        assertEquals(listOf("Lut"), a.ops.map { it::class.simpleName }, "one mode-22 op, no pixels")
        val op = a.ops.single() as DisplayOp.Lut
        assertEquals(content, op.left, "flat over the content (no plane under it)")
        assertEquals(PopoverDim.TABLE.toList(), op.table.toList())
        // P2G (the second review of P2, finding 1): every check above is relative to the table, so this is the one that
        // fails if the dim stops darkening — and it holds whatever values his eye tunes the table to (D15)
        assertTrue((0 until 16).all { PopoverDim.TABLE[it] <= it } && PopoverDim.TABLE[15] < 15,
            "a dim darkens: no level raised and the brightest lowered — the table is ${PopoverDim.TABLE.toList()}")
        levelsAgree(c, "after the replay")
        assertNull(c.assembleFlush(Geometry.rectBudget(3)), "nothing owed after it")
    }

    /** Pack pin 4: a refused flush carrying the LUT — its lens rects are marked unknown and the next flush repaints them
     *  from the truth (still dimmed). Watched: with the LUT's rects left out of the flush's touched list the next
     *  assembly finds shadow and truth agreeing and sends nothing, and the glass keeps its undimmed pixels. */
    @Test
    fun aRefusedDimComesBackFromTheTruth() {
        val c = fresh()
        dim(c)
        val a = assertNotNull(c.assembleFlush(Geometry.rectBudget(3)), "the dim's flush")
        c.rollback(a)
        val b = assertNotNull(c.assembleFlush(Geometry.rectBudget(3)), "a flush after the refusal")
        assertTrue(b.ops.any { it !is DisplayOp.Lut }, "the dimmed blocks go again from the truth: ${b.ops.map { it::class.simpleName }}")
        var n = 0
        while (c.assembleFlush(Geometry.rectBudget(3)) != null) assertTrue(++n < 20, "the repaint ends")
        levelsAgree(c, "after the repaint")
    }

    /**
     * P2F (the first review of P2, finding 3): a menu opened while a bound list's adopted motion still holds cells inside
     * the content (AF.7, `holdEnds`). The dim waits with the held cells — nothing of it, and nothing of the content, goes
     * while they are held — and at their release it goes as ONE op with no pixels behind it. Watched: the hold loop taking
     * the LUT in a round it then rolls back (the unfixed tree: the rollback marks the content unknown and never declares
     * the LUT again, so the release sent the dimmed blocks as pixels and no LUT).
     */
    @Test
    fun aDimDeclaredWhileCellsAreHeldGoesAsOneOpAtTheirRelease() {
        val c = fresh()
        val held = Rect(40, 100, 80, 40)                       // two of the blocks: a bound list's motion area
        c.holdEnds(listOf(Compositor.EndPlan(0, listOf(held to held), null, untilMs = 1_000L)), nowMs = 0L)
        dim(c)
        val a = c.assembleFlush(Geometry.rectBudget(3))
        assertTrue(a == null || a.ops.none { it is DisplayOp.Lut || (it is DisplayOp.Delta && it.box.overlaps(content)) },
            "nothing of the dim or the content while the cells are held: ${a?.ops?.map { it::class.simpleName }}")
        assertTrue(c.releaseDeferred(2_000L), "the held cells released at the motion's end")
        val b = assertNotNull(c.assembleFlush(Geometry.rectBudget(3)), "the release's flush")
        assertEquals(listOf("Lut"), b.ops.filter { it !is DisplayOp.PresentHint }.map { it::class.simpleName },
            "the dim goes at the release as one mode-22 op, no pixels")
        levelsAgree(c, "after the release")
        var n = 0
        while (c.assembleFlush(Geometry.rectBudget(3)) != null) assertTrue(++n < 20, "the release's follow-ups end")
        levelsAgree(c, "settled")
    }
}
