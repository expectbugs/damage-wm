package wm.damage.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.transport.Arm
import wm.damage.core.wire.AaFrame
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.SettingsMsg

/**
 * C4 K4dG (D148 finding 1; `FIRMWARE.md` §6.5, the two senders interleave): the fork's runner filled
 * `v6-ship-scroll-none-rows-352` step 6 with the notch's END body (sequence 3, outcome 0) BEFORE the COMMIT's body (sequence
 * 2, outcome 3). Here the shell is handed that order: Main on text rows at stage 6 under Depth, each COMMIT's body held at
 * the radio until its instance's END body has passed and given right after it. (Under None the rig's COMMIT lands after the
 * one step has been drawn — 8 notches of 8 on the PC — and the firmware then sends no END body at all, so None cannot give
 * the order here; under Depth both bodies always come, and the lone SETTLE waits past the END: `LocalRules.qFor`.) A
 * telemetry answer that comes while a body is held is held too and given after the two, as on the glasses, where the two
 * bodies go out in one message's handling: one answered between them would have field 31 above the held sequence, and the
 * gap rule (`CfwTransportBase.noteMotionGaps`) would journal it "not received" a moment before it comes. On every
 * notch the motion is closed once, nothing is counted lost (no `commitUnconfirmed`, no snap-back, no
 * gap at the telemetry read that follows) and the journal says nothing the body readers say only on a fault (a divergence, a
 * snap-back, a gap, a body not compared, a short or long count). Context for the reader: Adam's own glasses on his own firmware
 * fork; the PC's model of them; nothing contacts a device.
 */
class ReportOrderShellTest {

    private val body = Regex("""^seq (\d+) slot 0 tag 0x([0-9a-f]{4}) (drew its last step|committed|closed while drawing)""")

    @Test
    fun anEndBodyAheadOfItsCommitsClosesTheMotionOnceAndCountsNothingLost_K4dG(): Unit = runBlocking {
        val r = TransitionShellTest.Rig(features = 0x1dff, stage = 6, kib256 = true, nRows = 7, text = CodeFace())
        try {
            val rig = r.t as StartRig
            r.upAt(352) { it.copy(scrollEffect = ScrollEffect.DEPTH.id) }
            r.until("Main's entries live on RIGHT") { r.sim.bindForTest(Arm.RIGHT).field39() and 0x30 == 0x30 }
            r.until("the notice's lane done, no cache work") { r.onLoop { r.shell.noticeLaneDoneForTest() && r.shell.wheelLaneDoneForTest() && !r.shell.cacheWorkInFlight } }
            r.settle("ready")
            val t = r.onLoop { r.shell.mainBinding.staging?.let { s -> if (s.textRows != null) s.t else null } } ?: error("Main is not on text rows at stage 6")

            val holding = AtomicBoolean(false)
            val held = ConcurrentHashMap<Int, Pair<Arm, ByteArray>>()       // a COMMIT's body, by its tag (S), until its END body passes
            val given = ConcurrentHashMap.newKeySet<Int>()                     // the tags handed END first, then the COMMIT's
            val telemetry = AtomicInteger()
            val reads = java.util.concurrent.ConcurrentLinkedQueue<Pair<Arm, ByteArray>>()   // telemetry answers that came while a body was held
            rig.onNotify = { a, p ->
                val b = if (StartRig.sid(p) == SettingsMsg.SID && p.size >= AaFrame.HEADER + AaFrame.CRC) StartRig.body(p) else null
                val read = b != null && DamageMsg.parseTelemetry(b) != null
                if (read && DamageMsg.parseTelemetry(b!!)?.motionSeq != null) telemetry.incrementAndGet()
                val m = b?.let { DamageMsg.parseMotion(it) }
                val tag = m?.tag
                when {
                    read && held.isNotEmpty() -> { reads += a to p; null }
                    !holding.get() || m == null || m.slot != 0 || tag == null -> p
                    m.outcome == DamageMsg.OUTCOME_COMMITTED && (m.drawn ?: 0L) + (m.folded ?: 0L) < t -> { held[tag] = a to p; null }
                    m.outcome == DamageMsg.OUTCOME_DREW || m.outcome == DamageMsg.OUTCOME_CLOSED -> {
                        val h = held.remove(tag)
                        if (h == null) p else {
                            if (m.outcome == DamageMsg.OUTCOME_DREW) given += tag
                            r.scope.launch { rig.deliver(a, p); rig.deliver(h.first, h.second); while (true) { val q = reads.poll() ?: break; rig.deliver(q.first, q.second) } }
                            null
                        }
                    }
                    else -> p
                }
            }
            val kinds = listOf("motion", "divergence", "snapback", "local")
            val before = kinds.associateWith { r.notes(it).size }
            val counts0 = r.onLoop { r.shell.localCountsForTest() }
            holding.set(true)
            var row = r.row()
            check(row == 0) { "Main at row $row, not 0" }
            for (k in 0 until 8) {
                val to = if (k % 2 == 0) row + 1 else row - 1
                r.fire(if (k % 2 == 0) CfwModes.EV_UPROLL else CfwModes.EV_DOWNROLL)
                // stage FLK3B: the burst, the row and quiescence in one evaluation on the loop ([TransitionShellTest.Rig.untilIdle])
                r.untilIdle("notch $k: the burst closed, the engine idle, row $to, no body held", beside = { held.isEmpty() && reads.isEmpty() &&
                    synchronized(r.sim) { Arm.entries.none { a -> r.sim.motionForTest(a).slots[0]?.drawing == true } } }) {
                    !r.shell.localBurstOpenForTest() && r.shell.mainBoundForTest().second == to }
                r.settle("notch $k")
                row = to
            }
            holding.set(false)
            val read0 = telemetry.get()
            r.t.devProbe("telemetry", "read")
            r.until("the telemetry read answered") { telemetry.get() > read0 }
            r.settle("after the telemetry read")

            val new = kinds.associateWith { r.notes(it).drop(before[it]!!) }
            val bodies = new["motion"]!!.mapNotNull { body.find(it)?.groupValues }
            assertTrue(given.isNotEmpty(), "the order END, then the COMMIT's body, was never given (every COMMIT came after its step): ${new["motion"]}")
            for (tag in given) {
                val mine = bodies.filter { it[2].toInt(16) == tag }
                assertEquals(listOf("drew its last step", "committed"), mine.map { it[3] }, "tag 0x%04x: its END body, then its COMMIT's, as handed".format(tag))
                assertTrue(mine[0][1].toLong() > mine[1][1].toLong(), "tag 0x%04x: the higher sequence first (${mine.map { it[1] }})".format(tag))
            }
            // closed once: one COMMIT's body and at most one END body a notch, none closed
            val byTag = bodies.groupBy { it[2].toInt(16) }
            assertEquals(8, byTag.size, "eight notches, eight tags in slot 0: ${new["motion"]}")
            for ((tag, bs) in byTag) {
                assertEquals(1, bs.count { it[3] == "committed" }, "tag 0x%04x: one COMMIT's body".format(tag))
                assertTrue(bs.count { it[3] == "drew its last step" } <= 1 && bs.none { it[3] == "closed while drawing" }, "tag 0x%04x: closed once: ${bs.map { it[0] }}".format(tag))
            }
            // nothing counted lost
            val counts = r.onLoop { r.shell.localCountsForTest() }
            for (c in listOf("commitUnconfirmed", "snapback.burst-end", "snapback.refused", "closedCommitted", "localClosedShort", "localClosedAtEnd"))
                assertEquals(counts0[c] ?: 0, counts[c] ?: 0, "the local rules' count $c")
            // the journal says nothing a fault would
            assertEquals(emptyList(), new["divergence"]!! + new["snapback"]!!, "no divergence, no snap-back")
            assertEquals(emptyList(), new["motion"]!!.filter { body.find(it) == null && it.startsWith("seq ").not() }, "no motion note but the bodies themselves (a gap, a body not compared)")
            assertEquals(emptyList(), new["local"]!!.filter { "slot 0" in it || "COMMIT" in it }, "no local note on a body or a COMMIT")
            println("K4dG: ${given.size} of 8 notches handed END first, then the COMMIT's body; bodies ${bodies.map { "seq ${it[1]} tag ${it[2]} ${it[3]}" }}")
        } finally { r.close() }
    }
}
