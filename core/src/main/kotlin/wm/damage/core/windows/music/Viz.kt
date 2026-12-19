package wm.damage.core.windows.music

import wm.damage.core.geom.Geometry
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.gfx.Pack
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * MUSIC — the visualizer renderers (`MUSIC.md` §3.8, §8.3; the Settings row's words in §8.4 are
 * [Viz.NAMES]). With held lanes the glasses play Scope and each strip set (`MusicMotion.STRIP_WORDS`,
 * `MusicMotion.stripLanes`), and these are the phone's form.
 *
 * These are PURE: a renderer is an object with no mutable state, and one paint
 * is a function of (data, posMs, r) alone. That matters twice over — the
 * gravity/smoothing everyone expects from a spectrum is computed by looking
 * BACK through the precomputed frames rather than by remembering the last
 * paint, so a repaint after a window switch, a driver swap or a restore draws
 * exactly what a continuous run would have drawn, and `VizTest` can pin it
 * byte-for-byte.
 *
 * Geometry (`DESIGN.md` §2): every rect these return has x/w on 4 px and y/h on
 * 2 px, because a mode-3 box encodes left/4 · top/2 · width/4 · height/2 and an
 * unaligned box is refused by the firmware without a word
 * (g2flash/patches/zlib_glue.c). Fills INSIDE the returned rect are free of
 * that rule — they ride the one damage rect — but they stay on the grid anyway
 * for crisper edges and longer RLE runs (§8.5).
 *
 * One rect per surface per frame (`MUSIC.md` §12): a strip painted bar-by-bar
 * would burn the ~6 mode-3 fid budget in a batch and the extra boxes would be
 * skipped in silence. Each renderer therefore returns ONE rect that contains
 * every pixel it can light at that r — the same rect on every frame, whatever
 * the data — so the shell can push a stable delta box and nothing it leaves
 * behind is ever stale.
 *
 * Ink (`DESIGN.md` §4.2): level 0 does not emit, so ink coverage IS opacity.
 * [VizRenderer.inkBudget] is a ceiling over r ONLY; the strip itself is at most
 * 608x96 = 19 % of the panel, so a 0.36 strip is ~4 % of the view. Budgets are
 * measured, not guessed — `VizTest.inkStaysUnderBudget` drives a full-scale
 * synthetic signal through every renderer at every shell height and fails if a
 * renderer creeps over what it promises. They sit near one level on purpose
 * (the most ink at full scale, as that test prints it on the strips 48 px and
 * taller: 0.27–0.35, Rain in tempo 0.13–0.21): switching visualizers
 * should change the look, not how much of the view is lit.
 */
interface VizRenderer {
    val name: String                       // the Settings row's word: "Bars", "Scope", …

    /** Paint ONE frame for [posMs] into exactly [r] (cleared first) and return the ONE rect that
     *  changed (r itself, or a sub-rect when less moved). Deterministic for (data, posMs, r).
     *  Never throws on short/empty data — paints the resting form. */
    fun paint(g: Gray8, r: Rect, data: VizData?, posMs: Long): Rect

    /** Ink fraction ceiling this renderer promises inside r (the test pins it). */
    val inkBudget: Double
}

object Viz {
    val ALL: List<VizRenderer> = listOf(BarsViz, MirrorBarsViz, ScopeViz, PulseViz, MeterViz, DepthViz, RainViz, RingViz)

    /** The Settings values in row order; "Off" is the absence of a renderer. */
    val NAMES: List<String> = listOf("Off") + ALL.map { it.name }

    /** Case-insensitive so a settings string round-trips; null for "Off" and for
     *  anything a newer build wrote that this one does not know. */
    fun byName(n: String): VizRenderer? = ALL.firstOrNull { it.name.equals(n.trim(), ignoreCase = true) }

    /** The default strip height (`MUSIC.md` §8.3: 608 x 48…96). */
    const val STRIP_H = 48
    const val STRIP_W = 608

    /** Below this a strip cannot carry 12 VU blocks or a legible bar, and the
     *  caller is asking for something it cannot use. Refused loudly. */
    const val MIN_W = 48
    const val MIN_H = 16
}

// ====================================================================== shared helpers

/** The 4x2-aligned rect INSIDE [r] — the paint area. Snapped inward, never
 *  outward: growing would paint outside the strip the window gave us. */
private fun inner(r: Rect, g: Gray8, who: String): Rect {
    if (r.w <= 0 || r.h <= 0)
        throw LintError("$who: rect $r has no extent")
    if (r.x < 0 || r.y < 0 || r.right > g.w || r.bottom > g.h)
        throw LintError("$who: rect $r lies outside the ${g.w}x${g.h} surface — the paint " +
            "would be clipped and the strip would come up short with no other sign")
    val x0 = Geometry.snapX(r.x + Geometry.X_STEP - 1)
    val y0 = Geometry.snapY(r.y + Geometry.Y_STEP - 1)
    val a = Rect(x0, y0, Geometry.snapX(r.right) - x0, Geometry.snapY(r.bottom) - y0)
    if (a.w < Viz.MIN_W || a.h < Viz.MIN_H)
        throw LintError("$who: $r leaves ${a.w}x${a.h} on the 4x2 damage grid; the strip needs " +
            "at least ${Viz.MIN_W}x${Viz.MIN_H}")
    return a
}

/**
 * Band level 0–15, with the two guards `VizData.level` deliberately does not
 * have. It CLAMPS an out-of-range frame onto the first/last one, which is right
 * for a lookup and wrong for a look-back: a gravity walk that runs off the
 * front of the track would read frame 0 over and over and smear the opening
 * frame backwards for half a second. Outside the track is silence here. The
 * short-blob check is the contract's "never throws on short data" — a truncated
 * frame table paints what it holds and nothing where it holds nothing.
 */
private fun levelAt(d: VizData, f: Int, b: Int): Int {
    if (d.frameCount <= 0 || d.bands <= 0) return 0
    if (f < 0 || f >= d.frameCount || b < 0 || b >= d.bands) return 0
    if ((f * d.bands + b) shr 1 >= d.frames.size) return 0
    return d.level(f, b)
}

/** RMS level 0–15 of one 20 ms slot, or -1 outside the envelope. Same reason as
 *  [levelAt]: `VizData.rmsAt` clamps, and a scrolling strip must draw NOTHING
 *  for the time before the track started rather than repeat slot 0. The nibble
 *  unpack mirrors `VizData.Companion.nib` (MusicModel.kt). */
internal fun rmsSlot(d: VizData, i: Int): Int {
    if (i < 0 || i >= d.rmsCount) return -1
    if ((i shr 1) >= d.rms.size) return -1
    val byte = d.rms[i shr 1].toInt() and 0xFF
    return if (i and 1 == 0) byte shr 4 else byte and 0x0F
}

/** 0.0–1.0 of the RMS envelope at [ms]; 0.0 before the track and past its end. */
private fun rmsFrac(d: VizData?, ms: Long): Double {
    if (d == null || ms < 0) return 0.0
    val v = rmsSlot(d, (ms / 20L).toInt())
    return if (v < 0) 0.0 else v / 15.0
}

/** A level 0–15 as a height in pixels on the 2 px grid; anything audible is at
 *  least one grid step tall, so a quiet band reads as present, not as absent. */
internal fun heightOf(level: Double, maxH: Int): Int {
    if (level <= 0.0) return 0
    val h = Geometry.snapY((level / 15.0 * maxH).roundToInt())
    return h.coerceIn(Geometry.Y_STEP, maxH)
}

// ====================================================================== Bars

/**
 * The cava-style spectrum: one bar per band, gravity on the fall, a peak cap
 * that falls much slower.
 *
 * The gravity model is `max over the last k frames of (level - k * fall)` — the
 * bar jumps to a new peak instantly (that is what makes a spectrum feel
 * connected to the music) and slides down at a fixed rate afterwards. Written
 * as a look-back it needs no state between paints, so it is identical whether
 * the shell painted the previous frame or not.
 */
object BarsViz : VizRenderer {
    override val name = "Bars"

    /** Bars cover at most 1/3 of the width by construction, so a full-scale
     *  spectrum measures 0.318–0.333 and a varied one ~0.25 (VizTest pins it). */
    override val inkBudget = 0.36

    private const val BASE_H = 2          // the resting floor line
    private const val CAP_H = 2           // the peak cap
    private const val CAP_GAP = 2         // clear air between a bar and its cap
    private const val MIN_PITCH = 12      // 4 px bar + 8 px gap at the narrowest

    /** Levels per second the bar falls once a band goes quiet: full scale in
     *  ~0.47 s. Expressed per SECOND so the look is the same at any data fps. */
    internal const val FALL_PER_S = 32.0

    /** The cap falls at 5 levels/s — full scale in 3 s, long enough to read. */
    private const val PEAK_FALL_PER_S = 5.0

    override fun paint(g: Gray8, r: Rect, data: VizData?, posMs: Long): Rect {
        val a = inner(r, g, "Viz.Bars")
        g.fillRect(r, Level.BG)
        // The floor: the honest resting form, and the line the bars stand on.
        g.fillRect(a.x, a.bottom - BASE_H, a.w, BASE_H, Level.FAINT)
        if (data == null || data.bands <= 0 || data.frameCount <= 0) return a

        val n = minOf(data.bands, maxOf(1, a.w / MIN_PITCH))
        val pitch = maxOf(MIN_PITCH, Geometry.snapX(a.w / n))
        val barW = maxOf(Geometry.X_STEP, Geometry.snapX(pitch / 3))
        val x0 = a.x + Geometry.snapX((a.w - n * pitch) / 2)

        val floorY = a.bottom - BASE_H
        val maxH = maxOf(Geometry.Y_STEP, Geometry.snapY(a.h - BASE_H - CAP_GAP - CAP_H - 2))
        // Three brightness zones, dim at the floor and bright at the top: the
        // eye reads height twice (DESIGN.md §4.2 — structure from brightness).
        val zoneMid = Geometry.snapY(maxH / 2)
        val zoneTop = Geometry.snapY(maxH * 4 / 5)

        val fps = if (data.fps > 0) data.fps else 20
        val frame = data.frameAt(posMs)
        for (j in 0 until n) {
            val b0 = j * data.bands / n
            val b1 = maxOf(b0 + 1, (j + 1) * data.bands / n)
            val bx = x0 + j * pitch

            val barH = heightOf(gravity(data, frame, b0, b1, FALL_PER_S / fps), maxH)
            if (barH > 0) {
                val yLow = floorY - minOf(barH, zoneMid)
                g.fillRect(bx, yLow, barW, floorY - yLow, Level.DIM)
                if (barH > zoneMid) {
                    val yMid = floorY - minOf(barH, zoneTop)
                    g.fillRect(bx, yMid, barW, yLow - yMid, Level.BODY)
                    if (barH > zoneTop) {
                        val top = floorY - barH
                        g.fillRect(bx, top, barW, yMid - top, Level.HEAD)
                    }
                }
            }

            val peakH = heightOf(gravity(data, frame, b0, b1, PEAK_FALL_PER_S / fps), maxH)
            if (peakH > 0) {
                val capTop = floorY - maxOf(peakH, barH + CAP_GAP + CAP_H)
                if (capTop >= a.y) g.fillRect(bx, capTop, barW, CAP_H, Level.MID)
            }
        }
        return a
    }

    /** The loudest of bands [b0,b1) at [frame], and every earlier frame decayed
     *  by [fallPerFrame] levels — the higher wins. Pure in the data. */
    internal fun gravity(d: VizData, frame: Int, b0: Int, b1: Int, fallPerFrame: Double): Double {
        if (fallPerFrame <= 0.0) return 0.0
        val look = ceil(15.0 / fallPerFrame).toInt().coerceIn(1, 400)
        var best = 0.0
        for (k in 0..look) {
            val f = frame - k
            if (f < 0) break
            var raw = 0
            for (b in b0 until b1) raw = maxOf(raw, levelAt(d, f, b))
            if (raw == 0) continue
            val v = raw - k * fallPerFrame
            if (v > best) best = v
        }
        return best
    }
}

// ====================================================================== Mirror bars

/**
 * Mirror bars' frames where the glasses do not play them — [BarsViz]'s picture of the whole strip,
 * folded about its centre line: each side holds every second row of it, the bars' feet at the centre, so the bars grow both
 * ways from the centre line (the floor line becomes it). The same renderer, not a second one, on any strip it takes.
 */
object MirrorBarsViz : VizRenderer {
    override val name = "Mirror bars"
    override val inkBudget = BarsViz.inkBudget

    override fun paint(g: Gray8, r: Rect, data: VizData?, posMs: Long): Rect {
        val a = inner(r, g, "Viz.Mirror bars")
        val s = Gray8(a.w, a.h)
        BarsViz.paint(s, Rect(0, 0, a.w, a.h), data, posMs)
        g.fillRect(r, Level.BG)
        val half = a.h / 2
        for (k in 0 until half) {
            val from = (a.h - 1 - 2 * k) * a.w
            System.arraycopy(s.pix, from, g.pix, (a.y + half - 1 - k) * g.w + a.x, a.w)
            System.arraycopy(s.pix, from, g.pix, (a.y + half + k) * g.w + a.x, a.w)
        }
        return a
    }
}

// ====================================================================== Scope

/**
 * The scrolling waveform strip: one 4 px column per 40 ms of the RMS envelope,
 * newest flush against the right edge, drawn as a centred vertical bar.
 *
 * 40 ms (two 20 ms slots, the louder of the pair so no peak is dropped) puts
 * ~3.0 s of history across a 608 px strip — a phrase, not a twitch. 20 ms would
 * show 1.5 s and read as noise at FAR; 80 ms would show 6 s and lose the
 * transients. The column pitch is 8 px (a 4 px column, a 4 px gap): adjacent
 * columns would make the envelope a solid block at ~0.85 ink, and spacing is
 * how this display draws structure (DESIGN.md §4.2). The wave uses two thirds
 * of the strip height for the same reason.
 *
 * The mode-9 shift optimization (`MUSIC.md` §3.8 — copy the strip left on the
 * glass, send only the new column) is the SHELL's later concern; here the whole
 * strip is one rect, which is what the one-rect-per-surface rule asks for.
 */
object ScopeViz : VizRenderer {
    override val name = "Scope"

    /** Ceiling: 1/2 the width x 2/3 the height at full scale, plus the zero line
     *  showing through the gaps — 0.354 measured, and real music sits at ~0.21
     *  (VizTest's probe). Deliberately in the same band as the other three:
     *  swapping visualizers should not change how much of the view is lit. */
    override val inkBudget = 0.40

    const val COL_W = 4
    const val COL_PITCH = 8
    const val SLOTS_PER_COL = 2           // 20 ms per slot => 40 ms per column
    const val MS_PER_COL = SLOTS_PER_COL * 20L

    override fun paint(g: Gray8, r: Rect, data: VizData?, posMs: Long): Rect {
        val a = inner(r, g, "Viz.Scope")
        g.fillRect(r, Level.BG)

        val cy = a.y + Geometry.snapY(a.h / 2)
        // The zero line: the resting form, and what shows through a silence.
        g.fillRect(a.x, cy - Geometry.Y_STEP, a.w, Geometry.Y_STEP, Level.FAINT)
        if (data == null || data.rmsCount <= 0) return a

        val cols = maxOf(1, a.w / COL_PITCH)
        // Left-align the slack so the NEWEST column ends exactly on a.right.
        val x0 = a.x + (a.w - cols * COL_PITCH)
        // Two thirds of the strip, so the wave keeps a margin at both edges —
        // the strip sits directly under the lyrics in Music Mode.
        val maxHalf = maxOf(Geometry.Y_STEP, Geometry.snapY(a.h / 3))
        val newest = posMs / 20L

        for (c in 0 until cols) {
            val back = (cols - 1 - c) * SLOTS_PER_COL
            var lv = -1
            for (s in 0 until SLOTS_PER_COL) {
                val v = rmsSlot(data, (newest - back - s).toInt())
                if (v > lv) lv = v
            }
            if (lv <= 0) continue        // before the track, past its end, or silence
            val half = heightOf(lv.toDouble(), maxHalf)
            g.fillRect(x0 + c * COL_PITCH + (COL_PITCH - COL_W), cy - half, COL_W, half * 2, Level.BODY)
        }
        return a
    }
}

// ====================================================================== Pulse

/**
 * One centred wide thin bar that swells on the beat and breathes with the RMS, over a faint rule.
 * A filled bar is one RLE run per row (DESIGN.md §8.5 — filled, never outlined)
 * and it is among the least ink of the visualizers, which is what makes it the one
 * to leave on all day.
 *
 * ONE look across the ladder from ONE function, [pose] — the swell (0.15 + 0.50·loud +
 * 0.45·beat, the beat decaying over [DECAY_MS] from the last swell of K5's schedule: `VizData.pulseSwells`; the loudness the greatest
 * of the envelope's last [HOLD_MS]) as one of nine poses, 0 the rest and [POSES] the peak. Each pose is one level brighter,
 * [Geo.aW] px wider and [Geo.aH] rows taller: every part of the picture is affine in the pose, so ONE easing table moves the size,
 * the level and (on the glasses) the per-lens shift to exact pixels (`MusicMotion.PulseSet`: the far j = 0 pose, as the bars'
 * steps). At stage 5 the glasses play exactly this, the whole picture behind its chain's plane at rest and at it at the peak
 * (`MusicMotion.PULSE_REST_BACK`); this paint is the window's truth there, flat at the plane (the depth part is the lane's
 * alone), and the phone's frames wherever the glasses do not play it. The peak's width is cut to what [inkBudget] allows at the peak's height ([Geo.aW]).
 *
 * The returned rect is the band the bar can reach, on the grid, not the whole strip: nothing
 * outside that band is ever lit at this r, so pushing the band alone is complete
 * and costs a fraction of the bytes.
 */
object PulseViz : VizRenderer {
    override val name = "Pulse"

    /** 0.25–0.32 at the peak pose (the width cut to it: [Geo.aW]), ~0.10 averaged over a track — among the quietest, and the
     *  reason it is the one to leave on. */
    override val inkBudget = 0.32

    /** The swell decays over ~250 ms — long enough to see at 8 fps, short
     *  enough that it is back down before the next beat at 240 bpm. */
    private const val DECAY_MS = 250.0
    /** The poses past the rest: the level's 4..12 and the depth (`MusicMotion.PULSE_REST_BACK`) are the narrowest parts, and
     *  each must move a whole step a pose for one table to draw them exactly. */
    const val POSES = 8
    /** The loudness part reads the greatest of the envelope's 20-ms slots over this long: a pose rises at once
     *  and falls no sooner than this, so a held note whose envelope wobbles by a level on a pose's edge does not flip the band
     *  between two poses from step to step. */
    const val HOLD_MS = 120L
    /** The band's level at rest (never dimmer than 3); [POSES] steps up at the peak (12). */
    const val REST_LV = 4
    /** The faint rule the swell rides on: its rows and level. */
    const val RULE_H = 2
    val RULE_LV = Level.FAINT / 17

    /** Pulse in the strip [a] (inside the 4x2 grid): the band's sizes at each pose, centred on ([cx], [cy]) — the widest leaves
     *  `MusicMotion.PULSE_REST_BACK` px each side, the room the glasses' depth sweeps. */
    class Geo(val a: Rect) {
        val maxW = minOf(maxOf(Geometry.X_STEP, Geometry.snapX(a.w * 9 / 10)), a.w - 2 * MusicMotion.PULSE_REST_BACK)
        val maxH = maxOf(Geometry.Y_STEP, Geometry.snapY(a.h / 3))
        val wRest = maxOf(Geometry.X_STEP, Geometry.snapX((maxW * 0.15).roundToInt()))
        val hRest = maxOf(Geometry.Y_STEP, Geometry.snapY((maxH * 0.15).roundToInt()))
        /** The rows a pose adds ([hRest] to [maxH] in [POSES] whole steps, rounded). */
        val aH = maxOf(0, minOf(((maxH - hRest) / POSES.toDouble()).roundToInt(), (a.h - hRest) / POSES))
        /** The px a pose adds: [wRest] to [maxW] in [POSES] whole steps, the peak cut to the widest band [inkBudget]
         *  allows over the strip at the peak's height (the 2-row steps make the peak taller than [maxH], 18 rows of a
         *  48-row strip; the peak is the most ink of the nine poses, and the rest is not moved by the cut). */
        val aW = maxOf(0, (minOf(maxW, (PulseViz.inkBudget * a.w * a.h / h(POSES)).toInt()) - wRest) / POSES)
        val cx = a.x + a.w / 2
        val cy = a.y + a.h / 2
        fun w(q: Int): Int = wRest + aW * q
        fun h(q: Int): Int = hRest + aH * q
        fun level(q: Int): Int = REST_LV + q
        /** The band at pose [q] moved [dx] px: centred as the engine's centre anchor places a 1-px source (x + ((1 − W) >> 1)). */
        fun band(q: Int, dx: Int = 0): Rect = Rect(cx + dx + ((1 - w(q)) shr 1), cy + ((1 - h(q)) shr 1), w(q), h(q))
        /** The rule, the peak band's width, moved [dx] px. */
        fun rule(dx: Int = 0): Rect = Rect(cx + dx + ((1 - w(POSES)) shr 1), cy + ((1 - RULE_H) shr 1), w(POSES), RULE_H)
        /** What Pulse can light at rest: the peak band and the rule, on the grid — the same rect at every place. */
        val box: Rect get() = band(POSES).union(rule()).let { r ->
            val x0 = Geometry.snapX(r.x); val y0 = Geometry.snapY(r.y)
            Rect(x0, y0, Geometry.snapX(r.right + Geometry.X_STEP - 1) - x0, Geometry.snapY(r.bottom + Geometry.Y_STEP - 1) - y0)
        }
    }

    /** THE swell at the song's place [pos] (the one function, read by the phone's frames and the glasses' table alike): a
     *  pose 0..[POSES]. The beat part from the last swell of K5's schedule at or before [pos] (`VizData.pulseSwells`). */
    fun pose(data: VizData?, pos: Long): Int {
        if (data == null) return 0
        val since = data.sinceSwell(pos)
        val beat = if (since < 0) 0.0 else (1.0 - since / DECAY_MS).coerceIn(0.0, 1.0)
        val loud = (0..HOLD_MS / 20).maxOf { rmsFrac(data, pos - 20 * it) }
        return (POSES * (0.50 * loud + 0.45 * beat) / 0.85).roundToInt().coerceIn(0, POSES)
    }

    override fun paint(g: Gray8, r: Rect, data: VizData?, posMs: Long): Rect {
        val a = inner(r, g, "Viz.Pulse")
        g.fillRect(r, Level.BG)
        val m = Geo(a)
        paintPulse(g, m, data, posMs)
        return m.box
    }

    /** Pulse at the song's place [pos] into [g]: the strip cleared, the rule, the band at [pose]'s size and level — what the
     *  glasses' program draws at that place, there moved behind the plane by the pose's depth (`MusicMotion.PulseSet`), and the
     *  phone's frames ([paint]), flat. */
    fun paintPulse(g: Gray8, m: Geo, data: VizData?, pos: Long) = paintPose(g, m, pose(data, pos))

    /** Pose [q] into [g], the whole picture moved [dx] px (the rehearsal's lens at a step). */
    fun paintPose(g: Gray8, m: Geo, q: Int, dx: Int = 0) {
        g.fillRect(m.a, Level.BG)
        g.fillRect(m.rule(dx), Level.of(RULE_LV))
        g.fillRect(m.band(q, dx), Level.of(m.level(q)))
    }
}

// ====================================================================== the band groups' pose

/**
 * A band group's pose — the bass, the mids or the highs of the 24 log bands — from the band frames alone: the one function
 * the phone's frames and a glasses' table read for a picture that swells with a group. Pulse's form ([PulseViz.pose]) with
 * the group in place of the envelope: the loudness part is the group's loudest band under the bars' gravity
 * ([BarsViz.gravity]: it rises at once and falls [BarsViz.FALL_PER_S] levels a second), held over Pulse's [PulseViz.HOLD_MS]
 * (the greatest gravity of the frames in it), the hit part decays over [DECAY_MS]
 * from the group's last hit ([hitAt]). Pure: a pose is a function of (data, group, pos) alone. Every number here is
 * modeled — a guess to tune on the strips — and they are kept together.
 */
object GroupPose {
    /** Each group's bands of `audio/viz.py`'s 24 log bands: the bass ([BASS]) about 40–256 Hz, the mids 256–1,637 Hz, the
     *  highs 1,637–10,474 Hz (modeled from viz.py's band edges). */
    val GROUPS: List<IntRange> = listOf(0..7, 8..15, 16..23)
    const val BASS = 0
    /** The poses past the rest, Pulse's: one easing table draws them exactly where every field moves a whole step a pose. */
    const val POSES = PulseViz.POSES
    /** A hit: the group's loudest band rises at least this many levels from one band frame to the next… */
    const val HIT_RISE = 4
    /** …and no frame in this long before it rose so — so two hits are never nearer than this (under three a second). */
    const val HIT_GAP_MS = 350L
    /** The hit part decays over this long after its frame's start (Pulse's swell's). */
    const val DECAY_MS = 250.0
    /** The pose's mix: the loudness part's weight, the hit part's, and the most they sum to that is the peak (Pulse's). */
    const val LOUD_W = 0.50
    const val HIT_W = 0.45
    const val PEAK_SUM = 0.85

    /** Group [group]'s pose, 0 (the rest) to [POSES] (the peak), at the song's place [pos]. */
    fun pose(data: VizData?, group: Int, pos: Long): Int {
        if (data == null || data.frameCount <= 0 || data.bands <= 0 || pos < 0) return 0
        val g = GROUPS[group]
        val f = frameOf(data, pos)
        // the greatest gravity over the frames of the last HOLD_MS (Pulse's hold): the loudness rises at once and falls no
        // sooner, so a held note whose loudest band wobbles a level on a pose's edge does not flip the pose frame to frame
        val loud = (0..PulseViz.HOLD_MS * fps(data) / 1000).maxOf { k -> BarsViz.gravity(data, f - k.toInt(), g.first, g.last + 1, BarsViz.FALL_PER_S / fps(data)) / 15.0 }
        val since = sinceHit(data, group, pos)
        val hit = if (since < 0) 0.0 else (1.0 - since / DECAY_MS).coerceIn(0.0, 1.0)
        return (POSES * (LOUD_W * loud + HIT_W * hit) / PEAK_SUM).roundToInt().coerceIn(0, POSES)
    }

    /** The ms from group [group]'s last hit (at its frame's start) to [pos], looked for over the [DECAY_MS] before [pos] (an
     *  older hit adds nothing to a pose); −1: none there. */
    fun sinceHit(data: VizData, group: Int, pos: Long): Long {
        val fps = fps(data)
        val f = frameOf(data, pos)
        for (k in 0..ceil(DECAY_MS * fps / 1000.0).toInt()) {
            val h = f - k
            if (h < 0) break
            val ms = pos - h * 1000L / fps
            if (ms > DECAY_MS) break
            if (hitAt(data, group, h)) return ms
        }
        return -1
    }

    /** Whether band frame [f] is a hit of group [group]: its loudest band rises [HIT_RISE] levels or more from frame f − 1 (before
     *  the track is silence), and no frame in the [HIT_GAP_MS] before it rose so. A group that rises more often than that shows
     *  its loudness alone until a rise stands clear of the one before it. */
    fun hitAt(data: VizData, group: Int, f: Int): Boolean {
        if (!rises(data, group, f)) return false
        val gap = ceil(HIT_GAP_MS * fps(data) / 1000.0).toInt()
        return (1 until gap).none { rises(data, group, f - it) }
    }

    private fun rises(d: VizData, group: Int, f: Int): Boolean = f >= 0 && loudest(d, group, f) - loudest(d, group, f - 1) >= HIT_RISE
    private fun loudest(d: VizData, group: Int, f: Int): Int = GROUPS[group].maxOf { levelAt(d, f, it) }
    private fun fps(d: VizData): Int = if (d.fps > 0) d.fps else 20
    private fun frameOf(d: VizData, pos: Long): Int = (pos * fps(d) / 1000).toInt()
}

// ====================================================================== Meter

/**
 * Two horizontal VU bars over a scale of 12 blocks, the lower one lagging the upper by [LAG_MS] so the pair moves like a stereo
 * meter without the data carrying two channels (the envelope is mono — `MUSIC.md` §6.4 — and inventing a second channel would be
 * a decoration pretending to be a measurement; the lag is stated as what it is).
 *
 * ONE look across the ladder. The scale's twelve unlit blocks and their 2-px
 * seams stand still; each bar's fill lights the blocks from the left to its true width (the RMS level of its 20-ms slot, of 15,
 * of the scale's width), ending mid-block, and the seams stay dark through the lit part; each bar's peak tick ([TICK_W] px at
 * [TICK_LV]), whole on top, has its right edge on the held peak ([peakFrac]: the loudest of the last 1.2 s, each slot decayed by
 * its age), so it holds and then falls while the fill drops at once. At stage 5 the glasses play exactly this
 * (`MusicMotion.MeterSet`: two fills, each a DRAW whose width follows a table, the first over the unlit level under the whole
 * box; one mask drawn once a stretch that cuts the seams and the air row; two ticks, each moved by one); this paint is the
 * window's truth there and the phone's frames wherever the glasses do not play it.
 */
object MeterViz : VizRenderer {
    override val name = "Meter"

    /** At full scale the two fills cover the scale's rows (a third of the strip's height); at rest the unlit blocks — the eye
     *  needs them to know how loud "loud" is. */
    override val inkBudget = 0.36

    const val BLOCKS = 12
    const val SEAM = 2
    const val LAG_MS = 20L
    /** The tick's width: one step of the damage grid, narrow enough to read as a mark on the fill's head. */
    const val TICK_W = 4
    /** The levels (0..15): the unlit blocks, the fill, the tick. */
    const val SCALE_LV = 1
    const val FILL_LV = 8
    const val TICK_LV = 12

    /** Peak hold falls to zero over 60 slots = 1.2 s. */
    private const val PEAK_SLOTS = 60

    /** The meter in the strip [a] (inside the 4x2 grid): two bars [barH] tall with one bar of air between, centred; twelve
     *  blocks of [bw] with [SEAM]-px seams, the scale [w] wide from [a]'s left. */
    class Geo(val a: Rect) {
        val barH = maxOf(Geometry.Y_STEP, Geometry.snapY(a.h / 6))
        val top = a.y + Geometry.snapY((a.h - 3 * barH) / 2)
        val bw = (a.w - (BLOCKS - 1) * SEAM) / BLOCKS
        val w = BLOCKS * bw + (BLOCKS - 1) * SEAM
        /** The top row of bar [i] (0 the upper, 1 the lower). */
        fun y(i: Int): Int = top + 2 * i * barH
        /** Bar [i]'s row: the scale's width, [barH] tall — what its fill and its tick are clipped to. */
        fun row(i: Int): Rect = Rect(a.x, y(i), w, barH)
        /** The eleven seams' first columns, from the scale's left. */
        val seams: List<Int> get() = (1 until BLOCKS).map { k -> k * (bw + SEAM) - SEAM }
        /** What the meter can light: the same rect at every place. */
        val box: Rect get() = Rect(a.x, top, a.w, 3 * barH)
        /** Bar [i]'s fill at the song's place [pos], px from the scale's left. */
        fun fill(d: VizData?, i: Int, pos: Long): Int = Math.round(rmsFrac(d, pos - i * LAG_MS) * w).toInt()
        /** Bar [i]'s held peak at [pos], px from the scale's left (the tick's right edge; 0: no tick). */
        fun peak(d: VizData?, i: Int, pos: Long): Int = Math.round(peakFrac(d, pos - i * LAG_MS) * w).toInt()
    }

    override fun paint(g: Gray8, r: Rect, data: VizData?, posMs: Long): Rect {
        val a = inner(r, g, "Viz.Meter")
        g.fillRect(r, Level.BG)
        val m = Geo(a)
        paintMeter(g, m, data, posMs)
        return m.box
    }

    /** The meter at the song's place [pos] into [g] — the strip cleared, each bar's row at the unlit level, its fill over it,
     *  the seams cut through both, its tick whole on top: what the glasses' program draws at that place (`MusicMotion.MeterSet`:
     *  the fills, the mask, the ticks) and the phone's frames ([paint]). */
    fun paintMeter(g: Gray8, m: Geo, data: VizData?, pos: Long) {
        g.fillRect(m.a, Level.BG)
        for (i in 0..1) {
            val r = m.row(i); val y = r.y
            g.fillRect(r, Level.of(SCALE_LV))
            val f = m.fill(data, i, pos)
            if (f > 0) g.fillRect(m.a.x, y, f, m.barH, Level.of(FILL_LV))
            for (x in m.seams) g.fillRect(m.a.x + x, y, SEAM, m.barH, Level.BG)
            val p = m.peak(data, i, pos)
            if (p > 0) { val x0 = maxOf(m.a.x, m.a.x + p - TICK_W); g.fillRect(x0, y, m.a.x + p - x0, m.barH, Level.of(TICK_LV)) }
        }
    }

    /** The loudest of the last 1.2 s, each slot decayed by its age — the same look-back shape as the spectrum's gravity, so
     *  both are pure. */
    internal fun peakFrac(d: VizData?, ms: Long): Double {
        if (d == null || ms < 0) return 0.0
        var best = 0.0
        for (k in 0..PEAK_SLOTS) {
            val at = ms - k * 20L
            if (at < 0) break
            val v = rmsFrac(d, at) - k.toDouble() / PEAK_SLOTS
            if (v > best) best = v
        }
        return best.coerceIn(0.0, 1.0)
    }
}

// ====================================================================== Depth spectrum

/**
 * Depth spectrum: the bass, the mids and the highs ([GroupPose.GROUPS]) as three of Pulse's bands side by side, bass on the
 * left — the strip cut in three as the bars cut it for three ([MusicMotion.BarsGeo.cell]) and in each third Pulse's band
 * exactly ([PulseViz.Geo] of that third: its nine poses, level 4 at rest to 12 at the peak, the peak's width cut to the
 * ink promise over the third), with no rule under it. Each band's pose is its group's ([GroupPose.pose]: its loudness under
 * the bars' gravity and its last hit), so each swells on its own group alone. At stage 5 the glasses play exactly this
 * (`MusicMotion.DepthSet`: a track a band, each on its own table), each band [MusicMotion.pulseBack] behind the plane at its
 * pose — 8 px a side at rest, at the plane at the peak; this paint is the window's truth there, flat at the plane, and the
 * phone's frames wherever the glasses do not play it (one look across the ladder).
 *
 * The returned rect is the three peak bands' box on the grid — the same at every place.
 */
object DepthViz : VizRenderer {
    override val name = "Depth spectrum"

    /** Pulse's promise: each band's peak is cut to it over its third, so the three at the peak together are under it (0.311
     *  of a 608x48 strip, 0.244 of 608x64, modeled), whatever the bands do. */
    override val inkBudget = 0.32

    /** Depth spectrum in the strip [a] (inside the 4x2 grid): the thirds ([cells]) and Pulse's band in each ([bands]). */
    class Geo(val a: Rect) {
        val cells: List<Rect> = MusicMotion.BarsGeo(a, GroupPose.GROUPS.size, false).let { g -> GroupPose.GROUPS.indices.map { g.cell(it) } }
        val bands: List<PulseViz.Geo> = cells.map { PulseViz.Geo(it) }
        /** What the three can light: their peak bands, on the grid — the same rect at every place. */
        val box: Rect = bands.map { it.band(PulseViz.POSES) }.reduce { x, y -> x.union(y) }.let { r ->
            val x0 = Geometry.snapX(r.x); val y0 = Geometry.snapY(r.y)
            Rect(x0, y0, Geometry.snapX(r.right + Geometry.X_STEP - 1) - x0, Geometry.snapY(r.bottom + Geometry.Y_STEP - 1) - y0)
        }
    }

    /** Each group's pose at the song's place [pos] (the one function the phone's frames and the glasses' tables read). */
    fun poses(data: VizData?, pos: Long): IntArray = IntArray(GroupPose.GROUPS.size) { GroupPose.pose(data, it, pos) }

    override fun paint(g: Gray8, r: Rect, data: VizData?, posMs: Long): Rect {
        val a = inner(r, g, "Viz.Depth spectrum")
        g.fillRect(r, Level.BG)
        val m = Geo(a)
        paintDepth(g, m, data, posMs)
        return m.box
    }

    /** Depth spectrum at the song's place [pos] into [g]: the strip cleared, each band at its group's pose — what the glasses'
     *  program draws at that place (there each band behind the plane by its own pose's depth) and the phone's frames, flat. */
    fun paintDepth(g: Gray8, m: Geo, data: VizData?, pos: Long) = paintPoses(g, m, poses(data, pos))

    /** The poses [q] (a group each) into [g], band i moved [dx] (i) px (the rehearsal's lens at a step). */
    fun paintPoses(g: Gray8, m: Geo, q: IntArray, dx: (Int) -> Int = { 0 }) {
        g.fillRect(m.a, Level.BG)
        for ((i, b) in m.bands.withIndex()) g.fillRect(b.band(q[i], dx(i)), Level.of(b.level(q[i])))
    }
}

// ====================================================================== Speaker ring

/**
 * A speaker seen from the front at the strip's centre — three concentric oval rings, the innermost filled (its cap) — small,
 * dim and (on the glasses) 8 px a side behind the plane at rest, widening, brightening and coming to the plane on each hit of
 * the bass: the pose is the bass group's ([GroupPose.pose] of [GroupPose.BASS], the one function the phone's frames and the
 * glasses' table read).
 *
 * ONE record ([Geo.record]: [paintRings] at the peak's size) scaled DOWN by the engine's nearest maps (`FIRMWARE.md` §7.5: output
 * column c of a drawn width W takes source column ⌊(2c + 1)·w / (2W)⌋; §6.6: rows alike; the centre anchors) and drawn through
 * the level table (§5.4: a source level s at s·lvl / 15). The drawn width and height, the level and the per-lens shift are each
 * affine in the pose, so ONE easing table moves them all to exact pixels (`MusicMotion.RingSet`). This paint is the window's
 * truth at stage 5, flat at the plane (the depth is the lane's alone), and the phone's frames wherever the glasses do not play
 * it: the same maps, one picture across the ladder.
 *
 * The rings are bands of the oval's normalized radius (a circle's rings stretched to the oval), so each keeps its share of the
 * oval at every size and stays a whole stroke at rest (a fixed-px pen breaks into dashes there: modeled maps). Every number here
 * is a tunable guess, kept together.
 */
object RingViz : VizRenderer {
    override val name = "Speaker ring"

    /** The peak is the most ink of the nine poses: 0.250–0.302 over Music Mode's strips and `VizTest`'s (measured on the paint at
     *  every pose by `MusicRingTest.everyPromiseOfThePictureHoldsAtTheNinePoses`, which prints it), in the band the others sit in. */
    override val inkBudget = 0.32

    /** The poses past the rest: the bass group's ([GroupPose.POSES]), one px a side of depth each (`MusicMotion.pulseBack`). */
    const val POSES = GroupPose.POSES
    /** The rings, outside in — the rim, the cone's ring and the cap (filled) — each a closed range of the oval's normalized radius. */
    val RINGS: List<ClosedFloatingPointRange<Double>> = listOf(0.82..1.0, 0.50..0.66, 0.0..0.30)
    /** The peak's width as a share of the strip's: an oval half the strip wide read as a small mark and lit a fifth of it. */
    const val WIDTH_SHARE = 2.0 / 3
    /** Rows clear above and below the peak. */
    const val MARGIN_ROWS = 2
    /** The rest's height as a share of the peak's (the width's share follows it, so the oval keeps its shape). */
    const val REST_SHARE = 1.0 / 3
    /** The level at rest (Pulse's); [POSES] steps up at the peak (12). */
    const val REST_LV = 4

    /** The ring in the strip [a] (inside the 4x2 grid): the record's size ([rw] × [rh], the peak's) and each pose's drawn size,
     *  centred on the strip as the engine's centre anchors place a scaled record. */
    class Geo(val a: Rect) {
        val rw = maxOf(Geometry.X_STEP, Geometry.snapX((a.w * WIDTH_SHARE).toInt()))
        val rh = maxOf(Geometry.Y_STEP, a.h - 2 * MARGIN_ROWS)
        /** The rows and the px a pose adds, whole steps, so one table draws them exactly. */
        val aH = (rh * (1 - REST_SHARE) / POSES).roundToInt()
        val hRest = rh - POSES * aH
        val aW = (rw * (1 - hRest.toDouble() / rh) / POSES).roundToInt()
        val wRest = rw - POSES * aW
        /** The record's top-left at the plane, the strip's centre. */
        val x0 = a.x + (a.w - rw) / 2
        val y0 = a.y + (a.h - rh) / 2
        fun w(q: Int): Int = wRest + aW * q
        fun h(q: Int): Int = hRest + aH * q
        fun level(q: Int): Int = REST_LV + q
        /** The record: every ring at level 15, the peak's size. */
        val record: Gray8 by lazy { Gray8(rw, rh).also { paintRings(it, RINGS.indices) } }
        /** The ring drawn at pose [q] moved [dx] px: where the centre anchors put a [rw] × [rh] source drawn [w] × [h]. */
        fun drawn(q: Int, dx: Int = 0): Rect = Rect(x0 + dx + ((rw - w(q)) shr 1), y0 + ((rh - h(q)) shr 1), w(q), h(q))
        /** What the ring can light: the peak, on the grid — the same rect at every place. */
        val box: Rect get() = drawn(POSES).let { r ->
            val x = Geometry.snapX(r.x); val y = Geometry.snapY(r.y)
            Rect(x, y, Geometry.snapX(r.right + Geometry.X_STEP - 1) - x, Geometry.snapY(r.bottom + Geometry.Y_STEP - 1) - y)
        }
    }

    /** The rings [rings] (indices of [RINGS]) at level 15 into the whole of [g]: a pixel is lit where its centre's normalized
     *  radius lies in one of them — a function of the rings and the size alone. */
    fun paintRings(g: Gray8, rings: Iterable<Int>) {
        val bands = rings.map { RINGS[it] }
        val hw = g.w / 2.0; val hh = g.h / 2.0
        for (y in 0 until g.h) for (x in 0 until g.w) {
            val nx = (x + 0.5 - hw) / hw; val ny = (y + 0.5 - hh) / hh
            val r = kotlin.math.sqrt(nx * nx + ny * ny)
            if (bands.any { r in it }) g[x, y] = Level.of(15)
        }
    }

    /** THE pose at the song's place [pos]: the bass group's, 0 (rest) .. [POSES] (peak). */
    fun pose(data: VizData?, pos: Long): Int = GroupPose.pose(data, GroupPose.BASS, pos)

    override fun paint(g: Gray8, r: Rect, data: VizData?, posMs: Long): Rect {
        val a = inner(r, g, "Viz.SpeakerRing")
        g.fillRect(r, Level.BG)
        val m = Geo(a)
        paintRing(g, m, data, posMs)
        return m.box
    }

    /** The ring at the song's place [pos] into [g] — what the glasses' program draws there (moved behind the plane by the pose's
     *  depth, `MusicMotion.RingSet`) and the phone's frames ([paint]), flat. */
    fun paintRing(g: Gray8, m: Geo, data: VizData?, pos: Long) = paintPose(g, m, pose(data, pos))

    /** Pose [q] into [g], moved [dx] px (the rehearsal's lens at a step): the strip cleared, the record drawn at the pose's size by
     *  the engine's maps through its level, clipped to the strip. */
    fun paintPose(g: Gray8, m: Geo, q: Int, dx: Int = 0) {
        g.fillRect(m.a, Level.BG)
        val rec = m.record
        val d = m.drawn(q, dx); val lv = m.level(q)
        for (r in 0 until d.h) {
            val y = d.y + r
            if (y < m.a.y || y >= m.a.bottom) continue
            val sr = ((2 * r + 1) * m.rh) / (2 * d.h)
            for (c in 0 until d.w) {
                val x = d.x + c
                if (x < m.a.x || x >= m.a.right) continue
                val s = Pack.level(rec[((2 * c + 1) * m.rw) / (2 * d.w), sr])
                g[x, y] = Level.of(s * lv / 15)
            }
        }
    }
}

// ====================================================================== Rain in tempo

/**
 * Rain in tempo (`MUSIC.md` §14.2 C): Matrix's rain falling through the strip on the track's kept beats — loud, a fall on
 * every one, and so faster; quiet, on every other and slower; a track with no beats at all paced by its loudness. ONE
 * function places every column's head at a song's place ([e], then [heads]): the glasses draw those heads as glyphs
 * (`MusicMotion.RainSet`: one GLYPHS RAIN track, `FIRMWARE.md` §7.6, on a table of [e]), the phone as solid streaks
 * ([paint]) — the same heads from the same seed. A fall is one tooth of [e], 0 → 4096: the heads enter at the top and
 * leave at the bottom, the fall's last step drained (at 4096 every head is past the strip, §7.6). Pure: a function of
 * (data, pos) alone. Every number here is modeled — a guess to tune on the strips — and they are kept together.
 */
object RainViz : VizRenderer {
    override val name = "Rain in tempo"
    /** Pulse's promise (the band every visualizer sits in): the streaks a quarter of each column's pitch wide. */
    override val inkBudget = 0.32

    /** A column's pitch and a cell's rows: 4 cell rows in his 352's 48-row strip, 38 columns across its 608 px. */
    const val CW = 16
    const val CH = 12
    /** Cells a column lights (its head and the trail behind it), and their levels: the head's, fading to the tail's. */
    const val TRAIL = 4
    const val HEAD_LV = 15
    const val TAIL_LV = 3
    /** Steps a lit cell keeps its glyph (the glasses'; §7.6's ⌊t / flicker⌋). */
    const val FLICKER = 2
    /** The heads' seed (the glasses' h0): a constant of ours (any u16 serves), no tag mixed, so both eyes and the phone
     *  draw the same columns. */
    const val SEED = 0x5241
    /** A kept swell starts a fall where the loudness is at least this (of full scale); below it, every other one does. */
    const val LOUD = 0.5
    /** A fall runs to the next start, this long at most; then the strip is dark until the next. */
    const val FALL_MAX_MS = 2_000L
    /** Each fall's last place is drained (every head past the strip): one step's place at least — a step's place is at most
     *  34 ms from the one before (P 34 ticks = 33.2 ms, rounded to the ms) — so a stretch can end on it (`RainSet`). */
    const val DRAIN_MS = 34L
    /** No beats in the whole track: a fall every [QUIET_MS] in quiet passages to every [BUSY_MS] at full scale; none in
     *  silence (the next look [BUSY_MS] later). */
    const val QUIET_MS = 1_600L
    const val BUSY_MS = 600L
    /** The phone's streak in each column: px wide, centred; and the resting form's mark at each column's top, its level. */
    const val STREAK_W = 4
    const val REST_LV = 2
    /** The glyph codes (Matrix's noise set's: hex digits) and the glyphs' box inside a cell, px. */
    val CODES: IntArray = "0123456789ABCDEF".map { it.code }.toIntArray()
    const val GLYPH_W = 8
    const val GLYPH_H = 10

    /** The rain in the strip [a] (on the 4x2 grid): [cols] columns of [CW] centred from [x0], [rows] = ⌈h / [CH]⌉ cell rows
     *  (§7.6's R), the columns' start offsets spread over [spread] + 1 rows (the last row and the trail: a head starts
     *  up to that far above the strip and so falls that much faster). */
    class Geo(val a: Rect) {
        val cols = minOf(128, a.w / CW)
        val rows = (a.h + CH - 1) / CH
        val spread = rows + TRAIL
        val x0 = a.x + (a.w - cols * CW) / 2
        init { if (cols < 1) throw LintError("Rain in tempo's strip $a is narrower than one $CW-px column") }
        fun x(c: Int): Int = x0 + c * CW
        fun y(r: Int): Int = a.y + r * CH
    }

    /** The loudness at [pos]: the greatest 20-ms slot of the last [PulseViz.HOLD_MS] (Pulse's hold), so a swell on a slot's edge
     *  reads alike. */
    private fun loud(d: VizData, pos: Long): Double = (0..PulseViz.HOLD_MS / 20).maxOf { rmsFrac(d, pos - 20L * it) }

    /** The first whole ms at or after K5's swell [i] (its tick ·1000/1024, as `VizData.sinceSwell` compares). */
    private fun swellMs(d: VizData, i: Int): Long = (d.pulseSwells[i] * 1_000L + 1_023L) / 1_024L
    private fun kept(d: VizData, i: Int): Boolean = i % 2 == 0 || loud(d, swellMs(d, i)) >= LOUD

    /** The fall under way at [pos]: its start and the next start (ms; [Long.MAX_VALUE] none). Null before the first start
     *  and with no data. Starts are K5's kept swells ([VizData.pulseSwells], three a second at most), every one where
     *  the loudness is at least [LOUD] and else every other by its place in K5's list; with no swell in the whole track, the
     *  starts of [beatlessFalls] (walked once per data: [VizData.beatlessFalls]), searched as the swells are. */
    fun fallAt(d: VizData?, pos: Long): Pair<Long, Long>? {
        if (d == null) return null
        val s = d.pulseSwells
        if (s.isNotEmpty()) {
            var lo = 0; var hi = s.size - 1; var i = -1
            while (lo <= hi) { val m = (lo + hi) ushr 1; if (swellMs(d, m) <= pos) { i = m; lo = m + 1 } else hi = m - 1 }
            while (i >= 0 && !kept(d, i)) i--
            if (i < 0) return null
            var j = i + 1
            while (j < s.size && !kept(d, j)) j++
            return swellMs(d, i) to (if (j < s.size) swellMs(d, j) else Long.MAX_VALUE)
        }
        if (d.rmsCount <= 0) return null
        val f = d.beatlessFalls
        var lo = 0; var hi = f.size - 1; var i = -1
        while (lo <= hi) { val m = (lo + hi) ushr 1; if (f[m] <= pos) { i = m; lo = m + 1 } else hi = m - 1 }
        return if (i < 0) null else f[i] to (if (i + 1 < f.size) f[i + 1] else Long.MAX_VALUE)
    }

    /** A track with no beats: its fall starts (ms, rising), walked from the track's start — a start every [QUIET_MS]..[BUSY_MS]
     *  by the loudness there, none in silence (the next look [BUSY_MS] later). Made once per data ([VizData.beatlessFalls]). */
    fun beatlessFalls(d: VizData): LongArray {
        val out = ArrayList<Long>()
        val end = d.rmsCount * 20L
        var t = 0L
        while (t < end) {
            val l = loud(d, t)
            if (l > 0.0) out += t
            t += if (l > 0.0) Math.round(QUIET_MS - (QUIET_MS - BUSY_MS) * l) else BUSY_MS
        }
        return out.toLongArray()
    }

    /** THE rain at the song's place [pos] (the one function, read by the phone's frames and the glasses' table alike): the
     *  heads' ease 0..4096 — a fall's tooth from its start, over its length ([FALL_MAX_MS] at most) less [DRAIN_MS], then
     *  4096 (drained) until the next start; 4096 with no fall. */
    fun e(d: VizData?, pos: Long): Int {
        val (s, n) = fallAt(d, pos) ?: return 4096
        val rise = minOf(n - s, FALL_MAX_MS) - DRAIN_MS
        val k = pos - s
        return if (k < rise) (4096L * k / rise).toInt() else 4096
    }

    /** Each column's head row at the ease [e] (§7.6: o_c = H2(seed, c) mod (spread + 1), head_c = −o_c + (((R + o_c + trail)·e) >> 12)). */
    fun heads(g: Geo, e: Int): IntArray = IntArray(g.cols) { c ->
        val o = wm.damage.core.sim.EffectsSim.umod(wm.damage.core.sim.EffectsSim.h2(SEED, c), g.spread + 1)
        -o + (((g.rows + o + TRAIL) * e) shr 12)
    }

    /** A lit cell's level u rows behind its head (§7.6's L_u at the segment's level 15). */
    fun level(u: Int): Int = if (TRAIL == 1) HEAD_LV else (HEAD_LV * (TRAIL - 1 - u) + TAIL_LV * u) / (TRAIL - 1)

    override fun paint(g: Gray8, r: Rect, data: VizData?, posMs: Long): Rect {
        val a = inner(r, g, "Viz.Rain")
        g.fillRect(r, Level.BG)
        paintStreaks(g, Geo(a), data, posMs)
        return a
    }

    /** The phone's rain at [pos] into [g]: the strip cleared, each column's mark at its top ([REST_LV], the resting form),
     *  then each lit cell a solid [STREAK_W]-px box at its level — the glasses' heads, no glyphs. */
    fun paintStreaks(g: Gray8, m: Geo, data: VizData?, pos: Long) {
        g.fillRect(m.a, Level.BG)
        val sx = (CW - STREAK_W) / 2
        for (c in 0 until m.cols) g.fillRect(Rect(m.x(c) + sx, m.a.y, STREAK_W, 1), Level.of(REST_LV))
        val h = heads(m, e(data, pos))
        for (c in 0 until m.cols) for (r in maxOf(0, h[c] - TRAIL + 1)..minOf(m.rows - 1, h[c])) {
            val cell = Rect(m.x(c) + sx, m.y(r), STREAK_W, CH).intersect(m.a) ?: continue
            g.fillRect(cell, Level.of(level(h[c] - r)))
        }
    }

    /** The glasses' glyphs, code → its picture at level 15 (a source 0 never drawn, §7.6): Matrix's hex digits in a
     *  seven-segment form of ours, [GLYPH_W]×[GLYPH_H] with 2-px strokes, centred across the cell and one row down (the
     *  glyph is drawn at its cell's corner, clipped to the cell). Ours, not a face's, so every rig draws what the glasses do. */
    fun glyphs(): Map<Int, wm.damage.core.wire.TextureCache.Image> {
        // segments a (top), b (upper right), c (lower right), d (bottom), e (lower left), f (upper left), g (middle) of 0..F
        val segs = listOf("abcdef", "bc", "abged", "abgcd", "fgbc", "afgcd", "afgedc", "abc", "abcdefg", "abcdfg",
            "abcefg", "cdefg", "adef", "bcdeg", "adefg", "aefg")
        val left = (CW - GLYPH_W) / 2
        val w = left + GLYPH_W; val h = 1 + GLYPH_H
        val mid = (GLYPH_H - 2) / 2
        return CODES.withIndex().associate { (k, code) ->
            val px = ByteArray(w * h)
            fun box(x: Int, y: Int, bw: Int, bh: Int) { for (yy in y until y + bh) for (xx in x until x + bw) px[(1 + yy) * w + left + xx] = 15 }
            for (s in segs[k]) when (s) {
                'a' -> box(0, 0, GLYPH_W, 2); 'g' -> box(0, mid, GLYPH_W, 2); 'd' -> box(0, GLYPH_H - 2, GLYPH_W, 2)
                'f' -> box(0, 0, 2, mid + 2); 'b' -> box(GLYPH_W - 2, 0, 2, mid + 2)
                'e' -> box(0, mid, 2, GLYPH_H - mid); 'c' -> box(GLYPH_W - 2, mid, 2, GLYPH_H - mid)
            }
            code to wm.damage.core.wire.TextureCache.Image(w, h, px)
        }
    }
}
