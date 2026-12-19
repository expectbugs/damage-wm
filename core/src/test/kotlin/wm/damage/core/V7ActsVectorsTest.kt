package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.motion.TransitionRehearsal
import wm.damage.core.motion.Transitions

/**
 * The `v7-acts` inputs (`FIRMWARE.md` §12.13): the §12 transitions in [EFFECTS] — Melt, Wobble, Fire, Squeeze-pop and
 * Shatter (whose inputs list 0x13fdff alone) — each act both halves at 352 and at 480, as [TransitionRehearsal] plays them on the model: the leaving picture's keyframe, the emblem
 * block (Squeeze-pop's burst), the records, the out PLAY in slot 2, the arriving frame in three mode-3 batches, the
 * PLAY-AFTER of the in half riding the last of them (on time) or sent alone two periods after the out half's step T
 * (late, the out half done), every wake to the in half's LAND. The programs are `Transitions.build`'s, the messages the
 * rehearsal's — no second builder. Inputs only: the fork's runner fills the expectations.
 *
 * `DAMAGE_V7_ACTS=DIR` writes them into DIR (never `firmware/vectors/`); otherwise the committed `v7-acts-*` files, once
 * there are any, must be exactly these inputs.
 */
class V7ActsVectorsTest {
    @Test
    fun theV7ActsInputsAreTheRehearsalsActs_AK1b2b() {
        val vecs = V7Acts.vectors()
        assertEquals(EFFECTS.size * 2 * 2, vecs.size, "each effect at 352 and 480, on time and late")
        for (v in vecs) {
            val name = v["name"]!!.jsonPrimitive.content
            val msgs = v["steps"]!!.jsonArray.flatMap { s -> s.jsonObject["ops"]!!.jsonArray.mapNotNull { it.jsonObject["msg"]?.jsonPrimitive?.content } }
            // §5.5 PLAY is mode 26 sub 0, §7.7 PLAY-AFTER mode 26 sub 8
            assertEquals(1, msgs.count { it.startsWith("1a00") }, "$name: one out PLAY")
            assertEquals(3, msgs.count { it.startsWith("08") }, "$name: the arriving frame in three batches")
            assertEquals(if (name.endsWith("-late")) 1 else 0, msgs.count { it.startsWith("1a08") }, "$name: the PLAY-AFTER alone only when late")
            assertTrue(v["steps"]!!.jsonArray.count { s -> s.jsonObject["ops"]!!.jsonArray.any { "wake" in it.jsonObject } } >= 4, "$name: the wakes")
            assertTrue(v["steps"]!!.jsonArray.all { s -> s.jsonObject["ops"]!!.jsonArray.all { o -> o.jsonObject["tick"]?.jsonPrimitive?.isString != true } }, "$name: every tick a number")
        }
        System.getenv("DAMAGE_V7_ACTS")?.let { dir ->
            val d = Path.of(dir).toAbsolutePath()
            assertTrue(Files.isDirectory(d) && !d.endsWith("vectors"), "DAMAGE_V7_ACTS=$d: a directory, never the vectors'")
            for (v in vecs) Files.writeString(d.resolve("${v["name"]!!.jsonPrimitive.content}.json"), v.toString())
            println("V7ActsVectorsTest: ${vecs.size} v7-acts inputs written to $d")
            return
        }
        var d: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (d != null && !Files.isDirectory(d.resolve("firmware/vectors"))) d = d.parent
        val repo = d?.resolve("firmware/vectors") ?: fail("no firmware/vectors above ${System.getProperty("user.dir")}")
        val committed = Files.list(repo).use { s -> s.filter { it.fileName.toString().startsWith("v7-acts-") }.toList() }
            .associate { it.fileName.toString().removeSuffix(".json") to Json.parseToJsonElement(Files.readString(it)).jsonObject }
        if (committed.isEmpty()) fail("no v7-acts input in $repo: the writer's ${vecs.size} are committed there (DAMAGE_V7_ACTS writes them)")
        assertEquals(vecs.map { it["name"]!!.jsonPrimitive.content }.toSet(), committed.keys, "the committed v7-acts inputs are the writer's")
        for (v in vecs) {
            val name = v["name"]!!.jsonPrimitive.content
            val c = committed.getValue(name)
            for (k in v.keys) if (k != "steps") assertEquals(v[k], c[k], "$name: its \"$k\"")
            val mine = v["steps"]!!.jsonArray; val theirs = c["steps"]!!.jsonArray
            assertEquals(mine.size, theirs.size, "$name: its steps")
            for (i in mine.indices) assertEquals(mine[i].jsonObject["ops"], theirs[i].jsonObject["ops"], "$name step $i: its inputs")
        }
    }

    companion object {
        val EFFECTS = listOf(Transitions.Effect.MELT, Transitions.Effect.WOBBLE, Transitions.Effect.FIRE, Transitions.Effect.SQUEEZEPOP, Transitions.Effect.SHATTER)
    }
}

/** The writer of the `v7-acts` inputs ([V7ActsVectorsTest]). */
object V7Acts {
    /** The sets a v7 input is answered at (`ConformanceVectorTest`'s `V7_INPUT_SETS`); Fire's BURN those with bit 16;
     *  Shatter's model 3 the build with the fall alone (`V7_FALL_SETS`, §12.10), the word its rehearsal plays at. */
    private val INPUT_SETS = listOf(0xFDFF, 0x1FDFF, 0x11FDFF, 0x13FDFF, 0x3FDFF)
    private val BURN_SETS = listOf(0x1FDFF, 0x11FDFF, 0x13FDFF, 0x3FDFF)
    private val FALL_SETS = listOf(TransitionRehearsal.C5F_FEATURES)
    /** The late form: the PLAY-AFTER two periods after the out half's step T, as `TransitionsTest`'s rehearsal of the four. */
    private const val LATE_BY = 2

    fun vectors(): List<JsonObject> = V7ActsVectorsTest.EFFECTS.flatMap { e ->
        listOf(352, 480).flatMap { h -> listOf(-1, LATE_BY).map { late -> act(e, h, late) } }
    }

    private fun act(e: Transitions.Effect, h: Int, late: Int): JsonObject {
        val name = "v7-acts-${e.id}-$h" + if (late >= 0) "-late" else ""
        val timing = Transitions.timingFor(e, 450, 0, Rect(0, 0, Geometry.PANEL_W, h))
        val steps = ArrayList<MutableList<JsonElement>>()
        steps += mutableListOf(op("tick", 1000), op("lease", "acquire"), op("cachesize", TransitionRehearsal.CACHE_KIB),
            op("flags", TransitionRehearsal.FLAGS), op("page", true))
        var first = true
        val fall = e.needs and wm.damage.core.wire.DamageMsg.FEATURE_FALL != 0
        val plan = TransitionRehearsal.Plan(e, false, h, timing, batches = 3, lateBy = late).let { if (fall) it.copy(features = TransitionRehearsal.C5F_FEATURES) else it }
        val r = TransitionRehearsal.play(plan, oldScreen(), newScreen()) { now, m ->
            val o = if (m == null) op("wake", true) else op("msg", m.joinToString("") { "%02x".format(it) })
            if (first) { steps[0] += o; first = false } else steps += mutableListOf(op("tick", now), o)
        }
        if (r.failures.isNotEmpty()) throw AssertionError("$name: the rehearsal's act: ${r.failures}")
        // every engine message (a PLAY, a PLAY-AFTER — alone or riding the frame's last batch) is meant to be taken and to
        // move the picture by the act's end
        val last = steps.size - 1
        val intent = ArrayList<JsonElement>()
        fun msg(o: JsonElement) = (o as JsonObject)["msg"]?.jsonPrimitive?.content
        val lastBatch = steps.indexOfLast { s -> s.any { msg(it)?.startsWith("08") == true } }
        steps.forEachIndexed { i, ops -> ops.forEachIndexed { j, o ->
            val m = msg(o) ?: return@forEachIndexed
            if (m.startsWith("1a") || m.startsWith("1b") || (late < 0 && i == lastBatch && m.startsWith("08"))) intent += JsonObject(mapOf("step" to JsonPrimitive(i), "op" to JsonPrimitive(j), "code" to JsonPrimitive(0), "to" to JsonPrimitive(last)))
        } }
        return JsonObject(linkedMapOf(
            "name" to JsonPrimitive(name),
            "steps" to JsonArray(steps.map { JsonObject(mapOf("ops" to JsonArray(it))) }),
            "contract" to JsonPrimitive(2), "start" to JsonPrimitive("zero"), "panel" to JsonPrimitive(true),
            "features" to JsonArray((if (fall) FALL_SETS else if (e.needs and wm.damage.core.wire.DamageMsg.FEATURE_BURN != 0) BURN_SETS else INPUT_SETS).map { JsonPrimitive(it) }),
            // the on-time and late acts are two wake schedules of one act: they end alike (§7.13)
            "pair" to JsonPrimitive("v7-acts-${e.id}-$h"),
            "intent" to JsonArray(intent)))
    }

    private fun op(k: String, v: Any): JsonElement = JsonObject(mapOf(k to when (v) {
        is Number -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) }))

    /** A leaving screen: rows of text-like bars and a box (`TransitionsTest`'s). */
    private fun oldScreen(): Gray8 = Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { g ->
        for (r in 0 until 14) g.fillRect(Rect(32, 40 + r * 32, 400 + (r * 37) % 160, 22), ((r % 12) + 4) * 17)
        g.fillRect(Rect(24, 200, 592, 64), 2 * 17)
        g.fillRect(Rect(612, 34, 6, 300), 9 * 17)
    }

    /** An arriving screen: a grid of boxes at many levels (`TransitionsTest`'s). */
    private fun newScreen(): Gray8 = Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { g ->
        for (j in 0 until 7) for (i in 0 until 9) g.fillRect(Rect(16 + i * 68, 24 + j * 64, 56, 48), (((i + 2 * j) % 15) + 1) * 17)
    }
}
