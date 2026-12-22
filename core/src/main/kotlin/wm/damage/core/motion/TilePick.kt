package wm.damage.core.motion

import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.motion.Transitions.Effect
import wm.damage.core.sim.TilesSim

/**
 * What a TILES transition ([TileActs]) plays over two screens: the grid, the steps and period, and `sb`, the most specks
 * a step may draw (`FIRMWARE.md` §13.3, §13.7). Context for the reader: Adam's own glasses on his own firmware fork;
 * display-rendering work. Nothing of the shell is in it: pictures and settings in, one pick out.
 *
 * The step's cost and its time follow the tiles the two pictures light, so both are counted before the programs are built.
 */
class TilePick private constructor(
    val effect: Effect, val reversed: Boolean, val area: Rect,
    /** σ, the seed both halves carry: the schedule, the paths and so the count are functions of it. */
    val seed: Int,
    /** Swarm's landing ([TileActs.SWARM_LANDS_AS]). */
    val landing: Int,
    val tw: Int, val th: Int, val timing: Transitions.Timing,
    /** The tiles either picture lights, the larger lens's. */
    val litTiles: Int,
    /** The most specks one step of either half draws on either lens. */
    val specks: Int,
    /** That step's time (ms, modeled: [stepMs]). */
    val ms: Double,
    val sb: Int) {

    fun describe(): String = "grid ${tw}×$th, $litTiles tiles lit, at most $specks specks a step under sb $sb, a step %.1f ms (modeled)".format(ms)

    /** One lens's two pictures: [old] what its panel holds, [new] what the arriving frame puts there, with the rects of it
     *  that are still to be painted ([unpainted]), counted fully lit. */
    class Lens(val old: Gray8, val new: Gray8, val unpainted: List<Rect> = emptyList())

    /** The lit tiles of a lens on one grid. */
    private class Lit(val old: BooleanArray, val new: BooleanArray) { val either = old.indices.count { old[it] || new[it] } }

    companion object {
        /** The ladder's grids (tw × th), finest first (§13.11): the first that keeps the step inside the share of the budget
         *  and the act at [LEAST_FRAMES] frames under `Auto` plays; the last plays when none does. */
        val LADDER: List<Pair<Int, Int>> = listOf(4 to 4, 8 to 4, 8 to 8)
        /** `MOTION.md` §7's bar: a full-screen transition plays at least this many frames under `Auto`. */
        const val LEAST_FRAMES = 19

        /** The finest grid's side: every grid of the ladder is made of these cells. */
        private const val CELL = 4

        /** The pick of [effect] over [area] for a tier's [lengthMs] and [frames] (0: `Auto`). */
        fun of(effect: Effect, reversed: Boolean, area: Rect, lengthMs: Int, frames: Int, seed: Int, lenses: List<Lens>,
               landing: Int = TileActs.SWARM_LANDS_AS): TilePick {
            val cells = lenses.map { l -> cellsLit(l.old, area) to cellsLit(l.new, area, l.unpainted) }
            for ((tw, th) in LADDER) {
                val lit = cells.map { (o, n) -> Lit(tilesLit(o, area, tw, th), tilesLit(n, area, tw, th)) }
                val litTiles = lit.maxOf { it.either }
                val g = TilesSim.grid(area, tw, th)
                fun record(t: Transitions.Timing, sb: Int, out: Boolean) = TileActs.record(effect, reversed, area, t, tw, th, sb, out, landing = landing)
                fun count(t: Transitions.Timing): Int = lit.maxOf { most(walked(record(t, 0, true)), walked(record(t, 0, false)), g, seed, t, it) }
                fun time(specks: Int) = stepMs(effect, area, litTiles, specks, tw, th, landing)
                // the count depends on the steps and the steps on the count's time: from the most frames the length holds,
                // the count's own timing until it asks for no fewer frames and no longer period (each turn has one of them)
                fun fitted(frames: Int): Pair<Transitions.Timing, Int> {
                    var t = Transitions.halves(effect, lengthMs, frames, 0.0)
                    while (true) {
                        val specks = count(t)
                        val next = Transitions.halves(effect, lengthMs, frames, time(specks))
                        if (next.outSteps + next.steps >= t.outSteps + t.steps && next.period <= t.period) return t to specks
                        t = next
                    }
                }
                val auto = fitted(0)
                val (t, specks) = if (frames <= 0) auto else fitted(frames)
                // §13.9: a half's cost is its cost with no speck and one speck's price for each of `sb`
                fun cost(sb: Int): Long = listOf(true, false).maxOf { out ->
                    val a = area.w.toLong() * area.h
                    1024 + TilesSim.cost(walked(record(t, sb, out)), a, area.w.toLong(), area.h.toLong()) + if (out) 0 else a
                }
                val cap = Motion.BUDGET_CAP * Transitions.SHARE_MAX_PERCENT / 100
                val inShare = ((cap - cost(0)) / (cost(1) - cost(0))).toInt()
                val plays = specks <= inShare && auto.first.let { it.outSteps + it.steps } >= LEAST_FRAMES
                if (!plays && (tw to th) != LADDER.last()) continue
                // an eighth more than the count, for what the arriving screen may still change — where the share holds it,
                // and never past what a grid can draw (each tile an old speck and a new one)
                val sb = minOf(specks + (specks + 7) / 8, inShare, 2 * g.count).coerceAtLeast(specks)
                return TilePick(effect, reversed, area, seed, landing, tw, th, t, litTiles, specks, time(specks), sb)
            }
            error("the ladder's last grid always plays")
        }

        private fun walked(r: Motion.TileRecord): TilesSim.Record = TilesSim.walk(r.bytes, 0)!!

        /** Which [CELL] px cells of [area] hold a pixel that is not level 0 in [g] or lie under one of [full]. */
        private fun cellsLit(g: Gray8, area: Rect, full: List<Rect> = emptyList()): BooleanArray {
            val cols = (area.w + CELL - 1) / CELL
            val lit = BooleanArray(cols * ((area.h + CELL - 1) / CELL))
            for (y in area.y until area.bottom) {
                val row = (y - area.y) / CELL * cols
                for (x in area.x until area.right) if (Pack.level(g.pix[y * g.w + x].toInt() and 0xFF) != 0) lit[row + (x - area.x) / CELL] = true
            }
            for (r in full) r.intersect(area)?.let { c ->
                for (cy in (c.y - area.y) / CELL..(c.bottom - 1 - area.y) / CELL) for (cx in (c.x - area.x) / CELL..(c.right - 1 - area.x) / CELL)
                    lit[cy * cols + cx] = true
            }
            return lit
        }

        /** The tiles of a [tw] × [th] grid that hold a lit cell. */
        private fun tilesLit(cells: BooleanArray, area: Rect, tw: Int, th: Int): BooleanArray {
            val g = TilesSim.grid(area, tw, th)
            val across = (area.w + CELL - 1) / CELL
            val lit = BooleanArray(g.count)
            for (i in cells.indices) if (cells[i]) lit[i / across * CELL / th * g.cols + i % across * CELL / tw] = true
            return lit
        }

        /** The most specks one step draws on a lens (§13.7: a speck of level 0 is not drawn and not counted; one off the
         *  area or over a standing tile is counted): the out half's steps τ = 1..n0, the in half's n0 + 1..n0 + n1 − 1 (its
         *  last step copies the shadow and draws none). */
        private fun most(out: TilesSim.Record, inn: TilesSim.Record, g: TilesSim.Grid, seed: Int, t: Transitions.Timing, lit: Lit): Int {
            val n0 = t.outSteps; val last = n0 + t.steps - 1
            val s = TilesSim.Schedule(inn, g, seed)
            val hi = inn.lv and 15; val lo = inn.lv shr 4
            val oldAges = (0 until inn.life).filter { a -> (hi * (inn.life - a) + lo * a) / inn.life != 0 }
            val newAges = (-inn.nlife until 0).filter { a -> (hi * (inn.nlife + a) - lo * a) / inn.nlife != 0 }
            val at = IntArray(last + 1)
            for (p in 0 until g.count) {
                if (lit.old[p]) s.lift(p).toInt().let { lift ->
                    for (a in oldAges) { val tau = lift + a; if (tau in 1..last && (if (tau <= n0) out else inn).has(TilesSim.OLD)) at[tau]++ }
                }
                if (lit.new[p]) s.land(p).toInt().let { land ->
                    for (a in newAges) { val tau = land + a; if (tau in 1..last && (if (tau <= n0) out else inn).has(TilesSim.NEW)) at[tau]++ }
                }
            }
            return at.max()
        }

        /** A step's time (ms), modeled (`ANIM-B2` §2.8): a fixed part, the pass over the area (its figures at 640 × 352 and
         *  640 × 480, linear between and past them), a lit tile's and a speck's. A fragment's is the dot's and the fast
         *  path's measured slope for each pixel written past the dot's four (`FIRMWARE.md` §7.12). */
        fun stepMs(effect: Effect, area: Rect, litTiles: Int, specks: Int, tw: Int, th: Int, landing: Int = TileActs.SWARM_LANDS_AS): Double {
            val pass = PASS_MS_352 + (PASS_MS_480 - PASS_MS_352) * (area.w.toDouble() * area.h - 640.0 * 352) / (640.0 * 480 - 640.0 * 352)
            val speck = when {
                effect == Effect.HOLOGRAM -> 2 * TWINKLE_DOT_MS
                effect == Effect.SWARM && landing == TilesSim.FRAGMENT -> SPECK_MS + PIXEL_MS * (tw * th - 4)
                else -> SPECK_MS
            }
            return STEP_MS + pass + LIT_TILE_MS * litTiles + speck * specks
        }

        private const val STEP_MS = 0.646
        private const val PASS_MS_352 = 1.2
        private const val PASS_MS_480 = 1.6
        private const val LIT_TILE_MS = 1.5e-3
        private const val SPECK_MS = 3e-3
        private const val TWINKLE_DOT_MS = 1e-3
        private const val PIXEL_MS = 0.156e-3
    }
}
