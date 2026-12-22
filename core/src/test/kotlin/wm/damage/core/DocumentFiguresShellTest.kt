package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import wm.damage.core.geom.Layout
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.gfx.Level
import wm.damage.core.gfx.Pack
import wm.damage.core.motion.DocShape
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.motion.ScrollEffects
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.DocModel
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.shell.RowWindow
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowListCheck
import wm.damage.core.shell.WindowView
import wm.damage.core.shell.composeContent
import wm.damage.core.shell.docRegion
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg

/**
 * Stage SCR S3 (`FIRMWARE.md` §8.9 "A document on text rows", §7.11 "A figure's coarse picture"): a scrolled document's
 * figures at ladder stage 6 and in the phone's flush, by the real shell in the firmware model ([WindowListShellTest]'s rig
 * on a bit-12 build) at his height, 352: a picture line with its pixels staged as one PIECE and drawn by the glasses;
 * a run grown by a landing; the window's ladder past 32 and the text round a figure that fits none; the coarse picture
 * first where the phone draws, and the returns that keep a staging over it; and the re-make a document's check refuses. The pictures are made here (bands of noise, one level a pixel: 1 B a pixel of RLE).
 * Context for the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device.
 */
class DocumentFiguresShellTest {
    private val lists = WindowListShellTest()

    /** A document of [n] lines at Reader's line (30 px) and notch (5): prose, and [pics] lines painted as a picture with its
     *  pixels — a band of noise [picW] px wide, which the glasses may stage — and, until [landed], [later] lines painted as a
     *  frame (a figure not decoded yet: no picture, not staged); landed, those are pictures too. [hook]: an end hook. */
    internal class FigWin(@Volatile var n: Int, private val pics: Set<Int> = emptySet(), private val later: Set<Int> = emptySet(),
                          private val picW: Int = 200, private val hook: Boolean = false, @Volatile var local: Boolean = true,
                          /** A picture's level × 17 at (x, y) of line [i]'s band, in place of the noise. */
                          private val art: ((x: Int, y: Int, i: Int) -> Int)? = null,
                          /** A tap descends to an actions level of four rows (a list), as Reader's; back returns to the page. */
                          private val actionsLevel: Boolean = false) :
        DamageWindow("doc", "Book", IconKind.FILES) {
        lateinit var tx: TextRasterizer
        @Volatile var model = DocModel()
        @Volatile var landed = false
        private val face = FontSpec(Face.SYSTEM, 18)
        fun picture(i: Int) = i in pics || landed && i in later
        @Volatile var titleNow = "Book"
        override fun title() = titleNow
        @Volatile var actions = false
        private val actModel = wm.damage.core.shell.ListModel()
        override fun view(): WindowView = if (actions) WindowView.ListView(actModel, { 4 },
                { g, i, r, _ -> tx.draw(g, r.x + 16, r.y + 4, "Action $i", face, Level.BODY) }, { _, _, _ -> }, { })
            else WindowView.DocView(model, { n }, 30, { g, i, r -> paint(g, i, r) }, { if (actionsLevel) actions = true }, { 5 }, { false },
            onPastEnd = if (hook) { {} } else null, picture = { picture(it) }, local = local,
            textLine = { it !in later || landed })
        override fun levelDepth(): Int = if (actions) 2 else 1
        override fun back(): Boolean = actions.also { actions = false }
        private fun paint(g: Gray8, i: Int, r: Rect) {
            if (picture(i)) { for (y in r.y until r.bottom) for (x in r.x + 32 until r.x + 32 + picW) g[x, y] = art?.invoke(x - r.x - 32, y - r.y, i) ?: noise(x, y - r.y, i); return }
            if (i in later) { g.fillRect(r.x + 32, r.y, 2, r.h, Level.FAINT); g.fillRect(r.x + 30 + picW, r.y, 2, r.h, Level.FAINT); return }
            val off = ((r.h - tx.metrics(face).let { it.ascent + it.descent }) / 2).coerceAtLeast(0)
            tx.draw(g, r.x + 16, r.y + off, "${DocumentRowsShellTest.ASCII[i % DocumentRowsShellTest.ASCII.size]} $i", face, Level.BODY)
        }
        override fun summary() = Summary("book")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    companion object {
        /** A level 1..15 a pixel of line [i], no two lines alike (a figure's strips share no PIECE): about 1 B a pixel of RLE. */
        fun noise(x: Int, y: Int, i: Int): Int = (((x * 73856093) xor (y * 19349663) xor (i * 83492791)).ushr(11) % 15 + 1) * 17

        /** A made-up drawing 400 × 150 px over lines 30..34 (30 px each): a disc, a block and a triangle at three levels,
         *  a ramp of the 15 lit levels, and 1-px strokes (a frame line, a ring, a diagonal, a post) — the level × 17. */
        fun drawing(x: Int, y: Int, i: Int): Int {
            val fy = (i - 30) * 30 + y
            val lv = when {
                fy == 6 && x in 10..390 -> 6                                                         // a 1-px rule
                (x - 70) * (x - 70) + (fy - 75) * (fy - 75) in 3_481..3_600 -> 5                     // a 1-px ring, r 60
                (x - 70) * (x - 70) + (fy - 75) * (fy - 75) <= 2_025 -> 15                           // a disc, r 45
                x == 240 && fy in 20..118 -> 4                                                       // a 1-px post
                x in 140..230 && fy in 30..110 && kotlin.math.abs((x - 140) * 80 - (fy - 30) * 90) < 90 -> 15  // a 1-px diagonal
                x in 140..230 && fy in 30..110 -> 8                                                  // a block
                fy in 20..118 && x in 255..385 && kotlin.math.abs(x - 320) * 98 <= (fy - 20) * 65 -> 11   // a triangle
                fy in 126..145 && x in 10..389 -> 1 + (x - 10) * 15 / 380                            // a ramp, 1..15
                else -> 0
            }
            return lv * 17
        }
    }

    private fun rig(win: FigWin, tweak: (ShellSettings) -> ShellSettings = { it }) =
        WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = CodeFace(), extra = listOf(win), tweak = tweak).also { r -> win.tx = r.ct }

    private fun staging(r: WindowListShellTest.Rig): ListStaging = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })

    /** Pin: at 352 a document with a 7-line figure in view is staged with the figure's lines as PIECEs (no refusal said)
     *  and bound; notches across the figure are drawn by the glasses, END the phone's own paint at every cursor, both
     *  lenses. Unfixed: every room was the figure line's size, so 64, 48 and 32 lines did not fit — no list in front. The
     *  first flush of a notch onto the figure, bound and drawn by the phone, is printed: simulator bytes. */
    @Test
    fun aFiguresLinesWithTheirPixelsAreStagedAndTheGlassesDrawItsNotches_S3(): Unit = virtualTest {
        val win = FigWin(200, pics = (30..36).toSet()).also { it.model.topLine = 20 }
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            r.windowBound("the document with a figure below")
            val ms = staging(r)
            val w = assertNotNull(ms.window)
            val note = r.notes("liststage").last { it.startsWith("staged") }
            assertTrue((30..36).all { w.slotOf(it) != null }, "the figure's lines in the window ${w.first}..${w.first + w.size}: $note")
            val tr = assertNotNull(ms.textRows)
            assertEquals(emptyList(), tr.asPixels, "a picture line is one PIECE with no refusal said: $note")
            println("S3 staged at 352 (simulator, measured, DocumentFiguresShellTest): $note; ${w.size} lines at ${ms.start}..${ms.end} (${ms.bytes} B); " +
                "the figure's records ${(30..36).sumOf { tr.recs[w.slotOf(it)!!].bytes.size }} B in 7 rooms")
            // the fit prices the PIECE bytes a step decodes (the figure's lines, its pictures in the face block)
            val d0 = assertNotNull(ms.docShape)
            val wb = ScrollEffects.docWalkPerStep(tr, d0, d0.step)
            assertTrue(wb > 0, "the figure's PIECE bytes are the fit's walk: ${tr.rowWalk.toList()}")
            val motion = assertNotNull(r.onLoop { ms.motion })
            val fit = ScrollEffects.docTiming(ms.plays, ms.layout, d0, motion, ScrollEffects.docGlyphsPerStep(tr, d0, d0.step), wb)
            val bare = ScrollEffects.docTiming(ms.plays, ms.layout, d0, motion, ScrollEffects.docGlyphsPerStep(tr, d0, d0.step), 0)
            println("S3 the fit at 352 (modeled): a step decodes at most $wb B of PIECE; ${fit.second} steps × P ${fit.first}, without the walk ${bare.second} × P ${bare.first}")
            assertEquals(fit, ms.period to ms.t, "the staged pans fitted with the figure's PIECE bytes")
            val at = r.right.size
            lists.notch(r, CfwModes.EV_UPROLL, "a notch toward the figure")
            val bound = r.right.drop(at).map { it.size }
            lists.notch(r, CfwModes.EV_UPROLL, "a notch onto the figure")
            lists.notch(r, CfwModes.EV_DOWNROLL, "a notch back")
            assertEquals(25, r.onLoop { win.model.topLine })
            val ms2 = staging(r)
            val w2 = assertNotNull(ms2.window)
            val d = ms2.listD
            val (checked, bad) = r.onLoop {
                val was = win.model.topLine
                val out = ArrayList<String>()
                var k = 0
                for (c in 0 until ms2.count) for (step in listOf(5, -5)) {
                    val cp = c + step
                    if (cp !in 0 until ms2.count) continue
                    val pan = ms2.pan(ListStaging.WHOLE, step)
                    val p = assertNotNull(ms2.params(pan, cp))
                    win.model.topLine = w2.rowAt(cp)
                    r.shell.composeContent()
                    val screen = r.shell.comp.composed
                    for (left in listOf(true, false)) {
                        val dx = if (left) -d else d
                        val truth = Gray8(screen.w, screen.h).also { o -> for (y in 0 until o.h) for (x in 0 until o.w) if (x - dx in 0 until o.w) o[x, y] = screen[x - dx, y] }
                        val end = truth.copy().also { ms2.paintEnd(pan, p, left, it) }
                        val px = pan.areas(left).sumOf { a -> (a.y until a.bottom).sumOf { y -> (a.x until a.right).count { x -> end[x, y] != truth[x, y] } } }
                        if (px != 0) out += "$c→$cp ${if (left) "LEFT" else "RIGHT"}: $px px"
                    }
                    k++
                }
                win.model.topLine = was
                r.shell.composeContent()
                k to out
            }
            assertEquals(emptyList(), bad, "px where END is not the window's own paint")
            assertEquals(2 * (ms2.count - 5), checked, "every cursor, both ways")
            r.settle("after the walk")
            // the same notch drawn by the phone (the window gives a reason): its first flush carries the figure coarse
            r.onLoop { win.local = false; win.model.topLine = 20; r.shell.composeContent() }
            r.until("unbound") { r.onLoop { r.shell.windowBoundForTest().first == null } }
            r.settle("unbound")
            val at2 = r.right.size
            r.fire(CfwModes.EV_UPROLL)
            r.until("the phone's notch") { r.onLoop { win.model.topLine } == 25 }
            r.settle("after the phone's notch")
            val phone = r.right.drop(at2).map { it.size }
            println("S3 first flush of a notch onto a figure at 352 (simulator, measured, DocumentFiguresShellTest): bound ${bound.firstOrNull()} B of " +
                "${bound.sum()} B in ${bound.size} image(s); the phone's ${phone.firstOrNull()} B of ${phone.sum()} B in ${phone.size} image(s) $phone")
        } finally { r.close() }
    }

    /** Pin: a figure decoded beside the window (its frame became a picture) grows the run the window was cut at, and a
     *  new staging takes it in — with the top line inside the window — and no cache write meets the staging's bytes
     *  while a motion of slot 0 draws. Unfixed: the window stayed cut while the top line stood inside it. */
    @Test
    fun aRunGrownByALandingIsStagedAgainRoundTheTopLine_S3(): Unit = virtualTest {
        val win = FigWin(200, later = (40..46).toSet()).also { it.model.topLine = 10 }
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            r.windowBound("cut at the frame")
            val ms = staging(r)
            assertEquals(40, ms.window!!.size, "the run up to the frame")
            val range = ms.start until ms.end
            val over = java.util.concurrent.CopyOnWriteArrayList<String>()
            r.onImage = { img ->
                if (r.cacheWrite(img) && r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT]?.drawing == true)
                    ShipVectors.cacheWrites(img).filter { (o, d) -> o < range.last + 1 && o + d.size > range.first }.forEach { (o, d) -> over += "$o+${d.size}" }
            }
            r.settle("before the notch")
            r.fire(CfwModes.EV_UPROLL)
            r.onLoop { win.landed = true; r.shell.composeContent() }
            r.until("a new staging round the top line holds the figure") {
                r.onLoop { r.shell.windowListBinding.staging }?.window?.let { w -> w.size == 64 && (40..46).all { w.slotOf(it) != null } } == true }
            assertTrue(r.notes("liststage").any { "staged lines, the staged window holds 40" in it }, "said: ${r.notes("liststage").takeLast(4)}")
            r.windowBound("the window with the figure")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch after the new staging")
            assertEquals(emptyList(), over.toList(), "cache writes into the staging while a motion drew")
        } finally { r.onImage = null; r.close() }
    }

    /** Pin: a document whose window of 64 lines does not fit the space (two figures 360 px wide, about 10.8 KB a line of
     *  RLE) steps down the long list's sizes, 48 then 32, each said, its count (an end hook's: its lines less the last)
     *  the same at every one, and is bound at 32 round the top line; the window's move onto the lower figure is a new
     *  staging, said ("a full staging is owed"), never a write in place ("window moved"), of the size reached. A
     *  document whose figure fits none of them is not bound, said once; the phone draws the notch onto the figure at one
     *  frame, coarse and then whole, and the glass equals the phone's paint at the end. Unfixed: 32 then 16 (no 48), bound
     *  at 16. */
    @Test
    fun aDocumentsWindowStepsDownTo32AndPastItThePhoneDrawsTheFigure_S3(): Unit = virtualTest {
        val win = FigWin(200, pics = (30..37).toSet() + (70..73).toSet(), picW = 360, hook = true).also { it.model.topLine = 50 }
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            r.windowBound("the document between two figures")
            val ms = staging(r)
            val w = assertNotNull(ms.window)
            val tried = r.notes("liststage").filter { "is tried" in it }
            println("S3 the sizes at 352 (simulator, measured, DocumentFiguresShellTest): ${tried.map { it.substringAfterLast("— ") }}; bound at ${w.size} lines, ${ms.bytes} B")
            assertEquals(listOf("a window of 48 is tried", "a window of 32 is tried"), tried.map { it.substringAfterLast("— ") }, "each size said: $tried")
            assertTrue(tried.all { "of its 199 rows" in it }, "the hooked count, its lines less the last, at every size: $tried")
            assertEquals(199 to 32, w.total to w.size, "the hooked count at 32")
            assertEquals(50, w.rowAt(r.row()), "the top line")
            assertTrue((30..37).none { w.slotOf(it) != null } && (70..73).none { w.slotOf(it) != null }, "no figure line in ${w.first}..${w.first + w.size - 1}")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch down, drawn by the glasses")
            // the next notch brings the top line within the margin (6) of the window's inner end: the window round line 60
            // holds the lower figure's lines, whose pictures no text line's room takes
            val staged = r.notes("liststage").count { it.startsWith("staged") }
            val moved = r.notes("liststage").count { it.startsWith("window moved") }
            r.fire(CfwModes.EV_UPROLL)
            r.until("a staging round line 60 holds the lower figure") {
                r.onLoop { r.shell.windowListBinding.staging }?.window?.let { it.slotOf(60) != null && (70..73).all { i -> it.slotOf(i) != null } } == true }
            r.windowBound("the window round line 60")
            val ms2 = staging(r)
            val drop = r.notes("liststage").filter { it.startsWith("dropped — a full staging is owed") }
            println("S3 a window move onto a figure at 32 (simulator, measured, DocumentFiguresShellTest): ${drop.lastOrNull()}; a new staging of ${ms2.window!!.size} lines, ${ms2.bytes} B")
            assertEquals(1, drop.size, "the move is a new staging, said: ${r.notes("liststage").takeLast(5)}")
            assertEquals(moved, r.notes("liststage").count { it.startsWith("window moved") }, "never a write in place")
            assertEquals(staged + 1, r.notes("liststage").count { it.startsWith("staged") }, "one new staging")
            assertEquals(32, ms2.window!!.size, "the size reached is kept")
            assertEquals(60, r.onLoop { win.model.topLine })
        } finally { r.close() }

        // a 28-line figure 200 px wide round the top line: 64, 48 and 32 lines do not fit — not bound, said once
        val tall = FigWin(200, pics = (60..87).toSet(), hook = true).also { it.model.topLine = 58 }
        val r2 = rig(tall) { it.copy(depth = 0, slideFrames = "off", pageStaging = "off") }
        try {
            r2.up()
            r2.open("doc")
            r2.until("the document refused") { r2.notes("liststage").any { "rows cannot be staged" in it } }
            r2.done("refused")
            val tried = r2.notes("liststage").filter { "is tried" in it }
            assertEquals(listOf("a window of 48 is tried", "a window of 32 is tried"), tried.map { it.substringAfterLast("— ") }, "each size said: $tried")
            assertTrue(tried.all { "of its 199 rows" in it }, "the hooked count at every size: $tried")
            assertEquals(null, r2.onLoop { r2.shell.windowBoundForTest().first }, "not bound")
            val body = r2.onLoop { r2.shell.docRegion(tall.view() as WindowView.DocView) }
            val rects = (3..7).map { Rect(body.x, body.y + it * 30, body.w, 30) }          // lines 66..70 at top 63: the strip
            val states = shown(r2, rects, "the phone's notch onto the figure") {
                r2.fire(CfwModes.EV_UPROLL)
                r2.until("the phone's notch") { r2.onLoop { tall.model.topLine } == 63 }
            }
            r2.done("after the notch")
            val i = states.indexOf(coarseOf(r2, rects))
            println("S3 a notch onto a figure that fits no window, one frame (simulator, measured, DocumentFiguresShellTest): ${states.size} states, coarse at $i")
            assertTrue(i in 1 until states.size - 1, "the entering figure coarse first: ${states.size} states, coarse at $i")
            assertEquals(states.last(), states[i + 1], "then whole")
            assertEquals(1, r2.notes("liststage").count { "rows cannot be staged" in it }, "said once: ${r2.notes("liststage").takeLast(4)}")
            assertEquals(levels(r2.onLoop { r2.shell.comp.composed.copy() }, rects), levels(r2.panel(false), rects), "the glass is the phone's paint")
            r2.assertOracle("the phone's notch onto the figure")
        } finally { r2.close() }
    }

    /** Pin: a document refused for a figure that fits no window (31 lines 360 px wide at 352) is bound again in the text
     *  round it. The phone's notches past the figure try nothing and say nothing while the window round the top line holds
     *  a picture line; the first window of text past it (top line 103, lines 91..122) is staged at the held 32, a notch
     *  there drawn by the glasses; back up, the move onto the figure is a new staging, refused and said once more; above
     *  it (top line 38) bound again. Unfixed: the refusal's key held no place, so no later window of the book was tried. */
    @Test
    fun aDocumentRefusedAtAFigureIsBoundAgainInTheTextRoundIt_S3(): Unit = virtualTest {
        val tall = FigWin(200, pics = (60..90).toSet(), picW = 360, hook = true).also { it.model.topLine = 58 }
        val r = rig(tall)
        fun said() = r.notes("liststage").count { "rows cannot be staged" in it }
        fun tried() = r.notes("liststage").count { "is tried" in it }
        fun refusals() = r.onLoop { r.shell.windowListRefusalsForTest() }
        fun unbound(what: String) = assertEquals(null, r.onLoop { r.shell.windowBoundForTest().first }, "$what: not bound")
        suspend fun phoneNotch(eventId: Int, to: Int) {
            r.fire(eventId)
            r.until("the phone's notch to $to") { r.onLoop { tall.model.topLine } == to }
            r.done("at $to")
        }
        fun noFigure(what: String): RowWindow {
            val w = assertNotNull(staging(r).window)
            assertEquals(32, w.size, "$what: the held size")
            assertTrue((60..90).none { w.slotOf(it) != null }, "$what: no figure line in ${w.first}..${w.first + w.size - 1}")
            return w
        }
        try {
            r.up()
            r.open("doc")
            r.until("the document refused") { said() == 1 }
            r.done("refused")
            unbound("over the figure")
            val n0 = refusals()
            val t0 = tried()
            for (top in 63..98 step 5) { phoneNotch(CfwModes.EV_UPROLL, top); unbound("top line $top") }
            assertEquals(n0, refusals(), "nothing tried while the windows held the figure")
            assertEquals(1, said(), "the refusal not said again: ${r.notes("liststage").takeLast(3)}")
            phoneNotch(CfwModes.EV_UPROLL, 103)
            r.windowBound("the text past the figure")
            assertEquals(91, noFigure("past the figure").first, "the window round the top line 103")
            assertEquals(t0, tried(), "no size tried again")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch in the text past the figure")
            lists.notch(r, CfwModes.EV_DOWNROLL, "a notch up to 103")
            lists.notch(r, CfwModes.EV_DOWNROLL, "a notch up to 98")
            // the next notch up leaves the top line within the margin: the window round 93 holds the figure's lines 81..90
            r.fire(CfwModes.EV_DOWNROLL)
            r.until("refused once more") { said() == 2 }
            r.done("back onto the figure")
            unbound("back onto the figure")
            assertEquals(93, r.onLoop { tall.model.topLine })
            assertEquals(n0 + 1, refusals(), "one new attempt")
            assertEquals(t0, tried(), "at the held size alone")
            assertEquals(1, r.notes("liststage").count { it.startsWith("dropped — a full staging is owed") }, "the move a new staging")
            for (top in 88 downTo 43 step 5) { phoneNotch(CfwModes.EV_DOWNROLL, top); unbound("top line $top") }
            assertEquals(n0 + 1, refusals(), "nothing tried again over the figure")
            assertEquals(2, said(), "nor said: ${r.notes("liststage").takeLast(3)}")
            phoneNotch(CfwModes.EV_DOWNROLL, 38)
            r.windowBound("the text above the figure")
            assertEquals(26, noFigure("above the figure").first, "the window round the top line 38")
            println("S3 a figure that fits no window at 352 (simulator, measured, DocumentFiguresShellTest): refused ${refusals() - n0 + 1} times " +
                "over 22 notches, said ${said()}; bound at 32 past it and above it")
        } finally { r.close() }
    }

    /** The coarse form the contract names: each 4×4 block of [r] on the grid from ([ox], [oy]) the mean of its pixels on a
     *  level (written here again, as the test's own statement of it). */
    private fun coarse(g: Gray8, r: Rect, ox: Int, oy: Int) {
        var by = oy + Math.floorDiv(r.y - oy, 4) * 4
        while (by < r.bottom) {
            var bx = ox + Math.floorDiv(r.x - ox, 4) * 4
            while (bx < r.right) {
                val ys = maxOf(by, r.y) until minOf(by + 4, r.bottom); val xs = maxOf(bx, r.x) until minOf(bx + 4, r.right)
                val v = ((ys.sumOf { y -> xs.sumOf { x -> g[x, y] } } / (ys.count() * xs.count()) + 8) / 17).coerceAtMost(15) * 17
                for (y in ys) for (x in xs) g[x, y] = v
                bx += 4
            }
            by += 4
        }
    }

    /** The levels of [rects] on RIGHT's panel. */
    private fun levels(g: Gray8, rects: List<Rect>): List<Int> = rects.flatMap { a -> (a.y until a.bottom).flatMap { y -> (a.x until a.right).map { x -> Pack.level(g[x, y]) } } }

    /** What RIGHT showed over [rects] before each image it took from now (onImage runs before the model applies it),
     *  as distinct states in order, then its final state after [act] settled. */
    private suspend fun shown(r: WindowListShellTest.Rig, rects: List<Rect>, what: String, panels: MutableList<Gray8>? = null,
                              act: suspend () -> Unit): List<List<Int>> {
        val states = java.util.concurrent.CopyOnWriteArrayList<List<Int>>()
        fun look() { levels(r.panel(false), rects).let { if (states.lastOrNull() != it) { states += it; panels?.add(r.panel(false).copy()) } } }
        r.onImage = { _ -> look() }
        try { act(); r.settle(what) } finally { r.onImage = null }
        look()
        return states.toList()
    }

    /** RIGHT's panel as a PNG at 1× (one pixel a panel pixel, its grey level as drawn). */
    private fun png(g: Gray8, f: java.io.File) {
        val img = java.awt.image.BufferedImage(g.w, g.h, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
        for (y in 0 until g.h) for (x in 0 until g.w) img.raster.setSample(x, y, 0, g[x, y])
        check(javax.imageio.ImageIO.write(img, "png", f)) { "no PNG writer for $f" }
    }

    /** The coarse form of the final screen's picture lines ([rects], each a line). */
    private fun coarseOf(r: WindowListShellTest.Rig, rects: List<Rect>): List<Int> =
        levels(r.panel(false).copy().also { g -> for (a in rects) coarse(g, a, a.x, a.y) }, rects)

    /** Pin: a whole compose with a figure in view (a jump; unbound, depth 0) sends the picture lines coarse and the full
     *  picture in the next flush; a compose of the same place after it makes nothing coarse. Unfixed: the full picture at once. */
    @Test
    fun aComposeWithAFigureInViewSendsItCoarseThenWhole_S3(): Unit = virtualTest {
        val win = FigWin(200, pics = (30..34).toSet(), local = false)
        val r = rig(win) { it.copy(depth = 0) }
        try {
            r.up()
            r.open("doc")
            r.settle("open")
            val body = r.onLoop { r.shell.docRegion(win.view() as WindowView.DocView) }
            val rects = (2..6).map { Rect(body.x, body.y + it * 30, body.w, 30) }          // lines 30..34 at top 28
            val at = r.right.size
            val panels = ArrayList<Gray8>()
            val states = shown(r, rects, "the jump", panels) { r.onLoop { win.model.topLine = 28; r.shell.composeContent() } }
            val full = states.last()
            val i = states.indexOf(coarseOf(r, rects))
            assertTrue(i in 1 until states.size - 1, "the coarse picture first: ${states.size} states, coarse at $i")
            assertEquals(full, states[i + 1], "the next state the full picture")
            // DAMAGE_S3_PNG names a directory: RIGHT's panel with the figure coarse, then whole, at 1× (640×480) — the noise,
            // then a made-up drawing ([drawing]) in its place, which shows how a coarse picture reads
            System.getenv("DAMAGE_S3_PNG")?.let { dir ->
                val d = java.io.File(dir).also { it.mkdirs() }
                png(panels[i], java.io.File(d, "figure-coarse.png")); png(panels.last(), java.io.File(d, "figure-full.png"))
                val art = FigWin(200, pics = (30..34).toSet(), picW = 400, local = false, art = { x, y, i -> drawing(x, y, i) })
                val ra = rig(art) { it.copy(depth = 0) }
                try {
                    ra.up(); ra.open("doc"); ra.settle("open")
                    val pa = ArrayList<Gray8>()
                    val sa = shown(ra, rects, "the jump", pa) { ra.onLoop { art.model.topLine = 28; ra.shell.composeContent() } }
                    val ia = sa.indexOf(coarseOf(ra, rects))
                    assertTrue(ia in 1 until sa.size - 1, "the drawing coarse first: ${sa.size} states, coarse at $ia")
                    png(pa[ia], java.io.File(d, "figure2-coarse.png")); png(pa.last(), java.io.File(d, "figure2-full.png"))
                } finally { ra.close() }
                println("S3 wrote ${d.absolutePath}/figure-coarse.png, figure-full.png, figure2-coarse.png and figure2-full.png (${panels.last().w}×${panels.last().h}, simulator)")
            }
            println("S3 a compose with a figure in view at 352 (simulator, measured, DocumentFiguresShellTest): ${r.right.drop(at).map { it.size }} B")
            val again = shown(r, rects, "the same place again") { r.onLoop { r.shell.composeContent() } }
            assertEquals(listOf(full), again, "nothing coarse where the glasses show the picture")
        } finally { r.close() }
    }

    /** A figure filling the view of a bound document, then another window's list (the document's staging parked) and
     *  back: the return's compose sends the figure coarse (the glasses show the other list) and owes the fill; the parked
     *  staging is taken back, no line is marked changed and nothing is staged again. Unfixed (a compose that owes the fill
     *  compares the document's staged lines, `FIRMWARE.md` §7.11): every line drew otherwise than its staged copy, so
     *  the staging was dropped and staged again whole. */
    @Test
    fun aReturnToAFigureFillingTheViewKeepsItsParkedStaging_S3(): Unit = virtualTest {
        val win = FigWin(200, pics = (20..31).toSet(), picW = 100).also { it.model.topLine = 22 }
        val lw = WindowListShellTest.Win("lw", "Listy", n = 12, list = true)
        val r = WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = CodeFace(), extra = listOf(win, lw),
            tweak = { it.copy(pageStaging = "off") }).also { win.tx = it.ct }
        try {
            r.up()
            r.open("doc")
            r.windowBound("the figure filling the view")
            val ms = staging(r)
            assertTrue((22..29).all { ms.window!!.slotOf(it) != null }, "the visible lines are the figure's, staged")
            r.open("lw")
            r.windowBound("the other window's list")
            val staged = r.notes("liststage").count { it.startsWith("staged") }
            val marks = r.onLoop { r.shell.windowListBinding.composeMarks }
            assertTrue(r.onLoop { r.shell.services.openWindow("doc", null); r.shell.docFillOwed }, "the return's compose sent the figure coarse, the fill owed")
            r.until("doc in front") { r.onLoop { r.shell.currentWindowId() } == "doc" }
            r.windowBound("back at the figure")
            r.done("back")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "the parked staging taken back: ${r.notes("liststage").takeLast(5)}")
            assertEquals(marks, r.onLoop { r.shell.windowListBinding.composeMarks }, "no line marked changed")
            assertEquals(staged, r.notes("liststage").count { it.startsWith("staged") }, "nothing staged again")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch in the figure after the return")
        } finally { r.close() }
    }

    /** Pin: a return from the actions level (Reader's tap descends to it, back returns) to a figure filling the view: the
     *  return's compose sends the figure coarse, and the staging is taken back as it stands — no line marked changed,
     *  nothing staged again. Unfixed (a compose that owes the fill compares the document's staged lines): every line drew
     *  otherwise than its staged copy, so the staging was dropped and staged again whole (57,748 B, simulator). */
    @Test
    fun aReturnFromTheActionsLevelToAFigureFillingTheViewKeepsItsStaging_S3(): Unit = virtualTest {
        val win = FigWin(200, pics = (20..31).toSet(), picW = 100, actionsLevel = true).also { it.model.topLine = 22 }
        val r = rig(win) { it.copy(pageStaging = "off") }
        try {
            r.up()
            r.open("doc")
            r.windowBound("the figure filling the view")
            val ms = staging(r)
            assertTrue((22..29).all { ms.window!!.slotOf(it) != null }, "the visible lines are the figure's, staged")
            val marks = r.onLoop { r.shell.windowListBinding.composeMarks }
            r.fire(CfwModes.EV_TAP)
            r.until("the actions level") { win.actions }
            r.done("the actions level")
            val staged = r.notes("liststage").count { it.startsWith("staged") }
            var owed = false
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("back at the figure") { r.onLoop { if (r.shell.docFillOwed) owed = true; r.shell.currentWindowId() == "doc" && !win.actions } }
            r.until("settled") { r.onLoop { if (r.shell.docFillOwed) owed = true }; r.shell.isQuiescent() }
            r.windowBound("back at the figure")
            r.done("back")
            assertTrue(owed, "the return's compose sent the figure coarse, the fill owed")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "the staging taken back: ${r.notes("liststage").takeLast(5)}")
            assertEquals(marks, r.onLoop { r.shell.windowListBinding.composeMarks }, "no line marked changed")
            assertEquals(staged, r.notes("liststage").count { it.startsWith("staged") }, "nothing staged again")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch in the figure after the return")
        } finally { r.close() }
    }

    /** Pin (at the staging's door — within the document's space no pan reaches the check, `ENVELOPE.md` item 6): a
     *  document of picture lines at 480, Reader's line and notch, staged plain at the widest band its pans pass 80 % of
     *  the cap at every cursor (the whole cache as its space); `Trails` asked of it is a re-make the check refuses — an
     *  answer, records = true, never a fault — and a staging with it is refused, the check named. Unfixed: the re-make
     *  threw the check's error into the pump. */
    @Test
    fun aDocumentsReMakeTheCheckRefusesIsAnAnswer_S3() {
        val text = CodeFace()
        val lines = 18
        var picW = 0
        val model = DocModel()
        val rig = WindowListCheck.WindowRig(text, 480, WindowListCheck.Sample.GLOBAL, cached = true, own = { _ ->
            WindowView.ListView(model.lines, { lines }, { g, i, r, _ -> for (y in r.y until r.bottom) for (x in r.x + 32 until r.x + 32 + picW) g[x, y] = noise(x, y - r.y, i) },
                { _, _, _ -> }, { }) })
        val visible = (rig.layout.content.h - 2 * Layout.CONTENT_PAD) / 30
        val shape = DocShape(30, visible, 5)
        val win = assertNotNull(RowWindow.docAt(lines, visible, 0, RowWindow.SIZE, 5) { true })
        fun motion(trails: Boolean) = ListStaging.ScrollMotion.DEFAULT.copy(effect = ScrollEffect.SLIDE, trails = trails)
        fun stage(w: Int, trails: Boolean): ListStaging { picW = w
            return ListStaging.buildWindow(rig.layout, win.view(rig.view), rig.kit, rig.listD, rig.bandD, CfwModes.CACHE2_MAX_RIDERS, motion(trails),
                MainLocalCheck.effectsAt(true), 0, CfwModes.CACHE2_MAX_RIDERS, rows = MainLocalCheck.rowsAt(), runs = rig.cachedText, text = text,
                window = RowWindow.docAt(lines, visible, 0, RowWindow.SIZE, 5) { true }, doc = shape) }
        fun fits(w: Int) = try { stage(w, false); true } catch (e: LintError) { assertTrue("80 %" in (e.message ?: ""), "refused by the check only: ${e.message}"); false }
        var lo = 8; var hi = 432                    // 18 lines of 30 × 432 px at about 1 B a pixel stay inside the cache's reach
        assertTrue(fits(lo) && !fits(hi), "a narrow band passes, the whole width does not")
        while (hi - lo > 4) { val mid = (lo + hi) / 2 and 3.inv(); if (fits(mid)) lo = mid else hi = mid }
        val ms = stage(lo, false)
        val worst = listOf(5, -5).maxOf { s -> ms.pan(ListStaging.WHOLE, s).let { pan -> (0 until ms.count).maxOf { c -> ms.params(pan, c)?.let { pan.program.cost(it) } ?: 0L } } }
        println("S3 at the check (modeled, the DSL's calculator, DocumentFiguresShellTest): a band of $lo px, 1 B a pixel, ${visible + 5} lines a step at 480: " +
            "C ${"%,d".format(worst)} u (${"%.1f".format(worst * 100.0 / wm.damage.core.motion.Motion.BUDGET_CAP)} % of the cap)")
        val made = ms.remake(motion(true), MainLocalCheck.effectsAt(true))
        val no = assertIs<ListStaging.Remake.NoRoom>(made, "the re-make with Trails is refused")
        assertTrue(no.records && "80 %" in no.why, "a records refusal naming the check: ${no.why}")
        val e = assertFailsWith<LintError> { stage(lo, true) }
        assertTrue("80 %" in (e.message ?: ""), "the next staging refused, the check named: ${e.message}")
    }
}
