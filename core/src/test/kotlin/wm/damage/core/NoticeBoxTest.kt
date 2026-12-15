package wm.damage.core

import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.Notifications
import wm.damage.core.windows.music.MediaServer

/**
 * Review round 9 (2026-09-02, the second whole-codebase pass).
 *
 * [notificationSourceNeverOverprintsTheQueueBadge] is a REGRESSION test: it
 * fails against the code as it stood (504 px of the badge/clock cell changed
 * with a longer source), because the box drew `n.source` unbounded and every
 * internal source — "DAMAGE · compositor" and friends — is longer than the
 * room before the `+N` badge. Its cell follows the header's layout (POP P7w:
 * the badge beside the time; POP P7wF: the time gives way, then a cut).
 *
 * [mediaServerServesTheExactRequestedRange] pins a CONTRACT rather than
 * catching a live defect: the old implementation seeked with a `skip()` loop
 * that breaks on a short skip and would then have streamed from the wrong
 * offset under its own `Content-Range` header. `ChannelInputStream.skip`
 * happens to seek fully for a regular file, so the old code passed this test
 * too — the defect was latent. The test stays because "the bytes you asked
 * for are the bytes you get" is worth pinning under whichever implementation
 * sits beneath it.
 */
class NoticeBoxTest {

    /** Everything but the source held identical, so any pixel difference in
     *  the badge/clock cell is the source overprinting it. */
    private fun renderNoticeBox(source: String): Pair<Gray8, Rect> {
        val n = Notifications(FakeText())
        val l = Layout()
        n.post(Notifications.Notice(source, "t1", "the body", "14:32"), l)
        n.post(Notifications.Notice("SMS · SECOND", "t2", "the body", "14:32"), l)  // one queued: the badge draws
        repeat(6) { n.stepUnfurl(l, silent = false) }                                // unfurl to full
        val g = Gray8(Geometry.PANEL_W, Geometry.PANEL_H)
        val box = n.paint(g, l, silent = false)!!
        return g to box
    }

    /** The pixels of the header's band from [x0] to the box's right edge that differ between [a] and [b]. */
    private fun differ(a: Gray8, b: Gray8, box: Rect, x0: Int): Int {
        var diff = 0
        for (y in box.y until minOf(box.y + 20, box.bottom)) for (x in x0 until box.right) if (a[x, y] != b[x, y]) diff++
        return diff
    }

    /** With [FakeText] (8 px a character) the badge `+1` is 16 px and the time `14:32` 40 px; the time stands 8 px in from the box's
     *  right, 6 px between the words, the badge and the time. POP P7w moved the badge from the box's middle to beside the time, and
     *  POP P7wF (D249) gives the time's place to the badge when the source does not fit beside both, then cuts the source with the
     *  mark: so the cell is the badge's (and the time's) in the form drawn, each compared with a header of the same form. */
    @Test
    fun notificationSourceNeverOverprintsTheQueueBadge() {
        // form 1: a source that ends 12 px short of the badge, against a short one — the badge and the time unchanged
        val (near, box) = renderNoticeBox("DAMAGE · compositor")
        val (short, _) = renderNoticeBox("SMS · A")
        assertTrue(box.w > 0 && box.h > 0)
        val besideTime = box.right - 8 - 40 - 6 - 16
        var diff = differ(near, short, box, besideTime - 6)
        assertEquals(0, diff, "$diff px of the queue badge / clock cell changed with a longer " +
            "source — the source line is not being fitted to the room before them")
        // form 4: a source wider than the box, against one of the same width that inks nothing (FakeText draws no space) — the
        // same form, so the badge at the right in both, and no ink of the source's in its cell
        val (long, _) = renderNoticeBox("DAMAGE · compositor · a source far longer than its cell")
        val (blank, _) = renderNoticeBox("DAMAGE · " + " ".repeat("compositor · a source far longer than its cell".length))
        diff = differ(long, blank, box, box.right - 8 - 16 - 6)
        assertEquals(0, diff, "$diff px of the queue badge's cell changed with a source too long for the header — " +
            "the source is not cut to the room before the badge")
    }

    /** POP P7wF (D249, form 3): a source too long to stand beside the badge and the time, but not beside the badge alone, is drawn
     *  whole with the badge at the right — the time gives way before a source is cut. With [FakeText]: 22 characters, 176 px, past
     *  the 164 px beside both and inside the 210 px beside the badge. Red on `37782d78` (the header raised there). */
    @Test
    fun aSourceThatFitsWhenTheTimeGivesWayIsDrawnWhole_P7wF() {
        val (g, box) = renderNoticeBox("DAMAGE · " + "a".repeat(22))
        // the header's rows, above its rule (FakeText inks 10 rows from 2 under the line's top; the band is 16 px)
        fun inked(x0: Int, x1: Int) = (x0 until x1).any { x -> (box.y until box.y + 16).any { y -> g[x, y] != 0 } }
        assertTrue(inked(box.x + 8 + 21 * 8, box.x + 8 + 22 * 8 - 2), "the source's last character is drawn: the source is whole")
        assertTrue(!inked(box.right - 8 - 40, box.right - 8 - 16 - 6), "the time gave way: no ink between the source's end and the badge")
        assertTrue(inked(box.right - 8 - 16, box.right - 8), "the badge stands at the right")
    }

    @Test
    fun mediaServerServesTheExactRequestedRange() {
        val tmp = Files.createTempDirectory("damage-r9-media")
        try {
            val body = ByteArray(300_000) { (it * 31 % 251).toByte() }
            val f = tmp.resolve("track.opus")
            Files.write(f, body)
            val port = ServerSocket(0).use { it.localPort }
            val srv = MediaServer(port, "tok") { _, _ -> f to "audio/ogg" }
            srv.start()
            try {
                val first = 123_457L                       // deliberately not a block boundary
                val last = 250_000L
                val (code, got) = httpRange(port, "/track/7?token=tok", first, last)
                assertEquals("206", code, "a Range request must answer 206")
                assertEquals((last - first + 1).toInt(), got.size, "wrong body length")
                assertTrue(got.contentEquals(body.copyOfRange(first.toInt(), (last + 1).toInt())),
                    "the served bytes are not the requested range — the endpoint streamed from " +
                        "the wrong offset under its own Content-Range header")
            } finally {
                srv.close()
            }
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    /** Minimal HTTP/1.1 client: the status code and the raw body. */
    private fun httpRange(port: Int, target: String, first: Long, last: Long): Pair<String, ByteArray> =
        java.net.Socket("127.0.0.1", port).use { s ->
            s.getOutputStream().write("GET $target HTTP/1.1\r\nHost: x\r\nRange: bytes=$first-$last\r\n\r\n"
                .toByteArray(Charsets.ISO_8859_1))
            s.getOutputStream().flush()
            val all = s.getInputStream().readBytes()
            val sep = indexOfCrLfCrLf(all)
            assertTrue(sep >= 0, "no header/body separator in the answer")
            String(all, 0, sep, Charsets.ISO_8859_1).split(' ')[1] to all.copyOfRange(sep + 4, all.size)
        }

    private fun indexOfCrLfCrLf(b: ByteArray): Int {
        for (i in 0..b.size - 4) {
            if (b[i] == 13.toByte() && b[i + 1] == 10.toByte() &&
                b[i + 2] == 13.toByte() && b[i + 3] == 10.toByte()) return i
        }
        return -1
    }
}
