package wm.damage.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import wm.damage.core.geom.Rect
import wm.damage.core.windows.music.MusicMotion

/**
 * Music's motion update, stage L: the held lanes' program shapes as conformance vector INPUTS (`CLAUDE.md`: a new program
 * shape gets a vector the fork fills; a disagreement is a finding) — written from the shell's own builder through
 * [LaneRig] (the Motion DSL's bytes, the chain's own PLAY and PLAY-AFTERs, fixed delays, both lenses at one tick):
 * `v5-mml-bar`, one stretch of the bar drawn to its end, and `v5-mml-chain`, a PLAY and two PLAY-AFTERs. Stage S (ruling
 * 14): Scope's lane in Music Mode — `v5-mml-scope`, one stretch (its area: the zero line, the column font, the program,
 * its cell list) drawn to its end, and `v5-mml-scope-chain`, a PLAY and two PLAY-AFTERs, a new area written at each link.
 * Their expectations are the fork's runner's (the bar's two filled at K1-2 stage 4h's comparison, Scope's two at stage SF's,
 * L2's five at stage L2Z's).
 * Stage L2 (MUS-spec §4): `v5-mml-pass`, two bars as one set under the pass-through over their box, one stretch with a
 * phone write between the bars mid-stretch; `v5-mml-pass-chain`, the same over a PLAY and two PLAY-AFTERs with the write
 * landing after the first stretch's last step, so the PLAY-AFTER's first step shows it; `v5-mml-bar-scope`, Scope's
 * tracks with the card's bar under the box track, one stretch. L2's reserve moves Scope's tables and T: Scope's two files
 * are written again.
 * Stage W (MUS-spec §4 item 3; written again at WF, review b 2): `v5-mml-wipe`, one stretch of the lyric Wipe with the card's bar —
 * the box track's dim DRAWs of three lines' records, the first from its middle, each record's REVEAL from the left by an easing
 * table, the bar — with a phone write between the bar and the line while it wipes, drawn to its end; `v5-mml-wipe-chain`, the line alone (its dim line a track of its own), a PLAY from the middle of a line and two
 * PLAY-AFTERs, the second over an empty line. Their expectations are the fork's runner's.
 *
 * `v5-mml-rain`, Rain in tempo alone (a GLYPHS RAIN on a table that falls back to 0 at each fall), one stretch, and
 * `v5-mml-rain-wipe`, the rain in the Wipe's shared set beside the card's bar, one stretch.
 * Stage V1c (D245): `v5-mml-pulse`, Pulse alone, one stretch, and `v5-mml-pulse-wipe`, Pulse in the Wipe's shared set beside the
 * card's bar, one stretch.
 * Stage V2a: `v5-mml-depth`, Depth spectrum alone, one stretch, and `v5-mml-depth-wipe`, Depth spectrum in the Wipe's shared set
 * beside the card's bar, one stretch.
 * Stage V1b (D218): `v5-mml-meter`, Meter alone, one stretch, and `v5-mml-meter-wipe`, the meter in the Wipe's shared set
 * beside the card's bar; the chain is the bars' (`v5-mml-bars-chain`: an area a link, a PLAY and PLAY-AFTERs), so none of its own.
 * The speaker ring: `v5-mml-ring`, the ring alone, one stretch (its one record scaled down, its size, level and per-lens shift on
 * one table), and `v5-mml-ring-wipe`, the ring in the Wipe's shared set beside the card's bar, one stretch.
 * `DAMAGE_MML_DUMP=DIR` writes them; otherwise each committed file's inputs must equal what the builder sends today.
 */
class MusicLaneVectorsTest {

    private fun bar(): JsonObject {
        val r = LaneRig(11, 34, 30, fixed = true, record = true)
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        r.runUntil(r.nowMs + 30 * 34 * 1000L / 1024 + 400)
        // one stretch: the chain's first PLAY drawn to its end (the next is not sent: the walk stops before half of it)
        return r.vector("v5-mml-bar")
    }

    private fun chain(): JsonObject {
        val r = LaneRig(12, 34, 12, fixed = true, record = true)
        r.pump()
        val len = 12 * 34 * 1000L / 1024
        val stop = r.nowMs + 20 * len
        while (r.sent.size < 3 && r.nowMs < stop) r.runUntil(r.nowMs + 20)
        assertTrue(r.sent.size >= 3, "three links within twenty stretches: ${r.notes}")
        r.frozen = true                                       // the third link plays to its end; nothing more goes
        r.runUntil(r.nowMs + 2 * len + 300)
        return r.vector("v5-mml-chain").also { assertEquals(listOf(0L, 1L, 1L), r.sent.take(3).map { it[3] }, "a PLAY, then two PLAY-AFTERs") }
    }

    private fun scope(): JsonObject {
        val t = LaneRig.SCOPE_T
        val r = LaneRig(13, 34, t, fixed = true, record = true, scope = true)
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        r.runUntil(r.nowMs + t * 34 * 1000L / 1024 + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-scope")
    }

    private fun scopeChain(): JsonObject {
        val t = LaneRig.SCOPE_T
        val r = LaneRig(14, 34, t, fixed = true, record = true, scope = true)
        r.pump()
        val len = t * 34 * 1000L / 1024
        val stop = r.nowMs + 20 * len
        while (r.sent.size < 3 && r.nowMs < stop) r.runUntil(r.nowMs + 20)
        assertTrue(r.sent.size >= 3, "three links within twenty stretches: ${r.notes}")
        r.frozen = true                                       // the third link plays to its end; nothing more goes
        r.runUntil(r.nowMs + 2 * len + 300)
        assertEquals(listOf(0L, 1L, 1L), r.sent.take(3).map { it[3] }, "a PLAY, then two PLAY-AFTERs")
        assertEquals(3, r.areasWritten().size, "an area a link: ${r.areasWritten()}")
        return r.vector("v5-mml-scope-chain")
    }

    /** Inside the two bars' box ([LaneRig.MM_BAR] over [LaneRig.NP_BAR]) and clear of both, on both lenses at disparity 8. */
    private val write = wm.damage.core.geom.Rect(240, 200, 64, 20)
    private val stepMs = 34 * 1000L / 1024

    /** The write's level on [arm]'s panel at its centre. */
    private fun shown(r: LaneRig, arm: wm.damage.core.transport.Arm): Int {
        val p = r.sim.snapshot(arm); val x = write.x + write.w / 2; val y = write.y + write.h / 2
        val b = p[y * (wm.damage.core.geom.Geometry.PANEL_W / 2) + x / 2].toInt() and 0xFF
        return if (x and 1 == 0) b shr 4 else b and 0x0F
    }

    /** The pass-through's observable on the model: the write shows on both panels while the set's owner holds the box. */
    private fun showsUnderTheOwner(r: LaneRig, what: String) {
        assertTrue(r.laneTagsOpen().size >= 2, "$what: the owner is open on both lenses: ${r.laneTagsOpen()} — ${r.notes.takeLast(3)}")
        for (a in wm.damage.core.transport.Arm.entries) assertEquals(12, shown(r, a), "$what: the write shows on $a's panel at the next step")
    }

    private fun pass(): JsonObject {
        val r = LaneRig(15, 34, 30, fixed = true, record = true, pass = true)
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        r.runUntil(r.nowMs + 10 * stepMs)                     // ten steps in
        assertTrue(r.laneTagsOpen().size >= 2, "the stretch is drawing: ${r.notes.takeLast(3)}")
        for (a in wm.damage.core.transport.Arm.entries) assertTrue(shown(r, a) != 12, "before the write")
        r.phoneWrite(write, 12)
        r.runUntil(r.nowMs + 2 * stepMs)
        showsUnderTheOwner(r, "mid-stretch")
        r.runUntil(r.nowMs + 30 * stepMs + 400)
        return r.vector("v5-mml-pass")
    }

    private fun passChain(): JsonObject {
        val r = LaneRig(16, 34, 12, fixed = true, record = true, pass = true)
        r.pump()
        val len = 12 * 34 * 1000L / 1024
        val stop = r.nowMs + 20 * len
        while (r.sent.size < 2 && r.nowMs < stop) r.runUntil(r.nowMs + 20)
        // the write lands after the first stretch's last step (RIGHT's body says it drew) and before the PLAY-AFTER's first
        val first = r.sent[0][0].toInt()
        while (r.bodies.none { it[1] == first && it[2] == 0 } && r.nowMs < stop) r.runUntil(r.nowMs + 1)
        assertTrue(r.bodies.any { it[1] == first && it[2] == 0 }, "the first stretch drew its last step: ${r.notes.takeLast(4)}")
        r.phoneWrite(write, 12)
        r.runUntil(r.nowMs + 2 * stepMs)
        showsUnderTheOwner(r, "across the PLAY-AFTER")
        while (r.sent.size < 3 && r.nowMs < stop) r.runUntil(r.nowMs + 20)
        assertTrue(r.sent.size >= 3, "three links within twenty stretches: ${r.notes}")
        r.frozen = true                                       // the third link plays to its end; nothing more goes
        r.runUntil(r.nowMs + 2 * len + 300)
        assertEquals(listOf(0L, 1L, 1L), r.sent.take(3).map { it[3] }, "a PLAY, then two PLAY-AFTERs")
        return r.vector("v5-mml-pass-chain")
    }

    private fun barScope(): JsonObject {
        val t = LaneRig.SCOPE_BAR_T
        val r = LaneRig(17, 34, t, fixed = true, record = true, scope = true, joined = true)
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        r.runUntil(r.nowMs + t * 34 * 1000L / 1024 + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-bar-scope")
    }

    private fun wipe(): JsonObject {
        val r = LaneRig(18, 34, 60, fixed = true, record = true, wipe = true, joined = true, song = listOf(0L to 2, 2_700L to 1, 4_200L to 3, 5_400L to 1, 14_000L to 1))
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        val t = r.tagT.getValue(r.sent[0][0].toInt())
        assertEquals(3, r.tagPics[r.sent[0][0].toInt()], "the program names three lines' records: ${r.notes}")
        r.runUntil(r.nowMs + 10 * stepMs)
        assertTrue(r.wipeShown(), "the first line, from its middle, is wiping")
        r.phoneWrite(Rect(240, 150, 64, 20), 9)                // a phone write between the bar and the line while it wipes: the pass-through shows it
        r.runUntil(r.nowMs + 3 * stepMs)
        assertEquals(null, r.wipeMiss(), "the line heard, as far as it is sung — ${r.notes}")
        r.runUntil(r.nowMs + t * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-wipe")
    }

    private fun wipeChain(): JsonObject {
        val r = LaneRig(19, 34, 60, fixed = true, record = true, wipe = true, song = listOf(0L to 1, 3_200L to 2, 5_000L to 0, 12_900L to 3, 14_500L to 1, 60_000L to 1))
        r.pump()
        val stop = r.nowMs + 40_000
        while (r.sent.size < 3 && r.nowMs < stop) r.runUntil(r.nowMs + 20)
        assertTrue(r.sent.size >= 3, "three links: ${r.notes}")
        r.frozen = true                                       // the third link plays to its end; nothing more goes
        r.runUntil(r.nowMs + 2 * 255 * stepMs + 300)
        assertEquals(listOf(0L, 1L, 1L), r.sent.take(3).map { it[3] }, "a PLAY, then two PLAY-AFTERs")
        return r.vector("v5-mml-wipe-chain")
    }

    /** Stage V1a: Bars alone (8 bars), one stretch of the engine's 255 steps. */
    private fun bars(): JsonObject {
        val r = LaneRig(20, 34, 255, fixed = true, record = true, bars = "Bars")
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        r.runUntil(r.nowMs + 255 * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-bars")
    }

    /** Stage V1a: Mirror bars beside the card's bar (6 bars under the pass-through over their box), one stretch. */
    private fun barsMirror(): JsonObject {
        val r = LaneRig(21, 34, 255, fixed = true, record = true, bars = "Mirror bars", joined = true)
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true
        // MUS-V1aF (review b 4): the stretch ends in the rig's quiet seconds, so bars' j = 0 pose is the far one (u0 = U) — a data
        // shape the fork's fill then checks (Mirror's, about the centre row)
        // (its step 1 is the place heard a little after the PLAY went: every place from 0.2 s before to 0.4 s after has one)
        val set = MusicMotion.BarsSet(LaneRig.STRIP, r.bands, MusicMotion.barsCount(true, false), true)
        val at = r.heard(r.sent[0][2])
        val far = (-200L..400L step 20).minOf { dh -> MusicMotion.barsSegs(set, at + dh, 255, 34 * 1000.0 / 1024) { 0 }.count { it.u0 == set.geo.steps } }
        assertTrue(far > 0, "Mirror's stretch: no bar at the far pose (u0 = U) from the place $at — ${r.notes}")
        r.runUntil(r.nowMs + 255 * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-bars-mirror")
    }

    /** Stage V1a: Bars' chain — a PLAY and two PLAY-AFTERs, an area a link. */
    private fun barsChain(): JsonObject {
        val r = LaneRig(22, 34, 255, fixed = true, record = true, bars = "Bars")
        r.pump()
        val stop = r.nowMs + 60_000
        while (r.sent.size < 3 && r.nowMs < stop) r.runUntil(r.nowMs + 20)
        assertTrue(r.sent.size >= 3, "three links: ${r.notes}")
        r.frozen = true                                       // the third link plays to its end; nothing more goes
        r.runUntil(r.nowMs + 2 * 255 * stepMs + 300)
        assertEquals(listOf(0L, 1L, 1L), r.sent.take(3).map { it[3] }, "a PLAY, then two PLAY-AFTERs")
        assertEquals(3, r.areasWritten().size, "an area a link: ${r.areasWritten()}")
        return r.vector("v5-mml-bars-chain")
    }

    /** MUS-V1aF (D208): the shared set — the lyric line wiping beside the card's bar and 5 bars, one program a stretch (the
     *  line's records, its table and the bars' tables in one area), one stretch. */
    private fun barsWipe(): JsonObject {
        val r = LaneRig(23, 34, 60, fixed = true, record = true, wipe = true, joined = true, bars = "Bars",
            song = listOf(0L to 1, 2_700L to 1, 4_200L to 2, 5_400L to 1, 14_000L to 1))
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        val t = r.tagT.getValue(r.sent[0][0].toInt())
        assertTrue(r.tagPics.getValue(r.sent[0][0].toInt()) >= 2, "the program names the lines' records: ${r.notes}")
        assertTrue(r.notes.any { "a chain starts" in it && "3 lane(s)" in it }, "the line, the card's bar and the bars in one set: ${r.notes}")
        r.runUntil(r.nowMs + 10 * stepMs)
        assertTrue(r.wipeShown(), "the first line, from its middle, is wiping")
        assertEquals(null, r.wipeMiss(), "the line heard, as far as it is sung — ${r.notes}")
        r.runUntil(r.nowMs + t * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-bars-wipe")
    }

    /** Stage V1b (D218): Meter alone — its five tracks (two fills whose width follows a table, the first's track the unlit level
     *  under the bars' box; the mask drawn once at level 0 with the transparency option; two ticks moved by one), one stretch of the engine's 255 steps
     *  over the rig's RMS envelope. MUS-V1bF (review b 1): placed by a seek so that it ends in the rig's silent block (32–40 s) —
     *  what real use makes at every quiet ending: the far-FULL pose (a width falling from 1 + w, a tick moved left from w),
     *  silent fills (drawn wholly left of their rows) and ticks at 0 (wholly outside); `-meter-wipe` keeps the far-empty one. */
    private fun meter(): JsonObject {
        val r = LaneRig(24, 34, 255, fixed = true, record = true, bars = "Meter")
        r.seek(25_000)                                        // the first pump, at 26 s: the stretch's last 2.5 s silent
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        r.runUntil(r.nowMs + 255 * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-meter")
    }

    /** Stage V1b (D218 ruling 4, D208 as built for the bars): the shared set — the lyric line wiping beside the card's bar and the
     *  meter, one program a stretch (the line's records, its table and the meter's four tables in one area), one stretch. */
    private fun meterWipe(): JsonObject {
        val r = LaneRig(25, 34, 60, fixed = true, record = true, wipe = true, joined = true, bars = "Meter",
            song = listOf(0L to 1, 2_700L to 1, 4_200L to 2, 5_400L to 1, 14_000L to 1))
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        val t = r.tagT.getValue(r.sent[0][0].toInt())
        assertTrue(r.tagPics.getValue(r.sent[0][0].toInt()) >= 2, "the program names the lines' records: ${r.notes}")
        assertTrue(r.notes.any { "a chain starts" in it && "3 lane(s)" in it }, "the line, the card's bar and the meter in one set: ${r.notes}")
        r.runUntil(r.nowMs + 10 * stepMs)
        assertTrue(r.wipeShown(), "the first line, from its middle, is wiping")
        assertEquals(null, r.wipeMiss(), "the line heard, as far as it is sung — ${r.notes}")
        r.runUntil(r.nowMs + t * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-meter-wipe")
    }

    /** Stage V1c (D245): Pulse alone — its two tracks on ONE table (the rule on level 0 and the band inside it, each one DRAW of the
     *  1×1 unit at the centre anchors: the band's width, height and level and both tracks' per-lens shift eased together), one
     *  stretch of the engine's 255 steps over the rig's envelope with a beat about every half second, at the rig's disparity. Placed
     *  by a seek as the meter's: the stretch ends in the rig's silent block (32–40 s), the band at rest between beats there. */
    private fun pulse(): JsonObject {
        val r = LaneRig(26, 34, 255, fixed = true, record = true, bars = "Pulse")
        r.seek(25_000)
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        r.runUntil(r.nowMs + 255 * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-pulse")
    }

    /** Stage V1c (D245 ruling 7): the shared set — the lyric line wiping beside the card's bar and Pulse, one program a stretch (the
     *  line's records, its table and Pulse's one table in one area: five tracks), one stretch. */
    private fun pulseWipe(): JsonObject {
        val r = LaneRig(27, 34, 60, fixed = true, record = true, wipe = true, joined = true, bars = "Pulse",
            song = listOf(0L to 1, 2_700L to 1, 4_200L to 2, 5_400L to 1, 14_000L to 1))
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        val t = r.tagT.getValue(r.sent[0][0].toInt())
        assertTrue(r.tagPics.getValue(r.sent[0][0].toInt()) >= 2, "the program names the lines' records: ${r.notes}")
        assertTrue(r.notes.any { "a chain starts" in it && "3 lane(s)" in it }, "the line, the card's bar and Pulse in one set: ${r.notes}")
        r.runUntil(r.nowMs + 10 * stepMs)
        assertTrue(r.wipeShown(), "the first line, from its middle, is wiping")
        assertEquals(null, r.wipeMiss(), "the line heard, as far as it is sung — ${r.notes}")
        r.runUntil(r.nowMs + t * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-pulse-wipe")
    }

    /** Stage V2a: Depth spectrum alone — its three tracks, a band a group, each on its own table (each one DRAW of the 1×1 unit at
     *  the centre anchors over its third of the strip: the band's width, height and level and its per-lens shift eased together),
     *  one stretch of the engine's 255 steps over the rig's band frames at the rig's disparity. The stretch ends in the rig's quiet
     *  seconds (9–11 s of each 20), the bands near rest there: the far-full pose (q0 = 8, the width and level falling). */
    private fun depth(): JsonObject {
        val r = LaneRig(28, 34, 255, fixed = true, record = true, bars = "Depth spectrum")
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        r.runUntil(r.nowMs + 255 * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-depth")
    }

    /** Stage V2a: the shared set — the lyric line wiping beside the card's bar and Depth spectrum, one program a stretch (the
     *  line's records, its table and the three bands' tables in one area: six tracks), one stretch. */
    private fun depthWipe(): JsonObject {
        val r = LaneRig(29, 34, 60, fixed = true, record = true, wipe = true, joined = true, bars = "Depth spectrum",
            song = listOf(0L to 1, 2_700L to 1, 4_200L to 2, 5_400L to 1, 14_000L to 1))
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        val t = r.tagT.getValue(r.sent[0][0].toInt())
        assertTrue(r.tagPics.getValue(r.sent[0][0].toInt()) >= 2, "the program names the lines' records: ${r.notes}")
        assertTrue(r.notes.any { "a chain starts" in it && "3 lane(s)" in it }, "the line, the card's bar and Depth spectrum in one set: ${r.notes}")
        r.runUntil(r.nowMs + 10 * stepMs)
        assertTrue(r.wipeShown(), "the first line, from its middle, is wiping")
        assertEquals(null, r.wipeMiss(), "the line heard, as far as it is sung — ${r.notes}")
        r.runUntil(r.nowMs + t * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-depth-wipe")
    }

    /** The speaker ring alone — its one track: ONE two-axis DRAW of its one record (the rings at the peak's size) at the centre
     *  anchors, the drawn width and height, the level and the per-lens shift eased together on ONE table — one stretch of the
     *  engine's 255 steps over the rig's band frames, at the rig's disparity. Placed by a seek so that the stretch ends in the rig's
     *  quiet frames (29–31 s): the far-FULL pose (the record drawn shrinking from the peak toward the rest). */
    private fun ring(): JsonObject {
        val r = LaneRig(30, 34, 255, fixed = true, record = true, bars = "Speaker ring")
        r.seek(20_500)                                        // the first pump, at 21.5 s: the stretch's last second quiet
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        r.runUntil(r.nowMs + 255 * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-ring")
    }

    /** The shared set — the lyric line wiping beside the card's bar and the speaker ring, one program a stretch (the line's records,
     *  its table, the ring's record and its one table in one area: four tracks), one stretch. */
    private fun ringWipe(): JsonObject {
        val r = LaneRig(31, 34, 60, fixed = true, record = true, wipe = true, joined = true, bars = "Speaker ring",
            song = listOf(0L to 1, 2_700L to 1, 4_200L to 2, 5_400L to 1, 14_000L to 1))
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        val t = r.tagT.getValue(r.sent[0][0].toInt())
        assertTrue(r.tagPics.getValue(r.sent[0][0].toInt()) >= 2, "the program names the lines' records: ${r.notes}")
        assertTrue(r.notes.any { "a chain starts" in it && "3 lane(s)" in it }, "the line, the card's bar and the ring in one set: ${r.notes}")
        r.runUntil(r.nowMs + 10 * stepMs)
        assertTrue(r.wipeShown(), "the first line, from its middle, is wiping")
        assertEquals(null, r.wipeMiss(), "the line heard, as far as it is sung — ${r.notes}")
        r.runUntil(r.nowMs + t * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-ring-wipe")
    }

    /** Rain in tempo alone — its one GLYPHS RAIN track (reveal 0) on ONE table whose E falls back to 0 at each fall's
     *  start (a tooth a fall, `FIRMWARE.md` §5.4: "E may leave 0..4096"; §7.6's head reads E alone), its record, the codes' alphabet
     *  and the area's font of the sixteen glyphs; one stretch of the set's own length (it ends where the rain is drained) over the
     *  rig's envelope with a beat about every half second, at the rig's disparity. Placed by a seek as Pulse's. */
    private fun rain(): JsonObject {
        val r = LaneRig(28, 34, 255, fixed = true, record = true, bars = "Rain in tempo")
        r.seek(25_000)
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        r.runUntil(r.nowMs + 255 * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-rain")
    }

    /** The shared set — the lyric line wiping beside the card's bar and the rain, one program a stretch (the line's
     *  records, its table, the rain's table, record and alphabet and the area's font in one area: four tracks), one stretch. */
    private fun rainWipe(): JsonObject {
        val r = LaneRig(29, 34, 60, fixed = true, record = true, wipe = true, joined = true, bars = "Rain in tempo",
            song = listOf(0L to 1, 2_700L to 1, 4_200L to 2, 5_400L to 1, 14_000L to 1))
        r.pump()
        while (r.sent.isEmpty() && r.nowMs < 5_000) r.runUntil(r.nowMs + 10)
        r.frozen = true                                       // the one stretch plays to its end; no PLAY-AFTER goes
        val t = r.tagT.getValue(r.sent[0][0].toInt())
        assertTrue(r.tagPics.getValue(r.sent[0][0].toInt()) >= 2, "the program names the lines' records: ${r.notes}")
        assertTrue(r.notes.any { "a chain starts" in it && "3 lane(s)" in it }, "the line, the card's bar and the rain in one set: ${r.notes}")
        r.runUntil(r.nowMs + 10 * stepMs)
        assertTrue(r.wipeShown(), "the first line, from its middle, is wiping")
        assertEquals(null, r.wipeMiss(), "the line heard, as far as it is sung — ${r.notes}")
        r.runUntil(r.nowMs + t * stepMs + 400)
        assertEquals(1, r.areasWritten().size, "one area: ${r.notes}")
        return r.vector("v5-mml-rain-wipe")
    }

    private fun ops(v: JsonObject): List<String> = v["steps"]!!.jsonArray.map { it.jsonObject["ops"].toString() }

    @Test
    fun theLanesShapesAreVectorInputsTheBuilderSendsToday() {
        val dump = System.getenv("DAMAGE_MML_DUMP")?.let { Path.of(it).toAbsolutePath() }
        val made = listOf(bar(), chain(), scope(), scopeChain(), pass(), passChain(), barScope(), wipe(), wipeChain(), bars(), barsMirror(), barsChain(), barsWipe(), meter(), meterWipe(), pulse(), pulseWipe(), depth(), depthWipe(), ring(), ringWipe(), rain(), rainWipe())
        for (v in made) assertTrue(v["steps"]!!.jsonArray.size > 10, "${v["name"]}: a vector of its steps")
        if (dump != null) {
            Files.createDirectories(dump)
            for (v in made) {
                val f = dump.resolve("${(v["name"] as kotlinx.serialization.json.JsonPrimitive).content}.json")
                Files.writeString(f, v.toString() + "\n")
                println("MusicLaneVectorsTest: wrote $f (${v["steps"]!!.jsonArray.size} steps)")
            }
            return
        }
        var d: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (d != null && !Files.isDirectory(d.resolve("firmware/vectors"))) d = d.parent
        val dir = d?.resolve("firmware/vectors") ?: fail("firmware/vectors not found")
        for (v in made) {
            val name = (v["name"] as kotlinx.serialization.json.JsonPrimitive).content
            val f = dir.resolve("$name.json")
            assertTrue(Files.exists(f), "$name: no file — DAMAGE_MML_DUMP writes it")
            val file = Json.parseToJsonElement(Files.readString(f)).jsonObject
            assertEquals(ops(v), ops(file), "$name: the inputs the builder sends today differ from the file's — regenerate it and have the fork fill it again")
        }
    }
}
