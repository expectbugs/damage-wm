package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import wm.damage.core.comp.CachedText
import wm.damage.core.gfx.IconKind
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListModel
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm
import wm.damage.core.transport.rows
import wm.damage.core.wire.CfwModes

/**
 * Build C4 stage K3c (`FIRMWARE.md` §8.9; D46 items 9 and 10): the shell stages Main on text rows where ROWS is in force
 * for it — ladder stage 6 on a bit-12 build, Cached text on, the 256 KiB session with BIND — and on pictures otherwise,
 * the reason said; the condition is part of the key a staging is painted for. With Cached text off Main is not staged at
 * all, at any stage (`Shell.ledgerReadable`: no reading of the cache count). C4 K3F (D85): a changed row is re-staged in
 * place, its records written with no entry live. Context for the reader: Adam's own glasses on his own
 * firmware fork; the glasses here are the firmware model, nothing contacts a device.
 */
class MainTextRowsShellTest {

    private class Row(id: String, name: String, var s: DamageWindow.Summary) : DamageWindow(id, name, IconKind.FILES) {
        /** Called at each reading of the summary (on the loop while a staging's rows are painted). */
        @Volatile var read: () -> Unit = {}
        override fun view(): WindowView = WindowView.ListView(ListModel(), { 0 }, { _, _, _, _ -> }, { _, _, _ -> }, {})
        override fun summary() = s.also { read() }
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    /** The transport made over a stored ladder record of [stage] and a [kib] KiB last session (`LadderRecord.sessionKib`),
     *  so its first start arms that stage and asks that size, as the phone's does. */
    private class Rig(stage: Int, features: Int, kib: Int = 256,
                      /** C4 K3G: the face, and the windows Main lists (null: seven with short words). */
                      text: wm.damage.core.text.TextRasterizer = FakeText(), val sample: List<wm.damage.core.shell.MainLocalCheck.SampleRow>? = null) {
        /** [StartRig] with the session's stage-6 state in the test's hand. */
        class T(sim: GlassFirmwareSim, scope: CoroutineScope, f: java.nio.file.Path) : StartRig(sim, scope, c1StageFile = f) {
            fun rowsStage(on: Boolean) = updateState { it.copy(rowsStage = on) }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tmp = Files.createTempDirectory("damage-textrows")
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features }
        val t = T(sim, scope, tmp.resolve("c1-stage").also { f ->
            Files.writeString(f, wm.damage.core.transport.LadderRecord(stage = stage, sessionKib = kib).encode()) })
        val journal = tmp.resolve("journal.jsonl")
        val shell = Shell(CachedText(text), t, Persistence(tmp.resolve("state.json")), journal, scope) { Shell.LocalClock(12, 0, "12:00", "PM") }
        val rows = (0 until 7).map { Row("w$it", "Win $it", DamageWindow.Summary("summary $it", detail = "detail of $it", progress = if (it == 3) 0.25 else null)) }

        init { for (r in sample ?: rows) shell.register(r) }

        fun notes(kind: String): List<String> = if (!Files.exists(journal)) emptyList() else Files.readAllLines(journal)
            .filter { "\"ev\":\"note\",\"kind\":\"$kind\"" in it }.map { it.substringAfter("\"detail\":\"").substringBefore("\"") }

        suspend fun until(what: String, maxMs: Long = 30_000, cond: () -> Boolean) =
            waitUntil(maxMs, 5, { "$what — mainstage ${notes("mainstage").takeLast(6)}; stage ${notes("stage").takeLast(4)}; ${shell.quiescenceReport()}" }, cond)

        suspend fun settle(what: String) = until("$what: settled") { shell.isQuiescent() }

        suspend fun up(cached: String) {
            shell.start(); settle("start")
            shell.updateSettings { it.copy(heightMode = 352, cachedText = cached) }
            if (cached == "on") until("the atlas goes live") { shell.cachedTextActive && shell.cachedFontsLive.isNotEmpty() }
            settle("cached text $cached")
        }

        /** On the loop: Main's staging, and whether its list is offered. */
        fun staged(): Pair<wm.damage.core.shell.ListStaging?, Boolean> = onLoop { shell.mainBinding.staging to (shell.mainBoundForTest().first != null) }

        /** The staging of the evaluation that found Main's list offered (C4 K3F, reader b's finding 19: one evaluation decides). */
        suspend fun offered(what: String): wm.damage.core.shell.ListStaging {
            var ms: wm.damage.core.shell.ListStaging? = null
            until(what) { staged().let { (s, on) -> if (on) ms = s; on } }
            return assertNotNull(ms, what)
        }

        fun <T> onLoop(block: () -> T): T {
            val out = java.util.concurrent.CompletableFuture<T>()
            shell.services.runOnShell { out.complete(block()) }
            return out.get(10, java.util.concurrent.TimeUnit.SECONDS)
        }

        fun close() { scope.cancel(); tmp.toFile().deleteRecursively() }
    }

    /**
     * Stage 6 on a bit-12 build, Cached text on, 256 KiB with BIND: Main is staged on text rows — the text-row part first
     * in Main's region, said in the "staged" note — and offered once counted; no "on pictures" line.
     */
    @Test
    fun atStageSixMainIsStagedOnTextRowsAndOffered_K3c(): Unit = runBlocking {
        val r = Rig(6, 0x1dff)
        try {
            r.up("on")
            assertTrue(r.t.state.value.rows, "ROWS in force at stage 6 on a bit-12 build: ${r.t.state.value}")
            assertEquals(256 * 1024, r.t.state.value.cacheSize, "a 256 KiB session from the stored record")
            val ms = r.offered("Main's list offered")
            val tr = assertNotNull(ms.textRows, "on text rows: ${ms.rowsRefused}; mainstage ${r.notes("mainstage").takeLast(4)}")
            assertEquals(CfwModes.mainRegion(r.t.state.value.cacheSize, true).first, tr.at, "first in Main's region")
            assertTrue(r.notes("mainstage").any { it.startsWith("staged") && "text rows ${tr.bytes.size} B first at" in it }, "the staged note says so: ${r.notes("mainstage")}")
            // C4 K4a: the text-row staging's own words — no strip, no band picture, and no clause that is 0 at every staging
            assertTrue(r.notes("mainstage").filter { it.startsWith("staged") }.none { "strip" in it || "at that size" in it || "band slot" in it }, "nothing of a picture staging: ${r.notes("mainstage")}")
            assertTrue(r.notes("mainstage").none { it.startsWith("on pictures") }, "no pictures line: ${r.notes("mainstage")}")
        } finally { r.close() }
    }

    /**
     * D46 item 9: at stage 6 on a 160 KiB session Main stays on pictures, offered as at stage 5, and the reason is said
     * once. At stage 5 on 256 KiB nothing of text rows is said and Main is on pictures.
     */
    @Test
    fun belowTheConditionMainIsOnPicturesAndTheReasonIsSaidOnce_K3c(): Unit = runBlocking {
        val r = Rig(6, 0x1dff, kib = 160)
        try {
            r.up("on")
            assertEquals(160 * 1024, r.t.state.value.cacheSize, "a 160 KiB session from the stored record")
            assertNull(r.offered("Main's list offered").textRows, "on pictures at 160 KiB")
            assertEquals(1, r.notes("mainstage").count { it.startsWith("on pictures, not text rows — this session's cache is 160 KiB") },
                "said once: ${r.notes("mainstage")}")
        } finally { r.close() }
        val s5 = Rig(5, 0x1dff)
        try {
            s5.up("on")
            assertNull(s5.offered("Main's list offered").textRows, "stage 5: on pictures")
            assertTrue(s5.notes("mainstage").none { "text rows" in it }, "stage 5 says nothing of text rows: ${s5.notes("mainstage")}")
        } finally { s5.close() }
    }

    /**
     * C4 K3G: what the shell does where Main's staging does not fit its region — the windows' real words in Main's own face
     * at 352 on a 160 KiB session, at stage 5 and at stage 6 (text rows need 256 KiB): it says so once and leaves the list
     * unbound; the loop lives, a notch is drawn by the phone; with short words Main is staged and offered.
     */
    @Test
    fun aStagingTheSmallCacheCannotHoldIsSaidAndTheListStaysUnbound_K3G(): Unit = runBlocking {
        for (stage in listOf(5, 6)) {
            val sample = wm.damage.core.shell.MainLocalCheck.sampleRows().dropLast(1)          // the shell's own Settings is the eighth
            val r = Rig(stage, 0x1dff, kib = 160, text = ClearSansText, sample = sample)
            try {
                r.up("on")
                assertEquals(160 * 1024, r.t.state.value.cacheSize, "a 160 KiB session from the stored record")
                r.until("stage $stage: the refusal said") { r.notes("mainstage").any { it.startsWith("Main's rows cannot be staged") } }
                r.settle("stage $stage: refused")
                assertEquals(1, r.notes("mainstage").count { it.startsWith("Main's rows cannot be staged: Main's staging ends at") && "past its region's end 163840" in it && "the list stays unbound" in it },
                    "stage $stage: said once: ${r.notes("mainstage")}")
                assertEquals(null to false, r.staged(), "stage $stage: nothing staged, nothing offered")
                val c0 = r.onLoop { r.shell.focusedRowForTest() }
                r.t.ringStockForTest(wm.damage.core.wire.EvenHubMsg.EV_SCROLL_BOTTOM)
                r.until("stage $stage: the phone draws the notch") { r.onLoop { r.shell.focusedRowForTest() } != c0 }
                r.settle("stage $stage: after the notch")
                for (w in sample) { w.s = DamageWindow.Summary("s", detail = "d"); r.shell.services.requestRender(w) }
                assertNull(r.offered("stage $stage: offered with short words").textRows, "on pictures at 160 KiB")
            } finally { r.close() }
        }
    }

    /**
     * Cached text off at stage 6: Main is not staged — the cache count cannot be read without it — and the reason is said
     * once, with no line of text rows; turned on, Main is staged on text rows and offered. (The pin K3c dropped after run
     * e4 asked for Main on PICTURES with Cached text off: no rig shows that, the shell stages nothing then.)
     */
    @Test
    fun cachedTextOffStagesNothingSaidOnceAndOnStagesMainOnTextRows_K3F(): Unit = runBlocking {
        val r = Rig(6, 0x1dff)
        try {
            r.up("off")
            r.until("the reason said") { r.notes("mainstage").any { it.startsWith("not staged — the cache count cannot be read here") } }
            r.settle("cached text off")
            assertEquals(null to false, r.staged(), "nothing staged, nothing offered: ${r.notes("mainstage")}")
            assertEquals(1, r.notes("mainstage").count { it.startsWith("not staged — the cache count cannot be read here") }, "said once: ${r.notes("mainstage")}")
            assertTrue(r.notes("mainstage").none { "text rows" in it }, "no line of text rows: ${r.notes("mainstage")}")
            r.shell.updateSettings { it.copy(cachedText = "on") }
            assertNotNull(r.offered("offered with Cached text on").textRows, "on text rows: ${r.notes("mainstage").takeLast(4)}")
        } finally { r.close() }
    }

    /**
     * The " rows" part of the key a staging is painted for: text rows come into force while Main's rows are being painted
     * without their paint recorded (here at the fourth row, on the loop) — the paint starts again for the new key, and Main
     * goes on text rows. Continued, its first rows would hold no recorded paint and the list would keep pictures.
     */
    @Test
    fun rowsComingIntoForceMidPaintStartThePaintAgain_K3F(): Unit = runBlocking {
        val r = Rig(5, 0x1dff)
        val at = java.util.concurrent.atomic.AtomicInteger(-1)
        try {
            r.up("on")
            val first = r.offered("Main's list offered at stage 5")
            assertNull(first.textRows, "stage 5: on pictures")
            // the atlas holds what the rows draw now: the next paint is laid out as it ends, not made again for the atlas
            for (w in r.rows) w.read = { if (at.get() < 0) r.shell.mainPaintForTest()?.let { (next, _, _) -> if (next in 3..6) { at.set(next); r.t.rowsStage(true) } } }
            r.shell.updateSettings { it.copy(heightMode = 416) }
            r.until("the condition changed inside a paint") { at.get() >= 0 }
            var ms: wm.damage.core.shell.ListStaging? = null
            r.until("staged again and offered") { r.staged().let { (s, on) -> (on && s !== first).also { if (it) ms = s } } }
            assertTrue(at.get() in 3..6, "the condition changed inside a paint (at row $at)")
            assertNotNull(ms!!.textRows, "painted again for text rows: ${ms!!.rowsRefused}; ${r.notes("mainstage").takeLast(4)}")
        } finally { r.close() }
    }

    /**
     * C4 K3F (D85 1; b 9): through the shell at stage 6, the row of a playing track — "—" in its line — changes: re-staged in
     * place (the note "row 3 re-staged"), nothing dropped, the mark kept, the list offered again.
     */
    @Test
    fun aRowsSummaryChangesInPlaceThroughTheShell_K3F(): Unit = runBlocking {
        val r = Rig(6, 0x1dff)
        try {
            val playing = DamageWindow.Summary("playing · Night Drive — Low Tide", detail = "Harbour Lights · q 3/12 · shuffle", more = true, progress = 0.62)
            r.rows[3].s = playing
            r.up("on")
            val ms = r.offered("Main's list offered")
            assertEquals(emptyList(), assertNotNull(ms.textRows, "on text rows: ${ms.rowsRefused}").asPixels, "every row text")
            val mark = r.onLoop { r.shell.mainBoundForTest().first!!.mark }
            var n = 0
            // a block lit; a title in letters no row has drawn, one of them past ASCII (the atlas gains them before the row is
            // painted again, the face block does not: the é is a PIECE); a block again
            val fox = playing.copy(progress = 0.0, line = "playing · Café Jazz — Velvet Fox and Their Somewhat Longer Name", detail = "Zephyr · q 10/12 · shuffle")
            val pieces = { ms.textRows!!.recs[3].items.count { it is wm.damage.core.motion.Motion.Piece } }
            val one = r.onLoop { pieces() }
            for (s in listOf(playing.copy(progress = 0.80), fox, fox.copy(progress = 0.25))) {
                r.rows[3].s = s
                r.shell.services.requestRender(r.rows[3])
                n++
                r.until("row 3 re-staged $n") { r.notes("mainstage").count { it.startsWith("row 3 re-staged") } == n || r.notes("mainstage").any { it.startsWith("dropped") } }
                assertTrue(r.notes("mainstage").none { it.startsWith("dropped") }, "nothing dropped: ${r.notes("mainstage").takeLast(4)}")
                val again = r.offered("offered again after $n")
                assertTrue(again === ms, "the same staging")
                assertEquals(one + if ("Café" in s.line) 1 else 0, r.onLoop { pieces() }, "after $n: the dash a PIECE, the é one, every other letter a RUN's code")
            }
            assertEquals(mark, r.onLoop { r.shell.mainBoundForTest().first!!.mark }, "the mark kept")
            assertEquals(1, r.notes("mainstage").count { it.startsWith("staged —") }, "one staging in all: ${r.notes("mainstage")}")
            println("K3F shell: ${r.notes("mainstage").filter { it.startsWith("row 3") }.joinToString("\n")}")
            r.settle("after the re-stages")
            assertEquals(0, r.shell.divergencesReported, "no divergence")
        } finally { r.close() }
    }

    /**
     * C4 K3F (D85 2, reader a's finding 2): a change of a row's detail alone — its row form as it was — writes its band's
     * text-row record (C4 K4a: that one alone) only while no entry is live on either lens, whatever the pieces: both records' bytes on the glasses are compared
     * before every packet, and a notch fired there, while a piece is under way, matches no entry (the phone draws that one).
     */
    @Test
    fun aDetailAloneIsWrittenOnlyWithNoEntryLive_K3F(): Unit = runBlocking {
        val r = Rig(6, 0x1dff)
        try {
            r.up("on")
            val ms = r.offered("Main's list offered")
            val tr = assertNotNull(ms.textRows, "on text rows: ${ms.rowsRefused}")
            val rooms = listOf(3, ms.rows + 3).map { tr.recAt[it] until tr.recAt[it] + tr.recRoom[it] }
            fun held(arm: Arm) = (if (arm == Arm.LEFT) r.sim.left else r.sim.right).textureCache?.let { c -> rooms.map { c.copyOfRange(it.first, it.last + 1).toList() } }
            fun live(arm: Arm) = r.sim.bindForTest(arm).let { b -> b.live && b.entries.any { it != null } }
            val was = HashMap(Arm.entries.associateWith { held(it) })
            val changes = java.util.concurrent.CopyOnWriteArrayList<String>()
            val wrong = java.util.concurrent.CopyOnWriteArrayList<String>()
            fun look(): Unit = synchronized(r.sim) {
                for (arm in Arm.entries) {
                    val now = held(arm)
                    if (now == was[arm]) continue
                    was[arm] = now
                    changes += "$arm"
                    if (live(arm)) wrong += "$arm: a record's bytes changed with an entry live"
                    val seq = r.sim.bindForTest(arm).seq
                    r.sim.conformanceInput(arm, CfwModes.DEV_RING, CfwModes.EV_UPROLL.toLong(), 0, System.currentTimeMillis())
                    if (r.sim.bindForTest(arm).seq != seq) wrong += "$arm: a notch fired while the records were being written matched an entry"
                }
            }
            r.t.onWrite = { _, p -> look(); p }
            r.rows[3].s = r.rows[3].s.copy(detail = "detail of")          // the band form shows the detail; the row form does not
            r.shell.services.requestRender(r.rows[3])
            r.until("row 3 re-staged") { r.notes("mainstage").any { it.startsWith("row 3 re-staged") } }
            r.offered("offered again")
            r.settle("after the re-stage")
            r.t.onWrite = null
            look()
            assertTrue(changes.size >= 2, "both lenses' records changed: $changes")
            assertTrue(r.notes("mainstage").first { it.startsWith("row 3 re-staged") }.let { "Main's band row 3's text-row record" in it && "Main row 3's text-row record" !in it },
                "the band's record alone: ${r.notes("mainstage").takeLast(4)}")
            assertEquals(emptyList<String>(), wrong.toList(), "the records written with no entry live")
            assertTrue(r.notes("mainstage").any { it.startsWith("withdrawn — row 3 changed: its text-row records go") }, "said: ${r.notes("mainstage").takeLast(5)}")
            assertTrue(r.notes("mainstage").none { it.startsWith("dropped") }, "nothing dropped: ${r.notes("mainstage").takeLast(4)}")
        } finally { r.close() }
    }
}
