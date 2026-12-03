package wm.damage.core.motion

import wm.damage.core.geom.LintError
import wm.damage.core.gfx.Rle

/**
 * Stage A1 (`private/build087/ANIM-A-spec.md` §2.1; decisions D27): the Batman's emblem — his logo in a burst outline — as
 * the version-2 image record the glasses hold in the resident emblem block (`CfwModes.EMBLEM_BLOCK`, below the two
 * transition slots). Context for the reader: Adam's own glasses on his own firmware fork; display-rendering work.
 *
 * The bytes are the desktop generator's (`EmblemGen`, from `design/brand/damage-logo.png`), committed as a resource; a
 * desktop test regenerates them and compares. Read once, checked as the glasses check it at the draw (§4: w 1..640,
 * h 1..2048, exactly w·h levels in its tokens) and as the block holds it (at most [CfwModes.EMBLEM_BLOCK] bytes).
 */
object Emblem {
    /** The record's width (D27 (4): 160 px; 200 is tried on the clip only). */
    const val W = 160
    const val RESOURCE = "/wm/damage/core/motion/emblem160.bin"

    /** The committed record: `[w u16][h u16][RLE]`. */
    val record: ByteArray by lazy {
        val b = Emblem::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes() }
            ?: throw LintError("the emblem's record $RESOURCE is not in this build")
        check(b, wm.damage.core.wire.CfwModes.EMBLEM_BLOCK)
    }

    /** [rec] when it is a whole version-2 record of at most [room] bytes, else refused ([LintError]). */
    fun check(rec: ByteArray, room: Int): ByteArray {
        if (rec.size < 5) throw LintError("an emblem record of ${rec.size} B is not one")
        val src = Motion.Source.record(0, rec)
        Rle.decodeLevels(rec.copyOfRange(4, rec.size), src.w * src.h)
        if (rec.size > room) throw LintError("the emblem's record is ${rec.size} B, past the $room B its block holds")
        return rec
    }
}
