package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.motion.Motion
import wm.damage.core.motion.Motion.Ease
import wm.damage.core.motion.Motion.Field
import wm.damage.core.motion.Motion.Pref
import wm.damage.core.motion.Motion.Source
import wm.damage.core.motion.MotionProgram
import wm.damage.core.sim.EffectsSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.wire.TextureCache
import wm.damage.core.wire.DamageMsg

/**
 * Build C4, stage K1 (`FIRMWARE.md` §8.4–§8.5): the Motion DSL's ROWS — the row table, row records and their items, the
 * segment — against the simulator's walk (`MotionSim.validate` with bit 12, written from the same text by this stage's
 * other half): what the DSL builds the walk takes, with the same §8.5 cost and a first read range that holds the walk's;
 * END on the model; AF's walk bound counting ROWS; and the DSL's refusals, one row per rule of §8.4 the phone decides.
 */
class RowsDslTest {

    private val fx = Motion.effects(DamageMsg.Caps(2, 0x3dff), 0x7c)

    /** A cache with four glyph records (codes 65..68), a font naming them, an alphabet [65, 66] and a 2×3 image record. */
    private class Env {
        val cache = ByteArray(64 * 1024)
        private var next = 4096 / 4
        fun put(b: ByteArray): Int { val o = next; b.copyInto(cache, o * 4); next += (b.size + 3) / 4; return o }
        fun levels(w: Int, h: Int, seed: Int) = ByteArray(w * h) { (((it * 7 + seed) / 5 + seed) % 16).toByte() }
        val glyphs = listOf(6 to 10, 7 to 12, 5 to 9, 8 to 11).mapIndexed { i, (w, h) ->
            val b = TextureCache.Image(w, h, levels(w, h, i + 1)).encode(); val o = put(b); Motion.Glyph.of(o, b) }
        val font = Motion.Font(0, IntArray(224) { glyphs[it % 4].off4 }, glyphs).let { f -> val o = put(f.bytes); Motion.Font(o, f.entries, glyphs) }
        val alpha = Motion.Alphabet(put(ByteArray(4)), intArrayOf(32, 65, 66)).also { it.bytes.copyInto(cache, it.off4 * 4) }
        /** Past the program, table and records (1800..2080), so no other read's span holds it. */
        val img = TextureCache.Image2(2, 3, levels(2, 3, 5)).encode().let { b -> b.copyInto(cache, 3000 * 4); Source.record(3000, b) }
    }

    private fun table(env: Env, ring: Boolean = false, alphabet: Motion.Alphabet? = env.alpha): Motion.RowTable {
        val f = env.font
        val recs = (0 until 5).map { q ->
            Motion.RowRecord(2000 + 16 * q, -2, 14, listOf(
                Motion.FillItem(0, 0, 30 + q, 2, level = 3),
                Motion.Run(f, 2, 0, listOf(65 + q % 4 to 7, 32 to 4, 66 to -2, 0 to 3, 67 to 6), level = 12 - q),
                Motion.Piece(env.img, 40, 1, level = 9)))
        }
        return Motion.RowTable(1900, 16, recs, ring = ring, alphabet = alphabet)
    }

    private fun prog(tb: Motion.RowTable, m: Int = 3, first: Int = 0, role: Int = 0, noise: Int = 0, prefs: List<Pref> = emptyList(), n: Int = 6) =
        Motion.program2(1800, fx) {
            track(Rect(100, 80, 300, 100), Motion.Backdrop.Level(0)) {
                rows(tb, m, first = first, n = n, role = role, noise = noise, ease = Ease.EaseOut, x = 110, y = 70, dy = 12, lvl0 = 4, lvl1 = 15,
                    seed = 0x5343, prefs = prefs)
            }
        }

    /** The DSL's records written into the cache, then the model's walk of the program. */
    private fun walked(env: Env, p: MotionProgram, params: IntArray = IntArray(4)): MotionSim.Prog {
        for ((o4, b) in p.records) b.copyInto(env.cache, o4 * 4)
        val v = MotionSim(scaled = { true }, effects = { true }, rows = { true }).validate(env.cache, p.at, params, MotionSim.Op.PLAY, armed = true)
        return v as? MotionSim.Prog ?: throw AssertionError("the model refuses the DSL's ROWS program: ${-(v as Int)}")
    }

    /** What the DSL builds the walk takes, at every role, on a plain and a RING table, a first row from the program's own
     *  bytes and from a parameter (pref 16): the same cost, and the DSL's first read range holds the walk's. */
    @Test
    fun theWalkTakesWhatTheDslBuildsWithTheSameCostAndRange_8_5() {
        for (ring in listOf(false, true)) for ((role, noise) in listOf(0 to 0, 1 to 2, 2 to 3, 2 to 0)) for (first in listOf(-2, 0, 3)) {
            val env = Env()
            val tb = table(env, ring)
            for ((p, params) in listOf(prog(tb, first = first, role = role, noise = noise) to IntArray(4),
                                       prog(tb, first = 0, role = role, noise = noise, prefs = listOf(Pref(1, Field.AUX0))) to intArrayOf(0, first, 0, 0))) {
                val why = "ring $ring role $role N $noise first $first prefs ${p.tracks[0].segments[0].prefs.size}"
                val prog = walked(env, p, params)
                assertEquals(MotionSim().cost(prog), p.cost(params), why)
                val r = p.firstRange(params)
                assertTrue(r.first <= prog.first.lo && r.last + 1 >= prog.first.hi, "$why: DSL $r holds the walk's ${prog.first}")
            }
        }
    }

    /** END on the model draws the rows (Motion.stepOnModel's model has bit 12): at step T (lvl 15, origin (110, 82)) the
     *  RUN's first glyph — code 65, the font's glyph 1 (7×12), at pen 2 — shows ⌊s·12 / 15⌋ below the FILL's two rows. */
    @Test
    fun endOnTheModelDrawsTheRows_8_5() {
        val env = Env()
        val p = prog(table(env), m = 1)
        val out = Motion.endOnModel(p, IntArray(4), env.cache, ByteArray(320 * 480), ByteArray(320 * 480), left = true)
        val g = env.levels(7, 12, 2)
        for (y in 2 until 12) for (x in 0 until 7)
            assertEquals((g[y * 7 + x] * 12) / 15, EffectsSim.nib(out, 320, 112 + x, 82 + y), "($x, $y)")
    }

    /** C3 decisions AF as worded ("a GLYPHS program"): the walk bound counts ROWS — every RUN of the table (a parameter may
     *  name any row), each font once whole and each glyph record a code or the noise names once. */
    @Test
    fun afsWalkBoundCountsRows_8_5() {
        val env = Env()
        val tb = table(env)
        val plain = prog(tb).walkBytes()
        // codes 65..68 (each q's first) and 66, 67 — every glyph of the font — plus the font: 448 + Σ (2 + rle)
        assertEquals(448L + env.glyphs.sumOf { 2L + it.rle }, plain)
        assertEquals(plain, prog(tb, role = 2, noise = 1).walkBytes(), "the noise's 65, 66 are among them already")
    }

    /** §8.4's rules the phone decides, each a loud [LintError] naming its section. */
    @Test
    fun theDslRefusesWhatSection84Refuses_8_4() {
        val env = Env()
        val tb = table(env)
        fun refused(rule: String, section: String, block: () -> Unit) {
            val e = assertFailsWith<LintError>(rule) { block() }
            assertTrue(section in e.message!!, "$rule: '${e.message}' names $section")
        }
        refused("m 0", "§8.4") { prog(tb, m = 0) }
        refused("m 33", "§8.4") { prog(tb, m = 33) }
        refused("role 3", "§8.4") { prog(tb, role = 3) }
        refused("N with role 0", "§8.4") { prog(tb, noise = 1) }
        refused("no alphabet with N ≥ 1", "§8.4") { prog(table(env, alphabet = null), role = 1, noise = 1) }
        refused("n − N = 0", "§8.4") { prog(tb, role = 2, noise = 6, n = 6) }
        refused("a parameter on the table", "§7.2") { prog(tb, prefs = listOf(Pref(0, Field.SRC))) }
        refused("a parameter on aux1", "§7.2") { prog(tb, prefs = listOf(Pref(0, Field.AUX1))) }
        refused("a RUN's ink below its band", "§8.4") { Motion.RowRecord(3000, 0, 9, listOf(Motion.Run(env.font, 0, 0, listOf(65 to 4)))) }
        refused("a FILL above its band", "§8.4") { Motion.RowRecord(3000, 0, 9, listOf(Motion.FillItem(0, -1, 2, 2))) }
        refused("a PIECE past its band", "§8.4") { Motion.RowRecord(3000, 0, 2, listOf(Motion.Piece(env.img, 0, 0))) }
        refused("a code 31", "§8.4") { Motion.Run(env.font, 0, 0, listOf(31 to 4)) }
        refused("a RUN of no glyphs", "§8.4") { Motion.Run(env.font, 0, 0, emptyList()) }
        refused("a level 16", "§8.4") { Motion.FillItem(0, 0, 2, 2, level = 16) }
        refused("a FILL h 0", "§8.4") { Motion.FillItem(0, 0, 2, 0) }
        refused("a table of no rows", "§8.4") { Motion.RowTable(1900, 16, emptyList()) }
        // the noise's glyphs in the band: code 68 is the font's glyph 0 (10 rows), the noise's 65 its glyph 1 (12 rows)
        val short = Motion.RowTable(1900, 16, listOf(Motion.RowRecord(2000, 0, 10, listOf(Motion.Run(env.font, 0, 0, listOf(68 to 4))))), alphabet = env.alpha)
        prog(short)
        refused("the noise's glyph past the band", "§8.4") { prog(short, role = 1, noise = 1) }
        // a RUN of only codes 0 and 32 is free of the band
        Motion.RowRecord(3000, 0, 0, listOf(Motion.Run(env.font, 0, 50, listOf(32 to 4, 0 to 4))))
    }
}
