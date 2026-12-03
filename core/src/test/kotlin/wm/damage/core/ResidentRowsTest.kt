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
import wm.damage.core.shell.RowWindow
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

    /** K4c items 2, 4 and 6 (§8.9 "Resident lists"): the highest gap; the least recently used leave, as many as it takes, never the one in
     *  front and never one whose motion may draw; what can never fit evicts nothing; a holder is any key. */
    @Test
    fun theMapPlacesAndEvictsTheLeastRecentlyUsed_K4c() {
        val area = 1_000..9_999
        val m = ResidentRows()
        fun at(need: Int, front: Any? = null) = m.place(need, area, front)?.let { p -> p.end to p.evicted.map { it.key } }
        assertEquals(10_000 to emptyList<Any>(), at(4_000), "an empty map: from the top")
        m.hold("a", 6_000..9_999) {}; m.hold(listOf("a document"), 3_000..5_999) {}
        assertEquals(3_000 to emptyList<Any>(), at(1_998), "below them: ends at a word")
        m.use("a")
        assertEquals(6_000 to listOf<Any>(listOf("a document")), at(4_500), "the least recently used leaves, its gap is enough")
        assertEquals(10_000 to listOf<Any>("a"), m.place(3_500, area, m.holders[1].key)?.let { p -> p.end to p.evicted.map { it.key } }, "never the one in front")
        assertEquals(10_000 to listOf<Any>(listOf("a document"), "a"), at(9_000), "as many as it takes")
        assertNull(at(9_000, "a"), "never at the front's cost"); assertNull(at(9_004), "larger than the area")
        m.fired(7, ResidentRows.Sent(3_000..5_999, 12, 1))
        assertEquals(10_000 to listOf<Any>("a"), at(3_500), "never one whose motion may draw, whatever its age")
        assertNull(at(4_500)); assertTrue(m.waits(4_500, area), "it is a wait")
        m.body(7, 11); assertNull(at(4_500), "one step is still to be drawn")
        m.body(7, 12); assertEquals(6_000 to listOf<Any>(listOf("a document")), at(4_500), "ended")
        m.left("a"); assertEquals(10_000 to emptyList<Any>(), at(4_000), "a holder that left"); assertEquals(2, m.holders.size + 1)
    }

    /** K4c item 3 (§8.9 "When a write waits"): released by the motion's end as RIGHT says it, by a closed burst's ack and by the next
     *  one where that one is lost; a fire of another staging ends the slot's earlier one; a range that does not meet goes. */
    @Test
    fun theHoldIsReleasedByTheEndOrALaterAck_K4c() {
        val m = ResidentRows(); val here = listOf(500..600); val s = ResidentRows.Sent(400..599, 8, 1)
        m.fired(3, s); assertEquals(3 to 400..599, m.holds(here)); assertNull(m.holds(listOf(600..700, 0..399)))
        m.submitted(20); m.flushed(19, true); assertNotNull(m.holds(here), "another flush's ack says nothing")
        m.flushed(20, false); assertNotNull(m.holds(here), "a lost one neither")
        m.submitted(21); m.flushed(21, true); assertNull(m.holds(here), "the next one's does")
        m.fired(4, s); m.body(3, null); assertNotNull(m.holds(here), "an earlier fire's end"); m.body(4, null); assertNull(m.holds(here))
        m.fired(5, s); m.fired(6, null); assertNull(m.holds(here), "the slot's next fire closed it")
        assertTrue(m.firedFrom(5) === s && m.firedFrom(6) == null)
        m.fired(8, s); m.motionsForgotten(); assertNull(m.holds(here), "a session start")
    }

    /** K4c item 5: the window's arithmetic, by a walk of notches and jumps over lists of every length — each table entry names the slot
     *  that holds its row, a gained row's slot alone is written, the cursor stands in the middle of the bound rows after a move. */
    @Test
    fun aLongListsWindowNamesItsRowsAcrossEveryMove_K4c() {
        val rnd = java.util.Random(4)
        assertEquals(listOf(48, 32, null), listOf(64, 48, 32).map { RowWindow.smaller(it) })
        for ((total, size) in listOf(65, 66, 70, 90, 127, 128, 129, 500).map { it to 64 } + listOf(65 to 48, 300 to 48, 65 to 32, 300 to 32)) {
            val w = RowWindow.of(total, wm.damage.core.geom.Layout(), 0, size)
            val held = IntArray(size) { w.rowOf(it) }
            var row = 0; var moves = 0
            repeat(3_000) {
                row = Math.floorMod(row + when (rnd.nextInt(40)) { 0 -> rnd.nextInt(total); in 1..24 -> 1; else -> -1 }, total)
                w.due(row)?.let { to ->
                    for (s in w.gained(to)) held[s] = to.rowOf(s)
                    w.first = to.first; moves++
                    assertEquals(w.count / 2, w.cursorOf(row), "$total: the cursor in the middle")
                }
                val c = assertNotNull(w.cursorOf(row))
                assertEquals(row, w.rowAt(c))
                for (i in listOf(c, c + w.lo, c + w.lo + w.hi)) assertEquals(Math.floorMod(w.first + i, total), held[w.slotAt(i)], "$total: entry $i")
                for (d in -w.lo..w.hi) assertEquals(Math.floorMod(row + d, total), held[w.slotAt(c + w.lo + d)], "$total: row $row${"%+d".format(d)} drawn")
            }
            assertTrue(moves > 20, "$total: $moves moves")
        }
        assertFailsWith<LintError>("a list the tables hold whole") { RowWindow(64, 0, 0, 3, 3) }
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
