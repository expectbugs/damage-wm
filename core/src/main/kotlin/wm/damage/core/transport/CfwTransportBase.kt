package wm.damage.core.transport

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import wm.damage.core.geom.FidAllocator
import wm.damage.core.geom.FidTracker
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.LintError
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.util.Log
import wm.damage.core.wire.AaFrame
import wm.damage.core.wire.CaseMsg
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.wire.LaunchMsg
import wm.damage.core.wire.LoggerMsg
import wm.damage.core.wire.Pb
import wm.damage.core.wire.RingMsg
import wm.damage.core.wire.SettingsMsg
import wm.damage.core.wire.WearMsg

/**
 * The CFW transport choreography, sans-IO: capability gate, carrier CREATE,
 * FB lease on both arms with 45 s renewal, the sacrificial warmup, idle
 * keepalive, msgId/MapSessionId/fid discipline, <=3800 B fragmenting, the
 * pipelined message window, and ack routing. Subclasses supply only the wire
 * ([writeArm], [connectLink]/[disconnectLink]) and feed notifications to
 * [onNotifyPacket] — SimTransport and the phone's BleTransport run the SAME
 * protocol brain the selfcheck exercises.
 *
 * Concurrency model (rebuilt after review round 1 found the original racing
 * every counter and ack-gating each fragment — the forbidden pattern):
 *
 *  - TWO worker lanes. The IMAGE lane owns fids and MapSessionId and writes
 *    flushes strictly in submission order (fid order == wire order by
 *    construction). The CONTROL lane carries lease renewal, keepalive and the
 *    carrier refresh — it never touches the ack window, so a stalled ACK
 *    stream can freeze pixels but cannot cost the lease. (A stalled WRITE is
 *    different: [wire] is held per message across writeArm, so a GATT write
 *    that never returns blocks renewals too — the 90 s fail-open is the
 *    backstop there; nothing in software can reach a link that will not
 *    take a byte.)
 *  - [wire] is a mutex held per MESSAGE write (all AA packets of one EvenHub
 *    message): the two lanes may interleave between messages — legal, each
 *    message reassembles independently — but never inside one. msgId and the
 *    AA seq are allocated under the same mutex, so counter order matches wire
 *    order.
 *  - Each image fragment message takes a window slot ([WINDOW]=3) and frees it
 *    when its ack arrives (any thread; the pending map is concurrent) — real
 *    pipelining per Faceclaw's exercised CFW path. Flush completion is the
 *    FINAL fragment's ack, handled asynchronously so the image lane moves
 *    straight on to the next flush.
 *
 * Reference arm split (overview.md §2, graded strong-not-proven — verify with
 * a two-arm capture at first light): bulk pixels -> LEFT, control -> RIGHT;
 * events and acks arrive on RIGHT.
 *
 * The mirror (HANDOFF.md §8.2): [mirrorSim] is a firmware model fed the exact
 * packets this transport writes — AFTER each write succeeds, so a failed write
 * leaves it untouched — and is what every replica draws. A subclass that IS a
 * firmware model (the sim transport) passes its own sim in and nothing is
 * teed; a hardware transport passes null and gets a private mirror. The
 * mirror's own notifications are discarded; a decode/fid/session event it
 * reports is the model predicting that the firmware would reject or skip our
 * bytes in silence, so it is surfaced as a `mirror/<kind>` fault.
 */
abstract class CfwTransportBase(
    protected val scope: CoroutineScope,
    private val name: String,
    mirrorSim: GlassFirmwareSim? = null,
    /** Build C1-P: the one small file that keeps the C1 ladder's stage across a restart of the process ([c1Stage]) —
     *  the app's data directory on the phone and the PC; null keeps it in memory only (the simulator, the tests). */
    private val c1StageFile: java.nio.file.Path? = null,
    /** Build C1-P R1 §1: the last run ended on an uncaught error (its record was pending when this process started; the
     *  phone's first stack only). A stored stage above 0 then reads as 0 and the file is set to 0 ([readC1Stage]). */
    private val c1StageStepDown: Boolean = false,
) : Transport {

    /** The firmware model behind [mirror]. */
    protected val mirrorSim: GlassFirmwareSim = mirrorSim ?: GlassFirmwareSim()
    private val teeMirror = mirrorSim == null
    override val mirror: LensPanels get() = this.mirrorSim

    init {
        // build C1 (spec §6.5): the area-unknown window's nominal end is read on the clock this transport writes with
        this.mirrorSim.motionClock = { nowMs() }
        if (teeMirror) {
            this.mirrorSim.attachListener(object : GlassFirmwareSim.SimDiag {
                override fun event(kind: String, detail: String) {
                    when (kind) {
                        "decode", "fid", "session", "msgid", "compressmode", "abort", "image" ->
                            emitFault("mirror/$kind", detail)      // the model predicting a silent rejection
                        "lease", "warmup", "launch", "transport", "proto" ->
                            Log.i(name, "mirror/$kind: $detail")   // first-light narration, visible
                        else -> Log.d(name, "mirror/$kind: $detail")
                    }
                }
                override fun notify(arm: Arm, packet: ByteArray) {}   // the model's acks are not the glasses'
                override fun panelChanged(arm: Arm) {}
            })
        }
    }

    /** Write one AA packet and, once it went out, apply it to the mirror. Every
     *  packet this transport sends passes through here.
     *
     *  P5 item 16 (the identity-guard sweep's IG-2, its corrected fix): [atEpoch] is the session of the WORK the packet
     *  belongs to. A message in progress when its session ends is still written whole (the wire is what it was: `wire`
     *  is held per message, and an AA frame is never abandoned part-way on an arm that is still connected), but its
     *  packets after the end are not applied to the mirror: the mirror's reset at the end dropped the open image
     *  stream, and the tail would complete a fragment that opens nothing — the model then marks that session id broken
     *  for the rest of the process and refuses the next ids near it (`mirror/session`, then divergence episodes on a
     *  pair that draws correctly). The epoch moves before each reset that follows it (`onLinkDown`, `stop`) and the test
     *  and the write share the mirror's monitor with the reset, so a tee that passes its test is applied before the
     *  reset and one that arrives after it fails the test. Counted, and said at the next stop or start
     *  ([sayStaleTees]). The failed start's rollback resets without moving the epoch: its only image is the
     *  single-fragment warmup, so nothing lasting can follow it. */
    private suspend fun writePacket(arm: Arm, packet: ByteArray, atEpoch: Long) {
        writeArm(arm, packet)
        if (teeMirror) synchronized(mirrorSim) {
            if (atEpoch == sessionEpoch.get()) mirrorSim.write(arm, packet, nowMs()) else staleTees++
        }
    }

    /** P5 item 16: packets of an ended session written after its end and not applied to the mirror. Under the
     *  mirror's monitor; read and zeroed by [sayStaleTees]. */
    private var staleTees = 0

    /** One `control` note when packets of an ended session were kept from the mirror since the last time this was
     *  asked — at a stop (after the disconnect: no packet of the old session leaves after it) and at a start (a link
     *  end the keeper did not follow with a stop). */
    private fun sayStaleTees(where: String) {
        if (!teeMirror) return
        val n = synchronized(mirrorSim) { staleTees.also { staleTees = 0 } }
        if (n > 0) emitNote("control", "$n packet(s) of the ended session left after its end and were not applied to the mirror ($where)")
    }

    override fun injectInput(type: Int) = emitInput(type, EvenHubMsg.SRC_RING, injected = true)
    /** For the shell rigs: the ring's own stock message, as [routeEvent] emits it (not a screen's gesture). */
    internal fun ringStockForTest(type: Int) = emitInput(type, EvenHubMsg.SRC_RING)

    override fun injectText(line: String) {
        if (!_events.tryEmit(TransportEvent.Text(line))) {
            Log.e(name, "typed-text event buffer overflow — a line was DROPPED")
        }
    }

    /** Phase 0 probe state (§49): the log stream is wanted until a `logger=off`
     *  probe; the firmware ends it at every session CREATE, so each start
     *  re-sends the switch while this holds. Not persisted: a process restart
     *  leaves it off. */
    @Volatile private var loggerWanted = false

    override fun devProbe(name: String, value: String) {
        Log.i(this.name, "probe: $name=$value")
        emitNote("probe", "$name=$value")
        val started = _state.value.started
        when (name) {
            "diag" -> {
                if (value == "clear") {
                    // mode 7 sub 0: the sticky diagnostics, the fid ring and — on contract 2 — the
                    // image-lane refusal record (fields 23-25). The transport resyncs its own fid
                    // tracker with it, so this is the one path that may send it.
                    if (!started) { Log.w(this.name, "probe diag=clear not sent: no session"); return }
                    scope.launch { clearDiagFlags() }
                    return
                }
                val sub = when (value) {
                    "show" -> 2
                    "hide" -> 1
                    else -> { Log.w(this.name, "probe diag=$value: expected show | hide | clear"); return }
                }
                if (!started) { Log.w(this.name, "probe diag=$value not sent: no session"); return }
                // CfwModes.diag: [7][sub] rides the image lane like every mode
                // message; it burns no fid and draws only into the physical
                // framebuffer, never the shadow the mirror models
                imageQueue.trySend(ImgWork.Raw(sessionEpoch.get(), CfwModes.diag(sub), null))
            }
            "logger" -> {
                val on = when (value) {
                    "on" -> true
                    "off" -> false
                    else -> { Log.w(this.name, "probe logger=$value: expected on | off"); return }
                }
                loggerWanted = on
                if (!started) { Log.w(this.name, "probe logger=$value: no session yet (the next start sends it)"); return }
                controlQueue.trySend(loggerSwitch(sessionEpoch.get(), on))
            }
            // FIRMWARE.md §3 (a Damage build only; an upstream build ignores field 112).
            // A flag set asked for here is WANTED: the keeper re-arms it after every session
            // start under the hold-back rule (armFeatures); `flags=clear` drops the wish.
            "telemetry", "flags", "cache", "cachesize" -> {
                // `cache=miscount` is the SHELL's probe (0.64: the cache-write ledger lives there). The
                // `probe` note above carries it to the shell, which adds one atlas ack the glasses never
                // saw to its ledger; nothing is sent from here and nothing new goes on the wire.
                if (name == "cache" && value == "miscount") return
                val (op, asked) = when {
                    name == "telemetry" && value == "read" -> DamageMsg.OP_TELEMETRY to nextTelemetryId()
                    name == "cache" && value == "info" -> DamageMsg.OP_CACHE_INFO to nextTelemetryId()
                    name == "cachesize" && value.toIntOrNull() in DamageMsg.CACHE_MIN_KIB..DamageMsg.CACHE_BUDGET_KIB -> DamageMsg.OP_CACHE_SIZE to value.toInt()
                    name == "flags" && value == "clear" -> DamageMsg.OP_FLAGS_CLEAR to 0
                    name == "flags" && value == "probe" -> DamageMsg.OP_FLAGS_SET to DamageMsg.FLAG_PROBE
                    name == "flags" && value.startsWith("0x") && value.drop(2).toIntOrNull(16) in 0..0xFFFF ->
                        DamageMsg.OP_FLAGS_SET to value.drop(2).toInt(16)
                    else -> { Log.w(this.name, "probe $name=$value: expected telemetry=read, cache=info|miscount, cachesize=${DamageMsg.CACHE_MIN_KIB}..${DamageMsg.CACHE_BUDGET_KIB} or flags=clear|probe|0xNNNN"); return }
                }
                // build C2-FD (decisions AM.3): a set naming a bit `FIRMWARE.md` §3 does not define (a typing error at the
                // trial) is not sent — a build refuses it unchanged (status 2) while AG.2 would believe its clears at once
                if (op == DamageMsg.OP_FLAGS_SET && asked and DamageMsg.FLAGS_DEFINED.inv() != 0) {
                    emitNote("probe", "$name=$value not sent: bit(s) 0x${(asked and DamageMsg.FLAGS_DEFINED.inv()).toString(16)} are not " +
                        "flags (defined: 0x${DamageMsg.FLAGS_DEFINED.toString(16)}, FIRMWARE.md §3)")
                    return
                }
                // build C1 (spec §6.1): on a C1 build ZWRITE and ENGINE are the ladder's, never a hand-set wish's —
                // a bit the stage does not allow is taken out here, and said
                val caps0 = damageCaps
                // build C2 (§6.8): and BIND on a bit-10 build — "a hand flags= probe cannot arm bit 4 beyond the stage" (a
                // held-back stage 4 is 3)
                val beyond = if (op == DamageMsg.OP_FLAGS_SET && isC1(caps0)) asked and ladderBits(caps0) and ladderFlags(effectiveStage(), caps0!!).inv() else 0
                if (beyond != 0) emitNote("probe", "$name=$value: flag bit(s) 0x${beyond.toString(16)} are the C1 ladder's (stage $c1Stage" +
                    (if (effectiveStage() != c1Stage) ", held back to ${effectiveStage()}" else "") + ") — not armed by hand; probe c1=N sets the stage")
                val arg = asked and beyond.inv()
                if (op == DamageMsg.OP_FLAGS_SET) wantedFlags = arg
                if (op == DamageMsg.OP_FLAGS_CLEAR) wantedFlags = 0
                // asking for DRAW2 by hand is the "try again" a hold-back names (FIRMWARE.md §1.6)
                if (op == DamageMsg.OP_FLAGS_SET && arg and DamageMsg.FLAG_DRAW2 != 0) draw2HeldBack = false
                if (!started) { Log.w(this.name, "probe $name=$value not sent: no session" + (if (op == DamageMsg.OP_FLAGS_SET) " (the next start arms it)" else "")); return }
                if (damageCaps == null) emitNote("probe", "$name=$value sent to a build without DamageCaps — expect no answer")
                if (op == DamageMsg.OP_FLAGS_SET) {
                    lastArmedAtMs = nowMs()
                    // build C1's ruling B-M1: a ladder bit armed by hand (within the stage) is a rung's byte too — it
                    // records its stage before it goes out; a set that only takes bits away keeps the record it found
                    if (isC1(caps0)) ladderArmedStage = maxOf(ladderArmedStage, ladderStageOf(arg))
                    if (isC1(caps0) && ladderStageOf(arg) >= BIND_STAGE) bindArmed(lastArmedAtMs!!)     // build C2: stage 4's rung by hand (C3: or 5's)
                }
                // DRAW2 is the session's, not the wish's: while it is in force the shell draws with modes
                // 17–24 and its atlas is a v2 layout, so a hand-set flag set keeps bit 2 on the wire (a clear
                // included) and the session keeps drawing; the next start decides DRAW2 again
                var wireOp = op
                var wireArg = arg
                if (_state.value.flagsInForce and DamageMsg.FLAG_DRAW2 != 0 && (op == DamageMsg.OP_FLAGS_SET || op == DamageMsg.OP_FLAGS_CLEAR) &&
                    arg and DamageMsg.FLAG_DRAW2 == 0) {
                    wireOp = DamageMsg.OP_FLAGS_SET
                    wireArg = arg or DamageMsg.FLAG_DRAW2
                    emitNote("probe", "$name=$value: DRAW2 stays armed for this session (the shell draws with it) — sent flags 0x${wireArg.toString(16)}")
                }
                // op 5 and FLAGS_SET both answer on request id 0, and a probe's reply is
                // indistinguishable from the start's on the wire: a `cachesize=64` probe issued
                // while `requestCacheSize` awaits 160 could answer it with status 0, which is
                // §63.3 item 3's failure (a 160 KiB atlas over a 64 KiB cache) by another route.
                // The probes are `glassdrive.py`'s and run against a live session (2026-09-16
                // review), so one is refused while a start's id-0 waiter is registered.
                if ((wireOp == DamageMsg.OP_FLAGS_SET || wireOp == DamageMsg.OP_FLAGS_CLEAR ||
                     wireOp == DamageMsg.OP_CACHE_SIZE) && telemetryWaiters.containsKey(0)) {
                    emitNote("probe", "$name=$value not sent: the session start is waiting on an id-0 reply " +
                        "(op 5 and FLAGS_SET share it) and this one would answer it — try again once the start is done")
                    return
                }
                val epoch = sessionEpoch.get()
                val send = {
                    // build C2-FA (decisions AG.2): the bits a hand FLAGS_SET or FLAGS_CLEAR takes away leave the flag state
                    // as it is sent — the phone stops using them before the lenses stop taking them, and the gate, the
                    // shell and the `Local input` row read the state. A bit set by hand is believed only when a start arms
                    // it, as before. (Every other writer of `flagsInForce` — the arming, a lease that ends, the capability
                    // gate, the link's end — keeps it in step already.)
                    val keep = if (wireOp == DamageMsg.OP_FLAGS_CLEAR) 0 else if (wireOp == DamageMsg.OP_FLAGS_SET) wireArg else -1
                    if (epoch == sessionEpoch.get() && _state.value.flagsInForce and keep.inv() != 0) {
                        updateState { it.copy(flagsInForce = it.flagsInForce and keep) }
                        refreshLocalState()
                    }
                    controlQueue.trySend(CtlWork.BothArms(epoch, SettingsMsg.SID, "damage op $wireOp") { DamageMsg.control(wireOp, wireArg) })
                }
                // `FIRMWARE.md` §5.8: a disarm closes nothing on the glasses, so a FLAGS_SET that clears ENGINE goes
                // out only after a CLOSE of every instance has reached both lenses (its ack)
                fun clears(bit: Int) = _state.value.flagsInForce and bit != 0 &&
                    (wireOp == DamageMsg.OP_FLAGS_CLEAR || (wireOp == DamageMsg.OP_FLAGS_SET && wireArg and bit == 0))
                // build C2 (§6.7 P9): and one that clears BIND only after a DISCARD(0xFF, S_heard + 1 − 0x4000, 0xFF, 0) has
                // (its ack) — a disarm clears nothing, and a local instance left drawing would hold its picture until the
                // lease lapses
                val clearsBind = clears(DamageMsg.FLAG_BIND)
                val clearsEngine = clears(DamageMsg.FLAG_ENGINE)
                // build C3 (§7.11, §5.8's rule with EFFECTS added): a disarm of EFFECTS also waits for a CLOSE-all on both
                // lenses — mid-transition it would refuse the in half and leave the out half owning
                val clearsEffects = clears(DamageMsg.FLAG_EFFECTS)
                // build C4 (§8.9): and one that clears PULSE only after a count 0 has — a disarm ends no schedule
                val clearsPulse = clears(DamageMsg.FLAG_PULSE)
                if (clearsBind || clearsEngine || clearsEffects || clearsPulse) scope.launch {
                    if (clearsPulse && !endPulse(epoch, "the probe's flags clear PULSE")) return@launch
                    if (clearsBind && !discardAllLocal(epoch, "the probe's flags clear BIND")) return@launch
                    if ((clearsEngine || clearsEffects) && !closeAllMotion(epoch, "the probe's flags clear ${if (clearsEngine) "ENGINE" else "EFFECTS"}")) return@launch
                    send()
                }
                else send()
            }
            // build C1 (C1-decisions A.17, spec §6.1): the arming ladder's stage, set only here, by hand — 0 nothing, 1
            // ZWRITE, 2 and the 256 KiB cache, 3 and ENGINE (and 4 BIND, 5 EFFECTS, 6 text rows, 7 PULSE). It takes effect at the next session start; never advanced
            // by the transport (a hold-back only lowers it).
            "c1" -> {
                val n = value.toIntOrNull()
                if (n == null || n !in 0..LADDER_TOP_STAGE) { Log.w(this.name, "probe c1=$value: expected 0..$LADDER_TOP_STAGE"); return }
                // build C3 (§7.9): `c1=4` and `c1=5` each lift a hold-back of stage 4 or 5 (one rule, stage 4's)
                var was = LadderRecord()
                // build C2 (§6.8, C2-decisions B.5): `c1=4` lifts a stage-4 hold-back, as the Settings row `Local input`
                // does (the same act); the stage and the lift are one write
                setRecord("C1 ladder: stage") { was = it; it.copy(stage = n, holdBackAt = if (n >= BIND_STAGE) null else it.holdBackAt,
                    holdBackWhy = if (n >= BIND_STAGE) "" else it.holdBackWhy) }
                c1StageSay = null       // C1-P R1 §2 (A 2.2): what the read at creation found no longer stands; this note names it
                c1StageRestored = null
                val caps = damageCaps
                emitNote("keeper", "C1 ladder: stage ${was.stage} → $n (${ladderSays(n)}) — the next session start arms it" +
                    (caps?.let { if (!isC1(it)) "; this build reports no C1 bit, so it arms nothing"
                        else if (n >= BIND_STAGE && !hasBind(it)) "; this build reports no local input (bit 10), so it arms stage 3"
                        else if (n >= EFFECTS_STAGE && !hasEffects(it)) "; this build can arm 4 (no effects, bit 11)"
                        else if (n >= ROWS_STAGE && !hasRows(it)) "; this build can arm 5 (no text rows, bit 12)"
                        else if (n >= PULSE_STAGE && !hasPulse(it)) "; this build can arm 6 (no Pulse, bit 13)" else "" } ?: "") +
                    (if (n >= BIND_STAGE && was.holdBackAt != null) "; local input's hold-back (${was.holdBackWhy}) is lifted" else ""))
                refreshLocalState()
            }
            // build C2: what the transport holds for local input, in one `local` note. Build C3 (§7.9 as ruled, decisions
            // W, D-2): `local=rearm` is the Settings row `Local input · re-arm` — it lifts the hold-back and keeps the
            // stored stage (a stored 5 arms 5 again at the next start); `probe c1=4` keeps its meaning (lifts and sets 4)
            "local" -> {
                if (value == "rearm") {
                    var was = LadderRecord()
                    setRecord("local input: the row's re-arm") { was = it; it.copy(holdBackAt = null, holdBackWhy = "") }
                    if (was.holdBackAt == null) emitNote("keeper", "local input: re-arm asked with nothing held back (stage ${was.stage})")
                    else emitNote("keeper", "local input re-armed by the row: the hold-back (${was.holdBackWhy}) is lifted — the next session " +
                        "start arms stage ${minOf(was.stage, buildTop(damageCaps))} (${ladderSays(was.stage, damageCaps)}); the stored stage stays ${was.stage}")
                    refreshLocalState()
                    return
                }
                if (value != "state") { Log.w(this.name, "probe local=$value: expected local=state or local=rearm"); return }
                val r = record
                val st = _state.value
                emitNote("local", "state: ${st.localInput.ifEmpty { "(no session yet)" }}; stage ${r.stage} (arms ${effectiveStage()}); " +
                    "BIND ${if (st.flagsInForce and DamageMsg.FLAG_BIND != 0) "in force" else "not in force"} (flags 0x${st.flagsInForce.toString(16)}); " +
                    "bit 10 ${if (hasBind(damageCaps)) "reported" else "not reported"}; last stage-4 arming " +
                    (r.bindArmedAt?.let { "${hhmm(it)} (${localDay(it)})" } ?: "none") + "; case-in " + (r.caseInAt?.let { hhmm(it) } ?: "none") +
                    "; hold-back " + (r.holdBackAt?.let { "since ${hhmm(it)}: ${r.holdBackWhy}" } ?: "none") + "; S_heard at the start $bindSHeard0")
            }
            // build C1 (spec §3 D3b, A.15): the feel session plays one test program by hand — its records as mode-19
            // writes in the top of this session's cache, then its PLAY — through [sendMotion], which sends nothing (and
            // says why) unless ENGINE is in force. Never from the shell's paint.
            "motion" -> {
                if (value !in wm.damage.core.motion.TestPrograms.NAMES) {
                    Log.w(this.name, "probe motion=$value: expected ${wm.damage.core.motion.TestPrograms.NAMES.joinToString(" | ")}"); return
                }
                // decisions AW.5: refused while BIND is in force — the test programs lie in the top 64 KiB, which at 256 KiB
                // overlaps Main's own region (as `hold` is refused at stage 4)
                if (_state.value.flagsInForce and DamageMsg.FLAG_BIND != 0) {
                    emitNote("motion", "test program $value not sent — BIND is in force (stage 4): the test programs' layout overlaps Main's region"); return
                }
                // laid out for this session's cache; with no session at a nominal 160 KiB, and sendMotion says "no session"
                val st = _state.value
                val built = try { wm.damage.core.motion.TestPrograms.build(value, if (st.started) st.cacheSize else CfwModes.CACHE2_MAX)!! } catch (e: LintError) {
                    emitNote("motion", "test program $value not sent: ${e.message}"); return
                }
                // build C1's ruling B-N11: a tag per play (1..0xFFFF, cycling), so the mirror's END record for each play is
                // its own (slot, tag, ordinal)
                val tp = built.withTag((motionPlayTags.getAndIncrement() and 0x7FFFFFFF) % 0xFFFF + 1)
                // build C1's ruling R1.16: when the PLAY's ack is in — after every image queued before it, so in the
                // order the lens took them — the `played` note tells the shell to put END into its belief of both
                // lenses, so the agreement check finds END there when the instance ends (no divergence, no keyframe)
                val played = CompletableDeferred<Unit>()
                if (sendMotion(tp.messages(), played)) {
                    emitNote("motion", "test program sent (${tp.describe()})")
                    scope.launch {
                        try {
                            played.await()
                            emitNote("motion", wm.damage.core.motion.TestPrograms.playedNote(tp))
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            emitNote("motion", "test program ${tp.name}: its PLAY did not complete (${e.message}) — END is not put into the shell's belief")
                        }
                    }
                }
            }
            // FIRMWARE.md §3, the self-test (mode 16) on the image lane: begin, a step carrying
            // one drawing message (hex), end. The glasses answer through telemetry fields
            // 20–22 (`telemetry=read`), RIGHT only; tools/glassdrive.py's `selftest:` step
            // drives a vector file through here and compares.
            "selftest" -> {
                fun unhex(h: String) = ByteArray(h.length / 2) { i -> h.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
                val image = when {
                    value == "begin" -> CfwModes.selfTestBegin()
                    value == "end" -> CfwModes.selfTestEnd()
                    // the step is built RAW, not through CfwModes.selfTestStep: a vector's refusal
                    // steps carry messages the encoder's own lint refuses (an unknown mode, a short
                    // header), and the firmware is what must refuse them — the runner counts every
                    // step it sent, so one the phone dropped shifted the whole vector by one
                    // (2026-09-15, second review)
                    value.startsWith("step:") -> try {
                        val m = unhex(value.removePrefix("step:"))
                        if (m.isEmpty()) { Log.w(this.name, "probe selftest step: empty message"); return }
                        byteArrayOf(CfwModes.SELF_TEST_MODE.toByte(), 1) + m
                    } catch (e: Exception) { Log.w(this.name, "probe selftest step: ${e.message}"); return }
                    // a vector's cache write goes to the live cache the steps read (the runners do the same)
                    value.startsWith("live:") -> try { unhex(value.removePrefix("live:")) } catch (e: Exception) { Log.w(this.name, "probe selftest live: ${e.message}"); return }
                    else -> { Log.w(this.name, "probe selftest=$value: expected begin | end | step:HEX | live:HEX"); return }
                }
                if (!started) { Log.w(this.name, "probe selftest=$value not sent: no session"); return }
                if (damageCaps?.has(DamageMsg.FEATURE_SELF_TEST) != true) emitNote("probe", "selftest=${value.take(12)} sent to a build without the self-test feature — the image will be treated as a BMP and refused")
                if (value.startsWith("live:")) {
                    // the vector's bytes land in the LIVE cache the shell's atlas sits in: from here that
                    // cache is not the shell's (each write its own writer, so the shell sees every one)
                    val w = "selftest#${liveCacheWrites.incrementAndGet()}@${Integer.toHexString(System.identityHashCode(this))}"
                    updateState { it.copy(cacheWriter = w) }
                    emitNote("probe", "selftest live cache write ($w): the shell's atlas is overwritten — cached text is pixels until the next session")
                }
                imageQueue.trySend(ImgWork.Raw(sessionEpoch.get(), image, null))
            }
            // 0.64 (`HANDOFF.md` §75.4): one WEAR_QUERY by hand. The note says what happened to the
            // query, never "sent" for one that did not leave (the `probe` note above is only the ask).
            "wear" -> {
                if (value != "query") { Log.w(this.name, "probe wear=$value: expected wear=query"); return }
                if (queryWear()) emitNote("wear", "query sent (probe) — op 7, both arms; no reply is a legal answer")
                else {
                    Log.w(this.name, "probe wear=query not sent: no session")
                    emitNote("wear", "query not sent (probe): no session")
                }
            }
            else -> Log.w(this.name, "probe $name=$value: not a probe this transport runs (diag, logger, telemetry, cache, flags, selftest, wear, c1, motion, local; taps= is the shell's)")
        }
    }

    /** 0.64: ask the glasses for their wear state — `SettingsMsg.wearQuery`, op 7 of the fork's field-101
     *  control (`~/damage-cfw patches/settings_ext.c`), written to BOTH arms as the upstream app does
     *  (faceclaw `FaceclawBleCommunicator.java :: enableWearDetectionAndRequestState`, read for the fact —
     *  there after turning the stock detector on, which Damage does not do) through the lane the field-112 probes use: flag
     *  0x20, MagicRandom 0, nothing awaited. Only RIGHT can answer, and only when its cached state is
     *  1 or 2 — no reply is a legal answer. A write that does not leave an arm is the lane's own `probe`
     *  note. False when no session is started: nothing went out. */
    override fun queryWear(): Boolean {
        if (!_state.value.started) return false
        val nonce = (nowMs() and 0xFFFF).toInt()        // carries no meaning: the firmware reads it and op 7 ignores it
        return controlQueue.trySend(CtlWork.BothArms(sessionEpoch.get(), SettingsMsg.SID, "wear query") {
            SettingsMsg.wearQuery(nonce) }).isSuccess
    }

    /** Build C1 (spec §6.1), the motion API the feel session's probe uses: [messages] — a program's records as mode-19
     *  writes, then mode-26 messages ([wm.damage.core.motion.Motion]) — each its own image on the image lane, in
     *  order. Only while ENGINE is in force (the ladder's stage 3 on a bit-7 build, armed this session): otherwise
     *  nothing is sent and the answer is false, with a `motion` note. A mode-19 write here is not the shell's: it is
     *  put on record as another writer's, as a self-test's live write is. Never the shell's paint. [lastDone], when
     *  given, completes with the last message's ack (exceptionally when it fails or the session ends). */
    override fun sendMotion(messages: List<ByteArray>, lastDone: CompletableDeferred<Unit>?): Boolean {
        // build C1's ruling B-N6: [lastDone] rides the last message, so with none it would never complete — fail at once
        if (messages.isEmpty()) {
            emitNote("motion", "not sent: the program has no message")
            lastDone?.completeExceptionally(LintError("not sent: the program has no message"))
            return false
        }
        val st = _state.value
        if (!st.started || st.flagsInForce and DamageMsg.FLAG_ENGINE == 0) {
            emitNote("motion", "not sent: ${if (!st.started) "no session" else "ENGINE is not in force (flags 0x${st.flagsInForce.toString(16)})"}")
            lastDone?.completeExceptionally(LintError("not sent"))
            return false
        }
        for (m in messages) {
            val mode = m.firstOrNull()?.toInt()?.and(0x7F)
            if (mode != 19 && mode != CfwModes.MOTION_MODE) throw LintError("the motion API sends mode 19 and mode 26, not mode $mode")
        }
        val epoch = sessionEpoch.get()
        for ((i, m) in messages.withIndex()) {
            if (m[0].toInt() == 19) {
                val w = "motion#${liveCacheWrites.incrementAndGet()}@${Integer.toHexString(System.identityHashCode(this))}"
                updateState { it.copy(cacheWriter = w) }
            }
            if (!imageQueue.trySend(ImgWork.Raw(epoch, m, if (i == messages.size - 1) lastDone else null)).isSuccess) {
                emitNote("motion", "a ${m.size} B mode-${m[0].toInt() and 0x7F} message not queued — the rest of the program is not sent")
                lastDone?.completeExceptionally(LintError("a message of the program was not queued"))
                return false
            }
        }
        return true
    }

    /** One device-info READ now instead of at the poll's next minute — for a subclass whose probe just
     *  changed what the READ will say (the simulator's knobs). False when no session is started. */
    protected fun readDeviceInfoNow(): Boolean {
        if (!_state.value.started) return false
        // G2CC docs/G2_BLE_PROTOCOL.md §10: the bare `08 02 10 <msgId>` form, as the poll sends it
        return controlQueue.trySend(CtlWork.Settings(sessionEpoch.get(), SettingsMsg.deviceInfoQuery(0))).isSuccess
    }

    /** The poll's telemetry read (0.64, `HANDOFF.md` §75.4 call 5): null = on wherever the poll runs at
     *  its real pace, off on an instant test transport — there the poll runs every 60 ms and its
     *  records would answer other tests' waits for a telemetry reply by another route. A test sets it. */
    @Volatile var pollTelemetry: Boolean? = null
    private fun pollTelemetryOn(): Boolean = pollTelemetry ?: !instant

    /** Build W, the rider for the first flash (the lead's decisions B.5 and E.1; `FIRMWARE.md` §5.7): the glasses'
     *  free memory journaled as `heap3` notes at four points of every session start — `pre-create` (the reset
     *  check's own record), `lease`, `atlas` (the read-back's own record) and `first-frame`. Two of the four are
     *  one TELEMETRY read each, launched and never awaited. Null = on wherever the transport runs at its real
     *  pace, off on an instant test transport — the `pollTelemetry` shape: those tests count telemetry reads, and
     *  an extra read would answer their waits by another route. A test sets it. */
    @Volatile var heapReads: Boolean? = null
    private fun heapReadsOn(): Boolean = heapReads ?: !instant

    private fun nextTelemetryId(): Int {
        var id: Int
        do { id = telemetryIds.incrementAndGet() and 0xFFFF } while (id == 0)   // 0 is the FLAGS ops' echo
        return id
    }

    /** One TELEMETRY (or CACHE_INFO) round trip to RIGHT in session [epoch]: the request is
     *  repeated on the pacing tick until the answer or the session's end (the sweep fails the
     *  waiter) — pacing, never a timeout. Null when the session ended first.
     *
     *  [askBound] above 0 (R3, review 2 2A-2 — the cache count's two labels, through [telemetry]): the
     *  reading ends at that many asks unanswered, and the first write failing ends it too; both THROW
     *  [ReadingEnded] with the cause, for the caller to say. A bound by ASKS, not by time: the shell held
     *  both cache-write lanes under a count reading the glasses never answered, for the whole session.
     *  An answer that arrives after the end is dropped by its id: the waiter goes with the reading
     *  (`finally`) and the next reading asks under an id of its own. 0: unbounded, as before. */
    private suspend fun telemetryRead(epoch: Long, op: Int = DamageMsg.OP_TELEMETRY, label: String = "telemetry",
        askBound: Int = 0): DamageMsg.Telemetry? {
        val id = nextTelemetryId()
        val waiter = CompletableDeferred<DamageMsg.Telemetry>()
        // the first attempt's write failing ends the wait, as it does for the prelude and the
        // capability query (2026-09-15, the third review: without it a characteristic that throws
        // on a link that is still up re-asked for ever, and the start — which the watchdog cannot
        // see until it completes — never returned). Pacing, never a clock.
        val firstFailed = CompletableDeferred<String>()
        // P5 item 9 (wait-no-escape finding 3): RIGHT's write failing on a LATER attempt ends it too — only the first
        // attempt's failure did, and a RIGHT whose writes threw from the second attempt on (an object gone from the bus
        // with no link-end report) left this re-asking every 2 s for good, inside a start the watchdog cannot see
        val rightFailed = CompletableDeferred<String>()
        // completed by the re-ask loop with the count of asks when [askBound] of them went unanswered
        val unanswered = CompletableDeferred<Int>()
        telemetryWaiters[id] = waiter
        val reask = scope.launch {
            var first = true
            var asks = 0
            while (true) {
                if (epoch != sessionEpoch.get()) { waiter.completeExceptionally(LintError("session ended")); break }
                controlQueue.trySend(CtlWork.BothArms(epoch, SettingsMsg.SID, "damage $label $id",
                    failed = if (first) firstFailed else null, rightFailed = rightFailed) { DamageMsg.control(op, id) })
                first = false
                asks++
                delay(CAPABILITY_REASK_MS)
                if (waiter.isCompleted) break
                if (askBound > 0 && asks >= askBound) {
                    // R3: the reading ends here — said once, with the label and the asks; no further ask
                    emitNote("glass", "$label $id not answered after $asks asks ${CAPABILITY_REASK_MS} ms apart — " +
                        "the reading ends here; an answer that arrives later is dropped by its id")
                    unanswered.complete(asks)
                    break
                }
                Log.i(name, "$label $id unanswered after ${CAPABILITY_REASK_MS} ms — asking again")
                // 0.64: once, before the third re-ask, in the journal — the shell holds every cache write
                // under a count reading, and the log is in memory only. Pacing: nothing is given up here.
                if (asks == 3) emitNote("glass", "$label $id unanswered after ${asks * CAPABILITY_REASK_MS} ms ($asks asks) — " +
                    "still asking every ${CAPABILITY_REASK_MS} ms; whatever waits on this read waits with it")
            }
        }
        var ended: ReadingEnded? = null
        val t = try {
            kotlinx.coroutines.selects.select<DamageMsg.Telemetry?> {
                waiter.onAwait { it }
                firstFailed.onAwait { reason ->
                    Log.w(name, "$label $id not written: $reason")
                    if (askBound > 0) ended = ReadingEnded(0, "$label $id not written: $reason")
                    null
                }
                unanswered.onAwait { asks -> ended = ReadingEnded(asks, "$label $id not answered after $asks asks"); null }
                rightFailed.onAwait { reason ->
                    Log.w(name, "$label $id: a re-ask could not be written to RIGHT ($reason) — the read ends here")
                    if (askBound > 0) ended = ReadingEnded(0, "$label $id not written to RIGHT: $reason")
                    null
                }
            }
        } catch (e: Exception) { null } finally { reask.cancel(); telemetryWaiters.remove(id, waiter) }
        ended?.let { throw it }
        return t
    }

    // ---- heap3 (build W, the rider for the first flash; see [heapReads]) ------------------------------------------

    /** The session's `atlas` and `first-frame` points, said once each; reset at every start. */
    private val heapAtlasSaid = java.util.concurrent.atomic.AtomicBoolean(false)
    private val heapFirstFrameSaid = java.util.concurrent.atomic.AtomicBoolean(false)

    /** One `heap3` note from a record already read ([t]): fields 7/8/9 (free KiB of arenas 13/20/27), 18 (the cache's
     *  size), 2 (uptime, in ms) and 12 (lease ticks left). A field the record leaves out reads `?` (the cache: `none`). */
    private fun heapLine(point: String, t: DamageMsg.Telemetry): String =
        "point=$point id=${t.requestId ?: "?"} a13=${t.fields[7] ?: "?"} a20=${t.fields[8] ?: "?"} a27=${t.fields[9] ?: "?"} " +
            "cache=${t.cacheSize ?: "none"} uptime=${t.uptimeMs ?: "?"} lease=${t.leaseTicksLeft ?: "?"}"

    /** A point whose record the start already holds (`pre-create`: the reset check's; `atlas`: the read-back's) —
     *  journaled, no request of its own. */
    private fun heapRecord(point: String, t: DamageMsg.Telemetry) {
        if (heapReadsOn()) emitNote("heap3", heapLine(point, t))
    }

    /** A point that reads (`lease`, `first-frame`): one TELEMETRY read of session [epoch], LAUNCHED — nothing in the
     *  start or the image lane waits on it. It ends with its answer, three asks unanswered, a write that fails, or the
     *  session's end (the sweep), and the note says which. Not read — and said — in the firmware's Silent Mode, while
     *  the shell has let the lease go (the page traffic sleeps, §42), or on a build that does not answer telemetry:
     *  ONE read of the state decides. */
    private fun heapPoint(epoch: Long, point: String) {
        if (!heapReadsOn()) return
        val st = _state.value
        val why = when {
            damageCaps?.has(DamageMsg.FEATURE_TELEMETRY) != true -> "this build does not answer telemetry"
            st.glassesSilent -> "Silent Mode"
            !pageTrafficWanted(st) -> "the shell has let the lease go (the page traffic sleeps)"
            else -> null
        }
        if (why != null) { emitNote("heap3", "point=$point not read: $why"); return }
        scope.launch {
            val line = try {
                val t = telemetryRead(epoch, label = "heap3 $point", askBound = COUNT_ASK_BOUND)
                if (t == null) "point=$point not read: the session ended first" else heapLine(point, t)
            } catch (e: ReadingEnded) {
                if (e.asks > 0) "point=$point not answered after ${e.asks} asks" else "point=$point not read: ${e.message}"
            }
            emitNote("heap3", line)
        }
    }

    /** The read-back's answer of session [epoch]: its first one is the `atlas` point. */
    private fun heapAtlas(epoch: Long, t: DamageMsg.Telemetry) {
        if (epoch == sessionEpoch.get() && heapReadsOn() && heapAtlasSaid.compareAndSet(false, true)) heapRecord("atlas", t)
    }

    /** A flush of session [epoch] acknowledged: the session's first is the `first-frame` point. */
    private fun heapFirstFrame(epoch: Long) {
        if (epoch == sessionEpoch.get() && heapReadsOn() && heapFirstFrameSaid.compareAndSet(false, true)) heapPoint(epoch, "first-frame")
    }


    /** The lane completes exactly one of [writtenBoth] / [firstFailed] for an attempt, and a reply
     *  can only follow an attempt's writes — so waiting here is what ORDERS the answer against the
     *  write. Reading `writtenBoth.isCompleted` straight after the reply raced the lane and read
     *  "no attempt reached both arms" while the lane was two statements from saying it did
     *  (2026-09-15, the third review: it faulted every arming on the instant transports). */
    private suspend fun settleWrite(writtenBoth: CompletableDeferred<Unit>, firstFailed: CompletableDeferred<String>) {
        if (writtenBoth.isCompleted || firstFailed.isCompleted) return
        try {
            kotlinx.coroutines.selects.select<Unit> {
                writtenBoth.onAwait { }
                firstFailed.onAwait { }
            }
        } catch (e: Exception) { /* either way the two checks below decide */ }
    }

    /** A FLAGS_SET of [set] to both arms, answered by RIGHT; the answer's register says whether
     *  the build took it. Null when the session ended first. Every FLAGS_SET reply carries
     *  request id 0, so the waiter is removed only while it is still ours: a previous
     *  session's wait, failed by the sweep and ending late, must not drop the new session's. */
    private suspend fun flagsSet(epoch: Long, set: Int): DamageMsg.Telemetry? {
        // the reply echoes request id 0 (FIRMWARE.md §3): await the next record on id 0 that
        // answers THIS set (flagsReplyAnswers)
        val waiter = CompletableDeferred<DamageMsg.Telemetry>()
        // `written` LATCHES ON SUCCESS: one attempt that reached every arm is what "both lenses
        // took it" means. Reading `failed` instead latched on the first attempt that threw, so a
        // transient failure condemned a set a later attempt armed and left the glasses with DRAW2
        // on while the session drew v1 shapes (2026-09-15, the third review).
        val writtenBoth = CompletableDeferred<Unit>()
        val firstFailed = CompletableDeferred<String>()
        val rightFailed = CompletableDeferred<String>()       // P5 item 9: RIGHT's write failing on any attempt
        flagsSetPending = set
        telemetryWaiters[0] = waiter
        val reask = scope.launch {
            var first = true
            while (true) {
                if (epoch != sessionEpoch.get()) { waiter.completeExceptionally(LintError("session ended")); break }
                // build C1's ruling B-M1: an arming records itself — its time and, on a C1 build, the ladder stage it
                // leaves the glasses at (B-N4: what this build arms, not the stage asked for) — before its first byte
                // goes out. C1-R6 B6-3 (focus B, NOTE 2): only when it really sends, so below the epoch check — a call
                // whose session already ended stamps nothing, and cannot hide a LEFT end that came before it
                if (first) {
                    lastArmedAtMs = nowMs()
                    ladderArmedStage = if (isC1(damageCaps)) ladderStageOf(set) else 0
                    // build C2 (§6.8): the session in which stage 4 is armed is recorded on the phone's storage before its
                    // FLAGS_SET's first byte, so a restart it causes is held back whatever happens to this process
                    if (ladderArmedStage >= BIND_STAGE) bindArmed(lastArmedAtMs!!)
                }
                controlQueue.trySend(CtlWork.BothArms(epoch, SettingsMsg.SID, "damage flags 0x${set.toString(16)}",
                    failed = if (first) firstFailed else null, written = writtenBoth, rightFailed = rightFailed) { DamageMsg.control(DamageMsg.OP_FLAGS_SET, set) })
                first = false
                delay(CAPABILITY_REASK_MS)
                if (waiter.isCompleted) break
                Log.i(name, "flags 0x${set.toString(16)} unanswered after ${CAPABILITY_REASK_MS} ms — asking again")
            }
        }
        // the record, or the first attempt's write failing to leave at all — the shape the prelude
        // and the capability query use. `flagsSetPending` is deliberately NOT cleared afterwards: a
        // late coroutine from a previous session clearing it would leave the new session's own reply
        // unrecognised, and the predicate already requires the record's flags to BE the set armed
        val reply = try {
            kotlinx.coroutines.selects.select<DamageMsg.Telemetry?> {
                waiter.onAwait { it }
                firstFailed.onAwait { null }
                rightFailed.onAwait { null }
            }
        } catch (e: Exception) { null } finally { reask.cancel(); telemetryWaiters.remove(0, waiter) }
        // only RIGHT answers, so RIGHT's reply says nothing about the other lens: unless some
        // attempt reached BOTH arms, the left lens has not armed the set and cannot report it
        // (2026-09-15, second review)
        if (reply != null) settleWrite(writtenBoth, firstFailed)
        if (reply != null && writtenBoth.isCompleted) {
            // build C2 (§6.7 P1): the arming uptime — field 2 of the reply to the FLAGS_SET that armed BIND; a report fired
            // before it is stale (P8)
            if (set and DamageMsg.FLAG_BIND != 0 && (reply.flags ?: 0L).toInt() and DamageMsg.FLAG_BIND != 0)
                updateState { it.copy(bindArmUptime = reply.uptimeTicks ?: 0L) }
            return reply
        }
        // a session that ended is not a fault: the sweep fails the waiter AND the queued write's own
        // deferred, so both look like a refusal from here
        if (epoch != sessionEpoch.get() || !running) return null
        if (reply == null && !firstFailed.isCompleted && !rightFailed.isCompleted) return null   // the session ended: the sweep says so
        // P5 item 9 (finding 3, correction 2): an attempt that reached both arms is not "did not reach an arm" — say what
        // happened: placed on both, not answered, and a re-ask that could not be written to RIGHT ended the wait
        if (writtenBoth.isCompleted) {
            val why = if (rightFailed.isCompleted) rightFailed.getCompleted() else "no answer"
            emitFault("flags", "flags 0x${set.toString(16)} were placed on both arms and not answered; a re-ask could not be written ($why) — " +
                "the set is not taken as armed")
            return null
        }
        val why = when {
            firstFailed.isCompleted -> firstFailed.getCompleted()
            rightFailed.isCompleted -> rightFailed.getCompleted()
            else -> "no attempt reached both arms"
        }
        emitFault("flags", "flags 0x${set.toString(16)} did not reach an arm ($why) — the lenses would differ, so the set is not taken as armed")
        return null
    }

    /** Test only (C1-R6 B6-3's pin): [flagsSet] of [set] under an epoch that is no longer the session's — the arming
     *  loop's race with a link end, between its epoch check and the call. Nothing is sent; the answer is null. */
    internal suspend fun flagsSetUnderAStaleEpochForTest(set: Int): DamageMsg.Telemetry? = flagsSet(sessionEpoch.get() - 1, set)

    /** The set a FLAGS_SET is arming; its reply is the id-0 record whose flags are that set, or one
     *  carrying a status a FLAGS_SET itself records. Anything else on id 0 is a stale duplicate. */
    @Volatile private var flagsSetPending: Int? = null
    private fun flagsReplyAnswers(t: DamageMsg.Telemetry): Boolean =
        flagsReplyAnswers(t.lastStatus ?: 0L, t.flags, flagsSetPending)

    /** The glasses' uptime as a telemetry record reports it, against what the last reading plus
     *  the phone time since predicts: a shortfall past [RESET_SLACK_MS] is a reset, noted once
     *  and remembered (phone clock) for the carry decision and the hold-back rule. Comparing the
     *  two readings alone (2026-09-14, corrected the same day) misses a reset once the glasses
     *  have been up longer than they were at the previous read — the case right after a flash.
     *  (The tick wraps at 2^32, 49.7 days: since package G a reading one wrap on from the prediction is
     *  said as the wrap, not a reset; the phone time is the wall clock: a forward jump past the slack
     *  between two reads reads as a reset.)
     *  Since 0.64 it runs for every RIGHT record, the poll's once a minute too, and more readings cannot
     *  make a false reset (R2, RG-8): a reading falls short of the prediction only by the two clocks'
     *  drift and by how much later its reply arrived than the last one's, and a reply cannot arrive later
     *  than the link's supervision timeout (5,000 ms in every parameter set the phone has reported,
     *  `HANDOFF.md` §47 — a longer silence ends the link) — inside the 10 s of [RESET_SLACK_MS]. The tick's
     *  rate is not the reason: `Telemetry.uptimeMs` already converts ticks to milliseconds. */
    private fun noteUptime(uptime: Long) {
        val now = nowMs()
        val prev = lastUptime
        if (prev != null) {
            val predicted = prev.first + (now - prev.second)
            // Build W, package G (the lead's decision H, row E7; G-design §6): the tick is a u32 (RAM 0x20074a34,
            // `~/damage-cfw` cfw_context.h:257; telemetry field 2 sends it raw, damage_ext.c:366), so its reading
            // comes round to 0 every 2^32 ticks, 49.7 days — at about 2026-12-06 20:58 on the glasses' present boot.
            // A reading that falls where the prediction lands one wrap on is the wrap, not a reset: said, kept in
            // the new frame, and no reset time is set (a false reset turned DRAW2 off for every later session
            // through the hold-back rule, and cost an atlas upload through the carry). A real reboot inside the
            // slack of the wrap would be read as the wrap.
            if (uptime < prev.first && kotlin.math.abs(uptime + TICK_WRAP_MS - predicted) <= RESET_SLACK_MS) {
                emitNote("keeper", "the glasses' tick wrapped (not a reset): uptime ${uptime / 1000} s, was ${prev.first / 1000} s " +
                    "${(now - prev.second) / 1000} s ago — 2^32 ticks, ${TICK_WRAP_MS / 1000} s")
                lastUptime = uptime to now
                return
            }
            if (uptime < prev.first || uptime + RESET_SLACK_MS < predicted) {
                lastResetAtMs = now - uptime                       // the reset's time on the phone's clock
                emitNote("keeper", "the glasses reset: uptime ${uptime / 1000} s, was ${prev.first / 1000} s ${(now - prev.second) / 1000} s ago")
                bindEvidence(now - uptime, "RIGHT's uptime")       // build C2 (§6.8): stage 4's hold-back reads it too
            }
        }
        lastUptime = uptime to now
    }

    /** `FORK.md` §3.2 / `FIRMWARE.md` §1.6 — after a session start on a Damage build: read
     *  RIGHT's uptime; if the glasses reset since the last read and the reset followed the
     *  last arming within [HOLD_BACK_MS], arm nothing, drop the wish and say so (a fault the
     *  wearer sees, a `keeper` note); otherwise arm the wanted bits one at a time, lowest
     *  first, each a FLAGS_SET of the set so far, and journal each answer. A bit this build
     *  refuses as unsupported (status 2) is dropped from the wish with one fault and the bits
     *  above it are still armed; any other refusal stops here and keeps the wish for the next
     *  start. LEFT takes the same writes blind: it cannot answer (`CLAIMS.md`, the senders'
     *  lens rule).
     *
     *  A reset is seen by comparing the uptime read now with what the last reading predicts:
     *  that reading plus the phone time elapsed since it. Comparing the two readings alone
     *  (2026-09-14, corrected the same day) misses a reset once the glasses have been up
     *  longer than they were at the previous read — the case right after a flash, where every
     *  uptime is short and the rule matters most. [RESET_SLACK_MS] covers the two clocks'
     *  drift and the reply's latency; a reset hides inside it only if the glasses reset within
     *  that long of booting. (The tick wraps at 2^32 ticks, 49.7 days: since package G [noteUptime]
     *  says a wrap as a wrap and sets no reset, so it holds nothing back. The phone time is [nowMs],
     *  the wall clock: a forward jump of more than the slack between two reads reads as a reset —
     *  a note, and a hold-back only if an arming preceded it within [HOLD_BACK_MS].) */
    private suspend fun armFeatures(epoch: Long, extra: Int = 0, withhold: Int = 0) {
        var extraLeft = extra
        // P5 item 7: [withhold] keeps bits of the wish this session must not arm (DRAW2 where the start decided against
        // it): the wish itself is not edited, and the "wish changed under us" test below reads the same expression
        var withheld = withhold
        fun wish() = (wantedFlags and withheld.inv()) or extraLeft
        val wanted = wish()
        if (wanted == 0) return
        val armedAt = lastArmedAtMs
        // the reply handler notes the uptime (and a reset) itself; the start's own read already
        // ran on this session, so a reset since the last arming is on record either way
        // P5 item 9 (finding 3, correction 3): an early end of this read dropped the arming with a log line only
        telemetryRead(epoch) ?: run {
            emitNote("keeper", "flags 0x${wanted.toString(16)} not armed: the read before the arming ended early " +
                "(${if (epoch != sessionEpoch.get()) "the session ended" else "a re-ask could not be written"}) — the next start arms them")
            return
        }
        val resetAt = lastResetAtMs
        if (resetAt != null && resetAt != heldBackForResetAt && armedAt != null &&
            resetAt >= armedAt - CAPABILITY_REASK_MS && resetAt - armedAt < HOLD_BACK_MS) {
            // build C1: a reset seen only by this read (after the start's own hold-back was decided) while this arming
            // carries the ladder's bits drops one stage, as [ladderAtStart] does; this session arms nothing (today's
            // shape), and the wish and DRAW2 are kept for the next start
            // build C2 (§6.8): after an arming of stage 4 the restart is stage 4's own hold-back ([bindEvidence] decided it
            // as the read came in): BIND is left out and the rest is armed — one stage, never more
            // build C3 (§7.9 as ruled, decisions W, D-1): after an arming of stage 5 the same rule leaves out BIND and
            // EFFECTS both — a held-back stage 4 or 5 arms stage 3
            // build C4 (§8.7): and PULSE — a reset after 6 or 7 lands at 3 as well
            val topBits = DamageMsg.FLAG_BIND or DamageMsg.FLAG_EFFECTS or DamageMsg.FLAG_PULSE
            if (ladderArmedStage >= BIND_STAGE && extraLeft and topBits != 0) {
                heldBackForResetAt = resetAt
                extraLeft = extraLeft and topBits.inv()
                withheld = withheld or topBits     // build C2-FD (AM.1): and from a hand wish, as the start's withhold does
                emitNote("keeper", "the glasses reset ${(resetAt - armedAt) / 1000} s after stage $ladderArmedStage was armed — this session " +
                    "arms stage $C1_TOP_STAGE (flags 0x${wish().toString(16)}); it is held back as its rule says")
            } else if (extraLeft and C1_FLAGS != 0 && ladderArmedStage > 0) {
                ladderHoldBack(resetAt, leftEndDueAt())
                ladderArmedStage = 0
                return
            } else {
                wantedFlags = 0
                // the session's own DRAW2 is held back too: the start adds it to every session, and without
                // this latch the next start would arm it again whatever reset it may have caused (2026-09-15
                // review) — asking for it by hand (`probe flags=0x…` with bit 2) lifts the latch
                if (extraLeft and DamageMsg.FLAG_DRAW2 != 0) draw2HeldBack = true
                heldBackForResetAt = resetAt                       // decided on: the next reset is its own; the carry keeps its evidence
                val text = "hold-back: the glasses reset ${(resetAt - armedAt) / 1000} s after flags 0x${wanted.toString(16)} were armed — not re-armed (probe flags=… to try again)"
                emitNote("keeper", text)
                emitFault("holdback", text)
                return
            }
        }
        var want = wish()
        var set = 0
        // build C2 (§6.8, spec §6.2): BIND goes last, after ENGINE and the rest, so stage 4's start is stage 3's with its
        // own rung appended; every other bit lowest first, as before
        for (bit in ARM_ORDER) {
            val b = 1 shl bit
            if (want and b == 0) continue
            if (epoch != sessionEpoch.get() || wish() != want) return   // the session ended, or the wish changed under us
            val r = flagsSet(epoch, set or b) ?: return
            val status = r.lastStatus ?: -1L
            val inForce = r.flags ?: 0L
            if (status == DamageMsg.STATUS_UNSUPPORTED.toLong()) {
                // not a fault of the glasses but a wish this build cannot grant: dropped, so the
                // next start does not ask again and the bits above it are not held up by it
                want = want and b.inv()
                wantedFlags = wantedFlags and b.inv()
                extraLeft = extraLeft and b.inv()
                emitFault("flags", "bit $bit is not implemented by this build (status 2) — dropped from the wanted set 0x${wanted.toString(16)}; the rest are still armed")
                // RIGHT answers every control request twice (§59), and a refusal's copy carries the same
                // unchanged flags as a refusal of the next set would: a read with its own id drains it
                // before the next set's waiter can take it for its own answer (2026-09-15 review)
                telemetryRead(epoch) ?: run {
                    emitNote("keeper", "flags above bit $bit not armed: the read after the refusal ended early " +
                        "(${if (epoch != sessionEpoch.get()) "the session ended" else "a re-ask could not be written"}) — the next start arms them")
                    return
                }
                continue
            }
            if (status != 0L || inForce != (set or b).toLong()) {
                emitFault("flags", "bit $bit (set 0x${(set or b).toString(16)}) refused: status $status, flags in force 0x${inForce.toString(16)} — the wish is kept for the next start")
                return
            }
            set = set or b
            updateState { it.copy(flagsInForce = set) }
            emitNote("keeper", "armed bit $bit — flags in force 0x${set.toString(16)} (RIGHT answered; LEFT took the same write)")
        }
    }

    /** A Damage build answered the capability read with [caps], and the session is now up: a
     *  transport with a radio asks for what the build offers (the phone requests LE 2M on a build
     *  carrying the link edits, `FIRMWARE.md` §4). Called off the start's own path, since such a
     *  request waits on the radio's own queue. Default: nothing to ask. */
    protected open fun onDamageBuild(caps: DamageMsg.Caps) {}

    /** `FIRMWARE.md` §4, op 5: ask a contract-2 build for a [kib] KiB cache before the first
     *  write, and take the answer from **op 5's own reply** — its arg is a size, not a request id,
     *  so like FLAGS_SET it answers on id 0 carrying the status it just recorded (0 taken, 3 no
     *  lease, 4 already allocated, 5 outside 64..160 KiB) and field 18 once the cache is up.
     *
     *  It used to send op 5 once and then read a separate TELEMETRY, whose status register is
     *  STICKY — TELEMETRY records none — so a 0 there was as likely to be a previous op's as op
     *  5's, and an op 5 the settings task ate (the §12 class this file re-asks everything else
     *  for) read as success: the session then laid a 160 KiB atlas over a 64 KiB cache and every
     *  record above the line was refused in silence (2026-09-15, the third review). Re-asked on
     *  the pacing tick like every other start message. Returns the size in bytes this session's
     *  cache has or will have; throws when the request could not be placed on both arms. Build C1-Q:
     *  [wants] is the size the session would have asked for; the note says why when [kib] is less. */
    private suspend fun requestCacheSize(epoch: Long, kib: Int, wants: Int = kib): Int {
        val waiter = CompletableDeferred<DamageMsg.Telemetry>()
        val writtenBoth = CompletableDeferred<Unit>()
        val firstFailed = CompletableDeferred<String>()
        val rightFailed = CompletableDeferred<String>()       // P5 item 9: RIGHT's write failing on any attempt
        cacheSizePending = kib
        telemetryWaiters[0] = waiter
        val reask = scope.launch {
            var first = true
            while (true) {
                if (epoch != sessionEpoch.get()) { waiter.completeExceptionally(LintError("session ended")); break }
                controlQueue.trySend(CtlWork.BothArms(epoch, SettingsMsg.SID, "damage cache size $kib",
                    failed = if (first) firstFailed else null, written = writtenBoth, rightFailed = rightFailed) { DamageMsg.control(DamageMsg.OP_CACHE_SIZE, kib) })
                first = false
                delay(CAPABILITY_REASK_MS)
                if (waiter.isCompleted) break
                Log.i(name, "cache size $kib KiB unanswered after ${CAPABILITY_REASK_MS} ms — asking again")
            }
        }
        val t = try {
            kotlinx.coroutines.selects.select<DamageMsg.Telemetry?> {
                waiter.onAwait { it }
                firstFailed.onAwait { null }
                rightFailed.onAwait { null }
            }
        } catch (e: Exception) { null } finally {
            reask.cancel(); telemetryWaiters.remove(0, waiter)
            if (cacheSizePending == kib) cacheSizePending = null      // only ever clear our own
        }
        if (t == null) throw LintError("the cache size was not answered (" +
            (if (firstFailed.isCompleted) firstFailed.getCompleted()
                else if (rightFailed.isCompleted) "a re-ask not written: ${rightFailed.getCompleted()}" else "the session ended") +
            ") — the start fails and the keeper builds the session again")
        // both lenses lay their cache out at this size; an arm that did not take the request would
        // allocate 64 KiB and refuse every record above it, silently (2026-09-15, second review)
        settleWrite(writtenBoth, firstFailed)
        if (!writtenBoth.isCompleted) throw LintError("the cache size did not reach both arms — the start fails and the keeper builds the session again")
        val allocated = t.cacheSize?.toInt()
        val status = t.lastStatus
        val size = when {
            // build C1-Q: the cache is up, and its own size bounds every write — but only RIGHT reports it, and a cache
            // carried from an earlier session may be bigger than this ask while LEFT, fresh, allocates at the ask. The
            // session uses at most what it asked, so both lenses take every write it makes
            allocated != null -> minOf(allocated, kib * 1024)
            status == DamageMsg.STATUS_OK.toLong() -> kib * 1024            // op 5's OWN status, from op 5's own reply
            else -> CfwModes.TEXTURE_CACHE_SIZE                             // refused: the first write allocates the v1 64 KiB
        }
        // a field 18 off the wire is not this shell's arithmetic: an atlas laid out over a size the
        // builder refuses would throw on the shell loop (2026-09-15, the third review)
        // the build's own bound: 160 KiB, or 256 on a build with the riders (`FIRMWARE.md` §5.9)
        val budget = DamageMsg.cacheBudgetKib(damageCaps)
        val reported = allocated ?: size
        if (reported !in CfwModes.TEXTURE_CACHE_SIZE..budget * 1024) {
            emitNote("glass", "cache size: the glasses report $reported B, outside 64..$budget KiB — this session uses the v1 64 KiB")
            return CfwModes.TEXTURE_CACHE_SIZE
        }
        emitNote("glass", "cache size: asked $kib KiB, status $status, ${size / 1024} KiB this session" + when {
            allocated == null -> ""
            allocated > size -> " (allocated already at ${allocated / 1024} KiB on RIGHT, kept until its next release point)"
            else -> " (allocated already)"
        } + (if (kib < wants) "; $wants KiB waits for a start after a lapsed lease (a lens may still hold the last " +
            "session's smaller cache)" else ""))
        return size
    }

    /** The KiB an op 5 is asking for while its reply is awaited, or null. Op 5 and FLAGS_SET both
     *  answer on request id 0 and never overlap (the start asks for the size, then arms), so this
     *  says which of the two an id-0 record belongs to. */
    @Volatile private var cacheSizePending: Int? = null
    /** The statuses op 5 itself records (`FIRMWARE.md` §4). 4 and 5 are its alone; 0 and 3 it
     *  shares with FLAGS_SET, which is not outstanding while this is. */
    private fun cacheSizeReplyAnswers(t: DamageMsg.Telemetry): Boolean = (t.lastStatus ?: -1L).toInt() in
        listOf(DamageMsg.STATUS_OK, DamageMsg.STATUS_NO_LEASE, DamageMsg.STATUS_ALLOCATED, DamageMsg.STATUS_BUDGET)

    private fun loggerSwitch(epoch: Long, on: Boolean) =
        CtlWork.BothArms(epoch, LoggerMsg.SID, "logger switch (${if (on) "on" else "off"})") { id -> LoggerMsg.switchSet(id, on) }

    /** FIRMWARE.md §0: the last DamageCaps a READ response carried (null = none). */
    @Volatile private var damageCaps: DamageMsg.Caps? = null
    private val telemetryIds = java.util.concurrent.atomic.AtomicInteger(0)
    /** Telemetry answers awaited by request id (RIGHT answers; the sweep fails them). */
    private val telemetryWaiters = java.util.concurrent.ConcurrentHashMap<Int, CompletableDeferred<DamageMsg.Telemetry>>()
    /** `FORK.md` §3.2, the arm / hold-back protocol: the flag set the phone wants armed on a
     *  Damage build, re-armed after every session start (a `flags=` probe sets it; Phase 6
     *  gives it a Settings row); the glasses' uptime as last read, with the phone's clock
     *  then; when the last arming was sent. A reset that follows an arming within
     *  [HOLD_BACK_MS] disarms the set — the keeper never repeats a faulty feature on every
     *  reconnect — and says so as a fault. */
    @Volatile private var wantedFlags = 0
    @Volatile private var lastUptime: Pair<Long, Long>? = null      // (uptimeMs, phone clock ms)
    @Volatile private var lastArmedAtMs: Long? = null
    /** The last reset seen through the uptime rule ([noteUptime]), on the phone's clock. */
    @Volatile private var lastResetAtMs: Long? = null
    /** The reset a hold-back already decided on, so it holds back once (the carry still reads it). */
    @Volatile private var heldBackForResetAt: Long? = null
    /** A hold-back caught DRAW2 in the arming: no start arms it again until a hand-set flag set asks. */
    @Volatile private var draw2HeldBack = false
    /** Build C1-P: what the read of [c1StageFile] at creation has to say — a stage restored, or a file that could not be
     *  used — said once, at the first start, where the shell hears notes. Declared before [c1Stage], whose initializer
     *  writes it. */
    @Volatile private var c1StageSay: String? = null
    /** Build C1-P R1 §1: [c1StageSay] is the step-down after an uncaught error, so the first start also raises it as a
     *  `holdback` fault, as a hold-back's own is raised. */
    @Volatile private var c1StageSayIsHoldBack = false
    /** Build C2-FA (decisions AG.4): a stage above 0 restored by the read at creation, said at the first start once the
     *  build's DamageCaps are read, in the words of what it arms on that build (a stored 4 on a build without local input
     *  arms stage 3). Declared before [record], whose initializer writes it. */
    @Volatile private var c1StageRestored: Int? = null
    /** Build C1 (C1-decisions A.17, spec §6.1): the arming ladder's stage — 0 nothing (the default), 1 ZWRITE, 2 and
     *  the 256 KiB cache, 3 and ENGINE, and build C2's 4 and BIND (`FIRMWARE.md` §6.8). Set only by the probe `c1=N`,
     *  lowered only by C1's hold-back (stages 1–3; stage 4's own hold-back holds it back without lowering it); kept where
     *  the wish is kept (this transport, across sessions) and, since build C1-P, in [c1StageFile]: read once here, so a
     *  restart of the process (an APK install) arms what was armed; written with every change ([setC1Stage]). Build C2
     *  grows the file into [LadderRecord]: the stage, `Taps`, the last stage-4 arming, the case-in, the hold-back. */
    /** Build C2: a note about the record that the read at creation has to say once, at the first start (unused lines).
     *  Declared before [record], whose initializer writes it. */
    @Volatile private var recordSay: List<String> = emptyList()
    /** The zone [localDay] and [hhmm] read: the device's. A test sets it. Declared before [record], whose initializer
     *  reads it. */
    @Volatile var localZone: java.time.ZoneId = java.time.ZoneId.systemDefault()
    @Volatile private var record = readRecord()
    private val c1Stage: Int get() = record.stage

    /** R-b H2: the ladder as the health view reads it (any thread, volatile reads): the stored stage, the stage the
     *  latest arming left ([ladderArmedStage]), and a stage-4/5 hold-back's reason while one is in force. */
    data class Ladder(val stored: Int, val armed: Int, val heldBack: String?)
    val ladder: Ladder get() = record.let { r -> Ladder(r.stage, ladderArmedStage, r.holdBackAt?.let { r.holdBackWhy }) }
    private val recordLock = Any()

    /** Build C1-P: the record [c1StageFile] holds. No store, or no file yet: the default (stage 0), nothing said. A file
     *  that cannot be read, or whose stage is anything but 0..[LADDER_TOP_STAGE]: the default, the safe end, and said. */
    private fun readRecord(): LadderRecord {
        val f = c1StageFile ?: return LadderRecord()
        val text = try { java.nio.file.Files.readString(f) } catch (e: java.nio.file.NoSuchFileException) { return LadderRecord() } catch (e: Exception) {
            c1StageSay = "C1 ladder: the stored stage could not be read (${e.javaClass.simpleName}: ${e.message}) — stage 0"
            Log.w(name, c1StageSay!!)
            return LadderRecord()
        }
        val read = LadderRecord.decode(text, LADDER_TOP_STAGE)
        read.stageText?.let { bad ->
            c1StageSay = "C1 ladder: the stored stage '$bad' is not 0..$LADDER_TOP_STAGE — stage 0"
            Log.w(name, c1StageSay!!)
            return LadderRecord()
        }
        var r = read.record
        // build C2-FD (decisions AM.4): each unusable line under its own subject — the last session's cache size, or the
        // ladder's and local input's other fields
        val (sizeLines, otherLines) = read.problems.partition { it.startsWith("sessionKib=") }
        recordSay = listOfNotNull(
            otherLines.takeIf { it.isNotEmpty() }?.let { l -> "local input: the stored record's line(s) ${l.joinToString(" · ") { "'$it'" }} could not be used — left at their defaults" },
            sizeLines.takeIf { it.isNotEmpty() }?.let { l -> "cache size: the stored record's line(s) ${l.joinToString(" · ") { "'$it'" }} could not be used — " +
                "the last session's size reads as ${DamageMsg.CACHE_BUDGET_KIB} KiB" })
        for (t in recordSay) Log.w(name, t)
        val n = r.stage
        if (n > 0 && c1StageStepDown) {
            // R1 §1: to 0, not n − 1 (any rung's phone-side code may be the cause, and the way back takes one restart).
            // Nothing else can reach this transport while it is made, so the write takes no lock; it is setRecord's write.
            // Build C2: the rest of the record is kept (Taps, the arming's time, the hold-back)
            r = r.copy(stage = 0)
            val kept = try { wm.damage.core.shell.Persistence.writeAtomic(f, r.encode(), sync = true); "" } catch (e: Exception) {
                "; stage 0 could not be stored (${e.javaClass.simpleName}: ${e.message}) — it applies to this run, and a " +
                    "restart of the process starts at stage $n again"
            }
            c1StageSay = "C1 ladder: an uncaught error ended the last run with stage $n stored — stage 0 from here " +
                "(probe c1=$n to try again)$kept"
            c1StageSayIsHoldBack = true
            Log.w(name, c1StageSay!!)
            return r
        }
        if (n > 0) c1StageRestored = n
        return r
    }

    /** Build C1-P: [c1Stage] and its file move together under one lock, so the file ends equal to the memory whichever
     *  of the probe's thread and the start's coroutine comes last; [update] gets the stage as it is under the lock (the
     *  hold-back's lowering and its write are one step). */
    private fun setC1Stage(update: (Int) -> Int): Int = setRecord("C1 ladder: stage") { it.copy(stage = update(it.stage)) }.stage

    /** Build C2 (§6.8: "written before the arming it records"): the record and its file move together under one lock,
     *  [update] getting the record as it is under it. A plain small synchronous write: on the probe's own thread, inside
     *  a start before its first byte of the arming it records, or where evidence arrives (a lens restart, a case-in:
     *  once each per arming). A write that fails is a fault and a `keeper` note, and the record still applies for this
     *  run. [what] names it in that note. */
    private fun setRecord(what: String, update: (LadderRecord) -> LadderRecord): LadderRecord = synchronized(recordLock) {
        val to = update(record)
        record = to
        val f = c1StageFile ?: return to
        try { wm.damage.core.shell.Persistence.writeAtomic(f, to.encode(), sync = true) } catch (e: Exception) {
            val text = (if (what == "C1 ladder: stage") "C1 ladder: stage ${to.stage}" else what) +
                " could not be stored (${e.javaClass.simpleName}: ${e.message}) — it applies to this run; a restart of the " +
                "process starts at what was stored before"
            emitNote("keeper", text)
            emitFault("c1stage", text)
        }
        to
    }

    /** Build C2-FA (decisions AD.1, AH.1): the last session's cache size in the record — [kib], written and synced as the
     *  stage is, only when it differs from what the record holds (so a start whose size is the stored one writes
     *  nothing). By the start alone, around its op 5; [what] names the write in a failure's note. */
    private fun storeSessionKib(kib: Int, what: String) = synchronized(recordLock) {
        if (record.sessionKib != kib) setRecord("the last session's cache size ($kib KiB, $what)") { it.copy(sessionKib = kib) }
    }

    /** Test only (spec §6.2's hold-back pin): the record moved as its evidence would move it, nothing sent. */
    internal fun ladderRecordForTest(update: (LadderRecord) -> LadderRecord): LadderRecord = setRecord("test", update)

    /** [ms] on the phone's clock as HH:MM in [localZone]. */
    private fun hhmm(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(localZone).toLocalTime().let { "%02d:%02d".format(it.hour, it.minute) }

    /** Build C2 (§6.8): the calendar day a time falls in, the day starting at 04:00 local. */
    private fun localDay(ms: Long): java.time.LocalDate =
        java.time.Instant.ofEpochMilli(ms).atZone(localZone).minusHours(DAY_STARTS_AT_HOUR.toLong()).toLocalDate()
    /** The ladder stage the latest arming left the glasses at (0: nothing of the ladder) — what a hold-back blames.
     *  Build C1's rulings B-M1 and B-N4: written with [lastArmedAtMs] by every send that arms — op 5's 256 KiB rung at
     *  a start, each FLAGS_SET ([flagsSet], the hand probe) — before its first byte, as the stage of what it carries. */
    @Volatile private var ladderArmedStage = 0
    /** This session asked for the 256 KiB rung and has it (cleared at each start's op 5). */
    @Volatile private var ladderSizeInForce = false
    /** Build C1-Q: the KiB the last answered op 5 gave the session; null read as 160. Written and read by the start alone;
     *  the next ask is at most this unless both lenses are known to hold no cache. Build C2-FA (decisions AD.1): it starts
     *  at the stored record's [LadderRecord.sessionKib] — the last process's last answered op 5 — so a new process (an APK
     *  install, a target rebuild) asks no more than the last one would have (the stored value is the last session's size,
     *  or a lower bound of every lens's cache, decisions AH.1); a record without the line (an older one) or with an
     *  unusable line is null. Every write goes to the record too ([storeSessionKib]). */
    @Volatile private var lastSessionKib: Int? = record.sessionKib
    /** Build C1's ruling B-S1 (`C1-R5-decisions.md`): LEFT's last link end of the kind a lens restart looks like from
     *  here ([REBOOT_LIKE_ENDS]), on the phone's clock, and its reason. RIGHT's restarts show in its uptime; LEFT's
     *  show only this way. Read by the ladder's hold-back alone ([leftEndDueAt]); today's hold-back (DRAW2) does not. */
    @Volatile private var leftEndAtMs: Long? = null
    @Volatile private var leftEndReason = ""
    /** The LEFT link end a ladder hold-back already decided on, so it drops one stage once. */
    @Volatile private var heldBackForLeftEndAt: Long? = null

    /** The ladder stage a flag set [set] leaves the glasses at, with this session's size (B-N4: what this build arms —
     *  a rung counts only when its own change goes out): ENGINE is stage 3's, the 256 KiB size stage 2's, ZWRITE
     *  stage 1's. A build without the engine (0x17f) at stage 3 thus records 2, and its hold-back drops the size. */
    private fun ladderStageOf(set: Int): Int = when {
        // build C4 (§8.7): PULSE is stage 7's, on a session whose start armed stage 6's text rows
        set and DamageMsg.FLAG_PULSE != 0 && hasPulse(damageCaps) && _state.value.rowsStage -> PULSE_STAGE
        // build C4 (§8.7): stage 6 arms stage 5's flags (0x7c) and adds only the phone's text rows — it is 6 when this
        // session's start armed it ([LinkState.rowsStage]: the stored stage 6 on a bit-12 build), else 5
        set and DamageMsg.FLAG_EFFECTS != 0 && hasEffects(damageCaps) -> if (_state.value.rowsStage) ROWS_STAGE else EFFECTS_STAGE   // build C3: EFFECTS is stage 5's
        set and DamageMsg.FLAG_BIND != 0 && hasBind(damageCaps) -> BIND_STAGE      // build C2: BIND is stage 4's
        set and DamageMsg.FLAG_ENGINE != 0 -> C1_TOP_STAGE
        ladderSizeInForce -> LADDER_SIZE_STAGE
        set and DamageMsg.FLAG_ZWRITE != 0 -> 1
        else -> 0
    }

    /** A build that reports a C1 bit (`FIRMWARE.md` §5.1: features bit 7 the engine, bit 8 the riders; contract 2). */
    private fun isC1(caps: DamageMsg.Caps?): Boolean =
        caps != null && caps.contract >= DamageMsg.CONTRACT && (caps.has(DamageMsg.FEATURE_ENGINE) || caps.has(DamageMsg.FEATURE_RIDERS))

    /** The flag bits the ladder adds at [stage] (spec §6.1): ZWRITE from stage 1 on a bit-8 build, ENGINE at stage 3 on
     *  a bit-7 build, and build C2's BIND at stage 4 on a bit-10 build (`FIRMWARE.md` §6.8); nothing elsewhere. [stage]
     *  is the stage this start arms — a held-back stage 4 is 3 ([bindStageAtStart]). */
    private fun ladderFlags(stage: Int, caps: DamageMsg.Caps?): Int {
        if (!isC1(caps)) return 0
        return (if (stage >= 1 && caps!!.has(DamageMsg.FEATURE_RIDERS)) DamageMsg.FLAG_ZWRITE else 0) or
            (if (stage >= 3 && caps!!.has(DamageMsg.FEATURE_ENGINE)) DamageMsg.FLAG_ENGINE else 0) or
            (if (stage >= BIND_STAGE && hasBind(caps) && caps!!.has(DamageMsg.FEATURE_ENGINE)) DamageMsg.FLAG_BIND else 0) or
            // build C3 (§7.9): stage 5 is EFFECTS with stage 4's flags (0x7c), on a bit-11 build only
            // build C4 (§8.7): stage 6 adds no flag (ROWS is gated by EFFECTS on the glasses)
            (if (stage >= EFFECTS_STAGE && hasEffects(caps) && hasBind(caps) && caps!!.has(DamageMsg.FEATURE_ENGINE)) DamageMsg.FLAG_EFFECTS else 0) or
            // build C4 (§8.7): stage 7 is PULSE with stage 5's flags (0xfc), on a build that arms stage 6 and reports bit 13
            (if (stage >= PULSE_STAGE && buildTop(caps) >= PULSE_STAGE && caps!!.has(DamageMsg.FEATURE_ENGINE)) DamageMsg.FLAG_PULSE else 0)
    }

    /** The flag bits the ladder owns on a build with [caps]: ZWRITE and ENGINE on a C1 build, and BIND on a bit-10 build.
     *  A hand-set wish never carries them past the stage (the probe's rule, §6.8). */
    private fun ladderBits(caps: DamageMsg.Caps?): Int = if (!isC1(caps)) 0 else C1_FLAGS or (if (hasBind(caps)) DamageMsg.FLAG_BIND else 0) or
        (if (hasEffects(caps)) DamageMsg.FLAG_EFFECTS else 0) or (if (hasPulse(caps)) DamageMsg.FLAG_PULSE else 0)

    /** Build C3: a build that reports effects (`FIRMWARE.md` §7.9: features bit 11, contract 2). */
    private fun hasEffects(caps: DamageMsg.Caps?): Boolean = caps != null && caps.contract >= DamageMsg.CONTRACT && caps.has(DamageMsg.FEATURE_EFFECTS)

    /** Build C4: a build that reports text rows (`FIRMWARE.md` §8.7: features bit 12, contract 2). */
    private fun hasRows(caps: DamageMsg.Caps?): Boolean = caps != null && caps.contract >= DamageMsg.CONTRACT && caps.has(DamageMsg.FEATURE_ROWS)

    /** Build C4: a build that reports Global Pulse (`FIRMWARE.md` §8.7: features bit 13, contract 2). */
    private fun hasPulse(caps: DamageMsg.Caps?): Boolean = caps != null && caps.contract >= DamageMsg.CONTRACT && caps.has(DamageMsg.FEATURE_PULSE)

    /** Build C3: the highest stage this build arms — 5 with bit 11, 4 with bit 10, else 3 (§6.8, §7.9); build C4 (§8.7): 6
     *  with bit 12 as well (a stored 6 on a build without it arms 5), 7 with bit 13 as well (a stored 7 without it: 6,
     *  without bit 12 either: 5). */
    private fun buildTop(caps: DamageMsg.Caps?): Int = if (hasEffects(caps) && hasBind(caps))
            (if (!hasRows(caps)) EFFECTS_STAGE else if (hasPulse(caps)) PULSE_STAGE else ROWS_STAGE)
        else if (hasBind(caps)) BIND_STAGE else C1_TOP_STAGE

    /** Build C2: a build that reports local input (`FIRMWARE.md` §6.8: features bit 10, contract 2). */
    private fun hasBind(caps: DamageMsg.Caps?): Boolean = caps != null && caps.contract >= DamageMsg.CONTRACT && caps.has(DamageMsg.FEATURE_BIND)

    /** The stage a start would arm now: stage 4 or 5 held back is 3 (§6.8; §7.9 as ruled in decisions W, D-1). For the
     *  probe's rule and the state's words. */
    private fun effectiveStage(): Int = record.let { r -> if (r.stage >= BIND_STAGE && r.holdBackAt != null) C1_TOP_STAGE else r.stage }

    /** What a hold-back of the stored stage [stage] keeps off on a build with [caps], in words (§7.9: the row and the
     *  keeper's note say it): local input at stage 4, effects and local input where the build arms 5, and text rows too
     *  where it arms 6, and Pulse where it arms 7 (§8.7: a reset after stage 6 or 7 lands at stage 3, as stages 4 and 5
     *  do). */
    private fun heldBackWhat(stage: Int, caps: DamageMsg.Caps?): String = when {
        minOf(stage, buildTop(caps)) >= PULSE_STAGE -> "Pulse, text rows, effects and local input"
        minOf(stage, buildTop(caps)) >= ROWS_STAGE -> "text rows, effects and local input"
        minOf(stage, buildTop(caps)) >= EFFECTS_STAGE -> "effects and local input"
        else -> "local input"
    }

    /** The cache size a start asks for at [stage]: 256 KiB from stage 2 on a bit-8 build, else §4's 160. */
    private fun ladderKib(stage: Int, caps: DamageMsg.Caps?): Int =
        if (stage >= 2 && isC1(caps) && caps!!.has(DamageMsg.FEATURE_RIDERS)) DamageMsg.CACHE_BUDGET_RIDERS_KIB else DamageMsg.CACHE_BUDGET_KIB

    /** What [stage] arms, in words; with [caps] known, what it arms on that build (build C2-FA, decisions AG.4). */
    private fun ladderSays(stage: Int, caps: DamageMsg.Caps? = null): String {
        val words = when (stage) {
            0 -> "nothing of C1"
            1 -> "ZWRITE"
            2 -> "ZWRITE and the 256 KiB cache"
            3 -> "ZWRITE, the 256 KiB cache and ENGINE"
            4 -> "ZWRITE, the 256 KiB cache, ENGINE and BIND"
            5 -> "ZWRITE, the 256 KiB cache, ENGINE, BIND and EFFECTS"
            6 -> "ZWRITE, the 256 KiB cache, ENGINE, BIND, EFFECTS and text rows"
            else -> "ZWRITE, the 256 KiB cache, ENGINE, BIND, EFFECTS, text rows and PULSE"
        }
        return when {
            caps == null || stage == 0 -> words
            !isC1(caps) -> "$words — this build reports no C1 bit, so it arms nothing"
            stage >= BIND_STAGE && !hasBind(caps) -> "${ladderSays(C1_TOP_STAGE)}: stage 3, as this build reports no local input (bit 10)"
            stage >= EFFECTS_STAGE && !hasEffects(caps) -> "${ladderSays(BIND_STAGE)}: this build can arm 4 (no effects, bit 11)"
            // build C4 (§8.7): a stored 6 on a build without bit 12 arms 5
            stage >= ROWS_STAGE && !hasRows(caps) -> "${ladderSays(EFFECTS_STAGE)}: this build can arm 5 (no text rows, bit 12)"
            // and a stored 7 on a build without bit 13 arms 6
            stage >= PULSE_STAGE && !hasPulse(caps) -> "${ladderSays(ROWS_STAGE)}: this build can arm 6 (no Pulse, bit 13)"
            else -> words
        }
    }

    /** RIGHT's reset (its time on the phone's clock) when it followed the last arming within [HOLD_BACK_MS] and no
     *  hold-back has decided on it yet, else null — the rule [armFeatures] has applied since `FORK.md` §3.2, read here
     *  too. C1-R6 B6-2: [lastResetAtMs] is read once and the answer is that value, so the decision and its note agree. */
    private fun resetDueAt(): Long? {
        val resetAt = lastResetAtMs ?: return null
        val armedAt = lastArmedAtMs ?: return null
        return resetAt.takeIf { it != heldBackForResetAt && it >= armedAt - CAPABILITY_REASK_MS && it - armedAt < HOLD_BACK_MS }
    }

    /** Build C1's ruling B-S1: while a rung of the ladder is armed, LEFT's link ending as a restart would
     *  ([leftEndAtMs]) within [HOLD_BACK_MS] after the last arming counts as a reset of that lens, once — RIGHT's
     *  uptime cannot show a restart of LEFT alone. A plain radio drop of LEFT inside that window reads the same and
     *  costs one stage as well ([ladderHoldBack] says so; `c1=N` undoes it). Nothing of the ladder armed: no effect.
     *  C1-R6 B6-2 (focus B, NOTE 1): the radio's thread writes [leftEndAtMs], so it is read once, here, and the end
     *  that is due (or null) is what the start decides on and [ladderHoldBack] says. */
    private fun leftEndDueAt(): Long? {
        if (ladderArmedStage == 0) return null
        val endAt = leftEndAtMs ?: return null
        val armedAt = lastArmedAtMs ?: return null
        return endAt.takeIf { it != heldBackForLeftEndAt && it >= armedAt && it - armedAt < HOLD_BACK_MS }
    }

    /** One stage down after a reset the ladder is blamed for: the bit armed last (ENGINE, then the 256 KiB size, then
     *  ZWRITE) goes, the rest stays — with the hold-back's fault and `keeper` note. [resetAt]: RIGHT's uptime showed
     *  the reset then; null: it is LEFT's link end [leftEnd] (B-S1), and the note says that is what was read. One start
     *  drops one stage: a LEFT end due at the same time is decided with RIGHT's reset. The caller passes what it read
     *  once ([resetDueAt], [leftEndDueAt]); nothing here reads those two fields again (C1-R6 B6-2). */
    private fun ladderHoldBack(resetAt: Long?, leftEnd: Long?): Int {
        val armedAt = lastArmedAtMs!!
        if (leftEnd != null) heldBackForLeftEndAt = leftEnd
        val was = ladderArmedStage
        val to = setC1Stage { minOf(it, was - 1) }
        val why = if (resetAt != null) {
            heldBackForResetAt = resetAt
            "the glasses reset ${(resetAt - armedAt) / 1000} s after the C1 ladder armed stage $was"
        } else {
            val end = checkNotNull(leftEnd) { "a ladder hold-back with neither RIGHT's reset nor LEFT's end" }
            "LEFT's link ended as a restart of that lens would ($leftEndReason) ${(end - armedAt) / 1000} s after the " +
                "C1 ladder armed stage $was — LEFT cannot report its uptime, so the end is taken as its restart (a plain " +
                "radio drop of LEFT reads the same)"
        }
        val text = "hold-back: $why — stage $to from here (${ladderSays(to)}); DRAW2 and the rest are armed as before " +
            "(probe c1=$was to try again)"
        emitNote("keeper", text)
        emitFault("holdback", text)
        return to
    }

    /** Build C1 (spec §6.1): the stage this start arms, decided ONCE and before the cache size is asked (stage 2 is a
     *  size). A hold-back due on an arming that carried the ladder drops one stage and arms the rest. A hold-back due on
     *  an arming that carried none of it is [armFeatures]' as before, and the ladder adds nothing to this start. Build
     *  C1's ruling B-S1: LEFT's restart-like link end after an arming that carried the ladder drops one stage too. */
    private fun ladderAtStart(caps: DamageMsg.Caps): Int {
        val stage = c1Stage
        if (stage == 0 || !isC1(caps)) return 0
        // C1-R6 B6-2: each of the two ends is read once; the hold-back is given what was read
        val resetAt = resetDueAt()
        val leftEnd = leftEndDueAt()
        // build C2 (§6.8): after an arming of stage 4, C1's window is not that stage's rule — a fault in the hook comes at a
        // gesture, any time — so the restart is stage 4's own hold-back, decided when its evidence came ([bindEvidence]),
        // and costs one stage, never more; the end is spent here so that no later arming is blamed for it
        if (ladderArmedStage >= BIND_STAGE && (resetAt != null || leftEnd != null)) {
            resetAt?.let { heldBackForResetAt = it }
            leftEnd?.let { heldBackForLeftEndAt = it }
            return bindStageAtStart(stage, caps)
        }
        return bindStageAtStart(when {
            resetAt == null && leftEnd == null -> stage
            ladderArmedStage == 0 -> 0
            else -> ladderHoldBack(resetAt, leftEnd)
        }, caps)
    }

    // ---- build C2 (`FIRMWARE.md` §6.8): stage 4's hold-back, its evidence and its lifts ---------------------------------

    /** Whether this process has said the hold-back now in force (its set time), so a start says it once. */
    @Volatile private var bindHoldBackSaidFor: Long? = null

    /** Stage 4 or 5 at a start: lifted first — by a case-in received after the hold-back was set (the evening case-in),
     *  or at the first start on a later calendar day (04:00 local) — then, while one is in force, held back to stage 3,
     *  said once as a `keeper` note and a `holdback` fault naming the stage the session arms and what is held back. Any
     *  other stage, or a build without bit 10, passes as it is. */
    private fun bindStageAtStart(stage: Int, caps: DamageMsg.Caps): Int {
        if (stage < BIND_STAGE || !hasBind(caps)) return stage
        val r = record
        val at = r.holdBackAt ?: return stage
        val now = nowMs()
        val lift = when {
            r.caseInAt != null && r.caseInAt > at -> "a case-in at ${hhmm(r.caseInAt)} came after it"
            localDay(now) > localDay(at) -> "this is the first start on a later day"
            else -> null
        }
        if (lift != null) {
            setRecord("local input: the hold-back's lift") { it.copy(holdBackAt = null, holdBackWhy = "") }
            emitNote("keeper", "local input re-armed: the hold-back set at ${hhmm(at)} (${r.holdBackWhy}) is lifted — $lift")
            return stage
        }
        val top = minOf(stage, buildTop(caps))
        if (bindHoldBackSaidFor != at) {
            bindHoldBackSaidFor = at
            val text = "${heldBackWhat(stage, caps)} held back until tomorrow's first start: ${r.holdBackWhy} while it was on — " +
                "this session arms stage 3; Settings · Local input re-arms stage $top (or probe c1=$stage)"
            emitNote("keeper", text)
            emitFault("holdback", text)
        }
        // build C3 (§7.9 as ruled, decisions W, D-1): a held-back stage 4 or 5 arms stage 3 — on a bit-11 build stage 4
        // already runs this build's fire path, so a fault there would come again at every bound gesture were BIND left
        // armed; the stored stage stays and every lift restores it
        return C1_TOP_STAGE
    }

    /** Evidence of a lens restart at [at] (phone clock): RIGHT's reset placed at now − uptime ([noteUptime]) or LEFT's
     *  reboot-like link end ([leaseLinkEnded]). It holds stage 4 back when the stored stage is 4, stage 4 was armed in an
     *  earlier session (or this one) before it, and no case-in came between that arming and the restart — decided here,
     *  where it is seen, and kept in the record, so a restart of the phone's process between it and the next start loses
     *  nothing (`C2-DP1-built.md` §0). One already in force is kept as it is (its set time decides its lift). */
    private fun bindEvidence(at: Long, what: String) {
        val r = record
        if (r.stage < BIND_STAGE || r.holdBackAt != null) return
        val armed = r.bindArmedAt ?: return
        // the arming's own write may land a little after its record (C1's rule reads its window the same way)
        if (at < armed - CAPABILITY_REASK_MS) return
        if (r.caseInAt != null && r.caseInAt >= armed && r.caseInAt <= at) {
            emitNote("keeper", "local input: $what at ${hhmm(at)}, after a case-in at ${hhmm(r.caseInAt)} — nothing held back")
            return
        }
        val why = "a lens restarted at ${hhmm(at)} ($what)"
        setRecord("local input: the hold-back") { it.copy(holdBackAt = nowMs(), holdBackWhy = why) }
        emitNote("keeper", "local input: $why after stage ${minOf(r.stage, buildTop(damageCaps))} was armed at ${hhmm(armed)} — " +
            "the next start arms stage 3 (${heldBackWhat(r.stage, damageCaps)} held back) until a case-in, the first start on a later day, " +
            "Settings · Local input or probe c1=${r.stage}")
        refreshLocalState()
    }

    /** A `case` note saying `in case 1` at [now]: kept when it is the first after the later of the last stage-4 arming and
     *  the hold-back (the only one a decision reads; [LadderRecord]). */
    private fun bindCaseIn(now: Long) {
        val r = record
        if (r.stage < BIND_STAGE) return
        val ref = listOfNotNull(r.bindArmedAt, r.holdBackAt).maxOrNull() ?: return
        if (r.caseInAt != null && r.caseInAt > ref) return
        setRecord("local input: the case-in") { if (it.caseInAt != null && it.caseInAt > ref) it else it.copy(caseInAt = now) }
    }

    /** Stage 4's rung going out at [at]: the record's last stage-4 arming. */
    private fun bindArmed(at: Long) {
        setRecord("local input: the stage-4 arming's time") { it.copy(bindArmedAt = at) }
    }

    /** Build C2 (§6.7 P1): S_heard at this session's start — 0 on a fresh acquire, field 36 of the start's own read on a
     *  carried lease ([bindStartRead]); the disarm's DISCARD reaches every local instance of the session from one past it
     *  (P9). The last image-lane refusal handed to the shell ([bindTelemetry]). Both the session's. */
    @Volatile private var bindSHeard0 = 0
    /** The newest S a 115 of this session has carried (signed 16-bit), from [bindSHeard0]: S_heard as the disarm's DISCARD
     *  names it (decisions AA.3). Written on the notify path, read by the disarm. */
    @Volatile private var bindSHeard = 0
    @Volatile private var resetCheckLastS: Long? = null
    /** Decisions AZ.3: RIGHT's lease ticks left at the reset check (field 12), and when that read was ASKED (phone clock):
     *  the time since is never less than the time since RIGHT answered, so the remainder computed from it is never more
     *  than the lens's own. Null: not read. */
    @Volatile private var resetCheckLeaseTicks: Long? = null
    @Volatile private var resetCheckAskedMs = 0L
    @Volatile private var bindRefusalSeen: Triple<Int, Int, Long>? = null
    @Volatile private var bindRefusalBaseline = true
    /** Decisions BS.3: which refusal records naming mode 26 the shell repairs ([bindTelemetry]); fed by [writeImage]. On
     *  this transport's clock (A1's floor). */
    private val engineRefusals = wm.damage.core.local.EngineRefusals { nowMs() }

    private fun bindSessionStart() {
        bindSHeard0 = 0
        bindSHeard = 0
        updateState { it.copy(bindArmUptime = 0) }
        resetCheckLastS = null
        resetCheckLeaseTicks = null
        bindRefusalSeen = null
        bindRefusalBaseline = true
        engineRefusals.sessionStart()
    }

    /**
     * Decisions AZ.3 (G1 item 3: an app update ended the process while the lease ran, the phone's lease record went with
     * it, and the lens kept S at 37): RIGHT's own reset-check read showed the lease live with time to spare, so the lens
     * counts this start's acquire as a renewal — no release point, S kept — and field 36 is the S it goes on from. The
     * spare is [SEED_SPARE_TICKS] past the time since the read was asked: the acquire is written by now but the lens
     * handles it a link delivery later, and it must still find the lease running then. A lease that lapses in between is
     * a release point on the lens (S := 0): its remainder at the read is below the spare, so the seed is not used and
     * S_heard is 0 as before. A lens that restarted holds no lease (field 12 is 0) and its field 36 is 0 anyway.
     */
    private fun leaseLiveAtAcquire(): Boolean {
        val left = resetCheckLeaseTicks ?: return false
        val since = msToOsTicks(nowMs() - resetCheckAskedMs)
        return left - since > SEED_SPARE_TICKS
    }

    private fun msToOsTicks(ms: Long): Long = (maxOf(0L, ms) * 1024 + 999) / 1000

    /** After the lease's carry is decided: S_heard's start ([bindSHeard0]) and the state's words. */
    private fun bindStartRead() {
        val carried = _state.value.leaseCarried
        bindSHeard0 = if (carried || leaseLiveAtAcquire()) (resetCheckLastS ?: 0L).toInt() and 0xFFFF else 0
        bindSHeard = bindSHeard0
        updateState { it.copy(bindSHeard0 = bindSHeard0) }
    }


    /** A RIGHT telemetry record on a bit-10 build (§6.7 P1, the tap rule's `tapsLive`): field 39 to the shell every time,
     *  and the image-lane refusal when it is new and names mode 27 (the record is sticky until the next refusal, so it is
     *  handed once; the session's first record — the start's reset check, before this session sent anything — is the
     *  baseline: what it shows is an earlier session's, and the start sends the whole table anyway). Decisions BS.3: a new
     *  one naming mode 26 is handed as `refusal26` when [engineRefusals] says something of its batch lay behind it; both
     *  modes go through that gate, which holds the rule against a standing refusal (the lead's ruling on B083-rr). */
    private fun bindTelemetry(t: DamageMsg.Telemetry) {
        if (!hasBind(damageCaps)) return
        val ref = t.refusal
        val rec = ref?.let { Triple(it.mode and 0x7F, it.reason, it.seq) }
        val fresh = rec != null && rec != bindRefusalSeen
        val baseline = bindRefusalBaseline
        bindRefusalBaseline = false
        bindRefusalSeen = rec
        // decisions M.5: a batch dropped whole is recorded as mode 8 / reason 14, never 27 — the shell re-sends the entries'
        // SETs and CLEARs it sent since the last read (a LIST rides the next answer, C3 X3M0)
        val batch14 = fresh && !baseline && rec!!.first == 8 && rec.second == 14
        // C3 X4M0 (decisions BI (4)): the note says the drop, not a re-send — the rules re-send only the entries a batch SET or
        // CLEARed in the span, and say so in their own `repair` note; a span with none re-sends nothing
        if (batch14) emitNote("local", "the glasses dropped a batch whole (${ref!!.describe()}) — any entry SET or CLEARed since the last read goes again (the rules' repair note names them; none, no note)")
        // decisions BS.3 and the lead's ruling on B083-rr: a record naming 27 (P1), or 26 with more of its batch behind it —
        // that rest did not run on RIGHT: the whole table again and one keyframe, once (the rule against repeating is the
        // gate's, one latch for both modes)
        val e = engineRefusals.read(ref, fresh && !baseline)
        val mode = e?.let { it.ref.mode and 0x7F }
        val sent = { s: String -> if (s.isEmpty()) "" else " (sent since the read before the last: $s)" }
        when (e) {
            is wm.damage.core.local.EngineRefusals.Repair -> emitNote("local", "the glasses refused a mode $mode (${e.ref.describe()})" +
                (if (mode == CfwModes.MOTION_MODE) " with more of its batch behind it" else "") + sent(e.sent) + " — handed to the rules " +
                "(what they send is their `repair` note)")
            is wm.damage.core.local.EngineRefusals.Standing -> emitNote("local", "the glasses refused a mode $mode again (${e.ref.describe()})" +
                sent(e.sent) + " at a read after one was repaired, with no read clean between — a standing refusal: this record is " +
                "not repaired; a later one will be, once a read shows nothing refused since or a session starts")
            is wm.damage.core.local.EngineRefusals.Alone -> emitNote("local", "the glasses refused a mode 26 (${e.ref.describe()}); " +
                "nothing sent since the read before the last had a sub-message behind a mode 26 — only it and its batch's present " +
                "were lost (the next present goes whole): no repair")
            null -> {}
        }
        val repair = e as? wm.damage.core.local.EngineRefusals.Repair
        if (!_events.tryEmit(TransportEvent.LocalRead(t.boundIds, repair?.takeIf { mode == CfwModes.BIND_MODE }?.ref, batch14 = if (batch14) ref else null,
                fields = t.fields, flagsInForce = t.flags?.toInt(), refusal26 = repair?.takeIf { mode == CfwModes.MOTION_MODE }, atMs = eventClock())))
            Log.e(name, "LocalRead event DROPPED (buffer full)")
    }

    /** One notify-115 report (§6.5): RIGHT only. A `applied` note, and the report to the shell in arrival order, beside
     *  the stock input events (P2). */
    private fun onAppliedNotify(arm: Arm, a: DamageMsg.Applied) {
        if (arm != Arm.RIGHT) { emitNote("applied", "a 115 report arrived on LEFT, which cannot send — ignored: ${a.describe()}"); return }
        emitNote("applied", a.describe())
        a.s?.let { s -> if (wm.damage.core.local.LocalRules.after(s, bindSHeard)) bindSHeard = s and 0xFFFF }
        if (!_events.tryEmit(TransportEvent.Applied(a, atMs = eventClock()))) {
            Log.e(name, "Applied event DROPPED (buffer full): S ${a.s}")
            emitFault("applied", "a 115 report was not handed to the shell (the event buffer is full): S ${a.s}")
        }
    }

    /** The image lane's gate (§6.8: "the phone sends none of them without it"; spec §6.2): no mode 27, mode 28 or mode-26
     *  sub 3..5 leaves the phone — top level, in a batch, in a self-test step — unless DamageCaps bit 10 is reported and
     *  BIND is in force (the ladder's stage 4, armed this session). One test at the one place every image passes. */
    private fun bindGate(image: ByteArray) {
        if (!CfwModes.carriesBind(image)) return
        val st = _state.value
        if (hasBind(damageCaps) && st.flagsInForce and DamageMsg.FLAG_BIND != 0) return
        val why = "a ${image.size} B image carrying mode 27, 28 or a mode-26 COMMIT/DISCARD/SETTLE (mode ${image[0].toInt() and 0xFF}) " +
            "is not sent: " + (if (!hasBind(damageCaps)) "this build reports no local input (DamageCaps bit 10)" else
                "BIND is not in force (flags 0x${st.flagsInForce.toString(16)}, stage ${record.stage})")
        emitFault("bind", why)
        throw LintError(why)
    }

    /** Build C3 (`FIRMWARE.md` §7.9, §7.11): no C3 form ([CfwModes.carriesEffects]: mode 26 sub 8, mode 27 sub 4, a SET's
     *  kind 3) leaves the phone unless DamageCaps bit 11 is reported and EFFECTS is in force (the ladder's stage 5, armed
     *  this session). Beside [bindGate], at the one place every image passes. */
    private fun effectsGate(image: ByteArray) {
        if (!CfwModes.carriesEffects(image)) return
        val st = _state.value
        if (hasEffects(damageCaps) && st.flagsInForce and DamageMsg.FLAG_EFFECTS != 0) return
        val why = "a ${image.size} B image carrying PLAY-AFTER, LIST-RING or a kind-3 parameter (mode ${image[0].toInt() and 0xFF}) " +
            "is not sent: " + (if (!hasEffects(damageCaps)) "this build reports no effects (DamageCaps bit 11)" else
                "EFFECTS is not in force (flags 0x${st.flagsInForce.toString(16)}, stage ${record.stage})")
        emitFault("effects", why)
        throw LintError(why)
    }

    /** Build C4 (`FIRMWARE.md` §8.9): no PULSE ([CfwModes.carriesPulse]) leaves the phone unless DamageCaps bit 13 is
     *  reported and PULSE is in force (the ladder's stage 7, armed this session). Beside [bindGate] and [effectsGate]. */
    private fun pulseGate(image: ByteArray) {
        if (!CfwModes.carriesPulse(image)) return
        val st = _state.value
        if (hasPulse(damageCaps) && st.flagsInForce and DamageMsg.FLAG_PULSE != 0) return
        val why = "a ${image.size} B image carrying a PULSE (mode ${image[0].toInt() and 0xFF}) is not sent: " +
            (if (!hasPulse(damageCaps)) "this build reports no Pulse (DamageCaps bit 13)" else
                "PULSE is not in force (flags 0x${st.flagsInForce.toString(16)}, stage ${record.stage})")
        emitFault("pulse", why)
        throw LintError(why)
    }

    /** Build C2-FD (decisions AM.2): whether a flush's local-input [tail] may still go — BIND in force as [bindGate] reads
     *  it. The rules build a tail only while BIND is in force; a hand disarm (AG.2) or the sleep's release
     *  ([setLease]) can take BIND out of the state while the flush waits for the lane, and the tail then means nothing
     *  (the glasses would refuse it, 15, and the batch's drawing with it). So it is dropped, one `local` note says so,
     *  and the drawing goes on its own ([alone]: the flush held nothing else and completes with nothing sent). The gate
     *  stays the guard for every other image. Build C3 (decisions W, D-6): a tail that carries a C3 form (a LIST-RING, a
     *  kind-3 SET: [CfwModes.carriesEffects]) also needs EFFECTS as [effectsGate] reads it — a lease end, the sleep's
     *  release or a hand disarm of EFFECTS drops that tail the same way, so the drawing in the flush still goes. Build C4
     *  (§8.9): and a PULSE, which goes alone, needs PULSE as [pulseGate] reads it. */
    private fun tailStillBound(tail: List<ByteArray>, alone: Boolean): Boolean {
        val flags = _state.value.flagsInForce
        val bound = hasBind(damageCaps) && flags and DamageMsg.FLAG_BIND != 0
        val effects = tail.none { CfwModes.carriesEffects(it) } || (hasEffects(damageCaps) && flags and DamageMsg.FLAG_EFFECTS != 0)
        val pulse = tail.none { CfwModes.carriesPulse(it) } || (hasPulse(damageCaps) && flags and DamageMsg.FLAG_PULSE != 0)
        if (bound && effects && pulse) return true
        emitNote("local", "a flush's ${tail.size} local-input message(s) not sent: ${if (!bound) "BIND" else if (!effects) "EFFECTS" else "PULSE"} is no longer in force " +
            "(flags 0x${flags.toString(16)}) — " + if (alone) "nothing else was in the flush" else "its drawing goes without them")
        return false
    }

    /** The last telemetry-41 reading said as a finding, so one reading is said once (a stale figure after a disarm is
     *  kept at its last value by the glasses, §7.9, and repeats nothing). */
    @Volatile private var stackFreeSaid: Long? = null

    /** Build C3 (§7.9; decisions W, D-8): telemetry 41, the display task's never-written stack bytes — under
     *  [DamageMsg.STACK_FREE_FINDING] it is a finding, one `glass` note per reading. */
    private fun noteStackFree(free: Long) {
        if (free >= DamageMsg.STACK_FREE_FINDING || free == stackFreeSaid) return
        stackFreeSaid = free
        emitNote("glass", "telemetry 41: the display task's stack has $free B never written, under ${DamageMsg.STACK_FREE_FINDING} B — " +
            "a finding (FIRMWARE.md §7.9: the candidate's worst path is 1,916 of 2,048 B)")
    }

    /** The `Local input` row's state in words (§6.3), and `Taps`, in [LinkState]. */
    private fun refreshLocalState() {
        val r = record
        val caps = damageCaps
        val st = _state.value
        val words = when {
            !hasBind(caps) -> "this firmware has no local input"
            // §7.9 as ruled (decisions W, D-2): the stage the session arms and what is held back
            r.stage >= BIND_STAGE && r.holdBackAt != null -> "held back until tomorrow: stage 3 armed, ${heldBackWhat(r.stage, caps)} held — ${r.holdBackWhy}"
            st.started && st.flagsInForce and DamageMsg.FLAG_BIND != 0 -> "on"
            // build C2-FD (decisions AM.4): stage 4 whose session is too small for DRAW2, which BIND rides with (a 64 KiB
            // session — a stored 64 at a new process's first start, a refused op 5)
            st.started && r.stage >= BIND_STAGE && st.flagsInForce and DamageMsg.FLAG_DRAW2 == 0 &&
                st.cacheSize - CfwModes.STAGE_RESERVE < CfwModes.TEXTURE_CACHE_SIZE ->
                "off: this session's cache is ${st.cacheSize / 1024} KiB, too small for DRAW2, which local input needs — " +
                    "a start after a lapsed lease asks for the size again"
            else -> "off: stage ${r.stage}"
        }
        updateState { it.copy(localInput = words) }
    }

    /** Build C1 (`FIRMWARE.md` §5.8, spec §6.4): one notify-114 body. A `motion` note always; for an instance that
     *  stopped (outcomes 0 and 1) its END CRC against the one the mirror wrote for that (slot, tag, ordinal) — a
     *  mismatch is a `divergence` note, and the shell keyframes on it; never silent. Build C1's ruling B-S2: a refusal
     *  (outcome 2) naming a slot the mirror holds open — for a PLAY, open with the body's tag — is a divergence too: the
     *  mirror took what RIGHT refused, so belief and mirror may hold an END the glass never wrote, and no END CRC will
     *  ever come for it. Both go through one cap per instance ([motionDivergence]). The sequence is kept for the gap
     *  rule ([noteMotionGaps]) and the mirror is told the notify came (its area-unknown window, spec §6.5). */
    private fun onMotionNotify(arm: Arm, m: DamageMsg.Motion) {
        if (arm != Arm.RIGHT) {
            emitNote("motion", "a motion notify arrived on LEFT, which cannot send — ignored: ${m.describe()}")
            return
        }
        emitNote("motion", m.describe())
        // build C2: while BIND is in force the shell's rules read every body (P7's stops, a refused answer)
        if (hasBind(damageCaps) && _state.value.flagsInForce and DamageMsg.FLAG_BIND != 0 && m.slot != null && m.outcome != null)
            if (!_events.tryEmit(TransportEvent.LocalBody(m.slot!!, m.tag ?: -1, m.outcome!!, m.reason, m.drawn, m.folded, m.endCrc, m.stepUs)))
                Log.e(name, "LocalBody event DROPPED (buffer full)")
        m.seq?.let { s -> synchronized(motionSeqs) { if (motionAccounted.let { it == null || s > it }) motionSeqs += s } }
        if (m.outcome == DamageMsg.OUTCOME_REFUSED) { motionRefusal(m); return }
        if (m.outcome != DamageMsg.OUTCOME_DREW && m.outcome != DamageMsg.OUTCOME_CLOSED) return
        val slot = m.slot; val tag = m.tag; val ordinal = m.ordinal; val crc = m.endCrc
        if (slot == null || tag == null || ordinal == null || crc == null) {
            emitNote("divergence", "motion: a notify of outcome ${m.outcome} without its slot, tag, ordinal or END CRC (${m.describe()}) — keyframing")
            return
        }
        // G4 item 2 (his glasses, 0.80, 18:53:34): a local instance's own body carries field 8 = 0 — no END was written
        // for it (§6.4) — until a COMMIT adopts it. Closed by a cache write before its COMMIT landed, its body reaches the
        // phone after the COMMIT went, when the mirror already holds the COMMIT's END for (slot, S, 0): that is not a
        // divergence. The shell reads the body (every step drawn: at END; short of them: its areas repainted)
        if (crc == 0L && hasBind(damageCaps) && _state.value.flagsInForce and DamageMsg.FLAG_BIND != 0) {
            synchronized(mirrorSim) { mirrorSim.motionNotified(slot, tag, ordinal) }
            emitNote("motion", "slot $slot tag 0x%04x: a local instance's own body (no END written) — not compared".format(tag))
            return
        }
        val want = synchronized(mirrorSim) {
            mirrorSim.motionNotified(slot, tag, ordinal)
            mirrorSim.motionEndCrc(slot, tag, ordinal)
        }
        when {
            want == null -> emitNote("motion", "no END on record for slot $slot tag 0x%04x ordinal $ordinal this session (another session's instance) — not compared".format(tag))
            want != crc -> motionDivergence(slot to tag, "slot $slot tag 0x%04x ordinal $ordinal END CRC %08x on the glasses, %08x in the mirror"
                .format(tag, crc, want))
        }
    }

    /** An outcome-2 body (build C1's ruling B-S2): a divergence when the mirror took what RIGHT refused. */
    private fun motionRefusal(m: DamageMsg.Motion) {
        // an unknown sub's body names no slot (ruling R1.8), and 0xFF (a CLOSE of all) names none of the four
        val slot = m.slot ?: return
        val reason = m.reason?.let { DamageMsg.REASONS[it] ?: "reason $it" } ?: "no reason"
        val tag = m.tag
        if (tag != null) {
            // build C1's ruling B-N2: a body with a tag (a PLAY's) is matched by the mirror's record of THAT play —
            // its END for (slot, tag, ordinal 0), written when the mirror took it and kept for the session, a close
            // since included — not by what the slot holds when the notify arrives (a flush tee'd in between may
            // have closed it). Since B-N11 a tag is one play's.
            synchronized(mirrorSim) { mirrorSim.motionEndCrc(slot, tag, 0) } ?: return
            motionDivergence(slot to tag, "slot $slot refused by RIGHT ($reason) — the mirror took that PLAY (tag 0x%04x ordinal 0)".format(tag))
            return
        }
        val open = synchronized(mirrorSim) { mirrorSim.motionOpenIn(Arm.RIGHT, slot) } ?: return
        motionDivergence(slot to open.first, "slot $slot refused by RIGHT ($reason) " +
            "while the mirror holds tag 0x%04x ordinal ${open.second} open there".format(open.first))
    }

    /** Build C1's ruling B-N11: the probe's play counter, one tag per play. */
    private val motionPlayTags = java.util.concurrent.atomic.AtomicInteger(0)

    /** Build C1's ruling B-S2: the keyframes motion divergences have asked for, per instance this session — its slot and
     *  its PLAY's tag (one per play since B-N11); a RETARGET moves the ordinal, not the instance. A CRC mismatch's
     *  keyframe closes every instance, so at most the keyframe's own outcome-1 body follows it: two per instance. A
     *  refusal gets the same cap, kept here, so refusals still in flight when the first keyframe goes are never
     *  answered by an unbounded run of images. Cleared at each session start. */
    private val motionKeyframes = HashMap<Pair<Int, Int>, Int>()

    /** A motion divergence on the instance [key]: a `divergence` note (the shell keyframes on it) while the instance has
     *  had fewer than [MOTION_KEYFRAMES_PER_INSTANCE]; past that a `motion` note says so and nothing is asked. */
    private fun motionDivergence(key: Pair<Int, Int>, what: String) {
        val had = synchronized(motionKeyframes) {
            val n = motionKeyframes[key] ?: 0
            if (n < MOTION_KEYFRAMES_PER_INSTANCE) motionKeyframes[key] = n + 1
            n
        }
        if (had < MOTION_KEYFRAMES_PER_INSTANCE) emitNote("divergence", "motion: $what — keyframing")
        else emitNote("motion", "$what — not keyframed: this instance has had $MOTION_KEYFRAMES_PER_INSTANCE keyframes (the cap)")
    }

    /** Sequences received above [motionAccounted]; every sequence at or below it is accounted for (received, or
     *  journaled as a gap). The lock for both. */
    private val motionSeqs = java.util.TreeSet<Long>()
    private var motionAccounted: Long? = null

    /** `FIRMWARE.md` §5.8: a notify sequence at or below field 31 that has not arrived by this telemetry read is
     *  journaled as a gap (out-of-order arrival is expected; a lost notify costs pacing only — END is in the shadow).
     *  The first reading, and one below the last (the glasses restarted the count), only set the mark. */
    private fun noteMotionGaps(f31: Long) {
        val gaps = ArrayList<String>()
        synchronized(motionSeqs) {
            val from = motionAccounted
            if (from != null && f31 > from) {
                var next = from + 1
                for (s in motionSeqs.headSet(f31, true)) {
                    if (s > next) gaps += if (s - 1 == next) "$next" else "$next-${s - 1}"
                    next = s + 1
                }
                if (next <= f31) gaps += if (next == f31) "$next" else "$next-$f31"
            }
            if (from == null || f31 != from) motionAccounted = f31
            motionSeqs.headSet(f31, true).clear()
        }
        if (gaps.isNotEmpty()) emitNote("motion", "gap: notify sequence(s) ${gaps.joinToString(", ")} not received by the telemetry read " +
            "(field 31 = $f31) — END was already in the shadow; pacing only")
    }

    /** `FIRMWARE.md` §5.8: a CLOSE of every instance (mode 26, slot 0xFF) on the image lane, awaited to its ack — the
     *  image went to LEFT, which hands it to the right lens, so both lenses have it. False, and said, when it did not
     *  get there (the session ended, the write failed): the caller then sends nothing that depends on it. */
    private suspend fun closeAllMotion(epoch: Long, why: String): Boolean {
        val done = CompletableDeferred<Unit>()
        if (!imageQueue.trySend(ImgWork.Raw(epoch, CfwModes.motionClose(CfwModes.MOTION_ALL), done)).isSuccess) {
            emitNote("motion", "CLOSE of every instance not queued ($why) — nothing that depends on it is sent")
            return false
        }
        return try {
            done.await()
            emitNote("motion", "CLOSE of every instance acked before $why")
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emitNote("motion", "CLOSE of every instance not acked ($why): ${e.message} — nothing that depends on it is sent")
            false
        }
    }
    /** Build C4 (`FIRMWARE.md` §8.9): a PULSE with count 0 on the image lane, waited to its ack in [closeAllMotion]'s shape —
     *  before a mid-session PULSE disarm (the probe path only), as a disarm ends no schedule. False, with a note, when it
     *  was not queued or not acked: then the disarm is not sent. */
    private suspend fun endPulse(epoch: Long, why: String): Boolean {
        val done = CompletableDeferred<Unit>()
        if (!imageQueue.trySend(ImgWork.Raw(epoch, wm.damage.core.motion.Motion.pulseEnd(), done)).isSuccess) {
            emitNote("pulse", "count 0 not queued ($why) — the disarm is not sent")
            return false
        }
        return try {
            done.await()
            emitNote("pulse", "count 0 acked before $why")
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emitNote("pulse", "count 0 not acked ($why): ${e.message} — the disarm is not sent")
            false
        }
    }
    /** Build C2 (§6.7 P9): DISCARD(0xFF, S, 0xFF, 0) on the image lane, waited to its ack — before a mid-session BIND
     *  disarm (the probe path only). S is S_heard + 1 as it stands at the disarm ([bindSHeard], decisions AA.3) less
     *  0x4000, as every DISCARD names it since decisions U.2: every local instance tagged in the 16,384 matched events
     *  before it is reached, a lens numbered behind RIGHT too (the session's first S named it, which reached only a
     *  session's first 16,384). False, with a note, when it was not queued or not acked: then the disarm is not sent. */
    private suspend fun discardAllLocal(epoch: Long, why: String): Boolean {
        val sFloor = (bindSHeard + 1 - wm.damage.core.local.LocalRules.WIDE) and 0xFFFF
        val done = CompletableDeferred<Unit>()
        if (!imageQueue.trySend(ImgWork.Raw(epoch, CfwModes.motionDiscard(CfwModes.BIND_ALL, sFloor, CfwModes.BIND_ALL, 0), done)).isSuccess) {
            emitNote("local", "DISCARD of every local instance from S $sFloor not queued ($why) — the disarm is not sent")
            return false
        }
        return try {
            done.await()
            emitNote("local", "DISCARD of every local instance from S $sFloor acked before $why")
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emitNote("local", "DISCARD of every local instance from S $sFloor not acked ($why): ${e.message} — the disarm is not sent")
            false
        }
    }

    /** The reset check's record (step 1b): whether RIGHT reported an allocated cache (field 18). */
    @Volatile private var resetCheckCache: Long? = null
    @Volatile private var resetCheckRead = false
    /** `selftest=live:` writes this transport has put into the live cache. */
    private val liveCacheWrites = java.util.concurrent.atomic.AtomicInteger()

    /** One sid-0x0F message from [arm] (LoggerMsg): a log line becomes a
     *  `glasslog` journal note, the switch's answer a log line. */
    private fun onLoggerFrame(arm: Arm, payload: ByteArray) {
        val m = LoggerMsg.parse(payload)
        val a = arm.name.first()
        when {
            m == null -> Log.w(name, "sid-0x0F frame from $arm did not parse: " +
                payload.take(48).joinToString("") { "%02x".format(it) })
            m.cmd == LoggerMsg.CMD_DEVICE_SEND_DATA && m.logStr != null -> emitNote("glasslog", "$a ${m.logStr}")
            m.cmd == LoggerMsg.CMD_SWITCH_SET -> {
                Log.i(name, "logger switch answered by $arm: bleTransEn=${m.transEn} msgId=${m.magic}")
                emitNote("probe", "logger switch answered by $arm (bleTransEn=${m.transEn})")
            }
            else -> Log.i(name, "sid-0x0F cmd ${m.cmd} from $arm: " +
                payload.take(48).joinToString("") { "%02x".format(it) })
        }
    }

    /** Panel brightness (2026-08-31): a sid-0x09 write on the control lane,
     *  fire-and-forget like the lease (msgId 0; the firmware's ack is not
     *  awaited — a lost write is corrected by the next push or session start). */
    override fun setBrightness(auto: Boolean, level: Int) {
        val v = if (auto) "auto" else "$level"
        if (!_state.value.started) { Log.w(name, "brightness -> $v not sent: no session (the next start pushes it)"); return }
        Log.i(name, "brightness -> $v")
        // §47: answered, and re-sent once if a later answer shows it was eaten
        controlQueue.trySend(CtlWork.Settings(sessionEpoch.get(), SettingsMsg.brightnessWrite(0, auto, level),
            ackWanted = true, label = "brightness"))
    }

    protected val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 1024)
    override val events = _events.asSharedFlow()

    private val _state = MutableStateFlow(LinkState(transportName = name))
    override val state = _state.asStateFlow()
    private val stateLock = Any()

    /** All read-copy-update on the state flow goes through here — plain
     *  `.value = .value.copy()` from two coroutines loses updates. */
    protected fun updateState(f: (LinkState) -> LinkState) {
        synchronized(stateLock) { _state.value = f(_state.value) }
    }

    // ------------------------------------------------------------------ queues
    /** Every queued item is stamped with the session epoch it belongs to.
     *  Sessions end (stop, failed start, link death) by bumping the epoch and
     *  SWEEPING — lanes drop stale work LOUDLY, never execute it into the next
     *  driver's session (review round 3 D1/D8). */
    private sealed class ImgWork(val epoch: Long) {
        class Flush(epoch: Long, val id: Long, val request: FlushRequest) : ImgWork(epoch)
        class Raw(epoch: Long, val image: ByteArray, val done: CompletableDeferred<Unit>?) : ImgWork(epoch)
        /** Mode-7 sub-0: clears the firmware's flags, fid ring AND fid
         *  baseline — so the host's tracker and allocator resync with it
         *  (round 5 F1: a bare raw clear left them a full sequence ahead and
         *  the next delta manufactured the f_skip it was meant to clear). */
        class ClearDiag(epoch: Long) : ImgWork(epoch)
    }

    private sealed class CtlWork(val epoch: Long) {
        class Hub(epoch: Long, val payload: ByteArray, val awaitAck: CompletableDeferred<EvenHubMsg.Ack>?) : CtlWork(epoch)
        /** [failed] completes with the reason if the write never goes out —
         *  a gate waiting for this query's answer must not park forever on a
         *  write failure that ends no link (round 7 D1). */
        class Settings(epoch: Long, val payload: ByteArray, val failed: CompletableDeferred<String>? = null,
            /** §47 (2026-09-12): a WRITE whose answer is awaited — the firmware
             *  answers a sid-0x09 write with a `09-00` carrying the msgId
             *  (G2CC docs/G2_BLE_PROTOCOL.md §3 row 15, capture; faceclaw
             *  awaits the same ack). A write a later answer shows was never
             *  answered is re-sent ONCE, then a fault. */
            val ackWanted: Boolean = false, val label: String = "settings", val retry: Int = 0) : CtlWork(epoch)
        class Lease(epoch: Long, val op: Int, val written: CompletableDeferred<Unit>? = null) : CtlWork(epoch)
        /** The sid-0x01 connect prelude (LaunchMsg); [failed] completes with the
         *  reason if the write never goes out, like [Settings]. */
        class Launch(epoch: Long, val failed: CompletableDeferred<String>? = null) : CtlWork(epoch)
        /** §49 probes: one fire-and-forget message written to BOTH arms (each arm
         *  answers for itself) — the log stream's switch (sid 0x0F) and the Damage
         *  control ops (sid 0x09 field 112). [payload] gets the msgId. */
        /** [failed] is completed with the arm and the reason when a write does not leave, so a
         *  caller that needs BOTH lenses to have taken it can say so (2026-09-15, second review:
         *  a LEFT write that failed while the link stayed up was a note, and RIGHT's answer made
         *  the session look armed — the left lens then refuses every v2 op and cannot report it). */
        /** [written] completes once an attempt reached EVERY arm — the positive form of [failed],
         *  which latches on the first arm that threw and so cannot be re-read across a re-ask
         *  (2026-09-15, the third review: one transient failure condemned a set a later attempt
         *  armed). A caller that needs both lenses waits for this, not for the absence of that. */
        /** [rightFailed] (P5 item 9, the wait-no-escape sweep's finding 3): completed when the write to RIGHT does not
         *  leave, on ANY attempt — RIGHT is the one arm whose answer can end a gate, so a gate that re-asks passes the
         *  same deferred on every attempt and its wait ends on it; [failed] stays the first attempt's (a LEFT that
         *  throws on a re-ask must not end a FLAGS_SET wait RIGHT will still answer — §63.3 item 4). */
        class BothArms(epoch: Long, val sid: Int, val label: String, val failed: CompletableDeferred<String>? = null,
                       val written: CompletableDeferred<Unit>? = null,
                       val rightFailed: CompletableDeferred<String>? = null,
                       val payload: (Int) -> ByteArray) : CtlWork(epoch)
    }

    private val imageQueue = Channel<ImgWork>(Channel.UNLIMITED)
    private val controlQueue = Channel<CtlWork>(Channel.UNLIMITED)
    private val flushIds = AtomicLong(0)

    /** In-flight un-acked image messages; slots free on ack. */
    private val window = Semaphore(WINDOW)
    /** `HANDOFF.md` §73: the link's floor and transfer term, from this session's isolated flushes. */
    private val estimator = LinkEstimator()
    /** Flushes whose ack clock is still running — written on the lane, closed by each completion
     *  as soon as its ack time is taken. With the window's permits this is what "isolated" reads:
     *  a permit is back the moment a fragment's ack arrives, but the completion chain (and, on the
     *  simulator, the modeled ack delay) can still be timing an earlier flush. */
    private val openAckClocks = java.util.concurrent.atomic.AtomicInteger(0)

    /** What a flush's ack may tell the estimator: whether nothing else was un-acked when the lane
     *  took it, whether it may be a floor observation (a cache write may not), and the session it
     *  belongs to (a completion that outlives its session times a link that is gone). */
    private class AckSample(val isolated: Boolean, val floor: Boolean, val epoch: Long)

    /** Held per MESSAGE write; also guards msgId/aaSeq/session allocation. */
    private val wire = Mutex()

    // wire-mutex-confined counters
    private var msgId = 0
    private var aaSeq = 0
    private var session = 1
    @Volatile private var sessionPenalty = false

    // image-lane-confined
    private var fids = FidAllocator()
    private val tracker = FidTracker()

    /** Test hook: start the fid sequence near the wrap so a test can drive
     *  the 0xFFFE -> 1 boundary in a few flushes. Call before start(). */
    internal fun seedFidsForTest(start: Int) {
        fids = FidAllocator(start)
    }

    @Volatile protected var lastImageAtMs = 0L
    @Volatile private var lastImageAckAtMs = 0L
    @Volatile private var stallReported = false
    @Volatile protected var running = false
    @Volatile private var started = false
    /** Lanes and maintenance loops are launched exactly ONCE and survive
     *  stop/start cycles (they idle on `running`) — a second start() during a
     *  PC takeover must not double them: two image lanes racing Emit was
     *  review round 2's fid-corruption finding. */
    @Volatile private var workersLaunched = false

    /** The session epoch: bumped by start() and stop(). Work stamped with an
     *  older epoch is dropped loudly by the lanes (round 3 D1/D8). */
    private val sessionEpoch = AtomicLong(0)

    /** True only while start()'s capability gate is waiting — settings frames
     *  arriving at any other time must not disturb the CONFLATED rendezvous
     *  for a future gate (round 3 observation: uncorrelated capability). */
    @Volatile private var awaitingCapability = false

    /** True from session entry until start() returns or fails: the sweep's
     *  gate-abort sentinel is owed for that whole span (round 5 F2). */
    @Volatile private var startInProgress = false

    /** This session asked for the FB lease (start() step 3): only then does a
     *  rollback release it. */
    @Volatile private var leaseRequested = false

    // ------------------------------------------------- the lease log (the bounded atlas skip)
    /**
     * Per arm, what this transport knows about the lease on the glasses (2026-09-15,
     * `HANDOFF.md` §54 — Adam's ruling of §51.8): the [nowMs] times of the ACQUIRE writes
     * that left for the arm and are taken as having ARRIVED, newest last, and whether a
     * RELEASE left for it since the last of them. A write that left within
     * [LINK_SETTLE_MS] of the link's end is struck at the end ([leaseLinkEnded]): the
     * platform reports a write as done when its stack took it, and the packets of the
     * last seconds before a supervision timeout were never exchanged. A RELEASE is never
     * struck — one that may have arrived has freed the cache. Both are the conservative
     * direction: a doubt costs one atlas upload, never a lens drawing from a missing cache.
     */
    private class LeaseLog {
        val acquires = ArrayDeque<Long>()
        var released = false
        /** The arm's link ended the way a lens reboot looks from the phone since the last carry
         *  decision a completed start acted on (2026-09-15 12:54: the right lens rebooted, its cache
         *  emptied, and the skip kept the atlas on the lease timing alone): a supervision timeout, a
         *  link loss, a reason the platform could not name, or a host that reports none (BlueZ). */
        var timedOut = false
        /** Build C1-Q: when an ACQUIRE was last ATTEMPTED on the arm — stamped before its write, never struck: an acquire
         *  that may have reached the lens renewed its lease, a write reported failed included (the focused read's F2), so
         *  the "known fresh" lapse ([leaseKnownFresh]) counts from it (the carry's record errs the other way). */
        var lastAttemptAt: Long? = null
    }
    private val leaseLog = mapOf(Arm.LEFT to LeaseLog(), Arm.RIGHT to LeaseLog())   // guarded by itself
    /** The carry-over is decided once per session, at its first ACQUIRE. */
    @Volatile private var leaseCarryDecided = false
    /** A carry decision was made and the start that made it has not completed: the shell never
     *  acted on it, and that session's ACQUIRE may have been a fresh one on a rebooted lens — the
     *  next decision is "not carried" (2026-09-15 review), and the reboot marks stand until then. */
    @Volatile private var carryUncommitted = false

    private fun leaseWritten(arm: Arm, op: Int, now: Long) = synchronized(leaseLog) {
        val l = leaseLog.getValue(arm)
        when (op) {
            SettingsMsg.OP_FB_ACQUIRE -> {
                // a repeat of the same instant (the instant test clock) is one fact; the record
                // keeps the newest few (never by age: a renewal written just before a link end is
                // struck at the end, and the one before it must still be there — 2026-09-15, a
                // test race showed an age prune emptying the record that way)
                if (l.acquires.lastOrNull() != now) l.acquires.addLast(now)
                while (l.acquires.size > LEASE_LOG_DEPTH) l.acquires.removeFirst()
                l.released = false
            }
            SettingsMsg.OP_FB_RELEASE -> l.released = true
        }
    }

    /** Build C1-Q: an ACQUIRE is about to be written to [arm] ([LeaseLog.lastAttemptAt]). */
    private fun leaseAttempted(arm: Arm, now: Long) = synchronized(leaseLog) { leaseLog.getValue(arm).lastAttemptAt = now }

    /** The link ended at [now]: the acquires of the last [LINK_SETTLE_MS] may never have
     *  reached the glasses and are struck from the record; an arm the [reason] names as having
     *  timed out is marked, since a reboot there is what a timeout looks like from here. */
    private fun leaseLinkEnded(now: Long, reason: String = "") = synchronized(leaseLog) {
        for ((arm, l) in leaseLog) {
            while (l.acquires.isNotEmpty() && now - l.acquires.last() < LINK_SETTLE_MS) l.acquires.removeLast()
            if (reason.startsWith(arm.name) && REBOOT_LIKE_ENDS.any { it in reason }) {
                l.timedOut = true
                // build C1's ruling B-S1: LEFT cannot report its uptime, so this end is the only sign of a restart of
                // that lens alone — kept for the ladder's hold-back ([leftEndDueAt])
                if (arm == Arm.LEFT) {
                    leftEndAtMs = now; leftEndReason = reason
                    bindEvidence(now, "LEFT's link ended as a restart would: $reason")    // build C2 (§6.8)
                }
            }
        }
    }

    /** An arm's link ended, whether or not a session is still running: the record is marked so the
     *  next carry decision sees it. The first arm's end stops the session, and the second arm's
     *  report — which may be the one naming the lens that rebooted — used to be dropped as "not in
     *  use" (2026-09-15, second review). Safe to call before [onLinkDown], which marks it too. */
    protected fun noteArmLinkEnd(reason: String) = leaseLinkEnded(nowMs(), reason)

    /** The start that decided the carry completed: the shell acts on the decision now, so its
     *  evidence is spent. */
    private fun commitLeaseCarry() = synchronized(leaseLog) {
        carryUncommitted = false
        for (l in leaseLog.values) l.timedOut = false
    }

    /**
     * At the session's first ACQUIRE: was the previous lease still inside its window on
     * both arms, so that this write is a RENEWAL on the glasses and the texture cache
     * stays (`CLAIMS.md`: freed on expiry, FB_RELEASE, a fresh acquire and mode 11; kept
     * on a renewal)? The window is the firmware's 90 s less [LEASE_CARRY_MARGIN_MS] for
     * the two writes' own delivery. The answer and its facts go to [LinkState] for the
     * shell, which journals them either way.
     */
    private fun decideLeaseCarry(now: Long) {
        if (leaseCarryDecided) return
        leaseCarryDecided = true
        var carried = true
        val parts = ArrayList<String>(4)
        val resetAt = lastResetAtMs
        val damage = damageCaps?.has(DamageMsg.FEATURE_TELEMETRY) == true
        synchronized(leaseLog) {
            if (carryUncommitted) { parts += "the last start did not complete"; carried = false }
            carryUncommitted = true
            for (arm in Arm.entries) {
                val l = leaseLog.getValue(arm)
                val tag = arm.name.first()
                val last = l.acquires.lastOrNull()
                when {
                    l.released -> { parts += "$tag released"; carried = false }
                    last == null -> { parts += "$tag no lease on record"; carried = false }
                    else -> {
                        val gap = now - last
                        parts += "$tag gap ${String.format(java.util.Locale.ROOT, "%.1f", gap / 1000.0)} s"   // a journal fact: one spelling on every locale
                        if (gap >= LEASE_CARRY_WINDOW_MS) carried = false
                        // a lens that rebooted since that acquire holds nothing, whatever the timing
                        // (2026-09-15 12:54): RIGHT says so through its uptime, read at this start;
                        // LEFT cannot report, so its link timing out is taken as a possible reboot —
                        // and so is RIGHT's on a build without telemetry
                        if (arm == Arm.RIGHT && damage && resetAt != null && resetAt > last) {
                            parts += "R reset ${(now - resetAt) / 1000} s ago"; carried = false
                        } else if (arm == Arm.RIGHT && damage && resetCheckRead && resetCheckCache == null) {
                            // the reset check's own record: RIGHT holds no cache at all, whatever the timing
                            parts += "R holds no cache"; carried = false
                        } else if (l.timedOut && (arm == Arm.LEFT || !damage)) {
                            parts += "$tag link ended as a reboot would (a reboot there cannot be read)"; carried = false
                        }
                    }
                }
            }
        }
        val detail = parts.joinToString(", ")
        Log.i(name, "lease carry-over at this session's acquire: ${if (carried) "a renewal on both arms" else "not a renewal"} ($detail; window ${LEASE_CARRY_WINDOW_MS / 1000} s)")
        updateState { it.copy(leaseCarried = carried, leaseCarry = detail) }
    }

    /** Build C1-Q (`C1-Q-ruling.md` §2, §7): are BOTH lenses known to hold no texture cache at [now], before this start's
     *  ACQUIRE joins the record? Only by the lapse: every arm's last ACQUIRE attempted is on record and older than
     *  [LEASE_FRESH_AFTER_MS]. A RELEASE is not read here (one the phone's stack took may never reach the lens — the
     *  focused read's F1); a process's first start (no record) and a lens that restarted are not known fresh.
     *  [decideLeaseCarry] reads the same log and errs the other way. */
    private fun leaseKnownFresh(now: Long): Boolean = synchronized(leaseLog) {
        leaseLog.values.all { l -> l.lastAttemptAt.let { it != null && now - it >= LEASE_FRESH_AFTER_MS } }
    }

    private class PendingAck(val flushId: Long, val windowed: Boolean) {
        val done = CompletableDeferred<EvenHubMsg.Ack>()
        /** Registration order (msgId wraps at 249; this never does): the
         *  release rule below compares image pendings by it. */
        var seq = 0L
        /** For a control message that may be RE-SENT (the carrier CREATE): the
         *  answer every copy shares. A copy the firmware ate never gets its own
         *  ack, but if a sibling's arrived nothing was lost (§34). */
        var shared: CompletableDeferred<EvenHubMsg.Ack>? = null
    }

    /** msgId -> pending. Written under [wire], completed by the notify thread. */
    private val pendingAcks = ConcurrentHashMap<Int, PendingAck>()
    private var pendingSeq = 0L        // wire-mutex-confined, like the msgId counter

    /** §47: a settings WRITE awaiting its `09-00` answer, by msgId. The
     *  firmware answers sid-0x09 requests in order on the RIGHT arm, so a
     *  later answer (a device-info READ's, 60 s apart at most) releases an
     *  earlier write as lost — the §34 rule, on the control lane. */
    private class PendingSettings(val payload: ByteArray, val label: String, val retry: Int, val seq: Long)
    private val pendingSettings = ConcurrentHashMap<Int, PendingSettings>()
    /** Issue order of EVERY sid-0x09 request this session, by msgId (reads
     *  included) — what "sent after it" means for the release rule. */
    private val settingsSeqByMsgId = ConcurrentHashMap<Int, Long>()
    private var settingsSeq = 0L       // wire-mutex-confined

    /** msgId -> when it was released as lost, so a late ack for it is named as
     *  late (the rule fired early) rather than "unknown". Cleared per session. */
    private val recentlyReleased = ConcurrentHashMap<Int, Long>()

    /**
     * 🔴 A LATER image fragment's ack releases every EARLIER image pending as
     * lost (2026-09-05, `HANDOFF.md` §34 — measured in §33.4: 49 lost acks
     * in five days on the phone path, each holding a window slot for a whole
     * msgId cycle of 249 messages, and twice the whole window until the
     * display sat frozen for 25 and 48 s). Image fragments go out in order on
     * one arm and the firmware completes them in order, so an ack for a
     * fragment registered AFTER a still-pending one means the earlier ack is
     * not coming. The reference implementations slide their window forward
     * through missed acks the same way (`overview.md` §5, g2-kit and
     * Faceclaw). What "lost" does: the permit comes back now; a flush whose
     * FINAL fragment it was completes as failed with a named reason, and the
     * compositor's lost-flush path re-sends from the truth (cells marked
     * unknown); a non-final fragment's pending has nothing to complete — the
     * flush's final ack still decides it. Control-lane pendings (the other
     * arm, another link) are never compared. A late ack that does arrive is
     * reported as such, so a rule firing early shows up in the journal.
     */
    private fun releaseEarlierImagePendings(laterId: Int, laterSeq: Long) {
        // a snapshot through toArray (ArrayList's copy): Kotlin's toList() reads size() first and then
        // the iterator, and an entry the notify thread removes in between throws NoSuchElementException
        // (seen in ShellKeeperTest's sweep, 2026-09-15 review)
        for ((id, p) in ArrayList(pendingAcks.entries)) {
            if (!p.windowed || p.seq >= laterSeq) continue
            if (!pendingAcks.remove(id, p)) continue
            window.release()
            updateState { it.copy(inFlight = WINDOW - window.availablePermits) }
            val now = nowMs()
            recentlyReleased.entries.removeIf { now - it.value > RELEASED_MEMORY_MS }
            recentlyReleased[id] = now
            Log.e(name, "msgId $id: ack LOST — msgId $laterId, sent after it, acked first; slot released" +
                (if (p.flushId >= 0) ", flush ${p.flushId} fails and is re-sent" else ""))
            emitFault("ack", "msgId $id ack lost — msgId $laterId (sent after it) acked first; slot released")
            p.done.completeExceptionally(LintError("ack for msgId $id lost — msgId $laterId, sent after it, acked first"))
        }
    }

    private val capabilityChannel = Channel<String>(Channel.CONFLATED)

    /** The prelude rendezvous: the ack ("ok"), or the session-end marker. Only
     *  open while [awaitingPrelude]; [preludeMsgId] is stamped by the control
     *  lane under the wire mutex BEFORE the request is written, so the ack can
     *  never arrive before the id it must match is known. */
    private val preludeChannel = Channel<String>(Channel.CONFLATED)
    @Volatile private var awaitingPrelude = false
    @Volatile private var preludeMsgId = -1
    private val reassemblers = mapOf(
        Arm.LEFT to AaFrame.Reassembler { Log.w(name, "L: $it") },
        Arm.RIGHT to AaFrame.Reassembler { Log.w(name, "R: $it") },
    )

    // ------------------------------------------------------------------ wire seam
    /** Write one AA packet to [arm]. Callers hold [wire]; implementations need
     *  no ordering of their own. */
    protected abstract suspend fun writeArm(arm: Arm, packet: ByteArray)

    /** Bring the physical link up; notifications must then reach [onNotifyPacket]. */
    protected abstract suspend fun connectLink()

    protected abstract suspend fun disconnectLink()

    /** Called on each maintenance tick — subclasses report lease/link extras. */
    protected open fun onMaintenanceTick() {}

    /** Hook awaiting/modeling one image message's ack round trip — runs in the
     *  async completion path, AFTER the final fragment ack arrives (or, for the
     *  sim, models the arrival delay itself). */
    protected open suspend fun onImageDelivered() {}

    protected open val instant: Boolean = false

    protected open fun nowMs(): Long = System.currentTimeMillis()

    /** When an event this transport emits was built (its `atMs`, which the journal writes as the line's `t` and the local
     *  rules read as the report's time): the system clock, which the shell's journal reads too. A test rig whose shell
     *  reads a stepped clock sets this to that clock, so one rig has one clock; [nowMs] stays the transport's own. */
    @Volatile internal var eventClock: () -> Long = System::currentTimeMillis

    /** When the glasses last said anything at all (any packet, either arm)
     *  — the watchdog's liveness signal (§40). */
    @Volatile private var lastInboundAtMs = 0L

    /** Subclasses feed every notification packet here. Thread-safe. */
    protected fun onNotifyPacket(arm: Arm, packet: ByteArray) {
        lastInboundAtMs = nowMs()
        val frame = synchronized(reassemblers) { reassemblers.getValue(arm).offer(packet) } ?: return
        // 0.64 R2 (the review's RG-2): one net around the router. A handler that throws used to leave
        // through the notify callback — on the phone into the BLE library, which writes it to logcat
        // alone; on the PC into `BlueZLink`'s Failure event. `Exception`, never `Throwable`: an `Error`
        // still surfaces where it is thrown. The reassembler has already reset its buffer for this frame.
        try {
            routeFrame(arm, frame)
        } catch (e: Exception) {
            noteRouteFailed(arm, frame, e)
        }
    }

    private fun routeFrame(arm: Arm, frame: AaFrame.Frame) {
        when (frame.sid) {
            EvenHubMsg.SID -> when (frame.flag) {
                EvenHubMsg.FLAG_ACK -> {
                    val ack = EvenHubMsg.parseAck(frame.payload)
                    if (ack == null) {
                        // NO SILENT FAILURES: an unparseable ack means a pending
                        // message may now wait forever — say so.
                        Log.e(name, "unparseable e0 ack (${frame.payload.size} B) — a message may stall")
                        emitFault("ack", "unparseable ack payload")
                        return
                    }
                    val pending = pendingAcks.remove(ack.msgId)
                    if (pending == null) {
                        val releasedAt = recentlyReleased.remove(ack.msgId)
                        if (releasedAt != null) {
                            // the rule above fired early for this one: the
                            // ack came, out of order or late. Bytes were spent
                            // re-sending; the pixels are right either way.
                            Log.w(name, "LATE ack for msgId ${ack.msgId}, ${nowMs() - releasedAt} ms after it was released as lost")
                            emitFault("ack", "late ack for msgId ${ack.msgId} (${nowMs() - releasedAt} ms after release) — acks arrived out of order")
                        } else {
                            Log.w(name, "ack for unknown msgId ${ack.msgId} (late or duplicate)")
                        }
                        return
                    }
                    if (pending.windowed) {
                        window.release()
                        lastImageAckAtMs = nowMs()
                        stallReported = false
                        updateState { it.copy(inFlight = WINDOW - window.availablePermits) }
                        releaseEarlierImagePendings(ack.msgId, pending.seq)
                    }
                    if (ack.errorCode != null && !pending.done.isCompleted) {
                        emitFault("imgres", "${ack.statusText} (${ack.errorCode}) on msgId ${ack.msgId}")
                    }
                    pending.done.complete(ack)
                }
                EvenHubMsg.FLAG_EVENT -> routeEvent(frame.payload)
                EvenHubMsg.FLAG_ABORT ->
                    emitFault("abort", "e0-02 reassembly abort from glasses")
                // 0.64: an EvenHub frame under a flag this router has no branch for was dropped with no line
                else -> noteUnhandled(UNHANDLED_FLAG_KEY or frame.flag, arm, frame)
            }
            LaunchMsg.SID -> {
                val hex = frame.payload.joinToString("") { "%02x".format(it) }
                if (!awaitingPrelude) {
                    Log.i(name, "sid-0x01 frame outside the prelude wait (flag 0x%02x): %s".format(frame.flag, hex))
                    return
                }
                val id = LaunchMsg.msgIdOf(frame.payload)
                if (LaunchMsg.isEvent(frame.flag)) {
                    // the reference resolves acks only on non-event flags; a
                    // matching id under an event flag would mean the flag
                    // assumption (graded U) is wrong — say so at first light
                    Log.w(name, "sid-0x01 EVENT frame during the prelude wait (flag 0x%02x, msgId %s, pending %d): %s"
                        .format(frame.flag, id, preludeMsgId, hex))
                    return
                }
                if (id == preludeMsgId) preludeChannel.trySend("ok")
                else Log.w(name, "sid-0x01 response for msgId $id while waiting for $preludeMsgId — ignored (flag 0x%02x): %s"
                    .format(frame.flag, hex))
            }
            SettingsMsg.SID -> {
                // The firmware's Silent Mode (§36): a device-initiated push
                // says it changed; a READ response says what it restored.
                // Parsed before everything else — while it is on, every image
                // is refused, and the shell must know before it sends one.
                SettingsMsg.parseSilentModePush(frame.payload)?.let { on -> noteSilent(on, "pushed"); return }
                // FIRMWARE.md §3: a Damage build's presented notify (field 113, F1.3) — one
                // per panel transfer while the flag is armed: a journal record, never a note
                DamageMsg.parsePresented(frame.payload)?.let { p ->
                    if (!_events.tryEmit(TransportEvent.Presented(p.seq, p.workerUs, p.copyUs, p.transferUs, p.path, atMs = eventClock())))
                        Log.w(name, "presented event dropped (buffer full): seq ${p.seq}")
                    return
                }
                // build C1 (`FIRMWARE.md` §5.8): a motion notify (field 114), RIGHT only — a journal note per body, the
                // END CRC compared with the mirror's, the area-unknown window told
                DamageMsg.parseMotion(frame.payload)?.let { m -> onMotionNotify(arm, m); return }
                // build C2 (`FIRMWARE.md` §6.5): a report of a matched gesture (field 115), RIGHT only — to the shell in
                // arrival order, beside the e0-01 events this same thread emits (P2)
                DamageMsg.parseApplied(frame.payload)?.let { a -> onAppliedNotify(arm, a); return }
                // FIRMWARE.md §3: a Damage build's telemetry record (commandId 3, field 111)
                DamageMsg.parseTelemetry(frame.payload)?.let { t ->
                    // R2 (RG-5): RIGHT answers every control request twice (`HANDOFF.md` §59) — the second
                    // copy of an id is neither logged nor journaled; the first such copy of a session is one
                    // note. Only the lines: what follows (the uptime, the waiters) runs for both copies as before.
                    val second = if (arm == Arm.RIGHT) secondCopyOf(t.requestId) else null
                    if (second == null) {
                        Log.i(name, "glass telemetry from $arm: ${t.describe()}")
                        emitNote("glass", "${arm.name.first()} ${t.describe()}")
                    } else if (second.second) {
                        val text = "R a second copy of reply id ${t.requestId}, ${second.first} ms after the first — RIGHT answers " +
                            "each request twice (HANDOFF §59); this session's second copies are not journaled from here"
                        Log.i(name, "glass $text")
                        emitNote("glass", text)
                    }
                    // Only RIGHT can answer (`FIRMWARE.md` §3, `CLAIMS.md`: the left lens's stock
                    // senders refuse), and the hold-back rule, the reset check and the carry
                    // decision all read these as RIGHT's. A record arriving on LEFT is therefore
                    // not a second opinion, it is a fact about the build we do not have — and
                    // feeding it to `noteUptime` would make the uptime alternate between two
                    // lenses' clocks, silently (2026-09-16 review).
                    if (arm != Arm.RIGHT) {
                        emitNote("glass", "a telemetry record arrived on LEFT, which cannot send — ignored")
                        return
                    }
                    t.uptimeMs?.let { noteUptime(it) }
                    t.motionSeq?.let { noteMotionGaps(it) }
                    t.stackFree?.let { noteStackFree(it) }
                    zwriteJudge(t)
                    cacheBusyJudge(t)
                    // build C2-FA (decisions AG.4): field 39 and a refusal go to the shell once per read, not once per copy
                    // (each copy was a `local` note and a pump); id 0's copies — op 5's and the FLAGS_SET replies, the start
                    // and the hand probes — are not told apart by their id and still go twice
                    if (second == null) bindTelemetry(t)
                    t.requestId?.let { id ->
                        // a FLAGS_SET reply (id 0) is taken only when it answers the set being armed:
                        // RIGHT answers every control request twice (2026-09-15 12:54, `HANDOFF.md`
                        // §59), and the second copy of the previous reply used to complete the next
                        // set's waiter with the previous flags — a false "refused" fault
                        val w = telemetryWaiters[id.toInt()]
                        // id 0 is the echo of FLAGS_SET and of op 5; `cacheSizePending` says which
                        // one is outstanding (they never overlap — the start asks for the size,
                        // then arms), so each takes only a record that answers IT
                        val answers = id != 0L || (if (cacheSizePending != null) cacheSizeReplyAnswers(t) else flagsReplyAnswers(t))
                        if (w != null && answers) { telemetryWaiters.remove(id.toInt(), w); w.complete(t) }
                    }
                    return
                }
                // build C2-FA (decisions AG.4): a 114 or 115 (or a 111, a 113) whose body does not parse is journaled and
                // counted — it fell to the capability gate's "outside the gate" debug line below before, lost with no record
                for ((field, kind) in UNPARSED_BODIES) DamageMsg.unparsedBody(frame.payload, field)?.let { why ->
                    val n = unparsedBodies.incrementAndGet()
                    val text = "a $field body from $arm does not parse ($why) — dropped, $n in this run: ${hexWhole(frame.payload)}"
                    Log.w(name, text)
                    emitNote(kind, text)
                    return
                }
                // §47: an answer to one of OUR sid-0x09 requests (a READ's or
                // a WRITE's cmdId, never a device-initiated message's) — the
                // write it answers is done, and any write sent before it and
                // still unanswered is lost (re-sent once). Before the
                // capability gate's early return below, which must not hide it.
                if (frame.flag == SettingsMsg.FLAG_RESPONSE &&
                    Pb.varintField(frame.payload, 1)?.toInt() in setOf(1, 2))
                    Pb.varintField(frame.payload, 2)?.let { onSettingsResponse(it.toInt()) }
                // What this line does: a READ sets the state on a field-14 value above 0 and clears
                // it ONLY on an explicit 0; a block without the field calls nothing. Whether this
                // firmware sends the zero at all is unread (`SettingsMsg.parseSilentRestored`) —
                // `noteDeviceInfo` below journals the field's presence so the journal can say.
                SettingsMsg.parseSilentRestored(frame.payload)?.let { on -> noteSilent(on, "read") }
                // Battery rides EVERY device-info response (payload f4.12/13 —
                // G2CC §10, capture-confirmed), the capability-gate answer and
                // the periodic poll alike: parse it before any gate check.
                // R2 (RG-4): a value outside 0–100 is no level — no reading, said once per session
                SettingsMsg.parseBatteryRaw(frame.payload)?.let { (raw, chg) ->
                    if (raw in 0L..100L) emitBattery(glassesPct = raw.toInt(), glassesCharging = chg)
                    else noteNotALevel(0, "glasses: device-info field 12 = $raw", arm, frame)
                }
                // 0.64: the same block's field 10 (the stock wear-detection switch, g2-kit
                // gen/g2_setting_pb.ts) and which fields it carried at all — read, journaled, acted on by nothing.
                // R2 (RG-1): with the frame it came in — a READ's answer and an unasked frame are said apart.
                // The block parsed, so the body is protobuf and the command's read cannot throw.
                SettingsMsg.parseDeviceInfo(frame.payload)?.let {
                    noteDeviceInfo(it, frame.flag, Pb.varintField(frame.payload, 1), inGate = awaitingCapability)
                }
                if (!awaitingCapability) {
                    Log.d(name, "settings frame outside the capability gate ignored")
                    return
                }
                val cap = SettingsMsg.parseCapability(frame.payload)
                if (cap != null) {
                    // FIRMWARE.md §0: the READ answer that carries field 100 is the
                    // one that says whether this is a Damage build (field 110) — read
                    // both from that frame, so no other settings frame arriving
                    // inside the gate window can reset the answer
                    damageCaps = DamageMsg.parseCaps(frame.payload)
                    capabilityChannel.trySend(cap)
                } else if (frame.flag == SettingsMsg.FLAG_RESPONSE) {
                    // A settings response WITHOUT the EVENCFW field IS the answer
                    // (stock firmware): forward emptiness so the gate refuses
                    // loudly instead of hanging in silence.
                    damageCaps = null
                    capabilityChannel.trySend("")
                }
            }
            LoggerMsg.SID -> onLoggerFrame(arm, frame.payload)
            RingMsg.SID -> {
                // The ring data relay. Whether the glasses push RingRawData
                // unprompted is an open probe (archive/CAPABILITIES.md §3) — read what
                // arrives, log what does not parse, request nothing.
                val raw = RingMsg.parseBatteryRaw(frame.payload)
                if (raw == null) Log.i(name, "sid-0x91 ring relay without rawData battery: " +
                    frame.payload.take(24).joinToString("") { "%02x".format(it) })
                else if (raw in 0L..100L) emitBattery(ringPct = raw.toInt())
                else noteNotALevel(1, "ring: relay field 1 = $raw", arm, frame)    // R2 (RG-4), as the glasses' level
            }
            // 0.64 (`HANDOFF.md` §75.4): the three reads of rest mode's build 1. Journaled; nothing acts on them.
            WearMsg.SID -> onWearFrame(arm, frame)
            CaseMsg.SID -> onCaseFrame(arm, frame)
            // ...and a service this router has no branch for was dropped with no line: named once per session
            else -> {
                // package G (G-design §1, the journal-only cue read): service 0x0d is unread; one of its frames came
                // on 2026-11-12 before the CREATE's answer at the exit from Silent Mode, and the once-per-session line
                // below hid the rest. While the state says Silent Mode every one is journaled. Nothing acts on it.
                if (frame.sid == SID_UNREAD_0D && _state.value.glassesSilent) {
                    val text = "sid 0x0d from ${arm.name.first()}, flag 0x%02x, ${frame.payload.size} B, while the state says Silent Mode: "
                        .format(frame.flag) + hex(frame.payload) + " — journal only; nothing acts on it"
                    Log.i(name, "cue: $text")
                    emitNote("cue", text)
                }
                noteUnhandled(frame.sid, arm, frame)
            }
        }
    }

    /** Package G (G-design §1, the journal-only cue read): whether field 14 was in the last device-info block of
     *  this session that was NOT a READ's answer; null = none yet. Cleared at [start]. The two arms' notify threads
     *  may write at once (one change said twice is harmless). Nothing keys on it but the note. */
    @Volatile private var lastUnaskedSilentField: Boolean? = null

    /** An unasked device-info block (an `09-01` — 2026-11-12 14:17:05: one without field 14 came after the exit and
     *  no push did) whose field-14 presence differs from the last such block's, while the state says Silent Mode: one
     *  `cue` note. Journal only — it decides whether a second wake cue would be safe; nothing acts on it. */
    private fun noteUnaskedWhileSilent(info: SettingsMsg.DeviceInfo, frameName: String) {
        val present = info.silentRestored != null
        val last = lastUnaskedSilentField
        lastUnaskedSilentField = present
        if (last == present || !_state.value.glassesSilent) return
        val was = when (last) { null -> "the session's first such block"; true -> "it was present in the last"; false -> "it was absent from the last" }
        val text = "an unasked $frameName block while the state says Silent Mode: field 14 " +
            (info.silentRestored?.let { "present = $it" } ?: "absent") + " ($was) — journal only; nothing acts on it"
        Log.i(name, "cue: $text")
        emitNote("cue", text)
    }

    // ------------------------------------------------------------------ 0.64: wear, case, unknown services
    /** A frame's bytes for a `Log` line or a per-frame note: whole up to [UNHANDLED_HEX_MAX] (every wear and
     *  case frame is a few bytes), and past that the first [UNHANDLED_HEX_MAX] with the cut and the size
     *  said — a cut is never passed off as the frame. */
    private fun hex(b: ByteArray): String =
        if (b.size <= UNHANDLED_HEX_MAX) b.joinToString("") { "%02x".format(it) }
        else b.asList().subList(0, UNHANDLED_HEX_MAX).joinToString("") { "%02x".format(it) } + "… (the first $UNHANDLED_HEX_MAX of ${b.size} B)"

    /** R2 (item 7, the lead's ruling): every byte, for the journal note of a said-once frame — bounded by
     *  construction (one per key per session), and exactly the frames nobody can describe in advance. The
     *  `Log` line beside it keeps [hex]: the ring is 4,000 lines held in memory. */
    private fun hexWhole(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    /** A per-frame note's bytes (a wear report, a parsed case frame): bounded as [hex], except that the
     *  session's FIRST frame of that [kind] past the bound is written whole, through the said-once set. */
    private fun hexPerFrame(kind: Int, b: ByteArray): String =
        if (b.size > UNHANDLED_HEX_MAX && unhandledSaid.add(UNHANDLED_LONG_KEY or kind))
            hexWhole(b) + " (all ${b.size} B: the session's first frame past $UNHANDLED_HEX_MAX B is written whole)"
        else hex(b)

    /** What was said once this session, by key: a service with no handler ([noteUnhandled]: the service id,
     *  or [UNHANDLED_FLAG_KEY] with the flag for an EvenHub frame), a service-0x10 command that is not a wear
     *  event ([UNHANDLED_WEAR_KEY] with the command id), a service-0x81 frame that is not protobuf
     *  ([UNHANDLED_CASE_KEY]), a frame whose handler threw ([UNHANDLED_THREW_KEY] with the service id), a battery value that is no level
     *  ([UNHANDLED_LEVEL_KEY] with the source), a per-frame note's first frame past the bound
     *  ([UNHANDLED_LONG_KEY] with the kind). Ints, so a frame that was already named costs one set lookup and no
     *  formatting. Cleared at [start]: a new session makes each news once more. Both arms' notify threads
     *  may add at once; `add` decides. */
    private val unhandledSaid: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    /** A frame on a service (or under an EvenHub flag) with no handler: one `sid` note per [key] per session,
     *  with the arm, the flag, the size and every byte (R2, item 7); the `Log` line beside it prints the first
     *  [UNHANDLED_HEX_MAX] bytes with the size. */
    private fun noteUnhandled(key: Int, arm: Arm, frame: AaFrame.Frame) {
        if (!unhandledSaid.add(key)) return
        val what = if (key and UNHANDLED_FLAG_KEY != 0) "0xe0/flag 0x%02x".format(frame.flag) else "0x%02x".format(frame.sid)
        val head = "$what from ${arm.name.first()}, flag 0x%02x, ${frame.payload.size} B: ".format(frame.flag)
        val tail = " — no handler; said once per session"
        Log.w(name, "sid " + head + hex(frame.payload) + tail)
        emitNote("sid", head + hexWhole(frame.payload) + tail)
    }

    /** R2 (RG-5): the last [TELEMETRY_IDS_KEPT] non-zero request ids of RIGHT's telemetry records this session,
     *  each with the time its first copy was routed; [telemetrySecondCopySaid] once the session's first second
     *  copy is said. Both guarded by the deque's monitor (the two arms' notify threads, the model's delayed
     *  copy). Cleared at [start]. Eight, not one: the next request goes out as soon as the first copy answers,
     *  and the first one's second copy can come after it (A, B, A′, B′ — the copies are up to ~144 ms apart
     *  on glass). */
    private val telemetryIdsSeen = ArrayDeque<Pair<Long, Long>>()
    private var telemetrySecondCopySaid = false
    /** Build C2-FA (decisions AG.4): Damage bodies ([UNPARSED_BODIES]) that did not parse, this run — the count each note
     *  carries. */
    private val unparsedBodies = java.util.concurrent.atomic.AtomicInteger()

    /** Null when [id]'s record is to be logged and journaled (id 0 — the FLAGS ops' shared echo — absent, or
     *  not among the last eight: it is then recorded); otherwise the gap in ms since its first copy and
     *  whether this is the session's first second copy. A second copy takes its id out, so a third is news. */
    private fun secondCopyOf(id: Long?): Pair<Long, Boolean>? {
        if (id == null || id == 0L) return null
        val now = nowMs()
        synchronized(telemetryIdsSeen) {
            val i = telemetryIdsSeen.indexOfFirst { it.first == id }
            if (i < 0) {
                if (telemetryIdsSeen.size >= TELEMETRY_IDS_KEPT) telemetryIdsSeen.removeFirst()
                telemetryIdsSeen.addLast(id to now)
                return null
            }
            val first = telemetryIdsSeen.removeAt(i).second
            val sayIt = !telemetrySecondCopySaid
            telemetrySecondCopySaid = true
            return (now - first) to sayIt
        }
    }

    /** 0.64 R2 (RG-4): a battery value outside 0–100 took no reading; said once per session per [source]
     *  (0 the glasses' device-info block, 1 the ring's relay) with the value as the glasses wrote it. */
    private fun noteNotALevel(source: Int, what: String, arm: Arm, frame: AaFrame.Frame) {
        if (!unhandledSaid.add(UNHANDLED_LEVEL_KEY or source)) return
        val text = "$what — not a level, not taken (${arm.name.first()} %02x-%02x; said once per session)".format(frame.sid, frame.flag)
        Log.w(name, "battery: $text")
        emitNote("battery", text)
    }

    /** A handler threw on [frame] (0.64 R2, RG-2): the frame is dropped. The first time per service per
     *  session it is an ERROR line (on the phone that is also a notification) and one `sid` note naming
     *  the exception and its top frame; after that one WARN line per frame — every one is in the log, and
     *  a frame the glasses repeat is not a notification a minute. What a handler half way through leaves
     *  is the handler's: the reassembler has reset, nothing here completes or releases a waiter. */
    private fun noteRouteFailed(arm: Arm, frame: AaFrame.Frame, e: Exception) {
        val what = "0x%02x from ${arm.name.first()}, flag 0x%02x, ${frame.payload.size} B".format(frame.sid, frame.flag)
        val why = "${e::class.simpleName}: ${e.message}" + (e.stackTrace.firstOrNull()?.let { " (at $it)" } ?: "")
        if (!unhandledSaid.add(UNHANDLED_THREW_KEY or (frame.sid and 0xFF))) {
            Log.w(name, "sid $what: the handler threw $why — dropped (said this session)")
            return
        }
        val tail = " — the handler threw $why; dropped, said once per service per session"
        Log.e(name, "sid $what: ${hex(frame.payload)}$tail")
        emitNote("sid", "$what: ${hexWhole(frame.payload)}$tail")
    }

    /** Service 0x10 ([WearMsg]): a wear event becomes state ([LinkState.worn]), a [TransportEvent.Wear] and
     *  one `wear` note carrying the arm, the flag and the bytes — which arm and flag the fork's sender uses
     *  on our wire is unread, so the note is the reading. Recognised by service and shape, never by the
     *  flag. Any other frame on the service (the schema also has CONFIG and HEARTBEAT) is named once per
     *  command id per session. */
    private fun onWearFrame(arm: Arm, frame: AaFrame.Frame) {
        val a = arm.name.first()
        val worn = WearMsg.parse(frame.payload)
        if (worn == null) {
            val cmd = WearMsg.commandId(frame.payload)
            if (!unhandledSaid.add(UNHANDLED_WEAR_KEY or ((cmd ?: 0xFF) and 0xFF))) return
            val head = "$a service 0x10 frame that is not a wear event (command ${cmd ?: "-"}, flag 0x%02x, ${frame.payload.size} B): ".format(frame.flag)
            val tail = " — said once per command per session"
            Log.i(name, "wear: " + head + hex(frame.payload) + tail)
            emitNote("wear", head + hexWhole(frame.payload) + tail)
            return
        }
        var first = false
        var changed = false
        synchronized(stateLock) {                        // one read decides both
            val was = _state.value.worn
            first = was == null
            changed = was != worn
            if (changed) _state.value = _state.value.copy(worn = worn)
        }
        val state = if (worn) "worn" else "not worn"
        val head = "$a " + (when { first -> "first report: $state"; changed -> "now $state"; else -> "$state again" }) +
            " (flag 0x%02x, ".format(frame.flag)
        Log.i(name, "wear: " + head + hex(frame.payload) + ")")
        emitNote("wear", head + hexPerFrame(LONG_WEAR_REPORT, frame.payload) + ")")
        if (!_events.tryEmit(TransportEvent.Wear(worn, first))) Log.e(name, "Wear event DROPPED (buffer full)")
    }

    /** Service 0x81 ([CaseMsg]): one `case` note per frame — whether the glasses push these unasked on our
     *  base, and how often, is what the journal is being asked. `-` stands for a field the frame did not
     *  carry. A frame that is not protobuf is named once per session. */
    private fun onCaseFrame(arm: Arm, frame: AaFrame.Frame) {
        val a = arm.name.first()
        val info = CaseMsg.parse(frame.payload)
        if (info == null) {
            if (!unhandledSaid.add(UNHANDLED_CASE_KEY)) return
            val head = "$a flag 0x%02x, ${frame.payload.size} B did not parse: ".format(frame.flag)
            val tail = " — said once per session"
            Log.w(name, "case: " + head + hex(frame.payload) + tail)
            emitNote("case", head + hexWhole(frame.payload) + tail)
            return
        }
        fun v(x: Int?) = x?.toString() ?: "-"
        val head = "$a flag 0x%02x: ".format(frame.flag) +
            (if (info.hasInfo) "level ${v(info.soc)}%, charging ${v(info.charge)}, lid ${v(info.lid)}, in case ${v(info.inCase)}, error ${v(info.error)} "
             else "no case info ") + "(cmd ${v(info.cmd)}, "
        Log.i(name, "case: " + head + hex(frame.payload) + ")")
        emitNote("case", head + hexPerFrame(LONG_CASE_FRAME, frame.payload) + ")")
        if (info.hasInfo && info.inCase == 1) bindCaseIn(nowMs())        // build C2 (§6.8): the case-in stage 4's hold-back reads
    }

    /** What a device-info block said, as the journal has it: field 10's value, whether field 14 was there
     *  and which fields were present (the shape). */
    private data class DeviceInfoSaid(val wearSwitch: Long?, val silentPresent: Boolean, val fields: List<Int>)
    /** The shape a READ's answer last said this session; null = nothing said yet. */
    @Volatile private var deviceInfoSaid: DeviceInfoSaid? = null
    /** R2 (RG-1): the (flag, command, shape) of each other block-bearing frame said this session, at most
     *  [DEVICE_INFO_SHAPES_MAX]; [deviceInfoShapesCapped] once the one line for the rest is written. Both
     *  guarded by the set's monitor — the two arms' notify threads and the model's lane can route at once.
     *  Cleared at [start]. */
    private val deviceInfoShapesSaid = HashSet<Triple<Int, Long?, DeviceInfoSaid>>()
    private var deviceInfoShapesCapped = false

    /** A device-info block (root field 4 of a sid-0x09 frame), said with the frame it came in.
     *  - A READ's answer (flag 0x00, command 2 — the poll's, and the start's when the capability READ carries
     *    the block): [LinkState.wearSwitch] follows its field 10, and its note is said when its shape differs
     *    from the last one said — so a change of field 10's reading or of field 14's PRESENCE inside one
     *    session is said again (a sleep and a wake show whether a READ carries the Silent Mode zero), never
     *    every minute. Bounded by our own READ cadence and by real changes.
     *  - Any other frame (an unasked `09-01` — measured on glass, a level change 33 s apart under a 60 s poll —
     *    or another command's answer): said once per (flag, command, shape) per session, at most
     *    [DEVICE_INFO_SHAPES_MAX], then one line; it moves no state, so a frame from another encoder cannot
     *    stand in for the READ's reading, and the two sources never take turns at one note.
     *  Nothing keys on the notes. */
    private fun noteDeviceInfo(info: SettingsMsg.DeviceInfo, flag: Int, cmd: Long?, inGate: Boolean) {
        val read = flag == SettingsMsg.FLAG_RESPONSE && cmd == 2L
        val sw = info.wearSwitch?.let { it > 0L }
        val key = DeviceInfoSaid(info.wearSwitch, info.silentRestored != null, info.fields)
        val frameName = "09-%02x cmd ${cmd ?: "-"}".format(flag)
        val from = if (read) frameName + (if (inGate) ", the start's READ" else "")
            else "$frameName, not a READ's answer — said once per shape per session"
        if (read) {
            updateState { it.copy(wearSwitch = sw) }
            if (deviceInfoSaid == key) return      // a doubled note on a race between two frames is harmless
            deviceInfoSaid = key
        } else {
            if (flag != SettingsMsg.FLAG_RESPONSE) noteUnaskedWhileSilent(info, frameName)   // package G: an unasked frame, before the once-per-shape rule
            val capLine = synchronized(deviceInfoShapesSaid) {
                if (Triple(flag, cmd, key) in deviceInfoShapesSaid) return
                if (deviceInfoShapesSaid.size < DEVICE_INFO_SHAPES_MAX) { deviceInfoShapesSaid.add(Triple(flag, cmd, key)); false }
                else if (deviceInfoShapesCapped) return
                else { deviceInfoShapesCapped = true; true }
            }
            if (capLine) {
                val text = "device-info blocks in more than $DEVICE_INFO_SHAPES_MAX shapes from frames that are not a READ's " +
                    "answer this session (the last: $frameName) — the rest are not listed"
                Log.i(name, "wear: $text")
                emitNote("wear", text)
                return
            }
        }
        val f14 = info.silentRestored?.let { "field 14 present = $it" } ?: "field 14 absent"
        val present = "fields present ${info.fields.joinToString(",")}"
        val text = if (info.wearSwitch != null) "switch ${if (sw == true) "on" else "off"} ($from; device-info field 10 = ${info.wearSwitch}; $f14; $present)"
            else "device-info field 10 absent — the switch is off or the field is not sent ($from; $f14; $present)"
        Log.i(name, "wear: $text")
        emitNote("wear", text)
    }

    /** §47: the firmware answered msgId [id] on sid 0x09. Completes the
     *  write under it, if one waits, and releases every write issued BEFORE
     *  it that is still waiting — the firmware answers in order, so those
     *  answers are not coming. A released write is re-sent once; a second
     *  loss is a fault the wearer sees (the glasses then hold their own
     *  value for that setting). */
    private fun onSettingsResponse(id: Int) {
        val answered = pendingSettings.remove(id)
        if (answered != null) Log.i(name, "settings write '${answered.label}' msgId $id answered" +
            (if (answered.retry > 0) " (the re-send)" else ""))
        val seq = settingsSeqByMsgId[id] ?: return
        for ((pid, p) in ArrayList(pendingSettings.entries)) {
            if (p.seq >= seq || !pendingSettings.remove(pid, p)) continue
            if (p.retry == 0) {
                val text = "settings write '${p.label}' msgId $pid not answered before msgId $id (sent after it) was — re-sent once"
                Log.w(name, text)
                emitNote("control", text)
                if (!controlQueue.trySend(CtlWork.Settings(sessionEpoch.get(), p.payload,
                        ackWanted = true, label = p.label, retry = p.retry + 1)).isSuccess)
                    Log.e(name, "re-send of '${p.label}' could not be queued")
            } else {
                val text = "'${p.label}' write lost twice (msgId $pid, after a re-send) — the glasses may hold their own ${p.label}"
                Log.e(name, text)
                emitFault("settings", text)
            }
        }
    }

    private var lastLoggedGlassesPct = -1
    private var lastLoggedCharging: Boolean? = null
    private var lastLoggedRingPct = -1

    private fun emitBattery(glassesPct: Int? = null, glassesCharging: Boolean? = null, ringPct: Int? = null) {
        // log CHANGES (the 60 s poll would otherwise repeat one line forever):
        // the first-light lesson — a telemetry path you cannot observe in the
        // log is undiagnosable when the cell stays blank.
        // 0.64: a change of the CHARGING flag at an unchanged level is a change too — the event went
        // out for every reading and the journal kept level changes only, so the moment the pair went on
        // or came off the charger left no note, and the low-battery latch opens on exactly that reading
        val charging = glassesCharging == true
        if (glassesPct != null && (glassesPct != lastLoggedGlassesPct || charging != lastLoggedCharging)) {
            lastLoggedGlassesPct = glassesPct
            lastLoggedCharging = charging
            Log.i(name, "battery: glasses $glassesPct%${if (glassesCharging == true) " (charging)" else ""}")
            // §49 (FORK.md M0.6): the journal keeps every change, so a day's
            // drain can be read from /journal — /log's tail holds under a day
            emitNote("battery", "glasses $glassesPct%${if (glassesCharging == true) " charging" else ""}")
        }
        if (ringPct != null && ringPct != lastLoggedRingPct) {
            lastLoggedRingPct = ringPct
            Log.i(name, "battery: ring $ringPct% (sid-0x91 relay)")
        }
        if (!_events.tryEmit(TransportEvent.Battery(glassesPct, glassesCharging, ringPct, atMs = eventClock()))) {
            Log.w(name, "battery event dropped (buffer full): g=$glassesPct r=$ringPct")
        }
    }

    private fun routeEvent(payload: ByteArray) {
        when (val ev = EvenHubMsg.parseEvent(payload)) {
            is EvenHubMsg.Event.Gesture ->
                if (ev.type == EvenHubMsg.EV_FOREGROUND_ENTER || ev.type == EvenHubMsg.EV_FOREGROUND_EXIT ||
                    ev.type == EvenHubMsg.EV_SYSTEM_EXIT) {
                    // The firmware's SYSTEM events are facts about the app
                    // slot, not gestures (`HANDOFF.md` §37.0): until 2026-09-05
                    // they reached the shell as gesture types and were dropped
                    // there by the ring-only filter, unseen. Faceclaw resets
                    // its layout on the exit events (FaceclawBleCommunicator
                    // .java, the sys-event branch) — the firmware ending the
                    // page — and the phone's journal on the night of §36 could
                    // not say whether Silent Mode sent them. Journaled now;
                    // nothing is keyed on them until the journal has shown
                    // when they arrive.
                    val text = "${EvenHubMsg.eventName(ev.type)} (type ${ev.type}, source ${ev.source})"
                    Log.i(name, "system event: $text")
                    emitNote("event", text)
                } else emitInput(ev.type, ev.source)
            is EvenHubMsg.Event.TextEvent -> {
                // On the CFW carrier, ring scroll arrives as Text_ItemEvents on
                // the capture container (G2_BLE_PROTOCOL.md §6.6: "scrollUp/
                // scrollDn @nav" are text-region events; taps are sys events).
                // The wire carries no per-source byte for these (§6.6 note).
                when (ev.type) {
                    EvenHubMsg.EV_SCROLL_TOP, EvenHubMsg.EV_SCROLL_BOTTOM ->
                        emitInput(ev.type, EvenHubMsg.SRC_RING)
                    else -> Log.d(name, "text event ${ev.type} on '${ev.name}' ignored")
                }
            }
            is EvenHubMsg.Event.ListSelect ->
                Log.w(name, "list event on the carrier (container '${ev.name}') — unexpected, ignored")
            null -> Log.w(name, "unparseable e0-01 event (${payload.size} B)")
        }
    }

    private fun emitInput(type: Int, source: Int, injected: Boolean = false) {
        // Log every inbound gesture. At first light (2026-08-30) input did not work
        // and NOTHING in the log could say whether events were arriving and being
        // mishandled or never arriving at all — the two have completely different
        // causes and we could not tell them apart. An input path you cannot observe
        // is a silent failure even when every individual component is loud.
        // A gesture made on this app's own screen (the mirror's taps and drags) is stamped as the ring's so the shell
        // treats it alike; the log says which it was — a drag there gives a notch per touch sample, 17 ms apart, which
        // read as the glasses' own scroll pacing on 2026-11-18 (HANDOFF §88).
        Log.i(name, "input${if (injected) " (from this app's screen)" else ""}: ${EvenHubMsg.eventName(type)} (type $type, source $source)")
        if (!_events.tryEmit(TransportEvent.Input(type, source, injected))) {
            Log.e(name, "input event buffer overflow — a gesture was DROPPED")
        }
    }

    protected fun emitFault(what: String, detail: String) {
        if (!_events.tryEmit(TransportEvent.Fault(what, detail, atMs = eventClock()))) {
            Log.e(name, "FAULT DROPPED (buffer full): $what: $detail")
        }
    }

    /** The glasses' Silent Mode state changed, or was read: state + event,
     *  once per change. */
    private fun noteSilent(on: Boolean, how: String) {
        var changed = false
        synchronized(stateLock) {
            if (_state.value.glassesSilent != on) { _state.value = _state.value.copy(glassesSilent = on); changed = true }
        }
        if (!changed) return
        Log.w(name, "the glasses' Silent Mode is ${if (on) "ON" else "OFF"} ($how)" +
            (if (on) " — the firmware refuses every image while it is" else ""))
        if (!_events.tryEmit(TransportEvent.SilentMode(on))) Log.e(name, "SilentMode event DROPPED (buffer full)")
    }

    /** Whether the renewal loop keeps the lease (§36): dropped on demand while
     *  the shell is asleep — the firmware's Silent Mode, or a rest (0.64). It returns to true in
     *  [start] and nowhere else in the running system ([setLeaseWanted]`(true)` has no caller outside
     *  a test): every wake is a session rebuild. A driver that ADOPTS this session calls no `start()`,
     *  so it can find the lease released — `Shell.startLocked` rebuilds a session its own shell adopts
     *  so (the P4 review's finding 4; a driver claiming through the seam is not covered). Written by
     *  the shell's release coroutine and by `start()`, read by the maintenance loops and the control lane.
     *  P5 item 3 (RH-5): a call of [setLeaseWanted] during a start is refused — `start()` writes this with
     *  `startInProgress`, both under `stateLock`. */
    @Volatile private var leaseWanted = true

    /** Whether the EvenHub page is ours to keep alive (§42): not while the
     *  shell has dropped the lease on purpose, and not while the glasses say
     *  they are silent — the page has ended either way, and every message
     *  into it goes unanswered. [st] is the caller's ONE snapshot of the link
     *  state, when it has already read one for `started` (0.64: two reads of
     *  the flow in one decision could straddle a change). Its readers: the
     *  keepalive, the 30 s carrier refresh, the poll's telemetry read and
     *  (0.64) the watchdog — the renewal loop reads `leaseWanted` alone, and
     *  the 60 s device-info READ runs through every sleep on purpose. */
    private fun pageTrafficWanted(st: LinkState = _state.value): Boolean = leaseWanted && !st.glassesSilent

    override suspend fun setLeaseWanted(wanted: Boolean) {
        // P5 item 3 (review 1b RH-5, its fix 1): a call during a start is a caller of the session before (a sleep's
        // release coroutine that ran late) — taken, it turned the lease off under the start, the lane dropped the
        // start's ACQUIRE and the start still reported the lease held. Nothing legitimate calls this during a start
        // (`Shell.enterSleep` runs on the loop, or on the start path after `start()` returned). The test and the
        // write are one step under `stateLock`, as `start()`'s two writes are.
        val refused: Boolean
        synchronized(stateLock) {
            refused = startInProgress
            if (!refused) {
                if (leaseWanted == wanted) return
                leaseWanted = wanted
            }
        }
        if (refused) {
            val what = if (wanted) "taking the lease back" else "releasing the lease"
            Log.w(name, "$what asked during a start: a caller of the session before — not taken")
            emitNote("control", "$what asked during a start is a caller of the session before: not taken")
            return
        }
        if (!_state.value.started) return
        val written = CompletableDeferred<Unit>()
        controlQueue.trySend(CtlWork.Lease(sessionEpoch.get(),
            if (wanted) SettingsMsg.OP_FB_ACQUIRE else SettingsMsg.OP_FB_RELEASE, written))
        awaitReleaseWrite(written, if (wanted) "on wake" else "while the shell is asleep")
        if (wanted) setLease(true, "FB lease taken back — the shell is awake")
        else setLease(false, "FB lease released on purpose — the shell is asleep, stock owns the display")
    }

    /**
     * The deliberate session end (`HANDOFF.md` §37.0, G2CC's recovery path):
     * quiet the link observers FIRST — `running` false is what makes the
     * subclasses' disconnect callbacks read the coming disconnect as ours
     * (the phone's observer checks `linkUp`, BlueZ's checks `running`), so
     * the link end is reported exactly once, below — then end the link, then
     * sweep and surface it the way a lost link is (`onLinkDown`): the keeper's
     * poll sees `started` false and rebuilds the session from the connect
     * up. The lease is not released first: while the glasses are silent the
     * shell has already dropped it, and otherwise the fail-open covers the
     * seconds until the new session's acquire. Refused, with a log line, when
     * no session is started or one is still being set up (a start in
     * progress rolls itself back on its own link end).
     *
     * Stage BW (Adam's word, 2026-11-25; `BL-decisions.md` Part D): on a transport whose radio link can be kept
     * ([linkKeepable]) the link is NOT ended — the mark [LinkState.linkKept] is set before `started` goes false,
     * the session is cleared the same way (`onLinkDown` needs no physical disconnect), the keeper leaves the
     * transport running, and the next `start()` adopts both arms if they are still up. Nothing the start relies
     * on is reset only by a link end (`BL-V-w-read.md` §3): the glasses' Damage state goes at release points, and
     * the start re-does the rest. [endLink] = true is the watchdog's (a link that has gone quiet is suspect) and the
     * paced rebuild's of a shell asleep on refused frames (stage BWF: frames refused on a link that was kept would
     * otherwise be kept again at each rebuild, and only a hand action ended that).
     */
    override suspend fun restartSession(reason: String, endLink: Boolean): Boolean {
        if (!started || startInProgress) {
            Log.w(name, "session restart refused ($reason): ${if (startInProgress) "a start is in progress" else "no session is started"}")
            return false
        }
        val keep = !endLink && linkKeepable()
        running = false
        started = false
        if (keep) {
            Log.w(name, "session restart: $reason — $LINK_KEPT_WORDS; the keeper rebuilds the session over it")
            emitNote("restart", "$reason — $LINK_KEPT_WORDS")
            updateState { it.copy(linkKept = true) }      // before `onLinkDown` publishes `started` false: the keeper reads both
            onLinkDown("restart: $reason — $LINK_KEPT_WORDS", linkKept = true)
            return true
        }
        Log.w(name, "session restart: $reason — ending the link so the keeper rebuilds the session")
        emitNote("restart", reason)
        withContext(NonCancellable) {
            try {
                disconnectLink()
            } catch (e: Exception) {
                Log.w(name, "disconnect for the restart: ${e.message}")
            }
        }
        onLinkDown("restart: $reason")
        return true
    }

    /** Stage BW: the fallback (his word on reader w's proposal, `BL-decisions.md` Parts B and D), the watchdog's
     *  shape (`HANDOFF.md` §40.5): a count of re-asks on the gate's own pacing tick, never a clock. On a start that
     *  ADOPTED a kept link ([rec]), a gate already asked again [limit] times ([StartRecord.Gate.reasks]) with no answer
     *  at this tick fails the start: [silent] is completed with the words (the gate's select ends on it), they are
     *  logged, the start's `link` note says where it fell back, and the words reach the journal through the keeper's
     *  "start failed" note. The rollback ends the link and the next start connects afresh. On a link connected afresh
     *  it never fires: null, the gate asks again as before. The gates: the prelude, the capability READ and the
     *  CREATE ([KEPT_LINK_REASKS]: RIGHT's first answers) and the warmup ([KEPT_LINK_WARMUP_RESENDS]: LEFT's first). */
    private fun keptLinkGiveUp(rec: StartRecord, gate: StartRecord.Gate, limit: Int, everyMs: Long,
                               silent: CompletableDeferred<String>): String? {
        if (!rec.kept || gate.reasks < limit) return null
        val words = "the kept link did not answer the start: the ${gate.name} went unanswered after ${gate.reasks} " +
            "${if (gate.name == StartRecord.WARMUP) "re-sends" else "re-asks"} (${everyMs / 1000} s apart) — the start fails, " +
            "the link is ended and the next start connects afresh"
        Log.w(name, words)
        rec.fellBackAt = gate.name
        silent.complete(words)
        return words
    }

    /** Stage BWF (reader b's finding 2; `BL-decisions.md` Part G item 6): one start's record of its counted gates for
     *  the start's one `link` note — [kept] (the start adopted a kept link) or fresh, each gate's time from its first
     *  send to its answer and how often it was asked again, and the gate it fell back at. Local to one start; the
     *  re-ask loops write [Gate.reasks], the start writes the rest. The words lead with `kept` or `fresh`
     *  (`tools/journal_report.py` lists a note's first 110 characters). */
    private class StartRecord(val now: () -> Long) {
        @Volatile var kept = false
        @Volatile var fellBackAt: String? = null
        private val gates = java.util.concurrent.CopyOnWriteArrayList<Gate>()

        inner class Gate(val name: String) {
            private val sentAt = now()
            @Volatile private var answeredAt = -1L
            @Volatile var reasks = 0
            fun answered() { answeredAt = now() }
            override fun toString(): String {
                val again = if (reasks == 0) "" else " ($reasks ${if (name == WARMUP) "re-send" else "re-ask"}${if (reasks == 1) "" else "s"})"
                return name + (if (answeredAt >= 0) " ${answeredAt - sentAt} ms" else " unanswered") + again
            }
        }

        fun gate(name: String) = Gate(name).also { gates.add(it) }

        /** The note: `kept` or `fresh`, then how the start ended where it did not drive, then the gates in order. */
        fun words(end: String?): String =
            (if (kept) "kept" else "fresh") + (fellBackAt?.let { ", fell back at the $it" } ?: end?.let { ", $it" } ?: "") +
                ": " + (if (gates.isEmpty()) "no gate reached" else gates.joinToString(", "))

        companion object {
            const val PRELUDE = "connect prelude"
            const val READ = "capability READ"
            const val CREATE = "carrier CREATE"
            const val WARMUP = "warmup frame"
        }
    }

    /** Stage BW: whether this transport's radio link can be kept through a deliberate restart — both arms up
     *  right now. False (the default) ends the link at every restart, as before: BlueZ's PC-direct path and every
     *  test transport. */
    protected open fun linkKeepable(): Boolean = false

    /** Stage BW: at a start after a kept restart, take the kept link as it is: null = adopted (both arms
     *  demonstrably up), else the words why not — the start then connects afresh ([connectLink], which ends
     *  what is left of the old link first). Asks nothing of the glasses. */
    protected open suspend fun adoptLink(): String? = "this transport does not keep its link"

    protected fun emitNote(kind: String, detail: String) {
        if (!_events.tryEmit(TransportEvent.Note(kind, detail, atMs = eventClock()))) Log.w(name, "note dropped (buffer full): $kind: $detail")
    }

    protected fun emitFlags(flags: Map<String, Boolean>) {
        if (flags.any { it.value } && !_events.tryEmit(TransportEvent.DiagFlags(flags))) {
            Log.e(name, "DiagFlags event DROPPED (buffer full): $flags")
        }
    }

    protected fun setLease(held: Boolean, detail: String) {
        var changed = false
        synchronized(stateLock) {
            if (_state.value.leaseHeld != held) {
                // a lease that ended (a lapse, or the release in Silent Mode) took the flags and the
                // cache's size with it on the glasses (`FIRMWARE.md` §3, §4): the state says so, and
                // nothing draws with DRAW2 until a start arms it again (2026-09-15 review)
                _state.value = if (held) _state.value.copy(leaseHeld = true)
                    else _state.value.copy(leaseHeld = false, flagsInForce = 0, cacheSize = CfwModes.TEXTURE_CACHE_SIZE)
                changed = true
            }
        }
        if (changed && !_events.tryEmit(TransportEvent.Lease(held, detail))) {
            Log.e(name, "Lease event DROPPED (buffer full): held=$held $detail")
        }
    }

    // ------------------------------------------------------------------ lifecycle
    override suspend fun start(warmupFrame: ByteArray) {
        check(!started) { "transport already started — a second driver must stop() first" }
        val epoch = sessionEpoch.incrementAndGet()
        started = true
        sayStaleTees("at the next start")     // P5 item 16: a link end the keeper did not follow with a stop
        c1StageSay?.let {   // build C1-P: what the read at creation found, once
            c1StageSay = null; emitNote("keeper", it); if (c1StageSayIsHoldBack) emitFault("holdback", it)
        }
        recordSay.also { recordSay = emptyList() }.forEach { emitNote("keeper", it) }      // build C2: lines of the record it could not use
        bindSessionStart()
        // A new session does not inherit the last one's Silent Mode (2026-09-16 review). `noteSilent`
        // is the only writer. What the READ path does: it sets the state on a field-14 value above
        // 0 and clears it only on an explicit 0 — `parseSilentRestored` returns null when the
        // device-info field is absent, and then nothing is called. Whether this firmware sends the
        // zero at all is unread (stock 2.2.2's block carried no field 14 while awake), so a READ
        // cannot be counted on to clear it, and a stale `true` carried into a new session made
        // `Shell.startLocked` enter Silent Mode on an awake pair, with no recovery but a process
        // restart or a real push. Cleared here, the READ or the push below re-establishes it, and
        // if the glasses really are silent the refusal streak of §36 takes the shell back there —
        // the path that is designed to.
        // 0.64: the wear report and the wear-detection switch are the session's too (a report of
        // the last link must not read as this one's state; "first" is "nothing reported yet"), and
        // so is what the notes below have already said once.
        // Build W, package G: and the carrier is not up until this session's CREATE is answered (`LinkState.carrierUp`).
        synchronized(stateLock) { _state.value = _state.value.copy(glassesSilent = false, worn = null, wearSwitch = null, carrierUp = false) }
        deviceInfoSaid = null
        lastUnaskedSilentField = null                                 // package G: the journal-only cue read's last block
        synchronized(deviceInfoShapesSaid) { deviceInfoShapesSaid.clear(); deviceInfoShapesCapped = false }
        synchronized(telemetryIdsSeen) { telemetryIdsSeen.clear(); telemetrySecondCopySaid = false }
        unhandledSaid.clear()
        heapAtlasSaid.set(false); heapFirstFrameSaid.set(false)      // build W: heap3's points are the session's
        // §73: the estimator starts over with the session, and the state says so in the same
        // step — the readings it held timed a link that is gone, and a regime read from them
        // stood for hours (2026-11-09: SLOW from before 08:47 to 12:06 on one stale number)
        estimator.reset()
        updateState { it.copy(floorMsEma = estimator.floorMs, transferMsPerKbEma = estimator.transferMsPerKb,
            floorSamples = 0, transferSamples = 0) }
        // the gate may be aborted by a sweep from the moment the session
        // begins (a link death DURING connect, round 5 F2) — drain any stale
        // residue first, then arm the abort path for the whole start
        capabilityChannel.tryReceive()
        preludeChannel.tryReceive()
        preludeMsgId = -1
        lastImageAtMs = nowMs()        // the keepalive counts from THIS session
        lastInboundAtMs = nowMs()      // and so does the watchdog's quiet
        quietTicks = 0
        watchdogProbed = false
        leaseRequested = false
        // P5 item 3 (RH-5): a new session holds its lease until the shell says otherwise — written in ONE step with
        // `startInProgress` (`setLeaseWanted` tests that under the same lock): a call before this line is overwritten
        // here, a call after it is refused
        synchronized(stateLock) {
            startInProgress = true
            leaseWanted = true
        }
        leaseCarryDecided = false
        // stage BW: the mark is read once and cleared in the same step, before anything below can fail — a failed
        // start's rollback then ends the link as it always has, and the next start connects afresh
        val kept = synchronized(stateLock) { _state.value.linkKept.also { if (it) _state.value = _state.value.copy(linkKept = false) } }
        updateState { it.copy(leaseCarried = false, leaseCarry = "") }
        // stage BW: this start runs over a link it did not connect — its first gates give up after
        // [KEPT_LINK_REASKS] unanswered re-asks, the warmup after [KEPT_LINK_WARMUP_RESENDS] ([keptLinkGiveUp]); a
        // link connected afresh asks again as before. Stage BWF: the gates' record for the start's `link` note.
        var adopted = false
        val rec = StartRecord { nowMs() }
        val keptLinkSilent = CompletableDeferred<String>()
        try {
            if (kept) {
                updateState { it.copy(detail = "adopting the kept link") }
                val refused = adoptLink()
                if (refused == null) adopted = true
                else {
                    Log.w(name, "the kept link was not adopted ($refused) — connecting afresh")
                    emitNote("keeper", "the kept link was not adopted ($refused) — connecting afresh")
                }
            }
            if (!adopted) connectLink()
            rec.kept = adopted
            // `running` only once a link exists (round 8): the maintenance
            // loops would otherwise queue keepalives and renewals into a link
            // still being scanned for, each a loud fault and a stale pending
            running = true
            updateState { it.copy(connected = true) }
            _events.emit(TransportEvent.Link(true, if (adopted) "$name link up (the link kept from the last session, adopted: no scan, no connect)" else "$name link up", atMs = eventClock()))

            if (!workersLaunched) {
                workersLaunched = true
                scope.launch { imageLane() }
                scope.launch { controlLane() }
                launchMaintenance()
            }

            // 0. Connect prelude (HANDOFF.md §8.2, LaunchMsg): the CFW reference
            //    settles ~800 ms after both arms are up, sends one sid-0x01
            //    app-launch request and waits for its ack before the lease and
            //    the settings query. Same gate shape as the capability query:
            //    the ack, the session-end marker, or the write failing — every
            //    way it can end is a completion here; nothing is time-bounded.
            updateState { it.copy(detail = "connect prelude") }
            if (!instant) delay(PRELUDE_SETTLE_MS)
            awaitingPrelude = true
            val pre = try {
                val writeFailed = CompletableDeferred<String>()
                val gate = rec.gate(StartRecord.PRELUDE)
                controlQueue.trySend(CtlWork.Launch(epoch, writeFailed))
                // The same re-ask the two gates below run (§40, 2026-09-06):
                // a prelude whose ack is lost — a pair that has gone quiet, a
                // session rebuilt by the watchdog into the same silence —
                // used to park this start for good, because nothing below it
                // ever ran. The request is repeated on the pacing tick until
                // the ack, the sweep or a failed write ends the wait; a
                // repeated launch request is what G2CC's cold-launch retries
                // sent all day (its `COLD_INIT` re-launch), graded C on the
                // CFW — the answer to a second one is a second ack.
                val reask = scope.launch {
                    while (true) {
                        delay(CAPABILITY_REASK_MS)
                        if (!awaitingPrelude) break
                        if (keptLinkGiveUp(rec, gate, KEPT_LINK_REASKS, CAPABILITY_REASK_MS, keptLinkSilent) != null) break
                        gate.reasks++
                        Log.i(name, "connect prelude unacked after ${CAPABILITY_REASK_MS} ms — sending again")
                        // the SAME deferred the select waits on, not a throwaway: attempt 1's
                        // write can succeed and be eaten, and every attempt after it fail on a
                        // link that is still nominally up — the gate then had nothing left that
                        // could end it and the start parked for good, which the watchdog cannot
                        // see because it gates on a start that has completed (2026-09-16 review,
                        // the class §63.3 item 4 closed for the two gates below this one)
                        controlQueue.trySend(CtlWork.Launch(epoch, writeFailed))
                    }
                }
                try {
                    kotlinx.coroutines.selects.select<String> {
                        preludeChannel.onReceive { if (!it.startsWith(SWEPT)) gate.answered(); it }
                        writeFailed.onAwait { reason -> SWEPT + "prelude not written: $reason" }
                        keptLinkSilent.onAwait { SWEPT + it }
                    }
                } finally {
                    reask.cancel()
                }
            } finally {
                awaitingPrelude = false
            }
            if (pre.startsWith(SWEPT)) {
                throw LintError("connect prelude ended early — ${pre.removePrefix(SWEPT)}")
            }

            // 1. Capability gate (§9.2b): field 100 rides the settings READ
            //    response itself — no timeout needed by construction; an ABSENT
            //    field is a loud refusal (see onNotifyPacket). The rendezvous
            //    was drained at session entry; open the gate window now.
            updateState { it.copy(detail = "capability query") }
            awaitingCapability = true
            val cap = try {
                val queryFailed = CompletableDeferred<String>()
                val gate = rec.gate(StartRecord.READ)
                controlQueue.trySend(CtlWork.Settings(epoch, SettingsMsg.settingsQuery(0), queryFailed))
                // Seen live 2026-08-31 (HANDOFF.md §12): a query that lands
                // while the firmware is still settling a PREVIOUS session's
                // context (its SYSTEM_EXIT / sid-0x01 status chatter) can be
                // eaten — three successive starts parked here. The READ is
                // idempotent, so RE-ASK on a pacing tick until an answer or
                // the sweep arrives. Pacing, not a timeout (the keeper's
                // 250 ms poll is the precedent): the gate never gives up on
                // its own, it just repeats the question.
                val reask = scope.launch {
                    while (true) {
                        delay(CAPABILITY_REASK_MS)
                        if (!awaitingCapability) break
                        if (keptLinkGiveUp(rec, gate, KEPT_LINK_REASKS, CAPABILITY_REASK_MS, keptLinkSilent) != null) break
                        gate.reasks++
                        Log.i(name, "capability query unanswered after ${CAPABILITY_REASK_MS} ms — asking again")
                        controlQueue.trySend(CtlWork.Settings(epoch, SettingsMsg.settingsQuery(0), queryFailed))
                    }
                }
                try {
                    // the answer, the sweep's sentinel, or the query's own write
                    // failing — every way the gate can end is a completion here
                    kotlinx.coroutines.selects.select<String> {
                        capabilityChannel.onReceive { if (!it.startsWith(SWEPT)) gate.answered(); it }
                        queryFailed.onAwait { reason -> SWEPT + "capability query not written: $reason" }
                        keptLinkSilent.onAwait { SWEPT + it }
                    }
                } finally {
                    reask.cancel()
                }
            } finally {
                awaitingCapability = false
            }
            if (cap.startsWith(SWEPT)) {
                // the session ended (link loss, stop) while the gate waited: the
                // session-end clear answered it so this start fails LOUDLY
                // instead of parking forever (round 4 D1). Not a refusal — the
                // firmware never answered — so it is retried like a link loss.
                throw LintError("capability query ended early — ${cap.removePrefix(SWEPT)}")
            }
            val missing = SettingsMsg.missingCaps(cap)
            if (cap.isEmpty() || missing.isNotEmpty()) {
                val msg = if (cap.isEmpty())
                    "capability gate FAILED: no EVENCFW string — this is NOT the CFW; refusing to paint"
                else "capability gate FAILED: '$cap' missing $missing — refusing to paint"
                _events.emit(TransportEvent.Fault("capability", msg, atMs = eventClock()))
                throw CapabilityRefused(msg)
            }
            updateState { it.copy(capability = cap, damageContract = damageCaps?.contract ?: 0, damageFeatures = damageCaps?.features ?: 0, flagsInForce = 0, rowsStage = false) }
            // build C1-P's restore note, once, now that the build is known (build C2-FA, decisions AG.4: what it arms here)
            c1StageRestored?.let { n ->
                c1StageRestored = null
                val r = record
                emitNote("keeper", "C1 ladder: stage $n restored from the last run (${ladderSays(n, damageCaps)})" +
                    (r.holdBackAt?.let { "; ${heldBackWhat(r.stage, damageCaps)} held back since ${hhmm(it)}: ${r.holdBackWhy} — stage 3 armed until it lifts" } ?: ""))
            }
            // The private mirror models the build this session talks to: without its contract it has
            // no handler for mode 16 or for the v2 ops, so every self-test message and every flush
            // carrying a fill, a per-lens draw or a hint would raise a `mirror/decode` fault and put
            // the mirror out of step with belief — an urgent DIVERGE notice and a keyframe per
            // episode, on a build whose lenses are drawing correctly (2026-09-15, second review).
            // Set before the control ops below, so the mirror follows the flags and the cache size.
            if (teeMirror) mirrorSim.damageContract = damageCaps?.contract
            // build C1: and the features word, so the mirror has modes 25/26 exactly when the build does (null, or a
            // word without bit 7 or 8, models today's build as before)
            if (teeMirror) mirrorSim.damageFeatures = damageCaps?.features
            // build C1 (spec §2 row 21 (a)): the END CRCs and the notified instances start again with the session
            synchronized(mirrorSim) { mirrorSim.motionSessionStart() }
            synchronized(motionKeyframes) { motionKeyframes.clear() }
            zwriteSessionStart()
            cacheBusySessionStart()

            // 1b. On a Damage build, the reset check (`FORK.md` §3.2): RIGHT's uptime, read here
            //     so that the carry decision at the lease below knows whether the right lens
            //     rebooted since the last acquire (2026-09-15 12:54: it had, its cache was gone,
            //     and the atlas was kept on the lease timing alone — the right lens then refused
            //     every cached draw until the next full upload). Answered within the capability
            //     read's own pacing; the session's end fails it like the gates above.
            resetCheckRead = false
            if (damageCaps?.has(DamageMsg.FEATURE_TELEMETRY) == true) {
                updateState { it.copy(detail = "reset check") }
                resetCheckAskedMs = nowMs()
                val t = telemetryRead(epoch, label = "reset check") ?: throw LintError("reset check ended early — " +
                    (if (epoch != sessionEpoch.get()) "the session ended" else "a re-ask could not be written to RIGHT"))
                resetCheckCache = t.cacheSize
                resetCheckRead = true
                resetCheckLastS = t.lastS          // build C2 (P1): S_heard's start on a carried lease
                resetCheckLeaseTicks = t.leaseTicksLeft ?: 0L   // AZ.3: and on a lease the lens still runs

                heapRecord("pre-create", t)       // build W (dec. E.1): this record is heap3's first point, no new read
            } else if (heapReadsOn()) emitNote("heap3", "point=pre-create not read: this build does not answer telemetry")

            // 1c. Build W, package G (G-design §1; the lead's decision H, row E1): a start whose own READ says Silent
            //     Mode completes ASLEEP, with no carrier. On 2026-11-12 nine starts in the charging case re-sent the
            //     CREATE every 2 s for about 500 s each and none was answered until the msgId counter came round and
            //     failed the first copy (which of the standing explanations holds is not decided; this does not
            //     depend on it). Nothing below goes to a pair in Silent Mode — no CREATE, lease, cache size, flags,
            //     warmup or fid clear, no logger switch, no feature arming, no radio request — and the shell sleeps on
            //     `carrierUp` false; the push off wakes it into a rebuild, as every wake is (§38). `leaseWanted` goes
            //     false here, under the lock and inside `startInProgress`, so the shell's sleep writes no RELEASE for
            //     a lease never taken. ONE read of the state: `glassesSilent` was cleared at this start's top, so a
            //     true here is this session's READ (or a push since). An awake READ takes none of this.
            val silentAtRead = _state.value.glassesSilent
            if (silentAtRead) {
                synchronized(stateLock) { leaseWanted = false }
                heapPoint(epoch, "lease")       // build W's heap3: says "not read" (Silent Mode, or the lease let go) and reads nothing
                emitNote("keeper", "start rests: the start's READ says Silent Mode — no CREATE, lease, cache size, flags, " +
                    "warmup or fid clear; the push off rebuilds the session")
                // the session must still be THIS one (the same test the painting start makes below)
                if (epoch != sessionEpoch.get() || !running) throw LintError("the session ended before the start rested — the start does not complete")
                updateState { it.copy(started = true, leaseHeld = false, carrierUp = false, detail = "") }
                // fix round 2 (R2.6): a link end between the test above and that write wrote its own `started = false`
                // first, and the write above stood over it — the keeper polls `started` and never rebuilds. The link
                // end clears `running` and moves the epoch BEFORE its state write (`onLinkDown`, `stop`), so a second
                // test here sees every end whose write the line above could have covered
                if (epoch != sessionEpoch.get() || !running) {
                    updateState { it.copy(started = false, carrierUp = false) }
                    throw LintError("the session ended as the start rested — the start does not complete")
                }
                startInProgress = false
                emitNote("link", rec.words("rests: the READ says Silent Mode"))     // stage BWF: the start's one link note
                // fix round 2 (R2.5): NO `commitLeaseCarry()` here — no ACQUIRE went out, so no carry was decided, and
                // a commit would spend the evidence (an arm's reboot-like link end, "the last start did not complete")
                // that must reach the next real decision, the wake's start: before package G a start in Silent Mode
                // never completed, and that evidence reached it. Dropping the commit can only refuse a carry more often
                emitNote("wear", "query not sent: the glasses say Silent Mode is on — the session the wake rebuilds asks")   // the painting start's words
                val caps = damageCaps
                emitNote("glass", if (caps == null) "no DamageCaps field: an upstream g2flash build"
                    else "DamageCaps contract ${caps.contract} features 0x${caps.features.toString(16)}")
                return
            }

            // 2. Carrier CREATE — image container + the full-screen dummy text
            //    container that is the event antenna (overview.md §4.1).
            updateState { it.copy(detail = "carrier create") }
            val createAck = CompletableDeferred<EvenHubMsg.Ack>()
            val createGate = rec.gate(StartRecord.CREATE)
            controlQueue.trySend(CtlWork.Hub(epoch, EvenHubMsg.carrierCreate(0), createAck))
            // Same eaten-message class as the capability gate (HANDOFF.md §12,
            // seen live one gate further down): a CREATE that lands in the
            // firmware's previous-session teardown is never answered. RE-SEND
            // on the same pacing tick. A duplicate CREATE before the warmup is
            // safe — it recreates the empty carrier, and the sacrificial
            // warmup follows the LAST create either way. The same deferred
            // rides every send: whichever ack arrives first completes it, and
            // the sweep fails it on a session end, so the loop always ends.
            val createReask = scope.launch {
                while (true) {
                    delay(CAPABILITY_REASK_MS)
                    if (createAck.isCompleted) break
                    val silent = keptLinkGiveUp(rec, createGate, KEPT_LINK_REASKS, CAPABILITY_REASK_MS, keptLinkSilent)
                    if (silent != null) {
                        createAck.completeExceptionally(LintError("carrier CREATE ended early — $silent"))
                        break
                    }
                    createGate.reasks++
                    Log.i(name, "carrier CREATE unacked after ${CAPABILITY_REASK_MS} ms — sending again")
                    controlQueue.trySend(CtlWork.Hub(epoch, EvenHubMsg.carrierCreate(0), createAck))
                }
            }
            val created = try {
                createAck.await().also { createGate.answered() }
            } finally {
                createReask.cancel()
            }
            if (created.errorCode != null)
                throw LintError("carrier CREATE rejected: ${created.statusText} (${created.errorCode})")
            updateState { it.copy(carrierUp = true) }       // package G: the carrier is up (`LinkState.carrierUp`)

            // 3. FB lease, BOTH arms (display_copy_hook runs per lens). The
            //    write is awaited: a lease that never reached the wire would
            //    otherwise read as held while the glasses fail open (review
            //    round 1, a4).
            updateState { it.copy(detail = "framebuffer lease") }
            val leaseWritten = CompletableDeferred<Unit>()
            leaseRequested = true
            // build C1-Q: whether both lenses are known to hold no cache, read once and before this ACQUIRE joins the record
            val knownFresh = leaseKnownFresh(nowMs())
            controlQueue.trySend(CtlWork.Lease(epoch, SettingsMsg.OP_FB_ACQUIRE, leaseWritten))
            leaseWritten.await()
            heapPoint(epoch, "lease")             // build W: heap3's second point — launched, never awaited
            bindStartRead()                       // build C2 (P1): S_heard's start, now that the carry is decided

            // 3b. Contract 2 (`FIRMWARE.md` §4): the cache's size for the session and DRAW2 armed
            //     BEFORE the shell paints — its atlas is a v2 layout written with mode 19 and
            //     drawn with modes 17/18, none of which answer until the flag is in force. The
            //     hold-back rule stands (armFeatures); a refusal leaves the session on v1 shapes.
            val caps2 = damageCaps
            if (caps2 != null && caps2.has(DamageMsg.FEATURE_DRAW2)) {
                updateState { it.copy(detail = "cache size and flags") }
                // P5 item 7 (the twice-read sweep's F2, its corrected fix): DRAW2 is decided ONCE, from one read
                // of the hold-back and the size this session got. The hold-back used to be read three times across
                // the size's round trip (a hand probe inside the wait lifted it: a size asked for a held-back
                // session, then DRAW2 armed over it), and DRAW2 was armed whatever size came back — a v2 atlas
                // lays out over the size less the strips' reserve, so under 128 KiB it had a capacity of 0 and the
                // shell's atlas builder threw on the loop. Ways to 64 KiB here: the cache already up at 64 (op 5's
                // status 4), a size off the wire outside 64..160 (the fallback below), op 5 refused (3 or 5).
                val heldBack = draw2HeldBack
                // build C1 (spec §6.1): the ladder's stage, read ONCE, after its own hold-back (decided here, before the
                // size, since stage 2 is a size); stage 0 — the default, and every build without a C1 bit — adds nothing
                val stage = ladderAtStart(caps2)
                // build C4 (§8.7, §8.9): stage 6 is in force for this session when the stage this start arms is 6 on a
                // bit-12 build — its flags are stage 5's, so only this says it ([LinkState.rows] reads it with EFFECTS);
                // written before the arming, so the rung's record ([ladderStageOf]) is stage 6's
                updateState { it.copy(rowsStage = minOf(stage, buildTop(caps2)) >= ROWS_STAGE) }
                // a session that will not arm DRAW2 draws with v1 shapes over the first 64 KiB, so
                // asking for 160 would spend 96 KiB of arena 13 against §4's budget for nothing
                val want = if (heldBack) DamageMsg.CACHE_MIN_KIB else ladderKib(stage, caps2)
                // build C1-Q (`C1-Q-ruling.md` §2). THE INVARIANT: after every completed start, each lens's cache — or the
                // size its first write allocates at — is at least the session's size. Only RIGHT reports its size, and a
                // cache goes only at a release point, so the ask rises above the last session's size only when both
                // lenses are known to hold none (a lease lapsed on both arms, by the phone's own record of its acquires);
                // any other start asks at most that size (at a new process's first start the stored one, decisions AD.1;
                // 160 KiB for a record without it), which every lens that carries a cache holds, and [requestCacheSize]
                // takes the smaller of RIGHT's size and the ask
                val kib = if (knownFresh) want else minOf(want, lastSessionKib ?: DamageMsg.CACHE_BUDGET_KIB)
                // build C1's ruling B-M1: the 256 KiB size is the ladder's stage-2 rung — it records itself (the time and
                // stage 2) BEFORE op 5 goes out, so glasses that reset on it are held back at the next start; the flag
                // sets that follow record theirs in [flagsSet]. Stage 0 (every build without a C1 bit) asks 160 as
                // before: nothing is recorded here. C1-Q: the rung is the ask that really goes out
                val sizeRung = kib == DamageMsg.CACHE_BUDGET_RIDERS_KIB
                ladderSizeInForce = false
                if (sizeRung) { lastArmedAtMs = nowMs(); ladderSizeInForce = true; ladderArmedStage = LADDER_SIZE_STAGE }
                // build C2-FA (decisions AD.1, AH.1): before op 5's first byte the stored size becomes a lower bound,
                // min(stored, ask) — a lens that carries a cache holds at least the stored size, a fresh one allocates at
                // the ask, so every cache is at least that whenever the process ends — and the session's size once op 5
                // is answered; each written only when it changes (an ordinary start writes nothing)
                storeSessionKib(minOf(record.sessionKib ?: DamageMsg.CACHE_BUDGET_KIB, kib), "a lower bound while op 5 asks $kib KiB")
                val size = requestCacheSize(epoch, kib, want)
                lastSessionKib = size / 1024
                storeSessionKib(size / 1024, "op 5's answer")
                // what the flag sets record from here: the size rung counts while this session asked for it and got it
                ladderSizeInForce = sizeRung && size >= kib * 1024
                updateState { it.copy(cacheSize = size) }
                val roomForV2 = size - CfwModes.STAGE_RESERVE >= CfwModes.TEXTURE_CACHE_SIZE
                val armDraw2 = !heldBack && roomForV2
                // DRAW2 belongs to the session, not to the wish carried to other builds; a hold-back that
                // caught it keeps it off until asked for by hand. The wish is not edited: a hold-back lifted
                // by hand takes effect at the next start that has the room, as the probe's line says.
                if (heldBack) emitNote("keeper", "DRAW2 held back since a reset followed its arming — this session draws with v1 shapes (probe flags=0x… with bit 2 to try again)")
                else if (!roomForV2) emitNote("keeper", "DRAW2 not armed: this session's cache is ${size / 1024} KiB and a v2 atlas needs " +
                    "${(CfwModes.TEXTURE_CACHE_SIZE + CfwModes.STAGE_RESERVE) / 1024} KiB (64 for the atlas, 64 for the strips) — " +
                    "this session draws with v1 shapes; a start after a lapsed lease asks for the size again")
                // ZWRITE and ENGINE need DRAW2 in force (mode 25's check 9, ENGINE's own rule, §5.8, §5.9): the ladder's
                // bits ride only with it; on a C1 build a wish never carries them past the stage (the probe's rule) —
                // build C2-FA (decisions AG.1): BIND included, so a hand wish that took BIND at stage 4 is held to the
                // stage at every later start (a stage-4 hold-back, `c1=3`), as the probe holds it
                armFeatures(epoch, extra = if (armDraw2) DamageMsg.FLAG_DRAW2 or ladderFlags(stage, caps2) else 0,
                    withhold = (if (armDraw2) 0 else DamageMsg.FLAG_DRAW2) or
                        (if (isC1(caps2)) ladderBits(caps2) and (if (armDraw2) ladderFlags(stage, caps2) else 0).inv() else 0))
            } else {
                updateState { it.copy(cacheSize = CfwModes.TEXTURE_CACHE_SIZE) }
            }

            // 4. The sacrificial warmup frame — the firmware silently drops the
            //    first burst after CREATE (§5.17: make it the splash).
            updateState { it.copy(detail = "warmup frame") }
            val warmupDone = CompletableDeferred<Unit>()
            val warmupGate = rec.gate(StartRecord.WARMUP)
            imageQueue.trySend(ImgWork.Raw(epoch, warmupFrame, warmupDone))
            // The CREATE's own shape, one gate up (2026-09-16 review): this was the last start
            // gate that was written once and awaited. Its ack rides the image lane, and an image
            // ack can be eaten at a session start (§12) or lost (§34) — and nothing else is on
            // the link yet, because every maintenance loop gates on `started`, which this gate
            // precedes. So no later ack could release it, no write could throw, and the start
            // parked for good with the keeper blocked inside it, where the watchdog cannot see it.
            // A repeated sacrificial frame is safe (it is a keyframe, and the firmware drops the
            // first burst by design), and §34's rule — a lost ack is released by a later one —
            // ends the wait loudly if the first is the one that went missing.
            //
            // The pacing is the STALL threshold, not the control gates' 2 s: a duplicate CREATE
            // costs a second ack, but a duplicate IMAGE costs a window slot AND declares the
            // first one lost, so re-sending a warmup that is merely SLOW would fail the start and
            // cost a rebuild — a whole atlas on a link already struggling. The splash compresses
            // to a couple of KB, which the measured table acks well inside a second even at p90,
            // so at this interval "no ack" is the lost case the shell already reports as a stall.
            // Stage BWF (Part G item 3): on an adopted link this is LEFT's first answer since the last session — sent
            // again [KEPT_LINK_WARMUP_RESENDS] times with no ack, the start fails and the next one connects afresh.
            val warmupReask = scope.launch {
                while (true) {
                    delay(if (instant) 200L else STALL_REPORT_MS)
                    if (warmupDone.isCompleted) break
                    val silent = keptLinkGiveUp(rec, warmupGate, KEPT_LINK_WARMUP_RESENDS, STALL_REPORT_MS, keptLinkSilent)
                    if (silent != null) {
                        warmupDone.completeExceptionally(LintError("warmup frame ended early — $silent"))
                        break
                    }
                    warmupGate.reasks++
                    Log.w(name, "warmup frame unacked after ${STALL_REPORT_MS} ms — sending again; " +
                        "a later ack releases the earlier write (§34)")
                    emitNote("control", "the warmup frame went unacked for ${STALL_REPORT_MS / 1000} s — " +
                        if (window.availablePermits == 0) "queued again (the window has no free slot)" else "sent again")
                    imageQueue.trySend(ImgWork.Raw(epoch, warmupFrame, warmupDone))
                }
            }
            try { warmupDone.await(); warmupGate.answered() } finally { warmupReask.cancel() }

            // 4b. P5 item 15 (the identity-guard sweep's IG-1): the glasses' fid ring is cleared before the
            //     session's first fid — awaited, in the warmup's shape. Ended by its ack, a refusal, the session's sweep.
            clearFidRingAtStart(epoch)

            // the session must still be THIS one: a link that ended between the warmup's ack and
            // here has already cleared `running` and swept, and writing started = true over it
            // would leave the state saying "driving" on a link that is gone — the keeper polls a
            // dead session and the rollback below never runs (2026-09-15, second review)
            if (epoch != sessionEpoch.get() || !running) throw LintError("the session ended during the warmup or the fid-ring clear — the start does not complete")
            updateState { it.copy(started = true, leaseHeld = true, detail = "") }
            // fix round 2 (R2.6): the same second test as the rest's — a link end between the test above and that write
            if (epoch != sessionEpoch.get() || !running) {
                updateState { it.copy(started = false, carrierUp = false) }
                throw LintError("the session ended as the start completed — the start does not complete")
            }
            startInProgress = false
            emitNote("link", rec.words(null))  // stage BWF: the start's one link note — kept or fresh, each gate's answer
            commitLeaseCarry()                // §54: the shell acts on this session's carry decision now
            refreshLocalState()               // build C2 (§6.3): the `Local input` row's words for this session
            // What this build offers the radio (the phone asks for LE 2M on a bit-6 build): asked
            // once the session is up, not inside the start. The request goes into the arm's own
            // request queue and completes when the controllers answer, and a request that never
            // completes would otherwise park the start itself part way (2026-09-15, second review;
            // the completion is unmeasured — `REMINDER.md` watches for the `link` note on the first
            // Phase 2 session). It still precedes the atlas upload, which is the session's big
            // transfer.
            damageCaps?.let { onDamageBuild(it) }
            // 0.64 (`HANDOFF.md` §75.4): one WEAR_QUERY per session start, after the lease, never waited
            // on — the answer (or its absence all session) is what the journal is being asked. Not
            // gated on the `wearnotify` token: a token can be dropped from the string for space while
            // the feature stays, and a build without op 7 ignores the field.
            // R3 (review 2, 2B-1): not while the glasses say Silent Mode is on — the start's own READ says so
            // before this line, and the shell goes to sleep on it; the session the wake rebuilds asks (§36/§42:
            // nothing of ours goes to glasses in Silent Mode beyond the wake path). One read of the state.
            if (_state.value.glassesSilent) emitNote("wear", "query not sent: the glasses say Silent Mode is on — the session the wake rebuilds asks")
            else if (queryWear()) emitNote("wear", "query sent after the lease (op 7, both arms) — no reply is a legal answer")
            else emitNote("wear", "query not sent after the lease — the session ended first")
            // §49 probe: the CREATE above ended the firmware's log stream
            if (loggerWanted) controlQueue.trySend(loggerSwitch(epoch, true))
            // FIRMWARE.md §0: what the READ answered about a Damage build, once per session
            val caps = damageCaps
            emitNote("glass", if (caps == null) "no DamageCaps field: an upstream g2flash build"
                else "DamageCaps contract ${caps.contract} features 0x${caps.features.toString(16)}")
            // FORK.md §3.2: the wanted flags, re-armed one at a time under the hold-back rule;
            // off the start's own path (the shell paints meanwhile), ended by the session's sweep
            // (build C2-FA, AG.1's class: the ladder's bits ride only with DRAW2, so none of them from a wish here — on every
            // build without DRAW2 that exists `ladderBits` is 0 and this arms what it armed before)
            if (caps != null && wantedFlags != 0 && !caps.has(DamageMsg.FEATURE_DRAW2)) scope.launch { armFeatures(epoch, withhold = ladderBits(caps)) }
        } catch (e: Exception) {
            startInProgress = false
            emitNote("link", rec.words("did not complete"))     // stage BWF: the start's one link note (or where it fell back)
            // Roll back COMPLETELY (round 3 D4): a failed start must not leave
            // the lease renewing with no driver, or the instance refusing every
            // retry with "already started". The rollback runs even when this
            // coroutine was CANCELLED (a lost arbitration, a keeper pause):
            // the links must not outlive the attempt (review round 1, a2).
            // The lease is released only if this session asked for it — a
            // release from a session that never held it would take another
            // driver's lease away.
            running = false
            started = false
            withContext(NonCancellable) {
                sweepSession("start failed: ${e.message}")
                if (workersLaunched && leaseRequested) {
                    // AWAITED before the disconnect, as stop() awaits its own
                    // (review §29): enqueued and left to race the disconnect
                    // below, the release either never reached the wire or
                    // reached a link being torn down and logged a "control
                    // lane error" fault for a write nobody expected to work
                    val released = CompletableDeferred<Unit>()
                    controlQueue.trySend(CtlWork.Lease(epoch, SettingsMsg.OP_FB_RELEASE, released))
                    awaitReleaseWrite(released, "after the failed start")
                }
                leaseLinkEnded(nowMs())    // §54
                try {
                    disconnectLink()
                } catch (d: Exception) {
                    Log.w(name, "disconnect after failed start: ${d.message}")
                }
                if (teeMirror) mirrorSim.linkReset()
                updateState { it.copy(connected = false, started = false, leaseHeld = false, carrierUp = false, detail = "") }
            }
            throw e
        }
    }

    /** Maintenance: lease renewal (45 s against the 90 s fail-open expiry — a
     *  liveness requirement, not a timeout), idle keepalive, carrier text
     *  refresh, subclass tick. Launched ONCE; each loop idles while !running so
     *  the same set serves every start/stop cycle without duplication. All
     *  enqueue on the CONTROL lane, which never blocks on the ack window — a
     *  stalled flush cannot cost the lease. */
    private fun launchMaintenance() {
        // The three enqueuing loops run only once start() has completed:
        // nothing may reach the wire before the connect prelude (review
        // round 1, a3); start() enqueues the first lease itself.
        scope.launch {
            while (isActive) {
                delay(if (instant) 50 else SettingsMsg.LEASE_RENEW_MS)
                if (_state.value.started && leaseWanted) controlQueue.trySend(CtlWork.Lease(sessionEpoch.get(), SettingsMsg.OP_FB_ACQUIRE))
            }
        }
        scope.launch {
            while (isActive) {
                delay(if (instant) 50 else 4_000)
                // §42 (2026-09-09): the page traffic sleeps with the glasses. While
                // the shell has dropped the lease on purpose (Silent Mode, §36) the
                // firmware's EvenHub page is gone, and a keepalive into it is never
                // acked — the phone journal counted 8,641 of them in one day, one
                // every 4 s for ten hours. The 60 s device-info READ below stays: it
                // can put the shell to sleep (field 14 above 0) and it wakes it only on
                // an explicit 0 — whether the glasses send that zero is unread, so the
                // push OFF is the wake the code counts on (`SettingsMsg.parseSilentRestored`).
                val st = _state.value                  // one snapshot for `started` and the page-traffic test
                if (st.started && pageTrafficWanted(st) && (nowMs() - lastImageAtMs > 4_000 || instant)) {
                    controlQueue.trySend(CtlWork.Hub(sessionEpoch.get(), EvenHubMsg.keepalive(0), null))
                }
                // Stall REPORT (round 4 D5) — a diagnostic, not a timeout:
                // nothing is cancelled or retried. A lost image ack with the
                // link otherwise healthy leaves the window full forever and the
                // screen frozen while every indicator reads fine; say so.
                if (running && !instant && !stallReported && window.availablePermits == 0 &&
                    lastImageAckAtMs != 0L && nowMs() - lastImageAckAtMs > STALL_REPORT_MS) {
                    stallReported = true
                    emitFault("stall", "window full with no image ack for " +
                        "${(nowMs() - lastImageAckAtMs) / 1000} s — a fragment ack was lost; " +
                        "the msgId cycle cannot recover it without new writes")
                }
                // P5 item 10: the one case the tick ACTS on — a wide flush's drain parked behind a lost ack. It is nudged
                // once the drain has waited the stall bound with no image ack and holds at least one slot (with none, all
                // three are un-acked and nothing could be written: that stays reported only). One read of the park.
                val park = drainPark
                if (running && park != null && !park.nudge.isCompleted && park.taken.get() >= 1) {
                    val bound = if (instant) DRAIN_NUDGE_INSTANT_MS else STALL_REPORT_MS
                    val now = nowMs()
                    if (now - park.sinceMs > bound && now - lastImageAckAtMs > bound) park.nudge.complete(Unit)
                }
            }
        }
        scope.launch {
            while (isActive) {
                delay(if (instant) 50 else 30_000)
                val st = _state.value
                if (st.started && pageTrafficWanted(st)) controlQueue.trySend(CtlWork.Hub(sessionEpoch.get(), EvenHubMsg.carrierTextUpgrade(0), null))
            }
        }
        scope.launch {
            // Battery poll (2026-08-31): the BARE device-info READ (G2CC §10's
            // live-confirmed form — the f4-sub-request form comes back without
            // the device-info block on the real CFW). First ask ~5 s after
            // start, then once a minute; onNotifyPacket parses f4.12/13 from
            // every sid-0x09 response, unsolicited 09-01 updates included.
            var first = true
            while (isActive) {
                delay(if (instant) 60 else if (first) 5_000 else 60_000)
                val st = _state.value                  // one snapshot for the READ and the telemetry read
                if (st.started) {
                    first = false
                    controlQueue.trySend(CtlWork.Settings(sessionEpoch.get(), SettingsMsg.deviceInfoQuery(0)))
                    // 0.64 (`HANDOFF.md` §75.4 call 5; §74 A1): one telemetry read a poll while the page
                    // traffic is wanted, so the journal can set `presents` against `transferUs` (frames
                    // counted against frames sent to the panel) once a minute. FIRMWARE.md §3, op 1 on
                    // field 112: it records no status. Fire-and-forget like the probe's read: a fresh
                    // non-zero request id, so it can complete neither an id-0 waiter (FLAGS_SET, op 5)
                    // nor another read's; NO waiter is registered, so nothing can park on it — the
                    // router journals each reply as a `glass` note whoever asked, and a lost reply costs
                    // one reading. Not while the shell sleeps (the page traffic's rule, §42), and only
                    // on a build that answers.
                    if (pollTelemetryOn() && pageTrafficWanted(st) && damageCaps?.has(DamageMsg.FEATURE_TELEMETRY) == true) {
                        val id = nextTelemetryId()
                        controlQueue.trySend(CtlWork.BothArms(sessionEpoch.get(), SettingsMsg.SID, "damage poll telemetry $id") {
                            DamageMsg.control(DamageMsg.OP_TELEMETRY, id) })
                    }
                }
            }
        }
        scope.launch {
            while (isActive) {
                delay(if (instant) 20 else 1_000)
                watchdogTick()
                if (teeMirror) {
                    val now = nowMs()
                    mirrorSim.tick(now)
                    // the model is the one thing that knows when the lease
                    // would have failed open: derive the lease state from it,
                    // as the sim transport does (review round 1, a4)
                    if (_state.value.started) {
                        val held = mirrorSim.leaseHeld(Arm.LEFT, now) && mirrorSim.leaseHeld(Arm.RIGHT, now)
                        if (!held) setLease(false, "lease expired in the model — renewals did not reach the wire (fail-open)")
                        else setLease(true, "lease held (model)")
                    }
                }
                if (running) onMaintenanceTick()
            }
        }
    }

    // ------------------------------------------------------------------ watchdog (§40)
    private var quietTicks = 0
    private var watchdogProbed = false

    /**
     * G2CC's response-gap watchdog, in this transport's terms (Adam,
     * 2026-09-06: *"the watchdog thing is fine"* — `HANDOFF.md` §38.5, §40).
     * The glasses answer something every few seconds while a session is up
     * — the 4 s keepalive's ack at the least, image acks while painting, the
     * 60 s READ's response — so a run of [WATCHDOG_QUIET_TICKS] ticks with
     * NO inbound packet on either arm is a session that has stopped
     * answering with its link still up: G2CC saw exactly that (its EvenHub
     * slot ended in silence, 2026-07-21) and recovered every time by
     * rebuilding the session. Its shape is kept: a cheap acked PROBE write
     * first (the carrier text refresh — an ack proves the page is alive when
     * a keepalive ack alone would not), and the restart only when the probe
     * is not answered either, [WATCHDOG_PROBE_TICKS] later. Ticks, not
     * elapsed time, so the instant test transport runs the same rule.
     *
     * Never while the page traffic sleeps ([pageTrafficWanted], 0.64): the
     * shell asleep — the firmware's Silent Mode, a refusal-streak sleep or a
     * rest — has its own wake; the keepalive that made quiet meaningful has
     * stopped on purpose; a rebuild under Silent Mode makes a page the
     * firmware ends again; and the probe itself is a carrier refresh into a
     * page that may have ended (§42). Until 0.64 this read the glasses' own
     * flag alone, so a sleep the transport's flag did not show (a refusal
     * streak; a rest) was probed about 13 s in — and rebuilt about 23 s in
     * when the probe went unanswered, before the shell's own 60 s check; with
     * the page alive the probe was acked and the watchdog acted as a 13 s
     * carrier refresh. Now the shell's paced check or an input event is the
     * one way back from every sleep, and a link that goes stale during one is
     * found at that wake. Never before a session is up. Each new session
     * starts its own count, so a pair that stays quiet is asked once per
     * session — the keeper's pacing, not a loop of its own.
     */
    private suspend fun watchdogTick() {
        val st = _state.value                  // one snapshot for `started` and the page-traffic test
        if (!running || !st.started || !pageTrafficWanted(st)) {
            quietTicks = 0; watchdogProbed = false
            return
        }
        val quietMs = nowMs() - lastInboundAtMs
        // the instant transport's keepalive runs every 50 ms: its quiet bound
        // is ten of those, well past a loaded test JVM's scheduling jitter (a
        // 40 ms bound restarted healthy sessions under the whole battery)
        if (quietMs < (if (instant) 500L else WATCHDOG_QUIET_MS)) {
            quietTicks = 0; watchdogProbed = false
            return
        }
        quietTicks++
        if (!watchdogProbed && quietTicks >= WATCHDOG_QUIET_TICKS) {
            watchdogProbed = true
            Log.w(name, "no packet from the glasses for ${quietMs / 1000} s — probing the page with a carrier refresh")
            emitNote("watchdog", "no response for ${quietMs / 1000} s — probe sent")
            controlQueue.trySend(CtlWork.Hub(sessionEpoch.get(), EvenHubMsg.carrierTextUpgrade(0), null))
            return
        }
        if (watchdogProbed && quietTicks >= WATCHDOG_QUIET_TICKS + WATCHDOG_PROBE_TICKS) {
            quietTicks = 0; watchdogProbed = false
            emitNote("watchdog", "no response for ${quietMs / 1000} s, probe unanswered — rebuilding the session")
            restartSession("no response from the glasses for ${quietMs / 1000} s (watchdog)", endLink = true)   // stage BW: a quiet link is suspect — ended
        }
    }

    /** Non-blocking: the flush enters the image lane's queue in CALL order,
     *  which is what makes fid order == wire order. Backpressure is
     *  [LinkState.inFlight] against [LinkState.window] (the shell's pump gates
     *  on it) plus the window semaphore inside the lane. */
    override suspend fun submit(flush: FlushRequest): Long {
        check(_state.value.started) { "submit before start()" }
        // P5 item 8 (boundary-clear F3): the latch `restartSession` writes first, which `cacheCheck` and `telemetry`
        // read too. The published state says started until the disconnect has returned (two in turn on the phone), and
        // the lane failed a flush taken in that window at once: the shell rolled it back and submitted it again, a
        // round trip with nothing on the air. Thrown here, the pump's catch drops it with a `link` note and a rollback.
        // (Publishing the end before the disconnect instead lets the keeper's stop() write a lease release into arms
        // still connected — the cache the carry rule keeps would go with it.)
        check(started) { "the session is ending" }
        val id = flushIds.incrementAndGet()
        imageQueue.trySend(ImgWork.Flush(sessionEpoch.get(), id, flush))
        return id
    }

    /** `FIRMWARE.md` §3, op 4 CACHE_INFO: the record RIGHT answers with, for the shell's check of
     *  an atlas upload. One control round trip; nothing is sent on a build that cannot answer. */
    override val cacheCheckSupported: Boolean get() = true

    /** R2 (RH-7): this host holds the lease: `setLeaseWanted(false)` writes the release (op 5's FB_RELEASE). */
    override val leaseOnDemand: Boolean get() = true

    override suspend fun cacheCheck(): DamageMsg.Telemetry? {
        if (!started) return null
        if (damageCaps?.has(DamageMsg.FEATURE_TELEMETRY) != true) return null
        val epoch = sessionEpoch.get()
        val t = telemetryRead(epoch, op = DamageMsg.OP_CACHE_INFO, label = "atlas check")
        if (t != null) heapAtlas(epoch, t)       // build W: the session's first answer is heap3's `atlas` point
        return t
    }

    override suspend fun telemetry(label: String): DamageMsg.Telemetry? {
        if (!started) return null
        if (damageCaps?.has(DamageMsg.FEATURE_TELEMETRY) != true) return null
        // R3 (review 2, 2A-2): this is the shell's cache count (`cache count`, `stage check`) and its only
        // reader — bounded at three asks. The start's reset check, the arming's reads and the atlas
        // read-back stay unbounded: the reset check reads a null as the session's end, and the read-back's
        // bound was ruled not built in R3.
        return telemetryRead(sessionEpoch.get(), op = DamageMsg.OP_TELEMETRY, label = label, askBound = COUNT_ASK_BOUND)
    }

    /**
     * P5 item 15 (the identity-guard sweep's IG-1, its corrected fix): the glasses keep their 16-deep fid ring for as
     * long as they are up — the fork's context is a singleton that a link, a lease or a CREATE leaves alone — while a
     * new transport instance (a phone process restarted, a PC standby claim) starts its fids at 1. Its first deltas
     * then hit fids the last instance left in the ring and are skipped in silence (`DESIGN.md` §8.2, `cfw_diag`'s
     * exact-hit rule): the measured session start's whole first paint is one delta with fid 1, and nothing on the host
     * sees the skip. Mode 7 sub 0 clears the ring on both lenses, so one is sent at every start, after the warmup's ack.
     *
     * The allocator is NOT restarted: after the clear the firmware's baseline is 0 and the session's first image is a
     * keyframe, which rebaselines, so a delta with any fid is taken without a flag; within one instance the fids keep
     * running (and `FidSequenceTest`'s wrap pin keeps reaching the wrap). Awaited in the warmup's shape — one deferred on
     * every copy, re-sent on the warmup's pacing, ended by the ack or the session's sweep — because the next image is
     * the session's keyframe, whose drain would wait on an un-awaited clear's lost ack. Any end of the wait other than
     * the session's own lets the start go on, with one `control` note: a refusal, a first copy released by the
     * second's ack (§34), a write that failed. Not sent when this session's READ says Silent Mode (§36): the session
     * the wake rebuilds sends it. The firmware fact the wait rests on (the image result is sent before the decode is
     * queued, whatever the body's first byte) is graded in the P5 part c build report.
     */
    private suspend fun clearFidRingAtStart(epoch: Long) {
        if (_state.value.glassesSilent) {          // one read: the start's READ (or a push since) set it
            emitNote("control", "fid-ring clear not sent at the session start: the glasses say Silent Mode is on — " +
                "the session the wake rebuilds sends it")
            return
        }
        // g2flash/patches/zlib_glue.c :: mode 7 sub 0 (~/damage-cfw f20bac9, zlib_glue.c 477–493): clears the sticky
        // flags, the allocator's failure flag, the fid ring and baseline, and the refusal record (fields 23–25), on both
        // lenses through the deferred path; no display change
        val clear = CfwModes.diag(0)
        val cleared = CompletableDeferred<Unit>()
        imageQueue.trySend(ImgWork.Raw(epoch, clear, cleared))
        val reask = scope.launch {
            while (true) {
                delay(if (instant) 200L else STALL_REPORT_MS)
                if (cleared.isCompleted) break
                Log.w(name, "fid-ring clear unacked after ${STALL_REPORT_MS} ms — sending again; a later ack releases the earlier write (§34)")
                emitNote("control", "the fid-ring clear went unacked for ${STALL_REPORT_MS / 1000} s — " +
                    if (window.availablePermits == 0) "queued again (the window has no free slot)" else "sent again")
                imageQueue.trySend(ImgWork.Raw(epoch, clear, cleared))
            }
        }
        val why = try {
            cleared.await(); null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            e.message ?: e.toString()
        } finally {
            reask.cancel()
        }
        // the session's own end is the caller's to report (its epoch test); anything else is said here and the start
        // goes on exactly as it did before this gate. `fids` is the image lane's; nothing else is queued on it while
        // the start is in progress (submit is refused until `started`), so this read is a journal number only.
        if (why != null && epoch == sessionEpoch.get() && running)
            emitNote("control", "the fid-ring clear at the session start was not confirmed: $why; this instance's fids continue at ${fids.peek()}")
    }

    override suspend fun clearDiagFlags() {
        imageQueue.trySend(ImgWork.ClearDiag(sessionEpoch.get()))
    }

    override suspend fun stop() {
        val epoch = sessionEpoch.incrementAndGet()   // everything older is stale
        // §42 (2026-09-09): a stop after a LINK LOSS has no link to release the
        // lease through — the write into the dropped arm failed as a `control`
        // fault at every one of the day's rebuilds, and the release that did
        // reach the surviving arm freed that lens's texture cache for nothing:
        // the keeper re-acquires within seconds (a renewal, which keeps the
        // cache — settings_ext.c FB_ACQUIRE) and the 90 s fail-open covers a
        // rebuild that never comes. The release goes out only while the link
        // is up: a deliberate stop (the app's shutdown, a target switch).
        val linkUp = _state.value.connected
        running = false
        started = false
        // Sweep FIRST (round 3 D1): fail every pending ack, restore the window
        // permits, and drain both queues loudly — a lane parked on a permit
        // that a link which is gone will never return would otherwise deadlock this
        // stop and every future start on the same instance.
        sweepSession("$name stopped")
        withContext(NonCancellable) {
        if (workersLaunched && linkUp) {
            // AWAIT the release actually reaching the wire — a fixed sleep lost
            // it behind a mid-flight keyframe's wire-mutex hold (round 2 #6),
            // leaving the glasses leased/frozen up to the 90 s fail-open. The
            // select also completes if the transport scope itself ends (the
            // lanes' finally-drains fail `released` on the way out; the onJoin
            // arm is the last-resort if death races the enqueue) — round 3 D3.
            val released = CompletableDeferred<Unit>()
            controlQueue.trySend(CtlWork.Lease(epoch, SettingsMsg.OP_FB_RELEASE, released))
            awaitReleaseWrite(released, "at stop")
        }
        leaseLinkEnded(nowMs())            // §54
        try {
            disconnectLink()
        } catch (e: Exception) {
            Log.w(name, "disconnect: ${e.message}")
        }
        // P5 item 16: under the mirror's monitor, after the epoch moved (this stop's first line) — see writePacket
        if (teeMirror) synchronized(mirrorSim) { mirrorSim.linkReset() }
        sayStaleTees("at the stop")
        // stage BW: a stop in the gap after a kept restart ended the kept link just above — the mark goes with it
        updateState { it.copy(started = false, leaseHeld = false, connected = false, carrierUp = false, detail = "", linkKept = false) }
        if (!_events.tryEmit(TransportEvent.Link(false, "$name stopped", atMs = eventClock())))
            Log.e(name, "Link(false) after stop DROPPED (buffer full)")
        }
    }

    /** Wait for a queued lease RELEASE to reach the wire — or for the
     *  transport scope to end first (the lanes' finally-drains fail
     *  `released` on the way out; the onJoin arm is the last resort if death
     *  races the enqueue — round 3 D3). A failed write is reported, never
     *  thrown: the caller is tearing the session down either way and the
     *  90 s fail-open covers the lease. Shared by stop() and the failed-start
     *  rollback (review §29). */
    private suspend fun awaitReleaseWrite(released: CompletableDeferred<Unit>, where: String) {
        try {
            val job = scope.coroutineContext[kotlinx.coroutines.Job]
            if (job == null) {
                released.await()
            } else {
                kotlinx.coroutines.selects.select<Unit> {
                    released.onAwait { }
                    job.onJoin {
                        Log.w(name, "transport scope ended before the release write $where — " +
                            "the 90 s fail-open covers the lease")
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(name, "lease release write $where failed: ${e.message}")
        }
    }

    /** End-of-session sweep: fail every in-flight ack (releasing its window
     *  permit — invariant: map membership <=> permit held), then drain both
     *  queues, completing everything exceptionally. LOUD by construction. */
    private fun sweepSession(why: String) {
        // a start() that is, or is about to be, parked on the capability gate
        // is a waiter too (round 4 D1, round 5 F2): the sentinel waits in the
        // CONFLATED rendezvous for it
        if (startInProgress) {
            capabilityChannel.trySend(SWEPT + why)
            preludeChannel.trySend(SWEPT + why)
        }
        // snapshots through toArray: a concurrent removal between toList()'s size() and its iterator threw here,
        // and a throw out of the sweep left the link end unreported (2026-09-15 review)
        for (id in ArrayList(pendingAcks.keys)) {
            val p = pendingAcks.remove(id) ?: continue
            if (p.windowed) window.release()
            p.done.completeExceptionally(LintError("$why (msgId $id un-acked)"))
        }
        for ((id, p) in ArrayList(pendingSettings.entries)) {
            if (pendingSettings.remove(id, p)) Log.w(name, "settings write '${p.label}' msgId $id unanswered: $why")
        }
        settingsSeqByMsgId.clear()
        // msgIds are per session: a stale id left here named a NEW session's unknown ack as a
        // "LATE ack, N ms after it was released" with an elapsed time from the session before it
        // (2026-09-16 review — the field's own doc already said "cleared per session")
        recentlyReleased.clear()
        for (id in ArrayList(telemetryWaiters.keys)) telemetryWaiters.remove(id)?.completeExceptionally(LintError("$why (telemetry $id unanswered)"))
        updateState { it.copy(inFlight = WINDOW - window.availablePermits) }
        while (true) {
            val w = imageQueue.tryReceive().getOrNull() ?: break
            failImgWork(w, why)
        }
        while (true) {
            val w = controlQueue.tryReceive().getOrNull() ?: break
            failCtlWork(w, why)
        }
    }

    private fun failImgWork(w: ImgWork, why: String) {
        when (w) {
            is ImgWork.Flush -> {
                if (!_events.tryEmit(TransportEvent.FlushDone(w.id, false, 0, 0, why)))
                    Log.e(name, "FlushDone for swept flush ${w.id} DROPPED (buffer full)")
            }
            is ImgWork.Raw -> w.done?.completeExceptionally(LintError(why))
            is ImgWork.ClearDiag -> Log.w(name, "diag clear dropped: $why")
        }
    }

    private fun failCtlWork(w: CtlWork, why: String) {
        when (w) {
            is CtlWork.Hub -> w.awaitAck?.completeExceptionally(LintError(why))
                ?: Log.w(name, "control message dropped: $why")
            is CtlWork.Lease -> w.written?.completeExceptionally(LintError(why))
                ?: Log.w(name, "lease op ${w.op} dropped: $why")
            is CtlWork.Settings -> w.failed?.complete(why)
                ?: Log.w(name, "settings write dropped: $why")
            is CtlWork.Launch -> w.failed?.complete(why)
                ?: Log.w(name, "prelude write dropped: $why")
            is CtlWork.BothArms -> {
                Log.w(name, "${w.label} dropped: $why")
                w.failed?.complete(why)          // the doc on BothArms.failed says so; a swept caller must not park
                w.rightFailed?.complete(why)     // P5 item 9: neither copy was written
            }
        }
    }

    /** Subclasses call this when the physical link ends out from under a
     *  session (BLE disconnect): sweeps so nothing waits on acks that will
     *  never come, and surfaces the loss (round 3 D1). */
    protected fun onLinkDown(reason: String, linkKept: Boolean = false) {
        // stage BW: a deliberate restart that kept the radio link clears the session the same way, and says so
        if (linkKept) Log.w(name, "session ended for a rebuild: $reason") else Log.e(name, "link down: $reason")
        // the session is over: clear the latches like stop() does, or the
        // maintenance loops keep writing into a link that is gone and the next
        // start() is refused as "already started" (round 4 D2). The lease
        // cannot be released through a link that is gone — the fail-open is the
        // backstop, and the shell is told so.
        running = false
        started = false
        sessionEpoch.incrementAndGet()     // the session is over: queued work is stale
        leaseLinkEnded(nowMs(), reason)    // §54: the last seconds' lease writes may not have arrived; a timeout is marked
        // P5 item 2 (boundary-clear F1, its fix 3): the state says ended BEFORE the sweep fails the work in flight —
        // the shell judges each swept failure by `linkUpAndSteady()`, and a loop that handled one before this flip
        // read a steady link and counted the link end toward a resync or a halt
        updateState { it.copy(connected = false, started = false, leaseHeld = false, flagsInForce = 0, carrierUp = false) }
        sweepSession("link down: $reason")
        // P5 item 16: under the mirror's monitor, after the epoch moved above — a packet of the message in progress
        // that is written after this is not applied (writePacket); the next stop or start says how many
        if (teeMirror) synchronized(mirrorSim) { mirrorSim.linkReset() }
        if (!_events.tryEmit(TransportEvent.Link(false, reason, atMs = eventClock()))) {
            Log.e(name, "Link-down event DROPPED (buffer full)")
        }
    }

    // ------------------------------------------------------------------ image lane
    private suspend fun imageLane() {
        try {
            for (work in imageQueue) {
                if (work.epoch != sessionEpoch.get()) {
                    failImgWork(work, "stale session work dropped (epoch ${work.epoch}, now ${sessionEpoch.get()})")
                    continue
                }
                if (!running) {
                    failImgWork(work, "transport not running")
                    continue
                }
                try {
                    when (work) {
                        is ImgWork.Flush -> laneFlush(work)
                        is ImgWork.Raw -> {
                            // R4 item 5: null = a re-sent copy whose wait had already ended — not written
                            val final = writeImage(work.image, work.epoch, unlessDone = work.done)
                            if (final != null) completeAsync(final, flushId = -1, bytes = work.image.size,
                                t0 = nowMs(), done = work.done)
                        }
                        is ImgWork.ClearDiag -> {
                            writeImage(byteArrayOf(7, 0), work.epoch)
                            tracker.resync()
                            fids.restart()
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    failImgWork(work, "image lane cancelled")
                    throw e
                } catch (e: Exception) {
                    Log.e(name, "image lane error", e)
                    when (work) {
                        is ImgWork.Flush -> _events.emit(TransportEvent.FlushDone(
                            work.id, false, 0, 0, e.message ?: e.toString()))
                        is ImgWork.Raw -> work.done?.completeExceptionally(e)
                        is ImgWork.ClearDiag -> emitFault("diag", "clear failed: ${e.message}")
                    }
                }
            }
        } finally {
            // the lane is ending (scope cancelled): nothing queued can ever run
            // — say so to every waiter rather than leave it parked (round 3 D3)
            while (true) {
                val w = imageQueue.tryReceive().getOrNull() ?: break
                failImgWork(w, "image lane terminated")
            }
        }
    }

    private suspend fun laneFlush(work: ImgWork.Flush) {
        val t0 = nowMs()
        // §73: read HERE, where the ack clock starts and before anything of this flush is written
        // (a wide flush's drain below waits out exactly the flushes this would have seen)
        val alone = window.availablePermits == WINDOW && openAckClocks.get() == 0
        if (work.request.ops.isNotEmpty() && work.request.ops.all { it is DisplayOp.CacheWrite || it is DisplayOp.CacheWrite2 }) {
            // §40: the texture atlas — each mode-12 (or, on contract 2, mode-19) message is
            // its own image (no fid, no batch); the flush completes on the LAST one's ack,
            // and a refusal anywhere fails the flush loudly like any other
            try {
                var final: PendingAck? = null
                var bytes = 0
                for (op in work.request.ops) {
                    val payload = if (op is DisplayOp.CacheWrite) op.payload else (op as DisplayOp.CacheWrite2).payload
                    // build C1 (`FIRMWARE.md` §5.9): a mode-19 list goes deflated as mode 25 where ZWRITE is in force and
                    // the deflated form is smaller; a refusal turns mode 25 off for the session ([zwriteJudge])
                    val image = if (op is DisplayOp.CacheWrite2) zwriteOrList(payload) else payload
                    final = writeImage(image, work.epoch)
                    bytes += image.size
                    // §54: the writer is on record once the bytes left, acked or not —
                    // a chunk that left may have landed
                    val w = work.request.writer
                    updateState { it.copy(cacheWriter = w) }
                }
                completeAsync(final, work.id, bytes, t0, done = null, sample = AckSample(alone, floor = false, epoch = work.epoch), wroteAt = nowMs())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.emit(TransportEvent.FlushDone(work.id, false, nowMs() - t0, 0, e.message ?: e.toString()))
            }
            return
        }
        if (work.request.ops.isEmpty() && work.request.tail.isNotEmpty()) {
            // build C2: a batch with nothing to draw — an owed answer, the lone SETTLE (P7), a re-send — goes alone: one
            // sub-message as its own image, more as a batch. No fid.
            try {
                val t = work.request.tail
                // build C2-FD (decisions AM.2): a tail BIND no longer covers is dropped — here nothing else is in the flush
                if (!tailStillBound(t, alone = true)) { completeAsync(null, work.id, 0, t0, done = null); return }
                val image = if (t.size == 1) t[0] else CfwModes.batch(t, engine = true, bind = true)
                val final = writeImage(image, work.epoch)
                completeAsync(final, work.id, image.size, t0, done = null, sample = AckSample(alone, floor = true, epoch = work.epoch), wroteAt = nowMs())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.emit(TransportEvent.FlushDone(work.id, false, nowMs() - t0, 0, e.message ?: e.toString()))
            }
            return
        }
        // state to hand back if the WRITE fails after the encode consumed fids
        // (round 5 F3): the glasses never saw them
        var firstFid = fids.peek()
        var lastBefore = tracker.last
        var seededBefore = tracker.seeded
        var encodeReached = false
        var flushWritten = false
        // P5 item 10: the depth this flush goes out at — 1 for a wide flush whose drain ended, more after a nudge
        var depth = 1
        try {
            // §8.2 #4: a wide flush drains the pipeline and runs at depth 1.
            if (work.request.wide) depth = drainForWide()
            if (fids.wrapPending) {
                // a previous flush ended on 0xFFFE and its clear did not reach
                // the wire: the firmware still holds the old baseline — clear
                // before anything else goes out
                writeImage(byteArrayOf(7, 0), work.epoch)
                tracker.resync()
                fids.clearWrap()
            }
            // §8.2 #6 handled BEFORE encoding (round 3 D2): a flush must never
            // SPAN the 0xFFFE -> 1 wrap — a mode-7 clear cannot ride inside a
            // mode-8 batch, and a post-wrap fid issued without one FID001s on
            // the host (and would f_skip on the glasses). If the fids left
            // before the wrap cannot cover this flush, clear the firmware's
            // ring now, restart the sequence, and encode entirely post-wrap.
            val rects = work.request.ops.count { it is DisplayOp.Delta || it is DisplayOp.StereoPair }
            if (Geometry.FID_MAX - fids.peek() + 1 < rects) {
                writeImage(byteArrayOf(7, 0), work.epoch)
                tracker.resync()
                fids.restart()
            }
            firstFid = fids.peek(); lastBefore = tracker.last; seededBefore = tracker.seeded
            encodeReached = true
            // the emit's budget is stated at the depth the flush goes out at (GG-2's pointer: 1, or 2 after a nudge)
            val encoded = Emit.encode(work.request, fids, tracker,
                window = if (work.request.wide) depth else WINDOW)
            // build C1 (`FIRMWARE.md` §5.6, ruling 4 of `HANDOFF.md` §81): a write that meets an open instance's area
            // CLOSEs that instance first, in the same batch; with nothing open the image is the encoder's, unchanged
            val closed = withMotionCloses(work.request, encoded.image)
            // build C2 (§6.5's batch order): the local rules' tail after every drawing sub — in the batch, or, behind a
            // bare keyframe, as the next image in stream order
            val (image, after) = withTail(closed, work.request.tail)
            val first = writeImage(image, work.epoch)
            val final = if (after != null) writeImage(after, work.epoch) else first
            flushWritten = true
            // the flush is on the wire: its completion is its own, whatever
            // happens to the wrap clear below (round 7 D4). Build C2-FA (decisions AG.3): a bare keyframe and its tail
            // are judged by both acks — the keyframe's refusal fails the flush as the tail's would
            completeAsync(final, work.id, image.size, t0, done = null, sample = AckSample(alone, floor = true, epoch = work.epoch),
                first = if (after != null) first else null, wroteAt = nowMs())
            if (fids.wrapPending) {
                // the flush ended EXACTLY on 0xFFFE: the mode-7 sub-0 clear
                // resets the FIRMWARE's fid ring, flags and lastFid; the host
                // tracker resyncs with it so the next flush starts fresh at 1
                writeImage(byteArrayOf(7, 0), work.epoch)
                tracker.resync()
                fids.clearWrap()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (flushWritten) {
                // only the post-write wrap clear can fail here; the flush
                // itself landed. wrapPending stands, the next flush retries.
                emitFault("wrap", "fid wrap clear not written: ${e.message} — retried before the next flush")
                return
            }
            if (encodeReached) {
                // the encode may have consumed fids the glasses never saw. A
                // throw BEFORE the encode (a failed wrap clear) touched no fid
                // and must leave wrapPending standing for the next retry
                // (round 6): rewinding would drop it and the next delta would
                // present the wrong baseline in silence.
                tracker.rewind(lastBefore, firstFid, seededBefore)
                fids.rewind(firstFid)
            }
            sessionPenalty = true
            _events.emit(TransportEvent.FlushDone(work.id, false, nowMs() - t0, 0,
                e.message ?: e.toString()))
        }
    }

    /**
     * Build C1, the phone's rule of `FIRMWARE.md` §5.6 (ruling 4, `HANDOFF.md` §81): a flush whose writes meet an open
     * instance's area on a lens carries a CLOSE of that instance at the head of its batch, so the batch's own present
     * shows the write (the lens would otherwise keep painting the instance over it). "Open" is the mirror's: it applies
     * exactly this transport's bytes (a PLAY not closed in its stream). A bare keyframe closes every instance itself
     * (decision A.8). A write the transport cannot bound — a cached glyph run or a v1 cached image, whose extents live in
     * the cache — counts from its origin to the panel's right and bottom edges. More CLOSEs than the batch's count holds
     * become one CLOSE of every instance; past that the encoder's own limit refuses the flush, loudly. Build C1's ruling
     * B-N5: a CLOSE is added only while ENGINE is in force (RIGHT's flags) — a CLOSE the glasses refuse (15) ends the
     * batch and takes every write in it with it (§4); and the compositor keeps one sub-message of the count back while
     * the mirror holds an instance open ([LensPanels.motionOpen]), so one CLOSE of every instance always fits.
     * Build C3, stage DP2: a slot in [FlushRequest.held] is left open — its owner holds the write in the shadow (a
     * transition's arriving frame, `FIRMWARE.md` §7.3, §7.11).
     */
    private fun withMotionCloses(req: FlushRequest, image: ByteArray): ByteArray {
        if (_state.value.flagsInForce and DamageMsg.FLAG_ENGINE == 0) return image
        val open = synchronized(mirrorSim) { Arm.entries.associateWith { mirrorSim.motionWindows(it) } }
        if (open.values.all { it.isEmpty() }) return image
        if (image[0].toInt() == 6 || req.ops.any { it is DisplayOp.Keyframe }) return image
        val slots = motionClosesMet(open, motionWriteRects(req.ops), req.held)
        if (slots.isEmpty()) return image
        val subs = ArrayList<ByteArray>()
        var i = 2
        repeat(image[1].toInt() and 0xFF) {
            val n = (image[i].toInt() and 0xFF) or ((image[i + 1].toInt() and 0xFF) shl 8)
            subs += image.copyOfRange(i + 2, i + 2 + n)
            i += 2 + n
        }
        val closes = if (subs.size + slots.size > 0xFF) listOf(CfwModes.motionClose(CfwModes.MOTION_ALL)) else slots.map { CfwModes.motionClose(it) }
        val out = CfwModes.batch(closes + subs, engine = true)
        if (out.size > Geometry.MODE8_MAX) throw LintError("BUD002 flush ${out.size} B with its motion CLOSEs exceeds the firmware cap ${Geometry.MODE8_MAX}")
        emitNote("motion", "a flush meets open instance(s) ${slots.joinToString()} — CLOSE first, in its batch (§5.6)")
        return out
    }

    /**
     * Build C2 (`FIRMWARE.md` §6.5's batch order): [image] with the local rules' [tail] after every sub-message it holds
     * — a mode-8 batch grows by the tail; any other image (a bare keyframe) goes first and the tail follows as the next
     * image (one sub-message alone, more as a batch), so the order is the same. A batch past the firmware's cap is
     * refused loudly, as [withMotionCloses] refuses one.
     */
    private fun withTail(image: ByteArray, tail: List<ByteArray>): Pair<ByteArray, ByteArray?> {
        if (tail.isEmpty()) return image to null
        if (!tailStillBound(tail, alone = false)) return image to null      // build C2-FD (decisions AM.2)
        if (image[0].toInt() != 8) return image to (if (tail.size == 1) tail[0] else CfwModes.batch(tail, engine = true, bind = true))
        val subs = ArrayList<ByteArray>()
        var i = 2
        repeat(image[1].toInt() and 0xFF) {
            val n = (image[i].toInt() and 0xFF) or ((image[i + 1].toInt() and 0xFF) shl 8)
            subs += image.copyOfRange(i + 2, i + 2 + n)
            i += 2 + n
        }
        val out = CfwModes.batch(wm.damage.core.local.LocalRules.batchOrder(subs, tail), engine = true, bind = true)
        if (out.size > Geometry.MODE8_MAX) throw LintError("BUD002 flush ${out.size} B with its local-input tail exceeds the firmware cap ${Geometry.MODE8_MAX}")
        return out to null
    }

    /**
     * Build C1, mode 25 (`FIRMWARE.md` §5.9; spec §2 row 23): the deflated form of the mode-19 message [list19], or the
     * message itself. Deflated while ZWRITE is in force (the flags RIGHT reported, the ladder's stage 1 or more on a
     * bit-8 build), not withdrawn this session ([zwriteJudge]), the list within the 16,384 B inflate and the deflated
     * form smaller. Nothing waits on it (C3 OM-1F, Part EQ): a refused one is a missing write, and field 17's count,
     * which the shell reads, is its one judge — the shell writes it again.
     */
    private fun zwriteOrList(list19: ByteArray): ByteArray {
        if (_state.value.flagsInForce and DamageMsg.FLAG_ZWRITE == 0) return list19
        if (list19.size < 5 || list19[0].toInt() != 19 || list19.size - 1 > CfwModes.ZWRITE_MAX) return list19
        synchronized(zwLock) {
            if (zwriteOff) return list19
            val z = CfwModes.zwrite(list19)
            return if (z.size < list19.size) z else list19
        }
    }

    private val zwLock = Any()
    /** A RIGHT refusal of mode 25 this session: every cache write from here is mode 19. */
    private var zwriteOff = false
    /** RIGHT's refusal record as the last telemetry record carried it (fields 23–25; null: none on record). */
    private var zwRecord: Triple<Int, Int, Long>? = null

    /**
     * C3 X4T item 2 (`C3-V2T-review.md` 2, decisions AT (2)), as C3 OM-1 left it (Part EJ 4): a cache-write message
     * submitted now goes deflated when ZWRITE is in force and mode 25 is not withdrawn this session — nothing the
     * transport sent before holds it plain ([zwriteOrList]; a list past the inflate, or one that does not shrink, goes
     * raw whatever this says — the shell checks the first).
     */
    override fun nextListDeflates(): Boolean {
        if (_state.value.flagsInForce and DamageMsg.FLAG_ZWRITE == 0) return false
        synchronized(zwLock) { return !zwriteOff }
    }

    /** A session start: mode 25 is allowed again; the record is the reset check's (read before ZWRITE is armed). */
    private fun zwriteSessionStart() = synchronized(zwLock) { zwriteOff = false }

    /**
     * Spec §2 row 23, C3 OM-1F (Part EQ): RIGHT's telemetry record [t], read ONCE for the refusal record. A record that
     * NEWLY names mode 25 (it differs from the one before it; the session's first is the reset check's, read before
     * ZWRITE is armed, so a refusal standing from earlier is the baseline) while ZWRITE is in force turns mode 25 off for
     * the session, said once. Nothing is sent again: the record cannot say which write it names, and the refused write
     * is missing from field 17's count, which the shell reads — the count is its one judge. The count finds the interval
     * short; the staged records and first-time atlas messages of that interval are written again (then as mode 19); a
     * transition's write is not (RIGHT's END CRC keyframes).
     */
    private fun zwriteJudge(t: DamageMsg.Telemetry) {
        val ref = t.refusal
        val rec = ref?.let { Triple(it.mode and 0x7F, it.reason, it.seq) }
        val withdrawn = synchronized(zwLock) {
            val before = zwRecord
            zwRecord = rec
            val withdraw = rec != null && rec.first == CfwModes.ZWRITE_MODE && rec != before && !zwriteOff &&
                _state.value.flagsInForce and DamageMsg.FLAG_ZWRITE != 0
            if (withdraw) zwriteOff = true
            withdraw
        }
        if (withdrawn) emitNote("glass", "mode 25 refused by RIGHT (${ref!!.describe()}) — this session writes mode 19 from " +
            "here, and nothing is sent again: the refused write is missing from field 17's count, which the shell's count finds " +
            "short; the staged records and first-time atlas messages of its interval are written again (a transition's write " +
            "is not: RIGHT's END CRC keyframes)")
    }

    // ------------------------------------------------- build C1's A-S1, the phone's half (`C1-R5-decisions.md`)
    /* A restart of the glasses that RAM survives while the engine's busy word is held leaves the word held for the
     * rest of that boot (`FIRMWARE.md` §5.9's open survival point): every cache write is refused 14 until the glasses
     * restart, and nothing the phone sends clears it. The phone reads it from RIGHT's refusal record (fields 23–25) in
     * each telemetry record: a NEW record naming a cache write (mode 12, 19 or 25) refused 14 counts one; a cache write
     * taken (field 17 moved) or refused for another reason ends the run. Two refusals with no present between them
     * leave one record, so the count is a lower bound: the notice can come later than the third refusal, never
     * earlier. At [CACHE_BUSY_RUN] in a row it is said ONCE per session, as a fault (the shell journals it and shows a
     * notice), and nothing is sent because of it. Only on a build with the engine (features bit 7): elsewhere a cache
     * write holds no engine word, so no 14 names one. The session's first record is the baseline: a refusal already on
     * record (sticky) is not this session's. */
    private val busyLock = Any()
    /** The refusal record (mode, reason, sequence) and field 17 the last RIGHT record carried. Kept across sessions. */
    private var busyRecord: Triple<Int, Int, Long>? = null
    private var busyGen: Long? = null
    /** Cache writes refused 14 in a row as the records show them, this session. */
    private var busyRun = 0
    private var busySaid = false
    private var busyBaseline = true

    private fun cacheBusySessionStart() = synchronized(busyLock) { busyRun = 0; busySaid = false; busyBaseline = true }

    private fun cacheBusyJudge(t: DamageMsg.Telemetry) {
        if (damageCaps?.has(DamageMsg.FEATURE_ENGINE) != true) return
        val ref = t.refusal
        val rec = ref?.let { Triple(it.mode and 0x7F, it.reason, it.seq) }
        val gen = t.cacheGen
        var say: Int? = null
        synchronized(busyLock) {
            val newRecord = rec != null && rec != busyRecord
            val taken = gen != null && busyGen != null && gen != busyGen
            busyRecord = rec
            if (gen != null) busyGen = gen
            if (busyBaseline) { busyBaseline = false; return }
            if (taken) busyRun = 0
            if (newRecord && rec!!.first in CACHE_WRITE_MODES) busyRun = if (rec.second == REASON_BUSY) busyRun + 1 else 0
            if (busyRun >= CACHE_BUSY_RUN && !busySaid) { busySaid = true; say = busyRun }
        }
        say?.let { n ->
            emitFault("uploads", "the glasses are refusing uploads and need a restart: $n cache writes in a row were refused " +
                "as busy (reason 14, the last ${ref!!.describe()}); nothing is sent again because of it")
        }
    }

    /** The previous flush's completion job (image-lane confined): each
     *  completion joins it first, so FlushDone events leave in SUBMISSION
     *  order by construction — acks arrive in wire order, but the completion
     *  coroutines would otherwise race for a dispatcher thread (round 3: an
     *  order-sensitive test flaked under load). A failed or swept predecessor
     *  completes too, so the join can never outlive the session. */
    private var lastCompletion: kotlinx.coroutines.Job? = null

    /** Await the final ack off-lane so the lane pipelines the next flush. */
    /** P5 item 10: a wide flush's drain parked behind un-acked messages — when it parked, the permits it has taken so
     *  far, and the nudge the stall tick completes. One object, so the tick reads the three in one read. */
    private class DrainPark(val sinceMs: Long) {
        val taken = java.util.concurrent.atomic.AtomicInteger(0)
        val nudge = CompletableDeferred<Unit>()
    }
    @Volatile private var drainPark: DrainPark? = null

    /**
     * §8.2 #4: a wide flush drains the pipeline — every slot back — and goes out at depth 1. Returns the depth it goes
     * out at. With nothing in flight this is the drain as it always was, line for line.
     *
     * P5 item 10 (the wait-no-escape sweep's finding 1, with its three corrections): the drain waited for every slot,
     * and one held by a message whose ack was lost comes back only on a LATER image ack (§34) — which the drain itself
     * kept from being written: no image went out until the msgId counter came round (~14 min on the phone, modeled),
     * the stall reported and nothing done. So the acquires run in a child job and the lane waits for its end OR a nudge
     * the stall tick completes (`launchMaintenance`: the drain parked, no image ack for the stall bound, at least one
     * slot taken). On the nudge the child is cancelled and exactly the permits it took are released; the flush is
     * written at the depth the held slots leave it (2 behind one lost ack) and its first ack releases the earlier
     * message as lost (`releaseEarlierImagePendings`). Pacing and a send; the ack decides. This changes a recorded
     * decision for the drain case only (`IMPLEMENTATION.md`: the window-full-no-ack stall is reported, never acted on).
     */
    private suspend fun drainForWide(): Int {
        if (window.availablePermits == WINDOW) {
            repeat(WINDOW) { window.acquire() }
            repeat(WINDOW) { window.release() }
            return 1
        }
        val park = DrainPark(nowMs())
        var released = false
        try {
            return kotlinx.coroutines.coroutineScope {
                val child = launch { repeat(WINDOW) { window.acquire(); park.taken.incrementAndGet() } }
                drainPark = park
                val drained = kotlinx.coroutines.selects.select<Boolean> {
                    child.onJoin { true }
                    park.nudge.onAwait { false }
                }
                if (!drained) child.cancelAndJoin()
                // after the join `taken` is exact: an acquire cancelled while suspended takes no permit
                val n = park.taken.get()
                repeat(n) { window.release() }
                released = true
                if (n == WINDOW) return@coroutineScope 1                   // every slot came back (the ack beat the nudge)
                val depth = WINDOW - n + 1
                val waited = (nowMs() - park.sinceMs) / 1000
                Log.w(name, "wide flush written at depth $depth: $waited s without an image ack, ${WINDOW - n} message(s) un-acked — " +
                    "its ack releases the earlier one (§34)")
                emitNote("stall", "wide flush written at depth $depth after $waited s without an image ack — its ack releases the earlier message")
                depth
            }
        } finally {
            if (drainPark === park) drainPark = null
            // the lane was cancelled while parked (the transport's scope ending): the child's permits go back with it
            if (!released) repeat(park.taken.get()) { window.release() }
        }
    }

    private fun completeAsync(
        final: PendingAck?, flushId: Long, bytes: Int, t0: Long,
        done: CompletableDeferred<Unit>?,
        /** Null = never an estimator observation (a raw image: its clock starts after its write). */
        sample: AckSample? = null,
        /** Build C2-FA (decisions AG.3): an earlier image of the same flush (a bare keyframe ahead of its tail), whose
         *  refusal fails the flush as [final]'s does. Image acks come in order on one arm, so when [final]'s is in, this
         *  one's is in too — or was released as lost by it (§34), and then [final] decides alone, as for a fragment. */
        first: PendingAck? = null,
        /** B082: when the last byte of the flush was handed to the radio (the `done` row's `wrote`). */
        wroteAt: Long = 0,
    ) {
        val prev = lastCompletion
        if (final == null) {
            lastCompletion = scope.launch {
                prev?.join()
                done?.complete(Unit)
                if (flushId >= 0) _events.emit(TransportEvent.FlushDone(flushId, true, 0, bytes, tookAtMs = t0, wroteAtMs = wroteAt, ackAtMs = nowMs()))
            }
            return
        }
        // the ack clock is open from here (on the lane) until this completion has taken its time:
        // closed BEFORE the FlushDone leaves, so the flush the shell submits on it reads the lane as
        // clear, and in the `finally` so a failed or cancelled completion cannot leave it open —
        // an open clock that never closed would make every later flush "not isolated" for good
        openAckClocks.incrementAndGet()
        lastCompletion = scope.launch {
            var open = true
            fun close() { if (open) { open = false; openAckClocks.decrementAndGet() } }
            try {
                prev?.join()          // inside the try: a cancelled join still
                val last = final.done.await()   // fails `done` below, never parks it
                val firstAck = first?.let { p ->
                    try { p.done.await() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
                }
                // the first refusal of the flush's images is its answer (the keyframe's, then the tail's)
                val ack = firstAck?.takeIf { it.errorCode != null } ?: last
                onImageDelivered()
                val ackAt = nowMs()
                val ackMs = ackAt - t0
                close()
                if (ack.errorCode != null) {
                    sessionPenalty = true
                    val which = if (ack !== last) " on the flush's first image (its tail's ack: ${last.statusText})" else ""
                    done?.completeExceptionally(LintError("ImgResCmd ${ack.statusText} (${ack.errorCode})$which"))
                    if (flushId >= 0) _events.emit(TransportEvent.FlushDone(flushId, false, ackMs,
                        bytes, "ImgResCmd ${ack.statusText} (${ack.errorCode})$which — damage recomputes with a fresh fid",
                        tookAtMs = t0, wroteAtMs = wroteAt, ackAtMs = ackAt))
                } else {
                    updateEma(ackMs, bytes, sample)
                    done?.complete(Unit)
                    if (flushId >= 0) _events.emit(TransportEvent.FlushDone(flushId, true, ackMs, bytes, tookAtMs = t0, wroteAtMs = wroteAt, ackAtMs = ackAt))
                    // build W: the session's first acknowledged flush is heap3's `first-frame` point (a launched read)
                    if (flushId >= 0 && sample != null) heapFirstFrame(sample.epoch)
                }
            } catch (e: Exception) {
                close()
                done?.completeExceptionally(e)
                if (flushId >= 0) _events.emit(TransportEvent.FlushDone(flushId, false,
                    nowMs() - t0, bytes, e.message ?: e.toString()))
            } finally {
                close()
            }
        }
    }

    /**
     * One CFW image buffer -> sequential ImgRawMsg fragment messages (<=3800 B),
     * bulk to the LEFT arm. Fragments write back-to-back, each holding a window
     * slot until its ack arrives — up to WINDOW un-acked messages ride the link.
     * Returns the FINAL fragment's pending ack (flush completion).
     */
    private suspend fun writeImage(image: ByteArray, atEpoch: Long, unlessDone: CompletableDeferred<Unit>? = null): PendingAck? {
        require(image.isNotEmpty()) { "empty image buffer" }
        bindGate(image)                    // build C2: no mode 27, 28 or 26 sub 3..5 without bit 10 and BIND in force
        effectsGate(image)                 // build C3: no 26/8, 27/4 or kind 3 without bit 11 and EFFECTS in force
        pulseGate(image)                   // build C4: no 26/9 without bit 13 and PULSE in force
        engineRefusals.wrote(image)        // decisions BS.3: a mode 26 with more of its batch behind it, for the next reads
        lastImageAtMs = nowMs()
        if (sessionPenalty) {
            sessionPenalty = false
            wire.withLock { nextSessionLocked(afterFailure = true) }
        }
        val sess = wire.withLock { nextSessionLocked(afterFailure = false) }
        var index = 0
        var off = 0
        var finalPending: PendingAck? = null
        while (off < image.size) {
            val end = minOf(off + Geometry.MAX_IMAGE_FRAGMENT, image.size)
            window.acquire()
            if (atEpoch != sessionEpoch.get()) {
                // the session ended while we waited for a slot (the sweep is
                // what returned it): never write a stale message into the next
                // driver's session (round 3 D8)
                window.release()
                throw LintError("session ended while waiting for a window slot")
            }
            // R4 item 5 (review 3B open finding (b)): a start image's re-sent copy (the warmup, the fid-ring clear) waits
            // here behind a full window; once the wait it was queued for has ended (an earlier copy's ack, a refusal, the
            // sweep), it is not written — the slot goes back at once. Read after the slot is taken: a copy can be queued
            // behind a full window before the wait ends and reach this line after.
            if (index == 0 && unlessDone?.isCompleted == true) {
                window.release()
                Log.i(name, "a re-sent start image (${image.size} B) not written: the wait it was queued for has ended")
                return null
            }
            updateState { it.copy(inFlight = WINDOW - window.availablePermits) }
            var registered: Pair<Int, PendingAck>? = null
            try {
                wire.withLock {
                    val id = nextMsgIdLocked()
                    val msg = EvenHubMsg.imageFragment(id, sess, image.size, index,
                        image.copyOfRange(off, end))
                    val pending = PendingAck(-1, windowed = true)
                    registerPending(id, pending)
                    registered = id to pending
                    if (end == image.size) finalPending = pending
                    for (p in AaFrame.frame(nextSeqLocked(), EvenHubMsg.SID,
                            EvenHubMsg.FLAG_REQUEST, msg)) {
                        writePacket(Arm.LEFT, p, atEpoch)
                    }
                }
            } catch (e: Exception) {
                // The fragment never fully left, so its ack can never arrive:
                // the entry must go WITH the permit — invariant: map membership
                // <=> permit held (round 3 D7: a stale entry double-released
                // the permit a counter cycle later). Release only if we, not a
                // racing ack, removed it.
                val r = registered
                if (r == null || pendingAcks.remove(r.first, r.second)) window.release()
                updateState { it.copy(inFlight = WINDOW - window.availablePermits) }
                throw e
            }
            off = end
            index++
        }
        return finalPending
    }

    /** msgId cycles 1..249: a WEDGED pending (lost ack) whose id comes around
     *  again must fail LOUDLY and free its window slot, not be silently
     *  overwritten with the slot leaked and the late ack misrouted (review
     *  round 2 #2). Callers hold `wire`. */
    private fun registerPending(id: Int, pending: PendingAck) {
        pending.seq = ++pendingSeq
        val prior = pendingAcks.put(id, pending)
        if (prior != null && !prior.windowed) {
            // A CONTROL message never acked holds no window slot, so its
            // counter-cycle is a fact for the journal, not a fault for the
            // status bar and never an error notice on the glasses. Measured
            // 2026-09-05 (§34): 45 of the phone journal's 53 "lost ack" faults
            // over five days were msgIds 3–8 at session start — the carrier
            // CREATE re-sends of the eaten-message class (§12), whose SHARED
            // answer had long arrived through a sibling copy.
            val eaten = prior.shared?.isCompleted == true
            val text = if (eaten) "msgId $id: the control message under it was never acked itself; its re-send was (the eaten-message class)"
                else "msgId $id: a control message was never acked (no window slot held)"
            Log.w(name, text)
            emitNote("control", text)
            prior.done.completeExceptionally(LintError(text))
            return
        }
        if (prior != null) {
            Log.e(name, "msgId $id reused while its ack is still pending — the original " +
                "message's ack was LOST; failing it and freeing its slot")
            emitFault("ack", "msgId $id pending across a full counter cycle (lost ack)")
            if (prior.windowed) {
                window.release()
                updateState { it.copy(inFlight = WINDOW - window.availablePermits) }
            }
            prior.done.completeExceptionally(
                LintError("ack for msgId $id never arrived (counter cycled)"))
        }
    }

    // wire-mutex-confined counter helpers (callers hold `wire`). msgId never
    // takes the value 0: it is a 1-byte field that stops being acked past 255 and whether
    // real firmware accepts 0 is unverified — 1..249 dodges the question.
    private fun nextMsgIdLocked(): Int { msgId = msgId % 249 + 1; return msgId }
    private fun nextSeqLocked(): Int { aaSeq = (aaSeq + 1) and 0xFF; return aaSeq }
    private fun nextSessionLocked(afterFailure: Boolean): Int {
        session = (session + if (afterFailure) 3 else 1) % 250
        if (session == 0) session = 1
        return session
    }

    // ------------------------------------------------------------------ control lane
    private suspend fun controlLane() {
        try {
            for (work in controlQueue) {
                if (work.epoch != sessionEpoch.get()) {
                    failCtlWork(work, "stale session control work dropped")
                    continue
                }
                // P5 item 8 (boundary-clear F3, the lanes' half): a session that is ending writes nothing more. Between
                // `restartSession`'s first lines and its link-down the published state still says started, so the
                // maintenance loops, a probe or the shell enqueue for that session and the epoch above passes; the
                // Hub, Settings, BothArms and Launch arms wrote into arms being disconnected. Failed through
                // `failCtlWork`, so a waiter completes and the drop is a log line. The Lease arm decides for itself:
                // a RELEASE must pass while not running (stop, the failed start's rollback), an ACQUIRE does not.
                if (!running && work !is CtlWork.Lease) {
                    failCtlWork(work, "transport not running")
                    continue
                }
                try {
                    when (work) {
                        is CtlWork.Hub -> {
                            val pending = PendingAck(-1, windowed = false).also { it.shared = work.awaitAck }
                            var registeredId = -1
                            try {
                                wire.withLock {
                                    val id = nextMsgIdLocked()
                                    registerPending(id, pending)
                                    registeredId = id
                                    val payload = restampMsgId(work.payload, id)
                                    for (p in AaFrame.frame(nextSeqLocked(), EvenHubMsg.SID,
                                            EvenHubMsg.FLAG_REQUEST, payload)) {
                                        writePacket(Arm.RIGHT, p, work.epoch)
                                    }
                                }
                            } catch (e: Exception) {
                                // a message that never fully left has no ack to
                                // wait for: its entry must not linger to resurface
                                // as a spurious lost-ack fault a cycle later
                                if (registeredId >= 0) pendingAcks.remove(registeredId, pending)
                                throw e
                            }
                            // NEVER await the ack inline (round 3 D3): a lost ack
                            // would park the lane and every lease renewal behind
                            // it — the one thing this lane exists to prevent. The
                            // watcher forwards to the caller off-lane, and a swept
                            // or counter-cycled pending is reported, never thrown
                            // into the scope (round 3 D5: that faults on Android).
                            val awaiting = work.awaitAck
                            scope.launch {
                                try {
                                    val ack = pending.done.await()
                                    if (awaiting != null) awaiting.complete(ack)
                                    else if (ack.errorCode != null)
                                        emitFault("control", "${ack.statusText} (${ack.errorCode})")
                                } catch (e: Exception) {
                                    if (awaiting != null) awaiting.completeExceptionally(e)
                                    else Log.w(name, "control ack never arrived: ${e.message}")
                                }
                            }
                        }
                        is CtlWork.Settings -> try {
                            wire.withLock {
                                val id = nextMsgIdLocked()
                                val seq = ++settingsSeq
                                settingsSeqByMsgId[id] = seq
                                if (work.ackWanted) {
                                    val prior = pendingSettings.put(id, PendingSettings(work.payload, work.label, work.retry, seq))
                                    if (prior != null) {
                                        // never answered across a whole msgId cycle: a fact,
                                        // never a stall (the slot it held is nothing)
                                        val text = "settings write '${prior.label}' msgId $id never answered (counter cycled)"
                                        Log.w(name, text)
                                        emitNote("control", text)
                                    }
                                }
                                val payload = restampMsgId(work.payload, id)
                                for (p in AaFrame.frame(nextSeqLocked(), SettingsMsg.SID,
                                        SettingsMsg.FLAG_REQUEST, payload)) {
                                    writePacket(Arm.RIGHT, p, work.epoch)
                                }
                            }
                        } catch (e: Exception) {
                            work.failed?.complete(e.message ?: e.toString())
                            throw e
                        }
                        is CtlWork.BothArms -> wire.withLock {
                            // each arm acts on (and answers) its own copy; each write is
                            // attempted on its own so an arm that is gone does not keep
                            // the other from its copy
                            val id = nextMsgIdLocked()
                            val payload = work.payload(id)
                            var everyArm = true
                            for (arm in Arm.entries) {
                                try {
                                    for (p in AaFrame.frame(nextSeqLocked(), work.sid, 0x20, payload)) writePacket(arm, p, work.epoch)
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e                     // the lane is ending: not a write failure
                                } catch (e: Exception) {
                                    everyArm = false
                                    Log.w(name, "${work.label} not written to $arm: ${e.message}")
                                    emitNote("probe", "${work.label} not written to $arm: ${e.message}")
                                    work.failed?.complete("$arm: ${e.message}")
                                    if (arm == Arm.RIGHT) work.rightFailed?.complete("$arm: ${e.message}")
                                }
                            }
                            if (everyArm) work.written?.complete(Unit)
                        }
                        is CtlWork.Launch -> try {
                            wire.withLock {
                                val id = nextMsgIdLocked()
                                preludeMsgId = id          // known before the bytes leave
                                for (p in AaFrame.frame(nextSeqLocked(), LaunchMsg.SID,
                                        LaunchMsg.FLAG_REQUEST, LaunchMsg.prelude(id))) {
                                    writePacket(Arm.RIGHT, p, work.epoch)
                                }
                            }
                        } catch (e: Exception) {
                            work.failed?.complete(e.message ?: e.toString())
                            throw e
                        }
                        is CtlWork.Lease -> {
                            if (work.op == SettingsMsg.OP_FB_ACQUIRE && (!running || !leaseWanted)) {
                                // a renewal that slipped past stop()'s running=false
                                // must not re-lease glasses just released (round 3
                                // D10); the epoch guard above catches the rest.
                                // 0.64 (the P4 review's finding 12): nor one that slipped past
                                // the release of a sleep — the renewal loop tests `leaseWanted`
                                // and THEN enqueues, `setLeaseWanted(false)` sets it and then
                                // enqueues, so the queue could hold RELEASE then ACQUIRE: a
                                // fresh acquire into a rest, and a lapse 88 s later. Decided
                                // here, where the write would happen, from the flag as it stands.
                                work.written?.complete(Unit)
                            } else {
                                // Fire-and-forget by design (settings_ext.c:
                                // MagicRandom 0 is consumed before the stock
                                // decoder discards the field) — pure writes, can
                                // never wedge behind a stuck ack.
                                try {
                                    wire.withLock {
                                        // §54: the session's first acquire decides the atlas
                                        // carry-over from the record BEFORE it joins the record
                                        if (work.op == SettingsMsg.OP_FB_ACQUIRE) decideLeaseCarry(nowMs())
                                        for (arm in Arm.entries) {
                                            val nonce = (nowMs() and 0xFFFF).toInt()
                                            try {
                                                if (work.op == SettingsMsg.OP_FB_ACQUIRE) leaseAttempted(arm, nowMs())   // C1-Q: before the write
                                                for (p in AaFrame.frame(nextSeqLocked(), SettingsMsg.SID,
                                                        SettingsMsg.FLAG_REQUEST, SettingsMsg.control(work.op, nonce))) {
                                                    writePacket(arm, p, work.epoch)
                                                }
                                                leaseWritten(arm, work.op, nowMs())
                                            } catch (e: Exception) {
                                                // §42: a RELEASE is best effort per arm — an arm that
                                                // is gone cannot take it and needs none (its lease
                                                // fails open); the other arm still gets its own. An
                                                // ACQUIRE that cannot reach an arm is a real fault.
                                                if (work.op != SettingsMsg.OP_FB_RELEASE) throw e
                                                Log.w(name, "lease release not written to $arm: ${e.message} — its lease fails open")
                                            }
                                        }
                                    }
                                    work.written?.complete(Unit)
                                } catch (e: Exception) {
                                    work.written?.completeExceptionally(e)
                                    throw e
                                }
                                if (work.op == SettingsMsg.OP_FB_ACQUIRE)
                                    setLease(true, "FB lease acquired/renewed (both arms)")
                            }
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    failCtlWork(work, "control lane cancelled")
                    throw e
                } catch (e: Exception) {
                    Log.e(name, "control lane error", e)
                    failCtlWork(work, e.message ?: e.toString())
                    emitFault("control", e.message ?: e.toString())
                }
            }
        } finally {
            while (true) {
                val w = controlQueue.tryReceive().getOrNull() ?: break
                failCtlWork(w, "control lane terminated")
            }
        }
    }

    /** Rebuild an EvenHub/settings payload with field 2 = [id]. Payloads are
     *  built with msgId 0 by callers; the lanes own the real counter. */
    private fun restampMsgId(payload: ByteArray, id: Int): ByteArray {
        val fields = Pb.fields(payload)
        val parts = ArrayList<ByteArray>(fields.size)
        for (f in fields) {
            // fixed32/fixed64 land in the varint slot of Pb.fields and would
            // re-encode as WIRE TYPE 0 — silent corruption. No control payload
            // carries them today; the first that does must fail LOUDLY here,
            // not on the glass (review 2026-09-01 L8).
            require(f.wireType == 0 || f.bytes != null) {
                "restampMsgId cannot re-encode field ${f.field} (wire type ${f.wireType}) — extend the codec first"
            }
            parts += when {
                f.field == 2 && f.varint != null -> Pb.v(2, id)
                f.varint != null -> Pb.v(f.field, f.varint)
                else -> Pb.l(f.field, f.bytes!!)
            }
        }
        return Pb.cat(parts)
    }

    /** One acked image message. The two all-size EMAs (the chrome's throughput readout) take
     *  every one; the floor and the transfer term are [LinkEstimator]'s, fed only by [sample]
     *  (`HANDOFF.md` §73: the floor from small flushes, the transfer term from big ones — the
     *  all-sizes EMAs cannot tell a slow radio from a fast one, two thirds of all flushes sit on
     *  the same floor on either path, §31.6/§32 — and only from a flush that was alone on the lane
     *  in the session that is still running). */
    private fun updateEma(ackMs: Long, bytes: Int, sample: AckSample? = null) {
        if (sample != null && sample.epoch == sessionEpoch.get())
            estimator.sample(bytes, ackMs, sample.isolated, sample.floor)
        updateState { s ->
            val a = 0.3
            s.copy(
                ackMsEma = s.ackMsEma * (1 - a) + ackMs * a,
                bytesPerSecEma = if (ackMs > 0)
                    s.bytesPerSecEma * (1 - a) + (bytes * 1000.0 / ackMs) * a else s.bytesPerSecEma,
                floorMsEma = estimator.floorMs,
                transferMsPerKbEma = estimator.transferMsPerKb,
                floorSamples = estimator.floorSamples,
                transferSamples = estimator.transferSamples,
            )
        }
    }

    companion object {
        /** Decisions AZ.3: the lease ticks the reset check must still show past the time since it was asked for S_heard to
         *  be seeded from it — the acquire's delivery to the lens on a busy link, with room: 2 s (2,048 OS ticks). */
        const val SEED_SPARE_TICKS = 2_048L

        /** [withMotionCloses]' meet rule alone: the slots of the instances [open] on each lens whose areas one of [writes]
         *  (per lens: left, right) meets on that lens — none in [held]. The lane rig's frames call it too (`LaneRig.frame`;
         *  Music's stage L, the second review's finding 4). */
        fun motionClosesMet(open: Map<Arm, List<GlassFirmwareSim.MotionWindow>>, writes: List<Pair<wm.damage.core.geom.Rect, wm.damage.core.geom.Rect>>,
                            held: Set<Int>): java.util.TreeSet<Int> {
            val slots = java.util.TreeSet<Int>()
            for ((arm, windows) in open) {
                val left = arm == Arm.LEFT
                for (w in windows) if (w.slot !in held && w.areas.any { a -> writes.any { (l, r) -> (if (left) l else r).overlaps(a) } }) slots += w.slot
            }
            return slots
        }

        /** The rects each op of a batch writes, per lens (left, right) — [withMotionCloses]' bound. */
        fun motionWriteRects(ops: List<DisplayOp>): List<Pair<wm.damage.core.geom.Rect, wm.damage.core.geom.Rect>> {
            fun toEdge(x: Int, y: Int) = wm.damage.core.geom.Rect(maxOf(0, x), maxOf(0, y), maxOf(1, Geometry.PANEL_W - maxOf(0, x)), maxOf(1, Geometry.PANEL_H - maxOf(0, y)))
            return ops.mapNotNull { op ->
                when (op) {
                    is DisplayOp.Delta -> if (op.disparity == 0) op.box to op.box else op.box.translate(-op.disparity, 0) to op.box.translate(op.disparity, 0)
                    is DisplayOp.StereoPair -> op.left to op.right
                    is DisplayOp.Copy -> if (op.disparity == 0) op.dst to op.dst else op.dst.translate(-op.disparity, 0) to op.dst.translate(op.disparity, 0)
                    is DisplayOp.CopyPair -> op.dstL to op.dstR
                    is DisplayOp.Fill -> op.left to op.right
                    is DisplayOp.Lut -> op.left to op.right
                    is DisplayOp.DrawImage2 -> wm.damage.core.geom.Rect(op.xL, op.y, op.w, op.h) to wm.damage.core.geom.Rect(op.xR, op.y, op.w, op.h)
                    is DisplayOp.DrawText2 -> toEdge(op.xL, op.y) to toEdge(op.xR, op.y)
                    is DisplayOp.DrawText -> toEdge(op.x, op.y).let { it to it }
                    is DisplayOp.DrawImage -> toEdge(op.x, op.y).let { it to it }
                    is DisplayOp.Keyframe, is DisplayOp.Clip, is DisplayOp.PresentHint, is DisplayOp.CacheWrite, is DisplayOp.CacheWrite2 -> null
                }
            }
        }

        /** Faceclaw ships WINDOW_SIZE = 3 on exactly the CFW path (§8.1). */
        const val WINDOW = 3

        /** Marker the session-end clear pushes into the capability and prelude
         *  rendezvous (a leading NUL: no real answer can start with it). */
        private const val SWEPT = "\u0000swept: "

        /** The reference settles this long after both arms are up before the
         *  prelude (faceclaw sleepDuringConnectSettling(800)) — pacing, not a
         *  timeout; skipped when [instant]. */
        private const val PRELUDE_SETTLE_MS = 800L
        /** Re-ask pacing for the capability gate (2026-08-31): the firmware
         *  can eat a settings READ sent while it settles a previous session's
         *  context. Pacing, not a timeout — the gate never exits on time. */
        private const val CAPABILITY_REASK_MS = 2_000L
        /** Stage BW, the count as stage BWF has it (`BL-decisions.md` Part G item 2): on an adopted link, a start gate
         *  (the prelude, the capability READ, the CREATE) asked again this many times with no answer fails the start
         *  ([keptLinkGiveUp]); the give-up comes on the next tick, (this + 1) × [CAPABILITY_REASK_MS] = 12 s after the
         *  gate's first send. Measured on his phone (the logs pulled under `private/journal/`, reader a's finding 2):
         *  starts where the glasses still held the previous page waited for their own SYSTEM_EXIT before the CREATE was
         *  answered — 3, 3 and 5 re-asks on the first starts after an install (11-17 21:57, 11-19 11:17, 11-21 10:14)
         *  and 2 on a rest wake (11-21 12:41), about 4–10 s after the first CREATE; the two Silent Mode wakes on file
         *  (11-18 01:20, 11-21 12:07) had none, the CREATE answered under 1 s after the prelude. No prelude or READ
         *  re-ask in any pulled log. Five is past every measured case; it costs only a fallback that comes later. */
        const val KEPT_LINK_REASKS = 5
        /** Stage BWF (Part G item 3, reader b's finding 1): on an adopted link the warmup — LEFT's first answer since
         *  the last session — sent again this many times with no ack fails the start, on its own pacing
         *  ([STALL_REPORT_MS], 10 s): the give-up 30 s after its first send. No warmup re-send in any log pulled to
         *  this PC (none of the 18 starts' warmups there was sent twice). */
        const val KEPT_LINK_WARMUP_RESENDS = 2
        /** Stage BW: the words the restart note, the log and the keeper's status carry for a kept link. */
        const val LINK_KEPT_WORDS = "the link is kept"
        /** Package G: a service this router has no branch for, journaled frame by frame while the state says Silent Mode. */
        private const val SID_UNREAD_0D = 0x0d
        /** R3 (review 2, 2A-2): asks of one cache-count reading before it ends unanswered — the first and
         *  two re-asks, where the 0.64 journal line was written. A count, not a clock. */
        private const val COUNT_ASK_BOUND = 3
        /** `FORK.md` §3.2: a reset this soon after an arming disarms the feature until asked again. A placeholder until measured (M0.5 was dropped); Adam's to set. */
        private const val HOLD_BACK_MS = 120_000L
        /** Build C1's A-S1 (`C1-R5-decisions.md`): the cache writes refused 14 in a row that are said, once a session. */
        private const val CACHE_BUSY_RUN = 3
        /** `FIRMWARE.md` §4 and §5.9: the cache writes — modes 12 and 19, and 25 (mode 19 deflated). */
        private val CACHE_WRITE_MODES = setOf(12, 19, CfwModes.ZWRITE_MODE)
        /** `DamageMsg.REASONS` 14 (`FIRMWARE.md` §4; ruling R1.15): a cache write that could not claim the engine word. */
        private const val REASON_BUSY = 14
        /** Build C1: the ladder's top stage (spec §6.1) and the two flag bits it owns. */
        const val C1_TOP_STAGE = 3
        /** Build C4 (`FIRMWARE.md` §8.7): the ladder's top, stage 7 — what the stored stage and `probe c1=N` take (0..7). */
        const val LADDER_TOP_STAGE = 7
        /** Build C3 (§7.9): stage 5 = EFFECTS with stage 4's flags (0x7c). */
        const val EFFECTS_STAGE = 5
        /** Build C4 (§8.7): stage 6 = ROWS — stage 5's flags; what it adds is the phone's: it stages lists as text rows
         *  (§8.9). On a build without DamageCaps bit 12 a stored 6 arms 5. */
        const val ROWS_STAGE = 6
        /** Build C4 (§8.7): stage 7 = PULSE with stage 5's flags (0xfc). On a build without DamageCaps bit 13 a stored 7 arms
         *  6 (without bit 12 either: 5). */
        const val PULSE_STAGE = 7
        /** Build C2 (§6.8): stage 4 = BIND; its hold-back rule is also stage 5's, 6's and 7's. */
        const val BIND_STAGE = 4
        /** §6.8: "the first start on a later calendar day (04:00 local)". */
        const val DAY_STARTS_AT_HOUR = 4
        /** The order [armFeatures] arms the wanted bits in: lowest first, then BIND (bit 4), EFFECTS (6) and PULSE (7) last in
         *  the ladder's order (spec §6.2: stage 4's start is stage 3's plus its rung; §7.9 and §8.7: so are 5's and 7's). */
        val ARM_ORDER: List<Int> = (0 until 16).filter { it != 4 && it != 6 && it != 7 } + 4 + 6 + 7
        /** Build C1-P: the stage's file in the app's data directory (one line, the stage's digit). */
        const val C1_STAGE_FILE = "c1-stage"
        /** The ladder's stage whose own change is the 256 KiB cache (spec §6.1). */
        private const val LADDER_SIZE_STAGE = 2
        /** Build C1's ruling B-S2: the keyframes motion divergences may ask for per instance (a CRC mismatch's own). */
        const val MOTION_KEYFRAMES_PER_INSTANCE = 2
        const val C1_FLAGS = DamageMsg.FLAG_ZWRITE or DamageMsg.FLAG_ENGINE
        /** How far short of the predicted uptime a reading must fall to count as a reset
         *  (armFeatures): the two clocks' drift over a day and the reply's own latency are
         *  well inside it; a reset can hide inside it only if the glasses reset within this
         *  long of booting. */
        private const val RESET_SLACK_MS = 10_000L
        /** Package G (E7): 2^32 ticks in ms as `Telemetry.uptimeMs` converts them (ticks × 1000 / 1024) — 4,194,304,000,
         *  where the glasses' u32 tick comes round to 0 (`~/damage-cfw` cfw_context.h:257, damage_ext.c:366). */
        const val TICK_WRAP_MS = 4_294_967_296L * 1000 / 1024

        /** 0.64: how much of a frame a bounded note or `Log` line prints — enough for any short status
         *  message whole; the byte count is printed, so a longer frame is not passed off as complete. Since R2
         *  (item 7) the said-once notes are written whole in the journal and only their `Log` lines and the
         *  per-frame notes keep this bound. */
        const val UNHANDLED_HEX_MAX = 96
        /** Keys of the said-once set (`unhandledSaid`): a bare service id is 0..0xFF; these bits mark the
         *  three other classes — an EvenHub frame under an unknown flag (with the flag), a service-0x10
         *  command that is not a wear event (with the command id), a service-0x81 frame that is not protobuf,
         *  and (0.64 R2) a frame whose handler threw (with the service id), a battery value that is no level
         *  (with the source), a per-frame note's first frame past the bound (with the kind). */
        private const val UNHANDLED_FLAG_KEY = 0x100
        private const val UNHANDLED_WEAR_KEY = 0x200
        private const val UNHANDLED_CASE_KEY = 0x400
        private const val UNHANDLED_THREW_KEY = 0x800
        private const val UNHANDLED_LEVEL_KEY = 0x1000
        /** R2 (item 7): a per-frame note's first frame past [UNHANDLED_HEX_MAX] this session, by kind. */
        private const val UNHANDLED_LONG_KEY = 0x2000
        private const val LONG_WEAR_REPORT = 1
        private const val LONG_CASE_FRAME = 2
        /** R2 (RG-1): how many shapes of block-bearing frames that are not a READ's answer are said per
         *  session before one line says the rest are not listed. */
        const val DEVICE_INFO_SHAPES_MAX = 16
        /** R2 (RG-5): how many of the session's last telemetry request ids the second-copy rule remembers. */
        const val TELEMETRY_IDS_KEPT = 8
        /** Build C2-FA (decisions AG.4): the Damage bodies whose parse failure is journaled, each under its own note kind —
         *  the two reports the ruling names and their two siblings that fell to the same debug line (a reply, a presented
         *  notify). */
        private val UNPARSED_BODIES = listOf(DamageMsg.MOTION_FIELD to "motion", DamageMsg.APPLIED_FIELD to "applied",
            DamageMsg.TELEMETRY_FIELD to "glass", DamageMsg.PRESENTED_FIELD to "glass")

        /** §54, the bounded atlas skip. A lease write that left within this long of
         *  the link's end is not taken as arrived: the platform's write callback means
         *  its stack took the packet, the supervision timeout (5,000 ms in every
         *  parameter set the phone has reported, `HANDOFF.md` §47) is how long the
         *  last exchange can predate the report, and a lease write can queue behind
         *  a flush's fragments on the same arm (a 6 KB flush is ~25 packets, up to
         *  ~2.6 s at the slow 105 ms interval). Derived, not measured. */
        const val LINK_SETTLE_MS = 10_000L
        /** The two writes' own delivery (the old lease's last acquire, the new one) and
         *  the two clocks, taken off the firmware's 90 s expiry: a rebuild's acquire
         *  counts as a renewal only when the last acquire taken as arrived is younger
         *  than this. Derived, not measured. */
        const val LEASE_CARRY_MARGIN_MS = 10_000L
        const val LEASE_CARRY_WINDOW_MS = SettingsMsg.LEASE_EXPIRY_MS - LEASE_CARRY_MARGIN_MS
        /** Build C1-Q: past the firmware's expiry (`FIRMWARE.md` §3: 90,000 ticks, [SettingsMsg.LEASE_EXPIRY_MS]) by this
         *  much, an arm's last ACQUIRE attempted is taken as lapsed. It covers that acquire's delivery after its write —
         *  the lease runs from when the lens applied it, up to [LINK_SETTLE_MS] later (the same derivation) — and 5 s for
         *  the lens's tick against the phone's clock. It errs toward "not known fresh", which only delays the 256 KiB
         *  rung; the carry window errs the other way and is not this. Derived, not measured. */
        const val LEASE_FRESH_MARGIN_MS = LINK_SETTLE_MS + 5_000L
        const val LEASE_FRESH_AFTER_MS = SettingsMsg.LEASE_EXPIRY_MS + LEASE_FRESH_MARGIN_MS
        /** Acquire writes remembered per arm — renewals are 45 s apart, so two would do. */
        private const val LEASE_LOG_DEPTH = 8
        /** How a link end that may be a lens reboot reads in a transport's reason (§59): the phone's
         *  supervision timeout and link loss, a disconnect reason the platform could not name, and a
         *  host that reports no reason at all (BlueZ's property change). "ended by phone" and the
         *  deliberate restarts are not among them. */
        val REBOOT_LIKE_ENDS = listOf("supervision timeout", "link loss", ": reason ", "BlueZ Connected=false")

        /** Does an id-0 telemetry record answer the FLAGS_SET of [pending]? (`FIRMWARE.md` §3: the
         *  reply echoes request id 0 and carries the flags in force; RIGHT answers every control
         *  request twice, and op 5 CACHE_SIZE answers on id 0 as well.) Only the statuses a
         *  FLAGS_SET records are a refusal of one — 2 unsupported and 3 no lease; op 5's 4 (the
         *  cache is allocated) and 5 (outside the budget) used to read as "this arming was
         *  refused", so a carried cache's status-4 duplicate could drop DRAW2 for the session and
         *  cost a 60 KB re-upload (2026-09-15, second review). */
        fun flagsReplyAnswers(status: Long, flags: Long?, pending: Int?): Boolean =
            status == DamageMsg.STATUS_UNSUPPORTED.toLong() || status == DamageMsg.STATUS_NO_LEASE.toLong() ||
                (status == DamageMsg.STATUS_OK.toLong() && pending != null && flags == pending.toLong())

        /** Reporting threshold for the stall diagnostic — well past any
         *  measured ack (176 ms median, 7–13 KB/s); reports, never acts — except that a wide flush's
         *  drain parked this long behind no image ack is nudged (P5 item 10, `drainForWide`). */
        private const val STALL_REPORT_MS = 10_000L
        /** P5 item 10: the drain's nudge bound on an instant transport, the warmup re-send's instant pacing (200 ms):
         *  its acks come back within milliseconds, so a drain parked this long behind no ack is behind a lost one. */
        private const val DRAIN_NUDGE_INSTANT_MS = 200L
        /** How long a released msgId is remembered so its late ack is named. */
        private const val RELEASED_MEMORY_MS = 60_000L

        /** The watchdog (§40): inbound silence longer than this on a tick
         *  counts; [WATCHDOG_QUIET_TICKS] such ticks send the probe, and
         *  [WATCHDOG_PROBE_TICKS] more without an answer rebuild the session.
         *  A healthy session never passes ~5 s (the 4 s keepalive is acked —
         *  §34.3's count of never-acked control messages says so). ~12 s of
         *  silence to the probe, ~22 s to the rebuild; G2CC's were ~9 s and
         *  ~10 s more. */
        private const val WATCHDOG_QUIET_MS = 10_000L
        private const val WATCHDOG_QUIET_TICKS = 3
        private const val WATCHDOG_PROBE_TICKS = 10
    }
}
