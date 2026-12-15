package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.WindowView

/** A wheel closed or cancelled mid-spin stops spinning, and the shell settles. */
class WheelSpinCancelTest {
    // ================================================================ §30 #12
    /**
     * 🔴 A wheel closed mid-spin stops spinning.
     *
     * `Switcher.spinning` is what the shell's frame loop reads to decide it
     * owes another Pump, and `Shell.isQuiescent()` reads the same flag. The
     * drum is stepped only while the wheel is OPEN, and `close()` left
     * `spinPos` short of the cursor — so a scroll followed by a commit or a
     * cancel inside the four animation frames left the flag true for ever:
     * an unbounded loop of empty frames and a shell that never reported
     * itself idle. The oracle walk found it at h=288 step 180.
     */
    @Test fun aWheelClosedMidSpinStopsSpinning() {
        for (howItEnds in listOf("close", "reopen")) {
            val sw = wm.damage.core.shell.Switcher(FakeText())
            val a = NamedWin("a", "A")
            val b = NamedWin("b", "B")
            val c = NamedWin("c", "C")
            sw.openWith(a, listOf(a, b, c))
            assertTrue(!sw.spinning, "a wheel at rest does not spin")
            sw.scroll(1)
            assertTrue(sw.spinning, "a fresh notch spins")
            sw.close()
            assertTrue(!sw.spinning, "$howItEnds: a closed wheel is not spinning")
            if (howItEnds == "reopen") {
                sw.openWith(a, listOf(a, b, c))
                assertTrue(!sw.spinning, "a reopened wheel starts at rest")
            }
        }
    }

    /** The same defect where it was actually felt: the shell must reach
     *  quiescence after the wheel is scrolled and then cancelled. */
    @Test fun theShellSettlesAfterAWheelIsCancelledMidSpin() = kotlinx.coroutines.runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tmp = Files.createTempDirectory("review30-wheel")
        try {
            val store = wm.damage.core.shell.Persistence(tmp.resolve("state.json"))
            // §1.2: a bare long-press is a no-op by default; the direct open
            // is the Settings choice, which is what this pin needs
            store.put("shell.settings", wm.damage.core.shell.ShellSettings(
                longPress = wm.damage.core.shell.ShellSettings.LongPress.SWITCHER).toJson())
            val transport = wm.damage.core.transport.SimTransport(
                wm.damage.core.sim.GlassFirmwareSim(), scope,
                wm.damage.core.transport.SimTransport.Timing(instant = true))
            val shell = wm.damage.core.shell.Shell(FakeText(), transport, store, null, scope)
            shell.register(NamedWin("one", "One"))
            shell.register(NamedWin("two", "Two"))
            shell.start()
            suspend fun settle(what: String) {
                waitUntil(30_000, 5, { "$what: ${shell.quiescenceReport()}" }) { shell.isQuiescent() }
            }
            settle("boot")
            // open a window first: from a bare boot the wheel holds only
            // "Main" and a scroll of a one-entry drum is not a spin at all
            shell.postGesture(wm.damage.core.wire.EvenHubMsg.EV_CLICK)
            settle("a window is focused")
            shell.postGesture(wm.damage.core.wire.EvenHubMsg.EV_RING_LONG_PRESS)
            shell.postGesture(wm.damage.core.wire.EvenHubMsg.EV_RING_LONG_PRESS_RELEASE)
            settle("the wheel is open")
            assertTrue(shell.switcherIsOpen, "the long-press opens the wheel")
            assertTrue(shell.switcherEntryCount > 1, "the wheel needs more than one entry to spin")
            // BOTH from the loop itself, so the cancel is already queued behind
            // the scroll and lands inside the four animation frames — posting
            // them from the test thread races the loop and passes either way,
            // which is a pin that proves nothing (the §26 vacuous-pin lesson)
            shell.services.runOnShell {
                shell.postGesture(wm.damage.core.wire.EvenHubMsg.EV_SCROLL_BOTTOM)
                shell.postGesture(wm.damage.core.wire.EvenHubMsg.EV_DOUBLE_CLICK)
            }
            settle("the wheel was cancelled mid-spin")
            shell.stop()
        } finally {
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }

    /** A window that exists only to carry a NAME into the switcher. */
    private class NamedWin(id: String, name: String) :
        wm.damage.core.shell.DamageWindow(id, name, wm.damage.core.gfx.IconKind.FILES) {
        private val model = wm.damage.core.shell.ListModel()
        override fun view(): WindowView = WindowView.ListView(model, { 0 },
            { _: Gray8, _: Int, _: Rect, _: Boolean -> }, { _: Gray8, _: Rect, _: Int -> }, { })
        override fun title() = "root"
        override fun summary() = Summary("root")
        override fun saveState() = kotlinx.serialization.json.JsonObject(emptyMap())
        override fun restoreState(state: kotlinx.serialization.json.JsonObject) {}
    }
}
