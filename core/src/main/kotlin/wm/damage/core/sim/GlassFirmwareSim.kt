package wm.damage.core.sim

import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Zl
import wm.damage.core.transport.Arm
import wm.damage.core.transport.LensPanels
import wm.damage.core.wire.AaFrame
import wm.damage.core.wire.CaseMsg
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.wire.LaunchMsg
import wm.damage.core.wire.LoggerMsg
import wm.damage.core.wire.Pb
import wm.damage.core.wire.SettingsMsg
import wm.damage.core.wire.WearMsg

/**
 * A byte-exact model of the CFW glasses — DESIGN.md §9.2's offline simulator.
 * Consumes the SAME AA packets the BLE transport would write and models what
 * g2flash's firmware does with them: reassembly, ImgRawMsg accumulation, mode
 * 3/6/8/9 dispatch onto per-lens packed-4bpp shadows (and, for a Damage build of
 * contract 2, `FIRMWARE.md` §4's modes 17–24 with their refusal record, written
 * from the contract text — never from the fork's C), the duplicate-fid ring
 * with its f_dup/f_skip/f_reorder flags, the per-arm framebuffer lease with its
 * fail-OPEN expiry, the warmup-frame drop, the msgId-255 silent drop, and the
 * stuck-session trap. Where the hardware fails in SILENCE, this model fails in
 * silence too — but reports every such event through [SimDiag] so a test or the
 * dev overlay can make it loud. Nothing like the EvenHub simulator, which lies.
 *
 * Sans-IO: all methods are synchronous; the caller supplies time. One instance
 * models the PAIR (both arms — the firmware propagates image traffic cross-lens,
 * overview.md §2), with per-lens shadow and diagnostic context.
 */
/**
 * The budgets and tables this model enforces, spelled out here from `FIRMWARE.md` §3/§4 rather
 * than imported from `CfwModes`. The encoder and the model are meant to be two independent
 * readings of one contract; a model that read the encoder's constant would reduce "the two
 * agree" to "the number is the number", and a wrong one would keep every Kotlin gate green.
 * The conformance vectors catch it: the C writes their expectations, so a value that drifts
 * from §4 fails `ConformanceVectorTest`.
 */
private object Fw {
    /** §4 mode 23: four slots, 48 KiB between them. */
    const val SAVE_SLOTS = 4
    const val SAVE_BUDGET = 48 * 1024
    /** §4 mode 23 sub 0: tight packed rows, (w+1)/2 bytes per row. */
    fun saveBytes(r: wm.damage.core.geom.Rect): Int = ((r.w + 1) / 2) * r.h
    /** §2/§4: the v1 window modes 12/13/14 address is the first 64 KiB, whatever the cache is. */
    const val V1_WINDOW = 64 * 1024
    /** §4: the v1 table is 96 entries (codes 32..127), the v2 table 224 (codes 32..255), u16 each. */
    const val FONT_TABLE_BYTES = 96 * 2
    const val FONT2_TABLE_BYTES = 224 * 2
    /** §4, the v2 image record: w 1..640, h 1..2048. */
    const val MAX_IMAGE2_W = 640
    const val MAX_IMAGE2_H = 2048
    /** §4 mode 17/18 options, as v1: bit 4 transparent, bit 5 inverse. */
    const val OPT_TRANSPARENT = 0x10
    const val OPT_INVERSE = 0x20
    /** §4: a batch carries the shadow modes and the v2 ops but never a cache write. */
    val BATCH_SUBMODES = setOf(3, 6, 9, 13, 14, 15, 17, 18, 20, 21, 22, 23, 24)
    /** §3: what a self-test step may carry — the batch's set plus a batch of its own. */
    val SELF_TEST_MODES = BATCH_SUBMODES + 8
    /** §5.1 / §5.8 (build C1): DamageCaps bit 7 ENGINE and bit 8 the riders; flag bits 3 ENGINE and 5 ZWRITE. */
    const val FEATURE_ENGINE = 1 shl 7
    const val FEATURE_RIDERS = 1 shl 8
    const val FLAG_ENGINE = 1 shl 3
    const val FLAG_ZWRITE = 1 shl 5
    /** §5.9: op 5 takes 64..256 KiB on a bit-8 build; mode 25 inflates to at most 16,384 B. */
    const val CACHE_MAX_KIB_RIDERS = 256
    const val ZWRITE_MAX = 16384
    /** §5.5: a PLAY is 18 B, a RETARGET 11, a CLOSE 3 (READING: any other sub is held to 3, as mode 23's are); §6.5 on a
     *  bit-10 build: a COMMIT 18, a DISCARD 8, a SETTLE 10, an unknown sub (6..255) 3. [beats]: a bit-26 build's BEATS holds
     *  this many beats (its count field, 0 where the message ends before it); null on the builds without the bit. */
    fun motionLength(sub: Int, c2: Boolean, c3: Boolean = false, c4: Boolean = false, beats: Int? = null) = when {
        sub == 0 -> 18; sub == 1 -> 11
        c2 && sub == 3 -> 18; c2 && sub == 4 -> 8; c2 && sub == 5 -> 10
        c3 && sub == 8 -> 17                                 // §7.7: PLAY-AFTER, 15 B after the two header bytes
        c4 && sub == 9 -> 16                                 // §8.6: PULSE, 14 B after the two header bytes
        beats != null && sub == 10 -> 12 + 4 * beats         // §8.6: BEATS, 10 B after the two header bytes and 4 a beat
        else -> 3
    }
    /** §7.9 (build C3): DamageCaps bit 11 and flag bit 6 EFFECTS. */
    const val FEATURE_EFFECTS = 1 shl 11
    /** §8.7 (build C4): DamageCaps bit 12 ROWS (GLYPHS kind 2, gated by EFFECTS as every C3 verb). */
    const val FEATURE_ROWS = 1 shl 12
    const val FLAG_EFFECTS = 1 shl 6
    /** §8.7 (build C4): DamageCaps bit 13 and flag bit 7 PULSE (mode 26 sub 9, telemetry 42 and 43). */
    const val FEATURE_PULSE = 1 shl 13
    const val FLAG_PULSE = 1 shl 7
    /** §8.7: DamageCaps bit 26 BEATS (mode 26 sub 10), with bit 13; flag bit 7 is its flag too. */
    const val FEATURE_BEATS = 1 shl 26
    /** §12.10: DamageCaps bit 14 (FLOW, the line profile, the vacate 0x10/0x11 and its ramp, the waiting track) and bit 15
     *  (the squeeze: SHRINK's carry, row profile and quiver) and bit 16 (BURN, verb 8), each with bit 14. No flag bit:
     *  gated by EFFECTS. */
    const val FEATURE_FLOW = 1 shl 14
    const val FEATURE_SQUEEZE = 1 shl 15
    const val FEATURE_BURN = 1 shl 16
    /** §12.10: bit 17 the fall (PIECES model 3, §12.7), with bit 14. */
    const val FEATURE_FALL = 1 shl 17
    /** `FIRMWARE.md` §13.10: bit 18, TILES (verb 9), on EFFECTS alone (ruled: no other bit). */
    const val FEATURE_TILES = 1 shl 18
    /** `FIRMWARE.md` §13.10: bit 19, LINES (verb 10), on EFFECTS alone; with bit 18 TILES' streak, overlay and bolt column. */
    const val FEATURE_LINES = 1 shl 19
    /** `FIRMWARE.md` §14.9: bit 20, the backdrop decay (0x22) and its byte (§14.2), on EFFECTS alone. */
    const val FEATURE_DECAY = 1 shl 20
    /** §8.7: bit 25, ROWS' `scale` (§8.5), asked beside bit 12, which ROWS itself asks. */
    const val FEATURE_ROWS_SCALE = 1 shl 25
    /** §6.8 (build C2): DamageCaps bit 10 and flag bit 4 BIND. */
    const val FEATURE_BIND = 1 shl 10
    const val FLAG_BIND = 1 shl 4
    /** §6.6: mode 28 is 9 B after its mode byte, 11 per lens (READING: the field list's own sum, as §4's lengths). */
    const val MODE28_LEN = 10
    const val MODE28_PAIR_LEN = 12
}

class GlassFirmwareSim() : LensPanels {

    interface SimDiag {
        /** A modeled silent failure or notable event — the sim making the hardware's silence visible. */
        fun event(kind: String, detail: String)

        /** A notify the glasses would send (acks, input events), from [arm]. */
        fun notify(arm: Arm, packet: ByteArray)

        /** The panel content changed on [arm] (a present happened, or stock repainted). */
        fun panelChanged(arm: Arm)
    }

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<SimDiag>()

    fun attachListener(l: SimDiag) { listeners.add(l) }

    fun detachListener(l: SimDiag) { listeners.remove(l) }

    private val lensListeners = java.util.concurrent.CopyOnWriteArrayList<LensPanels.LensListener>()

    private val diag = object : SimDiag {
        override fun event(kind: String, detail: String) { for (l in listeners) l.event(kind, detail) }
        override fun notify(arm: Arm, packet: ByteArray) { for (l in listeners) l.notify(arm, packet) }
        override fun panelChanged(arm: Arm) {
            for (l in listeners) l.panelChanged(arm)
            for (l in lensListeners) l.panelChanged(arm)
        }
    }

    // ------------------------------------------------------------------ LensPanels
    /** The sim IS a local, exact mirror: every replica can draw it directly. */
    override val exact: Boolean get() = true
    override val stride: Int get() = left.stride
    override fun panel(arm: Arm): ByteArray = ctx(arm).panel
    @Synchronized
    override fun snapshot(arm: Arm): ByteArray = ctx(arm).panel.copyOf()
    /** The rows [present] and [stockRepaint] wrote to [arm]'s panel since the
     *  last call, then none — under the monitor both writers hold. */
    @Synchronized
    override fun takeChangedRows(arm: Arm): IntRange {
        val c = ctx(arm)
        val r = if (c.changedLo > c.changedHi) IntRange.EMPTY else c.changedLo..c.changedHi
        c.changedLo = Int.MAX_VALUE; c.changedHi = -1
        return r
    }
    /** [block] over [arm]'s live panel under the monitor its writers hold — a consistent read, no copy. */
    @Synchronized
    override fun <T> readPanel(arm: Arm, block: (ByteArray) -> T): T = block(ctx(arm).panel)
    override fun addListener(l: LensPanels.LensListener) { lensListeners.add(l) }
    override fun removeListener(l: LensPanels.LensListener) { lensListeners.remove(l) }

    /** Per-lens firmware context: shadow + cfw_diag state (zlib_glue.c cfw_ctx). */
    /** The mode-3 frame-order diagnostics as one block (cfw_context.h damage_diag_state):
     *  the self-test swaps its own in for a step and restores the live one after. */
    class DiagState {
        var lastFid = 0
        var highFid = 0
        var fidResync = false
        var diagSeen = false
        var fDup = false
        var fSkip = false
        var fReorder = false
        val recentFids = IntArray(Geometry.CFW_FID_RING) { 0xFFFF }
        var recentPos = 0
    }

    class LensCtx(scaled: () -> Boolean = { false }, effects: () -> Boolean = { false }, rows: () -> Boolean = { false },
                  flow: () -> Boolean = { false }, squeeze: () -> Boolean = { false }, burn: () -> Boolean = { false },
                  decay: () -> Boolean = { false }, fall: () -> Boolean = { false }, tiles: () -> Boolean = { false },
                  lines: () -> Boolean = { false }, rowScale: () -> Boolean = { false }) {
        val stride = (Geometry.PANEL_W + 1) / 2
        /** Build C2 (§6.2 step 1): the context exists — made by this lens's first Damage message (an image message or a
         *  control op); the input hook's peek finds none before it. A reboot makes a fresh one (false). READING: which
         *  message makes it is not observable through the hook (nothing can be armed without one), so any does. */
        var made = false
        /** The live shadow — the container's display allocation A on glass. A `var`
         *  only so a self-test step can point the dispatcher at the scratch shadow
         *  (zlib_glue.c dispatches on a container state whose A is the scratch). */
        var shadow = ByteArray(stride * Geometry.PANEL_H)
        var lastFid = 0
        var highFid = 0
        var fidResync = false
        var diagSeen = false
        var fDup = false
        var fSkip = false
        var fReorder = false
        val recentFids = IntArray(Geometry.CFW_FID_RING) { 0xFFFF }
        var recentPos = 0
        /** panel = what the wearer sees; presents copy shadow -> panel. */
        val panel = ByteArray(stride * Geometry.PANEL_H)
        /** The rows written to [panel] since [takeChangedRows] last took them (lo > hi: none).
         *  State of the model only — nothing it answers reads it. A fresh context (a start, a reboot) is every row. */
        var changedLo = 0
        var changedHi = Geometry.PANEL_H - 1
        var leaseDeadline = 0L      // 0 = no lease; fail-open
        var seeded = false          // a mode-6 keyframe has landed
        /** The 64 KiB texture cache: null until the first mode-12 write allocates
         *  and zeroes it, dropped again when the lease ends or mode 11 runs
         *  (texture_cache.c cfw_texture_cache_update / cfw_texture_cache_release). */
        var textureCache: ByteArray? = null
        /** cfw_ctx diag_hide, inverted: mode 7 sub 2 shows the overlay, sub 1 hides
         *  it (zlib_glue.c); it draws into the physical framebuffer only, so the
         *  modeled panel is unchanged — this is state for tests. */
        var overlayShown = false
        /** The stock log stream's RAM switch (LoggerMsg): set by a sid-0x0F
         *  BLE_LOGGER_SWITCH_SET, cleared by the next app start (a CREATE). */
        var loggerOn = false
        /** `FIRMWARE.md` §3 flags; cleared at every texture-cache release point. */
        var damageFlags = 0
        /** `FIRMWARE.md` §3 field 4, a register: the status the last recording op left
         *  (FLAGS_SET, FLAGS_CLEAR, a malformed or unknown request); TELEMETRY records
         *  nothing, and a lease lapse clears the flags, never this. */
        var damageStatus = 0
        /** Direct presents counted (the copy hook's count on glass). The sim has no
         *  timing, so its transfer stamp is always 0. */
        var presentSeq = 0L
        /** Mode-12 writes that changed the cache; the CACHE_KEEP latch read when the
         *  flags clear, spent by the fresh acquire that follows. */
        var cacheGen = 0L
        var cacheKeepLatched = false
        /** The current lapse or release has been settled once (the C's dmg_lease_settled):
         *  tick(), fbLeaseActive() and a release may each notice the same lapse. */
        var lapseSettled = false
        /** The self-test (mode 16): the scratch shadow, the step count, the last step's
         *  refusal and scratch CRC, its own frame-order diagnostics. */
        var stShadow: ByteArray? = null
        var stActive = false
        /** The scratch's own "a keyframe has landed": kept across steps as the scratch's
         *  bytes are, so the unseeded-delta diagnostic speaks of the scratch, not the live
         *  shadow (the C has no such flag; its bytes are the state). */
        var stSeeded = false
        var stSeq = 0L
        var stRefused = false
        var stCrc = 0L
        var stDiag = DiagState()
        /** `FIRMWARE.md` §4 (contract 2). Op 5: the size the next allocation takes (0 = the 64 KiB
         *  default) and the allocated size while the cache is up; reverts to 0 with the cache. */
        var cacheBytes = 0
        /** Fields 23–25: the last image-lane refusal (v1 modes included), sticky until mode 7 sub 0. */
        var refSeen = false
        var refMode = 0
        var refReason = 0
        var refSeq = 0L
        /** Mode 23: the live session's save-under slots and the self-test's, swapped per step. */
        var slots = arrayOfNulls<SaveSlot>(Fw.SAVE_SLOTS)
        var stSlots = arrayOfNulls<SaveSlot>(Fw.SAVE_SLOTS)
        /** Field 26 / the presented notify's field 6: the last present's path (0 full, 1 rows). */
        var lastPath = 0
        /** `FIRMWARE.md` §4, mode 24: the panel no longer shows the whole
         *  previous frame, so the next present goes whole — a partial refresh only ever adds its own
         *  rows. Set by a message that could have changed the shadow and did not present, by a lease
         *  release point (stock repaints after it) and by the frame that carries the overlay. At the
         *  start both the panel and the shadow are zero, and the lease a session must acquire is a
         *  fresh one, which sets it. */
        var panelStale = false
        /** §8.6 (build C4): the stock brightness byte at `0x20072DA8 + 1` Pulse reads at each wake (the vectors' stand-in:
         *  50 at a vector's start, set by the `brightness` op) and the stock display gate at `0x20074F2C` (held at 1 by
         *  both harnesses; a test door only). */
        var stockBrightness = 50
        var displayGate = 1
        /** The overlay was drawn into the framebuffer by the last present: the frame after it is full
         *  too, since its rows still show the overlay. */
        var overlayInFb = false
        /** Set by [present] so a top-level message knows whether anything reached the panel. */
        var presented = false
        val slotBytes: Int get() = slots.sumOf { it?.bytes ?: 0 }
        /** `FIRMWARE.md` §5.2 (build C1): the framebuffer. A present copies the shadow into it, the engine draws its
         *  steps into it, and the panel takes it whole or by a hint's rows. With nothing drawing it is the copied
         *  shadow, so the panel shows what it showed before the engine existed. */
        val fb = ByteArray(stride * Geometry.PANEL_H)
        /** The copy hook's `direct_active`: a Damage frame was copied, so a refresh with no direct job preserves it
         *  while the lease is live; a stock copy and a fresh acquire clear it (§5.6). */
        var directActive = false
        /** §5: this lens's motion engine — slots, counters, notify bodies; [scaled] says the build reads DRAW's h0, h1
         *  and anchor (§6.6). */
        val motion = MotionSim(scaled, effects, rows, flow, squeeze, burn, decay, fall, tiles, lines, rowScale)
        /** §6 (build C2): this lens's binding table, S and input hook; build C3 (§7.8) the ring list and kind 3. */
        val bind = BindSim(motion, effects)
    }

    /** One captured rect (mode 23): the levels row-major, [bytes] what it takes in the pool. */
    class SaveSlot(val rect: wm.damage.core.geom.Rect, val levels: ByteArray) {
        val bytes: Int get() = Fw.saveBytes(rect)
    }

    /** The batch context (`FIRMWARE.md` §4): the clip (mode 20) the v2 ops after it honour and
     *  the present hint (mode 24) the batch's present carries. Made per top-level message, so
     *  both end with the batch, as the C keeps them on the worker's stack. */
    class BatchCtx {
        var clip: wm.damage.core.geom.Rect? = null
        var hint: IntRange? = null
    }

    /** The active panel record the sim models (telemetry field 10 stays unsent — the sim does not
     *  know the heap either): JBD4010 by default, so a mode-24 hint takes the partial path. */
    @Volatile var panelRecord: Long = PANEL_JBD4010

    var left = LensCtx(::bindBuild, ::effectsBuild, ::rowsBuild, ::flowBuild, ::squeezeBuild, ::burnBuild, ::decayBuild, ::fallBuild, ::tilesBuild, ::linesBuild, ::rowScaleBuild)
        private set
    var right = LensCtx(::bindBuild, ::effectsBuild, ::rowsBuild, ::flowBuild, ::squeezeBuild, ::burnBuild, ::decayBuild, ::fallBuild, ::tilesBuild, ::linesBuild, ::rowScaleBuild)
        private set
    private fun ctx(arm: Arm) = if (arm == Arm.LEFT) left else right

    /** One lens reboots at [now] (seen on glass: the right arm's link timed
     *  out and its uptime read 13 s at the rebuild): every byte of its RAM is gone — the
     *  shadow, the lease, the texture cache, the flags — and RIGHT's uptime restarts. */
    @Synchronized
    fun rebootForTest(arm: Arm, now: Long) {
        if (arm == Arm.LEFT) left = LensCtx(::bindBuild, ::effectsBuild, ::rowsBuild, ::flowBuild, ::squeezeBuild, ::burnBuild, ::decayBuild, ::fallBuild, ::tilesBuild, ::linesBuild, ::rowScaleBuild)
        else { right = LensCtx(::bindBuild, ::effectsBuild, ::rowsBuild, ::flowBuild, ::squeezeBuild, ::burnBuild, ::decayBuild, ::fallBuild, ::tilesBuild, ::linesBuild, ::rowScaleBuild); uptimeOffsetMs = now; wearCached = 0 }
        diag.event("reboot", "$arm rebooted: RAM cleared")
    }

    /** Seen on glass: a field-112 request written to both arms is
     *  answered twice by RIGHT, a few ms apart (I: the LEFT copy reaches RIGHT over the lenses'
     *  own link and runs there again). Off by default; the keeper's tests turn it on. */
    @Volatile var duplicateControlReplies = false
    /** How much later the forwarded copy is answered (the glasses: ~6 ms). */
    @Volatile var duplicateReplyDelayMs = 6L

    /** FW_SIDE(): 2 = LEFT lens, 1 = RIGHT (zlib_glue.c lens_side_fn comment). */
    private fun fwSide(arm: Arm) = if (arm == Arm.LEFT) 2 else 1

    private val reassemblers = mapOf(
        Arm.LEFT to AaFrame.Reassembler { diag.event("transport", "L: $it") },
        Arm.RIGHT to AaFrame.Reassembler { diag.event("transport", "R: $it") },
    )

    // --- EvenHub app-level state ------------------------------------------------
    var layoutCreated = false
        private set
    private var warmupPending = false
    private data class ImgSession(val session: Int, val total: Int) {
        val buf = java.io.ByteArrayOutputStream()
        var nextFrag = 0
        var broken = false
    }
    private var img: ImgSession? = null
    private val brokenSessions = HashSet<Int>()
    /** What g2flash a5d1c31 advertises, read out of the built image's rodata
     *  (`strings fws/... | grep EVENCFW`). The a5d1c31 set dropped `img576` and
     *  `compass10` and added the texture-cache/font/cleanup tokens; the version
     *  went 8 -> 16. Damage's REQUIRED_CAPS are all still present. */
    /** Modeled glasses battery (f4.12 of the settings READ response) and the
     *  last brightness write accepted (null level = auto). */
    @Volatile var batteryPct = 87
    /** Modeled `chargingStatus` (f4.13 of the READ response). Off by default, so a test that
     *  sets nothing gets a READ that says not charging. */
    @Volatile var charging = false

    // --- the wear state, the wear-detection switch, the case ----------------
    /** The firmware's cached wear word: 0 until the first report, 1 not worn, 2 worn — RIGHT's RAM, so a
     *  reboot of RIGHT clears it and a link end does not. Modeled from the instruction-level read of
     *  stock 2.2.6.10 (`research/fwread.py dis 0x49eb40 0x49ee90`; `CLAIMS.md`): the wear
     *  message handler stores a CHANGED state into the word with no test of the switch, then runs the
     *  notify step, where the switch gates the send. */
    @Volatile var wearCached = 0
        private set
    /** The stock wear-detection switch (a stored setting; the READ restores it as device-info field 10).
     *  Off by default — nothing in Damage turns it on. */
    @Volatile var wearDetectionSwitch = false
        private set
    /** Op 7 requests received (both arms count), device-info READ requests (command 2, either form) and
     *  telemetry reads (field-112 op 1) on RIGHT, for tests. */
    @Volatile var wearQueriesSeen = 0
        private set
    @Volatile var deviceInfoReadsSeen = 0
        private set
    @Volatile var telemetryReadsSeen = 0
        private set
    /** Every field-112 body written to either arm, counted BEFORE the build test: on an upstream build
     *  ([damageContract] null) such a body falls through to the settings WRITE answer, so this is the one
     *  counter that can say "the host sent none" there. */
    @Volatile var damageControlWritesSeen = 0
        private set
    /** Whether the READ in its f4-sub-request form ([SettingsMsg.settingsQuery] — the capability gate's)
     *  carries the device-info block. True, the default, carries it; the glasses leave the
     *  block out of that form (`SettingsMsg.deviceInfoQuery`'s note, on glass) — a test sets
     *  false to model them, so only the poll's bare READ reports battery, field 10 and field 14. */
    @Volatile var capabilityReadCarriesDeviceInfo = true

    /** The wear sensor reports [worn] (a scripted change): a changed state is stored whatever the switch
     *  says, then the notify step runs. A repeat of the cached state does nothing. */
    @Synchronized
    fun sensorReportsWear(worn: Boolean) {
        val state = if (worn) 2 else 1
        if (state == wearCached) return
        wearCached = state
        diag.event("wear", "sensor: ${if (worn) "worn" else "not worn"} (cached $state, switch ${if (wearDetectionSwitch) "on" else "off"})")
        wearNotifyStep(state)
    }

    /** The stock switch changes (a settings write Damage never sends — a test or the `sim=` probe): a
     *  changed byte runs the notify step with the cached state, as the setter at 0x0049EB6E does. */
    @Synchronized
    fun setWearDetectionSwitch(on: Boolean) {
        if (on == wearDetectionSwitch) return
        wearDetectionSwitch = on
        diag.event("wear", "wear-detection switch ${if (on) "on" else "off"} (cached $wearCached)")
        wearNotifyStep(wearCached)
    }

    /** The stock notify step: sends the wear event only while the switch is on and the state is 1 or 2. */
    private fun wearNotifyStep(state: Int) {
        if (wearDetectionSwitch && state in 1..2) sendWearEvent(state == 2)
    }

    /** The event itself — RIGHT only (the generic notify sender's lens rule), service 0x10, under flag 0x00
     *  as the stock sender does (faceclaw's note; the fork's sender's flag on our wire is unread, and the
     *  transport does not key on it). Bytes: `WearMsg.event` = `settings_ext.c :: faceclaw_send_wear_event`. */
    private fun sendWearEvent(worn: Boolean) {
        diag.notify(Arm.RIGHT, AaFrame.frame(nextSeq(), WearMsg.SID, 0x00, WearMsg.event(worn), AaFrame.TYPE_RESPONSE).single())
    }

    private var caseMagic = 0
    /** The case reports itself through the right lens: one CASE_INFO frame on service 0x81 under flag 0x01
     *  (upstream's observation on 2.3.0.24 — faceclaw `8b70585`, fetched, not checked out:
     *  `native/kotlin/shared/src/commonMain/kotlin/com/faceclaw/app/g2protocol/BleProtocol.kt` lines 1636–1642,
     *  `CaseInfoSnapshot`'s KDoc; on our base unread). A null field is left out of the frame. */
    @Synchronized
    fun pushCase(soc: Int? = null, charge: Int? = null, lid: Int? = null, inCase: Int? = null) {
        caseMagic = (caseMagic + 1) and 0xFF
        diag.notify(Arm.RIGHT, AaFrame.frame(nextSeq(), CaseMsg.SID, 0x01,
            CaseMsg.push(caseMagic, soc, charge, lid, inCase), AaFrame.TYPE_RESPONSE).single())
    }

    /** `FIRMWARE.md` §0: null models the installed upstream build (no field 110, field 112
     *  ignored); a contract number models a Damage build — DamageCaps on every READ and
     *  the §3 control ops answered. Only RIGHT answers, as the stock senders' lens rule
     *  has it (`CLAIMS.md`); LEFT runs every op and reports nothing. */
    @Volatile var damageContract: Int? = null

    /** DamageCaps field 3, the features word: null answers what [damageContract] implies (0x1f for contract 1, 0x7f for
     *  contract 2 — the installed image), so the awake-start pins keep their meaning; a C1 build answers 0x1ff, which
     *  turns on mode 26 and the riders (`FIRMWARE.md` §5.1). Meaningful only on a Damage build of contract 2. */
    @Volatile var damageFeatures: Int? = null
    private fun features(): Int = damageFeatures ?: if ((damageContract ?: 0) >= 2) DamageMsg.PHASE2_FEATURES else DamageMsg.PHASE1_FEATURES
    private fun engineBuild() = (damageContract ?: 0) >= 2 && features() and Fw.FEATURE_ENGINE != 0
    private fun ridersBuild() = (damageContract ?: 0) >= 2 && features() and Fw.FEATURE_RIDERS != 0
    /** §6.8: DamageCaps bit 10 — the hook, mode 27, mode 26's subs 3–5, notify 115, mode 28 and DRAW's h0/h1/anchor,
     *  telemetry 35–39, reasons 17 and 18, flag bit 4. */
    private fun bindBuild() = (damageContract ?: 0) >= 2 && features() and Fw.FEATURE_BIND != 0
    /** §7.9 (build C3): DamageCaps bit 11 — version-2 records, OWN, PIECES, SHRINK, GLYPHS, PLAY-AFTER, the ring list,
     *  kind 3, refusal 19, telemetry 40, flag bit 6. */
    private fun effectsBuild() = (damageContract ?: 0) >= 2 && features() and Fw.FEATURE_EFFECTS != 0
    /** §8.7 (build C4): DamageCaps bit 12 — GLYPHS kind 2 ROWS (its walk, cull, two-stage LUT, roles and budget term). */
    private fun rowsBuild() = (damageContract ?: 0) >= 2 && features() and Fw.FEATURE_ROWS != 0
    /** §8.7 (build C4): DamageCaps bit 13 — mode 26 sub 9 PULSE, flag bit 7, telemetry 42 and 43. */
    private fun pulseBuild() = (damageContract ?: 0) >= 2 && features() and Fw.FEATURE_PULSE != 0
    /** §8.7: DamageCaps bit 26 — mode 26 sub 10 BEATS; it needs bit 13. */
    private fun beatsBuild() = pulseBuild() && features() and Fw.FEATURE_BEATS != 0
    /** §12.10: bit 14; bits 15 and 16 only with it ("Bits 15–17 each need bit 14" — READING: a build reporting one of them
     *  without 14 has neither). */
    private fun flowBuild() = (damageContract ?: 0) >= 2 && features() and Fw.FEATURE_FLOW != 0
    private fun squeezeBuild() = flowBuild() && features() and Fw.FEATURE_SQUEEZE != 0
    private fun burnBuild() = flowBuild() && features() and Fw.FEATURE_BURN != 0
    private fun fallBuild() = flowBuild() && features() and Fw.FEATURE_FALL != 0
    private fun decayBuild() = (damageContract ?: 0) >= 2 && features() and Fw.FEATURE_DECAY != 0
    /** §13.10: bit 18 (TILES), ruled to need no bit beside what EFFECTS asks. */
    private fun tilesBuild() = (damageContract ?: 0) >= 2 && features() and Fw.FEATURE_TILES != 0
    /** §13.10: bit 19 (LINES), likewise. */
    private fun linesBuild() = (damageContract ?: 0) >= 2 && features() and Fw.FEATURE_LINES != 0
    /** §8.7: bit 25 (ROWS' `scale`); a build without bit 12 refuses the kind before the option is read. */
    private fun rowScaleBuild() = (damageContract ?: 0) >= 2 && features() and Fw.FEATURE_ROWS_SCALE != 0

    /** `FIRMWARE.md` §5.10: in the vectors the `tick` op's value IS the OS tick the engine reads (the C's `FW_MS_TICK`,
     *  a `uint32_t`); live, the clock is milliseconds and the tick runs 1.024 per ms. Only the engine reads it. */
    @Volatile var clockIsOsTick = false
    private fun osTick(now: Long): Long = (if (clockIsOsTick) now else msToTicks(now)) and MotionSim.U32
    private fun uptimeTicks(now: Long): Long = if (clockIsOsTick) now and MotionSim.U32 else msToTicks(now - uptimeOffsetMs)

    /** The lease's span from an acquire: on the live clock 87,891 ms (the firmware's 90,000 ticks at 1.024 per ms);
     *  on the vectors' OS-tick clock the firmware's own 90,000 ticks (`FIRMWARE.md` §3). */
    private fun leaseSpan(): Long = if (clockIsOsTick) LEASE_TICKS else SettingsMsg.LEASE_EXPIRY_MS

    /** Whether a lease held with [c]'s deadline has lapsed at [now]. On the OS-tick clock the deadline test is the
     *  firmware's signed 32-bit compare, `(int32_t)(deadline − now) <= 0`, so a lease that crosses the
     *  tick's wrap holds for its 90,000 ticks; on the live millisecond clock, `now >= deadline`. Call it only with a
     *  lease held (`leaseDeadline != 0`, which an acquire on either clock never leaves 0: `now` is never negative). */
    private fun leaseLapsed(c: LensCtx, now: Long): Boolean =
        if (clockIsOsTick) ((c.leaseDeadline - now) and MotionSim.U32).toInt() <= 0 else now >= c.leaseDeadline

    /** A lease held and live at [now]. */
    private fun leaseLive(c: LensCtx, now: Long): Boolean = c.leaseDeadline != 0L && !leaseLapsed(c, now)

    /** The glasses' uptime as telemetry reports it is the modeled clock less this
     *  offset; a test models a reset by setting the offset to the clock (uptime 0). */
    @Volatile var uptimeOffsetMs = 0L

    /** Wall-clock milliseconds as the firmware's OS tick counts them (`FIRMWARE.md` §3). */
    private fun msToTicks(ms: Long): Long = if (ms <= 0L) 0L else ms * 1024 / 1000

    /** The firmware's Silent Mode: while on, every image is refused
     *  with ImgResCmd status 5 (measured on the real pair) and the
     *  READ response restores the state in field 4.14. [setSilent] toggles it
     *  the way the both-temple long-press does — with the device push. */
    @Volatile var silentMode = false
        private set
    /** EvenHub keepalives (Cmd 12) received, for the pin: none while the
     *  shell sleeps with the glasses. */
    @Volatile var keepalivesSeen = 0
        private set
    /** EvenHub text upgrades (Cmd 5, the 30 s carrier refresh and the watchdog's probe) received, for the pin: none
     *  while the shell sleeps with the glasses. A counter only — the answer is unchanged. */
    @Volatile var textUpgradesSeen = 0
        private set
    /** FB_RELEASE control ops received (both arms count), for the pin: a
     *  stop after a link loss sends none. */
    @Volatile var releasesSeen = 0
        private set
    /** FB_ACQUIRE control ops received (both arms count; a renewal is one too), for the pin: none
     *  is written once the shell has released the lease for a sleep, whatever was queued before. */
    @Volatile var acquiresSeen = 0
        private set
    /** EvenHub CREATEs received, answered or not, for the start-in-Silent-Mode pins. */
    @Volatile var createsSeen = 0
        private set
    /** Whether a CREATE that arrives in Silent Mode is answered. False is the
     *  glass reading — nine starts in the charging case re-sent the CREATE every 2 s, about 2,240
     *  copies, and none was answered while the READ said Silent Mode; the one answered came at the exit. Which
     *  of the standing explanations holds (Silent Mode itself, the case, answers held until the exit) is not
     *  decided; the model takes the plainest. True answers it. */
    @Volatile var createAnsweredWhileSilent = false

    /** Whether READ responses carry `silentModeSwitchRestored` (field 4.14).
     *  Stock firmware may omit it; a test withholds it to exercise the
     *  refusal fallback on its own. */
    @Volatile var reportSilentRestored = true

    /** The EvenHub app slot ended under Silent Mode and no CREATE has come
     *  since (measured on glass): after the
     *  glasses said they were awake every image was still refused with
     *  status 5, for four minutes, until a fresh session's CREATE. Set with
     *  the mode, cleared by the next CREATE — so a shell that answers the
     *  wake with a keyframe instead of a rebuild is refused here too. */
    @Volatile var carrierLost = false
        private set

    fun setSilent(on: Boolean, push: Boolean = true) {
        silentMode = on
        if (on) {
            // the slot goes with the mode: Faceclaw's reading is that Silent
            // Mode blocks app launches (its own comment on silentMode), and
            // the glass measured a fresh CREATE's warmup and first flush
            // accepted, then everything refused a second later
            layoutCreated = false
            carrierLost = true
        }
        diag.event("silent", "Silent Mode ${if (on) "ON — images refused, the app slot ended" else "OFF — images stay refused until a CREATE"}${if (push) " (pushed)" else " (no push)"}")
        if (push) diag.notify(Arm.RIGHT, AaFrame.frame(nextSeq(), SettingsMsg.SID,
            SettingsMsg.FLAG_RESPONSE, SettingsMsg.silentModePush(on), AaFrame.TYPE_RESPONSE).single())
    }
    var brightnessAuto = true
    var brightnessLevel: Int? = null
    /** Test knob: eat this many settings WRITES — no store, no answer —
     *  the session-start class of loss the re-send exists for. */
    @Volatile var eatSettingsWrites = 0
    /** Settings writes answered, for tests. */
    @Volatile var settingsWritesAnswered = 0

    var capabilityString = "EVENCFW/16 img640 imgz rle wakelease directfb fbguard " +
        "wearnotify cleanup11 texcache12 teximg13 texstr14 font15 micctl"

    /** The connect prelude (LaunchMsg) has been received this connection. Modeled
     *  STRICT (graded U — see LaunchMsg): a CREATE with no prelude is acked but
     *  the page never becomes active, so images are never painted. */
    var preludeSeen = false
        private set

    /** How many preludes were acked — tests and the selfcheck assert >= 1. */
    var preludeAcks = 0
        private set

    private var glassSeq = 0
    private fun nextSeq(): Int { glassSeq = (glassSeq + 1) and 0xFF; return glassSeq }

    /** Host wrote [packet] to [arm]'s write characteristic. */
    @Synchronized
    fun write(arm: Arm, packet: ByteArray, now: Long) {
        val frame = reassemblers.getValue(arm).offer(packet) ?: return
        when (frame.sid) {
            EvenHubMsg.SID -> evenHub(arm, frame.payload, now)
            SettingsMsg.SID -> settings(arm, frame.payload, now)
            LaunchMsg.SID -> launch(frame.payload)
            LoggerMsg.SID -> logger(arm, frame.payload)
            else -> diag.event("sid", "unmodeled sid 0x${frame.sid.toString(16)} — ignored")
        }
    }

    /** Advance modeled time: lease expiry fails OPEN — stock LVGL repaints over us
     *  (settings_ext.c). The shadow survives; the PANEL is what stock clobbers. */
    @Synchronized
    fun tick(now: Long) {
        for (arm in Arm.entries) {
            val c = ctx(arm)
            if (c.leaseDeadline != 0L && leaseLapsed(c, now)) {
                c.leaseDeadline = 0
                // The texture cache is lease-scoped: the firmware frees it when the
                // lease ends, so a resumed session must upload its atlas again —
                // unless CACHE_KEEP was armed (FIRMWARE.md §3).
                val kept = leaseEnded(arm, c)
                // The panel is marked STALE, and its pixels are left alone: the firmware paints
                // nothing at a release point — the stock compositor's own repaint is a later
                // event, and the C does not model it either (a model that
                // painted here would invent a transition the firmware does not make, and the
                // two sides would disagree on the panel CRC the moment a released vector carried
                // `"panel": true`). Stale is what matters: the next present goes whole.
                c.panelStale = true
                diag.event("lease", "$arm FB lease EXPIRED — stock repainted over us " +
                    "(fail-open); texture cache ${if (kept) "KEPT under CACHE_KEEP" else "freed"}")
                diag.panelChanged(arm)
            }
        }
    }

    /** The firmware's own lease predicate. NOTE this is not a pure query: like
     *  `cfw_fb_lease_active()`, noticing a lapse releases the texture cache. */
    @Synchronized
    fun leaseHeld(arm: Arm, now: Long): Boolean = fbLeaseActive(arm, now)

    /** The BLE link ended: per-connection state goes — the EvenHub page (G2CC
     *  observed the slot ending with a lens drop), the prelude, a half-received
     *  image. Leases (time-based) and broken sessions (firmware RAM) persist:
     *  which is which on real hardware is graded U. */
    @Synchronized
    fun linkReset() {
        layoutCreated = false
        warmupPending = false
        preludeSeen = false
        img = null
        diag.event("launch", "link reset: page and prelude state cleared")
    }

    // ------------------------------------------------------------------ EvenHub
    private fun evenHub(arm: Arm, payload: ByteArray, now: Long) {
        val fields = try { Pb.fields(payload) } catch (e: IllegalArgumentException) {
            diag.event("proto", "unparseable e0 payload: ${e.message}"); return
        }
        val cmd = (fields.firstOrNull { it.field == 1 }?.varint ?: -1L).toInt()
        val msgIdRaw = fields.firstOrNull { it.field == 2 }?.varint ?: -1L
        if (msgIdRaw > 0xFF) {
            // THE msgId RULE: >255 encodes as a 2-byte varint and the glasses
            // silently reject the frame and drop the app slot. No ack. Ever.
            diag.event("msgid", "msgId $msgIdRaw > 255 — frame SILENTLY dropped (app slot dead)")
            return
        }
        val msgId = msgIdRaw.toInt()
        when (cmd) {
            EvenHubMsg.CMD_CREATE -> {
                createsSeen++
                if (silentMode && !createAnsweredWhileSilent) {
                    // no layout, no ack: the start's re-sends come round to the first copy's msgId and fail it
                    diag.event("silent", "CREATE msgId $msgId in Silent Mode — not answered (createAnsweredWhileSilent = false)")
                    return
                }
                if (!preludeSeen) {
                    diag.event("launch", "CREATE with no connect prelude — acked, but the page never " +
                        "becomes active (modeled strict; the firmware's requirement is unverified)")
                    ack(cmd, msgId, null)
                    return
                }
                layoutCreated = true
                // LoggerMsg: every display-thread app start ends the log stream (FUN_0044227E);
                // the page starts on both lenses (graded I), so both switches clear
                left.loggerOn = false; right.loggerOn = false
                carrierLost = false       // a new slot — the one thing that ends a carrierLost refusal
                warmupPending = true      // the first image burst after CREATE is silently dropped
                img = null
                containerRebuilt(now)
                ack(cmd, msgId, null)
            }
            // §7.3 (C3, as ruled): a REBUILD destroys the container as a CREATE does; acked, otherwise unmodeled
            EvenHubMsg.CMD_REBUILD -> { containerRebuilt(now); ack(cmd, msgId, null) }
            EvenHubMsg.CMD_IMAGE -> imageFragment(arm, fields, msgId, now)
            EvenHubMsg.CMD_TEXT_UPGRADE -> { textUpgradesSeen++; ack(cmd, msgId, null) }
            EvenHubMsg.CMD_KEEPALIVE -> { keepalivesSeen++; ack(cmd, msgId, null) }
            EvenHubMsg.CMD_SHUTDOWN -> { containerRebuilt(now); layoutCreated = false; ack(cmd, msgId, null) }
            else -> diag.event("evenhub", "unmodeled Cmd $cmd — acked")
                .also { ack(cmd, msgId, null) }
        }
    }

    private fun imageFragment(arm: Arm, fields: List<Pb.Field>, msgId: Int, now: Long) {
        val wrapper = fields.firstOrNull { it.field == 5 }?.bytes ?: run {
            diag.event("image", "Cmd=3 with no ImgRawMsg wrapper"); return
        }
        val session = (Pb.varintField(wrapper, 3) ?: 0L).toInt()
        val total = (Pb.varintField(wrapper, 4) ?: 0L).toInt()
        val compressMode = (Pb.varintField(wrapper, 5) ?: 0L).toInt()
        val fragIdx = (Pb.varintField(wrapper, 6) ?: 0L).toInt()
        val data = Pb.bytesField(wrapper, 8) ?: ByteArray(0)

        if ((silentMode && !warmupPending) || carrierLost) {
            // measured on glass: a 37-byte clock delta and an 860-byte
            // keyframe refused alike, every fragment, until the mode is off —
            // and, after it is off, until a CREATE. The warmup right
            // after a CREATE passes: the glass acked a fresh session's warmup
            // (and, once, its first flush) under Silent Mode; the
            // model keeps only the warmup exception, the stricter side.
            if (carrierLost && !silentMode)
                diag.event("silent", "image refused: the app slot ended under Silent Mode and no CREATE has come since")
            errorAck(msgId, session, total, fragIdx)
            return
        }
        if (compressMode != 0) {
            // An unknown CompressMode is silently treated as raw — garbage, not an
            // error (overview.md §8). The CFW path must always send 0.
            diag.event("compressmode", "nonzero CompressMode $compressMode on the CFW path — " +
                "hardware would render garbage in silence")
        }
        // Stuck-session trap (overview.md §9.2, seen on our own wire): a session
        // adjacent to a broken one inherits its stale buffers.
        if (brokenSessions.any { kotlin.math.abs(it - session) <= 1 }) {
            diag.event("session", "session $session adjacent to a broken session — " +
                "fragment accepted but transfer will fail (bump MapSessionId by >=2)")
            errorAck(msgId, session, total, fragIdx)
            return
        }
        var s = img
        if (s == null || s.session != session) {
            if (fragIdx != 0) {
                diag.event("image", "fragment $fragIdx opens session $session (expected 0) — abort")
                abort(session, total, fragIdx, msgId)
                return
            }
            if (s != null) {
                // the model must be LOUD where the firmware is quiet: a new session
                // discarding a partial one is exactly the interleaving defect this model exists to expose
                diag.event("image", "session $session opened while session ${s.session} held " +
                    "${s.buf.size()}/${s.total} B — partial DISCARDED (interleaved writes?)")
            }
            s = ImgSession(session, total)
            img = s
        }
        if (fragIdx != s.nextFrag) {
            diag.event("image", "fragment $fragIdx out of order (expected ${s.nextFrag}) — abort")
            abort(session, total, fragIdx, msgId)
            return
        }
        s.buf.write(data)
        s.nextFrag++
        // overrun checked BEFORE the ack: acking success and then aborting
        // would have the transport read OK for a fragment
        // the session dropped — the error must be the FIRST answer
        if (s.buf.size() > s.total) {
            diag.event("image", "session $session overran declared total ${s.total} — abort")
            abort(session, total, fragIdx, msgId)
            return
        }
        ack(EvenHubMsg.CMD_IMAGE, msgId, null)
        if (s.buf.size() == s.total) {
            img = null
            val image = s.buf.toByteArray()
            if (!layoutCreated) {
                diag.event("image", "image completed with NO layout — acked but never painted " +
                    "(the dummy text container is missing)")
                return
            }
            if (warmupPending) {
                warmupPending = false
                diag.event("warmup", "first image burst after CREATE silently dropped (g2-kit gotcha)")
                return
            }
            // Cross-lens propagation: every completed image reaches BOTH lenses (unless a test holds RIGHT's copy).
            for (lensArm in Arm.entries) if (lensArm == Arm.LEFT || rightForward?.invoke(image) != false) dispatchTop(lensArm, image, now)
        }
    }

    private fun abort(session: Int, total: Int, fragIdx: Int, msgId: Int) {
        img = null
        brokenSessions.add(session)
        diag.notify(Arm.RIGHT, AaFrame.frame(nextSeq(), EvenHubMsg.SID, EvenHubMsg.FLAG_ABORT,
            ByteArray(0), AaFrame.TYPE_RESPONSE).single())
        errorAck(msgId, session, total, fragIdx)
    }

    private fun errorAck(msgId: Int, session: Int, total: Int, fragIdx: Int) {
        // ImgResCmd with status (field 8) = APP_REQUEST_UPGRADE_IMAGE_RAW_DATA_FAILED
        // (5) — the failure shape seen in our own captures (overview.md §9.2).
        // Not 1: that is a CREATE failure, not reachable here.
        val res = Pb.cat(
            Pb.v(1, EvenHubMsg.IMG_CONTAINER_ID),
            Pb.v(3, session), Pb.v(4, total), Pb.v(6, fragIdx),
            Pb.v(8, 5),
        )
        val payload = Pb.cat(Pb.v(1, EvenHubMsg.CMD_IMAGE + 1), Pb.v(2, msgId), Pb.l(5, res))
        diag.notify(Arm.RIGHT, AaFrame.frame(nextSeq(), EvenHubMsg.SID, EvenHubMsg.FLAG_ACK,
            payload, AaFrame.TYPE_RESPONSE).single())
    }

    private fun ack(cmd: Int, msgId: Int, error: Long?) {
        val ackType = if (cmd == EvenHubMsg.CMD_KEEPALIVE) cmd else cmd + 1
        // The real firmware ALWAYS carries a status in field 8, and its success
        // value differs per operation (4 for image raw data, 0 for a page create,
        // …). A model that left the field out on success would let a transport
        // that treats a non-zero status as a failure pass every offline test. Send what the glasses send.
        val status = error ?: EvenHubMsg.successStatusFor(cmd)
        val payload = Pb.cat(Pb.v(1, ackType), Pb.v(2, msgId), Pb.l(5, Pb.v(8, status)))
        // Acks return on the RIGHT arm regardless of which arm was written
        // (overview.md §7: "the ack returns on R either way").
        diag.notify(Arm.RIGHT, AaFrame.frame(nextSeq(), EvenHubMsg.SID, EvenHubMsg.FLAG_ACK,
            payload, AaFrame.TYPE_RESPONSE).single())
        if (error != null) diag.event("ack", "error code $error")
    }

    // ------------------------------------------------------------- mode dispatch
    /** `FIRMWARE.md` §4: every image-lane refusal records the message's mode byte, a reason and
     *  the copy sequence at the time (fields 23–25); the C's dispatcher records in the same
     *  places, in the same order of checks, so the conformance vectors compare the record. */
    private fun refuse(c: LensCtx, src: ByteArray, reason: Int): Boolean {
        c.refSeen = true
        c.refMode = src[0].toInt() and 0xFF
        c.refReason = reason
        c.refSeq = c.presentSeq
        return false
    }

    /** One completed image message as the deferred worker takes it, at the top level. `FIRMWARE.md`
     *  §4: a message that could have changed the shadow (the modes that hold the display gate) and
     *  ended without presenting leaves those changes off the panel, so the next present goes whole. */
    private fun dispatchTop(arm: Arm, src: ByteArray, now: Long): Boolean {
        imageObserver?.invoke(arm, src)
        val c = ctx(arm)
        c.made = true                                        // the first Damage message makes the context (§6.2 step 1)
        c.presented = false
        val ok = dispatchImage(arm, src, now)
        val mode = if (src.isNotEmpty()) src[0].toInt() and 0x7F else -1
        // §5.5: mode 26 takes the display gate — on a build that has it (elsewhere it has no handler); §6.6:
        // mode 28 as mode 17 does, on a bit-10 build. Mode 27 is not gated (§6.3)
        // §8.6: an accepted top-level PULSE or BEATS asks for no present and leaves the mark as it was; a refused one marks
        val pulseTaken = ok && mode == 26 && src.size >= 2 && pulseBuild() && src[1].toInt().let { it == MotionSim.SUB_PULSE || it == MotionSim.SUB_BEATS }
        if ((mode in GATED_MODES || (mode == 26 && engineBuild()) || (mode == 28 && bindBuild())) && !c.presented && !pulseTaken) c.panelStale = true
        // decision A.2: the ui_task's notifies go at the end of the image worker, after its present — slot order,
        // then the refusal
        for (b in c.motion.takeUiSends()) sendMotion(arm, c, b)
        return ok
    }

    /** Notify field 114 (`FIRMWARE.md` §5.8), RIGHT only: `G2SettingPackage{1: 3, 2: 0, 114: body}`. LEFT builds the
     *  body (its sequence moves) and cannot send it. */
    private fun sendMotion(arm: Arm, c: LensCtx, body: ByteArray) {
        if (arm != Arm.RIGHT) return
        c.motion.sent += MOTION_FIELD to body
        diag.notify(arm, AaFrame.frame(nextSeq(), SettingsMsg.SID, SettingsMsg.FLAG_RESPONSE,
            Pb.cat(Pb.v(1, 3), Pb.v(2, 0), Pb.l(MOTION_FIELD, body)), AaFrame.TYPE_RESPONSE).single())
    }

    /** Notify field 115 DamageApplied (`FIRMWARE.md` §6.5, build C2), RIGHT only: `G2SettingPackage{1: 3, 2: 0, 115:
     *  body}`. LEFT builds the report and its sender sends nothing. */
    private fun sendApplied(arm: Arm, c: LensCtx, body: ByteArray) {
        if (arm != Arm.RIGHT) return
        c.motion.sent += APPLIED_FIELD to body
        diag.notify(arm, AaFrame.frame(nextSeq(), SettingsMsg.SID, SettingsMsg.FLAG_RESPONSE,
            Pb.cat(Pb.v(1, 3), Pb.v(2, 0), Pb.l(APPLIED_FIELD, body)), AaFrame.TYPE_RESPONSE).single())
    }

    /** zlib_glue.c image_dispatch, per lens. present=false only inside mode 8; [batch] is the
     *  batch context a mode-8 message makes for its sub-messages. */
    private fun dispatchImage(arm: Arm, src: ByteArray, now: Long, present: Boolean = true, batch: BatchCtx? = null): Boolean {
        if (src.isEmpty()) return false
        val c = ctx(arm)
        val modeByte = src[0].toInt() and 0xFF
        val stereo = modeByte and CfwStereo != 0
        return when (modeByte and 0x7F) {
            6 -> {
                if (src.size < 3) {
                    // §4: a mode-3/6 message under 3 bytes is too short for its header — recorded as
                    // length on the way to the BMP path, before the fid ring is touched
                    diag.event("decode", "$arm mode-6 of ${src.size} B — too short for its header")
                    return refuse(c, src, REF_LENGTH)
                }
                cfwDiag(c, hasFid = false, fid = 0)
                // `FIRMWARE.md` §5.6 and decision A.8: a live keyframe closes every instance, decided from the bytes
                // alone before the inflate (a refused stream still leaves its rows); a self-test step's closes nothing
                if (!c.stActive && c.motion.anyOpen) underWord(c) { c.motion.closeAll(uptimeTicks(now)) }
                // the firmware decodes STRAIGHT INTO the shadow, so a stream that fails part-way
                // leaves the rows it had already written — not the previous frame (the
                // glasses cannot roll back, so the model does not)
                if (!Zl.inflateRleInto(src.copyOfRange(1, src.size), c.shadow, 0, c.stride, c.stride, Geometry.PANEL_H, PixelLoops.current().rleRun)) {
                    diag.event("decode", "$arm mode-6 stream did not decode to the frame — " +
                        "refused with the rows it had already written left in the shadow")
                    return refuse(c, src, REF_STREAM)
                }
                c.seeded = true
                if (present) present(arm, now, batch)
                true
            }
            3 -> {
                if (src.size < 3) {
                    diag.event("decode", "$arm mode-3 of ${src.size} B — too short for its header")
                    return refuse(c, src, REF_LENGTH)
                }
                val boxOff = if (stereo) (if (fwSide(arm) == 2) 1 else 5) else 1
                val fidOff = if (stereo) 9 else 5
                val zOff = if (stereo) 11 else 7
                if (src.size < zOff + 1) {
                    diag.event("decode", "$arm mode-3 too short — rejected in silence"); return refuse(c, src, REF_LENGTH)
                }
                if (stereo) {
                    // firmware size-checks the pair: src[3]!=src[7] || src[4]!=src[8]
                    if (src[3] != src[7] || src[4] != src[8]) {
                        diag.event("decode", "$arm stereo boxes differ in SIZE — rejected in silence")
                        return refuse(c, src, REF_BOUNDS)
                    }
                }
                val l = (src[boxOff].toInt() and 0xFF) * 4
                val t = (src[boxOff + 1].toInt() and 0xFF) * 2
                val w = (src[boxOff + 2].toInt() and 0xFF) * 4
                val h = (src[boxOff + 3].toInt() and 0xFF) * 2
                if (w == 0 || h == 0 || l + w > Geometry.PANEL_W || t + h > Geometry.PANEL_H) {
                    diag.event("decode", "$arm mode-3 box ($l,$t ${w}x$h) out of bounds — " +
                        "rejected in SILENCE, previous frame stays up")
                    return refuse(c, src, REF_BOUNDS)
                }
                val fid = (src[fidOff].toInt() and 0xFF) or ((src[fidOff + 1].toInt() and 0xFF) shl 8)
                if (!c.seeded) diag.event("decode", "$arm mode-3 delta on an UNSEEDED shadow (no keyframe)")
                if (cfwDiag(c, hasFid = true, fid = fid)) {
                    // zlib_glue.c returns 0 (success) on a dup skip: standalone,
                    // no present happens; inside a mode-8 batch the REMAINING
                    // subs still apply — the sim must not abort the batch.
                    diag.event("fid", "$arm fid $fid duplicate in ring — delta SILENTLY SKIPPED")
                    return true
                }
                // Composite the tight box into the shadow. w is x4 so w/2 whole bytes,
                // and l is x4 so l/2 is a whole byte offset (the quantization's purpose).
                // As mode 6 above: the decode is streamed into the box, so a stream that fails
                // part-way leaves the pixels it had already written.
                val rowBytes = w / 2
                if (!Zl.inflateRleInto(src.copyOfRange(zOff, src.size), c.shadow,
                        t * c.stride + l / 2, c.stride, rowBytes, h, PixelLoops.current().rleRun)) {
                    diag.event("decode", "$arm mode-3 stream did not decode to the box — " +
                        "refused with the pixels it had already written left in the shadow")
                    return refuse(c, src, REF_STREAM)
                }
                if (present) present(arm, now, batch)
                true
            }
            9 -> {
                val need = if (stereo) 32 else 16
                if (src.size < 1 + need) { diag.event("decode", "$arm mode-9 short"); return refuse(c, src, REF_LENGTH) }
                var off = 1
                if (stereo && fwSide(arm) != 2) off += 16   // right lens uses the 2nd set
                fun rd16(i: Int) = (src[i].toInt() and 0xFF) or ((src[i + 1].toInt() and 0xFF) shl 8)
                val sL = rd16(off); val sT = rd16(off + 2); val sW = rd16(off + 4); val sH = rd16(off + 6)
                val dL = rd16(off + 8); val dT = rd16(off + 10); val dW = rd16(off + 12); val dH = rd16(off + 14)
                if (sW == 0 || sH == 0 || sW != dW || sH != dH ||
                    sL + sW > Geometry.PANEL_W || sT + sH > Geometry.PANEL_H ||
                    dL + dW > Geometry.PANEL_W || dT + dH > Geometry.PANEL_H
                ) {
                    diag.event("decode", "$arm mode-9 rects invalid — rejected in silence")
                    return refuse(c, src, REF_BOUNDS)
                }
                rectCopy4bpp(c.shadow, c.stride, sL, sT, dL, dT, sW, sH)
                if (present) present(arm, now, batch)
                true
            }
            8 -> {
                if (!present) { diag.event("decode", "$arm nested mode-8 rejected"); return refuse(c, src, REF_MODE) }
                if (src.size > Geometry.MODE8_MAX) {
                    diag.event("decode", "$arm mode-8 over bmp_max — rejected in silence"); return refuse(c, src, REF_LENGTH)
                }
                if (src.size < 2) {
                    diag.event("decode", "$arm mode-8 of ${src.size} B — too short for a batch header, rejected")
                    return refuse(c, src, REF_LENGTH)
                }
                val count = src[1].toInt() and 0xFF
                var pos = 2
                val bctx = BatchCtx()                    // the clip and the hint live and die with this batch
                for (i in 0 until count) {
                    if (pos + 2 > src.size) { diag.event("decode", "$arm mode-8 truncated"); return refuse(c, src, REF_LENGTH) }
                    val segLen = (src[pos].toInt() and 0xFF) or ((src[pos + 1].toInt() and 0xFF) shl 8)
                    pos += 2
                    if (segLen < 1 || pos + segLen > src.size) {
                        diag.event("decode", "$arm mode-8 bad seglen"); return refuse(c, src, REF_LENGTH)
                    }
                    val subMode = src[pos].toInt() and 0x7F
                    // §5.5: mode 26 rides a batch. Build C1's ruling: the batch's own list decides first, whatever
                    // the sub's length — a mode 25 (a cache write) is refused here, 8 with the batch's byte; a mode 26
                    // in a batch inside a step passes here and is refused by the step's rule in [motionMessage]
                    // §6.3 / §6.6 (build C2): modes 27 and 28 ride a batch on a bit-10 build; 27 in a batch inside a
                    // step is refused 8 by its own handler, as 26 is
                    if (subMode !in Fw.BATCH_SUBMODES && !(subMode == 26 && engineBuild()) && !(subMode in 27..28 && bindBuild())) {
                        diag.event("decode", "$arm mode-8 sub-mode $subMode rejected"); return refuse(c, src, REF_MODE)
                    }
                    // a mode-15 sub-message goes to the same branch as a top-level one: its length and
                    // lease refusals are recorded as the firmware records them, and a well-formed one
                    // stops the batch there, loudly, because this model cannot predict its pixels
                    if (!dispatchImage(arm, src.copyOfRange(pos, pos + segLen), now, present = false, batch = bctx)) {
                        diag.event("decode", "$arm mode-8 sub $i FAILED — whole batch aborted")
                        return false                     // the sub-message recorded its own reason
                    }
                    pos += segLen
                }
                present(arm, now, bctx)
                true
            }
            5 -> true                                    // a sound on the buzzer: no display change, never refused
            10 -> {
                if (src.size < 2) return refuse(c, src, REF_LENGTH)
                if (src[1].toInt() == 0 || src[1].toInt() == 1) true else refuse(c, src, REF_VALUE)
            }
            7 -> {
                if (src.size >= 2 && (src[1].toInt() == 1 || src[1].toInt() == 2)) {
                    ctx(arm).overlayShown = src[1].toInt() == 2
                    diag.event("diag", "$arm mode-7 sub-${src[1]}: overlay ${if (src[1].toInt() == 2) "shown" else "hidden"}")
                }
                if (src.size >= 2 && src[1].toInt() == 0) {
                    val c2 = ctx(arm)
                    c2.fDup = false; c2.fSkip = false; c2.fReorder = false
                    c2.recentFids.fill(0xFFFF)
                    c2.diagSeen = false; c2.fidResync = false
                    c2.lastFid = 0; c2.highFid = 0
                    c2.refSeen = false; c2.refMode = 0; c2.refReason = 0; c2.refSeq = 0
                    diag.event("diag", "$arm mode-7 sub-0: flags and fid ring cleared")
                }
                true
            }
            11 -> {
                // cfw_cleanup_session(): hands the screen back. direct_lease_deadline
                // goes to 0 (so the repaint guard fails OPEN and stock takes over),
                // the texture cache is freed, snapshots are dropped, the overlay hides.
                // FIRMWARE.md §3: the cache goes regardless of CACHE_KEEP, the latch and
                // the self-test scratch with it.
                c.leaseDeadline = 0
                releasePoint(c)                      // §5.6 and decision A.7: a release point — every instance ends, no notify
                releaseCache(c)
                c.damageFlags = 0
                c.cacheKeepLatched = false
                c.lapseSettled = false
                freeScratch(c)
                c.slots.fill(null)
                c.panelStale = true          // the pixels are stock's next repaint, not ours to paint
                diag.event("cleanup", "$arm mode-11 session cleanup: FB lease released, " +
                    "texture cache freed, stock repaints")
                diag.panelChanged(arm)
                true
            }
            12 -> {
                // The firmware validates the WHOLE entry list before writing a byte,
                // so a malformed update leaves the cache untouched.
                var pos = 1
                var hasData = false
                while (pos < src.size) {
                    if (src.size - pos < 4) {
                        diag.event("decode", "$arm mode-12 entry header truncated — whole update rejected")
                        return refuse(c, src, REF_LENGTH)
                    }
                    val off = rd16at(src, pos)
                    val len = rd16at(src, pos + 2)
                    pos += 4
                    if (len > src.size - pos) {
                        diag.event("decode", "$arm mode-12 entry of $len B runs past the message — whole update rejected")
                        return refuse(c, src, REF_LENGTH)
                    }
                    if (off + len > Fw.V1_WINDOW) {
                        diag.event("decode", "$arm mode-12 entry [$off,${off + len}) leaves the v1 window " +
                            "— whole update rejected in silence")
                        return refuse(c, src, REF_RECORD)
                    }
                    if (len > 0) hasData = true
                    pos += len
                }
                if (!hasData) return true                    // firmware returns 0, writes nothing
                if (!fbLeaseActive(arm, now)) {
                    diag.event("decode", "$arm mode-12 with NO framebuffer lease — rejected " +
                        "(the cache is lease-scoped)")
                    return refuse(c, src, REF_NO_LEASE)
                }
                val cache = c.textureCache ?: allocateCache(arm, c)
                // §5.6: an instance whose read ranges it meets closes first, under the engine word (14 without it)
                if (!closeMeetingWrite(c, src, 1, 1, now)) return refuse(c, src, REF_BUSY)
                pos = 1
                while (pos < src.size) {
                    val off = rd16at(src, pos)
                    val len = rd16at(src, pos + 2)
                    pos += 4
                    src.copyInto(cache, off, pos, pos + len)
                    pos += len
                }
                c.cacheGen++                                 // FIRMWARE.md §3
                true
            }
            // `FIRMWARE.md` §0: mode 16 is a Damage build's, 17–24 contract 2's; on any other build they
            // are modes with no handler (recorded 8, then the stock BMP loader refuses them)
            16 -> if (damageContract != null) selfTest(arm, c, src, now) else noHandler(arm, c, src, present)
            in 17..24 -> if ((damageContract ?: 0) >= 2) dispatchV2(arm, c, src, now, present, batch) else noHandler(arm, c, src, present)
            // `FIRMWARE.md` §5.9 / §5.5: modes 25 and 26 have handlers only on a build that reports bits 8 / 7
            25 -> if (ridersBuild()) zwrite(arm, c, src, now, batch) else noHandler(arm, c, src, present)
            26 -> if (engineBuild()) motionMessage(arm, c, src, now, present, batch) else noHandler(arm, c, src, present)
            // `FIRMWARE.md` §6.3 / §6.6: modes 27 and 28 have handlers only on a build that reports bit 10
            27 -> if (bindBuild()) bindMessage(arm, c, src, now) else noHandler(arm, c, src, present)
            28 -> if (bindBuild()) scaledDraw(arm, c, src, now, present, batch) else noHandler(arm, c, src, present)
            13, 14 -> {
                // the C's order: the message's length, then the lease, then the records
                val m = modeByte and 0x7F
                if (m == 13 && src.size != 8) {
                    diag.event("decode", "$arm mode-13 is ${src.size} B; the firmware wants exactly 8")
                    return refuse(c, src, REF_LENGTH)
                }
                if (m == 14 && src.size < 9) { diag.event("decode", "$arm mode-14 too short"); return refuse(c, src, REF_LENGTH) }
                if (!fbLeaseActive(arm, now)) {
                    diag.event("decode", "$arm mode-$m with NO framebuffer " +
                        "lease — rejected in silence")
                    return refuse(c, src, REF_NO_LEASE)
                }
                // The firmware imposes no keyframe requirement here, but a cached draw
                // onto an unseeded shadow is still a design error: present_shadow pushes
                // the WHOLE panel, and on glass the shadow is the container's display
                // buffer A holding whatever was there before, not the zeroes we start at.
                if (!c.seeded) diag.event("decode", "$arm mode-$m onto an " +
                    "UNSEEDED shadow (no keyframe) — the model shows black around it, " +
                    "the glass shows stale buffer content")
                val ok = if (m == 13) drawCachedImage(arm, c, src)
                else drawCachedText(arm, c, src)
                if (!ok) return false
                if (present) present(arm, now, batch)
                true
            }
            15 -> {
                // `FIRMWARE.md` §4, the v1 modes' order as built: "modes 13, 14 and 15: no shadow (4)
                // → the header's length (1) → the lease (3) → the string's own length (1; 14 and 15)
                // → the table or font (5)". The first three are asked before the font is read, so
                // they are modeled: the message is [15][x:u16][y:u16][options][len][text], a 7-byte
                // header and then exactly `len` bytes (the vector `v1-mode15` pins them).
                if (src.size < 7) {
                    diag.event("decode", "$arm mode-15 of ${src.size} B — shorter than its 7-byte header")
                    return refuse(c, src, REF_LENGTH)
                }
                if (!fbLeaseActive(arm, now)) {
                    diag.event("decode", "$arm mode-15 with NO framebuffer lease — refused")
                    return refuse(c, src, REF_NO_LEASE)
                }
                if (src.size != 7 + (src[6].toInt() and 0xFF)) {
                    diag.event("decode", "$arm mode-15 is ${src.size} B for a ${src[6].toInt() and 0xFF}-byte string — refused")
                    return refuse(c, src, REF_LENGTH)
                }
                // Past those: a legal firmware feature Damage never emits. Mode 15 renders with
                // the stock LVGL 20 px font chain that lives inside the firmware, so
                // this model cannot predict its pixels — and a belief the model cannot
                // reproduce would quietly break the per-lens oracle. Loud, not silent.
                diag.event("decode", "$arm mode-15 (builtin-font text) is not modeled: its " +
                    "glyphs come from the firmware's own font, so no offline model can " +
                    "know the resulting pixels" + (if (present) "" else "; the batch it sits in stops here") +
                    ". Damage does not emit mode 15 by design.")
                false
            }
            else -> noHandler(arm, c, src, present)
        }
    }

    private fun noHandler(arm: Arm, c: LensCtx, src: ByteArray, top: Boolean): Boolean {
        val mode = src[0].toInt() and 0x7F
        diag.event("decode", "$arm unmodeled mode $mode — BMP fallback would run")
        // §4 (measured on the host build of the fork's C): after such a message at the top level the direct-frame
        // mark is clear, so the next refresh takes the stock path; a `B`, a sub-message and a self-test step's are not read
        if (top && mode != 0x42 && !c.stActive) c.directActive = false
        // a BMP ('B') records nothing; any other mode is recorded as unknown, then the
        // stock loader refuses it as the firmware does
        return if (mode != 0x42) refuse(c, src, REF_MODE) else false
    }

    /** The texture cache's allocation: the session's size (op 5's, or the 64 KiB default). */
    private fun allocateCache(arm: Arm, c: LensCtx): ByteArray {
        val size = cacheSizeOf(c)
        return ByteArray(size).also {
            c.textureCache = it
            c.cacheBytes = size
            diag.event("texture", "$arm texture cache allocated and zeroed ($size B)")
        }
    }

    private fun cacheSizeOf(c: LensCtx): Int = if (c.cacheBytes != 0) c.cacheBytes else Fw.V1_WINDOW

    /** cfw_texture_cache_release: the cache goes, and with it the size asked for. */
    private fun releaseCache(c: LensCtx) {
        c.textureCache = null
        c.cacheBytes = 0
    }

    /** The self-test's scratch and its save-under slots go together (damage_self_test_release). */
    private fun freeScratch(c: LensCtx) {
        c.stShadow = null
        c.stSlots.fill(null)
    }

    /**
     * `settings_ext.c cfw_fb_lease_active()` — the ONE predicate the firmware uses
     * for modes 12–15, for long-press forwarding and for suppressing the stock quit
     * dialog. Detecting a lapse is itself a release point in the C, so the texture
     * cache goes with it here too, lazily, on whatever call notices first.
     *
     * The deadline is deliberately left standing so `tick()` can still model stock's
     * repaint over us exactly once; the C's `direct_lease_deadline = 0` there is
     * about its own bookkeeping, not about what the wearer sees.
     */
    private fun fbLeaseActive(arm: Arm, now: Long): Boolean {
        val c = ctx(arm)
        // No lease held: there is no expiry to notice, and a check is none of the four
        // release points (FIRMWARE.md §3) — whatever the flags hold stays until one comes
        // (the C's check leaves them too)
        if (c.leaseDeadline == 0L) return false
        if (leaseLapsed(c, now)) {
            val had = c.textureCache != null
            val kept = leaseEnded(arm, c)
            if (had) diag.event("texture", "$arm texture cache ${if (kept) "kept under CACHE_KEEP" else "freed"}: the FB lease has lapsed")
            return false
        }
        return true
    }

    /** Every release point (§5.6: mode 11, a lapse noticed, FB_RELEASE, a fresh acquire): every instance ends with no
     *  notify, and (build C2, §6.3) `bind_live` and S go to 0 — the one function each site calls, so none can leave
     *  one of them out. */
    private fun releasePoint(c: LensCtx) {
        c.motion.endAll()
        c.bind.releasePoint()
        c.motion.pulse.clear()                           // §8.6 (C4): every release point clears Pulse's schedule
    }

    /** [BindSim]'s view of [arm]'s lens at [now] (build C2): read live, so a lapse the hook notices clears the flags it
     *  reads next. */
    private fun bindLens(arm: Arm, c: LensCtx, now: Long) = object : BindSim.Lens {
        override val made get() = c.made
        override val flags get() = c.damageFlags
        override val cache get() = c.textureCache
        override val tick = osTick(now)
        override val uptime = uptimeTicks(now)
        override val left = fwSide(arm) == 2
        override fun leaseActive() = fbLeaseActive(arm, now)
        override fun send114(body: ByteArray) = sendMotion(arm, c, body)
        override fun send115(body: ByteArray) = sendApplied(arm, c, body)
        override fun markStale() { c.panelStale = true }
    }

    /** `FIRMWARE.md` §3, the fork's damage_lease_ended: a lapse noticed or an
     *  FB_RELEASE. The CACHE_KEEP flag, read before the flags clear, is latched for the
     *  fresh acquire that follows and decides the cache now; the self-test scratch never
     *  outlives the lease. Returns whether the cache was kept. */
    private fun leaseEnded(arm: Arm, c: LensCtx): Boolean {
        releasePoint(c)                                  // §5.6: a release point — every instance ends, no notify
        freeScratch(c)
        if (!c.lapseSettled) {
            c.lapseSettled = true
            c.cacheKeepLatched = c.damageFlags and DamageMsg.FLAG_CACHE_KEEP != 0
            if (!c.cacheKeepLatched) releaseCache(c)
            else if (c.textureCache == null) c.cacheBytes = 0     // the size asked for goes, kept cache or not (§4)
            c.slots.fill(null)                           // save-under: freed at every release point
            c.damageFlags = 0
            c.panelStale = true                          // stock repaints after a release point (§4)
        }
        // A lapse is noticed ONCE (the guard above; the deadline left standing re-enters
        // here on every later check and must change nothing). An FB_RELEASE is its own
        // release point and clears the flags regardless — its handler does that, so a
        // FLAGS_SET taken after a settled lapse does not survive it.
        return c.cacheKeepLatched && c.textureCache != null
    }

    /** damage_lease_fresh_acquire: an acquire with no live lease. A lapse nobody
     *  settled is settled first; then the latch decides whether the cache carries over,
     *  and the next lease starts unsettled. */
    private fun leaseFreshAcquire(arm: Arm, c: LensCtx) {
        if (!c.lapseSettled) leaseEnded(arm, c)
        releasePoint(c)                                  // §5.6: a fresh acquire is a release point
        c.directActive = false                           // "a fresh lease must earn preservation with a newly presented direct frame"
        freeScratch(c)
        if (!c.cacheKeepLatched) releaseCache(c)
        else if (c.textureCache == null) c.cacheBytes = 0
        c.slots.fill(null)
        c.cacheKeepLatched = false
        c.lapseSettled = false
        c.damageFlags = 0
        c.panelStale = true
    }

    /** The 21-byte mic-configuration read-back (`mic_control.c mic_append_status`).
     *  Modeled for its SHAPE only — it trails every sid-0x09 read response, so a
     *  parser that assumes the capability field is last must fail here, not on glass. */
    private fun micStatusBody(): ByteArray {
        val b = ByteArray(21)
        b[0] = 'M'.code.toByte(); b[1] = 'C'.code.toByte(); b[2] = 1
        return b
    }

    /** A little-endian u32 at [i] (§8.6's t0 and period). */
    private fun rd32at(b: ByteArray, i: Int): Long = (rd16at(b, i).toLong() or (rd16at(b, i + 2).toLong() shl 16)) and MotionSim.U32
    private fun rd16at(b: ByteArray, i: Int) =
        (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)

    /** texture_cache.c cfw_texture_image_at: [w:u8][h:u8][RLE of exactly w*h pixels]. */
    private class CachedImage(val w: Int, val h: Int, val levels: ByteArray)

    private fun imageAt(arm: Arm, c: LensCtx, offset: Int, what: String): CachedImage? {
        val cache = c.textureCache ?: run {
            diag.event("decode", "$arm $what: no texture cache has been written"); return null
        }
        if (offset < 0 || offset > Fw.V1_WINDOW - 2) {
            diag.event("decode", "$arm $what: offset $offset out of the cache"); return null
        }
        val w = cache[offset].toInt() and 0xFF
        val h = cache[offset + 1].toInt() and 0xFF
        if (w == 0 || h == 0) {
            diag.event("decode", "$arm $what: cache offset $offset holds no image " +
                "(${w}x$h) — rejected in silence")
            return null
        }
        val avail = Fw.V1_WINDOW - offset - 2
        // Catch only what the decoder raises for malformed CACHE CONTENT. A model
        // defect must not come back dressed as a firmware rejection.
        val levels = try {
            decodeCachedRle(cache, offset + 2, avail, w * h)
        } catch (e: IllegalStateException) {
            diag.event("decode", "$arm $what: malformed RLE at $offset (${e.message})")
            return null
        }
        return CachedImage(w, h, levels)
    }

    /** The firmware's scanner: walk tokens until exactly [pixels] are produced,
     *  never reading past the cache, rejecting zero counts and overruns. */
    private fun decodeCachedRle(cache: ByteArray, start: Int, avail: Int, pixels: Int): ByteArray {
        val out = ByteArray(pixels)
        var n = 0
        var pos = 0
        while (n < pixels) {
            if (pos >= avail) throw IllegalStateException("ran out of cache")
            val op = cache[start + pos].toInt() and 0xFF
            val color = op and 0x0F
            var cnt = op shr 4
            var used = 1
            if (cnt == 0) {
                if (pos + 1 >= avail) throw IllegalStateException("truncated 8-bit escape")
                cnt = cache[start + pos + 1].toInt() and 0xFF
                used = 2
                if (cnt == 0) {
                    if (pos + 3 >= avail) throw IllegalStateException("truncated 16-bit escape")
                    cnt = (cache[start + pos + 2].toInt() and 0xFF) or
                        ((cache[start + pos + 3].toInt() and 0xFF) shl 8)
                    used = 4
                    if (cnt == 0) throw IllegalStateException("zero-length run")
                }
            }
            if (cnt > pixels - n) throw IllegalStateException("run $cnt overruns $pixels pixels")
            repeat(cnt) { out[n++] = color.toByte() }
            pos += used
        }
        return out
    }

    /** cfw_texture_make_lut: lut[i] = (source * top) / 15, source reversed if INVERSE. */
    private fun makeLut(options: Int): IntArray {
        val top = options and 0x0F
        return IntArray(16) { i ->
            val source = if (options and Fw.OPT_INVERSE != 0) 15 - i else i
            (source * top) / 15
        }
    }

    /** cfw_texture_render: clip to the panel; transparency tests the ORIGINAL
     *  source level, before the LUT, so colour 0 is skipped even for an inverse ramp. */
    private fun renderCached(c: LensCtx, img: CachedImage, x0: Int, y0: Int, options: Int) {
        val lut = makeLut(options)
        val transparent = options and Fw.OPT_TRANSPARENT != 0
        for (p in img.levels.indices) {
            val color = img.levels[p].toInt() and 0x0F
            if (transparent && color == 0) continue
            val x = x0 + p % img.w
            val y = y0 + p / img.w
            if (x < 0 || y < 0 || x >= Geometry.PANEL_W || y >= Geometry.PANEL_H) continue
            val idx = y * c.stride + (x shr 1)
            val b = c.shadow[idx].toInt() and 0xFF
            c.shadow[idx] = (if (x and 1 == 1) (b and 0xF0) or lut[color]
            else (b and 0x0F) or (lut[color] shl 4)).toByte()
        }
    }

    /** Mode 13: [13][off16][x16][y16][opt8] — payload after the mode byte is exactly 7. */
    private fun drawCachedImage(arm: Arm, c: LensCtx, src: ByteArray): Boolean {
        val img = imageAt(arm, c, rd16at(src, 1), "mode-13") ?: return refuse(c, src, REF_RECORD)
        renderCached(c, img, rd16at(src, 3), rd16at(src, 5), src[7].toInt() and 0xFF)
        return true
    }

    /** Mode 14: [14][font16][x16][y16][opt8][len8][bytes]. Every character is
     *  validated before ANY glyph is drawn, so one bad byte drops the whole line. */
    private fun drawCachedText(arm: Arm, c: LensCtx, src: ByteArray): Boolean {
        val fontOffset = rd16at(src, 1)
        val strLen = src[8].toInt() and 0xFF
        if (src.size != 9 + strLen) {
            diag.event("decode", "$arm mode-14 length ${src.size} != ${9 + strLen} for its " +
                "declared string length")
            return refuse(c, src, REF_LENGTH)
        }
        if (fontOffset > Fw.V1_WINDOW - Fw.FONT_TABLE_BYTES) {
            diag.event("decode", "$arm mode-14 font table at $fontOffset does not fit"); return refuse(c, src, REF_RECORD)
        }
        val cache = c.textureCache ?: run {
            diag.event("decode", "$arm mode-14: no texture cache has been written"); return refuse(c, src, REF_RECORD)
        }
        val options = src[7].toInt() and 0xFF
        val glyphs = ArrayList<Pair<Int, CachedImage?>>(strLen)
        for (i in 0 until strLen) {
            val ch = src[9 + i].toInt() and 0xFF
            if (ch in 1..31) { glyphs += ch to null; continue }
            if (ch < 32 || ch > 127) {
                diag.event("decode", "$arm mode-14 byte $ch at $i is neither an x adjust " +
                    "(1..31) nor a glyph (32..127) — the WHOLE string is rejected")
                return refuse(c, src, REF_CODE)
            }
            val off = rd16at(cache, fontOffset + (ch - 32) * 2)
            val img = imageAt(arm, c, off, "mode-14 glyph ${ch.toChar()}") ?: return refuse(c, src, REF_RECORD)
            glyphs += ch to img
        }
        var x = rd16at(src, 3)
        val y = rd16at(src, 5)
        for ((ch, img) in glyphs) {
            if (img == null) { x += ch - 11; continue }
            renderCached(c, img, x, y, options)
            x += img.w
        }
        return true
    }

    /** zlib_glue.c cfw_diag(), verbatim semantics. Returns true = duplicate, skip. */
    private fun cfwDiag(c: LensCtx, hasFid: Boolean, fid: Int): Boolean {
        c.diagSeen = true            // debug.c sets this on entry, before the has_fid branch
        if (!hasFid) { c.fidResync = true; return false }
        for (f in c.recentFids) if (f == fid) { c.fDup = true; return true }
        if (!c.fidResync) {
            val d = (fid - c.lastFid) and 0xFFFF
            if (d >= 0x8000) c.fReorder = true
            else if (d > 1) c.fSkip = true
        }
        c.fidResync = false
        c.lastFid = fid
        if (fid > c.highFid) c.highFid = fid
        c.recentFids[c.recentPos] = fid
        c.recentPos = (c.recentPos + 1) % Geometry.CFW_FID_RING
        return false
    }

    private fun present(arm: Arm, now: Long, batch: BatchCtx? = null) {
        val c = ctx(arm)
        if (c.stActive) return            // a self-test step: present_shadow publishes nothing
        // `FIRMWARE.md` §4, mode 24: on a JBD4010 pair a hinted present transfers only rows
        // y0..y1 to the panel (the framebuffer holds the whole shadow; the panel shows the rest
        // at its next full refresh) — so a hint that misses a changed row is visible HERE, in
        // the oracle, before it is on glass. Any other panel: the full refresh.
        // §4: the hint is honoured only while the panel still shows the whole previous frame and no
        // overlay sits in the framebuffer; otherwise this frame goes whole
        val hide = !c.overlayShown
        // `FIRMWARE.md` §5.3: a present that draws a step goes whole (the hint is ignored for it)
        val hinted = batch?.hint?.takeIf { panelRecord == PANEL_JBD4010 && !c.panelStale && hide && !c.overlayInFb }
        c.panelStale = false
        c.overlayInFb = !hide
        c.presented = true
        val live = leaseLive(c, now)
        if (!live) {
            // No lease: our present lands, but stock will clobber it on its next
            // repaint. Model the present as landing, then rely on tick() for the
            // clobber; a real session must simply hold the lease.
            diag.event("lease", "$arm present WITHOUT a live FB lease — stock will repaint over this")
        }
        // the copy hook's direct path: the shadow into the framebuffer, then the engine's due steps over it (§5.2).
        // Build C1's ruling: the hook draws a step only with a live lease, as §5.6 words it ("`direct_active` with
        // a live lease"); without one — a lapse no message has noticed yet, then a v1 frame, which reads no lease — it
        // takes the stock path: no step, every drawing instance done, no notify (§5.3)
        // §7.3 (C3): `present_shadow` claims the engine word, records the owned rect of every slot that owns and lets the
        // word down; the direct path copies the shadow except inside those rects (read once). A claim that fails records
        // none (the copy is whole) and is counted in field 33. The held copy does not read the lease (§7.3, the
        // text's own reading measured on the host build of the fork's C): with it lapsed only the instances take the stock path
        val left = fwSide(arm) == 2
        // (as ruled) the marks are read first without the word: with no owner nothing is claimed and the copy is C2's;
        // only a claim made while a slot owns can fail and be counted
        val owned = if (!c.motion.anyOwns) emptyList()
                    else if (c.motion.wordHeld) { c.motion.foldsSinceBoot++; emptyList() }
                    else c.motion.jobRects(left)
        if (owned.isEmpty()) c.shadow.copyInto(c.fb) else copyOutside(c.shadow, c.fb, c.stride, owned)
        c.directActive = true
        val hook = c.motion.hookPresent(c.fb, c.stride, left, osTick(now), live, uptimeTicks(now), shadow = c.shadow)
        // `FIRMWARE.md` §5.3: a present that draws a step goes whole (the hint is ignored for it); §7.3 (C3): one on the
        // direct path that draws no step (an owner not due, a PLAY-AFTER waiting) may carry its hint
        val rows = hinted?.takeIf { !hook.whole }
        // while a motion instance is open a whole present marks only the rows it really changed
        // (bookkeeping for the mirror's agreement scan; the panel gets every row all the same)
        val span = if (rows == null && c.motion.slots.any { it != null }) changedSpan(c.fb, c.panel, c.stride) else null
        if (rows == null) c.fb.copyInto(c.panel)
        else System.arraycopy(c.fb, rows.first * c.stride, c.panel, rows.first * c.stride, (rows.last - rows.first + 1) * c.stride)
        if (hook.lastStep) c.panelStale = true       // the next present goes whole
        // §7.3 Steps, as built: a copy that left an owned rect out leaves the stale
        // mark set, so while any instance owns every later present's copy is whole whatever its hint says
        if (live && owned.isNotEmpty()) c.panelStale = true
        // the rows this present wrote — every row for an unhinted one (with a motion open: the rows it changed)
        if (span != null) markRows(c, span)
        else if (rows == null) { c.changedLo = 0; c.changedHi = Geometry.PANEL_H - 1 }
        else { c.changedLo = minOf(c.changedLo, rows.first); c.changedHi = maxOf(c.changedHi, rows.last) }
        c.lastPath = if (rows == null) 0 else 1
        diag.panelChanged(arm)
        // the copy hook counts the direct frame; the refresh that follows is timed
        // (0 here: the model has no clock for it) and, under PRESENTED, reported — by
        // RIGHT only, the sender's lens rule
        c.presentSeq++
        if (c.damageFlags and DamageMsg.FLAG_PRESENTED != 0 && arm == Arm.RIGHT) {
            val body = Pb.cat(Pb.v(1, c.presentSeq), Pb.v(2, 0), Pb.v(3, 0), Pb.v(4, 0), Pb.v(5, fwSide(arm)),
                if ((damageContract ?: 0) >= 2) Pb.v(6, c.lastPath) else ByteArray(0))
            diag.notify(arm, AaFrame.frame(nextSeq(), SettingsMsg.SID, SettingsMsg.FLAG_RESPONSE,
                Pb.cat(Pb.v(1, 3), Pb.v(2, 0), Pb.l(DamageMsg.PRESENTED_FIELD, body)), AaFrame.TYPE_RESPONSE).single())
        }
        // §5.8: the refresh hook sends the owed last-step bodies after the refresh, slot order
        for (b in c.motion.takeOwed()) sendMotion(arm, c, b)
    }

    // ------------------------------------------------------------------ the engine's refresh (§5.2, §5.10)
    /** The copy hook with no direct job: it preserves the Damage frame while the lease is live (the engine draws its
     *  steps over it), else takes the stock path (§5.3: no step, every drawing instance done, no notify, then the
     *  stock copy — `FIRMWARE.md` §9's convention for stock content). The hook's own deadline test notices nothing:
     *  a lapse becomes a release point only inside `cfw_fb_lease_active` (§5.6). */
    private fun hookPreserves(c: LensCtx, now: Long) = c.directActive && leaseLive(c, now)

    /** One refresh queued with no direct job, run through the copy hook and transferred whole. Not stamped as a
     *  Damage frame: fields 15/16, 26 and the presented notify ignore it (§5.3). */
    private fun noJobRefresh(arm: Arm, c: LensCtx, now: Long) {
        if (hookPreserves(c, now)) {
            // the preserve path: an instance is drawn only when its step is due past d (§5.3) — a HOLD is not (§6.4)
            val hook = c.motion.hookPresent(c.fb, c.stride, fwSide(arm) == 2, osTick(now), true, uptimeTicks(now), preserve = true, shadow = c.shadow)
            // decision N.4: an engine step marks only the rows it changed
            val span = changedSpan(c.fb, c.panel, c.stride)
            c.fb.copyInto(c.panel)
            if (hook.lastStep) c.panelStale = true
            markRows(c, span)
            diag.panelChanged(arm)
            for (b in c.motion.takeOwed()) sendMotion(arm, c, b)
            return
        } else {
            c.motion.hookPresent(c.fb, c.stride, fwSide(arm) == 2, osTick(now), false, uptimeTicks(now))
            stockPattern(c.fb)
            c.directActive = false
            c.fb.copyInto(c.panel)
            c.panelStale = true
        }
        c.changedLo = 0; c.changedHi = Geometry.PANEL_H - 1
        diag.panelChanged(arm)
        for (b in c.motion.takeOwed()) sendMotion(arm, c, b)
    }

    /** §7.3 (C3, as ruled): the container's destroy (a CREATE's or REBUILD's
     *  rebuild, the SHUTDOWN teardown) passes C3's one new site, which keys on an owning instance being open, whatever
     *  flag bit 6 says: with one open it ends every owner on that lens as a close does (its 114 body, RIGHT sends; the
     *  stale mark); with none open the destroy is C2's. The model's shadow is one array a CREATE does not replace, so
     *  nothing here reads a freed buffer. */
    private fun containerRebuilt(now: Long) {
        for (arm in Arm.entries) {
            val c = ctx(arm)
            if (!c.motion.anyOwns) continue
            underWord(c) { c.motion.closeOwners(uptimeTicks(now)) }
            for (b in c.motion.takeUiSends()) sendMotion(arm, c, b)
        }
    }

    /** §7.3 (C3): the copy hook's direct path with owners open — [shadow] into [fb] everywhere but inside [rects]. By row
     *  spans ([PixelLoops]; a per-pixel test would make this the largest share of the phone mirror's apply). */
    private fun copyOutside(shadow: ByteArray, fb: ByteArray, stride: Int, rects: List<Rect>) =
        PixelLoops.current().copyOutside(shadow, fb, stride, rects)

    /** Decision N.4: the rows where [fb] differs from [panel] (null: none). */
    private fun changedSpan(fb: ByteArray, panel: ByteArray, stride: Int): IntRange? {
        var lo = -1; var hi = -1
        for (y in 0 until Geometry.PANEL_H) {
            val o = y * stride
            if (java.util.Arrays.mismatch(fb, o, o + stride, panel, o, o + stride) >= 0) { if (lo < 0) lo = y; hi = y }
        }
        return if (lo < 0) null else lo..hi
    }

    private fun markRows(c: LensCtx, span: IntRange?) {
        if (span == null) return
        c.changedLo = minOf(c.changedLo, span.first); c.changedHi = maxOf(c.changedHi, span.last)
    }

    /** §5.10's `{"wake": true}` on [arm] at [now]: the thread plans; a step due with no refresh outstanding is a try
     *  of the gate and a put (both succeed in the model; field 32), then the display task's copy hook and refresh,
     *  synchronously. Nothing due: the thread waits and nothing presents. */
    @Synchronized
    fun conformanceWake(arm: Arm, now: Long) {
        val c = ctx(arm)
        // §8.6 (C4): Pulse's part runs at every wake, before the slots' plan (so no early return of the plan skips it)
        if (pulseBuild()) c.motion.pulse.wake(osTick(now), c.stockBrightness, c.displayGate == 1)
        if (c.motion.plan(osTick(now)) != MotionSim.PLAN_ACT) return
        c.motion.engineFrames++
        c.motion.outstanding = true
        noJobRefresh(arm, c, now)
    }

    /** The thread's plan on [arm] at [now] — the vectors' `W`: a wait in OS ticks, [MotionSim.PLAN_FOREVER] with
     *  nothing drawing, [MotionSim.PLAN_ACT] when a step is due and the thread would queue at once. */
    @Synchronized
    fun conformancePlan(arm: Arm, now: Long): Long {
        val m = ctx(arm).motion
        val slots = m.plan(osTick(now))
        // §8.6 "The plan" (C4): W is the earliest over the slots and Pulse; Pulse's part is its due time less this clock
        val pulse = m.pulse.wait(osTick(now)) ?: return slots
        return if (slots == MotionSim.PLAN_FOREVER) pulse else minOf(slots, pulse)
    }

    /** §8.10 (C4): the harness's `{"brightness": n}` — both lenses' stock byte set to [n] (0..255); nothing is posted. */
    @Synchronized
    fun conformanceBrightness(n: Int) { left.stockBrightness = n; right.stockBrightness = n }

    /** §8.10 (C4) a step's `B` on [arm]: the levels the lens posted since the last call, in order. */
    @Synchronized
    fun conformancePosts(arm: Arm): List<Int> = ctx(arm).motion.pulse.takePosts()

    /** Test doors (§8.10: host pins): [arm]'s Pulse and its stock display gate byte. */
    fun pulseForTest(arm: Arm): PulseSim = ctx(arm).motion.pulse
    fun displayGateForTest(arm: Arm, v: Int) { ctx(arm).displayGate = v }

    /** The notify-114 bodies [arm] has sent since the last call, in send order (only RIGHT sends); a 115 sent
     *  meanwhile is taken with them and not returned ([conformanceSent] returns both). */
    @Synchronized
    fun conformanceNotifies(arm: Arm): List<ByteArray> = conformanceSent(arm).filter { it.first == MOTION_FIELD }.map { it.second }

    /** Every notify [arm] has sent since the last call — 114 and (build C2) 115 bodies with their field, in send order
     *  (the vectors' `N`). */
    @Synchronized
    fun conformanceSent(arm: Arm): List<Pair<Int, ByteArray>> = ctx(arm).motion.sent.toList().also { ctx(arm).motion.sent.clear() }

    /** `FIRMWARE.md` §6.10's `{"input": [devType, eventId, value]}` on [arm]'s lens at [now]: the record through the
     *  input hook, which ends in the stock dispatcher (counted, [conformanceStockCalls]). */
    @Synchronized
    fun conformanceInput(arm: Arm, devType: Int, eventId: Long, value: Long, now: Long) = hook(arm, devType, eventId, value, now)

    /** §6.10's `{"page": on}` on [arm]: whether the EvenHub page is in front (false: a stock page). */
    @Synchronized
    fun conformancePage(arm: Arm, on: Boolean) { ctx(arm).bind.page = on }

    /** The stock dispatcher's calls on [arm] since the last call (the vectors' `K`). */
    @Synchronized
    fun conformanceStockCalls(arm: Arm): Int = ctx(arm).bind.takeStockCalls()

    /** The binding table, S and the hook's counters on [arm], for tests (read under the monitor; not a copy). */
    @Synchronized
    fun bindForTest(arm: Arm): BindSim = ctx(arm).bind

    /** Field 17 on [arm] (the vectors' `G`). */
    @Synchronized
    fun conformanceGen(arm: Arm): Long = ctx(arm).cacheGen

    /** One open instance as the phone's mirror needs it (`FIRMWARE.md` §5.6): its slot, END ordinal and END
     *  CRC, whether it still draws, its areas on [arm]'s lens (an owning instance's: its meeting box, build C3), and its
     *  nominal end — the OS tick its step T is due. */
    data class MotionWindow(val slot: Int, val ordinal: Int, val endCrc: Long, val drawing: Boolean, val areas: List<Rect>, val nominalEndTick: Long)

    /** The open instances on [arm], slot order: the read side of the area-unknown window (the window itself is the
     *  transport's: it ends at the later of RIGHT's notify for (slot, ordinal) and the nominal end). */
    @Synchronized
    fun motionWindows(arm: Arm): List<MotionWindow> = ctx(arm).motion.slots.filterNotNull().map { o ->
        MotionWindow(o.slot, o.ordinal, o.endCrc, o.drawing, if (o.owns) listOf(o.prog.ownedBoth) else areasOf(o, fwSide(arm) == 2),
            (o.t0 + (o.T - 1).toLong() * o.period) and MotionSim.U32)
    }
    // build C3 (as ruled): an owning instance's window is its MEETING BOX, the one box over
    // both lenses (§7.3) — the transport's CLOSE-before-a-write rule reads it, as the glasses' own meeting decisions do,
    // so the phone expects the closes the glasses make; the area-unknown skip ([unknownAreas]) keeps each lens's own
    // owned rect, the rect no present on that lens copies into

    /** An open instance's areas on a lens as the shell's unknown-area skip reads them: its tracks' rects, or for an
     *  owning instance (build C3, `FIRMWARE.md` §7.11) its owned rect on that lens — the rect no present copies into, so
     *  the mirror's view of it waits for the instance's end. */
    private fun areasOf(o: MotionSim.Instance, left: Boolean): List<Rect> =
        if (o.owns) listOf(o.prog.owned(left)) else o.prog.tracks.map { it.rect(left) }

    // ---- build C1: the phone's side of the mirror (`FIRMWARE.md` §5.6). Nothing here changes what the
    // model does with a message; it keeps what the phone's transport compares and what the shell's check skips.
    /** RIGHT's END CRC per (slot, tag, ordinal) since the session's start, written when an accepted PLAY or RETARGET
     *  wrote END (`FIRMWARE.md` §5.6). */
    private val endCrcs = HashMap<Triple<Int, Int, Int>, Long>()
    /** The (slot, tag, ordinal) RIGHT's notify has reported (the transport tells the mirror, `FIRMWARE.md` §5.6). */
    private val motionNotified = HashSet<Triple<Int, Int, Int>>()
    /** The clock the area-unknown window reads (a hardware transport sets its own; the vectors never read it). */
    @Volatile var motionClock: () -> Long = System::currentTimeMillis
    /** A test's view of every image message the model takes at the top level, both lenses, before it is handled. */
    @Volatile var imageObserver: ((Arm, ByteArray) -> Unit)? = null

    /** The (tag, ordinal) of the instance open in [slot] on [arm]'s lens, or null when the slot is empty (build C1's
     *  ruling: a refusal notify for a slot the mirror holds open is a divergence). */
    @Synchronized
    fun motionOpenIn(arm: Arm, slot: Int): Pair<Int, Int>? =
        ctx(arm).motion.slots.getOrNull(slot)?.let { it.tag to it.ordinal }

    /** True while an instance is open on either lens (build C1's ruling: the compositor keeps one sub-message of
     *  the batch's count back for the transport's CLOSE). */
    @Synchronized
    override fun motionOpen(): Boolean = left.motion.anyOpen || right.motion.anyOpen

    /** Stage L (`shell/WindowLanes.kt`): the tag open in [slot] on [arm]'s lens, or null ([motionOpenIn]'s first). */
    @Synchronized
    override fun motionTagIn(arm: Arm, slot: Int): Int? = motionOpenIn(arm, slot)?.first
    override val modelsMotion: Boolean get() = true

    /** The END CRC RIGHT's model wrote for (slot, tag, ordinal) this session, or null. */
    @Synchronized
    fun motionEndCrc(slot: Int, tag: Int, ordinal: Int): Long? = endCrcs[Triple(slot, tag, ordinal)]

    /** RIGHT's notify for (slot, tag, ordinal) arrived: half of that instance's area-unknown window has ended. */
    @Synchronized
    fun motionNotified(slot: Int, tag: Int, ordinal: Int) { motionNotified += Triple(slot, tag, ordinal) }

    /** A session start (the transport's): the records above start again, with the mirror. */
    @Synchronized
    fun motionSessionStart() { endCrcs.clear(); motionNotified.clear() }

    /** §5.6: each open instance's areas on [arm]'s lens from its PLAY until the later of RIGHT's notify for that
     *  (slot, tag, ordinal) and its nominal end — the step-T tick on this model's clock, a signed 32-bit compare — and,
     *  by build C1's ruling, until this model no longer draws it: a tee'd mirror is given no engine wake, so its panel
     *  holds the step its last present drew until a present at or past the end draws step T; the window ends when this
     *  panel really shows END. A closed instance (a CLOSE, a release point, a live keyframe, a meeting write) is not
     *  listed: its END is up. */
    @Synchronized
    override fun unknownAreas(arm: Arm): List<Rect> {
        val m = ctx(arm).motion
        if (!m.anyOpen) return emptyList()
        val now = osTick(motionClock())
        val left = fwSide(arm) == 2
        val out = ArrayList<Rect>()
        for (o in m.slots) {
            if (o == null) continue
            val end = (o.t0 + (o.T - 1).toLong() * o.period) and MotionSim.U32
            val past = ((now - end) and MotionSim.U32).toInt() >= 0
            // build C3 (as ruled; `FIRMWARE.md` §7.11): an owned rect stays out of the scan while its mark stands — a done
            // owner (an out half, the freeze) holds step T there while belief moves on beneath it
            if (past && Triple(o.slot, o.tag, o.ordinal) in motionNotified && !o.drawing && !o.owns) continue
            out += areasOf(o, left)
        }
        return out
    }

    /** The engine's state on [arm], for tests (read under the monitor; not a copy). */
    @Synchronized
    fun motionForTest(arm: Arm): MotionSim = ctx(arm).motion

    /** The engine's busy word around one ui_task section: claimed by compare-exchange from IDLE, let down on every
     *  exit (§5.11 row 3). The model has one thread, so the claim cannot fail; a hook that ran inside would fold.
     *  Every close happens inside one of these sections (a CLOSE, a PLAY's own closes, a live mode 6's, a cache write's
     *  meet), so the stale mark a close owes is set here, before the section's present. */
    private inline fun <T> underWord(c: LensCtx, block: () -> T): T {
        c.motion.claim()
        try { return block() } finally {
            c.motion.letDown()
            if (c.motion.takeStaleMark()) c.panelStale = true
        }
    }

    /** §5.6's close-on-meet for a cache write: the entries of [msg] from [start] (`off` in units of [unit] bytes).
     *  `FIRMWARE.md` §5.11 row 3: on a build with the engine every cache write holds the engine's busy word around its
     *  close-on-meet test and its write, and a write that cannot claim it is refused 14, whole. The model
     *  has one thread, so only a word another holder keeps fails the claim — planted by a test, as a restart that RAM
     *  survives with the word held leaves it. False then: the caller refuses 14. */
    private fun closeMeetingWrite(c: LensCtx, msg: ByteArray, start: Int, unit: Int, now: Long): Boolean {
        if (engineBuild() && c.motion.wordHeld) return false
        if (!c.motion.anyOpen) return true
        val spans = ArrayList<MotionSim.Span>()
        var pos = start
        while (pos + 4 <= msg.size) {
            val off = rd16at(msg, pos) * unit
            val len = rd16at(msg, pos + 2)
            spans += MotionSim.Span(off, off + len)
            pos += 4 + len
        }
        underWord(c) { c.motion.closeMeeting(spans, uptimeTicks(now)) }
        return true
    }

    // ------------------------------------------------------------------ mode 26 (§5.5)
    /** `[26][sub]…`: a self-test step (8) → length (1) → the lease (3) → DRAW2 (9) → ENGINE (15) → the sub's own checks
     *  ([MotionSim]) — then the act under the engine word, let down before the present. Every refusal records its
     *  reason and is captured as an outcome-2 body. The "no shadow" refusal (4) has nothing to read here: the
     *  model's shadow always exists, as for modes 17–23. */
    private fun motionMessage(arm: Arm, c: LensCtx, src: ByteArray, now: Long, present: Boolean, batch: BatchCtx?): Boolean {
        val e = c.motion
        fun no(reason: Int): Boolean {
            diag.event("motion", "$arm mode-26 refused: reason $reason")
            e.captureRefusal(src, reason, uptimeTicks(now))
            return refuse(c, src, reason)
        }
        // build C1's ruling: the step's list is asked before the message's length, also
        // for a mode 26 a batch inside a step carries — 8 with the message's byte, as the step refuses one at its top
        // level. Reached with a step running only from inside a batch: the step's own list refuses a top-level 26.
        if (c.stActive) return no(REF_MODE)
        val c2 = bindBuild()
        val c3 = effectsBuild()
        val c4 = pulseBuild()
        val beats = if (!beatsBuild()) null else if (src.size >= 8) rd16at(src, 6) else 0
        val sub = if (src.size >= 2) src[1].toInt() and 0xFF else -1
        if (sub < 0 || src.size != Fw.motionLength(sub, c2, c3, c4, beats)) return no(REF_LENGTH)
        if (!fbLeaseActive(arm, now)) return no(REF_NO_LEASE)
        // §5.5: the busy word claimed after the lease (14) — in the model only a word a test plants is held
        if (e.wordHeld) return no(REF_BUSY)
        if (c.damageFlags and DamageMsg.FLAG_DRAW2 == 0) return no(REF_DRAW2)
        if (c.damageFlags and Fw.FLAG_ENGINE == 0) return no(REF_UNARMED)
        val slot = src[2].toInt() and 0xFF
        val left = fwSide(arm) == 2
        val tick = osTick(now)
        // §7.2 (C3): EFFECTS read once per message, at its first use; every later test in it uses that value
        val armed = c3 && c.damageFlags and Fw.FLAG_EFFECTS != 0
        fun params(at: Int) = IntArray(4) { rd16at(src, at + 2 * it).toShort().toInt() }
        // §6.5 (build C2): subs 3–5 carry S at 3, a list at 5 and a cursor at 6; slot and list 0xFF for DISCARD and
        // SETTLE; a named list's cursor below its count (12). BIND is not checked
        val s = if (c2 && sub in 3..5) rd16at(src, 3) else 0
        val list = if (c2 && sub in 3..5) src[5].toInt() and 0xFF else 0
        val cursor = if (c2 && sub in 3..5) rd16at(src, 6) else 0
        var stopped = false
        // no range on P0..P3 here; READING: an unknown sub is a value (12) at this position
        val reason = when (sub) {
            0 -> { val period = src[3].toInt() and 0xFF
                   if (slot >= MotionSim.SLOTS || period !in MotionSim.P_MIN..MotionSim.P_MAX) REF_VALUE
                   else underWord(c) { e.play(c.textureCache, c.shadow, c.stride, left, slot, period, rd16at(src, 4), rd16at(src, 6),
                                              rd16at(src, 8), params(10), tick, uptimeTicks(now), armed) } }
            1 -> if (slot >= MotionSim.SLOTS) REF_VALUE
                 else underWord(c) { e.retarget(c.textureCache, c.shadow, c.stride, left, slot, params(3), tick, armed) }
            // §7.7 (C3) PLAY-AFTER: EFFECTS (15) → slot and period, `after` 0..3 and not `slot` (12) → [MotionSim.playAfter]
            MotionSim.SUB_AFTER -> if (!c3) REF_VALUE
                 else if (!armed) REF_UNARMED
                 else { val period = src[3].toInt() and 0xFF; val after = src[8].toInt() and 0xFF
                        if (slot >= MotionSim.SLOTS || period !in MotionSim.P_MIN..MotionSim.P_MAX || after >= MotionSim.SLOTS || after == slot) REF_VALUE
                        else underWord(c) { e.playAfter(c.textureCache, c.shadow, c.stride, left, slot, period, rd16at(src, 4), rd16at(src, 6),
                                                        after, params(9), tick, uptimeTicks(now), armed) } }
            // build C1's ruling: a CLOSE that ends an open instance (drawing or done) marks the panel stale ([underWord]
            // sets it), so the present that follows — its own alone, the batch's in a batch — goes whole and shows END
            2 -> if (slot >= MotionSim.SLOTS && slot != 0xFF) REF_VALUE
                 else underWord(c) { if (slot == 0xFF) e.closeAll(uptimeTicks(now)) else e.close(slot, uptimeTicks(now)); 0 }
            // §6.5 COMMIT: the walk (5, `self` 5), areas (2), `none` (2), values (12) in [MotionSim.commit]; the cursor
            // only when S is the list's newest fire
            3 -> if (!c2) REF_VALUE
                 else if (slot >= MotionSim.SLOTS || list >= BindSim.LISTS || !c.bind.cursorOk(list, cursor)) REF_VALUE
                 else underWord(c) {
                     e.commit(c.textureCache, c.shadow, c.stride, left, slot, s, rd16at(src, 8), params(10), uptimeTicks(now), armed)
                         .also { if (it == 0) c.bind.commitCursor(list, s, cursor) }
                 }
            // §6.5 DISCARD: locals tagged at or after S stopped; the named list's cursor set, clearing lost
            4 -> if (!c2) REF_VALUE
                 else if ((slot >= MotionSim.SLOTS && slot != 0xFF) || (list >= BindSim.LISTS && list != 0xFF) || !c.bind.cursorOk(list, cursor)) REF_VALUE
                 else underWord(c) { e.discard(slot, s, uptimeTicks(now)); c.bind.setCursor(list, cursor); 0 }
            // §6.5 SETTLE: held locals older than `age` stopped; the cursor unless a local at or after S still draws
            5 -> if (!c2) REF_VALUE
                 else if ((slot >= MotionSim.SLOTS && slot != 0xFF) || (list >= BindSim.LISTS && list != 0xFF) || !c.bind.cursorOk(list, cursor)) REF_VALUE
                 else underWord(c) {
                     stopped = e.settle(slot, s, rd16at(src, 8), tick, uptimeTicks(now))
                     if (!e.localDrawingFrom(slot, s)) c.bind.setCursor(list, cursor)
                     0
                 }
            // §8.6 (C4) PULSE: flag bit 7 (15, read under the word) → the values (12) → the schedule written; the thread
            // made when it is the boot's first engine message. Without bit 13 sub 9 is an unknown sub (below)
            MotionSim.SUB_PULSE -> if (!c4) REF_VALUE
                 else if (c.damageFlags and Fw.FLAG_PULSE == 0) REF_UNARMED
                 else { val t0 = rd32at(src, 2).toInt(); val period = rd32at(src, 6); val count = rd16at(src, 10)
                        val depth = src[12].toInt(); val attack = src[13].toInt() and 0xFF; val decay = rd16at(src, 14)
                        if (!PulseSim.valuesOk(t0, period, count, depth, attack, decay)) REF_VALUE
                        else underWord(c) { e.pulse.write(tick, t0, period, count, depth, attack, decay); e.threadExists = true; 0 } }
            // §8.6 "BEATS": PULSE's order — flag bit 7 (15) → the values (12) → the schedule replaced, whichever form it had.
            // A beat word: its start in bits 0–23, its depth (s8) in bits 24–31. Without bit 26 sub 10 is an unknown sub (below)
            MotionSim.SUB_BEATS -> if (beats == null) REF_VALUE
                 else if (c.damageFlags and Fw.FLAG_PULSE == 0) { REF_UNARMED }
                 else { val t0 = rd32at(src, 2).toInt(); val attack = src[8].toInt() and 0xFF; val decay = rd16at(src, 10)
                        val starts = IntArray(beats) { rd32at(src, 12 + 4 * it).toInt() and 0xFFFFFF }
                        val depths = IntArray(beats) { src[15 + 4 * it].toInt() }
                        if (!PulseSim.beatsOk(t0, src[9].toInt(), attack, decay, starts, depths)) REF_VALUE
                        else underWord(c) { e.pulse.writeBeats(tick, t0, attack, decay, starts, depths); e.threadExists = true; 0 } }
            // as ruled: an unknown sub (3..255; 6..255 on a bit-10 build) held to length 3 above, then 12 here; its
            // body carries no slot
            else -> REF_VALUE
        }
        if (reason != 0) return no(reason)
        diag.event("motion", "$arm mode-26 sub $sub slot $slot accepted")
        // build C1 (`FIRMWARE.md` §5.6): the mirror's record of RIGHT's END CRC per (slot, tag, ordinal), for the
        // phone's compare with a notify that may arrive after the instance is gone; build C2: a COMMIT's END under
        // (slot, S, 0), the key outcome 3 and the adopted instance's outcome 0 carry
        if (arm == Arm.RIGHT && (sub in 0..1 || sub == MotionSim.SUB_AFTER)) e.slots[slot]?.let { o -> endCrcs[Triple(o.slot, o.tag, o.ordinal)] = o.endCrc }
        if (arm == Arm.RIGHT && sub == 3) endCrcs[Triple(slot, s, 0)] = e.lastCommitCrc
        // as ruled: every accepted mode-26 message presents as the other gated modes do, a CLOSE too; §6.5: a SETTLE
        // only when it stopped one (alone, one that stopped nothing leaves the panel stale, [dispatchTop])
        // §8.6: a PULSE and a BEATS draw nothing and ask for no present (in a batch they ride the batch's)
        if (present && sub != MotionSim.SUB_PULSE && sub != MotionSim.SUB_BEATS && (sub != 5 || !c2 || stopped)) present(arm, now, batch)
        return true
    }

    // ------------------------------------------------------------------ build C2: mode 27, mode 28, the hook (§6)
    /** `[27][sub]…` (§6.3): [BindSim.op27]'s checks and write; a refusal is recorded (telemetry 23–25) and sends no
     *  notify. Not gated: it presents nothing — in a batch the batch's present is the batch's. */
    private fun bindMessage(arm: Arm, c: LensCtx, src: ByteArray, now: Long): Boolean {
        val reason = c.bind.op27(bindLens(arm, c, now), src, c.stActive)
        if (reason == 0) { diag.event("bind", "$arm mode-27 sub ${src[1].toInt() and 0xFF} accepted"); return true }
        diag.event("bind", "$arm mode-27 refused: reason $reason")
        return refuse(c, src, reason)
    }

    /** Mode 28 (§6.6): `[28] off4 u16 · x s16 (or xL · xR) · y s16 · options u8 · H u16` — the v2 record drawn H rows
     *  tall, output row r from source row `⌊(2r + 1)·h / (2H)⌋`, columns as they are; clip, options and transparency
     *  as mode 17. Order: no shadow (4; the model's always exists) → length (1) → the lease (3) → DRAW2 (9) → H (12) →
     *  the record (5). */
    private fun scaledDraw(arm: Arm, c: LensCtx, src: ByteArray, now: Long, present: Boolean, batch: BatchCtx?): Boolean {
        val pair = src[0].toInt() and CfwStereo != 0
        if (src.size != (if (pair) Fw.MODE28_PAIR_LEN else Fw.MODE28_LEN)) return refuse(c, src, REF_LENGTH)
        if (!fbLeaseActive(arm, now)) return refuse(c, src, REF_NO_LEASE)
        if (c.damageFlags and DamageMsg.FLAG_DRAW2 == 0) return refuse(c, src, REF_DRAW2)
        val y = rd16at(src, if (pair) 7 else 5).toShort().toInt()
        val options = src[if (pair) 9 else 7].toInt() and 0xFF
        val hOut = rd16at(src, if (pair) 10 else 8)
        if (hOut !in 1..MotionSim.H_MAX) return refuse(c, src, REF_VALUE)
        val img = image2At(c, rd16at(src, 1) * 4) ?: return refuse(c, src, REF_RECORD)
        val x = rd16at(src, if (pair) (if (fwSide(arm) == 2) 3 else 5) else 3).toShort().toInt()
        val clip = Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H).let { p -> batch?.clip?.let { p.intersect(it) } ?: p }
        val lut = makeLut(options)
        val transparent = options and Fw.OPT_TRANSPARENT != 0
        for (r in 0 until hOut) {
            val yy = y + r
            if (yy < clip.y || yy >= clip.bottom) continue
            val row = MotionSim.scaledRow(r, img.h, hOut) * img.w
            for (col in 0 until img.w) {
                val xx = x + col
                if (xx < clip.x || xx >= clip.right) continue
                val color = img.levels[row + col].toInt() and 0x0F
                if (transparent && color == 0) continue
                setNibble(c.shadow, c.stride, xx, yy, lut[color])
            }
        }
        if (present) present(arm, now, batch)
        return true
    }

    /** The input hook on [arm]'s lens (§6.2), the record `{devType u16, eventId u32, value u32}`: [BindSim.hook]. */
    private fun hook(arm: Arm, devType: Int, eventId: Long, value: Long, now: Long) {
        val c = ctx(arm)
        c.bind.hook(bindLens(arm, c, now), devType, eventId, value)
    }

    // ------------------------------------------------------------------ mode 25 (§5.9)
    /** `[25][zlib]`: length ≥ 3 (1) → not in a batch or a step (8) → the lease (3) → DRAW2 (9) → ZWRITE (15) → the
     *  inflate, at most 16,384 B and ending cleanly (13; the model never runs short of memory, 11) → mode 19's own
     *  checks and semantics on the list, one bump per message. READING: bytes after the stream's end are ignored,
     *  as mode 6's decode ignores them. */
    private fun zwrite(arm: Arm, c: LensCtx, src: ByteArray, now: Long, batch: BatchCtx?): Boolean {
        // as ruled: a batch's or a step's own list refuses mode 25 before this handler is reached, so §5.9's
        // "not in a batch or a step (8)" is decided there; reaching it from inside one is a defect of this model
        check(batch == null && !c.stActive) { "mode 25 reached its handler inside a batch or a self-test step" }
        if (src.size < 3) return refuse(c, src, REF_LENGTH)
        if (!fbLeaseActive(arm, now)) return refuse(c, src, REF_NO_LEASE)
        if (c.damageFlags and DamageMsg.FLAG_DRAW2 == 0) return refuse(c, src, REF_DRAW2)
        if (c.damageFlags and Fw.FLAG_ZWRITE == 0) return refuse(c, src, REF_UNARMED)
        val list = inflateList(src) ?: run {
            diag.event("decode", "$arm mode-25 stream does not inflate cleanly to at most ${Fw.ZWRITE_MAX} B")
            return refuse(c, src, REF_STREAM)
        }
        return cacheWriteList(arm, c, src, list, 0, now)
    }

    private fun inflateList(src: ByteArray): ByteArray? {
        val inf = java.util.zip.Inflater()
        try {
            inf.setInput(src, 1, src.size - 1)
            val out = ByteArray(Fw.ZWRITE_MAX + 1)
            var o = 0
            while (!inf.finished()) {
                val n = try { inf.inflate(out, o, out.size - o) } catch (e: java.util.zip.DataFormatException) { return null }
                o += n
                if (o > Fw.ZWRITE_MAX) return null
                if (inf.finished()) break
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) return null
            }
            return out.copyOf(o)
        } finally {
            inf.end()
        }
    }

    // ------------------------------------------------------------- the self-test (mode 16)
    /** `FIRMWARE.md` §3: [16][0] begin (the lease held; a zeroed scratch shadow), [16][1][msg]
     *  a step — the message through the same dispatcher against the scratch, presents
     *  suppressed, the self-test's own frame-order diagnostics swapped in — then the scratch
     *  CRC-32, the step count and the refusal recorded; [16][2] end. A step that cannot run
     *  (no begin, the lease lapsed) is refused and not counted. Modes 13/14 read the live
     *  cache; a cache write or a non-drawing mode is refused and counted. */
    private fun selfTest(arm: Arm, c: LensCtx, src: ByteArray, now: Long): Boolean {
        if (src.size < 2) return refuse(c, src, REF_LENGTH)       // `FIRMWARE.md` §4: every image-lane refusal records
        when (src[1].toInt() and 0xFF) {
            0 -> {
                if (!fbLeaseActive(arm, now)) { diag.event("selftest", "$arm begin refused: no FB lease"); return refuse(c, src, REF_NO_LEASE) }
                c.stShadow = ByteArray(c.stride * Geometry.PANEL_H)
                c.stSeq = 0; c.stRefused = false; c.stCrc = 0; c.stDiag = DiagState(); c.stSeeded = false
                c.stSlots.fill(null)                     // a begin starts with empty save-under slots
                diag.event("selftest", "$arm begin: scratch shadow allocated and zeroed")
                return true
            }
            2 -> { freeScratch(c); diag.event("selftest", "$arm end: scratch freed"); return true }
            1 -> {
                if (src.size < 3) return refuse(c, src, REF_LENGTH)
                if (!fbLeaseActive(arm, now)) { diag.event("selftest", "$arm step refused: the lease lapsed (scratch freed)"); return refuse(c, src, REF_NO_LEASE) }
                val scratch = c.stShadow ?: run { diag.event("selftest", "$arm step refused: no begin"); return refuse(c, src, REF_SCRATCH) }
                val msg = src.copyOfRange(2, src.size)
                var ok = false
                val inner = msg[0].toInt() and 0x7F
                // build C1's ruling: the step's own list decides first, whatever the message's length — modes 25
                // and 26 are not drawing messages here, refused 8 with the message's byte (below)
                // §6.6: mode 28 is allowed in a step on a bit-10 build; mode 27 is not (§6.3: 8, the message's byte)
                if (inner in Fw.SELF_TEST_MODES || (inner == 28 && bindBuild())) {
                    val live = c.shadow; val liveSeeded = c.seeded
                    c.shadow = scratch; c.seeded = c.stSeeded
                    swapDiag(c)                          // the self-test's diagnostics; mode 23 picks its own slot set
                    c.stActive = true
                    try { ok = dispatchImage(arm, msg, now) } finally {
                        c.stActive = false
                        swapDiag(c)
                        c.stSeeded = c.seeded
                        c.shadow = live; c.seeded = liveSeeded
                    }
                } else {
                    diag.event("selftest", "$arm step refused: mode ${msg[0].toInt() and 0x7F} is not a drawing message")
                    // decision A.2 on a build with the engine: a refused mode 26 is captured as an outcome-2 body, the
                    // step's refusal too (the fields the message holds)
                    if (inner == 26 && engineBuild()) c.motion.captureRefusal(msg, REF_MODE, uptimeTicks(now))
                    refuse(c, msg, REF_MODE)             // recorded with the step's message, as the C does
                }
                c.stSeq++
                c.stRefused = !ok
                c.stCrc = java.util.zip.CRC32().also { it.update(scratch) }.value
                return ok
            }
            else -> return refuse(c, src, REF_VALUE)
        }
    }

    private fun swapDiag(c: LensCtx) {
        val s = c.stDiag
        val t = DiagState()
        t.lastFid = c.lastFid; t.highFid = c.highFid; t.fidResync = c.fidResync; t.diagSeen = c.diagSeen
        t.fDup = c.fDup; t.fSkip = c.fSkip; t.fReorder = c.fReorder; t.recentPos = c.recentPos
        c.recentFids.copyInto(t.recentFids)
        c.lastFid = s.lastFid; c.highFid = s.highFid; c.fidResync = s.fidResync; c.diagSeen = s.diagSeen
        c.fDup = s.fDup; c.fSkip = s.fSkip; c.fReorder = s.fReorder; c.recentPos = s.recentPos
        s.recentFids.copyInto(c.recentFids)
        c.stDiag = t
    }

    // ------------------------------------------------- direct seams for tests
    // Unit-testing the mode dispatcher means handing it a message and reading the
    // resulting pixels. Everything else still goes the long way round through
    // write() and the reassembler; these three exist so a decode test does not
    // have to build a whole EvenHub image session to exercise one mode byte.

    /** Grant [arm] a framebuffer lease expiring at [deadline] (modeled clock). */
    @Synchronized
    fun forceLease(arm: Arm, deadline: Long) { ctx(arm).leaseDeadline = deadline }

    /** Dispatch one reassembled image message as the deferred worker would. */
    @Synchronized
    fun dispatchForTest(arm: Arm, src: ByteArray, now: Long): Boolean =
        dispatchTop(arm, src, now)

    /** Paint the whole shadow one 4bpp [level] — a known background to draw onto. */
    @Synchronized
    fun fillShadowForTest(arm: Arm, level: Int) {
        require(level in 0..15) { "level $level" }
        ctx(arm).shadow.fill(((level shl 4) or level).toByte())
    }

    private fun rectCopy4bpp(shadow: ByteArray, stride: Int, sL: Int, sT: Int, dL: Int, dT: Int, w: Int, h: Int) {
        // Nibble-accurate copy with overlap safety: stage the source region first.
        val tmp = Array(h) { IntArray(w) }
        for (y in 0 until h) for (x in 0 until w) tmp[y][x] = getNibble(shadow, stride, sL + x, sT + y)
        for (y in 0 until h) for (x in 0 until w) setNibble(shadow, stride, dL + x, dT + y, tmp[y][x])
    }

    private fun getNibble(buf: ByteArray, stride: Int, x: Int, y: Int): Int {
        val b = buf[y * stride + (x shr 1)].toInt() and 0xFF
        return if (x and 1 == 0) b shr 4 else b and 0x0F
    }

    private fun setNibble(buf: ByteArray, stride: Int, x: Int, y: Int, v: Int) {
        val i = y * stride + (x shr 1)
        val b = buf[i].toInt() and 0xFF
        buf[i] = (if (x and 1 == 0) (v shl 4) or (b and 0x0F) else (b and 0xF0) or v).toByte()
    }

    /** A visibly-not-ours pattern standing in for the stock LVGL dashboard: what the wearer sees
     *  once the stock compositor repaints after a release point. Not painted at the release
     *  itself — the firmware paints nothing there — so a test that wants it asks for it ([stockRepaint]). */
    private fun stockPattern(panel: ByteArray) {
        // What the stock compositor actually paints is its own widgets, which no offline model
        // predicts — so `FIRMWARE.md` §9 fixes a CONVENTION for the two harnesses, as it does for
        // the all-zero panel they start from: every byte 0x5A, visibly not ours. Both sides paint
        // the same thing, so a `"stock": true` step can compare the panel (without the event,
        // §4's "stock content reached the framebuffer" would be the one stale condition compared nowhere).
        panel.fill(0x5A)
    }

    /** The stock compositor's repaint, as an event of its own — the `{"stock": true}` vector op
     *  (`FIRMWARE.md` §9), whose counterpart in the fork's host harness is a stock copy plus a
     *  refresh.
     *
     *  It is NOT unconditional (measured against the C): while the lease is
     *  held and a Damage frame is up, the firmware's copy hook returns early to preserve the
     *  direct frame and the refresh that follows transfers that same frame, so the panel does not
     *  change and nothing goes stale. Stock content reaches the framebuffer only once the direct
     *  path is not active — after a release point, a lapse, or a copy that failed — which is the
     *  §4 stale condition this event exists to drive. */
    @Synchronized        // the panel's other writer, under the monitor [readPanel] reads it with
    fun stockRepaint(arm: Arm, now: Long) {
        val c = ctx(arm)
        // the copy hook decides as for an engine refresh (§5.2): a Damage frame copied and a live lease preserve it —
        // and while an instance draws, that present draws its due step (§5.3: "an engine refresh or any phone frame"
        // includes a refresh that is neither); the stock path turns every drawing instance done, no notify
        if (hookPreserves(c, now)) {
            if (c.motion.anyDrawing) noJobRefresh(arm, c, now)
            return                                           // the direct frame is preserved
        }
        c.motion.hookPresent(c.fb, c.stride, fwSide(arm) == 2, osTick(now), false, uptimeTicks(now))
        stockPattern(c.fb)
        c.directActive = false
        c.fb.copyInto(c.panel)
        c.changedLo = 0; c.changedHi = Geometry.PANEL_H - 1
        c.panelStale = true
        diag.panelChanged(arm)
    }

    // ------------------------------------------------------------------ launch (sid 0x01)
    /** The connect prelude: acked on RIGHT with the request type and msgId echoed
     *  (the reference resolves it on (sid, msgId)). */
    private fun launch(payload: ByteArray) {
        val fields = try { Pb.fields(payload) } catch (e: IllegalArgumentException) {
            diag.event("proto", "unparseable 01 payload"); return
        }
        val type = (fields.firstOrNull { it.field == 1 }?.varint ?: -1L).toInt()
        val msgIdRaw = fields.firstOrNull { it.field == 2 }?.varint ?: -1L
        if (msgIdRaw > 0xFF) {
            diag.event("msgid", "sid-0x01 msgId $msgIdRaw > 255 — frame SILENTLY dropped")
            return
        }
        preludeSeen = true
        preludeAcks++
        diag.event("launch", "connect prelude (type $type, msgId $msgIdRaw) acked")
        diag.notify(Arm.RIGHT, AaFrame.frame(nextSeq(), LaunchMsg.SID, LaunchMsg.FLAG_RESPONSE,
            LaunchMsg.response(type, msgIdRaw.toInt()), AaFrame.TYPE_RESPONSE).single())
    }

    // ------------------------------------------------------------------ settings
    private fun settings(arm: Arm, payload: ByteArray, now: Long) {
        val fields = try { Pb.fields(payload) } catch (e: IllegalArgumentException) {
            diag.event("proto", "unparseable 09 payload"); return
        }
        val damage = fields.firstOrNull { it.field == DamageMsg.CONTROL_FIELD }?.bytes
        if (damage != null) damageControlWritesSeen++
        if (damage != null && damageContract != null) {
            ctx(arm).made = true                             // a Damage control op makes the context (§6.2 step 1)
            damageControl(arm, damage, now)
            if (arm == Arm.LEFT && duplicateControlReplies) {
                // the forwarded copy, answered again by RIGHT a few ms later — later, as on the
                // glasses, so a waiter registered in between sees it (the keeper's race)
                val copy = damage.copyOf()
                val later = duplicateReplyDelayMs
                Thread {
                    Thread.sleep(later)
                    synchronized(this) { damageControl(Arm.RIGHT, copy, now + later) }
                }.apply { isDaemon = true }.start()
            }
            return
        }
        val control = fields.firstOrNull { it.field == SettingsMsg.CONTROL_FIELD }?.bytes
        if (control != null && control.size == 6 && control[0] == 'F'.code.toByte() &&
            control[1] == 'C'.code.toByte()
        ) {
            if (damageContract != null) ctx(arm).made = true  // the lease ops reach the context too (§6.2 step 1)
            when (control[3].toInt()) {
                SettingsMsg.OP_FB_ACQUIRE -> {
                    acquiresSeen++
                    // settings_ext.c: "A fresh lease must earn preservation with a
                    // newly presented direct frame; a renewal keeps the current one."
                    // A FRESH acquire — no lease, or one already lapsed — releases the
                    // texture cache; a renewal of a live lease keeps it.
                    val c = ctx(arm)
                    // NOTE the order: fbLeaseActive() is not a pure query — it
                    // releases the cache itself when it notices a lapse, so the
                    // "was there one?" question has to be asked BEFORE it runs
                    // or this narration can never fire
                    val hadCache = c.textureCache != null
                    if (c.leaseDeadline == 0L || leaseLapsed(c, now)) {
                        leaseFreshAcquire(arm, c)
                        if (hadCache)
                            diag.event("texture", "$arm fresh FB lease after a lapse — " +
                                (if (c.textureCache != null) "texture cache carried over under CACHE_KEEP (FIRMWARE.md §3)"
                                else "texture cache freed; the atlas must be uploaded again"))
                    }
                    c.leaseDeadline = now + leaseSpan()
                    diag.event("lease", "$arm FB lease acquired/renewed (90 s)")
                }
                SettingsMsg.OP_FB_RELEASE -> {
                    releasesSeen++
                    ctx(arm).leaseDeadline = 0
                    val kept = leaseEnded(arm, ctx(arm))  // settings_ext.c releases the cache here, or keeps it
                    ctx(arm).damageFlags = 0              // FIRMWARE.md §3: a release point clears the flags, a settled lapse before it or not
                    ctx(arm).panelStale = true            // the pixels are stock's next repaint, not ours to paint
                    diag.event("lease", "$arm FB lease released — stock repaints, " +
                        "texture cache ${if (kept) "kept under CACHE_KEEP" else "freed"}")
                    diag.panelChanged(arm)
                }
                SettingsMsg.OP_WEAR_QUERY -> {
                    // ~/damage-cfw patches/settings_ext.c, the control handler's op 7: answers from the
                    // cached state when it is 1 or 2 — no test of the switch and none of the lease. Only
                    // RIGHT can send; LEFT runs the op and reports nothing.
                    wearQueriesSeen++
                    if (arm == Arm.RIGHT) {
                        if (wearCached in 1..2) sendWearEvent(wearCached == 2)
                    } else if (duplicateControlReplies) {
                        // the copy LEFT forwards, answered by RIGHT a few ms later — the same inferred
                        // model as field 112's second reply above
                        val later = duplicateReplyDelayMs
                        Thread {
                            Thread.sleep(later)
                            synchronized(this) { if (wearCached in 1..2) sendWearEvent(wearCached == 2) }
                        }.apply { isDaemon = true }.start()
                    }
                }
                else -> diag.event("lease", "$arm control op ${control[3]} (unmodeled)")
            }
            return
        }
        val cmdId = (Pb.varintField(payload, 1) ?: 0L).toInt()
        if (cmdId == 2) {
            // Settings READ -> response carrying the capability string in field 100.
            // Field 104 (the 21-byte mic read-back) trails it on every response since
            // a5d1c31 — modeled so a parser that assumes field 100 is last fails HERE
            // rather than on glass. Contents are inert for us; only the shape matters.
            // Field 4 is the stock device-info block; battery=12 / charging=13
            // (G2CC docs/G2_BLE_PROTOCOL.md §10, capture-confirmed) — modeled so
            // the chrome's battery path is exercised offline.
            val msgId = (Pb.varintField(payload, 2) ?: 0L).toInt()
            deviceInfoReadsSeen++
            // field 10 (`wearDetectionSwitchRestored`, g2-kit gen/g2_setting_pb.ts) is in the block
            // only while the switch is on — proto3 leaves a zero out — so with it off the answer has
            // no field 10; charging (13) follows its knob. The block itself can be withheld from the
            // f4-sub-request form, as the glasses do ([capabilityReadCarriesDeviceInfo]).
            val bare = fields.none { it.field == 4 }
            val resp = Pb.cat(
                Pb.v(1, 2), Pb.v(2, msgId),
                if (bare || capabilityReadCarriesDeviceInfo) Pb.l(4, Pb.cat(
                    if (wearDetectionSwitch) Pb.v(SettingsMsg.WEAR_SWITCH_RESTORED_FIELD, 1) else ByteArray(0),
                    Pb.v(12, batteryPct), Pb.v(13, if (charging) 1 else 0),
                    if (reportSilentRestored) Pb.v(SettingsMsg.SILENT_RESTORED_FIELD, if (silentMode) 1 else 0) else ByteArray(0)))
                else ByteArray(0),
                Pb.l(SettingsMsg.CAPABILITY_FIELD, capabilityString.toByteArray(Charsets.UTF_8)),
                Pb.l(SettingsMsg.MIC_STATUS_FIELD, micStatusBody()),
                damageContract?.let { v ->
                    Pb.l(DamageMsg.CAPS_FIELD, Pb.cat(Pb.s(1, "DMG"), Pb.v(2, v), Pb.v(3, features())))
                } ?: ByteArray(0),
            )
            diag.notify(Arm.RIGHT, AaFrame.frame(nextSeq(), SettingsMsg.SID,
                SettingsMsg.FLAG_RESPONSE, resp, AaFrame.TYPE_RESPONSE).single())
        } else if (cmdId == 1) {
            // Settings WRITE. The only one Damage sends is brightness — f3 =
            // DeviceReceiveInfoFromAPP{f1 = brightness{f1=auto[, f2=level]}}
            // (faceclaw BleProtocol.buildSetBrightness). Stored for tests.
            if (eatSettingsWrites > 0) {
                eatSettingsWrites--
                diag.event("settings", "write EATEN (test knob, ${eatSettingsWrites} more)")
                return
            }
            val info = Pb.bytesField(payload, 3)
            val bri = info?.let { Pb.bytesField(it, 1) }
            if (bri != null) {
                brightnessAuto = Pb.varintField(bri, 1) == 1L
                brightnessLevel = if (brightnessAuto) null else (Pb.varintField(bri, 2) ?: 0L).toInt()
                diag.event("settings", "brightness -> ${if (brightnessAuto) "auto" else "$brightnessLevel"}")
            } else {
                diag.event("settings", "unmodeled settings write: ${payload.take(16).joinToString("") { "%02x".format(it) }}")
            }
            // the answer — `09-00` echoing the msgId (G2CC
            // docs/G2_BLE_PROTOCOL.md §3 row 15: `09-20 type 1` → `09-00`;
            // faceclaw awaits the same ack). Body shape beyond f1/f2 is not
            // modeled: the transport matches on f2 alone.
            val msgId = (Pb.varintField(payload, 2) ?: 0L).toInt()
            settingsWritesAnswered++
            diag.notify(Arm.RIGHT, AaFrame.frame(nextSeq(), SettingsMsg.SID,
                SettingsMsg.FLAG_RESPONSE, Pb.cat(Pb.v(1, 1), Pb.v(2, msgId)), AaFrame.TYPE_RESPONSE).single())
        }
    }

    // ------------------------------------------------------------------ input
    /** Inject a gesture as the glasses would REALLY report it (e0-01): scroll
     *  notches ride Text_ItemEvents on the capture container (they carry no
     *  source byte — G2_BLE_PROTOCOL.md §6.6); everything else rides
     *  Sys_ItemEvents. RIGHT arm — Left is silent.
     *
     *  The EventSource field is emitted only for CLICK and DOUBLE_CLICK, because
     *  that is the only case the stock sender writes it (see
     *  `EvenHubMsg.reportsSource`). Modeling a source on long-press would let code
     *  depend on a field that is absent on glass — precisely the kind of silent
     *  sim-only truth this model exists to refuse. */
    @Synchronized
    fun injectGesture(eventType: Int, source: Int = EvenHubMsg.SRC_RING, now: Long = motionClock()) {
        // build C2 (`FIRMWARE.md` §6.1–§6.2): the record reaches the input hook on both lenses before RIGHT's stock
        // message — LEFT about one inter-lens answer first; a dropped answer leaves the gesture to LEFT alone: RIGHT
        // never injects it, so no report and no stock message reach the phone
        recordOf(eventType, source)?.let { (devType, id) ->
            hook(Arm.LEFT, devType, id.toLong(), 0, now)
            if (dropRightAnswers > 0) {
                dropRightAnswers--
                diag.event("input", "RIGHT's inter-lens answer dropped (test knob): LEFT alone handled ${EvenHubMsg.eventName(eventType)}")
                return
            }
            hook(Arm.RIGHT, devType, id.toLong(), 0, now)
        }
        val dev = if (eventType == EvenHubMsg.EV_SCROLL_TOP || eventType == EvenHubMsg.EV_SCROLL_BOTTOM) {
            val text = Pb.cat(Pb.v(1, EvenHubMsg.TEXT_CONTAINER_ID),
                Pb.s(2, EvenHubMsg.TEXT_CONTAINER_NAME), Pb.v(3, eventType))
            Pb.l(2, text)
        } else if (EvenHubMsg.reportsSource(eventType)) {
            Pb.l(3, Pb.cat(Pb.v(1, eventType), Pb.v(2, source)))
        } else {
            Pb.l(3, Pb.v(1, eventType))
        }
        val payload = Pb.cat(Pb.v(1, 2), Pb.l(13, dev))
        diag.notify(Arm.RIGHT, AaFrame.frame(nextSeq(), EvenHubMsg.SID, EvenHubMsg.FLAG_EVENT,
            payload, AaFrame.TYPE_RESPONSE).single())
    }

    /** Test knob: called with each completed image before RIGHT's lens takes LEFT's copy of it (the
     *  inter-lens forward; LEFT acks before either lens decodes, §4) — false keeps it from RIGHT: the test hands it on
     *  later with [conformanceMessage] (RIGHT handling a batch after reads were answered), or never (a forward lost on
     *  RIGHT alone). Null, the default: every image reaches both lenses. */
    @Volatile var rightForward: ((ByteArray) -> Boolean)? = null

    /** Test knob (build C2, §6.1): drop RIGHT's inter-lens answer for this many gestures — LEFT alone runs them. */
    @Volatile var dropRightAnswers = 0

    /** The input record `(devType, eventId)` behind an EvenHub gesture (`FIRMWARE.md` §6.1): id 4 sends direction 2
     *  (SCROLL_BOTTOM) and id 5 direction 1 (SCROLL_TOP); id 0 a single tap, 1 a double tap, 3 the long press and 0xE
     *  its release; devType 4 the ring, 1 RIGHT's temple, 0 LEFT's. Null for an event no touch makes. */
    private fun recordOf(eventType: Int, source: Int): Pair<Int, Int>? {
        val id = when (eventType) {
            EvenHubMsg.EV_CLICK -> 0; EvenHubMsg.EV_DOUBLE_CLICK -> 1
            EvenHubMsg.EV_SCROLL_BOTTOM -> 4; EvenHubMsg.EV_SCROLL_TOP -> 5
            EvenHubMsg.EV_RING_LONG_PRESS -> 3; EvenHubMsg.EV_RING_LONG_PRESS_RELEASE -> 0xE
            else -> return null
        }
        val devType = when (source) { EvenHubMsg.SRC_GLASSES_R -> 1; EvenHubMsg.SRC_GLASSES_L -> 0; else -> BindSim.DEV_RING }
        return devType to id
    }

    // ------------------------------------------------------------------ Damage control (FIRMWARE.md §3)
    /** The §3 ops on [arm]: the flag set (bit 15 PROBE the only implemented bit) and the
     *  telemetry reply every op gets. Modeled fields only — the sim has no timings, heap
     *  arenas, panel record or boot count, and a record leaves out what is not known. */
    private fun damageControl(arm: Arm, body: ByteArray, now: Long) {
        val c = ctx(arm)
        if (body.size != 6 || body[0] != 'D'.code.toByte() || body[1] != 'M'.code.toByte() || body[2].toInt() != 1) {
            c.damageStatus = DamageMsg.STATUS_MALFORMED   // recorded, not answered (§3)
            diag.event("damage", "$arm malformed field-112 body — status 1 recorded, no answer")
            return
        }
        val op = body[3].toInt() and 0xFF
        val arg = (body[4].toInt() and 0xFF) or ((body[5].toInt() and 0xFF) shl 8)
        val contract2 = (damageContract ?: 1) >= 2
        // §5.8: a C1 build implements flag bit 3 ENGINE (feature bit 7) and bit 5 ZWRITE (feature bit 8). READING: §5.8's
        // "ENGINE (needs DRAW2 armed too)" is the PLAY's order (9 before 15), not a refusal of the FLAGS_SET
        // §6.8: a C2 build implements flag bit 4 BIND (feature bit 10) — a FLAGS_SET of BIND alone is taken, status 0
        val implemented = (if (contract2) DamageMsg.FLAGS_IMPLEMENTED else DamageMsg.FLAGS_IMPLEMENTED_V1) or
            (if (engineBuild()) Fw.FLAG_ENGINE else 0) or (if (ridersBuild()) Fw.FLAG_ZWRITE else 0) or
            (if (bindBuild()) Fw.FLAG_BIND else 0) or (if (effectsBuild()) Fw.FLAG_EFFECTS else 0) or
            (if (pulseBuild()) Fw.FLAG_PULSE else 0)     // §8.7 (C4): flag 7 needs ENGINE where it is used, so alone it is taken
        val cacheMaxKib = if (ridersBuild()) Fw.CACHE_MAX_KIB_RIDERS else DamageMsg.CACHE_BUDGET_KIB   // §5.9
        var requestId = 0
        var withCacheCrc = false
        when (op) {
            DamageMsg.OP_TELEMETRY -> { requestId = arg; if (arm == Arm.RIGHT) telemetryReadsSeen++ }   // records no status: field 4 is the register
            DamageMsg.OP_CACHE_INFO -> { requestId = arg; withCacheCrc = true }
            DamageMsg.OP_FLAGS_SET ->
                // contract 2: nothing is armed without the lease (the check settles a lapse first)
                if (contract2 && !fbLeaseActive(arm, now)) c.damageStatus = DamageMsg.STATUS_NO_LEASE
                else if (arg and implemented.inv() != 0) c.damageStatus = DamageMsg.STATUS_UNSUPPORTED
                else { c.damageFlags = arg; c.damageStatus = DamageMsg.STATUS_OK }
            DamageMsg.OP_FLAGS_CLEAR -> { c.damageFlags = 0; c.damageStatus = DamageMsg.STATUS_OK }
            DamageMsg.OP_CACHE_SIZE ->
                // contract 2: the size the cache is allocated at by its first write
                if (!contract2) c.damageStatus = DamageMsg.STATUS_MALFORMED
                else if (!fbLeaseActive(arm, now)) c.damageStatus = DamageMsg.STATUS_NO_LEASE
                else if (arg < DamageMsg.CACHE_MIN_KIB || arg > cacheMaxKib) c.damageStatus = DamageMsg.STATUS_BUDGET
                else if (c.textureCache != null) c.damageStatus = DamageMsg.STATUS_ALLOCATED
                else { c.cacheBytes = arg * 1024; c.damageStatus = DamageMsg.STATUS_OK }
            else -> c.damageStatus = DamageMsg.STATUS_MALFORMED   // unknown op: recorded and answered
        }
        val leased = fbLeaseActive(arm, now)          // notices a lapse first: flags then read 0
        val diagBits = (if (c.fReorder) 1 else 0) or (if (c.fSkip) 2 else 0) or (if (c.fDup) 4 else 0)
        val cache = c.textureCache
        val record = Pb.cat(
            // fields 2 and 12 are OS TICKS, 1.024 per wall-clock ms, as the firmware sends them
            // (`FIRMWARE.md` §3): the model carries milliseconds, so it converts on the way out
            Pb.v(1, requestId), Pb.v(2, msToTicks(now - uptimeOffsetMs)), Pb.v(3, c.damageFlags), Pb.v(4, c.damageStatus),
            Pb.v(11, diagBits), Pb.v(12, if (!leased) 0L else if (clockIsOsTick) (c.leaseDeadline - now) and MotionSim.U32
                                         else msToTicks(c.leaseDeadline - now)), Pb.v(14, fwSide(arm)),
            // field 15 is the last Damage frame's panel-transfer µs and the model has no clock
            // (it says so at the top of this file). §3: "a field omitted when its value is not
            // known" — a 0 sent would have a reader take an unknown as a fact, where fields 5 and 6,
            // equally unknown, are left out.
            Pb.v(16, c.presentSeq), Pb.v(17, c.cacheGen),
            if (cache != null) Pb.v(18, cache.size) else ByteArray(0),
            if (cache != null && withCacheCrc) Pb.v(19, java.util.zip.CRC32().also { it.update(cache) }.value) else ByteArray(0),
            Pb.v(20, c.stSeq),
            if (c.stSeq > 0) Pb.cat(Pb.v(21, if (c.stRefused) 1 else 0), Pb.v(22, c.stCrc)) else ByteArray(0),
            if (contract2 && c.refSeen) Pb.cat(Pb.v(23, c.refMode), Pb.v(24, c.refReason), Pb.v(25, c.refSeq)) else ByteArray(0),
            if (contract2) Pb.v(26, c.lastPath) else ByteArray(0),
            // §5.8 (build C1): 30 the slots and the thread, 31 the last notify sequence, 32 engine frames, 33 folds;
            // 34 (a present's step-drawing µs) and 27–29 (the arenas' largest blocks) are values the model does not
            // know, so they are left out, as 7–9 and 15 are
            if (engineBuild()) Pb.cat(Pb.v(30, c.motion.field30()), Pb.v(31, c.motion.sequence),
                Pb.v(32, c.motion.engineFrames), Pb.v(33, c.motion.foldsSinceBoot)) else ByteArray(0),
            // §6.8 (build C2): 35 matched events since boot, 36 the last S, 38 reports whose send failed (the model's
            // sends never fail), 39 the event ids with a live entry — always sent on a bit-10 build; 37 is a µs figure
            // the model does not know, left out as 34 is
            if (bindBuild()) Pb.cat(Pb.v(35, c.bind.matched), Pb.v(36, c.bind.seq), Pb.v(38, 0), Pb.v(39, c.bind.field39())) else ByteArray(0),
            // §7.9 (build C3): 40 the owning slots (bits 0–3) and the PLAY-AFTER slots that have drawn nothing (4–7)
            if (effectsBuild()) Pb.v(40, c.motion.field40()) else ByteArray(0),
            // §8.7 (build C4): 42 the last level this lens posted (0: none this boot), 43 its posts since boot — always sent
            // on a bit-13 build
            if (pulseBuild()) Pb.cat(Pb.v(42, c.motion.pulse.lastPosted), Pb.v(43, c.motion.pulse.posts)) else ByteArray(0),
        )
        diag.event("damage", "$arm op $op status ${c.damageStatus} flags 0x${c.damageFlags.toString(16)}")
        // only RIGHT can send: FUN_00475b14 refuses on the left lens (CLAIMS.md)
        if (arm != Arm.RIGHT) return
        diag.notify(arm, AaFrame.frame(nextSeq(), SettingsMsg.SID, SettingsMsg.FLAG_RESPONSE,
            Pb.cat(Pb.v(1, 3), Pb.v(2, 0), Pb.l(DamageMsg.TELEMETRY_FIELD, record)), AaFrame.TYPE_RESPONSE).single())
    }

    @Synchronized
    fun damageFlags(arm: Arm): Int = ctx(arm).damageFlags

    /** Seams for tests: the cache's generation, whether it is allocated, the keep latch. */
    @Synchronized
    fun cacheGen(arm: Arm): Long = ctx(arm).cacheGen
    @Synchronized
    fun cacheAllocated(arm: Arm): Boolean = ctx(arm).textureCache != null


    /** The self-test's last scratch CRC-32 and step count on [arm] (`FIRMWARE.md` §3). */
    @Synchronized
    fun selfTestCrc(arm: Arm): Long = ctx(arm).stCrc
    @Synchronized
    fun selfTestSteps(arm: Arm): Long = ctx(arm).stSeq

    /** `FIRMWARE.md` §4: the last image-lane refusal on [arm] as fields 23–25 would report it
     *  (mode byte, reason, copy sequence; zeros when none) plus the status register. */
    @Synchronized
    fun refusalRecord(arm: Arm): List<Int> = ctx(arm).let { c ->
        if (c.refSeen) listOf(c.refMode, c.refReason, c.refSeq.toInt(), c.damageStatus) else listOf(0, 0, 0, c.damageStatus)
    }
    @Synchronized
    fun damageStatus(arm: Arm): Int = ctx(arm).damageStatus
    /** The last present's path on [arm]: 0 the full refresh, 1 the partial rows of a mode-24 hint. */
    @Synchronized
    fun lastPath(arm: Arm): Int = ctx(arm).lastPath
    /** The texture cache's size on [arm] when allocated, else 0. */
    @Synchronized
    fun cacheSize(arm: Arm): Int = ctx(arm).textureCache?.size ?: 0
    /** Bytes the live save-under slots hold on [arm]. */
    @Synchronized
    fun saveSlotBytes(arm: Arm): Int = ctx(arm).slotBytes

    // ------------------------------------------------------------------ logger (sid 0x0F)
    /** LoggerMsg: only BLE_LOGGER_SWITCH_SET is modeled — the RAM switch and
     *  its answer {cmd 1, magic, bleTransEn} on the arm it came in on. No log
     *  lines are generated; any other cmd is reported, never answered. */
    private fun logger(arm: Arm, payload: ByteArray) {
        val m = LoggerMsg.parse(payload)
        if (m == null) { diag.event("logger", "$arm unparseable sid-0x0F payload"); return }
        if (m.cmd != LoggerMsg.CMD_SWITCH_SET || m.transEn == null) {
            diag.event("logger", "$arm sid-0x0F cmd ${m.cmd} (unmodeled) — ignored")
            return
        }
        ctx(arm).loggerOn = m.transEn == 1
        diag.event("logger", "$arm log stream ${if (m.transEn == 1) "on" else "off"}")
        diag.notify(arm, AaFrame.frame(nextSeq(), LoggerMsg.SID, SettingsMsg.FLAG_RESPONSE,
            Pb.cat(Pb.v(1, LoggerMsg.CMD_SWITCH_SET), Pb.v(2, m.magic ?: 0), Pb.v(3, m.transEn)),
            AaFrame.TYPE_RESPONSE).single())
    }

    // ------------------------------------------------------------------ conformance vectors
    /** `FIRMWARE.md` §9: one completed image message into [arm]'s dispatch — what the
     *  deferred handler receives on each lens — for `ConformanceVectorTest`, which
     *  runs the same vector files the fork's host harness runs through the C.
     *  True where the firmware returns 0. */
    @Synchronized
    fun conformanceMessage(arm: Arm, message: ByteArray, now: Long): Boolean = dispatchTop(arm, message, now)

    /** The framebuffer lease op for [arm] through the modeled sid-0x09 control path. */
    @Synchronized
    fun conformanceLease(arm: Arm, acquire: Boolean, now: Long) =
        settings(arm, SettingsMsg.control(if (acquire) SettingsMsg.OP_FB_ACQUIRE else SettingsMsg.OP_FB_RELEASE, 1), now)

    /** A Damage control op (`FIRMWARE.md` §3/§4) for [arm] through the modeled sid-0x09 path. */
    @Synchronized
    fun conformanceControl(arm: Arm, op: Int, arg: Int, now: Long) = settings(arm, DamageMsg.control(op, arg), now)

    /** Whether [arm]'s TILES mask is taken (`FIRMWARE.md` §13.4) — for the tests of its clears. */
    @Synchronized
    fun tilesMaskTaken(arm: Arm): Boolean = ctx(arm).motion.mask.taken

    /** CRC-32 (zlib polynomial) over [arm]'s packed 640x480 shadow, rows in order. */
    @Synchronized
    fun shadowCrc32(arm: Arm): Long = java.util.zip.CRC32().also { it.update(ctx(arm).shadow) }.value

    /** CRC-32 over what [arm]'s lens SHOWS (`FIRMWARE.md` §9): a full refresh transfers the frame
     *  whole, a mode-24 hint only its rows, a release point puts stock content there. */
    @Synchronized
    fun panelCrc32(arm: Arm): Long = java.util.zip.CRC32().also { it.update(ctx(arm).panel) }.value

    @Synchronized
    fun overlayShown(arm: Arm): Boolean = ctx(arm).overlayShown

    @Synchronized
    fun loggerOn(arm: Arm): Boolean = ctx(arm).loggerOn

    /** Sticky diagnostic flags for [arm] — the mode-7 overlay's content. */
    @Synchronized
    fun flags(arm: Arm): Map<String, Boolean> {
        val c = ctx(arm)
        return mapOf("f_dup" to c.fDup, "f_skip" to c.fSkip, "f_reorder" to c.fReorder)
    }

    // ------------------------------------------------------------------ contract 2: modes 17–24
    /** `FIRMWARE.md` §4, written from the contract text. The order of the checks is the
     *  contract's (length → not in a batch → the lease → DRAW2 → the op's own), since the
     *  reason recorded is. A per-lens form takes the first x or rect on LEFT, the second on RIGHT. */
    private fun dispatchV2(arm: Arm, c: LensCtx, src: ByteArray, now: Long, present: Boolean, batch: BatchCtx?): Boolean {
        val mode = src[0].toInt() and 0x7F
        val pair = src[0].toInt() and CfwStereo != 0
        val left = fwSide(arm) == 2
        fun s16(i: Int) = rd16at(src, i).toShort().toInt()
        fun leaseAndFlag(): Boolean {
            if (!fbLeaseActive(arm, now)) { diag.event("decode", "$arm mode-$mode with no FB lease"); return refuse(c, src, REF_NO_LEASE) }
            if (c.damageFlags and DamageMsg.FLAG_DRAW2 == 0) { diag.event("decode", "$arm mode-$mode with DRAW2 not armed"); return refuse(c, src, REF_DRAW2) }
            return true
        }
        fun rectOk(i: Int): Rect? {
            val r = Rect(rd16at(src, i), rd16at(src, i + 2), rd16at(src, i + 4), rd16at(src, i + 6))
            return if (r.w == 0 || r.h == 0 || r.right > Geometry.PANEL_W || r.bottom > Geometry.PANEL_H) null else r
        }
        /** The rect this lens takes from a plain rect at [i] or a per-lens pair starting there: a pair
         *  is checked whole on both lenses — both rects inside the panel, not empty, one size — before
         *  either lens takes its own (`FIRMWARE.md` §4), so the lenses cannot decide differently. */
        fun rectAt(i: Int): Rect? {
            if (!pair) return rectOk(i)
            val l = rectOk(i) ?: return null
            val r = rectOk(i + 8) ?: return null
            if (l.w != r.w || l.h != r.h) return null
            return if (left) l else r
        }
        val clip = Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H).let { p -> batch?.clip?.let { p.intersect(it) } ?: p }
        when (mode) {
            19 -> return cacheWriteList(arm, c, src, src, 1, now)
            20 -> {
                if (src.size != (if (pair) 17 else 9)) return refuse(c, src, REF_LENGTH)
                if (present || batch == null) { diag.event("decode", "$arm mode-20 outside a batch"); return refuse(c, src, REF_NO_BATCH) }
                if (!leaseAndFlag()) return false
                val r = rectAt(1) ?: return refuse(c, src, REF_BOUNDS)
                batch.clip = r
                return true
            }
            24 -> {
                if (src.size != 5) return refuse(c, src, REF_LENGTH)
                if (present || batch == null) { diag.event("decode", "$arm mode-24 outside a batch"); return refuse(c, src, REF_NO_BATCH) }
                if (!leaseAndFlag()) return false
                val y0 = rd16at(src, 1); val y1 = rd16at(src, 3)
                if (y0 > y1 || y1 >= Geometry.PANEL_H) return refuse(c, src, REF_BOUNDS)
                batch.hint = y0..y1
                return true
            }
            17 -> {
                if (src.size != (if (pair) 10 else 8)) return refuse(c, src, REF_LENGTH)
                if (!leaseAndFlag()) return false
                val off = rd16at(src, 1) * 4
                val x = if (pair) s16(if (left) 3 else 5) else s16(3)
                val y = s16(if (pair) 7 else 5)
                val options = src[if (pair) 9 else 7].toInt() and 0xFF
                val img = image2At(c, off) ?: return refuse(c, src, REF_RECORD)
                renderClipped(c, img, x, y, options, clip)
                if (present) present(arm, now, batch)
                return true
            }
            18 -> {
                val head = if (pair) 11 else 9
                if (src.size < head) return refuse(c, src, REF_LENGTH)
                val strLen = src[head - 1].toInt() and 0xFF
                if (src.size != head + strLen) return refuse(c, src, REF_LENGTH)
                if (!leaseAndFlag()) return false
                val font = rd16at(src, 1) * 4
                var x = if (pair) s16(if (left) 3 else 5) else s16(3)
                val y = s16(if (pair) 7 else 5)
                val options = src[if (pair) 9 else 7].toInt() and 0xFF
                val size = cacheSizeOf(c)
                val cache = c.textureCache
                if (cache == null || font > size || size - font < Fw.FONT2_TABLE_BYTES) return refuse(c, src, REF_RECORD)
                val glyphs = ArrayList<Pair<Int, CachedImage?>>(strLen)
                for (i in 0 until strLen) {
                    val ch = src[head + i].toInt() and 0xFF
                    if (ch in 1..31) { glyphs += ch to null; continue }
                    if (ch < 32) return refuse(c, src, REF_CODE)
                    val g = image1At(c, rd16at(cache, font + (ch - 32) * 2) * 4) ?: return refuse(c, src, REF_RECORD)
                    glyphs += ch to g
                }
                for ((ch, g) in glyphs) {
                    if (g == null) { x += ch - 11; continue }
                    renderClipped(c, g, x, y, options, clip)
                    x += g.w
                }
                if (present) present(arm, now, batch)
                return true
            }
            21 -> {
                if (src.size != (if (pair) 18 else 10)) return refuse(c, src, REF_LENGTH)
                if (!leaseAndFlag()) return false
                val r = rectAt(1) ?: return refuse(c, src, REF_BOUNDS)
                val level = src[src.size - 1].toInt() and 0xFF
                if (level > 15) return refuse(c, src, REF_VALUE)
                r.intersect(clip)?.let { a -> for (y in a.y until a.bottom) for (x in a.x until a.right) setNibble(c.shadow, c.stride, x, y, level) }
                if (present) present(arm, now, batch)
                return true
            }
            22 -> {
                if (src.size != (if (pair) 25 else 17)) return refuse(c, src, REF_LENGTH)
                if (!leaseAndFlag()) return false
                val r = rectAt(1) ?: return refuse(c, src, REF_BOUNDS)
                val lb = src.size - 8
                val lut = IntArray(16) { i -> val b = src[lb + i / 2].toInt() and 0xFF; if (i and 1 == 0) b shr 4 else b and 0x0F }
                r.intersect(clip)?.let { a ->
                    for (y in a.y until a.bottom) for (x in a.x until a.right) setNibble(c.shadow, c.stride, x, y, lut[getNibble(c.shadow, c.stride, x, y)])
                }
                if (present) present(arm, now, batch)
                return true
            }
            23 -> {
                if (src.size < 3) return refuse(c, src, REF_LENGTH)
                val sub = src[1].toInt() and 0xFF
                val slot = src[2].toInt() and 0xFF
                if (src.size != (if (sub == 0) (if (pair) 19 else 11) else 3)) return refuse(c, src, REF_LENGTH)
                if (!leaseAndFlag()) return false
                if (sub > 2) return refuse(c, src, REF_VALUE)
                if (slot >= Fw.SAVE_SLOTS) return refuse(c, src, REF_SCRATCH)
                // the set is PICKED by the step's own mark, never swapped in — the fork does not
                // swap: a release from another task could free a swapped-out set as the
                // live one; the model follows it
                val slots = if (c.stActive) c.stSlots else c.slots
                when (sub) {
                    2 -> { slots[slot] = null; return true }
                    1 -> {
                        val s = slots[slot] ?: return refuse(c, src, REF_SCRATCH)
                        for (y in 0 until s.rect.h) for (x in 0 until s.rect.w)
                            setNibble(c.shadow, c.stride, s.rect.x + x, s.rect.y + y, s.levels[y * s.rect.w + x].toInt())
                        if (present) present(arm, now, batch)
                        return true
                    }
                    else -> {
                        val r = rectAt(3) ?: return refuse(c, src, REF_BOUNDS)
                        val held = slots.sumOf { it?.bytes ?: 0 } - (slots[slot]?.bytes ?: 0)   // the slot's own bytes are replaced
                        if (held + Fw.saveBytes(r) > Fw.SAVE_BUDGET) return refuse(c, src, REF_SCRATCH)
                        val levels = ByteArray(r.w * r.h)
                        for (y in 0 until r.h) for (x in 0 until r.w) levels[y * r.w + x] = getNibble(c.shadow, c.stride, r.x + x, r.y + y).toByte()
                        slots[slot] = SaveSlot(r, levels)
                        return true
                    }
                }
            }
            else -> return refuse(c, src, REF_MODE)
        }
    }

    /** `FIRMWARE.md` §4, mode 19, on the entry list in [list] from [start] (the message itself from byte 1, or mode 25's
     *  inflated list from byte 0 — §5.9: "mode 19's own checks and semantics", one function): every entry's shape (1),
     *  the lease (3), DRAW2 (9), every entry inside the session's cache (5); a list with no data is then accepted with
     *  nothing written and no bump. Refusals are recorded against [msg], the message the lane received. */
    private fun cacheWriteList(arm: Arm, c: LensCtx, msg: ByteArray, list: ByteArray, start: Int, now: Long): Boolean {
        var pos = start
        while (pos < list.size) {
            if (list.size - pos < 4) return refuse(c, msg, REF_LENGTH)
            val len = rd16at(list, pos + 2)
            pos += 4
            if (len > list.size - pos) return refuse(c, msg, REF_LENGTH)
            pos += len
        }
        if (!fbLeaseActive(arm, now)) { diag.event("decode", "$arm mode-${msg[0].toInt() and 0x7F} with no FB lease"); return refuse(c, msg, REF_NO_LEASE) }
        if (c.damageFlags and DamageMsg.FLAG_DRAW2 == 0) { diag.event("decode", "$arm mode-${msg[0].toInt() and 0x7F} with DRAW2 not armed"); return refuse(c, msg, REF_DRAW2) }
        val size = cacheSizeOf(c)
        var hasData = false
        pos = start
        while (pos < list.size) {
            val off = rd16at(list, pos) * 4
            val len = rd16at(list, pos + 2)
            pos += 4
            if (off > size || len > size - off) return refuse(c, msg, REF_RECORD)
            if (len > 0) hasData = true
            pos += len
        }
        if (!hasData) return true
        val cache = c.textureCache ?: allocateCache(arm, c)
        // §5.6: an instance whose read ranges it meets closes first, under the engine word (14 without it)
        if (!closeMeetingWrite(c, list, start, 4, now)) return refuse(c, msg, REF_BUSY)
        pos = start
        while (pos < list.size) {
            val off = rd16at(list, pos) * 4
            val len = rd16at(list, pos + 2)
            pos += 4
            list.copyInto(cache, off, pos, pos + len)
            pos += len
        }
        c.cacheGen++
        return true
    }

    /** A v2 image record at byte offset [off]: [w u16][h u16][RLE of w*h], bounded by the
     *  session's cache size; null when it is not a record. */
    private fun image2At(c: LensCtx, off: Int): CachedImage? {
        val cache = c.textureCache ?: return null
        val size = cacheSizeOf(c)
        if (off > size || size - off < 4) return null
        val w = rd16at(cache, off); val h = rd16at(cache, off + 2)
        if (w == 0 || h == 0 || w > Fw.MAX_IMAGE2_W || h > Fw.MAX_IMAGE2_H) return null
        val levels = try { decodeCachedRle(cache, off + 4, size - off - 4, w * h) } catch (e: IllegalStateException) { return null }
        return CachedImage(w, h, levels)
    }

    /** A v1 record ([w u8][h u8][RLE]) bounded by the session's cache size: a mode-18 glyph. */
    private fun image1At(c: LensCtx, off: Int): CachedImage? {
        val cache = c.textureCache ?: return null
        val size = cacheSizeOf(c)
        if (off > size || size - off < 2) return null
        val w = cache[off].toInt() and 0xFF; val h = cache[off + 1].toInt() and 0xFF
        if (w == 0 || h == 0) return null
        val levels = try { decodeCachedRle(cache, off + 2, size - off - 2, w * h) } catch (e: IllegalStateException) { return null }
        return CachedImage(w, h, levels)
    }

    /** cfw_texture_render with a clip: the same LUT and transparency rule, every pixel tested
     *  against [clip] (the panel cut by the batch's clip) instead of the panel alone. */
    private fun renderClipped(c: LensCtx, img: CachedImage, x0: Int, y0: Int, options: Int, clip: Rect) {
        val lut = makeLut(options)
        val transparent = options and Fw.OPT_TRANSPARENT != 0
        for (p in img.levels.indices) {
            val color = img.levels[p].toInt() and 0x0F
            if (transparent && color == 0) continue
            val x = x0 + p % img.w
            val y = y0 + p / img.w
            if (x < clip.x || y < clip.y || x >= clip.right || y >= clip.bottom) continue
            setNibble(c.shadow, c.stride, x, y, lut[color])
        }
    }

    companion object {
        private const val CfwStereo = 0x80
        /** The two panel operations records of stock 2.2.6.10 (`CLAIMS.md`). */
        const val PANEL_JBD4010 = 0x0070B024L
        /** The modes that take the display gate, so a top-level one of them could have changed the
         *  shadow (`FIRMWARE.md` §4, mode 24's panel rule). */
        private val GATED_MODES = setOf(3, 6, 8, 9, 11, 13, 14, 15, 17, 18, 21, 22, 23)
        const val PANEL_A6NG = 0x0070AFE4L
        // `FIRMWARE.md` §4: the reasons of an image-lane refusal (telemetry field 24)
        const val REF_LENGTH = 1
        const val REF_BOUNDS = 2
        const val REF_NO_LEASE = 3
        const val REF_NO_SHADOW = 4
        const val REF_RECORD = 5
        const val REF_CODE = 6
        const val REF_SCRATCH = 7
        const val REF_MODE = 8
        const val REF_DRAW2 = 9
        const val REF_NO_BATCH = 10
        const val REF_NO_MEMORY = 11
        const val REF_VALUE = 12
        const val REF_STREAM = 13
        /** `FIRMWARE.md` §4 / build C1's ruling: the display gate or the engine's busy word could not be had. */
        const val REF_BUSY = 14
        /** `FIRMWARE.md` §5.8: 15 the op's own flag not armed (ENGINE for 26, ZWRITE for 25) · 16 no such instance. */
        const val REF_UNARMED = 15
        const val REF_NO_INSTANCE = 16
        /** §5.8: notify field 114, DamageMotion. */
        const val MOTION_FIELD = 114
        /** §6.5 (build C2): notify field 115, DamageApplied. */
        const val APPLIED_FIELD = 115
        /** §6.8 (build C2): 17 a tap fire whose close set holds a local instance · 18 a fire on a lost cursor. */
        const val REF_LOCAL = 17
        const val REF_LOST = 18
        /** The lease's expiry in OS ticks (`FIRMWARE.md` §3: 90,000 ticks, 87.9 s), the span on the vectors' clock. */
        const val LEASE_TICKS = 90_000L
    }
}
