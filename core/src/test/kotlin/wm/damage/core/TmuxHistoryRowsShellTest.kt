package wm.damage.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
import wm.damage.core.local.BoundList
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.WindowView
import wm.damage.core.shell.composeContent
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.transport.effects
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.SettingsMsg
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
 * The live pane on the normal screen is a document too, bound while the pane is quiet; from it until the PC's lines
 * join, LIVE and the history are one document (one model, one level, every line counted).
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

        /** A notch up from the live pane into the history (the phone's, or the glasses' where LIVE is bound) and, unless
         *  the PC's lines are held, their join: the history a document of its own (level 3). */
        suspend fun intoHistory(what: String, joined: Boolean = !held.holding) {
            r.fire(CfwModes.EV_DOWNROLL)
            r.until("$what: in the history") { r.onLoop { "· history" in win.title() && (!joined || win.levelDepth() == 3) } }
            r.done(what)
        }

        fun title(): String = r.onLoop { win.title() }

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
        /** Printed by [belowStage6TheLivePanesBytesAreAsTheyWere] on the tree before the live pane could be a document. */
        val LIVE_DIGESTS: Map<String, Long> = linkedMapOf(
            "s4-quiet" to 0xd5e4cb37L, "s4-busy" to 0x7ab321b3L, "s4-two-lines" to 0x140644e3L, "s4-quiet-again" to 0x7a67e768L,
            "s4-notch" to 0xb1352456L, "s5-quiet" to 0xea5cde84L, "s5-busy" to 0xa1abafa1L, "s5-two-lines" to 0x2109d3ceL,
            "s5-quiet-again" to 0x7a67e768L, "s5-notch" to 0x856a358L)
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
            // a pane that just changed: LIVE is unbound, so the history entered from it waits for the PC's lines
            t.output("claude", 301)
            r.until("the busy pane unbound") { r.onLoop { r.shell.windowFront() == null && r.shell.windowBoundForTest().first == null } }
            r.settle("the busy pane unbound")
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
            assertNull(r.onLoop { r.shell.windowBoundForTest().first }, "(a) no list bound")
            assertEquals(emptyList(), t.stagedSince(notes0), "(a) no staging note")
            assertEquals(emptyList(), t.boundSince(at, atLeft), "(a) no message of the bound-list kinds")
            assertEquals(1, r.notes("liststage").drop(notes0).count { "the PC's lines are not in yet" in it }, "(a) the wait said once: ${r.notes("liststage").drop(notes0)}")
            val title0 = r.onLoop { t.win.title() }
            val top0 = t.pixels(doc, r.onLoop { doc.model.topLine })
            t.held.release()
            r.untilIdle("the PC's lines joined above") { doc.lineCount() > n0 }
            val d2 = t.doc()           // the history's own model from the answer on
            assertEquals(title0, r.onLoop { t.win.title() }, "his place across the join: as many lines below the top one")
            assertEquals(top0, t.pixels(d2, r.onLoop { d2.model.topLine }), "his place across the join: the same line on top")
            r.windowBound("(b) the joined lines bound")
            val ms = staging(r)
            assertEquals(r.onLoop { d2.lineCount() } - 1, ms.total, "(b) the joined lines less the last")
            lists.notch(r, CfwModes.EV_DOWNROLL, "(b) the notch after the join")
            lists.notch(r, CfwModes.EV_UPROLL, "(b) and back")
            assertTrue(staging(r) === ms, "(b) the same staging")
            assertEquals(1, t.stagedSince(notes0).size, "(b) ONE staging for the entry: ${t.stagedSince(notes0)}")
            println("S4a an entry's staging (simulator, measured, the rig's face, TmuxHistoryRowsShellTest): ${n0 - 1} rows of the pane's own " +
                "not staged; ${ms.total} rows staged once, ${ms.bytes} B")

            // a font change while bound: the lines laid out again, a new staging, as many lines below the top one
            val below = r.onLoop { d2.lineCount() - d2.model.topLine }
            val lineH = ms.docShape!!.lineH
            r.onLoop { r.shell.updateSettings { it.copy(appStyles = it.appStyles + ("tmux" to wm.damage.core.shell.ShellSettings.AppStyle(scale = 1.3))) } }
            r.until("the font change laid out and bound again") { r.onLoop { r.shell.windowListBinding.staging.let { it != null && it !== ms &&
                it.docShape?.lineH != lineH && it.total == d2.lineCount() - 1 } } }
            r.windowBound("bound after the font change")
            assertEquals(below, r.onLoop { d2.lineCount() - d2.model.topLine }, "his place across a font change: as many lines below the top one")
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

    /** A history left before the PC's answer landed stages nothing (d): entered from the quiet bound pane it is LIVE's
     *  document, the notch back to its frozen end is LIVE again on LIVE's staging, and the answer that lands after lands
     *  in nothing. */
    @Test
    fun aHistoryLeftBeforeTheAnswerLandedStagesNothing(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            r.windowBound("the quiet live pane")
            val ms = staging(r)
            val notes0 = r.notes("liststage").size
            t.held.holding = true
            t.intoHistory("into the history, the PC's lines on their way")
            r.fire(CfwModes.EV_UPROLL)
            r.until("(d) the live pane") { r.onLoop { t.win.title() } == "claude" }
            t.held.release()
            r.done("(d) the answer landed after")
            delay(2_000)
            r.done("(d) two seconds on")
            assertEquals("claude", r.onLoop { t.win.title() }, "(d) still the live pane")
            assertEquals(2, r.onLoop { t.win.levelDepth() }, "(d) LIVE")
            assertTrue(staging(r) === ms, "(d) LIVE's staging, the only one")
            assertEquals(emptyList(), t.stagedSince(notes0), "(d) no staging note")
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
            assertEquals(1, r.notes("liststage").count { it.startsWith("left the cache") && "another document of its window and level" in it && "level 3" in it },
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

    // ------------------------------------------------------------------ the live pane

    /** A quiet live pane at stage 6 is a document bound as list 1 — LIVE's own key (level 2), every line counted (no end
     *  hook: the end is a cursor of the glasses'); the first notch up is the glasses' (adopted, COMMITted, nothing drawn
     *  over it) and begins the history on LIVE's staging (the same staging, one level); END is Tmux's own paint at every
     *  cursor of the staged window both ways on each lens, with Trails off and on. The first flush of that notch is
     *  printed: simulator bytes at 352. */
    @Test
    fun aQuietLivePaneIsBoundAndItsFirstNotchUpIsTheGlasses(): Unit = virtualTest {
        for (trails in listOf(false, true)) {
            val t = if (trails) TmuxRig(6, features = wm.damage.core.shell.MainLocalCheck.FEATURES_C5D) else TmuxRig(6)
            val r = t.r
            val w = if (trails) "Trails" else "plain"
            try {
                t.session("claude", 300)
                t.up()
                if (trails) r.shell.updateSettings { it.copy(scrollTrails = true) }
                t.live("claude")
                r.windowBound("$w: the quiet live pane")
                val ms = staging(r)
                val live = t.doc()
                val note = r.notes("liststage").last { it.startsWith("staged") }
                assertEquals(r.onLoop { live.lineCount() }, ms.total, "$w: every line counted: $note")
                assertNotNull(ms.textRows, "$w: on text rows: $note")
                assertEquals(5, assertNotNull(ms.docShape, "$w: a document's staging").step, "$w: 5 lines a notch")
                assertTrue("tmux level 2" in note, "$w: LIVE's own key: $note")
                if (trails) assertTrue(r.onLoop { ms.motion?.trails == true && ms.plays.trails }, "$w: the pans have Trails")
                t.held.holding = true
                val at = r.right.size
                lists.notch(r, CfwModes.EV_DOWNROLL, "$w: the first notch up from LIVE")
                val first = r.right.drop(at).map { it.size }
                assertEquals("claude · history −5", t.title(), "$w: the first notch up begins the history")
                assertEquals(2, r.onLoop { t.win.levelDepth() }, "$w: one level until the PC's lines")
                assertTrue(staging(r) === ms, "$w: LIVE's staging holds")
                val (checked, bad, worst) = endAtEveryCursor(r, ms, live)
                assertEquals(emptyList(), bad, "$w: px where END is not Tmux's own paint")
                assertEquals(2 * (ms.count - 5), checked, "$w: every cursor, both ways")
                println("S4b quiet live pane staged ($w, simulator, TmuxHistoryRowsShellTest): ${ms.total} rows, ${ms.bytes} B, line ${ms.docShape!!.lineH} px, " +
                    "${ms.docShape!!.visible} shown; C at most ${"%,d".format(worst)} u; first flush of the first notch up at 352 (measured): " +
                    "${first.firstOrNull()} B of ${first.sum()} B in ${first.size} image(s) $first")
            } finally { t.close() }
        }
    }

    /** The hand-over: from the bound live pane until the PC's lines join, LIVE and the history are one document — the first
     *  notch up, the notch back to the frozen end (LIVE again), two notches up, a newer capture (the lines stay frozen), a
     *  notch down: each the glasses', on LIVE's one staging, nothing staged. The PC's lines join above: a staging of the
     *  history's own (a model of its own, level 3, its lines less the last), his place held, its notch the glasses'. */
    @Test
    fun theHandOverKeepsLivesStagingUntilThePCsLinesJoin(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            r.windowBound("the quiet live pane")
            val ms = staging(r)
            val notes0 = r.notes("liststage").size
            t.held.holding = true
            lists.notch(r, CfwModes.EV_DOWNROLL, "the first notch up")
            assertEquals("claude · history −5", t.title())
            lists.notch(r, CfwModes.EV_UPROLL, "the notch back to the frozen end")
            assertEquals("claude", t.title(), "the frozen end is LIVE again")
            assertEquals(2, r.onLoop { t.win.levelDepth() })
            lists.notch(r, CfwModes.EV_DOWNROLL, "up again")
            lists.notch(r, CfwModes.EV_DOWNROLL, "and again")
            assertEquals("claude · history −10", t.title())
            val doc = t.doc()
            val n = r.onLoop { doc.lineCount() }
            t.output("claude", 340)
            assertEquals(n, r.onLoop { doc.lineCount() }, "a newer capture: the lines frozen")
            assertEquals("claude · history −10", t.title(), "a newer capture: his place")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch down after the newer capture")
            assertTrue(staging(r) === ms, "LIVE's one staging throughout")
            assertEquals(emptyList(), t.stagedSince(notes0), "nothing staged before the PC's lines")
            val title0 = t.title()
            val top0 = t.pixels(doc, r.onLoop { doc.model.topLine })
            t.held.release()
            r.until("the PC's lines joined") { r.onLoop { t.win.levelDepth() } == 3 }
            r.windowBound("the history's own staging")
            val d2 = t.doc()
            val ms2 = staging(r)
            assertTrue(ms2 !== ms, "the joined history is a staging of its own")
            assertTrue(d2.model !== doc.model, "a model of its own")
            assertEquals(r.onLoop { d2.lineCount() } - 1, ms2.total, "its lines less the last")
            assertEquals(title0, t.title(), "his place across the join")
            assertEquals(top0, t.pixels(d2, r.onLoop { d2.model.topLine }), "the same line on top")
            assertEquals(1, t.stagedSince(notes0).count { "level 3" in it }, "one staging of the history: ${t.stagedSince(notes0)}")
            lists.notch(r, CfwModes.EV_DOWNROLL, "a notch in the joined history")
        } finally { t.close() }
    }

    /** A busy pane (a capture a second) is unbound: no list in front, nothing bound, the reason said once for the burst;
     *  quiet for the pace, the shell's next pump (its idle tick at the latest) offers it and it is staged again (a new
     *  document: its lines changed), its first notch up the glasses'. */
    @Test
    fun aBusyPaneIsUnboundSaidOnceAndBoundAgainOnceQuiet(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            r.windowBound("the quiet live pane")
            val ms = staging(r)
            val notes0 = r.notes("liststage").size
            for (k in 1..3) { t.output("claude", 300 + k); delay(1_000) }
            r.done("three captures a second apart")
            r.until("nothing bound") { r.onLoop { r.shell.windowBoundForTest().first == null } }
            assertNull(r.onLoop { r.shell.windowFront() }, "a busy pane: no list in front")
            val said = r.notes("liststage").drop(notes0).filter { "the pane changed within 5 s" in it }
            assertEquals(1, said.size, "said once for the burst: $said")
            delay(5_000)
            r.windowBound("bound again once quiet")
            t.held.holding = true              // the PC's lines on their way: the notch's own outcome first
            val ms2 = staging(r)
            assertTrue(ms2 !== ms, "a new staging: its lines changed")
            assertEquals(r.onLoop { t.doc().lineCount() }, ms2.total, "every line of the newer capture")
            lists.notch(r, CfwModes.EV_DOWNROLL, "the first notch up once quiet")
            assertEquals("claude · history −5", t.title())
        } finally { t.close() }
    }

    /** A capture that lands while the glasses draw the first notch up writes nothing into the staging's bytes while a motion
     *  of slot 0 is drawing on RIGHT, and once the motion has ended the phone's picture is the lenses' (belief equals both).
     *  With the PC's lines still on their way and RIGHT's report handled before the capture lands (nothing read from the
     *  window between them), the lines the notch froze — before the newer capture was stored, so while the pane was quiet —
     *  keep LIVE's staging bound: the next notch is the glasses'. */
    @Test
    fun aCaptureDuringAnOpenMotionWritesNothingIntoItsReadInterval(): Unit = virtualTest {
        for (linesHeld in listOf(false, true)) {
            val t = TmuxRig(6)
            val r = t.r
            val w = if (linesHeld) "the PC's lines held" else "the PC's lines join"
            try {
                t.session("claude", 300)
                t.up()
                t.live("claude")
                r.windowBound("$w: the quiet live pane")
                val ms = staging(r)
                val over = writesUnderMotion(r, ms)
                t.held.holding = linesHeld
                val applied = r.notes("applied").size
                r.fire(CfwModes.EV_DOWNROLL)
                r.until("$w: the notch plays on RIGHT") { synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT] != null } }
                if (linesHeld) r.until("$w: RIGHT's report handled") { r.notes("applied").size > applied }
                t.output("claude", 340)
                r.settle("$w: after the capture")
                delay(2_000)
                r.done("$w: two seconds on")
                assertEquals(emptyList(), over.toList(), "$w: cache writes into the staging while the motion drew")
                r.assertOracle("$w: the capture during the notch")
                if (linesHeld) {
                    r.windowBound("$w: the frozen lines")
                    assertTrue(staging(r) === ms, "$w: LIVE's staging holds")
                    lists.notch(r, CfwModes.EV_DOWNROLL, "$w: the next notch on the frozen lines")
                }
                println("S4b a capture during the first notch up ($w; simulator, TmuxHistoryRowsShellTest): the title after: '${t.title()}', level ${r.onLoop { t.win.levelDepth() }}")
            } finally { r.onImage = null; t.close() }
        }
    }

    /** A notch the glasses take while the phone hears nothing of it yet: RIGHT's notifies of the fire — its report (field
     *  115, `FIRMWARE.md` §6.5) and its motion's bodies (field 114, §5.8) — are held, and the stock message, which the link
     *  carries after the report (§6.7 P2), is not yet handed in. [release] hands them over in the link's order: the
     *  reports, then the stock message, then the bodies. */
    private class Unheard(private val r: WindowListShellTest.Rig, private val eventId: Int) {
        private val held = ArrayList<Pair<Arm, ByteArray>>()
        private var holding = true
        init {
            r.t.onNotify = { a, p -> synchronized(held) { if (holding && kind(p) != null) { held += a to p; null } else p } }
            val now = r.vt.millis()
            for (a in Arm.entries) r.sim.conformanceInput(a, CfwModes.DEV_RING, eventId.toLong(), 0, now)
        }
        /** The fire's notifies and its stock message delivered atomically with the hold's end; the reports held. */
        fun release(): Int = synchronized(held) {
            holding = false
            val reports = held.filter { kind(it.second) == 115 }
            for ((a, p) in reports) r.t.deliver(a, p)
            r.t.ringStockForTest(BoundList.stockEvent(eventId)!!)
            for ((a, p) in held) if (kind(p) == 114) r.t.deliver(a, p)
            held.clear()
            reports.size
        }
        private fun kind(p: ByteArray): Int? = if (StartRig.sid(p) != SettingsMsg.SID) null else StartRig.body(p).let {
            if (DamageMsg.parseApplied(it) != null) 115 else if (DamageMsg.parseMotion(it) != null) 114 else null }
    }

    /** Cache writes into [ms]'s bytes while a motion of slot 0 draws on RIGHT, from now (the rig's image hook). */
    private fun writesUnderMotion(r: WindowListShellTest.Rig, ms: ListStaging): CopyOnWriteArrayList<String> {
        val range = ms.start until ms.end
        val over = CopyOnWriteArrayList<String>()
        r.onImage = { img ->
            if (r.cacheWrite(img) && r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT]?.drawing == true)
                ShipVectors.cacheWrites(img).filter { (o, d) -> o < range.last + 1 && o + d.size > range.first }.forEach { (o, d) -> over += "$o+${d.size}" }
        }
        return over
    }

    /** The open-motion pin with the capture handled on the loop BEFORE the fire's report: the glasses draw the first notch up
     *  from LIVE's staging and a newer capture lands while the fire's report, its stock message and the motion's bodies are
     *  still on their way ([Unheard]); the phone, which has not seen the notch, takes the capture at LIVE (a new model, busy), and only then do they arrive — a
     *  report for a list no longer in front, which the phone applies itself. Nothing is written into the staging's bytes while
     *  the motion draws; once it has ended the phone's picture is the lenses'; his place is one notch into the newer capture's
     *  past: one notch applied, not none and not two. */
    @Test
    fun aCaptureBeforeTheFiresReportDuringAnOpenMotion(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            r.windowBound("the quiet live pane")
            val ms = staging(r)
            val over = writesUnderMotion(r, ms)
            t.held.holding = true              // the PC's lines on their way: the notch's own outcome first
            val fire = Unheard(r, CfwModes.EV_DOWNROLL)
            r.until("the notch plays on RIGHT") { synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT] != null } }
            t.session("claude", 340)
            val to = assertNotNull(t.tmux.subscribed, "a pane subscribed")
            for (l in t.tmux.listeners) l.frame(to, t.tmux.panes.getValue("claude"))
            r.until("the newer capture taken at LIVE on the loop, the report still held") { r.onLoop { r.shell.windowFront() == null && t.win.title() == "claude" } }
            assertEquals(1, fire.release(), "the fire's report was held until the capture was taken")
            r.until("the report applied: in the history") { "· history" in t.title() }
            r.settle("after the report")
            delay(2_000)
            r.done("two seconds on")
            assertEquals(emptyList(), over.toList(), "cache writes into the staging while the motion drew")
            r.assertOracle("the capture before the fire's report")
            assertEquals("claude · history −5", t.title(), "his place: one notch into the newer capture's past")
        } finally { r.onImage = null; r.t.onNotify = null; t.close() }
    }

    /** The open-motion pin with the PC's lines joining on the loop BEFORE the fire's report: after the first notch up (the
     *  history on LIVE's staging, the PC's answer held) the glasses draw a second notch, and the answer is released while
     *  the fire's report and its stock message are still on their way ([Unheard]) — the history takes a model of its own (level 3, his place held at the first
     *  notch) — and only then does the report arrive, for a list no longer in front, which the phone applies itself. Nothing is
     *  written into LIVE's staging while the motion draws; the phone's picture is the lenses'; his place is two notches back:
     *  the second notch applied once. */
    @Test
    fun theJoinBeforeTheFiresReportDuringAnOpenMotion(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            r.windowBound("the quiet live pane")
            val ms = staging(r)
            t.held.holding = true
            lists.notch(r, CfwModes.EV_DOWNROLL, "the first notch up")
            assertEquals("claude · history −5", t.title())
            assertEquals(2, r.onLoop { t.win.levelDepth() }, "before the PC's lines: one level")
            val over = writesUnderMotion(r, ms)
            val fire = Unheard(r, CfwModes.EV_DOWNROLL)
            r.until("the second notch plays on RIGHT") { synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT] != null } }
            t.held.release()
            r.until("the PC's lines joined on the loop, the report still held") { r.onLoop { t.win.levelDepth() } == 3 }
            assertEquals("claude · history −5", t.title(), "his place across the join: the phone has not seen the second notch")
            assertEquals(1, fire.release(), "the fire's report was held until the join")
            r.until("the report applied") { t.title() != "claude · history −5" }
            r.settle("after the report")
            delay(2_000)
            r.done("two seconds on")
            assertEquals(emptyList(), over.toList(), "cache writes into LIVE's staging while the motion drew")
            r.assertOracle("the join before the fire's report")
            assertEquals("claude · history −10", t.title(), "his place: the second notch applied once")
        } finally { r.onImage = null; r.t.onNotify = null; t.close() }
    }

    /** A capture that lands while LIVE's staging is still being written (a pause in the output longer than the pace, then
     *  more): its window now shows a document of another model at the same level, so the staging goes at the next pump,
     *  while the pane is still busy — no piece of it is submitted after the drop, the record whose piece was in flight leaves
     *  the stage registry part-written, and once the pane is quiet again it is staged afresh, of the newer capture. */
    @Test
    fun aCaptureWhileLivesStagingIsWrittenEndsThatStaging(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            // the first piece of the staging's strip (a piece of 2,000 B or more) taken by RIGHT: the answers held from then,
            // so that piece stays in flight while the capture lands
            val hold = java.util.concurrent.atomic.AtomicBoolean(false)
            val held = CopyOnWriteArrayList<Pair<Arm, ByteArray>>()
            r.t.onNotify = { a, p -> synchronized(held) { if (hold.get()) { held += a to p; null } else p } }
            r.onImage = { img -> if (!hold.get()) r.shell.windowListBinding.staging?.let { s ->
                if (r.cacheWrite(img) && ShipVectors.cacheWrites(img).any { (o, d) -> d.size >= 2_000 && o < s.end && o + d.size > s.start }) hold.set(true) } }
            r.onLoop { r.shell.services.openWindow("tmux", "session:local:claude") }
            r.until("a piece of LIVE's strip taken, its answer held") { hold.get() }
            r.onImage = null
            val (ms, rec, after0) = r.onLoop {
                val c = assertNotNull(r.shell.stageCursor, "a record part-written")
                assertTrue(r.shell.stageInFlightRec === c.rec && r.shell.windowListBinding.records.any { it === c.rec }, "LIVE's record in flight")
                Triple(r.shell.windowListBinding.staging, c.rec, c.pieces.size - c.next - 1)
            }
            val key = rec.key.toString()
            assertTrue(after0 >= 2, "pieces after the one in flight: $after0")
            t.session("claude", 340)
            val to = assertNotNull(t.tmux.subscribed, "a pane subscribed")
            for (l in t.tmux.listeners) l.frame(to, t.tmux.panes.getValue("claude"))
            r.until("the newer capture taken at LIVE") { r.onLoop { r.shell.windowFront() == null && t.win.title() == "claude" } }
            synchronized(held) { hold.set(false); for ((a, p) in held) r.t.deliver(a, p) }   // atomic with the hold: no late answer is left out
            r.until("LIVE's staging dropped while the pane is busy", maxMs = 4_000) { r.onLoop { r.shell.windowListBinding.staging } !== ms }
            assertNotNull(t.doc().unbound(), "the pane still busy at the drop")
            r.settle("after the drop")
            val log = journalSince(r, "dropped")
            assertTrue(log.first().contains("another model"), "dropped for the document of another model: ${log.first()}")
            val after = log.drop(1).filter { it.startsWith("stage: $key") }
            assertEquals(emptyList(), after.filter { " piece " in it && "left the registry" !in it }, "no piece of the dropped staging after the drop")
            val left = after.firstOrNull { "left the registry after" in it }
            val (sent, of) = assertNotNull(left, "its write ends: $after").let { s -> Regex("after (\\d+) of (\\d+) piece").find(s)!!.destructured }
            assertTrue(sent.toInt() < of.toInt(), "part-written: $left")
            assertTrue(r.onLoop { r.shell.stage.records[rec.key] !== rec }, "its record left the stage registry")
            delay(5_000)
            r.windowBound("quiet again: staged afresh")
            val ms2 = staging(r)
            assertTrue(ms2 !== ms, "a staging of its own")
            assertEquals(r.onLoop { t.doc().lineCount() }, ms2.total, "of the newer capture's lines")
            assertTrue(r.notes("liststage").last { it.startsWith("staged") }.let { "tmux level 2" in it }, "LIVE's key")
        } finally { r.onImage = null; r.t.onNotify = null; t.close() }
    }

    /** The journal's `liststage` and `stage` notes in their order ("kind: detail"), from the last `liststage` note that
     *  starts with [from]. */
    private fun journalSince(r: WindowListShellTest.Rig, from: String): List<String> {
        val all = java.nio.file.Files.readAllLines(r.journal).mapNotNull { l ->
            listOf("liststage", "stage").firstOrNull { "\"ev\":\"note\",\"kind\":\"$it\"" in l }?.let { k -> "$k: " + l.substringAfter("\"detail\":\"").substringBefore("\"") }
        }
        val i = all.indexOfLast { it.startsWith("liststage: $from") }
        assertTrue(i >= 0, "a liststage note starting '$from': ${all.takeLast(6)}")
        return all.drop(i)
    }

    /** A busy pane at ladder stage 6 stays the document, unbound, the phone's: a capture that adds two lines at its end costs
     *  at most 700 B in its first flush. The simulator measured 621 B for it against the canvas's 221 B (the form below stage
     *  6, [belowStage6TheLivePanesBytesAreAsTheyWere]): the difference is the body repainted whole, where the canvas's repaint
     *  finds the shift. Printed: the flush, and the first notch up once quiet (simulator, measured, the rig's face, 352). */
    @Test
    fun aBusyPanesCaptureAtStage6CostsAtMost700B(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            t.output("claude", 301)            // busy from here
            r.settle("busy")
            delay(1_000)
            r.done("busy")
            val at = r.right.size
            t.output("claude", 303)            // two lines more at the end
            r.settle("two lines more")
            delay(1_000)
            r.done("two lines more")
            val flush = r.right.drop(at).map { it.size }
            assertNotNull(t.doc().unbound(), "a busy pane: the document, unbound")
            delay(6_000)
            r.windowBound("quiet, bound")
            val a2 = r.right.size
            r.fire(CfwModes.EV_DOWNROLL)
            r.until("the first notch up") { "· history" in t.title() }
            r.settle("the first notch up")
            val n = r.right.drop(a2).map { it.size }
            println("S4b a busy pane's capture of two lines at stage 6 (simulator, measured, TmuxHistoryRowsShellTest): first flush " +
                "${flush.firstOrNull()} B of ${flush.sum()} B in ${flush.size} image(s) $flush; quiet, the first notch up ${n.firstOrNull()} B " +
                "of ${n.sum()} B in ${n.size} image(s); the body ${r.onLoop { r.shell.services.docContentHeight() }} px less its pads, line ${t.doc().lineHeight} px")
            assertTrue((flush.firstOrNull() ?: 0) in 1..700, "the document's first flush ${flush.firstOrNull()} B: at most 700 B")
        } finally { t.close() }
    }

    /** The session ends and another starts over the same shell. */
    private suspend fun newSession(r: WindowListShellTest.Rig) {
        val clears = r.shell.stageClears
        r.shell.stop(); r.shell.start()
        r.until("a new session") { r.shell.stageClears > clears && r.t.state.value.effects }
    }

    /** Where bound lists end during a session (the next one starts at ladder stage 5), the live pane follows at its next
     *  render: the canvas, keeping nothing of the document — no list in front, nothing bound or staged — and its first notch
     *  up is the canvas's (a history of its own, level 3 once the PC's lines join). Back at stage 6 over the same capture,
     *  LIVE is a document of a fresh model: nothing of the first one kept. */
    @Test
    fun whereBoundListsEndTheLivePaneIsTheCanvasAtItsNextRender(): Unit = virtualTest {
        val t = TmuxRig(6)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            r.windowBound("the quiet live pane")
            val live = t.doc()
            r.t.ladderRecordForTest { it.copy(stage = 5) }
            newSession(r)
            r.done("the stage-5 session")
            assertFalse(r.onLoop { r.shell.services.boundListsInForce() }, "stage 5: no bound lists")
            val notes0 = r.notes("liststage").size
            assertTrue(r.onLoop { t.win.view() } is WindowView.CanvasView, "the canvas at the next render")
            assertEquals("claude", t.title())
            assertNull(r.onLoop { r.shell.windowFront() }, "no list in front")
            assertNull(r.onLoop { r.shell.windowBoundForTest().first }, "nothing bound")
            r.fire(CfwModes.EV_DOWNROLL)
            r.until("in the history, the PC's lines joined") { r.onLoop { "· history" in t.win.title() && t.win.levelDepth() == 3 } }
            r.done("the first notch up")
            assertTrue(t.doc().model !== live.model, "the history's own model, not LIVE's")
            assertNull(r.onLoop { r.shell.windowBoundForTest().first }, "nothing bound in the history")
            assertEquals(emptyList(), t.stagedSince(notes0), "nothing staged")
            r.shell.postGesture(wm.damage.core.wire.EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("LIVE again") { t.title() == "claude" }
            r.done("LIVE again")
            r.t.ladderRecordForTest { it.copy(stage = 6) }
            newSession(r)
            r.windowBound("stage 6 again: the quiet live pane")
            assertTrue(t.doc().model !== live.model, "a fresh document: nothing of the first one kept")
        } finally { t.close() }
    }

    /** Where bound lists begin during a session (the next one starts at ladder stage 6), the live pane follows at its next
     *  render: a document of its own model (LIVE's key, level 2), bound while quiet, its first notch up the glasses' on
     *  LIVE's staging. */
    @Test
    fun whereBoundListsBeginTheLivePaneIsADocumentAtItsNextRender(): Unit = virtualTest {
        val t = TmuxRig(5)
        val r = t.r
        try {
            t.session("claude", 300)
            t.up()
            t.live("claude")
            assertFalse(r.onLoop { r.shell.services.boundListsInForce() }, "stage 5: no bound lists")
            assertTrue(r.onLoop { t.win.view() } is WindowView.CanvasView, "stage 5: the canvas")
            r.t.ladderRecordForTest { it.copy(stage = 6) }
            newSession(r)
            assertTrue(r.onLoop { r.shell.services.boundListsInForce() }, "stage 6: bound lists")
            r.windowBound("the quiet live pane at stage 6")
            val ms = staging(r)
            assertEquals(r.onLoop { t.doc().lineCount() }, ms.total, "every line counted")
            assertTrue(r.notes("liststage").last { it.startsWith("staged") }.let { "tmux level 2" in it }, "LIVE's own key")
            t.held.holding = true
            lists.notch(r, CfwModes.EV_DOWNROLL, "the first notch up")
            assertEquals("claude · history −5", t.title())
            assertTrue(staging(r) === ms, "LIVE's staging holds")
        } finally { t.close() }
    }

    /** Below ladder stage 6 Tmux's live pane is the canvas it was, in every byte: at stages 4 and 5, the pane opened and
     *  left quiet, a busy pane's two captures, quiet again, and the first notch up into the history with the PC's lines'
     *  join — both lenses' images in each, digested — against the digests this test printed on the tree before the live
     *  pane could be a document. Printed: the busy capture's first flush (simulator, measured, the rig's face, 352). */
    @Test
    fun belowStage6TheLivePanesBytesAreAsTheyWere(): Unit = virtualTest {
        val got = LinkedHashMap<String, Long>()
        val out = ArrayList<String>()
        for (stage in listOf(4, 5)) {
            val t = TmuxRig(stage)
            val r = t.r
            try {
                t.session("claude", 300)
                t.up()
                var at = r.right.size
                var atLeft = r.left.size
                fun digest(what: String) {
                    val crc = java.util.zip.CRC32()
                    val right = r.right.drop(at)
                    val left = r.left.drop(atLeft)
                    for (i in right) crc.update(i)
                    crc.update("left".toByteArray())
                    for (i in left) crc.update(i)
                    got["s$stage-$what"] = crc.value
                    out += "stage $stage $what: ${right.size} + ${left.size} images, ${right.sumOf { it.size }} + ${left.sumOf { it.size }} B"
                    at = r.right.size; atLeft = r.left.size
                }
                t.live("claude")
                delay(6_000)
                r.done("stage $stage: quiet")
                digest("quiet")
                t.output("claude", 301)
                r.settle("stage $stage: busy")
                delay(1_000)
                r.done("stage $stage: busy")
                digest("busy")
                t.output("claude", 303)            // two lines more at the end
                r.settle("stage $stage: two lines more")
                delay(1_000)
                r.done("stage $stage: two lines more")
                r.right.drop(at).map { it.size }.let { out += "stage $stage, the two lines' first flush: ${it.firstOrNull()} B of ${it.sum()} B in ${it.size} image(s)" }
                digest("two-lines")
                delay(6_000)
                r.done("stage $stage: quiet again")
                digest("quiet-again")
                r.fire(CfwModes.EV_DOWNROLL)
                r.until("stage $stage: in the history, the PC's lines joined") { r.onLoop { "· history" in t.win.title() && t.win.levelDepth() == 3 } }
                r.done("stage $stage: the first notch up")
                digest("notch")
            } finally { t.close() }
        }
        println("S4b below stage 6, the live pane (simulator, measured, TmuxHistoryRowsShellTest):\n  " + out.joinToString("\n  ") +
            "\n  digests: " + got.entries.joinToString(", ") { "\"${it.key}\" to 0x${it.value.toString(16)}L" })
        assertEquals(LIVE_DIGESTS, got)
    }
}
