package wm.damage.core

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.motion.Motion
import wm.damage.core.motion.Motion.Ease
import wm.damage.core.motion.Motion.Field
import wm.damage.core.motion.Motion.Pref
import wm.damage.core.motion.Motion.RowScale
import wm.damage.core.motion.MotionProgram
import wm.damage.core.sim.EffectsSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.wire.DamageMsg

/**
 * `FIRMWARE.md` §8.5's `scale` in the DSL (ROWS opt bit 0, DamageCaps bit 25): the segment's bytes, refused where the walk and
 * the values refuse and nowhere else, its cost equal to the model's (the third twin is `make_vectors.py`'s, pinned by
 * `v7-rows-scale-budget`), and drawn by [Motion.stepOnModel].
 */
class RowScaleDslTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0x61ffdff), 0x7c)
    private val area = Rect(100, 80, 300, 60)
    /** A record of one FILL a line, line q at level q + 1, and a table of it alone. */
    private fun table(pitch: Int, ring: Boolean = false) =
        Motion.RowTable(1900, pitch, listOf(Motion.RowRecord(2000, 0, 14, (0 until 14).map { Motion.FillItem(0, it, 30, 1, level = it + 1) })), ring = ring)
    private fun prog(tb: Motion.RowTable, scale: RowScale?, m: Int = 1, role: Int = 0, n: Int = 6, ease: Ease = Ease.Linear, first: Int = 0, box: Boolean = false, prefs: List<Pref> = emptyList(), area: Rect = this.area) =
        Motion.program2(1800, fx) { track(area, Motion.Backdrop.Level(0)) { rows(tb, m, first = first, n = n, role = role, ease = ease, x = 110, y = 90, box = box, scale = scale, prefs = prefs) } }
    private fun cache(p: MotionProgram) = ByteArray(16_384).also { c -> for ((o4, b) in p.records) b.copyInto(c, o4 * 4) }
    private val model get() = MotionSim(scaled = { true }, effects = { true }, rows = { true }, rowScale = { true })
    private fun answer(c: ByteArray, at: Int): Any = model.validate(c, at, IntArray(4), MotionSim.Op.PLAY, armed = true)

    /** §8.5's segment: opt bit 0, w0, w1 and the anchor byte (28), nothing else moved; without the option every one is 0. */
    @Test
    fun theSegmentsBytes_8_5() {
        val plain = prog(table(16), null).bytes; val with = prog(table(16), RowScale(3, 16, 2)).bytes
        assertEquals(20 + 40, plain.size)
        assertContentEquals(plain.also { it[20 + 20] = 1; it[20 + 28] = 2; it[20 + 32] = 3; it[20 + 34] = 16 }, with)
    }

    /** Each rule in the walk's own words: `EffectsSim`'s two functions decide for both. */
    @Test
    fun theDslRefusesInTheWalksWords_8_5() {
        fun refused(words: String?, code: Int, block: () -> Unit) {
            val e = assertFailsWith<LintError>(words) { block() }.message!!
            assertTrue(words!! in e && "§8.5" in e && "$code)" in e, "'$e' says '$words' and $code")
        }
        val tb = table(16)
        refused(EffectsSim.scaleFieldsWhy(1, 1, 0, 0, 16), 5) { prog(tb, RowScale(0, 16, 0), role = 1) }
        refused(EffectsSim.scaleFieldsWhy(2, 0, 0, 0, 16), 5) { prog(tb, RowScale(0, 16, 0), m = 2) }
        refused(EffectsSim.scaleFieldsWhy(1, 0, 3, 0, 16), 5) { prog(tb, RowScale(0, 16, 3)) }
        refused(EffectsSim.scaleFieldsWhy(1, 0, 0, 0, 0), 5) { prog(tb, RowScale(0, 0, 0)) }
        val linear = IntArray(7) { 4096 * it / 6 }; val over = Ease.Table(500, intArrayOf(2000, 4300, 4096))
        refused(EffectsSim.scaleRangeWhy(16, 0, 17, linear), 12) { prog(tb, RowScale(0, 17, 0)) }
        refused(EffectsSim.scaleRangeWhy(16, 0, 16, intArrayOf(0, 2000, 4300, 4096)), 12) { prog(tb, RowScale(0, 16, 0), n = 3, ease = over) }
        refused(EffectsSim.scaleRangeWhy(0, 0, 1, linear), 12) { prog(table(0), RowScale(0, 1, 0)) }
        refused(EffectsSim.scaleRangeWhy(16, -1, 16, linear), 12) { prog(tb, RowScale(-1, 16, 0)) }
        refused(EffectsSim.scaleRangeWhy(16, 0, 17, linear), 12) { prog(tb, RowScale(0, 17, 0), first = 4) }        // a row that names nothing
        for (f in listOf(Field.W0, Field.W1)) assertFailsWith<LintError>("a parameter on $f") { prog(tb, RowScale(0, 16, 0), prefs = listOf(Pref(0, f))) }
        assertFailsWith<LintError>("box") { prog(tb, RowScale(0, 16, 0), role = 1, box = true) }
    }

    /** A seeded set over the option's fields and the table's pitch: what the DSL builds the walk takes, at the DSL's C and inside its
     *  first read range; what it refuses, the walk refuses, with the DSL's code, when the same fields are written by hand. */
    @Test
    fun theDslAndTheWalkRefuseTheSameWithOneCost_8_5() {
        val r = Random(825); fun v(lo: Int, hi: Int) = lo + r.nextInt(hi - lo + 1)
        var built = 0; val refusals = HashMap<Int, Int>()
        repeat(3000) { i ->
            val pitch = if (r.nextInt(8) == 0) v(-1, 1) else v(1, 90); val top = maxOf(pitch, 0)
            fun height() = if (r.nextInt(6) == 0) 0 else if (r.nextInt(8) == 0) top + 1 else v(0, top)
            val scale = RowScale(height(), height(), if (r.nextInt(8) == 0) v(3, 255) else v(0, 2))
            val n = v(1, 9); val ease = when (r.nextInt(3)) { 0 -> Ease.Linear; 1 -> Ease.EaseOut; else -> Ease.Table(500, IntArray(n) { if (it == n - 1) 4096 else v(-200, 4400) }) }
            val first = v(-1, 1); val ring = r.nextBoolean(); val m = if (r.nextInt(12) == 0) 2 else 1; val role = if (r.nextInt(12) == 0) v(1, 2) else 0
            val a = Rect(100, 80, 300, v(1, 120)); val tb = table(pitch, ring)
            val p = try { prog(tb, scale, m, role, n, ease, first, area = a) } catch (e: LintError) {
                // the same fields in a program the DSL takes
                val c = cache(prog(table(16, ring), RowScale(1, 1, 0), 1, 0, n, ease, first, area = a)); val s = 1800 * 4 + 20
                fun put(at: Int, w: Int) { c[at] = w.toByte(); c[at + 1] = (w shr 8).toByte() }
                put(1900 * 4 + 2, pitch); put(s + 32, scale.from); put(s + 34, scale.to); c[s + 28] = scale.anchor.toByte(); c[s + 38] = m.toByte(); c[s + 39] = role.toByte()
                val code = -(answer(c, 1800) as? Int ?: 0)
                assertTrue(code != 0 && "$code)" in e.message!!, "program $i: the walk answers $code to '${e.message}'")
                refusals.merge(code, 1, Int::plus); return@repeat
            }
            built++
            val took = answer(cache(p), p.at) as? MotionSim.Prog ?: throw AssertionError("program $i: the walk refuses what the DSL built (pitch $pitch, ${scale.from} to ${scale.to}, anchor ${scale.anchor})")
            assertEquals(MotionSim().cost(took), p.cost(), "program $i"); assertEquals(took.first.lo..took.first.hi - 1, p.firstRange(IntArray(4)), "program $i")
        }
        assertTrue(built > 800 && refusals.keys == setOf(5, 12) && refusals.values.all { it > 200 }, "built $built, refused $refusals")
    }

    /** §8.5's term by hand: 64 + 4·min(P, Ha) over the row's own, once; a row that names nothing costs nothing. */
    @Test
    fun theTermByHand_8_5() {
        for ((pitch, term) in listOf(16 to 64L + 4 * 16, 60 to 64L + 4 * 60, 61 to 64L + 4 * 60, 1000 to 64L + 4 * 60))
            for (s in listOf(RowScale(0, 1, 0), RowScale(minOf(pitch, 14), 0, 2))) assertEquals(prog(table(pitch), null).cost() + term, prog(table(pitch), s).cost(), "P $pitch")
        assertEquals(prog(table(16), null, first = 1).cost(), prog(table(16), RowScale(0, 16, 0), first = 1).cost(), "a row that names nothing")
    }

    /** What the phone draws of a step is the model's: a pitch of 14 rising from 0 to 14 at the centre shows 7 rows at half its way. */
    @Test
    fun stepOnModelDrawsTheHeight_8_5() {
        val p = prog(table(14), RowScale(0, 14, 1))
        fun column(k: Int) = Motion.stepOnModel(p, IntArray(4), ByteArray(16_384), ByteArray(320 * 480), ByteArray(320 * 480), left = true, k = k).let { b -> (88 until 106).map { EffectsSim.nib(b, 320, 112, it) } }
        assertEquals(List(2) { 0 } + (1..14) + List(2) { 0 }, column(6), "the whole pitch")
        assertEquals(List(5) { 0 } + (0 until 7).map { RowScaleOracle.shown(it, 14, 7) + 1 } + List(6) { 0 }, column(3), "height 7")
    }
}
