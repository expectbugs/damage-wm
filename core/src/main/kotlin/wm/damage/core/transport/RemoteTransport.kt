package wm.damage.core.transport

import java.io.DataInputStream
import java.util.concurrent.ConcurrentHashMap
import java.io.DataOutputStream
import java.io.EOFException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import wm.damage.core.gfx.Zl
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.util.Log
import wm.damage.core.wire.EvenHubMsg

/**
 * The transport <-> shell seam, serialized (DESIGN.md §10.1: "the seams between
 * roles must be protocols, not function calls"). This is what lets the SHELL
 * live on the PC while the TRANSPORT lives on the phone or the bridge appliance
 * — or the reverse — with both able to take over.
 *
 * Framing: 4-byte length-prefixed JSON control lines; a flush's compressed op
 * payloads follow their header as one raw binary block. Token-gated. Exactly
 * ONE driver at a time: a second shell gets "busy" (the arbitration Adam's
 * seamless-takeover requirement needs); when the remote driver disconnects the
 * server surfaces it so the local shell can take back over.
 *
 * The mirror stream (HANDOFF.md §8.2 "the seam carries the mirror"): the
 * server watches its transport's mirror and, through the SAME ordered sender
 * as events, state and done messages, sends changed row ranges as `panel`
 * messages (`arm`, `y0`, `rows`, `rawLen`, then the rows deflated). A change
 * only queues a per-arm MARK; the sender builds the frame when it reaches
 * the mark, from the live panel against what this client last received — so
 * a slow link carries the latest content, not every intermediate frame, and
 * memory stays bounded (round 1, d3). The mark for a flush is queued during
 * its write, before its `done` can exist, so a panel update always precedes
 * the `done` of the flush that produced it. A fresh session gets both full
 * panels first. The client inflates and applies them to its [RemoteMirror].
 */
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable
private data class Ctl(
    val t: String,
    val token: String = "",
    val id: Long = 0,
    val epoch: Long = 0,
    val label: String = "",
    val ops: List<WireOp> = emptyList(),
    val ok: Boolean = false,
    val ackMs: Long = 0,
    val bytes: Int = 0,
    val error: String? = null,
    val evType: Int = 0,
    val evSource: Int = 0,
    val detail: String = "",
    val held: Boolean = false,
    val connected: Boolean = false,
    val flags: Map<String, Boolean> = emptyMap(),
    val state: WireState? = null,
    val warmupLen: Int = 0,
    val wide: Boolean = false,
    // panel messages (rows deflated; rawLen = rows × stride)
    val arm: String = "",
    val y0: Int = 0,
    val rows: Int = 0,
    val blobLen: Int = 0,
    val rawLen: Int = 0,
    // brightness (t="brightness", driver -> server) and battery telemetry
    // (t="batt", server -> driver) — 2026-08-31. Additive: an older peer's
    // decoder ignores unknown keys and unknown t values are logged, not fatal.
    val auto: Boolean = false,
    val level: Int = 0,
    val gPct: Int? = null,
    val gChg: Boolean? = null,
    val rPct: Int? = null,
    // 2026-09-15 (§54): a flush's writer tag; an older peer reads "" (no atlas is kept on it)
    val writer: String = "",
)

@Serializable
private data class WireOp(
    val k: String,                       // "kf" | "d" | "c" | "cp" | "sp" | "cw" | "dt" | "di" | "dt2" | "di2" | "fl" | "lu" | "cl" | "ph" | "cw2"
    /** §40: a cache offset (the font table for "dt", the image for "di"). */
    val off: Int = 0,
    val box: List<Int> = emptyList(),
    val src: List<Int> = emptyList(),
    val dst: List<Int> = emptyList(),
    /** §41: the right lens's destination of a "cp" (its source rides [box]). */
    val dst2: List<Int> = emptyList(),
    val disp: Int = 0,
    val len: Int = 0,
)

@Serializable
data class WireState(
    val connected: Boolean, val started: Boolean, val leaseHeld: Boolean,
    val inFlight: Int, val window: Int, val ackMsEma: Double,
    val bytesPerSecEma: Double, val capability: String?, val rssiDbm: Int?,
    val transportName: String, val detail: String = "",
    // 2026-09-05 (§32): defaults so a peer on an older build still decodes
    val floorMsEma: Double = 60.0, val transferMsPerKbEma: Double = 20.0, val linkParams: String = "",
    val glassesSilent: Boolean = false,
    // 2026-09-15 (§54): the bounded atlas skip's facts; an older peer reads "not carried"
    val leaseCarried: Boolean = false, val leaseCarry: String = "", val cacheWriter: String = "",
    // 2026-09-15 (`FIRMWARE.md` §4): the Damage build and the session's contract-2 state, so a shell
    // across the seam lays out and draws for what the glasses answer; an older peer reads "upstream, v1"
    val damageContract: Int = 0, val damageFeatures: Int = 0, val flagsInForce: Int = 0,
    val cacheSize: Int = wm.damage.core.wire.CfwModes.TEXTURE_CACHE_SIZE,
    // 2026-11-09 (`HANDOFF.md` §73): how many observations the floor and the transfer term stand on;
    // an older peer reads -1, "not reported", and its two numbers are taken as measured
    val floorSamples: Int = -1, val transferSamples: Int = -1,
    // 2026-11-11 (0.64, `HANDOFF.md` §75.4): the far end's wear report and wear-detection switch; an older
    // peer reads null — "no report this session" / "field 10 not in the block"
    val worn: Boolean? = null, val wearSwitch: Boolean? = null,
    // P5 item 19 (the one-sibling sweep's OS-8): the connection parameters as numbers (§47), which the shell's
    // slow-link regime reads at once; an older peer reads 0.0 / 0, "not reported" (`Shell.paramsSlow` tests > 0)
    val linkIntervalMs: Double = 0.0, val linkLatency: Int = 0,
    // build W, package G: whether the far end's session has its carrier (a start that rested in Silent Mode has
    // none); an older peer reads true, "up", as before
    val carrierUp: Boolean = true,
    // build C2 (stage DP1): the `Local input` row's words and S_heard at the start, so a shell across the seam reads the
    // far end's local input; an older peer reads the defaults ("", 0). (`Taps` is a Settings row since DP2.)
    val localInput: String = "", val bindSHeard0: Int = 0, val bindArmUptime: Long = 0,
    // build C4 (§8.7): stage 6 in force on the far end; an older peer reads false (pictures)
    val rowsStage: Boolean = false,
)

// named on both sides: the two classes order their fields differently, and a
// positional swap of two same-typed fields would compile
private fun LinkState.toWire() = WireState(connected = connected, started = started, leaseHeld = leaseHeld,
    inFlight = inFlight, window = window, ackMsEma = ackMsEma, bytesPerSecEma = bytesPerSecEma,
    capability = capability, rssiDbm = rssiDbm, transportName = transportName, detail = detail,
    floorMsEma = floorMsEma, transferMsPerKbEma = transferMsPerKbEma, linkParams = linkParams,
    glassesSilent = glassesSilent,
    leaseCarried = leaseCarried, leaseCarry = leaseCarry, cacheWriter = cacheWriter,
    damageContract = damageContract, damageFeatures = damageFeatures, flagsInForce = flagsInForce, cacheSize = cacheSize,
    floorSamples = floorSamples, transferSamples = transferSamples,
    worn = worn, wearSwitch = wearSwitch,
    linkIntervalMs = linkIntervalMs, linkLatency = linkLatency, carrierUp = carrierUp,
    localInput = localInput, bindSHeard0 = bindSHeard0, bindArmUptime = bindArmUptime, rowsStage = rowsStage)

private fun WireState.toState() = LinkState(connected = connected, started = started, leaseHeld = leaseHeld,
    inFlight = inFlight, window = window, ackMsEma = ackMsEma, bytesPerSecEma = bytesPerSecEma,
    floorMsEma = floorMsEma, transferMsPerKbEma = transferMsPerKbEma, linkParams = linkParams,
    glassesSilent = glassesSilent,
    leaseCarried = leaseCarried, leaseCarry = leaseCarry, cacheWriter = cacheWriter,
    damageContract = damageContract, damageFeatures = damageFeatures, flagsInForce = flagsInForce, cacheSize = cacheSize,
    worn = worn, wearSwitch = wearSwitch,
    floorSamples = floorSamples, transferSamples = transferSamples,
    linkIntervalMs = linkIntervalMs, linkLatency = linkLatency, carrierUp = carrierUp,
    localInput = localInput, bindSHeard0 = bindSHeard0, bindArmUptime = bindArmUptime, rowsStage = rowsStage,
    capability = capability, rssiDbm = rssiDbm, transportName = "remote:$transportName", detail = detail)

private fun DataOutputStream.send(c: Ctl, blob: ByteArray? = null) {
    val b = json.encodeToString(Ctl.serializer(), c).toByteArray(Charsets.UTF_8)
    synchronized(this) {
        writeInt(b.size)
        write(b)
        if (blob != null) write(blob)
        flush()
    }
}

private const val MAX_OP_PAYLOAD = 200_000       // > MODE8_MAX, < anything absurd
private const val MAX_BLOB = 4 shl 20
private const val MAX_PANEL_BLOB = ((Geometry.PANEL_W + 1) / 2) * Geometry.PANEL_H   // one full lens

private fun DataInputStream.readCtl(): Pair<Ctl, ByteArray?> {
    val n = readInt()
    require(n in 1..(1 shl 20)) { "control frame length $n out of range" }
    val b = ByteArray(n)
    readFully(b)
    val c = json.decodeFromString(Ctl.serializer(), b.toString(Charsets.UTF_8))
    // peer-declared lengths are VALIDATED before any allocation: a buggy peer
    // must produce a loud session error, never an OOM (an Error would skip the
    // reader thread's catch and end the link in silence)
    var blobLen = 0L
    for (op in c.ops) {
        require(op.len in 0..MAX_OP_PAYLOAD) { "op payload ${op.len} out of range" }
        blobLen += op.len
    }
    require(c.warmupLen in 0..MAX_OP_PAYLOAD) { "warmup length ${c.warmupLen} out of range" }
    blobLen += c.warmupLen
    require(c.blobLen in 0..MAX_PANEL_BLOB + 1024) { "panel blob ${c.blobLen} out of range" }
    if (c.t == "panel") {
        val stride = (Geometry.PANEL_W + 1) / 2
        require(c.y0 in 0..Geometry.PANEL_H && c.rows in 0..(Geometry.PANEL_H - c.y0)) { "panel rows ${c.y0}+${c.rows} out of range" }
        require(c.rawLen == c.rows * stride) { "panel rawLen ${c.rawLen} != ${c.rows} rows × $stride" }
    }
    blobLen += c.blobLen
    require(blobLen <= MAX_BLOB) { "blob total $blobLen exceeds $MAX_BLOB" }
    val blob = if (blobLen > 0) ByteArray(blobLen.toInt()).also { readFully(it) } else null
    return c to blob
}

private fun List<Int>.rect(): Rect = Rect(this[0], this[1], this[2], this[3])
private fun Rect.wire(): List<Int> = listOf(x, y, w, h)

/** Seam liveness pacing (2026-08-31, the APK mission): both ends send a bare
 *  `ping` control on this cadence. Any received frame counts as liveness; a
 *  side enforces quiet ONLY against a peer it has seen speak the protocol (at
 *  least one `ping` received), so a version-skewed peer degrades to the old
 *  TCP-event-only behaviour instead of being disconnected by mistake. Without
 *  this, a silent path death (the common case over Tailscale — the PC's home
 *  internet drops while the phone is out) surfaces only when TCP
 *  retransmission gives up, many minutes later, and Adam's arbitration
 *  contract ("one of them must ALWAYS be driving") sits driverless for all of
 *  it. Pacing, not a timeout: no work is bounded — a peer is only required to
 *  keep saying it is there. */
const val SEAM_PING_MS = 5_000L
const val SEAM_QUIET_MS = 20_000L

// ================================================================== client
/** The shell side of the seam — a [Transport] whose real implementation is on
 *  the other end of a socket. */
class RemoteTransportClient(
    private val host: String,
    private val port: Int,
    private val token: String,
    private val scope: CoroutineScope,
    private val pingMs: Long = SEAM_PING_MS,
    private val quietMs: Long = SEAM_QUIET_MS,
) : Transport {
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 256)
    override val events = _events.asSharedFlow()
    private val _state = MutableStateFlow(LinkState(transportName = "remote:$host"))
    override val state = _state.asStateFlow()

    /** The far end's mirror as streamed over the seam — display-only (lags). */
    override val mirror: RemoteMirror = RemoteMirror()

    override fun injectInput(type: Int) =
        emit(TransportEvent.Input(type, EvenHubMsg.SRC_RING, injected = true), "Input")

    override fun injectText(line: String) = emit(TransportEvent.Text(line), "Text")

    /** The write must reach the glasses through the far end's transport. */
    // the seam is the explicit dev override (§19): the owner's own shell
    // handles the lease and the probe on its side; a driver through the seam
    // only learns the state
    override suspend fun setLeaseWanted(wanted: Boolean) {
        Log.i("remote-transport", "setLeaseWanted($wanted) is not forwarded over the seam — the owner's shell holds the lease")
    }
    /** Not forwarded (0.64): the owner's transport asks at its own session start, and its answers reach this
     *  driver as [TransportEvent.Wear] and [LinkState.worn]. False = nothing went out from here. */
    override fun queryWear(): Boolean {
        Log.i("remote-transport", "queryWear() is not forwarded over the seam — the owner's transport asks at its own session start")
        return false
    }
    /** Forwarded (t="restart", 2026-09-05 §37.0): the owner's transport ends
     *  its session and its keeper-side link end reaches this driver as the
     *  usual `started` false, so the same reconnect dance a lost link runs
     *  follows. Unverified on hardware over the seam — the dev override only. [endLink] does not ride the seam:
     *  the owner's transport keeps its link where it can (a kept link over the seam was declined, `BL-decisions.md`
     *  Part G). */
    override suspend fun restartSession(reason: String, endLink: Boolean): Boolean {
        val o = out ?: return false
        if (!state.value.started) return false
        return try {
            o.send(Ctl(t = "restart", detail = reason))
            true
        } catch (e: Exception) {
            Log.w("remote-transport", "restart over the seam not sent: ${e.message}")
            false
        }
    }

    override fun setBrightness(auto: Boolean, level: Int) {
        val o = out ?: return
        scope.launch {
            try {
                o.send(Ctl(t = "brightness", auto = auto, level = level))
            } catch (e: Exception) {
                Log.w("remote-transport", "brightness over the seam not sent: ${e.message}")
            }
        }
    }

    /** The priority rides the seam in [Ctl.detail] (2026-09-12) — the far
     *  end's radio is the one that asks the platform. */
    override fun setLinkPriority(name: String) {
        val o = out ?: run { Log.w("remote-transport", "link priority '$name' not sent: seam not connected"); return }
        scope.launch {
            try {
                o.send(Ctl(t = "linkpriority", detail = name))
            } catch (e: Exception) {
                Log.w("remote-transport", "link priority over the seam not sent: ${e.message}")
            }
        }
    }

    /** From the server's grant (the phone yielded its shell for us) until
     *  start() completes or fails: the arbitration holds the radio off. */
    @Volatile private var engagedFlag = false
    override val engaged: Boolean get() = engagedFlag

    private val stateLock = Any()
    private fun updateState(f: (LinkState) -> LinkState) {
        synchronized(stateLock) { _state.value = f(_state.value) }
    }

    /** Flushes submitted and not yet answered, with their submit time — the
     *  seam's stall REPORT (a fault, nothing cancelled), like the CFW
     *  transport's own (round 1, d11). */
    private val pendingSubmits = ConcurrentHashMap<Long, Long>()
    @Volatile private var stallReported = false
    @Volatile private var stallWatch: Job? = null

    /** When the reader last received ANY frame, and whether this peer has ever
     *  sent a `ping` (the liveness protocol gate — see [SEAM_PING_MS]). */
    @Volatile private var lastRecvMs = 0L
    @Volatile private var peerSpeaksLiveness = false
    @Volatile private var pinger: Job? = null

    @Volatile private var sock: Socket? = null
    @Volatile private var out: DataOutputStream? = null

    /** The seam-side equivalent of the base's session sweep: every flush
     *  still outstanding is answered as failed, loudly, so the shell rolls
     *  back its cells and its in-flight bookkeeping empties (round 2, b2-1). */
    private fun failOutstanding(why: String) {
        for (id in ArrayList(pendingSubmits.keys)) {       // toArray's snapshot: toList() can throw on a concurrent removal
            if (pendingSubmits.remove(id) != null)
                emit(TransportEvent.FlushDone(id, false, 0, 0, why), "FlushDone $id")
        }
    }
    private val nextId = AtomicLong(1)
    private val started = Channel<String?>(1)
    /** A deliberate stop(): the reader's resulting link-down is expected and
     *  logged as such, not as an error (round 3 D9). */
    @Volatile private var closing = false

    /** Each start() is a numbered session; a reader thread left over from an
     *  earlier session reports its EOF into THAT session only, never into a
     *  newer one's state or start rendezvous (round 4 D3), and the frames it
     *  still routes are ignored the same way (review round 4, R4-2). */
    private val session = AtomicLong(0)

    override suspend fun start(warmupFrame: ByteArray) {
        closing = false
        val mySession = session.incrementAndGet()
        // a failed earlier attempt leaves its link-down reason in the channel;
        // consuming it here would misreport THIS attempt (round 3 D9)
        while (started.tryReceive().isSuccess) { /* drain residue */ }
        // an INTERRUPTIBLE connect: a cancelled start() (a lost race in the
        // auto transport, a keeper pause) closes the channel instead of
        // leaving a thread parked in the OS connect to a silent peer
        val ch = withContext(Dispatchers.IO) {
            runInterruptible { java.nio.channels.SocketChannel.open(java.net.InetSocketAddress(host, port)) }
        }
        val s = ch.socket()
        s.tcpNoDelay = true     // a small done/input right after a panel must not wait on Nagle
        s.keepAlive = true      // an OS liveness probe on an idle link, not a bound on our work
        sock = s
        engagedFlag = false
        try {
            val inp = DataInputStream(s.getInputStream().buffered())
            val o = DataOutputStream(s.getOutputStream().buffered())
            out = o
            o.send(Ctl(t = "hello", token = token))
            val (resp, _) = inp.readCtl()
            when (resp.t) {
                "grant" -> engagedFlag = true      // the phone has yielded: we are committed
                "busy" -> throw IllegalStateException("transport at $host is driven by ${resp.detail}")
                else -> throw IllegalStateException("unexpected ${resp.t} from $host")
            }
            // reader thread: no timeouts; EOF/IOException = link down, loud
            lastRecvMs = System.currentTimeMillis()
            peerSpeaksLiveness = false
            Thread({
                try {
                    while (true) {
                        val frame = inp.readCtl()
                        lastRecvMs = System.currentTimeMillis()
                        route(frame, mySession)
                    }
                } catch (e: EOFException) {
                    down(mySession, "transport server closed")
                } catch (e: Exception) {
                    down(mySession, "transport link error: ${e.message}")
                }
            }, "remote-transport-reader").start()

            o.send(Ctl(t = "start", warmupLen = warmupFrame.size), warmupFrame)
            val err = started.receive()
            if (err != null) {
                if (err.contains("capability gate FAILED")) throw CapabilityRefused("remote transport: $err")
                throw IllegalStateException("remote transport start failed: $err")
            }
            // connected/started were set by the ROUTER when the startok frame
            // arrived (wire-serial with every state frame) — no write here
            pendingSubmits.clear()
            stallReported = false
            stallWatch?.cancel()
            stallWatch = scope.launch {
                while (isActive) {
                    delay(minOf(2_000, pingMs))
                    val now = System.currentTimeMillis()
                    // the seam went quiet: the peer spoke liveness and then said
                    // nothing (frames or pings) for quietMs — a silent path
                    // death. End the session HERE, attributed, then close the
                    // socket so the parked reader unwinds into the ended session.
                    if (peerSpeaksLiveness && now - lastRecvMs > quietMs) {
                        down(mySession, "seam quiet for ${(now - lastRecvMs) / 1000} s — " +
                            "no frames or pings from $host (silent path death)")
                        session.incrementAndGet()      // the reader's exception belongs to the dead session
                        try { sock?.close() } catch (e: Exception) { /* closing */ }
                        return@launch
                    }
                    val oldest = pendingSubmits.values.minOrNull() ?: continue
                    if (!stallReported && now - oldest > STALL_REPORT_MS) {
                        stallReported = true
                        emit(TransportEvent.Fault("stall", "no done from $host for ${(now - oldest) / 1000} s with " +
                            "${pendingSubmits.size} flush(es) outstanding — the seam or the phone's link is not answering"), "Fault")
                    }
                }
            }
            pinger?.cancel()
            pinger = scope.launch {
                while (isActive) {
                    delay(pingMs)
                    try {
                        o.send(Ctl(t = "ping"))
                    } catch (e: Exception) {
                        // the reader surfaces the broken link with its reason;
                        // this loop just stops asking
                        Log.w("remote-transport", "ping not sent (${e.message}) — the reader will report the link")
                        return@launch
                    }
                }
            }
        } catch (e: Exception) {
            // a refused/failed claim must not leak the socket or leave a
            // half-open session holding the server's driver slot (round 2 #B5);
            // the reader's resulting EOF is expected, not a link loss
            closing = true
            try { s.close() } catch (c: Exception) { /* closing */ }
            throw e
        } finally {
            engagedFlag = false
        }
    }

    private fun down(fromSession: Long, reason: String) {
        if (fromSession != session.get()) {
            Log.i("remote-transport", "reader of session $fromSession ended ($reason) — a newer session is live")
            return
        }
        if (closing) Log.i("remote-transport", "$reason (expected: closing)")
        else Log.e("remote-transport", reason)
        stallWatch?.cancel()
        pinger?.cancel()
        // 0.64 (the P4 review's finding 8): what the far end said about ITS session goes with the session —
        // the firmware's Silent Mode, the wear report, the wear-detection switch. The next start's first
        // frame is the owner's fresh state (the server sends it strictly before its `started`), so a
        // value kept here could only be the last link's, read as this one's.
        updateState { it.copy(connected = false, started = false, leaseHeld = false, glassesSilent = false, worn = null, wearSwitch = null) }
        failOutstanding("seam link ended: $reason")
        // a caller parked in start() must get the answer, not a silent hang
        started.trySend(reason)
        emit(TransportEvent.Link(false, reason), "Link-down")
    }

    /** NO SILENT FAILURES: every dropped event is named (round 2 #B13) — a
     *  full buffer here means the shell loop is wedged, which is exactly when
     *  silence would be most misleading. */
    private fun emit(ev: TransportEvent, what: String) {
        if (!_events.tryEmit(ev)) {
            Log.e("remote-transport", "$what event DROPPED (buffer full)" +
                if (ev is TransportEvent.FlushDone)
                    " — the shell will see flush ${ev.id} as forever in flight" else "")
        }
    }

    private fun route(msg: Pair<Ctl, ByteArray?>, fromSession: Long) {
        val (c, blob) = msg
        // a reader left over from an earlier session still routes what its
        // stream had buffered when stop() closed the socket: a stale state,
        // panel or event must not reach this session (round 4, R4-2)
        if (fromSession != session.get()) {
            Log.i("remote-transport", "${c.t} from session $fromSession ignored — a newer session is live")
            return
        }
        when (c.t) {
            "panel" -> {
                val arm = if (c.arm == "L") Arm.LEFT else Arm.RIGHT
                if (c.rows == 0) return
                val raw = try {
                    Zl.inflate(blob ?: ByteArray(0), c.rawLen)
                } catch (e: Exception) {
                    emit(TransportEvent.Fault("seam", "panel update for ${c.rows} rows did not inflate: ${e.message}"), "Fault")
                    return
                }
                if (raw.size != c.rawLen) {
                    emit(TransportEvent.Fault("seam", "panel update inflated to ${raw.size} B, expected ${c.rawLen}"), "Fault")
                    return
                }
                mirror.apply(arm, c.y0, c.rows, raw)
            }
            "started" -> {
                // lifecycle set HERE, on the reader thread, in wire order —
                // start()'s coroutine must not blind-write it later and mask a
                // genuine started=false state routed in between (review
                // 2026-09-01 F11b: the keeper polls state.started and would
                // never recycle an ended session)
                updateState { it.copy(connected = true, started = true) }
                started.trySend(null)
            }
            "startfail" -> started.trySend(c.detail)
            "done" -> {
                // answered once: a done still in the socket buffer when stop()
                // failed the outstanding flushes, or one for an id this side
                // never issued (version skew), must not reach the shell as a
                // second completion (round 3, a3-2)
                if (pendingSubmits.remove(c.id) == null) {
                    Log.w("remote-transport", "done for flush ${c.id} that is not outstanding (already answered, or unknown) — ignored")
                    return
                }
                stallReported = false
                emit(TransportEvent.FlushDone(c.id, c.ok, c.ackMs, c.bytes, c.error), "FlushDone ${c.id}")
            }
            "ping" -> peerSpeaksLiveness = true   // receive time already recorded
            "input" -> emit(TransportEvent.Input(c.evType, c.evSource), "Input")
            "typed" -> emit(TransportEvent.Text(c.detail), "Text")
            "batt" -> emit(TransportEvent.Battery(c.gPct, c.gChg, c.rPct), "Battery")
            "lease" -> emit(TransportEvent.Lease(c.held, c.detail), "Lease")
            "link" -> emit(TransportEvent.Link(c.connected, c.detail), "Link")
            "flags" -> emit(TransportEvent.DiagFlags(c.flags), "DiagFlags")
            "fault" -> emit(TransportEvent.Fault(c.detail.substringBefore(':'),
                c.detail.substringAfter(':', "")), "Fault")
            "note" -> emit(TransportEvent.Note(c.detail.substringBefore(':'),
                c.detail.substringAfter(':', "")), "Note")
            "silent" -> emit(TransportEvent.SilentMode(c.held), "SilentMode")
            // 0.64: the far end's wear report — `held` carries worn, `ok` carries first (see the server's toCtl)
            "wear" -> emit(TransportEvent.Wear(c.held, c.ok), "Wear")
            "present" -> {
                val v = c.detail.split(':').map { it.toLongOrNull() }
                // contract 2 adds the path as a fifth number; an older peer sends four (path 0, the full refresh)
                if ((v.size == 4 || v.size == 5) && v.all { it != null }) emit(TransportEvent.Presented(v[0]!!, v[1]!!, v[2]!!, v[3]!!, v.getOrNull(4) ?: 0L), "Presented")
                else Log.w("remote-transport", "malformed present control: ${c.detail}")
            }
            "state" -> c.state?.let { st -> updateState { st.toState() } }
            // build C2: the server's toCtl forms
            "applied" -> {
                val f = c.detail.split(',').filter { it.isNotEmpty() }.mapNotNull { kv ->
                    val k = kv.substringBefore(':').toIntOrNull(); val v = kv.substringAfter(':', "").toLongOrNull()
                    if (k == null || v == null) null else k to v }
                if (f.isEmpty()) Log.w("remote-transport", "malformed applied control: ${c.detail}")
                else emit(TransportEvent.Applied(wm.damage.core.wire.DamageMsg.Applied(f.toMap())), "Applied")
            }
            "localread" -> {
                val v = c.detail.split(':')
                val ref = if (v.size == 4) wm.damage.core.wire.DamageMsg.Refusal(v[1].toIntOrNull() ?: -1, v[2].toIntOrNull() ?: -1,
                    v[3].toLongOrNull() ?: -1) else null
                emit(TransportEvent.LocalRead(v.firstOrNull()?.toLongOrNull(), ref), "LocalRead")
            }
            else -> Log.w("remote-transport", "unknown control ${c.t}")
        }
    }

    override suspend fun submit(flush: FlushRequest): Long {
        val o = out ?: throw IllegalStateException("remote transport not started")
        val id = nextId.getAndIncrement()
        val ops = ArrayList<WireOp>(flush.ops.size)
        var blobLen = 0
        for (op in flush.ops) when (op) {
            is DisplayOp.Keyframe -> { ops.add(WireOp("kf", len = op.payload.size)); blobLen += op.payload.size }
            is DisplayOp.Delta -> {
                ops.add(WireOp("d", box = op.box.wire(), disp = op.disparity, len = op.payload.size))
                blobLen += op.payload.size
            }
            is DisplayOp.Copy -> ops.add(WireOp("c", src = op.src.wire(), dst = op.dst.wire(), disp = op.disparity))
            is DisplayOp.CopyPair -> ops.add(WireOp("cp", src = op.srcL.wire(), dst = op.dstL.wire(),
                box = op.srcR.wire(), dst2 = op.dstR.wire()))
            is DisplayOp.StereoPair -> {
                ops.add(WireOp("sp", src = op.left.wire(), dst = op.right.wire(), len = op.payload.size))
                blobLen += op.payload.size
            }
            // §40: the cached-text ops, additive kinds an older peer logs and ignores
            is DisplayOp.CacheWrite -> { ops.add(WireOp("cw", len = op.payload.size)); blobLen += op.payload.size }
            is DisplayOp.DrawText -> {
                ops.add(WireOp("dt", box = listOf(op.x, op.y, 0, 0), disp = op.options, off = op.fontOffset, len = op.text.size))
                blobLen += op.text.size
            }
            is DisplayOp.DrawImage -> ops.add(WireOp("di", box = listOf(op.x, op.y, 0, 0), disp = op.options, off = op.cacheOffset))
            // contract 2 (`FIRMWARE.md` §4): additive kinds an older peer logs and ignores
            is DisplayOp.DrawText2 -> {
                ops.add(WireOp("dt2", box = listOf(op.xL, op.xR, op.y, 0), disp = op.options, off = op.font4, len = op.text.size))
                blobLen += op.text.size
            }
            is DisplayOp.DrawImage2 -> ops.add(WireOp("di2", box = listOf(op.xL, op.xR, op.y, 0), src = listOf(op.w, op.h, 0, 0), disp = op.options, off = op.off4))
            is DisplayOp.Fill -> ops.add(WireOp("fl", src = op.left.wire(), dst = op.right.wire(), disp = op.level))
            // stage P2: the table's sixteen nibbles as four 16-bit groups, entry 4i + j in group i's nibble j (high first)
            is DisplayOp.Lut -> ops.add(WireOp("lu", src = op.left.wire(), dst = op.right.wire(),
                box = List(4) { i -> (0 until 4).fold(0) { a, j -> (a shl 4) or op.table[4 * i + j] } }))
            is DisplayOp.Clip -> ops.add(WireOp("cl", src = op.left.wire(), dst = op.right.wire()))
            is DisplayOp.PresentHint -> ops.add(WireOp("ph", box = listOf(op.y0, op.y1, 0, 0)))
            is DisplayOp.CacheWrite2 -> { ops.add(WireOp("cw2", len = op.payload.size)); blobLen += op.payload.size }
        }
        // build C2: the batch's tail of mode-27 / mode-26 sub 3..5 sub-messages, one "tl" op each after the ops (an older
        // peer rejects the flush loudly as an unknown kind — never sends a batch without its answer)
        for (t in flush.tail) { ops.add(WireOp("tl", len = t.size)); blobLen += t.size }
        // build C3 (DP2): the slots whose owner holds this flush, one "hd" op each carrying no bytes (only at stage 5)
        for (s in flush.held) ops.add(WireOp("hd", len = 0, off = s))
        val blob = ByteArray(blobLen)
        var off = 0
        for (op in flush.ops) {
            val p = when (op) {
                is DisplayOp.Keyframe -> op.payload
                is DisplayOp.Delta -> op.payload
                is DisplayOp.StereoPair -> op.payload
                is DisplayOp.CacheWrite -> op.payload
                is DisplayOp.DrawText -> op.text
                // contract 2: the same bytes the op list counted above, in the same order
                is DisplayOp.DrawText2 -> op.text
                is DisplayOp.CacheWrite2 -> op.payload
                else -> null
            } ?: continue
            p.copyInto(blob, off)
            off += p.size
        }
        for (t in flush.tail) { t.copyInto(blob, off); off += t.size }
        pendingSubmits[id] = System.currentTimeMillis()
        // the blocking write moves to an IO THREAD; the caller still awaits
        // it (withContext suspends), so a wedged link parks the pump COROUTINE
        // — but the freed loop thread lets the seam-quiet watcher close the
        // socket, bounding the park at the liveness decision (~20 s) instead
        // of TCP's retransmission tail (R3 note, honesty per R4)
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                o.send(Ctl(t = "flush", id = id, epoch = flush.epoch, label = flush.label, ops = ops,
                    wide = flush.wide, writer = flush.writer), blob)
            }
        } catch (e: Throwable) {
            // A flush that never left has no `done` coming: its entry must go
            // WITH the throw, or the stall watcher reports a stall that is not
            // one and the next sweep answers a flush the shell already rolled
            // back — counted toward the failure streak and eventually a PANIC
            // keyframe nobody asked for. The caller sees the throw either way.
            pendingSubmits.remove(id)
            throw e
        }
        return id
    }

    override suspend fun clearDiagFlags() {
        out?.send(Ctl(t = "cleardiag"))
    }

    override suspend fun stop() {
        closing = true
        session.incrementAndGet()   // the reader's EOF belongs to the old session
        stallWatch?.cancel()
        pinger?.cancel()
        try { out?.send(Ctl(t = "stop")) } catch (e: Exception) { /* closing anyway */ }
        // guarded (review §29): a close that throws must not skip the state
        // update and the outstanding-flush sweep below
        try { sock?.close() } catch (e: Exception) { Log.w("remote-transport", "socket close at stop: ${e.message}") }
        updateState { it.copy(connected = false, started = false, glassesSilent = false, worn = null, wearSwitch = null) }   // as down() does
        failOutstanding("remote transport stopped")
    }

    companion object {
        private const val STALL_REPORT_MS = 10_000L
    }
}

// ================================================================== server
/**
 * The transport side of the seam: wraps a real local [Transport] (the phone's
 * BLE transport, or a sim) and serves ONE remote shell. [onRemoteDriver] fires
 * with true when a remote shell claims (the local shell must yield the glasses)
 * and false when it disconnects (the local shell takes back over).
 */
class RemoteTransportServer(
    private val inner: Transport,
    private val port: Int,
    private val token: String,
    private val scope: CoroutineScope,
    private val onRemoteDriver: (Boolean) -> Unit = {},
    private val pingMs: Long = SEAM_PING_MS,
    private val quietMs: Long = SEAM_QUIET_MS,
    /** Answers a non-claiming `status` probe (HANDOFF.md §19.2): does this
     *  host WANT the radio (Target=glasses), and is its transport driving?
     *  Null (an unwired host) reads as wanting it — the conservative answer:
     *  a PC must never contend with an APK it cannot ask. */
    private val statusFor: (() -> SeamStatus)? = null,
    /** Build W (the lead's decision B.4, package D): the listeners' reach gate — a connection that did not arrive
     *  on loopback or the tailnet is closed unread. The strict phone side by default; the phone passes its own gate
     *  (the journal's sink). The token below still guards every connection the gate admits. */
    private val reach: wm.damage.core.net.ReachGate = wm.damage.core.net.ReachGate(wm.damage.core.net.Side.PHONE),
) : AutoCloseable {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false
    @Volatile private var driver: Socket? = null

    /** Every accepted socket, tracked so close() reaches connections that
     *  never won the driver slot (R3#3): a half-connected peer's reader
     *  otherwise outlives the server across phone stack rebuilds. */
    private val accepted = java.util.concurrent.ConcurrentHashMap.newKeySet<Socket>()

    fun start() {
        running = true
        val s = ServerSocket(port)
        server = s
        Thread({
            Log.i("transport-server", "transport seam on :$port")
            while (running) {
                val client = try { s.accept() } catch (e: Exception) {
                    if (running) Log.e("transport-server", "accept failed", e)
                    break
                }
                // the reach gate, before a byte is read (build W, dec. B.4): a refusal is closed unread
                if (!reach.admit(client, "transport seam")) {
                    try { client.close() } catch (e: Exception) { Log.w("transport-server", "closing a refused connection: ${e.message}") }
                    continue
                }
                accepted.add(client)
                Thread({
                    // §71 (2026-11-04): what serve's own catch cannot reach (its set-up
                    // before the session's try, and its teardown) ends THIS connection,
                    // logged at serve's own levels. Escaping the thread would end the
                    // phone's process, and the glasses' session with it.
                    try { serve(client) } catch (e: Exception) {
                        Log.w("transport-server", "driver connection ${client.inetAddress} ended outside its session: ${e.message}")
                        try { client.close() } catch (c: Exception) { /* closing */ }
                    } catch (e: Throwable) {
                        Log.e("transport-server", "driver connection ${client.inetAddress} failed outside its session", e)
                        try { client.close() } catch (c: Exception) { /* closing */ }
                    } finally { accepted.remove(client) }
                }, "transport-driver-${client.inetAddress}").apply { isDaemon = true }.start()
            }
        }, "transport-server").apply { isDaemon = true }.start()
    }

    /** What the ordered sender carries: a message, or a per-arm mark that
     *  the panel changed (the frame is built when the mark is reached). */
    private sealed class Out {
        class Msg(val ctl: Ctl, val blob: ByteArray?) : Out()
        class Panel(val arm: Arm) : Out()
    }

    private fun serve(sock: Socket) {
        try { sock.tcpNoDelay = true; sock.keepAlive = true } catch (e: Exception) { Log.w("transport-server", "socket options: ${e.message}") }
        val inp = DataInputStream(sock.getInputStream().buffered())
        val out = DataOutputStream(sock.getOutputStream().buffered())
        var holdsSlot = false
        // the inner start runs as a JOB, never on this reader thread: a driver
        // that leaves while its start is parked in a scan must be seen, and
        // its attempt cancelled (round 1, d1)
        var startJob: Job? = null
        // innerId rendezvous (round 2 #B9): the inner id is known only AFTER
        // submit returns, so the submitter and the completion collector race to
        // putIfAbsent — whoever arrives FIRST deposits (Long clientId, or the
        // FlushDone event); the second arrival sees the deposit, removes it and
        // sends. Atomic, no retry loop, no window to leak a completion.
        val rendezvous = ConcurrentHashMap<Long, Any>()
        var fwd: kotlinx.coroutines.Job? = null
        // ONE ordered outbox for everything that leaves after the handshake:
        // events, state, panel updates and done messages — a panel update
        // queued during a write precedes the done of the flush it belongs to
        val outbox = Channel<Out>(Channel.UNLIMITED)
        fun post(c: Ctl, blob: ByteArray? = null) {
            val r = outbox.trySend(Out.Msg(c, blob))
            if (!r.isSuccess && !r.isClosed) Log.e("transport-server", "outbox refused ${c.t} — message lost")
        }
        val stride = inner.mirror.stride
        val lastSent = mapOf(Arm.LEFT to ByteArray(stride * Geometry.PANEL_H), Arm.RIGHT to ByteArray(stride * Geometry.PANEL_H))
        val fullNext = mapOf(Arm.LEFT to java.util.concurrent.atomic.AtomicBoolean(true), Arm.RIGHT to java.util.concurrent.atomic.AtomicBoolean(true))
        val markQueued = mapOf(Arm.LEFT to java.util.concurrent.atomic.AtomicBoolean(false), Arm.RIGHT to java.util.concurrent.atomic.AtomicBoolean(false))
        fun markPanel(arm: Arm) {
            if (markQueued.getValue(arm).compareAndSet(false, true)) outbox.trySend(Out.Panel(arm))
        }
        /** The frame for [arm] as of NOW against what the client last received:
         *  the changed row range (the whole panel after attach), deflated. */
        fun buildPanel(arm: Arm): Pair<Ctl, ByteArray>? {
            markQueued.getValue(arm).set(false)     // a change from here on queues a new mark
            val now = inner.mirror.panel(arm)
            val last = lastSent.getValue(arm)
            synchronized(last) {
                var first = -1
                var lastRow = -1
                if (fullNext.getValue(arm).getAndSet(false)) {
                    first = 0; lastRow = Geometry.PANEL_H - 1
                } else {
                    for (y in 0 until Geometry.PANEL_H) {
                        val o = y * stride
                        var same = true
                        for (i in 0 until stride) if (now[o + i] != last[o + i]) { same = false; break }
                        if (!same) { if (first < 0) first = y; lastRow = y }
                    }
                }
                if (first < 0) return null
                val rows = lastRow - first + 1
                val raw = now.copyOfRange(first * stride, (first + rows) * stride)
                System.arraycopy(raw, 0, last, first * stride, raw.size)   // exactly what is sent
                val blob = Zl.deflate(raw)
                return Ctl(t = "panel", arm = if (arm == Arm.LEFT) "L" else "R", y0 = first, rows = rows,
                    blobLen = blob.size, rawLen = raw.size) to blob
            }
        }
        val mirrorListener = LensPanels.LensListener { arm -> markPanel(arm) }
        // §71 (2026-11-04): anything that escapes one of this session's coroutines (the
        // forwarding job's collectors and ticker, the start, cleardiag, restart) ends THIS
        // session, logged. The host's scope has no handler of its own, and on the phone an
        // uncaught throwable ends the process. Cancellation never reaches a handler.
        val sessionGuard = CoroutineExceptionHandler { _, e ->
            Log.e("transport-server", "session coroutine failed — closing session", e)
            try { sock.close() } catch (c: Exception) { /* closing */ }
        }
        // liveness (see SEAM_PING_MS): when this driver last sent ANY frame,
        // and whether it has ever sent a `ping` (only then is quiet enforced)
        val lastRecv = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        val peerPings = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            val (hello, _) = inp.readCtl()
            if (hello.t == "status") {
                // a probe, not a claim: answer and leave — the driver slot,
                // onRemoteDriver and the local shell are never touched (§19.2)
                if (!wm.damage.core.util.Secrets.same(hello.token, token)) {   // C§10.2: constant time (S1-1 P6)
                    out.send(Ctl(t = "busy", detail = "bad token"))
                    return
                }
                val st = statusFor?.invoke()
                    ?: SeamStatus(wantsRadio = true, driving = inner.state.value.started)
                out.send(Ctl(t = "status", ok = st.wantsRadio, connected = st.driving, detail = st.line))
                return
            }
            if (hello.t != "hello" || !wm.damage.core.util.Secrets.same(hello.token, token)) {
                out.send(Ctl(t = "busy", detail = "bad token"))
                return
            }
            synchronized(this) {
                if (driver != null) {
                    out.send(Ctl(t = "busy", detail = driver!!.inetAddress.toString()))
                    return
                }
                driver = sock
                holdsSlot = true
            }
            out.send(Ctl(t = "grant"))
            Log.i("transport-server", "remote shell ${sock.inetAddress} claimed the transport")
            onRemoteDriver(true)
            lastRecv.set(System.currentTimeMillis())

            // ONE forwarding job per session: the sender drains the outbox in
            // order; events (with the id-mapped done router), state and panel
            // updates all post into it. A send failure ends the session rather
            // than throwing into the shared scope.
            fwd = scope.launch(sessionGuard) {
                launch {
                    try {
                        for (o in outbox) when (o) {
                            is Out.Msg -> out.send(o.ctl, o.blob)
                            is Out.Panel -> buildPanel(o.arm)?.let { (c, blob) -> out.send(c, blob) }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // an IOException is the link ending; anything else is a
                        // defect — either way the session ends here, never in
                        // the host's scope (round 2, b2-4)
                        Log.e("transport-server", "sender ended — closing session: ${e.message}")
                        try { sock.close() } catch (c: Exception) { /* closing */ }
                    } catch (e: Throwable) {
                        // §71 (2026-11-04): an Error ends the session the same way. Left to
                        // the scope, it reaches the thread's handler, and on the phone that
                        // ends the APK's process, the glasses' own session with it. (The
                        // close is guarded in both branches: its IOException would escape too.)
                        Log.e("transport-server", "sender ended — closing session", e)
                        try { sock.close() } catch (c: Exception) { /* closing */ }
                    }
                }
                launch {
                    inner.events.collect { ev ->
                        if (ev is TransportEvent.FlushDone) {
                            val prev = rendezvous.putIfAbsent(ev.id, ev)
                            if (prev is Long) {
                                rendezvous.remove(ev.id)
                                post(Ctl(t = "done", id = prev, ok = ev.ok,
                                    ackMs = ev.ackMs, bytes = ev.bytes, error = ev.error))
                            }
                            // prev == null: deposited; the submitter completes
                        } else {
                            toCtl(ev)?.let { post(it) }
                        }
                    }
                }
                launch {
                    inner.state.collect { st -> post(Ctl(t = "state", state = st.toWire())) }
                }
                launch {
                    // the liveness ticker: say we are here, and end a session
                    // whose driver spoke liveness and then went silent — the
                    // close lands in the reader's catch, so the standard
                    // teardown (inner stop + onRemoteDriver(false)) hands the
                    // glasses back to the local shell within seconds
                    while (isActive) {
                        delay(pingMs)
                        post(Ctl(t = "ping"))
                        val quiet = System.currentTimeMillis() - lastRecv.get()
                        if (peerPings.get() && quiet > quietMs) {
                            Log.e("transport-server", "driver ${sock.inetAddress} quiet for ${quiet / 1000} s " +
                                "(silent path death) — ending the session so the local shell can drive")
                            try { sock.close() } catch (e: Exception) { /* closing */ }
                            return@launch
                        }
                    }
                }
            }
            // the mirror stream: both full panels first, then every change
            inner.mirror.addListener(mirrorListener)
            for (arm in Arm.entries) markPanel(arm)
            while (running) {
                val (c, blob) = inp.readCtl()
                lastRecv.set(System.currentTimeMillis())
                when (c.t) {
                    "ping" -> peerPings.set(true)   // receive time recorded above
                    "start" -> {
                        when {
                            inner.state.value.started -> {
                                // ADOPT ("the session outlives the driver",
                                // 2026-08-31): a claim of a LIVE session is
                                // answered started at once — no teardown, no
                                // re-choreography; the driver rebaselines the
                                // panels with its own keyframe. This is the
                                // G2CC decoupling: the radio session belongs
                                // to this host, drivers come and go.
                                Log.i("transport-server", "driver ${sock.inetAddress} ADOPTED the live session")
                                // a FRESH snapshot strictly before the startok:
                                // the outbox is FIFO, so every stale pre-start
                                // state frame drains before it — the client can
                                // never see started=false after its start()
                                // returns (the recurring seam-test race,
                                // root-caused 2026-09-01)
                                post(Ctl(t = "state", state = inner.state.value.toWire()))
                                post(Ctl(t = "started"))
                            }
                            startJob?.isActive == true ->
                                post(Ctl(t = "startfail", detail = "a start is already in progress"))
                            else -> {
                                val warmup = blob ?: ByteArray(0)
                                startJob = scope.launch(sessionGuard) {
                                    try {
                                        inner.start(warmup)
                                        // fresh snapshot before the startok —
                                        // see the ADOPT branch's ordering note
                                        post(Ctl(t = "state", state = inner.state.value.toWire()))
                                        post(Ctl(t = "started"))
                                    } catch (e: CancellationException) {
                                        post(Ctl(t = "startfail", detail = "start cancelled: the driver left"))
                                        throw e
                                    } catch (e: Exception) {
                                        Log.e("transport-server", "inner start failed", e)
                                        post(Ctl(t = "startfail", detail = e.message ?: e.toString()))
                                    }
                                }
                            }
                        }
                    }
                    "flush" -> {
                        val ops = ArrayList<DisplayOp>(c.ops.size)
                        val tail = ArrayList<ByteArray>()
                        val held = HashSet<Int>()
                        var off = 0
                        var bad = false
                        for (w in c.ops) {
                            when (w.k) {
                                "kf" -> {
                                    ops.add(DisplayOp.Keyframe(blob!!.copyOfRange(off, off + w.len)))
                                    off += w.len
                                }
                                "d" -> {
                                    ops.add(DisplayOp.Delta(w.box.rect(),
                                        blob!!.copyOfRange(off, off + w.len), w.disp))
                                    off += w.len
                                }
                                "c" -> ops.add(DisplayOp.Copy(w.src.rect(), w.dst.rect(), w.disp))
                                "cp" -> ops.add(DisplayOp.CopyPair(w.src.rect(), w.dst.rect(), w.box.rect(), w.dst2.rect()))
                                "sp" -> {
                                    ops.add(DisplayOp.StereoPair(w.src.rect(), w.dst.rect(),
                                        blob!!.copyOfRange(off, off + w.len)))
                                    off += w.len
                                }
                                "cw" -> {
                                    ops.add(DisplayOp.CacheWrite(blob!!.copyOfRange(off, off + w.len)))
                                    off += w.len
                                }
                                "dt2" -> {
                                    ops.add(DisplayOp.DrawText2(w.off, w.box[0], w.box[1], w.box[2], w.disp,
                                        blob!!.copyOfRange(off, off + w.len)))
                                    off += w.len
                                }
                                "di2" -> ops.add(DisplayOp.DrawImage2(w.off, w.box[0], w.box[1], w.box[2], w.disp, w.src[0], w.src[1]))
                                "fl" -> ops.add(DisplayOp.Fill(w.src.rect(), w.dst.rect(), w.disp))
                                "lu" -> ops.add(DisplayOp.Lut(w.src.rect(), w.dst.rect(), IntArray(16) { e -> (w.box[e / 4] shr (4 * (3 - e % 4))) and 0xF }))
                                "cl" -> ops.add(DisplayOp.Clip(w.src.rect(), w.dst.rect()))
                                "ph" -> ops.add(DisplayOp.PresentHint(w.box[0], w.box[1]))
                                "cw2" -> {
                                    ops.add(DisplayOp.CacheWrite2(blob!!.copyOfRange(off, off + w.len)))
                                    off += w.len
                                }
                                "dt" -> {
                                    ops.add(DisplayOp.DrawText(w.off, w.box[0], w.box[1], w.disp,
                                        blob!!.copyOfRange(off, off + w.len)))
                                    off += w.len
                                }
                                "di" -> ops.add(DisplayOp.DrawImage(w.off, w.box[0], w.box[1], w.disp))
                                "tl" -> { tail.add(blob!!.copyOfRange(off, off + w.len)); off += w.len }
                                "hd" -> held.add(w.off)
                                else -> {
                                    // an unknown kind desynchronizes the payload
                                    // offsets — every later op would carry the
                                    // WRONG bytes; reject the whole flush loudly
                                    Log.e("transport-server", "unknown op kind '${w.k}' — flush ${c.id} rejected")
                                    post(Ctl(t = "done", id = c.id, ok = false,
                                        error = "unknown op kind '${w.k}' (version skew?)"))
                                    bad = true
                                }
                            }
                            if (bad) break
                        }
                        if (!bad && !inner.state.value.started) {
                            post(Ctl(t = "done", id = c.id, ok = false, error = "transport not started"))
                        } else if (!bad) {
                            val clientId = c.id
                            try {
                                val innerId = runBlocking {
                                    inner.submit(FlushRequest(ops, c.epoch, c.label, c.wide, c.writer, tail, held))
                                }
                                val prev = rendezvous.putIfAbsent(innerId, clientId)
                                if (prev is TransportEvent.FlushDone) {
                                    // the completion beat us here: it deposited
                                    rendezvous.remove(innerId)
                                    post(Ctl(t = "done", id = clientId, ok = prev.ok,
                                        ackMs = prev.ackMs, bytes = prev.bytes, error = prev.error))
                                }
                            } catch (e: Exception) {
                                post(Ctl(t = "done", id = clientId, ok = false,
                                    error = e.message ?: e.toString()))
                            }
                        }
                    }
                    "cleardiag" -> scope.launch(sessionGuard) {
                        try { inner.clearDiagFlags() } catch (e: Exception) {
                            Log.w("transport-server", "cleardiag: ${e.message}")
                        }
                    }
                    "brightness" -> inner.setBrightness(c.auto, c.level)
                    "linkpriority" -> inner.setLinkPriority(c.detail)
                    "restart" -> scope.launch(sessionGuard) {
                        try { inner.restartSession("remote driver: ${c.detail}") } catch (e: Exception) {
                            Log.w("transport-server", "restart: ${e.message}")
                        }
                    }
                    "stop" -> {
                        // a driver RELEASING its claim — never a remote
                        // teardown: the session belongs to THIS host and
                        // persists for the next driver (the local shell
                        // resumes and adopts via onRemoteDriver). Only a
                        // fresh session still mid-start is aborted, through
                        // its own rollback.
                        runBlocking { startJob?.cancelAndJoin() }
                        break
                    }
                    else -> Log.w("transport-server", "unknown control '${c.t}' ignored")
                }
            }
        } catch (e: EOFException) {
            Log.i("transport-server", "remote shell ${sock.inetAddress} disconnected")
        } catch (e: Exception) {
            Log.w("transport-server", "driver session error: ${e.message}")
        } catch (e: Throwable) {
            // §71 (2026-11-04): an Error ends this driver's session through the
            // teardown below, never the phone's process (an Error that escapes a
            // thread ends it on Android, and the glasses' session with it)
            Log.e("transport-server", "driver session failed", e)
        } finally {
            try {
                inner.mirror.removeListener(mirrorListener)
                fwd?.cancel()
                outbox.close()
                try { sock.close() } catch (e: Exception) { /* closed */ }
                // a FRESH session still mid-start is cancelled and awaited: its
                // rollback disconnects. A LIVE session is deliberately left
                // running — the session outlives the driver (2026-08-31), so the
                // local shell resumes by ADOPTING it: one keyframe, no blink,
                // the lease never lapses. (The old inner.stop() here was blink #1
                // of Adam's two per WiFi edge.)
                try { runBlocking { startJob?.cancelAndJoin() } } catch (e: Exception) { Log.w("transport-server", "start cancel: ${e.message}") }
                // only a connection that actually HELD the driver slot may signal
                // the local shell to take back over — a rejected connection must
                // not trigger a dual-driver overlap (review round 1)
                if (holdsSlot) onRemoteDriver(false)
            } finally {
                // release the slot LAST (round 3 D6): a reconnect during teardown is
                // answered "busy", never granted a transport still being stopped.
                // §71: released even when a teardown step above throws (the throwable
                // then reaches the thread's catch); otherwise every later driver would
                // be answered "busy" for the life of the process.
                synchronized(this) { if (driver === sock) driver = null }
            }
        }
    }

    private fun toCtl(ev: TransportEvent): Ctl? = when (ev) {
        is TransportEvent.Input -> Ctl(t = "input", evType = ev.type, evSource = ev.source)
        is TransportEvent.Text -> Ctl(t = "typed", detail = ev.line)
        is TransportEvent.Lease -> Ctl(t = "lease", held = ev.held, detail = ev.detail)
        is TransportEvent.Link -> Ctl(t = "link", connected = ev.connected, detail = ev.detail)
        is TransportEvent.DiagFlags -> Ctl(t = "flags", flags = ev.flags)
        is TransportEvent.Fault -> Ctl(t = "fault", detail = "${ev.what}:${ev.detail}")
        is TransportEvent.Note -> Ctl(t = "note", detail = "${ev.kind}:${ev.detail}")
        is TransportEvent.SilentMode -> Ctl(t = "silent", held = ev.on)
        // 0.64: two Boolean fields the control frame already has — no new JSON key; an older driver logs
        // an unknown control and goes on
        is TransportEvent.Wear -> Ctl(t = "wear", held = ev.worn, ok = ev.first)
        is TransportEvent.Battery -> Ctl(t = "batt", gPct = ev.glassesPct, gChg = ev.glassesCharging, rPct = ev.ringPct)
        // FIRMWARE.md §3 (F1.3): the four numbers, colon-separated, like a note's kind:detail
        is TransportEvent.Presented -> Ctl(t = "present", detail = "${ev.seq}:${ev.workerUs}:${ev.copyUs}:${ev.transferUs}:${ev.path}")
        // build C2: a 115 report's fields as "field:value" pairs, and a telemetry read's field 39 and mode-27 refusal, in
        // the detail string the control frame already has — no new JSON key; an older peer logs an unknown control
        is TransportEvent.Applied -> Ctl(t = "applied", detail = ev.report.fields.entries.joinToString(",") { "${it.key}:${it.value}" })
        is TransportEvent.LocalRead -> Ctl(t = "localread", detail = "${ev.boundIds ?: ""}:" +
            (ev.refusal27?.let { "${it.mode}:${it.reason}:${it.seq}" } ?: ""))
        is TransportEvent.FlushDone -> null   // delivered per-flush with id mapping
        // build C2: the rules' 114 counting is not carried across the seam (the dev override); the `motion` note is
        is TransportEvent.LocalBody -> null
    }

    override fun close() {
        running = false
        server?.close()
        driver?.close()
        // connections that never became the driver (R3#3)
        for (c in accepted) try { c.close() } catch (e: Exception) { /* closing */ }
    }
}

/**
 * The client side of the mirror stream: packed per-lens panels the seam
 * server sends as row-range updates. Never exact (it lags the far end), so the
 * shell's divergence check ignores it; every replica on this side draws it.
 */
class RemoteMirror : LensPanels {
    override val exact: Boolean get() = false
    override val stride: Int = (Geometry.PANEL_W + 1) / 2
    private val panels = mapOf(
        Arm.LEFT to ByteArray(stride * Geometry.PANEL_H),
        Arm.RIGHT to ByteArray(stride * Geometry.PANEL_H),
    )
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<LensPanels.LensListener>()

    override fun panel(arm: Arm): ByteArray = panels.getValue(arm)
    override fun snapshot(arm: Arm): ByteArray = synchronized(panels) { panels.getValue(arm).copyOf() }
    override fun addListener(l: LensPanels.LensListener) { listeners.add(l) }
    override fun removeListener(l: LensPanels.LensListener) { listeners.remove(l) }

    /** Apply a row-range update: [rows] whole packed rows starting at [y0]. */
    fun apply(arm: Arm, y0: Int, rows: Int, packed: ByteArray, off: Int = 0) {
        require(y0 >= 0 && rows >= 0 && y0 + rows <= Geometry.PANEL_H) { "panel rows $y0+$rows out of range" }
        require(off + rows * stride <= packed.size) { "panel update short: ${packed.size - off} B for $rows rows" }
        synchronized(panels) { System.arraycopy(packed, off, panels.getValue(arm), y0 * stride, rows * stride) }
        for (l in listeners) l.panelChanged(arm)
    }
}

// ================================================================== status
/** What a seam host reports to a non-claiming probe (HANDOFF.md §19.2). */
data class SeamStatus(val wantsRadio: Boolean, val driving: Boolean, val line: String = "")

/**
 * The PC's standby question: is the APK up, and does it own the radio? One
 * short connection sending `Ctl(t="status")` — never a claim, so the phone's
 * driver slot and shell are untouched. An OLD server answers the unknown
 * frame with `busy` — reported as reachable with [Result.Reachable.wantsRadio]
 * null, which the standby policy treats as WANTING the radio (never contend
 * with an APK that cannot be asked).
 */
object SeamProbe {
    sealed class Result {
        object Unreachable : Result()
        data class Reachable(val wantsRadio: Boolean?, val driving: Boolean, val detail: String) : Result()
    }

    fun probe(host: String, port: Int, token: String, windowMs: Int = 4_000): Result = try {
        java.net.Socket().use { s ->
            // The bounded window is a liveness DECISION of the SEAM_QUIET_MS
            // class, not a work-abandoning timeout: the standby loop polls on
            // pacing, "no answer inside the window" means "not present", and
            // the next poll simply asks again. Nothing is cancelled.
            s.connect(java.net.InetSocketAddress(host, port), windowMs)
            s.soTimeout = windowMs
            s.tcpNoDelay = true
            val out = DataOutputStream(s.getOutputStream().buffered())
            val inp = DataInputStream(s.getInputStream().buffered())
            out.send(Ctl(t = "status", token = token))
            val (r, _) = inp.readCtl()
            when (r.t) {
                "status" -> Result.Reachable(r.ok, r.connected, r.detail)
                else -> Result.Reachable(null, false, "server answered '${r.t}' (predates the probe)")
            }
        }
    } catch (e: Exception) {
        Result.Unreachable
    }
}
