package wm.damage.core

import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.image.BufferedImage
import java.io.File
import wm.damage.core.gfx.Gray8
import wm.damage.core.text.Face
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer

/**
 * C4 K3G: the face Main is drawn in, for a test that asks how many bytes its staging takes — Clear Sans from the APK's own
 * files, drawn as the desktop's `AwtText` draws it (the same files by digest, the same scale, hints and coverage; K3G's
 * figures: the same staging bytes). The other test faces weigh less than the real one ([wm.damage.core.motion.BoxFace]) or
 * more ([NoisyText]). Only [Face.SYSTEM] is here: every face of Main's (`MainSurface.FACES`) is it, and the Font size
 * setting does not reach it (`AwtText`, the phone's `AndroidText`). AWT draws into an image only: no window.
 */
internal object ClearSansText : FileFaceText(Face.SYSTEM, "ClearSans", "ttf")

/** C4 K4dF: the dense lists' face (Torrents' own), the same way: as the PC draws it at `Font size` 100 %. */
internal object FiraSansText : FileFaceText(Face.LIST, "FiraSans", "otf")

/** One face of the APK's own files, drawn as the desktop's `AwtText` draws it ([ClearSansText]). */
internal open class FileFaceText(private val face: Face, private val stem: String, ext: String) : TextRasterizer {
    private val frc = FontRenderContext(null, true, true)
    private val base = listOf(false to "Regular", true to "Bold").associate { (bold, n) ->
        bold to Font.createFont(Font.TRUETYPE_FONT, File("../phone/src/main/assets/fonts/$stem-$n.$ext")) }
    private val scale = 0.550 / (base.getValue(false).deriveFont(100f).createGlyphVector(frc, "x").visualBounds.height / 100.0)
    private val fonts = java.util.concurrent.ConcurrentHashMap<FontSpec, Font>()
    private val masks = java.util.concurrent.ConcurrentHashMap<Pair<FontSpec, String>, BufferedImage>()
    private fun font(s: FontSpec): Font = fonts.getOrPut(s) {
        if (s.face != face || s.italic) throw AssertionError("${stem}Text draws its own face only: $s")
        base.getValue(s.bold).deriveFont(Math.round(s.sizePx * scale).toInt().coerceAtLeast(7).toFloat()) }

    override fun measure(text: String, font: FontSpec): Int = if (text.isEmpty()) 0 else Math.ceil(font(font).getStringBounds(text, frc).width).toInt()
    override fun metrics(font: FontSpec): FontMetrics = font(font).getLineMetrics("Ag", frc)
        .let { FontMetrics(Math.ceil(it.ascent.toDouble()).toInt(), Math.ceil(it.descent.toDouble()).toInt(), Math.ceil(it.height.toDouble()).toInt()) }
    override fun covers(text: String, font: FontSpec): Boolean = font(font).canDisplayUpTo(text) == -1
    override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
        if (text.isEmpty()) return
        val img = masks.getOrPut(font to text) {
            val f = font(font)
            val lm = f.getLineMetrics(text, frc)
            BufferedImage(Math.ceil(f.getStringBounds(text, frc).width).toInt() + 4, Math.ceil(lm.height.toDouble()).toInt() + 4, BufferedImage.TYPE_BYTE_GRAY).also {
                val g = it.createGraphics()
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
                g.font = f
                g.color = java.awt.Color.WHITE
                g.drawString(text, 0, Math.round(lm.ascent))
                g.dispose()
            }
        }
        for (yy in 0 until img.height) for (xx in 0 until img.width) {
            val c = img.raster.getSample(xx, yy, 0)
            if (c > 0) surface.blend(x + xx, y + yy, level, c)
        }
    }
}
