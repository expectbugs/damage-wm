package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.motion.Motion
import wm.damage.core.motion.Motion.Backdrop
import wm.damage.core.motion.Motion.StepPath
import wm.damage.core.sim.EffectsSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.wire.DamageMsg

/**
 * The Motion DSL's backdrop decay (`FIRMWARE.md` §14.2, 0x22): the decay byte in the track header's fourth byte, the
 * refusals at the build (a version-1 program, an OWN program, f outside 1..15), the 3·A term against the model's, and
 * [Motion.stepOnModel]'s picture of a decay program — refused before T without a path, walked from the base on the engine's
 * refresh, a level-0 fill on the direct path, absolute at T; a program without a decay track draws as before. The DSL takes
 * the decay as a bit-20 build does (no refusal by capability: the phone's offer decides). The simulator's side is
 * [DecaySimTest]'s.
 */
class DecayDslTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xdff), 0x7c)

    /** §14.2: the track header is `segments · 0x22 · perLens · f << 4 | s`; every other backdrop writes the reserved 0. */
    @Test
    fun theDecayByteIsTheTrackHeadersFourth_14_2() {
        val p = decaying(Backdrop.Decay(10, 1))
        assertContentEquals(byteArrayOf(1, 0x22, 0, 0xA1.toByte()), p.bytes.copyOfRange(8, 12))
        assertContentEquals(byteArrayOf(1, 0, 0, 0), decaying(Backdrop.Level(0)).bytes.copyOfRange(8, 12))
        assertEquals(0xF0, Backdrop.Decay(15, 0).byte); assertEquals(0x1F, Backdrop.Decay(1, 15).byte)
    }

    /** §14.2, §14.8 at the build (5 on the glasses): f 0 or past 15, s past 15; a version-1 program; an OWN program. */
    @Test
    fun theDslRefusesWhatTheWalkRefuses_14_8() {
        for ((f, s) in listOf(0 to 1, 0 to 0, 16 to 0, 1 to 16, 1 to -1)) assertFailsWith<LintError>("f $f, s $s") { Backdrop.Decay(f, s) }
        assertFailsWith<LintError>("version 1") { Motion.program(PROG4) { track(AREA, Backdrop.Decay(10, 1)) { wait(4) } } }
        assertFailsWith<LintError>("OWN") { Motion.program2(PROG4, fx, own = true) { track(AREA, Backdrop.Decay(10, 1)) { wait(4) } } }
        // a version-2 bound or played program takes it, and a `none` track inside it (it paints its whole area)
        Motion.program2(PROG4, fx) { track(AREA, Backdrop.Decay(10, 1)) { wait(4) }; track(INNER, Backdrop.None) { fill(9, 4) } }
    }

    /** §14.8: the decay's term is 3·A; the DSL's C is the model's. */
    @Test
    fun theTermIs3AOnBothSides_14_8() {
        val d = decaying(Backdrop.Decay(10, 1)); val l = decaying(Backdrop.Level(0))
        assertEquals(2L * AREA.w * AREA.h, d.cost() - l.cost(), "3·A − A")
        val model = MotionSim(scaled = { true }, effects = { true }, decay = { true })
        val prog = model.validate(cacheOf(d), d.at, IntArray(4), armed = true) as MotionSim.Prog
        assertEquals(model.cost(prog), d.cost(), "the model's C")
    }

    /** §14.3 (ruled): a step k < T of a decay program needs a path; REFRESH walks steps 1..k from the base, each dimming the
     *  last (D^(k) outside the inner track); DIRECT is the level-0 program's step k; step T (and END) is the level-0
     *  program's with or without a path; a program without a decay track ignores the path. */
    @Test
    fun stepOnModelNamesAPathBeforeT_14_3() {
        val d = decaying(Backdrop.Decay(10, 1)); val l = decaying(Backdrop.Level(0))
        val base = picture(); val cache = ByteArray(1 shl 18)
        fun at(p: wm.damage.core.motion.MotionProgram, k: Int, path: StepPath? = null) = Motion.stepOnModel(p, IntArray(4), cache, base, base, true, k = k, path = path)
        assertFailsWith<LintError>("no path") { at(d, 3) }
        val dl = EffectsSim.decayLevels(0xA1)
        val got = at(d, 3, StepPath.REFRESH)
        for (y in AREA.y until AREA.bottom) for (x in AREA.x until AREA.right) {
            val want = if (x >= INNER.x && x < INNER.right && y >= INNER.y && y < INNER.bottom) 9 else dl[dl[dl[EffectsSim.nib(base, 320, x, y)]]]
            assertEquals(want, EffectsSim.nib(got, 320, x, y), "REFRESH step 3 at ($x, $y)")
        }
        assertContentEquals(at(l, 3), at(d, 3, StepPath.DIRECT), "DIRECT")
        for (path in listOf(null, StepPath.REFRESH, StepPath.DIRECT)) {
            assertContentEquals(at(l, T), at(d, T, path), "step T, $path")
            assertContentEquals(at(l, -1), at(d, -1, path), "END, $path")
            assertContentEquals(at(l, 3), at(l, 3, path), "no decay track, $path")
        }
    }

    /** §14.8: a RETARGET of a DRAW-only program with 0x22 is taken by the DSL (its shape rule does not name the backdrop). */
    @Test
    fun aRetargetOfADrawOnlyDecayProgramIsBuilt_14_8() {
        val rec = Motion.Source.Record(300, 4, 2, 5, byteArrayOf(4, 0, 2, 0, 0x8C.toByte()))
        val p = Motion.program2(PROG4, fx, records = listOf(rec)) { track(AREA, Backdrop.Decay(10, 1)) { draw(rec, 110, 101, dx = 40, n = T) } }
        Motion.retarget(p, 0, IntArray(4))
    }

    private fun decaying(b: Backdrop) = Motion.program2(PROG4, fx) { track(AREA, b) { wait(T) }; track(INNER, Backdrop.None) { fill(9, T) } }

    private companion object {
        const val PROG4 = 16; const val T = 6
        val AREA = Rect(101, 100, 62, 6)
        val INNER = Rect(120, 102, 9, 2)
        fun picture(): ByteArray = ByteArray(320 * 480).also { b -> for (y in 0 until 480) for (x in 0 until 640) EffectsSim.setNib(b, 320, x, y, (x + 3 * y) % 16) }
        fun cacheOf(p: wm.damage.core.motion.MotionProgram) = ByteArray(1 shl 18).also { c -> for ((o4, b) in p.records) b.copyInto(c, o4 * 4) }
    }
}
