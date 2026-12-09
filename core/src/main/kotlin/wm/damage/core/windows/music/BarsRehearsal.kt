package wm.damage.core.windows.music

import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.gfx.Pack

/**
 * Music's motion update, stage MUS-V1a (D204): Bars and Mirror bars played on the simulator's model of a C3 build at 1×, for
 * the lead's look before the glasses (`desktop --motion-check`, `music-bars-*` and `music-mirror-*`) and for `MusicBarsTest`.
 * Context for the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device, and the band frames
 * are made up ([scenes]: never a file of his).
 *
 * The chain as the lane sends it ([ScopeRehearsal.chain]): each stretch planned by the product's own builder —
 * [MusicMotion.barsLanes], or beside the Wipe [MusicMotion.wipeLanes] with the bars in its set — and laid out by
 * [wm.damage.core.shell.WindowLanes.area]. **Checks**, each a failure: every step on both lenses shows the strip exactly as
 * the window paints its truth ([MusicMotion.paintBars]) at the song's place within one band frame, panned by the disparity;
 * the card's bar within 2 px ([ScopeRehearsal.barMiss]); beside the Wipe, the line as [WipeRehearsal.miss] reads it; every
 * stretch drew all its steps.
 */
object BarsRehearsal {
    /** [bar]: the card's bar beside the strip; [wipe]: the lyric line beside it (the scene's line, or [LINE]). */
    class Scene(val name: String, val data: VizData, val fromMs: Long, val height: Int, val bar: Boolean = false,
                val mirror: Boolean = false, val wipe: Boolean = false)
    class Result(val scene: Scene, val strip: Rect, val n: Int, val steps: Int, val frames: List<ScopeRehearsal.Frame>, val checked: Int,
                 /** Each area write: (stretch, raw mode-19 bytes, deflated mode-25 bytes). */
                 val writes: List<Triple<Int, Int, Int>>, val notes: List<String>, val failures: List<String>, val box: Rect) {
        /** Both lenses' set: its box widened by the disparity each way. */
        val crop: Rect get() = Rect(box.x - ScopeRehearsal.D, box.y, box.w + 2 * ScopeRehearsal.D, box.h)
    }

    /** A step may show the song up to a band frame (50 ms at 20 fps) from its place: the place's rounding at a frame's edge. */
    const val FRAME_TOL_MS = 50L

    /** [frames] band frames at 20 fps of 24 bands, band b of frame f at level [f] (0..15), packed as `VizData` holds them. */
    fun bands(frames: Int, f: (Int, Int) -> Int): VizData {
        val n = 24
        val b = ByteArray((frames * n + 1) / 2)
        for (fr in 0 until frames) for (band in 0 until n) {
            val i = fr * n + band; val v = f(fr, band).coerceIn(0, 15)
            b[i shr 1] = (b[i shr 1].toInt() or (if (i and 1 == 0) v shl 4 else v)).toByte()
        }
        return VizData(20, n, frames, b, 0, ByteArray(0), IntArray(0))
    }

    /** A made-up line lane in Music Mode's row at 480 ([WipeRehearsal.LINES]), each word a block of ink — the Wipe's line where
     *  no face is given. */
    val LINE = MusicMotion.LineLane("bars-rehearsal", Rect(16, 224, 608, 26), WipeRehearsal.LINES) { i ->
        Gray8(608, 26).also { g ->
            var x = 0
            WipeRehearsal.LINES.getOrNull(i)?.text?.split(' ')?.filter { it.isNotEmpty() }?.forEach { w ->
                g.fillRect(Rect(x, 4, 8 * w.length, 18), Level.of(12)); x += 8 * w.length + 8
            }
        }
    }

    /** The scenes: a wave across the bands from the song's start (every height step, up and down), a loud passage cut by three
     *  seconds of silence (the fall to rest), a loud passage at 0:30, the wave at 352 (the 48-px strip), the loud passage with
     *  the card's bar (6 bars), beside the Wipe (6) and beside both (5); each look's Mirror twin. */
    fun scenes(): List<Scene> {
        val wave = bands(2_000) { fr, b -> Math.round(7.5 + 7.5 * kotlin.math.sin(2 * Math.PI * (fr / 40.0 + b / 24.0))).toInt() }
        val gap = bands(2_000) { fr, b -> if (fr in 60..119) 0 else 8 + ((fr * 7 + b * 5) % 8) }
        val loud = bands(2_000) { fr, b -> 9 + (((fr * 2654435761L + b * 40503L) ushr 9) % 7).toInt() }
        return listOf(Scene("sweep", wave, 0, 480), Scene("silence", gap, 2_000, 480), Scene("loud", loud, 30_000, 480),
            Scene("sweep-h352", wave, 0, 352), Scene("loud-bar", loud, 30_000, 480, bar = true),
            Scene("wipe", wave, 0, 480, wipe = true), Scene("wipe-bar", loud, 13_000, 480, bar = true, wipe = true),
            Scene("mirror-sweep", wave, 0, 480, mirror = true), Scene("mirror-silence", gap, 2_000, 480, mirror = true),
            Scene("mirror-sweep-h352", wave, 0, 352, mirror = true), Scene("mirror-loud-bar", loud, 30_000, 480, bar = true, mirror = true),
            Scene("mirror-wipe-bar", loud, 13_000, 480, bar = true, mirror = true, wipe = true))
    }

    /** [scene] over [stretches]; [line] the Wipe's line (null: [LINE]). */
    fun play(scene: Scene, stretches: Int = 3, line: MusicMotion.LineLane? = null): Result {
        val strip = ScopeRehearsal.strip(scene.height)
        val heard = ScopeRehearsal.heardFrom(scene.fromMs)
        val bar = if (scene.bar) MusicMotion.BarLane(ScopeRehearsal.BAR, 8, 1, 200_000L) else null
        val lane = if (scene.wipe) (line ?: LINE) else null
        val set = MusicMotion.BarsSet(strip, scene.data, MusicMotion.barsCount(bar != null, lane != null), scene.mirror)
        val spec = if (lane != null) MusicMotion.wipeLanes("rehearsal", lane, bar, bars = set, heard = heard) else MusicMotion.barsLanes("rehearsal", set, bar, heard)
        val p = ScopeRehearsal.chain(spec, stretches, 3, heard) { place, got ->
            barsMiss(set.geo, scene.data, place, got) ?: bar?.let { ScopeRehearsal.barMiss(it, place, got) }
                ?: lane?.let { WipeRehearsal.miss(it, place, got, ScopeRehearsal.D) }
        }
        val box = listOfNotNull(strip, bar?.rect, lane?.rect).reduce { a, b -> a.union(b) }
        return Result(scene, strip, set.n, spec.steps, p.frames, p.checked, p.writes, p.notes, p.failures, box)
    }

    /** What is wrong with the strip on both lenses ([got], packed panels, left then right) at the song's [place] (null:
     *  nothing): the window's truth paint at the place, or within [FRAME_TOL_MS] of it, pixel for pixel, panned by the
     *  disparity. */
    internal fun barsMiss(g: MusicMotion.BarsGeo, data: VizData, place: Long, got: List<ByteArray>): String? {
        val a = g.a
        val want = sequenceOf(0L, -FRAME_TOL_MS / 2, FRAME_TOL_MS / 2, -FRAME_TOL_MS, FRAME_TOL_MS)
            .map { Gray8(a.right + 8, a.bottom).also { c -> MusicMotion.paintBars(c, g, data, place + it) } }
        val bad = got.withIndex().filter { (k, panel) ->
            val dx = if (k == 0) -ScopeRehearsal.D else ScopeRehearsal.D
            want.none { c -> (a.y until a.bottom).all { y -> (a.x until a.right).all { x -> ScopeRehearsal.level(panel, x + dx, y) == Pack.level(c[x, y]) } } }
        }.map { if (it.index == 0) "L" else "R" }
        if (bad.isEmpty()) return null
        val steps = (0 until g.n).map { g.stepAt(data, it, place) }
        return "the strip on ${bad.joinToString("+")} is not the window's ${g.n} bars at $place ms ± $FRAME_TOL_MS (steps there $steps)"
    }
}
