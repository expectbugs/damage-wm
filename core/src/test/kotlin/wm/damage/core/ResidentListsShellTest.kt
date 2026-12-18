package wm.damage.core

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import wm.damage.core.gfx.IconKind
import wm.damage.core.motion.Transitions
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowView
import wm.damage.core.shell.composeContent
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.transport.Transport
import wm.damage.core.transport.effects
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.EvenHubMsg

/**
 * Build C4 stage K4c (`FIRMWARE.md` §8.9 "Resident lists", "When a write waits", "After a session's start"): window lists resident
 * beside Main at ladder stage 6, by the real shell, end to end in the firmware model ([WindowListShellTest]'s rig on a bit-12
 * build). Context for the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device.
 */
class ResidentListsShellTest {
    private val lists = WindowListShellTest()

    /** A window whose list is [WindowRowsTest.Rows]. */
    private class TextWin(id: String, val n: Int, val thin: Boolean = true) : DamageWindow(id, "Win $id", IconKind.FILES) {
        lateinit var rows: WindowRowsTest.Rows
        override fun view(): WindowView = rows.view
        override fun summary() = Summary("texty")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    /** C4 K4F: a window whose view [make] gives once the rig's cached text stands. */
    private class AnyWin(id: String, private val make: (TextRasterizer) -> WindowView) : DamageWindow(id, "Any $id", IconKind.FILES) {
        lateinit var v: WindowView
        fun with(tx: TextRasterizer) { v = make(tx) }
        override fun view(): WindowView = v
        override fun summary() = Summary("any")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    private fun bare(wins: List<DamageWindow>, plain: Boolean, through: (Transport) -> Transport = { it }) =
        WindowListShellTest.Rig(stage = 6, features = 0x1dff, text = CodeFace(), extra = wins, through = through,
            tweak = { s: ShellSettings -> if (plain) Transitions.Tier.entries.fold(s) { a, t -> a.withTier(t, effects = emptyList()) } else s })
    /** C4 K4F (b-3): each window's rows have their own word, of another length: no row of one list draws as another's. */
    private fun rig(vararg wins: TextWin, plain: Boolean = false, through: (Transport) -> Transport = { it }) = bare(wins.toList(), plain, through)
        .also { r -> for ((k, w) in wins.withIndex()) w.rows = WindowRowsTest.Rows(w.n, r.ct, w.thin, WindowRowsTest.WORDS[k]) }

    private fun staging(r: WindowListShellTest.Rig) = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
    private fun residents(r: WindowListShellTest.Rig): List<String> = r.onLoop { r.shell.residentListsForTest() }
    private suspend fun toMain(r: WindowListShellTest.Rig) {
        var taps = 0                                                          // a window opened from another goes back to it first
        while (r.onLoop { r.shell.currentWindowId() } != null && taps++ < 5) {
            val was = r.onLoop { r.shell.currentWindowId() }
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("back from $was") { r.onLoop { r.shell.currentWindowId() } != was }
            r.done("back from $was")
        }
        assertEquals(null, r.onLoop { r.shell.currentWindowId() }, "Main in front")
    }
    /** The session ends and another starts over the same shell. */
    private suspend fun newSession(r: WindowListShellTest.Rig) {
        val clears = r.shell.stageClears
        r.shell.stop(); r.shell.start()
        r.until("a new session") { r.shell.stageClears > clears && r.t.state.value.effects }
    }
    private suspend fun openBound(r: WindowListShellTest.Rig, id: String): ListStaging { r.open(id); r.windowBound(id); r.done(id); return staging(r) }
    /** Bytes and images to RIGHT since [at], and the cache writes among them. */
    private fun sent(r: WindowListShellTest.Rig, at: Int): Triple<Int, Int, Int> = r.right.drop(at).let { i -> Triple(i.size, i.sumOf { it.size }, i.count { r.cacheWrite(it) }) }
    /** The window lists' own records submitted since the [from]th `stage` note (the wheel's item table follows the windows' order: not theirs). */
    private fun listWrites(r: WindowListShellTest.Rig, from: Int): List<String> = r.notes("stage").drop(from).filter { "the window list's" in it }
    private fun motionIn(p: ByteArray) = if (StartRig.sid(p) == 0x09) DamageMsg.parseMotion(StartRig.body(p)) else null
    private fun appliedIn(p: ByteArray) = if (StartRig.sid(p) == 0x09) DamageMsg.parseApplied(StartRig.body(p)) else null

    /** Item 2: two lists resident; a return binds the list with no write into the cache, its first notch local, through Main and
     *  straight from the other list. Red on one list at a time: the return staged the list whole. */
    @Test
    fun aReturnToAResidentListWritesNothing_K4c(): Unit = virtualTest {
        val a = TextWin("ta", 12); val b = TextWin("tb", 14)
        val r = rig(a, b)
        try {
            r.up()
            val msA = openBound(r, "ta"); lists.notch(r, CfwModes.EV_UPROLL, "on ta")
            val at0 = r.right.size
            val msB = openBound(r, "tb"); lists.notch(r, CfwModes.EV_UPROLL, "on tb")
            println("K4c first opening of tb beside ta: ${sent(r, at0)} images, B, cache writes; ta ${msA.start}..${msA.end}, tb ${msB.start}..${msB.end}")
            assertTrue(msB.end <= msA.start && msB.textRows != null, "tb below ta: ${msB.start}..${msB.end} and ${msA.start}..${msA.end}")
            assertEquals(listOf("tb", "ta"), residents(r))
            val n = r.onLoop { r.shell.windowListBinding.stagings }
            suspend fun back(id: String, ms: ListStaging, how: String) {
                val at = r.right.size; val from = r.notes("stage").size
                openBound(r, id)
                assertTrue(staging(r) === ms, "$how: $id's own staging")
                println("K4c return to $id $how: ${sent(r, at)} images, B, cache writes")
                assertEquals(emptyList(), listWrites(r, from), "$how: nothing of the list written")
                assertTrue(r.since(at).flatten().any { r.isListOf(it, 1) } && r.since(at).flatten().any { r.isSetOf(it, 1) }, "$how: LIST and the SETs")
                lists.notch(r, CfwModes.EV_UPROLL, "$how: the first notch on $id"); lists.notch(r, CfwModes.EV_DOWNROLL, "$how: and back")
            }
            back("ta", msA, "straight from tb")
            toMain(r)
            back("tb", msB, "by Main")
            assertEquals(n, r.onLoop { r.shell.windowListBinding.stagings }, "nothing staged again")
            assertTrue(r.notes("snapback").isEmpty(), "each return is a re-bind, never a snap-back: ${r.notes("snapback")}")
        } finally { r.close() }
    }

    /** Item 2, what a row does while its list is away: the return finds it and writes it in place. */
    @Test
    fun aRowChangedWhileItsListWasAwayIsWrittenInPlaceAtTheReturn_K4c(): Unit = virtualTest {
        val a = TextWin("ta", 12); val b = TextWin("tb", 12)
        val r = rig(a, b)
        try {
            r.up()
            val msA = openBound(r, "ta"); openBound(r, "tb")
            r.onLoop { a.rows.details[1] = "98% 0.7 MB/s"; a.rows.details[6] = "11% 0.1 MB/s" }
            val n = r.onLoop { r.shell.windowListBinding.restageCount }
            openBound(r, "ta")
            r.until("both rows re-staged", 15_000) { r.onLoop { r.shell.windowListBinding.restageCount } == n + 2 }
            r.windowBound("after them")
            assertTrue(staging(r) === msA, "in place")
            repeat(2) { lists.notch(r, CfwModes.EV_UPROLL, "over the changed rows $it") }
        } finally { r.close() }
    }

    /** The trap of two lists of one number (envelope 3): a report of the list left, handled after another list came to the front
     *  and before the rules were told, moves no row of that list. tb stands at row 7, one row past the cursor ta's report names
     *  (6): farther apart the rules' own distance bound turns the report into an ordinary notch whatever the place says, and
     *  only next to it does the place alone keep ta's cursor from being adopted onto tb (the focused read of 2026-12-09: with
     *  tb at row 0 the row `K4c-a-resident-judged-by-the-number` was not caught). */
    @Test
    fun aLateReportOfTheListLeftMovesNoRowOfTheOther_K4c(): Unit = virtualTest {
        val a = TextWin("ta", 12); val b = TextWin("tb", 12)
        val r = rig(a, b, plain = true)
        try {
            r.up()
            r.onLoop { b.rows.view.model.cursor = 7 }; openBound(r, "tb"); r.onLoop { a.rows.view.model.cursor = 5 }; openBound(r, "ta")
            assertEquals(listOf("ta", "tb"), residents(r))
            val rep = java.util.concurrent.atomic.AtomicReference<DamageMsg.Applied?>()
            // the report is handled in the loop turn that opened tb, before the pump that tells the rules
            r.t.onNotify = { arm, p -> val a0 = if (arm == Arm.RIGHT) appliedIn(p) else null
                if (a0 != null && rep.compareAndSet(null, a0)) { r.shell.services.runOnShell { r.shell.services.openWindow("tb", null); r.shell.reportForTest(a0) }; null } else p }
            r.fire(CfwModes.EV_UPROLL)
            r.until("ta's notch reported, tb in front") { rep.get() != null && r.onLoop { r.shell.currentWindowId() } == "tb" }
            assertEquals(6, rep.get()!!.cursor)
            r.done("tb in front"); r.windowBound("tb"); delay(r.q() + 400); r.done("after the burst")
            val at = b.rows.view.model.cursor
            assertTrue(at in 7..8, "the report of ta's notch (row 6) is never adopted onto tb (at 7), at row $at (a notch of today's at most: §6.7): ${r.notes("snapback").takeLast(2)}")
            r.assertOracle("tb after it")
            lists.notch(r, CfwModes.EV_UPROLL, "tb's own notch")
        } finally { r.close() }
    }

    /** AW.3's cut for two lists of one number: a list opened straight from another whose adopted motion may still draw — the slot
     *  is closed ahead of the arriving frame. */
    @Test
    fun anAdoptedMotionIsClosedAheadOfAnotherResidentsFrame_K4c(): Unit = virtualTest {
        val a = TextWin("ta", 12); val b = TextWin("tb", 12)
        val r = rig(a, b, plain = true)
        try {
            r.up()
            openBound(r, "tb"); openBound(r, "ta")
            val at = r.right.size
            val s = r.fire(CfwModes.EV_UPROLL)
            r.until("ta's notch committed", 20_000) { r.since(at).any { ss -> ss.any { r.isCommit(it, s) } } }
            r.onLoop { r.shell.services.openWindow("tb", null) }
            r.done("tb in front"); r.windowBound("tb")
            assertTrue(r.notes("local").any { it.startsWith("a window over the list: slot 0's adopted motion closed ahead") }, "${r.notes("local").takeLast(4)}")
            r.assertOracle("tb")
        } finally { r.close() }
    }

    /** Item 4, C4 K4F item 3 (D131): a list that does not fit takes the place of the fewest — one large list, not the small older one
     *  and the large one — and of the list last in front only where no other choice makes the room: two others go before it. Red on
     *  the least recently used, as many as it takes. */
    @Test
    fun aListThatDoesNotFitEvictsTheFewestNeverTheLastUsed_K4F(): Unit = virtualTest {
        val a = TextWin("ta", 12); val b = TextWin("tb", 48); val c = TextWin("tc", 48); val d = TextWin("td", 44)
        val r = rig(a, b, c, d, plain = true)
        try {
            r.up()
            val order = ArrayList<String>()                                       // by use, the latest first
            suspend fun open(id: String): ListStaging { val ms = openBound(r, id); order.remove(id); order.add(0, id); return ms }
            open("ta"); open("tb"); open("tc")
            assertEquals(listOf("tc", "tb", "ta"), residents(r), "the three are resident: ${r.notes("liststage").filter { it.startsWith("left") }}")
            for ((id, goes) in listOf("td" to setOf("tb"), "tb" to setOf("tc"), "tc" to setOf("ta", "td"))) {
                val before = residents(r); val at = r.right.size
                open(id)
                val now = residents(r)
                println("K4F $id opened with $before resident: left ${before - now.toSet()}; ${sent(r, at)} images, B, cache writes; ${staging(r).let { "${it.bytes} B at ${it.start}..${it.end}" }}")
                assertEquals(id, now.first(), "the list in front is resident")
                assertEquals(order.filter { it in now }, now, "in the order of use")
                assertEquals(goes, (before - now.toSet()).toSet(), "$id opened with $before: ${r.notes("liststage").filter { it.startsWith("left") }.takeLast(2)}")
                lists.notch(r, CfwModes.EV_UPROLL, "on $id")
            }
        } finally { r.close() }
    }

    /** Pin (§8.9 "Resident lists"): a second document of a window and level opened while the area is full — the first,
     *  parked and never in front again (every way in makes a fresh model), leaves before the second is placed, so its
     *  room takes the second and no live list is evicted for it. The area is filled with small lists until one evicts
     *  another, then the first document is opened (the most recently used: the place keeps it wherever another choice
     *  exists). */
    @Test
    fun aDeadDocumentLeavesBeforeTheNextIsPlacedAndNoLiveListIsEvicted_TRD(): Unit = virtualTest {
        val small = List(20) { TextWin("t$it", 12) }
        val doc = DocumentRowsShellTest.DocWin(200)
        val r = bare(small + doc, plain = true).also { r ->
            for ((k, w) in small.withIndex()) w.rows = WindowRowsTest.Rows(w.n, r.ct, w.thin, WindowRowsTest.WORDS[k % WindowRowsTest.WORDS.size] + "$k")
            doc.tx = r.ct
        }
        try {
            r.up()
            var opened = 0
            while (r.onLoop { r.shell.residentCountsForTest() }.second == 0) {
                assertTrue(opened < small.size, "the area holds all ${small.size} small lists: ${residents(r)}")
                openBound(r, small[opened++].id)
            }
            r.open("doc")
            r.windowBound("the first document")
            val ms0 = staging(r)
            val live = residents(r) - "doc"
            val ev0 = r.onLoop { r.shell.residentCountsForTest() }.second
            val notes0 = r.notes("liststage").size
            r.onLoop { doc.model = wm.damage.core.shell.DocModel(); r.shell.composeContent() }
            r.until("the second document staged") { r.onLoop { r.shell.windowListBinding.staging }.let { it != null && it !== ms0 } }
            r.windowBound("the second document")
            val left = r.notes("liststage").drop(notes0).filter { it.startsWith("left the cache") }
            println("TRD $opened small lists opened before the first document; ${staging(r).bytes} B a document; left the cache for the second: $left")
            assertTrue(r.onLoop { ms0 !in r.shell.windowList.stagings() }, "the first document's staging left: $left")
            assertEquals(ev0, r.onLoop { r.shell.residentCountsForTest() }.second, "no list evicted for the second document: $left")
            assertEquals(live.toSet(), (residents(r) - "doc").toSet(), "the live lists stay resident: $left")
            lists.notch(r, CfwModes.EV_UPROLL, "the second document's first notch")
        } finally { r.close() }
    }

    /** C4 K4F item 1 (a-3; §8.9 "A return"): two lists under one model with equal counts and one row alike, a third list between — the
     *  return finds the second under the first's key and never binds it: it is staged anew. A title that changed while the rows did
     *  not costs a compare and no write; one that changed while the list was in front is no other title. Red on `622e42be`: the
     *  first list's records were offered for the second's rows. */
    @Test
    fun aReturnUnderAnotherTitleIsNeverTheListThatWas_K4F(): Unit = virtualTest {
        lateinit var r: WindowListShellTest.Rig
        val w = WindowRowsTest.SwapWindow("sw", 20, { r.ct })
        r = bare(listOf(w), plain = true)
        suspend fun show(at: String, what: String) {
            r.onLoop { w.at = at; r.shell.services.requestRender(w) }
            r.done(what); r.windowBound(what)
        }
        try {
            r.up()
            val msA = openBound(r, "sw"); lists.notch(r, CfwModes.EV_UPROLL, "on a"); lists.notch(r, CfwModes.EV_DOWNROLL, "back on a")
            show("up", "up"); lists.notch(r, CfwModes.EV_UPROLL, "on up")
            // shown, and not composed yet: the list that comes back under another title is not on offer
            r.onLoop { w.at = "b" }
            r.until("up's entries cleared") { r.entriesOn(Arm.RIGHT, 1).isEmpty() }
            delay(500)
            assertEquals(emptyList(), r.entriesOn(Arm.RIGHT, 1), "a's records are not offered for b's rows before b is composed: ${r.notes("liststage").takeLast(2)}")
            show("b", "b")
            r.until("b staged anew") { r.onLoop { r.shell.windowListBinding.let { it.staging != null && it.staging !== msA && it.counted } } }
            r.done("b"); r.windowBound("b")
            assertTrue(r.notes("liststage").any { "back under another title" in it && it.startsWith("dropped") }, "said: ${r.notes("liststage").takeLast(5)}")
            repeat(3) { lists.notch(r, CfwModes.EV_UPROLL, "on b $it") }
            val msB = staging(r)
            // another title, the same rows: compared, and nothing of the list written
            show("up", "up again"); r.onLoop { w.said = "Folder b · 3 new" }
            val from = r.notes("stage").size; val n = r.onLoop { r.shell.windowListBinding.stagings }
            show("b", "b under a notice")
            assertTrue(r.notes("liststage").last { it.startsWith("back —") }.contains("under another title: offered once compared"), "${r.notes("liststage").takeLast(3)}")
            assertTrue(staging(r) === msB && n == r.onLoop { r.shell.windowListBinding.stagings }, "b's own staging")
            assertEquals(emptyList(), listWrites(r, from), "nothing of the list written")
            lists.notch(r, CfwModes.EV_UPROLL, "on b under a notice")
            // its title goes while it is in front: no other title at the next return
            r.onLoop { w.said = null; r.shell.services.requestRender(w) }; r.done("the notice gone")
            show("up", "up once more"); show("b", "b under its own title")
            assertTrue(!r.notes("liststage").last { it.startsWith("back —") }.contains("another title"), "${r.notes("liststage").takeLast(3)}")
            assertTrue(staging(r) === msB, "b's own staging still")
            lists.notch(r, CfwModes.EV_UPROLL, "on b at last")
            // (the row `K4F-a-title-as-staged`): a title that changes while the list is in front, and stands, is its title at the
            // next return — no other title, offered with no compare (not the title its view had when it was staged)
            r.onLoop { w.said = "Folder b · 1 new"; r.shell.services.requestRender(w) }; r.done("a notice while b is in front")
            show("up", "up, the notice standing"); show("b", "b under the title it left with")
            assertTrue(!r.notes("liststage").last { it.startsWith("back —") }.contains("another title"), "${r.notes("liststage").takeLast(3)}")
            assertTrue(staging(r) === msB, "b's own staging, under the title it left with")
        } finally { r.close() }
    }

    /** C4 K4F item 1 (a-1): `allChangedFor` does not outlive the list's time in front — a list wholly changed once in front (its staging
     *  anew), then replaced whole while another list was in front, is staged anew again, never a row at a time. */
    @Test
    fun theOnceOfAWhollyChangedListIsOfItsTimeInFront_K4F(): Unit = virtualTest {
        val a = TextWin("ta", 12); val b = TextWin("tb", 12)
        val r = rig(a, b, plain = true)
        try {
            r.up()
            val ms0 = openBound(r, "ta")
            fun other(word: String) { for (i in 0 until 12) a.rows.titles[i] = "$word $i" }
            r.onLoop { other("Larch"); r.shell.services.requestRender(a) }
            r.until("staged anew in front") { r.onLoop { r.shell.windowListBinding.let { it.staging != null && it.staging !== ms0 && it.counted } } }
            r.done("anew"); r.windowBound("anew")
            val ms1 = staging(r)
            openBound(r, "tb")
            r.onLoop { other("Sycamore") }
            val n = r.onLoop { r.shell.windowListBinding.restageCount }
            r.open("ta")
            r.until("staged anew after its return") { r.onLoop { r.shell.windowListBinding.let { it.staging != null && it.staging !== ms1 && it.counted } } || r.onLoop { r.shell.windowListBinding.restageCount } > n + 1 }
            assertEquals(n, r.onLoop { r.shell.windowListBinding.restageCount }, "no row in place: ${r.notes("liststage").takeLast(4)}")
            r.done("ta again"); r.windowBound("ta again")
            lists.notch(r, CfwModes.EV_UPROLL, "on ta again")
        } finally { r.close() }
    }

    /** C4 K4F item 2 (a-4; §8.9 "After a session's start"): a list opened since the wake is never evicted by the staging behind Main: what
     *  finds no room stays out, said, and is staged when it is opened. Red on `622e42be`: the list lost with the session took a newer one's room. */
    @Test
    fun aStagingBehindMainEvictsNothing_K4F(): Unit = virtualTest {
        val a = TextWin("ta", 48); val b = TextWin("tb", 48); val c = TextWin("tc", 12); val d = TextWin("td", 48)
        val r = rig(a, b, c, d, plain = true)
        try {
            r.up(); openBound(r, "ta"); openBound(r, "tb")
            assertEquals(listOf("tb", "ta"), residents(r))
            newSession(r)
            r.done("the new session"); r.windowBound("tb")
            openBound(r, "td")
            assertEquals(listOf("td", "tb") to listOf("ta"), residents(r) to r.onLoop { r.shell.residentsOwedForTest() }, "two since the wake, one owed")
            val ev = r.onLoop { r.shell.residentCountsForTest() }.second
            toMain(r)
            r.until("nothing owed", 60_000) { r.onLoop { r.shell.residentsOwedForTest().isEmpty() } }
            r.done("behind Main")
            assertEquals(ev, r.onLoop { r.shell.residentCountsForTest() }.second, "nothing evicted: ${r.notes("liststage").filter { it.startsWith("left") }}")
            assertEquals(setOf("td", "tb"), residents(r).toSet(), "both opened since the wake stand")
            assertEquals(1, r.notes("liststage").count { it.startsWith("not staged again behind Main") }, "what found no room is said once: ${r.notes("liststage").takeLast(5)}")
            openBound(r, "ta"); lists.notch(r, CfwModes.EV_UPROLL, "on ta, opened")
            assertEquals("ta", residents(r).first(), "opened, it evicts as any")
            assertEquals(ev + 1, r.onLoop { r.shell.residentCountsForTest() }.second)
        } finally { r.close() }
    }

    /** C4 K4F item 4 (D131): a list of 33 to 64 rows that does not fit whole is a window of 48 or 32 of its rows, its notches local, its
     *  window moving; nothing of it on the strip. Red on `622e42be`: 64 rows or fewer had no window. */
    @Test
    fun aListOf60RowsThatDoesNotFitIsAWindow_K4F(): Unit = virtualTest {
        val w0 = AnyWin("pics") { tx -> WindowRowsTest.Pictured(60, tx).view }
        val r = bare(listOf(w0), plain = true)
        w0.with(r.ct)
        try {
            r.up(); val ms = openBound(r, "pics")
            println("K4F 60 rows: ${r.notes("liststage").takeLast(3).map { it.take(200) }}")
            val w = assertNotNull(ms.window, "a window")
            assertTrue(ms.textRows != null && ms.total == 60 && w.size == 48, "${ms.rows} of ${ms.total}")
            assertTrue(r.notes("liststage").any { "its 60 rows do not fit" in it && "a window of 48 is tried" in it }, "said")
            assertEquals(1, r.notes("liststage").count { "its 60 rows do not fit" in it }, "painted whole once")
            repeat(3) { lists.notch(r, CfwModes.EV_UPROLL, "in the window $it") }
            r.onLoop { (w0.v as WindowView.ListView).model.cursor = 40; r.shell.services.requestRender(w0) }        // pictures of its own a row: no room holds them, so the window moves whole
            r.until("its window at row 40", 30_000) { r.onLoop { r.shell.windowListBinding.let { b -> b.staging?.let { it !== ms && it.window?.cursorOf(40) != null } == true && b.counted } } }
            r.done("at row 40"); r.windowBound("at row 40"); lists.notch(r, CfwModes.EV_DOWNROLL, "at row 40")
        } finally { r.close() }
    }

    /** C4 K4F (a-5): only the space makes a window smaller: a list refused for anything else (§7.12's budget here) is painted and refused
     *  once. Red on the retry at every refusal. */
    @Test
    fun aRefusalThatIsNotTheSpacesIsSaidOnce_K4F(): Unit = virtualTest {
        val painted = java.util.concurrent.atomic.AtomicInteger()
        val w = AnyWin("hv") { tx -> WindowRowsTest.Heavy(150, tx) { if (it == 75) painted.incrementAndGet(); true }.view }
        val r = bare(listOf(w), plain = true)
        w.with(r.ct)
        try {
            r.up(); r.onLoop { (w.v as WindowView.ListView).model.cursor = 60 }; r.open("hv")
            r.until("refused") { r.notes("liststage").any { "cannot be staged" in it } }
            r.done("refused")
            delay(1_500); r.done("and nothing more")
            println("K4F heavy: ${r.notes("liststage")}; row 75 painted ${painted.get()} times")
            assertEquals(0, r.notes("liststage").count { "is tried" in it }, "no smaller window is tried: ${r.notes("liststage")}")
            assertEquals(1, r.notes("liststage").count { "cannot be staged" in it && "§7.12" in it }, "said once")
            assertEquals(null, r.onLoop { r.shell.windowListBinding.staging })
        } finally { r.close() }
    }

    /** Item 4: a list that needs the room of a list whose motion may draw waits for the motion's end as RIGHT reports it; a notch
     *  of the evicted list reported after that ends in a snap-back, not in a wrong row. */
    @Test
    fun aListWhoseMotionMayDrawIsNotEvictedUntilItEnds_K4c(): Unit = virtualTest {
        val a = TextWin("ta", 24, thin = false); val b = TextWin("tb", 24, thin = false)
        val r = rig(a, b, plain = true)
        try {
            r.up(); openBound(r, "ta")
            val held = CopyOnWriteArrayList<ByteArray>()
            var rep: ByteArray? = null
            val s = java.util.concurrent.atomic.AtomicInteger(-1)
            r.t.onNotify = { arm, p ->
                if (arm == Arm.RIGHT) appliedIn(p)?.let { rep = p }
                if (arm == Arm.RIGHT && motionIn(p)?.let { it.slot == ListStaging.SLOT } == true) { held += p; null } else p
            }
            s.set(r.fire(CfwModes.EV_UPROLL))
            // the report heard by the transport AND adopted by the shell with ta in front: one handled after tb's opening is
            // applied as today's notch on tb (`LocalRules` "focus"), which is not this test's case
            r.until("ta's notch reported and adopted") { rep != null && r.onLoop { a.rows.view.model.cursor } != 0 }
            r.onLoop { r.shell.services.openWindow("tb", null) }
            // the bodies are held back and the burst's SETTLE is far: the glasses may still draw from ta
            r.until("tb waits", 20_000) { r.notes("liststage").any { it.startsWith("waits") } || r.onLoop { r.shell.windowListBinding.staging != null && "tb" in r.shell.residentListsForTest() } }
            assertTrue(r.notes("liststage").any { it.startsWith("waits") }, "tb was not laid over ta: ${r.notes("liststage").takeLast(3)}")
            assertEquals(listOf("ta"), residents(r), "ta stands")
            r.t.onNotify = null
            for (p in held) r.t.deliver(Arm.RIGHT, p)
            r.done("tb"); r.windowBound("tb")
            assertEquals(listOf("tb"), residents(r), "ta's room was needed: it left after the motion's end")
            val applied = assertNotNull(appliedIn(rep!!))
            val late = DamageMsg.Applied(applied.fields + (1 to (r.sim.bindForTest(Arm.RIGHT).seq + 0L)))
            assertEquals(0, b.rows.view.model.cursor)
            r.onLoop { r.shell.reportForTest(late) }
            delay(r.q() + 400); r.done("after the late report")
            assertEquals(0, b.rows.view.model.cursor, "a report naming ta's list moved no row of tb")
            r.assertOracle("tb")
            lists.notch(r, CfwModes.EV_UPROLL, "tb's own notch")
        } finally { r.close() }
    }

    /** Item 3, `stageSubmit`: the bytes of a list whose motion may draw are written again (its row count changed) only once RIGHT's
     *  114 said the end. Red with the first site's guard removed: the write's first piece went at once. */
    @Test
    fun aRecordsFirstPieceWaitsForTheMotionsEnd_K4c(): Unit = virtualTest {
        val a = TextWin("ta", 12)
        val r = rig(a, plain = true)
        try {
            r.up(); val ms = openBound(r, "ta")
            val held = CopyOnWriteArrayList<ByteArray>()
            r.t.onNotify = { arm, p -> if (arm == Arm.RIGHT && motionIn(p)?.let { it.slot == ListStaging.SLOT } == true) { held += p; null } else p }
            val at = r.right.size
            val s = r.fire(CfwModes.EV_UPROLL)
            r.until("ta's notch committed", 20_000) { r.since(at).any { ss -> ss.any { r.isCommit(it, s) } } }
            r.onLoop { a.rows.shown = 11; r.shell.services.requestRender(a) }
            r.until("its bytes' write waits", 20_000) { r.notes("stage").any { "waits at piece 1" in it } || r.right.drop(at).any { r.cacheWrite(it) } }
            assertEquals(0, r.right.drop(at).count { r.cacheWrite(it) }, "no piece went under the motion: ${r.notes("stage").takeLast(3)}")
            r.t.onNotify = null
            for (p in held) r.t.deliver(Arm.RIGHT, p)
            r.done("ta again"); r.windowBound("ta")
            assertTrue(staging(r) !== ms && staging(r).rows == 11)
            r.assertOracle("after the write"); lists.notch(r, CfwModes.EV_UPROLL, "on the new staging")
        } finally { r.close() }
    }

    /** Item 3, `pumpStagePiece`: a report heard between two pieces says a motion of the list written over may draw — the next piece
     *  waits, here for the ack of the burst's lone SETTLE (its 114 bodies never come). Red with the second site's guard removed. */
    @Test
    fun aLaterPieceWaitsToo_AndALostBodyIsReleasedByALaterAck_K4c(): Unit = virtualTest {
        val a = TextWin("ta", 26, thin = false)
        val r = rig(a, plain = true)
        try {
            r.up(); val ms = openBound(r, "ta")
            var rep: ByteArray? = null
            r.t.onNotify = { arm, p -> if (arm == Arm.RIGHT) appliedIn(p)?.let { rep = p }; p }
            lists.notch(r, CfwModes.EV_UPROLL, "a notch whose report is kept")
            r.t.onNotify = { arm, p -> if (arm == Arm.RIGHT && motionIn(p)?.let { it.slot == ListStaging.SLOT } == true) null else p }
            val rep2 = assertNotNull(appliedIn(rep!!)).let { DamageMsg.Applied(it.fields + (1 to it.s!! + 1L)) }
            val told = java.util.concurrent.atomic.AtomicInteger(-1)
            r.onImage = { img -> if (r.cacheWrite(img) && told.compareAndSet(-1, r.right.size)) r.shell.services.runOnShell { r.shell.reportForTest(rep2) } }
            val small = WindowRowsTest.Rows(24, r.ct)
            r.onLoop { a.rows = small; r.shell.services.requestRender(a) }
            r.until("a piece waits", 30_000) { r.notes("stage").any { "waits at piece" in it } || r.onLoop { r.shell.windowListBinding.let { it.staging !== ms && it.counted } } }
            assertTrue(r.notes("stage").any { "waits at piece" in it && "piece 1 of" !in it }, "a later piece waited: ${r.notes("stage").takeLast(4)}")
            r.onImage = null
            r.done("ta again, no 114 body heard"); r.windowBound("ta")
            assertEquals(24, staging(r).rows)
            r.t.onNotify = null
            r.assertOracle("after it")
        } finally { r.close() }
    }

    /** Item 3: the session restarts inside a hold, and nothing is left of it — the list in front is staged, bound and local again. */
    @Test
    fun aSessionRestartInsideAHoldLeavesNothing_K4c(): Unit = virtualTest {
        val a = TextWin("ta", 12)
        val r = rig(a, plain = true)
        try {
            r.up(); openBound(r, "ta")
            r.t.onNotify = { arm, p -> if (arm == Arm.RIGHT && motionIn(p)?.let { it.slot == ListStaging.SLOT } == true) null else p }
            val at = r.right.size
            val s = r.fire(CfwModes.EV_UPROLL)
            r.until("ta's notch committed", 20_000) { r.since(at).any { ss -> ss.any { r.isCommit(it, s) } } }
            r.onLoop { a.rows.shown = 11; r.shell.services.requestRender(a) }
            r.until("its bytes' write waits", 20_000) { r.notes("stage").any { "waits at piece 1" in it } }
            r.t.onNotify = null
            newSession(r)
            r.done("the new session"); r.windowBound("ta")
            assertEquals(11, staging(r).rows)
            lists.notch(r, CfwModes.EV_UPROLL, "after the restart")
        } finally { r.close() }
    }

    /** C4 K4F (b-6): Silent Mode inside a hold — the lease goes, so no motion draws any more: the map holds nothing while the glasses
     *  sleep, and after the wake's session the list in front is staged, bound and local again. Red without the clear at the sleep. */
    @Test
    fun silentModeInsideAHoldLeavesNothing_K4F(): Unit = virtualTest {
        val a = TextWin("ta", 12)
        val r = rig(a, plain = true)
        try {
            r.up(); openBound(r, "ta")
            r.t.onNotify = { arm, p -> if (arm == Arm.RIGHT && motionIn(p)?.let { it.slot == ListStaging.SLOT } == true) null else p }
            val at = r.right.size
            val s = r.fire(CfwModes.EV_UPROLL)
            r.until("ta's notch committed", 20_000) { r.since(at).any { ss -> ss.any { r.isCommit(it, s) } } }
            r.onLoop { a.rows.shown = 11; r.shell.services.requestRender(a) }
            r.until("its bytes' write waits", 20_000) { r.notes("stage").any { "waits at piece 1" in it } }
            assertNotNull(r.onLoop { r.shell.residentMotionForTest() }, "a hold stands")
            r.sim.setSilent(true)
            r.until("asleep") { r.shell.glassesAsleep }
            assertEquals(null, r.onLoop { r.shell.residentMotionForTest() }, "and none while the glasses sleep")
            r.t.onNotify = null
            r.sim.setSilent(false, push = false)                                  // the wake is this test's own session start
            newSession(r)
            r.done("the wake's session")
            var up = 0
            while (r.onLoop { r.shell.notifications.active } && up++ < 4) {        // the sleep's own notice lies over the list: dismissed as he does, once it takes input
                val n = r.onLoop { r.shell.notifications.current }
                r.until("the notice takes input") { r.onLoop { r.shell.notifications.focused || r.shell.notifications.current !== n } }
                r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
                r.until("the notice gone") { r.onLoop { !r.shell.notifications.animating && r.shell.notifications.current !== n } }
                r.done("the notice gone")
            }
            r.windowBound("ta")
            assertEquals(11, staging(r).rows)
            lists.notch(r, CfwModes.EV_UPROLL, "after the wake")
        } finally { r.close() }
    }

    /** C4 K4F (b-6): a move of a long list's window whose write failed — the glasses may hold some of its bytes, belief holds none:
     *  the list is dropped, said, and staged whole at the row it stands on. */
    @Test
    fun aMoveWhoseWriteIsLostStagesTheListWhole_K4F(): Unit = virtualTest {
        val a = TextWin("ta", 200)
        lateinit var spy: StagePiecesTest.Spy
        val r = rig(a, plain = true, through = { t -> StagePiecesTest.Spy(t).also { spy = it } })
        try {
            r.up(); val ms = openBound(r, "ta")
            spy.failNextAtOrPast = ms.start
            r.onLoop { a.rows.view.model.cursor = 100; r.shell.services.requestRender(a) }
            r.until("the move's write failed") { r.notes("liststage").any { it.startsWith("dropped") && "the window's move failed" in it } }
            r.until("staged anew") { r.onLoop { r.shell.windowListBinding.let { it.staging != null && it.staging !== ms && it.counted } } }
            r.done("anew"); r.windowBound("anew")
            assertEquals(0, r.onLoop { r.shell.windowListBinding.rebases }, "no move was booked")
            assertNotNull(staging(r).window!!.cursorOf(100), "its window holds the row it stands on")
            repeat(2) { lists.notch(r, CfwModes.EV_UPROLL, "after it $it") }
        } finally { r.close() }
    }

    /** Item 5 (§8.9 "A long list"): 200 rows as a window of 64; every notch local while the window moves by LIST under the cursor — none
     *  is a snap-back, the pixels the window's own; a jump stages nothing whole; a list of 64 rows is bound whole. */
    @Test
    fun aListOf200RowsIsAWindowThatMovesByList_K4c(): Unit = virtualTest {
        val a = TextWin("ta", 200); val b = TextWin("tb", 64)
        val r = rig(a, b, plain = true)
        try {
            r.up(); val ms = openBound(r, "ta")
            val w = assertNotNull(ms.window)
            assertEquals(200 to 64, ms.total to ms.rows)
            fun row() = r.onLoop { a.rows.view.model.cursor }
            fun moves() = r.onLoop { r.shell.windowListBinding.rebases }
            suspend fun notch(ev: Int, what: String) {
                val from = row(); val at = r.right.size; val atLeft = r.left.size; val snaps = r.notes("snapback").size
                val step = assertNotNull(r.list().entryFor(ev)).step
                val s = r.fire(ev)
                r.until("$what: committed") { r.since(at).any { ss -> ss.any { r.isCommit(it, s) } } }
                delay(r.q() + 700); r.settle(what)
                assertEquals(Math.floorMod(from + step, 200), row(), what)
                assertEquals(snaps, r.notes("snapback").size, "$what: ${r.notes("snapback").takeLast(2)}")
                r.assertOracle(what)
                r.nothingDrawnOver(ms.pan(ListStaging.WHOLE, step), s, at, atLeft, what)
            }
            repeat(w.count / 2 - w.margin + 3) { i ->
                notch(CfwModes.EV_UPROLL, "up $i")
                if (w.due(row()) != null || moves() > 0) r.windowBound("up $i")
            }
            r.until("the window moved", 30_000) { moves() == 1 }
            r.windowBound("after the move")
            assertTrue(staging(r) === ms && r.notes("liststage").any { "window moved" in it }, "in place")
            repeat(2) { notch(CfwModes.EV_UPROLL, "after the move, up $it"); notch(CfwModes.EV_DOWNROLL, "and down $it") }
            val at = r.right.size
            r.onLoop { a.rows.view.model.cursor = 150; r.shell.services.requestRender(a) }
            r.until("it moved to the row jumped to", 30_000) { moves() == 2 }
            r.windowBound("at row 150")
            assertTrue(staging(r) === ms, "no row shared, still in place")
            println("K4c long list: staged ${ms.bytes} B; a jump's move: ${sent(r, at)} images, B, cache writes; ${r.notes("liststage").filter { "window moved" in it }}")
            notch(CfwModes.EV_DOWNROLL, "at row 150")
            val whole = openBound(r, "tb")
            assertTrue(whole.window == null && whole.rows == 64 && whole.ring, "64 rows go whole, a ring")
            lists.notch(r, CfwModes.EV_DOWNROLL, "the wrap of 64 rows")
        } finally { r.close() }
    }

    /** Item 5: a notch while the window's move is under way is the phone's, said; nothing fires on the glasses, no row is wrong. */
    @Test
    fun aNotchDuringARebaseIsThePhones_K4c(): Unit = virtualTest {
        val a = TextWin("ta", 200)
        val r = rig(a, plain = true)
        try {
            r.up(); val ms = openBound(r, "ta")
            val told = java.util.concurrent.atomic.AtomicBoolean(); val notched = java.util.concurrent.atomic.AtomicBoolean()
            // the notch goes on the rig's scope once this image's task is done: on the rig's clock, which a thread of its own is not
            r.onImage = { img -> if (r.cacheWrite(img) && told.compareAndSet(false, true)) {
                r.scope.launch { r.fire(CfwModes.EV_UPROLL); notched.set(true) } } }
            val applied0 = r.notes("applied").size
            val from = ms.window!!.let { w -> w.rowAt(w.count - 5) }
            r.onLoop { a.rows.view.model.cursor = from; r.shell.services.requestRender(a) }
            r.until("a notch inside the move", 30_000) { notched.get() }
            r.until("the window moved", 30_000) { r.onLoop { r.shell.windowListBinding.rebases } >= 1 }
            r.onImage = null
            r.done("after it"); r.windowBound("after it")
            assertEquals(1, Math.abs(r.onLoop { a.rows.view.model.cursor } - from), "the phone moved the cursor by its notch")
            assertTrue(r.notes("liststage").any { "a notch until it is offered again is the phone's" in it }, "said")
            assertTrue(staging(r) === ms)
            assertEquals(applied0, r.notes("applied").size, "nothing fired on the glasses: the entries were cleared")
            r.assertOracle("after the move"); lists.notch(r, CfwModes.EV_DOWNROLL, "local again")
        } finally { r.close() }
    }

    /** §8.9 "After a session's start": the list in front is staged first, whatever was used before it; the others only with Main
     *  in front, the most recently used first, and one whose window shows no list any more is left out. Red on the order by age. */
    @Test
    fun afterASessionStartTheListInFrontIsStagedFirstAndTheOthersBehindMain_K4c(): Unit = virtualTest {
        val a = TextWin("ta", 8); val b = TextWin("tb", 8); val c = TextWin("tc", 8)
        val r = rig(a, b, c, plain = true)
        try {
            // each opened from Main: closed, a window opened from another brings that one in front on its way, which is a use of it
            r.up(); for (w in listOf("ta", "tb", "tc")) { openBound(r, w); toMain(r) }
            openBound(r, "tb")
            assertEquals(listOf("tb", "tc", "ta"), residents(r))
            val n0 = r.notes("liststage").size
            fun staged() = r.notes("liststage").drop(n0).filter { it.startsWith("staged") }.map { it.substringAfter("cache: ").substringBefore(" level") }
            newSession(r)
            r.until("staged again") { staged().isNotEmpty() }
            r.done("the new session"); r.windowBound("tb")
            assertEquals(listOf("tb"), staged(), "the list in front first, and it alone while its window is in front")
            toMain(r)
            r.until("both others staged behind Main", 60_000) { staged().size == 3 && r.onLoop { r.shell.residentsOwedForTest().isEmpty() } }
            r.done("behind Main")
            assertEquals(listOf("tb", "tc", "ta"), staged(), "the most recently used first")
            assertEquals(listOf("tb", "tc", "ta"), residents(r), "staged behind Main, each keeps its place in the order of use")
            val n = r.onLoop { r.shell.windowListBinding.stagings }
            val from = r.notes("stage").size
            openBound(r, "ta")
            assertEquals(emptyList(), listWrites(r, from), "the return writes nothing: ${r.notes("liststage").takeLast(3)}")
            assertEquals(n, r.onLoop { r.shell.windowListBinding.stagings })
            assertEquals(listOf("ta", "tb", "tc"), residents(r), "opened, the one staged last behind Main is the one used last")
            lists.notch(r, CfwModes.EV_UPROLL, "on ta")
        } finally { r.close() }
    }

    /** C4 K4d (K4's second review pass, finding 2): a paint begun for one list is never finished for another under its key — left with rows
     *  still to paint, its sibling is painted from its own first row. Red on `9b102406`: a's rows were bound as b's. */
    // real time: a paint left begun lasts no time on the stepped clock (a look each step never sees one), so the act inside it needs the loop's own pace
    @Test
    fun aPaintLeftBegunIsNeverItsSiblings_K4d(): Unit = runBlocking {
        lateinit var r: WindowListShellTest.Rig
        val w = WindowRowsTest.SwapWindow("sw", 60, { r.ct })
        val before = WindowRowsTest.SwapWindow("s0", 8, { r.ct })
        r = bare(listOf(w, before), plain = true)
        try {
            // the same words, titles and icons in front before, in a window of its own: a paint starts again whenever the atlas learns something
            r.up(); openBound(r, "s0")
            for (at in listOf("b", "up", "a", "b", "up")) { r.onLoop { before.at = at; r.shell.services.requestRender(before) }; r.done("before $at"); r.windowBound("before $at") }
            w.at = "up"; openBound(r, "sw")
            r.onLoop { w.at = "a"; r.shell.services.requestRender(w) }
            var left = 0
            val end = System.currentTimeMillis() + 30_000
            while (left == 0 && System.currentTimeMillis() < end) left = r.onLoop {
                val p = r.shell.windowListPaintForTest()
                if (p != null && p.second == 60 && p.first in 1..50) { w.at = "up"; r.shell.services.requestRender(w); p.first } else 0 }
            assertTrue(left in 1..50, "a was left with rows to paint: $left; ${r.notes("liststage").takeLast(3)}")
            r.done("up again"); r.windowBound("up again")
            val from = r.notes("liststage").size
            r.onLoop { w.at = "b"; r.shell.services.requestRender(w) }
            r.done("b"); r.windowBound("b")
            fun words(rec: wm.damage.core.motion.Motion.RowRecord) = rec.items.filterIsInstance<wm.damage.core.motion.Motion.Run>().joinToString("|") { run -> run.glyphs.filter { it.first >= 32 }.joinToString("") { it.first.toChar().toString() } }
            val recs = staging(r).textRows!!.recs
            assertEquals(emptyList(), (0 until 60).filter { it != 1 && "Blackthorn" !in words(recs[it]) }.map { "$it ${words(recs[it])}" }, "every row b's own (row 1 is alike; a left at row $left)")
            assertEquals(emptyList(), r.notes("liststage").drop(from).filter { it.startsWith("dropped") }, "and none staged twice")
            lists.notch(r, CfwModes.EV_UPROLL, "on b")
        } finally { r.close() }
    }

    /** C4 K4d (finding 3): a return under another title with no row to compare — the cursor stands outside the resident's window of a long list —
     *  is another list until shown otherwise: staged anew. Red on `9b102406`: the window moved with the other list's records in it. */
    @Test
    fun aReturnWithNothingToCompareIsStagedAnew_K4d(): Unit = virtualTest {
        lateinit var r: WindowListShellTest.Rig
        val w = WindowRowsTest.SwapWindow("sw", 200, { r.ct })
        r = bare(listOf(w), plain = true)
        try {
            r.up()
            val model = (w.lists.getValue("a").view).model
            r.onLoop { model.cursor = 60 }
            val ms = openBound(r, "sw")
            val win = assertNotNull(ms.window)
            fun show(at: String) = r.onLoop { w.at = at; r.shell.services.requestRender(w) }
            show("up"); r.done("up"); r.windowBound("up")
            val to = (win.first + win.size + ms.layout.rowsAbove + 2).mod(200)          // every row it shows is past the window, half of the moved one is not
            r.onLoop { model.cursor = to }
            show("b")
            r.until("b under its own records") { r.onLoop { r.shell.windowListBinding.let { it.staging != null && it.counted && it.staging?.window?.cursorOf(to) != null } } }
            r.done("b"); r.windowBound("b")
            assertTrue(staging(r) !== ms, "staged anew: ${r.notes("liststage").takeLast(5)}")
            lists.notch(r, CfwModes.EV_DOWNROLL, "on b")
        } finally { r.close() }
    }

    /** C4 K4d (note 6): a list refused in front after a wake leaves the views owed, so the others are staged behind Main. Red on `9b102406`:
     *  it stayed first there, and nothing else was staged until it was opened. */
    @Test
    fun aListRefusedInFrontAfterAWakeHoldsNoOtherBack_K4d(): Unit = virtualTest {
        val heavy = java.util.concurrent.atomic.AtomicBoolean()
        val a = TextWin("ta", 8)
        val h = AnyWin("hv") { tx -> WindowRowsTest.Heavy(150, tx) { heavy.get() }.view }        // more rows than the strip takes: refused whole
        val r = bare(listOf(a, h), plain = true)
        a.rows = WindowRowsTest.Rows(a.n, r.ct, true, "Oak"); h.with(r.ct)
        try {
            r.up(); openBound(r, "ta"); openBound(r, "hv")
            val clears = r.shell.stageClears
            r.shell.stop(); heavy.set(true); r.shell.start()
            r.until("a new session") { r.shell.stageClears > clears && r.t.state.value.effects }
            r.until("refused") { r.notes("liststage").any { "cannot be staged" in it } }
            r.done("refused")
            assertEquals(listOf("ta"), r.onLoop { r.shell.residentsOwedForTest() }, "ta alone is owed")
            toMain(r)
            r.until("ta staged behind Main", 30_000) { r.onLoop { r.shell.residentsOwedForTest().isEmpty() } }
            assertEquals(listOf("ta"), residents(r))
        } finally { r.close() }
    }
}
