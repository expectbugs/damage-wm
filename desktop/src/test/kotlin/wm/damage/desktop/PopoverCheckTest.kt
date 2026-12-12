package wm.damage.desktop

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * POP P7: `desktop --popover-check DIR`. Context for the reader: Adam's own glasses on his own firmware fork; the tool opens
 * every popover box on the simulator and prices what each gesture sends. Run once, through `main` itself with the home
 * directory an empty one (the motion check's form): it exits 0 with ALL HOLD where every case's `POPOVER.md` §3.9 bound
 * holds, else 1 with the count; it reads and writes nothing under the home directory but the JDK's font cache (the config is never
 * touched); DIR holds the table and nothing else; the table has one line per case, in order, and no time and no path. POP P7G
 * (D256 rulings 1 and 3): a second run gives a byte-equal table, and the cases that FAILED are exactly [OPEN] — every one on
 * contract 2 with Cached text on — so a new failure is red here; ALL HOLD is asserted by the stage that cures them. The table is
 * printed: the stage's figures are read from this run.
 */
class PopoverCheckTest {
    /** POP P7G: the cases `--popover-check` says FAILED today, as `POP-P7G-built.md` lists them — the findings the next stage (P7c)
     *  cures, each going from this list with its cure. */
    private val OPEN = setOf(
        "c2 on h288 menu", "c2 on h352 menu", "c2 on h416 menu", "c2 on h480 menu",
        "c2 on h288 notice-rows", "c2 on h352 notice-rows", "c2 on h416 notice-rows", "c2 on h480 notice-rows",
        "c2 on h288 deck-long", "c2 on h416 deck-long", "c2 on h480 deck-long",
        "c2 on h288 ask-check", "c2 on h352 ask-check", "c2 on h416 ask-check", "c2 on h480 ask-check",
        "c2 on h288 card-ask", "c2 on h352 card-ask", "c2 on h416 card-ask", "c2 on h480 card-ask",
        "c2 on h416 deck-text", "c2 on h480 deck-text",
        "c2 on h480 card-files",
    )

    @Test
    fun throughMainEveryBoxIsPricedWithItsVerdictAndNothingButTheTableIsWritten_P7() {
        val home = Files.createTempDirectory("damage-popover-home")
        val dir = Files.createTempDirectory("damage-popover-dir")
        val wasHome = System.getProperty("user.home")
        val wasHeadless = System.getProperty("java.awt.headless")
        val out = ByteArrayOutputStream()
        val status = try {
            System.setProperty("user.home", home.toString())
            val was = System.out
            try { System.setOut(PrintStream(out, true)); desktopMain(arrayOf("--popover-check", dir.toString())) } finally { System.setOut(was) }
        } finally {
            System.setProperty("user.home", wasHome)
            if (wasHeadless == null) System.clearProperty("java.awt.headless") else System.setProperty("java.awt.headless", wasHeadless)
        }
        val dir2 = Files.createTempDirectory("damage-popover-dir2")
        try {
            val table = Files.readString(dir.resolve(PopoverCheck.TABLE))
            println(table)
            // POP P7G (the P7 review's item 2): two runs, byte-equal — the link's readout held, each flush priced whole
            PopoverCheck.run(dir2, PrintStream(OutputStream.nullOutputStream()))
            val again = Files.readString(dir2.resolve(PopoverCheck.TABLE))
            val moved = table.lines().zip(again.lines()).filter { (a, b) -> a != b }
            assertEquals(table, again, "two runs give byte-equal tables: ${moved.size} lines differ, the first ${moved.take(3)}")
            val failed = table.lines().filter { "· FAILED: " in it }
            // the tool's own contract: exit 0 with ALL HOLD exactly when no case failed, else 1 with the count. A FAILED line is a
            // finding of the stage's report (its ruling 2: no bound loosened, no fixture left out), not a red of this test
            assertEquals(if (failed.isEmpty()) 0 else 1, status, "--popover-check through main: ${out.toString().lines().takeLast(5)}")
            assertTrue(if (failed.isEmpty()) "popover-check: ALL HOLD" in table else Regex("""popover-check: \d+ FAILURE""").containsMatchIn(table),
                table.lines().takeLast(5).toString())
            val under = Files.walk(home).use { s -> s.filter { it != home }.map { home.relativize(it).toString() }.toList() }
            assertTrue(under.all { it == ".java" || it == ".java/fonts" || it.startsWith(".java/fonts/") },
                "nothing under the home directory but the JDK's font cache: $under")
            assertEquals(listOf(PopoverCheck.TABLE), Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() }, "the table in DIR, nothing else")
            val keys = PopoverCheck.caseKeys()
            val cases = table.lines().filter { l -> keys.any { l.startsWith(it) } }
            assertEquals(keys, cases.map { l -> keys.first { l.startsWith(it) } }, "one line per case, in order")
            assertTrue(cases.all { it.endsWith(" · held") || it.endsWith(" · no bound in §3.9") || it.endsWith(" · not judged: contract 1") ||
                "· FAILED: " in it }, cases.toString())
            assertTrue(cases.all { l -> (l.startsWith("c2 on ") && !l.endsWith(" · no bound in §3.9") && !l.endsWith(" · not judged: contract 1")) ||
                (!l.startsWith("c2 on ") && !l.endsWith(" · held") && "· FAILED: " !in l) }, "judged on contract 2 with Cached text on, and only there")
            val failedCases = failed.map { l -> keys.first { l.startsWith(it) }.trim().replace(Regex(" +"), " ") }
            assertEquals(OPEN.sorted(), failedCases.sorted(), "the FAILED cases are exactly the open findings: ${failed.map { it.substringAfter("· FAILED: ") }}")
            assertTrue(cases.none { Regex("""\d:\d\d""").containsMatchIn(it) } && dir.toString() !in table && home.toString() !in table,
                "the table holds no time and no path")
        } finally { home.toFile().deleteRecursively(); dir.toFile().deleteRecursively(); dir2.toFile().deleteRecursively() }
    }

    /**
     * POP P7H: a message on the loop behind one of the rig's asks is asked again, never read as an answer. A settled shell's
     * loop still takes messages (measured: a transport event about every 60 ms, the 5-s idle tick, Main's rest tick, a save);
     * an ask that meets one is answered null by `Shell.sampleIdle` (not idle), and the box's sample read that null as "no
     * box": 4 tool runs of 40 under a landing's load stopped there (`POP-P7H-built.md`). Forced here on every
     * sample's first ask — the loop held, the ask queued, the shell's own idle tick put behind it, the loop let go — and the
     * forced run's table is the plain run's, byte for byte. Watched red on 491885b6 with the seam alone: "FAILED to run:
     * IllegalStateException: confirm-1: no sample of the box's rect".
     */
    @Test
    fun aMessageBehindAnAskIsAskedAgainAndTheTableIsTheSame_P7H() {
        val only = setOf("notice-rows", "confirm-1", "deck-row", "card-files")
        val configs = listOf(2 to true)
        val plain = Files.createTempDirectory("damage-popover-p7h-plain")
        val forced = Files.createTempDirectory("damage-popover-p7h-forced")
        var hold: CountDownLatch? = null           // the seam is called from the rig's own thread, one ask at a time
        var behind = 0
        var boxes = 0
        val tick = PopoverCheck.AtAsk { shell, what, attempt, posted ->
            if (attempt == 1) {
                if (!posted) CountDownLatch(1).let { l -> hold = l; shell.services.runOnShell { l.await() } }   // the loop held
                else {
                    shell.postIdleTick()                                  // the shell's own tick, behind the ask
                    hold!!.countDown()
                    behind++
                    if (what.endsWith("the box's rect")) boxes++
                }
            }
        }
        try {
            val none = PrintStream(OutputStream.nullOutputStream())
            PopoverCheck.run(plain, none, only = only, configs = configs)
            PopoverCheck.run(forced, none, only = only, configs = configs, atAsk = tick)
            val a = Files.readString(plain.resolve(PopoverCheck.TABLE))
            val b = Files.readString(forced.resolve(PopoverCheck.TABLE))
            println(b)
            assertTrue("FAILED to run" !in a, "the plain run: ${a.lines().takeLast(3)}")
            assertTrue("FAILED to run" !in b, "a message behind each first ask: ${b.lines().takeLast(3)}")
            assertTrue(boxes >= 3 * 4 * 2, "a message behind each box's first ask: $boxes, behind every first ask: $behind")
            val moved = a.lines().zip(b.lines()).filter { (x, y) -> x != y }
            assertEquals(a, b, "a message behind each first ask leaves the table as it was: ${moved.size} lines differ, the first ${moved.take(2)}")
        } finally { plain.toFile().deleteRecursively(); forced.toFile().deleteRecursively() }
    }
}
