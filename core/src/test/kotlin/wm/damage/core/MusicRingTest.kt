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
import wm.damage.core.windows.music.BarsRehearsal
import wm.damage.core.windows.music.GroupPose
import wm.damage.core.windows.music.LyricsSync
import wm.damage.core.windows.music.MusicMotion
import wm.damage.core.windows.music.RingViz
import wm.damage.core.windows.music.ScopeRehearsal
import wm.damage.core.windows.music.Viz
import wm.damage.core.windows.music.VizData

/**
 * Music's speaker ring as a program the glasses play: ONE track in every layout (1 alone, 3 beside the card's bar or the Wipe, 4
 * beside both), ONE two-axis DRAW of ONE record scaled down only, its width, height, level and per-lens shift on ONE table, read
 * from the program and printed with T, the area's bytes and the step's cost; the one function (the bass group's pose) every step
 * of the table lands on exactly; the one picture across the ladder; the depth (8 px a side behind the plane at rest, at it at the
 * peak) inside the strip; every promise of the picture at the nine poses, the rest's strokes whole among them; the lines beside
 * it. The rehearsal of its eight scenes runs in `MusicBarsTest` (every step on both lenses the truth panned by that step's depth).
 * Made-up band frames only. `DAMAGE_RING_PNG=DIR` writes the 1× strips for the look.
 */
class MusicRingTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xDFF), 0x7C)
    private val region = CfwModes.musicRegion(CfwModes.CACHE2_MAX_RIDERS, true)!!
    private val stepMs = 34 * 1000.0 / 1024
    /** Kicks under a bass line, two a second, 100 s ([BarsRehearsal.kicks]). */
    private val kicks = BarsRehearsal.kicks(2_000, 500.0)
    private val card = MusicMotion.BarLane(ScopeRehearsal.BAR, 8, 1, 200_000L)

    private fun lane(bytes: Int): MusicMotion.LineLane {
        val lines = listOf(0L, 3_000L, 5_000L, 20_000L, 22_000L).map { LyricsSync.Line(it, "x") }
        return MusicMotion.LineLane("t$bytes", Rect(16, 224, 608, 26), lines) { i ->
            Gray8(608, 26).also { g -> val r = java.util.Random(i.toLong())
                if (i >= 0) { g.fillRect(Rect(0, 2, 608, 20), Level.of(12)); repeat(bytes / 2) { g.pix[r.nextInt(g.pix.size)] = Level.of(1 + r.nextInt(14)).toByte() } } }
        }
    }

    /** The ring's one track whatever the layout — 1 alone, 3 beside the card's bar (the pass-through and the bar first), 3 beside the
     *  Wipe, 4 beside both — on level 0 over the strip, one DRAW of the set's one record at the centre anchors, scaled down only, its
     *  size, level and shift on the one table. D248 read from the bytes: each lens's picture 8 − q px a side behind the plane
     *  (disparity 8 here) at pose q, the left image left. Printed for the report: T, the program's bytes, the record's and the
     *  area's, raw and deflated, at 480 and 352, alone and with the card's bar, and the step cost. */
    @Test
    fun theRingsOneTrackInEveryLayoutAndItsBytes() {
        for (h in listOf(480, 352)) for (bar in listOf(false, true)) {
            val strip = ScopeRehearsal.strip(h)
            val b = if (bar) MusicMotion.BarLane(if (ScopeRehearsal.BAR.bottom <= strip.y) ScopeRehearsal.BAR else ScopeRehearsal.BAR.translate(0, -60), 8, 1, 200_000L) else null
            val set = MusicMotion.RingSet(strip, kicks)
            val spec = MusicMotion.stripLanes(0, set, b) { 30_000L + it }
            val (plan, blob) = WindowLanes.area(spec, region.first, 8, fx, 60_000, stepMs)
            val w = CfwModes.cacheUpdate2(listOf(CfwModes.CacheWrite2(region.first / 4, blob)), 256 * 1024)
            val tracks = plan.program.tracks
            val cost = plan.program.cost(plan.p)
            val m = set.geo
            println("MusicRingTest: height $h, the speaker ring${if (bar) " with the card's bar" else ""}: ${tracks.size} tracks, T ${spec.steps} " +
                "(${"%.0f".format(spec.steps * stepMs)} ms), program ${plan.program.bytes.size} B of ${spec.programBytes} declared, the record ${m.rw}x${m.rh} " +
                "${(ringSrc(plan.program.tracks.last()))?.bytes} B, area ${blob.size} B (the table ${set.tableBytes(spec.steps)} B), write ${w.size} B raw, ${CfwModes.zwrite(w).size} B deflated, " +
                "step cost $cost u (${cost * 100 / Motion.BUDGET_CAP} % of the cap); sizes ${m.wRest}x${m.hRest}..${m.w(RingViz.POSES)}x${m.h(RingViz.POSES)} (+${m.aW}, +${m.aH} a pose)")
            assertEquals(if (bar) 3 else 1, tracks.size, "height $h: the program's tracks")
            assertEquals(Motion.MAX_STEPS, spec.steps, "height $h: T is the engine's 255")
            assertTrue(blob.size <= WindowLanes.AREA_BYTES && plan.program.bytes.size <= spec.programBytes)
            assertTrue(cost <= Motion.BUDGET_CAP * 8 / 10, "height $h: $cost u past 80 % of the cap")
            val ring = tracks.last()
            assertTrue(ring.backdrop is Motion.Backdrop.Level && ring.backdrop.code == 0 && ring.areaL == strip.translate(-8, 0) && ring.areaR == strip.translate(8, 0),
                "the ring's track on level 0 over the strip at the plane's disparity")
            val s = ring.segments.single()
            val src = ringSrc(ring)
            assertTrue(s.ease is Motion.Ease.Table && src != null && src.w == m.rw && src.h == m.rh && s.anchor == (1 or (1 shl 2)),
                "one DRAW of the set's record (${m.rw}x${m.rh}) at the centre anchors (vertical 1, horizontal 1), on a table")
            val (q0, qT) = s.lvl0 - RingViz.REST_LV to s.lvl1 - RingViz.REST_LV
            assertTrue(q0 != qT && s.w0 == m.w(q0) && s.w1 == m.w(qT) && s.h0 == m.h(q0) && s.h1 == m.h(qT), "height $h: the size at poses $q0..$qT: ${s.w0}x${s.h0} → ${s.w1}x${s.h1}")
            assertTrue(maxOf(s.w0, s.w1) <= m.rw && maxOf(s.h0, s.h1) <= m.rh && minOf(s.w0, s.w1, s.h0, s.h1) >= 1, "scaled down only, never to nothing")
            assertTrue(ring.perLens && s.xL == m.x0 - 8 - (8 - q0) && s.xR == m.x0 + 8 + (8 - q0) && s.dxL == qT - q0 && s.dxR == -(qT - q0),
                "height $h: xL ${s.xL} xR ${s.xR} (the record's left ${m.x0}) dxL ${s.dxL} dxR ${s.dxR} over poses $q0..$qT — not 8 − q px a side behind the plane at pose q")
            if (bar) assertTrue(tracks[0].backdrop is Motion.Backdrop.New, "the pass-through first beside the card's bar")
        }
        val set = MusicMotion.RingSet(ScopeRehearsal.strip(480), kicks)
        for (b in listOf(null, card)) {
            var place = 0L
            val spec = MusicMotion.wipeLanes(0, lane(1_000), b, bars = set) { place }
            val counts = listOf(0L, 5_000L, 20_000L).map { at -> place = at
                WindowLanes.area(spec, region.first, 8, fx, at, stepMs, first = false).let { (p, blob) -> Triple(p.program.tracks.size, p.program.T, blob.size) } }
            println("MusicRingTest: beside the Wipe${if (b != null) " and the card's bar" else ""}: stretches (tracks, T, area B) $counts")
            assertEquals(listOf(if (b != null) 4 else 3), counts.map { it.first }.distinct(), "beside the Wipe: the program's tracks")
        }
    }

    /** The record a track's one segment draws (null: not a record). */
    private fun ringSrc(t: Motion.Track): Motion.Source.Record? = t.segments.single().source as? Motion.Source.Record

    /** The ONE table lands every step on the one function's pose exactly — the drawn width, height and level and each lens's offset
     *  behind the plane — over stretches that rise, fall, sit still and cross kicks, at 480 and 352 and with the bass silent. The
     *  engine's eased value is v0 + ((D·E[j] + 2048) >> 12) (`FIRMWARE.md` §5.4). */
    @Test
    fun theOneTableLandsEveryStepOnTheOneFunctionsPose() {
        val bad = ArrayList<String>()
        val noBass = BarsRehearsal.bands(2_000) { fr, b -> if (b < 8) 0 else 9 }
        for (set in listOf(MusicMotion.RingSet(ScopeRehearsal.strip(480), kicks), MusicMotion.RingSet(ScopeRehearsal.strip(352), kicks),
                MusicMotion.RingSet(ScopeRehearsal.strip(480), BarsRehearsal.kicks(2_000, 60_000.0 / 175)), MusicMotion.RingSet(ScopeRehearsal.strip(352), noBass)))
            for (h0 in listOf(0L, 1_234L, 30_000L, 61_500L, 95_000L)) for (steps in listOf(1, 7, 255)) {
                val q = set.poses(h0, steps, stepMs)
                val seg = MusicMotion.ringSeg(set, h0, steps, stepMs) { 0 }
                val e = (seg.ease as Motion.Ease.Table).e
                assertTrue(2 * kotlin.math.abs(seg.qT - seg.q0) >= RingViz.POSES, "the j = 0 pose is the far end")
                val m = set.geo
                val fields = listOf<Pair<String, (Int) -> Int>>("width" to m::w, "height" to m::h, "level" to m::level, "left offset" to { p -> -(8 - p) }, "right offset" to { p -> 8 - p })
                for ((name, f) in fields) for (j in 0 until steps) {
                    val v = f(seg.q0) + (((f(seg.qT) - f(seg.q0)) * e[j] + 2048) shr 12)
                    if (v != f(q[j])) { bad += "${set.strip} from $h0 ms, $steps steps: the $name at step ${j + 1} is $v, not ${f(q[j])} (pose ${q[j]})"; break }
                }
                if ((0 until steps).any { j -> q[j] != GroupPose.pose(set.data, GroupPose.BASS, h0 + Math.round(j * stepMs)) }) bad += "${set.strip} from $h0 ms: the table's poses are not the bass group's"
            }
        assertEquals(emptyList(), bad.take(12))
    }

    /** The bass alone moves the ring, and a swell never comes nearer than three a second: with the mids and highs at full scale and
     *  no bass it rests (pose 0) everywhere; on kicks two a second every kick rises to the peak and is back to the loudness's pose
     *  within [GroupPose.DECAY_MS]; on kicks 175 a minute (343 ms apart) the rises to the peak stand at least [GroupPose.HIT_GAP_MS]
     *  apart. Sampled every ms. */
    @Test
    fun theBassAloneMovesTheRingNeverFasterThanThreeASecond() {
        val loudElse = BarsRehearsal.bands(400) { _, b -> if (b < 8) 0 else 15 }
        assertEquals(setOf(0), (0L until 20_000L step 7).map { RingViz.pose(loudElse, it) }.toSet(), "no bass: the rest")
        for ((name, data, every) in listOf(Triple("120 a minute", kicks, 500.0), Triple("175 a minute", BarsRehearsal.kicks(2_000, 60_000.0 / 175), 60_000.0 / 175))) {
            val peaks = ArrayList<Long>(); var prev = 0
            for (p in 0L until 60_000L) { val q = RingViz.pose(data, p); if (q == RingViz.POSES && prev < RingViz.POSES) peaks += p; prev = q }
            val gaps = peaks.zipWithNext { a, b -> b - a }
            println("MusicRingTest: kicks $name: ${peaks.size} peaks in 60 s (kicks ${(60_000 / every).toInt()}), the least gap ${gaps.minOrNull()} ms")
            assertTrue(gaps.all { it >= GroupPose.HIT_GAP_MS }, "$name: two peaks nearer than ${GroupPose.HIT_GAP_MS} ms: ${gaps.filter { it < GroupPose.HIT_GAP_MS }.take(4)}")
            // every kick a peak but the first: the track's start is a rise from silence (a hit at 0 ms), 250 ms before it
            if (every == 500.0) assertEquals(119, peaks.size, "$name: every kick from 750 ms to 59.75 s a peak")
            assertTrue(peaks.isNotEmpty())
        }
    }

    /** ONE picture across the ladder: the phone's frames ([RingViz.paint], what the window draws wherever the glasses do not play the
     *  ring) are the lanes' truth paint ([RingViz.paintRing] over the set's geometry) at every place, the rect the same box and every
     *  lit pixel inside it; at rest level 4, the peak at 12. */
    @Test
    fun onePictureAcrossTheLadder() {
        val bad = ArrayList<String>()
        for (h in listOf(480, 416, 352, 288)) {
            val strip = ScopeRehearsal.strip(h)
            val set = MusicMotion.RingSet(strip, kicks)
            for (p in (0L..6_000L step 37)) {
                val phone = Gray8(640, 480); val glass = Gray8(640, 480)
                val box = RingViz.paint(phone, strip, kicks, p)
                RingViz.paintRing(glass, set.geo, kicks, p)
                if (box != set.geo.box) bad += "height $h at $p ms: the phone's rect $box is not the set's box ${set.geo.box}"
                if (!phone.pix.contentEquals(glass.pix)) bad += "height $h at $p ms: the phone's frame is not the lanes' truth paint"
                val b = set.geo.box
                if ((strip.y until strip.bottom).any { y -> (strip.x until strip.right).any { x -> Pack.level(glass[x, y]) != 0 && (x < b.x || x >= b.right || y < b.y || y >= b.bottom) } })
                    bad += "height $h at $p ms: ink outside the box $b"
            }
            val m = set.geo
            for ((q, lv) in listOf(0 to 4, RingViz.POSES to 12)) {
                val g = Gray8(640, 480).also { RingViz.paintPose(it, m, q) }
                val levels = (strip.y until strip.bottom).flatMap { y -> (strip.x until strip.right).map { x -> Pack.level(g[x, y]) } }.filter { it != 0 }.toSet()
                if (levels != setOf(lv)) bad += "height $h, pose $q: the ring's levels $levels, not $lv"
            }
        }
        assertEquals(emptyList(), bad.take(12))
        System.getenv("DAMAGE_RING_PNG")?.let { look(java.nio.file.Path.of(it)) }
    }

    /** D248 through `pulseBack`: the picture rests 8 px a side behind its chain's plane, one px a side nearer a pose, its peak AT the
     *  plane; at the four heights, the narrowest strip and a 576-px one the drawn record at every pose, moved each lens's way, stays
     *  inside the strip (the track's area is the strip at the plane's disparity). Printed: the record, the room at the peak. */
    @Test
    fun theDepthStaysInsideTheStripAtEveryHeight() {
        val bad = ArrayList<String>()
        assertEquals((8 downTo 0).toList(), (0..RingViz.POSES).map { MusicMotion.pulseBack(it) }, "8 px a side behind the plane at rest, at it at the peak")
        val strips = listOf(480, 416, 352, 288).map { "height $it" to ScopeRehearsal.strip(it) } + listOf("the narrowest" to Rect(16, 400, Viz.MIN_W, Viz.MIN_H), "576x72" to Rect(32, 200, 576, 72))
        for ((name, strip) in strips) {
            val m = RingViz.Geo(strip)
            println("MusicRingTest: $name, the strip $strip: the record ${m.rw}x${m.rh}, drawn ${m.wRest}x${m.hRest}..${m.w(RingViz.POSES)}x${m.h(RingViz.POSES)}; room at the peak ${m.drawn(RingViz.POSES).x - strip.x} px a side")
            for (q in 0..RingViz.POSES) for ((lens, dx) in listOf("L" to -(8 - q), "R" to 8 - q)) {
                val r = m.drawn(q, dx)
                if (r.x < strip.x || r.right > strip.right || r.y < strip.y || r.bottom > strip.bottom) bad += "$name, pose $q, $lens: $r is outside the strip $strip"
            }
        }
        assertEquals(emptyList(), bad.take(12))
    }

    /** Every promise of the picture at the nine poses and every height — Music Mode's strips and `VizTest`'s: the ink at most
     *  [RingViz.inkBudget] (`VizTest.inkStaysUnderBudget`), some at rest; nothing lit outside the strip nor the box; a higher pose never
     *  smaller nor dimmer; the peak the record's own size (scaled down only). On Music Mode's strips (608x48 at 352 and 288, 608x64 at
     *  416 and 480), at every pose, each ring drawn alone is ONE stroke (8-connected: no dashes — the rest's strokes are whole) and
     *  the three drawn together stay three wherever the oval is 16 rows or more (at the rest of a 48-row strip, 12 rows, a gap is
     *  one row and the rim meets the cone's ring at the oval's tips: printed). Printed: the ink at rest and at the peak. */
    @Test
    fun everyPromiseOfThePictureHoldsAtTheNinePoses() {
        val bad = ArrayList<String>()
        val strips = listOf(480, 416, 352, 288).map { "Music Mode at $it" to ScopeRehearsal.strip(it) } +
            listOf(Rect(16, 0, 608, 48), Rect(16, 120, 608, 56), Rect(32, 240, 576, 72), Rect(16, 384, 608, 96), Rect(0, 0, Viz.MIN_W, Viz.MIN_H))
                .map { "VizTest's ${it.w}x${it.h}" to it }
        for ((name, strip) in strips) {
            val m = RingViz.Geo(strip)
            if (m.w(RingViz.POSES) != m.rw || m.h(RingViz.POSES) != m.rh) bad += "$name: the peak ${m.w(RingViz.POSES)}x${m.h(RingViz.POSES)} is not the record's ${m.rw}x${m.rh}"
            val inks = (0..RingViz.POSES).map { q ->
                val g = Gray8(640, 480)
                RingViz.paintPose(g, m, q)
                val lit = (0 until 480).flatMap { y -> (0 until 640).filter { x -> Pack.level(g[x, y]) != 0 }.map { x -> x to y } }
                lit.firstOrNull { (x, y) -> x < strip.x || x >= strip.right || y < strip.y || y >= strip.bottom }?.let { bad += "$name, pose $q: ($it) lit outside the strip" }
                lit.firstOrNull { (x, y) -> m.box.let { b -> x < b.x || x >= b.right || y < b.y || y >= b.bottom } }?.let { bad += "$name, pose $q: ($it) lit outside the box ${m.box}" }
                if (q > 0 && (m.w(q) < m.w(q - 1) || m.h(q) < m.h(q - 1) || m.level(q) < m.level(q - 1))) bad += "$name, pose $q: smaller or dimmer than pose ${q - 1}"
                if (name.startsWith("Music Mode")) {
                    for (k in RingViz.RINGS.indices) strokes(m, q, setOf(k)).let { if (it != 1) bad += "$name, pose $q: ring $k drawn alone is $it pieces, not one stroke" }
                    val together = strokes(m, q, RingViz.RINGS.indices.toSet())
                    if (q == 0) println("MusicRingTest: $name at rest (${m.w(0)}x${m.h(0)}): the rings drawn together are $together piece(s)")
                    if (m.h(q) >= 16 && together != RingViz.RINGS.size) bad += "$name, pose $q: the rings drawn together are $together pieces, not ${RingViz.RINGS.size}"
                }
                lit.size.toDouble() / (strip.w * strip.h)
            }
            println("MusicRingTest: $name, the strip $strip: ink at rest ${"%.3f".format(inks[0])}, at the peak ${"%.3f".format(inks.last())} (the most: ${"%.3f".format(inks.max())}) of ${RingViz.inkBudget}; the record ${m.rw}x${m.rh}")
            if (inks.max() > RingViz.inkBudget) bad += "$name: the ring spends ${"%.3f".format(inks.max())} ink, over its promised ${RingViz.inkBudget}"
            if (inks[0] <= 0.0) bad += "$name: nothing lit at rest"
        }
        assertEquals(emptyList(), bad.take(12))
    }

    /** The 8-connected pieces of rings [rings] alone drawn at pose [q] by the engine's maps (the record's rows and columns the pose
     *  keeps, as [RingViz.paintPose] draws them). */
    private fun strokes(m: RingViz.Geo, q: Int, rings: Set<Int>): Int {
        val rec = Gray8(m.rw, m.rh).also { RingViz.paintRings(it, rings) }
        val w = m.w(q); val h = m.h(q)
        val lit = Array(h) { r -> BooleanArray(w) { c -> Pack.level(rec[((2 * c + 1) * m.rw) / (2 * w), ((2 * r + 1) * m.rh) / (2 * h)]) != 0 } }
        val seen = Array(h) { BooleanArray(w) }
        var pieces = 0
        for (r0 in 0 until h) for (c0 in 0 until w) if (lit[r0][c0] && !seen[r0][c0]) {
            pieces++
            val todo = ArrayDeque(listOf(r0 to c0)); seen[r0][c0] = true
            while (todo.isNotEmpty()) {
                val (r, c) = todo.removeFirst()
                for (dr in -1..1) for (dc in -1..1) { val rr = r + dr; val cc = c + dc
                    if (rr in 0 until h && cc in 0 until w && lit[rr][cc] && !seen[rr][cc]) { seen[rr][cc] = true; todo.addLast(rr to cc) } }
            }
        }
        return pieces
    }

    /** Beside the Wipe (`chooseSet` as it stands): the rehearsal song's nine lines at the face's sizes beside the ring, with and
     *  without the card's bar — each decided once a line (the answer at the line's start holds to its end). Printed for the report:
     *  each line's record and its set, and the stretch at its start. */
    @Test
    fun theFaceSizedLinesBesideTheRingAreDecidedOnceALine() {
        val face = MusicBarsTest().faceLike
        val set = MusicMotion.RingSet(ScopeRehearsal.strip(480), kicks)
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
            println("MusicRingTest: beside the speaker ring${if (bar != null) " and the card's bar" else ""}, the face-sized lines: ${said.joinToString()}")
            assertEquals(emptyList(), moved)
        }
    }

    /** The look at true 1× for the tuning (`DAMAGE_RING_PNG=DIR`), each frame the strip at 352 with the left lens above the right as
     *  the glasses draw them in Music Mode (disparity 0, each lens moved 8 − q px outward), the levels as the panel's green:
     *  `ring-rest-peak.png` the rest and the peak; `ring-kick.png` 24 consecutive steps from just before a kick (the rise and the
     *  decay); `ring-sweep.png` the poses 0..8..0 one a step (each size change the edges make); `ring-wobble.png` 24 consecutive steps of
     *  a held bass that wobbles a level on a pose's edge ([BarsRehearsal.wobble]). The truth paint, which the rehearsal
     *  holds equal to the model's every step. */
    private fun look(dir: java.nio.file.Path) {
        val strip = ScopeRehearsal.strip(352)
        val m = RingViz.Geo(strip)
        fun write(name: String, poses: List<Int>) {
            val hh = strip.h
            val img = java.awt.image.BufferedImage(640, poses.size * (2 * hh + 6), java.awt.image.BufferedImage.TYPE_INT_RGB)
            for ((k, q) in poses.withIndex()) for ((lens, dx) in listOf(-(8 - q), 8 - q).withIndex()) {
                val g = Gray8(640, 480)
                RingViz.paintPose(g, m, q, dx)
                val y0 = k * (2 * hh + 6) + lens * (hh + 1)
                for (y in 0 until hh) for (x in 0 until 640) img.setRGB(x, y0 + y, if (x == strip.x - 1 || x == strip.right) 0x202020 else (Pack.level(g[x, strip.y + y]) * 17) shl 8)
            }
            java.nio.file.Files.createDirectories(dir)
            javax.imageio.ImageIO.write(img, "png", dir.resolve(name).toFile())
            println("MusicRingTest: the look at 1x: ${dir.resolve(name)} (poses $poses)")
        }
        write("ring-rest-peak.png", listOf(0, RingViz.POSES))
        val kick = 250L + 500L * 20
        write("ring-kick.png", (0 until 24).map { j -> RingViz.pose(kicks, kick - 100 + Math.round(j * stepMs)) })
        write("ring-sweep.png", (0..RingViz.POSES).toList() + (RingViz.POSES - 1 downTo 0).toList())
        val wob = BarsRehearsal.wobble(2_000)
        write("ring-wobble.png", (0 until 24).map { j -> RingViz.pose(wob, 10_000 + Math.round(j * stepMs)) })
    }
}
