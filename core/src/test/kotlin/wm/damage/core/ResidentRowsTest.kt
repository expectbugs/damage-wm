package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import wm.damage.core.geom.LintError
import wm.damage.core.gfx.Gray8
import wm.damage.core.motion.Motion
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.ResidentRows
import wm.damage.core.shell.ResidentRows.Open
import wm.damage.core.shell.ResidentRows.Window
import wm.damage.core.shell.RowsStageKey
import wm.damage.core.shell.StagedRecord
import wm.damage.core.shell.Staging
import wm.damage.core.transport.LinkState
import wm.damage.core.transport.rows
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.TextureCache

/**
 * Build C4 K3b (`FIRMWARE.md` §8.9, §8.11; `TX-spec.md` §2.4; decisions D46): the phone's map of the text-row lists the
 * glasses hold, the binding on open, the hold of a write over an open instance's read range, the conditions for text
 * rows, and the fit's ROWS term. Context for the reader: Adam's own glasses on his own firmware fork (display-rendering
 * work on a personal device); nothing here reaches a device.
 */
class ResidentRowsTest {
    /** Main's region at 256 KiB with BIND (bytes [98,304, 229,376)), the first 4 KiB the head. */
    private val region = 98_304 until 229_376
    private val head = 4096
    private val lo = region.first + head

    private fun rec(name: String, off: Int, size: Int, state: StagedRecord.State = StagedRecord.State.PROVEN) =
        StagedRecord(RowsStageKey(this, off, name, "test's"), Gray8(1, 1), ByteArray(size)).also { it.off = off; it.state = state }

    private fun map(area: IntRange = region): ResidentRows = ResidentRows().also { it.begin(area, head) }

    /** Places [list] with [size] bytes and one proven record over its span. */
    private fun ResidentRows.put(list: String, size: Int, now: Long, front: String? = null, window: Window = Window(0, 8, 8, false)): ResidentRows.Placed {
        val p = assertNotNull(place(list, size, window, front, now), "$list placed")
        p.span.records = listOf(rec(list, p.span.off, p.span.size))
        return p
    }

    /** §8.9: "the least recently used goes first" — never the list in front, never the one bound on the glasses. */
    @Test
    fun theLeastRecentlyUsedListGoesFirstNeverTheFrontOrTheBound_K3b() {
        val m = map(region.first until lo + 3000)
        m.put("A", 1000, now = 1); m.put("B", 1000, now = 2); m.put("C", 1000, now = 3)
        m.open("A", now = 4)                          // A used again: B is now the least recently used
        val d = m.put("D", 1000, now = 5, front = "D")
        assertEquals(listOf("B"), d.evicted.map { it.list }, "the least recently used list goes, not the most recent")
        assertEquals(setOf("A", "C", "D"), m.resident.map { it.list }.toSet())
        assertEquals(lo + 1000, d.span.off, "D takes B's place (first fit above the head)")
        // the list in front and the bound one never go, whatever their age
        m.bound = "C"
        val e = m.put("E", 1000, now = 6, front = "A")
        assertEquals(listOf("D"), e.evicted.map { it.list }, "A is in front and C is bound: D goes")
        // nothing that may go: refused, and nothing changes
        val n = map(region.first until lo + 2000)
        n.put("P", 1000, now = 1); n.put("Q", 1000, now = 2); n.bound = "Q"
        assertNull(n.place("R", 1000, Window(0, 8, 8, false), front = "P", now = 3), "P in front, Q bound: no room")
        assertEquals(setOf("P", "Q"), n.resident.map { it.list }.toSet(), "a refused placement changes nothing")
        assertNull(n.place("R", 3000, Window(0, 8, 8, false), front = "R", now = 4), "larger than the area")
    }

    /** §8.9 / TX-spec §2.4: a long list keeps a window of at most 64 rows, centred on the cursor, rebased near its inner
     *  edges; a 65th row is never staged in a window. */
    @Test
    fun aWindowHoldsAtMost64RowsAndIsRebasedNearItsInnerEdges_K3b() {
        assertFailsWith<LintError>("a 65th row in a window") { Window(0, 65, 100, false) }
        val w = ResidentRows.window(200, 100, false)
        assertEquals(Window(68, 64, 200, false), w, "64 rows centred on the cursor")
        assertEquals(Window(0, 10, 10, false), ResidentRows.window(10, 3, false), "a short list whole")
        assertEquals(Window(136, 64, 200, false), ResidentRows.window(200, 199, false), "held inside a plain list")
        val r = ResidentRows.window(100, 2, true)
        assertEquals(Window(70, 64, 100, true), r, "wrapping on a ring")
        assertEquals(32, r.indexOf(2)); assertEquals(-1, r.indexOf(50))
        assertEquals(false, ResidentRows.rebaseDue(w, 100), "the middle")
        assertEquals(true, ResidentRows.rebaseDue(w, 70), "near the window's top, the list goes on above")
        assertEquals(true, ResidentRows.rebaseDue(w, 130), "near its bottom")
        assertEquals(true, ResidentRows.rebaseDue(w, 10), "outside it")
        val top = ResidentRows.window(200, 0, false)
        assertEquals(false, ResidentRows.rebaseDue(top, 0), "the list's own first row: nothing above to stage")
        assertEquals(false, ResidentRows.rebaseDue(Window(0, 10, 10, false), 9), "a whole list never")
        // a rebase places a new span; the old one is not free until the LIST naming the new one is sent (P9)
        val m = map(region.first until lo + 2500)
        m.put("L", 1000, now = 1, window = w)
        val again = m.put("L", 1000, now = 2, window = ResidentRows.window(200, 130, false))
        assertEquals(lo + 1000, again.span.off, "the old window's span is still held")
        assertNull(m.place("M", 1000, Window(0, 8, 8, false), front = "L", now = 3), "no room: L is in front and its old span is held")
        assertEquals(1, m.retire("L").size)
        assertEquals(lo, assertNotNull(m.place("M", 1000, Window(0, 8, 8, false), front = "L", now = 4)).span.off, "the retired span is free")
    }

    /** §8.11 (a): every release point clears the map (the registry's clear is the shell's at each one); §8.9: the list in
     *  front is staged again first, then the others by their last use. */
    @Test
    fun aReleasePointClearsTheMapAndTheFrontListIsStagedFirst_K3b() {
        val stage = Staging()
        val m = stage.rows
        m.begin(region, head)
        m.put("A", 1000, now = 1); m.put("B", 1000, now = 2); m.put("C", 1000, now = 3)
        m.open("A", now = 4); m.bound = "A"
        stage.clear()
        assertTrue(m.resident.isEmpty(), "no list is resident after a release point")
        assertNull(m.bound, "nothing is bound")
        assertNull(m.area, "the next session gives its area")
        assertEquals(listOf("B", "A", "C"), m.restageOrder("B"), "the front list first, then the most recently used")
        m.begin(region, head)
        assertIs<Open.Load>(m.open("A", now = 5), "a list the release point took loads again")
    }

    /** §8.11 (b): "a lost write: field 17 does not count it, the list is not offered" — a list is offered only when the
     *  count has proven its records and the head parts it may name; not resident, it loads. */
    @Test
    fun aListWhoseWriteIsNotCountedIsNotOffered_K3b() {
        val m = map()
        assertIs<Open.Load>(m.open("A", now = 1))
        val faces = rec("faces", m.headNext, 2048, StagedRecord.State.ACKED)
        m.appendHead(faces)
        val p = assertNotNull(m.place("A", 1000, Window(0, 8, 8, false), "A", now = 2))
        val r = rec("A", p.span.off, 1000, StagedRecord.State.SENT)
        p.span.records = listOf(r)
        for (s in listOf(StagedRecord.State.SENT, StagedRecord.State.ACKED)) {
            r.state = s
            assertIs<Open.Wait>(m.open("A", now = 3), "its write $s, not counted: not offered")
        }
        r.state = StagedRecord.State.PROVEN
        assertIs<Open.Wait>(m.open("A", now = 4), "the face block it may name is not counted: not offered")
        faces.state = StagedRecord.State.PROVEN
        assertEquals(p.span, assertIs<Open.Offer>(m.open("A", now = 5)).span, "both counted: offered")
        // a later append does not hold a list placed before it (its glyphs are not in it)
        m.appendHead(rec("faces+", m.headNext, 512, StagedRecord.State.ACKED))
        assertIs<Open.Offer>(m.open("A", now = 6))
        val q = assertNotNull(m.place("B", 1000, Window(0, 8, 8, false), "B", now = 7))
        q.span.records = listOf(rec("B", q.span.off, 1000))
        assertIs<Open.Wait>(m.open("B", now = 8), "B may name the append, which is not counted")
        assertFailsWith<LintError>("a head part past its room") { m.appendHead(rec("big", m.headNext, head)) }
    }

    /** §8.9: "a cache write that meets an open ROWS instance's read range — the whole interval, which with [faces][rows]
     *  spans every resident row between the face block and the farthest row named, not only the rows it names — waits". */
    @Test
    fun aWriteThatMeetsTheWholeReadRangeWaitsWhileTheMotionMayDraw_K3b() {
        val m = map()
        m.appendHead(rec("faces", m.headNext, 2048))
        val a = m.put("A", 1000, now = 1).span
        val b = m.put("B", 1000, now = 2).span
        assertNull(m.held(listOf(a.off until a.end), mayDraw = true), "nothing bound: nothing held")
        m.bound = "B"
        assertEquals(region.first until b.end, m.held(listOf(a.off + 100 until a.off + 200), mayDraw = true),
            "a write into A's rows, which B does not name, lies inside B's read range: it waits")
        assertNotNull(m.held(listOf(region.first + 16 until region.first + 32), mayDraw = true), "a write into the head waits")
        assertNotNull(m.held(listOf(b.end - 4 until b.end), mayDraw = true), "B's last byte")
        assertNull(m.held(listOf(b.end until b.end + 64), mayDraw = true), "past the farthest row named: it goes")
        assertNull(m.held(listOf(region.first - 64 until region.first), mayDraw = true), "below the area (the slots): it goes")
        assertNull(m.held(listOf(a.off until a.end), mayDraw = false), "no motion may draw: it goes")
        // a rebase of B: the read range covers its old span and the new one until the LIST naming the new one is sent
        val b2 = assertNotNull(m.place("B", 1000, Window(0, 8, 8, false), "B", now = 3)).span
        assertEquals(b.end, b2.off, "placed past the old span, which is still held")
        assertEquals(region.first until b2.end, m.readRange("B"))
        assertNotNull(m.held(listOf(b.off until b.off + 8), mayDraw = true), "the old span, which the motion may still read")
        m.retire("B")
        assertEquals(region.first until b2.end, m.readRange("B"))
    }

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
