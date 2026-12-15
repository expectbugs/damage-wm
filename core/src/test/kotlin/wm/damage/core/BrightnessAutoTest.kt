package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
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

/** The Brightness row's ladder returns to auto one notch below 0 %. */
class BrightnessAutoTest {
    private suspend fun settle(shell: Shell, what: String) {
        waitUntil(20_000, 10, { "the shell did not settle: $what" }) { shell.isQuiescent() }
    }

    private suspend fun await(what: String, cond: () -> Boolean) {
        waitUntil(20_000, 20, { "did not converge: $what" }) { cond() }
    }

    /**
     * §29 #4 (the live walk) — the Brightness row's ladder had no way back to
     * auto: a notch left auto at the stored level and the manual ladder ended
     * at 0 %, so a brightness touched once on the glasses stayed manual for
     * good. One notch below 0 % is auto again.
     */
    @Test
    fun brightnessReturnsToAutoBelowZero(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("r29-bright")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
            val shell = Shell(FakeText(), transport, Persistence(tmp.resolve("state.json")), null, scope)
            shell.start()
            settle(shell, "boot")
            assertTrue(shell.settings.brightnessAuto, "auto by default")
            shell.postGesture(EvenHubMsg.EV_CLICK)          // Main: the only row is Settings
            await("Settings opens") { shell.currentWindowId() == "settings" }
            shell.postGesture(EvenHubMsg.EV_CLICK)          // Global
            settle(shell, "global")
            shell.postGesture(EvenHubMsg.EV_CLICK)          // row 0 = Brightness: adjust
            settle(shell, "adjust")
            shell.postGesture(EvenHubMsg.EV_SCROLL_TOP)     // nothing sits below auto
            settle(shell, "below auto")
            assertTrue(shell.settings.brightnessAuto, "a notch down from auto stays auto")
            shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM)  // a notch up leaves auto at the stored level
            settle(shell, "manual")
            assertTrue(!shell.settings.brightnessAuto, "a notch up leaves auto")
            val level = shell.settings.brightness
            assertTrue(level in 0..100)
            repeat(level / 5) { shell.postGesture(EvenHubMsg.EV_SCROLL_TOP) }   // down to the floor
            settle(shell, "to the floor")
            assertEquals(0, shell.settings.brightness, "the ladder floors at 0 %")
            assertTrue(!shell.settings.brightnessAuto, "0 % is still manual")
            shell.postGesture(EvenHubMsg.EV_SCROLL_TOP)     // one below the floor
            settle(shell, "below the floor")
            assertTrue(shell.settings.brightnessAuto, "one notch below 0 % is auto again")
            shell.postGesture(EvenHubMsg.EV_SCROLL_TOP)     // and it stays there — no flip-flop
            settle(shell, "still auto")
            assertTrue(shell.settings.brightnessAuto, "auto is the foot of the ladder")
            shell.stop()
        } finally {
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }
}
