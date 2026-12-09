package wm.damage.core

import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import wm.damage.core.app.Answer
import wm.damage.core.app.CoreExecutor
import wm.damage.core.app.Cursor
import wm.damage.core.app.Draft
import wm.damage.core.app.Item
import wm.damage.core.app.NoticeMirror
import wm.damage.core.app.NoticeRecord
import wm.damage.core.app.NoticeRef
import wm.damage.core.app.NoticeSink
import wm.damage.core.app.Notices
import wm.damage.core.app.Op
import wm.damage.core.app.OpId
import wm.damage.core.app.RecordBackend
import wm.damage.core.app.SourceListener
import wm.damage.core.app.WindowState

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * Build S1-2, package Q3 (the spec's §2.1, §5 N2–N5; `CONTRACT.md` §7.3; S1-2 R0 §2): one host's notice mirror over a
 * made-up record — first contact and a new epoch adopt, a held record waits for its end, a move elsewhere is withdrawn,
 * nothing pops while the window is not shared, the phone's cursor survives a restart, a loss is let go unsaid, and the
 * shell's reading effects carry the record's value. A backend of the test's own stands for the record.
 */
class NoticeMirrorTest {
    /** The record as the mirror sees it: one window's items and the cursor, changed by the test. */
    private class Backend : RecordBackend {
        override val executor = CoreExecutor("damage-core-mirror-test")
        var items: Map<String, Item> = emptyMap()
        var cursor: Cursor? = Cursor(7, 1)
        val submitted = CopyOnWriteArrayList<Draft>()
        private val watchers = ArrayList<SourceListener>()
        override fun stateOf(window: String) = WindowState(window, items, cursor = cursor)
        override fun submit(window: String, draft: Draft) { submitted += draft }
        override fun watch(window: String, l: SourceListener) { watchers += l }
        override fun unwatch(window: String, l: SourceListener) { watchers -= l }

        /** The record moves: every watcher is told on the executor; returns once it was. */
        fun move(f: Backend.() -> Unit) = executor.call {
            f()
            val s = stateOf(Notices.WINDOW)
            for (l in watchers.toList()) l.changed(s, s.items.keys)
        }

        fun answer(op: Op, a: Answer) = executor.call { for (l in watchers.toList()) l.answered(op, a) }
    }

    private class Sink : NoticeSink {
        val popped = CopyOnWriteArrayList<String>()
        val withdrawn = CopyOnWriteArrayList<String>()
        override fun pop(rec: NoticeRecord) { popped += "${rec.id}@${rec.occ}" }
        override fun withdraw(ref: NoticeRef, queuedOnly: Boolean) { withdrawn += "${ref.id}@${ref.occ}${if (queuedOnly) " queued" else ""}" }
        val refusals = CopyOnWriteArrayList<String>()
        override fun refused(ref: NoticeRef, why: String) { refusals += "${ref.id}@${ref.occ}: $why" }
    }

    private val backends = ArrayList<Backend>()
    private val dir = Files.createTempDirectory("damage-notice-mirror")

    @AfterTest
    fun cleanUp() {
        for (b in backends) b.executor.shutdown()
        dir.toFile().deleteRecursively()
    }

    private fun backend() = Backend().also { backends += it }

    private fun value(occ: Long, state: String = Notices.RAISED, heldUntil: Long? = null): JsonObject = buildJsonObject {
        put("occ", occ.toString()); put("raisedAt", 1000L * occ); put("app", "torrents"); put("source", "torrent")
        put("body", "done · item $occ"); put("urgency", Notices.NORMAL); put("gatedBy", "Torrents"); put("target", "t:$occ")
        put("state", state)
        if (heldUntil != null) put("heldUntil", heldUntil)
    }

    private fun rec(vararg n: Pair<String, JsonObject>): Map<String, Item> =
        n.associate { (id, v) -> "rec.notices.$id" to Item(v, "pc", 0) }

    private fun settle(b: Backend) = repeat(2) { b.executor.call {} }

    @Test
    fun firstContactAdoptsAndPopsNothingThenANewRaisePops() {
        val b = backend()
        b.items = rec("torrent:a" to value(1), "torrent:b" to value(2))
        val m = NoticeMirror(b)
        val s = Sink()
        m.attach(s)
        settle(b)
        assertEquals(emptyList(), s.popped, "first contact adopts and lists, never pops old records (C§7.3)")
        assertEquals(NoticeMirror.Cursor(7, 2), m.cursor)
        b.move { items = items + rec("torrent:c" to value(3)) }
        assertEquals(listOf("torrent:c@3"), s.popped, "a record raised past the cursor pops")
        b.move { cursor = Cursor(8, 1); items = rec("torrent:a" to value(1), "torrent:b" to value(2), "torrent:c" to value(3), "torrent:d" to value(4)) }
        assertEquals(listOf("torrent:c@3"), s.popped, "a new epoch adopts again: nothing pops")
        assertEquals(NoticeMirror.Cursor(8, 4), m.cursor)
    }

    @Test
    fun aHeldRecordWaitsForItsEndAndTheHeldOnesPopTogether() {
        val b = backend()
        var now = 10_000L
        val m = NoticeMirror(b, clock = { now })
        val s = Sink()
        m.attach(s)
        settle(b)
        b.move { items = rec("torrent:a" to value(1, heldUntil = 50_000), "torrent:b" to value(2, heldUntil = 50_000), "torrent:c" to value(3)) }
        assertEquals(listOf("torrent:c@3"), s.popped, "quiet hours hold a NORMAL record (its heldUntil); the unheld one pops")
        assertEquals(0L, m.cursor!!.occ, "the cursor never passes a record still held")
        now = 50_000
        m.minute()
        settle(b)
        assertEquals(listOf("torrent:c@3", "torrent:a@1", "torrent:b@2"), s.popped, "released together at the end, in order")
        assertEquals(3L, m.cursor!!.occ)
    }

    @Test
    fun aRecordHandedOnThatMovesElsewhereIsWithdrawn() {
        val b = backend()
        val m = NoticeMirror(b)
        val s = Sink()
        m.attach(s)
        settle(b)
        b.move { items = rec("torrent:a" to value(1), "torrent:b" to value(2), "torrent:c" to value(3)) }
        assertEquals(3, s.popped.size)
        b.move { items = items + rec("torrent:a" to value(1, Notices.DISMISSED)) }
        assertEquals(listOf("torrent:a@1"), s.withdrawn, "dismissed elsewhere: the box is taken away")
        b.move { items = items + rec("torrent:b" to value(2, Notices.READ)) }
        assertEquals(listOf("torrent:a@1", "torrent:b@2 queued"), s.withdrawn, "read elsewhere: queued ones leave, the shown stays")
        b.move { items = items + rec("torrent:c" to value(4)) }
        assertEquals(listOf("torrent:a@1", "torrent:b@2 queued"), s.withdrawn, "a newer occurrence is a new box, not a withdraw")
        assertEquals("torrent:c@4", s.popped.last())
        b.move { items = items + rec("torrent:b" to value(2, Notices.DISMISSED)) }
        assertEquals("torrent:b@2", s.withdrawn.last(), "a read one dismissed later is taken away too")
    }

    /** POP P1: an ask is a record like any other to the mirror — popped once past the cursor (before P5 the glasses
     *  show it as a notice with its question, D15), and taken away when it is answered or withdrawn elsewhere. */
    @Test
    fun anAskPopsOnceAndLeavesWhenAnsweredOrWithdrawnElsewhere() {
        val b = backend()
        val m = NoticeMirror(b)
        val s = Sink()
        m.attach(s)
        settle(b)
        fun ask(occ: Long, state: String = Notices.RAISED) = JsonObject(value(occ, state) + mapOf("kind" to JsonPrimitive(Notices.ASK),
            "choices" to buildJsonArray { add(buildJsonObject { put("id", "y"); put("label", "Yes") }) }))
        b.move { items = rec("claude:a" to ask(1), "claude:b" to ask(2)) }
        assertEquals(listOf("claude:a@1", "claude:b@2"), s.popped, "an ask past the cursor pops as any record")
        b.move { items = items + rec("claude:a" to ask(1)) }
        assertEquals(2, s.popped.size, "popped once")
        b.move { items = items + rec("claude:a" to ask(1, Notices.ANSWERED)) }
        assertEquals(listOf("claude:a@1"), s.withdrawn, "answered elsewhere: the box is taken away")
        b.move { items = items + rec("claude:b" to ask(2, Notices.WITHDRAWN)) }
        assertEquals(listOf("claude:a@1", "claude:b@2"), s.withdrawn, "withdrawn by its raiser: the box is taken away")
        assertEquals(2, s.popped.size)
    }

    @Test
    fun nothingIsAdoptedOrPoppedWhileTheWindowIsNotShared() {
        val b = backend()
        var shared = false
        val m = NoticeMirror(b, shared = { shared })
        val s = Sink()
        m.attach(s)
        settle(b)
        b.move { cursor = Cursor(7, 5) }                             // the PC's state, with no notices (not shared)
        assertEquals(null, m.cursor, "an older PC shares no notices: no contact yet")
        shared = true
        b.move { items = rec("torrent:a" to value(1), "torrent:b" to value(2)) }
        assertEquals(emptyList(), s.popped, "the first state that shares the window is the first contact")
        assertEquals(2L, m.cursor!!.occ)
    }

    @Test
    fun thePhonesCursorSurvivesARestart() {
        val file = dir.resolve("workcopy").resolve(NoticeMirror.CURSOR_FILE)
        val now = Executor { it.run() }
        val b1 = backend()
        b1.items = rec("torrent:a" to value(1))
        val m1 = NoticeMirror(b1, cursorFile = file, writer = now)
        m1.attach(Sink())
        settle(b1)
        b1.move { items = items + rec("torrent:b" to value(2)) }
        assertTrue(Files.exists(file), "the cursor is written beside the copy")
        val b2 = backend()
        b2.items = b1.items + rec("torrent:c" to value(3))
        val m2 = NoticeMirror(b2, cursorFile = file, writer = now)
        val s2 = Sink()
        m2.attach(s2)
        settle(b2)
        assertEquals(listOf("torrent:c@3"), s2.popped, "after a restart only what was raised past the saved cursor pops")
    }

    @Test
    fun theShellsReadingEffectsCarryTheRecordsValue() {
        val b = backend()
        b.items = rec("torrent:a" to value(1), "torrent:b" to value(2))
        val m = NoticeMirror(b)
        settle(b)
        m.dismiss(NoticeRef("torrent:a", "1"))
        m.read(NoticeRef("torrent:b", "2"))
        m.dismiss(NoticeRef("torrent:b", "1"))                      // an occurrence the record no longer holds
        settle(b)
        assertEquals(listOf(Notices.DISMISS, Notices.MARK_READ), b.submitted.map { it.action }, "a stale ref sends nothing")
        val d = b.submitted[0]
        assertEquals(Notices.DISMISSED, (d.result as JsonObject)["state"]!!.jsonPrimitive.content)
        assertEquals("done · item 1", (d.result as JsonObject)["body"]!!.jsonPrimitive.content, "the whole value, state changed")
        assertEquals("1", (d.result as JsonObject)["occ"]!!.jsonPrimitive.content, "the occurrence it acts on, in its value")
    }

    /** POP P6b (D209 ruling 1): the shell's open is one `open` op carrying the record's value with state OPENED; a stale ref sends
     *  nothing. */
    @Test
    fun anOpenIsOneOpenCarryingTheRecordsValue_P6b() {
        val b = backend()
        b.items = rec("claude:a" to value(1))
        val m = NoticeMirror(b)
        settle(b)
        m.open(NoticeRef("claude:a", "1"))
        m.open(NoticeRef("claude:a", "2"))
        settle(b)
        assertEquals(listOf(Notices.OPEN), b.submitted.map { it.action }, "a stale ref sends nothing")
        assertEquals(Notices.OPENED, (b.submitted[0].result as JsonObject)["state"]!!.jsonPrimitive.content)
    }

    /** POP P6b (D209 ruling 2): a card is asked for once while it is on its way; one the PC refuses is kept in words for his tap —
     *  a card it does not hold is not asked for again at a welcome, one it could not read is; the PC's own lane reads its store. */
    @Test
    fun aCardIsAskedOnceAndARefusalIsKeptInWords_P6b() {
        val asked = CopyOnWriteArrayList<String>()
        val got = CopyOnWriteArrayList<String>()
        val store = mapOf("decks/ok" to buildJsonObject { put("title", "T") })
        val f = wm.damage.core.app.DeckFetch.local { s -> asked += s; if (s == "decks/bad") throw java.io.IOException("unreadable") else store[s] }
        f.attach { a, _ -> got += a }
        // POP P6bG: ONE evaluation decides, and it covers what is asserted. The PC's lane asks on the fetch's one thread in the
        // order wanted, so the card that lands is wanted last: when it is here the other two have been asked and refused. (The
        // old wait, `got.size == 1 && pending().size == 1` with the card wanted first, was true between the second refusal and
        // the third ask: red 4 and 7 runs of 20.)
        f.want("decks/none"); f.want("decks/bad"); f.want("elsewhere/x"); f.want("decks/ok")
        waitUntilBlocking { got.size == 1 }
        assertEquals(listOf("decks/none", "decks/bad", "decks/ok"), asked.toList(), "each asked once, in the order wanted; no other scope")
        assertEquals(listOf("decks/bad"), f.pending(), "a card the PC holds none of is not asked again; one it could not read is")
        assertTrue(f.why("decks/none").startsWith("The PC has no such card"), f.why("decks/none"))
        assertTrue(f.why("decks/bad").startsWith("The PC could not send the card"), f.why("decks/bad"))
        f.close()
    }

    private fun waitUntilBlocking(test: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!test()) { check(System.currentTimeMillis() < end) { "never" }; Thread.sleep(5) }
    }

    /** Pin (L1 A-M1): the PC's mirror (its cursor in memory) follows the top while no stack runs, so a stack started
     *  later pops nothing raised before it; the phone's (its cursor on disk) waits for its shell. */
    @Test
    fun withNoShellThePcsCursorFollowsTheTop() {
        val b = backend()
        b.items = rec("torrent:a" to value(1))
        val m = NoticeMirror(b)
        settle(b)
        b.move { items = items + rec("torrent:b" to value(2)) }
        assertEquals(NoticeMirror.Cursor(7, 2), m.cursor)
        val s = Sink()
        m.attach(s)
        settle(b)
        assertEquals(emptyList(), s.popped, "raised while no stack ran: not popped at the attach")
    }
}
