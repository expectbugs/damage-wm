package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.motion.Motion
import wm.damage.core.motion.Motion.Backdrop
import wm.damage.core.motion.Motion.Bolt
import wm.damage.core.motion.Motion.Ease
import wm.damage.core.motion.Motion.Mesh
import wm.damage.core.motion.Motion.Overlay
import wm.damage.core.motion.Motion.TileRecord
import wm.damage.core.sim.MotionSim
import wm.damage.core.sim.TilesSim
import wm.damage.core.wire.DamageMsg

/**
 * `FIRMWARE.md` §13.8 and §13.9 (DamageCaps bit 19): the DSL's LINES — both records and the segment laid out as §13.8
 * says, refused where the walk and the values refuse, its C equal to the model's (the third twin is `make_vectors.py`'s,
 * pinned by `v7-lines-budget`), and what it builds the model's walk takes, bit 18 armed or not; and TILES' streak, overlay
 * and bolt column (§13.3, §13.5, §13.8), which need both bits, the same.
 */
class LinesDslTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xdff), 0x7c)
    private val area = Rect(100, 60, 300, 200)
    private fun own(build: Motion.ProgramBuilder.() -> Unit) = Motion.program2(3000, fx, own = true, build = build)
    private val square = listOf(listOf(-20 to -20, 20 to -20, 20 to 20, -20 to 20))
    private val corners = listOf(Triple(-9, -9, 0), Triple(9, -9, 4), Triple(0, 9, -4))
    private fun contours(off4: Int = 2000, loops: List<List<Pair<Int, Int>>> = square, f: Int = 300, near: Int = 20, dist: Int = 300, vb: Int = 300, eye: Int = 0, tilt: Int = 0,
                         depth: Int = 0, cstep: Int = 0) = Mesh.contours(off4, loops, f, near, dist, vb, eye, tilt, depth, cstep)
    private fun boltRec(off4: Int = 2000, d: Int = 3, br: Int = 1, fl: Int = 2, hl: Int = 5, amp: Int = 100, vb: Int = 300, bd: Int = 0) = Bolt(off4, d, br, fl, hl, amp, vb, bd)

    /** §13.8's records and segment, byte by byte; the record is one of the program's tables, its read bytes (a MESH's padding
     *  not among them) in the first read range. */
    @Test
    fun theDslLaysLinesOutAsSection13_8Says() {
        assertContentEquals(LinesSimTest.mesh(listOf(-20, -20, 20, -20, 0, 20), listOf(1, 2, 3, 4), f = 500, near = 60, dist = -7, eye = 9, tilt = 40, depth = 12, cstep = 3, vb = 0x1234),
            Mesh.contours(2000, listOf(listOf(-20 to -20, 20 to -20, 0 to 20), listOf(1 to 2, 3 to 4)), 500, 60, -7, 0x1234, 9, 40, 12, 3).body, "CONTOURS")
        val e = Mesh.edges(2000, corners, listOf(0 to 1, 2 to 0), 500, 60, 700, 77, 9, 40)
        assertContentEquals(LinesSimTest.edges(listOf(-9, -9, 0, 9, -9, 4, 0, 9, -4), listOf(0, 1, 2, 0), f = 500, near = 60, dist = 700, eye = 9, tilt = 40, vb = 77), e.body, "EDGES")
        assertContentEquals(LinesSimTest.bolt(d = 5, br = 3, fl = 9, halo = 11, amp = 0x3210, bd = -4, vb = 0x4321), Bolt(2000, 5, 3, 9, 11, 0x3210, 0x4321, -4).bytes, "BOLT")
        val short = contours(loops = listOf(listOf(-20 to -20, 20 to -20, 0 to 20)))   // 34 B, padded to 36
        val prog = Motion.program2(3000, fx) { track(area, Backdrop.Level(0)) {
            mesh(short, 9, x = 150, y = 100, dx = -4, dy = 5, scale0 = 51, scale1 = 256, angle0 = -3, angle1 = 1024, lvl0 = 4, lvl1 = 15)
            bolt(boltRec(2100), 3, 40, 190, x = 140, y = 1, progress0 = 0, seed = 0x4321, mixTag = true, lvl1 = 9) } }
        fun seg(i: Int) = prog.bytes.copyOfRange(20 + 40 * i, 60 + 40 * i)
        assertContentEquals(LinesSimTest.seg(0, n = 9, src = 2000, xL = 150, y = 100, dxL = -4, dy = 5, lvl0 = 4, w0 = 51, w1 = 256, a0 = -3, a1 = 1024, h0 = 0), seg(0), "MESH's segment")
        assertContentEquals(LinesSimTest.seg(1, n = 3, src = 2100, xL = 140, y = 1, lvl1 = 9, w0 = 0, w1 = 4096, a0 = 40, a1 = 190, h0 = 0x4321, opt = 0x80), seg(1), "BOLT's segment")
        assertTrue(prog.tables.any { (o, t) -> o == 2000 && t.contentEquals(short.bytes) && t.size == 36 } && prog.tables.any { (o, _) -> o == 2100 }, "both records are tables")
        val range = prog.firstRange(IntArray(4))
        assertEquals(8000, range.first, "both records in the first read range")
        assertEquals(4 * 3200 + 33, own { track(area, Backdrop.New) { mesh(contours(3200, listOf(listOf(-20 to -20, 20 to -20, 0 to 20))), 6) } }.firstRange(IntArray(4)).last, "a MESH's padding is not read")
        assertEquals(4 * 3200 + 15, own { track(area, Backdrop.New) { bolt(boltRec(3200), 6, 9, 9) } }.firstRange(IntArray(4)).last, "BOLT's 16 B")
        val pl = own { track(area, Backdrop.New) { bolt(boltRec(), 6, 9, 9) } }.bytes
        assertEquals(0, pl[20 + 8].toInt() or pl[20 + 14].toInt(), "one rect set: xR and dxR 0")
    }

    /** What the walk refuses (5), the context's areas (2), the in-place rule (12) and §13.9's values (12), the DSL refuses. */
    @Test
    fun theDslRefusesWhatTheWalkAndTheValuesRefuse_13_8_13_9() {
        fun refused(what: String, block: () -> Unit) { assertFailsWith<LintError>(what) { block() } }
        for ((what, b) in listOf<Pair<String, () -> Any>>("f 0" to { contours(f = 0) }, "f 4,097" to { contours(f = 4097) }, "near 0" to { contours(near = 0) }, "eye 1,025" to { contours(eye = 1025) },
                "tilt 1,024" to { contours(tilt = 1024) }, "depth 32,768" to { contours(depth = 32_768) }, "a loop of 1" to { contours(loops = listOf(listOf(1 to 1))) }, "no loop" to { contours(loops = emptyList()) },
                "cstep 256" to { contours(cstep = 256) }, "vb 65,536" to { contours(vb = 65_536) }, "a coordinate past s16" to { contours(loops = listOf(listOf(0 to 0, 40_000 to 0))) },
                "no edge" to { Mesh.edges(2000, corners, emptyList(), 100, 9, 100, 9) }, "no vertex" to { Mesh.edges(2000, emptyList(), listOf(0 to 0), 100, 9, 100, 9) },
                "an index past the vertices" to { Mesh.edges(2000, corners, listOf(0 to 3), 100, 9, 100, 9) }, "d 0" to { boltRec(d = 0) }, "d 6" to { boltRec(d = 6) }, "br 4" to { boltRec(br = 4) },
                "fl 0" to { boltRec(fl = 0) }, "hl 16" to { boltRec(hl = 16) }, "amp 16,384" to { boltRec(amp = 16_384) }, "bd 17" to { boltRec(bd = 17) }, "a record past the largest cache" to { boltRec(off4 = 65_533) }))
            refused(what) { b() }
        val r = boltRec(); val m = contours()
        refused("scale 8,193") { own { track(area, Backdrop.New) { mesh(m, 8, scale1 = 8193) } } }
        own { track(area, Backdrop.New) { mesh(m, 8, scale1 = 8192) } }
        refused("progress 4,097") { own { track(area, Backdrop.New) { bolt(r, 8, 1, 1, progress1 = 4097) } } }
        refused("a level past 15") { own { track(area, Backdrop.New) { bolt(r, 8, 1, 1, lvl1 = 16) } } }
        val over = Ease.Table(500, intArrayOf(1000, 3000, 4500, 4096))
        refused("a scale its ease takes past 8,192") { own { track(area, Backdrop.New) { mesh(m, 4, ease = over, scale0 = 0, scale1 = 8000) } } }
        refused("backdrop none on its own") { own { track(area, Backdrop.None) { bolt(r, 8, 1, 1) } } }
        refused("a parameter on src") { own { track(area, Backdrop.New) { bolt(r, 8, 1, 1, prefs = listOf(Motion.Pref(0, Motion.Field.SRC))) } } }
        refused("a parameter on h0") { own { track(area, Backdrop.New) { bolt(r, 8, 1, 1, prefs = listOf(Motion.Pref(0, Motion.Field.H0))) } } }
        refused("a parameter on h1") { own { track(area, Backdrop.New) { mesh(m, 8, prefs = listOf(Motion.Pref(0, Motion.Field.H1))) } } }
        refused("an xR without per-lens areas") { own { track(area, Backdrop.New) { mesh(m, 8, xR = 3) } } }
        refused("a version-1 program") { Motion.program(3000) { track(area, Backdrop.Level(0)) { bolt(r, 8, 1, 1) } } }
        // §13.8's in-place rule: the in-place track still, moving, or waited out
        val inside = Rect(150, 100, 80, 40)
        for (to in listOf(96, 40)) {
            refused("LINES over SHRINK") { own { track(area, Backdrop.None) { shrink(6, w0 = 96, w1 = to) }; track(inside, Backdrop.Level(0)) { bolt(r, 6, 1, 1) } } }
            refused("LINES waiting it out") { own { track(area, Backdrop.None) { shrink(6, w0 = 96, w1 = to) }; track(inside, Backdrop.Level(0)) { wait(6); bolt(r, 6, 1, 1) } } }
            own { track(area, Backdrop.None) { shrink(6, w0 = 96, w1 = to) }; track(Rect(420, 100, 80, 40), Backdrop.Level(0)) { bolt(r, 6, 1, 1) } }
        }
        val p = own { track(area, Backdrop.New) { bolt(r, 8, 1, 1, prefs = listOf(Motion.Pref(0, Motion.Field.W1))) } }
        assertFailsWith<LintError>("P0 = 4,097 on w1") { Motion.play(p, 0, 34, 1, 0, intArrayOf(4097, 0, 0, 0), emptyList()) }
        val bound = Motion.program2(3000, fx) { track(area, Backdrop.Level(0)) { bolt(r, 8, 1, 1, prefs = listOf(Motion.Pref(0, Motion.Field.AUX0))) } }
        assertFailsWith<LintError>("RETARGET") { Motion.retarget(bound, 0, intArrayOf(5, 0, 0, 0)) }
    }

    /** §13.9: C is the track's 1,024 + m, its area's backdrop, and 512·Np + 128·Ne (MESH) or 256·Nb + 128·Ne (BOLT) + 320·vb;
     *  a waiting track's segments sum; equal to the model's; at the cap beside another instance taken, one over refused. */
    @Test
    fun theTermAtTheCapAndOneOver_13_9() {
        val a = 60_000L
        for ((what, want, p) in listOf(
                Triple("contours, flat", 512L * 4 + 128 * 4 + 320 * 300, own { track(area, Backdrop.New) { mesh(contours(), 6) } }),
                Triple("contours, deep", 512L * 8 + 128 * 12 + 320 * 9, own { track(area, Backdrop.New) { mesh(contours(depth = 1, vb = 9), 6) } }),
                Triple("edges", 512L * 4 + 128 * 2 + 320 * 65_5, own { track(area, Backdrop.New) { mesh(Mesh.edges(2000, corners, listOf(0 to 1, 1 to 2), 100, 9, 100, 655), 6) } }),
                Triple("bolt d 5, br 3", 256L * (33 + 27) + 128 * 3 * (32 + 24), own { track(area, Backdrop.New) { bolt(boltRec(d = 5, br = 3, vb = 0), 6, 1, 1) } }),
                Triple("bolt d 1, br 2", 256L * (3 + 6) + 128 * 3 * (2 + 4) + 320 * 300, own { track(area, Backdrop.New) { bolt(boltRec(d = 1, br = 2), 6, 1, 1) } }))) {
            val back = p.cost() - want - 1024
            assertTrue(back in listOf(4 * a, 5 * a, 3 * a, 2 * a, a), "$what: the backdrop's term, $back over $a px")
            val cache = ByteArray(16_000).also { c -> for ((o4, b) in p.records) b.copyInto(c, o4 * 4) }
            assertEquals(p.cost(), model(true).cost(model(true).validate(cache, p.at, IntArray(4), MotionSim.Op.PLAY, armed = true) as MotionSim.Prog), "the model's C, $what")
            Motion.play(p, 0, 34, 1, 0, IntArray(4), listOf(Motion.Drawing(Motion.BUDGET_CAP - p.cost())))
            assertTrue("§7.12" in assertFailsWith<LintError> { Motion.play(p, 0, 34, 1, 0, IntArray(4), listOf(Motion.Drawing(Motion.BUDGET_CAP - p.cost() + 1))) }.message!!)
        }
    }

    /** "The DSL never emits what the walk refuses" for LINES: a seeded random set — each program the DSL builds, the model's
     *  walk takes on a bit-19 build with bit 18 clear and with the DSL's C; the same bytes without bit 19 are 5; and what the
     *  DSL's own model draws of it raises nothing. */
    @Test
    fun whatTheDslBuildsTheModelsWalkAccepts_13_8() {
        val r = java.util.Random(13_008)
        var built = 0; var refusedByDsl = 0
        val bad = ArrayList<String>()
        repeat(1200) { i ->
            fun v(lo: Int, hi: Int) = lo + r.nextInt(hi - lo + 1)
            fun p() = v(-60, 60) to v(-60, 60)
            val prog = try {
                val a = Rect(2 * r.nextInt(150), r.nextInt(200), 8 + r.nextInt(300), 8 + r.nextInt(250))
                val rec = when (r.nextInt(3)) {
                    0 -> contours(loops = List(v(1, 3)) { List(v(1, 6)) { p() } }, f = v(1, 600), near = v(0, 60), dist = v(-50, 900), vb = v(0, 900), eye = v(0, 40), tilt = v(0, 1023), depth = v(0, 2) * 9, cstep = v(0, 4))
                    1 -> { val n = v(2, 7); Mesh.edges(2000, List(n) { Triple(v(-60, 60), v(-60, 60), v(-60, 60)) }, List(v(1, 9)) { r.nextInt(n) to r.nextInt(n + r.nextInt(12) / 11) }, v(1, 600), v(1, 60), v(-50, 900), v(0, 900), v(0, 40), v(0, 1023)) }
                    else -> boltRec(d = v(1, 5), br = v(0, 3), fl = v(1, 4), hl = v(0, 15), amp = v(0, 400), vb = v(0, 900), bd = v(-17, 17))
                }
                val ease = if (r.nextBoolean()) Ease.EaseOut else Ease.Linear
                val body: Motion.TrackBuilder.() -> Unit = {
                    if (r.nextInt(4) == 0) wait(v(1, 3))
                    if (rec is Mesh) mesh(rec, v(1, 12), ease, v(-9, 300), v(-9, 200), v(-20, 20), v(-20, 20), scale0 = v(0, 700), scale1 = v(0, 8300), angle0 = v(-2000, 2000), angle1 = v(-2000, 2000), lvl0 = v(0, 15), lvl1 = v(0, 15))
                    else bolt(rec as Bolt, v(1, 12), v(-9, 300), v(-9, 250), ease, v(-9, 300), v(-9, 200), v(-20, 20), v(-20, 20), progress0 = v(0, 4096), progress1 = v(0, 4200), lvl0 = v(0, 15), lvl1 = v(0, 15), seed = r.nextInt(65_536), mixTag = r.nextBoolean())
                }
                if (r.nextBoolean()) own { track(a, Backdrop.New, body) } else Motion.program2(3000, fx) { track(a, Backdrop.Level(v(0, 15)), body) }
            } catch (e: LintError) { refusedByDsl++; return@repeat }
            val cache = ByteArray(16_000).also { c -> for ((o4, b) in prog.records) b.copyInto(c, o4 * 4) }
            val walked = model(true).validate(cache, prog.at, IntArray(4), MotionSim.Op.PLAY, armed = true)
            if (walked !is MotionSim.Prog) { bad += "#$i: the walk refuses ($walked) what the DSL built"; return@repeat }
            if (prog.cost() != model(true).cost(walked)) bad += "#$i: C ${prog.cost()} against the model's ${model(true).cost(walked)}"
            val without = model(false).validate(cache, prog.at, IntArray(4), MotionSim.Op.PLAY, armed = true)
            if (without != -5) bad += "#$i: without bit 19 the walk answers $without, not 5"
            if (i % 40 == 0) { val panel = ByteArray(320 * 480) { (it * 31).toByte() }; Motion.endOnModel(prog, IntArray(4), ByteArray(16_000), panel, panel.copyOf(), left = i % 80 == 0) }
            built++
        }
        println("LinesDslTest random set: built $built, refused by the DSL $refusedByDsl")
        assertEquals(emptyList(), bad.take(20), "${bad.size} disagreements")
        assertTrue(built >= 500 && refusedByDsl >= 50, "built $built, refused $refusedByDsl")
    }

    // ------------------------------------------------------------------------------ TILES' streak, overlay and bolt column
    private val TL = TilesSim.TAKE or TilesSim.LAND
    private fun rec(schedule: Int = TilesSim.RANDOM, draw: Int = TilesSim.DOT, path: Int = TilesSim.FLOCK, flags: Int = TL, cx: Int = 0, cy: Int = 0, slag: Int = 0, vb: Int = 0,
                    overlay: Overlay? = null, sb: Int = 0, tw: Int = 4, th: Int = 4, g: Int = 0) =
        TileRecord(1900, tw, th, flags, schedule, path, draw, lift0 = 1, land0 = 3, cx = cx, cy = cy, slag = slag, vb = vb, sb = sb, g = g, overlay = overlay)
    private fun boltOver(rec: Bolt = boltRec(), dx: Int = 0, dy: Int = 0, xR: Int? = null, dxR: Int? = null, p0: Int = 0, p1: Int = 4096, lvl0: Int = 8, lvl1: Int = 15) =
        Overlay.bolt(1950, rec, 320, 0, 300, 199, dx, dy, xR, dxR, p0, p1, lvl0, lvl1, seed = 0x4321, mixTag = true)

    /** §13.8 the overlay: 40 B, verb 10, its steps, ease, table and prefs 0, named by `ov`; it and its record are tables of the
     *  program, inside the first read range; a streak's slag and `vb` at their places. */
    @Test
    fun theDslLaysTheOverlayAndTheStreakOut_13_3_13_8() {
        val o = boltOver(boltRec(3300), dx = 5, dy = -6, xR = 300, dxR = 7)
        assertContentEquals(LinesSimTest.seg(1, n = 0, src = 3300, xL = 320, xR = 300, y = 0, dxL = 5, dxR = 7, dy = -6, lvl0 = 8, lvl1 = 15, w0 = 0, w1 = 4096, a0 = 300, a1 = 199, h0 = 0x4321, opt = 0x80), o.bytes, "a BOLT's")
        val m = Overlay.mesh(1950, contours(), 320, 176, scale0 = 51, scale1 = 256, angle0 = -1024, angle1 = 1024, lvl0 = 15, lvl1 = 0)
        assertContentEquals(LinesSimTest.seg(0, n = 0, src = 2000, xL = 320, xR = 320, y = 176, lvl0 = 15, lvl1 = 0, w0 = 51, w1 = 256, a0 = -1024, a1 = 1024, h0 = 0), m.bytes, "a MESH's")
        val r = rec(draw = TilesSim.STREAK, slag = 9, vb = 0x1234, overlay = o)
        assertEquals(listOf(9, 0x9E, 0x07, 0x34, 0x12), listOf(23, 26, 27, 30, 31).map { r.bytes[it].toInt() and 0xFF }, "slag, ov 1950 and vb")
        val pl = Motion.program2(3000, fx, own = true) { track(area, Rect(120, 60, 300, 200), Backdrop.None) { tiles(r, 8) } }
        for ((off4, b) in listOf(1900 to r.bytes, 1950 to o.bytes, 3300 to o.rec.bytes)) assertTrue(pl.tables.any { (at, t) -> at == off4 && t.contentEquals(b) }, "the table at $off4")
        assertEquals(4 * 1900..4 * 3300 + 15, pl.firstRange(IntArray(4)), "from the tile record to the overlay's record")
        assertEquals(4 * 1700, own { track(area, Backdrop.None) { tiles(rec(overlay = Overlay.bolt(1700, boltRec(1800), 1, 1, 9, 9)), 8) } }.firstRange(IntArray(4)).first, "from an overlay before it")
    }

    /** §13.3, §13.5, §13.8: what the walk refuses of the three (5), the DSL refuses; no parameter sets TILES' seed. */
    @Test
    fun theDslRefusesWhatTheWalkRefusesOfTheThree_13_3_13_8() {
        fun refused(what: String, block: () -> Unit) { assertFailsWith<LintError>(what) { block() } }
        for ((what, b) in listOf<Pair<String, () -> Any>>("a streak with slag 0" to { rec(draw = TilesSim.STREAK) }, "slag without one" to { rec(slag = 1) }, "vb without one" to { rec(vb = 1) },
                "twinkle with a streak" to { rec(draw = TilesSim.STREAK, slag = 1, path = TilesSim.TWINKLE) }, "a bolt column alone" to { rec(TilesSim.BOLT_COLUMN) },
                "over a MESH" to { rec(TilesSim.BOLT_COLUMN, overlay = Overlay.mesh(1950, contours(), 9, 9)) }, "over a start that moves" to { rec(TilesSim.BOLT_COLUMN, overlay = boltOver(dy = 1)) },
                "a weight below 0" to { rec(TilesSim.BOLT_COLUMN, cx = -1, overlay = boltOver()) }, "an overlay past the largest cache" to { rec(overlay = Overlay.bolt(65_527, boltRec(), 1, 1, 1, 1)) },
                "an overlay at 0xFFFF" to { Overlay.bolt(0xFFFF, boltRec(), 1, 1, 1, 1) }, "an x past s16" to { Overlay.bolt(1950, boltRec(), 40_000, 1, 1, 1) }))
            refused(what) { b() }
        fun play(r: TileRecord, perLens: Boolean = false) = Motion.program2(3000, fx, own = true) {
            if (perLens) track(area, Rect(120, 60, 300, 200), Backdrop.None) { tiles(r, 8) } else track(area, Backdrop.None) { tiles(r, 8) } }
        for ((what, o) in listOf("a level past 15" to boltOver(lvl1 = 16), "a progress past 4,096" to boltOver(p1 = 4097), "a scale past 8,192" to Overlay.mesh(1950, contours(), 9, 9, scale0 = 8193)))
            refused(what) { play(rec(overlay = o)) }
        play(rec(overlay = boltOver(lvl0 = 15, lvl1 = 0)))
        refused("an xR on one rect set") { play(rec(overlay = boltOver(xR = 9))) }
        play(rec(TilesSim.BOLT_COLUMN, cy = 9, overlay = boltOver(xR = 9)), perLens = true)
        refused("a bolt column whose start moves on the right lens") { play(rec(TilesSim.BOLT_COLUMN, cy = 9, overlay = boltOver(xR = 9, dxR = 1)), perLens = true) }
        refused("a parameter on TILES' seed") { own { track(area, Backdrop.None) { tiles(rec(), 8, prefs = listOf(Motion.Pref(0, Motion.Field.H0))) } } }
    }

    /** A session's cache holds up to 256 KiB (`CfwModes.CACHE2_MAX_RIDERS`): records past the first 64 KiB, to its last word, are
     *  taken by the DSL and by the walk over a cache of that size. */
    @Test
    fun recordsPast64KiBAreTaken_13_3_13_8() {
        val last = boltRec(off4 = 65_532)
        val over = Overlay.bolt(50_000, last, 320, 0, 300, 199)
        val tile = TileRecord(40_000, 4, 4, TL, TilesSim.BOLT_COLUMN, TilesSim.FLOCK, TilesSim.DOT, lift0 = 1, land0 = 3, cy = 9, overlay = over)
        for (p in listOf(own { track(area, Backdrop.New) { mesh(contours(off4 = 30_000), 6) } }, own { track(area, Backdrop.None) { tiles(tile, 8) } })) {
            val c = ByteArray(256 * 1024).also { c -> for ((o4, b) in p.records) b.copyInto(c, o4 * 4) }
            assertTrue(model(true, tiles = true).validate(c, p.at, IntArray(4), MotionSim.Op.PLAY, armed = true) is MotionSim.Prog)
        }
    }

    /** §13.9: the designed programs' largest halves — Vector 3D (the logo's 162 points in contours of depth, 4 × 4, vb 1,024) and
     *  Lightning (d 5, three branches, GLOW, the bolt column, vb 256; 8 × 4 at 480), LAND counted — in both twins. */
    @Test
    fun theDesignedProgramsCosts_13_9() {
        val logo = List(16) { l -> List(if (l < 2) 11 else 10) { it to l } }                     // 162 points in 16 loops
        assertEquals(162, logo.sumOf { it.size })
        for ((want, h, vector) in listOf(Triple(3_552_000L, 352, true), Triple(4_616_960L, 480, true), Triple(5_372_160L, 352, false), Triple(6_043_904L, 480, false))) {
            val r = if (vector) rec(TilesSim.RADIAL, cx = 320, cy = 176, overlay = Overlay.mesh(1950, contours(loops = logo, vb = 1024, depth = 24, cstep = 4), 320, 176))
                else rec(TilesSim.BOLT_COLUMN, cx = 8, cy = 64, flags = TL or TilesSim.GLOW, g = 4, tw = if (h == 480) 8 else 4, overlay = boltOver(boltRec(d = 5, br = 3, vb = 256)))
            val p = Motion.program2(3000, fx, own = true, land = true) { track(Rect(0, 0, 640, h), Backdrop.None) { tiles(r, 18) } }
            assertEquals(want, p.cost(), "${if (vector) "Vector 3D" else "Lightning"} at $h, the DSL's")
            assertEquals(want, model(true, tiles = true).let { m -> m.cost(m.validate(cache(p), p.at, IntArray(4), MotionSim.Op.PLAY, armed = true) as MotionSim.Prog) }, "and the model's")
        }
    }

    /** "The DSL never emits what the walk refuses" for TILES with the three: a seeded random set — what it builds the model's
     *  walk takes on a build with both bits, with the DSL's C; without bit 19 the same bytes are 5. */
    @Test
    fun whatTheDslBuildsOfTheThreeTheWalkAccepts_13_3() {
        val r = java.util.Random(13_019)
        fun v(lo: Int, hi: Int) = lo + r.nextInt(hi - lo + 1)
        var built = 0; var refusedByDsl = 0; val bad = ArrayList<String>()
        repeat(800) { i ->
            val perLens = r.nextBoolean()
            val prog = try {
                val sched = v(0, 3); val streak = r.nextBoolean()
                val moves = if (sched == 3 && r.nextInt(8) > 0) 0 else v(0, 9)
                val xR = if (perLens) v(0, 300) else null; val dxR = if (perLens) moves else null
                val over = if (r.nextInt(3) == 0) Overlay.mesh(1950, contours(depth = v(0, 9), cstep = v(0, 2), vb = v(0, 500)), v(0, 300), v(0, 200), v(-9, 9), v(-9, 9), xR, dxR, scale1 = v(0, 8400), lvl1 = v(0, 15), angle1 = v(-900, 900))
                    else Overlay.bolt(1950, boltRec(d = v(1, 5), br = v(0, 3), vb = v(0, 500), bd = v(-16, 16)), v(0, 300), v(0, 200), v(0, 300), v(0, 200), moves, moves, xR, dxR, progress0 = v(0, 4200), lvl0 = v(0, 15), seed = v(0, 65_535), mixTag = r.nextBoolean())
                val rec = rec(sched, if (streak) TilesSim.STREAK else TilesSim.DOT, v(0, 2), cx = if (sched == 0) 0 else v(-1, 90), cy = if (sched == 0) 0 else v(0, 90), slag = if (streak) v(0, 9) else 0, vb = if (streak) v(0, 900) else 0,
                    sb = v(0, 900), overlay = if (sched == 3 || r.nextBoolean()) over else null, tw = listOf(4, 8)[v(0, 1)])
                if (rec.overlay == null && !streak) return@repeat
                Motion.program2(3000, fx, own = true, land = r.nextBoolean()) {
                    if (perLens) track(area, Rect(2 * v(0, 150), 60, 300, 200), Backdrop.None) { tiles(rec, v(1, 12), seed = 7, density = 256) } else track(area, Backdrop.None) { tiles(rec, v(1, 12), seed = 7, density = 256) } }
            } catch (e: LintError) { refusedByDsl++; return@repeat }
            val m = model(true, tiles = true)
            val walked = m.validate(cache(prog), prog.at, IntArray(4), MotionSim.Op.PLAY, armed = true)
            if (walked !is MotionSim.Prog) { bad += "#$i: the walk refuses ($walked) what the DSL built"; return@repeat }
            if (prog.cost() != m.cost(walked)) bad += "#$i: C ${prog.cost()} against the model's ${m.cost(walked)}"
            model(false, tiles = true).validate(cache(prog), prog.at, IntArray(4), MotionSim.Op.PLAY, armed = true).let { if (it != -5) bad += "#$i: without bit 19 the walk answers $it, not 5" }
            built++
        }
        println("LinesDslTest TILES set: built $built, refused by the DSL $refusedByDsl")
        assertEquals(emptyList(), bad.take(20), "${bad.size} disagreements")
        assertTrue(built >= 300 && refusedByDsl >= 50, "built $built, refused $refusedByDsl")
    }

    private fun cache(p: wm.damage.core.motion.MotionProgram) = ByteArray(16_000).also { c -> for ((o4, b) in p.records) b.copyInto(c, o4 * 4) }
    private fun model(lines: Boolean, tiles: Boolean = false) = MotionSim(scaled = { true }, effects = { true }, flow = { true }, squeeze = { true }, burn = { true }, fall = { true },
        tiles = { tiles }, lines = { lines })
}
