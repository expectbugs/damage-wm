package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import wm.damage.core.comp.CachedText
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.shell.CacheLedger
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.DocModel
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.StageKey
import wm.damage.core.shell.StageRing
import wm.damage.core.shell.StagedRecord
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.Transport
import wm.damage.core.transport.draw2
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg

/**
 * Page staging (`HANDOFF.md` §66): on a contract-2 session with cached text on, the focused
 * document's next strips are written to the cache's reserve off the gesture path, proven by the
 * generation count, and a notch ships one mode-17 draw under a clip instead of its strip's pixels
 * — belief equal to glass throughout. The pins below are the design pass's gates, each measured on
 * the observable it names: the ops a notch's flushes carry, the registry's counts, the journal's
 * notes, the offsets on the wire. Each was watched to fail with the feature absent (the `Page
 * staging` row off): the draws are then not there, and the assertions say so.
 */
class StagingTest {

    private companion object {
        const val LINE = "the quick brown fox jumps over the lazy dog and keeps going down the page"
        const val RESERVE_START = 160 * 1024 - CfwModes.STAGE_RESERVE
    }

    /** Records every flush; optionally rewrites a STAGE write's offset past the cache, so the model
     *  acks it (the ack precedes the decode) and refuses it (reason 5) — the silent failure the
     *  generation count exists to catch. */
    private class SpyTransport(private val inner: Transport) : Transport by inner {
        val flushes = ArrayList<FlushRequest>()
        @Volatile var breakStageWrites = false
        @Volatile var refuseStageSubmits = false
        /** This many stage-check readings taken after the first STAGE write read the generation one
         *  short — the decode still on its way, as the glass shows it (§66.1: the bump lands up to a
         *  second after the ack; the model bumps at once). */
        @Volatile var shortStageChecks = 0
        /** With [lagEveryStageWrite], every STAGE write sets [lagging]: stage-check readings read one
         *  short until the test clears it — a decode that lags its ack for as long as the test says. */
        @Volatile var lagEveryStageWrite = false
        @Volatile var lagging = false
        @Volatile private var stageWritten = false
        // ---- 0.64: the count's reader outside the Reader, the lanes under a reading, a lost STAGE write
        /** This many `cache count` readings taken after the first ATLAS write read one short (never the base). */
        @Volatile var shortCountReads = 0
        @Volatile private var atlasWritten = false
        /** 0.64 R1: this many `cache count` readings from now on are NOT answered — null at once, as the
         *  transport answers when its first write fails or its session is ending — and when each was asked. */
        val nullCountReads = java.util.concurrent.atomic.AtomicInteger(0)
        val countAskedAtMs = java.util.concurrent.CopyOnWriteArrayList<Long>()
        /** While set, every ATLAS submit re-arms [shortCountReads] to 1: the first `cache count` reading after
         *  each atlas message reads one short — the glass's lag (the bump lands up to a second after the
         *  ack, a reading is back in about 40 ms), which the model does not have. */
        @Volatile var shortCountAfterEveryAtlas = false
        /** While set and not complete, a `stage check` reading waits before it is asked. */
        @Volatile var holdStageChecks: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        /** LO-1F: every `stage check` reading waits this long before it is asked (an answer then never lands on the
         *  millisecond its pace ended in). */
        @Volatile var stageCheckDelayMs = 0L
        val stageChecksAsked = java.util.concurrent.atomic.AtomicInteger(0)
        /** 1-based ordinals of STAGE flushes whose completion the shell sees as not ok (the ack never came). */
        @Volatile var failStageDone: Set<Int> = emptySet()
        /** P5 item 5: called with each STAGE flush before it reaches the transport (its writes not yet out). */
        @Volatile var onStageSubmit: ((FlushRequest) -> Unit)? = null
        private val failIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
        /** FLK (2026-12-07): a STAGE flush's id is registered under the lock its completion is read under. On the
         *  instant link the completion can come back before `inner.submit` has returned; read without the lock it was
         *  judged before the id was in [failIds] — an ok ack, the strip proven, and the S4 pin red ("the first strip's
         *  write was lost": 1 in a gate's `vec` step). */
        private val idLock = kotlinx.coroutines.sync.Mutex()
        private var stageN = 0
        /** "count" when a reading is answered, "stage" when a STAGE flush is submitted — in order. */
        private val traceLog = java.util.concurrent.CopyOnWriteArrayList<String>()
        fun trace(): List<String> = traceLog.toList()
        override val events: kotlinx.coroutines.flow.Flow<wm.damage.core.transport.TransportEvent> = inner.events.map { ev ->
            if (ev is wm.damage.core.transport.TransportEvent.FlushDone && idLock.withLock { ev.id in failIds }) ev.copy(ok = false, error = "test: the ack never came") else ev
        }
        override suspend fun telemetry(label: String): wm.damage.core.wire.DamageMsg.Telemetry? {
            if (label == "stage check") { stageChecksAsked.incrementAndGet(); holdStageChecks?.await(); if (stageCheckDelayMs > 0) delay(stageCheckDelayMs) }
            if (label == "cache count") {
                countAskedAtMs.add(System.currentTimeMillis())
                if (nullCountReads.getAndUpdate { maxOf(0, it - 1) } > 0) return null
            }
            val t = inner.telemetry(label)
            traceLog += "count"
            if (t == null) return null
            val gen = t.cacheGen
            if (label == "cache count" && atlasWritten && gen != null && shortCountReads > 0) {
                shortCountReads--
                return wm.damage.core.wire.DamageMsg.Telemetry(t.fields + (17 to gen - 1))
            }
            if (label != "stage check" || !stageWritten || gen == null) return t
            if (lagging) return wm.damage.core.wire.DamageMsg.Telemetry(t.fields + (17 to gen - 1))
            if (shortStageChecks <= 0) return t
            shortStageChecks--
            return wm.damage.core.wire.DamageMsg.Telemetry(t.fields + (17 to gen - 1))
        }
        override suspend fun submit(flush: FlushRequest): Long {
            var f = flush
            if (flush.label == "STAGE") { stageWritten = true; if (lagEveryStageWrite) lagging = true }
            if (flush.label == "STAGE" && refuseStageSubmits) throw IllegalStateException("test: the lane refuses the write")
            if (flush.label == "STAGE" && breakStageWrites) f = flush.copy(ops = flush.ops.map { op ->
                if (op is DisplayOp.CacheWrite2) {
                    val p = op.payload.copyOf()
                    p[1] = 0xFF.toByte(); p[2] = 0xFF.toByte()      // off4 = 0xFFFF: 256 KiB, past the 160 KiB cache
                    DisplayOp.CacheWrite2(p)
                } else op
            })
            synchronized(flushes) { flushes.add(f) }
            if (flush.label == "ATLAS") { atlasWritten = true; if (shortCountAfterEveryAtlas) shortCountReads = 1 }
            if (flush.label != "STAGE") return inner.submit(f)
            onStageSubmit?.invoke(f)
            traceLog += "stage"
            val fail = synchronized(this) { ++stageN in failStageDone }
            return idLock.withLock { inner.submit(f).also { id -> if (fail) failIds.add(id) } }
        }
        fun all() = synchronized(flushes) { flushes.toList() }
    }

    /** Two hundred lines of glyph-like text in one face; the layout key is swappable from the test. */
    private class Doc(private val tx: TextRasterizer) : DamageWindow("doc", "Doc", IconKind.READER) {
        val model = DocModel()
        @Volatile var layoutKey: Any = Any()
        /** Text appended to chosen lines (characters no other line holds). */
        @Volatile var extra: Map<Int, String> = emptyMap()
        /** Lines per notch (a strip is one notch's lines): 3, or more where a test needs a record of two writes. */
        @Volatile var step = 3
        private val f = FontSpec(Face.SYSTEM, 18)
        override fun view() = WindowView.DocView(model, { 200 }, 24,
            { g, i, r -> tx.draw(g, r.x + 4, r.y + 4, "line $i " + LINE.substring(i % 7) + (extra[i] ?: ""), f, ((i % 10) + 3) * 17) },
            {}, stepLines = { step }, contentKey = { layoutKey })
        override fun summary() = Summary("doc")
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
    }

    /** [zwrite]: a C1 build at the ladder's stage 1 (ZWRITE in force, so cache writes may go as mode 25). */
    private class Rig(scope: CoroutineScope, timing: SimTransport.Timing = SimTransport.Timing(instant = true), zwrite: Boolean = false) {
        val tmp = Files.createTempDirectory("damage-staging")
        val sim = GlassFirmwareSim().also { it.damageContract = 2; if (zwrite) it.damageFeatures = 0x1ff }
        val text = CachedText(GlyphyText())
        val simT = SimTransport(sim, scope, timing)
        val spy = SpyTransport(simT)
        val shell = Shell(text, spy, Persistence(tmp.resolve("state.json")), tmp.resolve("journal.jsonl"), scope, wallClock = HELD_CLOCK)
        val doc = Doc(text)

        init { shell.register(doc); if (zwrite) simT.devProbe("c1", "1") }

        fun all() = spy.all()
        fun notes(kind: String): List<String> =
            if (!Files.exists(tmp.resolve("journal.jsonl"))) emptyList()
            else Files.readAllLines(tmp.resolve("journal.jsonl")).filter { it.contains("\"kind\":\"$kind\"") }

        suspend fun settle(what: String) {
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 10_000) {
                if (shell.isQuiescent()) return
                delay(5)
            }
            throw AssertionError("$what: did not settle — ${shell.quiescenceReport()}")
        }

        /** Decided on the answer that ended the wait ([waitUntil]; 0.64 R1, review 1a RD-7). */
        suspend fun until(what: String, maxMs: Long = 10_000, cond: () -> Boolean) = waitUntil(maxMs, 5, {
            "$what — proven=${shell.stagedProvenCount} resident=${shell.stagedResidentCount} " +
                "lines=${shell.stagedProvenLines} live=${shell.cachedFontsLive.size} stage notes=${notes("stage").takeLast(4)} " +
                "atlas notes=${notes("atlas").takeLast(3)}" }, cond)

        /** Up on the document with the v2 atlas live and the first strips staged. */
        suspend fun upWithTheDocStaged() {
            shell.start(); settle("start")
            assertTrue(spy.state.value.draw2, "DRAW2 in force")
            shell.services.runOnShell { shell.services.openWindow("doc", null) }
            settle("open doc")
            shell.updateSettings { it.copy(cachedText = "on") }
            until("the atlas uploads and the fonts go live") { shell.cachedTextActive && shell.cachedFontsLive.isNotEmpty() }
            until("the next strip is staged and proven") { shell.stagedProvenLines.any { it.first == nextExposed() } }
            settle("staged")
        }

        /** Everything posted to the shell before this call has been handled, and its pump has run. */
        suspend fun barrier() {
            val d = kotlinx.coroutines.CompletableDeferred<Unit>()
            shell.services.runOnShell { d.complete(Unit) }
            d.await()
        }
        fun cacheNotices(): List<wm.damage.core.shell.Notifications.Notice> =
            shell.noticesNow().filter { it.source == "DAMAGE · cache" }     // C3 AH3: on the loop (`OnLoop.kt`)
        /** Dismiss whatever box is up (a tap on a focused box), and the ones queued behind it. */
        suspend fun dismissNotices() {
            val t0 = System.currentTimeMillis()
            // decided on the read that ended the loop (RD-7's class): a box raised after it is not this wait's
            var up = shell.notifications.current
            while (up != null && System.currentTimeMillis() - t0 < 20_000) {
                if (shell.notifications.focused && !shell.notifications.animating) shell.postGesture(EvenHubMsg.EV_CLICK)
                delay(60)
                up = shell.notifications.current
            }
            assertNull(up, "the boxes were dismissed")
            settle("after the dismissal")
        }

        /** The first line the next down-notch exposes: the visible lines end at top + 16 (384 / 24). */
        fun nextExposed(): Int = doc.model.topLine + visibleLines()
        fun visibleLines(): Int = (shell.layout.content.h - 32) / 24
        fun region(): Rect = Rect(shell.layout.content.x, shell.layout.content.y + 16, shell.layout.content.w - 12, visibleLines() * 24)

        fun lens(left: Boolean): Gray8 {
            val ctx = if (left) sim.left else sim.right
            val g = Gray8(640, 480)
            for (y in 0 until 480) for (x in 0 until 640) {
                val b = ctx.panel[y * ctx.stride + (x shr 1)].toInt() and 0xFF
                g[x, y] = (if (x and 1 == 0) b shr 4 else b and 0x0F) * 17
            }
            return g
        }

        fun assertGlassMatchesBelief(what: String) {
            for (left in booleanArrayOf(true, false)) {
                val e = shell.comp.expectedLens(left); val g = lens(left)
                var diffs = 0; var first: String? = null
                for (y in 0 until 480) for (x in 0 until 640) {
                    val q = minOf(15, (e[x, y] + 8) / 17) * 17
                    if (q != g[x, y]) { diffs++; if (first == null) first = "($x,$y) belief $q glass ${g[x, y]}" }
                }
                assertEquals(0, diffs, "$what: ${if (left) "L" else "R"} belief != glass ($diffs px, first $first)")
            }
        }
    }

    private fun bytesOf(f: FlushRequest): Int = f.ops.sumOf {
        when (it) {
            is DisplayOp.Keyframe -> it.payload.size
            is DisplayOp.Delta -> it.payload.size
            is DisplayOp.StereoPair -> it.payload.size
            is DisplayOp.Copy, is DisplayOp.CopyPair -> 0
            is DisplayOp.DrawText -> 9 + it.text.size
            is DisplayOp.DrawImage -> 8
            is DisplayOp.CacheWrite -> it.payload.size
            is DisplayOp.DrawText2 -> 11 + it.text.size
            is DisplayOp.DrawImage2 -> 10
            is DisplayOp.Fill -> 18
            is DisplayOp.Lut -> 25
            is DisplayOp.Clip -> 17
            is DisplayOp.PresentHint -> 5
            is DisplayOp.CacheWrite2 -> it.payload.size
        }
    }

    private fun shape(f: FlushRequest) = f.ops.joinToString(" ") {
        when (it) {
            is DisplayOp.Keyframe -> "KF(${it.payload.size})"
            is DisplayOp.Delta -> "D${it.box}(${it.payload.size},d${it.disparity})"
            is DisplayOp.StereoPair -> "SP(${it.payload.size})"
            is DisplayOp.Copy -> "C${it.src}->${it.dst}"
            is DisplayOp.CopyPair -> "CP"
            is DisplayOp.DrawText -> "T"
            is DisplayOp.DrawImage -> "I"
            is DisplayOp.CacheWrite -> "CW"
            is DisplayOp.DrawText2 -> "T2(${it.xL}/${it.xR},${it.y})"
            is DisplayOp.DrawImage2 -> "I2(${it.xL}/${it.xR},${it.y} ${it.w}x${it.h})"
            is DisplayOp.Fill -> "F"
            is DisplayOp.Lut -> "L"
            is DisplayOp.Clip -> "CL${it.left}"
            is DisplayOp.PresentHint -> "H${it.y0}-${it.y1}"
            is DisplayOp.CacheWrite2 -> "CW2(${it.payload.size})"
        }
    }

    /** The (offset, length) of every mode-19 write in [f], from the bytes on the wire. */
    private fun writesOf(f: FlushRequest): List<Pair<Int, Int>> = dataOf(f).map { (off, data) -> off to data.size }

    /** The (offset, bytes) of every mode-19 write in [f], from the list the shell submitted. */
    private fun dataOf(f: FlushRequest): List<Pair<Int, ByteArray>> = f.ops.filterIsInstance<DisplayOp.CacheWrite2>().flatMap { op ->
        val p = op.payload
        val out = ArrayList<Pair<Int, ByteArray>>()
        var pos = 1
        while (pos + 4 <= p.size) {
            val off4 = (p[pos].toInt() and 0xFF) or ((p[pos + 1].toInt() and 0xFF) shl 8)
            val len = (p[pos + 2].toInt() and 0xFF) or ((p[pos + 3].toInt() and 0xFF) shl 8)
            out.add(off4 * 4 to p.copyOfRange(pos + 4, pos + 4 + len))
            pos += 4 + len
        }
        out
    }

    @Test
    fun aNotchWithAStagedStripShipsOneDrawUnderAClipAndNoPixelsOverTheBand(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            rig.upWithTheDocStaged()
            rig.assertGlassMatchesBelief("staged, before the notch")
            val region = rig.region()
            repeat(3) { notch ->
                rig.until("strip for notch $notch staged") { rig.shell.stagedProvenLines.any { it.first == rig.nextExposed() } }
                rig.settle("before notch $notch")
                val n0 = rig.all().size
                val shipped0 = rig.shell.stagedRectsShipped
                rig.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); rig.settle("notch $notch")
                val flushes = rig.all().drop(n0).filter { it.label != "STAGE" }
                assertTrue(flushes.isNotEmpty(), "the notch flushed")
                val draws = flushes.flatMap { it.ops }.filterIsInstance<DisplayOp.DrawImage2>()
                assertTrue(draws.isNotEmpty(), "notch $notch shipped a staged draw: ${flushes.map(::shape)}")
                assertTrue(draws.all { it.xR - it.xL == 16 && it.w == region.w }, "each draw is the record placed per lens at the content plane's depth (8): ${draws}")
                assertTrue(flushes.all { f -> f.ops.filterIsInstance<DisplayOp.Clip>().size >= 2 || f.ops.none { it is DisplayOp.DrawImage2 } },
                    "every staged draw sits between a clip and its reset: ${flushes.map(::shape)}")
                val pixelsOverBand = flushes.flatMap { it.ops }.filterIsInstance<DisplayOp.Delta>().filter { it.box.overlaps(region) }
                assertTrue(pixelsOverBand.isEmpty(), "no pixel delta over the document band on notch $notch: ${pixelsOverBand.map { it.box }} in ${flushes.map(::shape)}")
                assertTrue(flushes.flatMap { it.ops }.none { it is DisplayOp.DrawText2 && it.y in region.y until region.bottom }, "no text draws over the band either (the strip is one record): ${flushes.map(::shape)}")
                val first = flushes.first()
                assertTrue(first.ops.any { it is DisplayOp.Copy }, "the first flush carries the translation: ${shape(first)}")
                assertTrue(bytesOf(first) < 200, "the first flush is small: ${bytesOf(first)} B — ${shape(first)}")
                assertTrue(rig.shell.stagedRectsShipped > shipped0, "the shell counted the staged rects")
                rig.assertGlassMatchesBelief("after notch $notch")
            }
            // back up: the strip behind is staged too
            rig.until("the strip behind is staged") { rig.shell.stagedProvenLines.any { it.first == rig.doc.model.topLine - 3 } }
            val n1 = rig.all().size
            rig.shell.postGesture(EvenHubMsg.EV_SCROLL_TOP); rig.settle("back")
            val back = rig.all().drop(n1).filter { it.label != "STAGE" }
            assertTrue(back.flatMap { it.ops }.any { it is DisplayOp.DrawImage2 }, "the notch back drew the staged strip: ${back.map(::shape)}")
            rig.assertGlassMatchesBelief("after the notch back")
            assertTrue(rig.notes("stage").any { "proved" in it }, "the journal says what was proven: ${rig.notes("stage").take(5)}")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /**
     * P5 item 5, the staged-strip case (wait-no-escape finding 2's corrected condition), as build SPLIT left it: a staged
     * strip used to be ONE flush of several cache writes, each holding a window slot, so its two writes' acks lost held
     * the reserve with no display flush in flight. A record now goes one piece (one write) per flush: the first piece's
     * ack lost holds one slot, the repaint goes out beside it at once, its ack releases the lost one ("acked first"), the
     * piece's flush fails — and the strip goes again whole, from its first piece (a failed piece fails its record).
     */
    @Test
    fun aStagedStripWhoseAcksAreLostDoesNotHoldTheOtherFrames(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope, SimTransport.Timing(ackMs = 5, bytesPerSec = 5_000_000.0, instant = false))
        try {
            rig.doc.step = 4                     // a strip of four lines: one record of two writes (3,064 B each at most)
            val drop = java.util.concurrent.atomic.AtomicInteger(0)
            val writes = java.util.concurrent.atomic.AtomicInteger(0)
            rig.simT.notifyFilter = { _, p -> !(isImageAckOnly(p) && drop.getAndUpdate { maxOf(0, it - 1) } > 0) }
            // the FIRST staged strip's writes lose their acks (set before its submit; nothing else is in flight then:
            // a strip is written only into an empty window)
            rig.spy.onStageSubmit = { f -> if (writes.compareAndSet(0, f.ops.size)) drop.set(f.ops.size) }
            rig.shell.start(); rig.settle("start")
            rig.shell.services.runOnShell { rig.shell.services.openWindow("doc", null) }
            rig.settle("open doc")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            rig.until("the first strip's writes are out with their acks lost: writes=${writes.get()} inFlight=${rig.simT.state.value.inFlight}") {
                writes.get() > 0 && drop.get() == 0 && rig.simT.state.value.inFlight == writes.get()
            }
            assertEquals(1, writes.get(), "the staged strip's first piece went out as one write: ${rig.notes("stage").takeLast(3)}")
            val strip = "\"detail\":\"" + rig.notes("stage").first { "submitted as flush" in it }.substringAfter("\"detail\":\"").substringBefore(" (")
            assertTrue(rig.notes("stage").first { "submitted as flush" in it }.contains("piece 1 of 2"), "a strip of two pieces: ${rig.notes("stage").takeLast(3)}")
            val held = rig.all().size
            nonInputRepaint(rig.shell, 2)
            rig.until("the repaint goes out beside the one piece in flight: ${rig.all().size - held} flush(es)") { rig.all().size > held }
            rig.until("the piece's write is released by the later ack and its flush fails") {
                rig.notes("stage").any { "acked first" in it } || (Files.exists(rig.tmp.resolve("journal.jsonl")) &&
                    Files.readAllLines(rig.tmp.resolve("journal.jsonl")).any { "\"ev\":\"done\"" in it && "acked first" in it })
            }
            assertTrue(Files.readAllLines(rig.tmp.resolve("journal.jsonl")).none { "counter cycled" in it }, "released by a later ack, not the counter")
            rig.simT.notifyFilter = null
            rig.until("the strip goes again whole, from its first piece") { rig.notes("stage").count { strip in it && "submitted as flush" in it } >= 2 }
            assertTrue(rig.notes("stage").any { strip in it && "(piece 1 of 2) failed" in it }, "the failed piece said: ${rig.notes("stage").filter { strip in it }}")
            rig.settle("after the repair")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /** At Global depth 0 there is no content plane: the remainder's dirty cells are planned as coarsened
     *  rects, so a notch's planned rect may span the band AND the rail beside it. The primitive ships the
     *  covered band and `emitDelta` sends the rest as pixels in the same pass. This pin is the observable
     *  at depth 0 (flat staged draws, no pixels over the band, no swollen batch, belief = glass); it did
     *  not reproduce the `--selfcheck` stall of 2026-09-16 at `cache-book-depth-0` (a rate, cause read
     *  from the self-check's own log). */
    @Test
    fun aNotchAtDepthZeroShipsTheStagedBandAndTheRestAsPixelsAndSettles(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            rig.upWithTheDocStaged()
            rig.shell.updateSettings { it.copy(depth = 0) }
            rig.settle("depth 0")
            assertTrue(rig.shell.comp.planes.isEmpty(), "no plane at depth 0: ${rig.shell.comp.planes}")
            rig.assertGlassMatchesBelief("at depth 0")
            val region = rig.region()
            repeat(3) { notch ->
                rig.until("strip for notch $notch staged") { rig.shell.stagedProvenLines.any { it.first == rig.nextExposed() } }
                rig.settle("before notch $notch")
                val n0 = rig.all().size
                rig.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); rig.settle("notch $notch at depth 0")
                val flushes = rig.all().drop(n0).filter { it.label != "STAGE" }
                val draws = flushes.flatMap { it.ops }.filterIsInstance<DisplayOp.DrawImage2>()
                assertTrue(draws.isNotEmpty() && draws.all { it.xL == it.xR && it.w == region.w }, "the band shipped as flat staged draws: ${flushes.map(::shape)}")
                assertTrue(flushes.flatMap { it.ops }.filterIsInstance<DisplayOp.Delta>().none { it.box.overlaps(region) },
                    "no pixel delta over the band (the rail beside it is a delta of its own): ${flushes.map(::shape)}")
                assertTrue(flushes.all { it.ops.size < 40 }, "no batch swollen by a rect served twice: ${flushes.map { it.ops.size }}")
                rig.assertGlassMatchesBelief("after notch $notch at depth 0")
            }
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun withTheRowOffANotchShipsAsBeforeAndNothingIsStaged(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            rig.shell.start(); rig.settle("start")
            rig.shell.updateSettings { it.copy(pageStaging = "off") }
            rig.shell.services.runOnShell { rig.shell.services.openWindow("doc", null) }
            rig.settle("open doc")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            rig.until("the fonts go live") { rig.shell.cachedTextActive && rig.shell.cachedFontsLive.isNotEmpty() }
            rig.settle("live")
            repeat(3) { rig.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); rig.settle("notch $it") }
            assertEquals(0, rig.shell.stagedResidentCount, "nothing staged with the row off")
            assertEquals(0L, rig.shell.stagedRectsShipped)
            assertTrue(rig.all().none { it.label == "STAGE" }, "no staging traffic with the row off")
            assertTrue(rig.all().flatMap { it.ops }.none { it is DisplayOp.DrawImage2 && it.w > 255 }, "no record draw with the row off")
            assertTrue(rig.all().flatMap { it.ops }.any { it is DisplayOp.DrawText2 }, "the notch's strip went as text draws, as before")
            rig.assertGlassMatchesBelief("after the notches")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun theClearsEmptyTheRegistryAndStagingResumesAfterEach(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            rig.upWithTheDocStaged()
            // (1) cached text off: the reserve is the atlas path's
            rig.shell.updateSettings { it.copy(cachedText = "off") }
            rig.until("cached text off drops the records") { rig.shell.stagedResidentCount == 0 }
            // waited for, not read once: `stageClear` publishes the count before it writes its note, so a
            // single read of the journal right after the count reads 0 can come a few hundred
            // microseconds early (one miss in sixty runs on the 0.64 P2 tree, cause not proven — this
            // is the candidate that fits the rate). If the registry was empty BEFORE the row went off
            // (the other candidate) the note never comes and this still fails, saying so.
            rig.until("the clear says why: cached text went off") { rig.notes("stage").any { "cached text went off" in it } }
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            rig.until("staged again after cached text came back") { rig.shell.stagedProvenCount > 0 }
            // (2) another layout: the old records can never be shown again
            rig.doc.layoutKey = Any()
            rig.shell.services.runOnShell { rig.shell.services.requestRender(rig.doc) }
            rig.until("a relayout drops the records of the old layout") { rig.notes("stage").any { "another layout" in it } }
            rig.until("staged again for the new layout") { rig.shell.stagedProvenLines.any { it.first == rig.nextExposed() } }
            // (3) the row off, then on
            val clears = rig.shell.stageClears
            rig.shell.updateSettings { it.copy(pageStaging = "off") }
            rig.until("the row off drops the records") { rig.shell.stagedResidentCount == 0 && rig.shell.stageClears > clears }
            rig.shell.updateSettings { it.copy(pageStaging = "on") }
            rig.until("staged again with the row on") { rig.shell.stagedProvenCount > 0 }
            // (4) a session boundary: nothing carries over, and the new session stages afresh
            val clears2 = rig.shell.stageClears
            rig.shell.stop()
            rig.shell.start(); rig.settle("restart")
            assertTrue(rig.shell.stageClears > clears2, "the session start cleared the registry")
            rig.shell.services.runOnShell { rig.shell.services.openWindow("doc", null) }
            rig.until("staged again in the new session") { rig.shell.stagedProvenCount > 0 }
            rig.settle("restaged")
            val n0 = rig.all().size
            rig.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); rig.settle("notch")
            assertTrue(rig.all().drop(n0).flatMap { it.ops }.any { it is DisplayOp.DrawImage2 }, "the new session's notch drew a staged strip")
            rig.assertGlassMatchesBelief("after the new session's notch")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /**
     * `HANDOFF.md` §73: a reading that comes back short inside the settle window is asked again on
     * its own pump, half a second on. The verdict used to set the pace and schedule nothing, so on a
     * quiet link the re-read waited for the 5 s idle tick and the strip sat acked and not drawable
     * that long — and on glass the FIRST reading after a write is normally short. The pin is the gap
     * between a `pending` note and the stage note after it, twice in a row: the second re-read is a
     * whole idle period after the first on a tree without the pump.
     *
     * On a PACED link, because that is where the defect lives: an `instant` transport runs its
     * keepalive and battery poll every 50–60 ms, each answer is a shell message, every message is
     * followed by a pump — and the re-read then happens on time by accident (this pin stayed green
     * with the pump removed until the rig's link was given real pacing).
     */
    @Test
    fun aPendingReadingIsAskedAgainOnItsOwnPumpNotTheIdleTick(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope, SimTransport.Timing(ackMs = 5, bytesPerSec = 5_000_000.0, instant = false))
        try {
            rig.spy.shortStageChecks = 2
            rig.upWithTheDocStaged()
            fun t(line: String) = Regex("\"t\":(\\d+)").find(line)!!.groupValues[1].toLong()
            val stage = rig.notes("stage")
            val pending = stage.withIndex().filter { "pending" in it.value }
            assertEquals(2, pending.size, "two readings came back short inside the settle window: $stage")
            for ((i, line) in pending) {
                val next = stage.getOrNull(i + 1) ?: throw AssertionError("nothing followed the pending reading: $stage")
                val gap = t(next) - t(line)
                assertTrue(gap < 2_000, "the re-read came ${gap} ms after the pending reading — its own pump is half a second: $stage")
            }
            assertTrue(stage.any { "proved" in it }, "and the record was proven: $stage")
            assertTrue(rig.notes("stage").none { "shortfall" in it || "never landed" in it }, "a pending reading counts for nothing")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /**
     * LO-1F (decisions GG 2, GJ 2): the first pending answer after an ack is asked again once after 150 ms
     * (`CacheLedger.EARLY_REREAD_MS`); every later re-ask falls on that first answer + n × [CacheLedger.REREAD_PACE_MS] —
     * today's grid — never a whole pace after the early answer. Read from the shell's own notes: the first pending note
     * says 150, every later one a figure under 500 (today's form and the form "500 from the early answer" both say
     * exactly 500), then the strip is proven; and each note's figure is a lower bound on the gap to the next note (the
     * note first, then the clock: 0.64 R1, RD-4). Every stage check is held 3 ms, so no answer lands on the grid's own
     * millisecond. The decode lags every STAGE write until the third pending note. No upper bound by wall clock.
     * On the paced link (the pins above say why).
     */
    @Test
    fun theFirstPendingReadingIsAskedAgainEarlyThenOnItsOwnGrid_LO1F(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope, SimTransport.Timing(ackMs = 5, bytesPerSec = 5_000_000.0, instant = false))
        try {
            rig.spy.lagEveryStageWrite = true
            rig.spy.stageCheckDelayMs = 3
            rig.shell.start(); rig.settle("start")
            rig.shell.services.runOnShell { rig.shell.services.openWindow("doc", null) }
            rig.settle("open doc")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            fun pending() = rig.notes("stage").filter { "pending, asked again in" in it }
            rig.until("three pending readings of the staged strip", maxMs = 20_000) { pending().size >= 3 }
            rig.spy.lagEveryStageWrite = false; rig.spy.lagging = false     // the decode landed: the count is right from here
            rig.until("the strip proven", maxMs = 15_000) { rig.notes("stage").any { "proved" in it } }
            fun t(line: String) = Regex("\"t\":(\\d+)").find(line)!!.groupValues[1].toLong()
            fun pace(line: String) = Regex("asked again in (\\d+) ms").find(line)!!.groupValues[1].toLong()
            val stage = rig.notes("stage")
            val first = stage.indexOfFirst { "pending, asked again in" in it }
            val end = (maxOf(first, 0) until stage.size).firstOrNull { "proved" in stage[it] } ?: throw AssertionError("no proof after the pending readings: $stage")
            val run = stage.subList(maxOf(first, 0), end).filter { "pending, asked again in" in it }
            println("LO1F early re-ask (the rig; modeled): pending paces ${run.map { pace(it) }}, gaps ${run.zipWithNext { a, b -> t(b) - t(a) }}; " +
                "then ${stage[end]}")
            assertTrue(run.size >= 3, "three pending readings before the proof: $stage")
            assertEquals(150L, pace(run[0]), "the first pending answer after the ack is asked again early: ${run[0]}")
            for (l in run.drop(1)) assertTrue(pace(l) < CacheLedger.REREAD_PACE_MS, "a later re-ask falls on the first answer's grid, not a whole pace on: $l")
            for ((a, b) in run.zipWithNext()) assertTrue(t(b) - t(a) >= pace(a), "nothing is read sooner than the pace the note gives: $a → $b")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /**
     * `HANDOFF.md` §73: a reading still short AFTER the settle window is asked again one settle
     * window later, on a pump of its own. Two guards, each with its own observable:
     *  - the wait is the settle window, not the 500 ms re-read pace — the second settled short
     *    reading is the one that makes a shortfall, so at 500 ms a decode 2.5 s behind its ack is
     *    called lost and its record dropped. The test pumps the shell 0.7–1.7 s after the short
     *    reading while the decode still lags: nothing may be read then;
     *  - the re-read comes when the window ends, not with the 5 s idle tick. Measured on two
     *    records in a row: without the pump one re-read can land on time by the tick's phase.
     * The decode lags from each STAGE write until 1.8 s after the shell's settled short reading
     * of it, then the count is right. On a paced link (see the pin above).
     */
    @Test
    fun aShortReadingIsAskedAgainASettleWindowLaterOnItsOwnPump(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope, SimTransport.Timing(ackMs = 5, bytesPerSec = 5_000_000.0, instant = false))
        try {
            rig.spy.lagEveryStageWrite = true
            rig.shell.start(); rig.settle("start")
            rig.shell.services.runOnShell { rig.shell.services.openWindow("doc", null) }
            rig.settle("open doc")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            fun t(line: String) = Regex("\"t\":(\\d+)").find(line)!!.groupValues[1].toLong()
            fun shorts() = rig.notes("stage").filter { "short after the settle window" in it }
            var handled = 0
            var pokes = 0
            val t0 = System.currentTimeMillis()
            while (handled < 2 && System.currentTimeMillis() - t0 < 40_000) {
                val s = shorts()
                if (s.size > handled) {
                    val at = t(s[handled])
                    // pump the shell inside the paced window, the decode still lagging
                    while (System.currentTimeMillis() < at + 1_700) {
                        if (System.currentTimeMillis() >= at + 700) { rig.shell.services.runOnShell { }; pokes++ }
                        delay(100)
                    }
                    while (System.currentTimeMillis() < at + 1_800) delay(5)
                    rig.spy.lagging = false                  // the decode landed: the count is right from here
                    handled++
                    rig.until("the record is proven after its settled short reading", maxMs = 15_000) {
                        rig.notes("stage").count { "proved" in it } >= handled
                    }
                } else delay(5)
            }
            val stage = rig.notes("stage")
            assertEquals(2, handled, "two records each had a settled short reading: $stage")
            assertTrue(pokes >= 10, "the shell was pumped inside both windows ($pokes)")
            val idx = stage.withIndex().filter { "short after the settle window" in it.value }
            assertEquals(2, idx.size, "one settled short reading per record, never a second: $stage")
            for ((i, line) in idx) {
                val next = stage.getOrNull(i + 1) ?: throw AssertionError("nothing followed the short reading: $stage")
                val gap = t(next) - t(line)
                assertTrue("proved" in next, "the reading after a settled short one proves the record: $next")
                assertTrue(gap >= CacheLedger.SETTLE_MS, "nothing is read inside the settle window after a short reading (${gap} ms): $stage")
                assertTrue(gap < CacheLedger.SETTLE_MS + 600, "the re-read came ${gap} ms after the short reading — its own pump is the settle window: $stage")
            }
            assertTrue(stage.none { "shortfall" in it || "never landed" in it || "dropped" in it }, "a decode 3.9 s behind its ack loses nothing: $stage")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /**
     * `HANDOFF.md` §73: a strip whose render shows a face characters it has not drawn is not written
     * with the host's pixels for them. The render is the atlas's cue: the face gains the glyphs
     * first, and the strip is rendered again and written with them packed. Written at once, the
     * record stops matching the page the moment the glyphs are promoted — a staged notch lost, the
     * stale record resident in its place, and its cache writes spent for nothing (three strips of
     * ~14 KB per promotion of the book's face on the simulator walk of 2026-11-09). The observable
     * is the order in the journal: the face's gain, then the strip's ONE write. (This rasterizer's
     * host glyphs equal its cached ones, so the proof at the notch cannot tell here; AWT's do not.)
     * Mutation watched: the deferral removed (the strip is submitted before the gain).
     */
    @Test
    fun aStripThatShowsAFaceNewCharactersIsWrittenAfterTheFaceGainsThem(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            rig.doc.extra = mapOf(23 to " QXZ")          // first shown by the strip of lines 22..24, two strips ahead of the page
            rig.upWithTheDocStaged()
            rig.until("the strip with the new characters is staged and proven") { rig.shell.stagedProvenLines.any { it.first == 22 } }
            rig.settle("staged")
            val lines = Files.readAllLines(rig.tmp.resolve("journal.jsonl"))
            val gained = lines.indexOfFirst { "gained glyphs" in it && "QXZ" in it }
            val writes = lines.withIndex().filter { "\"kind\":\"stage\"" in it.value && "lines 22..24" in it.value && "submitted" in it.value }.map { it.index }
            assertTrue(gained >= 0, "the face gained the strip's characters: ${rig.notes("atlas").takeLast(5)}")
            assertEquals(1, writes.size, "the strip was written once: ${rig.notes("stage")}")
            assertTrue(writes[0] > gained, "and only after the face had gained what it shows (the gain is journal line $gained, the write ${writes[0]})")
            // the two notches up to it ship staged records, the second the strip in question
            repeat(2) { notch ->
                rig.until("strip for notch $notch staged") { rig.shell.stagedProvenLines.any { it.first == rig.nextExposed() } }
                rig.settle("before notch $notch")
                val n0 = rig.all().size
                rig.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); rig.settle("notch $notch")
                val flushes = rig.all().drop(n0).filter { it.label != "STAGE" }
                assertTrue(flushes.flatMap { it.ops }.any { it is DisplayOp.DrawImage2 }, "notch $notch shipped a staged draw: ${flushes.map(::shape)}")
                rig.assertGlassMatchesBelief("after notch $notch")
            }
            assertTrue(Files.readAllLines(rig.tmp.resolve("journal.jsonl")).none { "stage-proof" in it }, "no staged record failed its proof")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /** The paced re-read's pump is posted only to a running shell: a stopped shell's queue has no
     *  reader, a message posted to it is counted and never handled, and the shell then reads as
     *  busy to every wait that asks (`isQuiescent`) until some later session drains it.
     *  Mutation watched: the pump posted whatever the shell's state. */
    @Test
    fun aPacedReReadPostsNothingToAStoppedShell(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope, SimTransport.Timing(ackMs = 5, bytesPerSec = 5_000_000.0, instant = false))
        try {
            rig.spy.lagEveryStageWrite = true
            rig.shell.start(); rig.settle("start")
            rig.shell.services.runOnShell { rig.shell.services.openWindow("doc", null) }
            rig.settle("open doc")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            rig.until("a reading came back short inside the settle window: a re-read is paced") { rig.notes("stage").any { "pending" in it } }
            rig.shell.stop()
            assertTrue("queued=" !in rig.shell.quiescenceReport(), "the shell stopped with nothing queued: ${rig.shell.quiescenceReport()}")
            delay(CacheLedger.REREAD_PACE_MS + 400)          // the pace ends here, with the shell stopped
            assertTrue("queued=" !in rig.shell.quiescenceReport(), "nothing was posted to the stopped shell: ${rig.shell.quiescenceReport()}")
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun aWriteTheGlassesRefusedIsNeverDrawnAndStagingGivesUpBounded(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            rig.spy.breakStageWrites = true
            rig.shell.start(); rig.settle("start")
            rig.shell.services.runOnShell { rig.shell.services.openWindow("doc", null) }
            rig.settle("open doc")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            rig.until("the fonts go live") { rig.shell.cachedTextActive && rig.shell.cachedFontsLive.isNotEmpty() }
            // each shortfall waits out the settle window (2 s) and two paced settled readings, then the
            // record is staged again; three of those switch staging off
            rig.until("the shortfall is found and staging switches itself off", maxMs = 45_000) { rig.notes("stage").any { "off for the session" in it } }
            rig.settle("off")
            assertTrue(rig.notes("stage").any { "never landed" in it }, "the generation count named the missing writes: ${rig.notes("stage")}")
            assertEquals(0, rig.shell.stagedProvenCount, "nothing was ever proven")
            assertTrue(rig.shell.cachedTextActive, "the atlas is untouched by a shortfall (§66.1: a shortfall costs staging, never the fonts)")
            // 0.64: a staged strip's shortfall is said as a notice too (the same class as the atlas's). The
            // box takes focus after its grace, so it is dismissed before the notches below
            val box = rig.cacheNotices().firstOrNull() ?: throw AssertionError("the shortfall raised no notice: ${rig.shell.notifications.current}")
            assertEquals("cache/short", box.thread)
            assertTrue(box.body.startsWith("the glasses acknowledged ") && "staged strip(s) staged again" in box.body, box.body)
            // 0.64 R1 (review 1a, RC-3): the verdict that switches staging off says so in a box of its own
            // class. Three shortfalls a few seconds apart are ONE episode of `cache/short` — posted, updated
            // at the second, and the third (not a power of two) shown nowhere: the body that says
            // "staging is off" was only ever in the journal.
            val off = rig.cacheNotices().filter { it.thread == "cache/staging" }
            assertEquals(1, off.size, "the verdict that switched staging off is a notice of its own: ${rig.cacheNotices()}")
            assertTrue(off[0].body.startsWith("the glasses acknowledged ") && off[0].body.endsWith("staging is off for this session"), off[0].body)
            assertTrue(rig.cacheNotices().none { it.thread == "cache/short" && "staging is off" in it.body }, "one box per verdict: ${rig.cacheNotices()}")
            // (an atlas message read in a short interval — the first notice's own glyphs — goes once more with
            // it: the count cannot say which of an interval's messages was the short one)
            rig.dismissNotices()
            repeat(3) { rig.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); rig.settle("notch $it") }
            assertEquals(0L, rig.shell.stagedRectsShipped, "no draw from a record the glasses never took")
            assertTrue(rig.all().flatMap { it.ops }.none { it is DisplayOp.DrawImage2 && it.w > 255 }, "no record draw on the wire")
            rig.assertGlassMatchesBelief("after the notches (pixels and text draws)")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /**
     * RC-3, part two (review 1a). The same three strip shortfalls with the glass's lag on every atlas
     * message: the first reading after each one is one short (pending, asked again half a second on).
     * A strip shortfall whose interval holds atlas messages sends those once more — and until this
     * round the strip was staged again INSIDE the re-send's pending pace (the staging lane had no hold
     * on an open count). The strip's own lost write was then read in one interval with re-sends that
     * had been counted, and the verdict said `cache/lost`: "short again after a re-send … nothing more
     * is sent" about writes that landed (watched on the tree before: the second shortfall read
     * "1 short after a re-send (2 re-sent, 2 other write(s) read with it)").
     * Now no strip is taken while a shortfall's re-send is owed or unjudged: the re-send is judged by
     * itself first. Staging still reaches "off for the session" — the hold releases each time.
     * (Still there, and not this pin's: the session's FIRST strip goes out inside the first upload's
     * own pending pace, so the first shortfall's interval holds that upload and sends it once more.)
     * Mutation watched: the hold removed from `pumpStage`.
     */
    @Test
    fun noStripIsStagedWhileAReSendIsUnjudgedSoNoCountedWriteIsCalledLost(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            rig.spy.breakStageWrites = true
            rig.spy.shortCountAfterEveryAtlas = true
            rig.shell.start(); rig.settle("start")
            rig.shell.services.runOnShell { rig.shell.services.openWindow("doc", null) }
            rig.settle("open doc")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            rig.until("the fonts go live") { rig.shell.cachedTextActive && rig.shell.cachedFontsLive.isNotEmpty() }
            rig.until("three strip shortfalls: staging switches itself off", maxMs = 60_000) { rig.notes("stage").any { "off for the session" in it } }
            rig.barrier(); rig.barrier()
            assertTrue(rig.cacheNotices().none { it.thread == "cache/lost" }, "no write that was counted is called lost: ${rig.cacheNotices().filter { it.thread == "cache/lost" }}")
            assertTrue(rig.notes("atlas").none { "count short again" in it }, "no re-send is called short again: ${rig.notes("atlas").filter { "count short again" in it }}")
            // the scene's shape: a re-send was made, and judged by itself between two strips (without one this pin measures nothing)
            assertTrue(rig.notes("atlas").any { "\"detail\":\"re-send counted" in it }, "a re-send was counted between the strips: ${rig.notes("atlas").takeLast(6)}")
            assertEquals(1, rig.cacheNotices().count { it.thread == "cache/staging" }, "staging went off, said once: ${rig.cacheNotices()}")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /**
     * C3 OM-1P. One middle piece of a staged record is acked and never applied (its entry's offset rewritten past the
     * cache: the model acks it, then refuses it, 5); every other write lands. The count is the one judge, and it heals the
     * record. In order: the count reads short, and a notch over the record's band ships no draw from it (pixels; belief
     * equals the glass); the ledger's two verdicts — Short ("settled reading 1"), then Shortfall ("never landed") — are
     * said in the journal (`stage`) and the shortfall in a `cache/short` notice; the record's pieces are written again,
     * each exactly once and the same bytes; the count proves the record; the next notch over the band draws from it, and
     * both lenses equal those of the same scene with no write lost. The record is the first strip a relayout stages (the
     * next notch's), and the interval is its pieces alone: the scene's chrome glyphs were gained before the hook, the
     * page's strips proven and the count agreed (the notice's count of acked writes is the record's pieces).
     * The refusal twin ([zwrite]: a C1 build at stage 1, ZWRITE in force): the lost piece is a mode-25 message and RIGHT's
     * refusal record names 25 — mode 25 is withdrawn for the session (said once), the second copy goes as mode 19, and
     * nothing after the first copy goes as mode 25.
     * Mutation watched: the shortfall's records left in the registry (`OM1P-shortfall-keeps`: nothing is written again).
     */
    @Test
    fun aMissingPieceOfAStagedRecordIsFoundByTheCountAndWrittenAgainOnce(): Unit = runBlocking { missingPieceHealed(zwrite = false) }

    @Test
    fun aRefusedMode25PieceOfAStagedRecordGoesAgainAsMode19_OMP(): Unit = runBlocking { missingPieceHealed(zwrite = true) }

    /** Up on the document with strips of eight lines (a record of three pieces or more), a notice shown and dismissed, and
     *  a notch down and back — so nothing of the scene's own brings a face live or gains the chrome a glyph later: the
     *  session's first notice brings its faces live, and a live-set change drops the page's records (the shortfall's
     *  notice would drop the strip being written again); the first visit to line 8 gains the chrome a glyph (an atlas
     *  message in the interval, sent once more by the shortfall). Each stop waits for the strips the page wants, proven,
     *  and the count agreed on every write. */
    private suspend fun pageStaged(r: Rig) {
        r.doc.step = 8
        r.upWithTheDocStaged()
        agreed(r, "at the top", 16, 24, 32)
        r.shell.services.notifyInternal("test", "the glasses acknowledged 0 cache write(s) and counted 0 — the notice's faces go live before the scene")
        r.until("the notice is up") { r.shell.notifications.current != null }
        r.dismissNotices()
        agreed(r, "after the notice", 16, 24, 32)
        r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); r.settle("down")
        agreed(r, "at line 8", 24, 32, 0, 40)
        r.shell.postGesture(EvenHubMsg.EV_SCROLL_TOP); r.settle("back to the top")
        agreed(r, "back at the top", 16, 24, 32)
    }

    private suspend fun agreed(r: Rig, at: String, vararg lines: Int) {
        r.until("$at: the strips the page wants proven and the count agreed on every write") {
            r.shell.stagedProvenLines.map { it.first }.containsAll(lines.toList()) && r.shell.cacheCountUnjudged == 0L }
        r.settle(at)
    }

    /** Another layout of the same page: every record goes, and the page's strips are staged again, the next notch's first. */
    private fun relayout(r: Rig) {
        r.doc.layoutKey = Any()
        r.shell.services.runOnShell { r.shell.services.requestRender(r.doc) }
    }

    private fun details(r: Rig, kind: String) = r.notes(kind).map { it.substringAfter("\"detail\":\"").substringBefore("\"") }

    private suspend fun missingPieceHealed(zwrite: Boolean) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ref = Rig(scope, zwrite = zwrite)
        val rig = Rig(scope, zwrite = zwrite)
        val key = "lines 16..23"                  // the first strip a relayout at the top stages: the next notch's
        val down = EvenHubMsg.EV_SCROLL_BOTTOM; val up = EvenHubMsg.EV_SCROLL_TOP
        try {
            // the run with no loss: the same page and gestures, every write landing
            pageStaged(ref)
            relayout(ref)
            ref.until("ref: the strip of $key staged again for the new layout") {
                ref.notes("stage").any { "another layout" in it } && ref.shell.stagedProvenLines.any { it.first == 16 } }
            for (g in listOf(down, up)) { ref.shell.postGesture(g); ref.settle("ref: notch $g") }
            ref.until("ref: the strip of $key proven") { ref.shell.stagedProvenLines.any { it.first == 16 } }
            ref.shell.postGesture(down); ref.settle("ref: down over the band of $key")
            ref.assertGlassMatchesBelief("ref, at line 8")
            val want = listOf(ref.lens(true), ref.lens(false))
            ref.shell.stop()

            pageStaged(rig)
            val stage0 = rig.all().count { it.label == "STAGE" }
            val notes0 = details(rig, "stage").size
            val atlas0 = details(rig, "atlas").size
            // the hook: the next record's piece 1 goes as it is and arms the break; piece 2 goes past the cache and disarms it
            val seen = java.util.concurrent.atomic.AtomicInteger(0)
            rig.spy.onStageSubmit = { _ -> when (seen.incrementAndGet()) { 1 -> rig.spy.breakStageWrites = true; 2 -> rig.spy.breakStageWrites = false } }
            val right = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()      // RIGHT's cache writes from here, as they arrive
            rig.sim.imageObserver = { arm, img -> val m = img[0].toInt() and 0x7F; if (arm == Arm.RIGHT && (m == 19 || m == 25)) right += img }
            relayout(rig)
            fun mine() = details(rig, "stage").drop(notes0)
            val firstRe = Regex("""^lines 16\.\.23 \((\d+) B at (\d+)\) submitted as flush \d+ — piece 1 of (\d+) """)
            rig.until("the strip of $key submitted for the new layout") { mine().any { firstRe.containsMatchIn(it) } }
            assertTrue(mine().first().startsWith("dropped ") && "another layout" in mine().first(), "the relayout dropped the records first: ${mine()}")
            val m1 = firstRe.find(mine().first { firstRe.containsMatchIn(it) })!!.groupValues
            val off1 = m1[2].toInt(); val n = m1[3].toInt()
            assertTrue(n >= 3, "the record goes in three pieces or more, so piece 2 is a middle one: ${mine()}")
            rig.until("the strip of $key written to its last piece") { mine().any { it.startsWith("$key: piece $n of $n ") } }

            // 1. the count reads short, and nothing is drawn from the unproven record
            rig.until("the count reads short after the settle window") { mine().any { "short after the settle window (settled reading 1)" in it } }
            val n1 = rig.all().size
            rig.shell.postGesture(down); rig.settle("down over the band of the unproven record")
            val downFlushes = rig.all().drop(n1).filter { it.label != "STAGE" }
            assertTrue(downFlushes.isNotEmpty() && downFlushes.flatMap { it.ops }.none { it is DisplayOp.DrawImage2 && it.w > 255 },
                "the band of $key went as pixels, nothing drawn from the unproven record: ${downFlushes.map(::shape)}")
            rig.assertGlassMatchesBelief("the band of $key while its record is unproven")
            rig.shell.postGesture(up); rig.settle("back to the top: the strip of $key wanted again")
            assertTrue(mine().none { "never landed" in it }, "the scene: both notches came while the count read short, before the shortfall: ${mine()}")

            // 2. the verdicts the journal reads: Short, then Shortfall; the shortfall a notice
            rig.until("two settled short readings: a shortfall") { mine().any { "never landed" in it } }
            val v = mine()
            val iShort = v.indexOfFirst { "short after the settle window" in it }; val iFall = v.indexOfFirst { "never landed" in it }
            assertTrue(iShort in 0 until iFall, "Short, then Shortfall: $v")
            assertEquals(1, v.count { "short after the settle window" in it }, "one settled short reading before the shortfall: $v")
            assertTrue("read the generation 1 short after the settle window (settled reading 1)" in v[iShort], v[iShort])
            assertTrue(v[iFall].endsWith("the generation says 1 of the cache writes since the last reading never landed — 1 record(s) dropped"),
                "${v[iFall]}; the count's own notes since the hook: ${details(rig, "atlas").drop(atlas0)}")
            rig.until("the shortfall is a notice") { rig.cacheNotices().any { it.thread == "cache/short" } }
            assertEquals("the glasses acknowledged $n cache write(s) and counted ${n - 1} — 1 staged strip(s) staged again",
                rig.cacheNotices().single { it.thread == "cache/short" }.body, "the interval is the record's $n pieces, one not counted")

            // 3. the record's pieces written again, each once and the same bytes; the count proves it
            rig.until("the strip of $key written again and proven by the count") {
                val s = mine()
                val again = s.indexOfLast { it.startsWith("$key (") && "submitted as flush" in it }
                again > iFall && s.drop(again).any { it.startsWith("the stage check proved 1 record(s)") }
            }
            val subs = mine().filter { it.startsWith("$key (") && "submitted as flush" in it }
            assertEquals(2, subs.size, "the strip written twice — the first copy and the one the count asked for: ${mine()}")
            val m2 = firstRe.find(subs[1])!!.groupValues
            val off2 = m2[2].toInt()
            assertEquals(m1[1], m2[1], "the same record, the same size"); assertEquals(n, m2[3].toInt(), "in as many pieces")
            val st = rig.all().filter { it.label == "STAGE" }.drop(stage0).map(::dataOf)
            assertTrue(st.size >= 2 * n && st.take(2 * n).all { it.size == 1 }, "two copies of the record, one write a piece: ${st.map { w -> w.map { it.first } }}")
            val first = st.take(n).map { it.single() }; val second = st.drop(n).take(n).map { it.single() }
            for (i in 0 until n) {
                assertEquals(if (i == 1) 0xFFFF * 4 else off1 + i * Shell.STAGE_CHUNK, first[i].first, "the first copy's piece ${i + 1} (the second went past the cache)")
                assertEquals(off2 + i * Shell.STAGE_CHUNK, second[i].first, "the second copy's piece ${i + 1} at its place")
                assertTrue(first[i].second.contentEquals(second[i].second), "piece ${i + 1} written again with the same bytes")
            }

            // 4. the record is used, and the picture is the one of the run with no loss
            rig.dismissNotices()
            val n3 = rig.all().size
            rig.shell.postGesture(down); rig.settle("down over the band of $key")
            val draws = rig.all().drop(n3).filter { it.label != "STAGE" }.flatMap { it.ops }.filterIsInstance<DisplayOp.DrawImage2>().filter { it.w > 255 }
            assertTrue(draws.isNotEmpty() && draws.all { it.off4 == off2 / 4 }, "the band of $key drawn from the record written again (off4 ${off2 / 4}): $draws")
            rig.assertGlassMatchesBelief("at line 8, the band from the record")
            // the page's rows, whole: every row above the content's bottom edge. Below it the status row says the fault
            // episode the shortfall opened (`raiseFault`), which the run with no loss has not had — printed, not compared
            val pageBottom = rig.shell.layout.content.y + rig.shell.layout.content.h
            for ((i, left) in listOf(true, false).withIndex()) {
                val g = rig.lens(left); val w = want[i]
                var diffs = 0; var at: String? = null
                var below = 0; var x0 = 640; var y0 = 480; var x1 = -1; var y1 = -1
                for (y in 0 until 480) for (x in 0 until 640) if (g[x, y] != w[x, y]) {
                    if (y < pageBottom) { diffs++; if (at == null) at = "($x,$y) ${g[x, y]} vs ${w[x, y]}" }
                    else { below++; x0 = minOf(x0, x); y0 = minOf(y0, y); x1 = maxOf(x1, x); y1 = maxOf(y1, y) }
                }
                assertEquals(0, diffs, "${if (left) "L" else "R"}: the page differs from the run with no loss ($diffs px above row $pageBottom, first $at)")
                println("OM-1P ${if (zwrite) "zwrite" else "plain"} ${if (left) "L" else "R"}: the page's rows 0..${pageBottom - 1} equal the run with no loss; " +
                    "below them $below px differ" + (if (below > 0) " in [$x0..$x1] x [$y0..$y1]" else ""))
            }

            // never a third time
            delay(2 * CacheLedger.SETTLE_MS + 600)
            rig.settle("two settle windows on")
            val writes = rig.all().filter { it.label == "STAGE" }.drop(stage0).flatMap(::dataOf)       // from the hook on
            for (i in 0 until n) assertEquals(2, writes.count { it.second.contentEquals(first[i].second) }, "piece ${i + 1} written twice, never a third time")
            assertEquals(1, details(rig, "stage").count { "never landed" in it }, "one shortfall: ${mine()}")

            if (zwrite) {
                fun mode(img: ByteArray) = img[0].toInt() and 0x7F
                fun at(img: ByteArray) = ((img[1].toInt() and 0xFF) or ((img[2].toInt() and 0xFF) shl 8)) * 4
                val r = right.toList()
                assertEquals(25, mode(r[1]), "the lost piece went as mode 25 (ZWRITE in force, the list shrank): ${r.map(::mode)}")
                val said = details(rig, "glass").filter { it.startsWith("mode 25 refused by RIGHT") }
                assertEquals(1, said.size, "the withdrawal said once: ${details(rig, "glass").takeLast(4)}")
                for (i in 0 until n) assertTrue(r.any { mode(it) == 19 && at(it) == off2 + i * Shell.STAGE_CHUNK },
                    "the second copy's piece ${i + 1} reached RIGHT as mode 19: ${r.map { "${mode(it)}" + if (mode(it) == 19) "@${at(it)}" else "" }}")
                assertTrue(r.drop(n).all { mode(it) == 19 }, "nothing after the first copy went as mode 25: ${r.map(::mode)}")
                assertFalse(rig.spy.nextListDeflates(), "mode 25 stays off for the session")
            }
            rig.shell.stop()
        } finally {
            scope.cancel()
            ref.tmp.toFile().deleteRecursively()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun aWriteTheLaneRefusesGoesAgainThenStagingGivesUpBounded(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            rig.spy.refuseStageSubmits = true
            rig.shell.start(); rig.settle("start")
            rig.shell.services.runOnShell { rig.shell.services.openWindow("doc", null) }
            rig.settle("open doc")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            rig.until("the fonts go live") { rig.shell.cachedTextActive && rig.shell.cachedFontsLive.isNotEmpty() }
            rig.until("three refused submits switch staging off") { rig.notes("stage").any { "off for the session" in it } }
            assertEquals(2, rig.notes("stage").count { "goes again later" in it }, "the first two went again: ${rig.notes("stage")}")
            assertEquals(0, rig.shell.stagedResidentCount)
            repeat(2) { rig.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); rig.settle("notch $it") }
            rig.assertGlassMatchesBelief("after the notches")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun theAtlasLaysOutBelowTheReserveAndTheRecordsLandAboveIt(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            rig.upWithTheDocStaged()
            assertTrue(rig.notes("atlas").any { "built for contract 2 (per-lens draws, 96 KiB)" in it },
                "the atlas is laid out over the cache minus the reserve: ${rig.notes("atlas").take(3)}")
            val atlasWrites = rig.all().filter { it.label == "ATLAS" }.flatMap(::writesOf)
            val stageWrites = rig.all().filter { it.label == "STAGE" }.flatMap(::writesOf)
            assertTrue(atlasWrites.isNotEmpty() && stageWrites.isNotEmpty(), "both kinds of write went out")
            assertTrue(atlasWrites.all { (off, len) -> off + len <= RESERVE_START }, "every atlas write stays below ${RESERVE_START}: ${atlasWrites.filter { it.first + it.second > RESERVE_START }}")
            assertTrue(stageWrites.all { (off, len) -> off >= RESERVE_START && off + len <= 160 * 1024 && off % 4 == 0 }, "every record write lands in the reserve, 4-byte aligned: ${stageWrites.filter { it.first < RESERVE_START }}")
            assertTrue(stageWrites.all { (_, len) -> len <= Shell.STAGE_CHUNK }, "record writes are chunked")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /** OM-1 (spec §5 pin 5): every message of an atlas batch goes deflated where ZWRITE is in force — each ATLAS flush's
     *  bytes on the wire (the journal's `done`) below its list's bytes (`submit`; a list of 64 B or less may not shrink).
     *  Until OM-1 only a batch's first did: a batch is read at its end, and the one compressed slot stayed taken until then. */
    @Test
    fun everyMessageOfAnAtlasBatchGoesDeflated_OM(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope, zwrite = true)
        try {
            rig.upWithTheDocStaged()
            assertEquals(0x24, rig.spy.state.value.flagsInForce and 0x24, "DRAW2 and ZWRITE in force")
            val atlas = rawAndWire(Files.readAllLines(rig.tmp.resolve("journal.jsonl")), "ATLAS")
            assertTrue(atlas.size >= 2 && atlas.filter { it.first > 64 }.all { (raw, wire) -> wire != null && wire < raw }, "every ATLAS flush over 64 B deflated (list B to wire B): $atlas")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    // ---- 0.64: the count is read wherever the shell is (`Shell.pumpLedger`)

    /**
     * S2. At Main, with no window open, a reading that comes back short inside the settle window is
     * asked again on its own pump, half a second on — until 0.64 no reading was asked at Main at
     * all (the reader needed a focused document). On a paced link, where a missing pump shows (see
     * `aPendingReadingIsAskedAgainOnItsOwnPumpNotTheIdleTick`). The notes are the count's own
     * (kind `atlas`): no strip is involved.
     * Mutation watched: the pump removed from the pending verdict (the re-read waits for the idle tick).
     */
    @Test
    fun aPendingReadingAtMainIsAskedAgainOnItsOwnPump(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope, SimTransport.Timing(ackMs = 5, bytesPerSec = 5_000_000.0, instant = false))
        try {
            rig.spy.shortCountReads = 2
            rig.shell.start(); rig.settle("start")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            rig.until("the first upload is judged by the count, at Main") { rig.notes("atlas").any { "\"detail\":\"count ok" in it } }
            fun t(line: String) = Regex("\"t\":(\\d+)").find(line)!!.groupValues[1].toLong()
            val counts = rig.notes("atlas").filter { "\"detail\":\"count " in it }
            val pending = counts.withIndex().filter { "count pending — the cache count" in it.value }
            assertEquals(2, pending.size, "two readings came back short inside the settle window: $counts")
            for ((i, line) in pending) {
                val next = counts.getOrNull(i + 1) ?: throw AssertionError("nothing followed the pending reading: $counts")
                val gap = t(next) - t(line)
                // 1.5 s, not the older pin's 2 s: without the pump the re-read here came 2,044 ms on (watched)
                assertTrue(gap < 1_500, "the re-read came $gap ms after the pending reading — its own pump is half a second: $counts")
            }
            assertTrue(rig.notes("stage").none { "pending" in it }, "no strip is involved: these are not staging's notes: ${rig.notes("stage")}")
            assertTrue(counts.none { "count short" in it }, "a pending reading counts for nothing: $counts")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /**
     * RC-2 (review 1a). A reading of the count that is NOT ANSWERED — the transport's null: its first
     * write failed, or its session is ending — is asked again one pace later (2 s) on a pump of its
     * own. Until this round the null set no pace, and the loop pumps after every message: the same
     * question was asked again within milliseconds, and three unanswered readings — the bound that
     * switches the count and Page staging off for the session — were one event, not three.
     * The observable is the gap between the unanswered ask and the next one: no sooner than the pace
     * (a lower bound: a slow machine can only widen it), and well before anything else pumps the
     * shell (so the pump at the pace's end exists). On a paced link, where a missing pump shows, and in a SECOND
     * session — started with the row already on, so no settings save lands near the pace's end to
     * pump the shell by accident (the save tick is 2 s after a row change: the pending pin above read
     * exactly that under its own mutation).
     * Mutations watched: the pace's test removed from `tryLedgerRead` (the gap is milliseconds); the
     * pump removed from the unanswered branch (the re-ask came 3,168 ms on, with the session's next message).
     */
    @Test
    fun anUnansweredReadingIsAskedAgainAPaceLaterOnItsOwnPump(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope, SimTransport.Timing(ackMs = 5, bytesPerSec = 5_000_000.0, instant = false))
        try {
            fun oks() = rig.notes("atlas").count { "\"detail\":\"count ok" in it }
            rig.shell.start(); rig.settle("start")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            rig.until("the first upload is judged by the count, at Main") { oks() > 0 }
            rig.settle("judged")
            rig.shell.stop()
            val ok0 = oks()
            val asked0 = rig.spy.countAskedAtMs.size
            val unread0 = rig.notes("atlas").count { "count unread" in it }
            rig.spy.nullCountReads.set(1)                    // the next session's base: its first ask is not answered
            rig.shell.start()
            rig.until("the second session's upload is judged after all", maxMs = 20_000) { oks() > ok0 }
            val asks = rig.spy.countAskedAtMs.drop(asked0)
            assertTrue(asks.size >= 2, "the unanswered reading was asked again: $asks")
            val gap = asks[1] - asks[0]
            assertTrue(gap >= 1_900, "an unanswered reading is not asked again inside its pace: the next ask came $gap ms later — ${rig.notes("atlas").takeLast(4)}")
            // 2,800, not the idle tick's 5,000: watched with the pump removed, the re-ask came 3,168 ms on —
            // the next thing that pumps a quiet shell in this scene, about 3 s after the session's start;
            // with the pump it is the pace plus 20 ms
            assertTrue(gap < 2_800, "and it is asked again when the pace ends, on its own pump, not by whatever pumps the shell next: $gap ms")
            val unread = rig.notes("atlas").filter { "count unread" in it }.drop(unread0)
            assertEquals(1, unread.size, "one unanswered reading, said once: $unread")
            assertTrue("asked again in 2000 ms" in unread[0], unread[0])
            assertTrue(rig.notes("atlas").none { "count off" in it } && rig.notes("stage").none { "off for the session" in it },
                "one unanswered reading switches nothing off: ${rig.notes("atlas").takeLast(3)}")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /**
     * S3. The count's reading is the cache's, not staging's: a clear of the registry (here the Page
     * staging row going off and on) no longer drops a reading on its way, and so no longer releases
     * the write lanes under it. Until 0.64 `stageClear` cleared the flag, and the row coming back
     * wrote a strip while the reading that spoke for the writes before it was still out.
     * Mutation watched: `stageClear` clearing the reading's flag again (a STAGE write leaves under it).
     */
    @Test
    fun aStageClearDoesNotReleaseTheLanesUnderAReading(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            rig.spy.holdStageChecks = gate
            rig.shell.start(); rig.settle("start")
            rig.shell.services.runOnShell { rig.shell.services.openWindow("doc", null) }
            rig.settle("open doc")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            rig.until("a strip is acked and its reading is out, held") { rig.spy.stageChecksAsked.get() >= 1 }
            rig.settle("the reading held")
            fun cacheWrites() = rig.all().count { it.label == "STAGE" || it.label == "ATLAS" }
            val n = cacheWrites()
            val clears = rig.shell.stageClears
            rig.shell.updateSettings { it.copy(pageStaging = "off") }
            rig.until("the row off clears the registry") { rig.shell.stageClears > clears && rig.shell.stagedResidentCount == 0 }
            rig.shell.updateSettings { it.copy(pageStaging = "on") }
            rig.barrier(); delay(300); rig.barrier()
            assertEquals(n, cacheWrites(), "no cache write while the reading is on its way: ${rig.notes("stage").takeLast(3)}")
            gate.complete(Unit); rig.spy.holdStageChecks = null
            rig.until("staging resumes after the reading and a strip is proven") { rig.shell.stagedProvenCount > 0 }
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /**
     * S4. After a STAGE write whose ack never came (what landed is unknown) the count's base is read
     * BEFORE the next strip is written: `pumpStage`'s backstop, the twin of `pumpAtlas`'s. Without
     * it the strip went out against a count that could only re-base, and was then dropped at that
     * re-base and written a third time.
     * Mutation watched: the base backstop removed from `pumpStage` (no reading between the lost write and the next).
     */
    @Test
    fun aLostStageWriteIsReBasedBeforeTheNextStrip(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            rig.spy.failStageDone = setOf(1)
            rig.upWithTheDocStaged()
            assertTrue(rig.notes("stage").any { "failed" in it && "goes again later" in it }, "the first strip's write was lost: ${rig.notes("stage").take(4)}")
            val t = rig.spy.trace()
            val lost = t.indexOf("stage")
            val next = t.withIndex().first { it.index > lost && it.value == "stage" }.index
            assertTrue(t.subList(lost + 1, next).contains("count"), "a reading of the count stands between the lost write and the next strip: ${t.take(next + 2)}")
            assertTrue(rig.notes("stage").none { "re-based the generation count" in it }, "so no acked strip had to go again at a late re-base: ${rig.notes("stage")}")
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    /**
     * F1 of the 0.64 design review: staging's three shortfalls count only an interval that held a
     * staged strip's write. With the count read everywhere an atlas-only shortfall is the usual
     * kind — at Main, in a list — and three of them in a session must not switch Page staging off
     * (`aWriteTheGlassesRefusedIsNeverDrawnAndStagingGivesUpBounded` still reaches "off" at three
     * strips). Three atlas-only shortfalls at Main here, each from the `cache=miscount` probe on the
     * simulator; then the document opens and a strip is staged and proven.
     * Mutation watched: the lane test removed from the count (staging is off before the document opens).
     */
    @Test
    fun threeAtlasOnlyShortfallsDoNotSwitchPageStagingOff(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rig = Rig(scope)
        try {
            rig.shell.start(); rig.settle("start")
            rig.shell.updateSettings { it.copy(cachedText = "on") }
            rig.until("the fonts go live") { rig.shell.cachedTextActive && rig.shell.cachedFontsLive.isNotEmpty() }
            rig.until("the first upload is judged") { rig.notes("atlas").any { "\"detail\":\"count ok" in it } }
            repeat(3) { i ->
                rig.until("nothing unread before shortfall ${i + 1}") { rig.shell.cacheCountUnjudged == 0L }
                rig.spy.devProbe("cache", "miscount")
                rig.until("atlas-only shortfall ${i + 1}", maxMs = 20_000) { rig.notes("atlas").count { "count short — RIGHT's generation is" in it } == i + 1 }
                rig.until("its re-send is counted", maxMs = 20_000) { rig.notes("atlas").count { "\"detail\":\"re-send counted" in it } == i + 1 }
            }
            assertTrue(rig.notes("stage").none { "off for the session" in it }, "three atlas-only shortfalls leave staging on: ${rig.notes("stage")}")
            rig.dismissNotices()
            rig.shell.services.runOnShell { rig.shell.services.openWindow("doc", null) }
            rig.until("the document's next strip is staged and proven", maxMs = 20_000) { rig.shell.stagedProvenLines.any { it.first == rig.nextExposed() } }
            assertTrue(rig.notes("stage").none { "off for the session" in it })
            rig.shell.stop()
        } finally {
            scope.cancel()
            rig.tmp.toFile().deleteRecursively()
        }
    }

    // ---- the pure parts

    private fun rec(first: Int, bytes: Int): StagedRecord =
        StagedRecord(StageKey("k", first, 3, 24, 596), Gray8(4, 4), ByteArray(bytes))

    @Test
    fun theRingWrapsEvictsTheUnpinnedAndRefusesToEvictAPinnedRecord() {
        val ring = StageRing(1000, 1000 + 100)
        val a = rec(0, 40); val b = rec(3, 40)
        assertEquals(emptyList(), ring.place(a) { false }); assertEquals(1000, a.off)
        assertEquals(emptyList(), ring.place(b) { false }); assertEquals(1040, b.off)
        // the third does not fit at the pointer: it wraps to the start and evicts a
        val c = rec(6, 40)
        assertEquals(listOf(a), ring.place(c) { false })
        assertEquals(1000, c.off); assertEquals(-1, a.off)
        assertEquals(listOf(b, c).toSet(), ring.resident.toSet())
        // a fourth would evict b at the pointer or c at the start; both pinned: refused, nothing changes
        val d = rec(9, 40)
        assertNull(ring.place(d) { it === b || it === c })
        assertEquals(-1, d.off); assertEquals(1040, b.off); assertEquals(1000, c.off); assertEquals(2, ring.resident.size)
        // with only b pinned it goes at the start, evicting c
        assertEquals(listOf(c), ring.place(d) { it === b })
        assertEquals(1000, d.off); assertEquals(-1, c.off)
        val c2 = rec(6, 40)
        // sizes are padded to 4 and bounded by the reserve
        assertEquals(44, rec(12, 41).size4)
        assertNull(ring.place(rec(12, 101)) { false })
        ring.free(b); assertEquals(-1, b.off); assertEquals(listOf(d), ring.resident)
        ring.clear(); assertEquals(-1, d.off); assertTrue(ring.resident.isEmpty())
        assertEquals(-1, c2.off)
    }

    @Test
    fun theLedgerProvesByCountingWaitsOutTheSettleWindowAndKeepsRecordsOnAnExtraBump() {
        val l = CacheLedger()
        assertTrue(l.answer(gen = 7, sendAcked = 0, sendAtlasAcked = 0, settled = true) is CacheLedger.Verdict.Base)
        l.writeAcked(2, atlas = true); l.writeAcked(3, atlas = false)
        // a matching count proves whether or not the window has passed
        val proven = l.answer(gen = 12, sendAcked = 5, sendAtlasAcked = 2, settled = false)
        assertTrue(proven is CacheLedger.Verdict.Proven && proven.upTo == 5L, "$proven")
        // one write's bump not there yet: pending inside the window, short after it, a shortfall on the
        // second settled short reading
        l.writeAcked(2, atlas = false)
        assertTrue(l.answer(13, 7, 2, settled = false) is CacheLedger.Verdict.Pending)
        assertTrue(l.answer(13, 7, 2, settled = false) is CacheLedger.Verdict.Pending)
        assertEquals(0, l.shortReads, "a pending reading counts for nothing")
        assertTrue(l.answer(13, 7, 2, settled = true) is CacheLedger.Verdict.Short)
        val sf = l.answer(13, 7, 2, settled = true)
        assertTrue(sf is CacheLedger.Verdict.Shortfall && sf.missing == 1L && !sf.atlasInvolved && sf.atlasWrites == 0L && sf.fromAcked == 5L && sf.toAcked == 7L, "$sf")
        assertEquals(0L, l.unjudged, "a shortfall re-bases: nothing is left to judge")
        // re-based at 13: the bump that landed late reads as an extra one — re-based, nothing dropped
        l.writeAcked(1, atlas = true)
        val fo = l.answer(16, 8, 3, settled = true)
        assertTrue(fo is CacheLedger.Verdict.Foreign && fo.extra == 2L && fo.toAcked == 8L, "$fo")
        assertEquals(16L, l.baseGen)
        // an atlas chunk in a shortfall's interval implicates the atlas
        l.writeAcked(1, atlas = true)
        assertTrue(l.answer(16, 9, 4, settled = true) is CacheLedger.Verdict.Short)
        val sf2 = l.answer(16, 9, 4, settled = true)
        assertTrue(sf2 is CacheLedger.Verdict.Shortfall && sf2.atlasInvolved && sf2.atlasWrites == 1L, "$sf2")
        // a lost write: the next reading can only re-base
        l.writeAcked(1, atlas = false); l.writeLost()
        assertEquals(1L, l.unjudged, "a write acked past the last agreed reading is owed one")
        val lostBase = l.answer(17, 10, 4, settled = true)
        assertTrue(lostBase is CacheLedger.Verdict.Base && !lostBase.first, "a base after a lost write is not the session's first")
        assertEquals(0L, l.unjudged)
        assertTrue(l.answer(17, 10, 4, settled = true) is CacheLedger.Verdict.Proven)
        // 0.64: a layout replaced under unjudged writes — the next reading can only re-base, whatever it reads
        l.writeAcked(2, atlas = true); l.rebaseNext()
        assertTrue(l.unsure)
        assertTrue(l.answer(18, 12, 6, settled = true) is CacheLedger.Verdict.Base, "one short of two, and no shortfall: it re-bases")
        assertTrue(l.answer(18, 12, 6, settled = true) is CacheLedger.Verdict.Proven)
        l.reset(); assertNull(l.baseGen); assertEquals(0L, l.acked)
        val firstBase = l.answer(3, 0, 0, settled = false)
        assertTrue(firstBase is CacheLedger.Verdict.Base && firstBase.first)
    }

    /**
     * C3 X6T (decisions AW): the count's ledger and the glasses' generation cannot end up apart through any ordering of
     * one reading and one cache write. The events: the reading sent (Rs, its counts taken; the shell sends one only when
     * no booked write is open), the write sent (Ws), the glasses applying it (Wg), its ack counted (Wa), the glasses
     * answering (Rg, the generation taken) and the answer judged (Ra); Ws before Wg and Wa (in either order: the ack
     * precedes the decode), Rs before Rg before Ra, and never Rs between Ws and Wa. Every ordering gives Void (the write
     * went under the reading), Proven or Pending (a bump still on its way, inside the window its ack restarted) — never
     * an extra bump, a short or a base one write off — and a reading after it all proves the count at the new generation.
     */
    @Test
    fun noOrderingOfAReadingAndAWriteLeavesTheCountApart_X6T() {
        val events = listOf("Rs", "Ws", "Wg", "Wa", "Rg", "Ra")
        fun perms(l: List<String>): List<List<String>> = if (l.size <= 1) listOf(l) else l.flatMap { e -> perms(l - e).map { listOf(e) + it } }
        var n = 0
        val seen = HashMap<String, Int>()
        for (o in perms(events)) {
            val at = o.withIndex().associate { it.value to it.index }
            fun before(a: String, b: String) = at.getValue(a) < at.getValue(b)
            if (!before("Ws", "Wg") || !before("Ws", "Wa") || !before("Rs", "Rg") || !before("Rg", "Ra")) continue
            if (before("Ws", "Rs") && before("Rs", "Wa")) continue          // the shell's launch rule: no reading with a write open
            n++
            val l = CacheLedger()
            assertTrue(l.answer(10, 0, 0, settled = true) is CacheLedger.Verdict.Base)
            var gen = 10L; var sendAcked = -1L; var sendAtlas = -1L; var settled = false; var answered = -1L
            var verdict: CacheLedger.Verdict? = null
            for ((i, e) in o.withIndex()) {
                val now = 100_000L + i * 10L                                  // every step 10 ms apart: inside one settle window
                when (e) {
                    "Rs" -> { assertEquals(0, l.writesOpen, "$o: a reading is sent only with no write open"); sendAcked = l.acked; sendAtlas = l.atlasAcked; settled = l.settled(now); l.readingSent() }
                    "Ws" -> l.writeSent(7, atlas = false)
                    "Wg" -> gen++
                    "Wa" -> assertTrue(l.writeDone(7, ok = true, nowMs = now))
                    "Rg" -> answered = gen
                    "Ra" -> verdict = l.answer(answered, sendAcked, sendAtlas, settled)
                }
            }
            val v = verdict!!
            val want = when {
                before("Rs", "Ws") && before("Ws", "Ra") -> "Void"
                before("Ra", "Ws") -> "Proven"                                 // the reading ended before the write was sent
                before("Wg", "Rg") -> "Proven"                                 // acked before the send and applied before the answer
                else -> "Pending"                                              // acked, not yet applied: inside the window its ack restarted
            }
            assertEquals(want, v::class.simpleName, "$o")
            seen.merge(want, 1, Int::plus)
            // and afterwards the count and the generation agree: a reading sent now proves the count at 11
            val v2 = l.answer(gen, l.acked, l.atlasAcked, settled = l.settled(200_000L))
            assertTrue(v2 is CacheLedger.Verdict.Proven && l.baseGen == 11L && l.unjudged == 0L, "$o: then $v2 at base ${l.baseGen}")
        }
        assertEquals(25, n, "the orderings the launch rule allows")
        assertEquals(mapOf("Pending" to 2, "Proven" to 5, "Void" to 18), seen.toSortedMap().toMap(), "the orderings' verdicts")
        // a voided answer moves nothing: no base, no short read counted
        val l = CacheLedger()
        l.answer(10, 0, 0, settled = true)
        l.writeSent(1, atlas = true); assertTrue(l.writeDone(1, ok = true, nowMs = 0L)); l.answer(11, 1, 1, settled = true)
        l.readingSent(); l.writeSent(2, atlas = false)
        assertTrue(l.answer(99, 1, 1, settled = true) is CacheLedger.Verdict.Void)
        assertEquals(11L, l.baseGen); assertEquals(0, l.shortReads)
        // a write that failed is no longer open and makes the books unsure; a flush that was no write is none of the count's
        assertTrue(l.writeDone(2, ok = false, nowMs = 0L)); assertEquals(0, l.writesOpen); assertTrue(l.unsure)
        assertTrue(!l.writeDone(3, ok = true, nowMs = 0L))
        // every ack restarts the settle window, whoever wrote
        l.writeSent(4, atlas = false); l.writeDone(4, ok = true, nowMs = 50_000L)
        assertTrue(!l.settled(50_008L) && l.settled(50_000L + CacheLedger.SETTLE_MS))
        // a dropped reading leaves nothing to void
        l.readingSent(); l.readingDropped(); l.writeSent(5, atlas = false); l.writeDone(5, ok = true, nowMs = 60_000L)
        assertTrue(l.answer(13, l.acked, l.atlasAcked, settled = true) !is CacheLedger.Verdict.Void)
    }

    @Test
    fun aRecordKeyIsTheLayoutObjectAndItsLines() {
        val a = Any(); val b = Any()
        assertEquals(StageKey(a, 10, 3, 24, 596), StageKey(a, 10, 3, 24, 596))
        assertTrue(StageKey(a, 10, 3, 24, 596) != StageKey(b, 10, 3, 24, 596))
        assertTrue(StageKey(a, 10, 3, 24, 596) != StageKey(a, 13, 3, 24, 596))
        assertTrue(StageKey(a, 10, 3, 24, 596) != StageKey(a, 10, 3, 30, 596))
        val r = rec(10, 8)
        assertTrue(r.covers(10) && r.covers(12) && !r.covers(13) && !r.covers(9))
        assertNotNull(r.key)
    }
}
