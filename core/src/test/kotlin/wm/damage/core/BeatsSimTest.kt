package wm.damage.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import wm.damage.core.PulseSimTest.Companion.FILL
import wm.damage.core.PulseSimTest.Companion.FLAG7
import wm.damage.core.PulseSimTest.Companion.LAPSE
import wm.damage.core.PulseSimTest.Companion.PROG4
import wm.damage.core.PulseSimTest.Companion.STAGE5
import wm.damage.core.PulseSimTest.Companion.STAGE7
import wm.damage.core.PulseSimTest.Companion.play
import wm.damage.core.PulseSimTest.Companion.prog
import wm.damage.core.PulseSimTest.Companion.pulse
import wm.damage.core.PulseSimTest.Companion.seg
import wm.damage.core.PulseSimTest.Companion.track
import wm.damage.core.PulseSimTest.Companion.u16
import wm.damage.core.PulseSimTest.Companion.u32
import wm.damage.core.PulseSimTest.Rig
import wm.damage.core.geom.LintError
import wm.damage.core.gfx.Zl
import wm.damage.core.motion.Motion
import wm.damage.core.sim.MotionSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.CfwModes.Beat
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.Pb

/**
 * `FIRMWARE.md` §8.6 "BEATS" (DamageCaps bit 26) through the simulator, on `PulseSimTest`'s rig: that class's tests of
 * PULSE, each with its twin for sub 10, the two forms replacing each other, and [Second] — the section read a second time,
 * apart from the model, and compared with it at every wake of random schedules in both forms.
 */
class BeatsSimTest {

    // ------------------------------------------------------------------------------------- §8.6 refusals
    /** The order: 8 (a self-test step) → 1 → 3 → 14 → 9 → 15 (ENGINE) → 15 (flag 7) → 12, each message failing every later
     *  check too, so an order changed by one place answers otherwise. (4, no shadow: the model's shadow always exists.) */
    @Test
    fun aBeatsIsRefusedInTheContractsOrder_8_6() {
        fun reason(m: ByteArray, features: Int = NX, flags: Int = STAGE7, setup: Rig.() -> Unit = {}): Int {
            val r = Rig(features, flags)
            r.setup()
            return if (r.msg(m)) 0 else r.reason()
        }
        val ok = beats(0, 64, 128, 0 to 10, 500 to -20)
        val bad = beats(0, 64, 128, 0 to 10, 341 to -20)                    // the values' 12
        val noLease: Rig.() -> Unit = { sim.conformanceLease(arm, false, now) }
        val held: Rig.() -> Unit = { sim.motionForTest(arm).holdWordForTest(true) }
        val bare = STAGE7 and (DamageMsg.FLAG_DRAW2 or DamageMsg.FLAG_ENGINE or FLAG7).inv()
        assertEquals(0, reason(ok))
        assertEquals(8, reason(byteArrayOf(16, 1) + bad.copyOf(11)) { assertTrue(msg(byteArrayOf(16, 0)), "the self-test's begin") }, "in a self-test step")
        for ((why, m) in mapOf("2 B" to ok.copyOf(2), "3 B" to ok.copyOf(3), "7 B: half a count" to ok.copyOf(7), "11 B" to ok.copyOf(11),
                "12 B, count 2" to ok.copyOf(12), "one short" to ok.copyOf(19), "one long" to ok + 0, "count 3 for two beats" to beats(0, 64, 128, 0 to 10, 500 to 9, count = 3),
                "count 1 for two beats" to beats(0, 64, 128, 0 to 10, 500 to 9, count = 1))) {
            assertEquals(1, reason(m), why)
            assertEquals(1, reason(m, flags = bare, setup = noLease), "$why: before the lease")
        }
        assertEquals(3, reason(bad, flags = bare) { noLease(); held() }, "no lease")
        assertEquals(14, reason(bad, flags = bare, setup = held), "the engine word held")
        assertEquals(9, reason(bad, flags = bare), "DRAW2 clear")
        assertEquals(15, reason(bad, flags = STAGE7 and DamageMsg.FLAG_ENGINE.inv()), "ENGINE clear")
        assertEquals(15, reason(bad, flags = STAGE5), "flag 7 clear")
        assertEquals(12, reason(bad), "the values")
        // without bit 26 sub 10 is an unknown sub: any length but 3 B is 1, 3 B is 12, whatever the flags hold; sub 9 stands
        for (features in listOf(NX and BIT26.inv(), 0x1FFDFF, 0x3DFF)) {
            val what = "features 0x${features.toString(16)}"
            assertEquals(1, reason(ok, features), "$what: an unknown sub's length")
            assertEquals(12, reason(byteArrayOf(26, 10, 0), features), "$what, 3 B: an unknown sub")
            assertEquals(0, reason(pulse(0, 102_400, 2, 10, 64, 128), features), "$what: sub 9")
        }
        assertEquals(1, reason(ok, NX and (1 shl 13).inv(), STAGE5), "bit 26 without bit 13 is no BEATS")
    }

    /** The values (12), each one past its limit and at it, and a refusal's 114 body and its unchanged schedule. */
    @Test
    fun aBeatsIsRefusedPastEachLimitAndTakenAtIt_8_6() {
        fun reason(m: ByteArray): Int = Rig(NX).let { r -> if (r.msg(m)) 0 else r.reason() }
        fun row(n: Int, gap: Int, depth: Int = 10) = Array(n) { it * gap to depth }
        val past = mapOf(
            "count 0 in 12 B" to beats(0, 64, 128), "count 257 in 1,040 B" to beats(-65_536, 64, 128, *row(257, 342)),
            "t0 65,537" to beats(65_537, 64, 128, 0 to 10), "t0 −65,537" to beats(-65_537, 64, 128, 0 to 10),
            "byte 9 is 1" to beats(0, 64, 128, 0 to 10, zero = 1), "byte 9 is 0x80" to beats(0, 64, 128, 0 to 10, zero = 0x80),
            "decay 0" to beats(0, 64, 0, 0 to 10), "the first depth 0" to beats(0, 64, 128, 0 to 0, 500 to 10),
            "the last depth 0" to beats(0, 64, 128, 0 to 10, 500 to 0), "a depth 26" to beats(0, 64, 128, 0 to 10, 500 to 26, 1000 to 10),
            "a depth −26" to beats(0, 64, 128, 0 to 10, 500 to -26, 1000 to 10), "depth −128" to beats(0, 64, 128, 0 to -128),
            "a gap of 341" to beats(0, 64, 128, 0 to 10, 341 to 10), "the last gap 341" to beats(0, 64, 128, 0 to 10, 342 to 10, 683 to 10),
            "attack + decay 400, a gap of 399" to beats(0, 200, 200, 0 to 10, 399 to 10), "two beats at one start" to beats(0, 64, 128, 500 to 10, 500 to 10),
            "falling starts" to beats(0, 64, 128, 1000 to 10, 500 to 10), "the end at 90,001" to beats(0, 64, 128, 0 to 10, 89_809 to 10),
            "the end at 90,001 by t0" to beats(65_536, 64, 128, 24_273 to 10), "the greatest start" to beats(-65_536, 0, 1, 0xFFFFFF to 10),
            "the greatest decay" to beats(24_466, 0, 65_535, 0 to 10))
        for ((why, m) in past) assertEquals(12, reason(m), why)
        val at = mapOf(
            "count 1" to beats(0, 64, 128, 0 to 10), "count 256" to beats(0, 64, 128, *row(256, 342)), "t0 65,536" to beats(65_536, 64, 128, 0 to 10),
            "t0 −65,536" to beats(-65_536, 64, 128, 0 to 10), "depths 25, −25, 1 and −1" to beats(0, 64, 128, 0 to 25, 342 to -25, 684 to 1, 1026 to -1),
            "attack 0, decay 1" to beats(0, 0, 1, 0 to 10), "attack 255" to beats(0, 255, 1, 0 to 10, 342 to 10),
            "attack + decay 400, a gap of 400" to beats(0, 200, 200, 0 to 10, 400 to 10), "a first start of 1" to beats(0, 64, 128, 1 to 10),
            "the end at 90,000" to beats(0, 64, 128, 0 to 10, 89_808 to 10), "the end at 90,000 by t0" to beats(65_536, 64, 128, 24_272 to 10),
            "a first start past 65,536" to beats(-65_536, 64, 128, 155_344 to 10), "the greatest decay" to beats(24_465, 0, 65_535, 0 to 10))
        for ((why, m) in at) assertEquals(0, reason(m), why)
        val r = Rig(NX)
        assertTrue(r.msg(beats(0, 64, 128, 0 to 10, 500 to -20)))
        val before = r.schedule()
        for (m in listOf(past.getValue("a depth −26"), beats(0, 64, 128, 0 to 10).copyOf(11))) {
            r.sim.conformanceSent(r.arm)
            assertFalse(r.msg(m))
            assertEquals(listOf(1, 4, 10, 11), Pb.fields(r.sim.conformanceSent(r.arm).single().second).map { it.field }, "the refusal's body")
            assertEquals(before, r.schedule(), "a refusal changes nothing")
        }
    }

    // ------------------------------------------------------------------------------------- §8.6 the timeline
    /** By hand: b 50, attack 64, decay 128, T0 1,024 (t0 24 at tick 1,000), beats at 100, 450 and 1,000 with depths 10, −20
     *  and 25. */
    @Test
    fun theTimelineWorkedByHand_8_6() {
        for (arm in Arm.entries) {                                  // each lens plays its own copy
            val r = Rig(NX, arm = arm)
            assertTrue(r.msg(beats(24, 64, 128, 100 to 10, 450 to -20, 1000 to 25)))
            assertEquals(MotionSim.PLAN_FOREVER, r.w(), "$arm: no due time until a wake first evaluates")
            val want = listOf(
                1000L to (emptyList<Int>() to 24L),     // before T0: due at T0
                1030L to (emptyList<Int>() to 122L),    // u 0, the first beat at 100: due at its grid point 128, tick 1,152
                1152L to (listOf(52) to 32L),           // u 128, v 28: env 1,792 → 50 + 2
                1184L to (listOf(54) to 32L),           // u 160, v 60: env 3,840 → 50 + 4
                1216L to (listOf(53) to 32L),           // u 192, v 92: env 3,200 → 50 + 3
                1300L to (listOf(51) to 12L),           // late, u 256, v 156: env 1,152 → 50 + 1; due 1,312
                1312L to (listOf(50) to 32L),           // u 288, v 188: env 128 → b, still under way
                1344L to (emptyList<Int>() to 160L),    // u 320, v 220: between swells; beat 1 at 450, its grid point 480
                1504L to (listOf(46) to 32L),           // u 480, v 30: env 1,920, depth −20 → 50 − 4
                1536L to (listOf(41) to 32L),           // u 512, v 62: env 3,968 → 50 − 9
                1700L to (listOf(50) to 348L),          // late, u 672, v 222: b; beat 2 at 1,000, its grid point 1,024
                2060L to (listOf(54) to 20L),           // u 1,024, v 24: env 1,536, depth 25 → 50 + 4
                2080L to (listOf(60) to 32L),           // u 1,056, v 56: env 3,584 → 50 + 10
                2215L to (listOf(50) to 25L),           // u 1,184, v 184: env 256 → b
                2240L to (emptyList<Int>() to MotionSim.PLAN_FOREVER))  // u 1,216 ≥ 1,192: ended, no due time
            for ((t, e) in want) {
                r.wake(t)
                assertEquals(e.first, r.posts(), "$arm wake at $t: posted")
                assertEquals(e.second, r.w(), "$arm wake at $t: W")
            }
            assertEquals(11L, r.sim.pulseForTest(arm).posts, "telemetry 43's count")
            assertEquals(50, r.sim.pulseForTest(arm).lastPosted, "telemetry 42's level")
        }
    }

    /** The edges: a wake that comes a whole swell late makes none up; T0 ahead sends a swelled panel back to b; a replace
     *  mid-swell continues from E; a `brightness` change mid-swell is followed; sub 9's count 0 clears a BEATS and the next
     *  wake restores; b 100, 1 and 0; W beside a drawing instance is the earlier of the two. */
    @Test
    fun theTimelinesEdges_8_6() {
        val r = Rig(NX)
        assertTrue(r.msg(beats(0, 64, 128, 0 to 10, 500 to 20, 1000 to -10)))
        r.wake(1064); assertEquals(listOf(55), r.posts())
        r.wake(2070); assertEquals(listOf(46), r.posts(), "u 1,056, v 56 of beat 2: env 3,584, depth −10 → 50 − 4; beat 1 is passed over"); assertEquals(18L, r.w())
        r.now = 2090; assertTrue(r.msg(beats(100, 64, 128, 0 to 20)))
        r.wake(2090); assertEquals(listOf(50), r.posts(), "T0 ahead: the panel goes back to b"); assertEquals(100L, r.w())
        r.now = 3000; assertTrue(r.msg(beats(0, 64, 128, 0 to 10)))
        r.wake(3064); assertEquals(listOf(55), r.posts())
        r.now = 3070; assertTrue(r.msg(beats(-564, 64, 128, 0 to -25, 500 to 10)))     // its point 3,070 is u 564, v 64 → 55 = E
        r.wake(3070); assertEquals(emptyList(), r.posts(), "a replace mid-swell continues from E")
        r.sim.conformanceBrightness(80); r.wake(3071); assertEquals(listOf(88), r.posts(), "a brightness change followed")
        r.now = 3080; assertTrue(r.msg(pulse(0, 0, 0, 0, 0, 0)))
        assertFalse(r.sim.pulseForTest(r.arm).scheduled, "count 0 clears a BEATS")
        r.wake(3080); assertEquals(listOf(80), r.posts(), "count 0: the restore"); r.wake(3090); assertEquals(emptyList(), r.posts())
        assertEquals(MotionSim.PLAN_FOREVER, r.w(), "no schedule: no due time")
        for ((b, depth, level) in listOf(Triple(100, 10, null), Triple(100, -10, 90), Triple(1, -10, 2), Triple(0, -10, 2), Triple(90, 25, 100))) {
            val q = Rig(NX); q.now = 5000; q.sim.conformanceBrightness(b)
            assertTrue(q.msg(beats(0, 64, 128, 0 to depth)))
            q.wake(5064)
            assertEquals(listOfNotNull(level), q.posts(), "b $b depth $depth")
        }
        val d = Rig(NX)
        d.write(PROG4, prog(track(10, 8, seg(FILL, 8, kind = 9))))
        assertTrue(d.msg(play(0, 100, PROG4, 1)))
        assertTrue(d.msg(beats(0, 64, 128, 0 to 10)))
        d.wake(1000); assertEquals(32L, d.w(), "Pulse's 32 before the slot's 100")
        d.wake(1100); assertEquals(28L, d.w(), "Pulse's 28 before the slot's 100")
    }

    /** The gate, the torn read and telemetry 42 and 43, as PULSE's. */
    @Test
    fun theGateTheTornReadAndTelemetry_8_6() {
        val r = Rig(NX)
        assertTrue(r.msg(beats(0, 64, 128, 0 to 10, 1000 to -10)))
        r.sim.displayGateForTest(r.arm, 2)
        r.wake(1064); assertEquals(emptyList(), r.posts(), "the gate does not hold")
        assertEquals(0, r.sim.pulseForTest(r.arm).lastPosted)
        r.sim.displayGateForTest(r.arm, 1)
        r.wake(1065); assertEquals(listOf(55), r.posts(), "the gate holds again")
        r.sim.displayGateForTest(r.arm, 0)
        r.wake(1300); assertEquals(emptyList(), r.posts(), "the restore held back"); assertTrue(r.sim.pulseForTest(r.arm).mark)
        r.sim.displayGateForTest(r.arm, 1)
        r.wake(1400); assertEquals(listOf(50), r.posts(), "the next wake that evaluates posts b"); assertFalse(r.sim.pulseForTest(r.arm).mark)
        r.sim.pulseForTest(r.arm).tornReads = 1
        r.wake(2064); assertEquals(emptyList(), r.posts(), "a torn copy posts nothing"); assertEquals(32L, r.w(), "due 32 ticks later")
        r.wake(2096); assertEquals(listOf(46), r.posts(), "u 1,088, v 88: env 3,328, depth −10 → 50 − 4")
        val t = r.telemetry()
        assertEquals(46L, t[42]); assertEquals(3L, t[43])
    }

    /** The stale mark, the present, the batch — at an odd byte of it — and the thread, as PULSE's. */
    @Test
    fun theStaleMarkTheBatchAndTheThread_8_6() {
        val r = Rig(NX)
        val m = beats(0, 64, 128, 0 to 10, 500 to -20)
        assertFalse(r.sim.motionForTest(r.arm).threadExists)
        val seq = r.lens.presentSeq
        assertFalse(r.lens.panelStale, "after the keyframe's present")
        assertTrue(r.msg(m))
        assertFalse(r.lens.panelStale, "accepted: false stays false"); assertEquals(seq, r.lens.presentSeq, "no present")
        assertTrue(r.sim.motionForTest(r.arm).threadExists, "the thread made by the BEATS")
        val want = r.schedule()
        assertFalse(r.msg(beats(0, 64, 0, 0 to 10)))
        assertTrue(r.lens.panelStale, "refused: marked")
        assertTrue(r.msg(m))
        assertTrue(r.lens.panelStale, "accepted: true stays true")
        assertTrue(r.msg(pulse(0, 0, 0, 0, 0, 0)))
        val before = byteArrayOf(26, 2, 0xFF.toByte())                                  // a CLOSE of 3 B puts the BEATS at an odd byte
        assertTrue(r.msg(byteArrayOf(8, 2) + u16(before.size) + before + u16(m.size) + m), "a BEATS in a batch")
        assertFalse(r.lens.panelStale, "the batch's present"); assertEquals(seq + 1, r.lens.presentSeq)
        assertEquals(want, r.schedule(), "the batch's BEATS is the schedule")
    }

    // ------------------------------------------------------------------------------- §8.6 release points, flag 7
    /** Every release point clears a BEATS and the next wake posts b once; a renewal, a live keyframe and a disarm end nothing. */
    @Test
    fun everyReleasePointEndsTheScheduleAndTheRestoreFollows_8_6() {
        val ends = mapOf<String, Rig.() -> Unit>(
            "mode 11" to { assertTrue(msg(byteArrayOf(11))) },
            "FB_RELEASE" to { sim.conformanceLease(arm, false, now) },
            "a lapse noticed" to { now = LAPSE; assertFalse(msg(beats(0, 64, 128, 0 to 10))) },
            "a fresh acquire" to { now = LAPSE; sim.conformanceLease(arm, true, now) })
        val keeps = mapOf<String, Rig.() -> Unit>(
            "a renewal" to { sim.conformanceLease(arm, true, now) },
            "a live keyframe" to { assertTrue(msg(CfwModes.keyframe(Zl.encodeCfw(ByteArray(320 * 480) { 0x33 })))) },
            "a disarm of flag 7" to { sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, STAGE5, now) })
        for ((why, act) in ends + keeps) {
            val r = Rig(NX)
            // the lease from tick 1,000 lapses at 91,000; T0 89,000, beats at 0 and 4,096, each at 55 after 64 ticks
            r.now = 89_000
            assertTrue(r.msg(beats(0, 64, 128, 0 to 10, 4096 to 10)), why)
            r.wake(89_064); assertEquals(listOf(55), r.posts(), why)
            r.act()
            r.wake(93_160)
            if (why in ends) {
                assertEquals(listOf(50), r.posts(), "$why: the restore once, no swell")
                r.wake(93_224); assertEquals(emptyList(), r.posts(), why)
                assertFalse(r.sim.pulseForTest(r.arm).scheduled, why)
            } else {
                assertEquals(emptyList(), r.posts(), "$why: beat 1 at 55 again, E 55")
                assertTrue(r.sim.pulseForTest(r.arm).scheduled, "$why: it plays on")
            }
        }
    }

    // ------------------------------------------------------------------------------------- §8.6 the two forms
    /** Either form replaces the other whole, taken by hand: nothing of the schedule before it is left. */
    @Test
    fun eachFormReplacesTheOtherWhole_8_6() {
        val r = Rig(NX)
        assertTrue(r.msg(pulse(0, 102_400, 8, 10, 64, 128)))
        r.wake(1064); assertEquals(listOf(55), r.posts())
        r.now = 1100; assertTrue(r.msg(beats(0, 32, 64, 0 to -20, 1000 to 20)))
        r.wake(1132); assertEquals(listOf(40), r.posts(), "the BEATS' first dip")
        r.wake(1564); assertEquals(listOf(50), r.posts(), "u 448: none of the PULSE's beats"); assertEquals(560L, r.w(), "due at 1,100 + 1,024")
        r.now = 1600; assertTrue(r.msg(pulse(0, 102_400, 2, 10, 64, 128)))
        r.wake(1664); assertEquals(listOf(55), r.posts(), "the PULSE's first swell")
        r.wake(2100); assertEquals(listOf(54), r.posts(), "u 480, v 80 of beat 1: env 3,584 → 50 + 4")
        r.wake(2700); assertEquals(listOf(50), r.posts(), "ended: none of the BEATS' beats"); assertEquals(MotionSim.PLAN_FOREVER, r.w())
    }

    /** A PULSE's own beats sent as a BEATS answer as the PULSE does: random schedules and random acts on two rigs, the
     *  levels, W and the records compared after each. */
    @Test
    fun aBeatsOfAPulsesOwnBeatsAnswersAsThePulse_8_6() {
        var posts = 0
        for (seed in 0 until 200) {
            val rnd = Random(9_000 + seed)
            val (a, b) = List(2) { Rig(NX, arm = Arm.entries[seed % 2]) }
            repeat(40) {
                val now = a.now + rnd.nextInt(0, 300)
                a.now = now; b.now = now
                when (rnd.nextInt(8)) {
                    0, 1 -> { val s = pulseIn(rnd)
                              val ma = pulse(s.t0, s.period, s.count, s.depth, s.attack, s.decay)
                              val mb = beats(s.t0, s.attack, s.decay, *Array(s.count) { k -> (k * s.period / 256).toInt() to s.depth })
                              assertTrue(a.msg(ma), "seed $seed: $s"); assertTrue(b.msg(mb), "seed $seed: $s") }
                    2 -> { val n = rnd.nextInt(0, 256); a.sim.conformanceBrightness(n); b.sim.conformanceBrightness(n) }
                    else -> { a.wake(now); b.wake(now) }
                }
                val pa = a.posts()
                posts += pa.size
                assertEquals(pa, b.posts(), "seed $seed at $now")
                assertEquals(a.w(), b.w(), "seed $seed at $now: W")
                assertEquals(a.schedule(), b.schedule(), "seed $seed at $now")
            }
        }
        assertTrue(posts > 500, "the runs post: $posts")
    }

    // ------------------------------------------------------------------------------------- §8.6 read a second time
    /** [Second] against the model: random schedules in both forms, in and outside the limits, replaces, count 0, brightness,
     *  the gate, torn reads, late wakes and wakes at the due time, both lenses, the clock across the u32 wrap. Compared at
     *  every step: taken or the reason, the levels posted, W, the last level, the count, the mark. */
    @Test
    fun theModelAgreesWithASecondReadingAtEveryWake_8_6() {
        val seen = java.util.TreeMap<String, Int>()
        fun count(what: String, n: Int = 1) { seen.merge(what, n, Int::plus) }
        for (seed in 0 until 600) for (arm in Arm.entries) {
            val rnd = Random(77_000 + 2 * seed + arm.ordinal)
            val r = Rig(NX, arm = arm, start = if (seed % 3 == 0) (U32 - rnd.nextLong(0, 60_000)) and U32 else rnd.nextLong(0, 1L shl 31))
            val o = Second(50)
            repeat(120) { step ->
                val at = "seed $seed $arm step $step"
                val due = o.w(r.now)
                val ahead = when (rnd.nextInt(6)) {
                    0 -> 0L
                    1, 2, 3 -> if (due != null && due < 20_000) due + rnd.nextLong(0, 3) else rnd.nextLong(0, 200)
                    4 -> rnd.nextLong(0, 200)
                    else -> rnd.nextLong(0, 4_000)
                }
                r.now = (r.now + ahead) and U32
                r.sim.conformanceLease(arm, true, r.now)                                          // a renewal ends nothing
                when (rnd.nextInt(14)) {
                    0 -> { val m = if (rnd.nextBoolean()) pulseIn(rnd).let { pulse(it.t0, it.period, it.count, it.depth, it.attack, it.decay) } else beatsIn(rnd)
                           val m2 = if (rnd.nextInt(3) == 0) bent(rnd, m) else m
                           val want = o.take(m2, r.now)
                           val got = if (r.msg(m2)) 0 else r.reason()
                           assertEquals(want, got, "$at: ${m2.take(12)} … ${m2.size} B")
                           count("sub ${m2[1]} answered $want") }
                    1 -> if (rnd.nextInt(4) == 0) { assertTrue(r.msg(pulse(0, 0, 0, 0, 0, 0))); o.clear(); count("count 0") }
                    2 -> { val n = if (rnd.nextInt(4) == 0) rnd.nextInt(0, 256) else rnd.nextInt(2, 101); r.sim.conformanceBrightness(n); o.b = n }
                    3 -> { val g = if (rnd.nextInt(3) == 0) rnd.nextInt(0, 3) else 1; r.sim.displayGateForTest(arm, g); o.gate = g == 1 }
                    4 -> if (rnd.nextInt(3) == 0) { r.sim.pulseForTest(arm).tornReads = 1; o.torn = true }
                    else -> { r.wake(r.now); o.wake(r.now); count("wakes in ${o.form}") }
                }
                val posts = r.posts()
                assertEquals(o.takePosts(), posts, "$at at ${r.now}: posted")
                assertEquals(o.w(r.now) ?: MotionSim.PLAN_FOREVER, r.w(), "$at at ${r.now}: W")
                val p = r.sim.pulseForTest(arm)
                assertEquals(Triple(o.last, o.posts, o.mark), Triple(p.lastPosted, p.posts, p.mark), "$at: the last level, the count, the mark")
                count("posts in ${o.form}", posts.size)
            }
        }
        println("BeatsSimTest: the second reading agreed over $seen")
        for ((what, least) in mapOf("sub 9 answered 0" to 1000, "sub 9 answered 12" to 100, "sub 10 answered 0" to 1000, "sub 10 answered 12" to 100,
                "sub 10 answered 1" to 50, "posts in BEATS" to 5000, "posts in PULSE" to 5000, "count 0" to 500))
            assertTrue((seen[what] ?: 0) >= least, "$what: ${seen[what]} of at least $least — $seen")
    }

    /** `FIRMWARE.md` §8.6 read apart from the model: a taken message is laid out ONCE as a table over the grid — beat by
     *  beat, each beat marking the grid points its swell covers with its envelope and depth, and each point its next due
     *  time — and a wake only looks its grid point up. The message's own bytes are read here, not through the model. */
    private class Second(var b: Int) {
        var gate = true
        var torn = false
        var last = 0
        var posts = 0L
        var mark = false
        var form = "none"
        private val out = ArrayList<Int>()
        private var t0 = 0L
        private var env = IntArray(0); private var depth = IntArray(0)       // a grid point each, up to the end
        private var next = LongArray(0)                                      // ticks after T0
        private var due: Long? = null

        /** 0 where the message is taken, else its reason (the lease, the word and the flags hold here). */
        fun take(m: ByteArray, now: Long): Int {
            val d = ByteBuffer.wrap(m).order(ByteOrder.LITTLE_ENDIAN)
            val beats = m[1].toInt() == 10
            if (if (beats) m.size < 12 || m.size != 12 + 4 * d.getShort(6).toUShort().toInt() else m.size != 16) return 1
            val t = d.getInt(2).toLong()
            val n = d.getShort(if (beats) 6 else 10).toUShort().toInt()
            val attack = m[if (beats) 8 else 13].toUByte().toInt()
            val decay = d.getShort(if (beats) 10 else 14).toUShort().toInt()
            val at = LongArray(n); val by = IntArray(n)
            if (beats) for (k in 0 until n) { val w = d.getInt(12 + 4 * k); at[k] = (w and 0xFFFFFF).toLong(); by[k] = w shr 24 }
            else {
                val period = d.getInt(6).toUInt().toLong()
                if (n == 0) { clear(); return 0 }
                if (period < 342 * 256 || period > 4096 * 256 || attack + decay > period / 256) return 12
                for (k in 0 until n) { at[k] = k * period / 256; by[k] = m[12].toInt() }
            }
            val swell = attack + decay
            val faults = listOf(n == 0, n > 256, t > 65_536, t < -65_536, beats && m[9] != 0.toByte(), decay == 0, by.any { it == 0 || it > 25 || it < -25 },
                beats && (1 until n).any { at[it] < at[it - 1] + 342 || at[it] < at[it - 1] + swell }, n > 0 && t + at[n - 1] + swell > 90_000)
            if (faults.any { it }) return 12
            form = if (beats) "BEATS" else "PULSE"
            t0 = (now + t) and U32
            val points = ((at[n - 1] + swell + 31) / 32).toInt()             // the grid points before the end
            env = IntArray(points); depth = IntArray(points)
            next = LongArray(points) { -1 }
            for (k in 0 until n) {
                var g = ((at[k] + 31) / 32).toInt()                          // the first grid point at or after the beat's start
                var back = g - 1
                while (back >= 0 && next[back] < 0) next[back--] = 32L * g   // the points between swells wait for it
                while (32L * g < at[k] + swell) {
                    val v = (32L * g - at[k]).toInt()
                    env[g] = if (v < attack) v * 4096 / attack else 4096 - (v - attack) * 4096 / decay
                    depth[g] = by[k]
                    next[g] = 32L * (g + 1)
                    g++
                }
            }
            return 0
        }

        fun clear() { env = IntArray(0); depth = IntArray(0); next = LongArray(0); form = "none" }

        fun wake(now: Long) {
            if (torn) { torn = false; due = (now + 32) and U32; return }
            var level = b
            due = null
            val since = (now - t0).toInt()                                   // signed 32-bit
            if (form != "none" && since < 0) due = t0
            else if (form != "none" && since / 32 < env.size) {
                val g = since / 32
                val by = b.toLong() * kotlin.math.abs(depth[g]) * env[g] / 409_600
                if (env[g] != 0) level = (if (depth[g] > 0) minOf(100L, b + by) else maxOf(2L, b - by)).toInt()
                due = (t0 + next[g]) and U32
            }
            val e = if (mark) last else b
            if (level == e) { if (level == b) mark = false; return }
            if (!gate) return
            out += level; posts++; last = level; mark = level != b
        }

        fun w(now: Long): Long? = due?.let { maxOf(0, (it - now).toInt()).toLong() }
        fun takePosts(): List<Int> = out.toList().also { out.clear() }
    }

    // ------------------------------------------------------------------------------------------------ the encoder
    /** The encoder and the DSL: §8.6's bytes, and its values linted as the glasses refuse them; both images' readers. */
    @Test
    fun theEncoderWritesSection86sBytesAndLintsItsValues_8_6() {
        assertEquals(listOf(26, 10, 0x9C, 0xFF, 0xFF, 0xFF, 2, 0, 64, 0, 0x2C, 1, 0, 0, 0, 10, 0x70, 0x11, 1, 0xEC),
            CfwModes.motionBeats(-100, 64, 300, listOf(Beat(0, 10), Beat(70_000, -20))).map { it.toInt() and 0xFF }, "by hand")
        val m = beats(-100, 64, 128, 1 to 10, 70_000 to -20)
        assertEquals(m.toList(), Motion.beats(-100, 64, 128, listOf(Beat(1, 10), Beat(70_000, -20))).toList())
        fun row(n: Int) = List(n) { Beat(it * 342, 1) }
        assertEquals(1036, CfwModes.motionBeats(0, 0, 1, row(256)).size)
        for ((why, bad) in mapOf<String, () -> ByteArray>(
                "count 0" to { CfwModes.motionBeats(0, 64, 128, emptyList()) }, "count 257" to { CfwModes.motionBeats(0, 0, 1, row(257)) },
                "t0" to { CfwModes.motionBeats(65_537, 64, 128, row(1)) }, "t0 below" to { CfwModes.motionBeats(-65_537, 64, 128, row(1)) },
                "attack" to { CfwModes.motionBeats(0, 256, 1, row(1)) }, "decay 0" to { CfwModes.motionBeats(0, 64, 0, row(1)) },
                "decay" to { CfwModes.motionBeats(0, 64, 65_536, row(1)) }, "depth 0" to { CfwModes.motionBeats(0, 64, 128, listOf(Beat(0, 0))) },
                "depth 26" to { CfwModes.motionBeats(0, 64, 128, listOf(Beat(0, 10), Beat(500, 26))) },
                "depth −26" to { CfwModes.motionBeats(0, 64, 128, listOf(Beat(0, -26))) }, "a start below 0" to { CfwModes.motionBeats(0, 64, 128, listOf(Beat(-1, 5))) },
                "a gap of 341" to { CfwModes.motionBeats(0, 64, 128, listOf(Beat(0, 5), Beat(341, 5))) },
                "a gap under the swell" to { CfwModes.motionBeats(0, 200, 200, listOf(Beat(0, 5), Beat(399, 5))) },
                "the end" to { CfwModes.motionBeats(0, 64, 128, listOf(Beat(89_809, 5))) }))
            assertTrue("§8.6, 12" in assertFailsWith<LintError>(why) { bad() }.message!!, why)
        CfwModes.motionBeats(0, 200, 200, listOf(Beat(0, 5), Beat(400, 5)))
        CfwModes.motionBeats(0, 64, 128, listOf(Beat(89_808, 5)))
        val batch = CfwModes.batch(listOf(CfwModes.motionClose(0), m), engine = true)
        assertTrue(CfwModes.carriesPulse(m) && CfwModes.carriesBeats(m) && CfwModes.carriesPulse(batch) && CfwModes.carriesBeats(batch))
        assertTrue(CfwModes.carriesPulse(Motion.pulseEnd()) && !CfwModes.carriesBeats(Motion.pulseEnd()), "a PULSE is no BEATS")
    }

    private data class P(val t0: Int, val period: Long, val count: Int, val depth: Int, val attack: Int, val decay: Int)

    private companion object {
        /** The features word of a build with every bit through 26 but bit 9 (§8.7). */
        const val NX = 0x61FFDFF
        const val BIT26 = 1 shl 26
        const val U32 = 0xFFFFFFFFL

        /** §8.6: `[26][10] t0 s32 · count u16 · attack u8 · 0 u8 · decay u16 · count × (start u24 · depth s8)` — this file's
         *  own encoder, so values out of range can be sent. */
        fun beats(t0: Int, attack: Int, decay: Int, vararg beats: Pair<Int, Int>, zero: Int = 0, count: Int = beats.size) =
            beats.fold(byteArrayOf(26, 10) + u32(t0.toLong()) + u16(count) + byteArrayOf(attack.toByte(), zero.toByte()) + u16(decay)) { a, (start, depth) ->
                a + u32(start.toLong()).copyOf(3) + depth.toByte() }

        /** A PULSE inside every limit. */
        fun pulseIn(rnd: Random): P {
            val period = rnd.nextLong(87_552, if (rnd.nextBoolean()) 200_000 else 1_048_577)
            val attack = rnd.nextInt(0, 200)
            val decay = rnd.nextInt(1, (period / 256).toInt() - attack + 1)
            val t0 = rnd.nextInt(-2_000, 500)
            return P(t0, period, 1 + rnd.nextInt(minOf(256L, (90_000 - t0 - attack - decay) * 256 / period).toInt()), depthIn(rnd), attack, decay)
        }

        /** A BEATS inside every limit: uneven gaps from the least up, depths of both signs, a first start now and then late. */
        fun beatsIn(rnd: Random): ByteArray {
            val attack = rnd.nextInt(0, 200)
            val decay = rnd.nextInt(1, if (rnd.nextInt(4) == 0) 900 else 200)
            val list = ArrayList<Pair<Int, Int>>()
            var start = if (rnd.nextBoolean()) 0 else rnd.nextInt(0, 900)
            val n = if (rnd.nextInt(8) == 0) 256 else rnd.nextInt(1, 24)
            val t0 = rnd.nextInt(-2_000, 500)
            while (list.size < n && t0 + start + attack + decay <= 90_000) {
                list += start to depthIn(rnd)
                start += maxOf(342, attack + decay) + (if (rnd.nextInt(3) == 0) 0 else rnd.nextInt(0, 700))
            }
            return beats(t0, attack, decay, *list.toTypedArray())
        }

        fun depthIn(rnd: Random) = (1 + rnd.nextInt(25)) * (if (rnd.nextBoolean()) 1 else -1)

        /** One byte of [m] behind its header changed, or [m] cut or grown by a byte. */
        fun bent(rnd: Random, m: ByteArray): ByteArray = when (rnd.nextInt(5)) {
            0 -> m.copyOf(m.size - 1)
            1 -> m + 0
            else -> m.copyOf().also { it[2 + rnd.nextInt(m.size - 2)] = rnd.nextInt(256).toByte() }
        }
    }
}
