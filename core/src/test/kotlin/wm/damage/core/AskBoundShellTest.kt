package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import wm.damage.core.app.NoticeAsk
import wm.damage.core.app.NoticeChoice
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.geom.Rect
import wm.damage.core.shell.Notifications
import wm.damage.core.shell.ShellSettings
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes

/**
 * An ask's rows bound on the glasses at ladder stage 6 (`FIRMWARE.md` §6.7, §8.9 "An ask's rows"). Context for the
 * reader: Adam's own glasses on his own firmware fork; the rig is the firmware simulator on this PC, both lenses.
 * The judge is glass = truth on both lenses (`assertOracle`) and the bytes each lens was sent.
 */
class AskBoundShellTest {
    private fun rig(height: Int = 352) =
        WindowListShellTest.Rig(stage = 6, features = 0x1dff, tweak = { s: ShellSettings -> s.copy(heightMode = height) })

    private fun ask(text: String? = null) = Notifications.Notice("claude", "t-ask", "Which build goes on the phone tonight?", "12:00",
        ask = NoticeAsk(listOf(NoticeChoice("a", "The staged one"), NoticeChoice("b", "Last week's"), NoticeChoice("c", "Neither")), text = text))

    /** RIGHT holds the ask's two scroll entries (list 3) and slot 0 is the ask's. */
    private suspend fun askBound(r: WindowListShellTest.Rig, what: String) {
        r.until("$what: the ask's rows bound on RIGHT") { r.onLoop { r.shell.slot0ForTest() == "ask" } &&
            synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).entries.filterNotNull().count { it.list == 3 && !it.tap } == 2 } }
        r.settle(what)
    }

    private fun cursor(r: WindowListShellTest.Rig): Int = r.onLoop { r.shell.notifications.row }

    /** The rows' area of the ask up now, as its paint lays it out. */
    private fun area(r: WindowListShellTest.Rig): Rect = r.onLoop {
        val n = assertNotNull(r.shell.notifications.current)
        val s = r.shell.notifications.surface
        assertNotNull(s.askArea(n, r.shell.layout, s.wrapped(n, r.shell.layout), r.shell.notifications.rowTop)).area
    }

    /** What the phone sent RIGHT and LEFT since [atR] / [atL] that draws inside [a]. */
    private fun drawnIn(r: WindowListShellTest.Rig, a: Rect, atR: Int, atL: Int): List<String> =
        listOf(true, false).flatMap { left -> (if (left) r.left.drop(atL) else r.right.drop(atR)).flatMap { r.subs(it) }.mapNotNull { s ->
            r.drawnAt(s, left)?.takeIf { d -> d.x < a.right && a.x < d.right && d.y < a.bottom && a.y < d.bottom }?.let { "${if (left) "LEFT" else "RIGHT"} mode ${s[0].toInt() and 0x7F} at $it" } } }

    /** A focused ask's notch at stage 6 is drawn by the glasses: the notch's 115 comes, the phone adopts the row, and the
     *  phone sends no pixel inside the rows' area for it — down and back up, at every height; glass = truth after each. */
    @Test
    fun aFocusedAsksNotchIsDrawnByTheGlassesAtEveryHeight_P8(): Unit = virtualTest {
        for (h in ShellSettings.HEIGHTS) {
            val r = rig(h)
            try {
                r.up()
                r.shell.postNotice(ask())
                askBound(r, "at $h")
                val c0 = cursor(r)
                val a = area(r)
                for ((ev, want) in listOf(CfwModes.EV_UPROLL to c0 + 1, CfwModes.EV_DOWNROLL to c0)) {
                    val atR = r.right.size; val atL = r.left.size
                    val s0 = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).seq }
                    val s = r.fire(ev)
                    assertTrue(s != s0, "at $h: the ask's entry fired on RIGHT (event $ev)")
                    r.until("at $h: the notch adopted") { cursor(r) == want }
                    r.settle("at $h after event $ev")
                    assertEquals(emptyList(), drawnIn(r, a, atR, atL), "at $h: the phone drew nothing in the ask's rows for the notch")
                    // the figure (simulator, measured): what the phone sent each lens for the notch, and the staging's bytes
                    println("FIGURE height $h event $ev: RIGHT ${r.right.drop(atR).sumOf { it.size }} B in ${r.right.size - atR} image(s), " +
                        "LEFT ${r.left.drop(atL).sumOf { it.size }} B in ${r.left.size - atL}; " + r.onLoop { r.shell.askBind.block?.describe() })
                    r.assertOracle("at $h after event $ev")
                    askBound(r, "at $h, still bound after event $ev")
                }
            } finally { r.close() }
        }
    }

    /** The window's list under the ask is CLEARed in the batch that draws the box (a cover from its arrival), before the
     *  ask's entries are SET on the shared numbers 3–5 at its focus (one bound at a time), and the batch that brings it back at the dismiss SETs it and names its row in a DISCARD. */
    @Test
    fun theListUnderTheAskIsClearedAndItsRowNamedAtTheReturn_P8(): Unit = virtualTest {
        val r = rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("settings")
            val at = r.right.size
            r.shell.postNotice(ask())
            // a cover from its arrival (decisions AF.1): the list is CLEARed while the box floats in its grace
            r.until("the window's list CLEARed in the ask's grace", 1_500) { r.entriesOn(Arm.RIGHT, 1).isEmpty() }
            assertTrue(!r.onLoop { r.shell.notifications.focused }, "CLEARed before the ask took focus")
            askBound(r, "over settings")
            // the box is a cover from its arrival (decisions AF.1): the list's entries go in the batch that draws it, and the
            // ask's SETs at its focus — in stream order, every shared number CLEARed before it is SET for the ask
            val stream = r.since(at).flatten()
            val firstSet = stream.indexOfFirst { r.isSetOf(it, 3) }
            assertTrue(firstSet > 0, "the ask's entries SET")
            for (e in 3..5) assertTrue(stream.take(firstSet).any { r.isClearOf(it, e) }, "entry $e CLEARed ahead of the ask's SETs")
            val clearBatch = r.since(at).first { subs -> subs.any { r.isClearOf(it, 3) } }
            assertTrue(clearBatch.any { r.drawnAt(it, false) != null }, "the CLEAR rides the batch that draws the box")
            assertEquals(emptyList(), r.entriesOn(Arm.RIGHT, 1), "nothing of the window's list is bound under the ask")
            val back = r.right.size
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)          // dismissed
            r.windowBound("back to settings")
            val ret = r.since(back).first { subs -> subs.any { r.isSetOf(it, 1) } }
            val row = r.row()
            assertTrue(ret.any { r.isSub(it, 26, 4) && it[5].toInt() == 1 && r.u16(it, 6) == row }, "the return's batch names the window's row $row (DISCARD)")
            assertEquals(emptyList(), r.entriesOn(Arm.RIGHT, 3), "nothing of the ask stays bound")
            r.assertOracle("back to settings")
        } finally { r.close() }
    }

    /** An ask's tap is report-only: the glasses report it on the ask's tap entry and draw nothing of it; the phone acts on
     *  its own row — a choice ticks — and the ask is bound again for its new picture. */
    @Test
    fun anAsksTapActsOnThePhonesRowOnly_P8(): Unit = virtualTest {
        val r = rig()
        try {
            r.up()
            r.shell.postNotice(ask())
            askBound(r, "the ask")
            for ((k, id) in listOf(0 to "a", 1 to "b")) {
                if (k > 0) { r.fire(CfwModes.EV_UPROLL); r.until("on row $k") { cursor(r) == k }; r.settle("on row $k") }
                val s0 = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).seq }
                val s = r.fire(CfwModes.EV_TAP)
                assertTrue(s != s0, "the tap reported by the ask's tap entry")
                r.until("the phone's row $k ticked") { r.onLoop { r.shell.notifications.current?.picked } == setOf(id) }
                askBound(r, "bound again after the tick on $id")
                r.assertOracle("after the tick on $id")
            }
        } finally { r.close() }
    }

    /** The keyboard over an ask (its text row's tap) is a cover: the ask's entries are CLEARed and a fire matches none. */
    @Test
    fun anAskUnderTheKeyboardIsNotBound_P8(): Unit = virtualTest {
        val r = rig()
        try {
            r.up()
            r.shell.postNotice(ask(text = "Something else"))
            askBound(r, "the ask")
            for (k in 1..3) { r.fire(CfwModes.EV_UPROLL); r.until("on row $k") { cursor(r) == k }; r.settle("on row $k") }
            r.fire(CfwModes.EV_TAP)                                     // the text row: the phone opens the keyboard
            r.until("the keyboard open and the ask's entries CLEARed") { r.onLoop { r.shell.keyboard.open } && r.entriesOn(Arm.RIGHT, 3).isEmpty() }
            r.settle("under the keyboard")
            assertTrue(r.onLoop { r.shell.slot0ForTest() } == null, "no list in front under the keyboard")
            val s0 = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).seq }
            assertEquals(s0, r.fire(CfwModes.EV_UPROLL), "no entry matched under the keyboard")
            r.settle("the keyboard's notch")
            assertEquals(3, cursor(r), "the ask's row stays under the keyboard")
            r.assertOracle("under the keyboard")
        } finally { r.close() }
    }
}
