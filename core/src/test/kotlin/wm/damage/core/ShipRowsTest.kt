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
 * Build C4 stage K3c (D46 item 10; `FIRMWARE.md` §8.10): stage 6's ship acts — Main on text rows, played by the shell
 * itself at ladder stage 6 on a bit-12 build ([ShipVectors.rowsActs]) — are v6 conformance-vector INPUTS: each act plays
 * on the firmware model with no refusal, both lenses ending on the rig's shadow, every pan whole on RIGHT; each captured
 * vector carries the C4 builds' bits and no expectation (the fork's runner fills them; none is edited by hand; the committed
 * files are the filled ones, which X3D compares). With `DAMAGE_SHIP_DUMP=DIR` the inputs are written into DIR. Context for the reader:
 * Adam's own glasses on his own firmware fork; nothing here contacts a device.
 */
class ShipRowsTest {

    @Test
    fun theStageSixActsPlayOnTheModelAndAreInputsOnly_K3c(): Unit = runBlocking {
        val dump = System.getenv("DAMAGE_SHIP_DUMP")?.let { Path.of(it).toAbsolutePath() }?.also { Files.createDirectories(it) }
        val acts = ShipVectors.rowsActs()
        assertTrue(acts.isNotEmpty() && acts.all { it in ShipVectors.acts() }, "stage 6's acts are among X3D's compared acts")
        val lines = ArrayList<String>()
        for (spec in acts) {
            val got = ShipVectors.captureAct(spec)
            val vec = got.vector
            assertEquals(JsonArray(listOf(JsonPrimitive(0x3dff), JsonPrimitive(0x11fdff), JsonPrimitive(0x13fdff))), vec["features"], "${spec.name}: a v6 vector lists the builds that have ROWS and answer alike (§8.10)")
            val steps = vec["steps"]!!.jsonArray
            assertTrue(steps.all { (it.jsonObject["expect"] as? JsonObject)?.isEmpty() ?: true }, "${spec.name}: inputs only — no expectation")
            lines += "${spec.name}: ${steps.size} steps; ${got.owed.joinToString(" | ")}"
            dump?.let { d -> Files.writeString(d.resolve("${spec.name}.json"), ShipVectors.format(vec)) }
        }
        println("K3c ship inputs (the model; ${if (dump != null) "written to $dump" else "not written"}):\n" + lines.joinToString("\n"))
    }
}
