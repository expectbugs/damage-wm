package wm.damage.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import wm.damage.core.shell.ActivationSource
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.SimTransport
import wm.damage.core.windows.games.GamesWindow
import wm.damage.core.wire.EvenHubMsg

/**
 * The 2026-09-04 whole-codebase review (`HANDOFF.md` §28) — pins for the
 * verified defects.
 */
class HoldemMidDecisionTest {

    private class Rig(tmp: Path) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = Persistence(tmp.resolve("state.json"))
        val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
        val shell = Shell(FakeText(), transport, store, null, scope)
        val win = GamesWindow(FakeText(), scope)

        init {
            win.roster.worldSeed = 20260905L
            shell.register(win)
        }

        suspend fun start() {
            shell.start()
            shell.postGesture(EvenHubMsg.EV_CLICK)      // Main row 0 = Games
            settle()
        }

        suspend fun stop() {
            shell.stop()
            scope.cancel()
        }

        suspend fun settle(what: String = "") {
            waitUntil(20_000, 10, { "the shell did not settle $what" }) { shell.isQuiescent() }
        }

        suspend fun await(what: String, ms: Long = 20_000, cond: () -> Boolean) {
            waitUntil(ms, 20, { "did not converge: $what (title=${win.title()} level=${win.levelName})" }) { cond() }
        }

        suspend fun tap() { shell.postGesture(EvenHubMsg.EV_CLICK); settle() }
        suspend fun back() { shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle() }
        suspend fun down() { shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); settle() }

        suspend fun menuPick(label: String) {
            assertTrue(shell.menuIsOpen, "no menu is open (wanted '$label')")
            val i = shell.menuLabels.indexOfFirst { it == label || it.startsWith(label) }
            assertTrue(i >= 0, "menu row '$label' not in ${shell.menuLabels}")
            repeat((i - shell.menuCursor).mod(shell.menuLabels.size)) { down() }
            tap()
        }

        suspend fun sitDown() {
            await("the games root") { win.title() == "games" }
            tap()                                     // Hold'em -> the table select
            await("the table list") { win.title() == "hold'em" }
            tap()                                     // Regular
            await("the buy-in confirm") { shell.menuIsOpen }
            menuPick("Sit down")
            await("the table") { win.levelDepth() == 2 && win.title().startsWith("hold'em ·") }
        }

        /** Take the contextual give-up row (Check or Fold) through its confirm.
         *  The pace is set to its slowest first: the test leaves the table
         *  INSIDE the pace that follows, and 600 ms is a narrow window on a
         *  loaded machine — the precondition below would then fail loudly for
         *  a reason that has nothing to do with the defect. */
        suspend fun giveUp() {
            shell.services.runOnShell { win.appSettings().first { it.name == "Bot pace" }.apply("1.5 s") }
            await("your turn") { win.isMyTurn }
            tap()
            await("the action level") { shell.menuIsOpen }
            menuPick(shell.menuLabels.first { it.startsWith("Fold") || it.startsWith("Check") })
            await("the confirm") { shell.menuIsOpen && shell.menuLabels.firstOrNull() == "Cancel" }
            down()
            tap()
            await("the action reached the engine") { !shell.menuIsOpen }
        }
    }

    /**
     * §28 #G1 — the pacer STALLED after a back-and-return inside one bot's
     * pace. `back()` bumped the pacer generation; re-entering the table found
     * `thinking` still set and did nothing; the stale decision then cleared
     * `thinking` and, seeing the bumped generation, returned without pumping.
     * Nothing scheduled the next decision: the table sat on "Roy G. …" until a
     * tap, and that tap SKIPPED the pacing for the rest of the street. Every
     * other invalidation (deactivating the window, a restore) had the same
     * hole. The fix: whoever invalidates the pacer also clears `thinking`, and
     * a superseded completion never touches it.
     */
    @Test
    fun backingOutAndReturningMidDecisionDoesNotStallTheTable(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-r28-pacer")
        val r = Rig(tmp)
        try {
            r.start()
            r.sitDown()
            r.giveUp()
            // the bots are deciding now, on the 600 ms pace; a stalled hand
            // would already be complete or already back on Adam, which would
            // make this test vacuous — so the precondition is asserted
            assertTrue(!r.win.isMyTurn && !r.win.handIsComplete && r.win.tableRunning,
                "precondition: a bot must be deciding when the window is left")
            r.back()                                          // TABLE -> GAMES, mid-decision
            r.await("back at the games root") { r.win.levelName == "GAMES" }
            r.tap()                                           // Hold'em -> straight back to the table
            r.await("the table again") { r.win.levelName == "TABLE" }
            // the stale decision lands within its pace; the table must keep
            // moving on its own afterwards — without a tap, without a scroll
            r.await("the hand keeps moving after the return", ms = 15_000) {
                r.win.isMyTurn || r.win.handIsComplete || !r.win.tableRunning
            }
        } finally {
            r.stop()
        }
    }

    /** The same stall through the window's own activation hooks — the
     *  switcher path: leave for another window and come back inside a pace. */
    @Test
    fun deactivatingAndReactivatingMidDecisionDoesNotStallTheTable(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-r28-pacer2")
        val r = Rig(tmp)
        try {
            r.start()
            r.sitDown()
            r.giveUp()
            assertTrue(!r.win.isMyTurn && !r.win.handIsComplete && r.win.tableRunning,
                "precondition: a bot must be deciding when the window is left")
            r.shell.services.runOnShell {
                r.win.onDeactivate()
                r.win.onActivate(r.shell.services, ActivationSource.SWITCHER)
            }
            r.await("the hand keeps moving after the reactivation", ms = 15_000) {
                r.win.isMyTurn || r.win.handIsComplete || !r.win.tableRunning
            }
        } finally {
            r.stop()
        }
    }
}
