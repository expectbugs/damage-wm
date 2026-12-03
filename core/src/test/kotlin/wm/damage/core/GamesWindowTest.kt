package wm.damage.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.ActivationSource
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.SimTransport
import wm.damage.core.windows.games.holdem.HoldemRules
import wm.damage.core.wire.EvenHubMsg

/**
 * The GAMES window through the real shell (`HOLDEM.md` M4/M6): the grammar,
 * the four heights, the confirm policy, persistence and the §3 activation
 * rule. The engine's own correctness is `HoldemEngineTest`; this is the
 * window's.
 */
class GamesWindowTest {

    private class Rig(tmp: Path, val height: Int = 480) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = Persistence(tmp.resolve("state.json"))
        val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
        val shell = Shell(FakeText(), transport, store, null, scope)
        // S1-1 fix round 1, ruling 1.9: the scene pins its world seed (a scripted scene pins its seed). A seed from the
        // clock dealt, on 2 of seeds 1..300 (53 and 123), a first hand where he is the big blind and everyone folds to
        // him: he wins it without acting, the result stays up until he acts (verdict 29), and `your turn` never came
        // (the one recorded miss, build066/W-R3-built.md:132)
        /** S1-5 G: the record the presenter writes its world to (a restart reads it again). */
        val record = wm.damage.core.app.MemoryRecord(wm.damage.core.windows.games.GamesCore.ACTIONS)
        private val core = wm.damage.core.windows.games.GamesCore()
        val win = wm.damage.core.windows.games.GamesGlasses(FakeText(), scope, core,
            wm.damage.core.app.LocalWindowSource(core, record), worldSeed = SEED)

        init {
            if (height != 480) store.put("shell.settings", ShellSettings(heightMode = height).toJson())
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
            waitUntil(20_000, 10, { "the shell did not settle $what — ${shell.quiescenceReport()}" }) { shell.isQuiescent() }
            // the REPORT, not just the verdict: "did not settle" alone told a
            // later reader nothing about which half was still moving, and one
            // flake of exactly this shape turned out to be a real defect
            // (the wheel that never stopped spinning — review §30)
        }

        suspend fun await(what: String, ms: Long = 20_000, cond: () -> Boolean) {
            waitUntil(ms, 20, { "did not converge: $what (title=${win.title()})" }) { cond() }
        }

        suspend fun tap() { shell.postGesture(EvenHubMsg.EV_CLICK); settle() }
        suspend fun back() { shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle() }
        suspend fun down() { shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); settle() }
        suspend fun up() { shell.postGesture(EvenHubMsg.EV_SCROLL_TOP); settle() }

        /** Pick the open menu's row by NAME — never by counting notches, so a
         *  new row cannot silently change what a test selects. */
        suspend fun menuPick(label: String) {
            assertTrue(shell.menuIsOpen, "no menu is open (wanted '$label')")
            val i = shell.menuLabels.indexOfFirst { it == label || it.startsWith(label) }
            assertTrue(i >= 0, "menu row '$label' not in ${shell.menuLabels}")
            repeat((i - shell.menuCursor).mod(shell.menuLabels.size)) { down() }
            tap()
        }

        /** Sit down at [spec] and settle onto the table. */
        suspend fun sitDown(spec: HoldemRules.Table = HoldemRules.Table.REGULAR) {
            await("the games root") { win.title() == "games" }
            tap()                                     // Hold'em -> the table select
            await("the table list") { win.title() == "hold'em" }
            repeat(spec.ordinal) { down() }
            tap()
            await("the buy-in confirm") { shell.menuIsOpen }
            menuPick("Sit down")
            await("the table") { win.levelDepth() == 2 && win.title().startsWith("hold'em ·") }
        }
    }

    // ================================================================ review 3
    /**
     * A refill SETS the cash to the base, so above it the money goes DOWN.
     * "Refill to $1,000?" over $3,400 reads like a top-up and is not one
     * (review pass 3, 2026-09-04) — the confirm has to say which way.
     */
    @Test
    fun refillingFromAboveTheBaseSaysWhatItCosts(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-games-refill")
        val r = Rig(tmp)
        try {
            r.start()
            r.win.bankroll.cash = 3_400
            r.await("the games root") { r.win.title() == "games" }
            r.down(); r.down()                                  // Bankroll
            r.tap()
            r.await("the bankroll level") { r.win.levelName == "BANKROLL" }
            r.tap()                                             // the bankroll menu
            r.await("the bankroll menu") { r.shell.menuIsOpen }
            r.menuPick("Refill")
            r.await("the refill confirm") { r.shell.menuIsOpen }
            val said = listOf(r.shell.boxNow()!!.confirm!!.confirm.body)
            assertTrue(said.any { it.contains("LOSE") } &&
                said.any { it.contains("$3,400") },
                "the confirm must say the money goes down, and from what: $said")
            r.back()                                            // cancel it
            assertEquals(3_400, r.win.bankroll.cash, "cancelling changed the cash")
            // and below the base it reads as the top-up it is
            r.win.bankroll.cash = 200
            r.tap()
            r.await("the bankroll menu again") { r.shell.menuIsOpen }
            r.menuPick("Refill")
            r.await("the refill confirm again") { r.shell.menuIsOpen }
            val said2 = listOf(r.shell.boxNow()!!.confirm!!.confirm.body)
            assertTrue(said2.none { it.contains("LOSE") },
                "a real refill must not warn about losing anything: $said2")
        } finally {
            r.stop()
        }
    }


    /** The record's item [name] now, and a write of it by another surface. */
    private fun item(r: Rig, name: String): JsonElement? =
        r.record.executor.call { r.record.stateOf("games").itemNamed(name)?.takeIf { !it.gone }?.value }
    private suspend fun elsewhere(r: Rig, name: String, v: JsonElement) {
        r.record.executor.call { r.record.submit("games", wm.damage.core.app.Draft(wm.damage.core.windows.games.GamesCore.A_PLAY, listOf(name), v)) }
        r.shell.onLoop { }                                      // the record told its watchers in that call; what they posted has run
        r.settle("$name written by another surface")
    }
    private fun log(r: Rig) = (item(r, "table") as JsonObject)["table"]!!.jsonObject["log"]!!.jsonArray

    /**
     * POP P4s (D96): Games' confirms are the one confirm: a buy-in, an action, a cash-out and a refill rest on Cancel, where a
     * tap does nothing. P4aF (D110 item 4): an act goes to the table as it is at the act — another surface may have written it
     * under the box — and the record holds it. The record in memory. Red on `9fba16df`: "Confirm · Fold". On
     * `fe166830`, with the shape checks printed, it is green: the rest, the table read at the act, the cash-out and the
     * refill stood. P4b (P4a-V2, 1): the table another surface wrote has a bot's seat to act: the act is refused in words and the
     * record holds no entry by that seat. Red on `e181161c`: his Fold was played for the bot. Its rows:
     * `P4aF-games-the-table-before`, `P4b-games-plays-a-bots-seat`.
     */
    @Test
    fun gamesConfirmsRestOnCancelAndActOnTheTableThereIs_P4s(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-games-confirms")
        val r = Rig(tmp)
        val h = ConfirmHands(r.shell)
        try {
            r.start()
            r.await("the games root") { r.win.title() == "games" }
            // the refill: the cash it names
            h.down(2)
            h.tap(); r.await("the bankroll level") { r.win.levelName == "BANKROLL" }; r.settle()
            elsewhere(r, "bankroll", wm.damage.core.windows.games.kit.Bankroll(cash = 3_400).toJson())
            h.tap(); h.pick("Refill")
            val f = h.asked("the refill"); h.rest("the refill")
            assertEquals(3_400 to 0, r.win.bankroll.cash to r.win.bankroll.loserCount, "a tap at rest refills nothing")
            h.one(f, "Refill?", "Refill", false, "$3,400", "LOSE")
            h.tap(); h.pick("Refill"); h.asked("the refill"); h.act()
            r.await("refilled") { r.win.bankroll.cash == 1_000 && r.win.bankroll.loserCount == 1 }
            h.back(); r.await("the games root again") { r.win.title() == "games" }; r.settle(); h.up(2)

            h.tap(); r.await("the table list") { r.win.title() == "hold'em" }
            h.down(HoldemRules.Table.REGULAR.ordinal)
            val cash = r.win.bankroll.cash
            h.tap()
            val b = h.asked("the buy-in"); h.rest("the buy-in")
            assertEquals(cash, r.win.bankroll.cash, "a tap at rest buys nothing"); assertFalse(r.win.tableRunning)
            h.one(b, "Sit down?", "Sit down", false, HoldemRules.Table.REGULAR.label)
            h.tap(); h.asked("the buy-in"); h.act()
            r.await("the table") { r.win.levelDepth() == 2 && r.win.title().startsWith("hold'em ·") }
            r.await("your turn") { r.win.isMyTurn }; r.settle()

            // an action: the give-up row
            val n = log(r).size
            h.tap()
            val row = r.shell.boxNow()!!.rows[0]
            h.pick(row)
            val a = h.asked("the action"); h.rest("the action")
            assertTrue(r.win.isMyTurn && log(r).size == n, "a tap at rest plays nothing")
            h.one(a, "$row?", row, false)
            // another surface writes the table under the box, as it stood at the hand's start: a bot is to act there. The loop is
            // held while the write and his tap on the act queue up behind it, so the bot's own decision always comes after them
            h.tap(); h.pick(row); h.asked("the action")
            val v = item(r, "table")!!.jsonObject
            val stake = 1 + v["myStake"]!!.jsonPrimitive.int
            val turn = java.util.concurrent.CountDownLatch(1); var his = true; var said = ""
            r.shell.services.runOnShell { check(turn.await(30, java.util.concurrent.TimeUnit.SECONDS)) { "the held turn was never let go" } }
            r.record.executor.call { r.record.submit("games", wm.damage.core.app.Draft(wm.damage.core.windows.games.GamesCore.A_PLAY,
                listOf("table"), JsonObject(v + ("myStake" to JsonPrimitive(stake))))) }
            r.shell.services.runOnShell { his = r.win.isMyTurn }
            r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); r.shell.postGesture(EvenHubMsg.EV_CLICK)
            r.shell.services.runOnShell { said = "${r.win.javaClass.getDeclaredField("notice").also { it.isAccessible = true }.get(r.win)}" }   // drawn on the table, not in the title
            turn.countDown(); r.settle("the act on the table there is")
            assertEquals(false to false, his to r.shell.menuIsOpen, "the scene: a bot was to act on the table there is, and the act was tapped")
            assertEquals("[]" to true, log(r).drop(n).toString() to ("wait for your turn" in said),
                "no entry in the record is by another seat, and the refusal is said ('$said')")
            // at his turn the act is played on that table, and the record holds both
            r.await("your turn again") { r.win.isMyTurn }; r.settle()
            h.tap(); h.pick(r.shell.boxNow()!!.rows[0]); h.asked("the action"); h.act()
            r.await("played on the table there is: ${log(r)}") { log(r).size > n || r.win.handIsComplete }
            assertEquals(stake, (item(r, "table") as JsonObject)["myStake"]!!.jsonPrimitive.int, "the other surface's table, not the one before it")

            // cash out, at the next turn: rests, then folds and leaves when the hand ends
            for (i in 0 until 12) {
                r.await("a turn, or the hand's end") { r.win.isMyTurn || r.win.handIsComplete }; r.settle()
                if (r.win.isMyTurn) break
                h.tap()                                             // deals the next hand
            }
            val m = log(r).size
            h.tap(); h.pick("Cash out")
            val o = h.asked("the cash-out"); h.rest("the cash-out")
            assertTrue(r.win.isMyTurn && log(r).size == m, "a tap at rest leaves nothing")
            h.one(o, "Cash out?", "Fold and leave", false, "fold")
            h.tap(); h.pick("Cash out"); h.asked("the cash-out"); h.act()
            r.await("folded, and the leaving waits for the hand's end (${r.win.title()})") { !r.win.isMyTurn && (log(r).size > m || r.win.handIsComplete) }
        } finally {
            r.stop()
            tmp.toFile().deleteRecursively()
        }
    }

    /** P4aF (D110 item 4): a table that has gone under an action's box is said, and nothing is played.
     *  Red on `9fba16df` (a notice "Nothing done — another surface changed the table") and on `fe166830` (not a word). */
    @Test
    fun aTableGoneUnderAnActionsBoxIsSaid_P4aF(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-games-gone")
        val r = Rig(tmp)
        val h = ConfirmHands(r.shell)
        try {
            r.start(); r.sitDown()
            r.await("your turn") { r.win.isMyTurn }; r.settle()
            h.tap(); h.pick(r.shell.boxNow()!!.rows[0]); h.asked("the action")
            r.record.executor.call { r.record.submit("games", wm.damage.core.app.Draft(wm.damage.core.windows.games.GamesCore.A_DROP, listOf("table"), JsonNull)) }
            r.shell.onLoop { }; r.settle("the table closed by another surface")
            h.act()
            assertTrue("no table is open" in r.shell.onLoop { r.win.title() }, r.win.title())
            assertEquals(null, item(r, "table"), "and none is written back")
        } finally {
            r.stop()
            tmp.toFile().deleteRecursively()
        }
    }

    /**
     * 🔴 The CASH OUT row is walked to a real completion, from the spot the
     * live session could not reach: **your turn, preflop, with nothing in the
     * pot**. `requestCashOut` short-circuited on `contributed == 0` straight
     * into `HoldemTable.cashOut`, which refuses a live hand — so the row
     * confirmed and then printed an error, in the commonest spot at the table
     * (review pass 3, 2026-09-04). A row's REACHABILITY is part of its
     * contract, and only walking it proves it.
     */
    @Test
    fun cashingOutWithNothingInThePotFoldsAndLeaves(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-games-cashout")
        val r = Rig(tmp)
        try {
            r.start()
            r.sitDown()
            val cashBefore = r.win.bankroll.cash
            val gamesBefore = r.win.roster.gameNo
            // find a turn where nothing of yours is in the pot yet — out of the
            // blinds that is your FIRST decision, and it is 4 hands in 6
            var found = false
            for (hand in 0 until 12) {
                r.await("your turn") { r.win.isMyTurn || r.win.handIsComplete || !r.win.tableRunning }
                if (!r.win.tableRunning) break
                if (r.win.handIsComplete) { r.tap(); continue }
                if (r.win.myContributed == 0) { found = true; break }
                r.tap()                                   // the action level
                r.await("the action level") { shellMenu(r) }
                // row 0 is the contextual give-up row: Check when checking is
                // free, Fold when facing a bet (verdict 33) — take whichever
                r.menuPick(if (r.shell.menuLabels.firstOrNull() == "Check") "Check" else "Fold")
                if (shellMenu(r)) r.menuPick(r.shell.menuLabels.last())
                r.await("the hand moves on") { !shellMenu(r) }
            }
            assertTrue(found, "no hand in twelve put you first to act out of the blinds")
            val stake = r.win.myStack
            r.tap()
            r.await("the action level") { shellMenu(r) }
            r.menuPick("Cash out")
            r.await("the cash-out confirm") { shellMenu(r) }
            assertTrue(r.shell.menuLabels.any { it.startsWith("Fold and leave") },
                "a live hand is folded first, whatever is in the pot: ${r.shell.menuLabels}")
            r.menuPick("Fold and leave")
            r.await("the hand settles after your fold") { r.win.handIsComplete || !r.win.tableRunning }
            if (r.win.tableRunning) r.tap()               // tap-to-deal fires the pending cash-out
            r.await("the table is handed off", 60_000) { !r.win.tableRunning }
            assertTrue(r.win.bankroll.cash >= cashBefore + stake,
                "the chips came home: ${r.win.bankroll.cash} vs $cashBefore + $stake")
            // The hand-off SETTLES the tournament, and sitting straight back
            // down works. ⚠ Honest about what this pins: the play-out was
            // moved onto the loop in review pass 5 (2026-09-04) because the
            // background coroutine let a NEW table have its cast and stakes
            // cleared out from under it by the OLD table's settlement — but
            // that race is milliseconds wide and a test cannot reproduce it.
            // What is locked here is the INVARIANT the move guarantees.
            assertTrue(r.win.roster.gameNo > gamesBefore,
                "the table was handed off but not settled: gameNo ${r.win.roster.gameNo}")
            r.await("the games root") { r.win.title() == "games" }
            r.sitDown()
            assertTrue(r.win.tableRunning && r.win.seatsLeft == 6,
                "the new table did not start cleanly")
            r.await("the pacer reaches your first decision", 40_000) {
                r.win.isMyTurn || r.win.handIsComplete
            }
        } finally {
            r.stop()
        }
    }

    private fun shellMenu(r: Rig): Boolean = r.shell.menuIsOpen

    // ================================================================ live
    /** The 2026-09-04 live session: coming in from Main presents the root
     *  LIST — from its first row, not from wherever the cursor was left. */
    @Test
    fun comingFromMainLandsOnTheFirstRootRow(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-games-root")
        val r = Rig(tmp)
        try {
            r.start()
            r.down(); r.down()                        // Bankroll
            r.tap()
            r.await("the bankroll level") { r.win.levelDepth() == 2 }
            r.back(); r.back()                        // out to Main
            r.await("main") { r.win.levelDepth() == 1 }
            r.tap()                                   // back into Games from Main
            r.await("the games root") { r.win.title() == "games" }
            assertEquals("Hold'em", r.win.rootRow,
                "activation from Main presents the root list from its first row")
        } finally {
            r.stop()
        }
    }

    /** The 2026-09-04 live session: the Hand-history document draws one small
     *  line per entry, so the taller header needs a spacer under it or the
     *  first entry crowds its descenders. */
    @Test
    fun theHandHistoryHeaderKeepsItsSpacer(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-games-hist")
        val r = Rig(tmp)
        try {
            r.start()
            r.sitDown()
            val lines = r.win.historyDocLines
            assertTrue(lines.size >= 2, "the history document is a header plus a body")
            assertTrue(lines[0].startsWith("hand 1"), "line 0 is the header, got '${lines[0]}'")
            assertEquals("", lines[1], "line 1 is the spacer under the header")
            assertTrue(lines.drop(2).none { it.isEmpty() },
                "only the header carries a spacer: $lines")
        } finally {
            r.stop()
        }
    }

    // ================================================================ grammar
    @Test
    fun theRootListSittingDownAndTheTableGrammar(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-games-grammar")
        val r = Rig(tmp)
        try {
            r.start()
            assertEquals("games", r.win.title())
            assertEquals(1_000, r.win.bankroll.cash, "the base bankroll is \$1,000 (verdict 13)")
            r.sitDown()
            // the entry AND its visible fee left the bankroll (verdict 24)
            assertEquals(1_000 - 200 - 10, r.win.bankroll.cash)

            // a canvas, and double-tap backs OUT of it without cashing out
            assertTrue(r.win.view() is WindowView.CanvasView)
            r.back()
            assertEquals("games", r.win.title())
            assertTrue(r.win.summary().line.startsWith("Hold'em"),
                "the table is still running: ${r.win.summary().line}")
            // and back down lands on the table again, not the chooser
            r.tap()
            await(r, "back at the table") { r.win.levelDepth() == 2 && r.win.title().startsWith("hold'em ·") }
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun everyActionConfirmsAndTheCursorRestsOnCancel(): Unit = runBlocking {
        // 🔴 verdicts 32 and 33: EVERY action confirms, cursor on Cancel, and
        // the contextual Check/Fold row is NOT exempt
        val tmp = Files.createTempDirectory("damage-games-confirm")
        val r = Rig(tmp)
        try {
            r.start()
            r.sitDown()
            await(r, "your turn") { r.win.isMyTurn }
            r.settle()
            r.tap()                                    // open the action level
            await(r, "the action menu") { r.shell.menuIsOpen }
            val rows = r.shell.menuLabels
            assertTrue(rows[0] == "Check" || rows[0] == "Fold",
                "row 0 must be the contextual give-up row, got $rows")
            assertEquals(0, r.shell.menuCursor, "the menu opens on row 0")
            // the wrap-end window rows, ordered so one notch UP from rest is
            // harmless — Cash out is never last
            assertEquals("Hand history", rows.last(), "one notch up from rest must be harmless: $rows")
            assertTrue(rows.contains("Cash out"))
            r.tap()                                    // commit row 0
            await(r, "the confirm") { r.shell.menuIsOpen }
            assertEquals("Cancel", r.shell.menuLabels[0], "the cursor must rest on Cancel")
            assertEquals(0, r.shell.menuCursor)
            assertEquals(rows[0], r.shell.menuLabels[1], "the confirm's row is the action, its amount with it, and no more (P4aF, D110 item 5)")
            // cancelling does nothing at all
            val handBefore = r.win.summary().detail
            r.back()
            await(r, "the menu closed") { !r.shell.menuIsOpen }
            assertEquals(handBefore, r.win.summary().detail, "cancel must not act")
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    // ================================================================ heights
    @Test
    fun theTablePaintsInsideItsBandsAtAllFourHeights(): Unit = runBlocking {
        for (h in ShellSettings.HEIGHTS) {
            val tmp = Files.createTempDirectory("damage-games-h$h")
            val r = Rig(tmp, height = h)
            try {
                r.start()
                r.sitDown()
                val layout = Layout(Rect(0, 0, 640, h))
                val g = Gray8(Geometry.PANEL_W, Geometry.PANEL_H)
                (r.win.view() as WindowView.CanvasView).paint(g, layout.content)
                // nothing outside the content area
                for (y in 0 until g.h) for (x in 0 until g.w) {
                    if (x in layout.content.x until layout.content.right &&
                        y in layout.content.y until layout.content.bottom) continue
                    assertEquals(0, g[x, y], "h=$h: ink at ($x,$y) escaped the content area")
                }
                // and something actually drew
                val lit = g.pix.count { it.toInt() != 0 }
                assertTrue(lit > 500, "h=$h drew almost nothing ($lit px)")
                val ink = lit.toDouble() / (layout.content.w * layout.content.h)
                println("games table ink at h=$h: ${"%.1f".format(ink * 100)}%")
                // §9.2's design target is ≈8 % at 288 and ≈10 % at 480; the
                // canvas budget is the window's own call but a table at three
                // times the target is a defect, not a style
                assertTrue(ink < 0.30, "h=$h lights ${"%.1f".format(ink * 100)}% of the content")
                // the depth region is legal and inside the content (§9.2)
                for ((rect, plane) in r.win.contentPlanes(layout.content)) {
                    assertEquals(emptyList(), Geometry.checkRect(rect, "hole plane"))
                    assertTrue(layout.content.contains(rect), "the hole plane $rect escapes ${layout.content}")
                    assertEquals(0, plane, "the hole cards come forward to plane 0")
                }
                r.stop()
            } finally {
                tmp.toFile().deleteRecursively()
            }
        }
    }

    // ================================================================ persistence
    @Test
    fun theWholeWorldSurvivesAShellRestart(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-games-persist")
        val r = Rig(tmp)
        try {
            r.start()
            r.sitDown()
            await(r, "your turn") { r.win.isMyTurn }
            r.settle()
            val cashBefore = r.win.bankroll.cash
            val gamesBefore = r.win.roster.gameNo
            val summaryBefore = r.win.summary().line
            val charCount = r.win.roster.characters.size
            val worldSeed = r.win.roster.worldSeed
            r.shell.stop()
            r.scope.cancel()

            // a fresh shell over the same store, and a fresh presenter over the same record (S1-5 G: the world is the
            // record's, the store keeps the view)
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val store2 = Persistence(tmp.resolve("state.json"))
            val t2 = SimTransport(GlassFirmwareSim(), scope2, SimTransport.Timing(instant = true))
            val shell2 = Shell(FakeText(), t2, store2, null, scope2)
            val core2 = wm.damage.core.windows.games.GamesCore()
            val win2 = wm.damage.core.windows.games.GamesGlasses(FakeText(), scope2, core2,
                wm.damage.core.app.LocalWindowSource(core2, r.record), worldSeed = SEED)   // ruling 1.9 (the world comes from the record)
            shell2.register(win2)
            shell2.start()
            val t0 = System.currentTimeMillis()
            while (!shell2.isQuiescent() && System.currentTimeMillis() - t0 < 20_000) delay(10)
            assertEquals(cashBefore, win2.bankroll.cash, "the bankroll did not survive")
            assertEquals(worldSeed, win2.roster.worldSeed, "the world seed did not survive")
            assertEquals(charCount, win2.roster.characters.size, "the roster did not survive")
            assertEquals(summaryBefore, win2.summary().line, "the live table did not survive")
            assertEquals(2, win2.levelDepth(), "the restored level is the table")
            shell2.stop()
            scope2.cancel()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun mainEntryShowsTheGamesListAndKeepsTheLiveTable(): Unit = runBlocking {
        // Adam's general rule (HOLDEM.md §3, verdict 35), for the window it
        // was written for
        val tmp = Files.createTempDirectory("damage-games-activation")
        val r = Rig(tmp)
        try {
            r.start()
            r.sitDown()
            assertEquals(2, r.win.levelDepth())

            // the switcher RESUMES the live table
            r.win.onDeactivate()
            r.win.onActivate(ProbeServices, ActivationSource.SWITCHER)
            r.settle()
            assertEquals(2, r.win.levelDepth(), "the switcher must resume the table")

            // MAIN lands on the Games list, and the tournament is untouched
            r.win.onDeactivate()
            r.win.onActivate(ProbeServices, ActivationSource.MAIN)
            r.settle()
            assertEquals("games", r.win.title(), "Main entry must show the Games list")
            assertEquals(1, r.win.levelDepth())
            assertTrue(r.win.summary().line.startsWith("Hold'em"),
                "the running tournament must survive a Main entry: ${r.win.summary().line}")
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    // ================================================================ economy
    @Test
    fun theEntryFeeLeavesTheBankrollAndTheRefillCostsALoserCount(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-games-money")
        val r = Rig(tmp)
        try {
            r.start()
            assertEquals(1_000, r.win.bankroll.cash)
            // 🔴 a recorded consequence of verdicts 13, 16 and 24 together: the
            // base bankroll is $1,000 and Big Boy's entry is $1,000 PLUS its
            // visible $50 fee, so a fresh bankroll cannot buy into Big Boy. You
            // have to win at Regular first. That is the fee doing its job, not
            // an off-by-one — recorded here so a later change has to argue
            // with a test rather than with a memory.
            await(r, "the games root") { r.win.title() == "games" }
            r.tap()
            await(r, "the table list") { r.win.title() == "hold'em" }
            r.down()
            r.tap()
            r.settle()
            assertFalse(r.shell.menuIsOpen, "Big Boy must refuse a fresh \$1,000 bankroll")
            assertTrue(r.win.title().contains("more than you have"), r.win.title())

            r.up()
            r.tap()
            await(r, "the Regular confirm") { r.shell.menuIsOpen }
            r.menuPick("Sit down")
            await(r, "the table") { r.win.tableRunning }
            assertEquals(1_000 - 210, r.win.bankroll.cash)
            assertEquals(10, r.win.bankroll.feesPaid)
            r.win.bankroll.refill()
            assertEquals(1_000, r.win.bankroll.cash)
            assertEquals(1, r.win.bankroll.loserCount, "a refill costs one Loser Count (verdict 14)")
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    private object ProbeServices : wm.damage.core.shell.ShellServices {
        override fun requestRender(window: wm.damage.core.shell.DamageWindow) {}
        override fun setOperation(op: String) {}
        override fun notifyInternal(source: String, body: String, urgent: Boolean,
            appId: String?, thread: String, target: String?, answer: Boolean) {}
        override fun openWindow(id: String, target: String?): Boolean = false
        override fun runOnShell(action: () -> Unit) = action()
        override fun docContentWidth(): Int = 560
        override fun docContentHeight(): Int = 384
    }

    private suspend fun await(r: Rig, what: String, cond: () -> Boolean) = r.await(what, cond = cond)

    private companion object {
        /** The rig's world (ruling 1.9): one whose first hands reach his turn; seeds 53 and 123 do not. */
        const val SEED = 1L
    }
}
