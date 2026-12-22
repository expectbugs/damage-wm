package wm.damage.core.wire

/**
 * The Damage extension of the sid-0x09 settings channel — `FIRMWARE.md` §0, §3 and §4
 * (Phase 1 and 2). Written from the contract text only (clean room); the firmware
 * side is the fork's own implementation of the same text.
 *
 *  - field 110 `DamageCaps` on every settings READ response: `{1: "DMG", 2: contract,
 *    3: features}`; absent on an upstream g2flash build. Contract 1 is the Phase 1 build,
 *    contract 2 the Phase 2 build (a FLAGS_SET with no lease is
 *    refused; features bit 5 = the v2 drawing ops, bit 6 = the link edits)
 *  - field 112 `DamageControl` in a request: `['D','M',1,op,argLo,argHi]`; ops
 *    1 TELEMETRY (arg = request id), 2 FLAGS_SET (arg = the complete set), 3 FLAGS_CLEAR,
 *    4 CACHE_INFO (arg = request id; the reply adds the cache's CRC), 5 CACHE_SIZE (arg =
 *    KiB, the session's texture-cache size before its first write; contract 2)
 *  - field 111 `DamageTelemetry` in the reply to every op: uint32 fields 1 request id ·
 *    2 uptime ms · 3 flags · 4 the status register (what the last recording op left — FLAGS_SET,
 *    FLAGS_CLEAR, a malformed or unknown request; TELEMETRY and CACHE_INFO record nothing) ·
 *    5 worker µs · 6 copy µs · 7/8/9 free KiB in arenas 13/20/27 · 10 panel record · 11 sticky
 *    diagnostics · 12 lease ms left · 13 boot count (not sent by the Phase 1 build) · 14 lens ·
 *    15 the last Damage frame's panel-transfer µs · 16 direct presents · 17 cache generation ·
 *    18 cache size (when allocated) · 19 cache CRC-32 (CACHE_INFO, when allocated) · 20 self-test
 *    steps · 21/22 the last step's refusal and scratch CRC-32 (after a step) · 23/24/25 the last
 *    image-lane refusal's mode byte, reason and copy sequence (contract 2, once one was recorded) ·
 *    26 the last Damage transfer's path (0 the full refresh, 1 the partial rows of mode 24); a
 *    field is absent when the firmware does not know it
 *  - field 113 `DamagePresented`, a device-sent notify after each panel transfer of a Damage
 *    frame while flag bit 0 is armed: `{1 sequence, 2 worker µs, 3 copy µs, 4 transfer µs, 5 lens,
 *    6 path}`
 *  - build C1 (`FIRMWARE.md` §5.8, §5.9): features bit 7 the engine and bit 8 the riders; flags bit 3
 *    ENGINE and bit 5 ZWRITE; telemetry 27–34; op 5 up to 256 KiB on a bit-8 build; field 114
 *    `DamageMotion`, a device-sent notify each time an instance stops drawing or a mode-26 message is
 *    refused ([parseMotion])
 *  - build C2 (`FIRMWARE.md` §6.5, §6.8): features bit 10 local input; flags bit 4 BIND; telemetry 35–39; reasons 17
 *    and 18; 114's outcome 3; field 115 `DamageApplied`, a device-sent report per matched gesture ([parseApplied])
 *
 * Requests are fire-and-forget like the lease (MagicRandom 0) and go to both arms. **Only the
 * RIGHT lens answers**: the stock senders refuse on the left lens (`CLAIMS.md`), so a
 * left lens's flags, cache and self-test state follow the same writes but cannot be read back.
 */
object DamageMsg {
    const val CAPS_FIELD = 110
    const val TELEMETRY_FIELD = 111
    const val CONTROL_FIELD = 112
    const val PRESENTED_FIELD = 113

    /** The Phase 1 build's contract. */
    const val CONTRACT_V1 = 1
    /** The Phase 2 build's contract (`FIRMWARE.md` §4): FLAGS_SET needs the lease. */
    const val CONTRACT = 2
    const val FEATURE_TELEMETRY = 1 shl 0
    const val FEATURE_FLAGS = 1 shl 1
    const val FEATURE_PRESENTED = 1 shl 2
    const val FEATURE_CACHE_KEEP = 1 shl 3
    const val FEATURE_SELF_TEST = 1 shl 4
    /** Bit 5: modes 17–24, op 5, telemetry fields 23–26 (`FIRMWARE.md` §4). */
    const val FEATURE_DRAW2 = 1 shl 5
    /** Bit 6: the link edits are in the image — LE 2M offered, 7.5 ms fast profile, no slow set. */
    const val FEATURE_LINK = 1 shl 6
    /** Bit 7 (build C1, `FIRMWARE.md` §5.1): the motion engine — image mode 26, flag bit 3, notify field 114,
     *  telemetry 30–34. */
    const val FEATURE_ENGINE = 1 shl 7
    /** Bit 8 (build C1, §5.9): the riders — op 5 up to 256 KiB, telemetry 27–29, mode 25 with flag bit 5. */
    const val FEATURE_RIDERS = 1 shl 8
    /** Bit 10 (build C2, `FIRMWARE.md` §6.8): local input — the hook, mode 27, mode 26's subs 3–5, notify 115 and 114's
     *  outcome 3, mode 28 and DRAW's h0/h1/anchor, telemetry 35–39, reasons 17 and 18, flag bit 4. The phone sends none
     *  of them without it. (Bit 9, the link item, is not in C2.) */
    const val FEATURE_BIND = 1 shl 10
    /** Bit 11 (build C3, `FIRMWARE.md` §7.9): effects — version-2 records, OWN and LAND, PIECES, SHRINK, GLYPHS, `new`,
     *  the two-axis DRAW and the source window, the step budget, the fast DRAW path, PLAY-AFTER (mode 26 sub 8),
     *  LIST-RING (mode 27 sub 4), kind 3, refusal 19, the 115's field 18, telemetry 40, flag bit 6. Features 0xdff. The
     *  phone sends none of it below ladder stage 5. */
    const val FEATURE_EFFECTS = 1 shl 11
    /** Bit 12 (build C4, `FIRMWARE.md` §8.7): ROWS — GLYPHS kind 2, the text rows of §8.4 (kind 2 is refused 5 without
     *  it). The phone stages lists as text rows from ladder stage 6 on (§8.9). */
    const val FEATURE_ROWS = 1 shl 12
    /** Bit 13 (build C4, `FIRMWARE.md` §8.6, §8.7): PULSE — mode 26 sub 9, flag bit 7, telemetry 42 and 43. The phone
     *  sends none of it below ladder stage 7. */
    const val FEATURE_PULSE = 1 shl 13
    /** `FIRMWARE.md` §12.10: bit 14 FLOW (verb 7, the line profile, the vacate 0x10/0x11, the waiting track); bit 15 the
     *  squeeze (SHRINK's carry, row profile and quiver; needs 14); bit 16 BURN (verb 8; needs 14). The phone offers an effect only with its bits (§12.11). */
    const val FEATURE_FLOW = 1 shl 14
    const val FEATURE_SQUEEZE = 1 shl 15
    const val FEATURE_BURN = 1 shl 16
    /** `FIRMWARE.md` §12.10: bit 17 the fall (PIECES model 3 on both layers with its cuts, edges and stagger; needs 14). */
    const val FEATURE_FALL = 1 shl 17
    /** `FIRMWARE.md` §13.10: bit 18 TILES (verb 9: the grid, the mask, the schedule, the tile pass, the specks; on EFFECTS
     *  alone). The phone sends it only with the bit. */
    const val FEATURE_TILES = 1 shl 18
    /** `FIRMWARE.md` §13.10: bit 19 LINES (verb 10: the line, MESH, BOLT; on EFFECTS alone), and with bit 18 TILES' streak,
     *  overlay and bolt column. The phone sends them only with the bit. */
    const val FEATURE_LINES = 1 shl 19
    /** `FIRMWARE.md` §8.7: bit 26 BEATS (mode 26 sub 10, §8.6: a Pulse schedule with a time and a depth for each beat;
     *  needs 13). No flag bit of its own: flag bit 7, as PULSE. The phone sends it only with the bit. */
    const val FEATURE_BEATS = 1 shl 26
    /** `FIRMWARE.md` §14.9: bit 20, the backdrop decay (0x22, §14.2) — the Trails row's backdrop; the phone sends it only
     *  with the bit. */
    const val FEATURE_DECAY = 1 shl 20
    /** `FIRMWARE.md` §8.7: bit 25, ROWS' `scale` (§8.5: one row drawn squeezed in height, opt bit 0), with bit 12. The phone
     *  sends the option only with the bit. */
    const val FEATURE_ROWS_SCALE = 1 shl 25
    const val PHASE1_FEATURES = FEATURE_TELEMETRY or FEATURE_FLAGS or FEATURE_PRESENTED or FEATURE_CACHE_KEEP or FEATURE_SELF_TEST
    const val PHASE2_FEATURES = PHASE1_FEATURES or FEATURE_DRAW2 or FEATURE_LINK

    /** Notify field 114 DamageMotion (§5.8), RIGHT only. */
    const val MOTION_FIELD = 114
    /** Notify field 115 DamageApplied (build C2, §6.5), RIGHT only: one report per matched gesture. */
    const val APPLIED_FIELD = 115

    const val OP_TELEMETRY = 1
    const val OP_FLAGS_SET = 2
    const val OP_FLAGS_CLEAR = 3
    const val OP_CACHE_INFO = 4
    /** Contract 2: the session's texture-cache size in KiB, before its first write. */
    const val OP_CACHE_SIZE = 5
    /** The largest CACHE_SIZE a Phase 2 build takes (budget A, `FIRMWARE.md` §4). */
    const val CACHE_BUDGET_KIB = 160
    /** The smallest CACHE_SIZE a build takes: the v1 window modes 12/13/14 address is the first 64 KiB
     *  of whatever the cache is, so a smaller cache would put their bounds past its end. */
    const val CACHE_MIN_KIB = 64
    /** The largest CACHE_SIZE a bit-8 build takes (§5.9); the v1 window stays the first 64 KiB. */
    const val CACHE_BUDGET_RIDERS_KIB = 256
    /** The largest CACHE_SIZE a build with [caps] takes: 256 KiB on a bit-8 build, else [CACHE_BUDGET_KIB]. */
    fun cacheBudgetKib(caps: Caps?): Int = if (caps?.has(FEATURE_RIDERS) == true) CACHE_BUDGET_RIDERS_KIB else CACHE_BUDGET_KIB

    /** Bit 0: a field-113 notify after each panel transfer of a Damage frame (F1.3). */
    const val FLAG_PRESENTED = 1 shl 0
    /** Bit 1: the texture cache survives the next lease lapse and the fresh acquire after it (F1.5). */
    const val FLAG_CACHE_KEEP = 1 shl 1
    /** Bit 2: the v2 drawing ops answer (contract 2; `FIRMWARE.md` §4). */
    const val FLAG_DRAW2 = 1 shl 2
    /** Bit 3 (build C1, §5.8): mode 26 answers — needs DRAW2 armed too; cleared at every release point. */
    const val FLAG_ENGINE = 1 shl 3
    /** Bit 4 (build C2, §6.8): BIND — the hook fires on bound gestures and mode 27 answers; needs ENGINE and DRAW2 (each
     *  checked at a fire and a mode 27, not at the FLAGS_SET); cleared at every release point; refused without the lease. */
    const val FLAG_BIND = 1 shl 4
    /** Bit 5 (build C1, §5.9): mode 25, the deflated cache write, answers. */
    const val FLAG_ZWRITE = 1 shl 5
    /** Bit 6 (build C3, §7.9): EFFECTS — version-2 programs, PLAY-AFTER, LIST-RING and kind 3 answer; read once per
     *  message or fire; cleared at every release point; refused without the lease; a disarm closes nothing. */
    const val FLAG_EFFECTS = 1 shl 6
    /** Bit 7 (§8.6, §8.7): PULSE — mode 26 sub 9 answers, and sub 10 (BEATS) on a build with DamageCaps bit 26; cleared at
     *  every release point, refused without the lease; a disarm ends nothing (the phone sends count 0 first). */
    const val FLAG_PULSE = 1 shl 7
    /** Bit 15: no behaviour — it proves arming, the echo and the clear-on-lapse. */
    const val FLAG_PROBE = 1 shl 15
    /** Every flag bit `FIRMWARE.md` defines (§3 bits 0, 1, 15; §4 bit 2; §5.8–§5.9 bits 3,
     *  5; §6.8 bit 4; §7.9 bit 6; §8.7 bit 7) — a hand `flags=` probe naming any other is refused at the phone. */
    const val FLAGS_DEFINED = FLAG_PRESENTED or FLAG_CACHE_KEEP or FLAG_DRAW2 or FLAG_ENGINE or FLAG_BIND or FLAG_ZWRITE or
        FLAG_EFFECTS or FLAG_PULSE or FLAG_PROBE
    /** What the Phase 1 build implements; any other bit is refused with status 2. */
    const val FLAGS_IMPLEMENTED_V1 = FLAG_PRESENTED or FLAG_CACHE_KEEP or FLAG_PROBE
    /** What the Phase 2 build implements. */
    const val FLAGS_IMPLEMENTED = FLAGS_IMPLEMENTED_V1 or FLAG_DRAW2

    const val STATUS_OK = 0
    const val STATUS_MALFORMED = 1
    const val STATUS_UNSUPPORTED = 2
    /** Contract 2: a FLAGS_SET or CACHE_SIZE with no lease held. */
    const val STATUS_NO_LEASE = 3
    /** CACHE_SIZE while the cache is allocated: the size stands. */
    const val STATUS_ALLOCATED = 4
    /** CACHE_SIZE below [CACHE_MIN_KIB] (zero included) or over [CACHE_BUDGET_KIB]. */
    const val STATUS_BUDGET = 5

    /** The reasons of an image-lane refusal (field 24), by number. */
    val REASONS = mapOf(1 to "length", 2 to "bounds", 3 to "no-lease", 4 to "no-shadow", 5 to "record", 6 to "code",
        7 to "scratch", 8 to "mode", 9 to "draw2-unarmed", 10 to "no-batch", 11 to "no-memory", 12 to "value", 13 to "stream",
        // `FIRMWARE.md` §4: the display gate came free with the previous frame still pending, so the
        // message was dropped whole — the one reason that means belief and glass have parted. Build C1:
        // also a cache write, PLAY, RETARGET or live mode 6 that could not claim the
        // engine's busy word (§5.11 row 3), refused whole the same way
        14 to "display-or-engine-busy",
        // §5.8 (build C1): the op's own flag not armed (ENGINE for 26, ZWRITE for 25); no such instance
        15 to "unarmed", 16 to "no-instance",
        // §6.8 (build C2): a tap fire whose close set holds a local instance (nothing closed); a fire on a lost cursor
        17 to "tap-over-local", 18 to "cursor-lost",
        // §7.9 (build C3): a fire whose close set holds an owning instance (nothing closed)
        19 to "fire-over-owner")

    /** Field 11, sticky diagnostic bit 5 (build C1): a telemetry reply that could not be sent. The
     *  journal names it after the hex; every other bit is journaled as the hex alone. */
    const val DIAG_REPLY_DROPPED = 1 shl 5

    fun control(op: Int, arg: Int): ByteArray {
        // the body carries the arg in two bytes: anything wider would be TRUNCATED on the wire,
        // which this project does not do quietly
        if (op !in 0..0xFF) throw IllegalArgumentException("DamageControl op $op is not a byte")
        if (arg !in 0..0xFFFF) throw IllegalArgumentException("DamageControl arg $arg does not fit the two-byte field")
        return controlBody(op, arg)
    }

    private fun controlBody(op: Int, arg: Int): ByteArray = Pb.cat(
        Pb.v(1, 1),                 // commandId: a write
        Pb.v(2, 0),                 // MagicRandom 0 — fire-and-forget, as the lease
        Pb.l(CONTROL_FIELD, byteArrayOf('D'.code.toByte(), 'M'.code.toByte(), 1,
            op.toByte(), (arg and 0xFF).toByte(), ((arg shr 8) and 0xFF).toByte())),
    )

    data class Caps(val contract: Int, val features: Int) {
        fun has(feature: Int) = features and feature != 0
    }

    /** Field 110 of a settings READ response; null when absent or not a DamageCaps. */
    fun parseCaps(payload: ByteArray): Caps? = try {
        Pb.bytesField(payload, CAPS_FIELD)?.let { body ->
            if (Pb.bytesField(body, 1)?.toString(Charsets.US_ASCII) != "DMG") null
            else Caps((Pb.varintField(body, 2) ?: 0L).toInt(), (Pb.varintField(body, 3) ?: 0L).toInt())
        }
    } catch (e: IllegalArgumentException) {
        null
    }

    /** One telemetry record: field number → value, absent fields left out. */
    data class Telemetry(val fields: Map<Int, Long>) {
        val requestId get() = fields[1]
        /** Field 2 as the firmware sends it: the OS tick, **1.024 per wall-clock ms** (`FIRMWARE.md`
         *  §3, measured). Everything that compares it with the phone's clock wants
         *  [uptimeMs]. */
        val uptimeTicks get() = fields[2]
        /** Field 2 in wall-clock milliseconds — integer, the contract's rule 1 (read as
         *  milliseconds it runs 2.4 % fast, which would eat the reset rule's
         *  prediction backstop once two reads are more than ~7 minutes apart). */
        val uptimeMs get() = fields[2]?.let { it * 1000 / 1024 }
        val flags get() = fields[3]
        val lastStatus get() = fields[4]
        /** Field 12 as the firmware sends it: OS ticks left on the lease, 1.024 per ms
         *  (`deadline - tick`, both ticks — `FIRMWARE.md` §3). */
        val leaseTicksLeft get() = fields[12]
        val lens get() = fields[14]
        val transferUs get() = fields[15]
        val presents get() = fields[16]
        val cacheGen get() = fields[17]
        val cacheSize get() = fields[18]
        val cacheCrc get() = fields[19]
        val selfTestSteps get() = fields[20]
        val selfTestRefused get() = fields[21]
        val selfTestCrc get() = fields[22]
        /** Contract 2: the last image-lane refusal, or null when none has been recorded. */
        val refusal: Refusal? get() = fields[23]?.let { m -> Refusal(m.toInt(), (fields[24] ?: 0L).toInt(), fields[25] ?: 0L) }
        val lastPath get() = fields[26]
        /** Build C1, field 31: the last notify-114 sequence taken (since boot); null on a build without the engine. */
        val motionSeq get() = fields[31]
        /** Build C2 (§6.8), field 35: matched events since boot (every S taken, whatever its outcome). */
        val matchedEvents get() = fields[35]
        /** Field 36: the lens's last S (0 after a release point). */
        val lastS get() = fields[36]
        /** Field 37: the last fire that drew, µs from the hook's entry to its first drawn step; absent until one this boot. */
        val fireUs get() = fields[37]
        /** Field 38: reports whose send returned non-zero since boot. */
        val reportSendFails get() = fields[38]
        /** Field 39: the event ids with a live entry on RIGHT, bit n for id n (bit 0 the tap entry of either form, 4 and 5
         *  the scroll entries); 0 while `bind_live` is clear. */
        val boundIds get() = fields[39]
        /** Field 40 (build C3, §7.9): bits 0–3 the slots that own, bits 4–7 the slots in state drawing opened by a
         *  PLAY-AFTER with d = 0; always sent on a bit-11 build. */
        val effectSlots get() = fields[40]
        /** Field 41 (build C3, §7.9): the bytes of the display task's own 2,048-B stack never written, as that task last
         *  read them (only while EFFECTS is armed; kept at its last value after a disarm or a release, as 34 and 37). A
         *  reading under [STACK_FREE_FINDING] is a finding (§7.9, §7.12). */
        val stackFree get() = fields[41]

        /** The journal's one-line form: named, in field order. */
        fun describe(): String = fields.toSortedMap().entries.joinToString(" ") { (k, v) ->
            val name = NAMES[k] ?: "f$k"
            when (k) {
                3, 30, 39, 40 -> "$name=0x${v.toString(16)}"
                11 -> "$name=0x${v.toString(16)}" + (if (v and DIAG_REPLY_DROPPED.toLong() != 0L) "(reply-dropped)" else "")
                10 -> "$name=0x${v.toString(16)}${PANELS[v]?.let { "($it)" } ?: ""}"
                19, 22 -> "$name=%08x".format(v)
                else -> "$name=$v"
            }
        }
    }

    private val NAMES = mapOf(1 to "id", 2 to "uptimeTicks", 3 to "flags", 4 to "lastStatus", 5 to "workerUs",
        6 to "copyUs", 7 to "free13KiB", 8 to "free20KiB", 9 to "free27KiB", 10 to "panel", 11 to "diag",
        12 to "leaseTicks", 13 to "boots", 14 to "lens", 15 to "transferUs", 16 to "presents", 17 to "cacheGen",
        18 to "cacheSize", 19 to "cacheCrc", 20 to "stSteps", 21 to "stRefused", 22 to "stCrc",
        23 to "refMode", 24 to "refReason", 25 to "refSeq", 26 to "path",
        // build C1 (§5.8, §5.9): the largest free block per arena, the engine's slots, the last notify sequence,
        // engine frames and folds since boot, the last present's step-drawing µs
        27 to "max13KiB", 28 to "max20KiB", 29 to "max27KiB", 30 to "motion", 31 to "motionSeq",
        32 to "engineFrames", 33 to "folds", 34 to "stepUs",
        // build C2 (§6.8): matched events, the last S, the last drawing fire's µs, failed report sends, the bound ids
        35 to "matched", 36 to "lastS", 37 to "fireUs", 38 to "reportFails", 39 to "boundIds", 40 to "effectSlots",
        // build C3 (§7.9): the display task's never-written stack bytes
        41 to "stackFree",
        // build C4 (§8.7): the pulse's last posted level and its posts since boot
        42 to "pulseLevel", 43 to "pulsePosts")

    /** §7.9 (build C3): telemetry 41 under this many bytes is a finding — the display task's worst path on the final
     *  candidate is 1,916 of its 2,048 B (`tools/verify.py` step 7, the path through the copy hook's in-frame stock copy,
     *  §7.12), so 132 B is what that figure leaves. */
    const val STACK_FREE_FINDING = 132L

    /** One image-lane refusal as telemetry fields 23–25 report it. */
    data class Refusal(val mode: Int, val reason: Int, val seq: Long) {
        fun describe(): String = "mode ${mode and 0x7F}${if (mode and 0x80 != 0) "|80" else ""} ${REASONS[reason] ?: "reason $reason"} at present $seq"
    }

    /** The two panel operations records of stock 2.2.6.10 (`CLAIMS.md`). */
    private val PANELS = mapOf(0x0070AFE4L to "A6N-G", 0x0070B024L to "JBD4010")

    /** Field 111 of a device-sent settings message; null when absent. */
    fun parseTelemetry(payload: ByteArray): Telemetry? = try {
        Pb.bytesField(payload, TELEMETRY_FIELD)?.let { body ->
            Telemetry(Pb.fields(body).filter { it.wireType == 0 && it.varint != null }.associate { it.field to it.varint!! })
        }
    } catch (e: IllegalArgumentException) {
        null
    }

    /** One presented notify (F1.3): the panel transfer that followed a Damage frame's copy.
     *  [workerUs] may lag a frame (the display task can run before the worker stores its time). */
    data class Presented(val seq: Long, val workerUs: Long, val copyUs: Long, val transferUs: Long, val lens: Long,
        /** Contract 2, field 6: 0 the full refresh, 1 the partial rows of a mode-24 hint. */
        val path: Long = 0)

    /** Field 113 of a device-sent settings message; null when absent. */
    fun parsePresented(payload: ByteArray): Presented? = try {
        Pb.bytesField(payload, PRESENTED_FIELD)?.let { body ->
            val f = Pb.fields(body).filter { it.wireType == 0 && it.varint != null }.associate { it.field to it.varint!! }
            Presented(f[1] ?: 0L, f[2] ?: 0L, f[3] ?: 0L, f[4] ?: 0L, f[5] ?: 0L, f[6] ?: 0L)
        }
    } catch (e: IllegalArgumentException) {
        null
    }

    const val OUTCOME_DREW = 0
    const val OUTCOME_CLOSED = 1
    const val OUTCOME_REFUSED = 2
    /** Build C2 (§6.5): one 114 body at a COMMIT, tag = S, END ordinal 0, field 8 the END CRC. */
    const val OUTCOME_COMMITTED = 3

    /** One notify-114 body (§5.8): `1 sequence · 2 slot · 3 tag · 4 outcome (0 drew its last
     *  step · 1 closed before it · 2 refused) · 5 END ordinal · 6 steps drawn · 7 steps folded · 8 the END CRC · 9 the
     *  largest step-drawing µs · 10 the reason · 11 uptime`. Outcomes 0 and 1 carry 1–11; a refusal carries 1, 2 and 3
     *  when its message held them, 4, 10 and 11 — an absent field is null, never 0. */
    data class Motion(val fields: Map<Int, Long>) {
        val seq get() = fields[1]
        val slot get() = fields[2]?.toInt()
        val tag get() = fields[3]?.toInt()
        val outcome get() = fields[4]?.toInt()
        val ordinal get() = fields[5]?.toInt()
        val drawn get() = fields[6]
        val folded get() = fields[7]
        val endCrc get() = fields[8]
        val stepUs get() = fields[9]
        val reason get() = fields[10]?.toInt()
        val uptimeTicks get() = fields[11]

        /** The `motion` note's form: slot, tag, outcome, ordinal, drawn, folded, µs, reason, in that order.
         *  And `uptime N`, the body's field 11 as RIGHT wrote it — its uptime in OS ticks (1.024 per
         *  ms, the clock its steps are paced on; `FIRMWARE.md` §5.8's "11 uptime"; "-" when absent). For a last step the
         *  copy hook builds the body at that step and the refresh hook sends it later (§5.8); the contract does not say
         *  at which of the two field 11 is read, so the note claims only "the body's field 11". Against the uptime in
         *  the telemetry and 115 notes it places RIGHT's half on RIGHT's own clock and splits its start from the body's
         *  way back. Before the END CRC, which stays last (a notice test reads the note's end). Journal text only. */
        fun describe(): String {
            val what = when (outcome) {
                OUTCOME_DREW -> "drew its last step"
                OUTCOME_CLOSED -> "closed while drawing"
                OUTCOME_REFUSED -> "refused (${reason?.let { REASONS[it] ?: "reason $it" } ?: "no reason"})"
                OUTCOME_COMMITTED -> "committed"
                else -> "outcome $outcome"
            }
            val up = " uptime ${uptimeTicks ?: "-"}"
            return "seq ${seq ?: "-"} slot ${slot ?: "-"} tag ${tag?.let { "0x%04x".format(it) } ?: "-"} $what" +
                (if (outcome == OUTCOME_REFUSED) up else " ordinal $ordinal drawn $drawn folded $folded stepUs $stepUs" + up +
                    " endCrc ${endCrc?.let { "%08x".format(it) }}")
        }
    }

    /** Field 114 of a device-sent settings message; null when absent. */
    fun parseMotion(payload: ByteArray): Motion? = try {
        Pb.bytesField(payload, MOTION_FIELD)?.let { body ->
            Motion(Pb.fields(body).filter { it.wireType == 0 && it.varint != null }.associate { it.field to it.varint!! })
        }
    } catch (e: IllegalArgumentException) {
        null
    }

    /** 115's outcome (field 5): the program drew (a report-only tap entry's fire that is not refused says 0 too). */
    const val APPLIED_DREW = 0
    /** 115's outcome: the staged edge — nothing drawn, the cursor kept. */
    const val APPLIED_EDGE = 1
    /** 115's outcome: refused, the reason in field 6 (3, 5, 11, 12, 14, 15, 17, 18). */
    const val APPLIED_REFUSED = 2
    /** 115's field 8 for a lost cursor (§6.3 LIST). */
    const val CURSOR_LOST = 0xFFFF

    /** One notify-115 body (build C2, `FIRMWARE.md` §6.5), uint32 varints: `1 S · 2 devType · 3 eventId · 4 the entry ·
     *  5 outcome · 6 reason · 7 the list · 8 the cursor after the fire · 9 the slot · 10–13 P0..P3 (their 16 bits) ·
     *  14 prog · 15 uptime ticks · 16 the fire's µs in the hook · 17 the list's mark`. Refused 3 or 14 carry 1, 2, 3, 5,
     *  6 and 15 only; every other report 1–9 and 15–17, and 10–14 for outcome drew and reason 17 of an entry with a
     *  program. An absent field is null, never 0. */
    data class Applied(val fields: Map<Int, Long>) {
        /** S as the lens's u16 (field 1). */
        val s get() = fields[1]?.toInt()?.and(0xFFFF)
        val devType get() = fields[2]?.toInt()
        val eventId get() = fields[3]?.toInt()
        val entry get() = fields[4]?.toInt()
        val outcome get() = fields[5]?.toInt()
        val reason get() = fields[6]?.toInt()
        val list get() = fields[7]?.toInt()
        /** The cursor after the fire; [CURSOR_LOST] for a lost one. */
        val cursor get() = fields[8]?.toInt()
        val slot get() = fields[9]?.toInt()
        /** P0..P3 as s16 when fields 10–13 are carried (the program's parameters were computed), else null. */
        val params: IntArray? get() = if ((10..13).all { it in fields }) IntArray(4) { fields[10 + it]!!.toInt().toShort().toInt() } else null
        val prog get() = fields[14]?.toInt()
        val uptimeTicks get() = fields[15]
        val fireUs get() = fields[16]
        val mark get() = fields[17]?.toInt()
        /** §7.8 (build C3): field 18 = 1 — a ring fire whose virtual row is not c' (it wrapped). */
        val wrapped get() = fields[18] == 1L
        /** Field 18 as carried, whatever its value (decisions W, D-8: a value other than 1 is shown, not dropped). */
        val field18 get() = fields[18]
        /** A tap's report (event id 0 from the ring, §6.1). */
        val isTap get() = eventId == 0

        /** The `applied` note's form: S, the gesture, what the lens did, and the list fields when carried. */
        fun describe(): String {
            val what = when (outcome) {
                APPLIED_DREW -> if (params == null && isTap) "report-only" else "drew"
                APPLIED_EDGE -> "edge"
                APPLIED_REFUSED -> "refused (${reason?.let { REASONS[it] ?: "reason $it" } ?: "no reason"})"
                else -> "outcome $outcome"
            }
            fun v(x: Int?) = x?.toString() ?: "-"
            return "S ${v(s)} dev ${v(devType)} id ${v(eventId)} entry ${v(entry)} $what list ${v(list)} cursor " +
                (if (cursor == CURSOR_LOST) "lost" else v(cursor)) + " slot ${v(slot)} mark ${v(mark)}" +
                (params?.let { p -> " P ${p.joinToString(",")} prog ${v(prog)}" } ?: "") +
                (field18?.let { if (it == 1L) " wrapped" else " field18=$it" } ?: "") +
                " uptime ${uptimeTicks ?: "-"}"
        }
    }

    /** Field 115 of a device-sent settings message; null when absent. */
    fun parseApplied(payload: ByteArray): Applied? = try {
        Pb.bytesField(payload, APPLIED_FIELD)?.let { body ->
            Applied(Pb.fields(body).filter { it.wireType == 0 && it.varint != null }.associate { it.field to it.varint!! })
        }
    } catch (e: IllegalArgumentException) {
        null
    }

    /** Why field [field] of a device-sent settings message is there and its body does not
     *  parse (`Pb`'s refusal), or null — the field absent, its body parsing, or the message itself not parsing (then it
     *  is not known to carry the field). [parseApplied] and [parseMotion] return null for both cases. */
    fun unparsedBody(payload: ByteArray, field: Int): String? {
        val body = try { Pb.bytesField(payload, field) } catch (e: IllegalArgumentException) { null } ?: return null
        return try { Pb.fields(body); null } catch (e: IllegalArgumentException) { e.message ?: e.javaClass.simpleName }
    }
}
