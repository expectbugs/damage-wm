package wm.damage.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import wm.damage.core.motion.Motion
import wm.damage.core.shell.BeatsNow
import wm.damage.core.shell.PulseChain
import wm.damage.core.shell.PulseFit
import wm.damage.core.shell.PulseLook

/**
 * Build C4 K5 (`FIRMWARE.md` §8.6, §8.9; decisions D84): the beats fitted to stretches, and the chain that sends them —
 * pure: the beats, the place and the clock are written here; nothing plays, no player is made, nothing reaches a device.
 */
class PulseChainTest {
    /** One message as the glasses read it (§8.6's layout), handled at [at] (ms of this test's clock). */
    private class Sched(private val m: ByteArray, val at: Long) {
        private fun u(i: Int, n: Int) = (0 until n).fold(0L) { a, k -> a or ((m[i + k].toLong() and 0xFF) shl (8 * k)) }
        val t0 = u(2, 4).toInt()
        val period = u(6, 4)
        val count = u(10, 2).toInt()
        val depth = m[12].toInt()
        val attack = m[13].toInt() and 0xFF
        val decay = u(14, 2).toInt()
        val swell get() = attack + decay
        /** Beat k's start and the last swell's end, in ms of this test's clock. */
        fun start(k: Int) = at + (t0 + k * period / 256) / 1.024
        val end get() = start(count - 1) + swell / 1.024
    }
    private fun steady(n: Int, ms: Double, from: Int = 400) = IntArray(n) { from + Math.round(it * ms).toInt() }
    private fun fitAt(b: IntArray, place: Long) = PulseFit.next(b, place).stretch

    /** D84 items 2, 7, 8: a steady 120 a minute at a place inside the song: the stretch names the beat whose swell has
     *  ended last (t0 ≤ 0, that beat's own start), one period over the beats, 32 up and 192 down, its last swell over
     *  within 4 s of the handling. */
    @Test
    fun aSteadyBeatIsOneStretchFromTheBeatWhoseSwellHasEnded_8_9() {
        val b = steady(60, 500.0)
        val s = assertNotNull(fitAt(b, 10_200L))          // beats at 9,900 and 10,400: the swell of 9,900 ended at 10,119 + a look
        assertEquals(PulseFit.ticks(9_900L - 10_200L).toInt(), s.t0)
        assertEquals(512 * 256L, s.period)
        assertEquals(9, s.count, "9,900 to 13,900, whose swell ends 3,919 ms after the handling; the next would end past 4 s")
        assertEquals(32 to 192, s.attack to s.decay)
        assertTrue(s.attack + s.decay > 4 * PulseFit.LOOK, "well above one look (D33)")
        assertTrue(s.endsMs <= 4_000L, "a stretch of 4 s at most: ${s.endsMs}")
        // 10,100: the swell of 9,900 has not ended a look ago: the beat before it is named
        assertEquals(PulseFit.ticks(9_400L - 10_100L).toInt(), fitAt(b, 10_100L)!!.t0)
    }

    /** D84 item 8: the swell is never longer than half the period — the hand-off's room — down to the fastest period. */
    @Test
    fun theSwellLeavesHalfThePeriod_D84_8() {
        for (ticks in listOf(342L, 360L, 400L, 448L, 512L, 4_096L)) {
            val d = PulseFit.decay(ticks * 256)
            assertTrue(d >= 1 && PulseFit.ATTACK + d <= ticks / 2 && PulseFit.ATTACK + d <= 224, "$ticks: $d")
        }
        assertEquals(192, PulseFit.decay(448L * 256)); assertEquals(139, PulseFit.decay(342L * 256))
    }

    /** D84 item 2: beats stay in the stretch while each is within 32 ticks of the fitted line, and it ends where the next
     *  would not — one late by 80 ms ends it before that beat; jitter of ±12 ms (a beat reader's) does not. */
    @Test
    fun theStretchEndsWhereABeatLeavesTheLine_D84_2() {
        val jitter = intArrayOf(0, 9, -11, 12, -7, 3, -12, 10, -4, 8)
        val j = IntArray(40) { 400 + it * 500 + jitter[it % 10] }
        assertEquals(9, fitAt(j, j[10] + 300L)!!.count, "jitter inside the line: the whole stretch")
        val b = steady(40, 500.0); b[14] += 80
        val s = fitAt(b, b[10] + 300L)!!
        assertEquals(4, s.count, "beats 10 to 13")
        assertEquals(512 * 256L, s.period)
        for (seed in 0 until 200) {                       // whatever the beats: every beat of a stretch is on its line
            val r = java.util.Random(seed.toLong())
            val x = IntArray(50).also { a -> var t = 300; for (i in a.indices) { a[i] = t; t += 340 + r.nextInt(700) } }
            for (place in 0..20_000 step 777) {
                val n = fitAt(x, place.toLong()) ?: continue
                val first = x.indices.first { abs(PulseFit.ticks(x[it] - place.toLong()) - n.t0) <= 1 }
                assertTrue(n.count >= 2)
                for (k in 0 until n.count) {
                    val want = PulseFit.ticks((x[first + k] - x[first]).toLong())
                    assertTrue(abs(k * n.period / 256 - want) <= 32, "seed $seed place $place beat $k")
                }
            }
        }
    }

    /** D84 item 6: above three beats a second the track's even-numbered beats, whatever the place (no state carries the
     *  choice); under 15 a minute nothing; at 15 a minute one swell a stretch. */
    @Test
    fun aFastTrackKeepsItsEvenBeatsAndAVerySlowOneNone_D84_6() {
        val fast = steady(200, 300.0)                     // 200 a minute
        assertEquals(2, PulseFit.step(fast))
        for (place in 5_000..9_000 step 100) {
            val s = fitAt(fast, place.toLong())!!
            val first = place + Math.round(s.t0 / 1.024)
            assertEquals(0, Math.floorMod(Math.round((first - 400) / 300.0), 2L), "place $place: an even beat is named")
            assertTrue(abs(s.period / 256.0 - 614.4) < 1.5, "two beats a period: ${s.period / 256.0}")
        }
        assertEquals(1, PulseFit.step(steady(50, 334.5)), "342 ticks and more: every beat")
        assertNull(PulseFit.next(steady(20, 4_300.0), 30_000L).stretch, "14 a minute")
        assertNull(PulseFit.next(steady(20, 4_300.0), 30_000L).askAt, "14 a minute: never")
        // 15 a minute (4,000 ms = 4,096 ticks): from the beat whose swell has ended to the next
        val s = fitAt(steady(20, 4_000.0), 400 + 8_000 + 260L)!!
        assertEquals(2 to 4_096 * 256L, s.count to s.period)
    }

    /** D84 item 1: before the first beat and after a gap nothing runs, so the stretch names its first beat ahead (t0 > 0),
     *  at most a second ahead: earlier than that the answer is when to ask again. */
    @Test
    fun beforeTheFirstBeatAndAfterAGapItIsNamedAhead_D84_1() {
        val b = steady(30, 500.0, from = 6_000)
        val n = PulseFit.next(b, 1_000L)
        assertNull(n.stretch); assertEquals(5_000L, n.askAt, "a second before the first beat")
        val s = assertNotNull(fitAt(b, 5_300L))
        assertEquals(PulseFit.ticks(700L).toInt(), s.t0); assertTrue(s.endsMs <= 4_000L)
        // a gap of 20 s in the middle: the last beat before it has no partner, the next one is named ahead
        val g = steady(10, 500.0) + steady(10, 500.0, from = 24_900)
        assertEquals(23_900L, PulseFit.next(g, 5_200L).askAt)
        assertEquals(PulseFit.ticks(600L).toInt(), fitAt(g, 24_300L)!!.t0)
        assertNull(PulseFit.next(g, 60_000L).stretch); assertNull(PulseFit.next(g, 60_000L).askAt, "after the last beat")
        assertNull(PulseFit.next(intArrayOf(500), 0L).stretch); assertNull(PulseFit.next(intArrayOf(), 0L).askAt)
    }

    /** The chain over a whole song, its messages handled when it expects them: every message is a legal one (the builder
     *  lints it), no PULSE replaces a swell that is under way, one with t0 > 0 goes only where nothing runs, and every
     *  beat after the first second gets one swell, starting within a look and a bit of it. */
    @Test
    fun theChainCarriesASongsBeatsAcrossItsStretches_8_9() {
        val rnd = java.util.Random(5)
        for (song in listOf(steady(80, 500.0), steady(70, 601.3), steady(120, 345.0), IntArray(80) { 900 + it * 480 + rnd.nextInt(21) - 10 })) {
            val zero = 50_000L
            val said = ArrayList<String>()
            val c = PulseChain { said += it }
            val play = BeatsNow("a", song) { it - zero }
            val sent = ArrayList<Sched>()
            var now = zero - 3_000L
            val handling = 35L
            while (now < zero + song.last() + 2_000) {
                c.step(now, PulseLook.DIP20, null, true, play, handling)?.let { m ->
                    val s = Sched(m, now + handling)
                    assertEquals(-20, s.depth)
                    sent.lastOrNull()?.let { p ->
                        assertTrue(p.end <= s.at + 1, "a swell is cut: ${p.end} > ${s.at}")
                        assertTrue(s.t0 <= 0 || p.end < s.at, "t0 ${s.t0} with a schedule running")
                        assertTrue(s.t0 <= 0, "a steady song's later stretches name an ended beat: ${s.t0}")
                    }
                    assertTrue(s.end - s.at <= 4_001, "4 s: ${s.end - s.at}")
                    sent += s
                }
                // the pump it asked for, 20 ms late as `pumpAfter` is; and other pumps in between change nothing
                now = minOf(now + 190L, (c.wakeAt ?: Long.MAX_VALUE).let { if (it == Long.MAX_VALUE) it else maxOf(it + 20, now + 1) })
            }
            // each swell the glasses play: one that starts after its message was handled, until the next message replaces it
            val swells = sent.flatMapIndexed { i, s -> (0 until s.count).map { s.start(it) }.filter { it >= s.at - 1 && it < (sent.getOrNull(i + 1)?.at?.toDouble() ?: Double.MAX_VALUE) } }
            val beats = song.map { it + zero }
            assertEquals(beats.size, swells.size, "one swell a beat: ${said.take(6)}")
            for ((b, s) in beats.zip(swells)) assertTrue(abs(b - s) <= 33, "beat $b, swell $s")
            assertTrue(sent.size <= song.last() / 3_000 + 2, "a stretch is several seconds, and nothing after the last beat: ${sent.size} messages")
            assertEquals(PulseChain.NO_STEADY_BEAT, c.why, "after the last beat")
        }
    }

    /** §8.9 and D84 items 11, 12: a pause, a seek past the slack, another track, the row off or changed, a reason that
     *  holds — each ends a running schedule with ONE count 0, never sent again; where none may go out none does, and it is
     *  said; with nothing running nothing is sent. A drift inside the slack ends nothing. */
    @Test
    fun eachStopIsOneCount0_8_9() {
        val song = steady(60, 500.0)
        val zero = 10_000L
        val play = BeatsNow("a", song) { it - zero }
        fun running(said: ArrayList<String>): PulseChain = PulseChain { said += it }.also {
            assertNotNull(it.step(20_000L, PulseLook.SWELL10, null, true, play, 30L)); assertTrue(it.running) }
        val end = Motion.pulseEnd().toList()
        val seek = BeatsNow("a", song) { it - zero + 900 }
        for ((what, look, held, p) in listOf(
            listOf("pause", PulseLook.SWELL10, null, null), listOf("a seek", PulseLook.SWELL10, null, seek),
            listOf("another track", PulseLook.SWELL10, null, BeatsNow("b", song) { it - zero }),
            listOf("its beats gone", PulseLook.SWELL10, null, BeatsNow("a", null) { it - zero }),
            listOf("off", PulseLook.OFF, null, null), listOf("the row changed", PulseLook.DIP10, null, play),
            listOf("auto", PulseLook.SWELL10, PulseChain.AUTO, null))) {
            val said = ArrayList<String>()
            val c = running(said)
            assertEquals(end, c.step(20_500L, look as PulseLook, held as String?, true, p as BeatsNow?, 30L)?.toList(), "$what: count 0")
            assertTrue(!c.running && said.last().startsWith("count 0: "), "$what: $said")
            val next = c.step(20_510L, look, held, true, p, 30L)
            if (p == null || p.beatsMs == null) assertNull(next, "$what: nothing after it")
            else assertTrue(next != null && next.toList() != end, "$what: a new stretch, no second count 0")
            val said2 = ArrayList<String>()
            assertNull(running(said2).step(20_500L, look, held, false, p, 30L), "$what: none may go out")
            assertTrue("no count 0 may go out now" in said2.last(), "$what: $said2")
            assertNull(PulseChain {}.stop(what as String, true), "$what: nothing runs")
        }
        val c = running(ArrayList())
        assertNull(c.step(20_500L, PulseLook.SWELL10, null, true, BeatsNow("a", song) { it - zero + 240 }, 30L), "a drift inside the slack")
        assertTrue(c.running)
    }

    /** D84 item 8: whenever the row is on and nothing is sent, why — once in the journal a change of reason. A wait for a
     *  far beat asks once and holds its time. A new session sends nothing until a stretch is due. */
    @Test
    fun whatIsNotSentSaysWhyOnce_D84_8() {
        val said = ArrayList<String>()
        val c = PulseChain { said += it }
        val song = steady(20, 500.0, from = 30_000)
        fun at(now: Long, held: String? = null, p: BeatsNow? = null) = c.step(now, PulseLook.SWELL20, held, true, p, 30L)
        for (w in listOf(PulseChain.NO_STAGE, PulseChain.AUTO, PulseChain.FULL, PulseChain.NO_LEASE)) {
            assertNull(at(1L, w)); assertEquals(w, c.why); assertNull(at(2L, w)); assertEquals("nothing sent: $w", said.last()) }
        assertEquals(4, said.size, "once each: $said")
        at(3L); assertEquals(PulseChain.NOTHING_PLAYS, c.why)
        at(4L, p = BeatsNow("a", null) { it }); assertEquals(PulseChain.NO_BEATS_YET, c.why)
        at(5L, p = BeatsNow("a", intArrayOf()) { it }); assertEquals(PulseChain.NO_BEATS, c.why)
        val far = BeatsNow("a", song) { it }
        assertNull(at(1_000L, p = far)); assertEquals(PulseChain.NO_STEADY_BEAT, c.why)
        val w = c.wakeAt; assertEquals(29_000L - 30L, w, "a second before the first beat, as it arrives")
        at(1_500L, p = far); assertEquals(w, c.wakeAt, "one time, whatever pumps come between")
        assertNotNull(at(w!!, p = far)); assertNull(c.why); assertTrue(said.last().startsWith("sent: "))
        c.reset()
        assertTrue(!c.running && c.why == null && c.wakeAt == null)
        assertNull(c.step(w + 10, PulseLook.OFF, null, true, null, 30L), "a new session, the row off: nothing")
        c.notSent("test"); assertEquals("not sent: test", said.last())
    }
}
