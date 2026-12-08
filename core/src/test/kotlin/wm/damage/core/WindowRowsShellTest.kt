package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import wm.damage.core.gfx.IconKind
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowView
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes

/**
 * Build C4 stage K4b (`FIRMWARE.md` §8.9 "A window's list on text rows"): a window's list on text rows by the real shell at
 * ladder stage 6, end to end in the firmware model ([WindowListShellTest]'s rig on a bit-12 build). Context for the reader:
 * Adam's own glasses on his own firmware fork; nothing here contacts a device.
 */
class WindowRowsShellTest {
    private val lists = WindowListShellTest()

    /** A window that draws [WindowRowsTest.Rows] (text, marks, a band line past its bottom) through the shell's cached text. */
    private class TextWin(val n: Int) : DamageWindow("tw", "Texty", IconKind.FILES) {
        lateinit var rows: WindowRowsTest.Rows
        override fun view(): WindowView = rows.view
        override fun summary() = Summary("texty")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    private fun rig(win: TextWin, stage: Int = 6, tweak: (ShellSettings) -> ShellSettings = { it }) =
        WindowListShellTest.Rig(stage = stage, features = 0x1dff, text = CodeFace(), extra = listOf(win), tweak = tweak).also { r -> win.rows = WindowRowsTest.Rows(win.n, r.ct) }

    /** K4b item 2: at stage 6 the list in front is staged on text rows, bound as list 1 in slot 0, and a notch down, up and
     *  across the wrap is local, its END the window's own paint (belief equals both lenses with no held band flush); Main's
     *  staging stands; another list in front is staged beside it, and the list that left says nothing (K4c). */
    @Test
    fun aWindowsListIsStagedOnTextRowsAndItsNotchesAreLocal_K4b(): Unit = runBlocking {
        val win = TextWin(12)
        val r = rig(win)
        try {
            r.up()
            val main = assertNotNull(r.onLoop { r.shell.mainBinding.staging })
            r.open("tw")
            r.windowBound("Texty")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val note = r.notes("liststage").last { it.startsWith("staged") }
            assertNotNull(ms.textRows, "on text rows: $note")
            assertTrue("12 rows on text rows" in note && "its own face block" in note && "as pixels" !in note, note)
            // C4 K4dF: the rig's band form draws one line its bottom cuts, on purpose ([WindowRowsTest.Rows.cuts]), in each of the 12 rows
            assertTrue(", 24 records, 12 cut line(s))" in note, "the count of cut lines, for his journal: $note")
            assertTrue(ms.ring && ms.start >= main.end, "a ring list, above Main's staging: ${main.end} <= ${ms.start}")
            for (a in Arm.entries) assertEquals(listOf(3, 4, 5), r.entriesOn(a, 1), "$a holds entries 3–5")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch down")
            lists.notch(r, CfwModes.EV_DOWNROLL, "a notch up")
            lists.notch(r, CfwModes.EV_DOWNROLL, "a notch up across the wrap")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch down across the wrap")
            assertTrue(r.onLoop { r.shell.mainBinding.staging } === main, "Main's staging untouched")
            r.open("settings"); r.windowBound("Settings")
            val s2 = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertTrue(s2 !== ms && s2.textRows != null, "Settings' list, on text rows too: ${r.notes("liststage").last { it.startsWith("staged") }}")
            lists.notch(r, CfwModes.EV_UPROLL, "a notch on Settings")
        } finally { r.close() }
    }

    /** K4b item 4: a changed row — digits, then a new title — is written in place: the entries cleared, the row's records alone
     *  written, the entries SET again; the staging and its mark kept, and the notches after it draw the new paint. A change
     *  under the band alone is found by the compose compare. */
    @Test
    fun aChangedRowIsWrittenInPlaceByTheShell_K4b(): Unit = runBlocking {
        val win = TextWin(12)
        val r = rig(win)
        win.rows.lens[0] = "lens 12"
        try {
            r.up(); r.open("tw"); r.windowBound("Texty")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertNotNull(ms.textRows)
            val mark = r.list().mark
            suspend fun change(what: String, row: Int, edit: (WindowRowsTest.Rows) -> Unit) {
                val (n0, b0) = r.onLoop { r.shell.windowListBinding.restageCount to r.shell.windowListBinding.restagedBytes }
                val at = r.right.size
                r.onLoop { edit(win.rows); r.shell.services.requestRender(win) }
                r.until("$what: re-staged", 20_000) { r.onLoop { r.shell.windowListBinding.restageCount } == n0 + 1 }
                r.windowBound("$what: offered again")
                val bytes = r.onLoop { r.shell.windowListBinding.restagedBytes } - b0
                val imgs = r.right.drop(at)
                val clearAt = imgs.indexOfFirst { img -> r.subs(img).any { r.isClearOf(it, 3) } }
                val writes = imgs.indices.filter { it > clearAt && r.cacheWrite(imgs[it]) }     // the atlas's own extension for new letters goes before
                val setAt = imgs.indexOfLast { img -> r.subs(img).any { r.isSetOf(it, 1) } }
                assertTrue(clearAt >= 0 && writes.isNotEmpty() && clearAt < writes.first() && setAt > writes.last(), "$what: the CLEARs at $clearAt, the writes at $writes, the SETs at $setAt")
                assertTrue(r.notes("liststage").any { it.startsWith("row $row re-staged") && "text-row record" in it } && bytes < 700, "$what: $bytes B: ${r.notes("liststage").takeLast(3)}")
                assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms && r.list().mark == mark, "$what: the staging and its mark kept")
                println("K4b in place, $what: $bytes B of records, ${imgs.size} images, ${imgs.sumOf { it.size }} B to RIGHT")
            }
            change("digits beside the band", 1) { it.details[1] = "98% 0.7 MB/s" }
            change("a title beside the band", 11) { it.titles[11] = "Jazz & Quiet Wives" }
            change("digits under the band", 0) { it.details[0] = "55% 4.4 MB/s" }
            change("a line the band form alone draws, under the band", 0) { it.lens[0] = "lens 57" }
            lists.notch(r, CfwModes.EV_UPROLL, "onto the first changed row")
            lists.notch(r, CfwModes.EV_DOWNROLL, "back"); lists.notch(r, CfwModes.EV_DOWNROLL, "onto the second, across the wrap")
        } finally { r.close() }
    }

    /** K4b item 4: a row past its record's room stages the list whole, once while it stays in front; the next such row keeps its
     *  staged record, said once, and the phone paints it after the notch. */
    @Test
    fun aRowPastItsRoomStagesTheListWholeOnce_K4b(): Unit = runBlocking {
        val win = TextWin(12)
        val r = rig(win)
        try {
            r.up(); r.open("tw"); r.windowBound("Texty")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertNotNull(ms.textRows)
            val far = "Группа крови на рукаве — Кино"
            r.onLoop { win.rows.titles[1] = far; r.shell.services.requestRender(win) }
            r.until("staged whole", 30_000) { r.onLoop { r.shell.windowListBinding.staging }.let { it != null && it !== ms } }
            r.windowBound("again")
            assertTrue(r.notes("liststage").any { it.startsWith("dropped") && "passes its room" in it && "the window's list is staged again whole" in it }, "${r.notes("liststage").takeLast(4)}")
            val ms2 = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            r.onLoop { win.rows.titles[11] = "я".repeat(40); r.shell.services.requestRender(win) }
            r.until("kept, said", 20_000) { r.notes("liststage").any { it.startsWith("row 11 keeps its staged record") } }
            r.done("after the kept row"); r.windowBound("still bound")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms2, "the staging stands: ${r.notes("liststage").takeLast(4)}")
            lists.notch(r, CfwModes.EV_DOWNROLL, "onto the kept row, across the wrap", paints = true)
            assertEquals(1, r.notes("liststage").count { it.startsWith("row 11 keeps its staged record") }, "said once")
            // (the row `K4b-a-kept-row-owed`): the kept row's round ends — a later row's change is written in place, never held
            // behind the kept row painted again at every pump
            val n0 = r.onLoop { r.shell.windowListBinding.restageCount }
            r.onLoop { win.rows.details[3] = "98% 0.7 MB/s"; r.shell.services.requestRender(win) }
            r.until("row 3 re-staged after the kept row", 20_000) { r.onLoop { r.shell.windowListBinding.restageCount } == n0 + 1 }
            r.windowBound("offered again after row 3")
        } finally { r.close() }
    }

    /** K4b item 2 (D103 item 7), K4d (D134 item 1): Scramble and Matrix on a window's list at stage 6, by the app's own row, the
     *  pans re-made alone; what text rows do not play plays Slide or Depth, said. At stage 5 the row and the strip form are as today. */
    @Test
    fun anAppsScrollEffectOffersScrambleOnTextRows_K4b(): Unit = runBlocking {
        val win = TextWin(12)
        val r = rig(win)
        try {
            r.up()
            val row = r.onLoop { r.shell.settingsApps().first { it.first == "Texty" }.second }.first { it.name == Shell.APP_SCROLL_ROW }
            assertEquals(listOf("default", "None", "Depth", "Slide", "Fall", "Scramble", "Matrix"), r.onLoop { row.options() })
            r.open("tw"); r.windowBound("Texty")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertNotNull(ms.textRows)
            suspend fun plays(asked: ScrollEffect, plays: ScrollEffect, act: () -> Unit) {
                r.onLoop { act() }
                r.until("${asked.word}: pans switched") { r.onLoop { ms.motion?.effect == asked } }
                r.done(asked.word); r.windowBound(asked.word)
                assertEquals(asked to plays, r.onLoop { ms.motion?.effect to ms.plays.effect })
                assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "${asked.word}: the staging kept")
                lists.notch(r, CfwModes.EV_UPROLL, "${asked.word}: a notch")
            }
            plays(ScrollEffect.SCRAMBLE, ScrollEffect.SCRAMBLE) { row.apply("Scramble") }
            assertEquals("Scramble", r.onLoop { row.current() })
            val at = r.right.size
            val b0 = r.onLoop { r.shell.windowListBinding.reprogramBytes }
            plays(ScrollEffect.MATRIX, ScrollEffect.MATRIX) { row.apply("Matrix") }
            assertEquals("Matrix", r.onLoop { row.current() })
            val imgs = r.right.drop(at)
            println("K4d a change to Matrix by the app's row, and one notch: the pans ${r.onLoop { r.shell.windowListBinding.reprogramBytes } - b0} B; ${imgs.size} image(s) to RIGHT, ${imgs.sumOf { it.size }} B, " +
                "${imgs.count { r.cacheWrite(it) }} of them cache writes")
            r.shell.updateSettings { it.copy(scrollEffect = "crush") }
            plays(ScrollEffect.CRUSH, ScrollEffect.SLIDE) { row.apply("default") }
            assertEquals("default (plays Slide)", r.onLoop { row.current() })
            assertTrue(r.notes("liststage").any { it.startsWith("Scroll effect Crush plays Slide") }, "${r.notes("liststage").takeLast(3)}")
        } finally { r.close() }
        val win5 = TextWin(12)
        val r5 = rig(win5, stage = 5)
        try {
            r5.up()
            assertEquals(listOf("default", "None", "Depth", "Slide", "Fall"), r5.onLoop { r5.shell.settingsApps().first { it.first == "Texty" }.second.first { it.name == Shell.APP_SCROLL_ROW }.options() })
            r5.open("tw"); r5.windowBound("Texty")
            assertTrue(r5.onLoop { r5.shell.windowListBinding.staging!!.textRows == null && r5.shell.windowListBinding.staging!!.strip.encoded.isNotEmpty() }, "the strip form at stage 5")
        } finally { r5.close() }
    }
}
