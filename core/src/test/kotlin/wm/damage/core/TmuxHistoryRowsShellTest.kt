package wm.damage.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.WindowView
import wm.damage.core.shell.composeContent
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.windows.tmux.FlowRender
import wm.damage.core.windows.tmux.PaneFrame
import wm.damage.core.windows.tmux.TmuxConfig
import wm.damage.core.windows.tmux.TmuxCore
import wm.damage.core.windows.tmux.TmuxGlasses
import wm.damage.core.windows.tmux.TmuxProvider
import wm.damage.core.windows.tmux.TmuxSessionInfo
import wm.damage.core.windows.tmux.TmuxTarget
import wm.damage.core.windows.tmux.TmuxWinInfo
import wm.damage.core.windows.tmux.TmuxWindow

/**
 * Tmux's history bound on text rows at ladder stage 6 (`FIRMWARE.md` §7.11 "A document", §8.9 "A document on text rows"):
 * the real shell and the real Tmux window over a scripted provider, end to end in the firmware model
 * ([WindowListShellTest]'s rig on a bit-12 build), at his height 352. A history is a document with an end hook: bound,
 * it is a list of its lines less the last, so the notch that reaches the live edge is the staged edge and the phone's.
 * Context for the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device or a tmux server.
 */
class TmuxHistoryRowsShellTest {
    private val lists = WindowListShellTest()

    /** Two sessions whose live panes ([panes]) and the PC's scrollback ([answers]) the test writes; a session in
     *  [failing] has its capture fail. No tmux. */
    private class HistTmux : TmuxProvider {
        val listeners = CopyOnWriteArrayList<TmuxProvider.Listener>()
        val panes = ConcurrentHashMap<String, PaneFrame>()
        val answers = ConcurrentHashMap<String, List<String>>()
        val failing: MutableSet<String> = ConcurrentHashMap.newKeySet()
        /** The pane the window asked for last. */
        @Volatile var subscribed: TmuxTarget? = null
        override fun addListener(l: TmuxProvider.Listener) {
            listeners += l
            l.status(listOf("claude", "build").map { TmuxSessionInfo("local", it, 1, false, 1, false, "tail") }, TmuxConfig())
            l.state("")
        }
        override fun removeListener(l: TmuxProvider.Listener) { listeners -= l }
        override fun subscribe(l: TmuxProvider.Listener, target: TmuxTarget?) {
            subscribed = target
            if (target != null) panes[target.session]?.let { l.frame(target, it) }
        }
        override fun history(target: TmuxTarget, lines: Int): List<String> =
            if (target.session in failing) throw IllegalStateException("the capture failed (scripted)") else answers[target.session] ?: emptyList()
        override fun sendKeys(target: TmuxTarget, keys: List<String>) {}
        override fun sendLiteral(target: TmuxTarget, text: String) {}
        override fun windows(target: TmuxTarget): List<TmuxWinInfo> = emptyList()
        override fun newSession(host: String): String = "g2-1"
        override fun killSession(target: TmuxTarget) {}
        override fun renameSession(target: TmuxTarget, newName: String) {}
        override fun selectWindow(target: TmuxTarget, idx: Int) {}
        override fun resizeWindow(target: TmuxTarget, cols: Int, rows: Int) {}
        override fun close() {}
    }

    /** The window's background work (the PC's answer and its wrap) held while [holding], dispatched on [release]: the
     *  PC's lines on their way, on the rig's stepped clock. */
    private class Held(private val inner: CoroutineDispatcher) : CoroutineDispatcher() {
        private val q = ArrayList<Pair<CoroutineContext, Runnable>>()
        @Volatile var holding = false
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(q) { if (holding) { q += context to block; return } }
            inner.dispatch(context, block)
        }
        fun release() {
            val all = synchronized(q) { holding = false; q.toList().also { q.clear() } }
            for ((c, b) in all) inner.dispatch(c, b)
        }
    }

    /** The rig's cached text, which exists only once the rig does: the window is built before it, and draws through it. */
    private class LateText(@Volatile var t: TextRasterizer) : TextRasterizer {
        override fun measure(text: String, font: FontSpec) = t.measure(text, font)
        override fun metrics(font: FontSpec) = t.metrics(font)
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) = t.draw(surface, x, y, text, font, level)
        override fun covers(text: String, font: FontSpec) = t.covers(text, font)
        override fun kern(a: Char, b: Char, font: FontSpec) = t.kern(a, b, font)
    }

    /** The stage-[stage] rig with Tmux in it, drawing through the rig's cached text, its background work on [held]. */
    private class TmuxRig(stage: Int, features: Int = 0x1dff) {
        val vt = RigTime.current()
        private val base = vt.newScope()
        val held = Held(base.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
        val tmux = HistTmux()
        private val text = LateText(CodeFace())
        val win: TmuxGlasses = TmuxWindow(text, tmux, CoroutineScope(base.coroutineContext + held), clock = vt::millis, recordExecutor = vt.recordExecutor)
        val r = WindowListShellTest.Rig(stage = stage, features = features, text = CodeFace(), extra = listOf(win), vt = vt).also { text.t = it.ct }
        fun close() { held.release(); base.cancel(); r.close() }

        /** [session]'s pane: its newest line [last], 22 rows under 100 lines of context, as the PC captures it; the PC's
         *  scrollback its lines from 1. [word] sets one session's lines apart from another's of the same lengths. */
        fun session(session: String, last: Int, word: String = "out") {
            fun line(i: Int) = "$word $i " + "compositor batches damage and keeps the pipe small".drop(i % 9) + " ${(i * 7919) % 1000}"
            tmux.panes[session] = PaneFrame((last - 121..last).map { line(it) }, 80, 22, 0, 21, true, false, 0)
            tmux.answers[session] = (1..last).map { line(it) }
        }

        suspend fun up() {
            r.up()
            r.onLoop { r.shell.services.openWindow("tmux", null) }
            r.until("Tmux in front") { r.onLoop { r.shell.currentWindowId() } == "tmux" }
            // his Size: 352 in every window (measured, his journals); Tmux's own default is 480
            win.source.act(TmuxCore.setDraft(TmuxCore.SIZE, JsonPrimitive(352)))
            r.until("Tmux at 352") { r.onLoop { win.preferredHeight } == 352 }
            r.done("Tmux at 352")
        }

        /** [session]'s live pane in front, the flow's face live in the atlas. */
        suspend fun live(session: String) {
            r.onLoop { r.shell.services.openWindow("tmux", "session:local:$session") }
            r.until("$session live") { r.onLoop { win.title() } == session }
            r.until("the flow's face live") { r.onLoop { r.shell.cachedFontsLive.any { it.face == Face.MONO && it.sizePx == FlowRender.BASE_SIZE } } }
            r.done("$session live")
        }

        /** A notch up in the live pane — a canvas, so the phone's — into the history, its lines laid out. */
        suspend fun intoHistory(what: String) {
            r.fire(CfwModes.EV_DOWNROLL)
            r.until("$what: in the history") { r.onLoop { win.view() is WindowView.DocView } }
            r.done(what)
        }

        fun doc(): WindowView.DocView = r.onLoop { win.view() as WindowView.DocView }

        /** The pane's output goes on: [session]'s newest line now [last], its frame sent as the capture loop sends it. */
        suspend fun output(session: String, last: Int) {
            session(session, last)
            val to = assertNotNull(tmux.subscribed, "a pane subscribed")
            for (l in tmux.listeners) l.frame(to, tmux.panes.getValue(session))
            r.done("$session's newer frame")
        }

        /** The messages of the bound-list kinds either lens took since [at] (RIGHT) and [atLeft] (LEFT). */
        fun boundSince(at: Int, atLeft: Int): List<String> = (r.right.drop(at) + r.left.drop(atLeft)).flatMap { r.subs(it) }.mapNotNull { boundKind(it) }

        /** The `liststage` notes of a staging written since [n] notes. */
        fun stagedSince(n: Int): List<String> = r.notes("liststage").drop(n).filter { it.startsWith("staged") }

        /** Line [i]'s pixels as the history paints it. */
        fun pixels(d: WindowView.DocView, i: Int): List<Int> = r.onLoop {
            val g = Gray8(600, d.lineHeight)
            d.paintLine(g, i, Rect(0, 0, 600, d.lineHeight))
            (0 until g.h).flatMap { y -> (0 until g.w).map { x -> g[x, y] } }
        }
    }

    private fun staging(r: WindowListShellTest.Rig): ListStaging = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })

    /** END at every cursor of [ms]'s staged window, both ways, against Tmux's own composed paint at the moved top line, on
     *  each lens: the cursors checked, where END differs, and the largest C of the pans. */
    private fun endAtEveryCursor(r: WindowListShellTest.Rig, ms: ListStaging, doc: WindowView.DocView): Triple<Int, List<String>, Long> {
        val w = assertNotNull(ms.window)
        val d = ms.listD
        var worst = 0L
        val (checked, bad) = r.onLoop {
            val was = doc.model.topLine
            val out = ArrayList<String>()
            var k = 0
            for (c in 0 until ms.count) for (step in listOf(5, -5)) {
                val cp = c + step
                if (cp !in 0 until ms.count) continue
                val pan = ms.pan(ListStaging.WHOLE, step)
                val p = assertNotNull(ms.params(pan, cp))
                doc.model.topLine = w.rowAt(cp)
                r.shell.composeContent()
                val screen = r.shell.comp.composed
                worst = maxOf(worst, pan.program.cost(p))
                for (left in listOf(true, false)) {
                    val dx = if (left) -d else d
                    val truth = Gray8(screen.w, screen.h).also { o -> for (y in 0 until o.h) for (x in 0 until o.w) if (x - dx in 0 until o.w) o[x, y] = screen[x - dx, y] }
                    val end = truth.copy().also { ms.paintEnd(pan, p, left, it) }
                    val px = pan.areas(left).sumOf { a -> (a.y until a.bottom).sumOf { y -> (a.x until a.right).count { x -> end[x, y] != truth[x, y] } } }
                    if (px != 0) out += "$c→$cp ${if (left) "LEFT" else "RIGHT"}: $px px"
                }
                k++
            }
            doc.model.topLine = was
            r.shell.composeContent()
            k to out
        }
        return Triple(checked, bad, worst)
    }

    private companion object {
        /** A message's kind where it is one of a bound list's (a SETTLE naming no list aside), else null. */
        fun boundKind(s: ByteArray): String? {
            val m = s[0].toInt() and 0x7F
            val sub = if (s.size > 1) s[1].toInt() and 0xFF else -1
            return when {
                m == CfwModes.BIND_MODE -> when (sub) { CfwModes.BIND_SET -> "SET"; CfwModes.BIND_CLEAR -> "CLEAR"; CfwModes.BIND_LIST -> "LIST"
                    CfwModes.BIND_LIST_RING -> "LIST-RING"; else -> "mode ${CfwModes.BIND_MODE} sub $sub" }
                m == CfwModes.VSCALE_MODE -> "mode ${CfwModes.VSCALE_MODE}"
                m == CfwModes.MOTION_MODE && sub == CfwModes.MOTION_COMMIT -> "COMMIT"
                m == CfwModes.MOTION_MODE && sub == CfwModes.MOTION_DISCARD -> "DISCARD"
                m == CfwModes.MOTION_MODE && sub == CfwModes.MOTION_SETTLE -> (s[5].toInt() and 0xFF).takeIf { it != CfwModes.BIND_ALL }?.let { "SETTLE of list $it" }
                else -> null
            }
        }
    }

    /** At stage 6 the history is staged on text rows — a list of its lines less the last, a window of 64 — and bound as
     *  list 1 in slot 0, its entries stepping 5 lines; notches up and down are drawn by the glasses' model (adopted,
     *  COMMITted, belief equal to both lenses, nothing drawn over them); a newer frame of the pane while it is bound moves
     *  nothing of it (the same staging, the next notch the glasses'); END is Tmux's own paint at every cursor of the
     *  staged window both ways on each lens. The first flush of a bound notch is printed: simulator bytes at 352. */
    @Test
    fun aHistoryIsBoundAtStage6AndItsNotchesAreDrawnByTheGlasses(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            t.intoHistory("the first notch up")
            r.windowBound("the history")
            val ms = staging(r)
            val doc = t.doc()
            val note = r.notes("liststage").last { it.startsWith("staged") }
            val n = r.onLoop { doc.lineCount() }
            assertEquals(n - 1, ms.total, "a list of its lines less the last: $note")
            assertNotNull(ms.textRows, "on text rows: $note")
            val shape = assertNotNull(ms.docShape, "a document's staging: $note")
            assertEquals(5, shape.step, "5 lines a notch")
            val w = assertNotNull(ms.window)
            assertEquals(64 to 64 - shape.visible + 1, w.size to ms.count, "a window of 64 lines")
            for (a in Arm.entries) assertEquals(listOf(3, 4, 5), r.entriesOn(a, 1), "$a holds entries 3–5")
            val l = r.list()
            assertEquals(5 to -5, l.entryFor(CfwModes.EV_UPROLL)!!.step to l.entryFor(CfwModes.EV_DOWNROLL)!!.step, "its entries step 5 lines")
            val top0 = r.onLoop { doc.model.topLine }
            val at = r.right.size
            lists.notch(r, CfwModes.EV_DOWNROLL, "a notch up")
            val bound = r.right.drop(at).map { it.size }
            assertEquals(top0 - 5, r.onLoop { doc.model.topLine }, "the top line moved 5 up")
            lists.notch(r, CfwModes.EV_DOWNROLL, "a second notch up")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch down")
            assertEquals(top0 - 5, r.onLoop { doc.model.topLine })
            assertEquals("claude · history −10", r.onLoop { t.win.title() })
            val staged = t.stagedSince(0).size
            t.output("claude", 340)
            assertTrue(staging(r) === ms, "a newer frame: the same staging")
            assertEquals(staged, t.stagedSince(0).size, "a newer frame: nothing staged again")
            lists.notch(r, CfwModes.EV_DOWNROLL, "the notch after a newer frame")
            lists.notch(r, CfwModes.EV_UPROLL, "and back")
            assertEquals("claude · history −10", r.onLoop { t.win.title() }, "a newer frame: his place")

            val (checked, bad, worst) = endAtEveryCursor(r, ms, doc)
            assertEquals(emptyList(), bad, "px where END is not Tmux's own paint")
            assertEquals(2 * (ms.count - 5), checked, "every cursor, both ways")
            println("S4a history staged (simulator, TmuxHistoryRowsShellTest): $note; ${n} lines, visible ${shape.visible}, line ${shape.lineH} px, " +
                "${ms.bytes} B; C at most ${"%,d".format(worst)} u over every cursor, of ${"%,d".format(ListStaging.BUDGET_PCT * wm.damage.core.motion.Motion.BUDGET_CAP / 100)} u allowed")
            println("S4a first flush of a bound notch at 352 (simulator, measured, TmuxHistoryRowsShellTest): ${bound.firstOrNull()} B of ${bound.sum()} B in ${bound.size} image(s) $bound")
        } finally { t.close() }
    }

    /** The notch that reaches the live edge returns to the live pane at stage 6 as at stage 5: bound, the last top line is
     *  outside LIST's count (the glasses never draw it), so that notch is the staged edge — nothing drawn in slot 0 — and
     *  the phone runs the hook. */
    @Test
    fun theNotchThatReachesTheLiveEdgeLeavesTheHistoryAtStage6AsAtStage5(): Unit = virtualTest {
        for (stage in listOf(5, 6)) {
            val t = TmuxRig(stage)
            val r = t.r
            try {
                t.session("claude", 300)
                t.up()
                t.live("claude")
                t.intoHistory("stage $stage: into the history")
                assertEquals("claude · history −5", r.onLoop { t.win.title() }, "stage $stage: one notch back from the live edge")
                val doc = t.doc()
                val top = r.onLoop { doc.model.topLine }
                // read before the notch, asserted after it: the notch's own outcome is the pin's first word
                var counted: Pair<Int, Int?>? = null
                if (stage == 6) {
                    r.windowBound("the history")
                    val ms = staging(r)
                    val w = assertNotNull(ms.window)
                    counted = w.rowAt(ms.count - 1) to w.cursorOf(top + 5)
                }
                r.fire(CfwModes.EV_UPROLL)
                r.until("stage $stage: the live pane") { r.onLoop { t.win.title() } == "claude" }
                r.done("stage $stage: the live edge")
                for (a in Arm.entries) assertNull(synchronized(r.sim) { r.sim.motionForTest(a).slots[ListStaging.SLOT] }, "stage $stage: $a drew nothing in slot 0")
                r.assertOracle("stage $stage: the live pane")
                if (counted != null) {
                    assertEquals(top + 4, counted.first, "the last counted top line is the one before the last")
                    assertNull(counted.second, "the last top line is no cursor of the glasses'")
                }
            } finally { t.close() }
        }
    }

    /** The binding waits for the PC's lines. Between the entry and the PC's answer nothing is staged and a notch is the
     *  phone's (a). The answer lands — the PC's lines joined above the pane's own, his place held (as many lines below the
     *  top one, the same line on top) — and there is ONE staging, of the joined length, whose notches are the glasses'
     *  (b). A font change while it is bound (Tmux's own scale) is a new staging, as many lines below the top one. An
     *  entry's staging is printed: simulator bytes, the rig's face. */
    @Test
    fun theBindingWaitsForThePCsLinesAndHisPlaceHoldsAcrossTheJoin(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            val notes0 = r.notes("liststage").size
            val at = r.right.size; val atLeft = r.left.size
            t.held.holding = true
            t.intoHistory("into the history, the PC's lines on their way")
            val doc = t.doc()
            val n0 = r.onLoop { doc.lineCount() }
            val top = r.onLoop { doc.model.topLine }
            r.fire(CfwModes.EV_DOWNROLL)
            r.until("(a) the phone's notch up") { r.onLoop { doc.model.topLine } == top - 5 }
            r.done("(a) the phone's notch up")
            // the sessions list's staging may stand, kept while the live pane (a canvas) is in front: no document is staged
            assertNull(r.onLoop { r.shell.windowListBinding.staging?.docShape }, "(a) no document staged before the PC's answer")
            assertNull(r.onLoop { r.shell.windowBoundForTest().first }, "(a) no list bound")
            assertEquals(emptyList(), t.stagedSince(notes0), "(a) no staging note")
            assertEquals(emptyList(), t.boundSince(at, atLeft), "(a) no message of the bound-list kinds")
            assertEquals(1, r.notes("liststage").drop(notes0).count { "the PC's lines are not in yet" in it }, "(a) the wait said once: ${r.notes("liststage").drop(notes0)}")
            val title0 = r.onLoop { t.win.title() }
            val top0 = t.pixels(doc, r.onLoop { doc.model.topLine })
            t.held.release()
            r.untilIdle("the PC's lines joined above") { doc.lineCount() > n0 }
            assertEquals(title0, r.onLoop { t.win.title() }, "his place across the join: as many lines below the top one")
            assertEquals(top0, t.pixels(doc, r.onLoop { doc.model.topLine }), "his place across the join: the same line on top")
            r.windowBound("(b) the joined lines bound")
            val ms = staging(r)
            assertEquals(r.onLoop { doc.lineCount() } - 1, ms.total, "(b) the joined lines less the last")
            lists.notch(r, CfwModes.EV_DOWNROLL, "(b) the notch after the join")
            lists.notch(r, CfwModes.EV_UPROLL, "(b) and back")
            assertTrue(staging(r) === ms, "(b) the same staging")
            assertEquals(1, t.stagedSince(notes0).size, "(b) ONE staging for the entry: ${t.stagedSince(notes0)}")
            println("S4a an entry's staging (simulator, measured, the rig's face, TmuxHistoryRowsShellTest): ${n0 - 1} rows of the pane's own " +
                "not staged; ${ms.total} rows staged once, ${ms.bytes} B")

            // a font change while bound: the lines laid out again, a new staging, as many lines below the top one
            val below = r.onLoop { doc.lineCount() - doc.model.topLine }
            val lineH = ms.docShape!!.lineH
            r.onLoop { r.shell.updateSettings { it.copy(appStyles = it.appStyles + ("tmux" to wm.damage.core.shell.ShellSettings.AppStyle(scale = 1.3))) } }
            r.until("the font change laid out and bound again") { r.onLoop { r.shell.windowListBinding.staging.let { it != null && it !== ms &&
                it.docShape?.lineH != lineH && it.total == doc.lineCount() - 1 } } }
            r.windowBound("bound after the font change")
            assertEquals(below, r.onLoop { doc.lineCount() - doc.model.topLine }, "his place across a font change: as many lines below the top one")
            lists.notch(r, CfwModes.EV_DOWNROLL, "the notch after the font change")
            println("S4a a font change while bound (simulator, TmuxHistoryRowsShellTest): line ${lineH} → ${staging(r).docShape!!.lineH} px, " +
                "${ms.total} → ${staging(r).total} rows, ${staging(r).bytes} B")
        } finally { t.close() }
    }

    /** Where the PC's capture fails, the history binds on the pane's own lines (c): the failure is the answer's end. */
    @Test
    fun whereTheCaptureFailsTheHistoryBindsOnThePanesOwnLines(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.tmux.failing += "claude"
            t.up()
            t.live("claude")
            t.intoHistory("into the history, the capture failing")
            r.windowBound("(c) the pane's own lines bound")
            val doc = t.doc()
            val ms = staging(r)
            assertEquals(r.onLoop { doc.lineCount() } - 1, ms.total, "(c) the pane's own lines less the last")
            assertTrue(r.onLoop { doc.lineCount() } < 300, "(c) the pane's own lines, not the PC's")
            assertTrue("failed" in r.onLoop { t.win.title() }, "(c) the title says it: ${r.onLoop { t.win.title() }}")
            lists.notch(r, CfwModes.EV_DOWNROLL, "(c) a notch up")
        } finally { t.close() }
    }

    /** A history left before the PC's answer landed stages nothing (d): the notch that reaches the live edge is the
     *  phone's, and the answer that lands after lands in nothing. */
    @Test
    fun aHistoryLeftBeforeTheAnswerLandedStagesNothing(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            val notes0 = r.notes("liststage").size
            val at = r.right.size; val atLeft = r.left.size
            t.held.holding = true
            t.intoHistory("into the history, the PC's lines on their way")
            r.fire(CfwModes.EV_UPROLL)
            r.until("(d) the live pane") { r.onLoop { t.win.title() } == "claude" }
            t.held.release()
            r.done("(d) the answer landed after")
            delay(2_000)
            r.done("(d) two seconds on")
            assertEquals("claude", r.onLoop { t.win.title() }, "(d) still the live pane")
            assertNull(r.onLoop { r.shell.windowListBinding.staging?.docShape }, "(d) no document staged")
            assertEquals(emptyList(), t.stagedSince(notes0), "(d) no staging note")
            assertEquals(emptyList(), t.boundSince(at, atLeft), "(d) no message of the bound-list kinds")
        } finally { t.close() }
    }

    /** With `Trails` turned on while a history is bound (a build reporting bit 20): its pans are re-made inside the same
     *  staging, fitted on the document's timing with the decay on their one track, its count still the hooked one (its
     *  lines less the last); the next notch is the glasses', and END is Tmux's own paint at every cursor both ways. */
    @Test
    fun withTrailsABoundHistorysNotchIsTheGlassesAndItsEndIsTmuxsPaint(): Unit = virtualTest {
        val t = TmuxRig(6, features = wm.damage.core.shell.MainLocalCheck.FEATURES_C5D)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            t.intoHistory("into the history")
            r.windowBound("the history")
            val ms = staging(r)
            val doc = t.doc()
            val d = assertNotNull(ms.docShape)
            val switched0 = r.notes("liststage").count { it.startsWith("pans switched") }
            r.shell.updateSettings { it.copy(scrollTrails = true) }
            r.until("the pans switched") { r.notes("liststage").count { it.startsWith("pans switched") } > switched0 }
            r.done("Trails on")
            assertTrue(staging(r) === ms, "the same staging")
            assertEquals(r.onLoop { doc.lineCount() } - 1, ms.total, "the hooked count kept: its lines less the last")
            assertTrue(r.onLoop { ms.motion?.trails == true && ms.plays.trails }, "the motion and the pans have Trails")
            for (step in listOf(d.step, -d.step))
                assertTrue(r.onLoop { ms.pan(ListStaging.WHOLE, step).program.tracks.single().backdrop } is wm.damage.core.motion.Motion.Backdrop.Decay, "step $step: the track decays")
            val fit = r.onLoop { wm.damage.core.motion.ScrollEffects.docTiming(ms.plays, ms.layout, d, ms.motion!!,
                wm.damage.core.motion.ScrollEffects.docGlyphsPerStep(ms.textRows!!, d, d.step), wm.damage.core.motion.ScrollEffects.docWalkPerStep(ms.textRows!!, d, d.step)) }
            assertEquals(fit, r.onLoop { ms.period to ms.t }, "the re-made pans on the document's fit with the decay")
            lists.notch(r, CfwModes.EV_DOWNROLL, "a notch up with Trails")
            lists.notch(r, CfwModes.EV_UPROLL, "and down")
            val (checked, bad, _) = endAtEveryCursor(r, ms, doc)
            assertEquals(emptyList(), bad, "px where END is not Tmux's own paint, with Trails")
            assertEquals(2 * (ms.count - 5), checked, "every cursor, both ways")
        } finally { t.close() }
    }

    /** Another session's history after a first, of the same line count: a new staging (a model of its own), the first's
     *  leaving the map once, as the second is placed (`deadDocumentsLeave`); a notch in it is the glasses'. */
    @Test
    fun aSecondHistoryIsANewStagingAndTheFirstLeaves(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.session("build", 300, word = "bld")
            t.up()
            t.live("claude")
            t.intoHistory("claude's history")
            r.windowBound("claude's history")
            val first = staging(r)
            r.fire(CfwModes.EV_UPROLL)
            r.until("claude's live pane again") { r.onLoop { t.win.title() } == "claude" }
            r.done("claude live again")
            t.live("build")
            t.intoHistory("build's history")
            r.windowBound("build's history")
            val second = staging(r)
            assertTrue(second !== first, "another history is a new staging")
            assertEquals(first.total, second.total, "of the same line count")
            assertEquals(1, r.notes("liststage").count { it.startsWith("left the cache") && "another document of its window and level" in it },
                "the first leaves, once: ${r.notes("liststage").takeLast(6)}")
            lists.notch(r, CfwModes.EV_DOWNROLL, "a notch up in build's history")
            lists.notch(r, CfwModes.EV_UPROLL, "and down")
        } finally { t.close() }
    }

    /** Below ladder stage 6 a history is never a list in front: at stages 4 and 5, from the entry through three notches up,
     *  no front, no `liststage` note, and no message of the bound-list kinds on either lens (a SETTLE naming no list aside,
     *  as `DocumentRowsShellTest`'s pin). The first flush of the phone's notch at stage 5 is printed: simulator bytes at 352. */
    @Test
    fun belowStage6AHistoryIsNoListFrontAndNothingBoundIsSent(): Unit = virtualTest {
        var phone: List<Int> = emptyList()
        for (stage in listOf(4, 5)) {
            val t = TmuxRig(stage)
            val r = t.r
            try {
                t.session("claude", 300)
                t.up()
                t.live("claude")
                val notes0 = r.notes("liststage").size
                val at = r.right.size; val atLeft = r.left.size
                val fronts = ArrayList<String>()
                fun front(what: String) { r.onLoop { r.shell.windowFront() }?.let { fronts += "$what: ${it.id.words()}" } }
                t.intoHistory("stage $stage: into the history")
                front("the entry")
                val doc = t.doc()
                for (k in 0 until 3) {
                    val top0 = r.onLoop { doc.model.topLine }
                    val a = r.right.size
                    r.fire(CfwModes.EV_DOWNROLL)
                    r.until("stage $stage: notch $k up") { r.onLoop { doc.model.topLine } != top0 }
                    delay(1_500)
                    r.done("stage $stage: notch $k up")
                    if (stage == 5 && k == 1) phone = r.right.drop(a).map { it.size }
                    front("notch $k up")
                }
                val bound = t.boundSince(at, atLeft)
                assertEquals(emptyList(), fronts, "stage $stage: no history as the list in front")
                assertEquals(emptyList(), r.notes("liststage").drop(notes0), "stage $stage: no liststage note")
                assertEquals(emptyList(), bound, "stage $stage: no message of the bound-list kinds")
            } finally { t.close() }
        }
        println("S4a first flush of the phone's notch in the history at 352, stage 5 (simulator, measured, TmuxHistoryRowsShellTest): " +
            "${phone.firstOrNull()} B of ${phone.sum()} B in ${phone.size} image(s) $phone")
    }
}
