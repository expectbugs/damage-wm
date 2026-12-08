package wm.damage.core

import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import wm.damage.core.comp.Compositor
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.gfx.Zl
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.RemoteTransportClient
import wm.damage.core.transport.RemoteTransportServer
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.TransportEvent
import wm.damage.core.transport.draw2
import wm.damage.core.wire.EvenHubMsg

/** HANDOFF.md §8.2 "the seam carries the mirror": over a loopback seam the
 *  client's mirror equals the server's sim after every flush, and the panel
 *  update precedes the flush's done message. */
class SeamMirrorTest {

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    /** 2026-09-15 review: the seam counted a v2 op's bytes (a mode-18 string, a mode-19 chunk) in the
     *  flush's blob but never copied them in, so the far end read zeros and every later op's bytes
     *  shifted; and it did not carry the contract-2 state, so a shell across it never drew with v2. */
    @Test
    fun theSeamCarriesContractTwoStateAndItsOpsBytes(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val port = freePort()
        // C4 K3F: a bit-12 build at ladder stage 6, whose session says so (`LinkState.rowsStage`)
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = 0x1dff }
        val inner = SimTransport(sim, scope, SimTransport.Timing(instant = true)).also { it.devProbe("c1", "6") }
        val server = RemoteTransportServer(inner, port, "tok", scope)
        server.start()
        try {
            val client = RemoteTransportClient("127.0.0.1", port, "tok", scope)
            val done = HashMap<Long, Boolean>()
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                client.events.collect { ev -> if (ev is TransportEvent.FlushDone) synchronized(done) { done[ev.id] = ev.ok } }
            }
            client.start(Zl.encodeCfw(Pack.rect(Gray8(640, 480), Rect(0, 0, 640, 480))))
            val t0 = System.currentTimeMillis()
            while (!(client.state.value.draw2 && client.state.value.cacheSize == 160 * 1024) && System.currentTimeMillis() - t0 < 5_000) delay(5)
            assertTrue(client.state.value.draw2, "the far end's DRAW2 reaches the client: ${client.state.value}")
            assertEquals(160 * 1024, client.state.value.cacheSize)
            assertTrue(inner.state.value.rowsStage && client.state.value.rowsStage, "and stage 6 in force crosses with it: ${client.state.value}")
            suspend fun ship(ops: List<wm.damage.core.transport.DisplayOp>): Boolean {
                val id = client.submit(FlushRequest(ops, 1L, "seam-v2"))
                val t1 = System.currentTimeMillis()
                while (synchronized(done) { id !in done } && System.currentTimeMillis() - t1 < 10_000) delay(5)
                return synchronized(done) { done[id] } ?: error("flush $id never completed")
            }
            // a 4x2 record of level 11 at byte 4096, then a draw of it beside a fill that follows it in the batch
            val rec = wm.damage.core.wire.TextureCache.Image2(4, 2, ByteArray(8) { 11 }).encode()
            assertTrue(ship(listOf(wm.damage.core.transport.DisplayOp.CacheWrite2(wm.damage.core.wire.CfwModes.cacheUpdate2(
                listOf(wm.damage.core.wire.CfwModes.CacheWrite2(1024, rec)), 160 * 1024)))))
            // the two lenses take DIFFERENT x's and rects, so a field swapped or dropped on the way
            // across shows up as pixels on the wrong lens (2026-09-15, second review: every op here
            // used to have xL == xR and left == right, which a swap would have passed)
            assertTrue(ship(listOf(
                wm.damage.core.transport.DisplayOp.DrawImage2(1024, 100, 116, 50, 0x0F, 4, 2),
                wm.damage.core.transport.DisplayOp.Fill(Rect(200, 60, 8, 4), Rect(216, 60, 8, 4), 7))))
            // no font table at 0: refused on the glasses for its record (5) — a string that arrived as zeros is a code (6)
            assertTrue(ship(listOf(wm.damage.core.transport.DisplayOp.DrawText2(0, 0, 0, 400, 0x0F, byteArrayOf(0x41)))))
            // stage P2 (the first review's gap 5): a mode-22 table across the seam, a rect of its own per lens, a table whose
            // neighbouring entries differ (15 - p: ⌊p/2⌋ cannot show a swapped nibble), over black: 0 becomes 15
            assertTrue(ship(listOf(wm.damage.core.transport.DisplayOp.Lut(Rect(300, 60, 8, 4), Rect(316, 60, 8, 4), IntArray(16) { 15 - it }))))
            val pl = sim.panel(Arm.LEFT); val pr = sim.panel(Arm.RIGHT)
            fun px(p: ByteArray, x: Int, y: Int) = (p[y * 320 + (x shr 1)].toInt() and 0xFF).let { if (x and 1 == 0) it shr 4 else it and 0x0F }
            assertEquals(11, px(pl, 100, 50), "the record the seam wrote draws at the LEFT lens's x")
            assertEquals(11, px(pr, 116, 50), "and at the right lens's own x")
            assertEquals(0, px(pr, 100, 50), "the right lens does not draw it at the left's x")
            assertEquals(7, px(pl, 200, 60), "the fill after it lands on the left")
            assertEquals(7, px(pr, 216, 60), "and on the right at its own rect")
            assertEquals(15, px(pl, 300, 60), "the table's entry 0 (the high nibble of its first byte) on the left at its rect")
            assertEquals(15, px(pr, 316, 60), "and on the right at its own rect")
            assertEquals(0, px(pr, 300, 60), "the right lens is not mapped at the left's rect")
            assertEquals(listOf(18, 5), sim.refusalRecord(Arm.LEFT).take(2), "the string reached the glasses as its own bytes")
            client.stop()
        } finally {
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun clientMirrorTracksTheServerSimAndPanelsPrecedeDone(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val port = freePort()
        val sim = GlassFirmwareSim()
        val inner = SimTransport(sim, scope, SimTransport.Timing(instant = true))
        val server = RemoteTransportServer(inner, port, "tok", scope)
        server.start()
        try {
            val client = RemoteTransportClient("127.0.0.1", port, "tok", scope)
            val done = HashSet<Long>()
            val failed = ArrayList<String>()
            val orderingViolations = ArrayList<String>()
            val inputs = ArrayList<Int>()
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                client.events.collect { ev ->
                    when (ev) {
                        is TransportEvent.FlushDone -> {
                            // at this moment the sim holds exactly this flush (the
                            // test runs one flush at a time): the client mirror
                            // must already show it
                            for (arm in Arm.entries) {
                                if (!client.mirror.panel(arm).contentEquals(sim.panel(arm)))
                                    orderingViolations.add("flush ${ev.id}: $arm panel lagged its done")
                            }
                            synchronized(done) {
                                if (!ev.ok) failed.add("flush ${ev.id}: ${ev.error}")
                                done.add(ev.id)
                            }
                        }
                        is TransportEvent.Input -> synchronized(inputs) { inputs.add(ev.type) }
                        else -> {}
                    }
                }
            }
            client.start(Zl.encodeCfw(Pack.rect(Gray8(640, 480), Rect(0, 0, 640, 480))))
            assertFalse(client.mirror.exact, "a seam-fed mirror is display-only")
            assertTrue(client.state.value.started)

            val comp = Compositor()
            val l = Layout()
            suspend fun ship(a: Compositor.Assembled) {
                val id = client.submit(FlushRequest(a.ops, a.epoch, "", wide = a.wide))
                val t0 = System.currentTimeMillis()
                while (synchronized(done) { id !in done } && System.currentTimeMillis() - t0 < 10_000) delay(5)
                assertTrue(synchronized(done) { id in done }, "flush $id never completed")
            }
            suspend fun drain(label: String) {
                var n = 0
                while (comp.hasPending || comp.needsKeyframe) {
                    val a = comp.assembleFlush(Geometry.rectBudget(3)) ?: break
                    ship(a)
                    assertTrue(++n < 40, "$label: did not converge")
                }
                for (arm in Arm.entries) {
                    assertContentEquals(sim.panel(arm), client.mirror.panel(arm), "$label: client mirror != server sim on $arm")
                }
            }

            comp.composed.fillRect(l.topBar, 3 * 17)
            comp.composed.fillRect(l.content, 6 * 17)
            comp.requestKeyframe("test")
            drain("keyframe")
            comp.composed.fillRect(l.lens, 12 * 17)
            comp.damage(l.lens)
            drain("delta")
            comp.planes = listOf(Compositor.PlaneRegion(l.content, 8), Compositor.PlaneRegion(l.lens, 0))
            drain("stereo")
            assertTrue(sim.panel(Arm.LEFT).any { it.toInt() != 0 }, "the sim painted something")

            // input from the far end reaches the client's event flow
            sim.injectGesture(EvenHubMsg.EV_CLICK)
            val t0 = System.currentTimeMillis()
            while (synchronized(inputs) { inputs.isEmpty() } && System.currentTimeMillis() - t0 < 5_000) delay(5)
            assertEquals(listOf(EvenHubMsg.EV_CLICK), synchronized(inputs) { inputs.toList() })

            assertEquals(emptyList(), failed)
            assertEquals(emptyList(), orderingViolations)
            client.stop()
        } finally {
            server.close()
            scope.cancel()
        }
    }
}
