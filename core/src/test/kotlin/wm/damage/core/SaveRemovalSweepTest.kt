package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Rule
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListModel
import wm.damage.core.shell.MenuSurface
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellServices
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.SimTransport

/** A save's removal sweep: a window's stored sub-record stays when the window never reported its sub-state. */
class SaveRemovalSweepTest {
    /** The "Open on PC" of every real provider here — a test opens nothing on the PC. */
    @get:Rule val pc = NoPcOpen()

    private suspend fun awaitTrue(what: String, ms: Long = 20_000, cond: () -> Boolean) {
        waitUntil(ms, 25, { "did not converge: $what" }) { cond() }
    }

    // ------------------------------------------------- harness: a tiny window

    private class MenuWindow(id: String) : DamageWindow(id, id.uppercase(), IconKind.FILES) {
        var svc: ShellServices? = null
        var closedCount = 0
        override fun view() = wm.damage.core.shell.WindowView.ListView(ListModel(), { 1 },
            { _: Gray8, _: Int, _: Rect, _: Boolean -> }, { _: Gray8, _: Rect, _: Int -> },
            onCommit = { openMenu("first") })
        fun openMenu(title: String) {
            svc?.openMenu(MenuSurface.Spec(title,
                listOf(MenuSurface.Item("Open"), MenuSurface.Item("Other")),
                onCommit = { }, onClose = { closedCount++ }))
        }
        override fun onRegistered(ctx: ShellServices) { svc = ctx }
        override fun summary() = Summary(id)
        override fun saveState(): JsonObject = buildJsonObject { }
        override fun restoreState(state: JsonObject) {}
        override fun open(target: String): Boolean = true
    }

    private class Rig(tmp: java.nio.file.Path, vararg windows: DamageWindow) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = Persistence(tmp.resolve("state.json"))
        val shell = Shell(FakeText(), SimTransport(GlassFirmwareSim(), scope,
            SimTransport.Timing(instant = true)), store, null, scope)

        init {
            for (w in windows) shell.register(w)
        }
    }

    @Test
    fun removalSweepSkipsKeysTheWindowNeverReported(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-tomb")
        try {
            // a stored sub-record exists for a window whose build reports NO
            // sub-state (an older build, or a failed restore): saving must NOT
            // remove it — "did not load it" is never a removal
            val seed = Persistence(tmp.resolve("state.json"))
            seed.put("window.mw.book.x", buildJsonObject { put("off", 42) })
            seed.save()

            val w = MenuWindow("mw")                              // saveSubState = empty
            val r = Rig(tmp, w)
            r.shell.start()
            awaitTrue("running") { r.shell.isQuiescent() }
            r.shell.stop()                                        // saveAll runs

            val check = Persistence(tmp.resolve("state.json"))
            check.load()
            assertEquals(42, check.get("window.mw.book.x")?.get("off")?.jsonPrimitive?.intOrNull,
                "an unreported sub-record was removed")
            r.scope.cancel()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }
}
