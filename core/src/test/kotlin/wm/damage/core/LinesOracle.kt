package wm.damage.core

import java.math.BigInteger
import wm.damage.core.geom.Rect
import wm.damage.core.sim.EffectsSim

/**
 * `FIRMWARE.md` §13.2 and §13.8 from the text, for the tests of LINES (verb 10) and of TILES' streak, overlay and bolt
 * column: separate code from the model's (`LinesSim`) — it reads the wire's bytes itself, walks every column of the panel
 * instead of a range, takes its quotients and products in [BigInteger], lists a mesh's lines before it draws one, and finds
 * a bolt's nodes by recursion from the node to its two neighbours.
 */
internal object LinesOracle {
    /** §13.2's table, computed here on its own: round(16,384·sin(π·i / 512)). */
    val TABLE = IntArray(257) { i -> Math.round(16_384.0 * StrictMath.sin(i * Math.PI / 512.0)).toInt() }
    fun sn(a: Long): Long {
        val x = Math.floorMod(a, 1024L).toInt(); val i = x % 256
        return when (x / 256) { 0 -> TABLE[i]; 1 -> TABLE[256 - i]; 2 -> -TABLE[i]; else -> -TABLE[256 - i] }.toLong()
    }
    fun cs(a: Long) = sn(a + 256)

    fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    fun u16(b: ByteArray, i: Int) = u8(b, i) + 256 * u8(b, i + 1)
    fun s16(b: ByteArray, i: Int) = u16(b, i).let { if (it >= 32_768) it - 65_536 else it }
    fun held(v: BigInteger): Long = v.max(BigInteger.valueOf(-16_777_216)).min(BigInteger.valueOf(16_777_216)).toLong()
    fun held(v: Long): Long = held(BigInteger.valueOf(v))
    private fun big(v: Long) = BigInteger.valueOf(v)
    /** ⌊v / 2^n⌋. */
    private fun down(v: BigInteger, n: Int): Long = v.shiftRight(n).toLong()
    /** §5.4: v0 + ⌊((v1 − v0)·e + 2048) / 4096⌋. */
    fun eased(v0: Int, v1: Int, e: Int): Long = v0 + Math.floorDiv((v1.toLong() - v0) * e + 2048, 4096L)

    /** One step's lines of one record: [visits] made so far, none past 16·[vb]. */
    class Pen(val area: Rect, val vb: Int, val ink: (Int, Int, Int) -> Unit) {
        var visits = 0L
        /** The visit the last [line] was cut at (−1: it was drawn whole). */
        var cutAt = -1
        fun line(ax: Long, ay: Long, bx: Long, by: Long, level: Int) {
            cutAt = -1
            if (level == 0) return
            val p = longArrayOf(ax + 16L * area.x, ay + 16L * area.y); val q = longArrayOf(bx + 16L * area.x, by + 16L * area.y)
            val m = if (Math.abs(q[0] - p[0]) >= Math.abs(q[1] - p[1])) 0 else 1          // the major axis: 0 x, 1 y
            val (s, e) = if (p[m] <= q[m]) p to q else q to p
            val run = e[m] - s[m]
            val slope = if (run == 0L) 0L else big(e[1 - m] - s[1 - m]).multiply(big(65_536)).divide(big(run)).toLong()
            var made = 0
            for (c in 0 until (if (m == 0) 640 else 480)) {
                if (c < (if (m == 0) area.x else area.y) || c >= (if (m == 0) area.right else area.bottom)) continue
                if (c < Math.floorDiv(s[m], 16L) || c > Math.floorDiv(e[m], 16L)) continue
                if (visits == 16L * vb) { cutAt = made; return }
                visits++; made++
                val at = (16L * c + 8).coerceAtLeast(s[m]).coerceAtMost(e[m])
                val centre = s[1 - m] + down(big(slope).multiply(big(at - s[m])), 16) - 8
                val near = Math.floorDiv(centre, 16L); val part = Math.floorMod(centre, 16L).toInt()
                for ((r, share) in listOf(near to 16 - part, near + 1 to part)) {
                    val v = (share * level + 8) / 16
                    if (v == 0 || r < -1000 || r > 1000) continue
                    val x = if (m == 0) c else r.toInt(); val y = if (m == 0) r.toInt() else c
                    if (x >= area.x && x < area.right && y >= area.y && y < area.bottom) ink(x, y, v)
                }
            }
        }
    }

    /** The eased anchor of the 40-B segment [s] at [e] on this lens ([ownX]: xR and dxR are read, a right lens per lens). */
    private fun anchor(s: ByteArray, e: Int, ownX: Boolean): Pair<Long, Long> {
        val x = s16(s, if (ownX) 8 else 6); val dx = s16(s, if (ownX) 14 else 12)
        return (x + Math.floorDiv(dx.toLong() * e + 2048, 4096L)) to (s16(s, 10) + Math.floorDiv(s16(s, 16).toLong() * e + 2048, 4096L))
    }

    /** §13.8: the segment [s] (40 B) naming [r], one step on one lens: E(j) [e], the clock j or τ, σ [sigma]. */
    fun step(pen: Pen, s: ByteArray, r: ByteArray, e: Int, clock: Long, sigma: Int, right: Boolean, perLens: Boolean) {
        val (x, y) = anchor(s, e, right && perLens)
        val level = eased(u8(s, 18), u8(s, 19), e).toInt()
        val w = eased(u16(s, 32), u16(s, 34), e)
        if (u8(s, 3) == 0) for ((a, b) in meshLines(r, x, y, w, eased(s16(s, 36), s16(s, 38), e), right)) { if (a != null && b != null) pen.line(a[0], a[1], b[0], b[1], level) }
        else for (g in boltLines(r, x, y, s16(s, 36).toLong(), s16(s, 38).toLong(), w, clock / u8(r, 2), sigma, right)) {
            val dim = (u8(r, 3) and 15) * level / 15
            pen.line(g.ax, g.ay, g.bx, g.by, level)
            if (dim == 0) continue
            val hx = if (g.acrossX) 16L else 0L; val hy = 16L - hx
            pen.line(g.ax - hx, g.ay - hy, g.bx - hx, g.by - hy, dim)
            pen.line(g.ax + hx, g.ay + hy, g.bx + hx, g.by + hy, dim)
        }
    }

    // ---------------------------------------------------------------------------------------------------- MESH
    /** Every line of the mesh in the text's order, its two ends projected (null: behind the near plane). */
    fun meshLines(r: ByteArray, x: Long, y: Long, scale: Long, theta: Long, right: Boolean): List<Pair<LongArray?, LongArray?>> {
        val f = u16(r, 2).toLong(); val near = u16(r, 4); val dist = s16(r, 6); val eye = u16(r, 8); val tilt = u16(r, 10).toLong(); val depth = u16(r, 12)
        fun turn(p: Long, c: Long, q: Long, s: Long) = down(big(p).multiply(big(c)).add(big(q).multiply(big(s))).add(big(8192)), 14)
        fun sized(v: Long) = down(big(v).multiply(big(scale)).add(big(128)), 8)
        fun on(px: Int, py: Int, pz: Int): LongArray? {
            val x1 = turn(px.toLong(), cs(theta), pz.toLong(), sn(theta)); val z1 = turn(pz.toLong(), cs(theta), -px.toLong(), sn(theta))
            val y2 = turn(py.toLong(), cs(tilt), -z1, sn(tilt)); val z2 = turn(py.toLong(), sn(tilt), z1, cs(tilt))
            val zc = sized(z2) + dist
            if (zc < near) return null
            fun seen(v: Long) = big(16).multiply(big(f)).multiply(big(v)).divide(big(zc))
            val xe = sized(x1) + if (right) -eye else eye
            return longArrayOf(held(seen(xe).add(big(16 * x + 8))), held(seen(sized(y2)).add(big(16 * y + 8))))
        }
        val out = ArrayList<Pair<LongArray?, LongArray?>>()
        if (u8(r, 0) == 1) {
            val nv = u16(r, 16)
            fun v(i: Int) = on(s16(r, 20 + 6 * i), s16(r, 22 + 6 * i), s16(r, 24 + 6 * i))
            for (k in 0 until u16(r, 18)) { val at = 20 + 6 * nv + 4 * k; out += v(u16(r, at)) to v(u16(r, at + 2)) }
            return out
        }
        var at = 20
        repeat(u16(r, 16)) {
            val n = u16(r, at); val first = at + 2
            fun p(i: Int, z: Int) = on(s16(r, first + 4 * (i % n)), s16(r, first + 4 * (i % n) + 2), z)
            for (i in 0 until n) {
                out += p(i, -depth) to p(i + 1, -depth)
                if (depth > 0) {
                    out += p(i, depth) to p(i + 1, depth)
                    if (u8(r, 1) != 0 && i % u8(r, 1) == 0) out += p(i, -depth) to p(i, depth)
                }
            }
            at = first + 4 * n
        }
        return out
    }

    // ---------------------------------------------------------------------------------------------------- BOLT
    class Piece(val ax: Long, val ay: Long, val bx: Long, val by: Long, val acrossX: Boolean)

    /** Node m of a channel split [d] times between two ends: an end as it is, else halfway between the neighbours at the
     *  distance of m's lowest set bit, moved across by the text's displacement at that depth. */
    private fun node(m: Int, d: Int, from: LongArray, to: LongArray, across: Int, amp: Int, sigma: Int, key: Int, phi: Long): LongArray {
        if (m == 0) return from
        if (m == 1 shl d) return to
        val h = Integer.lowestOneBit(m)
        val depth = d - Integer.numberOfTrailingZeros(h)                       // h = 2^(d − λ)
        val a = node(m - h, d, from, to, across, amp, sigma, key, phi); val b = node(m + h, d, from, to, across, amp, sigma, key, phi)
        val w = (EffectsSim.h3(sigma, key + m, phi.toInt()) and 0xFFFF).let { if (it >= 32_768) it - 65_536 else it }
        return LongArray(2) { c -> held(Math.floorDiv(a[c] + b[c], 2L) + if (c == across) Math.floorDiv((amp shr (depth - 1)).toLong() * w, 32_768L) else 0L) }
    }

    /** The main channel's nodes at phase [phi], before `bd`. */
    fun channel(r: ByteArray, sx: Long, sy: Long, ex: Long, ey: Long, sigma: Int, phi: Long): List<LongArray> {
        val d = u8(r, 0)
        val from = longArrayOf(held(16 * sx + 8), held(16 * sy + 8)); val to = longArrayOf(held(16 * ex + 8), held(16 * ey + 8))
        return (0..(1 shl d)).map { node(it, d, from, to, across(sx, sy, ex, ey), u16(r, 4), sigma, 0, phi) }
    }

    private fun across(sx: Long, sy: Long, ex: Long, ey: Long) = if (Math.abs(ey - sy) >= Math.abs(ex - sx)) 0 else 1

    /** Every core line of the bolt in the text's order, on this lens. */
    fun boltLines(r: ByteArray, sx: Long, sy: Long, ex: Long, ey: Long, progress: Long, phi: Long, sigma: Int, right: Boolean): List<Piece> {
        val d = u8(r, 0); val amp = u16(r, 4); val bd = if (right) 16L * r[6] else 0L
        val c = across(sx, sy, ex, ey)
        val n = channel(r, sx, sy, ex, ey, sigma, phi)
        val out = ArrayList<Piece>()
        fun piece(a: LongArray, b: LongArray) { out += Piece(a[0] + bd, a[1], b[0] + bd, b[1], c == 0) }
        val along = progress * (1L shl d)
        val whole = (along / 4096).toInt(); val part = along % 4096
        for (k in 0 until whole) piece(n[k], n[k + 1])
        if (part > 0) piece(n[whole], LongArray(2) { n[whole][it] + Math.floorDiv((n[whole + 1][it] - n[whole][it]) * part, 4096L) })
        for (b in 1..u8(r, 1)) {
            val fork = 1 + ((EffectsSim.h3(sigma, 0x100 + b, 0).toLong() and 0xFFFFFFFFL) % ((1L shl d) - 1)).toInt()
            if (fork > whole) continue
            val end = longArrayOf(16 * ex + 8, 16 * ey + 8)
            val tip = LongArray(2) { n[fork][it] + Math.floorDiv(end[it] - n[fork][it], 2L) + if (it != c) 0 else if (EffectsSim.h3(sigma, 0x100 + b, 1) % 2 != 0) amp else -amp }
                .let { t -> LongArray(2) { held(t[it]) } }
            val db = maxOf(d - 2, 1)
            val nodes = (0..(1 shl db)).map { node(it, db, n[fork], tip, c, amp, sigma, 0x100 * b, phi) }
            for (k in 0 until (1 shl db)) piece(nodes[k], nodes[k + 1])
        }
        return out
    }

    /** §13.5 the bolt column: on each of [rows] tile rows [th] high, the x range (px) of the ends of every piece of the channel of
     *  [s] (its start not moving) naming [r], at phase 0 and whole, that has a pixel row in it — a pixel row at a time. */
    fun column(s: ByteArray, r: ByteArray, sigma: Int, rows: Int, th: Int, right: Boolean, perLens: Boolean): List<LongRange?> {
        val n = channel(r, s16(s, if (right && perLens) 8 else 6).toLong(), s16(s, 10).toLong(), s16(s, 36).toLong(), s16(s, 38).toLong(), sigma, 0)
            .map { Math.floorDiv(it[0] + (if (right) 16L * r[6] else 0L), 16L) to Math.floorDiv(it[1], 16L) }
        return (0 until rows).map { row ->
            val met = n.zipWithNext().filter { (a, b) -> (row * th until (row + 1) * th).any { y -> y in minOf(a.second, b.second)..maxOf(a.second, b.second) } }
            if (met.isEmpty()) null else met.flatMap { (a, b) -> listOf(a.first, b.first) }.let { it.min()..it.max() }
        }
    }
}
