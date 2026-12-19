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
 * Build C4 stage K4c (`FIRMWARE.md` §8.9 "Resident lists", "A long list"; §8.10): the two sequences window lists resident in the cache
 * first send — a return to a resident list, bound with no write of its bytes, and a long list's window moved by LIST
 * ([ShipVectors.residentActs]) — as v6 conformance-vector INPUTS, on [ShipRowsListTest]'s terms: each act plays on the
 * firmware model with no refusal and both lenses on the rig's shadow; each vector lists the feature sets that have ROWS and
 * carries no expectation (the fork's runner fills them). With `DAMAGE_SHIP_DUMP=DIR` the inputs are written into DIR, never
 * into `firmware/vectors/`. Context for the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device.
 */
class ShipRowsResidentTest {

    @Test
    fun aReturnAndAWindowsMovePlayOnTheModelAndAreInputsOnly_K4c(): Unit = runBlocking {
        val dump = System.getenv("DAMAGE_SHIP_DUMP")?.let { Path.of(it).toAbsolutePath() }?.also { Files.createDirectories(it) }
        val acts = ShipVectors.residentActs()
        assertTrue(acts.isNotEmpty() && acts.all { it in ShipVectors.acts() }, "K4c's acts are among X3D's compared acts")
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
        println("K4c ship inputs (the model; ${if (dump != null) "written to $dump" else "not written"}):\n" + lines.joinToString("\n"))
    }
}
