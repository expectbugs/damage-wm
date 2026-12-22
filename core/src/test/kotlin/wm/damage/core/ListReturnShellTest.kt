package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import wm.damage.core.gfx.IconKind
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.DocModel
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.WindowView
import wm.damage.core.transport.Arm
import wm.damage.core.transport.Transport
import wm.damage.core.transport.effects
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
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
    /** The stage lane's counts answered one short while [on]: a write whose count never comes. */
    private class ShortCount(private val inner: Transport) : Transport by inner {
        @Volatile var on = false
        override suspend fun telemetry(label: String): DamageMsg.Telemetry? = inner.telemetry(label)?.let { t ->
            val gen = t.cacheGen
            if (on && label == "stage check" && gen != null) DamageMsg.Telemetry(t.fields + (17 to gen - 1)) else t
        }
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

    /** What a return held is gone at a park, a drop and a session start, and a held row's write that is lost, or counted short, ends in a list
     *  staged whole and offered: no state needs a restart. */
    @Test
    fun theHoldEndsAtAParkADropASessionStartAndALostWrite(): Unit = virtualTest {
        val a = TextWin("ta"); val b = TextWin("tb")
        lateinit var spy: StagePiecesTest.Spy
        lateinit var count: ShortCount
        lateinit var late: RowPaceShellTest.Companion.Late
        val r = rig(a, b) { t -> StagePiecesTest.Spy(ShortCount(t).also { count = it }).also { spy = it } }
        /** ta in front with row 1 held: the act's own flush is not acknowledged yet, so its write has not begun. */
        suspend fun heldTa(text: String) {
            openBound(r, "ta")
            change(r, a, "$text-", 1); r.onLoop { r.shell.services.requestRender(a) }; delay(6_000); r.done("row 1 as '$text-'")
            openBound(r, "tb"); change(r, a, text, 1); late.ms = 600L
            val n = r.onLoop { r.shell.windowListBinding.restageCount }
            front(r, "ta")
            assertEquals(Triple(1, false, n), Triple(held(r), offered(r), r.onLoop { r.shell.windowListBinding.restageCount }), "$text: held, not written yet")
        }
        /** ta staged whole in place of [ms], nothing held, and offered. */
        suspend fun stagedWhole(ms: ListStaging, what: String) {
            r.until("$what: staged anew", 60_000) { r.onLoop { r.shell.windowListBinding.staging.let { it != null && it !== ms } } }
            count.on = false; late.ms = 0L
            var up = 0
            while (r.onLoop { r.shell.notifications.active } && up++ < 4) {        // a lost write is said, and its notice lies over the list: dismissed as he does, once it takes input
                val n = r.onLoop { r.shell.notifications.current }
                r.until("the notice takes input") { r.onLoop { r.shell.notifications.focused || r.shell.notifications.current !== n } }
                r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
                r.until("the notice gone") { r.onLoop { !r.shell.notifications.animating && r.shell.notifications.current !== n } }
            }
            assertEquals("ta", r.onLoop { r.shell.currentWindowId() })
            r.windowBound("ta after $what"); r.done("ta")
            assertEquals(0, held(r))
            r.assertOracle("after $what")
            lists.notch(r, CfwModes.EV_UPROLL, "over the row, after $what")
        }
        try {
            r.up(); openBound(r, "ta"); openBound(r, "tb")
            late = RowPaceShellTest.slowAcks(r, 600)
            // a park: another list in front inside the wait; the row back as its record has it, the next return offers at once
            heldTa("park"); front(r, "tb"); assertEquals(0, held(r)); r.windowBound("tb")
            change(r, a, "park-", 1)
            assertTrue(r.onLoop { r.shell.services.openWindow("ta", null); r.shell.windowBoundForTest().first != null }, "nothing held from the return before: on offer in the act's own turn")
            r.windowBound("ta after the park")
            // a drop: its rows' count changes inside the wait
            heldTa("drop"); r.onLoop { a.rows.shown = 11; r.shell.services.requestRender(a) }
            r.until("staged anew and on offer", 30_000) { r.onLoop { r.shell.windowListBinding.staging?.total == 11 } && offered(r) }
            assertEquals(0, held(r))
            // a session start inside the wait
            heldTa("start")
            val clears = r.shell.stageClears
            late.ms = 0L
            r.shell.stop(); r.shell.start()
            r.until("a new session") { r.shell.stageClears > clears && r.t.state.value.effects }
            r.windowBound("ta after the start"); assertEquals(0, held(r))
            // the held row's write fails: staged whole, offered
            heldTa("lost")
            var ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            spy.failNextAtOrPast = ms.start
            stagedWhole(ms, "the lost write")
            // it lands and its count never comes: the same
            heldTa("short")
            ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val drops = r.notes("liststage").count { "before it was counted" in it }
            count.on = true
            stagedWhole(ms, "the short count")
            assertEquals(drops + 1, r.notes("liststage").count { "before it was counted" in it }, "by the count: ${r.notes("liststage").takeLast(6)}")
        } finally { r.close() }
    }

    /** A value kept, looked at and changed again inside five seconds: the second return's write waits for no pace, and the list is on offer
     *  once it is counted. */
    @Test
    fun aRowChangedAgainWithinItsPaceIsWrittenAtOnceAtTheReturn(): Unit = virtualTest {
        val a = TextWin("ta"); val b = TextWin("tb")
        val r = rig(a, b)
        try {
            r.up(); openBound(r, "ta"); openBound(r, "tb"); delay(6_000); r.done("quiet")
            RowPaceShellTest.slowAcks(r, 100)
            val t0 = r.vt.millis()
            var back = 0L; var at = 0
            for (text in listOf("one", "two")) {
                change(r, a, text, 1)
                at = r.right.size; back = r.vt.millis() - t0
                front(r, "ta")
                assertTrue(r.notes("liststage").last { it.startsWith("not offered yet") || it.startsWith("offered") || it.startsWith("back") }.startsWith("not offered yet"), "$text: held")
                r.until("$text: on offer", 20_000) { offered(r) }
                if (text == "one") { r.windowBound("ta"); front(r, "tb"); r.windowBound("tb") }
            }
            val on = r.vt.millis() - t0
            val w = RowPaceShellTest.writes(r, "liststage", t0)
            println("a row changed twice, acks 100 ms late: written at $w (ms, row); the second return at $back ms, on offer at $on ms")
            assertEquals(listOf(1, 1), w.map { it.second }, "written once a change")
            assertTrue(back - w[0].first < 4_000, "the case: the second return well inside the row's pace ($back ms, written at ${w[0].first} ms)")
            assertTrue(w[1].first - w[0].first < 5_000, "written again inside its pace: $w")
            assertTrue(on - back < 2_000, "on offer ${on - back} ms after the return")
            r.windowBound("ta again"); r.done("ta again")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertTrue(sets(r, at).first() > r.right.drop(at).indexOfFirst { intoList(r, it, ms) }, "no entry SET before the write")
            r.assertOracle("after both"); lists.notch(r, CfwModes.EV_UPROLL, "over the row")
        } finally { r.close() }
    }

    /** Rows that change by themselves four times a second, the list left and returned to inside their pace: each row on screen is written once
     *  in the hold, whatever it does meanwhile, and the list is on offer after those writes — the hold has a bound. */
    @Test
    fun aListOfLiveRowsReturnedToWithinTheirPaceIsOfferedAfterOneWriteARow(): Unit = virtualTest {
        val a = TextWin("ta"); val b = TextWin("tb")
        val live = listOf(1, 2, 3)
        val r = rig(a, b)
        try {
            r.up(); openBound(r, "ta"); openBound(r, "tb"); openBound(r, "ta"); delay(6_000); r.done("quiet")
            RowPaceShellTest.slowAcks(r, 100)
            r.scope.launch { var k = 0; while (true) { k++; r.shell.services.runOnShell { for (i in live) a.rows.details[i] = "${(k * 7 + i) % 100}% ${i + 1}.${k % 10} MB/s"; r.shell.services.requestRender(a) }; delay(250) } }
            val t0 = r.vt.millis()
            r.until("each live row written", 20_000) { RowPaceShellTest.writes(r, "liststage", t0).map { it.second }.toSet() == live.toSet() }
            front(r, "tb"); delay(500)
            val last = RowPaceShellTest.writes(r, "liststage", t0).maxOf { it.first }
            val back = r.vt.millis()
            front(r, "ta")
            r.until("on offer", 20_000) { offered(r) }
            val took = r.vt.millis() - back
            val w = RowPaceShellTest.writes(r, "liststage", back)
            println("three live rows, acks 100 ms late, returned to ${back - t0 - last} ms after the last write: on offer after $took ms, the writes in the hold $w (ms, row)")
            assertTrue(back - t0 - last < 3_000, "the case: returned inside the rows' pace")
            assertEquals(live, w.map { it.second }.sorted(), "each live row written once in the hold")
            assertTrue(took < 3_000, "on offer after $took ms")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ a document with a figure the glasses may not stage

    /** A paged document (its title names the page) whose lines 100..109 are a figure with no pixels, and a list beside it. */
    private class Paged(paged: Boolean = true) {
        val win = DocumentRowsShellTest.DocWin(200, figures = (100 until 110).toSet(), paged = paged).also { it.model.topLine = 80 }
        val list = TextWin("ta")
        val r = WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = CodeFace(), extra = listOf(win, list), tweak = { it.copy(scrollEffect = "slide") })
            .also { win.tx = it.ct; list.rows = WindowRowsTest.Rows(list.n, it.ct, true, WindowRowsTest.WORDS[0]) }
        fun top() = r.onLoop { win.model.topLine }
        fun composes() = r.onLoop { r.shell.contentComposesForTest() }
        fun bound() = r.onLoop { r.shell.windowBoundForTest().first != null }
        /** A notch, by whichever holds it, to the top line [to]. */
        suspend fun notch(eventId: Int, to: Int) { r.fire(eventId); r.until("the top line at $to") { top() == to }; delay(1_500); r.settle("at $to") }
        /** From 80, bound, down to 95: the figure in view, no list in front, the notches the phone's. */
        suspend fun toTheFigure() {
            r.up(); r.open("doc"); r.windowBound("the page before the figure")
            for (to in listOf(85, 90, 95)) notch(CfwModes.EV_UPROLL, to)
            assertTrue(!bound(), "the figure in view: the phone's notches")
        }
    }

    /** Scrolled onto the figure by the phone, back, and on past it: the page never left the screen and no notch of the phone's composes it, so the
     *  document is on offer again with the notch that brings text back into view, each time. */
    @Test
    fun aDocumentScrolledPastAFigureIsBoundAgainWithoutACompose(): Unit = virtualTest {
        val p = Paged(); val r = p.r
        try {
            p.toTheFigure()
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            var c = p.composes()
            p.notch(CfwModes.EV_DOWNROLL, 90)
            r.windowBound("back before the figure")
            assertEquals(c, p.composes(), "nothing composed it")
            for (to in listOf(85, 80)) { lists.notch(r, CfwModes.EV_DOWNROLL, "back to $to"); assertEquals(to, p.top()) }
            for (to in listOf(85, 90, 95)) p.notch(CfwModes.EV_UPROLL, to)
            c = p.composes()
            for (to in listOf(100, 105, 110)) { assertTrue(!p.bound(), "before $to"); p.notch(CfwModes.EV_UPROLL, to) }
            r.windowBound("past the figure")
            assertEquals(c, p.composes(), "nothing composed it")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "the same staging, its window moved: ${r.notes("liststage").takeLast(3)}")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch past the figure")
        } finally { r.close() }
    }

    /** Back in front at the figure (its page before it at 90): not on offer there, and the notch off it brings it on offer with no compose. */
    private suspend fun backAtTheFigure(p: Paged, ms: ListStaging) {
        val r = p.r
        front(r, "doc"); delay(1_500); r.settle("back at the figure")
        assertTrue(!p.bound(), "the figure in view")
        val c = p.composes()
        p.notch(CfwModes.EV_DOWNROLL, 90)
        r.windowBound("off the figure")
        assertEquals(c, p.composes(), "nothing composed it")
        assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "as it was staged: ${r.notes("liststage").takeLast(3)}")
        lists.notch(r, CfwModes.EV_DOWNROLL, "a notch after it")
    }
    /** Left and returned to with the figure in view — from Main, and from another window's list, which parked it on another page than it was
     *  staged on: the return's compose has nothing to compare, and the notch off the figure brings it back on offer. */
    private suspend fun returnedToAtTheFigure(leave: suspend (Paged) -> Unit) {
        val p = Paged()
        try {
            p.toTheFigure()
            val ms = assertNotNull(p.r.onLoop { p.r.shell.windowListBinding.staging })
            leave(p); backAtTheFigure(p, ms)
        } finally { p.r.close() }
    }
    @Test
    fun aDocumentReturnedToAtAFigureFromMainIsBoundOffIt(): Unit = virtualTest { returnedToAtTheFigure { p -> toMain(p.r) } }
    @Test
    fun aDocumentReturnedToAtAFigureFromAnotherListIsBoundOffIt(): Unit = virtualTest { returnedToAtTheFigure { p -> openBound(p.r, "ta") } }

    /** Parked on a page of text and moved to the figure's while it was away (a jump of its own, a place read on another device): its title names
     *  another page, its lines are the ones staged, and the notch off the figure brings it back on offer. */
    @Test
    fun aDocumentMovedToAFigureWhileParkedIsBoundOffIt(): Unit = virtualTest {
        val p = Paged(); val r = p.r
        try {
            r.up()
            val ms = openBound(r, "doc"); val was = p.win.title()
            openBound(r, "ta")
            r.onLoop { p.win.model.topLine = 95 }
            assertTrue(p.win.title() != was, "the case: under another title than it was parked with")
            backAtTheFigure(p, ms)
        } finally { r.close() }
    }

    /** Another document under the same window and level — a book opened in its place, a pane's next capture — returned to at a figure: whatever
     *  its title, it is never on offer with the lines staged for the one before it. */
    private suspend fun anotherAtTheFigure(paged: Boolean, leave: suspend (Paged) -> Unit) {
        val p = Paged(paged); val r = p.r
        try {
            r.up()
            val ms = openBound(r, "doc")
            leave(p)
            r.onLoop { p.win.model = DocModel().also { it.topLine = 95 }; p.win.changed = (0 until 200).associateWith { "Other $it" } }
            front(r, "doc"); delay(1_500); r.settle("the other one, at its figure")
            assertTrue(!p.bound(), "the figure in view")
            r.fire(CfwModes.EV_DOWNROLL)
            r.until("the other one on offer") { r.onLoop { r.shell.windowBoundForTest().first != null &&
                true.also { assertTrue(r.shell.windowListBinding.staging !== ms, "on offer with the lines of the one before") } } }
            r.windowBound("the other one"); r.done("the other one")
            assertEquals(90, p.top())
            lists.notch(r, CfwModes.EV_DOWNROLL, "a notch over its own lines")
        } finally { r.close() }
    }
    @Test
    fun anotherBookAtAFigureIsNeverOfferedWithTheParkedLines(): Unit = virtualTest { anotherAtTheFigure(paged = true) { p -> openBound(p.r, "ta") } }
    @Test
    fun anotherPaneAtAFigureIsNeverOfferedWithTheParkedLines(): Unit = virtualTest { anotherAtTheFigure(paged = false) { p -> openBound(p.r, "ta") } }
    @Test
    fun anotherBookAtAFigureIsNeverOfferedWithTheLinesKeptUnderMain(): Unit = virtualTest { anotherAtTheFigure(paged = true) { p -> toMain(p.r) } }

    /** Another effect asked while the document is away — parked, or kept under Main — or while it stands at the figure: the first notch the
     *  glasses draw after the figure plays that effect, on a link so slow that the notch off the figure comes before the new pans are counted.
     *  The pans of the two are told apart by their steps: None's has one. */
    private suspend fun effectAskedAtTheFigure(leave: suspend (Paged) -> Unit) {
        val p = Paged(); val r = p.r
        try {
            p.toTheFigure()
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertEquals("slide", r.onLoop { ms.motion?.effect?.id })
            leave(p)
            RowPaceShellTest.slowAcks(r, 400)
            r.shell.updateSettings { it.copy(scrollEffect = "none") }
            front(r, "doc")
            assertTrue(!p.bound(), "the figure in view")
            r.fire(CfwModes.EV_DOWNROLL)
            r.until("on offer off the figure") { r.onLoop { (r.shell.windowBoundForTest().first != null).also { on ->
                if (on) assertEquals("none", r.shell.windowListBinding.staging?.motion?.effect?.id, "on offer with the pans asked") } } }
            r.until("RIGHT holds its entries") { r.entriesOn(Arm.RIGHT, 1).size >= 2 }
            val s = r.fire(CfwModes.EV_DOWNROLL)
            r.until("the first notch plays") { synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT]?.tag == s } }
            assertEquals(1, synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT]!!.T }, "None: one step")
            r.until("the notch adopted") { p.top() == 85 }
            r.done("after it"); r.assertOracle("the first notch")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "its pans re-made in place: ${r.notes("liststage").takeLast(3)}")
        } finally { r.close() }
    }
    @Test
    fun anEffectAskedWhileADocumentIsParkedPlaysAtItsFirstNotchOffAFigure(): Unit = virtualTest { effectAskedAtTheFigure { p -> openBound(p.r, "ta") } }
    @Test
    fun anEffectAskedUnderMainPlaysAtADocumentsFirstNotchOffAFigure(): Unit = virtualTest { effectAskedAtTheFigure { p -> toMain(p.r) } }
    @Test
    fun anEffectAskedAtAFigurePlaysAtTheFirstNotchOffIt(): Unit = virtualTest { effectAskedAtTheFigure { } }

    /** A return onto a figure with its pixels: the compose sends it coarse and leaves the compare to the fill's, and a notch before the fill
     *  takes that compose away. The document is on offer all the same — with the pans asked, and where its title is [another] than it was
     *  parked with. */
    private suspend fun notchBeforeTheFill(another: Boolean) {
        val win = DocumentFiguresShellTest.FigWin(200, pics = (20..31).toSet(), picW = 100).also { it.model.topLine = 22 }
        val list = TextWin("ta")
        val r = WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = CodeFace(), extra = listOf(win, list), tweak = { it.copy(pageStaging = "off", scrollEffect = "slide") })
            .also { win.tx = it.ct; list.rows = WindowRowsTest.Rows(list.n, it.ct, true, WindowRowsTest.WORDS[0]) }
        try {
            r.up()
            val ms = openBound(r, "doc"); openBound(r, "ta")
            if (another) win.titleNow = "Book, another page"
            val c = r.onLoop { r.shell.contentComposesForTest() }
            // the notch waits in the queue behind the act, ahead of the fill
            assertTrue(r.onLoop { r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); r.shell.services.openWindow("doc", null); r.shell.docFillOwed }, "sent coarse, the fill owed")
            r.until("the notch") { r.onLoop { win.model.topLine } == 27 }
            r.windowBound("after the notch")
            assertEquals(c + 1, r.onLoop { r.shell.contentComposesForTest() }, "the act's compose alone: the fill made none under the slide")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "as it was staged")
            r.done("bound"); lists.notch(r, CfwModes.EV_UPROLL, "a notch in the figure")
        } finally { r.close() }
    }
    @Test
    fun aNotchBeforeACoarseReturnsFillLeavesTheDocumentOnOffer(): Unit = virtualTest { notchBeforeTheFill(another = false) }
    @Test
    fun aNotchBeforeACoarseReturnsFillLeavesADocumentOfAnotherTitleOnOffer(): Unit = virtualTest { notchBeforeTheFill(another = true) }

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
            r.until("up's entries cleared") { r.entriesOn(Arm.RIGHT, 1).isEmpty() }
            delay(500)
            assertEquals(emptyList(), r.entriesOn(Arm.RIGHT, 1), "not on offer before it is composed")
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
