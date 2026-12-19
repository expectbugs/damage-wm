package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.gfx.Pack
import wm.damage.core.windows.music.BarsRehearsal
import wm.damage.core.windows.music.BarsViz
import wm.damage.core.windows.music.DepthViz
import wm.damage.core.windows.music.GroupPose
import wm.damage.core.windows.music.MusicMotion
import wm.damage.core.windows.music.PulseViz
import wm.damage.core.windows.music.ScopeRehearsal
import wm.damage.core.windows.music.ScopeViz
import wm.damage.core.windows.music.Viz
import wm.damage.core.windows.music.VizData
import wm.damage.core.windows.music.VizRenderer

/**
 * The Music visualizer renderers (`Viz.kt`, MUSIC.md §3.8/§8.3/§12).
 *
 * These are pure pixel functions, so everything the hardware cares about can be
 * proved offline: the strip stays inside the rect the window lent it, the rect
 * it reports back is one the firmware would accept (an unaligned or oversized
 * mode-3 box is refused in silence and the previous frame stays up), the same
 * inputs give the same bytes — which is what lets a repaint after a window
 * switch match a continuous run — and the ink each renderer promises is the ink
 * it actually spends.
 */
class VizTest {

    // ------------------------------------------------------------------ fixtures

    /** The four shell heights' strips (MUSIC.md §8.3: 608 x 48…96, 576 wide at
     *  the narrow end) plus the smallest strip the module accepts. */
    private val strips = listOf(
        Rect(16, 0, 608, 48),      // 288
        Rect(16, 120, 608, 56),    // 352
        Rect(32, 240, 576, 72),    // 416
        Rect(16, 384, 608, 96),    // 480
        Rect(0, 0, Viz.MIN_W, Viz.MIN_H),
        Rect(18, 101, 602, 50),    // deliberately off-grid: the module snaps inward
    )

    /** Pack 0–15 levels into the frame-major nibble table VizData carries. */
    private fun nibbles(v: IntArray): ByteArray {
        val out = ByteArray((v.size + 1) / 2)
        for (i in v.indices) {
            val n = v[i].coerceIn(0, 15)
            out[i shr 1] = if (i and 1 == 0) (n shl 4).toByte()
            else (out[i shr 1].toInt() or n).toByte()
        }
        return out
    }

    /**
     * A synthetic track: [seconds] of [bands] bands at [fps], an RMS slot every
     * 20 ms and a beat every 500 ms. `loud = true` pins every level at 15, which
     * is the worst case the ink budgets have to survive; `loud = false` walks a
     * repeating ramp so neighbouring bands and frames differ.
     */
    private fun synth(fps: Int = 20, bands: Int = 24, seconds: Int = 5, loud: Boolean = false): VizData {
        val frames = fps * seconds
        val f = IntArray(frames * bands) { i ->
            if (loud) 15 else ((i / bands) * 5 + (i % bands) * 3) % 16
        }
        val slots = seconds * 50
        val rms = IntArray(slots) { if (loud) 15 else (it * 7) % 16 }
        val beats = IntArray(seconds * 2) { it * 500 }
        return VizData(fps, bands, frames, nibbles(f), slots, nibbles(rms), beats)
    }

    /** One band, one spike at frame 10, silence either side — for the gravity model. */
    private fun spike(): VizData {
        val frames = 100
        val f = IntArray(frames) { if (it == 10) 15 else 0 }
        return VizData(20, 1, frames, nibbles(f), 0, ByteArray(0), IntArray(0))
    }

    private fun paintAlone(v: VizRenderer, r: Rect, d: VizData?, ms: Long): Gray8 {
        val g = Gray8(r.w, r.h)
        v.paint(g, Rect(0, 0, r.w, r.h), d, ms)
        return g
    }

    // ------------------------------------------------------------------ the contract

    @Test
    fun everyRendererPaintsInsideItsRectOnly() {
        val d = synth()
        for (v in Viz.ALL) for (r in strips) {
            val g = Gray8(640, 480)
            g.clear(200)                                  // a sentinel the renderer must not touch
            v.paint(g, r, d, 2345L)
            for (y in 0 until g.h) for (x in 0 until g.w) {
                if (x >= r.x && x < r.right && y >= r.y && y < r.bottom) continue
                assertEquals(200, g[x, y], "${v.name} painted outside $r at ($x,$y)")
            }
        }
    }

    @Test
    fun everyRendererReturnsOneAlignedRectInsideItsStrip() {
        val d = synth()
        for (v in Viz.ALL) for (r in strips) for (ms in listOf(0L, 137L, 2500L, 4990L)) {
            val g = Gray8(640, 480)
            val got = v.paint(g, r, d, ms)
            assertTrue(r.contains(got), "${v.name} at $r reported $got, which is not inside the strip")
            assertEquals(emptyList(), Geometry.checkRect(got, "${v.name} damage"),
                "${v.name} reported a box the firmware would refuse without a word")
        }
    }

    @Test
    fun theReportedRectHoldsEveryPixelTheRendererCanLight() {
        // The rect is the shell's ONE mode-3 delta box for the surface. If a
        // frame lit anything outside it, that pixel would never be pushed and
        // the strip would carry a stale mark for as long as the surface is up.
        val d = synth()
        for (v in Viz.ALL) for (r in strips) {
            val g = Gray8(640, 480)
            var reported: Rect? = null
            for (ms in 0L..5000L step 97L) {
                val got = v.paint(g, r, d, ms)
                if (reported == null) reported = got
                assertEquals(reported, got, "${v.name} moved its damage box between frames")
                for (y in r.y until r.bottom) for (x in r.x until r.right) {
                    if (g[x, y] == Level.BG) continue
                    assertTrue(x >= got.x && x < got.right && y >= got.y && y < got.bottom,
                        "${v.name} lit ($x,$y) outside the $got it reported")
                }
            }
        }
    }

    @Test
    fun everyRendererIsDeterministic() {
        val d = synth()
        for (v in Viz.ALL) for (r in strips) {
            val a = Gray8(640, 480)
            val b = Gray8(640, 480)
            b.clear(200)                                  // different prior content
            v.paint(a, r, d, 1234L)
            v.paint(b, r, d, 1234L)
            assertTrue(a.regionEquals(b, r),
                "${v.name} at $r depends on what was under it — the clear is not doing its job")
            val c = Gray8(640, 480)
            v.paint(c, r, d, 1234L)
            assertTrue(a.pix.contentEquals(c.pix), "${v.name} at $r is not byte-for-byte repeatable")
        }
    }

    @Test
    fun inkStaysUnderBudget() {
        val loud = synth(loud = true)
        // every (visualizer, strip) is looked at and every miss said, not the first alone (MUS-V1cG, review b 2)
        val bad = ArrayList<String>()
        for (v in Viz.ALL) for (r in strips) {
            var worst = 0.0
            for (ms in 0L..4990L step 43L) {
                val ink = Pack.inkFraction(paintAlone(v, r, loud, ms))
                if (ink > worst) worst = ink
            }
            println("VizTest: ${v.name} at ${r.w}x${r.h}: the most ink ${"%.3f".format(worst)} for a full-scale signal, of ${v.inkBudget}")
            if (worst > v.inkBudget)
                bad += "${v.name} spends ${"%.3f".format(worst)} ink at ${r.w}x${r.h}, over its promised ${v.inkBudget}"
            // the floor where a picture can grow: at the least strip (48x16) Depth spectrum's thirds are 16 px and its bands keep
            // their resting size at every pose (three 4x2 dashes, 0.031), so there only the ceiling above is held
            if (worst <= 0.05 && !(v === DepthViz && r.w < 3 * (2 * MusicMotion.PULSE_REST_BACK + 2 * Geometry.X_STEP)))
                bad += "${v.name} at ${r.w}x${r.h} drew almost nothing for a full-scale signal " +
                    "(${"%.3f".format(worst)}) — the budget is not being tested"
        }
        assertTrue(bad.isEmpty(), "${bad.size} visualizer strip(s) off their ink promise: " + bad.joinToString("; "))
    }

    @Test
    fun nullAndShortDataPaintTheRestingForm() {
        // A track with one frame and one RMS slot, and an empty beat list: the
        // shapes every renderer has to survive while the blob is still arriving.
        val short = VizData(20, 24, 1, nibbles(IntArray(24) { 9 }), 1, nibbles(intArrayOf(9)), IntArray(0))
        val empty = VizData(20, 24, 0, ByteArray(0), 0, ByteArray(0), IntArray(0))
        for (v in Viz.ALL) for (r in strips) for (d in listOf(null, short, empty)) {
            for (ms in listOf(0L, 20L, 100_000L)) {
                val g = paintAlone(v, r, d, ms)
                val ink = Pack.inkFraction(g)
                assertTrue(ink > 0.0,
                    "${v.name} went dark for ${if (d == null) "null" else "short"} data — the " +
                        "resting form is what says the strip is alive and empty")
                assertTrue(ink <= v.inkBudget, "${v.name} resting form is over budget")
            }
        }
    }

    @Test
    fun aFrameTableShorterThanItsHeaderClaimsDoesNotEndThePaint() {
        // A truncated blob is a real arrival state, and the contract is that it
        // paints what it holds rather than stopping the frame.
        val lying = VizData(20, 24, 500, ByteArray(40), 250, ByteArray(4), IntArray(0))
        for (v in Viz.ALL) {
            val ink = Pack.inkFraction(paintAlone(v, Rect(16, 0, 608, 48), lying, 3000L))
            assertTrue(ink > 0.0 && ink <= v.inkBudget, "${v.name} on a truncated blob: ink $ink")
        }
    }

    @Test
    fun beforeTheTrackStartsNothingIsInvented() {
        // A negative position happens (a seek that lands before zero, a lyric
        // offset applied to the first bar). Every renderer must draw exactly the
        // resting form there — not frame 0 smeared backwards, which is what the
        // clamping accessors on VizData would give.
        val d = synth()
        for (v in Viz.ALL) for (r in strips) {
            val withData = paintAlone(v, r, d, -500L)
            val withNone = paintAlone(v, r, null, -500L)
            assertTrue(withData.pix.contentEquals(withNone.pix),
                "${v.name} at $r drew something before the track started")
        }
    }

    @Test
    fun scopePutsTheNewestColumnAtTheRightEdge() {
        assertEquals(3040L, (608 / ScopeViz.COL_PITCH) * ScopeViz.MS_PER_COL,
            "a 608 px strip should hold ~3 s of envelope; changing the pitch changes the span")

        // Silence everywhere except the 40 ms that end at posMs.
        val slots = 250
        val rms = IntArray(slots) { if (it == 149 || it == 150) 15 else 0 }
        val d = VizData(20, 24, 0, ByteArray(0), slots, nibbles(rms), IntArray(0))
        val r = Rect(16, 0, 608, 48)
        val g = paintAlone(ScopeViz, r, d, 3000L)

        var minX = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        for (y in 0 until g.h) for (x in 0 until g.w) {
            if (g[x, y] < Level.MID) continue             // the FAINT zero line is not the wave
            if (x < minX) minX = x
            if (x > maxX) maxX = x
        }
        assertEquals(r.w - ScopeViz.COL_W, minX, "the lit column does not start one column in from the right")
        assertEquals(r.w - 1, maxX, "the newest column is not flush against the right edge")

        // ...and the same burst two seconds in the past is nowhere near the edge.
        val older = paintAlone(ScopeViz, r, d, 5000L)
        for (y in 0 until older.h) for (x in r.w - ScopeViz.COL_W until r.w)
            assertTrue(older[x, y] < Level.MID, "a two-second-old burst is still at the right edge")
    }

    @Test
    fun barsFallUnderGravityAndTheCapHoldsLonger() {
        val d = spike()
        val r = Rect(16, 0, 608, 48)
        val onBeat = Pack.inkFraction(paintAlone(BarsViz, r, d, 500L))    // frame 10
        val soonAfter = Pack.inkFraction(paintAlone(BarsViz, r, d, 600L)) // frame 12
        val longAfter = Pack.inkFraction(paintAlone(BarsViz, r, d, 1500L))// frame 30
        val floorOnly = Pack.inkFraction(paintAlone(BarsViz, r, null, 500L))
        assertTrue(onBeat > soonAfter, "the bar did not fall (ink $onBeat -> $soonAfter)")
        assertTrue(soonAfter > longAfter, "the bar did not keep falling (ink $soonAfter -> $longAfter)")
        assertTrue(longAfter > floorOnly,
            "the peak cap should still be up a second later — it falls at 5 levels/s, not 32")
    }

    @Test
    fun aStripTooSmallOrOffTheSurfaceIsRefusedLoudly() {
        val g = Gray8(640, 480)
        val d = synth()
        for (v in Viz.ALL) {
            assertFailsWith<LintError>("${v.name} accepted a strip narrower than it can draw") {
                v.paint(g, Rect(0, 0, Viz.MIN_W - 4, 48), d, 0L)
            }
            assertFailsWith<LintError>("${v.name} accepted a strip shorter than it can draw") {
                v.paint(g, Rect(0, 0, 608, Viz.MIN_H - 2), d, 0L)
            }
            assertFailsWith<LintError>("${v.name} accepted a strip hanging off the surface") {
                v.paint(g, Rect(100, 440, 608, 48), d, 0L)
            }
            assertFailsWith<LintError>("${v.name} accepted a strip with no extent") {
                v.paint(g, Rect(0, 0, 0, 0), d, 0L)
            }
        }
    }

    @Test
    fun theSettingsRowMapsOntoTheRenderers() {
        assertEquals(listOf("Off", "Bars", "Mirror bars", "Scope", "Pulse", "Meter", "Depth spectrum", "Rain in tempo", "Speaker ring"), Viz.NAMES)
        for (v in Viz.ALL) {
            assertEquals(v, Viz.byName(v.name))
            assertEquals(v, Viz.byName(v.name.lowercase()), "settings strings round-trip case-insensitively")
            assertEquals(v, Viz.byName(" ${v.name} "))
        }
        assertNull(Viz.byName("Off"), "Off is the absence of a renderer, not one of them")
        assertNull(Viz.byName("Spectrogram"), "an unknown name from a newer build is not a renderer")
    }

    /** The glasses' strip sets: every word of [MusicMotion.STRIP_WORDS] makes its set over data that holds both the band frames
     *  and the RMS envelope, and no other word of the row makes one (the window's truth and its set read the same words). */
    @Test
    fun theStripWordsAreTheWordsThatMakeASet() {
        val both = VizData(20, 24, 4, ByteArray(48), 8, ByteArray(4), IntArray(0))
        val strip = Rect(16, 280, 608, 48)
        for (w in Viz.NAMES)
            assertEquals(w in MusicMotion.STRIP_WORDS, MusicMotion.stripSet(w, strip, both, false, false) != null, "the word \"$w\"")
        assertTrue(MusicMotion.STRIP_WORDS.all { it in Viz.NAMES }, "a strip word is a word of the row: ${MusicMotion.STRIP_WORDS}")
        val noBands = VizData(20, 0, 0, ByteArray(0), 8, ByteArray(4), IntArray(0))
        assertNull(MusicMotion.stripSet("Bars", strip, noBands, false, false), "the bars without band frames are not a set")
    }

    // ---------------------------------------------------------------- the band groups' pose (made-up band frames, 20 fps)

    /** Frames where each group's bands sit at [floor] and rise to [lv] on the frames of [hits] (that group alone). */
    private fun groupFrames(group: Int, hits: Set<Int>, lv: Int = 12, floor: Int = 2, frames: Int = 200): VizData =
        BarsRehearsal.bands(frames) { fr, b -> if (b !in GroupPose.GROUPS[group]) 0 else if (fr in hits) lv else floor }

    @Test
    fun aGroupsPoseReadsItsOwnBandsAlone() {
        for (g in GroupPose.GROUPS.indices) {
            val d = groupFrames(g, setOf(40))
            for (o in GroupPose.GROUPS.indices) {
                val at = GroupPose.pose(d, o, 2_000)
                if (o == g) assertEquals(GroupPose.POSES, at, "group $g at its own hit is at the peak")
                else assertEquals(0, at, "group $o reads none of group $g's bands")
            }
        }
        assertEquals(listOf(0..7, 8..15, 16..23), GroupPose.GROUPS, "bass, mids, highs: eight bands each of the 24")
        assertEquals(0, GroupPose.pose(null, GroupPose.BASS, 0))
    }

    @Test
    fun aHitIsARiseOfFourLevelsAndHitsAreNeverNearerThanTheGap() {
        val bass = GroupPose.BASS
        // rises at 20, 23 (150 ms after it: no hit) and 40; at 33 a rise of 3 levels (none)
        val d = BarsRehearsal.bands(100) { fr, b -> if (b !in GroupPose.GROUPS[bass]) 0 else when (fr) { 20, 23, 40 -> 10; 33 -> 5; else -> 2 } }
        assertEquals(listOf(20, 40), (0 until 100).filter { GroupPose.hitAt(d, bass, it) }, "a rise of 4 levels clear of the one before by 350 ms")
        // a kick every 6 frames (300 ms) then every 7 (350 ms): no two hits nearer than 350 ms
        val kicks = (0 until 30).map { 10 + 6 * it }.toSet() + (0 until 30).map { 200 + 7 * it }.toSet()
        val k = groupFrames(bass, kicks, frames = 420)
        val hits = (0 until 420).filter { GroupPose.hitAt(k, bass, it) }
        assertTrue(hits.zipWithNext().all { (a, b) -> (b - a) * 50 >= GroupPose.HIT_GAP_MS }, "hits $hits")
        assertEquals((1 until 30).map { 200 + 7 * it }, hits.filter { it > 200 }, "every kick 350 ms clear of the one before is a hit")
    }

    @Test
    fun aHitDecaysOverItsTimeAndTheLoudnessFallsWithTheBarsGravity() {
        val bass = GroupPose.BASS
        val d = groupFrames(bass, setOf(40), lv = 15, floor = 0)
        assertEquals(GroupPose.POSES, GroupPose.pose(d, bass, 2_000), "the hit at full scale: the peak")
        assertEquals(0L, GroupPose.sinceHit(d, bass, 2_000))
        assertEquals(125L, GroupPose.sinceHit(d, bass, 2_125))
        assertEquals(-1L, GroupPose.sinceHit(d, bass, 2_300), "past its decay a hit adds nothing")
        // the loudness part alone at 300 ms: the greatest of the frames in Pulse's hold (two frames back), 15 levels less 4
        // frames at 1.6 levels a frame (32 a second)
        val hold = (PulseViz.HOLD_MS * 20 / 1000).toInt()
        val loud = (15 - (6 - hold) * BarsViz.FALL_PER_S / 20) / 15.0
        assertEquals(Math.round(GroupPose.POSES * GroupPose.LOUD_W * loud / GroupPose.PEAK_SUM).toInt(), GroupPose.pose(d, bass, 2_300))
        // halfway through the decay, the hit part is half (the loudness the hit's own frame's, still in the hold)
        val half = (15 - maxOf(0, 2 - hold) * BarsViz.FALL_PER_S / 20) / 15.0
        assertEquals(Math.round(GroupPose.POSES * (GroupPose.LOUD_W * half + GroupPose.HIT_W * 0.5) / GroupPose.PEAK_SUM).toInt(), GroupPose.pose(d, bass, 2_125))
        assertEquals(0, GroupPose.pose(groupFrames(bass, emptySet(), floor = 0), bass, 2_000), "silence is the rest")
    }

    /** The hold: a held loud bass whose loudest band wobbles by one level across a pose's edge (11|12, where the loudness part
     *  puts poses 3 and 4) keeps its pose, because the loudness part is the greatest gravity over the frames of Pulse's
     *  [PulseViz.HOLD_MS]. Read where the glasses read it — at every step's place of 255-step stretches (P 34) from 2 s to 92 s,
     *  through the two sets that draw the bass group's pose (Depth spectrum's bass band and the speaker ring): a level stepping
     *  11, 12, 11, … frame to frame changes no pose; [BarsRehearsal.wobble]'s hashed ±1 at most 3 times a second (measured,
     *  PC rig, the test prints it: with the hold 0 and 2.43 a second; without it 19.99 and 10.04). */
    @Test
    fun aHeldBassThatWobblesALevelOnAPoseEdgeKeepsItsPose() {
        val stepMs = 34 * 1000.0 / 1024
        val strip = ScopeRehearsal.strip(352)
        val alternate = BarsRehearsal.bands(2_000) { fr, b -> if (b < 8) 11 + fr % 2 else 0 }
        val bad = ArrayList<String>()
        for ((name, d, most) in listOf(Triple("a level stepping 11, 12, 11, …", alternate, 0.0), Triple("the hashed wobble", BarsRehearsal.wobble(2_000), 3.0))) {
            val depth = MusicMotion.DepthSet(strip, d); val ring = MusicMotion.RingSet(strip, d)
            for ((set, poses) in listOf<Pair<String, (Long) -> IntArray>>("Depth spectrum's bass band" to { h0 -> depth.poses(h0, 255, stepMs)[GroupPose.BASS] },
                    "the speaker ring" to { h0 -> ring.poses(h0, 255, stepMs) })) {
                val q = ArrayList<Int>()
                var h0 = 2_000L
                while (h0 < 92_000L) { q += poses(h0).toList(); h0 += Math.round(255 * stepMs) }
                val rate = q.zipWithNext().count { (a, b) -> a != b } / ((h0 - 2_000L) / 1000.0)
                println("VizTest: $name under $set: ${"%.2f".format(rate)} pose changes a second (poses ${q.toSet().sorted()})")
                if (rate > most) bad += "$name under $set: ${"%.2f".format(rate)} pose changes a second, more than $most"
            }
        }
        assertEquals(emptyList(), bad)
    }
}
