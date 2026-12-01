package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Zl
import wm.damage.core.sim.EffectsSim
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg

/**
 * `FIRMWARE.md` §8.4–§8.5 (build C4, ROWS: GLYPHS kind 2) through the simulator, each rule written from the contract's
 * TEXT alone, never from the fork's C or tests: the bit-12 gate, the row table's naming (plain and RING), the walk's
 * refusals and the band rule, the two-stage LUT, item order and the kerned pen, the roles' schedule and its key's row
 * part (the band, K1b), the split at h and one glyph a place, `box`, codes 0 and 32, the read range, the budget term and the picture claim (§8.5: ROWS at lvl(t) is the row's
 * picture DRAWn at lvl(t)). The records come from this file's own encoder, from §8.4's tables — a reading beside
 * `make_vectors.py` and the phone's DSL.
 */
class RowsSimTest {

    // ------------------------------------------------------------------------------------------- §8.4 bit 12
    /** §8.4: "on a build without bit 12 kind 2 is 5, as on C3"; on a C4 build (0x3dff) the same program plays. */
    @Test
    fun kind2IsRefused5WithoutBit12AndPlaysWithIt_8_4() {
        for ((features, want) in listOf(C3 to 5, C4 to 0)) {
            val r = Rig(features)
            r.writeFixture()
            r.write(PROG4, prog2(0, track(AREA, 0, rows(4, TAB_PLAIN, 0, 2))))
            assertEquals(want, if (r.msg(play(0, 20, PROG4, 1))) 0 else r.reason(), "features 0x${features.toString(16)}")
        }
    }

    // ------------------------------------------------------------------------------- §8.4 the rows a segment names
    /** §8.4: on a RING table row i is (aux0 + i) mod n, never negative; on a plain table a row outside 0..n − 1 names
     *  nothing (not drawn). Each record q is a 1×1 FILL at column q; pitch 2. */
    @Test
    fun aPlainRowPastAnEndNamesNothingAndARingRowWraps_8_4() {
        val c = fixture()
        fun drawn(tab: Int, aux0: Int, m: Int): List<Int> {
            val rows = assertNotNull(EffectsSim.walkRows(c, tab * 4, aux0, m, 0, 0, EffectsSim.Reads(0, 0)))
            val buf = ByteArray(STRIDE * 480)
            EffectsSim.rows(buf, STRIDE, Rect(0, 0, 640, 480), rows, 0, 4, 0, 0, 100, 15)
            // the q of the record each row i drew (its 1×1 at column q, row 100 + 2i), or −1
            return (0 until m).map { i -> (0 until 3).firstOrNull { q -> EffectsSim.nib(buf, STRIDE, q, 100 + 2 * i) != 0 } ?: -1 }
        }
        assertEquals(listOf(-1, 0, 1, 2, -1), drawn(TAB_PLAIN, -1, 5), "plain, aux0 −1: the rows past each end name nothing")
        assertEquals(listOf(2, -1, -1), drawn(TAB_PLAIN, 2, 3), "plain, aux0 n − 1")
        assertEquals(listOf(2, 0, 1, 2, 0), drawn(TAB_RING, -1, 5), "RING, aux0 −1: wraps both ways")
        assertEquals(listOf(0, 1, 2, 0, 1, 2, 0), drawn(TAB_RING, 0, 7), "RING, m > n: a row at each row it names")
    }

    // -------------------------------------------------------------------------------- §8.5 the two-stage LUT
    /** §8.5: lut[s] = ⌊⌊s·L / 15⌋·lvl(t) / 15⌋ — at s 13, lvl 12: L 8 gives 4 and L 12 gives 8 (the one-stage
     *  ⌊s·⌊L·lvl / 15⌋ / 15⌋ gives 5 and 7); a source 0 is never drawn (the buffer's 3 stays); a FILL writes ⌊L·lvl / 15⌋. */
    @Test
    fun theTwoStageLutAndASourceZeroNeverDrawn_8_5() {
        val c = fixture()
        // record 0 of TAB_LUT: RUN L 8 of code 67 (1×2: 13, 0) at x 0; RUN L 12 of 67 at x 4; FILL L 8 1×1 at x 8
        val rows = assertNotNull(EffectsSim.walkRows(c, TAB_LUT * 4, 0, 1, 0, 0, EffectsSim.Reads(0, 0)))
        val buf = ByteArray(STRIDE * 480) { 0x33 }
        EffectsSim.rows(buf, STRIDE, Rect(0, 0, 640, 480), rows, 0, 4, 0, 0, 0, 12)
        assertEquals(listOf(4, 3, 8, 3, 6), listOf(0, 1, 4, 5, 8).map { EffectsSim.nib(buf, STRIDE, it, 0) })
        assertEquals(4, EffectsSim.lut2(8, 12)[13]); assertEquals(8, EffectsSim.lut2(12, 12)[13])
    }

    // ---------------------------------------------------------------------- §8.4–§8.5 item order, kerned pen
    /** §8.5: items in record order, a RUN's glyphs in pen order, a later one over an earlier; §8.4: p_(k+1) = p_k + adv_k
     *  (adv s8, negative here). Record: FILL L 5 6×4 at 0, then RUN [65 adv 4, 66 adv −1, 65] at x 0. */
    @Test
    fun laterItemsDrawOverEarlierAndTheKernedPenFollowsAdv_8_5() {
        val c = fixture()
        val rows = assertNotNull(EffectsSim.walkRows(c, TAB_ITEMS * 4, 0, 1, 0, 0, EffectsSim.Reads(0, 0)))
        val buf = ByteArray(STRIDE * 480)
        EffectsSim.rows(buf, STRIDE, Rect(0, 0, 640, 480), rows, 0, 4, 0, 10, 20, 15)
        fun px(x: Int, y: Int) = EffectsSim.nib(buf, STRIDE, 10 + x, 20 + y)
        // A (65) at 0: row 0 = 13 0 13 · B (66) at 4: 8 8 · A at 3 (4 − 1): its 0 at x 4 leaves B's 8, its 13 at x 5 wins
        assertEquals(listOf(13, 5, 13, 13, 8, 13), (0 until 6).map { px(it, 0) })
        assertEquals(listOf(5, 13, 5, 5, 13, 5), (0 until 6).map { px(it, 1) }, "A's row 1 (0 13 0) twice over the FILL; B's row 1 is 0 0")
        assertEquals(0, px(6, 0), "nothing past the last glyph")
    }

    // --------------------------------------------------------------------------------------- §8.5 the roles
    /** §8.5 roles 1 (out) and 2 (in), N = 0..4 over n = 8 steps, alphabet [78], one segment alone (every glyph without a
     *  partner): s = 1 + H2(seed, κ) mod (n − N), κ = (i << 16) | j (band 0, so κ = j: codes 0 and 32 counted — 66 is
     *  ordinal 2) and h = s + ⌈N / 2⌉: out shows its code before s, the noise for s ≤ t < h, nothing from h; in shows
     *  nothing before h, the noise for h ≤ t < s + N, its code from s + N (N 0: h = s, no noise; N 1: all the noise is
     *  out's). Code 32 (ordinal 1) shows no noise in any role; role 1 draws no PIECE or FILL, role 2 draws them every step. */
    @Test
    fun theRolesFollowTheirScheduleAndCode32ShowsNoNoise_8_5() {
        val c = fixture()
        val n = 8; val seed = 0x5343
        for (nN in 0..4) for (role in listOf(EffectsSim.ROLE_OUT, EffectsSim.ROLE_IN)) {
            val rows = assertNotNull(EffectsSim.walkRows(c, TAB_ROLES * 4, 0, 1, role, nN, EffectsSim.Reads(0, 0)))
            for (t in 0..n) {
                val buf = ByteArray(STRIDE * 480)
                EffectsSim.rows(buf, STRIDE, Rect(0, 0, 640, 480), rows, seed, n, t, 0, 50, 15)
                // the RUN [65 at 0, 32 at 4, 66 at 8], then PIECE (2×2 of 9) at 12, FILL L 6 2×2 at 16
                for ((j, code, x) in listOf(Triple(0, 65, 0), Triple(2, 66, 8))) {
                    val shows = split(role, seed, j, n, nN, t, code)
                    assertEquals(levelOf(shows), EffectsSim.nib(buf, STRIDE, x, 50), "N $nN role $role t $t glyph $j")
                }
                assertEquals(0, (4 until 7).sumOf { x -> (0 until 4).sumOf { y -> EffectsSim.nib(buf, STRIDE, x, 50 + y) } }, "N $nN role $role t $t: code 32 draws nothing, no noise")
                assertEquals(if (role == 2) 9 else 0, EffectsSim.nib(buf, STRIDE, 12, 50), "N $nN role $role t $t: the PIECE")
                assertEquals(if (role == 2) 6 else 0, EffectsSim.nib(buf, STRIDE, 16, 50), "N $nN role $role t $t: the FILL")
            }
        }
    }

    /** §8.5: κ's row part is the band's index i in the segment (r_i − aux0), never the table index q — on a RING table
     *  read from row 2 (bands 0..3 name q 2, 0, 1, 2: the same record at bands 0 and 3) and on a plain table from row −1
     *  (band 0 names nothing; bands 1..3 name q 0..2). Role 2, N 0: each glyph first shows at s = 1 + H2(seed, (i << 16) | j)
     *  mod n. The seed is one at which a key by q would move some glyph in each case. */
    @Test
    fun theKeysRowPartIsTheBandNotTheTableIndex_8_5() {
        val c = fixture()
        val n = 8
        val cases = listOf(Triple(TAB_PLACE_RING, 2, listOf(2, 0, 1, 2)), Triple(TAB_PLACE_PLAIN, -1, listOf(-1, 0, 1, 2)))
        fun s(seed: Int, row: Int, j: Int) = 1 + EffectsSim.umod(EffectsSim.h2(seed, (row shl 16) or j), n)
        val seed = (1..500).first { sd -> cases.all { (_, _, qs) -> qs.withIndex().any { (i, q) -> q >= 0 && PLACE_PENS[q].indices.any { j -> s(sd, i, j) != s(sd, q, j) } } } }
        for ((tab, aux0, qs) in cases) {
            val rows = assertNotNull(EffectsSim.walkRows(c, tab * 4, aux0, qs.size, EffectsSim.ROLE_IN, 0, EffectsSim.Reads(0, 0)))
            val first = HashMap<Pair<Int, Int>, Int>()
            for (t in 0..n) {
                val buf = ByteArray(STRIDE * 480)
                EffectsSim.rows(buf, STRIDE, Rect(0, 0, 640, 480), rows, seed, n, t, 20, 100, 15)
                for ((i, q) in qs.withIndex()) if (q >= 0) for ((j, pen) in PLACE_PENS[q].withIndex())
                    if (EffectsSim.nib(buf, STRIDE, 20 + pen, 100 + 10 * i) != 0) first.putIfAbsent(i to j, t)
            }
            for ((i, q) in qs.withIndex()) if (q >= 0) for (j in PLACE_PENS[q].indices)
                assertEquals(s(seed, i, j), first[i to j], "table $tab from $aux0: band $i (q $q) glyph $j")
        }
    }

    /** §8.5 "one place, one schedule": the leaving row (role 1) and the arriving row (role 2) over band 0 with equal seed,
     *  n and N — rows of different lengths and pens — each drawn alone; the code each shows at each place is read at its
     *  own pen. Where both have a glyph exactly one of the two shows one at every step (never both, never neither), as
     *  one kind-0 cell: old → noise → new with the hand-off at h. A glyph with no partner (the other row's code 32 there,
     *  or the other row shorter) runs its own half alone: old → ⌈N / 2⌉ noise → nothing; nothing → ⌊N / 2⌋ noise → new. */
    @Test
    fun theTwoRolesShowOneGlyphAPlaceAndALoneGlyphRunsItsHalf_8_5() {
        val c = fixture()
        val n = 9; val seed = 0x5343
        for (nN in 0..5) {
            val out = assertNotNull(EffectsSim.walkRows(c, TAB_PAIR * 4, 0, 1, EffectsSim.ROLE_OUT, nN, EffectsSim.Reads(0, 0)))
            val inn = assertNotNull(EffectsSim.walkRows(c, TAB_PAIR * 4, 1, 1, EffectsSim.ROLE_IN, nN, EffectsSim.Reads(0, 0)))
            for (t in 0..n) {
                fun read(r: EffectsSim.Rows, pens: List<Int>): List<Int> {
                    val buf = ByteArray(STRIDE * 480)
                    EffectsSim.rows(buf, STRIDE, Rect(0, 0, 640, 480), r, seed, n, t, 0, 0, 15)
                    return pens.map { codeAt(EffectsSim.nib(buf, STRIDE, it, 0)) }
                }
                val o = read(out, OLD_PENS); val i = read(inn, NEW_PENS)
                for (j in 0 until maxOf(OLD.size, NEW.size)) {
                    val old = OLD.getOrNull(j)?.takeIf { it != 32 }; val new = NEW.getOrNull(j)?.takeIf { it != 32 }
                    val s = 1 + EffectsSim.umod(EffectsSim.h2(seed, j), n - nN); val h = s + (nN + 1) / 2
                    val why = "N $nN t $t place $j"
                    if (old != null && new != null) {
                        assertEquals(1, listOf(o[j], i[j]).count { it != 0 }, "$why: one glyph drawn by the two ($o / $i)")
                        assertEquals(if (t < s) old else if (t < s + nN) 78 else new, if (t < h) o[j] else i[j], "$why: old → noise → new")
                    } else {
                        if (j < OLD.size) assertEquals(if (old == null || t >= h) 0 else if (t < s) old else 78, o[j], "$why: the leaving half alone")
                        if (j < NEW.size) assertEquals(if (new == null || t < h) 0 else if (t < s + nN) 78 else new, i[j], "$why: the arriving half alone")
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------- §8.5 `box`
    /** §8.5 `box` (opt bit 3, role 1): each glyph whose code is not 0 or 32 fills [X + p_k, X + p_k + adv_k) × the row's
     *  band with level 0 at every t < h, immediately before the glyph — over a backdrop of level 3. Record: band [0, 6),
     *  RUN at y 1 of [65 adv 4, 32 adv 4, 65 adv 2, 65 adv 4, 66 adv 0], PIECE at 30, FILL at 40. Its advance, not the
     *  glyph's width (column 3); the band, not the glyph's rows (row 5); a glyph's own 0 pixels show the box (1, 1); none
     *  for code 32 (5, 0) nor for adv 0 (14, 0), nor the PIECE or FILL; a later glyph's box covers the earlier glyph's
     *  column under it (10, 4: the third glyph's 13, the fourth's 0); clipped to the area; a noise code 32 keeps its box. */
    @Test
    fun boxFillsLevel0OverTheAdvanceByTheBandWhileTheLeavingGlyphDraws_8_5() {
        val c = fixture()
        val n = 8; val seed = 0x5343
        fun paint(tab: Int, nN: Int, t: Int, box: Boolean, area: Rect = Rect(0, 0, 640, 480)): (Int, Int) -> Int {
            val rows = assertNotNull(EffectsSim.walkRows(c, tab * 4, 0, 1, EffectsSim.ROLE_OUT, nN, EffectsSim.Reads(0, 0)))
            val buf = ByteArray(STRIDE * 480) { 0x33 }
            EffectsSim.rows(buf, STRIDE, area, rows, seed, n, t, 0, 0, 15, box)
            return { x, y -> EffectsSim.nib(buf, STRIDE, x, y) }
        }
        val s = IntArray(5) { j -> 1 + EffectsSim.umod(EffectsSim.h2(seed, j), n) }
        for (t in 0..n) for (box in listOf(true, false)) {
            val px = paint(TAB_BOX, 0, t, box)
            val b0 = if (box && t < s[0]) 0 else 3
            val why = "box $box t $t"
            assertEquals(b0, px(3, 0), "$why: the advance's column past the glyph")
            assertEquals(b0, px(1, 5), "$why: the band's row below the glyph")
            assertEquals(if (t < s[0]) 13 else 3, px(0, 1), "$why: the glyph")
            assertEquals(b0, px(1, 1), "$why: the glyph's own 0 pixel")
            for ((x, y) in listOf(5 to 0, 6 to 3, 14 to 0, 15 to 0, 30 to 0, 31 to 1, 40 to 0))
                assertEquals(3, px(x, y), "$why: no box at ($x, $y) — code 32, adv 0, the PIECE, the FILL")
            assertEquals(if (box && t < s[3]) 0 else if (t < s[2]) 13 else 3, px(10, 4), "$why: the later box over the earlier glyph")
            val clip = paint(TAB_BOX, 0, t, box, Rect(0, 0, 640, 3))
            assertEquals(3, clip(1, 5), "$why: clipped to the area")
            assertEquals(b0, clip(3, 0), "$why: inside the area")
        }
        // alphabet [32], N 3: out's noise is code 32, which draws nothing — the box stays by phase until h = s + 2
        val s3 = 1 + EffectsSim.umod(EffectsSim.h2(seed, 0), n - 3)
        for (t in 0..n) assertEquals(if (t < s3) 13 else if (t < s3 + 2) 0 else 3, paint(TAB_BOX32, 3, t, true)(0, 1), "noise 32, t $t")
    }

    /** §8.5: `box` "with role 0 or 2 it is 5"; ROWS with role 1 takes it (through the 114 on a C4 build). */
    @Test
    fun boxIsTakenWithRole1AndRefused5WithRole0Or2_8_5() {
        fun reason(seg: ByteArray): Int {
            val r = Rig()
            r.writeFixture()
            r.write(PROG4, prog2(0, track(AREA, 0, seg)))
            return if (r.msg(play(0, 20, PROG4, 1))) 0 else r.reason()
        }
        assertEquals(0, reason(rows(4, TAB_BOX, 0, 1, role = 1, opt = 8)), "role 1")
        assertEquals(0, reason(rows(4, TAB_BOX, 0, 1, role = 1, nN = 2, opt = 0x88)), "role 1, N 2, opt bit 7")
        assertEquals(5, reason(rows(4, TAB_BOX, 0, 1, role = 0, opt = 8)), "role 0")
        assertEquals(5, reason(rows(4, TAB_BOX, 0, 1, role = 2, opt = 8)), "role 2")
    }

    /** §8.5's box term: each code other than 0 and 32 adds min(max(adv, 0), Wa)·min(h, Ha) + 372 — 32 rows of one record
     *  (RING n 1; band 255) whose RUN holds one glyph 65 of adv 2 come to C = 8,000,000 with `box` (taken); adv 3 adds
     *  32·255 (12); without `box` both are taken. */
    @Test
    fun theBoxTermDecidesTheCap_8_5() {
        for ((adv, box, want) in listOf(Triple(2, true, 0), Triple(3, true, 12), Triple(2, false, 0), Triple(3, false, 0))) {
            val r = Rig()
            r.writeFixture()
            // 1,024 + 307,200 + 32·(64 + 163,264 + 75,584 + (118 + 64) + (64 + 328 + 255·adv + 372)) = 8,000,000 at adv 2
            r.write(REC_BOXCAP, record(0, 255, fillItem(15, 0, 0, 700, 255), fillItem(15, 0, 0, 640, 118), fillItem(15, 0, 0, 118, 1),
                run(15, FONT4, 0, 0, 65 to adv)))
            r.write(PROG4, prog2(0, track(Rect(0, 0, 640, 480), 0, rows(4, TAB_BOXCAP, 0, 32, role = 1, opt = if (box) 8 else 0))))
            assertEquals(want, if (r.msg(play(0, 20, PROG4, 1))) 0 else r.reason(), "adv $adv box $box")
        }
    }

    // --------------------------------------------------------------------------------- §8.4 the walk's refusals
    /** §8.4's malformed fields, each alone (the walk's 5: null); the well-formed fixture is taken. */
    @Test
    fun eachMalformedFieldOfTheTableAndRecordIs5_8_4() {
        fun walk(c: ByteArray, tab: Int = TAB_BAD, role: Int = 0, nN: Int = 0) = EffectsSim.walkRows(c, tab * 4, 0, 1, role, nN, EffectsSim.Reads(0, 0))
        fun with(rec: ByteArray, edit: (ByteArray) -> Unit = {}): ByteArray = fixture().also { put(it, REC_BAD * 4, rec); edit(it) }
        val run65 = run(15, FONT4, 0, 0, 65 to 4)
        assertNotNull(walk(with(record(0, 4, run65))), "the well-formed record")
        val bad = mapOf(
            "table n 0" to with(record(0, 4, run65)) { put16(it, TAB_BAD * 4, 0) },
            "table n 1025" to with(record(0, 4, run65)) { put16(it, TAB_BAD * 4, 1025) },
            "a table flag bit 1" to with(record(0, 4, run65)) { it[TAB_BAD * 4 + 6] = 2 },
            "the table's reserved byte" to with(record(0, 4, run65)) { it[TAB_BAD * 4 + 7] = 1 },
            "an entry outside the cache" to with(record(0, 4, run65)) { put16(it, TAB_BAD * 4 + 8, 0xFFFF) },
            "len cut" to with(record(0, 4, run65).also { put16(it, 0, it.size - 1) }),
            "len long" to with(record(0, 4, run65).also { put16(it, 0, it.size + 2) }),
            "len 3" to with(record(0, 4, run65).also { put16(it, 0, 3) }),
            "item type 0" to with(record(0, 4, run65, byteArrayOf(0, 0))),
            "item type 4" to with(record(0, 4, run65, byteArrayOf(4, 0))),
            "RUN n 0" to with(record(0, 4, run(15, FONT4, 0, 0))),
            "RUN's reserved byte" to with(record(0, 4, run65.copyOf().also { it[9] = 1 })),
            "a code 31" to with(record(0, 4, run(15, FONT4, 0, 0, 31 to 4))),
            "opt bit 4" to with(record(0, 4, run(0x1F, FONT4, 0, 0, 65 to 4))),
            "opt bit 5" to with(record(0, 4, run(0x2F, FONT4, 0, 0, 65 to 4))),
            "FILL w 0" to with(record(0, 4, fillItem(15, 0, 0, 0, 1))),
            "FILL h 0" to with(record(0, 4, fillItem(15, 0, 0, 1, 0))),
            "FILL's reserved byte" to with(record(0, 4, fillItem(15, 0, 0, 1, 1).also { it[9] = 1 })),
            "FILL opt bit 7" to with(record(0, 4, fillItem(0x8F, 0, 0, 1, 1))),
            "a PIECE record that does not decode" to with(record(0, 4, piece(15, BADIMG4, 0, 0))),
            "RUN ink one row past the band" to with(record(0, 4, run(15, FONT4, 0, 1, 65 to 4))),
            "RUN ink one row above the band" to with(record(0, 4, run(15, FONT4, 0, -1, 65 to 4))),
            "PIECE ink past the band" to with(record(0, 1, piece(15, IMG4, 0, 0))),
            "FILL ink past the band" to with(record(0, 4, fillItem(15, 0, 3, 1, 2))),
            "a font outside the cache" to with(record(0, 4, run(15, FARFONT4, 0, 0, 65 to 4))),
        )
        for ((why, c) in bad) assertNull(walk(c), why)
        // a RUN of only codes 0 and 32 names no glyph: its font is not read (outside the cache here) and its y is free
        assertNotNull(walk(with(record(0, 4, run(15, 0xFFFF, 0, 40, 32 to 4, 0 to 4)))), "a RUN of only code 32 and 0")
        // with role 1 or 2 and N ≥ 1 the alphabet must be named; with N = 0 or role 0 its off4 is not read
        val noAlpha = with(record(0, 4, run65)) { put16(it, TAB_BAD * 4 + 4, 0xFFFF) }
        assertNull(walk(noAlpha, role = 1, nN = 1), "a missing alphabet with N ≥ 1")
        assertNotNull(walk(noAlpha, role = 1, nN = 0)); assertNotNull(walk(noAlpha, role = 0, nN = 0))
        // the alphabet's glyphs are inside the band rule (the noise glyph 78 is 4 tall: in a band of 3, 5)
        assertNotNull(walk(with(record(0, 4, run65)), role = 2, nN = 1))
        assertNull(walk(with(record(0, 4, run(15, FONT4, 0, 0, 67 to 2))) { it[REC_BAD * 4 + 3] = 2 }, role = 2, nN = 1),
            "the alphabet's 4-row glyph in a band of 2")
        assertNotNull(walk(with(record(0, 4, run(15, FONT4, 0, 0, 67 to 2))) { it[REC_BAD * 4 + 3] = 2 }), "role 0: only 67's 2 rows")
    }

    /** §8.4's segment fields (5) and §8.4's n − N ≥ 1 (12), through the 114: role 3, m 0 and 33, h1 with role 0, h1
     *  bits 8–15, aux1 bits 6–7 and 10–15, w0 / anchor not 0; a RETARGET of a ROWS instance (12, §8.5). */
    @Test
    fun theSegmentsFieldsAre5AndNMinusNZeroIs12_8_4() {
        fun reason(seg: ByteArray): Int {
            val r = Rig()
            r.writeFixture()
            r.write(PROG4, prog2(0, track(AREA, 0, seg)))
            return if (r.msg(play(0, 20, PROG4, 1))) 0 else r.reason()
        }
        assertEquals(0, reason(rows(4, TAB_ROLES, 0, 1, role = 2, nN = 3)), "n − N = 1")
        val want = listOf(
            "role 3" to (rows(4, TAB_PLAIN, 0, 1, role = 3) to 5),
            "m 0" to (rows(4, TAB_PLAIN, 0, 0) to 5),
            "m 33" to (rows(4, TAB_PLAIN, 0, 33) to 5),
            "h1 with role 0" to (rows(4, TAB_PLAIN, 0, 1, nN = 1) to 5),
            "h1 bit 8" to (rows(4, TAB_ROLES, 0, 1, role = 1, nN = 0x101) to 5),
            "aux1 bit 6" to (rows(4, TAB_PLAIN, 0, 1, aux1Extra = 0x40) to 5),
            "aux1 bit 10" to (rows(4, TAB_PLAIN, 0, 1, aux1Extra = 0x400) to 5),
            "w0 1" to (rows(4, TAB_PLAIN, 0, 1, w0 = 1) to 5),
            "anchor 1" to (rows(4, TAB_PLAIN, 0, 1, anchor = 1) to 5),
            "opt bit 0" to (rows(4, TAB_PLAIN, 0, 1, opt = 1) to 5),
            "n − N = 0" to (rows(4, TAB_ROLES, 0, 1, role = 2, nN = 4) to 12),
        )
        for ((why, p) in want) assertEquals(p.second, reason(p.first), why)
        val r = Rig()
        r.writeFixture()
        r.write(PROG4, prog2(0, track(AREA, 0, rows(4, TAB_PLAIN, 0, 2))))
        assertTrue(r.msg(play(0, 20, PROG4, 1)))
        assertFalse(r.msg(byteArrayOf(26, 1, 0) + ByteArray(8)), "a RETARGET of a ROWS instance")
        assertEquals(12, r.reason())
    }

    /** §8.4: a SET decides the fields with every parameter 0 and walks no record — a ROWS segment whose aux1 comes from
     *  pref 17 has m = 0 at a SET: 5; the same program with aux1 in its own bytes is taken by the SET. */
    @Test
    fun aSetOfARowsSegmentWhoseAux1IsAParameterIs5_8_4() {
        for ((prefs, want) in listOf(0 to true, (0x80 or (17 shl 2) or 0) to false)) {
            val r = Rig()
            r.writeFixture()
            r.write(PROG4, prog2(0, track(AREA, 0, rows(4, TAB_PLAIN, 0, 2, pref0 = prefs))))
            assertTrue(r.msg(list(0, 0xFFFF, 4, 0, 8, 1)))
            assertEquals(want, r.msg(set(0, 4, 0, +1, 0, PROG4)), "pref 0x${prefs.toString(16)}")
            if (!want) assertEquals(5, r.reason())
        }
    }

    // ------------------------------------------------------------------------------------ §8.5 the read range
    /** §8.5 / §5.6: the read range holds the table, every named record, the alphabet (role ≠ 0, N ≥ 1), every font read
     *  and every glyph and PIECE record named; a cache write meeting it closes the instance first, one that misses does not. */
    @Test
    fun aWriteMeetingTheReadRangeClosesTheInstance_8_5() {
        val hits = mapOf("the table" to TAB_ROLES * 4, "the record" to REC_ROLES * 4 + 4, "glyph 65" to G65 * 4,
            "the font" to FONT4 * 4 + 200, "the alphabet" to ALPHA4 * 4, "the PIECE record" to IMG4 * 4, "the noise glyph" to G78 * 4)
        for ((why, at) in hits + ("a miss" to MISS4 * 4)) {
            val r = Rig()
            r.writeFixture()
            r.write(PROG4, prog2(0, track(AREA, 0, rows(8, TAB_ROLES, 0, 1, role = 2, nN = 2))))
            assertTrue(r.msg(play(0, 20, PROG4, 1)), why)
            assertNotNull(r.motion().slots[0])
            val b = ByteArray(4) { r.lens.textureCache!![at + it] }
            assertTrue(r.msg(byteArrayOf(19) + u16(at / 4) + u16(4) + b), "mode 19 at ${at / 4}")
            if (why == "a miss") assertNotNull(r.motion().slots[0], why) else assertNull(r.motion().slots[0], why)
        }
    }

    // ------------------------------------------------------------------------------------- §8.5 the budget term
    /** §8.5's term, worked by hand on one record named twice (RING n 1, m 2): per row 64 + RUN (64 + per code other than
     *  0/32 16·Lg + 10·g + 64 over its glyph and the alphabet's in its font) + PIECE (16·L + 10·w·h + 64) + FILL
     *  (min(w, Wa)·min(h, Ha) + 64); the program adds 1,024 + the backdrop's A. */
    @Test
    fun theBudgetTermWorkedByHand_8_5() {
        val c = fixture()
        val sim = MotionSim(effects = { true }, rows = { true })
        put(c, PROG4 * 4, prog2(0, track(Rect(0, 0, 40, 30), 0, rows(8, TAB_COST, 0, 2, role = 1, nN = 2))))
        val prog = sim.validate(c, PROG4, IntArray(4), MotionSim.Op.PLAY, armed = true) as MotionSim.Prog
        // glyph 65: 3×4, 9 B of RLE; 66: 2×4, 3 B; 78 (the alphabet's): 3×4, 5 B. The RUN's codes 65, 32, 66: 65 → Lg
        // max(9, 5) = 9, g 12; 66 → Lg max(3, 5) = 5, g max(8, 12) = 12. PIECE: 2×2 of 9, 1 B. FILL: 50×2 → min(50, 40)·2.
        val run = 64 + (16 * 9 + 10 * 12 + 64) + (16 * 5 + 10 * 12 + 64)
        val row = 64 + run + (16 * 1 + 10 * 4 + 64) + (40 * 2 + 64)
        assertEquals(1024L + 40 * 30 + 2L * row, sim.cost(prog))
    }

    /** §8.5 / §7.12: the cap decides on the term — 32 rows of one record (RING n 1) at C = 8,000,000 are taken; the same
     *  with each row one unit larger (C + 32) is 12. */
    @Test
    fun aRowsProgramAtTheCapIsTakenAndOverItRefused12_8_5() {
        for ((extra, want) in listOf(0 to 0, 1 to 12)) {
            val r = Rig()
            r.writeFixture()
            // 1,024 + 307,200 + 32·(64 + (640·255 + 64) + (640·120 + 64) + (w·1 + 64)) with w = 112: 8,000,000 u
            r.write(REC_CAP, record(0, 255, fillItem(15, 0, 0, 700, 255), fillItem(15, 0, 0, 640, 120), fillItem(15, 0, 0, 112 + extra, 1)))
            r.write(PROG4, prog2(0, track(Rect(0, 0, 640, 480), 0, rows(4, TAB_CAP, 0, 32))))
            assertEquals(want, if (r.msg(play(0, 20, PROG4, 1))) 0 else r.reason(), "extra $extra")
        }
    }

    // ----------------------------------------------------------------------------- §8.5 the picture claim
    /** §8.5: at any lvl(t) a row's pixels are its picture (each item painted with ⌊s·L / 15⌋, a source 0 never painted)
     *  DRAWn at lvl(t), over a level-0 backdrop: END in the shadow and the panel at every step of the two plays are the same. */
    @Test
    fun rowsAtEveryStepEqualTheirPictureDrawn_8_5() {
        val c = fixture()
        val rows = assertNotNull(EffectsSim.walkRows(c, TAB_ITEMS * 4, 0, 1, 0, 0, EffectsSim.Reads(0, 0)))
        val pic = ByteArray(STRIDE * 480)
        EffectsSim.rows(pic, STRIDE, Rect(0, 0, 640, 480), rows, 0, 4, 0, 0, 0, 15)
        val w = 12; val h = 4
        val img = u16(w) + u16(h) + rle(ByteArray(w * h) { EffectsSim.nib(pic, STRIDE, it % w, it / w).toByte() })
        fun crcs(prog: ByteArray): List<Long> {
            val r = Rig()
            r.writeFixture()
            r.write(PICIMG4, img)
            r.write(PROG4, prog)
            r.now = 5000
            assertTrue(r.msg(play(0, 20, PROG4, 1)))
            // a step paints the panel (the shadow holds END from the PLAY, §5.6), so the panel is compared at every step
            return listOf(r.sim.shadowCrc32(Arm.RIGHT)) + (1..6).map { k -> r.wake(5000L + (k - 1) * 20); r.sim.panelCrc32(Arm.RIGHT) }
        }
        val area = Rect(100, 100, 40, 20)
        val drawn = crcs(prog2(0, track(area, 0, seg2(DRAW, 6, ease = 1, kind = 0, src = PICIMG4, xL = 104, y = 108, dy = 3, lvl0 = 15, lvl1 = 2))))
        val asRows = crcs(prog2(0, track(area, 0, rows(6, TAB_ITEMS, 0, 1, ease = 1, x = 104, y = 108, dy = 3, lvl0 = 15, lvl1 = 2))))
        assertEquals(drawn, asRows)
        assertTrue(drawn.toSet().size >= 3, "the level and the place move: $drawn")
    }

    // ------------------------------------------------------------------------------- the fixture and the encoder
    private class Rig(val features: Int = C4, val arm: Arm = Arm.RIGHT) {
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features; it.clockIsOsTick = true }
        var now = 1000L
        val lens get() = if (arm == Arm.LEFT) sim.left else sim.right
        fun msg(m: ByteArray) = sim.conformanceMessage(arm, m, now)
        fun write(off4: Int, b: ByteArray) = assertTrue(msg(byteArrayOf(19) + u16(off4) + u16(b.size) + b), "mode 19 at $off4")
        fun wake(at: Long) { now = at; sim.conformanceWake(arm, now) }
        fun reason() = sim.refusalRecord(arm)[1]
        fun motion() = sim.motionForTest(arm)
        fun writeFixture() { val c = fixture(); for ((at, n) in FIXTURE_SPANS) write(at / 4, c.copyOfRange(at, at + n)) }
        init {
            sim.conformanceLease(arm, true, now)
            sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, ARMED, now)
            assertTrue(msg(CfwModes.keyframe(Zl.encodeCfw(ByteArray(STRIDE * 480) { 0x33 }))), "the keyframe (level 3 everywhere)")
        }
    }

    private companion object {
        const val C3 = 0xDFF
        const val C4 = 0x3DFF
        /** DRAW2 · ENGINE · BIND · ZWRITE · EFFECTS (stage 5's 0x7c; ROWS is gated by EFFECTS, §8.7). */
        const val ARMED = 0x7C
        const val STRIDE = 320
        const val DRAW = 2; const val GLYPHS = 6
        val AREA = Rect(0, 0, 200, 100)

        // the fixture's places (off4)
        const val PROG4 = 64
        const val FONT4 = 1024; const val FARFONT4 = 0x3FFF
        const val G65 = 1152; const val G66 = 1160; const val G67 = 1164; const val G78 = 1168
        const val ALPHA4 = 1200
        const val IMG4 = 1210; const val BADIMG4 = 1214; const val PICIMG4 = 1600
        const val TAB_PLAIN = 1280; const val TAB_RING = 1288; const val TAB_LUT = 1296; const val TAB_ITEMS = 1300
        const val TAB_ROLES = 1304; const val TAB_BAD = 1312; const val TAB_COST = 1316; const val TAB_CAP = 1320
        const val TAB_BOXCAP = 1324
        // K1b: the place, the pair and the box (1520..1587, written by [writeFixture]); the box cap's record, by its test
        const val TAB_PLACE_RING = 1520; const val TAB_PLACE_PLAIN = 1524; const val REC_P0 = 1528; const val REC_P1 = 1534; const val REC_P2 = 1540
        const val TAB_PAIR = 1548; const val REC_OLD = 1552; const val REC_NEW = 1560
        const val REC_BOX = 1568; const val TAB_BOX = 1580; const val TAB_BOX32 = 1584
        const val REC_BOXCAP = 1588
        const val ALPHA32 = 1202
        /** The three place records' pens (adv 6 each); the pair's two rows (old: role 1's; new: role 2's) and their pens. */
        val PLACE_PENS = listOf(listOf(0, 6, 12), listOf(0, 6), listOf(0, 6, 12, 18))
        val OLD = listOf(65, 66, 32, 66); val OLD_PENS = listOf(0, 6, 12, 18)
        val NEW = listOf(66, 32, 65, 65, 66, 65); val NEW_PENS = listOf(0, 7, 14, 21, 28, 35)
        const val REC_Q = 1344                          // three records q = 0..2, 8 words each
        const val REC_LUT = 1370; const val REC_ITEMS = 1390; const val REC_ROLES = 1410; const val REC_BAD = 1440
        const val REC_COST = 1470; const val REC_CAP = 1500
        const val MISS4 = 1900

        fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        fun put(c: ByteArray, at: Int, b: ByteArray) = b.copyInto(c, at)
        fun put16(c: ByteArray, at: Int, v: Int) = put(c, at, u16(v))
        /** The RLE (§4): a token `count << 4 | level`, count 1..15 (longer runs split). */
        fun rle(px: ByteArray): ByteArray {
            val out = ArrayList<Byte>()
            var i = 0
            while (i < px.size) {
                var n = 1
                while (i + n < px.size && px[i + n] == px[i] && n < 15) n++
                out += ((n shl 4) or px[i].toInt()).toByte(); i += n
            }
            return out.toByteArray()
        }
        fun glyph(w: Int, h: Int, vararg px: Int) = byteArrayOf(w.toByte(), h.toByte()) + rle(ByteArray(px.size) { px[it].toByte() })
        /** §8.4 the row table: n · pitch · alphabet off4 · flags · 0 · off4[n]. */
        fun table(pitch: Int, alpha4: Int, flags: Int, vararg entries: Int) =
            u16(entries.size) + u16(pitch) + u16(alpha4) + byteArrayOf(flags.toByte(), 0) + entries.fold(ByteArray(0)) { a, e -> a + u16(e) }
        /** §8.4 a row record: len · top s8 · h u8, then its items. */
        fun record(top: Int, h: Int, vararg items: ByteArray): ByteArray {
            val body = items.fold(ByteArray(0)) { a, i -> a + i }
            return u16(4 + body.size) + byteArrayOf(top.toByte(), h.toByte()) + body
        }
        /** RUN (10 + 2n): 1 · opt · font off4 · x · y · n · 0 · n × {code · adv}. */
        fun run(opt: Int, font4: Int, x: Int, y: Int, vararg glyphs: Pair<Int, Int>) =
            byteArrayOf(1, opt.toByte()) + u16(font4) + u16(x) + u16(y) + byteArrayOf(glyphs.size.toByte(), 0) +
                glyphs.fold(ByteArray(0)) { a, (code, adv) -> a + byteArrayOf(code.toByte(), adv.toByte()) }
        /** PIECE (8): 2 · opt · rec off4 · x · y. */
        fun piece(opt: Int, rec4: Int, x: Int, y: Int) = byteArrayOf(2, opt.toByte()) + u16(rec4) + u16(x) + u16(y)
        /** FILL (10): 3 · opt · x · y · w u16 · h u8 · 0. */
        fun fillItem(opt: Int, x: Int, y: Int, w: Int, h: Int) = byteArrayOf(3, opt.toByte()) + u16(x) + u16(y) + u16(w) + byteArrayOf(h.toByte(), 0)

        /** The byte ranges [writeFixture] sends (start, length). */
        val FIXTURE_SPANS = listOf(FONT4 * 4 - 4 to 4, FONT4 * 4 to 448, G65 * 4 to (ALPHA32 + 1 - G65) * 4, IMG4 * 4 to 32,
            TAB_PLAIN * 4 to (REC_CAP - TAB_PLAIN) * 4, TAB_PLACE_RING * 4 to (REC_BOXCAP - TAB_PLACE_RING) * 4, MISS4 * 4 to 4)

        /** §8.5's split (the table): what role [role] shows at place κ [kappa] at step [t] for a glyph of [code]. */
        fun split(role: Int, seed: Int, kappa: Int, n: Int, nN: Int, t: Int, code: Int): Int {
            val s = 1 + EffectsSim.umod(EffectsSim.h2(seed, kappa), n - nN); val h = s + (nN + 1) / 2
            return if (role == EffectsSim.ROLE_OUT) (if (t < s) code else if (t < h) 78 else 0)
                   else (if (t < h) 0 else if (t < s + nN) 78 else code)
        }
        /** The fixture's glyphs by their pixel (0, 0): 65 → 13, 66 → 8, the noise 78 → 5; and back. */
        fun levelOf(code: Int) = when (code) { 65 -> 13; 66 -> 8; 78 -> 5; else -> 0 }
        fun codeAt(level: Int) = when (level) { 13 -> 65; 8 -> 66; 5 -> 78; 0 -> 0; else -> error("level $level is no glyph's") }

        /** The cache the tests walk: a font of codes 65, 66, 67, 78; the alphabet [78]; a 2×2 PIECE record of level 9 and
         *  one that does not decode; and the tables and records each test names. */
        fun fixture(): ByteArray {
            val c = ByteArray(16384)
            put16(c, FONT4 * 4 - 2, G65)          // the entry a code 31 would read (font − 2) names a glyph: only the code rule refuses it
            put(c, FONT4 * 4, ByteArray(448).also { f -> for ((code, g) in listOf(65 to G65, 66 to G66, 67 to G67, 78 to G78)) put16(f, 2 * (code - 32), g) })
            put(c, G65 * 4, glyph(3, 4, 13, 0, 13, 0, 13, 0, 13, 13, 13, 0, 0, 13))      // 9 B of RLE
            put(c, G66 * 4, glyph(2, 4, 8, 8, 0, 0, 8, 8, 8, 8))                         // 3 B
            put(c, G67 * 4, glyph(2, 1, 13, 0))
            put(c, G78 * 4, glyph(3, 4, 5, 5, 5, 5, 0, 5, 5, 0, 5, 5, 5, 5))              // 5 B
            put(c, ALPHA4 * 4, byteArrayOf(1, 78))
            put(c, IMG4 * 4, u16(2) + u16(2) + byteArrayOf(0x49))
            put(c, BADIMG4 * 4, u16(2) + u16(2) + byteArrayOf(0x59))                    // five pixels of four: does not decode
            for (q in 0 until 3) put(c, (REC_Q + 8 * q) * 4, record(0, 1, fillItem(15, q, 0, 1, 1)))
            put(c, TAB_PLAIN * 4, table(2, 0xFFFF, 0, REC_Q, REC_Q + 8, REC_Q + 16))
            put(c, TAB_RING * 4, table(2, 0xFFFF, 1, REC_Q, REC_Q + 8, REC_Q + 16))
            put(c, REC_LUT * 4, record(0, 1, run(8, FONT4, 0, 0, 67 to 4), run(12, FONT4, 4, 0, 67 to 4), fillItem(8, 8, 0, 1, 1)))
            put(c, TAB_LUT * 4, table(0, 0xFFFF, 0, REC_LUT))
            put(c, REC_ITEMS * 4, record(0, 4, fillItem(5, 0, 0, 6, 4), run(15, FONT4, 0, 0, 65 to 4, 66 to -1, 65 to 4), piece(12, IMG4, 10, 0)))
            put(c, TAB_ITEMS * 4, table(0, 0xFFFF, 0, REC_ITEMS))
            put(c, REC_ROLES * 4, record(0, 4, run(15, FONT4, 0, 0, 65 to 4, 32 to 4, 66 to 4), piece(15, IMG4, 12, 0), fillItem(6, 16, 0, 2, 2)))
            put(c, TAB_ROLES * 4, table(0, ALPHA4, 0, REC_ROLES))
            put(c, REC_BAD * 4, record(0, 4, run(15, FONT4, 0, 0, 65 to 4)))
            put(c, TAB_BAD * 4, table(0, ALPHA4, 0, REC_BAD))
            put(c, REC_COST * 4, record(0, 4, run(15, FONT4, 0, 0, 65 to 4, 32 to 4, 66 to 4), piece(15, IMG4, 12, 0), fillItem(6, 0, 0, 50, 2)))
            put(c, TAB_COST * 4, table(0, ALPHA4, 1, REC_COST))
            put(c, TAB_CAP * 4, table(0, 0xFFFF, 1, REC_CAP))
            put(c, TAB_BOXCAP * 4, table(0, 0xFFFF, 1, REC_BOXCAP))
            put(c, ALPHA32 * 4, byteArrayOf(1, 32))
            put(c, REC_P0 * 4, record(0, 4, run(15, FONT4, 0, 0, 65 to 6, 66 to 6, 65 to 6)))
            put(c, REC_P1 * 4, record(0, 4, run(15, FONT4, 0, 0, 66 to 6, 65 to 6)))
            put(c, REC_P2 * 4, record(0, 4, run(15, FONT4, 0, 0, 65 to 6, 65 to 6, 66 to 6, 65 to 6)))
            put(c, TAB_PLACE_RING * 4, table(10, ALPHA4, 1, REC_P0, REC_P1, REC_P2))
            put(c, TAB_PLACE_PLAIN * 4, table(10, ALPHA4, 0, REC_P0, REC_P1, REC_P2))
            put(c, REC_OLD * 4, record(0, 4, run(15, FONT4, 0, 0, *OLD.map { it to 6 }.toTypedArray())))
            put(c, REC_NEW * 4, record(0, 4, run(15, FONT4, 0, 0, *NEW.map { it to 7 }.toTypedArray())))
            put(c, TAB_PAIR * 4, table(0, ALPHA4, 0, REC_OLD, REC_NEW))
            put(c, REC_BOX * 4, record(0, 6, run(15, FONT4, 0, 1, 65 to 4, 32 to 4, 65 to 2, 65 to 4, 66 to 0), piece(15, IMG4, 30, 0), fillItem(15, 40, 0, 2, 2)))
            put(c, TAB_BOX * 4, table(0, ALPHA4, 0, REC_BOX))
            put(c, TAB_BOX32 * 4, table(0, ALPHA32, 0, REC_BOX))
            put(c, REC_CAP * 4, record(0, 255, fillItem(15, 0, 0, 700, 255), fillItem(15, 0, 0, 640, 120), fillItem(15, 0, 0, 112, 1)))
            return c
        }

        /** §7.2's 40 bytes: §5.4's 32, then w0 · w1 · aux0 · aux1. */
        fun seg2(verb: Int, steps: Int, ease: Int = 0, kind: Int = 0, src: Int = 0, xL: Int = 0, xR: Int = 0, y: Int = 0,
                 dxL: Int = 0, dxR: Int = 0, dy: Int = 0, lvl0: Int = 0, lvl1: Int = 0, opt: Int = 0,
                 h0: Int = 0, h1: Int = 0, anchor: Int = 0, pref0: Int = 0, w0: Int = 0, w1: Int = 0, aux0: Int = 0, aux1: Int = 0): ByteArray =
            byteArrayOf(verb.toByte(), steps.toByte(), ease.toByte(), kind.toByte()) + u16(src) + u16(xL) + u16(xR) + u16(y) +
                u16(dxL) + u16(dxR) + u16(dy) + byteArrayOf(lvl0.toByte(), lvl1.toByte(), opt.toByte(), 0) + u16(0) +
                u16(h0) + u16(h1) + byteArrayOf(anchor.toByte(), 0, pref0.toByte(), 0) + u16(w0) + u16(w1) + u16(aux0) + u16(aux1)
        /** §8.4 a ROWS segment: src the table, aux0 the first row, aux1 = m | role << 8, h1 = N, h0 the seed. */
        fun rows(n: Int, tab4: Int, aux0: Int, m: Int, role: Int = 0, nN: Int = 0, x: Int = 0, y: Int = 0, dy: Int = 0, ease: Int = 0,
                 lvl0: Int = 15, lvl1: Int = 15, seed: Int = 0, opt: Int = 0, w0: Int = 0, anchor: Int = 0, aux1Extra: Int = 0, pref0: Int = 0) =
            seg2(GLYPHS, n, ease = ease, kind = 2, src = tab4, xL = x, y = y, dy = dy, lvl0 = lvl0, lvl1 = lvl1, opt = opt, h0 = seed,
                h1 = nN, anchor = anchor, pref0 = pref0, w0 = w0, aux0 = aux0, aux1 = m or (role shl 8) or aux1Extra)
        fun rect(r: Rect) = u16(r.x) + u16(r.y) + u16(r.w) + u16(r.h)
        fun track(area: Rect, backdrop: Int, vararg segs: ByteArray) =
            byteArrayOf(segs.size.toByte(), backdrop.toByte(), 0, 0) + rect(area) + segs.fold(ByteArray(0)) { a, s -> a + s }
        fun prog2(flags: Int, vararg tracks: ByteArray): ByteArray {
            val body = tracks.fold(ByteArray(0)) { a, t -> a + t }
            return byteArrayOf(2, tracks.size.toByte()) + u16(8 + body.size) + byteArrayOf(flags.toByte(), 0, 0, 0) + body
        }
        fun play(slot: Int, period: Int, prog4: Int, tag: Int) =
            byteArrayOf(26, 0, slot.toByte(), period.toByte()) + u16(prog4) + u16(tag) + u16(0) + ByteArray(8)
        fun set(entry: Int, id: Int, list: Int, step: Int, slot: Int, prog: Int) =
            byteArrayOf(27, 0, entry.toByte(), (if (id == 0) 4 else 0xFF).toByte(), id.toByte(), list.toByte(), step.toByte(), slot.toByte(), 34) + u16(prog) + ByteArray(12)
        fun list(list: Int, items: Int, count: Int, shift: Int, pitch: Int, mark: Int) =
            byteArrayOf(27, 2, list.toByte()) + u16(items) + u16(count) + u16(shift) + u16(pitch) + byteArrayOf(mark.toByte())
    }
}
