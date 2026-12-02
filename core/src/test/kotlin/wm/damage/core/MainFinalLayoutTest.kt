package wm.damage.core

import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import wm.damage.core.gfx.Gray8
import wm.damage.core.motion.Motion
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.motion.ScrollEffects
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.shell.MainSurface
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WheelResident
import wm.damage.core.wire.CfwModes

/**
 * Build C4 stage K4a (`FIRMWARE.md` §8.9; decisions D103 item 7, D89 item 4, D98 item 3): Main's staging at ladder stage 6
 * as it is laid out from here on — its records, the press drawn from the band's records, two pan slots, and no picture.
 * Context for the reader: Adam's own glasses on his own firmware fork; display-rendering work. Every case runs on the
 * firmware model; nothing here contacts a device.
 */
class MainFinalLayoutTest {
    private val cache = CfwModes.CACHE2_MAX_RIDERS
    private val region = CfwModes.mainRegion(cache, true)
    private val relay: (Gray8, () -> Unit) -> Unit = { _, b -> b() }
    private fun motion(e: ScrollEffect) = ListStaging.ScrollMotion.DEFAULT.copy(effect = e)
    private val playing = DamageWindow.Summary("playing · Night Drive — Low Tide", detail = "Harbour Lights · q 3/12 · shuffle", more = true, progress = 0.62)
    private val full = "The Assassination of Somebody by a Coward With a Long Surname and Then Some"
    /** Main's rows in the windows' own words, Music's row [music]. */
    private fun rows(music: DamageWindow.Summary = playing) = MainLocalCheck.sampleRows().onEach { r ->
        if (r.id == "music") r.s = music
        if (r.id == "settings") r.s = DamageWindow.Summary("global · reader · …") }

    /** Nothing of Main's is staged at stage 6 but its records and its programs: no strip, band pictures, spares or item table;
     *  the list names its rows by the cursor (kind 3). On `ce4368a3`: eleven records more, an item table at kind 1. */
    @Test
    fun mainStagesItsRecordsAndItsProgramsAlone_K4a() {
        for (h in ShellSettings.HEIGHTS) {
            val rig = MainLocalCheck.MainRig(CodeFace(), h, rows(), cached = true)
            for (e in ScrollEffects.ROWS_EFFECTS) {
                val what = "h$h ${e.word}"
                val ms = rig.staging(cache, region, motion(e), rows = true)
                val tr = assertNotNull(ms.textRows, "$what: on text rows (${ms.rowsRefused})")
                assertEquals(listOf("text rows", "programs"), ms.blobs.map { it.name }, "$what: what goes into the cache")
                assertEquals(listOf(region.first, (tr.end + 3) and 3.inv()), ms.blobs.map { it.off }, "$what: from the region's start, the programs behind the records")
                val slots = assertNotNull(ms.progSlots, "$what: the spare pan slot")
                assertEquals(slots[1] + ms.progSlot, ms.end, "$what: Main ends with its second pan slot")
                val list = ms.boundList(1)
                assertEquals(CfwModes.ITEMS_NONE, list.items4, "$what: no item table")
                assertNull(list.items, what)
                for (en in list.entries) assertTrue(en.params.all { it.kind == CfwModes.KIND_CURSOR || it.kind == CfwModes.KIND_ARG }, "$what entry ${en.entry}: ${en.params}")
                // the spare slot holds the pans of every other effect that plays on text rows: a change of it writes the programs alone
                for (to in ScrollEffects.ROWS_EFFECTS - e) assertIs<ListStaging.Remake.Owed>(ms.remake(motion(to), MainLocalCheck.effectsAt(true)), "$what to ${to.word}")
            }
        }
    }

    /** A region that ends one word before Main's second pan slot refuses the text rows (the pictures, larger, do not fit it
     *  either, so the staging is refused whole): nothing of Main's is laid past its region's end, where the wheel's block is. */
    @Test
    fun aRegionShortOfTheSecondPanSlotHoldsNoTextRows_K4a() {
        val rig = MainLocalCheck.MainRig(CodeFace(), 352, rows(), cached = true)
        val ms = rig.staging(cache, region, motion(ScrollEffect.DEPTH), rows = true)
        assertNotNull(ms.textRows, "on text rows (${ms.rowsRefused})")
        assertNotNull(rig.staging(cache, region.first until ms.end, motion(ScrollEffect.DEPTH), rows = true).textRows, "a region that ends where Main does")
        assertFailsWith<ListStaging.DoesNotFit> { rig.staging(cache, region.first until ms.end - 4, motion(ScrollEffect.DEPTH), rows = true) }
    }

    /** The press on a text-row staging is one ROWS segment of the band table, and through the input hook at every cursor of
     *  the four heights the lens holds Main's band one depth notch forward — which is what belief draws. On `ce4368a3`: a
     *  DRAW of the band's picture. */
    @Test
    fun theTapPressesTheBandsRecordAtEveryCursor_K4a() {
        var n = 0
        for (h in ShellSettings.HEIGHTS) {
            val rig = MainLocalCheck.MainRig(CodeFace(), h, rows(), cached = true)
            val ms = rig.staging(cache, region, motion(ScrollEffect.DEPTH), rows = true)
            val tr = assertNotNull(ms.textRows, "h$h: on text rows (${ms.rowsRefused})")
            val s = ms.press.program.tracks.single().segments.single()
            assertEquals(listOf(Motion.GLYPHS, Motion.ROWS, tr.bands.off4, 1), listOf(s.verb, s.kind, s.src, s.aux1), "h$h: one row of the band table, role 0")
            assertEquals(ListStaging.PRESS_T, s.steps, "h$h: three steps")
            n += RowsGlass(rig, ms).tapsPressTheBand("h$h")
        }
        println("K4a the press (CodeFace, modeled): the band's record one depth notch forward on the model and in belief at $n taps")
    }

    /** Main's staging with the wheel's block: the rows' own words, Music's title full width, 0 to 8 rows changed in the
     *  staging before (its books as the shell keeps them), both atlases, the four heights — the wheel's block of nine cells
     *  (15,668 B) and one at the block's cap (20,480 B) are placed. On `ce4368a3`: not at 352 with eight changed rows. */
    @Test
    fun theWheelsBlockKeepsItsPlaceWhateverChanged_K4a() {
        val out = ArrayList<String>()
        for (ascii in listOf(true, false)) for (h in ShellSettings.HEIGHTS) {
            val rows = rows()
            val m = MainLocalCheck.MainRig(ClearSansText, h, rows, cached = true)
            if (ascii) m.cachedText!!.atlas = wm.damage.core.comp.GlyphAtlas(ClearSansText, v2 = true, capacity = CfwModes.CACHE2_MAX).also { a ->
                for (f in MainSurface.FACES) assertTrue(a.add(f, wm.damage.core.comp.GlyphAtlas.allCodes(true).also { it.clear(127, 1024) })) }
            fun staged(room: IntArray?, band: IntArray?): ListStaging {
                val p = ListStaging.Paint(m.layout, m.view, m.kit, runs = m.cachedText, rowsPaint = true)
                while (!p.done) p.step(relay)
                return ListStaging.assemble(p, m.listD, m.bandD, cache, region.first, region.last + 1, listOf(ListStaging.WHOLE),
                    motion = motion(ScrollEffect.DEPTH), room = room, stage5 = true, fx = MainLocalCheck.effectsAt(true), bandRoom = band, text = ClearSansText, rows = MainLocalCheck.rowsAt())
            }
            val ends = ArrayList<Int>()
            for (k in 0..rows.size) {
                // the books of the staging before: its first k rows changed, both forms (each one's words, a block lit)
                val before = staged(null, null)
                for (i in 0 until k) {
                    val was = rows[i].s
                    rows[i].s = was.copy(line = was.line + ".", detail = (was.detail ?: "") + ".", progress = if (was.progress == null) null else 0.93)
                    m.repainted()
                    val r = before.restage(i, m.view, m.kit, relay, runs = m.cachedText)
                    if (r is ListStaging.Restage.Changed) before.apply(r)
                    rows[i].s = was
                }
                val mi = rows.indexOfFirst { it.id == "music" }
                val words = rows[mi].s
                rows[mi].s = words.copy(line = "playing · $full — Nobody", detail = "$full · q 1/1 · queue")
                m.repainted()
                val ms = staged(IntArray(rows.size) { if (before.changed[it]) ListStaging.roomFor(before.seenMax[it]) else 0 }, before.bandSeen.copyOf())
                val what = "h$h ${if (ascii) "ASCII" else "Latin-1"} $k changed"
                assertEquals(k to k, before.changed.count { it } to before.bandSeen.count { it > 0 }, "$what: rows the books hold, for the rooms of a later picture staging (both forms)")
                assertNotNull(ms.textRows, "$what: on text rows: ${ms.rowsRefused}")
                assertNull(WheelResident.refusal(region.last + 1, 15_668, ms.end), "$what: the block of nine cells beside Main's ${ms.end - ms.regionStart} B")
                assertNull(WheelResident.refusal(region.last + 1, WheelResident.CAP, ms.end), "$what: a block at its cap beside them")
                ends += ms.end - ms.regionStart
                rows[mi].s = words
                m.repainted()
            }
            out += "h$h ${if (ascii) "ASCII" else "Latin-1"}: Main's ${ends.distinct()} B with 0..${rows.size} rows changed"
        }
        println("K4a Main beside the wheel's block (ClearSansText, modeled):\n" + out.joinToString("\n"))
    }

    /** A changed row at stage 6 in Main's own face: what goes is its records alone — each inside its own room, and only of a
     *  form that draws otherwise — far under a band picture's 2–3 KB. On `ce4368a3`: both records, the band form's picture and
     *  the item word, 5,004–6,292 B (K3F, simulator). */
    @Test
    fun aChangedRowWritesItsRecordsAlone_K4a() {
        val out = ArrayList<String>()
        for (h in ShellSettings.HEIGHTS) {
            val changes = listOf(
                Triple("a block lit", playing, playing.copy(progress = 0.80)),
                Triple("a track change", playing, playing.copy(line = "playing · Café Jazz — Velvet Fox", detail = "Zephyr · q 4/12 · shuffle", progress = 0.0)),
                Triple("short to full width", playing.copy(line = "playing · Go — U2", detail = "Go · q 1/1 · queue"), playing.copy(line = "playing · $full — Nobody", detail = "$full · q 1/1 · queue")),
                Triple("the detail alone", playing, playing.copy(detail = "Harbour Lights · q 4/12 · shuffle")))
            for ((name, from, to) in changes) {
                val rs = rows(from)
                val m = MainLocalCheck.MainRig(ClearSansText, h, rs, cached = true)
                val ms = m.staging(cache, region, motion(ScrollEffect.DEPTH), rows = true)
                val tr = assertNotNull(ms.textRows, "h$h: on text rows (${ms.rowsRefused})")
                val k = rs.indexOfFirst { it.id == "music" }
                rs[k].s = to
                m.repainted()
                val r = ms.restage(k, m.view, m.kit, relay, runs = m.cachedText)
                val what = "h$h $name"
                assertTrue(r is ListStaging.Restage.Changed, "$what: in place, not $r")
                assertNull(r.band, "$what: no band picture moves")
                assertEquals(r.rowWrites, r.writes, "$what: the records' writes alone: ${r.writes.map { it.what }}")
                for (w in r.writes) assertTrue(listOf(k, ms.rows + k).any { w.off >= tr.recAt[it] && w.off + w.bytes.size <= tr.recAt[it] + tr.recRoom[it] }, "$what: ${w.what} inside the row's own rooms")
                assertTrue(r.bytes <= tr.recRoom[k] + tr.recRoom[ms.rows + k], "$what: ${r.bytes} B")
                if (name == "the detail alone") assertEquals(listOf(ms.rows + k), r.rowRecs.map { it.first }, "$what: the row form draws no detail, so its record stays")
                out += "$what: ${r.bytes} B (${r.writes.joinToString { "${it.what} ${it.bytes.size}" }})"
            }
        }
        println("K4a a changed row (ClearSansText, modeled):\n" + out.joinToString("\n"))
    }

    /** After a row changed in place the OLD press draws its new band: the records at their places, no item table to switch. */
    @Test
    fun aTapAfterAChangedRowPressesTheNewBand_K4a() {
        for (h in listOf(352, 480)) {
            val rs = rows()
            val rig = MainLocalCheck.MainRig(CodeFace(), h, rs, cached = true)
            val ms = rig.staging(cache, region, motion(ScrollEffect.DEPTH), rows = true)
            val glass = RowsGlass(rig, ms)
            val k = rs.indexOfFirst { it.id == "music" }
            rs[k].s = playing.copy(progress = 0.80, detail = "Zephyr · q 4/12 · shuffle")
            rig.repainted()
            val r = ms.restage(k, rig.view, rig.kit, relay, runs = rig.cachedText)
            assertTrue(r is ListStaging.Restage.Changed, "h$h: in place, not $r")
            assertNull(r.band, "h$h: no band picture moves")
            glass.write(r)
            ms.apply(r)
            glass.tapsPressTheBand("h$h after Music's change")
            assertEquals(ListStaging.Restage.Same, ms.restage(k, rig.view, rig.kit, relay, runs = rig.cachedText), "h$h: the phone's own pictures are the new ones")
        }
    }

    /** Where text rows are given up Main is staged as at stage 5 with everything the shell asked for (V2's first nit): the
     *  rooms of the rows that changed and the spare pan slot — here with no paint recorded. By construction since K4a: the
     *  text-row layout is tried before anything of the picture form is given up. */
    @Test
    fun givenUpTextRowsLeaveStageFivesWholeForm_K4a() {
        for (h in ShellSettings.HEIGHTS) {
            val m = MainLocalCheck.MainRig(CodeFace(), h, rows(), cached = false)
            val p = ListStaging.Paint(m.layout, m.view, m.kit)
            while (!p.done) p.step(relay)
            fun staged(rows6: Boolean, room: IntArray?, band: IntArray?) = ListStaging.assemble(p, m.listD, m.bandD, cache, region.first, region.last + 1, listOf(ListStaging.WHOLE),
                motion = motion(ScrollEffect.DEPTH), room = room, stage5 = true, fx = MainLocalCheck.effectsAt(true), bandRoom = band, text = CodeFace(), rows = if (rows6) MainLocalCheck.rowsAt() else null)
            val first = staged(false, null, null)
            val room = IntArray(p.n) { if (it < 3) ListStaging.roomFor(first.seenMax[it]) else 0 }
            val band = IntArray(p.n) { if (it < 3) first.bands[it].encoded.size else 0 }
            val s5 = staged(false, room, band); val s6 = staged(true, room, band)
            assertNull(s6.textRows, "h$h"); assertNotNull(s6.rowsRefused, "h$h: the reason kept"); assertNotNull(s6.progSlots, "h$h: the spare pan slot")
            assertEquals(s5.blobs.map { Triple(it.name, it.off, it.bytes.toList()) }, s6.blobs.map { Triple(it.name, it.off, it.bytes.toList()) }, "h$h: stage 5's staging, byte for byte")
        }
    }

    /** Below stage 6 nothing the product sends for Main changed: every cache write, SET and LIST at stages 4 and 5, at the four
     *  heights, both session sizes and every effect, against the digests taken on `ce4368a3` with this test. */
    @Test
    fun belowStageSixMainsBytesAreKThreesOwn_K4a() {
        val got = LinkedHashMap<String, Long>()
        for (h in ShellSettings.HEIGHTS) for (kib in listOf(160, 256)) for (stage in listOf(4, 5)) {
            val crc = CRC32()
            for (e in ScrollEffect.entries) {
                val a = MainLocalCheck.At(h, kib, stage, e)
                val ms = try { a.staging(a.rig(CodeFace(), rows())) } catch (x: ListStaging.DoesNotFit) { crc.update("refused ${e.id}".toByteArray()); continue }
                val list = ms.boundList(1)
                for (b in ms.blobs) { crc.update("${e.id} ${b.name} ${b.off}".toByteArray()); crc.update(b.bytes) }
                for (m in list.sets()) crc.update(m)
                crc.update(list.listMessage(0)); crc.update(ms.periodInForce); crc.update(ms.t)
            }
            got["h$h-${kib}k-s$stage"] = crc.value
        }
        println("K4a digests: " + got.entries.joinToString(", ") { "\"${it.key}\" to 0x${it.value.toString(16)}L" })
        assertEquals(DIGESTS, got)
    }

    private companion object {
        /** Printed by the test above on `ce4368a3` (2026-12-02). */
        val DIGESTS: Map<String, Long> = linkedMapOf(
            "h288-160k-s4" to 0x6c93c4ceL, "h288-160k-s5" to 0x601ca968L, "h288-256k-s4" to 0x6c93c4ceL, "h288-256k-s5" to 0x6b5429d0L,
            "h352-160k-s4" to 0x29a9621cL, "h352-160k-s5" to 0x40739369L, "h352-256k-s4" to 0x29a9621cL, "h352-256k-s5" to 0x6f37b351L,
            "h416-160k-s4" to 0xa288bf25L, "h416-160k-s5" to 0x60cf4e38L, "h416-256k-s4" to 0xa288bf25L, "h416-256k-s5" to 0x60cf4e38L,
            "h480-160k-s4" to 0xb2750623L, "h480-160k-s5" to 0x21550a9bL, "h480-256k-s4" to 0xb2750623L, "h480-256k-s5" to 0x21550a9bL)
    }
}
