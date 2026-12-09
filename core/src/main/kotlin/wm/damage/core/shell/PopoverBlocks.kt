package wm.damage.core.shell

import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Icons
import wm.damage.core.gfx.Level
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.text.Wrap

/*
 * The popover family's block renderer (`POPOVER.md` §3.2, §3.6; stage P4b, D96 items 10–12). A box's body is a list of [Block]s laid
 * out as lines of one pitch, its rows stand under it, and [BodyText] is the one paint of both: a menu's rows, a notice's body and
 * rows, a confirm's body and rows, a deck. The kinds here have a user today; bullets, table, chart, image and the markdown parse
 * come with theirs (P6).
 */

/** One block of a popover's body. */
sealed class Block {
    /** Plain text, wrapped whole; '\n' is kept. */
    class Text(val text: String) : Block()
    /** What the lines under it are about: the body's face at the level the eye scans for (a second face would go as pixels). */
    class Heading(val text: String) : Block()
    /** A figure and its name on one line; where the two do not fit beside each other the value is wrapped whole under the key. */
    class Kv(val key: String, val value: String) : Block()
    /** A thin line across the body, one pitch high. */
    data object Rule : Block()

    /** The block as words: a notice's, a harness's. */
    fun words(): String = when (this) { is Text -> text; is Heading -> text; is Kv -> "$key $value"; Rule -> "" }
}

/**
 * POP P6a (D201 L5, L6): what a deck from outside the WM may hold — ONE list of the document kinds (`CONTRACT.md` §3.2, by
 * their names on the wire) this presenter draws today, and the faces a deck's words are drawn in. The PC refuses a deck
 * holding a kind outside [KINDS], or a character its face cannot draw, at the raise and in words (the asker is a program
 * and can rewrite). P6b and P6d extend [KINDS] as [Block] grows.
 */
object DeckVocabulary {
    val KINDS: Set<String> = setOf("heading", "para", "kv", "rule")
    /** The box's title band. */
    val TITLE_FACE = FontSpec(Face.SYSTEM, 13, bold = true)
    /** The body's lines and the rows. */
    val BODY_FACE = FontSpec(Face.SYSTEM, 17)

    /** POP P6aF (D206 point 3): every face the glasses may draw a deck's words in — each of [Face.entries], plain and bold.
     *  The chrome follows his Global `Font`, which he may change after the PC took a deck (decks are kept), so a deck is
     *  held against all of them at the PC, once. */
    val FACES: List<FontSpec> = Face.entries.flatMap { f -> listOf(false, true).map { b -> FontSpec(f, BODY_FACE.sizePx, bold = b) } }

    /** What [strings] hold that a face of [FACES] cannot draw, by [covers] (the platform's own check): each character, in the
     *  order met, with the faces that lack it; a control code (no face draws one) with none. Empty when every face draws all. */
    fun missing(strings: Iterable<String>, covers: (String, FontSpec) -> Boolean): Map<Int, List<FontSpec>> {
        val out = LinkedHashMap<Int, List<FontSpec>>()
        val seen = HashSet<Int>()
        for (s in strings) {
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                i += Character.charCount(cp)
                if (!seen.add(cp)) continue
                val c = String(Character.toChars(cp))
                val lack = if (cp < 0x20 || cp == 0x7F) emptyList() else FACES.filter { !covers(c, it) }
                if (cp < 0x20 || cp == 0x7F || lack.isNotEmpty()) out[cp] = lack
            }
        }
        return out
    }

    /** [f] as the refusal names it: its family, and "bold" where it is. */
    fun name(f: FontSpec): String = f.face.family + if (f.bold) " bold" else ""
}

/** A body's words in one line: what a notice says where the deck could not open. */
fun List<Block>.said(): String = map { it.words() }.filter { it.isNotEmpty() }.joinToString(" · ")

/** POP P5: what an ask's choice row draws before its words ([BodyText.row]) — a check (several may be ticked) or a radio (one). */
enum class RowMark { NONE, CHECK, CHECKED, RADIO, RADIOED }

/** One line of a laid-out body ([BodyText.lines]): [text] from the left — [indent] px in at [level] — and [value] at the right end. */
class BodyLine(val text: String, val level: Int, val indent: Int = 0, val value: String = "", val rule: Boolean = false)

/**
 * A popover's body and rows (D96 item 10). The body: whole, its case kept, one pitch; lines past those in sight are reached by the
 * cursor's walk ([walk]), and the box's bottom rule says where in them it is ([scrollRule]). [ink] maps a level to what the surface
 * draws it at (a notice's before its focus).
 */
class BodyText(private val text: TextRasterizer) {
    val font = DeckVocabulary.BODY_FACE
    private val fDetail = FontSpec(Face.SYSTEM, 13)

    /** MEASURED from the chrome face, even (the box is a damage rect): 24 at 100 %, the ink's own height above it. */
    fun pitch(): Int = maxOf(24, (text.metrics(font).let { it.ascent + it.descent } / 2) * 2)

    /** [s] as it is drawn: each paragraph substituted (a character the face lacks, a control code, becomes its `?`), '\n' kept. */
    private fun drawn(s: String): String = s.split('\n').joinToString("\n") { Draw.dynamic(text, it, font) }

    /**
     * [blocks] at the width [w], wrapped on the string [paint] DRAWS (R3, review 2 2A-1), '\n' kept for the wrap. A raw wrap
     * measured a joiner as 0 px; drawn as an 8 px `?`, a line that filled the width came back wider and `Draw.fit` cut its tail, on
     * no other line.
     */
    fun lines(blocks: List<Block>, w: Int): List<BodyLine> = blocks.flatMap { b ->
        fun wrapped(s: String, lv: Int, indent: Int = 0) = Wrap.wrap(drawn(s), font, text, w - indent).map { BodyLine(it, lv, indent) }
        when (b) {
            is Block.Text -> wrapped(b.text, Level.BODY)
            is Block.Heading -> wrapped(b.text, Level.HEAD)
            is Block.Kv -> drawn(b.value).let { v ->
                if ('\n' !in v && widthOf(b) <= w) listOf(BodyLine(drawn(b.key), Level.MID, value = v))
                else wrapped(b.key, Level.MID) + wrapped(b.value, Level.BODY, KV_INDENT)
            }
            Block.Rule -> listOf(BodyLine("", Level.FAINT, rule = true))
        }
    }

    /** The widest of [blocks], unwrapped. */
    fun width(blocks: List<Block>): Int = blocks.maxOf(::widthOf)
    private fun widthOf(b: Block): Int = when (b) {
        is Block.Kv -> text.measure(drawn(b.key), font) + KV_GAP + text.measure(drawn(b.value), font)
        else -> drawn(b.words()).split('\n').maxOf { text.measure(it, font) }
    }

    /** The lines from [scroll] on, [visible] of them, the first's top at [y]; none that passes [bottom] (an unfurl's step).
     *  FITTED, not drawn raw: the wrap already fits the width, and the fit is what makes a residue impossible rather than a
     *  matter of the two widths agreeing (review 2026-09-03). Returns how many were drawn. */
    fun paint(g: Gray8, x: Int, y: Int, w: Int, lines: List<BodyLine>, scroll: Int, visible: Int, bottom: Int, ink: (Int) -> Int = { it }): Int {
        val pitch = pitch()
        var n = 0
        while (n < visible && scroll + n < lines.size && y + n * pitch + pitch - 4 <= bottom) {
            val l = lines[scroll + n]
            val top = y + n * pitch
            if (l.rule) g.fillRect(x, top + pitch / 4 * 2, w, 2, ink(l.level))
            else Draw.fit(g, text, x + l.indent, top, Draw.dynamic(text, l.text, font), ink(l.level), font, w - l.indent, ink(Level.DIM))
            if (l.value.isNotEmpty()) Draw.right(g, text, x + w, top, l.value, ink(Level.BODY), font)
            n++
        }
        return n
    }

    /**
     * One row of a box at [x], [w] wide, its words' top at [y]: the cursor's lead mark and bright label ([selected]), a row that does
     * not act at the rest level, the [detail] at the right. Every string is DYNAMIC (file names, torrent names, tracker text):
     * sanitized against THIS surface's rasterizer and the exact spec it draws with (review 2026-09-01 R2-W6). POP P5: an ask's
     * choice draws its [mark] before its words ([MARK_W] of the row's room); [cont] is a wrapped row's next line — its words only,
     * at the first line's level and indent; [lead] the cursor's mark (POP P5F: also on a tall row's first line in sight).
     */
    fun row(g: Gray8, x: Int, y: Int, w: Int, label: String, detail: String, selected: Boolean, enabled: Boolean, ink: (Int) -> Int = { it },
            mark: RowMark = RowMark.NONE, cont: Boolean = false, lead: Boolean = selected && !cont) {
        if (lead) Icons.tri(g, x + 6, y + 4, 11, ink(Level.MID))      // focus as brightness plus a small drawn lead mark
        val markW = if (mark == RowMark.NONE) 0 else MARK_W
        // the detail is CAPPED to half the box (review 2026-09-01 F2): an unbounded right-align walked left past the box,
        // painting outside the damage rect and the plane-0 region — undamaged composed ink the mirror check cannot see,
        // shipped as garbage later
        val full = if (detail.isEmpty()) "" else Draw.dynamic(text, detail, fDetail)
        val shown = if (full.isEmpty()) "" else fitEnd(full, fDetail, (w / 2 - 12).coerceAtLeast(0))
        // a detail cut at its HEAD gets the drawn continuation mark on that edge (review §29, the live walk: "nothing queued"
        // read "othing queued" at 130 % with nothing to say it was cut — the §2.4 r3 rule applies to the tail-keeping fit too)
        val cut = shown.length < full.length
        val taken = if (shown.isEmpty()) 0 else text.measure(shown, fDetail) + 8 + (if (cut) 12 else 0)
        val lv = when { !enabled -> Level.REST; selected -> Level.HEAD; else -> Level.BODY }
        // drawn, never a glyph (SYM002; `POPOVER.md` §3.5): a check's box, a radio's diamond, filled when ticked
        if (!cont && mark != RowMark.NONE) {
            val on = mark == RowMark.CHECKED || mark == RowMark.RADIOED
            if (mark == RowMark.CHECK || mark == RowMark.CHECKED) Icons.check(g, x + 20, y + 4, MARK_D, on, ink(lv))
            else Icons.radio(g, x + 20, y + 3, MARK_D + 2, on, ink(lv))
        }
        Draw.fit(g, text, x + 20 + markW, y, Draw.dynamic(text, label, font), ink(lv), font, w - 28 - markW - taken, ink(Level.DIM))
        if (shown.isNotEmpty()) {
            val dlv = ink(if (selected) Level.MID else Level.DIM)
            Draw.right(g, text, x + w - 8, y + 4, shown, dlv, fDetail)
            if (cut) Icons.tri(g, x + w - 8 - text.measure(shown, fDetail) - 4, y + 9, 11, dlv, left = true)
        }
    }

    /** Fit [s] into [maxW] keeping its END (a path/name's tail is the
     *  distinctive part); the caller's row label carries the mark. Cuts on
     *  CODE-POINT boundaries — takeLast on a char index split surrogate
     *  pairs — and binary-searches the fit (log-n measures per paint, was
     *  n² for a long path detail) (R2#20a). */
    private fun fitEnd(s: String, f: FontSpec, maxW: Int): String {
        if (maxW <= 0) return ""
        if (text.measure(s, f) <= maxW) return s
        val bounds = ArrayList<Int>(s.length + 1)
        var i = 0
        while (i < s.length) { bounds.add(i); i += Character.charCount(s.codePointAt(i)) }
        bounds.add(s.length)
        // the tail from bounds[m]: width is monotone in m, so binary-search
        // the SMALLEST start whose tail fits (empty tail always fits)
        var best = s.length
        var a = 0
        var b = bounds.size - 1
        while (a <= b) {
            val m = (a + b) / 2
            if (text.measure(s.substring(bounds[m]), f) <= maxW) { best = bounds[m]; b = m - 1 } else a = m + 1
        }
        return s.substring(best)
    }

    companion object {
        /** Between a key and its value on one line, at least; how far in a value that has its own lines stands. */
        private const val KV_GAP = 12
        private const val KV_INDENT = 16

        /** The box's bottom rule carries the scroll position within the message (§4.5): nothing where every line is in sight. */
        fun scrollRule(g: Gray8, box: Rect, scroll: Int, visible: Int, lines: Int, lv: Int) {
            if (lines <= visible) return
            val span = box.w * visible / lines
            g.fillRect(box.x + ((box.w - span) * (scroll.toDouble() / (lines - visible))).toInt(), box.bottom - 2, span, 2, lv)
        }

        /** The cursor's row while it walks the body's hidden lines: on the body, no row marked. */
        const val ON_BODY = -1

        /** POP P5: a marked row's words stand this far right of an unmarked row's; the mark is [MARK_D] square. */
        const val MARK_W = 20
        const val MARK_D = 12

        /**
         * R4 (`POPOVER.md` §3.5: "Scroll moves the row cursor … or scrolls the body"): one walk over the body's [hidden]
         * lines — each a scroll position, top first — and then the [rows], wrapping at both ends. A body that fits adds no
         * stop; one with no rows (a deck) stops at its ends. Takes and returns (row, scroll).
         */
        fun walk(row: Int, scroll: Int, delta: Int, hidden: Int, rows: Int): Pair<Int, Int> {
            if (rows == 0) return ON_BODY to (scroll + delta).coerceIn(0, hidden)
            val stops = if (hidden > 0) hidden + 1 else 0
            val next = ((if (row == ON_BODY) scroll else stops + row) + delta).mod(stops + rows)
            return if (next < stops) ON_BODY to next else (next - stops) to scroll
        }
    }
}

/**
 * DECK (`POPOVER.md` §3.1; D96 item 11): blocks to read and nothing to choose — no row, so nothing in it looks selectable. A spec of
 * the menu's surface, so it opens, dims and closes as a menu does ([ShellServices.openMenu]); [PopoverKind.DECK] on the stack. A
 * notch moves its body by a line, a tap closes it as a double-tap does. [title] and the keys are our own words: one the face
 * cannot draw refuses the spawn ([MenuSurface.requireFits]); the rest is data, and a character the face lacks shows as `?`.
 */
class DeckSpec(title: String, blocks: List<Block>) : MenuSurface.Spec(title, emptyList(), onCommit = {}, body = blocks)
