package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertTrue

class ScaledPaintTest {

    private fun scaled(s: Double) = wm.damage.core.text.StyledText(ScalingText()) {
        wm.damage.core.text.StyleTransform(scale = s).apply(it)
    }

    /**
     * §28 #7 — the menu box's rhythm was three constants (an 18 px title
     * band, a 24 px row pitch, the box height from both) sized for the chrome
     * face at 100 %. Under the global font scale the title's baseline fell
     * below its own rule and the last row's ink ran past the box's bottom —
     * outside the menu's damage rect. Both follow the measured face now.
     */
    @Test
    fun aScaledMenuKeepsItsRowsInsideTheBoxAndItsTitleAboveTheRule() {
        val text = scaled(1.2)
        val menu = wm.damage.core.shell.MenuSurface(text)
        menu.openWith(wm.damage.core.shell.MenuSurface.Spec("title",
            listOf(wm.damage.core.shell.MenuSurface.Item("One"), wm.damage.core.shell.MenuSurface.Item("Two"),
                wm.damage.core.shell.MenuSurface.Item("Three")), onCommit = {}))
        val l = wm.damage.core.geom.Layout(wm.damage.core.geom.Rect(0, 0, 640, 480))
        val g = wm.damage.core.gfx.Gray8(640, 480)
        val box = menu.paint(g, l)!!
        var below = 0
        for (y in box.bottom until 480) for (x in 0 until 640) if (g[x, y] != 0) below++
        assertTrue(below == 0, "a scaled menu inked $below pixels below its own box")
        // The title's BASELINE must not fall past the rule. Since §30 the
        // title is placed from its measured ascent so the baseline lands ON
        // the band's last row, and the rule is painted BEFORE it — so the
        // rule is located past the title's own columns (a box-glyph fake
        // covers everything it draws over, descent included).
        val fTitle = wm.damage.core.text.FontSpec(wm.damage.core.text.Face.SYSTEM, 13, bold = true)
        val titleW = text.measure("TITLE", fTitle)
        var ruleY = -1
        for (y in box.y + 4 until box.bottom) {
            if ((box.x + 12 + titleW until box.right - 12).all { x -> g[x, y] == wm.damage.core.gfx.Level.FAINT }) { ruleY = y; break }
        }
        assertTrue(ruleY >= 0, "no title rule found in the box")
        val titleTop = (box.y + 2 until box.bottom).first { y ->
            (box.x + 8 until box.x + 8 + titleW).any { x -> g[x, y] == wm.damage.core.gfx.Level.DIM }
        }
        val baseline = titleTop + text.metrics(fTitle).ascent
        assertTrue(baseline <= ruleY, "the title's baseline ($baseline) falls past its rule ($ruleY)")
    }

    /**
     * §28 #9 — the table's status band was a 24 px constant. Under a per-app
     * scale the 33 px status line spilled into the hole-card plane below it
     * and was drawn shifted: a cut through the text on every frame. The band
     * and your line are sized from the measured ink now; at 100 % the
     * measured values are the design numbers.
     */
    @Test
    fun aScaledStatusLineStaysOutOfTheHolePlane() {
        val text = scaled(1.3)
        val view = wm.damage.core.windows.games.holdem.HoldemView(text)
        val who = (0 until 6).map { wm.damage.core.windows.games.kit.Seats.Occupant("c$it", "Seat $it", human = it == 0) }
        val table = wm.damage.core.windows.games.holdem.HoldemTable.start(
            wm.damage.core.windows.games.holdem.HoldemRules.Table.REGULAR, 7L, who, IntArray(6) { 200 })
        val v = table.view()
        val g = wm.damage.core.gfx.Gray8(640, 480)
        val content = wm.damage.core.geom.Layout(wm.damage.core.geom.Rect(0, 0, 640, 480)).content
        view.paint(g, content, wm.damage.core.windows.games.holdem.HoldemView.Model(
            v = v, spec = table.spec, mySeat = 0, revealed = 0, cast = emptyMap(), cursor = -1,
            showStats = true, archetypes = false,
            handsToLevel = wm.damage.core.windows.games.holdem.HoldemRules.handsToNextLevel(v.handNo)))
        val t = view.layout!!
        val fStatusBig = wm.damage.core.text.FontSpec(wm.damage.core.text.Face.SYSTEM, 17, bold = true)
        val ink = text.metrics(fStatusBig).let { it.ascent + it.descent }
        assertTrue(t.status.h >= ink, "the status band ${t.status.h} cannot hold its ${ink} px line")
        // the hole plane starts two rows above the hole band (HoldemView.holePlane):
        // nothing the status band draws may reach it
        var lit = 0
        for (y in t.hole.y - 2 until t.hole.y) for (x in t.status.x until t.status.right) if (g[x, y] != 0) lit++
        assertTrue(lit == 0, "status ink ($lit px) reached the hole plane at 130 %")
        // and at 100 % the bands are the design's own numbers
        val v100 = wm.damage.core.windows.games.holdem.HoldemView(ScalingText())
        v100.paint(wm.damage.core.gfx.Gray8(640, 480), content, wm.damage.core.windows.games.holdem.HoldemView.Model(
            v = v, spec = table.spec, mySeat = 0, revealed = 0, cast = emptyMap(), cursor = -1,
            showStats = true, archetypes = false, handsToLevel = 20))
        assertTrue(v100.layout!!.status.h >= 24 && v100.layout!!.yourLine.h >= 24,
            "the 100 % bands must be at least the design's 24 px")
    }

    /** §28 #8 — the tmux status script's tail must drop blank rows first
     *  (see LocalTmuxProvider.STATUS_SCRIPT): `capture-pane -p` prints the
     *  whole visible pane, trailing empties included. */
    @Test
    fun theTmuxStatusTailSkipsBlankRows() {
        val script = wm.damage.core.windows.tmux.LocalTmuxProvider.STATUS_SCRIPT
        assertTrue(script.contains("grep -v '^[[:space:]]*\$' | tail -5"),
            "the per-session tail must filter blank rows before taking the last five:\n$script")
    }
}
