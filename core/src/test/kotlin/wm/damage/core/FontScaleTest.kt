package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.gfx.Level
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.Draw
import wm.damage.core.shell.ListModel
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Face
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.SimTransport
import wm.damage.core.wire.EvenHubMsg
import kotlinx.coroutines.delay

/** The font ladder: row rhythm, grid legality, the row labels and the menu box follow the face; a book opens and
 *  the tmux state line stays in its rect at every rung. */
class FontScaleTest {
    /** A rasterizer whose ink FOLLOWS THE SIZE the way the real faces do —
     *  the chrome sizes carry Clear Sans's MEASURED ascent and descent
     *  (2026-09-04, the real AWT rasterizer: 13 → 16 + 4, 17 → 20 + 5,
     *  18 → 21 + 6, 21 → 25 + 7), the rest scale the same way — and draws
     *  every string as a solid block of its full ink, so a row's descenders
     *  are pixels a test can count. */
    private class ScaledFake : TextRasterizer {
        private val measured = mapOf(11 to (13 to 4), 12 to (15 to 4), 13 to (16 to 4), 14 to (17 to 5),
            15 to (18 to 5), 16 to (19 to 5), 17 to (20 to 5), 18 to (21 to 6), 21 to (25 to 7))
        private fun asc(f: FontSpec) = measured[f.sizePx]?.first ?: Math.round(f.sizePx * 7.0 / 6).toInt()
        private fun desc(f: FontSpec) = measured[f.sizePx]?.second ?: Math.round(f.sizePx / 3.0).toInt()
        override fun measure(text: String, font: FontSpec): Int = text.length * (font.sizePx / 2)
        override fun metrics(font: FontSpec) = FontMetrics(asc(font), desc(font), asc(font) + desc(font))
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
            if (text.isBlank()) return
            surface.fillRect(x, y, measure(text, font), asc(font) + desc(font), level)
        }
        override fun covers(text: String, font: FontSpec) = true
    }

    /** A list window drawn the way every list in the shell draws: the row's
     *  text at +5 in the 18 px row face, the lens's name at +8 in its bold
     *  and the second line below its MEASURED ink. */
    private class RowsWindow(base: TextRasterizer) : DamageWindow("rows", "Rows", IconKind.FILES) {
        private val tx = styledText(base)
        private val model = ListModel()
        private val f = FontSpec(Face.SYSTEM, 18)
        private val fB = FontSpec(Face.SYSTEM, 18, bold = true)
        fun ink(spec: FontSpec) = tx.metrics(spec).let { it.ascent + it.descent }
        override fun view(): WindowView = WindowView.ListView(model, { 12 },
            paintRow = { g, i, r, _ -> tx.draw(g, r.x + 40, r.y + 5, "Row $i", f, Level.BODY) },
            paintLens = { g, r, i ->
                tx.draw(g, r.x + 44, r.y + 8, "Row $i", fB, Level.HEAD)
                tx.draw(g, r.x + 44, Draw.lineBelow(tx, fB, r.y + 8, r.y + 34), "detail", f, Level.BODY)
            },
            onCommit = {})
        override fun title() = "rows"
        override fun summary() = Summary("12 rows")
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
    }

    private suspend fun settle(shell: Shell, what: String) {
        waitUntil(20_000, 10, { "the shell did not settle: $what" }) { shell.isQuiescent() }
    }

    private suspend fun await(what: String, cond: () -> Boolean) {
        waitUntil(20_000, 20, { "did not converge: $what" }) { cond() }
    }

    /**
     * §29 #1 — the list rhythm follows the measured ink. The design's 32 px
     * row held Clear Sans 18's 27 px exactly under the rows' 5 px offset; at
     * 115 % the face inks 32 and the row directly above the lens lost its
     * descenders to the lens fill (seen live: the `$` and the comma of
     * "$1,000" cut flat at the lens rule). The row pitch and the lens band
     * now grow from the ink, and a window's second lens line sits below the
     * first line's ink instead of at a constant.
     */
    @Test
    fun theRowAboveTheLensKeepsItsInkUpTheLadder(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("r29-rows")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val text = ScaledFake()
            val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
            val shell = Shell(text, transport, Persistence(tmp.resolve("state.json")), null, scope, wallClock = HELD_CLOCK)
            // the settings through a record in memory (the phone's arrangement): the scale is set there, as a page sets it
            val settingsRecord = wm.damage.core.app.MemoryRecord(wm.damage.core.shell.SettingsCore.ACTIONS)
            shell.settingsSource = wm.damage.core.app.LocalWindowSource(wm.damage.core.shell.SettingsCore(), settingsRecord)
            val win = RowsWindow(text)
            shell.register(win)
            shell.start()
            settle(shell, "boot")
            // 100 % is the design, pixel for pixel
            assertEquals(Layout.ROW_H, shell.layout.rowH)
            assertEquals(Layout.LENS_H, shell.layout.lensH)

            settingsRecord.executor.call {
                for (d in wm.damage.core.shell.SettingsCore.diff(ShellSettings(), ShellSettings(fontScale = 1.3)))
                    settingsRecord.submit(wm.damage.core.shell.SettingsCore.WINDOW, d)
            }
            await("130 % applied") { shell.settings.fontScale == 1.3 }
            shell.postGesture(EvenHubMsg.EV_CLICK)                 // Main row 0 = the window
            await("the window opens") { shell.currentWindowId() == "rows" }
            repeat(2) { shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
            settle(shell, "two notches down")

            val l = shell.layout
            val ink = win.ink(FontSpec(Face.SYSTEM, 18))
            assertTrue(ink > 27, "the fake's 18 px ink grows with the scale (was $ink)")
            assertTrue(l.rowH >= 5 + ink, "the row pitch holds the row face's ink: rowH=${l.rowH} ink=$ink")
            assertTrue(l.lensH >= 2 * ink + 10, "the lens holds two lines: lensH=${l.lensH} ink=$ink")
            assertTrue(l.rowH % 2 == 0 && l.lensH % 2 == 0, "on the damage grid")
            assertTrue(l.rowsAbove >= 1 && l.rowsBelow >= 1, "rows on both sides at 480 (${l.rowsAbove}/${l.rowsBelow})")

            // the row directly above the lens: its text block, painted at +5,
            // must be WHOLE right up to the lens — on the unfixed tree the
            // lens fill cut it at the old 32 px row boundary
            val g = shell.comp.composed
            val x = l.content.x + 40 + 2
            var y = l.lens.y - 1
            var lit = 0
            while (y >= l.content.y && g[x, y] != 0) { lit++; y-- }
            assertTrue(lit >= ink, "the row above the lens shows all its ink ($lit of $ink rows)")

            // the lens's two lines: both whole, inside the band, at most the
            // design's 2 px overlap between them
            val lx = l.content.x + 44 + 2
            val litLens = (l.lens.y + 2 until l.lens.bottom - 2).count { yy -> g[lx, yy] != 0 }
            assertTrue(litLens >= 2 * ink - 2, "two whole lens lines ($litLens rows lit, ink $ink)")
            // and nothing of the lens leaks into the first row below it
            assertEquals(0, g[lx, l.lens.bottom], "no lens ink past the band")
            shell.stop()
        } finally {
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }

    /** §29 #1, the geometry half: a grown rhythm stays grid-legal and inside
     *  the content area at every height mode. */
    @Test
    fun aGrownRhythmIsLegalAtEveryHeight() {
        for (h in ShellSettings.HEIGHTS) for ((rowH, lensH) in listOf(32 to 64, 38 to 74, 40 to 80, 46 to 86)) {
            val l = Layout(rowH = rowH, lensH = lensH).withHeightMode(h, wm.damage.core.geom.VPos.TOP)
            assertEquals(rowH, l.rowH); assertEquals(lensH, l.lensH)
            assertTrue(wm.damage.core.geom.Geometry.checkRect(l.lens, "lens").isEmpty(), "lens at $h: ${l.lens}")
            assertTrue(l.content.contains(l.lens), "lens inside the content at $h")
            val top = l.content.y + Layout.CONTENT_PAD + l.rowsAbove * rowH
            assertTrue(top <= l.lens.y, "rows above end at or before the lens at $h")
            assertTrue(l.lens.bottom + l.rowsBelow * rowH <= l.content.bottom - Layout.CONTENT_PAD,
                "rows below end inside the pad at $h")
        }
    }

    /** §29 #2 — the ladder's labels: 1.15 × 100 is 114.999… and toInt printed
     *  "114%" on the Global and per-app Font size rows. */
    @Test
    fun theFontSizeRowPrintsTheLadderStep() {
        assertEquals(listOf("85%", "100%", "115%", "130%"), ShellSettings.SCALES.map { ShellSettings.scaleLabel(it) })
    }

    /**
     * §29 #7 (the live walk) — the context menu under a bigger chrome face:
     * the box was a fixed 248 px, so at 120 % "Fold and leave" read
     * "Fold and ▸"; and a detail cut at its HEAD by the tail-keeping fit
     * ("nothing queued" → "othing queued") carried no mark at all. The box
     * follows the row face now, and a head cut gets the mark on that edge.
     */
    @Test
    fun theMenuBoxFollowsTheFaceAndMarksAHeadCut() {
        val base = ScaledFake()
        fun paintAt(scale: Double, detail: String): Triple<wm.damage.core.shell.MenuSurface, Gray8, Rect> {
            val text = wm.damage.core.text.StyledText(base) { wm.damage.core.text.StyleTransform(scale = scale).apply(it) }
            val m = wm.damage.core.shell.MenuSurface(text)
            m.openWith(wm.damage.core.shell.MenuSurface.Spec("music",
                listOf(wm.damage.core.shell.MenuSurface.Item("Resume", detail), wm.damage.core.shell.MenuSurface.Item("Next")),
                onCommit = {}))
            val g = Gray8(640, 480)
            val box = m.paint(g, Layout())!!
            return Triple(m, g, box)
        }
        val (_, _, b100) = paintAt(1.0, "ok")
        assertEquals(wm.damage.core.shell.MenuSurface.W, b100.w, "the design's width at 100 %")
        val (_, _, b120) = paintAt(1.2, "ok")
        assertTrue(b120.w > b100.w && b120.w % 4 == 0 && b120.w <= 608 - 16, "the box grows with the face (${b120.w})")
        // a detail wider than half the box is cut at its head: the mark sits
        // just left of what remains; a short detail has nothing there
        val text = wm.damage.core.text.StyledText(base) { it }
        val fDetail = FontSpec(Face.SYSTEM, 13)
        fun markInk(g: Gray8, box: Rect, shown: String): Int {
            val x = box.right - 8 - text.measure(shown, fDetail) - 4
            var ink = 0
            // the row band only: the box's rules span its whole width
            for (y in (box.y + 22) until (box.bottom - 2)) for (xx in (x - 6)..x) if (g[xx, y] != 0) ink++
            return ink
        }
        val long = "a detail far wider than the half box it is capped to"
        val (_, gCut, bCut) = paintAt(1.0, long)
        // what the tail-keeping fit leaves: the widest suffix within half the box
        val max = bCut.w / 2 - 12
        var shown = long
        while (text.measure(shown, fDetail) > max) shown = shown.substring(1)
        assertTrue(shown.length < long.length, "the detail was cut")
        assertTrue(markInk(gCut, bCut, shown) > 0, "a head-cut detail carries the mark on its cut edge")
        val (_, gOk, bOk) = paintAt(1.0, "ok")
        assertEquals(0, markInk(gOk, bOk, "ok"), "an uncut detail carries no mark")
    }

    /**
     * §28 #2 — the Reader's 30 px line box was a constant with a guard that
     * REFUSED any layout whose measured ink exceeded it. Alegreya 17 inks 28
     * rows at 100 % (measured on the real rasterizer, 2026-09-04), 34 at
     * 115 % and 36 at 130 %: two of the four rungs of the size ladder could
     * not open a book at all — "could not open …" on every title, from a
     * LintError thrown off-loop. The box now follows the face.
     */
    @Test
    fun aBookOpensAtTheTopOfTheSizeLadder(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-r28-reader")
        val books = tmp.resolve("books")
        Files.createDirectories(books)
        Files.writeString(books.resolve("r28.txt"), buildString {
            appendLine("CHAPTER I")
            appendLine()
            repeat(120) { appendLine("Paragraph $it. The line box follows the face, and the face follows the ladder.\n") }
        })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = Persistence(tmp.resolve("state.json"))
        store.put("shell.settings", wm.damage.core.shell.ShellSettings(fontScale = 1.3).toJson())
        val text = ScalingText()
        val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
        val shell = Shell(text, transport, store, null, scope, wallClock = HELD_CLOCK)
        val reader = wm.damage.core.windows.reader.ReaderWindow(text, wm.damage.core.content.LocalContent(books), scope)
        shell.register(reader)
        try {
            shell.start()
            suspend fun settle() {
                val t0 = System.currentTimeMillis()
                while (!shell.isQuiescent() && System.currentTimeMillis() - t0 < 20_000) delay(10)
            }
            suspend fun await(what: String, cond: () -> Boolean) {
                waitUntil(20_000, 20, { "did not converge: $what (title=${reader.title()})" }) { cond() }
            }
            settle()
            assertTrue(shell.settings.fontScale == 1.3, "the rig runs at 130 %")
            shell.postGesture(EvenHubMsg.EV_CLICK)          // Main row 0 = Reader
            await("the library") { reader.title() == "library" }
            await("the shelf is scanned") { reader.summary().line == "1 books" }
            shell.postGesture(EvenHubMsg.EV_CLICK)          // open the one book
            await("the book opens at 130 %") { reader.title().contains("p.") }
            // and the box it laid out with holds the face: the view's line
            // height is at least the measured ink, on the 2 px grid
            val v = reader.view() as wm.damage.core.shell.WindowView.DocView
            val ink = text.metrics(wm.damage.core.text.FontSpec(wm.damage.core.text.Face.READER, 22))
                .let { it.ascent + it.descent }
            assertTrue(v.lineHeight >= ink && v.lineHeight % 2 == 0,
                "line box ${v.lineHeight} must hold $ink rows of ink on the 2 px grid")
        } finally {
            shell.stop()
            scope.cancel()
        }
    }

    /**
     * §28 #3 — Tmux's staleness line sat at `rect.bottom - 20` under a face
     * whose ink is exactly 20 rows at 100 %: at 115 % it ran 2 rows past the
     * content rect and at 130 % 5 — ink outside the damaged rect, the class
     * §27 named. It is placed from the measured ink now.
     */
    @Test
    fun theTmuxStateLineStaysInsideItsRectAtEveryScale(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-r28-tmux")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = Persistence(tmp.resolve("state.json"))
        store.put("shell.settings", wm.damage.core.shell.ShellSettings(fontScale = 1.3).toJson())
        val text = ScalingText()
        val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
        val shell = Shell(text, transport, store, null, scope, wallClock = HELD_CLOCK)
        val listeners = java.util.concurrent.CopyOnWriteArrayList<wm.damage.core.windows.tmux.TmuxProvider.Listener>()
        val provider = object : wm.damage.core.windows.tmux.TmuxProvider {
            override fun addListener(l: wm.damage.core.windows.tmux.TmuxProvider.Listener) { listeners.add(l) }
            override fun removeListener(l: wm.damage.core.windows.tmux.TmuxProvider.Listener) { listeners.remove(l) }
            override fun subscribe(l: wm.damage.core.windows.tmux.TmuxProvider.Listener, target: wm.damage.core.windows.tmux.TmuxTarget?) {}
            override fun sendKeys(target: wm.damage.core.windows.tmux.TmuxTarget, keys: List<String>) {}
            override fun sendLiteral(target: wm.damage.core.windows.tmux.TmuxTarget, text: String) {}
            override fun history(target: wm.damage.core.windows.tmux.TmuxTarget, lines: Int): List<String> = emptyList()
            override fun windows(target: wm.damage.core.windows.tmux.TmuxTarget) = emptyList<wm.damage.core.windows.tmux.TmuxWinInfo>()
            override fun newSession(host: String): String = "g2-1"
            override fun killSession(target: wm.damage.core.windows.tmux.TmuxTarget) {}
            override fun renameSession(target: wm.damage.core.windows.tmux.TmuxTarget, newName: String) {}
            override fun selectWindow(target: wm.damage.core.windows.tmux.TmuxTarget, idx: Int) {}
            override fun resizeWindow(target: wm.damage.core.windows.tmux.TmuxTarget, cols: Int, rows: Int) {}
            override fun close() {}
        }
        val win = wm.damage.core.windows.tmux.TmuxWindow(text, provider, scope)
        shell.register(win)
        try {
            shell.start()
            suspend fun settle() {
                val t0 = System.currentTimeMillis()
                while (!shell.isQuiescent() && System.currentTimeMillis() - t0 < 20_000) delay(10)
            }
            suspend fun await(what: String, cond: () -> Boolean) {
                waitUntil(20_000, 20, { "did not converge: $what (title=${win.title()})" }) { cond() }
            }
            settle()
            val session = wm.damage.core.windows.tmux.TmuxSessionInfo("beardos", "claude", 1, false,
                System.currentTimeMillis() / 1000, false, "waiting on you")
            for (l in listeners) l.status(listOf(session), wm.damage.core.windows.tmux.TmuxConfig())
            shell.postGesture(EvenHubMsg.EV_CLICK)          // Main row 0 = Tmux
            await("the sessions list") { win.title() == "sessions" }
            shell.postGesture(EvenHubMsg.EV_CLICK)          // open it → live
            await("the live view") { win.title() == "claude" }
            val target = wm.damage.core.windows.tmux.TmuxTarget("beardos", "claude")
            for (l in listeners) l.frame(target, wm.damage.core.windows.tmux.PaneFrame(
                (1..8).map { "line $it of the pane" }, 80, 24, 0, 8, true, true, System.currentTimeMillis()))   // the alternate screen: LIVE stays the canvas that draws the state line
            for (l in listeners) l.state("slappy unreachable 12s")
            settle()
            // paint the live canvas straight into a scratch surface: every
            // lit pixel must sit INSIDE the rect the window is handed
            val v = win.view() as wm.damage.core.shell.WindowView.CanvasView
            val g = wm.damage.core.gfx.Gray8(640, 480)
            val rect = wm.damage.core.geom.Rect(16, 100, 608, 200)
            v.paint(g, rect)
            var below = 0
            for (y in rect.bottom until 480) for (x in 0 until 640) if (g[x, y] != 0) below++
            assertTrue(below == 0, "the tmux state line inked $below pixels below its content rect at 130 %")
            var inside = 0
            for (y in rect.bottom - 40 until rect.bottom) for (x in rect.x until rect.right) if (g[x, y] != 0) inside++
            assertTrue(inside > 0, "the state line was not drawn at all")
        } finally {
            shell.stop()
            scope.cancel()
        }
    }
}
