package wm.damage.core.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.util.Log

/**
 * The CFW choreography ([CfwTransportBase]) over the byte-exact firmware model
 * — the development transport. Link timing is modeled from the measured
 * numbers (176 ms ack, ~11 KB/s) so the scheduler and telemetry behave
 * realistically; [Timing.instant] turns modeling off for tests.
 */
class SimTransport(
    private val sim: GlassFirmwareSim,
    scope: CoroutineScope,
    private val timing: Timing = Timing(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** FILM F1: the stored ladder record (`LadderRecord`) the base reads at creation and writes with every change, as the
     *  phone's and the PC's data directory hold it — the film's run starts from a stage-5, 256 KiB record. Null (the
     *  default) keeps the record in memory only, as before. */
    c1StageFile: java.nio.file.Path? = null,
    /** FILM F2G (`decisions.md` D121): the mirror is the base's own model, fed each packet this transport wrote, as the
     *  phone's and the PC's radio transports have it: a play the glasses fire themselves ([ringFire]) is never in it, so no
     *  CLOSE is sent for one (`FIRMWARE.md` §5.6, §6.4). False (the default): the glasses' model is the mirror, as before. */
    ownMirror: Boolean = false,
) : CfwTransportBase(scope, "sim", mirrorSim = if (ownMirror) null else sim, c1StageFile = c1StageFile) {

    /** [downMs] and [upMs] (FILM F1): a one-way pipe each way — a packet reaches the model [downMs] after its air time
     *  ends, a notify from the model and the ring's stock message reach the transport [upMs] after they are sent, each
     *  way in order and in flight together (the shell rigs' `LinkRig`). 0, the default, applies a packet at its write and
     *  hands a notify on at once, as before. */
    data class Timing(
        val ackMs: Long = 176,
        val bytesPerSec: Double = 11_000.0,
        val instant: Boolean = false,
        val downMs: Long = 0,
        val upMs: Long = 0,
    )

    /** FILM F1: the pipes of [Timing.downMs] and [Timing.upMs] (null: none). One queue each way, each item with the time it
     *  arrives; one consumer each, so the order is kept. */
    private val down = if (timing.downMs > 0) Channel<Pair<Long, () -> Unit>>(Channel.UNLIMITED) else null
    private val up = if (timing.upMs > 0) Channel<Pair<Long, () -> Unit>>(Channel.UNLIMITED) else null

    init {
        for (ch in listOfNotNull(down, up)) scope.launch { for ((due, f) in ch) { val w = due - clock(); if (w > 0) delay(w); f() } }
    }

    /** FILM F1: one ring gesture as the glasses take it (the shell rigs' `fire`): the record through the input hook on
     *  both lenses in one hold of the model's lock, the clock read inside it, then the ring's own stock message [stockType]
     *  behind the 115 the hook sent (`FIRMWARE.md` §6.1: the hook runs before the stock dispatcher). Returns the fire's
     *  time on [clock]. */
    fun ringFire(eventId: Int, stockType: Int): Long {
        val at = synchronized(sim) {
            val now = clock()
            for (a in Arm.entries) sim.conformanceInput(a, wm.damage.core.wire.CfwModes.DEV_RING, eventId.toLong(), 0, now)
            now
        }
        val u = up
        if (u == null) ringStockForTest(stockType) else u.trySend(clock() + timing.upMs to { ringStockForTest(stockType) })
        return at
    }

    override val instant: Boolean get() = timing.instant

    /** Test hook: return false to drop a packet the sim is sending back
     *  (acks included). Null passes everything. */
    @Volatile var notifyFilter: ((Arm, ByteArray) -> Boolean)? = null

    /** The physical link ends out from under the session, as BlueZ's `Connected=false` does: the
     *  seam a test uses to make the keeper rebuild. `ClockedTransport` in the tests has had the
     *  same one-liner; this puts it where every sim-backed rig can reach it. */
    fun endLink(reason: String) { linkUp = false; onLinkDown(reason) }

    /** Stage BW: the sim's radio link, modelled as the phone's is — up from a connect to a disconnect or an end; a
     *  deliberate restart keeps it ([linkKeepable]) and the next start adopts it while it is up. [connects] and
     *  [disconnects] count the link's own connects and ends, for the pins. */
    @Volatile private var linkUp = false
    @Volatile var connects = 0
        private set
    @Volatile var disconnects = 0
        private set

    /** Stage BW test seam: the link ends while no session runs (an arm that drops in the gap after a kept restart,
     *  which the phone's observer marks without a session end) — the next start's adoption refuses it. */
    fun linkEndsInGap() { linkUp = false }

    override fun linkKeepable(): Boolean = linkUp
    override suspend fun adoptLink(): String? = if (linkUp) null else "the sim's link ended in the gap"

    /** 0.64: `sim = …` moves the firmware MODEL's knobs — it exists so the low-battery notice and every
     *  new wear / case note can be driven on the SIM target (the phone's included) with nothing on a
     *  radio. Every other probe is the base's.
     *
     *    sim = battery=N (0..100) | charging=on|off | worn=yes|no | wearswitch=on|off | case=docked|out
     *
     *  A knob the device-info READ reports (battery, charging, wearswitch) queues ONE READ at once (the
     *  P4 review's finding 17): on the modeled-timing simulator the next one is the poll's, up to a
     *  minute away. `worn` and `case` are pushes of the model's own, when it has one to send. */
    override fun devProbe(name: String, value: String) {
        if (name != "sim") return super.devProbe(name, value)
        Log.i("sim", "probe: $name=$value")
        emitNote("probe", "$name=$value")
        val knob = value.substringBefore('=')
        val arg = value.substringAfter('=', "")
        fun onOff(yes: String, no: String): Boolean? = when (arg) { yes -> true; no -> false; else -> null }
        var read = false
        val said: String? = when (knob) {
            "battery" -> arg.toIntOrNull()?.takeIf { it in 0..100 }?.let { sim.batteryPct = it; read = true; "the model's battery reads $it%" }
            "charging" -> onOff("on", "off")?.let { sim.charging = it; read = true; "the model reads ${if (it) "charging" else "not charging"}" }
            "wearswitch" -> onOff("on", "off")?.let { sim.setWearDetectionSwitch(it); read = true; "the model's wear-detection switch is ${if (it) "on" else "off"}" }
            "worn" -> onOff("yes", "no")?.let { sim.sensorReportsWear(it)
                "the model's sensor reports ${if (it) "worn" else "not worn"} (an event follows only while its switch is on)" }
            "case" -> when (arg) {
                // two frames, as a docking reads upstream: the in-case status alone, then the case's own level
                "docked" -> { sim.pushCase(inCase = 1); sim.pushCase(soc = 78, lid = 1, inCase = 1); "the model pushed two case frames (docked)" }
                "out" -> { sim.pushCase(); "the model pushed one case frame with no status (out)" }
                else -> null
            }
            else -> null
        }
        if (said == null) {
            Log.w("sim", "probe sim=$value: expected battery=0..100 | charging=on|off | worn=yes|no | wearswitch=on|off | case=docked|out")
            emitNote("probe", "sim=$value not taken — expected battery=0..100 | charging=on|off | worn=yes|no | wearswitch=on|off | case=docked|out")
            return
        }
        val readNote = if (!read) "" else if (readDeviceInfoNow()) "; one device-info READ queued" else "; no session — the next start's READ reports it"
        emitNote("probe", "sim: $said$readNote")
    }

    override fun nowMs(): Long = clock()

    init {
        sim.attachListener(object : GlassFirmwareSim.SimDiag {
            override fun event(kind: String, detail: String) {
                Log.w("sim/$kind", detail)
                // the mirror tee's seven kinds (CfwTransportBase's listener); `image` (P5 item 18, the one-sibling
                // sweep's OS-7) is the model's word for interleaved fragments and an image with no layout
                if (kind in setOf("decode", "fid", "session", "msgid", "compressmode", "abort", "image"))
                    emitFault(kind, detail)
            }

            override fun notify(arm: Arm, packet: ByteArray) {
                // a test may LOSE a packet on the way back (an ack that never
                // arrives is the phone path's commonest fault, §33.4)
                if (notifyFilter?.invoke(arm, packet) == false) return
                val u = up
                if (u == null) onNotifyPacket(arm, packet) else u.trySend(clock() + timing.upMs to { onNotifyPacket(arm, packet) })
            }

            override fun panelChanged(arm: Arm) {}
        })
    }

    override suspend fun connectLink() {
        // the sim is always in range; nothing to negotiate
        connects++
        linkUp = true
    }

    override suspend fun disconnectLink() {
        disconnects++
        linkUp = false
        sim.linkReset()        // a new session sends a new prelude and CREATE
    }

    override suspend fun writeArm(arm: Arm, packet: ByteArray) {
        if (!timing.instant) {
            val ms = (packet.size / timing.bytesPerSec * 1000).toLong()
            if (ms > 0) delay(ms)
        }
        val d = down
        if (d == null) sim.write(arm, packet, clock())
        else d.trySend(clock() + timing.downMs to { synchronized(sim) { sim.write(arm, packet, clock()) } })
    }

    /** Model the ack round trip per image message, then surface the sim's
     *  sticky diagnostic flags — programmatic access the hardware only offers
     *  visually (mode-7 overlay) or via the untested logger sid. */
    override suspend fun onImageDelivered() {
        if (!timing.instant) delay(timing.ackMs)
        val l = sim.flags(Arm.LEFT)
        val r = sim.flags(Arm.RIGHT)
        emitFlags((l.keys + r.keys).associateWith { (l[it] ?: false) || (r[it] ?: false) })
    }

    /** Drive the sim's clock (lease fail-open) and mirror lease state. */
    override fun onMaintenanceTick() {
        sim.tick(clock())
        val held = sim.leaseHeld(Arm.LEFT, clock()) &&
            sim.leaseHeld(Arm.RIGHT, clock())
        if (!held && state.value.started) {
            setLease(false, "lease LOST — stock repaints (fail-open)")
        } else if (held) {
            setLease(true, "lease held")
        }
    }

}
