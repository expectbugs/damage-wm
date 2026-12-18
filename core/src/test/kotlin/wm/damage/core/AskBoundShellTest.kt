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
    private val lists = WindowListShellTest()

    private fun rig(height: Int = 352) =
        WindowListShellTest.Rig(stage = 6, features = 0x1dff, tweak = { s: ShellSettings -> s.copy(heightMode = height) })

    private fun ask(text: String? = null) = Notifications.Notice("claude", "t-ask", "Which build goes on the phone tonight?", "12:00",
        ask = NoticeAsk(listOf(NoticeChoice("a", "The staged one"), NoticeChoice("b", "Last week's"), NoticeChoice("c", "Neither")), text = text))

    /** An ask whose record carries a card: its first row is the card's. */
    private fun cardAsk() = Notifications.Notice("claude", "t-card", "Which build goes on the phone tonight?", "12:00",
        ask = NoticeAsk(listOf(NoticeChoice("a", "The staged one"), NoticeChoice("b", "Last week's"))), doc = "t-card")

    /** An ask of more rows than its box shows at 352: its rows pan. */
    private fun tallAsk() = Notifications.Notice("claude", "t-tall", "Which builds go on the phone tonight?", "12:00",
        ask = NoticeAsk((1..9).map { NoticeChoice("c$it", "Build number $it") }))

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

    /** Both lenses' pixels now in the band of [a], widened by the largest stereo shift (16 px a side). */
    private fun band(r: WindowListShellTest.Rig, a: Rect): List<IntArray> = synchronized(r.sim) {
        listOf(true, false).map { left ->
            val g = r.panel(left)
            val x0 = maxOf(0, a.x - 16); val w = minOf(g.w, a.right + 16) - x0
            IntArray(w * a.h) { i -> g[x0 + i % w, a.y + i / w] }
        }
    }
    private fun same(a: List<IntArray>, b: List<IntArray>) = a.indices.all { a[it].contentEquals(b[it]) }

    /**
     * A notch the glasses draw, from the cursor's row to [want]: the ask's entry fires, the rows' band is read on both lenses
     * at every step of the rig's clock (4 ms) from the fire to the settle, and each picture read there is the one before the
     * fire or the truth after the settle — no frame of an older block; the phone sends nothing inside the rows' area; glass =
     * truth before and after.
     */
    private suspend fun glassesNotch(r: WindowListShellTest.Rig, ev: Int, want: Int, what: String) {
        val a = area(r)
        r.assertOracle("$what: before")
        val atR = r.right.size; val atL = r.left.size
        val frames = arrayListOf(band(r, a))
        fun look() { val f = band(r, a); if (!same(frames.last(), f)) frames += f }
        val s0 = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).seq }
        assertTrue(r.fire(ev) != s0, "$what: the ask's entry fired on RIGHT (event $ev)")
        r.until("$what: the notch adopted") { look(); cursor(r) == want }
        r.until("$what: settled") { look(); r.shell.isQuiescent() }
        r.assertOracle("$what: after")
        assertEquals(emptyList(), drawnIn(r, a, atR, atL), "$what: the phone drew nothing in the ask's rows for the notch")
        val after = band(r, a)
        val other = frames.indexOfFirst { f -> !same(f, frames[0]) && !same(f, after) }
        assertEquals(-1, other, "$what: a frame on the glass (${other + 1} of ${frames.size} pictures read) is neither the picture before the notch nor the truth after it")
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
     *  its own row — a choice ticks — and the ask is bound again for its new picture: the notch after each tick is the
     *  glasses' from the new block, with nothing of the phone's in the rows (the key holds the picked set). */
    @Test
    fun anAsksTapActsOnThePhonesRowOnly_P8(): Unit = virtualTest {
        val r = rig()
        try {
            r.up()
            r.shell.postNotice(ask())
            askBound(r, "the ask")
            for ((k, id) in listOf(0 to "a", 1 to "b")) {
                if (k > 0) glassesNotch(r, CfwModes.EV_UPROLL, k, "the notch to row $k after a tick")
                val s0 = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).seq }
                val s = r.fire(CfwModes.EV_TAP)
                assertTrue(s != s0, "the tap reported by the ask's tap entry")
                r.until("the phone's row $k ticked") { r.onLoop { r.shell.notifications.current?.picked } == setOf(id) }
                askBound(r, "bound again after the tick on $id")
                r.assertOracle("after the tick on $id")
            }
            // the tick on b leaves Done as it was (an answer either way): only the picked set tells the blocks apart
            glassesNotch(r, CfwModes.EV_DOWNROLL, 0, "the notch back to row 0 after the tick on b")
        } finally { r.close() }
    }

    /** The card row's words change in place — tapped while the card is not here, the row says why (`FIRMWARE.md` §8.9
     *  "An ask's rows": the key holds the rows' words): the rows are staged again for the new words before the next notch,
     *  which the glasses draw from the new block — no frame of the old words on either lens, nothing of the phone's in the
     *  rows, glass = truth. */
    @Test
    fun aCardRowsNewWordsAreStagedAgainBeforeTheNextNotch_P8(): Unit = virtualTest {
        val r = rig()
        try {
            r.up()
            r.shell.postNotice(cardAsk())
            askBound(r, "the ask with a card row")
            assertEquals(0, cursor(r), "the cursor rests on the card row")
            val m0 = r.onLoop { r.shell.askBind.mark }
            val s0 = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).seq }
            assertTrue(r.fire(CfwModes.EV_TAP) != s0, "the tap reported by the ask's tap entry")
            r.until("the card row says why no card opened") { r.onLoop { r.shell.notifications.current?.say } != null }
            r.until("the rows staged again for the card row's new words") { r.onLoop { r.shell.askBind.mark } != m0 }
            askBound(r, "bound again for the new words")
            glassesNotch(r, CfwModes.EV_UPROLL, 1, "the notch after the card row's new words")
        } finally { r.close() }
    }

    /** An ask of more rows than its box shows, at 352: the glasses' notches walk to the pan's last row; one more is the
     *  list's edge — the phone's notch, the pan moves a row and the rows are staged again; a notch inside the moved pan is
     *  the glasses' and the phone adopts the row the report names offset by the pan's first row; a tap acts on the lit row.
     *  Glass = truth throughout. */
    @Test
    fun anAskTallerThanItsBoxPansAndATapActsOnTheLitRow_P8(): Unit = virtualTest {
        val r = rig(352)
        try {
            r.up()
            r.shell.postNotice(tallAsk())
            askBound(r, "the tall ask")
            val rows0 = r.onLoop { r.shell.askBind.rows }
            val total = r.onLoop { assertNotNull(r.shell.notifications.current?.ask).choices.size } + 1      // and Done
            assertEquals(0, rows0.first, "the pan at its top")
            assertTrue(rows0.last < total - 1, "more rows than the pan shows: $rows0 of $total")
            while (cursor(r) < rows0.last) { val k = cursor(r); glassesNotch(r, CfwModes.EV_UPROLL, k + 1, "down to row ${k + 1}") }
            val m0 = r.onLoop { r.shell.askBind.mark }
            r.fire(CfwModes.EV_UPROLL)                                  // past the last row in sight: the edge
            r.until("the cursor past the pan's last row") { cursor(r) == rows0.last + 1 }
            r.until("the rows staged again for the moved pan") { r.onLoop { r.shell.askBind.mark != m0 && r.shell.askBind.rows.first > 0 } }
            askBound(r, "bound again for the moved pan")
            r.assertOracle("the pan moved")
            val rows1 = r.onLoop { r.shell.askBind.rows }
            assertTrue(rows0.last + 1 == rows1.last, "the pan moved a row: $rows0 then $rows1")
            glassesNotch(r, CfwModes.EV_DOWNROLL, rows1.last - 1, "back up inside the moved pan")
            val lit = cursor(r)
            val s0 = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).seq }
            assertTrue(r.fire(CfwModes.EV_TAP) != s0, "the tap reported by the ask's tap entry")
            r.until("the lit row $lit ticked") { r.onLoop { r.shell.notifications.current?.picked } == setOf("c${lit + 1}") }
            askBound(r, "bound again after the tick")
            r.assertOracle("after the tick")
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

    /** An ask over a document bound on text rows (`FIRMWARE.md` §8.9 "An ask's rows", "A document on text rows"): the box
     *  covers the document from its arrival (its list CLEARed), its focus binds the ask's rows and the ask's notch is the
     *  glasses' with nothing of the phone's in its rows; at the close the document is bound again — SET from its resident
     *  staging, or staged anew where the ask's block took its place — and its next notch is the glasses' again, nothing
     *  drawn by the phone over it. Glass = truth on both lenses at each step. */
    @Test
    fun anAskOverABoundDocumentGivesTheGlassesItsNotchesBackAtTheClose_S2b(): Unit = virtualTest {
        val win = DocumentRowsShellTest.DocWin(200)
        val r = WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = CodeFace(), extra = listOf(win)).also { win.tx = it.ct }
        try {
            r.up()
            r.open("doc")
            r.windowBound("the document")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertNotNull(ms.docShape, "the document staged as a document")
            lists.notch(r, CfwModes.EV_UPROLL, "the document's notch before the ask")
            assertEquals(5, r.onLoop { win.model.topLine })
            r.shell.postNotice(ask())
            r.until("the document's list CLEARed in the ask's grace", 1_500) { r.entriesOn(Arm.RIGHT, 1).isEmpty() }
            askBound(r, "the ask over the document")
            r.assertOracle("the ask over the document")
            glassesNotch(r, CfwModes.EV_UPROLL, cursor(r) + 1, "the ask's notch over the document")
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)          // closed
            r.windowBound("back to the document")
            assertEquals(emptyList(), r.entriesOn(Arm.RIGHT, 3), "nothing of the ask stays bound")
            val back = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertNotNull(back.docShape, "the document's staging in force after the close")
            r.assertOracle("back to the document")
            lists.notch(r, CfwModes.EV_UPROLL, "the document's notch after the close")
            assertEquals(10, r.onLoop { win.model.topLine }, "the notch after the close moved the top line 5")
            println("S2b an ask over a bound document (simulator, AskBoundShellTest): at the close " +
                (if (back === ms) "its staging was resident and SET again" else "it was staged anew") + "; the next notch the glasses'")
        } finally { r.close() }
    }
}
