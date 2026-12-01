package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import wm.damage.core.motion.Transitions
import wm.damage.core.shell.StagedRecord
import wm.damage.core.transport.emblemBlock
import wm.damage.core.transport.transitionRegion
import wm.damage.core.wire.CfwModes

/**
 * Stage A1 (`private/build087/ANIM-A-spec.md` §2.1, §3; decisions D27): the Batman's resident emblem block on the shell —
 * the block's write is a start gate on the glasses' wire, built by the full protocol (its envelope:
 * `private/build087/ANIM-A1-built.md` §1). Context for the reader: Adam's own glasses on his own firmware fork;
 * display-rendering work; the rig is the simulator, nothing contacts a device.
 *
 * Each pin reads the observable that changes without its guard (`CLAUDE.md` protocol item 4; the mutation rows of the
 * stage's report name the guard each one watches): the act's pick (the journal's `owed:` and `left out` notes), the
 * block's record (a new one after a session start, counted before an act draws from it), RIGHT's whole runs by effect.
 */
class EmblemBlockTest {
    private fun owed(r: TransitionShellTest.Rig) = r.notes("transition").filter { it.startsWith("owed: ") }

    /**
     * (i) A Select made before the block's write is counted leaves the Batman out of its pick with the reason and plays
     * the tier's default (never a refusal he sees, never a draw from an uncounted block); once counted, the next Select
     * plays the Batman whole from it. (ii)–(iii) A session start (its fresh acquire frees the cache, as the wake from the
     * firmware's Silent Mode and a lapse's rebuild do): the block is written again — a new record, counted again — before
     * the next Batman act, which plays whole. The block lies right below the transition slots, the atlas below it.
     */
    @Test
    fun theBatmanDrawsOnlyFromABlockCountedThisSession_A1(): Unit = runBlocking {
        val r = TransitionShellTest.Rig(stage = 5)
        try {
            r.up()
            val st = r.t.state.value
            val block = assertNotNull(st.emblemBlock, "an emblem block at stage 5")
            assertEquals(st.transitionRegion!!.first, block.last + 1, "the block directly below the slots")
            assertEquals(CfwModes.EMBLEM_BLOCK, block.last + 1 - block.first)
            assertNull(r.onLoop { r.shell.emblemRecordForTest() }, "no block written while no tier checks the Batman")
            // the pumps held: the lane cannot write before the act, so the act meets a block that is not counted
            r.shell.pumpHeldForTest = true
            r.shell.updateSettings { it.withTier(Transitions.Tier.SELECT, effects = listOf(Transitions.Effect.BATMAN.id)) }
            r.tap()
            r.until("w0 opens") { r.onLoop { r.shell.currentWindowId() } == "w0" }
            r.until("the first act is owed") { owed(r).isNotEmpty() }
            r.shell.pumpHeldForTest = false; r.shell.postIdleTick()
            assertTrue(owed(r).first().startsWith("owed: Select Depth"), "the first Select plays the tier's default: ${owed(r)}")
            assertTrue(r.notes("transition").any { it.startsWith("left out of this act's pick: The Batman (The Batman: the emblem block's write is not") },
                "the Batman left out with its reason: ${r.notes("transition")}")
            r.until("the first transition ends") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
            r.untilEmblem()
            val first = assertNotNull(r.onLoop { r.shell.emblemRecordForTest() }, "the block written once a tier checks the Batman")
            assertEquals(StagedRecord.State.PROVEN, first.state, "and counted")
            assertEquals(block.first, first.off, "at the block's first byte")
            // back on Main (Back's default), then a Select that plays the Batman from the counted block
            r.doubleTap(); r.until("back on Main") { r.onLoop { r.shell.currentWindowId() } == null }
            r.until("Back ends") { r.onLoop { r.shell.transitionPhaseForTest() } == null }; r.settle("on Main")
            r.tap(); r.until("w0 opens again") { r.onLoop { r.shell.currentWindowId() } == "w0" }
            r.until("the Batman ends") { r.onLoop { r.shell.transitionPhaseForTest() } == null }; r.settle("in w0")
            assertTrue(owed(r).last().contains("The Batman"), "the second Select plays the Batman: ${owed(r)}")
            assertEquals(1, r.onLoop { r.shell.transitionsWholeByEffectForTest()["batman"] }, "RIGHT played it whole: ${r.notes("transition")}")
            // (ii)–(iii): a session start (the fresh acquire frees the cache): the block goes again, counted again
            // the rig has no session keeper: the test does the keeper's part (`ShellKeeper`: the shell stopped at the session's
            // end, the transport too unless the link is kept, then started again)
            assertTrue(r.t.restartSession("test: a session start"), "the session restarts")
            r.until("the session ended") { !r.t.state.value.started }
            r.shell.stop(stopTransport = !r.t.state.value.linkKept)
            r.shell.start(); r.settle("the new session")
            r.until("the block written again after the session start and counted") {
                r.onLoop { r.shell.emblemRecordForTest() }.let { it != null && it !== first && it.state == StagedRecord.State.PROVEN } }
            r.settle("after the session start")
            if (r.onLoop { r.shell.currentWindowId() } != null) {
                r.doubleTap(); r.until("back on Main after the session start") { r.onLoop { r.shell.currentWindowId() } == null }
                r.until("Back ends after the session start") { r.onLoop { r.shell.transitionPhaseForTest() } == null }; r.settle("on Main")
            }
            r.tap(); r.until("w0 opens after the session start") { r.onLoop { r.shell.currentWindowId() } == "w0" }
            r.until("the Batman ends after the session start") { r.onLoop { r.shell.transitionPhaseForTest() } == null }; r.settle("in w0")
            assertEquals(2, r.onLoop { r.shell.transitionsWholeByEffectForTest()["batman"] }, "the Batman whole again after the session start: ${r.notes("transition")}")
            r.assertOracle("after the Batman")
        } finally { r.close() }
    }

    /** (v) Below ladder stage 5 (no EFFECTS): no block, nothing written for it, and a Select with the Batman checked is the
     *  cut it always was (no transition owed). */
    @Test
    fun belowStage5NoBlockIsWrittenAndTheScreenLandsAtOnce_A1(): Unit = runBlocking {
        val r = TransitionShellTest.Rig(stage = 4)
        try {
            r.up { it.withTier(Transitions.Tier.SELECT, effects = listOf(Transitions.Effect.BATMAN.id)) }
            assertNull(r.t.state.value.emblemBlock, "no block below stage 5")
            r.tap(); r.until("w0 opens") { r.onLoop { r.shell.currentWindowId() } == "w0" }; r.settle("in w0")
            assertNull(r.onLoop { r.shell.emblemRecordForTest() }, "nothing written for the block below stage 5")
            assertTrue(owed(r).isEmpty(), "no transition below stage 5: ${owed(r)}")
        } finally { r.close() }
    }
}
