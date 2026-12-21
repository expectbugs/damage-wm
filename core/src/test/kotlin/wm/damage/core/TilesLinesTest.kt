package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import wm.damage.core.LinesSimTest.Companion.bolt
import wm.damage.core.LinesSimTest.Companion.cube
import wm.damage.core.LinesSimTest.Companion.mesh
import wm.damage.core.TilesSimTest.Companion.AREA
import wm.damage.core.TilesSimTest.Companion.BD_NONE
import wm.damage.core.TilesSimTest.Companion.GLOW
import wm.damage.core.TilesSimTest.Companion.LAND
import wm.damage.core.TilesSimTest.Companion.NEW
import wm.damage.core.TilesSimTest.Companion.OLD
import wm.damage.core.TilesSimTest.Companion.OWN
import wm.damage.core.TilesSimTest.Companion.PIC
import wm.damage.core.TilesSimTest.Companion.PROG4
import wm.damage.core.TilesSimTest.Companion.REC4
import wm.damage.core.TilesSimTest.Companion.TAB4
import wm.damage.core.TilesSimTest.Companion.TAG
import wm.damage.core.TilesSimTest.Companion.TAKE
import wm.damage.core.TilesSimTest.Companion.TL
import wm.damage.core.TilesSimTest.Companion.USE
import wm.damage.core.TilesSimTest.Companion.prog2
import wm.damage.core.TilesSimTest.Companion.rec
import wm.damage.core.TilesSimTest.Companion.table
import wm.damage.core.TilesSimTest.Companion.track
import wm.damage.core.TilesSimTest.Companion.trackPL
import wm.damage.core.TilesSimTest.Companion.wait
import wm.damage.core.TilesSimTest.Rig
import wm.damage.core.TilesSpecksTest.SpeckOracle
import wm.damage.core.geom.Rect
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes

/**
 * `FIRMWARE.md` §13.5, §13.7 and §13.8 with both bits (18 and 19), through the simulator against the text's oracles
 * ([SpeckOracle], [LinesOracle]): TILES' streak (its tail, its depth on both ends, `vb`'s stop part-way), the overlay (its
 * walk with every eased value at every j, its picture after the specks at TILES' j with the clock τ, its own seed) and the
 * bolt-column schedule (each lens's own channel) — at every step on both lenses, each rule alone, the fold and the budget.
 */
class TilesLinesTest {

    /** §13.10: a build without bit 19 refuses each of the three (5); with it each is taken. */
    @Test
    fun eachPieceNeedsBit19_13_10() {
        for ((what, r, ov) in listOf(Triple("the streak", streak(), null), Triple("an overlay MESH", tile(), ovMesh()), Triple("an overlay BOLT", tile(), ovBolt()), Triple("the bolt column", column(), ovBolt())))
            for ((features, want) in listOf(0x17FDFF to 5, 0x1FFDFF to 0, 0x17FDFF - (1 shl 16) + (1 shl 19) to 0, 0x1FFDFF - (1 shl 18) to 5))
                assertEquals(want, why(r, ov, features = features), "$what on features 0x${features.toString(16)}")
    }

    /** §13.3's rules that need bit 19 to be met: slag with and without a streak, `vb` without one, twinkle's draw, the bolt
     *  column's weights and overlay, each alone (5), each edge taken. */
    @Test
    fun theRecordsRulesAreEach5Alone_13_3() {
        for ((what, r, ov) in listOf(Triple("slag 1", streak(slag = 1), null), Triple("slag 255", streak(slag = 255), null), Triple("vb 65,535 over a small area", streak(vb = 20_000, sb = 3), null), Triple("vb 0", streak(vb = 0), null),
                Triple("weights 0", column(cx = 0, cy = 0), ovBolt()), Triple("weights 32,767", column(cx = 32_767, cy = 32_767), ovBolt()), Triple("a sweep with an overlay", tile(form = 1), ovBolt()),
                Triple("a bolt column over a streak", column(form = 3 or STREAK, slag = 2, vb = 50), ovBolt()), Triple("dxR, not read on one rect set", column(), ovBolt(dxR = 5))))
            assertEquals(0, why(r, ov), what)
        for ((what, r, ov) in listOf(Triple("a streak with slag 0", streak(slag = 0), null), Triple("slag without a streak", tile(slag = 1), ovBolt()), Triple("vb without a streak", tile(vb = 1), ovBolt()),
                Triple("twinkle with a streak", streak(path = 3), null), Triple("draw 3", tile(form = 0x30), null), Triple("cx −1", column(cx = -1), ovBolt()), Triple("cy −1", column(cy = -1), ovBolt()),
                Triple("a bolt column with no overlay", column(), null), Triple("with a MESH", column(), ovMesh()), Triple("its start moving in x", column(), ovBolt(dxL = 1)), Triple("in y", column(), ovBolt(dy = -1))))
            assertEquals(5, why(r, ov), what)
        // per lens the right start's own offset counts
        assertEquals(5, why(column(), ovBolt(dxR = 5), perLens = true), "its start moving on the right lens")
        assertEquals(0, why(column(), ovBolt(), perLens = true), "still on both lenses")
        assertEquals(0, why(tile(), ovBolt(dxL = 3, dxR = 5, dy = 1), perLens = true), "another schedule's start moves")
    }

    /** §13.8 the overlay segment, each rule alone (5): the verb, the kind, its steps, ease, table and prefs, the reserved
     *  bytes, opt, h1 and the anchor; the segment and its record inside the cache and well formed; a LINES segment's other fields. */
    @Test
    fun theOverlaySegmentsRulesAreEach5Alone_13_8() {
        fun with(i: Int, v: Int, k: Int = 1) = (if (k == 1) ovBolt() else ovMesh()).let { o -> o.first.copyOf().also { it[i] = v.toByte() } to o.second }
        for (k in 0..1) {
            for ((what, i, v) in listOf(Triple("verb 9", 0, 9), Triple("verb 11", 0, 11), Triple("steps 1", 1, 1), Triple("ease 1", 2, 1), Triple("kind 2", 3, 2), Triple("table", 22, 1), Triple("table's high byte", 23, 1),
                    Triple("byte 21", 21, 1), Triple("h1", 26, 1), Triple("h1's high byte", 27, 1), Triple("the anchor", 28, 1), Triple("byte 29", 29, 1), Triple("pref0", 30, 0x80), Triple("pref0, not a use", 30, 1),
                    Triple("pref1", 31, 0x88)) + (0..6).map { Triple("opt bit $it", 20, 1 shl it) })
                assertEquals(5, why(tile(), with(i, v, k)), "kind $k: $what")
            assertEquals(0, why(tile(), with(20, 0x80, k)), "kind $k: opt bit 7")
        }
        assertEquals(5, why(tile(), ovBolt(r = bolt(fl = 0))), "its BOLT record refused")
        assertEquals(5, why(tile(), ovMesh(r = mesh(listOf(3, 3)))), "its MESH record refused")
        assertEquals(5, why(tile(), ovBolt(r = mesh(listOf(3, 3, 4, 4)))), "a MESH's record under kind 1")
        assertEquals(5, why(tile(), ovBolt(src = 0x3FFF)), "its record past the cache")
        // the segment's place: its last byte the cache's, and a word past it
        for ((at, want) in listOf(16_374 to 0, 16_375 to 5, 0xFFFE to 5)) Rig(BOTH).run {
            val (s, r) = ovBolt()
            write(OREC4, r); write(REC4, tile().also { TilesSimTest.u16(at).copyInto(it, 26) })
            write(16_374, s + ByteArray(0)); write(PROG4, prog(6))
            assertEquals(want, start(), "an overlay at off4 $at")
        }
    }

    /** §13.8: the overlay's eased values are decided at TILES' walk over every j = 0..n of TILES' own ease (which rises
     *  from 0 to 4,096, so its ends are the two values) — a level past 0..15, a scale past 0..8,192, a progress past 0..4,096
     *  refuses the record (5). */
    @Test
    fun theOverlaysEasedValuesAreTheWalks_13_8() {
        for ((what, want, ov) in listOf(Triple("lvl1 16", 5, ovBolt(lvl1 = 16)), Triple("lvl0 16", 5, ovMesh(lvl0 = 16)), Triple("a falling level", 0, ovBolt(lvl0 = 15, lvl1 = 0)), Triple("scale 8,192", 0, ovMesh(w0 = 0, w1 = 8192)),
                Triple("scale 8,193", 5, ovMesh(w1 = 8193)), Triple("scale from 8,193", 5, ovMesh(w0 = 8193, w1 = 0)), Triple("progress 4,096", 0, ovBolt(w0 = 0, w1 = 4096)), Triple("progress 4,097", 5, ovBolt(w1 = 4097)),
                Triple("4,097 to 0", 5, ovBolt(w0 = 4097, w1 = 0)), Triple("4,097 as a scale", 0, ovMesh(w0 = 4097, w1 = 4097))))
            assertEquals(want, why(tile(), ov), what)
    }

    /** §13.7's streak at every step on both lenses: the line from Q(a_t) to Q(a) on each path, old, new and star specks,
     *  a slag the age holds and one it does not, depth on both ends, over standing tiles, max-blended. */
    @Test
    fun theStreakIsTheTextsOnBothLensesAtEveryStep_13_7() {
        val flags = TL or OLD or NEW
        for (c in listOf(
                Case("flock, slag 1", streak(flags = flags, slag = 1, p = intArrayOf(48, 24, 6, 40, 20, 60, 500, 900)), stars = 6),
                Case("flock, slag 8, depth 1", streak(flags = flags or GLOW, g = 3, slag = 8, dep = 0x16, p = intArrayOf(40, 20, 9, 30, 25, 90, -700, 400)), stars = 9, lvl1 = 5),
                Case("drift, slag 3, depth 2", streak(flags = flags, path = 1, slag = 3, dep = 0x2F, p = intArrayOf(40, -30, 900, 3, 60, 70, 0, 0)), stars = 8),
                Case("radial out, slag 2", streak(flags = flags, path = 2, slag = 2, dep = 0x29, p = intArrayOf(48, 24, 90, 400, 30, 0, 0, 0)), stars = 20),
                Case("radial in, slag 255", streak(flags = flags, path = 2, slag = 255, dep = 0x13, p = intArrayOf(48, 24, 60, 300, 30, 1, 0, 0)), stars = 20),
                Case("8 × 2 tiles, density 128, τ0 3", streak(flags = flags, tw = 8, th = 2, path = 1, slag = 4, p = intArrayOf(90, 60, 100, 0, 0, 0, 0, 0)), density = 128, stars = 3, tau0 = 3),
                Case("USE with nothing taken", streak(flags = USE or LAND or OLD or NEW, path = 1, slag = 4, p = intArrayOf(90, 60, 100, 0, 0, 0, 0, 0))),
                // §13.2's clamp: a head past ±2^24 bends the line it is one end of
                Case("a head at the clamp", streak(flags = flags, path = 1, slag = 1, life = 250, nlife = 250, land0 = 200, p = intArrayOf(32_767, 18_000, 32_767, 0, 0, 0, 0, 0)), n = 9, sb = 40)))
            assertTrue(run(c).streaks > 60, "${c.what} drew")
    }

    /** §13.7: once 16·vb visits have been made no streak visit is made this step — part-way through a streak, the later
     *  specks counted still, the overlay's own visits not touched; the next step counts afresh. */
    @Test
    fun vbStopsTheStepsStreaksPartWay_13_7() {
        val r = { vb: Int -> streak(flags = TL or OLD or NEW, path = 1, slag = 3, vb = vb, p = intArrayOf(90, 40, 900, 0, 0, 0, 0, 0)) }
        val whole = run(Case("vb enough", r(4000), stars = 5))
        for (vb in listOf(0, 1, 2, 3, 7, 40)) {
            val got = run(Case("vb $vb", r(vb), stars = 5, ov = ovBolt(vb = 9)))
            assertTrue(got.most == 16L * vb && whole.most > 16 * 40, "vb $vb is met: ${got.most}")
        }
        // the visits a streak makes off its pixels count: every tile standing but a few
        run(Case("over standing tiles", r(6).also { it[8] = 0; TilesSimTest.u16(2).copyInto(it, 4) }, stars = 40))
    }

    /** §13.8's overlay at every step on both lenses: a MESH and a BOLT over the specks and on no standing tile, at TILES'
     *  E(j), its clock τ (from τ0), its own seed (with and without the tag), its level falling, per lens and with `bd`, its own
     *  `vb`, drawn still when `sb` has stopped the specks. */
    @Test
    fun theOverlayIsTheTextsOnBothLensesAtEveryStep_13_8() {
        val dots = { sb: Int -> tile(flags = TL or OLD or NEW, sb = sb, p = intArrayOf(48, 24, 6, 40, 20, 60, 500, 900)) }
        for (c in listOf(
                Case("a cube, turning, eye 5", dots(900), stars = 5, ov = ovMesh(r = cube(f = 220, dist = 200, near = 30, eye = 5, tilt = 80), a1 = 300, w1 = 400, xL = 40, dxL = 12, dy = -4)),
                Case("contours, fading", dots(900), ov = ovMesh(r = mesh(listOf(-20, -14, 20, -14, 20, 14, -20, 14), f = 300, dist = 300, near = 9, depth = 9, cstep = 1), lvl0 = 14, lvl1 = 0, a0 = 100, a1 = -90)),
                Case("a bolt, bd 4, fl 2 from τ0 7", dots(900), tau0 = 7, ov = ovBolt(r = bolt(d = 4, br = 3, fl = 2, halo = 9, amp = 160, bd = 4), w0 = 500, lvl0 = 15, lvl1 = 6)),
                Case("its seed with the tag", dots(900), ov = ovBolt(opt = 0x80, h0 = 0x77, r = bolt(d = 5, br = 2, fl = 1, halo = 3, amp = 200))),
                Case("no speck left (sb 0)", dots(0), ov = ovBolt(r = bolt(d = 3, br = 1, fl = 1, halo = 15, amp = 90))),
                Case("its own vb", dots(40), ov = ovBolt(vb = 5)),
                Case("a level of 0", dots(40), ov = ovBolt(lvl0 = 0, lvl1 = 0)),
                Case("per lens", dots(500), rects = AREA to Rect(118, 100, 96, 48), ov = ovBolt(xL = 48, xR = 30, dxL = 9, dxR = -20, dy = 5, r = bolt(d = 4, br = 1, fl = 3, halo = 7, amp = 130, bd = -3))),
                Case("per lens, a mesh", dots(500), rects = AREA to Rect(92, 100, 96, 48), ov = ovMesh(xL = 48, xR = 70, dxL = 9, dxR = -20, a1 = 200)),
                Case("after a streak", streak(flags = TL or OLD or NEW, vb = 30, path = 1, p = intArrayOf(90, 40, 900, 0, 0, 0, 0, 0)), ov = ovBolt(r = bolt(d = 4, br = 2, fl = 1, halo = 7, amp = 130))),
                Case("a table's ease", dots(200), ease = 2, ov = ovBolt(dxL = 30, dy = 9, w0 = 0, lvl0 = 15, lvl1 = 3))))
            assertTrue(run(c).overlay > 30 || c.what == "a level of 0", "${c.what} drew")
    }

    /** §13.5's bolt column on both lenses at every step: tiles lift and land by their distance from the channel at phase 0 and
     *  whole (the drawn bolt flickers and grows), the right lens's channel after `bd`; rows no segment meets last (ζ 4,095). */
    @Test
    fun theBoltColumnIsTheTextsOnBothLenses_13_5() {
        val sizes = HashSet<Int>()
        for (c in listOf(
                Case("down the area, by distance", column(cx = 0, cy = 60, span = 9, lspan = 9), ov = ovBolt(r = bolt(d = 4, br = 2, fl = 1, halo = 5, amp = 200, bd = 6), w0 = 0)),
                Case("top to bottom, then outward", column(cx = 40, cy = 25, span = 12, lspan = 7, jit = 2), ov = ovBolt(r = bolt(d = 5, br = 0, fl = 2, halo = 0, amp = 90), xL = 60, a0 = 20)),
                Case("the channel over the middle rows alone", column(cx = 0, cy = 90, span = 8, lspan = 8, tw = 8, th = 2), ov = ovBolt(y = 14, a1 = 31, r = bolt(d = 3, amp = 60))),
                Case("a channel across", column(cx = 9, cy = 200, span = 9, lspan = 9), ov = ovBolt(xL = 3, y = 24, a0 = 92, a1 = 20, r = bolt(d = 5, amp = 180, bd = -16))),
                Case("per lens", column(cx = 10, cy = 40, span = 9, lspan = 9), rects = AREA to Rect(120, 100, 96, 48), ov = ovBolt(xL = 20, xR = 80, r = bolt(d = 4, amp = 120, bd = 2))),
                Case("its seed with the tag", column(cx = 0, cy = 60, span = 9, lspan = 9), ov = ovBolt(opt = 0x80, r = bolt(d = 5, amp = 300))),
                Case("off the area", column(cx = 0, cy = 20, span = 6, lspan = 6), ov = ovBolt(xL = -300, y = -90, a0 = 900, a1 = 200, r = bolt(d = 2, amp = 9))))) {
            run(c); sizes += c.hashCode()
        }
        assertEquals(7, sizes.size)
    }

    /** §13.3's clock and §7.2's fold with all three: through a leading and a trailing WAIT (τ0 before the segment, τ0 + n after
     *  it), and from any drawn step to any later one, the step's picture is what drawing every step would leave. */
    @Test
    fun theClockAndTheFold_13_3_13_6() {
        val r = column(form = 3 or STREAK or (1 shl 2), flags = TL or OLD or NEW, cx = 5, cy = 60, span = 5, lspan = 6, jit = 1, slag = 2, vb = 60, sb = 400, dep = 0x24, p = intArrayOf(90, 40, 900, 0, 0, 0, 0, 0))
        val ov = ovBolt(r = bolt(d = 4, br = 2, fl = 2, halo = 7, amp = 130, bd = 3), lvl0 = 15, lvl1 = 5)
        for (arm in listOf(Arm.LEFT, Arm.RIGHT)) for (steps in listOf((1..11).toList(), listOf(1, 11), listOf(2, 5, 9), listOf(4, 6, 7, 11))) Rig(BOTH, arm).run {
            write(REC4, r); place(this, ov)
            write(PROG4, prog2(OWN, track(AREA, BD_NONE, wait(2), TilesSimTest.seg(7, h0 = 77, w0 = 256, w1 = 6, aux0 = 1), wait(2))))
            assertEquals(0, start())
            val o = oracle(r, AREA, ov, 6, perLens = false, sigma = 77, stars = 6)
            for (k in steps) {
                if (k > 1) step(k)
                val j = (k - 2).coerceIn(0, 7)
                same("$steps on $arm", o.picture((1 + j).toLong(), 15, arm == Arm.RIGHT, 4096 * j / 7), AREA, k)
            }
        }
    }

    /** §13.3, §13.8: an in half (USE, τ0 past the out half's steps, the same σ and overlay) goes on where the out half's last
     *  step left: its schedule, its overlay's flicker and its streaks run on. */
    @Test
    fun anInHalfRunsOn_13_3() {
        val out = column(flags = TAKE or OLD, cx = 0, cy = 60, span = 9, sb = 300); val inn = column(flags = USE or LAND or OLD or NEW, cx = 0, cy = 60, span = 9, land0 = 6, lspan = 6, sb = 300)
        val ov = ovBolt(r = bolt(d = 4, br = 2, fl = 3, halo = 7, amp = 130, bd = 3))
        for (arm in listOf(Arm.LEFT, Arm.RIGHT)) Rig(BOTH, arm).run {
            write(REC4, out); place(this, ov); write(PROG4, prog(5))
            assertEquals(0, start())
            for (k in 2..5) step(k)
            write(REC4 + 20, inn); write(PROG4 + 100, prog2(OWN, track(AREA, BD_NONE, TilesSimTest.seg(9, src = REC4 + 20, h0 = 77, w0 = 256, aux0 = 5))))
            now = 6000
            assertTrue(msg(CfwModes.motionPlay(1, 20, PROG4 + 100, TAG, 0, IntArray(4))), "the in half")
            val o = oracle(inn, AREA, ov, 9, perLens = false, sigma = 77, stars = 0, taken = true)
            for (k in 1..9) {
                if (k > 1) { now = 6000L + (k - 1) * 20; sim.conformanceWake(arm, now) }
                same("the in half on $arm", o.picture((5 + k).toLong(), 15, arm == Arm.RIGHT, 4096 * k / 9), AREA, k)
            }
        }
    }

    /** §13.3: the tile record, its overlay segment and that segment's record are in the read range — a write over any closes
     *  the instance, one just past the last does not. */
    @Test
    fun aWriteOverTheOverlayOrItsRecordClosesTheInstance_5_6() {
        for ((what, at, closes) in listOf(Triple("the overlay's first word", OV4, true), Triple("its last word", OV4 + 9, true), Triple("its record's first word", OREC4, true), Triple("its record's last word", OREC4 + 3, true),
                Triple("just past its record", OREC4 + 4, false))) Rig(BOTH).run {
            write(REC4, tile()); place(this, ovBolt()); write(PROG4, prog(6)); assertEquals(0, start(), what)
            write(at, ByteArray(4))
            assertEquals(closes, sim.motionForTest(arm).slots[0] == null, what)
        }
        // the overlay's segment and its record lie before the program and the record: the range starts at them
        for (at in listOf(2, 11)) Rig(BOTH).run {
            val (s, r) = ovBolt(src = 11)
            write(2, s.copyOf(36)); write(11, r)                      // two places, not overlapping: the segment at 2, its record at 12
            write(2, s); write(12, r)
            write(2, s.also { TilesSimTest.u16(12).copyInto(it, 4) }); write(REC4, tile().also { TilesSimTest.u16(2).copyInto(it, 26) }); write(PROG4, prog(6))
            assertEquals(0, start())
            write(if (at == 2) 2 else 15, ByteArray(4))
            assertTrue(sim.motionForTest(arm).slots[0] == null, "a write at $at")
        }
    }

    /** §13.9: a sum of exactly 8,000,000 with the streak's term, an overlay MESH's and BOLT's (each its own 1,024, its visits at
     *  24 u) and the bolt column's is taken, one unit more refused (12). */
    @Test
    fun eachTermAtTheCapAndOneOver_13_9() {
        val a = AREA.w * AREA.h; val fixed = 1024L + 4 * a + 128 * 24 * 12
        for ((what, term, r, ov) in listOf(
                B("the streak", 512L * 77 + 384 * 18_000, streak(sb = 77, vb = 18_000), null),
                B("an overlay MESH", 1024 + 512L * 24 + 128 * 12 + 384 * 18_000, tile(sb = 0), ovMesh(r = cube(vb = 18_000))),
                B("an overlay MESH of contours", 1024 + 512L * 8 + 128 * 12 + 384 * 18_000, tile(sb = 0), ovMesh(r = mesh(listOf(0, 0, 9, 0, 9, 9, 0, 9), depth = 4, vb = 18_000))),
                B("an overlay BOLT", 1024 + 256L * (33 + 27) + 128 * 3 * (32 + 24) + 384 * 18_000, tile(sb = 0), ovBolt(r = bolt(d = 5, br = 3, vb = 18_000))),
                B("the bolt column", 1024 + 256L * 17 + 128 * 3 * 16 + 384 * 18_000 + 256 * 17 + 16 * 16 * 12, column(sb = 0), ovBolt(r = bolt(d = 4, br = 0, vb = 18_000))))) {
            for ((sum, want) in listOf(8_000_000L to 0, 8_000_001L to 12)) {
                // the fillers beside the TILES track: WAIT tracks on a level backdrop, 1 u a px and 1,024 each
                val rest = sum - fixed - term - 7 * 1024; val rows = ((rest - 1) / 640).toInt(); val left = (rest - rows * 640L).toInt()
                val bands = (0 until 6).map { i -> (rows + i) / 6 }
                assertTrue(bands.all { it in 1..331 }, "$what: rows $rows")
                fun back(b: Rect) = track(b, 2, wait(6))
                val prog = prog2(OWN, *(listOf(track(AREA, BD_NONE, TilesSimTest.seg(6, w0 = 256))) + bands.map { back(Rect(0, 149, 640, it)) } + back(Rect(0, 0, left, 1))).toTypedArray())
                assertEquals(want, why(r, ov, prog = prog), "$what: C $sum")
            }
        }
    }

    /** A seeded random set of records with every piece, on both lenses at every step against the text. */
    @Test
    fun aRandomSetIsTheTexts_13_5_13_8() {
        val r = java.util.Random(1308)
        fun v(lo: Int, hi: Int) = lo + r.nextInt(hi - lo + 1)
        var streaks = 0L; var overlays = 0L
        repeat(70) { i ->
            val path = v(0, 3); val draw = if (path == 3) 0 else v(0, 1); val sched = v(0, 3)
            val flags = listOf(TAKE, TAKE, USE, 0)[v(0, 3)] or (if (r.nextInt(4) > 0) LAND or NEW else 0) or (if (r.nextInt(3) > 0) OLD else 0)
            val p = IntArray(8) { k -> if (path == 3 || (path != 0 && k > 5)) 0 else if (path == 2 && k == 3) v(0, 4096) else if (path == 2 && k == 5) v(0, 1) else if (k < 2) v(0, 95) else v(-90, 90) }
            val (tw, th) = listOf(4 to 4, 8 to 4, 2 to 8, 8 to 8)[v(0, 3)]
            val rec = rec(tw = tw, th = th, flags = flags, form = sched or (path shl 2) or (draw shl 4), lift0 = v(0, 3), land0 = v(0, 9), span = v(0, 12), jit = v(0, 3), lag = v(0, 4), lspan = v(0, 12),
                cx = if (sched == 3) v(0, 40) else if (sched == 0) 0 else v(-20, 90), cy = if (sched == 3) v(0, 90) else if (sched == 0) 0 else v(-20, 60), life = v(1, 12), nlife = v(1, 9), flight = v(1, 9), lv = v(0, 255),
                sw = v(1, 3), sh = v(1, 3), m = if (path == 3) v(1, 4) else 1, slag = if (draw == 1) v(1, 9) else 0, dep = v(0, 2) * 16 + v(0, 15), ov = if (sched == 3 || r.nextBoolean()) OV4 else 0xFFFF,
                sb = v(0, 600), vb = if (draw == 1) v(0, 200) else 0, p = p)
            val still = sched == 3
            val ov = if (still || r.nextBoolean()) ovBolt(xL = v(-9, 99), y = v(-9, 40), a0 = v(-9, 99), a1 = v(0, 60), dxL = if (still) 0 else v(-20, 20), dy = if (still) 0 else v(-20, 20), w0 = v(0, 4096), w1 = v(0, 4096), lvl0 = v(0, 15), lvl1 = v(0, 15),
                h0 = v(0, 65_535), opt = v(0, 1) * 0x80, r = bolt(d = v(1, 5), br = v(0, 3), fl = v(1, 4), halo = v(0, 15), amp = v(0, 300), bd = v(-16, 16), vb = v(0, 120)))
                else ovMesh(xL = v(0, 90), y = v(0, 40), dxL = v(-20, 20), dy = v(-20, 20), w0 = v(0, 600), w1 = v(0, 600), a0 = v(-900, 900), a1 = v(-900, 900), lvl0 = v(0, 15), lvl1 = v(0, 15),
                    r = if (r.nextBoolean()) cube(f = v(50, 400), dist = v(20, 300), near = v(1, 60), eye = v(0, 9), tilt = v(0, 1023), vb = v(0, 300))
                        else mesh(List(2 * v(2, 7)) { v(-30, 30) }, f = v(50, 400), dist = v(20, 300), near = v(1, 60), eye = v(0, 9), tilt = v(0, 1023), depth = v(0, 1) * v(0, 30), cstep = v(0, 3), vb = v(0, 300)))
            val got = run(Case("#$i", rec, n = v(1, 9), sigma = v(0, 65_535), density = v(0, 300).coerceAtMost(256), stars = v(0, 12), lvl1 = v(0, 15), tau0 = v(0, 12), ov = ov.takeIf { rec[26].toInt() and 0xFF == OV4 and 0xFF }))
            streaks += got.streaks; overlays += got.overlay
        }
        assertTrue(streaks > 3000 && overlays > 3000, "visits: streaks $streaks, overlays $overlays")
    }

    // ---------------------------------------------------------------------------------------------------------------
    private data class B(val what: String, val term: Long, val rec: ByteArray, val ov: Pair<ByteArray, ByteArray>?)
    private data class Case(val what: String, val rec: ByteArray, val ov: Pair<ByteArray, ByteArray>? = null, val n: Int = 7, val sigma: Int = 77, val density: Int = 256, val stars: Int = 0, val lvl1: Int = 15,
                            val tau0: Int = 0, val rects: Pair<Rect, Rect>? = null, val sb: Int = -1, val ease: Int = 0)
    private class Ran(val streaks: Long, val overlay: Long, val most: Long)

    private fun place(rig: Rig, ov: Pair<ByteArray, ByteArray>?) { ov?.let { (s, r) -> rig.write(OV4, s); rig.write(OREC4, r) } }

    private fun oracle(r: ByteArray, area: Rect, ov: Pair<ByteArray, ByteArray>?, n: Int, perLens: Boolean, sigma: Int, stars: Int, density: Int = 256, taken: Boolean = r[2].toInt() and TAKE != 0) =
        SpeckOracle(r, area, sigma, density, stars, PIC, PIC, taken,
            ov?.let { (s, o) -> SpeckOracle.Over(s, o, LinesOracle.u16(s, 24) xor (if (s[20].toInt() != 0) TAG else 0), perLens) })

    private fun Rig.same(what: String, want: IntArray, area: Rect, k: Int) {
        for (y in 0 until area.h) for (x in 0 until area.w) assertEquals(want[y * area.w + x], px(area.x + x, area.y + y), "$what: (${area.x + x}, ${area.y + y}) at step $k")
    }

    /** [c] played on both lenses from step 1 to n against the oracle; the visits it made. */
    private fun run(c: Case): Ran {
        var streaks = 0L; var overlay = 0L; var most = 0L
        val rec = c.rec.copyOf().also { if (c.sb >= 0) TilesSimTest.u16(c.sb).copyInto(it, 28); TilesSimTest.u16(if (c.ov == null) 0xFFFF else OV4).copyInto(it, 26) }
        val e = if (c.ease == 2) IntArray(c.n + 1) { if (it == 0) 0 else if (it == c.n) 4096 else 300 * it * it / 4 } else IntArray(c.n + 1) { 4096 * it / c.n }
        for (arm in listOf(Arm.LEFT, Arm.RIGHT)) Rig(BOTH, arm).run {
            write(REC4, rec); place(this, c.ov); write(TAB4, table(*e.drop(1).toIntArray()))
            val s = TilesSimTest.seg(c.n, h0 = c.sigma, w0 = c.density, w1 = c.stars, aux0 = c.tau0, lvl1 = c.lvl1, ease = c.ease, table = if (c.ease == 2) TAB4 else 0)
            write(PROG4, prog2(OWN, if (c.rects == null) track(AREA, BD_NONE, s) else trackPL(c.rects.first, c.rects.second, BD_NONE, s)))
            assertEquals(0, start(), c.what)
            val area = c.rects?.let { if (arm == Arm.LEFT) it.first else it.second } ?: AREA
            val o = oracle(rec, area, c.ov, c.n, c.rects != null, c.sigma, c.stars, c.density)
            for (k in 1..c.n) {
                if (k > 1) step(k)
                val lvl = 15 + (((c.lvl1 - 15) * e[k] + 2048) shr 12)
                same("${c.what} on $arm", o.picture((c.tau0 + k).toLong(), lvl, arm == Arm.RIGHT, e[k]), area, k)
                streaks += o.streakVisits; overlay += o.overVisits; most = maxOf(most, o.streakVisits)
            }
        }
        return Ran(streaks, overlay, most)
    }

    private fun prog(n: Int) = prog2(OWN, track(AREA, BD_NONE, TilesSimTest.seg(n, h0 = 77, w0 = 256)))

    /** The answer to a PLAY of a TILES track naming [r] at REC4 with [ov] (its `ov` field set when it is given). */
    private fun why(r: ByteArray, ov: Pair<ByteArray, ByteArray>?, features: Int = BOTH, table: IntArray? = null, perLens: Boolean = false, prog: ByteArray? = null): Int = Rig(features).run {
        write(REC4, r.copyOf().also { TilesSimTest.u16(if (ov == null) 0xFFFF else OV4).copyInto(it, 26) }); place(this, ov)
        table?.let { write(TAB4, table(*it)) }
        val s = TilesSimTest.seg(6, h0 = 77, w0 = 256, ease = if (table == null) 0 else 2, table = if (table == null) 0 else TAB4)
        write(PROG4, prog ?: prog2(OWN, if (perLens) trackPL(AREA, Rect(120, 100, 96, 48), BD_NONE, s) else track(AREA, BD_NONE, s)))
        start()
    }

    private companion object {
        const val BOTH = LinesSimTest.BOTH; const val OV4 = 800; const val OREC4 = 812; const val STREAK = 1 shl 4

        /** A tile record naming the overlay at OV4, its specks dots. */
        fun tile(flags: Int = TL or OLD, form: Int = 0, slag: Int = 0, vb: Int = 0, sb: Int = 200, p: IntArray = IntArray(8)) =
            rec(flags = flags, form = form, lift0 = 1, land0 = 4, span = 6, lag = 2, lspan = 6, jit = 2, life = 6, nlife = 5, flight = 3, lv = 0x4F, slag = slag, sb = sb, vb = vb, ov = OV4, p = p)
        fun streak(flags: Int = TL or OLD, path: Int = 0, slag: Int = 2, vb: Int = 3000, sb: Int = 600, dep: Int = 0, g: Int = 0, tw: Int = 4, th: Int = 4, life: Int = 6, nlife: Int = 5, land0: Int = 4, p: IntArray = IntArray(8)) =
            rec(tw = tw, th = th, flags = flags, form = STREAK or (path shl 2), lift0 = 1, land0 = land0, span = 6, lag = 2, lspan = 6, jit = 2, life = life, nlife = nlife, flight = 3, lv = 0x4F, slag = slag, dep = dep, g = g, sb = sb, vb = vb, p = p)
        fun column(cx: Int = 3, cy: Int = 40, form: Int = 3, flags: Int = TL or OLD, span: Int = 6, lspan: Int = 6, jit: Int = 0, land0: Int = 4, slag: Int = 0, vb: Int = 0, sb: Int = 200, dep: Int = 0, tw: Int = 4, th: Int = 4, p: IntArray = IntArray(8)) =
            rec(tw = tw, th = th, flags = flags, form = form, lift0 = 1, land0 = land0, span = span, lag = 2, lspan = lspan, jit = jit, cx = cx, cy = cy, life = 6, nlife = 5, flight = 3, lv = 0x4F, slag = slag, dep = dep, sb = sb, vb = vb, ov = OV4, p = p)

        /** An overlay: its segment (steps, ease and table 0) and its record at OREC4. */
        fun ovMesh(r: ByteArray = cube(f = 220, dist = 200, near = 30), xL: Int = 48, xR: Int = 0, y: Int = 24, dxL: Int = 0, dxR: Int = 0, dy: Int = 0, lvl0: Int = 15, lvl1: Int = 15, w0: Int = 256, w1: Int = 256, a0: Int = 0, a1: Int = 90) =
            LinesSimTest.seg(0, n = 0, src = OREC4, xL = xL, xR = xR, y = y, dxL = dxL, dxR = dxR, dy = dy, lvl0 = lvl0, lvl1 = lvl1, w0 = w0, w1 = w1, a0 = a0, a1 = a1, h0 = 0) to r
        fun ovBolt(r: ByteArray? = null, vb: Int = 200, src: Int = OREC4, xL: Int = 48, xR: Int = 0, y: Int = 0, dxL: Int = 0, dxR: Int = 0, dy: Int = 0, lvl0: Int = 15, lvl1: Int = 15, w0: Int = 4096, w1: Int = 4096, a0: Int = 40, a1: Int = 47,
                   h0: Int = 0x1234, opt: Int = 0) =
            LinesSimTest.seg(1, n = 0, src = src, xL = xL, xR = xR, y = y, dxL = dxL, dxR = dxR, dy = dy, lvl0 = lvl0, lvl1 = lvl1, w0 = w0, w1 = w1, a0 = a0, a1 = a1, h0 = h0, opt = opt) to (r ?: bolt(d = 4, br = 2, fl = 2, halo = 6, amp = 120, vb = vb))
    }
}
