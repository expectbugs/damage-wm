package wm.damage.desktop

import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.Transport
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
 * first flush, each with its size band's median time (modeled, `REMINDER.md`'s LE 2M table), and `held`, `FAILED: …` or
 * `no bound in §3.9`. Judged with Cached text on, by §3.9 as the lead ruled (P7 ruling 2): a text-only open's first flush
 * at most 1,024 B; a notch inside a body at most 500 B; a dismiss at most 3,072 B; a box opened over another steps that
 * one back in the open's own flush. A chart's and a picture card's open, the flushes after the first, a cursor's notch and
 * every figure with Cached text off are printed with "no bound".
 *
 * Bytes are each flush's sub-messages with their 2 B lengths, as the encoder builds them (`Emit`, `CfwModes`; the unit of
 * `OverlayCachedPaintTest.batchBytes` and of §3.9's simulator figures), the status bar's cells left out: its readout rides
 * a gesture's later flushes with the link's measured rate, which differs run to run. A case is read on the first pass whose
 * figures equal the pass before it (a face gains the glyphs it draws over its first opens). The table holds no time and no
 * path: two runs give equal files.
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
    private const val MAX_PASSES = 6
    private const val WAIT_MS = 20_000L
    private val CLOCK = Shell.LocalClock(12, 0, "12:00", "PM")

    /** A box the check opens: [text] its open is text only (judged ≤ 1 KB); [body] a notch scrolls its body (else it moves a
     *  cursor); [stacked] it opens over another box, which steps back. */
    private class Fixture(val name: String, val text: Boolean, val body: Boolean, val stacked: Boolean = false)

    private val FIXTURES = listOf(
        Fixture("menu", text = true, body = false),
        Fixture("notice-rows", text = true, body = false),
        Fixture("confirm-1", text = true, body = false),
        Fixture("confirm-2", text = true, body = false),
        Fixture("deck-text", text = true, body = true),
        Fixture("deck-long", text = true, body = true),
        Fixture("deck-row", text = true, body = true),
        Fixture("chart-bars", text = false, body = true),
        Fixture("chart-line", text = false, body = true),
        Fixture("chart-gauge", text = false, body = true),
        Fixture("image", text = false, body = true),
        Fixture("ask-check", text = true, body = false),
        Fixture("ask-radio", text = true, body = false),
        Fixture("card-ask", text = true, body = true, stacked = true),
        Fixture("card-files", text = true, body = true),
    )
    private val CONFIGS = listOf(2 to true, 2 to false, 1 to true, 1 to false)

    /** Every case's name as its line starts, in order (the test's census). */
    internal fun caseKeys(): List<String> = CONFIGS.flatMap { (c, on) -> HEIGHTS.flatMap { h -> FIXTURES.map { f -> key(c, on, h, f.name) } } }
    private fun key(c: Int, on: Boolean, h: Int, name: String) = "c$c ${if (on) "on " else "off"} h$h ${name.padEnd(11)}"

    /** [only]: the fixtures to run (a lane's look at a few; null: all); [trace]: each measured step's flushes, op by op. */
    fun run(outDir: Path, out: PrintStream = System.out, only: Set<String>? = null, trace: PrintStream? = null): Int {
        Files.createDirectories(outDir)
        val work = outDir.resolve(WORK)
        val lines = ArrayList<String>()
        val failures = ArrayList<String>()
        val header = listOf(
            "popover-check: every popover box on the simulator — contract 2 and 1, Cached text on and off, the four heights",
            "bytes: each flush's sub-messages with their 2 B lengths, the status bar's cells left out; read on the first pass equal to the one before",
            "times: modeled, REMINDER.md's LE 2M medians by size (< 500 B 71 · 0.5–1.5 KB 98 · 1.5–3 KB 193 · 3–6 KB 276 ms)",
            "judged with Cached text on (POPOVER.md §3.9): a text-only open's first flush ≤ 1,024 B · a notch inside a body ≤ 500 B · " +
                "a dismiss ≤ 3,072 B · a box over a box steps it back in the open's own flush",
            "open = its first flush · after = the flushes that follow (count, bytes) · notch = a notch inside the body (cursor: on a row) · " +
                "dismiss = a double tap's first flush")
        val status = try {
            runBlocking {
                for ((contract, cached) in CONFIGS) {
                    val rig = Rig(Files.createDirectories(work.resolve("c$contract-${if (cached) "on" else "off"}")), contract, cached, trace)
                    try {
                        rig.up()
                        for (h in HEIGHTS) {
                            val l = rig.height(h)
                            for (f in FIXTURES.filter { only == null || it.name in only }) {
                                val (line, fails) = rig.case(f, l, key(contract, cached, h, f.name))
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

    /** One pass's figures: the open's flushes, the notch's first (null: it sent nothing), the dismiss's, and for a stacked
     *  box whether the open's first flush stepped the box beneath back. */
    private data class Fig(val open: List<Int>, val notch: Int?, val dismiss: List<Int>, val step: Boolean?)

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

    /** The transport's flushes as the shell submits them (the simulator's transport underneath, unchanged). */
    private class Spy(private val inner: Transport) : Transport by inner {
        private val flushes = ArrayList<FlushRequest>()
        override suspend fun submit(flush: FlushRequest): Long {
            synchronized(flushes) { flushes.add(flush) }
            return inner.submit(flush)
        }
        fun count(): Int = synchronized(flushes) { flushes.size }
        fun since(n: Int): List<FlushRequest> = synchronized(flushes) { flushes.drop(n) }
    }

    private class Rig(work: Path, contract: Int, private val cached: Boolean, private val trace: PrintStream?) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val sim = GlassFirmwareSim().also { if (contract >= 2) it.damageContract = contract }
        private val spy = Spy(SimTransport(sim, scope, SimTransport.Timing(instant = true)))
        private val text = CachedText(AwtText())
        val shell = Shell(text, spy, Persistence(work.resolve("state.json")), null, scope) { CLOCK }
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

        private suspend fun gesture(type: Int, what: String) { shell.postGesture(type); settle(what) }

        /** [act] settled ([until] read first), as the flushes it sent. */
        private suspend fun measure(what: String, until: (() -> Boolean)? = null, act: () -> Unit): List<FlushRequest> {
            settle("$what (before)")
            val n0 = spy.count()
            act()
            if (until != null) await(what, until)
            settle(what)
            return spy.since(n0).also { fs ->
                trace?.println("  $what: " + fs.joinToString(" | ") { f -> f.ops.joinToString(" ") { op -> shape(op) } })
            }
        }

        /** The box's grace stepped by hand until it takes focus. */
        private suspend fun focus(what: String) {
            repeat(Notifications.GRACE_STEPS + 2) {
                settle(what)
                if (shell.sampleIdle { shell.notifications.active && shell.notifications.focused } == true) return
                shell.graceStepByHand()
            }
            await("$what: focused") { shell.notifications.active && shell.notifications.focused }
        }

        /** Back to the window alone: every box closed (a double tap each; a box beneath takes focus first). Never a double tap
         *  on the window itself (its back would leave it). */
        private suspend fun clear(what: String) {
            repeat(8) {
                settle(what)
                val (menu, notice) = shell.sampleIdle { shell.menuIsOpen to shell.notifications.active } ?: return@repeat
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
            val i = shell.menuLabels.indexOf(label)
            check(i >= 0) { "$what: no row '$label' in ${shell.menuLabels}" }
            repeat(i - shell.menuCursor) { gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "$what: to '$label'") }
            check(shell.menuCursor == i) { "$what: the cursor on ${shell.menuCursor}, not on '$label'" }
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
        private suspend fun pass(f: Fixture, l: Layout): Fig {
            val w = f.name
            var beneath: List<Rect> = emptyList()
            val open: List<FlushRequest> = when (w) {
                "menu" -> measure("$w: open", { shell.menuIsOpen }) { shell.postGesture(EvenHubMsg.EV_CLICK) }
                "confirm-1" -> { menuRow(Under.RENAME, w); measure("$w: open", { shell.menuConfirm?.second == false }) { shell.postGesture(EvenHubMsg.EV_CLICK) } }
                "confirm-2" -> {
                    menuRow(Under.DELETE, w)
                    gesture(EvenHubMsg.EV_CLICK, "$w: the first step")
                    await("$w: the first step open") { shell.menuConfirm?.second == false }
                    gesture(EvenHubMsg.EV_SCROLL_BOTTOM, "$w: to the act")
                    check(shell.menuCursor == wm.damage.core.shell.ConfirmSpec.ACT) { "$w: the cursor is not on the act" }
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
                    beneath = shell.sampleIdle { shell.comp.planes.filter { it.disparity == 0 }.map { it.rect } } ?: error("$w: no sample")
                    check(beneath.isNotEmpty()) { "$w: the ask is not on plane 0" }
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
            val box = open.filter { boxBytes(it, l) > 0 }
            val step = if (!f.stacked) null else {
                // the box beneath at its plane now (one step back) — the open's FIRST flush must carry it there (§3.9's row)
                // — judged on the part of it the new box leaves in sight; where the new box covers it whole there is no step to see
                val now = shell.sampleIdle { shell.comp.planes } ?: error("$w: no sample")
                val top = now.filter { it.disparity == 0 }.map { it.rect }
                val seen = beneath.filter { b -> top.none { it.contains(b) } }
                trace?.println("  $w: beneath $beneath, on top $top, in sight $seen")
                if (seen.isEmpty()) null else {
                    val back = now.filter { p -> p.disparity > 0 && seen.any { it.intersect(p.rect) != null } }.map { it.disparity }.toSet()
                    back.isNotEmpty() && box.firstOrNull()?.ops?.any { op -> nominal(op)?.let { (r, d) -> d in back && seen.any { it.intersect(r) != null } } == true } == true
                }
            }
            if (w.startsWith("notice") || w.startsWith("ask")) focus(w)
            val notch = measure("$w: a notch") { shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
            val dismiss = measure("$w: dismiss") { shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK) }
            clear(w)
            return Fig(box.map { boxBytes(it, l) }, notch.map { boxBytes(it, l) }.firstOrNull { it > 0 },
                dismiss.map { boxBytes(it, l) }.filter { it > 0 }, step)
        }

        /** [f] read until two passes agree, as its line and its failures. */
        suspend fun case(f: Fixture, l: Layout, key: String): Pair<String, List<String>> {
            var last: Fig? = null
            var fig: Fig? = null
            for (k in 1..MAX_PASSES) {
                fig = pass(f, l)
                trace?.println("$key pass $k: $fig")
                if (fig == last) break
                last = fig
                fig = null
            }
            val moving = fig == null
            val x = fig ?: last!!
            val fails = ArrayList<String>()
            val parts = ArrayList<String>()
            if (moving) fails += "its figures still moved after $MAX_PASSES passes"
            val first = x.open.firstOrNull()
            if (first == null) fails += "the open sent nothing" else {
                val bounded = cached && f.text
                if (bounded && first > OPEN_MAX) fails += "the open's first flush $first B > $OPEN_MAX B"
                parts += "open ${b(first)}${if (bounded) "" else " no bound"}"
            }
            parts += if (x.open.size > 1) "after ${x.open.size - 1}: ${x.open.drop(1).sum()} B" else "after none"
            val notch = x.notch
            parts += when {
                notch == null -> if (f.body) "notch none (the body fits)" else "cursor none"
                f.body -> {
                    if (cached && notch > NOTCH_MAX) fails += "the notch $notch B > $NOTCH_MAX B"
                    "notch ${b(notch)}${if (cached) "" else " no bound"}"
                }
                else -> "cursor ${b(notch)} no bound"
            }
            val d = x.dismiss.firstOrNull()
            if (d == null) fails += "the dismiss sent nothing" else {
                if (cached && d > DISMISS_MAX) fails += "the dismiss $d B > $DISMISS_MAX B"
                parts += "dismiss ${b(d)}${if (cached) "" else " no bound"}"
            }
            if (x.step != null) {
                if (!x.step) fails += "the box beneath did not step back in the open's first flush"
                parts += "step " + if (x.step) "in the open's flush" else "NOT in the open's flush"
            } else if (f.stacked) parts += "step unseen (the box beneath is under the new one whole)"
            val verdict = when {
                fails.isNotEmpty() -> "FAILED: " + fails.joinToString("; ")
                cached || x.step != null -> "held"
                else -> "no bound in §3.9"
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

    /** A flush's bytes as the encoder builds its sub-messages (each with its 2 B length), the status bar's left out; 0 for a
     *  flush of the status bar alone. */
    private fun boxBytes(f: FlushRequest, l: Layout): Int = f.ops.filter { !chrome(it, l) }.sumOf { 2 + subBytes(it) }

    /** An op wholly in the top bar or the status bar (the chrome's cells: its readout, its clock). */
    private fun chrome(op: DisplayOp, l: Layout): Boolean {
        val top = l.topDivider.bottom
        val bottom = l.bottomDivider.y
        fun r(y0: Int, y1: Int) = y1 <= top || y0 >= bottom
        fun t(y: Int) = y < l.topDivider.y || y >= bottom
        return when (op) {
            is DisplayOp.Delta -> r(op.box.y, op.box.bottom)
            is DisplayOp.Copy -> r(op.dst.y, op.dst.bottom)
            is DisplayOp.CopyPair -> r(op.dstL.y, op.dstL.bottom)
            is DisplayOp.StereoPair -> r(op.left.y, op.left.bottom)
            is DisplayOp.DrawText -> t(op.y)
            is DisplayOp.DrawText2 -> t(op.y)
            is DisplayOp.DrawImage -> t(op.y)
            is DisplayOp.DrawImage2 -> r(op.y, op.y + op.h)
            is DisplayOp.Fill -> r(op.left.y, op.left.bottom)
            is DisplayOp.Lut -> r(op.left.y, op.left.bottom)
            is DisplayOp.Clip -> r(op.left.y, op.left.bottom)
            is DisplayOp.PresentHint -> r(op.y0, op.y1)
            is DisplayOp.Keyframe, is DisplayOp.CacheWrite, is DisplayOp.CacheWrite2 -> false
        }
    }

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
