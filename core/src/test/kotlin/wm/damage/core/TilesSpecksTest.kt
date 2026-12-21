package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import wm.damage.core.TilesSimTest.Companion.AREA
import wm.damage.core.TilesSimTest.Companion.BD_NONE
import wm.damage.core.TilesSimTest.Companion.LAND
import wm.damage.core.TilesSimTest.Companion.NEW
import wm.damage.core.TilesSimTest.Companion.OLD
import wm.damage.core.TilesSimTest.Companion.OWN
import wm.damage.core.TilesSimTest.Companion.PIC
import wm.damage.core.TilesSimTest.Companion.PROG4
import wm.damage.core.TilesSimTest.Companion.REC4
import wm.damage.core.TilesSimTest.Companion.TAKE
import wm.damage.core.TilesSimTest.Companion.TILES_BUILD
import wm.damage.core.TilesSimTest.Companion.TL
import wm.damage.core.TilesSimTest.Companion.USE
import wm.damage.core.TilesSimTest.Companion.prog
import wm.damage.core.TilesSimTest.Companion.prog2
import wm.damage.core.TilesSimTest.Companion.rec
import wm.damage.core.TilesSimTest.Companion.seg
import wm.damage.core.TilesSimTest.Companion.track
import wm.damage.core.TilesSimTest.Companion.trackPL
import wm.damage.core.TilesSimTest.Companion.wait
import wm.damage.core.TilesSimTest.Companion.why
import wm.damage.core.TilesSimTest.Rig
import wm.damage.core.geom.Rect
import wm.damage.core.motion.Motion
import wm.damage.core.motion.Motion.Backdrop
import wm.damage.core.motion.Motion.TileRecord
import wm.damage.core.sim.EffectsSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.sim.TilesSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.DamageMsg

/**
 * `FIRMWARE.md` §13.7 (DamageCaps bit 18), TILES' specks through the simulator, from §13's text alone: an oracle of the four
 * paths with each draw they take — flock, drift and radial (out and in, P5 0 and 1) with the dot and the fragment, twinkle
 * with the dot and m spots — for old, new and star specks, the keep test, the age windows and the level ramps, depth modes
 * 0–2 on the right lens with the left unshifted, over the tile pass, on both lenses at every step; `sb`'s stop (stars first,
 * then a tile's old speck before its new one; a speck of level 0 not counted); a program at the cap with specks drawn; the
 * clock through a track's WAITs; §13.2's sine table (its CRC-32 read from the table the model uses), sin, cos and sm; the
 * walk's random cx/cy (5), dep's D unread at mode 0, per-lens rects that differ (2), and LAND's copy at a first drawn step T.
 */
class TilesSpecksTest {

    /** §13.2: the model's own table — 257 entries whose 514 B (little-endian s16) have CRC-32 0x38A3AE55 — and sin, cos, sm. */
    @Test
    fun theSineTableSinCosAndSmAreSection13_2s() {
        assertEquals(257, TilesSim.SINE.size)
        assertEquals(0x38A3AE55L, crc(TilesSim.SINE), "the model's table")
        assertEquals(0x38A3AE55L, crc(SpeckOracle.TABLE), "the oracle's own table")
        for ((i, v) in listOf(0 to 0, 1 to 101, 2 to 201, 128 to 11_585, 171 to 14_206, 256 to 16_384)) assertEquals(v, TilesSim.SINE[i], "S[$i]")
        for (a in listOf(0L, 255L, 256L, 511L, 512L, 768L, 1023L, 1024L, -1L, 3000L, -700L, 1L shl 40)) {
            assertEquals(SpeckOracle.sn(a), TilesSim.sin(a), "sin($a)")
            assertEquals(SpeckOracle.cs(a), TilesSim.cos(a), "cos($a)")
        }
        assertEquals(0L, TilesSim.sm(0)); assertEquals(4096L, TilesSim.sm(4096)); assertEquals(2048L, TilesSim.sm(2048))
        for (u in 0L..4096L) assertEquals(SpeckOracle.smooth(u), TilesSim.sm(u), "sm($u)")
    }

    /** §13.7 at every step on both lenses, each path with each draw it takes, old, new and star specks, depth, density. */
    @Test
    fun theSpecksAreTheTextsOnBothLensesAtEveryStep_13_7() {
        val flock = intArrayOf(48, 24, 20, 40, 18, 200, 1000, 800)
        val drift = intArrayOf(12, -5, 3000, 40, 30, 90, 0, 0)
        val radOut = intArrayOf(48, 24, 600, 1000, 30, 0, 0, 0)
        val radIn = intArrayOf(10, 40, 300, 3000, 12, 1, 0, 0)
        val on = TL or OLD or NEW
        fun r(flags: Int = on, form: Int = 0, p: IntArray = IntArray(8), tw: Int = 4, th: Int = 4, life: Int = 6, nlife: Int = 5, flight: Int = 3,
              lv: Int = 0x2F, sw: Int = 1, sh: Int = 1, m: Int = 1, dep: Int = 0, sb: Int = 4000, lift0: Int = 1, land0: Int = 5) =
            rec(tw = tw, th = th, flags = flags, form = form, lift0 = lift0, land0 = land0, span = 40, jit = 2, lag = 2, lspan = 40, life = life,
                nlife = nlife, flight = flight, lv = lv, sw = sw, sh = sh, m = m, dep = dep, sb = sb, p = p)
        val dot = 0; val frag = 2 shl 4
        fun path(k: Int) = k shl 2
        val cases = listOf(
            Case("flock, dots 1 × 1, old, new and stars", r(p = flock), 14, 0x1234, stars = 6, lvl1 = 6),
            Case("flock, dots 4 × 4, depth 1 D 15, density 128", r(p = flock, sw = 4, sh = 4, dep = 0x1F, lv = 0xF5), 14, 0x2345, density = 128, stars = 3),
            Case("flock, the fragment", r(flags = TL or NEW, form = frag, p = flock, nlife = 6, flight = 4), 14, 0x3456),
            Case("drift, dots 2 × 3, depth 2 D 7", r(form = path(1), p = drift, sw = 2, sh = 3, dep = 0x27), 14, 0x4567, stars = 5, lvl1 = 9),
            Case("drift, the fragment, 8 × 4 tiles", r(flags = TL or NEW, form = path(1) or frag, p = drift, tw = 8, th = 4, nlife = 7), 14, 0x5678),
            Case("radial out (P5 0), dots, stars", r(form = path(2), p = radOut, sw = 2, sh = 2), 14, 0x6789, stars = 7),
            Case("radial in (P5 1), dots, depth 1 D 0", r(form = path(2), p = radIn, dep = 0x10, sw = 3, sh = 1), 14, 0x789A, stars = 4),
            Case("radial out, the fragment", r(flags = TL or NEW, form = path(2) or frag, p = radOut), 14, 0x89AB),
            Case("radial in, the fragment, depth 2 D 15", r(flags = TL or NEW, form = path(2) or frag, p = radIn, dep = 0x2F), 14, 0x9ABC),
            Case("twinkle m 1, dots 3 × 3", r(form = path(3), sw = 3, sh = 3), 14, 0xABCD, stars = 5),
            Case("twinkle m 4, 2 × 8 tiles, depth mode 0 with D 9 (unread)", r(form = path(3) or dot, tw = 2, th = 8, m = 4, dep = 0x09), 14, 0xBCDE, stars = 2),
            Case("life, nlife and flight 1, density 1", r(p = flock, life = 1, nlife = 1, flight = 1, lv = 0xF8), 10, 0xCDEF, density = 1, stars = 2),
            Case("density 0: stars alone, lvl to 0", r(form = path(1), p = drift), 10, 0x0F0F, density = 0, stars = 9, lvl1 = 0),
            Case("USE with nothing taken: no old speck", r(flags = USE or LAND or OLD or NEW, p = flock), 10, 0x1F1F),
            Case("τ0 9", r(form = path(2), p = radOut), 10, 0x2F2F, stars = 3, tau0 = 9),
            // kept_p is H3(σ, p, 3) & 255 < density: tile 2 (lit, lifting at step 1) at the density equal to its own value is not kept
            Case("the keep test's edge: tile 2's value as the density", rec(flags = on, lift0 = 1, land0 = 5, lag = 2, life = 6, nlife = 5, flight = 3,
                lv = 0x2F, sb = 4000, p = flock), 8, 0xD15C, density = EffectsSim.h3(0xD15C, 2, 3) and 255, stars = 2))
        for (c in cases) {
            val drawn = listOf(Arm.LEFT, Arm.RIGHT).map { run(c, it) }
            if (!c.what.startsWith("USE")) assertTrue(drawn.all { it > 0 }, "${c.what}: specks drew ($drawn)")
        }
    }

    /** §13.7: once `sb` specks have drawn no further speck draws this step — stars first, then tiles in index order, a tile's
     *  old speck before its new one; a speck whose level is 0 is not counted; sb above the count stops nothing. */
    @Test
    fun sbStopsTheStepsDrawWhereTheTextSays_13_7() {
        // lv 0x2F: every speck's level ≥ 1; lv 0x20 (hi 0, lo 2): young old specks, new specks near home and young stars are 0
        for ((lv, land0) in listOf(0x2F to 5, 0x20 to 9)) {
            val stars = 5; val n = 14; val sigma = 0x1357
            fun r(sb: Int) = rec(flags = TL or OLD or NEW, lift0 = 1, land0 = land0, span = 40, jit = 2, lag = 2, lspan = 40, life = 6, nlife = 5, flight = 3,
                lv = lv, sw = 2, sh = 2, sb = sb, p = intArrayOf(48, 24, 20, 40, 18, 200, 1000, 800))
            val o = SpeckOracle(r(0xFFFF), AREA, sigma, 256, stars, PIC, PIC, taken = true)
            var pick: Triple<Int, Int, Int>? = null              // (step, specks up to a tile's old speck whose new one follows, the step's count)
            for (k in 1..n) {
                o.picture(k.toLong(), 15, true)
                val d = o.drawn
                val i = (0 until d.size - 1).firstOrNull { !d[it].second && d[it + 1].second && d[it].first == d[it + 1].first }
                if (i != null) { pick = Triple(k, i + 1, d.size); break }
            }
            val (k, mid, total) = pick ?: error("lv $lv: no step draws a tile's old and new speck")
            assertTrue(total >= 2, "lv $lv: step $k draws $total")
            for (sb in listOf(0, 1, stars - 1, stars, stars + 1, mid, total - 1, total, total + 1)) run(Case("lv $lv, sb $sb (step $k: $total)", r(sb), n, sigma, stars = stars), Arm.RIGHT)
        }
    }

    /** §13.9 (one 1,024 a TILES track): a program of exactly 8,000,000 whose TILES track draws old specks of 2 × 2 dots over the
     *  top 120 rows is taken and draws the oracle's picture; one unit more is refused (12). */
    @Test
    fun aProgramAtTheCapDrawsItsSpecks_13_9() {
        val top = Rect(0, 0, 640, 120)
        val sb = 28_600
        val tiles = 4L * 76_800 + 128L * (160 * 30) + sb * 240L
        for ((target, want) in listOf(8_000_000L to 0, 8_000_001L to 12)) {
            val rest = target - tiles - 3 * 1024
            val w1 = ((rest - 1) / 360).toInt(); val rr = (rest - w1 * 360L).toInt()
            assertTrue(w1 in 1..640 && rr in 1..360, "fillers $w1 × 360 and $rr × 1")
            val r = rec(flags = TL or OLD, lift0 = 1, land0 = 4, span = 60, life = 3, lv = 0xF, sw = 2, sh = 2, sb = sb, p = intArrayOf(320, 60, 40, 30, 50, 100, 0, 0))
            val p = prog2(OWN, track(top, BD_NONE, seg(n = 4, w0 = 256, h0 = 0x0C0C)), track(Rect(0, 120, w1, 360), 2, wait(4)), track(Rect(0, 120, rr, 1), 1, wait(4)))
            Rig(TILES_BUILD).run {
                write(REC4, r); write(PROG4, p)
                assertEquals(want, start(), "C $target")
                if (want == 0) {
                    val o = SpeckOracle(r, top, 0x0C0C, 256, 0, PIC, PIC, taken = true)
                    var drew = 0
                    for (k in 1..4) {
                        if (k > 1) step(k)
                        val pic = o.picture(k.toLong(), 15, true); drew += o.drawn.size
                        for (y in 0 until top.h) for (x in 0 until top.w) assertEquals(pic[y * top.w + x], px(x, y), "($x, $y) at step $k")
                    }
                    assertTrue(drew > 100, "specks drawn: $drew")
                }
            }
        }
    }

    /** §13.3's clock: TILES draws at every step of its track, τ = τ0 through the leading WAITs and τ0 + n through the
     *  trailing ones. */
    @Test
    fun theClockRunsThroughTheTracksWaits_13_3() {
        val r = rec(flags = TL or OLD or NEW, lift0 = 1, land0 = 3, span = 30, jit = 1, lag = 1, lspan = 30, life = 4, nlife = 3, flight = 2, lv = 0x3F,
            sw = 2, sh = 1, sb = 4000, p = intArrayOf(48, 24, 20, 40, 18, 200, 1000, 800))
        for (arm in listOf(Arm.LEFT, Arm.RIGHT)) Rig(TILES_BUILD, arm).run {
            write(REC4, r)
            write(PROG4, prog2(OWN, track(AREA, BD_NONE, wait(2), seg(n = 4, h0 = 0x4242, w0 = 256, w1 = 3, aux0 = 2), wait(3))))
            assertEquals(0, start())
            val o = SpeckOracle(r, AREA, 0x4242, 256, 3, PIC, PIC, taken = true)
            for (k in 1..9) {
                if (k > 1) step(k)
                val j = (k - 2).coerceIn(0, 4)
                val pic = o.picture(2L + j, 15, arm == Arm.RIGHT)
                for (y in 0 until AREA.h) for (x in 0 until AREA.w) assertEquals(pic[y * AREA.w + x], px(AREA.x + x, AREA.y + y), "$arm ($x, $y) at step $k (τ ${2 + j})")
            }
        }
    }

    /** §13.3: random's cx and cy are 0 (else 5); dep's D is taken unread at mode 0; per-lens rects that differ in y, W or H are
     *  refused (2) at the areas, one size at two x taken. §7.3: a program whose own flag is LAND and whose first drawn step
     *  is its last takes no mask — LAND's copy replaces the tracks there. */
    @Test
    fun theWalksRulesTheSpecksMeet_13_3() {
        assertEquals(5, why(prog(), rec(cx = 1)), "random cx 1")
        assertEquals(5, why(prog(), rec(cy = -1)), "random cy −1")
        for (d in listOf(0x01, 0x09, 0x0F)) assertEquals(0, why(prog(w0 = 256), rec(flags = TL or OLD, dep = d)), "dep 0x${d.toString(16)}: mode 0, D unread")
        val a = Rect(100, 100, 96, 48)
        for ((right, want) in listOf(Rect(140, 100, 96, 48) to 0, Rect(100, 102, 96, 48) to 2, Rect(100, 100, 98, 48) to 2, Rect(100, 100, 96, 44) to 2))
            assertEquals(want, why(prog2(OWN, trackPL(a, right, BD_NONE, seg(w0 = 256))), rec(flags = TL or OLD, sb = 500)), "the right rect $right")
        for (n in listOf(1, 2)) Rig(TILES_BUILD).run {
            write(REC4, rec(flags = TL or OLD, land0 = 1, life = 2, lv = 0xF)); write(PROG4, prog(n = n, flags = OWN or 2, w0 = 256))
            assertEquals(0, start())
            if (n == 1) assertFalse(sim.tilesMaskTaken(arm), "T 1 under LAND: the copy, no mask") else assertTrue(sim.tilesMaskTaken(arm), "T 2: taken at step 1")
        }
    }

    /** §13.7 through the DSL's bytes, the model's walk and its paint from base step 0 (a fresh lens each step: TAKE then the
     *  step): an old picture (the base, the mask's) and a new one (the shadow) that differ, each path with the dot and (but
     *  twinkle) the fragment, both lenses, every step. */
    @Test
    fun aSpeckProgramTheDslBuildsDrawsTheOraclesPicture_13_7() {
        val fx = Motion.effects(DamageMsg.Caps(2, 0xdff), 0x7c)
        val area = Rect(120, 80, 100, 60)
        val oldPic = { x: Int, y: Int -> if ((x / 6 + y / 5) % 3 == 0) 0 else (x + 2 * y) % 16 }
        val newPic = { x: Int, y: Int -> if ((x / 4 + y / 7) % 2 == 0) 0 else (3 * x + y) % 16 }
        fun buf(pic: (Int, Int) -> Int) = ByteArray(320 * 480).also { b -> for (y in 0 until 480) for (x in 0 until 640) EffectsSim.setNib(b, 320, x, y, pic(x, y)) }
        val base = buf(oldPic); val shadow = buf(newPic)
        val ps = listOf(intArrayOf(50, 30, 20, 40, 18, 200, 1000, 800), intArrayOf(12, -5, 3000, 40, 30, 90, 0, 0), intArrayOf(50, 30, 600, 1000, 30, 0, 0, 0), IntArray(8))
        var drew = 0
        for (path in 0..3) for (draw in if (path == TilesSim.TWINKLE) listOf(TilesSim.DOT) else listOf(TilesSim.DOT, TilesSim.FRAGMENT)) {
            val frag = draw == TilesSim.FRAGMENT
            val rec = TileRecord(2000, 4, 4, if (frag) TilesSim.TAKE or TilesSim.LAND or TilesSim.NEW else TilesSim.TAKE or TilesSim.LAND or TilesSim.OLD or TilesSim.NEW,
                TilesSim.RANDOM, path, draw, lift0 = 1, land0 = 4, span = 40, jit = 1, lag = 2, lspan = 40, life = 5, nlife = 4, flight = 3, lv = 0x3E,
                sw = 2, sh = 2, m = if (path == TilesSim.TWINKLE) 3 else 1, dep = 0x1C, sb = 4000, p = ps[path])
            val prog = Motion.program2(3000, fx, own = true) { track(area, Backdrop.None) { tiles(rec, 10, seed = 0x5151, lvl0 = 12, lvl1 = 12, density = 200, stars = if (frag) 0 else 4) } }
            val o = SpeckOracle(rec.bytes, area, 0x5151, 200, if (frag) 0 else 4, oldPic, newPic, taken = true)
            val cache = ByteArray(65_536).also { c -> for ((o4, b) in prog.records) b.copyInto(c, o4 * 4) }
            val walked = model().validate(cache, prog.at, IntArray(4), MotionSim.Op.PLAY, armed = true) as MotionSim.Prog
            for (left in listOf(true, false)) for (k in 1..10) {
                val got = base.copyOf()
                model().paint(MotionSim.Instance(0, 0, 33, prog.at, walked, null, arrayOfNulls(walked.tracks.size)), k, got, 320, left, shadow, 0)
                val want = o.picture(k.toLong(), 12, !left); drew += o.drawn.size
                for (y in 0 until area.h) for (x in 0 until area.w)
                    assertEquals(want[y * area.w + x], EffectsSim.nib(got, 320, area.x + x, area.y + y), "path $path draw $draw left $left: (${area.x + x}, ${area.y + y}) at step $k")
            }
        }
        assertTrue(drew > 500, "specks drawn: $drew")
    }

    // ---------------------------------------------------------------------------------------------------------------

    private fun model() = MotionSim(scaled = { true }, effects = { true }, flow = { true }, squeeze = { true }, burn = { true }, fall = { true }, tiles = { true })

    private data class Case(val what: String, val rec: ByteArray, val n: Int, val sigma: Int, val density: Int = 256, val stars: Int = 0,
                            val lvl1: Int = 15, val area: Rect = AREA, val tau0: Int = 0)

    /** The segment's lvl0 is 15, eased linearly to lvl1: lvl(j) = 15 + (((lvl1 − 15)·⌊4096·j / n⌋ + 2048) >> 12). */
    private fun lvl(lvl1: Int, j: Int, n: Int) = 15 + (((lvl1 - 15) * ((4096L * j) / n).toInt() + 2048) shr 12)

    /** [c] played on [arm] from step 1 to n against the oracle at every pixel of its area; the specks the oracle drew. */
    private fun run(c: Case, arm: Arm): Int = Rig(TILES_BUILD, arm).run {
        write(REC4, c.rec); write(PROG4, prog(n = c.n, area = c.area, h0 = c.sigma, aux0 = c.tau0, w0 = c.density, w1 = c.stars, lvl1 = c.lvl1))
        assertEquals(0, start(), c.what)
        val o = SpeckOracle(c.rec, c.area, c.sigma, c.density, c.stars, PIC, PIC, taken = c.rec[2].toInt() and TAKE != 0)
        var specks = 0
        for (k in 1..c.n) {
            if (k > 1) step(k)
            val want = o.picture((c.tau0 + k).toLong(), lvl(c.lvl1, k, c.n), arm == Arm.RIGHT)
            specks += o.drawn.size
            for (y in 0 until c.area.h) for (x in 0 until c.area.w)
                assertEquals(want[y * c.area.w + x], px(c.area.x + x, c.area.y + y), "${c.what} on $arm: (${c.area.x + x}, ${c.area.y + y}) at step $k")
        }
        specks
    }

    private fun crc(t: IntArray): Long {
        val b = ByteArray(2 * t.size)
        t.forEachIndexed { i, v -> b[2 * i] = (v and 0xFF).toByte(); b[2 * i + 1] = ((v shr 8) and 0xFF).toByte() }
        return java.util.zip.CRC32().apply { update(b) }.value
    }

    /** §13.3–§13.7 from the text: the area's picture at τ on one lens — the tile pass over [old] (the base, the mask's) and
     *  [new] (the live shadow), then the specks; [taken]: the mask holds [old]'s lit tiles on this grid. The schedule's
     *  lift_p and land_p are the frame's oracle's ([TilesSimTest.Oracle]). The streak's line and the overlay ([over], drawn after
     *  the specks at E(j) = [picture]'s e with τ its clock) are [LinesOracle]'s. */
    internal class SpeckOracle(val r: ByteArray, val area: Rect, val sigma: Int, val density: Int, val stars: Int,
                               val old: (Int, Int) -> Int, val new: (Int, Int) -> Int, val taken: Boolean, val over: Over? = null) {
        private fun u8(i: Int) = r[i].toInt() and 0xFF
        private fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        val tw = u8(0); val th = u8(1); val flags = u8(2); val form = u8(3)
        val life = u8(16).toLong(); val nlife = u8(17).toLong(); val flight = u8(18).toLong(); val lv = u8(19)
        val sw = u8(20); val sh = u8(21); val m = u8(22); val dep = u8(24); val g = u8(25); val sb = u16(28)
        val P = LongArray(8) { u16(32 + 2 * it).toShort().toLong() }
        val path = (form shr 2) and 3; val draw = (form shr 4) and 3
        val cols = (area.w + tw - 1) / tw; val rows = (area.h + th - 1) / th
        private val scheds = listOf(false, true).map { right -> TilesSimTest.Oracle(r, area, sigma,
            if (form and 3 == 3) LinesOracle.column(over!!.seg, over.rec, over.sigma, rows, th, right, over.perLens) else emptyList()) }
        /** The overlay: its 40-B segment, its record, its σ, whether TILES' track is per lens. */
        class Over(val seg: ByteArray, val rec: ByteArray, val sigma: Int, val perLens: Boolean)
        /** The visits the last [picture]'s streaks and overlay made. */
        var streakVisits = 0L; var overVisits = 0L
        private fun has(b: Int) = flags and b != 0
        private fun litIn(pic: (Int, Int) -> Int, p: Int): Boolean {
            val c = p % cols; val rr = p / cols
            for (y in area.y + rr * th until minOf(area.y + (rr + 1) * th, area.bottom)) for (x in area.x + c * tw until minOf(area.x + (c + 1) * tw, area.right))
                if (pic(x, y) != 0) return true
            return false
        }
        /** The specks the last [picture] drew, in order: (key, new). */
        val drawn = ArrayList<Pair<Int, Boolean>>()

        fun picture(tau: Long, lvl: Int, right: Boolean, e: Int = 0): IntArray {
            drawn.clear()
            val sched = scheds[if (right) 1 else 0]
            val w = area.w; val out = IntArray(w * area.h)
            val standing = BooleanArray(cols * rows) { p -> taken && litIn(old, p) && tau < sched.lift(p) }
            for (y in 0 until area.h) for (x in 0 until w) {
                val p = (y / th) * cols + x / tw; val X = area.x + x; val Y = area.y + y
                out[y * w + x] = when {
                    standing[p] -> old(X, Y)
                    has(LAND) && tau >= sched.land(p) -> {
                        val v = new(X, Y); val a = tau - sched.land(p)
                        if (has(GLOW) && (has(GLOW_ALL) || litIn(new, p)) && a < g) v + ((15 - v) * (g - a).toInt()) / g else v
                    }
                    else -> 0
                }
            }
            fun ink(X: Long, Y: Long, v: Int) {
                if (X < area.x || X >= area.right || Y < area.y || Y >= area.bottom) return
                val x = (X - area.x).toInt(); val y = (Y - area.y).toInt()
                if (standing[(y / th) * cols + x / tw]) return
                out[y * w + x] = maxOf(out[y * w + x], v)
            }
            val streaks = LinesOracle.Pen(area, u16(30)) { x, y, v -> ink(x.toLong(), y.toLong(), v) }
            var count = 0
            fun emit(key: Int, p: Int, a: Long, l: Long, isNew: Boolean): Boolean {
                if (l <= 0) return true
                if (count == sb) return false
                count++; drawn += key to isNew
                val d = (dep and 15).toLong()
                val shift = if (!right) 0L else 16 * when ((dep shr 4) and 3) {
                    1 -> umod(EffectsSim.h3(sigma, key, 5), (2 * d + 1).toInt()) - d
                    2 -> -(d * Math.abs(a)) / (if (isNew) nlife else life)
                    else -> 0L
                }
                if (draw == 1) {
                    val from = positions(key, p, if (isNew) maxOf(a - u8(23), -nlife) else maxOf(a - u8(23), 0L), isNew, tau).single()
                    val to = positions(key, p, a, isNew, tau).single()
                    streaks.line(from.first + shift, from.second, to.first + shift, to.second, l.toInt())
                } else for ((qx, qy) in positions(key, p, a, isNew, tau)) {
                    val x = qx + shift
                    if (draw == 2) {
                        val c = p % cols; val rr = p / cols
                        val ox = area.x + (x shr 4) - tw / 2; val oy = area.y + (qy shr 4) - th / 2
                        for (dy in 0 until th) for (dx in 0 until tw) {
                            val sx = area.x + c * tw + dx; val sy = area.y + rr * th + dy
                            if (sx >= area.right || sy >= area.bottom) continue
                            val s = new(sx, sy)
                            if (s != 0) ink(ox + dx, oy + dy, s * l.toInt() / 15)
                        }
                    } else {
                        val ox = area.x + (x shr 4) - (sw - 1) / 2; val oy = area.y + (qy shr 4) - (sh - 1) / 2
                        for (dy in 0 until sh) for (dx in 0 until sw) ink(ox + dx, oy + dy, l.toInt())
                    }
                }
                return true
            }
            fun specks() {
            val hi = (lv and 15).toLong(); val lo = (lv shr 4).toLong()
            for (q in 0 until stars) {
                val key = 0x40000000 + q
                val a = (tau + umod(EffectsSim.h3(sigma, key, 1), life.toInt())) % life
                if (!emit(key, -1, a, ((hi * (life - a) + lo * a) / life) * lvl / 15, false)) return
            }
            for (p in 0 until cols * rows) {
                if ((EffectsSim.h3(sigma, p, 3) and 255) >= density) continue
                val ao = tau - sched.lift(p); val an = tau - sched.land(p)
                if (has(OLD) && taken && litIn(old, p) && ao >= 0 && ao < life && !emit(p, p, ao, (hi * (life - ao) + lo * ao) / life, false)) return
                if (has(NEW) && litIn(new, p) && an >= -nlife && an < 0 && !emit(p, p, an, (hi * (nlife + an) - lo * an) / nlife, true)) return
            }
            }
            specks()
            streakVisits = streaks.visits
            over?.let { o -> LinesOracle.Pen(area, LinesOracle.u16(o.rec, if (o.seg[3].toInt() == 0) 14 else 8)) { x, y, v -> ink(x.toLong(), y.toLong(), v) }.also {
                LinesOracle.step(it, o.seg, o.rec, e, tau, o.sigma, right, o.perLens); overVisits = it.visits } }
            return out
        }

        private fun positions(key: Int, p: Int, a: Long, isNew: Boolean, tau: Long): List<Pair<Long, Long>> {
            val star = p < 0
            val h = EffectsSim.h3(sigma, key, 4)
            val c = if (star) 0 else p % cols; val rr = if (star) 0 else p / cols
            val hx = 16L * c * tw + 8 * tw; val hy = 16L * rr * th + 8 * th
            fun onArea(q: Int) = (16L * ((q and 0xFFFF) % area.w) + 8) to (16L * ((q ushr 16) % area.h) + 8)
            return when (path) {
                0 -> {
                    val cx = cl(16 * P[0] + ((16 * P[2] * cs(P[3] * tau)) shr 14)); val cy = cl(16 * P[1] + ((8 * P[2] * sn(2 * P[3] * tau)) shr 14))
                    val beta = (P[7] * sn(2 * P[3] * tau)) shr 14
                    val rx = (16 * P[4] * (4096 + beta)) shr 12; val ry = (16 * P[4] * (4096 - beta)) shr 12
                    val rho = (h and 4095).toLong(); val al = ((h ushr 12) and 1023).toLong()
                    val theta = al + ((tau * P[5] * (4096 + ((P[6] * (4096 - rho)) shr 12))) shr 12)
                    val tx = cl(cx + ((((rx * rho) shr 12) * cs(theta)) shr 14)); val ty = cl(cy + ((((ry * rho) shr 12) * sn(theta)) shr 14))
                    if (star) listOf(tx to ty) else {
                        val s = smooth(minOf(Math.abs(a), flight) * 4096 / flight)
                        listOf(cl(hx + (((tx - hx) * s) shr 12)) to cl(hy + (((ty - hy) * s) shr 12)))
                    }
                }
                1 -> {
                    val (bx, by) = if (star) onArea(EffectsSim.h3(sigma, key, 2)) else hx to hy
                    val k = 4096 + ((P[2] * ((h and 4095) - 2048)) shr 11); val phi = ((h ushr 16) and 1023).toLong(); val t = a * P[5] + phi
                    listOf(cl(bx + ((a * P[0] * k) shr 12) + ((P[4] * (sn(t) - sn(phi))) shr 14)) to
                        cl(by + ((a * P[1] * k) shr 12) - ((P[3] * a * a) shr 4) + ((P[4] * (cs(t) - cs(phi))) shr 15)))
                }
                2 -> {
                    val cx = 16 * P[0]; val cy = 16 * P[1]
                    val (bx, by) = if (!star) hx to hy else {
                        val q = EffectsSim.h3(sigma, key, 2); val rad = (16 * P[4] * (q and 4095)) shr 12
                        cl(cx + ((rad * cs((q ushr 12).toLong())) shr 14)) to cl(cy + ((rad * sn((q ushr 12).toLong())) shr 14))
                    }
                    val rX = bx - cx; val rY = by - cy
                    val outward = cl(bx + ((rX * P[2] * a * a) shr 12)) to cl(by + ((rY * P[2] * a * a) shr 12))
                    fun inward(l: Long) = (4096 - ((4096 - P[3]) * a * a) / (l * l)).let { f -> cl(cx + ((rX * f) shr 12)) to cl(cy + ((rY * f) shr 12)) }
                    listOf(when { P[5] == 0L && !isNew -> outward; P[5] == 0L -> inward(nlife); !isNew -> inward(life); else -> outward })
                }
                else -> {
                    val st = EffectsSim.h2(sigma, 0x7A11)
                    if (star) listOf(onArea(EffectsSim.h3(st, key, (tau * 4).toInt())))
                    else (0 until m).map { q ->
                        val gq = EffectsSim.h3(st, p, (tau * 4 + q).toInt())
                        (16L * (c * tw + (gq and (tw - 1))) + 8) to (16L * (rr * th + ((gq ushr 8) and (th - 1))) + 8)
                    }
                }
            }
        }

        companion object {
            const val GLOW = 0x20; const val GLOW_ALL = 0x40
            /** §13.2's table, computed here on its own: round(16,384·sin(π·i / 512)). */
            val TABLE = IntArray(257) { i -> Math.round(16_384.0 * StrictMath.sin(i * Math.PI / 512.0)).toInt() }
            fun sn(a: Long): Long {
                val x = Math.floorMod(a, 1024L).toInt(); val i = x % 256
                return when (x / 256) { 0 -> TABLE[i]; 1 -> TABLE[256 - i]; 2 -> -TABLE[i]; else -> -TABLE[256 - i] }.toLong()
            }
            fun cs(a: Long) = sn(a + 256)
            fun smooth(u: Long) = (((u * u) shr 12) * (12_288 - 2 * u)) shr 12
            fun cl(v: Long) = maxOf(-16_777_216L, minOf(16_777_216L, v))
            fun umod(x: Int, n: Int) = (x.toLong() and 0xFFFFFFFFL) % n
        }
    }
}
