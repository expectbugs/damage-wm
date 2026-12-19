package wm.damage.desktop

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.motion.TestPrograms

/**
 * Build C1, package D3b (decision A.15): `desktop --motion-check DIR`. Context for the reader: Adam's own glasses on
 * his own firmware fork; the tool plays the feel session's test programs on the simulator and writes a strip per
 * program. These pins: it exits 0 and writes exactly one strip (and its text) per test program, each strip one frame
 * per step; a build without the engine is a failure, not a quiet strip; and run through `main` it reads and writes
 * nothing under the home directory (the config is never touched) and writes only into DIR.
 */
class MotionCheckTest {
    private fun files(dir: Path): List<String> = Files.list(dir).use { s -> s.map { it.fileName.toString() }.sorted().toList() }
    /** Build C3 (DP2): the transitions' strips beside the test programs' and the notice box's (K1-4a). */
    private val expected = (TestPrograms.NAMES + listOf("popup-timer", "popup-fade", "popup-slide") + MotionCheck.TRANSITION_NAMES)
        .flatMap { listOf("$it.png", "$it.txt") }.sorted()

    @Test
    fun theMotionCheckWritesOneStripPerProgramAndEveryProgramHolds_A15() {
        val dir = Files.createTempDirectory("damage-motion-check")
        try {
            val out = ByteArrayOutputStream()
            assertEquals(0, MotionCheck.run(dir, out = PrintStream(out, true)), out.toString())
            assertTrue("ALL HOLD" in out.toString(), out.toString())
            assertEquals(expected, files(dir).filter { !it.startsWith("scroll-") && !it.startsWith("wheel-") && !it.startsWith("music-") }, "one strip and one text per test program and per transition, nothing else")
            // Music's stage S: Scope's lane, one strip and text per scene, each holding
            val scenes = wm.damage.core.windows.music.ScopeRehearsal.scenes().map { "music-scope-${it.name}" } +
                wm.damage.core.windows.music.WipeRehearsal.scenes(AwtText()).map { "music-wipe-${it.name}" } +         // stage W: the lyric Wipe's
                wm.damage.core.windows.music.BarsRehearsal.scenes().map { if (it.mirror || it.meter || it.pulse || it.depth || it.ring || it.rain) "music-${it.name}" else "music-bars-${it.name}" }   // MUS-V1a's twelve, MUS-V1b's seven, MUS-V1c's eight, Depth spectrum's ten, the rain's eight, the speaker ring's nine
            assertEquals(scenes.flatMap { listOf("$it.png", "$it.txt") }.sorted(), files(dir).filter { it.startsWith("music-") }, "Scope's, the Wipe's and the bars' strips")
            for (n in scenes) assertTrue("checks: all hold" in Files.readString(dir.resolve("$n.txt")), "$n:\n${Files.readString(dir.resolve("$n.txt"))}")
            // C3 DW-0: the wheel's notches (d 0 and 8, n 3, 5 and 9, down, up and both wraps) and his burst, each holding
            assertEquals(2 * 3 * 4 + 1, files(dir).count { it.startsWith("wheel-") && it.endsWith(".png") }, "the wheel's strips: ${files(dir).filter { it.startsWith("wheel-") }}")
            for (f in files(dir).filter { it.startsWith("wheel-") && it.endsWith(".txt") && it != "wheel-staging.txt" })
                assertTrue("checks: all hold" in Files.readString(dir.resolve(f)), "$f:\n${Files.readString(dir.resolve(f))}")
            // K1-1: each Scroll effect's notches (both ways at four heights, the wrap at the two that wrap) as strips; C3 FF:
            // and the same at stage 5 (the fast path's fit; the wrap a ring fire at the two that wrap). C3 DM-1: six effects —
            // Crush and Flip at stage 5 in version 2 (`scroll-<crush|flip>-h<H>-s5-…`), at stage 4 their fallbacks. C3 X1DM1: and
            // his sequences at 352, stage 5 — a burst for six effects, the fast three for Depth and Crush (C3 X2DM1a: at 120 and
            // at 45 ticks). C3 DM-2a: seven effects, Matrix at stage 5 in version 2 (at stage 4 Depth), its burst beside the six.
            // C3 DM-2b: eight, Scramble the same as Matrix
            val effects = 8
            val bursts = listOf("none", "depth", "slide", "fall", "crush", "flip", "scramble", "matrix").map { "scroll-$it-h352-s5-burst" } +
                listOf("depth", "crush").flatMap { listOf("scroll-$it-h352-s5-fast", "scroll-$it-h352-s5-fast45") }
            // C4 K3F, K4d: and at stage 6, Main on text rows, the six effects that play on them
            val bursts6 = listOf("none", "depth", "slide", "fall", "scramble", "matrix").map { "scroll-$it-h352-s6-burst" } + listOf("scroll-depth-h352-s6-fast", "scroll-depth-h352-s6-fast45")
            // and the bursts with Trails (`FIRMWARE.md` §14.9) where the pans are version 2, each drawn with the decay
            val burstsT = listOf("crush", "flip", "scramble", "matrix").map { "scroll-$it-h352-s5-burst-trails" } +
                listOf("none", "depth", "slide", "fall", "scramble", "matrix").map { "scroll-$it-h352-s6-burst-trails" }
            for (b in burstsT) Files.readString(dir.resolve("$b.txt")).let { assertTrue("with Trails, decay (10, 1)" in it && "checks: all hold" in it, "$b:\n$it") }
            // each effect at each stage: the notch both ways at the four heights and the wrap both ways at the two that wrap
            assertEquals(2 * effects * (4 * 2 + 2 * 2) + bursts.size + bursts6.size + burstsT.size, files(dir).count { it.startsWith("scroll-") && !it.startsWith("scroll-list-") && it.endsWith(".png") }, "the scroll strips: ${files(dir).filter { it.startsWith("scroll-") }}")
            // K1-2 stage 2: a window's list in the window form — None, Depth, Slide and Fall at the four heights, the notch from
            // the middle row down and up — beside its staging table; C4 K4b, K4d: and on text rows at stage 6, Scramble and Matrix among them
            val lists = (listOf("none", "depth", "slide", "fall") + listOf("none", "depth", "slide", "fall", "scramble", "matrix").map { "rows-$it" })
                .flatMap { e -> listOf(288, 352, 416, 480).flatMap { h -> listOf("down", "up").map { "scroll-list-$e-h$h-$it" } } }
            assertEquals(lists.sorted(), files(dir).filter { it.startsWith("scroll-list-") && it.endsWith(".png") }.map { it.removeSuffix(".png") }, "the window list's strips")
            for (n in lists) assertTrue("checks: all hold" in Files.readString(dir.resolve("$n.txt")), "$n:\n${Files.readString(dir.resolve("$n.txt"))}")
            assertTrue(Files.exists(dir.resolve("scroll-list-staging.txt")), "scroll-list-staging.txt")
            assertEquals(effects * (4 * 2 + 2 * 2) + bursts.size + burstsT.count { "-s5-" in it }, files(dir).count { Regex("""scroll-\w+-h\d+-s5-.*\.png""").matches(it) }, "the stage-5 scroll strips: ${files(dir).filter { "-s5-" in it }}")
            for (e in listOf("crush", "flip", "scramble", "matrix")) for (h in listOf(288, 352, 416, 480)) for (n in listOf("down", "up"))
                assertTrue(Files.exists(dir.resolve("scroll-$e-h$h-s5-$n.png")), "scroll-$e-h$h-s5-$n.png")
            for (b in bursts + bursts6) assertTrue(Files.exists(dir.resolve("$b.png")) && Files.exists(dir.resolve("$b.txt")), "$b.png and $b.txt")
            for (f in files(dir).filter { it.startsWith("scroll-") && it.endsWith(".txt") && !it.endsWith("staging.txt") })
                assertTrue("checks: all hold" in Files.readString(dir.resolve(f)), "$f:\n${Files.readString(dir.resolve(f))}")
            for (name in MotionCheck.TRANSITION_NAMES) {
                val txt = Files.readString(dir.resolve("$name.txt"))
                assertTrue("checks: the in half lands the arriving frame" in txt && "FAILED" !in txt, "$name:\n$txt")
            }
            for (name in TestPrograms.NAMES) {
                val steps = TestPrograms.build(name, 160 * 1024)!!.program.T
                val txt = Files.readString(dir.resolve("$name.txt"))
                assertEquals(steps + 1, Regex("""(?m)^  frame \d+ """).findAll(txt).count(), "$name: the frame before the PLAY and one per step:\n$txt")
                assertTrue("checks: every message taken" in txt && "FAILED" !in txt, "$name:\n$txt")
                val img = ImageIO.read(dir.resolve("$name.png").toFile())
                assertTrue(img.width > 100 && img.height > 100, "$name: a strip of ${img.width}x${img.height}")
            }
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test
    fun aBuildWithoutTheEngineFailsEveryProgram_A15() {
        val dir = Files.createTempDirectory("damage-motion-check-0x7f")
        try {
            val out = ByteArrayOutputStream()
            assertEquals(1, MotionCheck.run(dir, features = 0x7f, out = PrintStream(out, true), scroll = false), out.toString())
            for (name in TestPrograms.NAMES) assertTrue(Regex("""(?m)^  - $name: (LEFT|RIGHT) refused the PLAY""").containsMatchIn(out.toString()),
                "$name's refused PLAY is named:\n$out")
        } finally { dir.toFile().deleteRecursively() }
    }

    /** A.15's bounds through `main` itself: with the home directory an empty one, `--motion-check DIR` leaves it empty
     *  — `Config.load()` would have written `~/.damage/config.json` there — and DIR holds the strips and nothing else. */
    @Test
    fun throughMainItTouchesNothingUnderHomeAndWritesOnlyIntoDir_A15() {
        val home = Files.createTempDirectory("damage-motion-home")
        val dir = Files.createTempDirectory("damage-motion-dir")
        val wasHome = System.getProperty("user.home")
        val wasHeadless = System.getProperty("java.awt.headless")
        try {
            System.setProperty("user.home", home.toString())
            // MUS-V1aF (review b 8): the returning form — a red check is this test's failure, not the end of the test process
            val out = java.io.ByteArrayOutputStream(); val was = System.out
            val status = try { System.setOut(PrintStream(out, true)); desktopMain(arrayOf("--motion-check", dir.toString())) } finally { System.setOut(was) }
            assertEquals(0, status, "--motion-check through main: ${out.toString().lines().filter { "FAILURE" in it || it.startsWith("  - ") }.take(20)}")
        } finally {
            System.setProperty("user.home", wasHome)
            if (wasHeadless == null) System.clearProperty("java.awt.headless") else System.setProperty("java.awt.headless", wasHeadless)
        }
        try {
            // K1-1: the scroll section draws Main's rows with the desktop's faces (AWT), and the JDK writes its font
            // configuration cache under user.home (`.java/fonts/<version>/fcinfo*.properties`) the first time; that is the
            // JDK's, not Damage's — nothing else may be there (the config, `~/.damage`, above all)
            // every path under home, directories included (an empty `~/.damage/` fails), is `.java`, `.java/fonts` or below it
            val under = Files.walk(home).use { s -> s.filter { it != home }.map { home.relativize(it).toString() }.toList() }
            assertTrue(under.all { it == ".java" || it == ".java/fonts" || it.startsWith(".java/fonts/") },
                "nothing under the home directory but the JDK's font cache: $under")
            assertEquals(expected, files(dir).filter { !it.startsWith("scroll-") && !it.startsWith("wheel-") && !it.startsWith("music-") }, "the strips in DIR, nothing else (and the scroll, wheel and Scope strips)")
            assertTrue(files(dir).any { it.startsWith("scroll-") }, "the scroll strips in DIR")
        } finally { home.toFile().deleteRecursively(); dir.toFile().deleteRecursively() }
    }
}
