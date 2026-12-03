package wm.damage.core.motion

import wm.damage.core.comp.FillDraw
import wm.damage.core.comp.GlyphAtlas
import wm.damage.core.comp.IconDraw
import wm.damage.core.comp.PaintDraw
import wm.damage.core.comp.TextDraw
import wm.damage.core.geom.LintError
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.text.FontSpec
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.TextureCache

/**
 * C4 K2/K3a (`FIRMWARE.md` §8.4–§8.5; C4-spec §4): a list row as its ROWS record, and the face block the records name —
 * bytes only; nothing here sends, binds or stages (K3b, K4).
 *
 * Three steps, each a value made from its inputs (no state, no wait):
 *  1. [describe]: the neutral row description — the row's items in paint order (RUN: a face, its codes, their
 *     advances, the pen's start, the level; PIECE: an icon as its blit left it; FILL: a rect the paint filled), made
 *     from what the row's paint recorded (`CachedText.survey`'s paint list: the atlas's text runs, `IconPaint.blit`,
 *     `Gray8.fillRect`), and checked against the row's own picture: the description drawn as §8.5 draws it at
 *     lvl(t) = 15 must give the picture's every 4-bit pixel, or the row is refused, loud, with the row named. That one
 *     comparison refuses everything a record cannot hold that the paint drew (ink written past those three seams,
 *     text the host drew, a run the survey's keep rule dropped, a 0 over ink).
 *  2. [faceBlock]: the glyph records the descriptions name, as private copies of the atlas's images (TX-spec §0.4's
 *     option (a): the read range stays out of the atlas), one 224-entry v2 table per face (§7.6), the alphabet when
 *     the lists may scramble (Scramble's [ScrollEffects.NOISE_CODES]: a code the face packs is its own copy, any
 *     other its noise glyph, as `ScrollEffects.scrambleRecords` lays them), and one private v2 record per PIECE
 *     picture (decisions D46 item 1: never the atlas's own icon record, so one read range stays tight, §8.9).
 *  3. [record]: §8.4's row record, built by the DSL's own items ([Motion.Run], [Motion.Piece], [Motion.FillItem],
 *     [Motion.RowRecord]: decisions D17, one implementation of the encoders); its budget term is the DSL's (§8.5,
 *     `MotionProgram`'s ROWS term).
 *
 * Every refusal is a [LintError] naming the row: the caller keeps the list's pictures and says so (§8.9). The
 * layout's tests are written from §8.4's text (`RowRecordsTest`), not from the encoder.
 */
object RowRecords {
    /** One item of a row's description, in the row's own coordinates (its picture's corner is the row's origin);
     *  [level] is the item's L (opt bits 0–3, §8.4). The record's bytes are the DSL's ([record]). */
    sealed class Item(val x: Int, val y: Int, val level: Int) {
        init { if (level !in 0..15) throw LintError("a row item's level $level is not 0..15 (§8.4: opt bits 0–3)") }
    }

    /** A RUN: [face]'s glyphs for [codes], glyph k at the pen p_k (p_0 = [x], p_(k+1) = p_k + [advs]`[k]`), its box's
     *  corner at (p_k, [y]). Codes 0 and 32 draw nothing and keep their place in the ordinals (§8.5 l.2958). */
    class Run(val face: FontSpec, x: Int, y: Int, level: Int, val codes: IntArray, val advs: IntArray) : Item(x, y, level) {
        init { if (codes.size != advs.size) throw LintError("a RUN of ${codes.size} codes and ${advs.size} advances") }
        /** No code names a glyph record (all 0 or 32): the font is not read and the band does not bind it (§8.4). */
        val blank: Boolean get() = codes.all { it == 0 || it == 32 }
    }

    /** A PIECE: a picture of [w]×[h] 4-bit [levels], its corner at ([x], [y]). Its one private record in the face block
     *  is found by the picture itself (one record a picture, however many rows draw it). C4 K4b: [words], [IconDraw.words]. */
    class Piece(val w: Int, val h: Int, val levels: ByteArray, x: Int, y: Int, level: Int, val words: Boolean = false) : Item(x, y, level) {
        init {
            if (w !in 1..CfwModes.MAX_IMAGE2_W || h !in 1..CfwModes.MAX_IMAGE2_H)
                throw LintError("a PIECE of ${w}x$h is not a v2 image record (§4: 1..${CfwModes.MAX_IMAGE2_W} x 1..${CfwModes.MAX_IMAGE2_H})")
            if (levels.size != w * h || levels.any { it !in 0..15 }) throw LintError("a PIECE of ${w}x$h given ${levels.size} levels, not ${w * h} of 0..15")
        }
        internal val key: Any get() = Pair(w, levels.asList())
    }

    /** A FILL: level [level] over [w]×[h] from ([x], [y]). */
    class Fill(x: Int, y: Int, val w: Int, val h: Int, level: Int) : Item(x, y, level)

    /** Row [index] of the list [list] as items in paint order. */
    class Row(val list: String, val index: Int, val items: List<Item>) {
        val name: String get() = "row $index of $list"
    }

    private fun refuse(row: String, why: String): Nothing = throw LintError("$row: $why — no ROWS record (§8.4); the list keeps its pictures")

    /**
     * Row [index] of [list] from its paint: [picture] (the row form, 8-bit, its corner the row's origin) and [paint], what
     * its survey recorded in the picture's coordinates, in paint order (`CachedText.survey`'s paint list). Each item:
     *  - a text run ([TextDraw]) one RUN: its codes as drawn (spaces kept: §8.5's ordinals count them), adv_k = w_k +
     *    kern(c_k, c_(k+1)) — `CachedText.blit`'s pen, the last adv the last glyph's width —, L the paint level's 4-bit top;
     *  - an icon ([IconDraw], `IconPaint.blit`) one PIECE: the levels its blit left, cut to the picture, at L 15 (§8.5:
     *    at lvl(t) a PIECE's pixel is ⌊p·lvl(t) / 15⌋, the picture DRAWn); one that left no ink inside the picture, none;
     *  - a fill ([FillDraw], `Gray8.fillRect`) one FILL of its 4-bit level, cut to the picture; none when nothing of it
     *    is inside, or when it is level 0 and no item came before it (it writes 0 over the backdrop's 0, §8.9).
     * Refused (the row named): a face [entries] does not hold, a code outside 0, 32..255 or one the face does not pack
     * (the tofu), an adv outside s8, a glyph box the picture cuts, and a picture the description does not reproduce
     * pixel for pixel ([drawAtRest]).
     */
    fun describe(list: String, index: Int, picture: Gray8, paint: List<PaintDraw>, entries: Map<FontSpec, GlyphAtlas.Entry>,
                 kernOf: (FontSpec) -> (Char, Char) -> Int): Row {
        val who = "row $index of $list"
        val items = ArrayList<Item>()
        for (d in paint) when (d) {
            is TextDraw -> items += run(who, d, picture, entries, kernOf)
            is IconDraw -> piece(d, picture)?.let { items += it }
            is FillDraw -> {
                val x0 = maxOf(d.rect.x, 0); val y0 = maxOf(d.rect.y, 0)
                val x1 = minOf(d.rect.x + d.rect.w, picture.w); val y1 = minOf(d.rect.y + d.rect.h, picture.h)
                val l = Pack.level(d.v)
                if (x1 > x0 && y1 > y0 && (l != 0 || items.isNotEmpty())) items += Fill(x0, y0, x1 - x0, y1 - y0, l)
            }
        }
        val row = Row(list, index, items)
        val drawn = drawAtRest(row, picture.w, picture.h) { face, c -> entries.getValue(face).images[c - TextureCache.FIRST_CHAR] }
        var bad = 0
        var first = -1
        for (i in drawn.indices) if (Pack.level(picture.pix[i].toInt() and 0xFF) != drawn[i].toInt()) { bad++; if (first < 0) first = i }
        if (bad > 0) refuse(who, "$bad px of its ${picture.w}x${picture.h} picture differ from what its items draw (the first at " +
            "(${first % picture.w}, ${first / picture.w}): the paint ${Pack.level(picture.pix[first].toInt() and 0xFF)}, the items ${drawn[first]}) — " +
            "the paint holds ink no item records: a pixel written past the atlas's runs, IconPaint.blit and Gray8.fillRect, " +
            "text the host drew, a run the survey dropped, or a 0 over ink")
        return row
    }

    private fun run(who: String, d: TextDraw, picture: Gray8, entries: Map<FontSpec, GlyphAtlas.Entry>,
                    kernOf: (FontSpec) -> (Char, Char) -> Int): Run {
        val e = entries[d.spec] ?: refuse(who, "its run \"${d.text}\" is in ${d.spec}, a face the atlas entries do not hold")
        val n = d.text.length
        if (n !in 1..255) refuse(who, "its run \"${d.text}\" has $n codes (§8.4: n 1..255)")
        val r = d.rect
        if (r.x < 0 || r.y < 0 || r.x + r.w > picture.w || r.y + r.h > picture.h)
            refuse(who, "its run \"${d.text}\" has glyph boxes $r outside its ${picture.w}x${picture.h} picture (cut at the row's box; a RUN draws whole glyphs)")
        val codes = IntArray(n) { d.text[it].code }
        for (c in codes) {
            // decisions D30: a code 1..31 from a title never reaches a record (the walk refuses the whole program, 5)
            if (c != 0 && c !in 32..255) refuse(who, "its run \"${d.text}\" holds code $c (§8.4: 0 or 32..255)")
            if (!e.packs(c.toChar())) refuse(who, "its run \"${d.text}\" holds code $c, which ${d.spec}'s entry does not pack (the tofu)")
        }
        val kern = kernOf(d.spec)
        val advs = IntArray(n) { k -> e.images[codes[k] - TextureCache.FIRST_CHAR].w + if (k + 1 < n) kern(d.text[k], d.text[k + 1]) else 0 }
        advs.forEachIndexed { k, a -> if (a !in -128..127) refuse(who, "its run \"${d.text}\" advances $a after code ${codes[k]} (§8.4: adv s8)") }
        return Run(d.spec, d.x, d.y, Pack.level(d.level), codes, advs)
    }

    /** [d]'s levels inside [picture]: a PIECE at L 15, or null when its blit left no ink there. */
    private fun piece(d: IconDraw, picture: Gray8): Piece? {
        val x0 = maxOf(d.x, 0); val y0 = maxOf(d.y, 0)
        val x1 = minOf(d.x + d.w, picture.w); val y1 = minOf(d.y + d.h, picture.h)
        if (x1 <= x0 || y1 <= y0) return null
        val w = x1 - x0
        val h = y1 - y0
        val levels = ByteArray(w * h) { q -> d.levels[(y0 - d.y + q / w) * d.w + (x0 - d.x + q % w)] }
        return if (levels.all { it.toInt() == 0 }) null else Piece(w, h, levels, x0, y0, 15, d.words)
    }

    /**
     * [row] drawn as §8.5 draws it at lvl(t) = 15 over a level-0 backdrop of [w]×[h], as 4-bit levels: items in order, a
     * RUN's glyphs at their pens (codes 0 and 32 nothing), a glyph's or a piece's source s ≠ 0 as ⌊s·L / 15⌋ (a source 0
     * never drawn), a FILL as L over its rect; everything clipped to [w]×[h]. [glyph] gives the image a (face, code) names.
     */
    fun drawAtRest(row: Row, w: Int, h: Int, glyph: (FontSpec, Int) -> TextureCache.Image): ByteArray {
        val out = ByteArray(w * h)
        fun put(x: Int, y: Int, v: Int) { if (x in 0 until w && y in 0 until h) out[y * w + x] = v.toByte() }
        fun image(x0: Int, y0: Int, iw: Int, levels: ByteArray, l: Int) {
            for (q in levels.indices) { val s = levels[q].toInt(); if (s != 0) put(x0 + q % iw, y0 + q / iw, s * l / 15) }
        }
        for (it in row.items) when (it) {
            is Run -> {
                var p = it.x
                for (k in it.codes.indices) {
                    val c = it.codes[k]
                    if (c != 0 && c != 32) glyph(it.face, c).let { g -> image(p, it.y, g.w, g.levels, it.level) }
                    p += it.advs[k]
                }
            }
            is Piece -> image(it.x, it.y, it.w, it.levels, it.level)
            is Fill -> for (yy in it.y until it.y + it.h) for (xx in it.x until it.x + it.w) put(xx, yy, it.level)
        }
        return out
    }

    /**
     * [row] with each code [faces]' font of its RUN does not hold — a letter its atlas gained after the block was laid — as a
     * PIECE of the glyph [entries] names, at the RUN's pen and level: the pixels the RUN would draw at rest ([drawAtRest]).
     * C4 K3F, decisions D85 1 (a): a character the block cannot hold is its own small PIECE and the row stays text.
     */
    fun split(row: Row, faces: FaceBlock, entries: Map<FontSpec, GlyphAtlas.Entry>): Row = Row(row.list, row.index, row.items.flatMap { r ->
        val font = (r as? Run)?.let { faces.fonts[it.face] } ?: return@flatMap listOf(r)
        val out = ArrayList<Item>()
        var from = 0
        var x0 = r.x
        var x = r.x
        fun cut(to: Int) { if (to > from) out += Run(r.face, x0, r.y, r.level, r.codes.copyOfRange(from, to), r.advs.copyOfRange(from, to)) }
        for (k in r.codes.indices) {
            val c = r.codes[k]
            if (c != 0 && c != 32 && font.entries[c - TextureCache.FIRST_CHAR] == 0) {
                cut(k)
                from = k + 1
                x0 = x + r.advs[k]
                entries.getValue(r.face).images[c - TextureCache.FIRST_CHAR].let { g -> out += Piece(g.w, g.h, g.levels, x, r.y, r.level) }
            }
            x += r.advs[k]
        }
        cut(r.codes.size)
        out
    })

    /** The face block laid from byte [at]: [fonts] by face (each a 224-entry table whose named codes are private copies),
     *  the [alphabet] when the lists may scramble, Matrix's [rain] over it, the private PIECE records by picture. */
    class FaceBlock(val at: Int, val bytes: ByteArray, val fonts: Map<FontSpec, Motion.Font>, val alphabet: Motion.Alphabet?,
                    internal val pieces: Map<Any, Motion.Source.Record>, val rain: Motion.Rain? = null) {
        val end: Int get() = at + bytes.size
        /** The private record [p]'s picture is laid as. */
        fun pieceOf(p: Piece): Motion.Source.Record? = pieces[p.key]
    }

    /** Records laid from byte [at], each 4-byte aligned (the off4s are in 4-byte units, §4). */
    private class Lay(val at: Int) {
        val out = java.io.ByteArrayOutputStream()
        fun here4(): Int = (at + out.size()).let { if (it / 4 > 0xFFFF) throw LintError("a record at byte $it is past the u16 off4 reach (§4)"); it / 4 }
        fun put(b: ByteArray) { out.write(b); repeat((4 - b.size % 4) % 4) { out.write(0) } }
    }

    /**
     * The face block for [rows], laid from byte [at] (4-byte aligned): the noise glyphs when [noise] is given (the
     * [ScrollEffects.NOISE_CODES] records, `ScrollEffects.noiseRecords`), then per face the RUNs reach (first use first;
     * a face named only by codes 0 and 32 is not read, §8.4, and gets none) a private copy of each code they name and,
     * with [noise], of each alphabet code the face packs, then its table — a named code its own copy, another alphabet
     * code its noise glyph, every other entry off4 0, the cache's zero guard (never read; read, refused); then the
     * alphabet; then one private v2 record per PIECE picture (first use first). Refused (the row named): a face [entries]
     * does not hold, a code the face does not pack.
     * [whole]: a face whose rows' words change in place is laid with every code its entry has a glyph for (33..255), named or not
     * (C4 K3F, decisions D85 1: a new title finds its letters), a face no row names yet included.
     * [rainAt] (C4 K4d; `FIRMWARE.md` §8.9): with [noise], a list of that layout's rain — its own 224-entry table over the noise
     * glyphs and the rain record (§7.6), behind the alphabet: 464 B, and Matrix plays beside the other effects on one staging.
     */
    fun faceBlock(at: Int, rows: List<Row>, entries: Map<FontSpec, GlyphAtlas.Entry>, noise: List<ByteArray>?, whole: Set<FontSpec> = emptySet(),
                  /** C4 K4b: codes a face holds beside those its rows name (a window's list: `ListStaging.besideOf`), where it packs them. */
                  beside: Map<FontSpec, Set<Int>> = emptyMap(), rainAt: wm.damage.core.geom.Layout? = null): FaceBlock {
        if (at % 4 != 0) throw LintError("a face block at byte $at is not 4-byte aligned")
        val b = Lay(at)
        val alphaCodes = ScrollEffects.NOISE_CODES
        val noiseGlyphs = noise?.let { ns ->
            if (ns.size != alphaCodes.size) throw LintError("${ns.size} noise records for ${alphaCodes.size} alphabet codes")
            ns.map { rec -> Motion.Glyph.of(b.here4(), rec).also { b.put(rec) } }
        }
        val noiseOf = noiseGlyphs?.let { gs -> alphaCodes.indices.associate { alphaCodes[it] to gs[it] } } ?: emptyMap()
        val named = LinkedHashMap<FontSpec, java.util.TreeMap<Int, String>>()      // face → code → the first row naming it
        for (r in rows) for (it in r.items) if (it is Run && !it.blank) {
            val m = named.getOrPut(it.face) { java.util.TreeMap() }
            for (c in it.codes) if (c != 0 && c != 32) m.putIfAbsent(c, r.name)
        }
        for (f in whole + beside.keys) named.getOrPut(f) { java.util.TreeMap() }
        val fonts = LinkedHashMap<FontSpec, Motion.Font>()
        for ((face, codes) in named) {
            val e = entries[face] ?: refuse(codes.firstEntry()?.value ?: "the rows", "its face $face is not among the atlas entries")
            for ((c, who) in codes) if (c !in 33..255 || !e.packs(c.toChar())) refuse(who, "code $c in $face is not a glyph the face packs (the tofu)")
            val own = java.util.TreeMap<Int, Motion.Glyph>()
            for (c in (codes.keys + (if (noise != null) alphaCodes.filter { e.packs(it.toChar()) } else emptyList()) +
                (if (face in whole) (33..255).filter { e.packs(it.toChar()) } else emptyList()) + (beside[face]?.filter { e.packs(it.toChar()) } ?: emptyList())).toSortedSet())
                own[c] = e.images[c - TextureCache.FIRST_CHAR].encode().let { rec -> Motion.Glyph.of(b.here4(), rec).also { b.put(rec) } }
            val table = IntArray(224) { i -> val c = i + TextureCache.FIRST_CHAR; (own[c] ?: noiseOf[c])?.off4 ?: 0 }
            fonts[face] = Motion.Font(b.here4(), table, own.values + (noiseGlyphs ?: emptyList())).also { b.put(it.bytes) }
        }
        val alphabet = noise?.let { Motion.Alphabet(b.here4(), alphaCodes).also { a -> b.put(a.bytes) } }
        val rain = if (rainAt == null || alphabet == null) null else {
            val font = ScrollEffects.rainFont(b.here4(), noiseGlyphs!!).also { b.put(it.bytes) }
            ScrollEffects.rainRecord(rainAt, b.here4(), font, alphabet).also { b.put(it.bytes) }
        }
        val pieces = LinkedHashMap<Any, Motion.Source.Record>()
        for (r in rows) for (it in r.items) if (it is Piece && it.key !in pieces)
            pieces[it.key] = TextureCache.Image2(it.w, it.h, it.levels).encode().let { rec -> Motion.Source.record(b.here4(), rec).also { b.put(rec) } }
        return FaceBlock(at, b.out.toByteArray(), fonts, alphabet, pieces, rain)
    }

    /** A blank RUN's font (§8.4: codes 0 and 32 only — the field is not read); its face may hold no table. */
    private val BLANK_FONT = Motion.Font(0, IntArray(224), emptyList())

    /**
     * [row]'s record (§8.4) against [faces], laid at [off4], made of the DSL's items in the row's order — RUN, PIECE (its
     * picture's private record), FILL. The band is the union of the items' [y, y + ih) (the DSL's ink rule: a RUN's ih
     * the tallest glyph record its codes name and, when [faces] carries an alphabet — the lists may scramble —, the
     * tallest the alphabet names in its font; a PIECE's and a FILL's their h; a blank RUN binds nothing), so the ink
     * stays in the band (5 at the walk otherwise). Any field outside its range: refused, the row named. [more]: the
     * records of PIECE pictures the block does not hold, by [Piece.key] (C4 K3F: a changed row's new ones, laid beside it).
     */
    fun record(row: Row, faces: FaceBlock, off4: Int, more: Map<Any, Motion.Source.Record> = emptyMap()): Motion.RowRecord {
        val who = row.name
        try {
            val items = row.items.map { it ->
                when (it) {
                    is Run -> {
                        val font = faces.fonts[it.face] ?: if (it.blank) BLANK_FONT else refuse(who, "its face ${it.face} is not in the face block")
                        Motion.Run(font, it.x, it.y, it.codes.indices.map { k -> it.codes[k] to it.advs[k] }, it.level)
                    }
                    is Piece -> Motion.Piece(faces.pieceOf(it) ?: more[it.key] ?: refuse(who, "its PIECE of ${it.w}x${it.h} is not in the face block"), it.x, it.y, it.level)
                    is Fill -> Motion.FillItem(it.x, it.y, it.w, it.h, it.level)
                }
            }
            var lo = Int.MAX_VALUE
            var hi = Int.MIN_VALUE
            for (it in items) { val ih = it.ink(faces.alphabet) ?: continue; lo = minOf(lo, it.y); hi = maxOf(hi, it.y + ih) }
            return if (lo == Int.MAX_VALUE) Motion.RowRecord(off4, 0, 0, items) else Motion.RowRecord(off4, lo, hi - lo, items)
        } catch (e: LintError) {
            if ((e.message ?: "").startsWith(who)) throw e
            refuse(who, e.message ?: "a field out of range")
        }
    }

    /** The face block and the rows' records laid as §8.9 asks, [faces][rows], from byte [at], each record 4-byte aligned;
     *  [records]`[i]` is [rows]`[i]`'s. */
    class Laid(val at: Int, val bytes: ByteArray, val faces: FaceBlock, val rows: List<Row>, val records: List<Motion.RowRecord>)

    fun lay(at: Int, rows: List<Row>, entries: Map<FontSpec, GlyphAtlas.Entry>, noise: List<ByteArray>?): Laid {
        val faces = faceBlock(at, rows, entries, noise)
        val b = Lay(at)
        b.put(faces.bytes)
        val recs = rows.map { r -> record(r, faces, b.here4()).also { b.put(it.bytes) } }
        return Laid(at, b.out.toByteArray(), faces, rows, recs)
    }
}
