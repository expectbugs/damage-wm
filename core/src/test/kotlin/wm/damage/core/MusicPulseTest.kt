package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.gfx.Pack
import wm.damage.core.motion.Motion
import wm.damage.core.shell.PulseFit
import wm.damage.core.shell.WindowLanes
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.windows.music.BarsRehearsal
import wm.damage.core.windows.music.LyricsSync
import wm.damage.core.windows.music.MusicMotion
import wm.damage.core.windows.music.PulseViz
import wm.damage.core.windows.music.ScopeRehearsal
import wm.damage.core.windows.music.Viz
import wm.damage.core.windows.music.VizData

/**
 * Music's stage MUS-V1c (D245): Pulse as a program the glasses play — its two tracks in every layout (2 alone, 4 beside the
 * card's bar or the Wipe, 5 beside both) on ONE table that moves the band's size, its level and the per-lens shift together,
 * read from the program and printed with T and the area's bytes; the one function (the pose) every step of the table lands on
 * exactly; K5's thinning of the beats; the one picture across the ladder; the depth behind the plane inside the strip at every
 * height (MUS-V1cF, D248); every promise of the picture at the nine poses; the face-sized lines beside it; a held note that does
 * not flip the band (MUS-V1cG, D251). The rehearsal of its
 * eight scenes runs in `MusicBarsTest` (every step on both lenses the truth panned by that step's depth). Synthetic envelopes and
 * beats only.
 */
class MusicPulseTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xDFF), 0x7C)
    private val region = CfwModes.musicRegion(CfwModes.CACHE2_MAX_RIDERS, true)!!
    private val stepMs = 34 * 1000.0 / 1024
    /** Up and down every 3 s for 200 s. */
    private val sweep = ScopeRehearsal.envelope(IntArray(10_000) { i -> val ph = i % 150; if (ph < 75) ph / 5 else 15 - (ph - 75) / 5 })
    private val silent = ScopeRehearsal.envelope(IntArray(10_000) { 0 })
    private val two = BarsRehearsal.withBeats(sweep, IntArray(400) { 250 + 500 * it })
    private val card = MusicMotion.BarLane(ScopeRehearsal.BAR, 8, 1, 200_000L)

    private fun lane(bytes: Int): MusicMotion.LineLane {
        val lines = listOf(0L, 3_000L, 5_000L, 20_000L, 22_000L).map { LyricsSync.Line(it, "x") }
        return MusicMotion.LineLane("t$bytes", Rect(16, 224, 608, 26), lines) { i ->
            Gray8(608, 26).also { g -> val r = java.util.Random(i.toLong())
                if (i >= 0) { g.fillRect(Rect(0, 2, 608, 20), Level.of(12)); repeat(bytes / 2) { g.pix[r.nextInt(g.pix.size)] = Level.of(1 + r.nextInt(14)).toByte() } } }
        }
    }

    /** Ruling 7: Pulse's set is two tracks whatever the layout — 2 alone, 4 beside the card's bar (the pass-through and the bar
     *  first), 4 beside the Wipe, 5 beside both: the rule on level 0, then the band with no backdrop inside it, both one DRAW of
     *  the one unit on the SAME table (ruling 1). Printed for the report: T, the program's bytes and the area's, raw and deflated,
     *  at 480 and 352, alone and with the card's bar, and the step cost. */
    @Test
    fun thePulsesTwoTracksInEveryLayoutAndItsBytes() {
        for (h in listOf(480, 352)) for (bar in listOf(false, true)) {
            val strip = ScopeRehearsal.strip(h)
            val b = if (bar) MusicMotion.BarLane(if (ScopeRehearsal.BAR.bottom <= strip.y) ScopeRehearsal.BAR else ScopeRehearsal.BAR.translate(0, -60), 8, 1, 200_000L) else null
            val set = MusicMotion.PulseSet(strip, two)
            val spec = MusicMotion.stripLanes(0, set, b) { 30_000L + it }
            val (plan, blob) = WindowLanes.area(spec, region.first, 8, fx, 60_000, stepMs)
            val w = CfwModes.cacheUpdate2(listOf(CfwModes.CacheWrite2(region.first / 4, blob)), 256 * 1024)
            val tracks = plan.program.tracks
            val cost = plan.program.cost(plan.p)
            println("MusicPulseTest: height $h, Pulse${if (bar) " with the card's bar" else ""}: ${tracks.size} tracks, T ${spec.steps} " +
                "(${"%.0f".format(spec.steps * stepMs)} ms), program ${plan.program.bytes.size} B of ${spec.programBytes} declared, area ${blob.size} B " +
                "(the table ${set.tableBytes(spec.steps)} B), write ${w.size} B raw, ${CfwModes.zwrite(w).size} B deflated, step cost $cost u (${cost * 100 / Motion.BUDGET_CAP} % of the cap)")
            assertEquals(if (bar) 4 else 2, tracks.size, "height $h: the program's tracks")
            assertEquals(Motion.MAX_STEPS, spec.steps, "height $h: T is the engine's 255")
            assertTrue(blob.size <= WindowLanes.AREA_BYTES && plan.program.bytes.size <= spec.programBytes)
            assertTrue(cost <= Motion.BUDGET_CAP * 8 / 10, "height $h: $cost u past 80 % of the cap")
            val (rule, band) = tracks.takeLast(2)
            assertTrue(rule.backdrop is Motion.Backdrop.Level && rule.backdrop.code == 0 && band.backdrop is Motion.Backdrop.None &&
                band.areaL == rule.areaL && band.areaR == rule.areaR && rule.areaL == strip.translate(-8, 0) && rule.areaR == strip.translate(8, 0),
                "the rule's track level 0 over the strip at the plane's disparity, the band's with no backdrop inside it")
            val (rs, bs) = rule.segments.single() to band.segments.single()
            assertTrue(rs.ease is Motion.Ease.Table && rs.ease === bs.ease, "both tracks on the ONE table")
            assertTrue(rs.lvl0 == PulseViz.RULE_LV && rs.lvl1 == PulseViz.RULE_LV && rs.w0 == rs.w1 && rs.h0 == PulseViz.RULE_H && rs.h1 == PulseViz.RULE_H,
                "the rule: its level and size held, only the shift moves")
            // D248 read from the program's bytes: both tracks a per-lens pair, each lens's picture 8 − q px a side behind the plane
            // (disparity 8 here) at pose q — the left image left of the plane's, the right image right (the band's level is the
            // rest's + the pose), so it rests 8 behind and its peak is at the plane — red with the shift tied to 0, with dxR = dxL,
            // with the lenses swapped, with the rest and the peak exchanged or with one lens's area for both
            val (q0, qT) = bs.lvl0 - PulseViz.REST_LV to bs.lvl1 - PulseViz.REST_LV
            val cx = set.geo.cx
            for ((what, s) in listOf("the rule" to rs, "the band" to bs))
                assertTrue(rule.perLens && band.perLens && qT != q0 && s.xL == cx - 8 - (8 - q0) && s.xR == cx + 8 + (8 - q0) &&
                    s.dxL == qT - q0 && s.dxR == -(qT - q0),
                    "height $h, $what: xL ${s.xL} xR ${s.xR} (the centre $cx) dxL ${s.dxL} dxR ${s.dxR} over poses $q0..$qT — not 8 − q px a side behind the plane at pose q")
            if (bar) assertTrue(tracks[0].backdrop is Motion.Backdrop.New, "the pass-through first beside the card's bar")
        }
        val set = MusicMotion.PulseSet(ScopeRehearsal.strip(480), two)
        for (b in listOf(null, card)) {
            var place = 0L
            val spec = MusicMotion.wipeLanes(0, lane(1_000), b, bars = set) { place }
            val counts = listOf(0L, 5_000L, 20_000L).map { at -> place = at
                WindowLanes.area(spec, region.first, 8, fx, at, stepMs, first = false).let { (p, blob) -> Triple(p.program.tracks.size, p.program.T, blob.size) } }
            println("MusicPulseTest: beside the Wipe${if (b != null) " and the card's bar" else ""}: stretches (tracks, T, area B) $counts")
            assertEquals(listOf(if (b != null) 5 else 4), counts.map { it.first }.distinct(), "beside the Wipe: the program's tracks")
        }
    }

    /** Ruling 1 and 2: the ONE table lands every step on the one function's pose exactly — the band's width, height and level and
     *  each lens's offset behind the plane (D248), over stretches that rise, fall, sit still and cross beats. The engine's eased
     *  value is v0 + ((D·E[j] + 2048) >> 12) (§5.4). */
    @Test
    fun theOneTableLandsEveryStepOnTheOneFunctionsPose() {
        val bad = ArrayList<String>()
        val beatless = MusicMotion.PulseSet(ScopeRehearsal.strip(480), sweep)
        for (set in listOf(MusicMotion.PulseSet(ScopeRehearsal.strip(480), two), MusicMotion.PulseSet(ScopeRehearsal.strip(352), two), beatless))
            for (h0 in listOf(0L, 1_234L, 30_000L, 61_500L, 199_000L)) for (steps in listOf(1, 7, 255)) {
                val q = set.poses(h0, steps, stepMs)
                val seg = MusicMotion.pulseSeg(set, h0, steps, stepMs) { 0 }
                val e = (seg.ease as Motion.Ease.Table).e
                assertTrue(2 * kotlin.math.abs(seg.qT - seg.q0) >= PulseViz.POSES, "the j = 0 pose is the far end")
                val m = set.geo
                val fields = listOf<Pair<String, (Int) -> Int>>("width" to m::w, "height" to m::h, "level" to m::level, "left offset" to { p -> -(8 - p) }, "right offset" to { p -> 8 - p })
                for ((name, f) in fields) for (j in 0 until steps) {
                    val v = f(seg.q0) + (((f(seg.qT) - f(seg.q0)) * e[j] + 2048) shr 12)
                    if (v != f(q[j])) { bad += "${set.strip} from $h0 ms, $steps steps: the $name at step ${j + 1} is $v, not ${f(q[j])} (pose ${q[j]})"; break }
                }
            }
        assertEquals(emptyList(), bad.take(12))
    }

    /** Ruling 6: the beats are K5's — every other one swells above three a second (`PulseFit.step`), one with no kept beat within
     *  4 s on either side does not (the 15-a-minute floor, `PulseFit.keptAt`), and with no beats the loudness alone. Over silence a
     *  kept beat is pose 4 (0.45 of the full swell) and decays to rest in 250 ms; the loudness is the greatest of the envelope's
     *  last [PulseViz.HOLD_MS] (MUS-V1cG). Red with every beat kept. */
    @Test
    fun theBeatsSwellAsK5ThinsThem() {
        val atTwo = BarsRehearsal.withBeats(silent, IntArray(40) { 1_000 + 500 * it })
        val atFour = BarsRehearsal.withBeats(silent, IntArray(80) { 1_000 + 250 * it })
        val lone = BarsRehearsal.withBeats(silent, intArrayOf(1_000, 9_000, 20_000, 20_500))
        assertEquals(1, PulseFit.step(atTwo.beatsMs)); assertEquals(2, PulseFit.step(atFour.beatsMs))
        assertEquals(listOf(4, 2, 0, 4), listOf(3_000L, 3_125L, 3_300L, 3_500L).map { PulseViz.pose(atTwo, it) }, "two a second: every beat swells and decays")
        val four = (0 until 8).map { PulseViz.pose(atFour, 3_000L + 250 * it) }
        assertEquals(listOf(4, 0, 4, 0, 4, 0, 4, 0), four, "four a second: every other beat swells")
        assertEquals(listOf(0, 0, 4, 4), listOf(1_000L, 9_000L, 20_000L, 20_500L).map { PulseViz.pose(lone, it) }, "a beat with no kept neighbour within 4 s does not swell")
        for (p in listOf(0L, 700L, 1_500L, 2_250L, 2_999L)) {
            val loud = ScopeRehearsal.envelope(IntArray(500) { i -> val ph = i % 150; if (ph < 75) ph / 5 else 15 - (ph - 75) / 5 })
            fun lv(ms: Long) = if (ms < 0) 0L else ((ms / 20) % 150).let { ph -> if (ph < 75) ph / 5 else 15 - (ph - 75) / 5 }
            val held = (0..PulseViz.HOLD_MS / 20).maxOf { lv(p - 20 * it) }
            val want = Math.round(PulseViz.POSES * 0.50 * held / 15.0 / 0.85).toInt()
            assertEquals(want, PulseViz.pose(loud, p), "beatless at $p ms: the loudness alone")
        }
    }

    /** Ruling 2 and 5: ONE picture across the ladder. The phone's frames ([PulseViz.paint], what the window draws wherever the
     *  glasses do not play Pulse) are the lanes' truth paint ([PulseViz.paintPulse] over the set's geometry) at every place, the
     *  rect the same box; at rest the band at level 4 (today's rest was 3) over the faint rule; the peak at 12. */
    @Test
    fun onePictureAcrossTheLadder() {
        val bad = ArrayList<String>()
        for (h in listOf(480, 416, 352, 288)) {
            val strip = ScopeRehearsal.strip(h)
            val set = MusicMotion.PulseSet(strip, two)
            for (p in (0L..6_000L step 37)) {
                val phone = Gray8(640, 480); val glass = Gray8(640, 480)
                val box = PulseViz.paint(phone, strip, two, p)
                PulseViz.paintPulse(glass, set.geo, two, p)
                if (box != set.geo.box) bad += "height $h at $p ms: the phone's rect $box is not the set's box ${set.geo.box}"
                if (!phone.pix.contentEquals(glass.pix)) bad += "height $h at $p ms: the phone's frame is not the lanes' truth paint"
                val lit = (strip.y until strip.bottom).flatMap { y -> (strip.x until strip.right).map { x -> x to y } }.filter { (x, y) -> Pack.level(glass[x, y]) != 0 }
                if (lit.any { (x, y) -> set.geo.box.let { b -> x < b.x || x >= b.right || y < b.y || y >= b.bottom } }) bad += "height $h at $p ms: ink outside the box ${set.geo.box}"
            }
            val rest = Gray8(640, 480)
            PulseViz.paint(rest, strip, null, 0)
            val m = PulseViz.Geo(strip)
            val band = m.band(0)
            if (Pack.level(rest[band.x, band.y]) != 4 || Pack.level(rest[m.rule().x, m.rule().y]) != PulseViz.RULE_LV)
                bad += "height $h at rest: the band ${Pack.level(rest[band.x, band.y])} and the rule ${Pack.level(rest[m.rule().x, m.rule().y])}"
            if (m.level(PulseViz.POSES) != 12) bad += "height $h: the peak's level ${m.level(PulseViz.POSES)}"
        }
        assertEquals(emptyList(), bad.take(12))
    }

    /** D248 (which replaces D245 ruling 3): the picture rests [MusicMotion.PULSE_REST_BACK] = 8 px a side behind its chain's plane and
     *  comes one px a side nearer a pose, its peak AT the plane — never nearer, at every disparity; at the four heights, the narrowest
     *  strip (where the room's cut binds) and a 576-px one, the swept columns of every pose stay inside the strip on both lenses (the
     *  tracks' areas are the strip at the plane's disparity). Printed for the report: the widths, the heights and the room at rest
     *  and at the peak. */
    /** MUS-V1cG (D251, reader a's "for his eye"): the loudness part moves one pose per ~3.2 of the envelope's 16 levels, so a held
     *  note whose envelope wobbles by one level on a pose's edge flipped the band between two poses (54–58 px, a level, 1 px of
     *  depth a side) from step to step. Counted at the glasses' steps — A-B-A flips within three steps, a second — for (a) the
     *  rehearsal's Pulse songs, (b) a held tone wobbling by one level around each pose's edge (seeded, 10 s an edge), (c) the same
     *  with a beat every 500 ms; and what the hold ([PulseViz.HOLD_MS]) does to a rise (none) and a fall (its lag). Printed for
     *  the report; (b) and (c) at most twice a second. Red with the hold at 0. */
    @Test
    fun aHeldNoteDoesNotFlipTheBand() {
        fun flips(data: VizData, from: Long, ms: Long): Double {
            val q = IntArray((ms / stepMs).toInt()) { j -> PulseViz.pose(data, from + Math.round(j * stepMs)) }
            return (1 until q.size - 1).count { q[it - 1] == q[it + 1] && q[it] != q[it - 1] } * 1000.0 / ms
        }
        fun f(x: Double) = "%.2f".format(java.util.Locale.ROOT, x)
        // the loudness part's pose edges (beatless): the levels L and L + 1 with different poses, each held 10 s, wobbling between them
        val edges = (0 until 15).filter { l -> Math.round(PulseViz.POSES * 0.50 * l / 15.0 / 0.85) != Math.round(PulseViz.POSES * 0.50 * (l + 1) / 15.0 / 0.85) }
        val r = java.util.Random(251)
        val held = ScopeRehearsal.envelope(edges.flatMap { l -> List(500) { l + r.nextInt(2) } }.toIntArray())
        val span = edges.size * 10_000L
        val beat = BarsRehearsal.withBeats(held, IntArray((span / 500).toInt()) { 250 + 500 * it })
        val songs = BarsRehearsal.scenes().filter { it.pulse }.distinctBy { it.data to it.fromMs }
        val a = songs.map { "${it.name} ${f(flips(it.data, it.fromMs, 25_000L))}" }
        val b = flips(held, 0L, span); val c = flips(beat, 0L, span)
        // a fall from full scale to silence at 1 s, and a rise from silence to full scale: ms until the pose has moved
        val fall = ScopeRehearsal.envelope(IntArray(100) { if (it < 50) 15 else 0 })
        val rise = ScopeRehearsal.envelope(IntArray(100) { if (it < 50) 0 else 15 })
        val fallLag = (1_000L..2_000L).first { PulseViz.pose(fall, it) == 0 } - 1_000L
        val riseLag = (1_000L..2_000L).first { PulseViz.pose(rise, it) == PulseViz.pose(rise, 1_999L) } - 1_000L
        val said = "flips a second at the glasses' steps — (a) ${a.joinToString()}; (b) a held tone on the ${edges.size} pose edges ${f(b)}; " +
            "(c) with a beat every 500 ms ${f(c)}; the hold ${PulseViz.HOLD_MS} ms: a rise shows after $riseLag ms, a fall after $fallLag ms"
        println("MusicPulseTest $said")
        assertTrue(b <= 2.0 && c <= 2.0, "a held note flips the band: $said")
        assertEquals(0L, riseLag, "a rise shows at once: $said")
        assertTrue(fallLag <= PulseViz.HOLD_MS + 20, "a fall lags by the hold and one slot at most: $said")
    }

    @Test
    fun theDepthStaysInsideTheStripAtEveryHeight() {
        val bad = ArrayList<String>()
        assertEquals((8 downTo 0).toList(), (0..PulseViz.POSES).map { MusicMotion.pulseBack(it) },
            "8 px a side behind the plane at rest, one px nearer a pose, at the plane at the peak")
        val strips = listOf(480, 416, 352, 288).map { "height $it" to ScopeRehearsal.strip(it) } + listOf("the narrowest" to Rect(16, 400, Viz.MIN_W, Viz.MIN_H), "576x72" to Rect(32, 200, 576, 72))
        for ((name, strip) in strips) {
            val m = PulseViz.Geo(strip)
            val peak = m.rule(); val rest = m.rule(-8)          // the rule is the widest part at every pose; the left lens at rest
            println("MusicPulseTest: $name, the strip $strip: width ${m.wRest}..${m.w(PulseViz.POSES)} px (+${m.aW} a pose, the cap ${m.maxW}), " +
                "height ${m.hRest}..${m.h(PulseViz.POSES)} rows (+${m.aH} a pose, the cap ${m.maxH}); room at the peak ${peak.x - strip.x} px a side, " +
                "at rest ${rest.x - strip.x} px on the side the picture is moved to and ${strip.right - rest.right} on the other")
            for (q in 0..PulseViz.POSES) for ((lens, dx) in listOf("L" to -(8 - q), "R" to 8 - q))
                for (r in listOf(m.band(q, dx), m.rule(dx))) if (r.x < strip.x || r.right > strip.right || r.y < strip.y || r.bottom > strip.bottom)
                    bad += "$name, pose $q, $lens: $r is outside the strip $strip"
        }
        assertEquals(emptyList(), bad.take(12))
    }

    /** MUS-V1cF (the class of the gate's ink red): every promise a test or a document makes about a visualizer's picture, held by
     *  each of the nine poses at every height — Music Mode's strips (608x64 at 480 and 416, 608x48 at 352 and 288) and `VizTest`'s
     *  (608x48, x56, x96, 576x72 and the least, 48x16): the ink at most [PulseViz.inkBudget] over the strip
     *  (`VizTest.inkStaysUnderBudget`) and some at rest (`nullAndShortDataPaintTheRestingForm`); nothing lit outside the strip
     *  (`VizTest`'s "stays inside the rect") nor outside the box the paint returns (`Viz.kt`: ONE rect holds every pixel it can
     *  light); the band inside the strip's rows; the band 4..12 over the faint rule, never dimmer at rest than the old rest's 3
     *  (D245 ruling 5); a higher pose never smaller nor dimmer. Printed: the ink at rest and at the peak. */
    @Test
    fun everyPromiseOfThePictureHoldsAtTheNinePoses() {
        val bad = ArrayList<String>()
        val strips = listOf(480, 416, 352, 288).map { "Music Mode at $it" to ScopeRehearsal.strip(it) } +
            listOf(Rect(16, 0, 608, 48), Rect(16, 120, 608, 56), Rect(32, 240, 576, 72), Rect(16, 384, 608, 96), Rect(0, 0, Viz.MIN_W, Viz.MIN_H))
                .map { "VizTest's ${it.w}x${it.h}" to it }
        for ((name, strip) in strips) {
            val m = PulseViz.Geo(strip)
            val inks = (0..PulseViz.POSES).map { q ->
                val g = Gray8(640, 480)
                PulseViz.paintPose(g, m, q)
                val lit = (0 until 480).flatMap { y -> (0 until 640).filter { x -> Pack.level(g[x, y]) != 0 }.map { x -> x to y } }
                lit.firstOrNull { (x, y) -> x < strip.x || x >= strip.right || y < strip.y || y >= strip.bottom }?.let { bad += "$name, pose $q: ($it) lit outside the strip" }
                lit.firstOrNull { (x, y) -> m.box.let { b -> x < b.x || x >= b.right || y < b.y || y >= b.bottom } }?.let { bad += "$name, pose $q: ($it) lit outside the box ${m.box}" }
                val band = m.band(q)
                if (band.y < strip.y || band.bottom > strip.bottom) bad += "$name, pose $q: the band $band leaves the strip's rows"
                if (Pack.level(g[band.x, band.y]) != m.level(q) || m.level(q) !in 4..12) bad += "$name, pose $q: the band at ${Pack.level(g[band.x, band.y])}, the pose's level ${m.level(q)}"
                if (q > 0 && (m.w(q) < m.w(q - 1) || m.h(q) < m.h(q - 1) || m.level(q) < m.level(q - 1))) bad += "$name, pose $q: smaller or dimmer than pose ${q - 1}"
                lit.size.toDouble() / (strip.w * strip.h)
            }
            if (Pack.level(Gray8(640, 480).also { PulseViz.paintPose(it, m, 0) }.let { it[m.rule().x, m.rule().y] }) != PulseViz.RULE_LV)
                bad += "$name: the rule is not at its faint level ${PulseViz.RULE_LV}"
            if (m.level(0) < 3) bad += "$name: the rest's level ${m.level(0)} is dimmer than the old rest's 3"
            println("MusicPulseTest: $name, the strip $strip: ink at rest ${"%.3f".format(inks[0])}, at the peak ${"%.3f".format(inks.last())} (the most: ${"%.3f".format(inks.max())}) of ${PulseViz.inkBudget}; the peak band ${m.w(PulseViz.POSES)}x${m.h(PulseViz.POSES)}")
            if (inks.max() > PulseViz.inkBudget) bad += "$name: Pulse spends ${"%.3f".format(inks.max())} ink, over its promised ${PulseViz.inkBudget}"
            if (inks[0] <= 0.0) bad += "$name: nothing lit at rest"
        }
        assertEquals(emptyList(), bad.take(12))
    }

    /** Ruling 7 (D208 as built for the bars): the rehearsal song's nine lines at the face's sizes beside Pulse, with and without
     *  the card's bar — each decided once a line ([MusicMotion.chooseSet]: the answer at the line's start holds to its end). Printed
     *  for the report: each line's record and its set, and the stretch at its start. */
    @Test
    fun theFaceSizedLinesBesidePulseAreDecidedOnceALine() {
        val face = MusicBarsTest().faceLike
        val set = MusicMotion.PulseSet(ScopeRehearsal.strip(480), two)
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
            println("MusicPulseTest: beside Pulse${if (bar != null) " and the card's bar" else ""}, the face-sized lines: ${said.joinToString()}")
            assertEquals(emptyList(), moved)
        }
    }
}
