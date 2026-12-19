package wm.damage.core

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import wm.damage.core.comp.CachedText
import wm.damage.core.content.LocalContent
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.ImageDecoder
import wm.damage.core.gfx.Level
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.Slide
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.Transport
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.windows.reader.ReaderGlasses
import wm.damage.core.windows.reader.ReaderWindow

/**
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC. SCR S1b: the pictures in a
 * book on the glasses' Reader. The layout reads their sizes from the headers (Z); pixels are made off the shell's loop, one
 * at a time, for the figures near the place, and dropped far from it; a notch into a picture sends the translation first
 * and the picture's strip after it (G). Books and pictures are made here; nothing is read from any book folder.
 */
internal class FakePictures : ImageDecoder {
    val sizes = AtomicInteger()
    /** The seeds of the pictures decoded, in order, and on which threads. */
    val decoded = CopyOnWriteArrayList<Int>()
    val threads = CopyOnWriteArrayList<String>()
    private val running = AtomicInteger()
    val mostAtOnce = AtomicInteger()
    /** While set, a decode waits for it. */
    @Volatile var hold: CountDownLatch? = null
    @Volatile var fail: Throwable? = null

    private fun dims(b: ByteArray) = ImageDecoder.Size(((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF), ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF))
    override fun size(bytes: ByteArray): ImageDecoder.Size? { sizes.incrementAndGet(); return dims(bytes).takeIf { it.w > 0 } }
    override fun decode(bytes: ByteArray): ImageDecoder.Decoded? {
        decoded += bytes[4].toInt(); threads += Thread.currentThread().name
        val n = running.incrementAndGet(); mostAtOnce.accumulateAndGet(n, ::maxOf)
        try {
            hold?.await()
            fail?.let { throw it }
            val s = dims(bytes)
            if (s.w == 0 || bytes[5].toInt() != 0) return null
            val r = java.util.Random(bytes[4].toLong())
            return ImageDecoder.Decoded(s.w, s.h, ByteArray(s.w * s.h).also { r.nextBytes(it) })
        } finally { running.decrementAndGet() }
    }

    companion object {
        /** A picture file of this decoder: [w] x [h] noise; [bad]: its header reads and its pixels do not. */
        fun picture(w: Int, h: Int, seed: Int, bad: Boolean = false): ByteArray =
            byteArrayOf((w shr 8).toByte(), w.toByte(), (h shr 8).toByte(), h.toByte(), seed.toByte(), if (bad) 1 else 0)

        /** A book: [before] paragraphs, then each picture followed by [between] paragraphs, one line each. */
        fun book(file: Path, pictures: List<ByteArray>, before: Int, between: Int, title: String = "Pictures"): Path {
            fun paras(n: Int, tag: String) = (1..n).joinToString("") { "<p>Line $it $tag of it, with some words</p>" }
            val body = paras(before, "before") + pictures.indices.joinToString("") { """<img src="img/f$it.png"/>""" + paras(between, "after $it") }
            return EpubFixture.write(file, listOf("a.xhtml" to body), pictures.withIndex().associate { (i, b) -> "img/f$i.png" to b }, title = title)
        }
    }
}

class ReaderFiguresTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = Files.createTempDirectory("damage-reader-figures")
    private val books = Files.createDirectories(dir.resolve("books"))
    private val pics = FakePictures()

    @AfterTest
    fun tearDown() {
        pics.hold?.countDown()
        scope.cancel()
        dir.toFile().deleteRecursively()
    }

    private class Svc : ReaderServices() {
        val renders = AtomicInteger()
        /** A message lost at a session's end (§72). */
        @Volatile var loseMessages = false
        @Volatile var height = 384
        override fun docContentHeight(): Int = height
        override fun requestRender(window: DamageWindow) { renders.incrementAndGet() }
        override fun runOnShell(key: String, action: () -> Unit) { if (!loseMessages) runOnShell(action) }
    }
    private val svc = Svc()

    private suspend fun open(name: String = "Pictures"): ReaderGlasses {
        val content = LocalContent(books)
        val g = ReaderWindow(FakeText(), content, scope, pics)
        g.onRegistered(svc)
        val id = content.library().single { it.title == name }.id
        readerAwait("the shelf") { svc.onLoop { g.open("book:$id") } }
        readerAwait("$name opens (${g.title()})") { svc.onLoop { g.title().contains("$name · p.") } }
        return g
    }
    private fun ReaderGlasses.docView() = svc.onLoop { view() as WindowView.DocView }
    /** What the page shows now: the 21 lines (384 / 18) from the place. */
    private fun ReaderGlasses.page(): Gray8 = svc.onLoop {
        val v = view() as WindowView.DocView
        Gray8(596, 21 * v.lineHeight).also { g ->
            for (i in 0 until 21) if (v.model.topLine + i < v.lineCount()) v.paintLine(g, v.model.topLine + i, Rect(0, i * v.lineHeight, g.w, v.lineHeight))
        }
    }
    private fun ReaderGlasses.goTo(line: Int) = svc.onLoop { (view() as WindowView.DocView).model.topLine = line; view(); Unit }
    private fun ReaderGlasses.held() = svc.onLoop { figuresHeld() }
    private fun Gray8.levels(r: Rect): Set<Int> = (r.y until r.bottom).flatMap { y -> (r.x until r.right).map { x -> this[x, y] } }.toSet()

    // FakeText's line is 12 + 4 + 2 = 18 px. 600 x 300 goes to 528 x 264: 15 lines (270 px), one blank line after it.
    private val one = { i: Int -> FakePictures.picture(600, 300, i + 1) }

    @Test
    fun theLayoutReadsTheHeadersAndDecodesNothing(): Unit = runBlocking {
        FakePictures.book(books.resolve("p.epub"), List(12, one), before = 60, between = 30)
        val v = open().docView()
        assertEquals(12, pics.sizes.get(), "one header a picture")
        assertEquals(2 * 60 + 12 * (15 + 1 + 2 * 30) - 1, v.lineCount(), "today's lines: a paragraph is two, a picture its rows and a blank, the last blank dropped")
        delay(100)
        assertEquals(emptyList(), pics.decoded.toList(), "the first picture is 120 lines away: nothing is decoded")
    }

    @Test
    fun thePixelsNearThePlaceAreMadeOneAtATimeOffTheLoopAndDroppedFarFromIt(): Unit = runBlocking {
        FakePictures.book(books.resolve("p.epub"), List(12, one), before = 60, between = 8)       // a picture every 32 lines
        val g = open()
        g.goTo(120 + 4 * 32)                    // picture 4's first line is the top one; 3 ends 17 lines above, 5 begins 11 below
        readerAwait("the pictures within two screens (42 lines): ${g.held()}") { g.held() == listOf(3, 4, 5) }
        delay(100)
        assertEquals(3, pics.decoded.size, "each once, 2 and 6 are further: ${pics.decoded}")
        assertEquals(5, pics.decoded.first(), "the one on the screen first (its seed is 5)")
        assertEquals(1, pics.mostAtOnce.get(), "one decode at a time")
        assertTrue(pics.threads.none { it == Thread.currentThread().name }, "never on the loop: ${pics.threads}")
        g.goTo(120 + 8 * 32)
        readerAwait("the new place's, and those within six screens (126 lines) kept: ${g.held()}") { g.held() == listOf(4, 5, 7, 8, 9) }
        g.goTo(120 + 11 * 32)
        readerAwait("the end's: ${g.held()}") { g.held() == listOf(7, 8, 9, 10, 11) }
        assertEquals(8, pics.decoded.size, "none twice: ${pics.decoded}")
    }

    /** SCR S3 (`FIRMWARE.md` §8.9 "A document on text rows"): at eight lines on screen a figure's line with its pixels is
     *  a line the glasses may stage and its frame is not; and its pixels are kept as far as a bound window reaches (64
     *  lines round the screen) — 56 lines away they stay, 83 away they go. Unfixed: no figure line was stageable, and the
     *  pixels went past 48 lines while a window could still hold the figure's lines. */
    @Test
    fun aFiguresLinesWithPixelsAreStageableAndKeptAcrossTheWindowsReach_S3(): Unit = runBlocking {
        FakePictures.book(books.resolve("p.epub"), List(2, one), before = 60, between = 8)       // at 120 and at 152
        svc.height = 8 * 18
        val g = open()
        g.goTo(120)
        readerAwait("the picture on the screen: ${g.held()}") { g.held() == listOf(0) }
        val v = g.docView()
        assertTrue(svc.onLoop { v.textLine(0) && v.textLine(120) && v.textLine(134) }, "text and a figure's lines with pixels: stageable")
        assertTrue(svc.onLoop { !v.textLine(152) && !v.picture(152) }, "a figure not decoded (25 lines away) is its frame: not staged")
        g.goTo(57)                              // the picture 56 lines below the screen's last line
        assertEquals(listOf(0), g.held(), "kept within a window's reach")
        g.goTo(30)                              // 83 lines
        assertEquals(emptyList(), g.held(), "dropped past it")
    }

    /** SCR S1F: at eight lines on screen (his height) and five a notch the asking reaches one notch further than page staging,
     *  so the notch that brings a picture into the staged reach finds its pixels there and the strip staged for it is used.
     *  Unfixed: asked within 16 lines where 20 are needed — only one place of the five was in time. */
    @Test
    fun theNotchThatBringsAPictureIntoTheStagedReachFindsItsPixels(): Unit = runBlocking {
        FakePictures.book(books.resolve("p.epub"), List(2, one), before = 60, between = 8)       // at 120 and at 152
        svc.height = 8 * 18
        val g = open()
        val late = ArrayList<Int>()
        for (below in 23..27) {                 // the second picture's first line, counted from the top line before the notch
            g.goTo(0)
            assertEquals(emptyList(), g.held(), "a fresh start")
            g.goTo(152 - below)
            readerAwait("the earlier picture, on the screen: ${g.held()}") { 0 in g.held() }
            assertNotNull(svc.onLoop { g.docView().contentKey() }, "before the notch the second one is outside the reach ($below)")
            val end = System.currentTimeMillis() + 5_000
            while (1 !in g.held() && System.currentTimeMillis() < end) delay(10)       // its decode, if this place asks for it
            if (svc.onLoop { g.doc().topLine += 5; g.docView().contentKey() } == null) late += below
            readerAwait("it lands there at the latest: ${g.held()}") { 1 in g.held() }          // none in flight into the next round
        }
        assertEquals(emptyList(), late, "places whose notch found a picture without pixels")
    }

    @Test
    fun aFrameStandsUntilThePixelsLandAndThePlaceAndTheLinesDoNotMove(): Unit = runBlocking {
        pics.hold = CountDownLatch(1)
        FakePictures.book(books.resolve("p.epub"), listOf(one(0)), before = 60, between = 60)
        val g = open()
        val lines = g.docView().lineCount()
        assertNotNull(svc.onLoop { g.docView().contentKey() }, "no picture in the staged reach: the layout is the key")
        g.goTo(118)                             // two text lines, then the picture's 15
        readerAwait("the decode is asked") { pics.decoded.size == 1 }
        assertNull(svc.onLoop { g.docView().contentKey() }, "nothing is staged while the picture has only its frame")
        val x0 = (596 - 528) / 2 / 4 * 4
        val frame = g.page()
        val inside = Rect(x0 + 2, 38, 524, 260)
        assertEquals(setOf(0), frame.levels(inside), "a frame, nothing in it")
        for (edge in listOf(Rect(x0, 36, 528, 2), Rect(x0, 36 + 262, 528, 2), Rect(x0, 36, 2, 264), Rect(x0 + 526, 36, 2, 264)))
            assertEquals(setOf(Level.FAINT), frame.levels(edge), "the frame is the picture's exact size: $edge")
        val renders = svc.renders.get()
        pics.hold!!.countDown()
        readerAwait("the pixels land and a render is asked") { g.held() == listOf(0) && svc.renders.get() > renders }
        assertTrue(g.page().levels(inside).size > 4, "the picture")
        assertEquals(118, g.doc().topLine); assertEquals(lines, g.docView().lineCount())
        val key = svc.onLoop { g.docView().contentKey() }
        assertNotNull(key); assertSame(key, svc.onLoop { g.docView().contentKey() })
    }

    @Test
    fun aLateAnswerForAnOldLayoutOrAClosedBookChangesNothing(): Unit = runBlocking {
        FakePictures.book(books.resolve("p.epub"), listOf(one(0)), before = 60, between = 60)
        FakePictures.book(books.resolve("q.epub"), listOf(one(7)), before = 60, between = 60, title = "Others")
        val g = open()
        val first = CountDownLatch(1); pics.hold = first
        g.goTo(118)
        readerAwait("the first layout's decode") { pics.decoded.size == 1 }
        svc.width = 500
        svc.onLoop { g.onLayoutChanged() }
        readerAwait("the new layout") { g.laidOutWidth() == 500 }
        svc.onLoop { g.view() }
        assertEquals(1, pics.decoded.size, "one at a time, also across layouts")
        val second = CountDownLatch(1); pics.hold = second
        first.countDown()
        readerAwait("the new layout asks its own") { pics.decoded.size == 2 }
        assertEquals(emptyList(), g.held(), "the old layout's pixels are not the new one's")
        // another book while it decodes
        assertTrue(svc.onLoop { g.back() })
        val id = LocalContent(books).library().single { it.title == "Others" }.id
        assertTrue(svc.onLoop { g.open("book:$id") })
        readerAwait("the other book (${g.title()})") { g.title().startsWith("Others · p.") }
        second.countDown(); pics.hold = null
        delay(150); svc.onLoop { g.view() }
        assertEquals(emptyList(), g.held(), "the closed book's picture is not in this one")
        assertEquals(2, pics.decoded.size, "and this one's is 120 lines away")
        g.goTo(118)
        readerAwait("the other book's own") { g.held() == listOf(0) && pics.decoded.last() == 8 }
    }

    @Test
    fun aPictureWhosePixelsFailKeepsItsRowsSaysSoAndIsAskedAgainAtTheNextLayoutOnly(): Unit = runBlocking {
        for ((what, bytes, thrown) in listOf(Triple("a decoder's null", FakePictures.picture(600, 300, 1, bad = true), null),
            Triple("out of memory", one(0), OutOfMemoryError("test: 49 MB")))) {
            pics.decoded.clear(); pics.fail = thrown
            FakePictures.book(books.resolve("p.epub"), listOf(bytes), before = 60, between = 60)
            val g = open()
            svc.width = 560
            val lines = g.docView().lineCount()
            assertEquals(2 * 60 + 15 + 1 + 2 * 60 - 1, lines, "$what: the rows its header gave")
            g.goTo(118)
            readerAwait("$what: the rows say so") { Level.BODY in g.page().levels(Rect(16, 36, 300, 18)) }
            repeat(20) { g.page() }
            delay(50)
            assertEquals(1, pics.decoded.size, "$what: not asked on every paint")
            assertEquals(lines, g.docView().lineCount()); assertEquals(118, g.doc().topLine)
            assertNotNull(svc.onLoop { g.docView().contentKey() }, "$what: what stands there is fixed, so it may be staged")
            svc.width = 540
            svc.onLoop { g.onLayoutChanged() }
            readerAwait("$what: the new layout") { g.laidOutWidth() == 540 }
            g.goTo(g.doc().topLine)
            readerAwait("$what: asked again there") { pics.decoded.size == 2 }
            svc.width = 560
        }
    }

    @Test
    fun aLandingWhoseMessageIsLostIsTakenAtTheNextLookAtTheView(): Unit = runBlocking {
        FakePictures.book(books.resolve("p.epub"), List(2, one), before = 60, between = 8)
        val g = open()
        svc.loseMessages = true
        g.goTo(118)
        readerAwait("both pictures, by looks alone") { svc.onLoop { g.view() }; g.held() == listOf(0, 1) }
    }

    // ------------------------------------------------------------------ G, over a real shell
    private class Spy(private val inner: Transport) : Transport by inner {
        private val flushes = ArrayList<FlushRequest>()
        override suspend fun submit(flush: FlushRequest): Long { synchronized(flushes) { flushes.add(flush) }; return inner.submit(flush) }
        fun all() = synchronized(flushes) { flushes.toList() }
    }

    private inner class ShellRig {
        val sim = GlassFirmwareSim().also { it.damageContract = 2 }
        val spy = Spy(SimTransport(sim, scope, SimTransport.Timing(instant = true)))
        val text = CachedText(GlyphyText())
        val shell = Shell(text, spy, Persistence(dir.resolve("state.json")), dir.resolve("journal.jsonl"), scope, wallClock = HELD_CLOCK)
        val reader = ReaderWindow(text, LocalContent(books), scope, pics)

        suspend fun settle(what: String) = waitUntil(10_000, 5, { "$what: ${shell.quiescenceReport()}" }) { shell.isQuiescent() }
        suspend fun up(line: Int) {
            shell.register(reader); shell.start(); settle("start")
            shell.updateSettings { it.copy(cachedText = "on", pageStaging = "off") }; settle("settings")
            shell.services.runOnShell { shell.services.openWindow("reader", "book:" + LocalContent(books).library().single().id) }
            waitUntil(10_000, 10, { "the book opens: ${shell.onLoop { reader.title() }}" }) { shell.onLoop { reader.title() }.contains("· p.") }
            waitUntil(10_000, 10, { "the faces go live" }) { shell.cachedTextActive && shell.cachedFontsLive.isNotEmpty() }
            go(line)
        }
        suspend fun go(line: Int) {
            shell.services.runOnShell { reader.doc().topLine = line; shell.services.requestRender(reader) }
            settle("at $line")
            waitUntil(10_000, 10, { "the atlas rests" }) { !shell.cacheWorkInFlight && shell.atlasExtensionsLive == shell.atlasExtensionsQueued }
            settle("at $line, the atlas whole")
        }
        suspend fun notch(): List<FlushRequest> {
            val n = spy.all().size
            shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); settle("notch")
            return spy.all().drop(n).filter { f -> f.ops.none { it is DisplayOp.CacheWrite2 || it is DisplayOp.CacheWrite } }
        }
        fun assertGlassMatchesBelief(what: String) {
            for (left in booleanArrayOf(true, false)) {
                val e = shell.comp.expectedLens(left); val ctx = if (left) sim.left else sim.right
                var diffs = 0
                for (y in 0 until 480) for (x in 0 until 640) {
                    val b = ctx.panel[y * ctx.stride + (x shr 1)].toInt() and 0xFF
                    if (minOf(15, (e[x, y] + 8) / 17) != (if (x and 1 == 0) b shr 4 else b and 0x0F)) diffs++
                }
                assertEquals(0, diffs, "$what: ${if (left) "L" else "R"} belief != glass")
            }
        }
    }
    private fun pixels(f: FlushRequest): Int = f.ops.sumOf { when (it) { is DisplayOp.Delta -> it.payload.size; is DisplayOp.StereoPair -> it.payload.size; else -> 0 } }
    private fun shape(fs: List<FlushRequest>) = fs.joinToString(" | ") { f -> f.ops.joinToString(" ") { if (it is DisplayOp.Delta) "D${it.box}(${it.payload.size})" else it::class.simpleName!! } }
    private fun moves(f: FlushRequest) = f.ops.any { it is DisplayOp.Copy || it is DisplayOp.CopyPair }

    @Test
    fun aNotchIntoAPictureSendsTheTranslationFirstAndTheStripAfterIt(): Unit = runBlocking {
        FakePictures.book(books.resolve("p.epub"), listOf(one(0)), before = 60, between = 60)
        val rig = ShellRig()
        rig.up(20)
        val visible = (rig.shell.layout.content.h - 32) / 18
        // a text notch is as before: the strip rides the translation as draws, no blank
        val text = rig.notch()
        assertTrue(moves(text.first()) && text.first().ops.any { it is DisplayOp.DrawText2 }, "a text strip rides the translation: ${shape(text)}")
        // the next notch's five lines are the picture's first five
        rig.go(120 - visible)
        waitUntil(10_000, 10, { "the picture is there" }) { rig.shell.onLoop { rig.reader.figuresHeld() } == listOf(0) }
        rig.settle("before the notch")
        val f = rig.notch()
        assertTrue(f.size >= 2 && moves(f[0]), "a translation and more: ${shape(f)}")
        assertTrue(pixels(f[0]) >= 400 && pixels(f[0]) * 4 < pixels(f[1]), "the first flush is the copy and the strip with the picture coarse (4×4 blocks), not blank: ${shape(f)}")
        assertTrue(pixels(f[1]) > 4_000, "the strip's pixels follow in the next: ${shape(f)}")
        rig.assertGlassMatchesBelief("after the notch into a picture")
        // Slide fill = whole: his word that no strip is sent blank holds for a picture too
        rig.shell.updateSettings { it.copy(slideFill = "whole") }; rig.settle("whole")
        val w = rig.notch()
        assertTrue(moves(w[0]) && w[0].ops.any { it is DisplayOp.Delta && it.box.w * it.box.h >= Slide.SPLIT_FILL_PX } && pixels(w[0]) > 4_000, "whole: the strip is in the translation's flush: ${shape(w)}")
        rig.assertGlassMatchesBelief("after the whole notch")
        // a tap right behind a notch: the actions level composes over a strip that may still be owed
        rig.shell.updateSettings { it.copy(slideFill = "auto") }; rig.settle("auto")
        rig.shell.services.runOnShell { rig.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); rig.shell.postGesture(EvenHubMsg.EV_CLICK) }
        rig.settle("a tap behind a notch")
        rig.assertGlassMatchesBelief("the actions over an owed strip")
        rig.shell.stop()
    }
}
