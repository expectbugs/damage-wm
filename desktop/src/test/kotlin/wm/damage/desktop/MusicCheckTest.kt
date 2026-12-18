package wm.damage.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `--music-check`'s legacy cache line: a count over the whole library, not a draw. Made-up cache names against a
 * temporary directory of made-up files; nothing reads his library, his database or the real cache.
 */
class MusicCheckTest {

    @Test
    fun someTracksMap_isAPassAtAnyShare() {
        val dir = Files.createTempDirectory("music-check-legacy")
        try {
            for (n in listOf("1-1700000000000-0a1b2c3d.opus", "7-1700000000001-deadbeef.opus", "a-file-no-track-names.opus"))
                Files.writeString(dir.resolve(n), "x")
            Files.createDirectories(dir.resolve("a-subdirectory"))
            // one in four maps: under the old draw's bar of three in four, and a pass here
            val c = MusicCheck.legacyCacheCount(listOf("1-1700000000000-0a1b2c3d.opus", "2-1700000000000-11111111.opus",
                "3-1700000000000-22222222.opus", "4-1700000000000-33333333.opus"), dir)
            assertEquals(1, c.mapped)
            assertEquals(4, c.tracks)
            assertEquals(3, c.files, "files only, the subdirectory aside")
            assertTrue(c.ok, c.line)
            assertTrue(c.line.startsWith("1 of 4 tracks map to an existing file"), c.line)
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test
    fun filesPresentAndNoneMap_isAFailure() {
        val dir = Files.createTempDirectory("music-check-legacy-none")
        try {
            Files.writeString(dir.resolve("9-1700000000000-99999999.opus"), "x")
            val c = MusicCheck.legacyCacheCount(listOf("1-1700000000000-0a1b2c3d.opus", "1-1700000000000-0a1b2c3d.flac"), dir)
            assertEquals(0, c.mapped)
            assertFalse(c.ok, c.line)
            assertTrue(c.line.startsWith("0 of 2 tracks map to an existing file"), c.line)
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test
    fun anAbsentOrEmptyDirectory_hasNothingToMap_andSaysWhich() {
        val tmp = Files.createTempDirectory("music-check-legacy-absent")
        try {
            val names = listOf("1-1700000000000-0a1b2c3d.opus")
            val absent = MusicCheck.legacyCacheCount(names, tmp.resolve("absent"))
            assertTrue(absent.ok, absent.line)
            assertTrue("absent" in absent.line, absent.line)
            val empty = Files.createDirectories(tmp.resolve("empty"))
            Files.createDirectories(empty.resolve("only-a-subdirectory"))
            val none = MusicCheck.legacyCacheCount(names, empty)
            assertTrue(none.ok, none.line)
            assertTrue("holds no file" in none.line, none.line)
        } finally { tmp.toFile().deleteRecursively() }
    }
}
