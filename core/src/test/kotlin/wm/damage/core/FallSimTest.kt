package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Zl
import wm.damage.core.sim.EffectsSim
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg

/**
 * `FIRMWARE.md` §12.7 PIECES model 3, the fall (DamageCaps bit 17), through the simulator's messages and wakes, each rule
 * written from the contract's TEXT: the bit (§12.10), the fields (5) and values (12) of §12.9 each reaching its own check
 * alone, §7.2's "moves pixels" read from its text, the budget's term at the cap, and both layers pixel by pixel — the cuts
 * (keys 2 and 3, the clamp, the running max), the band's step by layer, Dy per band, Dx per piece, the edges and the
 * crack/edge switch (never through G or the LUT), the vacate — and a folded present. It names no product call of model 3's,
 * so it compiles on a tree without it. The DSL's side is [FallDslTest]'s; the SET, the fire and the encoders' inputs are
 * the vectors' (`v7-fall-*`, `v7-order-fall*`, `v7-budget-fall`).
 */
class FallSimTest {

    /** §12.10: model 3 is 5 without bit 17 (§12.9), and bit 17 without bit 14 counts as neither; taken with 14 and 17. */
    @Test
    fun theBitGatesTheFallThroughTheSim_12_10() {
        for (kind in listOf(0, 4)) for ((features, want) in listOf(0xDFF to 5, 0x3DFF to 5, 0xFDFF to 5, 0x1FDFF to 5, 0x11FDFF to 5,
                0x3DFF or BIT17 to 5, 0xFDFF or BIT17 to 0, 0x3FDFF to 0, 0x13FDFF to 0))
            assertEquals(want, why(Shape(kind = kind).prog(), features), "kind $kind, features 0x${features.toString(16)}")
    }

    /** §12.9's walk (5) on a bit-17 build, each field alone: model 3's aux1 bits 2–6 without bit 7; h1 and aux1 bits 2–7 on
     *  models 0–2; the anchor; layer old's opt bits 4 and 6. Model 3 with h1, m and edges is taken. */
    @Test
    fun theFieldsAre5EachAlone_12_9() {
        assertEquals(0, why(Shape().prog()), "model 3 with h1, m 2 and edges")
        for (bit in 0..4) assertEquals(5, why(Shape(m = 1 shl bit, edges = false).prog()), "m ${1 shl bit} without edges")
        assertEquals(0, why(Shape(m = 0, edges = false).prog()), "m 0 without edges")
        // models 0–2 on layer new over a level, otherwise sound: h1 and aux1 bits 2–7 each 5
        fun other(model: Int, h1: Int = 0, aux1: Int = model) = prog2(OWN, track(AREA, 3, seg2(PIECES, 6, kind = 4, xL = 120, y = 110,
            dxL = if (model == 1) 0 else 9, dy = if (model == 1) 0 else 5, lvl0 = 15, lvl1 = 15, h0 = 7, h1 = h1, w1 = 4096,
            aux0 = if (model == 0) 0x0101 else 0x0304, aux1 = aux1)))
        for (model in 0..2) {
            assertEquals(0, why(other(model)), "model $model")
            assertEquals(5, why(other(model, h1 = 0x5F60)), "model $model with h1")
            assertEquals(5, why(other(model, h1 = 1)), "model $model with h1 1")
            for (b in listOf(2, 6, 7)) assertEquals(5, why(other(model, aux1 = model or (1 shl b))), "model $model with aux1 bit $b")
        }
        assertEquals(5, why(Shape(anchor = 1).prog()), "the anchor")
        assertEquals(5, why(Shape(opt = 0x10).prog()), "layer old opt bit 4")
        assertEquals(5, why(Shape(opt = 0x40).prog()), "layer old opt bit 6")
        assertEquals(0, why(Shape(opt = 0x80).prog()), "layer old opt bit 7")
        assertEquals(0, why(Shape(kind = 4, opt = 0xD0).prog()), "layer new opt bits 4, 6, 7")
    }

    /** §12.9's model-3 values (12), each alone, and the edge of each taken. */
    @Test
    fun theValuesAre12EachAlone_12_9() {
        val l = AREA.x; val r = AREA.right
        val cases = listOf(
            "gw 0" to Shape(gw = 0), "gw·gh 272" to Shape(gw = 17, gh = 16), "gh 65" to Shape(gw = 1, gh = 65),
            "f0 1" to Shape(f0 = 1), "f1 −1" to Shape(f1 = -1), "dxL 4,097" to Shape(dxL = 4097), "dxL −1" to Shape(dxL = -1),
            "dy −1" to Shape(dy = -1), "x l − 1" to Shape(x = l - 1), "x l + w + 1" to Shape(x = r + 1), "y 256" to Shape(b = 256), "y −1" to Shape(b = -1),
            "stagger = steps" to Shape(s = 8, tab = null), "stagger past steps" to Shape(s = 9, tab = null),
            "0x11" to Shape(src = 0x11), "0x10 with r past n" to Shape(src = 0x910), "a level with a ramp byte" to Shape(src = 0x106), "0x12" to Shape(src = 0x12),
            "layer new src 1" to Shape(kind = 4, src = 1), "layer new y 256" to Shape(kind = 4, b = 256), "layer new stagger = steps" to Shape(kind = 4, s = 8, tab = null))
        for ((what, sh) in cases) assertEquals(12, why(sh.prog()), what)
        val taken = listOf("16 × 16" to Shape(gw = 16, gh = 16), "dxL 0" to Shape(dxL = 0), "dxL 4,096" to Shape(dxL = 4096), "dy 0" to Shape(dy = 0),
            "x l" to Shape(x = l), "x l + w" to Shape(x = r), "y 0" to Shape(b = 0), "y 255" to Shape(b = 255), "stagger steps − 1" to Shape(s = 7, tab = intArrayOf(4096)),
            "0x10 with r = n" to Shape(src = 0x810), "layer new f0 −5, f1 −9" to Shape(kind = 4, f0 = -5, f1 = -9, src = 0),
            "layer new dxL −5,000, dy −7, x off the area" to Shape(kind = 4, dxL = -5000, dy = -7, x = 900, src = 0))
        for ((what, sh) in taken) assertEquals(0, why(sh.prog(), tab = sh.tab ?: intArrayOf(4096)), what)
        // per lens: dxR not 0 (12, either layer), xR outside RIGHT's area (layer old, 12); x inside each lens's area taken
        val right = Rect(116, 100, AREA.w, AREA.h)
        fun pl(sh: Shape) = prog2(OWN, trackPL(AREA, right, if (sh.kind == 4) 3 else BD_NONE, sh.seg()))
        assertEquals(0, why(pl(Shape(x = 148, xR = 164))), "per lens")
        assertEquals(12, why(pl(Shape(x = 148, xR = 164, dxR = 1))), "dxR 1 on a per-lens track")
        assertEquals(12, why(pl(Shape(kind = 4, src = 0, x = 148, xR = 164, dxR = 1))), "layer new dxR 1 on a per-lens track")
        assertEquals(12, why(pl(Shape(x = 148, xR = right.right + 1))), "xR past RIGHT's area")
        assertEquals(12, why(pl(Shape(x = 148, xR = 115))), "xR before RIGHT's area (inside LEFT's)")
    }

    /** §7.2 read from its text (as ruled): model 3 is neither uniform nor random, so it moves pixels unless f1 = 0 — with
     *  dy = dxL = 0 and f1 ≠ 0 (its edges alone) a later track meeting it is 12 unless it waits out the move (§12.8). Models 0
     *  and 2 with no displacement stay still. */
    @Test
    fun aMovingFallMeetsNoLaterTrackAStillOneDoes_7_2() {
        val later = track(Rect(120, 110, 30, 20), 7, seg2(FILL, 8, kind = 12))
        val waiting = track(Rect(120, 110, 30, 20), 7, seg2(0, 8), seg2(FILL, 2, kind = 12))
        fun with(sh: Shape, t: ByteArray) = prog2(OWN, track(AREA, BD_NONE, sh.seg()), t)
        assertEquals(12, why(with(Shape(dy = 0, dxL = 0), later)), "f1 ≠ 0, dy = dxL = 0: moves")
        assertEquals(0, why(with(Shape(dy = 0, dxL = 0, f1 = 0), later)), "f1 = 0: still")
        assertEquals(0, why(with(Shape(dy = 0, dxL = 0), waiting)), "a later track that waits out the move")
        assertEquals(12, why(with(Shape(), later)), "a moving fall")
        fun model(m: Int, aux0: Int) = prog2(OWN, track(AREA, BD_NONE, seg2(PIECES, 8, src = 6, lvl0 = 15, lvl1 = 15, w1 = 4096, aux0 = aux0, aux1 = m)), later)
        assertEquals(0, why(model(0, 0x0101)), "uniform with no displacement")
        assertEquals(0, why(model(2, 0x0401)), "random with no displacement")
    }

    /** §12.9: "PIECES model 3: 3·A + 16·gw·Ha, and 20·(gw·Ha + gh·Wa) more with edges" — programs of exactly 8,000,000
     *  taken and 8,000,001 refused (12), layer old with and without edges, layer new with them. */
    @Test
    fun theBudgetTermsAtTheCapAndOneOver_12_9() {
        val top = Rect(0, 0, 640, 120); val low = Rect(0, 120, 640, 360)
        fun term(a: Rect, gw: Int, gh: Int, edges: Boolean) =
            3L * a.w * a.h + 16L * gw * a.h + (if (edges) 20L * (gw * a.h + gh * a.w) else 0L)
        for (edges in listOf(true, false)) for (over in 0..1) {
            val old = Shape(gw = 64, gh = 4, x = 320, edges = edges, m = if (edges) 2 else 0, area = top)
            val news = List(4) { Shape(kind = 4, src = 0, gw = 64, gh = 4, x = 320, area = low) }
            val base = 1024 + term(top, 64, 4, edges) + 4 * (1024 + low.w.toLong() * low.h + term(low, 64, 4, true))
            var rest = 8_000_000L + over - base
            val fillers = ArrayList<ByteArray>()
            val full = 1024L + low.w.toLong() * low.h
            while (rest - full >= 2048 + 641) { fillers += track(low, 2, seg2(0, 4)); rest -= full }
            val q = rest - 2048; val h = ((q - 1) / 640).toInt(); val w = (q - 640L * h).toInt()
            assertTrue(h in 1..360 && w in 1..640 && fillers.size + 2 + 5 <= 8, "fillers: $h rows and $w; ${fillers.size} full")
            fillers += track(Rect(0, 120, 640, h), 2, seg2(0, 4)); fillers += track(Rect(0, 120, w, 1), 2, seg2(0, 4))
            val p = prog2(OWN, track(top, BD_NONE, old.seg()), *news.map { track(low, 3, it.seg()) }.toTypedArray(), *fillers.toTypedArray())
            assertEquals(if (over == 0) 0 else 12, why(p), "edges $edges, the cap ${if (over == 0) "exactly" else "and one"}")
        }
    }

    /** §12.7 layer old pixel by pixel against the text, at every step, on a panel whose picture is not uniform: A 0 and 255,
     *  B 0 and 255 (clamped and crossing), gh 1, 2, 3 and 6, s 0 and steps − 1, dxL 0 and 4,096, x at the centre, at l, at
     *  l + w and off it, edges off and on, m 0, 1, 2 and 31, a level vacate and 0x10 with its ramp, G dimming, Dy past s16,
     *  the tag mixed into σ, f1 = 0, and a per-lens track on both lenses. */
    @Test
    fun layerOldEveryPixelAtEveryStepIsTheTexts_12_7() {
        val cases = listOf(
            Shape(), Shape(a = 0, b = 0, gh = 1, s = 0, dxL = 0, edges = false, m = 0, n = 6, tab = intArrayOf(500, 1200, 2000, 2900, 3600, 4096)),
            Shape(a = 255, b = 255, gw = 6, gh = 2, x = AREA.x, dxL = 4096, m = 0, s = 0, n = 6, tab = intArrayOf(500, 1200, 2000, 2900, 3600, 4096)),
            Shape(gw = 3, gh = 6, s = 7, m = 1, dxL = 2048, x = AREA.right, tab = intArrayOf(4096)),
            Shape(src = 0x410, m = 31, lvl0 = 15, lvl1 = 6, x = 120, dy = 30),
            Shape(dy = 32767, f1 = 32767, dxL = 4096, x = AREA.right, n = 4, s = 0, tab = intArrayOf(1, 2, 3000, 4096)),
            Shape(opt = 0x80, sigma = 0xBEEF, gw = 5, gh = 3, a = 120, b = 40),
            Shape(f1 = 0, s = 4, n = 6, m = 31, tab = intArrayOf(2048, 4096)))
        var compared = 0; var edgesSeen = 0
        for ((i, c) in cases.withIndex()) for (arm in listOf(Arm.RIGHT)) { val (cmp, e) = c.playOld(arm, "case $i"); compared += cmp; edgesSeen += e }
        val right = Rect(116, 100, AREA.w, AREA.h)
        for (arm in Arm.entries) {
            val sh = Shape(x = 148, xR = 170, dxL = 3000)
            val (cmp, e) = sh.playOld(arm, "per lens $arm", right)
            compared += cmp; edgesSeen += e
        }
        assertTrue(compared > 50_000 && edgesSeen > 500, "pixels compared $compared, edge pixels $edgesSeen")
    }

    /** §12.7 layer new pixel by pixel: over a level backdrop, pieces in index order through make_lut(lvl(t)), their edges
     *  after each on a level ramp (never through the LUT), the top band first, f0 → f1 either way, s16's ends (Dy past s16,
     *  |Dx| up to 2,304, no product past 32 bits), opt bit 4 with a level ramp, and a per-lens track on both lenses. */
    @Test
    fun layerNewEveryPixelAtEveryStepIsTheTexts_12_7() {
        val cases = listOf(
            Shape(kind = 4, src = 0, f0 = 4096, f1 = 0, s = 3, m = 2, dxL = 2048, dy = 20, lvl1 = 9, n = 8, tab = intArrayOf(800, 1600, 2400, 3200, 4096)),
            Shape(kind = 4, src = 0, f0 = -32768, f1 = 32767, dxL = 32767, dy = -32768, s = 0, n = 6, tab = intArrayOf(1, 2, 3, 2000, 4000, 4096)),
            Shape(kind = 4, src = 0, edges = false, m = 0, lvl0 = 15, lvl1 = 6, opt = 0x10, dxL = -1500, dy = -12, gw = 5, gh = 4),
            Shape(kind = 4, src = 0, a = 255, b = 255, gw = 6, gh = 2, x = 300, dxL = 600, m = 31, s = 0, n = 6, tab = intArrayOf(500, 1200, 2000, 2900, 3600, 4096)))
        var compared = 0; var edgesSeen = 0
        for ((i, c) in cases.withIndex()) { val (cmp, e) = c.playNew(Arm.RIGHT, "case $i"); compared += cmp; edgesSeen += e }
        val right = Rect(116, 100, AREA.w, AREA.h)
        for (arm in Arm.entries) { val (cmp, e) = Shape(kind = 4, src = 0, x = 148, xR = 170, dxL = 3000).playNew(arm, "per lens $arm", right); compared += cmp; edgesSeen += e }
        assertTrue(compared > 30_000 && edgesSeen > 500, "pixels compared $compared, edge pixels $edgesSeen")
    }

    /** §12.7: "a fold equals every step" — on layer old, over `none`, folding across m and across a band's start. */
    @Test
    fun aFoldedPresentDrawsWhatEveryStepWouldHaveLeft_12_7() {
        val c = Shape(src = 0x310, m = 3, s = 4, n = 10, tab = intArrayOf(300, 900, 1800, 3000, 3700, 4096), lvl0 = 15, lvl1 = 9)
        fun rig() = Rig(FALLS).also { r -> r.write(TAB4, table(*c.tab!!)); r.write(PROG4, c.prog()); assertEquals(0, r.start()) }
        fun Rig.picture() = (AREA.y until AREA.bottom).map { y -> (AREA.x until AREA.right).map { x -> px(x, y) } }
        for (to in 2..c.n) {
            val every = rig().also { r -> for (k in 1..to) r.step(k) }
            val folded = rig().also { r -> r.step(1); r.step(to) }
            assertEquals(every.picture(), folded.picture(), "from step 1 to step $to")
        }
    }

    /** One model-3 segment in the text's own terms; [tab] is the table over n' = n − s (null: ease 0 over n'). */
    private class Shape(val kind: Int = 0, val n: Int = 8, val gw: Int = 4, val gh: Int = 3, val a: Int = 40, val b: Int = 20, val crack: Int = 15,
                        val edge: Int = 5, val edges: Boolean = true, val m: Int = 2, val s: Int = 2, val f0: Int = 0, val f1: Int = 4096,
                        val x: Int = 148, val xR: Int? = null, val dxL: Int = 1024, val dxR: Int = 0, val dy: Int = 20, val src: Int = if (kind == 4) 0 else 6,
                        val lvl0: Int = 15, val lvl1: Int = 15, val opt: Int = 0, val sigma: Int = 0x5A5A, val anchor: Int = 0,
                        val tab: IntArray? = intArrayOf(400, 1300, 2500, 3500, 3900, 4096), val area: Rect = AREA) {
        fun seg() = seg2(PIECES, n, if (tab == null) 0 else 2, kind, src, x, xR ?: 0, b, dxL, dxR, dy, lvl0, lvl1, opt, TAB4, h0 = sigma,
            h1 = a or (crack shl 8) or (edge shl 12), anchor = anchor, w0 = f0, w1 = f1, aux0 = gw or (gh shl 8),
            aux1 = 3 or (m shl 2) or (if (edges) 0x80 else 0) or (s shl 8))
        fun prog() = prog2(OWN, track(area, if (kind == 4) 3 else BD_NONE, seg()))
        val n1 get() = n - s
        /** E over n' at t (E[0] = 0). */
        fun eN(t: Int) = if (t == 0) 0 else tab?.get(t - 1) ?: ((4096L * t) / n1).toInt()
        /** The eased level at the segment's local step t: the table read at min(t, n'). */
        fun lvl(t: Int) = lvl0 + (((lvl1 - lvl0) * (if (t == 0) 0 else tab?.get(minOf(t, n1) - 1) ?: ((4096L * t) / n).toInt())) + 2048 shr 12)

        // ---- §12.7 in its own words, on the lens whose area is [ar] and drift centre [xc]
        inner class Lens(val ar: Rect, val xc: Int, val tag: Int) {
            val sg = if (opt and 0x80 != 0) sigma xor tag else sigma
            fun yj(j: Int) = ar.y + (j * ar.h) / gh
            fun cut(j: Int, y: Int): IntArray {
                val mj = (yj(j) + yj(j + 1)) shr 1
                val out = IntArray(gw + 1); out[0] = ar.x; out[gw] = ar.x + ar.w
                for (i in 1 until gw) {
                    val c = (j shl 8) or i
                    val sl = ((EffectsSim.h3(sg, c, 2).toLong() and 0xFFFFFFFFL) % (2 * a + 1)).toInt() - a
                    val o = ((EffectsSim.h3(sg, c, 3).toLong() and 0xFFFFFFFFL) % (2 * b + 1)).toInt() - b
                    var v = ar.x + (i * ar.w) / gw + o + ((sl * (y - mj)) shr 8)
                    if (v < ar.x) v = ar.x
                    if (v > ar.x + ar.w) v = ar.x + ar.w
                    out[i] = maxOf(v, out[i - 1])
                }
                return out
            }
            fun tj(j: Int, t: Int): Int {
                val delta = if (gh == 1) 0 else if (kind == 0) (gh - 1 - j) * s / (gh - 1) else j * s / (gh - 1)
                return minOf(maxOf(t - delta, 0), n1)
            }
            fun fj(j: Int, t: Int) = f0 + (((f1 - f0) * eN(tj(j, t)) + 2048) shr 12)
            fun bigDy(j: Int, t: Int) = (dy * fj(j, t) + 2048) shr 12
            fun bigDx(i: Int, j: Int, t: Int): Int {
                val cx = ar.x + (((i * ar.w) / gw + ((i + 1) * ar.w) / gw) shr 1)
                return ((cx - xc) * ((dxL * fj(j, t) + 2048) shr 12) + 2048) shr 12
            }
            fun edgePx(i: Int, j: Int, y: Int, px: Int, xs: IntArray) = xs[i] < xs[i + 1] && px >= xs[i] && px < xs[i + 1] &&
                ((i >= 1 && px == xs[i]) || (i <= gw - 2 && px == xs[i + 1] - 1) || (j >= 1 && y == yj(j)) || (j <= gh - 2 && y == yj(j + 1) - 1))
            fun inArea(x: Int, y: Int) = x >= ar.x && x < ar.x + ar.w && y >= ar.y && y < ar.y + ar.h
        }

        /** Plays the segment on [arm] (a per-lens track when [right] is given) and compares every pixel of the area and the
         *  ring beside it with layer old's rule from b = k − 1 to k. Returns (pixels compared, edge pixels met). */
        fun playOld(arm: Arm, what: String, right: Rect? = null): Pair<Int, Int> {
            val r = Rig(FALLS, arm)
            r.write(TAB4, table(*(tab ?: intArrayOf(4096))))
            r.write(PROG4, if (right == null) prog() else prog2(OWN, trackPL(area, right, BD_NONE, seg())))
            assertEquals(0, r.start(), what)
            val ar = if (arm == Arm.LEFT || right == null) area else right
            val ln = Lens(ar, if (arm == Arm.LEFT || right == null) x else xR!!, TAG)
            var pic = Array(ar.h) { yy -> IntArray(ar.w) { xx -> PIC(ar.x + xx, ar.y + yy) } }
            var cmp = 0; var edgesMet = 0
            val levels = IntArray(n + 1) { if (it == 0) 15 else lvl(it) }
            for (k in 1..n) {
                r.step(k)
                val bb = k - 1
                val g = IntArray(16) { v -> if (levels[bb] == 0) 0 else minOf(15, v * levels[k] / levels[bb]) }
                val next = Array(ar.h) { IntArray(ar.w) }
                for (yy in ar.y until ar.y + ar.h) for (xx in ar.x until ar.x + ar.w) {
                    var v = vacate(xx, yy, k)
                    for (j in 0 until gh) {
                        val dk = ln.bigDy(j, k); val y = yy - dk
                        if (y < ln.yj(j) || y >= ln.yj(j + 1)) continue
                        val xs = ln.cut(j, y)
                        for (i in 0 until gw) {
                            val dxk = ln.bigDx(i, j, k)
                            if (xx < xs[i] + dxk || xx >= xs[i + 1] + dxk) continue
                            val sx = xx - (dxk - ln.bigDx(i, j, bb)); val sy = yy - (dk - ln.bigDy(j, bb))
                            if (!ln.inArea(sx, sy)) continue
                            val t = ln.tj(j, k)
                            v = if (edges && t >= 1 && ln.edgePx(i, j, y, xx - dxk, xs)) { edgesMet++; if (t < m) crack else edge }
                                else g[pic[sy - ar.y][sx - ar.x]]
                        }
                    }
                    next[yy - ar.y][xx - ar.x] = v
                    assertEquals(v, r.px(xx, yy), "$what, step $k at ($xx, $yy)")
                    cmp++
                }
                pic = next
                for (yy in ar.y until ar.y + ar.h) for (xx in listOf(ar.x - 1, ar.x + ar.w)) assertEquals(PIC(xx, yy), r.px(xx, yy), "$what, step $k, beside the area at ($xx, $yy)")
            }
            return cmp to edgesMet
        }

        /** §12.2's vacate at the segment's local step [j]: a level, or 0x10 the shadow's same pixel through its ramp. */
        fun vacate(x: Int, y: Int, j: Int): Int {
            if (src and 0xFF <= 15) return src and 0xFF
            val rr = src shr 8
            return if (rr == 0 || j >= rr) PIC(x, y) else PIC(x, y) * (15 * j / rr) / 15
        }

        /** Layer new: the backdrop level 3, then each piece's pixels and its edges, in index order, at every step. */
        fun playNew(arm: Arm, what: String, right: Rect? = null): Pair<Int, Int> {
            val r = Rig(FALLS, arm)
            r.write(TAB4, table(*(tab ?: intArrayOf(4096))))
            r.write(PROG4, if (right == null) prog() else prog2(OWN, trackPL(area, right, 3, seg())))
            assertEquals(0, r.start(), what)
            val ar = if (arm == Arm.LEFT || right == null) area else right
            val ln = Lens(ar, if (arm == Arm.LEFT || right == null) x else xR!!, TAG)
            var cmp = 0; var edgesMet = 0
            for (k in 1..n) {
                r.step(k)
                val want = Array(ar.h) { IntArray(ar.w) { 3 } }
                val l = lvl(k)
                for (j in 0 until gh) for (i in 0 until gw) {
                    val dyv = ln.bigDy(j, k); val dxv = ln.bigDx(i, j, k)
                    for (y in ln.yj(j) until ln.yj(j + 1)) {
                        val xs = ln.cut(j, y)
                        for (px in xs[i] until xs[i + 1]) {
                            val v = PIC(px, y)
                            if (opt and 0x10 != 0 && v == 0) continue
                            if (ln.inArea(px + dxv, y + dyv)) want[y + dyv - ar.y][px + dxv - ar.x] = v * l / 15
                        }
                    }
                    val t = ln.tj(j, k)
                    if (edges) for (y in ln.yj(j) until ln.yj(j + 1)) {
                        val xs = ln.cut(j, y)
                        for (px in xs[i] until xs[i + 1]) if (ln.edgePx(i, j, y, px, xs) && ln.inArea(px + dxv, y + dyv)) {
                            want[y + dyv - ar.y][px + dxv - ar.x] = if (t > n1 - m) crack else edge; edgesMet++
                        }
                    }
                }
                for (yy in ar.y until ar.y + ar.h) for (xx in ar.x until ar.x + ar.w) {
                    assertEquals(want[yy - ar.y][xx - ar.x], r.px(xx, yy), "$what, step $k at ($xx, $yy)"); cmp++
                }
                for (yy in ar.y until ar.y + ar.h) for (xx in listOf(ar.x - 1, ar.x + ar.w)) assertEquals(PIC(xx, yy), r.px(xx, yy), "$what, step $k, beside the area at ($xx, $yy)")
            }
            return cmp to edgesMet
        }
    }

    // ------------------------------------------------------------------------------- the fixture and the encoder
    private class Rig(features: Int, val arm: Arm = Arm.RIGHT) {
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features; it.clockIsOsTick = true }
        var now = 1000L
        fun msg(m: ByteArray) = sim.conformanceMessage(arm, m, now)
        fun write(off4: Int, b: ByteArray) = assertTrue(msg(byteArrayOf(19) + u16(off4) + u16(pad(b).size) + pad(b)), "mode 19 at $off4")
        /** The PLAY at 5000, period 20: 0 taken, else the refusal's reason. Step k is drawn at 5000 + (k − 1)·20. */
        fun start(): Int { now = 5000; return if (msg(byteArrayOf(26, 0, 0, 20) + u16(PROG4) + u16(TAG) + u16(0) + u16(0) + ByteArray(6))) 0 else sim.refusalRecord(arm)[1] }
        fun step(k: Int) { now = 5000L + (k - 1) * 20; sim.conformanceWake(arm, now) }
        fun px(x: Int, y: Int) = EffectsSim.nib(sim.panel(arm), STRIDE, x, y)
        init {
            sim.conformanceLease(arm, true, now)
            sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, 0x7C, now)
            val kf = ByteArray(STRIDE * 480)
            for (y in 0 until 480) for (x in 0 until 640) EffectsSim.setNib(kf, STRIDE, x, y, PIC(x, y))
            assertTrue(msg(CfwModes.keyframe(Zl.encodeCfw(kf))), "the keyframe")
        }
    }

    private companion object {
        const val FALLS = 0x13FDFF; const val BIT17 = 1 shl 17; const val PIECES = 4; const val FILL = 1; const val TAG = 0x0301
        const val OWN = 1; const val BD_NONE = 0xFF; const val STRIDE = 320
        const val PROG4 = 16; const val TAB4 = 600
        val AREA = Rect(100, 100, 96, 48)
        /** The panel's and the shadow's picture: every level, 0 among them. */
        val PIC = { x: Int, y: Int -> (x * 5 + y * 3) % 16 }

        /** The simulator's answer to a PLAY of [prog] (0 taken, else the reason), a table of six at TAB4. */
        fun why(prog: ByteArray, features: Int = FALLS, tab: IntArray = intArrayOf(400, 1300, 2500, 3500, 3900, 4096)): Int =
            Rig(features).run { write(TAB4, table(*tab)); write(PROG4, prog); start() }

        fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        fun pad(b: ByteArray) = b.copyOf((b.size + 3) and 3.inv())
        fun table(vararg e: Int) = pad(byteArrayOf(e.size.toByte(), 0) + e.fold(ByteArray(0)) { a, v -> a + u16(v) })
        /** §7.2's 40 bytes: §5.4's 32, then w0 · w1 · aux0 · aux1. */
        fun seg2(verb: Int, steps: Int, ease: Int = 0, kind: Int = 0, src: Int = 0, xL: Int = 0, xR: Int = 0, y: Int = 0,
                 dxL: Int = 0, dxR: Int = 0, dy: Int = 0, lvl0: Int = 0, lvl1: Int = 0, opt: Int = 0, table: Int = 0,
                 h0: Int = 0, h1: Int = 0, anchor: Int = 0, w0: Int = 0, w1: Int = 0, aux0: Int = 0, aux1: Int = 0): ByteArray =
            byteArrayOf(verb.toByte(), steps.toByte(), ease.toByte(), kind.toByte()) + u16(src) + u16(xL) + u16(xR) + u16(y) +
                u16(dxL) + u16(dxR) + u16(dy) + byteArrayOf(lvl0.toByte(), lvl1.toByte(), opt.toByte(), 0) + u16(table) +
                u16(h0) + u16(h1) + byteArrayOf(anchor.toByte(), 0, 0, 0) + u16(w0) + u16(w1) + u16(aux0) + u16(aux1)
        fun rect(r: Rect) = u16(r.x) + u16(r.y) + u16(r.w) + u16(r.h)
        fun track(area: Rect, backdrop: Int, vararg segs: ByteArray) =
            byteArrayOf(segs.size.toByte(), backdrop.toByte(), 0, 0) + rect(area) + segs.fold(ByteArray(0)) { a, s -> a + s }
        fun trackPL(left: Rect, right: Rect, backdrop: Int, vararg segs: ByteArray) =
            byteArrayOf(segs.size.toByte(), backdrop.toByte(), 1, 0) + rect(left) + rect(right) + segs.fold(ByteArray(0)) { a, s -> a + s }
        fun prog2(flags: Int, vararg tracks: ByteArray): ByteArray {
            val body = tracks.fold(ByteArray(0)) { a, t -> a + t }
            return byteArrayOf(2, tracks.size.toByte()) + u16(8 + body.size) + byteArrayOf(flags.toByte(), 0, 0, 0) + body
        }
    }
}
