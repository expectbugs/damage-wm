package wm.damage.core

import wm.damage.core.motion.Motion
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.MainLocalCheck
import kotlin.test.Test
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
}
