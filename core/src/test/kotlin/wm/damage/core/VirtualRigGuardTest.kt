package wm.damage.core

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC; this tests the stepped
 * test clock's guard, nothing here contacts a device.
 */

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** [VirtualTime]'s guard: work that runs without pause at one instant of the stepped clock fails the wait that is running,
 *  with the wait's message and the guard's, where the wait's own bound would never come. */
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

    private fun assertTheGuardFails(start: (RigTime, CoroutineScope) -> Unit) {
        val e = assertFailsWith<AssertionError> {
            virtualTest {
                val vt = RigTime.current()
                start(vt, vt.newScope())
                vt.until(60_000, { "the pin's wait" }) { false }
            }
        }
        assertTrue(e.message?.startsWith("the pin's wait — the shell is running without pause") == true, "${e.message}")
    }
}
