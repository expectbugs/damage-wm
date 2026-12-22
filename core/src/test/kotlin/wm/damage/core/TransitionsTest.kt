package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.motion.Motion
import wm.damage.core.motion.MotionProgram
import wm.damage.core.motion.TransitionRehearsal
import wm.damage.core.motion.Transitions
import wm.damage.core.sim.MotionSim
import wm.damage.core.wire.DamageMsg

/**
 * Build C3, stage DP2: the transitions' programs on the simulator's model (`FIRMWARE.md` §7.2–§7.7, §7.12). Context for
 * the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device.
 *
 * Pins: every effect's in half lands the arriving frame exactly and a two-batch frame shows nothing of itself before it
 * (the rehearsal on `GlassFirmwareSim`, both lenses); a late frame holds the out pose; each Back is its Select reversed in
 * time (what the picture does, step by step); the fold invariant on every out program (two wake schedules, one panel);
 * the step budget's headroom per effect at the four heights.
 */
class TransitionsTest {
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xdff), DamageMsg.FLAG_DRAW2 or DamageMsg.FLAG_ENGINE or DamageMsg.FLAG_EFFECTS)
    private val stride = Geometry.PANEL_W / 2

    /** Every (tier, effect, reversed) a shell can play: Select forward and Back reversed for Select's six; Lock forward
     *  (entering the silent clock) and reversed (leaving it) for its four. */
    private val plays: List<Triple<Transitions.Tier, Transitions.Effect, Boolean>> =
        Transitions.effectsOf(Transitions.Tier.SELECT).flatMap { listOf(Triple(Transitions.Tier.SELECT, it, false), Triple(Transitions.Tier.BACK, it, true)) } +
            Transitions.effectsOf(Transitions.Tier.LOCK).flatMap { listOf(Triple(Transitions.Tier.LOCK, it, false), Triple(Transitions.Tier.LOCK, it, true)) }
    /** The plays whose programs are paths (C3 DM-T: Encode and Matrix draw from the atlas and have rows of their own below).
     *  Stage A1: the Batman and CRT with them (their builders are their own; the Batman's emblem at [EMBLEM_AT4]). */
    private val pathPlays = plays.filter { !it.second.glyphs && !it.second.tiles }

    /** Stage A1: where these tests' model holds the Batman's emblem (the shell's block is below its slots; any free place
     *  serves the model) — written by [program] beside every program's records. */
    private val EMBLEM_AT4 = 0xC000
    private val emblem = Motion.Source.record(EMBLEM_AT4, wm.damage.core.motion.Emblem.record)
    /** Squeeze-pop's pop-burst, after the emblem in the block ([wm.damage.core.motion.Emblem.block] at [EMBLEM_AT4]). */
    private val burst = Motion.Source.record(EMBLEM_AT4 + wm.damage.core.motion.Emblem.BURST_AT / 4, wm.damage.core.motion.Emblem.burst)

    /** [Transitions.build] with the block at [EMBLEM_AT4] (the Batman reads its emblem, Squeeze-pop its burst). */
    private fun buildT(e: Transitions.Effect, rev: Boolean, area: Rect, timing: Transitions.Timing, at4: Int, room: Int, depth: Int = 8,
                       seed: Int = 0x5EED, glyphs: Transitions.Glyphs? = null, plane: Int = depth, start: Transitions.RainStart = Transitions.RAIN_START) =
        Transitions.build(fx, e, rev, area, timing, at4, room, depth, seed, glyphs, plane, start,
            emblem = if (e == Transitions.Effect.SQUEEZEPOP) burst else emblem)

    /** A leaving screen: bars like a list's rows, a band, a rail — every level somewhere. */
    private fun oldScreen(): Gray8 = Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { g ->
        for (r in 0 until 14) g.fillRect(Rect(32, 40 + r * 32, 400 + (r * 37) % 160, 22), ((r % 12) + 4) * 17)
        g.fillRect(Rect(24, 200, 592, 64), 2 * 17)
        g.fillRect(Rect(612, 34, 6, 300), 9 * 17)
    }

    /** An arriving screen: a grid of boxes at many levels. */
    private fun newScreen(): Gray8 = Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { g ->
        for (j in 0 until 7) for (i in 0 until 9) g.fillRect(Rect(16 + i * 68, 24 + j * 64, 56, 48), (((i + 2 * j) % 15) + 1) * 17)
    }

    @Test
    fun everyEffectsInHalfLandsTheArrivingFrameAndHidesItUntilThen_DP2() {
        val timing = Transitions.timing(450, 10)
        val failures = ArrayList<String>()
        for ((tier, e, rev) in plays) for (h in listOf(288, 352, 416, 480)) {
            val r = TransitionRehearsal.play(plan(e, rev, h, timing, batches = 2), oldScreen(), newScreen())
            failures += r.failures.map { "${tier.word} ${e.label}${if (rev) " reversed" else ""} at $h: $it" }
            assertTrue(r.frames.size >= 2 * timing.steps, "${e.label} at $h: ${r.frames.size} frames")
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    /** The rehearsal's plan at the word the effect's build reports: its default (C3's, or 0x11fdff for bits 14–16), and
     *  for Shatter the fall's word beside them (0x13fdff, bit 17), which its rehearsal names. A TILES effect's plan is
     *  counted over the two screens at the same length and frames ([TileActsTest] pins its halves). */
    private fun plan(e: Transitions.Effect, rev: Boolean, h: Int, timing: Transitions.Timing, batches: Int, lateBy: Int = -1) =
        if (e.tiles) TransitionRehearsal.tilePlan(e, rev, h, 450, 10, oldScreen(), newScreen(), batches, lateBy)
        else TransitionRehearsal.Plan(e, rev, h, timing, batches = batches, lateBy = lateBy).let {
            if (e.needs and DamageMsg.FEATURE_FALL != 0) it.copy(features = TransitionRehearsal.C5F_FEATURES) else it }

    /** "A window not ready holds the out half's last pose" (`MOTION.md` §7): the PLAY-AFTER two periods after the out
     *  half's end — every frame between shows the out half's last pose; then the in half lands the frame. */
    @Test
    fun aLateFrameHoldsTheOutPose_DP2() {
        val timing = Transitions.timing(450, 10)
        for (e in listOf(Transitions.Effect.FALL, Transitions.Effect.WARP, Transitions.Effect.FADE)) {
            val r = TransitionRehearsal.play(TransitionRehearsal.Plan(e, false, 352, timing, batches = 1, lateBy = 2), oldScreen(), newScreen())
            assertTrue(r.failures.isEmpty(), "${e.label}: ${r.failures}")
            val last = r.frames.last { it.label == "out ${timing.steps}" }
            val held = r.frames.dropWhile { it !== last }.drop(1).takeWhile { it.label != "late PLAY-AFTER" }
            assertTrue(held.isNotEmpty(), "${e.label}: frames between the out half's end and the late PLAY-AFTER: ${r.frames.map { it.label }}")
            for (f in held) assertTrue(f.l.contentEquals(last.l) && f.r.contentEquals(last.r), "${e.label}: ${f.label} at tick ${f.tick} moved off the out pose")
        }
    }

    // ------------------------------------------------------------------------------------- the model's paint
    private fun program(p: MotionProgram, slot: Transitions.Built? = null): Pair<MotionSim, MotionSim.Instance> {
        val cache = ByteArray(256 * 1024)
        slot?.let { it.blob.copyInto(cache, it.at4 * 4) }          // stage A1: the slot's own records beside the programs (CRT's dot)
        TransitionRehearsal.fontBytes.copyInto(cache, 0)          // C3 DM-T: what Encode's and Matrix's glyphs are drawn from
        wm.damage.core.motion.Emblem.block.copyInto(cache, EMBLEM_AT4 * 4)   // what the Batman and Squeeze-pop draw
        for ((o4, b) in p.records) b.copyInto(cache, o4 * 4)
        // a §12 program (FLOW, BURN, SHRINK's carry or profile, PIECES model 3) on the model of a build with bits 14 to 17;
        // every other on C3's
        val v12 = p.tracks.any { t -> t.segments.any { it.verb == Motion.FLOW || it.verb == Motion.BURN || (it.verb == Motion.SHRINK && it.opt != 0) ||
            (it.verb == Motion.PIECES && it.aux1 and 3 == Motion.FALL) } }
        val m = MotionSim(scaled = { true }, effects = { true }, flow = { v12 }, squeeze = { v12 }, burn = { v12 }, fall = { v12 })
        val prog = m.validate(cache, p.at, IntArray(4), MotionSim.Op.PLAY, armed = true) as? MotionSim.Prog
            ?: error("the model refuses the program the DSL built")
        return m to MotionSim.Instance(2, 0x1234, Motion.PERIOD_30HZ, p.at, prog, null, arrayOfNulls(prog.tracks.size))
    }

    /** Step [k] of [p] on one lens: an out program painted in place over [base] from base step [b]; an in program over
     *  anything (it paints its whole area) with [shadow] as `new`. */
    private fun step(p: MotionProgram, k: Int, base: ByteArray, shadow: ByteArray, left: Boolean, b: Int = 0, slot: Transitions.Built? = null): ByteArray {
        val (m, o) = program(p, slot)
        val buf = base.copyOf()
        m.paint(o, k, buf, stride, left, shadow, b)
        return buf
    }

    private fun lvl(buf: ByteArray, x: Int, y: Int): Int = (buf[y * stride + (x shr 1)].toInt() and 0xFF).let { if (x and 1 == 0) it shr 4 else it and 0xF }

    /** What the picture does at a step: its ink's bounding box in [area] (null: no ink) and its brightest level. */
    private data class Pose(val box: Rect?, val top: Int)
    private fun pose(buf: ByteArray, area: Rect): Pose {
        var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = -1; var y1 = -1; var top = 0
        for (y in area.y until area.bottom) for (x in area.x until area.right) {
            val v = lvl(buf, x, y)
            if (v != 0) { x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y); top = maxOf(top, v) }
        }
        return Pose(if (x1 < 0) null else Rect(x0, y0, x1 - x0 + 1, y1 - y0 + 1), top)
    }

    /**
     * "Close/Back: each Select effect in reverse" (`MOTION.md` §7): on the model, Back's out half at step n − j over a
     * picture does what Select's in half does to that picture at step j, and Back's in half at step j what Select's out
     * half does at step n − j — the ink's bounding box per lens (within the two renderers' sampling: a nested shrink keeps
     * other rows than a scaled draw, so 2 px on Warp and Flip, 1 elsewhere) and its brightest level (within 1: a composed
     * dim floors at each step, a level ramp once). Glitch's slices tear by other hashes on the way back (Select's in half
     * re-deals them every step, which an in-place half cannot), so for it the level and the rows; Explode's pieces fly the
     * same lines both ways. The same holds for leaving the silent clock against entering it, Build's staggered arrival
     * aside (an in-place half has no stagger: its end points are compared).
     */
    @Test
    fun eachBackIsItsSelectReversedInTime_DP2() {
        val timing = Transitions.timing(450, 10)
        val n = timing.steps
        val area = Rect(0, 0, Geometry.PANEL_W, 352)
        val lit = Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { it.fillRect(area, 15 * 17) }
        val pic = Pack.rect(lit, Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H))
        val black = ByteArray(pic.size)
        val pairs = (Transitions.effectsOf(Transitions.Tier.SELECT).map { Transitions.Tier.SELECT to it } + Transitions.effectsOf(Transitions.Tier.LOCK).map { Transitions.Tier.LOCK to it })
            .filter { !it.second.glyphs }                 // C3 DM-T: Encode's and Matrix's reversal has its own row
            .filter { it.second != Transitions.Effect.CRT }   // stage A1: CRT plays its own pair both ways (the dot is not a reversal)
            .filter { !it.second.sharesFrames }               // §12.11, §13.12: no reversal in time (pinned below and in TileActsTest)
        val failures = ArrayList<String>()
        for ((tier, e) in pairs) {
            val fwd = buildT(e, false, area, timing, 1024, 2048)
            val rev = buildT(e, true, area, timing, 1024, 2048)
            val tol = when (e) { Transitions.Effect.WARP, Transitions.Effect.FLIP, Transitions.Effect.BATMAN -> 2; else -> 1 }
            val js = if (e == Transitions.Effect.BUILD) listOf(0, n) else (0..n).toList()
            for (left in listOf(true, false)) for (j in js) {
                // Back's out half at n − j against Select's in half at j (both over the lit picture)
                val a = pose(if (n - j == 0) pic else step(rev.out, n - j, pic, black, left), area)
                val b = pose(step(fwd.inn, j, black, pic, left), area)
                failures += compare("${tier.word} ${e.label}: Back out @${n - j} vs Select in @$j (${if (left) "L" else "R"})", a, b, tol, e)
                // Back's in half at j against Select's out half at n − j
                val c = pose(step(rev.inn, j, black, pic, left), area)
                val d = pose(if (n - j == 0) pic else step(fwd.out, n - j, pic, black, left), area)
                failures += compare("${tier.word} ${e.label}: Back in @$j vs Select out @${n - j} (${if (left) "L" else "R"})", c, d, tol, e)
            }
        }
        assertTrue(failures.isEmpty(), failures.take(40).joinToString("\n") + if (failures.size > 40) "\n… ${failures.size} in all" else "")
    }

    private fun compare(what: String, a: Pose, b: Pose, tol: Int, e: Transitions.Effect): List<String> {
        val out = ArrayList<String>()
        if (kotlin.math.abs(a.top - b.top) > 1) out += "$what: brightest level ${a.top} vs ${b.top}"
        if (a.top <= 1 || b.top <= 1) return out                    // all but dark: its box says nothing
        val (x, y) = a.box to b.box
        if (x == null || y == null) { if (x != y) out += "$what: ink ${x} vs ${y}"; return out }
        val rowsOnly = e == Transitions.Effect.GLITCH
        fun near(p: Int, q: Int) = kotlin.math.abs(p - q) <= tol
        if (!near(x.y, y.y) || !near(x.bottom, y.bottom) || (!rowsOnly && (!near(x.x, y.x) || !near(x.right, y.right))))
            out += "$what: ink $x vs $y"
        return out
    }

    /**
     * §7.2's fold invariant on every out program (Select's, Back's, Lock's both ways): drawn at every step
     * (each from the step before as its base) and drawn at every second step and the last (each from the step it drew
     * before), the panel is the same at every step both drew and at the end — both lenses, over a busy picture.
     */
    @Test
    fun theFoldInvariantHoldsOnEveryOutProgram_DP2() {
        val timing = Transitions.timing(450, 12)
        val n = timing.steps
        val area = Rect(0, 0, Geometry.PANEL_W, 416)
        val pic = Pack.rect(oldScreen(), Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H))
        // C3 DM-T: Encode's and Matrix's out halves too, over the rehearsal's font (the model draws their glyphs from it)
        val outs = pathPlays.map { (t, e, rev) -> "${t.word} ${e.label}${if (rev) " reversed" else ""}" to buildT(e, rev, area, timing, 1024, 2048).out } +
            plays.filter { it.second.glyphs }.map { (t, e, rev) -> "${t.word} ${e.label}${if (rev) " reversed" else ""}" to glyphBuilt(e, rev, area.h, timing).out }
        for ((name, p) in outs) for (left in listOf(true, false)) {
            val t = p.T
            val every = HashMap<Int, ByteArray>()
            var buf = pic.copyOf()
            for (k in 1..t) { buf = step(p, k, buf, pic, left, b = k - 1); every[k] = buf }
            // C3 MX2 R1 (decisions BU): Matrix's out half bends §7.11's rule at its step T and only there — its drops' rain is
            // past the bottom and paints nothing, so a fold of step T − 1 shows T − 2's shorter trails; its own pin
            // (`matrixsDropsComeInOverTheOldScreenAndTheInHalfCarriesThemOn_R1`) holds it to that one step. Here: every
            // step but T, and step T painting nothing over T − 1.
            val bent = name.contains("Matrix")
            var b2 = pic.copyOf(); var last = 0
            val skips = (1..t).filter { (it % 2 == 0 || it == t) && !(bent && it == t) }
            for (k in skips) {
                b2 = step(p, k, b2, pic, left, b = last); last = k
                assertTrue(b2.contentEquals(every[k]!!), "$name (${if (left) "L" else "R"}): step $k drawn from step ${skips.getOrNull(skips.indexOf(k) - 1) ?: 0} differs from every step drawn")
            }
            if (bent) assertTrue(every[t]!!.contentEquals(every[t - 1]!!), "$name (${if (left) "L" else "R"}): step T paints something over step T − 1")
            else {
                val once = step(p, t, pic, pic, left, b = 0)
                assertTrue(once.contentEquals(every[t]!!), "$name (${if (left) "L" else "R"}): step T drawn at once differs from every step drawn")
            }
        }
        assertEquals(n, buildT(Transitions.Effect.FALL, false, area, timing, 1024, 2048).out.T)
    }

    /**
     * §7.12: each effect's two programs at the four heights — their C (u) and the larger, which a PLAY-AFTER waiting on
     * its out half is judged by — against the cap. Every one keeps at least 20 % of it (the contract's own margin for
     * the designed programs). The table is printed for the report.
     */
    @Test
    fun theStepBudgetsHeadroomPerEffectAtTheFourHeights_DP2() {
        val timing = Transitions.timing(450, 10)
        val rows = StringBuilder("effect, direction | 288 | 352 | 416 | 480 (C out / in, M u) | headroom, worst\n")
        for ((tier, e, rev) in pathPlays) {
            var worst = 0L
            val cells = listOf(288, 352, 416, 480).map { h ->
                val b = buildT(e, rev, Rect(0, 0, Geometry.PANEL_W, h), timing, 1024, 2048)
                val chain = Motion.stepSum(listOf(Motion.Drawing(b.outCost), Motion.Drawing(b.inCost, waitsOn = 0)))
                assertEquals(maxOf(b.outCost, b.inCost), chain, "the in half waits on the out half: the larger")
                worst = maxOf(worst, chain)
                "%.2f / %.2f".format(b.outCost / 1e6, b.inCost / 1e6)
            }
            val head = 100.0 * (Motion.BUDGET_CAP - worst) / Motion.BUDGET_CAP
            rows.append("${tier.word} ${e.label}${if (rev) " reversed" else ""} | ${cells.joinToString(" | ")} | %.0f %%\n".format(head))
            assertTrue(worst <= Motion.BUDGET_CAP * 8 / 10, "${e.label}: ${worst} u keeps less than 20 % of the cap")
        }
        println("DP2 budget table:\n$rows")
    }

    /** The records fit one slot for every play at every height and frame count, and the tier timings are as ruled:
     *  450 ms at 10 frames is 5 steps a half at 46 ticks (45 ms). */
    @Test
    fun theRecordsFitTheirSlotAndTheTimingsAreAsRuled_DP2() {
        assertEquals(Transitions.Timing(5, 46), Transitions.timing(450, 10))
        assertEquals(5, Transitions.timing(450, 0).steps, "Auto at 450 ms: 10 frames")
        for (f in listOf(0, 4, 6, 8, 10, 12, 16)) for (len in listOf(225, 300, 450, 600, 800)) for ((_, e, rev) in pathPlays) for (h in listOf(288, 480)) {
            val b = buildT(e, rev, Rect(0, 0, Geometry.PANEL_W, h), Transitions.timing(len, f), 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT)
            assertTrue(b.blob.size <= wm.damage.core.wire.CfwModes.TRANSITION_SLOT)
        }
    }

    /**
     * X2P2 item 6 (the one-step freeze removed): no shipped effect needs it — at every height, every length of the tier
     * rows' ladder and every frame count they offer (Auto included), and both values the Depth effect's offset takes
     * (the content's Depth 0..8 and 12..16), every play's two programs are taken offline exactly as the shell asks for
     * them: built into one record slot, the out half's PLAY and the in half's PLAY-AFTER judged by the step budget with
     * the out half still drawing. So no setting leaves an in half without its out half. Printed for the lead (item 7):
     * what each length and frame count really plays at — since stage A1Y the frames give where the setting's would need
     * a period outside 16..128 ticks, so each plays its length within a tick a step.
     */
    @Test
    fun everyPlaysTwoHalvesAreTakenAtEveryHeightLengthAndFrameCount_X2P2() {
        val refused = ArrayList<String>()
        var checked = 0
        for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) for (f in wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS) {
            for ((tier, e, rev) in pathPlays) for (h in listOf(288, 352, 416, 480)) for (depth in listOf(0, 16)) {
                // C3 X1MX2 item 3: the timing the shell asks for (Warp's and Flip's fitted to their measured step)
                val timing = Transitions.timingFor(e, len, f, Rect(0, 0, Geometry.PANEL_W, h))
                val what = "${tier.word} ${e.label}${if (rev) " reversed" else ""} at $h, $len ms, ${if (f == 0) "Auto" else "$f"} frames, depth $depth"
                try {
                    val b = buildT(e, rev, Rect(0, 0, Geometry.PANEL_W, h), timing, 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, depth, seed = len * 31 + f)
                    Motion.play(b.out, 2, timing.period, 0xC000, 0, IntArray(4))
                    Motion.playAfter(b.inn, 3, timing.period, 0xD000, 2, IntArray(4), listOf(Motion.Drawing(b.out.cost())), 0)
                    checked++
                } catch (x: wm.damage.core.geom.LintError) { refused += "$what: ${x.message}" }
            }
        }
        assertTrue(refused.isEmpty(), "${refused.size} refused:\n" + refused.take(20).joinToString("\n"))
        assertEquals(5 * 10 * pathPlays.size * 4 * 2, checked)
        val table = StringBuilder("length \\ frames | " + wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS.joinToString(" | ") { if (it == 0) "Auto" else "$it" } +
            "   (each cell: what a transition plays, 2 × T × P, in ms — T steps a half at P ticks)\n")
        for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) {
            table.append("$len ms | ")
            table.append(wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS.joinToString(" | ") { f ->
                val t = Transitions.timing(len, f); "${t.wholeMs} (${t.steps} × ${t.period})" })
            table.append("\n")
        }
        println("X2P2 item 7, what each length and frame count plays (the same at every height):\n$table")
        assertEquals(796L, Transitions.timing(800, 4).wholeMs, "the review's example: 800 ms at 4 frames plays 796 ms since A1Y (4 × 102 a half: the frames gave), 500 before")
    }

    /**
     * C3 X1MX2 item 3 (decisions BV): Warp's and Flip's step fit follows the glass. At 352 — where his session measured
     * them (Warp's out half 58.8 ms a step, Flip's 60.3 ms) — every tier length and frame setting gives a period of at
     * least the measured step plus 10 %. For every effect on the fit (Warp, Flip, Matrix at every setting, Encode at pages
     * of 200 to 1,600 cells): never more steps than the setting's; the frames give only to a longer period — where the fit
     * is not above the setting's period the setting's timing plays. C3 X2MX2 item 1 (decisions CJ (2), extended by the
     * lead to every effect): the length holds — where the frames gave, the period is at least the fit and fills the half
     * to within one tick a step (T·P ≤ length·1.024 / 2 < T·(P + 1)), at every height; but at the period's limit, 128
     * ticks, where the half plays T × 128, short of its length (Warp and Flip at 300 ms at 416 and 480: 1 × 128, 250 ms
     * of 300), and where one step a half at the fit already passes the length (it keeps the fit). Every other path effect
     * keeps [Transitions.timing]. Printed for the report: Warp's and Flip's every length and frame setting at the four
     * heights, the setting's timing → the effect's, and what both halves play in ms (the heights other than 352 modeled
     * from the fit's form).
     */
    @Test
    fun warpAndFlipFitTheirMeasuredStep_X1MX2() {
        val heights = listOf(288, 352, 416, 480)
        val last = wm.damage.core.wire.CfwModes.MOTION_PERIODS.last
        /** The rule for [e] at one setting, height and page, its step fit's own period [fit] (the fit's form); the timing. */
        fun rule(e: Transitions.Effect, len: Int, f: Int, h: Int, cells: Int, fit: Int): Transitions.Timing {
            val base = Transitions.timing(len, f)
            val t = Transitions.timingFor(e, len, f, Rect(0, 0, Geometry.PANEL_W, h), cells)
            val at = "${e.label} at $h, $len ms / $f${if (cells > 0) ", $cells cells" else ""}: ${t.steps} × ${t.period} against the setting's ${base.steps} × ${base.period}"
            if (f == 0 && e in Transitions.OWN_FIT_UNDER_AUTO) {
                // build C4 K3b (D46 item 7): under `Auto` the effect plays its own fit — as many frames as the length holds
                // at the fit's period, not the setting's 16-frame cap (the length holds, frames give, as below)
                val held = (Math.floor(len * 1.024 / fit).toInt().coerceAtMost(2 * Motion.MAX_STEPS) / 2 * 2).coerceAtLeast(2)
                assertEquals(Transitions.Timing(held / 2, maxOf(fit, Math.floor(len * 1.024 / held).toInt()).coerceAtMost(last)), t,
                    "$at — Auto plays the fit's frames")
                return t
            }
            assertTrue(t.steps <= base.steps, "$at — more steps than the setting's")
            assertTrue(t.period in wm.damage.core.wire.CfwModes.MOTION_PERIODS, "$at — a period the PLAY refuses")
            val half = len * 1.024 / 2
            when {
                fit <= base.period -> assertEquals(base, t, "$at — the fit $fit is not above the setting's period: the setting's frames play")
                fit > half -> assertEquals(Transitions.Timing(1, fit), t, "$at — one step a half at the fit $fit already passes the length: it keeps the fit")
                else -> {
                    assertTrue(t.period >= fit, "$at — the period under the fit $fit")
                    if (t.period == last) assertTrue(t.steps * t.period <= half && ((t.steps + 1) * fit > half || t.steps == base.steps),
                        "$at — at the limit, the most steps of at least the fit inside the length (${"%.1f".format(half)} ticks)")
                    else assertTrue(t.steps * t.period <= half && half < t.steps * (t.period + 1.0),
                        "$at — the frames gave, so the half fills its length to within one tick a step (${"%.1f".format(half)} ticks)")
                }
            }
            return t
        }
        /** ⌈⌈ms·1.024⌉·1.10⌉ in 16..128 — `timingFor`'s form of the period from a step in ms. */
        fun periodOf(ms: Double) = Math.ceil(Math.ceil(ms * 1.024) * 1.10).toInt().coerceIn(wm.damage.core.wire.CfwModes.MOTION_PERIODS)
        val table = StringBuilder()
        for ((e, ms) in listOf(Transitions.Effect.WARP to Transitions.WARP_STEP_MS_352, Transitions.Effect.FLIP to Transitions.FLIP_STEP_MS_352)) {
            table.append("${e.label} (measured ${ms} ms a step at 352): length / frames | ${heights.joinToString(" | ")}   (T steps a half × P ticks: the setting's → the effect's = both halves in ms)\n")
            for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) for (f in wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS) {
                val base = Transitions.timing(len, f)
                val cells = heights.map { h ->
                    // the step fit's own period at this height (the fit's form: 0.5 ms + the measured rate per pixel)
                    val t = rule(e, len, f, h, 0, periodOf(0.5 + (ms - 0.5) * (Geometry.PANEL_W.toDouble() * h) / (640.0 * 352)))
                    if (h == 352) assertTrue(t.period * 1000.0 / 1024 >= ms * 1.10, "${e.label} at $len ms / $f: P ${t.period} under ${ms} ms + 10 %")
                    "${if (t == base) "" else "${base.steps}×${base.period} → "}${t.steps}×${t.period} = ${t.wholeMs} ms"
                }
                table.append("$len / ${if (f == 0) "Auto" else "$f"} | ${cells.joinToString(" | ")}\n")
            }
        }
        // the lead's extension: Matrix at every setting, Encode at pages of typical to very dense cell counts
        for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) for (f in wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS) for (h in heights) {
            val px = Geometry.PANEL_W.toDouble() * h
            rule(Transitions.Effect.MATRIX, len, f, h, 0, periodOf(0.5 + 0.036e-3 * px + 0.065 * Transitions.rainCols(Rect(0, 0, Geometry.PANEL_W, h)) * Transitions.RAIN_TRAIL))
            for (cells in listOf(200, 600, 810, 1200, 1500, 1600)) rule(Transitions.Effect.ENCODE, len, f, h, cells, periodOf(0.5 + 0.036e-3 * px + 0.058 * cells))
        }
        // shown: a dense Encode page at his Select at 480 (810 cells, fit 66 ticks) played 3 × 66 = 386 ms of 450; it fills it
        assertEquals(Transitions.Timing(3, 76), Transitions.timingFor(Transitions.Effect.ENCODE, 450, 10, Rect(0, 0, Geometry.PANEL_W, 480), 810),
            "a dense Encode page at his Select fills the length")
        // the limit: 1,500 cells at 480 (fit 112) take 3 steps at 800 ms / 8 — 136 ticks would fill the half, it plays 3 × 128;
        // 1,600 cells (fit 118) at 225 ms: one step a half already past the 115 ticks it holds — the period stays the fit's
        assertEquals(Transitions.Timing(3, 128), Transitions.timingFor(Transitions.Effect.ENCODE, 800, 8, Rect(0, 0, Geometry.PANEL_W, 480), 1500))
        assertEquals(Transitions.Timing(1, 118), Transitions.timingFor(Transitions.Effect.ENCODE, 225, 0, Rect(0, 0, Geometry.PANEL_W, 480), 1600))
        // (stage A1: the Batman and CRT under Auto have their own row, `theBatmanAndCrtPlayTheirOwnFitUnderAuto_A1`)
        for ((_, e, _) in pathPlays.filter { it.second !in setOf(Transitions.Effect.WARP, Transitions.Effect.FLIP, Transitions.Effect.BATMAN, Transitions.Effect.CRT) && !it.second.forwardOnly }.distinctBy { it.second })
            for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) for (f in wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS) for (h in heights) {
                val t = Transitions.timingFor(e, len, f, Rect(0, 0, Geometry.PANEL_W, h))
                val base = Transitions.timing(len, f)
                if (f == 0 && e in Transitions.OWN_FIT_UNDER_AUTO) {
                    // C4 K3b (D46 item 7): under Auto the seven are not held at 16 frames — never fewer steps than the cap
                    // gives, and the length still holds (each period rounded to whole ticks: under a ms a step, both halves)
                    assertTrue(t.steps >= base.steps, "${e.label} at $len ms, Auto: ${t.steps} steps under the cap's ${base.steps}")
                    assertTrue(Math.abs(t.wholeMs.toDouble() - len) <= t.steps, "${e.label} at $len ms, Auto: ${t.steps}×${t.period} plays ${t.wholeMs} ms")
                } else assertEquals(base, t, "${e.label} keeps its timing")
            }
        println("X1MX2 item 3 and X2MX2 item 1, Warp's and Flip's timings (352 measured, the other heights modeled):\n$table")
    }

    /** DP2 item 3: the tier rows follow the scroll rows in `Animations` only where stage 5 is in force; Select 450 ms / 10
     *  frames with Depth checked by default (Back the same, Lock Fade); a checkbox toggles one effect; an older record
     *  reads the defaults and an unknown effect id is dropped. */
    @Test
    fun theTierRowsShowOnlyAtStage5WithTheRuledDefaults_DP2() {
        var st = wm.damage.core.shell.ShellSettings()
        fun w(effects: Boolean) = wm.damage.core.shell.SettingsWindow(FakeText(), { st }, { st = it }, bindBuild = { true },
            motionHint = { "10 × 45 ms" }, effectsInForce = { effects })
        // K1-1's Scroll tier rows (`private/build083/K1-1-built.md`: `Scroll effect`, `Scroll length`, `Scroll frames`) and
        // K1-4a's notice box rows (the Popups tier) on a bit-10 build; at stage 5 the transition tiers go between them —
        // `MOTION.md` §7's order: Scroll, Select, Close / Back, Lock Screen, Popups (decisions BW (3)). C3 AS: the page is
        // one row per tier and each tier's rows are its sub menu
        // and `Trails` (`FIRMWARE.md` §14.9), the tier's last row
        val scrollRows = listOf("Scroll effect", "Scroll length", "Scroll frames", "Trails")
        val popupRows = listOf("Popup length", "Popup frames", "Popup · Unfurl", "Popup · Fade", "Popup · Slide")
        assertEquals(listOf("Scroll", "Popups"), w(false).rowsForTest("Animations").map { it.first }, "no stage 5: the scroll and notice tiers only")
        assertEquals(listOf("Scroll", "Select", "Close / Back", "Lock Screen", "Popups", "Switcher"), w(true).rowsForTest("Animations").map { it.first },
            "at stage 5 the tiers, then the main page's own row (C3 DW-1b-2)")
        assertEquals(scrollRows, w(true).rowsForTest("Animations", "Scroll").map { it.first }, "the Scroll tier's rows")
        assertEquals(popupRows, w(true).rowsForTest("Animations", "Popups").map { it.first }, "the Popups tier's rows")
        fun tiers() = listOf("Select", "Close / Back", "Lock Screen").flatMap { w(true).rowsForTest("Animations", it) }
        val rows = w(true).rowsForTest("Animations", "Scroll") + tiers()
        val names = tiers().map { it.first }
        // C3 DM-T: Encode and Matrix in `MOTION.md` §7's order (Select: … Glitch, Encode, Matrix, Explode; Lock: Fade,
        // Build, Matrix, Encode, Glitch, Explode)
        // C3 X2T item 7: the tiers as his plan names them — "Close / Back", "Lock Screen". Stage A1: The Batman and CRT
        // at the end of each tier's list
        assertEquals(listOf("Select length", "Select frames", "Select · Depth", "Select · Warp", "Select · Flip", "Select · Fall", "Select · Glitch", "Select · Encode", "Select · Matrix", "Select · Explode",
            "Select · The Batman", "Select · CRT",
            "Close / Back length", "Close / Back frames", "Close / Back · Depth", "Close / Back · Warp", "Close / Back · Flip", "Close / Back · Fall", "Close / Back · Glitch", "Close / Back · Encode", "Close / Back · Matrix", "Close / Back · Explode",
            "Close / Back · The Batman", "Close / Back · CRT",
            "Lock Screen length", "Lock Screen frames", "Lock Screen · Fade", "Lock Screen · Build", "Lock Screen · Matrix", "Lock Screen · Encode", "Lock Screen · Glitch", "Lock Screen · Explode",
            "Lock Screen · The Batman", "Lock Screen · CRT"), names)
        val v = rows.toMap()
        // every tier row says "(default)" at its default, as Scroll's rows do (X2T item 7), the scroll rows included
        assertEquals("450 ms (default)", v["Select length"]); assertEquals("10 (5 × 45 ms a half) (default)", v["Select frames"])
        assertEquals("auto (10 × 45 ms) (default)", v["Scroll frames"])
        // C4 K3F (reader a's finding 6): under Auto each effect plays its own fit, so the line names no figure
        val auto = st
        st = st.withTier(Transitions.Tier.SELECT, frames = 0)
        assertEquals("auto (each effect's own fit)", tiers().toMap()["Select frames"])
        st = auto
        assertEquals("on (default)", v["Select · Depth"]); assertEquals("off (default)", v["Select · Warp"])
        assertEquals("on (default)", v["Close / Back · Depth"]); assertEquals("on (default)", v["Lock Screen · Fade"]); assertEquals("off (default)", v["Lock Screen · Encode"])
        st = st.withTier(Transitions.Tier.SELECT, effects = wm.damage.core.shell.ShellSettings.tierEffects(Transitions.Tier.SELECT, st.selectEffects + "warp"))
        assertEquals(listOf("depth", "warp"), st.selectEffects)
        assertEquals("on", tiers().toMap()["Select · Warp"], "a checkbox off its default says no default")
        assertEquals("on (default)", tiers().toMap()["Select · Depth"])
        st = st.withTier(Transitions.Tier.SELECT, effects = listOf("warp"))
        assertEquals("off", tiers().toMap()["Select · Depth"])
        // stage A1Y (decisions D74 item 1): the length always plays — the frames give where the setting's would need a period
        // outside 16..128 ticks — so the Length row says the length alone at every frame count (decisions AG (4)'s "plays N
        // ms" can no longer show), and the Frames row what plays: 600 ms at 4 frames is 3 steps a half, 225 at 16 is 7
        for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) for (f in wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS) {
            st = st.withTier(Transitions.Tier.BACK, length = len, frames = f)
            assertEquals("$len ms" + if (len == 450) " (default)" else "", tiers().toMap()["Close / Back length"], "length $len at $f frames")
        }
        for ((lf, want) in listOf((600 to 4) to "4 (3 × 100 ms a half)", (800 to 6) to "6 (4 × 100 ms a half)", (225 to 16) to "16 (7 × 16 ms a half)",
                (300 to 28) to "28 (9 × 17 ms a half)", (450 to 10) to "10 (5 × 45 ms a half) (default)")) {
            st = st.withTier(Transitions.Tier.BACK, length = lf.first, frames = lf.second)
            assertEquals(want, tiers().toMap()["Close / Back frames"], "frames ${lf.second} at ${lf.first} ms")
        }
        st = st.withTier(Transitions.Tier.BACK, length = 450, frames = 10)
        fun stored(vararg ids: String) = wm.damage.core.shell.ShellSettings.fromJson(kotlinx.serialization.json.buildJsonObject {
            put("lockEffects", kotlinx.serialization.json.JsonArray(ids.map { kotlinx.serialization.json.JsonPrimitive(it) })) })
        val old = stored("matrix", "build")
        assertEquals(Triple(450, 10, listOf("depth")), Triple(old.selectLength, old.selectFrames, old.selectEffects))
        assertEquals(listOf("build", "matrix"), old.lockEffects, "C3 DM-T: Matrix is drawn now; the tier's order")
        assertEquals(listOf("build"), stored("sparkle", "build").lockEffects, "an id this build does not draw is dropped")
        assertEquals(listOf("fade"), stored("sparkle").lockEffects, "a stored value naming nothing this build draws reads the defaults")
        assertEquals(emptyList(), stored().lockEffects, "an empty one stays None")
    }

    // ------------------------------------------------------------------------------------- C3 DM-T: Encode and Matrix
    /** Encode or Matrix over the rehearsal's font and lines of text, the records from off4 4096 (above the font). */
    private fun glyphBuilt(e: Transitions.Effect, rev: Boolean, h: Int, timing: Transitions.Timing): Transitions.Built {
        val (g, _, _) = TransitionRehearsal.glyphInputs(h, oldScreen(), newScreen())
        return buildT(e, rev, Rect(0, 0, Geometry.PANEL_W, h), timing, 4096, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, glyphs = g)
    }

    /**
     * Back is Select reversed (the DM spec §5.1): Matrix's rain falls one way (S1), so its reversed pair is its own — the
     * same records byte for byte; Encode's reversed out half keeps the leaving picture whole (the dim's level held at 15)
     * while its letters go, and its reversed in half brings the shadow up from black (DRAW `new`, level 0 → 15) while the
     * arriving letters come — Select's halves run backwards.
     */
    @Test
    fun encodeAndMatrixBackIsSelectReversed_DMT() {
        val timing = Transitions.timing(450, 10)
        for (h in listOf(288, 352, 416, 480)) {
            val m = glyphBuilt(Transitions.Effect.MATRIX, false, h, timing); val mr = glyphBuilt(Transitions.Effect.MATRIX, true, h, timing)
            assertTrue(m.blob.contentEquals(mr.blob), "Matrix at $h: Back's records are Select's")
            val e = glyphBuilt(Transitions.Effect.ENCODE, false, h, timing); val er = glyphBuilt(Transitions.Effect.ENCODE, true, h, timing)
            val dim = e.out.tracks[0].segments[0]; val held = er.out.tracks[0].segments[0]
            assertEquals(Motion.PIECES to (15 to 0), dim.verb to (dim.lvl0 to dim.lvl1), "Encode at $h: Select's out half dims")
            assertEquals(Motion.PIECES to (15 to 15), held.verb to (held.lvl0 to held.lvl1), "Encode at $h: Back's out half keeps the picture")
            assertTrue(e.inn.tracks[0].backdrop is Motion.Backdrop.New && e.inn.tracks[0].segments[0].verb == Motion.WAIT, "Encode at $h: Select's in half is the shadow")
            val up = er.inn.tracks[0].segments[0]
            assertTrue(er.inn.tracks[0].backdrop is Motion.Backdrop.Level && up.verb == Motion.DRAW && up.lvl0 == 0 && up.lvl1 == 15, "Encode at $h: Back's in half from black")
            // the cells are the same lists both ways: the leaving screen's in the out half, the arriving screen's in the in half
            assertTrue(e.outLists!!.bytes.contentEquals(er.outLists!!.bytes) && e.inLists!!.bytes.contentEquals(er.inLists!!.bytes), "Encode at $h: the same lists")
            // the in lists lie above the out lists, inside the stage reserve
            assertTrue(e.inLists!!.at4 >= e.outLists!!.at4 + e.outLists!!.bytes.size / 4, "Encode at $h: the in lists above the out lists")
        }
    }

    /**
     * The DM spec §3's table, on the DSL (I: glyphs of 12 × 20 with an RLE of the face's own, the cells as §7.12 designs them —
     * typical 160 / 200 / 240 / 280, dense a Reader page of 24-px lines of 45 glyphs): each half's C at the four heights
     * stays within 80 % of the cap, the glyph walk inside decisions AF's bound, and "the length holds, frames give": at
     * 450 ms / 10 frames a dense page at 480 plays 6 frames. Printed for the report.
     */
    @Test
    fun encodeAndMatrixBudgetsAndTimingsAtTheFourHeights_DMT() {
        val glyphs = (('A'..'Z') + ('a'..'z') + ('0'..'9')).associateWith { ch ->
            wm.damage.core.wire.TextureCache.Image(12, 20, ByteArray(240) { i -> (((i * 7 + ch.code) % 5) * 3 + (i / 12) % 2).toByte() })
        }
        val tofu = wm.damage.core.wire.TextureCache.Image(6, 20, ByteArray(120) { 5 })
        val builder = wm.damage.core.wire.TextureCache.Builder(v2 = true, capacity = 160 * 1024)
        val font = builder.addFont(glyphs, tofu)
        val entry = wm.damage.core.comp.GlyphAtlas.Entry(font, Array(224) { glyphs[(32 + it).toChar()] ?: tofu }, 20, glyphs, tofu,
            builder.content().size, BooleanArray(224) { (32 + it).toChar() in glyphs }, builder.content().size)
        val spec = wm.damage.core.text.FontSpec(wm.damage.core.text.Face.READER, 20)
        val face = wm.damage.core.motion.CellLists.face(spec, entry)!!
        val lg = glyphs.values.maxOf { it.encode().size - 2 }
        val rows = StringBuilder("glyphs 12×20, RLE up to $lg B\nH | screen | cells (lists) | C out / in (M u, % of cap) | step (I) | P | frames at 450 ms / 10 | walk out / in\n")
        for ((h, typical) in listOf(288 to 160, 352 to 200, 416 to 240, 480 to 280)) {
            val area = Rect(0, 0, Geometry.PANEL_W, h)
            for ((name, cells) in listOf("typical" to typical, "dense" to ((h - 32) / 24) * 45)) {
                val runs = (0 until (cells + 44) / 45).map { i ->
                    val n = minOf(45, cells - 45 * i)
                    wm.damage.core.comp.TextDraw(Rect(8, 8 + 24 * i % (h - 28), 12 * n, 20), "Ab3".repeat(15).take(n), spec, 8, 8 + (24 * i) % (h - 28), 255)
                }
                val screen = wm.damage.core.motion.CellLists.screen(runs, { entry }, { { _, _ -> 0 } }, { 0 }, area)
                val g = Transitions.Glyphs(face, screen, screen, (256 * 1024 - 32 * 1024) / 4, 32 * 1024)
                val t = Transitions.timingFor(Transitions.Effect.ENCODE, 450, 10, area, g.cells)
                val b = buildT(Transitions.Effect.ENCODE, false, area, t, 4096, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, glyphs = g)
                assertTrue(b.withinShare, "Encode $name at $h: ${b.outCost} / ${b.inCost} u within 80 %")
                assertTrue(maxOf(b.out.walkBytes(), b.inn.walkBytes()) <= Motion.WALK_BYTES_MAX)
                val lists = (screen as wm.damage.core.motion.CellLists.Screen.Cells).lists.size
                rows.append("$h | Encode $name | ${g.cells} ($lists) | %.2f / %.2f (%.0f %%) | %.1f ms | ${t.period} | ${2 * t.steps} | ${b.out.walkBytes()} / ${b.inn.walkBytes()} B\n".format(
                    b.outCost / 1e6, b.inCost / 1e6, 100.0 * maxOf(b.outCost, b.inCost) / Motion.BUDGET_CAP,
                    0.5 + 0.036e-3 * area.w * area.h + 0.058 * g.cells))
                if (h == 480 && name == "dense") assertEquals(6, 2 * t.steps, "a dense page at 480: the length holds, frames give")
            }
            val mg = Transitions.Glyphs(rain = face)
            val mt = Transitions.timingFor(Transitions.Effect.MATRIX, 450, 10, area)
            val m = buildT(Transitions.Effect.MATRIX, false, area, mt, 4096, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, glyphs = mg)
            assertTrue(m.withinShare, "Matrix at $h: ${m.outCost} / ${m.inCost} u within 80 %")
            // C3 MX2: the rain's own grid (the face's cells) under the fit's count
            val grid = Transitions.rainGrid(area, face, 8)
            rows.append("$h | Matrix | ${grid.cols} × ${grid.trail} lit (the fit counts ${Transitions.rainCols(area)} × ${Transitions.RAIN_TRAIL}) | %.2f / %.2f (%.0f %%) | %.1f ms | ${mt.period} | ${2 * mt.steps} | ${m.out.walkBytes()} / ${m.inn.walkBytes()} B\n".format(
                m.outCost / 1e6, m.inCost / 1e6, 100.0 * maxOf(m.outCost, m.inCost) / Motion.BUDGET_CAP,
                0.5 + 0.036e-3 * area.w * area.h + 0.065 * Transitions.rainCols(area) * Transitions.RAIN_TRAIL))
        }
        println("DM-T budget table (modeled):\n$rows")
    }

    // ------------------------------------------------------------------------------- C3 MX2: Matrix as a wipe
    /** His step counts today (decisions BR): 5 and 8 steps a half, both at P 46. */
    private val mx2Timings = listOf(Transitions.timing(450, 10), Transitions.timing(720, 16))

    /** One walk of Matrix's two halves on the model, one lens: what [matrixWalk] saw — the out half's and the junction's
     *  failures apart from the in half's, the share of cells lit at each step of each half, the heads' span per in step. */
    private class Walk(val outFailures: List<String>, val inFailures: List<String>, val outShare: List<Double>, val inShare: List<Double>,
                       val headSpan: Map<Int, Int>, val rows: Int, val junction: String,
                       /** C3 X1MX2 item 1: the out half's drawn steps that show the picture of the step before (step 1: the
                        *  old picture — the tap shows nothing). */
                       val startFailures: List<String>)

    /** A rain segment of [prog] as the program holds it, on [left]'s lens: its record, seed, offset, area and ease values
     *  E[0..n], and §7.6's head formula on them (o_c = H2(seed, c) mod (spread + 1), head = −o_c + (((R + o_c + trail)·e)
     *  >> 12)). */
    private class RainSeg(prog: MotionProgram, left: Boolean) {
        val track = prog.tracks.single { t -> t.segments.any { it.verb == Motion.GLYPHS } }
        val seg = track.segments.single()
        val rain = seg.rain!!
        val x = if (left || !track.perLens) seg.xL else seg.xR
        val area = track.areaL
        val rows = (area.h + rain.ch - 1) / rain.ch
        val n = seg.steps
        val e = IntArray(n + 1) { k ->
            if (k == 0) 0 else when (val es = seg.ease) { is Motion.Ease.Table -> es.e[k - 1]; Motion.Ease.Linear -> (4096 * k) / n; else -> error("ease ${es.code}") }
        }
        fun head(c: Int, k: Int): Int {
            val o = wm.damage.core.sim.EffectsSim.umod(wm.damage.core.sim.EffectsSim.h2(seg.h0, c), rain.spread + 1)
            return -o + (((rows + o + rain.trail) * e[k]) shr 12)
        }
        fun box(c: Int, r: Int, clip: Rect): Rect? = Rect(area.x + x + c * rain.cw, area.y + r * rain.ch, rain.cw, rain.ch).intersect(clip)
    }

    /**
     * Matrix at height [h], [timing], Global depth [depth] over the rehearsal's face and text-bearing pictures, drawn on
     * [left]'s lens, every step from the one before. The out half (C3 MX2 R1, decisions BU): its drops are the in half's
     * rain — the same seed, grid, characters and offsets — with reveal 0; at every step before T no head passes its trail
     * and every pixel outside the lit cells' boxes is the old picture's (so no cell below a head changes); each of those
     * steps drawn over the picture two steps back (a fold of the one between) is the same picture — it repaints what the
     * step before painted; step T paints nothing (the one bent step of §7.11's rule). The junction: the in half's first
     * travel lies one of its own table steps past the out half's step T − 1, and no column's head goes back up. The in half:
     * at every step each column's cells below its head are the old picture's and those above its trail the new's; the last
     * step is the new picture (END); drawn at every second step it gives the same picture where both drew (the fold, §7.2);
     * both lenses' grids cover the area.
     */
    private fun matrixWalk(h: Int, timing: Transitions.Timing, depth: Int, left: Boolean, seed: Int = 0x5EED): Walk {
        val area = Rect(0, 0, Geometry.PANEL_W, h)
        val (g, o, nw) = TransitionRehearsal.glyphInputs(h, oldScreen(), newScreen())
        val full = Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H)
        val old = Pack.rect(o, full); val new = Pack.rect(nw, full)
        val b = buildT(Transitions.Effect.MATRIX, false, area, timing, 4096, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, depth,
            seed = seed, glyphs = g)
        val at = "$h/${timing.steps}/d$depth ${if (left) "L" else "R"}" + if (seed != 0x5EED) " seed $seed" else ""
        val of = ArrayList<String>(); val inf = ArrayList<String>(); val sf = ArrayList<String>()
        val n = timing.steps
        val drops = RainSeg(b.out, left); val rain = RainSeg(b.inn, left)
        if (b.out.tracks.size != 2 || b.out.tracks[0].segments.single().verb != Motion.PIECES || drops.rain.reveal != 0 || drops.n != n)
            of += "$at: the out half is not the hold, then a reveal-0 rain of $n steps"
        if (drops.seg.h0 != rain.seg.h0 || drops.x != rain.x || drops.rows != rain.rows || listOf(drops.rain.cols, drops.rain.cw, drops.rain.ch, drops.rain.trail, drops.rain.spread, drops.rain.flicker) !=
            listOf(rain.rain.cols, rain.rain.cw, rain.rain.ch, rain.rain.trail, rain.rain.spread, rain.rain.flicker)) of += "$at: the out half's drops are not the in half's rain"
        val outShare = ArrayList<Double>(); val inShare = ArrayList<Double>(); val span = HashMap<Int, Int>()
        val outAt = HashMap<Int, ByteArray>().also { it[0] = old }
        var buf = old.copyOf()
        for (k in 1..n) {
            val prev = buf
            buf = step(b.out, k, buf, new, left, b = k - 1); outAt[k] = buf
            if (k == n) { if (!buf.contentEquals(prev)) of += "$at: out step $n paints something (its rain is past the bottom)"; break }
            if (buf.contentEquals(prev)) sf += "$at: out step $k is the picture of ${if (k == 1) "the old screen (the tap shows nothing)" else "step ${k - 1}"}"
            var lit = 0; var cells = 0
            columns@ for (c in 0 until drops.rain.cols) {
                val head = drops.head(c, k)
                if (head - drops.rain.trail >= 0) of += "$at: out step $k, column $c's head $head passes its trail ${drops.rain.trail}"
                for (r in 0 until drops.rows) {
                    val box = drops.box(c, r, area) ?: continue
                    cells++
                    if (r <= head) { lit++; continue }
                    for (yy in box.y until box.bottom) for (xx in box.x until box.right) if (lvl(buf, xx, yy) != lvl(old, xx, yy)) {
                        of += "$at: out step $k, column $c row $r below its head $head: pixel ($xx, $yy) is ${lvl(buf, xx, yy)}, not the old picture's ${lvl(old, xx, yy)}"
                        continue@columns
                    }
                }
            }
            outShare += lit.toDouble() / cells
            if (k >= 2 && !step(b.out, k, outAt[k - 2]!!, new, left, b = k - 2).contentEquals(buf)) of += "$at: out step $k drawn over step ${k - 2} differs from it drawn over step ${k - 1}"
        }
        val junction = "out T − 1 at ${drops.e[n - 1]}, in 1 at ${rain.e[1]}, the in half's step ${if (n >= 2) rain.e[2] - rain.e[1] else 0}"
        if (n >= 2) {
            val gap = rain.e[1] - drops.e[n - 1]
            if (gap <= 0 || kotlin.math.abs(gap - (rain.e[2] - rain.e[1])) > 1) of += "$at: the junction is not one in-half step: $junction"
            for (c in 0 until rain.rain.cols) if (rain.head(c, 1) < drops.head(c, n - 1)) of += "$at: column $c goes back up at the junction (${drops.head(c, n - 1)} → ${rain.head(c, 1)})"
        }
        if (rain.seg.verb != Motion.GLYPHS || rain.rain.reveal != 1 || b.inn.T != n || (rain.seg.ease as? Motion.Ease.Table)?.nonDecreasing == false)
            inf += "$at: the in half is not one reveal-1 rain of $n steps with a travel that never falls"
        val ta = rain.area
        if (ta.x + rain.x > area.x || ta.x + rain.x + rain.rain.cols * rain.rain.cw < area.right) inf += "$at: the grid from x ${rain.x} leaves part of the area uncovered"
        val inBase = buf
        val every = HashMap<Int, ByteArray>()
        for (k in 1..n) {
            buf = step(b.inn, k, buf, new, left, b = k - 1); every[k] = buf
            var lit = 0; var cells = 0; var lo = Int.MAX_VALUE; var hi = Int.MIN_VALUE
            columns@ for (c in 0 until rain.rain.cols) {
                val head = rain.head(c, k)
                if (rain.box(c, 0, area) == null) continue
                if (head >= 0 && head - rain.rain.trail < rain.rows - 1) { lo = minOf(lo, head); hi = maxOf(hi, head) }
                for (r in 0 until rain.rows) {
                    val box = rain.box(c, r, area) ?: continue
                    cells++
                    val want = when {
                        r > head -> old
                        r <= head - rain.rain.trail -> new
                        else -> { lit++; null }
                    } ?: continue
                    for (yy in box.y until box.bottom) for (xx in box.x until box.right) if (lvl(buf, xx, yy) != lvl(want, xx, yy)) {
                        inf += "$at: in step $k, column $c row $r (head $head, trail ${rain.rain.trail}): pixel ($xx, $yy) is ${lvl(buf, xx, yy)}, " +
                            "not the ${if (want === old) "old" else "new"} picture's ${lvl(want, xx, yy)}"
                        continue@columns
                    }
                }
            }
            inShare += lit.toDouble() / cells
            if (lo <= hi) span[k] = hi - lo
        }
        for (yy in area.y until area.bottom) for (xx in area.x until area.right) if (lvl(buf, xx, yy) != lvl(new, xx, yy)) {
            inf += "$at: the last step is not the new picture at ($xx, $yy)"; break
        }
        var b2 = inBase.copyOf(); var last = 0
        for (k in (1..n).filter { it % 2 == 0 || it == n }) {
            b2 = step(b.inn, k, b2, new, left, b = last); last = k
            if (!b2.contentEquals(every[k]!!)) inf += "$at: in step $k drawn from step ${k - 2} differs from every step drawn"
        }
        return Walk(of, inf, outShare, inShare, span, rain.rows, junction, sf)
    }

    private val mx2Heights = listOf(288, 352, 416, 480)

    /**
     * R1 (decisions BU): the rain starts at the act. On the model at the four heights, his two step counts and depths 0, 8,
     * 16, both lenses: the out half's drops are the in half's rain; until its last step no head passes its trail and the
     * old picture is untouched but for the lit cells and their boxes (no cell below a head changes); each step repaints
     * what the one before painted (a fold of it draws the same) and step T paints nothing — §7.11's rule bent at that one
     * step; the in half's first travel is one of its own steps past the out half's step T − 1, no head going back up.
     */
    @Test
    fun matrixsDropsComeInOverTheOldScreenAndTheInHalfCarriesThemOn_R1() {
        val failures = ArrayList<String>(); val rows = StringBuilder("H | steps | the junction (travel in 1/4096)\n")
        for (h in mx2Heights) for (t in mx2Timings) for (d in listOf(0, 8, 16)) for (left in listOf(true, false)) {
            val w = matrixWalk(h, t, d, left)
            failures += w.outFailures
            if (d == 8 && left) rows.append("$h | ${t.steps} | ${w.junction}\n")
        }
        println("MX2 R1 junctions (modeled):\n$rows")
        assertTrue(failures.isEmpty(), failures.take(20).joinToString("\n"))
    }

    /** C3 X1MX2 item 1: the out half of [start]'s travel on [grid] for the act's rain seed [s] (the seed the travel takes), by §7.6's head formula on each
     *  lens's columns whose cells lie whole inside the area: the cells lit at step 1 (the fewer lens's), the drawn steps
     *  2..T − 1 whose picture is the step before's on either lens (no head there entered a row), and the largest
     *  head − (trail − 1) of any column at any drawn step (above 0: a head past its trail). */
    private fun outStart(grid: Transitions.RainGrid, n: Int, s: Int, start: Transitions.RainStart): Triple<Int, Int, Int> {
        val travel = Transitions.rainTravel(grid, n, s, start)!!
        val e = travel.out
        val o = grid.offsets(travel.seed)
        fun head(c: Int, t: Int) = -o[c] + (((grid.rows + o[c] + grid.trail) * e[t - 1]) shr 12)
        val lenses = intArrayOf(grid.xL, grid.xR)
        var first = Int.MAX_VALUE
        for (x in lenses) {
            var lit = 0
            for (c in 0 until grid.cols) if (grid.whole(x, c)) head(c, 1).let { hd -> if (hd >= 0) lit += minOf(hd, grid.rows - 1) - maxOf(0, hd - grid.trail + 1) + 1 }
            first = minOf(first, lit)
        }
        var repeats = 0
        for (t in 2 until n) if (lenses.any { x -> (0 until grid.cols).none { c -> grid.whole(x, c) && head(c, t) >= 0 && head(c, t) != head(c, t - 1) } }) repeats++
        var past = Int.MIN_VALUE
        for (t in 1 until n) for (c in 0 until grid.cols) past = maxOf(past, head(c, t) - (grid.trail - 1))
        return Triple(first, repeats, past)
    }

    /**
     * C3 X1MX2 item 1 (decisions CB (1): "the start must answer the tap"). The built table ([Transitions.RAIN_START]) and both
     * of the lead's candidates B and C: by §7.6's head formula, at the four heights, depths 0–16, 2–8 steps a half and three
     * faces (the rehearsal's, 12 × 20 letters, 6 × 12), the first step lights at least one cell whole on both lenses, no
     * drawn out step repeats the step before's picture on either lens, and no head passes its trail — on EVERY one of the
     * 65,536 seeds at depths 0 and 8 (Lock and Select as he plays them) and his step counts 5 and 8 for the built table
     * (the rehearsal's face and 12 × 20), every 61st elsewhere — the act's seed or, for B and C, the next one the travel
     * takes where the act's own would leave two drawn steps one picture. On the model's pixels: at the four heights, 5 and 8 steps,
     * both lenses and six seeds, every drawn out step changes the panel (step 1 against the old screen). Prints A, B and C
     * side by side for the report.
     */
    @Test
    fun matrixsFirstStepAnswersTheTapOnEverySeed_X1MX2() {
        val faces = listOf("rehearsal" to TransitionRehearsal.glyphInputs(288, oldScreen(), newScreen()).first.rain!!,
            "12x20" to testFace(12, 20), "6x12" to testFace(6, 12))
        val fails = ArrayList<String>()
        val rows = StringBuilder("face | H | depth | steps | cand | step-1 cells (median, least) | seeds lighting nothing | seeds with a repeated step (most) | most head − (trail − 1) | seeds\n")
        for ((name, face) in faces) for (h in mx2Heights) for (d in listOf(0, 4, 8, 12, 16)) for (n in 2..8) {
            val grid = Transitions.rainGrid(Rect(0, 0, Geometry.PANEL_W, h), face, d)
            for (start in Transitions.RainStart.entries) {
                val every = start == Transitions.RAIN_START && name != "6x12" && (d == 0 || d == 8) && (n == 5 || n == 8)
                val firsts = ArrayList<Int>(); var none = 0; var rep = 0; var repMost = 0; var past = Int.MIN_VALUE
                for (s in if (every) 0..0xFFFF else 0..0xFFFF step 61) {
                    val (f, r, p) = outStart(grid, n, s, start)
                    firsts += f; if (f == 0) none++; if (r > 0) rep++; repMost = maxOf(repMost, r); past = maxOf(past, p)
                }
                val at = "$name $h/d$d/$n ${start.name}"
                if (start != Transitions.RainStart.AS_BUILT || start == Transitions.RAIN_START) {
                    if (none > 0) fails += "$at: step 1 lights nothing on $none of ${firsts.size} seeds"
                    if (rep > 0) fails += "$at: a drawn step repeats the step before on $rep of ${firsts.size} seeds (at most $repMost)"
                    if (past > 0) fails += "$at: a head passes its trail by $past"
                }
                if ((n == 5 || n == 8) && d == 8 && name != "6x12") rows.append("$name | $h | $d | $n | ${start.name} | ${firsts.sorted()[firsts.size / 2]}, ${firsts.min()} | $none | $rep ($repMost) | $past | ${firsts.size}\n")
            }
        }
        println("X1MX2 the rain's start, by §7.6's head formula (modeled):\n$rows")
        for (h in mx2Heights) for (t in mx2Timings) for (seed in listOf(0x5EED, 0, 1, 0xFFFF, 4242, 31337))
            for (left in listOf(true, false)) fails += matrixWalk(h, t, if (seed % 2 == 0) 8 else 0, left, seed).startFailures
        assertTrue(fails.isEmpty(), fails.take(20).joinToString("\n"))
    }

    /**
     * His words (decisions BS): the columns "wash away the screen we transition from and create the one we are
     * transitioning to". On the model at the four heights, his two step counts and depths 0, 8, 16, both lenses: at every
     * in step the old picture is untouched below every column's head and the new picture shows above every trail; the last
     * step is the new picture (END); a fold draws the same. (The out half's drops: the R1 pin above.)
     */
    @Test
    fun matrixsColumnsTakeTheOldScreenAwayAndLeaveTheNew_MX2() {
        val failures = ArrayList<String>()
        for (h in mx2Heights) for (t in mx2Timings) for (d in listOf(0, 8, 16)) for (left in listOf(true, false))
            failures += matrixWalk(h, t, d, left).inFailures
        assertTrue(failures.isEmpty(), failures.take(20).joinToString("\n"))
    }

    /**
     * No step is a wash, and the rain is columns, not one front: at every step of either half at most [WASH_MAX] of the
     * area's cells are lit (the rest are the old or the new picture, by the pins above), and at the in half's middle step
     * the heads of the columns on screen lie at least a quarter of the rows apart (each column its own start).
     */
    @Test
    fun noStepOfMatrixIsAWashAndItsColumnsFallApart_MX2() {
        val rows = StringBuilder("H | steps | lit share per out step | per in step | head span at the in half's middle step (rows)\n")
        for (h in mx2Heights) for (t in mx2Timings) {
            val w = matrixWalk(h, t, 8, true)
            assertTrue(w.outFailures.isEmpty() && w.inFailures.isEmpty(), (w.outFailures + w.inFailures).joinToString("\n"))
            for ((k, s) in w.outShare.withIndex()) assertTrue(s <= WASH_MAX, "$h/${t.steps}: out step ${k + 1} lights ${"%.2f".format(s)} of the cells")
            for ((k, s) in w.inShare.withIndex()) assertTrue(s <= WASH_MAX, "$h/${t.steps}: in step ${k + 1} lights ${"%.2f".format(s)} of the cells")
            val mid = (t.steps + 1) / 2
            val span = w.headSpan[mid] ?: -1
            assertTrue(span >= w.rows / 4, "$h/${t.steps}: at in step $mid the heads span $span rows of ${w.rows} — one front, not rain")
            rows.append("$h | ${t.steps} | ${w.outShare.joinToString(" ") { "%.2f".format(it) }} | ${w.inShare.joinToString(" ") { "%.2f".format(it) }} | $span of ${w.rows}\n")
        }
        println("MX2 wash table (modeled):\n$rows")
    }

    /** The rain sits at the content plane: its grid is −d on the left lens and +d on the right, moved by whole columns,
     *  one rect at depth 0, in both halves (C3 MX2; `CLAUDE.md`: never different content per eye). */
    @Test
    fun matrixsRainSitsAtTheContentPlane_MX2() {
        for (d in listOf(0, 4, 8, 12, 16)) for (h in listOf(288, 480)) {
            val (g, _, _) = TransitionRehearsal.glyphInputs(h, oldScreen(), newScreen())
            val b = buildT(Transitions.Effect.MATRIX, false, Rect(0, 0, Geometry.PANEL_W, h), Transitions.timing(450, 10), 4096,
                wm.damage.core.wire.CfwModes.TRANSITION_SLOT, d, glyphs = g)
            for ((half, p) in listOf("in" to b.inn, "out" to b.out)) {
                val track = p.tracks.single { t -> t.segments.any { it.verb == Motion.GLYPHS } }; val seg = track.segments.single()
                val xR = if (track.perLens) seg.xR else seg.xL
                assertEquals(2 * d, xR - seg.xL, "depth $d at $h, the $half half: the right lens's grid against the left's")
                assertEquals(d != 0, track.perLens, "depth $d, the $half half: a pair only where the lenses differ")
                assertEquals(0, (-d - seg.xL) % seg.rain!!.cw, "depth $d, the $half half: moved by whole columns")
            }
        }
    }

    /**
     * C3 X2MX2 item 3 (decisions CJ (4)): where none of the [RAIN_SEED_TRIES][Transitions] seeds gives each drawn out step a
     * picture of its own, Matrix is refused with its reason (a [wm.damage.core.geom.LintError], which takes it out of the
     * act's pick as its other refusals do — `TransitionShellTest`'s "Matrix (a half costs …)") — never a table whose drawn
     * steps share a picture. Forced: an area narrower than one rain column of a 12 × 20 face (18 px), so no column lies
     * whole on either lens; and a grid of two rows a column under eight steps a half.
     */
    @Test
    fun matrixIsRefusedWhereNoSeedGivesEachStepItsOwnPicture_X2MX2() {
        val face = testFace(12, 20)
        val narrow = Rect(0, 0, 12, 160)
        val x = kotlin.test.assertFailsWith<wm.damage.core.geom.LintError>("an area narrower than a column: refused") {
            buildT(Transitions.Effect.MATRIX, false, narrow, Transitions.Timing(8, 51), 4096,
                wm.damage.core.wire.CfwModes.TRANSITION_SLOT, 0, glyphs = Transitions.Glyphs(rain = face))
        }
        assertTrue(x.message!!.startsWith("Matrix: none of 16 rain seeds from ") && "7 drawn steps a picture of its own" in x.message!!, "the reason said: ${x.message}")
        val short = Transitions.RainGrid(cw = 18, ch = 20, rows = 2, trail = 4, spread = 2, cols = 4, xL = 0, xR = 0, areaW = 72)
        val y = kotlin.test.assertFailsWith<wm.damage.core.geom.LintError>("two rows a column under eight steps: refused") { Transitions.rainTravel(short, 8, 0x5EED) }
        assertTrue("(4 columns of 18 px over 2 rows of 20 px)" in y.message!!, "the reason names the grid: ${y.message}")
        assertTrue(Transitions.rainTravel(short, 2, 0x5EED) != null, "the same grid at two steps a half (one drawn step) is taken")
    }

    /**
     * §7.12 and the DM spec's share: each half alone within 80 % of the cap — and the PLAY-AFTER judged with the out half
     * still drawing — at the four heights, his two step counts, every depth 0..16 and three faces (the rehearsal's, 12 ×
     * 20 letters, and 6 × 12 letters: the most columns and rows); the rain never lights more cells than `timingFor`'s
     * fit counts. Printed for the report.
     */
    @Test
    fun matrixsHalvesKeepTheirShareAtEveryHeightDepthAndStepCount_MX2() {
        val faces = listOf("rehearsal" to TransitionRehearsal.glyphInputs(288, oldScreen(), newScreen()).first.rain!!,
            "12x20" to testFace(12, 20), "6x12" to testFace(6, 12))
        val rows = StringBuilder("face | H | depth | steps | cells cw×ch | cols × trail | C out / in (M u, % of cap)\n")
        for ((name, face) in faces) for (h in listOf(288, 352, 416, 480)) for (d in listOf(0, 4, 8, 12, 16)) for (t in mx2Timings) {
            val area = Rect(0, 0, Geometry.PANEL_W, h)
            val b = buildT(Transitions.Effect.MATRIX, false, area, t, 4096, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, d,
                glyphs = Transitions.Glyphs(rain = face))
            assertTrue(b.withinShare, "$name at $h, depth $d, ${t.steps} steps: ${b.outCost} / ${b.inCost} u past 80 %")
            Motion.playAfter(b.inn, 3, t.period, 0xD001, 2, IntArray(4), listOf(Motion.Drawing(b.outCost)))
            val grid = Transitions.rainGrid(area, face, d)
            assertTrue(grid.cols * grid.trail <= Transitions.rainCols(area) * Transitions.RAIN_TRAIL, "$name at $h, depth $d: ${grid.cols} × ${grid.trail} lit cells past the fit's count")
            if (d == 8 || (name == "6x12" && d == 16)) rows.append("$name | $h | $d | ${t.steps} | ${grid.cw}×${grid.ch} | ${grid.cols} × ${grid.trail} | %.2f / %.2f (%.0f %%)\n".format(
                b.outCost / 1e6, b.inCost / 1e6, 100.0 * maxOf(b.outCost, b.inCost) / Motion.BUDGET_CAP))
        }
        println("MX2 budget table (modeled):\n$rows")
    }

    /** A face whose letters and digits are [w] × [h] (each pixel nonzero somewhere), as the atlas packs one. */
    private fun testFace(w: Int, h: Int): wm.damage.core.motion.CellLists.Face {
        val glyphs = (('A'..'Z') + ('a'..'z') + ('0'..'9')).associateWith { ch ->
            wm.damage.core.wire.TextureCache.Image(w, h, ByteArray(w * h) { i -> (((i * 7 + ch.code) % 5) * 3 + (i / w) % 2).toByte() })
        }
        val tofu = wm.damage.core.wire.TextureCache.Image(6, h, ByteArray(6 * h) { 5 })
        val builder = wm.damage.core.wire.TextureCache.Builder(v2 = true, capacity = 160 * 1024)
        val font = builder.addFont(glyphs, tofu)
        val entry = wm.damage.core.comp.GlyphAtlas.Entry(font, Array(224) { glyphs[(32 + it).toChar()] ?: tofu }, h, glyphs, tofu,
            builder.content().size, BooleanArray(224) { (32 + it).toChar() in glyphs }, builder.content().size)
        return wm.damage.core.motion.CellLists.face(wm.damage.core.text.FontSpec(wm.damage.core.text.Face.READER, h), entry)!!
    }

    // ------------------------------------------------------------------------------- stage A1: the Batman and CRT
    /** Every step count a half the tier rows reach for the Batman: each explicit `Frames` and `Auto` at each length. */
    private fun batmanSteps(h: Int): List<Int> = (wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS.filter { it > 0 }.map { it / 2 } +
        wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS.map { Transitions.timingFor(Transitions.Effect.BATMAN, it, 0, Rect(0, 0, Geometry.PANEL_W, h)).steps }).distinct().sorted()

    /**
     * Stage A1 (`ANIM-A-spec.md` §2.1, the fold safety; §7.11's later track over a still in-place track): the emblem over
     * the Batman's still dim covers, at every step, every pixel it drew at the step before — checked as the fold itself on
     * the model: at every step count the tier rows reach, at 352 and 480, on both lenses, the out half drawn every second
     * step (each from the step it drew before) equals it drawn at every step, and step T drawn at once equals it too.
     */
    @Test
    fun theBatmansEmblemFoldsAtEveryStepCountTheRowsReach_A1() {
        val pic = Pack.rect(oldScreen(), Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H))
        val failures = ArrayList<String>()
        for (h in listOf(352, 480)) for (n in batmanSteps(h)) {
            val area = Rect(0, 0, Geometry.PANEL_W, h)
            val p = buildT(Transitions.Effect.BATMAN, false, area, Transitions.Timing(n, 16), 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT).out
            for (left in listOf(true, false)) {
                val every = HashMap<Int, ByteArray>()
                var buf = pic.copyOf()
                for (k in 1..n) { buf = step(p, k, buf, pic, left, b = k - 1); every[k] = buf }
                var b2 = pic.copyOf(); var last = 0
                for (k in (1..n).filter { it % 2 == 0 || it == n }) {
                    b2 = step(p, k, b2, pic, left, b = last); last = k
                    if (!b2.contentEquals(every[k]!!)) failures += "$h, $n steps (${if (left) "L" else "R"}): step $k folded differs from every step drawn"
                }
                if (!step(p, n, pic, pic, left, b = 0).contentEquals(every[n]!!)) failures += "$h, $n steps (${if (left) "L" else "R"}): step T at once differs"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        println("A1: the Batman's out half folds at ${batmanSteps(352)} steps a half (352) and ${batmanSteps(480)} (480)")
    }

    /** Stage A1 (decisions D27 (1), (2)): under `Auto` the Batman and CRT play as many steps a half as the length holds at
     *  16 ticks (CRT's fit by the phone's form is under 16 at every height) — 28 frames at 450 ms, 18 at 300, not clamped
     *  at 16; an explicit `Frames` is the setting's timing; the period fills the half to within a tick a step. */
    @Test
    fun theBatmanAndCrtPlayTheirOwnFitUnderAuto_A1() {
        for (e in listOf(Transitions.Effect.BATMAN, Transitions.Effect.CRT)) for (h in listOf(288, 352, 416, 480)) {
            val area = Rect(0, 0, Geometry.PANEL_W, h)
            assertEquals(Transitions.Timing(14, 16), Transitions.timingFor(e, 450, 0, area), "${e.label} at $h, 450 ms under Auto")
            assertEquals(Transitions.Timing(9, 17), Transitions.timingFor(e, 300, 0, area), "${e.label} at $h, 300 ms under Auto")
            for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) {
                for (f in wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS.filter { it > 0 })
                    assertEquals(Transitions.timing(len, f), Transitions.timingFor(e, len, f, area), "${e.label} at $h, $len ms, $f frames: the setting's")
                val t = Transitions.timingFor(e, len, 0, area)
                assertTrue(t.period >= 16 && 2L * t.steps * t.period <= len * 1.024 + 1e-9 && len * 1.024 < 2.0 * t.steps * (t.period + 1),
                    "${e.label} at $h, $len ms under Auto: $t fills the length")
            }
        }
        assertEquals(Transitions.Timing(14, 16), Transitions.timing(450, 28), "the new row's 28 frames at 450 ms")
    }

    /**
     * Stage A1Y item 1 (decisions D74 item 1; reader a's note 1; `MOTION.md` §7: "a transition always plays in full at the
     * tier's length — the length holds, frames give"): at every length the tier rows offer and every frame count, every
     * effect with no step fit above the floor (all but Warp, Flip, Encode and Matrix, whose rule is
     * `warpAndFlipFitTheirMeasuredStep_X1MX2`'s) plays both halves within a tick a step of the length, at the four heights
     * — at the period's floor (20, 24, 28 frames at 225 and 300 ms; 16 at 225) the frames give, as `Auto` does, and at its
     * ceiling (600 ms at 4 frames, 800 at 4 and 6) too. Item 2: CRT's timing is the Batman's at every setting and height.
     */
    @Test
    fun theLengthHoldsAtEveryFrameCountTheRowsReach_A1Y() {
        val fitted = setOf(Transitions.Effect.WARP, Transitions.Effect.FLIP, Transitions.Effect.ENCODE, Transitions.Effect.MATRIX)
        val off = ArrayList<String>()
        for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) for (f in wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS) {
            val half = len * 1.024 / 2
            // both halves together (a §12 effect's halves take their own steps), within a tick a step
            fun check(what: String, t: Transitions.Timing) {
                val n = t.outSteps + t.steps
                if (t.period !in wm.damage.core.wire.CfwModes.MOTION_PERIODS || Math.abs(n.toDouble() * t.period - 2 * half) > n)
                    off += "$what, $len ms / ${if (f == 0) "Auto" else "$f"}: ${t.outSteps} + ${t.steps} × ${t.period} plays ${t.wholeMs} ms"
            }
            check("the setting's timing", Transitions.timing(len, f))
            for (e in Transitions.Effect.entries.filter { it !in fitted && !it.tiles }) for (h in listOf(288, 352, 416, 480))
                check("${e.label} at $h", Transitions.timingFor(e, len, f, Rect(0, 0, Geometry.PANEL_W, h)))
            for (h in listOf(288, 352, 416, 480)) {
                val area = Rect(0, 0, Geometry.PANEL_W, h)
                assertEquals(Transitions.timingFor(Transitions.Effect.BATMAN, len, f, area), Transitions.timingFor(Transitions.Effect.CRT, len, f, area),
                    "CRT plays as the Batman at $h, $len ms / $f")
            }
        }
        assertTrue(off.isEmpty(), "${off.size} play off their length by more than a tick a step:\n" + off.distinctBy { it.substringAfter(", ") }.take(30).joinToString("\n"))
        // the frames that give, for the record
        assertEquals(Transitions.Timing(7, 16), Transitions.timing(225, 28)); assertEquals(Transitions.Timing(9, 17), Transitions.timing(300, 20))
        assertEquals(Transitions.Timing(3, 102), Transitions.timing(600, 4)); assertEquals(Transitions.Timing(4, 102), Transitions.timing(800, 6))
    }

    /** Stage A1Y item 8 (reader a: the `Frames` normalization had neither pin nor row): a tier's stored 20, 24 or 28 loads
     *  as stored — the normalization reads the tiers' own list, [wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS] — and
     *  a count no row offers loads as the default, 10. */
    @Test
    fun aTiersStoredFramesLoadAsStored_A1Y() {
        fun stored(select: Int, back: Int, lock: Int) = wm.damage.core.shell.ShellSettings.fromJson(kotlinx.serialization.json.buildJsonObject {
            put("selectFrames", kotlinx.serialization.json.JsonPrimitive(select)); put("backFrames", kotlinx.serialization.json.JsonPrimitive(back))
            put("lockFrames", kotlinx.serialization.json.JsonPrimitive(lock)) })
        val s = stored(28, 24, 20)
        assertEquals(Triple(28, 24, 20), Triple(s.selectFrames, s.backFrames, s.lockFrames), "the new rows' counts load as stored")
        val odd = stored(14, 30, 2)
        assertEquals(Triple(10, 10, 10), Triple(odd.selectFrames, odd.backFrames, odd.lockFrames), "a count no row offers loads as the default")
    }

    /**
     * Stage A1 (`ANIM-A-spec.md` §2.2): CRT on the model at 352, 14 steps a half. The out half ends as the old screen
     * squashed into the 2 rows at the area's centre (nothing lit elsewhere); the in half's first phase shows only the bright
     * line in those rows, shrinking to a 2-px dot at step k1, a line again at k1 + k2, gone the step after while the new
     * screen comes up from black; at T the new screen whole. Both lenses.
     */
    @Test
    fun crtSquashesToALineAndADotAndPowersOn_A1() {
        val h = 352
        val area = Rect(0, 0, Geometry.PANEL_W, h)
        val n = 14
        val (k1, k2) = Transitions.crtPhases(n)
        assertEquals(4 to 3, k1 to k2)
        val b = buildT(Transitions.Effect.CRT, false, area, Transitions.Timing(n, 16), 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT)
        val lit = Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { it.fillRect(area, 15 * 17) }
        val pic = Pack.rect(lit, Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H))
        val black = ByteArray(pic.size)
        val a = (h - 2) / 2
        for (left in listOf(true, false)) {
            val lens = if (left) "L" else "R"
            assertEquals(Pose(Rect(0, a, Geometry.PANEL_W, 2), 15), pose(step(b.out, n, pic, black, left), area), "$lens: the out half's last step, a line")
            val line1 = pose(step(b.inn, 1, black, pic, left, slot = b), area)
            assertTrue(line1.top == 15 && line1.box != null && line1.box.y == a && line1.box.h == 2 && line1.box.w > 300, "$lens: in step 1, a wide line: $line1")
            val dot = pose(step(b.inn, k1, black, pic, left, slot = b), area)
            assertTrue(dot.box != null && dot.box.y == a && dot.box.h == 2 && dot.box.w == 2, "$lens: in step k1, the dot: $dot")
            val wide = pose(step(b.inn, k1 + k2, black, pic, left, slot = b), area)
            assertTrue(wide.box != null && wide.box.h == 2 && wide.box.w >= Geometry.PANEL_W - 16, "$lens: in step k1 + k2, the line again: $wide")
            val on = step(b.inn, k1 + k2 + 1, black, pic, left, slot = b)
            assertTrue((0 until h).none { y -> y !in a - 2..a + 3 && (0 until Geometry.PANEL_W).any { x -> lvl(on, x, y) != 0 } } || pose(on, area).top < 15,
                "$lens: the step after, the new screen starts from black (no line at full level outside the centre)")
            assertTrue(step(b.inn, n, black, pic, left, slot = b).contentEquals(pic), "$lens: in step T, the new screen whole")
        }
    }

    /** Stage A1 (`ANIM-A-spec.md` §2.1): the committed emblem — the generator's at 160 px (`EmblemTest` regenerates it) —
     *  is a whole version-2 record that fits its block, see-through outside the burst, with the outline and the logo at 15
     *  and the near-black inside at 1. */
    @Test
    fun theEmblemIsAWholeRecordThatFitsItsBlock_A1() {
        val rec = wm.damage.core.motion.Emblem.record
        val src = Motion.Source.record(0, rec)
        assertEquals(wm.damage.core.motion.Emblem.W, src.w)
        assertTrue(rec.size <= wm.damage.core.wire.CfwModes.EMBLEM_BLOCK, "${rec.size} B in a ${wm.damage.core.wire.CfwModes.EMBLEM_BLOCK} B block")
        val lv = wm.damage.core.gfx.Rle.decodeLevels(rec.copyOfRange(4, rec.size), src.w * src.h)
        assertEquals(0, lv[0].toInt()); assertEquals(0, lv[src.w - 1].toInt()); assertEquals(0, lv[(src.h - 1) * src.w].toInt())
        val centreRow = (0 until src.w).map { lv[(src.h / 2) * src.w + it].toInt() }
        assertTrue(15 in centreRow && 1 in centreRow, "the centre row holds the logo (15) and the inside (1): $centreRow")
        println("A1: the emblem ${src.w}x${src.h}, ${rec.size} B (levels used ${lv.map { it.toInt() }.toSortedSet()})")
    }

    private companion object {
        /** C3 MX2: the most of the area's cells a step of Matrix's rain may light — a trail is a third of the rows. */
        const val WASH_MAX = 0.40
    }

    /** Build C4 K3b (D46 item 7; decisions D27 (1)): the seven transitions he has played on glass play their own fit under
     *  `Auto`, past 16 frames where the length holds more; an explicit `Frames` and the other effects keep today's rule. */
    @Test
    fun theSevenPlayTheirOwnFitUnderAutoPast16Frames_K3b() {
        assertEquals(setOf(Transitions.Effect.WARP, Transitions.Effect.FLIP, Transitions.Effect.FALL, Transitions.Effect.GLITCH, Transitions.Effect.ENCODE, Transitions.Effect.MATRIX, Transitions.Effect.EXPLODE), Transitions.OWN_FIT_UNDER_AUTO)
        val area = Rect(0, 0, Geometry.PANEL_W, 352)
        // no step fit: one frame a 45 ms without the cap — 800 ms is 18 frames, not 16
        for (e in listOf(Transitions.Effect.FALL, Transitions.Effect.GLITCH, Transitions.Effect.EXPLODE)) assertEquals(9, Transitions.timingFor(e, 800, 0, area).steps, "${e.label} at 800 ms, Auto")
        assertEquals(8, Transitions.timingFor(Transitions.Effect.DEPTH, 800, 0, area).steps, "Depth, not one of the seven, keeps the cap")
        // a step fit at the period's floor (Encode over a short page): as many frames as 450 ms holds at 16 ticks — 28
        assertEquals(Transitions.Timing(14, 16), Transitions.timingFor(Transitions.Effect.ENCODE, 450, 0, area, cells = 50), "Encode at 450 ms, Auto")
        // an explicit Frames is honoured
        assertEquals(Transitions.timing(450, 10), Transitions.timingFor(Transitions.Effect.ENCODE, 450, 10, area, cells = 50), "Encode at 450 ms / 10")
    }

    /** Build C4 K3b (D46 item 7), the lift's class: under `Auto` Encode and Matrix play their own fit — past the 5 and 8
     *  steps a half their own tests take (DMT, MX2) — so at every height and every length of the tier rows, over a short,
     *  a typical and a dense page (the DM spec's cells, as [encodeAndMatrixBudgetsAndTimingsAtTheFourHeights_DMT]), both
     *  halves are built, keep their share and their walk, and are taken offline as the shell asks for them: the out half's
     *  PLAY, then the in half's PLAY-AFTER with the out half still drawing (X2P2's rule for the path effects). */
    @Test
    fun encodeAndMatrixAreTakenAtEveryLengthUnderAuto_K3b() {
        val glyphs = (('A'..'Z') + ('a'..'z') + ('0'..'9')).associateWith { ch ->
            wm.damage.core.wire.TextureCache.Image(12, 20, ByteArray(240) { i -> (((i * 7 + ch.code) % 5) * 3 + (i / 12) % 2).toByte() })
        }
        val tofu = wm.damage.core.wire.TextureCache.Image(6, 20, ByteArray(120) { 5 })
        val builder = wm.damage.core.wire.TextureCache.Builder(v2 = true, capacity = 160 * 1024)
        val font = builder.addFont(glyphs, tofu)
        val entry = wm.damage.core.comp.GlyphAtlas.Entry(font, Array(224) { glyphs[(32 + it).toChar()] ?: tofu }, 20, glyphs, tofu,
            builder.content().size, BooleanArray(224) { (32 + it).toChar() in glyphs }, builder.content().size)
        val spec = wm.damage.core.text.FontSpec(wm.damage.core.text.Face.READER, 20)
        val face = wm.damage.core.motion.CellLists.face(spec, entry)!!
        val refused = ArrayList<String>()
        val taken = StringBuilder()
        var most = 0
        for ((h, typical) in listOf(288 to 160, 352 to 200, 416 to 240, 480 to 280)) {
            val area = Rect(0, 0, Geometry.PANEL_W, h)
            fun take(what: String, e: Transitions.Effect, t: Transitions.Timing, g: Transitions.Glyphs) {
                most = maxOf(most, t.steps)
                val at = "$what, Auto: ${t.steps} × ${t.period}"
                try {
                    val b = Transitions.build(fx, e, false, area, t, 4096, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, glyphs = g)
                    if (!b.withinShare) refused += "$at: ${b.outCost} / ${b.inCost} u past ${Transitions.SHARE_MAX_PERCENT} % of the cap"
                    if (maxOf(b.out.walkBytes(), b.inn.walkBytes()) > Motion.WALK_BYTES_MAX) refused += "$at: the walk ${b.out.walkBytes()} / ${b.inn.walkBytes()} B"
                    Motion.play(b.out, 2, t.period, 0xC000, 0, IntArray(4), cost = b.outCost)
                    Motion.playAfter(b.inn, 3, t.period, 0xD000, 2, IntArray(4), listOf(Motion.Drawing(b.outCost)), 0, cost = b.inCost)
                    taken.append("$at\n")
                } catch (x: wm.damage.core.geom.LintError) { refused += "$at: ${x.message}" }
            }
            for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) {
                for ((name, cells) in listOf("short" to 45, "typical" to typical, "dense" to ((h - 32) / 24) * 45)) {
                    val runs = (0 until (cells + 44) / 45).map { i ->
                        val n = minOf(45, cells - 45 * i)
                        wm.damage.core.comp.TextDraw(Rect(8, 8 + 24 * i % (h - 28), 12 * n, 20), "Ab3".repeat(15).take(n), spec, 8, 8 + (24 * i) % (h - 28), 255)
                    }
                    val screen = wm.damage.core.motion.CellLists.screen(runs, { entry }, { { _, _ -> 0 } }, { 0 }, area)
                    val g = Transitions.Glyphs(face, screen, screen, (256 * 1024 - 32 * 1024) / 4, 32 * 1024)
                    take("Encode $name at $h, $len ms", Transitions.Effect.ENCODE, Transitions.timingFor(Transitions.Effect.ENCODE, len, 0, area, g.cells), g)
                }
                take("Matrix at $h, $len ms", Transitions.Effect.MATRIX, Transitions.timingFor(Transitions.Effect.MATRIX, len, 0, area), Transitions.Glyphs(rain = face))
            }
        }
        println("K3b, Encode and Matrix under Auto (modeled):\n$taken")
        assertTrue(most > 8, "the lift takes them past the cap's 8 steps a half (the most here: $most)")
        assertTrue(refused.isEmpty(), "under Auto, ${refused.size} play(s) not taken:\n" + refused.joinToString("\n"))
    }

    // ------------------------------------------------------------- Melt, Wobble and Fire (`FIRMWARE.md` §12.11–§12.12)
    private val twelve = listOf(Transitions.Effect.MELT, Transitions.Effect.WOBBLE, Transitions.Effect.FIRE, Transitions.Effect.SQUEEZEPOP, Transitions.Effect.SHATTER)
    private val heights = listOf(288, 352, 416, 480)

    /** [p] walked by the model of a build reporting [features] (bits 15–17 each read only beside bit 14, as
     *  `GlassFirmwareSim`'s builds: §12.10), its records and the emblem block at their offsets: the program, or the
     *  refusal's negative code. */
    private fun walk(p: MotionProgram, b: Transitions.Built, features: Int): Any {
        val cache = ByteArray(256 * 1024)
        wm.damage.core.motion.Emblem.block.copyInto(cache, EMBLEM_AT4 * 4)
        b.blob.copyInto(cache, b.at4 * 4)
        for ((o4, r) in p.records) r.copyInto(cache, o4 * 4)
        val flow = features and DamageMsg.FEATURE_FLOW != 0
        fun bit(f: Int) = flow && features and f != 0
        return MotionSim(scaled = { true }, effects = { true }, flow = { flow }, squeeze = { bit(DamageMsg.FEATURE_SQUEEZE) },
            burn = { bit(DamageMsg.FEATURE_BURN) }, fall = { bit(DamageMsg.FEATURE_FALL) })
            .validate(cache, p.at, IntArray(4), MotionSim.Op.PLAY, armed = true)
    }

    /** §12.10–§12.11: each effect's two halves, as the shell asks for them under `Auto` at every length and height, are
     *  taken by the DSL and walked by the model of a build reporting every §12 bit (0x13fdff) and of one reporting C3's
     *  word with only the effect's own bits; on a build without any one of its bits — bit 14 for all, 15 for Squeeze-pop,
     *  16 for Fire, 17 for Shatter — both are refused (5): the gate is the glasses', the offer gate the phone's. */
    @Test
    fun theHalvesAreTakenWithTheirBitsAndRefusedWithoutThem_AK1b2() {
        for (e in twelve) for (h in heights) for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) {
            val area = Rect(0, 0, Geometry.PANEL_W, h)
            val b = buildT(e, false, area, Transitions.timingFor(e, len, 0, area), 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, seed = len + h)
            for ((name, p) in listOf("out" to b.out, "in" to b.inn)) {
                val at = "${e.label} $name at $h, $len ms"
                assertTrue(walk(p, b, TransitionRehearsal.C5F_FEATURES) is MotionSim.Prog, "$at: refused at 0x13fdff")
                assertTrue(walk(p, b, 0xdff or e.needs) is MotionSim.Prog, "$at: its bits are all it needs")
                for (bit in (0 until 32).filter { e.needs shr it and 1 != 0 })
                    assertEquals(-5, walk(p, b, TransitionRehearsal.C5F_FEATURES and (1 shl bit).inv()), "$at without bit $bit")
            }
        }
    }

    /** §12.11, at every height, length and frame count the rows reach: no out half names `new` (its vacated part and
     *  Fire's below a level — the arriving frame is still going in), only the in half LANDs, Back and leaving the clock
     *  play the forward form byte for byte, both halves are taken by the model of a build reporting every §12 bit
     *  (0x13fdff), and both fit the act's 2 KiB slot and keep each under 80 % of the step budget's cap (the share Encode
     *  and Matrix are held to at the act). */
    @Test
    fun noOutHalfNamesNewBackIsTheForwardFormAndEachHalfKeepsItsShare_AK1b2() {
        var worst = 0L
        val refused = ArrayList<String>()
        for (e in twelve) for (h in heights) for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) for (f in wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS) {
            val area = Rect(0, 0, Geometry.PANEL_W, h)
            val t = Transitions.timingFor(e, len, f, area)
            val at = "${e.label} at $h, $len ms / $f"
            val b = buildT(e, false, area, t, 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, seed = 31 * len + f)
            assertTrue(b.out.own && !b.out.land && b.inn.own && b.inn.land, "$at: the out half OWN, the in half OWN + LAND")
            for (tr in b.out.tracks) {
                assertTrue(!tr.usesNew && tr.backdrop !is Motion.Backdrop.New, "$at: the out half reads `new`")
                for (sg in tr.segments) assertTrue(sg.verb == Motion.WAIT || (sg.src and 0xFF) < Motion.VACATE_NEW, "$at: the out half's verb ${sg.verb} names src 0x%x".format(sg.src))
            }
            assertEquals(t.outSteps, b.out.T, at); assertEquals(t.steps, b.inn.T, at)
            val rev = buildT(e, true, area, t, 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, seed = 31 * len + f)
            assertTrue(rev.blob.contentEquals(b.blob) && rev.out.bytes.contentEquals(b.out.bytes) && rev.inn.bytes.contentEquals(b.inn.bytes), "$at: Back is not the forward form")
            assertTrue(b.blob.size <= wm.damage.core.wire.CfwModes.TRANSITION_SLOT, "$at: ${b.blob.size} B")
            assertTrue(b.withinShare, "$at: ${b.outCost} / ${b.inCost} u past 80 % of the cap")
            for ((name, p) in listOf("out" to b.out, "in" to b.inn))
                walk(p, b, TransitionRehearsal.C5F_FEATURES).let { if (it !is MotionSim.Prog) refused += "$at: the $name half refused ($it) at 0x13fdff" }
            worst = maxOf(worst, b.outCost, b.inCost)
        }
        assertTrue(refused.isEmpty(), "${refused.size} halves refused by the model:\n" + refused.joinToString("\n"))
        println("AK1b-2: the largest half's C over every height, length and frame count: ${"%.2f".format(worst / 1e6)} M u of the ${Motion.BUDGET_CAP / 1_000_000} M cap (modeled)")
    }

    /** §12.11: "the in half carries the motion on" — it names the out half's profile (or ragged edge) and seed and starts
     *  where the out half ended (FLOW's f0 = the out half's f1, BURN's y = its y + dy), its table goes on along the same
     *  curve (never falling, ending at 4096); and on the model, on time and late, the panel holds the out half's last pose
     *  until the in half and the in half lands the arriving frame. */
    @Test
    fun theInHalfCarriesTheOutHalfsMotionOn_AK1b2() {
        for (e in twelve) for (h in heights) for (len in listOf(225, 450, 800)) for (f in listOf(0, 4, 10)) {
            val area = Rect(0, 0, Geometry.PANEL_W, h)
            val b = buildT(e, false, area, Transitions.timingFor(e, len, f, area), 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, seed = 0x1234)
            val at = "${e.label} at $h, $len ms / $f"
            val o = b.out.tracks[0].segments.single { it.verb != Motion.WAIT }
            val i = b.inn.tracks[0].segments.first { it.verb != Motion.WAIT }
            assertEquals(o.verb, i.verb, at)
            if (o.verb == Motion.PIECES) {
                // Shatter: model 3 both halves, the out half still (f0 = f1 = 0), the in half from f0 = 0; one seed (h0,
                // opt bit 7 never set), one grid, one slant, cut offset and pair of levels — the same cuts
                assertTrue(o.aux1 and 3 == Motion.FALL && i.aux1 and 3 == Motion.FALL, "$at: model 3")
                assertTrue(o.w0 == 0 && o.w1 == 0 && i.w0 == 0 && i.w1 == 4096, "$at: f ${o.w0} → ${o.w1}, then ${i.w0} → ${i.w1}")
                assertEquals(o.h0, i.h0, "$at: one seed"); assertEquals(0, (o.opt or i.opt) and 0x80, "$at: opt bit 7 never set")
                assertTrue(o.aux0 == i.aux0 && o.h1 == i.h1 && o.y == i.y, "$at: one grid, slant, cut offset and levels")
                assertTrue((i.ease as Motion.Ease.Table).nonDecreasing && (i.ease as Motion.Ease.Table).e.last() == 4096, "$at: the in half's table")
                continue
            }
            assertTrue(o.profile!!.off4 == i.profile!!.off4 && o.profile!!.bytes.contentEquals(i.profile!!.bytes), "$at: one profile")
            assertTrue((o.ease as Motion.Ease.Table).e.last() == 4096 && (i.ease as Motion.Ease.Table).nonDecreasing, "$at: the tables")
            if (o.verb == Motion.FLOW) {
                assertEquals(0, o.w0, "$at: the out half starts at rest"); assertEquals(o.w1, i.w0, "$at: the in half's f0 is the out half's f1")
            } else if (o.verb == Motion.SHRINK) {
                assertEquals(Geometry.PANEL_W, o.w0, "$at: the out half starts at the area's width")
                assertEquals(o.w1, i.w0, "$at: the in half's w0 is the out half's w1")
                assertTrue(i.opt and Motion.SHRINK_CARRY != 0 && o.opt and Motion.SHRINK_CARRY == 0, "$at: the carry on the in half alone")
            } else {
                assertEquals(Motion.BURN, o.verb, at)
                assertEquals(0, o.y, at); assertEquals(o.y + o.dy, i.y, "$at: the in half's y is the out half's y + dy")
                assertEquals(o.h0, i.h0, "$at: one seed"); assertEquals(0, (o.opt or i.opt) and 0x80, "$at: opt bit 7 never set")
            }
        }
        for (e in twelve) for (h in listOf(352, 480)) for (late in listOf(-1, 2)) {
            val t = Transitions.timingFor(e, 450, 0, Rect(0, 0, Geometry.PANEL_W, h))
            val r = TransitionRehearsal.play(plan(e, false, h, t, batches = 3, lateBy = late), oldScreen(), newScreen())
            assertTrue(r.failures.isEmpty(), "${e.label} at $h, late $late: ${r.failures}")
            val last = r.frames.last { it.label == "out ${t.outSteps}" }
            if (late >= 0) {
                val held = r.frames.dropWhile { it !== last }.drop(1).takeWhile { it.label != "late PLAY-AFTER" }
                assertTrue(held.isNotEmpty(), "${e.label} at $h: no frame between the out half's end and the late PLAY-AFTER")
                for (fr in held) assertTrue(fr.l.contentEquals(last.l) && fr.r.contentEquals(last.r), "${e.label} at $h: ${fr.label} moved off the out pose")
            }
        }
    }

    /** D50 item 2 and §12.12: under `Auto` the frames are the length's at the fit's period, not rounded to even — 19 at
     *  300 ms and 28 at 450 ms at 352, Fire 18 and 27 at 480 (P 17) — split by §12.12's share (450 ms at 352: 7 + 21,
     *  6 + 22, 7 + 21); an explicit `Frames` value is honoured; each half at least [Transitions.LEAST_STEPS], which binds
     *  only at `Frames` 4 (modeled steps, `ANIM-B1-spec.md` §2). */
    @Test
    fun theFramesAreTheLengthsUnroundedAndSplitByTheShare_AK1b2() {
        fun t(e: Transitions.Effect, len: Int, f: Int, h: Int) = Transitions.timingFor(e, len, f, Rect(0, 0, Geometry.PANEL_W, h))
        assertEquals(Transitions.Timing(21, 16, outSteps = 7), t(Transitions.Effect.MELT, 450, 0, 352))
        assertEquals(Transitions.Timing(22, 16, outSteps = 6), t(Transitions.Effect.WOBBLE, 450, 0, 352))
        assertEquals(Transitions.Timing(21, 16, outSteps = 7), t(Transitions.Effect.FIRE, 450, 0, 352))
        for (e in twelve - Transitions.Effect.SQUEEZEPOP) t(e, 300, 0, 352).let { assertEquals(19, it.outSteps + it.steps, "${e.label} at 300 ms, 352"); assertEquals(16, it.period) }
        // Squeeze-pop on its profiled column map's step (P 21 at 352, 28 at 480): 21 frames at 450 ms, 6 + 15; 16 at 480
        assertEquals(Transitions.Timing(15, 21, outSteps = 6), t(Transitions.Effect.SQUEEZEPOP, 450, 0, 352))
        assertEquals(Transitions.Timing(10, 21, outSteps = 4), t(Transitions.Effect.SQUEEZEPOP, 300, 0, 352))
        assertEquals(Transitions.Timing(11, 28, outSteps = 5), t(Transitions.Effect.SQUEEZEPOP, 450, 0, 480))
        assertEquals(18, t(Transitions.Effect.FIRE, 300, 0, 480).let { it.outSteps + it.steps }); assertEquals(17, t(Transitions.Effect.FIRE, 450, 0, 480).period)
        assertEquals(27, t(Transitions.Effect.FIRE, 450, 0, 480).let { it.outSteps + it.steps })
        assertEquals(Transitions.Timing(7, 46, outSteps = 3), t(Transitions.Effect.MELT, 450, 10, 352), "Frames 10 honoured")
        assertEquals(Transitions.Timing(2, 115, outSteps = 2), t(Transitions.Effect.MELT, 450, 4, 352), "Frames 4: the least, 2 a half")
        for (e in twelve) for (h in heights) for (len in wm.damage.core.shell.ShellSettings.SCROLL_LENGTHS) {
            val a = t(e, len, 0, h)
            val share = Math.round((a.outSteps + a.steps) * Transitions.outShare(e)).toInt()
            assertTrue(share >= Transitions.LEAST_STEPS && a.outSteps == share && a.steps > Transitions.LEAST_STEPS, "${e.label} at $h, $len ms, Auto: the least binds ($a)")
            for (f in wm.damage.core.shell.ShellSettings.TIER_FRAME_COUNTS.filter { it > 0 }) t(e, len, f, h).let { x ->
                assertTrue(x.outSteps >= Transitions.LEAST_STEPS && x.steps >= Transitions.LEAST_STEPS, "${e.label} at $h, $len ms / $f: $x")
                // more only where the setting's would need a period past 128 ticks (the frames give, as [Transitions.timing]'s)
                assertTrue(x.outSteps + x.steps <= maxOf(f, Math.ceil(len * 1.024 / 128).toInt()), "${e.label} at $h, $len ms / $f: more frames than the setting's ($x)")
            }
        }
        // for the report: each effect under Auto at 450 ms, both halves' steps, the period and C (modeled)
        val table = StringBuilder("effect | height | out + in steps | P | C out / in (M u)\n")
        for (e in twelve) for (h in listOf(352, 480)) {
            val area = Rect(0, 0, Geometry.PANEL_W, h)
            val x = t(e, 450, 0, h)
            val b = buildT(e, false, area, x, 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT)
            table.append("${e.label} | $h | ${x.outSteps} + ${x.steps} | ${x.period} | %.2f / %.2f | ${b.blob.size} B\n".format(b.outCost / 1e6, b.inCost / 1e6))
        }
        println("AK1b-2 halves at 450 ms, Auto:\n$table")
        // the seven, the Batman and CRT keep their timing (one figure a half)
        for (e in Transitions.Effect.entries.filter { !it.sharesFrames }) for (f in listOf(0, 10)) t(e, 450, f, 352).let { assertEquals(it.steps, it.outSteps, "${e.label}") }
    }

    /** The run's two ends read each half's own steps: the out half's end its T₀ periods from the out PLAY's ack, the
     *  backstop the in half's T₁ from RIGHT's out-half body (`FIRMWARE.md` §7.11). */
    @Test
    fun theRunsEndsReadEachHalfsSteps_AK1b2() {
        val area = Rect(0, 0, Geometry.PANEL_W, 352)
        val t = Transitions.timingFor(Transitions.Effect.MELT, 450, 0, area)
        val b = buildT(Transitions.Effect.MELT, false, area, t, 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT)
        val run = wm.damage.core.shell.TransitionRun(Transitions.Tier.SELECT, b, ByteArray(0), ByteArray(0), ByteArray(0), 0xC000, 0xD000, 0L)
        val ms = t.period * 1000.0 / 1024
        run.outDoneAtMs = 1000
        assertEquals(1000 + Math.round(7 * ms), run.outEndMs())
        run.phase = wm.damage.core.shell.TransitionRun.Phase.IN; run.inDoneAtMs = 1100; run.outBodyAtMs = 1200
        assertEquals(1200 + Math.round(21 * ms) + wm.damage.core.shell.TransitionRun.BODY_ALLOWANCE_MS, run.deadlineMs())
    }

    /** §12.11's offer gate on the rows: a tier offers Melt and Wobble with bit 14, Fire with 14 and 16, at the end of its
     *  list; on C3's features none of them. */
    @Test
    fun theTierRowsOfferTheTwelvesEffectsOnlyWithTheirBits_AK1b2() {
        val st = wm.damage.core.shell.ShellSettings()
        fun names(features: Int) = wm.damage.core.shell.SettingsWindow(FakeText(), { st }, {}, bindBuild = { true }, effectsInForce = { true },
            effectFeatures = { features }).rowsForTest("Animations", "Select").map { it.first }.filter { it.startsWith("Select · ") }
        val c3 = names(0xdff)
        assertEquals("Select · CRT", c3.last())
        assertEquals(c3 + listOf("Select · Melt", "Select · Wobble"), names(0xdff or DamageMsg.FEATURE_FLOW))
        assertEquals(c3 + listOf("Select · Melt", "Select · Wobble", "Select · Fire", "Select · Squeeze-pop"), names(0x11fdff))
        assertEquals(c3 + listOf("Select · Melt", "Select · Wobble", "Select · Squeeze-pop"), names(0xdff or DamageMsg.FEATURE_FLOW or DamageMsg.FEATURE_SQUEEZE))
        assertEquals(c3, names(0xdff or DamageMsg.FEATURE_SQUEEZE), "bit 15 needs bit 14")
        assertEquals(c3, names(0xdff or DamageMsg.FEATURE_BURN), "bit 16 needs bit 14")
        // Shatter only with bits 14 and 17, last in each tier's list
        assertEquals(c3 + listOf("Select · Melt", "Select · Wobble", "Select · Fire", "Select · Squeeze-pop", "Select · Shatter"), names(TransitionRehearsal.C5F_FEATURES))
        assertEquals(c3 + listOf("Select · Melt", "Select · Wobble", "Select · Shatter"), names(0xdff or DamageMsg.FEATURE_FLOW or DamageMsg.FEATURE_FALL))
        assertEquals(c3, names(0xdff or DamageMsg.FEATURE_FALL), "bit 17 needs bit 14")
        // the tier's row reads what plays: checks of effects the session does not offer play the tier's default
        fun select(features: Int, checks: List<String>) = wm.damage.core.shell.SettingsWindow(FakeText(), { st.withTier(Transitions.Tier.SELECT, effects = checks) }, {},
            bindBuild = { true }, effectsInForce = { true }, effectFeatures = { features }).rowsForTest("Animations").first { it.first == "Select" }.second
        assertEquals("Depth", select(0xdff, listOf("melt", "fire")), "no check offered: Depth plays")
        assertEquals("Wobble", select(0xdff or DamageMsg.FEATURE_FLOW, listOf("wobble", "fire")), "Fire left out: Wobble plays")
        assertEquals("Melt", select(0x11fdff, listOf("melt")))
        assertEquals("None", select(0xdff, emptyList()), "none checked: nothing plays")
    }

    /** §12.12's Squeeze-pop, as built at 450 ms and 352 under `Auto` (6 + 15 steps at P 21) and §12.12's own 8 + 20: the
     *  out half one SHRINK of the width, the bell over the rows, 640 → 384 on an ease-in table, the pusher a level (2),
     *  anchor left; the in half's track 0 SHRINK with the carry and the bell, 384 → 0, `new` attached (0x11) with a ramp
     *  of 4 and the quiver 2, its table slowing to the quarter (E 2,389: W 160), flat for the hold, 4096 at the end, then
     *  a WAIT through the burst; track 1, 64 × 64 at the left edge at mid-height inside track 0's, backdrop none, WAITs
     *  out the move (§12.8), then DRAWs the block's pop-burst (opt bit 4) 16 → 56 px on both axes at the centre, level
     *  15 → 0. */
    @Test
    fun squeezePopsHalvesAreSection12_12s_AK1b2b() {
        assertEquals(listOf(9, 2, 3, 6), Transitions.squeezeIn(20), "§12.12's in half: 9 slowing, 2 held, 3 launching, 6 the burst")
        val area = Rect(0, 0, Geometry.PANEL_W, 352)
        for (t in listOf(Transitions.timingFor(Transitions.Effect.SQUEEZEPOP, 450, 0, area), Transitions.Timing(20, 21, outSteps = 8))) {
            val b = buildT(Transitions.Effect.SQUEEZEPOP, false, area, t, 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT)
            val at = "at $t"
            val o = b.out.tracks.single().segments.single()
            assertEquals(Motion.SHRINK, o.verb, at)
            assertTrue(o.w0 == 640 && o.w1 == 384 && o.h0 == 0 && o.h1 == 0 && o.anchor == 0 && o.src == 2, "$at: the out half's squeeze, the pusher 2")
            assertTrue(o.profile!!.p.contentEquals(Transitions.SQUEEZE_BELL) && o.opt == Motion.SHRINK_PROFILE, "$at: the bell, no carry")
            val (slow, hold, launch, pop) = Transitions.squeezeIn(t.steps)
            val (t0, t1) = b.inn.tracks
            val i = t0.segments[0]
            assertTrue(i.verb == Motion.SHRINK && i.w0 == 384 && i.w1 == 0 && i.opt == Motion.SHRINK_CARRY or Motion.SHRINK_PROFILE, at)
            assertEquals(Motion.VACATE_ATTACHED or (4 shl 8), i.src, "$at: `new` attached, its ramp 4")
            assertEquals(2, i.dxL, "$at: the quiver")
            assertEquals(slow + hold + launch, i.steps, at); assertEquals(Motion.WAIT, t0.segments[1].verb, at); assertEquals(pop, t0.segments[1].steps, at)
            val e = (i.ease as Motion.Ease.Table).e
            assertEquals(2389, e[slow - 1], "$at: the squeeze slows to the quarter (W 160)")
            for (k in slow until slow + hold) assertEquals(e[slow - 1], e[k], "$at: the hold is flat (the quiver)")
            assertEquals(4096, e.last(), at)
            assertEquals(Rect(0, 176 - 32, 64, 64), t1.areaL, "$at: the burst's box"); assertTrue(t1.backdrop is Motion.Backdrop.None, at)
            assertTrue(t1.segments[0].verb == Motion.WAIT && t1.segments[0].steps == slow + hold + launch, "$at: it waits out the move")
            val d = t1.segments[1]
            assertTrue(d.verb == Motion.DRAW && d.source is Motion.Source.Record && (d.source as Motion.Source.Record).off4 == burst.off4, "$at: the block's burst")
            assertTrue(d.opt == 0x10 && d.w0 == 16 && d.w1 == 56 && d.h0 == 16 && d.h1 == 56 && d.lvl0 == 15 && d.lvl1 == 0 && d.steps == pop, "$at: the burst's draw")
            if (t.outSteps == 8) assertEquals(listOf(9, 2, 3, 6), listOf(slow, hold, launch, pop))
        }
        // the slowing squeeze starts at the out half's last speed (8 + 20 at 640: 64 px a step, p = 2.57; modeled)
        val e = (buildT(Transitions.Effect.SQUEEZEPOP, false, area, Transitions.Timing(20, 21, outSteps = 8), 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT)
            .inn.tracks[0].segments[0].ease as Motion.Ease.Table).e
        val first = 384 * e[0] / 4096.0
        assertTrue(first in 54.0..74.0, "the in half's first step moves $first px (the out half ends at 64 a step)")
    }

    /** §12.12's Shatter, as built at 450 ms under `Auto` (6 + 22 steps at P 16, its step 9.8 / 12.9 ms at 352 / 480, modeled):
     *  each half one PIECES layer old model 3 track over the area, backdrop none, the grid 8 × 6, A 96, B 24, edges at
     *  the crack level 15 then 5, one seed (h0, opt bit 7 clear). Out: f0 = f1 = 0, linear, stagger 4 over n′ = 2, m 31,
     *  `src` level 0. In: f 0 → 4096 on a gravity table of n′ = 12, stagger 10, m 2, dy the area's height, dxL 1,024, x
     *  the area's centre, `src` 0x10 with r = 4. */
    @Test
    fun shattersHalvesAreSection12_12s_AK2b() {
        for (h in listOf(352, 480)) {
            val area = Rect(0, 0, Geometry.PANEL_W, h)
            assertEquals(if (h == 352) 9.8 else 12.9, Transitions.stepMs(Transitions.Effect.SHATTER, area), 1e-9, "the step at $h (modeled)")
            val t = Transitions.timingFor(Transitions.Effect.SHATTER, 450, 0, area)
            assertEquals(Transitions.Timing(22, 16, outSteps = 6), t, "§12.12's 6 + 22 at P 16 at $h")
            val b = buildT(Transitions.Effect.SHATTER, false, area, t, 1024, wm.damage.core.wire.CfwModes.TRANSITION_SLOT, seed = 0x1D2C3)
            val at = "at $h"
            assertTrue(b.out.own && !b.out.land && b.inn.own && b.inn.land, at)
            val (o, i) = listOf(b.out, b.inn).map { p -> p.tracks.single().also { assertTrue(it.backdrop is Motion.Backdrop.None && it.areaL == area, at) }.segments.single() }
            for (sg in listOf(o, i)) {
                assertTrue(sg.verb == Motion.PIECES && sg.kind == Motion.LAYER_OLD && sg.aux1 and 3 == Motion.FALL && sg.aux1 and Motion.FALL_EDGES != 0, "$at: model 3 layer old with edges")
                assertEquals(8 or (6 shl 8), sg.aux0, "$at: the grid 8 × 6")
                assertEquals(96 or (15 shl 8) or (5 shl 12), sg.h1, "$at: A 96, crack 15, edge 5")
                assertEquals(24, sg.y, "$at: B 24")
                assertEquals(0xD2C3, sg.h0, "$at: the act's seed, both halves"); assertEquals(0, sg.opt and 0x80, "$at: opt bit 7")
            }
            assertTrue(o.steps == 6 && o.aux1 shr 8 == 4 && (o.aux1 shr 2) and 31 == 31 && o.w0 == 0 && o.w1 == 0 && o.src == 0 && o.ease == Motion.Ease.Linear,
                "$at: the out half — 6 steps, stagger 4, m 31, still, level 0, linear")
            assertTrue(i.steps == 22 && i.aux1 shr 8 == 10 && (i.aux1 shr 2) and 31 == 2 && i.w0 == 0 && i.w1 == 4096, "$at: the in half — 22 steps, stagger 10, m 2, 0 → 4096")
            assertTrue(i.dy == h && i.dxL == 1024 && i.xL == 320, "$at: dy ${i.dy}, dxL ${i.dxL}, x ${i.xL}")
            assertEquals(Motion.VACATE_NEW or (4 shl 8), i.src, "$at: `new` at rest, its ramp 4")
            assertEquals((1..12).map { 4096 * it * it / 144 }, (i.ease as Motion.Ease.Table).e.toList(), "$at: the gravity table over n′ = 12")
        }
        // the form at other counts (modeled): 4 of 6 and 10 of 22, n′ ≥ 1
        assertEquals(listOf(1, 2, 3, 3, 4, 5, 7), listOf(2, 3, 4, 5, 6, 8, 11).map { Transitions.shatterStagger(it, Transitions.SHATTER_OUT_STAGGER) })
        assertEquals(listOf(0, 1, 4, 5, 10, 18), listOf(1, 2, 8, 11, 22, 40).map { Transitions.shatterStagger(it, Transitions.SHATTER_IN_STAGGER) })
    }
}
