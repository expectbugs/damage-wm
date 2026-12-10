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
import wm.damage.core.app.Item
import wm.damage.core.app.Notices
import wm.damage.core.app.Record
import wm.damage.core.app.WindowState
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.HostSetting
import wm.damage.core.shell.MenuSurface
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.SettingsCore
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellSettings
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Face
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.SimTransport
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.windows.files.FilesGlasses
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
                     setup: (Rig) -> Unit = {}, body: suspend (Rig, Input, Lane) -> Unit): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-claude-$name")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val r = Rig(scope, tmp, input, text)
            setup(r)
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

    /** Each scope asked is answered at once from [cards] (one in [later] only at [land]: a card that comes late); one not there is
     *  refused as the PC refuses a scope that names nothing. */
    private class Lane(val cards: Map<String, JsonObject>) : DeckFetch.Lane {
        lateinit var fetch: DeckFetch
        val held = CopyOnWriteArrayList<String>()
        val later: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        override fun up() = true
        override fun hold(scope: String): Boolean {
            held += scope
            if (scope !in later) land(scope)
            return true
        }
        fun land(scope: String) {
            val c = cards[scope]
            if (c != null) fetch.described(scope, c)
            else fetch.refused(scope, wm.damage.core.app.Answer.Refused("$scope names nothing on this PC", wm.damage.core.app.Answer.UNKNOWN))
        }
        override fun release(scope: String) {}
    }

    /** A window in front that a menu opens over (Files' place in the late card's case). */
    private class Owner : DamageWindow("owner", "Owner", wm.damage.core.gfx.IconKind.FILES) {
        private val model = wm.damage.core.shell.ListModel()
        override fun view(): wm.damage.core.shell.WindowView = wm.damage.core.shell.WindowView.ListView(model, { 4 },
            paintRow = { _, _, _, _ -> }, paintLens = { _, _, _ -> }, onCommit = {})
        override fun summary() = Summary("4 rows")
        override fun saveState(): JsonObject = buildJsonObject {}
        override fun restoreState(state: JsonObject) {}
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

    /** Ruling 1: the category holds the four style rows an app has, POP P7w's `Popover width` (a card's cap; "global" = Global's row) and
     *  `Notify · deck` — no `Ask on glass` — on the glasses and in Settings' description alike; Depth's resting word is "default" (the
     *  focused box's own plane). */
    @Test
    fun theClaudeCategoryHoldsTheStyleRowsAndNotifyDeckOnTheGlassesAndInTheDescription() = test("rows") { r, _, _ ->
        val rows = category(r)
        assertEquals(listOf("Font", "Font size", "Font style", "Depth", "Popover width", "Notify · deck"), rows.map { it.name })
        assertEquals(listOf("default", "default", "default", "default", "global", "on"), r.shell.onLoop { rows.map { it.current() } })
        assertEquals(listOf("default", "0", "4", "8", "12", "16"), rows.single { it.name == "Depth" }.options())
        assertEquals(listOf("global", "248", "320", "400", "480", "608"), rows.single { it.name == "Popover width" }.options())
        assertTrue(rows === category(r), "built once: Settings matches a staged row by identity")
        val desc = SettingsCore.describe(WindowState("settings", emptyMap()))
        val cat = desc["categories"]!!.jsonArray.map { it.jsonObject }.single { it["name"]!!.jsonPrimitive.content == "Claude" }
        val described = cat["rows"]!!.jsonArray.map { it.jsonObject }
        assertEquals(rows.map { it.name }, described.map { it["label"]!!.jsonPrimitive.content })
        assertEquals(listOf("claude", "claude", "claude", "claude", "claude", "settings"), described.map { it["window"]!!.jsonPrimitive.content })
        assertEquals(described.single { it["label"]!!.jsonPrimitive.content == "Popover width" }["options"]!!.jsonArray.map { it.jsonObject["label"]!!.jsonPrimitive.content },
            rows.single { it.name == "Popover width" }.options(), "the width's words are the description's")
        assertEquals("default", described.single { it["label"]!!.jsonPrimitive.content == "Depth" }["options"]!!.jsonArray.first()
            .jsonObject["label"]!!.jsonPrimitive.content)
        set(r, "Popover width", "608")
        assertEquals(608, r.shell.settings.appStyle(SettingsCore.CLAUDE).popoverWidth, "the row is the card's own width, on `app.claude`")
        assertEquals(480, r.shell.settings.popoverWidth, "Global's row is untouched")
        set(r, "Popover width", "global")
        assertEquals(480, r.shell.settings.popoverWidthOf(SettingsCore.CLAUDE), "global: Global's row")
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
        assertEquals(emptyList(), input.opened + input.dismissed, "opened from Files: nothing is sent to the record")
    }

    /** POP P6cF ruling 1 (P6c-V1 finding 1; `CLAUDE.md`: popups FORWARD): at Global Depth 8 every value of the card's Depth row puts
     *  the card forward of the content it covers and forward of the box beneath it (the ask whose card row opened it). */
    @Test
    fun aCardsDepthIsClampedForwardOfTheContentAndOfTheBoxBeneathIt() =
        test("depth", cards = mapOf("decks/q1" to card("q1", mapOf("kind" to JsonPrimitive(Notices.ASK))))) { r, _, _ ->
        r.shell.updateSettings { it.copy(depth = 8) }; settle(r.shell)
        r.shell.noticeFromRecord(askRec("q1")); settle(r.shell)
        for (v in category(r).single { it.name == "Depth" }.options()) {
            set(r, "Depth", v)
            waitUntil(8_000, 20, { "the ask never took focus (Depth $v)" }) {
                r.shell.onLoop { r.shell.notifications.active && r.shell.notifications.focused && !r.shell.menuIsOpen } }
            settle(r.shell)
            r.shell.postGesture(EvenHubMsg.EV_CLICK)              // its card row: the card over the ask, which waits beneath it
            waitUntil(5_000, 10, { "the card never opened (Depth $v)" }) { r.shell.onLoop { r.shell.menuIsOpen } }
            settle(r.shell)
            val (card, content, beneath) = r.shell.onLoop {
                val planes = r.shell.planesForTest()
                val box = r.shell.menu.rect(r.shell.layout)!!
                Triple(planes.single { it.rect == box }.disparity, planes.single { it.rect == r.shell.layout.content }.disparity,
                    r.shell.noticePlaneForTest()?.let { n -> planes.single { it.rect == n }.disparity })
            }
            assertEquals(8, content, "Global Depth 8: the content's plane")
            assertTrue(card < content, "Depth $v: the card ($card) is forward of the content ($content)")
            assertTrue(beneath != null && card < beneath, "Depth $v: the card ($card) is forward of the ask beneath it ($beneath)")
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)   // the card closes; the ask comes up again
        }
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
            assertTrue(words.last().startsWith("Answered: The staged one · ") && words.last().contains(" 2025, "),
                "its ending, last, its date said (not today): $words")
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
            open("x9")
            assertEquals(1 to false, text.get() to r.shell.onLoop { r.shell.menuIsOpen }, "no card: opened as text, no box")
            val before = input.reshown.get()
            open("q1")
            assertEquals(1 to false, input.reshown.get() - before to r.shell.onLoop { r.shell.menuIsOpen }, "a live ask: its ask again, no card")
            assertEquals(emptyList(), input.opened + input.dismissed, "nothing is sent to the record")
        }
    }

    /** POP P6cF ruling 2 (P6c-V1 finding 2): a live ask Quiet hours hold, opened from Files — no mirror pops it until they end, so
     *  its card opens, saying so last. */
    @Test
    fun aLiveAskQuietHoursHoldOpensFromFilesAsItsCardSayingWhenItShows() {
        val until = System.currentTimeMillis() + 2 * 3_600_000L
        val cards = mapOf("decks/h1" to card("h1", mapOf("kind" to JsonPrimitive(Notices.ASK), "heldUntil" to JsonPrimitive(until))))
        test("held", cards = cards) { r, input, _ ->
            val before = input.reshown.get()
            r.shell.onLoop { r.shell.services.openCard("decks/h1", null) { error("a card is no text") } }
            settle(r.shell)
            val words = r.shell.onLoop { r.shell.deckWords }
            assertTrue(words.lastOrNull()?.startsWith("Asked; Quiet hours hold it until ") == true, "held: its card, saying until when: $words")
            assertEquals(0, input.reshown.get() - before, "no ask popped again")
            assertEquals(emptyList(), input.opened + input.dismissed, "nothing is sent to the record")
        }
    }

    /** POP P6cF ruling 4 (P6c-V1 finding 5): a card that lands after he opened something else never replaces it — it is kept, and
     *  his next open of the file shows it at once, nothing fetched again. */
    @Test
    fun aLateCardNeverReplacesAMenuOpenedSinceAndTheNextOpenShowsIt() {
        val owner = Owner()
        test("late", cards = mapOf("decks/l1" to card("l1")), setup = { it.shell.register(owner) }) { r, _, lane ->
            lane.later += "decks/l1"
            r.shell.services.runOnShell { r.shell.services.openWindow("owner", null) }; settle(r.shell)
            assertEquals(null, r.shell.onLoop { r.shell.services.openCard("decks/l1", owner) { error("a card is no text") } })
            settle(r.shell)
            assertTrue(r.shell.onLoop { r.shell.services.openMenu(MenuSurface.Spec("Actions",
                listOf(MenuSurface.Item("Delete"), MenuSurface.Item("Open")), onCommit = {}), owner) }, "his menu opens")
            settle(r.shell)
            lane.land("decks/l1"); settle(r.shell)                     // the card lands after it
            assertEquals(true to "Actions", r.shell.onLoop { r.shell.menuIsOpen to r.shell.menuTitle }, "the menu he opened stays up")
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)  // he closes it (a row that does nothing)
            assertEquals(false, r.shell.onLoop { r.shell.menuIsOpen })
            assertEquals(null, r.shell.onLoop { r.shell.services.openCard("decks/l1", owner) { error("a card is no text") } })
            settle(r.shell)
            assertEquals(true to "Tonight's build", r.shell.onLoop { r.shell.menuIsOpen to r.shell.menuTitle }, "his next open: the card at once")
            assertEquals(listOf("decks/l1"), lane.held.toList(), "nothing fetched again")
        }
    }

    /** POP P6e (ruling 9; P6c and P6d met at their merge): the PC's description of `decks/<id>` holding a 304 x 96 picture at
     *  `decks/<id>/0` between two paragraphs, [extra] over it. */
    private fun pictureCard(id: String, extra: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap()): JsonObject {
        fun spans(t: String) = buildJsonArray { add(buildJsonObject { put("text", t); put("marks", buildJsonArray {}) }) }
        return JsonObject(card(id) + ("document" to buildJsonObject {
            put("kind", "document"); put("id", id); put("extractor", "deck")
            put("blocks", buildJsonArray {
                add(buildJsonObject { put("id", "b0"); put("kind", "para"); put("spans", spans("The van at the gate.")) })
                add(buildJsonObject { put("id", "b1"); put("kind", "image"); put("ref", "decks/$id/0"); put("w", 304); put("h", 96) })
                add(buildJsonObject { put("id", "b2"); put("kind", "para"); put("spans", spans("Taken from the porch.")) })
            })
        }) + extra)
    }

    /** POP P6e: the open card's picture lines, all of them landed and in sight, and the glass as the shell believes it, both lenses —
     *  POP P6eF (the review's b5b): read in ONE idle turn of the loop ([Shell.sampleIdle]), settled again and asked again until the
     *  shell sits idle, as `OverlayCachedPaintTest`'s rig samples. */
    private suspend fun pictureLanded(r: Rig, what: String) {
        var read: Triple<Set<Int>, Set<Int>, List<Int>>? = null
        repeat(2_000) { if (read == null) { settle(r.shell); read = r.shell.sampleIdle {
            val m = r.shell.menu
            val b = m.bodyOf(m.current()!!, r.shell.layout)!!
            val lines = b.lines.indices.filter { it < m.scroll + b.visible && it >= m.scroll && b.lines[it].art?.image != null }.toSet()
            val diffs = listOf(true, false).map { left ->
                val e = OracleWalkTest.quantised(r.shell.comp.expectedLens(left)); val ctx = if (left) r.sim.left else r.sim.right
                var n = 0
                for (y in 0 until 480) for (x in 0 until 640) {
                    val v = ctx.panel[y * ctx.stride + (x shr 1)].toInt() and 0xFF
                    if ((if (x and 1 == 0) v shr 4 else v and 0x0F) * 17 != e[x, y]) n++
                }
                n
            }
            Triple(lines, m.landed, diffs)
        } } }
        val (lines, landed, diffs) = read ?: throw AssertionError("$what: the shell never sat idle for a sample — ${r.shell.quiescenceReport()}")
        assertTrue(lines.size == 4, "$what: the shape guard: the picture's four lines are in sight ($lines)")
        assertEquals(lines, landed, "$what: every line of the picture landed")
        assertEquals(listOf(0, 0), diffs, "$what: the glass as believed (pixels differing, left and right)")
    }

    /**
     * POP P6e (ruling 9): a deck's file holding a picture, opened from Files' `Claude` location — the picture asked for at the open, the
     * card ending on how it ended, the picture landing a line a flush after the card's own flush; and the same for a card that landed
     * while he had a menu up, kept, and opened at his next open of the file.
     */
    @Test
    fun aCardWithAPictureFromFilesAsksForItAtTheOpenAndLandsItALineAFlush() {
        val owner = Owner()
        val ended = buildJsonObject {
            put("id", "f1"); put("state", Notices.ANSWERED); put("labels", buildJsonArray { add(JsonPrimitive("The staged one")) })
            put("answer", buildJsonObject { put("choices", buildJsonArray { add(JsonPrimitive("a")) }) }); put("at", 1_765_000_000_000L)
        }
        val strip = photoStrip(304, 96, 5)
        val cards = mapOf("decks/f1" to pictureCard("f1", mapOf("kind" to JsonPrimitive(Notices.ASK), "state" to JsonPrimitive(Notices.ANSWERED), "ending" to ended)),
            "decks/f1/0" to wm.damage.core.app.Decks.describePicture("f1", 0, strip),
            "decks/l2" to pictureCard("l2"), "decks/l2/0" to wm.damage.core.app.Decks.describePicture("l2", 0, strip))
        test("pictures", cards = cards, setup = { it.shell.register(owner) }) { r, input, lane ->
            r.shell.services.runOnShell { r.shell.services.openWindow("owner", null) }; settle(r.shell)
            val n0 = r.shell.flushesSubmitted
            assertEquals(null, r.shell.onLoop { r.shell.services.openCard("decks/f1", owner) { error("a card is no text") } })
            pictureLanded(r, "the ended card from Files")
            assertTrue("decks/f1/0" in lane.held, "its picture asked for at the open: ${lane.held}")
            val words = r.shell.onLoop { r.shell.deckWords }
            assertTrue(words.last().startsWith("Answered: The staged one · "), "its ending, its last line: $words")
            assertTrue(r.shell.flushesSubmitted - n0 >= 1 + 4, "the card's flush, then a line a flush: ${r.shell.flushesSubmitted - n0} flushes")
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)

            lane.later += "decks/l2"
            assertEquals(null, r.shell.onLoop { r.shell.services.openCard("decks/l2", owner) { error("a card is no text") } })
            settle(r.shell)
            assertTrue(r.shell.onLoop { r.shell.services.openMenu(MenuSurface.Spec("Actions",
                listOf(MenuSurface.Item("Delete"), MenuSurface.Item("Open")), onCommit = {}), owner) }, "his menu opens")
            settle(r.shell)
            lane.land("decks/l2"); settle(r.shell)                     // the card lands under his menu: kept
            assertEquals("Actions", r.shell.onLoop { r.shell.menuTitle }, "the menu he opened stays up")
            r.shell.postGesture(EvenHubMsg.EV_CLICK); settle(r.shell)
            val n1 = r.shell.flushesSubmitted
            assertEquals(null, r.shell.onLoop { r.shell.services.openCard("decks/l2", owner) { error("a card is no text") } })
            pictureLanded(r, "the kept card at his next open")
            assertEquals("Tonight's build", r.shell.onLoop { r.shell.menuTitle })
            assertTrue("decks/l2/0" in lane.held, "its picture asked for at that open: ${lane.held}")
            assertTrue(r.shell.flushesSubmitted - n1 >= 1 + 4, "the card's flush, then a line a flush: ${r.shell.flushesSubmitted - n1} flushes")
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
            val locs = p.locations()
            assertEquals(listOf("Claude" to decks.toString()), locs.filter { it.kind == "claude" }.map { it.label to it.path })
            // POP P6cF (P6c-V1 finding 4 (i)): what Files' open takes for a deck there — a deck's own file only
            val names = listOf("k1.json", "k1.answer.json", "notes.txt", "My notes.json")
            for (n in names) Files.writeString(decks.resolve(n), "{}")
            assertEquals(names.sorted(), p.list(decks.toString(), showHidden = false).map { it.name }.sorted(), "listed as any folder's files")
            assertEquals(listOf("k1", null, null, null), names.map { FilesGlasses.deckIdIn("$decks/$it", locs) })
            assertEquals(null, FilesGlasses.deckIdIn("${tmp.resolve("books")}/k1.json", locs), "a deck's name elsewhere is a file")
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    /** POP P6cF (P6c-V1 finding 4 (ii)): the PC reads `Notify · deck` from Settings' record as Settings writes it — off is off, on or
     *  absent is on (a wrong key would read "on" for ever and the tool would say "recorded" while the glasses raise nothing). */
    @Test
    fun thePcReadsNotifyDeckFromSettingsRecordAsSettingsWritesIt() {
        fun items(from: ShellSettings, to: ShellSettings) = SettingsCore.diff(from, to, at = 5L)
            .associate { Record.key(SettingsCore.WINDOW, it.targets.single()) to Item(it.result, "phone", 5L) }
        val off = ShellSettings(notifyDeck = false)
        assertEquals(false, SettingsCore.notifyDeckIn(items(ShellSettings(), off)), "off, as Settings writes it")
        assertEquals(true, SettingsCore.notifyDeckIn(items(off, ShellSettings())), "on again")
        assertEquals(true, SettingsCore.notifyDeckIn(emptyMap()), "absent: on")
    }
}
