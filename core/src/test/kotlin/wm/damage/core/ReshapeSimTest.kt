package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Zl
import wm.damage.core.motion.Motion
import wm.damage.core.motion.Motion.Backdrop
import wm.damage.core.motion.MotionProgram
import wm.damage.core.sim.EffectsSim
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg

/**
 * `FIRMWARE.md` §12 bits 14 and 15 (AK1a) through the simulator and the DSL, each rule written from the contract's TEXT:
 * the bits (§12.10), the line profile's walk and reading (§12.3), FLOW's fields, context, values and both kinds' pixels
 * (§12.4), the vacate's form and ramp (§12.2), SHRINK's carry, row profile, 0x11 and quiver (§12.5), the waiting track
 * (§12.8) and the budget's terms (§12.9). The records come from this file's own encoder, from the contract's tables. Bit 16
 * (AK1b-1): BURN's contexts at the validator, its budget term and its DSL; its pictures and refusals are [BurnSimTest]'s.
 */
class ReshapeSimTest {

    // ------------------------------------------------------------------------------------------------ §12.10 the bits
    /** §12.10: FLOW needs bit 14 (verb 7 is 5 without it, §12.9), SHRINK's carry needs bit 15; through the sim's
     *  `damageFeatures`. No build reports bit 15 without bit 14 ("Bits 15–17 each need bit 14"): no case here. */
    @Test
    fun theBitsGateFlowAndTheSqueezeThroughTheSim_12_10() {
        val flow = prog2(OWN, track(AREA, BD_NONE, flowSeg()))
        val carry = prog2(OWN, track(AREA, BD_NONE, shrinkSeg(opt = 1, w0 = 48)))
        for ((features, wantFlow, wantCarry) in listOf(Triple(C4, 5, 5), Triple(F14, 0, 5), Triple(F15, 0, 0))) {
            for ((prog, want) in listOf(flow to wantFlow, carry to wantCarry)) {
                val r = Rig(features)
                r.write(PROF4, profile(4095)); r.write(PROG4, prog)
                assertEquals(want, r.start(), "features 0x${features.toString(16)}, ${if (prog === flow) "FLOW" else "the carry"}")
            }
        }
    }

    // ------------------------------------------------------------------------------------------- §12.3 the profile
    /** §12.3: n 1..128, the reserved byte 0, every entry ≤ 4095, the record inside the cache — else 5 at the walk;
     *  FLOW's h1 and a profiled SHRINK's aux0 walk the same record. */
    @Test
    fun theProfileIsWalkedWholeOrRefused5_12_3() {
        val cases = listOf(
            "n 1" to (profile(4095) to 0), "n 128" to (profile(*IntArray(128) { it * 32 }) to 0),
            "n 0" to (profile(n = 0) to 5), "n 129" to (profile(*IntArray(129)) to 5),
            "the reserved byte 1" to (profile(7, reserved = 1) to 5), "an entry 4096" to (profile(0, 4096) to 5))
        for ((what, case) in cases) {
            assertEquals(case.second, why(prog2(OWN, track(AREA, BD_NONE, flowSeg())), prof = case.first), "FLOW, $what")
            assertEquals(case.second, why(prog2(OWN, track(AREA, BD_NONE, shrinkSeg(opt = 2, aux0 = PROF4))), prof = case.first), "SHRINK, $what")
        }
        // the record past the cache's end: n 2 at the last word (2 + 4 bytes from it)
        val last4 = CACHE / 4 - 1
        val c = cache(prog2(OWN, track(AREA, BD_NONE, flowSeg(h1 = last4))), last4 to byteArrayOf(2, 0, 0, 0))
        assertEquals(5, reason(model().validate(c, PROG4, IntArray(4), MotionSim.Op.PLAY, armed = true)), "a profile past the cache")
    }

    /** §12.3: P(λ) = P[0] when n = 1 or NL = 1; else linear between entries, the first on line 0 and the last on NL − 1. */
    @Test
    fun theProfileIsSpreadLinearlyOverTheLines_12_3() {
        assertContentEquals(intArrayOf(0, 1023, 2047, 3071, 4095), EffectsSim.profileLines(intArrayOf(0, 4095), 5))
        assertContentEquals(intArrayOf(0, 66, 133, 200), EffectsSim.profileLines(intArrayOf(0, 100, 200), 4))
        assertContentEquals(intArrayOf(7, 7, 7), EffectsSim.profileLines(intArrayOf(7), 3))
        assertContentEquals(intArrayOf(10), EffectsSim.profileLines(intArrayOf(10, 20, 30), 1))
    }

    // ------------------------------------------------------------------------------------------------- §12.4 FLOW
    /** §12.4: FLOW only in an OWN program (5 at a PLAY of a plain one, and at a SET); kind 0 or 4; no opt bit; every field
     *  it does not use 0; aux0 bits 1–15 zero. */
    @Test
    fun flowsContextAndUnusedFieldsAre5_12_4() {
        fun over(s: ByteArray, flags: Int = OWN) = prog2(flags, track(AREA, 0, s))
        assertEquals(0, why(over(flowSeg(kind = 4))), "kind 4 over a level backdrop")
        assertEquals(5, why(over(flowSeg(kind = 4), flags = 0)), "not OWN")
        assertEquals(5, why(over(flowSeg(kind = 4)), op = MotionSim.Op.SET), "a SET")
        val bad = listOf("kind 1" to flowSeg(kind = 1), "opt 1" to flowSeg(kind = 4, opt = 1), "xL" to flowSeg(kind = 4, xL = 2),
            "y" to flowSeg(kind = 4, y = 1), "dxL" to flowSeg(kind = 4, dxL = 1), "dy" to flowSeg(kind = 4, dy = 1),
            "h0" to flowSeg(kind = 4, h0 = 1), "aux1" to flowSeg(kind = 4, aux1 = 1), "aux0 bit 1" to flowSeg(kind = 4, aux0 = 2))
        for ((what, s) in bad) assertEquals(5, why(over(s)), what)
        assertEquals(5, why(over(flowSeg(kind = 4)), f14 = false), "verb 7 without bit 14")
    }

    /** §12.9's FLOW values (12) and the walk's ease (5): axis H with kind 0; an odd left edge with axis V; kind 0's f0 < 0
     *  or f1 < f0; `src`; an eased level past 15; a falling ease on kind 0 (the in-place rule, 5). */
    @Test
    fun flowsValuesAre12_12_9() {
        fun old(s: ByteArray, area: Rect = AREA) = prog2(OWN, track(area, BD_NONE, s))
        fun new(s: ByteArray, area: Rect = AREA) = prog2(OWN, track(area, 0, s))
        val odd = Rect(101, 100, 64, 32)
        val cases = listOf(
            "old, axis H" to (old(flowSeg(aux0 = 1)) to 12), "new, axis H" to (new(flowSeg(kind = 4, aux0 = 1)) to 0),
            "old, odd edge" to (old(flowSeg(), odd) to 12), "new, odd edge, axis V" to (new(flowSeg(kind = 4), odd) to 12),
            "new, odd edge, axis H" to (new(flowSeg(kind = 4, aux0 = 1), odd) to 0),
            "old, f0 −1" to (old(flowSeg(w0 = -1)) to 12), "old, f1 < f0" to (old(flowSeg(w0 = 100, w1 = 50)) to 12),
            "old, f1 = f0" to (old(flowSeg(w0 = 100, w1 = 100)) to 0), "new, F both ways" to (new(flowSeg(kind = 4, w0 = -8192, w1 = 8192)) to 0),
            "old, src 0x12" to (old(flowSeg(src = 0x12)) to 12), "old, a level with a ramp" to (old(flowSeg(src = 0x105)) to 12),
            "old, ramp past n" to (old(flowSeg(src = 0x510)) to 12), "old, ramp n" to (old(flowSeg(src = 0x410)) to 0),
            "old, 0x11 ramp n" to (old(flowSeg(src = 0x411)) to 0), "new, src 0x10" to (new(flowSeg(kind = 4, src = 0x10)) to 12),
            "new, src 1" to (new(flowSeg(kind = 4, src = 1)) to 12), "lvl1 16" to (new(flowSeg(kind = 4, lvl1 = 16)) to 12),
            "old, a falling table" to (old(flowSeg(ease = 2, table = TAB4)) to 5), "new, a falling table" to (new(flowSeg(kind = 4, ease = 2, table = TAB4)) to 0))
        for ((what, c) in cases) assertEquals(c.second, why(c.first, tab = table(3000, 2000, 3000, 4096)), what)
    }

    /** §12.4 kind 0: a pixel at or below the line's top Ō(k) is G of the base pixel Δ above; above it the vacate — a level,
     *  0x10 the shadow's (x, Y), 0x11 the shadow's (x, Y + Ha − Ō(k)). Lines are column pairs. */
    @Test
    fun flowOldMovesEachLineDownAndShowsTheVacate_12_4() {
        val area = Rect(0, 0, 4, 4)
        val shadow = ByteArray(STRIDE * 4).also { b -> for (y in 0 until 4) for (x in 0 until 4) EffectsSim.setNib(b, STRIDE, x, y, 10 + y) }
        fun run(v: EffectsSim.Vacate): List<List<Int>> {
            val buf = ByteArray(STRIDE * 4).also { b -> for (y in 0 until 4) for (x in 0 until 4) EffectsSim.setNib(b, STRIDE, x, y, y + 1) }
            EffectsSim.flowOld(buf, STRIDE, area, intArrayOf(0, 0), intArrayOf(1, 2), IntArray(16) { it }, v)
            return listOf(0, 2).map { x -> (0 until 4).map { y -> EffectsSim.nib(buf, STRIDE, x, y) } }
        }
        assertEquals(listOf(listOf(9, 1, 2, 3), listOf(9, 9, 1, 2)), run(EffectsSim.Vacate.level(9)))
        assertEquals(listOf(listOf(10, 1, 2, 3), listOf(10, 11, 1, 2)), run(EffectsSim.Vacate(0x10, 0, 0, shadow, STRIDE, area)))
        assertEquals(listOf(listOf(13, 1, 2, 3), listOf(12, 13, 1, 2)), run(EffectsSim.Vacate(0x11, 0, 0, shadow, STRIDE, area)))
    }

    /** §12.4 kind 4: the shadow's lines displaced by O_λ through make_lut(lvl); a source outside the area is not drawn. */
    @Test
    fun flowNewDrawsTheShadowsLinesDisplaced_12_4() {
        val area = Rect(0, 0, 4, 3)
        val byCol = ByteArray(STRIDE * 3).also { b -> for (y in 0 until 3) for (x in 0 until 4) EffectsSim.setNib(b, STRIDE, x, y, x + 1) }
        val byRow = ByteArray(STRIDE * 3).also { b -> for (y in 0 until 3) for (x in 0 until 4) EffectsSim.setNib(b, STRIDE, x, y, y + 1) }
        fun run(shadow: ByteArray, o: IntArray, axisH: Boolean): List<List<Int>> {
            val buf = ByteArray(STRIDE * 3).also { b -> for (y in 0 until 3) for (x in 0 until 4) EffectsSim.setNib(b, STRIDE, x, y, 7) }
            EffectsSim.flowNew(buf, STRIDE, shadow, area, o, axisH, 15)
            return (0 until 3).map { y -> (0 until 4).map { x -> EffectsSim.nib(buf, STRIDE, x, y) } }
        }
        assertEquals(listOf(listOf(1, 2, 3, 4), listOf(7, 1, 2, 3), listOf(2, 3, 4, 7)), run(byCol, intArrayOf(0, 1, -1), true), "axis H")
        assertEquals(listOf(listOf(7, 7, 1, 1), listOf(1, 1, 2, 2), listOf(2, 2, 3, 3)), run(byRow, intArrayOf(1, 0), false), "axis V")
    }

    // ------------------------------------------------------------------------------------------- §12.2 the vacate
    /** §12.2: a level with no ramp byte; 0x10 (and 0x11 where the verb defines it) with r ≤ n; anything else 12 — on C4
     *  only C3's levels. On PIECES 0x11 is 12. */
    @Test
    fun aVacateTakesSection12_2sForm_12_2() {
        fun sh(src: Int) = prog2(OWN, track(AREA, BD_NONE, shrinkSeg(src = src)))
        for ((src, onC4, on14) in listOf(Triple(5, 0, 0), Triple(0x10, 12, 0), Triple(0x410, 12, 0), Triple(0x510, 12, 12),
                Triple(0x105, 12, 12), Triple(0x12, 12, 12), Triple(0x11, 12, 0))) {
            assertEquals(onC4, why(sh(src), f14 = false), "SHRINK src 0x${src.toString(16)} on C4")
            assertEquals(on14, why(sh(src), f15 = false), "SHRINK src 0x${src.toString(16)} on bit 14")
        }
        val pieces = Motion.program2(PROG4, FX, own = true) {
            track(AREA, Backdrop.None) { pieces(Motion.LAYER_OLD, 4, dx = 8, vacate = Motion.VACATE_NEW) }
        }.records.first().second
        assertEquals(0, why(pieces), "PIECES layer old 0x10")
        assertEquals(12, why(pieces, f14 = false), "PIECES layer old 0x10 on C4")
        assertEquals(12, why(pieces.copyOf().also { it[24] = 0x11 }), "PIECES layer old 0x11")
    }

    /** §12.2: the vacated pixel s shows make_lut(⌊15·j / r⌋)[s] at local step j < r and s from j ≥ r (or r = 0); a source
     *  outside the area, or with no shadow, reads 0. */
    @Test
    fun theRampBringsTheVacateUpFromBlack_12_2() {
        val area = Rect(0, 0, 2, 1)
        val shadow = ByteArray(STRIDE).also { EffectsSim.setNib(it, STRIDE, 0, 0, 15); EffectsSim.setNib(it, STRIDE, 1, 0, 6) }
        assertEquals(listOf(0, 3, 7, 11, 15, 15), (0..5).map { j -> EffectsSim.Vacate(0x10, 4, j, shadow, STRIDE, area).at(0, 0) })
        assertEquals(listOf(0, 1, 2, 4, 6), (0..4).map { j -> EffectsSim.Vacate(0x10, 4, j, shadow, STRIDE, area).at(1, 0) })
        assertEquals(15, EffectsSim.Vacate(0x10, 0, 0, shadow, STRIDE, area).at(0, 0), "r 0: as it is from step 0")
        assertEquals(0, EffectsSim.Vacate(0x11, 0, 0, shadow, STRIDE, area).at(2, 0), "outside the area")
        assertEquals(0, EffectsSim.Vacate(0x10, 0, 0, null, STRIDE, area).at(0, 0), "no shadow published")
    }

    // --------------------------------------------------------------------------------------------- §12.5 SHRINK
    /** §12.5: on a bit-14 build without 15 the carry, the profile, aux0 and dxL are 5; on bit 15 they are taken. */
    @Test
    fun theSqueezeFieldsAre5WithoutBit15_12_5() {
        fun sh(s: ByteArray) = prog2(OWN, track(AREA, BD_NONE, s))
        val cases = listOf("the carry" to shrinkSeg(opt = 1, w0 = 48), "the profile" to shrinkSeg(opt = 2, aux0 = PROF4),
            "the quiver" to shrinkSeg(src = 0x11, dxL = 2))
        for ((what, s) in cases) {
            assertEquals(5, why(sh(s), f15 = false), "$what without bit 15")
            assertEquals(0, why(sh(s)), "$what on bit 15")
        }
        assertEquals(5, why(sh(shrinkSeg(aux0 = PROF4))), "aux0 without opt bit 1")
        assertEquals(5, why(sh(shrinkSeg(opt = 4))), "opt bit 2")
    }

    /** §12.9's SHRINK values on bit 15 (12): a profile with the height scaled or the width unscaled; 0x11 without exactly
     *  one scaled axis anchored 0 or 2; dxL above 63, or not 0 without 0x11; dxR not 0 on a per-lens track. */
    @Test
    fun theSqueezeValuesAre12_12_9() {
        fun sh(s: ByteArray) = prog2(OWN, track(AREA, BD_NONE, s))
        val cases = listOf(
            "a profile, the height scaled" to (shrinkSeg(w0 = 0, h0 = 32, h1 = 0, opt = 2, aux0 = PROF4) to 12),
            "a profile, both scaled" to (shrinkSeg(h0 = 32, h1 = 0, opt = 2, aux0 = PROF4) to 12),
            "0x11, both scaled" to (shrinkSeg(h0 = 32, h1 = 0, src = 0x11) to 12),
            "0x11, the width centred" to (shrinkSeg(src = 0x11, anchor = 4) to 12),
            "0x11, the width right" to (shrinkSeg(src = 0x11, anchor = 8) to 0),
            "0x11, the height bottom" to (shrinkSeg(w0 = 0, h0 = 32, h1 = 0, src = 0x11, anchor = 2) to 0),
            "0x11, the height centred" to (shrinkSeg(w0 = 0, h0 = 32, h1 = 0, src = 0x11, anchor = 1) to 12),
            "dxL 63" to (shrinkSeg(src = 0x11, dxL = 63) to 0), "dxL 64" to (shrinkSeg(src = 0x11, dxL = 64) to 12),
            "dxL without 0x11" to (shrinkSeg(src = 0x10, dxL = 2) to 12))
        for ((what, c) in cases) assertEquals(c.second, why(sh(c.first)), what)
        val pl = { dxR: Int -> prog2(OWN, trackPL(AREA, AREA.translate(4, 0), BD_NONE, shrinkSeg(src = 0x11, dxL = 2, dxR = dxR))) }
        assertEquals(0, why(pl(0)), "per-lens, dxR 0")
        assertEquals(12, why(pl(1)), "per-lens, dxR 1")
    }

    /** §12.5 the carry: at instance step 0 the size is the segment's own at j = 0 (w0), so step 1 maps from a base at w0. */
    @Test
    fun theCarryStartsFromTheSegmentsOwnSize_12_5() {
        val pic = { x: Int, _: Int -> 1 + x % 14 }
        fun step1(opt: Int): List<Int> {
            val r = Rig(F15, pic)
            r.write(PROG4, prog2(OWN, track(AREA, BD_NONE, shrinkSeg(w0 = 32, w1 = 0, opt = opt))))
            assertEquals(0, r.start()); r.step(1)
            return (100 until 164).map { r.px(it, 100) }
        }
        fun expect(wb: Int): List<Int> {
            val buf = ByteArray(STRIDE * 480).also { b -> for (x in 100 until 164) for (y in 100 until 132) EffectsSim.setNib(b, STRIDE, x, y, pic(x, y)) }
            EffectsSim.shrinkRows(buf, STRIDE, AREA, IntArray(32) { wb }, 32, IntArray(32) { 24 }, 32, 0, IntArray(16) { it },
                EffectsSim.Vacate.level(0), 0, true)
            return (100 until 164).map { EffectsSim.nib(buf, STRIDE, it, 100) }
        }
        assertNotEquals(expect(32), expect(64), "the fixture tells the carry from no carry")
        assertEquals(expect(32), step1(1), "with the carry")
        assertEquals(expect(64), step1(0), "without")
    }

    /** §12.5 the row profile: W_r = min(Wa, W + ((W·P(r) + 2048) >> 12)) — P 0 on row 0 keeps W (48 at step 1 of 64 → 0
     *  over 4), P 4095 on the last row reaches Wa. */
    @Test
    fun theRowProfileWidensEachRowByItsEntry_12_5() {
        val pic = { x: Int, _: Int -> 1 + x % 14 }
        val r = Rig(F15, pic)
        r.write(PROF4, profile(0, 4095)); r.write(PROG4, prog2(OWN, track(AREA, BD_NONE, shrinkSeg(opt = 2, aux0 = PROF4))))
        assertEquals(0, r.start()); r.step(1)
        assertTrue(r.px(147, 100) != 0, "row 0: column 47 kept"); assertEquals(0, r.px(148, 100), "row 0: W_0 = 48")
        assertEquals((100 until 164).map { pic(it, 0) }, (100 until 164).map { r.px(it, 131) }, "row 31: W_31 = Wa, every column at its place")
    }

    /** §12.5 the quiver: with 0x11, J = dxL at a step inside the segment where E[j] = E[j − 1] and the run c ending there is
     *  odd, else 0. E = 0, 1000, 1000, 1000, 4096: J 0 at step 1, dxL at 2, 0 at 3 (c = 2). W 48 at steps 1–3, anchor
     *  left: the vacated X shows the shadow's X − (48 + J), outside the area 0. */
    @Test
    fun theQuiverShakesTheEdgeOnOddFlatSteps_12_5() {
        val pic = { x: Int, _: Int -> 1 + x % 14 }
        val r = Rig(F15, pic)
        r.write(TAB4, table(1000, 1000, 1000, 4096))
        r.write(PROG4, prog2(OWN, track(AREA, BD_NONE, shrinkSeg(src = 0x11, dxL = 2, ease = 2, table = TAB4))))
        assertEquals(0, r.start())
        val seen = (1..3).map { k -> r.step(k); listOf(148, 149, 150).map { r.px(it, 110) } }
        assertEquals(listOf(listOf(3, 4, 5), listOf(0, 0, 3), listOf(3, 4, 5)), seen)
    }

    /** §12.5 0x11 attached: the vacated pixel shows the shadow displaced away from the anchor by W(k) + J (left X − A,
     *  right X + A); a source outside the area reads 0. */
    @Test
    fun theAttachedVacateRidesTheKeptEdge_12_5() {
        val area = Rect(0, 0, 8, 1)
        val shadow = ByteArray(STRIDE).also { b -> for (x in 0 until 8) EffectsSim.setNib(b, STRIDE, x, 0, x + 1) }
        fun run(anchor: Int, j: Int): List<Int> {
            val buf = ByteArray(STRIDE).also { b -> for (x in 0 until 8) EffectsSim.setNib(b, STRIDE, x, 0, 5) }
            EffectsSim.shrinkRows(buf, STRIDE, area, intArrayOf(8), 1, intArrayOf(4), 1, anchor, IntArray(16) { it },
                EffectsSim.Vacate(0x11, 0, 0, shadow, STRIDE, area), j, true)
            return (0 until 8).map { EffectsSim.nib(buf, STRIDE, it, 0) }
        }
        assertEquals(listOf(5, 5, 5, 5, 1, 2, 3, 4), run(0, 0)); assertEquals(listOf(5, 5, 5, 5, 0, 0, 1, 2), run(0, 2))
        assertEquals(listOf(5, 6, 7, 8, 5, 5, 5, 5), run(8, 0)); assertEquals(listOf(7, 8, 0, 0, 5, 5, 5, 5), run(8, 2))
    }

    // -------------------------------------------------------------------------------------- §12.8 the waiting track
    /** §12.8: a later track meeting a moving in-place track is taken when its leading WAITs sum to ≥ s_e (the in-place
     *  track's leading WAITs + its segment's steps); C4 refuses it (12); over a still in-place track no WAIT is needed. */
    @Test
    fun aLaterTrackThatWaitsOutTheMoveIsTaken_12_8() {
        fun p(ip: List<ByteArray>, later: List<ByteArray>) =
            prog2(OWN, track(AREA, BD_NONE, *ip.toTypedArray()), track(AREA, 5, *later.toTypedArray()))
        val sh = listOf(shrinkSeg())
        val fill = seg2(FILL, 2, kind = 12)
        assertEquals(0, why(p(sh, listOf(seg2(WAIT, 4), fill)), f15 = false), "WAIT 4 = s_e")
        assertEquals(12, why(p(sh, listOf(seg2(WAIT, 3), fill)), f15 = false), "WAIT 3 < s_e")
        assertEquals(12, why(p(sh, listOf(seg2(WAIT, 4), fill)), f14 = false), "C4")
        val waited = listOf(seg2(WAIT, 2), shrinkSeg())
        assertEquals(0, why(p(waited, listOf(seg2(WAIT, 6), fill))), "s_e 6")
        assertEquals(0, why(p(waited, listOf(seg2(WAIT, 3), seg2(WAIT, 3), fill))), "s_e 6 over two WAITs")
        assertEquals(12, why(p(waited, listOf(seg2(WAIT, 5), fill))), "5 < s_e 6")
        assertEquals(0, why(p(listOf(flowSeg(w0 = 0, w1 = 0)), listOf(fill))), "FLOW f1 = f0 moves nothing")
        assertEquals(12, why(p(listOf(flowSeg()), listOf(fill))), "a moving FLOW")
        assertEquals(0, why(p(listOf(flowSeg()), listOf(seg2(WAIT, 4), fill))), "a moving FLOW waited out")
    }

    /** §12.8: "for the none-backdrop rule a waiting track does not paint its whole area" — a none track inside a waiting
     *  track's area only is 2 on bit 14; the same with the middle track off the in-place track's box is taken; on C4 the
     *  waiting track itself is the later-track rule's 12. */
    @Test
    fun aWaitingTrackDoesNotPaintItsWholeAreaForTheNoneRule_12_8() {
        fun p(mid: Rect) = prog2(OWN, track(AREA, BD_NONE, shrinkSeg()), track(mid, 5, seg2(WAIT, 4), seg2(FILL, 2, kind = 12)),
            track(Rect(180, 100, 16, 16), BD_NONE, seg2(FILL, 2, kind = 9)))
        assertEquals(2, why(p(Rect(100, 100, 128, 32)), f15 = false))
        assertEquals(12, why(p(Rect(100, 100, 128, 32)), f14 = false))
        assertEquals(0, why(p(Rect(164, 100, 64, 32)), f15 = false))
    }

    /** §7.2's none-backdrop rule binds "a track whose backdrop is none" (l. 2022); §12.8's "a waiting track does not paint
     *  its whole area" only stops a waiting track serving as the track another lies inside (review AK1a-V1 a, finding 1):
     *  a waiting track with a level backdrop that meets the moving in-place track without lying inside it is taken —
     *  the model and the DSL alike; the same track with backdrop none is the rule's subject (2). */
    @Test
    fun aWaitingTrackWithALevelBackdropNeedNotLieInsideAnother_12_8() {
        val out = Rect(140, 100, 64, 32)                     // meets AREA (x 100..163) and leaves it
        fun p(bd: Int) = prog2(OWN, track(AREA, BD_NONE, shrinkSeg()), track(out, bd, seg2(WAIT, 4), seg2(FILL, 2, kind = 12)))
        assertEquals(0, why(p(5), f15 = false), "a level backdrop: not the rule's subject")
        assertEquals(2, why(p(BD_NONE), f15 = false), "backdrop none: the subject, inside no track that paints its whole area")
        val prog = Motion.program2(PROG4, FX, own = true) {
            track(AREA, Backdrop.None) { shrink(4, w0 = 64, w1 = 0) }
            track(out, Backdrop.Level(5)) { wait(4); fill(12, 2) } }
        Motion.play(prog, 0, 34, 1, 0, IntArray(4))
        assertEquals(0, reason(model(f15 = false).validate(records(prog), PROG4, IntArray(4), MotionSim.Op.PLAY, armed = true)), "the DSL's bytes")
        assertFailsWith<LintError>("the DSL: backdrop none outside track 0") { Motion.program2(PROG4, FX, own = true) {
            track(AREA, Backdrop.None) { shrink(4, w0 = 64, w1 = 0) }
            track(out, Backdrop.None) { wait(4); fill(12, 2) } } }
    }

    /** §12.8 through [Motion.endOnModel]: the DSL takes a waiting track as a bit-14 build does (D50 item 8), so the model
     *  that draws a DSL program's END is that build's. A model without bit 14 refuses the program (12, §7.2: a later track
     *  meets the moving in-place track) and the END of a program the DSL built cannot be drawn (AK1aG: the random set of
     *  `Version2MotionTest` met one). Both backdrops of the waiting track; its END is the fill it paints after s_e. */
    @Test
    fun theEndOfAWaitingTrackIsDrawnOnTheBuildTheDslBuildsFor_12_8() {
        val inner = Rect(120, 104, 16, 8)                    // inside AREA, so the none backdrop lies inside track 0
        for (bd in listOf(Backdrop.Level(5), Backdrop.None)) {
            val prog = Motion.program2(PROG4, FX, own = true) {
                track(AREA, Backdrop.None) { shrink(4, w0 = 64, w1 = 0) }
                track(inner, bd) { wait(4); fill(12, 2) } }
            val base = ByteArray(STRIDE * 480) { 0x33 }
            val end = Motion.endOnModel(prog, IntArray(4), records(prog), base, base.copyOf(), left = true)
            for (y in inner.y until inner.bottom) for (x in inner.x until inner.right)
                assertEquals(12, EffectsSim.nib(end, STRIDE, x, y), "backdrop ${bd.code}: the waiting track's fill at ($x, $y)")
            assertEquals(0, EffectsSim.nib(end, STRIDE, 100, 100), "backdrop ${bd.code}: track 0 vacated at level 0")
        }
    }

    /** §12.8: a waiting track paints nothing — no backdrop, no segment state — at steps 1 .. s_e, then as §5.4. */
    @Test
    fun aWaitingTrackPaintsNothingThroughSe_12_8() {
        val r = Rig(F14)
        r.write(PROG4, prog2(OWN, track(AREA, BD_NONE, shrinkSeg()), track(AREA, 9, seg2(WAIT, 4), seg2(FILL, 2, kind = 12))))
        assertEquals(0, r.start())
        val seen = (1..6).map { k -> r.step(k); r.px(100, 110) to r.px(163, 110) }
        assertEquals(listOf(3 to 0, 3 to 0, 3 to 0, 0 to 0, 12 to 12, 12 to 12), seen)
    }

    // --------------------------------------------------------------------------------------------- §12.9 the budget
    /** §12.9: FLOW 3·A + 64·NL (V: (Wa + 1) >> 1, H: Ha); SHRINK 64·Ha more with a profile — the model, the DSL and the
     *  formula (1,024 a track and the backdrop's A, §7.12) alike. */
    @Test
    fun theBudgetTermsAgreeAcrossTheModelTheDslAndTheFormula_12_9() {
        val prof = Motion.Profile(PROF4, intArrayOf(0, 4095))
        val odd = Rect(100, 100, 63, 32)
        val cases = listOf(
            9216L to Motion.program2(PROG4, FX, own = true) { track(AREA, Backdrop.None) { flow(Motion.LAYER_OLD, 4, prof) } },
            11264L to Motion.program2(PROG4, FX, own = true) { track(AREA, Backdrop.Level(0)) { flow(Motion.LAYER_NEW, 4, prof, axis = Motion.AXIS_H) } },
            (1024L + 2016 + 3 * 2016 + 64 * 32) to Motion.program2(PROG4, FX, own = true) { track(odd, Backdrop.Level(0)) { flow(Motion.LAYER_NEW, 4, prof) } },
            29696L to Motion.program2(PROG4, FX, own = true) { track(AREA, Backdrop.None) { shrink(4, w0 = 64, w1 = 0, profile = prof) } })
        // §12.6: 3·A + 10·Wa·min(S + Tmax, Ha) + 64·(NL + ⌈NL / kw⌉ + 1), kw read as 1 when Tmax is 0
        fun burn(area: Rect, s: Int, tmax: Int, kw: Int) =
            Motion.program2(PROG4, FX, own = true) { track(area, Backdrop.None) { burn(4, prof, dy = 8, scorch = s, tongue = tmax, knot = kw) } }
        val burns = listOf(
            (1024L + 3 * 2048 + 10 * 64 * 20 + 64 * (32 + 4 + 1)) to burn(AREA, 8, 12, 8), (1024L + 3 * 2048 + 10 * 64 * 32 + 64 * (32 + 5 + 1)) to burn(AREA, 8, 40, 7),
            (1024L + 3 * 2048 + 64 * (32 + 32 + 1)) to burn(AREA, 0, 0, 0), (1024L + 3 * 2016 + 10 * 63 * 9 + 64 * (32 + 1 + 1)) to burn(odd, 0, 9, 200))
        for ((want, prog) in cases + burns) {
            val v = model().validate(records(prog), PROG4, IntArray(4), MotionSim.Op.PLAY, armed = true)
            assertTrue(v is MotionSim.Prog, "the model takes it ($v)")
            assertEquals(want, model().cost(v as MotionSim.Prog), "the model"); assertEquals(want, prog.cost(IntArray(4)), "the DSL")
        }
    }

    // ------------------------------------------------------------------------------------------------- the DSL
    /** D50 item 8: the DSL builds §12's pieces with no capability check (the token here is a C3 build's); the model with
     *  bits 14 and 15 takes each, without bit 14 refuses it (5 for FLOW and the squeeze's fields, 12 for 0x10). */
    @Test
    fun theDslBuildsTheNewPiecesWithoutACapabilityCheck_D50() {
        val prof = Motion.Profile(PROF4, intArrayOf(0, 2048, 4095))
        val ease = Motion.Ease.table(TAB4, intArrayOf(1000, 1000, 1000, 4096))
        val cases = listOf(
            5 to Motion.program2(PROG4, FX, own = true) { track(AREA, Backdrop.None) { flow(Motion.LAYER_OLD, 4, prof, vacate = Motion.VACATE_ATTACHED, ramp = 2) } },
            5 to Motion.program2(PROG4, FX, own = true) { track(AREA, Backdrop.Level(1)) { flow(Motion.LAYER_NEW, 4, prof, f0 = -4096, f1 = 4096, axis = Motion.AXIS_H) } },
            5 to Motion.program2(PROG4, FX, own = true) { track(AREA, Backdrop.None) { shrink(4, ease, w0 = 48, w1 = 0, carry = true, profile = prof, vacate = Motion.VACATE_ATTACHED, quiver = 3) } },
            12 to Motion.program2(PROG4, FX, own = true) {
                track(AREA, Backdrop.None) { shrink(4, w0 = 64, w1 = 0, vacate = Motion.VACATE_NEW, ramp = 4) }
                track(AREA, Backdrop.Level(3)) { wait(4); fill(12, 2) }
            },
            5 to Motion.program2(PROG4, FX, own = true) { track(AREA, Backdrop.None) { wait(2)
                burn(4, prof, dy = 300, y = 40, ease = ease, tongue = 40, knot = 8, scorch = 8, flicker = 2, density = 24, below = Motion.VACATE_NEW, ramp = 3, seed = 9, mixTag = true) } })
        for ((i, c) in cases.withIndex()) {
            val (without, prog) = c
            Motion.play(prog, 0, 34, 1, 0, IntArray(4))
            val cache = records(prog)
            val v = model().validate(cache, PROG4, IntArray(4), MotionSim.Op.PLAY, armed = true)
            assertTrue(v is MotionSim.Prog, "#$i: the model takes what the DSL built ($v)")
            assertEquals(prog.cost(IntArray(4)), model().cost(v as MotionSim.Prog), "#$i: the cost")
            assertEquals(without, reason(model(f14 = false).validate(cache, PROG4, IntArray(4), MotionSim.Op.PLAY, armed = true)), "#$i without bits 14 to 16")
        }
    }

    /** §12.6: BURN runs only in an OWN program. A SET, a fire and a COMMIT refuse every OWN program (§7.2, 5); the same segment
     *  in a program that is not OWN, over a level, is BURN's own context rule: 5 at every op. The walk's first read range holds
     *  the ragged edge without its padding — the DSL's and the model's alike. */
    @Test
    fun burnIsRefusedWhereAProgramIsBoundAndItsEdgeIsRead_12_6() {
        val prof = Motion.Profile(PROF4, intArrayOf(0, 2048, 4095, 7))
        val prog = Motion.program2(PROG4, FX, own = true) { track(AREA, Backdrop.None) { burn(4, prof, dy = 8) } }
        val c = records(prog)
        for (op in MotionSim.Op.entries) assertEquals(if (op.bound) 5 else 0, reason(model().validate(c, PROG4, IntArray(4), op, armed = true)), "$op")
        assertEquals(false, model().ownStructureOk(c, PROG4, armed = true), "a SET's own structure")
        val s = seg2(8, 4, dy = 8, h1 = PROF4, w0 = 0xB35F, w1 = 0x0100, aux0 = 0x0100, aux1 = 0x0100)
        assertContentEquals(prog2(OWN, track(AREA, BD_NONE, s)), prog.bytes, "the same segment")
        assertEquals(0, why(prog2(OWN, track(AREA, 0, s))), "OWN over a level")
        val plain = prog2(0, track(AREA, 0, s))
        assertEquals(MotionSim.Op.entries.map { it to 5 }, MotionSim.Op.entries.map { it to why(plain, op = it) }, "not OWN, every op")
        assertEquals(false, model().ownStructureOk(cache(plain, PROF4 to profile(4095)), PROG4, armed = true), "not OWN, a SET's own structure")
        val v = model().validate(c, PROG4, IntArray(4), MotionSim.Op.PLAY, armed = true) as MotionSim.Prog
        assertEquals(MotionSim.Span(PROG4 * 4, PROF4 * 4 + 10), v.first, "the model's first read range")
        assertEquals(PROG4 * 4 until PROF4 * 4 + 10, prog.firstRange(IntArray(4)), "the DSL's")
    }

    /** END on the model walks the build the DSL builds for (AK1aG's class): a BURN's last step, its below under the burnt height,
     *  the panel's own picture above the fire. */
    @Test
    fun theEndOfABurnIsDrawnOnTheBuildTheDslBuildsFor_12_6() {
        val prog = Motion.program2(PROG4, FX, own = true) { track(AREA, Backdrop.None) { burn(4, Motion.Profile(PROF4, intArrayOf(0)), dy = 10, tongue = 0, scorch = 2, scorchLvl = 6, below = 9) } }
        val base = ByteArray(STRIDE * 480) { 0x33 }
        val end = Motion.endOnModel(prog, IntArray(4), records(prog), base, base.copyOf(), left = true)
        assertEquals(List(8) { 9 } + listOf(6, 6) + List(22) { 3 }, (0 until 32).map { d -> EffectsSim.nib(end, STRIDE, 120, 131 - d) })
    }

    /** §12.6: every field of the DSL's BURN where the contract puts it — the DSL's record equals this file's own encoder's. */
    @Test
    fun theDslsBurnIsTheContractsBytes_12_6() {
        val built = Motion.program2(PROG4, FX, own = true) { track(AREA, Backdrop.None) {
            burn(5, Motion.Profile(PROF4, intArrayOf(4095)), dy = 0x123, ease = Motion.Ease.EaseOut, y = 0x45, tongue = 0x67, knot = 0x89, scorch = 0xAB, flicker = 0xCD, hot = 1, tip = 2,
                scorchLvl = 3, ember = 4, density = 0xEF, char = 5, below = Motion.VACATE_NEW, ramp = 4, seed = 0x6789, mixTag = true,
                prefs = listOf(Motion.Pref(2, Motion.Field.Y))) } }
        val want = seg2(8, 5, ease = 1, src = 0x410, y = 0x45, dy = 0x123, opt = 0x80, h0 = 0x6789, h1 = PROF4, w0 = 0x4321, w1 = 0x05EF, aux0 = 0x8967, aux1 = 0xCDAB)
        want[30] = (0x80 or (4 shl 2) or 2).toByte()                                  // §5.4's pref: field 4 (y) from P2
        assertContentEquals(prog2(OWN, track(AREA, BD_NONE, want)), built.bytes)
    }

    /** The DSL refuses at the build or the play what the walk refuses (§12.2–§12.6, §12.8). */
    @Test
    fun theDslRefusesWhatTheWalkRefuses_12() {
        val prof = Motion.Profile(PROF4, intArrayOf(4095))
        fun own(build: Motion.ProgramBuilder.() -> Unit) = Motion.program2(PROG4, FX, own = true, build = build)
        val cases: List<Pair<String, () -> MotionProgram>> = listOf(
            "FLOW kind 4 with a vacate" to { own { track(AREA, Backdrop.Level(0)) { flow(Motion.LAYER_NEW, 4, prof, vacate = Motion.VACATE_NEW) } } },
            "FLOW kind 0 axis H" to { own { track(AREA, Backdrop.None) { flow(Motion.LAYER_OLD, 4, prof, axis = Motion.AXIS_H) } } },
            "FLOW kind 0 f1 < f0" to { own { track(AREA, Backdrop.None) { flow(Motion.LAYER_OLD, 4, prof, f0 = 200, f1 = 100) } } },
            "FLOW axis V on an odd edge" to { own { track(Rect(101, 100, 64, 32), Backdrop.Level(0)) { flow(Motion.LAYER_NEW, 4, prof) } } },
            "FLOW ramp past n" to { own { track(AREA, Backdrop.None) { flow(Motion.LAYER_OLD, 4, prof, vacate = Motion.VACATE_NEW, ramp = 5) } } },
            "a profile of 129" to { Motion.Profile(PROF4, IntArray(129)); error("built") },
            "a profile entry 4096" to { Motion.Profile(PROF4, intArrayOf(4096)); error("built") },
            "SHRINK quiver 64" to { own { track(AREA, Backdrop.None) { shrink(4, w0 = 64, w1 = 0, vacate = Motion.VACATE_ATTACHED, quiver = 64) } } },
            "SHRINK quiver without 0x11" to { own { track(AREA, Backdrop.None) { shrink(4, w0 = 64, w1 = 0, vacate = Motion.VACATE_NEW, quiver = 2) } } },
            "SHRINK 0x11 both axes" to { own { track(AREA, Backdrop.None) { shrink(4, w0 = 64, w1 = 0, h0 = 32, h1 = 0, vacate = Motion.VACATE_ATTACHED) } } },
            "SHRINK a profile on the height" to { own { track(AREA, Backdrop.None) { shrink(4, h0 = 32, h1 = 0, profile = prof) } } },
            "SHRINK a level with a ramp" to { own { track(AREA, Backdrop.None) { shrink(4, w0 = 64, w1 = 0, vacate = 5, ramp = 1) } } },
            "PIECES 0x11" to { own { track(AREA, Backdrop.None) { pieces(Motion.LAYER_OLD, 4, dx = 8, vacate = Motion.VACATE_ATTACHED) } } },
            // §7.4: layer new's src must be 0 (12) — a ramp or a vacate there is refused, never dropped (review AK1a-V1 a, notes)
            "PIECES layer new with a ramp" to { own { track(AREA, Backdrop.Level(0)) { pieces(Motion.LAYER_NEW, 4, ramp = 2) } } },
            "PIECES layer new with a vacate" to { own { track(AREA, Backdrop.Level(0)) { pieces(Motion.LAYER_NEW, 4, vacate = Motion.VACATE_NEW) } } },
            // §12.6, §12.9: BURN's context and ease (5), the none rule (2), its values (12)
            "BURN not OWN" to { Motion.program2(PROG4, FX) { track(AREA, Backdrop.Level(0)) { burn(4, prof, dy = 8) } } },
            "BURN, a falling ease" to { own { track(AREA, Backdrop.Level(0)) { burn(4, prof, dy = 8, ease = Motion.Ease.table(TAB4, intArrayOf(3000, 2000, 3000, 4096))) } } },
            "two BURNs over none" to { own { track(AREA, Backdrop.None) { burn(4, prof, dy = 8); burn(4, prof, dy = 8, y = 8) } } },
            "BURN y −1" to { own { track(AREA, Backdrop.None) { burn(4, prof, dy = 8, y = -1) } } },
            "BURN dy −1" to { own { track(AREA, Backdrop.None) { burn(4, prof, dy = -1) } } },
            "BURN kw 0 with tongues" to { own { track(AREA, Backdrop.None) { burn(4, prof, dy = 8, tongue = 1, knot = 0) } } },
            "BURN fl 0" to { own { track(AREA, Backdrop.None) { burn(4, prof, dy = 8, flicker = 0) } } },
            "BURN on an odd left edge" to { own { track(Rect(101, 100, 64, 32), Backdrop.None) { burn(4, prof, dy = 8) } } },
            "BURN on an odd left edge on RIGHT alone" to { own { track(AREA, Rect(107, 100, 64, 32), Backdrop.None) { burn(4, prof, dy = 8) } } },
            "BURN 0x11" to { own { track(AREA, Backdrop.None) { burn(4, prof, dy = 8, below = Motion.VACATE_ATTACHED) } } },
            "BURN ramp past n" to { own { track(AREA, Backdrop.None) { burn(4, prof, dy = 8, below = Motion.VACATE_NEW, ramp = 5) } } },
            "BURN, a level 16" to { own { track(AREA, Backdrop.None) { burn(4, prof, dy = 8, hot = 16) } } },
            "BURN, a tongue of 256" to { own { track(AREA, Backdrop.None) { burn(4, prof, dy = 8, tongue = 256) } } },
            "BURN, a seed of 65,536" to { own { track(AREA, Backdrop.None) { burn(4, prof, dy = 8, seed = 0x10000) } } },
            "BURN, a parameter on aux0 (Tmax and kw)" to { own { track(AREA, Backdrop.None) { burn(4, prof, dy = 8, prefs = listOf(Motion.Pref(0, Motion.Field.AUX0))) } } },
            "a later track short of s_e" to { own {
                track(AREA, Backdrop.None) { shrink(4, w0 = 64, w1 = 0) }
                track(AREA, Backdrop.Level(3)) { wait(3); fill(12, 2) } } })
        for ((what, build) in cases) assertFailsWith<LintError>(what) { Motion.play(build(), 0, 34, 1, 0, IntArray(4)) }
        // BURN's y and dy by parameters are read at the PLAY, not at the build
        val byParams = own { track(AREA, Backdrop.None) { burn(4, prof, dy = 8, y = 4, prefs = listOf(Motion.Pref(0, Motion.Field.DY), Motion.Pref(1, Motion.Field.Y))) } }
        Motion.play(byParams, 0, 34, 1, 0, intArrayOf(8, 0, 0, 0))
        for (p in listOf(intArrayOf(8, -1, 0, 0), intArrayOf(-1, 4, 0, 0))) assertFailsWith<LintError>("BURN's dy, y ${p.toList()}") { Motion.play(byParams, 0, 34, 1, 0, p) }
    }

    // ------------------------------------------------------------------------------- the fixture and the encoder
    private class Rig(features: Int, pic: (Int, Int) -> Int = { _, _ -> 3 }) {
        val arm = Arm.RIGHT
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features; it.clockIsOsTick = true }
        var now = 1000L
        fun msg(m: ByteArray) = sim.conformanceMessage(arm, m, now)
        fun write(off4: Int, b: ByteArray) = assertTrue(msg(byteArrayOf(19) + u16(off4) + u16(pad(b).size) + pad(b)), "mode 19 at $off4")
        /** The PLAY at 5000 ms, period 20: 0 taken, else the refusal's reason. Step k is drawn at 5000 + (k − 1)·20. */
        fun start(): Int { now = 5000; return if (msg(play(0, 20, PROG4, 1))) 0 else sim.refusalRecord(arm)[1] }
        fun step(k: Int) { now = 5000L + (k - 1) * 20; sim.conformanceWake(arm, now) }
        fun px(x: Int, y: Int) = EffectsSim.nib(sim.panel(arm), STRIDE, x, y)
        init {
            sim.conformanceLease(arm, true, now)
            sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, ARMED, now)
            val kf = ByteArray(STRIDE * 480)
            for (y in 0 until 480) for (x in 0 until 640) EffectsSim.setNib(kf, STRIDE, x, y, pic(x, y))
            assertTrue(msg(CfwModes.keyframe(Zl.encodeCfw(kf))), "the keyframe")
        }
    }

    private companion object {
        const val C4 = 0x3DFF; const val F14 = 0x7DFF; const val F15 = 0xFDFF
        const val ARMED = 0x7C; const val STRIDE = 320; const val CACHE = 64 * 1024
        const val WAIT = 0; const val FILL = 1; const val SHRINK = 5; const val FLOW = 7
        const val OWN = 1; const val BD_NONE = 0xFF
        const val PROG4 = 16; const val PROF4 = 256; const val TAB4 = 400
        val AREA = Rect(100, 100, 64, 32)
        val FX = Motion.effects(DamageMsg.Caps(2, 0xdff), 0x7c)

        fun model(f14: Boolean = true, f15: Boolean = true) =
            MotionSim(scaled = { true }, effects = { true }, rows = { true }, flow = { f14 }, squeeze = { f14 && f15 }, burn = { f14 })
        fun reason(v: Any) = if (v is MotionSim.Prog) 0 else -(v as Int)
        fun cache(prog: ByteArray, vararg recs: Pair<Int, ByteArray>) =
            ByteArray(CACHE).also { c -> prog.copyInto(c, PROG4 * 4); for ((o4, b) in recs) b.copyInto(c, o4 * 4) }
        fun records(prog: MotionProgram) = ByteArray(CACHE).also { c -> for ((o4, b) in prog.records) b.copyInto(c, o4 * 4) }
        /** The model's answer (0 taken, else the reason) for [prog] at PROG4 with a profile at PROF4 and a table at TAB4. */
        fun why(prog: ByteArray, f14: Boolean = true, f15: Boolean = true, op: MotionSim.Op = MotionSim.Op.PLAY,
                prof: ByteArray = profile(4095), tab: ByteArray = table(1000, 1000, 1000, 4096)) =
            reason(model(f14, f15).validate(cache(prog, PROF4 to prof, TAB4 to tab), PROG4, IntArray(4), op, armed = true))

        fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        fun pad(b: ByteArray) = b.copyOf((b.size + 3) and 3.inv())
        /** §12.3: `n u8 · 0 u8 · P[n] u16`, padded to 4. */
        fun profile(vararg p: Int, n: Int = p.size, reserved: Int = 0) =
            pad(byteArrayOf(n.toByte(), reserved.toByte()) + p.fold(ByteArray(0)) { a, v -> a + u16(v) })
        /** §5.4's ease table: `n u8 · 0 u8 · E[1..n] s16`. */
        fun table(vararg e: Int) = pad(byteArrayOf(e.size.toByte(), 0) + e.fold(ByteArray(0)) { a, v -> a + u16(v) })
        /** §7.2's 40 bytes: §5.4's 32, then w0 · w1 · aux0 · aux1. */
        fun seg2(verb: Int, steps: Int, ease: Int = 0, kind: Int = 0, src: Int = 0, xL: Int = 0, xR: Int = 0, y: Int = 0,
                 dxL: Int = 0, dxR: Int = 0, dy: Int = 0, lvl0: Int = 0, lvl1: Int = 0, opt: Int = 0, table: Int = 0,
                 h0: Int = 0, h1: Int = 0, anchor: Int = 0, w0: Int = 0, w1: Int = 0, aux0: Int = 0, aux1: Int = 0): ByteArray =
            byteArrayOf(verb.toByte(), steps.toByte(), ease.toByte(), kind.toByte()) + u16(src) + u16(xL) + u16(xR) + u16(y) +
                u16(dxL) + u16(dxR) + u16(dy) + byteArrayOf(lvl0.toByte(), lvl1.toByte(), opt.toByte(), 0) + u16(table) +
                u16(h0) + u16(h1) + byteArrayOf(anchor.toByte(), 0, 0, 0) + u16(w0) + u16(w1) + u16(aux0) + u16(aux1)
        /** §12.4 FLOW: h1 the profile, w0/w1 f0/f1 (s16), aux0 bit 0 the axis. */
        fun flowSeg(kind: Int = 0, n: Int = 4, h1: Int = PROF4, w0: Int = 0, w1: Int = 4096, aux0: Int = 0, src: Int = 0,
                    ease: Int = 0, table: Int = 0, lvl1: Int = 15, opt: Int = 0, xL: Int = 0, y: Int = 0, dxL: Int = 0,
                    dy: Int = 0, h0: Int = 0, aux1: Int = 0) =
            seg2(FLOW, n, ease, kind, src, xL = xL, y = y, dxL = dxL, dy = dy, lvl0 = 15, lvl1 = lvl1, opt = opt, table = table,
                h0 = h0, h1 = h1, w0 = w0 and 0xFFFF, w1 = w1 and 0xFFFF, aux0 = aux0, aux1 = aux1)
        /** §7.5 SHRINK (64 → 0 wide over 4 steps by default, anchor left) with §12.5's opt, aux0 and dxL. */
        fun shrinkSeg(n: Int = 4, w0: Int = 64, w1: Int = 0, h0: Int = 0, h1: Int = 0, anchor: Int = 0, src: Int = 0, opt: Int = 0,
                      aux0: Int = 0, dxL: Int = 0, dxR: Int = 0, ease: Int = 0, table: Int = 0) =
            seg2(SHRINK, n, ease, 0, src, dxL = dxL, dxR = dxR, lvl0 = 15, lvl1 = 15, opt = opt, table = table, h0 = h0, h1 = h1,
                anchor = anchor, w0 = w0, w1 = w1, aux0 = aux0)
        fun rect(r: Rect) = u16(r.x) + u16(r.y) + u16(r.w) + u16(r.h)
        fun track(area: Rect, backdrop: Int, vararg segs: ByteArray) =
            byteArrayOf(segs.size.toByte(), backdrop.toByte(), 0, 0) + rect(area) + segs.fold(ByteArray(0)) { a, s -> a + s }
        fun trackPL(left: Rect, right: Rect, backdrop: Int, vararg segs: ByteArray) =
            byteArrayOf(segs.size.toByte(), backdrop.toByte(), 1, 0) + rect(left) + rect(right) + segs.fold(ByteArray(0)) { a, s -> a + s }
        fun prog2(flags: Int, vararg tracks: ByteArray): ByteArray {
            val body = tracks.fold(ByteArray(0)) { a, t -> a + t }
            return byteArrayOf(2, tracks.size.toByte()) + u16(8 + body.size) + byteArrayOf(flags.toByte(), 0, 0, 0) + body
        }
        fun play(slot: Int, period: Int, prog4: Int, tag: Int) =
            byteArrayOf(26, 0, slot.toByte(), period.toByte()) + u16(prog4) + u16(tag) + u16(0) + ByteArray(8)
    }
}
