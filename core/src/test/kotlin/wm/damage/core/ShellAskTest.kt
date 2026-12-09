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
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.SimTransport
import wm.damage.core.wire.EvenHubMsg

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P5 (the brief's rulings; `POPOVER.md` §3.5, §3.7; `CONTRACT.md` §7.1): an ask on the glasses — the notice box with
 * its choices, a text row and Done. One Done is one `answer`; the text row's keyboard opens over the ask and its cancel
 * leaves the draft; a live ask the quiet form dropped, or a process that started without it, comes back from the record;
 * his answer refused comes back in words. Made-up asks; a shell on the simulator; the record in a scratch directory.
 */
class ShellAskTest {

    /** What the shell sends the record, as the mirror would get it. */
    private class Input : NoticeInput {
        val answers = CopyOnWriteArrayList<Triple<NoticeRef, NoticeAnswer, Long>>()
        val dismissed = CopyOnWriteArrayList<NoticeRef>()
        override fun read(ref: NoticeRef) {}
        override fun dismiss(ref: NoticeRef) { dismissed += ref }
        override fun minute() {}
        override fun answer(ref: NoticeRef, a: NoticeAnswer, at: Long) { answers += Triple(ref, a, at) }
        override fun reshowAsks() {}
    }

    private class Rig(scope: CoroutineScope, tmp: Path, input: NoticeInput) {
        val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
        val shell = Shell(FakeText(), transport, Persistence(tmp.resolve("s.json")), null, scope) { Shell.LocalClock(12, 0, "12:00", "PM") }
        init { shell.noticeInput = input }
    }

    private suspend fun settle(shell: Shell) =
        waitUntil(10_000, 10, { "shell did not settle: ${shell.quiescenceReport()}" }) { shell.isQuiescent() }

    private suspend fun focused(shell: Shell, what: String) {
        waitUntil(8_000, 20, { "$what never took focus" }) { shell.onLoop { shell.notifications.active && shell.notifications.focused } }
        settle(shell)
    }

    /** A made-up ask as the record holds it: one of three, or typed text. */
    private fun askRec(thread: String, occ: String = "1", multi: Boolean = false): NoticeRecord = Notices.parse("claude:$thread", buildJsonObject {
        put("occ", occ); put("raisedAt", RAISED_AT); put("source", "claude"); put("body", "Which build goes on the phone tonight?")
        put("urgency", Notices.NORMAL); put("gatedBy", "Claude"); put("state", Notices.RAISED); put("kind", Notices.ASK)
        put("choices", buildJsonArray {
            for ((id, label) in listOf("a" to "The staged one", "b" to "Last week's", "c" to "Neither")) add(buildJsonObject { put("id", id); put("label", label) })
        })
        put("multi", multi); put("text", "Something else")
    })!!

    private fun test(name: String, input: NoticeInput, body: suspend (Rig) -> Unit): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-ask-$name")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val r = Rig(scope, tmp, input)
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

    /** Ruling 7: the text row's keyboard opens over the ask; its text is the draft, a cancel leaves the draft as it was. */
    @Test
    fun theTextRowsKeyboardOpensOverTheAskAndACancelKeepsTheDraft() = test("text", Input()) { r ->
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
        r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle(r.shell)                  // the keyboard's cancel at its row stage
        if (r.shell.onLoop { r.shell.keyboardIsOpen }) { r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle(r.shell) }
        assertEquals("the one from Tuesday", r.shell.onLoop { r.shell.notifications.current!!.typed }, "a cancel leaves the draft")
        notch(r, 1)                                                                       // Done
        r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
        assertEquals(NoticeAnswer(emptyList(), "the one from Tuesday"), input.answers.single().second)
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

    private companion object {
        /** 2026-11-15 18:07 UTC, a made-up raise. */
        const val RAISED_AT = 1_763_230_020_000L
    }
}
