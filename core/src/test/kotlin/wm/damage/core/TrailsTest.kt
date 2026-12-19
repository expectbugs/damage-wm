package wm.damage.core

import kotlinx.serialization.json.Json
import wm.damage.core.geom.Geometry
import wm.damage.core.motion.ListForm
import wm.damage.core.motion.Motion
import wm.damage.core.motion.MotionProgram
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.motion.ScrollEffects
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.shell.SettingsWindow
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowListCheck
import wm.damage.core.wire.CfwModes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Trails (`FIRMWARE.md` §14.9, his "Phosphor trails") on the phone's side: with the row on and DamageCaps bit 20 reported,
 * every version-2 pan's level-0 tracks take the decay backdrop (10, 1) so that each pixel passes it once a step, the tracks
 * inside them take backdrop none, a picture DRAWn over the decay sets opt bit 4, Main's version-1 picture pans at stage 5
 * play as they are (the row says so), END is the plain pan's, and the fit gains the decay's term. Context for the reader: Adam's own glasses on his own firmware fork;
 * display-rendering work checked on the PC's model; nothing here sends.
 */
class TrailsTest {
    private val text = CodeFace()
    /** A fixed step count (10 at 300 ms), so the plain pan and the trailed one have one T where the decay's term raises
     *  the period (Auto would then give fewer steps, and step k would be another pose). */
    private fun motion(e: ScrollEffect, trails: Boolean) = ListStaging.ScrollMotion(300, 10, e, trails)
    private val kib256 = CfwModes.CACHE2_MAX_RIDERS
    private val region = CfwModes.mainRegion(kib256, bind = true)

    /** One staging pair: the plain pans and the same asked with Trails, at one place; [steps] its pans' (a document's ±s). */
    private class Pair2(val what: String, val off: ListStaging, val on: ListStaging, val steps: IntArray = intArrayOf(1, -1))

    private fun pairs(heights: List<Int>): List<Pair2> {
        val out = ArrayList<Pair2>()
        for (h in heights) {
            // Main on pictures at stage 5, every effect (Scramble's cells made from the cached text's runs)
            for (e in ScrollEffect.entries) {
                val m = MainLocalCheck.MainRig(text, h, MainLocalCheck.sampleRows(), cached = e == ScrollEffect.SCRAMBLE)
                fun st(t: Boolean) = m.staging(kib256, region, motion(e, t), stage5 = true)
                out += Pair2("Main h$h ${e.word} s5", st(false), st(true))
            }
            // Main on text rows at stage 6, the effects that play there
            for (e in ScrollEffects.ROWS_EFFECTS) {
                val m = MainLocalCheck.MainRig(text, h, MainLocalCheck.sampleRows(), cached = true)
                fun st(t: Boolean) = m.staging(kib256, region, motion(e, t), stage5 = true, rows = true)
                out += Pair2("Main h$h ${e.word} s6", st(false), st(true))
            }
            // a window's list in the window form at stage 5, and on text rows at stage 6
            val w = WindowListCheck.WindowRig(text, h, WindowListCheck.Sample.GLOBAL, cached = true)
            for (e in ScrollEffects.WINDOW_EFFECTS) {
                fun st(t: Boolean) = ListStaging.buildWindow(w.layout, w.view, w.kit, w.listD, w.bandD, kib256, motion(e, t), MainLocalCheck.effectsAt(true),
                    region.first, region.last + 1)
                out += Pair2("window h$h ${e.word} s5", st(false), st(true))
            }
            for (e in ScrollEffects.ROWS_EFFECTS)
                out += Pair2("window h$h ${e.word} s6", w.rowsStaging(e, region.first, region.last + 1, motion(e, false)),
                    w.rowsStaging(e, region.first, region.last + 1, motion(e, true)))
            // a scrolled document on text rows at stage 6 (`FIRMWARE.md` §7.11 "A document"), each shape its lines take there
            for ((lineH, s) in DocPanRig.shapes(h)) {
                val d = DocPanRig(text, h, lineH, s)
                for (e in ScrollEffects.DOC_EFFECTS) out += Pair2("document h$h ${lineH}px ${e.word}", d.staging(motion(e, false)), d.staging(motion(e, true)), intArrayOf(s, -s))
            }
        }
        return out
    }

    private val all by lazy { pairs(listOf(352, 480)) }

    /** Pin: the offer on exactly the ruled tracks — on a version-2 pan every level-0 track is the decay (10, 1) but one
     *  inside an earlier decay track, which takes none (Matrix's rows and band inside its whole-area WAIT track; the band
     *  cut to its rows inside that track, and the columns its rects reach past it one decay track more, drawing the band's
     *  segments); every other track's backdrop as it was, every DRAW in a track that was level 0 opt bit 4 more and
     *  nothing else changed; a version-1 pan (Main's None, Depth, Slide, Fall at stage 5) byte-identical. */
    @Test
    fun theOfferTakesTheVersion2PansLevel0TracksAndNothingElse_TR2() {
        var trailed = 0
        for (pr in all) for (step in pr.steps) {
            val what = "${pr.what} step $step"
            val a = pr.off.pan(ListStaging.WHOLE, step).program; val b = pr.on.pan(ListStaging.WHOLE, step).program
            assertEquals(pr.off.plays.effect, pr.on.plays.effect, "$what: the same effect plays (${pr.on.plays.why})")
            assertFalse(pr.off.plays.trails || a.tracks.any { it.backdrop is Motion.Backdrop.Decay }, "$what: with the row off no decay")
            if (!pr.off.plays.v2) {
                assertFalse(pr.on.plays.trails, "$what: a version-1 pan has no Trails")
                assertTrue(a.bytes.contentEquals(b.bytes), "$what: a version-1 pan plays as it is")
                continue
            }
            assertTrue(pr.on.plays.trails, "$what: Trails in force on a version-2 pan")
            val matrix = pr.on.plays.effect == ScrollEffect.MATRIX
            val past = if (matrix && pr.on.listD != pr.on.bandD) 1 else 0
            assertEquals(a.tracks.size + past, b.tracks.size, what)
            fun decay(t: Motion.Track, i: Int) {
                val d = t.backdrop as? Motion.Backdrop.Decay ?: error("$what: track $i is level 0 plain, ${t.backdrop} with Trails")
                assertEquals(10 to 1, d.f to d.s, "$what: track $i's decay byte")
            }
            fun sameSegments(ta: Motion.Track, tb: Motion.Track, level0: Boolean, i: Int) {
                assertEquals(ta.segments.size, tb.segments.size, what)
                for ((j, sa) in ta.segments.withIndex()) {
                    val sb = tb.segments[j]
                    val want = if (level0 && sa.verb == Motion.DRAW) sa.opt or 0x10 else sa.opt
                    assertEquals(want, sb.opt, "$what: track $i segment $j's opt")
                    assertEquals(sa.steps, sb.steps, "$what: track $i segment $j's steps")
                }
            }
            for ((i, ta) in a.tracks.withIndex()) {
                val tb = b.tracks[i]
                val level0 = ta.backdrop is Motion.Backdrop.Level && ta.backdrop.code == 0
                val band = matrix && i == a.tracks.lastIndex
                if (!band) assertTrue(ta.areaL == tb.areaL && ta.areaR == tb.areaR, "$what: track $i keeps its area")
                val inside = b.tracks.take(i).any { o -> o.backdrop is Motion.Backdrop.Decay && o.areaL.contains(tb.areaL) && o.areaR.contains(tb.areaR) }
                when {
                    level0 && inside -> assertEquals(Motion.Backdrop.None, tb.backdrop, "$what: track $i lies inside a decay track: none")
                    level0 -> decay(tb, i)
                    else -> assertEquals(ta.backdrop, tb.backdrop, "$what: track $i keeps its backdrop")
                }
                assertTrue(!matrix || i == 0 || !level0 || inside, "$what: Matrix's track $i lies inside its WAIT track")
                sameSegments(ta, tb, level0, i)
            }
            if (matrix) for (left in listOf(true, false)) {
                // the band: its rows inside the WAIT track, and the columns past it (one rect beside it, the planes apart)
                val nA = a.tracks.last().area(left); val nIn = b.tracks[a.tracks.lastIndex].area(left)
                assertEquals(b.tracks[0].area(left).let { w -> listOf(w.x, w.w) }, listOf(nIn.x, nIn.w), "$what: the band's rows inside the WAIT track")
                assertEquals(listOf(nA.y, nA.h), listOf(nIn.y, nIn.h), what)
                if (past == 1) {
                    val tp = b.tracks.last(); val nP = tp.area(left)
                    decay(tp, b.tracks.lastIndex)
                    sameSegments(a.tracks.last(), tp, true, b.tracks.lastIndex)
                    assertTrue(nP.y == nA.y && nP.h == nA.h && nIn.w + nP.w == nA.w && minOf(nIn.x, nP.x) == nA.x && (nP.x == nIn.right || nP.right == nIn.x),
                        "$what: the band's columns past the WAIT track $nP and its rows inside $nIn make its rect $nA")
                } else assertEquals(nA, nIn, "$what: the planes one, the band's rect lies inside")
            }
            trailed++
        }
        assertTrue(trailed >= 2 * 2 * (4 + 4 + 6 + 6) - 8, "version-2 pans checked: $trailed")
    }

    /** Pin: a trailed pan's END is the plain pan's (step T a level-0 fill, opt bit 4 over it the same picture), on both
     *  lenses; and on the engine's refresh its step 1 differs (the last picture dimmed where nothing paints). */
    @Test
    fun aTrailedPansEndIsThePlainPansAndItsRefreshStepsAreNot_TR2() {
        val size = Geometry.PANEL_W / 2 * Geometry.PANEL_H
        val base = ByteArray(size) { 0x9B.toByte() }
        var refreshDiffers = 0
        val directDiffers = ArrayList<String>()
        for (pr in all) {
            if (!pr.on.plays.trails) continue
            for (step in pr.steps) {
                val pa = pr.off.pan(ListStaging.WHOLE, step); val pb = pr.on.pan(ListStaging.WHOLE, step)
                val c1 = (1..pr.off.count - 1).firstOrNull { pr.off.params(pa, it) != null } ?: error("${pr.what}: no cursor gives parameters")
                val p = assertNotNull(pr.off.params(pa, c1)); assertTrue(p.contentEquals(assertNotNull(pr.on.params(pb, c1))), "${pr.what}: the same parameters")
                for (left in listOf(true, false)) {
                    val what = "${pr.what} step $step c' $c1 ${if (left) "L" else "R"}"
                    val ea = Motion.endOnModel(pa.program, p, cacheOf(pr.off), base, base, left, tag = 7)
                    val eb = Motion.endOnModel(pb.program, p, cacheOf(pr.on), base, base, left, tag = 7)
                    assertTrue(ea.contentEquals(eb), "$what: END is the plain pan's")
                    // where the two stagings draw from the same records: Scramble's cell chunks are searched on the step
                    // budget, whose decay term (3·A) can give a smaller chunk with Trails
                    if (t(pb.program) > 1 && records(pr.off) == records(pr.on)) {
                        val sa = Motion.stepOnModel(pa.program, p, cacheOf(pr.off), base, base, left, tag = 7, k = 1)
                        val sb = Motion.stepOnModel(pb.program, p, cacheOf(pr.on), base, base, left, tag = 7, k = 1, path = Motion.StepPath.REFRESH)
                        if (!sa.contentEquals(sb)) refreshDiffers++
                        val sd = Motion.stepOnModel(pb.program, p, cacheOf(pr.on), base, base, left, tag = 7, k = 1, path = Motion.StepPath.DIRECT)
                        if (!sa.contentEquals(sd)) directDiffers += "$what: ${diffWords(sa, sd, pb.program, left)}"
                    }
                }
            }
        }
        assertTrue(refreshDiffers > 0, "a trail is drawn on the engine's refresh")
        assertTrue(directDiffers.isEmpty(), "a step the direct path draws is the plain pan's (each decay a level-0 fill): ${directDiffers.size}\n${directDiffers.joinToString("\n")}")
    }

    /** Pin: the fit's decay term — at 352 and 480 on a window list (§14.8's +0.8 / 1.2 ms, modeled) — added only where
     *  Trails is in force, and the period never shorter for it. */
    @Test
    fun theFitTakesTheDecaysTermOnTrailedPansOnly_TR2() {
        val got = ArrayList<String>()
        var raised = 0
        for ((h, lo, hi) in listOf(Triple(352, 0.75, 0.85), Triple(480, 1.15, 1.25))) {
            val w = WindowListCheck.WindowRig(text, h, WindowListCheck.Sample.GLOBAL)
            val px = ScrollEffects.decayPx(w.layout, w.listD, w.bandD, ListForm.STRIP_WINDOWS)
            val ms = ListStaging.FAST_US_PER_DECAY_PX * px / 1000.0
            got += "h$h ${px} px ${"%.2f".format(ms)} ms"
            assertTrue(ms in lo..hi, "h$h: the decay pass on a window list's area ${"%.2f".format(ms)} ms ($px px)")
            for (e in ScrollEffects.WINDOW_EFFECTS) {
                val p = ScrollEffects.playsFor(e, ListForm.STRIP_WINDOWS, MainLocalCheck.effectsAt(true))
                // under Auto (the default): the period is the fit's
                val auto = ListStaging.ScrollMotion.DEFAULT.copy(effect = e)
                val plain = ScrollEffects.timing(p, w.layout, w.listD, w.bandD, auto, true, ListForm.STRIP_WINDOWS)
                val trails = ScrollEffects.timing(p.trailed(true), w.layout, w.listD, w.bandD, auto.copy(trails = true), true, ListForm.STRIP_WINDOWS)
                assertTrue(trails.first >= plain.first, "h$h ${e.word}: the period with Trails $trails, plain $plain")
                if (trails.first > plain.first) raised++
            }
            // a version-1 form takes no Trails, so no term
            val v1 = ScrollEffects.playsAt(ScrollEffect.DEPTH, true)
            assertEquals(v1, v1.trailed(true), "a version-1 pan is never trailed")
        }
        println("TR2 decay term (modeled): ${got.joinToString("; ")}; periods raised by it: $raised")
        assertTrue(raised > 0, "the term raises a window list's period somewhere at 352 or 480")
    }

    /** Pin: a document's pan with Trails (`FIRMWARE.md` §14.9) — one track, the decay (10, 1) in place of level 0, the same
     *  length (the slot fitted untrailed holds it) and the same records; its fit is `docTiming`'s rule plus the decay's term
     *  on the body's area, each pixel once, and the staging's period and T are that fit's; every cursor's C is the plain
     *  pan's + 2·A (§14.8: 3·A for the decay's backdrop where a level costs A). Printed (modeled, the fit's rates and the
     *  DSL's calculator): the term at each shape, Reader's steps at `Scroll length` 300 ms Auto with and without it, and
     *  the largest C against the 80 % check. */
    @Test
    fun aDocumentsPanTakesTheDecayOnItsOneTrackAndItsFitTheBodysTerm_TRD() {
        val got = ArrayList<String>()
        var raised = 0
        var docs = 0
        for (pr in all) {
            val d = pr.on.docShape ?: continue
            docs++
            val l = pr.on.layout
            val a = d.body(l).let { it.w * it.h }
            val tr = assertNotNull(pr.on.textRows, pr.what)
            val g = ScrollEffects.docGlyphsPerStep(tr, d, d.step)
            val wb = ScrollEffects.docWalkPerStep(tr, d, d.step)
            assertTrue(pr.on.plays.trails && !pr.off.plays.trails, "${pr.what}: Trails on the trailed staging only")
            assertEquals(records(pr.off), records(pr.on), "${pr.what}: the same records")
            var worst = 0L to 0L
            for (step in pr.steps) {
                val pa = pr.off.pan(ListStaging.WHOLE, step); val pb = pr.on.pan(ListStaging.WHOLE, step)
                assertEquals(1, pb.program.tracks.size, "${pr.what} step $step: one track")
                assertEquals(10 to 1, (pb.program.tracks[0].backdrop as? Motion.Backdrop.Decay)?.let { it.f to it.s }, "${pr.what} step $step: the decay (10, 1)")
                assertTrue(pa.program.tracks[0].backdrop.let { it is Motion.Backdrop.Level && it.code == 0 }, "${pr.what} step $step: the plain pan over level 0")
                assertEquals(pa.program.bytes.size, pb.program.bytes.size, "${pr.what} step $step: the plain pan's length")
                for (c in 0 until pr.on.count) {
                    val p = pr.on.params(pb, c) ?: continue
                    val ca = pa.program.cost(p); val cb = pb.program.cost(p)
                    assertEquals(ca + 2L * a, cb, "${pr.what} step $step cursor $c: C with the decay")
                    if (cb > worst.second) worst = ca to cb
                }
            }
            for (m in listOf(motion(pr.on.plays.effect, true), ListStaging.ScrollMotion.DEFAULT.copy(effect = pr.on.plays.effect, trails = true))) {
                val plain = ScrollEffects.docTiming(pr.off.plays, l, d, m.copy(trails = false), g, wb)
                val trailed = ScrollEffects.docTiming(pr.on.plays, l, d, m, g, wb)
                val none = pr.on.plays.effect == ScrollEffect.NONE
                val mm = if (none) m.copy(frames = 0) else m
                fun want(decay: Int) = ListStaging.timingOf(ListStaging.fastStepMs(a, wb, glyphs = g, decayPx = decay), mm).let { if (none) it.first to 1 else it }
                assertEquals(want(0), plain, "${pr.what} ${m.words()}: the plain fit")
                assertEquals(want(a), trailed, "${pr.what} ${m.words()}: the fit with the body's decay term once")
                if (trailed.first > plain.first) raised++
                if (m.frames == 0 && !none) got += "${pr.what}: A $a px, term ${"%.2f".format(ListStaging.FAST_US_PER_DECAY_PX * a / 1000.0)} ms; 300 ms Auto: " +
                    "${plain.second} steps × P ${plain.first} plain, ${trailed.second} × P ${trailed.first} with the decay"
            }
            assertEquals(ScrollEffects.docTiming(pr.on.plays, l, d, motion(pr.on.plays.effect, true), g, wb), pr.on.period to pr.on.t, "${pr.what}: the staging's period and T")
            got += "${pr.what}: the largest C ${"%,d".format(worst.second)} u (${"%.1f".format(worst.second * 100.0 / Motion.BUDGET_CAP)} % of the cap; plain ${"%,d".format(worst.first)}), the check at ${ListStaging.BUDGET_PCT} %"
        }
        println("TRD a document's decay (modeled):\n  ${got.joinToString("\n  ")}\n  periods raised by the term: $raised")
        assertEquals(2 * 2 * 2, docs, "the document pairs: two shapes and two effects at 352 and 480")
        assertTrue(raised > 0, "the term raises a document's period somewhere")
    }

    /** Pin: with Trails every pixel a plain pan fills at level 0 passes the decay once a step, and no other pixel does
     *  (`FIRMWARE.md` §14.2: a decay track paints its whole area; Matrix's rows and band lie inside its WAIT track) — per
     *  lens, on every trailed pan, both steps. */
    @Test
    fun eachPixelPassesTheDecayOnceAStep_TRF1() {
        val w = Geometry.PANEL_W; val h = Geometry.PANEL_H
        var checked = 0
        for (pr in all) {
            if (!pr.on.plays.trails) continue
            for (step in pr.steps) for (left in listOf(true, false)) {
                val a = pr.off.pan(ListStaging.WHOLE, step).program; val b = pr.on.pan(ListStaging.WHOLE, step).program
                val want = BooleanArray(w * h); val got = IntArray(w * h)
                fun each(r: wm.damage.core.geom.Rect, f: (Int) -> Unit) { for (y in maxOf(0, r.y) until minOf(h, r.bottom)) for (x in maxOf(0, r.x) until minOf(w, r.right)) f(y * w + x) }
                for (t in a.tracks) if (t.backdrop is Motion.Backdrop.Level && t.backdrop.code == 0) each(t.area(left)) { want[it] = true }
                for (t in b.tracks) if (t.backdrop is Motion.Backdrop.Decay) each(t.area(left)) { got[it]++ }
                val twice = got.count { it > 1 }; val none = want.indices.count { want[it] && got[it] == 0 }; val other = want.indices.count { !want[it] && got[it] > 0 }
                assertEquals(listOf(0, 0, 0), listOf(twice, none, other),
                    "${pr.what} step $step ${if (left) "L" else "R"}: pixels through D twice a step, level 0 plain and not decayed, decayed and not level 0 plain")
                checked++
            }
        }
        assertTrue(checked >= 4 * 2 * (4 + 4 + 6 + 6) - 16, "trailed pans checked: $checked")
    }

    /** Pin: Matrix's trail fades as every effect's (`FIRMWARE.md` §14.2's D at (10, 1): 15 → 8 → 4 → 1 → 0, §14.10's three
     *  steps of afterglow), not through D twice a step (15 → 4 → 0) — on the model's refresh from a panel lit 15, in each
     *  area the plain pan fills at level 0 after the WAIT track (the rows above, the rows below, the band with its columns
     *  past the WAIT track), a pixel nothing draws over steps 1..4 reads 8, 4, 1, 0, and none reads 4, 0, 0, 0. With
     *  `DAMAGE_TRAILS_SHEET` naming a directory it also writes the film sheet of Main's Matrix at 352 ([sheet]). */
    @Test
    fun matrixsTrailFadesOnceAStepInEachArea_TRF1() {
        val stride = Geometry.PANEL_W / 2
        val lit = ByteArray(stride * Geometry.PANEL_H) { 0xFF.toByte() }; val dark = ByteArray(lit.size)
        val fade = listOf(8, 4, 1, 0); val twice = listOf(4, 0, 0, 0)
        var areas = 0
        System.getenv("DAMAGE_TRAILS_SHEET")?.let { dir -> for (pr in all) if (pr.what == "Main h352 Matrix s5" || pr.what == "Main h352 Matrix s6") sheet(pr, java.io.File(dir)) }
        for (pr in all) {
            if (!pr.on.plays.trails || pr.on.plays.effect != ScrollEffect.MATRIX) continue
            for (step in intArrayOf(1, -1)) {
                val pa = pr.off.pan(ListStaging.WHOLE, step); val pb = pr.on.pan(ListStaging.WHOLE, step)
                val c1 = (1..4).firstOrNull { pr.on.params(pb, it) != null } ?: error("${pr.what}: no cursor gives parameters")
                val p = assertNotNull(pr.on.params(pb, c1))
                assertTrue(t(pb.program) > 4, "${pr.what}: T ${t(pb.program)} holds four steps before it")
                for (left in listOf(true, false)) {
                    fun walk(base: ByteArray) = (1..4).map { k -> Motion.stepOnModel(pb.program, p, cacheOf(pr.on), base, base, left, tag = 7, k = k, path = Motion.StepPath.REFRESH) }
                    val l = walk(lit); val d = walk(dark)
                    fun at(pic: ByteArray, x: Int, y: Int) = (pic[y * stride + x / 2].toInt() shr (4 * (x % 2))) and 15
                    for ((j, ta) in pa.program.tracks.withIndex()) {
                        if (j == 0 || !(ta.backdrop is Motion.Backdrop.Level && ta.backdrop.code == 0)) continue
                        val r = ta.area(left)
                        var once = 0; var two = 0
                        for (y in r.y until r.bottom) for (x in r.x until r.right) {
                            if (d.any { at(it, x, y) != 0 }) continue
                            val seq = l.map { at(it, x, y) }
                            if (seq == fade) once++ else if (seq == twice) two++
                        }
                        assertTrue(once > 0 && two == 0, "${pr.what} step $step ${if (left) "L" else "R"} track $j $r: $once pixels fade 15 → 8 → 4 → 1 → 0, $two pass D twice a step")
                        areas++
                    }
                }
            }
        }
        assertTrue(areas >= 4 * 2 * 2 * 3, "areas checked: $areas")
    }

    /** The film sheet for his eye: Main's Matrix pan from c to c + 1 on the left lens, every step 1..T on the engine's
     *  refresh from Main's picture at c, the plain pan's row above the trailed one's, at true 1× (a level v as gray 17·v),
     *  cropped to the list's area. */
    private fun sheet(pr: Pair2, dir: java.io.File) {
        dir.mkdirs()
        val stride = Geometry.PANEL_W / 2
        val pa = pr.off.pan(ListStaging.WHOLE, 1); val pb = pr.on.pan(ListStaging.WHOLE, 1)
        val c = (2..6).first { pr.off.params(pa, it - 1) != null && pr.off.params(pa, it) != null }
        val base = Motion.endOnModel(pa.program, assertNotNull(pr.off.params(pa, c - 1)), cacheOf(pr.off), ByteArray(stride * Geometry.PANEL_H), ByteArray(stride * Geometry.PANEL_H), true, tag = 7)
        val box = pb.program.tracks.map { it.areaL }.reduce { u, r -> wm.damage.core.geom.Rect(minOf(u.x, r.x), minOf(u.y, r.y), maxOf(u.right, r.right) - minOf(u.x, r.x), maxOf(u.bottom, r.bottom) - minOf(u.y, r.y)) }
        val tt = t(pb.program)
        val img = java.awt.image.BufferedImage(tt * (box.w + 4), 2 * (box.h + 4), java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
        for ((row, ms) in listOf(pr.off, pr.on).withIndex()) {
            val pan = if (row == 0) pa else pb
            val p = assertNotNull(ms.params(pan, c))
            for (k in 1..tt) {
                val pic = Motion.stepOnModel(pan.program, p, cacheOf(ms), base, base, true, tag = 7, k = k, path = if (row == 1) Motion.StepPath.REFRESH else null)
                for (y in 0 until box.h) for (x in 0 until box.w) {
                    val px = box.x + x; val py = box.y + y
                    val v = (pic[py * stride + px / 2].toInt() shr (4 * (px % 2))) and 15
                    img.raster.setSample((k - 1) * (box.w + 4) + x, row * (box.h + 4) + y, 0, 17 * v)
                }
            }
        }
        javax.imageio.ImageIO.write(img, "png", java.io.File(dir, "${pr.what.replace(' ', '-')}-steps.png"))
    }

    /** Pin: the fit's decay term is each trailed pan's decay area once (Matrix: its WAIT track and the band's columns past
     *  it, not its rows and band again), and Matrix's band drawn again past the WAIT track is priced — one band form's
     *  walk a step on pictures, the band's glyphs again on text rows — where the planes are apart, and only there. */
    @Test
    fun theFitsDecayTermIsEachPansDecayAreaOnce_TRF1() {
        for (pr in all) {
            if (!pr.on.plays.trails) continue
            val ms = pr.on
            val form = if (ms.textRows != null) ListForm.MAIN_BANDS else ms.form
            // a document's one track over the body (`ScrollEffects.docTiming`'s term)
            val want = ms.docShape?.body(ms.layout)?.let { it.w * it.h } ?: ScrollEffects.decayPx(ms.layout, ms.listD, ms.bandD, form)
            for (step in pr.steps) {
                val area = ms.pan(ListStaging.WHOLE, step).program.tracks.filter { it.backdrop is Motion.Backdrop.Decay }.sumOf { it.areaL.w * it.areaL.h }
                assertEquals(want, area, "${pr.what} step $step: the decay term's pixels")
            }
        }
        val e = ScrollEffect.MATRIX
        for (h in listOf(352, 480)) for (depth in listOf(8, 0)) {
            val m = MainLocalCheck.MainRig(text, h, MainLocalCheck.sampleRows(), depth = depth, cached = true)
            val l = m.layout
            val pt = ScrollEffects.playsAt(e, true).trailed(true)
            assertTrue(pt.v2 && pt.trails, "Matrix at stage 5 is version 2, trailed")
            assertEquals(depth != 0, ScrollEffects.bandPast(pt, m.listD, m.bandD), "h$h depth $depth: the band reaches past the WAIT track")
            val auto = ListStaging.ScrollMotion.DEFAULT.copy(effect = e, trails = true)
            val walk = ScrollEffects.walkBytes(e, l) + (if (depth != 0) ListStaging.FAST_BAND_FORM_BYTES else 0)
            assertEquals(ListStaging.timingOf(ListStaging.fastStepMs(ScrollEffects.areaPx(e, l, m.listD, m.bandD), walk, 0, ScrollEffects.rainCells(e, l),
                decayPx = ScrollEffects.decayPx(l, m.listD, m.bandD)), auto), ScrollEffects.timing(pt, l, m.listD, m.bandD, auto, true), "h$h depth $depth: Matrix's fit with Trails")
            val tr = assertNotNull(m.staging(kib256, region, motion(e, true), stage5 = true, rows = true).textRows, "h$h depth $depth: Matrix on text rows")
            val plain = ScrollEffects.rowsGlyphsPerStep(pt.copy(trails = false), tr, l.rowsAbove, l.rowsBelow, true, m.listD, m.bandD)
            val trailed = ScrollEffects.rowsGlyphsPerStep(pt, tr, l.rowsAbove, l.rowsBelow, true, m.listD, m.bandD)
            if (depth != 0) assertTrue(trailed > plain, "h$h: the band's glyphs again ($trailed, plain $plain)") else assertEquals(plain, trailed, "h$h depth 0")
        }
    }

    /** Pin: the `Trails` row says where it does not draw — with Depth on Main at stage 5 (version-1 pans) "not on Main's
     *  Depth here", at stage 6 on text rows (version 2, trailed) nothing; nothing with the row off or without bit 20. */
    @Test
    fun theTrailsRowSaysWhereItDoesNotDraw_TRF1() {
        val m = MainLocalCheck.MainRig(text, 352, MainLocalCheck.sampleRows(), cached = true)
        val on = motion(ScrollEffect.DEPTH, true)
        val s5 = m.staging(kib256, region, on, stage5 = true).plays
        val s6 = m.staging(kib256, region, on, stage5 = true, rows = true).plays
        assertEquals("not on Main's Depth here", ScrollEffects.mainTrailsWords(on, s5), "stage 5, Depth on Main")
        assertEquals("", ScrollEffects.mainTrailsWords(on, s6), "stage 6: Main's text rows take Trails")
        assertEquals("", ScrollEffects.mainTrailsWords(on.copy(trails = false), s5), "the row off, or no bit 20")
        var st = ShellSettings().copy(scrollTrails = true)
        var where = ScrollEffects.mainTrailsWords(on, s5)
        val w = SettingsWindow(FakeText(), { st }, { st = it }, bindBuild = { true }, trailsWhere = { where })
        fun row() = w.rowsForTest("Animations", "Scroll").first { it.first == "Trails" }.second
        assertEquals("on (not on Main's Depth here)", row(), "stage 5")
        where = ScrollEffects.mainTrailsWords(on, s6)
        assertEquals("on", row(), "stage 6")
        st = st.copy(scrollTrails = false)
        assertEquals("off (default)", row(), "the row off")
    }

    /** Pin: the setting — off by default, read from a record without it (additive), round trip on. */
    @Test
    fun theTrailsSettingIsOffByDefaultAndRoundTrips_TR2() {
        assertFalse(ShellSettings().scrollTrails, "off by default (his call, D28)")
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        assertFalse(json.decodeFromString(ShellSettings.serializer(), "{}").scrollTrails, "an older record reads off")
        val on = json.decodeFromString(ShellSettings.serializer(), json.encodeToString(ShellSettings.serializer(), ShellSettings().copy(scrollTrails = true)))
        assertTrue(on.scrollTrails, "on round trips")
        assertEquals(ShellSettings().copy(scrollTrails = true), on.clamped())
    }

    /** Where two packed pictures differ: the count, the box, the first pixel's two levels and the tracks whose area holds it. */
    private fun diffWords(a: ByteArray, b: ByteArray, p: MotionProgram, left: Boolean): String {
        val stride = Geometry.PANEL_W / 2
        var n = 0; var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = -1; var y1 = -1; var first = ""
        for (i in a.indices) for (h in 0..1) {
            val va = (a[i].toInt() shr (4 * h)) and 15; val vb = (b[i].toInt() shr (4 * h)) and 15
            if (va == vb) continue
            val x = (i % stride) * 2 + h; val y = i / stride
            if (n++ == 0) first = "($x,$y) plain $va trails $vb in tracks ${p.tracks.withIndex().filter { (_, t) -> t.area(left).let { r -> x in r.x until r.x + r.w && y in r.y until r.y + r.h } }.map { (j, t) -> "$j:${t.backdrop.code}/${t.segments.map { it.verb }}" }}"
            x0 = minOf(x0, x); y0 = minOf(y0, y); x1 = maxOf(x1, x); y1 = maxOf(y1, y)
        }
        return "$n px in $x0..$x1 × $y0..$y1, first $first"
    }

    private fun records(ms: ListStaging): List<String> = ms.blobs.filter { it.name != "programs" }.map { "${it.name} ${it.off} ${java.util.zip.CRC32().also { c -> c.update(it.bytes) }.value}" }
    private fun t(p: MotionProgram): Int = p.tracks.maxOf { tr -> tr.segments.sumOf { it.steps } }
    private fun cacheOf(ms: ListStaging): ByteArray = ByteArray(ms.cacheSize).also { c -> for (b in ms.blobs) b.bytes.copyInto(c, b.off) }
}
