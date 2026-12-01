package wm.damage.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import wm.damage.core.geom.Geometry
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.transport.Arm
import wm.damage.core.transport.LadderRecord
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.effects

/**
 * FILM F1 (`FILM-spec.md` §1, F1's part of §3): `desktop --film SHEET OUT` runs the real shell on the simulator in real
 * time from a cue sheet ([FilmSheet]) and writes what LEFT's lens shows: `OUT/film.mkv` (640×480, 60 fps, FFV1,
 * lossless), `OUT/final.mp4` (1920×1080, the film at 2× with each label in the band above it, the song — or, without
 * one, a click on each cue), and `OUT/times.txt` (every source of time in the film, measured or modeled). Scratch under
 * `OUT/work/`, where each take's scene gets its own copy of `books=` ([takeBooks]); nothing under `~/.damage` is read, no
 * port is bound, no window opens, nothing is started on the PC.
 *
 * The run: the sheet is read whole first; then a warm-up take and the recorded take, each on a fresh [SceneWorld] (the
 * snapshot judge's PC arrangement) over a fresh model at stage 5 with a 256 KiB session, from a stored ladder record.
 * A thread of the film's own is the glasses' engine: it polls each lens every millisecond and reads its clock inside
 * the model's lock. Ring cues go through the input hook on both lenses, then the ring's stock message
 * ([SimTransport.ringFire]). Every present on LEFT is copied with its stamp (the clock read inside the lock), and a
 * writer turns the stamps into a constant 60 fps stream: frame k is the last present stamped at or before k/60 s — a
 * writer or an encoder that falls behind changes no frame. A recorded take fails, and the exit says so (1), on a step
 * dropped, one later than one output frame ([LATE_LIMIT_MS]), or an up or down cue that opened no play on LEFT's model
 * within [NOTCH_PLAY_MS] ([rule]); the verdict, the late steps' count and worst and the misses open `times.txt`.
 */
internal object Film {
    const val FPS = 60
    /** A step later than this (a quarter frame) is a late step: counted, with the worst, on `times.txt`'s first line. */
    const val LATE_NOTE_MS = 4.0
    /** A step later than this (one output frame) fails the take (`decisions.md` D24, D29): it can show a frame late. */
    const val LATE_LIMIT_MS = 1000.0 / FPS
    /** D42: an up or down cue opens a play on LEFT's model within this of its fired time — the ring's hook opens it inside
     *  the fire's hold of the model's lock and the engine notes it at its next poll; a program the shell sends in answer
     *  takes the 30 ms down pipe ([TIMING]) at least, so it cannot count. */
    const val NOTCH_PLAY_MS = 20L
    /** §1.3: the fit 60 ms + 50 ms/KB through the four Phase 2 medians measured on his glasses (`REMINDER.md`: < 500 B
     *  71 · 0.5–1.5 KB 98 · 1.5–3 KB 193 · 3–6 KB 276 ms) — the fit and its 30/30 split of the floor are modeled. */
    val TIMING = SimTransport.Timing(ackMs = 0, bytesPerSec = 20_480.0, downMs = 30, upMs = 30)
    /** The stored ladder record's stage and session size, and the model's DamageCaps features (C3: bit 11, EFFECTS). */
    const val STAGE = 5
    const val SESSION_KIB = 256
    const val FEATURES = 0xdff
    /** The lens tint `--snapshot` and `MotionCheck` use: level v·17 → R ⌊0.16v⌋, G ⌊1.05v⌋ (at most 255), B ⌊0.34v⌋. */
    private val TINT: ByteArray = ByteArray(16 * 3).also { t ->
        for (n in 0 until 16) {
            val v = n * 17
            t[n * 3] = (v * 0.16).toInt().toByte(); t[n * 3 + 1] = minOf(255, (v * 1.05).toInt()).toByte(); t[n * 3 + 2] = (v * 0.34).toInt().toByte()
        }
    }
    private const val FONT = "/usr/share/fonts/dejavu/DejaVuSans-Bold.ttf"
    private val clock: () -> Long = System::currentTimeMillis

    data class Args(val sheet: Path, val out: Path, val song: Path?, val beats: Path?, val books: Path?)

    /** One play the engine saw open on LEFT (an instance's slot, or a restart of it), with its steps so far. */
    class Play(val atMs: Long, val slot: Int, val period: Int, val steps: Int) { var drawn = 0; var folded = 0 }

    /** One take's figures. */
    class Take(val n: Int) {
        val late = Array(2) { ArrayList<Double>() }
        /** Each wake's cost on this PC (µs): the model's step — its draw and present, and the recorder's copy — per lens. */
        val wakeUs = Array(2) { ArrayList<Long>() }
        val plays = ArrayList<Play>()
        val fired = ArrayList<Pair<FilmSheet.Cue, Long>>()     // each acting cue and its time on the film's clock
        /** The up and down cues that opened no play on LEFT within [NOTCH_PLAY_MS] ([notchMisses]), once the take ended. */
        var misses: List<FilmSheet.Cue> = emptyList()
        var presents = 0
        var highWater = 0
        var frames = 0
        var readyMs = 0L
        /** Film t = 0 on the run's clock. */
        var t0Ms = 0L
        /** Steps the model passed over on either lens from film t = 0 to the end (its field 33, `foldsSinceBoot`). */
        var dropped = 0L
        val failures = ArrayList<String>()
        fun lateOver(): Int = late.sumOf { l -> l.count { it > LATE_NOTE_MS } }
        fun worst(): Double = late.maxOf { l -> l.maxOrNull() ?: 0.0 }
        fun notches(): Int = fired.count { isNotch(it.first) }
    }

    /** The recorded take's rule (D24, D29): no step dropped, and none later than one output frame. */
    fun lateFailure(lateMs: List<Double>, dropped: Long): String? {
        val over = lateMs.count { it > LATE_LIMIT_MS }
        val why = listOfNotNull(
            if (dropped > 0) "$dropped step(s) dropped" else null,
            if (over > 0) "$over step(s) later than one frame (%.1f ms; the worst %.1f ms)".format(LATE_LIMIT_MS, lateMs.max()) else null)
        return if (why.isEmpty()) null else "the recorded take has ${why.joinToString(" and ")}"
    }

    private fun isNotch(c: FilmSheet.Cue): Boolean = (c.act as? FilmSheet.Gesture)?.word.let { it == "up" || it == "down" }

    /** D42: the up and down cues of [fired] (each with its fired time on the film's clock) that opened no play on LEFT
     *  within [NOTCH_PLAY_MS]; [playsAt] is each play's film ms as the engine noted it. Such a notch the shell drew as a
     *  plain shift (an effect re-staging after a `set`), and the take held with no word of it. */
    fun notchMisses(fired: List<Pair<FilmSheet.Cue, Long>>, playsAt: List<Long>): List<FilmSheet.Cue> =
        fired.filter { (c, at) -> isNotch(c) && playsAt.none { it in at..at + NOTCH_PLAY_MS } }.map { it.first }

    /** Cues by sheet line, a repeat's number after it. */
    fun lines(cues: List<FilmSheet.Cue>): String = cues.joinToString(", ") { "line ${it.line}" + if (it.rep > 1) " #${it.rep}" else "" }

    /** D42's part of the rule: every notch opened a play. */
    fun notchFailure(misses: List<FilmSheet.Cue>, notches: Int): String? = if (misses.isEmpty()) null else
        "${misses.size} of $notches up/down cue(s) opened no play on the glasses' model within $NOTCH_PLAY_MS ms: ${lines(misses)}"

    /** The recorded take's whole rule (D24, D29, D42): empty when it holds. */
    fun rule(t: Take): List<String> = listOfNotNull(lateFailure(t.late.flatMap { it }, t.dropped), notchFailure(t.misses, t.notches()))

    fun run(a: Args): Int {
        val beats = try { readBeats(a.beats) } catch (e: Exception) { println("film: the beat list ${a.beats} cannot be read: $e"); return 1 }
        val sheet = try { FilmSheet.parse(Files.readString(a.sheet), beats) } catch (e: FilmSheet.SheetError) {
            println("film: ${a.sheet}: ${e.message} — nothing run"); return 1
        }
        for (tool in listOf("ffmpeg")) if (exec(listOf(tool, "-hide_banner", "-version"), null) != 0) { println("film: $tool is not runnable — nothing run"); return 1 }
        if (!Files.isRegularFile(Path.of(FONT))) { println("film: the label face $FONT is missing — nothing run"); return 1 }
        a.song?.let { if (!Files.isRegularFile(it)) { println("film: the song $it is not a file — nothing run"); return 1 } }
        val out = a.out
        val work = out.resolve("work")
        a.books?.let { b ->
            if (!Files.isDirectory(b)) { println("film: the books folder $b is not a folder — nothing run"); return 1 }
            val o = out.toAbsolutePath().normalize()
            if (listOf(b.toRealPath(), b.toAbsolutePath().normalize()).any { o.startsWith(it) || it.startsWith(o) }) {
                println("film: the books folder $b and OUT $out lie one inside the other — nothing run"); return 1
            }
        }
        Files.createDirectories(work)
        for (f in listOf("film.mkv", "final.mp4", "times.txt")) Files.deleteIfExists(out.resolve(f))
        println("film: ${sheet.cues.size} cues, ${FilmSheet.fmt(sheet.endMs / 1000.0)} s; a warm-up take, then the recorded take")
        val warm = take(1, sheet, work, a.books, null)
        println("film: warm-up take: ${summary(warm)}")
        val rec = take(2, sheet, work, a.books, out.resolve("film.mkv"))
        println("film: recorded take: ${summary(rec)}")
        val failures = ArrayList(rec.failures)
        failures += rule(rec)
        if (failures.isEmpty() || Files.isRegularFile(out.resolve("film.mkv"))) {
            val joined = join(sheet, out, work, a.song)
            if (joined != null) failures += joined
        }
        writeTimes(out.resolve("times.txt"), a, sheet, warm, rec, work.resolve("take2/journal.jsonl"))
        println("film: wrote ${out.resolve("film.mkv")}, ${out.resolve("final.mp4")}, ${out.resolve("times.txt")}")
        if (warm.failures.isNotEmpty()) println("film: the warm-up take said (not counted): ${warm.failures}")
        if (failures.isEmpty()) { println("film: HOLDS"); return 0 }
        println("film: ${failures.size} FAILURE(S):")
        for (f in failures) println("  - $f")
        return 1
    }

    /** The beat list: viz.py's DVIZ (its beat times, `VizData`), or plain text with one time in seconds a line. */
    fun readBeats(p: Path?): List<Double> {
        if (p == null) return emptyList()
        val b = Files.readAllBytes(p)
        if (b.size >= 4 && String(b, 0, 4, Charsets.US_ASCII) == "DVIZ")
            return wm.damage.core.windows.music.VizData.decode(b).beatsMs.map { it / 1000.0 }
        return String(b).lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.map {
            it.toDoubleOrNull() ?: throw IllegalArgumentException("'$it' is not a time in seconds")
        }
    }

    /** D42: the books a take's scene sees — a copy of [src] (`books=`) in the take's own scratch [dir], made before the
     *  scene exists, or an empty folder without one. Files' Trash in a scene and the take's cleanup then reach only the
     *  copy; each take copies afresh, so the recorded take sees what the warm-up saw. Links are followed, so the copy
     *  holds plain files and folders only and no delete under [dir] reaches through one. */
    fun takeBooks(src: Path?, dir: Path): Path {
        val dest = Files.createDirectories(dir.resolve("books"))
        if (src == null) return dest
        Files.walk(src, java.nio.file.FileVisitOption.FOLLOW_LINKS).use { s ->
            s.forEach { p ->
                val d = dest.resolve(src.relativize(p).toString())
                if (Files.isDirectory(p)) Files.createDirectories(d) else Files.copy(p, d)
            }
        }
        return dest
    }

    private fun take(n: Int, sheet: FilmSheet.Sheet, work: Path, src: Path?, film: Path?): Take = runBlocking {
        val t = Take(n)
        val dir = work.resolve("take$n")
        dir.toFile().deleteRecursively()
        Files.createDirectories(dir)
        val books = takeBooks(src, dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = FEATURES }
        val c1 = dir.resolve("c1-stage")
        Files.writeString(c1, LadderRecord(stage = STAGE, sessionKib = SESSION_KIB).encode())
        val transport = SimTransport(sim, scope, TIMING, c1StageFile = c1)
        val opens = CheckOpensNothing()
        val world = SceneWorld(Files.createDirectories(dir.resolve("world")), books.toString(), dir.resolve("journal.jsonl"),
            scope, sim, transport, opens)
        val engine = Engine(sim, t)
        engine.thread.start()
        var recorder: Recorder? = null
        try {
            val shell = world.shell
            val setupAt = clock()
            shell.start()
            shell.updateSettings { it.copy(heightMode = sheet.height ?: it.heightMode, cachedText = "on") }
            if (!ready(world, sim, transport, t)) return@runBlocking t
            t.readyMs = clock() - setupAt
            // film t = 0: the present on LEFT now, and every later one stamped, from one hold of the model's lock
            var folds0 = LongArray(0)
            val t0 = synchronized(sim) {
                val now = clock()
                folds0 = longArrayOf(sim.left.motion.foldsSinceBoot, sim.right.motion.foldsSinceBoot)
                if (film != null) recorder = Recorder(sim, now, sim.snapshot(Arm.LEFT), sheet.endMs, film, work.resolve("ffmpeg-film.txt"), t).also { sim.attachListener(it) }
                engine.from = now
                engine.until = now + sheet.endMs
                now
            }
            t.t0Ms = t0
            recorder?.thread?.start()
            val readBacks = ArrayList<Pair<FilmSheet.Cue, java.util.concurrent.CompletableFuture<wm.damage.core.shell.ShellSettings>>>()
            for (cue in sheet.cues) {
                sleepUntil(t0 + cue.atMs)
                when (val act = cue.act) {
                    is FilmSheet.Gesture -> t.fired += cue to (transport.ringFire(act.eventId, act.stock) - t0)
                    is FilmSheet.SetKeys -> {
                        val at = clock()
                        shell.updateSettings { FilmSheet.apply(it, act.kv) }
                        val f = java.util.concurrent.CompletableFuture<wm.damage.core.shell.ShellSettings>()
                        shell.services.runOnShell { f.complete(shell.settings) }     // after the update, on the loop
                        readBacks += cue to f
                        t.fired += cue to (at - t0)
                    }
                    is FilmSheet.Label, FilmSheet.End -> {}
                }
            }
            sleepUntil(t0 + sheet.endMs)
            t.dropped = synchronized(sim) { sim.left.motion.foldsSinceBoot - folds0[0] + sim.right.motion.foldsSinceBoot - folds0[1] }
            recorder?.let { r -> r.thread.join(); sim.detachListener(r); r.finish()?.let { t.failures += it } }
            for ((cue, f) in readBacks) {
                val s = try { f.get(10, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) { null }
                val miss = if (s == null) "the shell's loop did not answer" else FilmSheet.mismatch(s, (cue.act as FilmSheet.SetKeys).kv)
                if (miss != null) t.failures += "line ${cue.line} ('${cue.source}'): $miss"
            }
            opens.failure()?.let { t.failures += it }
        } finally {
            engine.running = false
            engine.thread.join()
            recorder?.let { r -> if (r.thread.isAlive) { r.stop = true; r.thread.join() } }
            world.close()
        }
        t.misses = notchMisses(t.fired, t.plays.map { it.atMs })       // the engine has stopped: its plays are all noted
        t
    }

    /** Setup is done when one evaluation reads: the shell at rest, no cache work in flight, RIGHT's table holding Main's
     *  scroll entries (ids 4 and 5 in field 39), stage 5's EFFECTS in force, and no flush for a second (§1.3). The bound
     *  is the harness's backstop (Snapshot's `waitFor`), never a policy. */
    private suspend fun ready(w: SceneWorld, sim: GlassFirmwareSim, transport: SimTransport, t: Take): Boolean {
        val start = clock()
        var count = -1L
        var changed = start
        while (clock() - start < 120_000) {
            val now = clock()
            val c = w.shell.flushesSubmitted
            if (c != count) { count = c; changed = now }
            val bound = (synchronized(sim) { sim.bindForTest(Arm.RIGHT).field39() } and 0x30) == 0x30
            if (w.shell.isQuiescent() && !w.shell.cacheWorkInFlight && bound && transport.state.value.effects && now - changed >= 1000) return true
            delay(25)
        }
        t.failures += "take ${t.n}: the shell never became ready in 120 s (bound ${synchronized(sim) { sim.bindForTest(Arm.RIGHT).field39() }}, " +
            "effects ${transport.state.value.effects}; ${w.shell.quiescenceReport()})"
        return false
    }

    private fun sleepUntil(at: Long) {
        while (true) {
            val w = at - clock()
            if (w <= 0) return
            if (w > 2) Thread.sleep(w - 1) else Thread.onSpinWait()
        }
    }

    /**
     * The glasses' engine thread (`MotionSim`'s one thread, which the model leaves to its caller): every millisecond, in
     * ONE hold of the model's lock with the clock read inside it, each lens plans and a step due is drawn. A step's
     * lateness is the wake's tick minus its due tick from the previous poll's plan; a step the previous plan did not
     * know (a program opened since) is charged the whole gap since that poll. From [from] to [until] (film t = 0 to
     * `end`, as the dropped steps are counted) it counts lateness and notes the plays that open on LEFT.
     */
    private class Engine(val sim: GlassFirmwareSim, val t: Take) {
        @Volatile var running = true
        @Volatile var from = Long.MAX_VALUE
        @Volatile var until = Long.MAX_VALUE
        private val due = LongArray(2) { -1 }
        private val polled = LongArray(2)
        private val seen = arrayOfNulls<MotionSim.Instance>(MotionSim.SLOTS)
        private val seenT0 = LongArray(MotionSim.SLOTS)
        private val open = arrayOfNulls<Play>(MotionSim.SLOTS)
        val thread = Thread({ loop() }, "film-engine").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }

        private fun loop() {
            synchronized(sim) { val tick = ticks(clock()); polled.fill(tick) }
            while (running) {
                synchronized(sim) {
                    val now = clock()
                    val tick = ticks(now)
                    val measured = now in from..until
                    for (arm in Arm.entries) {
                        val i = arm.ordinal
                        var guard = 0
                        while (sim.conformancePlan(arm, now) == MotionSim.PLAN_ACT && guard++ < 4) {
                            if (measured) {
                                val d = due[i]
                                t.late[i].add((if (d in 0..tick) tick - d else tick - polled[i]) / 1.024)
                            }
                            due[i] = tick
                            val w0 = System.nanoTime()
                            sim.conformanceWake(arm, now)
                            if (measured) t.wakeUs[i].add((System.nanoTime() - w0) / 1000)
                        }
                        val w = sim.conformancePlan(arm, now)
                        due[i] = when (w) { MotionSim.PLAN_FOREVER -> -1; MotionSim.PLAN_ACT -> tick; else -> tick + w }
                        polled[i] = tick
                    }
                    if (measured) plays(now)
                }
                Thread.sleep(1)
            }
        }

        private fun plays(now: Long) {
            val slots = sim.left.motion.slots
            for (s in slots.indices) {
                val inst = slots[s]
                if (inst !== seen[s] || (inst != null && inst.t0 != seenT0[s])) {
                    seen[s] = inst
                    open[s] = inst?.let { Play(now - from, s, it.period, it.T).also { p -> t.plays += p } }
                    seenT0[s] = inst?.t0 ?: 0
                }
                val p = open[s]
                if (inst != null && p != null) { p.drawn = inst.drawn; p.folded = inst.folded }
            }
        }

        /** The model's live tick (`GlassFirmwareSim`: 1.024 ticks a millisecond). */
        private fun ticks(ms: Long): Long = ms * 1024 / 1000
    }

    /**
     * The stamped presents and the constant-rate writer. A present on LEFT is copied with its stamp under the model's
     * lock (queue order is stamp order); the writer takes frame k at t0 + k/60 s once the clock has passed it and the
     * lock has been held once since (a present inside it has been queued), and pipes it, tinted, into ffmpeg.
     */
    private class Recorder(val sim: GlassFirmwareSim, val t0: Long, first: ByteArray, endMs: Long, val film: Path, val log: Path,
                           val t: Take) : GlassFirmwareSim.SimDiag {
        private val queue = java.util.concurrent.LinkedBlockingQueue<Pair<Long, ByteArray>>()
        private var current = first
        private val frames = Math.round(endMs * FPS / 1000.0).toInt()
        @Volatile var stop = false
        @Volatile private var proc: Process? = null
        @Volatile private var error: String? = null
        val thread = Thread({ write() }, "film-writer").apply { isDaemon = true }

        override fun event(kind: String, detail: String) {}
        override fun notify(arm: Arm, packet: ByteArray) {}
        override fun panelChanged(arm: Arm) {
            if (arm != Arm.LEFT) return
            synchronized(sim) {
                queue.add(clock() to sim.snapshot(Arm.LEFT))
                t.presents++
                if (queue.size > t.highWater) t.highWater = queue.size
            }
        }

        private fun write() {
            val p = try {
                ProcessBuilder("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24",
                    "-s", "${Geometry.PANEL_W}x${Geometry.PANEL_H}", "-r", "$FPS", "-i", "-", "-c:v", "ffv1", "-level", "3",
                    film.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start()
            } catch (e: Exception) { error = "ffmpeg did not start: $e"; return }
            proc = p
            val rgb = ByteArray(Geometry.PANEL_W * Geometry.PANEL_H * 3)
            var tinted: ByteArray? = null
            try {
                p.outputStream.buffered(1 shl 20).use { os ->
                    for (k in 0 until frames) {
                        if (stop) { error = "the take ended before frame $k of $frames"; return }
                        val tk = t0 + k * 1000.0 / FPS
                        while (clock() <= tk) Thread.sleep(1)
                        synchronized(sim) {}                     // a present inside the lock now has been queued
                        while (true) { val h = queue.peek() ?: break; if (h.first > tk) break; current = queue.poll().second; tinted = null }
                        if (tinted == null) { tint(current, rgb); tinted = current }
                        os.write(rgb)
                        t.frames++
                    }
                }
            } catch (e: java.io.IOException) { error = "ffmpeg stopped taking frames at ${t.frames}: $e (its log: $log)" }
        }

        /** Null when ffmpeg wrote the film; else what went wrong. */
        fun finish(): String? {
            val p = proc ?: return error ?: "ffmpeg did not start"
            val rc = p.waitFor()
            return error ?: if (rc != 0) "ffmpeg ended with $rc writing $film (its log: $log)" else null
        }

        private fun tint(panel: ByteArray, rgb: ByteArray) {
            val stride = (Geometry.PANEL_W + 1) / 2
            var o = 0
            for (y in 0 until Geometry.PANEL_H) for (x in 0 until Geometry.PANEL_W) {
                val b = panel[y * stride + (x shr 1)].toInt() and 0xFF
                val n = if (x and 1 == 0) b shr 4 else b and 0x0F
                rgb[o++] = TINT[n * 3]; rgb[o++] = TINT[n * 3 + 1]; rgb[o++] = TINT[n * 3 + 2]
            }
        }
    }

    /** `OUT/final.mp4` (§1.6): the film 2× nearest-neighbour at (320, 120) on 1920×1080, each label in the 120 px band
     *  above it in the lens's level-15 green, the song from 0 — or, with no song, ffmpeg's own tone for 30 ms at each cue.
     *  Null when it was written; else why not. */
    private fun join(sheet: FilmSheet.Sheet, out: Path, work: Path, song: Path?): String? {
        val endS = sheet.endMs / 1000.0
        val labels = ArrayList<Triple<String, Double, Double>>()
        var open: Pair<String, Double>? = null
        for (c in sheet.cues) {
            val act = c.act
            if (act !is FilmSheet.Label && act != FilmSheet.End) continue
            open?.let { (txt, a) -> if (c.atMs / 1000.0 > a) labels += Triple(txt, a, c.atMs / 1000.0) }
            open = (act as? FilmSheet.Label)?.text?.let { it to c.atMs / 1000.0 }
        }
        val dir = Files.createDirectories(work.resolve("labels"))
        val green = "0x%02X%02X%02X".format(TINT[45].toInt() and 0xFF, TINT[46].toInt() and 0xFF, TINT[47].toInt() and 0xFF)
        val v = StringBuilder("[0:v]scale=${Geometry.PANEL_W * 2}:${Geometry.PANEL_H * 2}:flags=neighbor,pad=1920:1080:320:120:color=black")
        for ((i, l) in labels.withIndex()) {
            val f = dir.resolve("label-$i.txt")
            Files.writeString(f, l.first)
            v.append(",drawtext=fontfile=${q(FONT)}:textfile=${q(f.toString())}:fontcolor=$green:fontsize=56" +
                ":x=(w-text_w)/2:y=(120-text_h)/2:enable='gte(t,${l.second})*lt(t,${l.third})'")
        }
        v.append("[v];")
        val clicks = sheet.cues.filter { it.act !is FilmSheet.Label && it.act != FilmSheet.End }.map { it.atMs / 1000.0 }.distinct()
        val a = if (song != null) "[1:a]anull[a]"
        else if (clicks.isEmpty()) "[1:a]volume=volume=0[a]"
        else "[1:a]volume=volume=0:enable='not(${clicks.joinToString("+") { "between(t,$it,${it + 0.03})" }})'[a]"
        val filter = work.resolve("join-filter.txt")
        Files.writeString(filter, v.toString() + a)
        val audio = if (song != null) listOf("-i", song.toString()) else listOf("-f", "lavfi", "-i", "sine=frequency=1000:sample_rate=48000")
        val cmd = listOf("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-i", out.resolve("film.mkv").toString()) + audio +
            listOf("-/filter_complex", filter.toString(), "-map", "[v]", "-map", "[a]", "-t", "$endS", "-r", "$FPS",
                "-c:v", "libx264", "-crf", "14", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "192k", out.resolve("final.mp4").toString())
        val rc = exec(cmd, work.resolve("ffmpeg-join.txt"))
        return if (rc == 0) null else "the join ended with $rc (its log: ${work.resolve("ffmpeg-join.txt")}; the filter: $filter)"
    }

    /** A filter option value quoted for ffmpeg's filter graph (a path holds no quote here; `:` and `\` escaped). */
    private fun q(s: String): String = "'" + s.replace("\\", "\\\\").replace(":", "\\:") + "'"

    private fun exec(cmd: List<String>, log: Path?): Int = try {
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        if (log != null) pb.redirectOutput(log.toFile()) else pb.redirectOutput(ProcessBuilder.Redirect.DISCARD)
        pb.start().waitFor()
    } catch (e: java.io.IOException) { -1 }

    private fun summary(t: Take): String {
        val l = t.late.flatMap { it }.sorted()
        fun pct(p: Double) = if (l.isEmpty()) 0.0 else l[minOf(l.size - 1, (p * l.size).toInt())]
        val w = t.wakeUs.flatMap { it }.sorted()
        return "ready in ${t.readyMs} ms; ${l.size} steps, lateness p50 ${"%.1f".format(pct(0.5))} p99 ${"%.1f".format(pct(0.99))} " +
            "max ${"%.1f".format(l.lastOrNull() ?: 0.0)} ms, ${t.lateOver()} over $LATE_NOTE_MS ms, ${l.count { it > LATE_LIMIT_MS }} over one frame " +
            "(${"%.1f".format(LATE_LIMIT_MS)} ms), ${t.dropped} dropped; a step's cost on this PC p50 " +
            "${"%.2f".format((w.getOrNull(w.size / 2) ?: 0L) / 1000.0)} max ${"%.2f".format((w.lastOrNull() ?: 0L) / 1000.0)} ms; " +
            "${t.plays.size} plays; ${t.notches()} notches, " +
            (if (t.misses.isEmpty()) "each opened a play; " else "${t.misses.size} opened no play within $NOTCH_PLAY_MS ms (${lines(t.misses)}); ") +
            "${t.presents} presents, queue high-water ${t.highWater}, ${t.frames} frames" + (if (t.failures.isEmpty()) "" else "; ${t.failures.size} failure(s)")
    }

    /** `OUT/times.txt` (§1.4): every source of time in the film, each said measured, modeled or exact. */
    private fun writeTimes(path: Path, a: Args, sheet: FilmSheet.Sheet, warm: Take, rec: Take, journal: Path) {
        val o = StringBuilder()
        fun line(s: String = "") { o.append(s).append('\n') }
        line("the recorded take ${if (rule(rec).isEmpty()) "holds" else "FAILS"} (measured on this PC; the rule: none dropped, none later than one frame, " +
            "every notch opens a play): late steps ${rec.lateOver()} later than $LATE_NOTE_MS ms, the worst ${"%.1f".format(rec.worst())} ms " +
            "(one frame ${"%.1f".format(LATE_LIMIT_MS)} ms); ${rec.dropped} dropped; ${rec.notches()} up/down cues, " +
            (if (rec.misses.isEmpty()) "each opened a play within $NOTCH_PLAY_MS ms" else "${rec.misses.size} opened no play within $NOTCH_PLAY_MS ms: ${lines(rec.misses)}"))
        line("# FILM F1 — ${a.sheet} — written ${java.time.LocalDateTime.now().withNano(0)}")
        line("# Film time is song time (F1 joins no logo: L = 0). 'measured' below is this PC's run of the simulator in real time;")
        line("# 'modeled' is from a fit; nothing here was measured on his glasses unless it says so.")
        line()
        line("link (modeled): Timing(ackMs ${TIMING.ackMs}, bytesPerSec ${TIMING.bytesPerSec.toInt()}, downMs ${TIMING.downMs}, upMs ${TIMING.upMs}) — the fit")
        line("  60 ms + 50 ms/KB through the four Phase 2 medians measured on his glasses (REMINDER.md); the fit and the 30/30 split are modeled")
        line("model: contract 2, features 0x%x, stored ladder record stage $STAGE, $SESSION_KIB KiB; height ${sheet.height ?: "the default"}, cachedText on".format(FEATURES))
        line("steps (modeled): each program's period is the one the shell sent (ListStaging.timingOf: the fit's step time x margin,")
        line("  16..128 ticks); the model draws every step at its due tick. Field 9 of notify 114 on his glasses is the measured period.")
        line()
        line("beats used (an analysis of the audio, neither measured nor modeled timing; 1-based):")
        if (sheet.beatsUsed.isEmpty()) line("  none") else for ((b, s) in sheet.beatsUsed) line("  $b = ${"%.3f".format(s)} s")
        line()
        line("labels (exact, from the sheet; drawn in the band above the picture):")
        for (c in sheet.cues) (c.act as? FilmSheet.Label)?.let { line("  %-9s %s".format("%.3f".format(c.atMs / 1000.0), it.text ?: "(none)")) }
        line()
        line("cues (sheet time exact; fired = the hook's time on the run's clock, measured; flushes from that cue to the next, bytes")
        line("  sent, and the first flush's submit-to-ack time on this run's link — modeled):")
        line("  %-9s %-9s %-7s %-34s %8s %8s %10s %12s".format("sheet s", "fired s", "late ms", "cue", "flushes", "bytes", "1st bytes", "1st ms(mod)"))
        val flushes = journalFlushes(journal)
        for ((i, f) in rec.fired.withIndex()) {
            val (cue, firedMs) = f
            val from = firedMs
            val source = cue.source.replace(Regex("""\s+"""), " ")
            val to = rec.fired.getOrNull(i + 1)?.second ?: Long.MAX_VALUE
            val mine = flushes.filter { it.atMs - rec.t0Ms in from until to }
            val first = mine.firstOrNull()
            line("  %-9s %-9s %-7s %-34s %8d %8d %10s %12s".format("%.3f".format(cue.atMs / 1000.0), "%.3f".format(firedMs / 1000.0),
                "${firedMs - cue.atMs}", (source + if (cue.rep > 1) " (#${cue.rep})" else "").take(34), mine.size, mine.sumOf { it.bytes },
                first?.bytes?.toString() ?: "-", first?.ackMs?.toString() ?: "-"))
        }
        line()
        line("plays on LEFT (P and T as sent: modeled; drawn/folded as this run's model drew them; 'glass P' is his journal's field 9,")
        line("  for the lead to fill — a period on glass above the one sent is a finding for the fit, never copied into the film):")
        line("  %-9s %4s %5s %8s %4s %10s %6s %6s %8s".format("film s", "slot", "P", "P ms", "T", "length ms", "drawn", "folded", "glass P"))
        for (p in rec.plays) line("  %-9s %4d %5d %8.1f %4d %10.1f %6d %6d %8s".format("%.3f".format(p.atMs / 1000.0), p.slot, p.period,
            p.period / 1.024, p.steps, p.period * p.steps / 1.024, p.drawn, p.folded, "____"))
        line()
        for (t in listOf(warm, rec)) {
            line("take ${t.n} (${if (t.n == 1) "warm-up, not written" else "recorded"}), measured on this PC: ${summary(t)}")
            for (arm in Arm.entries) {
                val l = t.late[arm.ordinal].sorted()
                if (l.isNotEmpty()) line("  $arm: ${l.size} steps, lateness p50 %.1f p99 %.1f max %.1f ms".format(l[l.size / 2], l[minOf(l.size - 1, (l.size * 0.99).toInt())], l.last()))
            }
            for (f in t.failures) line("  FAILURE: $f")
        }
        line()
        line("not in the film (F1): the panel's refresh (2.8–4.4 ms, measured on Phase 2) is left out; the shell's own work is the")
        line("  PC's JVM, not the phone's (F2 compares the journals); a ring's coalescing is not modeled.")
        Files.writeString(path, o.toString())
    }

    /** The journal's flushes: submit time, bytes, and the time from the submit to the completion (null until done). */
    private class Flush(val atMs: Long, val bytes: Long, val ackMs: Long?)

    private fun journalFlushes(journal: Path): List<Flush> {
        if (!Files.isRegularFile(journal)) return emptyList()
        val lines = Files.readAllLines(journal)
        fun num(l: String, k: String) = Regex("\"$k\":(-?\\d+)").find(l)?.groupValues?.get(1)?.toLong()
        val done = lines.filter { "\"ev\":\"done\"" in it }.associateBy { num(it, "id") }
        return lines.filter { "\"ev\":\"submit\"" in it }.map { l ->
            val at = num(l, "t") ?: 0L
            Flush(at, Regex("\"bytes\":(\\d+)").findAll(l).sumOf { it.groupValues[1].toLong() }, done[num(l, "id")]?.let { d -> num(d, "t")?.let { it - at } })
        }
    }
}
