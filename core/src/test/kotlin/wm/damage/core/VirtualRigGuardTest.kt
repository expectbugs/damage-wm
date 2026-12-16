package wm.damage.core

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC; this tests the stepped
 * test clock's guard, nothing here contacts a device.
 */

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** [VirtualTime]'s guards: work that runs without pause at one instant of the stepped clock fails the wait that is running,
 *  with the guard's message and without building the wait's own, where the wait's own bound would never come; a test body
 *  suspended on something that never comes, while the clock runs on from one periodic task to the next, fails at the
 *  second guard's bound. */
class VirtualRigGuardTest {

    /** Work on a rig's scope that re-posts itself without pause, reading the rig's clock at each turn as the shell's loop
     *  does: a spin across tasks of the scheduler. */
    @Test
    fun workThatRePostsItselfWithoutPauseFailsTheWait() = assertTheGuardFails { vt, scope ->
        scope.launch { while (true) { vt.millis(); yield() } }
    }

    /** One task that never yields, reading the clock at each turn, as the shell's loop does while its channel is never
     *  empty: the scheduler never gets the step back. */
    @Test
    fun aTaskThatNeverYieldsFailsTheWait() = assertTheGuardFails { vt, scope ->
        scope.launch { while (true) vt.nanos() }
    }

    /** A wait the first guard fails does not build its own message: after a spin, what a test's message reads (a
     *  journal, a log, a record list) may have grown without bound. */
    @Test
    fun aWaitTheGuardFailsDoesNotBuildItsOwnMessage() {
        var built = 0
        val e = assertFailsWith<AssertionError> {
            virtualTest {
                val vt = RigTime.current()
                vt.newScope().launch { while (true) vt.nanos() }
                vt.until(60_000, { built++; "the pin's wait, whose message reads what the spin grew" }) { false }
            }
        }
        assertEquals(0, built, "the wait's message was built after the spin: ${e.message}")
        assertTrue(GUARD.matches(e.message.orEmpty()), "${e.message}")
    }

    /** The body suspended outside the rig's waits on something that never comes, with a periodic task on a rig's scope
     *  (the transport's maintenance): `runTest` runs that task's next turn, then the next, without end. */
    @Test
    fun aBodySuspendedOnWhatNeverComesFailsAtTheSecondGuardsBound() {
        val e = assertFailsWith<AssertionError> {
            virtualTest {
                RigTime.current().newScope().launch { while (true) delay(1_000) }
                CompletableDeferred<Unit>().await()
            }
        }
        assertTrue(e.message?.startsWith("the stepped clock ran ${VirtualTime.RUNAWAY_MS / 3_600_000} h ahead while the test's body was suspended") == true,
            "${e.message}")
    }

    /** The shape measured on the shell: the body waits, where cancelling it does not reach, for a rig scope to end (the
     *  shell's stop waits on its scope in a `NonCancellable` block of the keeper's) while a periodic task keeps that scope
     *  alive. Only the end of the rig's scopes releases it; the body then returns with no failure of its own, and the
     *  test still fails, with the guard's message alone. */
    @Test
    fun aBodyWaitingUncancellablyOnARigScopesEndFailsAtTheSecondGuardsBound() {
        val e = assertFailsWith<AssertionError> {
            virtualTest {
                val s = RigTime.current().newScope()
                s.launch { while (true) delay(1_000) }
                withContext(NonCancellable) { s.coroutineContext.job.join() }
            }
        }
        assertEquals("the stepped clock ran ${VirtualTime.RUNAWAY_MS / 3_600_000} h ahead while the test's body was suspended: " +
            "a wait outside the rig's waits that never returns", e.message)
    }

    private fun assertTheGuardFails(start: (RigTime, CoroutineScope) -> Unit) {
        val e = assertFailsWith<AssertionError> {
            virtualTest {
                val vt = RigTime.current()
                start(vt, vt.newScope())
                vt.until(60_000, { "the pin's wait" }) { false }
            }
        }
        assertTrue(GUARD.matches(e.message.orEmpty()), "${e.message}")
    }

    private companion object {
        /** The first guard's failure, whole. */
        val GUARD = Regex("the shell is running without pause: \\d+ reads of the rig's clock at virtual ms \\d+, no time passing " +
            "\\(the guard's limit 1000000\\) — the wait's own message is not built after a spin; the stack trace names the wait")
    }
}
