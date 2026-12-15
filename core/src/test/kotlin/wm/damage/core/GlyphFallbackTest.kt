package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.add
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.SimTransport
import wm.damage.core.windows.music.*
import wm.damage.core.windows.reader.Epub

/** Characters no locked face can draw: transcoded, folded or substituted, never drawn raw. */
class GlyphFallbackTest {
    // ------------------------------------------------------------------ F3
    /** `&#146;` and friends are Windows-1252, not C1 controls: the real shelf
     *  held 14,315 of them, every one a tofu box no font can draw. */
    @Test
    fun cp1252NumericReferencesBecomeRealCharacters() {
        val html = "<p>&#147;It&#146;s here&#148; &#151; she said&#133;</p>"
        val t = Epub.htmlToText(html)
        assertTrue('’' in t, "&#146; must become U+2019, was ${t.map { "%04X".format(it.code) }}")
        assertTrue('“' in t && '”' in t, "&#147;/&#148; must become curly double quotes")
        assertTrue('—' in t, "&#151; must become an em dash")
        assertTrue('…' in t, "&#133; must become an ellipsis")
        for (c in t) assertFalse(c.code in 0x80..0x9F, "a C1 control survived: U+%04X".format(c.code))
    }

    /** The characters NONE of the locked faces carry are folded, not drawn.
     *  The C1 range is the big one: the real shelf holds 14,315 of them —
     *  cp1252 punctuation transcoded as latin-1 long before we saw it, sitting
     *  as literal `C2 97` bytes in the middle of sentences. */
    @Test
    fun theExtractorFoldsWhatNoLockedFaceCanDraw() {
        val tmp = Files.createTempDirectory("damage-fold")
        try {
            val f = tmp.resolve("b.txt")
            // exactly the shelf's shape: a real U+2019 beside a mojibake U+0097
            Files.writeString(f, "mother\u2019s barrel\u0097rubies\u0097and re\u2011enter the\u2060 room\n")
            val b = Epub.load(f)
            assertFalse(b.text.any { it.code in 0x80..0x9F },
                "C1 controls must fold through Windows-1252: '${b.text}'")
            assertTrue("barrel\u2014rubies\u2014and" in b.text, "U+0097 is an em dash: '${b.text}'")
            assertTrue('\u2019' in b.text, "correctly-encoded characters are untouched")
            assertFalse('\u2011' in b.text, "U+2011 must fold to '-' (no locked face has it)")
            assertTrue("re-enter" in b.text, "the fold keeps the word readable: '${b.text}'")
            assertFalse('\u2060' in b.text, "zero-width formatters are dropped, not drawn as '?'")
        } finally { tmp.toFile().deleteRecursively() }
    }

    // ------------------------------------------------------------------ F4
    /** A rasterizer that refuses one character, like a real face refusing a
     *  glyph it has no cmap entry for. */
    private class PickyText(private val refuse: Char) : TextRasterizer {
        override fun measure(text: String, font: FontSpec) = text.length * 8
        override fun metrics(font: FontSpec) = FontMetrics(12, 4, 16)
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
            drawn.add(text)
            for ((i, ch) in text.withIndex()) if (ch != ' ') surface.fillRect(x + i * 8, y + 2, 6, 10, level)
        }
        override fun covers(text: String, font: FontSpec) = refuse !in text
        val drawn = ArrayList<String>()
    }

    /** The Reader was the one window still drawing dynamic text raw: an
     *  uncoverable glyph was silent tofu on the glass with no log. */
    @Test
    fun theReaderSubstitutesGlyphsTheFaceCannotDraw() = runBlocking {
        val tmp = Files.createTempDirectory("damage-reader-dyn")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val books = tmp.resolve("books")
            Files.createDirectories(books)
            Files.writeString(books.resolve("boוk.txt"), "a line with ו in it\n\nand another line\n")
            val text = PickyText('ו')
            val w = wm.damage.core.windows.reader.ReaderWindow(
                text, wm.damage.core.content.LocalContent(books), scope, null)
            val store = Persistence(tmp.resolve("s.json"))
            val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
            val shell = Shell(text, transport, store, null, scope, wallClock = HELD_CLOCK)
            shell.register(w)
            shell.start()
            shell.postGesture(wm.damage.core.wire.EvenHubMsg.EV_CLICK)     // enter Reader
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 6_000 &&
                !w.summary().line.contains("book")) delay(20)
            shell.postGesture(wm.damage.core.wire.EvenHubMsg.EV_CLICK)     // open it
            while (System.currentTimeMillis() - t0 < 10_000 && !w.title().contains("p.")) delay(20)
            while (!shell.isQuiescent() && System.currentTimeMillis() - t0 < 15_000) delay(10)
            assertTrue(text.drawn.isNotEmpty(), "nothing was drawn")
            val raw = text.drawn.filter { 'ו' in it }
            assertTrue(raw.isEmpty(), "the Reader handed the rasterizer glyphs it cannot draw: $raw")
            shell.stop()
        } finally { scope.cancel(); tmp.toFile().deleteRecursively() }
    }

    // ------------------------------------------------------------------ F9
    /** The FLOW renderer drew terminal output raw: the live panes on this
     *  machine carry glyphs JetBrains Mono has no entry for (Claude Code's own
     *  TUI marks), and they were silent tofu. Files' viewer already sanitized
     *  at wrap time; the flow did not. */
    @Test
    fun theFlowRendererSubstitutesGlyphsTheMonoFaceCannotDraw() {
        val text = PickyText('\u23BF')
        val fr = wm.damage.core.windows.tmux.FlowRender(text)
        val g = Gray8(640, 480)
        fr.renderTail(g, Rect(16, 34, 608, 300),
            wm.damage.core.windows.tmux.PaneFrame(
                lines = listOf("  \u23BF  Read(overview.md)", "plain output"),
                cols = 80, rows = 24, cursorX = 0, cursorY = 0,
                cursorVisible = false, alternate = false, capturedAtMs = 0L))
        val raw = text.drawn.filter { '\u23BF' in it }
        assertTrue(raw.isEmpty(), "the flow handed the rasterizer glyphs it cannot draw: $raw")
        assertTrue(text.drawn.any { '?' in it }, "the missing glyph must show as a visible '?': ${text.drawn}")
    }
}
