package wm.damage.core

import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import wm.damage.core.app.Answer
import wm.damage.core.app.AppHost
import wm.damage.core.app.AppNet
import wm.damage.core.app.AppWire
import wm.damage.core.app.CoreExecutor
import wm.damage.core.app.Deck
import wm.damage.core.app.DeckDoor
import wm.damage.core.app.DeckRefused
import wm.damage.core.app.Decks
import wm.damage.core.app.NoticeAnswer
import wm.damage.core.app.NoticeAsk
import wm.damage.core.app.NoticeChoice
import wm.damage.core.app.NoticeCore
import wm.damage.core.app.Notices
import wm.damage.core.app.Op
import wm.damage.core.app.OpId
import wm.damage.core.app.Peer
import wm.damage.core.app.Windows
import wm.damage.core.content.ContentHostServer
import wm.damage.core.content.LocalContent
import wm.damage.core.shell.DeckVocabulary
import wm.damage.core.shell.Persistence
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.web.LocalSecret
import wm.damage.core.windows.feed.Strip

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P6a (D201 L1, L3, L4, L11, L12; the pack's §9 pins 1, 2 and 4): the agent's deck door on the PC — a raise by the
 * agent `claude`, numbered by the PC, with who and when; one deck sent twice is one occurrence and an answered ask is never
 * raised again; an answer reaches `<id>.answer.json` from the record whether or not a tool waits; no deck's file is written
 * over; the door takes the PC's own command line only. Over a record and a store in temp directories, with a stand-in for
 * the desktop's parse (the parse has its own test there); nothing touches the real data directory.
 */
class DecksTest {
    private val root: Path = Files.createTempDirectory("damage-decks")
    private val zone = ZoneId.of("UTC")
    /** 2026-11-15 12:00 UTC: outside the 22–07 hours. */
    private var now = ZonedDateTime.of(2026, 11, 15, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
    @Volatile private var syncFails = false
    private val closers = ArrayList<() -> Unit>()

    @AfterTest
    fun cleanUp() {
        for (c in closers.asReversed()) c()
        root.toFile().deleteRecursively()
    }

    private inner class Rig(quiet: String = "off", val write: (Path, String) -> Unit = { f, t -> Persistence.writeAtomic(f, t, sync = true) }) {
        val host: AppHost = AppHost(Files.createDirectories(root.resolve("pc")), Windows.ACTIONS, CoreExecutor("damage-core-decks"),
            { now }, logSync = { ch -> if (syncFails) throw IOException("no space left on device (test)"); ch.force(true) })
            .also { h -> h.open(); closers += { h.close(); h.executor.shutdown() } }
        val core = NoticeCore(host, { quiet }, { now }, { zone })
        val store: Path = root.resolve("decks")
        @Volatile var phone = false
        /** POP P6c: Settings → Claude's `Notify · deck` as the PC reads it. */
        @Volatile var notify = true
        val notes = CopyOnWriteArrayList<String>()
        var decks = newDecks()

        /** POP P6d: the files the door made pictures of, and how it makes one (a stand-in for the desktop's). */
        val made = CopyOnWriteArrayList<String>()
        @Volatile var picture: (String) -> Strip = { p -> made += p; PICTURE }
        @Volatile var writeBytes: (Path, ByteArray) -> Unit = { f, b -> Persistence.writeAtomic(f, b, sync = true) }

        fun newDecks() = Decks(host, core, store, { src, checked -> standIn(src, checked) }, write, { phone },
            picture = { p -> picture(p) }, writeBytes = { f, b -> writeBytes(f, b) }, note = { line: String -> notes += line }, notify = { notify })

        fun drain() = repeat(6) { host.executor.call {} }

        /** One show through the door on the executor, as the lane hands it; its one answer. */
        fun show(src: JsonObject, door: Decks = decks): Pair<Answer, JsonObject?> {
            val got = LinkedBlockingQueue<Pair<Answer, JsonElement?>>()
            host.executor.execute("test show") { door.show(op(src)) { a, m -> got.put(a to m) } }
            drain()
            val (a, m) = assertNotNull(got.poll(10, TimeUnit.SECONDS), "the door answered")
            assertNull(got.poll(), "the door answers once")
            return a to (m as? JsonObject)
        }

        fun value(thread: String): JsonObject? =
            host.read(Notices.WINDOW).third.items["rec.notices.claude:$thread"]?.value as? JsonObject

        fun item(thread: String) = host.read(Notices.WINDOW).third.items.getValue("rec.notices.claude:$thread")

        /** His answer, from the phone: the record's own draft over the standing value. */
        fun answer(thread: String, vararg choices: String) {
            val r = Notices.parse("claude:$thread", value(thread)!!)!!
            val d = Notices.answerDraft(r, NoticeAnswer(choices.toList(), null))
            val got = ArrayList<Answer>()
            host.act(Op("phone", OpId.Queued("s-phone", ++phoneN), Notices.WINDOW, d.action, d.targets, d.result, at = now)) { got += it }
            drain()
            assertIs<Answer.Seen>(got.single(), "the answer landed")
        }

        private var phoneN = 0L
    }

    private var k = 0L
    private fun op(src: JsonObject): Op = Op(Peer.LOCAL.device, OpId.Conn(7, ++k), DeckDoor.WINDOW, DeckDoor.SHOW,
        listOf((src["id"] as JsonPrimitive).content), params = buildJsonObject { put("deck", src) }, at = now)

    /** A deck: its id, title, thread, its paragraphs and, for an ask, its choices. */
    private fun deck(id: String, title: String = "Shortlist", thread: String? = null, lines: List<String> = listOf("two left"),
                     choices: List<String>? = null, images: List<String> = emptyList()): JsonObject = buildJsonObject {
        put("id", id)
        if (images.isNotEmpty()) put("images", buildJsonArray { for (i in images) add(JsonPrimitive(i)) })
        thread?.let { put("thread", it) }
        put("title", title)
        put("lines", buildJsonArray { for (l in lines) add(JsonPrimitive(l)) })
        choices?.let { put("choices", buildJsonArray { for (c in it) add(JsonPrimitive(c)) }) }
    }

    /** The stand-in for the desktop's parse: paragraphs from `lines`, an ask from `choices` (or `deck.v1`'s `rows`, as the
     *  tool sends them); a title holding `¤` is refused at the door as the faces' check would. */
    private fun standIn(src: JsonObject, checked: Boolean): Deck {
        fun s(k: String) = (src[k] as? JsonPrimitive)?.content
        val title = s("title")!!
        if (checked && '¤' in title) throw DeckRefused(listOf("the glasses' faces cannot draw ¤ (U+00A4)"))
        val blocks = (src["lines"] as? JsonArray).orEmpty().mapIndexed { i, l -> buildJsonObject {
            put("id", "b$i"); put("kind", "para")
            put("spans", buildJsonArray { add(buildJsonObject { put("text", l.jsonPrimitive.content); put("marks", JsonArray(emptyList())) }) })
        } } + (src["images"] as? JsonArray).orEmpty().mapIndexed { i, p -> buildJsonObject {
            put("id", "i$i"); put("kind", "image"); put("path", p.jsonPrimitive.content)
        } }
        val rows = (src["rows"] as? JsonArray)?.map { it.jsonObject }?.filter { str(it, "t") != "done" }
        val ask = (src["choices"] as? JsonArray)?.let { cs -> NoticeAsk(cs.map { NoticeChoice(it.jsonPrimitive.content, "pick ${it.jsonPrimitive.content}") }) }
            ?: rows?.let { rs -> NoticeAsk(rs.map { NoticeChoice(str(it, "id")!!, str(it, "label")!!) }, multi = rs.any { str(it, "t") == "check" }) }
        return Deck(s("id")!!, s("thread") ?: s("id")!!, title, blocks, ask, src)
    }

    private fun json(p: Path): JsonObject = Json.parseToJsonElement(Files.readString(p)).jsonObject
    private fun str(o: JsonObject?, k: String): String? = (o?.get(k) as? JsonPrimitive)?.content

    /**
     * POP P6d (D217 ruling 4): a deck's picture is made once, from its file, at the show, and kept beside the deck as a new
     * file — sent again, nothing is made or written; another deck under the id is refused and the first rendition stands. The
     * card names it by address with its size (never the PC's file name), and the address serves its pixels. A picture refused
     * in words raises nothing and keeps nothing; the PC's own failure is said as one to send again.
     */
    @Test
    fun aPictureIsMadeOnceKeptBesideItsDeckAndServedByAddress_P6d() {
        val r = Rig()
        assertIs<Answer.Seen>(r.show(deck("p1", images = listOf("/pics/one.png"))).first)
        assertEquals(listOf("/pics/one.png"), r.made.toList(), "the file is read once, at the show")
        val file = r.decks.pictureFile("p1", 0)
        val kept = Files.readAllBytes(file)
        assertEquals(setOf("p1.json", Decks.STRIPS), Files.list(r.store).use { l -> l.map { it.fileName.toString() }.toList().toSet() },
            "the renditions are kept in the store's dot-named folder, which Files' listing hides (P6dF)")
        val img = (r.decks.describe("decks/p1")!!["document"]!!.jsonObject["blocks"] as JsonArray).map { it.jsonObject }.single { str(it, "kind") == "image" }
        assertEquals(listOf("decks/p1/0", "${PICTURE.w}", "${PICTURE.h}"), listOf("ref", "w", "h").map { str(img, it) })
        assertNull(img["path"], "the card does not carry the PC's file name")
        val pic = assertNotNull(r.decks.describe("decks/p1/0"), "the address serves the picture")
        assertContentEquals(PICTURE.packed, Decks.pictureOf(pic).packed)
        assertNotNull(r.decks.gate("decks/p1/0"))
        for (no in listOf("decks/p1/3", "decks/p1/0/0", "decks/p1/x")) assertNull(r.decks.gate(no), no)
        r.picture = { p -> r.made += p; OTHER }
        assertIs<Answer.Seen>(r.show(deck("p1", images = listOf("/pics/one.png"))).first)
        assertEquals(1, r.made.size, "a deck sent again makes no picture again")
        assertEquals(Answer.INVALID, assertIs<Answer.Refused>(r.show(deck("p1", images = listOf("/pics/two.png"))).first).code)
        assertContentEquals(kept, Files.readAllBytes(file), "the id's first rendition stands: nothing is written over")
        r.picture = { throw DeckRefused(listOf("the image /pics/x.txt is not a picture this PC reads")) }
        val no = assertIs<Answer.Refused>(r.show(deck("p2", images = listOf("/pics/x.txt"))).first)
        assertEquals(Answer.INVALID to true, no.code to ("not a picture" in no.reason), no.reason)
        assertNull(r.value("p2"), "a refused picture raises nothing")
        assertFalse(Files.exists(r.decks.deckFile("p2")) || Files.exists(r.decks.pictureFile("p2", 0)), "and keeps nothing")
        r.picture = { throw IOException("input/output error (test)") }
        assertEquals(Answer.RETRY, assertIs<Answer.Refused>(r.show(deck("p3", images = listOf("/pics/y.png"))).first).code)
        assertNull(r.value("p3"))
        r.picture = { PICTURE }
        r.writeBytes = { _, _ -> throw IOException("no space left on device (test)") }
        val full = assertIs<Answer.Refused>(r.show(deck("p4", images = listOf("/pics/z.png"))).first)
        assertEquals(Answer.RETRY to true, full.code to ("could not keep the picture" in full.reason), full.reason)
        assertNull(r.value("p4"), "a picture the PC could not keep raises nothing")
        assertFalse(Files.exists(r.decks.deckFile("p4")), "and its deck is not kept without it")
    }

    /**
     * POP P6dF (the review's 3): every picture of a deck is made before any is kept — a deck whose second picture is refused
     * keeps no rendition of its first, so the corrected deck sent under the same id shows ITS first picture.
     */
    @Test
    fun aDeckRefusedAtItsSecondPictureKeepsNoneOfIt_P6dF() {
        val r = Rig()
        r.picture = { p -> if (p.endsWith(".webp")) throw DeckRefused(listOf("the image $p is not a picture this PC reads")); r.made += p; if (p == "/pics/a.png") PICTURE else OTHER }
        val no = assertIs<Answer.Refused>(r.show(deck("p5", images = listOf("/pics/a.png", "/pics/b.webp"))).first)
        assertEquals(Answer.INVALID to true, no.code to ("b.webp" in no.reason), no.reason)
        assertFalse(Files.exists(r.decks.pictureFile("p5", 0)), "a deck refused at its second picture keeps no rendition of its first")
        assertNull(r.value("p5"))
        assertIs<Answer.Seen>(r.show(deck("p5", images = listOf("/pics/c.png", "/pics/d.png"))).first)
        assertContentEquals(OTHER.packed, Decks.pictureOf(assertNotNull(r.decks.describe("decks/p5/0"))).packed,
            "the corrected deck under the same id shows its own first picture")
    }

    /**
     * POP P6dF (the review's 4): a deck's pictures are made off the executor — it takes other work while one is decoded. The
     * same deck sent again while its picture is still made ends as one deck sent twice: both answered, one occurrence; the
     * second makes its own rendition and writes none over the first's.
     */
    @Test
    fun aPictureIsMadeOffTheExecutorAndTheSameDeckSentMeanwhileIsOneOccurrence_P6dF() {
        val r = Rig()
        val making = CountDownLatch(1)
        val go = CountDownLatch(1)
        r.picture = { p -> making.countDown(); go.await(); r.made += p; PICTURE }
        val got = LinkedBlockingQueue<Pair<Answer, JsonElement?>>()
        val ops = List(2) { op(deck("p6", images = listOf("/pics/e.png"))) }
        try {
            for (o in ops) r.host.executor.execute("test show") { r.decks.show(o) { a, m -> got.put(a to m) } }
            assertTrue(making.await(10, TimeUnit.SECONDS), "the picture is being made")
            val free = CountDownLatch(1)
            r.host.executor.execute("test probe") { free.countDown() }
            assertTrue(free.await(10, TimeUnit.SECONDS), "the executor takes other work while a picture is decoded")
        } finally {
            go.countDown()
        }
        val answers = List(2) { assertNotNull(got.poll(10, TimeUnit.SECONDS), "both shows answered") }
        r.drain()
        assertNull(got.poll(), "each answered once")
        for ((a, _) in answers) assertIs<Answer.Seen>(a)
        assertEquals("1", str(r.value("p6"), "occ"), "one occurrence")
        assertEquals(2, r.made.size, "each show made its own rendition")
        assertContentEquals(PICTURE.packed, Decks.pictureOf(assertNotNull(r.decks.describe("decks/p6/0"))).packed)
    }

    @Test
    fun theAgentsRaiseIsNumberedByThePcWithWhoAndWhen() {
        val r = Rig()
        r.core.raise("torrent", "abc", "done", "torrents", "t:abc", "Torrents")
        r.drain()
        val (a, made) = r.show(deck("d1", lines = listOf("first words", "more")))
        assertIs<Answer.Seen>(a)
        assertEquals("true", str(made, "raised"))
        assertEquals("false", str(made, "phone"), "the phone holds no connection: the door says so (exit 3)")
        val v = assertNotNull(r.value("d1"))
        assertEquals("2", str(v, "occ"), "numbered by the PC above the window's highest (D26)")
        assertEquals(Notices.CLAUDE, r.item("d1").by, "the record's op is the agent's")
        assertEquals(now, r.item("d1").at)
        assertEquals("decks/d1", str(v, "doc"), "a deck's notice carries its document's address (L3, L4)")
        assertEquals(Notices.NOTICE, str(v, "kind"))
        assertEquals("Shortlist\nfirst words", str(v, "body"), "the title and the first block's words (L3)")
        assertEquals(NoticeCore.CLAUDE_CATEGORY, str(v, "gatedBy"))
        assertEquals(Notices.NORMAL, str(v, "urgency"), "an agent raises NORMAL only (L9)")
        r.phone = true
        assertEquals("true", str(r.show(deck("d2")).second, "phone"))
    }

    /** POP P6c (L8): the door says whether `Notify · deck` lets a deck's notice show (the tool's "accepted, not shown"); the deck is
     *  recorded and kept either way; an ask passes every Notify row, so its answer carries no such word. */
    @Test
    fun theDoorSaysWhetherNotifyDeckLetsADecksNoticeShow() {
        val r = Rig()
        r.notify = false
        val (a, made) = r.show(deck("n1"))
        assertIs<Answer.Seen>(a)
        assertEquals("false" to "true", str(made, "notify") to str(made, "raised"), "recorded, not shown")
        assertTrue(Files.exists(r.store.resolve("n1.json")), "kept in the store")
        assertNull(r.show(deck("q1", choices = listOf("yes", "no"))).second!!["notify"], "an ask passes every Notify row")
        r.notify = true
        assertEquals("true", str(r.show(deck("n2")).second, "notify"))
    }

    @Test
    fun quietHoursHoldTheAgentsRaiseAsAnyNormalOne() {
        now = ZonedDateTime.of(2026, 11, 15, 23, 30, 0, 0, zone).toInstant().toEpochMilli()
        val r = Rig(quiet = "22-07")
        val (_, made) = r.show(deck("late"))
        val end = ZonedDateTime.of(2026, 11, 16, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(end.toString(), str(r.value("late"), "heldUntil"))
        assertEquals(end.toString(), str(made, "heldUntil"), "the door says the hold (the tool's exit 3)")
    }

    /** Pin 1: one deck sent twice is ONE occurrence (a lost reply, a retry). */
    @Test
    fun oneDeckSentTwiceIsOneOccurrence() {
        val r = Rig()
        r.show(deck("d1"))
        val (a, made) = r.show(deck("d1"))
        assertIs<Answer.Seen>(a)
        assertEquals("false", str(made, "raised"), "the second send raised nothing")
        assertEquals("1", str(r.value("d1"), "occ"), "one occurrence")
        assertEquals("1", str(made, "occ"))
    }

    /** Pin 1: two sends of one deck before its raise lands are one occurrence (the door joins the raise in flight). */
    @Test
    fun twoSendsBeforeTheRaiseLandsAreOneOccurrence() {
        val r = Rig()
        val got = LinkedBlockingQueue<Pair<Answer, JsonElement?>>()
        r.host.executor.execute("test two shows") {
            r.decks.show(op(deck("d1"))) { a, m -> got.put(a to m) }
            r.decks.show(op(deck("d1"))) { a, m -> got.put(a to m) }
        }
        r.drain()
        val answers = listOf(got.poll(10, TimeUnit.SECONDS)!!, got.poll(10, TimeUnit.SECONDS)!!)
        assertTrue(answers.all { it.first is Answer.Seen }, "$answers")
        assertEquals("1", str(r.value("d1"), "occ"), "one occurrence: the second send waited on the first raise")
    }

    /** Pin 1: an answered ask is never raised again by a resend; the resend is told its answer. */
    @Test
    fun anAnsweredAskIsNeverRaisedAgainByAResend() {
        val r = Rig()
        r.show(deck("q1", choices = listOf("yes", "no")))
        r.answer("q1", "yes")
        val (a, made) = r.show(deck("q1", choices = listOf("yes", "no")))
        assertIs<Answer.Seen>(a)
        assertEquals("false", str(made, "raised"))
        assertEquals(Notices.ANSWERED, str(made, "state"))
        assertEquals(Notices.ANSWERED, str(r.value("q1"), "state"), "the record still holds the answered ask")
        assertEquals("1", str(r.value("q1"), "occ"))
        val ending = made!!["ending"]!!.jsonObject
        assertEquals(listOf("yes"), ending["answer"]!!.jsonObject["choices"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    /** Pin 1: a deck a newer deck on its thread replaced is not raised again over it by a resend (L11). */
    @Test
    fun aDeckANewerOneReplacedIsNotRaisedAgainOverIt() {
        val r = Rig()
        r.show(deck("a", thread = "van"))
        r.show(deck("b", thread = "van"))
        assertEquals("decks/b", str(r.value("van"), "doc"))
        val a = json(r.store.resolve("a.answer.json"))
        assertEquals(Decks.SUPERSEDED, str(a, "state"))
        assertEquals("b", str(a, "supersededBy"))
        val (_, made) = r.show(deck("a", thread = "van"))
        assertEquals("false", str(made, "raised"))
        assertEquals(Decks.SUPERSEDED, str(made, "state"))
        assertEquals("decks/b", str(r.value("van"), "doc"), "b stays shown")
        assertEquals("2", str(r.value("van"), "occ"))
    }

    /** Pin 2: his answer reaches `<id>.answer.json` from the record, with no tool waiting. */
    @Test
    fun anAnswerGivenWhileNoToolWaitsReachesItsFile() {
        val r = Rig()
        r.show(deck("q2", choices = listOf("a", "b")))
        assertFalse(Files.exists(r.store.resolve("q2.answer.json")), "no ending yet")
        now += 5_000
        r.answer("q2", "b")
        val f = json(r.store.resolve("q2.answer.json"))
        assertEquals(Notices.ANSWERED, str(f, "state"))
        assertEquals(listOf("b"), f["answer"]!!.jsonObject["choices"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("pick b"), f["labels"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("phone", str(f, "by"), "who answered")
        assertEquals(now.toString(), str(f, "at"), "when")
    }

    /** Pin 2: an ending the last process applied and did not write is written at the next start. */
    @Test
    fun anEndingTheLastProcessDidNotWriteIsWrittenAtTheStart() {
        val r = Rig()
        r.show(deck("q3", choices = listOf("a")))
        r.answer("q3", "a")
        Files.delete(r.store.resolve("q3.answer.json"))           // as if the process stopped before it wrote
        r.decks = r.newDecks()
        assertEquals(Notices.ANSWERED, str(json(r.store.resolve("q3.answer.json")), "state"))
    }

    /** Pin 4: the same id with other content is refused in words, and the deck's file stays as it was. */
    @Test
    fun theSameIdWithOtherContentIsRefusedAndItsFileKept() {
        val r = Rig()
        r.show(deck("d1", title = "First"))
        val before = Files.readAllBytes(r.store.resolve("d1.json"))
        val (a, made) = r.show(deck("d1", title = "Second"))
        val no = assertIs<Answer.Refused>(a)
        assertEquals(Answer.INVALID, no.code)
        assertTrue("holds another deck" in no.reason, no.reason)
        assertNull(made)
        assertTrue(before.contentEquals(Files.readAllBytes(r.store.resolve("d1.json"))), "the first deck's file is kept whole")
        assertEquals("First", str(r.value("d1"), "body")?.substringBefore('\n'))
    }

    /** Pin 4: an ending file already there is never written over (the first stands; a start's catch-up leaves it). */
    @Test
    fun anEndingFileAlreadyThereIsNeverWrittenOver() {
        val r = Rig()
        r.show(deck("q4", choices = listOf("a")))
        r.answer("q4", "a")
        val f = r.store.resolve("q4.answer.json")
        Files.writeString(f, "{\"kept\": true}\n")
        r.decks = r.newDecks()
        assertEquals("{\"kept\": true}\n", Files.readString(f))
    }

    @Test
    fun aDeckTheFormRefusesIsSaidAndNothingIsKeptOrRaised() {
        val r = Rig()
        val (a, _) = r.show(deck("d1", title = "price ¤"))
        assertTrue("U+00A4" in assertIs<Answer.Refused>(a).reason)
        assertFalse(Files.exists(r.store.resolve("d1.json")))
        assertNull(r.value("d1"))
    }

    @Test
    fun aStoreThatCannotBeWrittenIsSaidToTheAskerAndInTheJournal() {
        val r = Rig(write = { _, _ -> throw IOException("no space left on device (test)") })
        val (a, _) = r.show(deck("d1"))
        val no = assertIs<Answer.Refused>(a)
        assertEquals(Answer.RETRY, no.code)
        assertTrue("could not keep the deck" in no.reason, no.reason)
        assertTrue(r.notes.any { "no space left" in it }, "${r.notes}")
        assertNull(r.value("d1"), "nothing is raised without its file")
    }

    /** A raise the record does not take is said, never kept; sending the deck again raises it (no restart needed). */
    @Test
    fun aRaiseTheRecordDidNotTakeIsSaidAndASecondSendRaisesIt() {
        val r = Rig()
        syncFails = true
        val (a, _) = r.show(deck("d1"))
        assertEquals(Answer.RETRY, assertIs<Answer.Refused>(a).code)
        syncFails = false
        r.host.executor.call { r.core.tick() }
        r.drain()
        assertNull(r.value("d1"), "the agent's raise is not kept for the tick")
        assertEquals(Decks.NOT_RAISED, str(r.decks.describe("decks/d1"), "state"))
        val (b, made) = r.show(deck("d1"))
        assertIs<Answer.Seen>(b)
        assertEquals("true", str(made, "raised"))
        assertNotNull(r.value("d1"))
    }

    @Test
    fun theDecksScopeServesItsDocumentItsAskAndItsEnding() {
        val r = Rig()
        assertNull(r.decks.describe("decks/none"), "an id the PC does not hold names nothing")
        assertNull(r.decks.gate("decks/../x"), "an address that is no id is not served")
        r.show(deck("q5", lines = listOf("context"), choices = listOf("a", "b")))
        val d = assertNotNull(r.decks.describe("decks/q5"))
        assertEquals("ask", str(d, "kind"))
        assertEquals(Notices.RAISED, str(d, "state"))
        assertEquals("context", d["document"]!!.jsonObject["blocks"]!!.jsonArray[0].jsonObject["spans"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(listOf("a", "b"), d["choices"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
        assertNull(d["ending"])
        r.answer("q5", "a")
        assertEquals(Notices.ANSWERED, str(r.decks.describe("decks/q5")!!["ending"]?.jsonObject, "state"))
    }

    /** The door on the lane: the PC's own command line (the local secret) only, never queued; a `decks` note. */
    @Test
    fun theDoorTakesThePcsOwnCommandLineOnly() {
        val r = Rig()
        val net = AppNet(r.host, mapOf("t" to 1))
        closers += { net.close() }
        net.serveDecks(r.decks)
        fun over(peer: Peer, o: Op): JsonObject {
            val io = HeldIo()
            val served = thread(isDaemon = true) {
                net.serve(Socket(), io, AppWire.encode(AppWire.hello("w1", mapOf("t" to 1))).decodeToString(), peer)
            }
            val w = AppWire.parseWelcome(io.next())
            io.toServer.put(AppWire.op(if (o.id is OpId.Conn) o.copy(id = OpId.Conn(w.conn, 1)) else o))
            var f = io.next()
            while (AppWire.type(f) != "ans") f = io.next()
            io.toServer.put(JsonObject(mapOf("t" to JsonPrimitive("eof"))))
            served.join(10_000)
            return f
        }
        val phone = AppWire.parseAns(over(Peer.PHONE, op(deck("d1"))))
        assertEquals(Answer.LEVEL, assertIs<Answer.Refused>(phone.answer).code)
        assertNull(r.value("d1"))
        val queued = op(deck("d1")).copy(id = OpId.Queued("s", 1))
        assertEquals(Answer.INVALID, assertIs<Answer.Refused>(AppWire.parseAns(over(Peer.LOCAL, queued)).answer).code)
        val local = AppWire.parseAns(over(Peer.LOCAL, op(deck("d1"))))
        assertIs<Answer.Seen>(local.answer)
        assertEquals("true", str(local.result as? JsonObject, "raised"))
        assertEquals(Notices.CLAUDE, r.item("d1").by)
    }

    /** D206 point 4: a deck over 64 KiB as sent is refused in words — the limit and the size met — and nothing is kept or
     *  raised; one at the limit is taken. */
    @Test
    fun aDeckOverItsSizeIsRefusedInWords() {
        val r = Rig()
        fun sized(id: String, bytes: Int): JsonObject {
            val base = deck(id, lines = listOf("short", "")).toString().toByteArray(Charsets.UTF_8).size
            return deck(id, lines = listOf("short", "y".repeat(bytes - base))).also {
                assertEquals(bytes, it.toString().toByteArray(Charsets.UTF_8).size)
            }
        }
        val over = assertIs<Answer.Refused>(r.show(sized("big", Deck.MAX_BYTES + 1)).first)
        assertEquals(Answer.INVALID, over.code)
        assertTrue("${Deck.MAX_BYTES + 1} bytes" in over.reason && "at most ${Deck.MAX_BYTES}" in over.reason, over.reason)
        assertFalse(Files.exists(r.store.resolve("big.json")))
        assertNull(r.value("big"))
        assertIs<Answer.Seen>(r.show(sized("full", Deck.MAX_BYTES)).first, "a deck at the limit is taken")
    }

    /** D206 point 4: the notice's words (the title with the first heading or paragraph) over 600 characters are refused in
     *  words that say how to pass; the rest of the deck is not counted. */
    @Test
    fun aNoticeBodyOverItsBoundIsRefusedInWords() {
        val r = Rig()
        val title = "Shortlist"
        val at = deck("b1", title = title, lines = listOf("é".repeat(Deck.MAX_BODY - title.length - 1), "z".repeat(5000)))
        assertIs<Answer.Seen>(r.show(at).first, "600 characters (é is two bytes, one character) and a long second paragraph")
        val over = assertIs<Answer.Refused>(r.show(deck("b2", title = title, lines = listOf("é".repeat(Deck.MAX_BODY - title.length)))).first)
        assertEquals(Answer.INVALID, over.code)
        assertTrue("${Deck.MAX_BODY + 1} characters" in over.reason && "at most ${Deck.MAX_BODY}" in over.reason &&
            "heading first" in over.reason, over.reason)
        assertFalse(Files.exists(r.store.resolve("b2.json")))
        assertNull(r.value("b2"))
    }

    /** D206 point 3: the faces' check holds every face, plain and bold — a stand-in for the platform's check where Fira Sans
     *  lacks ′ and JetBrains Mono bold lacks ‼; a control code is named with no face. */
    @Test
    fun theGlyphCheckHoldsEveryFacePlainAndBold() {
        val covers: (String, FontSpec) -> Boolean = { s, f ->
            !(s == "′" && f.face == Face.LIST) && !(s == "‼" && f.face == Face.MONO && f.bold) }
        val got = DeckVocabulary.missing(listOf("a ′ b", "‼ c\t", "′ again"), covers)
        assertEquals(listOf(0x2032, 0x203C, 0x09), got.keys.toList())
        assertEquals(listOf("Fira Sans", "Fira Sans bold"), got.getValue(0x2032).map { DeckVocabulary.name(it) })
        assertEquals(listOf("JetBrains Mono bold"), got.getValue(0x203C).map { DeckVocabulary.name(it) })
        assertEquals(emptyList(), got.getValue(0x09))
        assertTrue(DeckVocabulary.missing(listOf("plain words · 3 €"), covers).isEmpty())
    }

    /**
     * D206 point 6: `tools/damage-show` against the real wire — a content host on a loopback port of its own over this rig's
     * record, the door and the decks' scope registered as the PC's start does, the local secret in the rig's temp directory.
     * The tool runs as a child (`python3 -I`), its data directory, port and config all in that directory and its HOME too, so
     * no default reaches his store or his service; each run is bounded here and ended by its own handle only.
     */
    @Test
    fun theToolSpeaksTheRealWire() {
        val r = Rig()
        LocalSecret.ensure(root)
        val net = AppNet(r.host, mapOf("t" to 1))
        closers += { net.close() }
        net.register(r.decks)
        net.serveDecks(r.decks)
        val server = ContentHostServer(LocalContent(Files.createDirectories(root.resolve("books"))), 0, "shared-token", app = net,
            localSecret = { LocalSecret.read(root) }, bindAddress = InetAddress.getLoopbackAddress()).also { it.start() }
        closers += { server.close() }
        fun tool(vararg args: String): Triple<Int, String, String> {
            val script = generateSequence(Path.of("").toAbsolutePath()) { it.parent }.map { it.resolve("tools/damage-show") }
                .first { Files.isRegularFile(it) }
            val out = root.resolve("tool.out")
            val err = root.resolve("tool.err")
            val pb = ProcessBuilder(listOf("python3", "-I", script.toString(), "--data-dir", root.toString(),
                "--port", server.boundPort.toString(), "--config", root.resolve("none.json").toString()) + args)
                .directory(root.toFile()).redirectOutput(out.toFile()).redirectError(err.toFile())
            pb.environment()["HOME"] = root.toString()
            val p = pb.start()
            try {
                if (!p.waitFor(60, TimeUnit.SECONDS)) fail("damage-show ${args.toList()} did not end within 60 s: ${Files.readString(err)}")
                return Triple(p.exitValue(), Files.readString(out), Files.readString(err))
            } finally {
                if (p.isAlive) p.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
            }
        }
        Files.writeString(root.resolve("d.json"), """{"id":"w1","title":"Shortlist","lines":["two left"]}""")
        val (c1, o1, e1) = tool("deck", root.resolve("d.json").toString())
        assertEquals(3, c1, "the rig holds no phone connection: recorded, not in reach — $o1 $e1")
        assertTrue("w1 recorded on the PC" in o1 && "not in reach" in o1, o1)
        assertEquals(Notices.CLAUDE, r.item("w1").by)
        Files.writeString(root.resolve("q.json"),
            """{"id":"w2","title":"Which?","rows":[{"t":"radio","id":"a","label":"A"},{"t":"radio","id":"b","label":"B"}]}""")
        val (c2, _, e2) = tool("ask", root.resolve("q.json").toString(), "--for", "1")
        assertEquals(3, c2, e2)
        assertTrue("--wait w2" in e2, e2)
        r.answer("w2", "a")
        val (c3, o3, e3) = tool("--wait", "w2", "--for", "30")
        assertEquals(0, c3, "$o3 $e3")
        val waited = Json.parseToJsonElement(o3).jsonObject
        assertEquals(Notices.ANSWERED, str(waited, "state"))
        assertEquals(listOf("a"), waited["answer"]!!.jsonObject["choices"]!!.jsonArray.map { it.jsonPrimitive.content })
        val (c4, o4, e4) = tool("--result", "w2")
        assertEquals(0, c4, e4)
        assertEquals(Notices.ANSWERED, str(Json.parseToJsonElement(o4).jsonObject, "state"))
    }

    /** A lane connection driven in process (PairingTest's). */
    private class HeldIo : AppNet.LaneIo {
        val toServer = LinkedBlockingQueue<JsonObject>()
        val fromServer = LinkedBlockingQueue<JsonObject>()
        override fun read(): JsonObject {
            val f = toServer.take()
            if (AppWire.type(f) == "eof") throw java.io.EOFException("test end")
            return f
        }
        override fun write(frame: ByteArray) { fromServer.put(AppWire.parse(String(frame, Charsets.UTF_8))) }
        fun next(): JsonObject = fromServer.poll(10, TimeUnit.SECONDS) ?: throw AssertionError("no frame within 10 s")
    }

    private companion object {
        val PICTURE = Strip(8, 4, false, 16, ByteArray(16) { (it * 17).toByte() })
        val OTHER = Strip(8, 4, false, 16, ByteArray(16) { 0x11 })
    }
}
