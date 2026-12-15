package wm.damage.core.transport

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import wm.damage.core.geom.Rect

/**
 * The transport <-> shell seam — DESIGN.md §10 open item #12, the one interface
 * that cannot be refactored away later. Everything above it is the shell
 * (damage tracking, rasterization, compression); everything below it owns the
 * glasses (BLE links, the FB lease, msgId/seq/fid discipline, fragmentation,
 * event forwarding). The same interface is implemented by:
 *
 *   SimTransport        — the byte-exact firmware model (development, tests)
 *   BleTransport        — the real CFW path (:phone, banked until flash day)
 *   RemoteTransport     — this seam serialized over the network, so the shell
 *                         can live on the PC while the transport lives on the
 *                         phone or the bridge appliance, or vice versa
 *
 * Coordinates in [DisplayOp] are NOMINAL (single-frame); disparity is a per-op
 * property and the EMITTER builds the per-lens box pair (§3.4). Payloads arrive
 * already compressed (zlib(rle)) because compression is the shell's job (§10.1).
 * Fids are stamped by the transport at EMIT time, never at plan time (§8.2 #5).
 */
interface Transport {
    /** Everything the glasses say, plus transport-internal state changes. */
    val events: Flow<TransportEvent>

    /** Link + lease + pipeline state, updated continuously. */
    val state: StateFlow<LinkState>

    /** What the glasses are believed to hold, per lens — every replica draws
     *  this (HANDOFF.md §8.2). Exact for local transports (the bytes written
     *  are applied to a firmware model synchronously); a seam-fed mirror lags. */
    val mirror: LensPanels

    /** A gesture from a replica (mouse, touch, browser page) enters HERE, as a
     *  ring event on [events], so it reaches whichever shell drives this
     *  transport — a phone touch during a PC takeover included. Marked
     *  [TransportEvent.Input.injected]: it is no lens's gesture. */
    fun injectInput(type: Int)

    /** A typed LINE from a replica (phone strip, browser page, desktop
     *  preview) — the ring cannot type (TMUX.md verdict 1; the REMINDER.md
     *  open item, ported). Arrives as [TransportEvent.Text] on [events], so it
     *  reaches whichever shell drives; the focused window decides whether it
     *  accepts text (DamageWindow.onTypedText) and ALWAYS stages a confirm
     *  before anything runs. Default: refused loudly by the shell's router. */
    fun injectText(line: String) {}

    /** Push the panel-brightness setting to the glasses (2026-08-31): a
     *  sid-0x09 write on the control lane, fire-and-forget — the firmware
     *  restores its own value across reboots, so the shell re-pushes on every
     *  session start. Default: ignored (a transport with no panel). */
    fun setBrightness(auto: Boolean, level: Int) {}

    /** The connection priority the radio should hold (2026-09-12, `HANDOFF.md`
     *  §47): one of [ShellSettings.LINK_PRIORITIES] — "high" (Android's
     *  11.25–15 ms interval) or "balanced" (30–50 ms). The phone's transport
     *  asks the platform for it at connect time and asks AGAIN, paced,
     *  whenever the glasses move the link to slower parameters (measured
     *  2026-09-12: 105 ms / latency 4 for three hours, every flush ~470 ms
     *  slower). Default: no radio to ask. */
    fun setLinkPriority(name: String) {}

    /**
     * A Phase 0 measurement probe (`FORK.md` M0.1/M0.4/M0.5, `HANDOFF.md` §49),
     * reached only from the replica port's token-gated `probe` message
     * (`tools/glassdrive.py probe:NAME=VALUE`) — never from the shell:
     *
     *   diag   = show | hide   the firmware's diagnostic overlay (mode 7 sub 2 / 1)
     *   logger = on | off      the stock log stream on sid 0x0F ([wm.damage.core.wire.LoggerMsg])
     *   phy    = 2m | 1m       ask the radio for a PHY (the phone's transport only)
     *   telemetry = read       a Damage build's telemetry record (`FIRMWARE.md` §3)
     *   flags  = clear | probe | 0xNNNN   a Damage build's flag set (§3)
     *   cache  = info | miscount   the cache read-back (op 4); `miscount` is the shell's (0.64): one atlas
     *                          ack the glasses never saw is added to its cache-write ledger, so the count
     *                          reads one short and the notice / one re-send / keyframe path runs on glass.
     *                          Nothing new on the wire; sent only on Adam's word
     *   wear   = query         one WEAR_QUERY (op 7, [queryWear]) — the answer, if any, is a `wear` note (0.64)
     *   sim    = battery=N | charging=on|off | worn=yes|no | wearswitch=on|off | case=docked|out
     *                          the SIMULATOR's knobs ([SimTransport] only, 0.64): they move the firmware
     *                          model, never a radio, so the low-battery notice and the wear / case notes
     *                          can be driven on the SIM target. Any other transport says it runs no such probe
     *
     * Every probe is logged and journaled as a `probe` note; one this transport
     * cannot run says so. Default: none.
     *
     * One probe is not the transport's at all: `rest = on | off` (0.64, build 1 of rest mode) is the
     * SHELL's — `Shell.devProbe`, which both hosts' probe routes offer every probe to first.
     */
    fun devProbe(name: String, value: String) {
        wm.damage.core.util.Log.w("transport", "probe $name=$value: this transport runs no probes")
    }

    /**
     * `FIRMWARE.md` §3/§4 (2026-09-15, the second review): read the texture cache back from the
     * glasses — the size allocated, the write generation, the flags in force and the last
     * image-lane refusal. The ack for an image precedes its decode, so a cache write refused
     * (no memory for the allocation, DRAW2 not in force on the glasses, a record the firmware
     * puts outside the cache) is otherwise silent, and the shell would draw text from bytes the
     * glasses never took — the failure of 2026-09-15 12:54 with the atlas, on the right lens.
     * RIGHT answers; LEFT cannot (`CLAIMS.md`). Null when this transport or this build has
     * nothing to answer with, which is not a failure.
     */
    suspend fun cacheCheck(): wm.damage.core.wire.DamageMsg.Telemetry? = null

    /** The plain telemetry record (`FIRMWARE.md` §3, op 1 — no CRC): the cache generation the staging
     *  ledger counts against (`HANDOFF.md` §66), the flags in force, the refusal record. Same rules as
     *  [cacheCheck]: null when this transport or this build has nothing to answer with, or its session
     *  ended first. Throws [ReadingEnded] when the transport ended the reading without an answer (R3:
     *  its first write failed, or the glasses did not answer three asks) — the reading's cause, for the
     *  caller to say. */
    suspend fun telemetry(label: String = "telemetry"): wm.damage.core.wire.DamageMsg.Telemetry? = null

    /** Whether this transport can make that read at all. False here means "no radio of my own to
     *  ask with" (the seam's client) — which is a different fact from "this
     *  build has nothing to answer" and from "the read failed", and the shell says which
     *  (2026-09-15, the third review: all three arrived as one silent null). */
    val cacheCheckSupported: Boolean get() = false

    /** Build C3, stage X4T (`C3-decisions.md` AT (2)): whether a cache-write message submitted now would go deflated as
     *  mode 25 (`FIRMWARE.md` §5.9: ZWRITE in force, mode 25 not withdrawn this session). The shell reads it at two
     *  places: an Encode act, to choose the one combined message over DM-T's order (the in lists after the out PLAY); and
     *  a held lane's area (`stageOwnRecord`'s `whole`), to choose one message over pieces. False where this transport
     *  cannot say (a peer across the seam): either other form is never worse than a raw single message. */
    fun nextListDeflates(): Boolean = false

    /** Hold or drop the framebuffer lease on demand (2026-09-05, `HANDOFF.md`
     *  §36): the shell drops it while it is asleep — the glasses in the firmware's
     *  Silent Mode (with the lease held nothing paints anyway, and without it the
     *  stock firmware owns the display and the both-temple gesture again), or a
     *  rest of the shell's own (0.64). The shell never takes it back with this:
     *  every wake is a session rebuild (§37.0), and a session's `start()` wants
     *  its lease again — `true` is passed by tests only. Default: nothing to hold. */
    suspend fun setLeaseWanted(wanted: Boolean) {}

    /** Whether [setLeaseWanted] reaches a lease this host holds (R2, RH-7). False here, as
     *  [setLeaseWanted]'s own default holds nothing: the seam's client only logs it while the owner keeps
     *  the lease, the renewals and the lit frame. The shell takes a rest only where this is true — a rest
     *  that says "the lease is released" must be one. */
    val leaseOnDemand: Boolean get() = false

    /** Ask the glasses for their wear state (0.64; `SettingsMsg.wearQuery`, op 7 of the fork's field-101
     *  control). Fire-and-forget: the answer, when the glasses have one, arrives as [TransportEvent.Wear];
     *  no reply is a legal answer and nothing waits for one. True = the query was handed to the wire's
     *  queue for this session; false = nothing went out (no session, or a transport with no radio of its
     *  own to ask with) — a caller's note says which, never "sent" on a false. Default: nothing to ask. */
    fun queryWear(): Boolean = false

    /**
     * End the running session ON PURPOSE and report it as ended, so the
     * session keeper rebuilds it — prelude, capability READ, carrier CREATE,
     * lease, warmup, the shell's keyframe. Stage BW (Adam's word, 2026-11-25):
     * a transport whose radio link can be kept ([LinkState.linkKept]) keeps
     * it and the next start rebuilds the session over it; the others end the
     * link and the next start connects afresh. [endLink] ends it on every
     * transport: the watchdog's restart and the paced rebuild of a shell
     * asleep on refused frames (stage BWF: a kept link the glasses refuse
     * frames on would otherwise be kept again at every rebuild).
     * G2CC's recovery path (its response-gap watchdog reconnected and the
     * fresh session rebuilt the layout), adopted 2026-09-05 (`HANDOFF.md`
     * §37.0): leaving the firmware's Silent Mode ends the EvenHub session,
     * and nothing paints again until a CREATE — measured on glass, images
     * refused for four minutes after the glasses said they were awake. The
     * shell calls this on the wake, never a keyframe. Returns false, and does
     * nothing, when no session is started (or the transport cannot restart
     * its far end — the seam driver). Default: cannot.
     */
    suspend fun restartSession(reason: String, endLink: Boolean = false): Boolean = false

    /**
     * Bring the display up: capability gate (EVENCFW string must carry
     * img640/directfb/fbguard/imgz/rle — refuse loudly otherwise), carrier
     * CREATE (image container + full-screen dummy text container), FB lease
     * acquire on BOTH arms, and the sacrificial warmup frame ([warmupFrame],
     * a mode-6 payload — the boot splash, since the firmware silently drops
     * the first burst after CREATE).
     */
    suspend fun start(warmupFrame: ByteArray)

    /**
     * Submit one atomic flush (one mode-8 batch, or a bare keyframe). Enqueues
     * in call order and returns at once; the backpressure signal §5.13's
     * coalescing rides on is [LinkState.inFlight] against [LinkState.window],
     * which the shell's pump gates a submit on (the fragment window inside the
     * transport backs it). Completion (ack + measured latency, or failure)
     * arrives as [TransportEvent.FlushDone] carrying the returned id.
     */
    suspend fun submit(flush: FlushRequest): Long

    /** Build C1 (spec §6.1): mode-19 and mode-26 messages on the image lane, in order, only while ENGINE is in force
     *  (`CfwTransportBase.sendMotion`; the `motion` probe plays the test programs through it). False, with a `motion`
     *  note where the transport has one, when nothing was sent; [lastDone] then completes exceptionally. Default: a
     *  transport with no image lane of its own (the seam's client) sends nothing. */
    fun sendMotion(messages: List<ByteArray>, lastDone: kotlinx.coroutines.CompletableDeferred<Unit>? = null): Boolean {
        lastDone?.completeExceptionally(IllegalStateException("this transport has no image lane of its own to play motion on"))
        return false
    }

    /** Clear the CFW's sticky diagnostic flags + fid ring (mode 7 sub 0) —
     *  required at the deliberate fid wrap (§8.2 #6). */
    suspend fun clearDiagFlags()

    /** Release the lease and stop. The screen returns to stock. */
    suspend fun stop()

    /** True while a start() in progress has COMMITTED the far end — for the
     *  seam client, from the server's grant (the phone has yielded its shell)
     *  until the start completes or fails. The arbitration lets an engaged
     *  higher-priority path finish before a lower one tries. */
    val engaged: Boolean get() = false
}

/** The firmware answered and is not the CFW (or lacks a required capability):
 *  a refusal no retry can change. The session keeper goes terminal on it and
 *  the arbitration disables the path; every other start failure is retried. */
class CapabilityRefused(message: String) : wm.damage.core.geom.LintError(message)

/** R3 (review 2, 2A-2): a reading [Transport.telemetry] ended without an answer, and why. [asks] 0: its
 *  first write failed, so the glasses were never asked ([message] says why); above 0: asked that many
 *  times and not answered. A liveness decision by count, as "undelivered three times" is — no clock. */
class ReadingEnded(val asks: Int, message: String) : Exception(message)

/** One display operation inside a flush. Order matters: mode-8 sub-messages
 *  apply to the shadow in order, later ops win. */
sealed class DisplayOp {
    /** Mode-6 keyframe: [payload] = zlib(rle(packed full 640x480)). Rebaselines
     *  the fid sequence and seeds the shadow. */
    data class Keyframe(val payload: ByteArray) : DisplayOp()

    /** Mode-3 delta: [box] nominal, x4/x2-aligned; [payload] = zlib(rle(packed
     *  box pixels)); [disparity] on the 4 px ladder — 0 emits a flat delta,
     *  +d = far (L at x-d, R at x+d), -d = crossed/near. */
    data class Delta(val box: Rect, val payload: ByteArray, val disparity: Int = 0) : DisplayOp()

    /** Mode-9 rect copy, nominal coords; [disparity] shifts both rects per lens. */
    data class Copy(val src: Rect, val dst: Rect, val disparity: Int = 0) : DisplayOp()

    /** A mode-9 copy with EXPLICIT per-lens rects (§41): the slide that puts
     *  a flat cached draw at each lens's own x. Same size on both lenses;
     *  the firmware's copy is overlap-safe (draw.c rect_copy_4bpp). No fid. */
    data class CopyPair(val srcL: Rect, val dstL: Rect, val srcR: Rect, val dstR: Rect) : DisplayOp()

    /** A stereo delta with EXPLICIT per-lens boxes (same size, §3.2) — used for
     *  the vacated-strip cleanup a stereo region needs after a keyframe: the
     *  left lens clears the region's right inner strip while the right lens
     *  clears the left one, which box±d cannot express. */
    data class StereoPair(val left: Rect, val right: Rect, val payload: ByteArray) : DisplayOp()

    /** A mode-12 texture-cache write (§40) — one complete message, sent as
     *  its own image (mode 12 is not a batch sub-mode). A flush made only of
     *  these is the atlas upload; the transport writes them in order and
     *  completes on the last ack. Never mixed with the other ops. */
    data class CacheWrite(val payload: ByteArray) : DisplayOp()

    /** A mode-14 draw of cached glyphs at (x, y), FLAT — the firmware draws
     *  the same pixels into both lenses (§40). [text] is the string bytes
     *  `TextureCache.layout` produced; [options] the LUT top + flags. No fid. */
    data class DrawText(val fontOffset: Int, val x: Int, val y: Int, val options: Int, val text: ByteArray) : DisplayOp()

    /** A mode-13 draw of one cached image, flat, no fid (§40). */
    data class DrawImage(val cacheOffset: Int, val x: Int, val y: Int, val options: Int) : DisplayOp()

    // ---- contract 2 (`FIRMWARE.md` §4): per-lens draws, fills, the batch context. No fid on any of them.
    /** A mode-18 draw of cached glyphs through a 224-entry table at [font4] (4-byte units), the
     *  left lens at [xL], the right at [xR] — the per-lens form when they differ. */
    data class DrawText2(val font4: Int, val xL: Int, val xR: Int, val y: Int, val options: Int, val text: ByteArray) : DisplayOp()

    /** A mode-17 draw of a v2 image record at [off4] (4-byte units), per lens; [w]/[h] are the
     *  record's, for the encoder's bound. */
    data class DrawImage2(val off4: Int, val xL: Int, val xR: Int, val y: Int, val options: Int, val w: Int, val h: Int) : DisplayOp()

    /** A mode-21 fill of [left] on the left lens and [right] on the right (one size, one y) at
     *  [level] 0..15 — a black strip after a copy, a seam, a whole-panel reseed. */
    data class Fill(val left: Rect, val right: Rect, val level: Int) : DisplayOp()

    /** Stage P2: a mode-22 level table over [left] on the left lens and [right] on the right (one size): every pixel p
     *  becomes [table][p] (`FIRMWARE.md` §4) — the dim behind a popover. [table] is 16 entries 0..15. No fid. */
    class Lut(val left: Rect, val right: Rect, val table: IntArray) : DisplayOp()

    /** A mode-20 clip for the v2 ops after it in the same batch, per lens. */
    data class Clip(val left: Rect, val right: Rect) : DisplayOp()

    /** A mode-24 present hint: the batch's present sends rows [y0]..[y1] (inclusive) through the
     *  JBD4010's partial entry. The rows must cover every pixel the batch changed. */
    data class PresentHint(val y0: Int, val y1: Int) : DisplayOp()

    /** A mode-19 cache write (offsets in 4-byte units over the session's cache size) — one complete
     *  message, sent as its own image like [CacheWrite]. */
    data class CacheWrite2(val payload: ByteArray) : DisplayOp()
}

/** kind: DELTA rides the pipeline; KEYFRAME also rebaselines fid discipline. */
data class FlushRequest(
    val ops: List<DisplayOp>,
    val epoch: Long,
    val label: String = "",
    /** Rects exceed the pipelined budget: run with the window drained (§8.2 #4). */
    val wide: Boolean = false,
    /** §54: for a cache write, who is writing (the shell's own tag) — the transport
     *  remembers the last one ([LinkState.cacheWriter]). Nothing else reads it. */
    val writer: String = "",
    /** Build C2 (`FIRMWARE.md` §6.5's batch order, §6.7 P3, P7): the mode-27 and mode-26 sub 3..5 sub-messages the shell's
     *  local rules owe this batch, encoded — appended AFTER every drawing sub (and after the CLOSEs the transport puts at
     *  the head). With no ops, they go alone: one as its own image, more as a batch. Empty below stage 4. */
    val tail: List<ByteArray> = emptyList(),
    /** Build C3, stage DP2 (`FIRMWARE.md` §7.11): the motion slots whose OWNER holds this flush's writes — a transition's
     *  arriving frame, written into the shadow under its out half (§7.3's held present). The transport's CLOSE-before-a-
     *  write rule leaves these slots open; every other open instance it meets is closed first, as before. Empty below
     *  stage 5. */
    val held: Set<Int> = emptySet(),
)

sealed class TransportEvent {
    /** A ring/temple gesture, already decoded. type = EvenHubMsg.EV_*, source = SRC_*. [injected]: made on a screen (the
     *  phone's mirror, the PC's preview: [Transport.injectInput]) and stamped as the ring's — no lens fired for it and no
     *  report will come, so the local rules leave it alone (B083 fix stage; the focused read's 3). */
    data class Input(val type: Int, val source: Int, val injected: Boolean = false) : TransportEvent()

    /** Build C2 (`FIRMWARE.md` §6.5, §6.7 P2): one notify-115 report of a gesture the glasses matched, in arrival order
     *  with the [Input] events (a stock message is handled after every report that preceded it on the link). */
    data class Applied(val report: wm.damage.core.wire.DamageMsg.Applied,
        /** When the report was read — as [Link.atMs]. */
        val atMs: Long = System.currentTimeMillis()) : TransportEvent()

    /** Build C2 (§6.7 P1, the tap rule's `tapsLive`): at each RIGHT telemetry record of a bit-10 build — field 39 (the
     *  event ids with a live entry on RIGHT; null when the record does not carry it) and, when the record's image-lane
     *  refusal is new and names mode 27, that refusal (the shell sends the whole table again); when it is new and names
     *  a batch dropped whole (mode 8, reason 14 — decisions M.5), [batch14] (the shell re-sends the entries' SETs and
     *  CLEARs it sent since the last read; the LIST rides the next answer). [fields] the record's varints (the `local` note's 35, 36, 38, 39). [refusal26] (decisions
     *  BS.3): a new one naming mode 26 with more of its batch behind it — the shell repairs it as a 27's. */
    data class LocalRead(val boundIds: Long?, val refusal27: wm.damage.core.wire.DamageMsg.Refusal?,
        val atMs: Long = System.currentTimeMillis(), val batch14: wm.damage.core.wire.DamageMsg.Refusal? = null,
        val fields: Map<Int, Long> = emptyMap(), val flagsInForce: Int? = null,
        val refusal26: wm.damage.core.local.EngineRefusals.Repair? = null) : TransportEvent()

    /** Build C2 (§6.7 Counting): a notify-114 body from RIGHT while BIND is in force — the shell's rules count a local
     *  instance's stop after a SETTLE (`burst-end`) and a refused COMMIT, DISCARD or SETTLE (`refused`). */
    data class LocalBody(val slot: Int, val tag: Int, val outcome: Int, val reason: Int?,
        /** G4: the body's steps drawn and passed over, its END CRC (0: no END written — a local instance's own body,
         *  §6.4) and its largest step-drawing µs; null when the body carries none. */
        val drawn: Long? = null, val folded: Long? = null, val endCrc: Long? = null, val stepUs: Long? = null) : TransportEvent()

    /** A typed line from a replica ([Transport.injectText]). */
    data class Text(val line: String) : TransportEvent()

    /** A submitted flush completed. [ok]=false carries the loud reason. */
    data class FlushDone(
        val id: Long, val ok: Boolean, val ackMs: Long,
        val bytes: Int, val error: String? = null,
        /** B082 (his look at 0.81): the transport's own clock, wall time — when its lane took the flush, when the last
         *  byte was handed to the radio, when the answer came (0 = not said). The journal's `done` row is written when the
         *  shell handles this event, which can be later than all three. */
        val tookAtMs: Long = 0, val wroteAtMs: Long = 0, val ackAtMs: Long = 0,
    ) : TransportEvent()

    /** Lease state changed. held=false after start() is a HARD error (fail-open
     *  means stock is repainting over us). */
    data class Lease(val held: Boolean, val detail: String) : TransportEvent()

    /** Link up/down. Down fails all outstanding flushes. */
    data class Link(val connected: Boolean, val detail: String,
        /** Build W, package G (E2): when the event was built, on the emitting thread — the journal's clock
         *  (the transport's `eventClock`, the system's on the hosts), not the transport's `nowMs()`, which tests fake. The journal writes it as
         *  the record's `t`, and `late` when the line is written a second or more after it. */
        val atMs: Long = System.currentTimeMillis()) : TransportEvent()

    /** CFW sticky diagnostic flags observed (f_dup/f_skip/f_reorder/f_snap_of).
     *  Any true flag is a hard error during bring-up (§9.2). */
    data class DiagFlags(val flags: Map<String, Boolean>) : TransportEvent()

    /** Device battery telemetry read off the wire (2026-08-31): glasses from
     *  the sid-0x09 device-info response (field 4.12/4.13), ring from a
     *  sid-0x91 relay when the glasses forward one. Null = unreported in this
     *  event; consumers keep their last value. */
    data class Battery(
        val glassesPct: Int? = null,
        val glassesCharging: Boolean? = null,
        val ringPct: Int? = null,
        /** Package G (E2): when the reading was built — as [Link.atMs]. */
        val atMs: Long = System.currentTimeMillis(),
    ) : TransportEvent()

    /** A transport-layer problem worth surfacing (decode failure, e0-02 abort,
     *  session bump, capability mismatch). Never swallowed. */
    data class Fault(val what: String, val detail: String,
        /** Package G (E2): when the fault was built — as [Link.atMs]. */
        val atMs: Long = System.currentTimeMillis()) : TransportEvent()

    /** A transport-layer FACT for the journal (2026-09-05, §34): recorded,
     *  never a status or a notice — a control message the firmware ate and a
     *  re-send answered is the first one. Faults stay faults. */
    data class Note(val kind: String, val detail: String,
        /** Package G (E2): when the note was built — as [Link.atMs]. A failed start's notes were journaled at the
         *  failure, up to 500 s after they happened (2026-11-12); they now carry their own time. */
        val atMs: Long = System.currentTimeMillis()) : TransportEvent()

    /** The firmware's Silent Mode, as the glasses push it (§36): while [on]
     *  the firmware refuses every image, so the shell stops sending. */
    data class SilentMode(val on: Boolean) : TransportEvent()

    /** The glasses' wear report (service 0x10, [wm.damage.core.wire.WearMsg]; 0.64). [first]: this
     *  session's first report — a statement of state, never a transition (a report that only answers a
     *  query says where the glasses are, not that anything changed). The shell acts on nothing in this
     *  build (`DESIGN.md` §0); the transport's `wear` note is the record. */
    data class Wear(val worn: Boolean, val first: Boolean) : TransportEvent()

    /** A Damage build's presented notify (`FIRMWARE.md` §3, F1.3): the panel transfer
     *  that followed a Damage frame's copy, in microseconds, with the glasses' own
     *  present count. Journaled as a `present` record; never a status. */
    data class Presented(val seq: Long, val workerUs: Long, val copyUs: Long, val transferUs: Long,
        /** Contract 2: 0 the full refresh, 1 the hinted rows (mode 24). */
        val path: Long = 0,
        /** Package G (E2): when the notify was read — as [Link.atMs]. */
        val atMs: Long = System.currentTimeMillis()) : TransportEvent()
}

data class LinkState(
    val connected: Boolean = false,
    val started: Boolean = false,
    /** Stage BW: the last session was ended by a deliberate restart that kept the radio link up, and the next
     *  `start()` adopts it if both arms are still up (else it connects afresh). Set before `started` goes false;
     *  cleared by the next `start()` and by `stop()`. The keeper reads it to leave the transport running. */
    val linkKept: Boolean = false,
    val leaseHeld: Boolean = false,
    val inFlight: Int = 0,
    val window: Int = 3,
    val ackMsEma: Double = 176.0,     // measured stock median until real data arrives
    val bytesPerSecEma: Double = 11_000.0,
    /** The ack floor: the median ack of this session's last ISOLATED small flushes (< 400 B),
     *  where transfer time is nil ([LinkEstimator], `HANDOFF.md` §73 — an EMA over every small
     *  flush until then, hence the name the seam still carries). 60 ms measured on both radio
     *  paths (`HANDOFF.md` §31.6), and the default until three have been timed. */
    val floorMsEma: Double = 60.0,
    /** The transfer term: the median of (ack − floor) per KB over this session's last isolated
     *  flushes of 1 KB and more — the number that told the two radio paths apart when
     *  the floor could not (2026-09-05, `HANDOFF.md` §32): ~20 ms/KB on
     *  PC-direct BlueZ, ~125 ms/KB through the phone on 1M, ~30 on 2M. The default is the fast
     *  regime, so nothing adapts until a real flush has been measured. */
    val transferMsPerKbEma: Double = 20.0,
    /** How many observations each term stands on this session, at most [LinkEstimator.RING];
     *  under [LinkEstimator.MIN_SAMPLES] the term is its default, not a reading. -1 = the
     *  transport does not say (a peer across the seam on an older build). Never an input to the
     *  regime: only what a note or a notice may call measured. */
    val floorSamples: Int = -1,
    val transferSamples: Int = -1,
    /** The link's connection parameters as the platform reported them
     *  ("L 15.00ms/0/5000ms R …"), empty until it does. The phone's BLE stack
     *  grants or refuses the priority request without an API to ask; the
     *  parameters callback is the only place the answer appears. */
    val linkParams: String = "",
    /** The same parameters as numbers (2026-09-12): the LARGEST connection
     *  interval over the arms in ms, and the largest slave latency — 0 until
     *  the platform reports them. The shell's slow-link regime reads these
     *  at once instead of waiting for the ack EMA to notice. */
    val linkIntervalMs: Double = 0.0,
    val linkLatency: Int = 0,
    /** The firmware's Silent Mode as last pushed or read (§36). */
    val glassesSilent: Boolean = false,
    /** Build W, package G (G-design §1): this session's carrier CREATE was answered. The CFW transport writes false
     *  at every start's top (with [glassesSilent]), at a failed start, a stop and a link end, and true when the
     *  CREATE's ack arrives; a start whose own READ says Silent Mode completes with it false (no CREATE, no lease)
     *  and the shell sleeps on it. True by default, so a transport that never writes it changes nothing. */
    val carrierUp: Boolean = true,
    /** The glasses' last wear report THIS session (service 0x10); null = no report this session. Cleared
     *  at every session start with [glassesSilent] (`CfwTransportBase.start`): a report describes the
     *  session it came in on. The CFW transport keeps it past a session's end until the next start;
     *  `RemoteTransport` clears it at its stop as well (R3, review 2 B: this comment
     *  said every session end). Nothing reads it in 0.64 but notes and tests. */
    val worn: Boolean? = null,
    /** The stock wear-detection switch as the last device-info block read it (field 10): true when the
     *  field was present and above 0; null when the block did not carry it — off, or not sent (proto3
     *  leaves a zero out, and whether this firmware sends the field at all is unread). Cleared with [worn]. */
    val wearSwitch: Boolean? = null,
    val capability: String? = null,
    val rssiDbm: Int? = null,
    val transportName: String = "none",
    /** `FIRMWARE.md` §0: the Damage build's contract and features (0 on an upstream build), and the
     *  flags the build reports in force (contract 2 arms DRAW2 inside the start). */
    val damageContract: Int = 0,
    val damageFeatures: Int = 0,
    val flagsInForce: Int = 0,
    /** Build C4 (`FIRMWARE.md` §8.7): this session's start armed ladder stage 6 — the stored stage 6 on a build that
     *  reports DamageCaps bit 12 (a stored 6 elsewhere arms 5). Its flags are stage 5's (0x7c), so the flags cannot say
     *  it; [rows] reads it with EFFECTS in force. False until a start decides it. */
    val rowsStage: Boolean = false,
    /** `FIRMWARE.md` §4, op 5: the texture cache's size this session (64 KiB until a contract-2
     *  build took a larger one). */
    val cacheSize: Int = wm.damage.core.wire.CfwModes.TEXTURE_CACHE_SIZE,
    /** The bounded atlas skip (2026-09-15, `HANDOFF.md` §54; Adam's ruling §51.8): at
     *  this session's first lease ACQUIRE, whether the previous lease was still inside
     *  its window on BOTH arms — so the acquire was a renewal on the glasses and the
     *  texture cache survived the rebuild (`CLAIMS.md`: the cache is freed on expiry,
     *  FB_RELEASE, a fresh acquire and mode 11, never on a renewal). False until the
     *  session's acquire has gone out, and for every reason the cache cannot be
     *  trusted; [leaseCarry] says which, per arm ("L gap 12.3 s, R gap 12.3 s",
     *  "L released", "R no lease on record"). */
    val leaseCarried: Boolean = false,
    val leaseCarry: String = "",
    /** The [FlushRequest.writer] of the last mode-12 cache write this transport wrote
     *  ("" before any). The shell trusts a kept cache only when the last writer was
     *  itself: a cache another shell wrote into through the same transport (a takeover
     *  over the seam) holds that shell's atlas, not this one's. */
    val cacheWriter: String = "",
    /** What the transport is doing right now, for status lines: "scanning for
     *  the pair", "connecting RIGHT", "connect prelude", "" once driving. */
    val detail: String = "",
    /** The `Local input` row's state in words (§6.3): "on" · "off: stage N" · "held back until tomorrow: …" · "this
     *  firmware has no local input"; "" before a CFW transport has said. */
    val localInput: String = "",
    /** P1: S_heard at this session's start — 0 on a fresh acquire, field 36 of the start's own read on a carried lease. */
    val bindSHeard0: Int = 0,
    /** P1: the arming uptime — field 2 (OS ticks) of the reply to the FLAGS_SET that armed BIND this session (P8). */
    val bindArmUptime: Long = 0,
)

/** Build C2 (`FIRMWARE.md` §6.8): local input is armed — the build reports bit 10 and BIND is in force (the ladder's
 *  stage 4 this session). Only then does the phone send mode 27, mode 28 or a COMMIT, DISCARD or SETTLE. */
val LinkState.bind: Boolean
    get() = damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_BIND != 0 &&
        flagsInForce and wm.damage.core.wire.DamageMsg.FLAG_BIND != 0

/** The floor is a reading, not its default (an older peer that reports no count is taken at its word). */
val LinkState.floorMeasured: Boolean get() = floorSamples < 0 || floorSamples >= LinkEstimator.MIN_SAMPLES
/** The transfer term is a reading, not its default. */
val LinkState.transferMeasured: Boolean get() = transferSamples < 0 || transferSamples >= LinkEstimator.MIN_SAMPLES

/** Contract 2: the v2 drawing ops answer — the build has them and DRAW2 is in force. */
val LinkState.draw2: Boolean
    get() = damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_DRAW2 != 0 &&
        flagsInForce and wm.damage.core.wire.DamageMsg.FLAG_DRAW2 != 0

/** The cache an atlas lays out over this session: the session's size with DRAW2 in force, the v1
 *  64 KiB otherwise — a size taken before an arming that did not happen (a hold-back, a refusal)
 *  is not a v1 atlas's (2026-09-15 review: the v1 builder refused it and cached text stayed off). */
val LinkState.atlasCapacity: Int
    // build C2 (decisions B.4): less Main's own region on a 256 KiB session with BIND in force (`CfwModes.reserveAbove`);
    // build C3 (DP2): less the transitions' records under it while EFFECTS is in force (`CfwModes.transitionRegion`), and
    // since stage A1 the emblem block below them (`CfwModes.EMBLEM_BLOCK`)
    get() = if (draw2) cacheSize - wm.damage.core.wire.CfwModes.reserveAbove(cacheSize, bind) -
        (if (effects) wm.damage.core.wire.CfwModes.TRANSITION_REGION + wm.damage.core.wire.CfwModes.EMBLEM_BLOCK else 0)
        else wm.damage.core.wire.CfwModes.TEXTURE_CACHE_SIZE

/** Build C3 (`FIRMWARE.md` §7.9): ladder stage 5 in force — DamageCaps bit 11 reported and EFFECTS armed (with DRAW2 and
 *  ENGINE, which it needs). Version-2 programs, PLAY-AFTER and the transitions only then (§7.11). */
val LinkState.effects: Boolean
    get() = damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_EFFECTS != 0 &&
        flagsInForce and wm.damage.core.wire.DamageMsg.FLAG_EFFECTS != 0 && draw2 &&
        flagsInForce and wm.damage.core.wire.DamageMsg.FLAG_ENGINE != 0

/** Build C4 (`FIRMWARE.md` §8.7, §8.9): ladder stage 6 in force — DamageCaps bit 12 reported, this session's start
 *  armed stage 6 ([LinkState.rowsStage]) and EFFECTS in force (ROWS is gated by EFFECTS on the glasses). The first of
 *  §8.9's conditions for text rows; the shell's whole condition (Cached text, the session's size) is
 *  `ResidentRows.notInForce`. */
val LinkState.rows: Boolean
    get() = damageContract >= wm.damage.core.wire.DamageMsg.CONTRACT &&
        damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_ROWS != 0 && rowsStage && effects

/** Build C4 (`FIRMWARE.md` §8.7, §8.9): ladder stage 7 in force — stage 6's conditions, BIND, DamageCaps bit 13 reported and
 *  PULSE armed. Only then does the phone send a PULSE (mode 26 sub 9); what else it needs is `PulseChain`'s. */
val LinkState.pulse: Boolean
    get() = rows && bind && damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_PULSE != 0 &&
        flagsInForce and wm.damage.core.wire.DamageMsg.FLAG_PULSE != 0

/** Build C3 (DP2): where the transitions' records lie this session — the [wm.damage.core.wire.CfwModes.TRANSITION_REGION]
 *  bytes right above the emblem block ([emblemBlock]), below Main's region and the stage reserve; null without
 *  EFFECTS. */
val LinkState.transitionRegion: IntRange?
    get() = emblemBlock?.let { b -> b.last + 1 until b.last + 1 + wm.damage.core.wire.CfwModes.TRANSITION_REGION }

/** Stage A1 (decisions D27): the resident emblem block this session — the [wm.damage.core.wire.CfwModes.EMBLEM_BLOCK]
 *  bytes right above the atlas's layout ([atlasCapacity]), below the transition slots; null without EFFECTS. */
val LinkState.emblemBlock: IntRange?
    get() = if (!effects) null else atlasCapacity until atlasCapacity + wm.damage.core.wire.CfwModes.EMBLEM_BLOCK
