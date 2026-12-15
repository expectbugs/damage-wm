package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import wm.damage.core.app.Confirm
import wm.damage.core.app.NoticeAsk
import wm.damage.core.app.NoticeChoice
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.Block
import wm.damage.core.shell.BodyText
import wm.damage.core.shell.ConfirmSpec
import wm.damage.core.shell.DeckSpec
import wm.damage.core.shell.MenuSurface
import wm.damage.core.shell.NoticeSurface
import wm.damage.core.shell.Notifications
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC. POP P4b: the popover family's
 * block renderer (`PopoverBlocks.kt`) — one paint for a menu's rows, a notice's and a confirm's body, and the decks. Surfaces are
 * painted into memory; no shell, no device.
 */
class PopoverBlocksTest {

    /** Every face, size, weight and character draws its own ink, so a string drawn elsewhere, in another font, cut or at another
     *  level is another picture. Latin-1 is covered. */
    private object Ink : TextRasterizer {
        private fun adv(c: Char, f: FontSpec) = f.sizePx / 2 - 2 + c.code % 3 + (if (f.bold) 1 else 0)
        override fun measure(text: String, font: FontSpec): Int = text.sumOf { adv(it, font) }
        override fun metrics(font: FontSpec) = (font.sizePx * 5 / 4).let { FontMetrics(it - 4, 4, it + 2) }
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
            var px = x
            for (c in text) { if (c != ' ') surface.fillRect(px, y + 3 + c.code % 4, adv(c, font) - 1, font.sizePx / 2, level); px += adv(c, font) }
        }
        override fun covers(text: String, font: FontSpec) = text.all { it.code in 32..255 && it.code != 127 }
    }

    private fun layout(h: Int) = Layout(Rect(0, 0, 640, h))
    private fun crc(g: Gray8): String = java.util.zip.CRC32().also { c -> for (y in 0 until g.h) for (x in 0 until g.w) c.update(g[x, y]) }.value.toString(16)

    /**
     * Pixels equal before and after (D96 item 10: no third paint): a menu, a notice and a confirm, in the forms the surfaces draw,
     * are drawn through the shared paint as `e181161c` drew them. The checksums are that tree's, taken by this test there — but for
     * the four notices with a queue badge (`scrolled`, `step 5` at 480 and 288), taken again by this test at POP P7w (the lead's
     * ruling 7: the badge stands beside the time, no longer at the box's middle; every other picture unchanged), and for every
     * notice whose body scrolls (all of them but `one line`, `silent one`, `unfurl` and the emergency band) taken again at POP
     * P7cF: the bottom rule's scroll mark stands inside the bar's inset (every other picture unchanged).
     */
    @Test
    fun aMenuANoticeAndAConfirmAreDrawnAsBefore_P4b() {
        val got = ArrayList<String>()
        fun page(what: String, paint: (Gray8) -> Unit) { val g = Gray8(640, 480); g.fillRect(0, 0, 640, 480, 34); paint(g); got += "$what ${crc(g)}" }
        val items = listOf(MenuSurface.Item("Open"), MenuSurface.Item("Stats", "12.5 MB"), MenuSurface.Item("Restore", "/home/user/a/long/folder/somewhere/under/it"),
            MenuSurface.Item("Nothing here", "no", enabled = false), MenuSurface.Item("A label much wider than the box of two hundred and forty-eight"),
            MenuSurface.Item("日本 a name", "語"), MenuSurface.Item("Delete forever", "cannot be undone"), MenuSurface.Item("Last"))
        val long = "The folder 'Some Thing' goes to the trash,\nwith every file in it and the folders under them, as far down as they go. It can be restored from there " +
            "for as long as the trash holds it.\n\n" + (1..9).joinToString("\n") { "line $it of the body" }
        for (h in listOf(480, 288)) {
            val l = layout(h)
            val m = MenuSurface(Ink)
            m.openWith(MenuSurface.Spec("a title.txt", items, onCommit = {}))
            for (n in 0 until 8) { page("menu $h row $n") { m.paint(it, l) }; m.scroll(1, l) }
            m.close()
            m.openWith(ConfirmSpec(Confirm("Move to Trash?", long, "Move to Trash", double = true), again = {}, onAct = {}))
            for (n in 0 until 3) { page("confirm $h stop $n") { m.paint(it, l) }; m.scroll(1, l) }
            m.close()
            m.openWith(ConfirmSpec(Confirm("Kill?", "'claude' ends.", "Kill", double = true), second = true, again = {}, onAct = {}))
            page("confirm $h second") { m.paint(it, l) }
            val s = NoticeSurface(Ink)
            val n = Notifications.Notice("SMS · MOM", "t", "Dinner is at six, bring the thing we talked about and the other one; the door is open and the dog is fed, so take your time", "12:34")
            val one = n.copy(body = "One line")
            fun notice(what: String, x: Notifications.Notice, focused: Boolean, engine: Boolean = false, step: Int = 0, scroll: Int = 0, queued: Int = 0,
                       silent: Boolean = false, unfurl: Int = 4, rows: NoticeSurface.Rows? = null) =
                page("notice $h $what") { s.paint(it, l, silent, x, s.boxRect(x, unfurl, l, silent), focused, engine, step, scroll, queued, rows) }
            notice("focused", n, true); notice("scrolled", n, true, scroll = 1, queued = 3); notice("one line", one, true)
            notice("step 0", n, false); notice("step 5", n, false, step = 5, queued = 1); notice("engine", n, false, engine = true)
            notice("silent", n, false, silent = true); notice("silent one", one, false, silent = true); notice("unfurl", n, false, unfurl = 2)
            notice("emergency", n.copy(emergency = true, body = "The water tank"), true); notice("emergency waits", n.copy(emergency = true), false, step = 3)
            val act = n.copy(actions = listOf(Notifications.HostAction("ack", "Acknowledge", "x")))
            for ((row, inert) in listOf(0 to false, 1 to false, 1 to true, BodyText.ON_BODY to false))
                notice("rows $row $inert", act, true, rows = NoticeSurface.Rows(listOf("Open", "Acknowledge"), row, booleanArrayOf(false, inert)))
            notice("rows wait", act, false, step = 2, rows = NoticeSurface.Rows(listOf("Open", "Acknowledge"), 0, booleanArrayOf(false, false)))
        }
        assertEquals(GOLDEN.trim().lines().joinToString("\n") { it.trim() }, got.joinToString("\n"), "drawn as before")
    }

    /** [Ink] with tall ink, and every string drawn kept with its place. */
    private class Tall(private val ink: Int) : TextRasterizer {
        val drawn = ArrayList<Triple<String, Int, Int>>()
        override fun measure(text: String, font: FontSpec): Int = Ink.measure(text, font)
        override fun metrics(font: FontSpec) = FontMetrics(ink * 3 / 4, ink - ink * 3 / 4, ink + 2)
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
            drawn += Triple(text, x, y); surface.fillRect(x, y, measure(text, font), ink, level)
        }
        override fun covers(text: String, font: FontSpec) = Ink.covers(text, font)
    }

    /**
     * POP P7n (his ruling 2026-12-12, "3 is good"): a face whose body inks 25 (Clear Sans 17's, measured on the PC: a 26 pitch)
     * shows a notice's three body lines again — 6 px less padding between the rules and the body (2 above, 4 below) — in a box
     * of 104, the bound of the glasses' capture region; the silent box has the same padding, and so has an ask (P7nF, D269 item 2:
     * its body's three lines too, its rows under them inside the content 4 px clear, its box the one its program is laid out for); a
     * face inking 21 keeps 12 and its three lines. Watched red on main's rule (the padding fixed at 12): two lines in a box of 84;
     * the ask's lines watched red on P7n's head (an ask at 12: two body lines).
     */
    @Test
    fun aNoticeOnAnOddInkShowsThreeBodyLinesInsideTheBound_P7n() {
        val drawn = ArrayList<Pair<String, Int>>()
        val odd = object : TextRasterizer by Ink {
            override fun metrics(font: FontSpec) = if (font.sizePx >= 17) FontMetrics(20, 5, 27) else Ink.metrics(font)
            override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) { drawn += text to y; Ink.draw(surface, x, y, text, font, level) }
        }
        val words = listOf("one", "two", "three", "four")
        val n = Notifications.Notice("SMS · MOM", "t", words.joinToString("\n"), "12:34")
        for (h in listOf(480, 288)) {
            val l = layout(h)
            val s = NoticeSurface(odd)
            assertEquals(NoticeSurface.PAD_TIGHT to 3, s.bodyPad(l) to s.maxLines(l), "the padding and the body lines at a 26 pitch, height $h")
            val box = s.fullRect(n, l, false)
            assertEquals(104, box.h, "16 + 2 + 2 + 3 × 26 + 4 + 2, height $h")
            drawn.clear()
            s.paint(Gray8(640, 480), l, false, n, box, true, false, Notifications.GRACE_STEPS, 0, 0)
            assertEquals(listOf("one", "two", "three").mapIndexed { i, w -> w to box.y + 20 + i * 26 }, drawn.filter { it.first in words },
                "three lines, from 2 px under the top rule, the last 4 px over the bottom one, height $h")
            assertEquals(16 + 4 + NoticeSurface.PAD_TIGHT + 26, s.fullRect(n, l, true).h, "the silent box: the same padding, height $h")
            val ask = n.copy(ask = NoticeAsk(listOf(NoticeChoice("y", "Yes"), NoticeChoice("n", "No"))))
            val aw = s.wrapped(ask, l)
            assertEquals(3 + minOf(aw.rows.sumOf { it.size }, s.rowsCap(aw, l)), s.linesFor(ask, l), "an ask: its body's three lines at the face's padding and its rows in sight, height $h")
            val askBox = s.fullRect(ask, l, false)
            assertEquals(s.windowBox(s.linesFor(ask, l), l), askBox, "an ask's box has the face's padding: the box its program is laid out for, height $h")
            assertTrue(askBox.y >= l.content.y + 4 && askBox.bottom <= l.content.bottom - 4, "an ask's box $askBox inside the content ${l.content} 4 px clear, height $h")
            val even = NoticeSurface(Ink)
            assertEquals(NoticeSurface.PAD to 3, even.bodyPad(l) to even.maxLines(l), "a face inking 21: the design's padding, height $h")
            assertEquals(104, even.fullRect(n, l, false).h, "16 + 2 + 6 + 3 × 24 + 6 + 2, height $h")
        }
    }

    private val blocks = listOf(Block.Heading("A name that is long enough to take more than the one line of the box it is in.txt"), Block.Kv("Size", "12.5 MB"),
        Block.Kv("Was", "/home/user/a/long/folder/somewhere/under/it/and/one/more"), Block.Rule, Block.Text("Plain words, whole,\nand a line of their own."), Block.Kv("Last", "one"))

    /** A deck's bands are the face's measured ink (`CLAUDE.md`: a rect a paint returns is a promise): no line runs into the next,
     *  none leaves the box, and the walk draws every word whole. Watched with the pitch a constant (24). */
    @Test
    fun aDecksLinesStandOnTheMeasuredInkInsideTheBox_P4b() {
        for (ink in listOf(16, 24, 34)) for (h in listOf(480, 288)) {
            val tx = Tall(ink); val l = layout(h); val m = MenuSurface(tx); val d = DeckSpec("Stats", blocks)
            m.requireFits(d, l); m.openWith(d)
            val box = m.rect(l)!!; val b = m.bodyOf(d, l)!!
            assertTrue(l.content.contains(box), "ink $ink, height $h: $box in ${l.content}")
            val words = HashSet<String>()
            for (n in 0..b.hidden) {
                tx.drawn.clear()
                val g = Gray8(640, 480); m.paint(g, l)
                for (y in 0 until g.h) for (x in 0 until g.w) if (g[x, y] != 0) assertTrue(x in box.x until box.right && y in box.y until box.bottom, "ink $ink, height $h: ink at $x,$y, the box $box")
                val ys = tx.drawn.drop(1).map { it.third }.distinct()            // the title is the first
                for ((a, c) in ys.zipWithNext()) assertTrue(c - a >= ink, "ink $ink, height $h: a line at $a runs into the one at $c")
                assertTrue(ys.last() + ink <= box.bottom - 2, "ink $ink, height $h: the last line at ${ys.last()} in $box")
                words += tx.drawn.map { it.first }
                m.scroll(1, l)
            }
            assertEquals(b.hidden, m.scroll, "a notch past the last line stays there")
            for (x in b.lines) for (t in listOf(x.text, x.value)) assertTrue(t.isEmpty() || t in words, "ink $ink, height $h: '$t' is never drawn whole")
            assertEquals(blocks.joinToString("") { it.words() }.filterNot { it.isWhitespace() }, b.lines.joinToString("") { it.text + it.value }.filterNot { it.isWhitespace() }, "every word, in its order")
        }
    }

    /** `POPOVER.md` §3.6: a character the face cannot draw in the deck's own words refuses the spawn; in data it shows as `?`.
     *  Watched with the check off. */
    @Test
    fun aDecksOwnWordsOutsideTheFaceRefuseTheSpawn_P4b() {
        val m = MenuSurface(Ink); val l = layout(480)
        for (d in listOf(DeckSpec("語", blocks), DeckSpec("Stats", listOf(Block.Kv("語", "1")))))
            assertTrue("cannot draw" in assertFailsWith<IllegalStateException> { m.requireFits(d, l) }.message!!)
        val d = DeckSpec("Stats", listOf(Block.Heading("語.txt"), Block.Kv("Was", "/語")))
        m.requireFits(d, l)
        assertEquals(listOf("?.txt" to "", "Was" to "/?"), m.bodyOf(d, l)!!.lines.map { it.text to it.value })
    }

    private val p6b = listOf(Block.Heading("Tonight"),
        Block.Item("A point long enough that it takes more than one line of the box it is in, hung under its own words"),
        Block.Item("12. A numbered point long enough that it takes more than one line of the box, hung under its words"),
        Block.Item("A nested point", 2),
        Block.Quote("Quoted words long enough to take more than the one line of the box they are in, set in from the rule"),
        Block.Mono("fun main() {\n    println(\"a line of code long enough that it wraps at the box's width, nothing cut\")\n}"),
        Block.Table(listOf("Name", "Size"), listOf(listOf("phone.apk", "41 MB"), listOf("desktop.jar", "88 MB"))))

    /**
     * POP P6b (D209 ruling 3): items, quotes, code and tables stand on the measured ink inside the box as the P4b kinds do, and
     * nothing is cut — an item's words hang beside its mark (an ordered one's marker kept, its words under its first), a quote
     * is set in from its rule, code wraps at the box's width in the mono face with its spaces kept, and a table is one card a
     * row, each cell under its header's name.
     */
    @Test
    fun itemsQuotesCodeAndTablesStandOnTheMeasuredInkAndNothingIsCut_P6b() {
        for (ink in listOf(16, 24, 34)) for (h in listOf(480, 288)) {
            val at = "ink $ink, height $h"
            val tx = Tall(ink); val l = layout(h); val m = MenuSurface(tx); val d = DeckSpec("Tonight", p6b, data = true)
            m.requireFits(d, l); m.openWith(d)
            val box = m.rect(l)!!; val b = m.bodyOf(d, l)!!
            assertTrue(l.content.contains(box), "$at: $box in ${l.content}")
            for (n in 0..b.hidden) {
                tx.drawn.clear()
                val g = Gray8(640, 480); m.paint(g, l)
                for (y in 0 until g.h) for (x in 0 until g.w) if (g[x, y] != 0) assertTrue(x in box.x until box.right && y in box.y until box.bottom, "$at: ink at $x,$y, the box $box")
                val ys = tx.drawn.drop(1).map { it.third }.distinct()
                for ((a, c) in ys.zipWithNext()) assertTrue(c - a >= ink, "$at: a line at $a runs into the one at $c")
                m.scroll(1, l)
            }
            val bt = BodyText(tx); val w = box.w - 16
            fun of(i: Int) = bt.lines(listOf(p6b[i]), w)
            fun words(s: String) = s.filterNot { it.isWhitespace() }
            val item = of(1)
            assertTrue(item.size > 1 && item.first().mark && item.drop(1).none { it.mark } && item.all { it.indent == BodyText.ITEM_MARK }, "$at: ${item.map { it.indent to it.mark }}")
            assertEquals(words(p6b[1].words()), words(item.joinToString("") { it.text }), "$at: the item's words, whole")
            val ord = of(2); val mw = tx.measure("12. ", wm.damage.core.shell.DeckVocabulary.BODY_FACE)
            assertTrue(ord.size > 1 && ord[0].text.startsWith("12. ") && ord[0].indent == 0 && ord.drop(1).all { it.indent == mw } && ord.none { it.mark }, "$at: ${ord.map { it.text to it.indent }}")
            assertTrue(of(3).all { it.indent == BodyText.ITEM_MARK + BodyText.ITEM_STEP && it.mark }, "$at: a nested item steps in")
            val quote = of(4)
            assertTrue(quote.size > 1 && quote.all { it.bar && it.indent == BodyText.QUOTE_INDENT }, "$at: ${quote.map { it.indent to it.bar }}")
            val mono = of(5); val code = (p6b[5] as Block.Mono).text
            assertTrue(mono.size > 3 && mono.all { it.face?.face == wm.damage.core.text.Face.MONO && tx.measure(it.text, it.face!!) <= w }, "$at: ${mono.map { it.text }}")
            assertEquals(code.replace("\n", ""), mono.joinToString("") { it.text }, "$at: the code's characters, every one, its spaces kept")
            assertEquals(listOf("Name=phone.apk", "Size=41 MB", "-", "Name=desktop.jar", "Size=88 MB"),
                of(6).map { if (it.rule) "-" else "${it.text}=${it.value}" }, "$at: a card a row, each cell under its header's name")
        }
    }

    private val charts = listOf(
        Block.Chart("bars", listOf("core", "desktop", "phone", "lint"), listOf("41.50", "6.2", "0", "-3"), "min"),
        Block.Chart("line", (1..24).map { "%02d:00".format(it - 1) }, (1..24).map { (50 + (it * 7) % 13).toString() + ".5" }, "%"),
        Block.Chart("gauge", listOf("Fresh water"), listOf("62"), "%", "0", "100"))

    /**
     * POP P6d (D217 rulings 2, 3): a chart stands on the measured ink inside the box as every kind does — its lines of one pitch, a
     * tall plot as several of them, passed by the notch line by line — and draws the deck's own words and digits whole: every
     * value as the deck wrote it ("41.50" stays "41.50"), its unit after it. Bars run from zero over the scale from the least of
     * zero and the values to the greatest: a bar is its value's share of the room, a value of zero draws none, a negative one
     * runs left of zero.
     */
    @Test
    fun chartsStandOnTheMeasuredInkAndDrawTheDecksOwnDigits_P6d() {
        for (ink in listOf(16, 24, 34)) for (h in listOf(480, 288)) {
            val at = "ink $ink, height $h"
            val tx = Tall(ink); val l = layout(h); val m = MenuSurface(tx); val d = DeckSpec("Tonight", charts, data = true)
            m.requireFits(d, l); m.openWith(d)
            val box = m.rect(l)!!; val b = m.bodyOf(d, l)!!
            assertTrue(l.content.contains(box), "$at: $box in ${l.content}")
            val words = HashSet<String>()
            var plotInk = 0
            for (n in 0..b.hidden) {
                tx.drawn.clear()
                val g = Gray8(640, 480); m.paint(g, l)
                for (y in 0 until g.h) for (x in 0 until g.w) if (g[x, y] != 0) assertTrue(x in box.x until box.right && y in box.y until box.bottom, "$at: ink at $x,$y, the box $box")
                val ys = tx.drawn.drop(1).map { it.third }.distinct()
                for ((a, c) in ys.zipWithNext()) assertTrue(c - a >= ink, "$at: a line at $a runs into the one at $c")
                words += tx.drawn.map { it.first }
                if (n == 0) plotInk = (0 until g.h).sumOf { y -> (0 until g.w).count { x -> g[x, y] != 0 } }
                m.scroll(1, l)
            }
            assertTrue(plotInk > 0, "$at: the first view draws")
            for (c in charts) for (v in c.values) assertTrue(c.shown(v) in words || words.any { it.endsWith(c.shown(v)) } || c.form == "line", "$at: '${c.shown(v)}' is never drawn whole: $words")
            val line = charts[1]
            for (v in listOf("62.5 %", "50.5 %", line.shown(line.values.first()), line.shown(line.values.last()), line.labels.first(), line.labels.last()))
                assertTrue(v in words, "$at: the line chart draws '$v': $words")
            assertTrue(listOf("0", "100", "Fresh water").all { it in words }, "$at: the gauge's scale and name")
            val w = box.w - 16
            val bars = BodyText(tx).lines(listOf(charts[0]), w)
            val beside = bars.size == 4
            assertTrue(beside || ink == 34, "$at: four bars beside their labels where they fit: ${bars.map { it.text }}")
            val fills = bars.filter { it.fills.isNotEmpty() }.map { it.fills.single() }
            assertEquals(4, fills.size, "$at: a bar a value")
            val (core, desktop, phone, lint) = fills
            assertEquals(0, phone.w, "$at: a value of zero draws no bar")
            assertTrue(lint.x + lint.w == core.x && desktop.x == core.x, "$at: bars run from zero, a negative one left of it: ${fills.map { it.x to it.w }}")
            assertEquals(41.5 / 6.2, core.w.toDouble() / desktop.w, 0.25, "$at: a bar is its value's share")
            assertEquals(41.5 / 3.0, core.w.toDouble() / lint.w, 1.5, "$at: a bar is its value's share")
            val plot = BodyText(tx).lines(listOf(line), w).filter { it.art != null }
            assertEquals((0 until BodyText.PLOT_LINES).toList(), plot.map { it.slice }, "$at: the plot is ${BodyText.PLOT_LINES} lines, a slice each")
        }
    }

    private companion object {
        const val GOLDEN = """
menu 480 row 0 d5625924
menu 480 row 1 9f284c82
menu 480 row 2 c8d6a19a
menu 480 row 3 cb652d6c
menu 480 row 4 277d68b1
menu 480 row 5 7bff2d5b
menu 480 row 6 f28da3e5
menu 480 row 7 5d133d7e
confirm 480 stop 0 910c227d
confirm 480 stop 1 e36c2051
confirm 480 stop 2 7be22925
confirm 480 second c96e7d09
notice 480 focused 97d300e3
notice 480 scrolled f20a5601
notice 480 one line 8af92260
notice 480 step 0 c2997bff
notice 480 step 5 5dd7615e
notice 480 engine fdadeeda
notice 480 silent e8808ebf
notice 480 silent one 35b77bb5
notice 480 unfurl baf11312
notice 480 emergency 12e9945e
notice 480 emergency waits c8985d10
notice 480 rows 0 false 9fd5428
notice 480 rows 1 false f87bb040
notice 480 rows 1 true 38559d96
notice 480 rows -1 false 7d52bcb4
notice 480 rows wait ef6c4496
menu 288 row 0 912d7794
menu 288 row 1 a3c3efcd
menu 288 row 2 510e9ecd
menu 288 row 3 e2f2aadd
menu 288 row 4 9d5fe7e3
menu 288 row 5 79eb7771
menu 288 row 6 2e6f2f93
menu 288 row 7 74fe8868
confirm 288 stop 0 5c87c23e
confirm 288 stop 1 9a1f3a4a
confirm 288 stop 2 c605c418
confirm 288 second d12c49fc
notice 288 focused ec12572f
notice 288 scrolled 91384541
notice 288 one line 3df2e29c
notice 288 step 0 a4304261
notice 288 step 5 7840f7b1
notice 288 engine 8054930f
notice 288 silent 8689ef12
notice 288 silent one b4f16628
notice 288 unfurl 908197f2
notice 288 emergency 10771fda
notice 288 emergency waits c3a28806
notice 288 rows 0 false d82c35c
notice 288 rows 1 false 4838e5e4
notice 288 rows 1 true d2e605f
notice 288 rows -1 false aa9d2d73
notice 288 rows wait d3daca8b
"""
    }
}
