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
 * every version-2 pan's level-0 tracks take the decay backdrop (10, 1), the tracks inside them keep backdrop none, a
 * picture DRAWn in a decay track sets opt bit 4, Main's version-1 picture pans at stage 5 play as they are, END is the
 * plain pan's, and the fit gains the decay's term. Context for the reader: Adam's own glasses on his own firmware fork;
 * display-rendering work checked on the PC's model; nothing here sends.
 */
class TrailsTest {
    private val text = CodeFace()
    /** A fixed step count (10 at 300 ms), so the plain pan and the trailed one have one T where the decay's term raises
     *  the period (Auto would then give fewer steps, and step k would be another pose). */
    private fun motion(e: ScrollEffect, trails: Boolean) = ListStaging.ScrollMotion(300, 10, e, trails)
    private val kib256 = CfwModes.CACHE2_MAX_RIDERS
    private val region = CfwModes.mainRegion(kib256, bind = true)

    /** One staging pair: the plain pans and the same asked with Trails, at one place. */
    private class Pair2(val what: String, val off: ListStaging, val on: ListStaging)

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
        }
        return out
    }

    private val all by lazy { pairs(listOf(352, 480)) }

    /** Pin: the offer on exactly the ruled tracks — on a version-2 pan every level-0 track (Matrix's whole-area WAIT
     *  track among them) is the decay (10, 1), every other track's backdrop as it was, every DRAW in a decay track opt bit
     *  4 more and nothing else changed; a version-1 pan (Main's None, Depth, Slide, Fall at stage 5) byte-identical. */
    @Test
    fun theOfferTakesTheVersion2PansLevel0TracksAndNothingElse_TR2() {
        var trailed = 0
        for (pr in all) for (step in intArrayOf(1, -1)) {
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
            assertEquals(a.bytes.size, b.bytes.size, "$what: the same length")
            assertEquals(a.tracks.size, b.tracks.size, what)
            for ((i, ta) in a.tracks.withIndex()) {
                val tb = b.tracks[i]
                val level0 = ta.backdrop is Motion.Backdrop.Level && ta.backdrop.code == 0
                if (level0) {
                    val d = tb.backdrop as? Motion.Backdrop.Decay ?: error("$what: track $i is level 0 plain, ${tb.backdrop} with Trails")
                    assertEquals(10 to 1, d.f to d.s, "$what: track $i's decay byte")
                } else assertEquals(ta.backdrop, tb.backdrop, "$what: track $i keeps its backdrop")
                assertEquals(ta.segments.size, tb.segments.size, what)
                for ((j, sa) in ta.segments.withIndex()) {
                    val sb = tb.segments[j]
                    val want = if (level0 && sa.verb == Motion.DRAW) sa.opt or 0x10 else sa.opt
                    assertEquals(want, sb.opt, "$what: track $i segment $j's opt")
                    assertEquals(sa.steps, sb.steps, "$what: track $i segment $j's steps")
                }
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
            for (step in intArrayOf(1, -1)) {
                val pa = pr.off.pan(ListStaging.WHOLE, step); val pb = pr.on.pan(ListStaging.WHOLE, step)
                val c1 = (1..4).firstOrNull { pr.off.params(pa, it) != null } ?: error("${pr.what}: no cursor gives parameters")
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
            val px = ScrollEffects.decayPx(ScrollEffect.DEPTH, w.layout, w.listD, w.bandD, ListForm.STRIP_WINDOWS)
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
