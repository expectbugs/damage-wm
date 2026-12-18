package wm.damage.core.motion

import wm.damage.core.geom.LintError
import wm.damage.core.gfx.Rle

/**
 * The Batman's emblem — his logo in a burst outline — and Squeeze-pop's pop-burst, as
 * the version-2 image records the glasses hold in the resident emblem block (`CfwModes.EMBLEM_BLOCK`, below the two
 * transition slots). Context for the reader: Adam's own glasses on his own firmware fork; display-rendering work.
 *
 * The bytes are the desktop generator's (`EmblemGen`, the emblem from `design/brand/damage-logo.png`), committed as
 * resources; a desktop test regenerates them and compares. Read once, checked as the glasses check them at the draw
 * (`FIRMWARE.md` §4: w 1..640, h 1..2048, exactly w·h levels in its tokens). The block holds ONE layout, written whole:
 * the emblem from its first byte, the burst after it at [BURST_AT] (both padded to 4), at most [CfwModes.EMBLEM_BLOCK]
 * bytes in all.
 */
object Emblem {
    /** The record's width (160 px; 200 is tried on the clip only). */
    const val W = 160
    const val RESOURCE = "/wm/damage/core/motion/emblem160.bin"
    /** The pop-burst's side (`FIRMWARE.md` §12.12: "the 40 × 40 pop-burst record"). */
    const val BURST_W = 40
    const val BURST_RESOURCE = "/wm/damage/core/motion/burst40.bin"

    /** The committed record: `[w u16][h u16][RLE]`. */
    val record: ByteArray by lazy { check(resource(RESOURCE), wm.damage.core.wire.CfwModes.EMBLEM_BLOCK) }

    /** The committed pop-burst record. */
    val burst: ByteArray by lazy { check(resource(BURST_RESOURCE), wm.damage.core.wire.CfwModes.EMBLEM_BLOCK) }

    /** The burst's byte offset in the block: the emblem's record padded to 4. */
    val BURST_AT: Int get() = (record.size + 3) / 4 * 4

    /** The block as written: the emblem, then the burst at [BURST_AT], padded to 4 — refused ([LintError]) past the block. */
    val block: ByteArray by lazy {
        val size = BURST_AT + (burst.size + 3) / 4 * 4
        if (size > wm.damage.core.wire.CfwModes.EMBLEM_BLOCK)
            throw LintError("the emblem block's records are $size B, past the ${wm.damage.core.wire.CfwModes.EMBLEM_BLOCK} B it holds")
        ByteArray(size).also { b -> record.copyInto(b, 0); burst.copyInto(b, BURST_AT) }
    }

    private fun resource(name: String): ByteArray = Emblem::class.java.getResourceAsStream(name)?.use { it.readBytes() }
        ?: throw LintError("the record $name is not in this build")

    /** [rec] when it is a whole version-2 record of at most [room] bytes, else refused ([LintError]). */
    fun check(rec: ByteArray, room: Int): ByteArray {
        if (rec.size < 5) throw LintError("an emblem record of ${rec.size} B is not one")
        val src = Motion.Source.record(0, rec)
        Rle.decodeLevels(rec.copyOfRange(4, rec.size), src.w * src.h)
        if (rec.size > room) throw LintError("the emblem's record is ${rec.size} B, past the $room B its block holds")
        return rec
    }
}
