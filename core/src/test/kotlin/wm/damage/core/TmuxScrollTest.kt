package wm.damage.core

import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import wm.damage.core.comp.CachedText
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.ActivationSource
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellServices
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Face
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.StyleTransform
import wm.damage.core.text.StyledText
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.Transport
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.windows.tmux.FlowRender
import wm.damage.core.windows.tmux.PaneFrame
import wm.damage.core.windows.tmux.TmuxConfig
import wm.damage.core.windows.tmux.TmuxProvider
import wm.damage.core.windows.tmux.TmuxSessionInfo
import wm.damage.core.windows.tmux.TmuxTarget
import wm.damage.core.windows.tmux.TmuxWinInfo
import wm.damage.core.windows.tmux.TmuxWindow

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * Stage SCR S1a — Tmux's scrolling with the phone alone (`private/build087/SCR-S1a-brief.md`): what a notch in the
 * scrollback sends, and what the window does while the PC's capture is on its way. A scripted provider; no tmux.
 */

/** A provider whose scrollback answer the test writes, holds and refuses. */
internal class ScrollTmux : TmuxProvider {
    val listeners = CopyOnWriteArrayList<TmuxProvider.Listener>()
    @Volatile var answer: List<String> = emptyList()
    /** While set, `history` waits for it (30 s at most: a test that ended early leaves no thread behind). */
    @Volatile var gate: CountDownLatch? = null
    @Volatile var fails = false
    val asks = AtomicInteger(0)
    override fun addListener(l: TmuxProvider.Listener) { listeners.add(l) }
    override fun removeListener(l: TmuxProvider.Listener) { listeners.remove(l) }
    override fun subscribe(l: TmuxProvider.Listener, target: TmuxTarget?) {}
    override fun sendKeys(target: TmuxTarget, keys: List<String>) {}
    override fun sendLiteral(target: TmuxTarget, text: String) {}
    override fun history(target: TmuxTarget, lines: Int): List<String> {
        asks.incrementAndGet()
        val a = answer
        gate?.let { check(it.await(30, TimeUnit.SECONDS)) { "test: the gate was never opened" } }
        if (fails) throw IllegalStateException("PC out of reach")
        return a
    }
    override fun windows(target: TmuxTarget): List<TmuxWinInfo> = emptyList()
    override fun newSession(host: String): String = "g2-1"
    override fun killSession(target: TmuxTarget) {}
    override fun renameSession(target: TmuxTarget, newName: String) {}
    override fun selectWindow(target: TmuxTarget, idx: Int) {}
    override fun resizeWindow(target: TmuxTarget, cols: Int, rows: Int) {}
    override fun setCapturePacing(ms: Long) {}
    override fun close() {}
    fun status() { for (l in listeners) l.status(listOf(TmuxSessionInfo("local", "claude", 1, false, 1, false, "tail")), TmuxConfig()) }
    fun frame(f: PaneFrame) { for (l in listeners) l.frame(TARGET, f) }
    companion object {
        val TARGET = TmuxTarget("local", "claude")
        /** Line [i] of a made-up session: every line its own pixels, none blank, none a rule. */
        fun line(i: Int) = "out $i " + "compositor batches damage and keeps the pipe small".drop(i % 9) + " ${(i * 7919) % 1000}"
        /** The pane whose newest line is [last]: [rows] rows with [context] lines above them. */
        fun pane(last: Int, context: Int, rows: Int = 22) =
            PaneFrame((last - rows - context + 1..last).map { line(it) }, 80, rows, 0, rows - 1, true, false, 0)
    }
}

/** A mono face whose ink height is EVEN at every size — the parity his phone's face has at his size (his notches move
 *  90 px, five lines of 18) and the desktop's JetBrains Mono has at 100 % (22). */
private class EvenInk : TextRasterizer {
    val boxes = CopyOnWriteArrayList<IntRange>()
    private fun ink(f: FontSpec) = f.sizePx * 13 / 10 / 2 * 2
    override fun measure(text: String, font: FontSpec): Int = text.length * maxOf(4, font.sizePx * 6 / 10)
    override fun metrics(font: FontSpec) = FontMetrics(ink(font) - 4, 4, ink(font))
    override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
        boxes.add(y until y + ink(font))                 // what the cached-text recorder keeps of a draw (ascent + descent)
        surface.fillRect(x, y, measure(text, font) - 1, ink(font), level)
    }
    override fun covers(text: String, font: FontSpec) = true
}

class TmuxScrollTest {

    private class SpyTransport(private val inner: Transport) : Transport by inner {
        private val flushes = ArrayList<FlushRequest>()
        override suspend fun submit(flush: FlushRequest): Long {
            synchronized(flushes) { flushes.add(flush) }
            return inner.submit(flush)
        }
        fun all() = synchronized(flushes) { flushes.toList() }
    }

    /** A contract-2 session with cached text, Tmux open on one session. */
    private class Rig(scope: CoroutineScope) {
        val tmp = Files.createTempDirectory("damage-tmux-scroll")
        val sim = GlassFirmwareSim().also { it.damageContract = 2 }
        val spy = SpyTransport(SimTransport(sim, scope, SimTransport.Timing(instant = true)))
        val journal = tmp.resolve("journal.jsonl")
        val text = CachedText(GlyphyText())              // ink 12 + 4 = 16 and line height 16: even
        val shell = Shell(text, spy, Persistence(tmp.resolve("state.json")), journal, scope, HELD_CLOCK)
        val tmux = ScrollTmux()
        val win = TmuxWindow(text, tmux, scope)

        init { shell.register(win) }

        suspend fun settle(what: String, cond: () -> Boolean = { true }) =
            waitUntil(20_000, 5, { "$what: ${shell.quiescenceReport()} title='${win.title()}'" }) { shell.isQuiescent() && cond() }

        /** Settled, and no cache write owed: what follows is the gesture's own. */
        suspend fun rest(what: String) {
            repeat(200) {
                settle(what)
                val n = spy.all().size
                kotlinx.coroutines.delay(30)
                settle(what)
                if (spy.all().size == n && !shell.cacheWorkInFlight && shell.cacheCountUnjudged == 0L &&
                    shell.atlasExtensionsLive == shell.atlasExtensionsQueued) return
            }
            throw AssertionError("$what: never at rest — ${shell.quiescenceReport()}")
        }

        suspend fun up(f: PaneFrame) {
            shell.start(); settle("boot")
            shell.updateSettings { it.copy(cachedText = "on") }
            shell.services.runOnShell { shell.services.openWindow("tmux", null) }
            settle("tmux focused") { shell.currentWindowId() == "tmux" }
            tmux.status()
            settle("the session list") { win.title() == "sessions" }
            shell.postGesture(EvenHubMsg.EV_CLICK)
            settle("live") { win.title() == "claude" }
            tmux.frame(f)
            waitUntil(20_000, 5, { "the mono face goes live: ${shell.cachedFontsLive}" }) {
                shell.cachedTextActive && shell.cachedFontsLive.any { it.face == Face.MONO && it.sizePx == FlowRender.BASE_SIZE }
            }
            rest("up")
        }

        fun notch(delta: Int) = shell.postGesture(if (delta < 0) EvenHubMsg.EV_SCROLL_TOP else EvenHubMsg.EV_SCROLL_BOTTOM)

        private fun submits() = Files.readAllLines(journal).filter { "\"ev\":\"submit\"" in it }
        /** What one gesture sent (no cache writes), and the journal's reasons why a rect went as pixels. */
        suspend fun sent(what: String, act: suspend () -> Unit): Pair<List<FlushRequest>, List<String>> {
            rest("before $what")
            val n = spy.all().size
            val j = submits().size
            act()
            rest(what)
            val misses = submits().drop(j).mapNotNull { Regex("\"cacheMiss\":\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            return spy.all().drop(n).filter { f -> f.ops.none { it is DisplayOp.CacheWrite2 || it is DisplayOp.CacheWrite } } to misses
        }

        fun assertGlassMatchesBelief(what: String) {
            for (left in booleanArrayOf(true, false)) {
                val e = shell.comp.expectedLens(left)
                val ctx = if (left) sim.left else sim.right
                var diffs = 0
                for (y in 0 until 480) for (x in 0 until 640) {
                    val b = ctx.panel[y * ctx.stride + (x shr 1)].toInt() and 0xFF
                    if (minOf(15, (e[x, y] + 8) / 17) != (if (x and 1 == 0) b shr 4 else b and 0x0F)) diffs++
                }
                assertEquals(0, diffs, "$what: ${if (left) "L" else "R"} belief != glass")
            }
        }
    }

    private fun shape(f: FlushRequest) = f.ops.joinToString(" ") {
        when (it) {
            is DisplayOp.Copy -> "C${it.src}->${it.dst}"
            is DisplayOp.CopyPair -> "CP${it.srcL}->${it.dstL}"
            is DisplayOp.DrawText2 -> "T(${it.y},${it.text.size})"
            is DisplayOp.Delta -> "D${it.box}(${it.payload.size})"
            else -> it.javaClass.simpleName
        }
    }

    private fun withRig(body: suspend (Rig) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try { body(rig) } finally { rig.shell.stop(); scope.cancel(); rig.tmp.toFile().deleteRecursively() }
    }

    // ================================================================ F1 — the text at its line's top
    /** (a) A notch in the scrollback is a copy and text draws. Unfixed: the text stood one row down in a box exactly as
     *  tall as the face's even ink, so each recorded draw reached one row into the next line; the compositor joined line
     *  after line to the strip until it gave up (`growing`) and sent the strip as pixels. */
    @Test
    fun aNotchInTheScrollbackIsACopyAndTextDraws() = withRig { r ->
        r.tmux.answer = (1..300).map { ScrollTmux.line(it) }
        r.up(ScrollTmux.pane(300, context = 0))
        r.notch(-1)
        r.settle("in the scrollback") { "history" in r.win.title() }
        r.rest("the scrollback is up")
        repeat(3) { r.notch(-1); r.rest("warm $it") }
        for (d in listOf(-1, -1, 1)) {
            val (flushes, misses) = r.sent("notch $d") { r.notch(d) }
            val said = "notch $d: ${flushes.map { shape(it) }} misses=$misses"
            assertTrue(misses.none { "growing" in it }, said)
            assertTrue(flushes.any { f -> f.ops.any { it is DisplayOp.Copy || it is DisplayOp.CopyPair } }, "a copy — $said")
            assertTrue(flushes.sumOf { f -> f.ops.count { it is DisplayOp.DrawText2 } } >= 5, "the five lines as draws — $said")
            r.assertGlassMatchesBelief("notch $d")
        }
    }

    /** (b) No recorded box of a flow line passes its line's box, at the four font scales, in a face with an even ink. */
    @Test
    fun theFlowLinesTextBoxStaysInsideItsLine() {
        for (scale in listOf(0.85, 1.0, 1.15, 1.3)) {
            val rec = EvenInk()
            val flow = FlowRender(StyledText(rec) { StyleTransform(scale = scale).apply(it) })
            val lh = flow.lineH()
            val rect = Rect(16, 34, 608, 288)
            flow.renderTail(Gray8(640, 480), rect, ScrollTmux.pane(100, context = 20))
            assertTrue(rec.boxes.size >= 8, "scale $scale: the lines were drawn (${rec.boxes.size})")
            for (b in rec.boxes) {
                val line = (b.first - rect.y - FlowRender.PAD_TOP) / lh
                val bottom = rect.y + FlowRender.PAD_TOP + (line + 1) * lh
                assertTrue(b.last < bottom, "scale $scale: a text box $b passes its line's bottom row ${bottom - 1} (line height $lh)")
            }
        }
    }

    // ================================================================ W — the scrollback's wrap is off the loop
    /** A session's loop as one thread, so a call's thread says where it ran. */
    private class LoopServices : ShellServices {
        val loop = Executors.newSingleThreadExecutor { Thread(it, LOOP).also { t -> t.isDaemon = true } }
        override fun requestRender(window: DamageWindow) {}
        override fun setOperation(op: String) {}
        override fun notifyInternal(source: String, body: String, urgent: Boolean, appId: String?, thread: String, target: String?, answer: Boolean) {}
        override fun openWindow(id: String, target: String?): Boolean = false
        override fun runOnShell(action: () -> Unit) { loop.execute(action) }
        override fun docContentWidth(): Int = 564
        override fun docContentHeight(): Int = 256
        fun <T> on(f: () -> T): T = loop.submit(Callable { f() }).get(20, TimeUnit.SECONDS)
    }

    /** Measures and draws a mono face; says on which thread the scrollback's OLDEST line was measured (a line no view at
     *  the live edge shows, so a paint never measures it: a wrap did), and holds a wrap at that line while [hold] is set. */
    private class WrapSpy : TextRasterizer {
        val wrappedOn = CopyOnWriteArrayList<String>()
        val drawn = CopyOnWriteArrayList<String>()
        @Volatile var hold: CountDownLatch? = null
        override fun measure(text: String, font: FontSpec): Int {
            if (text.startsWith("out 1 ")) {
                val t = Thread.currentThread().name
                wrappedOn.add(t)
                if (t != LOOP) hold?.await(20, TimeUnit.SECONDS)
            }
            return text.length * maxOf(4, font.sizePx * 6 / 10)
        }
        override fun metrics(font: FontSpec) = FontMetrics(font.sizePx, 4, font.sizePx + 4)
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) { drawn.add(text) }
        override fun covers(text: String, font: FontSpec) = true
    }

    private fun withWindow(text: TextRasterizer, body: (TmuxWindow, ScrollTmux, LoopServices) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val p = ScrollTmux()
        val svc = LoopServices()
        try {
            val w = TmuxWindow(text, p, scope)
            svc.on { w.onRegistered(svc); w.onActivate(svc, ActivationSource.SWITCHER) }
            p.status()
            svc.on { (w.view() as WindowView.ListView).onCommit(0) }
            body(w, p, svc)
        } finally { scope.cancel(); svc.loop.shutdownNow() }
    }

    private fun up(w: TmuxWindow, svc: LoopServices) = svc.on { (w.view() as WindowView.CanvasView).onScroll!!(-1) }

    /** The strings the window's content draws now. */
    private fun content(w: TmuxWindow, svc: LoopServices, spy: WrapSpy): List<String> = svc.on {
        spy.drawn.clear()
        val g = Gray8(640, 480)
        when (val v = w.view()) {
            is WindowView.CanvasView -> v.paint(g, Rect(16, 34, 608, 288))
            is WindowView.DocView -> for (i in v.model.topLine until minOf(v.lineCount(), v.model.topLine + 256 / v.lineHeight)) v.paintLine(g, i, Rect(16, 50, 596, v.lineHeight))
            else -> {}
        }
        spy.drawn.toList()
    }

    private fun wait(what: String, cond: () -> Boolean) = runBlocking { waitUntil(20_000, 5, { what }) { cond() } }

    @Test
    fun theScrollbackIsWrappedOffTheLoop() {
        val spy = WrapSpy()
        withWindow(spy) { w, p, svc ->
            p.answer = (1..1000).map { ScrollTmux.line(it) }
            p.frame(ScrollTmux.pane(1000, context = 0))
            up(w, svc)
            wait("the scrollback is on screen: ${w.title()}") { content(w, svc, spy).any { it.startsWith("out 98") || it.startsWith("out 99") } }
            assertTrue(spy.wrappedOn.isNotEmpty(), "the oldest line was laid out")
            assertEquals(emptyList(), spy.wrappedOn.filter { it == LOOP }, "no wrap of the scrollback on the loop")
        }
    }

    /** A font change while the wrap runs: the old wrap never lands, the lines on screen are the new one's. */
    @Test
    fun aFontChangeDuringTheWrapEndsInTheNewWrap() {
        val spy = WrapSpy()
        withWindow(spy) { w, p, svc ->
            val raw = (1..400).map { ScrollTmux.line(it) + " and a tail that makes the line longer than the width of it at the larger size" }
            p.answer = raw
            p.frame(ScrollTmux.pane(400, context = 0))
            val first = CountDownLatch(1)
            spy.hold = first
            up(w, svc)
            wait("the wrap has started") { spy.wrappedOn.isNotEmpty() }
            svc.on {
                w.styleTransform = { StyleTransform(scale = 1.3).apply(it) }
                w.onFontScaleChanged(1.3)
                w.onLayoutChanged()
            }
            spy.hold = null
            first.countDown()
            fun pieces(scale: Double) = FlowRender(StyledText(WrapSpy()) { StyleTransform(scale = scale).apply(it) }).wrap(raw, 564)
                .filterIsInstance<FlowRender.DLine.Text>().flatMap { l -> l.runs.map { it.text } }.filter { it.isNotBlank() }.toSet()
            val new = pieces(1.3)
            val old = pieces(1.0)
            wait("the scrollback at the new size") { content(w, svc, spy).let { c -> c.size >= 8 && c.all { it in new } } }
            repeat(20) {           // a late hand-over of the old wrap would replace it
                Thread.sleep(10)
                val c = content(w, svc, spy)
                assertTrue(c.all { it in new } && c.any { it !in old }, "lines of the new wrap only: $c")
            }
        }
    }

    private companion object { const val LOOP = "test-loop" }
}
