package wm.damage.core

import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.gfx.Zl
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm
import wm.damage.core.transport.CfwTransportBase
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.TransportEvent
import wm.damage.core.wire.EvenHubMsg

/** Start and stop: a stop during a start keeps the stored state, a failed start releases the lease first, and a transport restarts cleanly. */
class StartStopTest {
    /** Phone D1: a stop() that arrives while start() is still choreographing
     *  the display must NOT save default state over a file it never read. */
    @Test
    fun stopDuringStartPreservesPersistedState(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-r3")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val file = tmp.resolve("s.json")
            val seed = Persistence(file)
            seed.load()
            seed.put("test.marker", buildJsonObject { put("v", 1) })
            seed.save()

            val sim = GlassFirmwareSim()
            // modeled timing: the warmup + ack choreography takes real time,
            // which is the window the defect lived in
            val transport = SimTransport(sim, scope, SimTransport.Timing())
            val shell = Shell(FakeText(), transport, Persistence(file), null, scope) {
                Shell.LocalClock(12, 0, "12:00", "PM")
            }
            val starter = scope.launch { shell.start() }
            delay(20)            // start is now inside transport.start()
            shell.stop()         // must serialize behind it, then save properly
            starter.join()

            val check = Persistence(file)
            check.load()
            assertNotNull(check.get("test.marker"), "stop-during-start overwrote the state file")
            assertNotNull(check.get("shell.state"), "the orderly stop should have saved shell state")
        } finally {
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }

    /** D1/D8 (transport): the SAME transport instance survives stop() and
     *  start() — the takeover path — with flushes completing in the new
     *  session and nothing from the old one leaking into it. */
    @Test
    fun transportRestartsCleanlyOnTheSameInstance(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val sim = GlassFirmwareSim()
            val t = SimTransport(sim, scope, SimTransport.Timing(instant = true))
            val done = ArrayList<TransportEvent.FlushDone>()
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                t.events.collect { if (it is TransportEvent.FlushDone) synchronized(done) { done.add(it) } }
            }
            val g = Gray8(640, 480)
            val full = Zl.encodeCfw(Pack.rect(g, Rect(0, 0, 640, 480)))
            repeat(2) { session ->
                t.start(full)
                val id = t.submit(FlushRequest(listOf(DisplayOp.Keyframe(full)), 1L + session, wide = true))
                val t0 = System.currentTimeMillis()
                while (synchronized(done) { done.none { it.id == id } } && System.currentTimeMillis() - t0 < 10_000) delay(10)
                val d = synchronized(done) { done.firstOrNull { it.id == id } }
                assertNotNull(d, "session $session: flush never completed")
                assertTrue(d.ok, "session $session: flush failed: ${d.error}")
                t.stop()
            }
        } finally {
            scope.cancel()
        }
    }

    /** A transport whose LEFT arm refuses the first image write — the warmup
     *  — after the lease was acquired, and whose disconnect marks the link
     *  down BEFORE it yields, so a write that races it is a write to a closed
     *  link. */
    private class WarmupRefusingTransport(val glass: GlassFirmwareSim, scope: CoroutineScope) :
        CfwTransportBase(scope, "refuse") {
        override val instant: Boolean get() = true
        @Volatile var refused = false
        @Volatile var linkDown = false
        /** (arm, written-while-link-up) for every write after the refusal. */
        val after = CopyOnWriteArrayList<Pair<Arm, Boolean>>()

        init {
            glass.attachListener(object : GlassFirmwareSim.SimDiag {
                override fun event(kind: String, detail: String) {}
                override fun notify(arm: Arm, packet: ByteArray) { onNotifyPacket(arm, packet) }
                override fun panelChanged(arm: Arm) {}
            })
        }

        override suspend fun connectLink() {}
        override suspend fun disconnectLink() {
            linkDown = true          // before the first suspension, like a real link teardown
            delay(50)
        }
        override suspend fun writeArm(arm: Arm, packet: ByteArray) {
            if (refused) {
                after.add(arm to !linkDown)
                if (linkDown) throw IllegalStateException("$arm write on a torn-down link")
            } else if (arm == Arm.LEFT && (packet[6].toInt() and 0xFF) == EvenHubMsg.SID) {
                // the first EvenHub-sid write to LEFT is the warmup keyframe:
                // the prelude and the CREATE ride RIGHT, the lease rides the
                // settings sid (a black keyframe packs into one small packet,
                // so a size test would never see it)
                refused = true
                throw IllegalStateException("warmup refused")
            }
            glass.write(arm, packet, nowMs())
        }
    }

    /**
     * §29 #3 — a failed start releases the lease BEFORE tearing the link
     * down, as stop() does. The rollback used to enqueue the release and
     * disconnect at once: the write raced the teardown, so it either never
     * reached the wire or hit a dead link and logged a "control lane error"
     * fault for a write nobody expected to work.
     */
    @Test
    fun aFailedStartReleasesTheLeaseBeforeDisconnecting(): Unit = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob() + exec.asCoroutineDispatcher())
        try {
            val t = WarmupRefusingTransport(GlassFirmwareSim(), scope)
            val faults = CopyOnWriteArrayList<String>()
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                t.events.collect { if (it is TransportEvent.Fault) faults.add("${it.what}: ${it.detail}") }
            }
            val warmup = Zl.encodeCfw(Pack.rect(Gray8(640, 480), Rect(0, 0, 640, 480)))
            val err = runCatching { t.start(warmup) }.exceptionOrNull()
            assertNotNull(err, "the refused warmup fails start()")
            assertTrue(t.refused, "the warmup write was the one refused")
            delay(300)      // anything still racing the teardown would land here
            val released = t.after.filter { it.second }.map { it.first }.toSet()
            assertEquals(setOf(Arm.LEFT, Arm.RIGHT), released,
                "the lease release reached BOTH arms while the link was up (writes after the refusal: ${t.after})")
            assertTrue(faults.none { it.startsWith("control") }, "no control-lane fault for a write to a dead link: $faults")
            assertTrue(!t.state.value.started && !t.state.value.leaseHeld)
        } finally {
            scope.cancel()
            exec.shutdownNow()
        }
    }
}
