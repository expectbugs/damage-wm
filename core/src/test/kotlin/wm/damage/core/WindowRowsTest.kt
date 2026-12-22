package wm.damage.core

import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.gfx.IconPaint
import wm.damage.core.gfx.Level
import wm.damage.core.local.BoundList
import wm.damage.core.motion.BoxFace
import wm.damage.core.motion.ListForm
import wm.damage.core.motion.Motion
import wm.damage.core.motion.RowRecords
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.motion.ScrollEffects
import wm.damage.core.shell.ActivationSource
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListModel
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.RowWindow
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.shell.ShellServices
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowListCheck
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg

/**
 * Build C4 stage K4b (`FIRMWARE.md` §8.9 "A window's list on text rows"; decisions D103 items 7 and 8, D106): every list other
 * than Main's on the glasses' text rows at ladder stage 6. Context for the reader: Adam's own glasses on his own firmware fork;
 * display-rendering work, nothing here contacts a device — the glasses are the firmware model.
 */
class WindowRowsTest {
    private val cache = CfwModes.CACHE2_MAX_RIDERS
    private val region = CfwModes.mainRegion(cache, bind = true)
    private val top = region.last + 1

    /** A list of the kinds of ink the windows' presenters draw (no real window: their rigs are `--snapshot`'s): a title in the
     *  row face, a detail at its right in the small one with digits, a polygon mark (Torrents' arrow, Feed's flag), a copied
     *  picture (Music's art), an icon's blit (Files' thumbnail), and in the band a title, a line whose glyph box passes the
     *  band's bottom (Games' second line) and the same marks. */
    class Rows(val n: Int, private val tx: TextRasterizer, /** K4c: one face and no marks — a small staging, so that several lists are resident. */ thin: Boolean = false,
               /** C4 K4F (b-3): a word each title begins with ([WORDS]: another of another length for each window of a rig, so that no row of one list draws as a row of another's). */ word: String = "",
               model: ListModel = ListModel()) {
        val titles = Array(n) { i -> (if (word.isEmpty()) "" else "$word ") + listOf("The Long Way Home", "Night Drive", "debian-13.iso", "Zebra and Fox", "q")[i % 5] + " $i" }
        val details = Array(n) { i -> "${i * 7 % 100}% ${i + 1}.2 MB/s" }
        /** A line the band form alone draws ("": none). */
        val lens = Array(n) { "" }
        /** The band form's last line, its glyph boxes cut by the band's bottom. */
        val cuts = Array(n) { if (thin) "" else "row $it of $n, its line past the band" }
        /** The marks drawn in each row: bit 0 a polygon, 1 a copied picture, 2 an icon. */
        val marks = IntArray(n) { if (thin) 0 else it % 8 }
        private val row = FontSpec(Face.SYSTEM, 18)
        private val small = if (thin) row else FontSpec(Face.SYSTEM, 14)
        private val head = if (thin) row else FontSpec(Face.SYSTEM, 22, bold = true)
        private fun art(w: Int, h: Int) = Gray8(w, h).also { for (y in 0 until h) for (x in 0 until w) it[x, y] = ((x * 5 + y * 3) % 15 + 1) * 17 }
        private fun mark(g: Gray8, i: Int, r: Rect) {
            if (marks[i] and 1 != 0) g.fillPolygon(intArrayOf(r.right - 20, r.right - 8, r.right - 14), intArrayOf(r.y + 8, r.y + 8, r.y + 16), Level.BODY)
            if (marks[i] and 2 != 0) g.blit(art(16, 16), Rect(0, 0, 16, 16), r.x + 2, r.y + 4)
            if (marks[i] and 4 != 0) IconPaint.blit(g, art(12, 14), r.right - 50, r.y + 5, Level.HEAD)
        }
        /** The rows it shows now (the same view, another count). */
        @Volatile var shown = n
        val view = WindowView.ListView(model, { shown },
            { g, i, r, dim ->
                tx.draw(g, r.x + 24, r.y + 2, titles[i], row, if (dim) Level.REST else Level.BODY)
                tx.draw(g, r.right - 60 - tx.measure(details[i], small), r.y + (if (small == row) 2 else 8), details[i], small, Level.DIM)
                mark(g, i, r)
            },
            { g, r, i ->
                tx.draw(g, r.x + 24, r.y + 4, titles[i], head, Level.HEAD)
                tx.draw(g, r.right - 60 - tx.measure(details[i], small), r.y + 6, details[i], small, Level.DIM)
                if (lens[i].isNotEmpty()) tx.draw(g, r.x + 300, r.y + 6, lens[i], small, Level.DIM)
                if (cuts[i].isNotEmpty()) tx.draw(g, r.x + 24, r.bottom - tx.metrics(small).let { it.ascent + it.descent } + 1, cuts[i], small, Level.BODY)
                mark(g, i, r)
            }, {})
    }

    /** C4 K4F (a-3): two lists of [n] rows under ONE `ListModel` at one level (Files' sibling folders of one size), row 1 alike,
     *  each with its title; and a third of another model a level above. [at] says which is shown ("a", "b", "up"); [flips]: each
     *  opening shows the other of the two (the walk's). */
    internal class SwapWindow(id: String, n: Int, tx: () -> TextRasterizer, private val flips: Boolean = false) : DamageWindow(id, "Swap $id", IconKind.FILES) {
        private val model = ListModel()
        val lists: Map<String, Rows> by lazy { mapOf("a" to Rows(n, tx(), thin = true, word = "Walnut", model = model), "b" to Rows(n, tx(), thin = true, word = "Blackthorn", model = model),
            "up" to Rows(n + 3, tx(), thin = true, word = "Up")).also { it.getValue("b").titles[1] = it.getValue("a").titles[1] } }
        @Volatile var at = "a"
        /** Its title where it is not the folder's (a notice of a few seconds, Music's track). */
        @Volatile var said: String? = null
        override fun title(): String = said ?: "Folder $at"
        override fun levelDepth(): Int = if (at == "up" || flips) 1 else 2
        override fun view(): WindowView = lists.getValue(at).view
        override fun onActivate(ctx: ShellServices, from: ActivationSource) { if (flips) at = if (at == "a") "b" else "a" }
        override fun summary() = Summary("swap")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    /** C4 K4F (b-5, a-5): a list whose [heavy] rows each draw one wide picture [TIMES] times — a few bytes a row (the picture lies in
     *  the block once), and §7.12's C of a pan that shows only such rows is past 80 % of the cap. */
    internal class Heavy(val n: Int, private val tx: TextRasterizer, private val heavy: (Int) -> Boolean) {
        private val wide = Gray8(440, 20).also { g -> for (x in intArrayOf(0, 439)) for (y in intArrayOf(0, 19)) g[x, y] = 255 }
        val view = WindowView.ListView(ListModel(), { n },
            { g, i, r, _ -> tx.draw(g, r.x + 24, r.y + 2, "row $i", FontSpec(Face.SYSTEM, 18), Level.BODY)
                repeat(if (heavy(i)) TIMES else 1) { IconPaint.blit(g, wide, r.x + 60, r.y + 2, Level.BODY) } },
            { g, r, i -> tx.draw(g, r.x + 24, r.y + 4, "row $i", FontSpec(Face.SYSTEM, 18), Level.HEAD)
                repeat(if (heavy(i)) TIMES else 1) { IconPaint.blit(g, wide, r.x + 60, r.y + 4, Level.BODY) } }, {})
        companion object { const val TIMES = 14 }
    }

    /** C4 K4F (D131): a list whose rows each draw a picture of their own (Files' thumbnails): about 1.8 KB a row, so that 60 rows do not fit
     *  beside Main and 48 do. */
    internal class Pictured(n: Int, private val tx: TextRasterizer) {
        private val pics = List(n) { i -> val rnd = java.util.Random(i + 7L); Gray8(64, 20).also { g -> for (y in 0 until 20) for (x in 0 until 64) g[x, y] = (1 + rnd.nextInt(15)) * 17 } }
        val view = WindowView.ListView(ListModel(), { n },
            { g, i, r, _ -> tx.draw(g, r.x + 90, r.y + 2, "Picture $i", FontSpec(Face.SYSTEM, 18), Level.BODY); g.blit(pics[i], Rect(0, 0, 64, 20), r.x + 10, r.y + 2) },
            { g, r, i -> tx.draw(g, r.x + 90, r.y + 4, "Picture $i", FontSpec(Face.SYSTEM, 18), Level.HEAD); g.blit(pics[i], Rect(0, 0, 64, 20), r.x + 10, r.y + 4) }, {})
    }

    private fun motion(e: ScrollEffect) = ListStaging.ScrollMotion.DEFAULT.copy(effect = e)

    /** C4 K4F item 4: a list so large that no offset names its last records is refused for its space, typed — the caller tries a window of fewer rows. */
    @Test
    fun aListPastTheCachesLastByteDoesNotFit_K4F() {
        val rig = ownRig(ClearSansText, 352, 64)
        val e = kotlin.test.assertFailsWith<ListStaging.DoesNotFit> { rig.rowsStaging(ScrollEffect.DEPTH, region.first, top) }
        assertTrue("passes the cache's last byte" in e.message!!, "${e.message}")
    }

    /** C4 K4F item 4 (D131): a window of 48 of a list of 60 rows — END is its own paint at every bound cursor, both ways, both lenses, as
     *  staged and after each of three moves in place. */
    @Test
    fun aWindowOf48Of60RowsEndsInItsOwnPaint_K4F() {
        lateinit var rows: Rows
        val rig = ownRig(ClearSansText, 352, 60, thin = true) { rows = it }
        val w = RowWindow.of(60, rig.layout, 3, 48)
        val ms = rig.rowsStaging(ScrollEffect.DEPTH, region.first, top, window = w)
        assertNotNull(ms.textRows, "${ms.rowsRefused}")
        assertEquals(Triple(48, w.count, 60), Triple(ms.rows, ms.count, ms.total))
        val glass = Glass(rig, ms)
        var n = glass.notches("as staged"); var cursor = 3
        for ((i, far) in listOf(w.count / 2 - 2, w.count / 2 - 2, -30).withIndex()) {
            cursor = Math.floorMod(cursor + far, 60)
            val to = assertNotNull(w.due(cursor), "due at $cursor")
            val r = moved(rig, ms, to)
            assertTrue(r is ListStaging.Restage.Changed, "the move to row $cursor: $r")
            glass.write(r); ms.apply(r); glass.listed(i + 2, w.cursorOf(cursor)!!)
            n += glass.notches("after the move to row $cursor")
        }
        println("K4F 48 of 60: $n notches on the model, ${w.count} rows bound, ${ms.bytes} B of ${rows.n} rows")
    }

    /** C4 K4F (b-5): a move whose rows fit their rooms but whose pans no longer pass §7.12's 80 % at a cursor of the moved window is
     *  refused whole: no record and no order of the staging changed. Red on the records not put back. */
    @Test
    fun aMoveRefusedByTheCheckOfEveryCursorChangesNothing_K4F() {
        val rig = WindowListCheck.WindowRig(ClearSansText, 352, WindowListCheck.Sample.APP3, cached = true, own = { tx -> Heavy(150, tx) { it == 0 || it in 45..115 }.view })
        val w = RowWindow.of(150, rig.layout, 3)
        val ms = rig.rowsStaging(ScrollEffect.DEPTH, region.first, top, window = w)
        val tr = assertNotNull(ms.textRows, "${ms.rowsRefused}")
        val before = tr.recs.toList(); val first = w.first
        val to = assertNotNull(w.due(80))
        val r = moved(rig, ms, to)
        assertTrue(r is ListStaging.Restage.Outgrown && "§7.12" in r.why, "refused by the check of every cursor: $r")
        assertEquals(first, w.first, "the window stands where it was")
        for (k in before.indices) assertTrue(before[k] === tr.recs[k], "record $k is the staging's own again")
    }

    /** [ms] written to the firmware model and its list SET once as glasses list 1; a re-stage's writes go on top, and nothing
     *  of the staging again: what a notch draws is the old cache, those writes and the OLD programs. */
    private inner class Glass(val rig: WindowListCheck.WindowRig, val ms: ListStaging) {
        val fails = ArrayList<String>()
        private val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = 0x1dff; it.clockIsOsTick = true }
        private val lens = MainLocalCheck.Lens(sim, ms.cacheSize)
        private var list = ms.boundList(1, list = WindowListCheck.LIST, entryIds = WindowListCheck.ENTRIES)
        private fun at(c: Int) = ms.window?.rowAt(c) ?: c
        /** The LIST of a window moved by a rebase: the same entries and programs, another mark. */
        fun listed(mark: Int, cursor: Int) {
            list = ms.boundList(mark, list = WindowListCheck.LIST, entryIds = WindowListCheck.ENTRIES)
            lens.send("the LIST again", list.listMessage(cursor), fails)
        }
        init {
            for (arm in Arm.entries) {
                sim.conformanceLease(arm, true, lens.now)
                sim.conformanceControl(arm, DamageMsg.OP_CACHE_SIZE, ms.cacheSize / 1024, lens.now)
                sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, MainLocalCheck.flags(true), lens.now)
            }
            for (b in ms.blobs) lens.write(b.off, b.bytes, b.name, fails)
            for (m in list.sets()) lens.send("a SET", m, fails)
            lens.send("the LIST", list.listMessage(0), fails)
        }
        fun write(r: ListStaging.Restage.Changed) { for (w in r.writes) lens.write(w.off, w.bytes, w.what, fails) }
        /** Every notch, both ways at every cursor: at HOLD both lenses hold the window's own paint at the new cursor in the pan's
         *  areas (the band with its rules), and so does belief's END. Returns the notches. */
        fun notches(what: String): Int {
            var n = 0
            for (c in 0 until ms.count) for (id in listOf(CfwModes.EV_UPROLL, CfwModes.EV_DOWNROLL)) {
                val e = list.entryFor(id)!!
                val f = list.predict(c, e) as? BoundList.Fire.Drew ?: continue
                lens.now += 1_000
                for (arm in Arm.entries) sim.conformanceLease(arm, true, lens.now)          // renewed: a long list's notches outlast it
                lens.keyframe(rig.truth(at(c), true), rig.truth(at(c), false))
                lens.send("DISCARD to cursor $c", CfwModes.motionDiscard(ListStaging.SLOT, 1, WindowListCheck.LIST, c), fails)
                val a = lens.fire(CfwModes.DEV_RING, e.eventId)
                assertTrue(a != null && a.outcome == DamageMsg.APPLIED_DREW && a.cursor == f.cursor && a.params.contentEquals(f.p!!), "$what: the notch $c→${f.cursor}: ${a?.describe()}")
                val t0 = lens.now
                for (k in 0..ms.programAt(a.prog!!).stepsWith(a.params!!)) lens.wake(t0 + k.toLong() * e.period)
                val pan = ms.pan(ListStaging.WHOLE, e.step)
                for (arm in Arm.entries) {
                    val left = arm == Arm.LEFT
                    assertEquals(0, MainLocalCheck.differ(lens.panel(arm), rig.truth(at(f.cursor), left), pan.areas(left)), "$what $c→${f.cursor}: px where $arm's last step is not the window's own paint")
                    val belief = rig.truth(at(c), left).copy().also { ms.paintEnd(pan, f.p!!, left, it) }
                    assertEquals(0, MainLocalCheck.differ(lens.panel(arm), belief, null), "$what $c→${f.cursor}: px where belief's END is not what $arm holds")
                }
                n++
            }
            assertTrue(fails.isEmpty(), "$what: $fails")
            return n
        }
    }

    /** A long list's gained rows painted and made into the writes of its move to [to]. */
    private fun moved(rig: WindowListCheck.WindowRig, ms: ListStaging, to: RowWindow): ListStaging.Restage {
        val slots = ms.window!!.gained(to)
        val p = ListStaging.Paint(rig.layout, to.view(rig.view, slots), rig.kit, bands = true, runs = rig.cachedText, rowsPaint = true)
        while (!p.done) p.step { _, b -> b() }
        return ms.rebase(to, slots, p, rig.cachedText)
    }

    /** K4c item 5 (§8.9 "A long list"): a list of 150 rows as a window of 64 — END is the window's own paint at every bound cursor,
     *  both ways, both lenses, as staged (its rows running over the list's end) and after each of three rebases in place, with
     *  the OLD programs; a gained row past its room, or of a face the block lacks, outgrows the staging and changes nothing. */
    @Test
    fun aLongListsWindowEndsInItsOwnPaintAcrossItsRebases_K4c() {
        var n = 0
        val table = ArrayList<String>()
        for (h in ShellSettings.HEIGHTS) for (e in if (h == 352) ScrollEffects.ROWS_EFFECTS else listOf(ScrollEffect.DEPTH, ScrollEffect.SCRAMBLE)) {
            val what = "h$h ${e.word}"
            lateinit var rows: Rows
            val rig = ownRig(ClearSansText, h, 150, thin = true) { rows = it }
            val w = RowWindow.of(150, rig.layout, 3)
            val ms = rig.rowsStaging(e, region.first, top, window = w)
            val tr = assertNotNull(ms.textRows, "$what: ${ms.rowsRefused}")
            assertTrue(ms.rows == 64 && ms.count == w.count && ms.total == 150 && !ms.ring && !tr.rows.ring, "$what: a plain table of 64")
            table += "$what: ${ms.bytes} B, the face block ${tr.faces!!.bytes.size} B, ${w.count} rows bound"
            val glass = Glass(rig, ms)
            n += glass.notches("$what, as staged at row 3")
            var cursor = 3
            for ((i, far) in listOf(w.count / 2 - 2, w.count / 2 - 2, -120).withIndex()) {      // near its end, again, and one that shares no row
                cursor = Math.floorMod(cursor + far, 150)
                val to = assertNotNull(w.due(cursor), "$what: due at $cursor")
                val r = moved(rig, ms, to)
                assertTrue(r is ListStaging.Restage.Changed && r.window === to, "$what: the move to row $cursor: $r")
                assertTrue(i == 2 || w.gained(to).size < 64, "$what: only the rows gained")
                glass.write(r); ms.apply(r); glass.listed(i + 2, w.cursorOf(cursor)!!)
                assertEquals(w.count / 2, w.cursorOf(cursor), "$what: in the middle")
                n += glass.notches("$what, after the move to row $cursor")
                table += "$what: the move to row $cursor: ${r.rowForms.size / 2} rows, ${r.bytes} B"
            }
            val back = assertNotNull(w.due(Math.floorMod(cursor + w.count / 2, 150)))
            rows.titles[back.rowOf(w.gained(back).last())] = "Группа крови на рукаве — Кино"
            val before = tr.rows.bytes.toList() to w.first
            assertTrue(moved(rig, ms, back) is ListStaging.Restage.Outgrown, "$what: a row past its room")
            assertEquals(before, tr.rows.bytes.toList() to w.first, "$what: nothing moved")
        }
        println("K4c long list ($n notches on the model)\n" + table.joinToString("\n"))
    }

    /** §7.12's C of every notch [ms]'s list fires, both ways. */
    private fun costs(ms: ListStaging): List<Long> = ms.boundList(1, list = WindowListCheck.LIST, entryIds = WindowListCheck.ENTRIES).let { list ->
        list.entries.filter { !it.isTap }.flatMap { e -> (0 until ms.rows).mapNotNull { c -> (list.predict(c, e) as? wm.damage.core.local.BoundList.Fire.Drew)?.let { f -> ms.programAt(f.prog4).cost(f.p!!) } } }
    }

    private fun ownRig(text: TextRasterizer, h: Int, n: Int, thin: Boolean = false, keep: (Rows) -> Unit = {}): WindowListCheck.WindowRig =
        WindowListCheck.WindowRig(text, h, WindowListCheck.Sample.APP3, cached = true, own = { tx -> Rows(n, tx, thin).also(keep).view })

    /** K4b item 2 (the pack's §13): END = the window's own paint at every cursor, both ways, both lenses, at the four heights, for
     *  every effect that plays on rows — Settings' lists and the windows' kinds of ink, in Main's real face (Global's preview
     *  faces in [CodeFace]: the real one draws one face only). The staging is its text rows and its programs, laid down to its
     *  top, with list 1's entries, no press and no item table. */
    @Test
    fun aWindowsListOnTextRowsEndsInItsOwnPaint_K4b() {
        var n = 0
        val table = ArrayList<String>()
        for (h in ShellSettings.HEIGHTS) {
            val rigs = listOf("categories" to WindowListCheck.WindowRig(ClearSansText, h, WindowListCheck.Sample.CATEGORIES, cached = true),
                "app3" to WindowListCheck.WindowRig(ClearSansText, h, WindowListCheck.Sample.APP3, cached = true),
                "global" to WindowListCheck.WindowRig(CodeFace(), h, WindowListCheck.Sample.GLOBAL, cached = true),
                "marks" to ownRig(ClearSansText, h, 12))
            for ((name, rig) in rigs) for (e in ScrollEffects.ROWS_EFFECTS) {
                val what = "h$h $name ${e.word}"
                val ms = rig.rowsStaging(e, region.first, top)
                val tr = assertNotNull(ms.textRows, "$what: on text rows (${ms.rowsRefused})")
                assertEquals(emptyList(), tr.asPixels, "$what: every row is text")
                assertEquals(ListForm.STRIP_WINDOWS to listOf("text rows", "programs"), ms.form to ms.blobs.map { it.name }, what)
                assertTrue(ms.end == top && ms.start >= region.first, "$what: ${ms.start}..${ms.end}, laid down to $top")
                assertEquals(e, ms.plays.effect, what)
                assertTrue(ms.ring == ListStaging.ringFits(ms.layout, ms.rows) && tr.rows.ring == ms.ring && tr.bands.ring == ms.ring, "$what: ring")
                val list = ms.boundList(1, list = WindowListCheck.LIST, entryIds = WindowListCheck.ENTRIES)
                assertTrue(list.items == null && list.items4 == CfwModes.ITEMS_NONE && list.entryFor(CfwModes.EV_TAP)!!.reportOnly, "$what: no item table, no press")
                assertTrue(ms.pans.all { p -> p.rules.all { it.kind == CfwModes.KIND_CURSOR || it.kind == CfwModes.KIND_ARG } }, "$what: rows named by the cursor")
                if (h == 288 || h == 480 || e == ScrollEffect.SCRAMBLE || e == ScrollEffect.DEPTH || e == ScrollEffect.MATRIX) n += Glass(rig, ms).notches(what)
                val cap = costs(ms).max() * 1000 / Motion.BUDGET_CAP
                if (e == ScrollEffect.DEPTH || e == ScrollEffect.MATRIX) table += "$what: ${ms.rows} rows, ${ms.bytes} B at ${ms.start}..${ms.end}, the face block ${tr.faces!!.bytes.size} B, a pan slot ${ms.progSlot} B, " +
                    "P ${ms.period} T ${ms.t}, a step's C at most ${cap / 10}.${cap % 10} % of the cap"
            }
        }
        println("K4b END ($n notches on the model)\n" + table.joinToString("\n"))
        assertTrue(n > 1_000, "$n notches")
    }

    /** K4b item 2: what plays for each effect asked; a re-make of the pans alone into each; the strip form, the reason kept,
     *  where the text rows do not fit, and below the gate. */
    @Test
    fun whatPlaysAndWhatGivesTextRowsUp_K4b() {
        val rig = ownRig(ClearSansText, 352, 12)
        val depth = rig.rowsStaging(ScrollEffect.DEPTH, region.first, top)
        for (e in ScrollEffect.entries) {
            val want = if (e in ScrollEffects.ROWS_EFFECTS) e else if (e == ScrollEffect.CRUSH) ScrollEffect.SLIDE else ScrollEffect.DEPTH
            val ms = rig.rowsStaging(e, region.first, top)
            assertNotNull(ms.textRows, "${e.word}: on text rows (${ms.rowsRefused})")
            assertEquals(want, ms.plays.effect, e.word)
            if (want != e) assertTrue(e.word in ms.plays.why!!, "${e.word}: ${ms.plays.why}")
            if (e != ScrollEffect.DEPTH) { val r = depth.remake(motion(e), MainLocalCheck.effectsAt(true))
                assertEquals(want, (r as? ListStaging.Remake.Owed)?.programs?.plays?.effect, "${e.word} re-made: ${(r as? ListStaging.Remake.NoRoom)?.why}") }
        }
        val few = WindowListCheck.WindowRig(ClearSansText, 352, WindowListCheck.Sample.APP3, cached = true)
        val need = few.rowsStaging(ScrollEffect.DEPTH, region.first, top).let { it.end - it.start }
        val exact = few.rowsStaging(ScrollEffect.DEPTH, top - need, top)
        assertTrue(exact.textRows != null && exact.start == top - need, "a space of exactly its bytes holds it")
        val short = few.rowsStaging(ScrollEffect.DEPTH, top - need + 4, top)
        assertTrue(short.textRows == null && short.strip.encoded.isNotEmpty() && "needs $need B" in short.rowsRefused!!, "4 B less: the strip form, the reason kept: ${short.rowsRefused}")
        assertEquals(few.staging(ScrollEffect.DEPTH, top - need + 4, top).blobs.map { it.off to it.bytes.toList() }, short.blobs.map { it.off to it.bytes.toList() }, "and it is today's, byte for byte")
        // a gate that refuses gives its reason
        val p = ListStaging.Paint(rig.layout, rig.view, rig.kit, bands = false).also { while (!it.done) it.step { _, b -> b() } }
        val off = ListStaging.assembleWindow(p, rig.listD, rig.bandD, cache, motion(ScrollEffect.DEPTH), MainLocalCheck.effectsAt(true), region.first, top, rowsOff = "the gate says no")
        assertEquals("the gate says no", off.rowsRefused)
    }

    /** K4b items 3 and 4: [change] of row 3 of the windows' kinds of rows, written in place — the record of each form that draws
     *  otherwise — after which every notch draws the window's new paint with the OLD programs. Returns the writes' names. */
    private fun inPlace(what: String, h: Int, e: ScrollEffect, change: (Rows) -> Unit): List<String> {
        lateinit var rows: Rows
        val rig = ownRig(ClearSansText, h, 12) { rows = it }
        val ms = rig.rowsStaging(e, region.first, top)
        val tr = assertNotNull(ms.textRows, "$what: on text rows (${ms.rowsRefused})")
        val glass = Glass(rig, ms)
        change(rows)
        rig.repainted()
        rig.view.model.cursor = 0
        val r = ms.restage(3, rig.view, rig.kit, { _, b -> b() }, runs = rig.cachedText)
        assertTrue(r is ListStaging.Restage.Changed, "$what: in place, not $r")
        for (w in r.writes) assertTrue(tr.recAt.indices.any { it % ms.rows == 3 && w.off >= tr.recAt[it] && w.off + w.bytes.size <= tr.recAt[it] + tr.recRoom[it] }, "$what: ${w.what} lies in row 3's own room")
        glass.write(r)
        ms.apply(r)
        glass.notches("$what, after the write")
        return r.writes.map { it.what }
    }

    /** Digits, the formats' punctuation and a new ASCII title need no PIECE; a curly quote and an accented letter are small ones
     *  in the record's own room. */
    @Test
    fun aWindowsChangedRowIsWrittenInPlace_K4b() {
        for (h in listOf(288, 480)) for (e in listOf(ScrollEffect.DEPTH, ScrollEffect.SCRAMBLE)) {
            fun pieces(ws: List<String>) = ws.count { "picture" in it }
            assertEquals(0, pieces(inPlace("h$h ${e.word} digits", h, e) { it.details[3] = "98% 0.7 kB/s" }), "a count, a share and a rate")
            assertEquals(0, pieces(inPlace("h$h ${e.word} title", h, e) { it.titles[3] = "Jazz & Quiet Wives, XV [K]" }), "an ASCII title with letters no row drew")
            assertTrue(pieces(inPlace("h$h ${e.word} curly", h, e) { it.titles[3] = "Don’t Look Back" }) > 0, "a curly quote is a PIECE")
            assertEquals(1, pieces(inPlace("h$h ${e.word} clock", h, e) { it.cuts[3] = "4:48 / 52:37, its line past the band"; it.details[3] = "98% 0.7 kB/s" }), "a line the band cuts (Music's clock): its picture once more")
            assertTrue(pieces(inPlace("h$h ${e.word} accent", h, e) { it.titles[3] = "Zebra and Café 3" }) > 0, "an accented letter the block lacks is a PIECE")
        }
    }

    /** Past the room: said by how much, the list named; and a band form is painted again only for a row whose row form changed
     *  or the row under the cursor. */
    @Test
    fun pastTheRoomIsSaidAndABandIsPaintedOnlyWhereAsked_K4b() {
        lateinit var rows: Rows
        val rig = ownRig(ClearSansText, 480, 12) { rows = it }
        val ms = rig.rowsStaging(ScrollEffect.DEPTH, region.first, top)
        assertNotNull(ms.textRows, "${ms.rowsRefused}")
        var lens = 0
        val v = rig.view
        val counted = WindowView.ListView(v.model, v.rowCount, v.paintRow, { g, r, i -> lens++; v.paintLens(g, r, i) }, {})
        v.model.cursor = 0
        assertTrue(ms.restage(5, counted, rig.kit, { _, b -> b() }, runs = rig.cachedText) is ListStaging.Restage.Same)
        assertEquals(0, lens, "an unchanged row off the cursor: no lens form is painted")
        assertTrue(ms.restage(0, counted, rig.kit, { _, b -> b() }, runs = rig.cachedText) is ListStaging.Restage.Same)
        assertEquals(1, lens, "the row under the cursor: its lens form is")
        rows.titles[5] = "changed"
        assertTrue(ms.restage(5, counted, rig.kit, { _, b -> b() }, runs = rig.cachedText) is ListStaging.Restage.Changed)
        assertEquals(2, lens, "a row whose row form changed: its lens form is")
        rows.titles[5] = "Группа крови на рукаве — Кино"
        val far = ms.restage(5, v, rig.kit, { _, b -> b() }, runs = rig.cachedText)
        assertTrue(far is ListStaging.Restage.Outgrown && Regex("""record passes its room of \d+ B by \d+ B""").containsMatchIn(far.why) && "the window's list is staged again whole" in far.why, "$far")
    }

    /** K4b item 3: the rule — a list's line faces hold every ASCII character, every other face of two rows or more the formats'
     *  characters beside the codes drawn, a face one row alone names only its own; and the room is the longest record's. */
    @Test
    fun theFaceBlockAndTheRoomsOfAWindowsList_K4b() {
        val rig = ownRig(ClearSansText, 352, 12)
        val tr = assertNotNull(rig.rowsStaging(ScrollEffect.DEPTH, region.first, top).textRows)
        fun has(f: FontSpec, s: String) = s.all { tr.faces!!.fonts.getValue(f).entries[it.code - 32] != 0 }
        val ascii = (33..126).map { it.toChar() }.joinToString("")
        assertTrue(has(FontSpec(Face.SYSTEM, 18), ascii) && has(FontSpec(Face.SYSTEM, 22, bold = true), ascii), "the row forms' and the band forms' line faces: every ASCII character")
        val small = FontSpec(Face.SYSTEM, 14)
        assertTrue(has(small, ListStaging.FORMAT_CHARS.filter { it.code < 127 }) && !has(small, "Q"), "the small face: the formats' characters, and no letter nothing draws")
        for (k in 0..1) { val sizes = (0 until 12).map { tr.recs[k * 12 + it].bytes.size }
            for (i in 0 until 12) { val base = maxOf(ListStaging.recordRoom(sizes.max()), sizes[i] + 160)
                if (k == 0) assertEquals(base, tr.recRoom[i], "the longest record's room, and 160 B past its own size")
                else assertTrue(tr.recRoom[12 + i] > base, "a band form's line the band cuts: its picture's bytes past that") } }
        // a face one row names (a font's preview) holds only what it draws
        val global = assertNotNull(WindowListCheck.WindowRig(CodeFace(), 352, WindowListCheck.Sample.GLOBAL, cached = true).rowsStaging(ScrollEffect.DEPTH, region.first, top).textRows)
        val previews = global.faces!!.fonts.filterKeys { it.raw }
        assertTrue(previews.isNotEmpty() && previews.values.all { f -> f.entries['9'.code - 32] == 0 || f.entries['Q'.code - 32] == 0 }, "Global's previews: ${previews.keys}")
    }

    /** D103 item 8 (the row `K4b-a-preview-face-whole`): a face one row alone names — a font's preview — holds only the codes
     *  it draws (and the noise set's, [ScrollEffects.NOISE_CODES], as every face), none of the formats' characters. Global's three preview rows at their defaults name one face (two rows or
     *  more: it holds them by the rule), so here row 3 of the tests' own list draws its own face, row and band form alike. */
    @Test
    fun aFaceOneRowAloneNamesHoldsOnlyItsOwnCodes_K4b() {
        val own = FontSpec(Face.SYSTEM, 18, raw = true)
        val rig = WindowListCheck.WindowRig(ClearSansText, 352, WindowListCheck.Sample.APP3, cached = true, own = { tx ->
            val v = Rows(12, tx).view
            WindowView.ListView(v.model, v.rowCount, { g, i, r, dim -> v.paintRow(g, i, r, dim); if (i == 3) tx.draw(g, r.x + 300, r.y + 2, "Aa", own, Level.BODY) },
                { g, r, i -> v.paintLens(g, r, i); if (i == 3) tx.draw(g, r.x + 300, r.y + 4, "Aa", own, Level.BODY) }, {})
        })
        val tr = assertNotNull(rig.rowsStaging(ScrollEffect.DEPTH, region.first, top).textRows)
        val f = assertNotNull(tr.faces!!.fonts[own], "the face row 3 alone draws: ${tr.faces!!.fonts.keys}")
        val held = (33..126).filter { f.entries[it - 32] != 0 }.map { it.toChar() }.joinToString("")
        val want = ("Aa".toSet() + ScrollEffects.NOISE_CODES.map { it.toChar() }).sorted().joinToString("")
        assertEquals(want, held, "a face one row alone names holds only what it draws and the noise set every face holds — none of the formats' characters")
    }

    /** K4b item 5: a polygon, an ellipse and a copied picture are in a row's paint as pictures of their ink, and a paint that is
     *  not recorded draws as before. */
    @Test
    fun polygonsEllipsesAndCopiesAreRecordedAsTheirInk_K4b() {
        val ct = wm.damage.core.comp.CachedText(BoxFace)
        fun paint(g: Gray8) {
            g.fillRect(0, 0, 60, 30, 0)
            g.fillPolygon(intArrayOf(5, 13, 9), intArrayOf(4, 4, 10), 136)
            g.blit(Gray8(8, 8).also { it.fillRect(2, 2, 4, 4, 204) }, Rect(0, 0, 8, 8), 20, 6)
            g.fillEllipse(34, 5, 9, 9, 170)
            g.outlineEllipse(48, 5, 9, 9, 255, 2)
            g.fillRect(0, 28, 60, 2, 51)
            g.blit(Gray8(8, 8).also { it.fillRect(0, 0, 8, 8, 85) }, Rect(0, 0, 8, 8), 56, 26)      // cut at the surface's corner
            g.blit(Gray8(8, 8).also { it.fillRect(2, 2, 4, 4, 204) }, Rect(0, 0, 8, 8), 30, 22)     // its empty rows over the rule
        }
        val plain = Gray8(60, 30).also { paint(it) }
        val g = Gray8(60, 30)
        val drawn = ArrayList<wm.damage.core.comp.PaintDraw>()
        ct.survey(g, true, { paint(g) }, null, drawn)
        assertTrue(g.pix.contentEquals(plain.pix), "recorded or not, the paint is the same")
        val icons = drawn.filterIsInstance<wm.damage.core.comp.IconDraw>()
        assertEquals(listOf(Triple(22, 8, 4 to 4), Triple(56, 26, 4 to 4)), listOf(icons[1], icons[4]).map { Triple(it.x, it.y, it.w to it.h) }, "a copy is cut to its ink and to the surface")
        val row = RowRecords.describe("the test", 0, g, drawn, emptyMap()) { _ -> { _, _ -> 0 } }
        assertEquals(listOf(6, 3), listOf(row.items.count { it is RowRecords.Piece }, row.items.count { it is RowRecords.Fill }),
            "six pictures, the rule, and what the last copy's empty rows cleared of it as two fills — no row as pixels: ${row.items}")
        assertEquals(null, g.paintLog, "the log is off after the survey")
    }

    /** Below stage 6 nothing the product sends for a window's list changed: the strip form's cache writes, SETs and LIST at the
     *  four heights, for Settings' lists and every effect, against the digests taken on `080983e2` with this test (at ladder
     *  stage 4 a window's list is not staged: refused, as there). */
    @Test
    fun belowStageSixAWindowsBytesAreAsTheyWere_K4b() {
        val got = LinkedHashMap<String, Long>()
        for (h in ShellSettings.HEIGHTS) for (s in WindowListCheck.Sample.entries) {
            val crc = CRC32()
            val rig = WindowListCheck.WindowRig(CodeFace(), h, s)
            for (e in ScrollEffect.entries) {
                val ms = rig.staging(e, region.first, top)
                val list = ms.boundList(1, list = WindowListCheck.LIST, entryIds = WindowListCheck.ENTRIES)
                for (b in ms.blobs) { crc.update("${e.id} ${b.name} ${b.off}".toByteArray()); crc.update(b.bytes) }
                for (m in list.sets()) crc.update(m)
                crc.update(list.listMessage(0)); crc.update(ms.periodInForce); crc.update(ms.t)
            }
            try { ListStaging.buildWindow(rig.layout, rig.view, rig.kit, rig.listD, rig.bandD, cache, motion(ScrollEffect.DEPTH), null); crc.update(1) } catch (x: LintError) { crc.update("stage 4: refused".toByteArray()) }
            got["h$h-${s.id}"] = crc.value
        }
        println("K4b digests: " + got.entries.joinToString(", ") { "\"${it.key}\" to 0x${it.value.toString(16)}L" })
        assertEquals(DIGESTS, got)
    }

    internal companion object {
        /** C4 K4F (b-3): the words of a rig's windows, each of another length. */
        val WORDS = listOf("Oak", "Maple", "Juniper", "Cottonwood")
        /** Printed by the test above on `080983e2` (2026-12-02).
         *  MKF (2026-12-07 20:42): the four `categories` values taken by this collection on `89b3444c` (main's line, no K stage; A1's six tier rows make the root's `Animations` count 43, not 37), where all twelve equal the merged tree's (`private/build087/C4-MKF-built.md`).
         *  POP P7wF (2026-12-11): the four `global` and the four `categories` values printed by this test on `37782d78` — POP P7w's
         *  Global `Popover width` row makes Global's page one row longer (21) and its count in the categories' list "21"; with that row
         *  and the `Claude` category's taken out, all twelve equal the values before it (`private/build087/POP-P7wF-built.md`).
         *  The Trails row (`FIRMWARE.md` §14.9) in the Scroll tier's sub menu makes the `Animations` count one more: the four
         *  `categories` values printed by this test with it; the eight others equal the values before it.
         *  Values that did not fit their cell on Global's page have shorter words (`DESIGN.md`): the four `global` values printed by
         *  this test with them; the eight others equal the values before it. */
        val DIGESTS: Map<String, Long> = linkedMapOf(
            "h288-categories" to 0x53479657L, "h288-global" to 0xb4a9036L, "h288-app3" to 0xa8adf4c0L, "h352-categories" to 0x1f2a4452L,
            "h352-global" to 0x906e196eL, "h352-app3" to 0x57bbe51L, "h416-categories" to 0xf8562ba8L, "h416-global" to 0x3967f1edL,
            "h416-app3" to 0xbd1ecf84L, "h480-categories" to 0x3e735706L, "h480-global" to 0x912e5be5L, "h480-app3" to 0x6e7a69cfL)
    }
}
