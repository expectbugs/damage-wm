package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import wm.damage.core.geom.LintError
import wm.damage.core.motion.Motion
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.ResidentRows
import wm.damage.core.transport.LinkState
import wm.damage.core.transport.rows
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.TextureCache

/**
 * Build C4 K3b (`FIRMWARE.md` §8.9; decisions D46): the conditions for text rows, and the fit's ROWS term. Context for
 * the reader: Adam's own glasses on his own firmware fork (display-rendering work on a personal device); nothing here
 * reaches a device.
 */
class ResidentRowsTest {
    /** §8.9: "ROWS is staged only with DamageCaps bit 12, a stored stage ≥ 6 in force and Global `Cached text` on"; D46
     *  item 9: a stage-6 session below 256 KiB keeps pictures. Each condition dropped in turn says why; the phone's gate in
     *  the DSL's file (D46 item 3) refuses the same session conditions. */
    @Test
    fun textRowsNeedBit12Stage6CachedTextAnd256KiB_K3b() {
        val ok = LinkState(damageContract = 2, damageFeatures = 0x1dff, flagsInForce = 0x7c, rowsStage = true, cacheSize = 256 * 1024)
        assertTrue(ok.rows)
        assertNull(ResidentRows.notInForce(ok, cachedText = true))
        Motion.rows(DamageMsg.Caps(2, 0x1dff), 0x7c, rowsStage = true)
        fun says(st: LinkState, cached: Boolean, words: String) {
            val why = assertNotNull(ResidentRows.notInForce(st, cached), "not in force: $words")
            assertTrue(words in why, "'$why' names $words")
        }
        says(ok.copy(damageFeatures = 0xdff), true, "bit 12")
        says(ok.copy(rowsStage = false), true, "stage 6")
        says(ok.copy(flagsInForce = 0x3c), true, "stage 6")
        says(ok, false, "Cached text")
        says(ok.copy(cacheSize = 160 * 1024), true, "160 KiB")
        says(ok.copy(flagsInForce = 0x6c), true, "without BIND")
        assertFailsWith<LintError>("no bit 12") { Motion.rows(DamageMsg.Caps(2, 0xdff), 0x7c, rowsStage = true) }
        assertFailsWith<LintError>("stage 5 armed") { Motion.rows(DamageMsg.Caps(2, 0x1dff), 0x7c, rowsStage = false) }
        assertFailsWith<LintError>("EFFECTS clear") { Motion.rows(DamageMsg.Caps(2, 0x1dff), 0x3c, rowsStage = true) }
    }

    /** D46 item 4: the fit's ROWS term is M0's measured 27.19 µs a glyph; a row's glyphs are its RUNs' codes but 0 and 32. */
    @Test
    fun theFitsRowsTermIsTheMeasuredRateAGlyph_K3b() {
        assertEquals(27.19, ListStaging.fastStepMs(0, 0, glyphs = 1000) - ListStaging.fastStepMs(0, 0), 1e-9)
        val b = TextureCache.Image(4, 6, ByteArray(24) { 15 }).encode()
        val g = Motion.Glyph.of(1024, b)
        val font = Motion.Font(2048, IntArray(224) { g.off4 }, listOf(g))
        val row = Motion.RowRecord(4096, 0, 8, listOf(
            Motion.Run(font, 0, 0, listOf(65 to 5, 32 to 3, 66 to 5, 0 to 2, 67 to 5)),
            Motion.FillItem(0, 7, 20, 1),
            Motion.Run(font, 30, 0, listOf(68 to 5))))
        assertEquals(4, ListStaging.rowGlyphs(row), "A, B, C and D; the space and code 0 draw nothing; a FILL is no glyph")
    }
}
