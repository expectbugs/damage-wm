package wm.damage.core

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import wm.damage.core.bastion.AckResult
import wm.damage.core.bastion.AlertAckDoor
import wm.damage.core.bastion.AlertDelivery
import wm.damage.core.bastion.AlertRecord
import wm.damage.core.bastion.AlertState
import wm.damage.core.bastion.Severity
import wm.damage.core.comp.CachedText
import wm.damage.core.comp.CanvasShift
import wm.damage.core.comp.Compositor
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.gfx.Level
import wm.damage.core.shell.Block
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.DeckSpec
import wm.damage.core.shell.DocModel
import wm.damage.core.shell.KeyboardSurface
import wm.damage.core.shell.ListModel
import wm.damage.core.shell.MenuSurface
import wm.damage.core.shell.Notifications
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellServices
import wm.damage.core.shell.Slide
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.transport.CfwTransportBase
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.LinkState
import wm.damage.core.transport.Transport
import wm.damage.core.transport.TransportEvent
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.EvenHubMsg

/**
 * APK 0.64, P1 part b — a shell painter that clears a region of the composed surface and paints
 * it again drops what the frame recorded under that region first (`Shell.retire`, `HANDOFF.md`
 * §75.3 cause B).
 *
 * On 0.63 the context menu's box went out as pixels on every open (52 of 52 first paints at
 * ~2.6 KB on glass): a tap runs the window's handler, which opens and paints the menu, and then
 * the shell repaints the content and the menu again in the same frame, so the content's records
 * lay under the box and the box's own records were there twice. A record that no longer
 * describes the surface makes the compositor's proof refuse the rect (pixels), and one that is
 * there twice ships twice. The same shape was read in the keyboard, the notice box, the wheel,
 * a window opened from Main, the optimistic lens repaint, exclusive mode's entry, a canvas's
 * split fill, and every restore from an under-snapshot.
 *
 * What a pin reads: a GROUP is one delta and the cached draws that follow it up to the next op
 * that is not a draw — what one cached rect ships. "Once" is asserted per group: two planned
 * rects that are each only partly settled may still grow over one string (`planOps`' order is
 * not changed by this build), so a flush-wide "once" is not what `retire` guarantees. A failed
 * proof reads `proof` or `two-planes` (`Compositor.proofMiss`); a stale record that straddles two
 * planes is the second word, so a pin that watches a retire reads the group, or refuses both.
 *
 * Main's lens (the last test) is the same exit read from the other side: a band that could not
 * ship as draws because of what was painted over its text, cured in the painter.
 *
 * Decided by frames, never by a link's timing: where two paints must share a frame the glasses'
 * answers are held ([HeldTransport]), so the flushes in flight fill the window and the pump
 * assembles nothing until the test lets the answers through. Every pin ends with belief equal
 * to glass on both lenses. Each was watched to fail with the one `retire` its comment names
 * removed (`research/mutations-75-p1.json`, the `P1b-` entries).
 */
class OverlayCachedPaintTest {

    /** The CFW choreography over the firmware model, with no link timing; what the glasses answer
     *  can be held back, so the flushes sent meanwhile stay in flight. */
    private class HeldTransport(private val glass: GlassFirmwareSim, scope: CoroutineScope, private val clock: () -> Long) :
        CfwTransportBase(scope, "held", mirrorSim = glass) {
        override val instant: Boolean get() = true
        override fun nowMs(): Long = clock()
        /** True while the glasses' answers are kept back. Read and written under [held]'s lock only. */
        private var holding = false
        private val held = ArrayList<Pair<Arm, ByteArray>>()

        init {
            glass.attachListener(object : GlassFirmwareSim.SimDiag {
                override fun event(kind: String, detail: String) {
                    // SimTransport's seven kinds (P5 item 18, OS-7's sibling in this rig: `image` was left out here too)
                    if (kind in setOf("decode", "fid", "session", "msgid", "compressmode", "abort", "image")) emitFault(kind, detail)
                }
                override fun notify(arm: Arm, packet: ByteArray) {
                    // decided and queued in ONE step: an answer that read "held" a moment before a
                    // release must not join the list after the release has emptied it
                    synchronized(held) { if (holding) { held.add(arm to packet); return } }
                    onNotifyPacket(arm, packet)
                }
                override fun panelChanged(arm: Arm) {}
            })
        }

        /** From here on what the glasses answer is kept back, until [release]. */
        fun hold() { synchronized(held) { holding = true } }

        /**
         * Everything the glasses said while held, in the order they said it — and nothing they say
         * meanwhile AHEAD of it: answers stay held until the last kept one has been handed over, so
         * the ack of a flush the shell sends on the first completion queues behind the acks still
         * waiting here.
         *
         * Until the P1 verify pass (2026-11-11) the hold was dropped first and the list delivered
         * after. The shell answers the first completion with a new flush, the model acks it at
         * once, and that ack overtook the two still in the list: the transport read the earlier
         * ack as lost — which is what it is for — failed that flush, re-sent it and raised its
         * notice, and the frame under read held a notice box and the rects beside it. Measured:
         * `notchesInOneFrameLeaveOneLens` repeated in one warm JVM missed 33 runs of 150 (in the 30
         * where the transport's lost-ack line was counted it stood in exactly the 5 runs that
         * missed); the class from a cold JVM missed 2 runs of 20. Delivered in order: 0 of 170
         * warm, 20 class runs of 20.
         */
        fun release() {
            while (true) {
                val next = synchronized(held) { if (held.isEmpty()) { holding = false; null } else held.removeAt(0) } ?: return
                onNotifyPacket(next.first, next.second)
            }
        }

        override suspend fun connectLink() {}
        override suspend fun disconnectLink() { glass.linkReset() }
        override suspend fun writeArm(arm: Arm, packet: ByteArray) { glass.write(arm, packet, nowMs()) }
        override suspend fun onImageDelivered() {
            val l = glass.flags(Arm.LEFT); val r = glass.flags(Arm.RIGHT)
            emitFlags((l.keys + r.keys).associateWith { (l[it] ?: false) || (r[it] ?: false) })
        }
        override fun onMaintenanceTick() {
            glass.tick(nowMs())
            val ok = glass.leaseHeld(Arm.LEFT, nowMs()) && glass.leaseHeld(Arm.RIGHT, nowMs())
            if (!ok && state.value.started) setLease(false, "lease LOST — stock repaints (fail-open)")
            else if (ok) setLease(true, "lease held")
        }
    }

    /**
     * Sees every flush and whether a cache read-back is on its way — and shows the shell a count
     * of flushes in flight that is exact at every pump. The transport takes a slot for a flush on
     * its own coroutine, a moment after `submit` returns; a pump that follows within that moment
     * reads a window with room that is in fact full, which is harmless on a link and makes "these
     * paints share a frame" a matter of thread timing in a test. Here the count rises inside
     * `submit` and falls as the completion passes to the shell.
     *
     * What the shell is shown has three writers on three threads — the link's state as it
     * changes, a completion, a submit — and each one reads the count and the link's state and
     * writes the result INSIDE one lock ([refresh]). As two unguarded steps (until the P1 verify
     * pass, 2026-11-11) a writer that read before another's change and wrote after it could leave
     * the shell a count that was no longer true, with nothing behind it to put it right. Measured
     * with the gap between one writer's read and its write widened by a 30 ms sleep: a fourth
     * flush left while the answers were held in 4 runs of 60, and in 0 of 60 with the same sleep
     * inside the lock. Inferred from one instance as built (1 run of 83, not reproduced): a run
     * that stopped with damage pending, nothing in flight and no pump coming ("did not settle —
     * pending"), which a count left too high explains.
     */
    @OptIn(kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi::class)
    private class Spy(private val inner: Transport, scope: CoroutineScope) : Transport by inner {
        private val flushes = ArrayList<FlushRequest>()
        private val pending = AtomicInteger(0)
        private val shown = MutableStateFlow(inner.state.value)
        private val showing = Any()
        private fun refresh() = synchronized(showing) { shown.value = inner.state.value.copy(inFlight = pending.get()) }
        init { scope.launch { inner.state.collect { refresh() } } }
        /** FLK2B: `.value` reads through: the transport's state and this spy's count at the moment of the read, as
         *  `StartRig.SteadyLink` does; [shown], which [refresh] writes, serves collectors only (FLK2: the same copy put a glyph
         *  rig's shell to sleep at its read after `start()`). */
        override val state: StateFlow<LinkState> = object : StateFlow<LinkState> {
            override val value get() = inner.state.value.copy(inFlight = pending.get())
            override val replayCache get() = listOf(value)
            override suspend fun collect(collector: kotlinx.coroutines.flow.FlowCollector<LinkState>): Nothing = shown.collect(collector)
        }
        override val events: Flow<TransportEvent> = inner.events.onEach { ev ->
            if (ev is TransportEvent.FlushDone) { pending.decrementAndGet(); refresh() }
        }
        val checksAsked = AtomicInteger(0)
        val checksAnswered = AtomicInteger(0)
        /** Readings of the cache count (op 1, `Shell.launchLedgerRead`) asked for and answered. P2 gave
         *  the shell this second read; it holds both cache-write lanes as a read-back does, and until
         *  0.64 R1 this rig did not see it (review 1a, RD-N1). */
        val countsAsked = AtomicInteger(0)
        val countsAnswered = AtomicInteger(0)
        /** While set and not complete, a count reading waits before it is even asked (a pin's knob). */
        @Volatile var holdCounts: CompletableDeferred<Unit>? = null
        /** While set and not complete, a read-back the transport HAS answered (and this spy has
         *  counted as answered) waits before the shell's coroutine gets it: the stall between the
         *  transport's return and the run that applies the answer, held open by a pin (RB-7). */
        @Volatile var stallChecks: CompletableDeferred<Unit>? = null
        override suspend fun submit(flush: FlushRequest): Long {
            synchronized(flushes) { flushes.add(flush) }
            val id = inner.submit(flush)
            pending.incrementAndGet()
            refresh()
            return id
        }
        override suspend fun cacheCheck(): DamageMsg.Telemetry? {
            checksAsked.incrementAndGet()
            val t = try { inner.cacheCheck() } finally { checksAnswered.incrementAndGet() }
            stallChecks?.await()
            return t
        }
        override suspend fun telemetry(label: String): DamageMsg.Telemetry? {
            countsAsked.incrementAndGet()
            try { holdCounts?.await(); return inner.telemetry(label) } finally { countsAnswered.incrementAndGet() }
        }
        fun all() = synchronized(flushes) { flushes.toList() }
    }

    /** A list window. [wide] rows pass under a centred overlay; [tag]ged rows also carry a short
     *  string at the left edge that reaches under none. What a tap does is the test's. */
    private class Rows(private val tx: TextRasterizer, private val wide: Boolean, id: String = "rows",
        private val tag: String? = null) : DamageWindow(id, id.replaceFirstChar { it.uppercase() }, IconKind.FILES) {
        private val model = ListModel()
        private val f = FontSpec(Face.SYSTEM, 18)
        private val fB = FontSpec(Face.SYSTEM, 18, bold = true)
        var services: ShellServices? = null
            private set
        var onTap: (ShellServices) -> Unit = {}
        /** What each wide row says (a pin's knob: the content changed under a box). */
        var words = "To open the door, use the key"
        /** Its own height row (a pin's knob), null: the Global one. */
        var height: Int? = null
        override val preferredHeight: Int? get() = height
        override fun onRegistered(ctx: ShellServices) { services = ctx }
        override fun view(): WindowView = WindowView.ListView(model, { 30 },
            paintRow = { g, i, r, _ ->
                if (tag != null) tx.draw(g, r.x + 4, r.y + 5, "$tag$i", f, Level.BODY)
                if (wide) tx.draw(g, r.x + 40, r.y + 5, "Row $i: $words", f, Level.BODY)
                else if (tag == null) tx.draw(g, r.x + 4, r.y + 5, "R$i", f, Level.BODY)
            },
            paintLens = { g, r, i ->
                if (wide) {
                    tx.draw(g, r.x + 44, r.y + 8, "Row $i", fB, Level.HEAD)
                    tx.draw(g, r.x + 44, r.y + 34, "the detail line of row $i", f, Level.BODY)
                } else tx.draw(g, r.x + 4, r.y + 8, "R$i", fB, Level.HEAD)
            },
            onCommit = { services?.let(onTap) })
        override fun summary() = Summary("30 rows")
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
    }

    /** A document of lines. */
    private class Doc(private val tx: TextRasterizer) : DamageWindow("doc", "Doc", IconKind.FILES) {
        private val model = DocModel()
        private val f = FontSpec(Face.SYSTEM, 18)
        override fun view(): WindowView = WindowView.DocView(model, { 200 }, 24,
            paintLine = { g, i, r -> tx.draw(g, r.x + 8, r.y + 4, "Line $i of the document", f, Level.BODY) },
            onTap = {})
        override fun summary() = Summary("200 lines")
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
    }

    /** A canvas: a header that stays and names the top line, and lines under it that a notch
     *  moves by two (a translation, 48 px: its strip is past `Slide.SPLIT_FILL_PX`). */
    private class Canvas(private val tx: TextRasterizer, private val varied: Boolean = false) : DamageWindow("canvas", "Canvas", IconKind.FILES) {
        @Volatile var top = 100
        private val f = FontSpec(Face.SYSTEM, 18)
        /** [varied]: every line ends in words of its own (seven of them, so a two-line move never puts
         *  a line on one that reads the same). The plain lines differ by a digit, and with a box as tall
         *  as the wheel's panel in the previous frame "no move" then out-votes a two-line move. */
        private fun line(n: Int) = "Line $n: " + (if (varied) TAILS[n % TAILS.size] else TAILS[0])
        override fun view(): WindowView = WindowView.CanvasView(
            paint = { g, r ->
                g.fillRect(r, Level.BG)
                tx.draw(g, r.x + 8, r.y + 4, "top $top", f, Level.HEAD)
                for (i in 0 until (r.h - 32) / 24) tx.draw(g, r.x + 8, r.y + 32 + i * 24, line(top + i), f, Level.BODY)
            },
            onScroll = { d -> top += 2 * d })
        override fun summary() = Summary("a canvas")
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
        companion object {
            val TAILS = listOf("a row of the canvas", "by the old quay", "cut from fig wood", "dusk on jet haze",
                "elm and vex mop", "far zinc glow", "gypsum which knob")
        }
    }

    /** A window with a whole-panel mode of three strings, entered from its menu (Music Mode's shape). */
    private class Stage(private val tx: TextRasterizer) : DamageWindow("stage", "Stage", IconKind.FILES) {
        private val model = ListModel()
        private val f = FontSpec(Face.SYSTEM, 18)
        private val fB = FontSpec(Face.SYSTEM, 18, bold = true)
        private var services: ShellServices? = null
        override fun onRegistered(ctx: ShellServices) { services = ctx }
        override fun view(): WindowView = WindowView.ListView(model, { 3 },
            paintRow = { g, i, r, _ -> tx.draw(g, r.x + 4, r.y + 5, "S$i", f, Level.BODY) },
            paintLens = { g, r, i -> tx.draw(g, r.x + 4, r.y + 8, "S$i", fB, Level.HEAD) },
            onCommit = {
                services?.openMenu(MenuSurface.Spec("", listOf(MenuSurface.Item("Whole panel"), MenuSurface.Item("Nothing")),
                    onCommit = { idx -> if (idx == 0) services?.enterExclusive(this) }), this)
            })
        override fun paintExclusive(g: Gray8, safe: Rect, full: Boolean): List<Rect> {
            if (!full) return emptyList()
            for ((i, s) in STRINGS.withIndex()) tx.draw(g, safe.x + 40, safe.y + 80 + i * 60, s, if (i == 0) fB else f, Level.HEAD)
            return listOf(safe)
        }
        override fun summary() = Summary("a stage")
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
        companion object { val STRINGS = listOf("NOW SHOWING", "Blackstar", "David Bowie") }
    }

    /** A window with a whole-panel mode whose own repaint is ONE band: a label that stays and a
     *  word that changes at every paint (Music Mode's times line, which reads the position to the
     *  second). A tap enters the mode. */
    private class Ticker(private val tx: TextRasterizer) : DamageWindow("ticker", "Ticker", IconKind.FILES) {
        private val model = ListModel()
        private val f = FontSpec(Face.SYSTEM, 18)
        private var services: ShellServices? = null
        /** Paints of the band so far, and the word the last one drew (written on the loop). */
        @Volatile var paints = 0
        @Volatile var word = ""
        override fun onRegistered(ctx: ShellServices) { services = ctx }
        override fun view(): WindowView = WindowView.ListView(model, { 3 },
            paintRow = { g, i, r, _ -> tx.draw(g, r.x + 4, r.y + 5, "K$i", f, Level.BODY) },
            paintLens = { g, r, i -> tx.draw(g, r.x + 4, r.y + 8, "K$i", f, Level.HEAD) },
            onCommit = { services?.enterExclusive(this) })
        fun band(safe: Rect) = Rect(safe.x + 40, safe.y + 120, 240, 28)
        override fun paintExclusive(g: Gray8, safe: Rect, full: Boolean): List<Rect> {
            val b = band(safe)
            if (full) tx.draw(g, safe.x + 40, safe.y + 60, "THE BAND BELOW", f, Level.HEAD) else g.fillRect(b, Level.BG)
            word = WORDS[paints++ % WORDS.size]
            tx.draw(g, b.x, b.y + 2, LABEL, f, Level.BODY)
            tx.draw(g, b.x + 80, b.y + 2, word, f, Level.HEAD)
            return listOf(if (full) safe else b)
        }
        override fun summary() = Summary("a ticker")
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
        companion object {
            const val LABEL = "now at"
            val WORDS = listOf("alpha", "bravo", "charlie", "delta", "echo")
        }
    }

    /** A list window in a face of its own under the title `Rows`: opened from the `rows` window it
     *  draws a face the atlas does not hold yet and NO character new to a face it does hold — a
     *  glyph gained by a live face is a queued extension, which the rig's rest has always seen. */
    private class Odd(private val tx: TextRasterizer, id: String, val font: FontSpec) : DamageWindow(id, "Rows", IconKind.FILES) {
        private val model = ListModel()
        override fun view(): WindowView = WindowView.ListView(model, { 3 },
            paintRow = { g, i, r, _ -> tx.draw(g, r.x + 4, r.y + 5, "odd $i", font, Level.BODY) },
            paintLens = { g, r, i -> tx.draw(g, r.x + 4, r.y + 8, "odd $i", font, Level.HEAD) },
            onCommit = {})
        override fun summary() = Summary("three rows")
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
    }

    /** A window that is only its line on Main. */
    private class Card(id: String, private val s: Summary) : DamageWindow(id, id.replaceFirstChar { it.uppercase() }, IconKind.FILES) {
        private val model = ListModel()
        override fun view(): WindowView = WindowView.ListView(model, { 1 }, { _, _, _, _ -> }, { _, _, _ -> }, {})
        override fun summary() = s
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
    }

    /** One delta and the cached draws that follow it: what one cached rect ships. */
    private class Group(val delta: DisplayOp.Delta, val draws: List<DisplayOp>) {
        val texts: List<String> get() = draws.mapNotNull(::textOf)
        /** The draws that occur more than once in this group, as text. */
        fun repeats(): List<String> = draws.groupBy { key(it) }.filter { it.value.size > 1 }.keys.toList()
    }

    /** Both lenses as the shell believes them and as the model's panels hold them: copies, taken together. */
    private class Lenses(val beliefL: Gray8, val beliefR: Gray8, val glassL: Gray8, val glassR: Gray8)

    /** What the flush of one step shipped, with its journal lines. */
    private class Read(val flushes: List<FlushRequest>, val journal: List<String>) {
        val groups: List<Group> get() = flushes.flatMap(::groupsOf)
        val misses: List<String> get() = journal.mapNotNull { Regex("\"cacheMiss\":\"([^\"]*)\"").find(it)?.groupValues?.get(1) }
        fun shapes() = flushes.map(::shape)
        /** No failed proof of either word (`Compositor.proofMiss`). */
        fun noFailedProof() = misses.none { Regex("(proof|two-planes)=[1-9]").containsMatchIn(it) }
        /** What shipped, in one line of the test's output: the numbers the build's record quotes. */
        fun say(what: String) = println("OverlayCachedPaintTest: $what: ${shapes()} misses $misses")
    }

    private class Rig(contract: Int, base: TextRasterizer,
                      /** The rig's one clock: the test's scheduler inside [virtualTest], else the system's. */
                      val vt: RigTime = RigTime.current()) {
        val scope = vt.newScope()
        val tmp = Files.createTempDirectory("damage-overlay")
        val sim = GlassFirmwareSim().also { if (contract > 0) it.damageContract = contract }
        val link = HeldTransport(sim, scope, vt::millis).also { it.eventClock = vt::millis }
        val spy = Spy(link, scope)
        val text = CachedText(base)
        val journalPath = tmp.resolve("journal.jsonl")
        val shell = Shell(text, spy, vt.persistence(tmp.resolve("state.json")), journalPath, scope, vt, wallClock = HELD_CLOCK)

        /** [cond] until it holds, on the rig's clock, deciding on the evaluation that ended the wait. */
        suspend fun until(maxMs: Long, message: () -> String, cond: () -> Boolean) = vt.until(maxMs, message, cond)

        /** [block] evaluated once on the shell's loop (`OnLoop.kt`), on the rig's clock. */
        fun <T> onLoop(block: () -> T): T = vt.onLoop(shell, { shell.quiescenceReport() }, block)

        /** The notices the shell holds — the shown box first, then the queue — read in one turn of its loop. */
        fun noticesNow(): List<Notifications.Notice> = onLoop { listOfNotNull(shell.notifications.current) + shell.notifications.queued() }

        /** A bus alert's delivery to this shell, as `AlertDelivery(shell, null) { false }` builds it, its quiet hours read on
         *  the rig's clock. */
        fun delivery() = AlertDelivery({ s, b, t, g, a -> shell.notifyFromHost(s, b, t, g, a) }, { shell.settings }, null, { false }, clock = vt::millis)

        /** A card fetch over [describe] (`DeckFetch.local`): on the stepped clock its lane's calls run in the step that hands
         *  them in, as the rig's store and record do (`VirtualTime`); on real time on the fetch's own thread. */
        fun deckFetch(describe: (String) -> JsonObject?): wm.damage.core.app.DeckFetch =
            if (vt is VirtualTime) wm.damage.core.app.DeckFetch.local(java.util.concurrent.Executor { it.run() }, describe)
            else wm.damage.core.app.DeckFetch.local(describe)

        fun all() = spy.all()
        fun submits(): List<String> = if (!Files.exists(journalPath)) emptyList()
            else Files.readAllLines(journalPath).filter { "\"ev\":\"submit\"" in it }

        suspend fun settle(what: String) = until(15_000, { "$what: did not settle — ${shell.quiescenceReport()}" }) { shell.isQuiescent() }

        /** A value read ON the loop with nothing queued behind it. */
        suspend fun <T : Any> sample(what: String, block: () -> T): T {
            repeat(2_000) {
                settle(what)
                shell.sampleIdle(block)?.let { return it }
            }
            throw AssertionError("$what: the shell never sat idle for a sample — ${shell.quiescenceReport()}")
        }

        /** What the atlas has done so far: its writes, the faces live, the glyphs gained. */
        private fun atlasMark() = listOf(all().count { it.label == "ATLAS" }, shell.cachedFontsLive.size, shell.atlasExtensionsLive, shell.atlasExtensionsQueued)

        /**
         * Settled, with no cache work on its way and nothing the atlas still owes: two idle samples
         * a moment apart that agree, and between them nothing asked of the glasses' cache.
         *
         * What "on its way" covers (0.64 R1; review 1a, RD-N1 and RB-7), none of it part of the
         * shell's quiescence:
         *  - a read-back (op 4) and a reading of the cache count (op 1) inside the transport — the
         *    spy's asked / answered counts. P2 added the count's reading, which holds both
         *    cache-write lanes as a read-back does; without its counts this returned with a cache
         *    write queued behind one (a face new to the atlas moves no mark here);
         *  - the same two between the transport's return and the run that applies the answer, and a
         *    cache write between its submit and its ack — `Shell.cacheWorkInFlight`, read ON the
         *    loop in the second sample: a count kept in the spy sits on the wrong side of that call;
         *  - a reading the shell will still ask for at the end of a pace (`cacheCountUnjudged`).
         */
        suspend fun calm(what: String) {
            var last = ""
            repeat(1_000) {
                settle(what)
                val a = sample(what) { atlasMark() + all().size }
                delay(15)
                settle(what)
                val asked = spy.checksAsked.get(); val counts = spy.countsAsked.get()
                val (b, working) = sample(what) { (atlasMark() + all().size) to shell.cacheWorkInFlight }
                val answered = spy.checksAnswered.get(); val counted = spy.countsAnswered.get()
                val unjudged = shell.cacheCountUnjudged
                if (a == b && !working &&
                    asked == answered && asked == spy.checksAsked.get() &&
                    counts == counted && counts == spy.countsAsked.get() && unjudged == 0L &&
                    shell.atlasExtensionsLive == shell.atlasExtensionsQueued) return
                last = "marks $a then $b, cache work in flight $working, read-backs $asked asked $answered answered, " +
                    "count readings $counts asked $counted answered, $unjudged unjudged"
            }
            throw AssertionError("$what: the atlas never came to rest — $last — ${shell.quiescenceReport()}")
        }

        suspend fun up(open: String? = "rows") {
            shell.start(); settle("start")
            if (open != null) { shell.services.runOnShell { shell.services.openWindow(open, null) }; settle("open $open") }
            shell.updateSettings { it.copy(cachedText = "on") }
            // decided on the evaluation that ended the wait, as every wait below
            until(15_000, { "the atlas uploads and the fonts go live" }) { shell.cachedTextActive && shell.cachedFontsLive.isNotEmpty() }
            calm("atlas up")
        }

        suspend fun gesture(type: Int, what: String) { shell.postGesture(type); calm(what) }

        /** [act], settled, as the flushes and journal lines it added. */
        suspend fun step(what: String, act: suspend () -> Unit): Read {
            val n0 = all().size; val j0 = submits().size
            act(); calm(what)
            return Read(all().drop(n0), submits().drop(j0))
        }

        /**
         * The read of [open]: [open] then [close], over and over, until one whole pass ships no
         * cache write and leaves the faces as they were (a face gains the characters it draws
         * through small cache writes, and until then they are the host's pixels); the NEXT
         * [open] is the read. At most [limit] passes.
         */
        suspend fun read(what: String, limit: Int = 6, close: suspend () -> Unit, open: suspend () -> Unit): Read {
            repeat(limit) {
                val before = sample(what) { atlasMark() }
                open(); calm("$what: packing"); close(); calm("$what: packing, closed")
                if (sample(what) { atlasMark() } == before) return step(what, open)
            }
            fail("$what: the faces were still gaining glyphs after $limit passes")
        }

        /**
         * The paints of several messages in ONE frame, decided by the test: the glasses' answers
         * are held, so the first [inFlight] flushes fill the window and everything handled after
         * them is assembled together by the first slot that comes free. Each of [steps] runs on
         * the loop (it posts gestures, a repaint); the loop is drained after each one, so the runs
         * a handler posts behind itself (a lens repaint, a canvas's owed fill) are handled before
         * the next step. Returns what shipped after the [inFlight] flushes that filled the window.
         */
        suspend fun inOneFrame(what: String, inFlight: Int, vararg steps: () -> Unit): Read {
            // The two marks and the hold are taken in ONE turn of the loop, with nothing queued and no
            // cache work on its way (0.64 R1; review 1a, RB-7): read one after the other from the test
            // thread, an idle tick's chrome flush that fell between the first mark and the hold was
            // sent and acked, and the window then held one flush more than the pin's.
            var at: Pair<Int, Int>? = null
            var tries = 0
            while (at == null && tries++ < 1_000) {
                calm("$what: before")
                at = sample("$what: the hold") {
                    if (shell.cacheWorkInFlight) NOT_HELD else { link.hold(); all().size to submits().size }
                }.takeIf { it !== NOT_HELD }
            }
            val (n0, j0) = at ?: throw AssertionError("$what: cache work was on its way at every try to take the hold — ${shell.quiescenceReport()}")
            for (step in steps) {
                shell.services.runOnShell(step)
                repeat(4) {                                   // a handler's run, the run that run posts, ...
                    val handled = CompletableDeferred<Unit>()
                    shell.services.runOnShell { handled.complete(Unit) }
                    handled.await()
                }
            }
            val sent = all().drop(n0)
            link.release()
            assertEquals(inFlight, sent.size, "$what: $inFlight flushes filled the window and nothing else was sent while the answers were held: ${sent.map(::shape)}")
            calm("$what: released")
            return Read(all().drop(n0 + inFlight), submits().drop(j0 + inFlight))
        }

        fun lens(left: Boolean): Gray8 {
            val ctx = if (left) sim.left else sim.right
            val g = Gray8(640, 480)
            for (y in 0 until 480) for (x in 0 until 640) {
                val b = ctx.panel[y * ctx.stride + (x shr 1)].toInt() and 0xFF
                g[x, y] = (if (x and 1 == 0) b shr 4 else b and 0x0F) * 17
            }
            return g
        }

        /**
         * Belief against glass, both lenses, from ONE turn of the loop (0.64 R1; review 1a, RD-5).
         * `Compositor.expectedLens` hands out the live shadow, not a copy; walked from the test
         * thread against a panel copied a moment earlier, a flush assembled meanwhile (an idle
         * tick's readout, a notice taking focus after its grace) moved the shadow under the walk,
         * and the difference found was not on the glass. Both shadows and both panels are copied
         * inside one idle sample and compared out here (`OracleWalkTest.assertOracle`'s way).
         */
        suspend fun assertGlassMatchesBelief(what: String) {
            calm(what)
            val s = sample(what) { Lenses(copyOf(shell.comp.expectedLens(true)), copyOf(shell.comp.expectedLens(false)), lens(true), lens(false)) }
            for (left in booleanArrayOf(true, false)) {
                val e = if (left) s.beliefL else s.beliefR; val g = if (left) s.glassL else s.glassR
                var diffs = 0; var first: String? = null
                for (y in 0 until 480) for (x in 0 until 640) {
                    val q = minOf(15, (e[x, y] + 8) / 17) * 17
                    if (q != g[x, y]) { diffs++; if (first == null) first = "($x,$y) belief $q glass ${g[x, y]}" }
                }
                assertEquals(0, diffs, "$what: ${if (left) "L" else "R"} belief != glass ($diffs px, first $first)")
            }
        }

        /** POP P6e: belief against glass ([assertGlassMatchesBelief]), then the glass against the TRUTH on both lenses — the plane map
         *  applied to the composed frame by `OracleWalkTest.truthOf`, written without the compositor's own render — from ONE turn. */
        suspend fun assertGlassIsTruth(what: String) {
            assertGlassMatchesBelief(what)
            val (truth, glass) = sample(what) { listOf(true, false).map { OracleWalkTest.quantised(OracleWalkTest.truthOf(shell.comp.composed, shell.comp.planes, it)) } to
                listOf(lens(true), lens(false)) }
            for (k in 0..1) assertEquals(null, OracleWalkTest.firstDiff(truth[k], glass[k]), "$what: ${if (k == 0) "L" else "R"} glass != truth")
        }

        /** The box of the plane-0 overlay that is up (the menu's, the keyboard's). */
        suspend fun overlayBox(what: String): Rect =
            sample(what) { shell.comp.planes.lastOrNull { it.disparity == 0 }?.rect ?: Rect(0, 0, 0, 0) }
                .also { assertTrue(it.w > 0, "$what: an overlay is up on plane 0") }

        suspend fun close() {
            try { shell.stop() } finally { scope.cancel(); tmp.toFile().deleteRecursively() }
        }
    }

    private fun rig(contract: Int = 2, base: TextRasterizer = Contract2Test.KernText()) = Rig(contract, base)

    private fun menuSpec(title: String) = MenuSurface.Spec(title, listOf(
        MenuSurface.Item("Play now"), MenuSurface.Item("Queue next", "3 queued"), MenuSurface.Item("Add to list"),
        MenuSurface.Item("Go to album"), MenuSurface.Item("Go to artist"), MenuSurface.Item("Lyrics"),
        MenuSurface.Item("Rate"), MenuSurface.Item("Remove")), onCommit = {})

    /** The menu's own group in [r]: the one delta whose box is the menu's, with its draws. */
    private fun menuGroup(r: Read, box: Rect, what: String): Group {
        val own = r.groups.filter { it.delta.box == box }
        assertEquals(1, own.size, "$what: the menu's box $box ships as one delta: ${r.shapes()} misses ${r.misses}")
        return own.single()
    }

    // ------------------------------------------------------------------ the menu

    /**
     * The traced case (`HANDOFF.md` §75.3): a tap opens the menu over rows of text, with a title.
     * Both causes at once — the title's box holds its own rule (part a's rule), and the tap's
     * second content paint leaves the rows' records under the box (`paintMenu`'s retire).
     * 0.63 on the simulator: the box as one 301 B delta, no draw, `proof=2`.
     */
    @Test
    fun aMenuOpenedByATapShipsAsOneBaseAndItsDrawsOnce(): Unit = virtualTest { tapOpenedMenu(contract = 2) }

    @Test
    fun aMenuOpenedByATapShipsAsOneBaseAndItsDrawsOnceOnContractOne(): Unit = virtualTest { tapOpenedMenu(contract = 0) }

    private suspend fun tapOpenedMenu(contract: Int) {
        val r = rig(contract)
        try {
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(menuSpec("actions"), w) } }
            r.shell.register(rows)
            r.up()
            val open = r.read("the tap that opens the menu", close = { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel") }) { r.gesture(EvenHubMsg.EV_CLICK, "tap") }
            assertTrue(r.shell.menuIsOpen, "the menu is up")
            open.say("contract $contract, the menu opened by a tap")
            val g = menuGroup(open, r.overlayBox("the menu"), "contract $contract")
            // the title, eight labels, one detail
            assertEquals(10, g.draws.size, "contract $contract: the menu's ten strings ship as draws behind its base: ${open.shapes()} misses ${open.misses}")
            assertTrue(g.repeats().isEmpty(), "contract $contract: no draw twice in the menu's group: ${g.repeats()}")
            if (contract == 2) assertTrue(g.draws.all { it is DisplayOp.DrawText2 && it.xL == it.xR }, "the menu sits on plane 0: one x for both lenses: ${open.shapes()}")
            else assertTrue(g.draws.all { it is DisplayOp.DrawText }, "contract 1 draws flat: ${open.shapes()}")
            assertTrue(g.delta.payload.size < 150, "the base is the box less its text — under half of the 301 B the pixels were: ${g.delta.payload.size} B")
            assertTrue(open.misses.none { Regex("proof=[1-9]").containsMatchIn(it) }, "contract $contract: no proof refused: ${open.misses}")
            r.assertGlassMatchesBelief("contract $contract: the menu, opened by a tap")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel")
            r.assertGlassMatchesBelief("contract $contract: the menu, closed")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ stage P2: the dim behind the menu

    /** The brightest level of [g] inside [content] and outside [box] (content under the dim reads at most the table's top). */
    private fun brightestOutside(g: Gray8, content: Rect, box: Rect): Int {
        var m = 0
        for (y in content.y until content.bottom) for (x in content.x until content.right)
            if (!box.contains(Rect(x, y, 1, 1))) m = maxOf(m, wm.damage.core.gfx.Pack.level(g[x, y]))
        return m
    }

    /** P2F (the first review's gap 3): no content pixel outside [box] above `PopoverDim.TABLE.max()` on either lens. */
    private suspend fun assertDimmedOnTheGlass(r: Rig, content: Rect, box: Rect, what: String) {
        val top = wm.damage.core.shell.PopoverDim.TABLE.max()
        val (l, rr) = r.sample(what) { r.lens(true) to r.lens(false) }
        for ((i, g) in listOf(l, rr).withIndex()) {
            val m = brightestOutside(g, content, box)
            assertTrue(m <= top, "$what: ${if (i == 0) "L" else "R"}: the content around the box is dimmed on the glass — level $m, the table's top $top")
        }
    }

    /** [before] and [after] equal inside [content] on both lenses: every formerly dimmed pixel back. */
    private fun assertContentBack(before: Pair<Gray8, Gray8>, after: Pair<Gray8, Gray8>, content: Rect, what: String) {
        for ((i, pair) in listOf(before.first to after.first, before.second to after.second).withIndex()) {
            var diffs = 0; var first: String? = null
            for (y in content.y until content.bottom) for (x in content.x until content.right) if (pair.first[x, y] != pair.second[x, y]) { diffs++; if (first == null) first = "($x,$y) ${pair.first[x, y]} -> ${pair.second[x, y]}" }
            assertEquals(0, diffs, "$what: ${if (i == 0) "L" else "R"}: every formerly dimmed pixel back ($diffs px, first $first)")
        }
    }

    /** P2F (the first review of P2, finding 2): [step] put [box2] where [box1] was, over the dim already in force — no
     *  second table, nothing of the content outside the two boxes sent, at most 1 KB, the glass equal to belief and still
     *  dimmed around the new box. */
    private suspend fun assertOverTheSameDim(r: Rig, step: Read, box1: Rect, box2: Rect, what: String) {
        val content = r.sample("layout") { r.shell.layout.content }
        val ops = step.flushes.flatMap { it.ops }
        assertEquals(0, ops.count { it is DisplayOp.Lut }, "$what: the dim in force is not declared again (a second table halves the dimmed shadow once more and the content goes as pixels): ${step.shapes()}")
        val x0 = minOf(box1.x, box2.x); val y0 = minOf(box1.y, box2.y)
        val both = Rect(x0, y0, maxOf(box1.right, box2.right) - x0, maxOf(box1.bottom, box2.bottom) - y0)
        // the old box's area comes back as the content behind it: deltas at the content's disparity, each its own width wider
        val outside = ops.filter { it is DisplayOp.Delta && it.box.overlaps(content) &&
            !Rect(both.x - it.disparity, both.y, both.w + 2 * it.disparity, both.h).contains(it.box) }
        assertTrue(outside.isEmpty(), "$what: nothing of the content outside the boxes ($both, each delta's disparity beside them) is sent: ${step.shapes()}")
        val bytes = step.flushes.sumOf(::batchBytes)
        println("OverlayCachedPaintTest: P2F, $what: $bytes B")
        assertTrue(bytes <= 1024, "$what: the open over the dim at most 1 KB: $bytes B, ${step.shapes()}")
        r.assertGlassMatchesBelief(what)
        assertDimmedOnTheGlass(r, content, box2, what)
    }

    /**
     * P2F (finding 2): a menu row whose handler opens a confirm (Files' trash, Torrents' delete chain, Feed's "Mark all
     * read") — the confirm opens over the dim the menu laid, as the box alone; its commit, with no box after it, brings
     * the content back. Watched: the commit's close repainting the content undimmed and the confirm declaring a second
     * table (the unfixed tree: a second LUT in the confirm's first flush and the content as pixels); the dim's record kept
     * past a commit no box follows (the after-picture).
     */
    @Test
    fun aConfirmOpenedFromAMenuRowOpensOverTheSameDim(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            val confirm = MenuSurface.Spec("Delete?", listOf(MenuSurface.Item("Cancel"), MenuSurface.Item("Delete")), onCommit = {})
            rows.onTap = { s -> s.openMenu(MenuSurface.Spec("actions", listOf(MenuSurface.Item("Delete"), MenuSurface.Item("Open"),
                MenuSurface.Item("Rename"), MenuSurface.Item("Move"), MenuSurface.Item("Copy")), onCommit = { s.openMenu(confirm, rows) }), rows) }
            r.shell.register(rows)
            r.up()
            val before = r.sample("before") { r.lens(true) to r.lens(false) }
            // one pass first, so the faces hold every glyph the two boxes draw: the read is of the second
            r.gesture(EvenHubMsg.EV_CLICK, "warm: the menu"); r.gesture(EvenHubMsg.EV_CLICK, "warm: the confirm"); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "warm: cancel")
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            assertTrue(r.shell.menuIsOpen, "the menu is up")
            val box1 = r.overlayBox("the menu")
            val step = r.step("the commit that opens the confirm") { r.gesture(EvenHubMsg.EV_CLICK, "commit: the confirm") }
            assertTrue(r.shell.menuIsOpen, "the confirm is up")
            step.say("P2F, a confirm opened from a menu row")
            assertOverTheSameDim(r, step, box1, r.overlayBox("the confirm"), "the confirm opened from a menu row")
            r.gesture(EvenHubMsg.EV_CLICK, "commit the confirm")
            assertTrue(!r.shell.menuIsOpen, "the confirm closed")
            r.assertGlassMatchesBelief("the confirm committed")
            val content = r.sample("layout") { r.shell.layout.content }
            assertContentBack(before, r.sample("after") { r.lens(true) to r.lens(false) }, content, "the confirm committed")
        } finally { r.close() }
    }

    /**
     * P2F (finding 2's other door, `openMenu`'s cancel-first path): an async menu landing over an open one (Torrents'
     * Stats over its entry menu) opens over the same dim; its cancel brings the content back. Watched: the cancel-first
     * close repainting the content undimmed (the unfixed tree: a second LUT and the content as pixels).
     */
    @Test
    fun aMenuThatLandsOverAnOpenMenuOpensOverTheSameDim(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(menuSpec("actions"), w) } }
            val stats = MenuSurface.Spec("Stats", listOf(MenuSurface.Item("Ratio 1.2"), MenuSurface.Item("Seeds 14")), onCommit = {})
            r.shell.register(rows)
            r.up()
            val before = r.sample("before") { r.lens(true) to r.lens(false) }
            val land: suspend () -> Unit = { r.shell.services.runOnShell { r.shell.services.openMenu(stats, rows) }; r.calm("the Stats menu") }
            r.gesture(EvenHubMsg.EV_CLICK, "warm: the menu"); land(); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "warm: cancel")
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            assertTrue(r.shell.menuIsOpen, "the menu is up")
            val box1 = r.overlayBox("the menu")
            val step = r.step("an async menu over the open one") { land() }
            step.say("P2F, an async menu over an open one")
            assertOverTheSameDim(r, step, box1, r.overlayBox("the Stats menu"), "an async menu over an open one")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel")
            r.assertGlassMatchesBelief("the Stats menu cancelled")
            val content = r.sample("layout") { r.shell.layout.content }
            assertContentBack(before, r.sample("after") { r.lens(true) to r.lens(false) }, content, "the Stats menu cancelled")
        } finally { r.close() }
    }

    /**
     * P2F (the first review's note 4 and gap 1): a close that is not the menu's own (the whole-panel mode entered while
     * the menu is up; a height change and Silent Mode close the same way) drops the dim's record, and the content comes
     * back undimmed when the mode is left. Watched: the record kept by `MenuSurface.close` (the unfixed tree kept it
     * there, and only `dimAgain`'s `menu.open` read kept the picture undimmed).
     */
    @Test
    fun aMenuClosedByTheWholePanelModeLeavesNoDimBehind(): Unit = virtualTest {
        val r = rig()
        try {
            val stage = Stage(r.text)
            r.shell.register(stage)
            r.up("stage")
            val before = r.sample("before") { r.lens(true) to r.lens(false) }
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            assertTrue(r.shell.menuIsOpen, "the menu is up")
            assertTrue(r.sample("the dim") { r.shell.menuDimForTest() != null }, "the dim is in force under the menu")
            r.shell.services.runOnShell { r.shell.services.enterExclusive(stage) }; r.calm("the whole-panel mode")
            assertTrue(r.shell.exclusiveMode && !r.shell.menuIsOpen, "the mode is on and the menu closed")
            assertTrue(r.sample("the record") { r.shell.menuDimForTest() == null }, "the mode's close dropped the dim's record")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "leave the mode")
            assertTrue(!r.shell.exclusiveMode, "the mode is off")
            r.assertGlassMatchesBelief("the mode left")
            val content = r.sample("layout") { r.shell.layout.content }
            assertContentBack(before, r.sample("after") { r.lens(true) to r.lens(false) }, content, "the mode left")
        } finally { r.close() }
    }

    /** The bytes a flush's ops take in a batch (as `CfwModes` builds each, with its 2 B length). */
    private fun batchBytes(f: FlushRequest): Int = f.ops.sumOf { op -> 2 + when (op) {
        is DisplayOp.Delta -> (if (op.disparity == 0) 7 else 11) + op.payload.size
        is DisplayOp.StereoPair -> 11 + op.payload.size
        is DisplayOp.DrawText -> 9 + op.text.size
        is DisplayOp.DrawText2 -> (if (op.xL == op.xR) 9 else 11) + op.text.size
        is DisplayOp.DrawImage -> 8
        is DisplayOp.DrawImage2 -> if (op.xL == op.xR) 8 else 10
        is DisplayOp.Lut -> if (op.left == op.right) 17 else 25
        is DisplayOp.Fill -> if (op.left == op.right) 10 else 18
        is DisplayOp.Copy, is DisplayOp.CopyPair -> 33
        is DisplayOp.Clip -> 17
        is DisplayOp.PresentHint -> 5
        is DisplayOp.Keyframe -> op.payload.size
        is DisplayOp.CacheWrite -> op.payload.size
        is DisplayOp.CacheWrite2 -> op.payload.size
    } }

    /**
     * Stage P2, A1's two sites (pack pins 1, 3 and the LUT-before-the-box order): a menu opened by a tap dims the
     * content in its own flush — ONE mode-22 op the size of the content rect, before the box's base, the open's flushes
     * at most 1 KB — the glass agrees with the shell's belief while it is up, no content pixel outside the box on either
     * lens is above the table's top level, and a cancel brings every formerly dimmed pixel back. Watched: the LUT left
     * out of the batch (the count), site (b) removed (only the box comes back: the after-picture), a list composed again
     * under the dim not mapped (the level bound: P2F), the LUT after the box in the batch (the order: P2F). The shadows
     * not replaying the table is `PopoverDimTest`'s: on this rig's rows the diff repairs the dimmed content under 1 KB.
     */
    @Test
    fun aMenuDimsTheContentInItsOwnFlushAndTheDismissBringsItBack(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(menuSpec("actions"), w) } }
            r.shell.register(rows)
            r.up()
            val before = r.sample("before") { r.lens(true) to r.lens(false) }
            val open = r.read("the tap that opens the menu", close = { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel") }) { r.gesture(EvenHubMsg.EV_CLICK, "tap") }
            assertTrue(r.shell.menuIsOpen, "the menu is up")
            open.say("stage P2, the menu with its dim")
            val content = r.sample("layout") { r.shell.layout.content }
            val luts = open.flushes.flatMap { it.ops }.filterIsInstance<DisplayOp.Lut>()
            assertEquals(1, luts.size, "one mode-22 op in the open: ${open.shapes()}")
            assertEquals(content.w to content.h, luts[0].left.w to luts[0].left.h, "the content rect, dimmed")
            val box = r.overlayBox("the menu")
            val f = open.flushes.first { fl -> fl.ops.any { it is DisplayOp.Lut } }
            val iLut = f.ops.indexOfFirst { it is DisplayOp.Lut }
            val iBox = f.ops.indexOfFirst { it is DisplayOp.Delta && it.box == box }
            assertTrue(iBox > iLut, "the LUT before the box's base, in one batch: ${shape(f)}")
            r.assertGlassMatchesBelief("the menu open, dimmed")
            // before the byte bound (P2F, the first review's gap 3): a dim missing is named as such, whatever the content's bytes
            assertDimmedOnTheGlass(r, content, box, "the menu open")
            val bytes = open.flushes.sumOf(::batchBytes)
            println("OverlayCachedPaintTest: stage P2, the open's flushes $bytes B")
            assertTrue(bytes <= 1024, "the open with its dim at most 1 KB: $bytes B, ${open.shapes()}")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel")
            r.assertGlassMatchesBelief("the menu closed")
            assertContentBack(before, r.sample("after") { r.lens(true) to r.lens(false) }, content, "after the dismiss")
        } finally { r.close() }
    }

    /**
     * Stage P2 (pack pin 5; design §1, the session start): a menu up when the session ends closes with no restore, and the
     * next session's picture is the content undimmed. Watched: the dim's record kept across the close and applied by the
     * start's compose (the R2#19 class: a leftover crossing the gap).
     */
    @Test
    fun aSessionStartUnderAnOpenMenuComesBackUndimmed(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(menuSpec("actions"), w) } }
            r.shell.register(rows)
            r.up()
            val before = r.sample("before") { r.lens(true) }
            r.gesture(EvenHubMsg.EV_CLICK, "tap")
            assertTrue(r.shell.menuIsOpen, "the menu is up")
            r.shell.stop()
            r.shell.start()
            r.calm("the next session")
            assertTrue(!r.shell.menuIsOpen, "the leftover menu closed at the start")
            r.assertGlassMatchesBelief("the next session")
            val after = r.sample("after") { r.lens(true) }
            val content = r.sample("layout") { r.shell.layout.content }
            var diffs = 0; var first: String? = null
            for (y in content.y until content.bottom) for (x in content.x until content.right) if (before[x, y] != after[x, y]) { diffs++; if (first == null) first = "($x,$y) ${before[x, y]} -> ${after[x, y]}" }
            assertEquals(0, diffs, "the content undimmed after the start (first $first)")
        } finally { r.close() }
    }

    /** The title's rule alone (part a's rule, read at the shell): a menu opened off a gesture —
     *  one paint, no content repaint — whose title sits on its rule. 0.63: 301 B, `proof=1`. */
    @Test
    fun aMenuOpenedOffAGestureShipsAsDraws(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            val open = r.read("the menu, opened off a gesture", close = { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel") }) {
                r.shell.services.runOnShell { r.shell.services.openMenu(menuSpec("actions"), null) }; r.calm("open")
            }
            val g = menuGroup(open, r.overlayBox("the menu"), "off a gesture")
            assertEquals(10, g.draws.size, "the title on its rule, eight labels and a detail ship as draws: ${open.shapes()} misses ${open.misses}")
            assertTrue(open.noFailedProof(), "no proof refused: ${open.misses}")
            r.assertGlassMatchesBelief("the menu, opened off a gesture")
        } finally { r.close() }
    }

    /** The records under the box alone: no title (so no rule in a string's box), a tap, rows of
     *  text under the box. Holds `paintMenu`'s retire by itself. 0.63: 278 B, `proof=2`. */
    @Test
    fun aTapOpenedMenuWithNoTitleOverRowsOfTextShipsAsDraws(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(menuSpec(""), w) } }
            r.shell.register(rows)
            r.up()
            val open = r.read("the tap that opens the menu", close = { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel") }) { r.gesture(EvenHubMsg.EV_CLICK, "tap") }
            val g = menuGroup(open, r.overlayBox("the menu"), "no title")
            assertEquals(9, g.draws.size, "eight labels and a detail ship as draws: ${open.shapes()} misses ${open.misses}")
            assertTrue(g.repeats().isEmpty(), "no draw twice in the menu's group: ${g.repeats()}")
            r.assertGlassMatchesBelief("the menu with no title, opened by a tap")
        } finally { r.close() }
    }

    /** The menu painted twice with nothing under it: no title, rows that stop short of the box.
     *  0.63 shipped each of the nine strings twice. Either of two retires gives "once" here (the
     *  first paint's records lie inside the content AND inside the box), so this pin holds
     *  neither alone: `paintMenu`'s is held by the test above, `paintContentOf`'s by
     *  [aWindowOpenedFromMainDrawsEachStringOnce]. */
    @Test
    fun aTapOpenedMenuOverShortRowsDrawsEachStringOnce(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = false).also { w -> w.onTap = { it.openMenu(menuSpec(""), w) } }
            r.shell.register(rows)
            r.up()
            val open = r.read("the tap that opens the menu", close = { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel") }) { r.gesture(EvenHubMsg.EV_CLICK, "tap") }
            val g = menuGroup(open, r.overlayBox("the menu"), "short rows")
            assertEquals(9, g.draws.size, "eight labels and a detail, each once: ${open.shapes()}")
            assertTrue(g.repeats().isEmpty(), "no draw twice in the menu's group: ${g.repeats()}")
            r.assertGlassMatchesBelief("the menu over short rows")
        } finally { r.close() }
    }

    /**
     * A restore leaves the overlay's own records behind (`closeMenuSurface`'s retire): the menu
     * is scrolled and cancelled in one frame — the daily shape whenever the window is full — so
     * the frame holds the menu's strings over the content the cancel put back. With the records
     * left there the rects under them read `proof` or `two-planes` in the journal for a
     * disagreement that is not the cache's.
     */
    @Test
    fun aMenuScrolledAndCancelledInOneFrameLeavesNoFailedProof(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(menuSpec("actions"), w) } }
            r.shell.register(rows)
            r.up()
            r.read("the tap that opens the menu", close = { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel") }) { r.gesture(EvenHubMsg.EV_CLICK, "tap") }
            assertTrue(r.shell.menuIsOpen, "the menu is up")
            // three scrolls take the three slots; the fourth's paint and the cancel's restore share a frame
            val frame = r.inOneFrame("scroll and cancel", inFlight = 3, {
                repeat(4) { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
                r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            })
            assertTrue(!r.shell.menuIsOpen, "the menu is closed")
            assertTrue(frame.flushes.isNotEmpty(), "the cancel's frame shipped")
            assertTrue(frame.noFailedProof(), "nothing under the closed menu was tried against the menu's own strings: ${frame.misses} ${frame.shapes()}")
            r.assertGlassMatchesBelief("the menu, scrolled and cancelled in one frame")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ the keyboard

    private fun keyboardSpec() = KeyboardSurface.Spec("name", onCommit = {})

    /** The keyboard opened by a tap over rows of text (`paintKeyboard`'s retire): its labels ship
     *  as draws, each once in its group. On 0.63 the rows' records lay under the box. */
    @Test
    fun aKeyboardOpenedByATapShipsItsLabelsAsDrawsOnce(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openKeyboard(keyboardSpec(), w) } }
            r.shell.register(rows)
            r.up()
            val open = r.read("the tap that opens the keyboard", close = { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel") }) { r.gesture(EvenHubMsg.EV_CLICK, "tap") }
            assertTrue(r.shell.keyboardIsOpen, "the keyboard is up")
            open.say("the keyboard opened by a tap")
            val box = r.overlayBox("the keyboard")
            val own = open.groups.filter { box.contains(it.delta.box) }
            assertTrue(own.isNotEmpty(), "the keyboard's box ships: ${open.shapes()}")
            assertTrue(own.all { it.draws.isNotEmpty() }, "every rect of the keyboard ships as a base and draws: ${open.shapes()} misses ${open.misses}")
            assertTrue(own.sumOf { it.draws.size } >= 26, "the key labels ship as draws: ${own.sumOf { it.draws.size }} in ${open.shapes()}")
            assertTrue(own.all { it.repeats().isEmpty() }, "no draw twice in a group: ${own.map { it.repeats() }}")
            assertTrue(open.noFailedProof(), "no proof refused: ${open.misses}")
            r.assertGlassMatchesBelief("the keyboard, opened by a tap")
        } finally { r.close() }
    }

    /** `closeKeyboardSurface`'s retire: a row move and a cancel in one frame. */
    @Test
    fun aKeyboardMovedAndCancelledInOneFrameLeavesNoFailedProof(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openKeyboard(keyboardSpec(), w) } }
            r.shell.register(rows)
            r.up()
            r.read("the tap that opens the keyboard", close = { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel") }) { r.gesture(EvenHubMsg.EV_CLICK, "tap") }
            assertTrue(r.shell.keyboardIsOpen, "the keyboard is up")
            val frame = r.inOneFrame("move and cancel", inFlight = 3, {
                repeat(4) { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
                r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            })
            assertTrue(!r.shell.keyboardIsOpen, "the keyboard is closed")
            assertTrue(frame.flushes.isNotEmpty(), "the cancel's frame shipped")
            assertTrue(frame.noFailedProof(), "nothing under the closed keyboard was tried against its labels: ${frame.misses} ${frame.shapes()}")
            r.assertGlassMatchesBelief("the keyboard, moved and cancelled in one frame")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ the notice box

    /**
     * A notice replaced by one of its own thread (`paintNotification`'s retire): the shell
     * repaints the content and then the box in one message, so the rows' records lie under the
     * box. Rows of text DO lie under it here — without them the box proves by part a's rule alone.
     */
    @Test
    fun aReplacedNoticeRepaintsItsBoxAsDraws(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            val bodies = listOf("the first of two bodies", "another line of words")
            var k = 0
            fun notice() = Notifications.Notice("SMS · TEST", "t1", bodies[k++ % 2], "12:00")
            r.shell.postNotice(notice())
            r.until(15_000, { "the box took focus after its grace" }) { r.shell.notifications.focused }
            r.calm("the box, focused")
            val replaced = r.read("a notice of the same thread", close = {}) { r.shell.postNotice(notice()); r.calm("replaced") }
            val body = bodies[(k - 1) % 2]
            replaced.say("a replaced notice")
            val box = r.sample("the box") { r.shell.notifications.boxRect(r.shell.layout, false) ?: Rect(0, 0, 0, 0) }
            assertTrue(box.w > 0, "the box is up")
            val own = replaced.groups.filter { box.contains(it.delta.box) }
            assertTrue(own.any { body in it.texts }, "the new body ships as a draw behind a base inside the box $box: ${replaced.shapes()} misses ${replaced.misses}")
            assertTrue(replaced.noFailedProof(), "no proof refused: ${replaced.misses}")
            r.assertGlassMatchesBelief("the replaced notice")
        } finally { r.close() }
    }

    /**
     * A notice painted and then covered in one frame: the box is repainted for a new message of
     * its thread, and a menu opening in the same frame puts it beneath (P3a, D54 item 3: repainted
     * without focus, dimmed with the content, the menu over it). Before P3a the menu lifted it off
     * the surface and sent it back to the queue; without the drop at that lift the box's source
     * line stayed recorded over the content the lift put back.
     */
    @Test
    fun aNoticeRepaintedAndDisplacedByAMenuInOneFrameLeavesNoFailedProof(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.register(Rows(r.text, wide = false))
            r.up()
            val one = MenuSurface.Spec("", listOf(MenuSurface.Item("Dismiss")), onCommit = {})
            repeat(2) {                                               // the menu's face has drawn its label
                r.shell.services.runOnShell { r.shell.services.openMenu(one, null) }; r.calm("the menu, warm")
                r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel")
            }
            // nine lines of body, three in sight: a notch of the focused box moves them
            fun notice() = Notifications.Notice("SMS · TEST", "t1", (1..9).joinToString(" ") { "part $it of a long message body" }, "12:00")
            r.shell.postNotice(notice())
            r.until(15_000, { "the box took focus after its grace" }) { r.shell.notifications.focused }
            r.calm("the box, focused")
            repeat(4) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "warm") }
            r.shell.postNotice(notice()); r.calm("warm: replaced")
            val frame = r.inOneFrame("a replaced notice, then a menu", inFlight = 3,
                { repeat(3) { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) } },     // three notches of the box: the three slots
                { r.shell.postNotice(notice()) },                                       // the box, painted again for its thread
                { r.shell.services.openMenu(one, null) })                               // puts it beneath the menu
            assertTrue(r.shell.menuIsOpen && r.shell.notifications.active && !r.shell.notifications.focused, "the menu is up and the box beneath it, without focus")
            assertTrue(frame.flushes.isNotEmpty(), "the frame shipped")
            assertTrue(frame.noFailedProof(), "nothing where the box stood is tried against the box's own strings: ${frame.misses} ${frame.shapes()}")
            r.assertGlassMatchesBelief("a notice displaced by a menu in the frame that painted it")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ stage P3a: the notice in the popover family

    /** Two rows: a menu short enough that a three-line box beneath it shows above and below it. */
    // ------------------------------------------------------------------ POP P3b: the actions on the box

    /** A bus alert as the PC raised it: the id and episode its Acknowledge must carry. */
    private fun greyAlert(episode: Long = 3, text: String = "Grey tank nearly full, empty it at the next dump station", id: String = "grey_full") =
        AlertRecord(id, episode, Severity.NORMAL, 0L, AlertState.RAISED, 0L, text, "88", 0, false)

    /** An alert whose body passes the box's three lines: the walk has body stops. */
    private fun longAlert() = greyAlert(text = "Grey tank nearly full, empty it at the next dump station before anyone takes a shower or runs the washer again this evening")

    /**
     * The rig's ack: it records each `ack(id, episode)` the real [AlertAckDoor] sends and answers [answers] in turn (a
     * throw is the PC out of reach; none left: acknowledged). With [hold] each ack waits for one [release] first, so its
     * time in flight can be looked at and no later paint rescues it. No test reaches the hub, the PC's service, a phone or a device.
     */
    private class AckStub(private val hold: Boolean = false, vararg answers: () -> AckResult) {
        val calls = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Long>>()
        private val next = java.util.concurrent.ConcurrentLinkedQueue(answers.toList())
        private val gate = java.util.concurrent.Semaphore(0)
        fun release() = gate.release()
        fun ack(id: String, episode: Long): AckResult {
            calls += id to episode
            if (hold) gate.acquire()
            return (next.poll() ?: { AckResult(true, AlertState.ACKED, null) })()
        }
    }

    private suspend fun rowOf(r: Rig) = r.sample("the row") { r.shell.notifications.row }
    private suspend fun wordsOf(r: Rig) = r.sample("the row's words") { r.shell.notifications.rowWords[AlertDelivery.ACK] ?: "" }
    /** The row's words as they come, each read one turn of the loop (`OnLoop.kt`). */
    private suspend fun awaitWords(r: Rig, what: String, words: String) =
        r.until(10_000, { what }) { r.onLoop { r.shell.notifications.rowWords[AlertDelivery.ACK] == words } }
    private fun textsOf(x: Read) = x.groups.flatMap { it.texts }
    private suspend fun rowsUp(r: Rig) = r.sample("the rows") { r.shell.notifications.current?.let(r.shell.notifications::rowsOf) ?: -1 }

    /** A bus alert's box up with Dismiss and Acknowledge (said while the PC answers), through the real delivery. */
    private suspend fun alertBox(r: Rig, rec: AlertRecord = greyAlert()) {
        r.delivery().alert(rec, AlertDelivery.Kind.RAISED, offered = true)
        r.calm("the alert's box")
        assertEquals(2, rowsUp(r), "the alert's box shows Dismiss and Acknowledge")
    }

    /**
     * POP P3b (the pack's §7 pin; D54 item 2: one door): a bus alert said while the PC answers shows Dismiss and Acknowledge;
     * said from the copy alone it shows none (`CONTRACT.md` §7.4). At focus the cursor rests on Dismiss; one notch puts it on
     * Acknowledge and a tap sends exactly ONE `ack {id, episode}` through the door — the row dim, a second tap sending
     * nothing while it is in flight — then "Acknowledged", and a tap after that sends nothing either. Watched to fail with
     * the row unwired (a tap on an action row falls to today's tap). P3bF: the notch, the tap (the answer held back, so no
     * later paint rescues it) and the answer each change the content's pixels, and the answer's draws hold its word. Prints
     * the first flushes the report quotes: a notch, the tap, the answer.
     */
    @Test
    fun anAcknowledgeOnTheBoxSendsOneAckForItsAlert_P3b(): Unit = runBlocking {   // real time: the ack door sends on Dispatchers.IO, a second real thread, and the held ack blocks it
        val r = rig()
        try {
            r.shell.graceByHand = true
            val stub = AckStub(hold = true)
            r.shell.noticeActions = AlertAckDoor(stub::ack, r.scope)
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            val delivery = r.delivery()
            r.step("the alert's box, said from the copy alone") { delivery.alert(longAlert(), AlertDelivery.Kind.RAISED, offered = false) }
            assertEquals(0, rowsUp(r), "said from the copy alone: no action on the box (CONTRACT.md §7.4)")
            graceToFocus(r, "the box without rows"); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "dismiss it")
            r.step("the alert's box, said while the PC answers") { delivery.alert(longAlert(), AlertDelivery.Kind.RAISED, offered = true) }
            assertEquals(2, rowsUp(r), "Dismiss and Acknowledge on the box")
            graceToFocus(r, "the alert's box")
            assertEquals(0, rowOf(r), "at rest on Dismiss")
            // the walk (R4): up from Dismiss goes onto the body's hidden lines, its last first; down again, back on Dismiss
            val hidden = r.sample("hidden") { r.shell.notifications.current!!.let { n -> r.shell.notifications.surface.bodyLines(n, r.shell.layout).size -
                r.shell.notifications.surface.maxLinesFor(n, r.shell.layout) } }
            assertTrue(hidden > 0, "the alert's body has lines out of sight ($hidden): the walk has body stops")
            val up = r.step("a notch up") { r.shell.postGesture(EvenHubMsg.EV_SCROLL_TOP) }
            assertEquals(wm.damage.core.shell.BodyText.ON_BODY to hidden, r.sample("on the body") { r.shell.notifications.row to r.shell.notifications.scroll },
                "up from Dismiss: the cursor on the body, its last lines in sight")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a notch down, back")
            assertEquals(0, rowOf(r), "down from the body's end: Dismiss again")
            val atRest = contentCrc(r, "at rest")
            val notch = r.step("a notch") { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
            assertEquals(1, rowOf(r), "the notch puts the cursor on Acknowledge")
            r.assertGlassMatchesBelief("the cursor on Acknowledge")
            val onAck = contentCrc(r, "on Acknowledge")
            assertTrue(onAck != atRest, "the notch is seen: the cursor's mark moved on the glass")
            val tap = r.step("the tap") { r.shell.postGesture(EvenHubMsg.EV_CLICK) }
            r.until(10_000, { "the ack sent (${stub.calls})" }) { stub.calls.size == 1 }
            assertTrue(r.sample("in flight") { AlertDelivery.ACK in r.shell.notifications.rowInert }, "the row is dim while its ack is in flight")
            val inFlight = contentCrc(r, "in flight")
            assertTrue(inFlight != onAck, "the tap is seen while its answer is held back: the row's level changed on the glass")
            r.gesture(EvenHubMsg.EV_CLICK, "a second tap while in flight")
            assertEquals(1, stub.calls.size, "a tap while the ack is in flight sends nothing")
            val answer = r.step("the answer") { stub.release(); awaitWords(r, "the answer on the row", AlertDelivery.ACKED_WORDS) }
            assertTrue(contentCrc(r, "answered") != inFlight, "the answer is seen: the row's words changed on the glass")
            assertTrue(textsOf(answer).any { AlertDelivery.ACKED_WORDS in it }, "the answer's draws hold its word: ${answer.shapes()}")
            println("OverlayCachedPaintTest: P3b, a notch up onto the body ${up.flushes.map(::batchBytes)} B, a notch Dismiss → Acknowledge ${notch.flushes.map(::batchBytes)} B, the tap ${tap.flushes.map(::batchBytes)} B, the answer ${answer.flushes.map(::batchBytes)} B: ${answer.shapes()}")
            assertEquals(AlertDelivery.ACKED_WORDS, wordsOf(r))
            r.gesture(EvenHubMsg.EV_CLICK, "a tap after the answer")
            r.calm("after")
            assertEquals(listOf("grey_full" to 3L), stub.calls.toList(), "exactly one ack {id, episode} for the alert")
            assertTrue(r.sample("up") { r.shell.notifications.active }, "the box stays until he dismisses it")
            r.assertGlassMatchesBelief("the box acknowledged")
        } finally { r.close() }
    }

    /** POP P3b (D54 item 2: "the cursor rests on Open (today's tap)"; its word is Dismiss where the notice names no window,
     *  D80 item 5 — [theFirstRowSaysWhatItDoes_P3bF]): at focus a tap without a notch is today's tap — the
     *  bus alert names no window, so it dismisses the box, read — and sends nothing. Watched to fail with the cursor
     *  resting on Acknowledge. */
    @Test
    fun aBoxWithActionsRestsOnOpenAndItsTapIsTodaysTap_P3b(): Unit = runBlocking {   // real time: the ack door sends on Dispatchers.IO, a second real thread
        val r = rig()
        try {
            r.shell.graceByHand = true
            val stub = AckStub()
            r.shell.noticeActions = AlertAckDoor(stub::ack, r.scope)
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            alertBox(r)
            graceToFocus(r, "the alert's box")
            r.gesture(EvenHubMsg.EV_CLICK, "a tap at rest")
            r.calm("after the tap")
            assertTrue(!r.sample("gone") { r.shell.notifications.active }, "the tap at rest dismissed the box, as a tap does today")
            assertEquals(0, stub.calls.size, "and sent nothing")
            r.assertGlassMatchesBelief("the box dismissed")
        } finally { r.close() }
    }

    /**
     * POP P3b (the brief; D67: focus only when the grace ends): no input acts on a row during the grace or while the box is
     * beneath a menu. A notch and a tap in the grace go to the window (its row; a menu opens over the box), a notch and a
     * tap beneath the menu go to the menu, a notch and a tap in the grace after its close go to the window again — the door
     * hears nothing until the box holds focus, and then one notch and a tap send the one ack. Watched to fail with a box
     * that has rows taking gestures before its focus.
     */
    @Test
    fun aTapInTheGraceOrBeneathAMenuActsOnNoRow_P3b(): Unit = runBlocking {   // real time: the ack door sends on Dispatchers.IO, a second real thread
        val r = rig()
        try {
            r.shell.graceByHand = true
            val stub = AckStub()
            r.shell.noticeActions = AlertAckDoor(stub::ack, r.scope)
            var taps = 0
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { s -> if (taps++ == 0) s.openMenu(shortMenu(), w) } }
            r.shell.register(rows)
            r.up()
            alertBox(r)
            assertTrue(!r.sample("focus") { r.shell.notifications.focused }, "the box is in its grace")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a notch in the grace")
            r.gesture(EvenHubMsg.EV_CLICK, "a tap in the grace")
            assertEquals(1, taps, "the tap in the grace went to the window's row")
            assertTrue(r.shell.menuIsOpen, "the window's tap opened its menu over the box")
            assertTrue(r.sample("beneath") { r.shell.notifications.active && !r.shell.notifications.focused }, "the box beneath the menu")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a notch beneath the menu")
            r.gesture(EvenHubMsg.EV_CLICK, "a tap beneath the menu")
            assertTrue(!r.shell.menuIsOpen, "the tap committed the menu's row")
            assertTrue(r.sample("grace") { r.shell.notifications.active && !r.shell.notifications.focused }, "the box is up in its grace again")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a notch in the grace after the close")
            r.gesture(EvenHubMsg.EV_CLICK, "a tap in the grace after the close")
            assertEquals(2, taps, "that tap went to the window too")
            r.calm("before focus")
            assertEquals(0, stub.calls.size, "no input acted on a row before the box held focus")
            graceToFocus(r, "the alert's box")
            assertEquals(0, rowOf(r), "focus finds the cursor at rest on Dismiss")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a notch at focus")
            r.gesture(EvenHubMsg.EV_CLICK, "the tap at focus")
            r.until(10_000, { "the ack (${stub.calls})" }) { stub.calls.size == 1 }
            r.calm("answered")
            assertEquals(listOf("grey_full" to 3L), stub.calls.toList())
        } finally { r.close() }
    }

    /**
     * POP P3b (the brief: "an ack that does not go through is shown"): a refused ack (the PC's "that episode has ended")
     * and one that does not reach the PC each say so on the row in plain words, the alert stays unacknowledged, and the
     * row acts again — one ack per tap, nothing retried by itself. Watched to fail with the answer not put on the row. P3bF:
     * each answer is held back until the picture in flight is read, so the refusal and "no answer" are each seen on the
     * glass; and the second tap shows the first one's picture in flight, not the last failure's words (D80 item 4).
     */
    @Test
    fun aRefusedOrUnreachedAckIsShownOnItsRow_P3b(): Unit = runBlocking {   // real time: the ack door sends on Dispatchers.IO, a second real thread, and the held ack blocks it
        val r = rig()
        try {
            r.shell.graceByHand = true
            val stub = AckStub(true, { AckResult(false, AlertState.CLEAR, "that episode has ended") }, { throw java.io.IOException("the channel is down") })
            r.shell.noticeActions = AlertAckDoor(stub::ack, r.scope)
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            alertBox(r)
            graceToFocus(r, "the alert's box")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Acknowledge")
            r.gesture(EvenHubMsg.EV_CLICK, "Acknowledge")
            val inFlight = contentCrc(r, "the first ack in flight")
            stub.release()
            awaitWords(r, "the refusal on the row", AlertDelivery.ENDED_WORDS)
            r.calm("refused")
            val refused = contentCrc(r, "refused")
            assertTrue(refused != inFlight, "the refusal is seen on the glass")
            assertTrue(!r.sample("acts") { AlertDelivery.ACK in r.shell.notifications.rowInert }, "after a refusal the row acts again")
            r.assertGlassMatchesBelief("the refusal on the row")
            r.gesture(EvenHubMsg.EV_CLICK, "Acknowledge again")
            assertEquals("", wordsOf(r), "a second tap's row in flight does not keep the last failure's words")
            assertEquals(inFlight, contentCrc(r, "the second ack in flight"), "the second tap shows the same picture in flight as the first")
            stub.release()
            awaitWords(r, "out of reach on the row", AlertDelivery.HOME_DOWN_WORDS)
            r.calm("out of reach")
            val noAnswer = contentCrc(r, "no answer")
            assertTrue(noAnswer != inFlight && noAnswer != refused, "\"no answer\" is seen on the glass")
            assertEquals(2, stub.calls.size, "one ack per tap, nothing retried by itself")
            assertTrue(r.sample("up") { r.shell.notifications.active }, "the box stays")
            r.assertGlassMatchesBelief("out of reach on the row")
        } finally { r.close() }
    }

    /** POP P3b (R1): the box's actions are data, saved and restored with it — a session start (a wake from Silent Mode, a
     *  link's return) brings the alert's box back with Dismiss and Acknowledge, at rest. Watched to fail with the actions
     *  left out of the restore. */
    @Test
    fun aSessionStartBringsTheBoxBackWithItsActions_P3b(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            alertBox(r)
            r.shell.stop()
            r.shell.start()
            r.calm("the next session")
            assertEquals(2, rowsUp(r), "the box is back with Dismiss and Acknowledge")
            assertEquals(Notifications.HostAction(AlertDelivery.ACK, "Acknowledge", "grey_full/3"),
                r.sample("the action") { r.shell.notifications.current!!.actions.single() })
            assertEquals(0, rowOf(r), "at rest on Dismiss")
            r.assertGlassMatchesBelief("the next session")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ POP P3bF: the fix stage's pins

    /**
     * P3bF (D80 item 3; the first review's finding a 3): the body keeps its room and the rows go under it. A one-line body's
     * box with its two rows is today's three-line box (its glasses' timer: `NoticeEngineTest.…_P3bF`); a three-line body's
     * shows all three and grows by the rows, inside the content, and a tap at rest still ends it. Watched on `eb7c477b`
     * (the rows took the body's lines: one line in sight). Prints each fresh arrival's bytes, the faces warm.
     */
    @Test
    fun theBodyKeepsItsRoomAndTheRowsGoUnderIt_P3bF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            r.shell.noticeActions = Shell.NoticeActionDoor { _, _, _ -> fail("no row acts in this pin") }
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            val delivery = r.delivery()
            for ((want, text) in listOf(1 to "Grey tank full", 3 to "Grey tank nearly full, empty it at the next dump station")) {
                val rec = greyAlert(text = text)
                for (offered in listOf(false, true)) {
                    var arrival: Read? = null
                    repeat(2) { pass ->                                  // the first pass draws every glyph once; the second is the read
                        arrival = r.step("$want lines, offered $offered, pass $pass") { delivery.alert(rec, AlertDelivery.Kind.RAISED, offered = offered) }
                        if (pass == 1) {
                            val (lines, seen, box) = r.sample("the box") {
                                val n = r.shell.notifications.current!!; val s = r.shell.notifications.surface; val l = r.shell.layout
                                Triple(s.bodyLines(n, l).size, s.maxLinesFor(n, l), s.fullRect(n, l, false)) }
                            assertEquals(want, lines, "the body's lines")
                            assertTrue(seen >= want, "every line of the body in sight, rows or none ($seen of $want)")
                            val rows = if (offered) 2 else 0
                            assertEquals(r.sample("the rule") { r.shell.notifications.surface.windowBox(want + rows, r.shell.layout) }, box, "the box: the body's $want lines and $rows rows")
                            assertTrue(r.sample("content") { r.shell.layout.content }.contains(box), "the box $box inside the content")
                            r.assertGlassMatchesBelief("$want lines, offered $offered")
                        }
                        graceToFocus(r, "$want lines, offered $offered")
                        r.gesture(EvenHubMsg.EV_CLICK, "the tap at rest")
                        r.calm("gone")
                        assertTrue(!r.sample("gone") { r.shell.notifications.active }, "the tap at rest ended the box")
                    }
                    // the link's readout in the status bar rides some of these flushes (the wall clock moves it): its bytes apart
                    val c = r.sample("content") { r.shell.layout.content }
                    fun bar(f: FlushRequest) = batchBytes(f) - batchBytes(f.copy(ops = f.ops.filterNot { op ->
                        (op is DisplayOp.Delta && op.box.y >= c.bottom) || (op is DisplayOp.DrawText2 && op.y >= c.bottom) }))
                    val fs = arrival!!.flushes
                    println("OverlayCachedPaintTest: P3bF, a fresh arrival, $want line(s) of body, ${if (offered) "two rows" else "no rows"}: first flush " +
                        "${fs.firstOrNull()?.let(::batchBytes)} B, in all ${fs.sumOf(::batchBytes)} B in ${fs.size} (of them the status bar's readout ${fs.firstOrNull()?.let(::bar)} and ${fs.sumOf(::bar)} B): ${arrival!!.shapes()}")
                }
            }
        } finally { r.close() }
    }

    /**
     * P3bF (finding a 4): the cursor on Acknowledge, a double-tap to dismiss, one more tap while the box folds away — no row
     * acts. The door answers on the loop, so what it heard is decided there. Watched on `eb7c477b` (the tap sent an ack).
     */
    @Test
    fun noRowActsWhileTheBoxFurls_P3bF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val started = java.util.concurrent.CopyOnWriteArrayList<String>()
            r.shell.noticeActions = Shell.NoticeActionDoor { _, a, _ -> started += a.arg }
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            alertBox(r)
            graceToFocus(r, "the alert's box")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Acknowledge")
            assertEquals(1, rowOf(r))
            val furling = java.util.concurrent.atomic.AtomicReference<Pair<Boolean, Int>>()
            r.shell.services.runOnShell {                              // three messages one behind the other on the loop
                r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
                r.shell.services.runOnShell { furling.set(r.shell.notifications.furlingOut to r.shell.notifications.row) }
                r.shell.postGesture(EvenHubMsg.EV_CLICK)
            }
            r.calm("the box gone")
            assertEquals(true to 1, furling.get(), "the tap met the box folding away with the cursor on Acknowledge")
            assertEquals(emptyList(), started.toList(), "no row acted in the furl")
            assertTrue(!r.sample("gone") { r.shell.notifications.active }, "the box is gone")
            r.assertGlassMatchesBelief("the box gone")
        } finally { r.close() }
    }

    /**
     * P3bF (finding a 5): a new episode of the alert coalescing into the box that holds focus finds the cursor at rest on the
     * first row — the tap meant for episode 3 acknowledges nothing. The same episode said again (a repeat) leaves the
     * cursor where his finger is. Watched on `eb7c477b` (the cursor stayed on Acknowledge and the tap sent episode 4).
     */
    @Test
    fun aNewEpisodePutsTheCursorBack_P3bF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val started = java.util.concurrent.CopyOnWriteArrayList<String>()
            r.shell.noticeActions = Shell.NoticeActionDoor { _, a, _ -> started += a.arg }
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            alertBox(r)
            graceToFocus(r, "episode 3")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Acknowledge")
            alertBox(r)                                                // said again: the same episode, the same action
            assertEquals(1, rowOf(r), "a repeat of the same episode leaves the cursor on Acknowledge")
            alertBox(r, greyAlert(episode = 4))
            assertEquals(0, rowOf(r), "a new episode: the cursor at rest on the first row")
            r.assertGlassMatchesBelief("episode 4 over episode 3")
            r.gesture(EvenHubMsg.EV_CLICK, "the tap meant for episode 3")
            r.calm("after the tap")
            assertEquals(emptyList(), started.toList(), "it acknowledged nothing")
        } finally { r.close() }
    }

    /**
     * P3bF (finding b 4): nothing of one box reaches the next. Two alerts up, the first acknowledged and dismissed: the
     * second's row says Acknowledge and acts, with its own id and episode. Then a new episode coalesces over that
     * acknowledged box: its row says Acknowledge again and acts. Each alert's action id is the same `ack`, so only the
     * resets at a show and at a coalesce hold this (a row each).
     */
    @Test
    fun nothingOfOneBoxReachesTheNext_P3bF(): Unit = runBlocking {   // real time: the ack door sends on Dispatchers.IO, a second real thread
        val r = rig()
        try {
            r.shell.graceByHand = true
            val stub = AckStub()
            r.shell.noticeActions = AlertAckDoor(stub::ack, r.scope)
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            alertBox(r)
            r.delivery().alert(greyAlert(7, "Fresh tank nearly full", "fresh_full"), AlertDelivery.Kind.RAISED, offered = true)
            graceToFocus(r, "the first alert")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Acknowledge"); r.gesture(EvenHubMsg.EV_CLICK, "Acknowledge the first")
            awaitWords(r, "the first acknowledged", AlertDelivery.ACKED_WORDS); r.calm("acknowledged")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "dismiss it"); r.calm("the second up")
            assertEquals("fresh_full", r.sample("the second") { r.shell.notifications.current?.thread ?: "" })
            if (!r.sample("focus") { r.shell.notifications.focused }) graceToFocus(r, "the second alert")
            assertEquals(Triple(0, "", false), r.sample("its rows") { r.shell.notifications.let { n -> Triple(n.row, n.rowWords[AlertDelivery.ACK] ?: "", AlertDelivery.ACK in n.rowInert) } },
                "the second box: at rest, its row unanswered and able to act")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Acknowledge"); r.gesture(EvenHubMsg.EV_CLICK, "Acknowledge the second")
            r.until(10_000, { "the second ack (${stub.calls})" }) { stub.calls.size == 2 }
            awaitWords(r, "the second acknowledged", AlertDelivery.ACKED_WORDS); r.calm("acknowledged")
            assertEquals(listOf("grey_full" to 3L, "fresh_full" to 7L), stub.calls.toList(), "each alert's own id and episode")
            alertBox(r, greyAlert(8, "Fresh tank nearly full", "fresh_full"))
            assertEquals("" to false, r.sample("episode 8") { r.shell.notifications.let { n -> (n.rowWords[AlertDelivery.ACK] ?: "") to (AlertDelivery.ACK in n.rowInert) } },
                "a new episode over an acknowledged box: unanswered, able to act")
            if (rowOf(r) == 0) r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Acknowledge")
            r.gesture(EvenHubMsg.EV_CLICK, "Acknowledge episode 8")
            r.until(10_000, { "episode 8's ack (${stub.calls})" }) { stub.calls.size == 3 }
            r.calm("answered")
            assertEquals("fresh_full" to 8L, stub.calls.last())
            r.assertGlassMatchesBelief("episode 8 acknowledged")
        } finally { r.close() }
    }

    /** P3bF (finding b 5): the box dismissed while its ack is in flight, then refused: said as an answer notice, not lost. */
    @Test
    fun anAnswerForABoxNoLongerUpIsSaid_P3bF(): Unit = runBlocking {   // real time: the ack door sends on Dispatchers.IO, a second real thread, and the held ack blocks it
        val r = rig()
        try {
            r.shell.graceByHand = true
            val stub = AckStub(true, { AckResult(false, AlertState.CLEAR, "that episode has ended") })
            r.shell.noticeActions = AlertAckDoor(stub::ack, r.scope)
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            alertBox(r)
            graceToFocus(r, "the alert's box")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Acknowledge"); r.gesture(EvenHubMsg.EV_CLICK, "Acknowledge")
            r.until(10_000, { "the ack (${stub.calls})" }) { stub.calls.size == 1 }
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "dismissed while in flight"); r.calm("gone")
            assertTrue(!r.sample("gone") { r.shell.notifications.active }, "the box is gone")
            stub.release()
            r.until(10_000, { "the refusal as a notice of its own (${r.noticesNow()})" }) {
                r.noticesNow().any { it.body == "${AlertDelivery.ENDED_WORDS} · Acknowledge" && it.answer } }
            r.calm("said")
            r.assertGlassMatchesBelief("the answer notice")
        } finally { r.close() }
    }

    /**
     * P3bF (finding a 6): an ack that fails while the whole-panel mode (or Silent Mode: one `quiet`) shows the box's small
     * form, which draws no row, becomes the answer notice, as for a box no longer up. Watched on `eb7c477b` (the words went
     * to a row nobody draws).
     */
    @Test
    fun aFailedAckInTheQuietFormIsSaid_P3bF(): Unit = runBlocking {   // real time: the ack door sends on Dispatchers.IO, a second real thread, and the held ack blocks it
        val r = rig()
        try {
            r.shell.graceByHand = true
            val stub = AckStub(true, { throw java.io.IOException("the channel is down") })
            r.shell.noticeActions = AlertAckDoor(stub::ack, r.scope)
            val stage = Stage(r.text)
            r.shell.register(stage)
            r.up("stage")
            alertBox(r)
            graceToFocus(r, "the alert's box")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Acknowledge"); r.gesture(EvenHubMsg.EV_CLICK, "Acknowledge")
            r.until(10_000, { "the ack (${stub.calls})" }) { stub.calls.size == 1 }
            // entered and answered in one turn of the test: the small form is up for 5 s
            val small = java.util.concurrent.atomic.AtomicReference<Pair<Boolean, String>>()
            r.shell.services.runOnShell {
                r.shell.services.enterExclusive(stage)
                small.set(r.shell.exclusiveMode to (r.shell.notifications.current?.thread ?: ""))
                stub.release()
            }
            r.until(4_000, { "the failure as a notice of its own (${small.get()}, ${r.noticesNow()})" }) {
                r.noticesNow().any { it.body == "${AlertDelivery.HOME_DOWN_WORDS} · Acknowledge" && it.answer } }
            assertEquals(true to "grey_full", small.get(), "the alert's small form was up in the whole-panel mode")
        } finally { r.close() }
    }

    /**
     * P4a (P3b-V2 finding 2): the same episode said again with a shorter body while the cursor walks the body — the body
     * has no stop any more, so the cursor is on the first row, at rest. Watched on `d796330a` (ON_BODY with nothing
     * marked: the next notch skipped Dismiss).
     */
    @Test
    fun aShorterRepeatPutsTheCursorOnTheFirstRow_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            r.shell.noticeActions = Shell.NoticeActionDoor { _, _, _ -> fail("no row acts in this pin") }
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            alertBox(r, longAlert())
            graceToFocus(r, "the long body")
            r.gesture(EvenHubMsg.EV_SCROLL_TOP, "onto the body")
            assertEquals(wm.damage.core.shell.BodyText.ON_BODY, rowOf(r), "the cursor walks the body's hidden lines")
            alertBox(r, greyAlert(text = "Grey tank nearly full"))
            assertEquals(0 to 0, r.sample("the repeat") { r.shell.notifications.row to r.shell.notifications.scroll },
                "the same episode, a body that fits: the cursor at rest on the first row")
            r.assertGlassMatchesBelief("the shorter repeat")
        } finally { r.close() }
    }

    /**
     * P4a (D95 item 2): the focus timer of a five-line box (three lines of body, two rows) is the phone's eight steps of
     * 250 ms. Prints each step's bytes, the faces warm (the second box is the read), and holds each under `POPOVER.md`
     * §3.9's 500 B for a step inside a popover.
     */
    @Test
    fun theEightStepsOfAFiveLineBoxStayUnderANotchsLimit_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            r.shell.noticeActions = Shell.NoticeActionDoor { _, _, _ -> fail("no row acts in this pin") }
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            val rec = greyAlert(text = "Grey tank nearly full, empty it at the next dump station")
            repeat(2) { pass ->
                alertBox(r, rec)
                assertEquals(5, r.sample("the box") { r.shell.notifications.current!!.let { n -> r.shell.notifications.surface.linesFor(n, r.shell.layout) } }, "a five-line box")
                val c = r.sample("content") { r.shell.layout.content }
                val steps = (1..Notifications.GRACE_STEPS).map { k -> r.step("pass $pass, step $k") { r.shell.graceStepByHand() } }
                assertTrue(r.sample("focus") { r.shell.notifications.focused }, "focus at the eighth step")
                if (pass == 1) {
                    // the status bar's readout rides some of these flushes (the wall clock moves it): left out, as P3bF's figures
                    val bytes = steps.map { s -> s.flushes.sumOf { f -> batchBytes(f.copy(ops = f.ops.filterNot { op ->
                        (op is DisplayOp.Delta && op.box.y >= c.bottom) || (op is DisplayOp.DrawText2 && op.y >= c.bottom) })) } }
                    println("OverlayCachedPaintTest: P4a, the eight steps of a five-line box (measured, simulator): $bytes B, ${bytes.sum()} B in all; the eighth is the focus: ${steps.last().shapes()}")
                    assertTrue(steps.all { it.flushes.isNotEmpty() } && bytes.dropLast(1).all { it <= 500 }, "each step of the timer at most 500 B: $bytes")
                }
                r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "dismiss"); r.calm("gone")
            }
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ POP P4a: CONFIRM

    private val longBody = "Delete \"The Long Name\"?\n" + (1..20).joinToString("\n") { "Line ${"%02d".format(it)} of what it does" }
    private fun confirm(body: String = "It goes to the trash", double: Boolean = false) =
        wm.damage.core.app.Confirm("Delete it?", body, "Delete", double = double)
    private fun confirmLines(r: Rig): List<String> = if (!Files.exists(r.journalPath)) emptyList() else
        Files.readAllLines(r.journalPath).filter { "\"kind\":\"confirm\"" in it }.map { Regex("\"detail\":\"([^\"]*)\"").find(it)!!.groupValues[1] }

    /**
     * P4a (D96 items 1 and 10): a long body is drawn over the two rows with its case kept, and one walk reaches every line of
     * it — up from Cancel through the hidden lines, then the rows again. A tap on the body does nothing at all; Cancel is at
     * rest, the act one notch away.
     */
    @Test
    fun aConfirmsLongBodyIsReachedLineByLineAndATapOnItDoesNothing_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            var acts = 0
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openConfirm(confirm(longBody), w) { acts++ } } }
            r.shell.register(rows)
            r.up()
            r.gesture(EvenHubMsg.EV_CLICK, "ask")
            val m = r.shell.menu
            val b = r.sample("the body") { m.bodyOf(m.current()!!, r.shell.layout)!! }
            assertEquals(longBody, b.lines.joinToString("\n") { it.text }, "whole, its case kept (no line of it wraps at this width)")
            assertTrue(b.hidden > 0, "more lines than the box shows: ${b.lines.size} of ${b.visible}")
            assertEquals(Triple(0, 0, "Cancel"), r.sample("at rest") { Triple(m.cursor, m.scroll, r.shell.menuLabels[m.cursor]) })
            assertEquals(Level.HEAD to Level.DIM, r.sample("the bottom rule") { m.rect(r.shell.layout)!!.let { x -> r.shell.comp.composed[x.x, x.bottom - 1] to r.shell.comp.composed[x.right - 1, x.bottom - 1] } },
                "its bottom rule says there are more lines: lit from the left end, the rest of it at its own level")
            val seen = LinkedHashSet<Int>()
            repeat(b.hidden + 1) {
                r.gesture(EvenHubMsg.EV_SCROLL_TOP, "up the body")
                val (row, at) = r.sample("on the body") { m.cursor to m.scroll }
                assertEquals(wm.damage.core.shell.BodyText.ON_BODY, row, "notch $it up from Cancel is on the body")
                seen += at
            }
            assertEquals((b.hidden downTo 0).toList(), seen.toList(), "every position of the body, the last lines first")
            r.gesture(EvenHubMsg.EV_CLICK, "a tap on the body")
            assertEquals(true to 0, r.shell.menuIsOpen to acts, "a tap on the body: nothing")
            r.assertGlassMatchesBelief("the body's top, the box still up")
            r.gesture(EvenHubMsg.EV_SCROLL_TOP, "wrap onto the act")
            assertEquals(wm.damage.core.shell.ConfirmSpec.ACT, r.sample("the act") { m.cursor })
            r.gesture(EvenHubMsg.EV_CLICK, "the act")
            assertEquals(false to 1, r.shell.menuIsOpen to acts, "the act, once")
            r.assertGlassMatchesBelief("after the act")
            assertEquals(listOf("'Delete it?': the act tapped"), confirmLines(r))
        } finally { r.close() }
    }

    /**
     * P4a (the envelope's row "a close from outside"): every other end of a confirm runs nothing, hands the spec its close,
     * and the journal says which end it was — the cancel, the wheel, another menu, an emergency alert, another window, a
     * whole-panel mode, a new height, the glasses' sleep, a new session. The second step ends the same way, and forgets the
     * first (P4aF, b 5: walked at each). The window changed under the box and asked for its render there: at every end the
     * content is up as it is now — a repaint asked for after it sends nothing. Red on `9fba16df` at the
     * sleep alone (the box stayed up). P4bF: and a deck, which says nothing in the journal, ended the same ways and by a tap.
     */
    @Test
    fun everyOtherEndOfAConfirmRunsNothingAndTheJournalSaysWhich_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            var acts = 0
            val stage = Stage(r.text)
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows); r.shell.register(stage)
            r.up()
            suspend fun open(id: String) { r.shell.services.runOnShell { r.shell.services.openWindow(id, null) }; r.calm(id) }
            val ends = listOf<Pair<String, suspend () -> Unit>>(
                "his cancel" to { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel") },
                "the wheel" to { r.shell.postGesture(EvenHubMsg.EV_RING_LONG_PRESS); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "the wheel"); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "away") },
                "another menu opened" to { r.shell.services.runOnShell { r.shell.services.openMenu(menuSpec("actions"), rows) }; r.calm("a menu"); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "away") },
                "an emergency alert" to { r.shell.postNotice(Notifications.Notice("ALERT · TEST", "e1", "the emergency", "12:00", emergency = true)); r.calm("the emergency") },
                "a window opened" to { open("stage"); open("rows") },
                "a new height" to { r.shell.updateSettings { it.copy(heightMode = if (it.heightMode == 352) 416 else 352) }; r.calm("a height") },
                "a whole-panel mode" to { r.shell.services.runOnShell { r.shell.services.enterExclusive(stage) }; r.calm("the stage") },
                "the glasses sleep" to { r.sim.setSilent(true); r.until(10_000, { "never asleep" }) { r.shell.glassesAsleep }; r.settle("asleep") },
                "a new session" to { r.shell.stop(); r.shell.start(); r.calm("again") },
            )
            val tap = "his tap" to suspend { r.gesture(EvenHubMsg.EV_CLICK, "a tap") }
            for ((form, why, end) in ends.flatMap { (why, end) -> listOf("first", "second", "deck").map { Triple(it, why, end) } } + Triple("deck", tap.first, tap.second)) {
                val second = form == "second"; val deck = form == "deck"
                val w = if (why == "a whole-panel mode") stage else rows
                open(w.id)
                r.shell.services.runOnShell {
                    if (deck) r.shell.services.openMenu(wm.damage.core.shell.DeckSpec("Stats", figures(5)), w)
                    else r.shell.services.openConfirm(confirm(double = true), w) { acts++ }
                }
                r.calm("$why: ask")
                if (second) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "the act"); r.gesture(EvenHubMsg.EV_CLICK, "asked again") }
                assertEquals(Triple(!deck, second, deck), r.sample("up") { Triple(r.shell.menuConfirm != null, r.shell.menuConfirm?.second == true, r.shell.deckWords.isNotEmpty()) }, "$why: the $form box is up")
                val n = confirmLines(r).size
                r.shell.services.runOnShell { rows.words = "$why, the $form"; r.shell.services.requestRender(w) }
                r.calm("$why: a render asked for under the box")
                end()
                assertEquals(false, r.shell.menuIsOpen, "$why: the box is gone")
                assertEquals(if (deck) listOf() else listOf("'Delete it?'${if (second) ", second step" else ""}: closed — $why: nothing done"), confirmLines(r).drop(n), "$why: the journal's own line")
                if (why == "an emergency alert") {
                    r.until(10_000, { "the alert takes focus" }) { r.shell.notifications.focused }
                    r.gesture(EvenHubMsg.EV_CLICK, "dismissed"); r.calm("gone")
                }
                if (why == "the glasses sleep") { r.sim.setSilent(false, push = false); r.shell.stop(); r.shell.start(); r.calm("awake, a new session") }
                if (w === rows) {
                    assertEquals("rows", r.shell.currentWindowId(), "$why: the window is in front")
                    val again = r.step("$why: the same content again") { r.shell.requestRepaint() }
                    assertEquals(0, again.flushes.sumOf { it.ops.size }, "$why, the $form: the content is up as it is now: ${again.shapes()}")
                }
            }
            assertEquals(0, acts, "nothing ran")
            r.assertGlassMatchesBelief("after every end")
        } finally { r.close() }
    }

    /**
     * P4aF (D110 item 2): the glasses' sleep closes a confirm: a tap on the dark panel runs nothing, the journal says why, and
     * no frame goes out for the close. Red on `9fba16df`: the tap ran the act.
     */
    @Test
    fun theGlassesSleepClosesAConfirm_P4aF(): Unit = virtualTest {
        val r = rig()
        try {
            var acts = 0; var taps = 0
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { taps++ } }
            r.shell.register(rows)
            r.up()
            r.shell.silentPacingMs = 600_000                        // no check of the sleep in this test's time
            r.shell.services.runOnShell { r.shell.services.openConfirm(confirm(), rows) { acts++ } }; r.calm("the confirm")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the act")
            assertEquals(wm.damage.core.shell.ConfirmSpec.ACT, r.sample("the act") { r.shell.menuCursor })
            val n = r.all().size
            r.sim.setSilent(true)
            r.until(10_000, { "never asleep" }) { r.shell.glassesAsleep }
            r.settle("asleep")
            assertEquals(listOf<FlushRequest>(), r.all().drop(n), "no frame for the close")
            r.shell.postGesture(EvenHubMsg.EV_CLICK); r.settle("a tap on the dark panel")
            assertEquals(0 to 1, acts to taps, "the act did not run: the tap is the row's, as any tap with no box up")
            assertEquals(false, r.shell.menuIsOpen)
            assertEquals(listOf("'Delete it?': closed — the glasses sleep: nothing done"), confirmLines(r))
        } finally { r.close() }
    }

    /**
     * P4b (P4a-V2 note 3): the window's own height row, changed elsewhere while a confirm is up, is laid out at the box's
     * commit — a tap on Cancel asks for nothing else. Red on `e181161c`: the old height stayed until the window's next render.
     */
    @Test
    fun aHeightChangedUnderAConfirmIsLaidOutAtItsCommit_P4b(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            r.shell.services.runOnShell { r.shell.services.openConfirm(confirm(), rows) { fail("nothing acts") } }; r.calm("the confirm")
            r.shell.services.runOnShell { rows.height = 352; r.shell.services.requestRender(rows) }; r.calm("the height changed elsewhere")
            assertEquals(480 to true, r.sample("held") { r.shell.layout.safe.h to r.shell.menuIsOpen }, "the box holds it")
            r.gesture(EvenHubMsg.EV_CLICK, "Cancel")
            assertEquals(352 to false, r.sample("cancelled") { r.shell.layout.safe.h to r.shell.menuIsOpen }, "laid out at the commit")
            r.assertGlassMatchesBelief("the new height")
        } finally { r.close() }
    }

    /** P4a ("nothing is cut", and no work before the refusal): a title or an act wider than the widest box raises at the call,
     *  and the box that was up is still up. One that fits only past the least width gets the wider box. */
    @Test
    fun aConfirmThatCannotBeDrawnWholeRaisesBeforeAnythingIsTouched_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(menuSpec("actions"), w) } }
            r.shell.register(rows)
            r.up()
            r.gesture(EvenHubMsg.EV_CLICK, "a menu")
            val wide = "W".repeat(60)
            for (c in listOf(confirm().copy(title = wide), confirm().copy(act = wide), confirm().copy(cancel = wide))) {
                val said = CompletableDeferred<String>()
                r.shell.services.runOnShell { said.complete(try { r.shell.services.openConfirm(c, rows) { fail("nothing acts") }; "opened" } catch (e: IllegalStateException) { e.message ?: "" }) }
                assertTrue("a confirm is never cut" in said.await(), "raised: ${said.await()}")
                r.calm("after the refusal")
                assertEquals("actions", r.shell.menuTitle, "the menu that was up is still up")
            }
            r.assertGlassMatchesBelief("untouched")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "away")
            suspend fun width(body: String): Int {
                r.shell.services.runOnShell { r.shell.services.openConfirm(confirm(body), rows) {} }; r.calm("a confirm")
                return r.sample("its box") { r.shell.menu.rect(r.shell.layout)!!.w }.also { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "away") }
            }
            assertEquals(listOf(MenuSurface.W, MenuSurface.CONFIRM_W), listOf(width("short"), width("a line of words that is wider than any confirm gets to be on the glasses, wrapped")))
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ POP P4a: Tmux's confirms

    /** Tmux's provider in the rig: every call recorded, nothing run — no tmux, no socket, no process. */
    private class TapedTmux : wm.damage.core.windows.tmux.TmuxProvider {
        val listeners = java.util.concurrent.CopyOnWriteArrayList<wm.damage.core.windows.tmux.TmuxProvider.Listener>()
        val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun addListener(l: wm.damage.core.windows.tmux.TmuxProvider.Listener) { listeners.add(l) }
        override fun removeListener(l: wm.damage.core.windows.tmux.TmuxProvider.Listener) { listeners.remove(l) }
        override fun subscribe(l: wm.damage.core.windows.tmux.TmuxProvider.Listener, target: wm.damage.core.windows.tmux.TmuxTarget?) {}
        override fun sendKeys(target: wm.damage.core.windows.tmux.TmuxTarget, keys: List<String>) { sent.add("keys:${target.label}:${keys.joinToString("+")}") }
        override fun sendLiteral(target: wm.damage.core.windows.tmux.TmuxTarget, text: String) { sent.add("lit:${target.label}:$text") }
        override fun history(target: wm.damage.core.windows.tmux.TmuxTarget, lines: Int): List<String> = emptyList()
        override fun windows(target: wm.damage.core.windows.tmux.TmuxTarget): List<wm.damage.core.windows.tmux.TmuxWinInfo> = emptyList()
        override fun newSession(host: String): String = fail("no session is made in this rig")
        /** P4aF: while set, tmux refuses with these words (a session that has gone). */
        @Volatile var refuse: String? = null
        override fun killSession(target: wm.damage.core.windows.tmux.TmuxTarget) { sent.add("kill:${target.label}"); refuse?.let { throw IllegalStateException(it) } }
        override fun renameSession(target: wm.damage.core.windows.tmux.TmuxTarget, newName: String) { sent.add("ren:${target.label}:$newName") }
        override fun selectWindow(target: wm.damage.core.windows.tmux.TmuxTarget, idx: Int) {}
        override fun resizeWindow(target: wm.damage.core.windows.tmux.TmuxTarget, cols: Int, rows: Int) {}
        override fun close() {}
        fun push(vararg names: String) = listeners.forEach { l -> l.status(names.map {
            wm.damage.core.windows.tmux.TmuxSessionInfo("local", it, 1, attached = false, activity = 1, waiting = false, lastLine = "tail of $it") }, wm.damage.core.windows.tmux.TmuxConfig()) }
        fun frame(t: wm.damage.core.windows.tmux.TmuxTarget, words: String = "words on it") = listeners.forEach { it.frame(t, wm.damage.core.windows.tmux.PaneFrame(List(22) { i -> "row $i of the pane, $words" }, 80, 22, 0, 0, true, false, 0)) }
    }

    /** Tmux in front, the session `claude` open with its pane drawn. */
    private suspend fun tmuxUp(r: Rig, vararg names: String = arrayOf("claude", "spare")): Pair<wm.damage.core.windows.tmux.TmuxGlasses, TapedTmux> {
        val p = TapedTmux()
        val w = wm.damage.core.windows.tmux.TmuxWindow(r.text, p, r.scope, r.vt::millis, r.vt.recordExecutor)
        r.shell.register(w)
        r.up("tmux")
        p.push(*names); r.calm("the sessions")
        r.gesture(EvenHubMsg.EV_CLICK, "open claude")
        p.frame(wm.damage.core.windows.tmux.TmuxTarget("local", "claude")); r.calm("the pane")
        return w to p
    }

    /** From the live pane to Session…, its cursor on "Kill session…" (Alerts, Fit, Rename, Kill, back). */
    private suspend fun toKillRow(r: Rig, w: wm.damage.core.windows.tmux.TmuxGlasses) {
        r.gesture(EvenHubMsg.EV_CLICK, "the keys"); r.gesture(EvenHubMsg.EV_SCROLL_TOP, "wrap to Session…"); r.gesture(EvenHubMsg.EV_CLICK, "Session…")
        assertTrue(w.title().endsWith("· session"), w.title())
        repeat(3) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "to Kill session…") }
    }

    private fun price(x: Read) = "${x.flushes.map(::batchBytes)} B"

    /**
     * P4a (D96 item 4; `POPOVER.md` §4.3): a typed line is staged in the one confirm, Cancel at rest — a tap at rest runs
     * nothing and drops the line; the act is one notch away and runs the line whole, then Enter. Watched on the list level
     * (the cursor rested on Run: the tap ran it).
     */
    @Test
    fun aTypedLineRestsOnCancelAndATapAtRestRunsNothing_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            val (w, p) = tmuxUp(r)
            r.spy.injectText("Git status --short"); r.calm("the confirm")
            r.gesture(EvenHubMsg.EV_CLICK, "a tap at rest")
            delay(100)
            assertEquals(emptyList(), p.sent.toList(), "a tap at rest sends nothing")
            assertTrue(!r.shell.menuIsOpen, "and closes the confirm")
            r.spy.injectText("Git status --short"); r.calm("the confirm again")
            assertEquals("Cancel" to 0, r.sample("at rest") { (r.shell.menuLabels.firstOrNull() ?: "") to r.shell.menuCursor })
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the act"); r.gesture(EvenHubMsg.EV_CLICK, "run it")
            r.until(10_000, { "the line run (${p.sent})" }) { p.sent.size == 2 }
            assertEquals(listOf("lit:claude:Git status --short", "keys:claude:Enter"), p.sent.toList(), "the line whole, then Enter")
            assertEquals("claude", w.title(), "watching it run")
            r.assertGlassMatchesBelief("the line run")
        } finally { r.close() }
    }

    /**
     * P4a (D96 item 3): ending a session asks twice — the first act opens the second step and sends nothing; a close between
     * the two forgets the first; the second step's act ends the session the box named, once. Watched on the list level (the
     * first act ended it).
     */
    @Test
    fun endingASessionAsksTwiceAndACloseForgetsTheFirst_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            val (w, p) = tmuxUp(r)
            toKillRow(r, w)
            suspend fun firstAct() {
                r.gesture(EvenHubMsg.EV_CLICK, "Kill session…")
                assertEquals(0, r.sample("at rest") { r.shell.menuCursor }, "the box rests on Cancel")
                r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the act"); r.gesture(EvenHubMsg.EV_CLICK, "the first act")
                delay(100)
                assertEquals(emptyList(), p.sent.toList(), "the first act sends nothing")
                assertTrue(r.shell.menuIsOpen, "and the box asks again")
                assertEquals(0, r.sample("at rest") { r.shell.menuCursor }, "the second step rests on Cancel")
            }
            firstAct()
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "closed between the steps")
            assertTrue(!r.shell.menuIsOpen, "closed")
            firstAct()                                                   // the first is not remembered: it asks from step one
            r.gesture(EvenHubMsg.EV_CLICK, "a tap at the second step's rest")
            delay(100)
            assertEquals(emptyList(), p.sent.toList(), "Cancel at the second step sends nothing")
            assertTrue(!r.shell.menuIsOpen && w.title().endsWith("· session"), "back in Session… (${w.title()})")
            firstAct()
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the act"); r.gesture(EvenHubMsg.EV_CLICK, "the second act")
            r.until(10_000, { "the session ended (${p.sent})" }) { p.sent.isNotEmpty() }
            r.calm("after the act")
            assertEquals(listOf("kill:claude"), p.sent.toList(), "the session the box named, once")
            assertEquals("sessions", w.title())
            r.assertGlassMatchesBelief("the session ended")
        } finally { r.close() }
    }

    private fun liveOn(session: String, window: Int = -1) = buildJsonObject {
        put("level", kotlinx.serialization.json.JsonPrimitive("live")); put("host", kotlinx.serialization.json.JsonPrimitive("local"))
        put("session", kotlinx.serialization.json.JsonPrimitive(session)); put("window", kotlinx.serialization.json.JsonPrimitive(window)) }
    private suspend fun swap(r: Rig, w: DamageWindow, to: JsonObject) { r.shell.services.runOnShell { w.restoreState(to) }; r.calm("the state under the box changed") }

    /**
     * P4a (the envelope's captured act; P4aF, D110 item 4): what the box confirms is captured at its open. Another window of the
     * session is in view at the act, or another session: the line goes to the one the box named. Watched on the list level
     * (`typeCommit` read the target at the commit: the line went to the other session) and on `9fba16df` (another session in
     * view: "Nothing sent").
     */
    @Test
    fun aTypedLineGoesWhereTheBoxSays_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            val (w, p) = tmuxUp(r)
            swap(r, w, liveOn("claude", 1))
            suspend fun stageAndMove(to: JsonObject) {
                r.spy.injectText("make"); r.calm("the confirm")
                swap(r, w, to)
                assertTrue(r.shell.menuIsOpen, "the box is still up")
                r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the act"); r.gesture(EvenHubMsg.EV_CLICK, "run it")
            }
            for ((what, to) in listOf("another window" to liveOn("claude", -1), "another session" to liveOn("spare"))) {
                swap(r, w, liveOn("claude", 1))
                p.sent.clear()
                stageAndMove(to)
                r.until(10_000, { "$what: the line run (${p.sent})" }) { p.sent.size == 2 }
                assertEquals(listOf("lit:claude:1:make", "keys:claude:1:Enter"), p.sent.toList(), "$what is in view: the line goes to the one the box named")
                r.calm("$what: run")
            }
        } finally { r.close() }
    }

    /** P4a: the same for ending a session — the one the box named, whichever is in view; one that has gone by then is tmux's own
     *  refusal, in words (P4aF, D110 item 4). Watched on the list level (the session in view was ended) and on `9fba16df`. */
    @Test
    fun endingASessionEndsTheOneTheBoxNamed_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            val (w, p) = tmuxUp(r)
            for ((what, move) in listOf<Pair<String, suspend () -> Unit>>(
                "another session in view" to { swap(r, w, liveOn("spare")) },
                "ended on the PC" to { p.push("spare"); r.calm("the list"); p.refuse = "can't find session: claude" })) {
                swap(r, w, liveOn("claude")); p.push("claude", "spare"); r.calm("$what: the pane")
                p.sent.clear()
                toKillRow(r, w)
                r.gesture(EvenHubMsg.EV_CLICK, "Kill session…")
                r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the act"); r.gesture(EvenHubMsg.EV_CLICK, "the first act")
                move()
                r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the act"); r.gesture(EvenHubMsg.EV_CLICK, "the second act")
                r.until(10_000, { "$what: the kill (${p.sent})" }) { p.sent.isNotEmpty() }
                r.calm("$what: killed")
                assertEquals(listOf("kill:claude"), p.sent.toList(), "$what: the one the box named, once")
            }
            assertTrue("can't find session: claude" in r.sample("the words") { w.title() }, "tmux's own words: ${w.title()}")
        } finally { r.close() }
    }

    /** P4a (what K4 waits for): no Tmux confirm is a list — the level under the box stays Session…'s, and the box covers
     *  whatever list is in front, so slot 0 is nobody's. Watched on the list levels (a two-row list at depth 5). */
    @Test
    fun noTmuxConfirmIsAList_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            val (w, _) = tmuxUp(r)
            toKillRow(r, w)
            val rows = (w.view() as WindowView.ListView).rowCount()
            suspend fun check(what: String) {
                assertEquals(Triple(4, rows, true), r.sample(what) { Triple(w.levelDepth(), (w.view() as? WindowView.ListView)?.rowCount() ?: -1, r.shell.menuIsOpen) },
                    "$what: a box over Session…, the window's own list untouched")
                r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel")
            }
            r.gesture(EvenHubMsg.EV_CLICK, "Kill session…"); check("kill")
            r.spy.injectText("make"); r.calm("the confirm"); check("a typed line")
        } finally { r.close() }
    }

    /**
     * P4a: a pane that keeps writing behind a typed line's confirm (a Claude session at work: the line he types goes into one).
     * The content behind the box is dimmed, so each of the pane's repaints went out as pixels and the notch to the act waited
     * behind them; the level the confirm was before did not draw the pane. The content behind a confirm holds still, and the
     * box's end shows the pane as it then is — with no dim too (contract 1: the close puts back what the box covered, not a
     * new compose). Watched on the confirm without the hold.
     */
    @Test
    fun thePaneBehindAConfirmHoldsStillAndComesUpFresh_P4a() = paneBehindAConfirm(2)

    @Test
    fun thePaneBehindAConfirmComesUpFreshWithNoDim_P4a() = paneBehindAConfirm(1)

    /** P4bF (P4b's review, finding 1): the same with a deck up, closed by a tap. Red on `16f23699`: each frame went out behind it. */
    @Test
    fun thePaneBehindADeckHoldsStillAndComesUpFresh_P4bF() = paneBehindAConfirm(2, deck = true)

    @Test
    fun thePaneBehindADeckComesUpFreshWithNoDim_P4bF() = paneBehindAConfirm(1, deck = true)

    private fun paneBehindAConfirm(contract: Int, deck: Boolean = false): Unit = virtualTest {
        val box = if (deck) "deck" else "confirm"
        val r = rig(contract)
        try {
            val (w, p) = tmuxUp(r)
            val t = wm.damage.core.windows.tmux.TmuxTarget("local", "claude")
            val words = listOf("a build at work", "more of its lines", "the tests run now", "green to the end")
            for (x in words) { p.frame(t, x); r.calm("warm") }
            val bare = r.step("a frame of the live pane") { p.frame(t, words[0]) }
            if (deck) r.shell.services.runOnShell { r.shell.services.openMenu(wm.damage.core.shell.DeckSpec("Stats", figures(12)), w) }
            else r.spy.injectText("make")
            r.calm("the $box")
            assertEquals(deck to !deck, r.sample("the $box is up") { r.shell.deckWords.isNotEmpty() to (r.shell.menuConfirm != null) })
            val behind = words.drop(1).map { r.step("a frame behind the $box") { p.frame(t, it) } }
            println("OverlayCachedPaintTest: P4a, contract $contract, a frame of the live pane (measured, simulator): ${price(bare)}; behind a ${if (deck) "deck" else "typed line's confirm"}: ${behind.map(::price)}")
            val held = behind.sumOf { it.flushes.size }
            r.gesture(if (deck) EvenHubMsg.EV_CLICK else EvenHubMsg.EV_DOUBLE_CLICK, "away")
            val after = r.step("the same frame again") { r.shell.requestRepaint() }
            assertEquals(0, held, "no flush for the pane while the box is up")
            assertEquals(0, after.flushes.sumOf { it.ops.size }, "the close brought the pane up as it is: ${after.shapes()}")
            r.assertGlassMatchesBelief("the pane's last frame, the box gone")
        } finally { r.close() }
    }

    /** P4a (D96 item 4): one typed line at a time — a second while the confirm is up is refused in words, the first kept. */
    @Test
    fun aSecondTypedLineWhileTheFirstIsAskedIsRefusedInWords_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            val (_, p) = tmuxUp(r)
            r.spy.injectText("first"); r.calm("the confirm")
            r.spy.injectText("second")
            r.until(10_000, { "the refusal (${r.noticesNow()})" }) { r.noticesNow().any { "a confirm is open — answer it first" in it.body } }
            r.calm("refused")
            assertEquals("in claude:\nfirst", r.sample("the box") { r.shell.menuConfirm!!.confirm.body }, "the first line is the one asked")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the act"); r.gesture(EvenHubMsg.EV_CLICK, "run it")
            r.until(10_000, { "the line run (${p.sent})" }) { p.sent.size == 2 }
            assertEquals(listOf("lit:claude:first", "keys:claude:Enter"), p.sent.toList())
        } finally { r.close() }
    }

    /** P4a (D96 item 4, a rename): the new name is a typed line, asked the same way; the arming is spent by the line. */
    @Test
    fun aRenameIsAskedInTheSameConfirm_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            val (w, p) = tmuxUp(r)
            toKillRow(r, w)
            r.gesture(EvenHubMsg.EV_SCROLL_TOP, "to Rename"); r.gesture(EvenHubMsg.EV_CLICK, "arm it")
            r.spy.injectText("build two"); r.calm("the confirm")
            assertEquals(listOf("Rename the session?", "'claude' becomes:\nbuild two", "Rename", "false"),
                r.sample("the box") { r.shell.menuConfirm!!.confirm.let { listOf(it.title, it.body, it.act, "${it.double}") } })
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the act"); r.gesture(EvenHubMsg.EV_CLICK, "rename")
            r.until(10_000, { "the rename (${p.sent})" }) { p.sent.isNotEmpty() }
            assertEquals(listOf("ren:claude:build two"), p.sent.toList())
            r.spy.injectText("ls"); r.calm("the next line")
            assertEquals("Run this line?", r.sample("the next box") { r.shell.menuTitle!! }, "the arming was for one line")
        } finally { r.close() }
    }

    /**
     * P4a: what a Tmux confirm costs as the family's box (measured, simulator; the faces warm), against `POPOVER.md` §3.9 —
     * open ≤ 1 KB, a notch inside ≤ 500 B, a dismiss ≤ 3 KB. As list levels (the same rig, `f75fd70c`): kill open 261 B, a
     * notch [110, 316, 166, 75] B, cancel 440 B, the act 312 B; a typed line open 247 B, run 1,235 B.
     */
    @Test
    fun aTmuxConfirmsPricesAsAPopover_P4a(): Unit = virtualTest {
        val r = rig()
        try {
            val (w, p) = tmuxUp(r)
            toKillRow(r, w)
            fun bytes(x: Read) = x.flushes.map(::batchBytes)
            val say = { what: String, x: Read -> println("OverlayCachedPaintTest: P4a, $what (measured, simulator): ${price(x)} — ${x.shapes()} misses ${x.misses}") }
            val cancel: suspend () -> Unit = { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel") }
            // warm: both steps and a cancel of each, once
            val toSecond: suspend () -> Unit = { r.gesture(EvenHubMsg.EV_CLICK, "ask"); r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "the act"); r.gesture(EvenHubMsg.EV_CLICK, "asked again") }
            repeat(2) { toSecond(); cancel() }
            val open = r.read("kill: open", close = cancel) { r.gesture(EvenHubMsg.EV_CLICK, "ask") }
            val notch = r.step("kill: notch") { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the act") }
            val again = r.step("kill: asked again") { r.gesture(EvenHubMsg.EV_CLICK, "the first act") }
            val close = r.step("kill: cancel") { cancel() }
            toSecond(); r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "the act")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "not yet")
            say("a Tmux kill, the open", open); say("the notch to the act", notch); say("the first act, asked again", again); say("cancelled", close)
            val typed = r.read("typed: open", close = cancel) { r.spy.injectText("git status --short && make -j12 check") }
            val typedNotch = r.step("typed: notch") { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the act") }
            say("a typed line, the open", typed); say("its notch", typedNotch)
            val run = r.step("typed: run") { r.gesture(EvenHubMsg.EV_CLICK, "run it") }
            say("the line run, to the live pane", run)
            p.sent.clear()
            toKillRow(r, w)
            toSecond(); r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "the act")
            val act = r.step("kill: the act") { r.gesture(EvenHubMsg.EV_CLICK, "the second act") }
            say("the kill's act, to the session list", act)
            assertEquals(listOf("kill:claude"), p.sent.toList())
            assertTrue("'Kill session?'" in "${open.shapes()}", "the title is drawn as it is worded, its case kept: ${open.shapes()}")
            for ((what, x) in listOf("kill" to open, "typed" to typed)) assertTrue(bytes(x).sum() <= 1024, "$what: an open at most 1 KB: ${bytes(x)}")
            for ((what, x) in listOf("kill" to notch, "typed" to typedNotch)) assertTrue(bytes(x).sum() <= 500, "$what: a notch at most 500 B: ${bytes(x)}")
            for ((what, x) in listOf("cancel" to close, "act" to act, "run" to run)) assertTrue(bytes(x).sum() <= 3072, "$what: a dismiss at most 3 KB: ${bytes(x)}")
        } finally { r.close() }
    }

    /** A notch that moves a FULL body at height 480: every line of it is drawn again (14 lines of two strings: 565 and 631 B measured, the
     *  simulator), over §3.9's 500 B for a notch inside a box. */
    private val FULL_BODY_NOTCH = 700

    /** A deck's blocks: a heading over [n] figures. */
    private fun figures(n: Int) = listOf(wm.damage.core.shell.Block.Heading("What it is")) + (1..n).map { wm.damage.core.shell.Block.Kv("Figure $it", "$it.5 MB") }

    /** The Files and Torrents windows over what their own tests script (temp directories, the fake torrent client). */
    private suspend fun statsWindows(r: Rig, client: TorrentsTest.FakeTorrents = TorrentsTest.FakeTorrents()): Pair<wm.damage.core.windows.files.FilesGlasses, wm.damage.core.windows.torrents.TorrentsGlasses> {
        val h = FilesTest.Harness(r.tmp.resolve("files"), NoPcOpen())
        val f = wm.damage.core.windows.files.FilesWindow(r.text, h.provider, r.scope)
        val t = wm.damage.core.windows.torrents.TorrentsWindow(r.text, client, r.scope)
        r.shell.register(f); r.shell.register(t)
        r.up("files")
        return f to t
    }

    /** The open menu's row [label]. */
    private suspend fun toRow(r: Rig, label: String) {
        val (at, i) = r.sample("the menu") { r.shell.menuCursor to r.shell.menuLabels.indexOfFirst { it.startsWith(label) } }
        assertTrue(i >= 0, "no row '$label' in ${r.shell.menuLabels}")
        repeat((i - at).mod(r.shell.menuLabels.size)) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "to $label") }
    }

    /**
     * P4b (`POPOVER.md` §3.9): what Files' and Torrents' Stats cost, through the windows' own rows: the open from the menu's row
     * (the menu's commit keeps the dim; the box lands from the async answer), one notch, the close. Simulator, contract 2.
     */
    @Test
    fun theStatsBoxesPrices_P4b(): Unit = runBlocking {   // real time: Files and Torrents work on Dispatchers.IO and keep their records on the shared record thread
        val r = rig()
        try {
            val (f, t) = statsWindows(r)
            fun bytes(x: Read) = x.flushes.map(::batchBytes)
            r.until(10_000, { "files: ${f.title()}" }) { "1 locations" in f.summary().line }; r.calm("the locations")
            r.gesture(EvenHubMsg.EV_CLICK, "the folder")
            r.until(10_000, { "the folder: ${f.title()}" }) { "1 files" in f.summary().detail }; r.calm("the folder")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "onto a.txt")
            suspend fun walk(what: String, words: List<String>, menu: suspend () -> Unit) {
                suspend fun stats() {
                    r.gesture(EvenHubMsg.EV_CLICK, "Stats")
                    r.until(10_000, { "$what: the Stats deck (${r.shell.menuTitle})" }) { r.shell.deckWords.isNotEmpty() }
                    r.calm("$what: the Stats deck")
                }
                repeat(2) { menu(); stats(); r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a notch"); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "away") }
                menu()
                val open = r.step("$what: open") { stats() }
                r.assertGlassMatchesBelief("$what: up")
                assertEquals(words, r.shell.deckWords.map { it.substringBefore(' ') }, "$what: the deck's blocks: ${r.shell.deckWords}")
                val notch = r.step("$what: notch") { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a notch") }
                val close = r.step("$what: close") { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "away") }
                r.assertGlassMatchesBelief("$what: closed")
                for ((s, x) in listOf("open" to open, "a notch" to notch, "close" to close))
                    println("OverlayCachedPaintTest: P4b, $what's Stats, $s (measured, simulator): ${price(x)} — ${x.shapes()} misses ${x.misses}")
                assertTrue(bytes(open).all { it <= 1024 }, "$what: the row's commit and the open, 1 KB each at most: ${bytes(open)}")
                assertTrue(bytes(notch).sum() <= FULL_BODY_NOTCH, "$what: a notch at most $FULL_BODY_NOTCH B: ${bytes(notch)}")
                assertTrue(bytes(close).sum() <= 3072, "$what: a dismiss at most 3 KB: ${bytes(close)}")
            }
            walk("Files", listOf("a.txt", "Size", "Modified", "Mode", "Owner", "Kind")) { r.gesture(EvenHubMsg.EV_CLICK, "a.txt's menu"); toRow(r, "Stats") }
            r.shell.services.runOnShell { r.shell.services.openWindow("torrents", null) }
            r.until(10_000, { "torrents: ${t.title()}" }) { t.title() == "transfers" }; r.calm("the transfers")
            r.gesture(EvenHubMsg.EV_SCROLL_TOP, "wrap to the menu row")
            walk("Torrents", listOf("qBittorrent", "Down", "Up", "Session", "All", "Ratio", "Peers", "Seeding", "Version", "", "TorrentLeech", "Uploaded", "Downloaded", "Ratio", "Points", "Class")) { r.gesture(EvenHubMsg.EV_CLICK, "the Torrents menu"); toRow(r, "Stats") }
        } finally { r.close() }
    }

    /**
     * P4bF (P4b's review, finding 1): Torrents polls every 2 s while he reads its Stats. Three polls of a running download, first with
     * nothing over the list, then behind the deck (measured, simulator, contract 2, height 480): nothing goes out there, and the close
     * brings the list up as the last poll left it. Red on `16f23699`; the figures of both are in the stage's report.
     */
    @Test
    fun torrentsPollsSendNothingBehindItsStats_P4bF(): Unit = runBlocking {   // real time: Files and Torrents work on Dispatchers.IO and keep their records on the shared record thread
        val r = rig()
        try {
            val c = TorrentsTest.FakeTorrents()
            val (_, t) = statsWindows(r, c)
            r.shell.services.runOnShell { r.shell.services.openWindow("torrents", null) }
            r.until(10_000, { "torrents: ${t.title()}" }) { t.title() == "transfers" }; r.calm("the transfers")
            var polls = 0
            fun poll() { polls++; c.push(c.transfers.map { if (it.hash == "aa01") it.copy(progress = 0.47 + polls * 0.01, downloaded = it.downloaded + 64_000_000, dlSpeed = 1_250_000L + polls * 110_000, eta = 2_700L - polls * 60) else it }) }
            repeat(6) { poll(); r.calm("warm") }
            val bare = (1..3).map { r.step("a poll, nothing over the list") { poll() } }
            r.gesture(EvenHubMsg.EV_SCROLL_TOP, "wrap to the menu row"); r.gesture(EvenHubMsg.EV_CLICK, "the Torrents menu"); toRow(r, "Stats"); r.gesture(EvenHubMsg.EV_CLICK, "Stats")
            r.until(10_000, { "the Stats deck (${r.shell.menuTitle})" }) { r.shell.deckWords.isNotEmpty() }; r.calm("the Stats deck")
            val behind = (1..3).map { r.step("a poll behind the deck") { poll() } }
            println("OverlayCachedPaintTest: P4bF, three Torrents polls (measured, simulator): nothing over the list ${bare.map(::price)}; behind its Stats ${behind.map(::price)} — ${behind.map { it.shapes() }}")
            val sent = behind.sumOf { it.flushes.size }
            r.gesture(EvenHubMsg.EV_CLICK, "a tap closes it")
            val after = r.step("the same list again") { r.shell.requestRepaint() }
            assertEquals(0 to 0, sent to after.flushes.sumOf { it.ops.size }, "nothing behind the deck, and the close brought up the last poll: ${after.shapes()}")
            r.assertGlassMatchesBelief("the list, the deck gone")
        } finally { r.close() }
    }

    /**
     * P4b: a deck is read, not chosen from. No row, its own kind on the stack; a notch moves its body by a line to the last one and
     * stays at either end; a notice that arrives sits beneath it and a typed line is refused in words, as over a menu; a tap closes it.
     */
    @Test
    fun aDeckIsReadToItsLastLineAndATapClosesIt_P4b(): Unit = virtualTest {
        val r = rig()
        try {
            var taps = 0
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { taps++ } }
            r.shell.register(rows)
            r.up()
            r.shell.services.runOnShell { r.shell.services.openMenu(wm.damage.core.shell.DeckSpec("Stats", figures(30)), rows) }; r.calm("the deck")
            val m = r.shell.menu
            val b = r.sample("the body") { m.bodyOf(m.current()!!, r.shell.layout)!! }
            assertTrue(b.hidden > 0 && b.lines.size == 31, "one line a block, more than the box shows: ${b.lines.size} of ${b.visible}")
            assertEquals(31 to listOf<String>(), r.sample("its kind") { r.shell.deckWords.size to r.shell.menuLabels })
            r.gesture(EvenHubMsg.EV_SCROLL_TOP, "up at the top"); assertEquals(0, r.sample("the top") { m.scroll })
            val notch = r.step("a notch") { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a line on") }
            println("OverlayCachedPaintTest: P4b, a notch inside a long deck (measured, simulator): ${price(notch)} — ${notch.shapes()}")
            assertTrue(notch.flushes.sumOf(::batchBytes) <= FULL_BODY_NOTCH, "a notch at most $FULL_BODY_NOTCH B: ${price(notch)}")
            repeat(b.hidden + 1) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "down the body") }
            assertEquals(b.hidden, r.sample("the last lines") { m.scroll }, "the last line is in sight, and a notch past it stays")
            r.assertGlassMatchesBelief("the deck's end")
            r.spy.injectText("a line"); r.until(10_000, { "the refusal (${r.noticesNow().map { it.body }})" }) { r.noticesNow().any { "Stats is open — close it first" in it.body } }
            r.calm("the refusal, beneath the deck")
            assertEquals(true to true, r.sample("beneath") { r.shell.deckWords.isNotEmpty() to r.shell.notifications.active }, "the notice is shown beneath; the deck keeps the gestures")
            r.gesture(EvenHubMsg.EV_CLICK, "a tap")
            assertEquals(false to 0, r.shell.menuIsOpen to taps, "a tap closes the deck and is no row's")
            r.assertGlassMatchesBelief("closed")
        } finally { r.close() }
    }

    /**
     * POP P6b (D209 rulings 1, 4): a deck's card opened by a tap on its notice — the open's first flush at 480, the fetch's size
     * (the card of the snapshot scene `08h-deck-claude`), and a notch inside a long card at 352 (measured, simulator, contract 2):
     * a notch at most 500 B, and the long card wrapped once, not at the notch.
     */
    @Test
    fun aDecksCardOpensFromItsNoticeAndANotchInsideALongOneIsSmall_P6b(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            val cards = mapOf("decks/h1" to CARD_08H, "decks/i1" to longCard("i1"))
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            suspend fun open(thread: String, what: String): Read {
                r.shell.noticeFromRecord(deckNotice(thread))
                r.until(10_000, { "$what: the box with its card" }) { r.onLoop { r.shell.notifications.focused && r.shell.notifications.current?.deck != null } }
                r.calm("$what: the box")
                return r.step(what) { r.gesture(EvenHubMsg.EV_CLICK, "$what: the tap") }
            }
            val first = open("h1", "the card")
            assertEquals("Tonight's build", r.sample("open") { r.shell.menuTitle ?: "" })
            println("OverlayCachedPaintTest: P6b, a deck's card opened from its notice at 480 (measured, simulator): first flush " +
                "${batchBytes(first.flushes.first())} B, all ${price(first)}; the fetch (the card's description as sent) ${CARD_08H.toString().toByteArray().size} B")
            r.assertGlassMatchesBelief("the card")
            r.gesture(EvenHubMsg.EV_CLICK, "closed")
            r.shell.services.runOnShell { rows.height = 352; r.shell.services.requestRender(rows) }; r.calm("352")
            open("i1", "the long card")
            val m = r.shell.menu
            val before = r.sample("the wrap") { m.bodyOf(m.current()!!, r.shell.layout)!! }
            assertTrue(before.hidden > 10, "a long card: ${before.lines.size} lines, ${before.visible} in sight")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a line on")
            val notch = r.step("a notch") { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a line on") }
            println("OverlayCachedPaintTest: P6b, a notch inside a long card at 352 (measured, simulator): ${price(notch)} — ${notch.shapes()}")
            assertTrue(notch.flushes.sumOf(::batchBytes) <= 500, "a notch at most 500 B: ${price(notch)}")
            assertTrue(before.lines === r.sample("kept") { m.bodyOf(m.current()!!, r.shell.layout)!!.lines }, "the card is wrapped once, not at a notch")
            r.assertGlassMatchesBelief("the long card")
            r.gesture(EvenHubMsg.EV_CLICK, "closed")
            f.close()
        } finally { r.close() }
    }

    /**
     * POP P6d (D217 rulings 2, 3): a card with each chart form opened from its notice at 480 — the first flush and the whole open
     * (measured, simulator, contract 2), the pack's model being 2 KB and 0.3 s for an 8-bar chart at 564 wide — and at 352 a
     * notch through a line chart's plot, its slices moved a line as text is.
     */
    @Test
    fun aChartCardOpensFromItsNoticeAndANotchMovesItsPlotByALine_P6d(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            val cards = CHART_CARDS.mapKeys { "decks/${it.key}" } + ("decks/long" to CHART_CARDS.getValue("line").let { c ->
                // the line card with six figures after it: at 352 it scrolls, and a notch moves the plot a line
                val doc = c["document"] as JsonObject
                val more = (1..6).map { kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"k$it","kind":"kv","key":"Gate $it","value":"$it min"}""") }
                JsonObject(c + ("document" to JsonObject(doc + ("blocks" to kotlinx.serialization.json.JsonArray((doc["blocks"] as kotlinx.serialization.json.JsonArray) + more)))))
            })
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            suspend fun open(thread: String, what: String): Read {
                r.shell.noticeFromRecord(deckNotice(thread))
                r.until(10_000, { "$what: the box with its card" }) { r.onLoop { r.shell.notifications.focused && r.shell.notifications.current?.deck != null } }
                r.calm("$what: the box")
                return r.step(what) { r.gesture(EvenHubMsg.EV_CLICK, "$what: the tap") }
            }
            for (form in listOf("bars", "line", "gauge")) {
                val first = open(form, "the $form card")
                println("OverlayCachedPaintTest: P6d, a $form chart's card opened from its notice at 480 (measured, simulator): first flush " +
                    "${batchBytes(first.flushes.first())} B, all ${price(first)}; its description ${cards["decks/$form"].toString().toByteArray().size} B")
                r.assertGlassMatchesBelief("the $form card")
                r.gesture(EvenHubMsg.EV_CLICK, "closed")
            }
            r.shell.services.runOnShell { rows.height = 352; r.shell.services.requestRender(rows) }; r.calm("352")
            open("long", "the line card at 352")
            val m = r.shell.menu
            val b = r.sample("the body") { m.bodyOf(m.current()!!, r.shell.layout)!! }
            assertTrue(b.hidden > 0, "the line card scrolls at 352: ${b.lines.size} lines, ${b.visible} in sight")
            val notch = r.step("a notch") { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a line on") }
            println("OverlayCachedPaintTest: P6d, a notch moving a line chart's plot at 352 (measured, simulator): ${price(notch)} — ${notch.shapes()}")
            assertEquals(1, r.sample("moved") { m.scroll }, "a notch is one line")
            r.assertGlassMatchesBelief("the line card, a line on")
            r.gesture(EvenHubMsg.EV_CLICK, "closed")
            f.close()
        } finally { r.close() }
    }

    /**
     * POP P6d (D217 ruling 4): a card holding a picture opens on its text — its first flush carries the words and the picture's
     * place held blank at its height — and the picture lands a line a flush after it; at 352 a notch moves the picture's lines in sight
     * with its text and they are unchanged on the glass (POP P6e: a copy; it re-landed them). A picture the PC holds no more is said in words in its place, its height kept.
     * POP P6dF (the review's 2): a picture whose lines between its first and last are as dark as their places held blank lands
     * whole, its glass as believed, inside 3 s of the tap — a line that sends nothing leaves no flush whose end pumps the next,
     * and the pump asks for itself. POP P6e (ruling 3): with the rig's battery readings off — the transport's poll answers every
     * 60 ms on a test link (`CfwTransportBase`, `instant`), once a minute on the phone's and the PC's, and each answer is a message
     * that pumped the next dark line — so the pin reads the shell's own pump (without it each dark line waits for the 5 s tick).
     */
    @Test
    fun anImageCardOpensOnItsTextAndItsPictureLandsALineAFlush_P6d(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            val cards = mapOf("decks/img" to imageCard("img", 0), "decks/img/0" to wm.damage.core.app.Decks.describePicture("img", 0, IMAGE_STRIP),
                "decks/tall" to imageCard("tall", 6), "decks/tall/0" to wm.damage.core.app.Decks.describePicture("tall", 0, IMAGE_STRIP),
                "decks/gone" to imageCard("gone", 0),
                "decks/dark" to imageCard("dark", 0, h = DARK_BAND_STRIP.h), "decks/dark/0" to wm.damage.core.app.Decks.describePicture("dark", 0, DARK_BAND_STRIP))
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            val m = r.shell.menu
            fun pictureLines() = m.bodyOf(m.current()!!, r.shell.layout)!!.let { b ->
                b.lines.subList(m.scroll, m.scroll + b.visible).count { it.art?.image != null } }
            suspend fun open(thread: String, what: String, landed: Boolean = true): Read {
                r.shell.noticeFromRecord(deckNotice(thread))
                r.until(10_000, { "$what: the box with its card${if (landed) " and its picture" else ""}" }) { r.onLoop {
                    val d = r.shell.notifications.current?.deck
                    r.shell.notifications.focused && d != null && (!landed || d.blocks.any { it is Block.Image && it.pixels != null }) } }
                r.calm("$what: the box")
                return r.step(what) { r.gesture(EvenHubMsg.EV_CLICK, "$what: the tap") }
            }
            val first = open("img", "the image card")
            val sizes = first.flushes.map { batchBytes(it) }
            val n = r.sample("in sight") { pictureLines() }
            println("OverlayCachedPaintTest: P6d, an image card (304 x 144) opened from its notice at 480 (measured, simulator): " +
                "first flush ${sizes.first()} B, then ${sizes.size - 1} flushes for its $n lines, all $sizes (${sizes.sum()} B); " +
                "the picture's description ${cards.getValue("decks/img/0").toString().toByteArray().size} B")
            assertTrue(sizes.first() <= 1024, "the card opens on its text: its first flush is ${sizes.first()} B")
            assertTrue(n == 6 && sizes.size >= 1 + n, "its picture lands a line a flush after the text: $n lines, flushes $sizes")
            assertEquals(n, r.sample("landed") { m.landed.size }, "every line of it landed")
            r.assertGlassMatchesBelief("the image card")
            val box = r.sample("the box") { m.rect(r.shell.layout)!! }
            val g = r.sample("the glass") { r.lens(true) }
            val lit = (box.y until box.bottom).sumOf { y -> (box.x until box.right).count { x -> g[x, y] != 0 } }
            val pic = wm.damage.core.windows.feed.Strips.unpack(IMAGE_STRIP)
            val want = (0 until pic.h).sumOf { y -> (0 until pic.w).count { x -> pic[x, y] != 0 } }
            assertTrue(lit >= want, "the picture's ink is on the glass: $lit lit in the box, the picture alone $want")
            r.gesture(EvenHubMsg.EV_CLICK, "closed")

            // P6dF: its middle lines as dark as their held places — each lands with no flush; the last still lands. POP P6e (ruling 3):
            // with no reading of the battery here, as on the phone, whose transport asks for one once a minute (this rig's asks every
            // 60 ms, and each answer is a message that pumped the next dark line): nothing but the pump's own ask lands the dark lines
            // before the idle tick, 5 s, and each such line would wait for one. Read off the loop: a sample posts a message.
            r.sim.batteryPct = 200
            r.shell.noticeFromRecord(deckNotice("dark"))
            r.until(10_000, { "the dark card's box with its card and its picture" }) { r.onLoop {
                val d = r.shell.notifications.current?.deck
                r.shell.notifications.focused && d != null && d.blocks.any { it is Block.Image && it.pixels != null } } }
            r.calm("the dark card's box")
            val n0 = r.all().size
            val t0 = r.vt.millis()
            r.shell.postGesture(EvenHubMsg.EV_CLICK)
            // decided on the evaluation that ended the wait
            r.until(3_000, { "the dark picture's lines waited for another message: not landed ${r.vt.millis() - t0} ms after the tap " +
                "(${r.shell.quiescenceReport()})" }) { r.shell.isQuiescent() }
            val darkMs = r.vt.millis() - t0
            r.calm("the card of a picture dark between its edges")
            val dark = Read(r.all().drop(n0), emptyList())
            r.sim.batteryPct = 87
            println("OverlayCachedPaintTest: P6dF, a card whose picture is dark between its edges at 480 (simulator, the rig's clock — stepped): landed " +
                "$darkMs ms after the tap, flushes ${dark.flushes.map { batchBytes(it) }} — ${dark.shapes()}")
            assertEquals(r.sample("in sight") { pictureLines() }, r.sample("landed") { m.landed.size }, "every line of the dark picture landed")
            r.assertGlassMatchesBelief("the card of a picture dark between its edges (its last line's ink with it)")
            r.gesture(EvenHubMsg.EV_CLICK, "closed")

            // POP P6eF (the review's b6): the pump asks for itself only with nothing in flight. The same picture on a card already up,
            // its pixels arriving while the glasses' answers are held: that ONE message lands the picture's first line, whose flush
            // goes out, and nothing asks for the next — the lines below wait for an answer, as after every landing that sent a flush
            // (without the term the pump asked for itself at once: every dark line landed and the last one's flush went too, ahead
            // of his next notch). The test asks nothing of the loop while it waits; an idle tick there lands one dark line more.
            val held = Block.Image("decks/held/0", 304, DARK_BAND_STRIP.h)
            r.shell.services.runOnShell { r.shell.services.openMenu(DeckSpec("Held", listOf(Block.Text("The van at the gate."), held, Block.Text("Taken from the porch."))), rows) }
            r.calm("the held card, its picture's place")
            val heldPic = r.sample("its picture's lines") { m.bodyOf(m.current()!!, r.shell.layout)!!.let { b -> b.lines.indices.filter { b.lines[it].art?.image != null } } }
            var n1 = -1
            repeat(1_000) { if (n1 < 0) { r.calm("the hold"); n1 = r.sample("the hold") { if (r.shell.cacheWorkInFlight) -1 else { r.link.hold(); r.all().size } } } }
            assertTrue(n1 >= 0, "the hold: cache work was on its way at every try — ${r.shell.quiescenceReport()}")
            r.shell.services.runOnShell { held.pixels = wm.damage.core.windows.feed.Strips.unpack(DARK_BAND_STRIP) }
            delay(400)
            val landedHeld = r.onLoop { m.landed }              // read before this message's own pump
            val heldSent = r.all().drop(n1)
            r.link.release()
            r.calm("the held card, its answers released")
            val heldBody = r.sample("its body") { m.bodyRect(r.shell.layout)!! }
            val landings = bodyFlushes(heldSent, heldBody)
            println("OverlayCachedPaintTest: P6eF, the dark picture's pixels landing with the answers held (measured, simulator): " +
                "${heldSent.size} flushes while held, $landings landing, lines landed $landedHeld of $heldPic — ${heldSent.map(::shape)}")
            assertTrue(landings >= 1 && heldPic.first() in landedHeld, "the shape guard: the pixels' message landed the first line and sent it: " +
                "$landings landing flushes, landed $landedHeld — ${heldSent.map(::shape)}")
            assertTrue(landedHeld.size <= 2 && landings == 1, "a landing that sent a flush asks for no more while it is out: ${landedHeld.size} of " +
                "${heldPic.size} lines landed and $landings landing flushes sent with the answers held ($landedHeld) — ${heldSent.map(::shape)}")
            assertEquals(heldPic.toSet(), r.sample("landed") { m.landed }, "every line of the held card's picture landed once answered")
            r.assertGlassMatchesBelief("the held card, its picture landed")
            r.gesture(EvenHubMsg.EV_CLICK, "closed")

            open("gone", "the card of a picture the PC holds no more", landed = false)
            val gone = r.sample("its place") { (m.current() as DeckSpec).body!!.filterIsInstance<Block.Image>().single() }
            assertEquals(Block.Image.GONE, gone.say)
            assertEquals(6, r.sample("held") { pictureLines() }, "its place is held at its height")
            r.assertGlassMatchesBelief("the card of a picture the PC holds no more")
            r.gesture(EvenHubMsg.EV_CLICK, "closed")

            r.shell.services.runOnShell { rows.height = 352; r.shell.services.requestRender(rows) }; r.calm("352")
            open("tall", "the image card at 352")
            val b = r.sample("the body") { m.bodyOf(m.current()!!, r.shell.layout)!! }
            assertTrue(b.hidden > 0, "the card scrolls at 352: ${b.lines.size} lines, ${b.visible} in sight")
            val (body, pitch) = r.sample("the body") { m.bodyRect(r.shell.layout)!!.let { it to it.h / b.visible } }
            val picLines = b.lines.indices.filter { b.lines[it].art?.image != null }
            val kept = picLines.filter { it in 1 until b.visible }
            assertTrue(kept.isNotEmpty(), "the shape guard: the notch keeps picture lines in sight: $picLines, ${b.visible} in sight")
            val before = r.sample("the glass") { kept.associateWith { glassRows(r, body, body.y + it * pitch, pitch) } }
            val notch = r.step("a notch") { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a line on") }
            val ns = notch.flushes.map { batchBytes(it) }
            println("OverlayCachedPaintTest: P6d, a notch over an image card at 352 (measured, simulator): first flush ${ns.first()} B, " +
                "then ${ns.size - 1} flushes, all $ns (${ns.sum()} B)")
            assertEquals(1, r.sample("moved") { m.scroll }, "a notch is one line")
            assertEquals(picLines.filter { it in 1 until 1 + b.visible }.toSet(), r.sample("landed") { m.landed }, "every picture line in sight is drawn")
            // POP P6e (ruling 4): the kept lines are unchanged on the glass where they moved to — the notch moved them, a copy
            val after = r.sample("the glass after") { kept.associateWith { glassRows(r, body, body.y + (it - 1) * pitch, pitch) } }
            for (i in kept) for (k in 0..1) assertTrue(before.getValue(i)[k].contentEquals(after.getValue(i)[k]),
                "the kept picture line $i is unchanged on the ${if (k == 0) "left" else "right"} lens where the notch moved it")
            r.assertGlassMatchesBelief("the image card, a line on")
            r.gesture(EvenHubMsg.EV_CLICK, "closed")
            f.close()
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ POP P6e: a notch inside a box is a copy and a fill

    /** POP P6e: a card opened from its notice by his tap (the card fetched at the notice's arrival; [pictures]: its pictures too),
     *  as the step that opened it. */
    private suspend fun openFromNotice(r: Rig, thread: String, what: String, pictures: Boolean = false): Read {
        r.shell.noticeFromRecord(deckNotice(thread))
        r.until(10_000, { "$what: the box with its card" }) { r.onLoop {
            val d = r.shell.notifications.current?.deck
            r.shell.notifications.focused && d != null && (!pictures || d.blocks.filterIsInstance<Block.Image>().all { it.pixels != null }) } }
        r.calm("$what: the box")
        return r.step(what) { r.gesture(EvenHubMsg.EV_CLICK, "$what: the tap") }
    }

    /** POP P6d's line chart card with twelve figures after it: it scrolls at 352 and 480, and a notch moves its plot a line. */
    private fun chartLong(): JsonObject = CHART_CARDS.getValue("line").let { c ->
        val doc = c["document"] as JsonObject
        val more = (1..12).map { kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"k$it","kind":"kv","key":"Gate $it","value":"$it min"}""") }
        JsonObject(c + ("document" to JsonObject(doc + ("blocks" to kotlinx.serialization.json.JsonArray((doc["blocks"] as kotlinx.serialization.json.JsonArray) + more)))))
    }

    /** POP P6e: a card holding a 304 x 192 photograph-like picture ([PHOTO_STRIP]) at `decks/<id>/0` between two paragraphs, and
     *  sixteen figures — enough that it scrolls past the picture at 480. */
    private fun photoCard(id: String): JsonObject {
        fun para(b: String, t: String) = """{"id":"$b","kind":"para","spans":[{"text":"$t","marks":[]}]}"""
        val blocks = listOf(para("b0", "The van at the gate this morning."), """{"id":"b1","kind":"image","ref":"decks/$id/0","w":304,"h":192}""",
            para("b2", "Taken from the porch.")) + (1..16).map { """{"id":"k$it","kind":"kv","key":"Gate $it","value":"$it min"}""" }
        return kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"$id","thread":"$id","title":"Tonight's build","kind":"notice","state":"RAISED",
            "document":{"kind":"deck","id":"$id","extractor":"deck","blocks":[${blocks.joinToString(",")}]}}""") as JsonObject
    }

    /** POP P6e: the cards of the measure and the pins — text, chart and photograph at each height asked. */
    private fun p6eCards(heights: List<Int>): Map<String, JsonObject> = heights.flatMap { h -> listOf("decks/t$h" to longCard("t$h"),
        "decks/c$h" to chartLong(), "decks/p$h" to photoCard("p$h"), "decks/p$h/0" to wm.damage.core.app.Decks.describePicture("p$h", 0, PHOTO_STRIP)) }.toMap()

    /** POP P6e: every op of [flushes] that sends pixels or a draw over the nominal rows [y0, y1) of [body] (its x widened by the
     *  largest disparity): a line there sent again. POP P6eF (the review's b3): every op that writes pixels — a keyframe as the
     *  whole panel, a LUT and a lens pair of copies by their rects, any copy but the notch's own ([own]) by where it writes. */
    private fun sentOver(flushes: List<FlushRequest>, body: Rect, y0: Int, y1: Int, own: DisplayOp.Copy? = null): List<String> {
        if (y1 <= y0) return emptyList()
        val zone = Rect(body.x - 16, y0, body.w + 32, y1 - y0)
        return flushes.flatMap { f -> f.ops.filter { op ->
            val rs = when (op) {
                is DisplayOp.Delta -> listOf(op.box)
                is DisplayOp.StereoPair -> listOf(op.left, op.right)
                is DisplayOp.DrawText -> listOf(Rect(op.x, op.y, 1, 1))
                is DisplayOp.DrawText2 -> listOf(Rect(op.xL, op.y, 1, 1), Rect(op.xR, op.y, 1, 1))
                is DisplayOp.DrawImage -> listOf(Rect(op.x, op.y, 1, 1))
                is DisplayOp.DrawImage2 -> listOf(Rect(op.xL, op.y, op.w, op.h), Rect(op.xR, op.y, op.w, op.h))
                is DisplayOp.Fill -> listOf(op.left, op.right)
                is DisplayOp.Keyframe -> listOf(Rect(0, 0, 640, 480))
                is DisplayOp.Lut -> listOf(op.left, op.right)
                is DisplayOp.CopyPair -> listOf(op.dstL, op.dstR)
                is DisplayOp.Copy -> if (op === own) emptyList() else listOf(op.dst.translate(-op.disparity, 0), op.dst.translate(op.disparity, 0))
                else -> emptyList()
            }
            rs.any { it.overlaps(zone) }
        }.map { shape(FlushRequest(listOf(it), 0, f.label)) } }
    }

    /** POP P6e: how many of [flushes] send anything inside [body] — a picture line landing each. */
    private fun bodyFlushes(flushes: List<FlushRequest>, body: Rect): Int = flushes.count { sentOver(listOf(it), body, body.y, body.bottom).isNotEmpty() }

    /** POP P6e: the glass's rows [y, y + h) across [body], left lens then right. Read inside a sample. */
    private fun glassRows(r: Rig, body: Rect, y: Int, h: Int): List<IntArray> = listOf(true, false).map { left ->
        val g = r.lens(left)
        IntArray(body.w * h) { i -> g[body.x + i % body.w, y + i / body.w] }
    }

    /** POP P6e: the open box's body as a notch reads it. */
    private class At(val body: Rect, val scroll: Int, val visible: Int, val hidden: Int, val pitch: Int)
    private suspend fun bodyAt(r: Rig, what: String): At = r.sample(what) { val m = r.shell.menu; val b = m.bodyOf(m.current()!!, r.shell.layout)!!
        val body = m.bodyRect(r.shell.layout)!!; At(body, m.scroll, b.visible, b.hidden, body.h / b.visible) }

    /** POP P6e (rulings 2, 4): one notch of the open box's body, [delta] a line — its first flush ONE copy inside the body's rect, nothing
     *  sent over the lines it kept, the glass the truth on both lenses (P7w: shared with the width's pins). */
    private suspend fun notchInside(r: Rig, what: String, delta: Int): Read {
        val m = r.shell.menu
        val a = bodyAt(r, "$what: before")
        val x = r.step(what) { r.gesture(if (delta > 0) EvenHubMsg.EV_SCROLL_BOTTOM else EvenHubMsg.EV_SCROLL_TOP, what) }
        assertEquals(a.scroll + delta, r.sample("$what: moved") { m.scroll }, "$what: a notch is one line")
        val copies = x.flushes.first().ops.filterIsInstance<DisplayOp.Copy>()
        assertEquals(1, copies.size, "$what: the notch's first flush moves the body in one copy: ${x.shapes()}")
        assertTrue(a.body.contains(copies[0].src) && a.body.contains(copies[0].dst), "$what: the copy ${copies[0]} lies inside the body ${a.body}")
        val (k0, k1) = if (delta > 0) a.body.y to a.body.bottom - a.pitch else a.body.y + a.pitch to a.body.bottom
        assertEquals(emptyList(), sentOver(x.flushes, a.body, k0, k1, copies[0]), "$what: nothing is sent over the ${a.visible - 1} lines it kept: ${x.shapes()}")
        r.assertGlassIsTruth(what)
        return x
    }

    /**
     * POP P6e (rulings 2, 4): a notch inside a box whose body pans is a copy and a fill — at each of the four heights a long card from
     * Claude notched a line down and a line up: its first flush carries ONE copy inside the body's rect, nothing over the lines it
     * kept, the line that entered, and at most [TEXT_NOTCH] bytes; the glass equals belief and the truth on both lenses (the card on
     * its own Depth, 4, inside the content's 8, at every height — POP P6eF, the review's b2: the box at a disparity of its own, each
     * lens's copy the body's rect at that lens's offset). A notch at the body's end sends nothing. POP P6eF (the review's b1): at 352
     * five notches while the answers are held — three fill the window, two are assembled in one frame — leave the glass the truth
     * and no draw twice. At 352 and 480 the same pins for a confirm's body, a deck and a chart card.
     */
    @Test
    fun aNotchInsideABoxIsACopyAndAFillAtEveryHeight_P6e(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openConfirm(confirm(longBody), w) {} } }
            r.shell.register(rows)
            r.up()
            val cards = p6eCards(listOf(288, 352, 416, 480))
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            val m = r.shell.menu
            suspend fun at(what: String) = bodyAt(r, what)
            suspend fun notch(what: String, delta: Int) = notchInside(r, what, delta)
            for (h in listOf(288, 352, 416, 480)) {
                r.shell.services.runOnShell { rows.height = h; r.shell.services.requestRender(rows) }; r.calm("$h")
                r.shell.updateSettings { it.copy(appStyles = mapOf(wm.damage.core.shell.SettingsCore.CLAUDE to
                    wm.damage.core.shell.ShellSettings.AppStyle(depth = 4))) }
                openFromNotice(r, "t$h", "the long card at $h")
                val planes = r.sample("planes") { r.shell.planesForTest().joinToString { p -> "${p.rect}@${p.disparity}" } }
                val box = r.sample("the box") { m.rect(r.shell.layout)!! }
                println("OverlayCachedPaintTest: P6e, the long card at $h: its box $box, the planes $planes")
                assertEquals(4, r.sample("its plane") { r.shell.planesForTest().last { it.rect == box }.disparity },
                    "the shape guard: at $h the card is on its own Depth: $planes")
                val down = notch("a notch down the long card at $h", 1)
                println("OverlayCachedPaintTest: P6e, a text card's notch at $h (measured, simulator): ${price(down)}")
                assertTrue(batchBytes(down.flushes.first()) <= TEXT_NOTCH, "a text card's notch at $h: its first flush at most $TEXT_NOTCH B: ${price(down)}")
                notch("a notch back up the long card at $h", -1)
                if (h == 352) {
                    val frame = r.inOneFrame("five notches down the long card at 352, the answers held", inFlight = 3,
                        { repeat(3) { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) } }, { repeat(2) { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) } })
                    println("OverlayCachedPaintTest: P6eF, five notches of the long card with the window full at 352 (measured, simulator): ${price(frame)} — ${frame.shapes()}")
                    assertEquals(5, r.sample("five on") { m.scroll }, "five notches, five lines")
                    assertTrue(frame.groups.all { it.repeats().isEmpty() }, "no draw twice: ${frame.groups.map { it.repeats() }.filter { it.isNotEmpty() }} in ${frame.shapes()}")
                    assertTrue(frame.noFailedProof(), "no proof refused: ${frame.misses} ${frame.shapes()}")
                    r.assertGlassIsTruth("five notches of the long card in flight at 352")
                }
                val end = at("the end")
                repeat(end.hidden - end.scroll) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "down the card at $h") }
                assertEquals(end.hidden, r.sample("at its end") { m.scroll })
                val still = r.step("a notch at the body's end at $h") { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "past the end") }
                assertEquals(0, still.flushes.sumOf { it.ops.size }, "a notch at the body's end at $h sends nothing: ${still.shapes()}")
                r.assertGlassIsTruth("the long card's end at $h")
                r.gesture(EvenHubMsg.EV_CLICK, "closed")
                if (h != 352 && h != 480) continue
                r.gesture(EvenHubMsg.EV_CLICK, "the confirm")
                assertTrue(r.sample("a confirm") { m.current() is wm.damage.core.shell.ConfirmSpec }, "the confirm is open")
                r.gesture(EvenHubMsg.EV_SCROLL_TOP, "from Cancel to the body's last line")
                notch("a notch up a confirm's body at $h", -1)
                r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "closed")
                r.shell.services.runOnShell { r.shell.services.openMenu(DeckSpec("Stats", figures(30)), rows) }; r.calm("a deck at $h")
                notch("a notch down a deck at $h", 1)
                r.gesture(EvenHubMsg.EV_CLICK, "closed")
                openFromNotice(r, "c$h", "the line chart's card at $h")
                notch("a notch down a chart card at $h", 1)
                r.gesture(EvenHubMsg.EV_CLICK, "closed")
            }
            f.close()
        } finally { r.close() }
    }

    /** POP P6e: a text card's notch, its first flush at most — measured on the simulator at 140–167 B at the four heights, where the
     *  whole body went again before the copy (454 B at 352, 673 B at 480; `POP-P6e-built.md`). */
    private val TEXT_NOTCH = 240

    // ------------------------------------------------------------------ POP P7c: an odd ink; the cursor row at a box's open

    /** POP P7c: `POPOVER.md` §3.9's bound for a notch inside a box (a body's line, a cursor's row). */
    private val P7C_NOTCH = 500

    /** POP P7c: the core rig's face with an odd ink over the box's 24-px floor — every face inks 25 (20 + 5), as Clear Sans 17 does on
     *  the desktop's rasterizer (measured, `POP-P7c-built.md`); the rigs' 16 never let a row's record reach the next row. */
    private class OddInk : TextRasterizer by Contract2Test.KernText() {
        override fun metrics(font: FontSpec) = wm.damage.core.text.FontMetrics(20, 5, 25)
    }

    /**
     * POP P7c (item 1; `CLAUDE.md`: a band is sized from the face's MEASURED ink): a box's row pitch is never under its face's ink. With
     * the pitch rounded DOWN a row's record (`ascent + descent`, 25 here) reached one px into the next row's, the cached rect's growth
     * climbed a row a pass and gave up ("growing"), and the rows went as pixels — a menu's cursor 607 B, a notice's rows 732 B, a long
     * deck's entering line 1,135 B on the desktop (`POP-P7G-built.md`). On a face that inks 25: a notice's cursor over its rows; then at 288 and 480 a menu's cursor
     * notch, and (item 4, the pin P6e left out) a notch inside a long card at the DEFAULT Claude Depth — the card on plane 0 — its
     * entering line as draws. None grows, each first flush is under its bound, the glass is the truth.
     */
    @Test
    fun aRowsRecordStaysInsideItsPitchSoANotchGoesAsDraws_P7c(): Unit = virtualTest {
        val r = rig(base = OddInk())
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            val cards = p6eCards(listOf(288, 480)) + listOf(288, 480).associate { "decks/t$it" to variedCard("t$it") }
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            val m = r.shell.menu
            fun grew(x: Read) = x.misses.filter { "growing" in it }
            r.shell.postNotice(Notifications.Notice("DAMAGE · bastion", "rows", "Grey tank nearly full, empty it at the next dump station on the road north before the weekend", "14:32",
                gatedBy = "Bastion", actions = listOf(Notifications.HostAction("ack", "Acknowledge", "grey_full/3"))))
            r.until(10_000, { "the box with rows takes focus" }) { r.onLoop { r.shell.notifications.focused } }
            r.calm("the box with rows")
            val row = r.step("a notice's cursor") { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a row down") }
            println("OverlayCachedPaintTest: P7c, a notice's cursor over its rows, a face inking 25 (measured, simulator): ${price(row)} misses ${row.misses}")
            assertEquals(emptyList(), grew(row), "a notice's cursor: no cached rect grows a row a pass: ${row.shapes()}")
            assertTrue(batchBytes(row.flushes.first()) <= P7C_NOTCH, "a notice's cursor: its first flush at most $P7C_NOTCH B: ${price(row)}")
            r.assertGlassIsTruth("a notice's cursor")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "the box dismissed")
            r.until(10_000, { "the box with rows dismissed" }) { r.onLoop { !r.shell.notifications.active } }
            r.calm("no box")
            for (h in listOf(288, 480)) {
                r.shell.services.runOnShell { rows.height = h; r.shell.services.requestRender(rows) }; r.calm("$h")
                r.shell.services.runOnShell { r.shell.services.openMenu(menuSpec("Track"), rows) }; r.calm("the menu at $h")
                val cursor = r.step("a menu's cursor at $h") { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a row down") }
                println("OverlayCachedPaintTest: P7c, a menu's cursor at $h, a face inking 25 (measured, simulator): ${price(cursor)} misses ${cursor.misses}")
                assertEquals(1, r.sample("moved") { m.selected() }, "the cursor moved a row")
                assertEquals(emptyList(), grew(cursor), "a menu's cursor at $h: no cached rect grows a row a pass: ${cursor.shapes()}")
                assertTrue(batchBytes(cursor.flushes.first()) <= P7C_NOTCH, "a menu's cursor at $h: its first flush at most $P7C_NOTCH B: ${price(cursor)}")
                r.assertGlassIsTruth("a menu's cursor at $h")
                r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "the menu closed")
                openFromNotice(r, "t$h", "the long card at $h")
                val box = r.sample("the box") { m.rect(r.shell.layout)!! }
                assertEquals(0, r.sample("its plane") { r.shell.planesForTest().last { it.rect == box }.disparity }, "the shape guard: at the default Claude Depth the card is on plane 0")
                val a = bodyAt(r, "the long card at $h")
                val down = notchInside(r, "a notch down the long card at $h", 1)
                println("OverlayCachedPaintTest: P7c, a long card's notch at $h at the default Claude Depth (measured, simulator): ${price(down)} misses ${down.misses}")
                assertEquals(emptyList(), grew(down), "a notch in the long card at $h: no cached rect grows a row a pass: ${down.shapes()}")
                val entering = a.body.bottom - a.pitch
                assertTrue(down.flushes.first().ops.any { it is DisplayOp.DrawText2 && it.y >= entering && it.y < a.body.bottom },
                    "a notch in the long card at $h: the line that enters ($entering..${a.body.bottom}) goes as draws: ${down.shapes()}")
                assertTrue(batchBytes(down.flushes.first()) <= TEXT_NOTCH, "a notch in the long card at $h: its first flush at most $TEXT_NOTCH B: ${price(down)}")
                r.gesture(EvenHubMsg.EV_CLICK, "the card closed")
            }
            f.close()
        } finally { r.close() }
    }

    /** POP P7c: a long card whose lines differ by more than a digit (the [Canvas] note: lines that differ by a digit let "no move"
     *  out-vote the notch's one-line copy in the detector) — one line an item, seven tails in turn. */
    private fun variedCard(id: String): JsonObject {
        fun span(t: String) = "[{\"text\":\"$t\",\"marks\":[]}]"
        val blocks = (1..28).map { "{\"id\":\"b$it\",\"kind\":\"item\",\"level\":1,\"spans\":${span("Step $it, " + Canvas.TAILS[it % Canvas.TAILS.size])}}" }
        return kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"$id","thread":"$id","title":"A long card","kind":"notice","state":"RAISED",
            "document":{"kind":"deck","id":"$id","extractor":"deck","blocks":[${blocks.joinToString(",")}]}}""") as JsonObject
    }

    /** The close's first flush in [aCardClosedOverItsAskFailsNoContentRectsProof_P7d] by height, measured on the simulator with
     *  the growth not stopped at a nearer plane (each content rect then failed its proof and went as its pixels). */
    private val CLOSE_OVER_ASK = mapOf(288 to 1_054, 352 to 1_077, 416 to 1_096, 480 to 1_136)

    /**
     * A card closed over the ask it came from, on a face that inks 25 at Global Depth 8 (the check's case `card-ask`): at the dim's
     * lift the content's cached rects meet the returning ask's records, whose boxes reach into the cursor row's band, one notch
     * nearer. A cached rect's growth stops at a nearer plane's lens boxes (`Compositor.grow`), so at each of the four heights only
     * the ask's own box (a planned rect whose lens box runs under the band) fails its proof as `two-planes`; the close's first flush
     * costs no more than it did when the content's rects grew there and went as pixels ([CLOSE_OVER_ASK]: a box the rule stopped is
     * priced); the glass is the truth. Each close is printed with its rects and misses.
     */
    @Test
    fun aCardClosedOverItsAskFailsNoContentRectsProof_P7d(): Unit = virtualTest {
        val r = rig(base = OddInk())
        try {
            r.shell.graceByHand = true
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            r.shell.updateSettings { it.copy(depth = 8) }
            val heights = listOf(288, 352, 416, 480)
            val cards = heights.associate { "decks/c$it" to longCard("c$it") }
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            val m = r.shell.menu
            val first = HashMap<Int, Int>()
            for (h in heights) {
                r.shell.services.runOnShell { rows.height = h; r.shell.services.requestRender(rows) }; r.calm("$h")
                r.shell.noticeFromRecord(askNotice("c$h"))
                r.until(10_000, { "the ask at $h with its card" }) { r.onLoop { r.shell.notifications.current?.deck != null } }
                graceToFocus(r, "the ask at $h")
                r.gesture(EvenHubMsg.EV_CLICK, "its card row at $h")
                assertTrue(r.sample("the card") { r.shell.menuIsOpen && m.current() is DeckSpec }, "the card opened over its ask at $h")
                val close = r.step("the card closed over its ask at $h") { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "the card dismissed at $h") }
                assertTrue(r.sample("the ask back") { !r.shell.menuIsOpen && r.shell.notifications.active }, "the ask is up again at $h")
                println("OverlayCachedPaintTest: P7d, a card closed over its ask at $h, a face inking 25 (measured, simulator): ${price(close)} " +
                    "misses ${close.misses} — ${close.shapes()}")
                first[h] = batchBytes(close.flushes.first())
                val twoPlanes = close.misses.sumOf { m -> Regex("two-planes=(\\d+)").find(m)?.groupValues?.get(1)?.toInt() ?: 0 }
                assertEquals(1, twoPlanes, "at $h only the ask's own box fails its proof as two-planes: ${close.misses} ${close.shapes()}")
                r.assertGlassIsTruth("the card closed over its ask at $h")
                graceToFocus(r, "the ask again at $h"); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "the ask dismissed at $h")
                assertTrue(!r.sample("gone") { r.shell.notifications.active || r.shell.menuIsOpen }, "the ask is dismissed at $h")
            }
            for (h in heights) assertTrue(first.getValue(h) <= CLOSE_OVER_ASK.getValue(h),
                "at $h the close's first flush costs no more than with the content's rects as pixels (${CLOSE_OVER_ASK.getValue(h)} B): $first")
            f.close()
        } finally { r.close() }
    }

    /** POP P6eF: the bytes to scroll a card a line at a time until its 304 x 192 picture has left sight, at most — measured on the
     *  simulator at 973–1,093 B (352) and 950 B (480), 117,098 / 118,713 B before P6e (`POP-P6e-built.md`); a picture line sent again
     *  is 3.1–3.3 KB. */
    private val PAST_PICTURE = 2_048

    /**
     * POP P6e (rulings 1, 2, 4): a card scrolled a line at a time past a 304 x 192 picture and back up, at 352 and 480. Each notch's
     * first flush is a copy; nothing is sent over a picture line it kept, and each kept line is unchanged on the glass where it moved
     * to (both lenses); a picture line that enters lands once, in one flush after the notch's; every picture line in sight is drawn;
     * the glass is the truth at every settle. POP P6eF (the review's b7): scrolling past the whole picture costs at most [PAST_PICTURE]
     * bytes; (the review's b1) at 352 five notches while the answers are held — three fill the window, two are assembled in one
     * frame — leave the glass the truth, every picture line in sight drawn and no draw twice.
     */
    @Test
    fun aNotchOverAPictureKeepsItsLinesAndOnlyTheLineThatEntersLands_P6e(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            val cards = p6eCards(listOf(352, 480))
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            val m = r.shell.menu
            class At(val body: Rect, val scroll: Int, val visible: Int, val pitch: Int, val pic: IntRange, val landed: Set<Int>)
            suspend fun at(what: String) = r.sample(what) { val b = m.bodyOf(m.current()!!, r.shell.layout)!!; val body = m.bodyRect(r.shell.layout)!!
                val pic = b.lines.indices.filter { b.lines[it].art?.image != null }
                At(body, m.scroll, b.visible, body.h / b.visible, pic.first()..pic.last(), m.landed) }
            for (h in listOf(352, 480)) {
                r.shell.services.runOnShell { rows.height = h; r.shell.services.requestRender(rows) }; r.calm("$h")
                openFromNotice(r, "p$h", "the photograph's card at $h", pictures = true)
                val a0 = at("open")
                assertTrue(a0.pic.first < a0.visible, "the shape guard: the picture is in sight at the open")
                assertEquals(a0.pic.filter { it < a0.visible }.toSet(), a0.landed, "at $h every picture line in sight landed at the open")
                suspend fun notch(delta: Int): Int {
                    val a = at("before")
                    val what = "a notch ${if (delta > 0) "down" else "up"} from line ${a.scroll} at $h"
                    val sight = a.scroll until a.scroll + a.visible
                    val next = a.scroll + delta until a.scroll + delta + a.visible
                    val kept = a.pic.filter { it in sight && it in next }
                    val before = r.sample("$what: the glass") { kept.associateWith { i -> glassRows(r, a.body, a.body.y + (i - a.scroll) * a.pitch, a.pitch) } }
                    val x = r.step(what) { r.gesture(if (delta > 0) EvenHubMsg.EV_SCROLL_BOTTOM else EvenHubMsg.EV_SCROLL_TOP, what) }
                    val b = at("$what: after")
                    assertEquals(a.scroll + delta, b.scroll, "$what: one line")
                    val entering = b.pic.filter { it in next && it !in sight }
                    val own = x.flushes.first().ops.filterIsInstance<DisplayOp.Copy>().firstOrNull()
                    assertTrue(own != null, "$what: the notch's first flush is a copy: ${x.shapes()}")
                    for (i in kept) { val y = a.body.y + (i - b.scroll) * a.pitch
                        assertEquals(emptyList(), sentOver(x.flushes, a.body, y, y + a.pitch, own), "$what: nothing is sent over the kept picture line $i: ${x.shapes()}") }
                    assertEquals(entering.size, bodyFlushes(x.flushes.drop(1), a.body), "$what: the entering picture lines $entering land once each, after the notch's flush: ${x.shapes()}")
                    assertEquals(b.pic.filter { it in next }.toSet(), b.landed, "$what: every picture line in sight is drawn")
                    r.assertGlassIsTruth(what)
                    val glass = r.sample("$what: the glass after") { kept.associateWith { i -> glassRows(r, a.body, a.body.y + (i - b.scroll) * a.pitch, a.pitch) } }
                    for (i in kept) for (k in 0..1) assertTrue(before.getValue(i)[k].contentEquals(glass.getValue(i)[k]),
                        "$what: the kept picture line $i is unchanged on the ${if (k == 0) "left" else "right"} lens where it moved to")
                    return x.flushes.sumOf(::batchBytes)
                }
                var past = 0; var n = 0
                while (at("down").scroll <= a0.pic.last) { past += notch(1); n++ }
                println("OverlayCachedPaintTest: P6e, a card scrolled past a 304 x 192 picture at $h (measured, simulator): $n notches, $past B in all")
                assertTrue(past <= PAST_PICTURE, "at $h the card scrolls past its picture in $n notches and at most $PAST_PICTURE B: $past B")
                while (at("up").scroll > 0) notch(-1)
                if (h == 352) {
                    val frame = r.inOneFrame("five notches down the photograph's card at 352, the answers held", inFlight = 3,
                        { repeat(3) { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) } }, { repeat(2) { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) } })
                    println("OverlayCachedPaintTest: P6eF, five notches of the photograph's card with the window full at 352 (measured, simulator): ${price(frame)} — ${frame.shapes()}")
                    val b = at("five on")
                    assertEquals(5, b.scroll, "five notches, five lines")
                    assertEquals(b.pic.filter { it in b.scroll until b.scroll + b.visible }.toSet(), b.landed, "every picture line in sight is drawn")
                    assertTrue(frame.groups.all { it.repeats().isEmpty() }, "no draw twice: ${frame.groups.map { it.repeats() }.filter { it.isNotEmpty() }} in ${frame.shapes()}")
                    assertTrue(frame.noFailedProof(), "no proof refused: ${frame.misses} ${frame.shapes()}")
                    r.assertGlassIsTruth("five notches of the photograph's card in flight at 352")
                }
                r.gesture(EvenHubMsg.EV_CLICK, "closed")
            }
            f.close()
        } finally { r.close() }
    }

    /**
     * POP P6e (ruling 1; the review's 1b): two pictures in sight whose pixels come second-first — the second's lines land, then the
     * first's land a line a flush and nothing is sent over the second's (a count from the top drew the first whole and blanked a line
     * of the second); every picture line in sight drawn, the second unchanged on the glass, the glass the truth.
     */
    @Test
    fun twoPicturesWhosePixelsComeSecondFirstLandEachLineOnce_P6e(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            val one = Block.Image("decks/two/0", 304, 48)
            val two = Block.Image("decks/two/1", 304, 48)
            r.shell.services.runOnShell { r.shell.services.openMenu(DeckSpec("Two pictures", listOf(Block.Text("The first."), one,
                Block.Text("The second."), two, Block.Text("The end."))), rows) }
            r.calm("the card, no pixels yet")
            val m = r.shell.menu
            val (body, pitch, idx) = r.sample("its lines") { val b = m.bodyOf(m.current()!!, r.shell.layout)!!; val body = m.bodyRect(r.shell.layout)!!
                Triple(body, body.h / b.visible, b.lines.indices.filter { b.lines[it].art?.image != null }.groupBy { b.lines[it].art!!.image === one }) }
            val ones = idx.getValue(true); val twos = idx.getValue(false)
            assertTrue(r.sample("in sight") { m.bodyOf(m.current()!!, r.shell.layout)!!.visible } > twos.last(), "the shape guard: both pictures in sight")
            r.step("the second's pixels") { r.shell.services.runOnShell { two.pixels = wm.damage.core.windows.feed.Strips.unpack(photoStrip(304, 48, 7)) } }
            assertEquals(twos.toSet(), r.sample("landed") { m.landed }, "the second's lines landed")
            val second = r.sample("the second on the glass") { glassRows(r, body, body.y + twos.first() * pitch, twos.size * pitch) }
            val first = r.step("the first's pixels") { r.shell.services.runOnShell { one.pixels = wm.damage.core.windows.feed.Strips.unpack(photoStrip(304, 48, 3)) } }
            assertEquals(emptyList(), sentOver(first.flushes, body, body.y + twos.first() * pitch, body.y + (twos.last() + 1) * pitch),
                "nothing is sent over the second picture's lines when the first's pixels come: ${first.shapes()}")
            assertEquals(ones.size, bodyFlushes(first.flushes, body), "the first picture lands a line a flush: ${first.shapes()}")
            assertEquals((ones + twos).toSet(), r.sample("landed") { m.landed }, "every picture line in sight is drawn")
            r.assertGlassIsTruth("both pictures")
            val after = r.sample("the second on the glass") { glassRows(r, body, body.y + twos.first() * pitch, twos.size * pitch) }
            for (k in 0..1) assertTrue(second[k].contentEquals(after[k]), "the second picture is unchanged on the ${if (k == 0) "left" else "right"} lens")
            // POP P6eF (ruling L): closed and opened again, the card opens on its text and its pictures land a line a flush — the set
            // comes up empty from the card's new wrap (the one clear it has: an open and a close drop the wrap)
            r.gesture(EvenHubMsg.EV_CLICK, "closed")
            val again = r.step("opened again") { r.shell.services.runOnShell { r.shell.services.openMenu(DeckSpec("Two pictures", listOf(Block.Text("The first."), one,
                Block.Text("The second."), two, Block.Text("The end."))), rows) } }
            println("OverlayCachedPaintTest: P6eF, the two pictures' card opened again (measured, simulator): ${price(again)} — ${again.shapes()}")
            assertEquals(ones.size + twos.size, bodyFlushes(again.flushes.drop(1), body), "opened again, its pictures land a line a flush after its own flush: ${again.shapes()}")
            assertEquals((ones + twos).toSet(), r.sample("landed") { m.landed }, "every picture line in sight is drawn again")
            r.assertGlassIsTruth("both pictures, opened again")
        } finally { r.close() }
    }

    /**
     * POP P6eF (ruling A; the review's a1): a notch in a picture card with a box beneath it, at a Depth other than 0 — the region
     * beneath cuts the card's body into pieces that all resolve to the card's own plane — is a copy and a fill. At each of the four
     * heights: a card opened from an ask's card row at Global Depth 8 (the card at 0, the ask beneath at 4), and a card opened from
     * Files while a notice is on screen, at Global Depth 8 and the card's Depth 4 (the card at 4, the notice beneath at 8). The
     * notch's first flush moves the body in ONE copy at the card's plane, nothing is sent over a kept picture line, the first flush
     * is at most [UNDER_BOX_NOTCH] bytes, and the glass is the truth on both lenses. Each case is measured at every height before the
     * pins are read, so the tree without the cure prints all eight.
     */
    @Test
    fun aNotchInACardOverABoxBeneathItIsACopyAtEveryHeight_P6eF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            r.shell.updateSettings { it.copy(depth = 8) }
            val heights = listOf(288, 352, 416, 480)
            val cards = heights.flatMap { h -> listOf("a$h", "f$h").flatMap { id -> listOf("decks/$id" to photoCard(id),
                "decks/$id/0" to wm.damage.core.app.Decks.describePicture(id, 0, PHOTO_STRIP)) } }.toMap()
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            val m = r.shell.menu
            class At(val body: Rect, val pitch: Int, val scroll: Int, val visible: Int, val pic: List<Int>, val plane: Int, val beneath: Compositor.PlaneRegion?, val landed: Set<Int>)
            suspend fun at(what: String) = r.sample(what) {
                val b = m.bodyOf(m.current()!!, r.shell.layout)!!; val body = m.bodyRect(r.shell.layout)!!; val box = m.rect(r.shell.layout)!!
                val planes = r.shell.planesForTest()
                At(body, body.h / b.visible, m.scroll, b.visible, b.lines.indices.filter { b.lines[it].art?.image != null },
                    planes.last { it.rect == box }.disparity, r.shell.noticePlaneForTest()?.let { n -> planes.single { it.rect == n } }, m.landed)
            }
            class Case(val what: String, val bytes: Int, val copies: List<DisplayOp.Copy>, val body: Rect, val plane: Int, val over: List<String>, val shapes: String)
            val cases = ArrayList<Case>()
            suspend fun notch(what: String) {
                val a = at("$what: before")
                val under = a.beneath
                assertTrue(under != null && under.rect.overlaps(a.body) && !under.rect.contains(a.body) && under.disparity != a.plane,
                    "$what: the shape guard: the box beneath (${under?.rect}@${under?.disparity}) cuts the body ${a.body} at a disparity not the card's (${a.plane})")
                val kept = a.pic.filter { it in a.scroll + 1 until a.scroll + a.visible }
                assertTrue(kept.isNotEmpty() && a.landed == a.pic.filter { it in a.scroll until a.scroll + a.visible }.toSet(),
                    "$what: the shape guard: its picture landed (${a.landed} of ${a.pic}) and the notch keeps picture lines (${a.visible} in sight)")
                val x = r.step(what) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, what) }
                assertEquals(a.scroll + 1, r.sample("$what: moved") { m.scroll }, "$what: a notch is one line")
                val first = x.flushes.first()
                val copies = first.ops.filterIsInstance<DisplayOp.Copy>()
                val over = kept.flatMap { i -> val y = a.body.y + (i - a.scroll - 1) * a.pitch; sentOver(x.flushes, a.body, y, y + a.pitch, copies.singleOrNull()) }
                println("OverlayCachedPaintTest: P6eF, $what (measured, simulator): the card @${a.plane}, beneath ${under?.rect}@${under?.disparity}, " +
                    "first flush ${batchBytes(first)} B, all ${price(x)} — ${x.shapes()}")
                cases += Case(what, batchBytes(first), copies, a.body, a.plane, over, x.shapes().toString())
                r.assertGlassIsTruth(what)
                val b = at("$what: after")
                assertEquals(b.pic.filter { it in b.scroll until b.scroll + b.visible }.toSet(), b.landed, "$what: every picture line in sight is drawn")
            }
            for (h in heights) {
                r.shell.services.runOnShell { rows.height = h; r.shell.services.requestRender(rows) }; r.calm("$h")
                // the ask's card row: the card at the Claude Depth's default, 0, the ask beneath it one step back, 4
                r.shell.updateSettings { it.copy(appStyles = emptyMap()) }
                r.shell.noticeFromRecord(askNotice("a$h"))
                r.until(10_000, { "the ask at $h with its card and its picture" }) { r.onLoop {
                    val d = r.shell.notifications.current?.deck
                    d != null && d.blocks.filterIsInstance<Block.Image>().all { it.pixels != null } } }
                graceToFocus(r, "the ask at $h")
                r.gesture(EvenHubMsg.EV_CLICK, "its card row at $h")
                assertTrue(r.sample("the card") { r.shell.menuIsOpen && m.current() is DeckSpec }, "the card opened over its ask at $h")
                notch("a notch in the card over its ask at $h")
                r.gesture(EvenHubMsg.EV_CLICK, "the card closed, the ask up again at $h")
                graceToFocus(r, "the ask again at $h"); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "the ask dismissed at $h")
                assertTrue(!r.sample("gone") { r.shell.notifications.active || r.shell.menuIsOpen }, "the ask is dismissed at $h")
                // Files' open while a notice is on screen (before its grace ends): the card on its Depth 4, the notice beneath at 8
                r.shell.updateSettings { it.copy(appStyles = mapOf(wm.damage.core.shell.SettingsCore.CLAUDE to wm.damage.core.shell.ShellSettings.AppStyle(depth = 4))) }
                r.step("a notice at $h") { r.shell.postNotice(longNotice("n$h")) }
                assertTrue(r.sample("the notice") { r.shell.notifications.active && !r.shell.notifications.focused }, "a notice on screen, in its grace, at $h")
                r.shell.services.runOnShell { r.shell.services.openCard("decks/f$h", rows) { error("a card is no text") } }
                r.until(10_000, { "the card from Files at $h" }) { r.onLoop { r.shell.menuIsOpen && m.current() is DeckSpec } }
                r.calm("the card from Files at $h")
                notch("a notch in the card from Files over a notice at $h")
                r.gesture(EvenHubMsg.EV_CLICK, "the card closed, the notice up again at $h")
                graceToFocus(r, "the notice again at $h"); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "the notice dismissed at $h")
                assertTrue(!r.sample("gone") { r.shell.notifications.active || r.shell.menuIsOpen }, "the notice is dismissed at $h")
            }
            for (c in cases) {
                assertEquals(listOf(c.plane), c.copies.map { it.disparity }, "${c.what}: the notch's first flush moves the body in one copy at the card's plane: ${c.shapes}")
                assertTrue(c.body.contains(c.copies[0].src) && c.body.contains(c.copies[0].dst), "${c.what}: the copy ${c.copies[0]} lies inside the body ${c.body}")
                assertEquals(emptyList(), c.over, "${c.what}: nothing is sent over the kept picture lines: ${c.shapes}")
                assertTrue(c.bytes <= UNDER_BOX_NOTCH, "${c.what}: its first flush at most $UNDER_BOX_NOTCH B: ${c.bytes} B")
            }
            f.close()
        } finally { r.close() }
    }

    /** POP P6eF: the first flush of a notch in a picture card over a box beneath it, at most — measured on the simulator at 107–162 B
     *  over the four heights and both doors (`POP-P6eF-built.md`), where the kept picture lines went again as pixels before the cure. */
    private val UNDER_BOX_NOTCH = 240

    /** POP P6eF: an ask from Claude as the record holds it, its card at `decks/<thread>` (its first row opens the card). */
    private fun askNotice(thread: String) = wm.damage.core.app.Notices.parse("claude:$thread", kotlinx.serialization.json.Json.parseToJsonElement(
        """{"occ":"1","raisedAt":0,"source":"claude","body":"Which build tonight?","urgency":"NORMAL","gatedBy":"Claude","state":"RAISED",
        "kind":"ask","multi":false,"choices":[{"id":"a","label":"The staged one"}],"doc":"decks/$thread"}""") as JsonObject)!!

    /** POP P6d: a card holding a 304 x [h] picture at `decks/<id>/0` between two paragraphs, and [more] figures after it. */
    private fun imageCard(id: String, more: Int, h: Int = 144): JsonObject {
        fun para(b: String, t: String) = """{"id":"$b","kind":"para","spans":[{"text":"$t","marks":[]}]}"""
        val blocks = listOf(para("b0", "The van at the gate this morning."), """{"id":"b1","kind":"image","ref":"decks/$id/0","w":304,"h":$h}""",
            para("b2", "Taken from the porch.")) + (1..more).map { """{"id":"k$it","kind":"kv","key":"Gate $it","value":"$it min"}""" }
        return kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"$id","thread":"$id","title":"Tonight's build","kind":"notice","state":"RAISED",
            "document":{"kind":"deck","id":"$id","extractor":"deck","blocks":[${blocks.joinToString(",")}]}}""") as JsonObject
    }

    /** POP P6b: a deck's notice as the record holds it, its document at `decks/<thread>`. */
    private fun deckNotice(thread: String) = wm.damage.core.app.Notices.parse("claude:$thread", kotlinx.serialization.json.Json.parseToJsonElement(
        """{"occ":"1","raisedAt":0,"source":"claude","body":"Tonight's build","urgency":"NORMAL","gatedBy":"Claude","state":"RAISED",
        "kind":"notice","doc":"decks/$thread"}""") as JsonObject)!!

    /** POP P6b: a long card — 28 items and a code block — as the PC describes it. */
    private fun longCard(id: String): JsonObject {
        fun span(t: String) = "[{\"text\":\"$t\",\"marks\":[]}]"
        val blocks = (1..28).map { "{\"id\":\"b$it\",\"kind\":\"item\",\"level\":1,\"spans\":${span("Step $it of the long card, its words long enough to wrap")}}" } +
            "{\"id\":\"m\",\"kind\":\"mono\",\"spans\":${span("./gradlew :core:test --tests OverlayCachedPaintTest")}}"
        return kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"$id","thread":"$id","title":"A long card","kind":"notice","state":"RAISED",
            "document":{"kind":"deck","id":"$id","extractor":"deck","blocks":[${blocks.joinToString(",")}]}}""") as JsonObject
    }

    // ------------------------------------------------------------------ POP P7w: a box's width (verdict 5)

    /** POP P7w: a card from Claude whose one paragraph is wider than any box gets to be, as the PC describes it. */
    private fun wideCard(id: String, n: Int = 14): JsonObject {
        val words = (1..n).joinToString(" ") { "words of a paragraph wider than any box, line $it" }
        return kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"$id","thread":"$id","title":"A wide card","kind":"notice","state":"RAISED",
            "document":{"kind":"deck","id":"$id","extractor":"deck","blocks":[{"id":"b0","kind":"para","spans":[{"text":"$words","marks":[]}]}]}}""") as JsonObject
    }

    /** POP P7w: a deck's body wider than any box gets to be. */
    private val wideDeck = listOf(Block.Text((1..14).joinToString(" ") { "words of a body wider than any box, line $it" }))

    /** POP P7w (ruling 5): the box's width at the disparity it stands at — its plane [d] (POP P7G, D253 ruling 5: no stack step
     *  reserved beneath it) — inside x 16–624 at [cap]. */
    private fun edgeWidth(cap: Int, d: Int): Int = minOf(cap, 608 - 2 * d)

    /**
     * POP P7w (verdict 5; the lead's rulings 2 and 3): at Global Depth 0, where no disparity narrows the edge, a deck's box measures to
     * Global `Popover width` at each of its five values, and a card from Claude to the `Claude` category's row ("global": Global's); a
     * confirm stays [MenuSurface.CONFIRM_W] and a menu [MenuSurface.W] at every value. Watched red with the shell's limits not set (the
     * surface's own default cap, 480, at every value).
     */
    @Test
    fun aDeckMeasuresToThePopoverWidthRowAndACardToTheClaudeRow_P7w(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            r.shell.updateSettings { it.copy(depth = 0) }
            val cards = (1..3).associate { "decks/w$it" to wideCard("w$it") }
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            val m = r.shell.menu
            suspend fun boxW(what: String): Int = r.sample(what) { m.rect(r.shell.layout)!!.w }
            suspend fun widthOf(what: String, open: () -> Unit): Int {
                r.shell.services.runOnShell(open); r.calm(what)
                return boxW(what).also { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "$what: away") }
            }
            val got = LinkedHashMap<String, Int>(); val want = LinkedHashMap<String, Int>()
            for (w in wm.damage.core.shell.ShellSettings.POPOVER_WIDTHS) {
                r.shell.updateSettings { it.copy(popoverWidth = w) }
                got["a deck at $w"] = widthOf("a deck at $w") { r.shell.services.openMenu(DeckSpec("Stats", wideDeck), rows) }; want["a deck at $w"] = w
                got["a confirm at $w"] = widthOf("a confirm at $w") { r.shell.services.openConfirm(confirm(wideDeck.single().let { (it as Block.Text).text }), rows) {} }; want["a confirm at $w"] = MenuSurface.CONFIRM_W
                got["a menu at $w"] = widthOf("a menu at $w") { r.shell.services.openMenu(menuSpec("actions"), rows) }; want["a menu at $w"] = MenuSurface.W
            }
            for ((k, claude) in listOf(1 to 320, 2 to 248, 3 to wm.damage.core.shell.ShellSettings.GLOBAL_WIDTH)) {
                r.shell.updateSettings { it.withAppStyle(wm.damage.core.shell.SettingsCore.CLAUDE) { a -> a.copy(popoverWidth = claude) } }
                openFromNotice(r, "w$k", "a card at the Claude row's $claude")
                got["a card at the Claude row's $claude, Global 608"] = boxW("the card").also { r.gesture(EvenHubMsg.EV_CLICK, "closed") }
                want["a card at the Claude row's $claude, Global 608"] = if (claude < 0) 608 else claude
            }
            println("OverlayCachedPaintTest: P7w, the boxes' widths at Global Depth 0: $got")
            assertEquals(want.toString(), got.toString(), "each box at its width")
            f.close()
        } finally { r.close() }
    }

    /**
     * POP P7w (ruling 5; `POPOVER.md` §3.3, "the box plus its disparity stays inside x 16–624"): the width gives, never the depth. At each
     * of the four heights, Global Depth 16 and `Popover width` 608: a deck (plane 0: 608 wide), and a card from Claude at its Depth 12
     * (plane 12: 584 wide; POP P7G removed the step reserved beneath it), alone and with its ask beneath it at 16. The box's region in
     * the plane map lies inside the edge at its disparity, its width is the rule's, and the glass is the truth on both lenses. Watched red
     * with the edge taken out of the width (the card 608 wide at plane 12 reaches x 4).
     */
    @Test
    fun theWidestBoxStaysInsideTheEdgeAtItsDepthAndTheGlassIsTruth_P7w(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            r.shell.updateSettings { it.copy(depth = 16, popoverWidth = 608) }
            val heights = listOf(288, 352, 416, 480)
            val cards = heights.flatMap { h -> listOf("decks/c$h" to wideCard("c$h"), "decks/a$h" to wideCard("a$h")) }.toMap()
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            val m = r.shell.menu
            suspend fun inside(what: String, plane: Int) {
                r.calm(what)
                val (box, planes) = r.sample(what) { m.rect(r.shell.layout)!! to r.shell.planesForTest() }
                val d = planes.last { it.rect == box }.disparity
                println("OverlayCachedPaintTest: P7w, $what: the box $box at $d, the planes ${planes.joinToString { "${it.rect}@${it.disparity}" }}")
                assertEquals(plane, d, "$what: the shape guard: the box's plane")
                assertTrue(box.x - d >= MenuSurface.EDGE && box.right + d <= 640 - MenuSurface.EDGE, "$what: the box $box at $d inside x 16–624")
                assertEquals(edgeWidth(608, d), box.w, "$what: the widest the edge leaves at $d")
                r.assertGlassIsTruth(what)
            }
            for (h in heights) {
                r.shell.services.runOnShell { rows.height = h; r.shell.services.requestRender(rows) }; r.calm("$h")
                r.shell.updateSettings { it.copy(appStyles = emptyMap()) }
                r.shell.services.runOnShell { r.shell.services.openMenu(DeckSpec("Stats", wideDeck), rows) }
                inside("a deck at 608, Depth 16, at $h", 0)
                r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "away at $h")
                r.shell.updateSettings { it.withAppStyle(wm.damage.core.shell.SettingsCore.CLAUDE) { a -> a.copy(depth = 12) } }
                r.shell.services.runOnShell { r.shell.services.openCard("decks/c$h", rows) { error("a card is no text") } }
                r.until(10_000, { "the card at $h" }) { r.onLoop { r.shell.menuIsOpen && m.current() is DeckSpec } }
                inside("a card at its Depth 12, Global 16, at $h", 12)
                r.gesture(EvenHubMsg.EV_CLICK, "closed at $h")
                r.shell.noticeFromRecord(askNotice("a$h"))
                r.until(10_000, { "the ask at $h with its card" }) { r.onLoop { r.shell.notifications.current?.deck != null } }
                graceToFocus(r, "the ask at $h")
                r.gesture(EvenHubMsg.EV_CLICK, "its card row at $h")
                assertTrue(r.sample("the card") { r.shell.menuIsOpen && m.current() is DeckSpec }, "the card opened over its ask at $h")
                assertEquals(16, r.sample("beneath") { r.shell.planesForTest().single { it.rect == r.shell.noticePlaneForTest() }.disparity },
                    "the shape guard: the ask beneath the card at 16")
                inside("a card at its Depth 12 over its ask, Global 16, at $h", 12)
                r.gesture(EvenHubMsg.EV_CLICK, "the card closed, the ask up again at $h")
                graceToFocus(r, "the ask again at $h"); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "the ask dismissed at $h")
            }
            f.close()
        } finally { r.close() }
    }

    /**
     * POP P7G (D253 ruling 1; the P7w review's finding 1): a box that holds a picture is never narrower than its picture + 16 — the cap
     * gives, the picture never. At the `Claude` row's 248, at 352 and 480, the photograph's card (a 304-wide picture): its box is 320
     * and its body holds every column of the picture; the picture's first line in sight is on the glass, where it is placed, as it is
     * at the row's 480, where the box was never narrower (both lenses); the glass is the truth. Watched red on `93d36357` (the box 248: the picture's
     * right 72 columns not drawn).
     */
    @Test
    fun aBoxThatHoldsAPictureIsNeverNarrowerThanItsPicture_P7G(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            val heights = listOf(352, 480)
            val ids = heights.flatMap { h -> listOf(480, 248).map { w -> "q$w-$h" } }
            val cards = ids.flatMap { id -> listOf("decks/$id" to photoCard(id),
                "decks/$id/0" to wm.damage.core.app.Decks.describePicture(id, 0, PHOTO_STRIP)) }.toMap()
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            val m = r.shell.menu
            class Seen(val box: Rect, val body: Rect, val zone: Rect, val glass: List<IntArray>)
            /** The open card's box and body, and the glass over its picture's first line in sight, where the picture is placed
             *  (centred in the body: `PopoverBlocks`' blit) — a line may wrap otherwise at another width, so the place may move. */
            suspend fun seen(what: String): Seen = r.sample(what) {
                val l = r.shell.layout
                val b = m.bodyOf(m.current()!!, l)!!
                val body = m.bodyRect(l)!!
                val first = b.lines.indices.first { b.lines[it].art?.image != null }
                check(first < b.visible) { "$what: the shape guard: the picture's first line is in sight" }
                val pitch = body.h / b.visible
                val z = Rect(body.x + maxOf(0, (body.w - 304) / 2), body.y + (first - m.scroll) * pitch, 304, pitch)
                Seen(m.rect(l)!!, body, z, glassRows(r, Rect(z.x, 0, z.w, 0), z.y, z.h))
            }
            for (h in heights) {
                r.shell.services.runOnShell { rows.height = h; r.shell.services.requestRender(rows) }; r.calm("$h")
                r.shell.updateSettings { it.withAppStyle(wm.damage.core.shell.SettingsCore.CLAUDE) { a -> a.copy(popoverWidth = 480) } }
                openFromNotice(r, "q480-$h", "the photograph's card at the row's 480, $h", pictures = true)
                val ref = seen("at 480, $h")
                r.gesture(EvenHubMsg.EV_CLICK, "closed at 480, $h")
                r.shell.updateSettings { it.withAppStyle(wm.damage.core.shell.SettingsCore.CLAUDE) { a -> a.copy(popoverWidth = 248) } }
                openFromNotice(r, "q248-$h", "the photograph's card at the row's 248, $h", pictures = true)
                val at = seen("at 248, $h")
                println("OverlayCachedPaintTest: P7G, the photograph's card at the Claude row's 248 at $h: the box ${at.box}, its body ${at.body}" +
                    " (at 480: ${ref.box})")
                assertEquals(320, at.box.w, "at 248, $h: the box holds the 304-wide picture and 16 — the cap gives")
                assertTrue(at.body.w >= 304, "at 248, $h: the body ${at.body} holds every column of the picture")
                for (k in 0..1) assertTrue(ref.glass[k].contentEquals(at.glass[k]),
                    "at 248, $h: the picture's first line ${at.zone} on the ${if (k == 0) "left" else "right"} lens is as at 480 (${ref.zone}) — the picture whole")
                r.assertGlassIsTruth("the photograph's card at 248, $h")
                r.gesture(EvenHubMsg.EV_CLICK, "closed at 248, $h")
            }
            f.close()
        } finally { r.close() }
    }

    /**
     * POP P7w (rulings 1, 5): a notch inside a card at the narrowest and the widest `Popover width` is a copy and a fill, as at the
     * default (P6e's pins, which run at 480): at 352 and 480, a long wide card at the `Claude` row's 248 and 608 (608 at Global Depth 8 too:
     * the card at plane 0, no step reserved beneath it since POP P7G) notched a line down — one copy inside the body, nothing over the lines it kept, its first flush at most
     * [TEXT_NOTCH] — and the glass the truth on both lenses.
     */
    @Test
    fun aNotchInsideTheNarrowestAndTheWidestCardIsACopyAndAFill_P7w(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            val cards = listOf(352, 480).flatMap { h -> listOf(248, 608).map { w -> "decks/n$h-$w" to wideCard("n$h-$w", 40) } }.toMap()
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            for (h in listOf(352, 480)) for (w in listOf(248, 608)) {
                r.shell.services.runOnShell { rows.height = h; r.shell.services.requestRender(rows) }; r.calm("$h")
                r.shell.updateSettings { it.withAppStyle(wm.damage.core.shell.SettingsCore.CLAUDE) { a -> a.copy(popoverWidth = w) } }
                openFromNotice(r, "n$h-$w", "the long card at $w at $h")
                assertEquals(edgeWidth(w, 0), r.sample("its box") { r.shell.menu.rect(r.shell.layout)!!.w }, "the card at $w at $h")
                val down = notchInside(r, "a notch down the card at $w at $h", 1)
                println("OverlayCachedPaintTest: P7w, a text card's notch at $w at $h (measured, simulator): ${price(down)}")
                assertTrue(batchBytes(down.flushes.first()) <= TEXT_NOTCH, "the card at $w at $h: its notch's first flush at most $TEXT_NOTCH B: ${price(down)}")
                r.gesture(EvenHubMsg.EV_CLICK, "closed")
            }
            f.close()
        } finally { r.close() }
    }

    /**
     * POP P7w (the lead's ruling 1): the bounds of `POPOVER.md` §3.9 at the default `Popover width` (480) and at 320 — an open that is
     * text only at most 1 KB a flush, a notch at most 500 B, a dismiss at most 3 KB — for each box kind on the menu's surface (a menu, a
     * confirm, a deck, a card from Claude), at 352 and 480, Global Depth 0, each figure printed (measured, simulator). A bound that
     * fails at 480 is the lead's finding: it is said, never loosened.
     */
    @Test
    fun theBoxesPricesAtTheTwoWidths_P7w(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            r.shell.updateSettings { it.copy(depth = 0) }
            val cards = (1..4).associate { "decks/p$it" to wideCard("p$it", 40) }
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            fun bytes(x: Read) = x.flushes.map(::batchBytes)
            val over = ArrayList<String>()
            var k = 0
            for (h in listOf(352, 480)) {
                r.shell.services.runOnShell { rows.height = h; r.shell.services.requestRender(rows) }; r.calm("$h")
                for (w in listOf(320, 480)) {
                    r.shell.updateSettings { it.copy(popoverWidth = w) }
                    suspend fun kind(what: String, open: suspend () -> Read) {
                        val o = open()
                        r.assertGlassMatchesBelief("$what: up")
                        val box = r.sample(what) { r.shell.menu.rect(r.shell.layout)!!.w }
                        val n = r.step("$what: a notch") { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "$what: a notch") }
                        val d = r.step("$what: dismiss") { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "$what: away") }
                        r.assertGlassMatchesBelief("$what: closed")
                        println("OverlayCachedPaintTest: P7w, $what, $box wide (measured, simulator): open ${price(o)}, a notch ${price(n)}, dismiss ${price(d)}")
                        if (bytes(o).any { it > 1024 }) over += "$what: an open's flush over 1 KB ${bytes(o)}"
                        if (bytes(n).sum() > 500) over += "$what: a notch over 500 B ${bytes(n)}"
                        if (bytes(d).sum() > 3072) over += "$what: a dismiss over 3 KB ${bytes(d)}"
                    }
                    val at = "at Popover width $w, height $h"
                    kind("a menu $at") { r.step("a menu $at") { r.shell.services.runOnShell { r.shell.services.openMenu(menuSpec("actions"), rows) }; r.calm("a menu $at") } }
                    kind("a confirm $at") { r.step("a confirm $at") {
                        r.shell.services.runOnShell { r.shell.services.openConfirm(confirm(wideDeck.single().let { (it as Block.Text).text }), rows) {} }; r.calm("a confirm $at") } }
                    kind("a deck $at") { r.step("a deck $at") { r.shell.services.runOnShell { r.shell.services.openMenu(DeckSpec("Stats", wideDeck), rows) }; r.calm("a deck $at") } }
                    kind("a card $at") { openFromNotice(r, "p${++k}", "a card $at") }
                }
            }
            println("OverlayCachedPaintTest: P7w, the §3.9 bounds over: $over")
            assertTrue(over.isEmpty(), "the §3.9 bounds at 320 and 480: ${over.joinToString("; ")}")
            f.close()
        } finally { r.close() }
    }

    /**
     * POP P7w (ruling 6): `Popover width` changed while a deck is open — from another surface, as the record's change arrives — wraps the
     * box again at the next paint: it takes the new width, its body is wrapped anew, and the glass is the truth on both lenses; the
     * `Claude` row changed under an open card the same. Watched red with the width out of the wrap's key (the old wrap kept: 480 wide).
     */
    @Test
    fun aWidthChangedUnderAnOpenBoxWrapsItAgainAtTheNextPaint_P7w(): Unit = virtualTest {
        val r = rig()
        try {
            val rows = Rows(r.text, wide = true)
            r.shell.register(rows)
            r.up()
            val cards = mapOf("decks/r1" to wideCard("r1"))
            val f = r.deckFetch { s -> cards[s] }
            r.shell.services.runOnShell { r.shell.deckFetch = f }; f.attach(r.shell.deckSink)
            val m = r.shell.menu
            suspend fun box(what: String) = r.sample(what) { m.rect(r.shell.layout)!!.w to m.bodyOf(m.current()!!, r.shell.layout)!!.lines }
            r.shell.services.runOnShell { r.shell.services.openMenu(DeckSpec("Stats", wideDeck), rows) }; r.calm("a deck")
            val (w0, lines0) = box("the deck at 480")
            assertEquals(480, w0, "the shape guard: the deck at the default cap")
            for ((w, at) in listOf(320 to 320, 608 to edgeWidth(608, 0), 248 to 248)) {
                val before = box("before $w").second
                r.shell.updateSettings { it.copy(popoverWidth = w) }; r.calm("the row to $w")
                val (now, lines) = box("the deck after the row went to $w")
                assertEquals(at, now, "the deck's box after the row went to $w")
                assertTrue(lines !== before && lines.size != before.size, "wrapped again at $w: ${before.size} lines, now ${lines.size}")
                r.assertGlassIsTruth("the deck after the row went to $w")
            }
            assertTrue(lines0.isNotEmpty())
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "away")
            openFromNotice(r, "r1", "the card")
            assertEquals(248, box("the card").first, "the shape guard: the card at Global's 248")
            r.shell.updateSettings { it.withAppStyle(wm.damage.core.shell.SettingsCore.CLAUDE) { a -> a.copy(popoverWidth = 400) } }; r.calm("the Claude row to 400")
            assertEquals(400, box("the card after its row went to 400").first, "the card after the Claude row went to 400")
            r.assertGlassIsTruth("the card after the Claude row went to 400")
            r.gesture(EvenHubMsg.EV_CLICK, "closed")
            f.close()
        } finally { r.close() }
    }

    /** P3bF (D80 item 5): the first row says what its tap does — Dismiss where the notice names no window (a bus alert),
     *  Open where it does. Read on the glass: the rig's face gives every character its own width, so where the row's ink
     *  ends names the word. Watched on `eb7c477b` (Open on both). */
    @Test
    fun theFirstRowSaysWhatItDoes_P3bF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            for ((app, want) in listOf(null to "Dismiss", "rows" to "Open")) {
                r.shell.postNotice(Notifications.Notice("DAMAGE · bastion", "t-$want", "Grey tank full", "12:00", appId = app, gatedBy = "Bastion",
                    actions = listOf(Notifications.HostAction(AlertDelivery.ACK, "Acknowledge", "grey_full/3"))))
                r.calm("the box, app $app")
                graceToFocus(r, "the box, app $app")                  // at focus the box is on the screen plane: no shift
                val box = boxRectOf(r, "the box")
                val g = r.sample("the glass") { r.lens(true) }
                val top = box.y + 24 + 24                             // the source band and its rule, then the body's one line
                val end = (box.x + 20 until box.right).last { x -> (top until top + 16).any { y -> g[x, y] != 0 } }
                val ends = listOf("Dismiss", "Open").associateWith { box.x + 20 + r.text.measure(it, FontSpec(Face.SYSTEM, 17)) - 3 }
                assertEquals(want, ends.entries.firstOrNull { it.value == end }?.key, "app $app: the first row's ink ends at $end ($ends)")
                r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "dismiss"); r.calm("gone")
            }
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ POP P3b: a notice without actions, as it was

    /** POP P3b: the content's pixels on both lenses (CRC-32 of the panel's content rows; the chrome bars carry the link's
     *  readouts, which the wall clock moves), or [box]'s alone. */
    private suspend fun contentCrc(r: Rig, what: String, box: Rect? = null): String {
        val c = box ?: r.sample("$what: layout") { r.shell.layout.content }
        val (l, rr) = r.sample(what) { r.lens(true) to r.lens(false) }
        fun crc(g: Gray8): String { val k = java.util.zip.CRC32(); for (y in c.y until c.bottom) k.update(g.pix, y * g.w + c.x, c.w); return k.value.toString(16) }
        return "${crc(l)}/${crc(rr)}"
    }

    /**
     * POP P3b (the brief: "a notice with NO action keeps today's grammar exactly … its pictures and its flushes do not
     * change, and a pin says so"): a nine-part notice without actions — shown, focused, scrolled down twice and up once —
     * draws its box on both lenses exactly as the tree before P3b drew it, and a tap ends it. The box's rect alone is read
     * (P3bF: the list beside it is not the box's look), 8 px in at each side: the box's farthest shift is the content
     * plane's 8, so every pixel read is the box's own. The CRCs were read on `eb7c477b`, whose whole content was equal to
     * `68308e41`'s (the merge P3b starts from) at every step; read again at POP P7cF, whose one change to the box is the bottom
     * rule's scroll mark inside the bar's inset (the nine-part body scrolls at every step). Each step's first flush is printed beside the pin's line for the
     * report (bytes, not pinned: the chrome's readouts ride some flushes). Watched to fail with rows drawn on every box.
     */
    @Test
    fun aNoticeWithoutActionsIsTodaysBoxPixelForPixel_P3b(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            val out = ArrayList<String>()
            val bytes = ArrayList<String>()
            val m = r.sample("the box") { r.shell.layout.notificationMax }
            val inner = Rect(m.x + 8, m.y, m.w - 16, m.h)
            suspend fun mark(what: String, act: () -> Unit) {
                val s = r.step(what) { act() }
                bytes += "$what ${s.flushes.firstOrNull()?.let(::batchBytes) ?: 0} B"
                if (r.sample("$what: the box") { r.shell.notifications.boxRect(r.shell.layout, false) ?: Rect(0, 0, 0, 0) } == m) out += "$what ${contentCrc(r, what, inner)}"
            }
            mark("show") { r.shell.postNotice(longNotice()) }
            graceToFocus(r, "today's box")
            mark("focused") { }
            mark("down") { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
            mark("down again") { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
            mark("up") { r.shell.postGesture(EvenHubMsg.EV_SCROLL_TOP) }
            mark("tap") { r.shell.postGesture(EvenHubMsg.EV_CLICK) }
            assertTrue(!r.sample("gone") { r.shell.notifications.active }, "a tap on a box with no app dismisses it, as today")
            r.assertGlassMatchesBelief("today's box gone")
            val trace = out.joinToString(" | ")
            println("OverlayCachedPaintTest: P3B-TODAY $trace")
            println("OverlayCachedPaintTest: P3b, a notice without actions, each step's first flush: $bytes")
            assertEquals(TODAYS_BOX, trace, "a notice without actions: the box's pixels as before P3b, step by step")
        } finally { r.close() }
    }

    /** The box's CRCs [aNoticeWithoutActionsIsTodaysBoxPixelForPixel_P3b] reads, step by step, as `68308e41` drew them. */
    private val TODAYS_BOX = "show 27eb07a8/9e3452c7 | focused 32ad926c/32ad926c | down 997a097d/997a097d | down again 80b78162/80b78162 | up 997a097d/997a097d"

    private fun shortMenu() = MenuSurface.Spec("", listOf(MenuSurface.Item("Keep"), MenuSurface.Item("Dismiss")), onCommit = {})

    /** Nine parts of a body: three lines in sight, the box at its full height. */
    private fun longNotice(thread: String = "t1") =
        Notifications.Notice("SMS · TEST", thread, (1..9).joinToString(" ") { "part $it of a long message body" }, "12:00")

    private suspend fun boxRectOf(r: Rig, what: String): Rect =
        r.sample(what) { r.shell.notifications.boxRect(r.shell.layout, false) ?: Rect(0, 0, 0, 0) }

    /** The box's plane region as the compositor holds it (-99: none), and whether it lies BEFORE the plane-0 region of the
     *  menu (a pixel belongs to the last region holding it: the menu wins where the two overlap). */
    private suspend fun boxPlane(r: Rig, box: Rect, what: String): Pair<Int, Boolean> = r.sample(what) {
        val ps = r.shell.comp.planes
        val i = ps.indexOfFirst { it.rect == box }
        val m = ps.indexOfLast { it.disparity == 0 && it.rect != box }
        (if (i >= 0) ps[i].disparity else -99) to (i in 0 until m)
    }

    /** The ink the box beneath a dimmed menu shows (its source line without focus at grace step 0, through the dim): the
     *  brightest level of its own ink, which the menu's rows do not cover. */
    private val BENEATH_INK = wm.damage.core.shell.PopoverDim.TABLE[
        wm.damage.core.gfx.Pack.level(wm.damage.core.shell.NoticeSurface.graceInk(Level.HEAD, 0))]

    /** The brightest level on the left lens of [box]'s rows above [over], inside its hole (its own ink, no rule). */
    private suspend fun inkAbove(r: Rig, box: Rect, over: Rect, what: String): Int {
        val (l, _) = r.sample(what) { r.lens(true) to r.lens(false) }
        var ink = 0
        for (y in box.y until over.y) for (x in box.x + 8 until box.right - 8) ink = maxOf(ink, wm.damage.core.gfx.Pack.level(l[x, y]))
        return ink
    }

    /** The box beneath the overlay [over]: shown, without focus, no timer, one step back, its ink dimmed on the glass. */
    private suspend fun assertBeneath(r: Rig, over: Rect, what: String, plane: Int = 4) {
        assertTrue(r.shell.menuIsOpen && r.sample(what) { r.shell.notifications.active && !r.shell.notifications.focused },
            "$what: the box is beneath the menu, without focus")
        assertTrue(!r.sample("$what: timer") { r.shell.graceState().second }, "$what: no timer runs for the box beneath")
        val box = boxRectOf(r, what)
        assertTrue(box.h > over.h, "$what: the box ($box) is taller than the menu ($over): it shows above and below it")
        val (p, first) = boxPlane(r, box, what)
        assertEquals(plane, p, "$what: the box beneath sits at plane $plane")
        assertTrue(first, "$what: the box's region comes before the menu's")
        r.assertGlassMatchesBelief(what)
        assertEquals(BENEATH_INK, inkAbove(r, box, over, what), "$what: the box's ink above the menu, dimmed with the content")
    }

    /** At a menu's close: the box beneath is up with its grace (no focus, its timer running), the glass its belief. */
    private suspend fun assertUpWithItsGrace(r: Rig, what: String) {
        assertTrue(!r.shell.menuIsOpen, "$what: the menu closed")
        assertTrue(r.sample(what) { r.shell.notifications.active && !r.shell.notifications.focused },
            "$what: the box is up without focus — its grace, not focus in the closing flush")
        assertTrue(r.sample("$what: timer") { r.shell.graceState().second }, "$what: the box's grace runs from the close")
        r.assertGlassMatchesBelief(what)
    }

    /** The grace's steps by hand until the box takes focus (each step one run of the loop). */
    private suspend fun graceToFocus(r: Rig, what: String) {
        repeat(Notifications.GRACE_STEPS) { r.shell.graceStepByHand(); r.settle("$what: a step") }
        r.calm(what)
        assertTrue(r.sample(what) { r.shell.notifications.focused }, "$what: the box took focus at the grace's end")
    }

    /**
     * P3a (D54 items 3, 4 and 7): a notice arriving over an open menu shows beneath it — no focus, no timer, one step back,
     * dimmed with the content — and gestures stay with the menu; at the menu's close it comes up with its grace (rule 1:
     * from the close) and takes focus at the grace's end; dismissed, the content is back as it was before the menu (its
     * capture, retaken by the close's compose, holds neither the menu nor the dim). Watched on the unfixed tree: the box
     * queued unshown behind the menu (`handleNotice`'s `show = false`). Prints the first flushes the report quotes.
     */
    @Test
    fun aNoticeArrivingOverAMenuShowsBeneathItAndComesUpAtItsClose_P3a(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(shortMenu(), w) } }
            r.shell.register(rows)
            r.up()
            val content = r.sample("layout") { r.shell.layout.content }
            val before = r.sample("before") { r.lens(true) to r.lens(false) }
            // a notice over the window, for the record: its first flush, then away again
            val plain = r.read("a notice over the window", close = {
                graceToFocus(r, "warm"); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "dismiss") }) { r.shell.postNotice(longNotice()); r.calm("shown") }
            println("OverlayCachedPaintTest: P3a, a notice over the window, first flush ${plain.flushes.firstOrNull()?.let(::batchBytes)} B of ${plain.flushes.sumOf(::batchBytes)} B: ${plain.shapes()}")
            graceToFocus(r, "the plain box"); r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "dismiss the plain box")
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            val menuBox = r.overlayBox("the menu")
            assertTrue(r.sample("the dim") { r.shell.menuDimForTest() != null }, "the dim is in force under the menu")
            val arrive = r.step("a notice over the menu") { r.shell.postNotice(longNotice("t2")) }
            println("OverlayCachedPaintTest: P3a, a notice arriving beneath the menu, first flush ${arrive.flushes.firstOrNull()?.let(::batchBytes)} B: ${arrive.shapes()}")
            assertTrue(r.sample("shown") { r.shell.notifications.active }, "the notice is shown, not queued unshown behind the menu")
            assertTrue(r.shell.menuIsOpen && !r.sample("focus") { r.shell.notifications.focused }, "the menu keeps focus; the box has none")
            assertTrue(!r.sample("timer") { r.shell.graceState().second }, "no timer runs for a box beneath a menu")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "a notch of the menu")
            assertTrue(r.shell.menuIsOpen && !r.sample("focus") { r.shell.notifications.focused }, "the notch went to the menu")
            assertTrue(!r.sample("timer") { r.shell.graceState().second }, "an input to the menu arms no timer for the box beneath")
            val box = boxRectOf(r, "the box")
            assertTrue(box.h > menuBox.h, "the box ($box) is taller than the menu ($menuBox): it shows above and below it")
            val (plane, first) = boxPlane(r, box, "beneath")
            assertEquals(4, plane, "the box beneath is one step back from the menu's plane 0 (the content at 8)")
            assertTrue(first, "the box's region comes before the menu's: the menu wins where they overlap")
            r.assertGlassMatchesBelief("the box beneath the menu")
            // the part of the box above the menu, inside its hole (its own ink only): on the glass, and dimmed
            val (l, _) = r.sample("the glass") { r.lens(true) to r.lens(false) }
            var ink = 0
            for (y in box.y until menuBox.y) for (x in box.x + 8 until box.right - 8) ink = maxOf(ink, wm.damage.core.gfx.Pack.level(l[x, y]))
            assertEquals(BENEATH_INK, ink, "the box's ink above the menu is on the glass, dimmed with the content: level $ink")
            val close = r.step("cancel the menu") { r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK) }
            println("OverlayCachedPaintTest: P3aF, the grace at a dimmed menu's cancel: ${close.flushes.map(::batchBytes)} B: ${close.shapes()}")
            assertUpWithItsGrace(r, "the box after the menu's cancel")
            assertEquals(8, boxPlane(r, box, "up").first, "the box in its grace sits with the content")
            graceToFocus(r, "the box after the menu")
            assertEquals(0, boxPlane(r, box, "focused").first, "focused, the box steps forward to plane 0")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "dismiss the box")
            assertTrue(!r.sample("gone") { r.shell.notifications.active }, "the box is gone")
            r.assertGlassMatchesBelief("the box dismissed")
            assertContentBack(before, r.sample("after") { r.lens(true) to r.lens(false) }, content, "the box dismissed after the menu's close")
        } finally { r.close() }
    }

    /**
     * P3a (D54 item 3, D67): a menu opened over a shown, focused box keeps it in the stack beneath — dim (its ink without
     * focus, through the dim), one step back, no focus, no timer — the step back riding the open's own flush (`POPOVER.md`
     * §3.9); at the menu's close the box comes up with its grace from that flush and takes focus at its end. Watched on
     * the unfixed tree: the box lifted and queued ("decision-6"). Prints the open's and the close's flushes.
     */
    @Test
    fun aMenuOpenedOverAShownNoticeKeepsItBeneathOneStepBack_P3a(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            repeat(2) {                                               // the menu's face has drawn its labels
                r.shell.services.runOnShell { r.shell.services.openMenu(shortMenu(), null) }; r.calm("the menu, warm")
                r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel")
            }
            r.shell.postNotice(longNotice()); r.calm("the box")
            graceToFocus(r, "the box")
            val box = boxRectOf(r, "the box")
            assertEquals(0, boxPlane(r, box, "focused").first, "the focused box at plane 0")
            val open = r.step("the menu over the box") { r.shell.services.runOnShell { r.shell.services.openMenu(shortMenu(), null) } }
            println("OverlayCachedPaintTest: P3a, a menu opened over a focused box: ${open.flushes.map(::batchBytes)} B: ${open.shapes()}")
            assertTrue(r.shell.menuIsOpen, "the menu is up")
            assertTrue(r.sample("kept") { r.shell.notifications.active && !r.shell.notifications.focused },
                "the box stays beneath the menu without focus (not lifted back to the queue)")
            assertTrue(!r.sample("timer") { r.shell.graceState().second }, "no timer runs beneath")
            val (plane, first) = boxPlane(r, box, "beneath")
            assertEquals(4, plane, "one step back")
            assertTrue(first, "beneath the menu's region")
            val withLut = open.flushes.filter { f -> f.ops.any { it is DisplayOp.Lut } }
            assertEquals(1, withLut.size, "one flush opens the menu with its dim: ${open.shapes()}")
            assertTrue(withLut.single().ops.any { it is DisplayOp.CopyPair || (it is DisplayOp.Delta && it.disparity == 4) },
                "the box's step back rides the open's own flush: ${open.shapes()}")
            r.assertGlassMatchesBelief("the menu over the box")
            assertEquals(BENEATH_INK, inkAbove(r, box, r.overlayBox("the menu"), "the box beneath"),
                "the focused box beneath the menu: its ink without focus, dimmed with the content (not its focused ink dimmed)")
            val close = r.step("the menu's close") { r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK) }
            println("OverlayCachedPaintTest: P3aF, the grace at the menu's close: ${close.flushes.map(::batchBytes)} B: ${close.shapes()}")
            assertUpWithItsGrace(r, "the box after the menu's close")
            graceToFocus(r, "the box after the menu")
            assertEquals(0, boxPlane(r, box, "focused again").first, "plane 0 at focus")
            r.assertGlassMatchesBelief("the box focused again")
        } finally { r.close() }
    }

    /**
     * P3aF (D67; reader a, finding 1): a menu row whose handler changes the window (Files' "Open in Reader", Feed's
     * "Settings") with a box beneath — the box comes up over the new window with its grace from the commit's flush, and
     * his next gestures are the window's: a tap commits the window's row, a double is its back (to the window that
     * handed off); the box takes focus only at the grace's end. Watched on the unfixed tree: focus in the commit's flush
     * (the tap would have opened the notice and the double dismissed it read). Prints the commit's flushes.
     */
    @Test
    fun aCommitThatChangesTheWindowGivesTheBoxBeneathItsGraceAndTheNextGesturesToTheWindow_P3aF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            var committed = -1
            var otherTaps = 0
            val rows = Rows(r.text, wide = true)
            val other = Rows(r.text, wide = true, id = "other").also { it.onTap = { otherTaps++ } }
            val menu = MenuSurface.Spec("", listOf(MenuSurface.Item("Open other"), MenuSurface.Item("Keep")), onCommit = { i ->
                committed = i
                if (i == 0) check(rows.services?.openWindow("other", null) == true) { "the hand-off to the other window" }
            })
            rows.onTap = { it.openMenu(menu, rows) }
            r.shell.register(rows); r.shell.register(other)
            r.up()
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            r.shell.postNotice(longNotice()); r.calm("a box beneath the menu")
            assertBeneath(r, r.overlayBox("the menu"), "the box beneath the menu")
            val box = boxRectOf(r, "the box")
            val commit = r.step("commit: open the other window") { r.shell.postGesture(EvenHubMsg.EV_CLICK) }
            println("OverlayCachedPaintTest: P3aF, the grace at a commit that changes the window: ${commit.flushes.map(::batchBytes)} B: ${commit.shapes()}")
            assertEquals(0, committed, "the tap went to the menu: its first row committed")
            assertEquals("other", r.sample("where") { r.shell.currentWindowId() ?: "main" }, "the row opened the other window")
            assertUpWithItsGrace(r, "the box after the commit")
            assertEquals(8, boxPlane(r, box, "up").first, "the box in its grace sits with the content")
            r.gesture(EvenHubMsg.EV_CLICK, "a tap after the commit")
            assertEquals(1, otherTaps, "the tap went to the window's row, not to the box")
            assertUpWithItsGrace(r, "the box after the tap")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "a double after the commit")
            assertEquals("rows", r.sample("where") { r.shell.currentWindowId() ?: "main" }, "the double was the window's back, to the window that handed off")
            assertUpWithItsGrace(r, "the box after the double (not dismissed)")
            graceToFocus(r, "the box over the window")
            r.assertGlassMatchesBelief("the box focused at its grace's end")
        } finally { r.close() }
    }

    /**
     * P3aF (D67; reader a, finding 1): a menu cancelled with a box beneath — the box comes up with its grace from the
     * cancel's flush, and his next gestures are the window's: a tap commits the window's row, a double is its back (to
     * Main); the box takes focus only at the grace's end. Watched on the unfixed tree: focus in the closing flush.
     */
    @Test
    fun aCancelGivesTheBoxBeneathItsGraceAndTheNextGesturesToTheWindow_P3aF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            var taps = 0
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { s -> if (taps++ == 0) s.openMenu(shortMenu(), w) } }
            r.shell.register(rows)
            r.up()
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            r.shell.postNotice(longNotice()); r.calm("a box beneath the menu")
            assertBeneath(r, r.overlayBox("the menu"), "the box beneath the menu")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel the menu")
            assertUpWithItsGrace(r, "the box after the cancel")
            r.gesture(EvenHubMsg.EV_CLICK, "a tap after the cancel")
            assertEquals(2, taps, "the tap went to the window's row, not to the box")
            assertTrue(!r.shell.menuIsOpen, "the window's second tap opens nothing")
            assertUpWithItsGrace(r, "the box after the tap")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "a double after the cancel")
            assertEquals("main", r.sample("where") { r.shell.currentWindowId() ?: "main" }, "the double was the window's back, to Main")
            assertUpWithItsGrace(r, "the box after the double (not dismissed)")
            graceToFocus(r, "the box over Main")
            r.assertGlassMatchesBelief("the box focused at its grace's end")
        } finally { r.close() }
    }

    /**
     * P3aF (reader b, finding 2): a menu row whose handler opens a confirm (Files' trash, Torrents' delete chain, Feed's
     * "Mark all read") with a box beneath — the box stays beneath the confirm, unfocused, its timer not running, dimmed;
     * his tap commits the confirm's row; at the confirm's close the box comes up with its grace. Watched by the rows
     * `P3a-keepdim-close-grace` and `P3a-kept-dim-repaint`.
     */
    @Test
    fun aCommitThatOpensAConfirmKeepsTheBoxBeneathIt_P3aF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            var confirmed = -1
            val rows = Rows(r.text, wide = true)
            val confirm = MenuSurface.Spec("", listOf(MenuSurface.Item("Cancel"), MenuSurface.Item("Delete")), onCommit = { confirmed = it })
            rows.onTap = { s -> s.openMenu(MenuSurface.Spec("", listOf(MenuSurface.Item("Delete"), MenuSurface.Item("Keep")),
                onCommit = { if (it == 0) s.openMenu(confirm, rows) }), rows) }
            r.shell.register(rows)
            r.up()
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            r.shell.postNotice(longNotice()); r.calm("a box beneath the menu")
            assertBeneath(r, r.overlayBox("the menu"), "the box beneath the menu")
            r.gesture(EvenHubMsg.EV_CLICK, "commit: the confirm")
            assertBeneath(r, r.overlayBox("the confirm"), "the box beneath the confirm")
            r.gesture(EvenHubMsg.EV_CLICK, "commit the confirm's row")
            assertEquals(0, confirmed, "the tap went to the confirm: its first row committed")
            assertUpWithItsGrace(r, "the box after the confirm")
        } finally { r.close() }
    }

    /**
     * P3aF (reader b, finding 3): a menu that lands over an open menu (Torrents' Stats over its entry menu: the
     * cancel-first close, the dim kept) with a box beneath — the box stays beneath, its ink the dimmed level across the
     * second open; the second menu's cancel brings it up with its grace. Watched by the rows `P3a-keepdim-close-grace` and
     * `P3a-kept-dim-repaint`.
     */
    @Test
    fun aMenuOverAMenuKeepsTheBoxBeneathDimmed_P3aF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(shortMenu(), w) } }
            val stats = MenuSurface.Spec("", listOf(MenuSurface.Item("Ratio 1.2"), MenuSurface.Item("Seeds 14")), onCommit = {})
            r.shell.register(rows)
            r.up()
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            r.shell.postNotice(longNotice()); r.calm("a box beneath the menu")
            assertBeneath(r, r.overlayBox("the menu"), "the box beneath the menu")
            r.shell.services.runOnShell { r.shell.services.openMenu(stats, rows) }; r.calm("the Stats menu over the menu")
            assertBeneath(r, r.overlayBox("the Stats menu"), "the box beneath the second menu")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel the Stats menu")
            assertUpWithItsGrace(r, "the box after the second menu")
        } finally { r.close() }
    }

    /**
     * P3aF (reader b, finding 5c): at a window's own Depth 0 under a non-zero Global the box beneath a menu sits at the
     * content's plane 0 — never behind the content. Watched by the row `P3a-recede-behind-content`.
     */
    @Test
    fun aBoxBeneathAMenuNeverSitsBehindTheContentAtAWindowsDepthZero_P3aF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(shortMenu(), w) } }
            r.shell.register(rows)
            r.up()
            r.shell.updateSettings { it.copy(appStyles = mapOf("rows" to wm.damage.core.shell.ShellSettings.AppStyle(depth = 0))) }
            r.calm("the window at Depth 0")
            assertTrue(r.sample("global") { r.shell.settings.depth } != 0, "the Global Depth is not 0")
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            r.shell.postNotice(longNotice()); r.calm("a box beneath the menu")
            assertBeneath(r, r.overlayBox("the menu"), "the box beneath the menu at Depth 0", plane = 0)
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel the menu")
            assertUpWithItsGrace(r, "the box after the menu at Depth 0")
        } finally { r.close() }
    }

    /**
     * P3aF (reader b, finding 5d): a withdraw of the box beneath a menu shows the next queued box beneath it — whole at
     * once (no unfurl over the menu), without focus, its timer waiting; the menu's cancel brings it up with its grace.
     * Watched by the row `P3a-withdraw-next-unfurls`.
     */
    @Test
    fun aWithdrawBeneathAMenuShowsTheNextBoxBeneathWhole_P3aF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(shortMenu(), w) } }
            r.shell.register(rows)
            r.up()
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            val ref1 = wm.damage.core.app.NoticeRef("n1", "o1"); val ref2 = wm.damage.core.app.NoticeRef("n2", "o2")
            r.shell.postNotice(longNotice().copy(record = ref1)); r.calm("the first box beneath the menu")
            r.shell.postNotice(longNotice("t2").copy(record = ref2)); r.calm("the second, queued")
            assertEquals(1, r.sample("queued") { r.shell.notifications.queueDepth }, "the second box waits in the queue")
            val whole = java.util.concurrent.atomic.AtomicReference<Boolean>()
            r.shell.withdrawNotice(ref1, queuedOnly = false)
            r.shell.services.runOnShell { whole.set(!r.shell.notifications.animating) }   // the run right after the withdraw's
            r.calm("the withdraw")
            assertEquals(true, whole.get(), "the next box shows beneath whole at once, in the withdraw's own run (no unfurl over the menu)")
            assertEquals(ref2, r.sample("current") { r.shell.notifications.current?.record ?: ref1 }, "the next box is up")
            assertBeneath(r, r.overlayBox("the menu"), "the next box beneath the menu")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel the menu")
            assertUpWithItsGrace(r, "the next box after the menu")
        } finally { r.close() }
    }

    /**
     * P3aF (reader a, finding 2): a relayout (a height change from another interface) while a menu is open with a box
     * beneath — `syncLayout` closes the menu; the box comes up with its grace and takes focus at its end. Watched on the
     * unfixed tree: the box left without a timer until his next input.
     */
    @Test
    fun aRelayoutUnderAMenuGivesTheBoxBeneathItsGrace_P3aF(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(shortMenu(), w) } }
            r.shell.register(rows)
            r.up()
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            r.shell.postNotice(longNotice()); r.calm("a box beneath the menu")
            assertBeneath(r, r.overlayBox("the menu"), "the box beneath the menu")
            val h = r.sample("height") { r.shell.layout.content.h }
            r.shell.updateSettings { it.copy(heightMode = 352) }; r.calm("the relayout")
            assertTrue(r.sample("height after") { r.shell.layout.content.h } != h, "the layout changed")
            assertUpWithItsGrace(r, "the box after the relayout")
            graceToFocus(r, "the box after the relayout")
        } finally { r.close() }
    }

    /**
     * P3a (the envelope's withdraw row): the box beneath a menu withdrawn by another interface is dropped at once — no
     * furl, which would draw over the menu — and the menu stays whole on the glass; the next close brings the content
     * back. Watched: the withdraw folding the box beneath like a shown one (`silent = quiet` alone).
     */
    @Test
    fun aWithdrawOfTheBoxBeneathAMenuDropsItAndLeavesTheMenuWhole_P3a(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(shortMenu(), w) } }
            r.shell.register(rows)
            r.up()
            val content = r.sample("layout") { r.shell.layout.content }
            val before = r.sample("before") { r.lens(true) to r.lens(false) }
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            val menuBox = r.overlayBox("the menu")
            val ref = wm.damage.core.app.NoticeRef("n1", "o1")
            r.shell.postNotice(longNotice().copy(record = ref)); r.calm("a record's box beneath the menu")
            assertTrue(r.sample("beneath") { r.shell.notifications.active && !r.shell.notifications.focused }, "the box beneath the menu")
            fun menuPixels(g: Gray8) = (menuBox.y until menuBox.bottom).flatMap { y -> (menuBox.x until menuBox.right).map { x -> g[x, y] } }
            val menuBefore = r.sample("the menu on the glass") { menuPixels(r.lens(true)) }
            r.shell.withdrawNotice(ref, queuedOnly = false); r.calm("the withdraw")
            assertTrue(!r.sample("gone") { r.shell.notifications.active }, "the box beneath is dropped")
            assertTrue(r.shell.menuIsOpen, "the menu stays up")
            assertTrue(menuBefore == r.sample("the menu after") { menuPixels(r.lens(true)) }, "the menu is whole on the glass after the withdraw")
            r.assertGlassMatchesBelief("the box beneath withdrawn")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel the menu")
            r.assertGlassMatchesBelief("the menu closed")
            assertContentBack(before, r.sample("after") { r.lens(true) to r.lens(false) }, content, "the menu closed after the withdraw")
        } finally { r.close() }
    }

    /**
     * P3a (the session start; a wake from the glasses' Silent Mode is one): a menu up with a box beneath it when the
     * session ends — the next session closes the menu with no restore, and the box comes back from the record over the
     * window with its grace (the start is no dismiss: no focus), no dim left behind.
     */
    @Test
    fun aSessionStartWithABoxBeneathAMenuBringsTheBoxBackWithItsGrace_P3a(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(shortMenu(), w) } }
            r.shell.register(rows)
            r.up()
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            r.shell.postNotice(longNotice()); r.calm("a box beneath the menu")
            assertTrue(r.shell.menuIsOpen && r.sample("beneath") { r.shell.notifications.active && !r.shell.notifications.focused }, "the box beneath the menu")
            r.shell.stop()
            r.shell.start()
            r.calm("the next session")
            assertTrue(!r.shell.menuIsOpen, "the leftover menu closed at the start")
            assertTrue(r.sample("back") { r.shell.notifications.active && !r.shell.notifications.focused }, "the box is back, without focus")
            assertTrue(r.sample("timer") { r.shell.graceState().second }, "its grace runs")
            assertTrue(r.sample("the record") { r.shell.menuDimForTest() == null }, "no dim left behind")
            r.assertGlassMatchesBelief("the next session")
        } finally { r.close() }
    }

    /** P3a: an emergency over a menu with a box beneath it cancels the menu, parks the box in the queue and shows first
     *  (`handleNotice`, as built before P3a: kept green on the new paths). */
    @Test
    fun anEmergencyOverAMenuWithABoxBeneathShowsFirst_P3a(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.graceByHand = true
            val rows = Rows(r.text, wide = true).also { w -> w.onTap = { it.openMenu(shortMenu(), w) } }
            r.shell.register(rows)
            r.up()
            r.gesture(EvenHubMsg.EV_CLICK, "the menu")
            r.shell.postNotice(longNotice()); r.calm("a box over the menu")
            r.shell.postNotice(Notifications.Notice("ALERT · TEST", "e1", "the emergency", "12:00", emergency = true)); r.calm("the emergency")
            assertTrue(!r.shell.menuIsOpen, "the emergency cancelled the menu")
            assertTrue(r.sample("shown") { r.shell.notifications.current?.emergency == true }, "the emergency is up")
            assertEquals(1, r.sample("queued") { r.shell.notifications.queueDepth }, "the ordinary box waits in the queue")
            r.assertGlassMatchesBelief("the emergency over a menu with a box beneath")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ the wheel

    /**
     * A preview behind the wheel (`paintSwitcherFrame`'s retire): the previewed window is painted
     * whole and the wheel's panel over it, so on 0.63 its rows' records lay under the panel and
     * every rect that touched one was refused. A row's short string beside the panel still
     * ships as a draw; no proof is refused for a stale record.
     */
    @Test
    fun aPreviewBehindTheWheelLeavesNoProofMiss(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.register(Rows(r.text, wide = true, id = "rows", tag = "Ra"))
            r.shell.register(Rows(r.text, wide = true, id = "other", tag = "Ob"))
            r.up("other")
            r.shell.services.runOnShell { r.shell.services.openWindow("rows", null) }
            r.calm("open rows")
            r.shell.postGesture(EvenHubMsg.EV_RING_LONG_PRESS)       // the chord opens the wheel (§1.3)
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.calm("the wheel")
            assertTrue(r.shell.switcherIsOpen, "the wheel is up")
            // each notch previews the next entry (Main, rows, other): three different pictures, so
            // the faces are at rest only after a whole turn
            val preview = r.read("a notch of the wheel", limit = 9, close = {}) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "notch") }
            val panel = r.shell.layout.switcherPanel
            assertTrue(preview.misses.none { Regex("proof=[1-9]").containsMatchIn(it) }, "no rect was tried against a record the panel covers: ${preview.misses} ${preview.shapes()}")
            val beside = preview.flushes.flatMap { it.ops }.filterIsInstance<DisplayOp.DrawText2>()
                .filter { it.y >= panel.y && it.y < panel.bottom - 16 && maxOf(it.xL, it.xR) < panel.x - 100 }
            assertTrue(beside.isNotEmpty(), "a short string beside the panel $panel ships as a draw: ${preview.shapes()} misses ${preview.misses}")
            r.assertGlassMatchesBelief("the preview behind the wheel")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ a content repaint

    /**
     * A window opened from Main (`paintContentOf`'s retire): the tap's handler commits the window,
     * which paints it, and the shell paints the content again — on 0.63 every string of the open
     * went out twice (2026-11-10 18:33:15 on glass: eight strings twice behind a 1,970 B base).
     * A list, a document and a canvas.
     */
    @Test
    fun aWindowOpenedFromMainDrawsEachStringOnce(): Unit = virtualTest {
        for (kind in listOf("rows", "doc", "canvas")) {
            val r = rig()
            try {
                r.shell.register(when (kind) { "rows" -> Rows(r.text, wide = true); "doc" -> Doc(r.text); else -> Canvas(r.text) })
                r.up(open = null)                                     // Main, its cursor on the one window
                val open = r.read("$kind opened from Main", close = { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "back to Main") }) { r.gesture(EvenHubMsg.EV_CLICK, "tap") }
                assertEquals(kind, r.shell.currentWindowId(), "the window is open")
                open.say("$kind opened from Main")
                val drawn = open.groups.filter { it.draws.isNotEmpty() }
                assertTrue(drawn.sumOf { it.texts.size } >= 6, "$kind: the window's strings ship as draws: ${open.shapes()} misses ${open.misses}")
                assertTrue(drawn.all { it.repeats().isEmpty() }, "$kind: no draw twice in a group: ${drawn.map { it.repeats() }.filter { it.isNotEmpty() }}")
                r.assertGlassMatchesBelief("$kind, opened from Main")
            } finally { r.close() }
        }
    }

    /**
     * Notches in one frame (`paintOptimisticLens`'s retire): the lens repaint is posted one
     * message behind its notch, and with the window full several land before anything is
     * assembled — the slow link's ordinary case. On 0.63 the lens band then held every repaint's
     * strings.
     */
    @Test
    fun notchesInOneFrameLeaveOneLens(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.register(Rows(r.text, wide = true))
            r.up()
            repeat(3) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "warm"); r.gesture(EvenHubMsg.EV_SCROLL_TOP, "warm back") }
            // three notches take the three slots; their three lens repaints wait in one frame
            val frame = r.inOneFrame("three notches", inFlight = 3, { repeat(3) { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) } })
            val lens = r.shell.layout.lens
            val own = frame.groups.filter { it.delta.box.overlaps(lens) && it.delta.box.y >= lens.y && it.delta.box.bottom <= lens.bottom }
            assertTrue(own.any { g -> g.texts.any { it.startsWith("Row 3") } }, "the lens band ships as a base and the draws of the row it stopped on: ${frame.shapes()} misses ${frame.misses}")
            assertTrue(own.all { it.repeats().isEmpty() }, "no draw twice in the lens's group: ${own.map { it.repeats() }.filter { it.isNotEmpty() }} in ${frame.shapes()}")
            assertTrue(frame.noFailedProof(), "no proof refused: ${frame.misses} ${frame.shapes()}")
            r.assertGlassMatchesBelief("three notches in one frame")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ whole-surface paints

    /**
     * Exclusive mode entered from a menu commit, Music Mode's shape (`paintExclusiveFull`'s
     * retire): the commit's handler enters the mode, which paints the whole panel, and the shell's
     * commit path then composes the content — which in that mode is the whole panel again. On
     * 0.63 the entry shipped each string twice.
     */
    @Test
    fun anExclusiveEntryFromAMenuCommitDrawsEachStringOnce(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.register(Stage(r.text))
            r.up("stage")
            val entry = r.read("the commit that enters the whole-panel mode",
                close = { r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "leave") }) {
                r.gesture(EvenHubMsg.EV_CLICK, "the menu"); r.gesture(EvenHubMsg.EV_CLICK, "commit")
            }
            assertTrue(r.shell.exclusiveMode, "the mode is on")
            entry.say("the whole-panel mode entered from a menu")
            val whole = entry.flushes.filter { it.label == "EXCLUSIVE" }
            val drawn = whole.flatMap(::groupsOf)
            for (s in Stage.STRINGS) assertEquals(1, drawn.sumOf { g -> g.texts.count { it == s } }, "'$s' ships as one draw: ${whole.map(::shape)} misses ${entry.misses}")
            assertTrue(drawn.all { it.repeats().isEmpty() }, "no draw twice in a group: ${drawn.map { it.repeats() }.filter { it.isNotEmpty() }}")
            r.assertGlassMatchesBelief("the whole-panel mode, entered from a menu")
        } finally { r.close() }
    }

    /**
     * Silent mode entered in the frame that painted Main (`enterSilent`'s retire — one of the four
     * `SilentMode.paintAll` sites): the silent surface is black but for its clock, and every rect
     * of it would be tried against the strings Main had just recorded there.
     */
    @Test
    fun silentEnteredInTheFrameThatPaintedMainLeavesNoFailedProof(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.register(Rows(r.text, wide = true))
            r.up(open = null)                                         // Main
            repeat(2) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "warm"); r.gesture(EvenHubMsg.EV_SCROLL_TOP, "warm back") }
            val frame = r.inOneFrame("a repaint of Main, then silent", inFlight = 3, {
                repeat(3) { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }      // the three slots
                r.shell.requestRepaint()                              // Main painted whole: its strings are this frame's records
                r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)       // back from Main is silent mode
            })
            val silent = frame.flushes.filter { it.label == "SILENT" }
            assertTrue(silent.isNotEmpty(), "the silent surface shipped: ${frame.shapes()}")
            assertTrue(silent.none { f -> f.ops.any(::isDraw) }, "nothing of Main is drawn onto the silent surface: ${silent.map(::shape)}")
            assertTrue(frame.noFailedProof(), "the silent surface is not tried against Main's strings: ${frame.misses} ${frame.shapes()}")
            r.assertGlassMatchesBelief("silent, entered in the frame that painted Main")
        } finally { r.close() }
    }

    /**
     * RB-3: two repaints of one band of the whole-panel mode in ONE frame (`paintExclusiveDelta`).
     * The window fills the band and draws it again; nothing dropped what the earlier paint of the
     * same frame recorded there, so the band held both paints' records: a string that changed
     * left its old ink in the proof's surface where the truth is black (`proof`, for a
     * disagreement that is not the cache's, and the band as pixels), and one that did not change
     * shipped twice. The shell now drops, after the window's paint, the OLDER records under each
     * rect the paint returned.
     * A repaint that is not a gesture's may hold two of the three slots: the first two repaints take
     * them, the third and fourth share the frame. In an anti-aliased face (`SoftText`): in the
     * rig's solid-glyph face one word's ink can lie wholly inside the next one's and prove by
     * accident. Mutation watched: the drop removed.
     */
    @Test
    fun twoRepaintsOfAWholePanelModesBandInOneFrameLeaveOneSetOfRecords(): Unit = virtualTest {
        val r = rig(base = SoftText())
        try {
            val w = Ticker(r.text)
            r.shell.register(w)
            r.up("ticker")
            r.gesture(EvenHubMsg.EV_CLICK, "enter the mode")
            assertTrue(r.shell.exclusiveMode, "the mode is on")
            // every word has been drawn, and the faces have what they draw
            repeat(2 * Ticker.WORDS.size) { r.shell.services.requestRender(w); r.calm("warm") }
            val one = r.step("one repaint") { r.shell.services.requestRender(w) }
            val band = w.band(r.shell.layout.safe)
            assertTrue(one.groups.any { it.delta.box.overlaps(band) && w.word in it.texts }, "the shape guard: a repaint of the band ships its word as a draw: ${one.shapes()} misses ${one.misses}")
            val p0 = w.paints
            val frame = r.inOneFrame("four repaints of the band", inFlight = 2, { repeat(4) { r.shell.services.requestRender(w) } })
            assertEquals(p0 + 4, w.paints, "the band was painted four times")
            frame.say("two repaints of one band in one frame")
            assertTrue(frame.flushes.isNotEmpty(), "the frame shipped")
            assertTrue(frame.noFailedProof(), "the band is not tried against the earlier paint's strings: ${frame.misses} ${frame.shapes()}")
            val own = frame.groups.filter { it.delta.box.overlaps(band) }
            // (the label did not change, so its cells are not sent at all: what ships is the word's rect)
            val words = own.flatMap { it.texts }.filter { it in Ticker.WORDS }
            assertEquals(listOf(w.word), words, "the band ships the last paint's word as one draw, and no earlier paint's: ${frame.shapes()}")
            assertTrue(own.all { it.repeats().isEmpty() }, "no draw twice in a group: ${own.map { it.repeats() }.filter { it.isNotEmpty() }} in ${frame.shapes()}")
            r.assertGlassMatchesBelief("two repaints of one band in one frame")
        } finally { r.close() }
    }

    /**
     * RB-6 (0.64 R1): silent mode with its small notice shown, and a setting that repaints the
     * silent surface arrives (a synced record: the silent clock's size; a restyle and the Cached
     * text row end in the same arm of `composeFullSurface`). That arm cleared the whole panel,
     * painted the clock and returned: the shown box was cleared with the rest and nothing painted
     * it again — it is neither animating nor lifted, which are the pump's two reasons to — so it
     * was gone from the glass up to its 5 s early. Every sibling of the arm (`enterSilent`, the 5 s
     * tick, the quiet furl's end, the whole-panel mode's repaint) paints the box after its clear.
     *
     * One loop sample reads "a notice is up" and "its box is on the surface" together. A run that
     * took longer than the notice's 5 s finds no notice and CANNOT decide: it says so and shows
     * another notice (three times at most), so a slow run does not fail for the tick's reason.
     * Mutation watched: the repaint removed from the arm.
     */
    @Test
    fun aSettingThatRepaintsTheSilentSurfaceLeavesItsShownNoticeUp(): Unit = virtualTest {
        val r = rig()
        try {
            r.shell.register(Rows(r.text, wide = true))
            r.up(open = null)                                         // Main
            val entered = r.step("back from Main is silent mode") { r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK) }
            assertTrue(entered.flushes.any { it.label == "SILENT" }, "the silent surface is up: ${entered.shapes()}")
            var size = "large"                                        // the default; each attempt moves it
            var decided = false
            for (attempt in 1..3) {
                r.shell.postNotice(Notifications.Notice("SMS · TEST", "t$attempt", "a body", "12:00"))
                r.calm("the small box, shown")
                fun read(): List<Int> {
                    val box = r.shell.notifications.boxRect(r.shell.layout, true) ?: return listOf(0, 0)
                    val g = r.shell.comp.composed
                    var lit = 0
                    for (y in box.y until box.bottom) for (x in box.x until box.right) if (g[x, y] != 0) lit++
                    return listOf(1, lit)
                }
                val before = r.sample("the box before the setting") { read() }
                size = if (size == "medium") "large" else "medium"
                val to = size
                r.shell.updateSettings { it.copy(silentClock = to) }
                r.calm("the silent clock's size changed")
                val after = r.sample("the box after the setting") { read() }
                if (before[0] == 0 || after[0] == 0) {
                    println("OverlayCachedPaintTest: attempt $attempt: the harness outran the notice's 5 s (up before ${before[0]}, after ${after[0]}) — undecided, again")
                    continue
                }
                assertTrue(before[1] > 0, "the shape guard: the small box is on the surface before the setting arrives")
                assertTrue(after[1] > 0, "the notice is still up and its box is still on the surface after the silent surface was repainted (${before[1]} px of it lit before, ${after[1]} after)")
                decided = true
                break
            }
            assertTrue(decided, "undecided, which is not a verdict on the repaint: the harness outran the notice's 5 s three times")
            r.assertGlassMatchesBelief("the silent surface repainted under a shown notice")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ a canvas's split fill

    private suspend fun canvasRig(contract: Int, varied: Boolean = false): Pair<Rig, Canvas> {
        val r = rig(contract)
        val c = Canvas(r.text, varied)
        r.shell.register(c)
        r.up("canvas")
        r.shell.updateSettings { it.copy(slideFill = "split") }
        r.calm("split fills")
        // the header's digits and the lines' are drawn before anything is read
        repeat(4) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "warm") }
        repeat(4) { r.gesture(EvenHubMsg.EV_SCROLL_TOP, "warm back") }
        return r to c
    }

    /**
     * The strip a canvas's translation exposes goes out blank and is filled a message later
     * (`Slide fill = split`); the canvas has just painted it, so its strings are recorded over
     * black (the `retire(exposed)` in `paintCanvasOf`): the blank ships as a small delta, and the
     * cached path would be tried against the strip's records and refused. Both contracts.
     */
    @Test
    fun aCanvasNotchUnderSplitFillLeavesNoFailedProof(): Unit = virtualTest {
        for (contract in intArrayOf(0, 2)) {
            val (r, c) = canvasRig(contract)
            try {
                val top = c.top
                val notch = r.step("a notch") { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
                assertEquals(top + 2, c.top, "the canvas moved two lines")
                assertTrue(notch.flushes.size >= 2 && notch.flushes.first().ops.any { it is DisplayOp.Copy || it is DisplayOp.CopyPair },
                    "contract $contract: the notch is a translation and its strip follows in a second flush: ${notch.shapes()}")
                assertTrue(notch.noFailedProof(), "contract $contract: the blank strip is not tried against the strings the canvas drew there: ${notch.misses} ${notch.shapes()}")
                r.assertGlassMatchesBelief("contract $contract: a canvas notch, split")
            } finally { r.close() }
        }
    }

    /**
     * POP P7 (P6e's second review, finding 1): a canvas moved under a notice still in its grace — the box at the content's
     * plane (Global Depth 8), so the moved rect is split by pieces of ONE disparity: the move goes out as one copy, and the
     * glass is the truth on both lenses. Watched red with the copy's rule taken back (`Compositor.declareShift`: a rect split
     * by any region was damage).
     */
    @Test
    fun aCanvasMovedUnderANoticeInItsGraceIsOneCopyAndTheGlassIsTruth_P7(): Unit = virtualTest {
        val (r, c) = canvasRig(contract = 2)
        try {
            r.shell.graceByHand = true
            r.shell.postNotice(longNotice()); r.calm("the box, in its grace")
            assertTrue(r.sample("the box") { r.shell.notifications.active && !r.shell.notifications.focused }, "the box is up without focus")
            val box = boxRectOf(r, "the box")
            val content = r.sample("content") { r.shell.comp.planes.filter { it.rect != box }.map { it.disparity }.toSet() }
            assertEquals(setOf(8), content, "the content at Global Depth 8")
            assertEquals(8, boxPlane(r, box, "in its grace").first, "the box in its grace at the content's plane")
            val top = c.top
            val notch = r.step("a notch under the box") { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
            assertEquals(top + 2, c.top, "the notch went to the canvas (the grace keeps it the window's)")
            val copies = notch.flushes.first().ops.filter { it is DisplayOp.Copy || it is DisplayOp.CopyPair }
            assertEquals(1, copies.size, "the move is one copy: ${notch.shapes()}")
            val src = copies.single().let { if (it is DisplayOp.Copy) it.src else (it as DisplayOp.CopyPair).srcL }
            assertTrue(src.y < box.bottom && box.y < src.bottom, "the copy's rows run under the box ($src, the box $box): ${notch.shapes()}")
            r.assertGlassIsTruth("a canvas moved under the box in its grace")
        } finally { r.close() }
    }

    /** Two notches back to back under a split fill (the `retire` before a canvas's paint in
     *  `paintCanvasOf`): the second notch first lands the strip the first one owes — a whole
     *  canvas paint — and then paints the canvas again. */
    @Test
    fun twoCanvasNotchesUnderSplitFillDrawEachStringOnce(): Unit = virtualTest {
        val (r, c) = canvasRig(contract = 2)
        try {
            val top = c.top
            val both = r.step("two notches") {
                r.shell.services.runOnShell { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
            }
            assertEquals(top + 4, c.top, "the canvas moved four lines")
            val drawn = both.groups.filter { it.draws.isNotEmpty() }
            assertTrue(drawn.isNotEmpty(), "the notches ship draws: ${both.shapes()} misses ${both.misses}")
            assertTrue(drawn.all { it.repeats().isEmpty() }, "no draw twice in a group: ${drawn.map { it.repeats() }.filter { it.isNotEmpty() }} in ${both.shapes()}")
            r.assertGlassMatchesBelief("two canvas notches, split")
        } finally { r.close() }
    }

    /**
     * A notch and the fill it owes in one frame (`applyCanvasFill`'s retire): the notch paints the
     * canvas and leaves its strip owed, and the owed fill — a message behind — paints the whole
     * canvas again before anything is assembled. One notch at a time, each with its fill behind
     * it: the first notch, its fill and the second notch take the three slots; the second's fill,
     * the third notch and the third's fill then wait in one frame.
     */
    @Test
    fun aCanvasNotchAndItsOwedFillInOneFrameDrawEachStringOnce(): Unit = virtualTest {
        val (r, c) = canvasRig(contract = 2)
        try {
            val top = c.top
            val notch = { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
            val frame = r.inOneFrame("a notch and its fill", inFlight = 3, notch, notch, notch)
            assertEquals(top + 6, c.top, "the canvas moved six lines")
            val drawn = frame.groups.filter { it.draws.isNotEmpty() }
            assertTrue(drawn.any { g -> g.texts.any { it == "top ${c.top}" } }, "the frame ships the header as a draw: ${frame.shapes()} misses ${frame.misses}")
            assertTrue(drawn.all { it.repeats().isEmpty() }, "no draw twice in a group: ${drawn.map { it.repeats() }.filter { it.isNotEmpty() }} in ${frame.shapes()}")
            r.assertGlassMatchesBelief("a canvas notch and its fill in one frame")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ a canvas that moves under a floating surface (0.64 R1, RB-2 and RB-N1)

    /**
     * THE SHAPE GUARD of the three pins below: does a move of [lines] lines split at all? Read on
     * the loop, the way `paintCanvasOf` reads it: the content as the shell holds it now — the canvas
     * and whatever floats on it — against the canvas [lines] lines on, through the shell's own
     * detector and its floor. Returns the strip the move exposes (the larger one the moved block
     * does not cover, in panel coordinates), or an empty rect when no move is elected. The rig's
     * lines differ by a digit and a floating box breaks the block in two, so a scene that elects no
     * move is possible (a one-line move under a three-line box, modeled) and would make its pin pass
     * with the fix removed.
     */
    private suspend fun stripAMoveExposes(r: Rig, c: Canvas, lines: Int, what: String): Rect = r.sample(what) {
        val content = r.shell.layout.content
        val region = Rect(0, 0, content.w, content.h)
        val prev = Gray8(content.w, content.h).also { it.blit(r.shell.comp.composed, content, 0, 0) }
        val next = Gray8(content.w, content.h)
        val top = c.top
        c.top = top + lines
        try { (c.view() as WindowView.CanvasView).paint(next, region) } finally { c.top = top }
        // stage P2: the shell maps a canvas painted under an open menu through the dim before it reads the move
        // (`Shell.paintCanvasOf`), so the scene's model does too — dimmed against dimmed
        if (r.shell.menuIsOpen && r.shell.comp.v2) wm.damage.core.shell.PopoverDim.apply(next, region)
        val moved = CanvasShift.detect(prev, region, next, region, minRun = maxOf(32, content.h / 8))
        if (moved == null) Rect(0, 0, 0, 0) else {
            val dst = moved.second
            val above = Rect(content.x, content.y, content.w, dst.y)
            val below = Rect(content.x, content.y + dst.bottom, content.w, content.h - dst.bottom)
            if (above.h >= below.h) above else below
        }
    }

    private fun assertTheSceneSplits(strip: Rect, box: Rect, what: String) {
        assertTrue(strip.w * strip.h >= Slide.SPLIT_FILL_PX && strip.overlaps(box),
            "$what — the shape guard: the move is elected as a translation and the strip it exposes ($strip) is one the shell would send blank, with rows of the box $box in it")
    }

    private val oneRow = MenuSurface.Spec("", listOf(MenuSurface.Item("Dismiss")), onCommit = {})

    /** Stage P2: the content on the composed surface outside the open menu's [box] reads no level above the dim table's top. */
    private suspend fun assertDimmedOnTheSurface(r: Rig, box: Rect, what: String) {
        val top = wm.damage.core.shell.PopoverDim.TABLE.max()
        val m = r.sample(what) { brightestOutside(r.shell.comp.composed, r.shell.layout.content, box) }
        assertTrue(m <= top, "$what: the canvas under the open menu is dimmed — level $m outside the box, the table's top $top")
    }

    /** The menu is open and its top rule stands whole on the composed surface (one loop sample). */
    private suspend fun assertTheMenuStandsOnTheCanvas(r: Rig, box: Rect, what: String) {
        val seen = r.sample(what) {
            val g = r.shell.comp.composed
            listOf(if (r.shell.menuIsOpen) 1 else 0, (box.x until box.right).count { x -> g[x, box.y] != Level.DIM },
                (box.x until box.right).firstOrNull { x -> g[x, box.y] != Level.DIM } ?: -1)
        }
        assertEquals(1, seen[0], "$what: the menu is open")
        assertEquals(0, seen[1], "$what: the menu's top rule (row ${box.y}, x ${box.x}..${box.right - 1}) is on the surface; ${seen[1]} of its pixels are not the rule's, the first at x=${seen[2]}")
    }

    /**
     * RB-2: a canvas moves by itself (a lyric line, a terminal's output) while a menu is open over
     * it, under a split fill. The box in the previous frame breaks the moved block, the strip the
     * move exposes holds rows of the box, and that strip went out blank with its content owed: the
     * owed fill then painted the whole canvas over the open menu and nothing painted the menu again
     * — a menu that takes input and is not on the glass, and whose under-snapshot holds the blank
     * rows. Nothing splits while a surface floats on the content (`paintCanvasOf`).
     * Mutations watched: a menu not counted as a floating surface (the rule is gone from the
     * surface); the split left in `paintCanvasOf` alone (the one-flush count — the run behind the
     * split composes and puts the frame right a flush later).
     */
    @Test
    fun aCanvasThatMovesUnderAnOpenMenuLeavesTheMenuOnTheGlass(): Unit = virtualTest {
        val (r, c) = canvasRig(contract = 2)
        try {
            r.shell.services.runOnShell { r.shell.services.openMenu(oneRow, null) }; r.calm("the menu")
            assertTrue(r.shell.menuIsOpen, "the menu is up")
            val box = r.overlayBox("the menu")
            // P2F (the first review's gap 2): the dim checked before the scene is read — a canvas painted again under the
            // menu and not mapped fails here, by name, not at the shape guard below (whose model dims its next frame)
            assertDimmedOnTheSurface(r, box, "the menu opened over the canvas")
            assertTheSceneSplits(stripAMoveExposes(r, c, 2, "the scene"), box, "a two-line move under a one-row menu")
            val top = c.top
            val moved = r.step("the canvas moved under the menu") { r.shell.services.runOnShell { c.top += 2; r.shell.services.requestRender(c) } }
            assertEquals(top + 2, c.top, "the canvas moved two lines")
            moved.say("a canvas that moved two lines under an open menu")
            assertTheMenuStandsOnTheCanvas(r, box, "the canvas moved two lines under the open menu")
            // stage P2: the canvas painted again under the open menu is dimmed — no level above the table's 7 outside
            // the box (watched: the canvas not mapped before its move is read)
            assertDimmedOnTheSurface(r, box, "the canvas moved under the open menu")
            // the strip was not sent blank first: the move is ONE flush of the content. With the split
            // left in `paintCanvasOf` the run behind it still puts the frame right (it composes), and
            // only this count says the strip went out blank under the menu a flush earlier
            val content = r.shell.layout.content
            val ofContent = moved.flushes.filter { f -> f.ops.any { it is DisplayOp.Delta && it.box.overlaps(content) } }
            assertEquals(1, ofContent.size, "the move under the menu is one flush of the content, its strip not sent blank first: ${moved.shapes()}")
            r.assertGlassMatchesBelief("a canvas that moved under an open menu")
            // ...and what the menu covers is the canvas as it is now: a cancel puts back no blank row
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel")
            assertEquals(0, canvasDiffers(r, c, box, "the menu, cancelled"), "the cancel put the canvas back under the menu's box $box")
            r.assertGlassMatchesBelief("the menu cancelled over the moved canvas")
        } finally { r.close() }
    }

    /**
     * RB-2's other way in: the canvas moves and splits with nothing floating, and a menu opens off
     * a message that was queued AHEAD of the owed fill's own (an async completion; the wheel's
     * chord). The fill then painted the canvas over the menu. The posted run composes instead when
     * a surface floats by then: the content, then whatever floats on it.
     * Mutations watched: the run always taking the bare fill; a menu not counted as a floating
     * surface.
     */
    @Test
    fun aMenuOpenedBetweenACanvasMoveAndItsOwedFillStaysOnTheGlass(): Unit = virtualTest {
        val (r, c) = canvasRig(contract = 2)
        try {
            repeat(2) {                                               // the menu's face has drawn its label
                r.shell.services.runOnShell { r.shell.services.openMenu(oneRow, null) }; r.calm("the menu, warm")
                r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel")
            }
            val top = c.top
            val n0 = r.all().size
            // in one message, so the order behind it is the test's: the repaint, then the menu, and the
            // owed fill's run — which the repaint posts — third
            r.shell.services.runOnShell {
                c.top += 2
                r.shell.services.requestRender(c)
                r.shell.services.runOnShell { r.shell.services.openMenu(oneRow, null) }
            }
            r.calm("a move, then a menu, then the owed fill")
            assertEquals(top + 2, c.top, "the canvas moved two lines")
            assertTrue(r.all().drop(n0).any { f -> f.ops.any { it is DisplayOp.Copy || it is DisplayOp.CopyPair } },
                "the shape guard: the move went out as a translation: ${r.all().drop(n0).map(::shape)}")
            val box = r.overlayBox("the menu")
            assertTheMenuStandsOnTheCanvas(r, box, "a menu opened ahead of the owed fill")
            r.assertGlassMatchesBelief("a menu opened between a canvas move and its owed fill")
            r.gesture(EvenHubMsg.EV_DOUBLE_CLICK, "cancel")
            assertEquals(0, canvasDiffers(r, c, box, "the menu, cancelled"), "the cancel put the canvas back under the menu's box $box")
        } finally { r.close() }
    }

    /** How many pixels of the composed surface over [over] are not the canvas's own, painted fresh
     *  into a scratch surface — one loop sample. */
    private suspend fun canvasDiffers(r: Rig, c: Canvas, over: Rect, what: String): Int = r.sample(what) {
        val content = r.shell.layout.content
        val fresh = Gray8(content.w, content.h)
        (c.view() as WindowView.CanvasView).paint(fresh, Rect(0, 0, content.w, content.h))
        val g = r.shell.comp.composed
        var n = 0
        for (y in over.y until over.bottom) for (x in over.x until over.right) if (g[x, y] != fresh[x - content.x, y - content.y]) n++
        n
    }

    /**
     * RB-N1: the same root under a notice that is FURLING. The canvas moves inside the furl; the
     * strip went out blank; the box then captured its under-snapshot with the blank rows in it; the
     * owed fill painted the canvas and left that snapshot standing (a furl owns its snapshot strip
     * by strip and is not lifted) — and the furl put black back over the fresh canvas, strip by
     * strip. Belief, glass and truth agreed on the black patch, so no check reported it.
     * The answers are held so the furl cannot step before the move: the three notches of the box
     * take the three slots, the dismissal starts the furl, the canvas moves.
     * Mutation watched: a furling notice not counted as a floating surface.
     */
    @Test
    fun aCanvasThatMovesUnderAFurlingNoticeIsNotLeftWithABlackPatch(): Unit = virtualTest {
        val (r, c) = canvasRig(contract = 2)
        try {
            fun notice() = Notifications.Notice("SMS · TEST", "t1", (1..9).joinToString(" ") { "part $it of a long message body" }, "12:00")
            r.shell.postNotice(notice())
            r.until(15_000, { "the box took focus after its grace" }) { r.shell.notifications.focused }
            r.calm("the box, focused")
            repeat(4) { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "warm") }
            repeat(4) { r.gesture(EvenHubMsg.EV_SCROLL_TOP, "warm back") }
            val box = r.sample("the box") { r.shell.notifications.boxRect(r.shell.layout, false) ?: Rect(0, 0, 0, 0) }
            assertTrue(box.w > 0, "the box is up")
            assertTheSceneSplits(stripAMoveExposes(r, c, 2, "the scene"), box, "a two-line move under a three-line notice")
            val top = c.top
            r.inOneFrame("a dismissal, then a canvas move inside its furl", inFlight = 3,
                { repeat(3) { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) } },      // three notches of the box: the three slots
                { r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK) },                     // dismissed: the furl begins and cannot step
                { c.top += 2; r.shell.services.requestRender(c) })                       // the canvas moves by itself
            assertEquals(top + 2, c.top, "the canvas moved two lines")
            assertTrue(!r.sample("the notice") { r.shell.notifications.active }, "the notice is gone")
            assertEquals(0, canvasDiffers(r, c, box, "where the notice stood"), "where the notice stood ($box) the surface is the canvas, with no row the furl put back from a blank strip")
            r.assertGlassMatchesBelief("a canvas that moved under a furling notice")
        } finally { r.close() }
    }

    /**
     * RB-2's wheel term (the R1 verify stage; the build named it unpinned). The wheel is open and
     * the entry it previews is the canvas itself; the canvas then moves by itself. The panel in the
     * previous frame breaks the moved block exactly as a menu's box does, the strip went out blank,
     * and the owed fill painted the FOCUSED canvas over the content — the wheel's panel included,
     * with nothing to paint the panel again while the wheel still took input. Nothing splits while
     * the wheel floats on the content (`surfaceFloats`).
     * One notch of the wheel moves its cursor from Main to the canvas (the rig holds one window, so
     * the wheel opens on Main), and the preview settles on it. The canvas's lines end in words of
     * their own here: with the plain lines (a digit apart) and a panel 176 rows tall in the previous
     * frame, "no move" out-votes a two-line move and nothing splits on either tree (watched: the
     * shape guard below failed with an empty strip).
     * THE SHAPE GUARDS: the canvas is what stands beside the panel before the move, and the move
     * is one the shell would split ([stripAMoveExposes]).
     * Mutation watched: the wheel not counted as a floating surface (the panel's pixels are the canvas's).
     */
    @Test
    fun aCanvasThatMovesUnderTheWheelLeavesTheWheelOnTheGlass(): Unit = virtualTest {
        val (r, c) = canvasRig(contract = 2, varied = true)
        try {
            r.shell.postGesture(EvenHubMsg.EV_RING_LONG_PRESS)       // the chord opens the wheel (§1.3)
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.calm("the wheel")
            assertTrue(r.shell.switcherIsOpen, "the wheel is up")
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "the wheel's cursor on the canvas")
            val panel = r.shell.layout.switcherPanel
            val content = r.shell.layout.content
            val beside = Rect(content.x, content.y, panel.x - content.x - 8, content.h)
            assertEquals(0, canvasDiffers(r, c, beside, "the preview"), "the shape guard: the wheel previews the canvas — beside the panel the surface is the canvas's")
            assertTheSceneSplits(stripAMoveExposes(r, c, 2, "the scene"), panel, "a two-line move under the wheel")
            fun panelPixels(): List<Int> {
                val g = r.shell.comp.composed
                val out = ArrayList<Int>(panel.w * panel.h + 1)
                out.add(if (r.shell.switcherIsOpen) 1 else 0)
                for (y in panel.y until panel.bottom) for (x in panel.x until panel.right) out.add(g[x, y])
                return out
            }
            val before = r.sample("the wheel's panel before the move") { panelPixels() }
            val top = c.top
            val moved = r.step("the canvas moved under the wheel") { r.shell.services.runOnShell { c.top += 2; r.shell.services.requestRender(c) } }
            assertEquals(top + 2, c.top, "the canvas moved two lines")
            moved.say("a canvas that moved two lines under the wheel")
            val after = r.sample("the wheel's panel after the move") { panelPixels() }
            assertEquals(1, after[0], "the wheel is still open")
            val changed = (1 until before.size).count { before[it] != after[it] }
            assertEquals(0, changed, "the wheel's panel $panel stands on the surface as it did before the canvas moved under it ($changed of its pixels changed)")
            assertEquals(0, canvasDiffers(r, c, beside, "beside the panel, after"), "and beside it the canvas is the moved one")
            r.assertGlassMatchesBelief("a canvas that moved under the wheel")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ the rig's own rest

    /**
     * The rig's rest sees a count reading (0.64 R1; review 1a, RD-N1). A reading of the cache count
     * (op 1) is out and has not answered; a window then draws a face the atlas does not hold, and
     * its cache write waits behind the reading (`Shell.pumpAtlas` holds both write lanes under
     * one). The shell reads idle throughout — a reading is no part of quiescence — and the atlas's
     * marks do not move for a face that is only queued. Before this round [Rig.calm] answered "at
     * rest" here, with a cache write owed, and [Rig.read] then took its read a pass early.
     * Decided without a clock in the passing direction: while the reading is held the spy's two
     * counts differ, so `calm` cannot return at all; the 200 ms are only how long the tree before
     * the fix is given to return (it did, inside them).
     */
    @Test
    fun theRigIsNotAtRestWhileACountReadingIsOut(): Unit = runBlocking {   // real time: the rig's wait runs in a second coroutine; a stepped wait may not run inside a scheduled task
        val r = rig()
        try {
            val one = Odd(r.text, "odd", FontSpec(Face.MONO, 20)); val two = Odd(r.text, "odder", FontSpec(Face.MONO, 24))
            r.shell.register(Rows(r.text, wide = true)); r.shell.register(one); r.shell.register(two)
            r.up()
            val gate = CompletableDeferred<Unit>()
            r.spy.holdCounts = gate
            r.shell.services.runOnShell { r.shell.services.openWindow("odd", null) }
            // the first face's cache write is acked and its reading is asked: held, so this stands once seen
            r.until(15_000, { "a count reading is asked after the first face's cache write and has not answered — ${r.shell.quiescenceReport()}" }) {
                r.spy.countsAsked.get() > r.spy.countsAnswered.get() }
            val writes = r.all().count { it.label == "ATLAS" }
            r.shell.services.runOnShell { r.shell.services.openWindow("odder", null) }
            r.settle("the second face, drawn by the host")
            val rested = CompletableDeferred<Unit>()
            val waiting = launch { r.calm("a count reading out"); rested.complete(Unit) }
            delay(200)
            val early = rested.isCompleted
            // the scene itself: nothing was written to the cache under the reading, and the second face is still the host's
            val heldBack = r.all().count { it.label == "ATLAS" } == writes && two.font !in r.shell.cachedFontsLive
            gate.complete(Unit)
            waiting.join()
            assertTrue(heldBack, "the second face's cache write waited behind the reading that had not answered")
            assertTrue(!early, "the rig did not call itself at rest with a count reading out and a cache write waiting behind it")
            assertTrue(two.font in r.shell.cachedFontsLive && r.all().count { it.label == "ATLAS" } > writes,
                "once the reading answered the owed write went out and the second face is live: ${r.shell.cachedFontsLive}")
            r.assertGlassMatchesBelief("after the held reading")
        } finally { r.close() }
    }

    /**
     * The rig's rest sees a read-back the shell has not applied yet (0.64 R1; review 1a, RB-7). The
     * transport has answered the cache read-back — the spy's two counts agree — and the shell's
     * coroutine has not yet posted the run that puts the new face live: a stall of the pool thread
     * between `cacheCheck()` returning and `post`. Nothing the spy can count sits on the shell's
     * side of that call, so the rest reads the shell's own flags, on the loop
     * (`Shell.cacheWorkInFlight`). Before it `calm` returned here with a `goLive` still to come,
     * and the next held frame counted a flush that was not the pin's.
     * Mutations watched (`research/mutations-76-r1.json`, R1c-01 and -02): the getter answering
     * false, and its read-back term removed.
     */
    @Test
    fun theRigIsNotAtRestWhileAReadBackIsNotYetApplied(): Unit = runBlocking {   // real time: the rig's wait runs in a second coroutine; a stepped wait may not run inside a scheduled task
        val r = rig()
        try {
            val one = Odd(r.text, "odd", FontSpec(Face.MONO, 20))
            r.shell.register(Rows(r.text, wide = true)); r.shell.register(one)
            r.up()
            val gate = CompletableDeferred<Unit>()
            val answered = r.spy.checksAnswered.get()
            r.spy.stallChecks = gate
            r.shell.services.runOnShell { r.shell.services.openWindow("odd", null) }
            // the face's cache write is acked and its read-back answered by the transport: stalled, so this stands once seen
            r.until(15_000, { "the read-back of the new face's cache write was answered by the transport — ${r.shell.quiescenceReport()}" }) {
                r.spy.checksAnswered.get() > answered }
            assertTrue(one.font !in r.shell.cachedFontsLive, "its answer is not applied: the face is not live yet")
            val rested = CompletableDeferred<Unit>()
            val waiting = launch { r.calm("a read-back not yet applied"); rested.complete(Unit) }
            delay(200)
            val early = rested.isCompleted
            gate.complete(Unit)
            waiting.join()
            assertTrue(!early, "the rig did not call itself at rest between a read-back's answer and the run that applies it")
            assertTrue(one.font in r.shell.cachedFontsLive, "applied, the face is live: ${r.shell.cachedFontsLive}")
            r.assertGlassMatchesBelief("after the stalled read-back")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ Main's lens

    /**
     * Main's lens on a row with a progress and a detail too long for the band (the design pass's
     * question 4; `MainSurface.paintLens`). Until 0.64 the detail ran 12 px into the first
     * progress block, which is filled after it, with its continuation mark under that block: the
     * glyphs under the block keep the band out of the cache (2,362 B of pixels here; two 2.2 KB
     * paints of Main on glass on 2026-11-10 are read as this, inferred) and the cut had no mark.
     * And with no progress the detail ran to the band's edge with its mark in the rail's
     * columns, where the next full repaint cleared it.
     *
     * In an anti-aliased face (`SoftText`): a block over solid glyphs of its own level proves by
     * accident. The band ships as a base and its draws, the detail among them; the mark stands
     * whole between the detail and the blocks; and on the row without a progress it stands
     * inside the band and is still there after a full repaint.
     */
    @Test
    fun mainsLensWithALongDetailShipsAsDrawsAndKeepsItsMarkInSight(): Unit = virtualTest {
        val r = rig(base = SoftText())
        try {
            val detail = "Blackstar - remastered edition with the long subtitle that keeps going - q 3/14 - shuffle"
            r.shell.register(Card("music", DamageWindow.Summary("playing", detail = detail, more = true, progress = 0.40)))
            r.shell.register(Card("tmux", DamageWindow.Summary("2 sessions",
                detail = "damage: a pane whose last line is far too long for the band it is shown in, by a good many characters")))
            r.up(open = null)                                         // Main, the lens on the first row
            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "off the row")
            val back = r.read("the lens back on the row with a progress", close = { r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "off the row") }) {
                r.gesture(EvenHubMsg.EV_SCROLL_TOP, "back on the row")
            }
            back.say("Main's lens back on the row with a progress and a long detail")
            val l = r.shell.layout
            val band = Rect(l.lens.x, l.lens.y, l.lens.w - Layout.RAIL_W, l.lens.h)
            val own = back.groups.filter { l.lens.contains(it.delta.box) }
            assertTrue(own.any { g -> g.texts.any { it.length >= 20 && detail.startsWith(it) } },
                "the lens band ships as a base and its draws, the detail's fitted part among them: ${back.shapes()} misses ${back.misses}")
            assertTrue(back.noFailedProof(), "no proof refused: ${back.misses}")
            assertMarkStandsClear(r, "the row with a progress", band, edge = band.right - 212)
            r.assertGlassMatchesBelief("Main's lens, a progress and a long detail")

            r.gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "the row with no progress")
            r.shell.requestRepaint(); r.calm("a full repaint")       // the rail is painted after the lens
            assertMarkStandsClear(r, "the row with no progress, after a full repaint", band, edge = band.right)
            r.assertGlassMatchesBelief("Main's lens, a long detail and no progress")
        } finally { r.close() }
    }

    /** The continuation mark of the lens's second line: whole (its nine rows of 2..6..2 px), 16 px
     *  left of [edge], with nothing else lit from its first column to [edge] and four clear
     *  columns between it and the text. Read on the composed surface, on the loop. */
    private suspend fun assertMarkStandsClear(r: Rig, what: String, band: Rect, edge: Int) {
        val markX = edge - 16
        val rows = (band.y + 30) until (band.bottom - 2)              // under line one, inside the band's rules
        val seen = r.sample(what) {
            val g = r.shell.comp.composed
            val top = rows.firstOrNull { y -> g[markX, y] != 0 } ?: -1
            val widths = if (top < 0) emptyList() else (0 until 9).map { i -> (markX until edge).count { x -> g[x, top + i] != 0 } }
            val lead = (markX - 4 until markX).count { x -> rows.any { y -> g[x, y] != 0 } }
            widths + lead
        }
        assertEquals(listOf(2, 3, 4, 5, 6, 5, 4, 3, 2), seen.dropLast(1), "$what: the mark stands whole at x=$markX with nothing else lit up to x=$edge")
        assertEquals(0, seen.last(), "$what: the detail ends four columns before its mark")
    }

    private companion object {
        /** POP P6b: the card of the snapshot scene `08h-deck-claude` (`Snapshot.kt`, the same text), as the PC describes it. */
        val CARD_08H: JsonObject = kotlinx.serialization.json.Json.parseToJsonElement(CARD_08H_JSON) as JsonObject
        /** [Rig.inOneFrame]'s "not taken": the sample found cache work on its way. Compared by identity. */
        val NOT_HELD = Pair(-1, -1)

        fun copyOf(g: Gray8) = Gray8(g.w, g.h).also { System.arraycopy(g.pix, 0, it.pix, 0, g.pix.size) }

        fun isDraw(op: DisplayOp) = op is DisplayOp.DrawText || op is DisplayOp.DrawText2 || op is DisplayOp.DrawImage || op is DisplayOp.DrawImage2

        /** The codes of a cached string draw (a kerning adjust byte is 1..31, never a printable code). */
        fun textOf(op: DisplayOp): String? {
            val b = when (op) { is DisplayOp.DrawText -> op.text; is DisplayOp.DrawText2 -> op.text; else -> return null }
            return String(b.filter { (it.toInt() and 0xFF) >= 32 }.toByteArray(), Charsets.ISO_8859_1)
        }

        fun key(op: DisplayOp): String = when (op) {
            is DisplayOp.DrawText -> "T(${op.x},${op.y} '${textOf(op)}')"
            is DisplayOp.DrawText2 -> "T2(${op.xL}/${op.xR},${op.y} '${textOf(op)}')"
            is DisplayOp.DrawImage -> "I(${op.cacheOffset} ${op.x},${op.y})"
            is DisplayOp.DrawImage2 -> "I2(${op.off4} ${op.xL}/${op.xR},${op.y})"
            else -> op.toString()
        }

        /** Every delta of [f] with the draws that follow it, up to the next op that is not a draw. */
        fun groupsOf(f: FlushRequest): List<Group> {
            val out = ArrayList<Group>()
            var i = 0
            while (i < f.ops.size) {
                val op = f.ops[i]
                if (op is DisplayOp.Delta) {
                    var j = i + 1
                    while (j < f.ops.size && isDraw(f.ops[j])) j++
                    out.add(Group(op, f.ops.subList(i + 1, j).toList()))
                    i = j
                } else i++
            }
            return out
        }

        fun shape(f: FlushRequest) = "[${f.label}] " + f.ops.joinToString(" ") {
            when (it) {
                is DisplayOp.Keyframe -> "KF(${it.payload.size})"
                is DisplayOp.Delta -> "D${it.box}(${it.payload.size},d${it.disparity})"
                is DisplayOp.StereoPair -> "SP(${it.payload.size})"
                is DisplayOp.Copy -> "C"
                is DisplayOp.CopyPair -> "CP"
                is DisplayOp.DrawText -> "T(${it.x},${it.y} '${textOf(it)}')"
                is DisplayOp.DrawImage -> "I"
                is DisplayOp.CacheWrite -> "CW"
                is DisplayOp.DrawText2 -> "T2(${it.xL}/${it.xR},${it.y} '${textOf(it)}')"
                is DisplayOp.DrawImage2 -> "I2(${it.xL}/${it.xR},${it.y})"
                is DisplayOp.Fill -> "F"
                is DisplayOp.Lut -> "L"
                is DisplayOp.Clip -> "CL"
                is DisplayOp.PresentHint -> "H${it.y0}-${it.y1}"
                is DisplayOp.CacheWrite2 -> "CW2"
            }
        }
    }
}

/** POP P6d: a card for each chart form, as the PC describes it (the snapshot scenes 08l–08q draw the same charts). */
internal val CHART_CARDS: Map<String, JsonObject> = mapOf(
    "bars" to """{"id":"b1","kind":"chart","chart":"bars","unit":"min","rows":[["core",41.5],["desktop",6.2],["phone",3.8],["lint",0.9],["walk",12.0],["fuzz",7.25],["mutate",55],["snap",4.1]]}""",
    "line" to """{"id":"b1","kind":"chart","chart":"line","unit":"%","rows":[${(0 until 24).joinToString(",") { "[\"%02d:00\",%d.%d]".format(it, 48 + (it * 7) % 19, it % 10) }}]}""",
    "gauge" to """{"id":"b1","kind":"chart","chart":"gauge","unit":"%","min":0,"max":100,"rows":[["Fresh water",62]]}""",
).mapValues { (id, chart) ->
    kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"$id","thread":"$id","title":"Tonight's build","kind":"notice","state":"RAISED",
"document":{"kind":"deck","id":"$id","extractor":"deck","blocks":[{"id":"b0","kind":"para","spans":[{"text":"Times of the last gate, in minutes.","marks":[]}]},
$chart]}}""") as JsonObject
}

/** POP P6b: the card of the snapshot scene `08h-deck-claude`; `Snapshot.kt` holds the same text. */
internal const val CARD_08H_JSON = """{"id":"h1","thread":"h1","title":"Tonight's build","kind":"notice","state":"RAISED",
"document":{"kind":"deck","id":"h1","extractor":"deck","blocks":[
{"id":"b0","kind":"heading","level":2,"spans":[{"text":"What changed","marks":[]}]},
{"id":"b1","kind":"para","spans":[{"text":"The deck's card opens from its notice on the glasses.","marks":[]}]},
{"id":"b2","kind":"item","level":1,"spans":[{"text":"Items hang under their own words","marks":[]}]},
{"id":"b3","kind":"item","level":1,"spans":[{"text":"2. An ordered one keeps its number","marks":[]}]},
{"id":"b4","kind":"quote","spans":[{"text":"A quote is set in from its rule.","marks":[]}]},
{"id":"b5","kind":"mono","spans":[{"text":"./gradlew :phone:assembleRelease","marks":[]}]},
{"id":"b6","kind":"kv","key":"Size","value":"41 MB"},
{"id":"b7","kind":"table","header":["Build","When"],"rows":[["0.87","tonight"],["0.86","Monday"]]}]}}"""

/** POP P6d: a made-up picture, 304 x 144 in 16 grays — rings about its middle, as the PC's rendition holds one. */
/** POP P6dF: a 304 x 192 picture (the card's tallest) dark but for its first and last four rows — every line between them is as dark as its place held
 *  blank, so landing one sends nothing. */
internal val DARK_BAND_STRIP: wm.damage.core.windows.feed.Strip = run {
    val w = 304
    val h = 192
    val packed = ByteArray(w / 2 * h)
    for (y in 0 until h) if (y < 4 || y >= h - 4) for (i in 0 until w / 2) packed[y * (w / 2) + i] = 0x9C.toByte()
    wm.damage.core.windows.feed.Strip(w, h, false, 16, packed)
}

internal val IMAGE_STRIP: wm.damage.core.windows.feed.Strip = run {
    val w = 304
    val h = 144
    val packed = ByteArray(w / 2 * h)
    for (y in 0 until h) for (x in 0 until w) {
        val d = Math.sqrt(((x - w / 2) * (x - w / 2) + (y - h / 2) * (y - h / 2)).toDouble()).toInt()
        val q = if (d % 16 < 3) 0 else (15 - d / 12).coerceIn(2, 15)
        val i = y * (w / 2) + x / 2
        packed[i] = (if (x % 2 == 0) q shl 4 else packed[i].toInt() or q).toByte()
    }
    wm.damage.core.windows.feed.Strip(w, h, false, 16, packed)
}

/** POP P6e: a made-up photograph, [w] x [h] in 16 grays — broad shading under a fine texture, so its lines compress about as a
 *  photograph's do and none is as dark as its place held blank (level 1 and up). */
internal fun photoStrip(w: Int, h: Int, seed: Long): wm.damage.core.windows.feed.Strip {
    val packed = ByteArray(w / 2 * h)
    var s = seed * 0x9E3779B97F4A7C15uL.toLong() + 1
    for (y in 0 until h) for (x in 0 until w) {
        s = s * 6364136223846793005L + 1442695040888963407L
        val noise = ((s ushr 61).toInt() and 3) - 1
        val v = 8.0 + 4.0 * Math.sin((x + seed * 13) / 23.0) * Math.cos(y / 17.0) + 2.0 * Math.sin((x + 2 * y) / 7.0)
        val q = (v.toInt() + noise).coerceIn(1, 15)
        val i = y * (w / 2) + x / 2
        packed[i] = (if (x % 2 == 0) q shl 4 else packed[i].toInt() or q).toByte()
    }
    return wm.damage.core.windows.feed.Strip(w, h, false, 16, packed)
}

/** POP P6e: the card's tallest picture, 304 x 192 ([photoStrip]). */
internal val PHOTO_STRIP: wm.damage.core.windows.feed.Strip = photoStrip(304, 192, 1)
