package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.gfx.Pack
import wm.damage.core.motion.Motion
import wm.damage.core.shell.WindowLanes
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.windows.music.LyricsSync
import wm.damage.core.windows.music.MeterViz
import wm.damage.core.windows.music.MusicMotion
import wm.damage.core.windows.music.ScopeRehearsal

/**
 * Music's stage MUS-V1b (D218): Meter as a program the glasses play — its five tracks in every layout (5, 7 beside the card's
 * bar or the Wipe, 8 beside both) read from the program, T and the area's bytes printed for the report, the tick that holds
 * and then falls with the held peak while the fill drops at once, the one picture across the ladder (the phone's frames are
 * the lanes' truth paint; the seams never move and stay in the lit part, MUS-V1bF ruling 1; at rest the scale alone), and the
 * nine face-sized lines decided once a line beside the meter. The rehearsal of its seven scenes runs in `MusicBarsTest` (every step on both lenses the truth paint).
 * Synthetic RMS envelopes only.
 */
class MusicMeterTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xDFF), 0x7C)
    private val region = CfwModes.musicRegion(CfwModes.CACHE2_MAX_RIDERS, true)!!
    private val stepMs = 34 * 1000.0 / 1024
    /** Up and down every 3 s for 200 s (the places the stretches below are laid at lie inside it). */
    private val sweep = ScopeRehearsal.envelope(IntArray(10_000) { i -> val ph = i % 150; if (ph < 75) ph / 5 else 15 - (ph - 75) / 5 })
    /** Loud (12) to 3.0 s, silent to 6.0 s, loud again. */
    private val gap = ScopeRehearsal.envelope(IntArray(1_000) { i -> if (i in 150..299) 0 else 12 })
    private val card = MusicMotion.BarLane(ScopeRehearsal.BAR, 8, 1, 200_000L)

    /** A line lane of five lines whose records are about [bytes] of noise. */
    private fun lane(bytes: Int): MusicMotion.LineLane {
        val lines = listOf(0L, 3_000L, 5_000L, 20_000L, 22_000L).map { LyricsSync.Line(it, "x") }
        return MusicMotion.LineLane("t$bytes", Rect(16, 224, 608, 26), lines) { i ->
            Gray8(608, 26).also { g -> val r = java.util.Random(i.toLong())
                if (i >= 0) { g.fillRect(Rect(0, 2, 608, 20), Level.of(12)); repeat(bytes / 2) { g.pix[r.nextInt(g.pix.size)] = Level.of(1 + r.nextInt(14)).toByte() } } }
        }
    }

    /** Ruling 2: the meter's set is five tracks whatever the layout — 5 alone, 7 beside the card's bar (the pass-through and
     *  the bar first), 7 beside the Wipe, 8 beside both — so Meter never changes its count; MUS-V1bF ruling 1: the two fills
     *  first, the first's track the unlit level under the two bars' box (§7.2: every later meter track inside it), then the
     *  mask (level 0, transparency tested on the source), then the ticks — none but the first with a backdrop of its own. Printed for the report: T, the program's bytes and the
     *  area's, raw and deflated, at 480 and 352, alone and with the card's bar. */
    @Test
    fun theMetersFiveTracksInEveryLayoutAndItsBytes() {
        for (h in listOf(480, 352)) for (bar in listOf(false, true)) {
            val strip = ScopeRehearsal.strip(h)
            val b = if (bar) MusicMotion.BarLane(if (ScopeRehearsal.BAR.bottom <= strip.y) ScopeRehearsal.BAR else ScopeRehearsal.BAR.translate(0, -60), 8, 1, 200_000L) else null
            val set = MusicMotion.MeterSet(strip, sweep)
            val spec = MusicMotion.stripLanes(0, set, b) { 30_000L + it }
            val (plan, blob) = WindowLanes.area(spec, region.first, 8, fx, 60_000, stepMs)
            val w = CfwModes.cacheUpdate2(listOf(CfwModes.CacheWrite2(region.first / 4, blob)), 256 * 1024)
            val tracks = plan.program.tracks
            val cost = plan.program.cost(plan.p)
            println("MusicMeterTest: height $h, Meter${if (bar) " with the card's bar" else ""}: ${tracks.size} tracks, T ${spec.steps} " +
                "(${"%.0f".format(spec.steps * stepMs)} ms), program ${plan.program.bytes.size} B of ${spec.programBytes} declared, area ${blob.size} B, " +
                "write ${w.size} B raw, ${CfwModes.zwrite(w).size} B deflated, step cost $cost u (${cost * 100 / Motion.BUDGET_CAP} % of the cap)")
            assertEquals(if (bar) 7 else 5, tracks.size, "height $h: the program's tracks")
            assertEquals(Motion.MAX_STEPS, spec.steps, "height $h: T is the engine's 255")
            assertTrue(blob.size <= WindowLanes.AREA_BYTES && plan.program.bytes.size <= spec.programBytes)
            assertTrue(cost <= Motion.BUDGET_CAP * 8 / 10, "height $h: $cost u past 80 % of the cap")
            val meter = tracks.takeLast(5)
            val box = Rect(set.geo.a.x - 8, set.geo.top, set.geo.w, 3 * set.geo.barH)
            assertTrue(meter[0].backdrop is Motion.Backdrop.Level && meter[0].backdrop.code == MeterViz.SCALE_LV && meter[0].areaL == box &&
                meter.drop(1).all { it.backdrop is Motion.Backdrop.None && it.areaL.x >= box.x && it.areaL.right <= box.right && it.areaL.y >= box.y && it.areaL.bottom <= box.bottom },
                "the first fill's track the unlit level under the box $box, the rest with no backdrop inside it: ${meter.map { it.backdrop.code to it.areaL }}")
            val mask = meter[2].segments.single()
            assertTrue(mask.verb == 2 && mask.lvl0 == 0 && mask.lvl1 == 0 && mask.opt == MusicMotion.MASK_OPT && mask.h0 == 3 * set.geo.barH,
                "the mask: a DRAW at level 0 with the transparency option over the two bars' box (verb ${mask.verb}, lvl ${mask.lvl0}..${mask.lvl1}, opt ${mask.opt}, h ${mask.h0})")
            if (bar) assertTrue(tracks[0].backdrop is Motion.Backdrop.New, "the pass-through first beside the card's bar")
        }
        val strip = ScopeRehearsal.strip(480)
        val set = MusicMotion.MeterSet(strip, sweep)
        for (b in listOf(null, card)) {
            var place = 0L
            val spec = MusicMotion.wipeLanes(0, lane(1_000), b, bars = set) { place }
            val counts = listOf(0L, 5_000L, 20_000L).map { at -> place = at
                WindowLanes.area(spec, region.first, 8, fx, at, stepMs, first = false).let { (p, blob) -> Triple(p.program.tracks.size, p.program.T, blob.size) } }
            println("MusicMeterTest: beside the Wipe${if (b != null) " and the card's bar" else ""}: stretches (tracks, T, area B) $counts")
            assertEquals(listOf(if (b != null) 8 else 7), counts.map { it.first }.distinct(), "beside the Wipe: the program's tracks")
        }
    }

    /** Ruling 2's peak hold: across a silence the fill drops to nothing at once while each bar's tick holds and then falls with
     *  [MeterViz.peakFrac] (the loudest of the last 1.2 s, decayed by age) — drawn at its place on the strip, [MeterViz.TICK_W]
     *  px at the tick's level, its right edge on the peak — and is gone within the 1.2 s it looks back. Red with the tick tied to the fill. */
    @Test
    fun theTickHoldsThenFallsWithThePeakWhileTheFillDrops() {
        val strip = ScopeRehearsal.strip(480)
        val m = MusicMotion.MeterSet(strip, gap).geo
        val places = listOf(3_100L, 3_300L, 3_500L, 3_700L)
        for (i in 0..1) {
            val peaks = places.map { m.peak(gap, i, it) }
            assertEquals(listOf(0), places.map { m.fill(gap, i, it) }.distinct(), "bar $i: the fill drops at once in the silence")
            assertTrue(peaks.all { it > 0 } && peaks.zipWithNext().all { (a, b) -> b < a }, "bar $i: the tick holds and falls: $peaks px")
            assertTrue(peaks.first() > m.w / 2, "bar $i: the tick starts near the loud passage's level: ${peaks.first()} of ${m.w} px")
            assertEquals(0, m.peak(gap, i, 4_300L), "bar $i: the tick is gone 1.3 s into the silence")
            for (q in places) {
                val g = Gray8(640, 480)
                MeterViz.paintMeter(g, m, gap, q)
                val p = m.peak(gap, i, q)
                val y = m.y(i) + m.barH / 2
                val tick = (strip.x until strip.right).filter { x -> Pack.level(g[x, y]) == MeterViz.TICK_LV }
                assertEquals((strip.x + p - MeterViz.TICK_W until strip.x + p).toList(), tick, "bar $i at $q ms: the tick's columns")
                assertTrue((strip.x until strip.right).none { x -> Pack.level(g[x, y]) == MeterViz.FILL_LV }, "bar $i at $q ms: no fill in the silence")
            }
        }
    }

    /** Ruling 3: ONE picture across the ladder. The phone's frames ([MeterViz.paint], what the window draws wherever the
     *  glasses do not play the meter) are the lanes' truth paint ([MeterViz.paintMeter] over the set's geometry) at every level;
     *  MUS-V1bF ruling 1: at every fill width every seam is 0 — in the lit part too — but under the tick (whole on top), the
     *  fill ends at its true width (mid-block), the unlit blocks are the scale's level, the air between the bars is dark; at
     *  rest (no data) the scale alone, the same box. */
    @Test
    fun onePictureAcrossTheLadderWithSeamsThatNeverMove() {
        val bad = ArrayList<String>()
        for (h in listOf(480, 352)) {
            val strip = ScopeRehearsal.strip(h)
            for (lv in 0..15) {
                val d = ScopeRehearsal.envelope(IntArray(200) { lv })
                val m = MusicMotion.MeterSet(strip, d).geo
                val phone = Gray8(640, 480); val glass = Gray8(640, 480)
                val box = MeterViz.paint(phone, strip, d, 2_000)
                MeterViz.paintMeter(glass, m, d, 2_000)
                if (box != m.box) bad += "height $h level $lv: the phone's rect $box is not the set's box ${m.box}"
                if (!phone.pix.contentEquals(glass.pix)) bad += "height $h level $lv: the phone's frame is not the lanes' truth paint"
                for (i in 0..1) {
                    val fill = m.fill(d, i, 2_000); val peak = m.peak(d, i, 2_000)
                    // each column of the bar's row: the tick whole on top; else a seam (between two blocks) 0; else lit to the
                    // fill's true width; else an unlit block; past the scale nothing
                    fun want(c: Int): Int = when {
                        peak > 0 && c in peak - MeterViz.TICK_W until peak -> MeterViz.TICK_LV
                        c >= m.w -> 0
                        c % (m.bw + MeterViz.SEAM) >= m.bw -> 0
                        c < fill -> MeterViz.FILL_LV
                        else -> MeterViz.SCALE_LV
                    }
                    for (y in m.y(i) until m.y(i) + m.barH) for (x in strip.x until strip.right)
                        if (Pack.level(glass[x, y]) != want(x - strip.x)) { bad += "height $h level $lv bar $i: ($x,$y) is ${Pack.level(glass[x, y])}, not ${want(x - strip.x)} (fill $fill, peak $peak px)"; break }
                }
                for (y in m.y(0) + m.barH until m.y(1)) if ((strip.x until strip.right).any { Pack.level(glass[it, y]) != 0 }) bad += "height $h level $lv: the air row $y is lit"
            }
            val rest = Gray8(640, 480)
            val m = MeterViz.Geo(strip)
            assertEquals(m.box, MeterViz.paint(rest, strip, null, 0))
            val lit = (strip.y until strip.bottom).sumOf { y -> (strip.x until strip.right).count { x -> Pack.level(rest[x, y]) != 0 } }
            val scale = (strip.y until strip.bottom).sumOf { y -> (strip.x until strip.right).count { x -> Pack.level(rest[x, y]) == MeterViz.SCALE_LV } }
            if (lit != 2 * MeterViz.BLOCKS * m.bw * m.barH || scale != lit) bad += "height $h at rest: $lit px lit ($scale at the scale's level), not the scale's ${2 * MeterViz.BLOCKS * m.bw * m.barH}"
        }
        assertEquals(emptyList(), bad.take(12))
        System.getenv("DAMAGE_METER_LOOK")?.let { look(java.nio.file.Path.of(it)) }
    }

    /** The look at true 1x for the tuning (`DAMAGE_METER_LOOK=DIR`): the strip at 480 over the sweep's rise and fall (every
     *  250 ms) and across the silence (every 150 ms from 2.9 s), one frame a row, the levels as the panel's green. */
    private fun look(dir: java.nio.file.Path) {
        val strip = ScopeRehearsal.strip(480)
        val frames = (0L..3_000L step 250).map { sweep to it } + (2_900L..4_400L step 150).map { gap to it }
        val img = java.awt.image.BufferedImage(640, frames.size * (strip.h + 4), java.awt.image.BufferedImage.TYPE_INT_RGB)
        for ((k, f) in frames.withIndex()) {
            val g = Gray8(640, 480)
            MeterViz.paint(g, strip, f.first, f.second)
            for (y in 0 until strip.h) for (x in 0 until 640) img.setRGB(x, k * (strip.h + 4) + y, (Pack.level(g[x, strip.y + y]) * 17) shl 8)
        }
        java.nio.file.Files.createDirectories(dir)
        javax.imageio.ImageIO.write(img, "png", dir.resolve("meter-look.png").toFile())
        println("MusicMeterTest: the look at 1x: ${dir.resolve("meter-look.png")} (${frames.size} frames)")
    }

    /** Ruling 4 (D208 as built for the bars): the rehearsal song's nine lines at the face's sizes beside the meter, with and
     *  without the card's bar — each decided once a line ([MusicMotion.chooseSet], the window's one function: the answer at
     *  the line's start holds to its end). Printed for the report: each line's record and its set, and the stretch at its
     *  start. */
    @Test
    fun theFaceSizedLinesBesideTheMeterAreDecidedOnceALine() {
        val strip = ScopeRehearsal.strip(480)
        val face = MusicBarsTest().faceLike
        val set = MusicMotion.MeterSet(strip, sweep)
        for (bar in listOf(null, card)) {
            val moved = ArrayList<String>(); val said = ArrayList<String>()
            var place = 0L
            val spec = MusicMotion.wipeLanes(0, face, bar, bars = set) { place }
            for ((i, l) in face.lines.withIndex()) {
                val from = l.tMs - MusicMotion.WIPE_SNAP_MS
                val to = (face.lines.getOrNull(i + 1)?.tMs ?: (l.tMs + 9_000)) - MusicMotion.WIPE_SNAP_MS
                val first = MusicMotion.chooseSet(face, from, bar, set).let { it.line to it.strip }
                (from until to step 10).firstOrNull { q -> MusicMotion.chooseSet(face, q, bar, set).let { it.line to it.strip } != first }?.let {
                    moved += "line ${i + 1} (${face.pic(i).record.size} B) is $first at its start and the answer moves at $it ms" }
                val t = if (first == (true to true)) { place = maxOf(0L, from); WindowLanes.area(spec, region.first, 8, fx, place, stepMs, first = false).first.program.T } else null
                said += "${i + 1} ${face.pic(i).record.size} B ${when (first) { true to true -> "beside (T $t)"; true to false -> "Wipe's own"; else -> "none" }}"
            }
            println("MusicMeterTest: beside the meter${if (bar != null) " and the card's bar" else ""}, the face-sized lines: ${said.joinToString()}")
            assertEquals(emptyList(), moved)
        }
    }
}
