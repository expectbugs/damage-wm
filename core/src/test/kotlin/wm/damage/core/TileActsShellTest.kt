package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.motion.TilePick
import wm.damage.core.motion.Transitions.Tier
import wm.damage.core.shell.Notifications
import wm.damage.core.shell.ShellSettings
import wm.damage.core.transport.Arm

/**
 * Swarm, Dust and Hologram as the shell plays them, on [TransitionShellTest.Rig] — the shell over the firmware model — with
 * DamageCaps bit 18 and without. Context for the reader: Adam's own glasses on his own firmware fork; no device.
 */
class TileActsShellTest {
    private val withBit = 0x17fdff

    /** One effect a tier, checked alone. */
    private fun tiers(select: String, back: String, lock: String): (ShellSettings) -> ShellSettings = { s ->
        s.withTier(Tier.SELECT, effects = listOf(select)).withTier(Tier.BACK, effects = listOf(back)).withTier(Tier.LOCK, effects = listOf(lock)) }

    /** [act], waited for: the run that played, with both lenses' panels at its out PLAY and at its end. */
    private class Played(val pick: TilePick, val sb: List<Int>, val old: Map<Arm, Gray8>, val new: Map<Arm, Gray8>, val records: List<wm.damage.core.motion.Motion.TileRecord>)
    private suspend fun played(r: TransitionShellTest.Rig, what: String, act: () -> Unit): Played {
        val before = r.notes("transition").count { it.startsWith("owed: ") }
        val old = java.util.concurrent.ConcurrentHashMap<Arm, Gray8>()
        var built: wm.damage.core.motion.Transitions.Built? = null
        // the first image a lens is handed for the run is its records' write, right before the out PLAY: what the panel holds
        // then is what the out PLAY takes its tiles from
        r.onImage = { a, _ -> r.shell.transition?.let { t -> if (!old.containsKey(a)) { built = t.built; old[a] = r.panel(a == Arm.LEFT) } } }
        act()
        r.until({ "$what is owed: ${r.notes("transition")}" }) { r.notes("transition").count { it.startsWith("owed: ") } > before }
        r.until("$what ends") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
        r.settle(what)
        r.onImage = null
        r.assertOracle(what)
        val b = built!!
        val recs = listOf(b.out, b.inn).map { it.tracks.single().segments.single().tiles!! }
        return Played(b.tiles!!, recs.map { it.sb }, old, Arm.entries.associateWith { r.panel(it == Arm.LEFT) }, recs)
    }

    /** The specks each step of [p] draws on the glasses' own two pictures fit the `sb` it carried, on both lenses — and the
     *  count is the one those two pictures give, with [unpainted] counted as lit: the shell counted what the glasses show. */
    private fun holdsItsSpecks(what: String, p: Played, unpainted: List<Rect>) {
        assertEquals(2, p.old.size, what)
        val again = TilePick.of(p.pick.effect, p.pick.reversed, p.pick.area, 450, 10, p.pick.seed, Arm.entries.map { TilePick.Lens(p.old.getValue(it), p.new.getValue(it), unpainted) })
        assertEquals(listOf(again.tw, again.th, again.timing, again.specks, again.sb), p.pick.let { listOf(it.tw, it.th, it.timing, it.specks, it.sb) },
            "$what: the pick over the glasses' own pictures: ${again.describe()} / ${p.pick.describe()}")
        assertEquals(unpainted.isNotEmpty() && p.pick.effect != wm.damage.core.motion.Transitions.Effect.DUST, p.pick.specks > p.pick.shown, "$what: the rows not painted yet: ${p.pick.describe()}")
        for (a in Arm.entries) {
            val (out, inn) = p.records.map { TileOracle(it, p.pick.seed, p.pick.area) }
            val o = out.litIn(p.old.getValue(a)); val n = out.litIn(p.new.getValue(a)); val t = p.pick.timing
            val most = maxOf((1..t.outSteps).maxOf { out.drawn(it, o, n) }, (t.outSteps + 1 until t.outSteps + t.steps).maxOf { inn.drawn(it, o, n) })
            assertTrue(most <= p.pick.specks && p.sb.all { it == p.pick.sb && it >= most }, "$what on $a: $most specks a step on the glasses' pictures; ${p.pick.describe()}")
        }
    }

    /** The two bars' rows at 352, painted after the act. */
    private val bars = listOf(Rect(0, 0, 640, 34), Rect(0, 322, 640, 30))

    /** The tiles of the two bars' rows at 352 on the pick's grid: 34 rows at the top, 30 at the bottom. */
    private fun barTiles(p: TilePick) = (640 / p.tw) * ((34 + p.th - 1) / p.th + (30 + p.th - 1) / p.th)

    /**
     * Each act end to end with bit 18: Select, Back, entering the silent clock and leaving it — the journal's line says the
     * grid, the count, `sb` and the share; the act lands the arriving frame on both lenses; and the specks its steps draw on
     * the glasses' own pictures are at most the count. Back and leaving the clock play Dust's reversed form and the other
     * two's one form, and the act's line calls only Dust's reversed.
     */
    @Test
    fun theThreePlayAtEveryTierWithBit18(): Unit = virtualTest {
        for ((e, back) in listOf("Swarm" to "Swarm", "Dust" to "Dust reversed", "Hologram" to "Hologram")) TransitionShellTest.Rig(features = withBit, stage = 5).let { r -> try {
            r.up(tiers(e.lowercase(), e.lowercase(), e.lowercase()))
            val select = played(r, "Select $e") { r.tap() }
            val backed = played(r, "Back $e") { r.doubleTap() }
            val lock = played(r, "Lock $e") { r.doubleTap() }
            val leave = played(r, "leaving the clock, $e") { r.doubleTap() }
            for ((what, p) in listOf("Select" to select, "Back" to backed, "leaving" to leave)) holdsItsSpecks("$what $e", p, bars)
            holdsItsSpecks("Lock $e", lock, emptyList())
            val owed = r.notes("transition").filter { it.startsWith("owed: ") }
            assertEquals(listOf("Select $e", "Back $back", "Lock $e", "Lock $back"), owed.map { it.substringAfter("owed: ").substringBefore(" over ") })
            for (o in owed) assertTrue(Regex("grid \\d×\\d, \\d+ tiles lit, at most \\d+ specks a step, \\d+ with what is not painted yet, under sb \\d+, a step [\\d.]+ ms \\(modeled\\), " +
                "\\d+ % of the step budget, picked in [\\d.]+ ms; tags").containsMatchIn(o), o)
            assertTrue(r.notes("transition").none { "refused" in it || "left out" in it }, "${r.notes("transition")}")
            assertEquals(listOf(false, true, false, true), listOf(select, backed, lock, leave).map { it.pick.reversed }, "the direction asked for")
            // the two bars are painted after the act, so their rows count as lit in `sb` — not on the silent clock — and not in the step's time
            for (p in listOf(select, backed, leave)) assertTrue(p.pick.litTiles < barTiles(p.pick), "$e: ${p.pick.describe()}")
            assertTrue(select.pick.seed != backed.pick.seed, "a seed an act")
        } finally { r.close() } }
    }

    /** What a notice box covers counts as lit: the box is lifted for the act and the arriving screen shows under it. */
    @Test
    fun whatANoticeBoxCoversCountsAsLit(): Unit = virtualTest {
        TransitionShellTest.Rig(features = withBit, stage = 5).let { r -> try {
            r.up(tiers("hologram", "hologram", "hologram"))
            val plain = played(r, "Select") { r.tap() }.pick
            played(r, "Back") { r.doubleTap() }
            r.shell.postNotice(Notifications.Notice("SMS · test", "n1", "a message", "12:00"))
            r.until("the box is up") { r.onLoop { r.shell.notificationsUpForTest() } }
            val box: Rect = r.onLoop { r.shell.notifications.surface.fullRect(r.shell.notifications.current!!, r.shell.layout, silent = false) }
            r.until("the box holds still") { r.onLoop { r.shell.notifications.active } }
            val under = played(r, "Select under a box") { r.tap() }
            val shift = r.onLoop { r.shell.comp.planes.maxOf { kotlin.math.abs(it.disparity) } }
            holdsItsSpecks("Select under a box", under, bars + Rect(box.x - shift, box.y, box.w + 2 * shift, box.h))
            assertEquals(plain.tw to plain.th, under.pick.tw to under.pick.th)
            assertTrue(under.pick.specks > plain.specks, "box $box: ${under.pick.describe()} against ${plain.describe()}")
        } finally { r.close() } }
    }

    /** Without bit 18 each leaves the act's pick with its reason, the tier's default plays, and the checks stay stored; a
     *  half past the share of the step budget leaves the pick too, and what else is checked plays. */
    @Test
    fun anActThatCannotPlayThemSaysWhyAndPlaysAnother(): Unit = virtualTest {
        TransitionShellTest.Rig(features = 0x13fdff, stage = 5).let { r -> try {
            r.up { s -> s.withTier(Tier.SELECT, effects = listOf("swarm", "dust", "hologram")) }
            r.tap()
            r.until("the act ends") { r.notes("transition").any { it.startsWith("owed: ") } && r.onLoop { r.shell.transitionPhaseForTest() } == null }
            r.settle("Select")
            val n = r.notes("transition")
            for (e in listOf("Swarm", "Dust", "Hologram")) assertTrue(n.any { it.startsWith("left out of this act's pick: ") &&
                "$e (not offered: it needs DamageCaps bit 18, this session reports 0x13fdff)" in it }, "$n")
            assertTrue(n.any { it.startsWith("owed: Select Depth") }, "the default plays: $n")
            assertEquals(listOf("swarm", "dust", "hologram"), r.onLoop { r.shell.settings.effectsOf(Tier.SELECT) }, "the stored checks")
        } finally { r.close() } }
        TransitionShellTest.Rig(features = withBit, stage = 5).let { r -> try {
            r.up { s -> s.withTier(Tier.SELECT, effects = listOf("swarm", "warp")) }
            r.shell.transitionRandom = object : java.util.Random() { override fun nextInt(bound: Int) = 0 }        // the first checked
            r.shell.transitionShareForTest = 1
            r.tap()
            r.until("the act ends") { r.notes("transition").any { it.startsWith("owed: ") } && r.onLoop { r.shell.transitionPhaseForTest() } == null }
            r.settle("Select")
            val n = r.notes("transition")
            assertTrue(n.any { it.startsWith("left out of this act's pick: Swarm (a half costs ") && it.endsWith("Select Warp plays") }, "$n")
            assertTrue(n.any { it.startsWith("owed: Select Warp over") }, "$n")
        } finally { r.close() } }
    }

    /** What the shell counts for the arriving screen is what the compositor's next frame puts on each lens, under the plane
     *  map: near and far planes, their shifts to either side and the black left where a plane moved away. */
    @Test
    fun theArrivingPictureIsTheOneTheFramePuts() {
        val c = wm.damage.core.comp.Compositor()
        val rnd = java.util.Random(4)
        for (y in 0 until 480 step 4) for (x in 0 until 640 step 8) c.composed.fillRect(Rect(x, y, 8, 4), 17 * rnd.nextInt(16))
        c.planes = listOf(wm.damage.core.comp.Compositor.PlaneRegion(Rect(16, 0, 608, 352), 8), wm.damage.core.comp.Compositor.PlaneRegion(Rect(200, 100, 240, 80), -4),
            wm.damage.core.comp.Compositor.PlaneRegion(Rect(300, 160, 200, 60), 12))
        val early = listOf(true, false).map { c.arrivingLens(it) }
        assertTrue(!early[0].pix.contentEquals(c.truthForTest(true).pix), "nothing was assembled yet")
        // the first flush is the bare keyframe, the next ones draw the frame
        c.damage(Rect(0, 0, 640, 480)); repeat(3) { c.assembleFlush(8) }
        for ((i, left) in listOf(true, false).withIndex()) assertTrue(early[i].pix.contentEquals(c.truthForTest(left).pix), "lens ${if (left) "LEFT" else "RIGHT"}")
    }
}
