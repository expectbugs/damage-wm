package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.SimTransport
import wm.damage.core.wire.EvenHubMsg

class ScaleLadderTest {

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
        val shell = Shell(text, transport, store, null, scope, HELD_CLOCK)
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
        val shell = Shell(text, transport, store, null, scope, HELD_CLOCK)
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
                (1..8).map { "line $it of the pane" }, 80, 24, 0, 8, true, false, System.currentTimeMillis()))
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
