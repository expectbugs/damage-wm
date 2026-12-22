package wm.damage.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm

/**
 * `FIRMWARE.md` §9: the conformance vectors in `firmware/vectors/` through the Kotlin
 * simulator. The same files run through the firmware's C on the PC (the fork's
 * `host/run_vectors.py`), which wrote their expectations; v1 is the installed firmware,
 * so a mismatch here is a finding about the simulator or the docs — never "update the
 * expectation to match". Inputs come from `firmware/make_vectors.py`. The v2 set (§4,
 * contract 2) adds the control ops `flags` and `cachesize` and compares the refusal
 * record (fields 23–25) and the status register after every step.
 *
 * **Not filled** (build C1's decisions, §B): a step whose `expect` is absent or empty has not been
 * answered by the C yet — `make_vectors.py` writes inputs only, and keeps the C's answers only for a
 * prefix of steps whose inputs did not change. Such a step is reported by name, with a count, in the
 * test's output: it is neither a mismatch nor a pass. In the repo's own `firmware/vectors/` it fails the normal
 * path's test (build C1's ruling R1.21: the C answers a vector before it is committed); a set named by
 * `DAMAGE_VECTOR_DIR` keeps the report only. A vector none
 * of whose steps is filled is not run at all (its ops may be ones this simulator does not model yet); a
 * vector filled in part runs every op and compares its filled steps, which must come first — a filled
 * step after a not-filled one is an answer to a different input, and that is a problem.
 *
 * **C1** (`FIRMWARE.md` §5.10, build C1's decisions A.3): a vector's `features` key is the DamageCaps features of the
 * build it is for (0x1ff: the engine and the riders); `{"wake": true}` is one engine wake at the clock the last `tick`
 * op set, and that clock IS the OS tick the engine reads. Such a vector's filled steps carry three expectations more:
 * `N` (RIGHT's notify-114 bodies sent during the step, in send order, hex, fields 9 and 11 dropped — a varint's length
 * varies), `W` (each lens's planned wait after the step: OS ticks, −1 for none, 0 for "a step is due now") and `G`
 * (field 17 per lens). A missing one is a comparison silently skipped, so it is a problem, as `ref` is. Engine vectors
 * have no self-test form (a step presents nothing, and mode 26 in a step is refused); mode 25 runs live there, as 12
 * and 19 do.
 *
 * **C2** (`FIRMWARE.md` §6.10, §9; the lead's decisions on the build spec B.2 and B.7): `features` may be a list of the
 * builds a vector answers alike on, and the model runs it at each, against the one set of expectations; the op
 * `{"input": [devType, eventId, value]}` (with `"only": "L"`, LEFT alone) runs the record through each lens's input
 * hook, and `{"page": on}` says whether the EvenHub page is in front; `N` carries notify-115 bodies too, in send order
 * with the 114s, fields 15 and 16 dropped; a step of a vector every one of whose builds has bit 10 carries `K` (`{L, R}`:
 * the stock dispatcher's calls in the step), and a missing one is a problem. Such a vector has no self-test form.
 */
class ConformanceVectorTest {

    private fun vectorDir(): Path {
        // `DAMAGE_VECTOR_DIR` points this whole class at another set — the differential fuzz
        // (`firmware/fuzz_vectors.py`, `HANDOFF.md` §64.1). It is the same comparison, panel CRCs
        // and refusal records included, over sequences nobody wrote down. Loud, so a set left in
        // the environment can never be mistaken for the repo's own.
        System.getenv("DAMAGE_VECTOR_DIR")?.let { override ->
            val d = Path.of(override).toAbsolutePath()
            if (!Files.isDirectory(d)) fail("DAMAGE_VECTOR_DIR=$override is not a directory")
            println("ConformanceVectorTest: DAMAGE_VECTOR_DIR=$d — the repo's own vectors are NOT being checked")
            return d
        }
        return repoVectorDir() ?: fail("firmware/vectors not found above ${System.getProperty("user.dir")}")
    }

    /** The repo's own `firmware/vectors/`, found above the working directory; null when there is none. */
    private fun repoVectorDir(): Path? {
        var d: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (d != null) {
            val v = d.resolve("firmware/vectors")
            if (Files.isDirectory(v)) return v
            d = d.parent
        }
        return null
    }

    /** Build C1's ruling R1.21: a step with no expectation in the repo's own `firmware/vectors/` fails the test — the
     *  C answers a vector before it is committed there (the fork's `host/run_vectors.py --write`). Another set
     *  ([dir] named by `DAMAGE_VECTOR_DIR`: the fuzz, a stage's inputs) keeps the not-filled report only. Each
     *  not-filled vector of [out], with its steps, becomes a problem when [dir] is [repo]. */
    private fun notFilledFailsInTheRepo(dir: Path, repo: Path?, out: Outcome) {
        if (repo == null || !Files.isSameFile(dir, repo)) return
        // build C3's exceptions for inputs committed before the fork's runner filled them — the `v5-*` set (ended with
        // X2D's phase 2), stage X3D's `v5-ship-*` and `v5-x3-hint` (ended with X3D's comparison), stage X3T's Encode
        // and Matrix ship vectors (ended with X5T's comparison), APK 0.83 stage SV's scroll and notice ship vectors (ended
        // with SV's comparison), C3 stage SVR's ring-list ship vectors with the act the fast-path fit's merge wrote
        // again (ended with SVR's comparison, X8T), C3 stage SV2's ship acts of Crush, Flip and the new Matrix with the
        // acts MX2 and X1MX2 moved (ended with SV2's comparison, X9T) and C3 stage SV3's one exception for two stages —
        // the ship acts K1-2 stage 1 moved, C3 stage X2MX2's Warp, Flip and Encode acts and its new Crush act, and SV3's
        // new act (ended with SV3's comparison, X10T), Music's stage L's two lane shapes and K1-2 stage 4f's list-1 acts
        // with the four ring-tap acts it wrote again (both ended with K1-2 stage 4h's comparison), and C3 stage DW-3's for
        // the app switcher's acts with the acts DW-3 and DW-3h wrote again (ended with DW-3h's comparison), C3 stage
        // OM-V's for every ship act written again after OM-1 (ended with OM-V's comparison), C3 stage DM-2a's for its
        // two new files, `v5-dm-rain-fire` and Main's Matrix ship act (ended with DM-2aV's comparison), and C3 stage
        // DM-2b's for its two new files, `v5-dm-cells-fire` and Main's Scramble ship act (ended with DM-2bL's comparison),
        // C3 stage TXB's for its one new file, `v5-txb-bench` (ended with TXBL's comparison), C3 stage LO-1F's for
        // the twelve ship acts LO-1 moved (ended with LO-1L's comparison), Music stage L2's for its five lane files (ended
        // with the fork's fill, stage L2Z), Music stage W's for its two (the same, at WF), Music stage V1a's for its four
        // (the same, at its postfill), Music stage V1b's for its two (the same, at its postfill), stage SHIP-P6c's for
        // the 14 ship acts POP P6c's `Claude` category moved (the same, at its postfill), Music stage V1c's for its two
        // (the same, at its postfill; written again at V1cG and V1cH, the same at its second and third postfills) and
        // stage POP-P7w's for the ten ship acts its `Popover width` rows moved (the same, at its postfill) — are gone: every unfilled file
        // in the repo fails like any other (stage AK1b-1's, for BURN's six inputs, ended with their fill).
        for (n in out.notFilled)
            out.problems += "$n: not filled — a step in firmware/vectors/ with no expectation fails the test (ruling R1.21)"
    }

    private fun vectorFiles(dir: Path): List<Path> =
        Files.list(dir).use { s -> s.filter { it.toString().endsWith(".json") }.sorted().toList() }

    /** What one runner made of a set: the disagreements, the steps not filled yet (one entry per vector),
     *  the vectors it ran a step of, and how many lens-steps it compared. */
    private class Outcome {
        val problems = ArrayList<String>()
        val notFilled = ArrayList<String>()
        val ran = HashSet<String>()
        var compared = 0
    }

    private fun filled(step: JsonObject) = (step["expect"] as? JsonObject)?.isNotEmpty() == true

    /** The number of leading filled steps. Records the vector in [Outcome.notFilled] when any step is not
     *  filled, and a problem for every filled step that comes after a not-filled one. */
    private fun filledPrefix(name: String, steps: JsonArray, out: Outcome): Int {
        val isFilled = steps.map { filled(it.jsonObject) }
        val prefix = isFilled.indexOf(false).let { if (it < 0) isFilled.size else it }
        if (prefix < isFilled.size) {
            out.notFilled += if (isFilled.none { it }) "$name (all ${isFilled.size} steps)"
                             else "$name (steps $prefix..${isFilled.size - 1} of ${isFilled.size})"
            val late = (prefix until isFilled.size).filter { isFilled[it] }
            if (late.isNotEmpty()) out.problems += "$name: step(s) $late carry an expectation after not-filled step $prefix — an answer to a different input"
        }
        return prefix
    }

    private fun report(form: String, out: Outcome) {
        if (out.notFilled.isNotEmpty())
            println("ConformanceVectorTest ($form): ${out.notFilled.size} vector(s) NOT FILLED — not compared, not a pass " +
                    "(the fork's host/run_vectors.py --write answers them): ${out.notFilled.joinToString("; ")}")
        println("ConformanceVectorTest ($form): ${out.ran.size} vector(s) run, ${out.compared} lens-step(s) compared, ${out.notFilled.size} not filled")
    }

    private fun runNormal(files: List<Path>, featuresOverride: Int? = null): Outcome {
        val out = Outcome()
        for (f in files) {
            val vec = Json.parseToJsonElement(Files.readString(f)).jsonObject
            val name = vec["name"]!!.jsonPrimitive.content
            val steps = vec["steps"]!!.jsonArray
            val prefix = filledPrefix(name, steps, out)
            if (prefix == 0) continue
            val contract = vec["contract"]?.jsonPrimitive?.int ?: 1
            val sets = featureSets(vec)
            if (featuresOverride != null && sets != null) continue      // the override is for vectors written without one
            out.ran += name
            val c2Vector = sets != null && sets.all { it and BIND_FEATURE != 0 }
            for (features in sets ?: listOf(featuresOverride)) for (arm in Arm.entries) {
                val lens = if (arm == Arm.LEFT) "L" else "R"
                // one name per run: a vector run at two builds says which one disagreed
                val name = if ((sets?.size ?: 0) > 1) "$name@0x${features!!.toString(16)}" else name
                val sim = newSim(contract, features)
                var now = 0L
                steps.forEachIndexed { i, stepEl ->
                    val step = stepEl.jsonObject
                    val rcs = ArrayList<Int>()
                    for (opEl in step["ops"]!!.jsonArray)
                        now = runOp(sim, arm, opEl.jsonObject, now, rcs) ?: run { out.problems += "$name step $i: unknown op $opEl"; return@forEachIndexed }
                    val sent = sim.conformanceSent(arm)              // taken every step, so a step's bodies are its own
                    val stockCalls = sim.conformanceStockCalls(arm)
                    val posts = sim.conformancePosts(arm)            // §8.10 (C4) `B`: taken every step too
                    if (i >= prefix) return@forEachIndexed       // not filled: its ops ran (the state carries on), nothing compared
                    val expect = step["expect"]!!.jsonObject
                    val want = expect[lens]!!.jsonPrimitive.content
                    val got = "%08x".format(sim.shadowCrc32(arm))
                    if (want != got) out.problems += "$name step $i lens $lens: shadow crc $got, the C gives $want"
                    val wantRc = expect["rc"]!!.jsonObject[lens]!!.jsonArray.map { it.jsonPrimitive.int }
                    if (wantRc != rcs) out.problems += "$name step $i lens $lens: return codes $rcs, the C gives $wantRc"
                    // contract 2 vectors carry the refusal record on every step: a missing one is a
                    // comparison silently skipped, not a pass (2026-09-15 review)
                    val wantRef = expect["ref"]?.jsonObject?.get(lens)?.jsonArray?.map { it.jsonPrimitive.int }
                    if (wantRef == null && contract >= 2) out.problems += "$name step $i lens $lens: no refusal record expectation on a contract-2 vector"
                    if (vec["panel"] != null && expect["P"] == null) out.problems += "$name step $i lens $lens: the vector is marked panel but carries no panel expectation"
                    wantRef?.let {
                        val gotRef = sim.refusalRecord(arm)
                        if (it != gotRef) out.problems += "$name step $i lens $lens: refusal record $gotRef, the C gives $it"
                    }
                    // `FIRMWARE.md` §9: a vector marked "panel" is compared on what the LENS SHOWS as
                    // well — a partial refresh (mode 24) transfers only its own rows, so a hint that
                    // misses a changed row differs here while the shadow agrees (2026-09-15, the second
                    // Phase 2 review)
                    if (vec["panel"] != null) {
                        // this lens's key, not just the object: a missing one compared nothing and
                        // said nothing, the shape `ref` was already guarded against (the third review)
                        val wantPanel = expect["P"]?.jsonObject?.get(lens)?.jsonPrimitive?.content
                        if (wantPanel == null) out.problems += "$name step $i lens $lens: no panel expectation for this lens"
                        else {
                            val gotPanel = "%08x".format(sim.panelCrc32(arm))
                            if (wantPanel != gotPanel) out.problems += "$name step $i lens $lens: panel crc $gotPanel, the C gives $wantPanel"
                        }
                    }
                    if (sets != null) compareC1(name, i, arm, lens, expect, sim, now, sent, out)   // the vector's own key, not the override
                    // §8.10 (C4): `B` {L, R}, the levels the lens posted during the step, in order. READING: a step without
                    // the key posted none — no v1–v5 vector sends a PULSE, so the model posting there is a finding too
                    val wantB = expect["B"]?.jsonObject?.get(lens)?.jsonArray?.map { it.jsonPrimitive.int } ?: emptyList()
                    if (wantB != posts) out.problems += "$name step $i lens $lens: posted levels $posts, the C gives $wantB"
                    // §6.10 (C2): the stock dispatcher's calls in the step
                    val wantK = expect["K"]?.jsonObject?.get(lens)?.jsonPrimitive?.int
                    if (wantK == null) { if (c2Vector) out.problems += "$name step $i lens $lens: no stock-call (K) expectation on a C2 vector" }
                    else if (wantK != stockCalls) out.problems += "$name step $i lens $lens: stock calls $stockCalls, the C gives $wantK"
                    out.compared++
                }
            }
        }
        return out
    }

    /** A vector's `features`: absent (null), one set, or (C2, §9) a list of the sets it answers alike on. */
    private fun featureSets(vec: JsonObject): List<Int>? = when (val f = vec["features"]) {
        null -> null
        is JsonArray -> f.map { it.jsonPrimitive.int }
        else -> listOf(f.jsonPrimitive.int)
    }

    /** One op of a step on [arm]'s lens; the clock after it, or null for an op this runner does not know. */
    private fun runOp(sim: GlassFirmwareSim, arm: Arm, op: JsonObject, now: Long, rcs: MutableList<Int>): Long? {
        when {
            "tick" in op -> return op["tick"]!!.jsonPrimitive.long
            "lease" in op -> sim.conformanceLease(arm, op["lease"]!!.jsonPrimitive.content == "acquire", now)
            "msg" in op -> rcs += if (sim.conformanceMessage(arm, hex(op["msg"]!!.jsonPrimitive.content), now)) 0 else -1
            "flags" in op -> sim.conformanceControl(arm, wm.damage.core.wire.DamageMsg.OP_FLAGS_SET, op["flags"]!!.jsonPrimitive.int, now)
            "cachesize" in op -> sim.conformanceControl(arm, wm.damage.core.wire.DamageMsg.OP_CACHE_SIZE, op["cachesize"]!!.jsonPrimitive.int, now)
            // `FIRMWARE.md` §9: the stock compositor's own repaint, the event each harness issues for itself after a
            // release point
            "stock" in op -> sim.stockRepaint(arm, now)
            "wake" in op -> sim.conformanceWake(arm, now)          // §5.10
            // §8.10 (C4): both lenses' stock brightness byte (0..255), nothing posted
            "brightness" in op -> sim.conformanceBrightness(op["brightness"]!!.jsonPrimitive.int.also { if (it !in 0..255) return null })
            // §6.10 (C2): the record through the input hook — on LEFT alone with "only": "L" (RIGHT's answer dropped)
            "input" in op -> {
                val only = op["only"]?.jsonPrimitive?.content
                if (only != null && only != "L") return null
                val r = op["input"]!!.jsonArray.map { it.jsonPrimitive.long }
                if (only == null || arm == Arm.LEFT) sim.conformanceInput(arm, r[0].toInt(), r[1], r[2], now)
            }
            "page" in op -> sim.conformancePage(arm, pageOn(op["page"]!!.jsonPrimitive) ?: return null)
            else -> return null
        }
        return now
    }

    /** §6.10's `{"page": on}`: whether the EvenHub page is in front — true, or the build spec's spelling "evenhub";
     *  false, or "stock", a stock page. Null: neither. */
    private fun pageOn(p: JsonPrimitive): Boolean? = p.booleanOrNull ?: when (p.content) { "evenhub" -> true; "stock" -> false; else -> null }

    private fun newSim(contract: Int, features: Int?) = GlassFirmwareSim().also {
        it.damageContract = contract
        it.damageFeatures = features
        it.clockIsOsTick = true           // §5.10: the `tick` op's value is the OS tick
    }

    /** C1's three expectations (decision A.3) on a filled step of a vector that carries `features`. */
    private fun compareC1(name: String, i: Int, arm: Arm, lens: String, expect: JsonObject, sim: GlassFirmwareSim, now: Long,
                          sent: List<Pair<Int, ByteArray>>, out: Outcome) {
        val gotW = sim.conformancePlan(arm, now)
        val wantW = expect["W"]?.jsonObject?.get(lens)?.jsonPrimitive?.long
        if (wantW == null) out.problems += "$name step $i lens $lens: no planned-wait (W) expectation on a C1 vector"
        else if (wantW != gotW) out.problems += "$name step $i lens $lens: planned wait $gotW, the C gives $wantW"
        val gotG = sim.conformanceGen(arm)
        val wantG = expect["G"]?.jsonObject?.get(lens)?.jsonPrimitive?.long
        if (wantG == null) out.problems += "$name step $i lens $lens: no field-17 (G) expectation on a C1 vector"
        else if (wantG != gotG) out.problems += "$name step $i lens $lens: field 17 is $gotG, the C gives $wantG"
        if (arm == Arm.LEFT) {
            if (sent.isNotEmpty()) out.problems += "$name step $i: LEFT sent ${sent.size} notify bodies (only RIGHT can send)"
            return
        }
        val wantN = (expect["N"] as? JsonArray)?.map { it.jsonPrimitive.content }
        val gotN = sent.map { (field, body) -> maskedHex(field, body) }
        if (wantN == null) out.problems += "$name step $i: no notify (N) expectation on a C1 vector"
        else if (wantN != gotN) out.problems += "$name step $i: notify bodies $gotN, the C gives $wantN"
    }

    /** Decision A.3's mask: fields 9 (µs) and 11 (uptime) dropped from a 114 body before hex; C2 (§6.10): fields 15
     *  (uptime) and 16 (µs) from a 115 body. READING: `N` lists both kinds as plain hex, in send order, with no mark of
     *  which field a body came in (§6.10 names none). */
    private fun maskedHex(field: Int, body: ByteArray): String {
        val drop = if (field == GlassFirmwareSim.APPLIED_FIELD) setOf(15, 16) else setOf(9, 11)
        return wm.damage.core.wire.Pb.fields(body).filter { it.field !in drop }
            .joinToString("") { f -> val b = if (f.bytes != null) wm.damage.core.wire.Pb.l(f.field, f.bytes!!) else wm.damage.core.wire.Pb.v(f.field, f.varint!!)
                                     b.joinToString("") { "%02x".format(it) } }
    }

    /** Whether a message is or carries mode 26 (a batch's sub-message): an engine vector has no self-test form. */
    private fun carries26(m: ByteArray): Boolean {
        if (m.isEmpty()) return false
        if ((m[0].toInt() and 0x7F) == 26) return true
        if ((m[0].toInt() and 0x7F) != 8 || m.size < 2) return false
        var pos = 2
        repeat(m[1].toInt() and 0xFF) {
            if (pos + 3 > m.size) return false
            val len = (m[pos].toInt() and 0xFF) or ((m[pos + 1].toInt() and 0xFF) shl 8)
            if ((m[pos + 2].toInt() and 0x7F) == 26) return true
            pos += 2 + len
        }
        return false
    }

    /** `FIRMWARE.md` §3, the self-test: the drawing vectors through mode 16 give the normal
     *  path's CRC, return code and refusal record at every step, with the live shadow untouched —
     *  the fork's `host/run_self_test.py` proves the same of the C, so all four paths agree. As
     *  there, a cache write (mode 12 or 19) goes to the live cache the steps read, the control
     *  ops run before the begin, and a vector that releases the lease has no self-test form. */
    private fun runSelfTest(files: List<Path>): Outcome {
        val zeroCrc = "%08x".format(java.util.zip.CRC32().also { it.update(ByteArray(320 * 480)) }.value)
        val out = Outcome()
        val unfilled = HashSet<String>()
        val engine = HashSet<String>()
        // a vector with a `stock` op has no self-test form whether or not it releases the lease (C2's meeting,
        // 2026-11-18: `v4-local` — a `stock` op and no release — was passed over below and then flagged by the closing
        // check, which had excused the earlier `stock` vectors only because each of them also releases)
        val noForm = HashSet<String>()
        for (f in files) {
            val vec = Json.parseToJsonElement(Files.readString(f)).jsonObject
            val name = vec["name"]!!.jsonPrimitive.content
            val steps = vec["steps"]!!.jsonArray
            val prefix = filledPrefix(name, steps, out)
            if (prefix == 0) { unfilled += name; continue }
            if (name == "v1-lease") continue      // the lapse inside it refuses the step itself: no self-test form
            val ops = steps.flatMap { it.jsonObject["ops"]!!.jsonArray.map { o -> o.jsonObject } }
            if (ops.any { "lease" in it && it["lease"]!!.jsonPrimitive.content != "acquire" }) continue
            if (ops.any { "stock" in it }) { noForm += name; continue }          // no self-test form: a step cannot repaint the panel
            // §5.10: an engine vector has no self-test form (a wake, or mode 26 alone or in a batch); §6.10 (C2): nor
            // one with an input or a page op
            if (ops.any { "wake" in it || "input" in it || "page" in it || ("msg" in it && carries26(hex(it["msg"]!!.jsonPrimitive.content))) }) { engine += name; continue }
            val contract = vec["contract"]?.jsonPrimitive?.int ?: 1
            val sets = featureSets(vec)
            for (features in sets ?: listOf(null)) for (arm in Arm.entries) {
                val lens = if (arm == Arm.LEFT) "L" else "R"
                val label = if ((sets?.size ?: 0) > 1) "$name@0x${features!!.toString(16)}" else name   // which build disagreed
                val sim = newSim(contract, features)
                var now = 1000L
                sim.conformanceLease(arm, true, now)
                assertTrue(sim.conformanceMessage(arm, wm.damage.core.wire.CfwModes.selfTestBegin(), now), "$label $lens: begin refused")
                steps.forEachIndexed { i, stepEl ->
                    val step = stepEl.jsonObject
                    val rcs = ArrayList<Int>()
                    for (opEl in step["ops"]!!.jsonArray) {
                        val op = opEl.jsonObject
                        when {
                            "tick" in op -> now = op["tick"]!!.jsonPrimitive.long
                            "msg" in op -> {
                                val m = hex(op["msg"]!!.jsonPrimitive.content)
                                val live = (m[0].toInt() and 0x7F).let { it == 12 || it == 19 || it == 25 }   // §5.10: mode 25 runs live
                                // the step is built raw, not through CfwModes.selfTestStep: a refusal vector
                                // carries messages the encoder's lint would refuse (an unknown mode)
                                val st = byteArrayOf(wm.damage.core.wire.CfwModes.SELF_TEST_MODE.toByte(), 1) + m
                                rcs += if (sim.conformanceMessage(arm, if (live) m else st, now)) 0 else -1
                            }
                            // the control ops go to the lens AT THEIR OWN POSITION, as they do on the
                            // normal path (2026-09-16, the fourth review — found by the differential
                            // fuzz): hoisting them all before the begin, as both runners did, is the
                            // same sequence only while they all precede the first message, and a
                            // mid-vector FLAGS_SET was then armed for steps the normal path ran without
                            // it. Every vector in the repo that has one also releases the lease, so the
                            // difference had never shown.
                            "flags" in op -> sim.conformanceControl(arm, wm.damage.core.wire.DamageMsg.OP_FLAGS_SET, op["flags"]!!.jsonPrimitive.int, now)
                            "cachesize" in op -> sim.conformanceControl(arm, wm.damage.core.wire.DamageMsg.OP_CACHE_SIZE, op["cachesize"]!!.jsonPrimitive.int, now)
                            "lease" in op -> {}        // an acquire: the runner holds the lease throughout
                            else -> { out.problems += "$label step $i: no self-test form for $op"; return@forEachIndexed }
                        }
                    }
                    out.ran += name
                    if (i >= prefix) return@forEachIndexed       // not filled: run, not compared
                    val expect = step["expect"]!!.jsonObject
                    // Fields 21/22 are sent "both after a step" (`FIRMWARE.md` §3), so before the
                    // first one the record carries no CRC and the scratch is simply the zeroed
                    // shadow the begin allocated — which is what the normal path's all-zero shadow
                    // hashes to. Every vector in the repo draws in its first step, so this only
                    // shows on a sequence that does not (2026-09-16, the differential fuzz).
                    val got = if (sim.selfTestSteps(arm) == 0L) zeroCrc else "%08x".format(sim.selfTestCrc(arm))
                    if (expect[lens]!!.jsonPrimitive.content != got) out.problems += "$label step $i lens $lens: scratch crc $got, the normal path gives ${expect[lens]!!.jsonPrimitive.content}"
                    val wantRc = expect["rc"]!!.jsonObject[lens]!!.jsonArray.map { it.jsonPrimitive.int }
                    if (wantRc != rcs) out.problems += "$label step $i lens $lens: return codes $rcs, the normal path gives $wantRc"
                    // the refusal's copy sequence is the live count (0 here, nothing presents): not compared
                    expect["ref"]?.jsonObject?.get(lens)?.jsonArray?.map { it.jsonPrimitive.int }?.let { w ->
                        val g = sim.refusalRecord(arm)
                        if (listOf(w[0], w[1], w[3]) != listOf(g[0], g[1], g[3])) out.problems += "$label step $i lens $lens: refusal record $g, the normal path gives $w"
                    }
                    val liveCrc = "%08x".format(sim.shadowCrc32(arm))
                    if (liveCrc != zeroCrc) out.problems += "$label step $i lens $lens: the live shadow changed ($liveCrc)"
                    out.compared++
                }
            }
        }
        // every vector without a lease release has a self-test form: one that ran no step is a skip,
        // not a pass (the fork's run_self_test.py printed PASS for skipped vectors until 2026-09-15).
        // A vector not filled at all is reported as such above, not here.
        for (f in files) {
            val vec = Json.parseToJsonElement(Files.readString(f)).jsonObject
            val name = vec["name"]!!.jsonPrimitive.content
            val releases = vec["steps"]!!.jsonArray.any { st -> st.jsonObject["ops"]!!.jsonArray.any { o -> o.jsonObject["lease"]?.jsonPrimitive?.content == "release" } }
            val ran = out.ran.any { it == name || it.startsWith("$name@") }     // a vector run at several builds is named per build
            if (name != "v1-lease" && !releases && name !in noForm && name !in unfilled && name !in engine && !ran) out.problems += "$name: a drawing vector ran no self-test step"
        }
        return out
    }

    /** The normal path over the set in [dir] as [everyVectorMatchesOnBothLenses] takes it — the run, its report and
     *  ruling R1.21's not-filled rule — in one function, so the rule's own pin goes through the path the test takes
     *  (build C1's ruling B-N5, `C1-R5-decisions.md`). [repo]: the repo's own `firmware/vectors/`, or null. */
    private fun normalPath(dir: Path, repo: Path?): Outcome {
        val files = vectorFiles(dir)
        assertTrue(files.isNotEmpty(), "no vectors in $dir")
        val out = runNormal(files)
        report("normal path", out)
        notFilledFailsInTheRepo(dir, repo, out)
        return out
    }

    @Test
    fun everyVectorMatchesOnBothLenses() {
        val out = normalPath(vectorDir(), repoVectorDir())
        assertTrue(out.compared > 0, "no vector step was compared")
        // §7.13 "build-neutral" (decisions Y, C-4): the repo's every v3 and v4 vector lists the bit-11 build, so the fork's
        // runner runs it on the C3 build — a list that loses 0xdff would drop that comparison silently
        if (isRepo(vectorDir())) for (f in vectorFiles(vectorDir())) {
            val vec = Json.parseToJsonElement(Files.readString(f)).jsonObject
            val name = vec["name"]!!.jsonPrimitive.content
            if (name.startsWith("v3-") || name.startsWith("v4-"))
                assertTrue(featureSets(vec)?.contains(C3_FEATURES) == true, "$name: its features ${vec["features"]} do not list 0xdff (§7.13)")
        }
        assertEquals(emptyList(), out.problems, "the simulator disagrees with the firmware C:\n" + out.problems.joinToString("\n"))
    }

    /** Every file of the project's sets (`v1-` to `v8-`) whose `features` is a list names 0x11fdff, the image
     *  planned for his glasses, so the fork's runner and this class play it on that build — or is one of
     *  [KEEP_WITHOUT_C5D], those that answer otherwise on it by design (and so do not name it). A new file whose list
     *  misses the word fails here. Any folder: the fuzz's files (`fuzz*`) are not the project's sets. */
    @Test
    fun everyListNamesTheImagesBuildButFive_VW() {
        val problems = listsWithout(C5D_FEATURES, KEEP_WITHOUT_C5D, "the image's build (stage VW)")
        assertEquals(emptyList(), problems, "features lists:\n" + problems.joinToString("\n"))
    }

    /** Likewise every such list names 0x13fdff, the image's build with the fall (bit 17), or is one of
     *  [KEEP_WITHOUT_C5F], those that answer otherwise on it by design; a new file whose list misses it fails here. */
    @Test
    fun everyListNamesTheFallsBuildButSix_VW2() {
        val problems = listsWithout(C5F_FEATURES, KEEP_WITHOUT_C5F, "the image's build with the fall (stage VW2)")
        assertEquals(emptyList(), problems, "features lists:\n" + problems.joinToString("\n"))
    }

    /** The project's files (`v1-` to `v8-`) with a `features` list that misses [word] while not in [keep], or names it
     *  while in [keep]. */
    private fun listsWithout(word: Int, keep: Map<String, String>, what: String): List<String> {
        val problems = ArrayList<String>()
        val hex = "0x" + word.toString(16)
        for (f in vectorFiles(vectorDir())) {
            val vec = Json.parseToJsonElement(Files.readString(f)).jsonObject
            val name = vec["name"]!!.jsonPrimitive.content
            val list = vec["features"] as? JsonArray ?: continue
            if (!Regex("v[1-8]-.*").matches(name)) continue
            val names = list.any { it.jsonPrimitive.int == word }
            val why = keep[name]
            if (why == null && !names) problems += "$name: its features $list do not name $hex, $what"
            if (why != null && names) problems += "$name: it names $hex, yet it is one of those kept without it ($why)"
        }
        return problems
    }

    @Test
    fun theSelfTestPathMatchesTheNormalPath() {
        val out = runSelfTest(vectorFiles(vectorDir()))
        report("self-test form", out)
        assertTrue(out.compared > 0, "no drawing vectors ran")
        assertEquals(emptyList(), out.problems, "the self-test path disagrees with the normal path:\n" + out.problems.joinToString("\n"))
    }

    /** Build C1's decision A.1 (spec 9.1, option a): the v1 and v2 vectors are build-neutral, so a C1 build (features
     *  0x1ff) answers every one of them exactly as the installed image's 0x7f does. A model change that leaks into
     *  today's behaviour on a C1 build shows here before a C1 vector is ever filled. */
    @Test
    fun theV1AndV2VectorsAnswerTheSameOnAC1Build() {
        val out = runNormal(vectorFiles(vectorDir()), featuresOverride = C1_FEATURES)
        report("normal path, features 0x1ff", out)
        assertTrue(out.compared > 0, "no vector step was compared")
        assertEquals(emptyList(), out.problems, "a C1 build answers a v1/v2 vector differently:\n" + out.problems.joinToString("\n"))
    }

    /** The lead's decision B.2 on C2's build spec (option a): the v1 and v2 vectors answer alike on a C2 build (features
     *  0x5ff) too — a model change for C2 that leaks into today's behaviour shows here first. */
    @Test
    fun theV1AndV2VectorsAnswerTheSameOnAC2Build() {
        val out = runNormal(vectorFiles(vectorDir()), featuresOverride = C2_FEATURES)
        report("normal path, features 0x5ff", out)
        assertTrue(out.compared > 0, "no vector step was compared")
        assertEquals(emptyList(), out.problems, "a C2 build answers a v1/v2 vector differently:\n" + out.problems.joinToString("\n"))
    }

    /** Build C3 (`FIRMWARE.md` §7.13, "build-neutral"): the v1 and v2 vectors answer alike on a bit-11 build (features
     *  0xdff) with EFFECTS clear; the v3 and v4 vectors carry 0xdff in their own `features` lists (`make_vectors.py`) and
     *  are run there by [everyVectorMatchesOnBothLenses]. */
    @Test
    fun theV1AndV2VectorsAnswerTheSameOnAC3Build() {
        val out = runNormal(vectorFiles(vectorDir()), featuresOverride = C3_FEATURES)
        report("normal path, features 0xdff", out)
        assertTrue(out.compared > 0, "no vector step was compared")
        assertEquals(emptyList(), out.problems, "a C3 build answers a v1/v2 vector differently:\n" + out.problems.joinToString("\n"))
    }

    /** Build C3 (spec §5, the fold invariant; `FIRMWARE.md` §7.13): vectors that share a `"pair"` key hold the same
     *  messages under two wake schedules of an in-place program, and each harness compares their final `P`. The model's
     *  own final panels must be equal on each lens, filled or not; where both are filled, so must the C's; a key held by
     *  one vector or by more than two is a problem. */
    @Test
    fun everyPairOfVectorsEndsOnTheSamePanel() {
        val files = vectorFiles(vectorDir())
        // decisions Y, C-4: in the repo the four fold pairs must be there — with none the comparison below holds nothing
        if (isRepo(vectorDir())) {
            val keys = files.mapNotNull { Json.parseToJsonElement(Files.readString(it)).jsonObject["pair"]?.jsonPrimitive?.content }.toSet()
            assertTrue(keys.containsAll(FOLD_PAIRS), "the repo's fold pairs ${FOLD_PAIRS - keys} are missing (have $keys)")
        }
        val problems = pairProblems(files)
        assertEquals(emptyList(), problems, "the fold pairs:\n" + problems.joinToString("\n"))
    }

    /** Whether [dir] is the repo's own `firmware/vectors/` (not a set `DAMAGE_VECTOR_DIR` names). */
    private fun isRepo(dir: Path): Boolean = repoVectorDir()?.let { Files.isSameFile(dir, it) } == true

    private fun pairProblems(files: List<Path>): List<String> {
        val problems = ArrayList<String>()
        val pairs = files.map { Json.parseToJsonElement(Files.readString(it)).jsonObject }.filter { it["pair"] != null }
            .groupBy { it["pair"]!!.jsonPrimitive.content }
        for ((key, vecs) in pairs) {
            if (vecs.size != 2) { problems += "pair $key: ${vecs.size} vector(s), not two"; continue }
            val finals = vecs.map { v ->
                val answered = modelAnswers(v, problems)
                val last = answered["steps"]!!.jsonArray.last().jsonObject["expect"]!!.jsonObject["P"]!!.jsonObject
                val filled = v["steps"]!!.jsonArray.last().jsonObject.let { s -> if (filled(s)) s["expect"]!!.jsonObject["P"]?.jsonObject else null }
                Triple(v["name"]!!.jsonPrimitive.content, last, filled)
            }
            for (lens in listOf("L", "R")) {
                if (finals[0].second[lens] != finals[1].second[lens])
                    problems += "pair $key lens $lens: the model ends ${finals[0].first} on ${finals[0].second[lens]} and ${finals[1].first} on ${finals[1].second[lens]}"
                val c0 = finals[0].third?.get(lens); val c1 = finals[1].third?.get(lens)
                if (c0 != null && c1 != null && c0 != c1) problems += "pair $key lens $lens: the C ends them on $c0 and $c1"
            }
        }
        return problems
    }

    /** The pair rule itself on vectors built here (inputs this file's own, unfilled): one OWN SHRINK in both axes drawn
     *  under two wake schedules ends on one panel (no problem); a "pair" over two different programs is a problem, and
     *  so is a key held by one vector. */
    @Test
    fun aPairIsComparedOnItsFinalPanel() {
        fun h(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        // §7.2: version 2, OWN; one track (200, 100) 120 × 60, backdrop none; SHRINK 5 steps, w 120 → w1, h 60 → 15, centre
        fun shrink(w1: Int): ByteArray {
            val seg = byteArrayOf(5, 5, 0, 0) + u16(1) + ByteArray(12) + byteArrayOf(15, 9, 0, 0) + u16(0) + u16(60) + u16(15) +
                byteArrayOf(5, 0, 0, 0) + u16(120) + u16(w1) + u16(0) + u16(0)
            val track = byteArrayOf(1, 0xFF.toByte(), 0, 0) + u16(200) + u16(100) + u16(120) + u16(60) + seg
            return byteArrayOf(2, 1) + u16(8 + track.size) + byteArrayOf(1, 0, 0, 0) + track
        }
        fun op(k: String, v: Any) = JsonObject(mapOf(k to when (v) { is String -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); else -> JsonPrimitive(v as Number) }))
        fun step(vararg ops: JsonObject) = JsonObject(mapOf("ops" to JsonArray(ops.toList()), "expect" to JsonObject(emptyMap())))
        val picture = ByteArray(320 * 480) { (it * 37 + it / 320 * 11).toByte() }
        fun vec(name: String, pair: String, w1: Int, wakes: List<Long>) = JsonObject(mapOf("name" to JsonPrimitive(name), "contract" to JsonPrimitive(2),
            "panel" to JsonPrimitive(true), "pair" to JsonPrimitive(pair), "features" to JsonArray(listOf(JsonPrimitive(C3_FEATURES))),
            "steps" to JsonArray(listOf(step(op("tick", 1000), op("lease", "acquire"), op("flags", 0x7C),
                op("msg", h(wm.damage.core.wire.CfwModes.keyframe(wm.damage.core.gfx.Zl.encodeCfw(picture)))),
                op("msg", h(byteArrayOf(19) + u16(64) + u16(shrink(w1).size) + shrink(w1))), op("tick", 5000),
                op("msg", h(byteArrayOf(26, 0, 0, 20) + u16(64) + u16(1) + u16(0) + ByteArray(8))))) +
                wakes.map { step(op("tick", it), op("wake", true)) })))
        val dir = Files.createTempDirectory("conformance-pair")
        try {
            val set = listOf(vec("a1", "a", 30, listOf(5020, 5040, 5060, 5080)), vec("a2", "a", 30, listOf(5040, 5080)),
                vec("b1", "b", 30, listOf(5020, 5080)), vec("b2", "b", 60, listOf(5080)), vec("c1", "c", 30, listOf(5080)))
            for (v in set) Files.writeString(dir.resolve("${v["name"]!!.jsonPrimitive.content}.json"), v.toString())
            val problems = pairProblems(vectorFiles(dir))
            assertTrue(problems.none { it.startsWith("pair a") }, "a fold pair ends on one panel: $problems")
            assertTrue(problems.any { it.startsWith("pair b lens L: the model ends") }, "$problems")
            assertTrue(problems.any { it == "pair c: 1 vector(s), not two" }, "$problems")
        } finally {
            Files.list(dir).use { s -> s.forEach { Files.delete(it) } }
            Files.delete(dir)
        }
    }

    /** The vectors nobody has answered yet still run through the model, every op of every step on both lenses: an op
     *  it does not know, or a fault inside it, is a problem now rather than at the meeting. With `DAMAGE_SIM_ANSWERS`
     *  set to a directory, the model's own answers are written there, one file per vector in the vectors' shape, for
     *  the meeting to set beside the C's — never into `firmware/vectors/` (the C fills those). */
    @Test
    fun theUnfilledVectorsRunThroughTheModel() {
        val dump = System.getenv("DAMAGE_SIM_ANSWERS")?.let { Path.of(it).toAbsolutePath() }
        if (dump != null) { assertTrue(Files.isDirectory(dump), "DAMAGE_SIM_ANSWERS=$dump is not a directory"); assertTrue(!dump.endsWith("vectors"), "never into the vectors") }
        val problems = ArrayList<String>()
        var ran = 0
        for (f in vectorFiles(vectorDir())) {
            val vec = Json.parseToJsonElement(Files.readString(f)).jsonObject
            if (vec["steps"]!!.jsonArray.all { filled(it.jsonObject) }) continue
            ran++
            val answered = modelAnswers(vec, problems)
            if (dump != null) Files.writeString(dump.resolve("${vec["name"]!!.jsonPrimitive.content}.json"), answered.toString())
        }
        println("ConformanceVectorTest (the model on unfilled vectors): $ran vector(s) run${dump?.let { ", answers in $it" } ?: ""}")
        assertEquals(emptyList(), problems, "the model on the unfilled vectors:\n" + problems.joinToString("\n"))
    }

    /** [vec] run through the model on both lenses, every op of every step; returns it with the model's answers as
     *  each step's `expect`. An unknown op or a fault inside the model is added to [problems]. */
    private fun modelAnswers(vec: JsonObject, problems: MutableList<String>): JsonObject {
        val name = vec["name"]!!.jsonPrimitive.content
        val steps = vec["steps"]!!.jsonArray
        val sets = featureSets(vec)
        // C2: a vector run at several builds is answered at each; the builds' answers must agree, since the vector says
        // they answer alike (the first build's are the ones kept)
        val perSet = (sets ?: listOf(null)).map { features ->
            val answers = Array(steps.size) { HashMap<String, Any>() }
            for (arm in Arm.entries) {
                val lens = if (arm == Arm.LEFT) "L" else "R"
                val sim = newSim(vec["contract"]?.jsonPrimitive?.int ?: 1, features)
                var now = 0L
                try {
                    steps.forEachIndexed { i, stepEl ->
                        val rcs = ArrayList<Int>()
                        for (opEl in stepEl.jsonObject["ops"]!!.jsonArray)
                            now = runOp(sim, arm, opEl.jsonObject, now, rcs) ?: run { problems += "$name step $i: unknown op $opEl"; return@forEachIndexed }
                        val a = answers[i]
                        a[lens] = "%08x".format(sim.shadowCrc32(arm))
                        a["P$lens"] = "%08x".format(sim.panelCrc32(arm))
                        a["rc$lens"] = rcs
                        a["ref$lens"] = sim.refusalRecord(arm)
                        a["W$lens"] = sim.conformancePlan(arm, now)
                        a["G$lens"] = sim.conformanceGen(arm)
                        a["K$lens"] = sim.conformanceStockCalls(arm)
                        a["B$lens"] = sim.conformancePosts(arm)
                        val sent = sim.conformanceSent(arm)
                        if (arm == Arm.RIGHT) a["N"] = sent.map { (f, b) -> maskedHex(f, b) }
                        else if (sent.isNotEmpty()) problems += "$name step $i: LEFT sent a notify"
                    }
                } catch (e: RuntimeException) {
                    problems += "$name lens $lens: the model failed: $e"
                }
            }
            features to answers
        }
        for ((features, answers) in perSet.drop(1)) answers.forEachIndexed { i, a ->
            if (a != perSet[0].second[i]) problems += "$name step $i: the model answers it differently at features 0x${features!!.toString(16)} " +
                "than at 0x${perSet[0].first!!.toString(16)}, where the vector says the builds answer alike"
        }
        return simAnswers(vec, perSet[0].second, withK = sets?.any { it and BIND_FEATURE != 0 } == true)
    }

    /** The runner's C1 comparison on a C1 vector filled with the MODEL's own answers (so it must agree with itself
     *  through the runner — the ops, the mask, the per-lens keys), then with each of `N`, `W` and `G` taken out of one
     *  step (a problem, as a missing `ref` is) and with a body changed (a mismatch). The self-test form skips it. */
    @Test
    fun aC1VectorIsComparedOnNWAndGAndAMissingOneIsAProblem() {
        val src = vectorFiles(vectorDir()).firstOrNull { it.fileName.toString() == "v3-play.json" }
            ?: fail("v3-play.json is not in ${vectorDir()}")
        val problems = ArrayList<String>()
        val answered = modelAnswers(Json.parseToJsonElement(Files.readString(src)).jsonObject, problems)
        assertEquals(emptyList(), problems)
        val steps = answered["steps"]!!.jsonArray
        val last = steps.indexOfFirst { (it.jsonObject["expect"]!!.jsonObject["N"] as JsonArray).isNotEmpty() }
        assertTrue(last > 0, "v3-play notifies at its last step")
        fun variant(name: String, edit: (JsonObject) -> JsonObject) = JsonObject(answered + mapOf("name" to JsonPrimitive(name),
            "steps" to JsonArray(steps.mapIndexed { i, s -> if (i != last) s else JsonObject(s.jsonObject + ("expect" to edit(s.jsonObject["expect"]!!.jsonObject))) })))
        val dir = Files.createTempDirectory("conformance-c1")
        try {
            val set = mapOf("a-self" to variant("a-self") { it }, "b-noN" to variant("b-noN") { JsonObject(it - "N") },
                "c-noW" to variant("c-noW") { JsonObject(it - "W") }, "d-noG" to variant("d-noG") { JsonObject(it - "G") },
                "e-wrongN" to variant("e-wrongN") { JsonObject(it + ("N" to JsonArray(listOf(JsonPrimitive("0800"))))) })
            for ((n, v) in set) Files.writeString(dir.resolve("$n.json"), v.toString())
            val out = runNormal(vectorFiles(dir))
            assertTrue(out.problems.none { it.startsWith("a-self") }, "the model agrees with itself through the runner: ${out.problems}")
            val builds = featureSets(answered)!!.size                // C2: a features list runs at each of its builds
            assertEquals(5 * steps.size * 2 * builds, out.compared, "every lens-step of the five compared")
            assertTrue(out.problems.any { it.startsWith("b-noN") && "step $last: no notify (N)" in it }, "${out.problems}")
            assertTrue(out.problems.any { it.startsWith("c-noW") && "step $last lens" in it }, "${out.problems}")
            assertTrue(out.problems.any { it.startsWith("d-noG") && "step $last lens" in it }, "${out.problems}")
            assertTrue(out.problems.any { it.startsWith("e-wrongN") && "step $last: notify bodies" in it }, "${out.problems}")
            val self = runSelfTest(vectorFiles(dir))
            assertEquals(emptyList(), self.problems, "an engine vector has no self-test form, and that is not a skipped drawing vector")
        } finally {
            Files.list(dir).use { s -> s.forEach { Files.delete(it) } }
            Files.delete(dir)
        }
    }

    /** C2's runner (§6.10) on a vector built here — its inputs this file's own, its expectations the model's: the model
     *  agrees with itself through the runner (the ops `input`, with `"only": "L"`, and `page`; `K`; the 115 bodies in
     *  `N`), and a missing `K`, a wrong one and a wrong report are each a problem; it has no self-test form. And a C1
     *  vector given the features list `[0x1ff, 0x5ff]` (B.2) runs at both builds against one set of expectations. */
    @Test
    fun aC2VectorIsComparedOnKAndItsReportsAndAFeaturesListRunsAtEachBuild() {
        fun h(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        // §5.4: one track at (0, 100) 64×8, backdrop 2, one FILL of level 9 over 3 steps
        val prog = byteArrayOf(1, 1) + u16(48) + byteArrayOf(1, 2, 0, 0) + u16(0) + u16(100) + u16(64) + u16(8) +
            byteArrayOf(1, 3, 0, 9) + ByteArray(28)
        fun op(k: String, v: Any) = JsonObject(mapOf(k to when (v) { is String -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); is List<*> -> JsonArray(v.map { JsonPrimitive(it as Number) }); else -> JsonPrimitive(v as Number) }))
        fun input(dev: Int, id: Int, only: Boolean = false) = JsonObject(op("input", listOf(dev, id, 0)) + (if (only) mapOf("only" to JsonPrimitive("L")) else emptyMap()))
        fun step(vararg ops: JsonObject) = JsonObject(mapOf("ops" to JsonArray(ops.toList()), "expect" to JsonObject(emptyMap())))
        val vec = JsonObject(mapOf("name" to JsonPrimitive("c2-runner"), "contract" to JsonPrimitive(2), "panel" to JsonPrimitive(true),
            "features" to JsonArray(listOf(JsonPrimitive(C2_FEATURES))), "steps" to JsonArray(listOf(
                step(op("tick", 1000), op("lease", "acquire"), op("flags", 0x1C),
                    op("msg", h(wm.damage.core.wire.CfwModes.keyframe(wm.damage.core.gfx.Zl.encodeCfw(ByteArray(320 * 480))))),
                    op("msg", h(byteArrayOf(19) + u16(64) + u16(prog.size) + prog)),
                    op("msg", h(byteArrayOf(27, 2, 0) + u16(0xFFFF) + u16(8) + u16(0) + u16(8) + byteArrayOf(1))),
                    op("msg", h(byteArrayOf(27, 0, 0, 0xFF.toByte(), 4, 0, 1, 0, 34) + u16(64) + ByteArray(12)))),
                step(op("tick", 1010), input(4, 4), op("wake", true)),
                step(op("tick", 1020), input(4, 4, only = true)),
                step(op("page", false), input(4, 4), op("page", true), input(1, 0))))))
        val problems = ArrayList<String>()
        val answered = modelAnswers(vec, problems)
        assertEquals(emptyList(), problems)
        val e = answered["steps"]!!.jsonArray.map { it.jsonObject["expect"]!!.jsonObject }
        fun k(i: Int) = e[i]["K"]!!.jsonObject.let { listOf(it["L"]!!.jsonPrimitive.int, it["R"]!!.jsonPrimitive.int) }
        assertEquals(listOf(listOf(0, 0), listOf(1, 1), listOf(1, 0), listOf(2, 2)), (0..3).map { k(it) }, "the stock calls: LEFT alone at step 2")
        assertEquals(1, e[1]["N"]!!.jsonArray.size, "the fire's report in N")
        assertTrue(e[2]["N"]!!.jsonArray.isEmpty() && e[3]["N"]!!.jsonArray.isEmpty(), "LEFT alone, a stock page, a temple tap: no report from RIGHT")
        fun variant(name: String, edit: (Int, JsonObject) -> JsonObject) = JsonObject(answered + mapOf("name" to JsonPrimitive(name),
            "steps" to JsonArray(answered["steps"]!!.jsonArray.mapIndexed { i, s -> JsonObject(s.jsonObject + ("expect" to edit(i, s.jsonObject["expect"]!!.jsonObject))) })))
        val dir = Files.createTempDirectory("conformance-c2")
        try {
            val v3 = Json.parseToJsonElement(Files.readString(vectorFiles(vectorDir()).first { it.fileName.toString() == "v3-play.json" })).jsonObject
            val set = mapOf("a-self" to variant("a-self") { _, x -> x },
                "b-noK" to variant("b-noK") { i, x -> if (i == 1) JsonObject(x - "K") else x },
                "c-wrongK" to variant("c-wrongK") { i, x -> if (i == 2) JsonObject(x + ("K" to JsonObject(mapOf("L" to JsonPrimitive(1), "R" to JsonPrimitive(1))))) else x },
                "d-wrongN" to variant("d-wrongN") { i, x -> if (i == 1) JsonObject(x + ("N" to JsonArray(listOf(JsonPrimitive("0801"))))) else x },
                "e-v3-both" to JsonObject(v3 + mapOf("name" to JsonPrimitive("e-v3-both"),
                    "features" to JsonArray(listOf(JsonPrimitive(C1_FEATURES), JsonPrimitive(C2_FEATURES))))))
            for ((n, v) in set) Files.writeString(dir.resolve("$n.json"), v.toString())
            val out = runNormal(vectorFiles(dir))
            assertTrue(out.problems.none { it.startsWith("a-self") || it.startsWith("e-v3-both") }, "the model agrees with itself; v3-play at both builds: ${out.problems}")
            assertTrue(out.problems.any { it.startsWith("b-noK step 1 lens L: no stock-call (K)") }, "${out.problems}")
            assertTrue(out.problems.any { it.startsWith("c-wrongK step 2 lens R: stock calls 0") }, "${out.problems}")
            assertTrue(out.problems.any { it.startsWith("d-wrongN step 1: notify bodies") }, "${out.problems}")
            val v3Steps = v3["steps"]!!.jsonArray.size
            assertEquals(4 * 4 * 2 + 2 * v3Steps * 2, out.compared, "every lens-step of the four, and v3-play at both builds")
            assertEquals(emptyList(), runSelfTest(vectorFiles(dir).filter { "v3" !in it.toString() }).problems, "a C2 vector has no self-test form")
        } finally {
            Files.list(dir).use { s -> s.forEach { Files.delete(it) } }
            Files.delete(dir)
        }
    }

    /** The model's answers in the vectors' own shape (`L`, `R`, `rc`, `ref`, `P`, `N`, `W`, `G`; `K` [withK]; `B` where a lens
     *  posted: the runner reads a missing `B` as none). */
    private fun simAnswers(vec: JsonObject, answers: Array<HashMap<String, Any>>, withK: Boolean = false): JsonObject {
        fun lr(k: String, a: HashMap<String, Any>, conv: (Any) -> kotlinx.serialization.json.JsonElement) =
            JsonObject(mapOf("L" to conv(a["${k}L"]!!), "R" to conv(a["${k}R"]!!)))
        fun ints(v: Any) = JsonArray((v as List<*>).map { JsonPrimitive((it as Number).toLong()) })
        val steps = vec["steps"]!!.jsonArray.mapIndexed { i, s ->
            val a = answers[i]
            val e = mapOf("L" to JsonPrimitive(a["L"] as String), "R" to JsonPrimitive(a["R"] as String),
                "rc" to lr("rc", a, ::ints), "ref" to lr("ref", a, ::ints), "P" to lr("P", a) { JsonPrimitive(it as String) },
                "W" to lr("W", a) { JsonPrimitive(it as Long) }, "G" to lr("G", a) { JsonPrimitive(it as Long) },
                "N" to JsonArray((a["N"] as List<*>).map { JsonPrimitive(it as String) })) +
                (if (withK) mapOf("K" to lr("K", a) { JsonPrimitive(it as Int) }) else emptyMap()) +
                (if ((a["BL"] as List<*>).isNotEmpty() || (a["BR"] as List<*>).isNotEmpty()) mapOf("B" to lr("B", a, ::ints)) else emptyMap())
            JsonObject(s.jsonObject + ("expect" to JsonObject(e)))
        }
        return JsonObject(vec + ("steps" to JsonArray(steps)))
    }

    /** The not-filled rule itself (build C1's decisions, §B), on a set built for it from a real filled
     *  vector: a vector with no expectation is reported and not run — not a mismatch, not a pass; one
     *  filled in part is compared on its filled prefix and reported for the rest; a filled step after a
     *  not-filled one is a problem; and a wrong expectation is still a mismatch. */
    @Test
    fun aVectorWithNoExpectationIsReportedNotFilledNeitherMismatchNorPass() {
        val src = vectorFiles(vectorDir()).firstOrNull { it.fileName.toString() == "v1-keyframe.json" }
            ?: fail("v1-keyframe.json is not in ${vectorDir()}: the rule's test is built from it")
        val base = Json.parseToJsonElement(Files.readString(src)).jsonObject
        val baseSteps = base["steps"]!!.jsonArray
        assertTrue(baseSteps.size >= 2 && baseSteps.all { filled(it.jsonObject) }, "v1-keyframe must hold two or more filled steps")
        fun variant(name: String, edit: (Int, JsonObject) -> JsonObject): JsonObject = JsonObject(base + mapOf(
            "name" to JsonPrimitive(name),
            "steps" to JsonArray(baseSteps.mapIndexed { i, s -> edit(i, s.jsonObject) })))
        fun withExpect(s: JsonObject, e: JsonObject) = JsonObject(s + ("expect" to e))
        val empty = JsonObject(emptyMap())
        val unknownOp = buildJsonObject { put("wake", true) }
        val dir = Files.createTempDirectory("conformance-rule")
        try {
            val set = mapOf(
                "a-filled" to variant("a-filled") { _, s -> s },
                // not filled at all, and carrying an op this simulator does not model: never run
                "b-empty" to variant("b-empty") { i, s ->
                    withExpect(JsonObject(s + ("ops" to JsonArray(s["ops"]!!.jsonArray + (if (i == 0) listOf(unknownOp) else emptyList())))), empty) },
                // filled for its first step only: compared there, reported for the rest
                "c-suffix" to variant("c-suffix") { i, s -> if (i == 0) s else withExpect(s, empty) },
                // a filled step after a not-filled one: a problem
                "d-gap" to variant("d-gap") { i, s -> if (i == 0) withExpect(s, empty) else s },
                // a wrong expectation in a filled vector: still a mismatch
                "e-wrong" to variant("e-wrong") { i, s ->
                    if (i == 0) withExpect(s, JsonObject(s["expect"]!!.jsonObject + ("L" to JsonPrimitive("00000000")))) else s },
            )
            for ((n, v) in set) Files.writeString(dir.resolve("$n.json"), v.toString())
            val files = vectorFiles(dir)

            val normal = runNormal(files)
            val n = baseSteps.size
            assertEquals(listOf("b-empty (all $n steps)", "c-suffix (steps 1..${n - 1} of $n)", "d-gap (steps 0..${n - 1} of $n)"),
                         normal.notFilled, "the not-filled vectors, by name, with their steps")
            assertTrue("b-empty" !in normal.ran && "d-gap" !in normal.ran, "a vector with no filled first step is not run: ${normal.ran}")
            assertTrue("c-suffix" in normal.ran && "a-filled" in normal.ran, "the filled ones are run: ${normal.ran}")
            assertTrue(normal.problems.none { it.startsWith("b-empty") || it.startsWith("c-suffix") || it.startsWith("a-filled") },
                       "not filled is not a mismatch: ${normal.problems}")
            assertTrue(normal.problems.any { it.startsWith("d-gap: step(s)") }, "a filled step after a not-filled one is a problem: ${normal.problems}")
            assertTrue(normal.problems.any { it.startsWith("e-wrong step 0 lens L: shadow crc") }, "a wrong expectation is still a mismatch: ${normal.problems}")
            // compared: a-filled and e-wrong whole, c-suffix's first step — on both lenses
            assertEquals(2 * (2 * baseSteps.size + 1), normal.compared, "the lens-steps compared")

            val self = runSelfTest(files)
            assertEquals(normal.notFilled, self.notFilled, "the self-test form reports the same not-filled vectors")
            assertTrue(self.problems.none { it.startsWith("b-empty") || it.startsWith("c-suffix") || it.startsWith("a-filled") },
                       "the self-test form: not filled is neither a mismatch nor a skipped drawing vector: ${self.problems}")
            assertTrue("b-empty" !in self.ran && "c-suffix" in self.ran, "the self-test form runs only filled vectors: ${self.ran}")
            assertEquals(2 * (2 * baseSteps.size + 1), self.compared, "the self-test form's lens-steps compared")
        } finally {
            Files.list(dir).use { s -> s.forEach { Files.delete(it) } }
            Files.delete(dir)
        }
    }

    /** Build C1's ruling R1.21, the rule itself: a set holding a vector filled but for one step fails when the set is
     *  the repo's own `firmware/vectors/` (the step is named), and keeps the report only when it is another set. Ruling
     *  B-N5 (`C1-R5-decisions.md`): through [normalPath], the function [everyVectorMatchesOnBothLenses] runs. */
    @Test
    fun aStepWithNoExpectationInTheReposVectorsFailsTheTest_R1_21() {
        val src = vectorFiles(vectorDir()).firstOrNull { it.fileName.toString() == "v1-keyframe.json" }
            ?: fail("v1-keyframe.json is not in ${vectorDir()}: the rule's test is built from it")
        val base = Json.parseToJsonElement(Files.readString(src)).jsonObject
        val steps = base["steps"]!!.jsonArray
        val last = steps.size - 1
        val unfilled = JsonObject(base + mapOf("name" to JsonPrimitive("a-one-unfilled"), "steps" to JsonArray(steps.mapIndexed { i, s ->
            if (i == last) JsonObject(s.jsonObject + ("expect" to JsonObject(emptyMap()))) else s })))
        val dir = Files.createTempDirectory("conformance-r21")
        val other = Files.createTempDirectory("conformance-r21-other")
        try {
            Files.writeString(dir.resolve("a-one-unfilled.json"), unfilled.toString())
            // a `v5-` name too: build C3's exception for the v5 inputs ended with X2D's phase 2, so it fails like any other
            Files.writeString(dir.resolve("v5-one-unfilled.json"), JsonObject(unfilled + ("name" to JsonPrimitive("v5-one-unfilled"))).toString())
            // stage X3D's exception for `v5-ship-*` and `v5-x3-hint` ended with its comparison: they fail like any other
            for (n in listOf("v5-ship-one-unfilled", X3_HINT, "${X3_HINT}2"))
                Files.writeString(dir.resolve("$n.json"), JsonObject(unfilled + ("name" to JsonPrimitive(n))).toString())
            // stage X3T's exception for Encode's and Matrix's ship vectors ended with X5T's comparison: one of their names
            // fails like any other, as does a name that only begins like it
            val x3t = "v5-ship-select-encode-352"
            for (n in listOf(x3t, "${x3t}2"))
                Files.writeString(dir.resolve("$n.json"), JsonObject(unfilled + ("name" to JsonPrimitive(n))).toString())
            // C3 stage SVR's exception for its ring vectors and the moved act ended with its comparison (X8T), and SV3's,
            // which held its name here again (K1-2 stage 1 moved it), with SV3's comparison (X10T): that name, a name that
            // only begins like it and a ring name no spec makes fail like any other
            val svr = "v5-ship-ring-depth-352"
            for (n in listOf(svr, "${svr}2", "v5-ship-ring-one-unfilled"))
                Files.writeString(dir.resolve("$n.json"), JsonObject(unfilled + ("name" to JsonPrimitive(n))).toString())
            // C3 stage SV2's exception for its new acts and the acts it wrote again ended with its comparison (X9T), and SV3's,
            // which held its new act here again (K1-2 stage 1 moved it), with SV3's comparison (X10T): that act, one it wrote
            // again, a name that only begins like one and a Crush name no spec makes fail like any other
            val sv2 = "v5-ship-ring-crush-352"; val sv2w = "v5-ship-select-matrix-352"
            for (n in listOf(sv2, "${sv2}2", sv2w, "v5-ship-ring-crush-one-unfilled"))
                Files.writeString(dir.resolve("$n.json"), JsonObject(unfilled + ("name" to JsonPrimitive(n))).toString())
            // C3 stage SV3's exception (K1-2 stage 1's moved acts and X2MX2's, one set) ended with its comparison (X10T):
            // X2MX2's act and a name that only begins like it fail like any other
            val x2 = "v5-ship-select-warp-352"
            for (n in listOf(x2, "${x2}2"))
                Files.writeString(dir.resolve("$n.json"), JsonObject(unfilled + ("name" to JsonPrimitive(n))).toString())
            // C3 stage DM-2a's exception for its two new files ended with DM-2aV's comparison: its two names, and names
            // that only begin like them, fail like any other
            val dm2a = listOf("v5-dm-rain-fire", "v5-ship-ring-matrix-352")
            for (n in dm2a + dm2a.map { "${it}2" })
                Files.writeString(dir.resolve("$n.json"), JsonObject(unfilled + ("name" to JsonPrimitive(n))).toString())
            // C3 stage LO-1F's exception for the ship acts LO-1 moved ended with LO-1L's comparison: its names, and names
            // that only begin like them, fail like any other
            val lo1 = listOf("v5-ship-list1-adjust-none-288", "v5-ship-list1-app-slide-352", "v5-ship-list1-count-fall-288", "v5-ship-list1-kept-fall-352", "v5-ship-list1-notches-depth-352", "v5-ship-list1-select-level-depth-480", "v5-ship-ring-tap-glasses-last-288", "v5-ship-ring-tap-glasses-last-352", "v5-ship-ring-tap-report-last-288", "v5-ship-ring-tap-report-last-352", "v5-ship-wheel-commit-window-480", "v5-ship-wheel-yield-480")
            for (n in lo1 + lo1.map { "${it}2" })
                Files.writeString(dir.resolve("$n.json"), JsonObject(unfilled + ("name" to JsonPrimitive(n))).toString())
            // C3 stage TXB's exception for its one new file ended with TXBL's comparison: its name, and a name that only
            // begins like it, fail like any other
            for (n in listOf("v5-txb-bench", "v5-txb-bench2"))
                Files.writeString(dir.resolve("$n.json"), JsonObject(unfilled + ("name" to JsonPrimitive(n))).toString())
            // stage AK1b-1's exception ended with its fill: its names fail like any other
            for (n in listOf("v7-burn", "v7-burn2"))
                Files.writeString(dir.resolve("$n.json"), JsonObject(unfilled + ("name" to JsonPrimitive(n))).toString())
            // the only problems are the rule's own lines: the filled steps agree
            val asRepo = normalPath(dir, dir)
            assertEquals(listOf("a-one-unfilled", "v5-dm-rain-fire", "v5-dm-rain-fire2", "v5-one-unfilled", "v5-ship-list1-adjust-none-288", "v5-ship-list1-adjust-none-2882", "v5-ship-list1-app-slide-352", "v5-ship-list1-app-slide-3522", "v5-ship-list1-count-fall-288", "v5-ship-list1-count-fall-2882", "v5-ship-list1-kept-fall-352", "v5-ship-list1-kept-fall-3522", "v5-ship-list1-notches-depth-352", "v5-ship-list1-notches-depth-3522", "v5-ship-list1-select-level-depth-480", "v5-ship-list1-select-level-depth-4802", "v5-ship-one-unfilled", sv2, "${sv2}2", "v5-ship-ring-crush-one-unfilled", svr, "${svr}2", "v5-ship-ring-matrix-352", "v5-ship-ring-matrix-3522", "v5-ship-ring-one-unfilled", "v5-ship-ring-tap-glasses-last-288", "v5-ship-ring-tap-glasses-last-2882", "v5-ship-ring-tap-glasses-last-352", "v5-ship-ring-tap-glasses-last-3522", "v5-ship-ring-tap-report-last-288", "v5-ship-ring-tap-report-last-2882", "v5-ship-ring-tap-report-last-352", "v5-ship-ring-tap-report-last-3522", x3t, "${x3t}2", sv2w, x2, "${x2}2", "v5-ship-wheel-commit-window-480", "v5-ship-wheel-commit-window-4802", "v5-ship-wheel-yield-480", "v5-ship-wheel-yield-4802", "v5-txb-bench", "v5-txb-bench2", X3_HINT, "${X3_HINT}2", "v7-burn", "v7-burn2").map { "$it (steps $last..$last of ${steps.size}): not filled — a step in " +
                "firmware/vectors/ with no expectation fails the test (ruling R1.21)" }, asRepo.problems, "the repo's own set: each unfilled step fails, by name")
            val asOther = normalPath(dir, other)
            assertEquals(emptyList(), asOther.problems, "another set (DAMAGE_VECTOR_DIR): reported, not failed")
            assertEquals(listOf("a-one-unfilled", "v5-dm-rain-fire", "v5-dm-rain-fire2", "v5-one-unfilled", "v5-ship-list1-adjust-none-288", "v5-ship-list1-adjust-none-2882", "v5-ship-list1-app-slide-352", "v5-ship-list1-app-slide-3522", "v5-ship-list1-count-fall-288", "v5-ship-list1-count-fall-2882", "v5-ship-list1-kept-fall-352", "v5-ship-list1-kept-fall-3522", "v5-ship-list1-notches-depth-352", "v5-ship-list1-notches-depth-3522", "v5-ship-list1-select-level-depth-480", "v5-ship-list1-select-level-depth-4802", "v5-ship-one-unfilled", sv2, "${sv2}2", "v5-ship-ring-crush-one-unfilled", svr, "${svr}2", "v5-ship-ring-matrix-352", "v5-ship-ring-matrix-3522", "v5-ship-ring-one-unfilled", "v5-ship-ring-tap-glasses-last-288", "v5-ship-ring-tap-glasses-last-2882", "v5-ship-ring-tap-glasses-last-352", "v5-ship-ring-tap-glasses-last-3522", "v5-ship-ring-tap-report-last-288", "v5-ship-ring-tap-report-last-2882", "v5-ship-ring-tap-report-last-352", "v5-ship-ring-tap-report-last-3522", x3t, "${x3t}2", sv2w, x2, "${x2}2", "v5-ship-wheel-commit-window-480", "v5-ship-wheel-commit-window-4802", "v5-ship-wheel-yield-480", "v5-ship-wheel-yield-4802", "v5-txb-bench", "v5-txb-bench2", X3_HINT, "${X3_HINT}2", "v7-burn", "v7-burn2").map { "$it (steps $last..$last of ${steps.size})" }, asOther.notFilled)
        } finally {
            Files.list(dir).use { s -> s.forEach { Files.delete(it) } }
            Files.delete(dir); Files.delete(other)
        }
    }

    /**
     * Build C3, stage X3D (`C3-decisions.md` AP (1)): the `v5-ship-*` vectors hold the programs the phone ships. Every act
     * of [ShipVectors.specs] is played again by the shell itself on the instant link, and its program bytes — each cache
     * write holding a version-2 program record, every PLAY and PLAY-AFTER of the act — must equal the committed file's,
     * so a changed effect cannot keep a stale vector; a spec without a file, or a `v5-ship-` file no spec makes, fails
     * too. With `DAMAGE_SHIP_DUMP=DIR` the regenerated files are written into DIR (a file's expectations kept for the
     * steps whose inputs did not change) and nothing is compared. Under `DAMAGE_VECTOR_DIR` (another set) it compares
     * nothing and says so.
     *
     * The committed files are the firmware's answered sequences (filled at X3D's comparison; Encode's and Matrix's at
     * X5T's): this row only reads them. APK 0.83's stage SV: Main's scroll effects and the notice's programs are acts of
     * the same row ([ShipVectors.acts]), compared on every record their SETs, PLAYs and COMMITs name
     * ([ShipVectors.namedPrograms]); filled at SV's comparison. C3 stage SVR: Main's list as a ring list
     * ([ShipVectors.ringSpecs]), compared on those records and on its ring form — every LIST and COMMIT of the act
     * ([ShipVectors.ringForms]); filled at SVR's comparison (X8T). C3 stage SV2: Crush's, Flip's and the new Matrix's acts
     * ([ShipVectors.sv2Acts]) and the acts MX2 and X1MX2 moved, compared like the rest; filled at SV2's comparison (X9T).
     * C3 stage X2MX2: the Warp, Flip and Encode acts its item 1 moved, written again, and its new Crush act ([ShipVectors.x2mx2Acts]),
     * compared like the rest. C3 stage SV3: every act that stages Main written again after K1-2 stage 1 (one strip at
     * 256 KiB, band slots per row), and its new act, the withdrawal at 256 KiB ([ShipVectors.sv3Acts]), compared like the
     * rest; filled at SV3's comparison. K1-2 stage 4f: the acts whose tap opens Settings (bound as list 1 since K1-2 stage
     * 3a) written again, and the list-1 acts ([ShipVectors.list1Acts], compared on their ring form too); filled at K1-2
     * stage 4h's comparison. C3 DW-3: the wheel's acts ([ShipVectors.wheelActs], compared on [ShipVectors.wheelForms]) and
     * the 64 acts whose session writes the wheel's block, written again; C3 DW-3h: the 37 stage-5 160 KiB acts that stage
     * Main, written again in today's form; filled at DW-3h's comparison. C3 OM-V: every act written again for OM-1's form
     * of its cache writes (mode 19 now mode 25, the same inflated bytes; their programs compare as before); filled at
     * OM-V's comparison. C3 DM-2a: Main's Matrix act ([ShipVectors.dm2aActs]); filled at DM-2aV's comparison. C3 DM-2b:
     * Main's Scramble act ([ShipVectors.dm2bActs]); filled at DM-2bL's comparison. C4 K3F: stage 6's acts, Main on text rows
     * ([ShipVectors.rowsActs]), filled at K3F's post-fill step; C4 K4: those again with letters told apart and Matrix's, the
     * press, the ring's wraps and a changed row ([ShipVectors.rowsRingActs]), a window's list ([ShipVectors.rowsListActs]), a
     * return to a resident list and a long list's window moved ([ShipVectors.residentActs]), each compared on
     * [ShipVectors.rowsForms]; filled at K4's post-fill step; C4 K4dG: a window's list under Matrix
     * ([ShipVectors.rowsListMatrixActs]), filled at K4dG's post-fill step; C4 MK: six of those stage-6 acts written again for
     * A1's count in Settings' root, filled at MK's post-fill step.
     * When a shipped program changes and it fails, regenerate that file's inputs (`DAMAGE_SHIP_DUMP`), have the fork's
     * runner fill them, and compare again before committing — never keep the old answers under new inputs, never hand-edit.
     */
    @Test
    fun theShipVectorsHoldTheProgramsTheShellSends_X3D(): Unit = kotlinx.coroutines.runBlocking {
        val dump = System.getenv("DAMAGE_SHIP_DUMP")?.let { Path.of(it).toAbsolutePath() }
        if (dump == null && !isRepo(vectorDir())) { println("ConformanceVectorTest: DAMAGE_VECTOR_DIR is set — the ship vectors are not compared"); return@runBlocking }
        if (dump != null) Files.createDirectories(dump)
        // `DAMAGE_SHIP_ONLY=a,b`: only the specs whose names hold one of these (one file regenerated or looked at)
        val only = System.getenv("DAMAGE_SHIP_ONLY")?.split(',')?.filter { it.isNotEmpty() }
        // SV-083: the transitions, then Main's scroll effects and the notice's programs ([ShipVectors.acts])
        val specs = ShipVectors.acts().filter { s -> only == null || only.any { it in s.name } }
        val problems = ArrayList<String>()
        if (dump == null && only == null) {
            val files = vectorFiles(vectorDir()).map { it.fileName.toString().removeSuffix(".json") }.filter { it.startsWith(ShipVectors.PREFIX) || it.startsWith(ShipVectors.PREFIX6) }.toSet()
            for (n in files - specs.map { it.name }.toSet()) problems += "$n: a ship vector no spec makes"
        }
        // C3 B2X: `DAMAGE_SHIP_REPEAT=n` captures each act n times in this JVM (a rate on one act; every failure is kept)
        val repeat = System.getenv("DAMAGE_SHIP_REPEAT")?.toInt() ?: 1
        for (spec in specs.flatMap { s -> List(repeat) { s } }) {
            // a capture that fails its own checks is a problem of its act; the rest are still played (SV-083)
            val got = try { ShipVectors.captureAct(spec) } catch (e: IllegalStateException) { problems += "${spec.name}: the capture failed — ${e.message}"; continue }
                catch (e: AssertionError) { problems += "${spec.name}: the capture did not end — ${e.message}"; continue }
            // a transition's program bytes as X3D compares them; a scroll or notice act's, every record its SETs, PLAYs and
            // COMMITs name with the naming messages (SV-083: version-1 records, named from the session's table too); a ring
            // act's, those and its ring form — every LIST and COMMIT of the act (C3 SVR)
            val project: (JsonObject) -> List<String> = when (spec) {
                is ShipVectors.Spec -> ShipVectors::programs
                // C3 DM-2bF (decisions FA 4): a records act's, those and the whole of what it writes into the cache
                is ShipVectors.RingSpec -> if (spec.stage == 6) ShipVectors::rowsForms else if (wm.damage.core.motion.ScrollEffects.hasRecords(spec.effect)) ShipVectors::recordsForms else ShipVectors::ringForms
                // C4 K3F: a stage-6 act's (Main on text rows), those and what it writes into the cache from 94,208 on — the row
                // tables, the face block and the records are named by the ROWS segments alone
                is ShipVectors.ScrollSpec -> if (spec.stage == 6) ShipVectors::rowsForms else ShipVectors::namedPrograms
                is ShipVectors.ListSpec -> if (spec.stage == 6) ShipVectors::rowsForms else ShipVectors::ringForms
                is ShipVectors.WheelSpec -> ShipVectors::wheelForms
                else -> ShipVectors::namedPrograms
            }
            val steps = got.vector["steps"]!!.jsonArray.size
            if (dump != null) {
                val p = dump.resolve("${spec.name}.json")
                val merged = ShipVectors.merged(p, got.vector)
                Files.writeString(p, ShipVectors.format(merged))
                val kept = merged["steps"]!!.jsonArray.count { filled(it.jsonObject) }
                println("ShipVectors: wrote ${p.fileName}: $steps steps ($kept expectations kept), ${Files.size(p)} B; " +
                    "program records ${if (spec is ShipVectors.Spec) ShipVectors.programBytes(got.vector) else ShipVectors.namedProgramBytes(got.vector)} B; " +
                    "${got.owed.joinToString(" | ")}; the model's C: ${got.halves.joinToString(" | ")}")
                continue
            }
            val f = vectorDir().resolve("${spec.name}.json")
            if (!Files.exists(f)) { problems += "${spec.name}: no file — the act the shell plays is in no vector (DAMAGE_SHIP_DUMP writes it)"; continue }
            val want = project(Json.parseToJsonElement(Files.readString(f)).jsonObject)
            val now = project(got.vector)
            if (want.isEmpty()) problems += "${spec.name}: the file holds no program"
            // (C3 FF's exception for the act the fast-path fit moved went with C3 SVR's merge, C3 MX2's for the acts Matrix
            // and X1MX2 moved with C3 SV2, K1-2 stage 1's for the acts that stage Main with C3 SV3, and K1-2 stage 3a's for
            // the acts whose tap opens Settings with K1-2 stage 4f, stage FIT's for Main's Matrix and Scramble at 352 with
            // FIT-L, stage A1F's for the act A1's new tier rows moved with stage A2's fill, and stage MK's for the K line's
            // stage-6 acts A1's count moved with MK's post-fill step: their inputs are written again, so they are compared
            // as every act is)
            if (want != now) problems += "${spec.name}: the program bytes the shell sends today differ from the file's inputs " +
                "(${now.size} against ${want.size}; first difference at ${now.indices.firstOrNull { it >= want.size || now[it] != want[it] } ?: want.size}) — regenerate it"
        }
        println("ConformanceVectorTest: ${specs.size} shipped acts played again${if (repeat > 1) " $repeat times each (${problems.size} problem(s))" else ""}${dump?.let { ", written to $it" } ?: ", their programs compared with the files"}")
        assertEquals(emptyList(), problems, "the ship vectors:\n" + problems.joinToString("\n"))
    }

    /** Build C4 (`FIRMWARE.md` §8.10, `v6-rows-pic`): a vector's `"same"` key names pairs of its steps whose answers are
     *  equal — each lens's shadow and panel, at each of its feature sets — here on the model, every step run whether
     *  filled or not (§8.5's claim is the model's as much as the C's); `v6-rows-pic` and `v6-rows-place` carry the key.
     *  `DAMAGE_VECTOR_DIR` points the class at another set's inputs. Every step of a `v6-` vector is run too (an op the
     *  runner does not know is a problem), and RIGHT's return codes and refusal record per step are printed. */
    @Test
    fun theSameKeysStepsAnswerAlike_8_10() {
        val problems = ArrayList<String>()
        var pairs = 0
        // §12.13 (AK1a): a v7 input's sets answer alike at every step (shadow, panel, the refusal record, the codes), and
        // a "pair" key's two vectors (two wake schedules) end alike — the model's half of what the fork's runner fills
        val finals = HashMap<String, MutableList<Pair<String, Any>>>()
        for (f in vectorFiles(vectorDir())) {
            val vec = Json.parseToJsonElement(Files.readString(f)).jsonObject
            val name = vec["name"]!!.jsonPrimitive.content
            val same = vec["same"]?.jsonArray?.map { p -> p.jsonArray.map { it.jsonPrimitive.int } }
            val v7 = name.startsWith("v7-")
            val v8 = name.startsWith("v8-")
            if (same == null && !name.startsWith("v6-") && !v7 && !v8) continue
            // §8.10: a v8 input lists the word of the first build that holds BEATS (0x61ffdff), `-none` only builds without bit 26
            if (v8 && featureSets(vec)?.let { fs -> if (name.endsWith("-none")) fs.isNotEmpty() && fs.none { it and BEATS_FEATURE != 0 }
                    else NX_FEATURES in fs && fs.all { it and BEATS_FEATURE != 0 } } != true)
                problems += "$name: its features ${vec["features"]} do not name 0x61ffdff and only builds with bit 26, nor (-none) only builds without it (§8.10)"
            if (name.startsWith("v6-") && featureSets(vec)?.contains(C4_FEATURES) != true) problems += "$name: its features ${vec["features"]} do not list 0x3dff (§8.10)"
            // AK1aF (the lead, D60 (3)): every §12 build's set the inputs answer alike on — 0x11fdff with the three; AK1b-1: a
            // vector that holds BURN every set with bit 16 (verb 8 is 5 without it), `-c4` and `-c5a` only builds without bit 14, 16
            // §14.11: a vector that takes the backdrop 0x22 lists the builds with bit 20 (v7-decay-order's refusals answer 5 on every set)
            // §12.7: a vector that holds model 3 lists the build with bit 17 (0x13fdff) — `-c5d` only builds without it
            val fall = name.startsWith("v7-fall") || name.startsWith("v7-order-fall") || name.startsWith("v7-budget-fall") || name.startsWith("v7-acts-shatter")
            // §13.10 (ruled): a vector that holds TILES lists the build with bit 18 (0x17fdff) — `-c5f` only builds without it
            val tiles = name.startsWith("v7-tiles") || name.startsWith("v7-tl-")
            // §13.10 (ruled): one that holds LINES, or TILES with its streak, overlay or bolt column, the build with both bits
            // (0x1ffdff) — `-c5t` only builds without bit 19
            val lines = name.startsWith("v7-lines-") || name == "v7-tiles-overlay"
            // §8.10: one that holds ROWS' scale, the build with bit 25 (0x61ffdff) — `-c5f` only builds without it
            val scale = name.startsWith("v7-rows-scale")
            val wantSets = if (scale) V7_SCALE_SETS else if (lines) V7_LINES_SETS else if (tiles) V7_TILES_SETS else if (fall) V7_FALL_SETS else if (name.startsWith("v7-decay") && name != "v7-decay-order") V7_DECAY_SETS
                else if (name.startsWith("v7-burn") || name.startsWith("v7-acts-fire") || name == "v7-table-close" || name == "v7-order" || name == "v7-budget") V7_BURN_SETS else V7_INPUT_SETS
            val without = if (name.endsWith("-c4")) 1 shl 14 else if (name.endsWith("-c5a")) 1 shl 16 else if (fall && name.endsWith("-c5d")) 1 shl 17
                else if (scale && name.endsWith("-c5f")) 1 shl 25 else if (tiles && name.endsWith("-c5f")) 1 shl 18 else if (tiles && name.endsWith("-c5t")) 1 shl 19 else 0
            if (v7 && featureSets(vec)?.let { fs -> if (without != 0) fs.none { it and without != 0 } else fs.containsAll(wantSets) } != true)
                problems += "$name: its features ${vec["features"]} list neither every set ${wantSets.map { "0x" + it.toString(16) }} " +
                    "nor (-c4, -c5a, -c5t, -c5f) only builds without bit 14, 16, 19 or 18 and 25 (§12.13, §13.10, §8.10)"
            val steps = vec["steps"]!!.jsonArray
            val contract = vec["contract"]?.jsonPrimitive?.int ?: 1
            val bySet = HashMap<Arm, MutableList<Pair<Int?, List<Any>>>>()
            for (features in featureSets(vec) ?: listOf(null)) for (arm in Arm.entries) {
                val sim = newSim(contract, features)
                var now = 0L
                val answers = steps.mapIndexed { i, stepEl ->
                    val rcs = ArrayList<Int>()
                    for (opEl in stepEl.jsonObject["ops"]!!.jsonArray)
                        now = runOp(sim, arm, opEl.jsonObject, now, rcs) ?: run { problems += "$name step $i: unknown op $opEl"; now }
                    val sent = sim.conformanceSent(arm)
                    sim.conformanceStockCalls(arm)
                    val posts = sim.conformancePosts(arm)
                    if (features == featureSets(vec)?.first() && (arm == Arm.RIGHT || posts.isNotEmpty()))
                        println("v6 model: $name step $i lens $arm rc $rcs ref ${sim.refusalRecord(arm)} sent ${sent.size} B $posts W ${sim.conformancePlan(arm, now)}")
                    if (v7 || v8) listOf(sim.shadowCrc32(arm), sim.panelCrc32(arm), sim.refusalRecord(arm).toList(), rcs.toList(), posts)
                    else sim.shadowCrc32(arm) to sim.panelCrc32(arm)
                }
                if (v7 || v8) {
                    bySet.getOrPut(arm) { ArrayList() } += features to answers
                    vec["pair"]?.jsonPrimitive?.content?.let { p -> finals.getOrPut("$p@$features $arm") { ArrayList() } += name to answers.last() }
                    // a fold pair plays programs that are taken: a refused one ends both alike by drawing nothing
                    if (vec["pair"] != null && answers.any { a -> (a as List<*>)[3].let { rc -> (rc as List<*>).any { (it as Int) < 0 } } })
                        problems += "$name@${features?.let { "0x" + it.toString(16) }} lens $arm: a fold pair has a refused message"
                }
                for ((a, b) in same ?: emptyList()) {
                    pairs++
                    if (answers[a] != answers[b]) problems += "$name@${features?.let { "0x" + it.toString(16) }} lens $arm: steps $a and $b answer " +
                        "${answers[a]} and ${answers[b]} (shadow, panel); its \"same\" key says they are equal"
                }
            }
            for ((arm, runs) in bySet) for ((fs, ans) in runs.drop(1)) {
                val i = ans.indices.firstOrNull { ans[it] != runs[0].second[it] } ?: continue
                problems += "$name lens $arm step $i: 0x${fs?.toString(16)} answers ${ans[i]}, 0x${runs[0].first?.toString(16)} ${runs[0].second[i]} (§12.13, §8.10: the sets answer alike)"
            }
        }
        for ((key, ends) in finals) if (ends.size != 2 || ends[0].second != ends[1].second)
            problems += "pair $key: ${ends.map { it.first }} end ${ends.map { it.second }} (§7.13: two wake schedules, the same P)"
        println("ConformanceVectorTest: $pairs \"same\" step pair(s) compared on the model; ${finals.size} v7 pair end(s)")
        assertEquals(emptyList(), problems, problems.joinToString("\n"))
    }

    /** Every v7 and v8 input says what each engine message is for, and the model and the filled answer are held to it
     *  (`intentProblems`); `v7-shrink-path`'s Warp cases are `Transitions`' Warp (`warpProblems`). */
    @Test
    fun theV7InputsSayWhatEachMessageIsFor_AK1aF() {
        val problems = ArrayList<String>()
        var n = 0
        for (f in vectorFiles(vectorDir())) {
            val vec = Json.parseToJsonElement(Files.readString(f)).jsonObject
            val name = vec["name"]!!.jsonPrimitive.content
            if (!name.startsWith("v7-") && !name.startsWith("v8-")) continue
            n++
            problems += intentProblems(vec)
            if (name == "v7-shrink-path" && vec["warp"] == null) problems += "$name: no \"warp\" key (Warp's out half: review AK1a-V1 a, finding 2)"
            if (vec["warp"] != null) problems += warpProblems(vec)
        }
        println("ConformanceVectorTest: $n v7 and v8 vector(s) held to their intent")
        assertEquals(emptyList(), problems, problems.joinToString("\n"))
    }

    /** The intent check itself, on vectors built here: a taken case as meant (no problem); the same message meant to be
     *  refused, a message with no intent, a taken case that changes no pixel (a problem each; none when it says why it
     *  draws nothing), and a filled answer that differs from the intent. */
    @Test
    fun aV7IntentIsHeldToTheModelAndTheFilledAnswer_AK1aF() {
        fun h(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        // §7.2: version 2, OWN; one track (200, 100) 120 × 60, backdrop none; SHRINK 5 steps, w 120 → w1, h 60 → h1, centre
        fun shrink(w1: Int, h1: Int, lvl1: Int): ByteArray {
            val seg = byteArrayOf(5, 5, 0, 0) + u16(1) + ByteArray(12) + byteArrayOf(15, lvl1.toByte(), 0, 0) + u16(0) + u16(60) + u16(h1) +
                byteArrayOf(5, 0, 0, 0) + u16(120) + u16(w1) + u16(0) + u16(0)
            val track = byteArrayOf(1, 0xFF.toByte(), 0, 0) + u16(200) + u16(100) + u16(120) + u16(60) + seg
            return byteArrayOf(2, 1) + u16(8 + track.size) + byteArrayOf(1, 0, 0, 0) + track
        }
        fun op(k: String, v: Any) = JsonObject(mapOf(k to when (v) { is String -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); else -> JsonPrimitive(v as Number) }))
        fun step(vararg ops: JsonObject, expect: JsonObject = JsonObject(emptyMap())) = JsonObject(mapOf("ops" to JsonArray(ops.toList()), "expect" to expect))
        fun e(step: Int, op: Int, code: Int, to: Int? = null, still: String? = null) = JsonObject(listOfNotNull("step" to JsonPrimitive(step),
            "op" to JsonPrimitive(op), "code" to JsonPrimitive(code), to?.let { "to" to JsonPrimitive(it) }, still?.let { "still" to JsonPrimitive(it) }).toMap())
        val picture = ByteArray(320 * 480) { (it * 37 + it / 320 * 11).toByte() }
        fun vec(name: String, prog: ByteArray, intent: List<JsonObject>, playExpect: JsonObject = JsonObject(emptyMap())) = JsonObject(mapOf(
            "name" to JsonPrimitive(name), "contract" to JsonPrimitive(2), "panel" to JsonPrimitive(true),
            "features" to JsonArray(listOf(JsonPrimitive(0xFDFF))), "intent" to JsonArray(intent),
            "steps" to JsonArray(listOf(step(op("tick", 1000), op("lease", "acquire"), op("flags", 0x7C),
                op("msg", h(wm.damage.core.wire.CfwModes.keyframe(wm.damage.core.gfx.Zl.encodeCfw(picture)))),
                op("msg", h(byteArrayOf(19) + u16(64) + u16(prog.size) + prog))),
                step(op("tick", 5000), op("msg", h(byteArrayOf(26, 0, 0, 20) + u16(64) + u16(1) + u16(0) + ByteArray(8))), expect = playExpect)) +
                listOf(5020L, 5040L, 5060L, 5080L).map { step(op("tick", it), op("wake", true)) })))
        val moves = shrink(30, 15, 9); val still = shrink(120, 60, 15)
        assertEquals(emptyList(), intentProblems(vec("v7-a", moves, listOf(e(1, 1, 0, 5)))), "a taken case as meant")
        assertTrue(intentProblems(vec("v7-b", moves, listOf(e(1, 1, 12)))).any { "the model answers 0, the input means 12" in it })
        assertTrue(intentProblems(vec("v7-c", moves, emptyList())).any { "an engine message with no intent" in it })
        assertTrue(intentProblems(vec("v7-d", still, listOf(e(1, 1, 0, 5)))).any { "changes no pixel" in it }, "a still case")
        assertEquals(emptyList(), intentProblems(vec("v7-e", still, listOf(e(1, 1, 0, 5, "meant to draw nothing")))), "a still case that says why")
        val c12 = Json.parseToJsonElement("""{"rc": {"L": [-1], "R": [-1]}, "ref": {"L": [26, 12, 1, 0], "R": [26, 12, 1, 0]}}""").jsonObject
        assertTrue(intentProblems(vec("v7-f", moves, listOf(e(1, 1, 0, 5)), c12)).any { "the C answers 12, the input means 0" in it }, "a filled answer")
        // a schedule (§8.6) is held to a level it posts: a BEATS of depth 10 at b 50, and one of depth 1, which rounds to b
        fun beats(name: String, depth: Int, still: String? = null) = JsonObject(vec(name, moves, listOf(e(1, 0, 0, 1, still))) + mapOf(
            "features" to JsonArray(listOf(JsonPrimitive(NX_FEATURES))), "steps" to JsonArray(listOf(
                step(op("tick", 1000), op("lease", "acquire"), op("flags", 0xFC), op("msg", h(wm.damage.core.wire.CfwModes.keyframe(wm.damage.core.gfx.Zl.encodeCfw(picture))))),
                step(op("msg", h(wm.damage.core.wire.CfwModes.motionBeats(0, 0, 100, listOf(wm.damage.core.wire.CfwModes.Beat(0, depth))))), op("tick", 1000), op("wake", true))))))
        assertEquals(emptyList(), intentProblems(beats("v8-a", 10)), "a taken schedule that posts")
        assertTrue(intentProblems(beats("v8-b", 1)).any { "posts no level" in it }, "one that posts nothing")
        assertEquals(emptyList(), intentProblems(beats("v8-c", 1, "50 · 1 / 100 rounds to 0")), "one that says why it posts nothing")
        assertTrue(intentProblems(JsonObject(mapOf("name" to JsonPrimitive("v7-g"), "steps" to JsonArray(emptyList())))).any { "no \"intent\" key" in it })
    }

    /** [vec]'s "intent" (written by `make_vectors.py`): each entry names a message by step and op, the code it is meant to
     *  get (0 taken, else the refusal's reason) and, for a taken case, the last step of its changed-pixel window ("to").
     *  The model is run at the vector's first set on both lenses: each message's code must be the entry's, and where the step is filled the C's
     *  (its "rc", and its "ref" for the step's last refused message) too; a taken case must change a pixel of the picture
     *  (the filled "P" where the step is filled, else the model's) at one of its steps — or, where it carries Pulse's
     *  schedule (§8.6), post a level (the filled "B", else the model's) — unless the entry says why it does
     *  not ("still"); every engine message (modes 26, 27) has an entry and every other message is taken. */
    private fun intentProblems(vec: JsonObject): List<String> {
        val out = ArrayList<String>()
        val name = vec["name"]!!.jsonPrimitive.content
        val steps = vec["steps"]!!.jsonArray
        val intent = vec["intent"]?.jsonArray ?: return listOf("$name: no \"intent\" key — every v7 message says what it is for (AK1aF)")
        val named = intent.associate { el -> el.jsonObject.let { (it["step"]!!.jsonPrimitive.int to it["op"]!!.jsonPrimitive.int) to it } }
        if (named.size != intent.size) out += "$name: two \"intent\" entries name one message"
        for (arm in Arm.entries) {
            val lens = if (arm == Arm.LEFT) "L" else "R"
            val sim = newSim(vec["contract"]?.jsonPrimitive?.int ?: 1, featureSets(vec)?.first())
            var now = 0L
            val codes = HashMap<Pair<Int, Int>, Int>()
            val levels = ArrayList<List<Int>>()
            fun filled(i: Int) = (steps[i].jsonObject["expect"] as? JsonObject)?.takeIf { it.isNotEmpty() }
            val panels = steps.mapIndexed { i, stepEl ->
                val rcs = ArrayList<Int>()
                stepEl.jsonObject["ops"]!!.jsonArray.forEachIndexed { j, opEl ->
                    val before = rcs.size
                    now = runOp(sim, arm, opEl.jsonObject, now, rcs) ?: run { out += "$name step $i: unknown op $opEl"; now }
                    if (rcs.size > before) codes[i to j] = if (rcs.last() == 0) 0 else sim.refusalRecord(arm)[1]
                }
                val posts = sim.conformancePosts(arm)
                levels += filled(i)?.let { e -> e["B"]?.jsonObject?.get(lens)?.jsonArray?.map { it.jsonPrimitive.int } ?: emptyList() } ?: posts
                filled(i)?.get("P")?.jsonObject?.get(lens)?.jsonPrimitive?.content ?: "%08x".format(sim.panelCrc32(arm))
            }
            steps.forEachIndexed { i, stepEl ->
                val rcC = filled(i)?.get("rc")?.jsonObject?.get(lens)?.jsonArray?.map { it.jsonPrimitive.int }
                val refC = filled(i)?.get("ref")?.jsonObject?.get(lens)?.jsonArray?.getOrNull(1)?.jsonPrimitive?.int
                var k = 0
                stepEl.jsonObject["ops"]!!.jsonArray.forEachIndexed { j, opEl ->
                    val m = opEl.jsonObject["msg"]?.jsonPrimitive?.content ?: return@forEachIndexed
                    val mi = k++
                    val en = named[i to j]
                    val got = codes[i to j]
                    if (en == null) {
                        if (m.startsWith("1a") || m.startsWith("1b")) out += "$name step $i op $j: an engine message with no intent"
                        else if (got != 0) out += "$name step $i op $j lens $lens: message 0x${m.take(2)} is refused ($got) and names no intent"
                        return@forEachIndexed
                    }
                    val want = en["code"]!!.jsonPrimitive.int
                    if (got != want) out += "$name step $i op $j lens $lens: the model answers $got, the input means $want"
                    if (rcC != null) {
                        val rc = rcC.getOrNull(mi)
                        // the step's refusal record is its last refusal's: a reason is read for that message only (−1: refused)
                        val c = when { rc == null -> null; rc == 0 -> 0; rcC.indexOfLast { it != 0 } == mi -> refC; else -> -1 }
                        if (c == null || (c != want && !(c == -1 && want != 0))) out += "$name step $i op $j lens $lens: the C answers ${c ?: "nothing"}, the input means $want"
                    }
                    val to = en["to"]?.jsonPrimitive?.int
                    if (want == 0 && to != null && en["still"] == null && wm.damage.core.wire.CfwModes.carriesPulse(hex(m))) {
                        if ((i..minOf(to, steps.size - 1)).all { levels[it].isEmpty() }) out += "$name step $i lens $lens: a taken schedule (steps $i..$to) posts no level"
                    } else if (want == 0 && to != null && en["still"] == null && i > 0 && (i..minOf(to, steps.size - 1)).all { panels[it] == panels[i - 1] })
                        out += "$name step $i lens $lens: a taken case (steps $i..$to) changes no pixel of the picture"
                }
            }
        }
        return out
    }

    /** Review AK1a-V1 a, finding 2: each "warp" entry [H, the table's off4, the program's off4] of a v7 input is Warp's out
     *  half as the phone builds it — `Transitions.build` at the Select tier's defaults (`ShellSettings`) over the panel's
     *  width at height H, laid out from that off4 — byte for byte in the cache the vector's mode-19 writes leave, and a
     *  PLAY names the program. */
    private fun warpProblems(vec: JsonObject): List<String> {
        val out = ArrayList<String>()
        val name = vec["name"]!!.jsonPrimitive.content
        val cache = ByteArray(256 * 1024)
        val played = HashSet<Int>()
        fun u16(b: ByteArray, p: Int) = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8)
        for (st in vec["steps"]!!.jsonArray) for (op in st.jsonObject["ops"]!!.jsonArray) {
            val b = op.jsonObject["msg"]?.jsonPrimitive?.content?.let { hex(it) } ?: continue
            when (b[0].toInt() and 0xFF) {
                19 -> { var p = 1; while (p + 4 <= b.size) { val o4 = u16(b, p); val n = u16(b, p + 2); b.copyInto(cache, o4 * 4, p + 4, p + 4 + n); p += 4 + n } }
                26 -> if (b[1].toInt() == 0) played += u16(b, 4)
            }
        }
        val s = wm.damage.core.shell.ShellSettings()
        for (w in vec["warp"]!!.jsonArray) {
            val (h, at4, p4) = w.jsonArray.map { it.jsonPrimitive.int }
            val area = wm.damage.core.geom.Rect(0, 0, wm.damage.core.geom.Geometry.PANEL_W, h)
            val warp = wm.damage.core.motion.Transitions.Effect.WARP
            val b = wm.damage.core.motion.Transitions.build(WARP_FX, warp, false, area, wm.damage.core.motion.Transitions.timingFor(warp,
                s.lengthOf(wm.damage.core.motion.Transitions.Tier.SELECT), s.framesOf(wm.damage.core.motion.Transitions.Tier.SELECT), area), at4, 64 * 1024)
            if (b.out.at != p4) out += "$name: Warp at height $h — Transitions lays its out half at off4 ${b.out.at}, the vector names $p4"
            for ((o4, rec) in b.out.records) if (!cache.copyOfRange(o4 * 4, o4 * 4 + rec.size).contentEquals(rec))
                out += "$name: Warp at height $h — the ${rec.size} B at off4 $o4 are not Transitions' out half"
            if (p4 !in played) out += "$name: Warp at height $h — no PLAY names off4 $p4"
        }
        return out
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }

    private companion object {
        /** `FIRMWARE.md` §5.1: today's 0x7f plus bit 7 ENGINE and bit 8 the riders (bit 9 is not in C1). */
        const val C1_FEATURES = 0x1FF
        /** `FIRMWARE.md` §12.10: a build with the four §12 bits (14–17). */
        const val C5_FEATURES = 0x3FDFF
        /** §12.13 (the lead, D60 (3)): 0x1fdff with bit 20 (decay) — the image planned for his glasses. */
        const val C5D_FEATURES = 0x11FDFF
        /** §12.13 (AK1aF; the lead, D60 (3)): the sets every v7 input lists — bits 14 and 15, with 16, with 16 and 20 (decay),
         *  with 16, 17 and 20 (the fall too), all four §12 bits. */
        val V7_INPUT_SETS = listOf(0xFDFF, 0x1FDFF, C5D_FEATURES, C5F_FEATURES, C5_FEATURES)
        /** Stage AK1b-1: the sets a v7 input that holds BURN lists — the builds with bit 16. */
        val V7_BURN_SETS = listOf(0x1FDFF, C5D_FEATURES, C5F_FEATURES, C5_FEATURES)
        /** §14.11: the sets a v7 input that takes the backdrop decay (0x22) lists — the builds with bit 20. */
        val V7_DECAY_SETS = listOf(C5D_FEATURES, C5F_FEATURES)
        /** §12.10: 0x11fdff with bit 17 (the fall) — the set a build with model 3 reports; a v7 input that holds model 3 lists it alone. */
        const val C5F_FEATURES = 0x13FDFF
        val V7_FALL_SETS = listOf(C5F_FEATURES)
        /** §13.10 (ruled): 0x13fdff with bit 18 (TILES) — the set a TILES build reports; a v7 input that holds TILES lists it alone. */
        val V7_TILES_SETS = listOf(0x17FDFF)
        /** §13.10 (ruled): 0x17fdff with bit 19 (LINES) — the set a build with both bits reports; a v7 input that holds LINES,
         *  or TILES with its streak, overlay or bolt column, lists it alone. */
        val V7_LINES_SETS = listOf(0x1FFDFF)
        /** §8.10: 0x1ffdff with bits 25 (ROWS' scale) and 26 (BEATS) — a v7 input that holds the scale lists it alone. */
        val V7_SCALE_SETS = listOf(0x61FFDFF)
        /** The files whose lists do not name [C5D_FEATURES] — each answers otherwise on it (measured: the fork's
         *  host build at 0x11fdff, its filter off), by design; TILES' and LINES' names inferred, not run at that build
         *  (verb 9 is 5 without bit 18, verb 10 without bit 19, §13.10); so are ROWS' scale's (opt bit 0 is 5 without bit 25). */
        val KEEP_WITHOUT_C5D = mapOf(
            "v5-pieces-old" to "it sends `src` 16, a value bit 14 defines (§12.13)",
            "v5-shrink" to "it sends `src` 16, a value bit 14 defines (§12.13)",
            "v7-after-c4" to "its waiting programs are refused 12 without bit 14 and taken with it",
            "v7-order-c4" to "each value it sends is one bit 14 defines",
            "v7-order-c5a" to "verb 8 is refused 5 only on a build without bit 16") +
            (listOf("v7-fall-old", "v7-fall-old-fold-a", "v7-fall-old-fold-b", "v7-fall-new", "v7-order-fall", "v7-budget-fall") +
                listOf(352, 480).flatMap { h -> listOf("v7-acts-shatter-$h", "v7-acts-shatter-$h-late") })
                .associateWith { "model 3 is refused 5 on a build without bit 17, which 0x11fdff lacks (§12.10)" } +
            (listOf("v7-tiles-grid", "v7-tiles-record", "v7-tiles-mask", "v7-tiles-sched", "v7-tiles-fold-frame", "v7-tl-order", "v7-tl-budget",
                "v7-tiles-specks", "v7-tiles-depth", "v7-tiles-bounds", "v7-tiles-edges", "v7-tiles-largest", "v7-tiles-waits", "v7-tiles-walk",
                "v7-tiles-take", "v7-tl-acts-dust-352-back") +
                listOf("swarm", "dust", "hologram").flatMap { e -> listOf(352, 480).flatMap { h -> listOf("v7-tl-acts-$e-$h", "v7-tl-acts-$e-$h-late") } } +
                listOf("random", "sweep", "radial").flatMap { f -> listOf("v7-tiles-fold-$f-a", "v7-tiles-fold-$f-b") } +
                listOf("flock", "drift", "radial", "twinkle").flatMap { f -> listOf("v7-tiles-specks-fold-$f-a", "v7-tiles-specks-fold-$f-b") })
                .associateWith { "verb 9 is refused 5 on a build without bit 18 (§13.10)" } +
            (listOf("table", "wu", "mesh", "bolt", "bound", "order", "budget", "streak", "readings").map { "v7-lines-$it" } + "v7-tiles-overlay" +
                listOf("mesh", "bolt", "arc", "streak", "overlay", "column").flatMap { f -> listOf("v7-lines-fold-$f-a", "v7-lines-fold-$f-b") })
                .associateWith { "LINES and TILES' streak, overlay and bolt column are refused 5 on a build without bit 19 (§13.10)" } +
            listOf("v7-rows-scale", "v7-rows-scale-pic", "v7-rows-scale-order", "v7-rows-scale-budget")
                .associateWith { "ROWS' scale is refused 5 on a build without bit 25 (§8.7)" } +
            listOf("play", "replace", "release", "fail").associate { "v8-beats-$it" to "sub 10 is an unknown sub on a build without bit 26 (§8.6)" }
        /** The files whose lists do not name [C5F_FEATURES] — each answers otherwise on it (measured: the fork's
         *  host build at 0x13fdff, its filter off), by design; TILES' and LINES' names inferred, not run at that build
         *  (verb 9 is 5 without bit 18, verb 10 without bit 19, §13.10); so are ROWS' scale's (opt bit 0 is 5 without bit 25). */
        val KEEP_WITHOUT_C5F = KEEP_WITHOUT_C5D.filterValues { !it.startsWith("model 3 is refused") } +
            ("v7-order-fall-c5d" to "it sends model 3 as a refused value, which bit 17 defines (§12.10)")
        /** The capability token Warp's out half is built with (TransitionsTest's). */
        val WARP_FX = wm.damage.core.motion.Motion.effects(wm.damage.core.wire.DamageMsg.Caps(2, 0xdff),
            wm.damage.core.wire.DamageMsg.FLAG_DRAW2 or wm.damage.core.wire.DamageMsg.FLAG_ENGINE or wm.damage.core.wire.DamageMsg.FLAG_EFFECTS)
        /** §6.8: C2 adds bit 10 (bit 9, the link item, still out). */
        const val BIND_FEATURE = 1 shl 10
        const val C2_FEATURES = 0x5FF
        /** §7.9: C3 adds bit 11. */
        const val C3_FEATURES = 0xDFF
        /** §8.7: C4 adds bit 12 (ROWS) and bit 13 (PULSE); `make_vectors.py` lists it in every v3–v5 vector and is every
         *  v6 vector's own (§8.10). */
        const val C4_FEATURES = 0x3DFF
        /** Stage X3D's model-follows-§7.3 file (`make_vectors.py`): a hinted present with an owner open (the R1.21 row's
         *  names). */
        const val X3_HINT = "v5-x3-hint"
        /** §8.7, §8.10: 0x1ffdff with bit 25 (`scale`) and bit 26 (BEATS) — the next image's word, which a v8 input lists. */
        const val NX_FEATURES = 0x61FFDFF
        const val BEATS_FEATURE = 1 shl 26
        /** §7.13's four fold pairs (`make_vectors.py`'s `"pair"` keys). */
        val FOLD_PAIRS = setOf("v5-fold-dim", "v5-fold-pieces", "v5-fold-rain", "v5-fold-shrink")
    }
}
