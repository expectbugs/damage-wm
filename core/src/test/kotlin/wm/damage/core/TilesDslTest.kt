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
import wm.damage.core.motion.Motion.TileRecord
import wm.damage.core.sim.MotionSim
import wm.damage.core.sim.TilesSim
import wm.damage.core.wire.DamageMsg

/**
 * `FIRMWARE.md` §13.3 and §13.9 (DamageCaps bit 18): the DSL's TILES — the tile record and the segment laid out as §13.3
 * says, refused where the walk and the values refuse, its C equal to the model's (the third twin is `make_vectors.py`'s,
 * pinned by `v7-tl-budget`), at the cap taken and one unit over refused, and what it builds the model's walk takes.
 */
class TilesDslTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xdff), 0x7c)
    private val area = Rect(100, 60, 300, 200)
    private fun own(land: Boolean = false, build: Motion.ProgramBuilder.() -> Unit) = Motion.program2(3000, fx, own = true, land = land, build = build)
    private fun rec(off4: Int = 2000, tw: Int = 4, th: Int = 4, flags: Int = TilesSim.TAKE or TilesSim.LAND, schedule: Int = TilesSim.RANDOM,
                    path: Int = TilesSim.FLOCK, draw: Int = TilesSim.DOT, cx: Int = 0, cy: Int = 0, sw: Int = 1, sh: Int = 1, m: Int = 1, g: Int = 0,
                    sb: Int = 0, slag: Int = 0, ov: Int = TilesSim.OV_NONE, vb: Int = 0, p: IntArray = IntArray(8), life: Int = 1, dep: Int = 0) =
        TileRecord(off4, tw, th, flags, schedule, path, draw, lift0 = 1, land0 = 3, span = 200, jit = 2, lag = 1, lspan = 100, cx = cx, cy = cy,
            life = life, sw = sw, sh = sh, m = m, dep = dep, g = g, sb = sb, p = p, slag = slag, ov = ov, vb = vb)

    /** §13.3's 48 B and the segment's fields: verb 9, kind 0, src the record, h0 σ, lvl0 lvl1, w0 the density, w1 S, aux0 τ0;
     *  the record is one of the program's tables, inside the first read range. */
    @Test
    fun theDslLaysTilesOutAsSection13_3Says() {
        val r = TileRecord(2000, 8, 2, TilesSim.USE or TilesSim.LAND or TilesSim.GLOW, TilesSim.SWEEP, TilesSim.DRIFT, TilesSim.DOT, lift0 = 0x1234,
            land0 = 0x0506, span = 7, jit = 8, lag = 9, lspan = 10, cx = -3, cy = 127, life = 11, nlife = 12, flight = 13, lv = 14, sw = 2, sh = 3,
            dep = 0x21, g = 5, sb = 0x0708, p = intArrayOf(1, -2, 3, -4, 5, -6, 0, 0))
        val b = r.bytes
        fun u8(i: Int) = b[i].toInt() and 0xFF
        fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        assertEquals(listOf(8, 2, 0x26, 1 or (1 shl 2)), (0..3).map(::u8), "tw th flags form")
        assertEquals(listOf(0x1234, 0x0506), listOf(u16(4), u16(6)), "lift0 land0")
        assertEquals(listOf(7, 8, 9, 10), (8..11).map(::u8), "span jit lag lspan")
        assertEquals(listOf(-3, 127), listOf(u16(12).toShort().toInt(), u16(14).toShort().toInt()), "cx cy")
        assertEquals(listOf(11, 12, 13, 14, 2, 3, 1, 0, 0x21, 5), (16..25).map(::u8), "life … G")
        assertEquals(listOf(0xFFFF, 0x0708, 0), listOf(u16(26), u16(28), u16(30)), "ov sb vb")
        assertEquals(listOf(1, -2, 3, -4, 5, -6, 0, 0), (0 until 8).map { u16(32 + 2 * it).toShort().toInt() }, "P")
        val prog = own { track(area, Backdrop.None) { tiles(r, 9, seed = 0x4321, lvl0 = 2, lvl1 = 12, density = 40, stars = 7, tau0 = 5) } }
        val s = 8 + 4 + 8
        fun p8(i: Int) = prog.bytes[s + i].toInt() and 0xFF
        fun p16(i: Int) = p8(i) or (p8(i + 1) shl 8)
        assertEquals(listOf(9, 9, 0, 0), (0..3).map(::p8), "verb steps ease kind")
        assertEquals(2000, p16(4), "src")
        assertEquals(listOf(2, 12, 0), listOf(p8(18), p8(19), p8(20)), "lvl0 lvl1 opt")
        assertEquals(listOf(0x4321, 0), listOf(p16(24), p16(26)), "h0 h1")
        assertEquals(listOf(40, 7, 5, 0), listOf(p16(32), p16(34), p16(36), p16(38)), "w0 w1 aux0 aux1")
        assertTrue(prog.tables.any { (o, t) -> o == 2000 && t.contentEquals(b) }, "the record is a table")
        assertTrue(prog.firstRange(IntArray(4)).let { 8000 in it && 8047 in it }, "the record in the first read range")
        // the model the DSL draws on takes TILES as a bit-18 build does (a program asking for no speck: OLD and NEW clear)
        val still = own { track(area, Backdrop.None) { tiles(rec(), 6, seed = 9) } }
        val panel = ByteArray(320 * 480) { (it * 31).toByte() }
        Motion.endOnModel(still, IntArray(4), ByteArray(16_000), panel, panel.copyOf(), left = true)
    }

    /** What the walk refuses (5), the context and the in-place rules (5, 12) and §13.9's values (12), the DSL refuses. */
    @Test
    fun theDslRefusesWhatTheWalkAndTheValuesRefuse_13_3_13_9() {
        fun refused(what: String, block: () -> Unit) { assertFailsWith<LintError>(what) { block() } }
        for ((what, b) in listOf<Pair<String, () -> TileRecord>>("tw 3" to { rec(tw = 3) }, "tw·th 8" to { rec(tw = 2, th = 4) },
                "TAKE and USE" to { rec(flags = TilesSim.TAKE or TilesSim.USE) }, "NEW without LAND" to { rec(flags = TilesSim.NEW) },
                "the bolt column" to { rec(schedule = TilesSim.BOLT_COLUMN) }, "the streak" to { rec(draw = TilesSim.STREAK, slag = 1) },
                "the fragment without NEW" to { rec(draw = TilesSim.FRAGMENT) }, "random cx 1" to { rec(cx = 1) }, "sweep cx 128" to { rec(schedule = TilesSim.SWEEP, cx = 128) },
                "life 0" to { rec(life = 0) }, "m 2" to { rec(m = 2) }, "slag 1" to { rec(slag = 1) }, "dep mode 3" to { rec(dep = 0x30) },
                "GLOW with G 0" to { rec(flags = TilesSim.TAKE or TilesSim.GLOW) }, "an overlay" to { rec(ov = 0) }, "vb 1" to { rec(vb = 1) },
                "drift P6" to { rec(path = TilesSim.DRIFT, p = intArrayOf(0, 0, 0, 0, 0, 0, 1, 0)) }))
            refused(what) { b() }
        val r = rec()
        refused("TILES without OWN") { Motion.program2(3000, fx) { track(area, Backdrop.None) { tiles(r, 8) } } }
        refused("a level backdrop") { own { track(area, Backdrop.Level(3)) { tiles(r, 8) } } }
        refused("an ease that falls") { own { track(area, Backdrop.None) { tiles(r, 4, ease = Ease.Table(500, intArrayOf(1500, 1200, 3000, 4096))) } } }
        refused("two TILES in a track") { own { track(area, Backdrop.None) { tiles(r, 4); tiles(r, 4) } } }
        refused("a later track over it") { own { track(area, Backdrop.None) { tiles(r, 6) }; track(Rect(150, 100, 80, 40), Backdrop.Level(7)) { fill(12, 6) } } }
        refused("a later track waiting out its steps") { own { track(area, Backdrop.None) { tiles(r, 6) }; track(Rect(150, 100, 80, 40), Backdrop.Level(7)) { wait(6); fill(12, 2) } } }
        refused("the density 257") { own { track(area, Backdrop.None) { tiles(r, 8, density = 257) } } }
        refused("S 256") { own { track(area, Backdrop.None) { tiles(r, 8, stars = 256) } } }
        refused("S with the fragment") { own { track(area, Backdrop.None) { tiles(rec(flags = TilesSim.LAND or TilesSim.NEW, draw = TilesSim.FRAGMENT), 8, stars = 1) } } }
        refused("an odd left edge") { own { track(Rect(101, 60, 300, 200), Backdrop.None) { tiles(r, 8) } } }
        refused("a level past 15") { own { track(area, Backdrop.None) { tiles(r, 8, lvl0 = 15, lvl1 = 16) } } }
        refused("a parameter on src") { own { track(area, Backdrop.None) { tiles(r, 8, prefs = listOf(Motion.Pref(0, Motion.Field.SRC))) } } }
        refused("a parameter on y") { own { track(area, Backdrop.None) { tiles(r, 8, prefs = listOf(Motion.Pref(0, Motion.Field.Y))) } } }
        own { track(area, Backdrop.None) { tiles(r, 8, density = 256, stars = 255) } }
        own { track(area, Backdrop.None) { tiles(r, 6) }; track(Rect(300, 0, 40, 40), Backdrop.Level(7)) { fill(12, 6) } }
        val p = own { track(area, Backdrop.None) { tiles(r, 8, prefs = listOf(Motion.Pref(0, Motion.Field.W0))) } }
        assertFailsWith<LintError>("P0 = 257 on w0") { Motion.play(p, 0, 34, 1, 0, intArrayOf(257, 0, 0, 0), emptyList()) }
    }

    /** §13.9 (ruled: §7.12's 1,024 a track): the DSL's C is 1,024 + 4·A + 128·T_n (+ 10·A with GLOW) + the specks' term, equal
     *  to the model's; at the cap beside another instance taken, one unit over refused; the whole panel at 2 × 2 dots takes
     *  sb 17,969 and refuses 17,970, at 1 × 1 21,140 and 21,141. */
    @Test
    fun theTermAtTheCapAndOneOver_13_9() {
        val top = Rect(0, 0, 640, 120)
        for (r in listOf(rec(sb = 300), rec(tw = 8, th = 8, flags = TilesSim.TAKE or TilesSim.LAND or TilesSim.GLOW, g = 4, sw = 3, sh = 2, sb = 900),
                rec(tw = 2, th = 8, flags = TilesSim.LAND or TilesSim.NEW, draw = TilesSim.FRAGMENT, sb = 1000), rec(path = TilesSim.TWINKLE, m = 4, sw = 4, sh = 4, sb = 120))) {
            val p = own { track(top, Backdrop.None) { tiles(r, 4) } }
            val tn = ((640L + r.tw - 1) / r.tw) * ((120L + r.th - 1) / r.th)
            val specks = r.sb * (192L + if (r.draw == TilesSim.DOT) 12L * r.m * r.sw * r.sh else 12L * r.tw * r.th)
            assertEquals(1024 + 4L * 76_800 + 128 * tn + (if (r.has(TilesSim.GLOW)) 10L * 76_800 else 0L) + specks, p.cost(), "the term, ${r.tw} × ${r.th}")
            val cache = ByteArray(16_000).also { c -> for ((o4, b) in p.records) b.copyInto(c, o4 * 4) }
            val v = model(true).validate(cache, p.at, IntArray(4), MotionSim.Op.PLAY, armed = true)
            assertEquals(p.cost(), model(true).cost(v as MotionSim.Prog), "the model's C, ${r.tw} × ${r.th}")
            Motion.play(p, 0, 34, 1, 0, IntArray(4), listOf(Motion.Drawing(Motion.BUDGET_CAP - p.cost())))
            val e = assertFailsWith<LintError> { Motion.play(p, 0, 34, 1, 0, IntArray(4), listOf(Motion.Drawing(Motion.BUDGET_CAP - p.cost() + 1))) }
            assertTrue("§7.12" in e.message!!, e.message)
        }
        val whole = Rect(0, 0, 640, 480)
        for ((side, sb) in listOf(2 to 17_969, 1 to 21_140)) {
            fun c(n: Int) = own { track(whole, Backdrop.None) { tiles(rec(sw = side, sh = side, sb = n), 4) } }.cost()
            assertTrue(c(sb) <= Motion.BUDGET_CAP && c(sb + 1) > Motion.BUDGET_CAP, "$side × $side dots: sb $sb is the largest taken (C ${c(sb)}, ${c(sb + 1)})")
        }
    }

    /** "The DSL never emits what the walk refuses" for TILES: a seeded random set of records and segments — each program
     *  the DSL builds, the model's walk takes on a bit-18 build with the DSL's C; the same bytes without bit 18 are 5. */
    @Test
    fun whatTheDslBuildsTheModelsWalkAccepts_13_3() {
        val r = java.util.Random(13_003)
        var built = 0; var refusedByDsl = 0
        val bad = ArrayList<String>()
        repeat(1200) { i ->
            fun v(lo: Int, hi: Int) = lo + r.nextInt(hi - lo + 1)
            val sides = intArrayOf(2, 4, 8)
            val sched = r.nextInt(3); val path = r.nextInt(4); val draw = if (path == TilesSim.TWINKLE || r.nextBoolean()) TilesSim.DOT else TilesSim.FRAGMENT
            val prog = try {
                // mostly sound flags (the fragment's NEW and no OLD), a tenth with bit 7 (5)
                val glow = if (r.nextBoolean()) TilesSim.GLOW or (if (r.nextBoolean()) TilesSim.GLOW_ALL else 0) else 0
                val flags = intArrayOf(0, TilesSim.TAKE, TilesSim.USE)[r.nextInt(3)] or glow or (if (r.nextInt(10) == 0) 0x80 else 0) or
                    (if (draw == TilesSim.FRAGMENT) TilesSim.LAND or TilesSim.NEW else (if (r.nextBoolean()) TilesSim.LAND or (if (r.nextBoolean()) TilesSim.NEW else 0) else 0) or
                        (if (r.nextBoolean()) TilesSim.OLD else 0))
                val rec = TileRecord(2000, sides[r.nextInt(3)], sides[r.nextInt(3)], flags, sched, path, draw, v(0, 300), v(0, 300), v(0, 255), v(0, 255),
                    v(0, 255), v(0, 255), if (sched == TilesSim.SWEEP) v(-128, 127) else if (sched == TilesSim.RADIAL) v(-3000, 3000) else 0,
                    if (sched == TilesSim.SWEEP) v(-128, 127) else if (sched == TilesSim.RADIAL) v(-3000, 3000) else 0, v(1, 255), v(1, 255), v(1, 255), v(0, 255),
                    v(1, 4), v(1, 4), if (path == TilesSim.TWINKLE) v(1, 4) else 1, if (r.nextBoolean()) 0x20 else 0, if (flags and TilesSim.GLOW != 0) v(1, 15) else 0, v(0, 2000),
                    IntArray(8) { k -> if (path == TilesSim.FLOCK || (path != TilesSim.TWINKLE && k < 6)) (if (path == TilesSim.RADIAL_PATH && k == 3) v(0, 4096)
                        else if (path == TilesSim.RADIAL_PATH && k == 5) v(0, 1) else v(-500, 500)) else 0 })
                val a = Rect(2 * r.nextInt(150), r.nextInt(200), 8 + r.nextInt(300), 8 + r.nextInt(250))
                own(land = r.nextBoolean()) { track(a, Backdrop.None) { if (r.nextInt(4) == 0) wait(v(1, 3)); tiles(rec, v(1, 12), seed = r.nextInt(65536),
                    lvl0 = v(0, 15), lvl1 = v(0, 15), ease = if (r.nextBoolean()) Ease.EaseOut else Ease.Linear, density = v(0, 260), stars = if (draw == TilesSim.FRAGMENT) 0 else v(0, 4), tau0 = v(0, 20), mixTag = r.nextBoolean()) } }
            } catch (e: LintError) { refusedByDsl++; return@repeat }
            val cache = ByteArray(16_000).also { c -> for ((o4, b) in prog.records) b.copyInto(c, o4 * 4) }
            val walked = model(true).validate(cache, prog.at, IntArray(4), MotionSim.Op.PLAY, armed = true)
            if (walked !is MotionSim.Prog) { bad += "#$i: the walk refuses ($walked) what the DSL built"; return@repeat }
            if (prog.cost() != model(true).cost(walked)) bad += "#$i: C ${prog.cost()} against the model's ${model(true).cost(walked)}"
            val without = model(false).validate(cache, prog.at, IntArray(4), MotionSim.Op.PLAY, armed = true)
            if (without != -5) bad += "#$i: without bit 18 the walk answers $without, not 5"
            built++
        }
        println("TilesDslTest random set: built $built, refused by the DSL $refusedByDsl")
        assertEquals(emptyList(), bad.take(20), "${bad.size} disagreements")
        assertTrue(built >= 500 && refusedByDsl >= 50, "built $built, refused $refusedByDsl")
    }

    private fun model(tiles: Boolean) = MotionSim(scaled = { true }, effects = { true }, flow = { true }, squeeze = { true }, burn = { true }, fall = { true }, tiles = { tiles })
}
