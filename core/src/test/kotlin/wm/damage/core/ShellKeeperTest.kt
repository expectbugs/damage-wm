package wm.damage.core

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellKeeper
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm
import wm.damage.core.transport.CfwTransportBase
import wm.damage.core.transport.RadioWait

/** HANDOFF.md §8.2 "Session keeper": a link end restarts the session; a
 *  capability refusal is terminal. */
class ShellKeeperTest {

    /** A sim-backed transport whose link can be ended from the test. */
    private class FragileTransport(val glass: GlassFirmwareSim, scope: CoroutineScope) :
        CfwTransportBase(scope, "fragile") {
        override val instant: Boolean get() = true

        init {
            glass.attachListener(object : GlassFirmwareSim.SimDiag {
                override fun event(kind: String, detail: String) {}
                override fun notify(arm: Arm, packet: ByteArray) { onNotifyPacket(arm, packet) }
                override fun panelChanged(arm: Arm) {}
            })
        }

        override suspend fun connectLink() {}
        override suspend fun disconnectLink() {}
        override suspend fun writeArm(arm: Arm, packet: ByteArray) { glass.write(arm, packet, nowMs()) }
        override fun onMaintenanceTick() { glass.tick(nowMs()) }
        fun endLink(reason: String) = onLinkDown(reason)
    }

    /** The sim-backed transport with the phone's stop on the stepped clock: each arm's disconnect waits on its
     *  [RadioWait], as `BleTransport.disconnectLink` does. A request is answered only while [answering]; otherwise it
     *  stays unanswered, as one the phone's library clears from its queue when the link ends by itself. [drop] is an
     *  arm's own link-down report. */
    private class DroppingTransport(val glass: GlassFirmwareSim, scope: CoroutineScope, private val vt: RigTime) :
        CfwTransportBase(scope, "dropping") {
        override val instant: Boolean get() = true
        override fun nowMs(): Long = vt.millis()
        val radio = mapOf(Arm.LEFT to RadioWait(), Arm.RIGHT to RadioWait())
        val up = java.util.concurrent.ConcurrentHashMap(mapOf(Arm.LEFT to false, Arm.RIGHT to false))
        val asked = java.util.concurrent.CopyOnWriteArrayList<Arm>()
        val unanswered = java.util.concurrent.CopyOnWriteArrayList<CompletableDeferred<Unit>>()
        @Volatile var answering = false
        /** RIGHT is up when its disconnect is asked and drops by itself 10 ms later. */
        @Volatile var rightDropsWhenAsked = false

        init {
            eventClock = vt::millis
            glass.attachListener(object : GlassFirmwareSim.SimDiag {
                override fun event(kind: String, detail: String) {}
                override fun notify(arm: Arm, packet: ByteArray) { onNotifyPacket(arm, packet) }
                override fun panelChanged(arm: Arm) {}
            })
        }

        override suspend fun connectLink() { up[Arm.LEFT] = true; up[Arm.RIGHT] = true }
        override suspend fun disconnectLink(): Unit = withContext(NonCancellable) {
            for (arm in listOf(Arm.LEFT, Arm.RIGHT)) {
                radio.getValue(arm).ask({ up[arm] != true }) { answer ->
                    asked += arm
                    // a disconnect that goes through gives both, in the library's order: the arm's own report,
                    // then the answer (`notifyDeviceDisconnected` posts the report before the DISCONNECT's `notifySuccess`)
                    if (answering) { drop(arm); answer.complete(Unit) }
                    else {
                        unanswered += answer
                        if (arm == Arm.RIGHT && rightDropsWhenAsked) scope.launch { delay(10); drop(Arm.RIGHT) }
                    }
                }
            }
        }
        fun drop(arm: Arm) { up[arm] = false; radio.getValue(arm).linkDown() }
        override suspend fun writeArm(arm: Arm, packet: ByteArray) { glass.write(arm, packet, nowMs()) }
        override fun onMaintenanceTick() { glass.tick(nowMs()) }
        fun endLink(reason: String) = onLinkDown(reason)
    }

    private suspend fun until(what: String, maxMs: Long = 10_000, cond: () -> Boolean) {
        waitUntil(maxMs, 10, { what }) { cond() }
    }

    @Test
    fun aLinkEndRestartsTheSessionOnce(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-keeper")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val glass = GlassFirmwareSim()
            val t = FragileTransport(glass, scope)
            val clock = Shell.LocalClock(12, 0, "12:00", "PM")
            val shell = Shell(FakeText(), t, Persistence(tmp.resolve("s.json")), null, scope) { clock }
            val statuses = ArrayList<String>()
            val keeper = ShellKeeper(shell, t, scope, onStatus = { synchronized(statuses) { statuses.add(it) } },
                retryPauseMs = 100)
            keeper.start()
            until("first session up") { keeper.state == ShellKeeper.State.RUNNING && t.state.value.started }
            assertEquals(1, glass.preludeAcks)

            t.endLink("test: out of range")
            until("second session up") { keeper.attempts == 2 && keeper.state == ShellKeeper.State.RUNNING }
            until("the glasses saw a second connect") { glass.preludeAcks == 2 }
            assertTrue(t.state.value.started, "the transport is started again")
            delay(300)
            assertEquals(2, keeper.attempts, "exactly one restart per link end")

            keeper.stop()
            assertEquals(ShellKeeper.State.STOPPED, keeper.state)
            assertTrue(!t.state.value.started)
            assertTrue(synchronized(statuses) { statuses.any { it.startsWith("link ended") } })
        } finally {
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }

    /** `HANDOFF.md` §37.0: a deliberate restart is a link end the keeper
     *  rebuilds from — exactly once — and it is refused when nothing runs. */
    @Test
    fun aRestartRequestRebuildsTheSessionOnce(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-keeper3")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val glass = GlassFirmwareSim()
            val t = FragileTransport(glass, scope)
            assertTrue(!t.restartSession("nothing started"), "refused before any session")
            val clock = Shell.LocalClock(12, 0, "12:00", "PM")
            val shell = Shell(FakeText(), t, Persistence(tmp.resolve("s.json")), null, scope) { clock }
            val statuses = ArrayList<String>()
            val keeper = ShellKeeper(shell, t, scope, onStatus = { synchronized(statuses) { statuses.add(it) } },
                retryPauseMs = 100)
            keeper.start()
            until("first session up") { keeper.state == ShellKeeper.State.RUNNING && t.state.value.started }
            assertEquals(1, glass.preludeAcks)

            assertTrue(t.restartSession("test: the glasses left Silent Mode"), "a running session restarts")
            assertTrue(!t.state.value.started, "the session is over the moment the restart returns")
            until("second session up") { keeper.attempts == 2 && keeper.state == ShellKeeper.State.RUNNING }
            until("the glasses saw a second connect") { glass.preludeAcks == 2 }
            delay(300)
            assertEquals(2, keeper.attempts, "exactly one rebuild per restart")
            assertTrue(synchronized(statuses) { statuses.any { it.startsWith("link ended: restart: test") } },
                "the keeper narrates the restart by its reason: $statuses")

            keeper.stop()
            assertTrue(!t.restartSession("stopped"), "refused after stop")
        } finally {
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }

    /** The keeper writes its TERMINAL state, says so, then tells the host: the wait is on the telling, the last of
     *  the three, and the state is read after it (a wait on the state can end before the host is told). */
    @Test
    fun aCapabilityRefusalIsTerminal(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-keeper2")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val glass = GlassFirmwareSim()
            glass.capabilityString = "not-a-cfw"
            val t = FragileTransport(glass, scope)
            val clock = Shell.LocalClock(12, 0, "12:00", "PM")
            val shell = Shell(FakeText(), t, Persistence(tmp.resolve("s.json")), null, scope) { clock }
            val terminal = AtomicReference<String?>()
            val keeper = ShellKeeper(shell, t, scope, onTerminal = { terminal.set(it) }, retryPauseMs = 50)
            keeper.start()
            until("the host was told") { terminal.get() != null }
            assertEquals(ShellKeeper.State.TERMINAL, keeper.state, "terminal when the host is told")
            delay(300)
            assertEquals(1, keeper.attempts, "no retry after a refusal")
            assertTrue(!t.state.value.started)
            keeper.stop()
        } finally {
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }

    /** §42 (2026-09-09): a stop after a LINK LOSS sends no lease release — the
     *  write into the dropped arm was a `control` fault at every one of a day's
     *  rebuilds, and the release that reached the surviving arm freed that
     *  lens's texture cache for a lease the keeper re-acquires within seconds.
     *  A deliberate stop still releases both arms. And every keeper transition
     *  is a `keeper` note in the shell's journal. */
    @Test
    fun aStopAfterALinkLossReleasesNothingAndTheKeeperNarratesIntoTheJournal(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-keeper4")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val glass = GlassFirmwareSim()
            val t = FragileTransport(glass, scope)
            val clock = Shell.LocalClock(12, 0, "12:00", "PM")
            val journal = tmp.resolve("journal.jsonl")
            val shell = Shell(FakeText(), t, Persistence(tmp.resolve("s.json")), journal, scope) { clock }
            val keeper = ShellKeeper(shell, t, scope, retryPauseMs = 100)
            keeper.start()
            until("first session up") { keeper.state == ShellKeeper.State.RUNNING && t.state.value.started }
            assertEquals(0, glass.releasesSeen, "a driving session releases nothing")

            t.endLink("test: supervision timeout")
            until("second session up") { keeper.attempts == 2 && keeper.state == ShellKeeper.State.RUNNING }
            until("the glasses saw a second connect") { glass.preludeAcks == 2 }
            assertEquals(0, glass.releasesSeen, "no release through a link that is gone")
            assertTrue(glass.leaseHeld(Arm.LEFT, System.currentTimeMillis()) && glass.leaseHeld(Arm.RIGHT, System.currentTimeMillis()),
                "the re-acquire renewed the lease on both arms")

            keeper.stop()
            assertEquals(2, glass.releasesSeen, "a deliberate stop releases both arms")
            val notes = Files.readAllLines(journal).filter { it.contains("\"kind\":\"keeper\"") }
            assertTrue(notes.any { it.contains("starting") }, "the first attempt is journaled: $notes")
            assertTrue(notes.any { it.contains("link ended: test: supervision timeout") }, "the link end and its reason: $notes")
            assertTrue(notes.any { it.contains("reconnecting (attempt 2)") }, "the second attempt: $notes")
            assertTrue(notes.any { it.contains("stopped") }, "the stop: $notes")
        } finally {
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }

    /** The phone's stop of a link that drops by itself while its disconnect request waits in the library's queue:
     *  the request is never answered, the arm's link-down report ends the wait, and the keeper says `retrying` and
     *  connects again (a stop that only the answer could end would hold the keeper's lock for good). */
    @Test
    fun aStopEndedByTheLinkDownReportLetsTheKeeperConnectAgain() = virtualTest {
        val vt = RigTime.current()
        val scope = vt.newScope()
        val tmp = Files.createTempDirectory("damage-keeper5")
        val t = DroppingTransport(GlassFirmwareSim(), scope, vt)
        try {
            val clock = Shell.LocalClock(12, 0, "12:00", "PM")
            val shell = Shell(FakeText(), t, vt.persistence(tmp.resolve("s.json")), null, scope, vt) { clock }
            val statuses = java.util.concurrent.CopyOnWriteArrayList<String>()
            val keeper = ShellKeeper(shell, t, scope, onStatus = { statuses.add(it) }, retryPauseMs = 100)
            keeper.start()
            vt.until(10_000, { "first session up: $statuses" }) { keeper.state == ShellKeeper.State.RUNNING && t.state.value.started }

            // LEFT ends by itself (reported, down); RIGHT is still up when its disconnect is asked and drops 10 ms later
            t.rightDropsWhenAsked = true
            t.drop(Arm.LEFT)
            t.endLink("LEFT disconnected: supervision timeout")
            vt.until(10_000, { "the keeper did not retry after the stop: $statuses; asked ${t.asked}" }) {
                statuses.any { it.startsWith("retrying in") } }
            vt.until(10_000, { "second session up: $statuses" }) {
                keeper.attempts == 2 && keeper.state == ShellKeeper.State.RUNNING && t.state.value.started }
            assertEquals(listOf(Arm.RIGHT), t.asked.toList(), "LEFT, already down, is not asked; RIGHT is asked once")
            assertTrue(statuses.indexOfFirst { it.startsWith("link ended") } in 0 until statuses.indexOfFirst { it.startsWith("retrying in") },
                "the link end, then the retry: $statuses")

            t.answering = true          // the deliberate stop: both arms up, each request answered
            keeper.stop()
            assertEquals(ShellKeeper.State.STOPPED, keeper.state)
        } finally {
            for (a in t.unanswered) a.complete(Unit)     // a stop still waiting (the unfixed form) is let go, so the rig ends
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }
}
