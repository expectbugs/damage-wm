package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import wm.damage.core.windows.files.LocalFilesProvider

/** A content read in chunks never splits a UTF-8 character. */
class ReadTextUtf8Test {
    /** Stage OP: the "Open on PC" of every real provider here — a test opens nothing on the PC. */
    @get:Rule val pc = NoPcOpen()

    // ------------------------------------------------------------ Fi#2: UTF-8 seam

    @Test
    fun readTextNeverSplitsAUtf8Character(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-utf8")
        try {
            val p = LocalFilesProvider(tmp.resolve("b"), tmp.resolve("t"), opener = pc, decoder = null,
                mountsFile = tmp.resolve("nm"))
            // 3-byte chars (€, U+20AC): any maxBytes not divisible by 3 lands
            // mid-character without the boundary trim
            val content = "€".repeat(2000)                       // 6000 bytes
            val f = tmp.resolve("euro.txt")
            Files.writeString(f, content)
            var off = 0L
            val sb = StringBuilder()
            var guard = 0
            while (true) {
                val c = p.readText(f.toString(), off, 1000)      // 1000 % 3 != 0
                assertFalse(c.text.contains('�'),
                    "a chunk seam produced a replacement char at offset $off")
                sb.append(c.text)
                assertTrue(c.bytesRead > 0, "progress at offset $off")
                off += c.bytesRead
                if (!c.more) break
                assertTrue(guard++ < 50, "chunking runs away")
            }
            assertEquals(content, sb.toString(), "reassembled text differs from the file")
            assertEquals(6000L, off, "consumed byte count drifted")

            // R2#1: a COMPLETE 4-byte character ending exactly at the chunk
            // boundary — the cap-3 walk stripped its continuations and left
            // the bare lead (four replacement chars across the seam)
            val emoji = "😀"                                      // U+1F600, 4 bytes
            val f4 = tmp.resolve("emoji.txt")
            Files.writeString(f4, emoji.repeat(500))              // 2000 bytes
            var off4 = 0L
            val sb4 = StringBuilder()
            var g4 = 0
            while (true) {
                val c = p.readText(f4.toString(), off4, 100)      // 100 % 4 == 0: boundary case
                assertFalse(c.text.contains('�'),
                    "a 4-byte char at the seam was mangled at offset $off4")
                sb4.append(c.text)
                off4 += c.bytesRead
                if (!c.more) break
                assertTrue(g4++ < 50, "4-byte chunking runs away")
            }
            assertEquals(emoji.repeat(500), sb4.toString(), "4-byte reassembly differs")

            // R2#2's provider side: invalid bytes must advance by what was
            // READ, not by the re-encoded (inflated) size — bytesRead is the
            // contract the window now trusts
            val junk = ByteArray(300) { 0x80.toByte() }           // bare continuations
            val fj = tmp.resolve("junk.bin")
            Files.write(fj, junk)
            var offJ = 0L
            var gJ = 0
            while (true) {
                val c = p.readText(fj.toString(), offJ, 64)
                assertTrue(c.bytesRead > 0, "junk read makes progress at $offJ")
                offJ += c.bytesRead
                assertTrue(offJ <= 300, "offset drifted past EOF (was the re-encode bug)")
                if (!c.more) break
                assertTrue(gJ++ < 50, "junk chunking runs away")
            }
            assertEquals(300L, offJ, "junk consumed byte count")
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }
}
