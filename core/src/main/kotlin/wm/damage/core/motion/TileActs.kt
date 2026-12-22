package wm.damage.core.motion

import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.motion.Transitions.Effect
import wm.damage.core.sim.TilesSim

/**
 * The three transitions on TILES (`FIRMWARE.md` §13.12, verb 9, DamageCaps bit 18). Context for the reader: Adam's own
 * glasses on his own firmware fork; display-rendering work. The screen is a grid of small tiles; a tile the leaving
 * picture lights lifts off as a speck, and one the arriving picture lights is landed on:
 *
 * Swarm — the specks gather into a flock that turns over the screen, and land as the new one. Dust — the screen blows
 * away from one side as drifting dust and the new one is uncovered behind it. Hologram — tiles go out in a random order,
 * each twinkling before the new screen's appears in its place.
 *
 * An act is two OWN programs of one TILES segment each, whose records [record] makes from one set of values: the grid,
 * the schedule, the path and the seed are the same in both, and only the flags (and the landing's draw) belong to the
 * half. The out half takes the lens's mask of lit tiles from the panel (TAKE); the in half reads it (USE), lands the
 * shadow's tiles and starts its clock at the out half's steps (τ0), so the two are one motion.
 */
object TileActs {
    /** How Swarm's specks land: [TilesSim.DOT], each a dot that ends where its tile appears (the committed form: on a dense
     *  screen it plays more frames, modeled), or [TilesSim.FRAGMENT], each a piece of the arriving picture. */
    const val SWARM_LANDS_AS = TilesSim.DOT

    /** §13.12 sizes each form for 28 frames (9 + 19, Dust 8 + 20) at 450 ms and 640 × 352. */
    private const val FRAMES = 28.0
    /** Every tile sheds its speck (§13.7's density out of 256), and no free star flies. */
    const val DENSITY = 256

    /**
     * The tile record of [effect]'s out half ([out]) or in half over [area] at [timing], on the grid [tw] × [th] with at
     * most [sb] specks a step. At 9 + 19 steps (Dust 8 + 20) the values are §13.12's; at other counts they are the same
     * fractions of each half's steps, a speed per step scaled by 28 / f and an acceleration by its square, so a speck
     * covers the same distance (modeled). [reversed]: Dust blows from the other side (`MOTION.md` §7, Back); the other two
     * play one form. [landing]: Swarm's ([SWARM_LANDS_AS]).
     */
    fun record(effect: Effect, reversed: Boolean, area: Rect, timing: Transitions.Timing, tw: Int, th: Int, sb: Int, out: Boolean,
               off4: Int = 0, landing: Int = SWARM_LANDS_AS): Motion.TileRecord {
        val n0 = timing.outSteps; val n1 = timing.steps; val f = n0 + n1
        fun part(n: Int, of: Double) = Math.round(n * of).toInt()
        val pace = FRAMES / f
        fun step(px: Double) = Math.round(px).toInt()
        val inHalf = TilesSim.USE or TilesSim.LAND
        return when (effect) {
            Effect.SWARM -> {
                val fragment = landing == TilesSim.FRAGMENT
                // the fragment's in half draws no old speck (§13.3: the fragment takes no OLD), so the flock is spent by
                // the out half's last step: the last lift + life = n0
                val life = if (fragment) maxOf(1, part(n0, 5.0 / 9)) else maxOf(1, part(f, 20.0 / 28))
                // the dots form's jitter takes a third of the steps at most, so the sweep keeps twice as many: with 3 steps
                // out the old screen still lifts from left to right
                val jit = if (fragment) minOf(part(n0, 1.0 / 9), n0 - 1 - life).coerceAtLeast(0) else minOf(part(n0, 2.0 / 9), (n0 - 1) / 3)
                val span = (if (fragment) n0 - life - jit else n0 - 1 - jit).coerceAtLeast(1)
                Motion.TileRecord(off4, tw, th, if (out) TilesSim.TAKE or TilesSim.OLD else inHalf or TilesSim.NEW or if (fragment) 0 else TilesSim.OLD,
                    TilesSim.SWEEP, TilesSim.FLOCK, if (fragment && !out) TilesSim.FRAGMENT else TilesSim.DOT,
                    lift0 = 1, land0 = n0 + 1, span = span, jit = jit, lspan = minOf(part(n1, 14.0 / 19), n1 - 1 - jit).coerceAtLeast(0),
                    cx = 127, cy = 0, life = life, nlife = n1, flight = maxOf(1, part(f, 6.0 / 28)), lv = 0x0F, sw = 2, sh = 2, dep = 0x13, sb = sb,
                    // the cloud: its centre, its sway (px, 1/1024 turn a step), radius, turn a step, swirl and breath
                    p = intArrayOf(area.w / 2, area.h / 2, 60, step(24 * pace), 90, step(40 * pace), 4096, 1200))
            }
            Effect.DUST -> {
                val jit = part(f, 3.0 / 28); val wind = if (reversed) -1 else 1
                val land0 = n0 + maxOf(1, part(n1, 3.0 / 20))
                Motion.TileRecord(off4, tw, th, if (out) TilesSim.TAKE or TilesSim.OLD else inHalf or TilesSim.OLD,
                    TilesSim.SWEEP, TilesSim.DRIFT, TilesSim.DOT,
                    lift0 = 1, land0 = land0, span = minOf(part(f, 22.0 / 28), f - 1 - jit).coerceAtLeast(1), jit = jit,
                    lspan = minOf(part(n1, 13.0 / 20), f - land0 - jit).coerceAtLeast(0), cx = 127 * wind, cy = 0,
                    life = maxOf(1, part(f, 8.0 / 28)), lv = 0x0F, sw = 2, sh = 1, sb = sb,
                    // the wind (1/16 px a step), its spread, the rise, the turbulence and its turn a step
                    p = intArrayOf(wind * step(40 * pace), 0, 1024, step(24 * pace * pace), 24, step(96 * pace), 0, 0))
            }
            Effect.HOLOGRAM -> {
                val lag = maxOf(1, part(f, 6.0 / 28))
                Motion.TileRecord(off4, tw, th, if (out) TilesSim.TAKE or TilesSim.OLD else inHalf or TilesSim.OLD or TilesSim.NEW,
                    TilesSim.RANDOM, TilesSim.TWINKLE, TilesSim.DOT,
                    lift0 = 1, span = minOf(part(f, 18.0 / 28), f - 1 - lag).coerceAtLeast(1), lag = lag, life = lag, nlife = lag,
                    lv = 0x6F, m = 2, sb = sb)
            }
            else -> throw LintError("${effect.label} is not an effect on TILES")
        }
    }

    /** The two halves [pick] counted, laid out from [at4] in at most [room] bytes: each half its record, then its program. */
    fun build(effects: Motion.Effects, pick: TilePick, at4: Int, room: Int): Transitions.Built {
        val t = pick.timing
        var off = at4
        fun program(out: Boolean): MotionProgram {
            val rec = record(pick.effect, pick.reversed, pick.area, t, pick.tw, pick.th, pick.sb, out, off, pick.landing)
            off += Transitions.words(rec.bytes.size)
            return Transitions.half(if (out) "out" else "in") {
                Motion.program2(off, effects, own = true, land = !out) {
                    track(pick.area, Motion.Backdrop.None) {
                        tiles(rec, if (out) t.outSteps else t.steps, seed = pick.seed, density = DENSITY, tau0 = if (out) 0 else t.outSteps)
                    }
                }
            }.also { off += Transitions.words(it.bytes.size) }
        }
        val out = program(out = true); val inn = program(out = false)
        return Transitions.Built(pick.effect, pick.reversed && !pick.effect.forwardOnly, pick.area, t, out, inn, at4,
            Transitions.blobOf(at4, off, room, out, inn), tiles = pick)
    }
}
