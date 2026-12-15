package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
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

/** Hold'em's custom-amount keyboard names the action the table holds (bet or raise). */
class HoldemAmountKeyboardTest {
    private suspend fun settle(shell: Shell, what: String) {
        waitUntil(20_000, 10, { "the shell did not settle: $what" }) { shell.isQuiescent() }
    }

    private suspend fun await(what: String, cond: () -> Boolean) {
        waitUntil(20_000, 20, { "did not converge: $what" }) { cond() }
    }

    /**
     * §29 #5 (the live walk) — the custom-amount keyboard's title said "raise
     * to" whatever the table held; over a checked-through flop the row it came
     * from says "Bet →" and the confirm it leads to says "Bet". The verb now
     * follows the bet on the table, as the sizing rows already did.
     */
    @Test
    fun theCustomAmountKeyboardNamesTheActionOnTheTable(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("r29-kb")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
            val shell = Shell(FakeText(), transport, Persistence(tmp.resolve("state.json")), null, scope)
            val win = wm.damage.core.windows.games.GamesWindow(FakeText(), scope)
            win.roster.worldSeed = 20260905L
            shell.register(win)
            shell.start()
            settle(shell, "boot")
            shell.services.runOnShell { win.appSettings().first { it.name == "Bot pace" }.apply("instant") }
            shell.postGesture(EvenHubMsg.EV_CLICK)                  // Main row 0 = Games
            await("Games opens") { shell.currentWindowId() == "games" }
            shell.postGesture(EvenHubMsg.EV_CLICK)                  // Hold'em → tables
            await("tables") { win.levelName == "TABLES" }
            shell.postGesture(EvenHubMsg.EV_CLICK)                  // Regular → the buy-in confirm
            await("buy-in confirm") { shell.menuIsOpen }
            val sit = shell.menuLabels.indexOfFirst { it.startsWith("Sit down") }
            repeat((sit - shell.menuCursor).coerceAtLeast(0)) { shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
            shell.postGesture(EvenHubMsg.EV_CLICK)
            await("the table runs") { win.tableRunning }
            // walk decisions until one offers a BET (nobody has bet yet), and
            // there ask for the custom amount — checking through the others
            var titles = ArrayList<String>()
            var found = false
            for (decision in 0 until 12) {
                await("decision $decision") { win.isMyTurn || win.handIsComplete || !win.tableRunning }
                if (win.handIsComplete) { shell.postGesture(EvenHubMsg.EV_CLICK); settle(shell, "deal"); continue }
                if (!win.isMyTurn) break
                shell.postGesture(EvenHubMsg.EV_CLICK)              // the action level
                await("action menu") { shell.menuIsOpen }
                val sizing = shell.menuLabels.indexOfFirst { it.startsWith("Bet") || it.startsWith("Raise") }
                val betting = shell.menuLabels.any { it.startsWith("Bet") }
                repeat((sizing - shell.menuCursor).mod(shell.menuLabels.size)) { shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
                shell.postGesture(EvenHubMsg.EV_CLICK)              // the sizing ladder
                await("sizing") { shell.menuIsOpen && shell.menuLabels.any { it == "Custom" } }
                val custom = shell.menuLabels.indexOf("Custom")
                repeat((custom - shell.menuCursor).mod(shell.menuLabels.size)) { shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
                shell.postGesture(EvenHubMsg.EV_CLICK)
                await("the keyboard") { shell.keyboardIsOpen }
                val title = shell.keyboardTitle ?: ""
                titles.add(title)
                val want = if (betting) "bet " else "raise to "
                assertTrue(title.startsWith(want), "the keyboard names the action on the table: '$title' for a ${if (betting) "bet" else "raise"}")
                shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)       // ROW level: cancels (draft kept)
                settle(shell, "keyboard cancel")
                if (shell.keyboardIsOpen) {                         // it was at the KEY level: once more
                    shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
                    settle(shell, "keyboard cancel 2")
                }
                assertTrue(!shell.keyboardIsOpen && win.levelName == "TABLE", "back on the table (${win.levelName})")
                if (betting) { found = true; break }
                // facing a bet: take the contextual row (fold) to move on
                shell.postGesture(EvenHubMsg.EV_CLICK)
                await("action menu again") { shell.menuIsOpen }
                repeat((0 - shell.menuCursor).mod(shell.menuLabels.size)) { shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
                shell.postGesture(EvenHubMsg.EV_CLICK)              // row 0 → its confirm
                await("confirm") { shell.menuIsOpen && shell.menuLabels.firstOrNull() == "Cancel" }
                shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM)
                shell.postGesture(EvenHubMsg.EV_CLICK)
                settle(shell, "acted")
            }
            assertTrue(found, "no decision with a bet available in 12 tries (titles seen: $titles)")
            shell.stop()
        } finally {
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }
}
