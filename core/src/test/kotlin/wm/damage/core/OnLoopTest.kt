package wm.damage.core

import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.SimTransport
import wm.damage.core.wire.EvenHubMsg

/** The door a test reads the shell's loop through (`OnLoop.kt`, `Shell.readOnLoopForTest`). */
class OnLoopTest {

    /** `Dispatchers.Default`, except that what is dispatched between [hold] and [release] waits for the release, in order. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val kept = ArrayList<Pair<CoroutineContext, Runnable>>()
        private var state = 0          // 0 not yet, 1 held, 2 released for good
        @Synchronized fun hold() { if (state == 0) state = 1 }
        @Synchronized fun keeps(): Int = kept.size
        fun release() { val go = synchronized(this) { state = 2; kept.toList().also { kept.clear() } }; for ((c, b) in go) Dispatchers.Default.dispatch(c, b) }
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(this) { if (state == 1) { kept += context to block; return } }
            Dispatchers.Default.dispatch(context, block)
        }
    }

    /**
     * C4 K4bF (the walk's "the chord right after the start opens the switcher", red in `k4b-g1` at stage 6 and once on another
     * tree at stage 5): a start returns with its loop LAUNCHED, and a busy machine begins it later. A read asked in between
     * was answered at once on the test's thread — ahead of the chord already queued — because the loop did not count as
     * running yet. Here the loop is kept from beginning: the read waits for it and is answered behind the chord.
     */
    @Test
    fun aReadAskedBeforeTheLoopHasBegunIsAnsweredBehindWhatWasQueued_K4bF(): Unit = runBlocking {
        val d = HeldDispatcher()
        val scope = CoroutineScope(SupervisorJob() + d)
        val simScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tmp = Files.createTempDirectory("damage-onloop")
        val shell = Shell(FakeText(), SimTransport(GlassFirmwareSim(), simScope, SimTransport.Timing(instant = true)),
            Persistence(tmp.resolve("s.json")), null, scope) { Shell.LocalClock(12, 0, "12:00", "PM") }
        try {
            d.hold()                   // the start itself runs here, on the caller; what it launches on the shell's scope does not begin
            shell.start()
            assertTrue(d.keeps() > 0, "the rig: the loop is launched and has not begun")
            for (g in intArrayOf(EvenHubMsg.EV_RING_LONG_PRESS, EvenHubMsg.EV_RING_LONG_PRESS_RELEASE, EvenHubMsg.EV_DOUBLE_CLICK)) shell.postGesture(g)
            val open = shell.readOnLoopForTest { shell.switcherIsOpen }
            assertFalse(open.isDone, "the read was answered before the loop began, ahead of the chord queued before it")
            d.release()
            assertTrue(open.get(10, TimeUnit.SECONDS), "read behind the chord: the switcher is open")
        } finally {
            d.release()
            shell.stop()
            scope.cancel(); simScope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }
}
