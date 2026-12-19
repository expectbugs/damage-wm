package wm.damage.core.windows.music

import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.gfx.Pack

/**
 * Music's motion update: Bars and Mirror bars played on the simulator's model of a C3 build at 1×, for
 * a look before the glasses (`desktop --motion-check`, `music-bars-*` and `music-mirror-*`) and for `MusicBarsTest`;
 * Meter the same way (`music-meter-*`, made-up RMS envelopes; `MusicMeterTest`); Pulse
 * (`music-pulse-*`, made-up envelopes and beats; `MusicPulseTest`), its whole picture panned by each step's own per-lens shift;
 * Depth spectrum (`music-depth-*`, made-up band frames; `MusicDepthTest`), each of its three bands panned by its own group's;
 * the speaker ring as Pulse (`music-ring-*`, made-up band frames with kicks under a bass line; `MusicRingTest`).
 * Rain in tempo (`music-rain-*`, made-up envelopes and beats; `MusicRainTest`), each step the rain the song has at its place as
 * §7.6 draws it at the step's own local step, from the contract's text (beside the Wipe a stretch's last step dark, by name).
 * Context for the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device, and the band frames
 * are made up ([scenes]: never a file of his).
 *
 * The chain as the lane sends it ([ScopeRehearsal.chain]): each stretch planned by the product's own builder —
 * [MusicMotion.stripLanes], or beside the Wipe [MusicMotion.wipeLanes] with the strip in its set — and laid out by
 * [wm.damage.core.shell.WindowLanes.area]. **Checks**, each a failure: every step on both lenses shows the strip exactly as
 * the window paints its truth ([MusicMotion.paintBars], [MeterViz.paintMeter]) at the song's place within [PLACE_TOL_MS] (where
 * the lane places a step, as Scope's check), panned by the disparity;
 * the card's bar within 2 px ([ScopeRehearsal.barMiss]); beside the Wipe, the line as [WipeRehearsal.miss] reads it; every
 * stretch drew all its steps.
 *
 * Beside the Wipe the rehearsal plays the window's own decision, a line at a time ([MusicMotion.chooseSet], the
 * one function `MusicGlasses.lanes` asks): a chain of the shared set while the line heard fits it; from a line that does not, a chain of
 * the Wipe's own set — the line still wiped and checked, the strip out of the set (the phone's frames in the window); a line no
 * set holds, the bars' own set and the line unchecked (the phone's); back to the shared set at the next line that fits. Each
 * switch ends one chain where the window's answer changes and starts the next from there, and is a note naming the line. A
 * stretch the planner does not give where the window offers its set is a failure; so is an answer of no set while the strip is
 * offered (the choice's strip field is read, as the window reads it).
 */
object BarsRehearsal {
    /** [bar]: the card's bar beside the strip; [wipe]: the lyric line beside it (the scene's line, or [LINE]); [meter]:
     *  the strip is Meter's (its [data] an RMS envelope). */
    class Scene(val name: String, val data: VizData, val fromMs: Long, val height: Int, val bar: Boolean = false,
                val mirror: Boolean = false, val wipe: Boolean = false, val meter: Boolean = false,
                /** The strip is Pulse's (its [data] an RMS envelope with beats), played at the plane's disparity [d] (0: Music
                 *  Mode's). */
                val pulse: Boolean = false, val d: Int = ScopeRehearsal.D,
                /** The strip is Depth spectrum's (its [data] band frames). */
                val depth: Boolean = false,
                /** The strip is the speaker ring's (its [data] band frames: the bass's hits). */
                val ring: Boolean = false,
                /** The strip is Rain in tempo's (its [data] an RMS envelope, with beats or none). */
                val rain: Boolean = false)
    class Result(val scene: Scene, val strip: Rect, val n: Int, val steps: Int, val frames: List<ScopeRehearsal.Frame>, val checked: Int,
                 /** Each area write: (stretch, raw mode-19 bytes, deflated mode-25 bytes). */
                 val writes: List<Triple<Int, Int, Int>>, val notes: List<String>, val failures: List<String>, val box: Rect) {
        /** Both lenses' set: its box widened by the disparity each way. */
        val crop: Rect get() = Rect(box.x - scene.d, box.y, box.w + 2 * scene.d, box.h)
    }

    /** A step may show the song this far from its place (the lane places a step within 1–2 ms, Scope's
     *  check holds at ± 10 ms): the meter's 20-ms slots and the bars' 50-ms frames looked at 0 and ± this. */
    const val PLACE_TOL_MS = 10L
    /** Beside the Wipe a scene plays this much of the song, its chains as the window's decision gives them. */
    const val WIPE_SPAN_MS = 12_000L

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
        // the meter's envelopes — a sweep up and down (every fill width, the ticks riding it), a loud passage cut by
        // three seconds of silence (the ticks hold, then fall), a loud passage at 0:30; in 20-ms slots, each as long as its scenes
        // play (three stretches of 8.47 s from 0, 2 and 30 s)
        val mSweep = ScopeRehearsal.envelope(IntArray(1_500) { i -> val ph = i % 150; if (ph < 75) ph / 5 else 15 - (ph - 75) / 5 })
        val mGap = ScopeRehearsal.envelope(IntArray(1_500) { i -> if (i in 150..299) 0 else 6 + ((i * 7) % 10) })
        val mLoud = ScopeRehearsal.envelope(IntArray(3_000) { i -> 9 + (((i * 2654435761L) ushr 9) % 7).toInt() })
        val meter = listOf(Scene("meter-sweep", mSweep, 0, 480, meter = true), Scene("meter-silence", mGap, 2_000, 480, meter = true),
            Scene("meter-loud", mLoud, 30_000, 480, meter = true), Scene("meter-h352", mSweep, 0, 352, meter = true),
            Scene("meter-bar", mLoud, 30_000, 480, bar = true, meter = true), Scene("meter-wipe", mSweep, 0, 480, wipe = true, meter = true),
            Scene("meter-wipe-bar", mLoud, 13_000, 480, bar = true, wipe = true, meter = true))
        // Pulse's — a sweep of loudness under beats at 2 a second, at 4 a second (every other kept), with no beats, at 352,
        // beside the card's bar, beside the Wipe and both, at the disparity every other scene here is played at; and
        // at disparity 0, where every Music Mode chain runs (no planes in Music Mode)
        val pSweep = ScopeRehearsal.envelope(IntArray(2_500) { i -> val ph = i % 200; if (ph < 100) ph * 15 / 99 else 15 - (ph - 100) * 15 / 99 })
        val pLoud = ScopeRehearsal.envelope(IntArray(3_000) { i -> 4 + (((i * 2654435761L) ushr 9) % 9).toInt() })
        val two = withBeats(pSweep, IntArray(100) { 250 + 500 * it })
        val four = withBeats(pLoud, IntArray(280) { 30_000 + 250 * it - 10_000 })
        val loudTwo = withBeats(pLoud, IntArray(120) { 7_000 + 480 * it })
        val pulse = listOf(Scene("pulse-steady", two, 0, 480, pulse = true), Scene("pulse-fast", four, 30_000, 480, pulse = true),
            Scene("pulse-beatless", pSweep, 0, 480, pulse = true), Scene("pulse-h352", two, 0, 352, pulse = true),
            Scene("pulse-bar", loudTwo, 30_000, 480, bar = true, pulse = true), Scene("pulse-wipe", two, 0, 480, wipe = true, pulse = true),
            Scene("pulse-wipe-bar", loudTwo, 13_000, 480, bar = true, wipe = true, pulse = true),
            Scene("pulse-d0", two, 0, 480, pulse = true, d = 0))
        // Depth spectrum's — made-up band frames: a kick on the bass alone at two a second (only the left band moves), a hat on
        // the highs alone the same way (only the right), kicks at 120 and at 175 a minute (343 ms apart: a kick under the hit's
        // 350 ms after the one before is no hit) under mids that sweep and highs that tick at twice the kick's rate (too dense
        // for hits: their loudness alone); at his 352 (the 48-row strip), at 480, beside the card's bar, the Wipe and both, and
        // at disparity 0, where every Music Mode chain runs
        fun hits(everyMs: Double, fromMs: Double = 0.0): IntArray = IntArray(2_000) { 3 }.also { lv ->
            var t = fromMs
            while (t < lv.size * 50.0) { val f = Math.round(t / 50).toInt(); for (k in 0..3) if (f + k < lv.size) lv[f + k] = maxOf(lv[f + k], 14 - 3 * k); t += everyMs }
        }
        fun groups(bass: IntArray?, mids: IntArray?, highs: IntArray?) = bands(2_000) { fr, b -> listOf(bass, mids, highs)[b / 8]?.get(fr)?.minus(b % 8 / 3) ?: 0 }
        val sweep = IntArray(2_000) { Math.round(7 + 5 * kotlin.math.sin(2 * Math.PI * it / 80.0)).toInt() }
        val kicks120 = groups(hits(500.0), sweep, hits(250.0, 125.0))
        val wob = wobble(2_000)
        val kicks175 = groups(hits(60_000 / 175.0), sweep, hits(30_000 / 175.0, 30_000 / 350.0))
        val depth = listOf(Scene("depth-bass", groups(hits(500.0), null, null), 0, 352, depth = true),
            Scene("depth-highs", groups(null, null, hits(500.0, 250.0)), 0, 352, depth = true),
            Scene("depth-kicks120", kicks120, 0, 352, depth = true), Scene("depth-kicks175", kicks175, 30_000, 352, depth = true),
            Scene("depth-h480", kicks120, 0, 480, depth = true), Scene("depth-bar", kicks175, 30_000, 352, bar = true, depth = true),
            Scene("depth-wipe", kicks120, 0, 352, wipe = true, depth = true), Scene("depth-wipe-bar", kicks175, 13_000, 352, bar = true, wipe = true, depth = true),
            Scene("depth-d0", kicks120, 0, 352, depth = true, d = 0), Scene("depth-wobble", wob, 2_000, 352, depth = true))
        // the speaker ring's — kicks under a bass line at 120 a minute (every one a hit), at 175 (a hit only where a rise stands
        // 350 ms clear of the one before), no bass (the rest), at 352, beside the card's bar, the Wipe and both, and at disparity 0;
        // each picture of the bass group's pose also over a held bass that wobbles a level on a pose's edge ([wobble]) at his 352
        val kicks = kicks(2_000, 500.0)
        val fast = kicks(2_000, 60_000.0 / 175)
        val noBass = bands(2_000) { fr, b -> if (b < 8) 0 else 4 + ((fr * 7 + b * 5) % 9) }
        val ring = listOf(Scene("ring-kicks", kicks, 0, 480, ring = true), Scene("ring-fast", fast, 30_000, 480, ring = true),
            Scene("ring-rest", noBass, 2_000, 480, ring = true), Scene("ring-h352", kicks, 0, 352, ring = true),
            Scene("ring-bar", kicks, 30_000, 480, bar = true, ring = true), Scene("ring-wipe", kicks, 0, 480, wipe = true, ring = true),
            Scene("ring-wipe-bar", kicks, 13_000, 480, bar = true, wipe = true, ring = true),
            Scene("ring-d0", kicks, 0, 480, ring = true, d = 0), Scene("ring-wobble", wob, 2_000, 352, ring = true))
        // Rain in tempo's — loud beats at 2 a second (a fall on each), quiet ones (every other), beats at 4 a second (K5 keeps
        // every other: three a second at most), no beats (paced by the loudness), at 352, beside the card's bar, beside the
        // Wipe and both; each over three stretches, so its seams are seen
        val rLoud = ScopeRehearsal.envelope(IntArray(3_000) { i -> 10 + (((i * 2654435761L) ushr 9) % 6).toInt() })
        val rQuiet = ScopeRehearsal.envelope(IntArray(3_000) { i -> 2 + (((i * 2654435761L) ushr 9) % 4).toInt() })
        val rTwo = withBeats(rLoud, IntArray(120) { 250 + 500 * it })
        val rQuietTwo = withBeats(rQuiet, IntArray(120) { 250 + 500 * it })
        val rFour = withBeats(rLoud, IntArray(240) { 120 + 250 * it })
        val rain = listOf(Scene("rain-loud", rTwo, 0, 480, rain = true), Scene("rain-quiet", rQuietTwo, 0, 480, rain = true),
            Scene("rain-fast", rFour, 0, 480, rain = true), Scene("rain-beatless", pSweep, 0, 480, rain = true),
            Scene("rain-h352", rTwo, 0, 352, rain = true), Scene("rain-bar", rTwo, 2_000, 480, bar = true, rain = true),
            Scene("rain-wipe", rTwo, 0, 480, wipe = true, rain = true), Scene("rain-wipe-bar", rTwo, 13_000, 480, bar = true, wipe = true, rain = true))
        return listOf(Scene("sweep", wave, 0, 480), Scene("silence", gap, 2_000, 480), Scene("loud", loud, 30_000, 480),
            Scene("sweep-h352", wave, 0, 352), Scene("loud-bar", loud, 30_000, 480, bar = true),
            Scene("wipe", wave, 0, 480, wipe = true), Scene("wipe-bar", loud, 13_000, 480, bar = true, wipe = true),
            Scene("mirror-sweep", wave, 0, 480, mirror = true), Scene("mirror-silence", gap, 2_000, 480, mirror = true),
            Scene("mirror-sweep-h352", wave, 0, 352, mirror = true), Scene("mirror-loud-bar", loud, 30_000, 480, bar = true, mirror = true),
            Scene("mirror-wipe-bar", loud, 13_000, 480, bar = true, mirror = true, wipe = true)) + meter + pulse + depth + rain + ring
    }

    /** [frames] band frames (20 fps) of a kick every [everyMs] from 250 ms under a bass line: the bass (bands 0–7) a slow line at
     *  levels 3–7 that rises to 14 for the kick's frame and the next, the mids and highs a hashed 2–8 (they never move the ring). */
    fun kicks(frames: Int, everyMs: Double): VizData {
        val on = generateSequence(250.0) { it + everyMs }.takeWhile { it < frames * 50.0 }.flatMap { t -> (t / 50).toInt().let { sequenceOf(it, it + 1) } }.toSet()
        return bands(frames) { fr, b ->
            if (b < 8) (if (fr in on) 14 else 5 + Math.round(2 * kotlin.math.sin(2 * Math.PI * fr / 80.0)).toInt()) else 2 + (((fr * 2654435761L + b * 40503L) ushr 9) % 7).toInt()
        }
    }

    /** [frames] band frames (20 fps) of a held loud bass whose loudest band wobbles by one level across a pose's edge — 11 or 12
     *  frame to frame by a hash (the group pose's loudness part puts poses 3 and 4 either side of 11.2) — under steady mids (6)
     *  and highs (3): the case the group pose's hold is for ([GroupPose.pose]). */
    fun wobble(frames: Int): VizData = bands(frames) { fr, b -> when (b / 8) { 0 -> 11 + (mix(fr) and 1); 1 -> 6; else -> 3 } }

    /** murmur3's 32-bit finalizer: the wobble's coin, a bit that does not repeat in step with the frames. */
    private fun mix(x: Int): Int {
        var h = x xor (x ushr 16)
        h *= 0x85ebca6b.toInt(); h = h xor (h ushr 13)
        h *= 0xc2b2ae35.toInt(); return h xor (h ushr 16)
    }

    /** [env] with the beats [beatsMs] (Pulse's scenes). */
    fun withBeats(env: VizData, beatsMs: IntArray): VizData = VizData(env.fps, env.bands, env.frameCount, env.frames, env.rmsCount, env.rms, beatsMs)

    /** [scene] over [stretches] (beside the Wipe, [WIPE_SPAN_MS] of the song); [line] the Wipe's line (null: [LINE]). */
    fun play(scene: Scene, stretches: Int = 3, line: MusicMotion.LineLane? = null): Result {
        val strip = ScopeRehearsal.strip(scene.height)
        val bar = if (scene.bar) MusicMotion.BarLane(ScopeRehearsal.BAR, 8, 1, 200_000L) else null
        val lane = if (scene.wipe) (line ?: LINE) else null
        val set: MusicMotion.StripSet = if (scene.meter) MusicMotion.MeterSet(strip, scene.data)
            else if (scene.pulse) MusicMotion.PulseSet(strip, scene.data)
            else if (scene.depth) MusicMotion.DepthSet(strip, scene.data)
            else if (scene.ring) MusicMotion.RingSet(strip, scene.data)
            else if (scene.rain) MusicMotion.RainSet(strip, scene.data)
            else MusicMotion.BarsSet(strip, scene.data, MusicMotion.barsCount(bar != null, lane != null), scene.mirror)
        val n = (set as? MusicMotion.BarsSet)?.n ?: 0
        val named = if (set is MusicMotion.BarsSet) "the ${set.n} bars" else "the ${set.what}"
        val box = listOfNotNull(strip, bar?.rect, lane?.rect).reduce { a, b -> a.union(b) }
        if (lane == null) {
            val heard = ScopeRehearsal.heardFrom(scene.fromMs)
            val spec = MusicMotion.stripLanes("rehearsal", set, bar, heard)
            val p = ScopeRehearsal.chain(spec, stretches, 3, heard, d = scene.d) { place, got, step, _ -> stripMiss(set, place, got, scene.d, step) ?: bar?.let { ScopeRehearsal.barMiss(it, place, got, scene.d) } }
            return Result(scene, strip, n, spec.steps, p.frames, p.checked, p.writes, p.notes, p.failures, box)
        }
        // the window's answer at a place: 0 beside the bars, 1 the Wipe's own set, 2 no set holds the line (the bars' own set),
        // 3 no set at all — with the strip offered, a failure (the window would drop the strip from its lane)
        fun setAt(q: Long) = MusicMotion.chooseSet(lane, q, bar, set).let { c -> if (c.line && c.strip) 0 else if (c.line) 1 else if (c.strip) 2 else 3 }
        val say = listOf("beside $named", "the Wipe's own set — the line wiped, the strip the phone's frames", "no set holds the line — the strip's own set, the line the phone's")
        val end = scene.fromMs + WIPE_SPAN_MS
        val frames = ArrayList<ScopeRehearsal.Frame>(); val writes = ArrayList<Triple<Int, Int, Int>>()
        val notes = ArrayList<String>(); val failures = ArrayList<String>()
        var checked = 0; var from = scene.fromMs; var leg = 0; var steps = 0
        while (from < end) {
            val kind = setAt(from)
            if (kind == 3) { failures += "at $from ms the window's choice gives no set with $named offered"; break }
            // where the window's answer changes: a line's start less the planner's snap (the line heard there is the next)
            val until = (LyricsSync.lineAt(lane.lines, from + MusicMotion.WIPE_SNAP_MS) + 1 until lane.lines.size).asSequence()
                .map { lane.lines[it].tMs - MusicMotion.WIPE_SNAP_MS }.takeWhile { it < end }.firstOrNull { setAt(it) != kind } ?: end
            val heard = ScopeRehearsal.heardFrom(from)
            val spec = when (kind) {
                0 -> MusicMotion.wipeLanes("rehearsal", lane, bar, bars = set, heard = heard)
                1 -> MusicMotion.wipeLanes("rehearsal", lane, bar, heard = heard)
                else -> MusicMotion.stripLanes("rehearsal", set, bar, heard)
            }
            if (leg == 0) steps = spec.steps
            val i = LyricsSync.lineAt(lane.lines, from + MusicMotion.WIPE_SNAP_MS)
            if (leg > 0 || kind != 0) notes += "from $from ms, line ${i + 1} (its record ${lane.pic(i).record.size} B): ${say[kind]}"
            val p = ScopeRehearsal.chain(spec, 64, 3, heard, until, scene.d) { place, got, step, t ->
                (if (kind != 1) stripMiss(set, place, got, scene.d, step, darkT = kind == 0 && step == t) else null) ?: bar?.let { ScopeRehearsal.barMiss(it, place, got, scene.d) }
                    ?: (if (kind != 2) WipeRehearsal.miss(lane, place, got, scene.d) else null)
            }
            val tag = "${leg + 1}:"
            frames += p.frames.map { ScopeRehearsal.Frame(tag + it.label, it.tick, it.l, it.r) }
            writes += p.writes.map { Triple(writes.size + it.first, it.second, it.third) }
            notes += p.notes.map { "chain ${leg + 1}: $it" }
            failures += p.failures.map { "chain ${leg + 1} (from $from ms, ${say[kind].substringBefore(" —")}): $it" }
            checked += p.checked
            leg++; from = until
        }
        // the lines heard, by the window's answer for each (decided once a line)
        val heardLines = (listOf(LyricsSync.lineAt(lane.lines, scene.fromMs + MusicMotion.WIPE_SNAP_MS)) +
            lane.lines.indices.filter { lane.lines[it].tMs - MusicMotion.WIPE_SNAP_MS in scene.fromMs + 1 until end }).distinct()
        val by = heardLines.groupBy { setAt(maxOf(scene.fromMs, lane.lines.getOrNull(it)?.tMs?.minus(MusicMotion.WIPE_SNAP_MS) ?: scene.fromMs)) }
        notes += "lines heard ${heardLines.size}: beside $named ${by[0].orEmpty().map { it + 1 }}, on the Wipe's own set ${by[1].orEmpty().map { it + 1 }}" +
            (if (by[2] != null) ", in no set ${by[2]!!.map { it + 1 }}" else "") + "; $leg chain(s)"
        return Result(scene, strip, n, steps, frames, checked, writes, notes, failures, box)
    }

    /** What is wrong with the strip on both lenses ([got], packed panels, left then right) at the song's [place] (null:
     *  nothing): the window's truth paint at the place, or within [PLACE_TOL_MS] of it, pixel for pixel, panned by the
     *  disparity. */
    internal fun barsMiss(g: MusicMotion.BarsGeo, data: VizData, place: Long, got: List<ByteArray>, d: Int = ScopeRehearsal.D): String? =
        miss(g.a, { c, p -> MusicMotion.paintBars(c, g, data, p) }, place, got, d) { "the window's ${g.n} bars (steps there ${(0 until g.n).map { g.stepAt(data, it, place) }})" }

    /** [barsMiss] for any strip in a set (the meter's truth is [MeterViz.paintMeter]); [step] the step (1..T) the panels show
     *  (the rain's glyphs change with it), [darkT] the step is a stretch's last beside the Wipe (the rain's alone reads it). */
    internal fun stripMiss(set: MusicMotion.StripSet, place: Long, got: List<ByteArray>, d: Int = ScopeRehearsal.D, step: Int = 1,
                           darkT: Boolean = false): String? = when (set) {
        is MusicMotion.BarsSet -> barsMiss(set.geo, set.data, place, got, d)
        // the truth panned PER STEP and per lens: the plane's disparity and, behind it,
        // 8 px less one px a pose a side (the left image left, the right image right; at the peak the plane's), written here from
        // the rule as a literal 8, not read from the product's constant or [MusicMotion.pulseBack] (so a depth changed
        // through the constant is refused here too). The beat's swell decays continuously, so every place within the tolerance is
        // looked at (each pose there once), not three of them
        is MusicMotion.PulseSet -> {
            fun back(p: Long) = 8 - PulseViz.pose(set.data, p)
            val offs = (-PLACE_TOL_MS..PLACE_TOL_MS).distinctBy { PulseViz.pose(set.data, place + it) }
            miss(set.strip, { c, p -> PulseViz.paintPulse(c, set.geo, set.data, p) }, place, got, d, offs,
                pan = { p, left -> if (left) -d - back(p) else d + back(p) }) {
                "the window's Pulse (pose ${PulseViz.pose(set.data, place)} of ${PulseViz.POSES}, ${back(place)} px a side behind the plane)" } }
        is MusicMotion.MeterSet -> miss(set.strip, { c, p -> MeterViz.paintMeter(c, set.geo, set.data, p) }, place, got, d) {
            val m = set.geo; "the window's meter (fills ${(0..1).map { m.fill(set.data, it, place) }}, peaks ${(0..1).map { m.peak(set.data, it, place) }} of ${m.w} px)" }
        // each band on its own: its third panned PER STEP and per lens by 8 px less one a pose of its OWN group (a literal 8,
        // as Pulse's), the three at one place looked at (a step shows one place); every place within the tolerance whose three
        // poses differ is looked at
        is MusicMotion.DepthSet -> {
            fun back(g: Int, p: Long) = 8 - GroupPose.pose(set.data, g, p)
            val offs = (-PLACE_TOL_MS..PLACE_TOL_MS).distinctBy { DepthViz.poses(set.data, place + it).toList() }
            fun off(o: Long) = set.geo.cells.indices.filter { g ->
                miss(set.geo.cells[g], { c, p -> DepthViz.paintDepth(c, set.geo, set.data, p) }, place, got, d, listOf(o),
                    pan = { p, left -> if (left) -d - back(g, p) else d + back(g, p) }) { "" } != null }
            if (offs.any { off(it).isEmpty() }) null
            else "the strip is not the window's Depth spectrum at $place ms ± $PLACE_TOL_MS: the ${off(0L).map { listOf("bass", "mids", "highs")[it] }} " +
                "band(s) off (poses ${DepthViz.poses(set.data, place).toList()} of ${PulseViz.POSES}, ${(0..2).map { back(it, place) }} px a side behind the plane)"
        }
        // the ring's the same way: 8 px less one a pose a side, the pose the bass group's (`GroupPose`, the shared function), the
        // literal 8 written here from the rule (D248)
        is MusicMotion.RingSet -> {
            fun back(p: Long) = 8 - RingViz.pose(set.data, p)
            val offs = (-PLACE_TOL_MS..PLACE_TOL_MS).distinctBy { RingViz.pose(set.data, place + it) }
            miss(set.strip, { c, p -> RingViz.paintRing(c, set.geo, set.data, p) }, place, got, d, offs,
                pan = { p, left -> if (left) -d - back(p) else d + back(p) }) {
                "the window's speaker ring (pose ${RingViz.pose(set.data, place)} of ${RingViz.POSES}, ${back(place)} px a side behind the plane)" } }
        // the rain the song has at the place ([RainViz.e] there, the one function) as §7.6 draws it at the step: each lit cell's
        // glyph at its cell's corner through its level, clipped to its cell — written here from the contract's text, not read
        // from the product's heads; every place within the tolerance whose heads differ is looked at; no depth (D248's rule is
        // not the rain's), so each lens the plane's ±d alone. Dark by name at one place only: a stretch's last step beside the
        // Wipe ([darkT]), whose lines set the stretch — a RAIN segment's step T is E 4096 (§5.4), every head past the strip
        is MusicMotion.RainSet -> {
            fun e(p: Long) = if (darkT) 4096 else RainViz.e(set.data, p)
            val offs = (-PLACE_TOL_MS..PLACE_TOL_MS).distinctBy { RainViz.heads(set.geo, e(place + it)).toList() }
            miss(set.strip, { c, p -> paintRainSeen(c, set, e(p), step) }, place, got, d, offs) {
                "the rain at E ${e(place)} (step $step${if (darkT) ", a stretch's last beside the Wipe: dark" else ""})" } }
        else -> "a strip the rehearsal does not know: $set"
    }

    /** §7.6 RAIN (reveal 0, fill 0) as the glasses draw it at ease [e], local step [t], on [set]'s strip cleared to 0. */
    private fun paintRainSeen(c: Gray8, set: MusicMotion.RainSet, e: Int, t: Int) {
        val a = set.strip; val g = set.geo; val gl = set.glyphs
        c.fillRect(a, Level.BG)
        val rows = (a.h + RainViz.CH - 1) / RainViz.CH
        for (col in 0 until g.cols) {
            val o = wm.damage.core.sim.EffectsSim.umod(wm.damage.core.sim.EffectsSim.h2(RainViz.SEED, col), g.spread + 1)
            val head = -o + (((rows + o + RainViz.TRAIL) * e) shr 12)
            for (r in 0 until rows) {
                if (r > head || r <= head - RainViz.TRAIL) continue
                val u = head - r
                val lu = if (RainViz.TRAIL == 1) RainViz.HEAD_LV else (RainViz.HEAD_LV * (RainViz.TRAIL - 1 - u) + RainViz.TAIL_LV * u) / (RainViz.TRAIL - 1)
                val code = RainViz.CODES[wm.damage.core.sim.EffectsSim.umod(wm.damage.core.sim.EffectsSim.h3(RainViz.SEED, col, r * 256 + t / RainViz.FLICKER), RainViz.CODES.size)]
                val img = gl.getValue(code)
                val x0 = g.x0 + col * RainViz.CW; val y0 = a.y + r * RainViz.CH
                val box = Rect(x0, y0, RainViz.CW, RainViz.CH).intersect(a) ?: continue
                for (yy in 0 until img.h) for (xx in 0 until img.w) {
                    val v = img.levels[yy * img.w + xx].toInt()
                    val x = x0 + xx; val y = y0 + yy
                    if (v != 0 && x in box.x until box.right && y in box.y until box.bottom) c[x, y] = Level.of(v * lu / 15)
                }
            }
        }
    }

    /** The places looked at around a step's: the place and ± [PLACE_TOL_MS] (a meter's 20-ms slot or a bars' 50-ms frame
     *  that begins or ends within it). */
    private val PLACE_OFFS = listOf(0L, -PLACE_TOL_MS, PLACE_TOL_MS)

    private fun miss(a: Rect, paint: (Gray8, Long) -> Unit, place: Long, got: List<ByteArray>, d: Int, offs: List<Long> = PLACE_OFFS,
                     pan: (Long, Boolean) -> Int = { _, left -> if (left) -d else d }, what: () -> String): String? {
        val want = offs.asSequence()
            .map { off -> (place + off) to Gray8(a.right + 8, a.bottom).also { c -> paint(c, place + off) } }
        // each lens's pan at the place looked at: the panel's column X (the strip laid at the plane's disparity) shows the truth's
        // column X - pan; a column panned in from outside the strip is the backdrop (0)
        val bad = got.withIndex().filter { (k, panel) ->
            val base = if (k == 0) -d else d
            want.none { (q, c) -> val dx = pan(q, k == 0)
                (a.y until a.bottom).all { y -> (a.x until a.right).all { x -> val src = x + base - dx
                    ScopeRehearsal.level(panel, x + base, y) == (if (src in a.x until a.right) Pack.level(c[src, y]) else 0) } } }
        }.map { if (it.index == 0) "L" else "R" }
        if (bad.isEmpty()) return null
        return "the strip on ${bad.joinToString("+")} is not ${what()} at $place ms ± $PLACE_TOL_MS"
    }
}
