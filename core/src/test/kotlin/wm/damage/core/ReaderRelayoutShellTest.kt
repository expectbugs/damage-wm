package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.ImageDecoder
import wm.damage.core.text.FontSpec
import wm.damage.core.wire.CfwModes

/**
 * The real Reader ([ReaderFront]) laid out again in another style while its page is away, with the line count and the line box as they
 * were: the lines staged on the glasses are the old style's, and none of them is offered from the style's change on (`FIRMWARE.md`
 * §8.9 "A return"). Context for the reader: Adam's own glasses on his own firmware fork; the glasses here are the firmware model.
 */
class ReaderRelayoutShellTest {
    private val lists = WindowListShellTest()

    /** [CodeFace] with a bold of the same advances, a second stem a letter: a relayout to it wraps every line as it was. */
    private class EvenBold : CodeFace() {
        override fun measure(text: String, font: FontSpec) = super.measure(text, font.copy(bold = false))
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
            super.draw(surface, x, y, text, font.copy(bold = false), level)
            if (font.bold) for ((i, ch) in text.withIndex()) if (ch != ' ')
                surface.fillRect(x + measure(text.substring(0, i + 1), font) - 2, y + 1, 1, metrics(font).let { it.ascent + it.descent } - 2, level)
        }
    }

    /** A picture file whose pixels never come: its lines keep the figure's place, and are none the glasses may stage. */
    private class NoPixels : ImageDecoder {
        override fun size(bytes: ByteArray) = ImageDecoder.Size(320, 120)
        override fun decode(bytes: ByteArray): ImageDecoder.Decoded = throw java.io.IOException("a made-up file with no pixels")
    }

    /** The book at [atFigure] its picture (its frame in view) or at a page of text, left by [leave], its style set to bold, and returned to, with [late] before the new layout has landed:
     *  no compose compares a return at the figure, so what is on offer after it is a staging of the new layout. Prints what the return writes into the glasses' cache. */
    private suspend fun relaidWhileAway(atFigure: Boolean, what: String, late: Boolean = false, leave: suspend (WindowListShellTest.Rig) -> Unit) {
        val list = Rows()
        val t = ReaderFront(100, pictureAfter = 50, decoder = { NoPixels() }, picture = { _, _ -> byteArrayOf(1) }, face = EvenBold(), others = listOf(list))
        val r = t.r
        list.rows = WindowRowsTest.Rows(12, r.ct, true, WindowRowsTest.WORDS[0])
        try {
            t.open(0)
            val figure = r.onLoop { t.doc().let { d -> (0 until d.lineCount()).first { !d.textLine(it) } } }
            val last = figure - t.staging().docShape!!.visible                // the last page with no line of the figure
            t.open(last - 5)
            val old = t.staging(); val shape = r.onLoop { t.doc().let { it.lineCount() to it.lineHeight } }
            if (atFigure) for (to in listOf(last, last + 5)) { r.fire(CfwModes.EV_UPROLL); r.until("at $to") { r.onLoop { t.doc().model.topLine } == to }; delay(1_500); r.done("at $to") }
            assertEquals(!atFigure, r.onLoop { r.shell.windowBoundForTest().first != null }, "the figure in view is the phone's")
            leave(r)
            RowPaceShellTest.slowAcks(r, 400)
            val at = r.right.size
            t.holdWraps(late)
            r.shell.updateSettings { it.withAppStyle("reader") { s -> s.copy(style = "bold") } }
            delay(6_000); r.settle("bold asked")
            val away = written(r, at)
            assertEquals(shape, r.onLoop { t.doc().let { it.lineCount() to it.lineHeight } }, "the case: as many lines in the same box")
            r.onLoop { r.shell.services.openWindow("reader", null) }
            r.until("Reader in front") { r.onLoop { r.shell.currentWindowId() == "reader" && r.shell.transitionPhaseForTest() == null } }
            if (atFigure) r.fire(CfwModes.EV_DOWNROLL)                        // at once: the staging is painted again only in idle
            r.until("on offer") { r.onLoop { (r.shell.windowBoundForTest().first != null).also { on ->
                if (on && atFigure) assertTrue(r.shell.windowListBinding.staging !== old, "$what: on offer with the lines of the old style") } } }
            r.windowBound("in the new style"); r.settle("in the new style")
            lists.notch(r, CfwModes.EV_DOWNROLL, "$what: a notch over the new lines")
            if (late) {
                val before = t.staging()
                t.holdWraps(false)
                r.until("the new layout on offer") { r.onLoop { r.shell.windowBoundForTest().first != null && r.shell.windowListBinding.staging !== before } }
                r.windowBound("the new layout"); r.settle("the new layout")
                lists.notch(r, CfwModes.EV_DOWNROLL, "$what: a notch over the new layout")
            }
            delay(10_000); r.settle("quiet")
            println("$what (simulator, measured): ${written(r, at)} B of cache writes from the style's change to idle after the return ($away B of them before it); " +
                "the staging ${assertNotNull(r.onLoop { r.shell.windowListBinding.staging }).bytes} B, the one before ${old.bytes} B")
        } finally { t.close() }
    }
    private class Rows : wm.damage.core.shell.DamageWindow("ta", "Win ta", wm.damage.core.gfx.IconKind.FILES) {
        lateinit var rows: WindowRowsTest.Rows
        override fun view() = rows.view
        override fun summary() = Summary("texty")
        override fun saveState() = kotlinx.serialization.json.JsonObject(emptyMap())
        override fun restoreState(state: kotlinx.serialization.json.JsonObject) {}
    }
    /** The bytes of RIGHT's cache writes from image [at] on. */
    private fun written(r: WindowListShellTest.Rig, at: Int) = r.right.drop(at).filter { r.cacheWrite(it) }.sumOf { img -> ShipVectors.cacheWrites(img).sumOf { (_, d) -> d.size } }

    private suspend fun toTheList(r: WindowListShellTest.Rig) {
        r.onLoop { r.shell.services.openWindow("ta", null) }
        r.until("ta in front") { r.onLoop { r.shell.currentWindowId() == "ta" && r.shell.transitionPhaseForTest() == null } }
        r.windowBound("ta"); delay(6_000)
        r.settle("ta")
    }

    @Test
    fun aBookRelaidWhileParkedAtAFigureIsNeverOfferedInTheOldStyle(): Unit = virtualTest { relaidWhileAway(true, "parked at a figure", leave = ::toTheList) }
    @Test
    fun aBookReturnedToAtAFigureBeforeItsNewLayoutLandsIsNotOfferedInTheOldStyle(): Unit = virtualTest { relaidWhileAway(true, "the layout still to come", late = true, ::toTheList) }
    @Test
    fun aBookRelaidWhileParkedOnTextIsOfferedInTheNewStyle(): Unit = virtualTest { relaidWhileAway(false, "parked on a page of text", leave = ::toTheList) }
}
