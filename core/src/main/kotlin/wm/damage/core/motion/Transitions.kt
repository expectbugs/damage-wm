package wm.damage.core.motion

import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg

/**
 * The full-screen transitions of `MOTION.md` §7 as version-2 programs (`FIRMWARE.md` §7.2–§7.5,
 * §7.7, §7.11). Context for the reader: Adam's own glasses on his own firmware fork; display-rendering work. A
 * transition is two halves over one area — the leaving screen's picture moved, shrunk, sliced, spread or dimmed IN PLACE
 * by an OWN program (the out half, no LAND), then the arriving window's picture drawn from the shadow by an OWN + LAND
 * program started by PLAY-AFTER (the in half), whose last step copies the shadow in.
 *
 * An effect is a pair of PATHS — the out half's (identity → its far pose) and the in half's (its far pose → identity),
 * each with an ease. Played reversed in time (Close/Back; leaving the silent clock), the pair swaps: the out half runs
 * the in half's path backwards on the panel's picture, the in half the out half's backwards from the shadow, each ease
 * reversed in time (E'[j] = 4096 − E[n − j]: ease-out ↔ ease-in). What an in-place path cannot carry backwards is
 * dropped there and said here: a reseed every step and a stagger (both layer new only, §7.4).
 *
 * Every program is built through [Motion.program2] — the one gate, so nothing here is built below stage 5 — and so is
 * refused offline where the glasses would refuse it, the step budget at the PLAY and the PLAY-AFTER included.
 *
 * Encode and Matrix (GLYPHS, §7.6) are not paths. Matrix (`MOTION.md` §7: rain-like vertical lines of characters that
 * wash away the screen we leave and make the one we arrive at) is
 * one fall of rain from the act — its heads come in over the held picture in the out half while the arriving frame lands,
 * and in the in half its columns take the old screen away below their heads and leave the shadow
 * above their trails (reveal 1, in place, LAND);
 * Encode a dim with the leaving screen's letters turning to noise and gone over it, then the arriving screen with its
 * letters masked, turning to noise and revealed ([CellLists]). Both read the atlas's fonts, so the shell holds every other
 * cache write while one is in hand, and Encode's cell lists live in the stage reserve.
 */
object Transitions {
    /** The tiers that play a transition: [word] what the journal says, [title] what the Settings rows say — the tier's
     *  name in `MOTION.md` §7. */
    enum class Tier(val word: String, val title: String) { SELECT("Select", "Select"), BACK("Back", "Close / Back"), LOCK("Lock", "Lock Screen") }

    /** `MOTION.md` §7's effects that this build draws. [glyphs]: Encode and Matrix, drawn from the atlas. */
    enum class Effect(val id: String, val label: String,
                      /** The DamageCaps bits the glasses must report for it to be offered (§12.11; 0: C3's engine). */
                      val needs: Int = 0) {
        DEPTH("depth", "Depth"), WARP("warp", "Warp"), FLIP("flip", "Flip"), FALL("fall", "Fall"),
        GLITCH("glitch", "Glitch"), EXPLODE("explode", "Explode"), FADE("fade", "Fade"), BUILD("build", "Build"),
        ENCODE("encode", "Encode"), MATRIX("matrix", "Matrix"),
        /** Two that play on the installed engine — his logo in a burst outline growing over the
         *  dimmed screen and shrinking away from the new one, and the old screen squashed to a line and a dot and the new
         *  one powered on from them. */
        BATMAN("batman", "The Batman"), CRT("crt", "CRT"),
        /** `FIRMWARE.md` §12.12's, on the bit-14 to 17 engines: the picture sags and runs off in drips; the screen
         *  drops and the new one lands on it like jelly; the screen burns away from the bottom up; a dark pusher squeezes
         *  the screen to a strip that pops off the left edge with a small burst; the screen cracks band by band from the
         *  bottom up and its shards fall away. */
        MELT("melt", "Melt", DamageMsg.FEATURE_FLOW), WOBBLE("wobble", "Wobble", DamageMsg.FEATURE_FLOW),
        FIRE("fire", "Fire", DamageMsg.FEATURE_FLOW or DamageMsg.FEATURE_BURN),
        SQUEEZEPOP("squeezepop", "Squeeze-pop", DamageMsg.FEATURE_FLOW or DamageMsg.FEATURE_SQUEEZE),
        SHATTER("shatter", "Shatter", DamageMsg.FEATURE_FLOW or DamageMsg.FEATURE_FALL),
        /** `FIRMWARE.md` §13.12's, on the bit-18 engine ([TileActs]): the screen leaves as small tiles — a flock that lands
         *  as the new one, dust blown off to one side, tiles that twinkle over from one screen to the other. */
        SWARM("swarm", "Swarm", DamageMsg.FEATURE_TILES), DUST("dust", "Dust", DamageMsg.FEATURE_TILES),
        HOLOGRAM("hologram", "Hologram", DamageMsg.FEATURE_TILES);
        val glyphs: Boolean get() = this == ENCODE || this == MATRIX
        /** Draws from the resident emblem block ([CfwModes.EMBLEM_BLOCK]: the Batman its emblem, Squeeze-pop its
         *  pop-burst) — the shell leaves it out of an act's pick until the block's write is counted. */
        val resident: Boolean get() = this == BATMAN || this == SQUEEZEPOP
        /** Drawn on TILES (§13): its grid, steps and speck count come from the two pictures ([TilePick]). */
        val tiles: Boolean get() = needs and DamageMsg.FEATURE_TILES != 0
        /** Its two halves take their own share of the act's frames ([halves], [Timing.outSteps]): §12's and §13's. */
        val sharesFrames: Boolean get() = needs != 0
        /** Back and leaving the silent clock play its forward form (§12.11, §13.12) — all of those but Dust, whose wind
         *  blows from the other side. */
        val forwardOnly: Boolean get() = needs != 0 && this != DUST
        companion object { fun of(id: String): Effect? = entries.firstOrNull { it.id == id } }
    }

    /** The effects each tier offers, in its rows' order — `MOTION.md` §7's (Close/Back: Select's, each reversed in time
     *  except those that play forward ([Effect.forwardOnly])). */
    fun effectsOf(tier: Tier): List<Effect> = when (tier) {
        Tier.SELECT, Tier.BACK -> listOf(Effect.DEPTH, Effect.WARP, Effect.FLIP, Effect.FALL, Effect.GLITCH, Effect.ENCODE, Effect.MATRIX, Effect.EXPLODE,
            Effect.BATMAN, Effect.CRT, Effect.MELT, Effect.WOBBLE, Effect.FIRE, Effect.SQUEEZEPOP, Effect.SHATTER,
            Effect.SWARM, Effect.DUST, Effect.HOLOGRAM)
        Tier.LOCK -> listOf(Effect.FADE, Effect.BUILD, Effect.MATRIX, Effect.ENCODE, Effect.GLITCH, Effect.EXPLODE, Effect.BATMAN, Effect.CRT,
            Effect.MELT, Effect.WOBBLE, Effect.FIRE, Effect.SQUEEZEPOP, Effect.SHATTER, Effect.SWARM, Effect.DUST, Effect.HOLOGRAM)
    }

    /** §12.11's offer gate: [effect] is offered on a session whose DamageCaps [features] hold every bit it needs. */
    fun offers(effect: Effect, features: Int): Boolean = features and effect.needs == effect.needs

    /** The effects a tier offers on a session with [features] — its rows, and what its pick draws from. The stored checks
     *  are not filtered by it: a check made on a session with the bits is kept on one without them. */
    fun offered(tier: Tier, features: Int): List<Effect> = effectsOf(tier).filter { offers(it, features) }

    /** The tier's effects as first stored — what a stored value that names nothing this build draws reads as. */
    fun defaultsOf(tier: Tier): List<Effect> = if (tier == Tier.LOCK) listOf(Effect.FADE) else listOf(Effect.DEPTH)

    /** Steps a half and the period (OS ticks) for a tier's `length` (ms) and `frames` (0 = Auto: about one frame per
     *  45 ms, the measured step of the scroll pans — `MOTION.md` §7's "450 ms at 10 frames"). Each half is half the length;
     *  an in-place or `new` step costs ≈ 1–3 ms (§7.12, I), so the period is set by the length and frames. */
    data class Timing(val steps: Int, val period: Int,
                      /** The out half's steps where they differ from the in half's [steps] (the share of [Effect.sharesFrames],
                       *  [timingFor]); every other effect plays [steps] in both halves. */
                      val outSteps: Int = steps) {
        /** The act's nominal length in ms: both halves' steps at P ticks (a tick is 1/1024 s). */
        val wholeMs: Long get() = (outSteps + steps).toLong() * period * 1000L / 1024
    }

    /** As `MOTION.md` §7 has it ("a transition always plays in full at the tier's length — the
     *  length holds, frames give"): where the setting's frames would need a period outside the engine's 16..128 ticks, the
     *  frames give — at most as many steps a half as keep the period at 16 ticks or more (225 and 300 ms at 16 frames and
     *  more: 14 and 18 frames), at least as many as keep it at 128 or less (600 ms at 4 frames: 6; 800 ms at 4 and 6: 8) —
     *  so every length plays within a tick a step of itself at every frame count the rows offer, at every effect. */
    fun timing(lengthMs: Int, frames: Int): Timing {
        val half = lengthMs * 1.024 / 2                                         // a half's length in ticks
        val most = maxOf(1, Math.floor(half / CfwModes.MOTION_PERIODS.first).toInt())     // the floor: 16 ticks a step
        val fewest = Math.ceil(half / CfwModes.MOTION_PERIODS.last).toInt()               // the ceiling: 128 ticks a step
        val steps = stepsOf(lengthMs, frames).coerceAtMost(most).coerceAtLeast(fewest)
        // the period's bound to the engine's range acts only on a length outside the rows' (under 32 ms)
        return Timing(steps, unclamped(lengthMs, steps).coerceIn(CfwModes.MOTION_PERIODS.first, CfwModes.MOTION_PERIODS.last))
    }

    private fun stepsOf(lengthMs: Int, frames: Int, autoMax: Int = 16): Int =
        maxOf(1, (if (frames > 0) frames else (Math.round(lengthMs / 45.0).toInt().coerceIn(4, autoMax) + 1) / 2 * 2) / 2)

    /** The seven transitions he has played on glass
     *  play their own fit under `Auto`, not clamped at 16 frames: as many steps a half as the length holds at the fit's
     *  period where the effect has a step fit (Warp, Flip, Encode, Matrix), and `Auto`'s one frame a 45 ms without the
     *  cap where it has none (Fall, Glitch, Explode: their step is the in-place ≈ 1–3 ms, §7.12, I). The lift changes no
     *  term of the fit; an explicit `Frames` is honoured, and the tiers' `Frames` default (10) is his. */
    val OWN_FIT_UNDER_AUTO: Set<Effect> = setOf(Effect.WARP, Effect.FLIP, Effect.FALL, Effect.GLITCH, Effect.ENCODE, Effect.MATRIX, Effect.EXPLODE)
    private fun unclamped(lengthMs: Int, steps: Int): Int = Math.round(lengthMs / 2.0 / steps * 1.024).toInt()

    /**
     * The DM spec §3, "the length holds, frames give": Encode's and Matrix's step is longer than the period [timing] gives
     * at short lengths and many frames, so their period is the larger of that one and the step's fit, and their frames the
     * fewer of the tier's and what the length holds at that period (even, at least 2). The step (I, the spec's model on
     * §7.12's fast-path figure): 0.5 ms + 0.036 µs a pixel of the area + 0.058 ms a cell (Encode, the larger half) or 0.065
     * ms a lit rain cell (Matrix); the period ⌈⌈ms·1.024⌉·1.10⌉ ticks in 16..128. Warp and
     * Flip too, on the step his glasses measured ([WARP_STEP_MS_352], [FLIP_STEP_MS_352]: the larger half's, since both
     * halves share one period), carried to the area by the same form — 0.5 ms + a rate per pixel of the area, the rate
     * his 640 × 352 gives (modeled at the other heights). For all
     * four: where the fit gave the frames, the period is then the whole tick that fills the half with them
     * (⌊length·1.024 / frames⌋, at least the fit, at most 128) — a half plays its length less under a tick a step, as the
     * effects off the fit do. The Batman and CRT under `Auto` play their own fit, not
     * clamped at 16 frames — as many steps a half as the length holds at 16 ticks, the floor (their period from the length;
     * the Batman's peak steps fold on the glasses — field 9 says by how much — and CRT's step, 0.5 ms + 0.036 µs a pixel of
     * its in half's tracks, is 14 ticks at 640 × 480, under the floor at every height, so its fit is the floor), so 28
     * frames at 450 ms; an explicit `Frames` plays as [timing] gives it, as for every effect. Every other effect: [timing].
     */
    fun timingFor(effect: Effect, lengthMs: Int, frames: Int, area: Rect, cells: Int = 0): Timing {
        if (effect.sharesFrames) return halves(effect, lengthMs, frames, stepMs(effect, area))
        val base = timing(lengthMs, frames)
        // `Auto`'s lift for the effects he has seen ([OWN_FIT_UNDER_AUTO]), the Batman and CRT
        val auto = frames <= 0 && (effect in OWN_FIT_UNDER_AUTO || effect == Effect.BATMAN || effect == Effect.CRT)
        val px = area.w.toDouble() * area.h
        val ms = when (effect) {
            Effect.ENCODE -> 0.5 + 0.036e-3 * px + 0.058 * cells
            Effect.MATRIX -> 0.5 + 0.036e-3 * px + 0.065 * rainCols(area) * RAIN_TRAIL
            Effect.WARP -> 0.5 + (WARP_STEP_MS_352 - 0.5) * px / MEASURED_PX
            Effect.FLIP -> 0.5 + (FLIP_STEP_MS_352 - 0.5) * px / MEASURED_PX
            Effect.BATMAN, Effect.CRT -> 0.0                       // the period from the length: the floor, 16 ticks
            else -> return if (auto) stepsOf(lengthMs, 0, 2 * Motion.MAX_STEPS).let { t ->
                Timing(t, unclamped(lengthMs, t).coerceIn(CfwModes.MOTION_PERIODS.first, CfwModes.MOTION_PERIODS.last)) } else base
        }
        val fit = Math.ceil(Math.ceil(ms * 1.024) * 1.10).toInt().coerceIn(CfwModes.MOTION_PERIODS.first, CfwModes.MOTION_PERIODS.last)
        // the frames give only to a longer period — at the setting's own period (rounded to whole
        // ticks, so 2·T·P may pass the length by under a tick a step) the setting's frames play, as for every other effect;
        // that period is never the clamp's ([timing] holds the length at the floor and the ceiling)
        if (!auto && fit <= base.period) return base
        // under the lift, as many frames as the length holds at the fit ([OWN_FIT_UNDER_AUTO], the Batman's and CRT's: one form)
        val held = Math.floor(lengthMs * 1.024 / fit).toInt()
        val f = ((if (auto) held.coerceAtMost(2 * Motion.MAX_STEPS) else minOf(base.steps * 2, held)) / 2 * 2).coerceAtLeast(2)
        // the length holds — once the fit has
        // given the frames, the period stretches to the whole tick that fills the half; never under the fit (one step a
        // half already past the length keeps it), and at the period's limit, 128, the half plays T × 128
        return Timing(f / 2, maxOf(fit, Math.floor(lengthMs * 1.024 / f).toInt()).coerceAtMost(CfwModes.MOTION_PERIODS.last))
    }

    /**
     * A §12 effect's timing (§12.11 "the fit"): its step from §12.4–§12.7's figures on the phone's fit form (I,
     * `ANIM-B1-spec.md` §2.1, §2.3–§2.5: Melt and Wobble 8.8 / 11.7 ms, Fire 11.3 / 14.3 ms, Squeeze-pop's profiled
     * column map 17.8 / 24.0 ms, Shatter's model 3 9.8 / 12.9 ms at 640 × 352 / 480, carried to
     * the area linearly through both), the period ⌈⌈ms·1.024⌉·1.10⌉ ticks in 16..128 as every fit's. The frames, both
     * halves together: under `Auto` as many as the length holds at that period, not rounded to even (19 at 300 ms and 28
     * at 450 ms at 352 — his bar is 19 frames); an explicit `Frames` value is honoured, giving only where the period would
     * pass 128 ticks or fall under the fit. The out half takes the effect's [outShare] of them (§12.12's at 450 ms and
     * 352, the same fraction at every other length and height: modeled), each half at least [LEAST_STEPS]; the period is
     * the whole tick that fills the length with them, never under the fit. [ms] is the step's time: [stepMs]'s, or a TILES
     * effect's from its count ([TilePick]).
     */
    internal fun halves(e: Effect, lengthMs: Int, frames: Int, ms: Double): Timing {
        val ticks = lengthMs * 1.024
        val fit = maxOf(CfwModes.MOTION_PERIODS.first, Math.ceil(Math.ceil(ms * 1.024) * 1.10).toInt()).coerceAtMost(CfwModes.MOTION_PERIODS.last)
        val held = Math.floor(ticks / fit).toInt()
        val fewest = Math.ceil(ticks / CfwModes.MOTION_PERIODS.last).toInt()
        val f = (if (frames <= 0) held else minOf(frames, held)).coerceAtMost(Motion.MAX_STEPS).coerceAtLeast(maxOf(fewest, 2 * LEAST_STEPS))
        val out = maxOf(LEAST_STEPS, Math.round(f * outShare(e)).toInt())
        return Timing(maxOf(LEAST_STEPS, f - out), maxOf(fit, Math.floor(ticks / f).toInt()).coerceAtMost(CfwModes.MOTION_PERIODS.last), outSteps = out)
    }

    /** A §12 effect's step (ms) over [area] on the phone's fit form, modeled: its figures at 640 × 352 and 640 × 480,
     *  carried to the area linearly through both. A TILES effect's follows its pictures ([TilePick]), so it has none here. */
    fun stepMs(e: Effect, area: Rect): Double {
        if (e.tiles) throw LintError("${e.label}'s step is counted from its two pictures (TilePick)")
        val (at352, at480) = when (e) { Effect.FIRE -> FIRE_STEP_MS; Effect.SQUEEZEPOP -> SQUEEZE_STEP_MS; Effect.SHATTER -> SHATTER_STEP_MS; else -> FLOW_STEP_MS }
        return at352 + (at480 - at352) * (area.w.toDouble() * area.h - PX_352) / (PX_480 - PX_352)
    }

    /** §12.12's out half's share of the frames at 450 ms and 352 (Melt 7 of 28, Wobble 6 of 28, Fire 7 of 28,
     *  Squeeze-pop 8 of 28, Shatter 6 of 28), and §13.12's (Swarm and Hologram 9 of 28, Dust 8 of 28). */
    fun outShare(e: Effect): Double = when (e) { Effect.WOBBLE, Effect.SHATTER -> 6.0 / 28; Effect.SQUEEZEPOP -> 8.0 / 28
        Effect.SWARM, Effect.HOLOGRAM -> 9.0 / 28; Effect.DUST -> 8.0 / 28; else -> 7.0 / 28 }
    /** The fewest steps a §12 half plays (modeled: under `Auto` it never binds; at `Frames` 4 it gives 2 + 2). */
    const val LEAST_STEPS = 2
    /** The step (ms) at 640 × 352 and 640 × 480 on the phone's fit form, modeled (`ANIM-B1-spec.md` §2.1, §2.4). */
    private val FLOW_STEP_MS = 8.8 to 11.7
    private val FIRE_STEP_MS = 11.3 to 14.3
    /** Squeeze-pop's step (ms) at 640 × 352 and 640 × 480 on its profiled column map's fit form, modeled (`ANIM-B1-spec.md` §2.3). */
    private val SQUEEZE_STEP_MS = 17.8 to 24.0
    /** Shatter's step (ms) at 640 × 352 and 640 × 480: PIECES model 3 with its edges on the fit form, modeled
     *  (`FIRMWARE.md` §12.7 (`ANIM-B1-spec.md` §2.5)). */
    private val SHATTER_STEP_MS = 9.8 to 12.9
    private const val PX_352 = 640.0 * 352
    private const val PX_480 = 640.0 * 480

    /** Warp's step on his glasses, measured (his glasses at stage 5, height 352,
     *  5 steps a half at P 46): the largest step-drawing time RIGHT reported for its out half, 58.5–58.8 ms over 5 Selects,
     *  each folding one step; its in half 11.5–48.5 ms. */
    const val WARP_STEP_MS_352 = 58.8
    /** Flip's step on his glasses, measured (as [WARP_STEP_MS_352]): its out half 60.3 ms over 2
     *  Selects, each folding one step; its in half 20.0–20.1 ms. */
    const val FLIP_STEP_MS_352 = 60.3
    /** The area those two were measured over: 640 × 352. */
    private const val MEASURED_PX = 640.0 * 352

    /** What Encode and Matrix draw from: [rain] the atlas face the rain draws (Matrix); the leaving and the
     *  arriving screens' cells (Encode), whose lists are laid out from [reserveAt4] in at most [reserveRoom] bytes. */
    class Glyphs(val rain: CellLists.Face? = null, val leaving: CellLists.Screen? = null, val arriving: CellLists.Screen? = null,
                 val reserveAt4: Int = 0, val reserveRoom: Int = 0) {
        /** The larger half's cells (Encode's step fit). */
        val cells: Int get() = maxOf((leaving as? CellLists.Screen.Cells)?.cells ?: 0, (arriving as? CellLists.Screen.Cells)?.cells ?: 0)
    }

    /** One cache write a transition makes besides its slot's: [at4] and its bytes. */
    class Write(val at4: Int, val bytes: ByteArray)

    // ------------------------------------------------------------------------------------------------- the paths
    enum class EaseKind { LINEAR, OUT, IN;
        /** Reversed in time: E'[j] = 4096 − E[n − j]. */
        val reversed: EaseKind get() = when (this) { LINEAR -> LINEAR; OUT -> IN; IN -> OUT }
    }

    /** One half's far pose: a uniform move ([dxL] / [dxR] per lens, [dy]), a shrink to [w] × [h] at the centre (0 on an
     *  axis: unscaled), a radial spread by the factor [spread] (1/4096) over a [gw] × [gh] grid, slices ([slices] of them,
     *  one column) torn sideways by up to [tear] px, or none of these (a level only); [level] the far pose's level. */
    data class Path(val dxL: Int = 0, val dxR: Int = 0, val dy: Int = 0, val w: Int = 0, val h: Int = 0,
                    val spread: Int = 0, val gw: Int = 8, val gh: Int = 6, val slices: Int = 0, val tear: Int = 0,
                    val level: Int = 15, val ease: EaseKind = EaseKind.LINEAR,
                    /** Layer new only: the random model's hash takes the step (opt bit 6) / the pieces' stagger. */
                    val reseed: Boolean = false, val stagger: Boolean = false) {
        val scales: Boolean get() = w != 0 || h != 0
    }

    /** The out half's path and the in half's, for a forward play ([Effect]'s own direction) over [area]. */
    private fun paths(e: Effect, area: Rect, depth: Int): Pair<Path, Path> {
        val d = DEPTH_PX.coerceAtMost(maxOf(4, 16 - depth))      // further back by up to 8 px, inside the 16-px budget
        return when (e) {
            // the screen recedes and fades; the next comes forward out of the dark (both halves)
            Effect.DEPTH -> Path(dxL = -d, dxR = d, level = 0, ease = EaseKind.OUT) to Path(dxL = -d, dxR = d, level = 0, ease = EaseKind.OUT)
            // shrinks into the distance, dimming; the next grows out of it
            Effect.WARP -> Path(w = maxOf(1, area.w / 8), h = maxOf(1, area.h / 8), level = 4, ease = EaseKind.IN) to
                Path(w = maxOf(1, area.w / 8), h = maxOf(1, area.h / 8), level = 4, ease = EaseKind.OUT)
            // a card turned edge-on, then the other face turned back
            Effect.FLIP -> Path(w = 1, ease = EaseKind.IN) to Path(w = 1, ease = EaseKind.OUT)
            // falls out of the bottom under gravity; the next falls in from above and settles
            Effect.FALL -> Path(dy = area.h, ease = EaseKind.IN) to Path(dy = -area.h, ease = EaseKind.OUT)
            // slices torn sideways, more each step; the next arrives torn, the tears re-dealt each step and closing
            Effect.GLITCH -> Path(slices = SLICES, tear = TEAR_PX, level = 5) to Path(slices = SLICES, tear = TEAR_PX, level = 5, reseed = true)
            // pieces fly outward; the next assembles from them
            Effect.EXPLODE -> Path(spread = SPREAD, level = 0, ease = EaseKind.OUT) to Path(spread = SPREAD, level = 0, ease = EaseKind.OUT)
            Effect.FADE -> Path(level = 0) to Path(level = 0)
            // its out half Explode's; its in half the pieces arriving one after another
            Effect.BUILD -> Path(spread = SPREAD, level = 0, ease = EaseKind.OUT) to Path(spread = SPREAD, level = 0, stagger = true)
            Effect.ENCODE, Effect.MATRIX -> throw LintError("${e.label} is not a path (C3 DM-T: [build] draws it from the atlas)")
            Effect.BATMAN, Effect.CRT, Effect.MELT, Effect.WOBBLE, Effect.FIRE, Effect.SQUEEZEPOP, Effect.SHATTER,
            Effect.SWARM, Effect.DUST, Effect.HOLOGRAM -> throw LintError("${e.label} is not a path ([build] has a builder of its own for it)")
        }
    }

    // --------------------------------------------------------------------------------------------- the programs
    /** A transition's two programs and the records that hold them, laid out from [at4] (4-byte units) in one blob. */
    class Built internal constructor(val effect: Effect, val reversed: Boolean, val area: Rect, val timing: Timing,
                                     val out: MotionProgram, val inn: MotionProgram, val at4: Int, val blob: ByteArray,
                                     /** Encode: the out half's cell lists (written with the records) and the in half's (above the
                                      *  out lists: with the records when the three fit one compressed message, else after the
                                      *  out PLAY, where they meet no range the out half reads). */
                                     val outLists: Write? = null, val inLists: Write? = null,
                                     /** A TILES effect's pick: its grid, count and `sb`. */
                                     val tiles: TilePick? = null) {
        /** The out half's and the in half's C (§7.12, u) and the sum the PLAY-AFTER is judged by (the in half waits on
         *  the out half: the larger). Each worked out once a plan, at its first read, and kept —
         *  the share check, the PLAY, the PLAY-AFTER and the `owed:` line read these. */
        val outCost: Long by lazy { out.cost() }
        val inCost: Long by lazy { inn.cost() }
        fun describe(): String = "${effect.label}${if (reversed) " reversed" else ""} over $area, " +
            (if (timing.outSteps == timing.steps) "${timing.steps} steps a half" else "${timing.outSteps} + ${timing.steps} steps (out + in)") + " at P ${timing.period}, " +
            "records ${blob.size} B at off4 $at4 (out ${out.bytes.size} B, in ${inn.bytes.size} B), C out ${outCost} / in ${inCost} u" +
            (outLists?.let { o -> ", cell lists ${o.bytes.size} B at off4 ${o.at4} (out) and ${inLists?.bytes?.size} B at off4 ${inLists?.at4} (in)" } ?: "") +
            (if (effect.glyphs) ", glyph walk ${maxOf(out.walkBytes(), inn.walkBytes())} B" else "") +
            (tiles?.let { ", ${it.describe()}, ${maxOf(outCost, inCost) * 100 / Motion.BUDGET_CAP} % of the step budget" } ?: "")
        /** The bytes Encode's lists take in the stage reserve, both halves' (null: none — every other
         *  effect, or an Encode whose screens hold no cell). */
        val listsRange: IntRange? get() = listOfNotNull(outLists, inLists).takeIf { it.isNotEmpty() }
            ?.let { ws -> ws.minOf { it.at4 * 4 } until ws.maxOf { it.at4 * 4 + it.bytes.size } }
        /** The DM spec §3: each half at most [SHARE_MAX] of the step budget's cap, alone (the rest is for what else draws). */
        val withinShare: Boolean get() = maxOf(outCost, inCost) * 100 <= Motion.BUDGET_CAP * SHARE_MAX_PERCENT
    }

    /**
     * The out and in programs of [effect] over [area] (both lenses), [reversed] in time or not, [depth] the content's
     * disparity (the Depth effect stays inside the 16-px budget), laid out from [at4] in at most [room] bytes: the easing
     * tables first, then the out program, then the in program, 4-byte aligned. [seed] seeds the random slices.
     * Refused ([LintError], its message naming the half) where the glasses would refuse a program, or when the records
     * do not fit [room]. No out half is ever replaced: every effect's out program is taken at every height, length and
     * frame count (pinned offline), so §7.11's one-step freeze is not built. [plane]
     * is the transition's one plane — the nearer of the leaving and the arriving screen's content planes and Global `Depth`
     * (the shell's) —
     * and Matrix's rain grid sits at it in both halves; [depth] stays Global `Depth`, which only the Depth effect reads.
     * [start]: the rain's out-half travel (the built one unless a comparison names another). [emblem]: the record a
     * resident effect draws from the emblem block — the Batman's emblem, Squeeze-pop's pop-burst. [tiles]: the pick a
     * TILES effect plays, made over this act's pictures — its seed and timing are the programs'.
     */
    fun build(effects: Motion.Effects, effect: Effect, reversed: Boolean, area: Rect, timing: Timing, at4: Int, room: Int,
              depth: Int = 8, seed: Int = 0x5EED, glyphs: Glyphs? = null, plane: Int = depth, start: RainStart = RAIN_START,
              emblem: Motion.Source.Record? = null, tiles: TilePick? = null): Built {
        if (effect.tiles) {
            val pick = tiles ?: throw LintError("${effect.label}: its two pictures were not counted")
            if (pick.effect != effect || pick.reversed != reversed || pick.area != area || pick.timing != timing)
                throw LintError("${effect.label}: the pick is another act's (${pick.effect.label} over ${pick.area})")
            return TileActs.build(effects, pick, at4, room)
        }
        if (effect == Effect.BATMAN) return batman(effects, reversed, area, timing, at4, room, plane,
            emblem ?: throw LintError("The Batman: the emblem block is not on the glasses"))
        if (effect == Effect.CRT) return crt(effects, reversed, area, timing, at4, room, plane)
        // §12.11: Back and leaving the clock play the forward form; the act's seed makes the profiles
        if (effect == Effect.MELT) return melt(effects, area, timing, at4, room, seed)
        if (effect == Effect.WOBBLE) return wobble(effects, area, timing, at4, room)
        if (effect == Effect.FIRE) return fire(effects, area, timing, at4, room, seed)
        if (effect == Effect.SQUEEZEPOP) return squeezepop(effects, area, timing, at4, room,
            emblem ?: throw LintError("Squeeze-pop: the emblem block's pop-burst is not on the glasses"))
        if (effect == Effect.SHATTER) return shatter(effects, area, timing, at4, room, seed)
        if (effect == Effect.MATRIX) return matrix(effects, reversed, area, timing, at4, room, seed, glyphs, plane, start)
        if (effect == Effect.ENCODE) return encode(effects, reversed, area, timing, at4, room, seed,
            glyphs ?: throw LintError("Encode: no cells were recorded for it"))
        val (o, i) = paths(effect, area, depth)
        // forward: out runs O on the panel, in runs I from the shadow; reversed in time: out runs I backwards on the
        // panel (identity → I's far pose, its ease reversed), in runs O backwards from the shadow
        val outPath = if (!reversed) o else i.copy(ease = i.ease.reversed, reseed = false, stagger = false)
        val inPath = if (!reversed) i else o.copy(ease = o.ease.reversed)
        val n = timing.steps
        var off = at4
        val outTable = tableFor(outPath.ease, n, off)?.also { off += words(it.record.size) }
        val inTable = tableFor(inPath.ease, if (inPath.stagger) n - stagger(n) else n, off)
        if (inPath.stagger && inTable != null) throw LintError("a staggered in half takes a built-in ease, not a table")
        inTable?.let { off += words(it.record.size) }
        val out = half("out") { Motion.program2(off, effects, own = true) { inPlace(this, outPath, area, n, outTable ?: easeOf(outPath.ease), seed) } }
        off += words(out.bytes.size)
        val inn = half("in") { Motion.program2(off, effects, own = true, land = true) { fromShadow(this, inPath, area, n, inTable ?: easeOf(inPath.ease), seed) } }
        off += words(inn.bytes.size)
        val size = (off - at4) * 4
        if (size > room) throw LintError("the transition's records are $size B, past the $room B their slot holds")
        val blob = ByteArray(size)
        for ((o4, b) in out.records + inn.records) b.copyInto(blob, (o4 - at4) * 4)
        return Built(effect, reversed, area, timing, out, inn, at4, blob)
    }

    /**
     * Matrix's rain over an area for one face at one disparity: cells [cw] × [ch] — a column 1.5 times the face's
     * widest letter (at least [RAIN_CW_MIN]) so its characters stand in separate vertical lines, a row the face's box
     * height (at least [RAIN_CH_MIN]) — [rows] = R, a trail of a third of them, the columns' start offsets spread over R
     * rows, [cols] columns from [xL] on the left lens and [xR] on the right: −d and +d (the content plane's offsets, so a
     * column's cut between the new and the old picture falls on the same content in both eyes) moved left by whole columns
     * until both grids start at or left of the area, and enough of them to reach its right edge on both.
     */
    class RainGrid(val cw: Int, val ch: Int, val rows: Int, val trail: Int, val spread: Int, val cols: Int, val xL: Int, val xR: Int,
                   /** The area's width (which columns lie whole inside it on both lenses). */
                   val areaW: Int) {
        val perLens: Boolean get() = xL != xR
        /** §7.6: the columns' start offsets o_c = H2(seed, c) mod (spread + 1) for the rain record's hash seed [s]. */
        fun offsets(s: Int): IntArray = IntArray(cols) { c -> wm.damage.core.sim.EffectsSim.umod(wm.damage.core.sim.EffectsSim.h2(s, c), spread + 1) }
        /** Column [c]'s cells lie whole inside the area on both lenses: a head that enters a row there changes both pictures. */
        fun wholeOnBoth(c: Int): Boolean = whole(xL, c) && whole(xR, c)
        /** Column [c]'s cells lie whole inside the area on the lens whose grid starts at [x]. */
        fun whole(x: Int, c: Int): Boolean = x + c * cw >= 0 && x + (c + 1) * cw <= areaW
    }

    fun rainGrid(area: Rect, face: CellLists.Face, depth: Int): RainGrid {
        val cw = maxOf(RAIN_CW_MIN, (3 * face.widestAlpha + 1) / 2).coerceAtMost(RAIN_CELL_MAX)
        val ch = maxOf(RAIN_CH_MIN, face.lineH).coerceAtMost(RAIN_CELL_MAX)
        val rows = (area.h + ch - 1) / ch
        val d = kotlin.math.abs(depth)
        val k = (d + cw - 1) / cw
        val cols = ((area.w + d + k * cw + cw - 1) / cw).coerceIn(1, 128)
        return RainGrid(cw, ch, rows, ((rows + 2) / 3).coerceIn(4, 32), rows.coerceAtMost(255), cols, -depth - k * cw, depth - k * cw, area.w)
    }

    /**
     * Matrix's travel tables over [n] steps a half for [grid] and the rain's hash seed [s]: E[1..n]
     * of the out half's drops and of the in half's rain. The out half's heads come in over the old screen no further than
     * one trail by step n − 1, so no head passes its trail (no cell above a trail: the out half has no new picture to leave
     * there); its last value is 4096 (§5.4's E[n]), where the rain lights nothing: its step n repeats step n − 1. How they
     * come in is [start]'s ([RAIN_START]). The in half carries the same heads on from e1, the out half's
     * last drawn value, at its own constant step, so its first value lies one of its steps past it. [seed] is the hash seed
     * both halves' rain records take: [s], or for B and C the first after it whose columns give every drawn out step a
     * picture of its own (a narrow grid whose earliest column sits at an edge: 1 seed in 65,536 at 288 with 18-px columns
     * at depth 8, modeled — `TransitionsTest`); refused ([LintError]) when none of [RAIN_SEED_TRIES] seeds does (never
     * reached in 517,440 swept acts, modeled). Null for one step a half (no step n − 1: the hold, then the rain).
     */
    class RainTravel(val out: IntArray, val inn: IntArray, val e1: Int, val seed: Int)

    fun rainTravel(grid: RainGrid, n: Int, s: Int, start: RainStart = RAIN_START): RainTravel? {
        if (n < 2) return null
        val shape: ((Double) -> Double)? = when (start) {
            RainStart.AS_BUILT -> null
            RainStart.GATHERING -> { u -> RAIN_LIFT + (1 - RAIN_LIFT) * u * Math.sqrt(u) }
            RainStart.SETTLING -> { u -> (1 - u).let { v -> RAIN_LIFT + (1 - RAIN_LIFT) * (1 - v * Math.sqrt(v)) } }
        }
        var seed = s
        val out = if (shape == null) rainOutAsBuilt(grid, n)
            else (0 until RAIN_SEED_TRIES).firstNotNullOfOrNull { i -> rainOutShaped(grid, n, (s + i) and 0xFFFF, shape)?.also { seed = (s + i) and 0xFFFF } }
                // no shared-picture fallback — Matrix leaves the act's pick with this reason
                ?: throw LintError("Matrix: none of $RAIN_SEED_TRIES rain seeds from $s gives each of the out half's ${n - 1} drawn steps a picture of its own " +
                    "(${grid.cols} columns of ${grid.cw} px over ${grid.rows} rows of ${grid.ch} px)")
        val e1 = out[n - 2]
        return RainTravel(out, IntArray(n) { j -> e1 + ((4096 - e1) * (j + 1)) / n }, e1, seed)
    }

    /**
     * The out half's travel, whose start must answer the tap: three candidates to compare by
     * eye; [RAIN_START] is the one built. [AS_BUILT] (A): from rest, gathering speed, e1·(t/(n − 1))² — at 8
     * steps its first three frames are one picture and on some seeds its first step lights nothing. [GATHERING] (B) and
     * [SETTLING] (C) read the act's own start offsets ([rainOutShaped]): their first step lights the earliest column whole
     * on both lenses on every seed, about a quarter of the way in, and every drawn step changes the picture; B then
     * gathers speed into the hold at the join (a stop), C slows into it (the drops settle, then fall).
     */
    enum class RainStart { AS_BUILT, GATHERING, SETTLING }
    val RAIN_START = RainStart.SETTLING
    /** B's and C's first step: this share of the way from the first cell to the last value no head passes its trail at. */
    private const val RAIN_LIFT = 0.25
    /** B and C: the seeds tried after the act's own for one whose drawn out steps each show a picture of their own. */
    private const val RAIN_SEED_TRIES = 16

    /** A: E[t] = ⌊e1·t² / (n − 1)²⌋ to e1 = ⌊(trail − 1)·4096 / (R + trail)⌋, then 4096. */
    private fun rainOutAsBuilt(grid: RainGrid, n: Int): IntArray {
        val e1 = ((grid.trail - 1) * 4096) / (grid.rows + grid.trail)
        return IntArray(n) { j -> if (j == n - 1) 4096 else (e1 * (j + 1) * (j + 1)) / ((n - 1) * (n - 1)) }
    }

    /**
     * B and C: the out half's E[1..n − 1] between eLo — where the earliest column whole on both lenses enters its first row
     * (§7.6: head_c ≥ j from e = ⌈(j + o_c)·4096 / (R + o_c + trail)⌉) — and eHi, the last value at which no column's head
     * passes its trail (its least offset's head at trail − 1), at eLo + (eHi − eLo)·[shape](u), u = (t − 1)/(n − 2), the
     * shape 0.25 at u = 0 and 1 at u = 1; then E[n] = 4096. The picture changes only where a head enters a row, so each value
     * is moved inside the run between two such changes the fewest steps that give every drawn step a change of its own (a
     * forward pass, then a backward one inside eHi). On every seed step 1 lights at least one cell on both lenses. Where the
     * columns whole on both lenses enter fewer rows below eHi than there are drawn steps, null (the caller tries the next
     * seed, and refuses Matrix after [RAIN_SEED_TRIES]).
     */
    private fun rainOutShaped(grid: RainGrid, n: Int, s: Int, shape: (Double) -> Double): IntArray? {
        val o = grid.offsets(s)
        val r = grid.rows; val tr = grid.trail
        val oa = o.min()
        val eHi = ((tr + oa) * 4096 + (r + oa + tr) - 1) / (r + oa + tr) - 1
        val found = IntArray(grid.cols * minOf(tr, r))
        var k = 0
        for (c in 0 until grid.cols) if (grid.wholeOnBoth(c)) for (j in 0 until minOf(tr, r)) {
            val e = ((j + o[c]) * 4096 + (r + o[c] + tr) - 1) / (r + o[c] + tr)
            if (e <= eHi) found[k++] = e
        }
        found.sort(0, k)
        var m = 0
        for (i in 0 until k) if (m == 0 || found[i] != found[m - 1]) found[m++] = found[i]
        if (m < n - 1) return null
        val at = found.copyOf(m)
        val eLo = at[0]
        val target = IntArray(n - 1) { t -> eLo + ((eHi - eLo) * shape(if (n <= 2) 1.0 else t.toDouble() / (n - 2))).toInt() }
        // the last change at or below each target, then each step its own change, inside the m there are
        val idx = IntArray(n - 1) { t -> at.count { it <= target[t] } - 1 }
        var prev = -1
        for (t in idx.indices) { idx[t] = maxOf(idx[t], prev + 1); prev = idx[t] }
        var next = m
        for (t in idx.indices.reversed()) { idx[t] = minOf(idx[t], next - 1); next = idx[t] }
        return IntArray(n) { j ->
            if (j == n - 1) 4096
            else idx[j].let { i -> target[j].coerceIn(at[i], if (i + 1 < m) at[i + 1] - 1 else eHi) }
        }
    }

    /**
     * Matrix (`MOTION.md` §7). The out half holds the panel's picture —
     * PIECES layer old, uniform, no move, level 15 → 15 (§7.2: it moves no pixel; §7.4: G is the identity) — and over it
     * the rain's heads come in from the top edge ([rainTravel]: reveal 0, nothing above any trail, so the old picture stays
     * but for the lit cells), while the arriving frame lands behind it. A rain segment ends past the bottom at its last
     * step (its heads reach R + trail at E = 4096, §7.6), so the out half's step T paints nothing and repeats step T − 1:
     * the one step at which it does not repaint what the step before painted (§7.11's phone rule, bent there and only
     * there: a lens that folds step T − 1 shows step T − 2's shorter trails for one period; the in half's
     * first step covers every cell either drew). The in half is the same rain carried on — the same seed, grid and
     * characters — with reveal 1, in place: below each head the old picture, above each trail the shadow; LAND at step T,
     * where the rain would paint the shadow everywhere. Each column its own start and a constant speed in each half, the
     * late starters faster; fill 0 behind each character, the head at 15 fading to [RAIN_TAIL_LVL], each cell keeping one
     * character ([RAIN_FLICKER]) through both halves. RAIN falls one way: Back's records are
     * Select's.
     */
    private fun matrix(effects: Motion.Effects, reversed: Boolean, area: Rect, timing: Timing, at4: Int, room: Int, seed: Int, g: Glyphs?,
                       plane: Int, start: RainStart): Built {
        val face = g?.rain ?: throw LintError("Matrix: no face the glasses hold has a letter or a digit")
        if (face.alphabet.isEmpty()) throw LintError("Matrix: the face ${face.spec} holds no letter or digit")
        val n = timing.steps
        val grid = rainGrid(area, face, plane)
        val travel = rainTravel(grid, n, (seed + 1) and 0xFFFF, start)
        val s = travel?.seed ?: ((seed + 1) and 0xFFFF)
        var off = at4
        val alphabet = Motion.Alphabet(off, face.alphabet).also { off += words(it.bytes.size) }
        fun record(reveal: Int) = Motion.Rain(off, grid.cols, grid.trail, grid.cw, grid.ch, face.font, alphabet, headLvl = 15, tailLvl = RAIN_TAIL_LVL,
            reveal = reveal, fillLvl = 0, spread = grid.spread, flicker = RAIN_FLICKER).also { off += 4 }
        val drops = travel?.let { record(0) }
        val rain = record(1)
        fun table(e: IntArray) = Motion.Ease.Table(off, e).also { off += words(it.record.size) }
        val outEase = travel?.let { table(it.out) }
        val inEase: Motion.Ease = travel?.let { table(it.inn) } ?: Motion.Ease.Linear
        val out = half("out") { Motion.program2(off, effects, own = true) {
            track(area, Motion.Backdrop.None) { pieces(Motion.LAYER_OLD, n, Motion.Ease.Linear, lvl0 = 15, lvl1 = 15) }
            if (drops != null && outEase != null) {
                if (grid.perLens) track(area, area, Motion.Backdrop.None) { rain(drops, n, outEase, x = grid.xL, xR = grid.xR, seed = s) }
                else track(area, Motion.Backdrop.None) { rain(drops, n, outEase, x = grid.xL, seed = s) }
            }
        } }
        off += words(out.bytes.size)
        val inn = half("in") { Motion.program2(off, effects, own = true, land = true) {
            if (grid.perLens) track(area, area, Motion.Backdrop.None) { rain(rain, n, inEase, x = grid.xL, xR = grid.xR, seed = s) }
            else track(area, Motion.Backdrop.None) { rain(rain, n, inEase, x = grid.xL, seed = s) }
        } }
        off += words(inn.bytes.size)
        return Built(Effect.MATRIX, reversed, area, timing, out, inn, at4, blobOf(at4, off, room, out, inn))
    }

    /**
     * Encode. Out half: PIECES uniform layer old over the area — no move, its level 15 → 0 (the
     * dim; in place, the first track) — then one CELLS track per list of the leaving screen: each letter shown, then noise,
     * then gone (its box filled with 0 over the dim). In half: the shadow over the area (backdrop `new`), then one CELLS
     * track per list of the arriving screen: each letter masked, noise, then revealed (32: the box no longer filled), LAND.
     * Reversed in time (Back; leaving the clock) the pair swaps as every effect's does: the out half runs the in half
     * backwards — the leaving picture whole, its letters turning to noise and masked (the dim's level held at 15) — and the
     * in half the out half backwards — the shadow brought up from black (DRAW `new`, level 0 → 15) with its letters
     * masked, noise, then revealed. Each list's track is offset by its plane's disparity (−d left, +d right). The out lists
     * go in the stage reserve with the records' write; the in lists above them — in that write too when the three fit one
     * compressed message, else after the out PLAY (the shell's choice).
     */
    private fun encode(effects: Motion.Effects, reversed: Boolean, area: Rect, timing: Timing, at4: Int, room: Int, seed: Int, g: Glyphs): Built {
        val leaving = g.leaving as? CellLists.Screen.Cells ?: throw LintError("Encode: the leaving screen " + ((g.leaving as? CellLists.Screen.NoFit)?.why ?: "was not recorded"))
        val arriving = g.arriving as? CellLists.Screen.Cells ?: throw LintError("Encode: the arriving screen " + ((g.arriving as? CellLists.Screen.NoFit)?.why ?: "was not recorded"))
        val n = timing.steps
        var why = ""
        val outL = CellLists.lay(leaving, g.reserveAt4, g.reserveRoom, n, out = true) { why = it } ?: throw LintError("Encode: the leaving screen's cells do not fit: $why")
        val inL = CellLists.lay(arriving, outL.end4, g.reserveRoom - outL.blob.size, n, out = false) { why = it }
            ?: throw LintError("Encode: the arriving screen's cells do not fit beside the leaving screen's: $why")
        var off = at4
        val out = half("out") { Motion.program2(off, effects, own = true) {
            track(area, Motion.Backdrop.None) { pieces(Motion.LAYER_OLD, n, Motion.Ease.Linear, lvl0 = 15, lvl1 = if (reversed) 15 else 0) }
            cellTracks(this, outL, area, n, seed)
        } }
        off += words(out.bytes.size)
        val inn = half("in") { Motion.program2(off, effects, own = true, land = true) {
            if (!reversed) track(area, Motion.Backdrop.New) { wait(n) }
            else track(area, Motion.Backdrop.Level(0)) { draw(Motion.Source.New, area.x, area.y, lvl0 = 0, lvl1 = 15, ease = Motion.Ease.Linear, n = n) }
            cellTracks(this, inL, area, n, seed + 1)
        } }
        off += words(inn.bytes.size)
        // every record the programs name is in the slot's blob or in one of the two lists' blobs, byte for byte
        val lists = listOf(outL, inL)
        for ((o4, b) in out.records + inn.records) if (o4 !in at4 until off) {
            val l = lists.firstOrNull { o4 in it.at4 until it.end4 } ?: throw LintError("Encode: a record at off4 $o4 is in neither the slot nor the lists")
            if (!b.contentEquals(l.blob.copyOfRange((o4 - l.at4) * 4, (o4 - l.at4) * 4 + b.size))) throw LintError("Encode: the record at off4 $o4 differs from its list's bytes")
        }
        return Built(Effect.ENCODE, reversed, area, timing, out, inn, at4, blobOf(at4, off, room, out, inn),
            Write(outL.at4, outL.blob).takeIf { outL.blob.isNotEmpty() }, Write(inL.at4, inL.blob).takeIf { inL.blob.isNotEmpty() })
    }

    /**
     * The Batman. Out half (OWN): PIECES uniform layer old,
     * still (no move, f0 = f1 = 0), its level 15 → 0 — the old screen dims to black, in place, the first track — and over
     * it the emblem ([emblem], resident) drawn two-axis from [BATMAN_START_W] px wide to [BATMAN_PEAK_W] at its own aspect,
     * centred on the area at the act's [plane] (left −p, right +p) and coming forward by [BATMAN_FORWARD] px (left +F,
     * right −F), an ease-in table, a source 0 not drawn (opt bit 4: the burst's outside is see-through). Each larger pose
     * covers the last on the firmware's maps (§7.11's later track over a still in-place track — `TransitionsTest` checks
     * every step count the settings reach). In half (OWN + LAND): the shadow brought up from black (backdrop 0, DRAW `new`,
     * level 0 → 15) behind the emblem shrinking back from the peak, forward F → 0, ease-out. Grow-then-shrink is its own
     * reverse in time: Back's and leaving the clock's programs are these.
     */
    private fun batman(effects: Motion.Effects, reversed: Boolean, area: Rect, timing: Timing, at4: Int, room: Int, plane: Int, e: Motion.Source.Record): Built {
        val n = timing.steps
        val h0 = maxOf(1, Math.round(BATMAN_START_W.toDouble() * e.h / e.w).toInt())
        val h1 = maxOf(1, Math.round(BATMAN_PEAK_W.toDouble() * e.h / e.w).toInt())
        // the record's own rect centred on the area: the centre anchors centre every drawn size on it (§7.5, §6.6)
        val x = area.x + (area.w - e.w) / 2; val y = area.y + (area.h - e.h) / 2
        val f = BATMAN_FORWARD
        var off = at4
        val grow = tableFor(EaseKind.IN, n, off)!!.also { off += words(it.record.size) }
        val out = half("out") { Motion.program2(off, effects, own = true) {
            track(area, Motion.Backdrop.None) { pieces(Motion.LAYER_OLD, n, Motion.Ease.Linear, lvl0 = 15, lvl1 = 0, f0 = 0, f1 = 0) }
            track(area, area, Motion.Backdrop.None) { draw(e, x - plane, y, dx = f, xR = x + plane, dxR = -f, n = n, ease = grow, opt = OPT_TRANSPARENT,
                w0 = BATMAN_START_W, w1 = BATMAN_PEAK_W, h0 = h0, h1 = h1, anchor = 1, hAnchor = 1) }
        } }
        off += words(out.bytes.size)
        val inn = half("in") { Motion.program2(off, effects, own = true, land = true) {
            track(area, Motion.Backdrop.Level(0)) { draw(Motion.Source.New, area.x, area.y, lvl0 = 0, lvl1 = 15, ease = Motion.Ease.Linear, n = n) }
            track(area, area, Motion.Backdrop.None) { draw(e, x - plane + f, y, dx = -f, xR = x + plane - f, dxR = f, n = n, ease = Motion.Ease.EaseOut,
                opt = OPT_TRANSPARENT, w0 = BATMAN_PEAK_W, w1 = BATMAN_START_W, h0 = h1, h1 = h0, anchor = 1, hAnchor = 1) }
        } }
        off += words(inn.bytes.size)
        return Built(Effect.BATMAN, reversed, area, timing, out, inn, at4, blobOf(at4, off, room, out, inn))
    }

    /**
     * CRT off/on. Out half (OWN), one track in place: SHRINK of rows alone
     * to a 2-row band at the area's centre (width unscaled, vacated rows 0, an ease-in table) — the old screen squashes
     * into a bright line. In half (OWN + LAND), its n steps in three phases ([crtPhases]): track 0, backdrop 0, waits k1 + k2
     * steps (black on black) then draws the shadow from 2 rows to the area's height at the centre, level 0 → 15, ease-out —
     * the new screen powers on; track 1, over a [CRT_BAND_H]-row band at the centre, draws row 0 (level 15) of a 2 × 2
     * record through the source window, 2 rows tall, from the area's width to 2 px (k1 steps, ease-in: the line shrinks to a
     * dot), then back to the area's width (k2, ease-out: the dot widens to a line), then row 1 (level 0, not drawn under opt
     * bit 4) for one step and holding: the line is gone as the screen comes up. At fewer than 3 steps a half there is no
     * dot phase (track 0 alone). The record rides the act's slot; nothing resident. Its own reverse: Back's programs are
     * these.
     */
    private fun crt(effects: Motion.Effects, reversed: Boolean, area: Rect, timing: Timing, at4: Int, room: Int, plane: Int): Built {
        val n = timing.steps
        val (k1, k2) = crtPhases(n)
        val k3 = n - k1 - k2
        val a = (area.h - 2) shr 1                                 // the band SHRINK keeps at H = 2, anchor centre (§7.5)
        var off = at4
        val squash = tableFor(EaseKind.IN, n, off)!!.also { off += words(it.record.size) }
        val dotIn = if (k1 > 0) tableFor(EaseKind.IN, k1, off)!!.also { off += words(it.record.size) } else null
        val dot = CfwModes.image2Bytes(2, 2, wm.damage.core.gfx.Rle.encodeLevels(byteArrayOf(15, 15, 0, 0)))
        val dotAt = off.also { off += words(dot.size) }
        val src = Motion.Source.record(dotAt, dot)
        val out = half("out") { Motion.program2(off, effects, own = true) {
            track(area, Motion.Backdrop.None) { shrink(n, squash, w0 = 0, w1 = 0, h0 = area.h, h1 = 2, anchor = 1, hAnchor = 1, vacate = 0, lvl0 = 15, lvl1 = 15) }
        } }
        off += words(out.bytes.size)
        val band = Rect(area.x, area.y + a - 1, area.w, CRT_BAND_H)
        // the 1-row window drawn 2 rows tall sits at y − 1 (§6.6's centre: y + ((1 − 2) >> 1)), so y = the band's rows a, a + 1;
        // drawn W wide it sits at x + ((2 − W) >> 1), so x = area.x + (Wa − 2) / 2 puts the full-width line at the area's
        // left and the 2-px dot at its centre
        val lx = area.x + (area.w - 2) / 2
        val ly = area.y + a + 1
        val inn = half("in") { Motion.program2(off, effects, own = true, land = true) {
            track(area, Motion.Backdrop.Level(0)) {
                if (k1 + k2 > 0) wait(k1 + k2)
                draw(Motion.Source.New, area.x, area.y, lvl0 = 0, lvl1 = 15, ease = Motion.Ease.EaseOut, n = k3, h0 = 2, h1 = area.h, anchor = 1)
            }
            if (dotIn != null) track(band, band, Motion.Backdrop.None) {
                draw(src, lx - plane, ly, xR = lx + plane, n = k1, ease = dotIn, w0 = area.w, w1 = 2, h0 = 2, h1 = 2, anchor = 1, hAnchor = 1, windowFirst = 0, windowRows = 1)
                draw(src, lx - plane, ly, xR = lx + plane, n = k2, ease = Motion.Ease.EaseOut, w0 = 2, w1 = area.w, h0 = 2, h1 = 2, anchor = 1, hAnchor = 1,
                    windowFirst = 0, windowRows = 1)
                draw(src, lx - plane, ly, xR = lx + plane, n = 1, opt = OPT_TRANSPARENT, windowFirst = 1, windowRows = 1)
            }
        } }
        off += words(inn.bytes.size)
        val blob = blobOf(at4, off, room, out, inn)
        dot.copyInto(blob, (dotAt - at4) * 4)
        return Built(Effect.CRT, reversed, area, timing, out, inn, at4, blob)
    }

    // ------------------------------------------------------------------- the §12 effects (DamageCaps bits 14 and 16)
    /**
     * Melt (`FIRMWARE.md` §12.12; `MOTION.md` §7: "runny and curvy … deforming as it runs down"). One gravity curve over
     * both halves' f frames, F(s) = 2H·(s/f)² for an area H rows tall — at its end the sag (profile 2,048) has moved H,
     * so it leaves exactly then — and one drip profile per act from [seed] ([meltProfile]). Out half (OWN): FLOW kind 0,
     * axis V, f 0 → F(T₀) on the curve's first part, the vacated part level 0 — the picture starts to sag and its drips
     * to run. In half (OWN + LAND): the same profile, f F(T₀) → 2H on the curve's other part, the vacated part the new
     * screen at rest coming up from black over [RAMP_STEPS] steps (0x10) while the picture runs off. Each column pair
     * moves rigidly (no stretch, §12.16). Back and leaving the clock play this forward form.
     */
    private fun melt(effects: Motion.Effects, area: Rect, timing: Timing, at4: Int, room: Int, seed: Int): Built {
        val n0 = timing.outSteps; val n1 = timing.steps
        val end = 2 * area.h
        val curve = power(end.toDouble(), n0 + n1, 2.0)
        val mid = Math.round(curve(n0)).toInt()
        var off = at4
        val profile = Motion.Profile(off, meltProfile(seed)).also { off += words(it.bytes.size) }
        val outE = Motion.Ease.Table(off, split(curve, 0, n0, 0, mid)).also { off += words(it.record.size) }
        val inE = Motion.Ease.Table(off, split(curve, n0, n1, mid, end)).also { off += words(it.record.size) }
        val out = half("out") { Motion.program2(off, effects, own = true) {
            track(area, Motion.Backdrop.None) { flow(Motion.LAYER_OLD, n0, profile, outE, f0 = 0, f1 = mid) }
        } }
        off += words(out.bytes.size)
        val inn = half("in") { Motion.program2(off, effects, own = true, land = true) {
            track(area, Motion.Backdrop.None) {
                flow(Motion.LAYER_OLD, n1, profile, inE, f0 = mid, f1 = end, vacate = Motion.VACATE_NEW, ramp = minOf(RAMP_STEPS, n1))
            }
        } }
        off += words(inn.bytes.size)
        return Built(Effect.MELT, false, area, timing, out, inn, at4, blobOf(at4, off, room, out, inn))
    }

    /**
     * Wobble (§12.12; `MOTION.md` §7, the drop). One ease-in drop over the out half and the in half's move, F(s) =
     * (H + 1)·(s/S)^[WOBBLE_DROP_POW] (S their steps; a flat profile 4,095, so at F = H + 1 every line has moved H).
     * Out half (OWN): FLOW kind 0, axis V, f 0 → F(T₀), the vacated part level 0 — the screen starts to drop. In half
     * (OWN + LAND), its steps split [WOBBLE_MOVE_SHARE] / the rest: track 0, FLOW kind 0, f F(T₀) → H + 1 on the drop's
     * other part, the vacated part the new screen attached to the old one's top edge (0x11) coming up from black over
     * [WOBBLE_RAMP_STEPS] steps, then a WAIT — the new screen comes down and pushes the old one off the bottom; track 1
     * (it waits out the move, §12.8), backdrop level 0, FLOW kind 4, axis H, a profile 4,095 at the top row and 0 at the
     * bottom, f [WOBBLE_SWAY_PX] → 0 through [wobbleTable] — the landed screen sways like jelly, its base still, and
     * settles. Back and leaving the clock play this forward form.
     */
    private fun wobble(effects: Motion.Effects, area: Rect, timing: Timing, at4: Int, room: Int): Built {
        val n0 = timing.outSteps; val n1 = timing.steps
        val move = Math.round(n1 * WOBBLE_MOVE_SHARE).toInt().coerceIn(1, maxOf(1, n1 - 1))
        val sway = n1 - move
        val drop = area.h + 1
        val curve = power(drop.toDouble(), n0 + move, WOBBLE_DROP_POW)
        val mid = Math.round(curve(n0)).toInt()
        var off = at4
        val flat = Motion.Profile(off, intArrayOf(4095)).also { off += words(it.bytes.size) }
        val outE = Motion.Ease.Table(off, split(curve, 0, n0, 0, mid)).also { off += words(it.record.size) }
        val inE = Motion.Ease.Table(off, split(curve, n0, move, mid, drop)).also { off += words(it.record.size) }
        val swayP = Motion.Profile(off, intArrayOf(4095, 0)).also { off += words(it.bytes.size) }
        val swayE = Motion.Ease.Table(off, wobbleTable(sway)).also { off += words(it.record.size) }
        val out = half("out") { Motion.program2(off, effects, own = true) {
            track(area, Motion.Backdrop.None) { flow(Motion.LAYER_OLD, n0, flat, outE, f0 = 0, f1 = mid) }
        } }
        off += words(out.bytes.size)
        val inn = half("in") { Motion.program2(off, effects, own = true, land = true) {
            track(area, Motion.Backdrop.None) {
                flow(Motion.LAYER_OLD, move, flat, inE, f0 = mid, f1 = drop, vacate = Motion.VACATE_ATTACHED, ramp = minOf(WOBBLE_RAMP_STEPS, move))
                wait(sway)
            }
            track(area, Motion.Backdrop.Level(0)) {
                wait(move)
                flow(Motion.LAYER_NEW, sway, swayP, swayE, f0 = WOBBLE_SWAY_PX, f1 = 0, axis = Motion.AXIS_H)
            }
        } }
        off += words(inn.bytes.size)
        return Built(Effect.WOBBLE, false, area, timing, out, inn, at4, blobOf(at4, off, room, out, inn))
    }

    /**
     * Fire (§12.12; `MOTION.md` §7: "burns away from the bottom up"). One ease-in rise over both halves' f frames, h(s) =
     * (H + [FIRE_SCORCH])·(s/f)², so at the end every line's below part reaches the top; one ragged edge per act from
     * [seed] ([fireEdge]) and the seed for the tongues and embers in both halves (opt bit 7 never set). Out half (OWN):
     * BURN, y 0, dy h(T₀), below level 0 — the fire catches along the bottom and starts up. In half (OWN + LAND): BURN,
     * y = the out half's h(T₀) (the carry), dy the rest, below the new screen at rest coming up from black over
     * [RAMP_STEPS] steps (0x10) — the front with its tongues and char burns up through the old screen and off the top.
     * Above the char each half leaves the panel's picture. Back and leaving the clock play this forward form.
     */
    private fun fire(effects: Motion.Effects, area: Rect, timing: Timing, at4: Int, room: Int, seed: Int): Built {
        val n0 = timing.outSteps; val n1 = timing.steps
        val top = area.h + FIRE_SCORCH
        val curve = power(top.toDouble(), n0 + n1, 2.0)
        val mid = Math.round(curve(n0)).toInt()
        var off = at4
        val edge = Motion.Profile(off, fireEdge(seed)).also { off += words(it.bytes.size) }
        val outE = Motion.Ease.Table(off, split(curve, 0, n0, 0, mid)).also { off += words(it.record.size) }
        val inE = Motion.Ease.Table(off, split(curve, n0, n1, mid, top)).also { off += words(it.record.size) }
        val s = seed and 0xFFFF
        fun Motion.TrackBuilder.flame(n: Int, ease: Motion.Ease, y: Int, dy: Int, below: Int, ramp: Int) =
            burn(n, edge, dy, ease, y = y, tongue = FIRE_TONGUE, knot = FIRE_KNOT, scorch = FIRE_SCORCH, flicker = FIRE_FLICKER, hot = 15, tip = 5,
                scorchLvl = 3, ember = 11, density = FIRE_EMBERS, char = 0, below = below, ramp = ramp, seed = s)
        val out = half("out") { Motion.program2(off, effects, own = true) {
            track(area, Motion.Backdrop.None) { flame(n0, outE, 0, mid, 0, 0) }
        } }
        off += words(out.bytes.size)
        val inn = half("in") { Motion.program2(off, effects, own = true, land = true) {
            track(area, Motion.Backdrop.None) { flame(n1, inE, mid, top - mid, Motion.VACATE_NEW, minOf(RAMP_STEPS, n1)) }
        } }
        off += words(inn.bytes.size)
        return Built(Effect.FIRE, false, area, timing, out, inn, at4, blobOf(at4, off, room, out, inn))
    }

    /**
     * Squeeze-pop (§12.12; `MOTION.md` §7). A bell over the rows ([SQUEEZE_BELL]), anchor left, the width only. Out half
     * (OWN): SHRINK, the row profile, W [area]'s width → [SQUEEZE_OUT] of it on an ease-in table, the vacated part level
     * [SQUEEZE_PUSHER] — a dark pusher squeezes the screen in from the right, its middle rows bulging. In half (OWN + LAND),
     * its steps split into the move and the burst ([squeezeIn]): track 0, SHRINK with the carry (w0 the out half's w1) and
     * the profile, W → 0 on one table — slowing to [SQUEEZE_QUARTER] of the width (an ease-out whose first step goes on
     * at the out half's last speed), holding flat (the quiver: the new screen's edge shakes [SQUEEZE_QUIVER_PX] px, §12.5),
     * then the launch (W from the quarter to 0, (1 − k/L)^[SQUEEZE_LAUNCH_POW]) — the vacated part the new screen
     * attached to the kept edge (0x11) coming up from black over [RAMP_STEPS] steps; then a WAIT through the burst.
     * Track 1, a 64 × 64 area at the left edge at mid-height inside track 0's, backdrop none: a WAIT through the move
     * (§12.8), then a DRAW of [burst] (opt bit 4, see-through), both axes 16 → 56 px at the centre, level 15 → 0 — the
     * small burst flashing where the strip popped. Back and leaving the clock play this forward form.
     */
    private fun squeezepop(effects: Motion.Effects, area: Rect, timing: Timing, at4: Int, room: Int, burst: Motion.Source.Record): Built {
        val n0 = timing.outSteps; val n1 = timing.steps
        val (slow, hold, launch, pop) = squeezeIn(n1)
        val move = slow + hold + launch
        val w0 = area.w; val w1 = Math.round(area.w * SQUEEZE_OUT).toInt(); val wq = Math.round(area.w * SQUEEZE_QUARTER).toInt()
        var off = at4
        val bell = Motion.Profile(off, SQUEEZE_BELL).also { off += words(it.bytes.size) }
        val outE = tableFor(EaseKind.IN, n0, off)!!.also { off += words(it.record.size) }
        val inE = Motion.Ease.Table(off, squeezeTable(n0, slow, hold, launch, w0, w1, wq)).also { off += words(it.record.size) }
        val out = half("out") { Motion.program2(off, effects, own = true) {
            track(area, Motion.Backdrop.None) { shrink(n0, outE, w0 = w0, w1 = w1, vacate = SQUEEZE_PUSHER, profile = bell) }
        } }
        off += words(out.bytes.size)
        val box = Rect(area.x, area.y + area.h / 2 - SQUEEZE_BOX / 2, SQUEEZE_BOX, SQUEEZE_BOX)
        val bx = box.x + (box.w - burst.w) / 2; val by = box.y + (box.h - burst.h) / 2
        val inn = half("in") { Motion.program2(off, effects, own = true, land = true) {
            track(area, Motion.Backdrop.None) {
                shrink(move, inE, w0 = w1, w1 = 0, vacate = Motion.VACATE_ATTACHED, ramp = minOf(RAMP_STEPS, move), carry = true, profile = bell,
                    quiver = if (hold > 0) SQUEEZE_QUIVER_PX else 0)
                wait(pop)
            }
            track(box, Motion.Backdrop.None) {
                wait(move)
                draw(burst, bx, by, n = pop, lvl0 = 15, lvl1 = 0, opt = OPT_TRANSPARENT, w0 = SQUEEZE_BURST_FROM, w1 = SQUEEZE_BURST_TO,
                    h0 = SQUEEZE_BURST_FROM, h1 = SQUEEZE_BURST_TO, anchor = 1, hAnchor = 1)
            }
        } }
        off += words(inn.bytes.size)
        return Built(Effect.SQUEEZEPOP, false, area, timing, out, inn, at4, blobOf(at4, off, room, out, inn))
    }

    /**
     * Shatter (§12.12, §12.7; `MOTION.md` §7: "cracks flash, then slanted, brick-offset pieces fall away band by band from
     * the bottom, without tumbling"). One PIECES model 3 track over [area] a half, layer old, the grid [SHATTER_GW] ×
     * [SHATTER_GH], the slant bound [SHATTER_SLANT], the cut offset bound [SHATTER_OFFSET], edges at [SHATTER_CRACK] then
     * [SHATTER_EDGE], and one seed for both halves (h0, opt bit 7 never set: the same cuts). Out half (OWN): f0 = f1 = 0
     * (nothing moves, nothing is vacated), linear, the bands staggered by [shatterStagger] of its steps, the crack level
     * held ([SHATTER_OUT_CRACK] steps) — the cracks light band by band from the bottom up and hold. In half (OWN + LAND):
     * f 0 → 4096 on a gravity table over n′ = steps − stagger, the band falls the area's height and its pieces drift from
     * the area's centre by [SHATTER_DRIFT], the vacated part the new screen at rest coming up from black over [RAMP_STEPS]
     * steps (0x10). On layer old a band's edges are drawn while t_j ≥ 1, at the crack level while t_j < m (§12.7), so m =
     * [SHATTER_IN_CRACK] = 2 is one step at the crack level, the band's first moving step, then the edge level: band by
     * band from the bottom the shards break off — the cracks already at the crack level from the out half, each band's
     * edges at it on its first moving step and at the edge level from the next (modeled) — drift apart and fall away.
     * Back and leaving the clock play this form.
     */
    private fun shatter(effects: Motion.Effects, area: Rect, timing: Timing, at4: Int, room: Int, seed: Int): Built {
        val n0 = timing.outSteps; val n1 = timing.steps
        val s0 = shatterStagger(n0, SHATTER_OUT_STAGGER); val s1 = shatterStagger(n1, SHATTER_IN_STAGGER)
        val h0 = seed and 0xFFFF
        var off = at4
        val inE = tableFor(EaseKind.IN, n1 - s1, off)!!.also { off += words(it.record.size) }
        fun Motion.TrackBuilder.shard(n: Int, ease: Motion.Ease, stagger: Int, f1: Int, crack: Int, vacate: Int, ramp: Int) =
            pieces(Motion.LAYER_OLD, n, ease, gw = SHATTER_GW, gh = SHATTER_GH, model = Motion.FALL, stagger = stagger,
                x = area.x + area.w / 2, y = SHATTER_OFFSET, dx = SHATTER_DRIFT, dy = area.h, seed = h0, f0 = 0, f1 = f1,
                vacate = vacate, ramp = ramp, slant = SHATTER_SLANT, crackLevel = SHATTER_CRACK, edgeLevel = SHATTER_EDGE,
                edges = true, crackSteps = crack)
        val out = half("out") { Motion.program2(off, effects, own = true) {
            track(area, Motion.Backdrop.None) { shard(n0, Motion.Ease.Linear, s0, 0, SHATTER_OUT_CRACK, 0, 0) }
        } }
        off += words(out.bytes.size)
        val inn = half("in") { Motion.program2(off, effects, own = true, land = true) {
            track(area, Motion.Backdrop.None) { shard(n1, inE, s1, 4096, SHATTER_IN_CRACK, Motion.VACATE_NEW, minOf(RAMP_STEPS, n1)) }
        } }
        off += words(inn.bytes.size)
        return Built(Effect.SHATTER, false, area, timing, out, inn, at4, blobOf(at4, off, room, out, inn))
    }

    /** Shatter's band stagger over a half of [n] steps: §12.12's [share] of them (4 of 6 out, 10 of 22 in), the same
     *  fraction at other counts (modeled), leaving n′ = n − stagger ≥ 1 (§12.7). */
    fun shatterStagger(n: Int, share: Double): Int = Math.round(n * share).toInt().coerceIn(0, n - 1)

    /** Squeeze-pop's in half of [n] steps: the slowing squeeze, the hold, the launch and the burst — §12.12's 9, 2, 3 and
     *  6 of 20, the same fractions at other counts (modeled): the burst 0.3 of the steps (at least 1), the launch 3/14
     *  of the move (none under 3), the hold 2 from a move of 8, 1 from 4, else none, the slowing squeeze the rest. */
    fun squeezeIn(n: Int): List<Int> {
        val pop = maxOf(1, Math.round(n * 0.3).toInt()).coerceAtMost(n - 1)
        val m = n - pop
        val launch = if (m >= 3) maxOf(1, Math.round(m * 3.0 / 14).toInt()) else 0
        val hold = when { m >= 8 -> 2; m >= 4 -> 1; else -> 0 }
        return listOf(m - launch - hold, hold, launch, pop)
    }

    /** The in half's move table, E of W = w0·(1 − E/4096): the slowing squeeze to the quarter [wq] (an ease-out of the
     *  power that starts at the out half's last speed, its ease-in of [n0] steps: p = 2·(w − w0)/n0 · [slow] / (w0 − wq),
     *  in 1..4), [hold] flat entries, then the launch, W = wq·(1 − k/L)^[SQUEEZE_LAUNCH_POW]; no launch: the squeeze
     *  itself runs to 0. Never falls; E[n] = 4096. */
    private fun squeezeTable(n0: Int, slow: Int, hold: Int, launch: Int, w: Int, w0: Int, wq: Int): IntArray {
        val target = if (launch == 0) 0 else wq
        val p = (2.0 * (w - w0) / n0 * slow / (w0 - target)).coerceIn(1.0, 4.0)
        fun e(width: Double) = Math.round(4096.0 * (1 - width / w0)).toInt().coerceIn(0, 4096)
        val out = ArrayList<Int>()
        for (k in 1..slow) out += e(target + (w0 - target) * Math.pow(1 - k.toDouble() / slow, p))
        repeat(hold) { out += out.last() }
        for (k in 1..launch) out += e(wq * Math.pow(1 - k.toDouble() / launch, SQUEEZE_LAUNCH_POW))
        out[out.size - 1] = 4096
        for (i in 1 until out.size) out[i] = maxOf(out[i], out[i - 1])
        return out.toIntArray()
    }

    /** One curve over [steps] steps, F(s) = [end]·(s / steps)^[pow]. */
    private fun power(end: Double, steps: Int, pow: Double): (Int) -> Double = { s -> end * Math.pow(s.toDouble() / steps, pow) }

    /** The table of [n] steps that plays [curve] from step [s0] on, between the factors [from] and [to] (the phone splits
     *  one curve between the two halves' tables, §12.11): E[i] = 4096·(F(s0 + i) − from) / (to − from), never falling,
     *  E[n] = 4096. */
    private fun split(curve: (Int) -> Double, s0: Int, n: Int, from: Int, to: Int): IntArray {
        var last = 0
        return IntArray(n) { i ->
            if (i == n - 1 || to == from) 4096
            else Math.round(4096.0 * (curve(s0 + i + 1) - from) / (to - from)).toInt().coerceIn(last, 4096)
        }.also { e -> for (i in e.indices) { e[i] = maxOf(e[i], last); last = e[i] } }
    }

    /** Melt's drips for an act's [seed]: 64 entries over the column pairs, the sag 2,048 with a slow ripple of up to
     *  ≈ 280 on it and 5 to 8 narrow drips (1 to 3 entries each side) reaching 3,000..4,095 — the deepest move twice the
     *  sag's distance, so they leave the area at about 0.71 of the curve (frame ≈ 20 of 28). */
    fun meltProfile(seed: Int): IntArray {
        val r = kotlin.random.Random(seed)
        val a = r.nextDouble(0.0, 2 * Math.PI); val b = r.nextDouble(0.0, 2 * Math.PI)
        val p = IntArray(MELT_PROFILE_N) { i ->
            val u = 2 * Math.PI * i / MELT_PROFILE_N
            2048 + (80 * (1 + Math.sin(1.5 * u + a)) + 60 * (1 + Math.sin(3.5 * u + b))).toInt()
        }
        repeat(r.nextInt(5, 9)) {
            val c = r.nextInt(MELT_PROFILE_N); val w = r.nextInt(1, 4); val peak = r.nextInt(3000, 4096)
            for (d in -w..w) (c + d).takeIf { it in p.indices }?.let { i -> p[i] = maxOf(p[i], peak - (peak - p[i]) * kotlin.math.abs(d) / (w + 1)) }
        }
        return p
    }

    /** Fire's ragged edge for an act's [seed]: 32 entries of 0..16 rows over the column pairs (§12.12). */
    fun fireEdge(seed: Int): IntArray = kotlin.random.Random(seed).let { r -> IntArray(FIRE_EDGE_N) { r.nextInt(0, FIRE_EDGE_ROWS + 1) } }

    /** Wobble's sway, [n] entries: the top row's offset F (px) per step — 10, then 24 damped by [WOBBLE_DAMP] a step
     *  (24, −14, 8, −5, 3, …), 0 at the last — as E = 4096·(1 − F / [WOBBLE_SWAY_PX]) for f 24 → 0 (§12.12's "a
     *  damped-oscillation table"; E leaves 0..4096, as a layer-new table may, §5.4). */
    fun wobbleTable(n: Int): IntArray = IntArray(n) { i ->
        val j = i + 1
        val f = when { j == n -> 0.0; j == 1 -> 10.0; else -> WOBBLE_SWAY_PX * Math.pow(WOBBLE_DAMP, (j - 2).toDouble()) }
        Math.round(4096.0 * (1 - f / WOBBLE_SWAY_PX)).toInt()
    }

    /** The in halves' ramp: the new screen comes up from black over this many steps (§12.12, Melt and Fire). */
    const val RAMP_STEPS = 4
    const val MELT_PROFILE_N = 64
    /** Wobble (§12.12 at 450 ms and 352: out 6, the in half's move 8 and sway 14 frames, the drop 36 rows at the out
     *  half's end — the exponent puts 36 of 353 at 6 of 14 steps). */
    const val WOBBLE_MOVE_SHARE = 8.0 / 22
    val WOBBLE_DROP_POW = Math.log(36.0 / 353) / Math.log(6.0 / 14)
    const val WOBBLE_RAMP_STEPS = 3
    const val WOBBLE_SWAY_PX = 24
    const val WOBBLE_DAMP = -0.58
    /** Fire (§12.12): the tongues' bound Tmax, a knot every 8 column pairs, 8 scorch rows, a flicker every 2 steps, embers
     *  24 in 256 (≈ 9 %), the edge's 32 entries of 0..16 rows. */
    const val FIRE_TONGUE = 40
    const val FIRE_KNOT = 8
    const val FIRE_SCORCH = 8
    const val FIRE_FLICKER = 2
    const val FIRE_EMBERS = 24
    const val FIRE_EDGE_N = 32
    const val FIRE_EDGE_ROWS = 16

    /** Squeeze-pop (§12.12): the bell over the rows (the middle rows resist: 614 px at mid-height when W is 384); the
     *  out half's end, 0.6 of the width; the quarter the squeeze slows to; the pusher's level; the quiver; the launch's
     *  power (W 160 → 80 → 24 → 0 over 3 steps); the burst's box and its drawn size from and to. */
    val SQUEEZE_BELL = intArrayOf(0, 600, 1500, 2200, 2458, 2200, 1500, 600, 0)
    const val SQUEEZE_OUT = 0.6
    const val SQUEEZE_QUARTER = 0.25
    const val SQUEEZE_PUSHER = 2
    const val SQUEEZE_QUIVER_PX = 2
    val SQUEEZE_LAUNCH_POW = Math.log(0.5) / Math.log(2.0 / 3)
    const val SQUEEZE_BOX = 64
    const val SQUEEZE_BURST_FROM = 16
    const val SQUEEZE_BURST_TO = 56

    /** Shatter (§12.12): the grid 8 × 6; A 96 (≤ ± 0.375 px a row); B 24 px; the crack and edge levels; the in half's
     *  drift gain (the edge pieces drift out by about 70 px); the bands' stagger, 4 of 6 out and 10 of 22 in; m, the crack
     *  steps: the out half's whole (31), and 2 in the in half — on layer old the crack level holds while 1 ≤ t_j < m
     *  (§12.7), so m = 2 is one step at the crack level, each band's first moving step, then the edge level. */
    const val SHATTER_GW = 8
    const val SHATTER_GH = 6
    const val SHATTER_SLANT = 96
    const val SHATTER_OFFSET = 24
    const val SHATTER_CRACK = 15
    const val SHATTER_EDGE = 5
    const val SHATTER_DRIFT = 1024
    const val SHATTER_OUT_STAGGER = 4.0 / 6
    const val SHATTER_IN_STAGGER = 10.0 / 22
    const val SHATTER_OUT_CRACK = 31
    const val SHATTER_IN_CRACK = 2

    /** CRT's in-half phases for [n] steps a half: k1 ≈ 0.3n (the line shrinks to a dot), k2 ≈ 0.2n (the dot widens to a
     *  line), the rest the power-on; (0, 0) below 3 steps (no dot phase). */
    fun crtPhases(n: Int): Pair<Int, Int> = if (n < 3) 0 to 0 else maxOf(1, Math.round(n * 0.3).toInt()).let { k1 ->
        k1 to maxOf(1, Math.round(n * 0.2).toInt()).coerceAtMost(n - k1 - 1) }

    /** One CELLS track per list of [l] over [area], offset by its disparity on each lens (a pair of one rect when it has one). */
    private fun cellTracks(b: Motion.ProgramBuilder, l: CellLists.Laid, area: Rect, n: Int, seed: Int) {
        val table = l.table ?: return
        l.disparities.forEachIndexed { i, d ->
            if (d == 0) b.track(area, Motion.Backdrop.None) { cells(table, i, n, seed = seed and 0xFFFF) }
            else b.track(area, area, Motion.Backdrop.None) { cells(table, i, n, x = -d, xR = d, seed = seed and 0xFFFF) }
        }
    }

    /** The slot's bytes from [at4] to [end4]: every record of [out] and [inn] there (a record elsewhere is a list's). */
    internal fun blobOf(at4: Int, end4: Int, room: Int, out: MotionProgram, inn: MotionProgram): ByteArray {
        val size = (end4 - at4) * 4
        if (size > room) throw LintError("the transition's records are $size B, past the $room B their slot holds")
        val blob = ByteArray(size)
        for ((o4, b) in out.records + inn.records) if (o4 in at4 until end4) b.copyInto(blob, (o4 - at4) * 4)
        return blob
    }

    /** The step fit's count of Matrix's lit cells over [area]: [rainCols] × [RAIN_TRAIL] — §7.12's designed 12-px columns
     *  and trail of 8, which bounds what [rainGrid] lights at every face and depth (columns ≥ [RAIN_CW_MIN] px,
     *  rows ≥ [RAIN_CH_MIN] px, so at most ⌈(W + 16 + 28)/14⌉ columns and a trail of ⌈⌈H/20⌉/3⌉ ≤ 8), so the period rule
     *  of [timingFor] holds. */
    fun rainCols(area: Rect): Int = ((area.w + RAIN_CW - 1) / RAIN_CW).coerceIn(1, 128)

    /** [build]'s refusal of one half, said with its name ("the out half: …"), so the journal says which half it was. */
    internal fun <T> half(name: String, f: () -> T): T =
        try { f() } catch (e: LintError) { throw LintError("the $name half: ${e.message}") }

    /** The out half: one in-place track over [area] (backdrop none, its first and only track, §7.2). */
    private fun inPlace(b: Motion.ProgramBuilder, p: Path, area: Rect, n: Int, ease: Motion.Ease, seed: Int) {
        val perLens = p.dxL != p.dxR
        val build: Motion.TrackBuilder.() -> Unit = {
            when {
                p.scales -> shrink(n, ease, w0 = if (p.w != 0) area.w else 0, w1 = p.w, h0 = if (p.h != 0) area.h else 0, h1 = p.h,
                    anchor = 1, hAnchor = 1, lvl0 = 15, lvl1 = p.level)
                p.spread != 0 -> pieces(Motion.LAYER_OLD, n, ease, gw = p.gw, gh = p.gh, model = Motion.RADIAL,
                    x = area.x + area.w / 2, y = area.y + area.h / 2, lvl0 = 15, lvl1 = p.level, f0 = 0, f1 = p.spread)
                p.slices != 0 -> pieces(Motion.LAYER_OLD, n, ease, gw = 1, gh = p.slices, model = Motion.RANDOM, dx = p.tear,
                    lvl0 = 15, lvl1 = p.level, seed = seed, f0 = 0, f1 = 4096)
                else -> if (perLens) pieces(Motion.LAYER_OLD, n, ease, dx = p.dxL, dxR = p.dxR, dy = p.dy, lvl0 = 15, lvl1 = p.level)
                        else pieces(Motion.LAYER_OLD, n, ease, dx = p.dxL, dy = p.dy, lvl0 = 15, lvl1 = p.level)
            }
        }
        if (perLens) b.track(area, area, Motion.Backdrop.None, build) else b.track(area, Motion.Backdrop.None, build)
    }

    /** The in half: one track over [area], backdrop level 0, drawing the shadow from the far pose to rest. */
    private fun fromShadow(b: Motion.ProgramBuilder, p: Path, area: Rect, n: Int, ease: Motion.Ease, seed: Int) {
        val perLens = p.dxL != p.dxR
        val build: Motion.TrackBuilder.() -> Unit = {
            when {
                p.scales -> draw(Motion.Source.New, area.x, area.y, lvl0 = p.level, lvl1 = 15, ease = ease, n = n,
                    w0 = if (p.w != 0) p.w else 0, w1 = if (p.w != 0) area.w else 0, h0 = if (p.h != 0) p.h else 0, h1 = if (p.h != 0) area.h else 0,
                    anchor = 1, hAnchor = 1)
                p.spread != 0 -> pieces(Motion.LAYER_NEW, n, ease, gw = p.gw, gh = p.gh, model = Motion.RADIAL,
                    stagger = if (p.stagger) stagger(n) else 0, x = area.x + area.w / 2, y = area.y + area.h / 2,
                    lvl0 = p.level, lvl1 = 15, f0 = p.spread, f1 = 0)
                p.slices != 0 -> pieces(Motion.LAYER_NEW, n, ease, gw = 1, gh = p.slices, model = Motion.RANDOM, dx = p.tear,
                    lvl0 = p.level, lvl1 = 15, seed = seed, f0 = 4096, f1 = 0, reseed = p.reseed)
                perLens -> draw(Motion.Source.New, area.x + p.dxL, area.y + p.dy, dx = -p.dxL, dy = -p.dy, xR = area.x + p.dxR, dxR = -p.dxR,
                    lvl0 = p.level, lvl1 = 15, ease = ease, n = n)
                else -> draw(Motion.Source.New, area.x + p.dxL, area.y + p.dy, dx = -p.dxL, dy = -p.dy, lvl0 = p.level, lvl1 = 15, ease = ease, n = n)
            }
        }
        if (perLens) b.track(area, area, Motion.Backdrop.Level(0), build) else b.track(area, Motion.Backdrop.Level(0), build)
    }

    private fun easeOf(k: EaseKind): Motion.Ease = when (k) { EaseKind.LINEAR -> Motion.Ease.Linear; EaseKind.OUT -> Motion.Ease.EaseOut; EaseKind.IN -> Motion.Ease.Linear }

    /** Ease-in is ease-out reversed in time — a table (`n u8 · 0 · E[1..n]`): E[j] = ⌊4096·j²/n²⌋, never falling. */
    private fun tableFor(k: EaseKind, n: Int, at4: Int): Motion.Ease.Table? =
        if (k != EaseKind.IN) null else Motion.Ease.Table(at4, IntArray(n) { j -> ((4096L * (j + 1) * (j + 1)) / (n.toLong() * n)).toInt() })

    /** A staggered in half delays each piece by up to about a third of its steps (n' = n − stagger ≥ 1, §7.4). */
    private fun stagger(n: Int): Int = (n / 3).coerceAtMost(n - 1)

    internal fun words(bytes: Int) = (bytes + 3) / 4

    /** The Batman's emblem: drawn from this width (the least that covers every step pair on the firmware's maps,
     *  `private/build087/work-ana87/contain24.py`) to this one at the peak (the logo across the screen), coming
     *  forward by this many px per lens (tunable here, nothing in the firmware). */
    const val BATMAN_START_W = 24
    const val BATMAN_PEAK_W = 650
    const val BATMAN_FORWARD = 12
    /** CRT: the line's band (rows) at the area's centre. */
    const val CRT_BAND_H = 4
    /** DRAW's opt bit 4: a source 0 is not drawn (§7.4). */
    private const val OPT_TRANSPARENT = 0x10

    /** Further back than the content plane by this much, per lens (Depth). */
    private const val DEPTH_PX = 8
    private const val SLICES = 24
    private const val TEAR_PX = 48
    /** Explode's spread: an edge piece flies 1.5 times its distance from the centre further out. */
    private const val SPREAD = 6144
    /** §7.12's designed rain, 12-px columns and a trail of 8: what the step fit counts ([rainCols]). */
    const val RAIN_CW = 12
    const val RAIN_TRAIL = 8
    /** Matrix's cells are at least this wide and tall (and at most [RAIN_CELL_MAX]). */
    const val RAIN_CW_MIN = 14
    const val RAIN_CH_MIN = 20
    const val RAIN_CELL_MAX = 64
    /** A trail's top character's level (its head's is 15), and a flicker past any half's steps (each cell keeps
     *  one character while the light runs down its column). */
    const val RAIN_TAIL_LVL = 3
    const val RAIN_FLICKER = 255
    /** The DM spec §3: an Encode, Matrix or TILES half takes at most this share of the step budget's cap. */
    const val SHARE_MAX_PERCENT = 80L
}
