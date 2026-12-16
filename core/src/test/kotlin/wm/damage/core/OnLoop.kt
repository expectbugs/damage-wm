package wm.damage.core

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import wm.damage.core.shell.Notifications
import wm.damage.core.shell.Shell

/*
 * C3 AH3: the one door for a test to read what the shell's loop changes in place — its notices, its staged records,
 * its programs — while the loop runs on another thread. A copy taken on the test's thread can overlap the loop's
 * change: `Notifications.queued()` read at size 1 while the loop's `post` added a notice and `show()` took it at once
 * threw "index: 0, size: 0" (GlyphSubsetShellTest, gate g18), and the shown box and the queue read one after the other
 * can see a notice in neither place. Read here, the block is one turn of the loop: nothing of the loop runs during it,
 * so it is one evaluation of one state, not a wait for anything. Its 10 s bound is a failure's, never a decision.
 */

/** [block] evaluated once on this shell's loop ([Shell.readOnLoopForTest]). */
internal fun <T> Shell.onLoop(block: () -> T): T = unwrapped { readOnLoopForTest(block).get(10, TimeUnit.SECONDS) }

/**
 * Stage FLK3B: [waitUntil] deciding on ONE evaluation ON this shell's loop, taken while the shell is idle apart from that
 * sample ([Shell.sampleIdle]). [cond] runs on the loop, so it reads the shell directly — never through a rig's `onLoop`,
 * which posts to the loop and would wait on it from inside it. [beside], read first on the test's thread, holds the terms
 * that are not the shell's: the model's (under its lock) and a recorder's; the loop is asked only when they hold. A throw
 * in [cond] is carried back and thrown here (on the loop it would leave the sample unanswered).
 *
 * The form it replaces, `onLoop { … } == x && isQuiescent()`, read quiescence while the loop still handled the read's own
 * message: the loop runs a whole pump after every message before it counts it done, so the test's thread, woken by the
 * answer, saw `queued` 1 unless the loop won that race. Measured 2026-12-08 (`FLK3.md`): a notch the shell ended in
 * 575 ms was seen after 1.45–20 s, and once not within the wait's 30 s (`ShipRowsListTest`, 0.87's battery). The same
 * class as `MusicLaneShellTest.settledWithin` (stage L2A1Z).
 */
internal suspend fun Shell.waitIdle(maxMs: Long, stepMs: Long = 5, message: () -> String, beside: () -> Boolean = { true }, cond: () -> Boolean) {
    suspend fun once(): Boolean {
        if (!beside()) return false
        val got = sampleIdle { runCatching(cond) } ?: return false
        return got.getOrThrow()
    }
    val t0 = System.currentTimeMillis()
    var ok = once()
    while (!ok && System.currentTimeMillis() - t0 < maxMs) { delay(stepMs); ok = once() }
    if (!ok) throw AssertionError(message())
}

/** The notices this shell holds — the shown box first, then the queue — read in one turn of its loop. */
internal fun Shell.noticesNow(): List<Notifications.Notice> = onLoop { listOfNotNull(notifications.current) + notifications.queued() }

/** The queue behind the shown box, read in one turn of the shell's loop. */
internal fun Shell.queuedNow(): List<Notifications.Notice> = onLoop { notifications.queued() }
