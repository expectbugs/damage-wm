package wm.damage.core

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import wm.damage.core.app.Answer
import wm.damage.core.app.Item
import wm.damage.core.app.Kind
import wm.damage.core.app.Op
import wm.damage.core.app.OpId
import wm.damage.core.app.Record
import wm.damage.core.app.WindowState
import wm.damage.core.content.ContentProvider
import wm.damage.core.content.LocalContent
import wm.damage.core.shell.WindowView
import wm.damage.core.windows.reader.ReaderAnchor
import wm.damage.core.windows.reader.ReaderCore

/**
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * Build S1-1, package P4 — Reader's core (`CONTRACT.md` §12): its description, `resolve`, and each action as the PC's
 * record judges it — the place (a position), the bookmark (a register, one per book: it gained a book id), the book
 * read most recently (arrival order, never a loss), the glasses' rows, reset progress (a removal, cancel first as built).
 */
class ReaderCoreTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val rig = ReaderRig(scope)

    @AfterTest
    fun tearDown() {
        rig.close()
        scope.cancel()
    }

    private fun item(name: String, v: kotlinx.serialization.json.JsonElement, by: String = "local") =
        Record.key(ReaderCore.WINDOW, name) to Item(v, by, 1L)

    private fun ask(h: wm.damage.core.app.AppHost, device: String, n: Long, action: String, target: String,
                    result: kotlinx.serialization.json.JsonElement, at: Long): Answer {
        val got = java.util.concurrent.CopyOnWriteArrayList<Answer>()
        h.act(Op(device, OpId.Queued("s-$device", n), ReaderCore.WINDOW, action, listOf(target), result, at = at)) { got += it }
        h.executor.call {}
        return got.single()
    }

    @Test
    fun theDescriptionNamesTheShelfTheActionsAndTheGlassesRows(): Unit = runBlocking {
        rig.writeBooks()
        Files.createDirectories(rig.books.resolve("series"))
        Files.writeString(rig.books.resolve("series/gamma.txt"), "GAMMA\n\nOne paragraph.\n")
        val core = ReaderCore(LocalContent(rig.books), scope)
        val done = java.util.concurrent.CountDownLatch(1)
        core.addShelfListener { _, _ -> done.countDown() }
        core.refreshLibrary()
        done.await()
        val alpha = core.library.first { it.title.equals("alpha", true) }.id
        val st = WindowState(ReaderCore.WINDOW, mapOf(
            item(ReaderCore.placeItem(alpha), JsonPrimitive(ReaderAnchor(1234).format())),
            item(ReaderCore.bookmarkItem(alpha), JsonPrimitive(ReaderAnchor(99).format())),
            item(ReaderCore.RECENT, JsonPrimitive(alpha)),
            item(ReaderCore.SCROLL_LINES, JsonPrimitive(3)),
        ))
        val d = core.describe(st)
        assertEquals("reader", d["id"]!!.jsonPrimitive.content)
        assertEquals("view", d["min"]!!.jsonPrimitive.content)
        val shelf = d["shelf"]!!.jsonObject
        assertEquals(listOf("series"), shelf["folders"]!!.jsonArray.map { it.jsonPrimitive.content })
        val books = shelf["books"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, books.size, "the root's own books; the folder's are under it")
        val a = books.first { it["id"]!!.jsonPrimitive.content == alpha }
        for (k in listOf("id", "title", "author", "bytes", "folder", "fraction")) assertTrue(k in a, "book field $k: $a")
        assertEquals(JsonNull, a["fraction"], "the fraction waits for the reader index (P5)")
        assertEquals(1234, ReaderAnchor.parse(a["place"]!!.jsonPrimitive.content)!!.offset)
        assertEquals(alpha, d["recent"]!!.jsonPrimitive.content)
        assertEquals(listOf("open", "place", "bookmark", "jump", "rescan", "reset"),
            d["actions"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
        // POP P4s: what a page reads of a confirm is as it was
        assertEquals(mapOf("reset" to "\"cancel first\""), d["actions"]!!.jsonArray.map { it.jsonObject }.filter { "confirm" in it }
            .associate { it["id"]!!.jsonPrimitive.content to it["confirm"].toString() })
        val settings = d["settings"]!!.jsonArray.associate { it.jsonObject["id"]!!.jsonPrimitive.content to it.jsonObject["value"]!! }
        assertEquals(JsonPrimitive(3), settings[ReaderCore.SCROLL_LINES])
        assertEquals(JsonPrimitive(false), settings[ReaderCore.SCROLL_ACCEL], "a row the record lacks shows its default")
        assertEquals(JsonPrimitive(0), settings[ReaderCore.SIZE])
        // levels by address
        val folder = core.level(st, "folder:series")!!
        assertEquals(listOf("gamma"), folder["books"]!!.jsonArray.map { it.jsonObject["title"]!!.jsonPrimitive.content.lowercase() })
        assertEquals(alpha, core.level(st, "book:$alpha")!!["id"]!!.jsonPrimitive.content)
        assertNull(core.level(st, "book:nope"))
        assertNull(core.level(st, "folder:nope"))
        assertNull(core.level(st, "chapter:1"))
    }

    @Test
    fun resolveFindsABook_asksTheSourceItselfBeforeGone_andIgnoresOtherAddresses(): Unit = runBlocking {
        val ids = rig.writeBooks()
        val inner = LocalContent(rig.books)
        val freshAsks = AtomicInteger()
        val counting = object : ContentProvider {
            override fun library() = inner.library()
            override fun library(fresh: Boolean): List<wm.damage.core.content.BookMeta> {
                if (fresh) freshAsks.incrementAndGet()
                return inner.library()
            }
            override fun openBook(id: String) = inner.openBook(id)
        }
        val core = ReaderCore(counting, scope)
        val r = core.resolve("book:${ids[0]}")
        assertIs<ReaderCore.Resolved.Book>(r)
        assertEquals(ids[0], r.meta.id)
        assertEquals(0, freshAsks.get(), "a hit needs no fresh listing")
        assertEquals(ReaderCore.Resolved.Gone, core.resolve("book:no-such-book"))
        assertEquals(1, freshAsks.get(), "a miss asks the source itself before it says gone")
        assertNull(core.resolve("mail:whatever"))
        assertNull(core.resolve("book:"))
    }

    @Test
    fun eachActionAsTheRecordJudgesIt(): Unit = runBlocking {
        assertEquals(Kind.POSITION, ReaderCore.ACTIONS.spec("reader", ReaderCore.PLACE)!!.kind)
        for (a in listOf(ReaderCore.BOOKMARK, ReaderCore.SET, ReaderCore.OPEN))
            assertEquals(Kind.REGISTER, ReaderCore.ACTIONS.spec("reader", a)!!.kind, a)
        assertEquals(Kind.REMOVE, ReaderCore.ACTIONS.spec("reader", ReaderCore.RESET)!!.kind)
        assertNull(ReaderCore.ACTIONS.spec("reader", "jump"), "jump moves the view; the place follows at the save point")
        assertNull(ReaderCore.ACTIONS.spec("music", ReaderCore.PLACE))

        val h = rig.pc()
        val p10 = JsonPrimitive(ReaderAnchor(10).format())
        val p20 = JsonPrimitive(ReaderAnchor(20).format())
        // the place: the latest input wins (L1 C1); an older one arriving later changes nothing
        assertIs<Answer.Seen>(ask(h, "phone", 1, ReaderCore.PLACE, ReaderCore.placeItem("a"), p10, at = 10))
        assertIs<Answer.Seen>(ask(h, "web", 1, ReaderCore.PLACE, ReaderCore.placeItem("a"), p20, at = 20))
        assertIs<Answer.Seen>(ask(h, "phone", 2, ReaderCore.PLACE, ReaderCore.placeItem("a"), JsonPrimitive(ReaderAnchor(11).format()), at = 15))
        assertEquals(p20, rig.place(h, "a")!!.value)
        // the book read most recently: two devices opening different books, the later wins
        assertIs<Answer.Seen>(ask(h, "phone", 3, ReaderCore.OPEN, ReaderCore.RECENT, JsonPrimitive("a"), at = 30))
        assertIs<Answer.Seen>(ask(h, "web", 2, ReaderCore.OPEN, ReaderCore.RECENT, JsonPrimitive("b"), at = 31))
        assertEquals("b", h.read("reader").third.items["rec.reader.recent"]!!.value.jsonPrimitive.content)
        // a glasses row
        assertIs<Answer.Seen>(ask(h, "phone", 4, ReaderCore.SET, ReaderCore.SCROLL_LINES, JsonPrimitive(3), at = 40))
        // reset progress: the place's removal; a place written before it, arriving later, does not bring it back
        assertIs<Answer.Seen>(ask(h, "phone", 6, ReaderCore.RESET, ReaderCore.placeItem("a"), JsonNull, at = 50))
        assertTrue(rig.place(h, "a")!!.gone)
        assertIs<Answer.Seen>(ask(h, "web", 3, ReaderCore.PLACE, ReaderCore.placeItem("a"), p10, at = 45))
        assertTrue(rig.place(h, "a")!!.gone)
        assertIs<Answer.Seen>(ask(h, "phone", 7, ReaderCore.PLACE, ReaderCore.placeItem("a"), p10, at = 60))
        assertEquals(p10, rig.place(h, "a")!!.value, "a later place writes it anew")
    }

    @Test
    fun aBookmarkBelongsToItsBook(): Unit = runBlocking {
        val ids = rig.writeBooks()
        val h = rig.pc()
        val services = ReaderServices()
        val g = rig.pcGlasses(h, services)
        assertTrue(g.open("book:${ids[0]}"))
        readerAwait("the first book opens") { g.title().contains("p.") }
        services.onLoop {
            g.doc().topLine = 12
            (g.view() as WindowView.DocView).onTap()                       // the actions level
            val i = g.actionLabels().indexOf("Bookmark here")
            (g.view() as WindowView.ListView).onCommit(i)
            g.saveSubState()                                                // the save point sends it
        }
        readerAwait("the bookmark reached the record under its book") {
            h.read("reader").third.items[Record.key("reader", ReaderCore.bookmarkItem(ids[0]))] != null
        }
        assertNull(h.read("reader").third.items.keys.firstOrNull { it == "rec.reader.bookmark" }, "never one for every book")
        val off = anchorOffset(h.read("reader").third.items[Record.key("reader", ReaderCore.bookmarkItem(ids[0]))]!!.value)
        assertTrue(off != null && off > 0)
        // the second book has none
        services.onLoop { (g.view() as WindowView.DocView).onTap(); (g.view() as WindowView.ListView).onCommit(g.actionLabels().indexOf("Library")) }
        assertTrue(g.open("book:${ids[1]}"))
        readerAwait("the second book opens") { g.title().contains("p.") && g.title().lowercase().contains("beta") }
        assertEquals(-1, services.onLoop { g.saveState()["bookmark"]!!.jsonPrimitive.intOrNull }, "no bookmark in the second book")
    }

    /** Pin (L1 R1 RS FIX 2): a bookmark set on the glasses in a book that is not open when they restart is reachable
     *  there afterwards (the local copy keeps only the open book's; the record holds it as this device's). */
    @Test
    fun aBookmarkInABookNotOpenIsReachableAfterARestart(): Unit = runBlocking {
        val ids = rig.writeBooks()
        val h = rig.pc()
        val services = ReaderServices()
        val g = rig.pcGlasses(h, services)
        assertTrue(g.open("book:${ids[0]}"))
        readerAwait("the first book opens") { g.title().contains("p.") }
        services.onLoop {
            g.doc().topLine = 12
            (g.view() as WindowView.DocView).onTap()
            (g.view() as WindowView.ListView).onCommit(g.actionLabels().indexOf("Bookmark here"))
            g.saveSubState()
        }
        val key = Record.key("reader", ReaderCore.bookmarkItem(ids[0]))
        readerAwait("the bookmark reached the record") { h.read("reader").third.items[key] != null }
        val off = anchorOffset(h.read("reader").third.items[key]!!.value)
        assertEquals("local", h.read("reader").third.items[key]!!.by)
        // the restart: a new presenter over the same record, its local copy naming no bookmark of the first book
        val again = ReaderServices()
        val g2 = rig.pcGlasses(h, again)
        again.onLoop { g2.restoreState(buildJsonObject { put("level", "LIBRARY") }) }
        assertTrue(g2.open("book:${ids[0]}"))
        readerAwait("the first book opens again") { g2.title().contains("p.") }
        assertEquals(off, again.onLoop { g2.saveState()["bookmark"]!!.jsonPrimitive.intOrNull }, "its bookmark is reachable")
    }

    @Test
    fun resetProgressRestsOnCancel_andRemovesTheRecordsPlace(): Unit = runBlocking {
        val ids = rig.writeBooks()
        val h = rig.pc()
        val boxes = ArrayList<wm.damage.core.shell.MenuSurface.Spec>()
        val services = object : ReaderServices() {
            override fun openMenu(spec: wm.damage.core.shell.MenuSurface.Spec, owner: wm.damage.core.shell.DamageWindow?) = boxes.add(spec)
        }
        val g = rig.pcGlasses(h, services)
        assertTrue(g.open("book:${ids[0]}"))
        readerAwait("opens") { g.title().contains("p.") }
        services.onLoop { g.doc().topLine = 8; g.saveSubState() }
        readerAwait("the place is in the record") { rig.placeOffset(h, ids[0]) != null }
        val row = g.appSettings().single { it.name == "Reset progress" }
        val options = services.onLoop { row.options() }
        assertEquals(row.current(), options.first(), "the row's own value first: a tap there picks nothing")
        services.onLoop { row.apply(options[1]) }
        assertEquals(listOf("Cancel", "Reset"), boxes.single().items.map { it.label }, "the pick asks in the one confirm (D96 item 9)")
        services.onLoop { boxes.single().onCommit(0) }
        h.executor.call {}
        assertTrue(rig.placeOffset(h, ids[0]) != null, "Cancel changes nothing")
        services.onLoop { boxes.single().onCommit(wm.damage.core.shell.ConfirmSpec.ACT) }
        readerAwait("the record's place is removed") { rig.place(h, ids[0])?.gone == true }
        assertEquals("local", rig.place(h, ids[0])!!.by)
        assertTrue(services.onLoop { g.saveSubState() }["book.${ids[0]}"] == null, "and the local copy's")
        assertEquals("library", g.title(), "the open book closed: a first open again")
    }

    /**
     * POP P4s (D96 item 9): the row picks the book and the one confirm asks, at rest on Cancel: a tap there resets nothing;
     * the act resets the book the box named, by its id, whatever the list of tracked books does under it. A real shell
     * over Settings, a temp shelf. Red on `fe166830`: the row's tap reset
     * with no confirm. The captured id stood on `9fba16df`: the row `P4aF-reader-resets-the-first`.
     */
    @Test
    fun resetProgressAsksInTheOneConfirm_P4s(): Unit = runBlocking {
        val ids = rig.writeBooks()
        val h = rig.pc()
        val core = ReaderCore(LocalContent(rig.books), scope)
        val src = rig.keep(wm.damage.core.app.LocalWindowSource(core, wm.damage.core.app.HostBackend(h, "local", "glasses")))
        val win = wm.damage.core.windows.reader.ReaderGlasses(FakeText(), core, src, scope)
        val tmp = Files.createTempDirectory("damage-reader-confirm")
        val shell = wm.damage.core.shell.Shell(FakeText(), wm.damage.core.transport.SimTransport(wm.damage.core.sim.GlassFirmwareSim(), scope,
            wm.damage.core.transport.SimTransport.Timing(instant = true)), wm.damage.core.shell.Persistence(tmp.resolve("state.json")), null, scope)
        shell.register(win)
        val hands = ConfirmHands(shell)
        try {
            fun options() = shell.onLoop { win.appSettings().single { it.name == "Reset progress" }.options() }
            shell.start(); hands.settle("the start")
            for ((i, b) in ids.withIndex()) rig.otherDevicePlace(h, "page", "s", (i + 1).toLong(), b, 900)
            waitUntil(20_000, 10, { "Reader never took the two places: ${options()}" }) { options().size == 3 && "alpha" in options()[1] }
            shell.services.runOnShell { shell.services.openWindow("settings", "cat:Reader") }
            hands.settle("Settings")
            val sw = shell.settingsWindowForTest()
            waitUntil(20_000, 10, { "Settings did not open Reader's rows: ${shell.currentWindowId()} '${sw.title()}'" }) { shell.currentWindowId() == "settings" && shell.onLoop { sw.title() } == "reader" }
            suspend fun row() {
                var n = 0
                while (shell.onLoop { sw.rowsForTest("Reader")[(sw.view() as WindowView.ListView).model.cursor].first } != "Reset progress" && n++ < 20) hands.down()
                hands.tap()
            }
            fun live() = ids.filter { rig.place(h, it)?.gone == false }
            val titles = options()
            row(); hands.tap()
            assertEquals(null, shell.boxNow()?.rows, "the resting value asks nothing")
            assertEquals(ids, live())
            row(); hands.down(); hands.tap()
            val b = hands.asked("the reset")
            hands.rest("the reset")
            assertEquals(ids, live(), "a tap at rest resets nothing")
            hands.one(b, "Reset progress?", "Reset", false, titles[1])
            row(); hands.down(); hands.tap(); hands.asked("the reset"); hands.act()
            waitUntil(20_000, 10, { "not reset: ${live()}" }) { live().size == 1 }
            val left = live().single()
            assertEquals(ids[1], left, "the book the box named, not the other")
            // a place comes in for the first book again under the other's box, and that book lists first: the box's is the one reset
            row(); hands.down(); hands.tap()
            val other = hands.asked("the other book")
            assertTrue("alpha" !in other.confirm!!.confirm.body, other.confirm.confirm.body)
            rig.otherDevicePlace(h, "page", "s", 9, ids[0], 900)
            waitUntil(20_000, 10, { "the place never came: ${options()}" }) { options().size == 3 && "alpha" in options()[1] }
            hands.settle("a place under the box")
            hands.act()
            waitUntil(20_000, 10, { "not reset: ${live()}" }) { live().size == 1 }
            assertEquals(ids[0], live().single(), "the book the box named, not the first of the list as it is now")
        } finally { shell.stop(); tmp.toFile().deleteRecursively() }
    }

    @Test
    fun theRecordHelpersReadOnlyLivePlaces() {
        val st = WindowState(ReaderCore.WINDOW, mapOf(
            item(ReaderCore.placeItem("a"), JsonPrimitive(ReaderAnchor(5).format())),
            Record.key(ReaderCore.WINDOW, ReaderCore.placeItem("b")) to Item(JsonNull, "web", 1L, gone = true),
            item(ReaderCore.placeItem("c"), JsonPrimitive("not a place")),
        ))
        assertEquals(mapOf("a" to 5), ReaderCore.places(st).mapValues { it.value.offset })
        assertNull(ReaderCore.placeOf(st, "b"))
        assertNull(ReaderCore.placeOf(st, "c"))
    }
}
