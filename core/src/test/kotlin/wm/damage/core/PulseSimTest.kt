package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import wm.damage.core.geom.LintError
import wm.damage.core.gfx.Zl
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.AaFrame
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.Pb

/**
 * `FIRMWARE.md` §8.6–§8.7 (build C4, DamageCaps bit 13): PULSE through the simulator, each rule written from the
 * contract's TEXT alone — the message's order of refusals and its values, the refusal's body, the schedule and its clear
 * at every release point, the timeline on the 32-tick grid with its envelope, level and post rule, the gate, the next
 * due time and the plan's W, the stale mark, flag 7, telemetry 42 and 43 and the thread. The pins the vectors cannot
 * hold (§8.10: the gate's failing branch, the torn read, telemetry) are here.
 */
class PulseSimTest {

    // ------------------------------------------------------------------------------------- §8.6 refusals
    /** §8.6's order: 8 (a self-test step) → 1 (15 B, 17 B) → 3 (no lease) → 14 (the word) → 9 (DRAW2) → 15 (ENGINE) →
     *  15 (flag 7) → 12 (each value one past its limit); at each limit taken; count 0 with every other field out of range
     *  taken; without bit 13 sub 9 is an unknown sub (16 B: 1; 3 B: 12). A refusal's 114 body is fields 1, 4, 10, 11 and
     *  the schedule stays as it was. */
    @Test
    fun aPulseIsRefusedInTheContractsOrderAndTakenAtEachLimit_8_6() {
        fun reason(m: ByteArray, features: Int = C4, flags: Int = STAGE7, setup: Rig.() -> Unit = {}): Int {
            val r = Rig(features, flags)
            r.setup()
            return if (r.msg(m)) 0 else r.reason()
        }
        val ok = pulse(0, 102_400, 2, 10, 64, 128)
        assertEquals(0, reason(ok))
        assertEquals(8, reason(byteArrayOf(16, 1) + ok) { assertTrue(msg(byteArrayOf(16, 0)), "the self-test's begin") }, "in a self-test step")
        assertEquals(1, reason(ok.copyOf(15)), "15 B"); assertEquals(1, reason(ok + 0), "17 B")
        assertEquals(3, reason(ok) { sim.conformanceLease(arm, false, now) }, "no lease")
        assertEquals(14, reason(ok) { sim.motionForTest(arm).holdWordForTest(true) }, "the engine word held")
        assertEquals(9, reason(ok, flags = STAGE7 and DamageMsg.FLAG_DRAW2.inv()), "DRAW2 clear")
        assertEquals(15, reason(ok, flags = STAGE7 and DamageMsg.FLAG_ENGINE.inv()), "ENGINE clear")
        assertEquals(15, reason(ok, flags = STAGE5), "flag 7 clear")
        // §8.6's values, one past each limit (12) and at it (taken): period 400 ticks a beat leaves attack + decay ≤ 400
        val past = mapOf(
            "count 257" to pulse(0, 102_400, 257, 10, 64, 128), "t0 65,537" to pulse(65_537, 102_400, 1, 10, 64, 128),
            "t0 −65,537" to pulse(-65_537, 102_400, 1, 10, 64, 128), "period 87,551" to pulse(0, 87_551, 1, 10, 64, 128),
            "period 1,048,577" to pulse(0, 1_048_577, 1, 10, 64, 128), "depth 0" to pulse(0, 102_400, 1, 0, 64, 128),
            "depth 26" to pulse(0, 102_400, 1, 26, 64, 128), "depth −26" to pulse(0, 102_400, 1, -26, 64, 128),
            "decay 0" to pulse(0, 102_400, 1, 10, 64, 0), "attack + decay 401" to pulse(0, 102_400, 1, 10, 201, 200),
            // t0 + ⌊(count − 1)·period / 256⌋ + attack + decay: 3,793 + 21·4,096 + 192 = 90,001
            "the end at 90,001" to pulse(3_793, 1_048_576, 22, 10, 64, 128))
        for ((why, m) in past) assertEquals(12, reason(m), why)
        val at = mapOf(
            "count 256" to pulse(-65_536, 87_552, 256, 10, 64, 128), "t0 65,536" to pulse(65_536, 102_400, 1, 10, 64, 128),
            "t0 −65,536" to pulse(-65_536, 102_400, 1, 10, 64, 128), "period 87,552" to pulse(0, 87_552, 1, 10, 64, 128),
            "period 1,048,576" to pulse(0, 1_048_576, 1, 10, 64, 128), "depth 25" to pulse(0, 102_400, 1, 25, 64, 128),
            "depth −25" to pulse(0, 102_400, 1, -25, 64, 128), "depth −1" to pulse(0, 102_400, 1, -1, 64, 128),
            "decay 1, attack 0" to pulse(0, 102_400, 1, 10, 0, 1), "attack + decay 400" to pulse(0, 102_400, 1, 10, 200, 200),
            "the end at 90,000" to pulse(3_792, 1_048_576, 22, 10, 64, 128))
        for ((why, m) in at) assertEquals(0, reason(m), why)
        assertEquals(0, reason(pulse(70_000, 1, 0, 99, 255, 0)), "count 0: the other fields are not read")
        assertEquals(1, reason(ok, features = C4 and BIT13.inv(), flags = STAGE5), "no bit 13, 16 B: an unknown sub's length")
        assertEquals(12, reason(byteArrayOf(26, 9, 0), features = C4 and BIT13.inv(), flags = STAGE5), "no bit 13, 3 B: an unknown sub")
        // the body and an unchanged schedule
        val r = Rig()
        assertTrue(r.msg(ok))
        val before = r.schedule()
        r.sim.conformanceSent(r.arm)
        assertFalse(r.msg(pulse(0, 102_400, 257, 10, 64, 128)))
        val sent = r.sim.conformanceSent(r.arm)
        assertEquals(listOf(1, 4, 10, 11), Pb.fields(sent.single().second).map { it.field }, "the refusal's body")
        assertEquals(before, r.schedule(), "a refusal changes nothing")
    }

    // ------------------------------------------------------------------------------------- §8.6 the timeline
    /** §8.6, worked by hand: b 50, depth 10, attack 64, decay 128, two beats 400 ticks apart (period 102,400) taken at
     *  tick 1,000 (T0 1,000). Each wake evaluates the latest grid point (T0 + 32·G) not after it: env Q12 up over attack
     *  and down over decay, L = b + ⌊b·depth·env / 409,600⌋, a post when L differs from E (the last posted while the mark
     *  is set, else b). A second wake at one grid point posts nothing; a late wake skips points; between swells the due
     *  time is the grid point at the next beat; past the last swell L = b and no due time. W is Pulse's due time less
     *  the clock (none before the first wake). */
    @Test
    fun theTimelineWorkedByHand_8_6() {
        for (arm in Arm.entries) {                                  // each lens plays its own copy
            val r = Rig(arm = arm)
            r.now = 1000
            assertTrue(r.msg(pulse(0, 102_400, 2, 10, 64, 128)))
            assertEquals(MotionSim.PLAN_FOREVER, r.w(), "$arm: no due time until a wake first evaluates")
            val want = listOf(
                1000L to (emptyList<Int>() to 32L),     // u 0: v 0, env 0
                1040L to (listOf(52) to 24L),           // u 32: env 2,048 → 50 + 2; due 1,064
                1064L to (listOf(55) to 32L),           // u 64 = attack: env 4,096 → 55; due 1,096
                1070L to (emptyList<Int>() to 26L),     // the same grid point again: nothing new
                1200L to (listOf(50) to 216L),          // late, u 192: v = attack + decay, env 0 → b, the mark clears; due 1,416
                1416L to (listOf(51) to 32L),           // beat 1 at s_1 = 400; u 416, v 16: env 1,024 → 51
                1600L to (listOf(50) to 8L),            // u 576, v 176: env 512 → 50 + 0 = b, posted (E 51)
                1608L to (emptyList<Int>() to MotionSim.PLAN_FOREVER))  // u 608 ≥ s_1 + 192: ended, no due time
            for ((t, e) in want) {
                r.wake(t)
                assertEquals(e.first, r.posts(), "$arm wake at $t: posted")
                assertEquals(e.second, r.w(), "$arm wake at $t: W")
            }
            assertEquals(5L, r.sim.pulseForTest(arm).posts, "telemetry 43's count")
            assertEquals(50, r.sim.pulseForTest(arm).lastPosted, "telemetry 42's level")
        }
    }

    /** §8.6's edges: T0 ahead (L = b, due at T0, a swelled panel goes back to b); a replace mid-swell continues from E; a
     *  `brightness` change mid-swell is followed; b 100 — a swell posts nothing, a dip does; b 0 or 1 — a dip posts the
     *  floor 2; count 0 mid-swell restores at the next wake; a W beside a drawing instance is the earlier of the two. */
    @Test
    fun theTimelinesEdges_8_6() {
        val r = Rig()
        r.now = 1000
        assertTrue(r.msg(pulse(0, 102_400, 1, 10, 64, 128)))
        r.wake(1064); assertEquals(listOf(55), r.posts())
        // a replace whose T0 is 100 ahead: L = b posts the restore, due at T0
        r.now = 1070; assertTrue(r.msg(pulse(100, 102_400, 1, 20, 64, 128)))
        r.wake(1070); assertEquals(listOf(50), r.posts(), "T0 ahead: the panel goes back to b"); assertEquals(100L, r.w())
        // a replace mid-swell continuing from E: the new schedule's level at its first point equals E → no post
        r.now = 1200; assertTrue(r.msg(pulse(0, 102_400, 1, 10, 64, 128)))
        r.wake(1264); assertEquals(listOf(55), r.posts())
        r.now = 1270; assertTrue(r.msg(pulse(-64, 102_400, 1, 10, 64, 128)))     // T0 1,206: its point 1,270 is u 64 → 55 = E
        r.wake(1270); assertEquals(emptyList(), r.posts(), "a replace mid-swell continues from E")
        // the stock byte read at each wake: b 80 at the same point → 80 + 8
        r.sim.conformanceBrightness(80); r.wake(1271); assertEquals(listOf(88), r.posts(), "a brightness change followed")
        // count 0 mid-swell: the next wake restores b once
        r.now = 1280; assertTrue(r.msg(pulse(0, 0, 0, 0, 0, 0)))
        r.wake(1280); assertEquals(listOf(80), r.posts(), "count 0: the restore"); r.wake(1290); assertEquals(emptyList(), r.posts())
        assertEquals(MotionSim.PLAN_FOREVER, r.w(), "no schedule: no due time")
        // b 100: a swell posts nothing, a dip does; b 1 and 0: a dip posts the floor 2
        for ((b, depth, level) in listOf(Triple(100, 10, null), Triple(100, -10, 90), Triple(1, -10, 2), Triple(0, -10, 2))) {
            val q = Rig(); q.now = 5000; q.sim.conformanceBrightness(b)
            assertTrue(q.msg(pulse(0, 102_400, 1, depth, 64, 128)))
            q.wake(5064)
            assertEquals(listOfNotNull(level), q.posts(), "b $b depth $depth")
        }
        // W beside a drawing instance: the earlier of the slots' and Pulse's
        val d = Rig(); d.now = 1000
        d.write(PROG4, prog(track(10, 8, seg(FILL, 8, kind = 9))))
        assertTrue(d.msg(play(0, 100, PROG4, 1)))
        assertTrue(d.msg(pulse(0, 102_400, 1, 10, 64, 128)))
        d.wake(1000)                                                 // the slot draws step 1 (step 2 at 1,100); Pulse due at 1,032
        assertEquals(32L, d.w(), "Pulse's 32 before the slot's 100")
        d.wake(1100)                                                 // step 2 drawn (step 3 at 1,200); Pulse due at 1,128 (u 96)
        assertEquals(28L, d.w(), "Pulse's 28 before the slot's 100")
    }

    /** §8.6 the stock gate: while the byte at 0x20074F2C is not 1 a wake posts nothing and changes neither the mark nor
     *  the last posted level; when it holds again the next wake posts. The torn read (the generation's retry): that wake
     *  posts nothing, changes nothing, and Pulse is due 32 ticks later. Telemetry 42 and 43 through the record. */
    @Test
    fun theGateTheTornReadAndTelemetry_8_6() {
        val r = Rig(); r.now = 1000
        assertTrue(r.msg(pulse(0, 102_400, 1, 10, 64, 128)))
        r.sim.displayGateForTest(r.arm, 2)
        r.wake(1064); assertEquals(emptyList(), r.posts(), "the gate does not hold")
        assertEquals(0, r.sim.pulseForTest(r.arm).lastPosted)
        r.sim.displayGateForTest(r.arm, 1)
        r.wake(1065); assertEquals(listOf(55), r.posts(), "the gate holds again")
        r.sim.displayGateForTest(r.arm, 0)
        r.wake(1300); assertEquals(emptyList(), r.posts(), "the restore held back"); assertTrue(r.sim.pulseForTest(r.arm).mark)
        r.sim.displayGateForTest(r.arm, 1)
        r.wake(1400); assertEquals(listOf(50), r.posts(), "the next wake that evaluates posts b"); assertFalse(r.sim.pulseForTest(r.arm).mark)
        // the torn read
        r.now = 2000
        assertTrue(r.msg(pulse(0, 102_400, 1, 10, 64, 128)))
        r.sim.pulseForTest(r.arm).tornReads = 1
        r.wake(2064); assertEquals(emptyList(), r.posts(), "a torn copy posts nothing"); assertEquals(32L, r.w(), "due 32 ticks later")
        r.wake(2096); assertEquals(listOf(53), r.posts(), "u 96: env 3,072 → 50 + 3")
        // telemetry 42 and 43 on a bit-13 build (0 and 0 before any post); neither without bit 13
        val t = r.telemetry()
        assertEquals(53L, t[42]); assertEquals(3L, t[43])
        assertEquals(listOf(0L, 0L), Rig().telemetry().let { listOf(it[42], it[43]) }, "none this boot")
        val no13 = Rig(C4 and BIT13.inv(), STAGE5).telemetry()
        assertFalse(42 in no13 || 43 in no13, "neither without bit 13")
    }

    /** §8.6 the stale mark: an accepted top-level PULSE leaves the panel-stale mark as it was (false stays false, true
     *  stays true) and presents nothing; a refused one marks it; in a batch it rides the batch's present. §5.2: a PULSE
     *  that is a boot's first engine message makes the thread (telemetry 30 bit 8). */
    @Test
    fun theStaleMarkAndTheThread_8_6() {
        val r = Rig()
        assertFalse(r.sim.motionForTest(r.arm).threadExists)
        val seq = r.lens.presentSeq
        assertFalse(r.lens.panelStale, "after the keyframe's present")
        assertTrue(r.msg(pulse(0, 102_400, 1, 10, 64, 128)))
        assertFalse(r.lens.panelStale, "accepted: false stays false"); assertEquals(seq, r.lens.presentSeq, "no present")
        assertTrue(r.sim.motionForTest(r.arm).threadExists, "the thread made by the PULSE")
        assertFalse(r.msg(pulse(0, 102_400, 257, 10, 64, 128)))
        assertTrue(r.lens.panelStale, "refused: marked")
        assertTrue(r.msg(pulse(0, 102_400, 1, 10, 64, 128)))
        assertTrue(r.lens.panelStale, "accepted: true stays true")
        val p = pulse(0, 102_400, 1, 10, 64, 128)
        assertTrue(r.msg(byteArrayOf(8, 1, p.size.toByte(), 0) + p), "a PULSE in a batch")
        assertFalse(r.lens.panelStale, "the batch's present"); assertEquals(seq + 1, r.lens.presentSeq)
    }

    // ------------------------------------------------------------------------------- §8.6 release points, flag 7
    /** §8.6: every release point clears the schedule — mode 11, FB_RELEASE, a lapse a message notices, a fresh acquire —
     *  and the next wake posts b once (the mark was set); a renewal and a live keyframe end nothing (it plays on). */
    @Test
    fun everyReleasePointEndsTheScheduleAndTheRestoreFollows_8_6() {
        val ends = mapOf<String, Rig.() -> Unit>(
            "mode 11" to { assertTrue(msg(byteArrayOf(11))) },
            "FB_RELEASE" to { sim.conformanceLease(arm, false, now) },
            "a lapse noticed" to { now = LAPSE; msg(pulse(0, 102_400, 1, 10, 64, 128)) },
            "a fresh acquire" to { now = LAPSE; sim.conformanceLease(arm, true, now) })
        val keeps = mapOf<String, Rig.() -> Unit>(
            "a renewal" to { sim.conformanceLease(arm, true, now) },
            "a live keyframe" to { assertTrue(msg(CfwModes.keyframe(Zl.encodeCfw(ByteArray(320 * 480) { 0x33 })))) })
        for ((why, act) in ends + keeps) {
            val r = Rig()
            // the lease from tick 1,000 lapses at 91,000. T0 = 89,000 − 65,536 = 23,464; beats every 4,096 ticks to the 38th
            // (its swell ends at 175,208); 89,064 is 64 ticks into beat 16 (55), 93,160 64 ticks into beat 17
            r.now = 89_000
            assertTrue(r.msg(pulse(-65_536, 1_048_576, 38, 10, 64, 128)), why)
            r.wake(89_064); assertEquals(listOf(55), r.posts(), why)
            r.act()
            r.wake(93_160)
            if (why in ends) {
                assertEquals(listOf(50), r.posts(), "$why: the restore once, no swell")
                r.wake(93_224); assertEquals(emptyList(), r.posts(), why)
                assertFalse(r.sim.pulseForTest(r.arm).scheduled, why)
                assertEquals(0, r.lens.damageFlags and FLAG7, "$why: flag 7 clear")
            } else {
                assertEquals(emptyList(), r.posts(), "$why: beat 17 at 55 again, E 55")
                assertTrue(r.sim.pulseForTest(r.arm).scheduled, "$why: it plays on")
                assertEquals(FLAG7, r.lens.damageFlags and FLAG7, why)
            }
        }
    }

    /** §8.7 flag 7: a FLAGS_SET of bit 7 alone is taken (status 0) on a bit-13 build — ENGINE is checked where it is
     *  used — and unsupported without bit 13; without the lease, status 3. A disarm ends nothing: the schedule plays on. */
    @Test
    fun flag7AloneIsTakenAndADisarmEndsNothing_8_7() {
        for ((features, want) in listOf(C4 to DamageMsg.STATUS_OK, (C4 and BIT13.inv()) to DamageMsg.STATUS_UNSUPPORTED)) {
            val r = Rig(features, STAGE5)
            r.sim.conformanceControl(r.arm, DamageMsg.OP_FLAGS_SET, FLAG7, r.now)
            assertEquals(want, r.sim.damageStatus(r.arm), "features 0x${features.toString(16)}")
        }
        val n = Rig(); n.sim.conformanceLease(n.arm, false, n.now)
        n.sim.conformanceControl(n.arm, DamageMsg.OP_FLAGS_SET, FLAG7, n.now)
        assertEquals(DamageMsg.STATUS_NO_LEASE, n.sim.damageStatus(n.arm))
        val r = Rig(); r.now = 1000
        assertTrue(r.msg(pulse(0, 102_400, 1, 10, 64, 128)))
        r.sim.conformanceControl(r.arm, DamageMsg.OP_FLAGS_SET, STAGE5, r.now)
        r.wake(1064); assertEquals(listOf(55), r.posts(), "a disarm ends nothing")
    }

    /** The encoder and the DSL (§8.6): the bytes, little-endian, and the values linted as the glasses refuse them. */
    @Test
    fun theEncoderWritesSection86sBytesAndLintsItsValues_8_6() {
        assertEquals(pulse(-100, 102_400, 2, -10, 64, 128).toList(), wm.damage.core.motion.Motion.pulse(-100, 102_400, 2, -10, 64, 128).toList())
        assertEquals(byteArrayOf(26, 9).toList() + List(14) { 0.toByte() }, wm.damage.core.motion.Motion.pulseEnd().toList())
        for (bad in listOf<() -> ByteArray>({ CfwModes.motionPulse(0, 102_400, 257, 10, 64, 128) }, { CfwModes.motionPulse(0, 102_400, 1, 0, 64, 128) },
                { CfwModes.motionPulse(0, 102_400, 1, 10, 201, 200) }, { CfwModes.motionPulse(-65_535, 1_048_576, 39, 10, 64, 128) },
                { CfwModes.motionPulse(0, 87_551, 1, 10, 64, 128) }, { CfwModes.motionPulse(65_537, 102_400, 1, 10, 64, 128) }))
            assertFailsWith<LintError> { bad() }
    }

    // ------------------------------------------------------------------------------------------------ the rig (`BeatsSimTest`'s too)
    internal class Rig(val features: Int = C4, flags: Int = STAGE7, val arm: Arm = Arm.RIGHT, start: Long = 1000L) {
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features; it.clockIsOsTick = true }
        var now = start
        private val telemetry = ArrayList<ByteArray>()
        val lens get() = if (arm == Arm.LEFT) sim.left else sim.right
        fun msg(m: ByteArray) = sim.conformanceMessage(arm, m, now)
        fun reason() = sim.refusalRecord(arm)[1]
        fun wake(at: Long) { now = at; sim.conformanceWake(arm, now) }
        fun posts() = sim.conformancePosts(arm)
        fun w() = sim.conformancePlan(arm, now)
        fun write(off4: Int, b: ByteArray) = assertTrue(msg(byteArrayOf(19) + u16(off4) + u16(b.size) + b), "mode 19 at $off4")
        fun schedule() = sim.pulseForTest(arm).let { listOf(it.t0, it.attack, it.decay, it.starts.toList(), it.depths.toList()) }
        /** Telemetry (field 111) from RIGHT, as a map of its varints. */
        fun telemetry(): Map<Int, Long> {
            telemetry.clear()
            sim.conformanceControl(Arm.RIGHT, DamageMsg.OP_TELEMETRY, 9, now)
            val f = AaFrame.Reassembler { }.offer(telemetry.single())!!
            return Pb.fields(Pb.bytesField(f.payload, 111)!!).associate { it.field to it.varint!! }
        }
        init {
            sim.attachListener(object : GlassFirmwareSim.SimDiag {
                override fun event(kind: String, detail: String) {}
                override fun notify(arm: Arm, packet: ByteArray) { val f = AaFrame.Reassembler { }.offer(packet); if (f != null && Pb.bytesField(f.payload, 111) != null) telemetry += packet }
                override fun panelChanged(arm: Arm) {}
            })
            sim.conformanceLease(arm, true, now)
            sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, flags, now)
            assertTrue(msg(CfwModes.keyframe(Zl.encodeCfw(ByteArray(320 * 480) { 0x33 }))), "the keyframe")
        }
    }

    internal companion object {
        const val C4 = 0x3DFF
        const val BIT13 = 1 shl 13
        const val FLAG7 = 1 shl 7
        /** Stage 5's flags (DRAW2 · ENGINE · BIND · ZWRITE · EFFECTS) and stage 7's (§8.7: 0xfc). */
        const val STAGE5 = 0x7C
        const val STAGE7 = 0xFC
        /** A clock past the lease from tick 1,000 (90,000 ticks). */
        const val LAPSE = 91_500L
        const val PROG4 = 64
        const val FILL = 1                                   // §5.4 verb 1 (MotionSim.FILL)

        fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        fun u32(v: Long) = ByteArray(4) { ((v shr (8 * it)) and 0xFF).toByte() }
        /** §8.6: `[26][9] t0 s32 · period u32 · count u16 · depth s8 · attack u8 · decay u16`, little-endian — this file's
         *  own encoder, so values out of range can be sent. */
        fun pulse(t0: Int, period: Long, count: Int, depth: Int, attack: Int, decay: Int) =
            byteArrayOf(26, 9) + u32(t0.toLong()) + u32(period) + u16(count) + byteArrayOf(depth.toByte(), attack.toByte()) + u16(decay)
        /** §5.4 a version-1 program (as `BindSimTest`'s): a FILL segment of level [kind] (32 B), a track of one rect at
         *  (0, y) 64 wide over backdrop 2, the 4-byte header. */
        fun seg(verb: Int, steps: Int, kind: Int = 0) = byteArrayOf(verb.toByte(), steps.toByte(), 0, kind.toByte()) + ByteArray(28)
        fun track(y: Int, h: Int, vararg segs: ByteArray) =
            byteArrayOf(segs.size.toByte(), 2, 0, 0) + u16(0) + u16(y) + u16(64) + u16(h) + segs.fold(ByteArray(0)) { a, s -> a + s }
        fun prog(vararg tracks: ByteArray): ByteArray {
            val body = tracks.fold(ByteArray(0)) { a, t -> a + t }
            return byteArrayOf(1, tracks.size.toByte()) + u16(4 + body.size) + body
        }
        fun play(slot: Int, period: Int, prog4: Int, tag: Int) =
            byteArrayOf(26, 0, slot.toByte(), period.toByte()) + u16(prog4) + u16(tag) + u16(0) + ByteArray(8)
    }
}
