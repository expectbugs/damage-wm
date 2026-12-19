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
import wm.damage.core.windows.music.DepthViz
import wm.damage.core.windows.music.GroupPose
import wm.damage.core.windows.music.LyricsSync
import wm.damage.core.windows.music.MusicMotion
import wm.damage.core.windows.music.PulseViz
import wm.damage.core.windows.music.ScopeRehearsal
import wm.damage.core.windows.music.Viz
import wm.damage.core.windows.music.VizData

/**
 * Music's stage MUS-V2a: Depth spectrum as a program the glasses play — the bass, the mids and the highs as three of Pulse's
 * bands side by side, each on its own table moving its width, height, level and per-lens shift together (the rulings' 1, 4–6,
 * 8, 9): its three tracks in every layout (3 alone, 5 beside the card's bar or the Wipe, 6 beside both), read from the program
 * and printed with T, the area's bytes and the step's cost; each table landing every step on its group's pose exactly; each band
 * moving on its own group alone; ONE picture across the ladder; each band's depth behind the plane inside its third at every
 * height (D248's rule); every promise of the picture at every pose; no band swelling more than three times a second; the
 * face-sized lines beside it. The rehearsal of its nine scenes runs in `MusicBarsTest` (every step on both lenses the truth, each
 * band panned by its own group's depth); `DAMAGE_DEPTH_LOOK=DIR` writes their strips at 1×. Made-up band frames only.
 */
class MusicDepthTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xDFF), 0x7C)
    private val region = CfwModes.musicRegion(CfwModes.CACHE2_MAX_RIDERS, true)!!
    private val stepMs = 34 * 1000.0 / 1024
    private val card = MusicMotion.BarLane(ScopeRehearsal.BAR, 8, 1, 200_000L)
    /** The rehearsal's kicks at 120 a minute under swept mids and ticking highs ([BarsRehearsal.scenes]' `depth-kicks120`). */
    private val kicks = BarsRehearsal.scenes().first { it.name == "depth-kicks120" }.data
    /** A made-up song for the tables: every band's level hashed a frame (loud, hits everywhere) with a quiet second in every five. */
    private val varied = BarsRehearsal.bands(4_000) { fr, b ->
        val h = (fr * 2654435761L + b * 40503L) ushr 9
        if (fr % 100 in 60..79) (h % 3).toInt() else (h % 16).toInt() }

    private fun lane(bytes: Int): MusicMotion.LineLane {
        val lines = listOf(0L, 3_000L, 5_000L, 20_000L, 22_000L).map { LyricsSync.Line(it, "x") }
        return MusicMotion.LineLane("t$bytes", Rect(16, 224, 608, 26), lines) { i ->
            Gray8(608, 26).also { g -> val r = java.util.Random(i.toLong())
                if (i >= 0) { g.fillRect(Rect(0, 2, 608, 20), Level.of(12)); repeat(bytes / 2) { g.pix[r.nextInt(g.pix.size)] = Level.of(1 + r.nextInt(14)).toByte() } } }
        }
    }

    /** Rulings 1 and 4: Depth spectrum's set is three tracks whatever the layout — 3 alone, 5 beside the card's bar (the pass-through
     *  and the bar first), 5 beside the Wipe, 6 beside both: band i over its third on level 0, one DRAW of the one unit on its OWN
     *  table. D248 read from the program's bytes: each band a per-lens pair, each lens's band 8 − q px a side behind the plane at
     *  its pose q. Printed for the report: T, the program's bytes and the area's, raw and deflated, at 480 and 352, alone and
     *  with the card's bar, and the step's cost. */
    @Test
    fun theThreeBandsTracksInEveryLayoutAndItsBytes() {
        for (h in listOf(480, 352)) for (bar in listOf(false, true)) {
            val strip = ScopeRehearsal.strip(h)
            val b = if (bar) card else null
            val set = MusicMotion.DepthSet(strip, kicks)
            val spec = MusicMotion.stripLanes(0, set, b) { 1_000L + it }
            val (plan, blob) = WindowLanes.area(spec, region.first, 8, fx, 60_000, stepMs)
            val w = CfwModes.cacheUpdate2(listOf(CfwModes.CacheWrite2(region.first / 4, blob)), 256 * 1024)
            val tracks = plan.program.tracks
            val cost = plan.program.cost(plan.p)
            println("MusicDepthTest: height $h, Depth spectrum${if (bar) " with the card's bar" else ""}: ${tracks.size} tracks, T ${spec.steps} " +
                "(${"%.0f".format(spec.steps * stepMs)} ms), program ${plan.program.bytes.size} B of ${spec.programBytes} declared, area ${blob.size} B " +
                "(the tables ${set.tableBytes(spec.steps)} B), write ${w.size} B raw, ${CfwModes.zwrite(w).size} B deflated, step cost $cost u (${"%.1f".format(cost * 100.0 / Motion.BUDGET_CAP)} % of the cap)")
            assertEquals(if (bar) 5 else 3, tracks.size, "height $h: the program's tracks")
            assertEquals(Motion.MAX_STEPS, spec.steps, "height $h: T is the engine's 255")
            assertTrue(blob.size <= WindowLanes.AREA_BYTES && plan.program.bytes.size <= spec.programBytes)
            assertTrue(cost <= Motion.BUDGET_CAP * 8 / 10, "height $h: $cost u past 80 % of the cap")
            val bands = tracks.takeLast(3)
            val eases = bands.map { it.segments.single().ease }
            assertTrue(eases.all { it is Motion.Ease.Table } && eases.distinct().size == 3 && eases.indices.all { i -> eases.indices.none { j -> j != i && eases[i] === eases[j] } },
                "a table a band, none shared")
            for ((i, t) in bands.withIndex()) {
                val c = set.geo.cells[i]; val g = set.geo.bands[i]; val s = t.segments.single()
                assertTrue(t.backdrop is Motion.Backdrop.Level && (t.backdrop as Motion.Backdrop.Level).code == 0 && t.areaL == c.translate(-8, 0) && t.areaR == c.translate(8, 0),
                    "band $i: its track level 0 over its third ${c} at the plane's disparity")
                val (q0, qT) = s.lvl0 - PulseViz.REST_LV to s.lvl1 - PulseViz.REST_LV
                assertTrue(t.perLens && qT != q0 && s.xL == g.cx - 8 - (8 - q0) && s.xR == g.cx + 8 + (8 - q0) && s.dxL == qT - q0 && s.dxR == -(qT - q0) &&
                    s.w0 == g.w(q0) && s.w1 == g.w(qT) && s.h0 == g.h(q0) && s.h1 == g.h(qT),
                    "height $h, band $i: xL ${s.xL} xR ${s.xR} (its centre ${g.cx}) dxL ${s.dxL} dxR ${s.dxR} over poses $q0..$qT — not 8 − q px a side behind the plane at pose q")
            }
            if (bar) assertTrue(tracks[0].backdrop is Motion.Backdrop.New, "the pass-through first beside the card's bar")
        }
        val set = MusicMotion.DepthSet(ScopeRehearsal.strip(352), kicks)
        for (b in listOf(null, card)) {
            var place = 0L
            val spec = MusicMotion.wipeLanes(0, lane(1_000), b, bars = set) { place }
            val counts = listOf(0L, 5_000L, 20_000L).map { at -> place = at
                WindowLanes.area(spec, region.first, 8, fx, at, stepMs, first = false).let { (p, blob) -> Triple(p.program.tracks.size, p.program.T, blob.size) } }
            println("MusicDepthTest: beside the Wipe${if (b != null) " and the card's bar" else ""}: stretches (tracks, T, area B) $counts")
            assertEquals(listOf(if (b != null) 6 else 5), counts.map { it.first }.distinct(), "beside the Wipe: the program's tracks")
        }
    }

    /** Rulings 1, 4 and 5: each band's ONE table lands every step on its group's pose ([GroupPose.pose]) exactly — the band's
     *  width, height and level and each lens's offset behind the plane — over stretches that rise, fall, sit still and cross
     *  hits. The engine's eased value is v0 + ((D·E[j] + 2048) >> 12) (`FIRMWARE.md` §5.4). */
    @Test
    fun eachTableLandsEveryStepOnItsGroupsPose() {
        val bad = ArrayList<String>()
        for (set in listOf(MusicMotion.DepthSet(ScopeRehearsal.strip(352), varied), MusicMotion.DepthSet(ScopeRehearsal.strip(480), kicks)))
            for (h0 in listOf(0L, 1_234L, 30_000L, 61_500L, 99_000L)) for (steps in listOf(1, 7, 255)) {
                val qs = set.poses(h0, steps, stepMs)
                for ((i, q) in qs.withIndex()) {
                    for (j in 0 until steps) if (q[j] != GroupPose.pose(set.data, i, h0 + Math.round(j * stepMs))) bad += "band $i from $h0 ms: step ${j + 1} is not its group's pose"
                    val seg = MusicMotion.poseSeg(q) { 0 }
                    val e = (seg.ease as Motion.Ease.Table).e
                    assertTrue(2 * kotlin.math.abs(seg.qT - seg.q0) >= PulseViz.POSES, "the j = 0 pose is the far end")
                    val m = set.geo.bands[i]
                    val fields = listOf<Pair<String, (Int) -> Int>>("width" to m::w, "height" to m::h, "level" to m::level, "left offset" to { p -> -(8 - p) }, "right offset" to { p -> 8 - p })
                    for ((name, f) in fields) for (j in 0 until steps) {
                        val v = f(seg.q0) + (((f(seg.qT) - f(seg.q0)) * e[j] + 2048) shr 12)
                        if (v != f(q[j])) { bad += "${set.strip} band $i from $h0 ms, $steps steps: the $name at step ${j + 1} is $v, not ${f(q[j])} (pose ${q[j]})"; break }
                    }
                }
            }
        assertEquals(emptyList(), bad.take(12))
    }

    /** Ruling 1 (each band its own group's): a song whose bass alone moves leaves the mids' and the highs' bands at rest at every
     *  step (their tables flat at the rest), and the highs alone the bass's and the mids'; on the kicks every band moves. */
    @Test
    fun eachBandMovesOnItsOwnGroupAlone() {
        val scenes = BarsRehearsal.scenes().associateBy { it.name }
        for ((name, moving) in listOf("depth-bass" to setOf(0), "depth-highs" to setOf(2), "depth-kicks120" to setOf(0, 1, 2))) {
            val set = MusicMotion.DepthSet(ScopeRehearsal.strip(352), scenes.getValue(name).data)
            val qs = set.poses(0L, Motion.MAX_STEPS, stepMs)
            val moved = qs.indices.filter { i -> qs[i].distinct().size > 1 }.toSet()
            println("MusicDepthTest: $name: the poses each band takes over a stretch ${qs.map { q -> q.distinct().sorted() }}")
            assertEquals(moving, moved, "$name: the bands that move")
            for (i in qs.indices - moving) assertEquals(listOf(0), qs[i].distinct(), "$name: band $i stays at rest")
        }
    }

    /** Ruling 8: ONE picture across the ladder. The phone's frames ([DepthViz.paint], what the window draws wherever the glasses
     *  do not play it) are the lanes' truth paint ([DepthViz.paintDepth] over the set's geometry) at every place, the rect the
     *  same box; at rest three bands at level 4, the peak at 12. `DAMAGE_DEPTH_LOOK=DIR` then writes the scenes' strips at 1×. */
    @Test
    fun onePictureAcrossTheLadder() {
        val bad = ArrayList<String>()
        for (h in listOf(480, 416, 352, 288)) {
            val strip = ScopeRehearsal.strip(h)
            val set = MusicMotion.DepthSet(strip, kicks)
            for (p in (0L..6_000L step 37)) {
                val phone = Gray8(640, 480); val glass = Gray8(640, 480)
                val box = DepthViz.paint(phone, strip, kicks, p)
                DepthViz.paintDepth(glass, set.geo, kicks, p)
                if (box != set.geo.box) bad += "height $h at $p ms: the phone's rect $box is not the set's box ${set.geo.box}"
                if (!phone.pix.contentEquals(glass.pix)) bad += "height $h at $p ms: the phone's frame is not the lanes' truth paint"
                val lit = (strip.y until strip.bottom).flatMap { y -> (strip.x until strip.right).map { x -> x to y } }.filter { (x, y) -> Pack.level(glass[x, y]) != 0 }
                if (lit.any { (x, y) -> set.geo.box.let { b -> x < b.x || x >= b.right || y < b.y || y >= b.bottom } }) bad += "height $h at $p ms: ink outside the box ${set.geo.box}"
            }
            val rest = Gray8(640, 480)
            DepthViz.paint(rest, strip, null, 0)
            val m = DepthViz.Geo(strip)
            for ((i, g) in m.bands.withIndex()) {
                val band = g.band(0)
                if (Pack.level(rest[band.x, band.y]) != 4) bad += "height $h at rest: band $i at ${Pack.level(rest[band.x, band.y])}"
                if (g.level(PulseViz.POSES) != 12) bad += "height $h: band $i's peak at ${g.level(PulseViz.POSES)}"
            }
            if (m.cells.map { it.w } != listOf(204, 200, 204) || m.cells.first().x != strip.x || m.cells.last().right != strip.right)
                bad += "height $h: the thirds ${m.cells} do not tile the strip as the bars' three cells do"
        }
        assertEquals(emptyList(), bad.take(12))
        System.getenv("DAMAGE_DEPTH_LOOK")?.let { look(java.nio.file.Path.of(it)) }
    }

    /** Ruling 4 (D248): each band rests [MusicMotion.PULSE_REST_BACK] = 8 px a side behind its chain's plane and comes one px a
     *  side nearer a pose, its peak AT the plane — never nearer; at the four heights and VizTest's 608-wide strips the swept
     *  columns of every pose stay inside the band's own third on both lenses (each track's areas are its third at the plane's
     *  disparity). Printed for the report: the sizes and the room at rest and at the peak. */
    @Test
    fun eachBandsDepthStaysInsideItsThirdAtEveryHeight() {
        val bad = ArrayList<String>()
        val strips = listOf(480, 416, 352, 288).map { "height $it" to ScopeRehearsal.strip(it) } + listOf("608x56" to Rect(16, 120, 608, 56), "608x96" to Rect(16, 384, 608, 96))
        for ((name, strip) in strips) {
            val m = DepthViz.Geo(strip)
            for ((i, g) in m.bands.withIndex()) {
                val c = m.cells[i]
                if (i == 1) println("MusicDepthTest: $name, the middle third $c: width ${g.wRest}..${g.w(PulseViz.POSES)} px (+${g.aW} a pose), " +
                    "height ${g.hRest}..${g.h(PulseViz.POSES)} rows (+${g.aH} a pose); room at the peak ${g.band(PulseViz.POSES).x - c.x} px a side, " +
                    "at rest moved 8: ${g.band(0, -8).x - c.x} px on the side it moves to")
                for (q in 0..PulseViz.POSES) for ((lens, dx) in listOf("L" to -(8 - q), "R" to 8 - q)) {
                    val r = g.band(q, dx)
                    if (r.x < c.x || r.right > c.right || r.y < c.y || r.bottom > c.bottom) bad += "$name, band $i, pose $q, $lens: $r is outside its third $c"
                }
            }
        }
        assertEquals(emptyList(), bad.take(12))
    }

    /** Ruling 9 (the class of every stated promise about a visualizer's picture): at every height and VizTest's strips, with the
     *  three bands at every pose together (the most ink is all three at the peak): the ink at most [DepthViz.inkBudget] over the
     *  strip and some at rest; nothing lit outside the strip nor the box the paint returns; each band inside the strip's rows,
     *  at 4..12; a higher pose never smaller nor dimmer. Printed: the ink at rest and at the peak. */
    @Test
    fun everyPromiseOfThePictureHoldsAtEveryPose() {
        val bad = ArrayList<String>()
        val strips = listOf(480, 416, 352, 288).map { "Music Mode at $it" to ScopeRehearsal.strip(it) } +
            listOf(Rect(16, 0, 608, 48), Rect(16, 120, 608, 56), Rect(32, 240, 576, 72), Rect(16, 384, 608, 96), Rect(0, 0, Viz.MIN_W, Viz.MIN_H))
                .map { "VizTest's ${it.w}x${it.h}" to it }
        for ((name, strip) in strips) {
            val m = DepthViz.Geo(strip)
            val inks = (0..PulseViz.POSES).map { q ->
                val g = Gray8(640, 480)
                DepthViz.paintPoses(g, m, IntArray(3) { q })
                val lit = (0 until 480).flatMap { y -> (0 until 640).filter { x -> Pack.level(g[x, y]) != 0 }.map { x -> x to y } }
                lit.firstOrNull { (x, y) -> x < strip.x || x >= strip.right || y < strip.y || y >= strip.bottom }?.let { bad += "$name, pose $q: ($it) lit outside the strip" }
                lit.firstOrNull { (x, y) -> m.box.let { b -> x < b.x || x >= b.right || y < b.y || y >= b.bottom } }?.let { bad += "$name, pose $q: ($it) lit outside the box ${m.box}" }
                for ((i, b) in m.bands.withIndex()) {
                    val band = b.band(q)
                    if (band.y < strip.y || band.bottom > strip.bottom) bad += "$name, band $i, pose $q: $band leaves the strip's rows"
                    if (Pack.level(g[band.x, band.y]) != b.level(q) || b.level(q) !in 4..12) bad += "$name, band $i, pose $q: at ${Pack.level(g[band.x, band.y])}, the pose's level ${b.level(q)}"
                    if (q > 0 && (b.w(q) < b.w(q - 1) || b.h(q) < b.h(q - 1) || b.level(q) < b.level(q - 1))) bad += "$name, band $i, pose $q: smaller or dimmer than pose ${q - 1}"
                }
                lit.size.toDouble() / (strip.w * strip.h)
            }
            println("MusicDepthTest: $name, the strip $strip: ink at rest ${"%.3f".format(inks[0])}, at the peak ${"%.3f".format(inks.last())} (the most: ${"%.3f".format(inks.max())}) of ${DepthViz.inkBudget}; the peak bands ${m.bands.map { "${it.w(PulseViz.POSES)}x${it.h(PulseViz.POSES)}" }}")
            if (inks.max() > DepthViz.inkBudget) bad += "$name: Depth spectrum spends ${"%.3f".format(inks.max())} ink, over its promised ${DepthViz.inkBudget}"
            if (inks[0] <= 0.0) bad += "$name: nothing lit at rest"
        }
        assertEquals(emptyList(), bad.take(12))
    }

    /** Ruling 6: what swells on a hit swells at most three times a second — on the rehearsal's songs (kicks at 120 and 175 a
     *  minute, hats on every eighth) and the made-up hashed song, the hits each band's steps swell on (a step whose group's last
     *  hit began within the step before it) are never nearer than 333 ms, read at the hits' own times (a step quantizes them by up
     *  to 33 ms); the loudness part follows the signal as the bars' does (the proposal's item 4). Printed: the hits a second. */
    @Test
    fun noBandSwellsMoreThanThreeTimesASecond() {
        val songs = BarsRehearsal.scenes().filter { it.depth }.distinctBy { it.data to it.fromMs }.map { it.name to it.data } + listOf("hashed" to varied)
        val bad = ArrayList<String>(); val said = ArrayList<String>()
        for ((name, d) in songs) for (i in GroupPose.GROUPS.indices) {
            val hits = (0 until (20_000 / stepMs).toInt()).map { j -> Math.round(j * stepMs) }
                .mapNotNull { p -> GroupPose.sinceHit(d, i, p).takeIf { it in 0 until Math.ceil(stepMs).toLong() }?.let { p - it } }.distinct()
            hits.zipWithNext().firstOrNull { (a, b) -> b - a < 333 }?.let { bad += "$name, band $i: swells on hits at $it ms" }
            said += "$name/$i ${"%.2f".format(hits.size / 20.0)}"
        }
        println("MusicDepthTest: swells on hits a second over 20 s: ${said.joinToString()}")
        assertEquals(emptyList(), bad.take(12))
    }

    /** Ruling 13: the rehearsal song's nine lines at the face's sizes beside Depth spectrum, with and without the card's bar —
     *  each decided once a line ([MusicMotion.chooseSet]: the answer at the line's start holds to its end). Printed for the
     *  report: each line's record and its set, and the stretch at its start. */
    @Test
    fun theFaceSizedLinesBesideDepthSpectrumAreDecidedOnceALine() {
        val face = MusicBarsTest().faceLike
        val set = MusicMotion.DepthSet(ScopeRehearsal.strip(352), kicks)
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
            println("MusicDepthTest: beside Depth spectrum${if (bar != null) " and the card's bar" else ""}, the face-sized lines: ${said.joinToString()}")
            assertEquals(emptyList(), moved)
        }
    }

    /** The look at true 1× for the tuning (`DAMAGE_DEPTH_LOOK=DIR`): each Depth spectrum scene played on the model as
     *  `MusicBarsTest` plays it, every third step and each stretch's last, the left lens above the right, the levels as the
     *  panel's green — `DIR/depth-SCENE.png`. */
    private fun look(dir: java.nio.file.Path) {
        java.nio.file.Files.createDirectories(dir)
        val face = MusicBarsTest().faceLike
        for (sc in BarsRehearsal.scenes().filter { it.depth }) {
            val r = BarsRehearsal.play(sc, line = if (sc.wipe) face else null)
            val crop = r.crop
            val frames = r.frames.take(60)
            val cols = 2; val rowsN = (frames.size + cols - 1) / cols
            val cw = crop.w + 8; val ch = 2 * crop.h + 10
            val img = java.awt.image.BufferedImage(cols * cw + 8, rowsN * ch + 8, java.awt.image.BufferedImage.TYPE_INT_RGB)
            for (y in 0 until img.height) for (x in 0 until img.width) img.setRGB(x, y, 0x202040)
            val stride = (640 + 1) / 2
            for ((k, f) in frames.withIndex()) for ((lens, panel) in listOf(f.l, f.r).withIndex()) for (y in 0 until crop.h) for (x in 0 until crop.w) {
                val px = crop.x + x; val py = crop.y + y
                val b = panel[py * stride + (px shr 1)].toInt() and 0xFF
                val lv = if (px and 1 == 0) b shr 4 else b and 0x0F
                img.setRGB(8 + (k % cols) * cw + x, 8 + (k / cols) * ch + lens * (crop.h + 2) + y, (lv * 17) shl 8)
            }
            val f = dir.resolve("depth-${sc.name.removePrefix("depth-")}.png")
            javax.imageio.ImageIO.write(img, "png", f.toFile())
            println("MusicDepthTest: the look at 1x: $f (${frames.size} of ${r.frames.size} frames, ${r.checked} steps checked, ${r.failures.size} failure(s))")
        }
    }
}
