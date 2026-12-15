package wm.damage.core

import java.nio.file.Files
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
import wm.damage.core.shell.ActivationSource
import wm.damage.core.shell.WindowView
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.windows.files.FEntry
import wm.damage.core.windows.files.FLocation
import wm.damage.core.windows.files.FStat
import wm.damage.core.windows.files.FTrashEntry
import wm.damage.core.windows.files.FilesProvider
import wm.damage.core.windows.files.FilesWindow
import wm.damage.core.windows.files.PdfInfo
import wm.damage.core.windows.files.TextChunk

/** A window says its state: why a list is empty, that a host is quiet, when a staged row applies. */
class StateWordingTest {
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

    // ================================================================ §30 #4
    /**
     * A list of exactly ONE row is drawn ONLY by the lens — the slots above
     * and below resolve to no index — so Files' "no locations" and "trash is
     * empty" placeholder rows were unreachable and the content band went
     * BLANK behind a failed or unanswered listing. Every other window with a
     * one-row state says it in the lens; Files did not.
     */
    @Test
    fun filesSaysWhyAnEmptyListIsEmpty() {
        val bg = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val tmp = Files.createTempDirectory("damage-r30-files")
            val w = FilesWindow(CapText(), EmptyFiles, bg, null, tmp.toString())
            w.onRegistered(ProbeServices)
            w.onActivate(ProbeServices, ActivationSource.MAIN)
            val l = Layout()
            val lens = Rect(l.lens.x, l.lens.y, l.lens.w - Layout.RAIL_W, l.lens.h)

            val locs = w.view() as WindowView.ListView
            assertEquals(1, locs.rowCount(), "an empty locations list still has its placeholder row")
            val g = Gray8(640, 480)
            locs.paintLens(g, lens, 0)
            assertTrue(lit(g, lens) > 0, "an empty locations list must SAY so in the lens")

            // …and the trash, entered from its own location row
            val t = FilesWindow(CapText(), TrashOnlyFiles, bg, null, tmp.toString())
            t.onRegistered(ProbeServices)
            t.onActivate(ProbeServices, ActivationSource.MAIN)
            (t.view() as WindowView.ListView).onCommit(0)      // the single Trash location
            val tv = t.view() as WindowView.ListView
            assertEquals(1, tv.rowCount(), "an empty trash still has its placeholder row")
            val g2 = Gray8(640, 480)
            tv.paintLens(g2, lens, 0)
            assertTrue(lit(g2, lens) > 0, "an empty trash must SAY so in the lens")
        } finally {
            bg.cancel()
        }
    }

    private fun lit(g: Gray8, r: Rect): Int {
        var n = 0
        for (y in r.y until r.bottom) for (x in r.x until r.right) if (g[x, y] != 0) n++
        return n
    }

    // ================================================================ §30 #9
    /**
     * The tmux staleness surface (§10.5) reaches EVERY level.
     *
     * The live pane painted `provState` itself, but the sessions list — and
     * Main's row — said nothing at all while one host had stopped answering,
     * as long as another host was alive. Found on the live walk: `ghost` had
     * been failing its status poll for half an hour and the window read clean.
     */
    @Test fun tmuxSaysAHostIsQuietOnEveryLevel() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prov = ListenerTmux()
            val w = wm.damage.core.windows.tmux.TmuxWindow(FakeText(), prov, scope)
            w.onRegistered(ProbeServices)
            prov.push(listOf(wm.damage.core.windows.tmux.TmuxSessionInfo(
                "beardos", "claude", 1, false, 0L, false, "idle")))
            assertEquals("sessions", w.title(), "a healthy provider must say nothing extra")
            prov.state("ghost: not answering")
            assertTrue(w.title().contains("ghost"),
                "the sessions level said '${w.title()}' while a host had stopped answering")
            assertTrue(w.summary().detail.contains("ghost"),
                "Main's row said '${w.summary().detail}' while a host had stopped answering")
            prov.state("")
            assertEquals("sessions", w.title(), "the surface must clear when the host answers again")
        } finally {
            scope.cancel()
        }
    }

    // ================================================================ §30 #10
    /**
     * A STAGED settings row must not claim it applies live.
     *
     * On the live walk, scrolling Size three notches left the panel at 480
     * under a hint reading "scroll adjusts live" — the shell describing a
     * program that is not running. Size and every host row stage their value
     * and apply it on the tap; the hint now says so.
     */
    @Test fun aStagedSettingsRowSaysItAppliesOnTheTap() {
        val text = RecText()
        var st = wm.damage.core.shell.ShellSettings()
        val w = wm.damage.core.shell.SettingsWindow(text, { st }, { st = it })
        (w.view() as WindowView.ListView).onCommit(0)             // open Global
        val rows = w.view() as WindowView.ListView
        // find the row by NAME, never by index (the §24 harness rule)
        var sizeAt = -1
        for (i in 0 until rows.rowCount()) {
            text.drawn.clear()
            rows.paintRow(Gray8(640, 40), i, Rect(0, 0, 640, 40), false)
            if (text.drawn.any { it == "Size" }) { sizeAt = i; break }
        }
        assertTrue(sizeAt >= 0, "no Size row in Global")
        text.drawn.clear()
        rows.paintLens(Gray8(640, 64), Rect(0, 0, 640, 64), sizeAt)
        assertTrue(text.drawn.any { it == "tap to adjust" },
            "a row at rest says how to start: ${text.drawn}")
        rows.onCommit(sizeAt)                                      // enter the adjust level
        text.drawn.clear()
        rows.paintLens(Gray8(640, 64), Rect(0, 0, 640, 64), sizeAt)
        assertTrue(text.drawn.none { it.contains("adjusts live") },
            "the staged Size row said ${text.drawn} — nothing about it is live")
        assertTrue(text.drawn.any { it.contains("tap applies") },
            "the staged Size row must say the tap is what applies it: ${text.drawn}")
        // a row that DOES apply per notch keeps the live wording
        var depthAt = -1
        for (i in 0 until rows.rowCount()) {
            text.drawn.clear()
            rows.paintRow(Gray8(640, 40), i, Rect(0, 0, 640, 40), false)
            if (text.drawn.any { it == "Depth" }) { depthAt = i; break }
        }
        assertTrue(depthAt >= 0, "no Depth row in Global")
        rows.onCommit(depthAt)
        text.drawn.clear()
        rows.paintLens(Gray8(640, 64), Rect(0, 0, 640, 64), depthAt)
        assertTrue(text.drawn.any { it.contains("adjusts live") },
            "Depth previews per notch and must still say so: ${text.drawn}")
    }

    // ================================================================ §30 #18
    /**
     * 🔴 An EMPTY shelf still has one row — the Files defect, one window over.
     *
     * `ContentKit.paintList` returns immediately on a row count of zero, so the
     * Reader's library level drew a cleared band and NOTHING else: no message,
     * no lens, for every state before the first scan lands, for a library with
     * no books, and for a scan that failed. Main's row said why the whole time;
     * the window did not.
     */
    @Test fun theReaderSaysWhyAnEmptyShelfIsEmpty() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val w = wm.damage.core.windows.reader.ReaderWindow(FakeText(), EmptyContent, scope)
            w.onRegistered(ProbeServices)
            val v = w.view() as WindowView.ListView
            assertTrue(v.rowCount() >= 1, "an empty shelf still has the row that says so")
            val g = Gray8(640, 64)
            v.paintLens(g, Rect(0, 0, 640, 64), 0)
            val lit = (0 until 64).sumOf { y -> (0 until 640).count { x -> g[x, y] != 0 } }
            assertTrue(lit > 0, "the library level drew nothing at all for an empty shelf")
            // and the row is not a silent no-op
            ProbeOps.clear()
            v.onCommit(0)
            assertTrue(ProbeOps.seen.isNotEmpty(), "a tap on the placeholder did nothing at all")
        } finally {
            scope.cancel()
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

    private object EmptyFiles : FilesProvider {
        override fun locations(): List<FLocation> = emptyList()
        override fun list(dir: String, showHidden: Boolean): List<FEntry> = emptyList()
        override fun stat(path: String) = FStat(0, 0, "", "", false)
        override fun du(path: String) = 0L
        override fun readText(path: String, offset: Long, maxBytes: Int) = TextChunk("", false, 0)
        override fun readBytes(path: String, maxBytes: Int) = ByteArray(0)
        override fun thumb(path: String, sizePx: Int): Gray8? = null
        override fun pdfInfo(path: String) = PdfInfo(0, 0)
        override fun pdfText(path: String) = ""
        override fun pdfPage(path: String, page: Int, widthPx: Int) = ByteArray(0)
        override fun trash(path: String) = ""
        override fun trashList(): List<FTrashEntry> = emptyList()
        override fun restore(id: String) = ""
        override fun purge(id: String) {}
        override fun rename(path: String, newName: String) = path
        override fun mkdir(dir: String, name: String) = dir
        override fun copy(src: String, destDir: String) = destDir
        override fun move(src: String, destDir: String) = destDir
        override fun openOnPc(path: String) {}
    }

    private object TrashOnlyFiles : FilesProvider by EmptyFiles {
        override fun locations(): List<FLocation> = listOf(FLocation("Trash", "/trash", "trash"))
    }

    /** [FakeText] that also records every string it was asked to draw. */
    private class RecText : TextRasterizer {
        val drawn = ArrayList<String>()
        override fun measure(text: String, font: FontSpec): Int = text.length * 8
        override fun metrics(font: FontSpec) = FontMetrics(12, 4, 16)
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
            drawn.add(text)
        }
        override fun covers(text: String, font: FontSpec) = true
    }

    /** A tmux provider that pushes what the test tells it to. */
    private class ListenerTmux : wm.damage.core.windows.tmux.TmuxProvider {
        private val ls = java.util.concurrent.CopyOnWriteArrayList<wm.damage.core.windows.tmux.TmuxProvider.Listener>()
        fun push(s: List<wm.damage.core.windows.tmux.TmuxSessionInfo>) {
            for (l in ls) l.status(s, wm.damage.core.windows.tmux.TmuxConfig())
        }
        fun state(v: String) { for (l in ls) l.state(v) }
        override fun addListener(l: wm.damage.core.windows.tmux.TmuxProvider.Listener) { ls.add(l) }
        override fun removeListener(l: wm.damage.core.windows.tmux.TmuxProvider.Listener) { ls.remove(l) }
        override fun subscribe(l: wm.damage.core.windows.tmux.TmuxProvider.Listener,
            target: wm.damage.core.windows.tmux.TmuxTarget?) {}
        override fun sendKeys(target: wm.damage.core.windows.tmux.TmuxTarget, keys: List<String>) {}
        override fun sendLiteral(target: wm.damage.core.windows.tmux.TmuxTarget, text: String) {}
        override fun history(target: wm.damage.core.windows.tmux.TmuxTarget, lines: Int): List<String> = emptyList()
        override fun windows(target: wm.damage.core.windows.tmux.TmuxTarget) =
            emptyList<wm.damage.core.windows.tmux.TmuxWinInfo>()
        override fun newSession(host: String): String = "g2-1"
        override fun killSession(target: wm.damage.core.windows.tmux.TmuxTarget) {}
        override fun renameSession(target: wm.damage.core.windows.tmux.TmuxTarget, newName: String) {}
        override fun selectWindow(target: wm.damage.core.windows.tmux.TmuxTarget, idx: Int) {}
        override fun resizeWindow(target: wm.damage.core.windows.tmux.TmuxTarget, cols: Int, rows: Int) {}
        override fun close() {}
    }

    /** A content provider with no books at all. */
    private object EmptyContent : wm.damage.core.content.ContentProvider {
        override fun library(): List<wm.damage.core.content.BookMeta> = emptyList()
        override fun openBook(id: String): java.nio.file.Path = throw IllegalStateException("no books")
    }

    /** Records the operations a window reports, so a pin can tell "it did
     *  something" from "it silently did nothing". */
    private object ProbeOps {
        val seen = ArrayList<String>()
        fun clear() = seen.clear()
    }
}
