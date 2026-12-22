package wm.damage.core

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Zl
import wm.damage.core.sim.EffectsSim
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg

/**
 * `FIRMWARE.md` §8.5's `scale` (ROWS opt bit 0, DamageCaps bit 25) on the model: which builds take it, each refusal and its
 * place in the order, the row map at every pitch and height, the draw against [RowScaleOracle], the unscaled draw at the whole
 * pitch, and the budget's term.
 */
class RowScaleSimTest {
    // ------------------------------------------------------------------------------------------------ the bit
    /** §8.7: opt bit 0 is taken with bits 12 and 25 and no other later bit, on both lenses and after either restarts; without bit
     *  25 it is 5, without bit 12 the kind is. */
    @Test
    fun theOptionNeedsBit25AndRowsNeedBit12_8_7() {
        assertEquals(1 shl 25, DamageMsg.FEATURE_ROWS_SCALE)
        for ((features, want) in listOf(BUILD to 0, 0x61FFDFF to 0, 0x3DFF to 5, 0x1FFDFF to 5, 0x5FFFDFF to 5, (BUILD and (1 shl 12).inv()) to 5)) for (arm in Arm.entries) {
            val m = Mem(); val p4 = m.add(prog(track(AREA, 1, scaled(4, m.table(17, m.row), 0, 17))))
            val r = Rig(arm, features)
            fun taken(what: String) {
                r.boot(); r.load(m)
                assertEquals(want, r.play(p4), "0x${features.toString(16)} on $arm, $what")
            }
            taken("at first")
            for (a in Arm.entries) r.sim.rebootForTest(a, r.now)
            taken("after a restart")
        }
    }

    // ------------------------------------------------------------------------------------------------ the refusals
    /** §8.5's rules (1) to (6), each 5 alone beside a segment that is taken; and without the option the three fields stay 0 (5). */
    @Test
    fun eachFieldOfTheOptionIs5AtTheWalk_8_5() {
        val m = Mem(); val tab = m.table(16, m.row)
        fun why(s: ByteArray) = m.reason(prog(track(AREA, 1, s)))
        for (a in 0..2) assertEquals(0, why(scaled(4, tab, 0, 16, anchor = a)), "anchor $a")
        assertEquals(0, why(scaled(4, tab, 0, 16, opt = 0x80)), "opt bit 7 beside it")
        assertEquals(0, why(scaled(4, tab, 16, 0)), "a height of 0 at the end only"); assertEquals(0, why(scaled(4, tab, 0, 1)), "at the start only")
        assertEquals(0, why(scaled(4, tab, 0, 0, opt = 0).also { it[20] = 0 }), "the option clear and its fields 0")
        for ((what, s) in listOf(
                "opt bit 1" to scaled(4, tab, 0, 16, opt = 2), "opt bit 2" to scaled(4, tab, 0, 16, opt = 4), "opt bit 3, box" to scaled(4, tab, 0, 16, opt = 8),
                "opt bit 4" to scaled(4, tab, 0, 16, opt = 16), "opt bit 5" to scaled(4, tab, 0, 16, opt = 32), "opt bit 6" to scaled(4, tab, 0, 16, opt = 64),
                "box with its role" to scaled(4, tab, 0, 16, opt = 8, aux1 = 0x101), "role 1" to scaled(4, tab, 0, 16, aux1 = 0x101), "role 2" to scaled(4, tab, 0, 16, aux1 = 0x201),
                "m 2" to scaled(4, tab, 0, 16, aux1 = 2), "m 0" to scaled(4, tab, 0, 16, aux1 = 0), "anchor 3" to scaled(4, tab, 0, 16, anchor = 3), "anchor bit 2" to scaled(4, tab, 0, 16, anchor = 4),
                "anchor bit 7" to scaled(4, tab, 0, 16, anchor = 0x81), "both heights 0" to scaled(4, tab, 0, 0), "h1" to scaled(4, tab, 0, 16, h1 = 1),
                "w0 without the option" to scaled(4, tab, 1, 0).also { it[20] = 0 }, "w1 without it" to scaled(4, tab, 0, 1).also { it[20] = 0 },
                "the anchor without it" to scaled(4, tab, 0, 0, anchor = 1).also { it[20] = 0 }, "the anchor with box" to scaled(4, tab, 0, 0, anchor = 1, aux1 = 0x101).also { it[20] = 8 }))
            assertEquals(5, why(s), what)
        val abc = m.add(byteArrayOf(2, 65, 66))                                              // CELLS and RAIN segments that are taken, then the option on them
        val list = m.add(u16(1) + u16(abc) + ByteArray(4) + u16(4) + u16(4) + byteArrayOf(9, 13) + u16(m.font) + byteArrayOf(65, 66, 15, 0))
        val cells = m.add(u16(1) + u16(0) + u16(list)); val rain = m.add(byteArrayOf(4, 2, 9, 13) + u16(m.font) + u16(abc) + byteArrayOf(15, 3, 0, 0, 0, 1, 0, 0))
        for ((kind, rec) in listOf(0 to cells, 1 to rain)) for ((opt, want) in listOf(0 to 0, 1 to 5))
            assertEquals(want, why(seg(6, 4, 0, kind, rec, 24, 0, 12, 0, 0, 0, 0x0F0F, opt, 0, 0, 0, 0, 0, 0, 0, 0, 0)), "kind $kind with opt $opt")
    }

    /** §8.5's values, 12: a pitch below 1, and a height outside 0..P at t = 0, at t = n or between them, decided from the table's
     *  header whether or not the row names a record; and §7.2's level outside 0..15 at a middle step alone, the heights still. The ends
     *  themselves are taken. */
    @Test
    fun thePitchAndEveryStepsHeightAre12_8_5() {
        val m = Mem()
        fun why(pitch: Int, w0: Int, w1: Int, n: Int = 4, first: Int = 0, vararg e: Int) =
            m.reason(prog(track(AREA, 1, scaled(if (e.isEmpty()) n else e.size, m.table(pitch, m.row), w0, w1, first = first, ease = if (e.isEmpty()) 0 else 2, table = if (e.isEmpty()) 0 else m.ease(*e)))))
        assertEquals(0, why(1, 0, 1), "a pitch of 1"); assertEquals(0, why(32_767, 32_767, 0), "the largest")
        assertEquals(12, why(0, 0, 1), "a pitch of 0"); assertEquals(12, why(-16, 0, 1), "below 0")
        assertEquals(0, why(16, 16, 16)); assertEquals(12, why(16, 17, 0), "past the pitch at t = 0"); assertEquals(12, why(16, 0, 17), "at t = n")
        assertEquals(12, why(16, 0xFFFF, 3), "an u16 is not negative"); assertEquals(12, why(16, 5, 0x8000))
        assertEquals(0, why(16, 0, 16, 0, 0, 2000, 4223, 4096), "16 at E 4,223"); assertEquals(12, why(16, 0, 16, 0, 0, 2000, 4224, 4096), "17 between the ends, both inside")
        assertEquals(0, why(16, 0, 16, 0, 0, -128, 2000, 4096), "0 at E −128"); assertEquals(12, why(16, 0, 16, 0, 0, -129, 2000, 4096), "−1 between them")
        assertEquals(12, why(16, 0xFFFF, 0, 0, 0, -32_768, 4096), "the widest product, 65,535·32,768"); assertEquals(12, why(16, 0, 0xFFFF, 0, 0, -32_768, 4096))
        fun level(vararg e: Int) = m.reason(prog(track(AREA, 1, scaled(e.size, m.table(16, m.row), 16, 16, lvl0 = 0, lvl1 = 15, ease = 2, table = m.ease(*e)))))
        assertEquals(0, level(2000, 4232, 4096), "level 15 at E 4,232"); assertEquals(12, level(2000, 4233, 4096), "16 at a middle step, the ends at 0 and 15")
        assertEquals(0, level(-136, 2000, 4096), "level 0 at E −136"); assertEquals(12, level(-137, 2000, 4096), "−1 at a middle step")
        for (first in listOf(-1, 1, 500)) { assertEquals(0, why(16, 0, 16, first = first), "a row that names nothing"); assertEquals(12, why(16, 0, 17, first = first)); assertEquals(12, why(0, 0, 1, first = first)) }
    }

    /** §14.8's order with the option: 5 before the areas (2), those before the values (12); the fields are decided after
     *  substitution, a SET with every parameter 0 and no value of it. */
    @Test
    fun theOrderAndTheParameters_8_5() {
        val m = Mem(); val tab = m.table(16, m.row); val off = Rect(600, 20, 100, 60)
        assertEquals(5, m.reason(prog(track(off, 1, scaled(4, tab, 0, 0))))); assertEquals(2, m.reason(prog(track(off, 1, scaled(4, tab, 0, 17)))))
        assertEquals(2, m.reason(prog(track(AREA, 0xFF, scaled(4, tab, 0, 17)))), "backdrop none with no track under it")
        val both = prog(track(AREA, 1, scaled(4, tab, 0, 0, pref0 = pref(0, 14), pref1 = pref(1, 15))))
        val one = prog(track(AREA, 1, scaled(4, tab, 9, 40, pref1 = pref(1, 15))))
        assertEquals(5, m.reason(both, op = MotionSim.Op.SET), "both heights 0 at a SET"); assertEquals(0, m.reason(one, op = MotionSim.Op.SET), "a SET decides no height")
        assertEquals(5, m.reason(both)); assertEquals(0, m.reason(both, intArrayOf(3, 0, 0, 0))); assertEquals(0, m.reason(both, intArrayOf(16, 16, 0, 0)))
        assertEquals(12, m.reason(both, intArrayOf(3, 17, 0, 0))); assertEquals(12, m.reason(both, intArrayOf(-1, 3, 0, 0))); assertEquals(0, m.reason(one)); assertEquals(12, m.reason(one, intArrayOf(0, 17, 0, 0)))
    }

    // ------------------------------------------------------------------------------------------------ the draw
    /** ρ(o) = ⌊(2o + 1)·P / (2H)⌋ at every pitch 1..129 and every height 0..P, at the three anchors in turn: a row whose every line
     *  carries its own number in binary, read back from the panel. Nothing else is written. */
    @Test
    fun theRowMapAtEveryPitchAndHeight_8_5() {
        val bits = 8
        var rows = 0
        for (p in 1..129) {
            val m = Mem(16_384)
            val img = m.add(u16(bits + 1) + u16(p) + rle(IntArray((bits + 1) * p) { val q = it / (bits + 1); val c = it % (bits + 1); if (c == bits || (q shr c) and 1 == 1) 9 else 0 }))
            val tab = m.table(p, m.add(record(0, 200, piece(15, img, 0, 0))))
            val row = assertNotNull(EffectsSim.walkRows(m.bytes, tab * 4, 0, 1, 0, 0, EffectsSim.Reads(0, 0)))
            for (h in 0..p) {
                val anchor = (p + h) % 3; val y = 40
                val buf = ByteArray(STRIDE * 480)
                EffectsSim.rowScaled(buf, STRIDE, Rect(0, 0, 640, 480), row, 12, y, 15, h, anchor)
                val top = y + when (anchor) { 0 -> 0; 1 -> (p - h) / 2; else -> p - h }
                val seen = (y - 3 until y + p + 3).map { yy -> if (EffectsSim.nib(buf, STRIDE, 12 + bits, yy) == 0) -1 else (0 until bits).sumOf { c -> if (EffectsSim.nib(buf, STRIDE, 12 + c, yy) != 0) 1 shl c else 0 } }
                assertEquals((y - 3 until y + p + 3).map { yy -> if (yy - top in 0 until h) RowScaleOracle.shown(yy - top, p, h) else -1 }, seen, "P $p, H $h, anchor $anchor")
                rows += h
            }
        }
        assertEquals((1..129).sumOf { it * (it + 1) / 2 }, rows)
    }

    /** By hand: a row of pitch 7 whose line q has level q + 1, at height 3 — lines 1, 3 and 5 — at the box's top, centre and
     *  bottom, and at height 4 with an odd remainder; a level-0 FILL over it writes, a source 0 and a line no item covers do not. */
    @Test
    fun theThreeAnchorsAndWhatIsWritten_8_5() {
        val m = Mem()
        val lines = (0 until 7).map { fill(it + 1, 0, it, 4, 1) }
        val tab = m.table(7, m.add(record(-1, 9, *lines.toTypedArray(), fill(0, 1, 3, 1, 1), fill(9, 0, -1, 9, 1), fill(9, 0, 7, 9, 1))))
        val holes = m.table(7, m.add(record(0, 7, fill(9, 0, 0, 1, 3), piece(15, m.add(u16(2) + u16(7) + rle(IntArray(14) { it % 2 * 4 })), 2, 0))))
        val area = Rect(100, 50, 20, 20)
        fun column(tab: Int, h: Int, anchor: Int, x: Int): List<Int> {
            val r = Rig(); r.boot(); r.load(m)
            m.at(PROG4, prog(track(area, 12, scaled(2, tab, h, h, anchor = anchor, x = 100, y = 55)))); r.load(m)
            assertEquals(0, r.play(PROG4)); r.wake(r.now)
            return (53 until 64).map { r.px(x, it) }
        }
        val o = 12
        assertEquals(listOf(o, o, 2, 4, 6, o, o, o, o, o, o), column(tab, 3, 0, 100), "top"); assertEquals(listOf(o, o, o, o, 2, 4, 6, o, o, o, o), column(tab, 3, 1, 100), "centre")
        assertEquals(listOf(o, o, o, o, o, o, 2, 4, 6, o, o), column(tab, 3, 2, 100), "bottom")
        assertEquals(listOf(o, o, o, 1, 3, 5, 7, o, o, o, o), column(tab, 4, 1, 100), "a remainder of 3: one line above, two below"); assertEquals(listOf(o, o, 2, 0, 6, o, o, o, o, o, o), column(tab, 3, 0, 101), "level 0")
        assertEquals(List(11) { o }, column(tab, 3, 0, 104), "the ink above and below the box"); assertEquals(listOf(o, o, 9, o, o, o, o, o, o, o, o), column(holes, 3, 0, 100), "lines 3 and 5 with no item")
        assertEquals(List(11) { o }, column(holes, 7, 0, 102), "a source 0"); assertEquals(listOf(o, o, 4, 4, 4, 4, 4, 4, 4, o, o), column(holes, 7, 0, 103))
    }

    /** §8.5 on the panel at every step, against [RowScaleOracle]: seeded rows of RUNs, PIECEs and FILLs whose ink leaves the box and
     *  whose place leaves the area on every side; the three anchors and eases, an ease table past both ends; WAITs before and after;
     *  plain and RING tables; both lenses of a per-lens track. A program is refused (12) exactly where a height leaves 0..P. */
    @Test
    fun everyStepIsTheOraclesRow_8_5() {
        val rnd = Random(8_525); fun v(lo: Int, hi: Int) = lo + rnd.nextInt(hi - lo + 1)
        val rigs = Arm.entries.associateWith { Rig(it).also { r -> r.boot() } }
        var taken = 0; var refused = 0; var atZero = 0; var inked = 0
        repeat(500) { i ->
            val m = Mem()
            val p = if (i % 7 == 0) v(41, 129) else v(1, 40)
            fun img(w: Int, h: Int) = rle(IntArray(w * h) { if (rnd.nextInt(3) == 0) 0 else v(1, 15) })
            fun item(): ByteArray = when (rnd.nextInt(3)) {
                0 -> run(v(0, 15), m.font, v(-12, 60), v(-8, p), *Array(v(1, 6)) { listOf(65, 66, 67, 32, 0)[rnd.nextInt(5)] to v(-3, 9) })
                1 -> { val w = v(1, 12); val h = v(1, 20); piece(v(0, 15), m.add(u16(w) + u16(h) + img(w, h)), v(-12, 60), v(-8, p)) }
                else -> fill(v(0, 15), v(-12, 60), v(-8, p), v(1, 70), v(1, 30))
            }
            val recs = IntArray(3) { m.add(record(-20, 200, *Array(v(1, 5)) { item() })) }
            val tab = m.table(p, *recs, ring = rnd.nextBoolean())
            val table = rnd.nextInt(3) == 0; val n = v(1, 7)
            val e = if (table) IntArray(n) { if (it == n - 1) 4096 else v(-300, 4500) } else null
            val area = Rect(v(0, 560), v(0, 420), v(1, 80), v(1, 60)); val rightX = v(0, 640 - area.w)
            val perLens = rnd.nextInt(3) == 0
            var w0 = v(0, p); val w1 = if (rnd.nextInt(12) == 0) p + 1 else v(0, p); if (w0 == 0 && w1 == 0) w0 = 1
            val x = area.x + v(-40, 20)
            val s = scaled(n, tab, w0, w1, anchor = v(0, 2), first = if (rnd.nextInt(5) == 0) v(-2, 4) else v(0, 2), x = x, xR = if (perLens) x + rightX - area.x + v(-3, 3) else 0, y = area.y + v(-p, area.h), dx = v(-20, 20),
                dxR = if (perLens) v(-20, 20) else 0, dy = v(-30, 30), lvl0 = v(1, 15), lvl1 = v(0, 15), ease = if (table) 2 else v(0, 1), table = e?.let { m.ease(*it) } ?: 0).also { if (table) it[19] = it[18] }
            val before = v(0, 2); val after = v(0, 2)
            val segs = (if (before > 0) listOf(wait(before)) else emptyList()) + s + (if (after > 0) listOf(wait(after)) else emptyList())
            val right = if (perLens) Rect(rightX, area.y, area.w, area.h) else area
            m.at(PROG4, prog(if (perLens) track(area, 6, *segs.toTypedArray(), right = right) else track(area, 6, *segs.toTypedArray())))
            val fits = (0..n).all { RowScaleOracle.height(m.bytes, s, it) in 0..p }
            for ((arm, r) in rigs) {
                r.now += 1000; if (i % 40 == 39) r.boot(); r.load(m)                       // a lease again before the last one ends
                val old = r.panel()
                assertEquals(if (fits) 0 else 12, r.play(PROG4), "program $i: heights $w0 to $w1 of $p${e?.let { " by ${it.toList()}" } ?: ""}")
                if (!fits) { refused++; continue }
                taken++
                val start = r.now; val mine = if (arm == Arm.RIGHT) right else area
                for (k in 1..before + n + after) {
                    r.wake(start + (k - 1) * 20L)
                    val t = (k - before).coerceIn(0, n)
                    val want = Array(480) { old[it].copyOf() }
                    for (yy in mine.y until mine.bottom) for (xx in mine.x until mine.right) want[yy][xx] = 6
                    RowScaleOracle.draw(want, m.bytes, s, mine, t, perLens && arm == Arm.RIGHT)
                    if (RowScaleOracle.height(m.bytes, s, t) == 0) atZero++
                    val got = r.panel()
                    for (yy in 0 until 480) if (!want[yy].contentEquals(got[yy])) {
                        val xx = (0 until 640).first { want[yy][it] != got[yy][it] }
                        fail("program $i on $arm, step $k (t $t): at ($xx, $yy) the model has ${got[yy][xx]}, the text ${want[yy][xx]}; P $p, H ${RowScaleOracle.height(m.bytes, s, t)}")
                    }
                    if ((mine.y until mine.bottom).any { yy -> (mine.x until mine.right).any { xx -> got[yy][xx] != 6 } }) inked++
                }
            }
        }
        assertTrue(taken > 800 && refused > 40 && atZero > 100 && inked > 1400, "taken $taken, refused $refused, steps at height 0 $atZero, steps with ink $inked")
    }

    /** At H = P the draw is the unscaled draw, pixel for pixel, at any anchor, for a row whose ink lies in its box; and one step
     *  before the height reaches P it is not. */
    @Test
    fun atItsWholePitchTheRowIsTheUnscaledRow_8_5() {
        val m = Mem()
        val img = m.add(u16(9) + u16(11) + rle(IntArray(99) { (it * 7 + it / 9) % 16 }))
        val rec = m.add(record(0, 17, fill(5, 0, 0, 40, 17), run(15, m.font, 2, 3, 65 to 5, 66 to 4, 67 to 6), piece(12, img, 24, 6), fill(0, 4, 4, 3, 5)))
        val tab = m.table(17, rec)
        fun steps(s: ByteArray): List<List<Int>> {
            m.at(PROG4, prog(track(AREA, 3, s)))
            val r = Rig(); r.boot(); r.load(m)
            assertEquals(0, r.play(PROG4)); val start = r.now
            return (1..5).map { r.wake(start + (it - 1) * 20L); r.panel().flatMap { row -> row.toList() } }
        }
        val plain = steps(scaled(5, tab, 0, 0, x = 40, y = 30, dx = 9, dy = -20, lvl0 = 15, lvl1 = 4).also { it[20] = 0 })
        for (a in 0..2) {
            assertEquals(plain, steps(scaled(5, tab, 17, 17, anchor = a, x = 40, y = 30, dx = 9, dy = -20, lvl0 = 15, lvl1 = 4)), "anchor $a")
            val rising = steps(scaled(5, tab, 0, 17, anchor = a, x = 40, y = 30, dx = 9, dy = -20, lvl0 = 15, lvl1 = 4))
            assertEquals(plain[4], rising[4], "the last step of a rise, anchor $a"); assertTrue(plain[3] != rising[3], "the step before it, anchor $a")
        }
    }

    // ------------------------------------------------------------------------------------------------ the budget
    /** §8.5's term: a named row adds 64 + 4·min(P, Ha) to its items', at any heights and once; a row that names nothing adds nothing;
     *  the cap takes a sum of exactly 8,000,000 and refuses one over (12). */
    @Test
    fun theBudgetTermAtTheCapAndOneOver_8_5() {
        val m = Mem()
        fun cost(s: ByteArray, area: Rect = AREA): Long { m.at(PROG4, prog(track(area, 0, s))); val sim = model(); return sim.cost(sim.validate(m.bytes, PROG4, IntArray(4), MotionSim.Op.PLAY, armed = true) as MotionSim.Prog) }
        for ((p, area) in listOf(16 to AREA, 100 to AREA, 101 to AREA, 480 to Rect(0, 0, 640, 480), 9000 to Rect(0, 0, 640, 480), 1 to AREA)) {
            val tab = m.table(p, m.row); val plain = cost(scaled(4, tab, 0, 0).also { it[20] = 0 }, area)
            for ((w0, w1) in listOf(0 to 1, 1 to 0, p to p)) assertEquals(plain + 64 + 4 * minOf(p, area.h), cost(scaled(4, tab, w0, w1), area), "P $p, $w0 to $w1 over ${area.h} rows")
            assertEquals(cost(scaled(4, tab, 0, 0, first = 1).also { it[20] = 0 }, area), cost(scaled(4, tab, 0, 1, first = 1), area), "a row that names nothing, P $p")
        }
        for ((extra, want) in listOf(0 to 0, 1 to 12)) {
            // 1,024 + 307,200 + 64 + (640·255 + 64)·47 + (640·w + 64) + (w' + 64) + 64 + 4·16 = 8,000,000
            val left = 8_000_000L - 1_024 - 307_200 - 64 - 47L * (640 * 255 + 64) - 128 - 128; val h = (left / 640).toInt(); val w = (left % 640).toInt()
            val rec = m.add(record(0, 255, *Array(47) { fill(15, 0, 0, 640, 255) }, fill(15, 0, 0, 640, h), fill(15, 0, 0, w + extra, 1)))
            m.at(PROG4, prog(track(Rect(0, 0, 640, 480), 0, scaled(4, m.table(16, rec), 0, 16))))
            val r = Rig(); r.boot(); r.load(m)
            assertEquals(want, r.play(PROG4), "extra $extra")
        }
    }

    // ------------------------------------------------------------------------------------------------ the rig and the encoder
    private class Rig(val arm: Arm = Arm.RIGHT, features: Int = BUILD) {
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features; it.clockIsOsTick = true }
        var now = 1000L
        private fun msg(b: ByteArray) = sim.conformanceMessage(arm, b, now)
        fun boot() {
            sim.conformanceLease(arm, true, now); sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, 0x7C, now)
            assertTrue(msg(CfwModes.keyframe(Zl.encodeCfw(ByteArray(STRIDE * 480) { 0x33 }))), "the keyframe")
        }
        /** The cache's bytes, by mode 19, 1,000 B a message. */
        fun load(m: Mem) { for (at in PROG4 * 4 until m.end step 1000) minOf(1000, m.end - at).let { n -> assertTrue(msg(byteArrayOf(19) + u16(at / 4) + u16(n) + m.bytes.copyOfRange(at, at + n))) } }
        /** 0 where the PLAY is taken, else the refusal's reason. */
        fun play(p4: Int): Int = if (msg(byteArrayOf(26, 0, 0, 20) + u16(p4) + u16(7) + u16(0) + ByteArray(8))) 0 else sim.refusalRecord(arm)[1]
        fun wake(at: Long) { now = at; sim.conformanceWake(arm, at) }
        fun px(x: Int, y: Int) = EffectsSim.nib(sim.panel(arm), STRIDE, x, y)
        fun panel(): Array<IntArray> = sim.panel(arm).let { b -> Array(480) { y -> IntArray(640) { x -> (b[y * STRIDE + x / 2].toInt() shr (if (x % 2 == 0) 4 else 0)) and 15 } } }
    }

    /** A cache laid in order from a font of codes 65 (3×5), 66 (2×7) and 67 (6×2) and a row of one RUN. */
    private class Mem(size: Int = 8192) {
        val bytes = ByteArray(size); var end = (PROG4 + 64) * 4
        fun at(off4: Int, b: ByteArray) { b.copyInto(bytes, off4 * 4) }
        fun add(b: ByteArray): Int { val at = end; b.copyInto(bytes, at); end = (at + b.size + 3) / 4 * 4; return at / 4 }
        private val glyphs = listOf(3 to 5, 2 to 7, 6 to 2).map { (w, h) -> add(byteArrayOf(w.toByte(), h.toByte()) + rle(IntArray(w * h) { (it * 5 + w) % 16 })) }
        val font = add((0 until 224).fold(ByteArray(0)) { a, c -> a + u16(if (c + 32 in 65..67) glyphs[c + 32 - 65] else 0) })
        val row = add(record(0, 10, run(15, font, 0, 0, 65 to 4, 66 to 3)))
        fun table(pitch: Int, vararg recs: Int, ring: Boolean = false) = add(recs.fold(u16(recs.size) + u16(pitch) + u16(0xFFFF) + byteArrayOf(if (ring) 1 else 0, 0)) { a, r -> a + u16(r) })
        fun ease(vararg e: Int) = add(e.fold(byteArrayOf(e.size.toByte(), 0)) { a, v -> a + u16(v) })
        fun reason(p: ByteArray, args: IntArray = IntArray(4), op: MotionSim.Op = MotionSim.Op.PLAY): Int { at(PROG4, p); return (model().validate(bytes, PROG4, args, op, armed = true) as? Int)?.let { -it } ?: 0 }
    }

    private companion object {
        /** C4's build (bits 12 and 13) with bit 25 and nothing of the later ones. */
        const val BUILD = 0x3DFF or (1 shl 25)
        const val STRIDE = 320
        const val PROG4 = 64
        val AREA = Rect(20, 10, 200, 100)
        fun model() = MotionSim(effects = { true }, rows = { true }, rowScale = { true })
        fun u16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
        fun rle(px: IntArray): ByteArray { val out = ArrayList<Byte>(); var i = 0; while (i < px.size) { var n = 1; while (n < 15 && i + n < px.size && px[i + n] == px[i]) n++; out += (n * 16 + px[i]).toByte(); i += n }; return out.toByteArray() }
        fun record(top: Int, h: Int, vararg items: ByteArray) = items.fold(ByteArray(0)) { a, i -> a + i }.let { u16(4 + it.size) + byteArrayOf(top.toByte(), h.toByte()) + it }
        fun run(l: Int, font4: Int, x: Int, y: Int, vararg codes: Pair<Int, Int>) =
            codes.fold(byteArrayOf(1, l.toByte()) + u16(font4) + u16(x) + u16(y) + byteArrayOf(codes.size.toByte(), 0)) { a, (c, adv) -> a + byteArrayOf(c.toByte(), adv.toByte()) }
        fun piece(l: Int, img4: Int, x: Int, y: Int) = byteArrayOf(2, l.toByte()) + u16(img4) + u16(x) + u16(y)
        fun fill(l: Int, x: Int, y: Int, w: Int, h: Int) = byteArrayOf(3, l.toByte()) + u16(x) + u16(y) + u16(w) + byteArrayOf(h.toByte(), 0)
        fun pref(p: Int, field: Int) = 0x80 or (field shl 2) or p
        fun seg(verb: Int, n: Int, ease: Int, kind: Int, vararg u16s: Int) = byteArrayOf(verb.toByte(), n.toByte(), ease.toByte(), kind.toByte()) + u16s.fold(ByteArray(0)) { a, v -> a + u16(v) }
        fun wait(n: Int) = seg(0, n, 0, 0, *IntArray(18))
        /** §7.2's 40 bytes of a ROWS segment with opt bit 0, m = 1 and role 0 (each field may be set otherwise). */
        fun scaled(n: Int, tab: Int, w0: Int, w1: Int, anchor: Int = 0, first: Int = 0, x: Int = 24, xR: Int = 0, y: Int = 12, dx: Int = 0, dxR: Int = 0, dy: Int = 0, lvl0: Int = 15, lvl1: Int = 15,
                   opt: Int = 0, ease: Int = 0, table: Int = 0, h1: Int = 0, aux1: Int = 1, pref0: Int = 0, pref1: Int = 0) =
            seg(6, n, ease, 2, tab, x, xR, y, dx, dxR, dy, lvl0 or (lvl1 shl 8), opt or 1, table, 0, h1, anchor, pref0 or (pref1 shl 8), w0, w1, first, aux1)
        fun rect(r: Rect) = u16(r.x) + u16(r.y) + u16(r.w) + u16(r.h)
        fun track(area: Rect, backdrop: Int, vararg segs: ByteArray, right: Rect? = null) =
            segs.fold(byteArrayOf(segs.size.toByte(), backdrop.toByte(), if (right != null) 1 else 0, 0) + rect(area) + (right?.let { rect(it) } ?: ByteArray(0))) { a, s -> a + s }
        fun prog(t: ByteArray) = byteArrayOf(2, 1) + u16(8 + t.size) + ByteArray(4) + t
    }
}
