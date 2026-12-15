package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Icons
import wm.damage.core.gfx.Level
import wm.damage.core.shell.ActivationSource
import wm.damage.core.shell.Chrome
import wm.damage.core.shell.MenuSurface
import wm.damage.core.shell.WindowView
import wm.damage.core.text.Face
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.windows.games.GamesWindow

/** A drawn line stays inside the box it is given: rules, line boxes, clock digits, bands and strips. */
class InkLayoutTest {
    /**
     * A rasterizer with Clear Sans's MEASURED numbers (the real AWT
     * rasterizer, 2026-09-04: 12 → 15 + 4, 13 → 16 + 4, 16 → 19 + 5,
     * 17 → 20 + 5, 18 → 21 + 6) that inks the way a real face does: a string
     * with no descenders stops at the BASELINE, one with a descender fills
     * ascent + descent. That distinction is the whole point — a band sized to
     * the ascent holds caps and lets descenders hang, and a fake that always
     * fills one or the other cannot tell the two cases apart.
     *
     * Its reported line HEIGHT is one row SHORT of ascent + descent, which is
     * what Clear Sans actually reports (13 inks 20 rows in a 19 px line) and
     * the reason `metrics().lineHeight` is never a line box.
     */
    private class CapText : TextRasterizer {
        private val measured = mapOf(11 to (13 to 4), 12 to (15 to 4), 13 to (16 to 4), 14 to (17 to 5),
            15 to (18 to 5), 16 to (19 to 5), 17 to (20 to 5), 18 to (21 to 6), 19 to (22 to 6),
            21 to (25 to 7), 26 to (31 to 8), 36 to (43 to 11))
        fun asc(f: FontSpec) = measured[f.sizePx]?.first ?: Math.round(f.sizePx * 7.0 / 6).toInt()
        fun desc(f: FontSpec) = measured[f.sizePx]?.second ?: Math.round(f.sizePx / 3.0).toInt()
        fun ink(f: FontSpec) = asc(f) + desc(f)
        override fun measure(text: String, font: FontSpec): Int = text.length * (font.sizePx / 2 + 1)
        override fun metrics(font: FontSpec) =
            FontMetrics(asc(font), desc(font), maxOf(1, asc(font) + desc(font) - 1))
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
            if (text.isBlank()) return
            val deep = text.any { it in DESCENDERS }
            surface.fillRect(x, y, measure(text, font), if (deep) ink(font) else asc(font), level)
        }
        override fun covers(text: String, font: FontSpec) = true

        companion object {
            /** The characters that put ink below the baseline. */
            const val DESCENDERS = "gjpqy,;()[]{}/@"
        }
    }

    // ================================================================ §30 #2
    /**
     * The context menu's title rule struck through the title the same way —
     * `snapshots/13-files-menu.png` shows the rule across the bottom of
     * "BIN". The title is placed from its measured ascent now, and the rule
     * is painted BEFORE it so a future regression shows as ink on the rule
     * rather than as a silent clip.
     */
    @Test
    fun theMenuRuleDoesNotStrikeItsTitle() {
        val tx = CapText()
        val m = MenuSurface(tx)
        m.openWith(MenuSurface.Spec("bin", listOf(MenuSurface.Item("Open"), MenuSurface.Item("Delete")), onCommit = {}))
        val l = Layout()
        val g = Gray8(640, 480)
        val box = m.paint(g, l)!!
        val ruleRow = (box.y until box.bottom).first { y ->
            (box.x + 8 until box.right - 8).all { x -> g[x, y] == Level.FAINT }
        }
        for (y in ruleRow until ruleRow + 2) {
            val vals = (box.x + 8 until box.right - 8).map { g[it, y] }.toSet()
            assertEquals(setOf(Level.FAINT), vals, "row $y is the title rule — the title is drawn through it")
        }
        // …and count the title's own ink, which catches the defect whichever
        // way round the two are painted: a rule drawn LAST simply eats the
        // rows it lands on, and the rule-row check above cannot see that
        var dim = 0
        for (y in box.y until box.bottom) for (x in box.x until box.right) if (g[x, y] == Level.DIM) dim++
        val bracketing = 4 * box.w                       // the two 2 px box rules
        val title = tx.measure("BIN", FontSpec(Face.SYSTEM, 13, bold = true)) * tx.asc(FontSpec(Face.SYSTEM, 13, bold = true))
        assertEquals(bracketing + title, dim,
            "the title's ink is ${dim - bracketing} px, not $title — the rule ate some of it")
    }

    // ================================================================ §30 #3
    /**
     * Games' documents sized their line box from `metrics().lineHeight`,
     * which for Clear Sans is one to two rows SHORTER than the ink, and they
     * mix a 17 px bold heading into a 13/16 px body. Every line drew past its
     * own line rect — and `Shell.paintDocSlice` renders each line into a
     * buffer exactly one line box tall, so the first scroll chopped the
     * descenders off every row and the settle repaint baked the chop in.
     */
    @Test
    fun gamesDocumentsHoldTheInkTheyDraw() {
        val bg = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val tx = CapText()
            val w = GamesWindow(tx, bg) { 1_700_000_000_000L }
            w.onActivate(ProbeServices, ActivationSource.MAIN)
            // the root list → Bankroll (a document), then Standings → a character
            val root = w.view() as WindowView.ListView
            val bank = (0 until root.rowCount()).first { i ->
                w.let { _ -> root.model.cursor = i; w.rootRow == "Bankroll" }
            }
            root.onCommit(bank)
            assertNoInkPastTheLineBox(w, "Bankroll")
        } finally {
            bg.cancel()
        }
    }

    private fun assertNoInkPastTheLineBox(w: GamesWindow, what: String) {
        val v = w.view()
        assertTrue(v is WindowView.DocView, "$what should be a document")
        v as WindowView.DocView
        val width = 580
        var checked = 0
        for (i in 0 until minOf(v.lineCount(), 24)) {
            // the SAME rect the line is given, on a surface with room BELOW it:
            // any pixel past the rect is ink the slide path's per-line buffer
            // silently loses
            val g = Gray8(width, v.lineHeight * 3)
            v.paintLine(g, i, Rect(0, 0, width, v.lineHeight))
            val over = (v.lineHeight until g.h).filter { y -> (0 until width).any { g[it, y] != 0 } }
            assertTrue(over.isEmpty(),
                "$what line $i inks rows $over past its ${v.lineHeight} px line box")
            if ((0 until v.lineHeight).any { y -> (0 until width).any { g[it, y] != 0 } }) checked++
        }
        assertTrue(checked >= 3, "$what should have drawn some lines (drew $checked)")
    }

    private fun lit(g: Gray8, r: Rect): Int {
        var n = 0
        for (y in r.y until r.bottom) for (x in r.x until r.right) if (g[x, y] != 0) n++
        return n
    }

    // ================================================================ §30 #5
    /**
     * The title bar's AM/PM marker sat at a constant `+52` — which is `4 +
     * the widest time` at 100 %, i.e. a ZERO gap ("10:20PM" on the glass) —
     * and one step up the font ladder the time is 53 px wide, so the marker
     * landed inside the last digit. Both the marker's x and the cell's width
     * are measured now.
     */
    @Test
    fun theClockMarkerNeverTouchesTheTime() {
        for (px in listOf(16, 18, 19, 21)) {
            val tx = CapText()
            val chrome = Chrome(ScaledChromeText(tx, px))
            val need = chrome.clockCellWidth()
            val w = chrome.clockWidths()
            assertTrue(need >= Chrome.CLOCK_PAD + w[0] + Chrome.CLOCK_GAP + w[1] + Chrome.CLOCK_PAD,
                "the ${px}px clock cell ($need) cannot hold ${w[0]} + ${w[1]}")
            val cell = Rect(0, 0, need, Layout.TOP_H)
            // the two halves drawn APART, so where each one really lands is
            // observable rather than inferred from their union
            val gTime = Gray8(need + 64, Layout.TOP_H)
            chrome.paintClockText(gTime, cell, "12:38", "")
            val gMark = Gray8(need + 64, Layout.TOP_H)
            chrome.paintClockText(gMark, cell, "", "PM")
            val timeEnd = (0 until gTime.w).last { x -> (0 until gTime.h).any { gTime[x, it] != 0 } }
            val markerStart = (0 until gMark.w).first { x -> (0 until gMark.h).any { gMark[x, it] != 0 } }
            val markerEnd = (0 until gMark.w).last { x -> (0 until gMark.h).any { gMark[x, it] != 0 } }
            assertTrue(markerStart > timeEnd,
                "at ${px}px the AM/PM marker starts at $markerStart, on top of a time ending at $timeEnd")
            assertTrue(markerEnd < cell.right, "the marker ($markerEnd) leaves the ${need}px cell")
        }
    }

    /** The chrome's own faces at one step of the ladder. */
    private class ScaledChromeText(private val base: TextRasterizer, private val px: Int) : TextRasterizer {
        private fun map(f: FontSpec) = FontSpec(f.face, maxOf(6, f.sizePx * px / 16), f.bold, f.italic)
        override fun measure(text: String, font: FontSpec) = base.measure(text, map(font))
        override fun metrics(font: FontSpec) = base.metrics(map(font))
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) =
            base.draw(surface, x, y, text, map(font), level)
        override fun covers(text: String, font: FontSpec) = base.covers(text, map(font))
    }

    // ================================================================ §30 #6
    /**
     * The MEDIUM seven-segment readout put its last digit at `x0 + 84` where
     * every other pair is 24 apart, so the minutes printed with a visible gap
     * — "10:2 1" in Music Mode's clock.
     */
    @Test
    fun theMediumClockDigitsAreEvenlySpaced() {
        val g = Gray8(160, 40)
        Icons.sevenSegClockMedium(g, 0, 0, 10, 88)
        val cols = (0 until g.w).filter { x -> (0 until g.h).any { g[x, it] != 0 } }
        // the lit column RUNS: the '1' is only its two right bars, then the
        // three full digits and the colon between them
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        starts.add(cols.first())
        for (i in 1 until cols.size) if (cols[i] != cols[i - 1] + 1) { ends.add(cols[i - 1]); starts.add(cols[i]) }
        ends.add(cols.last())
        assertEquals(listOf(14, 24, 47, 56, 80), starts,
            "the minute pair sits at 56 and 80 — the same 24 px pitch as the hours")
        assertEquals(97, ends.last(), "the medium readout is 98 px wide, not 102")
        assertEquals(listOf(6, 5, 5, 6), (1 until starts.size).map { starts[it] - ends[it - 1] - 1 },
            "every digit gap matches the large face's 6 px, the colon's two are 5")
    }

    // ================================================================ §30 #7
    /**
     * The wheel's own rule must not cross the name it brackets.
     *
     * §28 #11 sized the centre band from the name's ASCENT — the top half of
     * the promise. The name is drawn at `bandTop + 64` and inks
     * `ascent + descent`, so on the live wheel at 130 % the lower rule landed
     * on row 288 with "Settings" still inking 290-292 and the rule struck
     * straight through the word. Measured on the running program, pinned here.
     */
    @Test fun theSwitcherBandHoldsTheNameItDraws() {
        for (scale in listOf(1.0, 1.15, 1.2)) {
            val text = wm.damage.core.text.StyledText(ScalingText()) {
                wm.damage.core.text.StyleTransform(scale = scale).apply(it)
            }
            val sw = wm.damage.core.shell.Switcher(text)
            // a name with a DESCENDER: the ascent alone would say it fits
            val a = NamedWin("a", "Paging")
            val b = NamedWin("b", "Other")
            val c = NamedWin("c", "Third")
            sw.openWith(a, listOf(a, b, c))
            val l = Layout(Rect(0, 0, 640, 480))
            val g = Gray8(640, 480)
            val p = sw.paint(g, l)
            // no window is dirty, so HOT ink is the centre name and nothing else
            val hot = (p.y until p.bottom).filter { y -> (p.x until p.right).any { x -> g[x, y] == Level.HOT } }
            // the panel's leftmost column carries the rules and nothing else:
            // both icons and both names are inset well past it
            val rules = (p.y until p.bottom).filter { y -> g[p.x, y] == Level.DIM }
            assertTrue(hot.isNotEmpty(), "scale $scale: the centre name drew nothing")
            assertTrue(rules.size >= 2, "scale $scale: the wheel drew ${rules.size} band rules")
            val under = rules.filter { it > hot.first() }
            assertTrue(under.isNotEmpty(), "scale $scale: no band rule under the name")
            assertTrue(hot.last() < under.first(),
                "scale $scale: the name inks rows ${hot.first()}..${hot.last()} and the band rule " +
                    "under it starts at ${under.first()} — the rule crosses the name")
            // and every neighbour stays clear of the rules too
            val above = rules.filter { it < hot.first() }
            val dim = (p.y + 2 until above.last()).filter { y ->
                (p.x until p.right).any { x -> g[x, y] != 0 }
            }
            if (dim.isNotEmpty()) assertTrue(dim.last() < above.last(),
                "scale $scale: the upper neighbour inks row ${dim.last()}, the rule is at ${above.last()}")
        }
    }

    // ================================================================ §30 #8
    /**
     * Every line a seat cell draws stays inside the cell the table allocator
     * handed it.
     *
     * Measured live at the 288 rung with the global scale at 130 %: the 15 px
     * name and the 14 px stack ink 49 rows into a 29 px cell, so every
     * opponent's stack was drawn through the top edge of the board's card
     * slots — ink outside the rect its own allocator promised, the standing
     * §27 defect.
     */
    @Test fun theHoldemSeatStripStaysInsideItsBand() {
        val who = (0 until 6).map { wm.damage.core.windows.games.kit.Seats.Occupant("c$it", "Seat $it", human = it == 0) }
        for (scale in listOf(1.0, 1.15, 1.3)) {
            for (panel in listOf(288, 352, 416, 480)) {
                val text = wm.damage.core.text.StyledText(ScalingText()) {
                    wm.damage.core.text.StyleTransform(scale = scale).apply(it)
                }
                val view = wm.damage.core.windows.games.holdem.HoldemView(text)
                val table = wm.damage.core.windows.games.holdem.HoldemTable.start(
                    wm.damage.core.windows.games.holdem.HoldemRules.Table.REGULAR, 7L, who, IntArray(6) { 200 })
                val v = table.view()
                val g = Gray8(640, 480)
                val content = Layout(Rect(0, 0, 640, panel)).content
                view.paint(g, content, wm.damage.core.windows.games.holdem.HoldemView.Model(
                    v = v, spec = table.spec, mySeat = 0, revealed = 0, cast = emptyMap(), cursor = 1,
                    showStats = true, archetypes = false, handsToLevel = 20))
                val t = view.layout!!
                // the gap the allocator left between the seat strip and the
                // board is the promise: nothing may be drawn in it
                for (i in 0 until 5) {
                    val cell = t.seatCell(i, 5)
                    for (y in cell.bottom until t.board.y) for (x in cell.x until cell.right) {
                        assertEquals(0, g[x, y],
                            "scale $scale panel $panel seat $i: ink at ($x,$y) between the cell " +
                                "$cell and the board ${t.board} — the seat painted past its band")
                    }
                    // and the MONEY is still there: dropping the second row
                    // to make the band fit took every opponent's stack off a
                    // poker screen, which is the other half of the defect.
                    // The stack is right-aligned, so the cell's right third
                    // carries it in both the two-row and the compact form.
                    val moneyInk = (cell.y until cell.bottom).sumOf { y ->
                        (cell.x + 2 * cell.w / 3 until cell.right).count { x -> g[x, y] != 0 }
                    }
                    assertTrue(moneyInk > 0,
                        "scale $scale panel $panel seat $i: nothing is drawn in the money column " +
                            "of $cell — the seat says who but not how much")
                }
            }
        }
    }

    // ================================================================ §30 #11
    /**
     * A line box is the larger of the face's line height and its MEASURED
     * ink, never the line height alone.
     *
     * AWT ceils ascent and descent separately and the height once, so
     * JetBrains Mono 16 inks 25 rows against a 24 px line at 115 % and 29
     * against 28 at 130 % (measured against the real rasterizer). A box a row
     * short of its own text puts every line's descenders in the tops of the
     * next — the §29 rhythm defect — and presses the bottom line against the
     * rect it is drawn in.
     */
    @Test fun theFlowLineBoxHoldsTheInkItDraws() {
        for (scale in listOf(0.85, 1.0, 1.15, 1.3)) {
            val text = wm.damage.core.text.StyledText(ShortLineText()) {
                wm.damage.core.text.StyleTransform(scale = scale).apply(it)
            }
            val flow = wm.damage.core.windows.tmux.FlowRender(text)
            val f = FontSpec(Face.MONO, wm.damage.core.windows.tmux.FlowRender.BASE_SIZE)
            val ink = text.metrics(f).let { it.ascent + it.descent }
            assertTrue(flow.lineH() >= ink,
                "scale $scale: the flow's ${flow.lineH()} px line box cannot hold its $ink px ink")
        }
    }

    // ---------------------------------------------------------------- fakes
    private object ProbeServices : wm.damage.core.shell.ShellServices {
        override fun requestRender(window: wm.damage.core.shell.DamageWindow) {}
        override fun setOperation(op: String) { ProbeOps.seen.add(op) }
        override fun notifyInternal(source: String, body: String, urgent: Boolean,
            appId: String?, thread: String, target: String?, answer: Boolean) {}
        override fun openWindow(id: String, target: String?): Boolean = false
        override fun runOnShell(action: () -> Unit) = action()
        override fun docContentWidth(): Int = 560
        override fun docContentHeight(): Int = 384
    }

    /** A window that exists only to carry a NAME into the switcher. */
    private class NamedWin(id: String, name: String) :
        wm.damage.core.shell.DamageWindow(id, name, wm.damage.core.gfx.IconKind.FILES) {
        private val model = wm.damage.core.shell.ListModel()
        override fun view(): WindowView = WindowView.ListView(model, { 0 },
            { _: Gray8, _: Int, _: Rect, _: Boolean -> }, { _: Gray8, _: Rect, _: Int -> }, { })
        override fun title() = "root"
        override fun summary() = Summary("root")
        override fun saveState() = kotlinx.serialization.json.JsonObject(emptyMap())
        override fun restoreState(state: kotlinx.serialization.json.JsonObject) {}
    }

    /** A face whose reported line height is a row SHORT of its ink — what AWT
     *  actually reports for JetBrains Mono at several of the ladder's scales. */
    private class ShortLineText : TextRasterizer {
        private fun asc(f: FontSpec) = Math.ceil(f.sizePx * 1.1).toInt()
        private fun desc(f: FontSpec) = Math.ceil(f.sizePx * 0.35).toInt()
        override fun measure(text: String, font: FontSpec): Int = text.length * maxOf(4, font.sizePx * 3 / 5)
        override fun metrics(font: FontSpec) =
            FontMetrics(asc(font), desc(font), asc(font) + desc(font) - 1)
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
            surface.fillRect(x, y, measure(text, font), asc(font) + desc(font), level)
        }
        override fun covers(text: String, font: FontSpec) = true
    }

    /** Records the operations a window reports, so a pin can tell "it did
     *  something" from "it silently did nothing". */
    private object ProbeOps {
        val seen = ArrayList<String>()
        fun clear() = seen.clear()
    }
}
