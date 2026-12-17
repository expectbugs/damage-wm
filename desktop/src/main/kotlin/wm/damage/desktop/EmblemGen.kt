package wm.damage.desktop

import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import wm.damage.core.gfx.Rle
import wm.damage.core.motion.Emblem
import wm.damage.core.wire.CfwModes

/**
 * The Batman's emblem — his logo inside a comic-burst
 * outline — as the version-2 image record the glasses hold resident (`FIRMWARE.md` §4: `[w u16][h u16][RLE]`). Context
 * for the reader: Adam's own glasses on his own firmware fork; display-rendering work; this reads one PNG and writes bytes.
 *
 * Levels (no fill inside the burst outline: it stays black(ish), and the outline and the damage logo
 * itself are the lit pixels): 0 outside the burst (see-through under the DRAW's opt bit 4), 15 the outline, 1 the
 * inside (opaque near-black), the logo normalized to 15 with its anti-aliased edges at levels ≥ 1. Every level comes from
 * a box-filter downscale and rounding — no dithering. The burst: 14 spikes, an inner radius of 0.74, an outline of
 * max(2, W / 60) px, the spikes' tips a little irregular (a fixed sine), at a 2.4:1 aspect; the logo 0.92 of the width.
 * The design lane's model (`work-ana87/emblem2.py`) in plain arithmetic: the burst is rasterized here at four times the
 * size by pixel centre (even-odd, [StrictMath] so the bytes are the same on every JVM), then box-filtered.
 *
 * The record at [Emblem.W] px is committed as the core's resource ([Emblem.RESOURCE]); `EmblemTest` regenerates it from
 * `design/brand/damage-logo.png` and compares, so a new logo is one regeneration and no flash. Other widths (200 px) are
 * for the clip only (`--motion-check`). Squeeze-pop's pop-burst ([burst]) is the same outline at 40 × 40, committed as
 * [Emblem.BURST_RESOURCE] and compared by `EmblemTest` as the emblem is.
 */
object EmblemGen {
    const val SPIKES = 14
    const val INNER = 0.74
    const val ASPECT = 2.4
    const val LOGO_FRAC = 0.92
    private const val S = 4                      // the supersampling factor of the burst
    /** The logo's light: the brightest channel above this (green on black). */
    private const val LIT = 40

    /** The logo's lit pixels (the brightest channel), cropped to their box: [w] × [h] levels 0..255. */
    class Logo(val w: Int, val h: Int, val lum: IntArray)

    fun readLogo(png: Path): Logo {
        val img = Files.newInputStream(png).use { ImageIO.read(it) } ?: throw IllegalStateException("$png is not an image ImageIO reads")
        val w = img.width; val h = img.height
        val lum = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val c = img.getRGB(x, y)
            lum[y * w + x] = maxOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
        }
        var x0 = w; var x1 = -1; var y0 = h; var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if (lum[y * w + x] > LIT) { x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y) }
        if (x1 < 0) throw IllegalStateException("$png has no lit pixel (brightest channel above $LIT)")
        val cw = x1 + 1 - x0; val ch = y1 + 1 - y0
        return Logo(cw, ch, IntArray(cw * ch) { i -> lum[(y0 + i / cw) * w + x0 + i % cw] })
    }

    /** The emblem's levels at width [w] (height at [ASPECT]), row-major, each 0..15. */
    fun levels(logo: Logo, w: Int): Pair<Int, ByteArray> {
        val h = Math.round(w / ASPECT).toInt()
        val t = maxOf(2, w / 60)
        val outer = star((w * S - 2 * S).toDouble(), (h * S - 2 * S).toDouble(), w * S / 2.0, h * S / 2.0)
        val sx = 1 - 2.0 * t / w; val sy = 1 - 2.0 * t / h
        val inner = outer.map { (x, y) -> ((x - w * S / 2.0) * sx + w * S / 2.0) to ((y - h * S / 2.0) * sy + h * S / 2.0) }
        val ob = coverage(outer, w, h); val ib = coverage(inner, w, h)
        val lv = ByteArray(w * h)
        val inside = BooleanArray(w * h) { ib[it] > 0.5 }
        for (i in 0 until w * h) {
            var v = 0
            if (ob[i] >= 0.5) v = 15
            if (ob[i] > 0.15 && ob[i] < 0.5) v = maxOf(1, Math.round(15 * ob[i]).toInt())        // the outer edge, opaque
            if (inside[i]) v = 1                                                                  // the near-black inside
            if (ib[i] > 0.15 && ib[i] <= 0.5 && ob[i] >= 0.5) v = maxOf(1, Math.round(15 * (1 - ib[i])).toInt())   // the outline's inner edge
            lv[i] = v.toByte()
        }
        // the logo, box-filtered to its size, normalized to 15 at its brightest, over the inside only
        var lw = (w * LOGO_FRAC).toInt()
        var lh = maxOf(1, Math.round(lw.toDouble() * logo.h / logo.w).toInt())
        if (lh > h * INNER * 0.9) { lh = (h * INNER * 0.9).toInt(); lw = maxOf(1, Math.round(lh.toDouble() * logo.w / logo.h).toInt()) }
        val l = boxResize(logo, lw, lh)
        val peak = l.maxOrNull()?.takeIf { it > 0 } ?: throw IllegalStateException("the logo has no light at ${lw}x$lh")
        val ox = (w - lw) / 2; val oy = (h - lh) / 2
        for (y in 0 until lh) for (x in 0 until lw) {
            val i = (oy + y) * w + ox + x
            if (!inside[i]) continue
            val q = Math.round(l[y * lw + x] / peak * 15).toInt()
            lv[i] = maxOf(1, lv[i].toInt(), q).toByte()
        }
        return h to lv
    }

    /** The emblem's version-2 record at width [w]: `[w u16][h u16][RLE]` (`FIRMWARE.md` §4), the levels' own tokens. */
    fun record(logo: Logo, w: Int = Emblem.W): ByteArray {
        val (h, lv) = levels(logo, w)
        return CfwModes.image2Bytes(w, h, Rle.encodeLevels(lv))
    }

    /** Squeeze-pop's pop-burst (`FIRMWARE.md` §12.12): the emblem's burst outline alone, [w] × [w] (no logo, no aspect),
     *  its levels row-major — 15 the outline ([w] / 60 px, at least 2), its edges at their coverage (at least 1), 0 outside
     *  and inside (see-through under the DRAW's opt bit 4: the small burst flashes as an outline where the strip popped). */
    fun burstLevels(w: Int = Emblem.BURST_W): ByteArray {
        val t = maxOf(2, w / 60)
        val outer = star((w * S - 2 * S).toDouble(), (w * S - 2 * S).toDouble(), w * S / 2.0, w * S / 2.0)
        val k = 1 - 2.0 * t / w
        val inner = outer.map { (x, y) -> ((x - w * S / 2.0) * k + w * S / 2.0) to ((y - w * S / 2.0) * k + w * S / 2.0) }
        val ob = coverage(outer, w, w); val ib = coverage(inner, w, w)
        return ByteArray(w * w) { i ->
            when {
                ib[i] > 0.5 -> 0                                                              // the inside: see-through
                ob[i] >= 0.5 && ib[i] > 0.15 -> maxOf(1, Math.round(15 * (1 - ib[i])).toInt())   // the outline's inner edge
                ob[i] >= 0.5 -> 15                                                            // the outline
                ob[i] > 0.15 -> maxOf(1, Math.round(15 * ob[i]).toInt())                      // its outer edge
                else -> 0
            }.toByte()
        }
    }

    /** The pop-burst's version-2 record ([Emblem.BURST_RESOURCE], after the emblem in the block). */
    fun burst(w: Int = Emblem.BURST_W): ByteArray = CfwModes.image2Bytes(w, w, Rle.encodeLevels(burstLevels(w)))

    /** `design/brand/damage-logo.png` from [from] or the nearest directory above it that holds it. */
    fun logoPath(from: Path = Path.of("").toAbsolutePath()): Path {
        var d: Path? = from
        while (d != null) {
            val p = d.resolve("design/brand/damage-logo.png")
            if (Files.exists(p)) return p
            d = d.parent
        }
        throw IllegalStateException("design/brand/damage-logo.png is not in $from or any directory above it")
    }

    /** The burst's polygon: [SPIKES] tips at radius 1 (each a little irregular) and valleys at [INNER], from the top. */
    private fun star(bw: Double, bh: Double, cx: Double, cy: Double): List<Pair<Double, Double>> = (0 until 2 * SPIKES).map { i ->
        val r = if (i % 2 == 0) 1.0 else INNER
        val a = -Math.PI / 2 + Math.PI * i / SPIKES
        val jit = if (i % 2 == 0) 1.0 + 0.06 * StrictMath.sin(7.3 * i + 1.1) else 1.0
        (cx + r * jit * (bw / 2) * StrictMath.cos(a)) to (cy + r * jit * (bh / 2) * StrictMath.sin(a))
    }

    /** The share of each of the [w] × [h] pixels' [S] × [S] sample centres inside [poly] (even-odd). */
    private fun coverage(poly: List<Pair<Double, Double>>, w: Int, h: Int): DoubleArray {
        val out = DoubleArray(w * h)
        val n = poly.size
        val xs = DoubleArray(n)
        for (sy in 0 until h * S) {
            val py = sy + 0.5
            var k = 0
            for (i in 0 until n) {
                val (x0, y0) = poly[i]; val (x1, y1) = poly[(i + 1) % n]
                if ((y0 <= py) != (y1 <= py)) xs[k++] = x0 + (py - y0) * (x1 - x0) / (y1 - y0)
            }
            val cut = xs.copyOf(k).also { it.sort() }
            var j = 0
            while (j + 1 < cut.size) {
                // sample centres sx + 0.5 in [cut[j], cut[j + 1])
                val a = maxOf(0, Math.ceil(cut[j] - 0.5).toInt()); val b = minOf(w * S, Math.ceil(cut[j + 1] - 0.5).toInt())
                for (sx in a until b) out[(sy / S) * w + sx / S] += 1.0 / (S * S)
                j += 2
            }
        }
        return out
    }

    /** [logo] resized to [w] × [h] by an exact box filter (each output pixel the area-weighted mean of what it covers). */
    private fun boxResize(logo: Logo, w: Int, h: Int): DoubleArray {
        val fx = logo.w.toDouble() / w; val fy = logo.h.toDouble() / h
        val rows = DoubleArray(w * logo.h)
        for (y in 0 until logo.h) for (x in 0 until w) rows[y * w + x] = span(x * fx, (x + 1) * fx, logo.w) { logo.lum[y * logo.w + it].toDouble() }
        return DoubleArray(w * h) { i -> span((i / w) * fy, (i / w + 1) * fy, logo.h) { rows[it * w + i % w] } }
    }

    private inline fun span(a: Double, b: Double, n: Int, at: (Int) -> Double): Double {
        var sum = 0.0
        var i = a.toInt()
        while (i < b && i < n) { val lo = maxOf(a, i.toDouble()); val hi = minOf(b, i + 1.0); if (hi > lo) sum += (hi - lo) * at(i); i++ }
        return sum / (b - a)
    }
}
