package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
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
import wm.damage.core.windows.music.BarsRehearsal
import wm.damage.core.windows.music.MirrorBarsViz
import wm.damage.core.windows.music.MusicMotion
import wm.damage.core.windows.music.ScopeRehearsal
import wm.damage.core.windows.music.WipeRehearsal

/**
 * Music's stage MUS-V1a (D204): Bars and Mirror bars as programs the glasses play — the four layouts' counts read from the
 * program, the anchors from its segments, T from the room, the shared set's fit beside the Wipe, the rehearsal of every
 * scene on the firmware model (each step the window's own truth paint, pixel for pixel), and the phone's Mirror form.
 * Synthetic band frames only.
 */
class MusicBarsTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xDFF), 0x7C)
    private val region = CfwModes.musicRegion(CfwModes.CACHE2_MAX_RIDERS, true)!!
    private val stepMs = 34 * 1000.0 / 1024
    private val loud = BarsRehearsal.bands(3_000) { fr, b -> 9 + ((fr * 31 + b * 7) % 7) }
    private val card = MusicMotion.BarLane(ScopeRehearsal.BAR, 8, 1, 200_000L)

    /** MUS-V1aF (review b 1): the rehearsal's lines ([WipeRehearsal.LINES]) with records as large as the PC's face makes them in
     *  Music Mode (measured, `--motion-check`'s `music-wipe-musicmode.txt`: 2,485 853 3,320 8 2,626 569 893 4,225 495 B) — word
     *  blocks and seeded noise inside the ink, the noise grown until the record reaches the face's size — so core plays the
     *  lines the tool plays. */
    internal val faceLike: MusicMotion.LineLane by lazy {
        val sizes = listOf(2_485, 853, 3_320, 8, 2_626, 569, 893, 4_225, 495)
        fun pic(i: Int, k: Int): Gray8 = Gray8(608, 26).also { g ->
            val words = WipeRehearsal.LINES.getOrNull(i)?.text?.split(' ')?.filter { it.isNotEmpty() } ?: emptyList()
            var x = 0
            for (w in words) { g.fillRect(Rect(x, 4, 8 * w.length, 18), Level.of(12)); x += 8 * w.length + 8 }
            val ink = minOf(608, x - 8); val r = java.util.Random(i.toLong())
            if (ink > 0) repeat(k) { g.pix[(4 + r.nextInt(18)) * 608 + r.nextInt(ink)] = Level.of(1 + r.nextInt(14)).toByte() }
        }
        val ks = sizes.mapIndexed { i, want -> var lo = 0; var hi = 608 * 18
            while (lo < hi) { val m = (lo + hi) / 2; if (wm.damage.core.shell.TextureCacheImage.encode(pic(i, m)).size >= want) hi = m else lo = m + 1 }; lo }
        MusicMotion.LineLane("face-like", Rect(16, 224, 608, 26), WipeRehearsal.LINES) { i -> pic(i, ks.getOrElse(i) { 0 }) }
    }

    /** D204 ruling 3: strip alone 8 · with the card's bar 6 · with the Wipe 6 · with both 5 — and the count is the program's
     *  bar tracks; ruling 2: beside the bar the program plays the pass-through over the box first. */
    @Test
    fun theFourLayoutsCountsAreTheProgramsTracks() {
        assertEquals(listOf(8, 6, 6, 5), listOf(false to false, true to false, false to true, true to true).map { (c, w) -> MusicMotion.barsCount(c, w) })
        val strip = ScopeRehearsal.strip(480)
        for ((bar, want) in listOf(null to 8, MusicMotion.BarLane(ScopeRehearsal.BAR, 8, 1, 200_000L) to 6)) {
            val set = MusicMotion.BarsSet(strip, loud, MusicMotion.barsCount(bar != null, false), false)
            val spec = MusicMotion.stripLanes(0, set, bar) { 30_000L + it }
            val (plan, _) = WindowLanes.area(spec, region.first, 8, fx, 60_000, stepMs)
            val tracks = plan.program.tracks
            val bars = tracks.filter { t -> t.segments.single().anchor == 2 }
            assertEquals(want, bars.size, "the program's bar tracks: ${tracks.size} tracks")
            if (bar != null) assertTrue(tracks[0].backdrop is Motion.Backdrop.New && tracks.size == 2 + want, "the pass-through first, then the card's bar, then the bars")
            // the cells tile the strip on each lens
            assertEquals(strip.w, bars.sumOf { it.areaL.w }, "the cells tile the strip")
            assertEquals(strip.translate(-8, 0).x, bars.first().areaL.x)
        }
    }

    /** The scaled DRAW's anchors as the bytes carry them: Bars 2 (the bar's bottom on the row under the strip), Mirror 1 (about
     *  the centre row); one source row at level 15; every step's height and level inside the strip at both lattices. */
    @Test
    fun barsAnchorAtTheBottomAndMirrorAboutTheCentre() {
        for (h in listOf(480, 352)) for (mirror in listOf(false, true)) {
            val strip = ScopeRehearsal.strip(h)
            val set = MusicMotion.BarsSet(strip, loud, 8, mirror)
            val g = set.geo
            val spec = MusicMotion.stripLanes(0, set, null) { 30_000L + it }
            val (plan, blob) = WindowLanes.area(spec, region.first, 8, fx, 60_000, stepMs)
            val segs = plan.program.tracks.map { it.segments.single() }
            println("MusicBarsTest: height $h ${if (mirror) "Mirror" else "Bars"}: strip $strip, pitch ${g.pitch}, bar ${g.barW} px, " +
                "${g.steps} steps of ${g.k} px, T ${spec.steps}, program ${plan.program.bytes.size} B of ${spec.programBytes} declared, area ${blob.size} B")
            assertEquals(Motion.MAX_STEPS, spec.steps, "height $h: T is the engine's 255 with the bars alone")
            assertTrue(blob.size <= WindowLanes.AREA_BYTES && plan.program.bytes.size <= spec.programBytes)
            for (s in segs) {
                assertEquals(if (mirror) 1 else 2, s.anchor, "the anchor")
                assertEquals(g.y, s.y, "the record's row")
                assertTrue(s.h0 in 1..strip.h + 1 && s.h1 in 1..strip.h + 1 && s.lvl0 in 0..15 && s.lvl1 in 0..15, "H ${s.h0}..${s.h1}, level ${s.lvl0}..${s.lvl1}")
            }
            for (u in 0..g.steps) g.lit(0, u)?.let { assertTrue(it.y >= strip.y && it.bottom <= strip.bottom, "step $u: $it inside $strip") }
        }
    }

    /** T at every height with the card's bar (the engine's 255), and the stretch's area bytes, raw and deflated (printed for
     *  the report): the bars' tables are n × (2 + 2T) B beside one 1-row record. */
    @Test
    fun tIsTheEnginesLongestAtEveryHeightAlone() {
        for (h in listOf(288, 352, 416, 480)) for (bar in listOf(false, true)) {
            val strip = ScopeRehearsal.strip(h)
            val b = if (bar) MusicMotion.BarLane(if (ScopeRehearsal.BAR.bottom <= strip.y) ScopeRehearsal.BAR else ScopeRehearsal.BAR.translate(0, -60), 8, 1, 200_000L) else null
            val set = MusicMotion.BarsSet(strip, loud, MusicMotion.barsCount(bar, false), false)
            val spec = MusicMotion.stripLanes(0, set, b) { 30_000L + it }
            val (plan, blob) = WindowLanes.area(spec, region.first, 8, fx, 60_000, stepMs)
            val w = CfwModes.cacheUpdate2(listOf(CfwModes.CacheWrite2(region.first / 4, blob)), 256 * 1024)
            val cost = plan.program.cost(plan.p)
            println("MusicBarsTest: height $h, ${set.n} bars${if (bar) " with the card's bar" else ""}: T ${spec.steps} " +
                "(${"%.0f".format(spec.steps * stepMs)} ms), area ${blob.size} B, write ${w.size} B raw, ${CfwModes.zwrite(w).size} B deflated, " +
                "step cost $cost u (${cost * 100 / Motion.BUDGET_CAP} % of the cap)")
            assertEquals(Motion.MAX_STEPS, spec.steps)
            assertTrue(cost <= Motion.BUDGET_CAP * 8 / 10, "height $h: $cost u past 80 % of the cap")
        }
    }

    /** D204 ruling 2: beside the Wipe the bars are one set — the Wipe's stretches hold the bars' tables, a standing piece is
     *  shortened first; the bars keep their form (6, or 5 with the card's bar) whatever the line. Printed: each stretch's T
     *  with and without the bars (the line's record from 1 to 3 KB of noise). */
    @Test
    fun besideTheWipeTheBarsAreOneSetAndTheStretchIsShortenedFirst() {
        val lines = listOf(0L, 3_000L, 5_000L, 20_000L, 22_000L).map { wm.damage.core.windows.music.LyricsSync.Line(it, "x") }
        fun lane(bytes: Int) = MusicMotion.LineLane("t$bytes", Rect(16, 224, 608, 26), lines) { i ->
            Gray8(608, 26).also { g -> val r = java.util.Random(i.toLong())
                if (i >= 0) { g.fillRect(Rect(0, 2, 608, 20), Level.of(12)); repeat(bytes / 2) { g.pix[r.nextInt(g.pix.size)] = Level.of(1 + r.nextInt(14)).toByte() } } }
        }
        val strip = ScopeRehearsal.strip(480)
        val card = MusicMotion.BarLane(ScopeRehearsal.BAR, 8, 1, 200_000L)
        for (bytes in listOf(1_000, 2_000, 3_000)) for (bar in listOf(null, card)) {
            val n = MusicMotion.barsCount(bar != null, true)
            val set = MusicMotion.BarsSet(strip, loud, n, false)
            fun stretches(withBars: Boolean): List<Pair<Int, Int>> {
                var place = 0L
                val spec = MusicMotion.wipeLanes(0, lane(bytes), bar, bars = if (withBars) set else null) { place }
                return listOf(0L, 5_000L, 12_000L).map { at ->
                    place = at
                    if (!lane(bytes).fits(at, bar, if (withBars) set else null)) -1 to -1
                    else WindowLanes.area(spec, region.first, 8, fx, at, stepMs, first = false).let { (p, blob) -> p.program.T to blob.size }
                }
            }
            val alone = stretches(false); val with = stretches(true)
            println("MusicBarsTest: Wipe, line record ~$bytes B${if (bar != null) ", the card's bar" else ""}: stretches (T, area B) without the bars $alone, with $n bars $with")
            for ((a, w) in alone.zip(with)) if (w.first > 0) assertTrue(w.first <= a.first && w.second <= WindowLanes.AREA_BYTES, "with the bars: $w against $a")
            // a line wiped for its whole 8 s cannot be cut (a REVEAL's table ends at 4096: the line whole), so where it and the
            // bars' tables do not fit, the window gives it the Wipe's own set (D208) — decided once a line (MUS-V1aF, a-F2): its wipe
            // at 5 s and its standing part at 12 s have one answer
            assertEquals(lane(bytes).fits(5_000, bar, set), lane(bytes).fits(12_000, bar, set), "line 3 is decided once, beside $n bars: $with")
            val spec = MusicMotion.wipeLanes(0, lane(bytes), bar, bars = set) { 0L }
            assertEquals(n, WindowLanes.area(spec, region.first, 8, fx, 0, stepMs, first = false).first.program.tracks.count { t -> t.segments.singleOrNull()?.anchor == 2 })
        }
    }

    /** Each scene the lead looks at (`desktop --motion-check`, `music-bars-*`, `music-mirror-*`, `music-meter-*`, `music-pulse-*`, `music-depth-*`, `music-rain-*`, `music-ring-*`) holds on the
     *  model: every step on both lenses is the window's truth paint at the song's place — for the rain, §7.6's glyphs of the
     *  rain the song has at the step's place. Printed: T and the area writes; beside the
     *  Wipe, which lines went where (MUS-V1b ruling 4: the meter's figures for the report). */
    @Test
    fun theRehearsalHoldsForEveryScene() {
        for (sc in BarsRehearsal.scenes()) {
            // MUS-V1aF (review b 1): beside the Wipe with lines as heavy as the PC's face gives, so that a line misses the shared set
            val r = BarsRehearsal.play(sc, line = if (sc.wipe) faceLike else null)
            println("MusicBarsTest: ${sc.name}: ${if (sc.meter) "Meter" else if (sc.pulse) "Pulse" else if (sc.depth) "Depth spectrum" else if (sc.ring) "Speaker ring" else if (sc.rain) "Rain" else "${r.n} bars"}, ${r.checked} steps checked; ${r.notes.joinToString("; ")}")
            assertEquals(emptyList(), r.failures.take(8), "${sc.name}: ${r.failures.size} failure(s)")
            assertTrue(r.checked >= (if (sc.wipe) 250 else 2 * r.steps), "${sc.name}: ${r.checked} steps checked")
            // MUS-V1bF (review b 3): the meter's Wipe scenes too. MUS-V1c: beside Pulse alone (its one table) every line of the face's
            // size fits the shared set (`MusicPulseTest`'s figures), so that scene switches nothing; with the card's bar line 8 misses it.
            // Beside Depth spectrum alone the five lines its scene hears (0–12 s) fit the shared set (`MusicDepthTest`'s figures: line 8,
            // 4,225 B, is the one that misses, heard in its scene with the card's bar). Beside the speaker ring alone the lines that scene
            // hears fit too (line 8 misses it, alone and with the card's bar: `MusicRingTest`). The rain's alone too (its table,
            // record and alphabet 548 B): its scene's lines 1–5 all fit; its Wipe scene with the bar reaches line 8, which misses it
            // (`MusicRainTest`'s face-sized lines)
            if (sc.wipe && (sc.pulse || sc.depth || sc.ring || sc.rain) && !sc.bar) assertTrue(r.notes.none { it.startsWith("from ") && "the Wipe's own set" in it }, "${sc.name}: beside ${if (sc.depth) "Depth spectrum" else if (sc.ring) "the speaker ring" else if (sc.rain) "the rain" else "Pulse"} alone every line heard fits the shared set: ${r.notes}")
            else if (sc.wipe) assertTrue(r.notes.any { it.startsWith("from ") && "the Wipe's own set" in it } && r.notes.count { it.startsWith("from ") } >= 2,
                "${sc.name}: a line of the face's size goes to the Wipe's own set and the next that fits comes back beside the strip: ${r.notes}")
        }
    }

    /** MUS-V1aF (D208, review a F2): the window decides a line once — the line's answer at its start (its stamp less the snap) is
     *  its answer at every place to its end, so its set never changes inside it. Review a's modeled case: line 3 (4.3–8.8 s, a
     *  3,320-B record) beside 6 bars left the shared set at its start and came back at 6.6 s. */
    @Test
    fun aLineIsDecidedOnceAndKeepsItsSetToItsEnd() {
        val strip = ScopeRehearsal.strip(480)
        val lane = faceLike
        for (bar in listOf(null, card)) {
            val set = MusicMotion.BarsSet(strip, loud, MusicMotion.barsCount(bar != null, true), false)
            val moved = ArrayList<String>()
            for ((i, l) in lane.lines.withIndex()) {
                val from = l.tMs - MusicMotion.WIPE_SNAP_MS
                val to = (lane.lines.getOrNull(i + 1)?.tMs ?: (l.tMs + 9_000)) - MusicMotion.WIPE_SNAP_MS
                val first = lane.fits(from, bar, set)
                (from until to step 10).firstOrNull { lane.fits(it, bar, set) != first }?.let {
                    moved += "line ${i + 1} (${lane.pic(i).record.size} B) is ${if (first) "" else "not "}beside the ${set.n} bars at its start and the answer moves at $it ms" }
            }
            println("MusicBarsTest: beside ${set.n} bars${if (bar != null) " and the card's bar" else ""}, the face-sized lines: " +
                lane.lines.indices.joinToString { i -> "${i + 1} ${lane.pic(i).record.size} B ${if (lane.fits(lane.lines[i].tMs, bar, set)) "beside" else if (lane.fits(lane.lines[i].tMs, bar)) "Wipe's own" else "none"}" })
            assertEquals(emptyList(), moved)
        }
    }

    /** MUS-V1aF (review b 10): the heights read against the bands, not against themselves — one bar's band group at full level and
     *  the rest silent paints that bar alone at full height (Bars: the strip's U steps of k px; Mirror: 2kU + 1 rows about the
     *  centre), every other bar at rest. The groups written out: 8 bars take three bands each, 6 four, 5 the split 0–3, 4–8,
     *  9–13, 14–18, 19–23. */
    @Test
    fun oneBandGroupLoudPaintsOnlyItsBarTall() {
        val strip = ScopeRehearsal.strip(480)
        val groups = mapOf(8 to (0 until 8).map { 3 * it until 3 * it + 3 }, 6 to (0 until 6).map { 4 * it until 4 * it + 4 },
            5 to listOf(0..3, 4..8, 9..13, 14..18, 19..23))
        val wrong = ArrayList<String>()
        for ((n, gs) in groups) for (mirror in listOf(false, true)) for ((i, bands) in gs.withIndex()) {
            val g = MusicMotion.BarsGeo(strip, n, mirror)
            val c = Gray8(640, 480)
            MusicMotion.paintBars(c, g, BarsRehearsal.bands(100) { _, b -> if (b in bands) 15 else 0 }, 2_000)
            val rows = (0 until n).map { j -> val x = g.barX(j) + g.barW / 2; (strip.y until strip.bottom).count { y -> Pack.level(c[x, y]) > 0 } }
            val tall = if (mirror) 2 * g.k * g.steps + 1 else g.k * g.steps
            val rest = if (mirror) 1 else 0
            val want = (0 until n).map { if (it == i) tall else rest }
            if (rows != want) wrong += "${if (mirror) "Mirror" else "Bars"} $n, bands $bands loud: lit rows $rows, not $want"
        }
        assertEquals(emptyList(), wrong)
    }

    /** The truth paint at rest (no data): Bars shows nothing in the strip, Mirror a dash on the centre row at the lowest level. */
    @Test
    fun atRestBarsShowNothingAndMirrorADash() {
        val strip = ScopeRehearsal.strip(480)
        for (mirror in listOf(false, true)) {
            val g = MusicMotion.BarsGeo(strip, 8, mirror)
            val c = Gray8(640, 480)
            MusicMotion.paintBars(c, g, null, 0)
            val lit = (strip.y until strip.bottom).flatMap { y -> (strip.x until strip.right).filter { x -> Pack.level(c[x, y]) > 0 }.map { it to y } }
            if (!mirror) assertEquals(emptyList(), lit)
            else {
                assertEquals(setOf(g.y), lit.map { it.second }.toSet(), "Mirror at rest: the centre row")
                assertEquals(8 * g.barW, lit.size)
                assertEquals(setOf(g.level(0)), lit.map { Pack.level(c[it.first, it.second]) }.toSet())
            }
        }
    }

    /** D204 ruling 5: Mirror bars' phone form is the 24-bar renderer mirrored about the strip's centre line. */
    @Test
    fun mirrorBarsPhoneFormIsTheBarsMirrored() {
        val strip = Rect(16, 344, 608, 64)
        val c = Gray8(640, 480)
        val a = MirrorBarsViz.paint(c, strip, loud, 1_000)
        val lit = (a.y until a.bottom).count { y -> (a.x until a.right).any { x -> c[x, y].toInt() != 0 } }
        assertTrue(lit > 4, "something drawn: $lit rows")
        val half = a.h / 2
        for (y in 0 until half) assertContentEquals((a.x until a.right).map { c[it, a.y + y] }, (a.x until a.right).map { c[it, a.y + a.h - 1 - y - (a.h - 2 * half)] }, "row $y and its mirror")
    }
}
