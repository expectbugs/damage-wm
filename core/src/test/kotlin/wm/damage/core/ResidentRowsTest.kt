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

    /** K4c items 2, 4 and 6, C4 K4F item 3 (§8.9 "Resident lists"): the highest gap; else the fewest lists whose removal makes one —
     *  the one used last kept wherever any other choice exists, among equal numbers the set whose most recently used member is
     *  the oldest, never one whose motion may draw; what can never fit evicts nothing; a holder is any key. */
    @Test
    fun theMapPlacesAndEvictsTheFewest_K4F() {
        val area = 1_000..9_999
        val m = ResidentRows()
        fun at(need: Int) = m.place(need, area)?.let { p -> p.end to p.evicted.map { it.key } }
        assertEquals(10_000 to emptyList<Any>(), at(4_000), "an empty map: from the top")
        m.hold("a", 6_000..9_999) {}; m.hold(listOf("a document"), 3_000..5_999) {}
        assertEquals(3_000 to emptyList<Any>(), at(1_998), "below them: ends at a word")
        assertEquals(10_000 to listOf<Any>("a"), at(3_500), "one of them is enough: the one not used last")
        m.use("a")
        assertEquals(6_000 to listOf<Any>(listOf("a document")), at(4_500), "and the other, once it is not the last used")
        m.use(listOf("a document")); assertEquals(6_000 to listOf<Any>(listOf("a document")), at(4_500), "the last used goes where no other choice makes the room"); m.use("a")
        assertEquals(10_000 to listOf<Any>(listOf("a document"), "a"), at(9_000), "both where it takes both")
        assertNull(at(9_004), "larger than the area")
        m.fired(7, ResidentRows.Sent(3_000..5_999, 12, 1))
        assertEquals(10_000 to listOf<Any>("a"), at(3_500), "never one whose motion may draw, whatever its age")
        assertNull(at(6_500)); assertTrue(m.waits(6_500, area), "it is a wait")
        m.body(7, 11); assertNull(at(6_500), "one step is still to be drawn")
        m.body(7, 12); assertEquals(10_000 to listOf<Any>(listOf("a document"), "a"), at(6_500), "ended")
        m.left("a"); assertEquals(10_000 to emptyList<Any>(), at(4_000), "a holder that left"); assertEquals(2, m.holders.size + 1)
        // fewer before older: three small old ones side by side, and one large one used since, none of them the last used
        val f = ResidentRows()
        f.hold("x", 8_000..8_999) {}; f.hold("y", 7_000..7_999) {}; f.hold("z", 6_000..6_999) {}; f.hold("big", 3_000..5_999) {}; f.hold("last", 1_000..2_999) {}
        assertEquals(6_000 to listOf<Any>("big"), f.place(2_800, area)?.let { p -> p.end to p.evicted.map { it.key } }, "one, though three older ones would do")
        assertEquals(10_000 to listOf<Any>("x"), f.place(1_800, area)?.let { p -> p.end to p.evicted.map { it.key } }, "one of one: the oldest whose room is enough")
    }

    /** C4 K4F item 3: the choice against every set of lists there is, over random maps: what [ResidentRows.place] evicts makes a gap, and no
     *  other set is better by the rule — the last used in it, then the number, then the age of its most recently used member. */
    @Test
    fun theChoiceIsTheBestOfEverySet_K4F() {
        val rnd = java.util.Random(21); val area = 0..9_999
        var evicting = 0; var lastGone = 0; var several = 0
        repeat(4_000) { round ->
            val m = ResidentRows()
            var at = 10_000
            val keys = ArrayList<Pair<Int, IntRange>>()
            while (keys.size < 6) { at -= if (rnd.nextInt(3) == 0) 4 * rnd.nextInt(500) else 0; val size = 4 * (100 + rnd.nextInt(800)); if (at - size < 0) break; keys += keys.size to (at - size until at); at -= size }
            for ((k, r) in keys.shuffled(rnd)) m.hold(k, r) {}
            if (keys.isNotEmpty() && rnd.nextInt(4) == 0) keys[rnd.nextInt(keys.size)].let { (_, r) -> m.fired(1, ResidentRows.Sent(r, 9, 1)) }
            val need = 4 * (50 + rnd.nextInt(1_600))
            fun gap(out: Set<Any>): Boolean { var top = 10_000; for (h in m.holders.filter { it.key !in out }.sortedByDescending { it.at.first }) { if (top - (h.at.last + 1) >= need) return true; top = h.at.first }; return top >= need }
            val last = m.holders.maxByOrNull { it.used }
            fun rank(s: List<ResidentRows.Held>) = Triple(if (last in s) 1 else 0, s.size, s.maxOfOrNull { it.used } ?: -1L)
            val all = (0 until (1 shl m.holders.size)).map { b -> m.holders.filterIndexed { i, _ -> b shr i and 1 == 1 } }
                .filter { s -> s.none { h -> m.holds(listOf(h.at)) != null } && gap(s.map { it.key }.toSet()) }
            val p = m.place(need, area)
            assertEquals(all.isNotEmpty(), p != null, "$round: a place exactly where one can be made")
            if (p == null) return@repeat
            assertTrue(gap(p.evicted.map { it.key }.toSet()), "$round: room")
            assertTrue(m.holders.filter { it !in p.evicted }.none { h -> p.end - need <= h.at.last && h.at.first < p.end }, "$round: over none that stays")
            val best = if (gap(emptySet())) Triple(0, 0, -1L) else all.map { rank(it) }.minWith(compareBy({ it.first }, { it.second }, { it.third }))
            assertEquals(best, rank(p.evicted), "$round: need $need of ${m.holders.map { it.at to it.used }}")
            if (p.evicted.isNotEmpty()) evicting++
            if (p.evicted.size > 1) several++
            if (last in p.evicted) lastGone++
        }
        println("K4F eviction: $evicting of 4,000 maps evict, $several several at once, $lastGone the last used")
        assertTrue(evicting > 1_000 && several > 200 && lastGone in 1 until evicting, "$evicting, $several, $lastGone")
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
        assertEquals(listOf(48, 48, 48, 32, 32, null, null), listOf(64, 60, 49, 48, 33, 32, 8).map { RowWindow.smaller(it) }, "the largest below it")
        for ((total, size) in listOf(65, 66, 70, 90, 127, 128, 129, 500).map { it to 64 } + listOf(65 to 48, 300 to 48, 65 to 32, 300 to 32) +
            listOf(64 to 48, 49 to 48, 50 to 32, 33 to 32)) {                  // C4 K4F: a list of 33 to 64 rows that does not fit whole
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
            // C4 K4F (b-5): and it moves at its margin, no later and no sooner
            assertEquals(listOf(true, false, false, true), listOf(w.margin - 1, w.margin, w.count - w.margin - 1, w.count - w.margin).map { c -> w.due(w.rowAt(c)) != null },
                "$total of $size: due exactly nearer than ${w.margin} to an end of its ${w.count} bound rows")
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

    /** §8.9 "A document on text rows": a document's window moves before a notch inside its bound lines would meet the
     *  staged edge — its margin is at least its lines a notch. 8 lines shown, windows of 32 (where the space is short), 48
     *  and 64 lines at 5, 7 and 8 lines a notch, each staged at a run's end (a figure there: the window clamped, its
     *  cursor anywhere from 0) and walked 60 notches into the run, each window's move booked before the next notch: from
     *  every cursor a whole notch stays inside the bound lines, down from the run's start and up from its end. */
    @Test
    fun aDocumentsMarginIsAtLeastItsStep_S2a() {
        val text = { i: Int -> i in 100 until 4_000 }
        for (cap in listOf(32, 48, 64)) for (step in listOf(5, 7, 8)) for (o in 0 until step) for (down in listOf(true, false)) {
            val what = "$cap lines, $step a notch, ${if (down) "down from the run's start" else "up from its end"} + $o"
            var top = if (down) 100 + o else 4_000 - 8 - o
            var w = assertNotNull(RowWindow.docAt(5_000, 8, top, cap, step, text), what)
            repeat(60) { k ->
                val c = assertNotNull(w.cursorOf(top), "$what, notch $k: the top line $top bound")
                val to = if (down) c + step else c - step
                assertTrue(to in 0 until w.count, "$what, notch $k: from cursor $c of ${w.count} the notch meets the staged edge (margin ${w.margin})")
                top += if (down) step else -step
                w.due(top)?.let { w = it }
            }
        }
    }
}
