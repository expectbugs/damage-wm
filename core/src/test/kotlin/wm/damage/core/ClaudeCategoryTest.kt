package wm.damage.core

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import wm.damage.core.app.DeckFetch
import wm.damage.core.app.NoticeAnswer
import wm.damage.core.app.NoticeInput
import wm.damage.core.app.NoticeRecord
import wm.damage.core.app.NoticeRef
import wm.damage.core.app.Notices
import wm.damage.core.app.WindowState
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.HostSetting
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.SettingsCore
import wm.damage.core.shell.Shell
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Face
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.SimTransport
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.windows.files.LocalFilesProvider

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P6c: the shell's `Claude` Settings category (the card's style rows and `Notify · deck`) and the card a deck's file in Files'
 * `Claude` location opens ([Shell.services] `openCard`). Made-up decks and cards; a shell on the simulator; a temp directory.
 */
class ClaudeCategoryTest {

    private class Input : NoticeInput {
        val opened = CopyOnWriteArrayList<NoticeRef>()
        val dismissed = CopyOnWriteArrayList<NoticeRef>()
        val reshown = AtomicInteger()
        override fun read(ref: NoticeRef) {}
        override fun dismiss(ref: NoticeRef) { dismissed += ref }
        override fun open(ref: NoticeRef) { opened += ref }
        override fun minute() {}
        override fun answer(ref: NoticeRef, a: NoticeAnswer, at: Long) {}
        override fun reshowAsks() { reshown.incrementAndGet() }
    }

    /** A face whose measure follows the spec (its size, the mono face wider, bold wider): the style rows move what it measures. */
    private class SizedText : TextRasterizer by FakeText() {
        override fun measure(text: String, font: FontSpec): Int =
            text.length * (font.sizePx * (if (font.face == Face.MONO) 6 else 5) / 10 + if (font.bold) 1 else 0)
        override fun metrics(font: FontSpec) = FontMetrics(font.sizePx * 3 / 4, font.sizePx / 4, font.sizePx)
    }

    private class Rig(scope: CoroutineScope, tmp: Path, input: NoticeInput, text: TextRasterizer) {
        val sim = GlassFirmwareSim()
        val transport = SimTransport(sim, scope, SimTransport.Timing(instant = true))
        val shell = Shell(text, transport, Persistence(tmp.resolve("s.json")), null, scope) { Shell.LocalClock(12, 0, "12:00", "PM") }
        init { shell.noticeInput = input }
    }

    private suspend fun settle(shell: Shell) =
        waitUntil(10_000, 10, { "shell did not settle: ${shell.quiescenceReport()}" }) { shell.isQuiescent() }

    private fun test(name: String, input: Input = Input(), text: TextRasterizer = FakeText(), cards: Map<String, JsonObject> = emptyMap(),
                     body: suspend (Rig, Input, Lane) -> Unit): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-claude-$name")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val r = Rig(scope, tmp, input, text)
            val lane = Lane(cards)
            // POP P6cF §1: the fetch on a DIRECT executor — the lane's answer, the card's parse and the shell's post all run inside the
            // loop call that wants the card, so the post is counted (`queued`) before that call returns and [settle] waits for what it
            // does. On its own thread the post could come after a settle had decided (4 red of 20, the live ask's read of `reshown`)
            DeckFetch(lane) { it.run() }.also { f -> lane.fetch = f; r.shell.deckFetch = f; f.attach(r.shell.deckSink) }
            r.shell.start(); settle(r.shell)
            body(r, input, lane)
            r.shell.stop()
        } finally {
            scope.cancel(); tmp.toFile().deleteRecursively()
        }
    }

    /** Each scope asked is answered at once from [cards]; one not there is refused as the PC refuses a scope that names nothing. */
    private class Lane(val cards: Map<String, JsonObject>) : DeckFetch.Lane {
        lateinit var fetch: DeckFetch
        val held = CopyOnWriteArrayList<String>()
        override fun up() = true
        override fun hold(scope: String): Boolean {
            held += scope
            val c = cards[scope]
            if (c != null) fetch.described(scope, c)
            else fetch.refused(scope, wm.damage.core.app.Answer.Refused("$scope names nothing on this PC", wm.damage.core.app.Answer.UNKNOWN))
            return true
        }
        override fun release(scope: String) {}
    }

    private fun category(r: Rig): List<HostSetting> =
        r.shell.onLoop { r.shell.settingsApps() }.single { it.first == "Claude" }.second

    private suspend fun set(r: Rig, row: String, v: String) {
        val it = category(r).single { it.name == row }
        r.shell.onLoop { it.apply(v) }
        settle(r.shell)
    }

    private fun deckRec(thread: String): NoticeRecord = Notices.parse("claude:$thread", buildJsonObject {
        put("occ", "1"); put("raisedAt", 1_765_000_000_000L); put("source", "claude"); put("body", "Tonight's build")
        put("urgency", Notices.NORMAL); put("gatedBy", "Claude"); put("state", Notices.RAISED); put("doc", "decks/$thread")
        put("kind", Notices.NOTICE)
    })!!

    private fun askRec(thread: String): NoticeRecord = Notices.parse("claude:$thread", buildJsonObject {
        put("occ", "1"); put("raisedAt", 1_765_000_000_000L); put("source", "claude"); put("body", "Which build tonight?")
        put("urgency", Notices.NORMAL); put("gatedBy", "Claude"); put("state", Notices.RAISED); put("doc", "decks/$thread")
        put("kind", Notices.ASK); put("multi", false)
        put("choices", buildJsonArray { add(buildJsonObject { put("id", "a"); put("label", "The staged one") }) })
    })!!

    /** The PC's description of `decks/<id>` (`Decks.describe`'s shape), [extra] over it (a kind, a state, an ending). */
    private fun card(id: String, extra: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap()): JsonObject {
        fun spans(t: String) = buildJsonArray { add(buildJsonObject { put("text", t); put("marks", buildJsonArray {}) }) }
        return JsonObject(buildJsonObject {
            put("id", id); put("thread", id); put("title", "Tonight's build"); put("kind", "deck"); put("state", Notices.RAISED)
            put("document", buildJsonObject {
                put("kind", "document"); put("id", id); put("extractor", "deck")
                put("blocks", buildJsonArray {
                    add(buildJsonObject { put("id", "b0"); put("kind", "para"); put("spans", spans("The staged build draws the card.")) })
                })
            })
        } + extra)
    }

    // ------------------------------------------------------------------ the category

    /** Ruling 1: the category holds the four style rows an app has and `Notify · deck` — no `Popover width`, no `Ask on glass` — on
     *  the glasses and in Settings' description alike; Depth's resting word is "default" (the focused box's own plane). */
    @Test
    fun theClaudeCategoryHoldsTheStyleRowsAndNotifyDeckOnTheGlassesAndInTheDescription() = test("rows") { r, _, _ ->
        val rows = category(r)
        assertEquals(listOf("Font", "Font size", "Font style", "Depth", "Notify · deck"), rows.map { it.name })
        assertEquals(listOf("default", "default", "default", "default", "on"), r.shell.onLoop { rows.map { it.current() } })
        assertEquals(listOf("default", "0", "4", "8", "12", "16"), rows.single { it.name == "Depth" }.options())
        assertTrue(rows === category(r), "built once: Settings matches a staged row by identity")
        val desc = SettingsCore.describe(WindowState("settings", emptyMap()))
        val cat = desc["categories"]!!.jsonArray.map { it.jsonObject }.single { it["name"]!!.jsonPrimitive.content == "Claude" }
        val described = cat["rows"]!!.jsonArray.map { it.jsonObject }
        assertEquals(rows.map { it.name }, described.map { it["label"]!!.jsonPrimitive.content })
        assertEquals(listOf("claude", "claude", "claude", "claude", "settings"), described.map { it["window"]!!.jsonPrimitive.content })
        assertEquals("default", described.single { it["label"]!!.jsonPrimitive.content == "Depth" }["options"]!!.jsonArray.first()
            .jsonObject["label"]!!.jsonPrimitive.content)
        set(r, "Notify · deck", "off")
        assertEquals(false, r.shell.settings.notifyDeck, "the row is the shared field")
        assertEquals(JsonPrimitive(false), SettingsCore.encode(r.shell.settings)["notifyDeck"], "the item Settings' record carries")
    }

    /** Ruling 2 (L8): `Notify · deck` off — a deck's notice from Claude is not raised on the glasses and its card is not fetched; an
     *  ask passes every Notify row; on again, a deck's notice shows and its card is fetched at its arrival. */
    @Test
    fun notifyDeckOffRaisesNoDecksNoticeAndFetchesNothingAndAnAskPasses() = test("notify") { r, _, lane ->
        set(r, "Notify · deck", "off")
        r.shell.noticeFromRecord(deckRec("n1")); settle(r.shell)
        assertEquals(null to emptyList(), r.shell.onLoop { r.shell.notifications.current?.record to r.shell.notifications.queued() },
            "no box, none queued")
        assertEquals(emptyList(), lane.held.toList(), "its card is not fetched")
        r.shell.noticeFromRecord(askRec("q1")); settle(r.shell)
        assertEquals(NoticeRef("claude:q1", "1"), r.shell.onLoop { r.shell.notifications.current?.record }, "an ask passes")
        r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); settle(r.shell)
        set(r, "Notify · deck", "on")
        r.shell.noticeFromRecord(deckRec("n2")); settle(r.shell)
        assertTrue(r.shell.onLoop { listOfNotNull(r.shell.notifications.current) + r.shell.notifications.queued() }
            .any { it.record == NoticeRef("claude:n2", "1") }, "on: the deck's notice shows")
        assertTrue("decks/n2" in lane.held, "and its card is fetched")
    }

    /** Ruling 1: a card from Claude is drawn in its category's style — at the defaults exactly as before (the chrome's), with a Font
     *  size or a Font set it measures in that size or face, and its Depth places it in the plane map; any other box keeps plane 0. */
    @Test
    fun aCardFromClaudeTakesItsCategorysStyleAndDepthAndIsTheChromesAtTheDefaults() =
        test("style", text = SizedText(), cards = mapOf("decks/s1" to card("s1"))) { r, input, _ ->
        suspend fun open(): wm.damage.core.geom.Rect {
            assertEquals(null, r.shell.onLoop { r.shell.services.openCard("decks/s1", null) { error("a card is no text") } })
            waitUntil(5_000, 10, { "the card never opened" }) { r.shell.onLoop { r.shell.menuIsOpen } }
            settle(r.shell)
            return r.shell.onLoop { r.shell.menu.rect(r.shell.layout)!! }
        }
        suspend fun close() { r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell) }
        val base = open()
        val menuPlane = r.shell.onLoop { r.shell.planesForTest().single { it.rect == base }.disparity }
        assertEquals(0, menuPlane, "at the defaults the card is the focused box's plane")
        close()
        set(r, "Font size", category(r).single { it.name == "Font size" }.options().last())
        val big = open()
        assertTrue(big.w > base.w || big.h > base.h, "a larger size measures larger: $base → $big")
        close()
        set(r, "Font size", "default")
        assertEquals(base, open(), "back at the default: the same box")
        close()
        set(r, "Font", "JetBrains Mono")
        val mono = open()
        assertNotEquals(base, mono, "another face measures otherwise")
        close()
        set(r, "Font", "default")
        set(r, "Depth", "12")
        val deep = open()
        assertEquals(12, r.shell.onLoop { r.shell.planesForTest().single { it.rect == deep }.disparity }, "its Depth")
        close()
        assertEquals(emptyList(), input.opened + input.dismissed, "opened from Files: nothing is sent to the record")
    }

    // ------------------------------------------------------------------ Files' open (ruling 4)

    /** Ruling 4: a deck's file opens as its card and sends nothing (that occurrence is over); an ended one says how it ended in a last
     *  line; a file the PC reads as no card opens as text; a live ask opens its ask (the asks popped again), not a card. */
    @Test
    fun aDecksFileOpensAsItsCardAnEndedOneSaysItsEndingAndNoCardOpensAsText() {
        val ended = buildJsonObject {
            put("id", "e1"); put("state", Notices.ANSWERED); put("labels", buildJsonArray { add(JsonPrimitive("The staged one")) })
            put("answer", buildJsonObject { put("choices", buildJsonArray { add(JsonPrimitive("a")) }) }); put("at", 1_765_000_000_000L)
        }
        val cards = mapOf("decks/d1" to card("d1"),
            "decks/e1" to card("e1", mapOf("kind" to JsonPrimitive(Notices.ASK), "state" to JsonPrimitive(Notices.ANSWERED), "ending" to ended)),
            "decks/q1" to card("q1", mapOf("kind" to JsonPrimitive(Notices.ASK))))
        test("files", cards = cards) { r, input, _ ->
            val text = AtomicInteger()
            suspend fun open(id: String) {
                r.shell.onLoop { r.shell.services.openCard("decks/$id", null) { text.incrementAndGet() } }
                settle(r.shell)
            }
            open("d1")
            assertEquals(Triple(true, "Tonight's build", listOf("The staged build draws the card.")),
                r.shell.onLoop { Triple(r.shell.menuIsOpen, r.shell.menuTitle, r.shell.deckWords) })
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
            open("e1")
            val words = r.shell.onLoop { r.shell.deckWords }
            assertTrue(words.last().startsWith("Answered: The staged one"), "its ending, last: $words")
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
            open("x9")
            assertEquals(1 to false, text.get() to r.shell.onLoop { r.shell.menuIsOpen }, "no card: opened as text, no box")
            val before = input.reshown.get()
            open("q1")
            assertEquals(1 to false, input.reshown.get() - before to r.shell.onLoop { r.shell.menuIsOpen }, "a live ask: its ask again, no card")
            assertEquals(emptyList(), input.opened + input.dismissed, "nothing is sent to the record")
        }
    }

    /** Ruling 4: on the dark panel nothing opens from Files — the words say why — and a card that lands while it is dark does not open. */
    @Test
    fun onTheDarkPanelACardFromFilesDoesNotOpen() = test("dark", cards = mapOf("decks/d1" to card("d1"))) { r, input, lane ->
        r.shell.silentPacingMs = 600_000
        r.sim.setSilent(true)
        waitUntil(10_000, 5, { "never asleep" }) { r.shell.glassesAsleep }
        settle(r.shell)
        val said = r.shell.onLoop { r.shell.services.openCard("decks/d1", null) { error("not as text either") } }
        settle(r.shell)
        assertEquals("The panel is dark: nothing opens" to false, said to r.shell.onLoop { r.shell.menuIsOpen })
        assertEquals(emptyList(), lane.held.toList(), "nothing fetched")
        assertEquals(emptyList(), input.opened + input.dismissed)
    }

    // ------------------------------------------------------------------ the location (ruling 3)

    /** Ruling 3: the PC's deck store is the location `Claude`, kind `claude`, while its directory exists — not before. */
    @Test
    fun theDeckStoreIsTheClaudeLocationWhileItExists() {
        val tmp = Files.createTempDirectory("damage-claude-loc")
        try {
            val decks = tmp.resolve("decks")
            val p = LocalFilesProvider(Files.createDirectories(tmp.resolve("books")), tmp.resolve("trash"), opener = { error("nothing is opened") },
                decoder = null, mountsFile = tmp.resolve("no-mounts"), decksDir = decks)
            assertEquals(emptyList(), p.locations().filter { it.kind == "claude" }, "no store yet: no location")
            Files.createDirectories(decks)
            assertEquals(listOf("Claude" to decks.toString()), p.locations().filter { it.kind == "claude" }.map { it.label to it.path })
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }
}
