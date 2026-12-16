package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.gfx.Level
import wm.damage.core.motion.DocShape
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.DocModel
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowView
import wm.damage.core.shell.composeContent
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes

/**
 * Stage S2a (`FIRMWARE.md` §7.11 "A document", §8.9 "A document on text rows"): a window's scrolled document staged on
 * text rows and bound on the glasses at ladder stage 6 by the real shell, end to end in the firmware model
 * ([WindowListShellTest]'s rig on a bit-12 build), with a Reader-shaped document: 30-px lines, 5 lines a notch, height 352.
 * Context for the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device.
 */
class DocumentRowsShellTest {
    private val lists = WindowListShellTest()

    /** A document of [n] lines of prose at Reader's line and notch, drawn through the shell's cached text; [figures] the
     *  lines it draws as a picture (a figure's strips); [accel] Reader's `Accel` row. */
    internal class DocWin(val n: Int, private val figures: Set<Int> = emptySet(), @Volatile var accel: Boolean = false,
                          private val step: Int = 5, private val lineH: Int = 30, private val face: FontSpec = FontSpec(Face.SYSTEM, 18),
                          private val prose: List<String> = ASCII) : DamageWindow("doc", "Book", IconKind.FILES) {
        lateinit var tx: TextRasterizer
        val model = DocModel()
        override fun view(): WindowView = WindowView.DocView(model, { n }, lineH, { g, i, r -> paint(g, i, r) }, {}, { step }, { accel },
            picture = { it in figures }, local = true)
        private fun paint(g: Gray8, i: Int, r: Rect) {
            if (i in figures) { for (y in r.y until r.bottom) for (x in r.x until r.x + 120) g[x, y] = ((x * 5 + y * 3) % 15 + 1) * 17; return }
            // as Reader paints a line: the baseline from the face's metrics, centred in the line's box
            val off = ((r.h - tx.metrics(face).let { it.ascent + it.descent }) / 2).coerceAtLeast(0)
            tx.draw(g, r.x + 16, r.y + off, "${prose[i % prose.size]} $i", face, Level.BODY)
        }
        override fun summary() = Summary("book")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    private fun rig(win: DocWin, text: TextRasterizer = CodeFace(), tweak: (ShellSettings) -> ShellSettings = { it }) =
        WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = text, extra = listOf(win), tweak = tweak).also { r -> win.tx = r.ct }

    private fun staging(r: WindowListShellTest.Rig): ListStaging = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })

    /** Pins 1–3: at stage 6 the document in front is staged on text rows — a window of 64 lines, count 64 − 8 + 1, no band —
     *  and bound as list 1 in slot 0, entries 3–5 with steps +5 and −5; a notch down and up is fired and drawn by the
     *  glasses' model, adopted at its step (P3) and COMMITted, its END the window's own paint (belief equals both lenses,
     *  nothing drawn over the motion). Then END against the phone's own paint at every cursor of the staged window, both
     *  ways. The first flush of a notch bound and unbound (`Accel` on) is printed: simulator bytes. */
    @Test
    fun aDocumentIsBoundOnTextRowsAndItsNotchesAreDrawnByTheGlasses_S2a(): Unit = virtualTest {
        val win = DocWin(200)
        val r = rig(win)
        try {
            r.up()
            val main = assertNotNull(r.onLoop { r.shell.mainBinding.staging })
            r.open("doc")
            r.windowBound("Book")
            val ms = staging(r)
            val note = r.notes("liststage").last { it.startsWith("staged") }
            assertEquals(DocShape(30, 8, 5), ms.docShape, "a document's staging: $note")
            assertNotNull(ms.textRows, "on text rows: $note")
            val w = assertNotNull(ms.window)
            assertEquals(64 to 57, w.size to ms.count, "a window of 64 lines, 57 top lines")
            assertTrue(ms.start >= main.end, "above Main's staging: ${main.end} <= ${ms.start}")
            for (a in Arm.entries) assertEquals(listOf(3, 4, 5), r.entriesOn(a, 1), "$a holds entries 3–5")
            val l = r.list()
            assertEquals(5 to -5, l.entryFor(CfwModes.EV_UPROLL)!!.step to l.entryFor(CfwModes.EV_DOWNROLL)!!.step, "its entries step 5 lines")
            println("S2a staged: $note; Main ${main.start}..${main.end}, the document ${ms.start}..${ms.end} (${ms.bytes} B) of the region ${r.onLoop { r.shell.mainRegionForTest() }}")
            val at = r.right.size
            lists.notch(r, CfwModes.EV_UPROLL, "a notch down")
            val bound = r.right.drop(at).map { it.size }
            assertEquals(5, r.onLoop { win.model.topLine }, "the top line moved 5")
            lists.notch(r, CfwModes.EV_UPROLL, "a second notch down")
            lists.notch(r, CfwModes.EV_DOWNROLL, "a notch up")
            assertEquals(5, r.onLoop { win.model.topLine })
            assertTrue(r.onLoop { r.shell.mainBinding.staging } === main, "Main's staging untouched")

            // END at every cursor of the staged window, both ways, on the phone's own composed paint at the moved top line
            val d = ms.listD                                     // the window's plane: the left lens at x − d, the right at x + d
            var worst = 0L
            val (checked, bad) = r.onLoop {
                val was = win.model.topLine
                val out = ArrayList<String>()
                var n = 0
                for (c in 0 until ms.count) for (step in listOf(5, -5)) {
                    val cp = c + step
                    if (cp !in 0 until ms.count) continue
                    val pan = ms.pan(ListStaging.WHOLE, step)
                    val p = assertNotNull(ms.params(pan, cp))
                    win.model.topLine = w.rowAt(cp)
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
                    n++
                }
                win.model.topLine = was
                r.shell.composeContent()
                n to out
            }
            assertEquals(emptyList(), bad, "px where END is not the window's own paint")
            assertEquals(2 * (ms.count - 5), checked, "every cursor, both ways")
            r.settle("after the walk")

            // the same notch drawn by the phone: Accel on leaves the document unbound, said
            r.onLoop { win.accel = true; r.shell.composeContent() }
            r.until("the document unbound with Accel on") { r.onLoop { r.shell.windowBoundForTest().first == null } }
            assertTrue(r.notes("liststage").any { "scroll acceleration is on" in it }, "said: ${r.notes("liststage").takeLast(3)}")
            r.settle("unbound")
            val at2 = r.right.size
            r.fire(CfwModes.EV_UPROLL)
            r.until("the phone's notch") { r.onLoop { win.model.topLine } != 5 }
            r.settle("after the phone's notch")
            val phone = r.right.drop(at2).map { it.size }
            println("S2a step budget (simulator, the DSL's calculator, DocumentRowsShellTest): C at most ${"%,d".format(worst)} u over every cursor, of ${"%,d".format(ListStaging.BUDGET_PCT * wm.damage.core.motion.Motion.BUDGET_CAP / 100)} u allowed")
            println("S2a first flush at 352 (simulator, measured, DocumentRowsShellTest): bound ${bound.firstOrNull()} B of ${bound.sum()} B in ${bound.size} image(s) $bound; " +
                "the phone's (Accel on) ${phone.firstOrNull()} B of ${phone.sum()} B in ${phone.size} image(s) $phone")
        } finally { r.close() }
    }

    /** Pin 4: a notch of 5 from a top line fewer than 5 from the last one LIST counts is the staged edge — the glasses draw
     *  nothing, and the phone draws that notch, its own step moving only the lines that are left (30 → 32 of 40 lines). */
    @Test
    fun theLastPartialNotchIsTheEdgeAndThePhones_S2a(): Unit = virtualTest {
        val win = DocWin(40).also { it.model.topLine = 30 }
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            r.windowBound("Book")
            val ms = staging(r)
            assertEquals(40 to 33, ms.window!!.size to ms.count, "the whole document, 33 top lines")
            assertEquals(30, r.row())
            val drew = r.onLoop { r.shell.windowListBinding.staging }
            r.fire(CfwModes.EV_UPROLL)
            r.until("the phone moved the lines left") { r.onLoop { win.model.topLine } == 32 }
            r.settle("after the edge")
            for (a in Arm.entries) assertNull(synchronized(r.sim) { r.sim.motionForTest(a).slots[ListStaging.SLOT] }, "$a drew nothing in slot 0")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === drew, "the staging stands")
            r.assertOracle("the phone's last partial notch")
        } finally { r.close() }
    }

    /** Pin 5: the window moves (the rebase) as the top line nears its inner end; no cache write meets the staging's bytes
     *  while a motion of slot 0 is drawing on RIGHT — the lines it loses are retired records inside the motion's read
     *  interval — and the notches after the move are drawn by the glasses again. */
    @Test
    fun aRebaseWritesOverRetiredLinesOnlyOnceNoMotionDraws_S2a(): Unit = virtualTest {
        val win = DocWin(200)
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            r.windowBound("Book")
            val ms = staging(r)
            val first = ms.window!!.first
            val range = ms.start until ms.end
            val over = java.util.concurrent.CopyOnWriteArrayList<String>()
            r.onImage = { img ->
                if (r.cacheWrite(img) && r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT]?.drawing == true)
                    ShipVectors.cacheWrites(img).filter { (o, d) -> o < range.last + 1 && o + d.size > range.first }.forEach { (o, d) -> over += "$o+${d.size}" }
            }
            var k = 0
            while (r.row() + 5 < ms.count - 13) { r.windowBound("before notch $k"); lists.notch(r, CfwModes.EV_UPROLL, "notch $k"); k++ }
            // the notch that brings the top line within 12 of the window's inner end: the window moves after it
            r.windowBound("before the moving notch")
            val row0 = r.onLoop { win.model.topLine }
            r.fire(CfwModes.EV_UPROLL)
            r.until("the window moved") { r.onLoop { ms.window!!.first } != first }
            r.settle("after the move")
            assertEquals(row0 + 5, r.onLoop { win.model.topLine }, "the moving notch went 5 lines")
            r.assertOracle("the notch that moved the window")
            assertTrue(r.notes("liststage").any { it.startsWith("window moved") }, "said: ${r.notes("liststage").takeLast(4)}")
            r.windowBound("after the move")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch after the move")
            assertEquals(emptyList(), over.toList(), "cache writes into the staging while a motion drew")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "the same staging, moved")
        } finally { r.onImage = null; r.close() }
    }

    /** A figure ends the staged lines: the window holds text lines only; with the figure in view nothing is offered. */
    @Test
    fun aFigureEndsTheStagedLines_S2a(): Unit = virtualTest {
        val win = DocWin(200, figures = (100 until 110).toSet()).also { it.model.topLine = 80 }
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            r.windowBound("Book")
            val w = staging(r).window!!
            assertTrue((0 until w.size).all { w.rowOf(it) < 100 }, "every staged line before the figure: ${w.first}..${w.first + w.size}")
            assertEquals(100, w.first + w.size, "the window runs up to the figure")
            r.onLoop { win.model.topLine = 95; r.shell.composeContent() }
            r.until("unbound with the figure in view") { r.onLoop { r.shell.windowBoundForTest().first == null } }
        } finally { r.close() }
    }

    /** Characters past Latin-1 by the built form (a PIECE in the record's room): a page of prose with curly quotes and dashes
     *  staged in Main's real face beside the same prose in ASCII — both bound, END the phone's paint on each lens (a PIECE's
     *  faint pixels below level 1 included), a notch drawn by the glasses with nothing drawn over it; the bytes printed
     *  (simulator, measured). */
    @Test
    fun prosePastLatin1IsStagedWithPieces_S2a(): Unit = virtualTest {
        val bytes = HashMap<String, String>()
        for ((name, prose) in listOf("ascii" to ASCII, "curly" to CURLY)) {
            val win = DocWin(200, prose = prose)
            val r = rig(win, text = ClearSansText)
            try {
                r.up()
                r.open("doc")
                r.windowBound("Book ($name)")
                val ms = staging(r)
                bytes[name] = "${ms.bytes} B, ${r.notes("liststage").last { it.startsWith("staged") }}"
                r.settle("$name at rest")
                // END at one cursor against the phone's own paint, each lens: a PIECE's faint pixels (raw below level 1) too
                val endOff = r.onLoop {
                    val pan = ms.pan(ListStaging.WHOLE, 5); val p = ms.params(pan, 5)!!
                    val was = win.model.topLine
                    win.model.topLine = ms.window!!.rowAt(5); r.shell.composeContent()
                    val screen = r.shell.comp.composed; val d = ms.listD
                    val shape = ms.docShape!!; val b = shape.body(ms.layout)
                    val st = (0 until shape.visible).map { i -> ms.window!!.slotOf(5 + i)?.let { ms.stagedRowIs(it, screen, b.x, b.y + i * shape.lineH) } }
                    val outs = listOf(true, false).map { left ->
                        val dx = if (left) -d else d
                        val truth = Gray8(screen.w, screen.h).also { o -> for (y in 0 until o.h) for (x in 0 until o.w) if (x - dx in 0 until o.w) o[x, y] = screen[x - dx, y] }
                        val end = truth.copy().also { ms.paintEnd(pan, p, left, it) }
                        val diffs = pan.areas(left).flatMap { a -> (a.y until a.bottom).flatMap { y -> (a.x until a.right).filter { x -> end[x, y] != truth[x, y] }.map { x -> "($x,$y ${truth[x, y]}>${end[x, y]})" } } }
                        diffs.take(6)
                    }
                    win.model.topLine = was; r.shell.composeContent()
                    st to outs
                }
                assertTrue(endOff.first.all { it == true }, "$name: the staged lines are the phone's paint: ${endOff.first}")
                assertEquals(listOf(emptyList<String>(), emptyList()), endOff.second, "$name: END is the phone's paint, LEFT and RIGHT")
                val at = r.right.size
                lists.notch(r, CfwModes.EV_UPROLL, "a notch ($name)")
                bytes[name] += "; the notch's images on RIGHT ${r.right.drop(at).map { it.size }}"
            } finally { r.close() }
        }
        println("S2a prose at 352 in Clear Sans (simulator, measured): ASCII ${bytes["ascii"]}; past Latin-1 ${bytes["curly"]}")
    }

    companion object {
        val ASCII = listOf("It was a bright cold day in April,", "and the clocks were striking thirteen.", "Winston Smith, his chin nuzzled",
            "into his breast in an effort to escape", "the vile wind, slipped quickly through", "the glass doors of Victory Mansions,",
            "though not quickly enough to prevent", "a swirl of gritty dust from entering")
        val CURLY = listOf("“It was a bright cold day” — April,", "and the clocks were striking thirteen…", "Winston Smith’s chin nuzzled",
            "into his breast – an effort to escape", "the vile wind; he slipped quickly through", "the glass doors of ‘Victory Mansions’,",
            "though not quickly enough to prevent", "a swirl of gritty dust from entering")
    }
}
