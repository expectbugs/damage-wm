package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.motion.Motion
import wm.damage.core.shell.WindowLanes
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.windows.music.BarsRehearsal
import wm.damage.core.windows.music.MusicMotion
import wm.damage.core.windows.music.RainViz
import wm.damage.core.windows.music.ScopeRehearsal
import wm.damage.core.windows.music.VizData

/**
 * Music's rulings 2, 6, 7, 8: Rain in tempo as a program the glasses play — one GLYPHS RAIN track (reveal 0)
 * in every layout (1 alone, 3 beside the card's bar or the Wipe, 4 beside both) on ONE table of the one function
 * ([RainViz.e]), read from the program and printed with T and the area's bytes; its seams, where no step is without the rain the
 * song has there; its falls, which start only on K5's kept swells; the face-sized lines beside it. The rehearsal of its eight
 * scenes runs in `MusicBarsTest` (every step on both lenses §7.6's glyphs of the rain the song has at the step's place). The 1× look for the tuning:
 * `DAMAGE_RAIN_LOOK=DIR`. Synthetic envelopes and beats only.
 */
class MusicRainTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xDFF), 0x7C)
    private val region = CfwModes.musicRegion(CfwModes.CACHE2_MAX_RIDERS, true)!!
    private val stepMs = 34 * 1000.0 / 1024
    private val card = MusicMotion.BarLane(ScopeRehearsal.BAR, 8, 1, 200_000L)
    private fun data(scene: String): VizData = BarsRehearsal.scenes().first { it.name == scene }.data
    private val scenes = listOf("rain-loud", "rain-quiet", "rain-fast", "rain-beatless")

    /** Ruling 2: the rain's set is ONE track whatever the layout — 1 alone, 3 beside the card's bar (the pass-through and the bar
     *  first), 3 beside the Wipe, 4 beside both: a GLYPHS RAIN of reveal 0 over the strip on level 0, on a table, its seed the
     *  constant, no depth (the plane's ±d on each lens: the areas moved, the offsets alike and still). Printed for the report: T,
     *  the program's bytes and the area's, raw and deflated, at 480 and 352, alone and with the card's bar, and the step cost. */
    @Test
    fun theRainsOneTrackInEveryLayoutAndItsBytes() {
        val d = data("rain-loud")
        for (h in listOf(480, 352)) for (bar in listOf(false, true)) {
            val strip = ScopeRehearsal.strip(h)
            val b = if (bar) MusicMotion.BarLane(if (ScopeRehearsal.BAR.bottom <= strip.y) ScopeRehearsal.BAR else ScopeRehearsal.BAR.translate(0, -60), 8, 1, 200_000L) else null
            val set = MusicMotion.RainSet(strip, d)
            val spec = MusicMotion.stripLanes(0, set, b) { it - 30_000L }          // laid at 60 s: the song at 30 s, inside the data
            val (plan, blob) = WindowLanes.area(spec, region.first, 8, fx, 60_000, stepMs)
            val w = CfwModes.cacheUpdate2(listOf(CfwModes.CacheWrite2(region.first / 4, blob)), 256 * 1024)
            val tracks = plan.program.tracks
            val cost = plan.program.cost(plan.p)
            println("MusicRainTest: height $h, rain${if (bar) " with the card's bar" else ""}: ${tracks.size} tracks, T ${plan.program.T} of the room's ${spec.steps} " +
                "(${"%.0f".format(plan.program.T * stepMs)} ms), ${set.geo.cols} columns × ${set.geo.rows} rows, program ${plan.program.bytes.size} B of ${spec.programBytes} declared, " +
                "area ${blob.size} B (the table, record and alphabet ${set.tableBytes(spec.steps)} B, the font's glyphs and table in the rest), write ${w.size} B raw, " +
                "${CfwModes.zwrite(w).size} B deflated, step cost $cost u (${cost * 100 / Motion.BUDGET_CAP} % of the cap)")
            assertEquals(if (bar) 3 else 1, tracks.size, "height $h: the program's tracks")
            assertEquals(Motion.MAX_STEPS, spec.steps, "height $h: the room's T is the engine's 255")
            assertTrue(plan.program.T in Motion.MAX_STEPS - 70..Motion.MAX_STEPS, "height $h: a stretch of ${plan.program.T} steps")
            assertTrue(blob.size <= WindowLanes.AREA_BYTES && plan.program.bytes.size <= spec.programBytes)
            assertTrue(cost <= Motion.BUDGET_CAP * 8 / 10, "height $h: $cost u past 80 % of the cap")
            val t = tracks.last()
            val s = t.segments.single()
            val e = (s.ease as Motion.Ease.Table).e
            assertTrue((1 until e.size).any { e[it] < e[it - 1] }, "height $h: the stretch's table falls back at a fall's start (inside the data)")
            assertTrue(t.backdrop is Motion.Backdrop.Level && (t.backdrop as Motion.Backdrop.Level).code == 0 && t.perLens &&
                t.areaL == strip.translate(-8, 0) && t.areaR == strip.translate(8, 0), "the rain's track: level 0 over the strip at the plane's disparity")
            assertTrue(s.verb == Motion.GLYPHS && s.kind == Motion.RAIN && s.rain?.reveal == 0 && s.ease is Motion.Ease.Table,
                "one GLYPHS RAIN, reveal 0 (not in place), on a table")
            val r = s.rain!!
            assertTrue(r.cols == set.geo.cols && r.cw == RainViz.CW && r.ch == RainViz.CH && r.trail == RainViz.TRAIL && r.spread == set.geo.spread &&
                r.flicker == RainViz.FLICKER && r.headLvl == RainViz.HEAD_LV && r.tailLvl == RainViz.TAIL_LV && r.alphabet.codes.contentEquals(RainViz.CODES),
                "the rain record is RainViz's")
            assertTrue(s.xL == set.geo.x0 - strip.x && s.xR == s.xL && s.dxL == 0 && s.dxR == 0 && s.dy == 0 && s.h0 == RainViz.SEED,
                "no depth: the columns' offsets alike on both lenses and still (xL ${s.xL} xR ${s.xR} dxL ${s.dxL} dxR ${s.dxR}), the seed the constant")
            if (bar) assertTrue(tracks[0].backdrop is Motion.Backdrop.New, "the pass-through first beside the card's bar")
        }
        val set = MusicMotion.RainSet(ScopeRehearsal.strip(480), d)
        for (b in listOf(null, card)) {
            var place = 0L
            val spec = MusicMotion.wipeLanes(0, BarsRehearsal.LINE, b, bars = set) { place }
            val counts = listOf(0L, 5_000L, 20_000L).map { at -> place = at
                WindowLanes.area(spec, region.first, 8, fx, at, stepMs, first = false).let { (p, blob) -> Triple(p.program.tracks.size, p.program.T, blob.size) } }
            println("MusicRainTest: beside the Wipe${if (b != null) " and the card's bar" else ""}: stretches (tracks, T, area B) $counts")
            assertEquals(listOf(if (b != null) 4 else 3), counts.map { it.first }.distinct(), "beside the Wipe: the program's tracks")
        }
    }

    /** A chain of [n] stretches of the strip's own set from [h0]: each one's step 1 place, T and E[1..T]. */
    private fun chain(set: MusicMotion.RainSet, h0: Long, n: Int): List<Triple<Long, Int, IntArray>> {
        var at = h0
        return List(n) {
            val t = set.stretchSteps(at, Motion.MAX_STEPS, stepMs)
            Triple(at, t, set.eases(at, t, stepMs)).also { at = set.place(at, t + 1, stepMs) }
        }
    }

    /** Cells the rain lights at the ease [e] (§7.6), from the contract's text. */
    private fun lit(g: RainViz.Geo, e: Int): Int = RainViz.heads(g, e).sumOf { h -> (maxOf(0, h - RainViz.TRAIL + 1)..minOf(g.rows - 1, h)).count() }

    /** Ruling 2: no step of a stretch is without rain at a seam — the strip's own set ends each stretch where
     *  the function itself is drained (a fall's last step or the dark), so every step of every stretch, its step T included, is
     *  the function's rain at that step's place; across each seam the steps that light nothing are no more than a fall's own end
     *  lights nothing inside the stretch (the heads past the strip's foot, then the drained step) — never a step cut out of a fall.
     *  Over six stretches of each scene's data. Red with the stretch the room's T whatever the rain (`stretchSteps` returning
     *  [most]). */
    @Test
    fun noStepOfAStretchIsWithoutRainAtASeam() {
        val bad = ArrayList<String>()
        val g = RainViz.Geo(ScopeRehearsal.strip(480))
        for (name in scenes) {
            val d = data(name)
            val set = MusicMotion.RainSet(ScopeRehearsal.strip(480), d)
            val ch = chain(set, 1_000L, 6)
            for ((k, s) in ch.withIndex()) {
                val (h0, t, e) = s
                for (j in 1..t) RainViz.e(d, set.place(h0, j, stepMs)).let { f -> if (e[j - 1] != f) bad += "$name stretch ${k + 1} step $j of $t: E ${e[j - 1]}, the rain there $f" }
                if (k == ch.size - 1) continue
                // across the seam: the dark run that holds step T, in this stretch's last steps and the next one's first
                val next = ch[k + 1].third
                val around = (e.takeLast(6) + next.take(6).toList()).map { lit(g, it) }
                val run = around.drop(5).let { r -> r.takeWhile { it == 0 }.size } + around.take(5).reversed().takeWhile { it == 0 }.size
                // the longest run of dark steps at a fall's end inside the stretch, away from its seams
                val inner = e.toList().subList(6, t - 6).map { lit(g, it) }.fold(0 to 0) { (best, cur), n -> if (n == 0) maxOf(best, cur + 1) to cur + 1 else best to 0 }.first
                if (d.pulseSwells.isNotEmpty() && run > maxOf(inner, 1)) bad += "$name seam ${k + 1}: $run steps light nothing about step T, a fall's end inside the stretch $inner (${around})"
            }
            println("MusicRainTest: $name, six stretches of the strip's own set: T ${ch.map { it.second }}")
        }
        assertEquals(emptyList(), bad.take(12), "${bad.size} step(s)")
    }

    /** Rulings 2 and 6: a fall never starts where K5's kept swells do not allow one — every fall's start is one of
     *  `VizData.pulseSwells` (never two nearer than three a second): loud, every one; quiet, every other by its place in K5's
     *  list; beats at four a second, K5's thinning and no more; no beats in the track, paced by the loudness (0.6–1.6 s) and none
     *  in silence. And the table: a step where E falls back is a step whose place a kept start has just passed, and every kept
     *  start in a stretch has its step. Red with every swell kept, with the beats read in place of K5's swells, or with the
     *  loudness rule reversed. */
    @Test
    fun aFallNeverStartsWhereK5sKeptSwellsDoNotAllowOne() {
        val bad = ArrayList<String>()
        for (name in scenes) {
            val d = data(name)
            val k5 = d.pulseSwells.map { (it * 1_000L + 1_023L) / 1_024L }
            val starts = (0L until 50_000L).mapNotNull { RainViz.fallAt(d, it)?.first }.distinct()
            val gaps = starts.zipWithNext { a, b -> b - a }
            when (name) {
                "rain-loud" -> if (starts != k5.filter { it < 50_000L }) bad += "$name: the falls start at ${starts.take(6)}…, not at every kept swell ${k5.take(6)}…"
                "rain-quiet" -> if (starts != k5.filterIndexed { i, s -> i % 2 == 0 && s < 50_000L }) bad += "$name: the falls start at ${starts.take(6)}…, not at every other kept swell"
                "rain-fast" -> if (!k5.containsAll(starts) || starts.size < k5.count { it < 50_000L } / 2) bad += "$name: ${starts.size} falls, not K5's kept swells"
                "rain-beatless" -> {
                    if (gaps.any { it !in RainViz.BUSY_MS..RainViz.QUIET_MS + 20 }) bad += "$name: gaps ${gaps.filter { it !in RainViz.BUSY_MS..RainViz.QUIET_MS + 20 }.take(6)}"
                    if (starts.any { s -> (0..6).all { d.rmsAt(s - 20L * it) == 0 } }) bad += "$name: a fall starts in silence"
                }
            }
            if (d.pulseSwells.isNotEmpty() && !k5.containsAll(starts)) bad += "$name: a fall starts off K5's swells: ${starts.filter { it !in k5 }.take(6)}"
            if (d.pulseSwells.isNotEmpty() && gaps.any { it < 333 }) bad += "$name: two falls ${gaps.min()} ms apart (three a second at most)"
            // the glasses' tables: where E falls back, a kept start since the step before; each kept start has its step
            val set = MusicMotion.RainSet(ScopeRehearsal.strip(480), d)
            for ((h0, t, e) in chain(set, 1_000L, 4)) {
                val inside = starts.filter { it > set.place(h0, 1, stepMs) && it <= set.place(h0, t, stepMs) }
                val back = (2..t).filter { j -> e[j - 1] < e[j - 2] && e[j - 2] != 4096 || (e[j - 2] == 4096 && e[j - 1] < 4096) }
                val want = inside.map { s -> (2..t).first { j -> set.place(h0, j, stepMs) >= s } }
                if (back != want) bad += "$name stretch at $h0: E starts a fall at steps ${back.take(8)}, the kept starts at ${want.take(8)}"
            }
        }
        assertEquals(emptyList(), bad.take(12), "${bad.size} problem(s)")
    }

    /** A track with no beats: [RainViz.fallAt] answers from the starts walked once per data ([VizData.beatlessFalls]) as the walk
     *  from the track's start answered at each place — every ms from before the start to past the end of two made-up beatless
     *  envelopes (the rehearsal's sweep, and a loud passage cut by silences long and short). The walk is written out here. */
    @Test
    fun aTrackWithNoBeatsAnswersAsTheWalkFromItsStart() {
        fun loud(d: VizData, ms: Long): Double = (0..6).maxOf { k -> val p = ms - 20L * k; if (p < 0 || p / 20 >= d.rmsCount) 0.0 else d.rmsAt(p) / 15.0 }
        fun walk(d: VizData, pos: Long): Pair<Long, Long>? {
            var t = 0L; var start = -1L
            while (t < d.rmsCount * 20L) {
                val l = loud(d, t)
                if (l > 0.0) { if (t > pos) return if (start < 0) null else start to t; start = t }
                t += if (l > 0.0) Math.round(RainViz.QUIET_MS - (RainViz.QUIET_MS - RainViz.BUSY_MS) * l) else RainViz.BUSY_MS
            }
            return if (start < 0 || start > pos) null else start to Long.MAX_VALUE
        }
        val cut = ScopeRehearsal.envelope(IntArray(2_000) { i -> if (i in 400..700 || i in 1_200..1_230) 0 else 3 + (((i * 2654435761L) ushr 9) % 13).toInt() })
        for ((name, d) in listOf("the sweep" to data("rain-beatless"), "silences" to cut)) {
            assertTrue(d.pulseSwells.isEmpty(), "$name: no beats")
            val bad = (-50L..d.rmsCount * 20L + 2_000L).filter { RainViz.fallAt(d, it) != walk(d, it) }
            println("MusicRainTest: $name, no beats: ${d.beatlessFalls.size} fall starts, the search and the walk differ at ${bad.size} places")
            assertEquals(emptyList(), bad.take(8).map { "$it ms: ${RainViz.fallAt(d, it)}, the walk ${walk(d, it)}" }, name)
        }
    }

    /** Ruling 13: the rehearsal song's nine lines at the face's sizes beside the rain, with and without the card's bar — each decided
     *  once a line ([MusicMotion.chooseSet]: the answer at the line's start holds to its end). Printed for the report: each line's
     *  record and its set, and the stretch at its start. Beside the Wipe the stretch is the Wipe's: printed with it, the steps T
     *  whose place the function does not drain (one step without the rain the song has, a seam the Wipe's lines place). */
    @Test
    fun theFaceSizedLinesBesideRainAreDecidedOnceALine() {
        val face = MusicBarsTest().faceLike
        val set = MusicMotion.RainSet(ScopeRehearsal.strip(480), data("rain-loud"))
        for (bar in listOf(null, card)) {
            val moved = ArrayList<String>(); val said = ArrayList<String>()
            var place = 0L; var cut = 0; var beside = 0
            val spec = MusicMotion.wipeLanes(0, face, bar, bars = set) { place }
            for ((i, l) in face.lines.withIndex()) {
                val from = l.tMs - MusicMotion.WIPE_SNAP_MS
                val to = (face.lines.getOrNull(i + 1)?.tMs ?: (l.tMs + 9_000)) - MusicMotion.WIPE_SNAP_MS
                val first = MusicMotion.chooseSet(face, from, bar, set).let { it.line to it.strip }
                (from until to step 10).firstOrNull { q -> MusicMotion.chooseSet(face, q, bar, set).let { it.line to it.strip } != first }?.let {
                    moved += "line ${i + 1} (${face.pic(i).record.size} B) is $first at its start and the answer moves at $it ms" }
                val t = if (first == (true to true)) { place = maxOf(0L, from); WindowLanes.area(spec, region.first, 8, fx, place, stepMs, first = false).first.program.T } else null
                // a later stretch beside the Wipe is laid from the place heard at its step 1, here [place]
                if (t != null) { beside++; if (RainViz.e(set.data, set.place(place, t, stepMs)) != 4096) cut++ }
                said += "${i + 1} ${face.pic(i).record.size} B ${when (first) { true to true -> "beside (T $t)"; true to false -> "Wipe's own"; else -> "none" }}"
            }
            println("MusicRainTest: beside the rain${if (bar != null) " and the card's bar" else ""}, the face-sized lines: ${said.joinToString()}; " +
                "$cut of the $beside stretches beside the Wipe end on a step whose place the rain does not drain")
            assertEquals(emptyList(), moved)
        }
    }

    /** The 1× look for the tuning (`DAMAGE_RAIN_LOOK=DIR`, nothing otherwise): the glasses' strip (the left lens, every step) across
     *  a seam of each scene — the twelve steps each side of the first stretch's step T — and the phone's streaks at the same
     *  places; the levels as the panel's green. */
    @Test
    fun theLookAt1x() {
        val dir = System.getenv("DAMAGE_RAIN_LOOK")?.let { java.nio.file.Path.of(it) } ?: return
        java.nio.file.Files.createDirectories(dir)
        for (sc in BarsRehearsal.scenes().filter { it.rain && !it.wipe }) {
            val strip = ScopeRehearsal.strip(sc.height)
            val set = MusicMotion.RainSet(strip, sc.data)
            val bar = if (sc.bar) card else null
            val heard = ScopeRehearsal.heardFrom(sc.fromMs)
            val places = ArrayList<Long>()                          // each step's place, a frame a step (every = 1)
            val p = ScopeRehearsal.chain(MusicMotion.stripLanes("look", set, bar, heard), 2, 1, heard, d = 0) { place, _, _, _ -> places += place; null }
            val t1 = p.frames.filter { it.label.startsWith("1/") }.maxOf { it.label.substringAfter("/").toInt() }
            val frames = p.frames.zip(places).filter { (f, _) -> val (k, j) = f.label.split("/").map { it.toInt() }; (k == 1 && j > t1 - 12) || (k == 2 && j <= 12) }
            val rows = frames.size
            val img = java.awt.image.BufferedImage(2 * strip.w + 8, rows * (strip.h + 2), java.awt.image.BufferedImage.TYPE_INT_RGB)
            for ((i, fp) in frames.withIndex()) {
                val (f, place) = fp
                for (y in 0 until strip.h) for (x in 0 until strip.w) img.setRGB(x, i * (strip.h + 2) + y, (ScopeRehearsal.level(f.l, strip.x + x, strip.y + y) * 17) shl 8)
                val g = Gray8(640, 480)
                RainViz.paint(g, strip, sc.data, place)
                for (y in 0 until strip.h) for (x in 0 until strip.w) img.setRGB(strip.w + 8 + x, i * (strip.h + 2) + y, (Pack.level(g[strip.x + x, strip.y + y]) * 17) shl 8)
            }
            javax.imageio.ImageIO.write(img, "png", dir.resolve("${sc.name}.png").toFile())
            println("MusicRainTest: the look at 1x: ${dir.resolve("${sc.name}.png")} ($rows steps across the seam after step $t1; glasses left, phone right)")
        }
    }
}
