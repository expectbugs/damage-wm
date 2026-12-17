package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.motion.Motion
import wm.damage.core.motion.Motion.Backdrop
import wm.damage.core.motion.Motion.Ease
import wm.damage.core.motion.Motion.Field
import wm.damage.core.motion.Motion.Pref
import wm.damage.core.motion.MotionProgram
import wm.damage.core.sim.MotionSim
import wm.damage.core.wire.DamageMsg

/**
 * `FIRMWARE.md` §12.7 PIECES model 3 in the phone's builder (`Motion.pieces`): the bytes §12.7 lays out (B in y, A and the
 * levels in h1, m and edges in aux1), the walk's 5s and the values' 12s refused at the build or at the PLAY whose parameter
 * decides, §7.2's "moves pixels" read from its text, the step budget's term against the cap, and a seeded random set of
 * model-3 programs the model's walk takes on a bit-17 build (with the DSL's C) and refuses without it. No refusal by
 * capability: the offer gate decides what is sent.
 */
class FallDslTest {

    private val fx = Motion.effects(DamageMsg.Caps(2, 0xdff), 0x7c)
    private val a = Rect(100, 100, 200, 120)
    private fun own(build: Motion.ProgramBuilder.() -> Unit) = Motion.program2(3000, fx, own = true, build = build)
    private fun old(n: Int = 8, gw: Int = 4, gh: Int = 3, stagger: Int = 2, x: Int = 200, xR: Int? = null, y: Int = 20, dx: Int = 1024,
                    dxR: Int? = null, dy: Int = 60, f0: Int = 0, f1: Int = 4096, slant: Int = 40, edges: Boolean = true, m: Int = 2,
                    area: Rect = a, right: Rect? = null, later: (Motion.ProgramBuilder.() -> Unit)? = null, prefs: List<Pref> = emptyList()) = own {
        val seg: Motion.TrackBuilder.() -> Unit = { pieces(Motion.LAYER_OLD, n, gw = gw, gh = gh, model = Motion.FALL, stagger = stagger, x = x, xR = xR,
            y = y, dx = dx, dxR = dxR ?: if (xR != null) 0 else null, dy = dy, f0 = f0, f1 = f1, slant = slant, crackLevel = 15, edgeLevel = 5, edges = edges, crackSteps = m,
            vacate = 6, seed = 0x5A5A, prefs = prefs) }
        if (right == null) track(area, Backdrop.None, seg) else track(area, right, Backdrop.None, seg)
        later?.invoke(this)
    }

    /** §12.7's layout: y the cut offset bound B, h1 = A | crack << 8 | edge << 12, aux1 = 3 | m << 2 | edges << 7 | s << 8. */
    @Test
    fun theDslLaysModel3OutAsSection12_7Says() {
        val p = own { track(a, Backdrop.None) { pieces(Motion.LAYER_OLD, 6, gw = 8, gh = 6, model = Motion.FALL, stagger = 4, x = 200, y = 24, dx = 1024,
            dy = 120, slant = 96, crackLevel = 15, edgeLevel = 5, edges = true, crackSteps = 31, seed = 0x5A5A) } }
        val s = 8 + 4 + 8                                                // the header, the track's 4 B and its rect
        fun u16(i: Int) = (p.bytes[s + i].toInt() and 0xFF) or ((p.bytes[s + i + 1].toInt() and 0xFF) shl 8)
        assertEquals(listOf(4, 6, 0), listOf(p.bytes[s].toInt(), p.bytes[s + 1].toInt(), p.bytes[s + 3].toInt()), "verb, steps, kind")
        assertEquals(listOf(200, 24, 1024, 120), listOf(u16(6), u16(10), u16(12), u16(16)), "x, y (B), dxL, dy")
        assertEquals(listOf(0x5A5A, 0x5F60), listOf(u16(24), u16(26)), "h0 the seed, h1 = 96 | 15 << 8 | 5 << 12")
        assertEquals(listOf(0, 4096, 0x0608, 0x04FF), listOf(u16(32), u16(34), u16(36), u16(38)), "f0, f1, aux0 8 × 6, aux1 3 | 31 << 2 | 0x80 | 4 << 8")
        val noEdges = own { track(a, Backdrop.Level(2)) { pieces(Motion.LAYER_NEW, 6, gw = 4, gh = 2, model = Motion.FALL, x = 200, dy = 60) } }
        assertEquals(0x0003, (noEdges.bytes[s + 38].toInt() and 0xFF) or ((noEdges.bytes[s + 39].toInt() and 0xFF) shl 8), "model 3 alone")
    }

    /** §12.9's walk (5) and values (12) as the builder refuses them: each a [LintError] naming its section; the edges
     *  of each taken. */
    @Test
    fun theDslRefusesWhatSection12_9Refuses() {
        fun refused(rule: String, section: String, code: String, block: () -> Unit) {
            val e = assertFailsWith<LintError>(rule) { block() }
            assertTrue(section in e.message!! && code in e.message!!, "$rule: '${e.message}' names $section and $code")
        }
        refused("m without edges", "§12.7", "(5)") { old(edges = false, m = 1) }
        refused("the slant on model 2", "§12.7", "(5)") { own { track(a, Backdrop.Level(1)) { pieces(Motion.LAYER_NEW, 4, model = Motion.RANDOM, slant = 1) } } }
        refused("edges on model 0", "§12.7", "(5)") { own { track(a, Backdrop.Level(1)) { pieces(Motion.LAYER_NEW, 4, edges = true) } } }
        refused("the crack level on model 1", "§12.7", "(5)") { own { track(a, Backdrop.Level(1)) { pieces(Motion.LAYER_NEW, 4, gw = 2, model = Motion.RADIAL, crackLevel = 3) } } }
        refused("A 256", "§12.7", "A 256") { old(slant = 256) }
        refused("m 32", "§12.7", "m 32") { old(m = 32) }
        val v12 = listOf("B 256" to { old(y = 256) }, "B −1" to { old(y = -1) }, "f0 1" to { old(f0 = 1) }, "f1 −1" to { old(f1 = -1) },
            "dxL 4,097" to { old(dx = 4097) }, "dxL −1" to { old(dx = -1) }, "dy −1" to { old(dy = -1) },
            "x before l" to { old(x = a.x - 1) }, "x past l + w" to { old(x = a.right + 1) }, "stagger = steps" to { old(stagger = 8) },
            "a grid of 17 × 16" to { old(gw = 17, gh = 16) },
            "dxR on a per-lens track" to { old(x = 200, xR = 210, dxR = 1, right = a.translate(8, 0)) },
            "xR past RIGHT's area" to { old(x = 200, xR = a.right + 9, right = a.translate(8, 0)) })
        for ((rule, block) in v12) refused(rule, "§7.4", "(12)") { block() }
        // a parameter decides at the PLAY: B from P0
        val byP = old(prefs = listOf(Pref(0, Field.Y)))
        Motion.play(byP, 0, 34, 1, 0, intArrayOf(255, 0, 0, 0))
        refused("B 256 from a parameter", "§7.4", "(12)") { Motion.play(byP, 0, 34, 1, 0, intArrayOf(256, 0, 0, 0)) }
        // taken: the edges of each value; layer new's f0, f1, dxL, dy and x any; layer old's stagger with model 3
        for (p in listOf(old(y = 0), old(y = 255), old(dx = 0), old(dx = 4096), old(dy = 0), old(x = a.x), old(x = a.right), old(stagger = 7),
                old(m = 31), old(m = 0, edges = false), old(f1 = 0), old(x = 200, xR = a.right + 8, right = a.translate(8, 0))))
            Motion.play(p, 0, 34, 1, 0, IntArray(4))
        Motion.play(own { track(a, Backdrop.Level(3)) { pieces(Motion.LAYER_NEW, 6, gw = 4, gh = 3, model = Motion.FALL, stagger = 5, x = 900,
            dx = -5000, dy = -60, f0 = -9, f1 = -40, edges = true, crackSteps = 6) } }, 0, 34, 1, 0, IntArray(4))
    }

    /** §7.2 names only uniform and random, so model 3 moves pixels unless f1 = 0 — with dy = dxL = 0 a later track meeting it is
     *  12 unless it waits out the move (§12.8); f1 = 0 is still. */
    @Test
    fun aLaterTrackOverAMovingFallIsRefused_7_2() {
        val over: Motion.ProgramBuilder.() -> Unit = { track(Rect(120, 110, 30, 20), Backdrop.Level(7)) { fill(12, 8) } }
        val waits: Motion.ProgramBuilder.() -> Unit = { track(Rect(120, 110, 30, 20), Backdrop.Level(7)) { wait(8); fill(12, 2) } }
        val e = assertFailsWith<LintError> { old(dx = 0, dy = 0, later = over) }
        assertTrue("§7.2" in e.message!! && "(12)" in e.message!!, e.message)
        old(dx = 0, dy = 0, f1 = 0, later = over)
        old(dx = 0, dy = 0, later = waits)
    }

    /** §12.9 "PIECES model 3: 3·A + 16·gw·Ha, and 20·(gw·Ha + gh·Wa) more with edges": the DSL's C less the same
     *  program on model 0 (which keeps 3·A) is the text's term, the model's C is the DSL's, and a PLAY at exactly the cap
     *  beside another instance is taken, one unit over refused (§7.12). */
    @Test
    fun theTermAtTheCapAndOneOver_12_9() {
        val top = Rect(0, 0, 640, 120)
        for (edges in listOf(true, false)) for ((gw, gh) in listOf(64 to 4, 1 to 1, 16 to 16, 3 to 7)) {
            fun prog(model: Int, layer: Int) = own { track(top, if (layer == Motion.LAYER_OLD) Backdrop.None else Backdrop.Level(3)) {
                pieces(layer, 4, gw = gw, gh = gh, model = model, x = 320, dy = 60,
                    edges = edges && model == Motion.FALL, crackSteps = if (edges && model == Motion.FALL) 3 else 0) } }
            val p = prog(Motion.FALL, Motion.LAYER_OLD)
            val term = 16L * gw * top.h + (if (edges) 20L * (gw * top.h + gh * top.w) else 0L)
            // model 2 keeps 3·A over any grid on layer new (layer old's random is one column wide)
            assertEquals(term, prog(Motion.FALL, Motion.LAYER_NEW).cost() - prog(Motion.RANDOM, Motion.LAYER_NEW).cost(), "the term at $gw × $gh, edges $edges")
            val cache = ByteArray(16_000).also { c -> for ((o4, b) in p.records) b.copyInto(c, o4 * 4) }
            val v = model(true).validate(cache, p.at, IntArray(4), MotionSim.Op.PLAY, armed = true)
            assertEquals(p.cost(), model(true).cost(v as MotionSim.Prog), "the model's C at $gw × $gh, edges $edges")
            Motion.play(p, 0, 34, 1, 0, IntArray(4), listOf(Motion.Drawing(Motion.BUDGET_CAP - p.cost())))
            val e = assertFailsWith<LintError> { Motion.play(p, 0, 34, 1, 0, IntArray(4), listOf(Motion.Drawing(Motion.BUDGET_CAP - p.cost() + 1))) }
            assertTrue("§7.12" in e.message!!, e.message)
        }
    }

    /** "The DSL never emits what the walk refuses" for model 3: a seeded random set over both layers, per lens or not,
     *  grids, stagger, edges and m, the drift and the fall — each program the DSL builds, the model's walk takes on a bit-17
     *  build with the DSL's C, and its END on the model draws; the same bytes on a build without bit 17 are refused 5. */
    @Test
    fun whatTheDslBuildsTheModelsWalkAccepts_12_7() {
        val r = java.util.Random(12_007)
        var built = 0; var refusedByDsl = 0; var layerOld = 0; var perLens = 0
        val bad = ArrayList<String>(); val why = java.util.TreeMap<String, Int>()
        repeat(1500) { i ->
            val layer = if (r.nextBoolean()) Motion.LAYER_OLD else Motion.LAYER_NEW
            val n = 1 + r.nextInt(12); val st = if (r.nextInt(3) == 0) r.nextInt(n + 1) else 0
            val gw = 1 + r.nextInt(16); val gh = 1 + r.nextInt(16)
            val area = Rect(r.nextInt(300), r.nextInt(200), 20 + r.nextInt(300), 20 + r.nextInt(250))
            val per = r.nextInt(3) == 0
            val edges = r.nextBoolean()
            val ease = if (r.nextBoolean()) Ease.EaseOut else Ease.Linear
            fun v(lo: Int, hi: Int) = lo + r.nextInt(hi - lo + 1)
            val x = if (layer == Motion.LAYER_OLD) area.x + r.nextInt(area.w + 1) + (if (r.nextInt(20) == 0) area.w + 1 else 0) else v(-2000, 2000)
            val prog = try {
                own {
                    val seg: Motion.TrackBuilder.() -> Unit = { pieces(layer, n, ease, gw, gh, Motion.FALL, st, x, v(0, 255) + (if (r.nextInt(30) == 0) 256 else 0),
                        if (layer == Motion.LAYER_OLD) v(0, 4096) else v(-32768, 32767), if (layer == Motion.LAYER_OLD) v(0, 400) else v(-600, 600),
                        xR = if (per) x + r.nextInt(8) else null, dxR = if (per) (if (r.nextInt(25) == 0) 1 else 0) else null, lvl0 = v(0, 15), lvl1 = v(0, 15), seed = r.nextInt(65536),
                        f0 = if (layer == Motion.LAYER_OLD) 0 else v(-32768, 32767), f1 = if (layer == Motion.LAYER_OLD) v(0, 32767) else v(-32768, 32767),
                        vacate = if (layer == Motion.LAYER_OLD) (if (r.nextBoolean()) r.nextInt(16) else 0x10 or (r.nextInt(n + 1) shl 8)) else 0,
                        transparent = layer == Motion.LAYER_NEW && r.nextBoolean(), mixTag = r.nextBoolean(),
                        slant = r.nextInt(256), crackLevel = r.nextInt(16), edgeLevel = r.nextInt(16), edges = edges, crackSteps = if (edges) r.nextInt(32) else 0) }
                    val bd = if (layer == Motion.LAYER_OLD) Backdrop.None else if (r.nextBoolean()) Backdrop.New else Backdrop.Level(r.nextInt(16))
                    if (per) track(area, area.translate(r.nextInt(8), 0), bd, seg) else track(area, bd, seg)
                }
            } catch (e: LintError) { refusedByDsl++; why.merge(e.message!!.substringBefore(" (").replace(Regex("-?\\d+"), "#").take(70), 1, Int::plus); return@repeat }
            val p = IntArray(4)
            val cache = ByteArray(160_000).also { c -> for ((o4, b) in prog.records) b.copyInto(c, o4 * 4) }
            val walked = model(true).validate(cache, prog.at, p, MotionSim.Op.PLAY, armed = true)
            if (walked !is MotionSim.Prog) { bad += "#$i: the walk refuses ($walked) what the DSL built"; return@repeat }
            if (prog.cost(p) != model(true).cost(walked)) bad += "#$i: C ${prog.cost(p)} against the model's ${model(true).cost(walked)}"
            val without = model(false).validate(cache, prog.at, p, MotionSim.Op.PLAY, armed = true)
            if (without != -5) bad += "#$i: without bit 17 the walk answers $without, not 5"
            val panel = ByteArray(320 * 480) { (it * 31).toByte() }; val shadow = ByteArray(320 * 480) { (it * 17 + 5).toByte() }
            try { Motion.endOnModel(prog, p, cache, panel, shadow, r.nextBoolean(), tag = r.nextInt(65536)) }
            catch (e: LintError) { bad += "#$i: END on the model: ${e.message}" }
            built++; if (layer == Motion.LAYER_OLD) layerOld++; if (per) perLens++
        }
        println("FallDslTest random set: built $built ($layerOld layer old, $perLens per lens), refused by the DSL $refusedByDsl: $why")
        assertEquals(emptyList(), bad.take(20), "${bad.size} disagreements")
        assertTrue(built >= 800 && layerOld >= 300 && perLens >= 200 && refusedByDsl >= 30, "built $built, layer old $layerOld, per lens $perLens, refused $refusedByDsl")
    }

    private fun model(fall: Boolean) = MotionSim(scaled = { true }, effects = { true }, flow = { true }, squeeze = { true }, burn = { true }, fall = { fall })

}
