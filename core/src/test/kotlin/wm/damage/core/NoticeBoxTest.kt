package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.put
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.shell.Notifications
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.windows.music.*

/** The notice box: its body, rule, source, queue badge and time each stay in their own place. */
class NoticeBoxTest {
    /** Everything but the source held identical, so any pixel difference in
     *  the badge/clock cell is the source overprinting it. */
    private fun renderNoticeBox(source: String): Pair<Gray8, Rect> {
        val n = Notifications(FakeText())
        val l = Layout()
        n.post(Notifications.Notice(source, "t1", "the body", "14:32"), l)
        n.post(Notifications.Notice("SMS · SECOND", "t2", "the body", "14:32"), l)  // one queued: the badge draws
        repeat(6) { n.stepUnfurl(l, silent = false) }                                // unfurl to full
        val g = Gray8(Geometry.PANEL_W, Geometry.PANEL_H)
        val box = n.paint(g, l, silent = false)!!
        return g to box
    }

    /** The pixels of the header's band from [x0] to the box's right edge that differ between [a] and [b]. */
    private fun differ(a: Gray8, b: Gray8, box: Rect, x0: Int): Int {
        var diff = 0
        for (y in box.y until minOf(box.y + 20, box.bottom)) for (x in x0 until box.right) if (a[x, y] != b[x, y]) diff++
        return diff
    }

    /** With [FakeText] (8 px a character) the badge `+1` is 16 px and the time `14:32` 40 px; the time stands 8 px in from the box's
     *  right, 6 px between the words, the badge and the time. POP P7w moved the badge from the box's middle to beside the time, and
     *  POP P7wF (D249) gives the time's place to the badge when the source does not fit beside both, then cuts the source with the
     *  mark: so the cell is the badge's (and the time's) in the form drawn, each compared with a header of the same form. */
    @Test
    fun notificationSourceNeverOverprintsTheQueueBadge() {
        // form 1: a source that ends 12 px short of the badge, against a short one — the badge and the time unchanged
        val (near, box) = renderNoticeBox("DAMAGE · compositor")
        val (short, _) = renderNoticeBox("SMS · A")
        assertTrue(box.w > 0 && box.h > 0)
        val besideTime = box.right - 8 - 40 - 6 - 16
        var diff = differ(near, short, box, besideTime - 6)
        assertEquals(0, diff, "$diff px of the queue badge / clock cell changed with a longer " +
            "source — the source line is not being fitted to the room before them")
        // form 4: a source wider than the box, against one of the same width that inks nothing (FakeText draws no space) — the
        // same form, so the badge at the right in both, and no ink of the source's in its cell
        val (long, _) = renderNoticeBox("DAMAGE · compositor · a source far longer than its cell")
        val (blank, _) = renderNoticeBox("DAMAGE · " + " ".repeat("compositor · a source far longer than its cell".length))
        diff = differ(long, blank, box, box.right - 8 - 16 - 6)
        assertEquals(0, diff, "$diff px of the queue badge's cell changed with a source too long for the header — " +
            "the source is not cut to the room before the badge")
    }

    /** POP P7wF (D249, form 3): a source too long to stand beside the badge and the time, but not beside the badge alone, is drawn
     *  whole with the badge at the right — the time gives way before a source is cut. With [FakeText]: 22 characters, 176 px, past
     *  the 164 px beside both and inside the 210 px beside the badge. Red on `37782d78` (the header raised there). */
    @Test
    fun aSourceThatFitsWhenTheTimeGivesWayIsDrawnWhole_P7wF() {
        val (g, box) = renderNoticeBox("DAMAGE · " + "a".repeat(22))
        // the header's rows, above its rule (FakeText inks 10 rows from 2 under the line's top; the band is 16 px)
        fun inked(x0: Int, x1: Int) = (x0 until x1).any { x -> (box.y until box.y + 16).any { y -> g[x, y] != 0 } }
        assertTrue(inked(box.x + 8 + 21 * 8, box.x + 8 + 22 * 8 - 2), "the source's last character is drawn: the source is whole")
        assertTrue(!inked(box.right - 8 - 40, box.right - 8 - 16 - 6), "the time gave way: no ink between the source's end and the badge")
        assertTrue(inked(box.right - 8 - 16, box.right - 8), "the badge stands at the right")
    }

    // ------------------------------------------------------------------ F2
    /** The silent box is 200 px but its body was wrapped to the 248 px WINDOW
     *  box: the overflow painted outside the box — cut on the glass with no
     *  mark, and undamaged ink in `composed` nothing would ever send. */
    @Test
    fun theSilentNoticeBodyStaysInsideItsBox() {
        val text = FakeText()
        val n = Notifications(text)
        val l = Layout()
        val notice = Notifications.Notice("SMS · X", "t",
            "a body long enough to overrun the narrow silent box by a wide margin", "12:00")
        n.post(notice, l)
        repeat(6) { n.stepUnfurl(l, silent = true) }
        val g = Gray8(640, 480)
        val box = n.paint(g, l, silent = true)!!
        var outside = 0
        for (y in 0 until 480) for (x in 0 until 640) {
            if (g[x, y] != 0 && !(x >= box.x && x < box.right && y >= box.y && y < box.bottom)) outside++
        }
        assertEquals(0, outside, "the silent notice painted $outside px outside its own damaged box")
    }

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

    // ================================================================ §30 #1
    /**
     * The notification box's top rule STRUCK THROUGH its own source line, the
     * queue badge and the timestamp.
     *
     * The band is 16 px and Clear Sans 13 bold inks 20 (ascent 16 + descent
     * 4); drawn at the constant `+2` the caps ran to row 17 and the rule sits
     * at 16..17. Visible in `snapshots/08-notification-focused.png` as a line
     * through "SMS · MOM" and a bisected "14:32", where `design/shots/
     * notification.png` — the reference this was ported from — has all three
     * clear of it. The source row is now placed from the MEASURED ascent so
     * its baseline lands on the band's last row.
     */
    @Test
    fun theNotificationRuleDoesNotStrikeItsSourceLine() {
        val tx = CapText()
        val n = Notifications(tx)
        val l = Layout()
        n.post(Notifications.Notice("SMS · MOM", "MOM", "on my way, should be there", "14:32"), l)
        n.post(Notifications.Notice("SMS · DAD", "DAD", "another", "14:33"), l)   // a +N badge
        repeat(6) { n.stepUnfurl(l, silent = false) }
        n.takeFocus()
        val g = Gray8(640, 480)
        val box = n.paint(g, l, silent = false)!!
        val full = n.surface.fullRect(n.current!!, l, silent = false)
        assertEquals(full, box, "the box should be fully unfurled")
        // the source rule is the first full-width run of its own level; none
        // of its rows may carry anything else
        val ruleRows = (full.y until full.bottom).filter { y ->
            (full.x until full.right).all { x -> g[x, y] == Level.DIM }
        }
        assertTrue(ruleRows.isNotEmpty(), "the top rule must span the box")
        val top = ruleRows.first()
        for (y in top until top + 2) {
            val vals = (full.x until full.right).map { x -> g[x, y] }.toSet()
            assertEquals(setOf(Level.DIM), vals,
                "row $y of the box is the source rule — the source line, the badge or the " +
                    "timestamp is drawn through it")
        }
        // the source line really is drawn above it (a pin that passes on an
        // empty box is no pin)
        assertTrue((full.y until top).any { y -> (full.x until full.right).any { g[it, y] != 0 } },
            "the source line must be visible above its rule")
    }
}
