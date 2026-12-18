package wm.damage.core

import wm.damage.core.motion.Motion
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.motion.ScrollEffects
import wm.damage.core.wire.CfwModes
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.MainLocalCheck
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The `Trails` row in the shell (`FIRMWARE.md` §14.9): on a build reporting DamageCaps bit 20 its change re-makes the
 * window list's pans inside their staging, as a `Scroll effect` change does, now with the decay; on a build without
 * the bit nothing moves — the same staging, the same pan bytes, no re-make. Context for the reader: Adam's own glasses
 * on his own firmware fork; the shell against the PC's model of them; nothing here contacts a device.
 */
class TrailsShellTest {
    private val lists = WindowListShellTest()

    @Test
    fun theTrailsRowReMakesTheWindowListsPansAndWithoutBit20NothingMoves_TR2(): Unit = virtualTest {
        for (bit20 in listOf(true, false)) {
            val r = WindowListShellTest.Rig(features = if (bit20) MainLocalCheck.FEATURES_C5D else 0xdff)
            val what = if (bit20) "bit 20" else "no bit 20"
            try {
                r.up()
                r.open("settings")
                r.windowBound("Settings")
                val ms1 = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
                val before = r.onLoop { ms1.pan(ListStaging.WHOLE, 1).program.bytes.copyOf() }
                assertFalse(r.onLoop { ms1.plays.trails }, "$what: no Trails before the row")
                val switched0 = r.notes("liststage").count { it.startsWith("pans switched") }
                r.shell.updateSettings { it.copy(scrollTrails = true) }
                if (bit20) r.until("$what: the pans switched") { r.notes("liststage").count { it.startsWith("pans switched") } > switched0 }
                r.done("$what: after the row")
                val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
                assertTrue(ms === ms1, "$what: no new staging")
                val pan = r.onLoop { ms.pan(ListStaging.WHOLE, 1).program }
                if (bit20) {
                    assertTrue(r.onLoop { ms.motion?.trails == true && ms.plays.trails }, "$what: the motion and the pans have Trails")
                    assertTrue(pan.tracks.any { it.backdrop is Motion.Backdrop.Decay }, "$what: the re-made pan carries the decay")
                } else {
                    assertFalse(r.onLoop { ms.motion?.trails == true || ms.plays.trails }, "$what: no Trails without the bit")
                    assertTrue(pan.bytes.contentEquals(before), "$what: the pan's bytes as they were")
                    assertTrue(r.notes("liststage").count { it.startsWith("pans switched") } == switched0, "$what: no re-make")
                }
            } finally { r.close() }
        }
    }

    /** Pin: a scrolled document in front at ladder stage 6 (`FIRMWARE.md` §7.11 "A document", §14.9): on a build reporting
     *  bit 20 the row turned on re-makes the document's pans inside their staging with the decay on their one track, on
     *  `docTiming`'s fit with the body's decay term, and the next notch is the glasses'; without the bit nothing moves. */
    @Test
    fun theTrailsRowReMakesADocumentsPansWithTheDecayAndWithoutBit20NothingMoves_TRD(): Unit = virtualTest {
        for (bit20 in listOf(true, false)) {
            val win = DocumentRowsShellTest.DocWin(200)
            val r = WindowListShellTest.Rig(stage = 6, features = if (bit20) MainLocalCheck.FEATURES_C5D else 0x1dff, text = CodeFace(), extra = listOf(win))
                .also { win.tx = it.ct }
            val what = if (bit20) "bit 20" else "no bit 20"
            try {
                r.up()
                r.open("doc")
                r.windowBound("$what: the document")
                val ms1 = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
                val d = assertNotNull(ms1.docShape, "$what: a document's staging")
                val before = r.onLoop { ms1.pan(ListStaging.WHOLE, d.step).program.bytes.copyOf() }
                assertFalse(r.onLoop { ms1.plays.trails }, "$what: no Trails before the row")
                val switched0 = r.notes("liststage").count { it.startsWith("pans switched") }
                r.shell.updateSettings { it.copy(scrollTrails = true) }
                if (bit20) r.until("$what: the pans switched") { r.notes("liststage").count { it.startsWith("pans switched") } > switched0 }
                r.done("$what: after the row")
                val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
                assertTrue(ms === ms1, "$what: no new staging")
                if (bit20) {
                    assertTrue(r.onLoop { ms.motion?.trails == true && ms.plays.trails }, "$what: the motion and the pans have Trails")
                    for (step in listOf(d.step, -d.step)) {
                        val pan = r.onLoop { ms.pan(ListStaging.WHOLE, step).program }
                        assertEquals(1, pan.tracks.size, "$what step $step: one track")
                        assertEquals(10 to 1, (pan.tracks[0].backdrop as? Motion.Backdrop.Decay)?.let { it.f to it.s }, "$what step $step: the re-made pan's track decays")
                    }
                    val fit = r.onLoop { ScrollEffects.docTiming(ms.plays, ms.layout, d, ms.motion!!, ScrollEffects.docGlyphsPerStep(ms.textRows!!, d, d.step), ScrollEffects.docWalkPerStep(ms.textRows!!, d, d.step)) }
                    assertEquals(fit, r.onLoop { ms.period to ms.t }, "$what: the re-made pans' period and T are the document's fit with the decay")
                    lists.notch(r, CfwModes.EV_UPROLL, "$what: the next notch, with the decay")
                } else {
                    assertFalse(r.onLoop { ms.motion?.trails == true || ms.plays.trails }, "$what: no Trails without the bit")
                    assertTrue(r.onLoop { ms.pan(ListStaging.WHOLE, d.step).program.bytes }.contentEquals(before), "$what: the pan's bytes as they were")
                    assertEquals(switched0, r.notes("liststage").count { it.startsWith("pans switched") }, "$what: no re-make")
                }
            } finally { r.close() }
        }
    }

    /** Pin: the `Trails` row's words while Main's staging was made for another effect — at ladder stage 6 the next
     *  staging is on text rows (version 2, trailed), so with Matrix staged on Main and `Scroll effect` set to Depth the
     *  row reads "on", before the re-stage and after it; at stage 5 Depth's pans are version 1 and the row says so. */
    @Test
    fun theTrailsRowReadsWhatTheNextStagingPlaysWhileMainsIsForAnotherEffect_TRF1(): Unit = virtualTest {
        for (stage in listOf(6, 5)) {
            val r = TransitionShellTest.Rig(features = MainLocalCheck.FEATURES_C5D, stage = stage, kib256 = true, nRows = 7, text = CodeFace())
            try {
                r.upAt(352) { it.copy(scrollEffect = ScrollEffect.MATRIX.id, scrollTrails = true) }
                r.until("stage $stage: Matrix staged on Main") { r.onLoop { r.shell.mainBinding.staging?.motion?.effect == ScrollEffect.MATRIX } }
                assertEquals(stage == 6, r.onLoop { r.shell.mainBinding.staging?.textRows != null }, "stage $stage: Main on text rows only at stage 6")
                fun row() = r.onLoop { r.shell.settingsWindowForTest().rowsForTest("Animations", "Scroll").first { it.first == "Trails" }.second }
                val want = if (stage == 6) "on" else "on (not on Main's Depth here)"
                assertEquals("on", row(), "stage $stage: Matrix's own pans are version 2")
                r.shell.updateSettings { it.copy(scrollEffect = ScrollEffect.DEPTH.id) }
                assertEquals(want, row(), "stage $stage: Depth asked, Main's staging still Matrix's")
                r.until("stage $stage: Depth staged on Main") { r.onLoop { r.shell.mainBinding.staging?.motion?.effect == ScrollEffect.DEPTH } }
                assertEquals(want, row(), "stage $stage: Depth staged")
            } finally { r.close() }
        }
    }
}
