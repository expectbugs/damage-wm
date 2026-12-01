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
    }

    @Test
    fun everyLineThatCannotRunStopsTheRunBeforeItStarts() {
        assertTrue("unknown verb" in refused("0 wiggle\n1 end"))
        assertTrue("backwards" in refused("2 tap\n1 tap\n3 end"))
        assertTrue("past the beat list" in refused("b61 tap\nb62 end"))
        assertTrue("past the beat list" in refused("b58 down x4 /1b\n31 end"), "a repeat past the last beat")
        assertTrue("past the beat list" in refused("b0 tap\n1 end"))
        assertTrue("F2" in refused("@b2 tap\n3 end"))
        assertTrue("F2" in refused("1 open music\n3 end"))
        assertTrue("F2" in refused("1 cut lens.mp4 3.0\n3 end"))
        assertTrue("no `end`" in refused("1 tap"))
        assertTrue("after `end`" in refused("1 end\n2 tap"))
        assertTrue("after `end`" in refused("0 tap x3 /1\n1.5 end"), "a repeat after the end")
        assertTrue("needs a /STEP" in refused("0 tap x3\n5 end"))
        assertTrue("beat TIME" in refused("0 tap x3 /1b\n5 end"))
        assertTrue("neither seconds nor bN" in refused("-1 tap\n5 end"))
        assertTrue("height" in refused("height 300\n1 end"))
        assertTrue("once" in refused("1 tap\nheight 352\n2 end"))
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
}
