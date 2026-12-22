package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.motion.Motion
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.Shell
import wm.damage.core.shell.WindowView
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg

/**
 * A changed setting and the text rows staged before it (`FIRMWARE.md` §8.9; the re-stage's pace, §6.7 P9), by the real shell
 * and the real Settings window in the firmware model at ladder stages 6 and 7, moved by ring gestures: the Scroll effect is
 * changed, Back, and the list in front is notched. Every picture RIGHT's panel holds through the notch is read for the row's
 * old word and its new one ([read]). Context for the reader: Adam's own glasses on his own firmware fork; the glasses here
 * are the firmware model, nothing contacts a device.
 *
 * Settings' `Animations` page shows the Scroll effect's word in its first row. That page stays staged while the tier's page is
 * in front, so at the return its record of the row holds the word from before the change until the row is re-staged.
 */
class ScrollEffectChangeShellTest {
    private val lists = WindowListShellTest()
    private val face = CodeFace()
    private val valueFont = FontSpec(Face.SYSTEM, 18)

    private class TextWin : DamageWindow("tw", "Texty", IconKind.FILES) {
        lateinit var rows: WindowRowsTest.Rows
        override fun view(): WindowView = rows.view
        override fun summary() = Summary("texty")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    /** The features the installed build reports (bits 0–8, 10–17 and 20). */
    private fun rig(stage: Int, effect: String, extra: List<DamageWindow> = emptyList(), text: TextRasterizer = face) =
        WindowListShellTest.Rig(stage = stage, features = FEATURES, text = text, extra = extra, tweak = { it.copy(scrollEffect = effect) })

    // ------------------------------------------------------------------ reading the panel

    /** [word]'s ink in the face and size Settings draws a value in, cropped. */
    private fun ink(word: String): Gray8 {
        val g = Gray8(240, 60)
        face.draw(g, 8, 8, word, valueFont, 255)
        var x0 = g.w; var x1 = -1; var y0 = g.h; var y1 = -1
        for (y in 0 until g.h) for (x in 0 until g.w) if (g[x, y] != 0) { x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y) }
        return Gray8(x1 - x0 + 1, y1 - y0 + 1).also { o -> for (y in 0 until o.h) for (x in 0 until o.w) o[x, y] = g[x0 + x, y0 + y] }
    }

    /** Whether the panel shows [m] whole anywhere: every ink pixel lit, every other one in its box dark. */
    private fun shows(p: Gray8, m: Gray8): Boolean {
        for (y in 0..p.h - m.h) at@ for (x in 0..p.w - m.w) {
            for (j in 0 until m.h) for (i in 0 until m.w) if ((m[i, j] != 0) != (p[x + i, y + j] != 0)) continue@at
            return true
        }
        return false
    }

    /** One picture RIGHT's panel held: [ms] after the notch, whether slot 0's motion was still to draw, the words read in it. */
    private class Seen(val ms: Long, val moving: Boolean, val words: List<String>, val panel: Gray8) {
        override fun toString() = "$ms${if (moving) "" else "*"}:${words.joinToString("+").ifEmpty { "-" }}"
    }

    /** A notch and every picture RIGHT's panel held until the shell had settled after it. [local]: slot 0 drew it. [asked],
     *  [plays]: the staging's effect at the notch, as asked and as played; [set]: the setting then; [record]: the row's
     *  staged words. */
    private class Notch(val local: Boolean, val asked: ScrollEffect?, val plays: ScrollEffect?, val set: String, val record: String, val seen: List<Seen>, val end: Gray8?, val list: Rect, val lens: Rect) {
        fun with(word: String) = seen.filter { word in it.words }
        override fun toString() = "${if (local) "drawn by the glasses" else "drawn by the phone"}, set $set, the staging's pans $asked played as $plays, the row's record \"$record\"; pictures (ms after the notch, * after the motion): $seen"

        private fun differ(a: Gray8, b: Gray8, y0: Int, y1: Int): Boolean = (y0 until y1).any { y -> (list.x until list.right).any { x -> a[x, y] != b[x, y] } }
        /** The motion's last step ([end]) and the settled picture alike over the whole list. */
        fun endStands(): Boolean = end != null && !differ(end, seen.last().panel, list.y, list.bottom)
        /** What each picture of the motion moved since the one before: `a` the rows above the band, `b` those below, `=` both. */
        fun moves(): String = seen.filter { it.moving }.zipWithNext { p, q ->
            val a = differ(p.panel, q.panel, list.y, lens.y); val b = differ(p.panel, q.panel, lens.bottom, list.bottom)
            if (a && b) "=" else if (a) "a" else if (b) "b" else "." }.joinToString("")
    }

    private fun words(rec: Motion.RowRecord) = rec.items.filterIsInstance<Motion.Run>().joinToString("|") { run -> run.glyphs.filter { it.first >= 32 }.joinToString("") { it.first.toChar().toString() } }

    /** The staged record of [row] in the window list in front, its texts. */
    private fun record(ms: ListStaging?, row: Int): String = ms?.textRows?.recs?.getOrNull(row)?.let { words(it) } ?: "none"

    /** One notch, and each picture RIGHT's panel holds for [WATCH_MS] after it; [main]: on Main's list, else the window list's. */
    private suspend fun read(r: WindowListShellTest.Rig, eventId: Int, row: Int, vararg words: String, main: Boolean = false): Notch {
        val inks = words.associateWith { ink(it) }
        val ms = r.onLoop { if (main) r.shell.mainBinding.staging.takeIf { r.shell.mainBoundForTest().first != null }
            else r.shell.windowListBinding.staging.takeIf { r.shell.windowBoundForTest().first != null } }
        val (asked, plays) = r.onLoop { ms?.motion?.effect to ms?.plays?.effect }
        val rec = r.onLoop { record(ms, row) }
        val set = r.onLoop { r.shell.settings.scrollEffect }
        val l = r.onLoop { r.shell.layout }
        val before = synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT] }
        val t0 = r.vt.millis()
        r.fire(eventId)
        val seen = ArrayList<Seen>()
        var local = false
        var end: Gray8? = null                                                // the panel at the first look after the motion's last step
        while (r.vt.millis() - t0 < WATCH_MS) {
            val (p, moving) = synchronized(r.sim) {
                val s = r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT]
                if (s != null && s !== before) local = true
                r.panel(false) to (s != null && s !== before && s.drawing)
            }
            if (local && !moving && end == null) end = p
            if (seen.isEmpty() || !p.pix.contentEquals(seen.last().panel.pix))
                seen += Seen(r.vt.millis() - t0, moving, inks.filter { (_, m) -> shows(p, m) }.keys.toList(), p)
            delay(4)
        }
        val rows = Rect(l.content.x, l.lens.y - l.rowsAbove * l.rowH, l.content.w, l.lens.h + (l.rowsAbove + l.rowsBelow) * l.rowH)
        return Notch(local, asked, plays, set, rec, seen, end, rows, l.lens)
    }

    // ------------------------------------------------------------------ his gestures

    private fun title(r: WindowListShellTest.Rig) = r.onLoop { r.shell.settingsWindowForTest().title() }
    private suspend fun arrived(r: WindowListShellTest.Rig, title: String) =
        r.until("at '$title'") { title(r) == title && r.onLoop { r.shell.transitionPhaseForTest() } == null }
    private suspend fun into(r: WindowListShellTest.Rig, title: String) { r.fire(CfwModes.EV_TAP); arrived(r, title) }
    private suspend fun back(r: WindowListShellTest.Rig, title: String) { r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); arrived(r, title) }

    private suspend fun toRow(r: WindowListShellTest.Rig, row: Int) {
        while (true) {
            val at = r.onLoop { r.shell.focusedRowForTest() }
            if (at == row) return
            val step = if (at < row) 1 else -1
            r.fire(if (step > 0) CfwModes.EV_UPROLL else CfwModes.EV_DOWNROLL)
            r.until("row ${at + step}") { r.onLoop { r.shell.focusedRowForTest() } == at + step }
            delay(r.motionMs() + r.q() + 200); r.settle("at row ${at + step}")
        }
    }

    /** Settings, its `Animations` page, staged and bound; every lane done and the re-stage's pace run out. */
    private suspend fun animations(r: WindowListShellTest.Rig) {
        r.up(); r.open("settings"); r.windowBound("Settings")
        toRow(r, 1); into(r, "animations"); r.windowBound("Animations")
        quiet(r)
    }
    private suspend fun quiet(r: WindowListShellTest.Rig) { delay(PACE_MS + 1_500); r.done("quiet"); r.windowBound("quiet") }

    /** The adjust level of the row under the band entered, the value moved a notch at a time until [reached], and kept. */
    private suspend fun adjust(r: WindowListShellTest.Rig, what: String, reached: () -> Boolean) {
        r.fire(CfwModes.EV_TAP)
        r.until("$what: adjusting") { r.onLoop { r.shell.settingsWindowForTest().isAdjusting } }
        delay(150)
        var n = 0
        while (!r.onLoop(reached)) {
            assertTrue(n++ < 9, "$what: not reached")
            val was = r.onLoop { r.shell.settings }
            r.fire(CfwModes.EV_UPROLL)
            r.until("$what: the value moved") { r.onLoop { r.shell.settings } != was }
            delay(150)
        }
        r.fire(CfwModes.EV_TAP)
        r.until("$what: kept") { !r.onLoop { r.shell.settingsWindowForTest().isAdjusting } }
    }
    private suspend fun choose(r: WindowListShellTest.Rig, id: String) = adjust(r, "Scroll effect $id") { r.shell.settings.scrollEffect == id }

    /** From the `Animations` page: into the Scroll tier, [id] chosen, [stay] ms there, Back, and [wait] ms after the Back's
     *  gesture (1.35 s and 1.84 s, or 0.9 s: times measured on glass). */
    private suspend fun changeAndBack(r: WindowListShellTest.Rig, id: String, stay: Long = 1_350, wait: Long = 1_840) {
        into(r, "animations · scroll")
        r.windowBound("the Scroll tier")
        choose(r, id)
        delay(stay)
        val t0 = r.vt.millis()
        back(r, "animations")
        (wait - (r.vt.millis() - t0)).let { if (it > 0) delay(it) }
    }

    private fun notesSince(r: WindowListShellTest.Rig, n: Int) = r.notes("liststage").drop(n).map { it.take(230) }

    /** Settings left for Main, its list staged for the effect set now, counted and bound on RIGHT. */
    private suspend fun toMain(r: WindowListShellTest.Rig, id: String) {
        while (r.onLoop { r.shell.currentWindowId() } != null) {
            val was = r.onLoop { r.shell.currentWindowId() to r.shell.settingsWindowForTest().title() }
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("back from $was") { r.onLoop { (r.shell.currentWindowId() to r.shell.settingsWindowForTest().title()) != was && r.shell.transitionPhaseForTest() == null } }
        }
        r.until("Main's list bound for $id") { r.onLoop { r.shell.slot0ForTest() == "main" && r.shell.mainBinding.staging?.motion?.effect?.id == id && r.shell.mainBoundForTest().first != null } &&
            r.entriesOn(Arm.RIGHT, 0).size >= 2 }
        r.done("Main for $id")
    }

    private val down = CfwModes.EV_UPROLL
    private val up = CfwModes.EV_DOWNROLL

    private fun noOldWord(what: String, old: String, ns: List<Notch>) {
        println("$what:\n  ${ns.joinToString("\n  ")}")
        assertTrue(ns.any { it.local }, "$what: at least one notch was the glasses' own")
        assertEquals(emptyList(), ns.filter { it.with(old).isNotEmpty() }.map { "$it" }, "$what: no picture of a notch shows the row's word from before the change")
    }

    // ------------------------------------------------------------------ the row that names the effect

    /** The Scroll effect changed to Crush, Back 1.35 s later, and three notches from 1.84 s after the Back on: the `Scroll` row
     *  reads "Crush" at rest, so no picture of a notch may show the earlier word. */
    private suspend fun aChangeThenNotches(stage: Int, stay: Long, wait: Long): List<Notch> {
        val r = rig(stage, "slide")
        try {
            animations(r)
            changeAndBack(r, "crush", stay, wait)
            return listOf(down, up, down).map { read(r, it, 0, "Slide", "Crush") }
        } finally { r.close() }
    }

    @Test
    fun theNotchesAfterAChangeShowTheNewWord_stage6(): Unit = virtualTest { noOldWord("stage 6, Slide to Crush", "Slide", aChangeThenNotches(6, 1_350, 1_840)) }

    @Test
    fun theNotchesAfterAChangeShowTheNewWord_stage7(): Unit = virtualTest { noOldWord("stage 7, Slide to Crush", "Slide", aChangeThenNotches(7, 1_350, 1_840)) }

    /** A second change on the same session: Scramble, a rest, then Crush, the notches from 0.9 s after that Back on. */
    @Test
    fun aSecondChangeShowsTheNewWord_stage7(): Unit = virtualTest {
        val r = rig(7, "slide")
        try {
            animations(r)
            changeAndBack(r, "scramble"); quiet(r)
            changeAndBack(r, "crush", 1_200, 900)
            noOldWord("stage 7, Scramble to Crush", "Scramble", listOf(down, up, down).map { read(r, it, 0, "Scramble", "Crush") })
        } finally { r.close() }
    }

    /** The control: the pace run out before the Back, and a notch as soon as its transition has ended — the list is offered with
     *  the Back's frame, and the row is written before the notch. */
    @Test
    fun aNotchAtTheReturnShowsTheNewWord_stage7(): Unit = virtualTest { noOldWord("stage 7, 6 s on the tier's page, a notch at the return", "Slide", aChangeThenNotches(7, 6_000, 0)) }

    /** From the Back on: a notch as soon as its transition has ended and one every 0.9 s after it, on an ordinary and on a slow link — the
     *  phone draws the first ones, and none shows the earlier word or plays the earlier effect. */
    @Test
    fun aNotchInsideTheFirstSecondAfterTheBackShowsTheNewWord_stage7(): Unit = virtualTest {
        for (ackMs in listOf(0L, 300L)) {
            val r = rig(7, "slide")
            try {
                animations(r)
                if (ackMs > 0) RowPaceShellTest.slowAcks(r, ackMs)
                changeAndBack(r, "depth", 1_350, 0)
                val ns = listOf(down, up, down, up).map { read(r, it, 0, "Slide", "Depth") }
                noOldWord("acks $ackMs ms late, notches from the Back on", "Slide", ns)
                assertTrue(ns.all { !it.local || it.plays == ScrollEffect.DEPTH }, "each notch of the glasses' own plays Depth: $ns")
            } finally { r.close() }
        }
    }

    /** Two checkbox rows of a tier's page switched on in turn, each followed by notches: the motion's last picture is the phone's own rows. */
    @Test
    fun checkboxRowsSwitchedInTurnScrollWithTheirNewValues_stage7(): Unit = virtualTest {
        val r = rig(7, "slide")
        val t = wm.damage.core.motion.Transitions.Tier.entries.first()
        val offered = wm.damage.core.motion.Transitions.offered(t, FEATURES)
        try {
            animations(r)
            toRow(r, 1); into(r, "animations · ${t.title.lowercase()}"); r.windowBound("the tier's page")
            val off = r.onLoop { offered.indices.filter { offered[it].id !in r.shell.settings.effectsOf(t) } }
            val k = off.first { it + 1 in off }
            toRow(r, 2 + k); quiet(r)
            val ns = ArrayList<Notch>()
            for (i in listOf(k, k + 1)) {
                adjust(r, offered[i].label) { offered[i].id in r.shell.settings.effectsOf(t) }
                delay(500)
                ns += read(r, down, 2 + i)                                    // on to the next row, which is switched next
            }
            ns += read(r, up, 2 + k + 1)
            println("${offered[k].label} and ${offered[k + 1].label} switched on:\n  ${ns.joinToString("\n  ")}")
            assertTrue(ns.any { it.local }, "at least one notch was the glasses' own")
            assertTrue(ns.all { !it.local || it.endStands() }, "every motion ends on the phone's rows: ${ns.map { it.local to it.endStands() }}")
        } finally { r.close() }
    }

    /** Two rows of one page changed in turn: the effect, then the length under it, and a notch on. */
    @Test
    fun aSecondRowChangedOnTheSamePageShowsItsNewValue_stage7(): Unit = virtualTest {
        val r = rig(7, "slide")
        try {
            animations(r)
            into(r, "animations · scroll"); quiet(r)
            choose(r, "crush"); delay(800)
            read(r, down, 1)
            adjust(r, "Scroll length 450") { r.shell.settings.scrollLength == 450 }
            delay(500)
            noOldWord("stage 7, the length after the effect", "300 ms (default)", listOf(down, up).map { read(r, it, 1, "300 ms (default)", "450 ms") })
        } finally { r.close() }
    }

    /** The control: the same change with the re-stage's pace run out before the Back. */
    @Test
    fun aChangeWithThePaceRunOutShowsTheNewWord_stage7(): Unit = virtualTest { noOldWord("stage 7, 6 s on the tier's page", "Slide", aChangeThenNotches(7, 6_000, 1_840)) }

    /** The control: a change to a word whose record passes its row's room, in the shell's own face — the list is staged again
     *  whole at the return, and every notch of the glasses' own after it ends on the phone's rows. */
    @Test
    fun aWordPastItsRoomIsStagedWholeAndShown_stage7(): Unit = virtualTest {
        val r = rig(7, "crush", text = ClearSansText)
        try {
            animations(r)
            val n = r.notes("liststage").size
            changeAndBack(r, "scramble", 1_600, 3_200)
            r.windowBound("staged again")
            val ns = listOf(down, up, down).map { read(r, it, 0) }
            println("stage 7, Crush to Scramble in the shell's face:\n  ${ns.joinToString("\n  ")}\n  ${notesSince(r, n).joinToString("\n  ")}")
            assertTrue(notesSince(r, n).any { it.startsWith("dropped") && "passes its room" in it }, "the record passed its room")
            assertTrue(ns.all { it.local && it.endStands() }, "each notch the glasses' own, its last step the phone's rows")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ lists whose rows do not name the effect

    /** The control: Main's list and a window's own list after each change of the effect — the motion's last picture is the phone's
     *  own paint over the whole list, and the pans are the effect's asked. */
    @Test
    fun mainAndAWindowsListEndOnTheirOwnRowsAfterEachChange_stage7(): Unit = virtualTest {
        val win = TextWin()
        val r = rig(7, "slide", listOf(win))
        win.rows = WindowRowsTest.Rows(12, r.ct)
        try {
            r.up()
            for (id in listOf("scramble", "crush", "matrix", "depth", "crush")) {
                r.open("settings"); r.windowBound("Settings")
                r.onLoop { r.shell.services.openWindow("settings", "cat:Animations") }
                arrived(r, "animations"); toRow(r, 0); into(r, "animations · scroll"); r.windowBound("the Scroll tier"); toRow(r, 0)
                choose(r, id)
                toMain(r, id)
                val m = read(r, down, 0, main = true)
                r.open("tw"); r.windowBound("Texty")
                r.until("Texty's pans for $id") { r.onLoop { r.shell.windowListBinding.staging?.motion?.effect?.id == id } }
                r.done("Texty for $id"); r.windowBound("Texty for $id")
                val w = read(r, down, 0)
                println("$id: Main $m moves ${m.moves()}; Texty $w moves ${w.moves()}")
                val crush = id == "crush"
                assertEquals(id to id, m.asked?.id to m.plays?.id, "Main plays $id")
                assertEquals(if (crush) "slide" else id, w.plays?.id, "Texty's list for $id")
                assertTrue(m.local && m.endStands(), "$id on Main: the motion ends on the phone's rows")
                assertTrue(w.local && w.endStands(), "$id on Texty: the motion ends on the phone's rows")
                toMain(r, id)
            }
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ Crush

    /** What a notch plays with Crush chosen, at each ladder stage: on Main one side's rows move while the other's stand, then the
     *  other's (`MOTION.md` §7's two phases); on a window's own list every picture moves both, a Slide. The app's own row says
     *  so, and the `Scroll effect` row of `Animations` names it beside what Main plays; for Flip too, and nothing for Depth. */
    private suspend fun crushAt(stage: Int) {
        val win = TextWin()
        val r = rig(stage, "crush", listOf(win))
        win.rows = WindowRowsTest.Rows(12, r.ct)
        try {
            r.up(); toMain(r, "crush")
            val main = assertNotNull(r.onLoop { r.shell.mainBinding.staging })
            val m = read(r, down, 0, main = true)
            r.open("tw"); r.windowBound("Texty")
            val list = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val w = read(r, down, 0)
            val row = r.onLoop { r.shell.settingsWindowForTest().rowsForTest("Animations", "Scroll").first() }
            val app = r.onLoop { r.shell.settingsApps().first { it.first == "Texty" }.second.first { it.name == Shell.APP_SCROLL_ROW }.current() }
            println("Crush at stage $stage: Main plays ${m.plays} on ${if (main.textRows == null) "pictures" else "text rows"}, T ${main.t} P ${main.periodInForce}, moves ${m.moves()}; " +
                "a window's list plays ${w.plays} on ${if (list.textRows == null) "pictures" else "text rows"}, T ${list.t} P ${list.periodInForce}, moves ${w.moves()}; the row ${row.first} = \"${row.second}\", the app's \"$app\"")
            assertEquals(ScrollEffect.CRUSH to null, m.plays to main.textRows, "stage $stage: Crush itself, from pictures")
            assertEquals(ScrollEffect.SLIDE, w.plays, "stage $stage: Slide on a window's list")
            assertEquals("Crush (apps: Slide)" to "default (plays Slide)", row.second to app, "stage $stage: the two rows' words")
            for ((id, want) in listOf("flip" to "Flip (apps: Depth)", "depth" to "Depth (default)")) {
                r.shell.updateSettings { it.copy(scrollEffect = id) }; r.done(id)
                assertEquals(want, r.onLoop { r.shell.settingsWindowForTest().rowsForTest("Animations", "Scroll").first().second }, "stage $stage")
            }
            assertTrue(Regex("[ab.]*(a+[.=]?b+|b+[.=]?a+)[ab.]*").matches(m.moves()), "stage $stage, Main: one side, then the other: ${m.moves()}")
            assertTrue(m.moves().count { it == 'a' } >= 4 && m.moves().count { it == 'b' } >= 4, "stage $stage, Main: ${m.moves()}")
            assertTrue(w.moves().none { it == 'a' || it == 'b' }, "stage $stage, a window's list: both sides in every picture: ${w.moves()}")
        } finally { r.close() }
    }

    @Test
    fun crushPlaysItselfOnMainAndSlideOnAWindowsList(): Unit = virtualTest { for (stage in 5..7) crushAt(stage) }

    /** Below ladder stage 5 no window's list is bound: the row says what Main plays, as it did. */
    @Test
    fun belowStage5TheRowNamesWhatMainPlaysAlone(): Unit = virtualTest {
        val r = rig(4, "crush")
        try { r.up(); assertEquals("Crush (plays Slide)", r.onLoop { r.shell.settingsWindowForTest().rowsForTest("Animations", "Scroll").first().second }) } finally { r.close() }
    }

    companion object {
        const val FEATURES = 0x13fdff
        /** A re-stage's pace (`ListBinding.RESTAGE_PACE_MS`). */
        const val PACE_MS = 5_000L
        /** A notch is watched this long: a motion of 300 ms and the phone's frames after it. */
        const val WATCH_MS = 900L
    }
}
