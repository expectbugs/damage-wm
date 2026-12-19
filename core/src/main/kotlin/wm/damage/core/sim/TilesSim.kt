package wm.damage.core.sim

import wm.damage.core.geom.Rect

/**
 * `FIRMWARE.md` §13.3–§13.6 (DamageCaps bit 18): TILES, verb 9, on ONE lens as the simulator models it — the tile record's
 * walk, the grid, the mask's TAKE and its old-lit bit, the schedule (random, sweep, radial) and the tile pass (standing,
 * landed with LAND and GLOW, cleared). Written from §13's text alone, never from the fork's C. Stateless but for [Mask],
 * which [MotionSim] keeps one of a lens. The specks (§13.7) are not modeled here: [asksForSpecks] says when a segment needs
 * them, and the caller stops. Arithmetic is §13.2's: products, sums and keys in Long, `/` truncating, a hash §7.6's.
 *
 * This model has no bit 19 (LINES): the streak, the bolt-column schedule and the overlay are refused (5) as a TILES build
 * without bit 19 refuses them (§13.10).
 */
object TilesSim {

    const val RECORD_BYTES = 48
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

    /** The tile record (§13.3's table), as walked. */
    class Record(val tw: Int, val th: Int, val flags: Int, val form: Int, val lift0: Int, val land0: Int, val span: Int, val jit: Int,
                 val lag: Int, val lspan: Int, val cx: Int, val cy: Int, val life: Int, val nlife: Int, val flight: Int, val lv: Int,
                 val sw: Int, val sh: Int, val m: Int, val slag: Int, val dep: Int, val g: Int, val ov: Int, val sb: Int, val vb: Int,
                 val p: IntArray) {
        val schedule: Int get() = form and 3
        val path: Int get() = (form shr 2) and 3
        val draw: Int get() = (form shr 4) and 3
        fun has(bit: Int) = flags and bit != 0
    }

    /** §13.3's walk of the 48 B at [off] (every rule 5): null for a record outside the cache or breaking a rule, in the
     *  table's order. Without bit 19 (this model) the streak, the bolt column and an overlay are 5; `vb` is 0 without a
     *  streak (ruled 5). */
    fun walk(cache: ByteArray, off: Int): Record? = read(cache, off).first

    /** The rule [walk] refuses the record at [off] by, in words (null: taken) — the DSL's message. */
    fun refusal(cache: ByteArray, off: Int): String? = read(cache, off).second

    private fun read(cache: ByteArray, off: Int): Pair<Record?, String?> {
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
        if (sched == BOLT_COLUMN) return no("the bolt column needs bit 19")
        if (draw == 3) return no("draw 3")
        if (draw == STREAK) return no("the streak needs bit 19")
        if (path == TWINKLE && draw != DOT) return no("twinkle takes only the dot")
        if (draw == FRAGMENT && (flags and NEW == 0 || flags and OLD != 0)) return no("the fragment needs NEW and no OLD")
        val cx = s16(12); val cy = s16(14)
        if (sched == SWEEP && (cx !in -128..127 || cy !in -128..127)) return no("a sweep's cx $cx / cy $cy outside −128..127")
        if (sched == RANDOM && (cx != 0 || cy != 0)) return no("random with cx $cx / cy $cy (0)")
        val life = u8(16); val nlife = u8(17); val flight = u8(18)
        if (life == 0 || nlife == 0 || flight == 0) return no("life $life / nlife $nlife / flight $flight: each 1..255")
        val sw = u8(20); val sh = u8(21); val m = u8(22); val slag = u8(23)
        if (sw !in 1..4 || sh !in 1..4) return no("sw $sw / sh $sh: each 1..4")
        if (if (path == TWINKLE) m !in 1..4 else m != 1) return no("m $m: 1..4 with twinkle, else 1")
        if (slag != 0) return no("slag $slag without a streak (0)")
        val dep = u8(24); val g = u8(25)
        if (dep and 0xC0 != 0 || (dep shr 4) and 3 == 3) return no("dep 0x${dep.toString(16)}: bits 6–7 zero, mode 3 refused")
        if (if (flags and GLOW != 0) g !in 1..15 else g != 0) return no("G $g: 1..15 with GLOW, else 0")
        val ov = u16(26)
        if (ov != OV_NONE) return no("ov 0x${ov.toString(16)}: an overlay needs bit 19")
        val vb = u16(30)
        if (vb != 0) return no("vb $vb without a streak (0)")
        val p = IntArray(8) { s16(32 + 2 * it) }
        // every P a path does not use is 0; radial's P3 0..4096 and its P5 0 or 1
        val unused = when (path) { FLOCK -> 8; DRIFT, RADIAL_PATH -> 6; else -> 0 }
        for (i in unused until 8) if (p[i] != 0) return no("P$i ${p[i]}, which path $path does not use (0)")
        if (path == RADIAL_PATH && (p[3] !in 0..4096 || p[5] !in 0..1)) return no("radial's P3 ${p[3]} (0..4096) / P5 ${p[5]} (0 or 1)")
        return Record(tw, th, flags, form, u16(4), u16(6), u8(8), u8(9), u8(10), u8(11), cx, cy, life, nlife, flight, u8(19),
            sw, sh, m, slag, dep, g, ov, u16(28), vb, p) to null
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

    /** §13.5 the schedule of tile p — its key ζ_p, lift_p and land_p, functions of σ, p, the grid and the record. */
    class Schedule(private val rec: Record, private val g: Grid, private val sigma: Int) {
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
                else -> error("§13.5's bolt column needs bit 19, which the walk refused")
            }
        }
        private fun jit(p: Int) = EffectsSim.umod(EffectsSim.h3(sigma, p, 1), rec.jit + 1).toLong()
        fun lift(p: Int): Long = rec.lift0 + ((key(p) * rec.span) shr 12) + jit(p)
        fun land(p: Int): Long = maxOf(lift(p) + rec.lag, rec.land0 + ((key(p) * rec.lspan) shr 12) + jit(p))
    }

    /** §13.6 step 2, the tile pass at τ on this lens, tiles in index order: standing (old lit and τ < lift_p) — none of its
     *  pixels written; landed (LAND and τ ≥ land_p) — the shadow's pixels at the same place, and with GLOW over a tile new
     *  lit, or GLOW ALL, while α = τ − land_p < G each pixel v → v + ((15 − v)·(G − α)) / G; else cleared (every pixel 0).
     *  [oldLit] answers tile p's old-lit bit. */
    fun pass(buf: ByteArray, stride: Int, shadow: ByteArray?, area: Rect, g: Grid, rec: Record, sigma: Int, tau: Long, oldLit: (Int) -> Boolean) {
        val s = Schedule(rec, g, sigma)
        for (p in 0 until g.count) {
            if (oldLit(p) && tau < s.lift(p)) continue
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
    }

    /** Between AK3a and AK3b: whether a TILES segment can draw a speck — the record's OLD or NEW with the density [w0] ≥ 1
     *  (kept_p = (H3(σ, p, 3) & 255) < density keeps none at 0, §13.7), or free stars, S = [w1] ≥ 1. */
    fun asksForSpecks(rec: Record, w0: Int, w1: Int): Boolean = ((rec.has(OLD) || rec.has(NEW)) && w0 >= 1) || w1 >= 1

    /** §13.9's TILES term (unsigned 64-bit, besides §7.12's 1,024 a track): 4·A + 128·T_n, + 10·A with GLOW, plus the
     *  specks' — dot sb·(192 + 12·m·sw·sh), fragment sb·(192 + 12·tw·th); A, Wa, Ha and T_n the larger lens's. The streak's,
     *  the overlay's and the bolt column's need bit 19 (refused at the walk here). */
    fun cost(rec: Record, a: Long, wa: Long, ha: Long): Long {
        val tn = ((wa + rec.tw - 1) / rec.tw) * ((ha + rec.th - 1) / rec.th)
        val specks = when (rec.draw) {
            DOT -> rec.sb.toLong() * (192 + 12L * rec.m * rec.sw * rec.sh)
            FRAGMENT -> rec.sb.toLong() * (192 + 12L * rec.tw * rec.th)
            else -> error("§13.9: the streak's term needs bit 19, which the walk refused")
        }
        return 4 * a + 128 * tn + (if (rec.has(GLOW)) 10 * a else 0L) + specks
    }
}
