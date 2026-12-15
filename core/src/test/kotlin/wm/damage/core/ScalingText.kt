package wm.damage.core


/** A rasterizer whose ink FOLLOWS the requested size, the way the real faces
 *  do — `FakeText` answers 12+4 rows whatever the size, which is exactly the
 *  blind spot the §28 line-box and state-line defects hid in. */
class ScalingText : wm.damage.core.text.TextRasterizer {
    private fun asc(f: wm.damage.core.text.FontSpec) = Math.ceil(f.sizePx * 1.25).toInt()
    private fun desc(f: wm.damage.core.text.FontSpec) = Math.ceil(f.sizePx * 0.42).toInt()
    private fun adv(f: wm.damage.core.text.FontSpec) = maxOf(4, Math.ceil(f.sizePx * 0.6).toInt())
    override fun measure(text: String, font: wm.damage.core.text.FontSpec): Int = text.length * adv(font)
    override fun metrics(font: wm.damage.core.text.FontSpec) =
        wm.damage.core.text.FontMetrics(asc(font), desc(font), asc(font) + desc(font) + 2)
    override fun draw(surface: wm.damage.core.gfx.Gray8, x: Int, y: Int, text: String,
        font: wm.damage.core.text.FontSpec, level: Int) {
        // every glyph fills its whole ascent + descent box, so ink lands
        // exactly where the metrics promise it will
        val a = adv(font)
        for ((i, ch) in text.withIndex()) {
            if (ch != ' ') surface.fillRect(x + i * a, y, a - 1, asc(font) + desc(font), level)
        }
    }
    override fun covers(text: String, font: wm.damage.core.text.FontSpec) = true
}
