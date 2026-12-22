package wm.damage.core.sim

import wm.damage.core.geom.Rect

/**
 * `FIRMWARE.md` §13.2 and §13.8 (DamageCaps bit 19): LINES, verb 10, on ONE lens as the simulator models it — the
 * anti-aliased line with its count of visits, MESH (a wireframe turned about Y and tilted about X, each lens projecting it
 * from its own eye) and BOLT (a channel split by halves, its branches, leader and halo) — with the records' walks, the
 * eased values' ranges and the budget's terms. Written from §13's text alone, never from the fork's C. Stateless.
 * Arithmetic is §13.2's: positions, products and sums in Long, `>>` the floor, `/` truncating, a hash §7.6's, "mod" of a
 * hash its unsigned remainder.
 */
object LinesSim {

    /** §13.8: LINES' kinds. */
    const val MESH = 0; const val BOLT = 1
    /** §13.8 MESH: byte 0 of its record. */
    const val CONTOURS = 0; const val EDGES = 1
    const val MESH_HEAD = 20
    const val BOLT_BYTES = 16
    /** §13.8: the largest scale (Q8) and the leader's whole progress (Q12), at every step. */
    const val SCALE_MAX = 8192; const val PROGRESS_MAX = 4096
    /** §13.9: a visit's rate on a LINES track, and inside TILES (its two pixels test the standing tiles). */
    const val VISIT = 20L; const val VISIT_IN_TILES = 24L

    /** What a LINES segment names, as walked: [vb] its visits a step in 16s, [bytes] the record's length (the read range's),
     *  [setup] §13.9's u of its points, nodes and lines, the visits not counted. */
    sealed class Record(val vb: Int, val bytes: Int) {
        abstract val setup: Long
        /** §13.9: 512·Np + 128·Ne (MESH) or 256·Nb + 128·Ne (BOLT), and [visit]·16·vb. */
        fun cost(visit: Long): Long = setup + visit * 16 * vb
    }

    /** §13.8 MESH: [loops] the CONTOURS' points (x, y in turn), or [points] the EDGES' vertices (x, y, z) with [edges]
     *  their index pairs. */
    class Mesh(val type: Int, val cstep: Int, val f: Int, val near: Int, val dist: Int, val eye: Int, val tilt: Int, val depth: Int, vb: Int,
               val loops: List<IntArray>, val points: IntArray, val edges: IntArray, bytes: Int) : Record(vb, bytes) {
        /** Np: Σn (twice with depth > 0), or 2·ne; Ne: 3·Σn with depth > 0, else Σn, or ne. */
        override val setup: Long get() {
            if (type == EDGES) return 512L * edges.size + 128L * (edges.size / 2)
            val n = loops.sumOf { it.size / 2 }.toLong()
            return if (depth > 0) 512 * 2 * n + 128 * 3 * n else 512 * n + 128 * n
        }
    }

    /** §13.8 BOLT. */
    class Bolt(val d: Int, val br: Int, val fl: Int, val hl: Int, val amp: Int, val bd: Int, vb: Int) : Record(vb, BOLT_BYTES) {
        /** d_b, a branch's depth. */
        val db: Int get() = maxOf(d - 2, 1)
        /** Nb = (2^d + 1) + br·(2^(d_b) + 1), Ne = 3·(2^d + br·2^(d_b)): a line and its halo's two. */
        override val setup: Long get() = 256L * ((1 shl d) + 1 + br * ((1 shl db) + 1)) + 128L * 3 * ((1 shl d) + br * (1 shl db))
    }

    // ------------------------------------------------------------------------------------------------ §13.8 the records
    /** §13.8's walk of the record of [kind] at byte [off] (every rule 5): null for one outside the cache or breaking a rule. */
    fun walk(cache: ByteArray, off: Int, kind: Int): Record? = read(cache, off, kind).first

    /** The rule [walk] refuses the record by, in words (null: taken) — the DSL's message. */
    fun refusal(cache: ByteArray, off: Int, kind: Int): String? = read(cache, off, kind).second

    /** Both answers of one read: the record, or why it is refused. */
    internal fun read(cache: ByteArray, off: Int, kind: Int): Pair<Record?, String?> = if (kind == MESH) readMesh(cache, off) else readBolt(cache, off)

    private fun readBolt(cache: ByteArray, off: Int): Pair<Record?, String?> {
        fun no(why: String) = null to why
        if (off < 0 || off + BOLT_BYTES > cache.size) return no("a BOLT record's 16 B leave the cache")
        fun u8(i: Int) = cache[off + i].toInt() and 0xFF
        fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        val d = u8(0); val br = u8(1); val fl = u8(2); val halo = u8(3); val amp = u16(4); val bd = cache[off + 6].toInt()
        if (d !in 1..5) return no("BOLT's d $d: 1..5")
        if (br > 3) return no("BOLT's br $br: 0..3")
        if (fl == 0) return no("BOLT's fl 0: 1..255")
        if (halo and 0xF0 != 0) return no("BOLT's halo bits 4–7 set")
        if (amp > 16_383) return no("BOLT's amp $amp: 0..16,383")
        if (bd !in -16..16) return no("BOLT's bd $bd: −16..16")
        if (u8(7) != 0 || (10 until BOLT_BYTES).any { u8(it) != 0 }) return no("a BOLT record's zero bytes")
        return Bolt(d, br, fl, halo, amp, bd, u16(8)) to null
    }

    private fun readMesh(cache: ByteArray, off: Int): Pair<Record?, String?> {
        fun no(why: String) = null to why
        if (off < 0 || off + MESH_HEAD > cache.size) return no("a MESH record's head leaves the cache")
        fun u8(i: Int) = cache[off + i].toInt() and 0xFF
        fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        fun s16(i: Int) = u16(i).toShort().toInt()
        val type = u8(0); val cstep = u8(1); val f = u16(2); val near = u16(4); val eye = u16(8); val tilt = u16(10); val depth = u16(12)
        val count = u16(16); val ne = u16(18)
        if (type > EDGES) return no("MESH's type $type: 0 CONTOURS or 1 EDGES")
        if (type == EDGES && cstep != 0) return no("EDGES with cstep $cstep (0)")
        if (f !in 1..4096) return no("MESH's f $f: 1..4096")
        if (near !in 1..32_767) return no("MESH's near $near: 1..32,767")
        if (eye > 1024) return no("MESH's eye $eye: 0..1024")
        if (tilt > 1023) return no("MESH's tilt $tilt: 0..1023")
        if (if (type == EDGES) depth != 0 else depth > 32_767) return no("MESH's depth $depth: 0..32,767, and 0 with EDGES")
        if (count < (if (type == EDGES) 2 else 1)) return no("MESH's count $count: loops ≥ 1, vertices ≥ 2")
        if (if (type == EDGES) ne < 1 else ne != 0) return no("MESH's ne $ne: ≥ 1 with EDGES, else 0")
        var pos = MESH_HEAD
        val loops = ArrayList<IntArray>()
        var points = IntArray(0); var edges = IntArray(0)
        if (type == CONTOURS) for (l in 0 until count) {
            if (off + pos + 2 > cache.size) return no("loop $l leaves the cache")
            val n = u16(pos)
            if (n !in 2..1024) return no("loop $l has $n points: 2..1024")
            if (off + pos + 2 + 4 * n > cache.size) return no("loop $l leaves the cache")
            val at = pos + 2
            loops += IntArray(2 * n) { s16(at + 2 * it) }
            pos = at + 4 * n
        } else {
            if (off + pos + 6 * count + 4 * ne > cache.size) return no("the vertices or the edges leave the cache")
            points = IntArray(3 * count) { s16(MESH_HEAD + 2 * it) }
            pos += 6 * count
            val at = pos
            edges = IntArray(2 * ne) { u16(at + 2 * it) }
            edges.firstOrNull { it >= count }?.let { return no("an edge names vertex $it of $count") }
            pos += 4 * ne
        }
        return Mesh(type, cstep, f, near, s16(6), eye, tilt, depth, u16(14), loops, points, edges, pos) to null
    }

    // ----------------------------------------------------------------------------------------------- the eased values
    /** §5.4's eased value in 64 bits (§13.2): v0 + (((v1 − v0)·e + 2048) >> 12). */
    fun eased(v0: Int, v1: Int, e: Int): Long = v0 + (((v1.toLong() - v0) * e + 2048) shr 12)

    /** §13.8: which eased value of a LINES segment of [kind] leaves its range at an e of [e] (E[0..n]) — the level 0..15,
     *  MESH's scale 0..8,192, BOLT's progress 0..4,096 — in words, or null. */
    fun rangeWhy(kind: Int, lvl0: Int, lvl1: Int, w0: Int, w1: Int, e: IntArray): String? = when {
        e.any { eased(lvl0, lvl1, it) !in 0..15 } -> "the level leaves 0..15 (lvl $lvl0 → $lvl1)"
        kind == MESH && e.any { eased(w0, w1, it) !in 0..SCALE_MAX } -> "MESH's scale leaves 0..8,192 (w $w0 → $w1)"
        kind == BOLT && e.any { eased(w0, w1, it) !in 0..PROGRESS_MAX } -> "BOLT's progress leaves 0..4,096 (w $w0 → $w1)"
        else -> null
    }

    // ----------------------------------------------------------------------------------------------- §13.2 the line
    /** §13.2: a position is clamped to −2^24..2^24 where the text forms it (a line's endpoints, MESH's projected points,
     *  BOLT's nodes and branch ends); an offset added at the draw is not clamped again. */
    private const val POS_LIM = 1L shl 24
    internal fun clamp(v: Long): Long = v.coerceIn(-POS_LIM, POS_LIM)

    /** §13.2's ink at the panel's pixel (x, y): inside the clip alone, an ink of 0 not written, max(its value, the ink). */
    fun ink(buf: ByteArray, stride: Int, clip: Rect): (Long, Long, Int) -> Unit = { x, y, v ->
        if (v != 0 && x >= clip.x && x < clip.right && y >= clip.y && y < clip.bottom &&
            EffectsSim.nib(buf, stride, x.toInt(), y.toInt()) < v) EffectsSim.setNib(buf, stride, x.toInt(), y.toInt(), v)
    }

    /** One step's lines of one record: 16·[vb] visits in all, then no more — a line may stop part-way. [put] writes a pixel
     *  (panel coordinates, its ink). */
    class Pen(private val clip: Rect, vb: Int, private val put: (Long, Long, Int) -> Unit) {
        private var room = 16L * vb

        /** §13.2: the line between two points given in 1/16 px relative to the area's origin, at level [l]: x-major when
         *  |x1 − x0| ≥ |y1 − y0|, else y-major by the same rule with x and y exchanged. */
        fun line(x0: Long, y0: Long, x1: Long, y1: Long, l: Int) {
            if (l == 0) return
            val ax = 16L * clip.x; val ay = 16L * clip.y
            if (kotlin.math.abs(x1 - x0) >= kotlin.math.abs(y1 - y0))
                major(ax + x0, ay + y0, ax + x1, ay + y1, clip.x, clip.right, l) { a, b, v -> put(a, b, v) }
            else major(ay + y0, ax + x0, ay + y1, ax + x1, clip.y, clip.bottom, l) { a, b, v -> put(b, a, v) }
        }

        /** The rule along the major axis: each a of [lo, hi) under the line is one visit, whether or not it writes. */
        private inline fun major(p0: Long, q0: Long, p1: Long, q1: Long, lo: Int, hi: Int, l: Int, at: (Long, Long, Int) -> Unit) {
            val swap = p0 > p1
            val a0 = if (swap) p1 else p0; val b0 = if (swap) q1 else q0
            val a1 = if (swap) p0 else p1; val b1 = if (swap) q0 else q1
            val g = if (a1 > a0) ((b1 - b0) * 65_536) / (a1 - a0) else 0L
            for (a in maxOf(a0 shr 4, lo.toLong())..minOf(a1 shr 4, hi - 1L)) {
                if (room == 0L) return
                room--
                val s = minOf(maxOf(16 * a + 8, a0), a1)
                val u = b0 + ((g * (s - a0)) shr 16) - 8
                val b = u shr 4; val f = (u - 16 * b).toInt()
                at(a, b, ((16 - f) * l + 8) shr 4)
                at(a, b + 1, (f * l + 8) shr 4)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------- §13.8 the draw
    /** §13.8 a LINES segment's step: [s] the segment as walked with its record [r]; (x, y) and [l] its eased anchor (px) and
     *  level, [e] the step's E, [clock] j (inside TILES τ), [sigma] its seed, [left] the lens. */
    fun draw(pen: Pen, s: MotionSim.Seg, r: Record, x: Int, y: Int, l: Int, e: Int, clock: Long, sigma: Int, left: Boolean) = when (r) {
        is Mesh -> mesh(pen, r, x, y, eased(s.w0, s.w1, e), eased(s16(s.aux0), s16(s.aux1), e), l, left)
        is Bolt -> bolt(pen, r, x, y, s16(s.aux0), s16(s.aux1), eased(s.w0, s.w1, e), clock / r.fl, sigma, l, left)
    }

    internal fun s16(v: Int): Int = v.toShort().toInt()

    /** §13.8 MESH at scale [scale] (Q8) and angle [theta] (1/1024 turn) about Y, the anchor at (x, y). The lines in the text's
     *  order: loop by loop each point's front line, then with depth its back line and, at every cstep-th point, its connector;
     *  or the edges. A line with a point nearer than `near` is skipped. */
    private fun mesh(pen: Pen, r: Mesh, x: Int, y: Int, scale: Long, theta: Long, l: Int, left: Boolean) {
        val ct = TilesSim.cos(theta); val st = TilesSim.sin(theta)
        val cp = TilesSim.cos(r.tilt.toLong()); val sp = TilesSim.sin(r.tilt.toLong())
        fun at(px: Int, py: Int, pz: Int): LongArray? {
            val x1 = (px * ct + pz * st + 8192) shr 14; val z1 = (pz * ct - px * st + 8192) shr 14
            val y2 = (py * cp - z1 * sp + 8192) shr 14; val z2 = (py * sp + z1 * cp + 8192) shr 14
            val xs = (x1 * scale + 128) shr 8; val ys = (y2 * scale + 128) shr 8; val zs = (z2 * scale + 128) shr 8
            val zc = zs + r.dist
            if (zc < r.near) return null
            val xe = if (left) xs + r.eye else xs - r.eye
            return longArrayOf(clamp(16L * x + 8 + (16 * r.f * xe) / zc), clamp(16L * y + 8 + (16 * r.f * ys) / zc))
        }
        fun line(a: LongArray?, b: LongArray?) { if (a != null && b != null) pen.line(a[0], a[1], b[0], b[1], l) }
        if (r.type == EDGES) {
            fun vertex(i: Int) = at(r.points[3 * i], r.points[3 * i + 1], r.points[3 * i + 2])
            for (k in 0 until r.edges.size / 2) line(vertex(r.edges[2 * k]), vertex(r.edges[2 * k + 1]))
            return
        }
        for (p in r.loops) {
            val n = p.size / 2
            val front = Array(n) { at(p[2 * it], p[2 * it + 1], -r.depth) }
            val back = if (r.depth > 0) Array(n) { at(p[2 * it], p[2 * it + 1], r.depth) } else null
            for (i in 0 until n) {
                line(front[i], front[(i + 1) % n])
                if (back == null) continue
                line(back[i], back[(i + 1) % n])
                if (r.cstep >= 1 && i % r.cstep == 0) line(front[i], back[i])
            }
        }
    }

    /** A bolt's nodes 0..2^depth in 1/16 px, x and y. */
    class Nodes(val x: LongArray, val y: LongArray)

    /** §13.8: the nodes from (x0, y0) to (x1, y1) split [depth] times: at λ each midpoint of two neighbours moved on the
     *  offset axis ([axisX]: x) by ((amp >> (λ − 1))·w) >> 15, w = H3(σ, [key] + m, φ) & 0xFFFF read as s16. */
    private fun split(depth: Int, x0: Long, y0: Long, x1: Long, y1: Long, axisX: Boolean, amp: Int, sigma: Int, key: Int, phi: Long): Nodes {
        val top = 1 shl depth
        val x = LongArray(top + 1); val y = LongArray(top + 1)
        x[0] = clamp(x0); y[0] = clamp(y0); x[top] = clamp(x1); y[top] = clamp(y1)
        for (lambda in 1..depth) {
            val h = 1 shl (depth - lambda)
            for (m in h until top step 2 * h) {
                val off = ((amp shr (lambda - 1)).toLong() * s16(EffectsSim.h3(sigma, key + m, phi.toInt()))) shr 15
                x[m] = clamp(((x[m - h] + x[m + h]) shr 1) + if (axisX) off else 0L)
                y[m] = clamp(((y[m - h] + y[m + h]) shr 1) + if (axisX) 0L else off)
            }
        }
        return Nodes(x, y)
    }

    /** §13.8: the offset axis is x when |E.y − S.y| ≥ |E.x − S.x|, else y. */
    private fun axisX(sx: Int, sy: Int, ex: Int, ey: Int) = kotlin.math.abs(ey - sy) >= kotlin.math.abs(ex - sx)

    /** §13.8 the main channel from S to E (px) at phase [phi]: 2^d + 1 nodes, before `bd`. */
    fun channel(r: Bolt, sx: Int, sy: Int, ex: Int, ey: Int, sigma: Int, phi: Long): Nodes =
        split(r.d, 16L * sx + 8, 16L * sy + 8, 16L * ex + 8, 16L * ey + 8, axisX(sx, sy, ex, ey), r.amp, sigma, 0, phi)

    /** §13.8 BOLT at progress [pr] (Q12) and phase [phi]: the main channel's segments up to the leader, the one it is in cut
     *  at it, then each branch whose fork it has reached; each segment its core line at [l], then its halo's two. */
    private fun bolt(pen: Pen, r: Bolt, sx: Int, sy: Int, ex: Int, ey: Int, pr: Long, phi: Long, sigma: Int, l: Int, left: Boolean) {
        val axis = axisX(sx, sy, ex, ey)
        val halo = r.hl * l / 15
        val bd = if (left) 0L else 16L * r.bd
        fun segment(x0: Long, y0: Long, x1: Long, y1: Long) {
            pen.line(x0 + bd, y0, x1 + bd, y1, l)
            if (halo >= 1) for (o in longArrayOf(-16, 16))
                if (axis) pen.line(x0 + bd + o, y0, x1 + bd + o, y1, halo) else pen.line(x0 + bd, y0 + o, x1 + bd, y1 + o, halo)
        }
        val n = channel(r, sx, sy, ex, ey, sigma, phi)
        val top = 1 shl r.d
        val u = pr shl r.d
        val g = (u shr 12).toInt(); val fr = u and 4095
        for (k in 0 until g) segment(n.x[k], n.y[k], n.x[k + 1], n.y[k + 1])
        if (g < top && fr > 0) segment(n.x[g], n.y[g], clamp(n.x[g] + (((n.x[g + 1] - n.x[g]) * fr) shr 12)), clamp(n.y[g] + (((n.y[g + 1] - n.y[g]) * fr) shr 12)))
        for (b in 1..r.br) {
            val fork = 1 + EffectsSim.umod(EffectsSim.h3(sigma, 0x100 + b, 0), top - 1)
            if (fork > g) continue
            val side = if (EffectsSim.h3(sigma, 0x100 + b, 1) and 1 != 0) r.amp.toLong() else -r.amp.toLong()
            val ox = n.x[fork]; val oy = n.y[fork]
            val tx = ox + ((16L * ex + 8 - ox) shr 1) + if (axis) side else 0L
            val ty = oy + ((16L * ey + 8 - oy) shr 1) + if (axis) 0L else side
            val c = split(r.db, ox, oy, tx, ty, axis, r.amp, sigma, 0x100 * b, phi)
            for (k in 0 until (1 shl r.db)) segment(c.x[k], c.y[k], c.x[k + 1], c.y[k + 1])
        }
    }
}
