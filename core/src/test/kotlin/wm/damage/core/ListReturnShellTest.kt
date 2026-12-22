package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import wm.damage.core.gfx.IconKind
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.WindowView
import wm.damage.core.transport.Transport
import wm.damage.core.transport.effects
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg

/**
 * A resident list's return to the front (`FIRMWARE.md` §8.9 "A return"), by the real shell in the firmware model at ladder stage 6: the act's
 * compose compares the rows on screen with their records, and the list goes on offer only with rows — and pans — that are
 * the phone's; until then the notches are the phone's own. Context for the reader: Adam's own glasses on his own firmware
 * fork; the glasses here are the firmware model, nothing contacts a device.
 */
class ListReturnShellTest {
    private val lists = WindowListShellTest()

    private class TextWin(id: String, val n: Int = 12) : DamageWindow(id, "Win $id", IconKind.FILES) {
        lateinit var rows: WindowRowsTest.Rows
        override fun view(): WindowView = rows.view
        override fun summary() = Summary("texty")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }
    private fun rig(vararg wins: TextWin, through: (Transport) -> Transport = { it }) = WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = CodeFace(), extra = wins.toList(), through = through, tweak = { it.copy(scrollEffect = "slide") })
        .also { r -> for ((k, w) in wins.withIndex()) w.rows = WindowRowsTest.Rows(w.n, r.ct, true, WindowRowsTest.WORDS[k]) }

    private suspend fun openBound(r: WindowListShellTest.Rig, id: String): ListStaging { r.open(id); r.windowBound(id); r.done(id); return assertNotNull(r.onLoop { r.shell.windowListBinding.staging }) }
    /** [id] in front, and the act's transition over: the list may still be off offer. */
    private suspend fun front(r: WindowListShellTest.Rig, id: String) {
        r.onLoop { r.shell.services.openWindow(id, null) }
        r.until("$id in front") { r.onLoop { r.shell.currentWindowId() == id && r.shell.transitionPhaseForTest() == null } }
    }
    private suspend fun toMain(r: WindowListShellTest.Rig) {
        while (r.onLoop { r.shell.currentWindowId() } != null) {
            val was = r.onLoop { r.shell.currentWindowId() }
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("back from $was") { r.onLoop { r.shell.currentWindowId() } != was }
        }
        r.done("Main")
    }
    private fun offered(r: WindowListShellTest.Rig) = r.onLoop { r.shell.windowBoundForTest().first != null }
    private fun held(r: WindowListShellTest.Rig) = r.onLoop { r.shell.windowListBinding.heldRows }
    private fun change(r: WindowListShellTest.Rig, w: TextWin, text: String, vararg rows: Int) = r.onLoop { for (i in rows) w.rows.details[i] = "$text $i" }
    /** Whether a cache write of RIGHT's from image [at] on meets [ms]'s records. */
    private fun intoList(r: WindowListShellTest.Rig, img: ByteArray, ms: ListStaging) = r.cacheWrite(img) && ShipVectors.cacheWrites(img).any { (off, d) -> off < ms.end && off + d.size > ms.start }
    /** The list's scroll entries set on RIGHT from image [at] on, and where. */
    private fun sets(r: WindowListShellTest.Rig, at: Int) = r.since(at).withIndex().filter { (_, subs) -> subs.any { r.isSetOf(it, 1) } }.map { it.index }

    /** Rows on screen changed while the list was away, on an ordinary and on a slow link: no entry of the list is SET before each of them is
     *  written, a notch meanwhile is the phone's and shows the phone's rows, and the list then comes on offer by itself. */
    private suspend fun rowsFirst(ackMs: Long) {
        val a = TextWin("ta"); val b = TextWin("tb")
        val r = rig(a, b)
        try {
            r.up()
            val ms = openBound(r, "ta"); openBound(r, "tb")
            delay(6_000); r.done("quiet")
            if (ackMs > 0) RowPaceShellTest.slowAcks(r, ackMs)
            change(r, a, "new", 0, 2, 3, 6, 10)                                 // the band's row, two below it, one above (the list wraps), one off screen
            val at = r.right.size; val n = r.onLoop { r.shell.windowListBinding.restageCount }
            front(r, "ta")
            assertEquals(1, r.notes("liststage").count { it.startsWith("not offered yet — 4 row(s) on screen") }, "held at the act: ${r.notes("liststage").takeLast(3)}")
            if (ackMs > 0) {
                assertTrue(!offered(r) && held(r) in 1..4, "off offer, ${held(r)} row(s) held")
                r.fire(CfwModes.EV_UPROLL)                                      // a notch meanwhile: the phone's
                r.until("the phone's notch") { r.onLoop { r.shell.windowBoundForTest().second } == 1 }
            }
            r.until("on offer again", 20_000) { offered(r) }
            assertEquals(0, held(r))
            r.windowBound("ta"); r.done("ta")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "written in place")
            val writes = r.right.drop(at).withIndex().filter { intoList(r, it.value, ms) }.map { it.index }
            println("ack ${ackMs} ms: the list's writes at RIGHT's images $writes, the SETs at ${sets(r, at)}; ${r.notes("liststage").last { it.startsWith("not offered yet") }}")
            assertTrue(writes.size >= 4 && sets(r, at).first() > writes[3], "no entry SET before the fourth row's write: writes $writes, SETs ${sets(r, at)}")
            r.assertOracle("the return")
            r.until("the row off screen written too", 20_000) { r.onLoop { r.shell.windowListBinding.restageCount } == n + 5 }
            r.windowBound("ta after it"); r.done("ta after it")
            repeat(2) { lists.notch(r, CfwModes.EV_UPROLL, "over the changed rows $it") }
        } finally { r.close() }
    }
    @Test
    fun aReturnWithChangedRowsIsOfferedOnceTheyAreWritten(): Unit = virtualTest { rowsFirst(0) }
    @Test
    fun aReturnWithChangedRowsOnASlowLinkIsOfferedOnceTheyAreWritten(): Unit = virtualTest { rowsFirst(400) }

    /** The same for the list kept across Main, and with nothing changed the return is as it was: on offer with the act's frame, nothing written. */
    @Test
    fun aListKeptAcrossMainIsComparedToo(): Unit = virtualTest {
        val a = TextWin("ta")
        val r = rig(a)
        try {
            r.up()
            val ms = openBound(r, "ta"); toMain(r)
            var at = r.right.size
            front(r, "ta")
            assertTrue(offered(r), "nothing changed: on offer at the act")
            r.windowBound("ta"); r.done("ta")
            assertEquals(0, r.right.drop(at).count { intoList(r, it, ms) }, "and nothing written")
            toMain(r); delay(6_000); r.done("quiet")
            change(r, a, "new", 1)
            at = r.right.size
            front(r, "ta")
            assertTrue(r.notes("liststage").any { it.startsWith("not offered yet — 1 row(s) on screen") }, "a row changed under Main: off offer until it is written")
            r.windowBound("ta"); r.done("ta")
            val write = r.right.drop(at).indexOfFirst { intoList(r, it, ms) }
            assertTrue(write >= 0 && sets(r, at).first() > write, "written at $write, SET at ${sets(r, at)}")
            // another effect asked under Main: its pans are made there, and the return offers the list with them in the act's own turn
            toMain(r); r.shell.updateSettings { it.copy(scrollEffect = "depth") }; delay(6_000); r.done("Depth under Main")
            assertEquals("slide" to true, r.onLoop { r.shell.windowListBinding.let { it.staging?.motion?.effect?.id to (it.reprogram != null) } }, "re-made, not yet in force")
            assertEquals("depth" to true, r.onLoop { r.shell.services.openWindow("ta", null)
                r.shell.windowListBinding.staging?.motion?.effect?.id to (r.shell.windowBoundForTest().first != null) }, "in force and on offer at the act")
        } finally { r.close() }
    }

    /** What a return held is gone at a park, a drop and a session start, and a held row's write that is lost ends in a list staged whole
     *  and offered: no state needs a restart. */
    @Test
    fun theHoldEndsAtAParkADropASessionStartAndALostWrite(): Unit = virtualTest {
        val a = TextWin("ta"); val b = TextWin("tb")
        lateinit var spy: StagePiecesTest.Spy
        val r = rig(a, b) { t -> StagePiecesTest.Spy(t).also { spy = it } }
        /** ta in front with row 1 held: its write a pace away, as the row was written just before. */
        suspend fun heldTa(text: String) {
            openBound(r, "ta"); delay(6_000); r.done("quiet")
            val n = r.onLoop { r.shell.windowListBinding.restageCount }
            change(r, a, "$text-", 1); r.onLoop { r.shell.services.requestRender(a) }
            r.until("row 1 written") { r.onLoop { r.shell.windowListBinding.restageCount } > n }; r.done("row 1 written")
            openBound(r, "tb"); change(r, a, text, 1); front(r, "ta")
            assertEquals(1 to false, held(r) to offered(r), "$text: held")
        }
        try {
            r.up(); openBound(r, "ta"); openBound(r, "tb")
            // a park: another list in front inside the wait; the row back as its record has it, the next return offers at once
            heldTa("park"); front(r, "tb"); assertEquals(0, held(r)); r.windowBound("tb")
            change(r, a, "park-", 1)
            assertTrue(r.onLoop { r.shell.services.openWindow("ta", null); r.shell.windowBoundForTest().first != null }, "nothing held from the return before: on offer in the act's own turn")
            r.windowBound("ta after the park")
            // a drop: its rows' count changes inside the wait
            heldTa("drop"); r.onLoop { a.rows.shown = 11; r.shell.services.requestRender(a) }
            r.until("staged anew and on offer", 4_000) { r.onLoop { r.shell.windowListBinding.staging?.total == 11 } && offered(r) }
            assertEquals(0, held(r))
            // a session start inside the wait
            heldTa("start")
            val clears = r.shell.stageClears
            r.shell.stop(); r.shell.start()
            r.until("a new session") { r.shell.stageClears > clears && r.t.state.value.effects }
            r.windowBound("ta after the start"); assertEquals(0, held(r))
            // the held row's write fails: staged whole, offered
            heldTa("lost")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            spy.failNextAtOrPast = ms.start
            r.until("staged anew", 30_000) { r.onLoop { r.shell.windowListBinding.staging.let { it != null && it !== ms } } }
            r.windowBound("ta after the lost write"); r.done("ta")
            assertEquals(0, held(r))
            r.assertOracle("after the lost write")
            lists.notch(r, CfwModes.EV_UPROLL, "over the row")
        } finally { r.close() }
    }

    /** A level's list back in front and not composed yet: not on offer, and nothing of it written, until a compose has compared it. */
    @Test
    fun aListShownAndNotYetComposedIsNotOnOffer(): Unit = virtualTest {
        lateinit var r: WindowListShellTest.Rig
        val w = WindowRowsTest.SwapWindow("sw", 20, { r.ct })
        r = WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = CodeFace(), extra = listOf(w))
        suspend fun show(at: String) { r.onLoop { w.at = at; r.shell.services.requestRender(w) }; r.done(at); r.windowBound(at) }
        try {
            r.up(); openBound(r, "sw"); show("up")
            r.onLoop { w.at = "a" }
            r.until("up's entries cleared") { r.entriesOn(wm.damage.core.transport.Arm.RIGHT, 1).isEmpty() }
            delay(500)
            assertEquals(emptyList(), r.entriesOn(wm.damage.core.transport.Arm.RIGHT, 1), "not on offer before it is composed")
            show("a"); lists.notch(r, CfwModes.EV_UPROLL, "on a")
        } finally { r.close() }
    }

    /** Another effect set while the list was away: it goes on offer with that effect's pans, never with the ones it left with. */
    @Test
    fun aReturnAfterAnEffectChangeIsOfferedWithTheEffectsPans(): Unit = virtualTest {
        val a = TextWin("ta"); val b = TextWin("tb")
        val r = rig(a, b)
        try {
            r.up()
            val ms = openBound(r, "ta"); openBound(r, "tb")
            RowPaceShellTest.slowAcks(r, 200)
            r.shell.updateSettings { it.copy(scrollEffect = "depth") }
            r.done("Depth asked"); r.windowBound("tb")
            val t0 = r.vt.millis()
            r.onLoop { r.shell.services.openWindow("ta", null) }
            r.until("ta on offer", 20_000) { r.onLoop { r.shell.currentWindowId() } == "ta" && offered(r).also { on ->
                if (on) assertEquals("depth", r.onLoop { r.shell.windowListBinding.staging?.motion?.effect?.id }, "on offer with the pans asked") } }
            println("another effect asked while it was away: on offer ${r.vt.millis() - t0} ms after the act, acks 200 ms late")
            r.windowBound("ta"); r.done("ta")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "its pans re-made in place")
            lists.notch(r, CfwModes.EV_UPROLL, "ta's first notch")
        } finally { r.close() }
    }
}
