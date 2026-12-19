package wm.damage.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Build C4 stage K4b (`FIRMWARE.md` §8.9 "A window's list on text rows", §8.10): a window's list on text rows as glasses list 1 —
 * its pans for Depth and for Scramble with both wraps, a changed row's records written in place and then a notch on the
 * programs staged before it ([ShipVectors.rowsListActs]) — as v6 conformance-vector INPUTS: each act plays on the firmware
 * model with no refusal, both lenses ending on the rig's shadow, every pan whole on RIGHT; each captured vector lists the
 * feature sets that have ROWS and carries no expectation (the fork's runner fills them; none is edited by hand). With
 * `DAMAGE_SHIP_DUMP=DIR` the inputs are written into DIR, never into `firmware/vectors/`. Context for the reader: Adam's own
 * glasses on his own firmware fork; nothing here contacts a device.
 */
class ShipRowsListTest {

    @Test
    fun aWindowsListOnTextRowsPlaysOnTheModelAndIsInputsOnly_K4b(): Unit = runBlocking {
        val acts = ShipVectors.rowsListActs()
        assertTrue(acts.isNotEmpty() && acts.all { it in ShipVectors.acts() }, "stage 6's list-1 acts are among X3D's compared acts")
        record(acts, "K4b")
    }

    /** C4 K4dG (D148): the same list and script under Matrix ([ShipVectors.rowsListMatrixActs]), among X3D's compared acts
     *  since the fork's runner filled it. */
    @Test
    fun aWindowsListUnderMatrixPlaysOnTheModelAndIsInputsOnly_K4dG(): Unit = runBlocking {
        val acts = ShipVectors.rowsListMatrixActs()
        assertTrue(acts.isNotEmpty() && acts.all { it in ShipVectors.acts() }, "the list's Matrix act is among X3D's compared acts")
        record(acts, "K4dG")
    }

    private suspend fun record(acts: List<ShipVectors.ListSpec>, part: String) {
        val dump = System.getenv("DAMAGE_SHIP_DUMP")?.let { Path.of(it).toAbsolutePath() }?.also { Files.createDirectories(it) }
        val lines = ArrayList<String>()
        for (spec in acts) {
            val got = ShipVectors.captureAct(spec)
            val vec = got.vector
            assertEquals(JsonArray(listOf(JsonPrimitive(0x3dff), JsonPrimitive(0x11fdff), JsonPrimitive(0x13fdff))), vec["features"], "${spec.name}: a v6 vector lists the builds that have ROWS and answer alike (§8.10)")
            val steps = vec["steps"]!!.jsonArray
            assertTrue(steps.all { (it.jsonObject["expect"] as? JsonObject)?.isEmpty() ?: true }, "${spec.name}: inputs only — no expectation")
            lines += "${spec.name}: ${steps.size} steps, ${ShipVectors.format(vec).length} B; ${got.owed.joinToString(" | ")}"
            dump?.let { d -> Files.writeString(d.resolve("${spec.name}.json"), ShipVectors.format(vec)) }
        }
        println("$part ship inputs (the model; ${if (dump != null) "written to $dump" else "not written"}):\n" + lines.joinToString("\n"))
    }
}
