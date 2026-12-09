package wm.damage.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import wm.damage.core.shell.ConfirmSpec
import wm.damage.core.shell.Notifications
import wm.damage.core.shell.Shell
import wm.damage.core.wire.EvenHubMsg

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P4a, second part (decisions D96): the gestures and the reads the windows' confirm pins share (`…_P4s` in the window
 * tests). Each pin runs a real shell over the firmware model and the window's own rig — scripted providers, temp
 * directories, records in memory; nothing of his is reached — and judges by the calls that rig recorded.
 */

/** The box up as one turn of the loop holds it. */
internal class BoxNow(val title: String?, val rows: List<String>, val cursor: Int, val confirm: ConfirmSpec?)

internal fun Shell.boxNow(): BoxNow? = onLoop { boxOnLoop() }

/** The box up, read ON the loop (inside [waitIdle]'s condition). */
private fun Shell.boxOnLoop(): BoxNow? = if (menuIsOpen) BoxNow(menuTitle, menuLabels, menuCursor, menuConfirm) else null

internal class ConfirmHands(private val shell: Shell) {
    /** P4aF: a notice's grace is stepped by [said], never waited for (2 s each in real time). */
    init { shell.graceByHand = true }

    suspend fun settle(what: String = "") = waitUntil(20_000, 10, { "the shell did not settle: $what — ${shell.quiescenceReport()}" }) { shell.isQuiescent() }
    suspend fun tap() { shell.postGesture(EvenHubMsg.EV_CLICK); settle("a tap") }
    suspend fun back() { shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle("a double-tap") }
    suspend fun down(n: Int = 1) = repeat(n) { shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); settle("a notch down") }
    suspend fun up(n: Int = 1) = repeat(n) { shell.postGesture(EvenHubMsg.EV_SCROLL_TOP); settle("a notch up") }

    /** The open menu's row [label], by its whole name first, never by counting notches. */
    suspend fun pick(label: String) {
        val b = assertNotNull(shell.boxNow(), "no menu is open (wanted '$label')")
        val i = b.rows.indexOf(label).takeIf { it >= 0 } ?: b.rows.indexOfFirst { it.startsWith(label) }
        assertTrue(i >= 0, "menu row '$label' not in ${b.rows}")
        down((i - b.cursor).mod(b.rows.size))
        tap()
    }

    /** The box that asks before an act is up: its first row is Cancel and the cursor rests there. */
    suspend fun asked(what: String): BoxNow {
        // stage FLK3B: the box and quiescence in one evaluation on the loop ([waitIdle])
        shell.waitIdle(20_000, 10, { "never asked: $what — the box is ${shell.boxNow()?.let { "'${it.title}' ${it.rows}" }}" }) {
            shell.boxOnLoop()?.rows?.firstOrNull() == "Cancel"
        }
        return shell.boxNow()!!.also { assertEquals(0, it.cursor, "$what: at rest on Cancel: ${it.rows}") }
    }

    /** The tap at rest: the box closes. */
    suspend fun rest(what: String) {
        tap()
        assertEquals(null, shell.boxNow()?.rows, "$what: the tap at rest closed the box")
    }

    /** The box's last row — the act, in the one shape and in the older ones — and a tap there. */
    suspend fun act() {
        val b = assertNotNull(shell.boxNow(), "no box is up")
        down(b.rows.size - 1 - b.cursor)
        tap()
    }

    /** [b] is the one confirm (D96): Cancel, the act under it, the words of [has] whole and in their case in its body. */
    fun one(b: BoxNow, title: String, act: String, double: Boolean, vararg has: String) {
        val c = assertNotNull(b.confirm, "'${b.title}' ${b.rows} is not the one confirm").confirm
        assertEquals(listOf(title, "Cancel", act, "$double"), listOf(c.title, c.cancel, c.act, "${c.double}"))
        assertEquals(listOf("Cancel", act), b.rows, "the act is the second row, no row between")
        for (w in has) assertTrue(w in c.body, "'$w' is not whole in the body: '${c.body}'")
    }

    /** Asked twice: the first act's tap asks again, and [none] (the recorded calls) still holds nothing. */
    suspend fun again(what: String, none: () -> Any) {
        assertEquals("[]", none().toString(), "$what: the first step alone does nothing")
        val b = asked("$what, the second step")
        assertEquals(true, b.confirm?.second, "$what: '${b.title}' ${b.rows} is not the second step")
    }

    /**
     * P4aF (D110 item 7): the session's end with an act's answer queued behind it, which the loop's drain drops: the loop is held,
     * the stop asked for, [answer] lets the act end, and the loop goes on. P4b (P4a-V2 note 5): the order is read, not waited
     * for. `stop` runs up to its wait in this call, so its Shutdown is queued when `launch` returns; a mark put behind it runs only
     * where it is not; and the loop is let go once the answer is in the queue behind both.
     */
    suspend fun stopBeforeTheAnswer(answer: suspend () -> Unit) = coroutineScope {
        val turn = java.util.concurrent.CountDownLatch(1)
        shell.services.runOnShell { check(turn.await(30, java.util.concurrent.TimeUnit.SECONDS)) { "the held turn was never let go" } }
        try {
            val stop = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { shell.stop() }
            var ranBeforeTheStop = false
            shell.services.runOnShell { ranBeforeTheStop = true }
            val n = queued()
            answer()
            waitUntil(20_000, 5, { "the answer never came: ${shell.quiescenceReport()}" }) { queued() > n }
            turn.countDown()
            stop.join()
            assertFalse(ranBeforeTheStop, "the stop was queued before the answer")
            assertEquals(0, queued(), "the answer was dropped with the session, not kept for the next: ${shell.quiescenceReport()}")
        } finally { turn.countDown() }
    }

    /** The messages the loop has not taken. */
    private fun queued(): Int = Regex("queued=(\\d+)").find(shell.quiescenceReport())?.groupValues?.get(1)?.toInt() ?: 0

    /** An answer notice that holds every one of [words] was raised (whatever the settings say); it is then dismissed, so the next
     *  gesture is the window's again. */
    suspend fun said(vararg words: String) {
        waitUntil(20_000, 10, { "nothing said ${words.toList()}: ${shell.noticesNow().map { it.body }}" }) {
            shell.noticesNow().any { n -> n.answer && words.all { it in n.body } }
        }
        var n = 0
        while (shell.noticesNow().isNotEmpty() && n++ < 10) {
            // in its grace a box passes every gesture to the window
            settle("the notice up")
            var k = 0
            while (!shell.onLoop { shell.notifications.focused } && k++ < 2 * Notifications.GRACE_STEPS) { shell.graceStepByHand(); settle("a step of its grace") }
            assertTrue(shell.onLoop { shell.notifications.focused }, "the notice never took the gesture focus")
            back()
        }
        assertEquals("[]", shell.noticesNow().map { it.body }.toString(), "the notices are dismissed")
    }
}
