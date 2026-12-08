package wm.damage.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
    private companion object { /** The song's zero on the test's clock. */ const val ZERO = 50_000L }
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
    /** One pump as the shell makes it, over an idle link unless said: a message given is submitted. */
    private fun PulseChain.go(now: Long, look: PulseLook, held: String?, canSend: Boolean, play: BeatsNow?, handlingMs: Long, idle: Boolean = true): ByteArray? =
        step(now, look, held, canSend, idle, play, handlingMs)?.also { submitted(7) }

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
                assertTrue(n.count in 2..13 && n.t0 > -65_536, "the stretch's length ends every fit before the contract's own limits: $n")
                for (k in 0 until n.count) {
                    val want = PulseFit.ticks((x[first + k] - x[first]).toLong())
                    assertTrue(abs(k * n.period / 256 - want) <= 32, "seed $seed place $place beat $k")
                }
            }
        }
    }

    /** §8.6's limits the fit does not test itself (K5F, b-14): the builder refuses a count past 256 and a t0 outside ±65,536
     *  loudly, so a fit that ever made one could not send it. */
    @Test
    fun theBuilderRefusesACountAndAT0PastTheContract_8_6() {
        for ((t0, count) in listOf(0 to 257, -65_537 to 2, 65_537 to 2))
            assertFailsWith<wm.damage.core.geom.LintError>("t0 $t0 count $count") { Motion.pulse(t0, 87_552L, count, 10, 32, 100) }
    }

    /** A beat that would move the level by less than one step shows nothing (K5F, a-N1; §8.6's ⌊b·depth / 100⌋ at the peak,
     *  b the stock byte: what the Settings write stored, 2..100 and even, §8.3). */
    @Test
    fun aSwellOfLessThanOneStepDoesNotShow_8_6() {
        fun from(depth: Int) = (0..100).first { PulseFit.shows(it, depth) }
        assertEquals(listOf(10, 10, 6, 6), listOf(10, -10, 20, -20).map { from(it) }, "the least Brightness that shows")
        for (d in listOf(10, -10, 20, -20)) for (n in 0..100) {
            val b = maxOf(2, n / 2 * 2)
            assertEquals(b * abs(d) * 4096 / 409_600 >= 1, PulseFit.shows(n, d), "brightness $n depth $d")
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
        // 3.2 s apart there is no room for a second beat from the first one ahead (a stretch is 4 s at most): asked again
        // once its swell has ended, so the chain's own pump starts it and not whatever pumps next (K5F, a-R4: kept)
        assertEquals(6_000L + 250, PulseFit.next(steady(20, 3_200.0, from = 6_000), 5_300L).askAt)
        assertEquals(2, fitAt(steady(20, 3_200.0, from = 6_000), 6_250L)!!.count)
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
            val (sent, swells, c) = carried(song)
            assertTrue(sent.drop(1).all { it.t0 <= 0 }, "a steady song's later stretches name an ended beat: ${sent.map { it.t0 }}")
            assertEquals(song.size, swells.size, "one swell a beat")
            for ((b, s) in song.zip(swells)) assertTrue(abs(b + ZERO - s) <= 33, "beat $b, swell ${s - ZERO}")
            assertTrue(sent.size <= song.last() / 3_000 + 2, "a stretch is several seconds, and nothing after the last beat: ${sent.size} messages")
            assertEquals(PulseChain.NO_STEADY_BEAT, c.why, "after the last beat")
        }
    }

    /** K5 (the row `K5-past-stretch-sent`; found by the chain's test at a song's end: a message a millisecond): a stretch
     *  wholly over at its handling is never named. At every handling place from a song's second-last beat to 2 s past its
     *  last, the stretch named, if any, has a swell still to end — the places a look past the last swell's end are where
     *  the fit's own end and the wait's (`ended`, one look more) part. */
    @Test
    fun noPlaceAtASongsEndNamesAStretchThatIsOver_8_9() {
        val rnd = java.util.Random(5)
        for (song in listOf(steady(80, 500.0), steady(70, 601.3), steady(120, 345.0), IntArray(80) { 900 + it * 480 + rnd.nextInt(21) - 10 })) {
            val over = (song[song.size - 2].toLong()..song.last() + 2_000L).mapNotNull { p -> fitAt(song, p)?.takeIf { it.endsMs <= 0 }?.let { "at $p: ${it.endsMs} ms" } }
            assertEquals(emptyList(), over.take(5), "${over.size} handling places name a stretch whose last swell is over")
        }
    }

    /** K5F, b-9: beats as the analyser writes them — on its frames of 512 samples at 22,050 Hz (23.2 ms), each ±1 frame off
     *  the song's 120 a minute. The stretches are shorter than an exact grid's: the figures printed are the modeled cost. */
    @Test
    fun aSongOnTheAnalysersFramesIsCoveredWithShorterStretches_8_9() {
        val frame = 512_000.0 / 22_050
        val rnd = java.util.Random(7)
        val song = IntArray(400) { Math.round((Math.round((400 + it * 500.0) / frame) + rnd.nextInt(3) - 1) * frame).toInt() }
        val (sent, swells, _) = carried(song)
        val near = song.count { b -> swells.any { abs(b + ZERO - it) <= 33 } }
        val s = (song.last() - song.first()) / 1000.0
        println("K5F: 120 a minute on 23.2 ms frames ±1: ${sent.size} PULSEs in ${"%.0f".format(s)} s = ${"%.1f".format(sent.size * 60 / s)} a minute, " +
            "${"%.1f".format(sent.size * 51 / s)} B/s to LEFT at 51 B each, ${"%.1f".format(sent.size * 7.1 / s)} % of the link's time at 71 ms a flush (modeled); " +
            "$near of ${song.size} beats with a swell within 33 ms, ${swells.size} swells")
        assertTrue(near >= song.size * 99 / 100, "$near of ${song.size} beats have their swell")
        assertTrue(swells.size <= song.size + song.size / 100, "a beat is not played twice: ${swells.size} swells")
        assertTrue(sent.size <= song.last() / 1_500 + 2, "its own cap: a message every second and a half at most: ${sent.size}")
    }

    /** [song] through the chain, its zero at [ZERO], each message handled when the chain expects it, pumped as the shell
     *  does: every message is a legal one (the builder lints it), none replaces a swell under way, t0 > 0 only where nothing
     *  runs, 4 s at most. The messages; the swells the glasses play — one that starts after its message was handled, until
     *  the next message replaces it; the chain. */
    private fun carried(song: IntArray): Triple<List<Sched>, List<Double>, PulseChain> {
        val c = PulseChain {}
        val play = BeatsNow("a", song) { it - ZERO }
        val sent = ArrayList<Sched>()
        var now = ZERO - 3_000L
        val handling = 35L
        while (now < ZERO + song.last() + 2_000) {
            c.go(now, PulseLook.DIP20, null, true, play, handling)?.let { m ->
                val s = Sched(m, now + handling)
                assertEquals(-20, s.depth)
                sent.lastOrNull()?.let { p ->
                    assertTrue(p.end <= s.at + 1, "a swell is cut: ${p.end} > ${s.at}")
                    assertTrue(s.t0 <= 0 || p.end < s.at, "t0 ${s.t0} with a schedule running")
                }
                assertTrue(s.end - s.at <= 4_001, "4 s: ${s.end - s.at}")
                sent += s
            }
            // the pump it asked for, 20 ms late as `pumpAfter` is; and other pumps in between change nothing
            now = minOf(now + 190L, (c.wakeAt ?: Long.MAX_VALUE).let { if (it == Long.MAX_VALUE) it else maxOf(it + 20, now + 1) })
        }
        val swells = sent.flatMapIndexed { i, s -> (0 until s.count).map { s.start(it) }.filter { it >= s.at - 1 && it < (sent.getOrNull(i + 1)?.at?.toDouble() ?: Double.MAX_VALUE) } }
        return Triple(sent, swells, c)
    }

    /** Decisions D122 item 2: a NEW stretch goes only into an idle link and is sent at the first pump that finds it so; a
     *  count 0 does not wait; a link that is never idle says why after one stretch's length, once. */
    @Test
    fun aNewStretchWaitsForAnIdleLinkAndACount0DoesNot_D122_2() {
        val said = ArrayList<String>()
        val c = PulseChain { said += it }
        val play = BeatsNow("a", steady(60, 500.0)) { it }
        fun at(now: Long, idle: Boolean, p: BeatsNow? = play) = c.go(now, PulseLook.SWELL10, null, true, p, 30L, idle)
        assertNull(at(5_000L, false)); assertTrue(!c.running && c.wakeAt == null && c.why == null && said.isEmpty(), "due and not sent: the flush's answer pumps")
        assertNull(at(5_080L, false))
        assertNotNull(at(5_090L, true)); assertTrue(said.single().endsWith("; 90 ms after it was due (the link was busy) (flush 7)"), "$said")
        assertEquals(Motion.pulseEnd().toList(), at(5_500L, false, null)?.toList(), "a pause behind a flush: the count 0 goes at once")
        said.clear()
        assertNull(at(6_000L, false)); assertNull(at(9_900L, false)); assertNull(c.why); assertTrue(said.isEmpty())
        assertNull(at(10_000L, false)); assertEquals(PulseChain.BUSY, c.why)
        assertNull(at(10_100L, false)); assertEquals(listOf("nothing sent: ${PulseChain.BUSY}"), said.toList(), "once")
        assertNotNull(at(10_200L, true)); assertNull(c.why)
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
            assertNotNull(it.go(20_000L, PulseLook.SWELL10, null, true, play, 30L)); assertTrue(it.running) }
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
            assertEquals(end, c.go(20_500L, look as PulseLook, held as String?, true, p as BeatsNow?, 30L)?.toList(), "$what: count 0")
            assertTrue(!c.running && said.last().startsWith("count 0: "), "$what: $said")
            val next = c.go(20_510L, look, held, true, p, 30L)
            if (p == null || p.beatsMs == null) assertNull(next, "$what: nothing after it")
            else assertTrue(next != null && next.toList() != end, "$what: a new stretch, no second count 0")
            val said2 = ArrayList<String>()
            assertNull(running(said2).go(20_500L, look, held, false, p, 30L), "$what: none may go out")
            assertTrue("no count 0 may go out now" in said2.last(), "$what: $said2")
            assertNull(PulseChain {}.stop(what as String, true), "$what: nothing runs")
        }
        val c = running(ArrayList())
        assertNull(c.go(20_500L, PulseLook.SWELL10, null, true, BeatsNow("a", song) { it - zero + 240 }, 30L), "a drift inside the slack")
        assertTrue(c.running)
    }

    /** D84 item 8: whenever the row is on and nothing is sent, why — once in the journal a change of reason. A wait for a
     *  far beat asks once and holds its time. A new session sends nothing until a stretch is due. */
    @Test
    fun whatIsNotSentSaysWhyOnce_D84_8() {
        val said = ArrayList<String>()
        val c = PulseChain { said += it }
        val song = steady(20, 500.0, from = 30_000)
        fun at(now: Long, held: String? = null, p: BeatsNow? = null) = c.go(now, PulseLook.SWELL20, held, true, p, 30L)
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
        assertNull(c.go(w + 10, PulseLook.OFF, null, true, null, 30L), "a new session, the row off: nothing")
        assertTrue(said.last().endsWith("(flush 7)"), "the note follows the submit: ${said.last()}")
        // a message that did not leave: no "sent" note, nothing runs, no pump asked for; the next pump tries again
        val n = said.size
        assertNotNull(c.step(w, PulseLook.SWELL20, null, true, true, far, 30L)); assertEquals(n, said.size, "not said before the submit")
        c.notSent("test"); assertEquals("not sent: test", said.last()); assertEquals(n + 1, said.size)
        assertTrue(!c.running && c.wakeAt == null)
        assertNotNull(at(w + 5, p = far))
    }
}
