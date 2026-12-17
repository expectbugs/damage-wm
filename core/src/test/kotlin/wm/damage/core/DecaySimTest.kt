package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Zl
import wm.damage.core.sim.EffectsSim
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg

/**
 * `FIRMWARE.md` §14.2, §14.3 and §14.8: the backdrop decay (0x22, DamageCaps bit 20) through the simulator, each rule written
 * from the contract's TEXT — the bit (§14.9), the walk's refusals (5), the whole-area rule, the pass's D per pixel at odd
 * edges on a step the engine's refresh draws, the level-0 fill at step T and on a step a present that copied the shadow
 * draws, two wake schedules equal at T, END and its CRC equal to a level-0 backdrop's, a RETARGET taken, and the 3·A term.
 * The PLAY's own present draws step 1 on the direct path; each later step is drawn here by the lens's engine hook over a
 * picture the test holds ([Rig.refresh]). It names no product call of the decay's, so it compiles on a tree without it.
 * The DSL's side is [DecayDslTest]'s; the SET, the fire, COMMIT and DISCARD are the vectors' (`v7-decay`, `v7-decay-fold`).
 */
class DecaySimTest {

    /** §14.9: 0x22 is 5 without bit 20, whatever else the build has; taken with it (bit 20 sits on EFFECTS alone). */
    @Test
    fun theBitGatesTheDecay_14_9() {
        for ((features, want) in listOf(0xDFF to 5, 0x3DFF to 5, 0xFDFF to 5, 0x1FDFF to 5, 0x3FDFF to 5, 0x103DFF to 0, 0x11FDFF to 0))
            assertEquals(want, why(decaying(), features), "features 0x${features.toString(16)}")
    }

    /** §14.8's walk (5): 0x22 in a version-1 record; f = 0; another backdrop with a reserved byte; 0x22 in an OWN program.
     *  §14.2: a track with 0x22 paints its whole area, so a `none` track inside it is taken; f 1..15 with any s is taken. */
    @Test
    fun theDecaysChecksAtTheWalk_14_8() {
        val v1 = byteArrayOf(1, 1) + u16(4 + 4 + 8 + 32) + byteArrayOf(1, BD_DECAY.toByte(), 0, 0xA1.toByte()) + rect(AREA) + seg2(0, 4).copyOf(32)
        val cases = listOf("a version-1 record" to (v1 to 5), "f 0, s 1" to (decaying(fs = 0x01) to 5), "f 0, s 0" to (decaying(fs = 0) to 5),
            "a level with a reserved byte" to (prog2(0, track(AREA, 3, seg2(0, 4), res = 0xA1)) to 5),
            "in an OWN program" to (decaying(flags = OWN) to 5),
            "f 1, s 15" to (decaying(fs = 0x1F) to 0), "f 15, s 0" to (decaying(fs = 0xF0) to 0),
            "a none track inside it" to (prog2(0, track(AREA, BD_DECAY, seg2(0, 4), res = 0xA1), track(INNER, BD_NONE, seg2(1, 4, kind = 9))) to 0),
            "a none track not inside it" to (prog2(0, track(AREA, BD_DECAY, seg2(0, 4), res = 0xA1), track(Rect(90, 100, 20, 2), BD_NONE, seg2(1, 4, kind = 9))) to 2))
        for ((what, c) in cases) assertEquals(c.second, why(c.first), what)
    }

    /** §14.2 at k < T on the preserve path: each pixel of the area becomes D(v) of what the panel held, D(v) = max(0, ⌊v·f/16⌋ −
     *  s), the odd left edge and the even right edge by nibble, nothing outside the area touched; a later `none` track's
     *  FILL lands over it as over a level; at k = T a level-0 fill. (f, s) = (10, 1), (15, 0), (1, 15). */
    @Test
    fun eachRefreshStepDimsTheAreaThroughD_14_2() {
        for (fs in listOf(0xA1, 0xF0, 0x1F)) {
            val f = fs shr 4; val s = fs and 15
            val d = IntArray(16) { v -> maxOf(0, v * f / 16 - s) }
            val r = Rig(DECAYS); r.write(PROG4, layered(fs)); assertEquals(0, r.start(), "taken")
            val fb = picture(); var want = picture()
            for (k in 2..T) {
                r.refresh(fb, k)
                want = want.copyOf().also { w -> for (y in AREA.y until AREA.bottom) for (x in AREA.x until AREA.right)
                    EffectsSim.setNib(w, STRIDE, x, y, if (inner(x, y)) 9 else if (k == T) 0 else d[EffectsSim.nib(want, STRIDE, x, y)]) }
                for (y in AREA.y - 1..AREA.bottom) for (x in AREA.x - 2..AREA.right + 1)
                    assertEquals(EffectsSim.nib(want, STRIDE, x, y), EffectsSim.nib(fb, STRIDE, x, y), "fs 0x${fs.toString(16)}, step $k, ($x, $y)")
            }
        }
    }

    /** §14.2: a step drawn by a present that copied the shadow first (the direct path) is a level-0 fill there — no trail. */
    @Test
    fun aDirectPathStepIsALevel0Fill_14_2() {
        val r = Rig(DECAYS); r.write(PROG4, layered(0xA1)); assertEquals(0, r.start(), "taken")
        val fb = picture()
        r.refresh(fb, 3, preserve = false)
        for (y in AREA.y until AREA.bottom) for (x in AREA.x until AREA.right)
            assertEquals(if (inner(x, y)) 9 else 0, EffectsSim.nib(fb, STRIDE, x, y), "($x, $y)")
        assertEquals(EffectsSim.nib(picture(), STRIDE, AREA.x - 1, AREA.y), EffectsSim.nib(fb, STRIDE, AREA.x - 1, AREA.y), "outside")
    }

    /** §14.3: one program on two wake schedules — every step, and steps 3 and T alone — differs before T (fewer dimmings) by at
     *  most D(15), and is equal at T; END (the shadow after the PLAY) and its CRC equal the same program's with a level-0
     *  backdrop. */
    @Test
    fun twoSchedulesAreEqualAtTAndEndIsTheLevel0Programs_14_3() {
        val a = Rig(DECAYS).also { it.write(PROG4, layered(0xA1)); assertEquals(0, it.start()) }
        val b = Rig(DECAYS).also { it.write(PROG4, layered(0xA1)); assertEquals(0, it.start()) }
        val fa = picture(); val fbb = picture()
        for (k in 2..3) a.refresh(fa, k)
        b.refresh(fbb, 3)
        assertNotEquals(fa.toList(), fbb.toList(), "step 3: two dimmings against one")
        for (y in AREA.y until AREA.bottom) for (x in AREA.x until AREA.right)
            assertTrue(Math.abs(EffectsSim.nib(fa, STRIDE, x, y) - EffectsSim.nib(fbb, STRIDE, x, y)) <= 8, "D(15) = 8 bounds ($x, $y)")
        for (k in 4..T) a.refresh(fa, k)
        b.refresh(fbb, T)
        assertEquals(fa.toList(), fbb.toList(), "equal at T")
        val l0 = Rig(DECAYS).also { it.write(PROG4, prog2(0, track(AREA, 0, seg2(0, T)), track(INNER, BD_NONE, seg2(1, T, kind = 9)))); assertEquals(0, it.start()) }
        assertEquals(l0.sim.shadowCrc32(l0.arm), a.sim.shadowCrc32(a.arm), "END: the shadow after the PLAY")
        assertEquals(l0.sim.motionForTest(l0.arm).slots[0]!!.endCrc, a.sim.motionForTest(a.arm).slots[0]!!.endCrc, "END's CRC")
        val fl = picture(); l0.refresh(fl, T)
        assertEquals(fl.toList(), fa.toList(), "step T is the level-0 program's")
    }

    /** §14.8: a RETARGET of a DRAW-only program with 0x22 is taken; its END stays the level-0 picture under the record. */
    @Test
    fun aRetargetOfADrawOnlyDecayProgramIsTaken_14_8() {
        val r = Rig(DECAYS)
        r.write(REC4, byteArrayOf(4, 0, 2, 0, 0x8C.toByte()))
        r.write(PROG4, prog2(0, track(AREA, BD_DECAY, seg2(2, T, src = REC4, xL = 110, y = 101, dxL = 40, lvl0 = 15, lvl1 = 15), res = 0xA1)))
        assertEquals(0, r.start(), "taken")
        r.now = 5030
        assertTrue(r.msg(CfwModes.motionRetarget(0, IntArray(4))), "RETARGET taken")
        val m = r.sim.motionForTest(r.arm)
        assertEquals(1, m.slots[0]!!.ordinal, "the instance retargeted")
    }

    /** §14.8's budget: the decay's term is 3·A, against a level backdrop's A. */
    @Test
    fun theDecaysTermIs3A_14_8() {
        val m = Rig(DECAYS).sim.motionForTest(Arm.RIGHT)
        val a = AREA.w.toLong() * AREA.h
        val withDecay = m.validate(cacheWith(decaying()), PROG4, IntArray(4), armed = true) as wm.damage.core.sim.MotionSim.Prog
        val withLevel = m.validate(cacheWith(prog2(0, track(AREA, 0, seg2(0, T)))), PROG4, IntArray(4), armed = true) as wm.damage.core.sim.MotionSim.Prog
        assertEquals(2 * a, m.cost(withDecay) - m.cost(withLevel), "3·A − A")
    }

    // ------------------------------------------------------------------------------- the fixture and the encoder
    private class Rig(features: Int) {
        val arm = Arm.RIGHT
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features; it.clockIsOsTick = true }
        var now = 1000L
        fun msg(m: ByteArray) = sim.conformanceMessage(arm, m, now)
        fun write(off4: Int, b: ByteArray) = assertTrue(msg(byteArrayOf(19) + u16(off4) + u16(pad(b).size) + pad(b)), "mode 19 at $off4")
        /** The PLAY at 5000, period 20: 0 taken, else the refusal's reason. Step k is due at 5000 + (k − 1)·20. */
        fun start(): Int { now = 5000; return if (msg(CfwModes.motionPlay(0, 20, PROG4, TAG, 0, IntArray(4)))) 0 else sim.refusalRecord(arm)[1] }
        /** Step [k] drawn by this lens's engine hook over [fb] — the preserve path (the engine's refresh), or the direct path's
         *  hook call after a copy ([preserve] false). */
        fun refresh(fb: ByteArray, k: Int, preserve: Boolean = true) {
            sim.motionForTest(arm).hookPresent(fb, STRIDE, false, 5000L + (k - 1) * 20, true, 0L, preserve = preserve)
        }
        init {
            sim.conformanceLease(arm, true, now)
            sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, 0x7C, now)
            assertTrue(msg(CfwModes.keyframe(Zl.encodeCfw(picture()))), "the keyframe")
        }
    }

    private companion object {
        const val DECAYS = 0x11FDFF; const val TAG = 0x0322; const val T = 6
        const val OWN = 1; const val BD_NONE = 0xFF; const val BD_DECAY = 0x22; const val STRIDE = 320
        const val PROG4 = 16; const val REC4 = 300
        /** An odd left edge (101, a low nibble) and an even last pixel (162, a high nibble). */
        val AREA = Rect(101, 100, 62, 6)
        val INNER = Rect(120, 102, 9, 2)
        fun inner(x: Int, y: Int) = x >= INNER.x && x < INNER.right && y >= INNER.y && y < INNER.bottom

        /** Every level 0..15 across the area, the rows offset so each column sees several. */
        fun picture(): ByteArray = ByteArray(STRIDE * 480).also { b -> for (y in 0 until 480) for (x in 0 until 640) EffectsSim.setNib(b, STRIDE, x, y, (x + 3 * y) % 16) }
        fun decaying(fs: Int = 0xA1, flags: Int = 0) = prog2(flags, track(AREA, BD_DECAY, seg2(0, T), res = fs))
        /** The decay track (WAITs: it draws nothing but its backdrop) and a `none` track inside it filling level 9. */
        fun layered(fs: Int) = prog2(0, track(AREA, BD_DECAY, seg2(0, T), res = fs), track(INNER, BD_NONE, seg2(1, T, kind = 9)))
        fun cacheWith(prog: ByteArray) = ByteArray(65536).also { prog.copyInto(it, PROG4 * 4) }
        /** The simulator's answer to a PLAY of [prog] (0 taken, else the reason). */
        fun why(prog: ByteArray, features: Int = DECAYS): Int = Rig(features).run { write(PROG4, prog); start() }

        fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        fun pad(b: ByteArray) = b.copyOf((b.size + 3) and 3.inv())
        /** §7.2's 40 bytes: §5.4's 32, then w0 · w1 · aux0 · aux1. */
        fun seg2(verb: Int, steps: Int, kind: Int = 0, src: Int = 0, xL: Int = 0, y: Int = 0, dxL: Int = 0, lvl0: Int = 0, lvl1: Int = 0): ByteArray =
            byteArrayOf(verb.toByte(), steps.toByte(), 0, kind.toByte()) + u16(src) + u16(xL) + u16(0) + u16(y) +
                u16(dxL) + u16(0) + u16(0) + byteArrayOf(lvl0.toByte(), lvl1.toByte(), 0, 0) + ByteArray(10) + ByteArray(8)
        fun rect(r: Rect) = u16(r.x) + u16(r.y) + u16(r.w) + u16(r.h)
        fun track(area: Rect, backdrop: Int, vararg segs: ByteArray, res: Int = 0) =
            byteArrayOf(segs.size.toByte(), backdrop.toByte(), 0, res.toByte()) + rect(area) + segs.fold(ByteArray(0)) { a, s -> a + s }
        fun prog2(flags: Int, vararg tracks: ByteArray): ByteArray {
            val body = tracks.fold(ByteArray(0)) { a, t -> a + t }
            return byteArrayOf(2, tracks.size.toByte()) + u16(8 + body.size) + byteArrayOf(flags.toByte(), 0, 0, 0) + body
        }
    }
}
