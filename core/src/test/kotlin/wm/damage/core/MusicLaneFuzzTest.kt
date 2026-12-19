package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import wm.damage.core.shell.WindowLanes
import wm.damage.core.transport.Arm

/**
 * Music's motion update, stage L (`private/build085/MM-lean-spec.md` §5): the held lanes' chain against the firmware
 * model on one virtual clock ([LaneRig]) — the scripted chain, then a seeded walk of the cancel envelope at three
 * timings (the fuzz's short motion, his stage-4 period, the bar's own: T 255 at P 128).
 *
 * What every sequence must hold: no lane instance open on either lens once the release that ended its chain has landed
 * (unless a newer chain opened it); every stretch RIGHT says drew its last step was drawn or folded whole (drawn + folded
 * = T: no seam lost); a notice's timer is never closed by a lane; no chain starts in the pump that ended one (that
 * pump's frame writes the ended chain's cells holding nothing); none starts while the song's place stands still though it
 * plays (a stall: the window's own rule, the second review's finding 3) once a pump has seen it stand; and with nothing in
 * the way the chain runs again. The
 * rig's frames apply the transport's CLOSE rule with the slots the chain holds (`FlushRequest.held`), and its time text
 * each second reaches Now Playing's bar as the transport reads a glyph run.
 */
class MusicLaneFuzzTest {

    /** Stage S adds SCOPE: Music Mode's Scope lane at P 34 and the T its room gives, a new area written at every link
     *  (the ring of three) — its layout event switches the visualizer to Bars and back. Stage L2 adds SCOPEBAR: Scope with
     *  the card's bar, two lanes under the pass-through over their box (the notice clear of the lane is clear of the box).
     *  Stage W adds WIPE and WIPEBAR: the lyric line alone and under the card's bar, each stretch as long as its lines (T 120
     *  here paces the events). Stage V1a adds BARS and MIRRORBAR: Bars alone (8 bars) and Mirror bars under the card's bar (6),
     *  each stretch the engine's 255 steps, a new area at every link. Stage V1aF adds WIPEBARS: the Wipe beside the card's bar
     *  and 5 bars, its lines decided once each — beside the bars, on the Wipe's own set (the strip the phone's) or none (the
     *  bars' own set): the walk's standing checks cover each switch. Stage V1b adds METERBAR and METERWIPE: Meter under the card's
     *  bar (7 tracks) and beside the Wipe and the card's bar (8), its lines decided as the bars' are. Stage V1c adds PULSEBAR and
     *  PULSEWIPE: Pulse under the card's bar (4 tracks) and beside the Wipe and the card's bar (5), the same way. Stage V2a adds
     *  DEPTHBAR and DEPTHWIPE: Depth spectrum under the card's bar (5 tracks) and beside the Wipe and the card's bar (6). RINGBAR
     *  and RINGWIPE: the speaker ring under the card's bar (3 tracks) and beside the Wipe and the card's bar (4), the same way. RAINBAR
     *  and RAINWIPE: Rain in tempo under the card's bar (3 tracks; each stretch ending where the rain is drained, so of its own
     *  length up to 255) and beside the Wipe and the card's bar (4), the same way. */
    enum class Timing(val period: Int, val steps: Int) { DEFAULT(16, 3), STAGE4(46, 6), BAR(128, 255), SCOPE(34, LaneRig.SCOPE_T), SCOPEBAR(34, LaneRig.SCOPE_BAR_T), WIPE(34, 120), WIPEBAR(34, 120),
        BARS(34, 255), MIRRORBAR(34, 255), WIPEBARS(34, 120), METERBAR(34, 255), METERWIPE(34, 120), PULSEBAR(34, 255), PULSEWIPE(34, 120),
        DEPTHBAR(34, 255), DEPTHWIPE(34, 120), RINGBAR(34, 255), RINGWIPE(34, 120), RAINBAR(34, 255), RAINWIPE(34, 120) }

    private fun lenMs(t: Timing) = t.steps * t.period * 1000L / 1024

    // ------------------------------------------------------------------------------------------------ scripted
    /** The chain: its area written and proven, a PLAY in slot 0, PLAY-AFTERs into slots 1, 0, 1 … each sent with half
     *  the drawing stretch left, every stretch drawn whole and none late; the bar's program written once. */
    @Test
    fun aChainOfStretchesPlaysOnTheLensClockWithOneWriteAndPlayAftersOnly() {
        val t = Timing.STAGE4
        val r = LaneRig(1, t.period, t.steps, fixed = true)
        r.pump()
        r.runUntil(r.nowMs + 8 * lenMs(t) + 500)
        val lane = r.sent
        assertTrue(lane.size >= 8, "a stretch a stretch's length: ${lane.size} — ${r.notes.takeLast(6)}")
        assertEquals(0L, lane[0][3], "the first is a PLAY")
        assertTrue(lane.drop(1).all { it[3] == 1L }, "the rest are PLAY-AFTERs: ${lane.map { it[3] }}")
        assertEquals(lane.indices.map { (it % 2).toLong() }, lane.map { it[1] }, "slots 0 and 1 in turn")
        val drew = r.bodies.filter { it[1] and 0xF000 == WindowLanes.TAG && it[2] == 0 }
        assertTrue(drew.size >= 6, "RIGHT said ${drew.size} stretches drew their last step")
        for (b in drew) assertEquals(t.steps, b[3] + b[4], "drawn + folded = T for tag 0x%04x".format(b[1]))
        assertTrue(r.bodies.none { it[1] and 0xF000 == WindowLanes.TAG && it[2] != 0 }, "no lane stretch closed or refused: ${r.bodies.map { it.toList() }}")
        assertEquals(1, r.notes.count { "written for its programs" in it }, "one area written: ${r.notes}")
        assertTrue(r.notes.none { "ends" in it }, "the chain never ended: ${r.notes.filter { "ends" in it }}")
        // the seams: each PLAY-AFTER went with half the stretch before it left (sent at start + T·P / 2)
        for (i in 2 until lane.size) {
            val gap = lane[i][2] - lane[i - 1][2]
            assertTrue(kotlin.math.abs(gap - lenMs(t)) <= 60, "stretch ${i + 1} went ${gap} ms after the one before, a stretch is ${lenMs(t)} ms")
        }
    }

    /** A seek, a pause, a track change: the chain ends at once, its owners closed by the frame that rewrites the lane,
     *  and the next starts from the song's new place (a seek reuses the written area: the same song, the same bytes). */
    @Test
    fun aChangedKeyEndsTheChainAndTheNextStartsFromTheNewPlace() {
        val t = Timing.STAGE4
        val r = LaneRig(2, t.period, t.steps, fixed = true)
        r.pump(); r.runUntil(r.nowMs + 2 * lenMs(t))
        val before = r.sent.size
        r.seek(30_000)
        assertTrue(r.notes.any { "its key changed" in it }, "the chain ended at the seek: ${r.notes.takeLast(3)}")
        r.runUntil(r.nowMs + 200)
        assertTrue(r.sent.size > before, "a new chain started: ${r.notes.takeLast(4)}")
        assertEquals(0L, r.sent[before][3], "with a PLAY")
        assertEquals(1, r.notes.count { "written for its programs" in it }, "the seek wrote nothing: ${r.notes}")
        r.pause(); r.runUntil(r.nowMs + 200)
        assertEquals(emptyList(), r.laneTagsOpen(), "paused: nothing of the chain open on either lens")
        r.play(); r.track(); r.runUntil(r.nowMs + 300)
        assertEquals(2, r.notes.count { "written for its programs" in it }, "a new song: its program in the next area: ${r.notes}")
        r.runUntil(r.nowMs + lenMs(t))
        assertTrue(r.lanes.open && r.laneTagsOpen().isNotEmpty(), "running again")
    }

    /** Three strikes (here: RIGHT refusing every PLAY with EFFECTS disarmed under it) and the lanes are off for the
     *  session, said once; a session start lifts it. */
    @Test
    fun threeRefusalsTurnTheLanesOffForTheSession() {
        val t = Timing.DEFAULT
        val r = LaneRig(3, t.period, t.steps, fixed = true)
        for (a in Arm.entries) r.sim.conformanceControl(a, wm.damage.core.wire.DamageMsg.OP_FLAGS_SET, 0x3C, r.tick())   // EFFECTS clear
        r.pump(); r.runUntil(r.nowMs + 3_000)
        assertTrue(r.lanes.off != null, "off after three strikes: ${r.notes}")
        assertEquals(1, r.notes.count { "off for this session" in it }, "said once")
        val sends = r.sent.size
        r.runUntil(r.nowMs + 2_000)
        assertEquals(sends, r.sent.size, "nothing more sent while off")
        r.session()
        r.runUntil(r.nowMs + 1_000)
        assertTrue(r.lanes.off == null && r.lanes.open, "a session start lifts it: ${r.notes.takeLast(3)}")
    }

    /** The chain ended on the glasses with RIGHT's body lost on the way: only the mirror can tell — the chain starts again
     *  (and nothing of the ended one stays open). */
    @Test
    fun aChainEndedOnTheGlassesWithNoWordStartsAgainFromTheMirror() {
        val t = Timing.STAGE4
        val r = LaneRig(5, t.period, t.steps, fixed = true)
        r.pump(); r.runUntil(r.nowMs + 2 * lenMs(t))
        val sent = r.sent.size
        r.dropBodies = true
        r.foreignClose()
        r.runUntil(r.nowMs + 200)
        r.dropBodies = false
        r.runUntil(r.nowMs + lenMs(t))
        assertTrue(r.notes.any { "the mirror holds it open no longer" in it }, "the mirror told it: ${r.notes.takeLast(4)}")
        assertTrue(r.sent.drop(sent).any { it[3] == 0L }, "a new chain's PLAY went: ${r.notes.takeLast(4)}")
        assertTrue(r.lanes.open && r.laneTagsOpen().isNotEmpty(), "running again")
    }

    /** A PLAY-AFTER that lands after its stretch was due (a stalled link) would show the past: the chain starts again. */
    @Test
    fun aLatePlayAfterRestartsTheChain() {
        val t = Timing.STAGE4
        val r = LaneRig(4, t.period, t.steps, fixed = true)
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.runUntil(r.nowMs + 120)                      // the PLAY has landed; the next message is its first PLAY-AFTER
        r.upExtraNext = lenMs(t) + 200                 // which is held on the way past its stretch's start
        r.runUntil(r.nowMs + 3 * lenMs(t))
        assertTrue(r.notes.any { "landed" in it && "after its step 1 was due" in it }, "said late: ${r.notes}")
        assertTrue(r.lanes.open, "running again")
    }

    /** Now Playing → Music Mode → Now Playing at four phases of a stretch (the first review's finding 1, `MM-decisions.md`
     *  "Stage L, review pass 1" item 1): back at Now Playing its area is still written and proven, so its chain starts at
     *  once — after the frame that writes the ended chain's cells, which holds nothing, so the transport CLOSEs both of
     *  that chain's instances (the one waiting in slot 1 sits where the new bar's PLAY does not reach). */
    @Test
    fun aChainEndedForAnotherLayoutIsClosedBeforeTheNextStarts() = visits(split = false)

    /** The same where the frame that writes the ended chain's cells is a later one (a frame the budget cut): no chain
     *  starts while they are unwritten. */
    @Test
    fun aChainEndedForAnotherLayoutIsClosedEvenWhenALaterFrameWritesItsCells() = visits(split = true)

    private fun visits(split: Boolean) {
        // the bar's period with 3.75-s stretches: an ended chain's instance in slot 1 would stay until the next chain's
        // first PLAY-AFTER into that slot, half a stretch on — the check comes well before
        val period = 128; val steps = 30
        val len = steps * period * 1000L / 1024
        for (k in 0 until 4) {
            val r = LaneRig(21L + k, period, steps, fixed = true)
            r.pump(); r.runUntil(r.nowMs + 2 * len)
            // Music Mode: its area written, its chain's second stretch drawing in slot 1 at each phase
            r.layout(); r.runUntil(r.nowMs + len + 400 + k * len / 5)
            assertTrue(r.lanes.open && r.laneTagsOpen().isNotEmpty(), "phase $k: Music Mode's chain runs — ${r.notes.takeLast(4)}")
            val sent = r.sent.size
            r.splitNext = split
            r.layout()
            r.runUntil(r.nowMs + 300)
            assertEquals(2, r.notes.count { "written for its programs" in it }, "phase $k: Now Playing's area was used again: ${r.notes}")
            assertTrue(r.sent.drop(sent).any { it[3] == 0L }, "phase $k: Now Playing's chain started again — ${r.notes.takeLast(4)}")
            val left = r.laneTagsOpen().filter { it in r.endedTagsNow() }
            assertEquals(emptyList(), left.map { "0x%04x".format(it) }, "phase $k: the ended chain's instances are closed — ${r.notes.takeLast(5)}; delivered ${r.log.toList().takeLast(8)}")
            assertEquals(0, r.startsInTheEndingPump, "phase $k: a chain started in the pump that ended one")
        }
    }

    /** A chain dropped by a reset that is not a session start (another writer touched the cache, no keyframe after it)
     *  releases its cells as every other end does, so the cells the hold grew with them are written (finding 4). */
    @Test
    fun aResetReleasesTheOpenChainsCells() {
        val t = Timing.STAGE4
        val r = LaneRig(6, t.period, t.steps, fixed = true)
        r.pump(); r.runUntil(r.nowMs + 2 * lenMs(t))
        val areas = r.lanes.hold
        assertTrue(r.lanes.open && areas.isNotEmpty(), "a chain open: ${r.notes.takeLast(3)}")
        r.lanes.reset("another writer touched the cache")
        assertEquals(areas, r.lanes.takeRelease(), "the dropped chain's cells are released")
    }

    /** The stall rule (`MusicMotion.StillPlace`, the second review's finding 3) counts from where the place stopped: a
     *  pump a second after the last finds the place moved 100 ms and then still — 900 ms of stall, seen at once (the
     *  song's zero has grown as much, and a paint then would restart the chain on it). Two samples in one ms keep the
     *  watch; a place a little slower than the clock, a seek back and a resume are no stall. */
    @Test
    fun aStallIsCountedFromWhereThePlaceStopped() {
        val s = wm.damage.core.windows.music.MusicMotion.StillPlace(250)
        assertTrue(!s.stalled(1_000, true, 10_000) && !s.stalled(2_000, true, 11_000), "playing")
        assertTrue(s.stalled(3_000, true, 11_100), "moved 100 ms in a second, then stood: 900 ms of stall")
        assertTrue(s.stalled(3_000, true, 11_100) && s.stalled(3_400, true, 11_100), "still, in one ms and after")
        assertTrue(!s.stalled(4_400, true, 12_100), "moving with the clock again")
        assertTrue(!s.stalled(5_400, true, 13_090) && !s.stalled(6_400, true, 14_080), "a place 1 % slow")
        assertTrue(!s.stalled(7_400, true, 2_000), "a seek back")
        assertTrue(!s.stalled(8_000, false, 2_000) && !s.stalled(20_000, true, 2_005), "a resume after a long pause")
    }

    // ---------------------------------------------------------------------------------------------- stage S: the ring
    /** Scope's chain (stage S): a new area written at every link, through the ring of three in turn (0, 1, 2, 0, …), each
     *  written and proven before its PLAY-AFTER goes and none landing while a stretch that reads it is open on either lens
     *  (`FIRMWARE.md` §7.11 — such a write would close it); every stretch drawn whole, the chain never ended. */
    @Test
    fun scopesChainWritesANewAreaAtEachLinkThroughTheRing() {
        val t = Timing.SCOPE
        val r = LaneRig(31, t.period, t.steps, fixed = true, scope = true)
        r.pump()
        r.runUntil(r.nowMs + 7 * lenMs(t) + 500)
        val lane = r.sent
        assertTrue(lane.size >= 7, "a stretch a stretch's length: ${lane.size} — ${r.notes.takeLast(6)}")
        assertEquals(0L, lane[0][3], "the first is a PLAY")
        assertTrue(lane.drop(1).all { it[3] == 1L }, "the rest are PLAY-AFTERs: ${lane.map { it[3] }}")
        val areas = r.areasWritten()
        assertEquals(areas.indices.map { (areas[0] + it) % WindowLanes.AREAS }, areas, "the areas in turn: $areas")
        assertTrue(areas.size in lane.size..lane.size + 1, "one area written a link: ${areas.size} writes, ${lane.size} stretches sent")
        assertEquals(emptyList(), r.ringMeets, "no area written while a stretch reading it is open")
        val drew = r.bodies.filter { it[1] and 0xF000 == WindowLanes.TAG && it[2] == 0 }
        assertTrue(drew.size >= 6, "RIGHT said ${drew.size} stretches drew their last step")
        for (b in drew) assertEquals(t.steps, b[3] + b[4], "drawn + folded = T for tag 0x%04x".format(b[1]))
        assertTrue(r.bodies.none { it[1] and 0xF000 == WindowLanes.TAG && it[2] != 0 }, "no lane stretch closed or refused: ${r.bodies.map { it.toList() }}")
        assertTrue(r.notes.none { "ends" in it }, "the chain never ended: ${r.notes.filter { "ends" in it }}")
        println("MusicLaneFuzzTest: Scope's area writes (modeled, the rig's wire record), T ${t.steps} at P ${t.period} (${lenMs(t)} ms a stretch): " +
            r.writeBytes.joinToString { "${it[0]} B (${it[1]} B deflated)" })
    }

    /** The anchor (ruling 6): a chain's first stretch is planned again at every pump while its area's write is proven —
     *  here 600 ms, pumped every 50 ms — and its area is written once, not again each time the place crosses a column. */
    @Test
    fun scopesFirstStretchIsWrittenOnceWhileItsWriteIsProven() {
        val t = Timing.SCOPE
        val r = LaneRig(32, t.period, t.steps, fixed = true, scope = true)
        r.proofExtra = 600
        r.pump()
        val until = r.nowMs + 1_200
        while (r.nowMs < until) { r.runUntil(r.nowMs + 50); r.pump() }
        assertTrue(r.sent.isNotEmpty() && r.sent[0][3] == 0L, "the chain started: ${r.notes.takeLast(4)}")
        assertEquals(1, r.areasWritten().size, "one area write before the first PLAY: ${r.notes}")
    }

    /** MUS-V1aF (a-F3): a next stretch whose area never proves ends the chain [WindowLanes.LATE_MS] past its due step 1, for
     *  every set (before, only the Wipe's): its instances released, nothing of it open on either lens; once the writes prove
     *  again a chain starts. Bars (a new area at every link) and Scope beside the card's bar. */
    @Test
    fun aNextStretchWhoseAreaNeverProvesEndsTheChainAndOneStartsAgain() {
        for (t in listOf(Timing.BARS, Timing.SCOPEBAR)) {
            val r = LaneRig(33, t.period, t.steps, fixed = true, scope = t == Timing.SCOPEBAR, joined = t == Timing.SCOPEBAR,
                bars = if (t == Timing.BARS) "Bars" else null)
            r.pump()
            r.runUntil(r.nowMs + 2_000)
            assertTrue(r.lanes.open && r.sent.isNotEmpty(), "${t.name}: the chain started: ${r.notes.takeLast(4)}")
            // from here every area write proves a stretch and a second late: the next stretch's area (written half a stretch
            // before its due) is not there at its due step 1, nor a new chain's first (each written again as its place moves on)
            r.proofExtra = lenMs(t) + 1_000
            val stop = r.nowMs + 3 * lenMs(t)
            while (r.notes.none { "its next stretch was not ready" in it } && r.nowMs < stop) r.runUntil(r.nowMs + 10)
            val said = r.notes.filter { "its next stretch was not ready" in it }
            assertTrue(said.isNotEmpty(), "${t.name}: the chain ended when its next stretch was not ready — ${r.notes.takeLast(5)}")
            val late = Regex("not ready (\\d+) ms").find(said[0])!!.groupValues[1].toLong()
            assertTrue(late in WindowLanes.LATE_MS + 1..WindowLanes.LATE_MS + WindowLanes.SEND_MS + 100, "${t.name}: ended ${late} ms after its due step 1: ${said[0]}")
            r.runUntil(r.nowMs + 500)
            assertFalse(r.lanes.open, "${t.name}: no chain open while its first area is unproven")
            assertEquals(emptyList(), r.laneTagsOpen(), "${t.name}: nothing of the ended chain open on either lens")
            r.proofExtra = 0                                  // writes prove again: the next area written starts a chain
            val before = r.sent.size
            r.runUntil(r.nowMs + 2 * lenMs(t) + 2_000)
            assertTrue(r.sent.size > before && r.sent[before][3] == 0L, "${t.name}: a chain again once its area proves: ${r.notes.takeLast(4)}")
        }
    }

    // ------------------------------------------------------------------------------------------------- the walk
    @Test
    fun theCancelEnvelopeAtThreeTimings() {
        val n = (System.getenv("MML_FUZZ_N") ?: "40").toInt()
        val fails = ArrayList<String>()
        val figures = StringBuilder()
        for (t in Timing.entries) {
            var stretches = 0; var seams = 0; var restarts = 0; var strikesOff = 0; var events = 0
            var samePump = 0; var nextPumpSeqs = 0; var nextPump = 0; var splits = 0; var leftOpen = 0; var stallSeqs = 0; var stalls = 0
            var writes = 0; var raw = 0L; var zw = 0L; var looked = 0; var switches = 0
            val why = HashMap<String, Int>()
            for (seed in 1..n.toLong()) {
                val f = walk(seed * 7919 + t.ordinal, t)
                fails += f.fails.map { "${t.name} seed $seed: $it" }
                stretches += f.stretches; seams += f.seams; restarts += f.restarts; strikesOff += f.off; events += f.events
                samePump += f.samePump; nextPump += f.nextPump; if (f.nextPump > 0) nextPumpSeqs++; splits += f.splits
                stalls += f.stalls; if (f.stalls > 0) stallSeqs++
                looked += f.looked; switches += f.switches
                writes += f.writes.size; raw += f.writes.sumOf { it[0].toLong() }; zw += f.writes.sumOf { it[1].toLong() }
                leftOpen += f.fails.count { "are open on a lens" in it }
                for (w in f.strikes) why.merge(if ("reason" in w) w else w.replace(Regex("[0-9]+"), "N"), 1, Int::plus)
            }
            figures.append("${t.name} (P ${t.period}, T ${t.steps}): $n sequences, $events events, $stretches stretches drawn, $seams seams checked whole, " +
                "$restarts chain ends, $strikesOff sequences off for strikes; a chain started in the pump that ended one: $samePump; " +
                "started at the next pump with no area written ($nextPump, in $nextPumpSeqs sequences); releases a later frame wrote: $splits; an ended chain's instance found open: $leftOpen; " +
                "stalls of 1-6 s: $stalls in $stallSeqs sequences; area writes $writes (mean ${if (writes > 0) raw / writes else 0} B, ${if (writes > 0) zw / writes else 0} B deflated)" +
                (if (t == Timing.WIPE || t == Timing.WIPEBAR || t == Timing.WIPEBARS || t == Timing.METERWIPE || t == Timing.PULSEWIPE || t == Timing.DEPTHWIPE || t == Timing.RINGWIPE) "; the Wipe's picture compared $looked times" else "") +
                (if (t == Timing.WIPEBARS) "; the set beside the bars changed $switches times" else "") +
                (if (t == Timing.METERWIPE) "; the set beside the meter changed $switches times" else "") +
                (if (t == Timing.PULSEWIPE) "; the set beside the pulse changed $switches times" else "") +
                (if (t == Timing.DEPTHWIPE) "; the set beside the depth spectrum changed $switches times" else "") +
                (if (t == Timing.RINGWIPE) "; the set beside the speaker ring changed $switches times" else "") + "\n" + why.entries.sortedByDescending { it.value }.joinToString("") { "    strike ×${it.value}: ${it.key}\n" })
        }
        println("MusicLaneFuzzTest (modeled, the firmware model on a virtual clock):\n$figures")
        // MUS-V1bF (review b 5): a share of the sequences, so that a smaller N reads the same rate (N 40: the bars 29, the meter 35)
        assertEquals(emptyList(), figures.lines().filter { "set beside the bars changed" in it && it.substringAfter("bars changed ").substringBefore(" ").toInt() < n / 4 },
            "the walks beside the bars change the set")
        assertEquals(emptyList(), figures.lines().filter { "set beside the meter changed" in it && it.substringAfter("meter changed ").substringBefore(" ").toInt() < n / 4 },
            "the walks beside the meter change the set")
        assertEquals(emptyList(), figures.lines().filter { "set beside the pulse changed" in it && it.substringAfter("pulse changed ").substringBefore(" ").toInt() < n / 4 },
            "the walks beside Pulse change the set")
        assertEquals(emptyList(), figures.lines().filter { "picture compared" in it && it.substringAfter("picture compared ").substringBefore(" ").toInt() < 25 * n }, "the Wipe's picture is compared in the walks")
        if (fails.isNotEmpty()) fail(fails.take(30).joinToString("\n") + "\n(${fails.size} in all)")
    }

    private class Walk(val fails: List<String>, val stretches: Int, val seams: Int, val restarts: Int, val off: Int, val events: Int,
                       val strikes: List<String>, val samePump: Int, val nextPump: Int, val splits: Int, val stalls: Int, val writes: List<IntArray>, val looked: Int,
                       val switches: Int)

    private fun walk(seed: Long, t: Timing): Walk {
        val r = LaneRig(seed, t.period, t.steps, scope = t == Timing.SCOPE || t == Timing.SCOPEBAR,
            joined = t == Timing.SCOPEBAR || t == Timing.WIPEBAR || t == Timing.MIRRORBAR || t == Timing.WIPEBARS || t == Timing.METERBAR || t == Timing.METERWIPE ||
                t == Timing.PULSEBAR || t == Timing.PULSEWIPE || t == Timing.DEPTHBAR || t == Timing.DEPTHWIPE || t == Timing.RINGBAR || t == Timing.RINGWIPE || t == Timing.RAINBAR || t == Timing.RAINWIPE,
            wipe = t == Timing.WIPE || t == Timing.WIPEBAR || t == Timing.WIPEBARS || t == Timing.METERWIPE || t == Timing.PULSEWIPE || t == Timing.DEPTHWIPE || t == Timing.RINGWIPE || t == Timing.RAINWIPE,
            bars = when (t) { Timing.BARS, Timing.WIPEBARS -> "Bars"; Timing.MIRRORBAR -> "Mirror bars"; Timing.METERBAR, Timing.METERWIPE -> "Meter"
                Timing.PULSEBAR, Timing.PULSEWIPE -> "Pulse"; Timing.DEPTHBAR, Timing.DEPTHWIPE -> "Depth spectrum"; Timing.RINGBAR, Timing.RINGWIPE -> "Speaker ring"; Timing.RAINBAR, Timing.RAINWIPE -> "Rain in tempo"; else -> null })
        val fails = ArrayList<String>()
        val len = lenMs(t)
        var events = 0
        var stalls = 0
        var looked = 0
        // stage WF (review b 3): while the Wipe shows, both lenses' row is the line heard then, as far as it is sung — within what a
        // first PLAY may land late, a line's start may be off, and two steps
        fun run(until: Long) {
            while (r.wipe && r.nowMs < until) { r.runUntil(minOf(until, r.nowMs + 50)); if (r.wipeShown()) { looked++; r.wipeMiss(WIPE_TOL)?.let { fails += "[${r.nowMs}] $it — ${r.notes.takeLast(3)}" } } }
            r.runUntil(until)
        }
        r.pump()
        run(r.nowMs + minOf(len, 2_000))
        repeat(12) {
            events++
            when (r.rnd.nextInt(11)) {
                0 -> r.seek(r.rnd.nextInt(60_000) - 20_000L)
                1 -> { r.pause(); r.runUntil(r.nowMs + 50 + r.rnd.nextInt(400)); r.play() }
                2 -> r.track()
                3 -> r.notice(near = false)
                4 -> {                                   // a box over the lane: the gate first, the box's PLAY once the release landed
                    r.boxOver = true; r.pump(); r.runUntil(r.nowMs + 120)
                    r.notice(near = true)
                    // the box stays up (the shell's gate: no lane while it shows) until its program has played — a held
                    // link can land it late
                    val until = r.nowMs + 4 * len + 5_000
                    r.runUntil(r.nowMs + 100)
                    while ((r.noticeDrawing() || r.lastUp >= r.nowMs) && r.nowMs < until) r.runUntil(r.nowMs + 50)
                    r.boxOver = false; r.pump()
                }
                5 -> r.keyframe()
                6 -> r.session()
                7 -> r.upExtraNext = len / 2 + r.rnd.nextInt(len.toInt() + 1)     // a stalled link holds the next message (and all after it)
                8 -> r.layout()                          // Now Playing <-> Music Mode
                9 -> { r.splitNext = true; r.layout() }      // the same, the ended chain's cells written by a later frame
                else -> {                                // a stall: the place stands 1-6 s while the song plays, then moves on
                    stalls++
                    val from = r.nowMs; val seen = r.notes.size
                    r.stall()
                    r.runUntil(from + 1_000 + r.rnd.nextInt(5_000))
                    // a pump sees it stand within a time text and the slack (the time text pumps each whole second)
                    val during = r.notes.drop(seen).filter { "a chain starts" in it && it.substringAfter("[").substringBefore("]").toLong() >= from + 1_250 }
                    if (during.isNotEmpty()) fails += "[${r.nowMs}] ${during.size} chain(s) started during a stall from $from: ${during.take(2)}"
                    if (r.nowMs - from >= 1_500 && r.lanes.open) fails += "[${r.nowMs}] a chain open ${r.nowMs - from} ms into a stall — ${r.notes.takeLast(3)}"
                    r.unstall()
                }
            }
            // once the uplink has drained (a held link lands the release late), what an ended chain left open is gone
            r.runUntil(r.nowMs + 150)
            val drainBy = r.nowMs + 4 * len + 5_000
            while (r.lastUp >= r.nowMs && r.nowMs < drainBy) r.runUntil(r.nowMs + 20)
            val ended = r.endedTagsNow()
            val left = r.laneTagsOpen().filter { it in ended }
            if (left.isNotEmpty()) fails += "[${r.nowMs}] an ended chain's tags ${left.map { "0x%04x".format(it) }} are open on a lens — ${r.notes.takeLast(4)}; delivered ${r.log.toList().takeLast(10)}"
            run(r.nowMs + r.rnd.nextInt(maxOf(200, minOf(len.toInt() * 3, 6_000))))
        }
        // nothing in the way: once a held message (up to 1.5 stretches) and a stretch have passed, the chain runs again
        // (unless off for strikes)
        run(r.nowMs + 3 * len + 1_000)
        // stage W: a chain that ended at a short line starts again within the first stretch's lead, its line and the links
        val until = r.nowMs + 20_000
        while (r.wipe && r.lanes.off == null && !(r.lanes.open && r.laneTagsOpen().isNotEmpty()) && r.nowMs < until) r.runUntil(r.nowMs + 50)
        if (r.lanes.off == null && !(r.lanes.open && r.laneTagsOpen().isNotEmpty())) fails += "the chain did not run again: ${r.notes.takeLast(4)}"
        val drew = r.bodies.filter { it[1] and 0xF000 == WindowLanes.TAG && it[2] == 0 }
        for (b in drew) { val n = r.tagT[b[1]]?.takeIf { it > 0 } ?: t.steps             // stage W: a stretch of its own length
            if (b[3] + b[4] != n) fails += "tag 0x%04x drew %d + folded %d, not T %d".format(b[1], b[3], b[4], n) }
        fails += r.noticeClosedByLane
        if (r.startsInTheEndingPump > 0) fails += "${r.startsInTheEndingPump} chain(s) started in the pump that ended one (its frame held the slots)"
        fails += r.ringMeets                                     // stage S: no area written under an open stretch reading it
        val strikes = r.notes.filter { "a strike" in it }.map { it.substringAfter("this session): ").take(90) }
        // no walk of these gives a strike (a held link's late PLAY-AFTER is an end): three of them would also stop the checks above
        if (strikes.isNotEmpty()) fails += "strikes: $strikes"
        return Walk(fails, r.notes.count { "drew its last step" in it }, drew.size, r.notes.count { "the chain ends" in it }, if (r.lanes.off != null) 1 else 0, events, strikes,
            r.startsInTheEndingPump, r.startsAtTheNextPump, r.splits, stalls, r.writeBytes, looked, r.setSwitches)
    }

    private companion object {
        /** [WindowLanes.LATE_MS], `MusicMotion.WIPE_SNAP_MS` and two steps. */
        const val WIPE_TOL = 270L
    }
}
