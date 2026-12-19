package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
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
import wm.damage.core.gfx.Zl
import wm.damage.core.local.BoundList
import wm.damage.core.motion.Motion
import wm.damage.core.motion.MotionProgram
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.motion.TransitionRehearsal
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.shell.WindowListCheck
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.Pb

/**
 * The `v7-decay-doc-*` inputs (`FIRMWARE.md` §14.11; §7.11 "A document", §14.9 Trails): a scrolled document's bound pans
 * with Trails — the shell's own `docPan` programs, a document staged off the shell by `ListStaging.buildWindow`
 * ([DocPanRig]) with the decay asked — played on the model at the decay's build set: the staging written, its list and
 * entries SET, notches through the ring's hook, the phone's COMMITs while a pan draws and at its HOLD, steps the engine
 * passes over, SETTLE. Inputs only: the fork's runner fills the expectations. Context for the reader: Adam's own glasses
 * on his own firmware fork; nothing here contacts a device.
 *
 * `DAMAGE_V7_DECAY_DOC=DIR` writes them into DIR (never `firmware/vectors/`); otherwise the committed
 * `v7-decay-doc-*` files, once there are any, must be exactly these inputs.
 */
class DocDecayVectorsTest {
    @Test
    fun theDocumentDecayInputsAreTheShellsOwnPans_TRD() {
        val acts = DocDecayVectors.acts()
        assertEquals(listOf("v7-decay-doc-page-352", "v7-decay-doc-pane-480"), acts.map { it.name })
        for (a in acts) {
            println("${a.name}: ${a.vector["steps"]!!.jsonArray.size} steps\n${a.notes.joinToString("\n")}")
            assertTrue(a.fires.count { it.p != null } >= 5, "${a.name}: the notches drawn")
            for (f in a.fires) assertEquals(10 to 1, (f.prog.tracks.single().backdrop as? Motion.Backdrop.Decay)?.let { it.f to it.s }, "${a.name} S ${f.s}: the pan's one track decays")
        }
        System.getenv("DAMAGE_V7_DECAY_DOC")?.let { dir ->
            val d = Path.of(dir).toAbsolutePath()
            assertTrue(Files.isDirectory(d) && !d.endsWith("vectors"), "DAMAGE_V7_DECAY_DOC=$d: a directory, never the vectors'")
            for (a in acts) Files.writeString(d.resolve("${a.name}.json"), a.vector.toString())
            println("DocDecayVectorsTest: ${acts.size} v7-decay-doc inputs written to $d")
            return
        }
        var d: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (d != null && !Files.isDirectory(d.resolve("firmware/vectors"))) d = d.parent
        val repo = d?.resolve("firmware/vectors") ?: return
        val committed = Files.list(repo).use { s -> s.filter { it.fileName.toString().startsWith("v7-decay-doc-") }.toList() }
            .associate { it.fileName.toString().removeSuffix(".json") to Json.parseToJsonElement(Files.readString(it)).jsonObject }
        if (committed.isEmpty()) { println("DocDecayVectorsTest: no v7-decay-doc input committed yet"); return }
        assertEquals(acts.map { it.name }.toSet(), committed.keys, "the committed v7-decay-doc inputs are the writer's")
        for (a in acts) {
            val c = committed.getValue(a.name)
            for (k in a.vector.keys) if (k != "steps") assertEquals(a.vector[k], c[k], "${a.name}: its \"$k\"")
            val mine = a.vector["steps"]!!.jsonArray; val theirs = c["steps"]!!.jsonArray
            assertEquals(mine.size, theirs.size, "${a.name}: its steps")
            for (i in mine.indices) assertEquals(mine[i].jsonObject["ops"], theirs[i].jsonObject["ops"], "${a.name} step $i: its inputs")
        }
    }
}

/** The writer of the `v7-decay-doc-*` inputs ([DocDecayVectorsTest]). */
internal object DocDecayVectors {
    /** The decay's build (`FIRMWARE.md` §14.11: "the decay's carry `0x11fdff` and `0x13fdff` today"), the model's word. */
    private const val FEATURES = MainLocalCheck.FEATURES_C5D
    /** The builds the inputs list: the decay's and that build with the fall (0x13fdff, stage VW2: answered as stored). */
    private val SETS = listOf(FEATURES, TransitionRehearsal.C5F_FEATURES)
    /** DRAW2 · ENGINE · BIND · ZWRITE · EFFECTS, stage 6's flags (`FIRMWARE.md` §8.7), as the `v6-pan-*` acts'. */
    private const val FLAGS = 0x7C
    private const val CACHE = CfwModes.CACHE2_MAX_RIDERS
    private const val LIST = WindowListCheck.LIST
    private const val SLOT = ListStaging.SLOT

    class Fired(val down: Boolean, val s: Int, val p: IntArray?, val prog: MotionProgram, val cursor: Int)
    class Act(val name: String, val vector: JsonObject, val notes: List<String>, val fires: List<Fired>)

    fun acts(): List<Act> = listOf(page352(), pane480())

    /** A document at [h] in lines of [lineH] px, 5 a notch, staged with Slide and Trails at 300 ms Auto — the shell's motion
     *  with the row on and bit 20 reported. */
    private fun staged(h: Int, lineH: Int): ListStaging =
        DocPanRig(CodeFace(), h, lineH, 5).staging(ListStaging.ScrollMotion(300, 0, ScrollEffect.SLIDE, trails = true))

    /** A page at 352 (Reader's 30-px lines, 8 shown): a notch committed while it draws, a burst of two, a notch committed
     *  at its HOLD, one more up. */
    private fun page352(): Act {
        val r = Rec("v7-decay-doc-page-352", staged(352, 30))
        r.open()
        val f1 = r.notch(true); r.run(90); r.commit(f1); r.idle(); r.settle()
        val f2 = r.notch(true); r.run(230); val f3 = r.notch(true); r.run(40); r.commit(f2); r.run(80); r.commit(f3); r.idle(); r.settle()
        val f4 = r.notch(false); r.idle(); r.run(30); r.commit(f4); r.settle()
        val f5 = r.notch(false); r.run(90); r.commit(f5); r.idle()
        return r.end()
    }

    /** A pane at 480 (22-px lines): the second and third notch with a step that takes 30 ticks (the engine passes over the
     *  steps between), the first up one with 18. */
    private fun pane480(): Act {
        val r = Rec("v7-decay-doc-pane-480", staged(480, 22))
        r.open()
        val f1 = r.notch(true); r.run(90); r.commit(f1); r.idle(); r.settle()
        val f2 = r.notch(true); r.run(90, 30); r.commit(f2); r.idle(30); r.settle()
        val f3 = r.notch(true); r.run(90, 30); r.commit(f3); r.idle(30); r.settle()
        val f4 = r.notch(false); r.run(90, 18); r.commit(f4); r.idle(18); r.settle()
        val f5 = r.notch(false); r.run(90); r.commit(f5); r.idle()
        return r.end()
    }

    /** Records an act's inputs while playing it on the model at [FEATURES], both lenses: each report checked against
     *  [BoundList.predict], each fire's C against the DSL's, each lens's panel its shadow after SETTLE. */
    private class Rec(val name: String, val ms: ListStaging) {
        private val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = FEATURES; it.clockIsOsTick = true }
        private val bound = ms.boundList(1, list = LIST, entryIds = WindowListCheck.ENTRIES)
        private val doc = ms.docShape ?: error("$name: not a document's staging")
        private val steps = ArrayList<JsonObject>()
        val notes = ArrayList<String>()
        val fires = ArrayList<Fired>()
        private val reports = ArrayList<DamageMsg.Applied>()
        private var now = 1000L
        private var lastWake = 0L
        private var ops = ArrayList<JsonElement>()
        private var s = 0
        /** The cursor the phone shows (its last COMMIT's). */
        private var shown = 0

        private fun op(k: String, v: JsonElement) { ops += JsonObject(mapOf(k to v)) }
        private fun tickTo(t: Long) { if (t != now || steps.isEmpty()) { now = t; op("tick", JsonPrimitive(t)) } }
        /** Ends a step: RIGHT's reports taken; LEFT sends none. */
        private fun step() {
            check(ops.isNotEmpty())
            steps += JsonObject(mapOf("ops" to JsonArray(ops), "expect" to JsonObject(emptyMap())))
            ops = ArrayList()
            check(sim.conformanceSent(Arm.LEFT).isEmpty()) { "$name: LEFT sent a notify" }
            for ((f, b) in sim.conformanceSent(Arm.RIGHT)) if (f != DamageMsg.MOTION_FIELD) reports += DamageMsg.parseApplied(Pb.l(f, b))!!
        }
        private fun msg(m: ByteArray, what: String) {
            op("msg", JsonPrimitive(m.joinToString("") { "%02x".format(it) }))
            for (a in Arm.entries) check(sim.conformanceMessage(a, m, now)) { "$name: $what — $a refused it (${sim.refusalRecord(a)})" }
        }
        private fun say(t: String) { notes += "  step ${steps.size - 1} (tick $now): $t" }

        private fun due(): Long? = Arm.entries.map { sim.conformancePlan(it, now) }.filter { it != MotionSim.PLAN_FOREVER }.minOrNull()
        /** The engine's wakes up to [ticks] from now; with [gap] none nearer than that to the last (a step that takes [gap]
         *  ticks: the engine passes over the steps it was late for). */
        fun run(ticks: Long, gap: Int = 0) {
            val to = now + ticks
            while (true) {
                val at = maxOf(now + (due() ?: break), lastWake + gap)
                if (at > to) break
                wake(at)
            }
            if (to > now) tickTo(to)
        }
        private fun wake(at: Long) {
            tickTo(at); op("wake", JsonPrimitive(true)); lastWake = at
            for (a in Arm.entries) sim.conformanceWake(a, now)
            step()
        }
        fun idle(gap: Int = 0) { var k = 0; while (due() != null) { wake(maxOf(now + due()!!, lastWake + gap)); check(++k < 300) { "$name: the engine never goes idle" } } }

        private fun batch(subs: List<ByteArray>) = CfwModes.batch(subs, engine = true, bind = true)
        private fun cursor(): Int = Arm.entries.map { sim.bindForTest(it).lists[LIST].cursor }.also { check(it[0] == it[1]) { "$name: the lenses' cursors are $it" } }[0]

        /** Step 0: the lease, 256 KiB, the flags, the page in front, a blank keyframe, the staging's blobs (deflated past 64
         *  B), the entries' SETs and the LIST; step 1: the first page drawn by a COMMIT of the up pan at cursor 0. */
        fun open() {
            tickTo(now); op("lease", JsonPrimitive("acquire")); op("cachesize", JsonPrimitive(CACHE / 1024)); op("flags", JsonPrimitive(FLAGS)); op("page", JsonPrimitive(true))
            for (a in Arm.entries) {
                sim.conformanceLease(a, true, now); sim.conformanceControl(a, DamageMsg.OP_CACHE_SIZE, CACHE / 1024, now)
                sim.conformanceControl(a, DamageMsg.OP_FLAGS_SET, FLAGS, now); sim.conformancePage(a, true)
            }
            msg(CfwModes.keyframe(Zl.encodeCfw(ByteArray(320 * 480))), "the keyframe")
            var bytes = 0
            for (b in ms.blobs) {
                check(b.off % 4 == 0) { "$name: ${b.name} at ${b.off}" }
                var p = 0
                while (p < b.bytes.size) {
                    val n = minOf(3000, b.bytes.size - p)
                    val m = CfwModes.cacheUpdate2(listOf(CfwModes.CacheWrite2((b.off + p) / 4, b.bytes.copyOfRange(p, p + n))), CACHE)
                    msg(if (b.bytes.size > 64) CfwModes.zwrite(m) else m, "${b.name} at ${b.off + p}")
                    p += n
                }
                bytes += b.bytes.size
            }
            msg(batch(bound.sets() + bound.listMessage(0)), "the SETs and the LIST")
            step(); say("the session: ${ms.blobs.joinToString { "${it.name} ${it.bytes.size} B at ${it.off}" }}; count ${ms.count}, ${doc.visible} lines shown, ${doc.step} a notch, period ${ms.period}, T ${ms.t}")
            val up = ms.pan(ListStaging.WHOLE, -doc.step)
            val p = ms.params(up, 0) ?: error("$name: no parameters for the first page")
            msg(batch(listOf(bound.listMessage(0), Motion.commit(up.program, SLOT, s, LIST, 0, p), CfwModes.motionDiscard(SLOT, (s + 1 - 0x4000) and 0xFFFF, LIST, 0))), "the first page")
            step(); say("the first page: a COMMIT of the up pan at cursor 0 and DISCARD")
            check(cursor() == 0)
        }

        /** A notch through both lenses' ring hooks; the report is [BoundList.predict]'s. */
        fun notch(down: Boolean): Fired {
            val id = if (down) CfwModes.EV_UPROLL else CfwModes.EV_DOWNROLL
            val e = bound.entryFor(id)!!
            val before = cursor()
            val want = bound.predict(before, e)
            op("input", JsonArray(listOf(CfwModes.DEV_RING, id, 0).map { JsonPrimitive(it) }))
            for (a in Arm.entries) sim.conformanceInput(a, CfwModes.DEV_RING, id.toLong(), 0L, now)
            s++
            reports.clear(); step()
            val r = reports.single()
            check(r.s == s && r.list == LIST && r.entry == e.entry) { "$name: the report ${r.fields} is not S $s of list $LIST, entry ${e.entry}" }
            val f = when (want) {
                is BoundList.Fire.Drew -> {
                    check(r.outcome == 0 && r.cursor == want.cursor && r.prog == want.prog4 && r.params.contentEquals(want.p)) { "$name: ${r.fields}, predicted cursor ${want.cursor} prog ${want.prog4} p ${want.p?.toList()}" }
                    val inst = sim.motionForTest(Arm.RIGHT).slots[SLOT]
                    val c = e.program!!.cost(want.p!!)
                    check(inst != null && inst.local && inst.tag == s && inst.drawing && inst.cost == c) { "$name: no local instance of S $s at the DSL's C $c (${inst?.cost})" }
                    check(c * 100 <= Motion.BUDGET_CAP * ListStaging.BUDGET_PCT) { "$name: C $c past ${ListStaging.BUDGET_PCT} % of the cap" }
                    say("S $s ${if (down) "down" else "up"} from $before: drew, cursor ${want.cursor}, P0 ${want.p[0]}, C $c u = ${"%.1f".format(c * 100.0 / Motion.BUDGET_CAP)} % of the cap")
                    Fired(down, s, want.p, e.program!!, want.cursor)
                }
                is BoundList.Fire.Edge -> { check(r.outcome == 1 && r.cursor == before) { "$name: ${r.fields}, want the edge" }; say("S $s: the edge"); Fired(down, s, null, e.program!!, before) }
                else -> error("$name: $want")
            }
            fires += f
            return f
        }
        /** The phone's answer to [f]: one batch — the LIST with shift 0 and COMMIT. */
        fun commit(f: Fired) {
            shown = f.cursor
            msg(batch(listOf(bound.listMessage(0), Motion.commit(f.prog, SLOT, f.s, LIST, f.cursor, f.p!!))), "COMMIT of S ${f.s}")
            step(); say("COMMIT of S ${f.s}, cursor ${f.cursor}")
        }
        /** SETTLE behind its LIST, as the phone ends a burst (§6.7 P7); every panel is then its shadow. */
        fun settle(after: Long = 300) {
            run(after)
            msg(batch(listOf(bound.listMessage(0), CfwModes.motionSettle(SLOT, (s + 1 - 0x4000) and 0xFFFF, LIST, shown, 256))), "SETTLE")
            step(); say("SETTLE")
            check(cursor() == shown) { "$name: the cursor is ${cursor()}, the page's $shown" }
            for (a in Arm.entries) check(sim.shadowCrc32(a) == sim.panelCrc32(a)) { "$name: $a's panel is not its shadow after SETTLE" }
        }
        fun end(): Act {
            idle(); settle()
            return Act(name, JsonObject(linkedMapOf("name" to JsonPrimitive(name), "steps" to JsonArray(steps), "contract" to JsonPrimitive(2),
                "start" to JsonPrimitive("zero"), "panel" to JsonPrimitive(true), "features" to JsonArray(SETS.map { JsonPrimitive(it) }),
                // no engine message (modes 26, 27) stands alone: every message is meant to be taken
                "intent" to JsonArray(emptyList()))), notes, fires)
        }
    }
}
