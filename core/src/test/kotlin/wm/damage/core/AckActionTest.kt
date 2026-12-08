package wm.damage.core

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import wm.damage.core.bastion.AlertAckDoor
import wm.damage.core.bastion.AlertDelivery
import wm.damage.core.bastion.AlertState
import wm.damage.core.bastion.AlertStore
import wm.damage.core.bastion.BastionRows
import wm.damage.core.bastion.RemoteBastion
import wm.damage.core.bastion.Severity
import wm.damage.core.shell.HostSetting
import wm.damage.core.shell.Notifications
import wm.damage.core.shell.ShellSettings

/**
 * Build W, package C (the spec's new T23; the lead's decision B.3: acknowledge is an action on the alert), as POP P3b
 * left it: the Bastion category has no `Acknowledge` row any more — the alert's box on the glasses carries it — and the
 * box's door ([AlertAckDoor] over `RemoteBastion.ack`) and a direct `RemoteBastion.ack` reach the same host op; a stale
 * episode is answered and changes nothing; with the channel down the door answers "Home: no answer", and nothing is
 * queued or retried when home comes back. A real shell (for the category's rows), the PC's side on loopback in the test.
 */
class AckActionTest {

    private val dir = Files.createTempDirectory("bastion-ack-action")
    private val clock = AtomicLong(NOON)

    /** The door's answer, as the box would show it. */
    private fun answerOf(door: AlertAckDoor, id: String, episode: Long): Pair<Boolean, String> {
        val got = java.util.concurrent.CompletableFuture<Pair<Boolean, String>>()
        door.start(Notifications.Notice("DAMAGE · bastion", id, "", "12:00"), AlertDelivery.ackAction(
            wm.damage.core.bastion.AlertRecord(id, episode, Severity.NORMAL, 0, AlertState.RAISED, 0, "", "", 0, false))) { done, words -> got.complete(done to words) }
        return got.get(10, java.util.concurrent.TimeUnit.SECONDS)     // the test fails rather than waits on a door that never answers
    }

    @Test
    fun theBoxsDoorAndTheDirectAckAreOneHostOp(): Unit = runBlocking {
        val store = AlertStore(dir.resolve("alerts.json"), clock::get)
        ShellRig(ShellSettings(notifyDamage = false)).use { r ->
            r.shell.start(); r.settle("start")
            BastionHost(dir, store).use { h ->
                val cs = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val d = DeliveryRig()
                val rb = remote(h.port, cs, dir.resolve("cache"), d.delivery)
                try {
                    val (name, rows) = BastionRows.category(r.shell, listOf(HostSetting("Phone · alerts", listOf("on", "off"), { "on" }, {})), rb)
                    assertEquals("Bastion", name)
                    assertEquals(listOf("Watcher", "Notify · alerts", "Notify · cleared", "Phone · alerts"),
                        rows.map { it.name }, "the display-only Watcher row first (fix round 1, R1.2(b)); no Acknowledge row (POP P3b)")
                    val door = AlertAckDoor(rb::ack, cs)
                    synced(rb, store)
                    store.raise("fresh_full", Severity.NORMAL, "Fresh tank nearly full", "91")
                    store.raise("grey_full", Severity.NORMAL, "Grey tank nearly full", "88")
                    synced(rb, store)
                    // P3bF (finding b 3): what the real path offers — the channel up, so each raise's notice carries its own
                    for (id in listOf("fresh_full", "grey_full")) assertEquals(
                        listOf(Notifications.HostAction(AlertDelivery.ACK, "Acknowledge", "$id/1")), d.said(id).single().actions, "$id, said while the PC answers")
                    assertEquals(true to AlertDelivery.ACKED_WORDS, answerOf(door, "fresh_full", 1))
                    assertEquals(true to AlertDelivery.ACKED_WORDS, answerOf(door, "grey_full", 1))
                    assertEquals(2, h.op("ack"), "one host op per alert")
                    assertEquals(AlertState.ACKED, store.stateOf("fresh_full"))
                    assertEquals(AlertState.ACKED, store.stateOf("grey_full"))
                    assertEquals(false to AlertDelivery.ENDED_WORDS, answerOf(door, "grey_full", 9), "another episode: refused, said")
                    assertEquals(3, h.op("ack"))

                    store.raise("pump_fault", Severity.URGENT, "Water pump fault", "on")
                    synced(rb, store)
                    val direct = rb.ack("pump_fault", 1)
                    assertTrue(direct.ok && direct.state == AlertState.ACKED, "the direct ack: $direct")
                    assertEquals(4, h.op("ack"), "the same host op as the door's")
                    val seq = store.seq
                    val stale = rb.ack("pump_fault", 7)
                    assertFalse(stale.ok, "another episode: $stale")
                    assertEquals("that episode has ended", stale.reason)
                    assertEquals(seq, store.seq, "a stale ack changes nothing")
                    assertEquals(AlertState.ACKED, store.stateOf("pump_fault"))
                    assertEquals(0, r.urgent.get())
                } finally { rb.close(); cs.cancel() }
            }
            r.shell.stop()
        }
    }

    /**
     * P3bF (D80 item 2; finding a 2): an ack the PC took and never answered (a link gone half-open). The ack is a quick
     * request, so the channel's own supervisor ends the connection once its bound (a minute; 1 s here) has passed: the door
     * says no answer, the channel connects again and the table is asked again — no ping is held behind the ack. Watched on
     * `eb7c477b`: the door never answers and no later ask is served.
     */
    @Test
    fun anAckTheLinkNeverAnswersEndsItsConnection_P3bF(): Unit = runBlocking {
        val store = AlertStore(dir.resolve("alerts.json"), clock::get)
        val never = java.util.concurrent.CountDownLatch(1)
        BastionHost(dir, store).use { h ->
            h.ackNever = never
            val cs = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val rb = remote(h.port, cs, dir.resolve("cache"), DeliveryRig().delivery, pingMs = 20, stuckMs = 1_000)
            try {
                synced(rb, store)
                store.raise("fresh_full", Severity.NORMAL, "Fresh tank nearly full", "91")
                synced(rb, store)
                val got = java.util.concurrent.CompletableFuture<Pair<Boolean, String>>()
                AlertAckDoor(rb::ack, cs).start(Notifications.Notice("DAMAGE · bastion", "fresh_full", "", "12:00"),
                    Notifications.HostAction(AlertDelivery.ACK, "Acknowledge", "fresh_full/1")) { done, words -> got.complete(done to words) }
                waitUntil(10_000, 5, { "the ack reached the PC (${h.op("ack")})" }) { h.op("ack") == 1 }
                waitUntil(10_000, 5, { "the door never answered: the ack holds its row and the channel" }) { got.isDone }
                assertEquals(false to AlertDelivery.HOME_DOWN_WORDS, got.get(), "no answer, said")
                val asked = h.op("table")
                waitUntil(10_000, 5, { "the table is asked again after it (${h.op("table")} after $asked)" }) { h.op("table") >= asked + 2 }
                assertEquals(1, h.op("ack"), "and the ack is not sent again by itself")
            } finally {
                rb.close()
                cs.cancel()
                never.countDown()
            }
        }
    }

    /** Fix round 1 (review 1, finding 2; R1.2(b)): the category's first row shows the PC watcher's state line from
     *  its last answer, part by part while adjusting; with the channel down it says "home not answering"; when home
     *  answers again, the line again. A tap keeps nothing. */
    @Test
    fun theWatcherRowShowsThePcsStateLine(): Unit = runBlocking {
        val store = AlertStore(dir.resolve("alerts.json"), clock::get)
        ShellRig(ShellSettings(notifyDamage = false)).use { r ->
            val cs = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val first = BastionHost(dir, store)
            val port = first.port
            val rb = remote(port, cs, dir.resolve("cache"), DeliveryRig().delivery)
            try {
                val watcher = BastionRows.category(r.shell, emptyList(), rb).second.first()
                assertEquals(BastionRows.WATCHER, watcher.name)
                synced(rb, store)
                val line = "1 rule(s) · hub answered 12:00"                     // BastionHost's state line
                waitUntil(10_000, 10, { "the line (${watcher.current()})" }) { watcher.current() == line }
                assertEquals(listOf(line, "1 rule(s)", "hub answered 12:00"), watcher.options(), "each part whole")
                watcher.apply("hub answered 12:00")
                assertEquals(line, watcher.current(), "a tap keeps nothing")
                first.close()                                                 // home stops answering
                waitUntil(10_000, 10, { "the row says home is down (${watcher.current()})" }) {
                    watcher.current().startsWith("${RemoteBastion.HOME_DOWN} · PC unreachable ") }
                BastionHost(dir, store, port).use { _ ->                      // home answers again, same port
                    waitUntil(10_000, 10, { "the line again (${watcher.current()})" }) { watcher.current() == line }
                }
            } finally { rb.close(); cs.cancel() }
        }
    }

    @Test
    fun withTheChannelDownNothingIsQueuedOrRetried(): Unit = runBlocking {
        val store = AlertStore(dir.resolve("alerts.json"), clock::get)
        ShellRig(ShellSettings(notifyDamage = false)).use { r ->
            r.shell.start(); r.settle("start")
            val cs = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val d = DeliveryRig()
            val first = BastionHost(dir, store)
            val port = first.port
            val rb = remote(port, cs, dir.resolve("cache"), d.delivery)
            try {
                val door = AlertAckDoor(rb::ack, cs)
                synced(rb, store)
                store.raise("fresh_full", Severity.NORMAL, "Fresh tank nearly full", "91")
                synced(rb, store)
                first.close()                                                 // home stops answering
                waitUntil(10_000, 10, { "the channel is down (${rb.watcherLine()})" }) {
                    rb.watcherLine().startsWith("${RemoteBastion.HOME_DOWN} · PC unreachable ") }
                assertEquals(listOf("fresh_full"), rb.raised().map { it.id }, "the copy still knows it is raised")
                assertEquals(false to AlertDelivery.HOME_DOWN_WORDS, answerOf(door, "fresh_full", 1), "the door says home is not answering")
                BastionHost(dir, store, port).use { again ->                  // home answers again, same port
                    waitUntil(10_000, 10, { "the channel is back and asked the table (${rb.watcherLine()})" }) { again.op("table") > 0 }
                    ticks(rb, 10)
                    assertEquals(0, again.op("ack"), "nothing was queued: no ack reaches home later")
                    assertEquals(AlertState.RAISED, store.stateOf("fresh_full"), "still raised")
                }
            } finally { rb.close(); cs.cancel() }
            r.shell.stop()
        }
    }
}
