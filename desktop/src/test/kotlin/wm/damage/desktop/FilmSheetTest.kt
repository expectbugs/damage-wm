package wm.damage.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import wm.damage.core.shell.ShellSettings
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg

/** FILM F1: the cue sheet's parser (`FilmSheet`) — times, beats, repeats, `set`'s refusals, and every line that stops a
 *  run before it starts. Pure: nothing runs, nothing is filmed. */
class FilmSheetTest {
    /** Sixty beats half a second apart: the Nth (1-based) at N/2 s. */
    private val beats = (1..60).map { it * 0.5 }

    private fun parse(text: String) = FilmSheet.parse(text.trimIndent(), beats)
    private fun refused(text: String): String = assertFailsWith<FilmSheet.SheetError> { parse(text) }.message!!

    @Test
    fun theSpecsSheetWithoutF2sVerbsReadsAsWritten() {
        val s = parse("""
            # Old Friends — times are seconds or bN (viz.py's Nth beat)
            height 352
            b9     label Depth
            b9     down x4 /1b                  # four notches, a beat apart
            b13    up x4 /1b
            b17    set scrollEffect=matrix
            b17    label Matrix
            b17    down x4 /0.5b
            b21    set selectEffects=["glitch"] backEffects=["glitch"]
            b21    label Glitch
            b30    double
            b48    end
        """)
        assertEquals(352, s.height)
        assertEquals(24_000, s.endMs)
        val downs = s.cues.filter { (it.act as? FilmSheet.Gesture)?.word == "down" }.map { it.atMs }
        assertEquals(listOf(4500L, 5000, 5500, 6000, 8500, 8750, 9000, 9250), downs, "a beat apart, then half a beat apart")
        val ups = s.cues.filter { (it.act as? FilmSheet.Gesture)?.word == "up" }
        assertEquals(listOf(6500L, 7000, 7500, 8000), ups.map { it.atMs })
        assertEquals(listOf(1, 2, 3, 4), ups.map { it.rep })
        assertEquals(CfwModes.EV_DOWNROLL to EvenHubMsg.EV_SCROLL_TOP, (ups[0].act as FilmSheet.Gesture).let { it.eventId to it.stock })
        assertEquals(listOf("Depth", "Matrix", "Glitch"), s.cues.mapNotNull { (it.act as? FilmSheet.Label)?.text })
        assertTrue(s.cues.zipWithNext().all { (a, b) -> a.atMs <= b.atMs }, "in time order")
        assertEquals(FilmSheet.End, s.cues.last().act)
        assertEquals(4.5, s.beatsUsed.toMap()["b9"])
    }

    @Test
    fun secondsStepsAndFractionalBeats() {
        val s = parse("""
            1.25  tap x3 /0.4
            b4.5  label half
            3     end
        """)
        assertEquals(listOf(1250L, 1650, 2050), s.cues.filter { it.act is FilmSheet.Gesture }.map { it.atMs })
        assertEquals(2250L, s.cues.single { it.act is FilmSheet.Label }.atMs, "b4.5 is halfway from beat 4 (2.0 s) to beat 5 (2.5 s)")
        assertNull(s.height)
        val noLabel = parse("0 label x\n1 label -\n2 end")
        assertEquals(listOf("x", null), noLabel.cues.filter { it.act is FilmSheet.Label }.map { (it.act as FilmSheet.Label).text })
    }

    @Test
    fun setIsCheckedAgainstTheSettingsAndAppliedClamped() {
        val s = parse("0 set scrollEffect=scramble heightMode=416 cachedText=on\n1 end")
        val kv = (s.cues[0].act as FilmSheet.SetKeys).kv
        assertEquals(JsonPrimitive("scramble"), kv[0].second)
        val applied = FilmSheet.apply(ShellSettings(), kv)
        assertEquals("scramble", applied.scrollEffect)
        assertEquals(416, applied.heightMode)
        assertNull(FilmSheet.mismatch(applied, kv), "each value reads back")
        assertTrue(FilmSheet.mismatch(ShellSettings(), kv)!!.startsWith("scrollEffect="), "the defaults do not read back as the set")
        assertTrue("not a setting" in refused("0 set noSuchKey=1\n1 end"))
        assertTrue("clamped" in refused("0 set heightMode=300\n1 end"), "300 clamps to 288: refused, never changed in silence")
        assertTrue("clamped" in refused("0 set scrollEffect=sparkle\n1 end"))
        assertTrue("cannot hold" in refused("0 set heightMode=[1]\n1 end"))
        assertTrue("K=V" in refused("0 set scrollEffect\n1 end"))
        // Music's own rows (D118): the words Settings shows, as the record stores them
        assertEquals(listOf("music.viz" to JsonPrimitive("Bars"), "music.mm.viz" to JsonPrimitive(true), "music.vizRate" to JsonPrimitive(12)),
            (parse("0 set music.viz=Bars music.mm.viz=on music.vizRate=12\n1 end").cues[0].act as FilmSheet.SetKeys).kv)
        assertTrue("Music has no 'music.volume'" in refused("0 set music.volume=50\n1 end"))
        assertTrue("'Visualizer' has no 'Sparkle' (Off Bars \"Mirror bars\" Scope Pulse Meter \"Depth spectrum\" \"Rain in tempo\" \"Speaker ring\")" in refused("0 set music.viz=Sparkle\n1 end"))
    }

    /** MUS-V1aH: a Settings word with a space ("Mirror bars", MUS-V1a's; "library random") is written in double quotes and
     *  sets that row; unquoted, its first word is refused with the list — never a value set in silence. */
    @Test
    fun aWordWithASpaceIsWrittenInQuotes() {
        assertEquals(listOf("music.viz" to JsonPrimitive("Mirror bars"), "music.defaultMode" to JsonPrimitive("LIBRARY_RANDOM"),
            "music.mm.viz" to JsonPrimitive(true)),
            (parse("0 set music.viz=\"Mirror bars\" music.defaultMode=\"library random\" music.mm.viz=on\n1 end").cues[0].act as FilmSheet.SetKeys).kv)
        assertEquals(listOf("music.viz" to JsonPrimitive("Bars")), (parse("0 set music.viz=\"Bars\"\n1 end").cues[0].act as FilmSheet.SetKeys).kv)
        assertTrue("'Visualizer' has no 'Mirror' (Off Bars \"Mirror bars\" Scope Pulse Meter \"Depth spectrum\" \"Rain in tempo\" \"Speaker ring\")" in refused("0 set music.viz=Mirror bars\n1 end"))
        assertTrue("'Default mode' has no '\"library\"'" in refused("0 set music.defaultMode=\"library\" random\n1 end"))
    }

    @Test
    fun everyLineThatCannotRunStopsTheRunBeforeItStarts() {
        assertTrue("unknown verb" in refused("0 wiggle\n1 end"))
        assertTrue("backwards" in refused("2 tap\n1 tap\n3 end"))
        assertTrue("past the beat list" in refused("b61 tap\nb62 end"))
        assertTrue("past the beat list" in refused("b58 down x4 /1b\n31 end"), "a repeat past the last beat")
        assertTrue("past the beat list" in refused("b0 tap\n1 end"))
        assertTrue("for an input" in refused("@b2 label x\n3 end"))
        assertTrue("Main shows no 'musik'" in refused("1 open musik\n3 end"))
        assertTrue("takes no more" in refused("1 open music 0.2\n3 end"))
        assertTrue("needs both" in refused("1 cut lens.mp4\n3 end"))
        assertTrue("not a LEN" in refused("1 cut lens.mp4 long\n3 end"))
        assertTrue("no `end`" in refused("1 tap"))
        assertTrue("after `end`" in refused("1 end\n2 tap"))
        assertTrue("after `end`" in refused("0 tap x3 /1\n1.5 end"), "a repeat after the end")
        assertTrue("needs a /STEP" in refused("0 tap x3\n5 end"))
        assertTrue("beat TIME" in refused("0 tap x3 /1b\n5 end"))
        assertTrue("neither seconds nor bN" in refused("-1 tap\n5 end"))
        assertTrue("height" in refused("height 300\n1 end"))
        assertTrue("once" in refused("1 tap\nheight 352\n2 end"))
    }

    /** FILM F2: the spec's own lines — `open` with its notches' times, `@`, `cut` — and what may lie under a cut. */
    @Test
    fun openLandAndCutReadAsWritten() {
        val s = parse("""
            b3     label Music
            @b22   open music /0.25
            b30    double
            @b32   down x2 /1b
            b34    cut a clip.mp4 2.0
            b34    label On the lens
            b38    end
        """)
        val open = s.cues.single { it.act is FilmSheet.Open }
        val o = open.act as FilmSheet.Open
        assertEquals(11_000L, open.atMs)
        assertTrue(open.land)
        assertEquals("music" to 4, o.name to o.row, "Main's fifth row")
        assertEquals(listOf(10_750L, 10_500, 10_250, 10_000, 9750, 9500, 9250), o.notchMs, "the kth notch before the tap")
        assertEquals(listOf(true, true), s.cues.filter { it.line == 4 }.map { it.land }, "every repeat lands")
        assertEquals(FilmSheet.Cut("a clip.mp4", 2000), s.cues.single { it.act is FilmSheet.Cut }.act)
        val b = parse("b3 open tmux /1b\n5 end").cues[0].act as FilmSheet.Open
        assertEquals(listOf(1000L, 500), b.notchMs, "a beat apart, and none before the first beat")
        assertTrue("would cover line 2" in refused("1 cut a.mp4 2\n2 tap\n5 end"))
        assertTrue("would cover line 1" in refused("1 tap x2 /1\n1.5 cut a.mp4 2\n5 end"), "a repeat under it")
        assertTrue("would cover line 2" in refused("1 cut a.mp4 2\n2 end"))
        assertTrue("would cover line 2" in refused("1 cut a.mp4 2\n2 cut b.mp4 1\n5 end"))
        assertEquals(5000, parse("1 cut a.mp4 2\n3 tap\n5 end").endMs, "a cue as it ends is clear of it")
        assertTrue("is not a file" in Film.cutFailure(java.nio.file.Path.of("no-such-clip.mp4"), 1000)!!)
    }

    /** FILM F2: the film's first frame is at song time L, the logo's length: every cue's film time is L less. */
    @Test
    fun theLogosLengthIsTheFilmsStart() {
        val s = FilmSheet.parse("b9 down x2 /1b\n@6 open tmux\n10 end", beats, 4000)
        assertEquals(listOf(500L, 1000, 2000), s.cues.dropLast(1).map { it.atMs })
        assertEquals(1750L, (s.cues[2].act as FilmSheet.Open).notchMs[0])
        assertEquals(6000, s.endMs)
        assertEquals("4.500", s.songS(500))
        assertTrue("under the logo" in assertFailsWith<FilmSheet.SheetError> { FilmSheet.parse("3 tap\n9 end", beats, 4000) }.message!!)
    }

    /** FILM F2: `@`'s lag is the time from its input to the first panel change before the next input; a cue with none is
     *  not in the list (the take then fails by its line). */
    @Test
    fun theLagIsTheFirstPanelChangeAfterTheInput() {
        val s = parse("@1 tap\n2 tap\n@3 double\n@4 down x2 /0.5\n6 end")
        val t = Film.Take(1)
        for (c in s.cues.dropLast(1)) t.fired += c to c.atMs + 1
        t.changes += listOf(400L, 1001, 1091, 1200, 2050, 4033, 4517, 4600)
        assertEquals(mapOf((1 to 1) to 90L, (4 to 1) to 32L, (4 to 2) to 16L), Film.lags(t), "line 3's double changed nothing before line 4's")
    }

    /** FILM F2F (review V1 3): at `open`'s default step the scroll play's last steps fall between the tap and its answer, so
     *  a tap's picture is the first play in a transition's slot (2 or 3), not the first panel change; a notch's is still
     *  the first change. Watched to fail on 7f2a3582 (lag 16 ms for the tap, the scroll play's step). */
    @Test
    fun aTapsPictureIsItsTransitionNotTheRunningScrollPlay() {
        val s = parse("@1 down\n@1.25 tap\n@3 double\n5 end")
        val t = Film.Take(1)
        for (c in s.cues.dropLast(1)) t.fired += c to c.atMs
        t.plays += listOf(Film.Play(1002, 0, 16, 19), Film.Play(1335, 2, 46, 5), Film.Play(1400, 3, 46, 5))
        t.changes += listOf(1005L, 1021, 1250, 1266, 1281, 1332, 1400, 3090)
        assertEquals(mapOf((1 to 1) to 5L, (2 to 1) to 85L, (3 to 1) to 90L), Film.lags(t), "line 3's double opened no transition: the first change")
    }

    /** FILM F2F (review V1 1): `times.txt`'s first line is the verdict on every failure the run has, not the rule's alone — a
     *  take whose encoder ended, with no step late, read "holds". Watched to fail on 7f2a3582. */
    @Test
    fun aFailedTakesFirstLineSaysSo() {
        val dir = Files.createTempDirectory("damage-film-times")
        try {
            val s = parse("@1 tap\n3 end")
            val t = Film.Take(2, recorded = true)
            t.fired += s.cues[0] to 920L
            t.changes += 1000L
            val a = Film.Args(dir.resolve("sheet.txt"), dir, null, null, null)
            fun first(failures: List<String>): String {
                Film.writeTimes(dir.resolve("times.txt"), a, s, listOf(Film.Take(1), t), Film.lags(t), failures, dir)
                return Files.readAllLines(dir.resolve("times.txt")).first()
            }
            assertTrue(first(emptyList()).startsWith("the recorded take holds (") && first(emptyList()).endsWith("over one frame off: none"), first(emptyList()))
            t.failures += "ffmpeg stopped taking frames at 12"
            val f = first(t.failures)
            assertTrue(f.startsWith("the recorded take FAILS: ffmpeg stopped taking frames at 12 ("), f)
            t.changes[0] = 1017L
            assertTrue(first(emptyList()).endsWith("over one frame off: line 1 (+17 ms)"), first(emptyList()))
        } finally { dir.toFile().deleteRecursively() }
    }

    /** D119: a play on Main that stopped short fails the take, unless a later notch is inside it or the film ends in it; one
     *  the sheet's own tap cut is kept apart, and named. */
    @Test
    fun aPlayCutShortOnMainFailsTheTake() {
        val s = parse("1 down x2 /0.2\n2 down\n2.5 down\n2.66 tap\n3 down\n3.2 end")
        val fired = s.cues.dropLast(1).map { it to it.atMs }
        val notches = fired.filter { (it.first.act as FilmSheet.Gesture).word == "down" }
        fun play(at: Long, drawn: Int, folded: Int = 0) = Film.Play(at, 0, 16, 19).also { it.drawn = drawn; it.folded = folded }
        val short = Film.cutShort(notches, fired, listOf(play(1002, 13), play(1202, 18, 1), play(2003, 6), play(2502, 16), play(3002, 12)), s.endMs)
        assertEquals(listOf("line 2 (6 of 19 steps)", "line 3 (16 of 19 steps, by line 4)"), short.map { "$it" }, "the first notch's was the next one's doing, the last is under the end")
        assertTrue(Film.shortFailure(short)!!.endsWith(": line 2 (6 of 19 steps)"))
        assertNull(Film.shortFailure(short.drop(1)))
        assertNull(Film.shortFailure(emptyList()))
    }

    /** D-entry "The settings fault ba1x87 reports": two keys in one `set` both hold — each is one record write, read back
     *  before the next. The record here answers each write 80 ms late, so the first's word reaches the shell before the
     *  second is in it. Watched to fail with F1's one change of both keys (the second goes back to its old value). */
    @Test
    fun twoKeysInOneSetBothHold(): Unit = kotlinx.coroutines.runBlocking {
        val tmp = Files.createTempDirectory("damage-film-set")
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val host = wm.damage.core.app.AppHost.inScratchDir(Files.createDirectories(tmp.resolve("record")))
        val real = wm.damage.core.app.HostBackend(host, wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream())
        val slow = object : wm.damage.core.app.RecordBackend by real {
            override fun submit(window: String, draft: wm.damage.core.app.Draft) { Thread.sleep(80); real.submit(window, draft) }
        }
        val shell = wm.damage.core.shell.Shell(AwtText(), wm.damage.core.transport.SimTransport(wm.damage.core.sim.GlassFirmwareSim(), scope,
            wm.damage.core.transport.SimTransport.Timing(instant = true)), wm.damage.core.shell.Persistence(tmp.resolve("state.json")), null, scope)
        shell.settingsSource = wm.damage.core.app.LocalWindowSource(wm.damage.core.shell.SettingsCore(), slow)
        try {
            shell.start()
            val kv = (parse("0 set scrollEffect=matrix selectEffects=[\"glitch\"]\n1 end").cues[0].act as FilmSheet.SetKeys).kv
            assertNull(Film.setKeys(shell, kv))
            kotlinx.coroutines.delay(400)                                   // every late word of the record has arrived
            assertNull(FilmSheet.mismatch(shell.settings, kv), "both keys hold")
        } finally {
            shell.stop(); host.close(); scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel(); tmp.toFile().deleteRecursively()
        }
    }

    /** FILM F2: the film's song is Music's one track, its place standing until film t = 0 and then on the run's clock. */
    @Test
    fun theSongIsMusicsOneTrackOnTheFilmsClock() {
        val viz = wm.damage.core.windows.music.VizData(20, 1, 0, ByteArray(0), 0, ByteArray(0), intArrayOf(500))
        val song = FilmSong(wm.damage.core.windows.music.TrackMeta(1, "Test Clicks", "Rig", durMs = 100_000), viz, "[00:01.00] one")
        val lib = ScriptedMusic(song)
        assertEquals(listOf("Test Clicks"), lib.catalog().tracks.map { it.title })
        assertEquals("[00:01.00] one", lib.lyrics(1)!!.synced)
        assertEquals(viz, lib.viz(1))
        val player = wm.damage.core.windows.music.SimMusicPlayer(lib, now = song::now)
        player.playQueue(listOf(song.track.ref()), 0, wm.damage.core.windows.music.Mode.QUEUE, "")
        player.seekTo(4000)
        Thread.sleep(20)
        assertEquals(4000L, player.positionMs(), "the place stands before the film")
        song.t0Ms = System.currentTimeMillis() - 2500
        assertTrue(player.positionMs() in 6500L..7500L, "L + the film's time: ${player.positionMs()}")
    }

    @Test
    fun theBeatListReadsAsTextOrViz() {
        val dir = Files.createTempDirectory("damage-film-beats")
        try {
            val txt = dir.resolve("beats.txt")
            Files.writeString(txt, "# beats\n0.5\n1.0  # the second\n\n1.52\n")
            assertEquals(listOf(0.5, 1.0, 1.52), Film.readBeats(txt))
            val viz = dir.resolve("beats.viz")
            Files.write(viz, wm.damage.core.windows.music.VizData(20, 1, 0, ByteArray(0), 0, ByteArray(0), intArrayOf(500, 1020)).encode())
            assertEquals(listOf(0.5, 1.02), Film.readBeats(viz))
            assertEquals(emptyList(), Film.readBeats(null))
        } finally { dir.toFile().deleteRecursively() }
    }

    /** D24, D29: a recorded take holds when no step is dropped and none is later than one output frame (16.7 ms at 60
     *  fps) — the takes so far (2–30 steps 5.9–11.7 ms late, none dropped) hold; a step a frame late, or one dropped,
     *  fails. Watched to fail on the old rule (a quarter frame, 4 ms). */
    @Test
    fun aTakeHoldsWithNoStepDroppedAndNoneLaterThanOneFrame() {
        assertNull(Film.lateFailure(emptyList(), 0))
        assertNull(Film.lateFailure(listOf(0.0, 1.1, 5.9, 11.7, 16.6), 0))
        val late = Film.lateFailure(listOf(0.0, 16.7, 20.0), 0)!!
        assertTrue("2 step(s) later than one frame" in late && "the worst 20.0 ms" in late, late)
        val dropped = Film.lateFailure(listOf(0.0, 1.0), 3)!!
        assertTrue("3 step(s) dropped" in dropped && "later than" !in dropped, dropped)
    }

    /** D42: every up or down cue opens a play on LEFT's model within 20 ms of its fired time, or the take fails and names
     *  the cue's line — the first clip's Matrix and Scramble notches were plain shifts, and that take held. Watched to
     *  fail with the check removed (the old code had none). */
    @Test
    fun aNotchThatOpensNoPlayFailsTheTake() {
        val s = parse("""
            1  down x2 /1
            3  tap
            4  up
            5  end
        """)
        val fired = s.cues.filter { it.act is FilmSheet.Gesture }.map { it to it.atMs + 1 }
        // the first down's play noted 20 ms after its fire, the second's 21 ms after (a program the shell sent), a play
        // 1 ms before the up's fire (not the up's); the tap is no notch
        val misses = Film.notchMisses(fired, listOf(1021L, 2022L, 4000L))
        assertEquals(listOf(2000L, 4000L), misses.map { it.atMs })
        val f = Film.notchFailure(misses, 3)!!
        assertTrue("2 of 3 up/down cue(s) opened no play" in f && "line 1 #2, line 3" in f, f)
        assertNull(Film.notchFailure(Film.notchMisses(fired, listOf(1001L, 2001L, 4021L)), 3), "each opened a play: it holds")
    }

    /** D42: `books=` is copied into the take's scratch before the scene sees it, so a scene's Trash (the provider's own
     *  move, as Files' Trash row commits it) and the take's cleanup reach only the copy, and the source reads back as it
     *  was. Watched to fail with the copy removed (the old code handed the folder itself to the scene). */
    @Test
    fun aTakeThatTrashesABookLeavesTheSourceUntouched() {
        val root = Files.createTempDirectory("damage-film-books")
        try {
            val src = Files.createDirectories(root.resolve("books"))
            Files.writeString(src.resolve("a.epub"), "the first book")
            Files.writeString(Files.createDirectories(src.resolve("shelf")).resolve("b.epub"), "the second book")
            fun read(d: java.nio.file.Path) = Files.walk(d).use { w -> w.filter { Files.isRegularFile(it) }.toList() }
                .associate { d.relativize(it).toString() to Files.readString(it) }
            val before = read(src)
            val take = root.resolve("out/work/take2")
            val books = Film.takeBooks(src, take)
            assertEquals(before, read(books), "the scene's books are a copy of the source")
            val world = take.resolve("world")
            val files = wm.damage.core.windows.files.LocalFilesProvider(books, world.resolve("trash"),
                { throw AssertionError("opened $it") }, mountsFile = world.resolve("no-mounts"))
            files.trash(books.resolve("a.epub").toString())
            files.trash(books.resolve("shelf").toString())
            assertEquals(emptyMap(), read(books), "both moved out of the scene's books")
            world.toFile().deleteRecursively()                    // the take's cleanup (SceneWorld.close)
            take.toFile().deleteRecursively()                     // the next run's start
            assertEquals(before, read(src), "the source untouched")
            assertEquals(0L, Files.list(Film.takeBooks(null, take)).use { it.count() }, "no books=: an empty folder")
        } finally { root.toFile().deleteRecursively() }
    }

    /** The header `features 0xHEX` names the model's DamageCaps features for a take (a §12 effect's clip needs the
     *  candidate image's bits); without it the run keeps the installed build's ([Film.FEATURES]). It comes once, before
     *  every cue, as one hex word. */
    @Test
    fun theFeaturesHeaderNamesTheModelsBuild() {
        assertNull(parse("""
            height 352
            1 tap
            2 end
        """).features)
        val s = parse("""
            height 352
            features 0x11fdff
            1 set selectEffects=["melt"] backEffects=["melt"] lockEffects=["melt"] selectFrames=0
            2 tap
            3 end
        """)
        assertEquals(0x11fdff, s.features)
        assertEquals(352, s.height)
        assertTrue("once" in refused("""
            features 0x11fdff
            features 0xdff
            1 end
        """))
        assertTrue("once" in refused("""
            1 tap
            features 0x11fdff
            2 end
        """))
        assertTrue("hex" in refused("""
            features 1179135
            1 end
        """))
    }
}
