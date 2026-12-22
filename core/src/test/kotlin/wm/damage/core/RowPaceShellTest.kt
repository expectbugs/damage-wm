package wm.damage.core

import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import wm.damage.core.gfx.IconKind
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.WindowView

/**
 * The pace of a bound list's changed rows (`FIRMWARE.md` §6.7 P9, §8.9): a row is written again no sooner than 5 s after its own
 * last write, whatever the others do, by the real shell in the firmware model. Context for the reader: Adam's own glasses on
 * his own firmware fork; the glasses here are the firmware model, nothing contacts a device.
 */
class RowPaceShellTest {
    private class TextWin(val n: Int) : DamageWindow("tw", "Texty", IconKind.FILES) {
        lateinit var rows: WindowRowsTest.Rows
        override fun view(): WindowView = rows.view
        override fun summary() = Summary("texty")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }
    /** A window whose row on Main says [line]. */
    private class MainRow(id: String) : DamageWindow(id, "Row $id", IconKind.FILES) {
        @Volatile var line = "summary of $id"
        override fun view(): WindowView = WindowView.ListView(wm.damage.core.shell.ListModel(), { 0 }, { _, _, _, _ -> }, { _, _, _ -> }, {})
        override fun summary() = Summary(line)
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }
    private fun rig(win: TextWin, effect: String = "slide") = WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = CodeFace(), extra = listOf(win), tweak = { it.copy(scrollEffect = effect) })
        .also { win.rows = WindowRowsTest.Rows(win.n, it.ct, thin = true) }

    /** Three rows of a window's list change at once: written one straight after another, none waiting for another's pace; the same three
     *  changed again go again 5 s after their own writes. */
    @Test
    fun rowsChangedTogetherGoOneAfterAnother_stage6(): Unit = virtualTest {
        val win = TextWin(12)
        val r = rig(win)
        try {
            r.up(); r.open("tw"); r.windowBound("Texty"); delay(6_500); r.done("quiet")
            fun change(k: Int) = r.onLoop { for (i in 0..2) win.rows.details[i] = "$k$i% 0.$k MB/s"; r.shell.services.requestRender(win) }
            val t0 = r.vt.millis()
            change(1); delay(2_000); change(2); delay(6_000)
            val w = writes(r, "liststage", t0)
            println("three rows changed at once, and again 2 s after: $w (ms, row)")
            assertEquals(listOf(0, 1, 2), w.take(3).map { it.second }.sorted(), "each row written")
            assertTrue(w[2].first < 1_500, "one straight after another")
            assertEquals(listOf(0, 1, 2), w.drop(3).map { it.second }.sorted(), "each written again, once")
            for ((at, row) in w.drop(3)) assertTrue(at - w.first { it.second == row }.first in 5_000L..5_600L, "row $row a pace after its own write")
            r.windowBound("offered again"); r.assertOracle("after them")
        } finally { r.close() }
    }

    /** The seven rows on screen, changing every second — each keeps its own pace — and another effect asked meanwhile: its pans wait for every write to
     *  be counted, so no further row goes before them, and they come into force. */
    @Test
    fun rowsThatChangeByThemselvesKeepTheirPaceAndDoNotHoldThePansBack_stage6(): Unit = virtualTest {
        val win = TextWin(12)
        val r = rig(win)
        try {
            r.up(); r.open("tw"); r.windowBound("Texty"); delay(6_500); r.done("quiet")
            var k = 0
            val live = listOf(9, 10, 11, 0, 1, 2, 3)                           // the list wraps: three above the band's row, three below
            suspend fun run(seconds: Int, each: () -> Unit = {}) = repeat(seconds) {
                k++; r.onLoop { for (i in live) win.rows.details[i] = "${(k * 7 + i) % 100}% ${i + 1}.${k % 10} MB/s"; r.shell.services.requestRender(win) }
                delay(1_000); each()
            }
            val t0 = r.vt.millis()
            run(21)
            val w = writes(r, "liststage", t0)
            println("seven live rows: $w")
            for ((row, at) in w.groupBy({ it.second }, { it.first })) {
                assertTrue(at.zipWithNext { a, b -> b - a }.all { it >= 5_000L }, "row $row never sooner than its pace: $at")
                assertTrue(at.size >= 4, "row $row keeps going: $at")
            }
            assertEquals(live.toSet(), w.map { it.second }.toSet())
            // seven writes one after another take longer than the pace here: a row is always due again when the last one is counted
            slowAcks(r, 800)
            r.shell.updateSettings { it.copy(scrollEffect = "depth") }
            var inForceAt = -1
            run(15) { if (inForceAt < 0 && r.onLoop { r.shell.windowListBinding.staging?.plays?.effect?.id } == "depth") inForceAt = k - 21 }
            println("the pans of the effect asked in force after $inForceAt s; the writes ${writes(r, "liststage", t0).filter { it.first > 21_000 }}")
            assertTrue(inForceAt in 0..8, "Depth's pans in force under the live rows ($inForceAt s)")
        } finally { r.close() }
    }

    /** Below ladder stage 5 nothing moves: Main's rows changed together go a pace apart, as one list in all. The scene's messages, their
     *  bytes and times, are printed as one digest, to compare two trees by. */
    @Test
    fun belowStage5MainsRowsGoAPaceApartInAll_stage4(): Unit = virtualTest {
        val sum = MessageDigest.getInstance("SHA-256")
        var n = 0
        val two = listOf(MainRow("m0"), MainRow("m1"))
        val r = WindowListShellTest.Rig(stage = 4, extra = two)
        try {
            r.up()
            r.until("Main offered") { r.onLoop { r.shell.mainBoundForTest().first != null } }
            r.done("Main offered")
            assertTrue(r.onLoop { r.shell.mainBinding.staging?.stage5 } == false)
            val at = r.right.size to r.left.size; val t0 = r.vt.millis()
            r.onLoop { for (m in two) { m.line = "changed ${m.id}"; r.shell.services.requestRender(m) } }
            delay(12_000); r.done("written")
            val w = writes(r, "mainstage", t0)
            assertEquals(2 to 2, w.size to w.map { it.second }.toSet().size, "both written once: $w")
            assertTrue(w[1].first - w[0].first in 5_000L..5_600L, "a pace apart: $w")
            for (img in r.right.drop(at.first) + r.left.drop(at.second)) { sum.update(img); n++ }
            println("stage 4, two rows of Main's: $w; $n images, sha256 ${sum.digest().joinToString("") { "%02x".format(it) }}")
        } finally { r.close() }
    }

    companion object {
        /** Every re-stage the journal's notes of [kind] tell since [t0], each (ms after it, row): a note is written as its write is booked. */
        internal fun writes(r: WindowListShellTest.Rig, kind: String, t0: Long): List<Pair<Long, Int>> = Files.readAllLines(r.journal)
            .filter { "\"ev\":\"note\",\"kind\":\"$kind\"" in it && "re-staged —" in it }
            .map { it.substringAfter("\"t\":").substringBefore(',').toLong() - t0 to it.substringAfter("\"detail\":\"row ").substringBefore(' ').toInt() }.filter { it.first >= 0 }

        /** How late the acknowledgements of [slowAcks] come from now on. */
        internal class Late(@Volatile var ms: Long)
        /** From here every image's acknowledgement reaches the shell [ms] late, in order: a slow link. */
        internal fun slowAcks(r: WindowListShellTest.Rig, ms: Long): Late {
            val by = Late(ms)
            val late = kotlinx.coroutines.channels.Channel<Triple<Long, wm.damage.core.transport.Arm, ByteArray>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
            r.t.onNotify = { a, p -> if (StartRig.sid(p) == wm.damage.core.wire.EvenHubMsg.SID) { late.trySend(Triple(r.vt.millis() + by.ms, a, p)); null } else p }
            r.scope.launch { for ((due, a, p) in late) { val w = due - r.vt.millis(); if (w > 0) delay(w); r.t.deliver(a, p) } }
            return by
        }
    }
}
