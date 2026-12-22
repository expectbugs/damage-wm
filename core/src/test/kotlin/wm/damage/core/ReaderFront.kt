package wm.damage.core

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import wm.damage.core.app.LocalWindowSource
import wm.damage.core.app.MemoryRecord
import wm.damage.core.content.BookMeta
import wm.damage.core.content.ContentProvider
import wm.damage.core.content.LocalContent
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.ImageDecoder
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.WindowView
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.windows.reader.ReaderCore
import wm.damage.core.windows.reader.ReaderGlasses

/** The rig's cached text, which exists only once the rig does: the window is built before it, and draws through it. */
internal class LateText(@Volatile var t: TextRasterizer) : TextRasterizer {
    /** Run before each measure. */
    @Volatile var before: () -> Unit = {}
    override fun measure(text: String, font: FontSpec): Int { before(); return t.measure(text, font) }
    override fun metrics(font: FontSpec) = t.metrics(font)
    override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) = t.draw(surface, x, y, text, font, level)
    override fun covers(text: String, font: FontSpec) = t.covers(text, font)
    override fun kern(a: Char, b: Char, font: FontSpec) = t.kern(a, b, font)
}

/**
 * The real Reader ([ReaderGlasses]) in front of a made-up book, by the real shell in the firmware model at ladder stage 6 and
 * 352 ([WindowListShellTest]'s rig on a bit-12 build), its work on `Dispatchers.IO` held to the stepped clock. The book is
 * [paras] paragraphs of one line, with a [picture] file after [pictureAfter] of them, read by [decoder]; Reader draws in [face]
 * under its own Settings rows' style, as in the app. Context for the reader: Adam's own glasses on his own firmware fork;
 * nothing here contacts a device or reads a real book.
 */
internal open class ReaderFront(paras: Int, pictureAfter: Int?, decoder: (tick: () -> Unit) -> ImageDecoder, picture: (Int, Int) -> ByteArray,
                                face: TextRasterizer = CodeFace(), others: List<DamageWindow> = emptyList()) {
    val vt = RigTime.current()
    private val base = vt.newScope()
    private val dir: Path = Files.createTempDirectory("damage-reader-front")
    private val books: Path = Files.createDirectories(dir.resolve("books"))
    private val text = LateText(face)
    init {
        fun p(i: Int) = "<p>Line $i of the test text, with a few words</p>"
        val body = if (pictureAfter == null) (1..paras).joinToString("") { p(it) }
            else (1..pictureAfter).joinToString("") { p(it) } + """<img src="img/f0.png"/>""" + (pictureAfter + 1..paras).joinToString("") { p(it) }
        EpubFixture.write(books.resolve("t.epub"), listOf("a.xhtml" to body),
            if (pictureAfter == null) emptyMap() else mapOf("img/f0.png" to picture(320, 120)), title = "Test")
    }
    /** Reader's own scope: every launch of Reader's is on `Dispatchers.IO` (its scan, a book's load and layout, a
     *  figure's decode, a restore), so a child of this job running is Reader's work off the rig's clock. */
    private val readerJob = SupervisorJob(base.coroutineContext[Job])
    private val readerScope = CoroutineScope(base.coroutineContext + readerJob)
    private val testThread = Thread.currentThread()
    private val gate = Object()
    private var holding = false
    private var wrapsHeld = false
    /** While [on], a layout Reader asks for does not land: its work waits at its first measure, and the clock goes on without it. */
    fun holdWraps(on: Boolean) = synchronized(gate) { wrapsHeld = on; (gate as Object).notifyAll() }
    /** Called by Reader's work off the clock at its first read of the shelf, a book or a picture: it waits for the rig's
     *  next hold, so it never ends inside the instant that began it (where it would race the loop's other tasks). */
    private fun tick() { if (Thread.currentThread() !== testThread) synchronized(gate) { while (!holding) (gate as Object).wait() } }
    private val content = object : ContentProvider {
        val inner = LocalContent(books)
        override fun library(): List<BookMeta> { tick(); return inner.library() }
        override fun library(fresh: Boolean): List<BookMeta> { tick(); return inner.library(fresh) }
        override fun openBook(id: String): Path { tick(); return inner.openBook(id) }
        override fun invalidate(id: String) = inner.invalidate(id)
    }
    private val core = ReaderCore(content, readerScope)
    /** As `ReaderWindow` builds it, its record's ops on the rig's executor. */
    val reader = ReaderGlasses(text, core, LocalWindowSource(core, MemoryRecord(ReaderCore.ACTIONS, executor = vt.recordExecutor)), readerScope, decoder(::tick))
    val r = WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = face, extra = listOf<DamageWindow>(reader) + others, vt = vt,
        through = { SteadyLink(it) }).also { text.t = it.ct }
    init { text.before = { if (Thread.currentThread() !== testThread) synchronized(gate) { while (wrapsHeld) (gate as Object).wait() } } }
    init {
        // each tick of the stepped clock lets Reader's waiting work go and waits here, on the wall, until none of it is
        // running: each lands at the first tick after it began, whatever it took, so two dumps are alike
        r.scope.launch { while (true) { holdForIo(); delay(1) } }
    }
    private fun holdForIo() {
        val end = System.nanoTime() + 60_000_000_000L
        synchronized(gate) { if (wrapsHeld) return; holding = true; (gate as Object).notifyAll() }
        try {
            while (readerJob.children.any { it.isActive }) {
                check(System.nanoTime() < end) { "Reader's work on Dispatchers.IO still running after 60 s on the wall" }
                Thread.sleep(1)
            }
        } finally { synchronized(gate) { holding = false } }
    }
    fun doc(): WindowView.DocView = r.onLoop { reader.view() as WindowView.DocView }
    fun staging(): ListStaging = r.onLoop { r.shell.windowListBinding.staging } ?: error("no staging")

    /** The session with nothing under way, before what a test does. */
    open suspend fun quiet(what: String) = r.done(what)

    /** The shell up, the book open with [top] its top line, bound with [top] a cursor of the staged window. */
    private var opened = false
    suspend fun open(top: Int) {
        if (!opened) {
            opened = true
            r.up()
            val id = LocalContent(books).library().single().id
            r.onLoop { r.shell.services.openWindow("reader", "book:$id") }
            r.until("the book open") { "· p." in r.onLoop { reader.title() } }
            r.done("the book open")
        }
        r.onLoop { (reader.view() as WindowView.DocView).model.topLine = top; r.shell.services.requestRender(reader) }
        r.done("at line $top")
        r.until("bound at line $top") { r.onLoop { r.shell.windowListBinding.staging?.window?.cursorOf(top) != null && r.shell.windowBoundForTest().first != null } }
        r.windowBound("the book at line $top")
        quiet("the session")
    }
    fun close() { holdWraps(false); base.cancel(); r.close(); dir.toFile().deleteRecursively() }
}
