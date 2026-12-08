package wm.damage.core.transport

import wm.damage.core.geom.FidAllocator
import wm.damage.core.geom.FidTracker
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.wire.CfwModes

/**
 * The shared emitter: FlushRequest -> one CFW image buffer, with fids stamped at
 * emit time. Used by every transport implementation so the bytes are identical
 * whether they cross a BLE link, the network seam, or go straight into the sim.
 *
 * Disparity convention (DESIGN.md §3.3): content parks FAR, which is uncrossed —
 * the left lens draws shifted LEFT, the right lens shifted RIGHT ("the left lens
 * draws at x=0 and the right at x=32" at the max ladder step). Positive d = far
 * (L at x-d, R at x+d); negative d = crossed/near, the reserved plane-+1 slot.
 */
object Emit {
    /** Serialize a flush. Returns the image-buffer bytes plus the fids consumed
     *  (in order), validating every silent-failure rule on the way out. */
    fun encode(flush: FlushRequest, fids: FidAllocator, tracker: FidTracker, window: Int): Encoded {
        if (flush.ops.isEmpty()) throw LintError("empty flush")
        // BUD001 is decidable BEFORE any fid is consumed — decide it here
        val rects = flush.ops.count { it is DisplayOp.Delta || it is DisplayOp.StereoPair }
        if (rects > Geometry.rectBudget(window))
            throw LintError(
                "BUD001 $rects mode-3 rects with a $window-deep pipeline exceeds " +
                    "${Geometry.rectBudget(window)} — a retransmit would age out of the " +
                    "duplicate ring and be RE-APPLIED",
            )
        // Anything that throws AFTER fids are taken (BUD002, a tracker rule)
        // must hand them back: the glasses never saw them, and the next good
        // delta would otherwise present a gap → f_skip → a spurious panic
        // keyframe (round 4).
        val firstFid = fids.peek()
        val lastBefore = tracker.last
        val seededBefore = tracker.seeded
        try {
            return encodeInner(flush, fids, tracker)
        } catch (e: Exception) {
            tracker.rewind(lastBefore, firstFid, seededBefore)
            fids.rewind(firstFid)
            throw e
        }
    }

    private fun encodeInner(flush: FlushRequest, fids: FidAllocator, tracker: FidTracker): Encoded {
        val subs = ArrayList<ByteArray>(flush.ops.size)
        val consumed = ArrayList<Int>()

        for (op in flush.ops) {
            when (op) {
                is DisplayOp.Keyframe -> {
                    tracker.keyframe()
                    subs += CfwModes.keyframe(op.payload)
                }
                is DisplayOp.Delta -> {
                    val fid = fids.take()
                    consumed += fid
                    val errs = tracker.delta(fid)
                    if (errs.isNotEmpty()) throw LintError(errs.joinToString("; "))
                    subs += if (op.disparity == 0) {
                        CfwModes.delta(op.box, op.payload, fid)
                    } else {
                        val (l, r) = stereo(op.box, op.disparity)
                        CfwModes.deltaStereo(l, r, op.payload, fid)
                    }
                }
                is DisplayOp.Copy -> {
                    subs += if (op.disparity == 0) {
                        CfwModes.copy(op.src, op.dst)
                    } else {
                        val (sl, sr) = stereo(op.src, op.disparity)
                        val (dl, dr) = stereo(op.dst, op.disparity)
                        CfwModes.copyStereo(sl, dl, sr, dr)
                    }
                }
                is DisplayOp.CopyPair -> subs += CfwModes.copyStereo(op.srcL, op.dstL, op.srcR, op.dstR)
                is DisplayOp.StereoPair -> {
                    val fid = fids.take()
                    consumed += fid
                    val errs = tracker.delta(fid)
                    if (errs.isNotEmpty()) throw LintError(errs.joinToString("; "))
                    subs += CfwModes.deltaStereo(op.left, op.right, op.payload, fid)
                }
                // §40: cached draws ride the batch free of fids (only mode 3
                // burns one); the cache WRITE is not a sub-mode at all
                is DisplayOp.DrawText -> subs += CfwModes.drawCachedText(op.fontOffset, op.x, op.y, op.options, op.text)
                is DisplayOp.DrawImage -> subs += CfwModes.drawImage(op.cacheOffset, op.x, op.y, op.options)
                is DisplayOp.CacheWrite -> throw LintError(
                    "a mode-12 cache write cannot ride a batch — the transport sends an all-CacheWrite flush as bare images")
                // contract 2 (`FIRMWARE.md` §4): the per-lens form only when the lenses differ
                is DisplayOp.DrawText2 -> subs += if (op.xL == op.xR) CfwModes.drawText2(op.font4, op.xL, op.y, op.options, op.text)
                    else CfwModes.drawText2Pair(op.font4, op.xL, op.xR, op.y, op.options, op.text)
                is DisplayOp.DrawImage2 -> subs += if (op.xL == op.xR) CfwModes.drawImage2(op.off4, op.xL, op.y, op.options, op.w, op.h)
                    else CfwModes.drawImage2Pair(op.off4, op.xL, op.xR, op.y, op.options, op.w, op.h)
                is DisplayOp.Fill -> subs += if (op.left == op.right) CfwModes.fill(op.left, op.level) else CfwModes.fillPair(op.left, op.right, op.level)
                // stage P2: mode 22, wire/CfwModes.kt :: lut / lutPair (`FIRMWARE.md` §4's table)
                is DisplayOp.Lut -> subs += if (op.left == op.right) CfwModes.lut(op.left, op.table) else CfwModes.lutPair(op.left, op.right, op.table)
                is DisplayOp.Clip -> subs += if (op.left == op.right) CfwModes.clip(op.left) else CfwModes.clipPair(op.left, op.right)
                is DisplayOp.PresentHint -> subs += CfwModes.presentHint(op.y0, op.y1)
                is DisplayOp.CacheWrite2 -> throw LintError(
                    "a mode-19 cache write cannot ride a batch — the transport sends an all-CacheWrite2 flush as bare images")
            }
        }

        // A lone keyframe goes bare (no mode-8 wrapper); everything else batches.
        val image = if (subs.size == 1 && flush.ops[0] is DisplayOp.Keyframe) subs[0]
        else CfwModes.batch(subs)
        if (image.size > Geometry.MODE8_MAX)
            throw LintError("BUD002 flush ${image.size} B exceeds the firmware cap ${Geometry.MODE8_MAX}")
        return Encoded(image, consumed)
    }

    /** Build the per-lens pair for a nominal rect at disparity [d]. */
    fun stereo(r: Rect, d: Int): Pair<Rect, Rect> {
        if (d % Geometry.X_STEP != 0)
            throw LintError("GEO006 disparity $d not on the 4 px ladder")
        val l = r.translate(-d, 0)
        val rr = r.translate(d, 0)
        val errs = Geometry.checkStereoPair(l, rr)
        if (errs.isNotEmpty()) throw LintError(errs.joinToString("; "))
        return l to rr
    }

    data class Encoded(val image: ByteArray, val fids: List<Int>)
}
