package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import wm.damage.core.TilesSimTest.Companion.AREA
import wm.damage.core.TilesSimTest.Companion.BD_NONE
import wm.damage.core.TilesSimTest.Companion.OWN
import wm.damage.core.TilesSimTest.Companion.PIC
import wm.damage.core.TilesSimTest.Companion.PROG4
import wm.damage.core.TilesSimTest.Companion.REC4
import wm.damage.core.TilesSimTest.Companion.STRIDE
import wm.damage.core.TilesSimTest.Companion.TAB4
import wm.damage.core.TilesSimTest.Companion.TAG
import wm.damage.core.TilesSimTest.Companion.pad
import wm.damage.core.TilesSimTest.Companion.prog2
import wm.damage.core.TilesSimTest.Companion.seg2
import wm.damage.core.TilesSimTest.Companion.table
import wm.damage.core.TilesSimTest.Companion.track
import wm.damage.core.TilesSimTest.Companion.trackPL
import wm.damage.core.TilesSimTest.Companion.u16
import wm.damage.core.TilesSimTest.Companion.wait
import wm.damage.core.TilesSimTest.Rig
import wm.damage.core.geom.Rect
import wm.damage.core.sim.EffectsSim
import wm.damage.core.sim.LinesSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes

/**
 * `FIRMWARE.md` §13.2 and §13.8 (DamageCaps bit 19), LINES through the simulator, from §13's text alone ([LinesOracle]):
 * verb 10 on bit 19 alone, the segment's and both records' rules (5), the values and the in-place rule (12), the line at
 * its edges (slopes, sixteenths, the clip, the clamp, `vb`'s stop), MESH and BOLT at every step on both lenses, the clock
 * through a track's WAITs, END, a fire and a COMMIT, RETARGET (12), and the budget's terms at the cap. TILES' streak,
 * overlay and bolt column are [TilesLinesTest]'s.
 */
class LinesSimTest {

    // ------------------------------------------------------------------------------------------- the walk and the values
    /** §13.10: verb 10 needs bit 19 alone (bit 18 is not asked), in a version-2 program. */
    @Test
    fun verb10NeedsBit19Alone_13_10() {
        for ((features, want) in listOf(0xDFF to 5, 0x3FDFF to 5, 0x13FDFF to 5, 0x17FDFF to 5, BOTH to 0, 0xDFF or BIT19 to 0, 0x13FDFF or BIT19 to 0))
            for ((what, r, k) in listOf(Triple("MESH", cube(), 0), Triple("BOLT", bolt(), 1)))
                assertEquals(want, why(over(seg(k)), r, features), "$what on features 0x${features.toString(16)}")
        val v1 = byteArrayOf(1, 1) + u16(4 + 12 + 32) + byteArrayOf(1, 3, 0, 0) + TilesSimTest.rect(AREA) + seg(1).copyOf(32)
        assertEquals(5, why(v1, bolt()), "verb 10 in a version-1 record")
    }

    /** §13.8 the segment (5): kinds 0 and 1; opt bit 7 alone; h1 and the anchor 0; every other field its own. */
    @Test
    fun theSegmentsFieldsAre5EachAlone_13_8() {
        for (k in 0..1) {
            val r = if (k == 0) cube() else bolt()
            assertEquals(0, why(over(seg(k, opt = 0x80)), r), "kind $k, opt bit 7")
            for (bit in 0..6) assertEquals(5, why(over(seg(k, opt = 1 shl bit)), r), "kind $k, opt bit $bit")
            assertEquals(5, why(over(seg(k, h1 = 1)), r), "kind $k, h1")
            assertEquals(5, why(over(seg(k, anchor = 1)), r), "kind $k, the anchor")
            assertEquals(5, why(over(seg(k, src = 0x4000)), r), "kind $k, a record past the cache")
            assertEquals(0, why(over(seg(k, xL = -9, xR = 700, y = -3, dxL = 5, dxR = -5, dy = 8, lvl0 = 0, h0 = 0xFFFF)), r), "kind $k, its fields")
        }
        for (k in listOf(2, 3, 4, 255)) assertEquals(5, why(over(seg(k)), bolt()), "kind $k")
    }

    /** §13.8 BOLT's table: each rule alone (5), each edge taken. */
    @Test
    fun aBoltRecordsRulesAreEach5Alone_13_8() {
        for ((what, r) in listOf("d 1" to bolt(d = 1), "d 5" to bolt(d = 5), "br 3" to bolt(br = 3), "br 0" to bolt(br = 0), "fl 255" to bolt(fl = 255), "hl 15" to bolt(halo = 15),
                "amp 16,383" to bolt(amp = 16_383), "bd −16" to bolt(bd = -16), "bd 16" to bolt(bd = 16), "vb 0" to bolt(vb = 0), "vb 20,000" to bolt(vb = 20_000)))
            assertEquals(0, why(over(seg(1)), r), what)
        for ((what, r) in listOf("d 0" to bolt(d = 0), "d 6" to bolt(d = 6), "br 4" to bolt(br = 4), "fl 0" to bolt(fl = 0), "halo bit 4" to bolt(halo = 0x10), "halo bit 7" to bolt(halo = 0x80),
                "amp 16,384" to bolt(amp = 16_384), "bd −17" to bolt(bd = -17), "bd 17" to bolt(bd = 17), "byte 7" to bolt().also { it[7] = 1 }) +
                (10..15).map { i -> "byte $i" to bolt().also { it[i] = 1 } })
            assertEquals(5, why(over(seg(1)), r), what)
        assertEquals(0, atTheEnd(1, bolt()), "a BOLT record ending with the cache")
        assertEquals(5, atTheEnd(1, bolt().copyOf(12)), "a BOLT record past the cache's end")
    }

    /** §13.8 MESH's table: each rule alone (5), each edge taken, both types. */
    @Test
    fun aMeshRecordsRulesAreEach5Alone_13_8() {
        val sq = listOf(-20, -20, 20, -20, 20, 20, -20, 20)
        for ((what, r) in listOf("contours" to mesh(sq), "f 1" to mesh(sq, f = 1), "f 4,096" to mesh(sq, f = 4096), "near 1" to mesh(sq, near = 1), "near 32,767" to mesh(sq, near = 32_767),
                "eye 1,024" to mesh(sq, eye = 1024), "tilt 1,023" to mesh(sq, tilt = 1023), "depth 32,767" to mesh(sq, depth = 32_767), "cstep 255 with depth 0" to mesh(sq, cstep = 255),
                "a loop of 2" to mesh(listOf(0, 0, 5, 5)), "a loop of 1,024" to mesh(List(2048) { it % 90 }), "two loops" to mesh(sq, sq), "dist −1" to mesh(sq, dist = -1),
                "edges" to cube(), "two vertices, one edge" to edges(listOf(0, 0, 0, 5, 5, 5), listOf(0, 1)), "an edge of one vertex" to edges(listOf(0, 0, 0, 5, 5, 5), listOf(1, 1))))
            assertEquals(0, why(over(seg(0)), r), what)
        for ((what, r) in listOf("type 2" to mesh(sq, type = 2), "f 0" to mesh(sq, f = 0), "f 4,097" to mesh(sq, f = 4097), "near 0" to mesh(sq, near = 0), "near 32,768" to mesh(sq, near = 32_768),
                "eye 1,025" to mesh(sq, eye = 1025), "tilt 1,024" to mesh(sq, tilt = 1024), "depth 32,768" to mesh(sq, depth = 32_768), "ne 1 with contours" to mesh(sq, ne = 1),
                "count 0" to mesh(), "a loop of 1" to mesh(listOf(3, 3)), "a loop of 1,025" to mesh(List(2050) { it % 90 }), "a second loop of 0" to mesh(sq, emptyList()),
                "edges with cstep" to edges(CUBE, CUBE_EDGES, cstep = 1), "edges with a depth" to edges(CUBE, CUBE_EDGES, depth = 1), "one vertex" to edges(listOf(0, 0, 0), listOf(0, 0)),
                "no edge" to edges(CUBE, emptyList()), "an index at count" to edges(CUBE, CUBE_EDGES + listOf(0, 8)), "a first index past count" to edges(CUBE, CUBE_EDGES + listOf(9, 0))))
            assertEquals(5, why(over(seg(0)), r), what)
        for ((what, r) in listOf("contours" to mesh(sq + listOf(0, 0)), "edges" to cube())) {
            val whole = pad(r)
            if (whole.size == r.size) assertEquals(0, atTheEnd(0, r), "$what ending with the cache")
            assertEquals(5, atTheEnd(0, r.copyOf(r.size - 4)), "$what, the last 4 B past the cache")
            assertEquals(5, atTheEnd(0, r.copyOf(16)), "$what, its head past the cache")
        }
        assertEquals(5, atTheEnd(0, mesh(sq).copyOf(20)), "contours whose loop's n lies past the cache")
    }

    /** §13.9's LINES values (12), at every step: the level, MESH's scale, BOLT's progress — under a table that overshoots too. */
    @Test
    fun theValuesAre12_13_9() {
        val high = intArrayOf(1000, 3000, 4500, 5000, 4300, 4096); val low = intArrayOf(-400, 1000, 2000, 3000, 3600, 4096)
        for ((what, want, k, s, t) in listOf(
                V("a level to 16", 12, 1, seg(1, lvl1 = 16)), V("a level from 16", 12, 0, seg(0, lvl0 = 16)), V("scale 8,192", 0, 0, seg(0, w0 = 8192, w1 = 8192)),
                V("scale to 8,193", 12, 0, seg(0, w1 = 8193)), V("scale 0", 0, 0, seg(0, w0 = 0, w1 = 0)), V("scale from 65,535 to 0", 12, 0, seg(0, w0 = 65_535, w1 = 0)),
                V("progress 4,097", 12, 1, seg(1, w1 = 4097)), V("progress 0 to 4,096", 0, 1, seg(1, w0 = 0)), V("progress 4,096 on a MESH's scale", 0, 0, seg(0, w0 = 4096, w1 = 4097)),
                V("a level the table takes past 15", 12, 1, seg(1, lvl0 = 0, lvl1 = 15, ease = 2), high), V("a scale it takes past 8,192", 12, 0, seg(0, w0 = 0, w1 = 8000, ease = 2), high),
                V("a scale it takes below 0", 12, 0, seg(0, w0 = 100, w1 = 8000, ease = 2), low), V("a progress it takes below 0", 12, 1, seg(1, w0 = 0, w1 = 4096, ease = 2), low),
                V("the same table inside the ranges", 0, 1, seg(1, w0 = 1000, w1 = 2000, ease = 2), low)))
            assertEquals(want, why(over(s), if (k == 0) cube() else bolt(), table = t), what)
        // the order: the record (5) before the values (12); areas (2) between them
        assertEquals(5, why(over(seg(1, w1 = 4097)), bolt(fl = 0)), "the record before the values")
        assertEquals(2, why(over(seg(1, w1 = 4097), area = Rect(600, 100, 100, 40)), bolt()), "the areas before the values")
    }

    /** §7.2, §13.8: LINES is not in place and does not paint its whole area — with backdrop none it lies inside a track that
     *  does (else 2); a LINES track that meets an in-place track's area is 12, that track still, moving or waited out. */
    @Test
    fun linesNeverMeetsAnInPlaceTrack_13_8() {
        val l = seg(1, n = 3)
        assertEquals(2, why(prog2(OWN, track(AREA, BD_NONE, l)), bolt()), "backdrop none on its own, OWN")
        assertEquals(2, why(prog2(0, track(AREA, BD_NONE, l)), bolt()), "and without OWN")
        assertEquals(0, why(prog2(0, track(AREA, 3, l)), bolt()), "a level backdrop")
        assertEquals(2, why(prog2(0, track(AREA, 3, l), track(Rect(90, 100, 20, 20), BD_NONE, l)), bolt()), "none, not inside the first track")
        assertEquals(0, why(prog2(0, track(AREA, 3, l), track(Rect(110, 104, 20, 20), BD_NONE, l)), bolt()), "none, inside a LINES track with a level backdrop")
        val still = seg2(SHRINK, 3, lvl0 = 15, lvl1 = 8); val moving = seg2(SHRINK, 3, lvl0 = 15, lvl1 = 15, w0 = 96, w1 = 40)
        val beside = Rect(300, 100, 60, 40); val inside = Rect(110, 104, 40, 20)
        for ((what, ip) in listOf("a still in-place track" to still, "a moving one" to moving)) {
            assertEquals(0, why(prog2(OWN, track(AREA, BD_NONE, ip), track(beside, 3, l)), bolt()), "$what, LINES beside it")
            for ((how, t) in listOf("over it" to track(inside, BD_NONE, l), "with a level backdrop" to track(inside, 3, l), "waiting it out" to track(inside, 3, wait(3), l),
                    "in a track of other verbs" to track(inside, 3, seg2(FILL, 2, kind = 5), l)))
                assertEquals(12, why(prog2(OWN, track(AREA, BD_NONE, ip), t), bolt()), "$what, LINES $how")
            // §12.8 stands for the verbs before it
            assertEquals(0, why(prog2(OWN, track(AREA, BD_NONE, ip), track(inside, 3, wait(3), seg2(FILL, 2, kind = 5))), bolt()), "$what, a FILL waiting it out")
        }
    }

    // ------------------------------------------------------------------------------------------------------ §13.2 the line
    /** §13.2 the line between any two points, against the text's: both majors, both slopes and orders, |dx| = |dy|, equal
     *  endpoints, sixteenths, across each edge of the clip and the panel's, levels 0..15, and an end at the clamp. */
    @Test
    fun theLineIsTheTexts_13_2() {
        val clip = Rect(0, 0, 48, 30); val low = Rect(592, 452, 48, 28)
        val ends = listOf(P4(80, 88, 600, 300), P4(600, 300, 80, 88), P4(600, 88, 80, 300), P4(88, 80, 300, 460), P4(300, 460, 88, 80), P4(300, 80, 88, 460), P4(80, 80, 400, 400),
            P4(400, 80, 80, 400), P4(100, 100, 100, 100), P4(100, 100, 100, 300), P4(100, 100, 300, 100), P4(-200, 40, 200, 90), P4(700, 90, 800, 120), P4(100, -60, 180, 70), P4(200, 400, 330, 700),
            P4(-300, -300, 2000, 1500), P4(40, 479, 700, 479), P4(40, 480, 700, 470), P4(767, 10, 767, 470), P4(767, 40, 760, 470), P4(-1, 0, -1, 400), P4(-16_777_216, -16_777_216, 16_777_216, 16_777_216),
            P4(16_777_216, 200, -16_777_216, 230), P4(300, -16_777_216, 310, 16_777_216), P4(-16_777_216, 16_777_216, 600, -9), P4(5, 5, 16_777_216, 16_777_215)) +
            listOf(0, 7, 8, 15).flatMap { a -> listOf(0, 7, 8, 15).flatMap { b -> listOf(P4(160 + a, 160 + b, 400 + b, 236 + a), P4(160 + b, 160 + a, 236 + a, 400 + b)) } }
        val r = java.util.Random(1302)
        val more = List(600) { val s = if (it % 3 == 0) 4000 else 900; P4(r.nextInt(s) - s / 5, r.nextInt(s) - s / 5, r.nextInt(s) - s / 5, r.nextInt(s) - s / 5) }
        for (area in listOf(clip, low)) for ((i, e) in (ends + more).withIndex()) {
            val l = if (i < ends.size) 15 else i % 16
            // over black and over a picture (§13.2: max-blend, its value kept where it is brighter)
            val got = ByteArray(STRIDE * 480); val want = ByteArray(STRIDE * 480)
            if (i % 2 == 1) { for (y in 0 until 480) for (x in 0 until 640) EffectsSim.setNib(got, STRIDE, x, y, PIC(x, y)); got.copyInto(want) }
            LinesSim.Pen(area, 4000, LinesSim.ink(got, STRIDE, area)).line(e.x0.toLong(), e.y0.toLong(), e.x1.toLong(), e.y1.toLong(), l)
            LinesOracle.Pen(area, 4000) { x, y, v -> if (EffectsSim.nib(want, STRIDE, x, y) < v) EffectsSim.setNib(want, STRIDE, x, y, v) }.line(e.x0.toLong(), e.y0.toLong(), e.x1.toLong(), e.y1.toLong(), l)
            if (!got.contentEquals(want)) for (y in 0 until 480) for (x in 0 until 640) assertEquals(EffectsSim.nib(want, STRIDE, x, y), EffectsSim.nib(got, STRIDE, x, y), "$e at level $l in $area: ($x, $y)")
        }
    }

    /** §13.2, §13.8: every visit counts, whether or not it writes, and 16·vb of them end a step's lines — part-way through a
     *  line, at a line's end, before the first — while the next step counts afresh; an ℓ of 0 makes none. */
    @Test
    fun vbStopsAStepsLinesPartWay_13_8() {
        // two edges of 60 columns each inside the area, the first below the clip's rows for its last half
        val r = { vb: Int -> edges(listOf(-480, 0, 0, 480, 0, 0, -480, 160, 0, 480, 160, 0), listOf(0, 1, 2, 3), f = 1, near = 1, dist = 16, vb = vb) }
        var cut = 0
        for (vb in 0..9) {
            val s = seg(0, n = 3, xL = 48, y = 20, w0 = 256, w1 = 256)
            cut += run("vb $vb", r(vb), s, 3).cuts
        }
        assertTrue(cut >= 6, "lines cut part-way: $cut")
        // a line drawn wholly below the area makes its visits: the one after it is short of them
        val below = { vb: Int -> edges(listOf(-480, 1600, 0, 480, 1600, 0, -480, 0, 0, 480, 0, 0), listOf(0, 1, 2, 3), f = 1, near = 1, dist = 16, vb = vb) }
        assertTrue(run("a first line below the area", below(5), seg(0, n = 2, xL = 48, y = 20), 2).cuts > 0, "the second line is cut")
        // a level of 0 draws nothing at any vb
        run("level 0", r(2), seg(0, n = 2, xL = 48, y = 20, lvl0 = 0, lvl1 = 0), 2)
    }

    /** §13.8: `vb` leaves the first lines of CONTOURS' order — loop by loop, at each point its front line, its back line, its
     *  connector — wherever the stop falls in it. */
    @Test
    fun vbStopsAContourMeshInTheTextsOrder_13_8() {
        for (vb in 1..36) {
            val r = mesh(listOf(-40, -14, -8, -18, -12, 12, -36, 16), listOf(10, -15, 38, -10, 30, 16, 6, 11), f = 1000, near = 100, dist = 1000, eye = 3, tilt = 40, depth = 24, cstep = 1, vb = vb)
            assertEquals(12, run("vb $vb", r, seg(0, n = 6, xL = 48, y = 24, a0 = 40, a1 = 200), 6).cuts, "vb $vb: every step cut on both lenses")
        }
    }

    /** §13.8: `vb` leaves the first of a bolt's lines, its channel's and then its branches' in the order 1..br, wherever the
     *  stop falls. */
    @Test
    fun vbStopsABoltsBranchesInTheirOrder_13_8() {
        for (vb in 4..7) assertEquals(12, run("vb $vb", bolt(d = 4, br = 3, fl = 1, halo = 0, amp = 100, bd = 2, vb = vb), seg(1, n = 6, xL = 48, y = 0, a0 = 44, a1 = 47, h0 = 0x7F83), 6).cuts,
            "vb $vb: every step cut on both lenses")
    }

    // ------------------------------------------------------------------------------------------------------------- MESH
    /** §13.8 MESH at every step on both lenses: CONTOURS (cstep 0, 1, 4 and past n; depth 0 and more) and EDGES, over a turn
     *  each way, tilted, scales 0 to 8,192, eye 0 and more, a point behind the near plane, a moving anchor, per lens. */
    @Test
    fun aMeshIsTheTextsAtEveryStepOnBothLenses_13_8() {
        val sq = listOf(-22, -14, 20, -16, 24, 12, 3, 19, -20, 13); val tri = listOf(-9, -5, 8, -6, 0, 7)
        val pl = AREA to Rect(116, 100, 96, 48)
        val cases = listOf(
            Case("contours, depth 0, cstep 1 (no connector)", mesh(sq, tri, f = 300, dist = 300, near = 20, cstep = 1), seg(0, n = 8, xL = 48, y = 24, a0 = 0, a1 = 256)),
            Case("contours, depth 12, cstep 1, eye 3, tilt 40", mesh(sq, tri, f = 300, dist = 300, near = 20, cstep = 1, depth = 12, eye = 3, tilt = 40), seg(0, n = 8, xL = 40, y = 22, dxL = 20, dy = 6, a1 = 1024)),
            Case("contours, cstep 4, turning back", mesh(sq, f = 400, dist = 260, near = 100, cstep = 4, depth = 20, eye = 9, tilt = 1000), seg(0, n = 8, xL = 48, y = 24, a0 = 1024, a1 = -300, w0 = 51, w1 = 400)),
            Case("contours, cstep past n", mesh(sq, f = 400, dist = 260, near = 100, cstep = 9, depth = 20), seg(0, n = 4, xL = 48, y = 24, a0 = 700, a1 = 760)),
            Case("the cube, per lens, eye 6", cube(f = 200, dist = 200, near = 30, eye = 6, tilt = 90), seg(0, n = 9, xL = 48, xR = 30, y = 24, dxL = -10, dxR = 14, a1 = 777, lvl0 = 3, lvl1 = 15), pl),
            Case("the cube through the near plane", cube(f = 200, dist = 40, near = 30, tilt = 60), seg(0, n = 9, xL = 48, y = 24, a1 = 500)),
            Case("flown past: scale 256 to 8,192", mesh(sq, f = 500, dist = 500, near = 100, depth = 10, cstep = 2, eye = 3, vb = 900), seg(0, n = 8, xL = 48, y = 24, a0 = 512, a1 = 900, w0 = 256, w1 = 8192)),
            Case("scale 0: one point", cube(f = 200, dist = 200), seg(0, n = 2, xL = 48, y = 24, w0 = 0, w1 = 0)),
            Case("a negative angle and a table", cube(f = 220, dist = 150, near = 20, eye = 8), seg(0, n = 6, xL = 48, y = 24, a0 = -5000, a1 = 3, ease = 2)),
            // f 4,096 with a scale of 8,192 — 16·f·Xe reaches 9.7e10 — over a Zc near 2^20
            Case("the largest numerators", edges(listOf(-32_768, -32_768, 32_767, 32_767, 32_767, 32_767, -32_768, 900, 32_767, 32_767, -900, 32_767), listOf(0, 1, 2, 3), f = 4096, near = 1, dist = 0, eye = 1024),
                seg(0, n = 3, xL = 48, y = 24, a0 = 0, a1 = 9, w0 = 8192, w1 = 8192)),
            // the projected point past the clamp: a line from inside the area to ±2^24
            Case("a projected point at the clamp", edges(listOf(0, 0, 0, 30_000, 20_000, 0, -30_000, 25_000, 0), listOf(0, 1, 2, 0, 1, 2), f = 4096, near = 1, dist = 1), seg(0, n = 2, xL = 48, y = 24)))
        for (c in cases) assertTrue(c.what.startsWith("scale 0") || run(c.what, c.rec, c.seg, c.seg[1].toInt(), c.rects).drawn > 20, "${c.what} drew")
    }

    // ------------------------------------------------------------------------------------------------------------- BOLT
    /** §13.8 BOLT at every step on both lenses: d 1 to 5, branches, a flicker across its phases, the leader at 0, inside a
     *  segment and whole, the halo at 0, faint and full, bd each way, a moving start, both offset axes and each way along them. */
    @Test
    fun aBoltIsTheTextsAtEveryStepOnBothLenses_13_8() {
        val pl = AREA to Rect(116, 100, 96, 48)
        val cases = listOf(
            Case("d 1, down", bolt(d = 1, br = 0, fl = 1, halo = 0, amp = 200), seg(1, n = 5, xL = 48, y = 2, a0 = 40, a1 = 45)),
            Case("d 1 with branches (its one fork)", bolt(d = 1, br = 3, fl = 2, halo = 9, amp = 160), seg(1, n = 5, xL = 48, y = 2, a0 = 40, a1 = 45)),
            Case("d 2, up, three branches", bolt(d = 2, br = 3, fl = 1, halo = 7, amp = 120), seg(1, n = 4, xL = 20, y = 45, a0 = 60, a1 = 3)),
            Case("d 3, across, its offsets in y", bolt(d = 3, br = 2, fl = 2, halo = 15, amp = 130), seg(1, n = 6, xL = 3, y = 20, a0 = 92, a1 = 28)),
            Case("d 5, the leader growing, bd 3", bolt(d = 5, br = 3, fl = 2, halo = 6, amp = 260, bd = 3), seg(1, n = 12, xL = 50, y = 0, a0 = 44, a1 = 47, w0 = 0, lvl0 = 8, lvl1 = 15)),
            Case("d 4, right to left, bd −16, a moving start, per lens", bolt(d = 4, br = 1, fl = 3, halo = 1, amp = 90, bd = -16), seg(1, n = 8, xL = 90, xR = 80, y = 30, dxL = -20, dxR = 9, dy = -14, a0 = 4, a1 = 12, w0 = 1300, w1 = 3999), pl),
            Case("|dx| = |dy|: the axis is x", bolt(d = 3, br = 1, fl = 1, halo = 8, amp = 100), seg(1, n = 3, xL = 5, y = 4, a0 = 45, a1 = 44)),
            Case("fading, the tag in σ", bolt(d = 4, br = 2, fl = 1, halo = 4, amp = 64), seg(1, n = 10, xL = 0, y = 24, a0 = 95, a1 = 20, lvl0 = 15, lvl1 = 0, opt = 0x80, h0 = 0x4444)),
            // 48 visits: two segments with their halos (7 rows a line), then a third's core alone, part-way
            Case("cut by vb inside a segment: the core before its halo", bolt(d = 3, br = 1, fl = 1, halo = 8, amp = 100, vb = 3), seg(1, n = 3, xL = 48, y = 0, a0 = 48, a1 = 47)),
            Case("the largest amp, ends off the panel", bolt(d = 5, br = 3, fl = 1, halo = 15, amp = 16_383, vb = 600), seg(1, n = 3, xL = 32_767, y = -32_768, dxL = 32_767, dy = -32_768, a0 = -32_768, a1 = 32_767)))
        for (c in cases) assertTrue(run(c.what, c.rec, c.seg, c.seg[1].toInt(), c.rects).drawn > 20 || c.what.startsWith("the largest"), "${c.what} drew")
        // one step at each progress: nothing at 0, a part of the first segment, a boundary, the whole
        for (pr in listOf(0, 1, 127, 128, 129, 2048, 2049, 4095, 4096)) run("progress $pr", bolt(d = 5, br = 3, fl = 1, halo = 5, amp = 240), seg(1, n = 1, xL = 48, y = 1, a0 = 44, a1 = 46, w0 = pr, w1 = pr), 1)
    }

    // -------------------------------------------------------------------------------- the clock, END, a fire, a COMMIT
    /** §5.4, §13.8: through a track's leading WAITs a LINES segment stands at j = 0, after it at j = n; two of them in one
     *  track draw in turn; steps passed over draw what drawing each would have left (absolute: nothing kept). */
    @Test
    fun theClockFollowsSection5_4ThroughTheWaits_13_8() {
        val r = bolt(d = 4, br = 2, fl = 2, halo = 6, amp = 150)
        val s = seg(1, n = 5, xL = 48, y = 2, dxL = -9, a0 = 40, a1 = 45, w0 = 900, lvl0 = 4)
        for (arm in listOf(Arm.LEFT, Arm.RIGHT)) for (steps in listOf((1..10).toList(), listOf(1, 4, 5, 9, 10), listOf(6, 10))) Rig(BOTH, arm).run {
            write(REC4, r); write(PROG4, prog2(OWN, track(AREA, NEW_BD, wait(10)), track(AREA, BD_NONE, wait(2), s, wait(3))))
            assertEquals(0, start())
            for (k in steps) { if (k > 1) step(k); check(this, "$steps", s, r, AREA, (k - 2).coerceIn(0, 5), 5, false, k) }
        }
    }

    /** §7.2, §13.8: END paints a LINES track's state at step T into the shadow at a PLAY without OWN; a fire of a bound
     *  LINES program draws its steps and holds the last; a COMMIT paints END; a RETARGET of one is 12. */
    @Test
    fun endAFireACommitAndARetarget_13_8() {
        val r = bolt(d = 4, br = 1, fl = 1, halo = 6, amp = 150)
        val s = seg(1, n = 4, xL = 48, y = 2, a0 = 40, a1 = 45, w0 = 900, lvl0 = 15, lvl1 = 9)
        val p = prog2(0, track(AREA, 2, s))
        fun shadowIs(rig: Rig, what: String) {
            val want = picture(s, r, AREA, 4, 4, rig.arm == Arm.RIGHT, false, TAG) { _, _ -> 2 }
            val lens = if (rig.arm == Arm.LEFT) rig.sim.left else rig.sim.right
            for (y in AREA.y until AREA.bottom) for (x in AREA.x until AREA.right) assertEquals(want.at(x, y), EffectsSim.nib(lens.shadow, STRIDE, x, y), "$what: the shadow at ($x, $y)")
        }
        for (arm in listOf(Arm.LEFT, Arm.RIGHT)) {
            Rig(BOTH, arm).run {
                write(REC4, r); write(PROG4, p); assertEquals(0, start())
                shadowIs(this, "END at the PLAY")
                assertFalse(msg(CfwModes.motionRetarget(0, IntArray(4))), "a RETARGET")
                assertEquals(12, sim.refusalRecord(arm)[1], "a RETARGET of LINES")
                for (k in 1..4) { if (k > 1) step(k); check(this, "played without OWN", s, r, AREA, k, 4, false, k) { _, _ -> 2 } }
            }
            Rig(BOTH, arm).run {
                write(REC4, r); write(PROG4, p)
                assertTrue(msg(CfwModes.bindSet(0, 4, 0, 0, 0, 0, 20, PROG4, emptyList())), "a SET of LINES is taken")
                assertTrue(msg(CfwModes.bindList(0, 9000, 4, 0, 10, 1)), "the list")
                now = 5000
                sim.conformanceInput(arm, 4, 0, 0, now)
                assertNotNull(sim.motionForTest(arm).slots[0], "the fire opened its instance")
                for (k in 1..4) { now = 5000L + (k - 1) * 20; sim.conformanceWake(arm, now); check(this, "fired", s, r, AREA, k, 4, false, k) { _, _ -> 2 } }
                assertTrue(msg(CfwModes.motionCommit(0, sim.bindForTest(arm).seq, 0, 1, PROG4, IntArray(4))), "its COMMIT")
                shadowIs(this, "the COMMIT's END")
                // a record a fire's walk refuses: the SET names none
                write(REC4, bolt(fl = 0))
                assertTrue(msg(CfwModes.bindSet(1, 0xFF, 4, 0, 1, 0, 20, PROG4, emptyList())), "a SET walks no named record")
                assertFalse(msg(CfwModes.motionCommit(0, sim.bindForTest(arm).seq, 0, 1, PROG4, IntArray(4))), "a COMMIT walks it")
                assertEquals(5, sim.refusalRecord(arm)[1], "the COMMIT's reason")
            }
        }
    }

    /** §5.6, §13.3: a LINES segment's record lies in the first read range — a write meeting its first or last bytes closes
     *  the instance, one just past it does not (a MESH's padding is not read). */
    @Test
    fun aWriteOverTheRecordClosesTheInstance_5_6() {
        val m = mesh(listOf(-20, -20, 20, -20, 0, 20), f = 300, dist = 300)            // 20 + 2 + 12 = 34 B: its last word half padding
        for ((what, r, k, at, closes) in listOf(W("BOLT's first word", bolt(), 1, REC4, true), W("BOLT's last word", bolt(), 1, REC4 + 3, true), W("just past BOLT", bolt(), 1, REC4 + 4, false),
                W("MESH's first word", m, 0, REC4, true), W("MESH's last word", m, 0, REC4 + 8, true), W("just past MESH", m, 0, REC4 + 9, false))) Rig(BOTH).run {
            write(REC4, r); write(PROG4, over(seg(k, n = 6))); assertEquals(0, start(), what)
            write(at, ByteArray(4))
            assertEquals(closes, sim.motionForTest(arm).slots[0] == null, what)
        }
    }

    // ------------------------------------------------------------------------------------------------------- the budget
    /** §13.9: a sum of exactly 8,000,000 of each term — MESH's points and lines (CONTOURS flat and with depth, EDGES) and
     *  BOLT's nodes and lines, each with its visits at 20 u and the track's one 1,024 — is taken, one unit more refused (12). */
    @Test
    fun eachTermAtTheCapAndOneOver_13_9() {
        val sq = listOf(-20, -20, 20, -20, 20, 20, -20, 20)
        fun m(points: Long, lines: Long) = 512 * points + 128 * lines
        for ((what, k, setup, make) in listOf(
                T("contours, depth 0", 0, m(7, 7)) { vb -> mesh(sq, listOf(0, 0, 9, 0, 9, 9), vb = vb) },
                T("contours, depth 5", 0, m(14, 21)) { vb -> mesh(sq, listOf(0, 0, 9, 0, 9, 9), vb = vb, depth = 5, cstep = 1) },
                T("edges", 0, m(24, 12)) { vb -> cube(vb = vb) },
                T("bolt d 5, three branches", 1, 256L * (33 + 3 * 9) + 128L * 3 * (32 + 3 * 8)) { vb -> bolt(d = 5, br = 3, vb = vb) },
                T("bolt d 1, a branch of depth 1", 1, 256L * (3 + 3) + 128L * 3 * (2 + 2)) { vb -> bolt(d = 1, br = 1, vb = vb) })) {
            val vb = 23_440
            for ((sum, want) in listOf(8_000_000L to 0, 8_000_001L to 12)) {
                // the fillers, WAIT tracks on a level backdrop (1 u a px and 1,024 a track): a whole panel, rows of it, a part of a row
                val rest = sum - (setup + 20L * 16 * vb) - AREA.w * AREA.h - 4 * 1024
                val whole = (rest / 307_200).toInt(); assertEquals(1, whole, "$what: one whole panel")
                val rows = ((rest - 307_201) / 640).toInt().coerceAtMost(479); val r = (rest - 307_200 - rows * 640L).toInt()
                assertTrue(rows > 0 && r in 1..640, "$what: fillers $rows rows and $r px")
                fun back(a: Rect) = track(a, 2, wait(4))
                assertEquals(want, why(prog2(0, track(AREA, 0, seg(k, n = 4)), back(Rect(0, 0, 640, 480)), back(Rect(0, 0, 640, rows)), back(Rect(0, 479, r, 1))), make(vb)), "$what: C $sum")
            }
        }
        // §13.9: an EDGES track of three edges with vb 24,986 is the cap to the unit, before any backdrop's
        fun c(ne: Int) = 1024 + LinesSim.walk(pad(edges(CUBE, CUBE_EDGES.take(2 * ne), vb = 24_986)), 0, 0)!!.cost(LinesSim.VISIT)
        assertEquals(listOf(8_000_000L, 8_001_152L), listOf(c(3), c(4)), "three edges and four")
    }

    // ---------------------------------------------------------------------------------------------------------------
    private data class P4(val x0: Int, val y0: Int, val x1: Int, val y1: Int)
    private class V(val what: String, val want: Int, val kind: Int, val seg: ByteArray, val table: IntArray = EVEN) {
        operator fun component1() = what; operator fun component2() = want; operator fun component3() = kind; operator fun component4() = seg; operator fun component5() = table
    }
    private data class W(val what: String, val rec: ByteArray, val kind: Int, val at: Int, val closes: Boolean)
    private data class T(val what: String, val kind: Int, val setup: Long, val make: (Int) -> ByteArray)
    private data class Case(val what: String, val rec: ByteArray, val seg: ByteArray, val rects: Pair<Rect, Rect>? = null)
    private class Ran(val drawn: Int, val cuts: Int)

    /** [s] naming [r] over the shadow's picture, played on both lenses at every step 1..[n] against the oracle. */
    private fun run(what: String, r: ByteArray, s: ByteArray, n: Int, rects: Pair<Rect, Rect>? = null): Ran {
        var drawn = 0; var cuts = 0
        for (arm in listOf(Arm.LEFT, Arm.RIGHT)) Rig(BOTH, arm).run {
            write(REC4, r); write(TAB4, table(*EVEN.copyOf(n).also { it[n - 1] = 4096 }))
            val (a, b) = rects ?: (AREA to AREA)
            write(PROG4, if (rects == null) over(s) else prog2(OWN, trackPL(a, b, NEW_BD, wait(n)), trackPL(a, b, BD_NONE, s)))
            assertEquals(0, start(), what)
            for (k in 1..n) { if (k > 1) step(k); check(this, what, s, r, if (arm == Arm.LEFT) a else b, k, n, rects != null, k).let { drawn += it.drawn; cuts += it.cuts } }
        }
        return Ran(drawn, cuts)
    }

    /** The panel round [area] at the segment's local step [j] of [n]: the oracle's inside it, the picture's own outside. */
    private fun check(rig: Rig, what: String, s: ByteArray, r: ByteArray, area: Rect, j: Int, n: Int, perLens: Boolean, k: Int, base: (Int, Int) -> Int = PIC): Ran {
        val want = picture(s, r, area, j, n, rig.arm == Arm.RIGHT, perLens, TAG, base)
        for (y in area.y - 4 until area.bottom + 4) for (x in area.x - 4 until area.right + 4)
            assertEquals(if (area.contains(Rect(x, y, 1, 1))) want.at(x, y) else PIC(x, y), rig.px(x, y), "$what on ${rig.arm}: ($x, $y) at step $k")
        return Ran(want.drawn, want.cuts)
    }

    private class Picture(val area: Rect, val px: IntArray, val drawn: Int, val cuts: Int) { fun at(x: Int, y: Int) = px[(y - area.y) * area.w + x - area.x] }

    private fun picture(s: ByteArray, r: ByteArray, area: Rect, j: Int, n: Int, right: Boolean, perLens: Boolean, tag: Int, base: (Int, Int) -> Int): Picture {
        val px = IntArray(area.w * area.h) { base(area.x + it % area.w, area.y + it / area.w) }
        var drawn = 0
        val vb = if (s[3].toInt() == 0) LinesOracle.u16(r, 14) else LinesOracle.u16(r, 8)
        val pen = LinesOracle.Pen(area, vb) { x, y, v -> val i = (y - area.y) * area.w + x - area.x; drawn++; px[i] = maxOf(px[i], v) }
        val e = if (j == 0) 0 else if (s[2].toInt() == 2) (if (j == n) 4096 else EVEN[j - 1]) else 4096 * j / n
        LinesOracle.step(pen, s, r, e, j.toLong(), LinesOracle.u16(s, 24) xor (if (s[20].toInt() and 0x80 != 0) tag else 0), right, perLens)
        return Picture(area, px, drawn, if (pen.visits == 16L * vb) 1 else 0)
    }

    /** The answer to a PLAY of [prog] with [rec] at REC4 and [table] at TAB4 (0 taken, else the reason). */
    private fun why(prog: ByteArray, rec: ByteArray, features: Int = BOTH, table: IntArray = EVEN): Int = Rig(features).run { write(TAB4, table(*table)); write(PROG4, prog); write(REC4, rec); start() }

    /** The answer with [rec]'s bytes the cache's last. */
    private fun atTheEnd(kind: Int, rec: ByteArray): Int = Rig(BOTH).run {
        val at = (65_536 - rec.size) / 4
        write(at, rec); write(PROG4, over(seg(kind, src = at))); start()
    }

    internal companion object {
        const val BOTH = 0x1FFDFF; const val BIT19 = 1 shl 19; const val LINES = 10; const val SHRINK = 5; const val FILL = 1; const val NEW_BD = 0x21
        /** A table of six that rises unevenly (its first n − 1 with a last 4,096 for a segment of n steps). */
        val EVEN = intArrayOf(400, 1300, 2500, 3500, 3900, 4096)

        /** OWN: the shadow's picture painted whole each step, the LINES track [s] over it. */
        fun over(s: ByteArray, area: Rect = AREA) = prog2(OWN, track(area, NEW_BD, wait(s[1].toInt())), track(area, BD_NONE, s))

        /** A LINES segment (§13.8): kind 0 MESH (w0, w1 the scale, a0, a1 the angle) or 1 BOLT (w0, w1 the progress, (a0, a1) the end). */
        fun seg(kind: Int, n: Int = 6, src: Int = REC4, xL: Int = 40, xR: Int = 0, y: Int = 4, dxL: Int = 0, dxR: Int = 0, dy: Int = 0, lvl0: Int = 15, lvl1: Int = 15,
                w0: Int = if (kind == 1) 4096 else 256, w1: Int = if (kind == 1) 4096 else 256, a0: Int = 0, a1: Int = if (kind == 1) 40 else 0, h0: Int = 0x1234, opt: Int = 0,
                ease: Int = 0, h1: Int = 0, anchor: Int = 0) =
            seg2(LINES, n, ease = ease, kind = kind, src = src, xL = xL, xR = xR, y = y, dxL = dxL, dxR = dxR, dy = dy, lvl0 = lvl0, lvl1 = lvl1, opt = opt,
                table = if (ease == 2) TAB4 else 0, h0 = h0, h1 = h1, anchor = anchor, w0 = w0, w1 = w1, aux0 = a0, aux1 = a1)

        /** §13.8's BOLT record, 16 B. */
        fun bolt(d: Int = 3, br: Int = 1, fl: Int = 2, halo: Int = 5, amp: Int = 100, bd: Int = 0, vb: Int = 200): ByteArray =
            byteArrayOf(d.toByte(), br.toByte(), fl.toByte(), halo.toByte()) + u16(amp) + byteArrayOf(bd.toByte(), 0) + u16(vb) + ByteArray(6)

        private fun head(type: Int, cstep: Int, f: Int, near: Int, dist: Int, eye: Int, tilt: Int, depth: Int, vb: Int, count: Int, ne: Int) =
            byteArrayOf(type.toByte(), cstep.toByte()) + listOf(f, near, dist, eye, tilt, depth, vb, count, ne).fold(ByteArray(0)) { a, v -> a + u16(v) }

        /** §13.8's MESH record, CONTOURS: each loop its x, y in turn. */
        fun mesh(vararg loops: List<Int>, type: Int = 0, cstep: Int = 0, f: Int = 100, near: Int = 10, dist: Int = 200, eye: Int = 0, tilt: Int = 0, depth: Int = 0, vb: Int = 400, ne: Int = 0): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            out.write(head(type, cstep, f, near, dist, eye, tilt, depth, vb, loops.size, ne))
            for (l in loops) { out.write(u16(l.size / 2)); for (v in l) out.write(u16(v)) }
            return out.toByteArray()
        }

        /** §13.8's MESH record, EDGES: the vertices x, y, z in turn, the edges a, b in turn. */
        fun edges(v: List<Int>, e: List<Int>, cstep: Int = 0, f: Int = 100, near: Int = 10, dist: Int = 200, eye: Int = 0, tilt: Int = 0, depth: Int = 0, vb: Int = 400): ByteArray =
            (v + e).fold(head(1, cstep, f, near, dist, eye, tilt, depth, vb, v.size / 3, e.size / 2)) { a, x -> a + u16(x) }

        val CUBE = (0 until 8).flatMap { i -> listOf(if (i and 1 == 0) -16 else 16, if (i and 2 == 0) -16 else 16, if (i and 4 == 0) -16 else 16) }
        val CUBE_EDGES = (0 until 8).flatMap { a -> listOf(1, 2, 4).filter { a and it == 0 }.flatMap { listOf(a, a or it) } }
        fun cube(f: Int = 100, near: Int = 10, dist: Int = 200, eye: Int = 0, tilt: Int = 0, vb: Int = 400) = edges(CUBE, CUBE_EDGES, f = f, near = near, dist = dist, eye = eye, tilt = tilt, vb = vb)
    }
}
