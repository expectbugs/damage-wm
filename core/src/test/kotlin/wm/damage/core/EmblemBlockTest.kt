package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import wm.damage.core.motion.Transitions
import wm.damage.core.shell.StagedRecord
import wm.damage.core.transport.Arm
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.bind
import wm.damage.core.transport.emblemBlock
import wm.damage.core.transport.transitionRegion
import wm.damage.core.wire.AaFrame
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.wire.Pb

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

    private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    /** A cache write's entries as (byte offset, length) — mode 19, or 25 inflated; empty for any other image (as
     *  `TransitionShellTest`'s). */
    private fun cacheWrites(img: ByteArray): List<Pair<Int, Int>> {
        val list = when (img[0].toInt() and 0x7F) {
            19 -> img.copyOfRange(1, img.size)
            25 -> wm.damage.core.gfx.Zl.inflate(img.copyOfRange(1, img.size), CfwModes.ZWRITE_MAX)
            else -> return emptyList()
        }
        val out = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i + 4 <= list.size) { val n = u16(list, i + 2); out += u16(list, i) * 4 to n; i += 4 + n }
        return out
    }
    /** [img] writes some byte of [range] in the cache. */
    private fun writesInto(img: ByteArray, range: IntRange) = cacheWrites(img).any { (off, n) -> off <= range.last && off + n > range.first }

    /** Stage A1Z: each image message [rig] hands the glasses, as (msgId, image), read at its last packet's write — before the
     *  model has it, so before its ack (the model's image observer comes after the ack: `GlassFirmwareSim.imageFragment`), for
     *  a test that answers for one message. Images of one fragment, as the block's write is. */
    private fun beforeEachImage(rig: StartRig, seen: (Int, ByteArray) -> Unit) {
        val re = Arm.entries.associateWith { AaFrame.Reassembler { } }
        rig.onWrite = { a, p ->
            val f = synchronized(re) { re.getValue(a).offer(p) }
            if (f != null && f.sid == EvenHubMsg.SID && Pb.varintField(f.payload, 1)?.toInt() == EvenHubMsg.CMD_IMAGE) {
                val img = Pb.bytesField(f.payload, 5)?.let { Pb.bytesField(it, 8) }
                if (img != null && img.isNotEmpty()) seen(Pb.varintField(f.payload, 2)!!.toInt(), img)
            }
            p
        }
    }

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

    /**
     * Squeeze-pop draws its pop-burst from the same block (`FIRMWARE.md` §12.11): with only Squeeze-pop checked, on a
     * session reporting its bits, the lane writes the block's one layout whole — the emblem, then the burst — at the
     * block's first byte; an act before the write is counted leaves Squeeze-pop out with the reason and plays the
     * default; once counted, a Select plays Squeeze-pop whole.
     */
    @Test
    fun squeezePopDrawsFromTheOneBlockLayoutOnceCounted_AK1b2b(): Unit = runBlocking {
        val r = TransitionShellTest.Rig(features = 0x11fdff, stage = 5)
        try {
            r.up()
            val block = assertNotNull(r.t.state.value.emblemBlock, "an emblem block at stage 5")
            assertNull(r.onLoop { r.shell.emblemRecordForTest() }, "no block written while no tier checks a resident effect")
            r.shell.pumpHeldForTest = true
            r.shell.updateSettings { it.withTier(Transitions.Tier.SELECT, effects = listOf(Transitions.Effect.SQUEEZEPOP.id)) }
            r.tap()
            r.until("w0 opens") { r.onLoop { r.shell.currentWindowId() } == "w0" }
            r.until("the first act is owed") { owed(r).isNotEmpty() }
            r.shell.pumpHeldForTest = false; r.shell.postIdleTick()
            assertTrue(owed(r).first().startsWith("owed: Select Depth"), "the first Select plays the tier's default: ${owed(r)}")
            assertTrue(r.notes("transition").any { it.startsWith("left out of this act's pick: Squeeze-pop (Squeeze-pop: the emblem block's write is not") },
                "Squeeze-pop left out with its reason: ${r.notes("transition")}")
            r.until("the first transition ends") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
            r.untilEmblem()
            val rec = assertNotNull(r.onLoop { r.shell.emblemRecordForTest() }, "the block written once a tier checks Squeeze-pop")
            assertEquals(StagedRecord.State.PROVEN, rec.state, "and counted")
            assertEquals(block.first, rec.off, "at the block's first byte")
            assertTrue(rec.encoded.contentEquals(wm.damage.core.motion.Emblem.block), "the one layout, whole: the emblem, then the burst (${rec.encoded.size} B)")
            r.doubleTap(); r.until("back on Main") { r.onLoop { r.shell.currentWindowId() } == null }
            r.until("Back ends") { r.onLoop { r.shell.transitionPhaseForTest() } == null }; r.settle("on Main")
            r.shell.pumpHeldForTest = true
            r.tap(); r.until("Squeeze-pop owed") { r.onLoop { r.shell.transitionPhaseForTest() } == "OWED" }
            val built = assertNotNull(r.onLoop { r.shell.transitionBuiltForTest() }, "Squeeze-pop's programs")
            val burst = built.inn.tracks.flatMap { it.segments }.single { it.verb == wm.damage.core.motion.Motion.DRAW }.source
            assertEquals((block.first + wm.damage.core.motion.Emblem.BURST_AT) / 4, (burst as wm.damage.core.motion.Motion.Source.Record).off4,
                "the burst drawn from its place in the block")
            r.shell.pumpHeldForTest = false; r.shell.postIdleTick()
            r.until("w0 opens again") { r.onLoop { r.shell.currentWindowId() } == "w0" }
            r.until("Squeeze-pop ends") { r.onLoop { r.shell.transitionPhaseForTest() } == null }; r.settle("in w0")
            assertTrue(owed(r).last().contains("Squeeze-pop"), "the second Select plays Squeeze-pop: ${owed(r)}")
            assertEquals(1, r.onLoop { r.shell.transitionsWholeByEffectForTest()["squeezepop"] }, "RIGHT played it whole: ${r.notes("transition")}")
            r.assertOracle("after Squeeze-pop")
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

    /**
     * Stage A1Y item 3 (decisions D74 item 3; both readers): with `Cached text` off nothing counts the block, so its lane
     * never writes it, and each act's journal names that cause — the notice's sibling's words — not "not made yet". The
     * pick is as it was: the Batman leaves it and the tier's default plays.
     */
    @Test
    fun withCachedTextOffTheBatmanLeavesThePickSayingWhy_A1Y(): Unit = runBlocking {
        val r = TransitionShellTest.Rig(stage = 5)
        try {
            r.up()
            r.shell.updateSettings { it.copy(cachedText = "off").withTier(Transitions.Tier.SELECT, effects = listOf(Transitions.Effect.BATMAN.id)) }
            r.settle("Cached text off, the Batman checked")
            r.tap(); r.until("w0 opens") { r.onLoop { r.shell.currentWindowId() } == "w0" }
            r.until("the act is owed") { owed(r).isNotEmpty() }
            r.until("the act ends") { r.onLoop { r.shell.transitionPhaseForTest() } == null }; r.settle("in w0")
            assertTrue(owed(r).first().startsWith("owed: Select Depth"), "the tier's default plays: ${owed(r)}")
            val left = r.notes("transition").filter { it.startsWith("left out of this act's pick: The Batman") }
            assertTrue(left.isNotEmpty() && left.all { "(Cached text off, or no count on this build)" in it }, "the cause named: ${r.notes("transition")}")
            assertNull(r.onLoop { r.shell.emblemRecordForTest() }, "nothing written for the block while Cached text is off")
        } finally { r.close() }
    }

    /**
     * Stage A1Y item 4 (decisions D74 item 4, in place of D66 item 11): at his session's size (256 KiB with BIND: a notice
     * region) the block's lane runs ahead of the notice's — after the atlas, Main's staging and the list lane — so after a
     * start the block waits for one count of its own, not for the notice's programs: RIGHT is handed the block's write
     * before the notice's first program.
     */
    @Test
    fun theBlockGoesAheadOfTheNoticesProgramsAtHisSession_A1Y(): Unit = runBlocking {
        val r = TransitionShellTest.Rig(stage = 5, kib256 = true)
        try {
            r.up { it.withTier(Transitions.Tier.SELECT, effects = listOf(Transitions.Effect.BATMAN.id)) }
            val st = r.t.state.value
            val block = assertNotNull(st.emblemBlock, "an emblem block at stage 5")
            val notice = assertNotNull(CfwModes.noticeRegion(st.cacheSize, st.bind), "a notice region at 256 KiB with BIND")
            assertTrue(r.onLoop { r.shell.noticeProgramsForTest() }.isNotEmpty(), "the notice's programs laid out this session")
            assertEquals(StagedRecord.State.PROVEN, r.onLoop { r.shell.emblemRecordForTest()?.state }, "the block counted")
            val right = r.allImages.filter { it.startsWith("R ") }.map { hex(it.substring(2)) }
            val firstBlock = right.indexOfFirst { writesInto(it, block) }
            val firstNotice = right.indexOfFirst { writesInto(it, notice) }
            assertTrue(firstBlock >= 0 && firstNotice >= 0, "both written on RIGHT: the block at image $firstBlock, the notice at $firstNotice")
            assertTrue(firstBlock < firstNotice, "the block's write (RIGHT's image $firstBlock) goes before the notice's first program (image $firstNotice)")
        } finally { r.close() }
    }

    /**
     * Stage A1Y item 5 (reader b, finding 1): the PROVEN clause. An act made while the block's write is acked and not yet
     * counted (the count's lag after the ack: up to about 1 s on his glasses, at every start and right after he checks the
     * tier) leaves the Batman out with that reason and plays the tier's default; once the count comes, the block is PROVEN.
     * The pumps are held from the moment the write reaches a lens: its ack still lands (not a pump), no reading follows.
     */
    @Test
    fun anActWhileTheBlocksWriteIsAckedAndNotCountedLeavesTheBatmanOut_A1Y(): Unit = runBlocking {
        val r = TransitionShellTest.Rig(stage = 5)
        try {
            r.up()
            val block = assertNotNull(r.t.state.value.emblemBlock, "an emblem block at stage 5")
            val held = java.util.concurrent.atomic.AtomicBoolean(false)
            // on the model's own thread, as a lens is handed the block's write: before its ack goes back
            r.onImage = { _, img -> if (writesInto(img, block) && held.compareAndSet(false, true)) r.shell.pumpHeldForTest = true }
            r.shell.updateSettings { it.withTier(Transitions.Tier.SELECT, effects = listOf(Transitions.Effect.BATMAN.id)) }
            r.until("the block's write reaches the glasses") { held.get() }
            r.onImage = null
            r.until("its ack lands") { r.onLoop { r.shell.emblemRecordForTest()?.state } == StagedRecord.State.ACKED }
            r.tap(); r.until("w0 opens") { r.onLoop { r.shell.currentWindowId() } == "w0" }
            r.until("the act is owed") { owed(r).isNotEmpty() }
            assertEquals(StagedRecord.State.ACKED, r.onLoop { r.shell.emblemRecordForTest()?.state }, "not counted while the pumps are held")
            r.shell.pumpHeldForTest = false; r.shell.postIdleTick()
            assertTrue(owed(r).first().startsWith("owed: Select Depth"), "the tier's default plays: ${owed(r)}")
            assertTrue(r.notes("transition").any { it.startsWith("left out of this act's pick: The Batman (The Batman: the emblem block's write is not counted yet (acked))") },
                "the Batman left out while its write is acked and not counted: ${r.notes("transition")}")
            r.until("the act ends") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
            r.untilEmblem()
            assertEquals(StagedRecord.State.PROVEN, r.onLoop { r.shell.emblemRecordForTest()?.state }, "counted once the pumps go on")
        } finally { r.close() }
    }

    /**
     * Stage A1Y item 6 (reader b, finding 2; reader a's third gap): the block's lane waits while a glyph run holds the cache
     * writes (D6) — the block lies inside an Encode or Matrix run's read range. A Matrix Select held in its frame phase (its
     * in half not asked yet), the Batman then checked in another tier, idle ticks: no write into the block on RIGHT and no
     * record for it while the run holds; once the run has ended, the block is written and counted.
     */
    @Test
    fun theBlocksWriteWaitsForAGlyphRunsEnd_A1Y(): Unit = runBlocking {
        val r = TransitionShellTest.Rig(stage = 5)
        try {
            r.up { it.withTier(Transitions.Tier.SELECT, effects = listOf(Transitions.Effect.MATRIX.id)) }
            val block = assertNotNull(r.t.state.value.emblemBlock, "an emblem block at stage 5")
            val into = java.util.concurrent.atomic.AtomicInteger()
            r.onImage = { a, img -> if (a == Arm.RIGHT && writesInto(img, block)) into.incrementAndGet() }
            r.shell.transitionHoldInHalfForTest = true
            r.tap()
            r.until("the frame phase") { r.onLoop { r.shell.transitionPhaseForTest() } == "FRAME" }
            assertTrue(r.onLoop { r.shell.cacheWritesHeldForTest() }, "a Matrix run holds the cache writes")
            r.shell.updateSettings { it.withTier(Transitions.Tier.BACK, effects = listOf(Transitions.Effect.BATMAN.id)) }
            repeat(8) { r.shell.postIdleTick(); r.onLoop { }; delay(20) }
            assertTrue(r.onLoop { r.shell.cacheWritesHeldForTest() }, "the run still holds")
            assertEquals(0, into.get(), "no write into the block on RIGHT while the run holds")
            assertNull(r.onLoop { r.shell.emblemRecordForTest() }, "no record for the block while the run holds")
            r.shell.transitionHoldInHalfForTest = false; r.shell.postIdleTick()
            r.until("the Matrix Select ends") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
            r.untilEmblem()
            assertEquals(StagedRecord.State.PROVEN, r.onLoop { r.shell.emblemRecordForTest()?.state }, "written and counted after the run")
            assertTrue(into.get() > 0, "the block's write reached RIGHT after the run")
            r.onImage = null
        } finally { r.close() }
    }

    /**
     * Stage A1Y item 8 (reader a: the SENT → WANTED re-arm had neither pin nor row): a write of the block the glasses refuse
     * leaves its record SENT and no longer in flight; the lane marks it wanted again and writes it once more, and that
     * write is counted. At his session's size (256 KiB with BIND), whose rig can answer for RIGHT.
     */
    @Test
    fun aRefusedWriteOfTheBlockGoesAgain_A1Y(): Unit = runBlocking {
        val r = TransitionShellTest.Rig(stage = 5, kib256 = true)
        try {
            r.up()
            val block = assertNotNull(r.t.state.value.emblemBlock, "an emblem block at stage 5")
            val refused = java.util.concurrent.atomic.AtomicBoolean(false)
            val writes = java.util.concurrent.atomic.AtomicInteger()
            r.onImage = { a, img -> if (a == Arm.RIGHT && writesInto(img, block)) writes.incrementAndGet() }
            // the block's first write by its message id, its ack refused (status 5, as `BindTransportTest`'s refusals). Stage A1Z:
            // it was "the first image ack while the block's record is SENT", read off the loop, which is not always that one: on
            // this instant link the block's ack can be back before the loop has marked the record (`stageSendPiece` marks it after
            // the submit), and the ack of the batch ahead of it can come once the record is marked
            val msg = java.util.concurrent.atomic.AtomicInteger(-1)
            beforeEachImage(r.t as StartRig) { id, img -> if (writesInto(img, block)) msg.compareAndSet(-1, id) }
            (r.t as StartRig).onNotify = { _, p ->
                val ack = if (StartRig.sid(p) == EvenHubMsg.SID && (p[7].toInt() and 0xFF) == EvenHubMsg.FLAG_ACK) EvenHubMsg.parseAck(StartRig.body(p)) else null
                if (ack != null && ack.ackType == EvenHubMsg.CMD_IMAGE + 1 && ack.msgId == msg.get() && refused.compareAndSet(false, true))
                    StartRig.reframe(p, Pb.cat(Pb.v(1, (EvenHubMsg.CMD_IMAGE + 1).toLong()), Pb.v(2, ack.msgId.toLong()), Pb.l(5, Pb.v(8, 5))))
                else p
            }
            r.shell.updateSettings { it.withTier(Transitions.Tier.SELECT, effects = listOf(Transitions.Effect.BATMAN.id)) }
            r.until({ "the block's first write refused (refused ${refused.get()}, writes on RIGHT ${writes.get()}, stage notes ${r.notes("stage").takeLast(4)})" }) {
                r.notes("stage").any { it.startsWith("the emblem block's write") && "failed" in it } }
            r.untilEmblem()
            assertEquals(StagedRecord.State.PROVEN, r.onLoop { r.shell.emblemRecordForTest()?.state }, "written again and counted")
            assertEquals(2, writes.get(), "RIGHT handed the block's write twice: the refused one and the one counted")
        } finally { r.close() }
    }

    /**
     * Stage A1Y item 8 (reader a: the foreign writer's `emblemReset()` had neither pin nor row): another writer's bytes in the
     * live cache mid-session drop the block's record with the atlas — the block may hold its bytes now — so no act draws from
     * the old record.
     */
    @Test
    fun anotherWriterInTheCacheDropsTheBlocksRecord_A1Y(): Unit = runBlocking {
        val r = TransitionShellTest.Rig(stage = 5)
        try {
            r.up { it.withTier(Transitions.Tier.SELECT, effects = listOf(Transitions.Effect.BATMAN.id)) }
            val first = assertNotNull(r.onLoop { r.shell.emblemRecordForTest() }, "the block written")
            assertEquals(StagedRecord.State.PROVEN, r.onLoop { first.state }, "and counted")
            // as `AtlasCarryTest`'s takeover: another driver's cache write through the same transport
            val foreign = CfwModes.cacheUpdate(listOf(CfwModes.CacheWrite(CfwModes.TEXTURE_CACHE_SIZE - 64, ByteArray(32) { 7 })))
            // stage A1Z: the pumps held, from the loop, until the wait has seen the record. `cacheWriter` names the LAST writer,
            // and the shell does its part by itself: the foreign flush's end cues a pump, which drops the block's record and
            // writes Main's pieces and the block again — its own name is on record a few milliseconds later, and a poll that
            // looked after that never saw the foreign one
            r.onLoop { r.shell.pumpHeldForTest = true }
            r.t.submit(FlushRequest(listOf(DisplayOp.CacheWrite(foreign)), 1L, "ATLAS", writer = "another-shell"))
            r.until("the foreign write is on record") { r.t.state.value.cacheWriter == "another-shell" }
            assertTrue(r.onLoop { r.shell.emblemRecordForTest() } === first, "the record stands until the shell's pump meets the foreign writer")
            r.shell.pumpHeldForTest = false; r.shell.postIdleTick()
            r.until("the block's record dropped") { r.onLoop { r.shell.emblemRecordForTest() } !== first }
        } finally { r.close() }
    }
}
