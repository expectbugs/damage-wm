package wm.damage.desktop

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * POP P7: `desktop --popover-check DIR`. Context for the reader: Adam's own glasses on his own firmware fork; the tool opens
 * every popover box on the simulator and prices what each gesture sends. Run once, through `main` itself with the home
 * directory an empty one (the motion check's form): it exits 0 with ALL HOLD where every case's `POPOVER.md` §3.9 bound
 * holds, else 1 with the count (a FAILED line is a finding of the stage's report, not a red of this test); it reads and writes nothing under the home directory but the JDK's font cache (the config is never touched); DIR
 * holds the table and nothing else; the table has one line per case, in order, and no time and no path. The table is
 * printed: the stage's figures are read from this run.
 */
class PopoverCheckTest {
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
        try {
            val table = Files.readString(dir.resolve(PopoverCheck.TABLE))
            println(table)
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
            assertTrue(cases.all { it.endsWith(" · held") || it.endsWith(" · no bound in §3.9") || "· FAILED: " in it }, cases.toString())
            assertTrue(cases.none { Regex("""\d:\d\d""").containsMatchIn(it) } && dir.toString() !in table && home.toString() !in table,
                "the table holds no time and no path")
        } finally { home.toFile().deleteRecursively(); dir.toFile().deleteRecursively() }
    }
}
