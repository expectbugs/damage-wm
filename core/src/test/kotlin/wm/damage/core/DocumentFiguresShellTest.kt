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

/**
 * Stage SCR S3 (`FIRMWARE.md` §8.9 "A document on text rows", §7.11 "A figure's coarse picture"): a scrolled document's
 * figures at ladder stage 6 and in the phone's flush, by the real shell in the firmware model ([WindowListShellTest]'s rig
 * on a bit-12 build) at his height, 352: a picture line with its pixels staged as one PIECE and drawn by the glasses;
 * a run grown by a landing; the window's ladder past 32; the coarse picture first where the phone draws; and the re-make
 * a document's check refuses. The pictures are made here (bands of noise, one level a pixel: 1 B a pixel of RLE).
 * Context for the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device.
 */
class DocumentFiguresShellTest {
    private val lists = WindowListShellTest()

    /** A document of [n] lines at Reader's line (30 px) and notch (5): prose, and [pics] lines painted as a picture with its
     *  pixels — a band of noise [picW] px wide, which the glasses may stage — and, until [landed], [later] lines painted as a
     *  frame (a figure not decoded yet: no picture, not staged); landed, those are pictures too. [hook]: an end hook. */
    internal class FigWin(@Volatile var n: Int, private val pics: Set<Int> = emptySet(), private val later: Set<Int> = emptySet(),
                          private val picW: Int = 200, private val hook: Boolean = false, @Volatile var local: Boolean = true) :
        DamageWindow("doc", "Book", IconKind.FILES) {
        lateinit var tx: TextRasterizer
        @Volatile var model = DocModel()
        @Volatile var landed = false
        private val face = FontSpec(Face.SYSTEM, 18)
        fun picture(i: Int) = i in pics || landed && i in later
        override fun title() = "Book"
        override fun view(): WindowView = WindowView.DocView(model, { n }, 30, { g, i, r -> paint(g, i, r) }, {}, { 5 }, { false },
            onPastEnd = if (hook) { {} } else null, picture = { picture(it) }, local = local,
            textLine = { it !in later || landed })
        private fun paint(g: Gray8, i: Int, r: Rect) {
            if (picture(i)) { for (y in r.y until r.bottom) for (x in r.x + 32 until r.x + 32 + picW) g[x, y] = noise(x, y - r.y, i); return }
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

    /** Pin: a document whose window of 64 and of 32 lines does not fit the space (a 28-line figure, Reader's tallest fit,
     *  at about 5.5 KB a line) is staged at 16, each step said; the top line stands where a notch down lands inside the
     *  window, and the glasses draw it. A document with an end hook (Tmux's history's form) keeps its count, its lines
     *  less the last, at every rung. Unfixed: 48, then 32, then not bound. */
    @Test
    fun aDocumentsWindowGoesPast32To16AndItsHookedCountHolds_S3(): Unit = virtualTest {
        val win = FigWin(200, pics = (60..87).toSet(), hook = true).also { it.model.topLine = 58 }
        val r = rig(win)
        try {
            r.up()
            r.open("doc")
            r.windowBound("the document at the tall figure")
            val ms = staging(r)
            val w = assertNotNull(ms.window)
            val tried = r.notes("liststage").filter { "is tried" in it }
            println("S3 the ladder at 352 (simulator, measured, DocumentFiguresShellTest): ${tried.map { it.substringAfterLast("— ") }}; bound at ${w.size} lines, ${ms.bytes} B")
            assertTrue(tried.any { "a window of 32 is tried" in it } && tried.any { "a window of 16 is tried" in it }, "each rung said: $tried")
            assertTrue(tried.all { "of its 199 rows" in it }, "the hooked count, its lines less the last, at every rung: $tried")
            assertEquals(199, w.total, "the hooked count at the staged rung")
            assertTrue(w.size <= 16, "a window past 32: ${w.size}")
            assertEquals(58, w.rowAt(r.row()), "the top line")
            assertTrue(r.row() + 5 < ms.count, "a notch down lands inside the window (cursor ${r.row()} of ${ms.count})")
            // a window of 16 is due after one notch (its margin is the notch): the glasses draw it, then the window moves
            r.done("before the notch")
            val at = r.right.size
            val s = r.fire(CfwModes.EV_UPROLL)
            r.until("the top line moved from 58") { r.onLoop { win.model.topLine } != 58 }
            delay(1_500)
            r.done("after the notch")
            assertEquals(63, r.onLoop { win.model.topLine })
            assertTrue(r.since(at).any { ss -> ss.any { r.isCommit(it, s) } }, "a notch down onto the figure, drawn by the glasses: a COMMIT of its S")
            val c = r.row()
            assertEquals(63, r.onLoop { r.shell.windowListBinding.staging?.window?.rowAt(c) }, "the window round the top line after it")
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
            // DAMAGE_S3_PNG names a directory: RIGHT's panel with the figure coarse, then whole, at 1× (640×480)
            System.getenv("DAMAGE_S3_PNG")?.let { dir ->
                val d = java.io.File(dir).also { it.mkdirs() }
                png(panels[i], java.io.File(d, "figure-coarse.png")); png(panels.last(), java.io.File(d, "figure-full.png"))
                println("S3 wrote ${d.absolutePath}/figure-coarse.png and figure-full.png (${panels.last().w}×${panels.last().h}, simulator)")
            }
            println("S3 a compose with a figure in view at 352 (simulator, measured, DocumentFiguresShellTest): ${r.right.drop(at).map { it.size }} B")
            val again = shown(r, rects, "the same place again") { r.onLoop { r.shell.composeContent() } }
            assertEquals(listOf(full), again, "nothing coarse where the glasses show the picture")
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
