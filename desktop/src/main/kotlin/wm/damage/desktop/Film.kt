package wm.damage.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import wm.damage.core.app.StoredRow
import wm.damage.core.geom.Geometry
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.shell.SettingsCore
import wm.damage.core.sim.MotionSim
import wm.damage.core.transport.Arm
import wm.damage.core.transport.LadderRecord
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.effects
import wm.damage.core.windows.music.TrackMeta
import wm.damage.core.windows.music.VizData

/** The film's song in the scripted Music scene — its one [track] (the file's length and tags), its visualizer
 *  data and its lyrics (an `.lrc`'s text), and the player's clock: the place stands until film t = 0 ([t0Ms]) and runs
 *  with the run's clock from there, so Music and the cues read one clock. */
class FilmSong(val track: TrackMeta, val viz: VizData?, val lrc: String?) {
    /** Film t = 0 on the run's clock; 0 before it. */
    @Volatile var t0Ms = 0L
    fun now(): Long = Snapshot.FEED_T0 + (if (t0Ms == 0L) 0 else System.currentTimeMillis() - t0Ms)
}

/**
 * `desktop --film SHEET OUT` runs the real shell on the simulator in real
 * time from a cue sheet ([FilmSheet]) and writes what LEFT's lens shows: `OUT/film.mkv` (640×480, 60 fps, FFV1,
 * lossless), `OUT/final.mp4` (1920×1080, the film at 2× with each label in the band above it, the song — or, without
 * one, a click on each cue), and `OUT/times.txt` (every source of time in the film, measured or modeled). Its parts: a logo clip
 * ahead of the film (film t = 0 is song time L, its length), clips from outside over it (`cut`), the song as Music's one
 * track with its visualizer data and lyrics ([FilmSong]). Scratch under `OUT/work/`, where each take's scene gets its own
 * copy of `books=` ([takeBooks]); nothing under `~/.damage` is read, no port is bound, no window opens, nothing is started
 * on the PC. The recorded take's journal is `OUT/work/recorded/journal.jsonl` (`tools/journal_report.py --compare`).
 *
 * The run: the sheet is read whole first; then a warm-up take — two where the sheet has an `@`, whose lags are the
 * second's: the first act of each kind runs cold in the first — and the recorded take; a warm-up that shows the sheet
 * cannot hold ([warmFailures]) ends the run there. Each take is on a fresh [SceneWorld] (the
 * snapshot judge's PC arrangement) over a fresh model at stage 5 with a 256 KiB session, from a stored ladder record.
 * A thread of the film's own is the glasses' engine: it polls each lens every millisecond and reads its clock inside
 * the model's lock. Ring cues go through the input hook on both lenses, then the ring's stock message
 * ([SimTransport.ringFire]). Every present on LEFT is copied with its stamp (the clock read inside the lock), and a
 * writer turns the stamps into a constant 60 fps stream: frame k is the last present stamped at or before k/60 s — a
 * writer or an encoder that falls behind changes no frame. A recorded take fails, and the exit says so (1), on a step
 * dropped, one later than one output frame ([LATE_LIMIT_MS]), an up or down cue that opened no play on LEFT's model
 * within [NOTCH_PLAY_MS], or one whose play stopped short ([cutShort]): [rule]. The verdict — on every failure the run
 * has, the rule's or not — opens `times.txt` ([firstLine]).
 */
internal object Film {
    const val FPS = 60
    /** A step later than this (a quarter frame) is a late step: counted, with the worst, on `times.txt`'s first line. */
    const val LATE_NOTE_MS = 4.0
    /** A step later than this (one output frame) fails the take: it can show a frame late. */
    const val LATE_LIMIT_MS = 1000.0 / FPS
    /** An up or down cue opens a play on LEFT's model within this of its fired time — the ring's hook opens it inside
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

    data class Args(val sheet: Path, val out: Path, val song: Path?, val beats: Path?, val books: Path?,
                    val lyrics: Path? = null, val logo: Path? = null, val cuts: Path? = null)
    /** The logo clip and its length in whole output frames. */
    private class Logo(val file: Path, val frames: Int) { val ms: Long get() = Math.round(frames * 1000.0 / FPS) }
    /** What a take runs on. */
    private class Job(val sheet: FilmSheet.Sheet, val work: Path, val books: Path?, val song: () -> FilmSong?)

    /** One play the engine saw open on LEFT (an instance's slot, or a restart of it), with its steps so far. */
    class Play(val atMs: Long, val slot: Int, val period: Int, val steps: Int) {
        var drawn = 0
        var folded = 0
        val endMs: Long get() = atMs + Math.round(period * steps / 1.024)
    }

    /** One take's figures; [recorded]: the one that is filmed, not a warm-up. */
    class Take(val n: Int, val recorded: Boolean = false) {
        val late = Array(2) { ArrayList<Double>() }
        /** Each wake's cost on this PC (µs): the model's step — its draw and present, and the recorder's copy — per lens. */
        val wakeUs = Array(2) { ArrayList<Long>() }
        val plays = ArrayList<Play>()
        val fired = ArrayList<Pair<FilmSheet.Cue, Long>>()     // each acting cue and its time on the film's clock
        /** The up and down cues fired with Main in front: the notch rule ([notchMisses]) is theirs (a menu's or a window's notch may be the
         *  shell's own to draw); [otherNotches] counts the rest. */
        val mainNotches = ArrayList<Pair<FilmSheet.Cue, Long>>()
        var otherNotches = 0
        /** Each present on LEFT whose picture differs from the one before it (film ms). */
        val changes = ArrayList<Long>()
        /** The up and down cues that opened no play on LEFT within [NOTCH_PLAY_MS] ([notchMisses]), once the take ended. */
        var misses: List<FilmSheet.Cue> = emptyList()
        /** The up and down cues on Main whose play stopped short ([cutShort]), once the take ended. */
        var short: List<Short> = emptyList()
        /** The recorder wrote the whole film. */
        var filmed = false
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
        fun notches(): Int = mainNotches.size
        /** When the [i]th fired cue's picture came, before the next one fired: for an input that is not a notch the first play
         *  opened after it in a transition's slot (2, 3) — a scroll play or a visualizer still running changes the panel
         *  ahead of it — else, and for a notch, the first panel change; null when there is none. */
        fun landed(i: Int): Long? {
            val (cue, at) = fired[i]
            val until = fired.getOrNull(i + 1)?.second ?: Long.MAX_VALUE
            return (if (isNotch(cue)) null else firstChange(plays.filter { it.slot == 2 || it.slot == 3 }.map { it.atMs }, at, until))
                ?: firstChange(changes, at, until)
        }
    }

    /** The recorded take's rule: no step dropped, and none later than one output frame. */
    fun lateFailure(lateMs: List<Double>, dropped: Long): String? {
        val over = lateMs.count { it > LATE_LIMIT_MS }
        val why = listOfNotNull(
            if (dropped > 0) "$dropped step(s) dropped" else null,
            if (over > 0) "$over step(s) later than one frame (%.1f ms; the worst %.1f ms)".format(LATE_LIMIT_MS, lateMs.max()) else null)
        return if (why.isEmpty()) null else "the recorded take has ${why.joinToString(" and ")}"
    }

    private fun isNotch(c: FilmSheet.Cue): Boolean = (c.act as? FilmSheet.Gesture)?.word.let { it == "up" || it == "down" }

    /** The up and down cues of [fired] (each with its fired time on the film's clock) that opened no play on LEFT
     *  within [NOTCH_PLAY_MS]; [playsAt] is each play's film ms as the engine noted it. Such a notch the shell drew as a
     *  plain shift (an effect re-staging after a `set`), and the take held with no word of it. */
    fun notchMisses(fired: List<Pair<FilmSheet.Cue, Long>>, playsAt: List<Long>): List<FilmSheet.Cue> =
        fired.filter { (c, at) -> isNotch(c) && playsAt.none { it in at..at + NOTCH_PLAY_MS } }.map { it.first }

    /** A notch's [play] on Main that stopped short; [by] the sheet's own tap, double or hold inside it, whose answer closes it
     *  (`open` at its default step under a 19-step effect: the Select comes 250 ms after the last notch). */
    class Short(val cue: FilmSheet.Cue, val play: Play, val by: FilmSheet.Cue?) {
        override fun toString() = "${line(cue)} (${play.drawn + play.folded} of ${play.steps} steps" + (by?.let { ", by ${line(it)}" } ?: "") + ")"
    }

    /** The [notches] on Main whose play stopped short — a step neither drawn nor folded when it left its slot — with no
     *  later notch inside it and not under the film's end [endMs]; [fired] is every cue of the take. */
    fun cutShort(notches: List<Pair<FilmSheet.Cue, Long>>, fired: List<Pair<FilmSheet.Cue, Long>>, plays: List<Play>, endMs: Long): List<Short> =
        notches.mapNotNull { (c, at) ->
            val p = plays.firstOrNull { it.atMs in at..at + NOTCH_PLAY_MS } ?: return@mapNotNull null
            val inside = fired.filter { it.second > at && it.second <= p.endMs }.map { it.first }
            if (p.drawn + p.folded >= p.steps || p.endMs > endMs || inside.any { isNotch(it) }) null
            else Short(c, p, inside.firstOrNull { it.act is FilmSheet.Gesture || it.act is FilmSheet.Open })
        }

    fun firstChange(changes: List<Long>, after: Long, until: Long): Long? = changes.firstOrNull { it > after && it <= until }

    /** `@`'s lags: for each cue that has one, from its input to its picture ([Take.landed]) in the warm-up take [t] (ms), by
     *  line and repeat; a cue with no change before the next input is not in it. */
    fun lags(t: Take): Map<Pair<Int, Int>, Long> = t.fired.withIndex().filter { it.value.first.land }
        .mapNotNull { (i, f) -> t.landed(i)?.let { (f.first.line to f.first.rep) to it - f.second } }.toMap()

    /** A cue by its sheet line, a repeat's number after it. */
    private fun line(c: FilmSheet.Cue): String = "line ${c.line}" + if (c.rep > 1) " #${c.rep}" else if (c.rep < 0) " notch ${c.rep}" else ""
    fun lines(cues: List<FilmSheet.Cue>): String = cues.joinToString(", ") { line(it) }

    /** The `@` cues of [t] whose picture came over one output frame off the sheet's time, or not at all: said, no failure
     *  (the clip is judged by eye). */
    fun offTime(t: Take): List<String> = t.fired.withIndex().filter { it.value.first.land }.mapNotNull { (i, f) ->
        val off = t.landed(i)?.let { it - f.first.atMs } ?: return@mapNotNull "${line(f.first)} (no change)"
        if (kotlin.math.abs(off) > LATE_LIMIT_MS) "${line(f.first)} (%+d ms)".format(off) else null
    }

    /** What a warm-up take already shows of the recorded one: its own failures (a refused `set`, an `open` that reached
     *  another window), and an `@` cue with no picture of its own before the next input. */
    fun warmFailures(t: Take): List<String> {
        val lags = lags(t)
        val blind = t.fired.map { it.first }.filter { it.land && (it.line to it.rep) !in lags }
        return (t.failures + listOfNotNull(if (blind.isEmpty()) null else "`@`: no panel change after ${lines(blind)} before the next input"))
            .map { "warm-up take ${t.n}: $it" }
    }

    /** The notch part of the rule: every notch opened a play. */
    fun notchFailure(misses: List<FilmSheet.Cue>, notches: Int): String? = if (misses.isEmpty()) null else
        "${misses.size} of $notches up/down cue(s) opened no play on the glasses' model within $NOTCH_PLAY_MS ms: ${lines(misses)}"

    /** The short-play part: no play on Main stopped short, but by the sheet's own next input ([firstLine] names those). */
    fun shortFailure(short: List<Short>): String? = short.filter { it.by == null }.let { s ->
        if (s.isEmpty()) null else "${s.size} play(s) on Main stopped short: ${s.joinToString(", ")}"
    }

    /** The recorded take's whole rule: empty when it holds. */
    fun rule(t: Take): List<String> = listOfNotNull(lateFailure(t.late.flatMap { it }, t.dropped), notchFailure(t.misses, t.notches()), shortFailure(t.short))

    fun run(a: Args): Int {
        val beats = try { readBeats(a.beats) } catch (e: Exception) { println("film: the beat list ${a.beats} cannot be read: $e"); return 1 }
        for (tool in listOf("ffmpeg", "ffprobe")) if (exec(listOf(tool, "-hide_banner", "-version"), null) != 0) { println("film: $tool is not runnable — nothing run"); return 1 }
        if (!Files.isRegularFile(Path.of(FONT))) { println("film: the label face $FONT is missing — nothing run"); return 1 }
        for (f in listOfNotNull(a.song, a.lyrics, a.logo)) if (!Files.isRegularFile(f)) { println("film: $f is not a file — nothing run"); return 1 }
        if (a.lyrics != null && a.song == null) { println("film: lyrics= needs song= — nothing run"); return 1 }
        val logo = a.logo?.let { f -> Logo(f, Math.round((clipS(f) ?: run { println("film: the logo $f has no length — nothing run"); return 1 }) * FPS).toInt()) }
        val sheet = try { FilmSheet.parse(Files.readString(a.sheet), beats, logo?.ms ?: 0) } catch (e: FilmSheet.SheetError) {
            println("film: ${a.sheet}: ${e.message} — nothing run"); return 1
        }
        val clips = LinkedHashMap<FilmSheet.Cue, Path>()
        for (c in sheet.cues) {
            val cut = c.act as? FilmSheet.Cut ?: continue
            val f = (a.cuts ?: a.sheet.toAbsolutePath().parent).resolve(cut.file)
            cutFailure(f, cut.lenMs)?.let { println("film: ${a.sheet}: line ${c.line} ('${c.source}'): $it — nothing run"); return 1 }
            clips[c] = f
        }
        val song = try { a.song?.let { songOf(it, a.beats, a.lyrics) } } catch (e: Exception) { println("film: the song ${a.song}: ${e.message} — nothing run"); return 1 }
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
        for (f in OUTPUTS) Files.deleteIfExists(out.resolve(f))
        work.resolve(RECORDED).toFile().deleteRecursively()
        val warmUps = if (sheet.cues.any { it.land }) 2 else 1
        println("film: ${sheet.cues.size} cues, ${FilmSheet.fmt(sheet.endMs / 1000.0)} s from song time ${sheet.songS(0)} s; $warmUps warm-up take(s), then the recorded take")
        val job = Job(sheet, work, a.books) { song?.let { FilmSong(it.track, it.viz, it.lrc) } }
        val takes = ArrayList<Take>()
        val failures = ArrayList<String>()
        while (takes.size < warmUps && failures.isEmpty()) {
            val warm = take(Take(takes.size + 1), job, null, emptyMap()).also { takes += it }
            println("film: warm-up take ${warm.n}: ${summary(warm)}")
            failures += warmFailures(warm)
        }
        val lags = lags(takes.last())
        if (failures.isEmpty()) {
            val rec = take(Take(takes.size + 1, recorded = true), job, out.resolve("film.mkv"), lags).also { takes += it }
            println("film: recorded take: ${summary(rec)}")
            failures += rec.failures + rule(rec)
            // a film cut off by its encoder is not joined: with the song to `end` it would look whole
            if (rec.filmed) join(sheet, out, work, a.song, logo, clips)?.let { failures += it; Files.deleteIfExists(out.resolve("final.mp4")) }
        }
        writeTimes(out.resolve("times.txt"), a, sheet, takes, lags, failures, work)
        println("film: wrote " + OUTPUTS.map { out.resolve(it) }.filter { Files.exists(it) }.joinToString(", "))
        if (failures.isEmpty()) { println("film: HOLDS"); return 0 }
        println("film: ${failures.size} FAILURE(S)" + (if (takes.last().recorded) ":" else ", stopped after warm-up take ${takes.size} of $warmUps, nothing recorded:"))
        for (f in failures) println("  - $f")
        return 1
    }

    private val OUTPUTS = listOf("film.mkv", "final.mp4", "times.txt")
    /** The recorded take's scratch under `OUT/work`; a warm-up's is `take<n>`. */
    private const val RECORDED = "recorded"
    private fun dirOf(work: Path, t: Take): Path = work.resolve(if (t.recorded) RECORDED else "take${t.n}")

    /** What ffprobe says of [f]: `duration` and the tags `title`, `artist`, `album`, each where the file has it. */
    private fun probe(f: Path): Map<String, String> {
        val p = ProcessBuilder("ffprobe", "-v", "error", "-show_entries", "format=duration:format_tags=title,artist,album:stream_tags=title,artist,album",
            "-of", "default=noprint_wrappers=1", f.toString()).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val said = String(p.inputStream.readAllBytes())
        p.waitFor()
        return said.lines().filter { '=' in it }.reversed().associate { it.substringBefore('=').removePrefix("TAG:").lowercase() to it.substringAfter('=') }
    }

    /** A clip's length in seconds; null when ffprobe gives none (not a clip, or a still). */
    fun clipS(f: Path): Double? = probe(f)["duration"]?.toDoubleOrNull()?.takeIf { it > 0 }

    /** Why [lenMs] of the clip [f] cannot be cut in; null when it can. */
    fun cutFailure(f: Path, lenMs: Long): String? {
        if (!Files.isRegularFile(f)) return "$f is not a file"
        val s = clipS(f) ?: return "$f has no length"
        return if (lenMs > s * 1000) "$f is ${FilmSheet.fmt(s)} s long" else null
    }

    /** The song [f] as Music's one track: its length and tags as ffprobe reads them (the file's name for a missing title),
     *  its visualizer data where [beats] is viz.py's DVIZ, its lyrics from [lyrics], which must hold a timed line. */
    fun songOf(f: Path, beats: Path?, lyrics: Path?): FilmSong {
        val tags = probe(f)
        val s = tags["duration"]?.toDoubleOrNull() ?: throw IllegalArgumentException("ffprobe gives it no length")
        val blob = beats?.let { Files.readAllBytes(it) }?.takeIf { isDviz(it) }
        val lrc = lyrics?.let { Files.readString(it) }
        if (lrc != null && wm.damage.core.windows.music.LyricsSync.parse(lrc).isEmpty) throw IllegalArgumentException("$lyrics holds no timed line")
        return FilmSong(TrackMeta(1, tags["title"] ?: f.fileName.toString().substringBeforeLast('.'), tags["artist"] ?: "", tags["album"] ?: "",
            durMs = Math.round(s * 1000).toInt(), hasLyrics = lrc != null), blob?.let { VizData.decode(it) }, lrc)
    }

    private fun isDviz(b: ByteArray): Boolean = b.size >= 4 && String(b, 0, 4, Charsets.US_ASCII) == "DVIZ"

    /** The beat list: viz.py's DVIZ (its beat times, `VizData`), or plain text with one time in seconds a line. */
    fun readBeats(p: Path?): List<Double> {
        if (p == null) return emptyList()
        val b = Files.readAllBytes(p)
        if (isDviz(b)) return VizData.decode(b).beatsMs.map { it / 1000.0 }
        return String(b).lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.map {
            it.toDoubleOrNull() ?: throw IllegalArgumentException("'$it' is not a time in seconds")
        }
    }

    /** The books a take's scene sees — a copy of [src] (`books=`) in the take's own scratch [dir], made before the
     *  scene exists, or an empty folder without one. Files' Trash in a scene and the take's cleanup then reach only the
     *  copy; each take copies afresh, so the recorded take sees what the warm-up saw. Links are followed, so the copy
     *  holds plain files and folders only and no delete under [dir] reaches through one. */
    fun takeBooks(src: Path?, dir: Path): Path {
        val dest = Files.createDirectories(dir.resolve("books"))
        if (src == null) return dest
        Files.walk(src, java.nio.file.FileVisitOption.FOLLOW_LINKS).use { s ->
            s.forEach { p ->
                val d = dest.resolve(src.relativize(p).toString())
                if (Files.isDirectory(p)) Files.createDirectories(d) else Files.copy(p, d, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
            }
        }
        return dest
    }

    /** One `set`: each key of [kv] is one write of its own, and the next waits until the shell and its settings record both
     *  read it back — one change that moves two keys can put one of them back when the record's word of the first arrives
     *  before the second's. A `music.` key ([FilmSheet.musicRow]) is written through [music]'s own
     *  Settings row and read back from that row and from Music's record. Null when every key holds; else the first that
     *  does not. The bound is the harness's backstop, never a policy. */
    suspend fun setKeys(shell: wm.damage.core.shell.Shell, kv: List<Pair<String, JsonElement>>, music: Snapshot.MusicScene? = null): String? {
        fun shown(row: StoredRow) = music!!.win.appSettings().first { it.name == row.label }
        suspend fun held(keys: List<Pair<String, JsonElement>>): String? {
            val f = kotlinx.coroutines.CompletableDeferred<String?>()
            shell.services.runOnShell {                                         // after the write, on the loop
                f.complete(FilmSheet.mismatch(shell.settings, keys.filter { FilmSheet.musicRow(it.first) == null }) ?: keys.firstNotNullOfOrNull { (k, v) ->
                    FilmSheet.musicRow(k)?.let { r -> shown(r).current().takeIf { it != r.labelOf(v) } }?.let { "$k=$v reads back as $it" }
                })
            }
            kotlinx.coroutines.withTimeoutOrNull(10_000) { f.join(); true } ?: return "the shell's loop did not answer"
            return f.await()
        }
        for (one in kv) {
            val (key, v) = one
            val row = FilmSheet.musicRow(key)
            if (row != null) shell.services.runOnShell { shown(row).apply(row.labelOf(v)) }
            else shell.updateSettings { FilmSheet.apply(it, listOf(one)) }
            val start = clock()
            val rec = if (row == null) shell.settingsSource?.takeIf { SettingsCore.known(key) } else null
            fun recorded(): Boolean = when {
                row != null -> row.valueOf(music!!.record.state().itemNamed(row.id)?.takeIf { !it.gone }?.value) == v
                else -> rec == null || SettingsCore.valueIn(rec.state(), key) == v
            }
            while (!recorded()) {
                if (clock() - start >= 10_000) return "the settings record did not take $key=$v"
                delay(1)
            }
            held(listOf(one))?.let { return it }
        }
        return held(kv)
    }

    private fun take(t: Take, job: Job, film: Path?, lags: Map<Pair<Int, Int>, Long>): Take = runBlocking {
        val (sheet, work, src) = Triple(job.sheet, job.work, job.books)
        val song = job.song()
        val dir = dirOf(work, t)
        dir.toFile().deleteRecursively()
        Files.createDirectories(dir)
        val books = takeBooks(src, dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = job.sheet.features ?: FEATURES }
        val c1 = dir.resolve("c1-stage")
        Files.writeString(c1, LadderRecord(stage = STAGE, sessionKib = SESSION_KIB).encode())
        // the shell believes what the phone's does: a mirror of its own. The picture is [sim]'s, read by the recorder itself
        val transport = SimTransport(sim, scope, TIMING, c1StageFile = c1, ownMirror = true)
        val opens = CheckOpensNothing()
        val world = SceneWorld(Files.createDirectories(dir.resolve("world")), books.toString(), dir.resolve("journal.jsonl"),
            scope, sim, transport, opens, song)
        val engine = Engine(sim, t)
        engine.thread.start()
        var watch: Watch? = null
        val recorder: () -> Recorder? = { watch as? Recorder }
        try {
            val shell = world.shell
            val setupAt = clock()
            // the song plays from song time L; its place stands until film t = 0 (FilmSong's clock). Scope is Music Mode's
            // visualizer from the start; another is the sheet's (`set music.viz=…`) or Settings' own rows
            if (song != null) world.music.player.run {
                cachedTracks += song.track.id
                playQueue(listOf(song.track.ref()), 0, wm.damage.core.windows.music.Mode.QUEUE, song.track.title)
                seekTo(sheet.startMs)
            }
            shell.start()
            shell.updateSettings { it.copy(heightMode = sheet.height ?: it.heightMode, cachedText = "on") }
            if (song != null) shell.services.runOnShell {
                for ((row, v) in listOf("Visualizer" to "Scope", "Music Mode · visualizer" to "on")) world.music.win.appSettings().first { it.name == row }.apply(v)
            }
            if (!ready(world, sim, transport, t)) return@runBlocking t
            t.readyMs = clock() - setupAt
            // film t = 0: the present on LEFT now, and every later one stamped, from one hold of the model's lock
            var folds0 = LongArray(0)
            val t0 = synchronized(sim) {
                val now = clock()
                folds0 = longArrayOf(sim.left.motion.foldsSinceBoot, sim.right.motion.foldsSinceBoot)
                val first = sim.snapshot(Arm.LEFT)
                watch = (if (film == null) Watch(sim, now, first, t) else Recorder(sim, now, first, sheet.endMs, film, work.resolve("ffmpeg-film.txt"), t))
                    .also { sim.attachListener(it) }
                song?.t0Ms = now
                engine.from = now
                engine.until = now + sheet.endMs
                now
            }
            t.t0Ms = t0
            recorder()?.thread?.start()
            // the player's own ticks, once a second as the phone's player gives them while it is in front
            if (song != null) scope.launch { while (true) { delay(1_000); world.music.player.advance() } }
            /** One ring gesture now, noted as [cue]'s; a notch is the notch rule's where Main is in front. */
            fun fire(cue: FilmSheet.Cue, g: FilmSheet.Gesture) {
                val onMain = shell.currentWindowId() == null && !shell.menuIsOpen
                val f = cue to (transport.ringFire(g.eventId, g.stock) - t0)
                t.fired += f
                if (g.word == "up" || g.word == "down") { if (onMain) t.mainNotches += f else t.otherNotches++ }
            }
            var opened: FilmSheet.Cue? = null
            /** `open`'s word kept: the window in front at the next cue is the one it named. */
            fun checkOpened() {
                val c = opened ?: return
                opened = null
                val name = (c.act as FilmSheet.Open).name
                if (shell.currentWindowId() != name) t.failures += "line ${c.line} ('${c.source}'): ${shell.currentWindowId() ?: "Main"} is in front, not $name"
            }
            for (cue in sheet.cues) {
                val act = cue.act
                if (act is FilmSheet.Label || act is FilmSheet.Cut) continue
                // `@`: early by the warm-up's lag, never before the film nor before the cue written ahead of it
                val lag = if (cue.land) lags[cue.line to cue.rep] ?: 0 else 0
                val due = t0 + maxOf(0, cue.atMs - lag)
                if (act is FilmSheet.Open) notches(cue, act, t0, sim, t, ::fire)
                sleepUntil(due)
                checkOpened()
                when (act) {
                    is FilmSheet.Gesture -> fire(cue, act)
                    is FilmSheet.Open -> { fire(cue, TAP); opened = cue }
                    is FilmSheet.SetKeys -> {
                        t.fired += cue to (clock() - t0)
                        setKeys(shell, act.kv, world.music)?.let { t.failures += "line ${cue.line} ('${cue.source}'): $it" }
                    }
                    else -> {}
                }
            }
            sleepUntil(t0 + sheet.endMs)
            t.dropped = synchronized(sim) { sim.left.motion.foldsSinceBoot - folds0[0] + sim.right.motion.foldsSinceBoot - folds0[1] }
            recorder()?.let { r -> r.thread.join(); r.finish()?.let { t.failures += it } ?: run { t.filmed = true } }
            watch?.let { sim.detachListener(it) }
            opens.failure()?.let { t.failures += it }
        } finally {
            engine.running = false
            engine.thread.join()
            recorder()?.let { r -> if (r.thread.isAlive) { r.stop = true; r.thread.join() } }
            world.close()
        }
        t.misses = notchMisses(t.mainNotches, t.plays.map { it.atMs })       // the engine has stopped: its plays are all noted
        t.short = cutShort(t.mainNotches, t.fired, t.plays, sheet.endMs)
        t
    }

    private val TAP = FilmSheet.GESTURES.getValue("tap").let { (id, stock) -> FilmSheet.Gesture("tap", id, stock) }

    /** `open`'s notches: as many as Main's row lies from the cursor the glasses' list holds (RIGHT's, read until the first
     *  one is due — a cue before this one may still move it), each at its own time (`@` is the tap's alone). A first notch
     *  already past its time when the cues before it are done is a failure: they do not fit. */
    private fun notches(cue: FilmSheet.Cue, o: FilmSheet.Open, t0: Long, sim: GlassFirmwareSim, t: Take, fire: (FilmSheet.Cue, FilmSheet.Gesture) -> Unit) {
        fun fail(what: String) { t.failures += "line ${cue.line} ('${cue.source}'): $what" }
        var n = 0
        while (true) {
            val (count, cursor) = synchronized(sim) { sim.bindForTest(Arm.RIGHT).lists[0].let { it.count to it.cursor } }
            n = o.row - cursor
            val k = kotlin.math.abs(n)
            val due = if (k == 0) cue.atMs else o.notchMs.getOrNull(k - 1)
            if (count != SceneWorld.MAIN.size) {
                if (clock() >= t0 + cue.atMs) return fail("the glasses hold no list of Main's rows ($count rows)")
            } else if (due == null) return fail("its $k notches would begin before the film")
            else if (clock() >= t0 + due) {
                if (k > 0 && clock() - (t0 + due) > NOTCH_PLAY_MS) fail("its $k notches do not fit between the cue before it and its tap")
                break
            }
            Thread.sleep(1)
        }
        val word = if (n > 0) "down" else "up"
        val g = FilmSheet.GESTURES.getValue(word).let { (id, stock) -> FilmSheet.Gesture(word, id, stock) }
        for (k in kotlin.math.abs(n) downTo 1) {
            sleepUntil(t0 + o.notchMs[k - 1])
            fire(cue.copy(atMs = o.notchMs[k - 1], act = g, rep = -k, land = false), g)      // a notch to the rule too ([isNotch])
        }
    }

    /** Setup is done when one evaluation reads: the shell at rest, no cache work in flight, RIGHT's table holding Main's
     *  scroll entries (ids 4 and 5 in field 39), stage 5's EFFECTS in force, and no flush for a second. The bound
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

    /** A take's presents on LEFT, stamped and compared under the model's lock: each whose picture differs from the one
     *  before it is noted ([Take.changes]) — both takes, so `@`'s lag and where a cue landed are read the same way. */
    private open class Watch(val sim: GlassFirmwareSim, val t0: Long, first: ByteArray, val t: Take) : GlassFirmwareSim.SimDiag {
        private var last = first
        override fun event(kind: String, detail: String) {}
        override fun notify(arm: Arm, packet: ByteArray) {}
        override fun panelChanged(arm: Arm) {
            if (arm != Arm.LEFT) return
            synchronized(sim) {
                val now = clock()
                val p = sim.snapshot(Arm.LEFT)
                if (!p.contentEquals(last)) t.changes += now - t0
                last = p
                t.presents++
                keep(now, p)
            }
        }
        protected open fun keep(at: Long, panel: ByteArray) {}
    }

    /**
     * The stamped presents and the constant-rate writer. A present on LEFT is copied with its stamp under the model's
     * lock (queue order is stamp order); the writer takes frame k at t0 + k/60 s once the clock has passed it and the
     * lock has been held once since (a present inside it has been queued), and pipes it, tinted, into ffmpeg.
     */
    private class Recorder(sim: GlassFirmwareSim, t0: Long, first: ByteArray, endMs: Long, val film: Path, val log: Path,
                           t: Take) : Watch(sim, t0, first, t) {
        private val queue = java.util.concurrent.LinkedBlockingQueue<Pair<Long, ByteArray>>()
        private var current = first
        private val frames = Math.round(endMs * FPS / 1000.0).toInt()
        @Volatile var stop = false
        @Volatile private var proc: Process? = null
        @Volatile private var error: String? = null
        val thread = Thread({ write() }, "film-writer").apply { isDaemon = true }

        override fun keep(at: Long, panel: ByteArray) {
            queue.add(at to panel)
            if (queue.size > t.highWater) t.highWater = queue.size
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

    /** `OUT/final.mp4`: the film 2× nearest-neighbour at (320, 120) on 1920×1080, each label in the 120 px band
     *  above it in the lens's level-15 green; each of [clips] full-frame over it for its length; the [logo] clip ahead of
     *  it all; the song from 0 — or, with no song, ffmpeg's own tone for 30 ms at each cue. A clip's own sound is dropped.
     *  Null when it was written; else why not. */
    private fun join(sheet: FilmSheet.Sheet, out: Path, work: Path, song: Path?, logo: Logo?, clips: Map<FilmSheet.Cue, Path>): String? {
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
        // the other inputs follow the film (0) and the sound (1): the cuts, then the logo
        val full = "scale=1920:1080:force_original_aspect_ratio=decrease,pad=1920:1080:-1:-1:color=black,setsar=1,format=yuv420p"
        v.append(",setsar=1,format=yuv420p[f0];")
        for ((i, c) in clips.keys.withIndex()) {
            val (at, len) = c.atMs / 1000.0 to (c.act as FilmSheet.Cut).lenMs / 1000.0
            v.append("[${i + 2}:v]fps=$FPS,trim=duration=$len,setpts=PTS-STARTPTS+$at/TB,$full[c$i];" +
                "[f$i][c$i]overlay=enable='gte(t,$at)*lt(t,${at + len})'[f${i + 1}];")
        }
        val film = "[f${clips.size}]"
        // the logo in whole frames, its last one held where the clip is a fraction short, so the film starts at L exactly
        if (logo == null) v.append("${film}null[v];")
        else v.append("[${clips.size + 2}:v]fps=$FPS,$full,tpad=stop_mode=clone:stop=2,trim=end_frame=${logo.frames},setpts=PTS-STARTPTS[l];" +
            "${film}fps=$FPS,setpts=PTS-STARTPTS[f];[l][f]concat=n=2:v=1:a=0[v];")
        val clicks = sheet.cues.filter { it.act !is FilmSheet.Label && it.act !is FilmSheet.Cut && it.act != FilmSheet.End }
            .map { (it.atMs + sheet.startMs) / 1000.0 }.distinct()
        val a = if (song != null) "[1:a]anull[a]"
        else if (clicks.isEmpty()) "[1:a]volume=volume=0[a]"
        else "[1:a]volume=volume=0:enable='not(${clicks.joinToString("+") { "between(t,$it,${it + 0.03})" }})'[a]"
        val filter = work.resolve("join-filter.txt")
        Files.writeString(filter, v.toString() + a)
        val audio = if (song != null) listOf("-i", song.toString()) else listOf("-f", "lavfi", "-i", "sine=frequency=1000:sample_rate=48000")
        val cmd = listOf("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-i", out.resolve("film.mkv").toString()) + audio +
            (clips.values + listOfNotNull(logo?.file)).flatMap { listOf("-i", it.toString()) } + listOf("-/filter_complex", filter.toString(), "-map", "[v]", "-map", "[a]", "-t", "${endS + sheet.startMs / 1000.0}", "-r", "$FPS",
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
            "${t.plays.size} plays; ${t.notches()} notches on Main, " +
            (if (t.misses.isEmpty()) "each opened a play; " else "${t.misses.size} opened no play within $NOTCH_PLAY_MS ms (${lines(t.misses)}); ") +
            (if (t.short.isEmpty()) "" else "${t.short.size} stopped short (${t.short.joinToString(", ")}); ") +
            (if (t.otherNotches == 0) "" else "${t.otherNotches} more notches in windows and menus, not judged; ") +
            "${t.presents} presents, queue high-water ${t.highWater}, ${t.frames} frames" + (if (t.failures.isEmpty()) "" else "; ${t.failures.size} failure(s)")
    }

    /** `times.txt`'s first line: the verdict on every failure the run has ([failures]), each of them, the recorded take's
     *  figures, and its `@` cues that landed over one frame off. [t] is the last take: a warm-up where the run stopped. */
    fun firstLine(t: Take, failures: List<String>): String {
        val off = offTime(t)
        val own = t.short.filter { it.by != null }
        return (if (!t.recorded) "the run FAILS, stopped after warm-up take ${t.n}, nothing recorded" else "the recorded take ${if (failures.isEmpty()) "holds" else "FAILS"}") +
            (if (failures.isEmpty()) "" else ": " + failures.joinToString("; ")) +
            " (measured on this PC; the rule: none dropped, none later than one frame, every notch on Main opens a play that plays to its end or to the sheet's next input): " +
            "late steps ${t.lateOver()} later than $LATE_NOTE_MS ms, the worst ${"%.1f".format(t.worst())} ms (one frame ${"%.1f".format(LATE_LIMIT_MS)} ms); " +
            "${t.dropped} dropped; ${t.notches()} up/down cues on Main, ${t.misses.size} opened no play within $NOTCH_PLAY_MS ms, ${t.short.size - own.size} stopped short" +
            (if (own.isEmpty()) "" else ", ${own.size} cut by the sheet's own next input: ${own.joinToString(", ")}") +
            (if (t.recorded) "; `@` cues landed over one frame off: " + off.joinToString(", ").ifEmpty { "none" } else "")
    }

    /** `OUT/times.txt` (§1.4): every source of time in the film, each said measured, modeled or exact. The tables are the
     *  last take's. */
    fun writeTimes(path: Path, a: Args, sheet: FilmSheet.Sheet, takes: List<Take>, lags: Map<Pair<Int, Int>, Long>, failures: List<String>, work: Path) {
        val o = StringBuilder()
        fun line(s: String = "") { o.append(s).append('\n') }
        val rec = takes.last()
        line(firstLine(rec, failures))
        line("# FILM F2 — ${a.sheet} — written ${java.time.LocalDateTime.now().withNano(0)}")
        line("# Times are seconds of the song; the film's first frame is at ${sheet.songS(0)} s (L" + (a.logo?.let { ", the length of the logo $it" } ?: ": no logo") +
            "). 'measured' below is this PC's run of the simulator in real time;")
        line("# 'modeled' is from a fit; nothing here was measured on his glasses unless it says so.")
        line()
        line("link (modeled): Timing(ackMs ${TIMING.ackMs}, bytesPerSec ${TIMING.bytesPerSec.toInt()}, downMs ${TIMING.downMs}, upMs ${TIMING.upMs}) — the fit")
        line("  60 ms + 50 ms/KB through the four Phase 2 medians measured on his glasses (REMINDER.md); the fit and the 30/30 split are modeled")
        line("model: contract 2, features 0x%x, stored ladder record stage $STAGE, $SESSION_KIB KiB; height ${sheet.height ?: "the default"}, cachedText on".format(sheet.features ?: FEATURES) +
            if (sheet.features == null) " (the installed build's)" else " (the sheet's)")
        line("steps (modeled): each program's period is the one the shell sent (ListStaging.timingOf: the fit's step time x margin,")
        line("  16..128 ticks); the model draws every step at its due tick. Field 9 of notify 114 on his glasses is the measured period.")
        line()
        line("beats used (an analysis of the audio, neither measured nor modeled timing; 1-based):")
        if (sheet.beatsUsed.isEmpty()) line("  none") else for ((b, s) in sheet.beatsUsed) line("  $b = ${"%.3f".format(s)} s")
        line()
        line("labels (exact, from the sheet; drawn in the band above the picture):")
        for (c in sheet.cues) (c.act as? FilmSheet.Label)?.let { line("  %-9s %s".format(sheet.songS(c.atMs), it.text ?: "(none)")) }
        line()
        line("cuts (exact, from the sheet; each full-frame over the film, its own sound dropped):")
        for (c in sheet.cues) (c.act as? FilmSheet.Cut)?.let { line("  %-9s %s for ${FilmSheet.fmt(it.lenMs / 1000.0)} s".format(sheet.songS(c.atMs), it.file)) }
        if (a.song != null) line("Music: the song is its one track, at song time ${sheet.songS(0)} s on the film's first frame, on the cues' clock (exact);" +
            " visualizer data: " + (if (a.beats != null && isDviz(Files.readAllBytes(a.beats))) "${a.beats}" else "NONE (beats= is not viz.py's DVIZ)") +
            "; lyrics: ${a.lyrics ?: "none"}")
        line()
        line("cues (sheet time exact; fired = the hook's time on the run's clock, measured; flushes from that cue to the next, bytes")
        line("  sent, and the first flush's submit-to-ack time on this run's link — modeled; @lag = how early an `@` cue was due, the")
        line("  time from its input to its picture in the last warm-up take, measured on this PC; change = from the fired time to this")
        line("  input's picture — a transition's first play (slot 2 or 3 below) where the input is no notch and one opens, else the first")
        line("  panel change — before the next input, and landed = the same from the sheet's time: measured on this PC. A picture read")
        line("  from a panel change under a visualizer, the clock's second or a play still running is that one's next step):")
        fun row(vararg c: Any) = line("  %-9s %-9s %-7s %5s %9s %9s %8s %8s %10s %12s  %s".format(*c))
        row("sheet s", "fired s", "late ms", "@lag", "change ms", "landed ms", "flushes", "bytes", "1st bytes", "1st ms(mod)", "cue")
        val flushes = journalFlushes(dirOf(work, rec).resolve("journal.jsonl"))
        for ((i, f) in rec.fired.withIndex()) {
            val (cue, firedMs) = f
            val from = firedMs
            val source = cue.source.replace(Regex("""\s+"""), " ")
            val to = rec.fired.getOrNull(i + 1)?.second ?: Long.MAX_VALUE
            val mine = flushes.filter { it.atMs - rec.t0Ms in from until to }
            val first = mine.firstOrNull()
            val lag = if (cue.land) lags[cue.line to cue.rep] else null
            val landed = rec.landed(i)
            row(sheet.songS(cue.atMs), sheet.songS(firedMs), firedMs - cue.atMs + (lag ?: 0), lag ?: "-", landed?.let { it - firedMs } ?: "-",
                landed?.let { it - cue.atMs } ?: "-", mine.size, mine.sumOf { it.bytes }, first?.bytes ?: "-", first?.ackMs ?: "-",
                source + if (cue.rep > 1) " (#${cue.rep})" else if (cue.rep < 0) " (notch ${cue.rep})" else "")
        }
        line()
        line("plays on LEFT (P and T as sent: modeled; drawn/folded as this run's model drew them; 'glass P' is his journal's field 9,")
        line("  for the lead to fill — a period on glass above the one sent is a finding for the fit, never copied into the film):")
        line("  %-9s %4s %5s %8s %4s %10s %6s %6s %8s".format("song s", "slot", "P", "P ms", "T", "length ms", "drawn", "folded", "glass P"))
        for (p in rec.plays) line("  %-9s %4d %5d %8.1f %4d %10.1f %6d %6d %8s".format(sheet.songS(p.atMs), p.slot, p.period,
            p.period / 1.024, p.steps, p.period * p.steps / 1.024, p.drawn, p.folded, "____"))
        line()
        for (t in takes) {
            line("take ${t.n} (${if (t.recorded) "recorded" else "warm-up, not written"}), measured on this PC: ${summary(t)}")
            for (arm in Arm.entries) {
                val l = t.late[arm.ordinal].sorted()
                if (l.isNotEmpty()) line("  $arm: ${l.size} steps, lateness p50 %.1f p99 %.1f max %.1f ms".format(l[l.size / 2], l[minOf(l.size - 1, (l.size * 0.99).toInt())], l.last()))
            }
            for (f in t.failures) line("  FAILURE: $f")
        }
        line()
        line("not in the film: the panel's refresh (2.8–4.4 ms, measured on Phase 2) is left out; the shell's own work is the PC's")
        line("  JVM, not the phone's (compared by hand: tools/journal_report.py --compare); a ring's coalescing is not modeled.")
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
