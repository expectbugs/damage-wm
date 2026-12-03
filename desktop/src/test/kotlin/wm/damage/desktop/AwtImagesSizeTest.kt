package wm.damage.desktop

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Context for the reader: Damage is Adam's own window manager for his own glasses. SCR S1b: the PC's decoder reads a
 *  picture's size from its header, and it is the size its decode gives — Reader's rows come from the first, its pixels from
 *  the second. The pictures are made here. */
class AwtImagesSizeTest {
    @Test
    fun theHeadersSizeIsTheDecodedPicturesSize() {
        for (format in listOf("png", "jpg", "gif", "bmp")) {
            val bytes = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(123, 45, BufferedImage.TYPE_INT_RGB), format, it) }.toByteArray()
            val s = assertNotNull(AwtImages().size(bytes), format)
            val d = assertNotNull(AwtImages().decode(bytes), format)
            assertEquals(123 to 45, s.w to s.h, format); assertEquals(d.w to d.h, s.w to s.h, format)
        }
        assertNull(AwtImages().size(byteArrayOf(1, 2, 3, 4)), "no picture: no size")
    }
}
