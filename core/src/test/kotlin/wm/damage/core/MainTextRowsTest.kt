package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.motion.BoxFace
import wm.damage.core.motion.Motion
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.motion.ScrollEffects
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.shell.ShellSettings
import wm.damage.core.wire.CfwModes

/**
 * Build C4 stage K3c (`FIRMWARE.md` §8.9; decisions D46 items 5 and 10, D53): Main's list on text rows where ROWS is in
 * force for it. Context for the reader: Adam's own glasses on his own firmware fork; display-rendering work, nothing here
 * contacts a device. Every case runs on the firmware model (`Motion.endOnModel`, the renderers the conformance vectors
 * check) with the staging's own cache bytes; Main is drawn through a cached text whose atlas holds its faces.
 */
class MainTextRowsTest {

    private val cache = CfwModes.CACHE2_MAX_RIDERS
    private val region = CfwModes.mainRegion(cache, true)
    private fun motion(e: ScrollEffect) = ListStaging.ScrollMotion.DEFAULT.copy(effect = e)
    private fun rig(h: Int, cached: Boolean = true) = MainLocalCheck.MainRig(BoxFace, h, MainLocalCheck.sampleRows(), cached = cached)
    private fun cacheOf(ms: ListStaging): ByteArray = ByteArray(ms.cacheSize).also { c -> for (b in ms.blobs) b.bytes.copyInto(c, b.off) }
    private fun panel(g: Gray8): ByteArray = Pack.rect(g, Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H))
    private fun nibble(b: ByteArray, x: Int, y: Int): Int = (b[y * (Geometry.PANEL_W / 2) + (x shr 1)].toInt() and 0xFF).let { if (x and 1 == 0) it shr 4 else it and 0x0F }
    private fun differModel(nib: ByteArray, want: Gray8, areas: List<Rect>): Int {
        var n = 0
        for (r in areas) for (y in r.y until r.bottom) for (x in r.x until r.right) if (nibble(nib, x, y) != Pack.level(want[x, y])) n++
        return n
    }
    private fun form(ms: ListStaging) = ms.blobs.map { Triple(it.name, it.off, it.bytes.toList()) }

    /** One notch as the glasses fire it on [ms]'s bound list (the list's own prediction, across a ring list's wrap). */
    private class Notch(val pan: ListStaging.Pan, val c: Int, val to: Int, val p: IntArray)
    private fun notches(ms: ListStaging): List<Notch> {
        val list = ms.boundList(1)
        val out = ArrayList<Notch>()
        for (pan in ms.pans) {
            val le = list.entries.first { !it.isTap && it.step == pan.step }
            for (c in 0 until ms.rows) {
                val f = list.predict(c, le) as? wm.damage.core.local.BoundList.Fire.Drew ?: continue
                out += Notch(pan, c, f.cursor, f.p!!)
            }
        }
        return out
    }

    /**
     * D46 item 10: where ROWS is in force for Main and the asked effect plays on text rows (None, Depth, Slide, Fall,
     * Scramble), the text-row part takes the start of Main's region — the row table, the band table, the face block and
     * the records ([tables, faces][rows], §8.9) — Main's pictures after it; one row record and one band record per row,
     * both tables RING exactly where the staging is the ring form; the effect plays itself in version 2, every pan's
     * segments GLYPHS ROWS (no DRAW of a picture). Printed: the part's size at each height.
     */
    @Test
    fun mainIsOnTextRowsFirstInItsRegion_K3c() {
        val sizes = ArrayList<String>()
        for (h in ShellSettings.HEIGHTS) {
            val rig = rig(h)
            for (e in ScrollEffects.ROWS_EFFECTS) {
                val ms = rig.staging(cache, region, motion(e), rows = true)
                val what = "h$h ${e.word}"
                val tr = assertNotNull(ms.textRows, "$what: on text rows (${ms.rowsRefused})")
                assertNull(ms.rowsRefused, what)
                assertEquals(region.first, tr.at, "$what: the text rows at the start of Main's region")
                assertEquals(region.first, ms.start, "$what: the staging starts with them")
                assertEquals("text rows", ms.blobs.last().name, "$what: the text rows' record")
                assertTrue(ms.blobs.dropLast(1).all { it.off >= tr.end }, "$what: every picture after the text rows: ${ms.blobs.map { it.name to it.off }}")
                assertEquals(ms.rows, tr.rows.rows.size, "$what: a row record per row")
                assertEquals(ms.rows, tr.bands.rows.size, "$what: a band record per row")
                assertEquals(ms.ring, tr.rows.ring, "$what: RING where the staging is the ring form")
                assertEquals(ms.ring, tr.bands.ring, what)
                assertEquals(ScrollEffects.Plays(e, true), ms.plays, "$what: plays itself on the rows")
                for (pan in ms.pans) for (t in pan.program.tracks) for (s in t.segments) if (s.verb != Motion.WAIT)
                    assertTrue(s.verb == Motion.GLYPHS && s.kind == Motion.ROWS, "$what step ${pan.step}: a segment of verb ${s.verb} kind ${s.kind}")
                if (e == ScrollEffect.DEPTH) sizes += "h$h: text rows ${tr.bytes.size} B at ${tr.at}..${tr.end}, the staging ${ms.start}..${ms.end} (${ms.end - ms.start} B)"
            }
        }
        println("K3c layout (BoxFace, modeled):\n" + sizes.joinToString("\n"))
    }

    /**
     * §8.9, D46 item 10: at EVERY cursor a notch lands on, both directions, across the wrap on a ring list, at the four
     * heights, for each effect on text rows: the model's END (the firmware model drawing the ROWS segments from the
     * staging's cache bytes) is Main's own paint at the new cursor in the program's areas, and so is the phone's belief
     * (`ListStaging.paintEnd`, drawn from Main's pictures of the rows named). Every PLAY passes the offline checks, the
     * step budget among them (`Motion.play`).
     */
    @Test
    fun endIsMainsPaintOnTheModelAndInBeliefAtEveryCursor_K3c() {
        var n = 0
        for (h in ShellSettings.HEIGHTS) {
            val rig = rig(h)
            for (e in ScrollEffects.ROWS_EFFECTS) {
                val ms = rig.staging(cache, region, motion(e), rows = true)
                assertNotNull(ms.textRows, "h$h ${e.word}: on text rows (${ms.rowsRefused})")
                val img = cacheOf(ms)
                for (nt in notches(ms)) {
                    Motion.play(nt.pan.program, ListStaging.SLOT, ms.period, 1, 0, nt.p)
                    for (left in listOf(true, false)) {
                        val base = panel(rig.truth(nt.c, left))
                        val end = Motion.endOnModel(nt.pan.program, nt.p, img, base, base, left)
                        val what = "h$h ${e.word} step ${nt.pan.step} ${nt.c}→${nt.to} left=$left"
                        assertEquals(0, differModel(end, rig.truth(nt.to, left), nt.pan.areas(left)), "$what: px where the model's END is not Main's paint at ${nt.to}")
                        val belief = rig.truth(nt.c, left).copy().also { ms.paintEnd(nt.pan, nt.p, left, it) }
                        assertEquals(0, differModel(end, belief, nt.pan.areas(left)), "$what: px where belief's END is not the model's")
                    }
                    n++
                }
            }
        }
        println("K3c END (BoxFace, modeled): the model's END = Main's paint = belief at $n notches on text rows")
    }

    /**
     * D46 item 5 and §8.9's Scramble: each pair of tracks is the arriving rows (role 2, a level-0 backdrop) then the
     * leaving rows (role 1, no backdrop, `box` on — one constant), equal in table, rows, n, N, origin and motion, with
     * one seed: Main's seed plus the pair's place in program order — so no two pairs of a pan share a seed.
     */
    @Test
    fun scrambleOnTextRowsIsPairsWithASeedEachAndBoxOnTheLeaving_K3c() {
        for (h in ShellSettings.HEIGHTS) {
            val ms = rig(h).staging(cache, region, motion(ScrollEffect.SCRAMBLE), rows = true)
            assertNotNull(ms.textRows, "h$h: on text rows (${ms.rowsRefused})")
            for (pan in ms.pans) {
                val what = "h$h step ${pan.step}"
                val tracks = pan.program.tracks
                assertEquals(0, tracks.size % 2, "$what: tracks in pairs")
                for (i in tracks.indices step 2) {
                    val a = tracks[i]; val b = tracks[i + 1]
                    val sa = a.segments.single(); val sb = b.segments.single()
                    assertTrue(a.backdrop is Motion.Backdrop.Level && (a.backdrop as Motion.Backdrop.Level).code == 0, "$what pair ${i / 2}: the arriving track has a level-0 backdrop")
                    assertTrue(b.backdrop is Motion.Backdrop.None, "$what pair ${i / 2}: the leaving track draws over it")
                    assertEquals(Motion.ROLE_IN, (sa.aux1 shr 8) and 3, "$what pair ${i / 2}: arriving first")
                    assertEquals(Motion.ROLE_OUT, (sb.aux1 shr 8) and 3, "$what pair ${i / 2}: leaving after")
                    assertEquals(Motion.ROWS_BOX, sb.opt and Motion.ROWS_BOX, "$what pair ${i / 2}: box on the leaving rows")
                    assertEquals(0, sa.opt and Motion.ROWS_BOX, "$what pair ${i / 2}: box is role 1's only")
                    assertEquals(ScrollEffects.SCRAMBLE_SEED + i / 2, sa.h0, "$what pair ${i / 2}: Main's seed plus the pair's place")
                    assertEquals(sa.h0, sb.h0, "$what pair ${i / 2}: one seed a pair")
                    assertEquals(listOf(sa.src, sa.aux1 and 0x3F, sa.steps, sa.h1, sa.xL, sa.xR, sa.y, sa.dy), listOf(sb.src, sb.aux1 and 0x3F, sb.steps, sb.h1, sb.xL, sb.xR, sb.y, sb.dy),
                        "$what pair ${i / 2}: table, rows, n, N, origin and motion equal")
                }
            }
        }
    }

    /**
     * D46 item 10: a session where ROWS is not in force for Main has stage 5's staging byte for byte — and so does one
     * where it is but the asked effect does not play on text rows (Crush, Flip, Matrix keep their pictures), and one
     * whose rows cannot be text rows (here: no paint recorded, cached text off), which keeps the reason.
     */
    @Test
    fun elsewhereTheStagingIsStageFivesByteForByte_K3c() {
        for (h in ShellSettings.HEIGHTS) {
            val rig = rig(h)
            // §8.9: Crush and Flip stay pictures; Matrix keeps its rain on pictures in this build
            for (e in listOf(ScrollEffect.CRUSH, ScrollEffect.FLIP, ScrollEffect.MATRIX)) {
                val s5 = rig.staging(cache, region, motion(e), stage5 = true)
                val s6 = rig.staging(cache, region, motion(e), rows = true)
                assertNull(s6.textRows, "h$h ${e.word}: keeps its pictures")
                assertNull(s6.rowsRefused, "h$h ${e.word}")
                assertEquals(form(s5), form(s6), "h$h ${e.word}: stage 5's staging, byte for byte")
            }
            val plain = rig(h, cached = false)
            val s5 = plain.staging(cache, region, motion(ScrollEffect.DEPTH), stage5 = true)
            val s6 = plain.staging(cache, region, motion(ScrollEffect.DEPTH), rows = true)
            assertNull(s6.textRows, "h$h: no paint recorded, no text rows")
            assertTrue(s6.rowsRefused?.contains("cached text is off") == true, "h$h: the reason kept: ${s6.rowsRefused}")
            assertEquals(form(s5), form(s6), "h$h: stage 5's staging, byte for byte")
        }
    }

    /**
     * D53 (3): a row the description refuses — here a summary with "…" (outside the atlas's 32..255: the host draws it,
     * as Settings' "global · reader · …" on his glasses) — goes as pixels, one PIECE of its own picture, its reason
     * kept; the list stays on text rows, and END is Main's paint and belief at every cursor both ways, at a ring height
     * and a plain one, for Depth and Scramble.
     */
    @Test
    fun aRowThatCannotBeTextGoesAsPixelsAndTheListStaysOnTextRows_K3c() {
        var n = 0
        for (h in listOf(352, 480)) {
            val rows = MainLocalCheck.sampleRows().also { it[2].s = wm.damage.core.shell.DamageWindow.Summary("global · reader · …", detail = "24 items") }
            val rig = MainLocalCheck.MainRig(BoxFace, h, rows, cached = true)
            for (e in listOf(ScrollEffect.DEPTH, ScrollEffect.SCRAMBLE)) {
                val ms = rig.staging(cache, region, motion(e), rows = true)
                val tr = assertNotNull(ms.textRows, "h$h ${e.word}: on text rows (${ms.rowsRefused})")
                assertTrue(tr.asPixels.isNotEmpty() && tr.asPixels.all { "row 2 of Main" in it }, "h$h ${e.word}: row 2 alone as pixels: ${tr.asPixels}")
                assertTrue(tr.rows.rows[2].items.single() is Motion.Piece, "h$h ${e.word}: row 2's record is one PIECE")
                val img = cacheOf(ms)
                for (nt in notches(ms)) {
                    Motion.play(nt.pan.program, ListStaging.SLOT, ms.period, 1, 0, nt.p)
                    for (left in listOf(true, false)) {
                        val base = panel(rig.truth(nt.c, left))
                        val end = Motion.endOnModel(nt.pan.program, nt.p, img, base, base, left)
                        val what = "h$h ${e.word} step ${nt.pan.step} ${nt.c}→${nt.to} left=$left"
                        assertEquals(0, differModel(end, rig.truth(nt.to, left), nt.pan.areas(left)), "$what: px where the model's END is not Main's paint")
                        val belief = rig.truth(nt.c, left).copy().also { ms.paintEnd(nt.pan, nt.p, left, it) }
                        assertEquals(0, differModel(end, belief, nt.pan.areas(left)), "$what: px where belief's END is not the model's")
                    }
                    n++
                }
            }
        }
        println("K3c as pixels (BoxFace, modeled): END = paint = belief at $n notches with row 2 as one PIECE")
    }

    /**
     * The records rule at a text-row staging: a change of effect among those that play on text rows re-makes the pans
     * alone (their own pans, still on the rows); a change out of them is staged again whole; and at a staging asked on
     * text rows that kept its pictures for its effect, a change to one that plays on them is staged again whole. A row
     * re-staged with no change is the same; one that must be re-staged is not done in place (Main is staged again whole).
     */
    @Test
    fun aChangeOutOfTextRowsIsStagedAgainWhole_K3c() {
        val rig = rig(352)
        val fx = MainLocalCheck.effectsAt(true)
        val ms = rig.staging(cache, region, motion(ScrollEffect.DEPTH), rows = true)
        assertNotNull(ms.textRows)
        assertNull(ms.recordsRule(motion(ScrollEffect.SLIDE), fx), "Slide plays on the rows")
        assertNotNull(ms.recordsRule(motion(ScrollEffect.MATRIX), fx), "Matrix does not")
        assertNotNull(ms.recordsRule(motion(ScrollEffect.CRUSH), fx), "Crush does not")
        val made = ms.remake(motion(ScrollEffect.FALL), fx)
        assertTrue(made is ListStaging.Remake.Owed, "Fall's pans re-made beside the rows: ${(made as? ListStaging.Remake.NoRoom)?.why}")
        val owed = made as ListStaging.Remake.Owed
        for (pan in owed.programs.pans) for (t in pan.program.tracks) for (s in t.segments) if (s.verb != Motion.WAIT)
            assertTrue(s.verb == Motion.GLYPHS && s.kind == Motion.ROWS, "Fall's re-made pans draw the rows")
        val crush = rig.staging(cache, region, motion(ScrollEffect.CRUSH), rows = true)
        assertNull(crush.textRows)
        assertNotNull(crush.recordsRule(motion(ScrollEffect.DEPTH), fx), "a change to Depth goes on text rows: staged again whole")
        assertTrue(ms.restage(2, rig.view, rig.kit, { _, b -> b() }, runs = rig.cachedText) is ListStaging.Restage.Same, "an unchanged row is the same")
    }

    /**
     * A changed row at a text-row staging (Music's time each second, re-staged at most every 5 s) is written in place: its
     * pictures as at stage 5 and its two records in their room, where the tables name them — each record byte for byte
     * the one a fresh staging of the same rows makes over the same face block (whose END on the model is Main's paint:
     * [endIsMainsPaintOnTheModelAndInBeliefAtEveryCursor_K3c], drawn here again on the fresh staging), and the belief
     * after the write is Main's new paint at every cursor both ways. At a ring height and a plain one, for Depth and
     * Scramble. A change that draws more glyphs than the staging's fit counted stages Main again whole.
     * (The model is not run on the old staging's pans after the write: `Motion.endOnModel` writes a program's own copy of
     * its row records — taken when the program was made — over the cache, and the shell never sends that copy: `layPans`
     * writes the program's bytes alone, the records are the staging's.)
     */
    @Test
    fun aChangedRowIsWrittenInPlaceAndEndHoldsAfterIt_K3c() {
        var n = 0
        val relay: (Gray8, () -> Unit) -> Unit = { _, b -> b() }
        for (h in listOf(352, 480)) for (e in listOf(ScrollEffect.DEPTH, ScrollEffect.SCRAMBLE)) {
            val rows = MainLocalCheck.sampleRows()
            val rig = MainLocalCheck.MainRig(BoxFace, h, rows, cached = true)
            val ms = rig.staging(cache, region, motion(e), rows = true)
            val tr = assertNotNull(ms.textRows, "h$h ${e.word}: on text rows (${ms.rowsRefused})")
            val music = rows.indexOfFirst { it.id == "music" }
            rows[music].s = rows[music].s.copy(detail = "2:31 / 4:5") // fewer glyphs: [BoxFace] draws every glyph alike
            rig.repainted()
            val r = ms.restage(music, rig.view, rig.kit, relay, runs = rig.cachedText)
            assertTrue(r is ListStaging.Restage.Changed, "h$h ${e.word}: written in place, not $r")
            assertEquals(listOf(music, ms.rows + music), r.rowRecs.map { it.first }, "h$h ${e.word}: the row's two records")
            assertEquals(r.rowRecs.map { tr.recAt[it.first] }, r.rowWrites.map { it.off }, "h$h ${e.word}: each where its table names it")
            ms.apply(r)
            val fresh = rig.staging(cache, region, motion(e), rows = true)
            val ft = assertNotNull(fresh.textRows, "h$h ${e.word}: the fresh staging on text rows")
            assertTrue(ft.faces!!.bytes.contentEquals(tr.faces!!.bytes), "h$h ${e.word}: the same face block (else the records' bytes are not comparable)")
            for ((k, rec) in r.rowRecs) {
                assertTrue(ft.recs[k].bytes.contentEquals(rec.bytes), "h$h ${e.word}: record $k as a fresh staging makes it")
                assertTrue(tr.recs[k] === rec, "h$h ${e.word}: record $k kept as written")
            }
            val img = cacheOf(fresh)
            for (nt in notches(fresh)) {
                Motion.play(nt.pan.program, ListStaging.SLOT, fresh.period, 1, 0, nt.p)
                for (left in listOf(true, false)) {
                    val base = panel(rig.truth(nt.c, left))
                    val end = Motion.endOnModel(nt.pan.program, nt.p, img, base, base, left)
                    assertEquals(0, differModel(end, rig.truth(nt.to, left), nt.pan.areas(left)), "h$h ${e.word} fresh step ${nt.pan.step} ${nt.c}→${nt.to} left=$left: px where the model's END is not Main's new paint")
                }
            }
            for (nt in notches(ms)) {
                for (left in listOf(true, false)) {
                    val belief = rig.truth(nt.c, left).copy().also { ms.paintEnd(nt.pan, nt.p, left, it) }
                    val want = rig.truth(nt.to, left)
                    var d = 0
                    for (a in nt.pan.areas(left)) for (y in a.y until a.bottom) for (x in a.x until a.right) if (Pack.level(belief[x, y]) != Pack.level(want[x, y])) d++
                    assertEquals(0, d, "h$h ${e.word} step ${nt.pan.step} ${nt.c}→${nt.to} left=$left: px where belief's END after the write is not Main's new paint")
                }
                n++
            }
            rows[music].s = rows[music].s.copy(detail = "12:32 / 14:05")
            rig.repainted()
            val more = ms.restage(music, rig.view, rig.kit, relay, runs = rig.cachedText)
            assertTrue(more is ListStaging.Restage.Outgrown, "h$h ${e.word}: more glyphs than the fit counted — staged again whole, not $more")
        }
        println("K3c in place (BoxFace, modeled): records = a fresh staging's, END on the fresh staging = new paint, belief = new paint at $n notches after a row's records were written in place")
    }
}
