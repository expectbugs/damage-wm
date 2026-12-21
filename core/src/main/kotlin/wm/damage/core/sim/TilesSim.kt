package wm.damage.core.sim

import wm.damage.core.geom.Rect

/**
 * `FIRMWARE.md` §13.3–§13.7 (DamageCaps bit 18): TILES, verb 9, on ONE lens as the simulator models it — the tile record's
 * walk, the grid, the mask's TAKE and its old-lit bit, the schedule (random, sweep, radial), the tile pass (standing,
 * landed with LAND and GLOW, cleared) and the specks (§13.7: the four paths, the dot, the streak and the fragment, old, new
 * and star specks, depth, `sb` and `vb`), with §13.2's sine table, sin, cos and sm; on a build that takes LINES (bit 19) also
 * the bolt-column schedule (§13.5) and the overlay (§13.8, drawn by [LinesSim]). Written from §13's text alone, never from the fork's C.
 * Stateless but for [Mask], which [MotionSim] keeps one of a lens. Arithmetic is §13.2's: products, sums and keys in Long,
 * `>>` the floor, `/` truncating, a hash §7.6's, "mod" of a hash its unsigned remainder.
 *
 * Without bit 19 the streak, the bolt-column schedule and the overlay are refused (5, §13.10).
 */
object TilesSim {

    const val RECORD_BYTES = 48
    /** §13.8: the overlay segment, a version-2 segment's 40 B. */
    const val OVERLAY_BYTES = 40
    /** §13.3: flags bit 0 TAKE · 1 USE · 2 LAND · 3 OLD · 4 NEW · 5 GLOW · 6 GLOW ALL · 7 zero. */
    const val TAKE = 0x01; const val USE = 0x02; const val LAND = 0x04; const val OLD = 0x08; const val NEW = 0x10
    const val GLOW = 0x20; const val GLOW_ALL = 0x40
    /** §13.3 form bits 0–1 the schedule. */
    const val RANDOM = 0; const val SWEEP = 1; const val RADIAL = 2; const val BOLT_COLUMN = 3
    /** §13.3 form bits 2–3 the path. */
    const val FLOCK = 0; const val DRIFT = 1; const val RADIAL_PATH = 2; const val TWINKLE = 3
    /** §13.3 form bits 4–5 the draw. */
    const val DOT = 0; const val STREAK = 1; const val FRAGMENT = 2
    /** §13.3: `ov`'s "none". */
    const val OV_NONE = 0xFFFF
    /** §13.3: T_n ≤ 19,200 (tw·th ≥ 16 inside 640 × 480). */
    const val MAX_TILES = 19_200

    /** The tile record (§13.3's table), as walked; [overlay] the LINES segment `ov` names, its record walked (§13.8). */
    class Record(val tw: Int, val th: Int, val flags: Int, val form: Int, val lift0: Int, val land0: Int, val span: Int, val jit: Int,
                 val lag: Int, val lspan: Int, val cx: Int, val cy: Int, val life: Int, val nlife: Int, val flight: Int, val lv: Int,
                 val sw: Int, val sh: Int, val m: Int, val slag: Int, val dep: Int, val g: Int, val ov: Int, val sb: Int, val vb: Int,
                 val p: IntArray, val overlay: MotionSim.Seg? = null) {
        val schedule: Int get() = form and 3
        val path: Int get() = (form shr 2) and 3
        val draw: Int get() = (form shr 4) and 3
        fun has(bit: Int) = flags and bit != 0
    }

    /** §13.3's walk of the 48 B at [off] (every rule 5): null for a record outside the cache or breaking a rule, in the
     *  table's order, the overlay segment and its record (§13.8) last. The streak, the bolt column and an overlay need bit 19
     *  ([lines]); [perLens]: the track carries an area a lens, so the overlay's xR and dxR are read. */
    fun walk(cache: ByteArray, off: Int, lines: Boolean, perLens: Boolean): Record? = read(cache, off, lines, perLens).first

    /** The rule [walk] refuses the record at [off] by, in words (null: taken) — the DSL's message. */
    fun refusal(cache: ByteArray, off: Int, lines: Boolean, perLens: Boolean): String? = read(cache, off, lines, perLens).second

    private fun read(cache: ByteArray, off: Int, lines: Boolean, perLens: Boolean): Pair<Record?, String?> {
        fun no(why: String) = null to why
        if (off < 0 || off + RECORD_BYTES > cache.size) return no("its 48 B leave the cache")
        fun u8(i: Int) = cache[off + i].toInt() and 0xFF
        fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        fun s16(i: Int) = u16(i).toShort().toInt()
        val tw = u8(0); val th = u8(1)
        if (tw !in SIDES || th !in SIDES || tw * th < 16) return no("tw $tw · th $th: each 2, 4 or 8 with tw·th ≥ 16")
        val flags = u8(2)
        if (flags and 0x80 != 0) return no("flags bit 7 set")
        if (flags and TAKE != 0 && flags and USE != 0) return no("TAKE and USE both")
        if (flags and NEW != 0 && flags and LAND == 0) return no("NEW without LAND")
        if (flags and GLOW_ALL != 0 && flags and GLOW == 0) return no("GLOW ALL without GLOW")
        val form = u8(3)
        val sched = form and 3; val path = (form shr 2) and 3; val draw = (form shr 4) and 3
        if (form and 0xC0 != 0) return no("form bits 6–7 set")
        if (sched == BOLT_COLUMN && !lines) return no("the bolt column needs bit 19")
        if (draw == 3) return no("draw 3")
        if (draw == STREAK && !lines) return no("the streak needs bit 19")
        if (path == TWINKLE && draw != DOT) return no("twinkle takes only the dot")
        if (draw == FRAGMENT && (flags and NEW == 0 || flags and OLD != 0)) return no("the fragment needs NEW and no OLD")
        val cx = s16(12); val cy = s16(14)
        if (sched == SWEEP && (cx !in -128..127 || cy !in -128..127)) return no("a sweep's cx $cx / cy $cy outside −128..127")
        if (sched == BOLT_COLUMN && (cx < 0 || cy < 0)) return no("a bolt column's weights cx $cx / cy $cy below 0")
        if (sched == RANDOM && (cx != 0 || cy != 0)) return no("random with cx $cx / cy $cy (0)")
        val life = u8(16); val nlife = u8(17); val flight = u8(18)
        if (life == 0 || nlife == 0 || flight == 0) return no("life $life / nlife $nlife / flight $flight: each 1..255")
        val sw = u8(20); val sh = u8(21); val m = u8(22); val slag = u8(23)
        if (sw !in 1..4 || sh !in 1..4) return no("sw $sw / sh $sh: each 1..4")
        if (if (path == TWINKLE) m !in 1..4 else m != 1) return no("m $m: 1..4 with twinkle, else 1")
        if (if (draw == STREAK) slag == 0 else slag != 0) return no("slag $slag: 1..255 with a streak, else 0")
        val dep = u8(24); val g = u8(25)
        if (dep and 0xC0 != 0 || (dep shr 4) and 3 == 3) return no("dep 0x${dep.toString(16)}: bits 6–7 zero, mode 3 refused")
        if (if (flags and GLOW != 0) g !in 1..15 else g != 0) return no("G $g: 1..15 with GLOW, else 0")
        val ov = u16(26)
        if (ov != OV_NONE && !lines) return no("ov 0x${ov.toString(16)}: an overlay needs bit 19")
        val vb = u16(30)
        if (draw != STREAK && vb != 0) return no("vb $vb without a streak (0)")
        val p = IntArray(8) { s16(32 + 2 * it) }
        // every P a path does not use is 0; radial's P3 0..4096 and its P5 0 or 1
        val unused = when (path) { FLOCK -> 8; DRIFT, RADIAL_PATH -> 6; else -> 0 }
        for (i in unused until 8) if (p[i] != 0) return no("P$i ${p[i]}, which path $path does not use (0)")
        if (path == RADIAL_PATH && (p[3] !in 0..4096 || p[5] !in 0..1)) return no("radial's P3 ${p[3]} (0..4096) / P5 ${p[5]} (0 or 1)")
        val (overlay, why) = if (ov == OV_NONE) null to null else readOverlay(cache, ov * 4, perLens)
        if (why != null) return no(why)
        // §13.5: the bolt column takes its channel from an overlay that is a BOLT whose start does not move
        if (sched == BOLT_COLUMN) {
            if (overlay == null || overlay.kind != LinesSim.BOLT) return no("a bolt column without a BOLT overlay")
            if (overlay.dxL != 0 || overlay.dxR != 0 || overlay.dy != 0) return no("a bolt column whose overlay's start moves")
        }
        return Record(tw, th, flags, form, u16(4), u16(6), u8(8), u8(9), u8(10), u8(11), cx, cy, life, nlife, flight, u8(19),
            sw, sh, m, slag, dep, g, ov, u16(28), vb, p, overlay) to null
    }

    /** §13.8 the overlay segment at byte [off] (every rule 5): 40 B inside the cache, verb 10, a LINES segment's fields (kind 0
     *  or 1, opt bit 7 alone, h1 and the anchor 0), its steps, ease, table, prefs and reserved bytes 0, and its record. Its eased
     *  ranges are the caller's (they run over TILES' steps). On a track of one rect set xR and dxR are not read (§5.4). */
    private fun readOverlay(cache: ByteArray, off: Int, perLens: Boolean): Pair<MotionSim.Seg?, String?> {
        fun no(why: String) = null to why
        if (off + OVERLAY_BYTES > cache.size) return no("the overlay segment's 40 B leave the cache")
        val s = MotionSim.Seg(cache.copyOfRange(off, off + OVERLAY_BYTES))
        if (s.verb != MotionSim.LINES || (s.kind != LinesSim.MESH && s.kind != LinesSim.BOLT)) return no("the overlay's verb ${s.verb} / kind ${s.kind}: LINES, 0 or 1")
        if (s.steps != 0 || s.ease != 0 || s.table != 0 || s.raw[30].toInt() != 0 || s.raw[31].toInt() != 0) return no("the overlay's steps, ease, table and prefs are 0")
        if (s.opt and 0x7F != 0 || s.h1 != 0 || s.anchor != 0 || s.raw[21].toInt() != 0 || s.raw[29].toInt() != 0) return no("the overlay's opt bits, h1, anchor and reserved bytes")
        if (!perLens) { s.xR = s.xL; s.dxR = s.dxL }
        LinesSim.refusal(cache, s.src * 4, s.kind)?.let { return no("the overlay's record: $it") }
        s.lines = LinesSim.walk(cache, s.src * 4, s.kind)
        return s to null
    }

    /** §13.3: S's three legal sides. */
    private val SIDES = setOf(2, 4, 8)

    /** §13.3 the grid on a lens over the area (l, t, Wa, Ha): cols = ⌈Wa / tw⌉, rows = ⌈Ha / th⌉; §13.4 compares all six. */
    data class Grid(val l: Int, val t: Int, val tw: Int, val th: Int, val cols: Int, val rows: Int) {
        val count: Int get() = cols * rows
        /** Tile p's pixels inside [area]: [l + c·tw, l + (c + 1)·tw) × [t + r·th, t + (r + 1)·th) clipped to it. */
        fun tile(area: Rect, p: Int): Rect {
            val c = p % cols; val r = p / cols
            val x0 = l + c * tw; val y0 = t + r * th
            return Rect(x0, y0, minOf(x0 + tw, area.right) - x0, minOf(y0 + th, area.bottom) - y0)
        }
    }

    fun grid(area: Rect, tw: Int, th: Int) = Grid(area.x, area.y, tw, th, (area.w + tw - 1) / tw, (area.h + th - 1) / th)

    /** §13.4: a lens's one mask — a bit a tile, the grid it was taken on, the taken mark. */
    class Mask {
        val bits = BooleanArray(MAX_TILES)
        var grid: Grid? = null
        var taken = false
        /** §13.4: at every release point and at boot (a new mask). */
        fun clear() { taken = false }
    }

    /** §13.4 TAKE: each tile's bit set to whether any of its pixels in [buf] (the base picture over the area) is not 0, the
     *  grid stored, the mask marked taken — overwriting it whole. */
    fun take(mask: Mask, buf: ByteArray, stride: Int, area: Rect, g: Grid) {
        for (p in 0 until g.count) mask.bits[p] = lit(buf, stride, g.tile(area, p))
        mask.grid = g
        mask.taken = true
    }

    /** §13.3: a tile is lit in a picture when any of its pixels there is not 0. */
    fun lit(buf: ByteArray, stride: Int, r: Rect): Boolean {
        for (y in r.y until r.bottom) for (x in r.x until r.right) if (EffectsSim.nib(buf, stride, x, y) != 0) return true
        return false
    }

    /** §13.4 the old-lit bit of tile [p]: with TAKE or USE, the mask's bit when it is taken and its grid equals [g]; else 0. */
    fun oldLit(mask: Mask, rec: Record, g: Grid, p: Int): Boolean =
        (rec.has(TAKE) || rec.has(USE)) && mask.taken && mask.grid == g && mask.bits[p]

    /** §13.5 the bolt column's channel on a lens: for each tile row the least and greatest x (px) of the endpoints of every
     *  segment whose y range meets the row's, null where none does. The channel is the overlay's main one at phase 0 and
     *  whole, seeded by [sigma] (the overlay's), its x on the right lens taken after the bd shift. */
    fun column(rec: Record, g: Grid, sigma: Int, left: Boolean): Array<LongRange?> {
        val o = rec.overlay!!; val bolt = o.lines as LinesSim.Bolt
        val n = LinesSim.channel(bolt, if (left) o.xL else o.xR, o.y, LinesSim.s16(o.aux0), LinesSim.s16(o.aux1), sigma, 0)
        val bd = if (left) 0L else 16L * bolt.bd
        val xs = LongArray(n.x.size) { (n.x[it] + bd) shr 4 }; val ys = LongArray(n.y.size) { n.y[it] shr 4 }
        return Array(g.rows) { r ->
            val top = r.toLong() * g.th; val end = top + g.th
            var lo = Long.MAX_VALUE; var hi = Long.MIN_VALUE
            for (k in 0 until xs.size - 1) if (minOf(ys[k], ys[k + 1]) < end && maxOf(ys[k], ys[k + 1]) >= top) {
                lo = minOf(lo, xs[k], xs[k + 1]); hi = maxOf(hi, xs[k], xs[k + 1])
            }
            if (lo > hi) null else lo..hi
        }
    }

    /** §13.5 the schedule of tile p — its key ζ_p, lift_p and land_p, functions of σ, p, the grid, the record and, for the
     *  bolt column, its [channel] on this lens. */
    class Schedule(private val rec: Record, private val g: Grid, private val sigma: Int, private val channel: Array<LongRange?>? = null) {
        private fun cxp(c: Int) = c.toLong() * g.tw + g.tw / 2
        private fun cyp(r: Int) = r.toLong() * g.th + g.th / 2
        private val corners = listOf(0 to 0, g.cols - 1 to 0, 0 to g.rows - 1, g.cols - 1 to g.rows - 1)
        private fun pi(c: Int, r: Int) = cxp(c) * rec.cx + cyp(r) * rec.cy
        private fun rho(c: Int, r: Int): Long {
            val dx = kotlin.math.abs(cxp(c) - rec.cx); val dy = kotlin.math.abs(cyp(r) - rec.cy)
            return maxOf(dx, dy) + ((3 * minOf(dx, dy)) shr 3)
        }
        private val piMin = corners.minOf { (c, r) -> pi(c, r) }
        private val piMax = corners.maxOf { (c, r) -> pi(c, r) }
        private val rhoMax = corners.maxOf { (c, r) -> rho(c, r) }

        fun key(p: Int): Long {
            val c = p % g.cols; val r = p / g.cols
            return when (rec.schedule) {
                RANDOM -> (EffectsSim.h3(sigma, p, 0) and 4095).toLong()
                SWEEP -> if (piMax == piMin) 0L else ((pi(c, r) - piMin) * 4095) / (piMax - piMin)
                RADIAL -> if (rhoMax == 0L) 0L else (rho(c, r) * 4095) / rhoMax
                else -> {
                    val on = channel!![r] ?: return 4095
                    val x = cxp(c)
                    val delta = if (x < on.first) on.first - x else if (x > on.last) x - on.last else 0L
                    minOf(4095L, rec.cx * (r.toLong() * g.th) + rec.cy * delta)
                }
            }
        }
        private fun jit(p: Int) = EffectsSim.umod(EffectsSim.h3(sigma, p, 1), rec.jit + 1).toLong()
        fun lift(p: Int): Long = rec.lift0 + ((key(p) * rec.span) shr 12) + jit(p)
        fun land(p: Int): Long = maxOf(lift(p) + rec.lag, rec.land0 + ((key(p) * rec.lspan) shr 12) + jit(p))
    }

    /** §13.6 step 2, the tile pass at τ on this lens, tiles in index order: standing (old lit and τ < lift_p) — none of its
     *  pixels written; landed (LAND and τ ≥ land_p) — the shadow's pixels at the same place, and with GLOW over a tile new
     *  lit, or GLOW ALL, while α = τ − land_p < G each pixel v → v + ((15 − v)·(G − α)) / G; else cleared (every pixel 0).
     *  [oldLit] answers tile p's old-lit bit. Returns the step's standing bitmap (a bit a tile), which the specks read. */
    fun pass(buf: ByteArray, stride: Int, shadow: ByteArray?, area: Rect, g: Grid, rec: Record, s: Schedule, tau: Long,
             oldLit: (Int) -> Boolean): BooleanArray {
        val standing = BooleanArray(g.count) { p -> oldLit(p) && tau < s.lift(p) }
        for (p in 0 until g.count) {
            if (standing[p]) continue
            val r = g.tile(area, p)
            if (rec.has(LAND) && tau >= s.land(p)) {
                val sh = shadow ?: error("§13.6: a landed tile reads the live shadow, which this present does not name")
                EffectsSim.copy(sh, buf, stride, r)
                val alpha = tau - s.land(p)
                if (rec.has(GLOW) && (rec.has(GLOW_ALL) || lit(sh, stride, r)) && alpha < rec.g) {
                    val up = IntArray(16) { v -> v + ((15 - v) * (rec.g - alpha.toInt())) / rec.g }
                    for (y in r.y until r.bottom) for (x in r.x until r.right) EffectsSim.setNib(buf, stride, x, y, up[EffectsSim.nib(buf, stride, x, y)])
                }
            } else EffectsSim.fill(buf, stride, r, 0)
        }
        return standing
    }

    // ------------------------------------------------------------------------------------------------ §13.2 the sine table
    /** §13.2: S[i] = ⌊16,384·sin(π·i / 512) + ½⌋, i = 0..256 (Q14; its 514 B little-endian s16 have CRC-32 0x38A3AE55). In
     *  IEEE double no entry lies within 0.0003 of a half, so every correct double `sin` gives this table. */
    val SINE: IntArray = IntArray(257) { i -> kotlin.math.floor(16_384.0 * kotlin.math.sin(Math.PI * i / 512.0) + 0.5).toInt() }

    /** §13.2 sin(a), a in 1/1024 turn taken mod 1024 (`& 1023` of the 64-bit value): with a' = a & 1023, q = a' >> 8 and
     *  i = a' & 255 — S[i], S[256 − i], −S[i], −S[256 − i] for q = 0..3. */
    fun sin(a: Long): Long {
        val a1 = (a and 1023).toInt(); val i = a1 and 255
        return when (a1 shr 8) { 0 -> SINE[i]; 1 -> SINE[256 - i]; 2 -> -SINE[i]; else -> -SINE[256 - i] }.toLong()
    }

    /** §13.2 cos(a) = sin(a + 256). */
    fun cos(a: Long): Long = sin(a + 256)

    /** §13.2 sm(u), u 0..4096: (((u·u) >> 12)·(12,288 − 2u)) >> 12 — sm(0) = 0, sm(4096) = 4096. */
    fun sm(u: Long): Long = (((u * u) shr 12) * (12_288 - 2 * u)) shr 12

    /** §13.2: every position is clamped to −2^24..2^24 when it is formed (flock's C and T, every Q, a radial star's home);
     *  an offset added at the draw (the depth shift) is not clamped again. */
    private const val POS_LIM = 1L shl 24
    private fun clamp(v: Long): Long = v.coerceIn(-POS_LIM, POS_LIM)

    // ----------------------------------------------------------------------------------------------------- §13.7 the specks
    /** §13.7: a free star q uses the key p* = 0x40000000 + q in place of p. */
    const val STAR_KEY = 0x40000000

    /**
     * §13.7, the specks of one step at τ on this lens, drawn after the tile pass ([standing] its bitmap): stars q = 0..S − 1
     * first, then tiles in index order, a tile's old speck before its new one. A speck whose level ℓ is 0 draws nothing; each
     * that draws counts one, and once the record's `sb` have drawn no further speck draws this step; the streaks' visits stop at
     * 16·`vb` a step, part-way through one. Every pixel written lies inside the area and on no standing tile, as max(its value, the ink). [density] is w0, [stars] w1 (S), [lvl] the eased
     * level lvl(j) (the stars'), [right] the right lens (the one depth shifts), [oldLit] tile p's old-lit bit; [shadow] the
     * live shadow, read only under LAND (a new speck's new-lit test and the fragment's source: NEW needs LAND).
     */
    fun specks(buf: ByteArray, stride: Int, shadow: ByteArray?, area: Rect, g: Grid, rec: Record, s: Schedule, sigma: Int, tau: Long,
               density: Int, stars: Int, lvl: Int, right: Boolean, standing: BooleanArray, oldLit: (Int) -> Boolean) {
        val paths = Paths(rec, g, area, sigma, tau)
        val hi = (rec.lv and 15).toLong(); val lo = (rec.lv shr 4).toLong()
        val life = rec.life.toLong(); val nlife = rec.nlife.toLong()
        var room = rec.sb
        val put = ink(buf, stride, area, g, standing)
        val streaks = LinesSim.Pen(area, rec.vb, put)
        // one speck of key [key] (tile p, or a star's p*) at age [a] and level [l]: false once sb have drawn (the step stops)
        fun speck(key: Int, p: Int, a: Long, l: Long, isNew: Boolean): Boolean {
            if (l == 0L) return true
            if (room == 0) return false
            room--
            val dx = if (right) 16 * depth(rec, sigma, key, a, isNew) else 0L
            val qs = paths.at(key, p, a, isNew)
            if (rec.draw == STREAK) {
                // the line from Q(a_t) to Q(a) at ℓ, a_t = a − slag and never past the speck's birth: the tail behind where it came from
                val tail = paths.at(key, p, maxOf(a - rec.slag, if (isNew) -nlife else 0L), isNew)[0]
                streaks.line(tail.first + dx, tail.second, qs[0].first + dx, qs[0].second, l.toInt())
            } else if (rec.draw == FRAGMENT) {
                // the shadow's tile p, its pixels inside the area, top-left at (l + (Qx >> 4) − tw/2, t + (Qy >> 4) − th/2),
                // through make_lut(ℓ); a source 0 is not drawn
                val src = g.tile(area, p); val lut = EffectsSim.lut(l.toInt())
                val x0 = area.x + ((qs[0].first + dx) shr 4) - g.tw / 2; val y0 = area.y + (qs[0].second shr 4) - g.th / 2
                for (y in src.y until src.bottom) for (x in src.x until src.right) {
                    val v = EffectsSim.nib(shadow!!, stride, x, y)
                    if (v != 0) put(x0 + (x - src.x), y0 + (y - src.y), lut[v])
                }
            } else for (q in qs) {
                // the dot: a sw × sh block at ℓ, top-left (l + (Qx >> 4) − ((sw − 1) >> 1), t + (Qy >> 4) − ((sh − 1) >> 1))
                val x0 = area.x + ((q.first + dx) shr 4) - ((rec.sw - 1) shr 1); val y0 = area.y + (q.second shr 4) - ((rec.sh - 1) shr 1)
                for (yy in 0 until rec.sh) for (xx in 0 until rec.sw) put(x0 + xx, y0 + yy, l.toInt())
            }
            return true
        }
        for (q in 0 until stars) {
            val key = STAR_KEY + q
            val a = (tau + EffectsSim.umod(EffectsSim.h3(sigma, key, 1), rec.life)) % life
            // a star's level is the old speck's, then ⌊ℓ·lvl(j) / 15⌋
            if (!speck(key, -1, a, ((hi * (life - a) + lo * a) / life) * lvl / 15, false)) return
        }
        if (!rec.has(OLD) && !rec.has(NEW)) return
        for (p in 0 until g.count) {
            if ((EffectsSim.h3(sigma, p, 3) and 255) >= density) continue          // kept_p = (H3(σ, p, 3) & 255) < density
            if (rec.has(OLD) && oldLit(p)) {
                val a = tau - s.lift(p)                                             // old: 0 ≤ τ − lift_p < life, fading
                if (a in 0 until life && !speck(p, p, a, (hi * (life - a) + lo * a) / life, false)) return
            }
            if (rec.has(NEW) && lit(shadow!!, stride, g.tile(area, p))) {
                val a = tau - s.land(p)                                             // new: −nlife ≤ τ − land_p < 0, brightening
                if (a in -nlife until 0 && !speck(p, p, a, (hi * (nlife + a) - lo * a) / nlife, true)) return
            }
        }
    }

    /** §13.6 step 3's write, the specks' and the overlay's: inside the area, on no standing tile, max(the pixel's value, the ink);
     *  an ink of 0 is not written. */
    private fun ink(buf: ByteArray, stride: Int, area: Rect, g: Grid, standing: BooleanArray): (Long, Long, Int) -> Unit = put@{ x, y, v ->
            if (v == 0 || x < area.x || x >= area.right || y < area.y || y >= area.bottom) return@put
            val xi = x.toInt(); val yi = y.toInt()
            if (standing[((yi - area.y) / g.th) * g.cols + (xi - area.x) / g.tw]) return@put
            if (EffectsSim.nib(buf, stride, xi, yi) < v) EffectsSim.setNib(buf, stride, xi, yi, v)
    }

    /** §13.8 the overlay, drawn after the specks: [rec]'s LINES segment at TILES' step — [e] its E, [tau] the clock, [sigma] the
     *  overlay's own seed — with its record's own visits, its pixels on no [standing] tile. */
    fun overlay(buf: ByteArray, stride: Int, area: Rect, g: Grid, rec: Record, sigma: Int, tau: Long, e: Int, left: Boolean, standing: BooleanArray) {
        val o = rec.overlay ?: return
        val r = o.lines!!
        LinesSim.draw(LinesSim.Pen(area, r.vb, ink(buf, stride, area, g, standing)), o, r, MotionSim.eased(if (left) o.xL else o.xR, if (left) o.dxL else o.dxR, e),
            MotionSim.eased(o.y, o.dy, e), MotionSim.eased(o.lvl0, o.lvl1 - o.lvl0, e), e, tau, sigma, left)
    }

    /** §13.7's depth δ (px) of a speck on the right lens: mode 0 none (D unread); 1 (H3(σ, key, 5) mod (2D + 1)) − D; 2
     *  −(D·|a|) / L, L = nlife for a new speck, else life. */
    private fun depth(rec: Record, sigma: Int, key: Int, a: Long, isNew: Boolean): Long {
        val d = (rec.dep and 15).toLong()
        return when ((rec.dep shr 4) and 3) {
            1 -> EffectsSim.umod(EffectsSim.h3(sigma, key, 5), (2 * d + 1).toInt()) - d
            2 -> -(d * kotlin.math.abs(a)) / (if (isNew) rec.nlife else rec.life)
            else -> 0L
        }
    }

    /** §13.7's paths at τ: Q(a) in 1/16 px relative to the area's origin on this lens — one position, or twinkle's m spots
     *  for a tile's speck. Flock's cloud (C, β, Rx, Ry) depends on τ alone and is formed once a step. */
    private class Paths(private val rec: Record, private val g: Grid, area: Rect, private val sigma: Int, private val tau: Long) {
        private val wa = area.w; private val ha = area.h
        private val p = LongArray(8) { rec.p[it].toLong() }
        private val cX = clamp(16 * p[0] + ((16 * p[2] * cos(p[3] * tau)) shr 14))
        private val cY = clamp(16 * p[1] + ((8 * p[2] * sin(2 * p[3] * tau)) shr 14))
        private val beta = (p[7] * sin(2 * p[3] * tau)) shr 14
        private val rx = (16 * p[4] * (4096 + beta)) shr 12
        private val ry = (16 * p[4] * (4096 - beta)) shr 12

        /** Tile p's home H_p = (16·c·tw + 8·tw, 16·r·th + 8·th). */
        private fun home(t: Int): Pair<Long, Long> =
            (16L * (t % g.cols) * g.tw + 8 * g.tw) to (16L * (t / g.cols) * g.th + 8 * g.th)

        /** A star's home on the area from the hash [h]: (16·((h & 0xFFFF) mod Wa) + 8, 16·((h >> 16) mod Ha) + 8). */
        private fun spot(h: Int): Pair<Long, Long> = (16L * ((h and 0xFFFF) % wa) + 8) to (16L * ((h ushr 16) % ha) + 8)

        fun at(key: Int, t: Int, a: Long, isNew: Boolean): List<Pair<Long, Long>> {
            val star = t < 0
            val h = EffectsSim.h3(sigma, key, 4)
            return when (rec.path) {
                FLOCK -> {
                    val rho = (h and 4095).toLong(); val alpha = ((h ushr 12) and 1023).toLong()
                    val theta = alpha + ((tau * p[5] * (4096 + ((p[6] * (4096 - rho)) shr 12))) shr 12)
                    val tx = clamp(cX + ((((rx * rho) shr 12) * cos(theta)) shr 14))
                    val ty = clamp(cY + ((((ry * rho) shr 12) * sin(theta)) shr 14))
                    if (star) listOf(tx to ty) else {
                        val (hx, hy) = home(t)
                        val s = sm(minOf(kotlin.math.abs(a), rec.flight.toLong()) * 4096 / rec.flight)
                        listOf(clamp(hx + (((tx - hx) * s) shr 12)) to clamp(hy + (((ty - hy) * s) shr 12)))
                    }
                }
                DRIFT -> {
                    val (hx, hy) = if (star) spot(EffectsSim.h3(sigma, key, 2)) else home(t)
                    val kappa = 4096 + ((p[2] * ((h and 4095) - 2048)) shr 11)
                    val phi = ((h ushr 16) and 1023).toLong(); val theta = a * p[5] + phi
                    listOf(clamp(hx + (((a * p[0] * kappa) shr 12) + ((p[4] * (sin(theta) - sin(phi))) shr 14))) to
                        clamp(hy + (((a * p[1] * kappa) shr 12) - ((p[3] * a * a) shr 4) + ((p[4] * (cos(theta) - cos(phi))) shr 15))))
                }
                RADIAL_PATH -> {
                    val cx = 16 * p[0]; val cy = 16 * p[1]
                    val (hx, hy) = if (!star) home(t) else EffectsSim.h3(sigma, key, 2).let { g2 ->
                        val r = (16 * p[4] * (g2 and 4095)) shr 12
                        clamp(cx + ((r * cos((g2 ushr 12).toLong())) shr 14)) to clamp(cy + ((r * sin((g2 ushr 12).toLong())) shr 14))
                    }
                    val rX = hx - cx; val rY = hy - cy
                    fun out() = clamp(hx + ((rX * p[2] * a * a) shr 12)) to clamp(hy + ((rY * p[2] * a * a) shr 12))
                    fun inward(l: Long): Pair<Long, Long> {
                        val f = 4096 - ((4096 - p[3]) * a * a) / (l * l)
                        return clamp(cx + ((rX * f) shr 12)) to clamp(cy + ((rY * f) shr 12))
                    }
                    // P5 = 0: an old speck or a star out(a), a new speck in(a, nlife); P5 = 1: in(a, life), a new speck out(a)
                    listOf(if (p[5] == 0L) (if (isNew) inward(rec.nlife.toLong()) else out()) else (if (isNew) out() else inward(rec.life.toLong())))
                }
                else -> {
                    // twinkle: spot q at g = H3(σ_t, p, (τ << 2) | q), σ_t = H2(σ, 0x7A11); a star one spot at H3(σ_t, p*, τ << 2)
                    val st = EffectsSim.h2(sigma, 0x7A11)
                    if (star) listOf(spot(EffectsSim.h3(st, key, (tau shl 2).toInt())).let { clamp(it.first) to clamp(it.second) })
                    else List(rec.m) { q ->
                        val gq = EffectsSim.h3(st, t, ((tau shl 2) or q.toLong()).toInt())
                        clamp(16L * ((t % g.cols) * g.tw + (gq and (g.tw - 1))) + 8) to clamp(16L * ((t / g.cols) * g.th + ((gq ushr 8) and (g.th - 1))) + 8)
                    }
                }
            }
        }
    }

    /** §13.9's TILES term (unsigned 64-bit, besides §7.12's 1,024 a track): 4·A + 128·T_n, + 10·A with GLOW, plus the
     *  specks' — dot sb·(192 + 12·m·sw·sh), streak sb·512 + 24·16·vb, fragment sb·(192 + 12·tw·th) — plus the overlay's 1,024
     *  and its record's points or nodes, lines and visits at 24 u, plus with the bolt column 256·(2^d + 1) + 16·2^d·rows; A, Wa,
     *  Ha and T_n the larger lens's. */
    fun cost(rec: Record, a: Long, wa: Long, ha: Long): Long {
        val rows = (ha + rec.th - 1) / rec.th
        val tn = ((wa + rec.tw - 1) / rec.tw) * rows
        val specks = when (rec.draw) {
            DOT -> rec.sb.toLong() * (192 + 12L * rec.m * rec.sw * rec.sh)
            FRAGMENT -> rec.sb.toLong() * (192 + 12L * rec.tw * rec.th)
            else -> rec.sb.toLong() * 512 + 24L * 16 * rec.vb
        }
        val overlay = rec.overlay?.lines?.let { 1024 + it.cost(LinesSim.VISIT_IN_TILES) } ?: 0L
        val column = if (rec.schedule == BOLT_COLUMN) (1L shl (rec.overlay!!.lines as LinesSim.Bolt).d).let { 256 * (it + 1) + 16 * it * rows } else 0L
        return 4 * a + 128 * tn + (if (rec.has(GLOW)) 10 * a else 0L) + specks + overlay + column
    }
}
