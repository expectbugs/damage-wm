package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import wm.damage.core.comp.CachedText
import wm.damage.core.comp.FillDraw
import wm.damage.core.comp.GlyphAtlas
import wm.damage.core.comp.IconDraw
import wm.damage.core.comp.PaintDraw
import wm.damage.core.comp.TextDraw
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.motion.Motion
import wm.damage.core.motion.MotionProgram
import wm.damage.core.motion.RowRecords
import wm.damage.core.motion.ScrollEffects
import wm.damage.core.gfx.Pack
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.sim.EffectsSim
import wm.damage.core.wire.DamageMsg
import wm.damage.core.text.Face
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer

/**
 * C4 K2/K3a: a list row as its ROWS record and the face block (`FIRMWARE.md` §8.4–§8.5). The record's layout is read
 * here by a decoder written from §8.4's text ([decode]), not by the encoder under test (the DSL's, decisions D17); the
 * expectations are written by hand from that text. K3a: PIECEs and FILLs from the paint, Main's real rows drawn by the
 * simulator from their laid bytes equal to their paint, the budget term the DSL's, and no code 1..31 in a record (D30).
 */
class RowRecordsTest {
    /** Faces that differ in size: ink height = the size, advance = half of it (a bold face [wide] px), a pair kerning
     *  ("To" −2, a vowel after a consonant −1), glyph shapes that differ by code. */
    class SizedText(private val wide: Int = 140) : TextRasterizer {
        private fun adv(font: FontSpec) = if (font.bold) wide else maxOf(4, font.sizePx / 2)
        override fun measure(text: String, font: FontSpec): Int {
            var w = 0
            var prev: Char? = null
            for (ch in text) { prev?.let { w += kern(it, ch, font) }; w += adv(font); prev = ch }
            return w
        }
        override fun metrics(font: FontSpec) = FontMetrics(font.sizePx * 3 / 4, font.sizePx - font.sizePx * 3 / 4, font.sizePx + 2)
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
            var px = x
            var prev: Char? = null
            for (ch in text) {
                prev?.let { px += kern(it, ch, font) }
                prev = ch
                if (ch != ' ') surface.fillRect(px, y + 1, adv(font) - 2, 2 + ch.code % (font.sizePx - 3), level)
                px += adv(font)
            }
        }
        override fun covers(text: String, font: FontSpec) = text.all { it.code in 32..255 && it.code != 127 }
        override fun kern(a: Char, b: Char, font: FontSpec): Int = when {
            a == 'T' && b == 'o' -> -2
            b in "aeiou" && a !in "aeiou " -> -1
            else -> 0
        }
    }

    private val small = FontSpec(Face.SYSTEM, 12)
    private val main = ScrollEffects.NOISE_FACE                       // system 18
    private val wide = FontSpec(Face.SYSTEM, 14, bold = true)

    /** A v2 atlas holding [faces] with exactly the codes given, live in a recorder. */
    private class Rig(faces: Map<FontSpec, String>) {
        val base = SizedText()
        val atlas = GlyphAtlas(base, v2 = true)
        val ct = CachedText(base)
        init {
            for ((spec, codes) in faces) assertTrue(atlas.add(spec, java.util.BitSet().also { b -> codes.forEach { b.set(it.code) } }), "packed $spec")
            ct.atlas = atlas; ct.live = faces.keys
        }
        val entries: Map<FontSpec, GlyphAtlas.Entry> = faces.keys.associateWith { atlas.entry(it)!! }
        /** A row's paint into a [w]×[h] picture through the survey: the picture and what its paint recorded, in order. */
        fun paint(w: Int, h: Int, block: (Gray8) -> Unit): Pair<Gray8, List<PaintDraw>> {
            val g = Gray8(w, h)
            val paint = ArrayList<PaintDraw>()
            ct.survey(g, false, { block(g) }, paint = paint)
            return g to paint
        }
        fun describe(index: Int, p: Pair<Gray8, List<PaintDraw>>) = RowRecords.describe("Test", index, p.first, p.second, entries, ct::kernOf)
    }

    // ------------------------------------------------------------------ §8.4 read from its text
    private class DItem(val type: Int, val opt: Int, val ref: Int, val x: Int, val y: Int, val n: Int = 0, val reserved: Int = 0,
                        val pairs: List<Pair<Int, Int>> = emptyList(), val w: Int = 0, val h: Int = 0)
    private class DRec(val len: Int, val top: Int, val h: Int, val items: List<DItem>)

    private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun s16(b: ByteArray, at: Int) = u16(b, at).toShort().toInt()

    /** `len u16 · top s8 · h u8`, then items filling exactly len: RUN `1 · opt · font u16 · x s16 · y s16 · n u8 · 0 u8 ·
     *  n × { code u8 · adv s8 }`, PIECE `2 · opt · rec u16 · x s16 · y s16`, FILL `3 · opt · x s16 · y s16 · w u16 · h u8 ·
     *  0 u8`. Every u16/s16 at an even offset. */
    private fun decode(b: ByteArray, at: Int = 0): DRec {
        val len = u16(b, at)
        val items = ArrayList<DItem>()
        var p = at + 4
        while (p < at + len) {
            assertEquals(0, (p - at) % 2, "an item starts at an even offset")
            val opt = b[p + 1].toInt() and 0xFF
            when (b[p].toInt() and 0xFF) {
                1 -> { val n = b[p + 8].toInt() and 0xFF
                    items += DItem(1, opt, u16(b, p + 2), s16(b, p + 4), s16(b, p + 6), n, b[p + 9].toInt() and 0xFF,
                        (0 until n).map { k -> (b[p + 10 + 2 * k].toInt() and 0xFF) to b[p + 11 + 2 * k].toInt() })
                    p += 10 + 2 * n }
                2 -> { items += DItem(2, opt, u16(b, p + 2), s16(b, p + 4), s16(b, p + 6)); p += 8 }
                3 -> { items += DItem(3, opt, 0, s16(b, p + 2), s16(b, p + 4), w = u16(b, p + 6), h = b[p + 8].toInt() and 0xFF,
                        reserved = b[p + 9].toInt() and 0xFF); p += 10 }
                else -> throw AssertionError("item type ${b[p]} at ${p - at}")
            }
        }
        assertEquals(at + len, p, "the items fill exactly len")
        return DRec(len, b[at + 2].toInt(), b[at + 3].toInt() and 0xFF, items)
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    // ------------------------------------------------------------------ the layout
    /** A small row's bytes as §8.4's text gives them, written by hand: RUN at 10 + 2n with the reserved byte, PIECE 8,
     *  FILL 10, len counting the 4-byte header, the band the union of the items' heights. */
    @Test
    fun aSmallRowsBytesAreSection84sLayout() {
        val rig = Rig(mapOf(small to "Ab"))
        val piece = RowRecords.Piece(3, 2, bytes(0, 15, 0, 7, 7, 7), x = -10, y = 3, level = 4)
        val row = RowRecords.Row("Test", 0, listOf(
            RowRecords.Run(small, 5, -2, 9, intArrayOf('A'.code, 'b'.code), intArrayOf(7, 6)),
            piece,
            RowRecords.Fill(1, 4, 300, 7, 15)))
        val faces = RowRecords.faceBlock(1024, listOf(row), rig.entries, null)
        val font = faces.fonts.getValue(small).off4
        val rec = faces.pieceOf(piece)!!.off4
        val lineH = rig.entries.getValue(small).lineH
        assertEquals(12, lineH)
        // band: RUN [-2, 10), PIECE [3, 5), FILL [4, 11) -> top -2, h 13
        val want = bytes(36, 0, 0xFE, 13,
            1, 9, font and 0xFF, font shr 8, 5, 0, 0xFE, 0xFF, 2, 0, 'A'.code, 7, 'b'.code, 6,
            2, 4, rec and 0xFF, rec shr 8, 0xF6, 0xFF, 3, 0,
            3, 15, 1, 0, 4, 0, 0x2C, 0x01, 7, 0)
        val got = RowRecords.record(row, faces, 777)
        assertEquals(want.size, got.length)
        assertEquals(want.toList(), got.bytes.toList(), "§8.4's bytes")
        assertEquals(-2, got.top); assertEquals(13, got.h)
    }

    /** Encode, then read back by §8.4's text: every field of every item is the description's. */
    @Test
    fun aRecordReadsBackAsItsDescription() {
        val rig = Rig(mapOf(small to "Total 9", main to "Row 7"))
        val row = rig.describe(2, rig.paint(220, 30) { g ->
            rig.ct.draw(g, 3, 2, "Total 9", small, 255)
            rig.ct.draw(g, 90, 6, "Row 7", main, 136)
        })
        val laid = RowRecords.lay(4096, listOf(row), rig.entries, null)
        val r = laid.records.single()
        val d = decode(laid.bytes, r.off4 * 4 - laid.at)
        assertEquals(r.length, d.len)
        assertEquals(row.items.size, d.items.size)
        for ((it, di) in row.items.zip(d.items)) {
            it as RowRecords.Run
            assertEquals(1, di.type); assertEquals(it.level, di.opt); assertEquals(0, di.reserved)
            assertEquals(laid.faces.fonts.getValue(it.face).off4, di.ref)
            assertEquals(it.x, di.x); assertEquals(it.y, di.y); assertEquals(it.codes.size, di.n)
            assertEquals(it.codes.toList(), di.pairs.map { p -> p.first }); assertEquals(it.advs.toList(), di.pairs.map { p -> p.second })
        }
        assertEquals(listOf(15, 8), d.items.map { it.opt }, "L is the paint level's 4-bit top")
        assertEquals(0, laid.faces.bytes.size % 4); assertEquals(laid.at + laid.faces.bytes.size, laid.records.first().off4 * 4, "[faces][rows]")
    }

    /** adv_k = w_k + kern(c_k, c_k+1), `CachedText.blit`'s pen: the advances add up to the pen blit returns, and a kerned
     *  pair's adv is not its glyph's width. */
    @Test
    fun aKernedRunsAdvancesAreBlitsPen() {
        val rig = Rig(mapOf(main to "Total"))
        val row = rig.describe(0, rig.paint(200, 24) { g -> rig.ct.draw(g, 4, 2, "Total", main, 255) })
        val run = row.items.single() as RowRecords.Run
        val e = rig.entries.getValue(main)
        val w = run.codes.map { e.images[it - 32].w }
        assertEquals(listOf(w[0] - 2, w[1], w[2] - 1, w[3], w[4]), run.advs.toList(), "To −2, ta −1 ride the advances")
        assertEquals(CachedText.blit(Gray8(200, 24), 4, 2, "Total", e, 255, rig.ct.kernOf(main)), run.advs.sum(), "blit's pen")
    }

    /** Items keep the order they were painted in: a record is never grouped by item type. */
    @Test
    fun itemsKeepPaintOrder() {
        val rig = Rig(mapOf(small to "ab", main to "WW"))
        val row = RowRecords.Row("Test", 1, listOf(
            RowRecords.Fill(0, 0, 4, 4, 3),
            RowRecords.Run(small, 0, 0, 15, intArrayOf('a'.code), intArrayOf(6)),
            RowRecords.Piece(2, 2, bytes(1, 2, 3, 4), 0, 0, 15),
            RowRecords.Run(main, 0, 0, 15, intArrayOf('W'.code), intArrayOf(9))))
        val laid = RowRecords.lay(0, listOf(row), rig.entries, null)
        assertEquals(listOf(3, 1, 2, 1), decode(laid.bytes, laid.records.single().off4 * 4).items.map { it.type })
        // from a paint: a run drawn over an earlier one stays after it (a later item draws over an earlier one, §8.5)
        val painted = rig.describe(1, rig.paint(80, 24) { g ->
            rig.ct.draw(g, 0, 0, "WW", main, 85)
            rig.ct.draw(g, 3, 2, "ab", small, 255)
        })
        assertEquals(listOf(main, small), painted.items.map { (it as RowRecords.Run).face })
    }

    /** §8.5's ordinal j counts every code of the record's RUNs, codes 0 and 32 included: a space stays a code of its run. */
    @Test
    fun aRunsOrdinalsCountSpaces() {
        val rig = Rig(mapOf(main to "ab cd"))
        val row = rig.describe(3, rig.paint(160, 24) { g -> rig.ct.draw(g, 2, 2, "ab cd", main, 255) })
        val laid = RowRecords.lay(0, listOf(row), rig.entries, null)
        val d = decode(laid.bytes, laid.records.single().off4 * 4).items.single()
        assertEquals(5, d.n, "n counts the space")
        assertEquals("ab cd".map { it.code }, d.pairs.map { it.first })
    }

    /** The ink stays in the band (§8.4): with an alphabet, a RUN's ih is the tallest of its glyphs AND of the alphabet's
     *  glyphs in its font — here the noise glyphs of system 18, taller than a 12-px face. */
    @Test
    fun theBandCoversTheAlphabetGlyphsOfEachRunsFont() {
        val rig = Rig(mapOf(small to "ab"))
        val row = rig.describe(0, rig.paint(80, 30) { g -> rig.ct.draw(g, 0, 3, "ab", small, 255) })
        val noise = ScrollEffects.noiseRecords(rig.base, "test")
        assertEquals(18, noise.first()[1].toInt() and 0xFF, "the noise glyphs are 18 tall")
        val plain = RowRecords.lay(0, listOf(row), rig.entries, null).records.single()
        assertEquals(3 to 12, plain.top to plain.h, "without an alphabet: the face's glyphs")
        val roles = RowRecords.lay(0, listOf(row), rig.entries, noise).records.single()
        assertEquals(3 to 18, roles.top to roles.h, "with one: the alphabet's glyphs in the RUN's font too")
    }

    /** Every code a RUN names, and every alphabet code, is a real glyph record in the face block: a named code its own
     *  copy of the atlas's image (never the tofu, never another code's), an alphabet code the face packs its own copy,
     *  another its noise glyph; tables are 224 entries; every record is 4-byte aligned. */
    @Test
    fun everyCodeARunNamesMapsToItsOwnCopy() {
        val rig = Rig(mapOf(main to "Row A7", small to "Bb"))
        val row = rig.describe(5, rig.paint(200, 24) { g ->
            rig.ct.draw(g, 2, 2, "Row A7", main, 255)
            rig.ct.draw(g, 120, 4, "Bb", small, 255)
        })
        val noise = ScrollEffects.noiseRecords(rig.base, "test")
        val laid = RowRecords.lay(8192, listOf(row), rig.entries, noise)
        val b = laid.bytes
        fun rec(off4: Int): ByteArray {
            val at = off4 * 4 - laid.at
            assertTrue(at >= 0 && at + 2 < b.size, "off4 $off4 lies in the block")
            val w = b[at].toInt() and 0xFF; val h = b[at + 1].toInt() and 0xFF
            assertTrue(w > 0 && h > 0, "off4 $off4 names a record, not the guard")
            return b.copyOfRange(at, at + 2 + (wm.damage.core.motion.Motion.rleTokens(b, at + 2, w * h)!!.sumOf { it[1] }))
        }
        val d = decode(b, laid.records.single().off4 * 4 - laid.at)
        for (it in d.items) {
            val face = if (it.pairs.first().first == 'R'.code) main else small
            val e = rig.entries.getValue(face)
            val table = it.ref * 4 - laid.at
            assertEquals(0, table % 4)
            fun entry(c: Int) = u16(b, table + 2 * (c - 32))
            for ((c, _) in it.pairs) if (c != 32) {
                assertTrue(e.packs(c.toChar()))
                assertEquals(e.images[c - 32].encode().toList(), rec(entry(c)).toList(), "code $c of $face is its own copy")
            }
            for ((k, c) in ScrollEffects.NOISE_CODES.withIndex())
                assertEquals((if (e.packs(c.toChar())) e.images[c - 32].encode() else noise[k]).toList(), rec(entry(c)).toList(),
                    "alphabet code $c in $face")
            val named = it.pairs.map { p -> p.first }.toSet() + ScrollEffects.NOISE_CODES.toSet()
            for (c in 33..255) if (c !in named) assertEquals(0, entry(c), "an entry nothing names is the zero guard")
        }
        assertEquals(setOf(main, small), laid.faces.fonts.keys)
        assertEquals(ScrollEffects.NOISE_CODES.toList(), laid.faces.alphabet!!.codes.toList())
    }

    /** Each thing a row's paint can hold that a record cannot is refused loudly, the row named. */
    @Test
    fun eachCaseARecordCannotHoldIsRefusedWithTheRowNamed() {
        val rig = Rig(mapOf(main to "Row 7", wide to "Wi"))
        fun refused(why: String, block: () -> Unit) {
            val e = assertFailsWith<LintError>(why) { block() }
            assertTrue("row 4 of Test" in (e.message ?: ""), "$why names the row: ${e.message}")
        }
        // text the host drew (a code the face does not pack) is no refusal since C4 K3F (D85 1 (a)): its own PIECE beside the
        // run, and nothing else — what the host draws inside a text draw is no fill of the row's
        val host = rig.describe(4, rig.paint(160, 24) { g -> rig.ct.draw(g, 2, 2, "Row 7z", main, 255) })
        assertEquals(listOf("Row 7", "a PIECE"), host.items.map { if (it is RowRecords.Run) String(CharArray(it.codes.size) { k -> it.codes[k].toChar() }) else if (it is RowRecords.Piece) "a PIECE" else "$it" })
        // ink written past the atlas's runs, IconPaint.blit and Gray8.fillRect (a pixel set by hand): no item records it
        refused("a pixel set by hand") { rig.describe(4, rig.paint(160, 24) { g -> rig.ct.draw(g, 2, 2, "Row 7", main, 255); for (x in 0 until 160) g[x, 22] = 255 }) }
        // a run the survey's keep rule dropped (its box leaves the temp): painted clipped and, since C4 K4b, recorded as the
        // ink it left there — a PIECE of its own, no run
        assertEquals(listOf(true), rig.describe(4, rig.paint(160, 24) { g -> rig.ct.draw(g, 2, 12, "Row", main, 255) }).items.map { it is RowRecords.Piece }, "a cut run's ink")
        // ink cut at the row's box: the temp cropped as `ListStaging.paintStripRow` crops it
        refused("a run cut at the box") {
            val (g, runs) = rig.paint(160, 24) { g -> rig.ct.draw(g, 4, 2, "Row 7", main, 255) }
            val c = Gray8(150, 24).also { o -> for (y in 0 until 24) for (x in 0 until 150) o[x, y] = g[x + 10, y] }
            val moved = runs.map { d -> d as TextDraw; TextDraw(Rect(d.rect.x - 10, d.rect.y, d.rect.w, d.rect.h), d.text, d.spec, d.x - 10, d.y, d.level) }
            RowRecords.describe("Test", 4, c, moved, rig.entries, rig.ct::kernOf)
        }
        // a face the entries do not hold
        refused("a face not held") {
            val p = rig.paint(160, 24) { g -> rig.ct.draw(g, 2, 2, "Row 7", main, 255) }
            RowRecords.describe("Test", 4, p.first, p.second, rig.entries - main, rig.ct::kernOf)
        }
        // an adv outside s8 (a 140-px glyph)
        refused("an adv past s8") { rig.describe(4, rig.paint(400, 24) { g -> rig.ct.draw(g, 0, 2, "Wi", wide, 255) }) }
        // a code outside 0, 32..255 in a run
        refused("a code past 255") {
            val p = rig.paint(160, 24) { g -> rig.ct.draw(g, 2, 2, "Row 7", main, 255) }
            val d = p.second.first() as TextDraw
            RowRecords.describe("Test", 4, p.first, listOf(TextDraw(d.rect, "Rā", d.spec, d.x, d.y, d.level)), rig.entries, rig.ct::kernOf)
        }
        // the record's own ranges
        val faces = RowRecords.faceBlock(0, emptyList(), rig.entries, null)
        fun rec(vararg items: RowRecords.Item) = RowRecords.record(RowRecords.Row("Test", 4, items.toList()), faces, 0)
        refused("a band top past s8") { rec(RowRecords.Fill(0, 200, 4, 4, 15)) }
        refused("a band past 255 rows") { rec(RowRecords.Fill(0, 0, 4, 200, 15), RowRecords.Fill(0, 100, 4, 200, 15)) }
        refused("a FILL of width 0") { rec(RowRecords.Fill(0, 0, 0, 4, 15)) }
        refused("a face not in the block") { rec(RowRecords.Run(main, 0, 0, 15, intArrayOf('R'.code), intArrayOf(9))) }
        refused("a PIECE not in the block") { rec(RowRecords.Piece(1, 1, bytes(1), 0, 0, 15)) }
        refused("a run of no codes") { rec(RowRecords.Run(main, 0, 0, 15, IntArray(0), IntArray(0))) }
        refused("a code the face does not pack, in the face block") {
            RowRecords.faceBlock(0, listOf(RowRecords.Row("Test", 4, listOf(RowRecords.Run(main, 0, 0, 15, intArrayOf('z'.code), intArrayOf(9))))), rig.entries, null)
        }
        refused("an x past s16") { rec(RowRecords.Fill(40000, 0, 4, 4, 15)) }
        assertFailsWith<LintError>("a PIECE taller than a v2 record") { RowRecords.Piece(1, 2049, ByteArray(2049), 0, 0, 15) }
    }

    /** §8.5's GLYPHS ROWS term counted by hand on one laid record, through the DSL's own count (decisions D17: one
     *  implementation; K2's second count is gone): a 1-row plain table named (first 0) less the same program naming
     *  nothing (first 1, §8.4: adds nothing to the budget) is the row's term — 64 for the row; a RUN 64 + Σ over codes
     *  but 0 and 32 of (16·Lg + 10·g + 64); a PIECE 16·L + 10·w·h + 64 (its private record's RLE); a FILL min(w, Wa)·
     *  min(h, Ha) + 64; with a role, each code's Lg and g over its glyph and the alphabet's glyphs in its font. */
    @Test
    fun theBudgetTermOfALaidRecordIsSection85sTermsByHand() {
        val rig = Rig(mapOf(small to "ab"))
        val e = rig.entries.getValue(small)
        val pic = ByteArray(15) { (it % 16).toByte() }
        val row = RowRecords.Row("Test", 0, listOf(
            RowRecords.Run(small, 0, 0, 15, intArrayOf('a'.code, 32, 'b'.code), intArrayOf(6, 6, 6)),
            RowRecords.Piece(5, 3, pic, 20, 0, 15),
            RowRecords.Fill(0, 0, 900, 40, 7)))
        val noise = ScrollEffects.noiseRecords(rig.base, "test")
        val laid = RowRecords.lay(4096, listOf(row), rig.entries, noise)
        val tb = Motion.RowTable((laid.at + laid.bytes.size) / 4, 40, laid.records, alphabet = laid.faces.alphabet)
        val fx = Motion.effects(DamageMsg.Caps(2, 0x3dff), 0x7c)
        fun term(role: Int, nN: Int): Long {
            fun prog(first: Int): MotionProgram = Motion.program2(16000, fx) {
                track(Rect(0, 0, 640, 30), Motion.Backdrop.Level(0)) { rows(tb, 1, first = first, n = 6, role = role, noise = nN) }
            }
            return prog(0).cost() - prog(1).cost()
        }
        fun rle(rec: ByteArray, head: Int) = rec.size - head
        val glyph = mapOf('a'.code to e.images['a'.code - 32].encode(), 'b'.code to e.images['b'.code - 32].encode())
        val pieceRle = rle(wm.damage.core.wire.TextureCache.Image2(5, 3, pic).encode(), 4)
        val wa = 640; val ha = 30
        val piece = 16L * pieceRle + 10L * 5 * 3 + 64
        val fill = 640L * 30 + 64
        val plainRun = 64L + glyph.values.sumOf { g -> 16L * rle(g, 2) + 10L * (g[0].toInt() and 0xFF) * (g[1].toInt() and 0xFF) + 64 }
        assertEquals(64 + plainRun + piece + fill, term(0, 0))
        // with a role: the small face packs none of the alphabet, so each code's set is its glyph and the 16 noise glyphs
        val lgN = noise.maxOf { rle(it, 2) }
        val gN = noise.maxOf { (it[0].toInt() and 0xFF) * (it[1].toInt() and 0xFF) }
        val roleRun = 64L + glyph.values.sumOf { g -> 16L * maxOf(rle(g, 2), lgN) + 10L * maxOf((g[0].toInt() and 0xFF) * (g[1].toInt() and 0xFF), gN) + 64 }
        assertTrue(roleRun > plainRun, "the alphabet raises the RUN's term")
        assertEquals(64 + roleRun + piece + fill, term(2, 2))
        assertEquals(wa * ha, 640 * 30)
    }

    // ------------------------------------------------------------------ K3a: Main's rows from their paint
    /** The paint's draws moved by ([dx], [dy]) — a picture's crop (`ListStaging.paintStripRow`, `paintBandForm`). */
    private fun moved(p: List<PaintDraw>, dx: Int, dy: Int): List<PaintDraw> = p.map { d ->
        when (d) {
            is TextDraw -> TextDraw(Rect(d.rect.x + dx, d.rect.y + dy, d.rect.w, d.rect.h), d.text, d.spec, d.x + dx, d.y + dy, d.level)
            is IconDraw -> IconDraw(d.x + dx, d.y + dy, d.w, d.h, d.levels)
            is FillDraw -> FillDraw(Rect(d.rect.x + dx, d.rect.y + dy, d.rect.w, d.rect.h), d.v)
        }
    }

    /** Main at [height] through its cached text (the phone's with `Cached text` on), each row painted as the staging
     *  paints it — its strip-row form and its band form — through a survey that keeps the paint: (picture, row) pairs. */
    private class MainRows(val entries: Map<FontSpec, GlyphAtlas.Entry>, val rows: List<Pair<Gray8, RowRecords.Row>>, val refused: List<String>)

    /** [refusals]: a row the description refuses is kept as its message instead of failing the call. */
    private fun mainRows(height: Int, rows: List<wm.damage.core.shell.DamageWindow> = MainLocalCheck.sampleRows(), refusals: Boolean = false,
                         text: TextRasterizer = wm.damage.core.motion.BoxFace): MainRows {
        val rig = MainLocalCheck.MainRig(text, height, rows, cached = true)
        val ct = rig.cachedText!!
        val entries = wm.damage.core.shell.MainSurface.FACES.associateWith { ct.atlas!!.entry(it)!! }
        val l = rig.layout
        val out = ArrayList<Pair<Gray8, RowRecords.Row>>()
        val refused = ArrayList<String>()
        fun add(pic: Gray8, describe: () -> RowRecords.Row) {
            try { out += pic to describe() } catch (e: LintError) { if (!refusals) throw e; refused += e.message ?: "" }
        }
        for (i in rows.indices) {
            val strip = ArrayList<PaintDraw>()
            val s = ListStaging.paintStripRow(rig.view, l, i) { g, b -> ct.survey(g, false, b, paint = strip); Unit }
            add(s) { RowRecords.describe("Main", i, s, moved(strip, -l.content.x, 0), entries, ct::kernOf) }
            val band = ArrayList<PaintDraw>()
            val b = ListStaging.paintBandForm(rig.view, rig.kit, l, i) { g, blk -> ct.survey(g, false, blk, paint = band); Unit }
            add(b) { RowRecords.describe("Main band", i, b, moved(band, -l.lens.x, -l.lens.y), entries, ct::kernOf) }
        }
        return MainRows(entries, out, refused)
    }

    /** Row [q] of [laid] (with a row table after it) drawn by the simulator over level 0 at lvl(t) 15, role 0, at the
     *  origin of a [w]×[h] area: the 4-bit levels (§8.5). */
    private fun drawnBySim(laid: RowRecords.Laid, q: Int, w: Int, h: Int): ByteArray {
        val cache = ByteArray(256 * 1024)
        laid.bytes.copyInto(cache, laid.at)
        val tb = Motion.RowTable((laid.at + laid.bytes.size + 3) / 4, 0, laid.records, alphabet = laid.faces.alphabet)
        tb.bytes.copyInto(cache, tb.off4 * 4)
        val rows = EffectsSim.walkRows(cache, tb.off4 * 4, q, 1, 0, 0, EffectsSim.Reads(0, 0)) ?: throw AssertionError("the walk refuses row $q (5)")
        val buf = ByteArray(320 * 480)
        EffectsSim.rows(buf, 320, Rect(0, 0, w, h), rows, 0, 4, 0, 0, 0, 15)
        return ByteArray(w * h) { p -> EffectsSim.nib(buf, 320, p % w, p / w).toByte() }
    }

    /** K3a (decisions D17 l.225–229, D46 item 1): every row of Main as the shell paints it — its icon through
     *  `IconPaint.blit` (a PIECE, its picture a private copy), its progress blocks and continuation mark through
     *  `Gray8.fillRect` (FILLs), its text through the atlas (RUNs) — in both forms, at two heights, is described with the
     *  completeness check on; and its record, laid with its face block (Scramble's alphabet in it) and named by a row
     *  table, drawn by the simulator at lvl(t) 15 over level 0, is the row's picture pixel for pixel. Watched red with
     *  the PIECE or the FILL recording removed (the description refuses the row). */
    @Test
    fun everyMainRowWithItsIconAndProgressIsRecordedAsItsPaint_K3a() {
        val noise = ScrollEffects.noiseRecords(wm.damage.core.motion.BoxFace, "test")
        for (height in listOf(352, 480)) {
            val main = mainRows(height)
            val rows = main.rows
            val ids = MainLocalCheck.sampleRows().map { it.id }
            assertEquals(2 * ids.size, rows.size)
            for ((_, row) in rows) assertTrue(row.items.any { it is RowRecords.Piece }, "${row.name} at $height: its icon is a PIECE")
            val torrents = rows.first { it.second.list == "Main" && it.second.index == ids.indexOf("torrents") }.second
            assertTrue(torrents.items.count { it is RowRecords.Fill } >= 8, "the progress blocks are FILLs: ${torrents.items.map { it::class.simpleName }}")
            val files = rows.first { it.second.list == "Main" && it.second.index == ids.indexOf("files") }.second
            assertTrue(files.items.any { it is RowRecords.Fill }, "the continuation mark is FILLs: ${files.items.map { it::class.simpleName }}")
            val laid = RowRecords.lay(8192, rows.map { it.second }, main.entries, noise)
            for ((q, pr) in rows.withIndex()) {
                val (pic, row) = pr
                val want = ByteArray(pic.pix.size) { Pack.level(pic.pix[it].toInt() and 0xFF).toByte() }
                val got = drawnBySim(laid, q, pic.w, pic.h)
                val bad = want.indices.count { want[it] != got[it] }
                assertEquals(0, bad, "${row.name} at $height: the simulator's drawing of its record differs from its paint in $bad px")
            }
        }
    }

    /** Decisions D30: a code 1..31 from a title never reaches a record (the walk refuses the whole program for one, 5).
     *  (a) A run holding one is refused by the description itself, the code and the row named, before any face block or
     *  record is made — watched red with that check removed (the face's packing then refuses it as a tofu, another rule).
     *  (b) Main's rows with control codes in their names and summaries, on a face that draws them as nothing, are
     *  recorded, with none; (c) on one that draws them (the rig's box face) the host's ink is a small PIECE since C4 K3F
     *  (D85 1 (a)), so the row is recorded with none of those codes in a RUN, or refused, loud, the row named. */
    @Test
    fun noCode1To31FromATitleReachesARecord_K3a() {
        val rig = Rig(mapOf(main to "Row 7"))
        val (g, paint) = rig.paint(160, 24) { g -> rig.ct.draw(g, 2, 2, "Row 7", main, 255) }
        val d = paint.single() as TextDraw
        for (c in 1..31) {
            val e = assertFailsWith<LintError>("code $c") {
                RowRecords.describe("Test", 4, g, listOf(TextDraw(d.rect, "R${c.toChar()}w 7", d.spec, d.x, d.y, d.level)), rig.entries, rig.ct::kernOf)
            }
            assertTrue("row 4 of Test" in (e.message ?: "") && "code $c (§8.4: 0 or 32..255)" in (e.message ?: ""), "code $c: ${e.message}")
        }
        fun noControlCodes(main: MainRows) {
            val laid = RowRecords.lay(0, main.rows.map { it.second }, main.entries, null)
            for ((q, rec) in laid.records.withIndex()) {
                val codes = decode(rec.bytes).items.filter { it.type == 1 }.flatMap { it.pairs.map { p -> p.first } }
                assertTrue(codes.none { it in 1..31 }, "${laid.rows[q].name}: codes ${codes.filter { it in 1..31 }} reach its record")
                assertTrue(codes.isNotEmpty(), "${laid.rows[q].name} has its text")
            }
        }
        val titled = MainLocalCheck.sampleRows().mapIndexed { i, r ->
            MainLocalCheck.SampleRow("t$i", "T\tab${(1 + i).toChar()}", r.icon, r.summary().copy(line = "a\u0001b\u001bc\nd${(20 + i).toChar()}e\t"))
        }
        val quiet = object : TextRasterizer by wm.damage.core.motion.BoxFace {
            override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) =
                wm.damage.core.motion.BoxFace.draw(surface, x, y, text.filter { it.code >= 32 }, font, level)
        }
        val recorded = mainRows(352, titled, text = quiet)
        assertEquals(2 * titled.size, recorded.rows.size, "every row recorded")
        noControlCodes(recorded)
        val boxed = mainRows(352, titled, refusals = true)
        assertEquals(2 * titled.size, boxed.rows.size + boxed.refused.size)
        for (m in boxed.refused) assertTrue(m.startsWith("row ") && "no ROWS record" in m, m)
        noControlCodes(boxed)
    }
}
