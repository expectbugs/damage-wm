package wm.damage.core

import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.windows.music.MediaServer

/** The media server serves exactly the byte range a request names. */
class MediaServerRangeTest {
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
