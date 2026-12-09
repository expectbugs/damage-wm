package wm.damage.core

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import wm.damage.core.app.AppHost
import wm.damage.core.app.DeckFetch
import wm.damage.core.app.HostBackend
import wm.damage.core.app.NoticeAnswer
import wm.damage.core.app.NoticeAsk
import wm.damage.core.app.NoticeChoice
import wm.damage.core.app.NoticeCore
import wm.damage.core.app.NoticeInput
import wm.damage.core.app.NoticeMirror
import wm.damage.core.app.NoticeRecord
import wm.damage.core.app.NoticeRef
import wm.damage.core.app.Notices
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellKeeper
import wm.damage.core.shell.ShellSettings
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.SimTransport
import wm.damage.core.wire.EvenHubMsg

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P5 (the brief's rulings; `POPOVER.md` §3.5, §3.7; `CONTRACT.md` §7.1): an ask on the glasses — the notice box with
 * its choices, a text row and Done. One Done is one `answer`; the text row's keyboard opens over the ask and its cancel
 * leaves the draft; a live ask the quiet form dropped, or a process that started without it, comes back from the record;
 * his answer refused comes back in words. POP P5F: every line of a row taller than the pan is reached; every cancel of the
 * keyboard keeps what he typed; the sleep parks the ask; a typed line goes to the ask. Made-up asks; a shell on the simulator;
 * the record in a scratch directory.
 */
class ShellAskTest {

    /** What the shell sends the record, as the mirror would get it. */
    private class Input : NoticeInput {
        val answers = CopyOnWriteArrayList<Triple<NoticeRef, NoticeAnswer, Long>>()
        val dismissed = CopyOnWriteArrayList<NoticeRef>()
        val opened = CopyOnWriteArrayList<NoticeRef>()
        val reads = CopyOnWriteArrayList<NoticeRef>()
        override fun read(ref: NoticeRef) { reads += ref }
        override fun dismiss(ref: NoticeRef) { dismissed += ref }
        override fun open(ref: NoticeRef) { opened += ref }
        override fun minute() {}
        override fun answer(ref: NoticeRef, a: NoticeAnswer, at: Long) { answers += Triple(ref, a, at) }
        override fun reshowAsks() {}
    }

    private class Rig(scope: CoroutineScope, tmp: Path, input: NoticeInput, height: Int = 480, text: TextRasterizer = FakeText()) {
        val sim = GlassFirmwareSim()
        val transport = SimTransport(sim, scope, SimTransport.Timing(instant = true))
        val shell = Shell(text, transport, Persistence(tmp.resolve("s.json")).also { st ->
            if (height != 480) st.put("shell.settings", ShellSettings(heightMode = height).toJson())
        }, null, scope) { Shell.LocalClock(12, 0, "12:00", "PM") }
        init { shell.noticeInput = input }
    }

    /** POP P5F: every string the shell draws, in order (the test's text face). */
    private class Recording(private val base: FakeText = FakeText()) : TextRasterizer by base {
        val drawn = java.util.concurrent.ConcurrentLinkedQueue<String>()
        override fun draw(surface: wm.damage.core.gfx.Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
            drawn.add(text); base.draw(surface, x, y, text, font, level)
        }
    }

    /** POP P5F: a window that takes a typed line (`QueueWhileDownTest`'s), so a line has somewhere to go under the ask. */
    private class Typer(private val tx: TextRasterizer) :
        wm.damage.core.shell.DamageWindow("typer", "Typer", wm.damage.core.gfx.IconKind.FILES) {
        private val model = wm.damage.core.shell.ListModel()
        private val font = FontSpec(wm.damage.core.text.Face.SYSTEM, 20)
        val lines = CopyOnWriteArrayList<String>()
        override fun view(): wm.damage.core.shell.WindowView = wm.damage.core.shell.WindowView.ListView(model, { 4 },
            paintRow = { g, i, r, _ -> tx.draw(g, r.x + 40, r.y + 4, "Row $i", font, wm.damage.core.gfx.Level.BODY) },
            paintLens = { _, _, _ -> }, onCommit = {})
        override fun summary() = Summary("4 rows")
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
        override fun onTypedText(line: String): Boolean { lines.add(line); return true }
    }

    private suspend fun settle(shell: Shell) =
        waitUntil(10_000, 10, { "shell did not settle: ${shell.quiescenceReport()}" }) { shell.isQuiescent() }

    private suspend fun focused(shell: Shell, what: String) {
        waitUntil(8_000, 20, { "$what never took focus" }) { shell.onLoop { shell.notifications.active && shell.notifications.focused } }
        settle(shell)
    }

    /** A made-up ask as the record holds it: one of three, or typed text. */
    private fun askRec(thread: String, occ: String = "1", multi: Boolean = false, text: Boolean = true,
                       choices: List<Pair<String, String>> = listOf("a" to "The staged one", "b" to "Last week's", "c" to "Neither")): NoticeRecord =
        Notices.parse("claude:$thread", buildJsonObject {
        put("occ", occ); put("raisedAt", RAISED_AT); put("source", "claude"); put("body", "Which build goes on the phone tonight?")
        put("urgency", Notices.NORMAL); put("gatedBy", "Claude"); put("state", Notices.RAISED); put("kind", Notices.ASK)
        put("choices", buildJsonArray {
            for ((id, label) in choices) add(buildJsonObject { put("id", id); put("label", label) })
        })
        put("multi", multi); if (text) put("text", "Something else")
    })!!

    private fun test(name: String, input: NoticeInput, height: Int = 480, text: TextRasterizer = FakeText(), setup: (Rig) -> Unit = {},
                     body: suspend (Rig) -> Unit): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-ask-$name")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val r = Rig(scope, tmp, input, height, text)
            setup(r)
            r.shell.start(); settle(r.shell)
            body(r)
            r.shell.stop()
        } finally {
            scope.cancel(); tmp.toFile().deleteRecursively()
        }
    }

    private suspend fun notch(r: Rig, n: Int) = repeat(n) { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); settle(r.shell) }

    /** The pin of the guard "nothing lands on an ask while it folds away" (watched: without it the second tap answered again). */
    @Test
    fun oneDoneIsOneAnswerWithTheInputsTime() = test("done", Input()) { r ->
        val input = r.shell.noticeInput as Input
        val ask = askRec("d1")
        r.shell.noticeFromRecord(ask)
        settle(r.shell)
        focused(r.shell, "the ask")
        assertEquals(5, r.shell.onLoop { r.shell.notifications.rowsOf(r.shell.notifications.current!!) }, "three choices, the text row, Done")
        assertEquals(0, r.shell.onLoop { r.shell.notifications.row }, "at rest on the first choice, never on Done")
        notch(r, 1)
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                       // "Last week's"
        assertEquals(setOf("b"), r.shell.onLoop { r.shell.notifications.current!!.picked })
        notch(r, 3)                                                                       // c, the text row, Done
        val before = System.currentTimeMillis()
        r.shell.postGesture(EvenHubMsg.EV_CLICK)
        r.shell.postGesture(EvenHubMsg.EV_CLICK)                                           // the second lands while the box folds
        settle(r.shell)
        val after = System.currentTimeMillis()
        assertEquals(1, input.answers.size, "one Done, one answer: ${input.answers}")
        val (ref, a, at) = input.answers.single()
        assertEquals(ask.ref, ref)
        assertEquals(NoticeAnswer(listOf("b"), null), a)
        assertTrue(at in before..after, "the answer carries the input's time ($at, not in $before..$after)")
        assertEquals(emptyList(), input.dismissed, "Done sends its answer and nothing else")
        assertTrue(r.shell.onLoop { r.shell.notifications.current?.record != ask.ref }, "the ask's box is gone")
    }

    /** Ruling 7: the text row's keyboard opens over the ask and its commit is the draft; POP P5F (`DESIGN.md` §4.8, his verdict):
     *  every cancel keeps what he typed as the draft — his double tap, and one the shell makes (the wheel) — and nothing is sent
     *  before Done (watched: at `da9d1759` the cancel left the draft as it was). */
    @Test
    fun theTextRowsKeyboardOpensOverTheAskAndEveryCancelKeepsWhatHeTyped() = test("text", Input()) { r ->
        val input = r.shell.noticeInput as Input
        val ask = askRec("t1")
        r.shell.noticeFromRecord(ask)
        settle(r.shell)
        focused(r.shell, "the ask")
        notch(r, 3)                                                                       // the text row
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        assertTrue(r.shell.onLoop { r.shell.keyboardIsOpen && r.shell.notifications.current?.record == ask.ref },
            "the keyboard is open and the ask stays where it is, beneath it")
        r.transport.injectText("the one from Tuesday")                                    // a typed line commits the keyboard
        waitUntil(5_000, 10, { "the typed line did not commit" }) { r.shell.onLoop { !r.shell.keyboardIsOpen } }
        settle(r.shell)
        assertEquals("the one from Tuesday", r.shell.onLoop { r.shell.notifications.current!!.typed })
        assertTrue(r.shell.onLoop { r.shell.notifications.focused && r.shell.notifications.row == 3 }, "back on the ask, on its text row")
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                         // open it again: pre-filled
        assertEquals("the one from Tuesday", r.shell.onLoop { r.shell.keyboardDraft() })
        r.shell.postGesture(EvenHubMsg.EV_CLICK); r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)   // the home row's first key
        val typed = r.shell.onLoop { r.shell.keyboardDraft() }
        assertEquals("the one from Tuesdaya", typed, "one key typed with the ring")
        r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle(r.shell)                  // back to the row stage
        r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle(r.shell)                  // his cancel
        assertTrue(!r.shell.onLoop { r.shell.keyboardIsOpen }, "two double taps closed the keyboard")
        assertEquals(typed, r.shell.onLoop { r.shell.notifications.current!!.typed }, "his cancel keeps what he typed")
        assertEquals(emptyList(), input.answers, "nothing is sent before Done")
        // a cancel the shell makes: the wheel opens over the keyboard (the chord), the ask waits behind it and comes back
        focused(r.shell, "the ask after the keyboard")
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                         // the text row's keyboard again
        r.shell.postGesture(EvenHubMsg.EV_CLICK); r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        val typed2 = r.shell.onLoop { r.shell.keyboardDraft() }
        assertEquals("${typed}a", typed2)
        r.shell.postGesture(EvenHubMsg.EV_RING_LONG_PRESS); r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle(r.shell)
        assertTrue(r.shell.onLoop { r.shell.switcherIsOpen && !r.shell.keyboardIsOpen }, "the wheel opened over the keyboard")
        r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle(r.shell)                  // the wheel away
        focused(r.shell, "the ask after the wheel")
        assertEquals(typed2, r.shell.onLoop { r.shell.notifications.current!!.takeIf { it.record == ask.ref }?.typed }, "the wheel's cancel kept it")
        notch(r, 4)                                                                       // at rest again: three choices, the text row, Done
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        assertEquals(NoticeAnswer(emptyList(), typed2), input.answers.single().second)
    }

    /** POP P5F (review item 1; the third absolute rule): a choice and a typed draft taller than the rows' pan at 288 — every line
     *  of each is drawn at some stop of the cursor, the pan moving a line a notch inside the row (watched: at `da9d1759` the
     *  lines past the pan were never drawn). Words numbered so each line is told apart. */
    @Test
    fun everyLineOfARowTallerThanThePanIsReachedAt288() {
        val rec = Recording()
        test("tall", Input(), height = 288, text = rec) { r ->
            val words = { rec.drawn.flatMap { it.split(' ') }.toSet() }
            val choice = (1..60).map { "w%02d".format(it) }
            val draft = (1..80).map { "t%02d".format(it) }
            r.shell.noticeFromRecord(askRec("tall", choices = listOf("a" to choice.joinToString(" "), "b" to "Short")))
            settle(r.shell)
            focused(r.shell, "the ask")
            assertTrue(choice.any { it !in words() }, "the choice is taller than the pan at 288: not all of it in sight at rest")
            repeat(40) { notch(r, 1) }                                                    // every stop of the walk, round it and on
            val missChoice = choice.filter { it !in words() }
            while (r.shell.onLoop { r.shell.notifications.row } != 2) notch(r, 1)         // the text row
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
            r.transport.injectText(draft.joinToString(" "))
            waitUntil(5_000, 10, { "the typed line did not commit" }) { r.shell.onLoop { !r.shell.keyboardIsOpen } }
            focused(r.shell, "the ask after its keyboard")
            assertEquals(draft.joinToString(" "), r.shell.onLoop { r.shell.notifications.current!!.typed })
            rec.drawn.clear()                                                             // the keyboard drew the draft too
            repeat(60) { notch(r, 1) }
            val missDraft = draft.filter { it !in words() }
            assertEquals(emptyList<String>() to emptyList(), missChoice to missDraft, "every line of the tall choice and of the tall draft is reached")
        }
    }

    /** The whole path on a record: the answer lands with the device that gave it; an ask the silent clock's small form dropped
     *  comes back when he leaves it (watched: without the reshow at that exit it never did). */
    @Test
    fun anAskTheSilentClockDroppedComesBackAndItsAnswerLands(): Unit = runBlocking {
        recordRig("silent") { host, core, mirror, r ->
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)              // Main → the silent clock (§1.4)
            settle(r.shell)
            core.raise("claude", "s1", "Restart the PC tonight?", null, null, "Claude",
                ask = NoticeAsk(listOf(NoticeChoice("y", "Yes"), NoticeChoice("n", "No"))))
            waitUntil(10_000, 20, { "the ask did not reach the glasses" }) { r.shell.onLoop { r.shell.notifications.current?.ask != null } }
            waitUntil(10_000, 50, { "the small box did not go in 5 s" }) { r.shell.onLoop { !r.shell.notifications.active } }
            settle(r.shell)
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)              // out of the silent clock
            waitUntil(10_000, 20, { "the live ask did not come back" }) { r.shell.onLoop { r.shell.notifications.current?.ask != null } }
            focused(r.shell, "the ask shown again")
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)   // "Yes"
            notch(r, 2)                                                   // Done
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
            waitUntil(10_000, 20, { "the answer did not reach the record" }) { stateOf(host, "claude:s1")?.state == Notices.ANSWERED }
            assertEquals(NoticeAnswer(listOf("y"), null), stateOf(host, "claude:s1")!!.answer)
            assertTrue(mirror.cursor != null)
        }
    }

    /** P1 review note 4: a live ask outlives a process stop and comes back at the next start, though every cursor is past it
     *  (watched: without the reshow at a session start it never did). */
    @Test
    fun aLiveAskComesBackInAProcessThatStartedWithoutIt(): Unit = runBlocking {
        recordRig("restart") { host, core, _, r ->
            core.raise("claude", "p1", "Keep the old build?", null, null, "Claude", ask = NoticeAsk(listOf(NoticeChoice("k", "Keep"))))
            waitUntil(10_000, 20, { "the ask did not reach the glasses" }) { r.shell.onLoop { r.shell.notifications.current?.ask != null } }
            r.shell.stop()
            // a new process: a new mirror (its first contact adopts the top, pops nothing) and a shell with no saved state
            val tmp = Files.createTempDirectory("damage-ask-restart2")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val mirror2 = NoticeMirror(HostBackend(host, "local", "s-local2"))
            try {
                val r2 = Rig(scope, tmp, mirror2)
                mirror2.attach(r2.shell.noticeSink)
                r2.shell.start(); settle(r2.shell)
                waitUntil(10_000, 20, { "the live ask did not come back at the start" }) {
                    r2.shell.onLoop { r2.shell.notifications.current?.record?.id == "claude:p1" }
                }
                r2.shell.stop()
            } finally {
                mirror2.close(); scope.cancel(); tmp.toFile().deleteRecursively()
            }
        }
    }

    /** Ruling 10: his answer to an ask that ended elsewhere is refused in words on the glasses, not only in a log. */
    @Test
    fun anAnswerToAnAskThatEndedElsewhereIsSaidOnTheGlasses(): Unit = runBlocking {
        recordRig("refused") { _, core, mirror, r ->
            core.raise("claude", "r1", "Ship it?", null, null, "Claude", ask = NoticeAsk(listOf(NoticeChoice("y", "Yes"))))
            waitUntil(10_000, 20, { "the ask did not reach the glasses" }) { r.shell.onLoop { r.shell.notifications.current?.ask != null } }
            mirror.answer(NoticeRef("claude:r1", "0"), NoticeAnswer(listOf("y"), null), System.currentTimeMillis())   // an older occurrence
            waitUntil(10_000, 20, { "no notice said it (${r.shell.noticesNow().map { it.body }})" }) {
                r.shell.noticesNow().any { "your answer was not taken" in it.body && "replaced" in it.body }
            }
        }
    }

    /** POP P5F (review item 4; D110 item 2's class): in the glasses' Silent Mode a focused ask takes no gesture — a Done reached
     *  on the dark panel sends no answer — and at the wake it is there with its draft, and answers (watched: at `da9d1759` that
     *  Done answered). The sleep's own notice arrives behind it, as every arrival in the sleep may. */
    @Test
    fun aDoneOnTheDarkPanelSendsNoAnswerAndTheAskIsThereAtTheWake(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-ask-sleep")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val input = Input()
        try {
            val r = Rig(scope, tmp, input)
            val keeper = ShellKeeper(r.shell, r.transport, scope, onStatus = {}, retryPauseMs = 100)
            r.shell.silentPacingMs = 600_000                     // no paced check: the push OFF below is the wake
            keeper.start()
            waitUntil(10_000, 10, { "the keeper never drove" }) { keeper.state == ShellKeeper.State.RUNNING && r.transport.state.value.started }
            settle(r.shell)
            val ask = askRec("z1")
            r.shell.noticeFromRecord(ask)
            settle(r.shell)
            focused(r.shell, "the ask")
            notch(r, 1)
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                     // "Last week's"
            notch(r, 3)                                                                   // Done, live
            r.sim.setSilent(true)
            waitUntil(10_000, 5, { "never asleep" }) { r.shell.glassesAsleep }
            settle(r.shell)
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                     // a tap on the dark panel
            assertEquals(emptyList(), input.answers, "no answer from a dark panel")
            r.sim.setSilent(false)                                                        // the push OFF: the wake rebuilds the session
            waitUntil(10_000, 10, { "the wake did not rebuild the session" }) { keeper.attempts == 2 && !r.shell.glassesAsleep }
            settle(r.shell)
            waitUntil(10_000, 20, { "the ask is not up at the wake" }) { r.shell.onLoop { r.shell.notifications.current?.record == ask.ref } }
            focused(r.shell, "the ask at the wake")
            assertEquals(setOf("b"), r.shell.onLoop { r.shell.notifications.current!!.picked }, "its draft kept")
            while (r.shell.onLoop { r.shell.notifications.row } != 4) notch(r, 1)
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                     // Done, on the lit panel
            assertEquals(NoticeAnswer(listOf("b"), null), input.answers.single().second)
            keeper.stop()
        } finally {
            scope.cancel(); tmp.toFile().deleteRecursively()
        }
    }

    /** POP P5F (review item 7): a typed line while an ask is focused goes to the ask, never to the window under it — as its draft
     *  where it takes text, refused in words where it takes none (watched: at `da9d1759` the window took the line). */
    @Test
    fun aTypedLineWhileAnAskIsFocusedGoesToTheAsk() {
        val text = FakeText()
        val typer = Typer(text)
        test("typed", Input(), text = text, setup = { it.shell.register(typer) }) { r ->
            r.shell.services.runOnShell { r.shell.services.openWindow("typer", null) }
            settle(r.shell)
            val ask = askRec("y1")
            r.shell.noticeFromRecord(ask)
            settle(r.shell)
            focused(r.shell, "the ask")
            r.transport.injectText("the one from Tuesday")
            waitUntil(5_000, 10, { "the line did not reach the ask" }) { r.shell.onLoop { r.shell.notifications.current?.typed == "the one from Tuesday" } }
            settle(r.shell)
            assertEquals(emptyList(), typer.lines, "the window under the ask took nothing")
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle(r.shell)              // dismissed
            r.shell.noticeFromRecord(askRec("y2", text = false))
            settle(r.shell)
            focused(r.shell, "the ask that takes no text")
            r.transport.injectText("a line for nobody")
            waitUntil(5_000, 10, { "no refusal said (${r.shell.noticesNow().map { it.body }})" }) {
                r.shell.noticesNow().any { "an ask is open — answer it first" in it.body }
            }
            assertEquals(emptyList(), typer.lines, "the window under it took nothing")
        }
    }

    private fun stateOf(host: AppHost, id: String): NoticeRecord? =
        (host.read(Notices.WINDOW).third.items["rec.notices.$id"]?.value as? JsonObject)?.let { Notices.parse(id, it) }

    private suspend fun recordRig(name: String, body: suspend (AppHost, NoticeCore, NoticeMirror, Rig) -> Unit) {
        val tmp = Files.createTempDirectory("damage-ask-$name")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val host = AppHost.inScratchDir(Files.createDirectories(tmp.resolve("record")))
        val mirror = NoticeMirror(HostBackend(host, "local", "s-local"))
        try {
            val core = NoticeCore(host)
            val r = Rig(scope, tmp, mirror)
            mirror.attach(r.shell.noticeSink)
            r.shell.start(); settle(r.shell)
            body(host, core, mirror, r)
            r.shell.stop()
        } finally {
            mirror.close(); host.close(); host.executor.shutdown()
            scope.cancel(); tmp.toFile().deleteRecursively()
        }
    }

    // ------------------------------------------------------------------ POP P6b: a deck's card on the glasses

    /** A made-up deck's notice (or, with [choices], its ask) as the record holds it: its document at `decks/<thread>`. */
    private fun deckRec(thread: String, choices: List<Pair<String, String>>? = null): NoticeRecord =
        Notices.parse("claude:$thread", buildJsonObject {
            put("occ", "1"); put("raisedAt", RAISED_AT); put("source", "claude"); put("body", "Tonight's build · What changed")
            put("urgency", Notices.NORMAL); put("gatedBy", "Claude"); put("state", Notices.RAISED); put("doc", "decks/$thread")
            if (choices == null) put("kind", Notices.NOTICE) else {
                put("kind", Notices.ASK); put("multi", false)
                put("choices", buildJsonArray { for ((id, label) in choices) add(buildJsonObject { put("id", id); put("label", label) }) })
            }
        })!!

    /** The PC's description of the scope `decks/<id>` (`Decks.describe`'s shape): a heading, a paragraph and a figure. */
    private fun card(id: String) = buildJsonObject {
        fun spans(t: String) = buildJsonArray { add(buildJsonObject { put("text", t); put("marks", buildJsonArray {}) }) }
        put("id", id); put("thread", id); put("title", "Tonight's build"); put("kind", "notice"); put("state", Notices.RAISED)
        put("document", buildJsonObject {
            put("kind", "deck"); put("id", id); put("extractor", "deck")
            put("blocks", buildJsonArray {
                add(buildJsonObject { put("id", "b0"); put("kind", "heading"); put("level", 2); put("spans", spans("What changed")) })
                add(buildJsonObject { put("id", "b1"); put("kind", "para"); put("spans", spans("The staged build draws the deck's card.")) })
                add(buildJsonObject { put("id", "b2"); put("kind", "kv"); put("key", "Size"); put("value", "41 MB") })
            })
        })
    }

    /** A fetch over a lane the test drives: [up] says whether the PC is in reach; each scope asked is answered at once from [cards]. */
    private class Lane(val cards: Map<String, JsonObject>) : DeckFetch.Lane {
        @Volatile var up = true
        lateinit var fetch: DeckFetch
        override fun up() = up
        override fun hold(scope: String): Boolean {
            if (!up) return false
            fetch.described(scope, cards.getValue(scope)); return true
        }
        override fun release(scope: String) {}
    }

    private fun fetchFor(r: Rig, lane: Lane): DeckFetch = DeckFetch(lane).also { f ->
        lane.fetch = f; r.shell.deckFetch = f; f.attach(r.shell.deckSink)
    }

    /** The pin of D209 ruling 1 (watched: with the box kept, it came back at the card's close and his tap opened it again): a tap on
     *  a deck's notice opens its card with ONE `open`; the box leaves, as a tap-through's does, and does not come back. */
    @Test
    fun aTapOnADecksNoticeOpensItsCardWithOneOpenAndTheBoxDoesNotComeBack() = test("deck-open", Input(),
        setup = { r -> fetchFor(r, Lane(mapOf("decks/o1" to card("o1")))) }) { r ->
        val input = r.shell.noticeInput as Input
        val rec = deckRec("o1")
        r.shell.noticeFromRecord(rec)
        settle(r.shell)
        focused(r.shell, "the deck's notice")
        waitUntil(5_000, 10, { "the card never landed on the box" }) { r.shell.onLoop { r.shell.notifications.current?.deck != null } }
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        assertEquals(Triple(true, "Tonight's build", listOf("What changed", "The staged build draws the deck's card.", "Size 41 MB")),
            r.shell.onLoop { Triple(r.shell.menuIsOpen, r.shell.menuTitle, r.shell.deckWords) }, "the card is open, its blocks in order")
        assertEquals(listOf(rec.ref), input.opened.toList(), "one open, the occurrence's")
        assertEquals(emptyList(), input.dismissed, "an open is not a dismiss")
        assertTrue(r.shell.onLoop { r.shell.notifications.current?.record != rec.ref }, "the box left with the tap")
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                          // a tap closes the card
        assertEquals(false, r.shell.onLoop { r.shell.menuIsOpen })
        assertTrue(r.shell.onLoop { r.shell.notifications.current?.record != rec.ref }, "the box does not come back at the card's close")
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        assertEquals(listOf(rec.ref), input.opened.toList(), "a later tap opens nothing again")
    }

    /** D209 ruling 2: a tap before the card is here (the PC out of reach) says so in words on the box and opens nothing; the card is
     *  asked for again when the PC is back, without him, and then the tap opens it. With no fetch on the device, the box says that. */
    @Test
    fun aTapBeforeTheCardIsHereSaysSoAndTheCardComesWhenThePcIsBack() {
      val lane = Lane(mapOf("decks/a1" to card("a1"))).also { it.up = false }
      test("deck-away", Input(), setup = { r -> fetchFor(r, lane) }) { r ->
        val input = r.shell.noticeInput as Input
        val fetch = lane.fetch
        val rec = deckRec("a1")
        r.shell.noticeFromRecord(rec)
        settle(r.shell)
        focused(r.shell, "the deck's notice")
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        assertEquals(Triple(false, DeckFetch.AWAY, rec.ref), r.shell.onLoop {
            Triple(r.shell.menuIsOpen, r.shell.notifications.current?.say, r.shell.notifications.current?.record) }, "words, nothing opened")
        val said = r.shell.onLoop { r.shell.notifications.surface.bodyLines(r.shell.notifications.current!!, r.shell.layout).joinToString(" ") { it.text } }
        assertTrue(said.startsWith(DeckFetch.AWAY), "the words are the box's first lines: $said")
        assertEquals(emptyList(), input.opened + input.dismissed, "nothing sent")
        assertEquals(listOf("decks/a1"), fetch.pending(), "still wanted")
        // the PC back: the working copy's welcome asks for every card still wanted ([DeckFetch.overCopy])
        lane.up = true
        fetch.pending().also { fetch.welcome(it) }.forEach { lane.hold(it) }
        waitUntil(5_000, 10, { "the card never landed" }) { r.shell.onLoop { r.shell.notifications.current?.deck != null } }
        assertEquals(null, r.shell.onLoop { r.shell.notifications.current?.say }, "the words go with the card's arrival")
        settle(r.shell)
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        assertEquals(true to listOf(rec.ref), r.shell.onLoop { r.shell.menuIsOpen } to input.opened.toList())
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        r.shell.onLoop { r.shell.deckFetch = null }
        val other = deckRec("a2")
        r.shell.noticeFromRecord(other); settle(r.shell); focused(r.shell, "a second deck's notice")
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        assertEquals(false to "This device fetches no cards from the PC",
            r.shell.onLoop { r.shell.menuIsOpen to r.shell.notifications.current?.say }, "no fetch here: said")
      }
    }

    /** The pin of D209 ruling 5 (watched: through the deck notice's path the row sent an open and took the ask away): an ask whose
     *  record carries a document has a first row that opens the card over the ask; nothing is sent, the card's close brings the
     *  ask back with its draft as it was, and Done answers with it. */
    @Test
    fun theAsksCardRowOpensTheCardOverItAndItsDraftIsKept() = test("deck-ask", Input(),
        setup = { r -> fetchFor(r, Lane(mapOf("decks/q1" to card("q1")))) }) { r ->
        val input = r.shell.noticeInput as Input
        val rec = deckRec("q1", listOf("y" to "Stage it", "n" to "Not tonight"))
        r.shell.noticeFromRecord(rec)
        settle(r.shell)
        focused(r.shell, "the ask")
        waitUntil(5_000, 10, { "the card never landed on the ask" }) { r.shell.onLoop { r.shell.notifications.current?.deck != null } }
        assertEquals(4, r.shell.onLoop { r.shell.notifications.rowsOf(r.shell.notifications.current!!) }, "the card's row, two choices, Done")
        notch(r, 1)
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                       // "Stage it"
        r.shell.postGesture(EvenHubMsg.EV_SCROLL_TOP); settle(r.shell)                  // the card's row
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        assertEquals(true to "Tonight's build", r.shell.onLoop { r.shell.menuIsOpen to r.shell.menuTitle }, "the card over the ask")
        assertEquals(Triple(rec.ref, setOf("y"), 0), r.shell.onLoop { r.shell.notifications.current.let { Triple(it?.record, it?.picked, input.opened.size + input.dismissed.size + input.answers.size) } },
            "the ask stays beneath with its draft; nothing is sent")
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                        // a tap closes the card
        assertEquals(false, r.shell.onLoop { r.shell.menuIsOpen })
        focused(r.shell, "the ask again")
        assertEquals(rec.ref to setOf("y"), r.shell.onLoop { r.shell.notifications.current.let { it?.record to it?.picked } }, "back, as it was")
        notch(r, 3)                                                                       // Done
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        assertEquals(listOf(NoticeAnswer(listOf("y"), null)), input.answers.map { it.second }, "Done answers with the kept draft")
        assertEquals(emptyList(), input.opened + input.dismissed)
    }

    /** POP P6bF: the glasses' Silent Mode on — the shell asleep, the panel dark — with no paced check in the test's time. */
    private suspend fun asleep(r: Rig) {
        r.shell.silentPacingMs = 600_000
        r.sim.setSilent(true)
        waitUntil(10_000, 5, { "never asleep" }) { r.shell.glassesAsleep }
        settle(r.shell)
    }

    /** The pin of POP P6bF (review item 1; D110 item 2's class): in the glasses' Silent Mode a deck's notice takes no tap — no
     *  card opens on the dark panel, no `open` is sent — and it waits as it is for the wake (watched: without the guard's card
     *  clause the tap opened the card and sent its `open`). */
    @Test
    fun aDecksNoticeTakesNoTapOnTheDarkPanel_P6bF() = test("deck-dark", Input(),
        setup = { r -> fetchFor(r, Lane(mapOf("decks/d1" to card("d1")))) }) { r ->
        val input = r.shell.noticeInput as Input
        val rec = deckRec("d1")
        r.shell.noticeFromRecord(rec)
        settle(r.shell)
        focused(r.shell, "the deck's notice")
        waitUntil(5_000, 10, { "the card never landed on the box" }) { r.shell.onLoop { r.shell.notifications.current?.deck != null } }
        asleep(r)
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                     // a stray tap on the dark panel
        assertEquals(Triple(false, rec.ref, true), r.shell.onLoop {
            Triple(r.shell.menuIsOpen, r.shell.notifications.current?.record, r.shell.notifications.focused) }, "no card opened; the box waits")
        assertEquals(emptyList(), input.opened + input.dismissed, "nothing sent")
    }

    /** The pin of POP P6bF's sweep: the keyboard takes no gesture on the dark panel — not the double tap that would close it, not
     *  the taps that would type — and waits for the wake with its draft (watched: without the keyboard clause the double tap
     *  closed it). */
    @Test
    fun theKeyboardTakesNoGestureOnTheDarkPanel_P6bF() {
        val text = FakeText()
        val typer = Typer(text)
        test("kb-dark", Input(), text = text, setup = { it.shell.register(typer) }) { r ->
            r.shell.services.runOnShell { r.shell.services.openWindow("typer", null) }
            settle(r.shell)
            var ended = 0
            assertTrue(r.shell.onLoop { r.shell.services.openKeyboard(wm.damage.core.shell.KeyboardSurface.Spec("A line",
                onCommit = { ended++ }, onCancel = { ended++ }), typer) }, "the keyboard opens")
            settle(r.shell)
            asleep(r)
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle(r.shell)
            repeat(2) { r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell) }  // into a row, onto its first key
            assertEquals(Triple(true, "", 0), r.shell.onLoop { Triple(r.shell.keyboardIsOpen, r.shell.keyboardDraft(), ended) },
                "nothing typed, nothing closed: the keyboard waits")
            assertEquals(emptyList(), typer.lines, "no line sent")
        }
    }

    /** The pin of POP P6bF's sweep: a menu opened in the sleep (an async completion's; the sleep closed any that was up) takes no
     *  tap on the dark panel — no row is committed unseen (watched: without the menu clause the tap committed its first row). */
    @Test
    fun aMenuOpenedInTheSleepTakesNoTap_P6bF() {
        val text = FakeText()
        val typer = Typer(text)
        test("menu-dark", Input(), text = text, setup = { it.shell.register(typer) }) { r ->
            r.shell.services.runOnShell { r.shell.services.openWindow("typer", null) }
            settle(r.shell)
            asleep(r)
            val rows = CopyOnWriteArrayList<Int>()
            assertTrue(r.shell.onLoop { r.shell.services.openMenu(wm.damage.core.shell.MenuSurface.Spec("Actions",
                listOf(wm.damage.core.shell.MenuSurface.Item("Delete"), wm.damage.core.shell.MenuSurface.Item("Open")),
                onCommit = { rows += it }), typer) }, "the completion's menu opens in the sleep")
            settle(r.shell)
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                 // a stray tap on the dark panel
            assertEquals(true to emptyList<Int>(), r.shell.onLoop { r.shell.menuIsOpen to rows.toList() }, "no row committed; the menu waits")
        }
    }

    /** A made-up plain notice as the record holds it: no rows, no card. */
    private fun plainRec(thread: String): NoticeRecord = Notices.parse("claude:$thread", buildJsonObject {
        put("occ", "1"); put("raisedAt", RAISED_AT); put("source", "claude"); put("body", "The backup finished · 41 MB")
        put("urgency", Notices.NORMAL); put("gatedBy", "Claude"); put("state", Notices.RAISED); put("kind", Notices.NOTICE)
    })!!

    /** The pin of D215 (watched: with the guard asking for rows or a card, the tap on the dark panel dismissed the plain notice and
     *  sent its `dismiss`): in the glasses' Silent Mode a plain notice — no rows, no card — takes no tap and no double tap. The box
     *  stays up and unread and nothing is sent; at the wake the same tap acts. */
    @Test
    fun aPlainNoticeTakesNoGestureOnTheDarkPanelAndTheTapActsAtTheWake_P6bG(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-ask-plain-dark")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val input = Input()
        try {
            val r = Rig(scope, tmp, input)
            val keeper = ShellKeeper(r.shell, r.transport, scope, onStatus = {}, retryPauseMs = 100)
            r.shell.silentPacingMs = 600_000                     // no paced check: the push OFF below is the wake
            keeper.start()
            waitUntil(10_000, 10, { "the keeper never drove" }) { keeper.state == ShellKeeper.State.RUNNING && r.transport.state.value.started }
            settle(r.shell)
            val rec = plainRec("p1")
            r.shell.noticeFromRecord(rec)
            settle(r.shell)
            focused(r.shell, "the plain notice")
            r.sim.setSilent(true)
            waitUntil(10_000, 5, { "never asleep" }) { r.shell.glassesAsleep }
            settle(r.shell)
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                     // a tap on the dark panel
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle(r.shell)              // and a double tap
            assertEquals(Triple(rec.ref, true, false), r.shell.onLoop {
                r.shell.notifications.current.let { Triple(it?.record, r.shell.notifications.focused, it?.read) } }, "the box still up, unread")
            assertEquals(emptyList(), input.dismissed + input.reads + input.opened, "nothing sent from a dark panel")
            r.sim.setSilent(false)                                                        // the push OFF: the wake rebuilds the session
            waitUntil(10_000, 10, { "the wake did not rebuild the session" }) { keeper.attempts == 2 && !r.shell.glassesAsleep }
            settle(r.shell)
            waitUntil(10_000, 20, { "the notice is not up at the wake" }) { r.shell.onLoop { r.shell.notifications.current?.record == rec.ref } }
            focused(r.shell, "the notice at the wake")
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)                     // the same tap, on the lit panel
            assertEquals(listOf(rec.ref), input.dismissed.toList(), "at the wake the tap dismisses it")
            keeper.stop()
        } finally {
            scope.cancel(); tmp.toFile().deleteRecursively()
        }
    }

    private companion object {
        /** 2026-11-15 18:07 UTC, a made-up raise. */
        const val RAISED_AT = 1_763_230_020_000L
    }
}
