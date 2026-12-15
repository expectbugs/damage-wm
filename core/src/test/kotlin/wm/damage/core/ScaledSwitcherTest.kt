package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import wm.damage.core.windows.games.GamesWindow

class ScaledSwitcherTest {
    /**
     * §28 #11 — the wheel's centre band was a constant 88 px, exactly what
     * Clear Sans 21 bold needs at 100 %; under the global font scale the
     * name's baseline fell below the lower rule and the lower neighbour's
     * descenders ran past the panel — outside the wheel's damage rect.
     */
    @Test
    fun aScaledSwitcherStaysInsideItsPanel(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-r28-switcher")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val text = wm.damage.core.text.StyledText(ScalingText()) {
                wm.damage.core.text.StyleTransform(scale = 1.2).apply(it)
            }
            val a = GamesWindow(FakeText(), scope, worldSeed = 1L)   /* S1-1 fix round 2, ruling 1.9: a scripted scene pins its seed */
            val b = wm.damage.core.windows.reader.ReaderWindow(FakeText(), wm.damage.core.content.LocalContent(tmp), scope)
            val sw = wm.damage.core.shell.Switcher(text)
            sw.openWith(a, listOf(a, b))
            val l = wm.damage.core.geom.Layout(wm.damage.core.geom.Rect(0, 0, 640, 480))
            val g = wm.damage.core.gfx.Gray8(640, 480)
            val p = sw.paint(g, l)
            var outside = 0
            for (y in 0 until 480) for (x in 0 until 640) {
                val inside = x >= p.x && x < p.right && y >= p.y && y < p.bottom
                if (g[x, y] != 0 && !inside) outside++
            }
            assertTrue(outside == 0, "the scaled switcher inked $outside pixels outside its panel $p")
        } finally {
            scope.cancel()
        }
    }
}
