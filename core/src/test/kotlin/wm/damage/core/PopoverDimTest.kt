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
 * both shadows by the truth's own function, so nothing else ships; a refused flush comes back from the truth; off
 * contract 2 it is plain damage. The shell's half is `OverlayCachedPaintTest`'s dim pins.
 */
class PopoverDimTest {
    private val content = Rect(0, 48, 640, 384)

    /** Sixteen blocks, one of each level, inside the content rect; keyframed and drained. */
    private fun fresh(v2: Boolean = true): Compositor {
        val c = Compositor()
        c.v2 = v2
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

    @Test
    fun offContractTwoTheDimIsPlainDamage() {
        val c = fresh(v2 = false)
        dim(c)
        val a = assertNotNull(c.assembleFlush(Geometry.rectBudget(3)), "the dim's flush")
        assertTrue(a.ops.none { it is DisplayOp.Lut }, "no mode 22 on contract 1")
        var n = 0
        while (c.assembleFlush(Geometry.rectBudget(3)) != null) assertTrue(++n < 20, "the repaint ends")
        levelsAgree(c, "contract 1, after the repaint")
    }

    /** The table his eye judges on the glass (D15): ⌊level/2⌋, black stays black. */
    @Test
    fun theTableHalvesEachLevel() {
        assertEquals((0 until 16).map { it / 2 }, PopoverDim.TABLE.toList())
    }
}
