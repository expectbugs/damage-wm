package wm.damage.core.shell

import wm.damage.core.motion.Motion
import kotlin.math.abs

/**
 * Build C4 K5 (`FIRMWARE.md` §8.6, §8.9; decisions D84): the phone's side of Global Pulse — a small swell or dip of the
 * display's level on the beat of what Damage's own player plays, played by the glasses from one PULSE a stretch. Pure: no
 * clock, no shell, no link; [Shell] asks it at each pump, sends what it gives and journals what it says.
 */

/** The Global row `Pulse`: what one beat does to the level. [depth] is §8.6's, in percent of the level. Starting values
 *  for his eye on the glasses (D84 item 8). */
@kotlinx.serialization.Serializable
enum class PulseLook(val word: String, val depth: Int) {
    OFF("Off", 0), SWELL10("Swell 10 %", 10), SWELL20("Swell 20 %", 20), DIP10("Dip 10 %", -10), DIP20("Dip 20 %", -20)
}

/** What a window offers of the beats it plays now ([ShellServices.beatsFrom]), read once a pump: [key] the play (another
 *  one: another key), [beatsMs] the track's beats in song time, rising (null: not in hand), [heardAt] the song's place as
 *  heard at a time of the shell's clock. */
class BeatsNow(val key: Any, val beatsMs: IntArray?, val heardAt: (Long) -> Long)

/** One stretch's fit: `PULSE`'s fields, and when its last swell has ended, in ms after its handling. */
data class PulseStretch(val t0: Int, val period: Long, val count: Int, val attack: Int, val decay: Int, val endsMs: Long)

/** Beats to one period (D84 items 2, 6, 7, 8). The look's constants are here alone. */
object PulseFit {
    /** A stretch's last swell has ended this long after its handling, at the latest: what a lost stop costs. */
    const val STRETCH_MS = 4_000L
    /** How far ahead a stretch may name its first beat, where no schedule is running (D84 item 1). */
    const val LEAD_MS = 1_000L
    /** The glasses look at a schedule every 32 ticks (§8.6's grid): an error under it cannot show. */
    const val LOOK = 32
    const val ATTACK = 32
    const val DECAY = 192
    /** §8.6's period in ticks a beat: at most three beats a second, at least 15 a minute. */
    const val MIN_TICKS = 342
    const val MAX_TICKS = 4_096

    /** 1,024 ticks a second. */
    fun ticks(ms: Long): Long = Math.round(ms * 1.024)
    fun ms(ticks: Long): Long = Math.round(ticks / 1.024)

    /** The swell's decay over [period] (ticks × 256): never longer than half the period with its attack. */
    fun decay(period: Long): Int = minOf(DECAY.toLong(), period / 512 - ATTACK).toInt()

    /** How many places on one beat is kept: every other one — the track's even-numbered — where the track's middle gap is
     *  above three a second, so the choice holds from stretch to stretch with no state. */
    fun step(beatsMs: IntArray): Int {
        if (beatsMs.size < 2) return 1
        val gaps = IntArray(beatsMs.size - 1) { beatsMs[it + 1] - beatsMs[it] }.also { it.sort() }
        return if (ticks(gaps[gaps.size / 2].toLong()) < MIN_TICKS) 2 else 1
    }

    /** The longest stretch from beat [from], every [step]th, for a handling at song place [place]: one period through
     *  beat [from] fitted over the rest, each beat within [LOOK] ticks of it, two at least, the last swell not over at the
     *  handling and over within [STRETCH_MS] of it. Null: none. */
    fun fit(beatsMs: IntArray, from: Int, step: Int, place: Long): PulseStretch? {
        val first = beatsMs[from].toLong()
        var best: PulseStretch? = null
        var num = 0.0
        var den = 0.0
        val d = ArrayList<Long>()
        d.add(0L)
        var i = from + step
        while (i < beatsMs.size && d.size < 256) {
            val k = d.size
            val at = ticks(beatsMs[i] - first)
            d.add(at)
            num += k.toDouble() * at; den += k.toDouble() * k
            val period = Math.round(num / den * 256)
            if ((0..k).any { abs(it * period / 256 - d[it]) > LOOK }) break
            if (period in MIN_TICKS * 256L..MAX_TICKS * 256L) {
                val decay = decay(period)
                val t0 = ticks(first - place)
                val end = t0 + k * period / 256 + ATTACK + decay
                if (ms(end) > STRETCH_MS || t0 < -65_536) break
                if (end > 0) best = PulseStretch(t0.toInt(), period, k + 1, ATTACK, decay, ms(end))
            } else if (ms(at + ATTACK) > STRETCH_MS + place - first) break
            i += step
        }
        return best
    }

    /** What to send for a handling at song place [place]: a stretch; or the song place to ask again at; or neither, when
     *  no beat that could be fitted is left. */
    class Next(val stretch: PulseStretch?, val askAt: Long?)

    /** [play]'s beats at [place] (D84 item 1): from the beat whose swell has ended last (t0 ≤ 0); where there is none, or
     *  none fits from it — before the first beat, in a gap — no schedule is running, and the stretch names its first beat
     *  ahead. */
    fun next(beatsMs: IntArray, place: Long): Next {
        if (beatsMs.size < 2) return Next(null, null)
        var askAt: Long? = null
        val one = step(beatsMs)
        for (step in if (one == 1) listOf(1, 2) else listOf(2)) {
            var i = beatsMs.binarySearch(place.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()).let { if (it < 0) -it - 2 else it }
            i -= Math.floorMod(i, step)
            while (i >= 0 && ended(beatsMs, i, step) > place) i -= step
            if (i >= 0) fit(beatsMs, i, step, place)?.let { return Next(it, null) }
            var k = maxOf(0, i + step)
            while (k < beatsMs.size) {
                if (beatsMs[k] >= place) {
                    // as it would fit when it is named: the handling [LEAD_MS] before it, or now
                    val at = maxOf(place, beatsMs[k] - LEAD_MS)
                    val s = fit(beatsMs, k, step, at)
                    if (s != null) {
                        if (at == place) return Next(s, null)
                        askAt = minOf(askAt ?: Long.MAX_VALUE, at)
                        break
                    }
                    // no room for a second beat from here, but once this one's swell has ended there may be
                    if (fit(beatsMs, k, step, ended(beatsMs, k, step)) != null) {
                        askAt = minOf(askAt ?: Long.MAX_VALUE, ended(beatsMs, k, step)); break
                    }
                }
                k += step
            }
        }
        return Next(null, askAt)
    }

    /** When beat [i]'s swell has ended, at the latest: its attack and decay — half the gap to the next (the last beat: from
     *  the one before) where that is shorter — and one look. */
    private fun ended(beatsMs: IntArray, i: Int, step: Int): Long {
        val gap = when {
            i + step < beatsMs.size -> ticks((beatsMs[i + step] - beatsMs[i]).toLong())
            i >= step -> ticks((beatsMs[i] - beatsMs[i - step]).toLong())
            else -> Long.MAX_VALUE
        }
        return beatsMs[i] + ms(minOf((ATTACK + DECAY).toLong(), gap / 2) + LOOK)
    }
}

/** The one schedule the phone believes the glasses may be playing, and what goes out next. Loop-only. */
class PulseChain(private val say: (String) -> Unit) {
    /** [key] the play, [zero] its song's zero on the shell's clock, [depth] the look's, [nextAt] when the next stretch is
     *  due to be sent: its last swell has ended as that one arrives. */
    private class Run(val key: Any, val zero: Long, val depth: Int, val nextAt: Long)
    private var run: Run? = null
    /** Nothing to send before [until] while the play and its place stand ([Run]'s test). */
    private class Wait(val key: Any, val zero: Long, val beats: IntArray, val until: Long)
    private var wait: Wait? = null
    private var said: String? = null

    /** Why nothing is sent while the row is on, for the row and the journal (null: a schedule runs, or the row is off). */
    var why: String? = null
        private set
    /** When to be asked again (the shell's clock), or null: at the next pump that something else causes. */
    var wakeAt: Long? = null
        private set
    /** A schedule may be running on the glasses. */
    val running: Boolean get() = run != null

    /** One pump. [held]: why nothing may be sent now (null: it may); [canSend]: whether a count 0 may go out — PULSE in
     *  force, the lease held, the link up, frames accepted; [handlingMs] the expected way to the glasses. At most one
     *  message: a PULSE or a count 0; null: nothing. */
    fun step(now: Long, look: PulseLook, held: String?, canSend: Boolean, play: BeatsNow?, handlingMs: Long): ByteArray? {
        wakeAt = null
        val beats = play?.beatsMs
        val no = if (look == PulseLook.OFF) "the row is off" else held ?: when {
            play == null -> NOTHING_PLAYS
            beats == null -> NO_BEATS_YET
            beats.size < 2 -> NO_BEATS
            else -> null
        }
        val zero = if (play == null) 0L else now - play.heardAt(now)
        run?.let { r ->
            val end = no ?: when {
                play!!.key != r.key -> "another track"
                abs(zero - r.zero) > SEEK_SLACK_MS -> "the place moved"
                look.depth != r.depth -> "the row changed"
                else -> null
            }
            if (end != null) return stop(end, canSend)
            if (now < r.nextAt) { wakeAt = r.nextAt; return null }
        }
        if (no != null) { wait = null; if (look == PulseLook.OFF) { why = null; said = null } else hold(no); return null }
        wait?.let { w ->
            if (w.key == play!!.key && w.beats === beats && abs(zero - w.zero) <= SEEK_SLACK_MS && now < w.until) {
                wakeAt = w.until.takeIf { it != Long.MAX_VALUE }; return null
            }
        }
        run = null                                // its last swell has ended: the glasses ended the schedule by its count
        val place = play!!.heardAt(now + handlingMs)
        val next = PulseFit.next(beats!!, place)
        val s = next.stretch
        if (s == null) {
            val until = next.askAt?.let { now + maxOf(1L, it - place) }
            wait = Wait(play.key, zero, beats, until ?: Long.MAX_VALUE)
            wakeAt = until
            hold(NO_STEADY_BEAT)
            return null
        }
        wait = null
        val r = Run(play.key, zero, look.depth, now + s.endsMs + PulseFit.ms(PulseFit.LOOK.toLong()))
        run = r; wakeAt = r.nextAt
        why = null; said = null
        say("sent: ${s.count} beats of ${"%.1f".format(java.util.Locale.ROOT, s.period / 256.0 / 1.024)} ms, t0 ${s.t0} ticks, depth ${look.depth}, " +
            "attack ${s.attack}, decay ${s.decay}; its last swell ends ${s.endsMs} ms after the handling, expected in $handlingMs ms")
        return Motion.pulse(s.t0, s.period, s.count, look.depth, s.attack, s.decay)
    }

    /** The schedule is to end now for [reason]: the count 0; or null where none runs, or none may go ([canSend] false: the
     *  flag, the lease or the link is gone — the glasses' schedule went with it, or runs to its count). Never sent again
     *  (D84 item 11). */
    fun stop(reason: String, canSend: Boolean): ByteArray? {
        if (run == null) return null
        run = null; wait = null; wakeAt = null
        say(if (canSend) "count 0: $reason" else "no count 0 may go out now ($reason): what runs on the glasses ends by its count")
        return if (canSend) Motion.pulseEnd() else null
    }

    /** A new session: nothing is sent until a stretch is due (§8.11). */
    fun reset() { run = null; wait = null; wakeAt = null; why = null; said = null }

    /** The message did not leave the shell: nothing new runs. */
    fun notSent(error: String) { run = null; wait = null; wakeAt = null; say("not sent: $error") }

    /** Said once per change of reason. */
    private fun hold(reason: String) {
        why = reason
        if (said != reason) { said = reason; say("nothing sent: $reason") }
    }

    companion object {
        /** The lanes' slack (`MusicGlasses.SEEK_SLACK_MS`): a song's zero that moved more is a seek. */
        const val SEEK_SLACK_MS = 250L
        // the row's words after its value (D84 item 8), each short enough for its line
        const val NO_STAGE = "needs ladder stage 7"
        const val AUTO = "Brightness is auto"
        const val FULL = "Brightness is 100 %"
        const val NO_LEASE = "the display is not held"
        const val NOTHING_PLAYS = "nothing plays on Damage's player"
        const val NO_BEATS_YET = "its beats are not in hand"
        const val NO_BEATS = "this track has no beats"
        const val NO_STEADY_BEAT = "no steady beat here"
        val WORDS = listOf(NO_STAGE, AUTO, FULL, NO_LEASE, NOTHING_PLAYS, NO_BEATS_YET, NO_BEATS, NO_STEADY_BEAT)
    }
}
