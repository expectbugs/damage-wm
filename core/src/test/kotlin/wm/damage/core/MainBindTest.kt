package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import wm.damage.core.gfx.Rle
import wm.damage.core.motion.BoxFace
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListBinding
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.ShellSettings
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.ListStageKey
import wm.damage.core.shell.StageKey
import wm.damage.core.shell.StageRing
import wm.damage.core.shell.StagedRecord
import wm.damage.core.shell.Staging
import wm.damage.core.transport.LinkState
import wm.damage.core.transport.atlasCapacity

/**
 * Build C2, stage DM2 (`C2-DM2-brief.md`; spec §3 DM, §6.4; decisions B.4, V): Main's bound list. Context for the
 * reader: Adam's own glasses on his own firmware fork; nothing here contacts a device — the glasses are the firmware
 * model ([wm.damage.core.sim.GlassFirmwareSim]) driven message by message ([MainLocalCheck], the core of `desktop
 * --local-check`).
 *
 * The text is [BoxFace] (half-level edges: raw values that are not a level's, so a belief painted from the records'
 * levels instead of the pictures' raw pixels would differ from the truth byte for byte).
 */
class MainBindTest {

    /**
     * The pins of the package, at Main's four heights and on both caches (160 KiB: the shared reserve; 256: Main's own
     * region, where the band forms' off4 pass 32767 and the lens carries them as negative P): for every cursor and both
     * directions [wm.damage.core.local.BoundList.predict] equals what the simulator's fire reports in fields 5, 8,
     * 10–14; the last step is Main's own paint at the moved cursor in the program's areas; COMMIT's END in the shadow is
     * what belief takes; the press's END is the band row at the cursor drawn one notch forward; the report-only entry
     * draws nothing; and keeping rows current (decisions X): a band form moved to a free slot — a notch before the switch
     * named and committed after it, one after it on the new slot; a row form written with the entries cleared; a row
     * stale by several changes committed from the staged copies, then repainted.
     */
    @Test
    fun theLocalCheckHoldsAtEveryHeightOnBothCaches_DM2() {
        val r = MainLocalCheck.run(BoxFace, frames = false)
        for (line in r.table) println("DM2-staging $line")
        for (c in r.cases) for (l in c.lines.take(2)) println("DM2-case ${c.name}: $l")
        assertTrue(r.failures.isEmpty(), "failures:\n" + r.failures.take(40).joinToString("\n"))
        // decisions AZ.4: and the wrap both ways where Main wraps (288 and 352 with the sample's eight rows), on both caches;
        // K1-1: every other Scroll effect's pans both ways (and its wraps), and the pans re-made alone, at each height and cache
        // C3 DM-0: every one of them again at stage 5 on a bit-11 build — at 288 and 352 (Main wraps) the ring form, whose wrap
        // fires through the hook (`ring-wrap-`), per effect. C3 DM-1: six effects (Flip and Crush: their fallbacks at stage 4,
        // their version-2 pans at stage 5), and the switch between the pitch forms at stage 5 (`-pitchswitch`)
        // C3 DW-1a: and the wheel's block beside Main's staging at stage 5 on 256 KiB, one case a height
        // C3 DM-2a: seven effects (Matrix: Depth's staging at stage 4, its rain records and version-2 pans at stage 5).
        // C3 DM-2b: eight (Scramble as Matrix, on Main drawn through its atlas)
        // C4 K3F: and at stage 6 on 256 KiB, Main on text rows: the six effects that play on them (Matrix: K4d; Depth with the press, the
        // taps, two changed rows in place and a stale one), the re-make, the ring wraps, the wheel's block beside it
        assertEquals(2 * (4 * 2 * (7 + 7 * 2 + 1)) + 2 * 2 * 2 * 8 + 2 * 2 * 2 * 8 + 4 * 2 + 4 + 4 * (7 + 5 * 2 + 1) + 2 * 6 * 2 + 4, r.cases.size, "every height and cache ran its cases at stage 4 and 5, the heights theirs at stage 6, and the wrapping heights their wraps per effect")
        assertEquals(8, r.cases.count { it.name.startsWith("wheel-block-h") && it.failures.isEmpty() }, "the wheel's block placed at every height, at stage 5 and beside the text rows")
        assertEquals(8, r.cases.count { "-s6-" in it.name && (it.name.endsWith("-detail") || it.name.endsWith("-line")) && it.lines.isNotEmpty() }, "a row changed in place at every height on text rows")
        assertEquals(24, r.cases.count { "-s6-" in it.name && "-ring-wrap-" in it.name }, "the ring wraps on text rows")
        assertEquals(64, r.cases.count { it.name.contains("-wrap-") && !it.name.contains("-s5-") && !it.name.contains("-s6-") }, "the stage-4 wrap cases: ${r.cases.filter { it.name.contains("-wrap-") }.map { it.name }}")
        assertEquals(64, r.cases.count { it.name.contains("-s5-") && it.name.contains("-ring-wrap-") }, "the ring wraps, both ways, every effect, at 288 and 352 on both caches")
        assertEquals(8, r.cases.count { it.name.endsWith("-pitchswitch") && it.lines.size == 2 }, "the pitch switch both ways at every height and cache at stage 5")
        assertEquals(0, r.cases.count { it.name.contains("-s5-") && it.name.contains("-wrap-") && !it.name.contains("-ring-") }, "no phone-played wrap case on a ring staging")
        assertEquals(20, r.cases.count { it.name.endsWith("-reprogram") && it.lines.isNotEmpty() && it.lines.none { l -> l.startsWith("no spare") } }, "the re-make ran at every height and cache, at the three stages")
    }

    /** C4 K3G: the check's own condition, in the face Main is drawn in ([ClearSansText]: the box face's rows weigh less, and the
     *  fast set was green where the desktop's check stopped) — every staging the check makes fits its region at 256 KiB, his
     *  session's size, on text rows at stage 6; at 160 KiB the one the shared reserve cannot hold, whatever is given up, is the
     *  ring form at 352 (stage 5; the windows' real words). A staging that grows past a region anywhere else is seen here. */
    @Test
    fun mainsStagingFitsItsRegionWhereverTheCheckStagesIt_K3G() {
        val unfit = ArrayList<String>()
        var free256 = Int.MAX_VALUE
        for (a in MainLocalCheck.walk()) try {
            val ms = a.staging(a.rig(ClearSansText))
            if (a.kib == 256) free256 = minOf(free256, ms.freeSpan)
            if (a.stage == 6) assertNotNull(ms.textRows, "${a.tag}: on text rows (${ms.rowsRefused})")
        } catch (e: ListStaging.DoesNotFit) { unfit += a.tag; println("K3G ${a.tag}: ${e.message}") }
        println("K3G: ${MainLocalCheck.walk().size} stagings; at 256 KiB the least free span is $free256 B")
        assertEquals(MainLocalCheck.walk(listOf(352), listOf(160)).filter { it.stage == 5 }.map { it.tag }, unfit, "the stagings that do not fit")
    }

    /** C4 K3G: where the shared reserve cannot hold Main the check says so, as the shell does, and goes on (K3F's gate: it
     *  ended at its first such configuration and said nothing of the others) — each staging of 352 at 160 KiB has its line,
     *  stage 4's notches ran. At 256 KiB the refusal still ends the check: a face whose every row is past the region. */
    @Test
    fun theCheckSaysWhatTheShellLeavesUnboundAndGoesOn_K3G() {
        val r = MainLocalCheck.run(ClearSansText, heights = listOf(352), cachesKib = listOf(160), frames = false, effects = listOf(ScrollEffect.DEPTH))
        assertTrue(r.failures.isEmpty(), "failures:\n" + r.failures.take(20).joinToString("\n"))
        assertEquals(1, r.table.count { it.startsWith("h352-160k-s5: ") && "NOT STAGED" in it && "past its region's end 163840" in it }, "said in the table: ${r.table}")
        assertEquals(listOf("h352-160k-s5-unstaged", "h352-160k-s5-reprogram", "h352-160k-s5-pitchswitch"),
            r.cases.filter { c -> c.lines.any { "NOT STAGED" in it } }.map { it.name }, "each of its cases says so")
        assertTrue(r.cases.any { it.name == "h352-160k-down" && it.lines.isNotEmpty() }, "stage 4's notches ran: ${r.cases.map { it.name }}")
        val solid = object : wm.damage.core.text.TextRasterizer by BoxFace {
            override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: wm.damage.core.text.FontSpec, level: Int) {
                for (yy in 0 until metrics(font).ascent) for (xx in 0 until measure(text, font) step 2) surface[x + xx, y + yy] = level
            }
        }
        // (`effectStrips`, `--motion-check`'s: 256 KiB alone, the same staging and answer without the wheel's and the worst case's)
        assertFailsWith<ListStaging.DoesNotFit>("at 256 KiB a staging that does not fit ends the check") { MainLocalCheck.effectStrips(solid, heights = listOf(352)) }
    }

    /** K1-2 stage 2 (the K1-2 spec §7's stage-2 row): a window's list in the window form through the hook — Settings'
     *  categories, Global and a three-row category at the four heights, every effect of the form at every cursor both
     *  ways, and the report-only tap — all hold; ring exactly where the list's paint wraps (the categories' ten rows at 288,
     *  352 and 416, Global everywhere), plain elsewhere; the space between Main's end and the wheel's block holds each.
     *  C4 K4b: the check runs the same lists on text rows at ladder stage 6 beside them (Scramble a fifth effect there), so the
     *  matrix here holds two parts, each counted by itself. */
    @Test
    fun theWindowListFormHoldsThroughTheHookAtEveryHeight_K12S2() {
        val r = wm.damage.core.shell.WindowListCheck.run(BoxFace, frames = false)
        for (line in r.table) println("K12S2-staging $line")
        assertTrue(r.failures.isEmpty(), "failures:\n" + r.failures.take(40).joinToString("\n"))
        val (rows6, strip) = r.cases.partition { "-s6-" in it.name }
        assertEquals(4 * 3 * (4 * 2 + 1), strip.size, "four heights × three lists × (four effects both ways + the tap): ${strip.map { it.name }}")
        assertEquals(4 * 3 * (6 * 2 + 1), rows6.size, "stage 6: four heights × three lists × (six effects both ways + the tap): ${rows6.map { it.name }}")
        assertEquals(listOf(4 * 3 * 4, 4 * 3 * 6), r.table.partition { "on text rows" !in it }.let { (a, b) -> listOf(a.size, b.size) }, "a staging line a list, height and effect, in each form")
        assertTrue(r.cases.filter { !it.name.endsWith("-tap") && !it.name.contains("-app3-") }.all { it.lines.isNotEmpty() }, "every ring and long list drew notches")
        assertEquals(listOf(true, true, true, false), listOf(288, 352, 416, 480).map { h -> r.table.first { it.startsWith("h$h categories") }.contains("ring") },
            "the categories ring at 288, 352 and 416, not at 480")
        assertTrue(r.table.filter { " global " in it }.all { "ring" in it } && r.table.filter { " app3 " in it }.all { "plain" in it }, "Global rings, the three-row category does not")
        // K1-2 stage 4c (decisions DA (c) 2, pin 10's cells): every plain list's two ends, every effect, pixels counted — the
        // three-row category at the four heights and the categories at 480: five lists × four effects (six on text rows) ×
        // (down from the last row, up from the first)
        fun edges(cases: List<MainLocalCheck.Case>) = cases.flatMap { c -> c.lines.filter { "the staged edge" in it }.map { "${c.name}: $it" } }
        assertEquals(5 * 4 * 2, edges(strip).size, "the plain lists' ends: ${edges(strip)}")
        assertEquals(5 * 6 * 2, edges(rows6).size, "the plain lists' ends on text rows: ${edges(rows6)}")
    }

    /** Decisions AF.4 (review V1Db §4, its probe turned into the pin): a report adopted before a band switch's
     *  acknowledgement names the retired slot; while a burst is open the slot is NOT released by the ack, so the COMMIT
     *  planned after it still paints END from it; with no burst open it is released. */
    @Test
    fun aBandSlotIsReleasedOnlyWithNoBurstOpen_AF4() {
        val rows = MainLocalCheck.sampleRows()
        val rig = MainLocalCheck.MainRig(BoxFace, 352, rows)
        val ms = rig.staging(CfwModes.CACHE2_MAX, CfwModes.mainRegion(CfwModes.CACHE2_MAX, true))
        val b = wm.damage.core.shell.ListBinding()
        val keys = { List(ms.rows) { rig.surface.rowKey(it) } }
        b.begin(ms, emptyList(), keys(), 0L)
        val first = b.list!!
        val tor = rows.indexOfFirst { it.id == "torrents" }
        val down = first.entries.first { it.eventId == CfwModes.EV_UPROLL }
        val pOld = (first.predict(tor - 1, down) as wm.damage.core.local.BoundList.Fire.Drew).p!!
        rows[tor].s = rows[tor].s.copy(detail = "iso 9%")
        b.keysChanged(keys())
        val r = ms.restage(tor, rig.view, rig.kit, { _, f -> f() }) as ListStaging.Restage.Changed
        b.changed(tor); b.submitted(r, StagedRecord(ListStageKey(ms, 1000 + tor, "re-stage"), Gray8(1, 1), ByteArray(4)), 1L)
        val second = b.list!!
        assertTrue(second.names(tor, down, down.prog4, pOld), "adopted before the acknowledgement")
        b.releaseIfDue(b.patches.single(), acked = true, burstOpen = true)
        second.paintEnd!!(true, down.prog4, pOld, Gray8(640, 480))      // the COMMIT planned in the burst: still paintable
        assertTrue(second.previous != null, "kept while the burst is open")
        b.releaseIfDue(b.patches.single(), acked = true, burstOpen = false)
        assertNull(second.previous, "released once no burst is open")
    }

    /** K1-2 stage 1 (decisions BC O1): at 256 KiB, in Main's own region, ONE strip at every height and stage — a row form's
     *  change is written into that strip's own segments (the list withdrawn by the shell, as at 160 KiB), the list made
     *  after it names the same pans, and no record of the staging is a second strip. */
    @Test
    fun oneStripAt256KiBAtEveryHeightAndAChangedRowIsWrittenInPlace_O1() {
        val cache = 256 * 1024
        for (h in ShellSettings.HEIGHTS) for (stage5 in listOf(false, true)) {
            val rows = MainLocalCheck.sampleRows()
            val rig = MainLocalCheck.MainRig(BoxFace, h, rows)
            val ms = rig.staging(cache, CfwModes.mainRegion(cache, true), stage5 = stage5)
            val what = "h$h stage ${if (stage5) 5 else 4}"
            assertEquals(1, ms.blobs.count { it.name.startsWith("strip") }, "$what: one strip record: ${ms.blobs.map { it.name }}")
            assertTrue(ms.pans.none { it.strip == 1 }, "$what: no pan draws a second strip")
            val b = wm.damage.core.shell.ListBinding()
            val keys = { List(ms.rows) { rig.surface.rowKey(it) } }
            b.begin(ms, emptyList(), keys(), 0L)
            val progs0 = b.list!!.entries.map { it.prog4 }
            val mus = rows.indexOfFirst { it.id == "music" }
            rows[mus].s = rows[mus].s.copy(line = "Night Drive - Low Tides")
            rig.repainted()
            val r = ms.restage(mus, rig.view, rig.kit, { _, f -> f() }) as ListStaging.Restage.Changed
            assertTrue(r.strip.isNotEmpty() && r.strip.all { it.off >= ms.strip.off && it.off + it.bytes.size <= ms.strip.off + ms.strip.slot },
                "$what: the row form's writes inside the one strip's slot ${ms.strip.off}..${ms.strip.off + ms.strip.slot}: ${r.strip.map { "${it.what} @${it.off} ${it.bytes.size} B" }}")
            b.changed(mus); b.submitted(r, StagedRecord(ListStageKey(ms, 1000 + mus, "re-stage"), Gray8(1, 1), ByteArray(4)), 1L)
            assertEquals(progs0, b.list!!.entries.map { it.prog4 }, "$what: the list after the write names the same pans")
        }
    }

    /** One list's owed rows, as the shell books them: [stage5] the staging's form; row [first] written at 10 s. */
    private class Owed(stage5: Boolean) {
        val rows = MainLocalCheck.sampleRows()
        val rig = MainLocalCheck.MainRig(BoxFace, 352, rows)
        val ms = rig.staging(CfwModes.CACHE2_MAX, CfwModes.mainRegion(CfwModes.CACHE2_MAX, true), stage5 = stage5)
        val b = wm.damage.core.shell.ListBinding()
        val tor = rows.indexOfFirst { it.id == "torrents" }
        val mus = rows.indexOfFirst { it.id == "music" }
        init {
            b.begin(ms, emptyList(), List(ms.rows) { rig.surface.rowKey(it) }, 0L)
            change(tor, "iso 9%", 2_000L); change(mus, "Low Tide · q 6/12", 1_000L)                 // Music owed longer
        }
        fun change(row: Int, detail: String, atMs: Long) { rows[row].s = rows[row].s.copy(detail = detail); b.changed(row, atMs) }
        /** [row] written and acknowledged at [atMs]; [counted]: its count has come too. */
        fun written(row: Int, atMs: Long, counted: Boolean) {
            val r = ms.restage(row, rig.view, rig.kit, { _, f -> f() }) as ListStaging.Restage.Changed
            b.submitted(r, StagedRecord(ListStageKey(ms, 1000 + row, "re-stage"), Gray8(1, 1), ByteArray(4)), atMs)
            assertNull(b.nextOwed(atMs + 60_000), "nothing beside a write on its way")
            assertNull(b.dueInMs(atMs + 60_000), "and no wake asked for: its acknowledgement pumps")
            val p = b.patches.single { it.row == row }
            b.releaseIfDue(p, acked = true, burstOpen = false)
            if (counted) b.patchCounted(p)
        }
    }

    /** `FIRMWARE.md` §6.7 P9: each row at its own pace, the row owed longest first — a row not written before waits for no other's
     *  write, and one written is due a pace after its own; a row whose last write is not yet counted waits for that count. */
    @Test
    fun eachRowIsWrittenAtItsOwnPaceTheStalestFirst() {
        val o = Owed(stage5 = true); val b = o.b
        assertEquals(o.mus, b.nextOwed(10_000L), "the stalest first")
        o.written(o.mus, 10_000L, counted = false)
        assertEquals(o.tor, b.nextOwed(10_001L), "the other row at once: its own last write is long ago")
        assertEquals(0L, b.dueInMs(10_001L))
        o.written(o.tor, 10_100L, counted = true)
        o.change(o.mus, "Low Tide · q 7/12", 10_200L); o.change(o.tor, "iso 10%", 10_300L)
        assertNull(b.nextOwed(14_999L), "a row written waits for its own pace")
        assertNull(b.nextOwed(15_000L), "and for its last write's count")
        assertEquals(100L, b.dueInMs(15_000L), "the next is Torrents', a pace after its own write")
        assertEquals(o.tor, b.nextOwed(15_100L))
        b.patchCounted(b.patches.single { it.row == o.mus })
        assertEquals(o.mus, b.nextOwed(15_100L), "counted: Music, owed longer")
    }

    /** The rows a return holds: each owed at once and written before any other row is painted again, also while the pans are re-made;
     *  the books are ready when the last has gone. */
    @Test
    fun aHeldRowGoesBeforeEveryRepaintAndBesideAReMake() {
        val o = Owed(stage5 = true); val b = o.b
        b.same(o.mus); b.same(o.tor); b.recheckAll()
        b.hold(listOf(o.tor, o.mus), 20_000L)
        assertNull(b.nextDirty(), "no repaint before them")
        b.reprogramBegun(wm.damage.core.shell.ListBinding.Reprogram(StagedRecord(ListStageKey(o.ms, 2000, "pans"), Gray8(1, 1), ByteArray(4)), (o.ms.remake(ListStaging.ScrollMotion(600, 0), null) as ListStaging.Remake.Owed).programs))
        assertTrue(b.nextOwed(20_000L) in listOf(o.tor, o.mus), "written beside the re-make")
        o.written(o.tor, 20_000L, counted = true)
        assertEquals(1 to o.mus, b.heldRows to b.nextOwed(20_100L))
        assertNull(b.nextDirty())
        b.same(o.mus)
        assertEquals(0, b.heldRows); assertTrue(b.nextDirty() != null, "then the rest")
        b.changed(o.mus, 20_200L)
        assertNull(b.nextOwed(40_000L), "a row not held waits for the re-make")
    }

    /** A held row waits for no pace — its list is off offer already — and for its last write's count as every row does. */
    @Test
    fun aHeldRowIsDueAtOnceOnceItsLastWriteIsCounted() {
        val o = Owed(stage5 = true); val b = o.b
        o.written(o.tor, 10_000L, counted = true); o.written(o.mus, 10_000L, counted = true)
        o.change(o.tor, "iso 100%", 10_100L); o.change(o.mus, "Low Tide · q 10/12", 10_200L)
        assertNull(b.nextOwed(10_300L), "not held: a pace after their own writes")
        assertEquals(4_700L, b.dueInMs(10_300L))
        b.hold(listOf(o.mus), 10_300L)
        assertEquals(o.mus, b.nextOwed(10_300L), "held: at once, the other still waits")
        assertEquals(0L, b.dueInMs(10_300L))
        o.written(o.mus, 10_400L, counted = false)
        o.change(o.mus, "Low Tide", 10_500L); b.hold(listOf(o.mus), 10_500L)
        assertNull(b.nextOwed(10_600L), "its last write is not counted yet")
        assertEquals(4_400L, b.dueInMs(10_600L), "the count's own pump asks for it; the next wake is Torrents'")
        b.patchCounted(b.patches.single { it.row == o.mus })
        assertEquals(o.mus, b.nextOwed(10_600L))
    }

    /** Below ladder stage 5 Main's list goes as it did: a row waits for the pace after the last write of any row. */
    @Test
    fun belowStage5ARowWaitsForThePaceAfterTheLastWriteOfAny() {
        val o = Owed(stage5 = false); val b = o.b
        assertEquals(o.mus, b.nextOwed(10_000L), "the stalest first")
        o.written(o.mus, 10_000L, counted = true)
        assertNull(b.nextOwed(14_999L), "the other row waits for the pace in all, not its own")
        assertEquals(1L, b.dueInMs(14_999L))
        assertEquals(o.tor, b.nextOwed(15_000L), "then the next")
    }

    /** A strip row's segment decodes to exactly its levels at every length from its natural one to well past the slack,
     *  and a length below the natural one is refused (the re-stage then asks for a full staging). */
    @Test
    fun aSegmentPaddedToItsSlotDecodesToItsLevels_DM2() {
        val rnd = java.util.Random(0xD2)
        for (trial in 0 until 40) {
            val w = 596; val h = 32
            val lv = ByteArray(w * h) { 0 }
            // runs of every class: single pixels, 16..255, 256 and more, a whole black row
            var i = rnd.nextInt(700)
            while (i < lv.size) { val n = 1 + rnd.nextInt(if (trial % 3 == 0) 20 else 400); val c = rnd.nextInt(16); for (k in i until minOf(lv.size, i + n)) lv[k] = c.toByte(); i += n + rnd.nextInt(300) }
            val natural = ListStaging.rleSize(lv, 0, lv.size)
            assertNull(ListStaging.rlePadded(lv, 0, lv.size, natural - 1), "trial $trial: one byte short of the natural $natural is refused")
            for (size in listOf(natural, natural + 1, natural + 3, ListStaging.slack(natural), natural * 3)) {
                val seg = ListStaging.rlePadded(lv, 0, lv.size, size) ?: throw AssertionError("trial $trial: no stream of $size B (natural $natural)")
                assertEquals(size, seg.size)
                assertTrue(Rle.decodeLevels(seg, lv.size).contentEquals(lv), "trial $trial at $size B: decodes to its levels")
            }
        }
    }

    /** The fixed rule (decisions V, AU.3, AW.4; a staging with no motion): the fit 15.66 + 0.156 ms per 1,000 px, P0
     *  the smallest period that holds it, T nearest 200 ms at P0, the period P0 with 10 % on it — P 46 (44.9 ms) T 5 at
     *  352, above the first trial's slowest step (41.4 ms). */
    @Test
    fun thePeriodAndStepsFollowTheMeasuredFitAtEachHeight_AU3() {
        val want = mapOf(288 to (39 to 6), 352 to (46 to 5), 416 to (52 to 4), 480 to (59 to 4))
        for (h in listOf(288, 352, 416, 480)) {
            val rig = MainLocalCheck.MainRig(BoxFace, h, MainLocalCheck.sampleRows())
            val ms = rig.staging(CfwModes.CACHE2_MAX, CfwModes.mainRegion(CfwModes.CACHE2_MAX, true), motion = null)
            val pan = ms.pan(ListStaging.WHOLE, 1)
            val stepMs = ListStaging.STEP_MS_BASE + ListStaging.STEP_MS_PER_KPX * pan.areaPx / 1000.0
            assertEquals(rig.layout.rowsAbove to rig.layout.rowsBelow, pan.kA to pan.kB, "$h: the whole list moves")
            val p0 = kotlin.math.ceil(stepMs * 1024.0 / 1000.0).toInt()
            assertTrue(ms.period >= p0 * ListStaging.PERIOD_MARGIN && ms.period - 1 < p0 * ListStaging.PERIOD_MARGIN, "$h: the period P0 with the margin, rounded up")
            assertTrue(kotlin.math.abs(ms.t * p0 * 1000.0 / 1024 - 200) <= p0 * 1000.0 / 1024 / 2 + 0.01, "$h: T nearest 200 ms at P0")
            assertEquals(want[h], ms.period to ms.t, "$h: (P, T)")
            assertEquals(ms.t, ms.pans.first().program.T, "$h: every pan has the staging's T")
            assertEquals(ListStaging.PRESS_T, ms.press.program.T, "$h: the press keeps T = 3")
        }
    }

    /** Build ANIM (decisions AV, AW.1): the motion in force from the `Animations` rows at every height — Auto: the fitted
     *  period and the most steps that fit in the length (at least 3); a fixed count: that many steps, the period never
     *  under the fitted one; the defaults (300 ms since decisions AZ.7, Auto) give T 6 at P 46 at 352. The band's swap keeps its 2-of-5 share. */
    @Test
    fun theMotionFollowsTheAnimationsRowsAtEachHeight_ANIM() {
        val table = ArrayList<String>()
        for (h in listOf(288, 352, 416, 480)) {
            val rig = MainLocalCheck.MainRig(BoxFace, h, MainLocalCheck.sampleRows())
            val region = CfwModes.mainRegion(CfwModes.CACHE2_MAX, true)
            val fixed = rig.staging(CfwModes.CACHE2_MAX, region, motion = null)
            val pFit = fixed.period
            for (len in ShellSettings.SCROLL_LENGTHS) for (f in ShellSettings.FRAME_COUNTS) {
                val ms = rig.staging(CfwModes.CACHE2_MAX, region, ListStaging.ScrollMotion(len, f))
                val lenTicks = len * 1024.0 / 1000.0
                if (f == 0) {
                    assertEquals(pFit, ms.period, "$h $len ms Auto: the fitted period")
                    assertEquals(maxOf(ListStaging.MIN_STEPS, kotlin.math.floor(lenTicks / pFit).toInt()), ms.t, "$h $len ms Auto: the steps that fit")
                } else {
                    assertEquals(f, ms.t, "$h $len ms $f frames: the count")
                    assertTrue(ms.period >= pFit, "$h $len ms $f frames: never under the fitted period")
                    assertEquals(maxOf(pFit, kotlin.math.ceil(lenTicks / f).toInt()).coerceIn(CfwModes.MOTION_PERIODS.first, CfwModes.MOTION_PERIODS.last), ms.period, "$h $len ms $f frames: the period")
                }
                assertEquals(ms.t, ms.pans.first().program.T, "$h $len $f: the pans' T")
                if (f == 0) table += "h$h $len ms Auto: T ${ms.t} at P ${ms.period} (${"%.1f".format(ms.period * 1000.0 / 1024)} ms) = ${"%.0f".format(ms.t * ms.period * 1000.0 / 1024)} ms"
            }
        }
        println("ANIM-table\n" + table.joinToString("\n"))
        val d = MainLocalCheck.MainRig(BoxFace, 352, MainLocalCheck.sampleRows()).staging(CfwModes.CACHE2_MAX, CfwModes.mainRegion(CfwModes.CACHE2_MAX, true))
        assertEquals(46 to 6, d.period to d.t, "the defaults at 352 (300 ms since decisions AZ.7): T 6 at P 46")
        assertEquals(4, ListStaging.swapOf(10), "the band's swap at T 10")
        assertEquals(2, ListStaging.swapOf(5), "the band's swap at T 5, as before")
    }

    /** A summary that grows past its slots' slack is not written in place: a full staging (a new mark) is owed. */
    @Test
    fun aRowThatOutgrowsItsSlotOwesAFullStaging_DM2() {
        val rows = MainLocalCheck.sampleRows()
        val rig = MainLocalCheck.MainRig(BoxFace, 352, rows)
        val ms = rig.staging(CfwModes.CACHE2_MAX, CfwModes.mainRegion(CfwModes.CACHE2_MAX, true))
        val tmux = rows.indexOfFirst { it.id == "tmux" }
        assertEquals(ListStaging.Restage.Same, ms.restage(tmux, rig.view, rig.kit, { _, b -> b() }), "nothing changed: nothing to write")
        rows[tmux].s = DamageWindow.Summary("17 sessions across four hosts, two of them busy", detail = "build: running the whole battery since 14:02 with 3 failures", progress = 0.5, more = true)
        val r = ms.restage(tmux, rig.view, rig.kit, { _, b -> b() })
        assertTrue(r is ListStaging.Restage.Outgrown, "a row grown past its slack: $r")
        // a small change fits: Torrents' progress
        val tor = rows.indexOfFirst { it.id == "torrents" }
        rows[tor].s = rows[tor].s.copy(progress = 0.95, line = "3 active, 3.4 MB/s", detail = "debian-13.iso 95%")
        val r2 = ms.restage(tor, rig.view, rig.kit, { _, b -> b() })
        assertTrue(r2 is ListStaging.Restage.Changed, "a progress step is written in place: $r2")
        r2 as ListStaging.Restage.Changed
        println("DM2-restage torrents: ${r2.bytes} B in ${r2.writes.size} write(s): ${r2.writes.joinToString { "${it.what} ${it.bytes.size} B" }}")
        assertTrue(r2.writes.all { it.off % 4 == 0 && it.bytes.size % 4 == 0 }, "every write 4-aligned")
        val strip = r2.writes.filter { it.what.startsWith("strip") }
        assertEquals(1, strip.size, "Torrents shows once in the strip at 352 (no margin copy; B082: the wrap's rows are a record of their own)")
    }

    /** B082 (row slack, G4 §2c): a row that changes gets segment room once its picture outgrows its segment — the tail is
     *  laid out again ONCE with the changed row given the largest it has drawn and a quarter more — so its next change, a
     *  little larger again (past what plain slack holds, inside the room), writes that row's segments alone, not the
     *  strip's tail (13–16 KB on his glasses every paced 5 s). */
    @Test
    fun aChangingRowGetsRoomSoItsNextChangeIsItsSegmentAlone_B082() {
        val rows = MainLocalCheck.sampleRows()
        val rig = MainLocalCheck.MainRig(BoxFace, 352, rows)
        val music = rows.indexOfFirst { it.id == "music" }
        val sm = rows[music] as MainLocalCheck.SampleRow
        // a short line to start from: the line is fitted to the row's width, so a long one has nowhere to grow
        val base = sm.s.copy(line = "Night")
        sm.s = base
        val ms = rig.staging(CfwModes.CACHE2_MAX, CfwModes.mainRegion(CfwModes.CACHE2_MAX, true))
        fun rleWith(line: String): Int {
            sm.s = base.copy(line = line)
            val g = ListStaging.paintStripRow(rig.view, rig.layout, music) { _, b -> b() }
            val lv = ByteArray(g.pix.size) { wm.damage.core.gfx.Pack.level(g.pix[it].toInt() and 0xFF).toByte() }
            return ListStaging.rleSize(lv, 0, lv.size)
        }
        val s0 = rleWith(base.line)
        val seg0 = ms.strip.segLen!![rig.layout.rowsAbove + music]
        // the first change: past its segment (the tail is laid out again once)
        val t1 = (1..60).map { base.line + " " + "W".repeat(it) }.first { rleWith(it) > seg0 }
        val s1 = rleWith(t1)
        val r1 = ms.restage(music, rig.view, rig.kit, { _, b -> b() })
        assertTrue(r1 is ListStaging.Restage.Changed && r1.relaid != null, "the first change outgrew its segment: $r1")
        r1 as ListStaging.Restage.Changed
        val tail = r1.writes.filter { it.what.startsWith("strip") }.sumOf { it.bytes.size }
        ms.apply(r1)
        r1.band?.let { ms.release(it.oldOff4) }   // the shell frees the old band slot at the switch's ack
        // the second change: larger than plain slack would hold, inside the room
        val room = ListStaging.roomFor(maxOf(s0, s1))
        val t2 = (1..80).map { t1 + "W".repeat(it) }.firstOrNull { rleWith(it).let { n -> n > ListStaging.segSlack(s1) && n <= room } }
        assertNotNull(t2, "a second change between the plain slack (${ListStaging.segSlack(s1)}) and the room ($room): " +
            (1..80).joinToString { "${rleWith(t1 + "W".repeat(it))}" })
        rleWith(t2!!)
        val r2 = ms.restage(music, rig.view, rig.kit, { _, b -> b() })
        assertTrue(r2 is ListStaging.Restage.Changed, "$r2")
        r2 as ListStaging.Restage.Changed
        val strip = r2.writes.filter { it.what.startsWith("strip") }
        println("B082-room music: first change $s0 → $s1 B (tail ${tail} B), second → ${rleWith(t2)} B: ${strip.joinToString { "${it.what} ${it.bytes.size} B" }}")
        assertTrue(r2.relaid == null && strip.none { "laid out again" in it.what || ".." in it.what }, "the second change wrote its segments alone: ${strip.map { it.what }}")
        assertTrue(strip.sumOf { it.bytes.size } < tail / 3, "its bytes (${strip.sumOf { it.bytes.size }}) far under the tail's ($tail)")
    }

    /** B082 (row slack): the room a row earned by changing is carried by its window into the next staging (a font set,
     *  a motion change, an outgrown tail all stage again): that row's segments start with room there, the others not. */
    @Test
    fun aChangedRowsRoomIsCarriedIntoTheNextStaging_B082() {
        val rows = MainLocalCheck.sampleRows()
        val rig = MainLocalCheck.MainRig(BoxFace, 352, rows)
        val ms = rig.staging(CfwModes.CACHE2_MAX, CfwModes.mainRegion(CfwModes.CACHE2_MAX, true))
        val b = ListBinding()
        val ids = rows.map { it.id }
        b.begin(ms, emptyList(), List(ms.rows) { null }, 0L, ids)
        val music = rows.indexOfFirst { it.id == "music" }
        (rows[music] as MainLocalCheck.SampleRow).s = rows[music].summary().copy(line = "Night Drive - Low Tide (live, 1998)")
        assertTrue(ms.restage(music, rig.view, rig.kit, { _, bb -> bb() }) is ListStaging.Restage.Changed)
        b.drop()
        val room = b.roomFor(ids)
        assertEquals(ListStaging.roomFor(ms.seenMax[music]), room[music], "Music's room carried by its window")
        assertTrue(room.withIndex().all { (i, v) -> i == music || v == 0 }, "no other row given room: ${room.toList()}")
        val region = CfwModes.mainRegion(CfwModes.CACHE2_MAX, true)
        val ms2 = ListStaging.build(rig.layout, rig.view, rig.kit, rig.listD, rig.bandD, CfwModes.CACHE2_MAX,
            region.first, region.last + 1, widths = listOf(ListStaging.WHOLE))
        val ms3 = ListStaging.assemble(ListStaging.Paint(rig.layout, rig.view, rig.kit).also { p -> while (!p.done) p.step { _, bb -> bb() } },
            rig.listD, rig.bandD, CfwModes.CACHE2_MAX, region.first, region.last + 1, listOf(ListStaging.WHOLE), room = room)
        val s = rig.layout.rowsAbove + music
        assertTrue(ms3.strip.segLen!![s] >= room[music] && ms3.strip.segLen!![s] > ms2.strip.segLen!![s], "Music's segment starts with its room: ${ms3.strip.segLen!![s]} vs ${ms2.strip.segLen!![s]}")
    }

    /** B083 (the focused read of 0.82, S3): a row's room comes down at a staging — from the largest picture it drew in the
     *  staging before alone. Music draws a long title (room for it), goes back and draws nothing new for a staging (no room
     *  after it), then draws a shorter title (room for that one only). */
    @Test
    fun aRowsRoomComesDownAtAStaging_S3() {
        val rows = MainLocalCheck.sampleRows()
        val rig = MainLocalCheck.MainRig(BoxFace, 352, rows)
        val region = CfwModes.mainRegion(CfwModes.CACHE2_MAX, true)
        val b = ListBinding()
        val ids = rows.map { it.id }
        val music = rows.indexOfFirst { it.id == "music" }
        val row = rows[music] as MainLocalCheck.SampleRow
        val plain = DamageWindow.Summary("Night Drive - Low Tide", detail = "2:31 / 4:05", more = true, progress = 0.62)
        row.s = plain
        fun staged(change: String?): ListStaging {
            val ms = rig.staging(CfwModes.CACHE2_MAX, region)
            b.begin(ms, emptyList(), List(ms.rows) { null }, 0L, ids)
            if (change != null) { row.s = plain.copy(line = change); ms.restage(music, rig.view, rig.kit, { _, bb -> bb() }).let { assertTrue(it is ListStaging.Restage.Changed, "\"$change\" re-staged: $it") } }
            b.drop()
            return ms
        }
        val long = staged("Night Drive - Low Tide (live, 1998)")
        val roomLong = b.roomFor(ids)[music]
        assertEquals(ListStaging.roomFor(long.seenMax[music]), roomLong, "the long title's room")
        row.s = plain
        staged(null)
        assertEquals(0, b.roomFor(ids)[music], "a staging in which the row drew nothing new: its room is taken away (was $roomLong)")
        val short = staged("Low Tide")
        val roomShort = b.roomFor(ids)[music]
        assertEquals(ListStaging.roomFor(short.seenMax[music]), roomShort, "the shorter title's room alone")
        assertTrue(roomShort < roomLong, "the room came down: $roomShort, from $roomLong")
    }

    /** B082: room is given only where the region holds it — a room past the region leaves the staging as it was without
     *  it, never a staging refused (Main unbound) for the sake of the room. */
    @Test
    fun aRoomTheRegionCannotHoldIsLeftOut_B082() {
        val rig = MainLocalCheck.MainRig(BoxFace, 352, MainLocalCheck.sampleRows())
        val region = CfwModes.mainRegion(CfwModes.CACHE2_MAX, true)
        val paint = ListStaging.Paint(rig.layout, rig.view, rig.kit).also { p -> while (!p.done) p.step { _, bb -> bb() } }
        val plain = ListStaging.assemble(paint, rig.listD, rig.bandD, CfwModes.CACHE2_MAX, region.first, region.last + 1, listOf(ListStaging.WHOLE))
        val ms = ListStaging.assemble(paint, rig.listD, rig.bandD, CfwModes.CACHE2_MAX, region.first, region.last + 1, listOf(ListStaging.WHOLE),
            room = IntArray(plain.rows) { 8_000 })
        assertTrue(ms.strip.segLen!!.contentEquals(plain.strip.segLen!!), "the strip as it was: ${ms.strip.segLen!!.toList()}")
        assertEquals(plain.wrap?.slot, ms.wrap?.slot, "the room goes first: the wrap's record kept as it was")
    }

    /** B082 (found by `--local-check` with the desktop's font: 288 at 160 KiB passed its region by 1,328 B): a region
     *  that cannot hold the wrap's record with its slack takes it tight, and one that cannot hold it at all leaves it
     *  out — the strips as they were, never a staging refused (Main unbound) for the wrap's sake. */
    @Test
    fun aWrapRecordTheRegionCannotHoldIsLaidTightThenLeftOut_B082() {
        val rig = MainLocalCheck.MainRig(BoxFace, 288, MainLocalCheck.sampleRows())
        val region = CfwModes.mainRegion(CfwModes.CACHE2_MAX, true)
        val paint = ListStaging.Paint(rig.layout, rig.view, rig.kit).also { p -> while (!p.done) p.step { _, bb -> bb() } }
        fun at(end: Int) = ListStaging.assemble(paint, rig.listD, rig.bandD, CfwModes.CACHE2_MAX, region.first, end, listOf(ListStaging.WHOLE))
        val full = at(region.last + 1)
        val wp = assertNotNull(full.wrap, "Main wraps at 288 with eight rows")
        val extra = wp.slot - ((wp.encoded.size + 3) and 3.inv())
        assertTrue(extra > 0, "the wrap's slot holds an eighth more: $extra B")
        val tight = at(full.end - extra / 2)
        assertTrue(tight.wrap != null && tight.wrap!!.slot == (tight.wrap!!.encoded.size + 3) and 3.inv(), "laid tight: ${tight.wrap?.slot}")
        val none = at(full.end - wp.slot)
        assertTrue(none.wrap == null && !none.wraps, "left out")
        assertTrue(none.strip.segLen!!.contentEquals(full.strip.segLen!!), "the strip as it was")
    }

    /** B082 (the wrap's own record): a changed row that the wrap's record shows is written there too — its segment in the
     *  record's own slot, beside the strip's — and after the booking the record's row is the row's new picture. */
    @Test
    fun aRestageWritesTheRowIntoTheWrapRecordToo_B082() {
        val rows = MainLocalCheck.sampleRows()
        val rig = MainLocalCheck.MainRig(BoxFace, 352, rows)
        val ms = rig.staging(CfwModes.CACHE2_MAX, CfwModes.mainRegion(CfwModes.CACHE2_MAX, true))
        val wp = assertNotNull(ms.wrap, "Main wraps at 352 with eight rows")
        val tor = rows.indexOfFirst { it.id == "torrents" }
        val l = rig.layout
        val j = (0 until l.rowsAbove + l.rowsBelow + 2).first { (ms.rows - 1 - l.rowsAbove + it).mod(ms.rows) == tor }
        (rows[tor] as MainLocalCheck.SampleRow).s = rows[tor].summary().copy(line = "3 active, 3.4 MB/s", progress = 0.95)
        val r = ms.restage(tor, rig.view, rig.kit, { _, b -> b() })
        assertTrue(r is ListStaging.Restage.Changed, "$r")
        r as ListStaging.Restage.Changed
        assertTrue(r.wrapWrites.any { it.what.startsWith("wrap row $j") && it.off >= wp.off && it.off < wp.off + wp.slot }, "the wrap record's row $j written: ${r.wrapWrites.map { it.what }}")
        ms.apply(r)
        val g = ListStaging.paintStripRow(rig.view, l, tor) { _, b -> b() }
        for (y in 0 until l.rowH) for (x in 0 until g.w) if (wp.raw[x, j * l.rowH + y] != g[x, y]) throw AssertionError("wrap row $j is not the new picture at ($x,$y)")
    }

    /** Decisions B.4: on a 256 KiB session with BIND in force the atlas lays out over 128 KiB, under Main's own region;
     *  everywhere else (160 KiB, or no BIND: ladder stages 0–3) as before. */
    @Test
    fun theAtlasLaysOutUnderMainsRegionOnlyAt256KiBWithBind_DM2() {
        fun st(kib: Int, bind: Boolean) = LinkState(damageContract = 2, damageFeatures = 0x5ff, cacheSize = kib * 1024,
            flagsInForce = DamageMsg.FLAG_DRAW2 or DamageMsg.FLAG_ENGINE or (if (bind) DamageMsg.FLAG_BIND else 0))
        // AU.1: Main's own region is 128 KiB at 256 (one strip since K1-2 stage 1; the rest the window lists' and the
        // wheel's), the stage reserve 32 KiB above it, the atlas keeps the 96 KiB it has at 160
        assertEquals(96 * 1024, st(256, true).atlasCapacity)
        assertEquals(192 * 1024, st(256, false).atlasCapacity)
        assertEquals(96 * 1024, st(160, true).atlasCapacity)
        assertEquals(96 * 1024, st(160, false).atlasCapacity)
        assertEquals(96 * 1024 until 224 * 1024, CfwModes.mainRegion(256 * 1024, true))
        assertEquals(32 * 1024, CfwModes.stageReserve(256 * 1024, true))
        assertEquals(64 * 1024, CfwModes.stageReserve(256 * 1024, false))
        assertEquals(64 * 1024, CfwModes.stageReserve(160 * 1024, true))
        assertEquals(96 * 1024 until 160 * 1024, CfwModes.mainRegion(160 * 1024, true))
    }

    /** A document's strips take the shared reserve (Main's records placed in the ring at 160 KiB go), never Main's own
     *  region (its records outside the ring at 256 KiB stay). */
    @Test
    fun aDocumentsStripsTakeTheSharedReserveNeverMainsOwnRegion_DM2() {
        val stg = Staging()
        stg.ring = StageRing(192 * 1024, 256 * 1024)
        val ms = Any()
        val own = StagedRecord(ListStageKey(ms, 0, "strip"), Gray8(1, 1), ByteArray(8)).also { it.off = 128 * 1024 }
        stg.records[own.key] = own
        val shared = StagedRecord(ListStageKey(ms, 1, "band 0"), Gray8(1, 1), ByteArray(8))
        assertTrue(stg.ring!!.placeAt(shared, 192 * 1024) != null)
        stg.records[shared.key] = shared
        val doc = Any()
        val strip = StagedRecord(StageKey(doc, 0, 3, 24, 300), Gray8(1, 1), ByteArray(8))
        stg.records[strip.key] = strip
        val gone = stg.retain(doc, 24, 300)
        assertEquals(listOf(shared), gone, "the shared reserve's record of Main's goes, Main's own region's stays")
        assertTrue(stg.records.containsKey(own.key) && stg.records.containsKey(strip.key))
    }

    /** The binding's books for decisions X: a band move makes a new list with the same mark whose `previous` names the
     *  old slot until the switch is acknowledged, then the old slot is free; a row-form change withdraws the list until
     *  its write is submitted. */
    @Test
    fun aBandSwitchAndAWithdrawalAreKeptInTheBindingsBooks_DM2() {
        val rows = MainLocalCheck.sampleRows()
        val rig = MainLocalCheck.MainRig(BoxFace, 352, rows)
        val ms = rig.staging(CfwModes.CACHE2_MAX, CfwModes.mainRegion(CfwModes.CACHE2_MAX, true))
        val b = wm.damage.core.shell.ListBinding()
        val keys = { List(ms.rows) { rig.surface.rowKey(it) } }
        b.begin(ms, emptyList(), keys(), 0L)
        val first = b.list!!
        val tor = rows.indexOfFirst { it.id == "torrents" }
        rows[tor].s = rows[tor].s.copy(detail = "iso 9%")
        b.keysChanged(keys())
        assertEquals(listOf(tor), rows.indices.filter { b.stale(it) })
        val r = ms.restage(tor, rig.view, rig.kit, { _, f -> f() }) as ListStaging.Restage.Changed
        val mv = r.band!!
        assertTrue(r.strip.isEmpty(), "the detail is the band form's alone")
        val rec = StagedRecord(ListStageKey(ms, 1000 + tor, "re-stage"), Gray8(1, 1), ByteArray(4))
        b.changed(tor); b.submitted(r, rec, 1L)
        val second = b.list!!
        assertTrue(second !== first && second.mark == first.mark && second.previous === first, "a new list, the same mark, the old one as previous")
        assertEquals(mv.off / 4, second.items!![tor]); assertEquals(mv.oldOff4, first.items!![tor])
        assertTrue(ms.free.size == 1 && mv.off !in ms.free && mv.oldOff4 in ms.retired, "a spare taken (K1-2 stage 1: two), the old slot retired")
        b.switchAcked(b.patches.single())
        assertNull(second.previous, "previous forgotten once acknowledged")
        assertTrue(ms.free.size == 2 && mv.oldOff4 * 4 in ms.free, "the old slot is free again beside the other spare: ${ms.free}")
        // a row-form change: withdrawn until its write is submitted
        rows[tor].s = rows[tor].s.copy(line = "3 active, 14.0 MB/s")
        val r2 = ms.restage(tor, rig.view, rig.kit, { _, f -> f() }) as ListStaging.Restage.Changed
        assertTrue(r2.strip.isNotEmpty())
        b.withdraw(tor, 7L)
        assertEquals(tor, b.withdrawnFor)
        b.patchCounted(b.patches.single())
        b.submitted(r2, rec, 2L)
        assertNull(b.withdrawnFor, "offered again at the write's submission")
    }

    /** A row form grown past its segment (a longer line) lays the strip's tail out again inside the strip's own slot — one
     *  write from that segment on, the record and its place kept — and the new strip decodes to Main's rows. */
    @Test
    fun aRowFormGrownPastItsSegmentReLaysTheStripsTail_DM2() {
        val rows = MainLocalCheck.sampleRows()
        val rig = MainLocalCheck.MainRig(BoxFace, 352, rows)
        val ms = rig.staging(CfwModes.CACHE2_MAX, CfwModes.mainRegion(CfwModes.CACHE2_MAX, true))
        val tmux = rows.indexOfFirst { it.id == "tmux" }
        val off0 = ms.strip.off
        rows[tmux].s = rows[tmux].s.copy(line = "3 sessions · 2 attached · 1 idle")
        val r = ms.restage(tmux, rig.view, rig.kit, { _, f -> f() })
        assertTrue(r is ListStaging.Restage.Changed && r.relaid != null, "re-laid in the strip's slot: $r")
        r as ListStaging.Restage.Changed
        val tail = r.strip.single()
        assertTrue(tail.off >= off0 && tail.off + tail.bytes.size <= off0 + ms.strip.slot, "the tail inside the strip's slot")
        ms.apply(r)
        assertEquals(off0, ms.strip.off)
        // the strip as the glasses hold it now decodes to the rows as painted
        val enc = ms.strip.encoded
        val px = Rle.decodeLevels(enc.copyOfRange(4, 4 + ms.strip.segLen!!.sum()), ms.strip.raw.w * ms.strip.raw.h)
        assertTrue(px.contentEquals(ms.strip.levels), "the re-laid strip decodes to its rows")
        println("DM2-relaid: ${tail.what} ${tail.bytes.size} B (strip slot ${ms.strip.slot} B)")
    }
}
