package wm.damage.core

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import wm.damage.core.gfx.IconKind
import wm.damage.core.motion.Transitions
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowView
import wm.damage.core.transport.Arm
import wm.damage.core.transport.effects
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.EvenHubMsg

/**
 * Build C4 stage K4c (`FIRMWARE.md` §8.9 "Resident lists", "When a write waits", "After a session's start"): window lists resident
 * beside Main at ladder stage 6, by the real shell, end to end in the firmware model ([WindowListShellTest]'s rig on a bit-12
 * build). Context for the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device.
 */
class ResidentListsShellTest {
    private val lists = WindowListShellTest()

    /** A window whose list is [WindowRowsTest.Rows]. */
    private class TextWin(id: String, val n: Int, val thin: Boolean = true) : DamageWindow(id, "Win $id", IconKind.FILES) {
        lateinit var rows: WindowRowsTest.Rows
        override fun view(): WindowView = rows.view
        override fun summary() = Summary("texty")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    private fun rig(vararg wins: TextWin, plain: Boolean = false) = WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = CodeFace(), extra = wins.toList(),
        tweak = { s: ShellSettings -> if (plain) Transitions.Tier.entries.fold(s) { a, t -> a.withTier(t, effects = emptyList()) } else s })
        .also { r -> for (w in wins) w.rows = WindowRowsTest.Rows(w.n, r.ct, w.thin) }

    private fun staging(r: WindowListShellTest.Rig) = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
    private fun residents(r: WindowListShellTest.Rig): List<String> = r.onLoop { r.shell.residentListsForTest() }
    private suspend fun toMain(r: WindowListShellTest.Rig) {
        var taps = 0                                                          // a window opened from another goes back to it first
        while (r.onLoop { r.shell.currentWindowId() } != null && taps++ < 5) {
            val was = r.onLoop { r.shell.currentWindowId() }
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("back from $was") { r.onLoop { r.shell.currentWindowId() } != was }
            r.done("back from $was")
        }
        assertEquals(null, r.onLoop { r.shell.currentWindowId() }, "Main in front")
    }
    /** The session ends and another starts over the same shell. */
    private suspend fun newSession(r: WindowListShellTest.Rig) {
        val clears = r.shell.stageClears
        r.shell.stop(); r.shell.start()
        r.until("a new session") { r.shell.stageClears > clears && r.t.state.value.effects }
    }
    private suspend fun openBound(r: WindowListShellTest.Rig, id: String): ListStaging { r.open(id); r.windowBound(id); r.done(id); return staging(r) }
    /** Bytes and images to RIGHT since [at], and the cache writes among them. */
    private fun sent(r: WindowListShellTest.Rig, at: Int): Triple<Int, Int, Int> = r.right.drop(at).let { i -> Triple(i.size, i.sumOf { it.size }, i.count { r.cacheWrite(it) }) }
    /** The window lists' own records submitted since the [from]th `stage` note (the wheel's item table follows the windows' order: not theirs). */
    private fun listWrites(r: WindowListShellTest.Rig, from: Int): List<String> = r.notes("stage").drop(from).filter { "the window list's" in it }
    private fun motionIn(p: ByteArray) = if (StartRig.sid(p) == 0x09) DamageMsg.parseMotion(StartRig.body(p)) else null
    private fun appliedIn(p: ByteArray) = if (StartRig.sid(p) == 0x09) DamageMsg.parseApplied(StartRig.body(p)) else null

    /** Item 2: two lists resident; a return binds the list with no write into the cache, its first notch local, through Main and
     *  straight from the other list. Red on one list at a time: the return staged the list whole. */
    @Test
    fun aReturnToAResidentListWritesNothing_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 12); val b = TextWin("tb", 14)
        val r = rig(a, b)
        try {
            r.up()
            val msA = openBound(r, "ta"); lists.notch(r, CfwModes.EV_UPROLL, "on ta")
            val at0 = r.right.size
            val msB = openBound(r, "tb"); lists.notch(r, CfwModes.EV_UPROLL, "on tb")
            println("K4c first opening of tb beside ta: ${sent(r, at0)} images, B, cache writes; ta ${msA.start}..${msA.end}, tb ${msB.start}..${msB.end}")
            assertTrue(msB.end <= msA.start && msB.textRows != null, "tb below ta: ${msB.start}..${msB.end} and ${msA.start}..${msA.end}")
            assertEquals(listOf("tb", "ta"), residents(r))
            val n = r.onLoop { r.shell.windowListBinding.stagings }
            suspend fun back(id: String, ms: ListStaging, how: String) {
                val at = r.right.size; val from = r.notes("stage").size
                openBound(r, id)
                assertTrue(staging(r) === ms, "$how: $id's own staging")
                println("K4c return to $id $how: ${sent(r, at)} images, B, cache writes")
                assertEquals(emptyList(), listWrites(r, from), "$how: nothing of the list written")
                assertTrue(r.since(at).flatten().any { r.isListOf(it, 1) } && r.since(at).flatten().any { r.isSetOf(it, 1) }, "$how: LIST and the SETs")
                lists.notch(r, CfwModes.EV_UPROLL, "$how: the first notch on $id"); lists.notch(r, CfwModes.EV_DOWNROLL, "$how: and back")
            }
            back("ta", msA, "straight from tb")
            toMain(r)
            back("tb", msB, "by Main")
            assertEquals(n, r.onLoop { r.shell.windowListBinding.stagings }, "nothing staged again")
            assertTrue(r.notes("snapback").isEmpty(), "each return is a re-bind, never a snap-back: ${r.notes("snapback")}")
        } finally { r.close() }
    }

    /** Item 2, what a row does while its list is away: the return finds it and writes it in place. */
    @Test
    fun aRowChangedWhileItsListWasAwayIsWrittenInPlaceAtTheReturn_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 12); val b = TextWin("tb", 12)
        val r = rig(a, b)
        try {
            r.up()
            val msA = openBound(r, "ta"); openBound(r, "tb")
            r.onLoop { a.rows.details[1] = "98% 0.7 MB/s"; a.rows.details[6] = "11% 0.1 MB/s" }
            val n = r.onLoop { r.shell.windowListBinding.restageCount }
            openBound(r, "ta")
            r.until("both rows re-staged", 30_000) { r.onLoop { r.shell.windowListBinding.restageCount } == n + 2 }
            r.windowBound("after them")
            assertTrue(staging(r) === msA, "in place")
            repeat(2) { lists.notch(r, CfwModes.EV_UPROLL, "over the changed rows $it") }
        } finally { r.close() }
    }

    /** The trap of two lists of one number (envelope 3): a report of the list left, handled after another list came to the front
     *  and before the rules were told, moves no row of that list. */
    @Test
    fun aLateReportOfTheListLeftMovesNoRowOfTheOther_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 12); val b = TextWin("tb", 12)
        val r = rig(a, b, plain = true)
        try {
            r.up()
            openBound(r, "tb"); r.onLoop { a.rows.view.model.cursor = 5 }; openBound(r, "ta")
            assertEquals(listOf("ta", "tb"), residents(r))
            val rep = java.util.concurrent.atomic.AtomicReference<DamageMsg.Applied?>()
            // the report is handled in the loop turn that opened tb, before the pump that tells the rules
            r.t.onNotify = { arm, p -> val a0 = if (arm == Arm.RIGHT) appliedIn(p) else null
                if (a0 != null && rep.compareAndSet(null, a0)) { r.shell.services.runOnShell { r.shell.services.openWindow("tb", null); r.shell.reportForTest(a0) }; null } else p }
            r.fire(CfwModes.EV_UPROLL)
            r.until("ta's notch reported, tb in front") { rep.get() != null && r.onLoop { r.shell.currentWindowId() } == "tb" }
            assertEquals(6, rep.get()!!.cursor)
            r.done("tb in front"); r.windowBound("tb"); delay(r.q() + 400); r.done("after the burst")
            assertTrue(b.rows.view.model.cursor <= 1, "the report of ta's notch (row 6) is never adopted onto tb, at row ${b.rows.view.model.cursor} (a notch of today's at most: §6.7): ${r.notes("snapback").takeLast(2)}")
            r.assertOracle("tb after it")
            lists.notch(r, CfwModes.EV_UPROLL, "tb's own notch")
        } finally { r.close() }
    }

    /** AW.3's cut for two lists of one number: a list opened straight from another whose adopted motion may still draw — the slot
     *  is closed ahead of the arriving frame. */
    @Test
    fun anAdoptedMotionIsClosedAheadOfAnotherResidentsFrame_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 12); val b = TextWin("tb", 12)
        val r = rig(a, b, plain = true)
        try {
            r.up()
            openBound(r, "tb"); openBound(r, "ta")
            val at = r.right.size
            val s = r.fire(CfwModes.EV_UPROLL)
            r.until("ta's notch committed", 20_000) { r.since(at).any { ss -> ss.any { r.isCommit(it, s) } } }
            r.onLoop { r.shell.services.openWindow("tb", null) }
            r.done("tb in front"); r.windowBound("tb")
            assertTrue(r.notes("local").any { it.startsWith("a window over the list: slot 0's adopted motion closed ahead") }, "${r.notes("local").takeLast(4)}")
            r.assertOracle("tb")
        } finally { r.close() }
    }

    /** Item 4: a list that does not fit leaves the place of the least recently used one, never of the list last in front. Red on
     *  the order reversed. */
    @Test
    fun aListThatDoesNotFitEvictsTheLeastRecentlyUsed_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 46); val b = TextWin("tb", 47); val c = TextWin("tc", 48); val d = TextWin("td", 49)
        val r = rig(a, b, c, d, plain = true)
        try {
            r.up()
            val order = ArrayList<String>()                                       // by use, the latest first
            suspend fun open(id: String): ListStaging { val ms = openBound(r, id); order.remove(id); order.add(0, id); return ms }
            open("ta"); open("tb"); open("ta")
            var evicted = 0
            for (id in listOf("tc", "td", "tb", "ta", "tc")) {
                val before = residents(r); val at = r.right.size
                open(id)
                val now = residents(r)
                val left = before - now.toSet()
                assertEquals(id, now.first(), "the list in front is resident")
                assertEquals(order.filter { it in now }, now, "in the order of use")
                assertEquals(order.filter { it in before }.takeLast(left.size), order.filter { it in left }, "$id: the least recently used left ($left of $before)")
                evicted += left.size
                println("K4c $id opened with $before resident: left $left; ${sent(r, at)} images, B, cache writes")
                lists.notch(r, CfwModes.EV_UPROLL, "on $id")
            }
            assertTrue(evicted >= 2, "the area holds fewer than four lists of 46 to 49 rows: ${r.notes("liststage").filter { it.startsWith("left") }}")
        } finally { r.close() }
    }

    /** Item 4: a list that needs the room of a list whose motion may draw waits for the motion's end as RIGHT reports it; a notch
     *  of the evicted list reported after that ends in a snap-back, not in a wrong row. */
    @Test
    fun aListWhoseMotionMayDrawIsNotEvictedUntilItEnds_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 24, thin = false); val b = TextWin("tb", 24, thin = false)
        val r = rig(a, b, plain = true)
        try {
            r.up(); openBound(r, "ta")
            val held = CopyOnWriteArrayList<ByteArray>()
            var rep: ByteArray? = null
            val s = java.util.concurrent.atomic.AtomicInteger(-1)
            r.t.onNotify = { arm, p ->
                if (arm == Arm.RIGHT) appliedIn(p)?.let { rep = p }
                if (arm == Arm.RIGHT && motionIn(p)?.let { it.slot == ListStaging.SLOT } == true) { held += p; null } else p
            }
            s.set(r.fire(CfwModes.EV_UPROLL))
            r.until("ta's notch reported") { rep != null }
            r.onLoop { r.shell.services.openWindow("tb", null) }
            // the bodies are held back and the burst's SETTLE is far: the glasses may still draw from ta
            r.until("tb waits", 20_000) { r.notes("liststage").any { it.startsWith("waits") } || r.onLoop { r.shell.windowListBinding.staging != null && "tb" in r.shell.residentListsForTest() } }
            assertTrue(r.notes("liststage").any { it.startsWith("waits") }, "tb was not laid over ta: ${r.notes("liststage").takeLast(3)}")
            assertEquals(listOf("ta"), residents(r), "ta stands")
            r.t.onNotify = null
            for (p in held) r.t.deliver(Arm.RIGHT, p)
            r.done("tb"); r.windowBound("tb")
            assertEquals(listOf("tb"), residents(r), "ta's room was needed: it left after the motion's end")
            val applied = assertNotNull(appliedIn(rep!!))
            val late = DamageMsg.Applied(applied.fields + (1 to (r.sim.bindForTest(Arm.RIGHT).seq + 0L)))
            assertEquals(0, b.rows.view.model.cursor)
            r.onLoop { r.shell.reportForTest(late) }
            delay(r.q() + 400); r.done("after the late report")
            assertEquals(0, b.rows.view.model.cursor, "a report naming ta's list moved no row of tb")
            r.assertOracle("tb")
            lists.notch(r, CfwModes.EV_UPROLL, "tb's own notch")
        } finally { r.close() }
    }

    /** Item 3, `stageSubmit`: the bytes of a list whose motion may draw are written again (its row count changed) only once RIGHT's
     *  114 said the end. Red with the first site's guard removed: the write's first piece went at once. */
    @Test
    fun aRecordsFirstPieceWaitsForTheMotionsEnd_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 12)
        val r = rig(a, plain = true)
        try {
            r.up(); val ms = openBound(r, "ta")
            val held = CopyOnWriteArrayList<ByteArray>()
            r.t.onNotify = { arm, p -> if (arm == Arm.RIGHT && motionIn(p)?.let { it.slot == ListStaging.SLOT } == true) { held += p; null } else p }
            val at = r.right.size
            val s = r.fire(CfwModes.EV_UPROLL)
            r.until("ta's notch committed", 20_000) { r.since(at).any { ss -> ss.any { r.isCommit(it, s) } } }
            r.onLoop { a.rows.shown = 11; r.shell.services.requestRender(a) }
            r.until("its bytes' write waits", 20_000) { r.notes("stage").any { "waits at piece 1" in it } || r.right.drop(at).any { r.cacheWrite(it) } }
            assertEquals(0, r.right.drop(at).count { r.cacheWrite(it) }, "no piece went under the motion: ${r.notes("stage").takeLast(3)}")
            r.t.onNotify = null
            for (p in held) r.t.deliver(Arm.RIGHT, p)
            r.done("ta again"); r.windowBound("ta")
            assertTrue(staging(r) !== ms && staging(r).rows == 11)
            r.assertOracle("after the write"); lists.notch(r, CfwModes.EV_UPROLL, "on the new staging")
        } finally { r.close() }
    }

    /** Item 3, `pumpStagePiece`: a report heard between two pieces says a motion of the list written over may draw — the next piece
     *  waits, here for the ack of the burst's lone SETTLE (its 114 bodies never come). Red with the second site's guard removed. */
    @Test
    fun aLaterPieceWaitsToo_AndALostBodyIsReleasedByALaterAck_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 26, thin = false)
        val r = rig(a, plain = true)
        try {
            r.up(); val ms = openBound(r, "ta")
            var rep: ByteArray? = null
            r.t.onNotify = { arm, p -> if (arm == Arm.RIGHT) appliedIn(p)?.let { rep = p }; p }
            lists.notch(r, CfwModes.EV_UPROLL, "a notch whose report is kept")
            r.t.onNotify = { arm, p -> if (arm == Arm.RIGHT && motionIn(p)?.let { it.slot == ListStaging.SLOT } == true) null else p }
            val rep2 = assertNotNull(appliedIn(rep!!)).let { DamageMsg.Applied(it.fields + (1 to it.s!! + 1L)) }
            val told = java.util.concurrent.atomic.AtomicInteger(-1)
            r.onImage = { img -> if (r.cacheWrite(img) && told.compareAndSet(-1, r.right.size)) r.shell.services.runOnShell { r.shell.reportForTest(rep2) } }
            val small = WindowRowsTest.Rows(24, r.ct)
            r.onLoop { a.rows = small; r.shell.services.requestRender(a) }
            r.until("a piece waits", 30_000) { r.notes("stage").any { "waits at piece" in it } || r.onLoop { r.shell.windowListBinding.let { it.staging !== ms && it.counted } } }
            assertTrue(r.notes("stage").any { "waits at piece" in it && "piece 1 of" !in it }, "a later piece waited: ${r.notes("stage").takeLast(4)}")
            r.onImage = null
            r.done("ta again, no 114 body heard"); r.windowBound("ta")
            assertEquals(24, staging(r).rows)
            r.t.onNotify = null
            r.assertOracle("after it")
        } finally { r.close() }
    }

    /** Item 3: the session restarts inside a hold, and nothing is left of it — the list in front is staged, bound and local again. */
    @Test
    fun aSessionRestartInsideAHoldLeavesNothing_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 12)
        val r = rig(a, plain = true)
        try {
            r.up(); openBound(r, "ta")
            r.t.onNotify = { arm, p -> if (arm == Arm.RIGHT && motionIn(p)?.let { it.slot == ListStaging.SLOT } == true) null else p }
            val at = r.right.size
            val s = r.fire(CfwModes.EV_UPROLL)
            r.until("ta's notch committed", 20_000) { r.since(at).any { ss -> ss.any { r.isCommit(it, s) } } }
            r.onLoop { a.rows.shown = 11; r.shell.services.requestRender(a) }
            r.until("its bytes' write waits", 20_000) { r.notes("stage").any { "waits at piece 1" in it } }
            r.t.onNotify = null
            newSession(r)
            r.done("the new session"); r.windowBound("ta")
            assertEquals(11, staging(r).rows)
            lists.notch(r, CfwModes.EV_UPROLL, "after the restart")
        } finally { r.close() }
    }

    /** Item 5 (§8.9 "A long list"): 200 rows as a window of 64; every notch local while the window moves by LIST under the cursor — none
     *  is a snap-back, the pixels the window's own; a jump stages nothing whole; a list of 64 rows is bound whole. */
    @Test
    fun aListOf200RowsIsAWindowThatMovesByList_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 200); val b = TextWin("tb", 64)
        val r = rig(a, b, plain = true)
        try {
            r.up(); val ms = openBound(r, "ta")
            val w = assertNotNull(ms.window)
            assertEquals(200 to 64, ms.total to ms.rows)
            fun row() = r.onLoop { a.rows.view.model.cursor }
            fun moves() = r.onLoop { r.shell.windowListBinding.rebases }
            suspend fun notch(ev: Int, what: String) {
                val from = row(); val at = r.right.size; val snaps = r.notes("snapback").size
                val step = assertNotNull(r.list().entryFor(ev)).step
                val s = r.fire(ev)
                r.until("$what: committed") { r.since(at).any { ss -> ss.any { r.isCommit(it, s) } } }
                delay(r.q() + 700); r.settle(what)
                assertEquals(Math.floorMod(from + step, 200), row(), what)
                assertEquals(snaps, r.notes("snapback").size, "$what: ${r.notes("snapback").takeLast(2)}")
                r.assertOracle(what)
            }
            repeat(w.count / 2 - w.margin + 3) { i ->
                notch(CfwModes.EV_UPROLL, "up $i")
                if (w.due(row()) != null || moves() > 0) r.windowBound("up $i")
            }
            r.until("the window moved", 30_000) { moves() == 1 }
            r.windowBound("after the move")
            assertTrue(staging(r) === ms && r.notes("liststage").any { "window moved" in it }, "in place")
            repeat(2) { notch(CfwModes.EV_UPROLL, "after the move, up $it"); notch(CfwModes.EV_DOWNROLL, "and down $it") }
            val at = r.right.size
            r.onLoop { a.rows.view.model.cursor = 150; r.shell.services.requestRender(a) }
            r.until("it moved to the row jumped to", 30_000) { moves() == 2 }
            r.windowBound("at row 150")
            assertTrue(staging(r) === ms, "no row shared, still in place")
            println("K4c long list: staged ${ms.bytes} B; a jump's move: ${sent(r, at)} images, B, cache writes; ${r.notes("liststage").filter { "window moved" in it }}")
            notch(CfwModes.EV_DOWNROLL, "at row 150")
            val whole = openBound(r, "tb")
            assertTrue(whole.window == null && whole.rows == 64 && whole.ring, "64 rows go whole, a ring")
            lists.notch(r, CfwModes.EV_DOWNROLL, "the wrap of 64 rows")
        } finally { r.close() }
    }

    /** Item 5: a notch while the window's move is under way is the phone's, said; nothing fires on the glasses, no row is wrong. */
    @Test
    fun aNotchDuringARebaseIsThePhones_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 200)
        val r = rig(a, plain = true)
        try {
            r.up(); val ms = openBound(r, "ta")
            val told = java.util.concurrent.atomic.AtomicBoolean(); val notched = java.util.concurrent.atomic.AtomicBoolean()
            r.onImage = { img -> if (r.cacheWrite(img) && told.compareAndSet(false, true)) {
                kotlin.concurrent.thread { r.fire(CfwModes.EV_UPROLL); notched.set(true) } } }
            val applied0 = r.notes("applied").size
            val from = ms.window!!.let { w -> w.rowAt(w.count - 5) }
            r.onLoop { a.rows.view.model.cursor = from; r.shell.services.requestRender(a) }
            r.until("a notch inside the move", 30_000) { notched.get() }
            r.until("the window moved", 30_000) { r.onLoop { r.shell.windowListBinding.rebases } >= 1 }
            r.onImage = null
            r.done("after it"); r.windowBound("after it")
            assertEquals(1, Math.abs(r.onLoop { a.rows.view.model.cursor } - from), "the phone moved the cursor by its notch")
            assertTrue(r.notes("liststage").any { "a notch until it is offered again is the phone's" in it }, "said")
            assertTrue(staging(r) === ms)
            assertEquals(applied0, r.notes("applied").size, "nothing fired on the glasses: the entries were cleared")
            r.assertOracle("after the move"); lists.notch(r, CfwModes.EV_DOWNROLL, "local again")
        } finally { r.close() }
    }

    /** §8.9 "After a session's start": the list in front is staged first, whatever was used before it; the others only with Main
     *  in front, the most recently used first, and one whose window shows no list any more is left out. Red on the order by age. */
    @Test
    fun afterASessionStartTheListInFrontIsStagedFirstAndTheOthersBehindMain_K4c(): Unit = runBlocking {
        val a = TextWin("ta", 8); val b = TextWin("tb", 8); val c = TextWin("tc", 8)
        val r = rig(a, b, c, plain = true)
        try {
            r.up(); openBound(r, "ta"); openBound(r, "tb"); openBound(r, "tc"); openBound(r, "tb")
            assertEquals(listOf("tb", "tc", "ta"), residents(r))
            val n0 = r.notes("liststage").size
            fun staged() = r.notes("liststage").drop(n0).filter { it.startsWith("staged") }.map { it.substringAfter("cache: ").substringBefore(" level") }
            newSession(r)
            r.until("staged again") { staged().isNotEmpty() }
            r.done("the new session"); r.windowBound("tb")
            assertEquals(listOf("tb"), staged(), "the list in front first, and it alone while its window is in front")
            toMain(r)
            r.until("both others staged behind Main", 60_000) { staged().size == 3 && r.onLoop { r.shell.residentsOwedForTest().isEmpty() } }
            r.done("behind Main")
            assertEquals(listOf("tb", "tc", "ta"), staged(), "the most recently used first")
            val n = r.onLoop { r.shell.windowListBinding.stagings }
            val from = r.notes("stage").size
            openBound(r, "ta")
            assertEquals(emptyList(), listWrites(r, from), "the return writes nothing: ${r.notes("liststage").takeLast(3)}")
            assertEquals(n, r.onLoop { r.shell.windowListBinding.stagings })
            lists.notch(r, CfwModes.EV_UPROLL, "on ta")
        } finally { r.close() }
    }
}
