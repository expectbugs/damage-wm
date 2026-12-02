package wm.damage.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.BodyText
import wm.damage.core.shell.ConfirmSpec
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.MenuSurface
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellServices
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Faces
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.SimTransport
import wm.damage.core.windows.tmux.TmuxWindow

/**
 * POP P4a: the one confirm on the REAL rasterizer, in every face, Font size and Font style Global offers (each through a real
 * [Shell]'s own chrome text) at the four heights, with the confirms the windows really open — Tmux's today: a kill and its
 * second step, a typed line short and long, a rename. The box is inside the content, no ink leaves it, its title and rows fit,
 * and the cursor's walk draws every line of the body whole.
 *
 * Nothing leaves the test: each shell is built over the firmware model and never started, Tmux is over the scripted provider
 * (no tmux, no socket, no process), and no confirm's act is run.
 */
class ConfirmBoxTest {

    /** The text as the shell draws it, every string drawn kept: a line cut to fit is another string. */
    private class Taped(private val t: TextRasterizer) : TextRasterizer by t {
        val drawn = ArrayList<String>()
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) { drawn += text; t.draw(surface, x, y, text, font, level) }
    }

    private val longLine = "make " + (1..24).joinToString(" ") { "target-$it" } + " \"" + "x".repeat(70) + "\""

    /** The confirms Tmux opens, as it words them: (what, the box). */
    private fun tmuxConfirms(awt: AwtText, scope: CoroutineScope): List<Pair<String, MenuSurface.Spec>> {
        val out = ArrayList<MenuSurface.Spec>()
        val w = TmuxWindow(awt, ScriptedTmux(), scope)
        w.onRegistered(object : ShellServices {
            override fun requestRender(window: DamageWindow) {}
            override fun setOperation(op: String) {}
            override fun notifyInternal(source: String, body: String, urgent: Boolean, appId: String?, thread: String, target: String?, answer: Boolean) {}
            override fun openWindow(id: String, target: String?): Boolean = false
            override fun runOnShell(action: () -> Unit) = action()
            override fun docContentWidth(): Int = 560
            override fun docContentHeight(): Int = 384
            override fun openMenu(spec: MenuSurface.Spec, owner: DamageWindow?): Boolean { out += spec; return true }
        })
        fun list() = w.view() as WindowView.ListView
        w.open("session:beardos:claude")
        assertTrue(w.onTypedText("ls") && w.onTypedText(longLine), "a typed line asks")
        (w.view() as WindowView.CanvasView).onTap!!()
        list().let { it.onCommit(it.rowCount() - 1) }                    // Session…
        list().let { it.onCommit(it.rowCount() - 2) }                    // Kill session…, the row over "‹ back"
        list().let { it.onCommit(it.rowCount() - 3) }                    // Rename
        assertTrue(w.onTypedText("a new name for it"), "a rename asks")
        out[2].onCommit(ConfirmSpec.ACT)                                 // the kill's second step; its act is never run
        w.detach()
        assertEquals(listOf("Run this line?", "Run this line?", "Kill session?", "Rename the session?", "Kill session?"), out.map { it.title })
        return listOf("a line", "a long line", "a kill", "a rename", "a kill's second step").zip(out)
    }

    @Test
    fun everyConfirmIsWholeInEveryFontAndHeight_P4a() {
        val tape = Taped(AwtText())
        val tmp = Files.createTempDirectory("confirm-box")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val bad = ArrayList<String>()
        var least = Int.MAX_VALUE to ""
        try {
            val specs = tmuxConfirms(AwtText(), scope)
            for (face in Faces.LABELS) for (scale in ShellSettings.SCALES) for (style in ShellSettings.STYLES) {
                val store = Persistence(tmp.resolve("$face-$scale-$style.json"))
                store.put("shell.settings", ShellSettings(fontFace = face, fontScale = scale, fontStyle = style).toJson())
                val m = Shell(tape, SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true)), store, null, scope).menu
                val font = "$face ${Math.round(scale * 100)} % $style"
                for (l in ShellSettings.HEIGHTS.map { Layout(Rect(0, 0, 640, it)) }) for ((what, spec) in specs) {
                    val at = "$font, height ${l.safe.h}, $what"
                    try { m.requireFits(spec, l) } catch (e: IllegalStateException) { bad += "$at: ${e.message}"; continue }
                    m.openWith(spec)
                    val box = m.rect(l)!!
                    if (!l.content.contains(box)) bad += "$at: the box $box, the content ${l.content}"
                    val b = m.bodyOf(spec, l)!!
                    if (b.visible < least.first) least = b.visible to at
                    tape.drawn.clear()
                    var stops = 0
                    do {
                        val g = Gray8(640, 480)
                        m.paint(g, l)
                        if (stops == 0 || stops == b.hidden) {
                            var out = 0
                            for (y in 0 until g.h) for (x in 0 until g.w) if (g[x, y] != 0 && !(x in box.x until box.right && y in box.y until box.bottom)) out++
                            if (out > 0) bad += "$at: $out px of ink outside the box, which nothing sends"
                        }
                        m.scroll(-1, l)
                        stops++
                    } while (m.selected() == BodyText.ON_BODY)
                    if (stops != (if (b.hidden > 0) b.hidden + 2 else 1)) bad += "$at: $stops stops for ${b.hidden} hidden lines"
                    val missing = b.lines.filter { it.isNotEmpty() && it !in tape.drawn }
                    if (missing.isNotEmpty()) bad += "$at: lines never drawn whole: $missing"
                    val body = (spec as ConfirmSpec).let { (if (it.second) ConfirmSpec.SECOND else "") + it.confirm.body }
                    if (b.lines.joinToString("").filterNot { it.isWhitespace() } != body.filterNot { it.isWhitespace() }) bad += "$at: the body's words are not the confirm's"
                    for (t in listOf(spec.title) + spec.items.map { it.label }) if (t !in tape.drawn) bad += "$at: \"$t\" is not drawn whole"
                    m.close()
                }
            }
        } finally { scope.cancel(); tmp.toFile().deleteRecursively() }
        println("ConfirmBoxTest: the fewest body lines in sight are ${least.first} — ${least.second}")
        assertTrue(bad.isEmpty(), "${bad.size}: ${bad.take(12).joinToString("; ")}")
    }
}
