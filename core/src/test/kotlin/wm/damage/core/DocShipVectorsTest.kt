package wm.damage.core

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import wm.damage.core.content.BookMeta
import wm.damage.core.content.ContentProvider
import wm.damage.core.content.LocalContent
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.ImageDecoder
import wm.damage.core.local.BoundList
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.WindowListCheck
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.Pb
import wm.damage.core.wire.SettingsMsg
import wm.damage.core.app.LocalWindowSource
import wm.damage.core.app.MemoryRecord
import wm.damage.core.windows.reader.ReaderCore
import wm.damage.core.windows.reader.ReaderGlasses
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
 * The `v6-doc-*` inputs (`FIRMWARE.md` §7.11 "A document", §8.9 "A document on text rows"): a scrolled document's ship
 * acts — what the real shell sends both lenses while the real Reader and Tmux windows are in front at ladder stage 6
 * (bound lists in force), his height 352, `Trails` off — recorded from the shell over the firmware model
 * ([WindowListShellTest]'s rig on the stepped clock) and laid out as conformance-vector inputs. Reader reads a book of
 * test text made here (and a picture drawn here); Tmux reads a scripted provider. Inputs only: the fork's runner fills
 * the expectations. Context for the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device,
 * a book folder or a tmux server.
 *
 * `DAMAGE_V6_DOC=DIR` writes each act's inputs into DIR (never `firmware/vectors/`); otherwise every committed `v6-doc-*`
 * file must be exactly its writer's inputs, and every act must be committed once one is. Each act is a test of its own,
 * so one act can be made again alone (`--tests '*DocShipVectorsTest.tmuxLive_S5'`).
 */
class DocShipVectorsTest {
    @Test
    fun readerText_S5(): Unit = virtualTest { DocShipVectors.hold(DocShipVectors.readerText()) }

    @Test
    fun readerFigure_S5(): Unit = virtualTest { DocShipVectors.hold(DocShipVectors.readerFigure()) }

    @Test
    fun tmuxHistory_S5(): Unit = virtualTest { DocShipVectors.hold(DocShipVectors.tmuxHistory()) }

    @Test
    fun tmuxLive_S5(): Unit = virtualTest { DocShipVectors.hold(DocShipVectors.tmuxLive()) }

    /** The committed `v6-doc-*` files are the writer's acts, all of them once any is there. */
    @Test
    fun theCommittedDocumentActsAreTheWritersActs_S5() {
        val committed = DocShipVectors.committed() ?: return
        if (committed.isEmpty()) { println("DocShipVectorsTest: no v6-doc input committed yet"); return }
        assertEquals(DocShipVectors.NAMES.toSet(), committed.keys, "the committed v6-doc inputs are the writer's acts")
    }
}

/** The writer of the `v6-doc-*` inputs ([DocShipVectorsTest]). */
internal object DocShipVectors {
    const val PREFIX = "v6-doc-"
    val NAMES = listOf("${PREFIX}reader-text-352", "${PREFIX}reader-fig-352", "${PREFIX}tmux-hist-352", "${PREFIX}tmux-live-352")
    /** The rig's model: bit 12 (text rows) on the C3 bits, as every stage-6 ship act's ([ShipVectors]). */
    private const val RIG_FEATURES = 0x1dff
    /** The builds the inputs list: the C4 build's (`ConformanceVectorTest`'s §8.10 check for a `v6-` file) and its two
     *  successors the censuses ask, as [ShipVectors.ROWS_SETS]. */
    private val SETS = ShipVectors.ROWS_SETS
    private const val ACT_TICK = 2000L
    private const val LIST = WindowListCheck.LIST

    class Act(val name: String, val vector: JsonObject, val notes: List<String>)

    /** An image RIGHT was handed or an input both lenses took, at the engine progress RIGHT's model held then; [note] says
     *  what the act was doing. */
    private class Event(val msg: ByteArray?, val input: LongArray?, val progress: Int, val act: Boolean, val note: String?)

    // ------------------------------------------------------------------------------------------- holding the files

    /** The committed `v6-doc-*` inputs by name, or null outside the repository. */
    fun committed(): Map<String, JsonObject>? {
        var d: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (d != null && !Files.isDirectory(d.resolve("firmware/vectors"))) d = d.parent
        val repo = d?.resolve("firmware/vectors") ?: return null
        return Files.list(repo).use { s -> s.filter { it.fileName.toString().startsWith(PREFIX) }.toList() }
            .associate { it.fileName.toString().removeSuffix(".json") to Json.parseToJsonElement(Files.readString(it)).jsonObject }
    }

    /** [a] written into `DAMAGE_V6_DOC`'s directory, or held against its committed file. */
    fun hold(a: Act) {
        val steps = a.vector["steps"]!!.jsonArray
        val text = a.vector.toString()
        println("${a.name}: ${steps.size} steps, ${text.length} B (simulator, measured, DocShipVectorsTest)\n${a.notes.joinToString("\n")}")
        System.getenv("DAMAGE_V6_DOC")?.let { dir ->
            val d = Path.of(dir).toAbsolutePath()
            assertTrue(Files.isDirectory(d) && !d.endsWith("vectors"), "DAMAGE_V6_DOC=$d: a directory, never the vectors'")
            Files.writeString(d.resolve("${a.name}.json"), text)
            println("DocShipVectorsTest: ${a.name} written to $d")
            return
        }
        val committed = committed() ?: return
        if (committed.isEmpty()) { println("DocShipVectorsTest: no v6-doc input committed yet"); return }
        val c = committed[a.name] ?: throw AssertionError("${a.name}: not committed beside ${committed.keys}")
        for (k in a.vector.keys) if (k != "steps") assertEquals(a.vector[k], c[k], "${a.name}: its \"$k\"")
        val theirs = c["steps"]!!.jsonArray
        assertEquals(steps.size, theirs.size, "${a.name}: its steps")
        for (i in steps.indices) assertEquals(steps[i].jsonObject["ops"], theirs[i].jsonObject["ops"], "${a.name} step $i: its inputs")
    }

    // ------------------------------------------------------------------------------------------- the recorder

    /** The engine progress on RIGHT: the steps drawn by every motion instance, each counted at the largest d [seen] for
     *  it (slot and tag) — a closed or emptied one keeps its count. The rig's and the vector's model are read alike. */
    private fun progress(sim: GlassFirmwareSim, seen: MutableMap<Int, Int>): Int {
        val m = sim.motionForTest(Arm.RIGHT)
        for (s in m.slots.indices) {
            val i = m.slots[s] ?: continue
            val key = (s shl 16) or i.tag
            seen[key] = maxOf(seen[key] ?: 0, i.d)
        }
        return seen.values.sum()
    }

    /** The rig's images and hook inputs in order from the session's start, RIGHT's reports of the act, and each fire's
     *  outcome as the shell's bound list predicts it. Attached before the shell starts. */
    private class Recorder(val r: WindowListShellTest.Rig, val name: String) {
        val events: MutableList<Event> = java.util.Collections.synchronizedList(ArrayList())
        val lefts: MutableList<ByteArray> = java.util.Collections.synchronizedList(ArrayList())
        val reports: MutableList<DamageMsg.Applied> = java.util.Collections.synchronizedList(ArrayList())
        /** Each fire's S and the outcome the shell's list predicted (null where none was in front). */
        val predicted = ArrayList<Pair<Int, BoundList.Fire?>>()
        @Volatile var act = false
        @Volatile private var mark: String? = null
        private val seen = HashMap<Int, Int>()
        fun prog(): Int = synchronized(r.sim) { progress(r.sim, seen) }

        init {
            val prev = r.sim.imageObserver
            r.sim.imageObserver = { a, img ->
                if (a == Arm.RIGHT) events += Event(img.copyOf(), null, progress(r.sim, seen), act, mark.also { mark = null }) else lefts += img.copyOf()
                prev?.invoke(a, img)
            }
            r.t.onNotify = { a, p ->
                if (a == Arm.RIGHT && act && StartRig.sid(p) == SettingsMsg.SID) DamageMsg.parseApplied(StartRig.body(p))?.let { reports += it }
                p
            }
            r.scope.launch { while (true) { prog(); delay(1) } }
        }

        /** The next event recorded carries [what]. */
        fun say(what: String) { mark = what }

        /** A gesture on the ring: the hook on both lenses (recorded at RIGHT's progress), then its stock echo; the outcome
         *  the shell's bound list predicts, if one is in front and RIGHT holds its entries. */
        fun fire(eventId: Int, what: String): Int {
            val (l, c) = r.onLoop { r.shell.windowBoundForTest().first } to synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).lists[LIST].cursor }
            val held = r.entriesOn(Arm.RIGHT, LIST).isNotEmpty()
            val want = if (l != null && held) l.entryFor(eventId)?.let { l.predict(c, it) } else null
            val unsent = mark?.let { "$it — nothing sent to the lenses for it; then " } ?: ""
            events += Event(null, longArrayOf(CfwModes.DEV_RING.toLong(), eventId.toLong(), 0), prog(), act, unsent + what)
            mark = null
            val s = r.fire(eventId)
            predicted += s to want
            return s
        }

        /** RIGHT's motion in slot 0 drawing S [s] past its first step and short of its last. */
        fun drawing(s: Int): Boolean = synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT]?.let { it.tag == s && it.drawing && it.d >= 1 && it.d < it.T } == true }

        /** Every lens idle (no motion planned), every lane done, the shell quiescent. */
        suspend fun idle(what: String) {
            r.until("$what: the engine idle on both lenses") { synchronized(r.sim) { Arm.entries.all { r.sim.conformancePlan(it, r.vt.millis()) == MotionSim.PLAN_FOREVER } } }
            r.done(what)
        }

        /** A notch: fired, its motion's time and the shell's pace passed, everything idle. */
        suspend fun notch(eventId: Int, what: String): Int {
            val s = fire(eventId, what)
            delay(r.motionMs() + r.q() + 400)
            idle(what)
            return s
        }

        /** A burst of two: the second fired while RIGHT draws the first. */
        suspend fun burst(eventId: Int, what: String) {
            val s = fire(eventId, "$what — the first")
            r.until("$what: RIGHT draws S $s") { drawing(s) }
            fire(eventId, "$what — the second, while the first draws")
            delay(r.motionMs() + r.q() + 400)
            idle(what)
        }

        /** The act's vector: the events laid out on a fresh model, checked against the rig. */
        fun end(notes: MutableList<String>): Act {
            act = false
            val st = r.t.state.value
            val crc = synchronized(r.sim) { Arm.entries.associateWith { r.sim.shadowCrc32(it) } }
            for ((s, want) in predicted) {
                val got = reports.firstOrNull { it.s == s } ?: continue
                when (want) {
                    is BoundList.Fire.Drew -> check(got.outcome == 0 && got.cursor == want.cursor && got.prog == want.prog4 && got.params.contentEquals(want.p)) {
                        "$name: S $s reported ${got.fields}, predicted cursor ${want.cursor} prog ${want.prog4} p ${want.p?.toList()}" }
                    BoundList.Fire.Edge -> check(got.outcome == 1) { "$name: S $s reported ${got.fields}, predicted the edge" }
                    else -> {}
                }
            }
            return Act(name, vector(this, st.cacheSize / 1024, st.flagsInForce, crc, notes), notes)
        }
    }

    // ------------------------------------------------------------------------------------------- the layout

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun op(k: String, v: JsonElement) = JsonObject(mapOf(k to v))
    private fun isSettle(s: ByteArray) = s.size >= 2 && (s[0].toInt() and 0x7F) == CfwModes.MOTION_MODE && (s[1].toInt() and 0xFF) == CfwModes.MOTION_SETTLE

    /**
     * The vector of one act from [rec]'s events (as [ShipVectors]'s): each lens was handed the same images (checked); step
     * 0 the session — the lease, the cache size and flags the transport put in force, the page, every image before the act
     * — then a wake at every due tick until the engine is idle; then each event of the act its own step, placed when the
     * model's engine progress reaches the one RIGHT's held as the event reached it in the rig, with a wake at every due
     * tick of the model's plan between; the act starts at tick [ACT_TICK]. Checked on the model as laid out: no image
     * refused; RIGHT's reports of the act the rig's; after every SETTLE each lens's panel its shadow where no motion draws;
     * at the end each lens's shadow the rig's and its panel its shadow.
     */
    private fun vector(rec: Recorder, cacheKib: Int, flags: Int, finalCrc: Map<Arm, Long>, notes: MutableList<String>): JsonObject {
        val name = rec.name
        val all = rec.events.toList()
        val right = all.filter { it.msg != null }
        val lefts = rec.lefts.toList()
        check(lefts.size == right.size && lefts.indices.all { lefts[it].contentEquals(right[it].msg!!) }) {
            "$name: LEFT and RIGHT were handed different images (${lefts.size} and ${right.size})" }
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = RIG_FEATURES; it.clockIsOsTick = true }
        val seen = HashMap<Int, Int>()
        val steps = ArrayList<JsonObject>()
        var now = 1000L
        val refused = ArrayList<String>()
        val unsettled = ArrayList<String>()
        val reports = ArrayList<DamageMsg.Applied>()
        var inAct = false
        fun record(ops: List<JsonObject>) { steps += JsonObject(mapOf("ops" to JsonArray(ops), "expect" to JsonObject(emptyMap()))) }
        fun taken() {
            for ((f, b) in sim.conformanceSent(Arm.RIGHT)) if (f == DamageMsg.APPLIED_FIELD && inAct) reports += DamageMsg.parseApplied(Pb.l(f, b))!!
            check(sim.conformanceSent(Arm.LEFT).isEmpty()) { "$name: LEFT sent a notify" }
        }
        fun apply(e: Event): JsonObject = if (e.msg != null) {
            for (a in Arm.entries) if (!sim.conformanceMessage(a, e.msg, now)) refused += "step ${steps.size}: $a refused ${hex(e.msg).take(24)}… (${sim.refusalRecord(a)})"
            op("msg", JsonPrimitive(hex(e.msg)))
        } else {
            for (a in Arm.entries) sim.conformanceInput(a, e.input!![0].toInt(), e.input[1], e.input[2], now)
            op("input", JsonArray(e.input!!.map { JsonPrimitive(it) }))
        }
        fun wake(): Boolean {
            val w = Arm.entries.map { sim.conformancePlan(it, now) }.filter { it != MotionSim.PLAN_FOREVER }
            if (w.isEmpty()) return false
            now += w.min()
            for (a in Arm.entries) sim.conformanceWake(a, now)
            taken(); progress(sim, seen)
            record(listOf(op("tick", JsonPrimitive(now)), op("wake", JsonPrimitive(true))))
            return true
        }
        val head = arrayListOf(op("tick", JsonPrimitive(now)), op("lease", JsonPrimitive("acquire")))
        for (a in Arm.entries) sim.conformanceLease(a, true, now)
        head += op("cachesize", JsonPrimitive(cacheKib)); for (a in Arm.entries) sim.conformanceControl(a, DamageMsg.OP_CACHE_SIZE, cacheKib, now)
        head += op("flags", JsonPrimitive(flags)); for (a in Arm.entries) sim.conformanceControl(a, DamageMsg.OP_FLAGS_SET, flags, now)
        head += op("page", JsonPrimitive(true)); for (a in Arm.entries) sim.conformancePage(a, true)
        val session = all.filter { !it.act }
        check(session.all { it.msg != null }) { "$name: an input before the act" }
        for (e in session) head += apply(e)
        taken(); record(head)
        notes += "  step 0: the session — ${session.size} images, ${session.sumOf { it.msg!!.size }} B"
        var guard = 0
        while (wake()) check(++guard < 200) { "$name: the session's engine never went idle" }
        var first = true
        for (e in all.filter { it.act }) {
            guard = 0
            while (progress(sim, seen) < e.progress) check(wake() && ++guard < 400) {
                "$name: the model's engine never reached progress ${e.progress} (at ${progress(sim, seen)})" }
            val ops = ArrayList<JsonObject>()
            if (first) { now = maxOf(now, ACT_TICK); ops += op("tick", JsonPrimitive(now)); first = false; inAct = true }
            ops += apply(e)
            taken(); progress(sim, seen)
            e.note?.let { notes += "  step ${steps.size} (tick $now): $it" }
            record(ops)
            if (e.msg != null && ShipVectors.subs(e.msg).any { isSettle(it) }) for (a in Arm.entries)
                if (sim.motionForTest(a).slots.none { it?.drawing == true } && sim.shadowCrc32(a) != sim.panelCrc32(a)) unsettled += "step ${steps.size - 1} $a"
        }
        guard = 0
        while (wake()) check(++guard < 400) { "$name: the engine never went idle after the act" }
        check(refused.isEmpty()) { "$name: ${refused.joinToString("; ")}" }
        check(unsettled.isEmpty()) { "$name: a panel not its shadow after a SETTLE: $unsettled" }
        // field 15 is the fire's tick on the lens's clock: the rig's model reads the stepped clock's epoch time
        fun bare(l: List<DamageMsg.Applied>) = l.map { it.fields - 15 }
        check(bare(reports) == bare(rec.reports.toList())) { "$name: RIGHT's reports of the act on the model as laid out ${reports.map { it.fields }} are not the rig's ${rec.reports.map { it.fields }}" }
        for (a in Arm.entries) check(sim.shadowCrc32(a) == finalCrc[a]) { "$name: $a's shadow at the end is not the rig's" }
        for (a in Arm.entries) check(sim.shadowCrc32(a) == sim.panelCrc32(a)) { "$name: $a's panel is not its shadow at the end" }
        notes += "  the act: ${all.count { it.act && it.msg != null }} images (${all.filter { it.act && it.msg != null }.sumOf { it.msg!!.size }} B), " +
            "${all.count { it.act && it.input != null }} inputs, ${reports.size} reports (${reports.count { it.outcome == 0 }} drew, ${reports.count { it.outcome == 1 }} at the edge)"
        return JsonObject(linkedMapOf("name" to JsonPrimitive(name), "steps" to JsonArray(steps), "contract" to JsonPrimitive(2),
            "start" to JsonPrimitive("zero"), "panel" to JsonPrimitive(true), "features" to JsonArray(SETS.map { JsonPrimitive(it) })))
    }

    // ------------------------------------------------------------------------------------------- the windows

    /** The rig's cached text, which exists only once the rig does: the window is built before it, and draws through it. */
    private class LateText(@Volatile var t: TextRasterizer) : TextRasterizer {
        override fun measure(text: String, font: FontSpec) = t.measure(text, font)
        override fun metrics(font: FontSpec) = t.metrics(font)
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) = t.draw(surface, x, y, text, font, level)
        override fun covers(text: String, font: FontSpec) = t.covers(text, font)
        override fun kern(a: Char, b: Char, font: FontSpec) = t.kern(a, b, font)
    }

    /** His Tmux line: 18 px at 352 (his face, read from his journals: `decisions.md` D113). [CodeFace] draws the flow's
     *  MONO [FlowRender.BASE_SIZE] in a 30-px box; this face draws it at the size whose box is 18 px, every other face as
     *  [CodeFace]. The pane's bytes are this face's, at his line height and lines shown. */
    private class HisTmuxLine(private val inner: TextRasterizer = CodeFace()) : TextRasterizer {
        private val size = (6..FlowRender.BASE_SIZE).first { s ->
            inner.metrics(FontSpec(Face.MONO, s)).let { maxOf(it.lineHeight, it.ascent + it.descent) }.let { if (it % 2 == 0) it else it + 1 } >= LINE_H }
        private fun f(font: FontSpec) = if (font.face == Face.MONO && font.sizePx == FlowRender.BASE_SIZE) font.copy(sizePx = size) else font
        override fun measure(text: String, font: FontSpec) = inner.measure(text, f(font))
        override fun metrics(font: FontSpec) = inner.metrics(f(font))
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) = inner.draw(surface, x, y, text, f(font), level)
        override fun covers(text: String, font: FontSpec) = inner.covers(text, f(font))
        override fun kern(a: Char, b: Char, font: FontSpec) = inner.kern(a, b, f(font))
        companion object { const val LINE_H = 18 }
    }

    /** A picture file of [Drawn]: its width and height. */
    private fun picture(w: Int, h: Int) = byteArrayOf((w shr 8).toByte(), w.toByte(), (h shr 8).toByte(), h.toByte())

    /** A made-up drawing of a picture file's size: a disc, a block, a 1-px frame and a ramp of the lit levels. */
    private class Drawn(private val tick: () -> Unit) : ImageDecoder {
        private fun u16(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
        override fun size(bytes: ByteArray) = ImageDecoder.Size(u16(bytes, 0), u16(bytes, 2))
        override fun decode(bytes: ByteArray): ImageDecoder.Decoded {
            tick()
            val w = u16(bytes, 0); val h = u16(bytes, 2)
            return ImageDecoder.Decoded(w, h, ByteArray(w * h) { i ->
                val x = i % w; val y = i / w
                val lv = when {
                    x == 0 || y == 0 || x == w - 1 || y == h - 1 -> 6
                    (x - 60) * (x - 60) + (y - 55) * (y - 55) <= 40 * 40 -> 15
                    x in 130..220 && y in 20..90 -> 8
                    y >= h - 16 -> 1 + x * 14 / w
                    else -> 0
                }
                (lv * 17).toByte()
            })
        }
    }

    /** The stage-6 rig at 352 with Reader in front of [book]'s lines, drawing through the rig's cached text. */
    private class ReaderRig(name: String, val paras: Int, pictureAfter: Int? = null) {
        val vt = RigTime.current()
        private val base = vt.newScope()
        private val dir: Path = Files.createTempDirectory("damage-s5-reader")
        private val books: Path = Files.createDirectories(dir.resolve("books"))
        private val text = LateText(CodeFace())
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
        val reader = ReaderGlasses(text, core, LocalWindowSource(core, MemoryRecord(ReaderCore.ACTIONS, executor = vt.recordExecutor)), readerScope, Drawn(::tick))
        val r = WindowListShellTest.Rig(stage = 6, features = RIG_FEATURES, text = CodeFace(), extra = listOf(reader), vt = vt,
            through = { SteadyLink(it) }).also { text.t = it.ct }
        val rec = Recorder(r, name)
        init {
            // each tick of the stepped clock lets Reader's waiting work go and waits here, on the wall, until none of it is
            // running: each lands at the first tick after it began, whatever it took, so two dumps are alike
            r.scope.launch { while (true) { holdForIo(); delay(1) } }
        }
        private fun holdForIo() {
            val end = System.nanoTime() + 60_000_000_000L
            synchronized(gate) { holding = true; (gate as Object).notifyAll() }
            try {
                while (readerJob.children.any { it.isActive }) {
                    check(System.nanoTime() < end) { "Reader's work on Dispatchers.IO still running after 60 s on the wall" }
                    Thread.sleep(1)
                }
            } finally { synchronized(gate) { holding = false } }
        }
        fun doc(): WindowView.DocView = r.onLoop { reader.view() as WindowView.DocView }
        fun staging(): ListStaging = r.onLoop { r.shell.windowListBinding.staging } ?: error("no staging")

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
            rec.idle("the session")
        }
        fun close() { base.cancel(); r.close(); dir.toFile().deleteRecursively() }
    }

    /** The staging in words, for the notes. */
    private fun said(ms: ListStaging, lines: Int): String {
        val d = ms.docShape!!; val w = ms.window!!
        return "staged: ${lines} lines, line ${d.lineH} px, ${d.visible} shown, ${d.step} a notch; a window of ${w.size} lines from ${w.first}, " +
            "count ${ms.count} of ${ms.total}; ${ms.bytes} B at ${ms.start}..${ms.end}"
    }

    /** Reader, a text document at 352: a notch down, a burst of two down whose second reaches the document's end while
     *  the first draws, two notches up. */
    suspend fun readerText(): Act {
        val name = NAMES[0]
        val t = ReaderRig(name, 100)
        val notes = ArrayList<String>()
        try {
            val r = t.r
            t.open(0)
            val n = r.onLoop { t.doc().lineCount() }
            val vis = t.staging().docShape!!.visible
            val top = n - vis - 12                       // the last top line 12 below: down, down, then past the end
            t.open(top)
            notes += "  ${said(t.staging(), n)}; top line $top"
            t.rec.act = true
            t.rec.notch(CfwModes.EV_UPROLL, "a notch down from line $top")
            t.rec.burst(CfwModes.EV_UPROLL, "a burst of two down")
            val end = r.onLoop { t.doc().model.topLine }
            t.rec.notch(CfwModes.EV_DOWNROLL, "a notch up")
            t.rec.notch(CfwModes.EV_DOWNROLL, "a notch up")
            notes += "  the top line after the burst $end (the last top line ${n - vis}: the phone takes the partial notch past the edge), at the end ${r.onLoop { t.doc().model.topLine }}"
            return t.rec.end(notes)
        } finally { t.close() }
    }

    /** Reader, a document with a figure at 352: the figure's lines (its picture decoded) staged as PIECEs, notches down
     *  that bring it into view and notches up that take it out. */
    suspend fun readerFigure(): Act {
        val name = NAMES[1]
        val t = ReaderRig(name, 100, pictureAfter = 50)
        val notes = ArrayList<String>()
        try {
            val r = t.r
            t.open(0)
            val d = t.doc()
            val vis = t.staging().docShape!!.visible
            val figLines = r.onLoop { (0 until d.lineCount()).filter { i -> d.picture(i) || !d.textLine(i) } }
            check(figLines.isNotEmpty()) { "$name: the figure's frame lines" }
            val top = figLines.first() - vis - 2
            t.open(top)
            r.until("the picture decoded") { r.onLoop { t.reader.figuresHeld() } == listOf(0) }
            t.rec.idle("the picture decoded")
            val pics = r.onLoop { (0 until d.lineCount()).filter { d.picture(it) } }
            r.until("the figure's lines in the staged window") { r.onLoop { r.shell.windowListBinding.staging?.window?.let { w -> pics.all { w.slotOf(it) != null } } == true && r.shell.windowBoundForTest().first != null } }
            r.windowBound("the window with the figure")
            t.rec.idle("the session")
            val ms = t.staging()
            check(ms.textRows!!.asPixels.isEmpty()) { "$name: a picture line staged as pixels: ${ms.textRows!!.asPixels}" }
            notes += "  ${said(ms, r.onLoop { d.lineCount() })}; the figure lines ${pics.first()}..${pics.last()}, top line $top"
            t.rec.act = true
            t.rec.notch(CfwModes.EV_UPROLL, "a notch down: the figure's first lines in view")
            t.rec.notch(CfwModes.EV_UPROLL, "a notch down: the figure in view")
            t.rec.notch(CfwModes.EV_DOWNROLL, "a notch up")
            t.rec.notch(CfwModes.EV_DOWNROLL, "a notch up: the figure out of view")
            check(r.onLoop { d.model.topLine } == top) { "$name: back at $top" }
            return t.rec.end(notes)
        } finally { t.close() }
    }

    /** Two sessions whose live panes ([panes]) and the PC's scrollback ([answers]) the act writes. No tmux. */
    private class ActTmux : TmuxProvider {
        val listeners = CopyOnWriteArrayList<TmuxProvider.Listener>()
        val panes = ConcurrentHashMap<String, PaneFrame>()
        val answers = ConcurrentHashMap<String, List<String>>()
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
        override fun history(target: TmuxTarget, lines: Int): List<String> = answers[target.session] ?: emptyList()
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

    /** The window's background work (the PC's answer and its wrap) held while [holding], dispatched on [release]. */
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

    /** The stage-6 rig at 352 with Tmux in it over [ActTmux], its background work on [held]. */
    private class TmuxRig(name: String) {
        val vt = RigTime.current()
        private val base = vt.newScope()
        val held = Held(base.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
        val tmux = ActTmux()
        private val text = LateText(HisTmuxLine())
        val win: TmuxGlasses = TmuxWindow(text, tmux, CoroutineScope(base.coroutineContext + held), clock = vt::millis, recordExecutor = vt.recordExecutor)
        val r = WindowListShellTest.Rig(stage = 6, features = RIG_FEATURES, text = HisTmuxLine(), extra = listOf(win), vt = vt,
            through = { SteadyLink(it) }).also { text.t = it.ct }
        val rec = Recorder(r, name)
        fun close() { held.release(); base.cancel(); r.close() }

        /** [session]'s pane: its newest line [last], 22 rows under 100 lines of context; the PC's scrollback its lines from 1. */
        fun session(session: String, last: Int) {
            fun line(i: Int) = "out $i " + "compositor batches damage and keeps the pipe small".drop(i % 9) + " ${(i * 7919) % 1000}"
            tmux.panes[session] = PaneFrame((last - 121..last).map { line(it) }, 80, 22, 0, 21, true, false, 0)
            tmux.answers[session] = (1..last).map { line(it) }
        }

        /** The shell up, Tmux in front at his Size, 352. */
        suspend fun up() {
            r.up()
            r.onLoop { r.shell.services.openWindow("tmux", null) }
            r.until("Tmux in front") { r.onLoop { r.shell.currentWindowId() } == "tmux" }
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

        /** The pane's output goes on: [session]'s newest line now [last], its frame sent as the capture loop sends it. */
        fun output(session: String, last: Int) {
            session(session, last)
            val to = tmux.subscribed ?: error("no pane subscribed")
            for (l in tmux.listeners) l.frame(to, tmux.panes.getValue(session))
        }

        fun title(): String = r.onLoop { win.title() }
        fun level(): Int = r.onLoop { win.levelDepth() }
        fun doc(): WindowView.DocView = r.onLoop { win.view() as WindowView.DocView }
        fun staging(): ListStaging? = r.onLoop { r.shell.windowListBinding.staging }
        fun staged(): List<String> = r.notes("liststage").filter { it.startsWith("staged") }
    }

    /** Tmux's history at 352 with his 18-px line: entered from the quiet live pane (bound) by the glasses' notch, drawn
     *  whole before the PC's lines join (the history's own staging, its lines less the last: the end hook), a notch up, a
     *  notch down, and the
     *  notch that reaches the live edge — the staged edge, the phone's hook back to the live pane. */
    suspend fun tmuxHistory(): Act {
        val name = NAMES[2]
        val t = TmuxRig(name)
        val notes = ArrayList<String>()
        try {
            val r = t.r
            t.session("claude", 300)
            t.up()
            t.live("claude")
            r.windowBound("the quiet live pane")
            t.rec.idle("the session")
            notes += "  the live pane ${said(t.staging()!!, r.onLoop { t.doc().lineCount() })}"
            val staged0 = t.staged().size
            t.rec.act = true
            // the PC's lines on their way while the notch draws (the scripted provider answers at once; his PC's capture does not)
            t.held.holding = true
            t.rec.notch(CfwModes.EV_DOWNROLL, "the first notch up, from the live pane")
            check("· history" in t.title() && t.level() == 2) { "$name: the history on the live pane's staging: '${t.title()}', level ${t.level()}" }
            t.rec.say("the PC's lines join")
            t.held.release()
            r.until("in the history, the PC's lines joined") { "· history" in t.title() && t.level() == 3 }
            r.windowBound("the history's own staging")
            t.rec.idle("the history's own staging")
            val hist = t.staging()!!
            val lines = r.onLoop { t.doc().lineCount() }
            check(hist.docShape!!.lineH == HisTmuxLine.LINE_H) { "$name: the history's line ${hist.docShape!!.lineH} px, not his ${HisTmuxLine.LINE_H}" }
            check(hist.total == lines - 1) { "$name: the history's count ${hist.total}, its lines $lines: not its lines less the last" }
            notes += "  the history ${said(hist, lines)} (its lines less the last); staged in the act: ${t.staged().drop(staged0)}"
            t.rec.notch(CfwModes.EV_DOWNROLL, "a notch up in the history")
            t.rec.notch(CfwModes.EV_UPROLL, "a notch down")
            t.rec.fire(CfwModes.EV_UPROLL, "the notch that reaches the live edge")
            r.until("the live pane again") { t.title() == "claude" }
            t.rec.idle("the live pane again")
            notes += "  at the end: '${t.title()}', level ${t.level()}"
            return t.rec.end(notes)
        } finally { t.close() }
    }

    /** Tmux's live pane at 352 as a document: the quiet pane opened and staged; the first notch up drawn from that staging
     *  (the PC's lines on their way: the history on the live pane's staging); a capture arriving while the pane is held
     *  there (its lines frozen); the notch back to the frozen end, where the newer capture is another model, the pane busy
     *  and unbound; quiet again, and the staging after it. */
    suspend fun tmuxLive(): Act {
        val name = NAMES[3]
        val t = TmuxRig(name)
        val notes = ArrayList<String>()
        try {
            val r = t.r
            t.session("claude", 300)
            t.up()
            t.rec.idle("the session")
            val staged0 = t.staged().size
            t.rec.act = true
            t.rec.say("the live pane opened")
            t.live("claude")
            r.windowBound("the quiet live pane")
            t.rec.idle("the quiet live pane staged")
            val ms = t.staging()!!
            notes += "  the live pane ${said(ms, r.onLoop { t.doc().lineCount() })}"
            t.held.holding = true
            t.rec.notch(CfwModes.EV_DOWNROLL, "the first notch up, from the live pane's staging")
            check(t.title() == "claude · history −5" && t.level() == 2 && t.staging() === ms) { "$name: the history on the live pane's staging: '${t.title()}', level ${t.level()}" }
            t.rec.say("a capture while the pane is held in the history")
            val n = r.onLoop { t.doc().lineCount() }
            t.output("claude", 340)
            t.rec.idle("the capture while held")
            check(r.onLoop { t.doc().lineCount() } == n && t.staging() === ms) { "$name: the held lines frozen, the same staging" }
            t.rec.notch(CfwModes.EV_UPROLL, "the notch back to the frozen end")
            r.until("the live pane, the newer capture unbound") { t.title() == "claude" && r.onLoop { r.shell.windowBoundForTest().first == null } }
            t.rec.idle("the newer capture, busy")
            notes += "  the newer capture: '${t.title()}', the staging ${if (t.staging() === ms) "kept" else "gone"}; said ${r.notes("liststage").filter { "within 5 s" in it || "another model" in it }.takeLast(2)}"
            t.rec.say("quiet again")
            delay(5_000)
            r.windowBound("bound again once quiet")
            t.rec.idle("the staging after it")
            val ms2 = t.staging()!!
            check(ms2 !== ms && ms2.total == r.onLoop { t.doc().lineCount() }) { "$name: a staging of the newer capture" }
            notes += "  quiet again: ${said(ms2, ms2.total)}; staged in the act: ${t.staged().drop(staged0)}"
            return t.rec.end(notes)
        } finally { t.close() }
    }
}
