package wm.damage.core

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import wm.damage.core.app.ActionTable
import wm.damage.core.app.Answer
import wm.damage.core.app.AppHost
import wm.damage.core.app.CoreExecutor
import wm.damage.core.app.Draft
import wm.damage.core.app.Levels
import wm.damage.core.app.NoticeAction
import wm.damage.core.app.NoticeAnswer
import wm.damage.core.app.NoticeAsk
import wm.damage.core.app.NoticeChoice
import wm.damage.core.app.NoticeCore
import wm.damage.core.app.NoticeRecord
import wm.damage.core.app.Notices
import wm.damage.core.app.Op
import wm.damage.core.app.OpId
import wm.damage.core.app.Windows

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * Build S1-2, package Q3 (the spec's §2.1, §5 N1; S1-2 R0 §2): the notice record on the PC — what a raise writes, the
 * occurrence as text, the apply-time rule (a state never moves backwards; raise and clear the PC's own), the Notify row
 * read once per raise, the hold Quiet hours put on a NORMAL record, and a raise the log did not take. Over a record in a
 * temp directory with made-up notices; nothing touches the real data directory.
 */
class NoticeCoreTest {
    private val dir: Path = Files.createTempDirectory("damage-notices")
    private val hosts = ArrayList<AppHost>()
    @Volatile private var syncFails = false
    private val zone = ZoneId.of("UTC")
    /** 2026-11-15 23:30 UTC: inside 22–07. */
    private var now = ZonedDateTime.of(2026, 11, 15, 23, 30, 0, 0, zone).toInstant().toEpochMilli()

    /** The record's own windows and a made-up `t` whose `set` writes a Notify row. */
    private val actions = ActionTable { w, a -> TEST_ACTIONS.spec(w, a) ?: Windows.ACTIONS.spec(w, a) }

    private fun host(): AppHost = AppHost(dir, actions, CoreExecutor("damage-core-notices"), { now },
        logSync = { ch -> if (syncFails) throw IOException("no space left on device (test)"); ch.force(true) })
        .also { hosts += it; it.open() }

    @AfterTest
    fun cleanUp() {
        for (h in hosts) { h.close(); h.executor.shutdown() }
        dir.toFile().deleteRecursively()
    }

    /** The executor's turns: a raise, then its op, then its answer. */
    private fun drain(h: AppHost) = repeat(4) { h.executor.call {} }

    private fun value(h: AppHost, id: String): JsonObject? =
        h.read(Notices.WINDOW).third.items["rec.notices.$id"]?.value as? JsonObject

    private fun record(h: AppHost, id: String): NoticeRecord = Notices.parse(id, value(h, id)!!)!!

    private fun ask(h: AppHost, o: Op): Answer {
        val got = ArrayList<Answer>()
        h.act(o) { got += it }
        h.executor.call {}
        return got.single()
    }

    private val next = HashMap<String, Long>()
    private fun op(device: String, d: Draft): Op {
        val n = (next[device] ?: 0L) + 1
        next[device] = n
        return Op(device, OpId.Queued("s-$device", n), Notices.WINDOW, d.action, d.targets, d.result, at = now)
    }

    private fun core(h: AppHost, quiet: String = "off") = NoticeCore(h, { quiet }, { now }, { zone })

    @Test
    fun aRaiseWritesItsOccurrenceAsTextAndADismissOfItLands() {
        val h = host()
        val c = core(h)
        c.raise("torrent", "abc1", "done · a made-up download", "torrents", "t:abc1", "Torrents")
        drain(h)
        val v = assertNotNull(value(h, "torrent:abc1"), "the raise wrote rec.notices.torrent:abc1")
        // the dismiss a page builds (Q3w): the value as seen with its state changed, the occurrence as text whatever
        // form the value gave it
        val occText = v["occ"]!!.jsonPrimitive.content
        val dismiss = Draft(Notices.DISMISS, listOf("torrent:abc1"),
            JsonObject(v + ("state" to JsonPrimitive(Notices.DISMISSED))))
        val a = ask(h, op("phone", dismiss))
        assertIs<Answer.Seen>(a, "a dismiss carrying the occurrence lands (R0 §2)")
        assertEquals(occText, record(h, "torrent:abc1").occ)
        assertEquals(Notices.DISMISSED, record(h, "torrent:abc1").state)
        val occ = v["occ"]!!.jsonPrimitive
        assertTrue(occ.isString, "occ is written as text (R0 §2), as the notice rule reads it: $occ")
        assertEquals("1", occ.content)
        assertEquals(Notices.RAISED, v["state"]!!.jsonPrimitive.content)
        assertEquals("torrents", v["app"]!!.jsonPrimitive.content)
        assertEquals("t:abc1", v["target"]!!.jsonPrimitive.content)
        assertEquals(now, v["raisedAt"]!!.jsonPrimitive.longOrNull)
        assertNull(v["heldUntil"], "Quiet hours off: nothing held (decisions A.2)")
    }

    /** POP P6b (D209 ruling 1): his tap on a deck's notice ends its occurrence OPENED — not live, so every mirror withdraws its box —
     *  and, an ending, it stands: a dismiss after it changes nothing. */
    @Test
    fun anOpenEndsTheOccurrenceOpenedAndTheFirstEndingStands_P6b() {
        val h = host()
        core(h).raise("claude", "d1", "Tonight's build", null, null, "Claude")
        drain(h)
        val seen = record(h, "claude:d1")
        assertIs<Answer.Seen>(ask(h, op("phone", Notices.draft(seen, Notices.OPEN))))
        assertEquals(Notices.OPENED, record(h, "claude:d1").state)
        assertFalse(record(h, "claude:d1").live, "an opened notice is no longer live")
        assertIs<Answer.Seen>(ask(h, op("web-1", Notices.dismissDraft(seen))))
        assertEquals(Notices.OPENED, record(h, "claude:d1").state, "the first ending of an occurrence stands (D15)")
    }

    @Test
    fun aReadThatComesAfterADismissChangesNothingAndTheNoticeStaysDismissed() {
        val h = host()
        core(h).raise("torrent", "abc2", "done · another", "torrents", "t:abc2", "Torrents")
        drain(h)
        val seen = record(h, "torrent:abc2")                       // what the page saw before the desk dismissed
        assertIs<Answer.Seen>(ask(h, op("phone", Notices.dismissDraft(seen))))
        val late = ask(h, op("web-1", Notices.readDraft(seen)))
        assertIs<Answer.Seen>(late, "a read after a dismiss of the same occurrence is taken and changes nothing")
        assertEquals(Notices.DISMISSED, record(h, "torrent:abc2").state, "a notice's state never moves backwards")
    }

    @Test
    fun aStaleOccurrenceChangesNothing() {
        val h = host()
        val c = core(h)
        c.raise("torrent", "abc3", "done · first", "torrents", "t:abc3", "Torrents")
        drain(h)
        val first = record(h, "torrent:abc3")
        c.raise("torrent", "abc3", "done · again", "torrents", "t:abc3", "Torrents")
        drain(h)
        assertEquals("2", record(h, "torrent:abc3").occ, "a new raise is the next occurrence")
        assertIs<Answer.Seen>(ask(h, op("phone", Notices.dismissDraft(first))), "a dismiss of occurrence 1 changes nothing")
        // a value with no occurrence as text is refused, never judged by time
        val forgot = Notices.dismissDraft(first).let { d -> d.copy(result = JsonObject((d.result as JsonObject) - "occ")) }
        val a = ask(h, op("web-1", forgot))
        assertIs<Answer.Refused>(a, "a reading effect carries its occurrence")
        assertEquals(Answer.INVALID, a.code)
        val now2 = record(h, "torrent:abc3")
        assertEquals("2", now2.occ)
        assertEquals(Notices.RAISED, now2.state, "occurrence 2 is untouched by occurrence 1's dismiss")
    }

    @Test
    fun aRaiseIsThePcsOwn() {
        val h = host()
        val v = JsonObject(mapOf("occ" to JsonPrimitive("9"), "state" to JsonPrimitive(Notices.RAISED)))
        val a = ask(h, Op("phone", OpId.Queued("s-phone", 1), Notices.WINDOW, Notices.RAISE, listOf("x:y"), v, at = now))
        assertIs<Answer.Refused>(a, "a raise from the phone is refused at apply time")
        assertEquals(Answer.LEVEL, a.code)
        assertNull(value(h, "x:y"))
    }

    @Test
    fun aNotifyRowThatIsOffRaisesNothing() {
        val h = host()
        val c = core(h)
        assertIs<Answer.Seen>(ask(h, Op("local", OpId.Queued("s-row", 1), "t", "set", listOf("notify.done"), JsonPrimitive(false), at = now)))
        c.raise("torrent", "abc4", "done · muted", "torrents", "t:abc4", "Torrents", notifyRow = "rec.t.notify.done")
        drain(h)
        assertNull(value(h, "torrent:abc4"), "the Notify row is off: nothing raised")
        assertIs<Answer.Seen>(ask(h, Op("local", OpId.Queued("s-row", 2), "t", "set", listOf("notify.done"), JsonPrimitive(true), at = now)))
        c.raise("torrent", "abc4", "done · heard", "torrents", "t:abc4", "Torrents", notifyRow = "rec.t.notify.done")
        drain(h)
        assertEquals("done · heard", record(h, "torrent:abc4").body)
    }

    @Test
    fun aNormalRaiseInsideQuietHoursCarriesTheEndInThePcsClock() {
        val h = host()
        val c = core(h, quiet = "22-07")
        c.raise("torrent", "abc5", "done · at night", "torrents", "t:abc5", "Torrents")
        c.raise("torrent", "abc6", "error · at night", "torrents", "t:abc6", "Torrents", urgency = Notices.URGENT)
        drain(h)
        val end = ZonedDateTime.of(2026, 11, 16, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(end, record(h, "torrent:abc5").heldUntil, "held until 07:00 the next morning")
        assertNull(record(h, "torrent:abc6").heldUntil, "URGENT passes quiet hours")
        now = ZonedDateTime.of(2026, 11, 16, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        c.raise("torrent", "abc7", "done · at noon", "torrents", "t:abc7", "Torrents")
        drain(h)
        assertNull(record(h, "torrent:abc7").heldUntil, "outside the hours: not held")
    }

    @Test
    fun aRaiseTheLogDidNotTakeIsSentAgainAtTheTick() {
        val h = host()
        val c = core(h)
        syncFails = true
        c.raise("torrent", "abc8", "done · kept", "torrents", "t:abc8", "Torrents")
        drain(h)
        assertNull(value(h, "torrent:abc8"), "the log did not take it")
        h.executor.call { c.tick() }                              // still failing: kept again, never dropped
        drain(h)
        assertNull(value(h, "torrent:abc8"))
        syncFails = false
        h.executor.call { c.tick() }
        drain(h)
        assertEquals("done · kept", record(h, "torrent:abc8").body, "sent again at the record's tick")
    }

    @Test
    fun theDescriptionListsTheLiveTable() {
        val h = host()
        val c = core(h)
        c.raise("torrent", "a", "done · a", "torrents", "t:a", "Torrents")
        c.raise("torrent", "b", "done · b", "torrents", "t:b", "Torrents")
        drain(h)
        assertIs<Answer.Seen>(ask(h, op("phone", Notices.dismissDraft(record(h, "torrent:a")))))
        val (e, s, items) = h.read(Notices.WINDOW)
        val d = c.describe(wm.damage.core.app.WindowState(Notices.WINDOW, items.items, cursor = wm.damage.core.app.Cursor(e, s)))
        val live = (d["live"] as kotlinx.serialization.json.JsonArray).map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertEquals(listOf("torrent:b"), live, "a dismissed notice leaves the live table")
    }

    // ---- POP P1: the ask, its answer, the withdraw and the agent raiser (D15) ----

    private val yesNo = NoticeAsk(listOf(NoticeChoice("y", "Yes"), NoticeChoice("n", "No")), text = "Other")

    private fun item(h: AppHost, id: String) = h.read(Notices.WINDOW).third.items["rec.notices.$id"]!!

    @Test
    fun aRecordWithNoKindIsANoticeAndARaiseWritesItsKind() {
        val old = buildJsonObject { put("occ", "3"); put("body", "done · written before P1"); put("state", Notices.READ) }
        val r = Notices.parse("torrent:old", old)!!
        assertEquals(Notices.NOTICE, r.kind, "a value with no kind reads as a notice")
        assertNull(r.ask)
        assertNull(r.answer)
        assertEquals(emptyList(), r.actions)
        val h = host()
        core(h).raise("torrent", "k1", "done · plain", "torrents", "t:k1", "Torrents")
        drain(h)
        assertEquals(Notices.NOTICE, value(h, "torrent:k1")!!["kind"]!!.jsonPrimitive.content)
        assertNull(value(h, "torrent:k1")!!["choices"], "a notice carries no ask fields")
    }

    @Test
    fun anAskIsAnsweredOnceOnItsOccurrenceAndLeavesTheLiveTable() {
        val h = host()
        val c = core(h)
        val open = NoticeAction("open", "Open", "torrents", "open")
        c.raise("torrent", "q1", "Remove the made-up download?", "torrents", "t:q1", "Torrents", ask = yesNo, actions = listOf(open))
        drain(h)
        val r = record(h, "torrent:q1")
        assertEquals(Notices.ASK, r.kind)
        assertEquals(yesNo, r.ask, "choices, multi and the typed row's label read back as raised")
        assertEquals(listOf(open), r.actions)
        assertIs<Answer.Seen>(ask(h, op("phone", Notices.answerDraft(r, NoticeAnswer(listOf("y"), null)))))
        val done = record(h, "torrent:q1")
        assertEquals(Notices.ANSWERED, done.state)
        assertEquals(NoticeAnswer(listOf("y"), null), done.answer)
        assertFalse(done.live, "an answered ask leaves the live table (C§7.2 item 4)")
        val first = item(h, "torrent:q1")
        now += 60_000
        assertIs<Answer.Seen>(ask(h, op("web-1", Notices.answerDraft(r, NoticeAnswer(listOf("y"), null)))))
        assertEquals(first.by to first.at, item(h, "torrent:q1").let { it.by to it.at }, "the same answer twice changes nothing (C§2.4)")
        assertIs<Answer.Seen>(ask(h, op("web-1", Notices.answerDraft(r, NoticeAnswer(listOf("n"), null)))))
        assertEquals(NoticeAnswer(listOf("y"), null), record(h, "torrent:q1").answer, "the first answer stands, nothing said")
        assertIs<Answer.Seen>(ask(h, op("web-1", Notices.dismissDraft(r))))
        assertEquals(Notices.ANSWERED, record(h, "torrent:q1").state, "a dismiss after the answer changes nothing")
        val (e, sq, items) = h.read(Notices.WINDOW)
        val d = c.describe(wm.damage.core.app.WindowState(Notices.WINDOW, items.items, cursor = wm.damage.core.app.Cursor(e, sq)))
        assertEquals(0, (d["live"] as kotlinx.serialization.json.JsonArray).size)
    }

    @Test
    fun anAnswerOnAnOlderOccurrenceOrAfterADismissChangesNothing() {
        val h = host()
        val c = core(h)
        c.raise("torrent", "q2", "First question?", "torrents", "t:q2", "Torrents", ask = yesNo)
        drain(h)
        val first = record(h, "torrent:q2")
        c.raise("torrent", "q2", "Second question?", "torrents", "t:q2", "Torrents", ask = yesNo)
        drain(h)
        assertIs<Answer.Seen>(ask(h, op("phone", Notices.answerDraft(first, NoticeAnswer(listOf("y"), null)))))
        val second = record(h, "torrent:q2")
        assertEquals("2", second.occ)
        assertEquals(Notices.RAISED, second.state, "an answer to occurrence 1 leaves occurrence 2 untouched")
        assertNull(second.answer)
        assertIs<Answer.Seen>(ask(h, op("web-1", Notices.dismissDraft(second))))
        assertIs<Answer.Seen>(ask(h, op("phone", Notices.answerDraft(second, NoticeAnswer(listOf("n"), null)))))
        assertEquals(Notices.DISMISSED, record(h, "torrent:q2").state, "the first ending of an occurrence stands (D15)")
        assertNull(record(h, "torrent:q2").answer)
    }

    @Test
    fun anAnswerTheAskDoesNotTakeIsRefusedWithItsReason() {
        val h = host()
        val c = core(h)
        c.raise("torrent", "q3", "Which one?", "torrents", "t:q3", "Torrents", ask = yesNo)
        c.raise("torrent", "n3", "done · a notice", "torrents", "t:n3", "Torrents")
        drain(h)
        val q = record(h, "torrent:q3")
        for ((bad, why) in listOf(NoticeAnswer(listOf("maybe"), null) to "offers no choice",
            NoticeAnswer(listOf("y", "n"), null) to "takes one choice", NoticeAnswer(emptyList(), null) to "names a choice or carries text")) {
            val a = ask(h, op("phone", Notices.answerDraft(q, bad)))
            assertIs<Answer.Refused>(a, "$bad")
            assertEquals(Answer.INVALID, a.code)
            assertTrue(why in a.reason, a.reason)
        }
        val n = ask(h, op("phone", Notices.answerDraft(record(h, "torrent:n3"), NoticeAnswer(listOf("y"), null))))
        assertIs<Answer.Refused>(n)
        assertTrue("only an ask" in n.reason, n.reason)
        assertEquals(Notices.RAISED, record(h, "torrent:q3").state)
        assertIs<Answer.Seen>(ask(h, op("phone", Notices.answerDraft(q, NoticeAnswer(emptyList(), "later, at home")))))
        assertEquals(NoticeAnswer(emptyList(), "later, at home"), record(h, "torrent:q3").answer, "a typed answer alone")
    }

    /** POP P1X pin (review POP-P1-V1 finding 1): on a multi-choice ask, every row unchecked and Done is an answer — the
     *  owner reads "none of these"; refused, only Dismiss would end the ask, which the owner cannot tell from "ignored". */
    @Test
    fun anEmptyAnswerEndsAMultiChoiceAskAndIsStillRefusedOnASingleChoiceOne() {
        val h = host()
        val c = core(h)
        val checks = NoticeAsk(listOf(NoticeChoice("a", "Milk"), NoticeChoice("b", "Bread")), multi = true)
        c.raise("lists", "m1", "Drop these from the list?", "lists", "l:m1", "Lists", ask = checks)
        c.raise("torrent", "s1", "Which one?", "torrents", "t:s1", "Torrents", ask = NoticeAsk(yesNo.choices))
        drain(h)
        assertIs<Answer.Seen>(ask(h, op("phone", Notices.answerDraft(record(h, "lists:m1"), NoticeAnswer(emptyList(), null)))),
            "no row checked, Done: an answer on a multi-choice ask")
        assertEquals(Notices.ANSWERED, record(h, "lists:m1").state)
        assertEquals(NoticeAnswer(emptyList(), null), record(h, "lists:m1").answer)
        val single = ask(h, op("phone", Notices.answerDraft(record(h, "torrent:s1"), NoticeAnswer(emptyList(), null))))
        assertIs<Answer.Refused>(single, "a single-choice ask with no typed row still needs its one choice")
        assertEquals(Answer.INVALID, single.code)
        assertEquals(Notices.RAISED, record(h, "torrent:s1").state)
    }

    @Test
    fun anAnswerAndAWithdrawNeedControlAReadView() {
        val h = host()
        core(h).raise("torrent", "q4", "Keep it?", "torrents", "t:q4", "Torrents", ask = yesNo)
        drain(h)
        // the gate AppNet reads at apply time: the device's level against the action's (C§4.4, C§10.5)
        fun at(level: String, d: Draft): Answer {
            val got = ArrayList<Answer>()
            h.act(op("web-2", d), gate = { Levels.refusal(level, Windows.LEVELS.need(Notices.WINDOW, d.action) ?: Levels.FULL, "notices ${d.action}") }) { got += it }
            h.executor.call {}
            return got.single()
        }
        val r = record(h, "torrent:q4")
        val a = at(Levels.VIEW, Notices.answerDraft(r, NoticeAnswer(listOf("y"), null)))
        assertIs<Answer.Refused>(a, "a device at view cannot answer (O2)")
        assertEquals(Answer.LEVEL, a.code)
        assertTrue("control" in a.reason, a.reason)
        assertIs<Answer.Refused>(at(Levels.VIEW, Notices.withdrawDraft(r)), "nor withdraw another's record")
        assertIs<Answer.Seen>(at(Levels.VIEW, Notices.readDraft(r)), "a reading effect is view")
        assertIs<Answer.Seen>(at(Levels.CONTROL, Notices.answerDraft(r, NoticeAnswer(listOf("y"), null))))
        assertEquals(Notices.ANSWERED, record(h, "torrent:q4").state)
    }

    /** A raise as the agent sends it today (P6 routes it through [NoticeCore]): its occurrence written by hand. */
    private fun raised(id: String, source: String, occ: String) = Draft(Notices.RAISE, listOf(id), buildJsonObject {
        put("occ", occ); put("raisedAt", now); put("source", source); put("body", "Ship the made-up change?")
        put("urgency", Notices.NORMAL); put("gatedBy", "Claude"); put("state", Notices.RAISED); put("kind", Notices.ASK)
        put("choices", buildJsonArray { add(buildJsonObject { put("id", "y"); put("label", "Yes") }) }); put("multi", false)
    })

    @Test
    fun claudeRaisesAndWithdrawsOnlyItsOwnSource() {
        val h = host()
        core(h).raise("torrent", "p5", "done · the PC's", "torrents", "t:p5", "Torrents")
        drain(h)
        assertIs<Answer.Seen>(ask(h, op(Notices.CLAUDE, raised("claude:q5", "claude", "5"))), "its own source")
        assertEquals(Notices.ASK, record(h, "claude:q5").kind)
        assertEquals("claude", item(h, "claude:q5").by, "recorded as the agent that raised it")
        for (d in listOf(raised("torrent:x5", "torrent", "6"), raised("claude:z5", "torrent", "7"),
            Notices.withdrawDraft(record(h, "torrent:p5")), Notices.dismissDraft(record(h, "claude:q5")),
            Notices.answerDraft(record(h, "claude:q5"), NoticeAnswer(listOf("y"), null)))) {
            val a = ask(h, op(Notices.CLAUDE, d))
            assertIs<Answer.Refused>(a, "${d.action} ${d.targets}")
            assertEquals(Answer.LEVEL, a.code)
        }
        assertNull(value(h, "torrent:x5"))
        assertNull(value(h, "claude:z5"))
        assertEquals(Notices.RAISED, record(h, "torrent:p5").state)
        assertEquals(Notices.RAISED, record(h, "claude:q5").state)
        assertIs<Answer.Seen>(ask(h, op(Notices.CLAUDE, Notices.withdrawDraft(record(h, "claude:q5")))))
        assertEquals(Notices.WITHDRAWN, record(h, "claude:q5").state)
        assertFalse(record(h, "claude:q5").live, "a withdrawn record leaves the live table")
        assertIs<Answer.Seen>(ask(h, op(Notices.PC, Notices.withdrawDraft(record(h, "torrent:p5")))), "the PC withdraws its own")
        assertEquals(Notices.WITHDRAWN, record(h, "torrent:p5").state)
    }

    /** POP P1X pin (review POP-P1-V1 finding 2): a raise that is not above its id's standing occurrence changes nothing —
     *  the agent's raise sent again after a lost reply, once he has answered, or a late one with a lower occurrence. */
    @Test
    fun aRaiseNotAboveItsIdsStandingOccurrenceChangesNothing() {
        val h = host()
        assertIs<Answer.Seen>(ask(h, op(Notices.CLAUDE, raised("claude:q6", "claude", "5"))))
        assertIs<Answer.Seen>(ask(h, op("phone", Notices.answerDraft(record(h, "claude:q6"), NoticeAnswer(listOf("y"), null)))))
        val answered = item(h, "claude:q6")
        for (occ in listOf("5", "4")) {
            assertIs<Answer.Seen>(ask(h, op(Notices.CLAUDE, raised("claude:q6", "claude", occ))), "occ $occ is taken")
            val r = record(h, "claude:q6")
            assertEquals("5" to Notices.ANSWERED, r.occ to r.state, "a raise at occ $occ leaves the answered occurrence 5")
            assertEquals(NoticeAnswer(listOf("y"), null), r.answer, "the answer stays")
            assertEquals(answered.by to answered.at, item(h, "claude:q6").let { it.by to it.at })
        }
        assertIs<Answer.Seen>(ask(h, op(Notices.CLAUDE, raised("claude:q6", "claude", "6"))))
        assertEquals("6" to Notices.RAISED, record(h, "claude:q6").let { it.occ to it.state }, "a newer occurrence supersedes")
    }
}
