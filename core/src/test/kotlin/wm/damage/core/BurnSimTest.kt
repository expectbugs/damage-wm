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
 * `FIRMWARE.md` §12.6 BURN (DamageCaps bit 16, AK1b-1) through the simulator's messages and wakes, each rule written from
 * the contract's TEXT: the bit (§12.10), the segment's fields and context (5), the none-backdrop rule (2), the values (12,
 * §12.9), the five bands, the tongues and the embers pixel by pixel, the below source, a pair as one band, an odd width, and a
 * folded present. It names no product call of BURN's, so it compiles on a tree without the verb. The DSL's side is
 * [ReshapeSimTest]'s; the SET, the fire and the budget's cap are the vectors' (`v7-burn`, `v7-order`, `v7-budget`).
 */
class BurnSimTest {

    /** §12.10: verb 8 is 5 without bit 16 (§12.9), whatever else of §12 the build has; taken with bits 14 and 16, with or
     *  without the squeeze. */
    @Test
    fun theBitGatesBurnThroughTheSim_12_10() {
        for ((features, want) in listOf(0xDFF to 5, 0x3DFF to 5, 0x7DFF to 5, 0xFDFF to 5, 0x17DFF to 0, 0x1FDFF to 0, 0x3FDFF to 0))
            assertEquals(want, why(burning(), features = features), "features 0x${features.toString(16)}")
    }

    /** §12.6: kind 0; opt bit 7 only; w1 bits 12–15 and every field BURN does not use 0; only in an OWN program; an ease that
     *  never falls; the edge's record — each 5. */
    @Test
    fun burnsFieldsContextEaseAndEdgeAre5_12_6() {
        assertEquals(0, why(burning()), "taken"); assertEquals(0, why(burning(seg(opt = 0x80))), "opt bit 7")
        val bad = listOf("kind 1" to seg(kind = 1), "kind 4" to seg(kind = 4), "opt bit 0" to seg(opt = 1), "opt bit 6" to seg(opt = 0x40),
            "xL" to seg(xL = 2), "dxL" to seg(dxL = 2), "lvl0" to seg(lvl0 = 1), "lvl1" to seg(lvl1 = 1), "anchor" to seg(anchor = 1),
            "w1 bit 12" to seg(w1 = 0x1000), "w1 bit 15" to seg(w1 = 0x8000), "a falling table" to seg(ease = 2, table = TAB4))
        for ((what, s) in bad) assertEquals(5, why(burning(s), tab = table(3000, 2000, 3000, 4096)), what)
        assertEquals(5, why(burning(seg(ease = 2, table = TAB4), backdrop = 4), tab = table(3000, 2000, 3000, 4096)), "a falling table over a level")
        // §5.4's per-lens track: xR and dxR are fields too
        val right = Rect(116, 100, 64, 32)
        for ((what, s) in listOf("xR" to seg(xR = 2), "dxR" to seg(dxR = 2))) assertEquals(5, why(prog2(OWN, trackPL(AREA, right, BD_NONE, s))), what)
        assertEquals(0, why(prog2(OWN, trackPL(AREA, right, BD_NONE, seg()))), "per lens")
        assertEquals(5, why(burning(flags = 0, backdrop = 4)), "not OWN")
        for ((what, p) in listOf("n 0" to profile(n = 0), "n 129" to profile(*IntArray(129)), "an entry 4096" to profile(4096)))
            assertEquals(5, why(burning(), prof = p), "the edge: $what")
    }

    /** §5.4 on a BURN: the table's n is compared with the steps a parameter gives (5 at the walk, 0 steps too), and only a BURN
     *  without a table answers 0 steps with the values' 12. */
    @Test
    fun aBurnsStepsFromAParameterAgainstItsTable_5_4() {
        fun s(ease: Int) = burning(seg(ease = ease, table = TAB4).also { it[30] = (0x80 or (13 shl 2)).toByte() })   // pref0: P0 into the steps
        for ((p0, want) in listOf(4 to 0, 3 to 5, 0 to 5, 256 to 5)) assertEquals(want, why(s(2), p0 = p0), "a table of 4, P0 = $p0")
        for ((p0, want) in listOf(4 to 0, 0 to 12)) assertEquals(want, why(s(0), p0 = p0), "no table, P0 = $p0")
    }

    /** §12.6, §7.2: a `none` track of WAITs and one BURN leaves what it does not paint to the panel (taken); two BURNs, or a
     *  BURN and a REVEAL, in such a track: 2. Over a level backdrop two BURNs are taken. */
    @Test
    fun oneBurnLeavesTheRestToThePanelTwoAre2_12_6() {
        val reveal = seg2(3, 4, kind = 3, src = 5, xL = 100, xR = 100, y = 100, dxL = 64, dxR = 64, dy = 32)
        val cases = listOf("WAIT and BURN" to (listOf(seg2(0, 2), seg()) to 0), "BURN and WAIT" to (listOf(seg(), seg2(0, 2)) to 0),
            "two BURNs" to (listOf(seg(), seg()) to 2), "BURN and REVEAL" to (listOf(seg(), reveal) to 2), "BURN and FILL" to (listOf(seg(), seg2(1, 2, kind = 3)) to 2))
        for ((what, c) in cases) assertEquals(c.second, why(prog2(OWN, track(AREA, BD_NONE, *c.first.toTypedArray()))), what)
        assertEquals(0, why(prog2(OWN, track(AREA, 4, seg(), seg()))), "two BURNs over a level")
    }

    /** §12.9's BURN values (12): y or dy below 0; kw 0 with Tmax ≥ 1 (taken with Tmax 0); fl 0; an odd left edge on either
     *  lens; `src` — 0x11, 0x12, a level with a ramp byte, a ramp past the steps. */
    @Test
    fun burnsValuesAre12_12_9() {
        val cases = listOf("y −1" to (burning(seg(y = -1)) to 12), "dy −1" to (burning(seg(dy = -1)) to 12), "dy 0" to (burning(seg(dy = 0)) to 0),
            "kw 0 with tongues" to (burning(seg(aux0 = 8)) to 12), "kw 0 without" to (burning(seg(aux0 = 0)) to 0), "kw past NL" to (burning(seg(aux0 = 0xFF08)) to 0),
            "fl 0" to (burning(seg(aux1 = 4)) to 12), "fl 255" to (burning(seg(aux1 = 0xFF04)) to 0),
            "an odd left edge" to (burning(area = Rect(101, 100, 64, 32)) to 12),
            "an odd left edge on RIGHT" to (prog2(OWN, trackPL(AREA, Rect(117, 100, 64, 32), BD_NONE, seg())) to 12),
            "an odd left edge on LEFT" to (prog2(OWN, trackPL(Rect(101, 100, 64, 32), AREA, BD_NONE, seg())) to 12),
            "an odd width" to (burning(area = Rect(100, 100, 63, 32)) to 0),
            "0x11" to (burning(seg(src = 0x11)) to 12), "0x12" to (burning(seg(src = 0x12)) to 12), "a level 16 is 0x10" to (burning(seg(src = 0x10)) to 0),
            "a level with a ramp" to (burning(seg(src = 0x105)) to 12), "a ramp of n" to (burning(seg(src = 0x410)) to 0), "a ramp past n" to (burning(seg(src = 0x510)) to 12))
        for ((what, c) in cases) assertEquals(c.second, why(c.first), what)
    }

    /** §12.6 in numbers: y 4, dy 8 over eases of a quarter each and a flat edge of 2 → h 8, 10, 12, 14 from the bottom row up;
     *  S 2, no tongues, density 0 — the below's level 9 under h − 2, the scorch level 2 up to h, the panel's own 3 above. */
    @Test
    fun theBandsFromTheBottomRowUp_12_6() {
        val r = Rig(BURNS)
        r.write(PROF4, profile(2)); r.write(TAB4, table(1024, 2048, 3072, 4096))
        r.write(PROG4, burning(seg(ease = 2, table = TAB4, src = 9, y = 4, dy = 8, w0 = LEVELS, w1 = 0x0100, aux0 = 0, aux1 = 0x0102)))
        assertEquals(0, r.start())
        for (k in 1..4) {
            r.step(k)
            val h = 6 + 2 * k
            assertEquals(List(h - 2) { 9 } + listOf(2, 2) + List(32 - h) { 3 }, (0 until 32).map { d -> r.px(130, 131 - d) }, "step $k")
        }
    }

    /** §12.6 pixel by pixel against the text (the shapes: embers at density 0, 100 and 255; fl 1 and 2; Tmax 0, 9 and 40; S 0,
     *  5 and past h; kw 1, 5 and past NL; a ragged edge; the below a level, 0x10, 0x10 with its ramp; the seed with and
     *  without the tag; a height past the area; an odd width), at every step, on a panel whose picture is not uniform. */
    @Test
    fun everyPixelAtEveryStepIsTheTexts_12_6() {
        val ragged = intArrayOf(0, 9, 3, 14, 6)
        val cases = listOf(
            Shape(), Shape(density = 0, fl = 1), Shape(density = 255, tmax = 40, kw = 1), Shape(tmax = 0, kw = 0, s = 5), Shape(s = 0, tmax = 9, kw = 5),
            Shape(kw = 200, tmax = 40), Shape(s = 60, y = 3), Shape(src = 0x10), Shape(src = 0x310), Shape(opt = 0x80), Shape(sigma = 0xBEEF),
            Shape(area = Rect(100, 100, 63, 32)), Shape(y = 32767, dy = 32767), Shape(edge = intArrayOf(4095)), Shape(edge = ragged, dy = 40))
        val bands = IntArray(6)
        for ((i, c) in cases.withIndex()) {
            val r = Rig(BURNS) { x, y -> (x * 5 + y * 3) % 13 + 1 }
            r.write(PROF4, profile(*c.edge)); r.write(TAB4, table(*EASES)); r.write(PROG4, burning(c.seg(), area = c.area))
            assertEquals(0, r.start(), "case $i")
            val seen = HashMap<Pair<Int, Int>, Int>()
            for (k in 1..EASES.size) {
                r.step(k)
                for (y in c.area.y until c.area.bottom) for (x in c.area.x until c.area.right) {
                    val pic = (x * 5 + y * 3) % 13 + 1
                    val (band, level) = c.pixel(x, y, k, pic)
                    bands[band]++
                    if (level != null) seen[x to y] = level
                    assertEquals(seen[x to y] ?: pic, r.px(x, y), "case $i, step $k at ($x, $y), band $band")
                }
                // the pixel past an odd area's last line is not written; nor is anything beside the area
                for (y in c.area.y until c.area.bottom) for (x in listOf(c.area.x - 1, c.area.right))
                    assertEquals((x * 5 + y * 3) % 13 + 1, r.px(x, y), "case $i, step $k, beside the area at ($x, $y)")
            }
        }
        assertTrue(bands.all { it > 100 }, "every band was drawn and compared: ${bands.toList()}")
    }

    /** §12.6: "h_λ never falls … a present that folds draws what every step would have left" — over `none`, at each step. */
    @Test
    fun aFoldedPresentDrawsWhatEveryStepWouldHaveLeft_12_6() {
        val c = Shape(tmax = 40, kw = 3, src = 0x310)
        fun rig() = Rig(BURNS) { x, y -> (x * 5 + y * 3) % 13 + 1 }.also { r ->
            r.write(PROF4, profile(*c.edge)); r.write(TAB4, table(*EASES)); r.write(PROG4, burning(c.seg())); assertEquals(0, r.start()) }
        fun Rig.picture() = (AREA.y until AREA.bottom).map { y -> (AREA.x until AREA.right).map { x -> px(x, y) } }
        for (to in 2..EASES.size) {
            val every = rig().also { r -> for (k in 1..to) r.step(k) }
            val folded = rig().also { r -> r.step(1); r.step(to) }
            assertEquals(every.picture(), folded.picture(), "from step 1 to step $to")
        }
    }

    /** One BURN in the text's own terms: [pixel] is §12.6's band (0 below · 1 scorch · 2 ember · 3 flame · 4 char · 5 above)
     *  and its level (null: not painted). */
    private class Shape(val density: Int = 100, val fl: Int = 2, val tmax: Int = 9, val kw: Int = 4, val s: Int = 5, val y: Int = 2, val dy: Int = 20,
                        val src: Int = 9, val opt: Int = 0, val sigma: Int = 0x1234, val edge: IntArray = intArrayOf(0, 9, 3), val area: Rect = AREA) {
        fun seg() = seg2(BURN, EASES.size, ease = 2, table = TAB4, src = src, y = y, dy = dy, opt = opt, h0 = sigma, h1 = PROF4, w0 = LEVELS,
            w1 = density or 0x0600, aux0 = tmax or (kw shl 8), aux1 = s or (fl shl 8))
        fun pixel(x: Int, yy: Int, j: Int, pic: Int): Pair<Int, Int?> {
            val lam = (x - area.x) / 2; val nl = (area.w + 1) / 2
            val d = area.y + area.h - 1 - yy
            // §12.3's P(λ), here with whole-number interpolation between the two entries
            val u = lam * (edge.size - 1); val i = if (edge.size == 1) 0 else u / (nl - 1); val nu = if (edge.size == 1) 0 else u % (nl - 1)
            val p = if (edge.size == 1 || i == edge.size - 1) edge[i] else (edge[i] * (nl - 1 - nu) + edge[i + 1] * nu) / (nl - 1)
            val h = y + ((dy * EASES[j - 1] + 2048) shr 12) + p
            val sg = if (opt == 0x80) sigma xor TAG else sigma
            val phi = j / fl
            fun knot(k: Int) = ((EffectsSim.h3(sg, k, phi).toLong() and 0xFFFFFFFFL) % (tmax + 1)).toInt()
            val t = if (tmax == 0) 0 else (knot(lam / kw) * (kw - lam % kw) + knot(lam / kw + 1) * (lam % kw)) / kw
            return when {
                d >= h + tmax -> 5 to null
                d >= h + t -> 4 to 6
                d >= h -> 3 to (15 * (t - (d - h)) + 5 * (d - h)) / t
                d >= h - s -> if ((EffectsSim.h3(sg, 0x01000000 + ((yy - area.y) shl 12) + lam, phi) and 0xFF) < density) 2 to 11 else 1 to 2
                src and 0xFF == 0x10 -> 0 to (src shr 8).let { r -> if (r == 0 || j >= r) pic else pic * (15 * j / r) / 15 }
                else -> 0 to src
            }
        }
    }

    // ------------------------------------------------------------------------------- the fixture and the encoder
    private class Rig(features: Int, pic: (Int, Int) -> Int = { _, _ -> 3 }) {
        val arm = Arm.RIGHT
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features; it.clockIsOsTick = true }
        var now = 1000L
        fun msg(m: ByteArray) = sim.conformanceMessage(arm, m, now)
        fun write(off4: Int, b: ByteArray) = assertTrue(msg(byteArrayOf(19) + u16(off4) + u16(pad(b).size) + pad(b)), "mode 19 at $off4")
        /** The PLAY at 5000, period 20, P0 = [p0]: 0 taken, else the refusal's reason. Step k is drawn at 5000 + (k − 1)·20. */
        fun start(p0: Int = 0): Int { now = 5000; return if (msg(byteArrayOf(26, 0, 0, 20) + u16(PROG4) + u16(TAG) + u16(0) + u16(p0) + ByteArray(6))) 0 else sim.refusalRecord(arm)[1] }
        fun step(k: Int) { now = 5000L + (k - 1) * 20; sim.conformanceWake(arm, now) }
        fun px(x: Int, y: Int) = EffectsSim.nib(sim.panel(arm), STRIDE, x, y)
        init {
            sim.conformanceLease(arm, true, now)
            sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, 0x7C, now)
            val kf = ByteArray(STRIDE * 480)
            for (y in 0 until 480) for (x in 0 until 640) EffectsSim.setNib(kf, STRIDE, x, y, pic(x, y))
            assertTrue(msg(CfwModes.keyframe(Zl.encodeCfw(kf))), "the keyframe")
        }
    }

    private companion object {
        const val BURNS = 0x1FDFF; const val BURN = 8; const val TAG = 0x0301
        const val OWN = 1; const val BD_NONE = 0xFF; const val STRIDE = 320
        const val PROG4 = 16; const val PROF4 = 256; const val TAB4 = 400
        /** hot 15, tip 5, scorch 2, ember 11. */
        const val LEVELS = 15 or (5 shl 4) or (2 shl 8) or (11 shl 12)
        val AREA = Rect(100, 100, 64, 32)
        val EASES = intArrayOf(300, 900, 900, 2100, 3300, 4096)

        /** A BURN of four steps that the glasses take; each case changes one field. */
        fun seg(kind: Int = 0, ease: Int = 0, table: Int = 0, src: Int = 9, xL: Int = 0, xR: Int = 0, y: Int = 2, dxL: Int = 0, dxR: Int = 0, dy: Int = 20, lvl0: Int = 0,
                lvl1: Int = 0, opt: Int = 0, anchor: Int = 0, w0: Int = LEVELS, w1: Int = 0x0118, aux0: Int = 0x0408, aux1: Int = 0x0204) =
            seg2(BURN, 4, ease, kind, src, xL, xR, y, dxL, dxR, dy, lvl0, lvl1, opt, table, h0 = 7, h1 = PROF4, anchor = anchor, w0 = w0, w1 = w1, aux0 = aux0, aux1 = aux1)
        fun burning(s: ByteArray = seg(), flags: Int = OWN, backdrop: Int = BD_NONE, area: Rect = AREA) = prog2(flags, track(area, backdrop, s))
        /** The simulator's answer to a PLAY of [prog] (0 taken, else the reason), the edge at PROF4 and a table at TAB4. */
        fun why(prog: ByteArray, features: Int = BURNS, prof: ByteArray = profile(0, 9, 3), tab: ByteArray = table(1000, 1000, 1000, 4096), p0: Int = 0): Int =
            Rig(features).run { write(PROF4, prof); write(TAB4, tab); write(PROG4, prog); start(p0) }

        fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        fun pad(b: ByteArray) = b.copyOf((b.size + 3) and 3.inv())
        fun profile(vararg p: Int, n: Int = p.size) = pad(byteArrayOf(n.toByte(), 0) + p.fold(ByteArray(0)) { a, v -> a + u16(v) })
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
