package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import wm.damage.core.gfx.IconKind
import wm.damage.core.gfx.Level
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.Draw
import wm.damage.core.shell.ListModel
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.SimTransport
import wm.damage.core.wire.EvenHubMsg

/** The shell's loop keeps running after an Error out of a handler. */
class ShellLoopErrorTest {
    /** A list window drawn the way every list in the shell draws: the row's
     *  text at +5 in the 18 px row face, the lens's name at +8 in its bold
     *  and the second line below its MEASURED ink. */
    private class RowsWindow(base: TextRasterizer) : DamageWindow("rows", "Rows", IconKind.FILES) {
        private val tx = styledText(base)
        private val model = ListModel()
        private val f = FontSpec(Face.SYSTEM, 18)
        private val fB = FontSpec(Face.SYSTEM, 18, bold = true)
        fun ink(spec: FontSpec) = tx.metrics(spec).let { it.ascent + it.descent }
        override fun view(): WindowView = WindowView.ListView(model, { 12 },
            paintRow = { g, i, r, _ -> tx.draw(g, r.x + 40, r.y + 5, "Row $i", f, Level.BODY) },
            paintLens = { g, r, i ->
                tx.draw(g, r.x + 44, r.y + 8, "Row $i", fB, Level.HEAD)
                tx.draw(g, r.x + 44, Draw.lineBelow(tx, fB, r.y + 8, r.y + 34), "detail", f, Level.BODY)
            },
            onCommit = {})
        override fun title() = "rows"
        override fun summary() = Summary("12 rows")
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
    }

    private suspend fun settle(shell: Shell, what: String) {
        waitUntil(20_000, 10, { "the shell did not settle: $what" }) { shell.isQuiescent() }
    }

    private suspend fun await(what: String, cond: () -> Boolean) {
        waitUntil(20_000, 20, { "did not converge: $what" }) { cond() }
    }

    /**
     * §29 #6 (the live walk) — the shell loop caught Exceptions only. An Error
     * out of a handler (a NoClassDefFoundError, when the jar under a running
     * instance was rewritten in place) ended the loop: the display froze on
     * its last frame while the transport kept the lease renewed and the
     * status still read "running". The loop now survives an Error, loudly.
     */
    @Test
    fun theShellLoopSurvivesAnErrorInAHandler(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("r29-loop")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
            val shell = Shell(FakeText(), transport, Persistence(tmp.resolve("state.json")), null, scope)
            shell.register(RowsWindow(FakeText()))
            shell.start()
            settle(shell, "boot")
            shell.services.runOnShell { throw NoClassDefFoundError("a class the rewritten jar no longer holds") }
            // the loop is still there to take the next gesture
            shell.postGesture(EvenHubMsg.EV_CLICK)
            await("the loop still serves input after the Error") { shell.currentWindowId() == "rows" }
            settle(shell, "after the error")
            // since §69 an error is a notice with its whole text, and the cell says `fault`
            assertEquals("fault", shell.statusLine, "the cell says a fault episode is open")
            assertTrue(shell.notifications.current?.body?.contains("a class the rewritten jar no longer holds") == true,
                "the notice says it (was ${shell.notifications.current})")
            shell.stop()
        } finally {
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }
}
