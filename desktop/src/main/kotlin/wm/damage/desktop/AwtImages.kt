package wm.damage.desktop

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import wm.damage.core.gfx.ImageDecoder
import wm.damage.core.util.Log

/**
 * Desktop ImageDecoder over ImageIO (2026-08-31, Reader ebook images):
 * PNG/JPEG/GIF/BMP -> 8-bit luminance, alpha premultiplied toward black
 * (transparent = unlit, which is what the additive panel means by
 * background). Failures return null — the Reader shows a loud placeholder.
 */
class AwtImages : ImageDecoder {
    override fun size(bytes: ByteArray): ImageDecoder.Size? = try {
        javax.imageio.stream.MemoryCacheImageInputStream(ByteArrayInputStream(bytes)).use { s ->
            val r = ImageIO.getImageReaders(s).asSequence().firstOrNull()
            if (r == null) null
            else try {
                r.setInput(s, true, true)
                ImageDecoder.Size(r.getWidth(0), r.getHeight(0)).takeIf { it.w > 0 && it.h > 0 }
            } finally { r.dispose() }
        }
    } catch (e: Exception) {
        Log.w("images", "no size read: ${e.message}")
        null
    }

    override fun decode(bytes: ByteArray): ImageDecoder.Decoded? = try {
        val im = ImageIO.read(ByteArrayInputStream(bytes))
        if (im == null || im.width <= 0 || im.height <= 0) null
        else grayOf(im, under = 0)
    } catch (e: Exception) {
        Log.w("images", "decode failed: ${e.message}")
        null
    }
}

/** [im] as 8-bit luminance (0.299 R + 0.587 G + 0.114 B), each pixel's alpha laid over the gray [under]: 0 for a book's
 *  picture (transparent is unlit, the additive panel's background), 255 for a card's (POP P6dF: transparent is the page,
 *  which the page rule then draws dark). Read a row at a time. */
internal fun grayOf(im: BufferedImage, under: Int): ImageDecoder.Decoded {
    val w = im.width
    val h = im.height
    val gray = ByteArray(w * h)
    val row = IntArray(w)
    for (y in 0 until h) {
        im.getRGB(0, y, w, 1, row, 0, w)
        for (x in 0 until w) {
            val c = row[x]
            val a = (c ushr 24) and 0xFF
            val lum = (((c ushr 16) and 0xFF) * 299 + ((c ushr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
            gray[y * w + x] = ((lum * a + under * (255 - a)) / 255).toByte()
        }
    }
    return ImageDecoder.Decoded(w, h, gray)
}
