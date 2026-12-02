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
import wm.damage.core.transport.rows
import wm.damage.core.wire.CfwModes

/**
 * Build C4 stage K3c (`FIRMWARE.md` §8.9; D46 items 9 and 10): the shell stages Main on text rows where ROWS is in force
 * for it — ladder stage 6 on a bit-12 build, Cached text on, the 256 KiB session with BIND — and on pictures otherwise,
 * the reason said; a change of the condition stages Main again. Context for the reader: Adam's own glasses on his own
 * firmware fork; the glasses here are the firmware model, nothing contacts a device.
 */
class MainTextRowsShellTest {

    private class Row(id: String, name: String, var s: DamageWindow.Summary) : DamageWindow(id, name, IconKind.FILES) {
        override fun view(): WindowView = WindowView.ListView(ListModel(), { 0 }, { _, _, _, _ -> }, { _, _, _ -> }, {})
        override fun summary() = s
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    /** The transport made over a stored ladder record of [stage] and a [kib] KiB last session (`LadderRecord.sessionKib`),
     *  so its first start arms that stage and asks that size, as the phone's does. */
    private class Rig(stage: Int, features: Int, kib: Int = 256) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tmp = Files.createTempDirectory("damage-textrows")
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features }
        val t = StartRig(sim, scope, c1StageFile = tmp.resolve("c1-stage").also { f ->
            Files.writeString(f, wm.damage.core.transport.LadderRecord(stage = stage, sessionKib = kib).encode()) })
        val journal = tmp.resolve("journal.jsonl")
        val shell = Shell(CachedText(FakeText()), t, Persistence(tmp.resolve("state.json")), journal, scope) { Shell.LocalClock(12, 0, "12:00", "PM") }
        val rows = (0 until 7).map { Row("w$it", "Win $it", DamageWindow.Summary("summary $it", detail = "detail of $it", progress = if (it == 3) 0.25 else null)) }

        init { for (r in rows) shell.register(r) }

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
            r.until("Main's list offered") { r.staged().second }
            val ms = assertNotNull(r.staged().first)
            val tr = assertNotNull(ms.textRows, "on text rows: ${ms.rowsRefused}; mainstage ${r.notes("mainstage").takeLast(4)}")
            assertEquals(CfwModes.mainRegion(r.t.state.value.cacheSize, true).first, tr.at, "first in Main's region")
            assertTrue(r.notes("mainstage").any { it.startsWith("staged") && "text rows ${tr.bytes.size} B first at" in it }, "the staged note says so: ${r.notes("mainstage")}")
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
            r.until("Main's list offered") { r.staged().second }
            assertNull(r.staged().first!!.textRows, "on pictures at 160 KiB")
            assertEquals(1, r.notes("mainstage").count { it.startsWith("on pictures, not text rows — this session's cache is 160 KiB") },
                "said once: ${r.notes("mainstage")}")
        } finally { r.close() }
        val s5 = Rig(5, 0x1dff)
        try {
            s5.up("on")
            s5.until("Main's list offered") { s5.staged().second }
            assertNull(s5.staged().first!!.textRows, "stage 5: on pictures")
            assertTrue(s5.notes("mainstage").none { "text rows" in it }, "stage 5 says nothing of text rows: ${s5.notes("mainstage")}")
        } finally { s5.close() }
    }
}
