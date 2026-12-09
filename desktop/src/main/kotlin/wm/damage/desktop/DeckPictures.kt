package wm.damage.desktop

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import wm.damage.core.app.Deck
import wm.damage.core.app.DeckRefused
import wm.damage.core.gfx.ImageDecoder
import wm.damage.core.windows.feed.LineArt
import wm.damage.core.windows.feed.Strip
import wm.damage.core.windows.feed.Strips

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P6d (D217 ruling 4): a card's picture as the PC's deck door makes it — the file an `image` block names, read ONCE at the
 * show (bounded, [MAX_BYTES]: over it, said in words and not read), decoded with ImageIO (read at a subsampling that keeps its
 * longer side under [MAX_SIDE], so a picture of a huge size never takes the PC's memory), its luminance as `AwtImages` reads
 * a book's pictures, and fitted inside the card's [Deck.PICTURE_W] by [Deck.PICTURE_H] in 16 grays with no dithering —
 * `Strips.prepare`, Feed's (a page that is mostly white drawn light on dark, as Feed draws one). Never made larger.
 * What the asker can fix is a [DeckRefused] in words; anything else is the PC's own failure.
 */
object DeckPictures {
    /** The most of a picture's file the door reads. */
    const val MAX_BYTES = 32L shl 20
    /** The longest side decoded; a larger picture is read subsampled to it. */
    const val MAX_SIDE = 4096

    fun rendition(path: String): Strip {
        val p = Path.of(path)
        if (!Files.isRegularFile(p)) throw DeckRefused(listOf("the image $path is not a file on this PC"))
        val size = Files.size(p)
        if (size > MAX_BYTES) throw DeckRefused(listOf("the image $path is ${mib(size)} MiB; a card's picture is read up to 32 MiB: send a smaller copy"))
        val bytes = Files.readAllBytes(p)
        if (bytes.size > MAX_BYTES) throw DeckRefused(listOf("the image $path grew past 32 MiB as it was read"))
        val d = try { decode(bytes) } catch (e: java.io.IOException) {
            throw DeckRefused(listOf("the image $path does not read as a picture (${e.message})"))
        } ?: throw DeckRefused(listOf("the image $path is not a picture this PC reads (PNG, JPEG, GIF or BMP)"))
        val width = minOf(Deck.PICTURE_W.toLong(), d.w.toLong(), d.w.toLong() * Deck.PICTURE_H / d.h).toInt()
        if (width < 4) throw DeckRefused(listOf("the image $path is ${d.w} x ${d.h}: too narrow to draw on a card"))
        val s = Strips.prepare(d, width, 16, LineArt.AUTO)
        check(s.w <= Deck.PICTURE_W && s.h <= Deck.PICTURE_H) { "a rendition of ${s.w} x ${s.h} from ${d.w} x ${d.h}" }
        return s
    }

    private fun mib(n: Long) = "%.1f".format(n / 1048576.0)

    private fun decode(bytes: ByteArray): ImageDecoder.Decoded? {
        val iis = ImageIO.createImageInputStream(ByteArrayInputStream(bytes)) ?: return null
        iis.use {
            val r = ImageIO.getImageReaders(iis).asSequence().firstOrNull() ?: return null
            try {
                r.input = iis
                val big = maxOf(r.getWidth(0), r.getHeight(0))
                val step = maxOf(1, (big + MAX_SIDE - 1) / MAX_SIDE)
                val im = r.read(0, r.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) }) ?: return null
                val w = im.width
                val h = im.height
                if (w <= 0 || h <= 0) return null
                val gray = ByteArray(w * h)
                val row = IntArray(w)
                for (y in 0 until h) {
                    im.getRGB(0, y, w, 1, row, 0, w)
                    for (x in 0 until w) {
                        val c = row[x]
                        val lum = (((c ushr 16) and 0xFF) * 299 + ((c ushr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
                        gray[y * w + x] = (lum * ((c ushr 24) and 0xFF) / 255).toByte()
                    }
                }
                return ImageDecoder.Decoded(w, h, gray)
            } finally {
                r.dispose()
            }
        }
    }
}
