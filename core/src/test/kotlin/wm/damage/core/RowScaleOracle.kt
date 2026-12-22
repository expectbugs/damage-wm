package wm.damage.core

import wm.damage.core.geom.Rect

/**
 * `FIRMWARE.md` §8.5's `scale` from the text, for the tests of ROWS opt bit 0: separate code from the model's. It reads the
 * wire's bytes itself, paints the row's whole box first — P rows, each pixel a level or nothing — and then asks of every panel row
 * of the area which drawn row stands there and, by counting, which row of the box that one shows.
 */
internal object RowScaleOracle {
    private const val NOTHING = -1
    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 255
    private fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun s8(b: ByteArray, i: Int) = b[i].toInt()
    private fun s16(b: ByteArray, i: Int) = u16(b, i) - (if (b[i + 1] < 0) 65_536 else 0)
    /** §5.4: v0 + ⌊((v1 − v0)·E + 2048) / 4096⌋. */
    fun eased(v0: Int, v1: Int, e: Int): Int = Math.toIntExact(v0 + Math.floorDiv((v1.toLong() - v0) * e + 2048, 4096L))
    /** §5.4's E[t] of the 40-B segment [s]. */
    fun e(cache: ByteArray, s: ByteArray, t: Int): Int {
        val n = u8(s, 1).toLong(); val left = n - t
        return if (t == 0) 0 else when (u8(s, 2)) { 0 -> (4096 * t / n).toInt(); 1 -> (4096 - Math.floorDiv(4096 * left * left, n * n)).toInt(); else -> s16(cache, u16(s, 22) * 4 + 2 * t) }
    }
    fun pitch(cache: ByteArray, s: ByteArray) = s16(cache, u16(s, 4) * 4 + 2)
    /** H(t): a height from w0 to w1. */
    fun height(cache: ByteArray, s: ByteArray, t: Int) = eased(u16(s, 32), u16(s, 34), e(cache, s, t))
    /** ρ(o) = ⌊(2o + 1)·P / (2H)⌋, counted: the last row whose start, 2H·q, is not past (2o + 1)·P. */
    fun shown(o: Int, p: Int, h: Int): Int { var q = 0; while (2L * h * (q + 1) <= (2L * o + 1) * p) q++; return q }

    /** The box's P rows of 640 panel columns with the row's origin at column [x]: what the items leave in record order at [lvl]. */
    private fun box(cache: ByteArray, s: ByteArray, x: Int, lvl: Int, p: Int): Array<IntArray> {
        val out = Array(p) { IntArray(640) { NOTHING } }
        val tab = u16(s, 4) * 4; val n = u16(cache, tab)
        var row = s16(s, 36)
        if (u8(cache, tab + 6) == 1) row = Math.floorMod(row, n)
        if (row < 0 || row >= n) return out
        fun set(cx: Int, cy: Int, v: Int) { if (cy in 0 until p && cx in 0..639) out[cy][cx] = v }
        fun ink(at: Int, w: Int, h: Int, cx: Int, cy: Int, l: Int) {                  // tokens count << 4 | level over w·h pixels
            var i = 0; var a = at
            while (i < w * h) {
                val level = u8(cache, a) and 15
                repeat(u8(cache, a) shr 4) { if (level != 0) set(cx + i % w, cy + i / w, level * l / 15 * lvl / 15); i++ }
                a++
            }
        }
        val rec = u16(cache, tab + 8 + 2 * row) * 4
        var a = rec + 4
        while (a < rec + u16(cache, rec)) {
            val l = u8(cache, a + 1) and 15
            when (u8(cache, a)) {
                1 -> {
                    var pen = x + s16(cache, a + 4)
                    val count = u8(cache, a + 8)
                    for (k in 0 until count) {
                        val code = u8(cache, a + 10 + 2 * k)
                        if (code != 0 && code != 32) { val g = u16(cache, u16(cache, a + 2) * 4 + 2 * (code - 32)) * 4; ink(g + 2, u8(cache, g), u8(cache, g + 1), pen, s16(cache, a + 6), l) }
                        pen += s8(cache, a + 11 + 2 * k)
                    }
                    a += 10 + 2 * count
                }
                2 -> { val img = u16(cache, a + 2) * 4; ink(img + 4, u16(cache, img), u16(cache, img + 2), x + s16(cache, a + 4), s16(cache, a + 6), l); a += 8 }
                3 -> {
                    for (cy in 0 until u8(cache, a + 8)) for (cx in 0 until u16(cache, a + 6)) set(x + s16(cache, a + 2) + cx, s16(cache, a + 4) + cy, l * lvl / 15)
                    a += 10
                }
                else -> error("row item ${u8(cache, a)}")
            }
        }
        return out
    }

    /** The segment [s] at its step [t] on one lens (its right rect's x where [ownX]) over [panel], rows of 640 levels. */
    fun draw(panel: Array<IntArray>, cache: ByteArray, s: ByteArray, area: Rect, t: Int, ownX: Boolean) {
        val e = e(cache, s, t); val p = pitch(cache, s); val h = height(cache, s, t)
        val y = eased(s16(s, 10), s16(s, 10) + s16(s, 16), e)
        val x = s16(s, if (ownX) 8 else 6).let { eased(it, it + s16(s, if (ownX) 14 else 12), e) }
        val box = box(cache, s, x, eased(u8(s, 18), u8(s, 19), e), p)
        val top = y + when (u8(s, 28)) { 0 -> 0; 1 -> Math.floorDiv(p - h, 2); else -> p - h }
        for (o in 0 until h) {
            if (top + o < area.y || top + o >= area.bottom) continue
            val from = box[shown(o, p, h)]
            for (cx in area.x until area.right) if (from[cx] != NOTHING) panel[top + o][cx] = from[cx]
        }
    }
}
