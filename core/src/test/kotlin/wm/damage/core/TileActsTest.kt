package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.motion.Motion
import wm.damage.core.motion.MotionProgram
import wm.damage.core.motion.TileActs
import wm.damage.core.motion.TilePick
import wm.damage.core.motion.TransitionRehearsal
import wm.damage.core.motion.Transitions
import wm.damage.core.motion.Transitions.Effect
import wm.damage.core.shell.ShellSettings
import wm.damage.core.sim.MotionSim
import wm.damage.core.sim.TilesSim
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg

/**
 * Swarm, Dust and Hologram (`FIRMWARE.md` §13.12) as the phone builds them, and the pick that counts their specks
 * ([TilePick]), against §13's values, the model of a build with bit 18 and a count of the specks written apart from the
 * pick's. Context for the reader: Adam's own glasses on his own firmware fork; display-rendering work, no device.
 */
class TileActsTest {
    private val three = listOf(Effect.SWARM, Effect.DUST, Effect.HOLOGRAM)
    /** Every form the code holds: the three, Swarm with both landings, Dust from both sides. */
    private class Form(val e: Effect, val reversed: Boolean = false, val landing: Int = TileActs.SWARM_LANDS_AS) {
        override fun toString() = "${e.label}${if (reversed) " reversed" else ""}${if (landing == TilesSim.FRAGMENT) " (fragments landing)" else ""}"
    }
    private val fragments = Form(Effect.SWARM, landing = TilesSim.FRAGMENT)
    private val forms = listOf(Form(Effect.SWARM), fragments, Form(Effect.DUST), Form(Effect.DUST, true), Form(Effect.HOLOGRAM))
    private val heights = listOf(288, 352, 416, 480)
    private fun area(h: Int) = Rect(0, 0, Geometry.PANEL_W, h)
    private val fx = Motion.effects(DamageMsg.Caps(2, TransitionRehearsal.TILES_FEATURES), TransitionRehearsal.FLAGS)

    /** A screen that lights exactly [n44] tiles of a 4 × 4 grid, [n84] of 8 × 4 and [n88] of 8 × 8 over [h] rows, one pixel
     *  a 4 × 4 tile at a place and level of its own. */
    private fun screen(h: Int, n44: Int, n84: Int, n88: Int, seed: Long = 1): Gray8 {
        val rnd = java.util.Random(seed)
        fun split(from: List<Pair<Int, Int>>, n: Int, other: (Pair<Int, Int>) -> Pair<Int, Int>): List<Pair<Int, Int>> {
            require(n in from.size..2 * from.size)
            return from + from.shuffled(rnd).take(n - from.size).map(other)
        }
        val big = (0 until 80 * (h / 8)).shuffled(rnd).take(n88).map { it % 80 * 8 to it / 80 * 8 + 4 * rnd.nextInt(2) }
        val wide = split(big, n84) { (x, y) -> x to (y xor 4) }.map { (x, y) -> x + 4 * rnd.nextInt(2) to y }
        val small = split(wide, n44) { (x, y) -> (x xor 4) to y }
        return Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { g ->
            for ((x, y) in small) g.pix[(y + rnd.nextInt(4)) * g.w + x + rnd.nextInt(4)] = (17 * (1 + rnd.nextInt(15))).toByte()
        }
    }

    private fun lit(h: Int, level: Int = 15) = Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { it.fillRect(area(h), 17 * level) }

    /** Tiles lit on his screens at 352 (4 × 4, 8 × 4, 8 × 8), measured (`ANIM-B2` §2.9), carried to the other heights by the area. */
    private enum class Dense(val n44: Int, val n84: Int, val n88: Int) { SPARSE(700, 420, 300), MEDIAN(1947, 1127, 799), P90(3487, 2107, 1414), BOOK(10688, 5472, 2815) }
    private fun at(d: Dense, h: Int, seed: Long = 1) = screen(h, d.n44 * h / 352, d.n84 * h / 352, d.n88 * h / 352, seed)

    private fun pick(f: Form, h: Int, old: Gray8, new: Gray8, len: Int = 450, frames: Int = 0, seed: Int = 0x5EED) =
        TilePick.of(f.e, f.reversed, area(h), len, frames, seed, listOf(TilePick.Lens(old, new)), f.landing)

    private fun build(p: TilePick, at4: Int = 1024) =
        Transitions.build(fx, p.effect, p.reversed, p.area, p.timing, at4, CfwModes.TRANSITION_SLOT, seed = 1, tiles = p)

    private fun rec(p: MotionProgram) = p.tracks.single().segments.single().tiles!!

    /** The model's walk of [p] on a build reporting [features] of §12 and §13. */
    private fun walk(p: MotionProgram, b: Transitions.Built, features: Int): Any {
        val cache = ByteArray(256 * 1024)
        b.blob.copyInto(cache, b.at4 * 4)
        fun bit(f: Int) = { features and f != 0 }
        return MotionSim(scaled = { true }, effects = { true }, flow = bit(DamageMsg.FEATURE_FLOW), squeeze = bit(DamageMsg.FEATURE_SQUEEZE),
            burn = bit(DamageMsg.FEATURE_BURN), fall = bit(DamageMsg.FEATURE_FALL), tiles = bit(DamageMsg.FEATURE_TILES))
            .validate(cache, p.at, IntArray(4), MotionSim.Op.PLAY, armed = true)
    }

    // ------------------------------------------------------------------------------------------------- the forms
    /** §13.12's values, byte for byte, at its own steps (9 + 19, Dust 8 + 20) at 640 × 352 on 4 × 4: the cloud and the
     *  wind, the schedule, the lives and the flags of each half. Swarm's fragment form has the same in-half schedule, and an
     *  out half whose flock is spent by its last step (§13.12: its in half draws no old speck). */
    @Test
    fun theFormsAreSection13_12s() {
        val T = TilesSim.TAKE; val U = TilesSim.USE; val L = TilesSim.LAND; val O = TilesSim.OLD; val N = TilesSim.NEW
        fun swarm(flags: Int, draw: Int, span: Int, jit: Int, life: Int) = Motion.TileRecord(0, 4, 4, flags, TilesSim.SWEEP, TilesSim.FLOCK, draw, lift0 = 1,
            land0 = 10, span = span, jit = jit, lspan = 14, cx = 127, life = life, nlife = 19, flight = 6, lv = 0x0F, sw = 2, sh = 2, dep = 0x13, sb = 77,
            p = intArrayOf(320, 176, 60, 24, 90, 40, 4096, 1200))
        fun dust(flags: Int, wind: Int) = Motion.TileRecord(0, 4, 4, flags, TilesSim.SWEEP, TilesSim.DRIFT, TilesSim.DOT, lift0 = 1, land0 = 11, span = 22,
            jit = 3, lspan = 13, cx = 127 * wind, life = 8, lv = 0x0F, sw = 2, sh = 1, sb = 77, p = intArrayOf(40 * wind, 0, 1024, 24, 24, 96, 0, 0))
        fun hologram(flags: Int) = Motion.TileRecord(0, 4, 4, flags, TilesSim.RANDOM, TilesSim.TWINKLE, TilesSim.DOT, lift0 = 1, span = 18, lag = 6,
            life = 6, nlife = 6, lv = 0x6F, m = 2, sb = 77)
        val want = mapOf(
            "Swarm" to (swarm(T or O, TilesSim.DOT, 6, 2, 20) to swarm(U or L or O or N, TilesSim.DOT, 6, 2, 20)),
            "Swarm (fragments landing)" to (swarm(T or O, TilesSim.DOT, 3, 1, 5) to swarm(U or L or N, TilesSim.FRAGMENT, 3, 1, 5)),
            "Dust" to (dust(T or O, 1) to dust(U or L or O, 1)), "Dust reversed" to (dust(T or O, -1) to dust(U or L or O, -1)),
            "Hologram" to (hologram(T or O) to hologram(U or L or O or N)))
        for (f in forms) {
            val t = if (f.e == Effect.DUST) Transitions.Timing(20, 16, outSteps = 8) else Transitions.Timing(19, 16, outSteps = 9)
            assertEquals(t, pick(f, 352, at(Dense.SPARSE, 352), at(Dense.SPARSE, 352, 2)).timing, "$f: 28 frames at 450 ms on a sparse screen")
            fun made(out: Boolean) = TileActs.record(f.e, f.reversed, area(352), t, 4, 4, 77, out, landing = f.landing).bytes
            assertContentEquals(want.getValue("$f").first.bytes, made(true), "$f's out half")
            assertContentEquals(want.getValue("$f").second.bytes, made(false), "$f's in half")
        }
    }

    /**
     * At every height, length and frame count the rows reach, on a median screen: both halves are walked by the model of a
     * build with bit 18 and refused (5) by one without it; the out half only takes the mask and sheds old specks; the in
     * half reads it and lands; every other byte of the two records is equal, the seed is one, its tag is not mixed in, and
     * the in half's clock starts at the out half's steps; the act keeps its length, its share and its frames; and every
     * tile has lifted and landed by the last step that draws (at the end the shadow is copied whole).
     */
    @Test
    fun bothHalvesAreOneMotionAtEverySettingTheRowsReach() {
        val screens = heights.associateWith { at(Dense.MEDIAN, it) to at(Dense.MEDIAN, it, 2) }
        for (f in forms) for (h in heights) for (len in ShellSettings.SCROLL_LENGTHS) for (frames in ShellSettings.TIER_FRAME_COUNTS) {
            val at = "$f at $h, $len ms / $frames"
            val (old, new) = screens.getValue(h)
            val p = pick(f, h, old, new, len, frames, seed = 31 * len + frames)
            val b = build(p)
            assertTrue(b.out.own && !b.out.land && b.inn.own && b.inn.land, "$at: the out half OWN, the in half OWN + LAND")
            for ((name, half) in listOf("out" to b.out, "in" to b.inn)) {
                assertTrue(walk(half, b, TransitionRehearsal.TILES_FEATURES) is MotionSim.Prog, "$at: the $name half refused at 0x17fdff")
                assertTrue(walk(half, b, 0xdff or f.e.needs) is MotionSim.Prog, "$at: bit 18 is all it needs")
                assertEquals(-5, walk(half, b, TransitionRehearsal.C5F_FEATURES), "$at: the $name half without bit 18")
                val s = half.tracks.single().segments.single()
                assertTrue(half.tracks.single().backdrop is Motion.Backdrop.None && s.verb == Motion.TILES, at)
                assertTrue(s.h0 == p.seed && s.opt == 0 && s.w0 == 256 && s.w1 == 0 && s.lvl0 == 15 && s.lvl1 == 15, "$at: the $name half's segment")
            }
            assertEquals(0, b.out.tracks.single().segments.single().aux0, at)
            assertEquals(p.timing.outSteps, b.inn.tracks.single().segments.single().aux0, "$at: the in half's clock")
            val o = rec(b.out); val i = rec(b.inn)
            assertEquals(TilesSim.TAKE or TilesSim.OLD, o.flags, "$at: the out half's flags"); assertEquals(TilesSim.DOT, o.draw, at)
            assertEquals(TilesSim.USE or TilesSim.LAND, i.flags and (TilesSim.OLD or TilesSim.NEW).inv(), "$at: the in half's flags")
            for (k in o.bytes.indices) if (k != 2 && k != 3) assertEquals(o.bytes[k], i.bytes[k], "$at: byte $k of the two records")
            assertEquals(o.bytes[3].toInt() and 0xF, i.bytes[3].toInt() and 0xF, "$at: the schedule and the path")
            val t = p.timing; val n = t.outSteps + t.steps
            assertEquals(t.outSteps, b.out.T, at); assertEquals(t.steps, b.inn.T, at)
            assertTrue(kotlin.math.abs(n.toDouble() * t.period - len * 1.024) <= n, "$at: ${t.outSteps} + ${t.steps} × ${t.period} plays ${t.wholeMs} ms")
            assertEquals(maxOf(Transitions.LEAST_STEPS, Math.round(n * (if (f.e == Effect.DUST) 8.0 else 9.0) / 28).toInt()), t.outSteps, "$at: the out half's share")
            if (frames in 4..14 && len <= 450) {
                // the frames asked for, or as many as the length holds at the step the count makes (a tick a step to spare)
                val holds = (len * 1.024 / (p.ms * 1.024 * 1.10 + 2)).toInt()
                assertTrue(n <= frames && n >= minOf(frames, holds), "$at: $n frames, ${p.describe()}")
            }
            assertTrue(b.withinShare && b.blob.size <= CfwModes.TRANSITION_SLOT, "$at: ${b.outCost} / ${b.inCost} u, ${b.blob.size} B")
            // a speck covers the same distance at every count: a speed × the steps, an acceleration × their square (within the
            // whole number a step's value is)
            fun goes(k: Int, px: Int, pow: Int = 1) = Math.pow(n / 28.0, pow.toDouble()).let {
                assertTrue(kotlin.math.abs(kotlin.math.abs(i.p[k]) * it - px) <= it, "$at: P$k ${i.p[k]} over $n steps") }
            if (f.e == Effect.SWARM) { goes(3, 24); goes(5, 40) }
            if (f.e == Effect.DUST) { goes(0, 40); goes(3, 24, 2); goes(5, 96) }
            val s = TilesSim.Schedule(TilesSim.walk(i.bytes, 0, lines = false, perLens = false)!!, TilesSim.grid(p.area, p.tw, p.th), p.seed)
            val tiles = 0 until TilesSim.grid(p.area, p.tw, p.th).count
            assertTrue(tiles.maxOf { s.lift(it) } <= n - 1 && tiles.maxOf { s.land(it) } <= n - 1, "$at: a tile lifts or lands past step ${n - 1}")
            if (f.e == Effect.SWARM && f.landing == TilesSim.FRAGMENT)
                assertTrue(tiles.maxOf { s.lift(it) } + i.life <= t.outSteps, "$at: the flock is not spent by the out half's last step")
        }
    }

    /** §13.12: Swarm's old screen lifts from left to right, at his default `Frames` 10 (3 steps out) and at 8 as at `Auto`:
     *  the mean step a tile lifts at is later in the middle third of the screen than in the left, and later in the right than
     *  in the middle, by a quarter of a step at least — more than the jitter alone leaves between two thirds. */
    @Test
    fun swarmLiftsFromLeftToRightAtFewFramesToo() {
        for (h in heights) for (frames in listOf(10, 8, 0)) {
            val p = pick(Form(Effect.SWARM), h, at(Dense.SPARSE, h), at(Dense.SPARSE, h, 2), frames = frames)
            if (frames != 0) assertEquals(3, p.timing.outSteps, "$h / $frames: the out half's steps")
            val g = TilesSim.grid(p.area, p.tw, p.th)
            val s = TilesSim.Schedule(TilesSim.walk(rec(build(p).out).bytes, 0, lines = false, perLens = false)!!, g, p.seed)
            val (left, middle, right) = (0 until 3).map { t -> (0 until g.count).filter { it % g.cols * 3 / g.cols == t }.map { s.lift(it) }.average() }
            assertTrue(middle - left >= 0.25 && right - middle >= 0.25, "$h / $frames: the mean lift step by thirds $left / $middle / $right")
        }
    }

    /** Back and leaving the clock: Dust's wind blows from the other side — the same bytes with the sweep's and the wind's
     *  signs turned — and Swarm and Hologram play one form. */
    @Test
    fun dustsBackBlowsFromTheOtherSide() {
        val a = at(Dense.MEDIAN, 352); val b = at(Dense.MEDIAN, 352, 2)
        for (e in three) {
            val f = build(pick(Form(e), 352, a, b)); val r = build(pick(Form(e, true), 352, a, b))
            assertEquals(e != Effect.DUST, e.forwardOnly, e.label)
            assertEquals(e == Effect.DUST, r.reversed, "${e.label}: what the act's line calls reversed")
            for ((x, y) in listOf(f.out to r.out, f.inn to r.inn)) {
                val p = rec(x); val q = rec(y)
                if (e != Effect.DUST) { assertEquals(p.cx, q.cx); assertContentEquals(p.p, q.p, e.label); continue }
                assertTrue(p.cx == 127 && q.cx == -127 && p.p[0] > 0 && q.p[0] == -p.p[0], "the sweep ${p.cx} / ${q.cx}, the wind ${p.p[0]} / ${q.p[0]}")
            }
        }
        // on the picture: a third into the act the side the wind comes from is bare and the other still stands
        for (reversed in listOf(false, true)) {
            val p = pick(Form(Effect.DUST, reversed), 352, lit(352), lit(352, 0))
            val last = paint(p, build(p), Pack.rect(lit(352), full), ByteArray(full.w / 2 * full.h), left = true).first.last()
            fun ink(x: Int) = (0 until 352).count { y -> TilesNib(last, x, y) == 15 }
            assertTrue(ink(if (reversed) 0 else 639) == 352 && ink(if (reversed) 600 else 39) < 20, "reversed $reversed: ${ink(0)} / ${ink(39)} / ${ink(600)} / ${ink(639)}")
        }
    }

    // -------------------------------------------------------------------------------------------- the model's paint
    private val full = Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H)
    private val stride = Geometry.PANEL_W / 2
    @Suppress("FunctionName") private fun TilesNib(b: ByteArray, x: Int, y: Int) = (b[y * stride + x / 2].toInt() and 0xFF).let { if (x and 1 == 0) it shr 4 else it and 15 }

    /** Every step of both halves on one lens, as the model draws them from [old] to [new]. */
    private fun paint(p: TilePick, b: Transitions.Built, old: ByteArray, new: ByteArray, left: Boolean, sb: Int = p.sb): Pair<List<ByteArray>, List<ByteArray>> {
        val g = TilesSim.grid(p.area, p.tw, p.th)
        val mask = TilesSim.Mask()
        TilesSim.take(mask, old, stride, p.area, g)
        fun half(prog: MotionProgram, from: ByteArray, steps: Int, tau0: Int): List<ByteArray> {
            val r = rec(prog)
            val raw = r.bytes.copyOf().also { it[28] = sb.toByte(); it[29] = (sb shr 8).toByte() }      // §13.3: sb at 28
            val w = TilesSim.walk(raw, 0, lines = false, perLens = false)!!; val s = TilesSim.Schedule(w, g, p.seed)
            var at = from
            return (1..steps).map { j ->
                at = at.copyOf()
                val stand = TilesSim.pass(at, stride, new, p.area, g, w, s, (tau0 + j).toLong()) { TilesSim.oldLit(mask, w, g, it) }
                TilesSim.specks(at, stride, new, p.area, g, w, s, p.seed, (tau0 + j).toLong(), TileActs.DENSITY, 0, 15, !left, stand) { TilesSim.oldLit(mask, w, g, it) }
                at
            }
        }
        val out = half(b.out, old, p.timing.outSteps, 0)
        return out to half(b.inn, out.last(), p.timing.steps - 1, p.timing.outSteps)
    }

    /**
     * `sb` holds every speck: on two lenses whose pictures differ, at every step of both halves, the specks counted from the
     * programs' own records are at most the pick's count, which is reached — and the pictures drawn under `sb` are those
     * drawn with room for every tile's two specks. The count is the larger lens's whichever that is.
     */
    @Test
    fun sbHoldsEverySpeckOfEveryStepOnBothLenses() {
        for (f in forms) for (h in listOf(288, 352, 480)) for ((d, len, frames) in listOf(Triple(Dense.SPARSE, 450, 0), Triple(Dense.P90, 300, 0), Triple(Dense.P90, 450, 10)))
            for (heavy in 0..1) {
                val at = "$f at $h, $d, $len ms / $frames, lens $heavy the fuller"
                val seed = 7 * h + len + heavy
                val pair = listOf(at(Dense.SPARSE, h, 3) to at(Dense.SPARSE, h, 4), at(d, h, 5) to at(d, h, 6)).let { if (heavy == 1) it else it.reversed() }
                val p = TilePick.of(f.e, f.reversed, area(h), len, frames, seed, pair.map { (o, n) -> TilePick.Lens(o, n) }, f.landing)
                val b = build(p)
                val most = pair.maxOf { (old, new) ->
                    val t = p.timing
                    val out = TileOracle(rec(b.out), p.seed, p.area); val inn = TileOracle(rec(b.inn), p.seed, p.area)
                    val o = out.litIn(old); val n = out.litIn(new)
                    maxOf((1..t.outSteps).maxOf { out.drawn(it, o, n) }, (t.outSteps + 1 until t.outSteps + t.steps).maxOf { inn.drawn(it, o, n) })
                }
                assertEquals(most, p.specks, "$at: the most specks a step draws"); assertEquals(most, p.shown, "$at: nothing is left to paint")
                assertEquals(rec(b.out).sb, p.sb, at); assertEquals(rec(b.inn).sb, p.sb, at)
                assertEquals(most + (most + 7) / 8, p.sb, "$at: an eighth over the count")
                for ((k, lens) in pair.withIndex()) {
                    val old = Pack.rect(lens.first, full); val new = Pack.rect(lens.second, full)
                    val under = paint(p, b, old, new, k == 0, sb = p.specks); val free = paint(p, b, old, new, k == 0, sb = 0xFFFF)
                    for ((x, y) in (under.first + under.second).zip(free.first + free.second)) assertTrue(x.contentEquals(y), "$at: a speck is missing on lens $k")
                }
            }
    }

    // --------------------------------------------------------------------------------------------------- the ladder
    /** The frames [f] plays under `Auto` on a [tw] × [th] grid, and whether its count keeps the share, worked out apart from
     *  the pick: [TileOracle]'s count at the most steps [len] holds, its step's time, the steps that time leaves, counted again
     *  until they stand; the share by §13.9's terms (the in half's, LAND's copy with them). */
    private fun framesOn(f: Form, h: Int, old: Gray8, new: Gray8, len: Int, tw: Int, th: Int): Pair<Int, Boolean> {
        var t = Transitions.halves(f.e, len, 0, 0.0)
        while (true) {
            val (out, inn) = listOf(true, false).map { TileOracle(TileActs.record(f.e, f.reversed, area(h), t, tw, th, 0, it, landing = f.landing), 0x5EED, area(h)) }
            val o = out.litIn(old); val n = out.litIn(new)
            val lifts = (1..t.outSteps).maxOf { out.drawn(it, o, n) }; val lands = (t.outSteps + 1 until t.outSteps + t.steps).maxOf { inn.drawn(it, o, n) }
            val next = Transitions.halves(f.e, len, 0, TilePick.stepMs(f.e, area(h), o.indices.count { o[it] || n[it] }, lifts, lands, tw, th, f.landing))
            if (next.outSteps + next.steps >= t.outSteps + t.steps && next.period <= t.period) {
                val a = 640L * h
                val speck = 192 + 12 * when { f.landing == TilesSim.FRAGMENT && f.e == Effect.SWARM -> tw * th; f.e == Effect.SWARM -> 4; else -> 2 }
                return t.outSteps + t.steps to (1024 + 5 * a + 128L * o.size + maxOf(lifts, lands).toLong() * speck <= 6_400_000)
            }
            t = next
        }
    }

    /** The grid each screen plays on under `Auto` at 450 ms, both pictures lighting the same tiles, by the height: the first
     *  of 4 × 4, 8 × 4 and 8 × 8 inside the share that gives 19 frames, else the one inside it with the most, the finer on
     *  a tie — and 8 × 8, which refuses the act, where none is inside it. */
    @Test
    fun theLadderTakesTheFirstGridThatPlaysNineteenFramesElseTheMost() {
        val got = StringBuilder(); val plays = ArrayList<String>()
        for (f in forms.filter { !it.reversed }) for (h in heights) {
            got.append("$f | $h | ")
            val row = ArrayList<String>()
            for (d in Dense.entries.map { it.name to at(it, h) } + ("ALL" to lit(h))) {
                val p = pick(f, h, d.second, d.second)
                val n = p.timing.let { it.outSteps + it.steps }
                val on = TilePick.LADDER.associateWith { (tw, th) -> framesOn(f, h, d.second, d.second, 450, tw, th) }
                val inside = on.filterValues { it.second }.mapValues { it.value.first }
                val best = inside.entries.firstOrNull { it.value >= 19 }?.key ?: inside.entries.firstOrNull { it.value == inside.values.max() }?.key ?: (8 to 8)
                assertEquals(best to on.getValue(best).first, (p.tw to p.th) to n, "$f at $h, ${d.first}: the grids' frames and shares $on")
                row += "${p.tw}×${p.th} $n"
                got.append("${d.first} ${p.tw}×${p.th} sb ${p.sb} ${n}f P${p.timing.period} %.1f ms %.2f M u; ".format(p.ms, build(p).let { maxOf(it.outCost, it.inCost) / 1e6 }))
            }
            got.append("\n")
            plays += "$f, $h: " + row.joinToString(" · ")
        }
        println("The ladder at 450 ms under Auto (modeled):\n$got")
        // the grid and the frames of each: a sparse, a median, a 90th-percentile screen, a book page, every pixel lit
        val want = listOf(
            "Swarm, 288: 4×4 28 · 4×4 28 · 8×4 27 · 8×8 20 · 8×8 17",
            "Swarm, 352: 4×4 28 · 4×4 24 · 8×4 23 · 8×8 17 · 8×8 14",
            "Swarm, 416: 4×4 28 · 4×4 20 · 8×8 27 · 8×8 14 · 8×8 12",
            "Swarm, 480: 4×4 28 · 8×4 28 · 8×8 24 · 8×8 12 · 8×8 10",
            "Swarm (fragments landing), 288: 4×4 28 · 4×4 28 · 4×4 20 · 8×8 12 · 8×8 9",
            "Swarm (fragments landing), 352: 4×4 28 · 4×4 27 · 8×4 19 · 8×8 10 · 8×8 8",
            "Swarm (fragments landing), 416: 4×4 28 · 4×4 24 · 8×4 16 · 8×8 8 · 8×8 7",
            "Swarm (fragments landing), 480: 4×4 28 · 4×4 20 · 8×4 14 · 8×8 7 · 8×8 6",
            "Dust, 288: 4×4 28 · 4×4 28 · 4×4 28 · 8×4 28 · 8×4 23",
            "Dust, 352: 4×4 28 · 4×4 28 · 4×4 28 · 8×4 24 · 8×4 19",
            "Dust, 416: 4×4 28 · 4×4 28 · 4×4 28 · 8×4 20 · 8×8 28",
            "Dust, 480: 4×4 28 · 4×4 28 · 4×4 25 · 8×8 28 · 8×8 25",
            "Hologram, 288: 4×4 28 · 4×4 28 · 4×4 28 · 8×4 25 · 8×4 20",
            "Hologram, 352: 4×4 28 · 4×4 28 · 4×4 28 · 8×4 23 · 8×8 28",
            "Hologram, 416: 4×4 28 · 4×4 28 · 4×4 27 · 8×8 28 · 8×8 27",
            "Hologram, 480: 4×4 28 · 4×4 28 · 4×4 24 · 8×8 28 · 8×8 24")
        assertEquals(want, plays)
    }

    /** The rest of the pick's rules: at 225 ms no grid holds 19 frames and all three play 14, so the finest plays; on a
     *  dense screen the grid with the most frames; `Frames` sets the steps and not the grid; the share of the step budget
     *  moves the ladder too (a length past the rows', where the time alone would keep 4 × 4), holds where no grid plays 19,
     *  and bounds the eighth; a screen too full for the share even on 8 × 8 is built, and its cost says so. */
    @Test
    fun theShareAndTheFramesBoundThePick() {
        val sparse = at(Dense.SPARSE, 352)
        fun grid(p: TilePick) = p.tw to p.th
        fun frames(p: TilePick) = p.timing.let { it.outSteps + it.steps }
        for (f in forms) {
            pick(f, 352, sparse, sparse, len = 225).let { assertEquals((4 to 4) to 14, grid(it) to frames(it), "$f at 225 ms") }
            val auto = pick(f, 352, sparse, sparse); val ten = pick(f, 352, sparse, sparse, frames = 10)
            assertTrue(grid(auto) == 4 to 4 && grid(ten) == 4 to 4, "$f: a sparse screen's grid")
            assertEquals(10, frames(ten), "$f: the frames asked for")
            val dense = at(Dense.P90, 352)
            pick(f, 352, dense, dense, frames = 10).let { assertEquals(grid(pick(f, 352, dense, dense)) to 10, grid(it) to frames(it), "$f: the grid is Auto's, the frames the row's") }
        }
        // a fragment is priced by its pixels, so on a dense screen the finer grid can play more frames than 8 × 8
        val dense = at(Dense.P90, 480)
        pick(fragments, 480, dense, dense).let { assertEquals((8 to 4) to 14, grid(it) to frames(it), "a dense screen at 480: ${it.describe()}") }
        // 10,688 tiles on 4 × 4 at 1,600 ms: 70 ms a step holds 21 frames, but its fragments pass the share (9,035 at most)
        val book = at(Dense.BOOK, 352)
        assertEquals(8 to 4, grid(pick(fragments, 352, book, book, len = 1600)), "the share moves the ladder")
        // 6,290 tiles of 4 × 4, each alone in its 8 × 4: no grid plays 19 frames, and 4 × 4, which plays the most, passes the share (6,266 at most)
        val alone = screen(480, 6290, 6290, 4000)
        pick(fragments, 480, alone, alone).let { p ->
            val on = TilePick.LADDER.map { (tw, th) -> framesOn(fragments, 480, alone, alone, 450, tw, th) }
            assertTrue(!on[0].second && on[0].first > on[1].first && on[0].first < 19 && on[1].second && on[1].first >= on[2].first, "$on")
            assertEquals((8 to 4) to on[1].first, grid(p) to frames(p), "the share holds where no grid plays 19: ${p.describe()}")
            assertTrue(build(p).withinShare, p.describe())
        }
        // at 480 the share holds 4,425 fragments of 8 × 8: 4,200 lit tiles take the room left and not their eighth
        val some = Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { g -> for (i in 0 until 4200) g.fillRect(Rect(i % 80 * 8, i / 80 * 8, 8, 8), 17) }
        pick(fragments, 480, some, some).let { p ->
            assertTrue(grid(p) == 8 to 8 && p.specks == 4200 && p.sb == 4425, p.describe())
            assertTrue(build(p).withinShare, "sb inside the share")
        }
        pick(fragments, 480, lit(480), lit(480)).let { p ->
            assertTrue(p.specks == 4800 && p.sb == 4800, p.describe())
            assertTrue(!build(p).withinShare, "every tile of a 480 screen lit passes the share")
        }
        // an eighth never passes a tile's two specks: with Swarm's dots landing nearly every tile has both in the air at once
        val both = pick(Form(Effect.SWARM), 352, lit(352), lit(352))
        assertTrue(grid(both) == 8 to 8 && both.specks > 2 * 3520 * 8 / 9 && both.sb == 2 * 3520, both.describe())
    }

    /** The step's time, as modeled: `ANIM-B2` §2.8's figures over the tiles and specks counted — a screen lit in both
     *  pictures at 1,947 tiles is 16.4 ms at 352 with two dots a tile, 0.4 ms more at 480 — and a fragment's 0.156 µs for each
     *  pixel past the dot's four, in the in half alone; the longer half's step is the act's. */
    @Test
    fun theStepsTimeIsTheModels() {
        fun ms(e: Effect, h: Int, lit: Int, out: Int, inn: Int, tw: Int = 4, th: Int = 4, landing: Int = TilesSim.DOT) = TilePick.stepMs(e, area(h), lit, out, inn, tw, th, landing)
        assertEquals(0.646 + 1.2 + 0.0015 * 1947 + 0.003 * 3894, ms(Effect.SWARM, 352, 1947, 1947, 3894), 1e-9)
        assertEquals(0.4, ms(Effect.DUST, 480, 1947, 700, 9) - ms(Effect.DUST, 352, 1947, 700, 9), 1e-9)
        assertEquals(0.646 + 1.4 + 0.0015 * 100 + 0.003 * 50, ms(Effect.DUST, 416, 100, 50, 20), 1e-9)
        for ((out, inn) in listOf(1000 to 0, 0 to 1000)) assertEquals(0.002 * 1000, ms(Effect.HOLOGRAM, 352, 0, out, inn) - ms(Effect.HOLOGRAM, 352, 0, 0, 0), 1e-9)
        for ((grid, us) in listOf((4 to 4) to 4.872, (8 to 4) to 7.368, (8 to 8) to 12.36)) {
            fun over(out: Int, inn: Int) = ms(Effect.SWARM, 352, 0, out, inn, grid.first, grid.second, TilesSim.FRAGMENT) - ms(Effect.SWARM, 352, 0, 0, 0)
            assertEquals(us, over(0, 1000), 1e-9, "a fragment of $grid (µs)")
            assertEquals(3.0, over(1000, 0), 1e-9, "the out half's dot on $grid (µs)")
            assertEquals(3.0, over(1000, 200), 1e-9, "the longer half's on $grid (µs)")
        }
    }

    /** Each half is timed at what it draws: with fragments landing, a book page left for a sparse screen is the out half's
     *  dots (27 frames at 352, where the page's count at the fragment's rate would leave 9), and a sparse screen left for a
     *  book page the in half's fragments. */
    @Test
    fun eachHalfOfSwarmIsTimedAtItsOwnRate() {
        val full = at(Dense.BOOK, 352); val sparse = at(Dense.SPARSE, 352, 2)
        for ((old, new) in listOf(full to sparse, sparse to full)) {
            val p = pick(fragments, 352, old, new); val b = build(p); val t = p.timing
            val (out, inn) = listOf(b.out, b.inn).map { TileOracle(rec(it), p.seed, p.area) }
            val o = out.litIn(old); val n = out.litIn(new)
            val lifts = (1..t.outSteps).maxOf { out.drawn(it, o, n) }; val lands = (t.outSteps + 1 until t.outSteps + t.steps).maxOf { inn.drawn(it, o, n) }
            val leaves = old === full
            assertTrue(p.tw to p.th == 8 to 8 && if (leaves) lifts > 4 * lands else lands > 4 * lifts, "$lifts dots, $lands fragments: ${p.describe()}")
            assertEquals(0.646 + 1.2 + 0.0015 * p.litTiles + if (leaves) 0.003 * lifts else 0.01236 * lands, p.ms, 1e-9, p.describe())
            assertEquals(maxOf(lifts, lands), p.specks, "sb holds the larger count of the two")
            assertEquals(if (leaves) 27 else 10, t.outSteps + t.steps, p.describe())
        }
    }

    /** What is still to be painted on the arriving screen counts as lit in `sb` and adds nothing to the step's time, so
     *  neither the grid nor the frames move for it; nothing outside the area counts; two dark screens draw no speck. */
    @Test
    fun theUnpaintedRowsCountInSbAndNotInTheStepsTime() {
        val none = lit(352, 0)
        val rows = listOf(Rect(0, 0, 640, 34), Rect(600, 322, 80, 60))
        for (f in forms) {
            val dark = pick(f, 352, none, none)
            assertTrue(dark.specks == 0 && dark.sb == 0 && dark.litTiles == 0, "$f: ${dark.describe()}")
            assertTrue(walk(build(dark).inn, build(dark), TransitionRehearsal.TILES_FEATURES) is MotionSim.Prog)
            fun full(old: Gray8, new: Gray8) = TilePick.of(f.e, f.reversed, area(352), 450, 0, 0x5EED, listOf(TilePick.Lens(old, new, rows)), f.landing)
            // the rows as they would be, painted full: what `sb` has to hold
            val painted = lit(352, 0).also { g -> for (r in rows) r.intersect(area(352))?.let { g.fillRect(it, 255) } }
            val p = full(none, none)
            assertTrue(p.litTiles == 0 && p.shown == 0 && p.ms == dark.ms && p.timing == dark.timing, "$f: the step's time: ${p.describe()}")
            assertEquals(pick(f, 352, none, painted).litTiles, 9 * 160 + 10 * 8, "$f: two rects on a 4 × 4 grid")
            assertEquals(pick(f, 352, none, painted).let { it.specks to it.sb }, p.specks to p.sb, "$f: the specks of the two rects")
            assertEquals(f.e == Effect.DUST, p.specks == 0, "$f: a landing tile's speck")
            // on a median screen: the grid, the frames and the time are those of the pictures alone, `sb` is not
            val a = at(Dense.MEDIAN, 352); val b = at(Dense.MEDIAN, 352, 2)
            val alone = pick(f, 352, a, b); val with = full(a, b)
            assertEquals(listOf(alone.tw, alone.th, alone.timing, alone.litTiles, alone.shown, alone.ms), listOf(with.tw, with.th, with.timing, with.litTiles, with.shown, with.ms), "$f")
            assertTrue(with.shown == alone.specks && if (f.e == Effect.DUST) with.sb == alone.sb else with.specks > alone.specks && with.sb > alone.sb, "$f: ${with.describe()}")
        }
        // the least gray that shows is level 1 (9 of 255): 8 shows nothing
        val faint = Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { it.pix[100 * 640 + 7] = 8; it.pix[200 * 640 + 9] = 9 }
        assertEquals(1, pick(Form(Effect.DUST), 352, faint, none).litTiles)
    }

    /** A TILES effect is built only from a pick over this act's pictures, and has no step time of its own. */
    @Test
    fun aTilesEffectIsBuiltFromItsPickAlone() {
        val a = at(Dense.MEDIAN, 352)
        for (e in three) {
            val p = pick(Form(e), 352, a, a)
            assertTrue(assertFailsWith<LintError> { Transitions.build(fx, e, false, area(352), p.timing, 1024, 2048) }.message!!.contains("not counted"))
            for (q in listOf(Triple(true, area(352), p.timing), Triple(false, area(480), p.timing), Triple(false, area(352), p.timing.copy(period = 40))))
                assertTrue(assertFailsWith<LintError> { Transitions.build(fx, e, q.first, q.second, q.third, 1024, 2048, tiles = p) }.message!!.contains("another act's"))
            assertFailsWith<LintError> { Transitions.timingFor(e, 450, 0, area(352)) }
        }
    }

    // ------------------------------------------------------------------------------------------------- on the glasses' model
    /** Each act played as the shell sends it, on time and late, under `Auto` and at 10 frames, at 352 and 480: the arriving
     *  frame shows nothing of itself in the out half and is the panel at the end; a late one holds the out half's last pose
     *  (`MOTION.md` §7). */
    @Test
    fun theActsPlayOnTimeAndLateAndHoldTheirPose() {
        for (f in forms) for (h in listOf(352, 480)) for (frames in listOf(0, 10)) for (late in listOf(-1, 2)) {
            val at = "$f at $h / $frames, late $late"
            val old = at(Dense.P90, h); val new = at(Dense.MEDIAN, h, 2)
            val p = pick(f, h, old, new, frames = frames)
            val r = TransitionRehearsal.play(TransitionRehearsal.Plan(f.e, f.reversed, h, p.timing, batches = 3, lateBy = late, tiles = p), old, new)
            assertTrue(r.failures.isEmpty(), "$at: ${r.failures}")
            assertEquals(p.sb, rec(r.built.out).sb, at)
            val last = r.frames.last { it.label == "out ${p.timing.outSteps}" }
            if (late >= 0) {
                val held = r.frames.dropWhile { it !== last }.drop(1).takeWhile { it.label != "late PLAY-AFTER" }
                assertTrue(held.isNotEmpty() && held.all { it.l.contentEquals(last.l) && it.r.contentEquals(last.r) }, "$at: the held pose moved")
            }
            if (f.e == Effect.SWARM && f.landing == TilesSim.FRAGMENT) assertTrue(last.l.all { it.toInt() == 0 }, "$at: the flock is spent at the out half's end")
        }
        // the rehearsal's own plan counts the two pictures at the same rule, and names the word that offers the three
        val plan = TransitionRehearsal.tilePlan(Effect.DUST, true, 352, 450, 0, at(Dense.P90, 352), at(Dense.MEDIAN, 352, 2))
        assertEquals(0x17fdff, plan.features)
        assertEquals(pick(Form(Effect.DUST, true), 352, at(Dense.P90, 352), at(Dense.MEDIAN, 352, 2)).describe(), plan.tiles!!.describe())
        val without = TransitionRehearsal.play(plan.copy(features = 0x13fdff), lit(352), lit(352)).failures
        assertTrue(without.any { "refused the out PLAY" in it }, "a word without bit 18 plays nothing: $without")
    }

    // ------------------------------------------------------------------------------------------------------ the rows
    /** The rows: the three at the end of each tier's list, only on a session that reports bit 18 (alone enough); one list
     *  a session word, and a stored check of theirs kept where they are not offered. */
    @Test
    fun theTierRowsOfferTheThreeOnlyWithBit18() {
        var st = ShellSettings()
        var word = 0x17fdff
        val w = wm.damage.core.shell.SettingsWindow(FakeText(), { st }, {}, bindBuild = { true }, effectsInForce = { true }, effectFeatures = { word })
        fun names(features: Int, tier: Transitions.Tier): List<String> { word = features
            return w.rowsForTest("Animations", tier.title).map { it.first }.filter { it.startsWith("${tier.title} · ") }.map { it.substringAfter(" · ") } }
        val last = listOf("Shatter", "Swarm", "Dust", "Hologram")
        for (t in Transitions.Tier.entries) {
            assertEquals(last, names(0x17fdff, t).takeLast(4), t.title)
            assertEquals(names(0x17fdff, t).dropLast(3), names(0x13fdff, t), "${t.title} without bit 18")
            assertEquals(names(0xdff, t) + last.drop(1), names(0xdff or DamageMsg.FEATURE_TILES, t), "${t.title}: bit 18 is all they need")
            assertTrue(three.none { it.id in st.effectsOf(t) }, "${t.title}: unchecked at first")
            st = st.withTier(t, effects = listOf("swarm", "hologram"))
            assertEquals(listOf("swarm", "hologram"), st.effectsOf(t), "${t.title}: the stored check")
            assertTrue(three.map { it.id }.none { id -> Transitions.offered(t, 0x13fdff).any { it.id == id } })
        }
    }
}

/** §13.5–§13.7 counted from the record the glasses read, apart from [TilePick]: how many specks step τ draws. */
internal class TileOracle(private val r: Motion.TileRecord, private val seed: Int, private val a: Rect) {
    private val cols = (a.w + r.tw - 1) / r.tw; private val rows = (a.h + r.th - 1) / r.th
    private fun mix(v: Int): Int { var x = v; x = x xor (x ushr 16); x *= 0x7FEB352D; x = x xor (x ushr 15); x *= 0x846CA68B.toInt(); return x xor (x ushr 16) }
    private fun h3(s: Int, p: Int, k: Int) = mix(mix(s xor mix(p xor 0x9E3779B9.toInt())) xor mix(k xor 0x85EBCA6B.toInt()))
    private fun along(p: Int) = ((p % cols) * r.tw + r.tw / 2).toLong() * r.cx + ((p / cols) * r.th + r.th / 2).toLong() * r.cy
    private val ends = listOf(0, cols - 1, (rows - 1) * cols, rows * cols - 1).map { along(it) }
    private val zeta = LongArray(cols * rows) { p ->
        if (r.schedule == TilesSim.RANDOM) (h3(seed, p, 0) and 4095).toLong() else (along(p) - ends.min()) * 4095 / (ends.max() - ends.min()) }
    private val jit = LongArray(cols * rows) { p -> Integer.toUnsignedLong(h3(seed, p, 1)) % (r.jit + 1) }
    private val lift = LongArray(cols * rows) { p -> r.lift0 + zeta[p] * r.span / 4096 + jit[p] }
    private val land = LongArray(cols * rows) { p -> maxOf(lift[p] + r.lag, r.land0 + zeta[p] * r.lspan / 4096 + jit[p]) }
    private val hi = r.lv and 15; private val lo = r.lv shr 4

    fun litIn(g: Gray8): BooleanArray = BooleanArray(cols * rows) { p ->
        (0 until r.th).any { y -> (0 until r.tw).any { x -> val px = a.x + p % cols * r.tw + x; val py = a.y + p / cols * r.th + y
            px < a.right && py < a.bottom && Pack.level(g.pix[py * g.w + px].toInt() and 0xFF) > 0 } }
    }

    fun drawn(tau: Int, old: BooleanArray, new: BooleanArray): Int = (0 until cols * rows).sumOf { p ->
        val a = tau - lift[p]; val b = land[p] - tau
        val o = r.has(TilesSim.OLD) && old[p] && a >= 0 && a < r.life && (hi * (r.life - a) + lo * a) / r.life > 0
        val n = r.has(TilesSim.NEW) && new[p] && b in 1..r.nlife && (hi * (r.nlife - b) + lo * b) / r.nlife > 0
        (if (o) 1 else 0) + (if (n) 1 else 0)
    }
}
