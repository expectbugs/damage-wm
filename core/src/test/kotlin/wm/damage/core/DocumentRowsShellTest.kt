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
import wm.damage.core.motion.ScrollEffects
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
     *  lines it draws as a picture (a figure's strips); [accel] Reader's `Accel` row; [local] and [why] its `DocView`'s
     *  `local` and `unbound`; [titleNow] its title, or [paged]: one that names the page of the top line, as Reader's. */
    internal class DocWin(@Volatile var n: Int, private val figures: Set<Int> = emptySet(), @Volatile var accel: Boolean = false,
                          private val step: Int = 5, private val lineH: Int = 30, private val face: FontSpec = FontSpec(Face.SYSTEM, 18),
                          private val prose: List<String> = ASCII, private val paged: Boolean = false) : DamageWindow("doc", "Book", IconKind.FILES) {
        lateinit var tx: TextRasterizer
        /** Its lines' model: a fresh one is another document of the window and level (every way into one makes one). */
        @Volatile var model = DocModel()
        /** Lines whose words changed since the document was opened (a status line, a number). */
        @Volatile var changed: Map<Int, String> = emptyMap()
        @Volatile var local = true
        @Volatile var why: String? = null
        @Volatile var titleNow = ""
        override fun title() = if (paged) "p.${model.topLine / 5}" else titleNow
        override fun view(): WindowView = WindowView.DocView(model, { n }, lineH, { g, i, r -> paint(g, i, r) }, {}, { step }, { accel },
            picture = { it in figures }, local = local, unbound = { why })
        private fun paint(g: Gray8, i: Int, r: Rect) {
            if (i in figures) { for (y in r.y until r.bottom) for (x in r.x until r.x + 120) g[x, y] = ((x * 5 + y * 3) % 15 + 1) * 17; return }
            // as Reader paints a line: the baseline from the face's metrics, centred in the line's box
            val off = ((r.h - tx.metrics(face).let { it.ascent + it.descent }) / 2).coerceAtLeast(0)
            tx.draw(g, r.x + 16, r.y + off, changed[i] ?: "${prose[i % prose.size]} $i", face, Level.BODY)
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

    /** A figure ends the staged lines: the window holds text lines only; with the figure in view nothing is offered, and
     *  the staging stands — the same model, its own lines, unbound for now (Reader's figure frame): back off the figure it is
     *  bound again on the same staging. A document of another model at the same level with its figure in view (another file
     *  opened, no list in front) is no longer the staged one's lines: the staging goes. */
    @Test
    fun aFigureEndsTheStagedLines_S2a(): Unit = virtualTest {
        val win = DocWin(200, figures = (100 until 110).toSet()).also { it.model.topLine = 80 }
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            r.windowBound("Book")
            val ms = staging(r)
            val w = ms.window!!
            assertTrue((0 until w.size).all { w.rowOf(it) < 100 }, "every staged line before the figure: ${w.first}..${w.first + w.size}")
            assertEquals(100, w.first + w.size, "the window runs up to the figure")
            r.onLoop { win.model.topLine = 95; r.shell.composeContent() }
            r.until("unbound with the figure in view") { r.onLoop { r.shell.windowBoundForTest().first == null } }
            r.done("the figure in view")
            assertTrue(staging(r) === ms, "the same model with its figure in view keeps its staging")
            r.onLoop { win.model.topLine = 80; r.shell.composeContent() }
            r.windowBound("off the figure")
            assertTrue(staging(r) === ms, "bound again on the same staging")
            r.onLoop { win.model = DocModel().also { it.topLine = 95 }; r.shell.composeContent() }
            r.until("another model with its figure in view: the staging goes") { r.onLoop { r.shell.windowListBinding.staging } == null }
            assertTrue(r.notes("liststage").last { it.startsWith("dropped") }.contains("another model"), "said: ${r.notes("liststage").takeLast(2)}")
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

    /** One notch fired on both lenses and drawn by whichever holds it — the glasses where the document is bound and the
     *  notch stays inside its staged lines, else the phone — then every lane done; true where the glasses drew it (a
     *  COMMIT of its S on RIGHT). */
    private suspend fun notchAny(r: WindowListShellTest.Rig, win: DocWin, eventId: Int, what: String): Boolean {
        r.done("$what: before")
        val top0 = r.onLoop { win.model.topLine }
        val at = r.right.size
        val s = r.fire(eventId)
        r.until("$what: the top line moved from $top0") { r.onLoop { win.model.topLine } != top0 }
        delay(1_500)
        r.done("$what: after")
        return r.since(at).any { ss -> ss.any { r.isCommit(it, s) } }
    }

    /** The window keeps the size it was asked at: a short run of text between two figures stages a window of its own
     *  lines, and the run after it a window of 64 again (`FIRMWARE.md` §8.9 "A document on text rows": a run that holds
     *  another size is a new staging). At 352 a Reader-shaped book passes a 10-line run (shorter than the visible lines +
     *  a notch: not staged) and a 24-line run between figures (the top line stands in each), then scrolls on in a long
     *  run: the notches the glasses draw there and the window's moves (the rebase's writes) are those of a session opened
     *  in that long run, which never met the short runs. */
    @Test
    fun aShortRunBetweenFiguresDoesNotShrinkTheWindowsAfterIt_S2a(): Unit = virtualTest {
        // text 0..99, a figure 100..103, a 10-line run 104..113, a figure 114..117, a 24-line run 118..141, a figure
        // 142..145, text to the end: from top line 60, 5 a notch, the top line stands at 105 (the 10-line run), at 120,
        // 125 and 130 (the 24-line run), then at 150 in the long run
        val figures = ((100 until 104) + (114 until 118) + (142 until 146)).toSet()
        val long = 150
        suspend fun inLongRun(r: WindowListShellTest.Rig, win: DocWin, what: String): Triple<Int, List<Boolean>, List<String>> {
            r.windowBound("$what: bound in the long run")
            val w = staging(r).window!!
            val moves0 = r.notes("liststage").size
            val drew = (0 until 12).map { k -> notchAny(r, win, CfwModes.EV_UPROLL, "$what: notch $k in the long run") }
            val moves = r.notes("liststage").drop(moves0).filter { it.startsWith("window moved") }.map { it.substringBefore("; offered") }
            return Triple(w.size, drew, moves)
        }
        val tops = ArrayList<Int>()
        val sizes = ArrayList<Int>()
        val passed = DocWin(400, figures).also { it.model.topLine = 60 }.let { win ->
            val r = rig(win)
            try {
                r.up()
                r.open("doc")
                r.windowBound("Book in its first run")
                while (r.onLoop { win.model.topLine } < long) {
                    notchAny(r, win, CfwModes.EV_UPROLL, "towards the long run from ${r.onLoop { win.model.topLine }}")
                    tops += r.onLoop { win.model.topLine }
                    r.onLoop { r.shell.windowListBinding.staging?.window?.size }?.let { if (sizes.lastOrNull() != it) sizes += it }
                }
                assertEquals(long, r.onLoop { win.model.topLine }, "the top line at the long run's notch")
                inLongRun(r, win, "after the short runs")
            } finally { r.close() }
        }
        val fresh = DocWin(400, figures).also { it.model.topLine = long }.let { win ->
            val r = rig(win)
            try {
                r.up()
                r.open("doc")
                inLongRun(r, win, "opened in the long run")
            } finally { r.close() }
        }
        println("S2a short runs (simulator, DocumentRowsShellTest): top lines $tops, windows staged $sizes; in the long run " +
            "after them ${passed.first} lines, ${passed.second.count { it }} of ${passed.second.size} notches the glasses', ${passed.third.size} move(s); " +
            "opened there ${fresh.first} lines, ${fresh.second.count { it }} of ${fresh.second.size}, ${fresh.third.size} move(s)")
        assertEquals(fresh, passed, "the long run's window, the notches the glasses drew and the window's moves, after the short runs and opened there")
        assertTrue(105 in tops && 120 in tops && 130 in tops, "the top line stood in both short runs: $tops")
        assertEquals(listOf(64, 24, 64), sizes, "a window of the 24-line run's own size, none for the 10-line run, then 64 again")
        assertTrue(fresh.second.all { it } && fresh.third.isNotEmpty(), "in a session opened in the long run every notch is the glasses' and the window moves: $fresh")
    }

    /** A document whose top line has no window round it (a figure in view) is no list in front: Reader opened at a figure
     *  at stage 6, the wheel's block is placed again (one more window: a cell more) while the figure stays in view, and
     *  the document is bound once the figure leaves it. */
    @Test
    fun aDocumentAtAFigureIsNoListFrontAndTheWheelsBlockIsPlaced_S2a(): Unit = virtualTest {
        val win = DocWin(200, figures = (100 until 110).toSet()).also { it.model.topLine = 95 }
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            val base0 = assertNotNull(r.onLoop { r.shell.wheelBlockForTest() }, "the wheel's block placed at the start").base
            r.onLoop { r.shell.register(WindowListShellTest.Win("w9", "W9")) }
            r.until("the wheel's block placed again with the figure in view") { r.onLoop { r.shell.wheelBlockForTest()?.base?.let { it < base0 } == true } }
            r.done("the block placed")
            assertNull(r.onLoop { r.shell.windowFront() }, "a figure in view: no list in front")
            assertEquals(95, r.onLoop { win.model.topLine }, "the figure still in view")
            assertNull(r.onLoop { r.shell.windowListBinding.staging }, "nothing staged for the document at the figure")
            r.onLoop { win.model.topLine = 110; r.shell.composeContent() }
            r.windowBound("past the figure")
            assertEquals(64, staging(r).window!!.size)
        } finally { r.close() }
    }

    /** A run of text shorter than the visible lines + one notch holds no notch the glasses could draw: at 8 lines shown
     *  and 5 a notch, with the top line standing in each of four runs of 9, 10, 11 and 12 lines between figures, no list
     *  is in front and nothing is staged, the wheel's block is placed while it stands there (one more window: a cell
     *  more), and the long run after them is staged once (`FIRMWARE.md` §8.9 "A document on text rows"). */
    @Test
    fun runsShorterThanALinesAndANotchAreNotStaged_S2b(): Unit = virtualTest {
        // text 0..59, then two figure lines before each run of 9, 10, 11 and 12 lines, two more, then text to the end
        var at = 60
        val runs = ArrayList<IntRange>()
        val figures = HashSet<Int>()
        for (len in 9..12) { figures += at; figures += at + 1; runs += (at + 2) until (at + 2 + len); at += 2 + len }
        figures += at; figures += at + 1
        val long = at + 2
        val win = DocWin(400, figures).also { it.model.topLine = runs[0].first }
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            val base0 = assertNotNull(r.onLoop { r.shell.wheelBlockForTest() }, "the wheel's block placed at the start").base
            r.onLoop { r.shell.register(WindowListShellTest.Win("w9", "W9")) }
            r.until("the wheel's block placed again with the top line in the 9-line run") { r.onLoop { r.shell.wheelBlockForTest()?.base?.let { it < base0 } == true } }
            r.done("the block placed")
            for (run in runs) {
                r.onLoop { win.model.topLine = run.first; r.shell.composeContent() }
                r.done("the top line in the ${run.count()}-line run")
                assertNull(r.onLoop { r.shell.windowFront() }, "${run.count()}-line run: no list in front")
                assertNull(r.onLoop { r.shell.windowListBinding.staging }, "${run.count()}-line run: nothing staged")
            }
            r.onLoop { win.model.topLine = long; r.shell.composeContent() }
            r.windowBound("the long run")
            r.done("the long run staged")
            val staged = r.notes("liststage").filter { it.startsWith("staged") }
            assertEquals(64, staging(r).window!!.size, "a window of 64 in the long run")
            assertEquals(1, staged.size, "staged once, in the long run: $staged")
        } finally { r.close() }
    }

    /** A document that changes while it is bound is staged again before the next notch draws (`FIRMWARE.md` §8.9): a
     *  line in view whose words change (a status line, a number) is found by the compose compare and written in place in
     *  the same staging; a document that grows (a file's next chunk) is a new staging of its new length. After each, the
     *  next notch is the glasses' — adopted, COMMITted, belief equal to both lenses — and the phone draws nothing in the
     *  rows' area from its COMMIT on ([WindowListShellTest.notch]). */
    @Test
    fun aChangedDocumentIsStagedAgainBeforeTheNextNotch_S2b(): Unit = virtualTest {
        val win = DocWin(200)
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            r.windowBound("Book")
            val ms = staging(r)
            lists.notch(r, CfwModes.EV_UPROLL, "a notch before the change")
            // a line in view changes its words (the top line is 5: line 7 is the third shown)
            fun restaged() = r.notes("liststage").count { it.startsWith("row ") && "re-staged" in it }
            val restaged0 = restaged()
            r.onLoop { win.changed = mapOf(7 to "the numbers changed: 42 % of 1.4 GB, 3 peers"); r.shell.composeContent() }
            // within P9's pace (one row's write a 5 s), not at the round-robin's turn for that line (one line a 5 s)
            r.until("line 7 re-staged in place", 15_000) { restaged() > restaged0 }
            r.windowBound("bound again after the line's write")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "the same staging, the line written in place")
            assertTrue(r.onLoop { ms.stagedRowIs(ms.window!!.slotOf(7)!!, r.shell.comp.composed, ms.docShape!!.body(ms.layout).x, ms.docShape!!.body(ms.layout).y + 2 * 30) } == true,
                "the staged line 7 is the changed one")
            lists.notch(r, CfwModes.EV_UPROLL, "the notch after the line changed")
            lists.notch(r, CfwModes.EV_DOWNROLL, "and back over the changed line")
            // the document grows: from that turn of the loop on — before the poll drops the staging of 200 lines — its list
            // is not offered, so a notch heard then is the phone's
            assertEquals(null, r.onLoop { win.n = 260; r.shell.slot0ForTest() }, "the grown document's list offered with its staging of 200 lines")
            r.onLoop { r.shell.composeContent() }
            r.until("a new staging of 260 lines") { r.onLoop { r.shell.windowListBinding.staging?.let { it !== ms && it.total == 260 } == true } }
            r.windowBound("bound after the new staging")
            lists.notch(r, CfwModes.EV_UPROLL, "the notch after the document grew")
        } finally { r.close() }
    }

    /** At stage 6 a document whose `DocView` is not local and gives no reason is no list in front (nothing staged, nothing
     *  said: Feed's documents are such); a reason not to bind, the site's or Accel's, is said once in `liststage` while it
     *  stands, naming the window by its id — a title that changes under it (Files' PDF page title, "p.1 of 2" then "p.2 of
     *  2"; a 4-second notice) says nothing again. The front is asked after each change, as every pump asks it. */
    @Test
    fun aDocumentNotLocalIsNoListAndAReasonIsSaidOnce_S2b(): Unit = virtualTest {
        val win = DocWin(400).also { it.local = false }
        val r = rig(win)
        try {
            r.up()
            fun said() = r.notes("liststage").filter { "is not bound" in it }
            r.open("doc")
            assertNull(r.onLoop { r.shell.windowFront() }, "not local, no reason: no list in front")
            r.done("the document in front")
            assertNull(r.onLoop { r.shell.windowListBinding.staging?.docShape }, "not local: nothing staged")
            assertEquals(emptyList(), said(), "not local: no reason said")
            r.onLoop { win.why = "its lines are made up"; r.shell.windowFront() }
            for (p in 1..3) r.onLoop { win.titleNow = "book · p.$p of 3"; assertNull(r.shell.windowFront(), "a reason: no list in front") }
            r.done("a reason under three titles")
            assertEquals(listOf("doc's document is not bound — its lines are made up: the phone draws every notch"), said(), "the site's reason, said once")
            r.onLoop { win.why = null; win.local = true; win.accel = true; r.shell.windowFront() }
            for (p in 1..3) r.onLoop { win.titleNow = "book · p.$p"; assertNull(r.shell.windowFront(), "Accel on: no list in front") }
            r.done("Accel on under three titles")
            assertEquals(2, said().size, "Accel's reason, said once: ${said()}")
            assertTrue(said().last().startsWith("doc's document is not bound — its scroll acceleration is on"), said().last())
        } finally { r.close() }
    }

    /** Below ladder stage 6 a document is never a list in front: at stages 4 and 5, with
     *  Reader's shape in front from its open through twenty notches down, five up and a page change (a jump of the top
     *  line, as a chapter or a place taken moves it), `docFront` is null, no `liststage` note is written, and once it is
     *  in front the shell sends no message of the bound-list kinds — mode 27's SET, CLEAR, LIST and LIST-RING, mode 28,
     *  mode 26's COMMIT and DISCARD, and a SETTLE naming a list — on either lens. (The local rules close each burst of
     *  heard notches with a SETTLE from stage 4 on, whatever is in front; with no list in front it names none, its list
     *  byte `BIND_ALL`.) */
    @Test
    fun belowStage6ADocumentIsNoListFrontAndNothingBoundIsSent_S2a(): Unit = virtualTest {
        fun kind(s: ByteArray): String? {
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
        for (stage in listOf(4, 5)) {
            val win = DocWin(400)
            val r = WindowListShellTest.Rig(stage = stage, features = 0x1dff, text = CodeFace(), extra = listOf(win)).also { win.tx = it.ct }
            try {
                r.up()
                val notes0 = r.notes("liststage").size
                r.open("doc")
                val at = r.right.size; val atLeft = r.left.size
                val fronts = ArrayList<String>()
                fun front(what: String) { r.onLoop { r.shell.windowFront() }?.let { fronts += "$what: ${it.id.words()}" } }
                front("open")
                for (k in 0 until 20) { notchAny(r, win, CfwModes.EV_UPROLL, "stage $stage: notch $k down"); front("notch $k down") }
                for (k in 0 until 5) { notchAny(r, win, CfwModes.EV_DOWNROLL, "stage $stage: notch $k up"); front("notch $k up") }
                assertEquals(75, r.onLoop { win.model.topLine }, "stage $stage: twenty notches down and five up by the phone")
                r.onLoop { win.model.topLine = 250; r.shell.composeContent() }
                r.done("stage $stage: a page change")
                front("the page change")
                val bound = (r.right.drop(at) + r.left.drop(atLeft)).flatMap { r.subs(it) }.mapNotNull { kind(it) }
                assertEquals(emptyList(), fronts, "stage $stage: no document as the list in front")
                assertEquals(emptyList(), r.notes("liststage").drop(notes0), "stage $stage: no liststage note")
                assertEquals(emptyList(), bound, "stage $stage: no message of the bound-list kinds")
            } finally { r.close() }
        }
    }

    /** A list window whose rows are prose drawn through the shell's cached text, as a document's lines are, and whose
     *  summary (its row on Main) is prose too. */
    internal class TextListWin(val n: Int, private val prose: List<String>, private val face: FontSpec = FontSpec(Face.SYSTEM, 18)) :
        DamageWindow("tl", "Quotes", IconKind.FILES) {
        lateinit var tx: TextRasterizer
        val model = wm.damage.core.shell.ListModel()
        override fun view(): WindowView = WindowView.ListView(model, { n }, { g, i, r, _ ->
            val off = ((r.h - tx.metrics(face).let { it.ascent + it.descent }) / 2).coerceAtLeast(0)
            tx.draw(g, r.x + 16, r.y + off, "${prose[i % prose.size]} $i", face, Level.BODY)
        }, { g, r, i -> g.fillRect(r.x + 4, r.y + 4, 8 + (i * 13) % 200, r.h - 8, 255) }, { })
        override fun summary() = Summary(prose[0], detail = prose[2])
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    /** `ListStaging.rowPicture`'s faint raw pixels on a list that is no document: a window's list of prose rows with curly
     *  quotes and dashes (PIECEs) on text rows at stage 6 — after a notch down and up the phone draws nothing in the rows
     *  the notch drew (`WindowListShellTest.notch`). The bytes of Main's notch (its rows' summaries the same prose) and of
     *  the window list's are printed: the first image after the fire and all of them to the notch's end on RIGHT
     *  (simulator, measured). */
    @Test
    fun aWindowListsCurlyQuotesAreNotDrawnAgainAfterANotch_S2a(): Unit = virtualTest {
        val win = TextListWin(20, CURLY)
        val r = WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = ClearSansText, extra = listOf(win)).also { win.tx = it.ct }
        val bytes = ArrayList<String>()
        try {
            r.up()
            r.until("Main bound") { r.onLoop { r.shell.slot0ForTest() == "main" && r.shell.mainBoundForTest().first != null } }
            r.done("Main bound")
            assertNotNull(r.onLoop { r.shell.mainBinding.staging }?.textRows, "Main on text rows")
            val row0 = r.onLoop { r.shell.mainBoundForTest().second }
            val atMain = r.right.size
            try {
                r.fire(CfwModes.EV_UPROLL)
                r.until("Main's notch") { r.onLoop { r.shell.mainBoundForTest().second } != row0 }
                delay(1_500)
                r.done("Main's notch")
            } finally { bytes += "Main's notch ${r.right.drop(atMain).map { it.size }}" }
            r.open("tl")
            r.windowBound("Quotes")
            val ms = staging(r)
            assertNotNull(ms.textRows, "the window list on text rows")
            assertNull(ms.docShape, "a list, not a document")
            for ((ev, what) in listOf(CfwModes.EV_UPROLL to "down", CfwModes.EV_DOWNROLL to "up")) {
                val at = r.right.size
                try { lists.notch(r, ev, "a notch $what on the quotes") } finally { bytes += "the window list's notch $what ${r.right.drop(at).map { it.size }}" }
            }
        } finally {
            println("S2a rowPicture (simulator, measured, DocumentRowsShellTest), RIGHT's images from the fire to the notch's end: ${bytes.joinToString("; ")}")
            r.close()
        }
    }

    /** Pin (`FIRMWARE.md` §7.11 "A document"): a document's pans re-made in their staging — `Scroll length` changed with
     *  the document in front at stage 6, under Auto — are fitted by `docTiming` on the body (its area and the glyphs of
     *  its visible + step lines), as at its staging, not by the lists' fit on Main's list area; the next notch is the
     *  glasses'. (The lists' fit reads a band's glyphs, which a document has none of.) Printed: the fit's period and steps
     *  at the new length, and the pan's largest C against §7.12's cap (modeled, the fit's rates and the DSL's calculator). */
    @Test
    fun aDocumentsReMadePansAreFittedOnItsBody_TRD(): Unit = virtualTest {
        val win = DocWin(200)
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            r.windowBound("Book")
            val ms = staging(r)
            val d = assertNotNull(ms.docShape)
            val tr = assertNotNull(ms.textRows)
            val switched0 = r.notes("liststage").count { it.startsWith("pans switched") }
            r.shell.updateSettings { it.copy(scrollLength = 450) }
            r.until("the pans switched") { r.notes("liststage").count { it.startsWith("pans switched") } > switched0 }
            r.done("after the switch")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "the same staging")
            val want = assertNotNull(r.onLoop { ms.motion })
            assertEquals(450, want.lengthMs)
            val doc = ScrollEffects.docTiming(ms.plays, ms.layout, d, want, ScrollEffects.docGlyphsPerStep(tr, d, d.step), ScrollEffects.docWalkPerStep(tr, d, d.step))
            val worst = listOf(d.step, -d.step).maxOf { s -> ms.pan(ListStaging.WHOLE, s).let { pan -> (0 until ms.count).maxOf { c -> ms.params(pan, c)?.let { pan.program.cost(it) } ?: 0L } } }
            val words = "re-made ${ms.t} steps × P ${ms.period}; docTiming's ${doc.second} × P ${doc.first} (${doc.second * doc.first * 1000 / 1024} ms); " +
                "C at most ${"%,d".format(worst)} u " +
                "(${"%.1f".format(worst * 100.0 / wm.damage.core.motion.Motion.BUDGET_CAP)} % of the cap)"
            println("TRD a document's re-make at 450 ms Auto (modeled): $words")
            assertEquals(doc, ms.period to ms.t, "the re-made pans on the document's fit: $words")
            lists.notch(r, CfwModes.EV_UPROLL, "the notch after the re-make")
        } finally { r.close() }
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
