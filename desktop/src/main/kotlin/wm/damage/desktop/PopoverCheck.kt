package wm.damage.desktop

import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import wm.damage.core.app.Confirm
import wm.damage.core.app.DeckFetch
import wm.damage.core.app.Decks
import wm.damage.core.comp.CachedText
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.IconKind
import wm.damage.core.gfx.Level
import wm.damage.core.shell.Block
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.DeckSpec
import wm.damage.core.shell.ListModel
import wm.damage.core.shell.MenuSurface
import wm.damage.core.shell.Notifications
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellServices
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.Emit
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.LinkState
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.Transport
import wm.damage.core.transport.TransportEvent
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg

/**
 * `desktop --popover-check DIR` (POP P7; `POPOVER.md` §3.9, §7). Context for the reader: Adam's own glasses on his own
 * firmware fork; this opens every kind of popover box on the simulator's model of the glasses and prices what each
 * gesture sends — nothing contacts a device.
 *
 * The fixtures are the scenes' own (`Snapshot`'s `snap*` builders: the alert's box, the asks, the cards from Claude, the
 * charts, the picture) and a list window of this tool's whose menu opens a confirm of one step and of two, a deck from a
 * row (Files' Stats form) and a card by its address (Files' door, `ShellServices.openCard`). Each box at the four heights,
 * on contract 2 and on contract 1, with Cached text on and off: its open, a notch inside it, its dismiss. One line a case
 * in `DIR/popover-check.txt` and on stdout: the open's first flush, the flushes after it, the notch's and the dismiss's
 * first flush, each with its size band's median time (modeled, `REMINDER.md`'s LE 2M table), and `held`, `FAILED: …`,
 * `no bound in §3.9` or `not judged: contract 1`. Judged on contract 2 with Cached text on, by §3.9 as the lead ruled (P7
 * ruling 2; P7G, D256 ruling 2): a text-only open's first flush at most 1,024 B; a notch inside a box — a body's line or a
 * cursor's row — at most 500 B; a dismiss at most 3,072 B. A box opened by a row of another box: the flush that closes the
 * first is judged as a dismiss and the new box as an open — by its own first flush where the two go apart (an answer that
 * lands after the menu's close), by the sub-messages that reach into its own rect where both ride one flush (a confirm
 * from a menu's row). A chart's and a picture card's open, the flushes after the first, every figure with Cached text off
 * (`no bound in §3.9`) and every figure on contract 1 (not his path: printed, not judged) carry no bound.
 *
 * Bytes are each flush as the transport writes it — the mode-8 batch with its head, every sub-message with its 2 B length,
 * the bars' cells, a motion CLOSE and the local rules' tail included; a cache write its images — the figure the transport's
 * `FlushDone` reports and his journal's `bytes` column holds (`CfwTransportBase.laneFlush`). The link the shell reads is
 * the simulator's with its measured terms held at their defaults ([Held]): the status bar's readout (bytes a second, the
 * ack's mean) is wall-clock on the simulator and rides any flush that repaints the bar. A case is read on the first pass
 * whose figures equal the pass before it (a face gains the glyphs it draws over its first opens), at most [MAX_PASSES]. The
 * table holds no time and no path: two runs give equal files (`PopoverCheckTest`). Every read of the shell is taken on its loop
 * at a settled moment ([Rig.sample], POP P7H): an ask the loop answers "not idle" — a message on it then (on a settled shell a
 * transport event about every 60 ms, the 5-s idle tick, Main's rest tick, a save: measured) — is settled and asked again,
 * never read as an answer.
 *
 * The bounds (the local check's form): `main` hands this the directory before the config is read, so nothing under
 * `~/.damage` is read; the shell's transport is the simulator's, no port is bound, no window opens (headless), no record
 * or service is reached (no notice input: an ask's dismissal sends nothing); the shells' state files live in DIR while
 * it runs and are removed; the only file left is the table.
 */
object PopoverCheck {
    const val TABLE = "popover-check.txt"
    private const val WORK = "popover-check-work"
    private val HEIGHTS = listOf(288, 352, 416, 480)
    /** `POPOVER.md` §3.9's bounds; a KB is 1,024 B, as `OverlayCachedPaintTest` reads them. */
    private const val OPEN_MAX = 1024
    private const val NOTCH_MAX = 500
    private const val DISMISS_MAX = 3072
    private const val MAX_PASSES = 3
    private const val WAIT_MS = 20_000L
    private val CLOCK = Shell.LocalClock(12, 0, "12:00", "PM")

    /** How a box opens: by a gesture on its own ([ALONE]); from a menu's row, the menu's close and the box's open in one flush
     *  ([ROW]); from a menu's row, the box landing after the menu's close ([AFTER_CLOSE]: an answer that comes later). */
    private enum class From { ALONE, ROW, AFTER_CLOSE }

    /** A box the check opens: [text] its open is text only (judged ≤ 1 KB); [body] a notch scrolls its body (else it moves a
     *  cursor); [from] how it opens. */
    private class Fixture(val name: String, val text: Boolean, val body: Boolean, val from: From = From.ALONE)

    private val FIXTURES = listOf(
        Fixture("menu", text = true, body = false),
        Fixture("notice-rows", text = true, body = false),
        Fixture("confirm-1", text = true, body = false, from = From.ROW),
        Fixture("confirm-2", text = true, body = false),
        Fixture("deck-text", text = true, body = true),
        Fixture("deck-long", text = true, body = true),
        Fixture("deck-row", text = true, body = true, from = From.AFTER_CLOSE),
        Fixture("chart-bars", text = false, body = true),
        Fixture("chart-line", text = false, body = true),
        Fixture("chart-gauge", text = false, body = true),
        Fixture("image", text = false, body = true),
        Fixture("ask-check", text = true, body = false),
        Fixture("ask-radio", text = true, body = false),
        Fixture("card-ask", text = true, body = true),
        Fixture("card-files", text = true, body = true, from = From.AFTER_CLOSE),
    )
    private val CONFIGS = listOf(2 to true, 2 to false, 1 to true, 1 to false)

    /** Every case's name as its line starts, in order (the test's census). */
    internal fun caseKeys(): List<String> = CONFIGS.flatMap { (c, on) -> HEIGHTS.flatMap { h -> FIXTURES.map { f -> key(c, on, h, f.name) } } }
    private fun key(c: Int, on: Boolean, h: Int, name: String) = "c$c ${if (on) "on " else "off"} h$h ${name.padEnd(11)}"

    /** A pin's seam (POP P7H): called around each of the rig's asks on the loop ([Rig.sample]) — [posted] false just before the
     *  ask is posted, true once it is on the loop's queue and before its answer is read; [attempt] counts one sample's asks
     *  from 1. A pin holds the loop at the first call and puts a message behind the ask at the second (`PopoverCheckTest`). */
    internal fun interface AtAsk { fun at(shell: Shell, what: String, attempt: Int, posted: Boolean) }

    /** [only]: the fixtures to run (a lane's look at a few; null: all); [trace]: each measured step's flushes, op by op, each
     *  flush with the transport's id and bytes; [journal]: a directory where each contract's shell keeps its journal (a trace's
     *  `cacheMiss` per flush, by the same id); [configs]: the contracts and Cached text settings to run (a trace's few);
     *  [atAsk]: a pin's seam ([AtAsk]). */
    internal fun run(outDir: Path, out: PrintStream = System.out, only: Set<String>? = null, trace: PrintStream? = null,
                     journal: Path? = null, configs: List<Pair<Int, Boolean>> = CONFIGS, atAsk: AtAsk? = null): Int {
        Files.createDirectories(outDir)
        val work = outDir.resolve(WORK)
        val lines = ArrayList<String>()
        val failures = ArrayList<String>()
        val header = listOf(
            "popover-check: every popover box on the simulator — contract 2 and 1, Cached text on and off, the four heights",
            "bytes: each flush whole as the transport writes it (the batch, the bars, the tail; his journal's bytes), the link's readout held; " +
                "read on the first pass equal to the one before",
            "times: modeled, REMINDER.md's LE 2M medians by size (< 500 B 71 · 0.5–1.5 KB 98 · 1.5–3 KB 193 · 3–6 KB 276 ms)",
            "judged on contract 2 with Cached text on (POPOVER.md §3.9): a text-only open's first flush ≤ 1,024 B · a notch inside a box " +
                "(a body's line, a cursor's row) ≤ 500 B · a dismiss ≤ 3,072 B; contract 1 printed, not judged (not his path)",
            "open = its first flush · after = the flushes that follow (count, bytes) · notch = a notch inside the body · cursor = a notch on " +
                "the rows · dismiss = a double tap's first flush · from a menu's row: close = the flush that closes the menu (a dismiss), " +
                "own rect = the sub-messages reaching into the new box's rect where both ride one flush")
        val status = try {
            runBlocking {
                for ((contract, cached) in configs) {
                    val name = "c$contract-${if (cached) "on" else "off"}"
                    val rig = Rig(Files.createDirectories(work.resolve(name)), contract, cached, trace, journal?.resolve("$name.journal"), atAsk)
                    try {
                        rig.up()
                        for (h in HEIGHTS) {
                            rig.height(h)
                            for (f in FIXTURES.filter { only == null || it.name in only }) {
                                val (line, fails) = rig.case(f, key(contract, cached, h, f.name))
                                lines += line
                                failures += fails.map { "${key(contract, cached, h, f.name).trim()}: $it" }
                                out.println(line)
                            }
                        }
                    } finally { rig.close() }
                }
            }
            null
        } catch (e: Throwable) {
            "popover-check: FAILED to run: ${e.javaClass.simpleName}: ${e.message}"
        } finally {
            work.toFile().deleteRecursively()
        }
        val end = when {
            status != null -> listOf(status)
            failures.isEmpty() -> listOf("popover-check: ALL HOLD (${lines.size} cases)")
            else -> listOf("popover-check: ${failures.size} FAILURE(S):") + failures.map { "  - $it" }
        }
        Files.writeString(outDir.resolve(TABLE), (header + lines + end).joinToString("\n", postfix = "\n"))
        for (l in end) out.println(l)
        out.println("popover-check: the table in ${outDir.resolve(TABLE)}")
        return if (status == null && failures.isEmpty()) 0 else 1
    }

    /** One pass's figures: the open's flushes (bytes each), where the box's own first flush is among them ([ownAt]: 0, or 1 and
     *  later after a menu's close; null: none reached its rect), the bytes of the open's first flush that reach into the box's own
     *  rect ([ownRect], a box from a menu's row in one flush), the notch's first flush (null: it sent nothing), the dismiss's. */
    private data class Fig(val open: List<Int>, val ownAt: Int?, val ownRect: Int?, val notch: Int?, val dismiss: List<Int>)

    /** The window under the boxes: rows of text; a tap opens its menu, whose rows open the confirms, the Stats deck and a
     *  card by its address. */
    private class Under(private val tx: TextRasterizer) : DamageWindow(ID, "Check", IconKind.FILES) {
        private val model = ListModel()
        private val f = FontSpec(Face.SYSTEM, 18)
        private val fB = FontSpec(Face.SYSTEM, 18, bold = true)
        private var services: ShellServices? = null
        override fun onRegistered(ctx: ShellServices) { services = ctx }
        override fun view(): WindowView = WindowView.ListView(model, { 12 },
            paintRow = { g, i, r, _ -> tx.draw(g, r.x + 8, r.y + 5, "Row $i of the window under the boxes", f, Level.BODY) },
            paintLens = { g, r, i ->
                tx.draw(g, r.x + 8, r.y + 8, "Row $i", fB, Level.HEAD)
                tx.draw(g, r.x + 8, r.y + 34, "the detail line of row $i", f, Level.BODY)
            },
            onCommit = { services?.openMenu(menu(), this) })
        override fun summary() = Summary("12 rows")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}

        private fun menu() = MenuSurface.Spec("build-notes.txt", ROWS.map { MenuSurface.Item(it) }, onCommit = { i ->
            val s = services ?: return@Spec
            when (ROWS[i]) {
                CARD -> s.openCard(CARD_ADDRESS, this) {}                     // Files' `Claude` location's door (POP P6c)
                STATS -> s.runOnShell { s.openMenu(DeckSpec("Stats", STATS_BLOCKS), this) }   // the answer lands later (Files' Stats)
                RENAME -> s.openConfirm(Confirm("Rename this file?", "build-notes.txt becomes tonight.txt in the same folder.", "Rename"), this) {}
                DELETE -> s.openConfirm(Confirm("Delete forever?", "build-notes.txt and its two older versions are removed.", "Delete",
                    double = true), this) {}
            }
        })

        companion object {
            const val ID = "popcheck"
            const val CARD = "Open card"
            const val STATS = "Stats"
            const val RENAME = "Rename"
            const val DELETE = "Delete"
            const val CARD_ADDRESS = "decks/h1"
            val ROWS = listOf(CARD, STATS, RENAME, DELETE, "Copy", "Move", "Details")
            val STATS_BLOCKS = listOf(Block.Kv("Name", "build-notes.txt"), Block.Kv("Size", "41 KB"), Block.Kv("Folder", "notes"),
                Block.Kv("Lines", "1,204"), Block.Kv("Versions", "3"))
        }
    }

    /** A flush the shell submitted: its id, its ops, and the bytes the transport wrote for it (null until its `FlushDone`). */
    private class Sent(val id: Long, val flush: FlushRequest, @Volatile var bytes: Int? = null)

    /** The transport's flushes as the shell submits them, each priced by the transport's own `FlushDone` (the simulator's
     *  transport underneath, unchanged); the link the shell reads held ([Held]). */
    private class Spy(private val inner: Transport, scope: CoroutineScope) : Transport by inner {
        private val flushes = ArrayList<Sent>()
        private val done = HashMap<Long, Int>()
        override val state: StateFlow<LinkState> = Held(inner.state)
        init {
            // subscribed before the shell starts (UNDISPATCHED: the collector is in place when this returns)
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                inner.events.collect { e ->
                    if (e is TransportEvent.FlushDone) synchronized(flushes) {
                        val b = if (e.ok) e.bytes else -1
                        flushes.lastOrNull { it.id == e.id }?.let { it.bytes = b } ?: done.put(e.id, b)
                    }
                }
            }
        }
        override suspend fun submit(flush: FlushRequest): Long {
            val id = inner.submit(flush)
            synchronized(flushes) { flushes.add(Sent(id, flush, done.remove(id))) }
            return id
        }
        fun count(): Int = synchronized(flushes) { flushes.size }
        fun since(n: Int): List<Sent> = synchronized(flushes) { flushes.drop(n) }
    }

    /**
     * POP P7G (D256 ruling 1): the link as the shell reads it, its measured terms held at [LinkState]'s defaults — on the
     * simulator the ack's mean, the rate, the floor and the transfer term follow the wall clock, and the status bar's readout
     * (`Shell.chromeState`'s `thru`) and the link's pacing read them. Everything else is the transport's own, read through.
     */
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    private class Held(private val inner: StateFlow<LinkState>) : StateFlow<LinkState> {
        override val value: LinkState get() = hold(inner.value)
        override val replayCache: List<LinkState> get() = listOf(value)
        override suspend fun collect(collector: FlowCollector<LinkState>): Nothing = inner.collect { collector.emit(hold(it)) }
        private companion object {
            val AT = LinkState()
            fun hold(s: LinkState) = s.copy(ackMsEma = AT.ackMsEma, bytesPerSecEma = AT.bytesPerSecEma, floorMsEma = AT.floorMsEma,
                transferMsPerKbEma = AT.transferMsPerKbEma, floorSamples = AT.floorSamples, transferSamples = AT.transferSamples)
        }
    }

    private class Rig(work: Path, private val contract: Int, private val cached: Boolean, private val trace: PrintStream?, journal: Path?,
                      private val atAsk: AtAsk?) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val sim = GlassFirmwareSim().also { if (contract >= 2) it.damageContract = contract }
        private val spy = Spy(SimTransport(sim, scope, SimTransport.Timing(instant = true)), scope)
        private val text = CachedText(AwtText())
        val shell = Shell(text, spy, Persistence(work.resolve("state.json")), journal, scope) { CLOCK }
        private val cards: Map<String, JsonObject> = mapOf(
            "decks/h1" to Snapshot.snapCard08h(), "decks/j1" to Snapshot.snapCard08h(), "decks/i1" to Snapshot.snapLongCard("i1"),
            "decks/cb" to Snapshot.snapChartCard("cb", "bars"), "decks/cl" to Snapshot.snapChartCard("cl", "line"),
            "decks/cg" to Snapshot.snapChartCard("cg", "gauge"), "decks/im2" to Snapshot.snapImageCard("im2"),
            "decks/im2/0" to Decks.describePicture("im2", 0, Snapshot.snapPicture()))
        private lateinit var fetch: DeckFetch

        suspend fun up() {
            shell.graceByHand = true                   // the grace stepped here, never a fixed wait (each step one run of the loop)
            shell.register(Under(text))
            shell.start()
            settle("the start")
            fetch = DeckFetch(object : DeckFetch.Lane {
                override fun up() = true
                override fun hold(scope: String): Boolean { cards[scope]?.let { fetch.described(scope, it) }; return true }
                override fun release(scope: String) {}
            })
            shell.services.runOnShell { shell.deckFetch = fetch }
            fetch.attach(shell.deckSink)
            shell.services.runOnShell { shell.services.openWindow(Under.ID, null) }
            await("the window under the boxes in front") { shell.currentWindowId() == Under.ID }
            if (cached) {
                shell.updateSettings { it.copy(cachedText = "on") }
                await("the atlas up and the faces live") { shell.cachedTextActive && shell.cachedFontsLive.isNotEmpty() }
            }
            settle("up")
        }

        suspend fun height(h: Int): Layout {
            shell.updateSettings { it.copy(heightMode = h) }
            await("the height $h") { shell.layout.safe.h == h }
            settle("the height $h")
            check(shell.currentWindowId() == Under.ID) { "the window under the boxes left at the height $h (${shell.currentWindowId()})" }
            return shell.layout
        }

        fun close() {
            try {
                if (::fetch.isInitialized) { fetch.detach(shell.deckSink); fetch.close() }
                runBlocking { shell.stop() }
            } finally { scope.cancel() }
        }

        /** Bounded and loud (a harness wait; no product path waits on time): the shell idle, no cache work on its way and no
         *  flush submitted across the look. */
        suspend fun settle(what: String) {
            val t0 = System.currentTimeMillis()
            while (true) {
                if (shell.isQuiescent()) {
                    val n = spy.count()
                    if (shell.sampleIdle { shell.cacheWorkInFlight } == false && spy.count() == n) return
                }
                if (System.currentTimeMillis() - t0 > WAIT_MS) error("$what: the shell did not settle in ${WAIT_MS / 1000} s — ${shell.quiescenceReport()}")
                delay(5)
            }
        }

        /** [cond] read on the loop ([Shell.sampleIdle]); bounded and loud. */
        suspend fun await(what: String, cond: () -> Boolean) {
            val t0 = System.currentTimeMillis()
            while (shell.sampleIdle(cond) != true) {
                if (System.currentTimeMillis() - t0 > WAIT_MS) error("$what: never true in ${WAIT_MS / 1000} s — ${shell.quiescenceReport()}")
                delay(5)
            }
        }

        /** One ask of [block] on the loop ([Shell.sampleIdle]; null: the loop was not idle at it), with the pin's seam around it. */
        private suspend fun <T : Any> ask(what: String, attempt: Int, block: () -> T): T? {
            val at = atAsk ?: return shell.sampleIdle(block)
            at.at(shell, what, attempt, posted = false)
            return coroutineScope {
                val answer = async(start = CoroutineStart.UNDISPATCHED) { shell.sampleIdle(block) }   // on the loop's queue when this returns
                at.at(shell, what, attempt, posted = true)
                answer.await()
            }
        }

        /** POP P7H: [block] read on the loop at a settled moment. A null from [Shell.sampleIdle] is the loop not idle at the ask
         *  (a message on it then: a transport event, a timer's tick, a save) — never an answer: settled and asked again, each
         *  ask one evaluation. Bounded and loud. */
        suspend fun <T : Any> sample(what: String, block: () -> T): T {
            val t0 = System.currentTimeMillis()
            var attempt = 0
            while (true) {
                settle(what)
                ask(what, ++attempt, block)?.let { return it }
                if (System.currentTimeMillis() - t0 > WAIT_MS)
                    error("$what: the loop not idle at any of $attempt asks in ${WAIT_MS / 1000} s — ${shell.quiescenceReport()}")
            }
        }

        private suspend fun gesture(type: Int, what: String) { shell.postGesture(type); settle(what) }

        /** [act] settled ([until] read first), as the flushes it sent, each priced by its `FlushDone` (a flush that wrote nothing
         *  left out). */
        private suspend fun measure(what: String, until: (() -> Boolean)? = null, act: () -> Unit): List<Sent> {
            settle("$what (before)")
            val n0 = spy.count()
            act()
            if (until != null) await(what, until)
            settle(what)
            val t0 = System.currentTimeMillis()
            while (spy.since(n0).any { it.bytes == null }) {
                if (System.currentTimeMillis() - t0 > WAIT_MS) error("$what: a flush's FlushDone never came — ${shell.quiescenceReport()}")
                delay(5)
            }
            return spy.since(n0).also { fs ->
                fs.firstOrNull { it.bytes!! < 0 }?.let { error("$what: the flush #${it.id} was refused (${it.flush.label})") }
                trace?.println("  $what: " + fs.joinToString(" | ") { f -> "#${f.id} ${f.bytes} B: " + f.flush.ops.joinToString(" ") { op -> shape(op) } })
            }.filter { it.bytes!! > 0 }
        }

        /** The box's grace stepped by hand until it takes focus. */
        private suspend fun focus(what: String) {
            repeat(Notifications.GRACE_STEPS + 2) {
                if (sample("$what: focused?") { shell.notifications.active && shell.notifications.focused }) return
                shell.graceStepByHand()
            }
            await("$what: focused") { shell.notifications.active && shell.notifications.focused }
        }

        /** Back to the window alone: every box closed (a double tap each; a box beneath takes focus first). Never a double tap
         *  on the window itself (its back would leave it). */
        private suspend fun clear(what: String) {
            repeat(8) {
                val (menu, notice) = sample("$what: a box up?") { shell.menuIsOpen to shell.notifications.active }
                when {
                    menu -> gesture(EvenHubMsg.EV_DOUBLE_CLICK, "$what: a box closed")
                    notice -> { focus(what); gesture(EvenHubMsg.EV_DOUBLE_CLICK, "$what: a notice dismissed") }
                    else -> {
                        check(shell.currentWindowId() == Under.ID) { "$what: the window under the boxes is not in front (${shell.currentWindowId()})" }
                        return
                    }
                }
            }
            error("$what: the boxes did not clear")
        }

        private suspend fun menuRow(label: String, what: String) {
            gesture(EvenHubMsg.EV_CLICK, "$what: the menu")
            await("$what: the menu open") { shell.menuIsOpen && shell.menuConfirm == null }
            val (labels, cursor) = sample("$what: the menu's rows") { shell.menuLabels to shell.menuCursor }
            val i = labels.indexOf(label)
            check(i >= 0) { "$what: no row '$label' in $labels" }
            repeat(i - cursor) { gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "$what: to '$label'") }
            sample("$what: the cursor") { shell.menuCursor }.let { c -> check(c == i) { "$what: the cursor on $c, not on '$label'" } }
        }

        /** A deck's notice raised and focused, its card here (and its picture, for [picture]). */
        private suspend fun deckNotice(rec: wm.damage.core.app.NoticeRecord, what: String, picture: Boolean = false) {
            shell.noticeFromRecord(rec)
            await("$what: the notice, its card here") {
                val d = shell.notifications.current?.deck
                shell.notifications.active && d != null && (!picture || d.blocks.any { it is Block.Image && it.pixels != null })
            }
            focus(what)
        }

        private fun cardOpen(): Boolean = shell.menuIsOpen && shell.menuConfirm == null && shell.menuLabels.isEmpty()

        /** One pass of [f]: brought to its open, opened, a notch, dismissed, cleared. */
        private suspend fun pass(f: Fixture): Fig {
            val w = f.name
            val open: List<Sent> = when (w) {
                "menu" -> measure("$w: open", { shell.menuIsOpen }) { shell.postGesture(EvenHubMsg.EV_CLICK) }
                "confirm-1" -> { menuRow(Under.RENAME, w); measure("$w: open", { shell.menuConfirm?.second == false }) { shell.postGesture(EvenHubMsg.EV_CLICK) } }
                "confirm-2" -> {
                    menuRow(Under.DELETE, w)
                    gesture(EvenHubMsg.EV_CLICK, "$w: the first step")
                    await("$w: the first step open") { shell.menuConfirm?.second == false }
                    gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "$w: to the act")
                    check(sample("$w: the cursor") { shell.menuCursor } == wm.damage.core.shell.ConfirmSpec.ACT) { "$w: the cursor is not on the act" }
                    measure("$w: open (the second step)", { shell.menuConfirm?.second == true }) { shell.postGesture(EvenHubMsg.EV_CLICK) }
                }
                "deck-row" -> { menuRow(Under.STATS, w); measure("$w: open", { shell.menuIsOpen && shell.menuTitle == "Stats" }) { shell.postGesture(EvenHubMsg.EV_CLICK) } }
                "card-files" -> { menuRow(Under.CARD, w); measure("$w: open", { cardOpen() }) { shell.postGesture(EvenHubMsg.EV_CLICK) } }
                "notice-rows" -> measure("$w: arrival", { shell.notifications.active }) { shell.postNotice(Snapshot.snapAlertNotice()) }
                "ask-check" -> measure("$w: arrival", { shell.notifications.current?.ask != null }) {
                    shell.noticeFromRecord(Snapshot.snapAsk("pc1", "Which of these go in tonight's backup?", true, "Something else",
                        listOf("Photos", "The books folder", "Mail")))
                }
                "ask-radio" -> measure("$w: arrival", { shell.notifications.current?.ask != null }) {
                    shell.noticeFromRecord(Snapshot.snapAsk("pc2", "Restart the PC tonight?", false, null, listOf("Yes", "No", "Ask me tomorrow")))
                }
                "card-ask" -> {
                    deckNotice(Snapshot.snapAsk("j1", "Which build goes on the phone tonight?", false, null, listOf("The staged one", "Last week's"),
                        doc = "decks/j1"), w)
                    measure("$w: open", { cardOpen() }) { shell.postGesture(EvenHubMsg.EV_CLICK) }
                }
                else -> {
                    val (rec, picture) = when (w) {
                        "deck-text" -> Snapshot.snapDeck("h1") to false
                        "deck-long" -> Snapshot.snapDeck("i1") to false
                        "chart-bars" -> Snapshot.snapDeck("cb") to false
                        "chart-line" -> Snapshot.snapDeck("cl") to false
                        "chart-gauge" -> Snapshot.snapDeck("cg") to false
                        "image" -> Snapshot.snapDeck("im2") to true
                        else -> error("no fixture '$w'")
                    }
                    deckNotice(rec, w, picture)
                    measure("$w: open", { cardOpen() }) { shell.postGesture(EvenHubMsg.EV_CLICK) }
                }
            }
            // a box from a menu's row: its own rect (nominal, at its plane), where the menu's close and its open part
            var ownAt: Int? = 0
            var ownRect: Int? = null
            if (f.from != From.ALONE) {
                val box = sample("$w: the box's rect") { listOfNotNull(shell.menu.rect(shell.layout)) }.singleOrNull()
                    ?: error("$w: no box open at its sample (the loop idle, the menu holds none)")
                fun inBox(op: DisplayOp) = nominal(op)?.first?.let { it.intersect(box) != null } == true
                if (f.from == From.ROW) ownRect = open.firstOrNull()?.flush?.ops?.filter(::inBox)?.sumOf { 2 + subBytes(it) }
                else ownAt = open.indices.firstOrNull { i -> i >= 1 && open[i].flush.ops.any(::inBox) }
                trace?.println("  $w: the box's rect $box; its own first flush ${ownAt ?: "none"}; its own rect's bytes ${ownRect ?: "-"}")
            }
            if (w.startsWith("notice") || w.startsWith("ask")) focus(w)
            val notch = measure("$w: a notch") { shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
            val dismiss = measure("$w: dismiss") { shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK) }
            clear(w)
            return Fig(open.map { it.bytes!! }, ownAt, ownRect, notch.firstOrNull()?.bytes, dismiss.map { it.bytes!! })
        }

        /** [f] read until two passes agree, as its line and its failures. */
        suspend fun case(f: Fixture, key: String): Pair<String, List<String>> {
            var last: Fig? = null
            var fig: Fig? = null
            for (k in 1..MAX_PASSES) {
                fig = pass(f)
                trace?.println("$key pass $k: $fig")
                if (fig == last) break
                last = fig
                fig = null
            }
            val moving = fig == null
            val x = fig ?: last!!
            val judged = contract == 2 && cached
            val fails = ArrayList<String>()
            val parts = ArrayList<String>()
            /** [v] as its part, judged against [max] where [bounded] (a failure says [what]). */
            fun part(word: String, v: Int, max: Int, bounded: Boolean, what: String): String {
                if (judged && bounded && v > max) fails += "$what $v B > $max B"
                return "$word ${b(v)}${if (judged && bounded) "" else " no bound"}"
            }
            if (moving) fails += "its figures still moved after $MAX_PASSES passes"
            val first = x.open.firstOrNull()
            if (first == null) fails += "the open sent nothing" else when (f.from) {
                From.ALONE -> parts += part("open", first, OPEN_MAX, f.text, "the open's first flush")
                From.ROW -> {
                    parts += part("close", first, DISMISS_MAX, true, "the menu's close and the box's open, one flush,")
                    parts += part("own rect", x.ownRect ?: 0, OPEN_MAX, f.text, "the box's own rect in it")
                }
                From.AFTER_CLOSE -> {
                    parts += part("close", first, DISMISS_MAX, true, "the menu's close")
                    val own = x.ownAt?.let { x.open[it] }
                    if (own == null) fails += "the box's own first flush never came" else parts += part("open", own, OPEN_MAX, f.text, "the box's own first flush")
                }
            }
            val afterFrom = (x.ownAt ?: 0) + 1
            parts += if (x.open.size > afterFrom) "after ${x.open.size - afterFrom}: ${x.open.drop(afterFrom).sum()} B" else "after none"
            val notch = x.notch
            parts += when {
                notch == null -> if (f.body) "notch none (the body fits)" else "cursor none"
                else -> part(if (f.body) "notch" else "cursor", notch, NOTCH_MAX, true, if (f.body) "the notch" else "the cursor's notch")
            }
            val d = x.dismiss.firstOrNull()
            if (d == null) fails += "the dismiss sent nothing" else parts += part("dismiss", d, DISMISS_MAX, true, "the dismiss")
            val verdict = when {
                fails.isNotEmpty() -> "FAILED: " + fails.joinToString("; ")
                judged -> "held"
                contract == 2 -> "no bound in §3.9"
                else -> "not judged: contract 1"
            }
            return "$key ${parts.joinToString(" · ")} · $verdict" to fails
        }
    }

    /** A figure with its size band's median (modeled: `REMINDER.md`'s LE 2M first hour; `tools/journal_report.py`'s bands). */
    private fun b(bytes: Int): String = "$bytes B (" + when {
        bytes < 500 -> "< 500 B ≈71 ms"
        bytes < 1500 -> "0.5–1.5 KB ≈98 ms"
        bytes < 3000 -> "1.5–3 KB ≈193 ms"
        bytes < 6000 -> "3–6 KB ≈276 ms"
        else -> "6 KB+, no LE 2M median"
    } + ")"

    /** The sub-message [op] is in a mode-8 batch, as [Emit] builds it (`wire/CfwModes.kt`); a cache write and a keyframe go
     *  as their own image. */
    private fun subBytes(op: DisplayOp): Int = when (op) {
        is DisplayOp.Keyframe -> CfwModes.keyframe(op.payload).size
        is DisplayOp.Delta -> if (op.disparity == 0) CfwModes.delta(op.box, op.payload, 1).size
            else Emit.stereo(op.box, op.disparity).let { (l, r) -> CfwModes.deltaStereo(l, r, op.payload, 1).size }
        is DisplayOp.Copy -> if (op.disparity == 0) CfwModes.copy(op.src, op.dst).size else {
            val (sl, sr) = Emit.stereo(op.src, op.disparity)
            val (dl, dr) = Emit.stereo(op.dst, op.disparity)
            CfwModes.copyStereo(sl, dl, sr, dr).size
        }
        is DisplayOp.CopyPair -> CfwModes.copyStereo(op.srcL, op.dstL, op.srcR, op.dstR).size
        is DisplayOp.StereoPair -> CfwModes.deltaStereo(op.left, op.right, op.payload, 1).size
        is DisplayOp.DrawText -> CfwModes.drawCachedText(op.fontOffset, op.x, op.y, op.options, op.text).size
        is DisplayOp.DrawImage -> CfwModes.drawImage(op.cacheOffset, op.x, op.y, op.options).size
        is DisplayOp.DrawText2 -> (if (op.xL == op.xR) CfwModes.drawText2(op.font4, op.xL, op.y, op.options, op.text)
            else CfwModes.drawText2Pair(op.font4, op.xL, op.xR, op.y, op.options, op.text)).size
        is DisplayOp.DrawImage2 -> (if (op.xL == op.xR) CfwModes.drawImage2(op.off4, op.xL, op.y, op.options, op.w, op.h)
            else CfwModes.drawImage2Pair(op.off4, op.xL, op.xR, op.y, op.options, op.w, op.h)).size
        is DisplayOp.Fill -> (if (op.left == op.right) CfwModes.fill(op.left, op.level) else CfwModes.fillPair(op.left, op.right, op.level)).size
        is DisplayOp.Lut -> (if (op.left == op.right) CfwModes.lut(op.left, op.table) else CfwModes.lutPair(op.left, op.right, op.table)).size
        is DisplayOp.Clip -> (if (op.left == op.right) CfwModes.clip(op.left) else CfwModes.clipPair(op.left, op.right)).size
        is DisplayOp.PresentHint -> CfwModes.presentHint(op.y0, op.y1).size
        is DisplayOp.CacheWrite -> op.payload.size
        is DisplayOp.CacheWrite2 -> op.payload.size
    }

    /** [op] in a few characters: its kind, its place, its disparity, its sub's bytes (a trace's word). */
    private fun shape(op: DisplayOp): String {
        val n = nominal(op)
        val kind = op.javaClass.simpleName
        return "$kind${n?.let { (r, d) -> "@${r.x},${r.y},${r.w}x${r.h}${if (d != 0) "/d$d" else ""}" } ?: ""}:${2 + subBytes(op)}"
    }

    /** [op]'s nominal rect and disparity (left at x − d, right at x + d: `Emit.stereo`); null for an op with no place. */
    private fun nominal(op: DisplayOp): Pair<Rect, Int>? {
        fun pair(l: Rect, r: Rect): Pair<Rect, Int> { val d = (r.x - l.x) / 2; return l.translate(d, 0) to d }
        return when (op) {
            is DisplayOp.Delta -> op.box to op.disparity
            is DisplayOp.Copy -> op.dst to op.disparity
            is DisplayOp.CopyPair -> pair(op.dstL, op.dstR)
            is DisplayOp.StereoPair -> pair(op.left, op.right)
            is DisplayOp.DrawText2 -> ((op.xR - op.xL) / 2).let { d -> Rect(op.xL + d, op.y, 1, 1) to d }
            is DisplayOp.DrawImage2 -> ((op.xR - op.xL) / 2).let { d -> Rect(op.xL + d, op.y, op.w, op.h) to d }
            is DisplayOp.Fill -> pair(op.left, op.right)
            is DisplayOp.Lut -> pair(op.left, op.right)
            is DisplayOp.DrawText -> Rect(op.x, op.y, 1, 1) to 0
            is DisplayOp.DrawImage -> Rect(op.x, op.y, 1, 1) to 0
            else -> null
        }
    }
}
