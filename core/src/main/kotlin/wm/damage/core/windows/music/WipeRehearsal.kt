package wm.damage.core.windows.music

import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.gfx.Pack
import wm.damage.core.shell.Draw
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer

/**
 * Music's motion update, stage W: the lyric Wipe played on the simulator's model of a C3 build at 1×, for the lead's look
 * before the glasses (`desktop --motion-check`, `music-wipe-*`) and for the Wipe's tests. Context for the reader: Adam's own
 * glasses on his own firmware fork; nothing here contacts a device, and the lines are made up ([LINES]: never a file of his).
 *
 * The chain is the product's own ([MusicMotion.wipeLanes], played as [ScopeRehearsal.chain] plays Scope's). **Check** at every
 * step on both lenses ([miss]): the row shows the line heard then, as the window paints it, bright as far as it is sung and
 * dimmer past that; and the bar ([ScopeRehearsal.barMiss]).
 */
object WipeRehearsal {
    class Scene(val name: String, val line: MusicMotion.LineLane, val bar: MusicMotion.BarLane?, val fromMs: Long)
    class Result(val scene: Scene, val stretches: Int, val frames: List<ScopeRehearsal.Frame>, val checked: Int, val writes: List<Triple<Int, Int, Int>>,
                 val notes: List<String>, val failures: List<String>) {
        /** Both lenses' rows: the set's box widened by the disparity each way. */
        val crop: Rect get() = scene.line.rect.let { a -> scene.bar?.let { a.union(it.rect) } ?: a }
            .let { Rect(it.x - ScopeRehearsal.D, it.y, it.w + 2 * ScopeRehearsal.D, it.h) }
    }

    /** A step's picture may be this far from the song's place: a first stretch's line start ([MusicMotion.WIPE_SNAP_MS]) and a step. */
    const val TOL_MS = 140L

    /** Made-up lines: short and long ones, an empty one, two that pass quickly, the last with nothing after it. */
    val LINES = listOf(0L to "the lamps come on along the river", 2_900L to "one by one", 4_300L to "and every window keeps a little of the light",
        8_800L to "", 10_200L to "hold the door, the rain is nearly here", 13_600L to "nearly", 14_200L to "nearly here",
        15_900L to "we said we would walk until the houses ended and then turn home", 21_000L to "home").map { LyricsSync.Line(it.first, it.second) }

    /** The scenes with [tx]'s faces, rows and levels as the window has them at 480 (rows made up where the layout has text above):
     *  Now Playing from the middle of a line; Music Mode, its card's bar above, from the song's start; the same line alone. */
    fun scenes(tx: TextRasterizer): List<Scene> {
        val f = FontSpec(Face.SYSTEM, 22)
        val m = tx.metrics(f)
        val lh = (((m.ascent + m.descent + 3) / 2) * 2).coerceAtLeast(18)
        fun line(row: Rect, lv: Int, dy: Int) = MusicMotion.LineLane(row, row, LINES) { i ->
            Gray8(row.w, row.h).also { g -> LINES.getOrNull(i)?.text?.takeIf { it.isNotEmpty() }?.let { Draw.fit(g, tx, 0, dy, it, lv, f, row.w) } }
        }
        val mm = Rect(16, 224, 608, lh)
        val card = MusicMotion.BarLane(ScopeRehearsal.BAR, 8, 1, 200_000L)
        return listOf(
            Scene("nowplaying", line(Rect(16, 312, 608, lh), Level.MID, 0), MusicMotion.BarLane(Rect(92, 238, 472, 10), 8, 2, 200_000L), 1_200L),
            Scene("musicmode", line(mm, Level.HEAD, (lh - m.ascent - m.descent) / 2), card, 0L),
            Scene("musicmode-alone", line(mm, Level.HEAD, (lh - m.ascent - m.descent) / 2), null, 13_000L))
    }

    fun play(scene: Scene, stretches: Int = 6): Result {
        val heard = ScopeRehearsal.heardFrom(scene.fromMs)
        val spec = MusicMotion.wipeLanes("rehearsal", scene.line, scene.bar, heard = heard)
        val p = ScopeRehearsal.chain(spec, stretches, 15, heard) { place, got ->
            miss(scene.line, place, got, ScopeRehearsal.D) ?: scene.bar?.let { ScopeRehearsal.barMiss(it, place, got) }
        }
        return Result(scene, stretches, p.frames, p.checked, p.writes, p.notes, p.failures)
    }

    /** What is wrong with [line]'s row on both lenses ([got], packed panels, left then right) at the song's [place] and
     *  disparity [d] (null: nothing): one of the lines heard within [tol] of it, its columns as the window paints them as
     *  far as it is sung, those past that darker — each within [tol] ms of the line's time. */
    fun miss(line: MusicMotion.LineLane, place: Long, got: List<ByteArray>, d: Int, tol: Long = TOL_MS): String? {
        val near = listOf(place, place - tol, place + tol).map { LyricsSync.lineAt(line.lines, it) }.distinct()
        val why = near.map { i -> got.withIndex().firstNotNullOfOrNull { (k, panel) -> columnsMiss(line, i, place, panel, if (k == 0) -d else d, tol)?.let { "${if (k == 0) "L" else "R"} $it" } } ?: return null }
        return "at the song's place $place ms the row is not line ${near[0]} as far as it is sung: $why"
    }

    private fun columnsMiss(line: MusicMotion.LineLane, i: Int, place: Long, panel: ByteArray, dx: Int, tol: Long): String? {
        val a = line.rect; val g = line.picture(i)
        val start = line.lines.getOrNull(i)?.tMs ?: 0L
        val span = minOf((line.lines.getOrNull(i + 1)?.tMs ?: Long.MAX_VALUE) - start, MusicMotion.WIPE_MAX_MS).coerceAtLeast(1L)
        val ink = (g.w - 1 downTo 0).firstOrNull { x -> (0 until g.h).any { Pack.level(g[x, it]) > 0 } }?.plus(1) ?: 0
        fun sung(t: Long) = (ink * (t - start).toDouble() / span)
        val bright = sung(place - tol) - 2; val dark = sung(place + tol) + 2
        for (x in 0 until g.w) for (y in 0 until g.h) {
            val want = Pack.level(g[x, y]); val lv = ScopeRehearsal.level(panel, a.x + dx + x, a.y + y)
            if (x < bright && lv != want) return "line $i: column $x of $ink is sung, its level is $lv and not $want"
            if (x > dark && (lv > want || (want >= 4 && (lv == want || lv == 0)))) return "line $i: column $x of $ink is not sung yet, its level is $lv of $want"
            if (lv > want) return "line $i: column $x is $lv, the window's is $want"
        }
        return null
    }
}
