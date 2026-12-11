package wm.damage.desktop

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Files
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
}
