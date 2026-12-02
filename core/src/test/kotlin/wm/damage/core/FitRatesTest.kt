package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.motion.ScrollEffects
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.wire.CfwModes

/**
 * Stage FIT (decisions D7; TX-spec §0.2): the fast DRAW path's cell term ([ListStaging.FAST_US_PER_CELL]) and rain term
 * ([ListStaging.FAST_US_PER_RAIN_CELL]) against the step times his glasses reported — RIGHT's notify 114, field 9: an
 * instance's longest step-drawing time (`FIRMWARE.md` §5.8). Every figure below is measured on his glasses; what the fit
 * gives from them is modeled. Each term's pin fails when its constant is set under the measured figure it names.
 */
class FitRatesTest {
    /** M0, the text-rate probe (2026-11-30, height 352; measured): 389 cells, five plays a program — B0 one cell, B3 the
     *  389 cells inside the area with their boxes filled at level 0 (a glyph drawn and a box filled, as a Scramble cell
     *  and a lit rain cell are). */
    private val m0Cells = 389
    private val b0Us = intArrayOf(645, 650, 645, 646, 646)
    private val b3Us = intArrayOf(13485, 13474, 13479, 13476, 13479)

    /** Main at 352 on 2026-11-27 (measured): the longest step of Matrix's 17 plays and of Scramble's 15 — and the periods
     *  their stagings were given that day with the terms then in force (65 µs a rain cell, 58 a cell): P 35 and P 39. */
    private val matrixMaxUs = 16_844
    private val scrambleMaxUs = 23_256
    private val matrixP1127 = 35
    private val scrambleP1127 = 39
    private val rainUs1127 = 65.0
    private val cellUs1127 = 58.0

    /** A cell's term as M0's formula takes it ((B3 − B0) / 389, `private/build087/M0-result.md`): B0's shortest play and
     *  the term for each of B3's cells never under B3's longest play. */
    private fun predictsB3(termUs: Double): Boolean = b0Us.min() + termUs * m0Cells >= b3Us.max()

    @Test
    fun theCellTermCoversACellAsHisGlassesDrewIt_FIT() {
        assertTrue(predictsB3(ListStaging.FAST_US_PER_CELL), "the cell term ${ListStaging.FAST_US_PER_CELL} µs: B0 ${b0Us.min()} µs + " +
            "$m0Cells cells at it = ${"%.0f".format(b0Us.min() + ListStaging.FAST_US_PER_CELL * m0Cells)} µs, under B3's longest step ${b3Us.max()} µs")
    }

    @Test
    fun theRainTermCoversACellAsHisGlassesDrewIt_FIT() {
        assertTrue(predictsB3(ListStaging.FAST_US_PER_RAIN_CELL), "the rain term ${ListStaging.FAST_US_PER_RAIN_CELL} µs: B0 ${b0Us.min()} µs + " +
            "$m0Cells cells at it = ${"%.0f".format(b0Us.min() + ListStaging.FAST_US_PER_RAIN_CELL * m0Cells)} µs, under B3's longest step ${b3Us.max()} µs")
    }

    private val cache = CfwModes.CACHE2_MAX_RIDERS
    private val rig by lazy { MainLocalCheck.MainRig(NoisyText(), 352, MainLocalCheck.sampleRows(), cached = true) }
    private fun staged(e: ScrollEffect) = rig.staging(cache, CfwModes.mainRegion(cache, true), ListStaging.ScrollMotion(300, 0, e), stage5 = true)
    private val auto300 = ListStaging.ScrollMotion(300, 0)
    private fun words(pt: Pair<Int, Int>) = "P ${pt.first} (${"%.1f".format(pt.first * 1000.0 / 1024)} ms) T ${pt.second}"

    /** Matrix's fit holds no term of Main's text (its area, its walk and its rain cells are the layout's), so the rig's
     *  staging at 352 is his: the terms of 11-27 give his P 35 back. */
    @Test
    fun mainsMatrixAt352FitsTheLongestStepHisGlassesMeasured_FIT() {
        val ms = staged(ScrollEffect.MATRIX)
        assertEquals(ScrollEffect.MATRIX, ms.recordEffect, "Matrix's records staged at 352: ${ms.plays}")
        val l = ms.layout
        val rain = ScrollEffects.rainCells(ScrollEffect.MATRIX, l)
        val base = ListStaging.fastStepMs(ScrollEffects.areaPx(ScrollEffect.MATRIX, l, ms.listD, ms.bandD), ScrollEffects.walkBytes(ScrollEffect.MATRIX, l))
        val fit = base + ListStaging.FAST_US_PER_RAIN_CELL * rain / 1000.0
        val old = base + rainUs1127 * rain / 1000.0
        assertEquals(ListStaging.timingOf(fit, auto300), ms.period to ms.t, "the staging takes this fit")
        assertEquals(matrixP1127, ListStaging.timingOf(old, auto300).first, "the 11-27 terms give the period his staging had")
        assertTrue(fit * 1000 >= matrixMaxUs, "Matrix at 352: the fit ${"%.2f".format(fit)} ms under the longest step measured, $matrixMaxUs µs")
        println("FIT Matrix at 352 (modeled from the measured terms): ${"%.2f".format(base)} ms without the rain + $rain lit cells; " +
            "the fit ${"%.2f".format(old)} → ${"%.2f".format(fit)} ms, ${words(ListStaging.timingOf(old, auto300))} → ${words(ms.period to ms.t)} at 300 ms Auto; " +
            "longest step measured $matrixMaxUs µs")
    }

    /** Scramble's cell count is Main's text: his rows' is known only through the period his staging was given on 11-27
     *  (P 39 with 58 µs a cell), so the pin takes the FEWEST cells that period allows — the fit at least the longest step
     *  measured at every count his staging can have held. */
    @Test
    fun mainsScrambleAt352FitsTheLongestStepHisGlassesMeasured_FIT() {
        val ms = staged(ScrollEffect.SCRAMBLE)
        assertEquals(ScrollEffect.SCRAMBLE, ms.recordEffect, "Scramble's records staged at 352: ${ms.plays}")
        val l = ms.layout
        val base = ListStaging.fastStepMs(ScrollEffects.areaPx(ScrollEffect.SCRAMBLE, l, ms.listD, ms.bandD), ScrollEffects.walkBytes(ScrollEffect.SCRAMBLE, l))
        fun fit(cells: Int, us: Double) = base + us * cells / 1000.0
        val his = (0..4000).filter { ListStaging.timingOf(fit(it, cellUs1127), auto300).first == scrambleP1127 }
        assertTrue(his.isNotEmpty(), "a cell count that gives P $scrambleP1127 with $cellUs1127 µs a cell over ${"%.2f".format(base)} ms")
        val least = his.first()
        assertTrue(fit(least, ListStaging.FAST_US_PER_CELL) * 1000 >= scrambleMaxUs,
            "Scramble at 352 with $least cells a step: the fit ${"%.2f".format(fit(least, ListStaging.FAST_US_PER_CELL))} ms under the longest step measured, $scrambleMaxUs µs")
        println("FIT Scramble at 352 (modeled from the measured terms): ${"%.2f".format(base)} ms without the cells; his staging " +
            "${his.first()}..${his.last()} cells a step (P $scrambleP1127 at $cellUs1127 µs a cell): the fit " +
            "${"%.2f".format(fit(his.first(), cellUs1127))}..${"%.2f".format(fit(his.last(), cellUs1127))} → " +
            "${"%.2f".format(fit(his.first(), ListStaging.FAST_US_PER_CELL))}..${"%.2f".format(fit(his.last(), ListStaging.FAST_US_PER_CELL))} ms, " +
            "${words(ListStaging.timingOf(fit(his.first(), cellUs1127), auto300))} → " +
            his.map { words(ListStaging.timingOf(fit(it, ListStaging.FAST_US_PER_CELL), auto300)) }.distinct().joinToString(" or ") +
            " at 300 ms Auto; longest step measured $scrambleMaxUs µs")
    }
}
