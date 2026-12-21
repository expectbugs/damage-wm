package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Zl
import wm.damage.core.sim.EffectsSim
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg

/**
 * `FIRMWARE.md` §13.3–§13.6 (DamageCaps bit 18), TILES through the simulator, from §13's text alone: verb 9 on a build
 * with bit 18 (ruled: alone), the tile record's walk and the segment's rules in §13.9's order, OWN only, in place, the
 * values; an oracle of the grid, the mask's old-lit bit, the schedule (random, sweep, radial) and the tile pass (standing,
 * landed with GLOW, cleared) at every step; the mask's clears; the budget's TILES term at the cap. The specks (§13.7) are
 * [TilesSpecksTest]'s: no record here asks for one (OLD and NEW only with the density 0, S 0).
 */
class TilesSimTest {

    /** §13.10 (ruled): verb 9 needs bit 18 alone — 5 on every build without it, taken with it on any EFFECTS build. */
    @Test
    fun verb9NeedsBit18Alone_13_10() {
        for ((features, want) in listOf(0xDFF to 5, 0x3DFF to 5, 0x3FDFF to 5, 0x11FDFF to 5, 0x13FDFF to 5,
                TILES_BUILD to 0, 0xDFF or BIT18 to 0, 0x1FDFF or BIT18 to 0))
            assertEquals(want, why(prog(), rec(), features), "features 0x${features.toString(16)}")
    }

    /** §13.3's walk, each rule alone (5), in the table's order, with each rule's taken edge; §13.10: the streak, the bolt
     *  column, an overlay and slag refused without bit 19; `vb` 0 without streak (§13.3's table); the record inside the cache. */
    @Test
    fun theWalkRefusesEachRuleAlone_13_3() {
        val taken = listOf("tw·th 16 (2 × 8)" to rec(tw = 2, th = 8), "8 × 2" to rec(tw = 8, th = 2), "8 × 8" to rec(tw = 8, th = 8),
            "USE, OLD, NEW (density 0)" to rec(flags = USE or LAND or OLD or NEW), "the fragment" to rec(flags = LAND or NEW, form = FRAG shl 4, sb = 9),
            "twinkle m 4" to rec(form = TWINKLE shl 2, m = 4), "drift P0–P5" to rec(form = DRIFT shl 2, p = intArrayOf(40, -40, 1024, 24, 300, -5, 0, 0)),
            "radial P3 4096, P5 1" to rec(form = RADIALP shl 2, p = intArrayOf(9, 9, 2048, 4096, 9, 1, 0, 0)),
            "flock all eight" to rec(p = intArrayOf(1, -1, 32767, -32768, 5, 6, 7, 8)), "GLOW G 15" to rec(flags = TL or GLOW, g = 15),
            "GLOW ALL G 1" to rec(flags = TL or GLOW or GLOW_ALL, g = 1), "sweep cx −128, cy 127" to rec(form = SWEEP, cx = -128, cy = 127),
            "radial centre far off" to rec(form = RADIAL, cx = -30000, cy = 30000), "sw = sh = 4" to rec(sw = 4, sh = 4),
            "life etc. 255" to rec(life = 255, nlife = 255, flight = 255), "dep 0x2F" to rec(dep = 0x2F))
        for ((what, r) in taken) assertEquals(0, why(prog(), r), what)
        val bad = listOf("tw 3" to rec(tw = 3), "tw 16" to rec(tw = 16), "tw·th 8" to rec(tw = 2, th = 4), "th 0" to rec(th = 0),
            "flags bit 7" to rec(flags = TL or 0x80), "TAKE and USE" to rec(flags = TL or USE), "NEW without LAND" to rec(flags = TAKE or NEW),
            "GLOW ALL without GLOW (G 0: that rule alone)" to rec(flags = TL or GLOW_ALL),
            "form bit 6" to rec(form = 0x40), "form bit 7" to rec(form = 0x80), "the bolt column (bit 19)" to rec(form = 3), "draw 3" to rec(form = 0x30),
            "the streak (bit 19)" to rec(form = STREAK shl 4, slag = 1), "twinkle with the fragment" to rec(flags = LAND or NEW, form = (TWINKLE shl 2) or (FRAG shl 4)),
            "the fragment without NEW" to rec(form = FRAG shl 4), "the fragment with OLD" to rec(flags = LAND or NEW or OLD, form = FRAG shl 4),
            "sweep cx 128" to rec(form = SWEEP, cx = 128), "sweep cy −129" to rec(form = SWEEP, cy = -129), "random cx 1" to rec(cx = 1), "random cy −1" to rec(cy = -1),
            "life 0" to rec(life = 0), "nlife 0" to rec(nlife = 0), "flight 0" to rec(flight = 0), "sw 0" to rec(sw = 0), "sh 5" to rec(sh = 5),
            "m 2 without twinkle" to rec(m = 2), "twinkle m 0" to rec(form = TWINKLE shl 2, m = 0), "twinkle m 5" to rec(form = TWINKLE shl 2, m = 5),
            "slag 1 without a streak" to rec(slag = 1), "dep bit 6" to rec(dep = 0x40), "dep mode 3" to rec(dep = 0x30),
            "GLOW with G 0" to rec(flags = TL or GLOW), "GLOW with G 16" to rec(flags = TL or GLOW, g = 16), "G 1 without GLOW" to rec(g = 1),
            "an overlay (bit 19)" to rec(ov = 0), "vb 1 without a streak" to rec(vb = 1),
            "drift P6" to rec(form = DRIFT shl 2, p = intArrayOf(0, 0, 0, 0, 0, 0, 1, 0)), "twinkle P0" to rec(form = TWINKLE shl 2, p = intArrayOf(1, 0, 0, 0, 0, 0, 0, 0)),
            "radial P3 4097" to rec(form = RADIALP shl 2, p = intArrayOf(0, 0, 0, 4097, 0, 0, 0, 0)), "radial P3 −1" to rec(form = RADIALP shl 2, p = intArrayOf(0, 0, 0, -1, 0, 0, 0, 0)),
            "radial P5 2" to rec(form = RADIALP shl 2, p = intArrayOf(0, 0, 0, 0, 0, 2, 0, 0)))
        for ((what, r) in bad) assertEquals(5, why(prog(), r), what)
        assertEquals(5, why(prog(src = 0x4000), rec()), "a record past the cache")
        assertEquals(5, why(prog(src = (65536 - 44) / 4), rec(), cacheEnd = true), "a record ending past the cache")
    }

    /** §13.3 the segment (5): kind 0; opt bit 7 alone; every field TILES does not use 0. */
    @Test
    fun theSegmentsFieldsAre5EachAlone_13_3() {
        assertEquals(0, why(prog(opt = 0x80), rec()), "opt bit 7 (σ with the tag)")
        assertEquals(5, why(prog(kind = 1), rec()), "kind 1")
        for (bit in 0..6) assertEquals(5, why(prog(opt = 1 shl bit), rec()), "opt bit $bit")
        for ((what, s) in listOf("xL" to seg(xL = 2), "y" to seg(y = 1), "dxL" to seg(dxL = 1), "dy" to seg(dy = 1), "h1" to seg(h1 = 1),
                "aux1" to seg(aux1 = 1), "anchor" to seg(anchor = 1)))
            assertEquals(5, why(prog2(OWN, track(AREA, BD_NONE, s)), rec()), what)
        // §7.2: xR and dxR are read only on a per-lens track
        for ((what, s) in listOf("xR" to seg(xR = 2), "dxR" to seg(dxR = 1)))
            assertEquals(5, why(prog2(OWN, trackPL(AREA, Rect(120, 100, 96, 48), BD_NONE, s)), rec()), "$what on a per-lens track")
    }

    /** §13.9's order: the walk (5) before areas (2) before the values (12); the context (5) before the values (12). */
    @Test
    fun theChecksComeInSection13_9sOrder() {
        val off = Rect(600, 100, 100, 48)
        assertEquals(5, why(prog(kind = 1, area = off), rec()), "kind (5) before areas (2)")
        assertEquals(5, why(prog(area = off), rec(life = 0)), "the record (5) before areas (2)")
        assertEquals(2, why(prog(area = off, w0 = 257), rec()), "areas (2) before values (12)")
        assertEquals(5, why(prog(flags = 0, w0 = 257), rec()), "the context (5) before values (12)")
    }

    /** §13.3: OWN only — 5 at a PLAY without it, at a PLAY-AFTER, a SET (either form) and a COMMIT; in place: the backdrop
     *  none and an ease that never falls (5), one non-WAIT segment and the first in-place track (12); a later track meeting
     *  it is 12, a waiting track (§12.8) not taken over it. */
    @Test
    fun ownOnlyAndInPlace_13_3() {
        assertEquals(5, why(prog(flags = 0), rec()), "a PLAY without OWN")
        for (flags in listOf(0, OWN)) Rig(TILES_BUILD).run {
            write(REC4, rec()); write(PROG4, prog(flags = flags))
            assertFalse(msg(CfwModes.bindSet(0, 4, 0, 0, 0, 0, 20, PROG4, emptyList())), "a SET of TILES (flags $flags) is refused")
            assertEquals(5, sim.refusalRecord(arm)[1], "a SET, flags $flags")
            assertTrue(msg(CfwModes.bindList(0, 9000, 4, 0, 10, 1)), "the list")
            assertFalse(msg(CfwModes.motionCommit(0, 0x0100 + flags, 0, 0, PROG4, IntArray(4))), "a COMMIT of TILES (flags $flags)")
            assertEquals(5, sim.refusalRecord(arm)[1], "a COMMIT, flags $flags")
        }
        Rig(TILES_BUILD).run {
            write(REC4, rec()); write(PROG4, prog(n = 4)); write(PROG4 + 100, prog(flags = 0))
            assertEquals(0, start())
            assertFalse(msg(CfwModes.motionPlayAfter(1, 20, PROG4 + 100, TAG + 1, 0, IntArray(4))), "a PLAY-AFTER of TILES without OWN")
            assertEquals(5, sim.refusalRecord(arm)[1], "a PLAY-AFTER")
        }
        val t = seg(n = 6)
        assertEquals(5, why(prog2(OWN, track(AREA, 3, t)), rec()), "a level backdrop")
        assertEquals(5, why(prog2(OWN, track(AREA, BD_NONE, seg(n = 6, ease = 2, table = TAB4))), rec(), table = intArrayOf(1500, 1200, 3000, 3500, 3900, 4096)), "a falling table")
        assertEquals(0, why(prog2(OWN, track(AREA, BD_NONE, seg(n = 6, ease = 2, table = TAB4))), rec()), "a table that never falls")
        assertEquals(12, why(prog2(OWN, track(AREA, BD_NONE, seg(n = 3), seg(n = 3))), rec()), "two TILES in a track")
        assertEquals(12, why(prog2(OWN, track(AREA, 3, fill(6)), track(AREA, BD_NONE, t)), rec()), "TILES not in the first track")
        val over = Rect(120, 110, 40, 20)
        assertEquals(12, why(prog2(OWN, track(AREA, BD_NONE, t), track(over, 7, fill(6))), rec()), "a later track over it")
        assertEquals(12, why(prog2(OWN, track(AREA, BD_NONE, t), track(over, 7, wait(6), fill(2))), rec()), "a later track waiting out its steps")
        assertEquals(0, why(prog2(OWN, track(AREA, BD_NONE, t), track(Rect(300, 100, 40, 20), 7, fill(6))), rec()), "a later track beside it")
    }

    /** §13.9's values (12): the density past 256, S past 255, S with the fragment, an odd left edge (either lens), an eased
     *  level past 0..15; the density 256 taken. */
    @Test
    fun theValuesAre12_13_9() {
        assertEquals(0, why(prog(w0 = 256), rec()), "density 256 (no OLD, NEW: no speck)")
        assertEquals(12, why(prog(w0 = 257), rec()), "density 257")
        assertEquals(12, why(prog(w1 = 256), rec()), "S 256")
        assertEquals(12, why(prog(w1 = 1), rec(flags = LAND or NEW, form = FRAG shl 4)), "S 1 with the fragment")
        assertEquals(12, why(prog(area = Rect(101, 100, 96, 48)), rec()), "an odd left edge")
        assertEquals(12, why(prog2(OWN, trackPL(AREA, Rect(117, 100, 96, 48), BD_NONE, seg())), rec()), "an odd left edge on RIGHT alone")
        assertEquals(12, why(prog(lvl1 = 16), rec()), "a level eased past 15")
    }

    /** §13.4–§13.6 from the text, every pixel of the area at every step: the grid (whole and part tiles), the old-lit bit
     *  from TAKE, the three schedules with jit, lag and lspan, τ0, standing, landed with GLOW and GLOW ALL, cleared; the
     *  sweep's largest key, a tile with no old-lit bit before its lift, GLOW ALL over tiles unlit in the shadow. */
    @Test
    fun theTilePassIsTheTextsAtEveryStep_13_4_13_6() {
        val cases = listOf(
            Case("random, jit, lag", rec(flags = TL, lift0 = 1, land0 = 3, span = 255, jit = 3, lag = 2, lspan = 200), 10, 0xACE1),
            Case("sweep 8 × 2, part tiles", rec(tw = 8, th = 2, flags = TL, form = SWEEP, cx = 127, cy = -40, span = 255, lspan = 255, land0 = 2), 10, 7, area = Rect(100, 100, 98, 47)),
            Case("sweep 2 × 8, the extremes", rec(tw = 2, th = 8, flags = TL, form = SWEEP, cx = -128, cy = -128, span = 200, lag = 3, lspan = 100), 10, 9),
            Case("sweep, one π", rec(flags = TL, form = SWEEP, lift0 = 2, land0 = 4), 6, 3),
            Case("radial, GLOW", rec(flags = TL or GLOW, form = RADIAL, cx = 40, cy = 20, span = 255, lspan = 255, land0 = 2, g = 4), 10, 5),
            Case("radial far off, GLOW ALL", rec(tw = 8, th = 8, flags = TL or GLOW or GLOW_ALL, form = RADIAL, cx = -2000, cy = 3000, span = 128, jit = 7, lag = 1, g = 15), 12, 11,
                area = Rect(100, 100, 93, 45)),
            Case("radial, one tile, ρmax 0", rec(flags = TL, form = RADIAL, cx = 2, cy = 2, lift0 = 1, land0 = 3), 5, 1, area = Rect(200, 120, 4, 4)),
            Case("TAKE alone: cleared for good", rec(flags = TAKE, lift0 = 2, span = 255), 8, 13),
            Case("LAND alone: nothing old lit", rec(flags = LAND, land0 = 3, lspan = 255), 8, 15),
            Case("τ0 6", rec(flags = TL, lift0 = 4, land0 = 8, span = 255, jit = 1), 10, 17, tau0 = 6),
            // the sweep's largest key is 4095: with span 1 every tile, the last column too, lifts at lift0
            Case("sweep, the last column's key 4095", rec(flags = TL, form = SWEEP, cx = 1, lift0 = 2, land0 = 4, span = 1), 6, 21),
            // no old-lit bit without TAKE or USE: before its lift a tile is cleared, never standing
            Case("LAND alone, a late lift: nothing stands", rec(flags = LAND, lift0 = 3, land0 = 5), 6, 23),
            // 8 × 8 tiles on the picture's 8 × 8 blocks: the unlit ones glow under GLOW ALL alone
            Case("GLOW ALL over unlit tiles", rec(tw = 8, th = 8, flags = TL or GLOW or GLOW_ALL, land0 = 2, g = 4), 6, 25, area = Rect(96, 96, 96, 48)))
        for (c in cases) Rig(TILES_BUILD).run {
            write(REC4, c.rec); write(PROG4, prog(n = c.n, area = c.area, h0 = c.sigma, aux0 = c.tau0))
            assertEquals(0, start(), c.what)
            val o = Oracle(c.rec, c.area, c.sigma)
            for (k in 1..c.n) {
                if (k > 1) step(k)
                val tau = c.tau0 + k
                for (y in c.area.y until c.area.bottom) for (x in c.area.x until c.area.right)
                    assertEquals(o.pixel(x, y, tau, o.taken), px(x, y), "${c.what}: ($x, $y) at step $k (τ $tau)")
            }
        }
    }

    /** §13.4: USE reads the last TAKE on this lens when its grid equals the track's — a PLAY after the TAKE's act ended and
     *  a keyframe (which keeps the mask) put the picture back; TAKE at the act's first drawn step alone (a TAKE act that
     *  cleared every tile leaves the first step's mask); a grid that differs, or nothing taken, reads every tile unlit. */
    @Test
    fun useReadsTheLastTakeOnItsGrid_13_4() {
        val use = rec(flags = USE or LAND, lift0 = 1, span = 255, land0 = 3, lspan = 255)
        for ((what, takeRec, useIt) in listOf(Triple("the same grid", rec(flags = TL, lift0 = 1, land0 = 2), true),
                Triple("the first step's picture", rec(flags = TAKE, lift0 = 1), true),
                Triple("another grid", rec(tw = 8, th = 8, flags = TL, lift0 = 1, land0 = 2), false), Triple("nothing taken", rec(flags = LAND, land0 = 2), false))) Rig(TILES_BUILD).run {
            write(REC4, takeRec); write(REC4 + 20, use); write(PROG4, prog(n = 3)); write(PROG4 + 100, prog(n = 6, src = REC4 + 20, h0 = 77))
            assertEquals(0, start())
            for (k in 2..3) step(k)
            now = 5900; keyframe()
            now = 6000
            assertTrue(msg(CfwModes.motionPlay(1, 20, PROG4 + 100, TAG + 1, 0, IntArray(4))), "$what: the USE")
            val o = Oracle(use, AREA, 77)
            for (k in 1..6) {
                if (k > 1) { now = 6000L + (k - 1) * 20; sim.conformanceWake(arm, now) }
                for (y in AREA.y until AREA.bottom) for (x in AREA.x until AREA.right)
                    assertEquals(o.pixel(x, y, k, useIt), px(x, y), "$what: ($x, $y) at step $k")
            }
        }
    }

    /** §13.4: the mask is cleared at every release point (FB_RELEASE, a fresh acquire, mode 11, a lapse when noticed) and at
     *  boot; kept across a close, a keyframe and LAND; each lens keeps its own. */
    @Test
    fun theMaskIsClearedAtReleasePointsAndBootOnly_13_4() {
        fun taken(arm: Arm = Arm.RIGHT, landProg: Boolean = false) = Rig(TILES_BUILD, arm).apply {
            write(REC4, rec(flags = TL, land0 = 1)); write(PROG4, prog(n = 2, flags = if (landProg) OWN or 2 else OWN))
            assertEquals(0, start()); step(2); step(3)
            assertTrue(sim.tilesMaskTaken(arm), "taken")
        }
        taken().run { sim.conformanceLease(arm, false, now); assertFalse(sim.tilesMaskTaken(arm), "FB_RELEASE") }
        taken().run { sim.forceLease(arm, 0); sim.conformanceLease(arm, true, now); assertFalse(sim.tilesMaskTaken(arm), "a fresh acquire") }
        taken().run { assertTrue(msg(byteArrayOf(11)), "mode 11"); assertFalse(sim.tilesMaskTaken(arm), "mode 11") }
        taken().run { now += 200_000; assertFalse(sim.leaseHeld(arm, now), "lapsed"); assertFalse(sim.tilesMaskTaken(arm), "a lapse, noticed") }
        taken().run { sim.rebootForTest(arm, now); assertFalse(sim.tilesMaskTaken(arm), "boot") }
        taken().run { sim.conformanceLease(arm, true, now); assertTrue(sim.tilesMaskTaken(arm), "a renewal is no release point") }
        taken().run { assertTrue(msg(CfwModes.motionClose(0xFF)), "CLOSE"); assertTrue(sim.tilesMaskTaken(arm), "a close") }
        taken().run { keyframe(); assertTrue(sim.tilesMaskTaken(arm), "a keyframe") }
        taken(landProg = true).run { assertTrue(sim.tilesMaskTaken(arm), "LAND") }
        taken(Arm.RIGHT).run {
            assertFalse(sim.tilesMaskTaken(Arm.LEFT), "LEFT took nothing")
            val left = Rig(TILES_BUILD, Arm.LEFT, sim)
            left.write(REC4, rec(flags = TL, land0 = 1)); left.write(PROG4, prog(n = 2)); assertEquals(0, left.start()); left.step(2)
            assertTrue(sim.tilesMaskTaken(Arm.LEFT), "LEFT took its own")
            sim.conformanceLease(Arm.LEFT, false, left.now)
            assertFalse(sim.tilesMaskTaken(Arm.LEFT), "LEFT's release")
            assertTrue(sim.tilesMaskTaken(Arm.RIGHT), "RIGHT keeps its own")
        }
    }

    /** §13.9 (ruled: §7.12's 1,024 a track, no second): a program whose sum is exactly 8,000,000 — a TILES track over the top
     *  120 rows (4·A + 128·T_n + the dots' sb·204) and two WAIT tracks with level backdrops below — is taken, one unit over
     *  refused (12). */
    @Test
    fun aTilesSumOfExactly8MillionIsTakenOneOverRefused_13_9() {
        val top = Rect(0, 0, 640, 120)
        val tiles = 4L * 76_800 + 128L * (160 * 30) + 34_000L * 204
        for ((target, want) in listOf(8_000_000L to 0, 8_000_001L to 12)) {
            val rest = target - tiles - 3 * 1024
            val w1 = ((rest - 1) / 360).toInt(); val r = (rest - w1 * 360L).toInt()
            assertTrue(w1 in 1..640 && r in 1..360, "fillers $w1 × 360 and $r × 1")
            val p = prog2(OWN, track(top, BD_NONE, seg(n = 4)), track(Rect(0, 120, w1, 360), 2, wait(4)), track(Rect(0, 120, r, 1), 1, wait(4)))
            assertEquals(want, why(p, rec(flags = TL, land0 = 2, sb = 34_000)), "C $target")
        }
    }

    // ---------------------------------------------------------------------------------------------------------------

    private data class Case(val what: String, val rec: ByteArray, val n: Int, val sigma: Int, val area: Rect = AREA, val tau0: Int = 0)

    /** §13.3–§13.6 from the text, over the picture [PIC] (the panel's and the shadow's) on one lens. */
    internal class Oracle(val r: ByteArray, val area: Rect, val sigma: Int, val column: List<LongRange?> = emptyList()) {
        val tw = r[0].toInt(); val th = r[1].toInt(); val flags = r[2].toInt() and 0xFF; val form = r[3].toInt() and 0xFF
        fun u16(i: Int) = (r[i].toInt() and 0xFF) or ((r[i + 1].toInt() and 0xFF) shl 8)
        val lift0 = u16(4); val land0 = u16(6); val span = r[8].toInt() and 0xFF; val jit = r[9].toInt() and 0xFF
        val lag = r[10].toInt() and 0xFF; val lspan = r[11].toInt() and 0xFF
        val cx = u16(12).toShort().toLong(); val cy = u16(14).toShort().toLong(); val g = r[25].toInt()
        val cols = (area.w + tw - 1) / tw; val rows = (area.h + th - 1) / th
        val taken = flags and (TAKE or USE) != 0
        fun litInPic(p: Int): Boolean {
            val c = p % cols; val rr = p / cols
            for (y in area.y + rr * th until minOf(area.y + (rr + 1) * th, area.bottom)) for (x in area.x + c * tw until minOf(area.x + (c + 1) * tw, area.right))
                if (PIC(x, y) != 0) return true
            return false
        }
        fun cxp(c: Int) = c.toLong() * tw + tw / 2
        fun cyp(rr: Int) = rr.toLong() * th + th / 2
        val corners = listOf(0 to 0, cols - 1 to 0, 0 to rows - 1, cols - 1 to rows - 1)
        fun pi(c: Int, rr: Int) = cxp(c) * cx + cyp(rr) * cy
        fun rho(c: Int, rr: Int): Long { val dx = Math.abs(cxp(c) - cx); val dy = Math.abs(cyp(rr) - cy); return maxOf(dx, dy) + ((3 * minOf(dx, dy)) shr 3) }
        fun zeta(p: Int): Long {
            val c = p % cols; val rr = p / cols
            return when (form and 3) {
                0 -> (EffectsSim.h3(sigma, p, 0) and 4095).toLong()
                1 -> { val lo = corners.minOf { pi(it.first, it.second) }; val hi = corners.maxOf { pi(it.first, it.second) }
                    if (hi == lo) 0L else ((pi(c, rr) - lo) * 4095) / (hi - lo) }
                // §13.5's bolt column: [column] the channel's x range on each tile row (null: no segment meets it)
                3 -> column[rr].let { on -> if (on == null) 4095L else minOf(4095L, cx * rr * th + cy * (if (cxp(c) in on) 0L else minOf(Math.abs(cxp(c) - on.first), Math.abs(cxp(c) - on.last)))) }
                else -> { val mx = corners.maxOf { rho(it.first, it.second) }; if (mx == 0L) 0L else (rho(c, rr) * 4095) / mx }
            }
        }
        // §13.2: "mod" of a hash is §7.6's unsigned remainder (a signed floorMod differs where jit + 1 is not a power of two)
        fun jitP(p: Int) = (EffectsSim.h3(sigma, p, 1).toLong() and 0xFFFFFFFFL) % (jit + 1)
        fun lift(p: Int) = lift0 + ((zeta(p) * span) shr 12) + jitP(p)
        fun land(p: Int) = maxOf(lift(p) + lag, land0 + ((zeta(p) * lspan) shr 12) + jitP(p))
        /** The pixel (x, y) at τ; [useMask]: the old-lit bit is the tile's lit-ness in the picture (taken on this grid). */
        fun pixel(x: Int, y: Int, tau: Int, useMask: Boolean): Int {
            val p = ((y - area.y) / th) * cols + (x - area.x) / tw
            val old = useMask && litInPic(p)
            if (old && tau < lift(p)) return PIC(x, y)
            if (flags and LAND != 0 && tau >= land(p)) {
                val v = PIC(x, y); val a = tau - land(p)
                return if (flags and GLOW != 0 && (flags and GLOW_ALL != 0 || litInPic(p)) && a < g) v + ((15 - v) * (g - a).toInt()) / g else v
            }
            return 0
        }
    }

    internal class Rig(features: Int, val arm: Arm = Arm.RIGHT, val sim: GlassFirmwareSim = GlassFirmwareSim().also {
            it.damageContract = 2; it.damageFeatures = features; it.clockIsOsTick = true }) {
        var now = 1000L
        fun msg(m: ByteArray) = sim.conformanceMessage(arm, m, now)
        fun write(off4: Int, b: ByteArray) = assertTrue(msg(byteArrayOf(19) + u16(off4) + u16(pad(b).size) + pad(b)), "mode 19 at $off4")
        /** The PLAY at 5000, period 20: 0 taken, else the refusal's reason. Step k is drawn at 5000 + (k − 1)·20. */
        fun start(): Int { now = 5000; return if (msg(byteArrayOf(26, 0, 0, 20) + u16(PROG4) + u16(TAG) + u16(0) + u16(0) + ByteArray(6))) 0 else sim.refusalRecord(arm)[1] }
        fun step(k: Int) { now = 5000L + (k - 1) * 20; sim.conformanceWake(arm, now) }
        fun px(x: Int, y: Int) = EffectsSim.nib(sim.panel(arm), STRIDE, x, y)
        fun keyframe() {
            val kf = ByteArray(STRIDE * 480)
            for (y in 0 until 480) for (x in 0 until 640) EffectsSim.setNib(kf, STRIDE, x, y, PIC(x, y))
            assertTrue(msg(CfwModes.keyframe(Zl.encodeCfw(kf))), "the keyframe")
        }
        init {
            sim.conformanceLease(arm, true, now)
            sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, 0x7C, now)
            keyframe()
        }
    }

    internal companion object {
        const val TILES_BUILD = 0x17FDFF; const val BIT18 = 1 shl 18; const val TILES = 9; const val FILL = 1; const val WAIT = 0
        const val TAG = 0x0301; const val OWN = 1; const val BD_NONE = 0xFF; const val STRIDE = 320
        const val PROG4 = 16; const val TAB4 = 600; const val REC4 = 700
        const val TAKE = 1; const val USE = 2; const val LAND = 4; const val OLD = 8; const val NEW = 0x10; const val GLOW = 0x20; const val GLOW_ALL = 0x40
        const val TL = TAKE or LAND
        const val SWEEP = 1; const val RADIAL = 2; const val DRIFT = 1; const val RADIALP = 2; const val TWINKLE = 3; const val STREAK = 1; const val FRAG = 2
        val AREA = Rect(100, 100, 96, 48)
        /** The panel's and the shadow's picture: every level, with 8 × 8 blocks of 0 (unlit tiles). */
        val PIC = { x: Int, y: Int -> if ((x / 8 + y / 8) % 3 == 0) 0 else (x * 5 + y * 3) % 16 }

        /** The simulator's answer to a PLAY of [prog] (0 taken, else the reason), [rec] at REC4, a table at TAB4. */
        fun why(prog: ByteArray, rec: ByteArray, features: Int = TILES_BUILD, table: IntArray = intArrayOf(400, 1300, 2500, 3500, 3900, 4096),
                cacheEnd: Boolean = false): Int =
            Rig(features).run {
                write(TAB4, table(*table)); write(PROG4, prog)
                if (cacheEnd) write((65536 - 44) / 4, rec.copyOf(44)) else write(REC4, rec)
                start()
            }

        /** §13.3's 48 B. */
        fun rec(tw: Int = 4, th: Int = 4, flags: Int = TL, form: Int = 0, lift0: Int = 0, land0: Int = 2, span: Int = 0, jit: Int = 0, lag: Int = 0,
                lspan: Int = 0, cx: Int = 0, cy: Int = 0, life: Int = 1, nlife: Int = 1, flight: Int = 1, lv: Int = 0, sw: Int = 1, sh: Int = 1,
                m: Int = 1, slag: Int = 0, dep: Int = 0, g: Int = 0, ov: Int = 0xFFFF, sb: Int = 0, vb: Int = 0, p: IntArray = IntArray(8)): ByteArray =
            byteArrayOf(tw.toByte(), th.toByte(), flags.toByte(), form.toByte()) + u16(lift0) + u16(land0) +
                byteArrayOf(span.toByte(), jit.toByte(), lag.toByte(), lspan.toByte()) + u16(cx) + u16(cy) +
                byteArrayOf(life.toByte(), nlife.toByte(), flight.toByte(), lv.toByte(), sw.toByte(), sh.toByte(), m.toByte(), slag.toByte(),
                    dep.toByte(), g.toByte()) + u16(ov) + u16(sb) + u16(vb) + p.fold(ByteArray(0)) { a, v -> a + u16(v) }

        /** A TILES segment (§13.3): src the record, h0 σ, lvl0 lvl1, w0 the density, w1 S, aux0 τ0. */
        fun seg(n: Int = 6, src: Int = REC4, h0: Int = 0, lvl1: Int = 15, w0: Int = 0, w1: Int = 0, aux0: Int = 0, kind: Int = 0, opt: Int = 0,
                ease: Int = 0, table: Int = 0, xL: Int = 0, xR: Int = 0, y: Int = 0, dxL: Int = 0, dxR: Int = 0, dy: Int = 0, h1: Int = 0,
                aux1: Int = 0, anchor: Int = 0) =
            seg2(TILES, n, ease = ease, kind = kind, src = src, xL = xL, xR = xR, y = y, dxL = dxL, dxR = dxR, dy = dy, lvl0 = 15, lvl1 = lvl1,
                opt = opt, table = table, h0 = h0, h1 = h1, anchor = anchor, w0 = w0, w1 = w1, aux0 = aux0, aux1 = aux1)
        fun prog(n: Int = 6, src: Int = REC4, flags: Int = OWN, area: Rect = AREA, h0: Int = 0, aux0: Int = 0, kind: Int = 0, opt: Int = 0,
                 w0: Int = 0, w1: Int = 0, lvl1: Int = 15) =
            prog2(flags, track(area, BD_NONE, seg(n, src, h0, lvl1, w0, w1, aux0, kind, opt)))
        fun fill(n: Int) = seg2(FILL, n, kind = 9)
        fun wait(n: Int) = seg2(WAIT, n)

        fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        fun pad(b: ByteArray) = b.copyOf((b.size + 3) and 3.inv())
        fun table(vararg e: Int) = pad(byteArrayOf(e.size.toByte(), 0) + e.fold(ByteArray(0)) { a, v -> a + u16(v) })
        fun seg2(verb: Int, steps: Int, ease: Int = 0, kind: Int = 0, src: Int = 0, xL: Int = 0, xR: Int = 0, y: Int = 0,
                 dxL: Int = 0, dxR: Int = 0, dy: Int = 0, lvl0: Int = 0, lvl1: Int = 0, opt: Int = 0, table: Int = 0,
                 h0: Int = 0, h1: Int = 0, anchor: Int = 0, w0: Int = 0, w1: Int = 0, aux0: Int = 0, aux1: Int = 0): ByteArray =
            byteArrayOf(verb.toByte(), steps.toByte(), ease.toByte(), kind.toByte()) + u16(src) + u16(xL) + u16(xR) + u16(y) +
                u16(dxL) + u16(dxR) + u16(dy) + byteArrayOf(lvl0.toByte(), lvl1.toByte(), opt.toByte(), 0) + u16(table) +
                u16(h0) + u16(h1) + byteArrayOf(anchor.toByte(), 0, 0, 0) + u16(w0) + u16(w1) + u16(aux0) + u16(aux1)
        fun rect(r: Rect) = u16(r.x) + u16(r.y) + u16(r.w) + u16(r.h)
        fun track(area: Rect, backdrop: Int, vararg segs: ByteArray) =
            byteArrayOf(segs.size.toByte(), backdrop.toByte(), 0, 0) + rect(area) + segs.fold(ByteArray(0)) { a, s -> a + s }
        fun trackPL(left: Rect, right: Rect, backdrop: Int, vararg segs: ByteArray) =
            byteArrayOf(segs.size.toByte(), backdrop.toByte(), 1, 0) + rect(left) + rect(right) + segs.fold(ByteArray(0)) { a, s -> a + s }
        fun prog2(flags: Int, vararg tracks: ByteArray): ByteArray {
            val body = tracks.fold(ByteArray(0)) { a, t -> a + t }
            return byteArrayOf(2, tracks.size.toByte()) + u16(8 + body.size) + byteArrayOf(flags.toByte(), 0, 0, 0) + body
        }
    }
}
