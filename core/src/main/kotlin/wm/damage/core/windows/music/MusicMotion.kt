package wm.damage.core.windows.music

import wm.damage.core.geom.Geometry
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.gfx.Pack
import wm.damage.core.motion.Motion
import wm.damage.core.motion.MotionProgram
import wm.damage.core.shell.LaneAt
import wm.damage.core.shell.LanePlan
import wm.damage.core.shell.LaneSpec
import wm.damage.core.shell.WindowLanes
import wm.damage.core.wire.TextureCache

/**
 * Music's motion update (`MUSIC.md` §14.2 A): the progress bar as a
 * continuous fill the glasses grow a pixel at a time on their own clock, and THE one place the song's place a step shows
 * is worked out.
 *
 * **The equation** ([heardAt]): the step visible at phone time t shows the song as heard then — `heard(t + dDisp)`, with
 * `heard(x) = position(x) − offset(output)` (`LyricsSync.heardPos`, the per-output `Lyrics offset` row, the one timing
 * knob) and `dDisp` the present's transfer ([DISPLAY_MS]). position(x) is the player's place now carried forward to x
 * while it plays (`MusicPlayer.positionMs` — the sink's own on the playing host; the record's `now` extrapolated on the
 * phone's clock when the PC plays, which carries the two wall clocks' difference uncorrected: the link's journal line
 * measures it). The phone time of a step comes from the chain ([LaneAt.stepOneMs], [LaneAt.stepMs]); the lens's own clock
 * is placed by its PLAY's landing (`WindowLanes.flushDone`), and each later stretch is exactly one stretch on.
 *
 * **The bar** ([barProgram]): one per-lens track over the bar, backdrop the unlit level; one DRAW of a solid record of
 * the bar's width at the lit level, its right edge on the lit boundary, sliding right by the stretch's growth, linear —
 * the record's x on each lens is P0 / P1, so the program is the same bytes for every stretch of a song (no write a
 * stretch: only its PLAY-AFTER, 17 B). The track holds its last pose, so a late chain freezes the bar where it was.
 * The period is chosen so a step moves it at most a pixel ([barPeriod]).
 */
object MusicMotion {
    /** dDisp: a step shows on the panel this long after its tick (the present's transfer, 2–5 ms, measured,
     *  `FIRMWARE.md` §5.3). */
    const val DISPLAY_MS = 3L
    /** The song time a stretch of the bar covers: as many steps as a program allows. */
    const val BAR_STEPS = Motion.MAX_STEPS

    /** The song's place, as heard, at phone time [t] — given the player's place [posNow] at phone time [now], whether it
     *  [playing], and the output's offset [offsetMs]. */
    fun heardAt(t: Long, now: Long, posNow: Long, playing: Boolean, offsetMs: Long): Long =
        LyricsSync.heardPos(if (playing) posNow + (t + DISPLAY_MS - now) else posNow, offsetMs)

    /**
     * The song's place standing still while it plays: the phone's stream waiting for data,
     * or the PC's player buffering (`PlayerCore.follow` maps its BUFFERING to PLAYING). [stalled] is true once the place
     * has not moved for more than [slackMs], counted from where it stopped: a sample that finds it moved by less than the
     * clock since the last one puts the stop there — the song's zero grows by the same amount, so the pump that would see
     * the zero moved past the slack sees the stall first. A place that kept up or jumped (a seek), or not playing, starts
     * the watch again. `MusicGlasses.lanes` asks it at every pump (no lanes while it stands, so the chain ends once and
     * the bar stands); the lane rig asks it too.
     */
    class StillPlace(private val slackMs: Long) {
        private var place = Long.MIN_VALUE
        private var at = 0L
        private var since = 0L
        private var was = false
        fun stalled(now: Long, playing: Boolean, place: Long): Boolean {
            val moved = place - this.place
            since = when {
                !playing || !was || moved < 0 -> now
                moved == 0L -> since
                moved >= now - at -> now
                else -> at + moved
            }
            this.place = place; at = now; was = playing
            return now - since > slackMs
        }
    }

    /** The bar's lit pixels for a song place: [w] · pos / dur, within 0..w (rounded half up). */
    fun litPx(w: Int, posMs: Long, durMs: Long): Int =
        if (durMs <= 0) 0 else ((w.toLong() * posMs.coerceIn(0, durMs) * 2 + durMs) / (2 * durMs)).toInt().coerceIn(0, w)

    /** One step moves the bar a pixel at most: the song time of a pixel in OS ticks (1.024 a ms), within the engine's
     *  periods — 128 (≈ 125 ms) for any song over ≈ a minute on a 500-px bar. */
    fun barPeriod(w: Int, durMs: Long): Int =
        (durMs * 1024 / 1000 / maxOf(1, w)).toInt().coerceIn(Motion.PERIOD_30HZ, 128)

    /** The bar's growth over a stretch, whole pixels: DRAW moves by D·E[j]/4096 with linear E, so D is the stretch's
     *  growth rounded (the error is under half a pixel, put right at the next stretch's start). */
    fun barGrowth(w: Int, durMs: Long, period: Int, steps: Int): Int =
        if (durMs <= 0) 0 else Math.round(w.toDouble() * steps * period * 1000.0 / 1024.0 / durMs).toInt()

    /** The bar's solid lit record: [w]×[h] at level [lit] (0..15). */
    fun barRecord(w: Int, h: Int, lit: Int): Gray8 = Gray8(w, h).also { it.fillRect(Rect(0, 0, w, h), Level.of(lit)) }

    /** The bar's program at [at4] (version 2, OWN, no LAND): [area] nominal at disparity [d]; [unlit] the backdrop's
     *  level; [rec] the lit record ([barRecord], [area]'s size); [grow] px over [steps] steps. P0 / P1: the record's x on
     *  the left / right lens at step 0. */
    fun barProgram(at4: Int, fx: Motion.Effects, rec: Motion.Source.Record, area: Rect, d: Int, unlit: Int, grow: Int, steps: Int): MotionProgram =
        Motion.program2(at4, fx, own = true, records = listOf(rec)) { barTrack(this, rec, area, d, unlit, grow, steps, 0) }

    /** The bar's one track (its programs': [barProgram]'s, and Scope's with the bar): [area] at disparity [d] on
     *  backdrop [unlit], the lit record [rec] drawn [grow] px over [steps] steps from P[[p]] / P[[p] + 1] (its x on the left
     *  / right lens at step 0). */
    fun barTrack(b: Motion.ProgramBuilder, rec: Motion.Source.Record, area: Rect, d: Int, unlit: Int, grow: Int, steps: Int, p: Int) =
        b.track(area.translate(-d, 0), area.translate(d, 0), Motion.Backdrop.Level(unlit)) {
            draw(rec, area.x - d - area.w, area.y, dx = grow, n = steps, xR = area.x + d - area.w,
                prefs = listOf(Motion.Pref(p, Motion.Field.XL), Motion.Pref(p + 1, Motion.Field.XR)))
        }

    /** P0 / P1 for a stretch whose step 1 shows the song at [posMs]: the record placed so its right edge is at the lit
     *  boundary one step before (DRAW's step j is x + D·⌊4096·j / T⌋ / 4096, so step 1 adds D / T). */
    fun barParams(area: Rect, d: Int, posMs: Long, durMs: Long, grow: Int, steps: Int): IntArray {
        val lit = if (durMs <= 0) 0.0 else area.w * posMs.coerceIn(0, durMs).toDouble() / durMs
        val x0 = area.x - area.w + Math.round(lit - grow.toDouble() / steps).toInt()
        return intArrayOf(x0 - d, x0 + d, 0, 0)
    }

    /**
     * The bar's lane set: [bar] the bar's rect as the window painted it (nominal, on the grid); [lit] / [unlit] its two
     * levels (0..15); the song of [durMs]; [key] the window's own (the track, the play state, a seek, the output, the
     * layout); [heard] the equation at a phone time.
     */
    fun barLanes(key: Any, bar: Rect, lit: Int, unlit: Int, durMs: Long, heard: (Long) -> Long): LaneSpec {
        val period = barPeriod(bar.w, durMs)
        val grow = barGrowth(bar.w, durMs, period, BAR_STEPS)
        return LaneSpec(listOf(key, bar, lit, unlit, durMs), listOf(bar), period, BAR_STEPS, BAR_TRACKS, listOf(barRecord(bar.w, bar.h, lit))) { at: LaneAt ->
            val rec = at.statics[0]
            LanePlan(barProgram(at.at4, at.fx, rec, bar, at.d, unlit, grow, at.steps),
                barParams(bar, at.d, heard(at.stepOneMs), durMs, grow, at.steps))
        }
    }

    /** The bar's own tracks' segments: one track, one DRAW. */
    val BAR_TRACKS = listOf(1)

    /** The card's bar in Scope's chain — [rect] as the window painted it (nominal, on the
     *  grid), its [lit] / [unlit] levels (0..15), the song of [durMs]. */
    class BarLane(val rect: Rect, val lit: Int, val unlit: Int, val durMs: Long) {
        val key: List<Any> get() = listOf(rect, lit, unlit, durMs)
    }

    // ------------------------------------------------------------------------------------------- Scope
    /** Scope's period: A4's 30 Hz (`MOTION.md` §6, P = 34). */
    const val SCOPE_PERIOD = Motion.PERIOD_30HZ
    /** How far a stretch's place at step 0 may lie past the anchor its cells were laid for and still use them:
     *  a chain's first stretch is planned again at every pump while its area is written and proven
     *  (its step 1 is "now + 70"), and within this slack its bytes stay the same, so the area is not written again. It
     *  costs [SCOPE_SLACK_MS] / 40 cells a stretch. */
    const val SCOPE_SLACK_MS = 1_000L
    /** `ScopeViz`'s look: a 4-px column every 8 px, one a 40-ms column of the song — the field moves 1 px each 5 ms. */
    private const val MS_PER_PX = ScopeViz.MS_PER_COL / ScopeViz.COL_PITCH
    /** A column's code: 32 + its RMS level (1..15); a level of 0 draws no column and names no cell. */
    private const val CODE0 = 32

    /** Scope's strip [a] as `ScopeViz` draws it: the zero line's centre row, the tallest half-column, the columns across. */
    class ScopeGeo(val a: Rect) {
        init {
            if (a.w < Viz.MIN_W || a.h < Viz.MIN_H || a != Rect(Geometry.snapX(a.x), Geometry.snapY(a.y), Geometry.snapX(a.w), Geometry.snapY(a.h)))
                throw LintError("Scope's lane strip $a is not on the 4x2 grid or under ${Viz.MIN_W}x${Viz.MIN_H}")
        }
        val cy = a.y + Geometry.snapY(a.h / 2)
        val maxHalf = maxOf(Geometry.Y_STEP, Geometry.snapY(a.h / 3))
        val cols = maxOf(1, a.w / ScopeViz.COL_PITCH)
    }

    /** RMS level 1..15 of song column [k] (its two 20-ms slots, the louder), or 0 (silence, before or past the track). */
    fun scopeLevel(d: VizData, k: Long): Int {
        if (k < 0 || 2 * k + 1 > Int.MAX_VALUE) return 0
        return maxOf(0, rmsSlot(d, (2 * k).toInt()), rmsSlot(d, (2 * k + 1).toInt()))
    }

    /** The glyph of level [lv]'s column: the strip's full column height, the column `ScopeViz` draws centred in it at the
     *  body level, its other pixels 0 (not drawn, §7.6). */
    fun scopeGlyph(g: ScopeGeo, lv: Int): TextureCache.Image {
        val h = 2 * g.maxHalf
        val half = heightOf(lv.toDouble(), g.maxHalf)
        val body = Pack.level(Level.BODY).toByte()
        return TextureCache.Image(ScopeViz.COL_W, h, ByteArray(ScopeViz.COL_W * h) { i -> if (i / ScopeViz.COL_W in g.maxHalf - half until g.maxHalf + half) body else 0 })
    }

    /** Song columns a stretch of [steps] lays out (ruling 6): those on the strip at its anchor, and every one that enters
     *  over the stretch and the slack after it, with one to spare at each end for the engine's rounding. */
    private fun scopeSpan(g: ScopeGeo, steps: Int, stepMs: Double): Pair<Int, Int> =
        -g.cols to Math.ceil((SCOPE_SLACK_MS + steps * stepMs) / ScopeViz.MS_PER_COL).toInt() + 1

    /** T from the room (ruling 4): the most steps (≤ 255) whose stretch's cells fit the tables' room an area leaves after
     *  [statics], the font of [glyphs] and the program's own [programBytes] — every column drawn (a loud passage: the worst
     *  case). */
    fun scopeSteps(g: ScopeGeo, statics: List<Gray8>, glyphs: Map<Int, TextureCache.Image>, stepMs: Double, programBytes: Int): Int {
        val cellsMax = (WindowLanes.tableRoom(statics, glyphs, programBytes) - 8 - 4 - 8) / 12      // the table, the alphabet, the list's head
        val t = (Motion.MAX_STEPS downTo 1).firstOrNull { scopeSpan(g, it, stepMs).let { (lo, hi) -> hi - lo + 1 } <= minOf(cellsMax, 512) }
        return t ?: throw LintError("Scope's strip ${g.a} leaves no room for a stretch of one step ($cellsMax cells fit an area)")
    }

    /** The zero line `ScopeViz` draws: [w] × 2 at the faint level. */
    fun scopeLine(w: Int): Gray8 = Gray8(w, Geometry.Y_STEP).also { it.fillRect(Rect(0, 0, w, Geometry.Y_STEP), Level.FAINT) }

    /** One stretch's program (version 2, OWN, no LAND) at [at4] with its tables from [tables4]: the strip [g] at disparity
     *  [d] — first track its background (level 0) and the zero line ([line], a static), the second inside it the columns:
     *  a GLYPHS CELLS list of [cells], offset by P0 / P1 (x on the left / right lens at step 0) and moved by [dx] over the
     *  stretch. With no column (silence, before the track) the list holds one cell of code 32, which draws nothing, so
     *  every stretch has the same shape. With [bar] (the card's, its record [barRec] grown [grow] px) the
     *  program plays first the pass-through over [box] (the two lanes' box on each lens, [WindowLanes.passThrough]) and
     *  last the bar's track ([barTrack], from P2 / P3). */
    fun scopeProgram(at4: Int, tables4: Int, fx: Motion.Effects, line: Motion.Source.Record, font: Motion.Font, g: ScopeGeo, d: Int,
                     cells: List<Pair<Int, Int>>, dx: Int, steps: Int, box: Pair<Rect, Rect>? = null, bar: BarLane? = null,
                     barRec: Motion.Source.Record? = null, grow: Int = 0): MotionProgram {
        val a = g.a
        val alphabet = Motion.Alphabet(tables4 + 2, intArrayOf(CODE0))
        val list = Motion.CellList(tables4 + 3, alphabet, 0, cells.map { (bx, lv) ->
            Motion.Cell(bx, g.cy - g.maxHalf, ScopeViz.COL_W, 2 * g.maxHalf, font, CODE0 + lv, CODE0 + lv)
        }.ifEmpty { listOf(Motion.Cell(a.right - ScopeViz.COL_W, g.cy - g.maxHalf, ScopeViz.COL_W, 2 * g.maxHalf, font, CODE0, CODE0)) })
        val table = Motion.CellTable(tables4, listOf(list))
        return Motion.program2(at4, fx, own = true, records = listOfNotNull(line, barRec)) {
            if (box != null) WindowLanes.passThrough(this, box, steps)
            track(a.translate(-d, 0), a.translate(d, 0), Motion.Backdrop.Level(0)) {
                draw(line, a.x - d, g.cy - Geometry.Y_STEP, n = steps, xR = a.x + d)
            }
            track(a.translate(-d, 0), a.translate(d, 0), Motion.Backdrop.None) {
                cells(table, 0, n = steps, x = 0, dx = dx, xR = 0, dxR = dx, prefs = listOf(Motion.Pref(0, Motion.Field.XL), Motion.Pref(1, Motion.Field.XR)))
            }
            if (bar != null) barTrack(this, barRec!!, bar.rect, d, bar.unlit, grow, steps, 2)
        }
    }

    /**
     * Scope's lane set: Music Mode's strip [strip] (nominal, on the grid) playing
     * the RMS envelope of [data] — `ScopeViz`'s look (4-px columns on an 8-px pitch, the zero line under them)
     * panned left at 200 px/s on the glasses' clock, P 34 and T from the room. Song column k (its 20-ms slots 2k and 2k + 1)
     * stands at the strip's right edge (x = right − 4) when the song is at its **anchor** 40k + 20 — where `ScopeViz`
     * puts the same column — and 1 px further left each 5 ms. A stretch's cells are laid for an anchor on that 40-ms grid at
     * or before its place at step 0, kept while later plans stay within [SCOPE_SLACK_MS] of it (the planner's one state);
     * the place past the anchor rides in P0 / P1. [heard] is the song as heard at a phone time ([heardAt]).
     *
     * With [bar] the card's bar is the set's second lane — its track
     * in the same programs at P 34 (it still moves at most a pixel a step), placed by P2 / P3 — under the pass-through over
     * the two lanes' box, so the lyrics and the peek between them reach the panel at the next step.
     */
    fun scopeLanes(key: Any, strip: Rect, data: VizData, bar: BarLane? = null, heard: (Long) -> Long): LaneSpec {
        val g = ScopeGeo(strip)
        val line = scopeLine(strip.w)
        val glyphs = (1..15).associate { (CODE0 + it) to scopeGlyph(g, it) }
        val stepMs = SCOPE_PERIOD * 1000.0 / 1024.0
        val rects = listOfNotNull(strip, bar?.rect)
        val statics = listOfNotNull(line, bar?.let { barRecord(it.rect.w, it.rect.h, it.lit) })
        val tracks = SCOPE_TRACKS + (if (bar != null) BAR_TRACKS else emptyList())
        val steps = scopeSteps(g, statics, glyphs, stepMs, WindowLanes.programBytes(rects.size, tracks))
        val dx = -Math.round(steps * stepMs / MS_PER_PX).toInt()
        val grow = bar?.let { barGrowth(it.rect.w, it.durMs, SCOPE_PERIOD, steps) } ?: 0
        var anchor = Long.MIN_VALUE
        return LaneSpec(listOf(key, strip) + (bar?.key ?: emptyList()), rects, SCOPE_PERIOD, steps, tracks, statics, glyphs) { at: LaneAt ->
            val p0 = Math.round(heard(at.stepOneMs) - at.stepMs)
            if (anchor == Long.MIN_VALUE || p0 < anchor || p0 - anchor >= SCOPE_SLACK_MS)
                anchor = Math.floorDiv(p0 - ScopeViz.MS_PER_COL / 2, ScopeViz.MS_PER_COL) * ScopeViz.MS_PER_COL + ScopeViz.MS_PER_COL / 2
            val kq = (anchor - ScopeViz.MS_PER_COL / 2) / ScopeViz.MS_PER_COL
            val (lo, hi) = scopeSpan(g, at.steps, at.stepMs)
            val cells = (lo..hi).mapNotNull { j -> scopeLevel(data, kq + j).takeIf { it > 0 }?.let { lv -> (strip.right - ScopeViz.COL_W + j * ScopeViz.COL_PITCH) to lv } }
            val x = -Math.round((p0 - anchor).toDouble() / MS_PER_PX).toInt()
            val bp = bar?.let { barParams(it.rect, at.d, heard(at.stepOneMs), it.durMs, grow, at.steps) }
            LanePlan(scopeProgram(at.at4, at.tables4, at.fx, at.statics[0], at.font!!, g, at.d, cells, dx, at.steps, at.box, bar, at.statics.getOrNull(1), grow),
                intArrayOf(x - at.d, x + at.d, bp?.get(0) ?: 0, bp?.get(1) ?: 0))
        }
    }

    /** Scope's own tracks' segments: its strip's background and zero line, then its columns. */
    val SCOPE_TRACKS = listOf(1, 1)

    // ------------------------------------------------------------------------------------------- the Wipe
    /** A line is sung from its stamp to the next, at most this long; after that it
     *  stands whole, as it does when no line follows. */
    const val WIPE_MAX_MS = 8_000L
    /** The not yet sung part's level, of 15: the record is drawn through it (Music Mode's 12 shows as 6, Now Playing's 6 as 3). */
    const val WIPE_DIM = 8
    /** The line records a program shows at most (a segment each on its two tracks, of the engine's 8). */
    const val WIPE_PIECES = 5
    /** A place within this of a line's stamp is that line's start: what the links' rounding and the first PLAY's landing leave. */
    const val WIPE_SNAP_MS = 100L
    /** A first stretch is laid this far ahead — its area is written and proven on the way (doubled after one that was not in
     *  time, so a slow link still gets one) — and sent up to [WIPE_KEEP_MS] after that moment; later, it is laid again (its PLAY
     *  would land past what the kernel lets a first one be late, [WindowLanes.LATE_MS], or too near it). */
    const val WIPE_LEAD_MS = 600L
    const val WIPE_KEEP_MS = WindowLanes.LATE_MS / 2
    /** No stretch is cut shorter than this where it can be helped: the next one's message and area need the time (≈ 1 s). */
    private const val WIPE_MIN_STEPS = 30

    /** One lyric line's time in a stretch: line [i] (−1: before the first) for [n] steps, wiped from [from] (of 4096 of its
     *  ink's width, sung already) to the whole; 4096: it stands whole. */
    class WipePiece(val i: Int, val n: Int, val from: Int)

    /** The current lyric line as a lane: its [rect] as the window paints it (nominal, on the grid), the song's [lines], the
     *  window's own paint of line i alone in a picture of the rect's size ([picture]; −1 and an empty line: what the window
     *  shows there). [key]: everything those follow. The lines' records are kept here, made when first asked for (the loop's). */
    class LineLane(val key: Any, val rect: Rect, val lines: List<LyricsSync.Line>, val picture: (Int) -> Gray8) {
        /** A line's v2 image record, as wide as [rect], and how far right its ink goes (of 4096 of that width). */
        class Pic(val record: ByteArray, val ink: Int)
        private val pics = HashMap<Int, Pic>()
        fun pic(i: Int): Pic = pics.getOrPut(i) {
            val g = picture(i)
            val right = (g.w - 1 downTo 0).firstOrNull { x -> (0 until g.h).any { y -> g.pix[y * g.w + x].toInt() != 0 } } ?: -1
            Pic(wm.damage.core.shell.TextureCacheImage.encode(g), (right + 1) * 4096 / g.w)
        }
        /** The line heard at [pos] (its place in [lines]), the bytes it needs in an area and the room an area has for them, as the
         *  planner counts a stretch that starts with it ([wipePieces]) and once a line: its record, its easing
         *  table and the visualizer strip's tables ([bars]: the bars' or the meter's), each over the most steps a piece of it can have
         *  — from [WIPE_SNAP_MS] before its stamp to its sung end — so the answer is the same at every place in the line. Before the
         *  first line nothing is wiped: no table, and the strip's for the shortest a standing piece is cut to. */
        fun needs(pos: Long, bar: BarLane?, bars: StripSet? = null): Triple<Int, Int, Int> {
            val i = LyricsSync.lineAt(lines, pos + WIPE_SNAP_MS)
            val start = lines.getOrNull(i)?.tMs
            val n = if (start == null) 0 else minOf(Motion.MAX_STEPS,
                Math.round((minOf(lines.getOrNull(i + 1)?.tMs ?: Long.MAX_VALUE, start + WIPE_MAX_MS) - start + WIPE_SNAP_MS) / STEP_MS).toInt())
            val tables = bars?.tableBytes(if (n > 0) n else WIPE_MIN_STEPS) ?: 0
            return Triple(i, pad(pic(i).record.size) + (if (n > 0) pad(2 + 2 * n) else 0) + tables, wipeRoom(bar, bars))
        }
        /** Whether a stretch can show that line; else it is the phone's frames and the visualizer's strip goes on without it. */
        fun fits(pos: Long, bar: BarLane?, bars: StripSet? = null): Boolean = needs(pos, bar, bars).let { (_, bytes, room) -> bytes <= room }
    }

    private fun pad(n: Int) = (n + 3) / 4 * 4
    /** A step at P 34, in ms. */
    private const val STEP_MS = SCOPE_PERIOD * 1000.0 / 1024.0
    private fun wipeStatics(bar: BarLane?, bars: StripSet?) = listOfNotNull(bar?.let { barRecord(it.rect.w, it.rect.h, it.lit) }) + (bars?.statics ?: emptyList())
    /** The Wipe's own tracks' segments: the line's bright track, the bar's and the visualizer strip's; alone, the dim track, then the
     *  bright one (in a set of more than one rect the dim line is the pass-through track's). */
    private fun wipeTracks(bar: BarLane?, bars: StripSet?) = (if (bar != null || bars != null) listOf(WIPE_PIECES) else listOf(WIPE_PIECES, WIPE_PIECES)) +
        (if (bar != null) BAR_TRACKS else emptyList()) + (bars?.tracks ?: emptyList())
    private fun wipeRoom(bar: BarLane?, bars: StripSet?) = WindowLanes.tableRoom(wipeStatics(bar, bars), bars?.glyphs ?: emptyMap(),
        WindowLanes.programBytes(1 + (if (bar != null) 1 else 0) + (if (bars != null) 1 else 0), wipeTracks(bar, bars), WIPE_PIECES))

    /**
     * The lines a stretch shows from the song's place [h] (as heard) at its step 1: the line heard then, then each next one
     * whole while [room] holds them, at most [WIPE_PIECES] and 255 steps. Each change falls on the
     * step nearest its stamp, counted from step 1 (no error adds up). A line is wiped until the next stamp or its cap; past the
     * cap, and before the first line, it stands — that part alone is cut where 255 steps end, never leaving less than
     * [WIPE_MIN_STEPS] for the stretch after. Empty: not even the first one has room.
     */
    fun wipePieces(lines: List<LyricsSync.Line>, h: Long, stepMs: Double, room: (List<WipePiece>) -> Boolean): List<WipePiece> {
        val out = ArrayList<WipePiece>()
        var total = 0
        var i = LyricsSync.lineAt(lines, h + WIPE_SNAP_MS)
        while (out.size < WIPE_PIECES && total < Motion.MAX_STEPS) {
            val place = h + total * stepMs
            val next = lines.getOrNull(i + 1)?.tMs
            val start = lines.getOrNull(i)?.tMs
            val sung = if (start == null) Long.MIN_VALUE else minOf(next ?: Long.MAX_VALUE, start + WIPE_MAX_MS)
            fun until(t: Long) = Math.round((t - h) / stepMs).toInt() - total
            val left = Motion.MAX_STEPS - total
            if (start != null && place < sung - WIPE_SNAP_MS) {
                val n = until(sung)
                val from = if (place - start > WIPE_SNAP_MS) Math.round(4096 * (place - start) / (sung - start)).toInt().coerceIn(1, 4095) else 0
                val p = WipePiece(i, n, from)
                if (n > left || !room(out + p)) break
                out += p; total += n
                if (sung == next) i++
            } else {
                val rest = if (next == null) Int.MAX_VALUE else until(next)
                if (rest <= 0) { i++; continue }
                val n0 = if (rest <= left) rest else if (rest - left >= WIPE_MIN_STEPS) left else rest - WIPE_MIN_STEPS
                // where the bars' tables leave no room for all of it, a line that stands is cut shorter
                // (to [WIPE_MIN_STEPS] at the least) and the stretch ends there
                val n = if (n0 <= 0 || room(out + WipePiece(i, n0, 4096))) n0
                    else (n0 - 1 downTo minOf(n0, WIPE_MIN_STEPS)).firstOrNull { room(out + WipePiece(i, it, 4096)) } ?: n0
                val p = WipePiece(i, n, 4096)
                if (n <= 0 || !room(out + p)) break
                out += p; total += n
                if (n < rest) break
                i++
            }
        }
        return out
    }

    /**
     * The Wipe's lane set: the current line [line], with [bar] the window's bar beside it (null: the card is off). P 34, each
     * stretch as long as its lines ([wipePieces]). Its program: the dim line — on the pass-through over the two lanes' box, or
     * with no bar on its own track over level 0 — and on the next track the same record REVEALed as stored from its left edge
     * over the time it is sung, by an easing table over its INK's width (a short line ends with its time, not before; what was
     * sung before step 1 is there from the start); a line that stands is DRAWn whole; then the bar, grown as in Scope's set;
     * last, with [bars] (the bars, the meter or Pulse), the visualizer's strip as in [stripLanes] — one
     * set, its tables counted in the room, a standing piece shortened before the line is left to the phone ([LineLane.fits]).
     *
     * The planner's one state is the stretch laid last: its place at step 1 ([h0]) and its lines. A plan within half
     * [WIPE_SNAP_MS] of it keeps it, so the same stretch asked again gives the same bytes (its area is written once); a
     * first stretch is laid [lead] ahead and kept until it is [WIPE_KEEP_MS] late. Where the line heard then is nearly over
     * and the next has no room beside it, the chain starts at the next line. [heard] is read once a plan.
     */
    fun wipeLanes(key: Any, line: LineLane, bar: BarLane?, painted: () -> Boolean = { true }, bars: StripSet? = null, heard: (Long) -> Long): LaneSpec {
        val a = line.rect
        val statics = wipeStatics(bar, bars)
        val room = wipeRoom(bar, bars)
        fun need(ps: List<WipePiece>) = ps.map { it.i }.distinct().sumOf { pad(line.pic(it).record.size) } + ps.sumOf { if (it.from < 4096) pad(2 + 2 * it.n) else 0 } +
            (bars?.tableBytes(ps.sumOf { it.n }) ?: 0)
        val place = LaidPlace()
        var pieces: List<WipePiece> = emptyList()
        fun lay(first: Boolean, h: Long, stepMs: Double): List<WipePiece> {
            if (place.kept(first, h)) return pieces
            fun at(p: Long): List<WipePiece> { place.h0 = p; return wipePieces(line.lines, p, stepMs) { need(it) <= room } }
            var ps = at(place.lay(first, h))
            if (first && ps.sumOf { it.n } < WIPE_MIN_STEPS) ps = at(place.h0 + Math.round(ps.sumOf { it.n } * stepMs))
            pieces = ps
            return ps
        }
        val rects = listOfNotNull(bar?.rect, a, bars?.strip)
        return LaneSpec(listOf(key, line.key) + (bar?.key ?: emptyList()) + (bars?.key ?: emptyList()), rects, SCOPE_PERIOD, Motion.MAX_STEPS, wipeTracks(bar, bars), statics,
            bars?.glyphs ?: emptyMap(), passSegs = WIPE_PIECES, ahead = true) { at: LaneAt ->
            val h = heard(at.stepOneMs)
            // behind a seek the window has not painted yet nothing is laid: an area from the new place would go before its frame
            val ps = if (painted()) lay(at.first, h, at.stepMs) else emptyList()
            if (ps.isEmpty()) null else {
                var o4 = at.tables4
                fun take(bytes: Int): Int = o4.also { o4 += pad(bytes) / 4 }
                val recs = ps.map { it.i }.distinct().associateWith { val b = line.pic(it).record; Motion.Source.record(take(b.size), b) }
                val eases = ps.map { p ->
                    if (p.from == 4096) null else Motion.Ease.table(take(2 + 2 * p.n), IntArray(p.n) { j ->
                        if (j == p.n - 1) 4096 else (p.from + (4096 - p.from) * (j + 1) / p.n) * line.pic(p.i).ink / 4096 })
                }
                val steps = ps.sumOf { it.n }
                val grow = bar?.let { barGrowth(it.rect.w, it.durMs, SCOPE_PERIOD, steps) } ?: 0
                fun dim(b: Motion.TrackBuilder) { for (p in ps) b.draw(recs.getValue(p.i), a.x - at.d, a.y, lvl0 = WIPE_DIM, lvl1 = WIPE_DIM, n = p.n, xR = a.x + at.d) }
                val prog = Motion.program2(at.at4, at.fx, own = true, records = at.statics + recs.values) {
                    if (at.box != null) WindowLanes.passThrough(this, at.box, steps) { dim(this) }
                    else track(a.translate(-at.d, 0), a.translate(at.d, 0), Motion.Backdrop.Level(0)) { dim(this) }
                    track(a.translate(-at.d, 0), a.translate(at.d, 0), Motion.Backdrop.None) {
                        for ((k, p) in ps.withIndex())
                            if (p.from == 4096) draw(recs.getValue(p.i), a.x - at.d, a.y, n = p.n, xR = a.x + at.d)
                            else reveal(recs.getValue(p.i), Motion.Edge.LEFT, ease = eases[k]!!, n = p.n, x = a.x - at.d, y = a.y, xR = a.x + at.d)
                    }
                    if (bar != null) barTrack(this, at.statics[0], bar.rect, at.d, bar.unlit, grow, steps, 0)
                    // the strip's tables after the line's records and tables (the order the bars' vectors were filled in)
                    if (bars != null) bars.draw(this, at.statics.takeLast(bars.statics.size), at.font, place.h0, steps, at.stepMs, at.d, ::take)
                }
                LanePlan(prog, bar?.let { barParams(it.rect, at.d, h, it.durMs, grow, steps) } ?: IntArray(4), recs.values.toList(),
                    place.notBefore(at.first, at.stepOneMs, h))
            }
        }
    }

    /**
     * A chain's planned place, kept while later plans stay near it, so the same stretch asked again gives the same bytes (its area
     * is written once): a first stretch is laid [WIPE_LEAD_MS] ahead — doubled after one that was not in time, so a slow link
     * still gets one — and kept until it is [WIPE_KEEP_MS] late; a later one while within half [WIPE_SNAP_MS]. The planner's one
     * state: the Wipe's, shared by the visualizer's sets (their tables are the song at each step from that place).
     */
    class LaidPlace {
        /** The place, as heard, of the stretch laid last at its step 1. */
        var h0 = 0L
        private var laid = false
        private var laidFirst = false
        private var lead = WIPE_LEAD_MS
        /** Whether the stretch laid last serves a plan at [h] (a chain's first stretch or a later one: [first]). */
        fun kept(first: Boolean, h: Long): Boolean = laid && laidFirst == first &&
            (if (first) h - h0 in -10 * WIPE_LEAD_MS..WIPE_KEEP_MS else kotlin.math.abs(h - h0) <= WIPE_SNAP_MS / 2)
        /** A new stretch laid from the place [h] heard at its planned step 1: its place ([h0]). */
        fun lay(first: Boolean, h: Long): Long {
            lead = if (first && laidFirst && laid) minOf(2 * lead, 4 * WIPE_LEAD_MS) else WIPE_LEAD_MS
            laid = true; laidFirst = first
            h0 = if (first) h + lead else h
            return h0
        }
        /** When a first stretch's PLAY may go ([LanePlan.notBefore]): its step 1 then shows [h0] ([h] is heard at [stepOne]). */
        fun notBefore(first: Boolean, stepOne: Long, h: Long): Long = if (first) stepOne + (h0 - h) - WindowLanes.SEND_MS else 0L
    }

    // ------------------------------------------------------------------------------------------- Bars, Mirror bars
    /** The bars a set holds (`MUSIC.md` §14.2 C): the strip alone 8 · with the card's bar 6 · with the
     *  Wipe 6 · with both 5 — what the engine's 8 tracks leave beside the pass-through, the Wipe's reveal and the card's bar. */
    fun barsCount(cardBar: Boolean, wipe: Boolean): Int = when { cardBar && wipe -> 5; cardBar || wipe -> 6; else -> 8 }
    /** The most height steps a bar has: its level is 15 − U + u at step u, so 4..15 at the most. */
    const val BARS_STEPS_MAX = 12

    /**
     * The strip [a] (nominal, on the grid) as [n] solid bars ([mirror]: about the centre row). The bars' track areas tile
     * the strip — a pitch each, the first and the last reaching its edges — so the set's owned rect is the strip; a bar is half
     * its pitch wide, centred in it. Its height is a step u of [steps] (k px each, at most [BARS_STEPS_MAX]): Bars k·u rows from
     * the strip's bottom, Mirror 2k·u + 1 rows about its centre row; its level [level] (15 − U + u) rises with it. The scaled
     * DRAW (`FIRMWARE.md` §6.6) gives both from one table: the record is one row at level 15, drawn H = [hOf] rows tall — Bars at
     * anchor 2 with its bottom row one under the strip (H = 1 is clipped: a silent bar shows nothing), Mirror at anchor 1 on the
     * centre row (silent, its centre row at the lowest level).
     */
    class BarsGeo(val a: Rect, val n: Int, val mirror: Boolean) {
        init {
            if (n !in 1..Motion.MAX_TRACKS || a.w < n * 2 * Geometry.X_STEP || a.h < Viz.MIN_H ||
                a != Rect(Geometry.snapX(a.x), Geometry.snapY(a.y), Geometry.snapX(a.w), Geometry.snapY(a.h)))
                throw LintError("the bars' strip $a is not on the 4x2 grid, under ${Viz.MIN_W}x${Viz.MIN_H}, or too narrow for $n bars")
        }
        val pitch = Geometry.snapX(a.w / n)
        private val x0 = a.x + Geometry.snapX((a.w - n * pitch) / 2)
        val barW = maxOf(Geometry.X_STEP, Geometry.snapX(pitch / 2))
        /** The rows a bar may take from its base: the strip's height, or for Mirror each side of the centre row. */
        private val room = if (mirror) (a.h - 1) / 2 else a.h
        /** The px a step (of the two nearest room / [BARS_STEPS_MAX], the one that fills more of [room]; the smaller on a tie). */
        val k: Int = listOf(maxOf(1, room / BARS_STEPS_MAX), maxOf(1, (room + BARS_STEPS_MAX - 1) / BARS_STEPS_MAX)).maxBy { it * minOf(BARS_STEPS_MAX, room / it) }
        val steps: Int = minOf(BARS_STEPS_MAX, room / k)
        init { if (steps < 2) throw LintError("the bars' strip $a leaves $steps height step(s)") }
        /** The record's row: Bars the one under the strip, Mirror its centre row. */
        val y: Int = if (mirror) a.y + (a.h - 1) / 2 else a.bottom
        val anchor: Int = if (mirror) 1 else 2
        fun hOf(u: Int): Int = 1 + (if (mirror) 2 else 1) * k * u
        fun level(u: Int): Int = 15 - steps + u
        /** Bar [i]'s track area: its pitch, the first and the last reaching the strip's edges. */
        fun cell(i: Int): Rect {
            val l = if (i == 0) a.x else x0 + i * pitch
            val r = if (i == n - 1) a.right else x0 + (i + 1) * pitch
            return Rect(l, a.y, r - l, a.h)
        }
        fun barX(i: Int): Int = x0 + i * pitch + Geometry.snapX((pitch - barW) / 2)
        /** The pixels bar [i] lights at step [u] (null: none). */
        fun lit(i: Int, u: Int): Rect? = if (mirror) Rect(barX(i), y - k * u, barW, 2 * k * u + 1) else if (u <= 0) null else Rect(barX(i), a.bottom - k * u, barW, k * u)
        /** A gravity level (0..15, `BarsViz.gravity`) as a step: 0 silent, else rounded and at least one. */
        fun step(g: Double): Int = if (g <= 0.0) 0 else Math.round(g * steps / 15.0).toInt().coerceIn(1, steps)
        /** Bar [i]'s step at the song's place [pos]: the loudest of its bands with `BarsViz`'s own fall, the bands grouped as
         *  `BarsViz` groups them. */
        fun stepAt(d: VizData, i: Int, pos: Long): Int {
            if (d.bands <= 0 || d.frameCount <= 0) return 0
            val b0 = i * d.bands / n
            val b1 = maxOf(b0 + 1, (i + 1) * d.bands / n)
            return step(BarsViz.gravity(d, d.frameAt(pos), b0, b1, BarsViz.FALL_PER_S / (if (d.fps > 0) d.fps else 20)))
        }
    }

    /** The bars' one record: a row of the bar's width at level 15 (drawn through each step's level, §5.4's LUT). */
    fun barsRecord(g: BarsGeo): Gray8 = Gray8(g.barW, 1).also { it.fillRect(Rect(0, 0, g.barW, 1), Level.of(15)) }

    /**
     * The visualizer in a set (one shape for the bars, the meter and Pulse, so the Wipe's set, the line's fit and the
     * strip's own set read it alike): Music Mode's [strip], its records ([statics], placed in the area after the set's others),
     * the glyphs its tracks draw ([glyphs]: the area's font, code 33..255 → its glyph; none for a set that draws none), its
     * tracks' segments ([tracks], one each), the bytes of its easing tables for a stretch of T steps ([tableBytes]), and its
     * tracks for a stretch whose step 1 shows the song at h0 ([draw]: font the area's font as placed, null where [glyphs] is
     * empty; [take] places a table of so many bytes and gives its off4, called in the order the tracks are built). [what]
     * names it in the journal.
     */
    interface StripSet {
        val strip: Rect
        val key: List<Any>
        val what: String
        val statics: List<Gray8>
        val glyphs: Map<Int, TextureCache.Image> get() = emptyMap()
        val tracks: List<Int>
        fun tableBytes(steps: Int): Int
        fun draw(b: Motion.ProgramBuilder, recs: List<Motion.Source.Record>, font: Motion.Font?, h0: Long, steps: Int, stepMs: Double, d: Int, take: (Int) -> Int)
        /** The steps of its own set's stretch whose step 1 shows the song at [h0], [most] at the most (the room's T; [stripLanes]
         *  asks it, beside the Wipe the Wipe's lines decide): a set whose last step must land on a place of its own says so. */
        fun stretchSteps(h0: Long, most: Int, stepMs: Double): Int = most
    }

    /** The bars in a set: Music Mode's [strip] as [n] bars ([mirror]), drawn from [data]. [steps] keeps each bar's
     *  steps for the stretch asked last (a plan is asked at every pump while its area is written). */
    class BarsSet(override val strip: Rect, val data: VizData, val n: Int, val mirror: Boolean) : StripSet {
        val geo = BarsGeo(strip, n, mirror)
        override val key: List<Any> get() = listOf(strip, n, mirror, data)
        override val what = "bars"
        override val statics: List<Gray8> by lazy { listOf(barsRecord(geo)) }
        override val tracks: List<Int> = List(n) { 1 }
        override fun tableBytes(steps: Int): Int = n * pad(2 + 2 * steps)
        override fun draw(b: Motion.ProgramBuilder, recs: List<Motion.Source.Record>, font: Motion.Font?, h0: Long, steps: Int, stepMs: Double, d: Int, take: (Int) -> Int) =
            barsTracks(b, geo, recs.single(), barsSegs(this, h0, steps, stepMs, take), d, steps)
        private var last: Triple<Long, Int, List<IntArray>>? = null
        fun steps(h0: Long, steps: Int, stepMs: Double): List<IntArray> = last?.takeIf { it.first == h0 && it.second == steps }?.third
            ?: (0 until n).map { i -> IntArray(steps) { j -> geo.stepAt(data, i, h0 + Math.round(j * stepMs)) } }.also { last = Triple(h0, steps, it) }
    }

    /** The visualizer's words whose strip is one of the glasses' sets ([stripSet]); Scope's lanes are its own. */
    val STRIP_WORDS = listOf("Bars", "Mirror bars", "Meter", "Pulse", "Depth spectrum", "Speaker ring", "Rain in tempo")

    /** The set the visualizer's word [viz] makes of Music Mode's [strip] over the track's [data] (the window, the rehearsal's
     *  rig and the lane rig ask this one function): the bars over the band frames, their count the card's bar ([cardBar]) and
     *  the Wipe in play ([wipe]) give; the meter, Pulse and Rain in tempo over the RMS envelope; Depth spectrum and the speaker ring over the band frames. Null where [data] lacks what the set reads,
     *  and for a word not in [STRIP_WORDS]. */
    fun stripSet(viz: String, strip: Rect, data: VizData, cardBar: Boolean, wipe: Boolean): StripSet? {
        val bands = data.frameCount > 0 && data.bands > 0
        val rms = data.rmsCount > 0
        return when (viz) {
            "Bars", "Mirror bars" -> if (bands) BarsSet(strip, data, barsCount(cardBar, wipe), viz == "Mirror bars") else null
            "Meter" -> if (rms) MeterSet(strip, data) else null
            "Pulse" -> if (rms) PulseSet(strip, data) else null
            "Depth spectrum" -> if (bands) DepthSet(strip, data) else null
            "Speaker ring" -> if (bands) RingSet(strip, data) else null
            "Rain in tempo" -> if (rms) RainSet(strip, data) else null
            else -> null
        }
    }

    /** The choice for the line heard at a place, decided once a line (the window, the rehearsal and the lane
     *  rig ask this one function): whether the lyric line and the visualizer's strip are in the set. */
    class SetChoice(val line: Boolean, val strip: Boolean)

    /** [line] (null: no Wipe) at the song's place [pos], beside the card's [bar] and the visualizer's [strip] (null: not the
     *  glasses'): both in one set where the line fits beside the strip; else the line alone where it fits the Wipe's own set (the
     *  strip is then the phone's frames for that line); else the strip alone (the line the phone's). */
    fun chooseSet(line: LineLane?, pos: Long, bar: BarLane?, strip: StripSet?): SetChoice = when {
        line == null -> SetChoice(false, strip != null)
        strip != null && line.fits(pos, bar, strip) -> SetChoice(true, true)
        line.fits(pos, bar) -> SetChoice(true, false)
        else -> SetChoice(false, strip != null)
    }

    /** One bar's segment for a stretch: its j = 0 pose [u0] (never drawn: the far end, so D ≥ U/2 steps), its last step [uT]
     *  and the table between, which moves its height and its level together. */
    class BarSeg(val u0: Int, val uT: Int, val ease: Motion.Ease)

    /** Each bar's segment for a stretch of [steps] whose step 1 shows the song at [h0]; [take] places a table of so many bytes
     *  and gives its off4. E[j] = 4096·(u_j − u0) / (u_T − u0), rounded: H and the level are affine in u, so every step's H and
     *  level come out exact (the error is under 0.02 px). */
    fun barsSegs(set: BarsSet, h0: Long, steps: Int, stepMs: Double, take: (Int) -> Int): List<BarSeg> = set.steps(h0, steps, stepMs).map { u ->
        val uT = u.last()
        val u0 = if (2 * uT >= set.geo.steps) 0 else set.geo.steps
        BarSeg(u0, uT, Motion.Ease.table(take(2 + 2 * steps), IntArray(steps) { j -> if (j == steps - 1) 4096 else Math.round(4096.0 * (u[j] - u0) / (uT - u0)).toInt() }))
    }

    /** The bars' tracks: each over its cell at disparity [d] on level 0, one scaled DRAW of [rec] for [steps] steps. */
    fun barsTracks(b: Motion.ProgramBuilder, g: BarsGeo, rec: Motion.Source.Record, segs: List<BarSeg>, d: Int, steps: Int) {
        for ((i, s) in segs.withIndex()) {
            val c = g.cell(i); val x = g.barX(i)
            b.track(c.translate(-d, 0), c.translate(d, 0), Motion.Backdrop.Level(0)) {
                draw(rec, x - d, g.y, n = steps, xR = x + d, ease = s.ease, lvl0 = g.level(s.u0), lvl1 = g.level(s.uT),
                    h0 = g.hOf(s.u0), h1 = g.hOf(s.uT), anchor = g.anchor)
            }
        }
    }

    /** T from the room: the most steps (≤ 255) whose [set]'s tables fit an area after [statics], the set's font and the program's [programBytes]. */
    fun stripSteps(set: StripSet, statics: List<Gray8>, programBytes: Int): Int {
        val room = WindowLanes.tableRoom(statics, set.glyphs, programBytes)
        return (Motion.MAX_STEPS downTo 1).firstOrNull { set.tableBytes(it) <= room }
            ?: throw LintError("the ${set.what}' tables of one step do not fit an area ($room B of room)")
    }

    /**
     * The visualizer's lane set without the Wipe: Music Mode's strip as [set] (the bars, the meter or Pulse), with [bar] (the
     * card's) under the pass-through over the two lanes' box, or alone. P 34, T from the room; each stretch's tables are the song
     * at each step from the place it is laid for ([LaidPlace]: a first stretch laid ahead and played at its moment, as the
     * Wipe's). [heard] is the song as heard at a phone time ([heardAt]).
     */
    fun stripLanes(key: Any, set: StripSet, bar: BarLane?, heard: (Long) -> Long): LaneSpec {
        val rects = listOfNotNull(bar?.rect, set.strip)
        val statics = listOfNotNull(bar?.let { barRecord(it.rect.w, it.rect.h, it.lit) }) + set.statics
        val tracks = (if (bar != null) BAR_TRACKS else emptyList()) + set.tracks
        val steps = stripSteps(set, statics, WindowLanes.programBytes(rects.size, tracks))
        val place = LaidPlace()
        return LaneSpec(listOf(key) + set.key + (bar?.key ?: emptyList()), rects, SCOPE_PERIOD, steps, tracks, statics, set.glyphs) { at: LaneAt ->
            val h = heard(at.stepOneMs)
            val h0 = if (place.kept(at.first, h)) place.h0 else place.lay(at.first, h)
            var o4 = at.tables4
            // the set's own stretch (the room's T, or where its last step must land: [StripSet.stretchSteps])
            val n = set.stretchSteps(h0, at.steps, at.stepMs)
            val grow = bar?.let { barGrowth(it.rect.w, it.durMs, SCOPE_PERIOD, n) } ?: 0
            val prog = Motion.program2(at.at4, at.fx, own = true, records = at.statics) {
                if (at.box != null) WindowLanes.passThrough(this, at.box, n)
                if (bar != null) barTrack(this, at.statics[0], bar.rect, at.d, bar.unlit, grow, n, 0)
                set.draw(this, at.statics.takeLast(set.statics.size), at.font, h0, n, at.stepMs, at.d) { b -> o4.also { o4 += pad(b) / 4 } }
            }
            LanePlan(prog, bar?.let { barParams(it.rect, at.d, h, it.durMs, grow, n) } ?: IntArray(4), notBefore = place.notBefore(at.first, at.stepOneMs, h))
        }
    }

    // ------------------------------------------------------------------------------------------- Meter
    /** The meter's tracks (the seams kept in the lit part): the two fills, the mask, the two
     *  ticks — 5, so 7 beside the card's bar or the Wipe and 8 beside both. The seams need a DRAW of their own: a scaled record's
     *  columns follow its width (`FIRMWARE.md` §7.5), so seams inside a fill would move with it. */
    val METER_TRACKS = List(5) { 1 }

    /** The mask's options: bit 4, transparency tested on the source before the level table (§5.4: options = (opt & 0x30) |
     *  lvl(j), the v1 LUT lut[i] = i·lvl / 15; §7.5: "its transparency tested on the source"), so at level 0 the mask writes 0
     *  wherever its source is not 0 and nothing elsewhere. */
    const val MASK_OPT = 0x10

    /** The meter's mask record: 3 rows of the scale's width — each bar's row with its eleven seams at 15 and the blocks at 0, the
     *  air row between all 15 — drawn 3 × barH rows tall (the row map gives each source row barH rows exactly, §6.6) at level 0
     *  with [MASK_OPT] after the fills: the seams and the air row cut to 0, the blocks, lit or not, left as the fills drew them. */
    fun meterMask(m: MeterViz.Geo): Gray8 = Gray8(m.w, 3).also { g ->
        g.fillRect(Rect(0, 1, m.w, 1), Level.of(15))
        for (y in listOf(0, 2)) for (x in m.seams) g.fillRect(Rect(x, y, MeterViz.SEAM, 1), Level.of(15))
    }
    /** One pixel at level 15: the fills and the ticks, drawn through their levels (§5.4's LUT: ⌊15·lvl/15⌋ = lvl). */
    fun meterUnit(): Gray8 = Gray8(1, 1).also { it.fillRect(Rect(0, 0, 1, 1), Level.of(15)) }

    /** The meter in a set: Music Mode's [strip] (on the grid) as [MeterViz] draws it, from [data]'s RMS envelope. [samples]
     *  keeps each series' steps for the stretch asked last (a plan is asked at every pump while its area is written). */
    class MeterSet(override val strip: Rect, val data: VizData) : StripSet {
        init {
            if (strip.w < Viz.MIN_W || strip.h < Viz.MIN_H || strip != Rect(Geometry.snapX(strip.x), Geometry.snapY(strip.y), Geometry.snapX(strip.w), Geometry.snapY(strip.h)))
                throw LintError("the meter's lane strip $strip is not on the 4x2 grid or under ${Viz.MIN_W}x${Viz.MIN_H}")
        }
        val geo = MeterViz.Geo(strip)
        override val key: List<Any> get() = listOf("Meter", strip, data)
        override val what = "meter"
        override val statics: List<Gray8> by lazy { listOf(meterMask(geo), meterUnit()) }
        override val tracks: List<Int> = METER_TRACKS
        /** The two fills' and the two ticks' tables. */
        override fun tableBytes(steps: Int): Int = 4 * pad(2 + 2 * steps)
        override fun draw(b: Motion.ProgramBuilder, recs: List<Motion.Source.Record>, font: Motion.Font?, h0: Long, steps: Int, stepMs: Double, d: Int, take: (Int) -> Int) =
            meterTracks(b, geo, recs[0], recs[1], meterSegs(this, h0, steps, stepMs, take), d, steps)
        private var last: Triple<Long, Int, List<IntArray>>? = null
        /** Each step's (1..[steps], the place h0 + (j − 1)·P) upper fill, lower fill, upper peak and lower peak, px. */
        fun samples(h0: Long, steps: Int, stepMs: Double): List<IntArray> = last?.takeIf { it.first == h0 && it.second == steps }?.third
            ?: listOf<(Long) -> Int>({ geo.fill(data, 0, it) }, { geo.fill(data, 1, it) }, { geo.peak(data, 0, it) }, { geo.peak(data, 1, it) })
                .map { f -> IntArray(steps) { j -> f(h0 + Math.round(j * stepMs)) } }.also { last = Triple(h0, steps, it) }
    }

    /** One meter series' segment for a stretch: its j = 0 pose [v0] (never drawn: the far end, so |D| ≥ half the scale), its
     *  last step's [vT] and the table between. A fill's value is its drawn width (1 + px, from one pixel left of the scale), a
     *  tick's its right edge (px). */
    class MeterSeg(val v0: Int, val vT: Int, val ease: Motion.Ease)

    /** The four series' segments (upper fill, lower fill, upper tick, lower tick — the order their tables are placed in) for a
     *  stretch of [steps] whose step 1 shows the song at [h0]. E[j] = 4096·(v_j − v0) / (v_T − v0), rounded: exact after the
     *  engine's rounding (the error is under W / 8192 px). */
    fun meterSegs(set: MeterSet, h0: Long, steps: Int, stepMs: Double, take: (Int) -> Int): List<MeterSeg> {
        val w = set.geo.w
        return set.samples(h0, steps, stepMs).mapIndexed { k, px ->
            val v = if (k < 2) IntArray(steps) { 1 + px[it] } else px
            val vT = v.last()
            val v0 = if (k < 2) (if (2 * (vT - 1) >= w) 1 else 1 + w) else (if (2 * vT >= w) 0 else w)
            MeterSeg(v0, vT, Motion.Ease.table(take(2 + 2 * steps), IntArray(steps) { j -> if (j == steps - 1) 4096 else Math.round(4096.0 * (v[j] - v0) / (vT - v0)).toInt() }))
        }
    }

    /** The meter's five tracks at disparity [d]: each bar's fill on its own row ([MeterViz.Geo.row]) over the unlit level ([unit]
     *  drawn 1 + px wide from one pixel left of the scale, clipped by its row: a silent bar shows the unlit row alone), then ONE
     *  [mask] over the two bars' box at level 0 with [MASK_OPT] (the seams and the air row to 0, drawn once, never moved), then
     *  each bar's tick, whole, on top ([unit] [MeterViz.TICK_W] wide, its right edge moved by the table). The first fill's track
     *  holds the unlit level under the whole box: §7.2's none-backdrop rule wants every later track here — the second fill's,
     *  the mask's, the ticks' — inside ONE earlier track that paints its whole area (alone, no pass-through track is there). */
    fun meterTracks(b: Motion.ProgramBuilder, m: MeterViz.Geo, mask: Motion.Source.Record, unit: Motion.Source.Record, segs: List<MeterSeg>, d: Int, steps: Int) {
        val a = m.a
        val box = Rect(a.x, m.top, m.w, 3 * m.barH)
        for (i in 0..1) {
            val row = m.row(i); val s = segs[i]
            val area = if (i == 0) box else row
            b.track(area.translate(-d, 0), area.translate(d, 0), if (i == 0) Motion.Backdrop.Level(MeterViz.SCALE_LV) else Motion.Backdrop.None) {
                draw(unit, a.x - 1 - d, row.y, n = steps, xR = a.x - 1 + d, ease = s.ease, lvl0 = MeterViz.FILL_LV, lvl1 = MeterViz.FILL_LV,
                    w0 = s.v0, w1 = s.vT, h0 = m.barH, h1 = m.barH)
            }
        }
        b.track(box.translate(-d, 0), box.translate(d, 0), Motion.Backdrop.None) {
            draw(mask, a.x - d, m.top, n = steps, xR = a.x + d, lvl0 = 0, lvl1 = 0, opt = MASK_OPT, h0 = 3 * m.barH, h1 = 3 * m.barH)
        }
        for (i in 0..1) {
            val row = m.row(i); val s = segs[2 + i]
            val x = a.x + s.v0 - MeterViz.TICK_W
            b.track(row.translate(-d, 0), row.translate(d, 0), Motion.Backdrop.None) {
                draw(unit, x - d, row.y, dx = s.vT - s.v0, n = steps, xR = x + d, dxR = s.vT - s.v0, ease = s.ease, lvl0 = MeterViz.TICK_LV,
                    lvl1 = MeterViz.TICK_LV, w0 = MeterViz.TICK_W, w1 = MeterViz.TICK_W, h0 = m.barH, h1 = m.barH)
            }
        }
    }

    // ------------------------------------------------------------------------------------------- Pulse
    /** Px a side Pulse's rest pose sits behind its chain's plane. One px a side a pose, so
     *  it is the poses' count and the peak pose is AT the plane — never nearer than it, at every disparity. */
    const val PULSE_REST_BACK = PulseViz.POSES
    /** Pulse's tracks: the rule, then the band inside it — 2, so 4 beside the card's bar or the Wipe and 5 beside both. */
    val PULSE_TRACKS = listOf(1, 1)

    /** Px a side the picture at pose [q] sits behind its chain's plane ([PULSE_REST_BACK]; forward is toward him, the disparity
     *  falls): the left image left of the plane's by it, the right image right. */
    fun pulseBack(q: Int): Int = PULSE_REST_BACK - q

    /** Pulse in a set: Music Mode's [strip] (on the grid) as [PulseViz] draws it, its pose from [data] (the RMS envelope
     *  and the beats). [poses] keeps the stretch asked last (a plan is asked at every pump while its area is written). */
    class PulseSet(override val strip: Rect, val data: VizData) : StripSet {
        init {
            if (strip.w < Viz.MIN_W || strip.h < Viz.MIN_H || strip != Rect(Geometry.snapX(strip.x), Geometry.snapY(strip.y), Geometry.snapX(strip.w), Geometry.snapY(strip.h)))
                throw LintError("Pulse's lane strip $strip is not on the 4x2 grid or under ${Viz.MIN_W}x${Viz.MIN_H}")
        }
        val geo = PulseViz.Geo(strip)
        override val key: List<Any> get() = listOf("Pulse", strip, data)
        override val what = "pulse"
        override val statics: List<Gray8> by lazy { listOf(meterUnit()) }
        override val tracks: List<Int> = PULSE_TRACKS
        /** The one table. */
        override fun tableBytes(steps: Int): Int = pad(2 + 2 * steps)
        override fun draw(b: Motion.ProgramBuilder, recs: List<Motion.Source.Record>, font: Motion.Font?, h0: Long, steps: Int, stepMs: Double, d: Int, take: (Int) -> Int) =
            pulseTracks(b, geo, recs.single(), pulseSeg(this, h0, steps, stepMs, take), d, steps)
        private var last: Triple<Long, Int, IntArray>? = null
        /** Each step's (1..[steps], the place h0 + (j − 1)·P) pose ([PulseViz.pose], the one function). */
        fun poses(h0: Long, steps: Int, stepMs: Double): IntArray = last?.takeIf { it.first == h0 && it.second == steps }?.third
            ?: IntArray(steps) { j -> PulseViz.pose(data, h0 + Math.round(j * stepMs)) }.also { last = Triple(h0, steps, it) }
    }

    /** Pulse's segment for a stretch: its j = 0 pose [q0] (never drawn: the far end, so |q_T − q0| ≥ half the poses), its last
     *  step's [qT] and the ONE table between, which moves the size, the level and the shift together. */
    class PulseSeg(val q0: Int, val qT: Int, val ease: Motion.Ease)

    /** The segment for a stretch of [steps] whose step 1 shows the song at [h0]; [take] places the table and gives its off4.
     *  E[j] = 4096·(q_j − q0) / (q_T − q0), rounded: every field is affine in the pose, so every step comes out exact (the error
     *  is under [PulseViz.Geo.aW]·8 / 8192 px). */
    fun pulseSeg(set: PulseSet, h0: Long, steps: Int, stepMs: Double, take: (Int) -> Int): PulseSeg {
        val q = set.poses(h0, steps, stepMs)
        val qT = q.last()
        val q0 = if (2 * qT >= PulseViz.POSES) 0 else PulseViz.POSES
        return PulseSeg(q0, qT, Motion.Ease.table(take(2 + 2 * steps), IntArray(steps) { j -> if (j == steps - 1) 4096 else Math.round(4096.0 * (q[j] - q0) / (qT - q0)).toInt() }))
    }

    /** Pulse's two tracks at disparity [d] over the strip, on the segment's one table: the rule ([unit] drawn the peak band's width
     *  × [PulseViz.RULE_H] at the rule's level) on level 0, then inside it the band ([unit] drawn at the pose's size and level),
     *  both centred by the anchors and both [pulseBack] behind the plane at each pose — the whole picture moves in depth together. */
    fun pulseTracks(b: Motion.ProgramBuilder, m: PulseViz.Geo, unit: Motion.Source.Record, s: PulseSeg, d: Int, steps: Int) {
        val a = m.a
        val xL = m.cx - d - pulseBack(s.q0); val xR = m.cx + d + pulseBack(s.q0)
        val dxL = pulseBack(s.q0) - pulseBack(s.qT); val dxR = pulseBack(s.qT) - pulseBack(s.q0)
        val peak = m.w(PulseViz.POSES)
        b.track(a.translate(-d, 0), a.translate(d, 0), Motion.Backdrop.Level(0)) {
            draw(unit, xL, m.cy, dx = dxL, n = steps, xR = xR, dxR = dxR, ease = s.ease, lvl0 = PulseViz.RULE_LV, lvl1 = PulseViz.RULE_LV,
                w0 = peak, w1 = peak, h0 = PulseViz.RULE_H, h1 = PulseViz.RULE_H, anchor = 1, hAnchor = 1)
        }
        b.track(a.translate(-d, 0), a.translate(d, 0), Motion.Backdrop.None) {
            draw(unit, xL, m.cy, dx = dxL, n = steps, xR = xR, dxR = dxR, ease = s.ease, lvl0 = m.level(s.q0), lvl1 = m.level(s.qT),
                w0 = m.w(s.q0), w1 = m.w(s.qT), h0 = m.h(s.q0), h1 = m.h(s.qT), anchor = 1, hAnchor = 1)
        }
    }

    // ------------------------------------------------------------------------------------------- Rain in tempo
    /** Rain's track: one GLYPHS RAIN — 1, so 3 beside the card's bar or the Wipe and 4 beside both. */
    val RAIN_TRACKS = listOf(1)
    /** A rain record's bytes (`FIRMWARE.md` §7.6). */
    const val RAIN_RECORD_BYTES = 16

    /** Rain in tempo in a set: Music Mode's [strip] (on the grid) as [RainViz] places its heads, drawn as glyphs from the area's
     *  font ([glyphs]: [RainViz.glyphs]) by ONE rain track (reveal 0: not in place, so any track of a bound or owning program
     *  may hold it, §7.2) on ONE table of [RainViz.e]. A rain segment ends at E[n] = 4096 (§5.4), its step T lighting nothing
     *  (§7.6), so its own set ends each stretch where the function itself is drained ([stretchSteps]: a fall's last step or
     *  the dark) — no step at a seam is without the rain the song has there. Beside the Wipe the Wipe's lines set the
     *  stretch, and its step T is drained whatever the song has. [laid] keeps the stretches it drew last, read by the
     *  rehearsal's check ([BarsRehearsal]); the stretch asked last is kept as every set keeps it. */
    class RainSet(override val strip: Rect, val data: VizData) : StripSet {
        init {
            if (strip.w < Viz.MIN_W || strip.h < Viz.MIN_H || strip != Rect(Geometry.snapX(strip.x), Geometry.snapY(strip.y), Geometry.snapX(strip.w), Geometry.snapY(strip.h)))
                throw LintError("Rain in tempo's lane strip $strip is not on the 4x2 grid or under ${Viz.MIN_W}x${Viz.MIN_H}")
        }
        val geo = RainViz.Geo(strip)
        override val key: List<Any> get() = listOf("Rain", strip, data)
        override val what = "rain"
        override val statics: List<Gray8> = emptyList()
        override val glyphs: Map<Int, TextureCache.Image> by lazy { RainViz.glyphs() }
        override val tracks: List<Int> = RAIN_TRACKS
        /** The one table, the rain record and its alphabet. */
        override fun tableBytes(steps: Int): Int = pad(2 + 2 * steps) + RAIN_RECORD_BYTES + pad(1 + RainViz.CODES.size)
        /** The most steps up to [most] whose last step's place the function drains; [most] where none does (a room under one
         *  fall's length — never at the strip's sizes, whose T is 255). */
        override fun stretchSteps(h0: Long, most: Int, stepMs: Double): Int =
            (most downTo 1).firstOrNull { RainViz.e(data, place(h0, it, stepMs)) == 4096 } ?: most
        override fun draw(b: Motion.ProgramBuilder, recs: List<Motion.Source.Record>, font: Motion.Font?, h0: Long, steps: Int, stepMs: Double, d: Int, take: (Int) -> Int) =
            rainTrack(b, this, font ?: throw LintError("Rain in tempo's set has no font in its area"), eases(h0, steps, stepMs), d, steps, take)
        /** Step [j]'s place (1..T) in a stretch whose step 1 shows [h0]. */
        fun place(h0: Long, j: Int, stepMs: Double): Long = h0 + Math.round((j - 1) * stepMs)
        /** One stretch as drawn: step 1's place, the period and E[1..T]. */
        class Laid(val h0: Long, val stepMs: Double, val e: IntArray)
        /** The stretches drawn last (four: the drawing one, the one laid after it, and room for a re-plan), newest last. */
        val laid = ArrayDeque<Laid>()
        /** The stretch drawn last that holds [pos] within half a step, and the step there (1..T); null: none. */
        fun laidAt(pos: Long): Pair<Laid, Int>? = laid.reversed().firstNotNullOfOrNull { l ->
            val j = Math.round((pos - l.h0) / l.stepMs).toInt() + 1
            if (j in 1..l.e.size && kotlin.math.abs(pos - place(l.h0, j, l.stepMs)) <= l.stepMs / 2) l to j else null
        }
        /** E[1..T] (step j at the place h0 + (j − 1)·P): [RainViz.e] there, and 4096 at step T (§5.4). */
        fun eases(h0: Long, steps: Int, stepMs: Double): IntArray = laid.lastOrNull()?.takeIf { it.h0 == h0 && it.e.size == steps && it.stepMs == stepMs }?.e
            ?: IntArray(steps) { j -> if (j == steps - 1) 4096 else RainViz.e(data, place(h0, j + 1, stepMs)) }.also { e ->
                laid.removeAll { it.h0 == h0 }
                laid.addLast(Laid(h0, stepMs, e)); while (laid.size > 4) laid.removeFirst()
            }
    }

    /** Rain's track at disparity [d] over the strip on level 0: one GLYPHS RAIN of [steps] steps on the table of [e] — its record
     *  ([RainViz]'s columns, cells, trail, levels, spread and flicker, reveal 0, fill 0) over [font] and the codes' alphabet, all
     *  placed by [take] after the table; the columns centred ([RainViz.Geo.x0]: X is an offset from the track's area, §7.6). */
    fun rainTrack(b: Motion.ProgramBuilder, set: RainSet, font: Motion.Font, e: IntArray, d: Int, steps: Int, take: (Int) -> Int) {
        val g = set.geo; val a = set.strip
        val table = Motion.Ease.table(take(2 + 2 * steps), e)
        val rain = Motion.Rain(take(RAIN_RECORD_BYTES), g.cols, RainViz.TRAIL, RainViz.CW, RainViz.CH, font,
            Motion.Alphabet(take(1 + RainViz.CODES.size), RainViz.CODES), headLvl = RainViz.HEAD_LV, tailLvl = RainViz.TAIL_LV, reveal = 0,
            fillLvl = 0, spread = g.spread, flicker = RainViz.FLICKER)
        b.track(a.translate(-d, 0), a.translate(d, 0), Motion.Backdrop.Level(0)) {
            rain(rain, n = steps, ease = table, x = g.x0 - a.x, xR = g.x0 - a.x, seed = RainViz.SEED)
        }
    }

    /** The bars as the glasses draw them at the song's place [pos], into [gr] (the window's truth while they are its lane, and the
     *  rehearsal's reference): the strip cleared, each bar its rows at its level ([data] null: the resting form). */
    fun paintBars(gr: Gray8, g: BarsGeo, data: VizData?, pos: Long) {
        gr.fillRect(g.a, Level.BG)
        for (i in 0 until g.n) {
            val u = if (data == null) 0 else g.stepAt(data, i, pos)
            g.lit(i, u)?.let { gr.fillRect(it, Level.of(g.level(u))) }
        }
    }

    /** The continuous bar as the window paints it: [x, x + lit) at [litLevel], the rest at [unlitLevel] (0..255 values). */
    fun paintBar(g: Gray8, r: Rect, lit: Int, litLevel: Int, unlitLevel: Int) {
        val l = lit.coerceIn(0, r.w)
        if (l > 0) g.fillRect(Rect(r.x, r.y, l, r.h), litLevel)
        if (l < r.w) g.fillRect(Rect(r.x + l, r.y, r.w - l, r.h), unlitLevel)
    }

    // ------------------------------------------------------------------------------------------- Depth spectrum
    /** Depth spectrum's tracks: a band a group — 3, so 5 beside the card's bar or the Wipe and 6 beside both. */
    val DEPTH_TRACKS = List(GroupPose.GROUPS.size) { 1 }

    /** Depth spectrum in a set: Music Mode's [strip] (on the grid) as [DepthViz] draws it, each band's pose its group's from
     *  [data]'s band frames ([GroupPose.pose]). [poses] keeps the stretch asked last (a plan is asked at every pump while its
     *  area is written). */
    class DepthSet(override val strip: Rect, val data: VizData) : StripSet {
        init {
            if (strip.w < Viz.MIN_W || strip.h < Viz.MIN_H || strip != Rect(Geometry.snapX(strip.x), Geometry.snapY(strip.y), Geometry.snapX(strip.w), Geometry.snapY(strip.h)))
                throw LintError("Depth spectrum's lane strip $strip is not on the 4x2 grid or under ${Viz.MIN_W}x${Viz.MIN_H}")
        }
        val geo = DepthViz.Geo(strip)
        override val key: List<Any> get() = listOf("Depth spectrum", strip, data)
        override val what = "depth spectrum"
        override val statics: List<Gray8> by lazy { listOf(meterUnit()) }
        override val tracks: List<Int> = DEPTH_TRACKS
        /** A table a band. */
        override fun tableBytes(steps: Int): Int = tracks.size * pad(2 + 2 * steps)
        override fun draw(b: Motion.ProgramBuilder, recs: List<Motion.Source.Record>, font: Motion.Font?, h0: Long, steps: Int, stepMs: Double, d: Int, take: (Int) -> Int) =
            depthTracks(b, geo, recs.single(), poses(h0, steps, stepMs).map { poseSeg(it, take) }, d, steps)
        private var last: Triple<Long, Int, List<IntArray>>? = null
        /** Each group's pose at each step (1..[steps], the place h0 + (j − 1)·P): [GroupPose.pose], the one function. */
        fun poses(h0: Long, steps: Int, stepMs: Double): List<IntArray> = last?.takeIf { it.first == h0 && it.second == steps }?.third
            ?: GroupPose.GROUPS.indices.map { g -> IntArray(steps) { j -> GroupPose.pose(data, g, h0 + Math.round(j * stepMs)) } }.also { last = Triple(h0, steps, it) }
    }

    /** A pose-driven band's segment for a stretch whose steps show the poses [q] (0..[PulseViz.POSES] each): Pulse's form
     *  ([pulseSeg]) — its j = 0 pose the far end (never drawn, so |q_T − q0| ≥ half the poses) and E[j] = 4096·(q_j − q0) /
     *  (q_T − q0), rounded: every field affine in the pose comes out exact at every step. [take] places the table. */
    fun poseSeg(q: IntArray, take: (Int) -> Int): PulseSeg {
        val n = q.size
        val qT = q.last()
        val q0 = if (2 * qT >= PulseViz.POSES) 0 else PulseViz.POSES
        return PulseSeg(q0, qT, Motion.Ease.table(take(2 + 2 * n), IntArray(n) { j -> if (j == n - 1) 4096 else Math.round(4096.0 * (q[j] - q0) / (qT - q0)).toInt() }))
    }

    /** Depth spectrum's tracks at disparity [d]: band i over its third ([DepthViz.Geo.cells], each lens's area that third at ∓d)
     *  on level 0, one DRAW of [unit] at the centre anchors at its pose's width, height and level, [pulseBack] behind the plane
     *  at each pose (the left image left, the right image right) — its size, level and depth on its own segment's ONE table. */
    fun depthTracks(b: Motion.ProgramBuilder, m: DepthViz.Geo, unit: Motion.Source.Record, segs: List<PulseSeg>, d: Int, steps: Int) {
        for ((i, s) in segs.withIndex()) {
            val c = m.cells[i]; val g = m.bands[i]
            val dxL = pulseBack(s.q0) - pulseBack(s.qT)
            b.track(c.translate(-d, 0), c.translate(d, 0), Motion.Backdrop.Level(0)) {
                draw(unit, g.cx - d - pulseBack(s.q0), g.cy, dx = dxL, n = steps, xR = g.cx + d + pulseBack(s.q0), dxR = -dxL, ease = s.ease,
                    lvl0 = g.level(s.q0), lvl1 = g.level(s.qT), w0 = g.w(s.q0), w1 = g.w(s.qT), h0 = g.h(s.q0), h1 = g.h(s.qT), anchor = 1, hAnchor = 1)
            }
        }
    }

    // ------------------------------------------------------------------------------------------- Speaker ring
    /** The ring's one track — so 3 beside the card's bar or the Wipe and 4 beside both. */
    val RING_TRACKS = listOf(1)

    /** The speaker ring in a set: Music Mode's [strip] (on the grid) as [RingViz] draws it, its pose the bass group's from [data]'s
     *  band frames ([RingViz.pose], the one function). [poses] keeps the stretch asked last (a plan is asked at every pump while its
     *  area is written). */
    class RingSet(override val strip: Rect, val data: VizData) : StripSet {
        init {
            if (strip.w < Viz.MIN_W || strip.h < Viz.MIN_H || strip != Rect(Geometry.snapX(strip.x), Geometry.snapY(strip.y), Geometry.snapX(strip.w), Geometry.snapY(strip.h)))
                throw LintError("the speaker ring's lane strip $strip is not on the 4x2 grid or under ${Viz.MIN_W}x${Viz.MIN_H}")
        }
        val geo = RingViz.Geo(strip)
        override val key: List<Any> get() = listOf("Speaker ring", strip, data)
        override val what = "speaker ring"
        override val statics: List<Gray8> by lazy { listOf(geo.record) }
        override val tracks: List<Int> = RING_TRACKS
        /** The one table. */
        override fun tableBytes(steps: Int): Int = pad(2 + 2 * steps)
        override fun draw(b: Motion.ProgramBuilder, recs: List<Motion.Source.Record>, font: Motion.Font?, h0: Long, steps: Int, stepMs: Double, d: Int, take: (Int) -> Int) =
            ringTrack(b, geo, recs.single(), ringSeg(this, h0, steps, stepMs, take), d, steps)
        private var last: Triple<Long, Int, IntArray>? = null
        /** Each step's (1..[steps], the place h0 + (j − 1)·P) pose. */
        fun poses(h0: Long, steps: Int, stepMs: Double): IntArray = last?.takeIf { it.first == h0 && it.second == steps }?.third
            ?: IntArray(steps) { j -> RingViz.pose(data, h0 + Math.round(j * stepMs)) }.also { last = Triple(h0, steps, it) }
    }

    /** The ring's segment for a stretch of [steps] whose step 1 shows the song at [h0] (Pulse's form): its j = 0 pose the far end
     *  (never drawn, so |q_T − q0| ≥ half the poses), E[j] = 4096·(q_j − q0) / (q_T − q0) rounded — the width, the height, the level
     *  and the shift are each affine in the pose, so every step comes out exact (the error is under [RingViz.Geo.aW]·8 / 8192 px). */
    fun ringSeg(set: RingSet, h0: Long, steps: Int, stepMs: Double, take: (Int) -> Int): PulseSeg {
        val q = set.poses(h0, steps, stepMs)
        val qT = q.last()
        val q0 = if (2 * qT >= RingViz.POSES) 0 else RingViz.POSES
        return PulseSeg(q0, qT, Motion.Ease.table(take(2 + 2 * steps), IntArray(steps) { j -> if (j == steps - 1) 4096 else Math.round(4096.0 * (q[j] - q0) / (qT - q0)).toInt() }))
    }

    /** The ring's track at disparity [d] over the strip on level 0: ONE two-axis DRAW of the [ring] record (`FIRMWARE.md` §7.5: w0/w1
     *  and h0/h1 at the centre anchors, scaled down only) whose size, level and per-lens shift ride the segment's one table — the
     *  picture [pulseBack] behind the plane at each pose (D248), the left image left, the right image right. */
    fun ringTrack(b: Motion.ProgramBuilder, m: RingViz.Geo, ring: Motion.Source.Record, s: PulseSeg, d: Int, steps: Int) {
        val a = m.a
        val xL = m.x0 - d - pulseBack(s.q0); val xR = m.x0 + d + pulseBack(s.q0)
        val dx = pulseBack(s.q0) - pulseBack(s.qT)
        b.track(a.translate(-d, 0), a.translate(d, 0), Motion.Backdrop.Level(0)) {
            draw(ring, xL, m.y0, dx = dx, n = steps, xR = xR, dxR = -dx, ease = s.ease, lvl0 = m.level(s.q0), lvl1 = m.level(s.qT),
                w0 = m.w(s.q0), w1 = m.w(s.qT), h0 = m.h(s.q0), h1 = m.h(s.qT), anchor = 1, hAnchor = 1)
        }
    }
}
