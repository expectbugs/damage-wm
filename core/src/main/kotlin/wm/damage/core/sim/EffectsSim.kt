package wm.damage.core.sim

import wm.damage.core.geom.Rect

/**
 * `FIRMWARE.md` §7.4–§7.6 (build C3): the effect verbs of ONE lens as the simulator models them — the hash, SHRINK's
 * drop order, G(b → k), PIECES (both layers), SHRINK, and GLYPHS (CELLS and RAIN) with the walks of the records they
 * name. Written from §7's text alone, never from the fork's C, so that the conformance vectors compare two readings of
 * one contract. Stateless: every result is a function of its arguments (the in-place verbs read their base from the
 * framebuffer they are given, §7.2 "the base"). Where §7 allows two readings, the one taken is marked READING.
 *
 * Every product of §7.4–§7.6 is a 32-bit product that wraps, read as s32, `>>` arithmetic (§7.2): Kotlin's [Int]
 * arithmetic is exactly that. "mod" is the unsigned remainder ([umod]).
 */
object EffectsSim {

    // ------------------------------------------------------------------------------------------- §7.6 the hash
    /** §7.6 h(x), u32 wrapping: x ^= x >> 16; x *= 0x7FEB352D; x ^= x >> 15; x *= 0x846CA68B; x ^= x >> 16. */
    fun h(v: Int): Int {
        var x = v
        x = x xor (x ushr 16)
        x *= 0x7FEB352D
        x = x xor (x ushr 15)
        x *= 0x846CA68B.toInt()
        return x xor (x ushr 16)
    }

    /** §7.6 H2(s, a) = h(s ^ h(a ^ 0x9E3779B9)). */
    fun h2(s: Int, a: Int): Int = h(s xor h(a xor 0x9E3779B9.toInt()))

    /** §7.6 H3(s, a, b) = h(H2(s, a) ^ h(b ^ 0x85EBCA6B)). */
    fun h3(s: Int, a: Int, b: Int): Int = h(h2(s, a) xor h(b xor 0x85EBCA6B.toInt()))

    /** §7.6: "mod" is the unsigned remainder of a u32 by [n] ≥ 1. */
    fun umod(x: Int, n: Int): Int = ((x.toLong() and 0xFFFFFFFFL) % n).toInt()

    // ------------------------------------------------------------------------------------- §7.5 the drop order
    /** §7.5: with m the least integer such that 2^m ≥ [n], for t = 0 .. 2^m − 1, i = t with its m low bits reversed; each
     *  i < n is the next index. */
    fun dropOrder(n: Int): IntArray {
        require(n >= 1) { "a drop order of size $n" }
        var m = 0
        while ((1 shl m) < n) m++
        val out = IntArray(n)
        var k = 0
        for (t in 0 until (1 shl m)) {
            var i = 0
            for (b in 0 until m) if (t and (1 shl b) != 0) i = i or (1 shl (m - 1 - b))
            if (i < n) out[k++] = i
        }
        return out
    }

    // ----------------------------------------------------------------------------------------------- §7.4 G
    /** §7.4: G(b → k) as a 16-entry table from [levels] = L_b .. L_k (L_0 = 15 is the caller's): g_t(v) = 0 when
     *  L_(t−1) = 0, else min(15, ⌊v·L_t / L_(t−1)⌋), applied g_(b+1) first. The identity when b = k. */
    fun gTable(levels: IntArray): IntArray = IntArray(16) { v0 ->
        var v = v0
        for (t in 1 until levels.size) v = if (levels[t - 1] == 0) 0 else minOf(15, (v * levels[t]) / levels[t - 1])
        v
    }

    // ---------------------------------------------------------------------------------------- §7.4 PIECES
    /** §7.4: piece [p]'s home rect in [area] — columns [l + ⌊i·w/gw⌋, l + ⌊(i+1)·w/gw⌋), rows likewise. */
    fun home(area: Rect, gw: Int, gh: Int, p: Int): Rect {
        val i = p % gw; val j = p / gw
        val x0 = area.x + (i * area.w) / gw; val x1 = area.x + ((i + 1) * area.w) / gw
        val y0 = area.y + (j * area.h) / gh; val y1 = area.y + ((j + 1) * area.h) / gh
        return Rect(x0, y0, x1 - x0, y1 - y0)
    }

    /** What a PIECES segment's displacement reads, per lens: the grid, model, stagger, the factor's ends, the anchor
     *  (x, y), the displacement (dx, dy), the seed, the reseed bit and the eases (over the segment's steps, and over
     *  n' = steps − stagger when staggered). */
    class PiecesArgs(val gw: Int, val gh: Int, val model: Int, val stagger: Int, val f0: Int, val f1: Int,
                     val x: Int, val y: Int, val dx: Int, val dy: Int, val seed: Int, val reseed: Boolean,
                     val e: IntArray, val eStag: IntArray?)

    /** §7.4: D_p at the segment's local step [t] — the factor f from e, then the model's displacement. Under stagger
     *  the piece's own step t_p = min(max(t − δ_p, 0), n') and e is the ease at t_p over n'; opt bit 6's t is [t]. */
    fun displacement(a: PiecesArgs, area: Rect, p: Int, t: Int): IntArray {
        val e = if (a.stagger == 0) a.e[t] else {
            val n1 = a.e.size - 1 - a.stagger
            val delta = umod(h3(a.seed, p, 1), a.stagger + 1)
            a.eStag!![minOf(maxOf(t - delta, 0), n1)]
        }
        val f = a.f0 + (((a.f1 - a.f0) * e + 2048) shr 12)
        return when (a.model) {
            MODEL_UNIFORM -> intArrayOf((a.dx * f + 2048) shr 12, (a.dy * f + 2048) shr 12)
            MODEL_RADIAL -> {
                val hr = home(area, a.gw, a.gh, p)
                val cx = (hr.x + hr.right) shr 1; val cy = (hr.y + hr.bottom) shr 1
                intArrayOf(((cx - a.x) * f + 2048) shr 12, ((cy - a.y) * f + 2048) shr 12)
            }
            else -> {
                val r = h3(a.seed, p, if (a.reseed) t else 0)
                val rx = (r and 0xFFFF).toShort().toInt(); val ry = (r ushr 16).toShort().toInt()
                val bigDx = (a.dx * f + 2048) shr 12; val bigDy = (a.dy * f + 2048) shr 12
                intArrayOf((rx * bigDx) shr 15, (ry * bigDy) shr 15)
            }
        }
    }

    /** §7.4 layer new: over the track's backdrop (already painted), pieces in index order — the shadow's home rect of
     *  piece p drawn at its home rect moved by D_p, clipped to [area], through `make_lut(lvl)`; a source 0 is not drawn
     *  when [transparent]. */
    fun piecesNew(buf: ByteArray, stride: Int, shadow: ByteArray, area: Rect, a: PiecesArgs, t: Int, lvl: Int, transparent: Boolean) {
        val lut = lut(lvl)
        for (p in 0 until a.gw * a.gh) {
            val hr = home(area, a.gw, a.gh, p)
            val d = displacement(a, area, p, t)
            val dest = hr.translate(d[0], d[1]).intersect(area) ?: continue
            for (yy in dest.y until dest.bottom) for (xx in dest.x until dest.right) {
                val v = nib(shadow, stride, xx - d[0], yy - d[1])
                if (transparent && v == 0) continue
                setNib(buf, stride, xx, yy, lut[v])
            }
        }
    }

    /**
     * §7.4 layer old, in place, from base step b to step k: [buf]'s [area] holds the base picture (the framebuffer,
     * §7.2). [jb] and [jk] are the segment's local steps of the track's states at b and k. Every pixel q of the area
     * becomes G of the base pixel at q − Δ_p when q lies in some piece p's home rect moved by D_p(k) (clipped) and
     * q − Δ_p lies in p's base rect (its home rect moved by D_p(b), clipped); otherwise the vacate level [vacate], not
     * passed through G. Ruled: where two pieces' moved rects overlap, the highest-indexed
     * piece that passes both tests wins.
     */
    fun piecesOld(buf: ByteArray, stride: Int, area: Rect, a: PiecesArgs, jb: Int, jk: Int, g: IntArray, vacate: Int) =
        piecesOld(buf, stride, area, a, jb, jk, g, Vacate.level(vacate))

    /** §7.4 layer old as above with §12.2's vacate (bit 14): a level, or 0x10 the shadow's pixel at the same place, with
     *  its ramp (0x11 is refused on PIECES, 12). */
    fun piecesOld(buf: ByteArray, stride: Int, area: Rect, a: PiecesArgs, jb: Int, jk: Int, g: IntArray, vacate: Vacate) {
        val n = a.gw * a.gh
        val base = grab(buf, stride, area)
        val out = IntArray(area.w * area.h) { i -> vacate.at(area.x + i % area.w, area.y + i / area.w) }
        for (p in 0 until n) {                                           // index order: a later piece that passes wins
            val dk = displacement(a, area, p, jk); val db = displacement(a, area, p, jb)
            val hr = home(area, a.gw, a.gh, p)
            val dest = hr.translate(dk[0], dk[1]).intersect(area) ?: continue
            val baseRect = hr.translate(db[0], db[1]).intersect(area) ?: continue
            for (yy in dest.y until dest.bottom) for (xx in dest.x until dest.right) {
                val sx = xx - (dk[0] - db[0]); val sy = yy - (dk[1] - db[1])
                if (sx >= baseRect.x && sx < baseRect.right && sy >= baseRect.y && sy < baseRect.bottom)
                    out[(yy - area.y) * area.w + (xx - area.x)] = g[base[(sy - area.y) * area.w + (sx - area.x)].toInt()]
            }
        }
        for (yy in area.y until area.bottom) for (xx in area.x until area.right) setNib(buf, stride, xx, yy, out[(yy - area.y) * area.w + (xx - area.x)])
    }

    // ------------------------------------------------------------------------------ §12.7 PIECES model 3, the fall
    /**
     * §12.7 (bit 17) on one lens: the grid [gw] × [gh] over [area], σ the seed, the slant bound A (h1 bits 0–7) and the cut
     * offset bound B (y), the [crack] and [edge] levels (h1 bits 8–11, 12–15), [edges] (aux1 bit 7), [m] the crack steps
     * (aux1 bits 2–6), [s] the stagger, the factor's ends [f0], [f1] (s16), [x] this lens's drift centre, [dxL] the drift
     * gain (both lenses: dxR is 0 on a per-lens track, 12), [dy] the fall, [eN] the ease over n' = steps − s (E[0..n']) and
     * the layer ([old]). Every product is 32-bit and wraps (§7.2); Dy and Dx are kept exact — §12.15's saturated s16 lies
     * past the area wherever the exact value does, so both draw the same pixels.
     */
    class Fall(val area: Rect, val gw: Int, val gh: Int, sigma: Int, a: Int, b: Int, val crack: Int, val edge: Int, val edges: Boolean,
               val m: Int, val s: Int, val f0: Int, val f1: Int, val x: Int, val dxL: Int, val dy: Int, val eN: IntArray, val old: Boolean) {
        val n1 = eN.size - 1
        /** Cut i of band j at [j·gw + i] (i = 1 .. gw − 1), key c = (j << 8) | i: a = (H3(σ, c, 2) mod (2A + 1)) − A,
         *  o = (H3(σ, c, 3) mod (2B + 1)) − B. */
        private val slant = IntArray(gw * gh)
        private val off = IntArray(gw * gh)
        init {
            for (j in 0 until gh) for (i in 1 until gw) {
                val c = (j shl 8) or i
                slant[j * gw + i] = umod(h3(sigma, c, 2), 2 * a + 1) - a
                off[j * gw + i] = umod(h3(sigma, c, 3), 2 * b + 1) - b
            }
        }
        /** y_j = t + ⌊j·h/gh⌋ (j = 0 .. gh); band j is the rows [y_j, y_(j+1)). */
        fun yAt(j: Int) = area.y + (j * area.h) / gh
        /** X_0 .. X_gw on home row [y] of band [j]: X_i(y) = l + ⌊i·w/gw⌋ + o + ((a·(y − m_j)) >> 8) clamped to [l, l + w],
         *  m_j = (y_j + y_(j+1)) >> 1; X_0 = l, X_gw = l + w; then X_i := max(X_i, X_(i−1)) for i = 1 .. gw − 1 in order. */
        fun cuts(j: Int, y: Int): IntArray {
            val mj = (yAt(j) + yAt(j + 1)) shr 1
            val xs = IntArray(gw + 1)
            xs[0] = area.x; xs[gw] = area.right
            for (i in 1 until gw) {
                val k = j * gw + i
                val v = area.x + (i * area.w) / gw + off[k] + ((slant[k] * (y - mj)) shr 8)
                xs[i] = maxOf(minOf(maxOf(v, area.x), area.right), xs[i - 1])
            }
            return xs
        }
        /** The band's step t_j = min(max(t − δ_j, 0), n'): δ_j = ⌊(gh − 1 − j)·s / (gh − 1)⌋ on layer old (the bottom band
         *  first), ⌊j·s / (gh − 1)⌋ on layer new (the top band first), 0 when gh = 1. */
        fun tj(j: Int, t: Int): Int {
            val d = if (gh == 1) 0 else if (old) ((gh - 1 - j) * s) / (gh - 1) else (j * s) / (gh - 1)
            return minOf(maxOf(t - d, 0), n1)
        }
        /** f_j = f0 + (((f1 − f0)·e + 2048) >> 12), e the ease at t_j over n'. */
        private fun f(j: Int, t: Int) = f0 + (((f1 - f0) * eN[tj(j, t)] + 2048) shr 12)
        /** Dy_j = (dy·f_j + 2048) >> 12, the whole band's. */
        fun dyAt(j: Int, t: Int) = (dy * f(j, t) + 2048) shr 12
        /** Dx_p = ((cx_p − x)·((dxL·f_j + 2048) >> 12) + 2048) >> 12, cx_p = l + ((⌊i·w/gw⌋ + ⌊(i + 1)·w/gw⌋) >> 1). */
        fun dxAt(i: Int, j: Int, t: Int): Int {
            val cx = area.x + (((i * area.w) / gw + ((i + 1) * area.w) / gw) shr 1)
            return ((cx - x) * ((dxL * f(j, t) + 2048) shr 12) + 2048) shr 12
        }
        /** Whether home pixel ([px], [y]) of piece (i, j), one of its columns [xs[i], xs[i+1]) on that row, is an edge: its
         *  first column if i ≥ 1, its last if i ≤ gw − 2, every column on the band's top row if j ≥ 1 and on its bottom row
         *  if j ≤ gh − 2 (the area's border is no edge). */
        fun isEdge(i: Int, j: Int, y: Int, px: Int, xs: IntArray): Boolean =
            (i >= 1 && px == xs[i]) || (i <= gw - 2 && px == xs[i + 1] - 1) || (j >= 1 && y == yAt(j)) || (j <= gh - 2 && y == yAt(j + 1) - 1)
        /** The edges' level at the band's step [tj], −1 where none is drawn: layer old where t_j ≥ 1, the crack level while
         *  t_j < m, else the edge level; layer new at every step, the crack level while t_j > n' − m. */
        fun edgeLevel(tj: Int): Int = when {
            !edges -> -1
            old -> if (tj < 1) -1 else if (tj < m) crack else edge
            else -> if (tj > n1 - m) crack else edge
        }
    }

    /**
     * §12.7 layer old, in place, from base step b ([jb]) to step k ([jk], the segment's local steps); [buf]'s area holds the
     * base picture. A pixel q = (X, Y) in band j's moved rows and in piece p's moved columns on its home row y = Y − Dy_j(k),
     * whose source (X − (Dx_p(k) − Dx_p(b)), Y − (Dy_j(k) − Dy_j(b))) lies in the area, becomes the edge's level where
     * (X − Dx_p(k), y) is an edge drawn at this step, else G(b → k) of the base pixel at the source; every other pixel the
     * vacate (its j the segment's local step, not the band's). Bands' moved rows never meet and a row's moved pieces never
     * overlap on an accepted input, so each pixel is written once.
     */
    fun fallOld(buf: ByteArray, stride: Int, f: Fall, jb: Int, jk: Int, g: IntArray, vacate: Vacate) {
        val area = f.area
        val base = grab(buf, stride, area)
        val out = IntArray(area.w * area.h) { vacate.at(area.x + it % area.w, area.y + it / area.w) }
        for (j in 0 until f.gh) {
            val dyk = f.dyAt(j, jk); val sy0 = dyk - f.dyAt(j, jb)
            val lvl = f.edgeLevel(f.tj(j, jk))
            val dxk = IntArray(f.gw) { f.dxAt(it, j, jk) }
            val sx0 = IntArray(f.gw) { dxk[it] - f.dxAt(it, j, jb) }
            for (y in f.yAt(j) until f.yAt(j + 1)) {
                val yy = y + dyk; val sy = yy - sy0
                if (yy < area.y || yy >= area.bottom || sy < area.y || sy >= area.bottom) continue
                val xs = f.cuts(j, y)
                for (i in 0 until f.gw) for (px in xs[i] until xs[i + 1]) {
                    val xx = px + dxk[i]; val sx = xx - sx0[i]
                    if (xx < area.x || xx >= area.right || sx < area.x || sx >= area.right) continue
                    out[(yy - area.y) * area.w + (xx - area.x)] =
                        if (lvl >= 0 && f.isEdge(i, j, y, px, xs)) lvl else g[base[(sy - area.y) * area.w + (sx - area.x)].toInt()]
                }
            }
        }
        for (yy in area.y until area.bottom) for (xx in area.x until area.right) setNib(buf, stride, xx, yy, out[(yy - area.y) * area.w + (xx - area.x)])
    }

    /** §12.7 layer new, over the track's backdrop (already painted): pieces in index order, piece p's home pixels of the
     *  [shadow] drawn at their moved places through make_lut([lvl]), clipped to the area (a source 0 not drawn when
     *  [transparent]), its edges after it at their level (never through the LUT), at the segment's local step [t]. */
    fun fallNew(buf: ByteArray, stride: Int, shadow: ByteArray, f: Fall, t: Int, lvl: Int, transparent: Boolean) {
        val area = f.area
        val lut = lut(lvl)
        for (j in 0 until f.gh) {
            val dy = f.dyAt(j, t); val el = f.edgeLevel(f.tj(j, t))
            for (i in 0 until f.gw) {
                val dx = f.dxAt(i, j, t)
                for (edgePass in listOf(false, true)) {
                    if (edgePass && el < 0) break
                    for (y in f.yAt(j) until f.yAt(j + 1)) {
                        val yy = y + dy
                        if (yy < area.y || yy >= area.bottom) continue
                        val xs = f.cuts(j, y)
                        for (px in xs[i] until xs[i + 1]) {
                            val xx = px + dx
                            if (xx < area.x || xx >= area.right) continue
                            if (!edgePass) {
                                val v = nib(shadow, stride, px, y)
                                if (!(transparent && v == 0)) setNib(buf, stride, xx, yy, lut[v])
                            } else if (f.isEdge(i, j, y, px, xs)) setNib(buf, stride, xx, yy, el)
                        }
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------- §7.5 SHRINK
    /**
     * §7.5 SHRINK, in place, from base step b at size ([wb], [hb]) to step k at size ([wk], [hk]) in [area] (Wa × Ha):
     * every pixel q becomes G of the base pixel at the place, at size (W(b), H(b)), of the kept row and column q is the
     * place of at size (W(k), H(k)); every other pixel the vacate level. [anchor] bits 0–1 vertical, 2–3 horizontal.
     */
    fun shrink(buf: ByteArray, stride: Int, area: Rect, wb: Int, hb: Int, wk: Int, hk: Int, anchor: Int, g: IntArray, vacate: Int) =
        shrinkRows(buf, stride, area, IntArray(area.h) { wb }, hb, IntArray(area.h) { wk }, hk, anchor, g, Vacate.level(vacate), 0, wb != area.w || wk != area.w)

    /**
     * §7.5 SHRINK with §12.5 (bits 14 and 15): row r of the area at widths [wb] (base step b) and [wk] (step k) — every
     * row alike without a profile, W_r with one (the caller's) — and the height (hb, hk); the kept pixels G of the base
     * pixel at their place at b, every other pixel the vacate: a level, 0x10 the shadow's same place, or 0x11 the
     * shadow's pixel displaced away from the anchor by the kept size and the quiver [quiver] — on the scaled axis
     * ([widthAxis]: the width): anchor left (X − A_r, y), right (X + A_r, y), A_r = W_r(k) + J; top (x, Y − A), bottom
     * (x, Y + A), A = H(k) + J; a source outside the area reads 0.
     */
    fun shrinkRows(buf: ByteArray, stride: Int, area: Rect, wb: IntArray, hb: Int, wk: IntArray, hk: Int, anchor: Int, g: IntArray,
                   vacate: Vacate, quiver: Int, widthAxis: Boolean) {
        val base = grab(buf, stride, area)
        val hA = (anchor shr 2) and 3; val vA = anchor and 3
        val rowFrom = placeMap(area.h, hb, hk, vA)
        val maps = HashMap<Long, IntArray>()
        for (r in 0 until area.h) {
            val colFrom = maps.getOrPut((wb[r].toLong() shl 32) or wk[r].toLong()) { placeMap(area.w, wb[r], wk[r], hA) }
            val br = rowFrom[r]; val y = area.y + r
            for (c in 0 until area.w) {
                val bc = colFrom[c]; val x = area.x + c
                val v = if (br >= 0 && bc >= 0) g[base[br * area.w + bc].toInt()]
                        else if (vacate.v != VAC_ATTACHED) vacate.at(x, y)
                        else if (widthAxis) vacate.at(if (hA == 0) x - (wk[r] + quiver) else x + (wk[r] + quiver), y)
                        else vacate.at(x, if (vA == 0) y - (hk + quiver) else y + (hk + quiver))
                setNib(buf, stride, x, y, v)
            }
        }
    }

    // ------------------------------------------------------------------------------------ §12.2 the vacate
    /** §12.2 (bit 14): what a vacated pixel shows — [v] a level 0..15, or (0x10, 0x11) the shadow's pixel at the source
     *  place each verb names ([at]; a source outside [area] reads 0, as does every source with no shadow published),
     *  brought up from black by the ramp: at the segment's local step [j] < [r] through make_lut(⌊15·j / r⌋), from j ≥ r
     *  (or r = 0) as it is. Never through G. */
    class Vacate(val v: Int, val r: Int, val j: Int, private val shadow: ByteArray?, private val stride: Int, private val area: Rect) {
        private val ramp: IntArray? = if (r == 0 || j >= r) null else lut(15 * j / r)
        fun at(x: Int, y: Int): Int {
            if (v <= 15) return v
            val s = if (shadow == null || x < area.x || x >= area.right || y < area.y || y >= area.bottom) 0 else nib(shadow, stride, x, y)
            return ramp?.get(s) ?: s
        }
        companion object { fun level(v: Int) = Vacate(v, 0, 0, null, 0, Rect(0, 0, 0, 0)) }
    }

    // ------------------------------------------------------------------------------------ §12.3 the line profile
    /** §12.3: the profile record at byte [off] — `n u8 (1..128) · 0 u8 · P[n] u16` (each 0..4095) — or null (5, the
     *  walk's): n out of range, the reserved byte not 0, an entry above 4095, or the record not inside the cache. */
    fun walkProfile(cache: ByteArray, off: Int): IntArray? {
        if (off < 0 || off + 2 > cache.size) return null
        val n = u8(cache, off)
        if (n !in 1..PROFILE_N_MAX || u8(cache, off + 1) != 0 || off + 2 + 2 * n > cache.size) return null
        val p = IntArray(n) { u16(cache, off + 2 + 2 * it) }
        return if (p.all { it <= PROFILE_P_MAX }) p else null
    }

    /** §12.3: P(λ) over [nl] lines — P[0] when n = 1 or NL = 1; else with u = λ·(n − 1), i = u / (NL − 1), ν = u mod
     *  (NL − 1), P[n − 1] when i = n − 1, else ⌊(P[i]·(NL − 1 − ν) + P[i + 1]·ν) / (NL − 1)⌋ (u32). */
    fun profileLines(p: IntArray, nl: Int): IntArray = IntArray(nl) { lam ->
        val n = p.size
        if (n == 1 || nl == 1) p[0]
        else {
            val u = lam * (n - 1); val i = u / (nl - 1); val nu = u % (nl - 1)
            if (i == n - 1) p[n - 1] else (p[i] * (nl - 1 - nu) + p[i + 1] * nu) / (nl - 1)
        }
    }

    // -------------------------------------------------------------------------------------------- §12.4 FLOW
    /** §12.4 FLOW kind 0 (layer old, axis V), in place from base step b to step k: line λ = (x − l) >> 1 with Ō_λ at b
     *  ([ob]) and k ([ok], each min(O_λ, Ha)); a pixel (x, Y) with Y ≥ t + Ō_λ(k) is G of the base pixel (x, Y − Δ_λ),
     *  Δ_λ = Ō_λ(k) − Ō_λ(b); every other the vacate — 0x10 the shadow's (x, Y), 0x11 the shadow's (x, Y + Ha − Ō_λ(k)). */
    fun flowOld(buf: ByteArray, stride: Int, area: Rect, ob: IntArray, ok: IntArray, g: IntArray, vacate: Vacate) {
        val base = grab(buf, stride, area)
        for (r in 0 until area.h) for (c in 0 until area.w) {
            val lam = c shr 1; val x = area.x + c; val y = area.y + r
            val v = if (r >= ok[lam]) g[base[(r - (ok[lam] - ob[lam])) * area.w + c].toInt()]
                    else vacate.at(x, if (vacate.v == VAC_ATTACHED) y + area.h - ok[lam] else y)
            setNib(buf, stride, x, y, v)
        }
    }

    /** §12.4 FLOW kind 4 (layer new), over the track's backdrop: the shadow's lines displaced by [o] (O_λ at the step)
     *  through make_lut([lvl]) — axis V (x, Y) takes (x, Y − O_λ), λ = (x − l) >> 1; axis H ([axisH]) (X, y) takes
     *  (X − O_λ, y), λ = y − t; a pixel whose source lies outside the area is not drawn. */
    fun flowNew(buf: ByteArray, stride: Int, shadow: ByteArray, area: Rect, o: IntArray, axisH: Boolean, lvl: Int) {
        val lut = lut(lvl)
        for (r in 0 until area.h) for (c in 0 until area.w) {
            val sx = if (axisH) c - o[r] else c
            val sy = if (axisH) r else r - o[c shr 1]
            if (sx < 0 || sx >= area.w || sy < 0 || sy >= area.h) continue
            setNib(buf, stride, area.x + c, area.y + r, lut[nib(shadow, stride, area.x + sx, area.y + sy)])
        }
    }

    // -------------------------------------------------------------------------------------------- §12.6 BURN
    /** §12.6 BURN (kind 0) at one step, over what [buf] holds: lines are the column pairs λ = (x − l) >> 1, d = t + Ha − 1 − Y
     *  counts up from the area's bottom row, [h] is h_λ and [phi] φ. Per line the tongue T_λ between the knots' T_κ = H3(σ, κ,
     *  φ) mod (Tmax + 1), [aux0] = Tmax | kw << 8; then by d: below h_λ − S the [below] source, below h_λ the scorch — the
     *  ember level where (H3(σ, 0x01000000 + (r << 12) + λ, φ) & 0xFF) < the density, r = Y − t — below h_λ + T_λ the flame
     *  from the hot level to the tip level, below h_λ + Tmax the char level, and above that nothing is painted. [w0] holds
     *  hot | tip << 4 | scorch << 8 | ember << 12, [w1] the density and the char level at bits 8–11. READING: h_λ is exact
     *  here (§12.15 allows a 2-byte h saturated to 65,535: every d is below 480, so both draw the same pixels). */
    fun burn(buf: ByteArray, stride: Int, area: Rect, h: IntArray, sigma: Int, phi: Int, w0: Int, w1: Int, aux0: Int, scorch: Int, below: Vacate) {
        val tmax = aux0 and 0xFF; val kw = aux0 shr 8
        val hot = w0 and 15; val tip = (w0 shr 4) and 15; val scorchLvl = (w0 shr 8) and 15; val ember = w0 shr 12
        val density = w1 and 0xFF; val char = (w1 shr 8) and 15
        fun knot(k: Int) = umod(h3(sigma, k, phi), tmax + 1)
        for (lam in h.indices) {
            val tongue = if (tmax == 0) 0 else { val k = lam / kw; val nu = lam % kw; (knot(k) * (kw - nu) + knot(k + 1) * nu) / kw }
            for (r in 0 until area.h) {
                val d = area.h - 1 - r
                if (d >= h[lam] + tmax) continue
                for (c in 2 * lam until minOf(2 * lam + 2, area.w)) setNib(buf, stride, area.x + c, area.y + r, when {
                    d < h[lam] - scorch -> below.at(area.x + c, area.y + r)
                    d < h[lam] -> if (h3(sigma, 0x01000000 + (r shl 12) + lam, phi) and 0xFF < density) ember else scorchLvl
                    d < h[lam] + tongue -> { val u = d - h[lam]; (hot * (tongue - u) + tip * u) / tongue }
                    else -> char
                })
            }
        }
    }

    /** One axis of SHRINK: for each place q of an axis of [size] cells, the base place (at size [sb]) of the kept index
     *  q is the place of at size [sk], or −1 when q is no place. The kept indices at a size are the first ones of the
     *  drop order for [size]; the r-th kept index in increasing order lies at a + r (a: 0, (size − kept) >> 1 or
     *  size − kept by [anchor]). */
    private fun placeMap(size: Int, sb: Int, sk: Int, anchor: Int): IntArray {
        val order = dropOrder(size)
        val keptB = order.copyOfRange(0, sb).sortedArray()
        val keptK = order.copyOfRange(0, sk).sortedArray()
        val rankB = IntArray(size) { -1 }
        keptB.forEachIndexed { r, i -> rankB[i] = r }
        fun a(kept: Int) = when (anchor) { 1 -> (size - kept) shr 1; 2 -> size - kept; else -> 0 }
        val ab = a(sb); val ak = a(sk)
        return IntArray(size) { q ->
            val r = q - ak
            if (r !in 0 until sk) -1 else rankB[keptK[r]].let { check(it >= 0) { "SHRINK grew: index ${keptK[r]} kept at $sk and not at $sb" }; ab + it }
        }
    }

    // ---------------------------------------------------------------------------------------- §7.6 GLYPHS
    /** A v1 glyph record `[w u8][h u8][RLE]` as walked: its pixels and the bytes of its RLE stream. */
    class Glyph(val w: Int, val h: Int, val px: ByteArray, val rle: Int)

    /** One cell of a cell list (§7.6): box, font (byte offset of its 224-entry table), old and new codes, fill, opt. */
    class Cell(val bx: Int, val by: Int, val bw: Int, val bh: Int, val font: Int, val old: Int, val new: Int, val fill: Int, val opt: Int)

    /** A cell list as walked, with the glyphs its fonts' named codes resolve to (font byte offset → code → glyph). */
    class CellList(val cells: List<Cell>, val alphabet: IntArray, val noise: Int, val glyphs: Map<Int, Map<Int, Glyph>>)

    /** A rain record as walked (§7.6), with the glyphs of its alphabet in its font (code → glyph). */
    class Rain(val cols: Int, val trail: Int, val cw: Int, val ch: Int, val alphabet: IntArray, val headLvl: Int, val tailLvl: Int,
               val reveal: Int, val fillLvl: Int, val spread: Int, val flicker: Int, val glyphs: Map<Int, Glyph>)

    /** The lowest and highest byte a walk read, for the instance's first read range (§5.6). */
    class Reads(var lo: Int, var hi: Int) { fun add(a: Int, b: Int) { lo = minOf(lo, a); hi = maxOf(hi, b) } }

    /** §7.6 CELLS: the cell table at byte [tab], the list its entry [index] names, the alphabet, every font a cell
     *  names and every glyph record a cell's codes or the alphabet name in each of those fonts. Null for any fault
     *  (5, the walk's): a range, a reserved byte, anything outside the cache, an index at or past n. READING: the
     *  table's `0 u16`, the list's three zero bytes are reserved bytes and must be 0 (A.9), and padding to 4 B is not
     *  read (not in the read range). §7.6 (as ruled): codes 0 and 32 name no glyph record — never read, walked or put
     *  in the read range, in CELLS and RAIN alike. */
    fun walkCells(cache: ByteArray, tab: Int, index: Int, reads: Reads): CellList? {
        if (tab + 4 > cache.size) return null
        val n = u16(cache, tab)
        if (n !in 1..1024 || u16(cache, tab + 2) != 0 || tab + 4 + 2 * n > cache.size || index >= n) return null
        reads.add(tab, tab + 4 + 2 * n)
        val list = u16(cache, tab + 4 + 2 * index) * 4
        if (list + 8 > cache.size) return null
        val count = u16(cache, list)
        if (count !in 1..512 || u8(cache, list + 5) != 0 || u8(cache, list + 6) != 0 || u8(cache, list + 7) != 0) return null
        if (list + 8 + 12 * count > cache.size) return null
        reads.add(list, list + 8 + 12 * count)
        val alphabet = walkAlphabet(cache, u16(cache, list + 2) * 4, reads) ?: return null
        val noise = u8(cache, list + 4)
        val cells = ArrayList<Cell>(count)
        for (c in 0 until count) {
            val at = list + 8 + 12 * c
            val cell = Cell(s16(cache, at), s16(cache, at + 2), u8(cache, at + 4), u8(cache, at + 5), u16(cache, at + 6) * 4,
                u8(cache, at + 8), u8(cache, at + 9), u8(cache, at + 10), u8(cache, at + 11))
            if (!codeOk(cell.old) || !codeOk(cell.new) || !(cell.fill in 0..15 || cell.fill == 0xFF) || cell.opt and 0xD0 != 0) return null
            cells += cell
        }
        val glyphs = HashMap<Int, HashMap<Int, Glyph>>()
        for (cell in cells) {
            val byFont = glyphs.getOrPut(cell.font) { HashMap() }
            for (code in listOf(cell.old, cell.new) + alphabet.toList()) {
                if (code == 0 || code == 32 || code in byFont) continue
                byFont[code] = glyphOf(cache, cell.font, code, reads) ?: return null
            }
        }
        return CellList(cells, alphabet, noise, glyphs)
    }

    /** §7.6 RAIN: the 16-B rain record at byte [off] (ranges, reserved bytes 0), its alphabet, its font and every glyph
     *  its alphabet names there. Null for any fault (5). §7.6 (as ruled): code 32 in an alphabet names no glyph record
     *  and is never walked. */
    fun walkRain(cache: ByteArray, off: Int, reads: Reads): Rain? {
        if (off + 16 > cache.size) return null
        val cols = u8(cache, off); val trail = u8(cache, off + 1); val cw = u8(cache, off + 2); val ch = u8(cache, off + 3)
        val headLvl = u8(cache, off + 8); val tailLvl = u8(cache, off + 9); val reveal = u8(cache, off + 10)
        val fillLvl = u8(cache, off + 11); val flicker = u8(cache, off + 13)
        if (cols !in 1..128 || trail !in 1..32 || cw < 1 || ch < 1 || headLvl > 15 || tailLvl > 15 || reveal > 2 ||
            fillLvl > 15 || flicker < 1 || u16(cache, off + 14) != 0) return null
        reads.add(off, off + 16)
        val font = u16(cache, off + 4) * 4
        val alphabet = walkAlphabet(cache, u16(cache, off + 6) * 4, reads) ?: return null
        val glyphs = HashMap<Int, Glyph>()
        for (code in alphabet) if (code != 32 && code !in glyphs) glyphs[code] = glyphOf(cache, font, code, reads) ?: return null
        return Rain(cols, trail, cw, ch, alphabet, headLvl, tailLvl, reveal, fillLvl, u8(cache, off + 12), flicker, glyphs)
    }

    private fun codeOk(c: Int) = c == 0 || c in 32..255

    /** §7.6 an alphabet: `n u8 (1..224) · codes` (each 32..255). */
    private fun walkAlphabet(cache: ByteArray, off: Int, reads: Reads): IntArray? {
        if (off + 1 > cache.size) return null
        val n = u8(cache, off)
        if (n !in 1..224 || off + 1 + n > cache.size) return null
        val codes = IntArray(n) { u8(cache, off + 1 + it) }
        if (codes.any { it < 32 }) return null
        reads.add(off, off + 1 + n)
        return codes
    }

    /** Code [code] (32..255) in the 224-entry v2 table at byte [font]: the table inside the cache, then the v1 glyph
     *  record its entry names, walked whole. */
    private fun glyphOf(cache: ByteArray, font: Int, code: Int, reads: Reads): Glyph? {
        if (font + FONT_TABLE > cache.size) return null
        reads.add(font, font + FONT_TABLE)
        val off = u16(cache, font + 2 * (code - 32)) * 4
        if (off + 2 > cache.size) return null
        val w = u8(cache, off); val h = u8(cache, off + 1)
        if (w == 0 || h == 0) return null
        val (px, end) = MotionSim.rle(cache, off + 2, w * h) ?: return null
        reads.add(off, end)
        return Glyph(w, h, px, end - off - 2)
    }

    /**
     * §7.6 CELLS at local step [t] of [n] steps: each cell in list order — its schedule s_c = 1 + (H2(seed, c) mod
     * (n − N)), old code before s_c, alphabet noise for N steps, the new code from s_c + N on; its box filled with
     * `fill` (when not 0xFF) unless it has settled to a non-zero new code; then its glyph (not for codes 0 and 32) at
     * the box's corner through `make_lut((opt & 0x20) | ⌊(opt & 15)·lvl / 15⌋)`, 0 pixels not drawn. Everything is
     * clipped to [area]; ([x], [y]) are the segment's offsets X(t), Y(t).
     */
    fun cells(buf: ByteArray, stride: Int, area: Rect, list: CellList, seed: Int, n: Int, t: Int, x: Int, y: Int, lvl: Int) {
        val span = n - list.noise
        list.cells.forEachIndexed { c, cell ->
            val sc = 1 + umod(h2(seed, c), span)
            val settled = t >= sc + list.noise
            val code = when {
                t < sc -> cell.old
                !settled -> list.alphabet[umod(h3(seed, c, t), list.alphabet.size)]
                else -> cell.new
            }
            val bx = cell.bx + x; val by = cell.by + y
            if (cell.fill != 0xFF && !(settled && cell.new != 0)) Rect(bx, by, cell.bw, cell.bh).intersect(area)?.let { fill(buf, stride, it, cell.fill) }
            if (code != 0 && code != 32)
                glyph(buf, stride, list.glyphs[cell.font]!![code]!!, bx, by, area, lut((cell.opt and 0x20) or (((cell.opt and 15) * lvl) / 15)))
        }
    }

    /**
     * §7.6 RAIN at local step [t] with ease value [e]: R = ⌈Ha / ch⌉ cell rows; column c at l + X + c·cw with start
     * offset o_c = H2(seed, c) mod (spread + 1) and head −o_c + (((R + o_c + trail)·e) >> 12). Lit cells (head − trail
     * < r ≤ head, 0 ≤ r < R): the box filled with fillLvl, then the glyph alphabet[H3(seed, c, r·256 + ⌊t/flicker⌋) mod
     * n] clipped to its box (code 32 draws nothing) through `make_lut(⌊L_u·lvl/15⌋)`. Above the trail: reveal 1 the box
     * from [shadow], 2 filled with fillLvl, 0 left. Below the head nothing. All clipped to [area].
     */
    fun rain(buf: ByteArray, stride: Int, shadow: ByteArray?, area: Rect, r0: Rain, seed: Int, t: Int, e: Int, x: Int, y: Int, lvl: Int) {
        val rows = (area.h + r0.ch - 1) / r0.ch
        for (c in 0 until r0.cols) {
            val xc = area.x + x + c * r0.cw
            val oc = umod(h2(seed, c), r0.spread + 1)
            val head = -oc + (((rows + oc + r0.trail) * e) shr 12)
            for (r in 0 until rows) {
                val yr = area.y + y + r * r0.ch
                val box = Rect(xc, yr, r0.cw, r0.ch).intersect(area) ?: continue
                if (r > head) continue                                  // below the head: nothing
                if (r > head - r0.trail) {
                    val u = head - r
                    fill(buf, stride, box, r0.fillLvl)
                    val code = r0.alphabet[umod(h3(seed, c, r * 256 + t / r0.flicker), r0.alphabet.size)]
                    if (code == 32) continue
                    val lu = if (r0.trail == 1) r0.headLvl else (r0.headLvl * (r0.trail - 1 - u) + r0.tailLvl * u) / (r0.trail - 1)
                    glyph(buf, stride, r0.glyphs[code]!!, xc, yr, box, lut((lu * lvl) / 15))
                } else when (r0.reveal) {
                    1 -> copy(shadow!!, buf, stride, box)
                    2 -> fill(buf, stride, box, r0.fillLvl)
                }
            }
        }
    }

    /** A glyph at (x0, y0) through [lut], its 0 pixels not drawn, clipped to [clip]. */
    private fun glyph(buf: ByteArray, stride: Int, g: Glyph, x0: Int, y0: Int, clip: Rect, lut: IntArray) =
        pixels(buf, stride, g.px, g.w, g.h, x0, y0, clip, lut)

    /** [w]×[h] levels at (x0, y0) through [lut], a source 0 never drawn, clipped to [clip]. */
    private fun pixels(buf: ByteArray, stride: Int, px: ByteArray, w: Int, h: Int, x0: Int, y0: Int, clip: Rect, lut: IntArray) {
        val ya = maxOf(clip.y, y0); val yb = minOf(clip.bottom, y0 + h)
        val xa = maxOf(clip.x, x0); val xb = minOf(clip.right, x0 + w)
        for (yy in ya until yb) for (xx in xa until xb) {
            val v = px[(yy - y0) * w + (xx - x0)].toInt()
            if (v != 0) setNib(buf, stride, xx, yy, lut[v])
        }
    }

    // ------------------------------------------------------------------------------ §8.4–§8.5 ROWS (build C4)
    /** One item of a row record (§8.4), at ([x], [y]) from the row's origin, its level L ([level], opt bits 0–3). */
    sealed class RowItem(val level: Int, val x: Int, val y: Int) {
        /** RUN: [font] the byte offset of its 224-entry table, [codes], [pens] (p_0 = x, p_(k+1) = p_k + adv_k) and
         *  [advs] (adv_k, s8: §8.5's box is [p_k, p_k + adv_k), none where adv_k ≤ 0). */
        class Run(level: Int, x: Int, y: Int, val font: Int, val codes: IntArray, val pens: IntArray, val advs: IntArray) : RowItem(level, x, y)
        /** PIECE: a v2 image record, drawn unscaled; [rle] its RLE stream's bytes (§8.5's L). */
        class Piece(level: Int, x: Int, y: Int, val img: MotionSim.Img, val rle: Int) : RowItem(level, x, y)
        /** FILL: the rect [x, x + w) × [y, y + h) from the origin. */
        class Fill(level: Int, x: Int, y: Int, val w: Int, val h: Int) : RowItem(level, x, y)
    }

    /** A row record as walked (§8.4): table row [q] (after the RING wrap), its band's [top] (s8) and [h], its items. */
    class RowRecord(val q: Int, val top: Int, val h: Int, val items: List<RowItem>)

    /** ROWS as walked (§8.4): the table's [pitch]; per row i = 0..m − 1 its record, or null where a plain table's row
     *  names nothing; the [role] (aux1 bits 8–9) and N ([noise], h1 bits 0–7); the alphabet (read only with role 1 or 2
     *  and N ≥ 1, else null); the glyph records walked (font byte offset → code → glyph). */
    class Rows(val pitch: Int, val rows: List<RowRecord?>, val role: Int, val noise: Int, val alphabet: IntArray?,
               val glyphs: Map<Int, Map<Int, Glyph>>)

    /**
     * §8.4 the walk of a ROWS segment (5 for any fault: null): the row table at byte [tab] — `n u16 (1..1024) · pitch s16
     * · alphabet off4 u16 · flags u8 (bit 0 RING, bits 1–7 zero) · 0 u8 · off4[n] u16`, the header and its n entries
     * inside the cache (padding not read) — then, for the [m] rows from [first] (aux0 read as s16), each named row's record
     * whole (its items and fields, the fonts and glyph records its RUNs name, PIECE records, the band rule). On a RING
     * table row i is (first + i) mod n (Euclidean); on a plain one it names nothing outside 0..n − 1. With role 1 or 2
     * and N ≥ 1 the alphabet must be named (0xFFFF: 5) and is walked, and each RUN that names a glyph walks the
     * alphabet's codes in its font too. Codes 0 and 32 name no glyph record; a RUN of only those reads no font and its y
     * is not bound by the band. The bytes read go to [reads] (§8.5's read range).
     */
    fun walkRows(cache: ByteArray, tab: Int, first: Int, m: Int, role: Int, noise: Int, reads: Reads): Rows? {
        if (tab + 8 > cache.size) return null
        val n = u16(cache, tab); val pitch = s16(cache, tab + 2); val alpha4 = u16(cache, tab + 4); val flags = u8(cache, tab + 6)
        if (n !in 1..1024 || flags and 0xFE != 0 || u8(cache, tab + 7) != 0 || tab + 8 + 2 * n > cache.size) return null
        reads.add(tab, tab + 8 + 2 * n)
        val ring = flags and 1 != 0
        val alphabet = if (role != 0 && noise >= 1) {
            if (alpha4 == 0xFFFF) return null
            walkAlphabet(cache, alpha4 * 4, reads) ?: return null
        } else null
        val glyphs = HashMap<Int, HashMap<Int, Glyph>>()
        val walked = HashMap<Int, RowRecord>()
        val rows = ArrayList<RowRecord?>(m)
        for (i in 0 until m) {
            val r = first + i
            val q = if (ring) Math.floorMod(r, n) else if (r in 0 until n) r else -1
            if (q < 0) { rows += null; continue }
            rows += walked[q] ?: (rowRecord(cache, u16(cache, tab + 8 + 2 * q) * 4, q, alphabet, glyphs, reads) ?: return null).also { walked[q] = it }
        }
        return Rows(pitch, rows, role, noise, alphabet, glyphs)
    }

    /** §8.4 one row record at byte [off]: `len u16 · top s8 · h u8`, then items filling exactly len bytes (len ≥ 4). */
    private fun rowRecord(cache: ByteArray, off: Int, q: Int, alphabet: IntArray?, glyphs: HashMap<Int, HashMap<Int, Glyph>>, reads: Reads): RowRecord? {
        if (off + 4 > cache.size) return null
        val len = u16(cache, off); val top = cache[off + 2].toInt(); val h = u8(cache, off + 3)
        if (len < 4 || off + len > cache.size) return null
        val end = off + len
        fun inBand(y: Int, ih: Int) = y >= top && y + ih <= top + h
        val items = ArrayList<RowItem>()
        var p = off + 4
        while (p < end) {
            val opt = if (p + 1 < end) u8(cache, p + 1) else return null
            if (opt and 0xF0 != 0) return null                                   // opt bits 0–3 L, bits 4–7 zero
            when (u8(cache, p)) {
                ROW_RUN -> {
                    if (p + 10 > end) return null
                    val font = u16(cache, p + 2) * 4; val x = s16(cache, p + 4); val y = s16(cache, p + 6); val cnt = u8(cache, p + 8)
                    if (cnt == 0 || u8(cache, p + 9) != 0 || p + 10 + 2 * cnt > end) return null
                    val codes = IntArray(cnt) { u8(cache, p + 10 + 2 * it) }
                    if (!codes.all { codeOk(it) }) return null
                    val pens = IntArray(cnt)
                    val advs = IntArray(cnt) { cache[p + 11 + 2 * it].toInt() }
                    var pen = x
                    for (k in 0 until cnt) { pens[k] = pen; pen += advs[k] }
                    val named = codes.filter { it != 0 && it != 32 }
                    if (named.isNotEmpty()) {
                        val byFont = glyphs.getOrPut(font) { HashMap() }
                        val all = named + (alphabet?.filter { it != 32 } ?: emptyList())
                        for (code in all) if (code !in byFont) byFont[code] = glyphOf(cache, font, code, reads) ?: return null
                        if (!inBand(y, all.maxOf { byFont[it]!!.h })) return null
                    }
                    items += RowItem.Run(opt, x, y, font, codes, pens, advs)
                    p += 10 + 2 * cnt
                }
                ROW_PIECE -> {
                    if (p + 8 > end) return null
                    val rec = u16(cache, p + 2) * 4; val x = s16(cache, p + 4); val y = s16(cache, p + 6)
                    val (img, recEnd) = MotionSim.record(cache, rec) ?: return null
                    if (!inBand(y, img.h)) return null
                    reads.add(rec, recEnd)
                    items += RowItem.Piece(opt, x, y, img, recEnd - rec - 4)
                    p += 8
                }
                ROW_FILL -> {
                    if (p + 10 > end) return null
                    val x = s16(cache, p + 2); val y = s16(cache, p + 4); val w = u16(cache, p + 6); val fh = u8(cache, p + 8)
                    if (w < 1 || fh < 1 || u8(cache, p + 9) != 0 || !inBand(y, fh)) return null
                    items += RowItem.Fill(opt, x, y, w, fh)
                    p += 10
                }
                else -> return null
            }
        }
        reads.add(off, end)
        return RowRecord(q, top, h, items)
    }

    /** §8.5's two-stage LUT of an item with level [l] at the step's eased [lvl]: lut[s] = ⌊⌊s·L / 15⌋·lvl / 15⌋ (a source
     *  0 is never drawn — the caller skips it). */
    fun lut2(l: Int, lvl: Int): IntArray = IntArray(16) { s -> ((s * l) / 15 * lvl) / 15 }

    /**
     * §8.5 ROWS at local step [t] of [n] steps on this lens: rows i = 0..m − 1 in order at origin ([x], [y] + i·pitch)
     * (X(t), Y(t)); the cull skips a row whose band [origin y + top, + h) misses the area's rows; otherwise its items in
     * record order and a RUN's glyphs in pen order, each clipped to [area], through [lut2] (a FILL writes ⌊L·lvl / 15⌋).
     * Role 0 draws every code. Roles 1 (out) and 2 (in): the glyph at place (i, j) — i the band's index in the segment
     * (the loop's own, rows that name nothing counted; never the table index), j its ordinal among the codes of the
     * record's RUNs (0 and 32 counted) — has κ = (i << 16) | j, s = 1 + (H2(seed, κ) mod (n − N)) and h = s + ⌈N / 2⌉:
     * out shows its code for t < s, the noise alphabet[H3(seed, κ, t) mod n_alpha] for s ≤ t < h, nothing from h; in
     * shows nothing before h, the noise for h ≤ t < s + N, its code from s + N. Codes 0 and 32 draw nothing in every
     * role. Role 1 draws no PIECE or FILL; role 2 draws them every step. [box] (opt bit 3, role 1 only — the walk refuses
     * it elsewhere): each glyph whose code is not 0 or 32 fills [X + p_k, X + p_k + adv_k) × the row's band with level 0
     * (not through the LUT), clipped to [area], at every t < h (by phase: a noise code 32 keeps it), immediately before
     * that glyph or its noise is drawn; adv_k ≤ 0 has none.
     */
    fun rows(buf: ByteArray, stride: Int, area: Rect, r: Rows, seed: Int, n: Int, t: Int, x: Int, y: Int, lvl: Int, box: Boolean = false) {
        val span = n - r.noise
        val half = (r.noise + 1) shr 1                                                                    // ⌈N / 2⌉
        r.rows.forEachIndexed { i, rec ->
            if (rec == null) return@forEachIndexed
            val oy = y + i * r.pitch
            if (oy + rec.top + rec.h <= area.y || oy + rec.top >= area.bottom) return@forEachIndexed       // the cull
            var j = 0
            for (item in rec.items) {
                val lut = lut2(item.level, lvl)
                when (item) {
                    is RowItem.Run -> item.codes.forEachIndexed { k, c ->
                        val kappa = (i shl 16) or j++
                        val shown = when {
                            c == 0 || c == 32 || r.role == ROLE_PLAIN -> c
                            else -> {
                                val s = 1 + umod(h2(seed, kappa), span)
                                val h = s + half
                                if (r.role == ROLE_OUT) when {
                                    t >= h -> 0
                                    else -> {
                                        if (box && item.advs[k] > 0)
                                            Rect(x + item.pens[k], oy + rec.top, item.advs[k], rec.h).intersect(area)?.let { fill(buf, stride, it, 0) }
                                        if (t < s) c else r.alphabet!![umod(h3(seed, kappa, t), r.alphabet.size)]
                                    }
                                } else when {
                                    t < h -> 0
                                    t < s + r.noise -> r.alphabet!![umod(h3(seed, kappa, t), r.alphabet.size)]
                                    else -> c
                                }
                            }
                        }
                        if (shown != 0 && shown != 32) glyph(buf, stride, r.glyphs[item.font]!![shown]!!, x + item.pens[k], oy + item.y, area, lut)
                    }
                    is RowItem.Piece -> if (r.role != ROLE_OUT) pixels(buf, stride, item.img.px, item.img.w, item.img.h, x + item.x, oy + item.y, area, lut)
                    is RowItem.Fill -> if (r.role != ROLE_OUT) Rect(x + item.x, oy + item.y, item.w, item.h).intersect(area)?.let { fill(buf, stride, it, (item.level * lvl) / 15) }
                }
            }
        }
    }

    /** §8.5 `scale`'s fields (5 at the walk, after substitution), or null: one plain row, the anchor byte 0 top, 1 centre or
     *  2 bottom, and a height other than 0 at one of its ends. */
    fun scaleFieldsWhy(m: Int, role: Int, anchor: Int, w0: Int, w1: Int): String? = when {
        role != ROLE_PLAIN -> "scale with role $role: it is role 0's only"
        m != 1 -> "scale with $m rows: it draws one"
        anchor !in MotionSim.ANCHOR_TOP..MotionSim.ANCHOR_BOTTOM -> "anchor $anchor: 0 top, 1 centre or 2 bottom"
        w0 == 0 && w1 == 0 -> "scale from height 0 to 0"
        else -> null
    }

    /** §8.5 `scale`'s values (12), or null: the height w0 + ⌊((w1 − w0)·E + 2048) / 4096⌋ inside 0..P, the table's [pitch], at every E
     *  of [e] (E[0..n]). It refuses a pitch below 1 too: E[0] = 0 and E[n] = 4,096 give w0 and w1 themselves, and one of them is not
     *  0. Decided whether or not the segment's row names a record. */
    fun scaleRangeWhy(pitch: Int, w0: Int, w1: Int, e: IntArray): String? {
        val at = e.indices.firstOrNull { MotionSim.eased(w0, w1 - w0, e[it]) !in 0..pitch } ?: return null
        return "scale at height ${MotionSim.eased(w0, w1 - w0, e[at])} at step $at: 0..$pitch, the table's pitch"
    }

    /**
     * §8.5 `scale`: the segment's one row at the height [h] = H(t) of its pitch P, in the box of panel rows [[y], [y] + P) held
     * at its top, centre or bottom ([anchor]). Drawn row o of 0..h − 1 shows the box's row ⌊(2o + 1)·P / (2h)⌋ (§6.6's map).
     * Only the drawn rows inside the area are visited: with none — the row outside the area, or a height of 0 — nothing is
     * read and nothing drawn.
     */
    fun rowScaled(buf: ByteArray, stride: Int, area: Rect, r: Rows, x: Int, y: Int, lvl: Int, h: Int, anchor: Int) {
        val rec = r.rows[0] ?: return
        val top = MotionSim.anchoredY(y, r.pitch, h, anchor)
        val first = maxOf(0, area.y - top); val end = minOf(h, area.bottom - top)
        if (first >= end) return
        rowByMap(buf, stride, area, r, rec, x, top + first, lvl, IntArray(end - first) { MotionSim.scaledRow(first + it, r.pitch, h) })
    }

    /**
     * One plain row by a row map: panel row [top] + k, inside [area], shows the row [map]`[k]` of the record's origin. The items
     * in record order, in their own columns clipped to [area], a RUN's glyphs in pen order: a glyph's and a PIECE's pixels
     * through [lut2] with a source 0 not drawn, a FILL ⌊L·lvl / 15⌋, 0 too, over the rows it covers. A row no item covers
     * keeps the panel's pixels.
     */
    private fun rowByMap(buf: ByteArray, stride: Int, area: Rect, r: Rows, rec: RowRecord, x: Int, top: Int, lvl: Int, map: IntArray) {
        fun ink(px: ByteArray, w: Int, h: Int, x0: Int, y0: Int, lut: IntArray) {
            val xa = maxOf(area.x, x0); val xb = minOf(area.right, x0 + w)
            for (k in map.indices) if (map[k] - y0 in 0 until h) for (xx in xa until xb) {
                val v = px[(map[k] - y0) * w + (xx - x0)].toInt()
                if (v != 0) setNib(buf, stride, xx, top + k, lut[v])
            }
        }
        rec.items.forEach { item ->
            val lut = lut2(item.level, lvl)
            when (item) {
                is RowItem.Run -> item.codes.forEachIndexed { k, c ->
                    if (c != 0 && c != 32) r.glyphs[item.font]!![c]!!.let { ink(it.px, it.w, it.h, x + item.pens[k], item.y, lut) }
                }
                is RowItem.Piece -> ink(item.img.px, item.img.w, item.img.h, x + item.x, item.y, lut)
                is RowItem.Fill -> for (k in map.indices) if (map[k] - item.y in 0 until item.h)
                    Rect(x + item.x, top + k, item.w, 1).intersect(area)?.let { row -> fill(buf, stride, row, item.level * lvl / 15) }
            }
        }
    }

    /** §8.5 the budget term of GLYPHS ROWS: over every row the segment names (the cull not counted) 64 + its items' terms —
     *  RUN 64 + Σ over codes other than 0 and 32 of 16·Lg + 10·g + 64 (over the code's glyph and, with role 1 or 2 and
     *  N ≥ 1, the alphabet's in the RUN's font), PIECE 16·L + 10·w·h + 64, FILL min(w, Wa)·min(h, Ha) + 64; with [box]
     *  (role 1) each such code adds min(max(adv, 0), Wa)·min(h, Ha) + 372, h the record's band height. */
    fun rowsCost(r: Rows, wa: Long, ha: Long, box: Boolean = false): Long = r.rows.sumOf { rec ->
        if (rec == null) 0L else 64L + rec.items.sumOf { item ->
            when (item) {
                is RowItem.Run -> 64L + item.codes.indices.filter { item.codes[it] != 0 && item.codes[it] != 32 }.sumOf { k ->
                    val font = r.glyphs[item.font]!!
                    val gs = (listOf(item.codes[k]) + (r.alphabet?.filter { it != 32 } ?: emptyList())).map { font[it]!! }
                    16L * gs.maxOf { it.rle } + 10L * gs.maxOf { it.w * it.h } + 64 +
                        (if (box) minOf(maxOf(item.advs[k], 0).toLong(), wa) * minOf(rec.h.toLong(), ha) + BOX_SETUP else 0L)
                }
                is RowItem.Piece -> 16L * item.rle + 10L * item.img.w * item.img.h + 64
                is RowItem.Fill -> minOf(item.w.toLong(), wa) * minOf(item.h.toLong(), ha) + 64
            }
        }
    }

    /** §8.5: what `scale` adds to its segment's term, whatever its heights: the row map, 64 + 4·min(P, Ha), where the one row names a
     *  record, else nothing. */
    fun scaleCost(r: Rows, ha: Long): Long = if (r.rows[0] == null) 0L else 64 + 4 * minOf(r.pitch.toLong(), ha)

    // ------------------------------------------------------------------------------------------- helpers
    /** cfw_texture_make_lut (§2's v1 LUT): level bits 0–3, bit 5 inverse. */
    fun lut(options: Int): IntArray = IntArray(16) { i -> ((if (options and 0x20 != 0) 15 - i else i) * (options and 15)) / 15 }

    // the three by rows ([PixelLoops]), the same nibbles written
    fun fill(buf: ByteArray, stride: Int, r: Rect, level: Int) = PixelLoops.current().fill(buf, stride, r, level)

    /** [r] of [from] into the same place of [to]. */
    fun copy(from: ByteArray, to: ByteArray, stride: Int, r: Rect) = PixelLoops.current().copy(from, to, stride, r)

    /** §14.2: the decay map for the decay byte [fs] (f = bits 4–7, s = bits 0–3) — D(v) = max(0, ⌊v·f / 16⌋ − s) for each
     *  level v. */
    fun decayLevels(fs: Int): IntArray {
        val f = (fs shr 4) and 15; val s = fs and 15
        return IntArray(16) { v -> maxOf(0, v * f / 16 - s) }
    }

    /** §14.2 the pass: every pixel of [r] (inside the panel) through D — two pixels a byte through the byte table built
     *  once a call from D (entry b = D(b >> 4) << 4 | D(b & 15)), a nibble at an odd edge. */
    fun decay(buf: ByteArray, stride: Int, r: Rect, fs: Int) {
        val d = decayLevels(fs)
        val tab = ByteArray(256) { b -> ((d[b shr 4] shl 4) or d[b and 15]).toByte() }
        for (y in r.y until r.bottom) {
            val row = y * stride
            var x = r.x
            if (x and 1 == 1 && x < r.right) {
                val i = row + (x shr 1); val b = buf[i].toInt() and 0xFF
                buf[i] = ((b and 0xF0) or d[b and 15]).toByte(); x++
            }
            while (x + 1 < r.right) { val i = row + (x shr 1); buf[i] = tab[buf[i].toInt() and 0xFF]; x += 2 }
            if (x < r.right) {
                val i = row + (x shr 1); val b = buf[i].toInt() and 0xFF
                buf[i] = ((d[b shr 4] shl 4) or (b and 0x0F)).toByte()
            }
        }
    }

    /** [r] of [buf] as levels, row-major. */
    fun grab(buf: ByteArray, stride: Int, r: Rect): ByteArray = PixelLoops.current().grab(buf, stride, r)

    const val MODEL_UNIFORM = 0; const val MODEL_RADIAL = 1; const val MODEL_RANDOM = 2
    /** §12.7 (bit 17): model 3, the fall; aux1 bit 7 its edges. */
    const val MODEL_FALL = 3; const val FALL_EDGES = 0x80
    /** §12.2: 0x11 `new` attached; §12.3 a profile's n and entry bounds. */
    const val VAC_ATTACHED = 0x11
    const val PROFILE_N_MAX = 128; const val PROFILE_P_MAX = 4095
    /** §8.4 row item types; §8.5 ROWS' roles (aux1 bits 8–9: 0 plain, 1 out, 2 in). */
    const val ROW_RUN = 1; const val ROW_PIECE = 2; const val ROW_FILL = 3
    const val ROLE_PLAIN = 0; const val ROLE_OUT = 1; const val ROLE_IN = 2
    /** §8.5 segment opt bit 3 `box` (ROWS, role 1); its budget term's setup, M0's 5.8 µs a box at 64 u a µs rounded up
     *  (371.2 → 372, `FIRMWARE.md` §8.5). */
    const val ROWS_BOX = 0x08
    /** §8.5 ROWS opt bit 0, `scale`: the row at a height w0..w1 of the pitch (role 0, m = 1 only). */
    const val ROWS_SCALE = 0x01
    const val BOX_SETUP = 372L
    /** §7.6 a font: a 224-entry v2 table, 448 B. */
    const val FONT_TABLE = 448

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun s16(b: ByteArray, i: Int) = u16(b, i).toShort().toInt()
    fun nib(buf: ByteArray, stride: Int, x: Int, y: Int): Int {
        val b = buf[y * stride + (x shr 1)].toInt() and 0xFF
        return if (x and 1 == 0) b shr 4 else b and 0x0F
    }
    fun setNib(buf: ByteArray, stride: Int, x: Int, y: Int, v: Int) {
        val i = y * stride + (x shr 1)
        val b = buf[i].toInt() and 0xFF
        buf[i] = (if (x and 1 == 0) (v shl 4) or (b and 0x0F) else (b and 0xF0) or v).toByte()
    }
}
