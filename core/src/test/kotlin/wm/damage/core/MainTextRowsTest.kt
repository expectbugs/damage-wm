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
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.shell.ShellSettings
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg

/**
 * C4 K3F (reader b's finding 10): [BoxFace]'s sizes with every character's pixels its own — a stem, and a bar for each bit
 * of its code — so a wrong code, or an old record drawn for a new one, shows as pixels ([BoxFace] draws every capital
 * alike). Its glyphs stay small records, so Main's staging stays near its size with the real face.
 */
internal open class CodeFace : TextRasterizer by BoxFace {
    override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
        val h = BoxFace.metrics(font).let { it.ascent + it.descent }
        for ((i, ch) in text.withIndex()) {
            if (ch == ' ') continue
            val x0 = x + BoxFace.measure(text.substring(0, i), font)
            val w = BoxFace.measure(ch.toString(), font) - 1
            surface.fillRect(x0, y + 1, 1, h - 2, level)
            val c = ch.code xor (ch.code shr 8)
            for (b in 0 until 8) if (c shr b and 1 == 1) surface.fillRect(x0 + 1, y + 1 + b * (h - 2) / 8, w - 1, 1, level)
        }
    }
}

/** [CodeFace]'s sizes with one bar a character, as wide as its advance: rows full of the narrowest letters, whose pictures
 *  still fit Main's region (a stem each would not: 154 KB at 288, modeled). */
internal class BarFace : CodeFace() {
    override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
        val h = BoxFace.metrics(font).let { it.ascent + it.descent }
        for ((i, ch) in text.withIndex()) if (ch != ' ') surface.fillRect(x + BoxFace.measure(text.substring(0, i), font), y + h / 2, BoxFace.measure(ch.toString(), font), 1, level)
    }
}

/** The glasses' side of a changed row (C4 K3F, reader b's finding 8): [ms] written to the firmware model and its list SET
 *  once; a re-stage's writes go on top ([write]) and nothing of the staging is written again, so what a notch or a tap draws
 *  is the old cache, those writes and the OLD programs. */
internal class RowsGlass(val rig: MainLocalCheck.MainRig, val ms: ListStaging) {
    val fails = ArrayList<String>()
    private val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = 0x1dff; it.clockIsOsTick = true }
    private val lens = MainLocalCheck.Lens(sim, ms.cacheSize)
    private val list = ms.boundList(1)
    init {
        for (arm in Arm.entries) {
            sim.conformanceLease(arm, true, lens.now)
            sim.conformanceControl(arm, DamageMsg.OP_CACHE_SIZE, ms.cacheSize / 1024, lens.now)
            sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, MainLocalCheck.flags(true), lens.now)
        }
        for (b in ms.blobs) lens.write(b.off, b.bytes, b.name, fails)
        for (m in list.sets()) lens.send("a SET", m, fails)
        lens.send("the LIST", list.listMessage(0), fails)
    }
    fun write(r: ListStaging.Restage.Changed) { for (w in r.writes) lens.write(w.off, w.bytes, w.what, fails) }
    /** The lens with Main drawn at cursor [c], the list's cursor there. */
    private fun at(c: Int) {
        lens.now += 1_000
        lens.keyframe(rig.truth(c, true), rig.truth(c, false))
        lens.send("DISCARD to cursor $c", CfwModes.motionDiscard(ListStaging.SLOT, 1, ListStaging.LIST, c), fails)
    }
    /** Every notch of the list through the input hook: after its last step both lenses hold Main's own paint at the new
     *  cursor in the pan's areas. Returns the notches. */
    fun notchesDrawMain(what: String): Int {
        var n = 0
        for (c in 0 until ms.rows) for (id in listOf(CfwModes.EV_UPROLL, CfwModes.EV_DOWNROLL)) {
            val e = list.entryFor(id)!!
            val f = list.predict(c, e) as? wm.damage.core.local.BoundList.Fire.Drew ?: continue
            at(c)
            val a = lens.fire(CfwModes.DEV_RING, e.eventId)
            assertTrue(a != null && a.outcome == DamageMsg.APPLIED_DREW && a.cursor == f.cursor, "$what: the notch $c→${f.cursor} drew: ${a?.describe()}")
            val t0 = lens.now
            for (k in 0..ms.programAt(a.prog!!).stepsWith(a.params!!)) lens.wake(t0 + k.toLong() * e.period)
            for (arm in Arm.entries) {
                val left = arm == Arm.LEFT
                assertEquals(0, MainLocalCheck.differ(lens.panel(arm), rig.truth(f.cursor, left), ms.pan(ListStaging.WHOLE, e.step).areas(left)),
                    "$what: px where $arm's last step of the notch $c→${f.cursor} is not Main's paint")
            }
            n++
        }
        assertTrue(fails.isEmpty(), "$what: $fails")
        return n
    }

    /** C4 K4a: the ring's tap at every cursor through the input hook (the press entry, `Taps · glasses`): the report as
     *  predicted, each step drawn, and at HOLD both lenses hold Main's band at the press depth — which is belief's END of the
     *  press — with Main's paint around it. Returns the taps. */
    fun tapsPressTheBand(what: String): Int {
        val e = list.entryFor(CfwModes.EV_TAP)!!
        for (c in 0 until ms.rows) {
            at(c)
            val f = list.predict(c, e) as wm.damage.core.local.BoundList.Fire.Drew
            val a = lens.fire(CfwModes.DEV_RING, e.eventId)
            assertTrue(a != null && a.outcome == DamageMsg.APPLIED_DREW && a.cursor == c && a.prog == ms.press.prog4 && a.params.contentEquals(f.p!!), "$what: the tap at $c: ${a?.describe()}, predicted P ${f.p?.toList()}")
            val t0 = lens.now
            for (k in 0..ListStaging.PRESS_T) lens.wake(t0 + k.toLong() * e.period)
            for (arm in Arm.entries) {
                val left = arm == Arm.LEFT
                val areas = ms.press.areas(left)
                assertEquals(0, MainLocalCheck.differ(lens.panel(arm), rig.truth(c, left, band = ms.press.pressD), areas), "$what: px of the press at $c, $arm, that are not Main's band at depth ${ms.press.pressD}")
                val belief = rig.truth(c, left).copy().also { ms.paintEndOf(ms.press.prog4, f.p!!, left, it) }
                assertEquals(0, MainLocalCheck.differ(lens.panel(arm), belief, null), "$what: px where the press held at $c, $arm, is not belief's END of it on Main's paint")
            }
        }
        assertTrue(fails.isEmpty(), "$what: $fails")
        return ms.rows
    }
}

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
    private fun rig(h: Int, cached: Boolean = true, face: TextRasterizer = BoxFace) = MainLocalCheck.MainRig(face, h, MainLocalCheck.sampleRows(), cached = cached)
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
     * Scramble, Matrix), the text-row part takes the start of Main's region — the row table, the band table, the face block and
     * the records ([tables, faces][rows], §8.9; what follows it: `MainFinalLayoutTest`); one row record and one band record per row,
     * both tables RING exactly where the staging is the ring form; the effect plays itself in version 2, every pan's
     * segments GLYPHS ROWS (no DRAW of a picture; Matrix's rain, GLYPHS RAIN, beside them). Printed: the part's size at each height.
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
                assertEquals("text rows", ms.blobs.first().name, "$what: the text rows' record")
                assertEquals(ms.rows, tr.rows.rows.size, "$what: a row record per row")
                assertEquals(ms.rows, tr.bands.rows.size, "$what: a band record per row")
                assertEquals(ms.ring, tr.rows.ring, "$what: RING where the staging is the ring form")
                assertEquals(ms.ring, tr.bands.ring, what)
                assertEquals(ScrollEffects.Plays(e, true), ms.plays, "$what: plays itself on the rows")
                for (pan in ms.pans) for (t in pan.program.tracks) for (s in t.segments) if (s.verb != Motion.WAIT)
                    assertTrue(s.verb == Motion.GLYPHS && (s.kind == Motion.ROWS || e == ScrollEffect.MATRIX && s.kind == Motion.RAIN), "$what step ${pan.step}: a segment of verb ${s.verb} kind ${s.kind}")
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
            val rig = rig(h, face = CodeFace())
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
        println("K3c END (CodeFace, modeled): the model's END = Main's paint = belief at $n notches on text rows")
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
     * where it is but the asked effect does not play on text rows (Crush and Flip keep their pictures), and one
     * whose rows cannot be text rows (here: no paint recorded, cached text off), which keeps the reason.
     */
    @Test
    fun elsewhereTheStagingIsStageFivesByteForByte_K3c() {
        for (h in ShellSettings.HEIGHTS) {
            val rig = rig(h)
            // §8.9: Crush and Flip stay pictures
            for (e in listOf(ScrollEffect.CRUSH, ScrollEffect.FLIP)) {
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

    /** A face whose "…" leaves ink past where its draw is read (`CachedText.hostUnit`): its row is in no record whole. */
    private class StrayInk : CodeFace() {
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {
            super.draw(surface, x, y, text, font, level)
            if ('…' in text) surface.fillRect(x + measure(text, font) + wm.damage.core.comp.CachedText.HOST_OVERHANG_PX + 2, y + 6, 3, 3, level)
        }
    }

    /**
     * D53 (3), the last fallback since C4 K3F (D85 1 (a): a character the atlas does not pack is its own PIECE): a row the
     * description refuses — here a face whose "…" leaves ink past the box its draw is read in — goes as pixels, one PIECE
     * of its own picture, its reason kept; the list stays on text rows, and END is Main's paint and belief at every cursor
     * both ways, at a ring height and a plain one, for Depth and Scramble.
     */
    @Test
    fun aRowThatCannotBeTextGoesAsPixelsAndTheListStaysOnTextRows_K3c() {
        var n = 0
        for (h in listOf(352, 480)) {
            val rows = MainLocalCheck.sampleRows().also { it[7].s = DamageWindow.Summary("global and the apps"); it[2].s = DamageWindow.Summary("global · reader · …", detail = "24 items") }
            val rig = MainLocalCheck.MainRig(StrayInk(), h, rows, cached = true)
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
        println("K3c as pixels (CodeFace, modeled): END = paint = belief at $n notches with row 2 as one PIECE")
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
        assertNull(ms.recordsRule(motion(ScrollEffect.MATRIX), fx), "Matrix plays on the rows (C4 K4d)")
        assertNotNull(ms.recordsRule(motion(ScrollEffect.FLIP), fx), "Flip does not")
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
     * C4 K4d (D134 item 1, reading A; §8.9 "Matrix on text rows"): Matrix's pans at the four heights — T0 the list's whole area
     * at level 0 under a WAIT, Depth's rows tracks, the rain over the whole area with no backdrop, Depth's band track; the rain
     * seeded h0 ← P3 alone (the cursor before the move and the step, kind 3), no tag, no parameter but Depth's own. The face
     * block every staging lays holds the rain's table and record, so the records are the same bytes for Matrix and for Depth, and
     * a change between them is the pans alone. The record is stage 5's, field for field. Printed, in Main's own face: P, T, a step's C, sizes.
     */
    @Test
    fun matrixOnTextRowsIsDepthsMoveUnderTheRain_K4d() {
        val out = ArrayList<String>()
        for (h in ShellSettings.HEIGHTS) {
            val rig = rig(h, face = ClearSansText)
            val ms = rig.staging(cache, region, motion(ScrollEffect.MATRIX), rows = true)
            val depth = rig.staging(cache, region, motion(ScrollEffect.DEPTH), rows = true)
            val tr = assertNotNull(ms.textRows, "h$h: on text rows (${ms.rowsRefused})")
            val rain = assertNotNull(tr.faces!!.rain, "h$h: the face block's rain")
            assertEquals(depth.blobs.first().let { it.off to it.bytes.toList() }, ms.blobs.first().let { it.off to it.bytes.toList() }, "h$h: one set of records for both effects")
            val s5 = ScrollEffects.rainRecords(ms.layout, ClearSansText, region.first).rain!!
            fun fields(r: Motion.Rain) = listOf(r.cols, r.trail, r.cw, r.ch, r.headLvl, r.tailLvl, r.reveal, r.fillLvl, r.spread, r.flicker)
            assertEquals(fields(s5), fields(rain), "h$h: stage 5's rain")
            val img = cacheOf(ms)
            assertTrue(rain.off4 * 4 >= tr.faces!!.at && rain.off4 * 4 + 16 <= tr.faces!!.end, "h$h: inside the face block")
            assertEquals(rain.bytes.toList(), img.copyOfRange(rain.off4 * 4, rain.off4 * 4 + 16).toList(), "h$h: the record as staged")
            val noise = ScrollEffects.noiseRecords(ClearSansText, "this test")
            for ((i, c) in ScrollEffects.NOISE_CODES.withIndex()) {
                val at = (rain.font.off4 * 4 + 2 * (c - 32)).let { (img[it].toInt() and 0xFF) or (img[it + 1].toInt() and 0xFF shl 8) } * 4      // the table's entry as staged
                assertEquals(noise[i].toList(), img.copyOfRange(at, at + noise[i].size).toList(), "h$h code $c: its noise glyph")
            }
            for (pan in ms.pans) {
                val what = "h$h step ${pan.step}"
                val d = depth.pans.first { it.step == pan.step }
                val t = pan.program.tracks; val dt = d.program.tracks
                assertEquals(5 to 3, t.size to dt.size, what)
                assertEquals(dt.map { it.areaL to it.areaR }, listOf(t[1], t[2], t[4]).map { it.areaL to it.areaR }, "$what: Depth's areas")
                for ((a, b) in listOf(t[1] to dt[0], t[2] to dt[1], t[4] to dt[2])) assertEquals(
                    b.segments.map { listOf(it.verb, it.kind, it.src, it.xL, it.xR, it.y, it.dxL, it.dxR, it.dy, it.lvl0, it.lvl1, it.prefs) },
                    a.segments.map { listOf(it.verb, it.kind, it.src, it.xL, it.xR, it.y, it.dxL, it.dxR, it.dy, it.lvl0, it.lvl1, it.prefs) }, "$what: Depth's rows and band")
                val whole = Rect(t[1].areaL.x, t[1].areaL.y, t[1].areaL.w, t[2].areaL.bottom - t[1].areaL.y)
                assertEquals(listOf(whole, whole), listOf(t[0].areaL, t[3].areaL), "$what: T0 and the rain over the list's whole area")
                assertEquals(listOf(t[1].areaR.x, t[1].areaR.x), listOf(t[0].areaR.x, t[3].areaR.x), "$what: at the list's plane on each lens")
                assertTrue((t[0].backdrop as? Motion.Backdrop.Level)?.code == 0 && t[0].segments.single().let { it.verb == Motion.WAIT && it.steps == ms.t }, "$what: T0")
                val s = t[3].segments.single()
                assertTrue(t[3].backdrop is Motion.Backdrop.None && s.verb == Motion.GLYPHS && s.kind == Motion.RAIN && s.src == rain.off4 && s.steps == ms.t, "$what: the rain")
                assertEquals(listOf(0, 0, 0, 0), listOf(s.h0, s.opt and 0x80, s.xL, s.xR), "$what: no seed of its own, no tag, at the area's corner")
                assertEquals(listOf(Motion.Pref(3, Motion.Field.H0)), s.prefs, "$what: h0 from P3")
                assertEquals(d.rules.map { it.kind to it.arg }, pan.rules.map { it.kind to it.arg }, "$what: Depth's parameters")
                assertEquals(CfwModes.KIND_CURSOR to pan.step, pan.rules[3].let { it.kind to it.arg }, "$what: P3 the cursor before the move and the step")
                assertEquals(CfwModes.KIND_ARG to 0, pan.rules[1].let { it.kind to it.arg }, "$what: P1 free")
            }
            // the fit counts the rain's cells (FitRatesTest: 33.1 µs each): with 400 glyphs a step, past the shortest period, P is longer by them
            val area = ScrollEffects.areaPx(ScrollEffect.MATRIX, ms.layout, ms.listD, ms.bandD)
            val (with, without) = ScrollEffects.rowsTiming(ms.plays, ms.layout, ms.listD, ms.bandD, motion(ScrollEffect.MATRIX), 400).first to
                ListStaging.timingOf(ListStaging.fastStepMs(area, 0, glyphs = 400), motion(ScrollEffect.MATRIX)).first
            assertTrue(with - without >= ScrollEffects.rainCells(ScrollEffect.MATRIX, ms.layout) * ListStaging.FAST_US_PER_RAIN_CELL / 1000 - 1, "h$h: the rain is in the fit: P $with with it, $without without")
            val cap = notches(ms).maxOf { it.pan.program.cost(it.p) } * 1000 / Motion.BUDGET_CAP
            val capD = notches(depth).maxOf { it.pan.program.cost(it.p) } * 1000 / Motion.BUDGET_CAP
            val owed = assertNotNull(depth.remake(motion(ScrollEffect.MATRIX), MainLocalCheck.effectsAt(true)) as? ListStaging.Remake.Owed, "h$h: a change to Matrix re-makes the pans alone")
            out += "h$h Main: Matrix P ${ms.period} T ${ms.t} (Depth P ${depth.period} T ${depth.t}), a step's C at most ${cap / 10}.${cap % 10} % of the cap (Depth ${capD / 10}.${capD % 10} %), the face block ${tr.faces!!.bytes.size} B, " +
                "a pan slot ${ms.progSlot} B, the staging ${ms.end - ms.start} B; a change to Matrix ${owed.programs.bytes.size} B in one write"
        }
        println("K4d Matrix on text rows (ClearSansText, modeled):\n" + out.joinToString("\n"))
    }

    /** Main's rows with [row]'s summary [from] — staged on text rows at [h] for [e] — then each of [to] in turn, each written
     *  IN PLACE (`Changed`: the record of each of its two forms that draws otherwise, nothing else), after which every notch on the glasses'
     *  model is Main's new paint, and so is the phone's belief. Returns the notches. */
    private fun inPlace(row: String, from: DamageWindow.Summary, vararg to: DamageWindow.Summary, heights: List<Int> = ShellSettings.HEIGHTS): Int {
        var n = 0
        val relay: (Gray8, () -> Unit) -> Unit = { _, b -> b() }
        for (h in heights) for (e in listOf(ScrollEffect.DEPTH, ScrollEffect.SCRAMBLE)) {
            val rows = MainLocalCheck.sampleRows()
            // the two rows his Main always has: in their windows' own words (`MusicGlasses.summary`, `SettingsWindow.summary`)
            // where Music's row is the one that changes, else in words the atlas packs whole (the change alone is judged)
            rows.first { it.id == "music" }.s = if (row == "music") MUSIC else DamageWindow.Summary("Night Drive - Low Tide", detail = "2:31 / 4:05", more = true, progress = 0.62)
            rows.first { it.id == "settings" }.s = DamageWindow.Summary(if (row == "music") "global · reader · …" else "Global and 8 apps")
            val k = rows.indexOfFirst { it.id == row }
            rows[k].s = from
            val rig = MainLocalCheck.MainRig(CodeFace(), h, rows, cached = true)
            val ms = rig.staging(cache, region, motion(e), rows = true)
            val tr = assertNotNull(ms.textRows, "h$h ${e.word}: on text rows (${ms.rowsRefused})")
            assertEquals(emptyList(), tr.asPixels, "h$h ${e.word}: every row is text")
            val glass = RowsGlass(rig, ms)
            for (s in to) {
                val what = "h$h ${e.word} $row \"${rows[k].s.line}\" → \"${s.line}\" (${s.detail}, ${s.progress})"
                fun forms() = listOf(ListStaging.paintStripRow(rig.view, rig.layout, k, relay), ListStaging.paintBandForm(rig.view, rig.kit, rig.layout, k, relay))
                val was = forms()
                rows[k].s = s
                rig.repainted()
                val owed = forms().mapIndexedNotNull { i, g -> if (g.pix.contentEquals(was[i].pix)) null else if (i == 0) k else ms.rows + k }
                val r = ms.restage(k, rig.view, rig.kit, relay, runs = rig.cachedText)
                assertTrue(r is ListStaging.Restage.Changed, "$what: written in place, not $r")
                assertEquals(owed, r.rowRecs.map { it.first }, "$what: the record of each form that draws otherwise")
                assertEquals(r.rowWrites, r.writes, "$what: nothing but its records: ${r.writes.map { it.what }}")
                for ((i, w) in r.rowWrites.withIndex()) {
                    val at = tr.recAt.indices.single { w.off in tr.recAt[it] until tr.recAt[it] + tr.recRoom[it] }
                    assertTrue(at in listOf(k, ms.rows + k) && w.off + w.bytes.size <= tr.recAt[at] + tr.recRoom[at], "$what: write $i (${w.what}) inside the row's own room")
                }
                glass.write(r)
                ms.apply(r)
                n += glass.notchesDrawMain(what)
                for (nt in notches(ms)) for (left in listOf(true, false)) {
                    val belief = rig.truth(nt.c, left).copy().also { ms.paintEnd(nt.pan, nt.p, left, it) }
                    val want = rig.truth(nt.to, left)
                    var d = 0
                    for (a in nt.pan.areas(left)) for (y in a.y until a.bottom) for (x in a.x until a.right) if (Pack.level(belief[x, y]) != Pack.level(want[x, y])) d++
                    assertEquals(0, d, "$what step ${nt.pan.step} ${nt.c}→${nt.to} left=$left: px where belief's END after the write is not Main's new paint")
                }
            }
        }
        return n
    }

    /**
     * C4 K3F (D85 1; readers a 1 and b 1): while Music plays, its row's change is written in place and the old programs draw
     * it. A progress block lit and the queue's place, with the dash in the line: the row stays text, the dash its own small
     * PIECE, in the face block already.
     */
    @Test
    fun aProgressBlockChangesInPlaceWithTheDashInTheLine_K3F() {
        val n = inPlace("music", MUSIC, MUSIC.copy(progress = 0.80), MUSIC.copy(progress = 0.80, line = "paused · Night Drive — Low Tide"))
        println("K3F in place (CodeFace, modeled): the old cache, the writes and the old programs draw Main's new paint at $n notches (a block lit, then paused)")
    }

    /** D85 1 (b): a title with letters no row drew at the staging finds them — the line face is laid whole. */
    @Test
    fun aTitleWithLettersNewToTheRowsIsWrittenInPlace_K3F() {
        inPlace("reader", DamageWindow.Summary("The Long Way Home", detail = "chapter 12 of 31", progress = 0.41),
            DamageWindow.Summary("Jazz & Quiet Wives, XV", detail = "chapter 13 of 31", progress = 0.41), heights = listOf(352, 480))
        inPlace("music", MUSIC, MUSIC.copy(line = "playing · Jazz & Quiet Waves — Velvet Fox", detail = "Zephyr · q 4/12 · shuffle", progress = 0.0), heights = listOf(352, 480))
    }

    /** D85 1 (c): one glyph more ("9%" → "10%") is written in place: the room bounds the record, not a count of glyphs. */
    @Test
    fun oneGlyphMoreIsWrittenInPlace_K3F() {
        inPlace("torrents", DamageWindow.Summary("2 active, 3.1 MB/s", detail = "debian-13.iso 9%", progress = 0.09),
            DamageWindow.Summary("2 active, 3.1 MB/s", detail = "debian-13.iso 10%", progress = 0.10), heights = listOf(352, 480))
        inPlace("music", MUSIC.copy(detail = "Harbour Lights · q 9/12 · shuffle"), MUSIC.copy(detail = "Harbour Lights · q 10/12 · shuffle"), heights = listOf(352, 480))
    }

    /** D85 1 (d): a short title to one that fills the row, the ▸ mark drawn, its detail too, with and without the blocks. */
    @Test
    fun aShortTitleToAFullWidthOneIsWrittenInPlace_K3F() {
        val full = "The Assassination of Somebody by a Coward With a Long Surname and Then Some"
        inPlace("reader", DamageWindow.Summary("Dune", detail = "page 1"),
            DamageWindow.Summary(full, detail = full, more = true), DamageWindow.Summary(full.reversed(), detail = full.reversed(), more = true, progress = 0.5))
        inPlace("music", MUSIC.copy(line = "playing · Go — U2", detail = "Go · q 1/1 · queue"), MUSIC.copy(line = "playing · $full — Nobody", detail = "$full · q 1/1 · queue"), heights = listOf(352, 480))
    }

    /** A title's first curly quote: a character the host draws that no row held at the staging — its small picture goes into
     *  the record's own room. */
    @Test
    fun aTitlesFirstCurlyQuoteIsWrittenInPlace_K3F() {
        inPlace("music", MUSIC, MUSIC.copy(line = "playing · Don’t Look Back — Low Tide"), MUSIC, heights = listOf(352, 480))
    }

    /**
     * D85 1: past the room — a title in characters the atlas does not pack, each a picture of its own, or a dash between single
     * letters all along the row — the list is staged again whole, and the reason says by how much.
     */
    @Test
    fun aChangePastTheRoomIsStagedWholeAndSaid_K3F() {
        val relay: (Gray8, () -> Unit) -> Unit = { _, b -> b() }
        for (h in listOf(288, 480)) {
            val rows = MainLocalCheck.sampleRows()
            val k = rows.indexOfFirst { it.id == "music" }
            rows[k].s = MUSIC
            val rig = MainLocalCheck.MainRig(CodeFace(), h, rows, cached = true)
            val ms = rig.staging(cache, region, motion(ScrollEffect.DEPTH), rows = true)
            assertNotNull(ms.textRows, "h$h: on text rows (${ms.rowsRefused})")
            for (line in listOf("playing · Группа крови на рукаве — Кино", "a—".repeat(40))) {
                rows[k].s = MUSIC.copy(line = line, progress = null)
                rig.repainted()
                val far = ms.restage(k, rig.view, rig.kit, relay, runs = rig.cachedText)
                assertTrue(far is ListStaging.Restage.Outgrown && Regex("""record passes its room of \d+ B by \d+ B""").containsMatchIn(far.why) && "staged again whole" in far.why, "h$h \"$line\": past the room, said: $far")
            }
        }
    }

    /**
     * b 11 (D85 1 (a)): a letter the face block lacks — here a name's, whose face holds only the codes the rows named — is a
     * small PIECE of its own in the row, written in place; the old programs draw Main's new paint, for Depth and Scramble.
     */
    @Test
    fun aLetterTheBlockLacksIsItsOwnPieceInPlace_K3F() {
        val relay: (Gray8, () -> Unit) -> Unit = { _, b -> b() }
        for (h in listOf(352, 480)) for (e in listOf(ScrollEffect.DEPTH, ScrollEffect.SCRAMBLE)) {
            val what = "h$h ${e.word}"
            val rows = rowsBeforeK3F().toMutableList()           // no character the host draws: the name's change alone is judged
            val k = rows.indexOfFirst { it.id == "tmux" }
            val rig = MainLocalCheck.MainRig(CodeFace(), h, rows, cached = true)
            val ms = rig.staging(cache, region, motion(e), rows = true)
            val tr = assertNotNull(ms.textRows, "$what: on text rows (${ms.rowsRefused})")
            assertEquals(0, tr.faces!!.fonts.getValue(wm.damage.core.shell.MainSurface.FACES[0]).entries['Z'.code - 32], "$what: no row's name holds a Z (names are drawn in capitals)")
            val pieces = { i: Int -> tr.recs[i].items.count { it is Motion.Piece } }
            val was = listOf(pieces(k), pieces(ms.rows + k))
            val glass = RowsGlass(rig, ms)
            rows[k] = MainLocalCheck.SampleRow("tmux", "Tmuz", wm.damage.core.gfx.IconKind.TERMINAL, rows[k].s)
            rig.repainted()
            val r = ms.restage(k, rig.view, rig.kit, relay, runs = rig.cachedText)
            assertTrue(r is ListStaging.Restage.Changed, "$what: written in place, not $r")
            glass.write(r)
            ms.apply(r)
            assertEquals(was.map { it + 1 }, listOf(pieces(k), pieces(ms.rows + k)), "$what: the Z a PIECE in both records, every other letter a RUN's code")
            glass.notchesDrawMain(what)
        }
    }

    /**
     * D85 1 (a), (b): a character the atlas does not pack ("—", "…") is one small PIECE in its row's records and the row is
     * text beside it; END on the model is Main's paint and belief at every cursor, the four heights, each effect on rows.
     * The line face's block font holds every ASCII character and every other code its atlas entry packs. Printed: what the rooms take.
     */
    @Test
    fun aCharacterTheBlockCannotHoldIsItsOwnPieceAndTheRowStaysText_K3F() {
        val out = ArrayList<String>()
        for (h in ShellSettings.HEIGHTS) {
            val rows = MainLocalCheck.sampleRows()
            val m = rows.indexOfFirst { it.id == "music" }; val st = rows.indexOfFirst { it.id == "settings" }
            rows[m].s = MUSIC; rows[st].s = DamageWindow.Summary("global · reader · …")
            val rig = MainLocalCheck.MainRig(CodeFace(), h, rows, cached = true)
            for (e in ScrollEffects.ROWS_EFFECTS) {
                val ms = rig.staging(cache, region, motion(e), rows = true)
                val what = "h$h ${e.word}"
                val tr = assertNotNull(ms.textRows, "$what: on text rows (${ms.rowsRefused})")
                assertEquals(emptyList(), tr.asPixels, "$what: no row as pixels")
                for ((k, line) in listOf(m to MUSIC.line, st to "global · reader · …")) {
                    val items = tr.rows.rows[k].items
                    val plain = rows.indexOfFirst { it.id == "tmux" }           // a row with the same icon kind of items and no host character
                    val pieces = { r: Motion.RowRecord -> r.items.count { it is Motion.Piece } }
                    assertEquals(pieces(tr.rows.rows[plain]) + 1, pieces(tr.rows.rows[k]), "$what row $k: one PIECE for its one host character")
                    assertEquals(line.length - line.count { it.code !in 32..255 },
                        items.filterIsInstance<Motion.Run>().filter { it.y == items.filterIsInstance<Motion.Run>().last().y }.sumOf { it.glyphs.size }, "$what row $k: every other character a RUN's code")
                }
                val line = tr.faces!!.fonts.getValue(wm.damage.core.shell.MainSurface.FACES[1])
                val entry = rig.cachedText!!.atlas!!.entry(wm.damage.core.shell.MainSurface.FACES[1])!!
                assertEquals((33..255).filter { it < 127 || entry.packs(it.toChar()) }, (33..255).filter { line.entries[it - 32] != 0 }, "$what: the line face whole")
                val img = cacheOf(ms)
                for (nt in notches(ms)) for (left in listOf(true, false)) {
                    val base = panel(rig.truth(nt.c, left))
                    val end = Motion.endOnModel(nt.pan.program, nt.p, img, base, base, left)
                    assertEquals(0, differModel(end, rig.truth(nt.to, left), nt.pan.areas(left)), "$what step ${nt.pan.step} ${nt.c}→${nt.to} left=$left: px where the model's END is not Main's paint")
                    val belief = rig.truth(nt.c, left).copy().also { ms.paintEnd(nt.pan, nt.p, left, it) }
                    assertEquals(0, differModel(end, belief, nt.pan.areas(left)), "$what step ${nt.pan.step} ${nt.c}→${nt.to} left=$left: px where belief's END is not the model's")
                }
                if (e == ScrollEffect.DEPTH) {
                    val n = ms.rows
                    out += "h$h: records ${tr.recs.sumOf { it.bytes.size }} B in rooms of ${tr.recRoom.sum()} B (rows ${tr.recRoom.take(n)}, bands ${tr.recRoom.drop(n)}), " +
                        "the face block ${tr.faces!!.bytes.size} B, the text rows ${tr.bytes.size} B, the staging ${ms.start}..${ms.end} (${ms.end - ms.start} B)"
                }
            }
        }
        println("K3F sizes (CodeFace, modeled):\n" + out.joinToString("\n"))
    }

    /**
     * D85 1 (c): with the glyph cap gone the room alone bounds a row's record, so the steps must hold at the most a room
     * admits: every row's lines full of the narrowest letters (and the blocks, and the ▸ mark) still stage on text rows for
     * each effect at the four heights — `Motion.checkEveryCursor`'s step budget among the checks the staging runs. And that
     * most is what the rooms were sized for ((d)): each such record fits the room the same row has with a short line.
     */
    @Test
    fun rowsFullOfTheNarrowestLettersStayInsideTheStepBudget_K3F() {
        for (h in ShellSettings.HEIGHTS) {
            val rows = MainLocalCheck.sampleRows().onEach { it.s = DamageWindow.Summary("il".repeat(80), detail = "il".repeat(80), more = true, progress = 0.5) }
            val rig = MainLocalCheck.MainRig(BarFace(), h, rows, cached = true)
            val short = MainLocalCheck.MainRig(BarFace(), h, MainLocalCheck.sampleRows().onEach { it.s = DamageWindow.Summary("Dune", detail = "1") }, cached = true)
                .staging(cache, region, motion(ScrollEffect.DEPTH), rows = true).textRows!!
            for (e in ScrollEffects.ROWS_EFFECTS) {
                val ms = rig.staging(cache, region, motion(e), rows = true)
                val tr = assertNotNull(ms.textRows, "h$h ${e.word}: on text rows (${ms.rowsRefused})")
                assertEquals(emptyList(), tr.asPixels, "h$h ${e.word}")
                for (i in tr.recs.indices) assertTrue(tr.recs[i].bytes.size <= short.recRoom[i],
                    "h$h ${e.word}: record $i of ${tr.recs[i].bytes.size} B in the room a short line has, ${short.recRoom[i]} B")
                assertEquals(e, ms.plays.effect, "h$h ${e.word}: plays itself (${ms.plays.why})")
                println("K3F full rows (CodeFace, modeled) h$h ${e.word}: T ${ms.t} P ${ms.period}, a step at most ${notches(ms).maxOf { it.pan.program.cost(it.p) } * 100 / Motion.BUDGET_CAP} % of the cap, glyphs a row up to ${tr.recs.maxOf { rec -> rec.items.sumOf { if (it is Motion.Run) it.glyphs.size else 0 } }}")
                for (pan in ms.pans) for (nt in notches(ms).filter { it.pan === pan }) Motion.play(pan.program, ListStaging.SLOT, ms.period, 1, 0, nt.p)
            }
        }
    }

    private companion object {
        /** Music's row while a track plays, in `MusicGlasses.summary`'s form. */
        val MUSIC = DamageWindow.Summary("playing · Night Drive — Low Tide", detail = "Harbour Lights · q 3/12 · shuffle", more = true, progress = 0.62)
    }
}
