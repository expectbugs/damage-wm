package wm.damage.desktop

import java.awt.image.BufferedImage
import java.io.RandomAccessFile
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import wm.damage.core.app.DeckRefused
import wm.damage.core.windows.feed.Strips

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P6d (D217 ruling 4): a card's picture as the PC's door makes it — fitted inside the card's 304 by 192, never made larger,
 * in 16 grays; what is not a picture it can read, or is over the bound, refused in words. Over made-up pictures in a temp
 * directory; nothing else is read.
 */
class DeckPicturesTest {
    private val dir = Files.createTempDirectory("damage-deck-pictures")

    @AfterTest
    fun cleanUp() { dir.toFile().deleteRecursively() }

    private fun png(name: String, w: Int, h: Int): String {
        val im = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h) for (x in 0 until w) { val v = (x * 255 / w + y * 64 / h).coerceAtMost(255); im.setRGB(x, y, (v shl 16) or (v shl 8) or v) }
        val f = dir.resolve(name)
        check(ImageIO.write(im, "png", f.toFile()))
        return f.toString()
    }

    private fun refused(path: String): String = assertFailsWith<DeckRefused> { DeckPictures.rendition(path) }.reasons.single()

    @Test
    fun aPictureIsFittedInsideTheCardAndWhatIsNotOneIsRefusedInWords_P6d() {
        for ((wh, want) in listOf((1200 to 400) to (304 to 100), (300 to 900) to (64 to 192), (40 to 20) to (40 to 20))) {
            val s = DeckPictures.rendition(png("p${wh.first}.png", wh.first, wh.second))
            assertEquals(want, s.w to s.h, "a ${wh.first} x ${wh.second} picture on the card")
            assertEquals(16, s.levels)
            assertTrue(Strips.ink(s) > 0.3, "drawn, not blank")
        }
        val text = dir.resolve("notes.txt").also { Files.writeString(it, "not a picture") }.toString()
        assertEquals("the image $text is not a picture this PC reads (PNG, JPEG, GIF or BMP)", refused(text))
        assertEquals("the image $dir is not a file on this PC", refused(dir.toString()))
        assertEquals("the image $dir/gone.png is not a file on this PC", refused("$dir/gone.png"))
        val big = dir.resolve("big.png").also { f -> RandomAccessFile(f.toFile(), "rw").use { it.setLength(DeckPictures.MAX_BYTES + 1) } }.toString()
        assertEquals("the image $big is 32.0 MiB; a card's picture is read up to 32 MiB: send a smaller copy", refused(big))
        val thin = png("thin.png", 3, 1000)
        assertEquals("the image $thin is 3 x 1000: too narrow to draw on a card", refused(thin))
    }

    /** POP P6dF (the review's 5): a file the PC may not read is refused in words, not answered "send it again". */
    @Test
    fun aFileThePcMayNotReadIsRefusedInWords_P6dF() {
        val locked = png("locked.png", 40, 20)
        Files.setPosixFilePermissions(java.nio.file.Path.of(locked), emptySet())
        assertEquals("the image $locked is not readable by the PC's service (its permissions): send a copy it can read", refused(locked))
    }

    /** POP P6dF (the review's 6): a picture on a transparent ground is read over white, so a diagram's black lines are drawn
     *  light on dark by the page rule — never black on black. */
    @Test
    fun aTransparentGroundReadsAsWhite_P6dF() {
        val im = BufferedImage(200, 100, BufferedImage.TYPE_INT_ARGB)                 // transparent throughout
        val black = 0xFF000000.toInt()
        for (x in 0 until 200) for (y in 49..50) im.setRGB(x, y, black)
        for (y in 0 until 100) for (x in 99..100) im.setRGB(x, y, black)
        val f = dir.resolve("diagram.png")
        check(ImageIO.write(im, "png", f.toFile()))
        val s = DeckPictures.rendition(f.toString())
        val ink = Strips.ink(s)
        assertTrue(s.inverted && ink > 0.01 && ink < 0.2, "a transparent ground is the page, drawn dark, its lines light: inverted ${s.inverted}, ink $ink")
    }
}
