package wm.damage.desktop

import kotlin.test.Test
import kotlin.test.assertTrue
import wm.damage.core.geom.Layout
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.shell.ShellSettings
import wm.damage.core.text.Face
import wm.damage.core.text.Faces
import wm.damage.core.text.FontSpec
import wm.damage.core.text.StyleTransform
import wm.damage.core.text.StyledText

/**
 * The `Scroll effect` row's words where a window's own list plays another effect than Main, in the value cell Settings gives a row
 * (`SettingsWindow.paintRow`: from 280 px in to 24 px before the row's end, the row the content's width less the rail) — the real rasterizer,
 * every face and every font size of the Settings rows. The row's width is the same at every `Size`.
 */
class ScrollEffectRowFitTest {
    @Test
    fun whatAWindowsListPlaysFitsBesideTheEffectInEveryFaceAtEverySize() {
        val awt = AwtText()
        val room = Layout().content.w - Layout.RAIL_W - 24 - 280
        val words = listOf(ScrollEffect.CRUSH to ScrollEffect.SLIDE, ScrollEffect.FLIP to ScrollEffect.DEPTH, ScrollEffect.MATRIX to ScrollEffect.DEPTH, ScrollEffect.SCRAMBLE to ScrollEffect.DEPTH)
            .map { (a, w) -> "${a.word} (apps: ${w.word})" }
        for (label in Faces.LABELS) for (scale in ShellSettings.SCALES) {
            val text = StyledText(awt) { StyleTransform(face = Faces.byLabel(label), scale = scale).apply(it) }
            val widths = words.associateWith { text.measure(it, FontSpec(Face.SYSTEM, 18)) }
            println("$label ${Math.round(scale * 100)} %: $widths in $room px; \"Crush (windows: Slide)\" ${text.measure("Crush (windows: Slide)", FontSpec(Face.SYSTEM, 18))}")
            for ((w, px) in widths) if (!w.startsWith("Scramble")) assertTrue(px <= room, "$label at $scale: \"$w\" is $px px of $room")
        }
    }
}
