package wm.damage.core.sim

/**
 * `FIRMWARE.md` §8.6 (build C4, DamageCaps bit 13; BEATS, bit 26): Pulse on one lens, written from the contract's text
 * alone — the one schedule a PULSE (mode 26 sub 9) or a BEATS (sub 10) writes and a release point clears, and the engine
 * thread's part at each wake: the timeline on the 32-tick grid, the envelope, the level, the post rule (with its swelled
 * mark and last posted level), the stock display gate and the next due time the plan reads (§8.6 "The plan"). Telemetry
 * 42 and 43 (§8.7) are [lastPosted] and [posts].
 *
 * The model has one thread, so the generation byte's retry is reduced to its observable: a test door ([tornReads]) makes
 * a wake read a torn copy — it posts nothing, changes nothing, and Pulse is due 32 ticks later (§8.10: a host pin).
 */
class PulseSim {
    // ------------------------------------------------------------------------------- the schedule (no beat: none)
    /** T0 (u32 OS ticks), attack and decay (ticks). */
    var t0 = 0L; private set
    var attack = 0; private set
    var decay = 0; private set
    /** Each beat's start (ticks after T0, rising) and its depth (s8). A PULSE's beats lie here too — ⌊k·period / 256⌋ and its
     *  one depth — so a wake has one evaluation for both forms. */
    var starts = IntArray(0); private set
    var depths = IntArray(0); private set

    // -------------------------------------------------------------------------- the engine thread's (one writer)
    /** The swelled mark: set by a post of a level other than b. */
    var mark = false; private set
    /** The last level this lens posted — telemetry 42 (0: none this boot). */
    var lastPosted = 0; private set
    /** This lens's posts since boot — telemetry 43 (u32, wrapping). */
    var posts = 0L; private set
    /** Pulse's due time, the one its last wake computed (a tick), or null: none from boot until a wake first runs. */
    var due: Long? = null; private set
    /** Test door: the next [tornReads] wakes read a torn copy of the schedule. */
    var tornReads = 0
    /** The levels posted since the last [takePosts], in order (the vectors' `B`). */
    private val posted = ArrayList<Int>()

    val scheduled: Boolean get() = starts.isNotEmpty()

    /** §8.6: a PULSE taken at OS tick [tick]: count ≥ 1 replaces the schedule whole (T0 = tick + t0, u32); count 0 clears
     *  it. The wake that follows recomputes the due time; until then the last one stands. */
    fun write(tick: Long, t0: Int, period: Long, count: Int, depth: Int, attack: Int, decay: Int) {
        if (count == 0) { clear(); return }
        writeBeats(tick, t0, attack, decay, IntArray(count) { (it * period / 256).toInt() }, IntArray(count) { depth })
    }

    /** §8.6: a BEATS taken at OS tick [tick] replaces the schedule whole, whichever form wrote it (T0 = tick + t0, u32). */
    fun writeBeats(tick: Long, t0: Int, attack: Int, decay: Int, starts: IntArray, depths: IntArray) {
        this.t0 = (tick + t0) and MotionSim.U32
        this.attack = attack; this.decay = decay; this.starts = starts; this.depths = depths
    }

    /** Count 0, every release point and a reset: no schedule (the mark, the last posted level and the due time are the
     *  wake's, and stay until the wake recomputes them). */
    fun clear() { starts = IntArray(0); depths = IntArray(0) }

    /**
     * §8.6 Pulse's part of the engine thread's wake at OS tick [now] (u32), with [b] the stock byte read at this wake and
     * [gate] whether the stock display gate (the byte at 0x20074F2C) reads 1. Ended, nothing under way, before T0 or
     * between swells: L = b. The post rule: with E = the last posted level when the mark is set, else b — L ≠ E posts L
     * (only while the gate holds; otherwise nothing changes), the last posted level := L, the mark := (L ≠ b); L = E = b
     * clears the mark without a post. At most one post a wake.
     */
    fun wake(now: Long, b: Int, gate: Boolean) {
        if (tornReads > 0) { tornReads--; due = (now + TORN_RETRY) and MotionSim.U32; return }
        var level = b
        var next: Long? = null
        if (scheduled) {
            val ahead = sdiff(now, t0)
            if (ahead < 0) next = t0                                                  // T0's grid point; L = b
            else {
                val u = ahead / GRID * GRID                                           // the latest grid point not after now
                if (u < starts.last() + attack + decay) {                             // else ended: past the last beat's swell
                    val k = starts.indexOfLast { it <= u }                            // the latest beat not after u; −1: none yet
                    val v = if (k < 0) null else u - starts[k]
                    if (v != null && v < attack + decay) {                            // beat k's swell is under way
                        val env = if (v < attack) 4096 * v / attack else 4096 - 4096 * (v - attack) / decay
                        val depth = depths[k]
                        if (env != 0L) level = if (depth > 0) minOf(100L, b + b.toLong() * depth * env / 409_600).toInt()
                                               else maxOf(2L, b - b.toLong() * -depth * env / 409_600).toInt()
                        next = (t0 + u + GRID) and MotionSim.U32                                     // t_(G+1)
                    } else next = (t0 + ceilGrid(starts[k + 1].toLong())) and MotionSim.U32          // the grid point at s_(k+1)
                }
            }
        }
        val e = if (mark) lastPosted else b
        if (level != e) {
            if (gate) {
                posted += level
                posts = (posts + 1) and MotionSim.U32
                lastPosted = level
                mark = level != b
            }
        } else if (level == b) mark = false
        due = next
    }

    /** §8.6 "The plan": Pulse's part of W at the step's last clock [now] — its due time less [now] as a signed 32-bit
     *  difference, 0 when that is ≤ 0; null with no due time. */
    fun wait(now: Long): Long? = due?.let { maxOf(0L, sdiff(it, now)) }

    /** The levels posted since the last call, in order. */
    fun takePosts(): List<Int> = posted.toList().also { posted.clear() }

    companion object {
        const val GRID = 32L
        const val TORN_RETRY = 32L
        /** §8.6's values. */
        const val COUNT_MAX = 256
        const val T0_LIMIT = 65_536
        const val PERIOD_MIN = 87_552L; const val PERIOD_MAX = 1_048_576L
        const val DEPTH_MAX = 25
        /** The least ticks between two beats of a BEATS: at most three a second (`MUSIC.md` §14.2 E). */
        const val GAP_MIN = 342
        const val END_MAX = 90_000L

        /** §8.6 "Values" (12 when false): count 0..256; with count 0 nothing else is read. With count ≥ 1: t0 in
         *  −65,536..65,536; period 87,552..1,048,576; depth ±1..25; decay ≥ 1; attack + decay ≤ ⌊period / 256⌋; and
         *  t0 + ⌊(count − 1)·period / 256⌋ + attack + decay ≤ 90,000. */
        fun valuesOk(t0: Int, period: Long, count: Int, depth: Int, attack: Int, decay: Int): Boolean {
            if (count !in 0..COUNT_MAX) return false
            if (count == 0) return true
            return t0 in -T0_LIMIT..T0_LIMIT && period in PERIOD_MIN..PERIOD_MAX && depth != 0 && depth in -DEPTH_MAX..DEPTH_MAX &&
                decay >= 1 && attack + decay <= period / 256 && t0 + (count - 1).toLong() * period / 256 + attack + decay <= END_MAX
        }

        /** §8.6 "BEATS", its values (12 when false): count 1..256; t0 in −65,536..65,536; the byte at 9 ([zero]) 0; decay ≥ 1;
         *  every depth ±1..25; start_k ≥ start_(k−1) + max(342, attack + decay) for every k ≥ 1; and t0 + start_(count−1) +
         *  attack + decay ≤ 90,000. */
        fun beatsOk(t0: Int, zero: Int, attack: Int, decay: Int, starts: IntArray, depths: IntArray): Boolean {
            val swell = attack + decay
            return starts.size in 1..COUNT_MAX && t0 in -T0_LIMIT..T0_LIMIT && zero == 0 && decay >= 1 &&
                depths.all { it != 0 && it in -DEPTH_MAX..DEPTH_MAX } &&
                (1 until starts.size).all { starts[it] - starts[it - 1] >= maxOf(GAP_MIN, swell) } && t0 + starts.last() + swell <= END_MAX
        }

        /** `(int32_t)(a − b)` over u32 ticks. */
        fun sdiff(a: Long, b: Long): Long = ((a - b) and MotionSim.U32).toInt().toLong()
        private fun ceilGrid(x: Long) = (x + GRID - 1) / GRID * GRID
    }
}
