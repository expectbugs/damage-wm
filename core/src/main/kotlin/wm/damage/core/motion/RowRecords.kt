package wm.damage.core.motion

import wm.damage.core.comp.GlyphAtlas
import wm.damage.core.comp.TextDraw
import wm.damage.core.geom.LintError
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.text.FontSpec
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.TextureCache

/**
 * C4 K2 (`FIRMWARE.md` §8.4–§8.5; C4-spec §4): a list row as its ROWS record, and the face block the records name —
 * bytes only; nothing here sends, binds or stages (K3, K4).
 *
 * Three steps, each a value made from its inputs (no state, no wait):
 *  1. [describe]: the neutral row description — the row's items in paint order (RUN: a face, its codes, their
 *     advances, the pen's start, the level; PIECE; FILL), made from the text runs a row's paint recorded
 *     (`CachedText.survey`), and checked against the row's own picture: the description drawn as §8.5 draws it at
 *     lvl(t) = 15 must give the picture's every 4-bit pixel, or the row is refused, loud, with the row named. That one
 *     comparison is what refuses everything a record cannot hold that the paint drew (an icon or a rule — the survey
 *     hands back text runs only —, text the host drew, a run the survey's keep rule dropped, a 0 over ink).
 *  2. [faceBlock]: the glyph records the descriptions name, as private copies of the atlas's images (TX-spec §0.4's
 *     option (a): the read range stays out of the atlas), one 224-entry v2 table per face (§7.6), the alphabet when
 *     the lists may scramble (Scramble's [ScrollEffects.NOISE_CODES]: a code the face packs is its own copy, any
 *     other its noise glyph, as `ScrollEffects.scrambleRecords` lays them), and private PIECE records.
 *  3. [record]: §8.4's row record — `len u16 · top s8 · h u8`, then the items — and [cost], §8.5's budget term.
 *
 * Every refusal is a [LintError] naming the row: the caller keeps the list's pictures and says so (§8.9). The
 * layout's tests are written from §8.4's text (`RowRecordsTest`), not from this encoder.
 */
object RowRecords {
    /** §8.4's item types (the type byte first; 4 and up are 5). */
    const val RUN = 1
    const val PIECE = 2
    const val FILL = 3

    /** One item of a row, in the row's own coordinates (its picture's corner is the row's origin); [level] is the
     *  item's L (opt bits 0–3, §8.4). */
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

    /** A PIECE: a picture of [w]×[h] 4-bit [levels], its corner at ([x], [y]); [key] names its one private record. */
    class Piece(val key: Any, val w: Int, val h: Int, val levels: ByteArray, x: Int, y: Int, level: Int) : Item(x, y, level) {
        init {
            if (w !in 1..CfwModes.MAX_IMAGE2_W || h !in 1..CfwModes.MAX_IMAGE2_H)
                throw LintError("a PIECE of ${w}x$h is not a v2 image record (§4: 1..${CfwModes.MAX_IMAGE2_W} x 1..${CfwModes.MAX_IMAGE2_H})")
            if (levels.size != w * h || levels.any { it !in 0..15 }) throw LintError("a PIECE of ${w}x$h given ${levels.size} levels, not ${w * h} of 0..15")
        }
    }

    /** A FILL: level [level] over [w]×[h] from ([x], [y]). */
    class Fill(x: Int, y: Int, val w: Int, val h: Int, level: Int) : Item(x, y, level)

    /** Row [index] of the list [list] as items in paint order. */
    class Row(val list: String, val index: Int, val items: List<Item>) {
        val name: String get() = "row $index of $list"
    }

    private fun refuse(row: String, why: String): Nothing = throw LintError("$row: $why — no ROWS record (§8.4); the list keeps its pictures")

    /**
     * Row [index] of [list] from its paint: [picture] (the row form, 8-bit, its corner the row's origin) and [runs], the
     * text runs its survey recorded in the picture's coordinates, in paint order. Each run becomes one RUN: its codes as
     * drawn (spaces kept: §8.5's ordinals count them), adv_k = w_k + kern(c_k, c_(k+1)) — `CachedText.blit`'s pen, the
     * last adv the last glyph's width —, L the paint level's 4-bit top. Refused (the row named): a face [entries] does
     * not hold, a code outside 0, 32..255 or one the face does not pack (the tofu), an adv outside s8, a glyph box the
     * picture cuts, and a picture the description does not reproduce pixel for pixel ([drawAtRest]).
     */
    fun describe(list: String, index: Int, picture: Gray8, runs: List<TextDraw>, entries: Map<FontSpec, GlyphAtlas.Entry>,
                 kernOf: (FontSpec) -> (Char, Char) -> Int): Row {
        val who = "row $index of $list"
        val items = runs.map { d ->
            val e = entries[d.spec] ?: refuse(who, "its run \"${d.text}\" is in ${d.spec}, a face the atlas entries do not hold")
            val n = d.text.length
            if (n !in 1..255) refuse(who, "its run \"${d.text}\" has $n codes (§8.4: n 1..255)")
            val r = d.rect
            if (r.x < 0 || r.y < 0 || r.x + r.w > picture.w || r.y + r.h > picture.h)
                refuse(who, "its run \"${d.text}\" has glyph boxes $r outside its ${picture.w}x${picture.h} picture (cut at the row's box; a RUN draws whole glyphs)")
            val codes = IntArray(n) { d.text[it].code }
            for (c in codes) {
                if (c != 0 && c !in 32..255) refuse(who, "its run \"${d.text}\" holds code $c (§8.4: 0 or 32..255)")
                if (!e.packs(c.toChar())) refuse(who, "its run \"${d.text}\" holds code $c, which ${d.spec}'s entry does not pack (the tofu)")
            }
            val kern = kernOf(d.spec)
            val advs = IntArray(n) { k -> e.images[codes[k] - TextureCache.FIRST_CHAR].w + if (k + 1 < n) kern(d.text[k], d.text[k + 1]) else 0 }
            advs.forEachIndexed { k, a -> if (a !in -128..127) refuse(who, "its run \"${d.text}\" advances $a after code ${codes[k]} (§8.4: adv s8)") }
            Run(d.spec, d.x, d.y, Pack.level(d.level), codes, advs)
        }
        val row = Row(list, index, items)
        val drawn = drawAtRest(row, picture.w, picture.h) { face, c -> entries.getValue(face).images[c - TextureCache.FIRST_CHAR] }
        var bad = 0
        var first = -1
        for (i in drawn.indices) if (Pack.level(picture.pix[i].toInt() and 0xFF) != drawn[i].toInt()) { bad++; if (first < 0) first = i }
        if (bad > 0) refuse(who, "$bad px of its ${picture.w}x${picture.h} picture differ from what its runs draw (the first at " +
            "(${first % picture.w}, ${first / picture.w}): the paint ${Pack.level(picture.pix[first].toInt() and 0xFF)}, the runs ${drawn[first]}) — " +
            "the paint holds ink no run records: an icon, a rule or a fill, text the host drew, a run the survey dropped, or a 0 over ink")
        return row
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

    /** A private PIECE record in a face block: its off4, its size and its RLE length (the bytes after `[w u16][h u16]`). */
    class PieceRecord(val off4: Int, val w: Int, val h: Int, val rle: Int)

    /** The face block laid from byte [at]: [fonts] by face (each a 224-entry table whose named codes are private copies),
     *  the [alphabet] when the lists may scramble, the private PIECE records by key. */
    class FaceBlock(val at: Int, val bytes: ByteArray, val fonts: Map<FontSpec, Motion.Font>, val alphabet: Motion.Alphabet?,
                    val pieces: Map<Any, PieceRecord>) {
        val end: Int get() = at + bytes.size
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
     * alphabet; then one private v2 record per PIECE key. Refused (the row named): a face [entries] does not hold, a
     * code the face does not pack, one key with two pictures.
     */
    fun faceBlock(at: Int, rows: List<Row>, entries: Map<FontSpec, GlyphAtlas.Entry>, noise: List<ByteArray>?): FaceBlock {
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
        val fonts = LinkedHashMap<FontSpec, Motion.Font>()
        for ((face, codes) in named) {
            val e = entries[face] ?: refuse(codes.firstEntry().value, "its face $face is not among the atlas entries")
            for ((c, who) in codes) if (c !in 33..255 || !e.packs(c.toChar())) refuse(who, "code $c in $face is not a glyph the face packs (the tofu)")
            val own = java.util.TreeMap<Int, Motion.Glyph>()
            for (c in (codes.keys + (if (noise != null) alphaCodes.filter { e.packs(it.toChar()) } else emptyList())).toSortedSet())
                own[c] = e.images[c - TextureCache.FIRST_CHAR].encode().let { rec -> Motion.Glyph.of(b.here4(), rec).also { b.put(rec) } }
            val table = IntArray(224) { i -> val c = i + TextureCache.FIRST_CHAR; (own[c] ?: noiseOf[c])?.off4 ?: 0 }
            fonts[face] = Motion.Font(b.here4(), table, own.values + (noiseGlyphs ?: emptyList())).also { b.put(it.bytes) }
        }
        val alphabet = noise?.let { Motion.Alphabet(b.here4(), alphaCodes).also { a -> b.put(a.bytes) } }
        val pieces = LinkedHashMap<Any, PieceRecord>()
        val pieceOf = HashMap<Any, Piece>()
        for (r in rows) for (it in r.items) if (it is Piece) {
            val was = pieceOf.putIfAbsent(it.key, it)
            if (was != null) {
                if (was.w != it.w || was.h != it.h || !was.levels.contentEquals(it.levels)) refuse(r.name, "its PIECE ${it.key} is not the picture an earlier row gave that key")
                continue
            }
            val rec = TextureCache.Image2(it.w, it.h, it.levels).encode()
            pieces[it.key] = PieceRecord(b.here4(), it.w, it.h, rec.size - 4).also { b.put(rec) }
        }
        return FaceBlock(at, b.out.toByteArray(), fonts, alphabet, pieces)
    }

    /** One row's record: [bytes] is exactly its len (§8.4), [top] and [h] its band; laid at [off4]. */
    class RowRecord(val row: Row, val off4: Int, val top: Int, val h: Int, val bytes: ByteArray)

    private fun put16(b: java.io.ByteArrayOutputStream, v: Int) { b.write(v and 0xFF); b.write((v shr 8) and 0xFF) }

    /**
     * [row]'s record (§8.4) against [faces], to be laid at [off4]: `len u16 · top s8 · h u8`, then each item in the row's
     * order — RUN `1 · opt · font off4 u16 · x s16 · y s16 · n u8 · 0 u8 · n × { code u8 · adv s8 }` (10 + 2n), PIECE
     * `2 · opt · rec off4 u16 · x s16 · y s16` (8), FILL `3 · opt · x s16 · y s16 · w u16 · h u8 · 0 u8` (10), opt the
     * level L. The band is the union of the items' [y, y + ih) — a RUN's ih the tallest glyph record its codes name and,
     * when [faces] carries an alphabet (the lists may scramble), the tallest the alphabet names in its font; a PIECE's
     * and a FILL's their h; a blank RUN binds nothing (§8.4) — so the ink stays in the band (5 at the walk otherwise).
     * Any field outside its range: refused, the row named.
     */
    fun record(row: Row, faces: FaceBlock, off4: Int): RowRecord {
        val who = row.name
        fun s16(v: Int, what: String) { if (v !in Short.MIN_VALUE..Short.MAX_VALUE) refuse(who, "$what $v is not an s16 (§8.4)") }
        if (off4 !in 0..0xFFFF) refuse(who, "its record at off4 $off4 is past the u16 reach")
        var lo = Int.MAX_VALUE
        var hi = Int.MIN_VALUE
        val body = java.io.ByteArrayOutputStream()
        for (it in row.items) {
            s16(it.x, "an item's x"); s16(it.y, "an item's y")
            val ih: Int? = when (it) {
                is Run -> {
                    if (it.codes.size !in 1..255) refuse(who, "a RUN of ${it.codes.size} codes (§8.4: n 1..255)")
                    for (c in it.codes) if (c != 0 && c !in 32..255) refuse(who, "a RUN's code $c (§8.4: 0 or 32..255)")
                    for (a in it.advs) if (a !in -128..127) refuse(who, "a RUN's adv $a (§8.4: s8)")
                    val font = faces.fonts[it.face]
                    if (font == null && !it.blank) refuse(who, "its face ${it.face} is not in the face block")
                    body.write(RUN); body.write(it.level); put16(body, font?.off4 ?: 0); put16(body, it.x); put16(body, it.y)
                    body.write(it.codes.size); body.write(0)
                    for (k in it.codes.indices) { body.write(it.codes[k]); body.write(it.advs[k] and 0xFF) }
                    if (it.blank) null else {
                        val gs = it.codes.filter { c -> c != 0 && c != 32 } + (faces.alphabet?.drawn ?: emptyList())
                        gs.maxOf { c -> font!!.glyph(c)!!.h }
                    }
                }
                is Piece -> {
                    val p = faces.pieces[it.key] ?: refuse(who, "its PIECE ${it.key} is not in the face block")
                    body.write(PIECE); body.write(it.level); put16(body, p.off4); put16(body, it.x); put16(body, it.y)
                    p.h
                }
                is Fill -> {
                    if (it.w !in 1..0xFFFF || it.h !in 1..255) refuse(who, "a FILL of ${it.w}x${it.h} (§8.4: w u16 ≥ 1, h u8 ≥ 1)")
                    body.write(FILL); body.write(it.level); put16(body, it.x); put16(body, it.y); put16(body, it.w); body.write(it.h); body.write(0)
                    it.h
                }
            }
            if (ih != null) { lo = minOf(lo, it.y); hi = maxOf(hi, it.y + ih) }
        }
        val top = if (lo == Int.MAX_VALUE) 0 else lo
        val h = if (lo == Int.MAX_VALUE) 0 else hi - lo
        if (top !in -128..127) refuse(who, "its band's top $top is not an s8 (§8.4)")
        if (h !in 0..255) refuse(who, "its band spans $h rows (§8.4: h u8)")
        val len = 4 + body.size()
        if (len > 0xFFFF) refuse(who, "its record is $len B (§8.4: len u16)")
        val out = java.io.ByteArrayOutputStream(len)
        put16(out, len); out.write(top and 0xFF); out.write(h)
        body.writeTo(out)
        return RowRecord(row, off4, top, h, out.toByteArray())
    }

    /** The face block and the rows' records laid as §8.9 asks, [faces][rows], from byte [at], each record 4-byte aligned. */
    class Laid(val at: Int, val bytes: ByteArray, val faces: FaceBlock, val records: List<RowRecord>)

    fun lay(at: Int, rows: List<Row>, entries: Map<FontSpec, GlyphAtlas.Entry>, noise: List<ByteArray>?): Laid {
        val faces = faceBlock(at, rows, entries, noise)
        val b = Lay(at)
        b.put(faces.bytes)
        val recs = rows.map { r -> record(r, faces, b.here4()).also { b.put(it.bytes) } }
        return Laid(at, b.out.toByteArray(), faces, recs)
    }

    /**
     * §8.5's budget term for one named row of [rec]: 64 + Σ over its items of — RUN: 64 + Σ over its codes other than 0
     * and 32 of (16·Lg + 10·g + 64), Lg the longest RLE length and g the largest w·h among the glyph records the code
     * names in the RUN's font and, with [roles] (role 1 or 2 and N ≥ 1), the alphabet's codes name there; PIECE: 16·L +
     * 10·w·h + 64; FILL: min(w, [wa])·min(h, [ha]) + 64. Roles change no other term.
     */
    fun cost(rec: RowRecord, faces: FaceBlock, roles: Boolean, wa: Int, ha: Int): Long {
        if (roles && faces.alphabet == null) refuse(rec.row.name, "a role is asked and its face block holds no alphabet (§8.4: 0xFFFF is 5)")
        var c = 64L
        for (it in rec.row.items) c += when (it) {
            is Run -> 64L + it.codes.filter { k -> k != 0 && k != 32 }.sumOf { k ->
                val font = faces.fonts.getValue(it.face)
                val gs = (listOf(k) + (if (roles) faces.alphabet!!.drawn else emptyList())).map { a -> font.glyph(a)!! }
                16L * gs.maxOf { g -> g.rle } + 10L * gs.maxOf { g -> g.w * g.h } + 64
            }
            is Piece -> faces.pieces.getValue(it.key).let { p -> 16L * p.rle + 10L * p.w * p.h + 64 }
            is Fill -> minOf(it.w, wa).toLong() * minOf(it.h, ha) + 64
        }
        return c
    }
}
