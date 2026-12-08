package wm.damage.core.shell

import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Icons
import wm.damage.core.gfx.Level
import wm.damage.core.text.DrawnStrings
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer

/**
 * Main — the dashboard and rest state (DESIGN.md §4.2). A fixed lens band with
 * the window list panning through it; three columns (icon · name dim · summary
 * brighter); numerics right-aligned; overflow gets the drawn continuation mark;
 * Settings is the last entry so one scroll up from the top lands on it.
 *
 * Two appearances: ACTIVE (full dashboard) and RESTING (lens + dim names only —
 * icons drop at rest, the exact fix BUD005 forced when row icons pushed resting
 * ink to 5.4 %).
 */
class MainSurface(
    private val text: TextRasterizer,
    private val windows: () -> List<DamageWindow>,
    private val onCommit: (DamageWindow) -> Unit,
    /** §4.2 Settings "Presence": 0 = rows away entirely at rest, 1 = dim names. */
    private val presence: () -> Int = { 1 },
    /** Theme icons (2026-09-01); null/miss falls back to the drawn set. */
    private val icons: () -> wm.damage.core.gfx.IconSource? = { null },
) : ListSurface {
    val model = ListModel()
    var resting = false

    private val fSmall = FACES[0]
    private val fRow = FACES[1]
    private val fRowB = FACES[2]

    companion object {
        /** Main's three faces: a row's name (small bold), its summary and detail (the row face), the band's name (bold). */
        val FACES = listOf(FontSpec(Face.SYSTEM, 13, bold = true), FontSpec(Face.SYSTEM, 18), FontSpec(Face.SYSTEM, 18, bold = true))
        /** C4 K3F (decisions D85 1 (d)): how far a row's words may reach — the widths (px) of the lines of text a form draws
         *  in the line face ([FACES]`[1]`) and the rects its blocks (8) and a cut line's mark (11: [Icons.tri]) fill. */
        class Words(val widths: List<Int>, val fills: Int)

        /** [paintRow]'s words in a row [w] px wide ([band] false), [paintLens]' in the band ([band], the name ending at
         *  [nameEnd]), each without and with the progress blocks: what a text-row record's room is sized for. */
        fun words(w: Int, band: Boolean, nameEnd: Int): List<Words> =
            if (!band) listOf(Words(listOf(w - 24 - 160), 11), Words(listOf(w - 24 - 160 - 152), 8 + 11))
            else listOf(Words(listOf(w - 16 - (nameEnd + 16), w - 20 - 72), 2 * 11), Words(listOf(w - 16 - (nameEnd + 16), w - 212 - 20 - 72), 8 + 2 * 11))
    }

    override fun view(): WindowView.ListView = WindowView.ListView(
        model,
        rowCount = { windows().size },
        paintRow = ::paintRow,
        paintLens = ::paintLens,
        onCommit = { idx -> windows().getOrNull(idx)?.let(onCommit) },
    )

    fun focusedWindow(): DamageWindow? = windows().getOrNull(model.cursor)

    // ------------------------------------------------------------------ build C2: Main's bound list (stage DM2)
    /** Main's list as staged on the glasses, set by the shell ([ListBinding]) once every record is counted (field 17)
     *  and cleared when the staging goes; null while nothing staged is counted. Loop-confined, like the model. */
    override var offered: wm.damage.core.local.BoundList? = null

    /** What Main offers the rules while it is in front (`FIRMWARE.md` §6.7 "the bound list is the list in front"; the
     *  shell decides "in front, nothing over it"): its staged list once counted, else null. */
    override fun bound(): wm.damage.core.local.BoundList? = offered

    /** Main's row (the phone's own, P3). */
    override fun row(): Int = model.cursor

    /** row := [row] — an adoption (P3) or a tap's correction (the tap rule (4)): the lens drew it, nothing of the phone's
     *  own moves. */
    override fun setRow(row: Int) { model.cursor = row }

    /** A re-stage's cursor shift (the LIST's): Main's rows never reorder — a staging is of the windows in their one
     *  order, and the cursor is an index into it — so 0. */
    override fun shift(from: wm.damage.core.local.BoundList, to: wm.damage.core.local.BoundList): Int = 0

    /** What a row's staged picture is drawn from, compared at every compose: a change marks the row for its re-stage
     *  (`ListBinding`). The theme's icons and the faces are not in it: a round-robin repaint catches those. The progress
     *  is the bar's lit blocks, as both forms draw it (decisions AL.1: a playing track's position moves at every read). */
    /** B082: the window a row shows (its identity across stagings: a row that changed keeps its segment room). */
    internal fun rowIdentity(index: Int): String? = windows().getOrNull(index)?.id

    internal fun rowKey(index: Int): Any? = windows().getOrNull(index)?.let { w ->
        val s = w.summary()
        listOf(w.name, w.icon, s.copy(progress = s.progress?.let { Icons.blocksLit(it).toDouble() }), w.needs.isNotEmpty())
    }

    private fun paintRow(g: Gray8, index: Int, r: Rect, dim: Boolean) {
        val w = windows().getOrNull(index) ?: return
        if (dim && resting) {
            // resting (§4.2): presence 1 keeps dim names; presence 0 drops the
            // rows entirely — the ink-floor knob actually doing something
            if (presence() >= 1) draw(g, r.x + 40, r.y + 7, w.name.uppercase(), Level.REST, fSmall)
            return
        }
        wm.damage.core.gfx.IconPaint.draw(g, icons(), wm.damage.core.gfx.IconNames.forKind(w.icon),
            r.x + 12, r.y + 6, 20, w.icon, Level.DIM)
        draw(g, r.x + 40, r.y + 7, w.name.uppercase(), Level.DIM, fSmall)
        val s = w.summary()
        val unavailable = w.needs.isNotEmpty() && s.line.isEmpty()
        val summaryX = r.x + 160
        val maxW = r.right - 24 - summaryX - (if (s.progress != null) 152 else 0)
        // substituted ONCE, and that one string is measured, fitted and drawn (0.64 R1): the mark
        // below was decided on the raw summary while the substituted one was drawn, and the two
        // differ in width whenever the face lacks a character — a summary that fit raw was cut
        // with no mark. `Draw.dynamic` returns a covered string as it is, so the draw's own
        // substitution finds nothing left to do.
        val line = Draw.dynamic(text, if (unavailable) "unavailable offline" else s.line, fRow)
        drawFit(g, summaryX, r.y + 5, line, if (unavailable) Level.REST else Level.BODY, fRow, maxW)
        if (s.progress != null) Icons.blocks(g, r.right - 168, r.y + 12, 144, 6, s.progress, level = Level.of(4))
        if (s.more || text.measure(line, fRow) > maxW) Icons.tri(g, r.right - 16, r.y + 11, 11, Level.DIM)
    }

    private fun paintLens(g: Gray8, r: Rect, index: Int) {
        val w = windows().getOrNull(index) ?: return
        val s = w.summary()
        // BAND-HEIGHT icon (Adam, 2026-09-01 — DESIGN §4.5b revised): the
        // focused row's icon spans the 64 px lens at the switcher-class size,
        // "so it can be a better more visually appealing icon"
        wm.damage.core.gfx.IconPaint.draw(g, icons(), wm.damage.core.gfx.IconNames.forKind(w.icon),
            r.x + 8, r.y + 4, 56, w.icon, Level.HEAD)
        val tx0 = r.x + 72
        // Each string of the band is substituted ONCE, here, and that one string is what is
        // measured, fitted and drawn (0.64 R1). The three decisions below — where the name ends,
        // whether line one fits and where a right-aligned one starts, whether the detail is cut —
        // were taken on the raw string while `draw` drew the substituted one. A character the
        // face lacks that measures nothing by itself (a joiner, a variation selector, a control
        // code) becomes a `?` with an advance, so the drawn string is the wider one: a line one
        // placed by its raw width ran right of the band, into the rail's columns and past the
        // rect that is damaged, and a detail that fit raw was cut with no mark.
        val name = Draw.dynamic(text, w.name.uppercase(), fRowB)
        draw(g, tx0, r.y + 8, name, Level.HEAD, fRowB)
        // right-aligned first line, bounded so it can never overrun the name
        // (an unbounded draw was a silent-overlap finding); overflow gets the
        // drawn mark — the lens is the reveal, the mark says "more exists"
        val nameEnd = tx0 + text.measure(name, fRowB) + 16
        val l1Max = r.right - 16 - nameEnd
        val l1 = Draw.dynamic(text, s.line, fRow)
        if (text.measure(l1, fRow) <= l1Max) {
            drawRight(g, r.right - 16, r.y + 8, l1, Level.BODY, fRow)
        } else {
            drawFit(g, nameEnd, r.y + 8, l1, Level.BODY, fRow, l1Max - 16)
            Icons.tri(g, r.right - 14, r.y + 13, 11, Level.DIM)
        }
        // line two sits below line one's MEASURED ink (review §29): 34 at
        // 100 %, lower as the chrome face grows
        val y2 = Draw.lineBelow(text, fRowB, r.y + 8, r.y + 34)
        if (s.detail.isNotEmpty()) {
            // The detail ends 20 px short of whatever stands to its right, so a cut one has
            // room for its mark: the 4 px lead the mark is drawn at, the mark, and clear columns
            // after it. What stands to its right is the progress blocks' left edge when the row
            // has a progress, and the band's own right edge when it has none.
            // Until 0.64 the detail ran 12 px INTO the first block (the blocks are filled after
            // it) with its mark under that block, and with no progress it ran to the band's edge
            // with its mark in the rail's columns, where the next full repaint cleared it: a cut
            // with no mark either way (`CLAUDE.md`, No Truncation). Glyphs under a block also
            // keep the band out of the texture cache: measured on the simulator, 2.4 KB of
            // pixels where the same band ships as a 52 B base and three draws (`OverlayCachedPaintTest`);
            // the two 2.2 KB paints of Main on glass on 2026-11-10 are read as this, inferred —
            // the journal does not hold the string (`HANDOFF.md` §75.3).
            val edge = if (s.progress != null) r.right - 212 else r.right
            val dMax = edge - 20 - tx0
            val detail = Draw.dynamic(text, s.detail, fRow)
            drawFit(g, tx0, y2, detail, Level.BODY, fRow, dMax)
            if (text.measure(detail, fRow) > dMax) Icons.tri(g, tx0 + dMax + 4, y2 + 5, 11, Level.DIM)
        }
        if (s.progress != null) Icons.blocks(g, r.right - 212, y2 + 6, 196, 8, s.progress)
    }

    private fun draw(g: Gray8, x: Int, y: Int, str: String, lv: Int, f: FontSpec) {
        // Main's rows carry EXTERNAL text (summaries from tmux sessions, book
        // titles): substitute-not-throw, like Chrome (review 2026-09-01 L1 —
        // a CJK session name threw mid-repaint and left the content half
        // painted). Our own symbol literals stay guarded by tools/lint.py.
        text.draw(g, (x / 4) * 4, (y / 2) * 2, Draw.dynamic(text, str, f), f, lv)
    }

    private fun drawRight(g: Gray8, xRight: Int, y: Int, str: String, lv: Int, f: FontSpec) =
        draw(g, xRight - text.measure(str, f), y, str, lv, f)

    /** Draw as much as fits; the caller adds the continuation mark. The full
     *  text is always REACHABLE (focus the row and the lens shows it) — that is
     *  what NO TRUNCATION requires; the mark advertises the rest (§4.2). */
    private fun drawFit(g: Gray8, x: Int, y: Int, str: String, lv: Int, f: FontSpec, maxW: Int) {
        // SANITIZE FIRST, then fit: the old order measured the raw string and
        // drew the substituted one, so the fit was computed against glyphs
        // that were never drawn. The cut is the shared code-point-boundary
        // binary search (Draw.prefix) — a walk from the end measured O(n²)
        // substrings of a long summary on the shell loop.
        val s = Draw.dynamic(text, str, f)
        draw(g, x, y, Draw.prefix(text, s, f, maxW), lv, f)
    }
}
