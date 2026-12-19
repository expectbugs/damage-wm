package wm.damage.core

import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Zl
import wm.damage.core.motion.Motion
import wm.damage.core.shell.LaneAt
import wm.damage.core.shell.LanePlan
import wm.damage.core.shell.LaneSpec
import wm.damage.core.shell.StagedRecord
import wm.damage.core.shell.WindowLanes
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.Pb
import wm.damage.core.windows.music.MusicMotion
import wm.damage.core.windows.music.ScopeRehearsal

/**
 * Music's motion update, stage L: the held lanes' chain ([WindowLanes]) against the firmware model alone, on one virtual
 * clock (the phone's ms; the lenses' OS ticks are ms × 1.024) — no shell, no real time, no player. The rig is the shell's
 * glue in miniature: it pumps the chain, writes an area's record on both lenses and proves it, sends the chain's
 * PLAY / PLAY-AFTER to both lenses after an uplink delay and answers it after a downlink delay, carries RIGHT's motion
 * bodies back, and sends each pump's frame as the transport does ([frame]: its CLOSE-before-a-write rule on the lane's
 * slots, leaving open the slots the chain holds when the frame is submitted). A frame writes the cells of a chain that
 * ended (the release, or what a frame before left of it: [splitNext]) and, once a second while the song plays, the
 * time text — a cached glyph run, which the transport reads as reaching from its origin to the panel's edges. Two
 * layouts ([layout]): Now Playing's bar with the digits left of it, Music Mode's with the time line right of it. A song
 * plays from [songZero] on the phone's clock; [heard] is the equation's place.
 *
 * [record]: every message and wake the lenses take is kept as a conformance vector's ops (both lenses at one tick, so
 * a recorded run has fixed delays: [fixed]); a recorded run sends no time text (the vectors are the chain's shapes).
 */
internal class LaneRig(val seed: Long, val period: Int, val steps: Int, val fixed: Boolean = false, val record: Boolean = false,
                       /** Stage S: Music Mode with Scope — the lane is Scope's strip ([STRIP], the product's own builder,
                        *  `MusicMotion.scopeLanes`, cached by key as the window caches it: its anchor lives in the spec), and
                        *  [layout] switches the visualizer to Bars and back (Music Mode's bar at this period and T). */
                       val scope: Boolean = false,
                       /** Stage L2: Scope with the card's bar ([MM_BAR], `MusicMotion.scopeLanes`' bar) — two lanes under the
                        *  pass-through over their box (needs [scope]). */
                       val joined: Boolean = false,
                       /** Stage L2's vectors: two bars ([MM_BAR] and [NP_BAR]) as one set under the pass-through over their
                        *  box — the mechanism alone, in the rig's own program ([passSpec]). */
                       val pass: Boolean = false,
                       /** Stage W: the lyric Wipe ([LINE], `MusicMotion.wipeLanes` over the seed's made-up lines, cached by key as the
                        *  window caches it) — with [joined] the card's bar beside it, and then some lines that fit no area (the bar
                        *  goes on alone, as in the window); [layout] switches it to Music Mode's bar and back. [song]: the lines, and
                        *  their pictures' weight (px of noise a row: a record's bytes), in the seed's place. */
                       val wipe: Boolean = false, song: List<Pair<Long, Int>>? = null,
                       /** Music Mode with the visualizer of this word (`MusicMotion.STRIP_WORDS`) — the lane is the strip's set as
                        *  the window makes it (`MusicMotion.stripSet`) over [STRIP], cached by key as the window caches it: "Bars"
                        *  and "Mirror bars" over made-up band frames ([bands]; with [joined] the card's bar beside them, 6 bars, else
                        *  8), "Meter" over [viz], the RMS envelope, "Pulse" and "Rain in tempo" over [pulseViz], "Depth spectrum" and "Speaker ring" over [bands]; [layout] switches it to Music Mode's
                        *  bar and back. */
                       val bars: String? = null) {
    val rnd = java.util.Random(seed)
    val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = 0xDFF; it.clockIsOsTick = true }
    var nowMs = 1_000L
    fun tick(ms: Long = nowMs): Long = ms * 1024 / 1000
    val notes = ArrayList<String>()
    val lanes = WindowLanes { notes += "[$nowMs] $it" }
    val region = CfwModes.musicRegion(CfwModes.CACHE2_MAX_RIDERS, true)!!
    private val fx = Motion.effects(DamageMsg.Caps(2, 0xDFF), FLAGS)

    // ---- the window: a bar playing a song
    var bar = if (wipe) LINE else if (scope || bars != null) STRIP else NP_BAR
    var d = 8
    var songZero = 0L
    var durMs = 200_000L
    var playing = true
    var keyGen = 0
    /** A box over the lane (the shell's gate says no lanes). */
    var boxOver = false
    fun heard(t: Long): Long = MusicMotion.heardAt(t, nowMs, place(), playing, 0)
    /** The song's place now: it stands during a stall ([stall]: the stream waits for data, the song still PLAYING). */
    fun place(): Long = stallPlace ?: (nowMs - songZero)
    private var stallPlace: Long? = null
    /** The window's stall rule, the product's own (`MusicGlasses.lanes`, the second review's finding 3). */
    private val still = MusicMotion.StillPlace(wm.damage.core.shell.SEEK_SLACK_MS)

    /** Stage S: the envelope Scope plays (made up by the seed: loud passages, quiet ones and silences, 10 minutes). */
    val viz = ScopeRehearsal.envelope(java.util.Random(seed).let { g -> var lv = 8
        IntArray(30_000) { i -> if (i % 400 == 0) lv = g.nextInt(16); if ((i / 400) % 5 == 4) 0 else (lv + g.nextInt(5) - 2).coerceIn(1, 15) } })
    /** MUS-V1c: Pulse's data — [viz] with a beat about every half second (the seed's ±20 ms), through its silences too. */
    val pulseViz by lazy { java.util.Random(seed xor 0x9B).let { g -> wm.damage.core.windows.music.BarsRehearsal.withBeats(viz, IntArray(1_190) { 300 + 500 * it + g.nextInt(41) - 20 }) } }
    private var scopeSpec: Pair<Int, LaneSpec>? = null
    /** Stage V1a: the bars' band frames, made up from the seed — MUS-V1aF (review b 11): a hashed level a cell (a seed a cell gave
     *  a slow ramp, all bands alike), and in each 20 s the 9th and 10th seconds quiet (levels 0–2), so that a stretch ending
     *  there ends low and its bars' j = 0 pose is the far one (u0 = U: Mirror's included, `-bars-mirror`). Only the bars' rigs
     *  read them. */
    val bands = wm.damage.core.windows.music.BarsRehearsal.bands(3_000) { fr, b ->
        var h = (seed * -7046029254386353131L) xor (fr * 0x9E3779B97F4A7C15uL.toLong()) xor (b * 0xC2B2AE3D27D4EB4FuL.toLong())
        h = (h xor (h ushr 31)) * -4658895280553007687L; h = h xor (h ushr 29)
        val v = ((h ushr 7) and 0xFFFF).toInt()
        if (fr % 400 in 180..219) v % 3 else v % 16 }
    private var barsSpec: Pair<Int, LaneSpec>? = null
    /** MUS-V1aF: how many times the set beside the bars changed in a walk (the line beside them, the Wipe's own, the bars'). */
    var setSwitches = 0
    private var lastSet: Pair<Boolean, Boolean>? = null
    /** MUS-V1aF: the bars beside the Wipe ([wipe] with [bars]), kept as the window keeps them (their count fixed by the Wipe in play). */
    private val wipeBars by lazy { stripSet(true) }
    /** The strip's set as the window makes it: the meter's (MUS-V1b), Pulse's (MUS-V1c), or the bars' with the count the card's bar and [wipe] give. */
    private fun stripSet(wipe: Boolean): MusicMotion.StripSet? = bars?.let { w ->
        MusicMotion.stripSet(w, STRIP, when (w) { "Meter" -> viz; "Pulse", "Rain in tempo" -> pulseViz; else -> bands }, joined, wipe)
            ?: throw IllegalArgumentException("the rig has no strip set for \"$w\"") }

    /** Stage W: ten minutes of lines 0.3–9 s long, one in eight empty; each row's right part a seeded noise (weight 0: none). */
    private val words: List<Pair<Long, Int>> = song ?: java.util.Random(seed xor 0x57).let { g -> var t = 500L
        generateSequence { (t to if (g.nextInt(8) == 0) 0 else if (joined && g.nextInt(10) == 0) 99 else 1 + g.nextInt(6)).also { t += if (g.nextInt(5) == 0) 300L + g.nextInt(900) else 1_200L + g.nextInt(7_800) } }
            .takeWhile { it.first < 600_000 }.toList() }
    val line = MusicMotion.LineLane("line", LINE, words.map { wm.damage.core.windows.music.LyricsSync.Line(it.first, "") }) { i ->
        wm.damage.core.gfx.Gray8(LINE.w, LINE.h).also { g -> val n = words.getOrNull(i)?.second ?: 0; val rr = java.util.Random(i * 31L + 7)
            val ink = if (n == 0) 0 else 120 + (i * 97) % (LINE.w - 120)
            // word-like blocks with a full-height first and last column, and [n] bytes of noise a row in all
            for (x in 0 until ink) if (x % 24 < 18 || x == ink - 1) for (y in 2 until LINE.h - 2) g.pix[y * g.w + x] = wm.damage.core.gfx.Level.of(12).toByte()
            for (y in 2 until LINE.h - 2) repeat(minOf(n, 99) * 2) { val x = rr.nextInt(maxOf(1, ink)); g.pix[y * g.w + x] = wm.damage.core.gfx.Level.of(4 + rr.nextInt(9)).toByte() } }
    }
    private var wipeSpec: Pair<List<Any>, LaneSpec>? = null
    /** Each stretch's T, by its program's place (a Wipe's stretches have their own lengths), and by its tag once sent. */
    private val planT = HashMap<Int, Int>()
    val tagT = HashMap<Int, Int>()
    /** Stage WF: how many stretches the planner was asked for, and the pictures of its own each sent one draws, by its tag. */
    var plans = 0
        private set
    private val planPics = HashMap<Int, Int>()
    val tagPics = HashMap<Int, Int>()

    /** What both lenses show in the line's row now against the song's place (`WipeRehearsal.miss`; null: right). */
    fun wipeMiss(tolMs: Long = wm.damage.core.windows.music.WipeRehearsal.TOL_MS): String? =
        wm.damage.core.windows.music.WipeRehearsal.miss(line, heard(nowMs), Arm.entries.map { sim.snapshot(it) }, d, tolMs)
    /** Stage WF: the glasses are showing the Wipe of the line heard now — the window wants it, its chain is open and drawing on
     *  both lenses, every message of the chain's landed and answered. */
    fun wipeShown(): Boolean = wipe && bar == LINE && playing && !boxOver && stallPlace == null && lanes.open && answered < nowMs &&
        line.fits(heard(nowMs), if (joined) MusicMotion.BarLane(MM_BAR, 8, 1, durMs) else null) &&
        lanes.openTags.map { it.second }.let { open -> Arm.entries.all { a -> (0..1).any { s -> sim.motionTagIn(a, s)?.let { it in open && (tagPics[it] ?: 0) > 0 } == true } } }

    /** The window's answer; a Wipe rig's and a rain rig's keep each program's T by its place ([planT]): their stretches are of
     *  their own lengths. */
    fun spec(): LaneSpec? = windowSpec()?.let { s -> if (!wipe && bars != "Rain in tempo") s else
        LaneSpec(s.key, s.rects, s.period, s.steps, s.tracks, s.statics, s.glyphs, s.passSegs, s.ahead) { at -> plans++; s.plan(at)?.also { planT[at.at4] = it.program.T; planPics[at.at4] = it.pictures.size } } }

    private fun windowSpec(): LaneSpec? {
        val stalled = still.stalled(nowMs, playing, place())
        if (!playing || boxOver || stalled) return null
        if (bar == STRIP && bars != null) return barsSpec?.takeIf { it.first == keyGen }?.second
            ?: MusicMotion.stripLanes(listOf(keyGen), stripSet(false)!!,
                if (joined) MusicMotion.BarLane(MM_BAR, 8, 1, durMs) else null) { heard(it) }.also { barsSpec = keyGen to it }
        if (bar == STRIP) return scopeSpec?.takeIf { it.first == keyGen }?.second
            ?: MusicMotion.scopeLanes(listOf(keyGen), STRIP, viz, if (joined) MusicMotion.BarLane(MM_BAR, 8, 1, durMs) else null) { heard(it) }
                .also { scopeSpec = keyGen to it }
        if (pass) return passSpec()
        if (bar == LINE && bars != null) {
            // MUS-V1aF (D208): as the window decides, once a line — beside the bars in one set where the line heard fits it; else the
            // Wipe's own set (the strip the phone's frames); a line no set holds, the bars' own set
            val card = if (joined) MusicMotion.BarLane(MM_BAR, 8, 1, durMs) else null
            val set = wipeBars!!
            val c = MusicMotion.chooseSet(line, heard(nowMs), card, set)
            // MUS-V1bF (review b 4): the strip field read as the window reads it — no set at all with the strip offered fails
            check(c.line || c.strip) { "at ${heard(nowMs)} ms the window's choice gives no set with the strip offered" }
            val beside = c.line && c.strip
            val alone = c.line && !c.strip
            val key = listOf(keyGen, beside, alone)
            if (lastSet != null && lastSet != (beside to alone)) setSwitches++
            lastSet = beside to alone
            return (wipeSpec?.takeIf { it.first == key } ?: (key to when {
                beside -> MusicMotion.wipeLanes(key, line, card, bars = set) { heard(it) }
                alone -> MusicMotion.wipeLanes(key, line, card) { heard(it) }
                else -> MusicMotion.stripLanes(key, set, card) { heard(it) }
            }).also { wipeSpec = it }).second
        }
        if (bar == LINE) {
            val card = if (joined) MusicMotion.BarLane(MM_BAR, 8, 1, durMs) else null
            val fits = line.fits(heard(nowMs), card)
            if (!fits && card == null) return null
            val key = listOf(keyGen, fits)
            return (wipeSpec?.takeIf { it.first == key } ?: (key to (if (!fits) MusicMotion.barLanes(key, MM_BAR, 8, 1, durMs) { heard(it) }
                else MusicMotion.wipeLanes(key, line, card) { heard(it) })).also { wipeSpec = it }).second
        }
        val grow = MusicMotion.barGrowth(bar.w, durMs, period, steps)
        val b = bar; val dur = durMs
        return LaneSpec(listOf(keyGen, b, dur), listOf(b), period, steps, MusicMotion.BAR_TRACKS, listOf(MusicMotion.barRecord(b.w, b.h, 8))) { at: LaneAt ->
            LanePlan(MusicMotion.barProgram(at.at4, at.fx, at.statics[0], b, at.d, 1, grow, at.steps),
                MusicMotion.barParams(b, at.d, heard(at.stepOneMs), dur, grow, at.steps))
        }
    }

    /** Stage L2: [MM_BAR] and [NP_BAR] as one set — the pass-through over their box first, then each bar's track (P0 / P1,
     *  P2 / P3), grown at this rig's period and steps. */
    private fun passSpec(): LaneSpec {
        val dur = durMs
        val bars = listOf(MM_BAR, NP_BAR)
        val grow = bars.map { MusicMotion.barGrowth(it.w, dur, period, steps) }
        return LaneSpec(listOf(keyGen, dur), bars, period, steps, MusicMotion.BAR_TRACKS + MusicMotion.BAR_TRACKS,
            bars.map { MusicMotion.barRecord(it.w, it.h, 8) }) { at: LaneAt ->
            val prog = Motion.program2(at.at4, at.fx, own = true, records = at.statics) {
                WindowLanes.passThrough(this, at.box!!, at.steps)
                for (i in bars.indices) MusicMotion.barTrack(this, at.statics[i], bars[i], at.d, 1, grow[i], at.steps, 2 * i)
            }
            LanePlan(prog, bars.indices.flatMap { i -> MusicMotion.barParams(bars[i], at.d, heard(at.stepOneMs), dur, grow[i], at.steps).take(2) }.toIntArray())
        }
    }

    /** Stage L2's vectors: a phone write of [level] over [r] on both lenses now (a mode-3 delta in a mode-8 batch, the next
     *  fid): inside the set's box and outside its lanes, it reaches the shadow and the pass-through shows it at the next
     *  step (`FIRMWARE.md` §7.3). */
    fun phoneWrite(r: Rect, level: Int) {
        val packed = ByteArray(r.w / 2 * r.h) { ((level shl 4) or level).toByte() }
        deliver(CfwModes.batch(listOf(CfwModes.delta(r, Zl.encodeCfw(packed), ++fid))))
    }
    private var fid = 0

    // ---- the event queue
    private class Ev(val t: Long, val seq: Long, val f: () -> Unit)
    private var seq = 0L
    private val q = java.util.PriorityQueue<Ev>(compareBy<Ev>({ it.t }, { it.seq }))
    fun at(t: Long, f: () -> Unit) { q += Ev(t, seq++, f) }

    // ---- what the rig saw
    /** RIGHT's motion bodies: (slot, tag, outcome, drawn, folded) and when they were handled. */
    val bodies = ArrayList<IntArray>()
    /** Lane messages sent: (tag, slot, sent at, PLAY-AFTER). */
    val sent = ArrayList<LongArray>()
    var closesSent = 0
    var flushes = 0L
    /** A notice tag closed while drawing when no keyframe, release or CLOSE of its slot went: a lane ended it. */
    val noticeClosedByLane = ArrayList<String>()
    private var noticeMayClose = false
    var upExtraNext = 0L
    /** Stage WF: every lane message takes this much longer (a link slow for minutes). */
    var laneExtra = 0L

    /** Stage WF: a timed link in the fixed latencies' place, modeled (reader a's F2, `private/build087/work-rmwa87/linkmodel.py`):
     *  one serial image link with three flushes in flight; a frame is answered [frameMs] after it begins (a lane's message
     *  [smallMs]) and the link is free again for the next 45 % of that before; an area's write ([areaMs]) and its count's read
     *  ([readMs]) begin only while nothing is in flight (`Shell.stageOwnRecord`). Medians, each with a lognormal spread of
     *  [sigma]; LE 2M's are `REMINDER.md`'s table (measured on glass). */
    class Link(val frameMs: Double, val smallMs: Double, val areaMs: Double, val readMs: Double, val sigma: Double = 0.35) {
        fun slower(by: Double) = Link(frameMs * by, smallMs * by, areaMs * by, readMs * by, sigma)
        companion object { val LE2M = Link(98.0, 71.0, 193.0, 85.0) }
    }
    var link: Link? = null
    private var linkFree = 0L
    private val unanswered = ArrayList<Long>()
    private fun inFlight(): Int { unanswered.removeAll { it <= nowMs }; return unanswered.size }
    private fun spread(ms: Double): Long = maxOf(10L, Math.round(ms * Math.exp(rnd.nextGaussian() * link!!.sigma)))
    /** When the last lane message's answer is (or was) in hand; far ahead while it is on its way. */
    private var answered = 0L
    /** The last flush's write end and its answer ([link]). */
    private var wroteAt = 0L
    private var answerAt = 0L
    private var reading = false
    /** Frames the visualizer beside the lanes has sent ([visualizer]). */
    var vizFrames = 0
        private set
    /** Stage WF: Music Mode's visualizer beside the lanes: a write of its strip [rate] times a second, each once [link] has room. */
    fun visualizer(rate: Int) {
        if (inFlight() < 3) { vizFrames++; up { phoneWrite(Rect(STRIP.x, STRIP.y, 64, STRIP.h), 1 + vizFrames % 14) }; at(nowMs + 1000 / rate + 2) { visualizer(rate) } }
        else at(nowMs + 1) { visualizer(rate) }
    }
    /** RIGHT's motion bodies are lost on the way (a dropped notification): only the mirror can tell an instance ended. */
    var dropBodies = false

    // ---- the vector's ops
    val steps0 = ArrayList<List<Pair<String, Any>>>()
    private fun rec(vararg ops: Pair<String, Any>) { if (record) steps0 += ops.toList() }

    private fun upLat(): Long = if (fixed) 20 else 10L + rnd.nextInt(30)
    /** The uplink keeps its order (one stream to the lenses): a message lands after every message sent before it. */
    /** When the last message on its way to the lenses lands: the uplink is drained once [nowMs] passes it. */
    var lastUp = 0L
        private set
    /** A session start drops what the old session still had on its way (a new link, a new lease). */
    private var linkGen = 0
    private fun up(extra: Long = 0, ms: Double? = null, f: () -> Unit): Long {
        val ln = link
        val t = if (ln == null) maxOf(lastUp + 1, nowMs + upLat() + extra) else {
            val med = ms ?: ln.frameMs
            val from = maxOf(nowMs, linkFree)
            answerAt = from + spread(med) + extra
            linkFree = maxOf(from, answerAt - Math.round(0.45 * med)); wroteAt = linkFree
            unanswered += answerAt; at(answerAt) { pump() }
            maxOf(lastUp + 1, (wroteAt + answerAt) / 2)
        }
        lastUp = t
        val g = linkGen
        at(t) { if (g == linkGen) f() }
        return t
    }
    /** The last deliveries (a failure's trace). */
    val log = ArrayDeque<String>()
    /** Every lane tag sent before a release: none may stay open once the release's frame has landed. */
    val endedTags = HashSet<Int>()
    private fun downLat(): Long = if (fixed) 25 else 15L + rnd.nextInt(35)

    init {
        for (a in Arm.entries) {
            sim.conformanceLease(a, true, tick())
            sim.conformanceControl(a, DamageMsg.OP_CACHE_SIZE, 256, tick())
            sim.conformanceControl(a, DamageMsg.OP_FLAGS_SET, FLAGS, tick())
            sim.conformancePage(a, true)
            sim.conformanceMessage(a, KEYFRAME, tick())
        }
        rec("tick" to tick(), "lease" to "acquire", "cachesize" to 256, "flags" to FLAGS, "page" to true, "msg" to hex(KEYFRAME))
        drain()
        renewLease()
        if (!record) timeText()
    }

    /** The transport renews the lease every 45 s against the firmware's 87.9-s expiry (`CLAUDE.md`); a renewal of a live
     *  lease keeps the cache. (A recorded vector is seconds long: it never reaches one.) */
    private fun renewLease() {
        at(nowMs + 45_000) { val g = linkGen; up { if (g == linkGen) for (a in Arm.entries) sim.conformanceLease(a, true, tick()) }; renewLease() }
    }

    /** Both lenses take [msg] now (the recorded form: one tick, both lenses). */
    fun deliver(msg: ByteArray) {
        log.addLast("[$nowMs] " + hex(msg.copyOf(minOf(msg.size, 12)))); while (log.size > 24) log.removeFirst()
        for (a in Arm.entries) sim.conformanceMessage(a, msg, tick())
        rec("tick" to tick(), "msg" to hex(msg))
        drain()
    }

    private fun drain() {
        sim.conformanceSent(Arm.LEFT)
        for ((field, body) in sim.conformanceSent(Arm.RIGHT)) {
            if (field != 114) continue
            val m = Pb.fields(body).associate { it.field to (it.varint ?: 0L) }
            val slot = m[2]?.toInt() ?: -1; val tag = m[3]?.toInt() ?: -1; val outcome = m[4]?.toInt() ?: -1
            bodies += intArrayOf(slot, tag, outcome, (m[6] ?: -1).toInt(), (m[7] ?: -1).toInt())
            if (tag and 0xF000 == NOTICE_TAG && outcome == 1 && !noticeMayClose) noticeClosedByLane += "[$nowMs] notice 0x%04x closed while drawing".format(tag)
            if (tag and 0xF000 == WindowLanes.TAG && !dropBodies) {
                val st = sent.lastOrNull { it[0].toInt() == tag }
                val word = when (outcome) { 0 -> "drew"; 1 -> "closed"
                    2 -> "refused: reason ${m[10]} (${if (st?.get(3) == 1L) "PLAY-AFTER" else "PLAY"}, song at ${heard(nowMs) / 1000} s of ${durMs / 1000} s)"
                    else -> "outcome $outcome" }
                val drawn = m[6]; val folded = m[7]; val us = m[9]
                at(nowMs + downLat()) { lanes.notify(tag, word, drawn, folded, us); pump() }
            }
        }
    }

    /** No more pumps: what was sent plays out (a recorded vector's end). */
    var frozen = false

    /** The next release's frame is cut by the budget: the lane's cells go in the frame of the pump after (the
     *  compositor's residual), and are unwritten until that frame is submitted. */
    var splitNext = false
    private val residual = ArrayList<Pair<Rect, Rect>>()
    /** Pumps where a chain ended and the next started (the frame between them holding its slots); pumps where the next
     *  started in the pump after the one that ended a chain, with no area written between (the area already proven);
     *  releases whose cells a later frame wrote. */
    var startsInTheEndingPump = 0
    var startsAtTheNextPump = 0
    var splits = 0
    private var endedAtPump = -1L
    private var pumps = 0L
    private var writesAtEnd = 0

    /** The shell's pump: the chain's step, this pump's frame (what it writes, held as the chain holds its slots once its
     *  step is taken), an area's write, a message, the next wake. [paint]: the time text repaints in this pump. */
    fun pump(paint: Boolean = false) {
        if (frozen) return
        if (link != null && inFlight() >= 3) return              // no room: an answer pumps again
        pumps++
        val residualNow = residual.toList()
        lanes.pump(WindowLanes.Env(nowMs, spec(), if (boxOver) "a notice box over a lane" else if (!playing) "paused" else null, d, region, fx,
            written = { it !in residual }) { slot ->
            sim.motionTagIn(Arm.RIGHT, slot)
        })
        val held = lanes.heldSlots
        val writes = ArrayList<Pair<Rect, Rect>>()
        writes += residualNow; residual.removeAll(residualNow)
        val ended = lanes.takeRelease()
        ended?.let { rel ->
            endedTags += sent.map { it[0].toInt() }
            endedAtPump = pumps; writesAtEnd = areaWrites()
            if (splitNext) { splitNext = false; splits++; residual += rel; at(nowMs) { pump() } } else writes += rel
        }
        if (paint) writes += digits()
        frame(writes, held, repump = ended != null || residualNow.isNotEmpty())
        if (link != null && !reading && inFlight() == 0) lanes.records.firstOrNull { it.state == StagedRecord.State.ACKED }?.let { r ->
            reading = true
            at(nowMs + spread(link!!.readMs)) { reading = false; if (r.state == StagedRecord.State.ACKED) r.state = StagedRecord.State.PROVEN; pump() }
        }
        (if (link == null || inFlight() == 0) lanes.wanted() else null)?.let { r ->
            r.state = StagedRecord.State.SENT
            val w = CfwModes.cacheUpdate2(listOf(CfwModes.CacheWrite2(r.off / 4, r.encoded)), CfwModes.CACHE2_MAX_RIDERS)
            writeBytes += intArrayOf(w.size, CfwModes.zwrite(w).size)
            val landed = up(ms = link?.areaMs) { ring(r.off); deliver(w) }
            if (link != null) { val b = answerAt; at(b) { if (r.state == StagedRecord.State.SENT) r.state = StagedRecord.State.ACKED; pump() } }
            else at(landed + downLat() + 40 + proofExtra) { if (r.state == StagedRecord.State.SENT) { r.state = StagedRecord.State.PROVEN; pump() } }
        }
        lanes.takeSend()?.let { m ->
            val id = ++flushes
            val tag = ((m[6].toInt() and 0xFF) or ((m[7].toInt() and 0xFF) shl 8)).toLong()
            val after = m[1].toInt() == CfwModes.MOTION_PLAY_AFTER
            if (!after && ended != null) startsInTheEndingPump++
            if (!after && ended == null && endedAtPump >= 0 && pumps - endedAtPump <= 3 && areaWrites() == writesAtEnd) startsAtTheNextPump++
            if (!after) endedAtPump = -1
            sent += longArrayOf(tag, m[2].toLong(), nowMs, if (after) 1 else 0)
            tagT[tag.toInt()] = planT[(m[4].toInt() and 0xFF) or ((m[5].toInt() and 0xFF) shl 8)] ?: 0
            tagPics[tag.toInt()] = planPics[(m[4].toInt() and 0xFF) or ((m[5].toInt() and 0xFF) shl 8)] ?: 0
            tagArea[tag.toInt()] = (((m[4].toInt() and 0xFF) or ((m[5].toInt() and 0xFF) shl 8)) * 4 - region.first) / WindowLanes.AREA_BYTES
            lanes.sent(id)
            val extra = upExtraNext + laneExtra
            upExtraNext = 0
            val g0 = linkGen
            answered = Long.MAX_VALUE
            up(extra, link?.smallMs) {
                deliver(m)
                if (link != null) return@up
                val back = nowMs + downLat()
                val w = nowMs
                val g = linkGen
                answered = back
                at(back) { if (g == linkGen) { lanes.flushDone(id, true, nowMs, w, back); pump() } }
            }
            if (link != null) { val w = wroteAt; val b = answerAt; answered = b; at(b) { if (g0 == linkGen) { lanes.flushDone(id, true, nowMs, w, b); pump() } } }
        }
        lanes.wakeAt?.let { w -> at(w) { pump() } }
    }

    private fun areaWrites() = notes.count { "written for its programs" in it }

    // ---- stage S: the ring of areas
    /** Each area write: its mode-19 bytes and their deflated mode-25 form (what the transport sends where ZWRITE is in force). */
    val writeBytes = ArrayList<IntArray>()
    /** The area a sent stretch's program lies in, by tag. */
    private val tagArea = HashMap<Int, Int>()
    /** Area writes that landed while a lane instance reading that area was open on a lens (`FIRMWARE.md` §7.11: never). */
    val ringMeets = ArrayList<String>()
    /** Held this much longer before an area's write is proven (a slow read of the cache count). */
    var proofExtra = 0L
    private fun ring(off: Int) {
        val area = (off - region.first) / WindowLanes.AREA_BYTES
        for (a in Arm.entries) for (slot in 0..1) {
            val tag = sim.motionTagIn(a, slot)?.takeIf { it and 0xF000 == WindowLanes.TAG } ?: continue
            if (tagArea[tag] == area) ringMeets += "[$nowMs] area $area written while tag 0x%04x reading it is open in slot %d on %s".format(tag, slot, a)
        }
    }
    /** The areas written, in order (the notes' "area N written"). */
    fun areasWritten(): List<Int> = notes.filter { "written for its programs" in it }.map { it.substringAfter("area ").substringBefore(" ").toInt() }

    /** The frame of one pump, as `CfwTransportBase.withMotionCloses` sends it (its meet rule, `motionClosesMet`): a CLOSE of each lane slot whose open
     *  instance (its areas on the lens: the owned rect, or the program's areas while waiting) one of [writes] meets, on
     *  either lens, unless the slot is in [held] (`FlushRequest.held`, fixed at the submit); decided when the frame is
     *  encoded, in stream order (the model is the mirror). The notice's slot is left to its own close pass (its grace
     *  under the time text is declined, `MM-decisions.md`). [repump]: the frame carried a lane's cells — its completion
     *  pumps again, as the shell's FlushDone does. */
    private fun frame(writes: List<Pair<Rect, Rect>>, held: Set<Int>, repump: Boolean) {
        if (writes.isEmpty()) return
        val landed = up {
            // the lane's instances on each lens, met by the transport's own rule (the second review's finding 4)
            val open = Arm.entries.associateWith { a -> sim.motionWindows(a).filter { w -> w.slot in 0..1 && sim.motionTagIn(a, w.slot)?.let { it and 0xF000 == WindowLanes.TAG } == true } }
            val slots = wm.damage.core.transport.CfwTransportBase.motionClosesMet(open, writes, held)
            if (slots.isNotEmpty()) { closesSent++; deliver(CfwModes.batch(slots.map { CfwModes.motionClose(it) }, engine = true)) }
        }
        if (repump) at(landed + downLat()) { pump() }
    }

    /** The time text as the transport reads its write: a cached glyph run, from its origin to the panel's edges
     *  (`CfwTransportBase.motionWriteRects`, DrawText2) — Now Playing's elapsed digits left of the bar and above its
     *  row, Music Mode's time line right of its bar. */
    private fun digits(): Pair<Rect, Rect> {
        val (x, y) = if (bar == NP_BAR) (bar.x - 64) to (bar.y - 6) else (MM_BAR.right + 12) to (MM_BAR.y - 2)   // Music Mode: the card's time line
        fun toEdge(x0: Int) = Rect(maxOf(0, x0), y, wm.damage.core.geom.Geometry.PANEL_W - maxOf(0, x0), wm.damage.core.geom.Geometry.PANEL_H - y)
        return toEdge(x - d) to toEdge(x + d)
    }

    /** The time text's once-a-second repaint while the song plays (none in a recorded run). */
    private fun timeText() {
        at((nowMs / 1000 + 1) * 1000) { if (playing) pump(paint = true); timeText() }
    }

    /** Now Playing ↔ Music Mode: the bar moves to the other layout's rect (a new key; the chain ends). Stage S (a Scope
     *  rig): Scope ↔ Bars in Music Mode — the lane moves between the strip and the card's bar. */
    fun layout() { bar = if (wipe) (if (bar == LINE) MM_BAR else LINE) else if (scope || bars != null) (if (bar == STRIP) MM_BAR else STRIP) else if (bar == NP_BAR) MM_BAR else NP_BAR; keyGen++; pump() }

    /** Runs every event due up to [until]; the lenses wake each 8 ticks while an instance is due. */
    fun runUntil(until: Long) {
        var at = nowMs
        var same = 0
        while (true) {
            val e = q.peek()
            val next = nextWake()
            if (e != null && e.t <= until && (next == null || e.t <= next)) {
                q.poll(); nowMs = maxOf(nowMs, e.t)
                // the row `MUSW-late-end`: a lane that asks to be looked at again at an instant already past is pumped again at
                // once, and the clock never moves — past [SAME_INSTANT_MAX] events at one instant the run fails, said, instead
                // of repeating without bound
                if (nowMs != at) { at = nowMs; same = 0 } else if (++same > SAME_INSTANT_MAX)
                    throw AssertionError("$same events at $nowMs ms without the clock moving: an unbounded loop of pumps; the last notes ${notes.takeLast(3)}")
                e.f(); continue
            }
            if (next == null || next > until) { nowMs = until; return }
            nowMs = next
            for (a in Arm.entries) sim.conformanceWake(a, tick())
            rec("tick" to tick(), "wake" to true)
            drain()
        }
    }

    /** The next whole period of the engine while any instance is drawing or waiting (ms), or null. */
    private fun nextWake(): Long? {
        val busy = Arm.entries.any { a -> sim.motionForTest(a).slots.any { it != null && it.drawing } }
        if (!busy) return null
        val stepMs = maxOf(4L, period * 1000L / 1024 / 2)
        return (nowMs / stepMs + 1) * stepMs
    }

    // ---- the events
    fun seek(byMs: Long) { songZero -= byMs; keyGen++; pump() }
    fun pause() { playing = false; pump() }
    fun play() { playing = true; keyGen++; pump() }
    fun track() { stallPlace = null; songZero = nowMs; durMs = 60_000L + rnd.nextInt(300_000); keyGen++; pump() }
    /** The stream stops giving data while the song plays: the place stands ([unstall] moves it on from there). */
    fun stall() { stallPlace = place(); pump() }
    /** Data again: the place moves on from where it stood — the song's zero moved by the stall (a new key, as the window's
     *  zero moving past its paint makes one). */
    fun unstall() { val p = stallPlace ?: return; stallPlace = null; songZero = nowMs - p; keyGen++; pump() }

    /** A keyframe: it closes every instance on both lenses (§5.6); the shell tells the chain. */
    fun keyframe() {
        up { noticeMayClose = true; deliver(KEYFRAME); noticeMayClose = false }   // in stream order, as the shell's flush
        lanes.keyframed(); pump()                                                 // told at its submit, as the shell does
    }

    /** A session start after a release point: the lease again frees the cache and ends every instance. */
    fun session() {
        linkGen++
        answered = 0
        noticeMayClose = true
        for (a in Arm.entries) {
            sim.conformanceLease(a, false, tick()); sim.conformanceLease(a, true, tick())
            sim.conformanceControl(a, DamageMsg.OP_CACHE_SIZE, 256, tick())
            sim.conformanceControl(a, DamageMsg.OP_FLAGS_SET, FLAGS, tick())
            sim.conformanceMessage(a, KEYFRAME, tick())
        }
        drain()
        noticeMayClose = false
        noticeWritten = false
        lanes.reset("session start"); pump()
    }

    private var noticeWritten = false
    private var noticeTags = 0
    /** The notice's PLAY in slot 2: [near] its box meets the lane's meeting box (the shell then asks no lanes first). */
    fun notice(near: Boolean) {
        val progs = listOf(Rect(100, 40, 248, 80), Rect(bar.x, bar.y - 30, 248, 40)).mapIndexed { i, box ->
            Motion.program(NOTICE_AT4 + 64 * i) { track(box, Motion.Backdrop.Level(3)) { fill(9, 16) } }
        }
        // written once a session: a write meeting an open instance's read range would close it (§5.6)
        if (!noticeWritten) { val w = CfwModes.cacheUpdate2(progs.flatMap { p -> p.records.map { (o, b) -> CfwModes.CacheWrite2(o, b) } }, CfwModes.CACHE2_MAX_RIDERS); up { deliver(w) }; noticeWritten = true }
        val play = Motion.play(progs[if (near) 1 else 0], 2, 34, NOTICE_TAG + (noticeTags++ and 0xFFF), 0, IntArray(4))
        // a notice's PLAY replaces the one before it in slot 2 (its own close pass, not a lane's)
        up { noticeMayClose = true; deliver(play); noticeMayClose = false }
    }

    /** A PLAY in slot 3 over the bar (a stand-in for anything that closes the chain on the glasses): its close pass ends
     *  the lane's instances on both lenses. */
    fun foreignClose() {
        val prog = Motion.program(NOTICE_AT4 + 128) { track(Rect(bar.x, bar.y, 64, bar.h), Motion.Backdrop.Level(2)) { fill(4, 4) } }
        val w = CfwModes.cacheUpdate2(prog.records.map { (o, b) -> CfwModes.CacheWrite2(o, b) }, CfwModes.CACHE2_MAX_RIDERS)
        up { deliver(w) }
        up { deliver(Motion.play(prog, 3, 34, 0x1234, 0, IntArray(4))) }
    }

    /** The tags sent for chains that have ended (every lane tag sent but the open chain's own). */
    fun endedTagsNow(): Set<Int> = sent.map { it[0].toInt() }.toSet() - lanes.openTags.map { it.second }.toSet()

    /** The notice in slot 2 is still drawing on RIGHT. */
    fun noticeDrawing(): Boolean = sim.motionForTest(Arm.RIGHT).slots.getOrNull(2)?.let { it.drawing && it.tag and 0xF000 == NOTICE_TAG } == true

    /** Lane tags open in slots 0 and 1 on either lens. */
    fun laneTagsOpen(): List<Int> = Arm.entries.flatMap { a -> (0..1).mapNotNull { s -> sim.motionTagIn(a, s)?.takeIf { it and 0xF000 == WindowLanes.TAG } } }

    fun vector(name: String): kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.buildJsonObject {
        put("name", kotlinx.serialization.json.JsonPrimitive(name))
        put("contract", kotlinx.serialization.json.JsonPrimitive(2))
        put("start", kotlinx.serialization.json.JsonPrimitive("zero"))
        put("panel", kotlinx.serialization.json.JsonPrimitive(true))
        // the bit-11 build the lanes are played on, the image planned for his glasses (stage VW) and that image with the fall
        // (stage VW2), each answered as stored
        put("features", kotlinx.serialization.json.JsonArray(listOf(0xDFF, 0x11FDFF, 0x13FDFF).map { kotlinx.serialization.json.JsonPrimitive(it) }))
        put("steps", kotlinx.serialization.json.JsonArray(steps0.map { ops ->
            kotlinx.serialization.json.buildJsonObject {
                put("ops", kotlinx.serialization.json.JsonArray(ops.map { (k, v) -> kotlinx.serialization.json.buildJsonObject {
                    put(k, when (v) { is Int -> kotlinx.serialization.json.JsonPrimitive(v); is Long -> kotlinx.serialization.json.JsonPrimitive(v)
                        is Boolean -> kotlinx.serialization.json.JsonPrimitive(v); else -> kotlinx.serialization.json.JsonPrimitive(v.toString()) })
                } }))
                put("expect", kotlinx.serialization.json.JsonObject(emptyMap()))
            }
        }))
    }

    companion object {
        /** Events at one instant past which [runUntil] says an unbounded loop (the most a passing run makes is far below it). */
        const val SAME_INSTANT_MAX = 20_000
        /** Ladder stage 5's flags (`FIRMWARE.md` §7.9): DRAW2, ENGINE, BIND, ZWRITE, EFFECTS. */
        const val FLAGS = 0x7C
        const val NOTICE_TAG = 0xE000
        /** Now Playing's bar and Music Mode's: apart, so a PLAY's close pass for one never meets the other's instances. */
        val NP_BAR = Rect(100, 300, 400, 10)
        val MM_BAR = Rect(220, 120, 200, 6)
        /** Stage S: Music Mode's Scope strip at 480 (`ScopeRehearsal.strip`), apart from both bars. */
        val STRIP = ScopeRehearsal.strip(480)
        /** Stage W: Music Mode's current line, under the card's bar. */
        val LINE = Rect(40, 200, 560, 24)
        /** Scope's steps a stretch on [STRIP] (T from the room, the product's arithmetic). */
        val SCOPE_T: Int by lazy { MusicMotion.scopeLanes(0, STRIP, ScopeRehearsal.envelope(IntArray(1) { 1 })) { it }.steps }
        /** Stage L2: Scope's steps with the card's bar in its set (the joined rig's). */
        val SCOPE_BAR_T: Int by lazy { MusicMotion.scopeLanes(0, STRIP, ScopeRehearsal.envelope(IntArray(1) { 1 }), MusicMotion.BarLane(MM_BAR, 8, 1, 200_000L)) { it }.steps }
        /** The notice's program in the notice region (above the lanes' slice). */
        val NOTICE_AT4 = (CfwModes.noticeRegion(CfwModes.CACHE2_MAX_RIDERS, true)!!.first) / 4
        val KEYFRAME: ByteArray = CfwModes.keyframe(Zl.encodeCfw(ByteArray(320 * 480)))
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }
}
