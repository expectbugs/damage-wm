package wm.damage.core.comp

import wm.damage.core.geom.Geometry
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.gfx.Zl
import wm.damage.core.transport.DisplayOp
import wm.damage.core.util.Log

/**
 * Damage tracking with a single mode-8 flush per frame — the architecture the
 * firmware is asking for, and the project's name (overview.md §4). The engine
 * rules are DESIGN.md §5, implemented here:
 *
 *   §5.1  partition damage toward the rect budget, priced by compressing
 *   §5.2  mode 9 is a general primitive — declared translations become copies
 *   §5.4  occlusion is handled by paint order (later ops win in a mode-8 batch)
 *   §5.6  hash before send — nothing whose bytes did not change is sent
 *   §5.12 shadows: damage is computed against what was SENT; a lost flush
 *         marks what it touched UNKNOWN, so it is transmitted again from the
 *         truth — never "restored" from a snapshot the glass may not hold
 *   §5.13 backpressure coalescing — pending damage merges, never queues
 *   §5.14 damage epochs
 *
 * Stereo: the compositor reasons PER LENS. It keeps an
 * expected shadow of what each lens shows, renders the per-lens TRUTH of the
 * nominal frame under the plane map (the nominal frame is the transparent
 * base every shift may spill over — §3.3's insets; each region vacates its
 * nominal area to black, the seam; region pieces render at their shift far
 * to near, the nearest wins), diffs shadow against truth on the 4×2 damage
 * grid, merges the differences toward the fid budget — never across a
 * different plane, so a merged delta cannot paint another region's pixels
 * at the wrong shift — and emits whatever closes the gap: nominal deltas at
 * their disparity, black stereo pairs for seam strips bounded to the
 * scanned area (`L2ProbeTest`). Each planned op
 * is applied to the shadows as it is planned, so an op's effect on the OTHER
 * lens is seen and repaired in the same flush, in later-wins order. Whatever
 * the fid budget cannot carry stays dirty and goes out next flush. Plane
 * changes, seam cleanup, keyframe follow-ups and reclaims are not special
 * cases — they are differences between shadow and truth.
 *
 * Threading: confined to the shell loop — rollback arrives via a loop message,
 * never a transport thread.
 */
class Compositor(val width: Int = Geometry.PANEL_W, val height: Int = Geometry.PANEL_H) {

    /** The frame being composed (what the user should see next), NOMINAL. */
    val composed = Gray8(width, height)

    /** What each lens is believed to show (the diff base, §5.12). */
    private val shadowL = Gray8(width, height)
    private val shadowR = Gray8(width, height)

    /** Per-lens cells whose glass content is UNKNOWN (a flush that touched
     *  them was lost while others may have landed): always dirty until an op
     *  paints them again. */
    private val cellsW = width / CW
    private val cellsH = height / CH
    private val unknownL = BooleanArray(cellsW * cellsH)
    private val unknownR = BooleanArray(cellsW * cellsH)

    /** Per-lens truth of `composed` under `planes`, and per-pixel owners. */
    private val truthL = Gray8(width, height)
    private val truthR = Gray8(width, height)
    private val ownerL = ShortArray(width * height)
    private val ownerR = ShortArray(width * height)
    private class Piece(val rect: Rect, val d: Int)
    private var pieces: List<Piece> = emptyList()

    /** Nominal-space HINTS of where the truth may have changed. */
    private val pendingDamage = ArrayList<Rect>()
    private val pendingCopies = ArrayList<PlannedCopy>()
    private val pendingLuts = ArrayList<PlannedLut>()
    /** Dirt a budget-limited flush left behind (nominal-space bbox); the
     *  next flush continues at the WIDE aim rather than re-partitioning
     *  from scratch (restarting at the pipelined aim would re-create the
     *  same over-merged plan every flush). */
    private var residual: Rect? = null

    /** Per-lens copies applied to the shadows, most recent last — a later
     *  rollback translates a lost flush's touched rects through them (the
     *  pixels a lost delta failed to update have since MOVED). */
    private class AppliedCopy(val epoch: Long, val left: Boolean, val src: Rect, val dst: Rect)
    private val appliedCopies = ArrayDeque<AppliedCopy>()

    var epoch: Long = 0
        private set

    /** The mirror holds a motion instance open, so the transport may add one CLOSE of every
     *  instance at the batch's head (`FIRMWARE.md` §5.6) — [subsLeft] keeps one sub-message of the count back for it.
     *  Set by the shell before each assemble from the mirror ([wm.damage.core.transport.LensPanels.motionOpen]); false
     *  on every build without the engine, so no sub-message is kept back there. */
    @Volatile var motionOpen: Boolean = false

    /** The whole batch must fit the firmware's bmp_max (Geometry.MODE8_MAX)
     *  with the batch header and a margin for the emitter's framing. A var so
     *  a test can lower it and drive the byte-refusal path deterministically. */
    internal var batchMax: Int = Geometry.MODE8_MAX - 1024

    /** True until a keyframe is ASSEMBLED; set again by rollback or request.
     *  Assembly-time clearing is what prevents duplicate keyframes piling up
     *  while one is in flight, and lets a request DURING flight stand. */
    var needsKeyframe = true
        private set

    /** Contract 2 (`FIRMWARE.md` §4): the v2 ops answer on this session — the build has them and
     *  DRAW2 is in force (the shell sets it from the transport's state). With it: a seam strip
     *  or a black box is a mode-21 fill (no fid, no zlib), a whole-panel reseed is a fill plus
     *  the diff's draws instead of a mode-6 keyframe, a flush whose changed rows are few carries
     *  a mode-24 hint, and — on a v2 atlas — a rect of cached text on a depth plane ships as one
     *  stereo base delta plus per-lens draws (`emitCachedV2`). */
    @Volatile var v2 = false

    /** A whole-panel reseed is owed (v2): the next flush opens with a fill of the panel. */
    var needsReseed = false
        private set

    /** Reseed both lenses from black: on a v2 session a fill (18 B) plus the diff's draws, otherwise
     *  the mode-6 keyframe. Back-to-Main and the height switch use it (`FORK.md` Phase 2).
     *  Measured: on the content we have — a full list, a Reader-like
     *  page, a dense pane — the fill and every draw fit ONE flush (736 B, 17 draws on the rows
     *  window, against 741 B for the v1 keyframe there), so the follow-up path is the keyframe's own. */
    fun requestReseed(why: String) {
        if (!v2) { requestKeyframe(why); return }
        if (!needsKeyframe && !needsReseed) wholeWhy = why
        needsReseed = true
        damageAll()
    }

    /** Why the keyframe or reseed owed was asked (`tools/journal_report.py`'s "whole repaints by cause") — the first
     *  ask since the last one went; the flush that carries it says it ([Assembled.why], the journal's `why`). */
    var wholeWhy: String = "session start"
        private set

    /** Rows a flush may hint (mode 24) — a taller change ships with the full refresh; the
     *  journal's `present` records and `tools/journal_report.py` price the two paths (F1.7).
     *  Measured on glass, on the Phase 2 firmware: the JBD4010
     *  partial costs ≈1.6 ms + 66 µs per row against a 4.4 ms full transfer, so the partial pays
     *  only below ≈40 rows — a 209-row hint cost 21 ms. 40 is that break-even. */
    var hintMaxRows = 40

    data class PlannedCopy(val src: Rect, val dst: Rect)
    class PlannedLut(val rect: Rect, val table: IntArray)

    /** Ordered plane regions, top-most last: a nominal pixel belongs to the
     *  LAST region containing it. Regions vacate their nominal area (a seam is
     *  black) and render at their shift; the remainder is the transparent
     *  plane-0 base every shift may spill over (§3.3). */
    data class PlaneRegion(val rect: Rect, val disparity: Int)

    var planes: List<PlaneRegion> = emptyList()
        set(value) {
            for (p in value) {
                val errs = ArrayList(Geometry.checkRect(p.rect, "plane region"))
                if (p.disparity % Geometry.X_STEP != 0)
                    errs += "GEO006 plane disparity ${p.disparity} off the 4 px ladder"
                // both lenses render the region shifted by |d| — a region
                // closer than that to a panel edge would emit boxes the
                // firmware rejects in SILENCE, forever
                val m = kotlin.math.abs(p.disparity)
                if (p.rect.x - m < 0 || p.rect.right + m > width)
                    errs += "GEO002 plane region ${p.rect} at disparity ${p.disparity} shifts off the panel"
                if (errs.isNotEmpty()) throw LintError(errs.joinToString("; "))
            }
            if (value == field) return
            val old = field
            field = value
            // every region that entered, left or moved re-renders somewhere
            // else per lens: hint their areas, the truth diff does the rest
            val oldSet = old.toSet()
            val newSet = value.toSet()
            for (p in old) if (p !in newSet) hint(p.rect)
            for (p in value) if (p !in oldSet) hint(p.rect)
        }

    private fun disparityAt(r: Rect): Int {
        for (p in planes.asReversed()) if (p.rect.contains(r)) return p.disparity
        return 0
    }

    private fun inRegion(r: Rect): Boolean = planes.any { it.rect.contains(r) }

    /** Split [r] so every piece lies wholly inside one plane region (or none). */
    private fun splitByPlanes(r: Rect): List<Rect> {
        var pieces = listOf(r)
        for (p in planes) {
            val next = ArrayList<Rect>(pieces.size + 3)
            for (piece in pieces) {
                val inter = piece.intersect(p.rect)
                if (inter == null || inter == piece) { next.add(piece); continue }
                next.add(inter)
                if (piece.y < inter.y) next.add(Rect(piece.x, piece.y, piece.w, inter.y - piece.y))
                if (inter.bottom < piece.bottom) next.add(Rect(piece.x, inter.bottom, piece.w, piece.bottom - inter.bottom))
                if (piece.x < inter.x) next.add(Rect(piece.x, inter.y, inter.x - piece.x, inter.h))
                if (inter.right < piece.right) next.add(Rect(inter.right, inter.y, piece.right - inter.right, inter.h))
            }
            pieces = next
        }
        return pieces.map { it.alignOut() }.filter { it.w > 0 && it.h > 0 }
    }

    // ------------------------------------------------------------------ input
    /** Mark a nominal-space rect as possibly changed. */
    fun damage(r: Rect) {
        if (r.w <= 0 || r.h <= 0) return
        hint(r)
        epoch++
    }

    private fun hint(r: Rect) {
        val a = r.alignOut()
        if (a.w > 0 && a.h > 0) pendingDamage.add(a)
    }

    fun damageAll() = damage(Rect(0, 0, width, height))
    /** True while a reseed is owed (v2). [requestReseed] always damages the whole panel, so
     *  [hasPending] is already true whenever this is — the pump's gate needs no second term. */
    val reseedPending: Boolean get() = needsReseed

    /**
     * Declare a translation (§5.2/§5.3): pixels now at [dst] came from [src]
     * (same size). The caller has ALREADY repainted `composed`; this records
     * the cheap transmission path. A shift whose pieces resolve to different
     * disparities has no single per-lens copy: it is plain damage.
     * Pieces at ONE disparity — a box over the region beneath it,
     * whose own region is added last and wins where the two overlap — go in
     * one copy at that disparity, the one the replay reads; the diff after
     * the replay repairs every lens pixel the copy moved that the truth
     * paints otherwise (a nearer neighbour's shifted edge, a seam).
     *
     * [movePending] says whether damage already recorded describes the frame
     * BEFORE the move. The slide path records damage and then shifts, so its
     * pending rects have to travel with the content — otherwise the frame
     * transmits the wrong rows and loses the change entirely. A canvas repaint
     * is the other order: the window redraws, the damage recorded is
     * already the new frame's, and translating it would widen the scan into
     * rows that never moved — off the panel, at a large offset. Pass false
     * there.
     */
    fun declareShift(src: Rect, dst: Rect, movePending: Boolean = true) {
        if (src.w != dst.w || src.h != dst.h) {
            Log.e("comp", "declareShift size mismatch $src -> $dst — falling back to damage")
            damage(src.union(dst))
            return
        }
        val d = disparityAt(dst.alignOut())            // what the replay shifts both rects by ([assembleFlushInner])
        if (splitByPlanes(src).any { disparityAt(it) != d } || splitByPlanes(dst).any { disparityAt(it) != d }) {
            damage(src.union(dst))
            return
        }
        if (movePending) {
            val dx = dst.x - src.x
            val dy = dst.y - src.y
            for (i in pendingDamage.indices) {
                val p = pendingDamage[i]
                if (src.contains(p)) {
                    pendingDamage[i] = p.translate(dx, dy)
                } else if (p.overlaps(src)) {
                    pendingDamage[i] = p.union(p.translate(dx, dy)).alignOut()
                }
            }
        }
        pendingCopies.add(PlannedCopy(src, dst))
        epoch++
    }

    /**
     * Mode 22 (`FIRMWARE.md` §4): every pixel of nominal [r] becomes [table]`[p]` on both lenses — the dim
     * behind a popover. The caller has ALREADY mapped `composed` the same way ([wm.damage.core.gfx.Pack.applyLut]); this
     * records the cheap transmission path, as [declareShift] does for a move: the next assembly replays the op on both
     * shadows (after the declared copies, before the diff) and sends it as one sub-message of 17 B, the nominal rect flat
     * on both lenses (the open box is a plane piece inside it, so no pair at one disparity fits it). The rect is hinted
     * too, so the diff repairs every lens pixel where the op and the truth part (another plane's ink inside the lens rect,
     * the slivers a disparity leaves). Its one caller declares only on a contract-2 session; DRAW2 lost before the
     * assembly leaves the hint alone (the diff sends the mapped truth). A keyframe or a reseed drops it (the panel goes
     * whole from the truth); a hold of cells keeps it pending with its rect held ([assembleHolding]).
     */
    fun declareLut(r: Rect, table: IntArray) {
        if (r.w <= 0 || r.h <= 0) return
        wm.damage.core.wire.CfwModes.lutBytes(table)          // a table the encoder would refuse is refused here, at its caller
        pendingLuts.add(PlannedLut(r, table.copyOf()))
        hint(r)
        epoch++
    }

    val hasPending: Boolean get() =
        pendingDamage.isNotEmpty() || pendingCopies.isNotEmpty() || residual != null

    fun requestKeyframe(why: String) {
        if (!needsKeyframe && !needsReseed) wholeWhy = why
        needsKeyframe = true
        epoch++
    }

    // ------------------------------------------------------------------ flush
    /**
     * Assemble everything pending into one atomic op list (§4's whole thesis:
     * the ack floor is per MESSAGE, so all damage ships in ONE mode-8 batch).
     * Returns null when nothing actually changed. [rectBudget] is the mode-3
     * budget for the current pipeline depth (§8.2) — the partition aims at
     * it; a flush that needs more runs WIDE (window drained, 16 fids), and
     * anything past even that stays dirty for the next flush.
     */
    /** Where the last assemble's time went:
     *  the per-lens truth render, and the compressions that MISSED the memo
     *  (count and time). The rest of `assembleMs` is the diff and the plan.
     *  Read by the shell right after [assembleFlush], for the journal. */
    var lastTruthNs = 0L; private set
    var lastCompressNs = 0L; private set
    var lastCompressN = 0; private set

    /** A COMMIT the local rules plan (`FIRMWARE.md` §6.7 P3, P10) for a bound slot, as this compositor applies
     *  it — the slot's [areas] per lens, and [paint] drawing the program's END into one lens's model (null: the list's
     *  owner gave no painter, so the model could not follow the END and the slot is answered with DISCARD). */
    class EndPlan(val slot: Int, val areas: List<Pair<Rect, Rect>>, val paint: ((left: Boolean, shadow: Gray8) -> Unit)?,
                  /** When the adopted motion has ended on the glasses at the latest (phone clock; AF.7). */
                  val untilMs: Long = 0L)

    /** The areas the COMMITs riding this assemble write ([assembleWithEnds]): in its touched rects, so its hint covers
     *  them and a rollback marks them unknown. */
    private var endTouched: List<Touched> = emptyList()

    /**
     * The bound list's areas per lens while it is in front with BIND in
     * force — the shell sets them each pump, empty otherwise. No merge of two deltas may make a rect that meets one of
     * them where neither part did ([keepsOut]). Measured at the four heights: the top divider's position mark (chrome's
     * ink, rows 32–33) and Main's rail thumb (x 616–619 from row 34), both at the Global depth, would unite into one
     * delta across the pad and into the pan's top track ((244,32 376×22) at 352) — a write over the adopted instance for
     * the transport, a held repaint for [assembleWithEnds]. A rect already inside an area may grow inside it.
     */
    var keepOut: List<Pair<Rect, Rect>> = emptyList()

    /** Whether the union [u] of [a] and [b] (nominal, at disparity [d]) meets no [keepOut] area on a lens that neither
     *  part meets (lens x = nominal − d on the left, + d on the right, as [planOps] places them). */
    private fun keepsOut(a: Rect, b: Rect, u: Rect, d: Int): Boolean = keepOut.none { (al, ar) ->
        (u.translate(-d, 0).overlaps(al) && !a.translate(-d, 0).overlaps(al) && !b.translate(-d, 0).overlaps(al)) ||
            (u.translate(d, 0).overlaps(ar) && !a.translate(d, 0).overlaps(ar) && !b.translate(d, 0).overlaps(ar))
    }

    /** The cells [assembleWithEnds] holds back from this assemble, per lens (a riding COMMIT's areas): not dirty here. */
    private var holdL: List<Rect> = emptyList()
    private var holdR: List<Rect> = emptyList()

    /**
     * P3's per-batch answer and P10's diff (`FIRMWARE.md` §6.7): [assembleFlush] with each planned
     * COMMIT's END applied to the model first and the slots' areas HELD BACK — the batch carries the COMMIT and only the
     * drawing subs that do not meet the areas (by the rect each sub really writes on each lens, a cached glyph run's cell
     * included); the cells inside them that still differ from the truth once END is in the model (a row staged before
     * Main's last repaint of it, a draw over the list) stay dirty and go in the next batch, an ordinary repaint over the
     * adopted picture. Nothing inside the areas is drawn before the END, so END never lands over a frame of the same
     * batch (§6.5). A sub that still meets them (a delta spanning them, a cached box grown into them) is held too, on both
     * lenses, and the flush taken again ([assembleHolding] says why that ends, and its backstop). Denied (the rules answer
     * DISCARD): a slot whose list gave no END painter, and every slot when this flush is a keyframe or a reseed — it
     * writes the whole model (END would not survive it); a keyframe closes every instance on the glasses, a contract-2
     * reseed (a fill and the diff) every one its writes meet through the transport's CLOSE-before-a-write rule, but none
     * in a slot the flush holds (`FlushRequest.held`). Returns the flush and the denied slots.
     */
    fun assembleWithEnds(rectBudget: Int, ends: List<EndPlan>, nowMs: Long = 0L): Pair<Assembled?, Set<Int>> {
        val regrounds = needsKeyframe || needsReseed
        val denied = ends.filter { it.paint == null || regrounds }.map { it.slot }.toSet()
        val live = ends.filter { it.slot !in denied }
        if (live.isEmpty()) return assembleFlush(rectBudget) to denied
        val areas = live.flatMap { it.areas }
        // the areas join the scan, so the truth is rendered and the held cells can be read after the assemble
        for (e in live) { e.paint!!(true, shadowL); e.paint(false, shadowR) }
        for ((l, r) in areas) { pendingDamage.add(widen(l)); pendingDamage.add(widen(r)) }
        val mine = areas.flatMap { (l, r) -> listOf(Touched(true, l), Touched(false, r)) }
        val hl = ArrayList((areas.map { it.first } + deferL).distinct()); val hr = ArrayList((areas.map { it.second } + deferR).distinct())
        val a = assembleHolding(rectBudget, hl, hr, mine)
        val until = live.maxOf { it.untilMs }
        if (until > nowMs) {
            // what was held waits for the adopted motion's end on the glasses — sent earlier, the
            // instance's remaining steps paint over it and nothing presents it again; a new wait takes its own end
            // (a clock stepped back is not carried into it), a burst's the latest
            deferUntilMs = if (deferL.isEmpty()) until else maxOf(deferUntilMs, until)
            deferL = hl.distinct(); deferR = hr.distinct()
        } else if (residual == null) {
            // the held cells that still differ from the truth: dirty for the next assemble (a residual covers them)
            if (dirtyCells(true, hl).isNotEmpty()) for (r in hl) pendingDamage.add(widen(r))
            if (dirtyCells(false, hr).isNotEmpty()) for (r in hr) pendingDamage.add(widen(r))
        }
        return a to denied
    }

    /** The cells inside a bound list's areas that wait for an adopted motion's end ([assembleWithEnds]
     *  holds them; every assemble holds them until [deferUntilMs], then [releaseDeferred] makes them dirty). */
    private var deferL: List<Rect> = emptyList()
    private var deferR: List<Rect> = emptyList()
    var deferUntilMs = 0L
        private set
    val deferring: Boolean get() = deferL.isNotEmpty()

    /** The held cells on one lens. A sub the hold loop rolled back leaves its
     *  pixels in belief and its cells unknown inside them, never sent, and they stay so until the release — the agreement
     *  check leaves these rects out while they wait, as it leaves out a motion's areas on the mirror. The bound list's
     *  deferral with its growth, and a held lane's growth (the lane itself is the mirror's owned rect). */
    fun heldRects(left: Boolean): List<Rect> = if (left) deferL + laneGrownL else deferR + laneGrownR

    /** [ends] taken by the model with no frame of their own — a phone PLAY sent ahead of the frame (the wrap's):
     *  END painted into both shadows and the areas held until the latest [EndPlan.untilMs], as [assembleWithEnds] leaves
     *  them; the areas join the next scan, so what still differs from the truth goes once the wait ends. */
    fun holdEnds(ends: List<EndPlan>, nowMs: Long) {
        if (ends.isEmpty()) return
        for (e in ends) { val p = e.paint ?: continue; p(true, shadowL); p(false, shadowR) }
        val areas = ends.flatMap { it.areas }
        for ((l, r) in areas) { pendingDamage.add(widen(l)); pendingDamage.add(widen(r)) }
        val until = ends.maxOf { it.untilMs }
        if (until > nowMs) {
            deferUntilMs = if (deferL.isEmpty()) until else maxOf(deferUntilMs, until)
            deferL = (deferL + areas.map { it.first }).distinct(); deferR = (deferR + areas.map { it.second }).distinct()
        }
    }

    /** The held cells' wait cut — a window covering the list closed the adopted motion ahead of its frame:
     *  the held cells are unknown and go into the next assemble's scan, repainted from the truth. True when there were any. */
    fun cutDeferral(): Boolean {
        if (deferL.isEmpty()) return false
        for (r in deferL) { markUnknown(unknownL, r); pendingDamage.add(widen(r)) }
        for (r in deferR) { markUnknown(unknownR, r); pendingDamage.add(widen(r)) }
        deferL = emptyList(); deferR = emptyList()
        return true
    }

    /** The shell, at each pump: once [nowMs] is past [deferUntilMs], the held cells go into the next assemble's scan. True
     *  when it released them. Pacing on the loop (the shell asks the loop back at [deferUntilMs]), never a wait. */
    fun releaseDeferred(nowMs: Long): Boolean {
        if (deferL.isEmpty() || nowMs < deferUntilMs) return false
        for (r in deferL) pendingDamage.add(widen(r))
        for (r in deferR) pendingDamage.add(widen(r))
        deferL = emptyList(); deferR = emptyList()
        return true
    }

    /**
     * [assembleFlushOnce] with the cells meeting [hl] / [hr] held back: a sub that still meets [hl] / [hr] on either
     * lens — a delta spanning them, a cached box grown into them — is undone (what it touched is unknown, so the next
     * assemble paints it from the truth), held on BOTH lenses, and the flush taken again. Why it ends: a held cell is not
     * dirty (`dirtyCells` drops every cell meeting a held rect), so every sub a round draws was planned from dirty cells
     * that were not held, and each of them lies inside the sub's own rect on its lens; holding both rects of a met sub
     * therefore holds at least one cell that was not held before. (A declared copy is the one sub not planned from dirty
     * cells; it goes in the first round only — a rollback turns it into damage — so it can cost one round.) The held
     * cells only grow and are bounded by the panel's cells, so the loop ends. (A seam black's no-op box on the other lens
     * is not planned from dirty cells either; its pair's rect is, and both are held.) Held on the met lens alone, a
     * sub planned from the OTHER lens's cells held nothing new and was planned again every round.
     * [HOLD_ROUNDS_MAX] is the backstop: a frame that has not converged by then throws [LintError] — the shell's
     * assemble-error path, a keyframe and a notice — with the wait cleared and a keyframe owed here, never a stalled loop.
     * The frame's text records serve every round and end with the last. [mine] are a riding COMMIT's
     * areas, in the flush's touched rects for its hint and a rollback.
     */
    private fun assembleHolding(rectBudget: Int, hl: ArrayList<Rect>, hr: ArrayList<Rect>, mine: List<Touched>): Assembled? {
        // a declared dim waits with the held cells, its rect held on both lenses — taken by a round the loop then
        // rolled back, it would be lost (a rollback marks its rects unknown and never declares it again) and the dimmed
        // content would go as pixels at the release. It goes as one op once nothing is held
        val luts = ArrayList(pendingLuts)
        pendingLuts.clear()
        for (lu in luts) { val w = widen(lu.rect); hl += w; hr += w }
        try {
            var rounds = 0
            while (true) {
                holdL = hl; holdR = hr; endTouched = mine
                val a = try { assembleFlushOnce(rectBudget, endFrame = false) } finally { holdL = emptyList(); holdR = emptyList(); endTouched = emptyList() }
                val drawn = a?.touched?.filter { t -> mine.none { it === t } } ?: emptyList()
                val met = drawn.filter { t -> (if (t.left) hl else hr).any { t.rect.overlaps(it) } }.map { it.sub }.toSet()
                if (met.isEmpty()) return a
                rollback(a!!.copy(touched = drawn))
                for (t in drawn) if (t.sub in met) (if (t.left) hl else hr) += t.rect
                if (++rounds >= HOLD_ROUNDS_MAX) {
                    deferL = emptyList(); deferR = emptyList()
                    if (!needsKeyframe && !needsReseed) wholeWhy = "the hold loop did not converge"
                    needsKeyframe = true
                    throw LintError("the hold loop did not converge in $rounds rounds (${hl.size} + ${hr.size} held rects) — a keyframe re-grounds the lenses")
                }
            }
        } finally { holdL = emptyList(); holdR = emptyList(); cachedText?.endFrame(); pendingLuts.addAll(0, luts) }
    }

    fun assembleFlush(rectBudget: Int): Assembled? {
        // a keyframe or a reseed writes the whole model: nothing waits behind it. A keyframe closes every instance on the
        // glasses (the shell drops a held lane's chain when the flush is one); a contract-2 reseed is a fill and the diff,
        // and closes only what the transport's CLOSE-before-a-write rule closes — every open instance its writes meet, none
        // in a slot the flush holds (`FlushRequest.held`). So a held lane's chain stays open over a reseed, its owners
        // presenting their own rects; a chain that ended goes with nothing held (`WindowLanes.start`)
        val regrounds = needsKeyframe || needsReseed
        if (deferL.isNotEmpty() && regrounds) { deferL = emptyList(); deferR = emptyList() }
        if (regrounds) { laneGrownL = emptyList(); laneGrownR = emptyList() }
        val laneL = if (regrounds) emptyList() else laneHold.map { it.first } + laneGrownL
        val laneR = if (regrounds) emptyList() else laneHold.map { it.second } + laneGrownR
        if (deferL.isEmpty() && laneL.isEmpty()) return assembleFlushOnce(rectBudget, endFrame = true)
        // what the hold loop grew (a sub spanning the areas, held whole) waits with them and is made dirty at the
        // release (dropped instead, its cells outside the areas would never be sent) — a held lane's growth with the
        // lane ([laneRelease])
        val hl = ArrayList((deferL + laneL).distinct()); val hr = ArrayList((deferR + laneR).distinct())
        val a = assembleHolding(rectBudget, hl, hr, emptyList())
        val laneSetL = laneHold.map { it.first }.toSet(); val laneSetR = laneHold.map { it.second }.toSet()
        if (deferL.isNotEmpty()) { deferL = hl.filter { it !in laneSetL && it !in laneGrownL }.distinct(); deferR = hr.filter { it !in laneSetR && it !in laneGrownR }.distinct() }
        else if (laneHold.isNotEmpty()) { laneGrownL = hl.filter { it !in laneSetL }.distinct(); laneGrownR = hr.filter { it !in laneSetR }.distinct() }
        return a
    }

    /**
     * Music's motion update (`shell/WindowLanes.kt`): a window's held lanes, per lens,
     * while their chain is open on the glasses — set by the shell at each pump (empty otherwise; never while a bound list
     * is in front, whose deferral this sits beside). Their cells are held as a bound list's deferred cells are: never
     * dirty, never sent, a sub that still meets them held whole and the frame planned again ([assembleHolding]) — so no
     * write meets an owning lane, and belief keeps there the picture the glasses' shadow holds under the owner, while
     * the window's own paint goes on into [composed]. [laneRelease] makes them dirty again; a keyframe or a
     * reseed writes everything (a keyframe closes every instance on the glasses; a reseed's closes are the transport's,
     * withheld for the slots the flush holds).
     */
    var laneHold: List<Pair<Rect, Rect>> = emptyList()
    /** ... as this assemble holds them: none in a frame that regrounds the lenses. */
    private var laneNow: List<Pair<Rect, Rect>> = emptyList()
    private var laneGrownL: List<Rect> = emptyList()
    private var laneGrownR: List<Rect> = emptyList()

    /** The lane's chain ended (or was cancelled): its [areas] and what the hold loop grew with them are unknown and go
     *  into the next assemble's scan, written from the truth whether or not the truth differs from belief there — so a
     *  write always meets the lane's meeting box, and the transport's CLOSE-before-a-write rule closes whatever of the
     *  chain the mirror still holds open (`FIRMWARE.md` §7.11). As [cutDeferral] does for the bound list's cells. */
    fun laneRelease(areas: List<Pair<Rect, Rect>>) {
        for ((l, r) in areas) { markUnknown(unknownL, l); markUnknown(unknownR, r); pendingDamage.add(widen(l)); pendingDamage.add(widen(r)) }
        for (r in laneGrownL) { markUnknown(unknownL, r); pendingDamage.add(widen(r)) }
        for (r in laneGrownR) { markUnknown(unknownR, r); pendingDamage.add(widen(r)) }
        laneGrownL = emptyList(); laneGrownR = emptyList()
    }

    /** Whether every cell of a released lane's per-lens rects [l] / [r] has been written since [laneRelease] marked it
     *  unknown — the frame that carried it was assembled (a rolled-back flush marks its cells unknown again). */
    fun laneWritten(l: Rect, r: Rect): Boolean = !anyCell(unknownL, l) && !anyCell(unknownR, r)

    private fun anyCell(cells: BooleanArray, r: Rect): Boolean {
        val c = r.clip()
        if (c.w <= 0 || c.h <= 0) return false
        val cx0 = c.x / CW; val cx1 = (c.right + CW - 1) / CW
        for (cy in c.y / CH until (c.bottom + CH - 1) / CH) for (cx in cx0 until cx1) if (cells[cy * cellsW + cx]) return true
        return false
    }

    /** The disparity of the plane region holding [r] (0 outside every region): a held lane's per-lens rects. */
    fun laneDisparity(r: Rect): Int = disparityAt(r)

    /** Whether [r] lies wholly inside one plane region or inside none (a lane across two planes has no one pair of rects). */
    fun laneInOnePlane(r: Rect): Boolean = splitByPlanes(r).size == 1

    private fun assembleFlushOnce(rectBudget: Int, endFrame: Boolean): Assembled? {
        compressCache.clear()          // `composed` may have changed since the last assemble
        failedProofs.clear()           // ...and with it every proof's verdict
        lastTruthNs = 0L; lastCompressNs = 0L; lastCompressN = 0
        cachedRectsThisAssemble = 0
        stagedRectsThisAssemble = 0
        cacheMiss.clear(); cacheHitsWidened = 0
        try {
            return assembleFlushInner(rectBudget)
        } finally {
            compressCache.clear()      // the ops hold their own payloads; nothing else may
            failedProofs.clear()
            if (endFrame) cachedText?.endFrame()     // the records were this frame's; the next paints anew
        }
    }

    private fun assembleFlushInner(rectBudget: Int): Assembled? {
        // a reseed owed on a session that no longer answers the v2 ops (DRAW2 went with a lease) is a
        // keyframe: a mode-21 fill there would be refused and leave belief black over the old glass
        if (needsReseed && !v2) { needsReseed = false; needsKeyframe = true }
        laneNow = if (needsKeyframe || needsReseed) emptyList() else laneHold
        val keyframe = needsKeyframe
        val why = if (keyframe || needsReseed) wholeWhy else null
        val ops = ArrayList<DisplayOp>()
        val touched = ArrayList<Touched>(endTouched)       // a riding COMMIT's areas ([assembleWithEnds])
        val full = Rect(0, 0, width, height)

        // a reseed paints the whole panel from black, as a keyframe does: declared copies have
        // nothing to move (black onto black) and are not replayed or sent (the keyframe path skips
        // their replay below)
        val copies = if (needsReseed && !keyframe) ArrayList() else ArrayList(pendingCopies)
        pendingCopies.clear()
        // a declared copy over a held lane (the lyric rows moving up past the line the glasses wipe) is damage
        // instead: its rects would be held whole, and all they cover, until the chain ends
        if (laneHold.isNotEmpty()) copies.removeAll { c ->
            val d = disparityAt(c.dst.alignOut())
            val met = laneHold.any { (hl, hr) -> listOf(c.src, c.dst).any { it.translate(-d, 0).overlaps(hl) || it.translate(d, 0).overlaps(hr) } }
            if (met) { pendingDamage.add(c.src); pendingDamage.add(c.dst) }
            met
        }
        // a keyframe or a reseed sends the panel whole from the (already mapped) truth — a declared LUT has
        // nothing to do there
        val luts = if (needsReseed || keyframe) ArrayList() else ArrayList(pendingLuts)
        pendingLuts.clear()
        val hints = ArrayList(pendingDamage)
        pendingDamage.clear()
        val continuing = residual != null
        residual?.let { hints.add(it) }
        residual = null

        var bareKeyframe = false
        if (needsReseed && !keyframe) {
            // v2: both lenses to black in 18 bytes; every pixel is then a difference between
            // the black shadow and the truth, and the diff below paints it — text as draws
            needsReseed = false
            shadowL.clear(0); shadowR.clear(0)
            java.util.Arrays.fill(unknownL, false)
            java.util.Arrays.fill(unknownR, false)
            touched.addPair(full, full)
            ops.add(DisplayOp.Fill(full, full, 0))
            hints.add(full)
        }
        if (keyframe) {
            needsKeyframe = false
            needsReseed = false
            // the mode-6 seeds BOTH lenses with the SCREEN-PLANE pixels
            // only — every depth plane's area goes up black, and the diff
            // below paints each plane once, per lens, from the truth. Carrying
            // the whole nominal frame instead (4–9.7 KB on a window switch,
            // measured), the same planes would go AGAIN as stereo
            // deltas on top: 7.8–19 KB and 1.1–2.7 s per switch.
            val seed = seedFrame()
            System.arraycopy(seed.pix, 0, shadowL.pix, 0, seed.pix.size)
            System.arraycopy(seed.pix, 0, shadowR.pix, 0, seed.pix.size)
            java.util.Arrays.fill(unknownL, false)
            java.util.Arrays.fill(unknownR, false)
            touched.addPair(full, full)
            val t0 = System.nanoTime()
            val payload = Zl.encodeCfw(Pack.rect(seed, full))
            lastCompressNs += System.nanoTime() - t0; lastCompressN++
            ops.add(DisplayOp.Keyframe(payload))
            // Inside a mode-8 batch every sub-message is length-prefixed with
            // 16 bits (zlib_glue.c: seglen = rd16); only a BARE mode-6 may
            // run to bmp_max. A keyframe past the batch cap ships alone and
            // its follow-ups wait one flush (bundled with them, it would fail
            // on every flush, repeating).
            if (payload.size + 1 > MAX_SUB) {      // + the mode byte the len16 counts
                bareKeyframe = true
                if (payload.size > Geometry.MODE8_MAX)
                    Log.e("comp", "keyframe ${payload.size} B exceeds even the bare cap ${Geometry.MODE8_MAX} — the transport will refuse it loudly")
            }
        } else {
            if (hints.isEmpty() && copies.isEmpty()) return null
            // Replay declared copies on the shadows per lens (§5.12) — the
            // unknown marks move with the pixels.
            for (c in copies) {
                val d = disparityAt(c.dst.alignOut())
                val sub = ++subIds                         // one copy, one sub: its two lens rects share the id
                for (left in booleanArrayOf(true, false)) {
                    val s = c.src.translate(if (left) -d else d, 0)
                    val t = c.dst.translate(if (left) -d else d, 0)
                    copyWithin(if (left) shadowL else shadowR, s, t)
                    moveCells(if (left) unknownL else unknownR, s, t)
                    touched.add(Touched(left, t.clip(), sub))
                    appliedCopies.addLast(AppliedCopy(epoch, left, s.clip(), t.clip()))
                }
                while (appliedCopies.size > COPY_HISTORY) appliedCopies.removeFirst()
                ops.add(DisplayOp.Copy(c.src, c.dst, d))
                hints.add(c.src); hints.add(c.dst)
            }
            // each declared LUT replayed on both shadows (Pack.applyLut, the truth's own function), its rect
            // touched on both lenses (a refusal marks it unknown: [rollback]), then the op; DRAW2 gone since the
            // declaration leaves the hint alone, and the diff sends the mapped truth
            for (lu in luts) {
                hints.add(lu.rect)
                if (!v2) continue
                val n = lu.rect.clip()
                wm.damage.core.gfx.Pack.applyLut(shadowL, n, lu.table)
                wm.damage.core.gfx.Pack.applyLut(shadowR, n, lu.table)
                touched.addPair(n, n)
                ops.add(DisplayOp.Lut(n, n, lu.table))
            }
        }

        // The area the diff scans: every hint, widened by the maximum shift
        // so a lens-space consequence of a nominal change is inside it.
        val area: List<Rect> = if (keyframe) listOf(full)
        else normalize(hints.map { widen(it) })

        var fids = 0
        // the batch's byte budget: every sub-message counts toward
        // the firmware's bmp_max, not only against its own 16-bit length
        var bytes = ops.sumOf { sizeOf(it) } + BATCH_HEADER
        // ...and the batch's COUNT of sub-messages is one byte ([MAX_BATCH_SUBS]): it is
        // budgeted like the fids and the bytes, at every site that appends to `ops` from here on
        // ([subsLeft]). What is in `ops` already — the keyframe, the reseed's fill, the replayed
        // copies — is counted by `ops.size`, and those three sites carry no check of their own: a
        // slide's step declares one or two copies and a canvas's detected move one, so 254 of them
        // in one frame is not expected. Were one ever assembled, the encoder refuses that flush
        // loudly and [rollback] turns its copies into damage, so the next flush carries none.
        var dirtyLeft = false
        if (bareKeyframe) {
            dirtyLeft = true
        } else {
            val t0 = System.nanoTime()
            renderTruth()
            lastTruthNs += System.nanoTime() - t0
            val areaCells = areaCellSet(area)
            val budget = Geometry.rectBudget(1)     // the wide budget
            var iterations = 0
            while (iterations < MAX_ITERATIONS) {
                iterations++
                val dirtyL = dirtyCells(true, area)
                val dirtyR = dirtyCells(false, area)
                if (dirtyL.isEmpty() && dirtyR.isEmpty()) break
                if (fids >= budget || bytes >= batchMax || subsLeft(ops) <= 0) { dirtyLeft = true; break }
                // the first pass partitions toward the PIPELINED budget (§8.2 —
                // "1–3 rects") unless this flush continues budget-limited work,
                // which stays wide until clean; repairs in later passes may
                // push a flush wide as well
                val aim = if (iterations == 1 && !continuing) maxOf(1, rectBudget - fids) else budget - fids
                val planned = planOps(dirtyL, dirtyR, aim, areaCells)
                if (planned.isEmpty()) break
                var exhausted = false
                for (p in planned) {
                    // an earlier op of this pass already brought this rect to the truth on
                    // both lenses — a cached rect grows to its draws' boxes and its shadows take
                    // the truth over all of it, so a second planned rect inside the same string
                    // would grow to the same box and ship the same base and draws again (228 of 3,538
                    // flushes on glass). Nothing to send. BEFORE the fid check: a
                    // rect that needs nothing must not mark the pass exhausted.
                    if (p is Planned.Delta && settled(p.rect, p.d)) continue
                    // a contract-2 seam fill spends no fid, so the fid budget must not stop it:
                    // the blacks are planned LAST (later wins), and stopping them here would
                    // leave the seam strip showing the previous frame for another flush
                    // ...and skipping it must not skip the ones behind it: `planOps` orders the
                    // deltas first, so breaking here would drop every free fill in the same list and
                    // leave the seam strip showing the previous frame for another flush. The frame
                    // is still marked dirty, so the skipped delta is repaired next flush.
                    if (fids >= budget && !(v2 && p is Planned.Black)) { exhausted = true; continue }
                    val before = ops.size
                    fids += emit(p, ops, touched, budget - fids, batchMax - bytes)
                    for (i in before until ops.size) bytes += sizeOf(ops[i])
                    if (ops.size == before) exhausted = true   // refused for bytes or for the batch's count: it waits
                }
                if (exhausted) { dirtyLeft = true; break }
            }
            if (!dirtyLeft && iterations >= MAX_ITERATIONS &&
                (dirtyCells(true, area).isNotEmpty() || dirtyCells(false, area).isNotEmpty())) {
                dirtyLeft = true
            }
        }
        if (dirtyLeft) {
            // whatever did not fit stays dirty: the next flush picks it up
            residual = area.reduce(Rect::union)
            Log.i("comp", "flush carries $fids fids; more dirt remains (${if (keyframe) "keyframe follow-up" else "budget"})")
        }

        if (ops.isEmpty()) {
            if (dirtyLeft) {
                // dirt that no op could carry even into an EMPTY batch would
                // otherwise sit pending forever: say so, and drop it rather
                // than stall the pump in silence
                Log.e("comp", "dirt remains that no op can carry (batch cap $batchMax) — dropped")
                residual = null
            }
            return null
        }
        // v2: a flush whose changed rows are few asks for the partial refresh (mode 24); the
        // rows are the union of every rect it touched on either lens, so the panel shows all of it.
        // Its sub-message is the one [subsLeft] keeps back from every other site.
        if (v2 && !keyframe && ops.isNotEmpty() && ops.none { it is DisplayOp.Keyframe }) {
            var y0 = Int.MAX_VALUE; var y1 = -1
            for (t in touched) { if (t.rect.w <= 0 || t.rect.h <= 0) continue; y0 = minOf(y0, t.rect.y); y1 = maxOf(y1, t.rect.bottom - 1) }
            if (y1 >= y0 && y1 - y0 + 1 <= hintMaxRows) ops.add(DisplayOp.PresentHint(y0, y1))
        }
        val wide = keyframe || dirtyLeft || fids > rectBudget
        return Assembled(ops, epoch, touched, hints, keyframe = keyframe, wide = wide, why = why)
    }

    /**
     * The flush [a] was rejected or lost. Everything it touched on either
     * lens is now UNKNOWN — other flushes may have landed before or after,
     * so no snapshot can be "restored": the cells are marked and
     * will be transmitted again from the truth, with fresh fids (§8.2 rule 1
     * — never retransmit bytes). Copies applied since move the marks along.
     */
    fun rollback(a: Assembled) {
        for (t in a.touched) {
            val unknown = if (t.left) unknownL else unknownR
            // Where are the pixels this flush failed to update NOW? In place
            // (a copy reads its source, it does not clear it) and wherever
            // every later copy carried them. The frontier is COALESCED after
            // each copy (accumulated and re-walked, it would double per
            // copy — a scrolled band reached an OutOfMemoryError in ~20).
            var frontier: List<Rect> = listOf(t.rect)
            for (c in appliedCopies) {
                if (c.left != t.left || c.epoch <= a.epoch) continue
                val carried = ArrayList<Rect>()
                for (r in frontier) {
                    val inSrc = r.intersect(c.src) ?: continue
                    val m = inSrc.translate(c.dst.x - c.src.x, c.dst.y - c.src.y).clip()
                    if (m.w > 0 && m.h > 0) carried.add(m)
                }
                if (carried.isNotEmpty()) frontier = normalize(frontier + carried)
            }
            for (r in frontier) {
                markUnknown(unknown, r)
                if (r != t.rect) pendingDamage.add(widen(r))
            }
        }
        for (h in a.hints) pendingDamage.add(h)
        for (op in a.ops) when (op) {
            is DisplayOp.Delta -> pendingDamage.add(op.box)
            is DisplayOp.StereoPair -> { pendingDamage.add(widen(op.left)); pendingDamage.add(widen(op.right)) }
            is DisplayOp.Copy -> { pendingDamage.add(op.src); pendingDamage.add(op.dst) }
            is DisplayOp.CopyPair -> {
                pendingDamage.add(widen(op.srcL)); pendingDamage.add(widen(op.dstL))
                pendingDamage.add(widen(op.srcR)); pendingDamage.add(widen(op.dstR))
            }
            // contract 2: a fill's rects; the draws' boxes ride the flush's touched rects above
            is DisplayOp.Fill -> { pendingDamage.add(widen(op.left)); pendingDamage.add(widen(op.right)) }
            // the dim's lens rects come back from the truth (still mapped while the popover is up)
            is DisplayOp.Lut -> { pendingDamage.add(widen(op.left)); pendingDamage.add(widen(op.right)) }
            is DisplayOp.DrawText2, is DisplayOp.DrawImage2, is DisplayOp.Clip, is DisplayOp.PresentHint, is DisplayOp.CacheWrite2 -> {}
            is DisplayOp.Keyframe -> {}
            // a cached draw's pixels lie inside the clear delta before it
            is DisplayOp.DrawText, is DisplayOp.DrawImage, is DisplayOp.CacheWrite -> {}
        }
        if (a.keyframe) {
            if (!needsKeyframe && !needsReseed) wholeWhy = "its keyframe's flush failed (${a.why ?: "unnamed"})"
            needsKeyframe = true
        }
        epoch++
    }

    /** What the compositor believes a lens shows — test/selfcheck oracle
     *  against the simulator's own panels. */
    internal fun expectedLens(left: Boolean): Gray8 = if (left) shadowL else shadowR

    /** [paint] changes what the compositor believes each lens shows, with no flush — for
     *  pixels the glasses wrote into their own shadow (a motion program's END, written at its PLAY), so belief
     *  follows the glass. The truth is untouched: the next damage over those pixels repaints them from the truth. */
    internal fun paintBelief(paint: (left: Boolean, belief: Gray8) -> Unit) {
        paint(true, shadowL)
        paint(false, shadowR)
    }

    // ------------------------------------------------------------------ truth
    /** Render the per-lens truth of `composed` under the plane map. */
    private fun renderTruth() {
        System.arraycopy(composed.pix, 0, truthL.pix, 0, composed.pix.size)
        System.arraycopy(composed.pix, 0, truthR.pix, 0, composed.pix.size)
        java.util.Arrays.fill(ownerL, OWNER_REMAINDER)
        java.util.Arrays.fill(ownerR, OWNER_REMAINDER)
        val full = Rect(0, 0, width, height)
        // every region vacates its nominal area: what nothing re-covers is seam
        for (p in planes) {
            truthL.fillRect(p.rect, 0); truthR.fillRect(p.rect, 0)
            fillOwner(ownerL, p.rect, OWNER_SEAM); fillOwner(ownerR, p.rect, OWNER_SEAM)
        }
        val all = splitByPlanes(full).filter { inRegion(it) }.map { Piece(it, disparityAt(it)) }
        pieces = all.sortedByDescending { it.d }          // far first, nearest last
        for ((i, piece) in pieces.withIndex()) {
            paintShifted(truthL, ownerL, piece.rect, -piece.d, i.toShort())
            paintShifted(truthR, ownerR, piece.rect, piece.d, i.toShort())
        }
    }

    /** What the lens will show of [composed] under the plane map now — [renderTruth]'s picture, drawn into a buffer of its
     *  own: the diff's truth stays the last assembled one. */
    internal fun arrivingLens(left: Boolean): Gray8 {
        val out = Gray8(width, height).also { composed.pix.copyInto(it.pix) }
        for (p in planes) out.fillRect(p.rect, 0)
        for (r in splitByPlanes(Rect(0, 0, width, height)).filter { inRegion(it) }.sortedByDescending { disparityAt(it) }) {
            val dx = if (left) -disparityAt(r) else disparityAt(r)
            val x0 = maxOf(0, r.x + dx); val x1 = minOf(width, r.right + dx)
            if (x1 > x0) for (y in r.y until r.bottom) composed.pix.copyInto(out.pix, y * width + x0, y * width + x0 - dx, y * width + x1 - dx)
        }
        return out
    }

    private fun paintShifted(dst: Gray8, owner: ShortArray, r: Rect, dx: Int, id: Short) {
        val x0 = maxOf(0, r.x + dx); val x1 = minOf(width, r.right + dx)
        if (x1 <= x0) return
        for (y in r.y until r.bottom) {
            val srcOff = y * width + (x0 - dx)
            val dstOff = y * width + x0
            System.arraycopy(composed.pix, srcOff, dst.pix, dstOff, x1 - x0)
            java.util.Arrays.fill(owner, dstOff, dstOff + (x1 - x0), id)
        }
    }

    private fun fillOwner(owner: ShortArray, r: Rect, id: Short) {
        for (y in r.y until r.bottom) java.util.Arrays.fill(owner, y * width + r.x, y * width + r.right, id)
    }

    // ------------------------------------------------------------------ diff
    /** Dirty grid cells (4x2, the damage grid) of one lens within [area]:
     *  cell index -> owner of its truth. A cell is dirty when its glass
     *  content is unknown, or when shadow and truth differ. Cells never mix
     *  owners: regions and shifts are grid-aligned by construction. */
    private fun dirtyCells(left: Boolean, area: List<Rect>): HashMap<Int, Short> {
        val shadow = if (left) shadowL else shadowR
        val truth = if (left) truthL else truthR
        val owner = if (left) ownerL else ownerR
        val unknown = if (left) unknownL else unknownR
        val out = HashMap<Int, Short>()
        // a scan that visits every cell of the area and asks the result map
        // whether it has seen it — a boxed hash lookup per cell, ~31k cells
        // per lens per iteration for a content-sized hint, on the phone's
        // loop — puts the diff and plan at half the phone's CPU per flush
        // (measured). This scan runs the two pixel rows of each cell-row as
        // ONE tight mismatch loop over the raw arrays and touches the map
        // only for cells that differ. Same cells, same owners —
        // `DirtyCellsTest` pins it against a per-cell reference loop.
        val sp = shadow.pix; val tp = truth.pix
        for (a in area) {
            val cx0 = a.x / CW; val cx1 = (a.right + CW - 1) / CW
            val cy0 = a.y / CH; val cy1 = (a.bottom + CH - 1) / CH
            if (cx1 <= cx0) continue
            for (cy in cy0 until cy1) {
                val rowBase = cy * cellsW
                val py = cy * CH
                for (cx in cx0 until cx1) {
                    val idx = rowBase + cx
                    if (unknown[idx] && !out.containsKey(idx)) out[idx] = owner[py * width + cx * CW]
                }
                for (r in 0 until CH) {
                    val off = (py + r) * width
                    val end = off + cx1 * CW
                    var i = off + cx0 * CW
                    while (i < end) {
                        while (i < end && sp[i] == tp[i]) i++
                        if (i >= end) break
                        val cx = (i - off) / CW
                        val idx = rowBase + cx
                        if (!out.containsKey(idx)) out[idx] = owner[py * width + cx * CW]
                        i = off + (cx + 1) * CW
                    }
                }
            }
        }
        // [assembleWithEnds]: a cell meeting a riding COMMIT's areas is held back from this assemble
        val hold = if (left) holdL else holdR
        if (hold.isNotEmpty()) out.keys.removeIf { idx -> val c = Rect((idx % cellsW) * CW, (idx / cellsW) * CH, CW, CH); hold.any { it.overlaps(c) } }
        return out
    }

    /** Test access to the diff scan against its reference (`DirtyCellsTest`). */
    internal fun dirtyCellsForTest(left: Boolean, area: List<Rect>): Map<Int, Short> = dirtyCells(left, area)
    internal fun shadowForTest(left: Boolean): Gray8 = if (left) shadowL else shadowR
    internal fun truthForTest(left: Boolean): Gray8 = if (left) truthL else truthR
    internal fun ownerForTest(left: Boolean): ShortArray = if (left) ownerL else ownerR
    internal fun unknownForTest(left: Boolean): BooleanArray = if (left) unknownL else unknownR
    internal val cellsWForTest: Int get() = cellsW

    private sealed class Planned {
        class Delta(val rect: Rect, val d: Int, val owner: Short) : Planned()
        class Black(val l: Rect, val r: Rect) : Planned()
    }

    /** The grid cells [area] covers, with dirtyCells' exact rounding — the
     *  set seamStrips is bounded by. */
    private fun areaCellSet(area: List<Rect>): java.util.BitSet {
        val set = java.util.BitSet(cellsW * cellsH)
        for (a in area) {
            val cx0 = a.x / CW; val cx1 = (a.right + CW - 1) / CW
            val cy0 = a.y / CH; val cy1 = (a.bottom + CH - 1) / CH
            for (cy in cy0 until cy1) for (cx in cx0 until cx1) set.set(cy * cellsW + cx)
        }
        return set
    }

    /** Turn dirty cells into planned ops, partitioned toward [aim] rects and
     *  later-wins ordered: the remainder base first, far pieces, plane-0
     *  regions, near pieces, then seam blacks. */
    private fun planOps(dirtyL: Map<Int, Short>, dirtyR: Map<Int, Short>, aim: Int,
                        inArea: java.util.BitSet): List<Planned> {
        val deltas = LinkedHashMap<Pair<Rect, Int>, Planned.Delta>()
        val blacksL = ArrayList<Rect>()
        val blacksR = ArrayList<Rect>()
        for (left in booleanArrayOf(true, false)) {
            val dirty = if (left) dirtyL else dirtyR
            val byOwner = HashMap<Short, ArrayList<Int>>()
            for ((idx, own) in dirty) byOwner.getOrPut(own) { ArrayList() }.add(idx)
            for ((own, cells) in byOwner) {
                when {
                    own == OWNER_SEAM -> (if (left) blacksL else blacksR).addAll(seamStrips(left, cells, inArea))
                    // coarsen() unions by row bands and knows nothing about the
                    // plane map, so a coarsened REMAINDER rect can span a plane
                    // region — and a d=0 delta over it paints that region's
                    // pixels un-shifted on both lenses, outside the scanned
                    // area, with belief and glass agreeing on the wrong thing
                    // Keep only the plane-0 pieces.
                    own == OWNER_REMAINDER -> for (r in coarsen(rectsOf(cells), COARSE_MAX, left)) {
                        for (piece in remainderPieces(r)) {
                            deltas.getOrPut(piece to 0) { Planned.Delta(piece, 0, own) }
                        }
                    }
                    else -> {
                        val piece = pieces[own.toInt()]
                        val shift = if (left) piece.d else -piece.d
                        for (r in coarsen(rectsOf(cells), COARSE_MAX, left)) {
                            val nominal = r.translate(shift, 0).intersect(piece.rect) ?: continue
                            deltas.getOrPut(nominal to piece.d) { Planned.Delta(nominal, piece.d, own) }
                        }
                    }
                }
            }
        }
        val blacks = pairBlacks(dedupe(blacksL), dedupe(blacksR))
        // seam pairs are few (whole strips); the deltas get the rest of the
        // aim, but never less than two — one rect per plane-0 half beside a
        // box is the minimum that does not force a merge ACROSS the box.
        // On contract 2 a black box is a mode-21 fill: no fid, so it takes nothing from the aim
        // (charging it would merge the content deltas of every
        // seam-making gesture one rect harder and leave a fid unspent: measured, five small spots
        // plus a plane move went 60 B in five rects on a clean frame and 494 B in four with the
        // seam, the three bottom spots banded into one 620-wide strip)
        val merged = partition(deltas.values.toList(), maxOf(2, aim - (if (v2) 0 else blacks.size)))
        val out = ArrayList<Planned>(merged.size + blacks.size)
        out.addAll(merged.sortedWith(compareBy({ if (it.owner == OWNER_REMAINDER) 0 else 1 }, { -it.d })))
        out.addAll(blacks)
        return out
    }

    /** A dirty seam cell stands for its strip: the maximal rectangle of
     *  seam-owned cells around it WITHIN THE SCANNED AREA. Painting black over
     *  cells that are already black is a no-op on the glass, and the strip is
     *  one pair instead of a dozen (cell-granular seams starve the
     *  budget). The in-area bound is correctness, not economy
     *  (`L2ProbeTest`): pairBlacks' unpaired fallback paints the
     *  SAME rect on the OPPOSITE lens, where it may cover lit content — safe
     *  only because the same flush's repair loop rescans it, and that loop
     *  sees `area` and nothing else. A strip that left the area would put real
     *  black over the other lens's content with no repair path, forever. */
    private fun seamStrips(left: Boolean, cells: List<Int>, inArea: java.util.BitSet): List<Rect> {
        val owner = if (left) ownerL else ownerR
        fun seam(cx: Int, cy: Int): Boolean =
            cx in 0 until cellsW && cy in 0 until cellsH && inArea.get(cy * cellsW + cx) &&
                owner[cy * CH * width + cx * CW] == OWNER_SEAM
        val out = LinkedHashSet<Rect>()
        val covered = HashSet<Int>()
        for (idx in cells) {
            if (idx in covered) continue
            val cy = idx / cellsW; val cx = idx % cellsW
            var x0 = cx; while (seam(x0 - 1, cy)) x0--
            var x1 = cx; while (seam(x1 + 1, cy)) x1++
            fun rowIsSeam(y: Int): Boolean { for (x in x0..x1) if (!seam(x, y)) return false; return true }
            var y0 = cy; while (rowIsSeam(y0 - 1)) y0--
            var y1 = cy; while (rowIsSeam(y1 + 1)) y1++
            for (y in y0..y1) for (x in x0..x1) covered.add(y * cellsW + x)
            out.add(Rect(x0 * CW, y0 * CH, (x1 - x0 + 1) * CW, (y1 - y0 + 1) * CH))
        }
        return out.toList()
    }

    private fun dedupe(rects: List<Rect>): List<Rect> = rects.distinct()

    /** The plane-0 parts of [r] — the whole rect when it touches no region.
     *  Every REMAINDER delta ships at d=0, so it may hold no region's pixels. */
    private fun remainderPieces(r: Rect): List<Rect> =
        if (planes.none { it.rect.overlaps(r) }) listOf(r)
        else splitByPlanes(r).filter { !inRegion(it) }

    /**
     * §5.1/§8.2: merge planned deltas toward [target] rects — within an
     * owner piece first (a union inside the piece is always correct), then
     * across pieces of the same disparity, but NEVER across a pixel of a
     * different plane (a merged delta spanning a nearer box would paint
     * the box's pixels at the wrong shift on every flush, forever). Least area
     * growth first; a final priced pass merges neighbours whose compressed
     * union is cheaper than the sum.
     */
    private fun partition(deltas: List<Planned.Delta>, target: Int): List<Planned.Delta> {
        if (deltas.size <= target) return price(deltas)
        val groups = LinkedHashMap<Short, ArrayList<Rect>>()
        val dOf = HashMap<Short, Int>()
        for (p in deltas) { groups.getOrPut(p.owner) { ArrayList() }.add(p.rect); dOf[p.owner] = p.d }
        // 1. within owners, the globally cheapest merge first. A piece is ONE
        //    plane and every one of its rects lies inside piece.rect, so any
        //    union of them is safe. The REMAINDER is not a rectangle: two
        //    gutter rects on either side of a box merge into a full-width
        //    delta that carries the box's pixels at d=0
        //    — it gets the same predicate step 2 and price() already use.
        //    🔴 A PROPORTIONAL share of the target for each owner would
        //    starve a plane with few rects beside a plane with many:
        //    the status bar's input echo in eleven glyph-sized pieces left
        //    the content plane a share of ONE, and its scrollbar thumb was
        //    unioned with a scroll strip at the far end of the band into the
        //    whole band — 1,590 B for 24 B of change (the
        //    first document notch after a window opens). Picking the least
        //    area growth across every owner's pairs merges the echo's pieces
        //    long before it would ever pay that.
        var total = deltas.size
        val okOf: (Short) -> (Rect) -> Boolean = { own ->
            if (own == OWNER_REMAINDER) { u -> planes.none { it.rect.overlaps(u) } } else { _ -> true }
        }
        while (total > target) {
            var bo: Short = 0; var bi = -1; var bj = -1; var best = Long.MAX_VALUE
            for ((own, rects) in groups) {
                val ok = okOf(own)
                for (i in rects.indices) for (j in i + 1 until rects.size) {
                    val u = rects[i].union(rects[j])
                    val grow = u.area.toLong() - rects[i].area - rects[j].area
                    if (grow < best && ok(u) && keepsOut(rects[i], rects[j], u, dOf.getValue(own))) { best = grow; bo = own; bi = i; bj = j }
                }
            }
            if (bi < 0) break                    // nothing left that may merge within an owner
            val rects = groups.getValue(bo)
            val u = rects[bi].union(rects[bj])
            rects.removeAt(bj); rects.removeAt(bi); rects.add(u)
            total--
        }
        val out = ArrayList<Planned.Delta>()
        for ((own, rects) in groups) for (r in rects) out.add(Planned.Delta(r, dOf.getValue(own), own))
        if (out.size <= target) return price(out)
        // 2. across owners of one disparity — only where the union holds no
        //    other plane's pixels
        val byD = LinkedHashMap<Int, ArrayList<Planned.Delta>>()
        for (p in out) byD.getOrPut(p.d) { ArrayList() }.add(p)
        total = out.size
        val result = ArrayList<Planned.Delta>()
        for ((d, list) in byD) {
            val share = maxOf(1, (target.toLong() * list.size / total).toInt())
            if (list.size <= share) { result.addAll(list); continue }
            val remainder = list.filter { it.owner == OWNER_REMAINDER }
            val inPieces = list.filter { it.owner != OWNER_REMAINDER }
            for (r in mergeToBudget(inPieces.map { it.rect }, maxOf(1, share - minOf(1, remainder.size))) { a, b, u -> samePlane(u, d) && keepsOut(a, b, u, d) })
                result.add(Planned.Delta(r, d, OWNER_MIXED))
            for (r in mergeToBudget(remainder.map { it.rect }, 1) { a, b, u -> planes.none { it.rect.overlaps(u) } && keepsOut(a, b, u, 0) })
                result.add(Planned.Delta(r, 0, OWNER_REMAINDER))
        }
        return price(result)
    }

    /** True when every plane piece of [u] renders at [d] — the union paints
     *  no pixel at a shift that is not its own. */
    private fun samePlane(u: Rect, d: Int): Boolean =
        splitByPlanes(u).all { inRegion(it) && disparityAt(it) == d }

    /** §5.1: merge neighbouring rects of one disparity while the compressed
     *  union costs no more than the parts (each mode-3 sub-message carries a
     *  15-byte header of its own). Bounded: the list is already small. */
    private fun price(deltas: List<Planned.Delta>): List<Planned.Delta> {
        if (deltas.size < 2 || deltas.size > PRICE_MAX) return deltas
        val out = deltas.toMutableList()
        var merged = true
        while (merged && out.size >= 2) {
            merged = false
            outer@ for (i in out.indices) for (j in i + 1 until out.size) {
                val a = out[i]; val b = out[j]
                if (a.d != b.d) continue
                val u = a.rect.union(b.rect)
                val ok = if (a.owner == OWNER_REMAINDER || b.owner == OWNER_REMAINDER)
                    planes.none { it.rect.overlaps(u) } else samePlane(u, a.d)
                if (!ok || !keepsOut(a.rect, b.rect, u, a.d)) continue
                val cu = compress(u).size + SUB_HEADER
                val cab = compress(a.rect).size + compress(b.rect).size + 2 * SUB_HEADER
                if (cu <= cab) {
                    out.removeAt(j); out.removeAt(i)
                    out.add(Planned.Delta(u, a.d, if (a.owner == b.owner) a.owner else OWNER_MIXED))
                    merged = true
                    break@outer
                }
            }
        }
        return out
    }

    /** Least-area-growth pairwise merging down to [budget], skipping pairs
     *  [ok] refuses. Called on lists already coarsened to a small n. */
    private fun mergeToBudget(rects: List<Rect>, budget: Int, ok: (Rect, Rect, Rect) -> Boolean): List<Rect> {
        val out = rects.toMutableList()
        while (out.size > budget && out.size > 1) {
            var bi = -1; var bj = -1; var best = Long.MAX_VALUE
            for (i in out.indices) for (j in i + 1 until out.size) {
                val u = out[i].union(out[j])
                val grow = u.area.toLong() - out[i].area - out[j].area
                if (grow < best && ok(out[i], out[j], u)) { best = grow; bi = i; bj = j }
            }
            if (bi < 0) break                    // nothing left that may merge
            val u = out[bi].union(out[bj])
            out.removeAt(bj); out.removeAt(bi)
            out.add(u)
        }
        return out
    }

    /** Cheap pre-merge for the O(n²)-per-step merger: union rects by
     *  doubling row bands until at most [maxN] remain (hundreds of
     *  text-run rects would make assembly cubic — seconds on the shell loop). Never over a held lane of this lens —
     *  a band's rects are united by the side of each lane they lie on. */
    private fun coarsen(rects: List<Rect>, maxN: Int, left: Boolean): List<Rect> {
        val lanes = laneNow.map { if (left) it.first else it.second }
        fun sides(r: Rect) = lanes.map { h -> when { r.bottom <= h.y -> 0; r.y >= h.bottom -> 1; r.right <= h.x -> 2; else -> 3 } }
        var cur = rects
        var band = CH * 4
        while (cur.size > maxN && band <= height * 2) {
            cur = cur.groupBy { it.y / band to sides(it) }.values.map { g -> g.reduce(Rect::union) }
            band *= 2
        }
        return cur
    }

    /** Black seam rects come in mirrored L/R pairs almost always; pair equal
     *  sizes, and give a leftover a same-size box the other lens shows black
     *  in both truth and shadow (a no-op there) — failing that, the same box.
     *  That fallback paints real black over the other lens's content, and is
     *  sound ONLY because every strip lies inside the scanned area (the
     *  seamStrips bound), so the repair loop re-diffs it — usually within the
     *  SAME batch, so the glass never shows the intermediate black. Under
     *  exact fid/byte exhaustion the repair can ride the NEXT flush instead
     *  (`residual` carries the area): one ~60 ms transient, never permanence
     *  (do not build on "always same-batch"). */
    private fun pairBlacks(l: List<Rect>, r: List<Rect>): List<Planned.Black> {
        val out = ArrayList<Planned.Black>()
        val restL = ArrayDeque(l)
        val restR = ArrayList(r)
        while (restL.isNotEmpty()) {
            val a = restL.removeFirst()
            val exact = restR.indexOfFirst { it.w == a.w && it.h == a.h && it.y == a.y }
            val bi = if (exact >= 0) exact else restR.indexOfFirst { it.h == a.h && it.y == a.y }
            if (bi >= 0) {
                val b = restR.removeAt(bi)
                if (b.w == a.w) {
                    out.add(Planned.Black(a, b))
                } else {
                    // same rows, different widths: pair the common width, requeue the rest
                    val w = minOf(a.w, b.w)
                    out.add(Planned.Black(Rect(a.x, a.y, w, a.h), Rect(b.x, b.y, w, b.h)))
                    if (a.w > w) restL.addFirst(Rect(a.x + w, a.y, a.w - w, a.h))
                    if (b.w > w) restR.add(Rect(b.x + w, b.y, b.w - w, b.h))
                }
                continue
            }
            out.add(Planned.Black(a, noOpBlackBox(false, a) ?: a))
        }
        for (b in restR) out.add(Planned.Black(noOpBlackBox(true, b) ?: b, b))
        return out
    }

    /** A box of [like]'s size on the given lens where truth AND shadow are
     *  already black — painting black there changes nothing. */
    private fun noOpBlackBox(left: Boolean, like: Rect): Rect? {
        val truth = if (left) truthL else truthR
        val shadow = if (left) shadowL else shadowR
        var x = 0
        while (x + like.w <= width) {
            val c = Rect(x, like.y, like.w, like.h)
            if (isBlack(truth, c) && isBlack(shadow, c)) return c
            x += Geometry.X_STEP
        }
        return null
    }

    private fun isBlack(g: Gray8, r: Rect): Boolean {
        for (y in r.y until r.bottom) {
            val off = y * width
            for (x in r.x until r.right) if (g.pix[off + x] != 0.toByte()) return false
        }
        return true
    }

    /** Greedy row-run rectangles over a set of grid cells. */
    private fun rectsOf(cells: List<Int>): List<Rect> {
        val set = HashSet(cells)
        val used = HashSet<Int>()
        val out = ArrayList<Rect>()
        for (idx in cells.sorted()) {
            if (idx in used) continue
            val cy = idx / cellsW; val cx = idx % cellsW
            var run = 0
            while (cx + run < cellsW && (idx + run) in set && (idx + run) !in used) run++
            var rows = 1
            while (cy + rows < cellsH) {
                val base = (cy + rows) * cellsW + cx
                var ok = true
                for (k in 0 until run) if (!((base + k) in set) || (base + k) in used) { ok = false; break }
                if (!ok) break
                rows++
            }
            for (ry in 0 until rows) for (k in 0 until run) used.add((cy + ry) * cellsW + cx + k)
            out.add(Rect(cx * CW, cy * CH, run * CW, rows * CH))
        }
        return out
    }

    // ------------------------------------------------------------------ shadows
    /** Emit one planned op: compress now (only what actually ships is
     *  priced), split a delta whose payload would not fit a mode-8
     *  sub-message, paint it into both shadows, clear the unknown
     *  marks it covers. Returns the fids consumed (0 when [fidsLeft] is 0). */
    private fun emit(p: Planned, ops: ArrayList<DisplayOp>, touched: ArrayList<Touched>, fidsLeft: Int, bytesLeft: Int): Int = when (p) {
        is Planned.Delta -> emitDelta(p.rect, p.d, ops, touched, fidsLeft, bytesLeft)
        is Planned.Black -> {
            if (v2) {
                // contract 2: a black box is a mode-21 fill per lens — no fid, no zlib, 18 bytes
                if (18 + SUB_HEADER > bytesLeft || subsLeft(ops) <= 0) 0 else {
                    shadowL.fillRect(p.l, 0)
                    shadowR.fillRect(p.r, 0)
                    markKnown(unknownL, p.l); markKnown(unknownR, p.r)
                    touched.addPair(p.l, p.r)
                    ops.add(DisplayOp.Fill(p.l, p.r, 0))
                    0
                }
            } else {
                val payload = black(p.l.w, p.l.h)
                if (fidsLeft <= 0 || payload.size + SUB_HEADER > bytesLeft || subsLeft(ops) <= 0) 0 else {
                    shadowL.fillRect(p.l, 0)
                    shadowR.fillRect(p.r, 0)
                    markKnown(unknownL, p.l); markKnown(unknownR, p.r)
                    touched.addPair(p.l, p.r)
                    ops.add(DisplayOp.StereoPair(p.l, p.r, payload))
                    1
                }
            }
        }
    }

    /** Conservative wire size of a sub-message (the real headers are smaller:
     *  keyframe 1 B, plain delta 7 B, stereo 11 B, stereo copy 33 B). This is the BATCH BUDGET's
     *  allowance, and it over-counts draws most: every draw is charged [SUB_HEADER] on top of its
     *  own header, so a one-character per-lens draw counts 27 B and costs 14 on the wire. Safe
     *  for a budget (it can only refuse early). Not a price: the one place two ways of sending a
     *  rect are compared (the `dearer` guard in the cached path) uses [wireSize]. */
    private fun sizeOf(op: DisplayOp): Int = SUB_HEADER + when (op) {
        is DisplayOp.Keyframe -> op.payload.size
        is DisplayOp.Delta -> op.payload.size
        is DisplayOp.StereoPair -> op.payload.size
        is DisplayOp.Copy -> 35
        is DisplayOp.CopyPair -> 35
        is DisplayOp.DrawText -> 9 + op.text.size
        is DisplayOp.DrawImage -> 8
        is DisplayOp.CacheWrite -> op.payload.size
        is DisplayOp.DrawText2 -> 11 + op.text.size
        is DisplayOp.DrawImage2 -> 10
        is DisplayOp.Fill -> 18
        is DisplayOp.Lut -> 25
        is DisplayOp.Clip -> 17
        is DisplayOp.PresentHint -> 5
        is DisplayOp.CacheWrite2 -> op.payload.size
    }

    /**
     * Exact bytes inside a mode-8 batch, for the one comparison that is a price (the `dearer` guard
     * of the cached path): each sub-message as `CfwModes` builds it plus the 2 B length `batch`
     * writes before it. Lineage, `wire/CfwModes.kt`: `drawCachedText` (mode 14) 9 + n, `drawImage`
     * (13) 8, `drawText2` (18) 9 + n and `drawText2Pair` 11 + n, `drawImage2` (17) 8 and
     * `drawImage2Pair` 10, `delta` (3) 7 + payload and `deltaStereo` 11 + payload, `copyStereo` (9) 33.
     */
    private fun wireSize(op: DisplayOp): Int = 2 + when (op) {
        is DisplayOp.DrawText -> 9 + op.text.size
        is DisplayOp.DrawImage -> 8
        is DisplayOp.DrawText2 -> (if (op.xL == op.xR) 9 else 11) + op.text.size
        is DisplayOp.DrawImage2 -> if (op.xL == op.xR) 8 else 10
        else -> throw LintError("wireSize: ${op::class.simpleName} is not a cached draw")
    }

    /** A mode-3 delta of [payload] bytes at disparity [d], in a batch (see [wireSize]). */
    private fun deltaBytes(payload: Int, d: Int): Int = 2 + (if (d == 0) 7 else 11) + payload

    /** What the pixel path sends for [planned] at disparity [d]: one delta of its composed pixels
     *  (`emitDeltaPlain`; the payload is memoised, so when the answer is "pixels" the rect is not
     *  compressed twice). */
    private fun pixelBytes(planned: Rect, d: Int): Int = deltaBytes(compress(planned).size, d)

    /** The recording rasterizer whose frame the next assemble may ship as
     *  cached draws; null = every rect is pixels. Set by the shell
     *  once the atlas is on the glasses, cleared when it is not. */
    @Volatile var cachedText: CachedText? = null

    /**
     * Ship [rect] as ONE clear plus cached draws when the frame's
     * recorded draws reproduce its pixels exactly — on ANY plane. A cached
     * draw is flat (modes 13/14 ignore the lens bit, `zlib_glue.c`), so a
     * rect on a depth plane goes out as: a flat clear of the rect widened by
     * the disparity on both sides, the draws at their nominal x, then ONE
     * stereo copy (mode 9, per-lens rects) that slides each lens's copy to
     * its own x — what a copy leaves behind is what the base delta put
     * there, and the firmware's copy is overlap-safe (`draw.c`
     * rect_copy_4bpp). The "clear" is the BASE: the composed pixels over the
     * widened rect with every pixel a draw writes black (with every draw's
     * whole box black, a rule under a title or a lit cell under a character
     * would fail the proof), so whatever in the rect is not a
     * draw's own ink rides that one delta and only the text is drawn. A
     * TRANSPARENT draw skips source level 0 and overwrites otherwise, image
     * and string alike (`~/damage-cfw/patches/damage_draw.c`, modeled by
     * `GlassFirmwareSim` and [CachedText.blit]), so base + draws is the
     * composed rect wherever the draws are the last thing painted there. The
     * rect grows to the glyph boxes of every draw it touches (a draw cannot
     * be clipped; sending the whole box is sending the truth), except a draw
     * whose box would take in more of a nearer plane's lens boxes ([grow]):
     * that one is not listed and its ink rides the base. The proof is
     * in LENS space: the firmware's result is built here for each lens and
     * compared byte for byte with that lens's truth over the widened rect —
     * something painted over the text after it was drawn, a neighbouring
     * plane's pixels, a font the glasses no longer hold, anything else, and
     * the caller ships pixels. A rect that proves and whose base carries lit
     * pixels where a whole-box base is black ([inked]) is PRICED against the pixels it replaces
     * and ships as draws only when that is no larger (`dearer`). Returns the
     * fids spent (the clear's one), or null when the pixel path applies.
     */
    private fun emitCached(rect: Rect, d: Int, ops: ArrayList<DisplayOp>, touched: ArrayList<Touched>, fidsLeft: Int, bytesLeft: Int): Int? {
        lastMiss = null; lastMissCounted = false
        // contract 2: a v2 atlas draws per lens — no widening, no copy, no retry on the context. An
        // atlas of the other contract than the session's (between a lease lost and the rebuild) is
        // not drawn from at all: its offsets and modes are the wrong ones for what answers
        val src0 = cachedText ?: return null
        // ONE read of the volatile, passed down: deciding `v2` on one read and drawing from
        // another would put 4-byte-unit offsets on the wire against a v1 layout whose offsets are bytes
        val atlas = src0.atlas ?: return null
        if (atlas.v2 != v2) return miss("contract")
        if (atlas.v2) return emitCachedV2(rect, d, ops, touched, fidsLeft, bytesLeft, src0, atlas)
        emitCachedAt(rect, d, ops, touched, fidsLeft, bytesLeft, src0, atlas)?.let { return it }
        // A depth-plane rect whose proof failed on its CONTEXT — the copy
        // leaves |d| columns on each far side that must already be right, so
        // the 2|d| columns beside the text have to be shift-invariant (black,
        // a rule), and at Depth 16 the Reader's rail 20 px past a line's end
        // fails every page (measured on glass: fills of 2.4–4.2 KB where draws
        // would do). Retried once at the row's full width inside its region:
        // the rail rides the base delta, the margins are the black inset.
        // Either word of a failed proof ([proofMiss]) retries. The retry is the same
        // PLANNED rect's second attempt: it un-counts the first attempt's
        // word (when that attempt counted one — a box already known to fail
        // counts nothing, [failedProofs]) and is priced against the pixels of
        // the rect the caller asked for, not of the widened one.
        val first = lastMiss
        if (d != 0 && (first == "proof" || first == "two-planes")) {
            val region = planes.asReversed().firstOrNull { it.rect.contains(rect) && it.disparity == d } ?: return null
            val wide = Rect(region.rect.x, rect.y, region.rect.w, rect.h).alignOut()
            if (wide != rect && region.rect.contains(wide)) {
                if (lastMissCounted) cacheMiss[first] = (cacheMiss[first] ?: 1) - 1
                emitCachedAt(wide, d, ops, touched, fidsLeft, bytesLeft, src0, atlas, planned = rect)?.let { cacheHitsWidened++; return it }
            }
        }
        return null
    }

    /** The last refusal's reason (the retry above reads it), and whether that refusal was counted
     *  in [cacheMiss] — a box in [failedProofs] answers with its word and counts nothing. */
    private var lastMiss: String? = null
    private var lastMissCounted = false
    /** Rects that shipped as draws only after the full-width retry. */
    var cacheHitsWidened = 0
        private set

    /** A cached rect's box and what ships in it: [r] the planned rect grown over the records that meet it, [draws] and
     *  [images] the records listed (each inside [r]); [stopped] when a record that meets [r] is not listed ([grow]). */
    private class Grown(val r: Rect, val draws: List<TextDraw>, val images: List<ImageDraw>, val stopped: Boolean)

    /**
     * [rect] at disparity [d] grown over every record that meets it until it holds them whole, except that the box never
     * takes in more of a NEARER plane's lens boxes than [rect]'s own lens boxes already hold: the truth paints the nearest
     * piece last ([renderTruth]), so there each lens holds that plane's pixels, not the box's. A record whose union would
     * reach there is not taken; one that still meets the box crosses its edge, so it is left out of the list and its ink
     * inside the box stays in the base (`composed`). Nor is a record listed that a left-out record painted after it
     * overlaps: its draw would land on top of ink the truth paints over it. That runs to a fixed point, since a record
     * left out this way can overlap an earlier listed one in turn; the recorder keeps texts and icons in two lists, so
     * between a text and an icon the order is not known and any overlap counts. A box the rule stopped ships as draws only
     * where base + draws cost no more than its planned rect's pixels; elsewhere it goes as those pixels. Null after the
     * miss: `no-draws` (no record left to list), `growing` (still growing after four passes).
     */
    private fun grow(rect: Rect, d: Int, all: List<TextDraw>, allImages: List<ImageDraw>): Grown? {
        // a box at d meets a nearer piece's left-lens box (its rect at -p.d) where the box meets the piece's rect shifted
        // by d - p.d, and its right-lens box (at +p.d) where it meets the piece's rect shifted by p.d - d
        val nearer = pieces.filter { it.d < d }.flatMap { listOf(it.rect.translate(d - it.d, 0), it.rect.translate(it.d - d, 0)) }
        val held = nearer.map { rect.intersect(it) }
        fun takesNearer(u: Rect) = nearer.indices.any { u.intersect(nearer[it]) != held[it] }
        var r = rect
        for (pass in 0 until 4) {
            // indices into [all] and [allImages], each list in record (paint) order
            val listed = ArrayList<Int>(); val listedIm = ArrayList<Int>()
            val out = ArrayList<Int>(); val outIm = ArrayList<Int>()
            var u = r
            for ((i, dr) in all.withIndex()) if (dr.rect.overlaps(r)) {
                val g = u.union(dr.rect).alignOut()
                if (takesNearer(g)) out.add(i) else { u = g; listed.add(i) }
            }
            for ((i, im) in allImages.withIndex()) if (im.rect.overlaps(r)) {
                val g = u.union(im.rect).alignOut()
                if (takesNearer(g)) outIm.add(i) else { u = g; listedIm.add(i) }
            }
            if (u != r) { r = u; continue }
            do {
                var shed = false
                val t = listed.iterator()
                while (t.hasNext()) {
                    val i = t.next(); val a = all[i].rect
                    if (out.any { it > i && all[it].rect.overlaps(a) } || outIm.any { allImages[it].rect.overlaps(a) }) { t.remove(); out.add(i); shed = true }
                }
                val m = listedIm.iterator()
                while (m.hasNext()) {
                    val i = m.next(); val a = allImages[i].rect
                    if (outIm.any { it > i && allImages[it].rect.overlaps(a) } || out.any { all[it].rect.overlaps(a) }) { m.remove(); outIm.add(i); shed = true }
                }
            } while (shed)
            val draws = listed.map { all[it] }; val images = listedIm.map { allImages[it] }
            val stopped = out.isNotEmpty() || outIm.isNotEmpty()
            if (draws.isEmpty() && images.isEmpty()) { miss("no-draws"); return null }
            return Grown(r, draws, images, stopped)
        }
        miss("growing")   // still growing: leave it to pixels
        return null
    }

    /** [planned] is the rect the caller asked for — what the pixel path would send if this
     *  returns null. It differs from [rect] only on [emitCached]'s full-width retry. */
    private fun emitCachedAt(rect: Rect, d: Int, ops: ArrayList<DisplayOp>, touched: ArrayList<Touched>, fidsLeft: Int, bytesLeft: Int,
                     src: CachedText, atlas: GlyphAtlas, planned: Rect = rect): Int? {
        val all = src.frameDraws()
        val allImages = src.frameImageDraws()
        if (all.isEmpty() && allImages.isEmpty()) return miss("no-records")
        val grown = grow(rect, d, all, allImages) ?: return null
        val r = grown.r
        val draws = grown.draws
        val images = grown.images
        if (knownToFail(r, d)) return null
        if (draws.size + images.size > MAX_CACHED_DRAWS || r.w <= 0 || r.h <= 0) return miss("too-many-draws")
        // the batch's count ([subsLeft]): the base, the draws and, on a depth plane, the copy. Not a
        // proof's verdict — the room changes inside the assemble — so the box is NOT remembered in
        // [failedProofs]; the full-width retry passes through this line again with its own draws
        if (1 + draws.size + images.size + (if (d != 0) 1 else 0) > subsLeft(ops)) return miss("batch-count")
        val ad = kotlin.math.abs(d)
        // everything the ops touch, on either lens: the rect and the strip the
        // copy reads from and leaves behind on each side
        val w = Rect(r.x - ad, r.y, r.w + 2 * ad, r.h)
        if (w.x < 0 || w.y < 0 || w.right > width || w.bottom > height) return miss("edge")
        // no plane pre-check (measured on glass: one refused every
        // full-width rect at Depth 16, 280 rects — the widened rect leaves the region's
        // 16 px inset): the lens-space proof below is the judge, and a
        // neighbouring plane's pixels fail it exactly where they should.
        // `two-planes` is not a pre-check: a label put on a proof that has
        // already failed ([proofMiss]).
        // the ops, or nothing: a font the glasses do not hold (a lapse
        // between the record and this assemble) makes the whole rect pixels
        val textOps = ArrayList<DisplayOp.DrawText>(draws.size)
        for (dr in draws) {
            if (dr.spec !in src.live) return miss("font-not-live")
            val e = atlas.entry(dr.spec) ?: return miss("font-not-live")
            if (!e.packs(dr.text)) return miss("glyph-not-packed")
            // the recorder kerns on every atlas (`CachedText.kernOf`): mode 14 carries the same adjust bytes
            val bytes = try { wm.damage.core.wire.TextureCache.layout(dr.text, e.font, src.kernOf(dr.spec)) } catch (t: wm.damage.core.geom.LintError) { return miss("layout") }
            if (dr.x < 0 || dr.y < 0 || dr.x >= width || dr.y >= height) return miss("edge")
            textOps.add(DisplayOp.DrawText(e.font.tableOffset, dr.x, dr.y,
                wm.damage.core.wire.CfwModes.options(top = wm.damage.core.gfx.Pack.level(dr.level), transparent = true), bytes))
        }
        val imageOps = ArrayList<DisplayOp.DrawImage>(images.size)
        for (im in images) {
            if (im.key !in src.liveImages) return miss("image-not-live")
            val e = atlas.image(im.key) ?: return miss("image-not-live")
            if (im.x < 0 || im.y < 0 || im.x >= width || im.y >= height) return miss("edge")
            imageOps.add(DisplayOp.DrawImage(e.offset, im.x, im.y,
                wm.damage.core.wire.CfwModes.options(top = wm.damage.core.gfx.Pack.level(im.level), transparent = true)))
        }
        // the firmware's result: the BASE over w — the composed pixels with
        // every pixel a draw writes black (so a rule, a divider, a lit cell, a
        // black margin ride the one delta and only the text is drawn) — and
        // the draws flat at nominal on top of it. Both surfaces start as the
        // composed pixels and ONE walk per draw writes the level into `flat`
        // and zero into `base` at the same pixel ([CachedText.blit]'s hole):
        // texts in record order, then icons — the wire order
        val base = Gray8(w.w, w.h)
        for (y in 0 until w.h) System.arraycopy(composed.pix, (w.y + y) * width + w.x, base.pix, y * w.w, w.w)
        val flat = Gray8(w.w, w.h)
        System.arraycopy(base.pix, 0, flat.pix, 0, base.pix.size)
        for (dr in draws) {
            val e = atlas.entry(dr.spec) ?: return miss("font-not-live")
            CachedText.blit(flat, dr.x - w.x, dr.y - w.y, dr.text, e, dr.level, src.kernOf(dr.spec), hole = base)
        }
        for (im in images) {
            val e = atlas.image(im.key) ?: return miss("image-not-live")
            CachedText.blitImage(flat, im.x - w.x, im.y - w.y, e.image, im.level, hole = base)
        }
        // ...then each lens's copy, staged the way the firmware copies
        val expL: Gray8
        val expR: Gray8
        if (d == 0) {
            expL = flat; expR = flat
        } else {
            expL = copied(flat, r, w, -d) ?: return miss("edge")
            expR = copied(flat, r, w, d) ?: return miss("edge")
        }
        // the proof: each lens's truth over w IS the firmware's result there
        if (!sameOver(truthL, expL, w) || !sameOver(truthR, expR, w)) return proofMiss(r, d)
        // the price ([inked], or a box [grow] stopped): the draws alone first, so a base is not compressed for nothing
        val priced = grown.stopped || inked(base, w, draws, images)
        val drawBytes = textOps.sumOf { wireSize(it) } + imageOps.sumOf { wireSize(it) } + (if (d != 0) COPY_PAIR_BYTES else 0)
        if (priced && drawBytes > pixelBytes(planned, d)) return miss("dearer")
        val t0 = System.nanoTime()
        val clear = Zl.encodeCfw(Pack.rect(base, Rect(0, 0, w.w, w.h)))
        lastCompressNs += System.nanoTime() - t0; lastCompressN++
        // (the base of this shape is always a FLAT delta, whatever the plane)
        if (priced && deltaBytes(clear.size, 0) + drawBytes > pixelBytes(planned, d)) return miss("dearer")
        val cost = clear.size + SUB_HEADER + textOps.sumOf { sizeOf(it) } + imageOps.sumOf { sizeOf(it) } +
            (if (d != 0) 35 + SUB_HEADER else 0)
        // the base rides a mode-8 batch, whose sub-message length is a u16: `emitDelta` checks this
        // before it will SPLIT a payload, and the cached path pre-empts that split, so a base that
        // compresses badly (a thumbnail wall, album art, an epub page image with a caption over it)
        // would be handed to `CfwModes.batch` to throw inside the assemble. A miss here is the
        // ordinary fallback: pixels, through the splitting path.
        if (clear.size + 7 > MAX_SUB) return miss("over-sub")
        if (fidsLeft <= 0 || cost > bytesLeft) return miss("budget")
        // the shadows take the truth over w on each lens — proven equal to
        // what the glasses will hold, the simulator having been built to
        // draw cached glyphs and copy rects the way the firmware does
        paintTruth(shadowL, truthL, w)
        paintTruth(shadowR, truthR, w)
        markKnown(unknownL, w); markKnown(unknownR, w)
        touched.addPair(w, w)
        ops.add(DisplayOp.Delta(w, clear, 0))
        ops.addAll(textOps)
        ops.addAll(imageOps)
        if (d != 0) {
            val (srcL, dstL) = copyFor(r, -d)
            val (srcR, dstR) = copyFor(r, d)
            ops.add(DisplayOp.CopyPair(srcL, dstL, srcR, dstR))
            appliedCopies.addLast(AppliedCopy(epoch, true, srcL, dstL))
            appliedCopies.addLast(AppliedCopy(epoch, false, srcR, dstR))
            while (appliedCopies.size > COPY_HISTORY) appliedCopies.removeFirst()
        }
        cachedRectsThisAssemble++
        return 1
    }

    /**
     * Contract 2 (`FIRMWARE.md` §4): [rect] at disparity [d] as ONE stereo base delta (the
     * composed pixels over the rect with every pixel a draw writes black, at each lens's own
     * box) plus the recorded draws placed per lens by modes 17/18 — nothing widened, nothing
     * copied, no context to prove: the proof is that each lens's truth over ITS box equals
     * base + draws, which is the nominal composition shifted. The `edge` miss is only a box off
     * the panel; the context-caused `proof` misses of the v1 shape (a rail beside the text) are
     * gone. The base's rule, the price (`dearer`) and the failed proof's two words are
     * [emitCached]'s and [proofMiss]'s; [rect] is always the planned rect here (no retry).
     */
    private fun emitCachedV2(rect: Rect, d: Int, ops: ArrayList<DisplayOp>, touched: ArrayList<Touched>, fidsLeft: Int, bytesLeft: Int,
                     src: CachedText, atlas: GlyphAtlas): Int? {
        val all = src.frameDraws()
        val allImages = src.frameImageDraws()
        if (all.isEmpty() && allImages.isEmpty()) return miss("no-records")
        val grown = grow(rect, d, all, allImages) ?: return null
        val r = grown.r
        val draws = grown.draws
        val images = grown.images
        // a box grown into a held lane would be held whole with it, all it covers unsent until the chain ends
        // (the card's art, merged with a string's first cells, grew over the bar) — its planned rect goes as pixels instead
        if (laneNow.any { (hl, hr) -> r.translate(-d, 0).overlaps(hl) || r.translate(d, 0).overlaps(hr) }) return miss("lane")
        if (knownToFail(r, d)) return null
        if (draws.size + images.size > MAX_CACHED_DRAWS || r.w <= 0 || r.h <= 0) return miss("too-many-draws")
        // the batch's count ([subsLeft]): the base and the draws; as in [emitCachedAt], not remembered
        if (1 + draws.size + images.size > subsLeft(ops)) return miss("batch-count")
        val l = r.translate(-d, 0)
        val rr = r.translate(d, 0)
        // Both lenses' boxes on the panel. `r` itself is always on-panel (`Rect.alignOut` clamps),
        // so the y half of this is belt and braces; what actually needs saying is the invariant
        // BELOW — that `r` contains every draw's visible box (the y bound cannot fire; the hazard it
        // names lives in the next check).
        if (l.x < 0 || rr.x < 0 || l.right > width || rr.right > width ||
            r.y < 0 || r.bottom > height) return miss("edge")
        // A rect a paint returns is a promise (`CLAUDE.md`). Nothing clips modes 17/18 on the wire
        // but the panel, and belief, the proof and the mode-24 hint are all taken over `l`/`rr`
        // alone — so a draw whose visible box reaches outside `r` would put ink on the glass that
        // no rect declared, no proof compared and no hint's rows covered. `alignOut` clips the
        // union at the panel rather than growing past it, so the growth loop does not guarantee
        // this; it is checked.
        val panel = Rect(0, 0, width, height)
        for (dr in draws) {
            val vis = dr.rect.intersect(panel) ?: continue
            if (vis.intersect(r) != vis) return miss("edge")
        }
        for (im in images) {
            val vis = im.rect.intersect(panel) ?: continue
            if (vis.intersect(r) != vis) return miss("edge")
        }
        val textOps = ArrayList<DisplayOp.DrawText2>(draws.size)
        for (dr in draws) {
            if (dr.spec !in src.live) return miss("font-not-live")
            val e = atlas.entry(dr.spec) ?: return miss("font-not-live")
            if (!e.packs(dr.text)) return miss("glyph-not-packed")
            val kern = src.kernOf(dr.spec)
            val bytes = try { wm.damage.core.wire.TextureCache.layout(dr.text, e.font, kern) } catch (t: wm.damage.core.geom.LintError) { return miss("layout") }
            // the FAR lens: the op carries xL = x - d and xR = x + d and `CfwModes.checkTextXY`
            // refuses either at or past the panel's width, so the bound is on x + |d|, not x - |d|
            // (a bound on the near lens alone would let the far one throw inside `Emit`)
            if (dr.x + kotlin.math.abs(d) >= width || dr.y >= height || dr.y < 0) return miss("edge")
            textOps.add(DisplayOp.DrawText2(e.font.tableField, dr.x - d, dr.x + d, dr.y,
                wm.damage.core.wire.CfwModes.options(top = wm.damage.core.gfx.Pack.level(dr.level), transparent = true), bytes))
        }
        val imageOps = ArrayList<DisplayOp.DrawImage2>(images.size)
        for (im in images) {
            if (im.key !in src.liveImages) return miss("image-not-live")
            val e = atlas.image(im.key) ?: return miss("image-not-live")
            if (im.x + kotlin.math.abs(d) >= width || im.y >= height || im.y < 0) return miss("edge")
            imageOps.add(DisplayOp.DrawImage2(e.offset / 4, im.x - d, im.x + d, im.y,
                wm.damage.core.wire.CfwModes.options(top = wm.damage.core.gfx.Pack.level(im.level), transparent = true), e.image.w, e.image.h))
        }
        // the firmware's result on each lens: the base (the composed pixels with every pixel a
        // draw writes black) with the draws on top, at that lens's box — the nominal composition.
        // One walk per draw makes both surfaces, as in [emitCachedAt]
        val base = Gray8(r.w, r.h)
        for (y in 0 until r.h) System.arraycopy(composed.pix, (r.y + y) * width + r.x, base.pix, y * r.w, r.w)
        val flat = Gray8(r.w, r.h)
        System.arraycopy(base.pix, 0, flat.pix, 0, base.pix.size)
        for (dr in draws) {
            val e = atlas.entry(dr.spec) ?: return miss("font-not-live")
            CachedText.blit(flat, dr.x - r.x, dr.y - r.y, dr.text, e, dr.level, src.kernOf(dr.spec), hole = base)
        }
        for (im in images) {
            val e = atlas.image(im.key) ?: return miss("image-not-live")
            CachedText.blitImage(flat, im.x - r.x, im.y - r.y, e.image, im.level, hole = base)
        }
        if (!sameOver(truthL, flat, l) || !sameOver(truthR, flat, rr)) return proofMiss(r, d)
        // the price ([inked], or a box [grow] stopped): the draws alone first, so a base is not compressed for nothing
        val priced = grown.stopped || inked(base, r, draws, images)
        val drawBytes = textOps.sumOf { wireSize(it) } + imageOps.sumOf { wireSize(it) }
        if (priced && drawBytes > pixelBytes(rect, d)) return miss("dearer")
        val t0 = System.nanoTime()
        val clear = Zl.encodeCfw(Pack.rect(base, Rect(0, 0, r.w, r.h)))
        lastCompressNs += System.nanoTime() - t0; lastCompressN++
        if (priced && deltaBytes(clear.size, d) + drawBytes > pixelBytes(rect, d)) return miss("dearer")
        val cost = clear.size + SUB_HEADER + textOps.sumOf { sizeOf(it) } + imageOps.sumOf { sizeOf(it) }
        // as the v1 path above: the stereo base is a mode-3 sub-message with a u16 length
        if (clear.size + (if (d == 0) 7 else 11) > MAX_SUB) return miss("over-sub")
        if (fidsLeft <= 0 || cost > bytesLeft) return miss("budget")
        paintTruth(shadowL, truthL, l)
        paintTruth(shadowR, truthR, rr)
        markKnown(unknownL, l); markKnown(unknownR, rr)
        touched.addPair(l, rr)
        ops.add(DisplayOp.Delta(r, clear, d))
        ops.addAll(textOps)
        ops.addAll(imageOps)
        cachedRectsThisAssemble++
        return 1
    }

    /**
     * The part of [dr]'s box a whole-box base blacks ([over] is the base's rect in panel
     * coordinates): the whole box, less the first [TextDraw.keep] columns from the pen of a run
     * that follows a host-drawn character and the last [TextDraw.keepEnd] columns of one that
     * precedes one (that character's ink may reach into them, so a whole-box base leaves
     * them as composed). A run with ink LEFT of its pen (a kern past the first glyph) keeps
     * none. Null when a whole-box base blacks nothing of it. The base shipped is never black by
     * box (it is black where a draw writes, [CachedText.blit]); this is read by [inked] only.
     */
    private fun oldBox(dr: TextDraw, over: Rect): Rect? {
        var box = dr.rect
        if (dr.keep > 0 && box.x >= dr.x) {
            val cut = dr.x + dr.keep - box.x
            if (cut >= box.w) return null
            if (cut > 0) box = Rect(box.x + cut, box.y, box.w - cut, box.h)
        }
        if (dr.keepEnd > 0) {
            if (dr.keepEnd >= box.w) return null
            box = Rect(box.x, box.y, box.w - dr.keepEnd, box.h)
        }
        return box.intersect(over)
    }

    /**
     * True when [base] (a cached rect's base, over [over]) holds a lit pixel where a whole-box
     * base is black: inside a text draw's [oldBox] or an icon's box. This is the test for "this
     * rect ships as draws only because the base is black just where a draw writes", and it
     * decides whether the rect is PRICED.
     *
     * Not inked: the base equals the whole-box base except that a draw's own ink in its kept
     * columns is black, and the proof's surface is identical — the verdict and the draws are the
     * whole-box rule's, and nothing is priced (a line with a host-drawn character ships as draws).
     * Inked: under the whole-box rule the proof fails on that pixel (its base has black there, no
     * draw writes it, the truth is lit) and the rect goes out as `compress(planned)`. The base carries what lies
     * under the draws — a rule, or a whole lit field with glyph-shaped holes, which costs about
     * what the pixels cost with every draw's bytes on top (a terminal's lit row is one draw per
     * character). So an inked rect, grown or not, ships as draws only when base + draws is no
     * larger than that delta; otherwise the miss is `dearer` and the pixel path sends exactly
     * what the whole-box rule sends. Sizes are the wire's ([wireSize], [pixelBytes]), compared like for like.
     */
    private fun inked(base: Gray8, over: Rect, draws: List<TextDraw>, images: List<ImageDraw>): Boolean {
        fun lit(b: Rect?): Boolean {
            if (b == null) return false
            for (y in b.y until b.bottom) {
                val off = (y - over.y) * over.w - over.x
                for (x in b.x until b.right) if (base.pix[off + x] != 0.toByte()) return true
            }
            return false
        }
        for (dr in draws) if (lit(oldBox(dr, over))) return true
        for (im in images) if (lit(im.rect.intersect(over))) return true
        return false
    }

    /**
     * Grown boxes whose proof failed in THIS assemble, with the word the failure was given
     * (cleared with [compressCache], at both ends of [assembleFlush]). Every planned rect inside
     * one record grows to the same box unless [grow] stops it, and within an assemble the proof's verdict is a function
     * of that box and its disparity alone (the records, `composed` and the truth do not change),
     * so a second rect that grows to a box already refused built the base and the proof's surface
     * again to hear the same answer — `proof=3` for one string, measured on glass.
     * One attempt per box: a known box answers at once and counts nothing, so `proof=N` and
     * `two-planes=N` count boxes, not planned rects.
     */
    private val failedProofs = HashMap<Pair<Rect, Int>, String>()

    private fun knownToFail(r: Rect, d: Int): Boolean {
        val word = failedProofs[r to d] ?: return false
        lastMiss = word; lastMissCounted = false
        return true
    }

    /**
     * Base + draws did not equal the truth over the grown rect [r] at disparity [d]: count it,
     * under one of two words. A label only — what ships is the same either way (pixels), and the
     * proof stays the judge.
     *
     * `two-planes`: a lens's truth over its box is not the nominal pixels of [r] shifted — the
     * planned or grown rect holds pixels of more than one plane, so no one shifted box can prove
     * it. A nearer plane lies in the planned rect's own lens box (a depth-plane row whose far-lens
     * box ends inside an open menu's region) — [grow] never takes in more of one — or the rect grew
     * past its own plane into a farther one through a record's line box. Not provable AS PLANNED,
     * which is not the same as never provable: a cut of the planned rect, or a clip around the
     * base, could serve some of these.
     * `proof`: the truth IS the nominal pixels shifted, and the draws still disagree with it — a
     * stale record, something painted over a string after it was drawn, (contract 1) a context
     * the copy cannot leave behind. The cache could have served this rect and did not.
     *
     * Runs only after a proof said no; no word is counted before the proof.
     */
    private fun proofMiss(r: Rect, d: Int): Int? {
        val word = if (shiftedSame(truthL, r.translate(-d, 0), r) && shiftedSame(truthR, r.translate(d, 0), r)) "proof" else "two-planes"
        failedProofs[r to d] = word
        return miss(word)
    }

    /** True when [truth] over the lens box [box] equals `composed` over the nominal rect [r]
     *  (one size; both on the panel — the emit paths check that before any proof). */
    private fun shiftedSame(truth: Gray8, box: Rect, r: Rect): Boolean {
        for (y in 0 until r.h) {
            val a = (box.y + y) * width + box.x
            val b = (r.y + y) * width + r.x
            for (x in 0 until r.w) if (truth.pix[a + x] != composed.pix[b + x]) return false
        }
        return true
    }

    /**
     * True when [rect] at disparity [d] needs nothing sent: on both lenses every cell of its box
     * is known and every pixel of it already equals the truth. Decided on the shadows as they are
     * NOW — not on which rect an earlier op declared — so an op in between that painted over the
     * box (a depth-plane spill, a fill) leaves the rect dirty and it is sent. A rect is
     * planned from dirty cells inside its own lens boxes, so this is false for every rect until
     * an earlier op of the same pass has painted it.
     */
    private fun settled(rect: Rect, d: Int): Boolean =
        lensSettled(shadowL, truthL, unknownL, rect.translate(-d, 0).clip()) &&
            lensSettled(shadowR, truthR, unknownR, rect.translate(d, 0).clip())

    private fun lensSettled(shadow: Gray8, truth: Gray8, unknown: BooleanArray, b: Rect): Boolean {
        if (b.w <= 0 || b.h <= 0) return true
        // the cells with dirtyCells' rounding: an unknown cell is dirty whatever its pixels say
        val cx0 = b.x / CW; val cx1 = (b.right + CW - 1) / CW
        val cy0 = b.y / CH; val cy1 = (b.bottom + CH - 1) / CH
        for (cy in cy0 until cy1) for (cx in cx0 until cx1) if (unknown[cy * cellsW + cx]) return false
        for (y in b.y until b.bottom) {
            val off = y * width
            for (x in b.x until b.right) if (shadow.pix[off + x] != truth.pix[off + x]) return false
        }
        return true
    }

    /** The mode-9 copy that puts a flat draw of [r] at [r].x + [s] on one
     *  lens: the source takes the |s|-wide black strip the clear left on the
     *  far side, so what the copy leaves behind is black too. */
    private fun copyFor(r: Rect, s: Int): Pair<Rect, Rect> {
        val a = kotlin.math.abs(s)
        return if (s < 0) Rect(r.x, r.y, r.w + a, r.h) to Rect(r.x + s, r.y, r.w + a, r.h)
        else Rect(r.x - s, r.y, r.w + a, r.h) to Rect(r.x, r.y, r.w + a, r.h)
    }

    /** [flat] after [copyFor]'s copy on the lens shifted by [s], in [w]'s
     *  coordinates — staged like the simulator's rectCopy4bpp (overlap-safe). */
    private fun copied(flat: Gray8, r: Rect, w: Rect, s: Int): Gray8? {
        val (src, dst) = copyFor(r, s)
        val g = Gray8(w.w, w.h)
        System.arraycopy(flat.pix, 0, g.pix, 0, flat.pix.size)
        val sx = src.x - w.x; val dx = dst.x - w.x
        if (sx < 0 || dx < 0 || sx + src.w > w.w || dx + dst.w > w.w) return null
        val tmp = ByteArray(src.w * src.h)
        for (y in 0 until src.h) System.arraycopy(g.pix, y * w.w + sx, tmp, y * src.w, src.w)
        for (y in 0 until dst.h) System.arraycopy(tmp, y * src.w, g.pix, y * w.w + dx, dst.w)
        return g
    }

    /** True when [truth] over [w] equals [exp] (in [w]'s coordinates). */
    private fun sameOver(truth: Gray8, exp: Gray8, w: Rect): Boolean {
        for (y in 0 until w.h) {
            val a = (w.y + y) * width + w.x
            val b = y * w.w
            for (x in 0 until w.w) if (truth.pix[a + x] != exp.pix[b + x]) return false
        }
        return true
    }

    private fun paintTruth(dst: Gray8, truth: Gray8, w: Rect) {
        for (y in w.y until w.bottom) System.arraycopy(truth.pix, y * width + w.x, dst.pix, y * width + w.x, w.w)
    }

    /** The keyframe's seed: the composed frame with every depth plane's
     *  area black — what both lenses hold after the mode-6, before the diff
     *  paints the planes per lens. */
    private fun seedFrame(): Gray8 {
        val g = Gray8(width, height)
        System.arraycopy(composed.pix, 0, g.pix, 0, composed.pix.size)
        val full = Rect(0, 0, width, height)
        for (piece in splitByPlanes(full)) if (inRegion(piece) && disparityAt(piece) != 0) g.fillRect(piece, 0)
        return g
    }

    /** How many rects the last assemble shipped as cached draws (the journal). */
    var cachedRectsThisAssemble = 0
        private set

    // ------------------------------------------------------------------ page staging
    /**
     * A nominal rect the focused document currently shows from a v2 image record the glasses hold:
     * the record at cache offset [off4] (4-byte units), [w]×[h], whose top-left
     * corner sits at nominal ([originX], [originY]) — possibly above the panel — and whose RAW pixels
     * are [pixels]. [rect] is the part of it on screen. The shell rebuilds the list before every
     * assemble from its staging registry and the document's current displacement; it is never
     * carried across frames.
     */
    class StagedPlacement(val rect: Rect, val off4: Int, val w: Int, val h: Int, val originX: Int, val originY: Int, val pixels: Gray8)

    /** The placements the next assemble may draw from (empty when nothing is staged). Read once per
     *  assemble, as `cachedText` is. */
    @Volatile var placements: List<StagedPlacement> = emptyList()

    /** How many rects the last assemble shipped as staged draws (the journal's `staged`). */
    var stagedRectsThisAssemble = 0
        private set

    /**
     * [rect] at disparity [d] from the staged records — for every placement it overlaps, the
     * overlap ships as a clip pair plus one mode-17 pair (the record drawn at its origin per lens, the
     * clip keeping it to the overlap) and a clip reset, provided each lens's TRUTH over its box equals
     * the record's pixels there, quantised as the wire quantises them. The shadows take the truth
     * over the boxes, so belief equals glass by the same rule as [emitCachedV2]. The overlap is cell
     * aligned by construction (a document region and its line boxes sit on the grid); one that is not
     * is left to the pixel path, so the diff can never chase a half cell. A rect only partly covered
     * ships its covered part and [emitDelta] sends the rest as pixels in the same pass. No fid is
     * spent: mode 17 burns none. Returns what shipped and its bytes, or null when nothing did.
     */
    private class Staged(val covered: List<Rect>, val bytes: Int)

    private fun emitStaged(rect: Rect, d: Int, ops: ArrayList<DisplayOp>, touched: ArrayList<Touched>, bytesLeft: Int): Staged? {
        if (!v2) return null
        val pls = placements                       // one read: the shell swaps the list on its loop
        if (pls.isEmpty()) return null
        val full = Rect(0, 0, width, height)
        val covered = ArrayList<Rect>(2)
        var bytes = 0
        for (p in pls) {
            val r = rect.intersect(p.rect) ?: continue
            if (r.w <= 0 || r.h <= 0 || r.alignOut() != r) continue
            val l = r.translate(-d, 0)
            val rr = r.translate(d, 0)
            if (l.x < 0 || rr.x < 0 || l.right > width || rr.right > width || r.y < 0 || r.bottom > height) continue
            // the encoder refuses a draw wholly off the panel on either lens
            val xL = p.originX - d; val xR = p.originX + d
            if (xL + p.w <= 0 || xR >= width || p.originY + p.h <= 0 || p.originY >= height) continue
            if (!stagedSame(truthL, p, l, d) || !stagedSame(truthR, p, rr, -d)) { miss("stage-proof"); continue }
            val cost = 3 * SUB_HEADER + 17 + 10 + 17
            // ...or for the batch's count: a placement is three sub-messages ([subsLeft])
            if (bytes + cost > bytesLeft || subsLeft(ops) < 3) break
            ops.add(DisplayOp.Clip(l, rr))
            ops.add(DisplayOp.DrawImage2(p.off4, xL, xR, p.originY,
                wm.damage.core.wire.CfwModes.options(top = 15), p.w, p.h))
            // the clip is batch context: a draw, fill or LUT planned after this one in the same
            // batch must not inherit it (`FIRMWARE.md` §4, mode 20 — a later clip replaces it)
            ops.add(DisplayOp.Clip(full, full))
            paintTruth(shadowL, truthL, l)
            paintTruth(shadowR, truthR, rr)
            markKnown(unknownL, l); markKnown(unknownR, rr)
            touched.addPair(l, rr)
            bytes += cost
            covered.add(r)
            stagedRectsThisAssemble++
        }
        return if (covered.isNotEmpty()) Staged(covered, bytes) else null
    }

    /** True when [truth] over the lens box [box] — the nominal rect shifted by −[d] for the left
     *  lens, +[d] for the right, so a lens pixel x is nominal x + [d] — equals the placement's record
     *  there, both quantised to the wire's 16 levels. */
    private fun stagedSame(truth: Gray8, p: StagedPlacement, box: Rect, d: Int): Boolean {
        val rp = p.pixels
        for (y in box.y until box.bottom) {
            val ry = y - p.originY
            if (ry < 0 || ry >= rp.h) return false
            val ta = y * width
            val ra = ry * rp.w
            for (x in box.x until box.right) {
                val rx = x + d - p.originX
                if (rx < 0 || rx >= rp.w) return false
                if (Pack.level(truth.pix[ta + x].toInt() and 0xFF) != Pack.level(rp.pix[ra + rx].toInt() and 0xFF)) return false
            }
        }
        return true
    }

    /** Why rects went to pixels in the last assemble, by reason: the
     *  journal carries it, so "why isn't the cache serving this" is
     *  answered from the phone without a debugger. */
    private val cacheMiss = HashMap<String, Int>()
    private fun miss(why: String): Int? { cacheMiss[why] = (cacheMiss[why] ?: 0) + 1; lastMiss = why; lastMissCounted = true; return null }
    fun cacheMissSummary(): String = cacheMiss.entries.sortedByDescending { it.value }.joinToString(",") { "${it.key}=${it.value}" }

    private fun emitDelta(rect: Rect, d: Int, ops: ArrayList<DisplayOp>, touched: ArrayList<Touched>, fidsLeft: Int, bytesLeft: Int): Int {
        // a staged draw spends no fid, so it is tried before the fid gate; whatever it does not
        // cover goes on as pixels in this same pass — a rect served in part and returned as done would
        // leave the rest dirty for the planner to hand back inside the same bounding rect
        val staged = emitStaged(rect, d, ops, touched, bytesLeft)
        if (staged != null) {
            var rest = listOf(rect)
            for (c in staged.covered) rest = rest.flatMap { it.minus(c) }
            var fids = 0
            var left = bytesLeft - staged.bytes
            for (piece in rest) {
                if (piece.w <= 0 || piece.h <= 0) continue
                val before = ops.size
                fids += emitDeltaPlain(piece, d, ops, touched, fidsLeft - fids, left)
                for (i in before until ops.size) left -= sizeOf(ops[i])
            }
            return fids
        }
        return emitDeltaPlain(rect, d, ops, touched, fidsLeft, bytesLeft)
    }

    /** [rect] minus [c], as up to four rects (top, bottom, left, right of the overlap); [rect] itself
     *  when they do not overlap. Aligned inputs give aligned pieces. */
    private fun Rect.minus(c: Rect): List<Rect> {
        val o = this.intersect(c) ?: return listOf(this)
        if (o.w <= 0 || o.h <= 0) return listOf(this)
        val out = ArrayList<Rect>(4)
        if (o.y > y) out.add(Rect(x, y, w, o.y - y))
        if (o.bottom < bottom) out.add(Rect(x, o.bottom, w, bottom - o.bottom))
        if (o.x > x) out.add(Rect(x, o.y, o.x - x, o.h))
        if (o.right < right) out.add(Rect(o.right, o.y, right - o.right, o.h))
        return out
    }

    private fun emitDeltaPlain(rect: Rect, d: Int, ops: ArrayList<DisplayOp>, touched: ArrayList<Touched>, fidsLeft: Int, bytesLeft: Int): Int {
        // no fid left, or no sub-message left in the batch's one-byte count ([subsLeft]): the rect
        // waits for the next flush, and the plan loop reads "nothing appended" as it does for bytes
        if (fidsLeft <= 0 || subsLeft(ops) <= 0) return 0
        emitCached(rect, d, ops, touched, fidsLeft, bytesLeft)?.let { return it }
        val payload = compress(rect)
        // the 16-bit length covers the sub-message HEADER too: 7 B for a plain
        // delta, 11 B for a stereo one
        val overSub = payload.size + (if (d == 0) 7 else 11) > MAX_SUB
        val overBatch = payload.size + SUB_HEADER > bytesLeft
        if (overSub || overBatch) {
            // too big for a sub-message, or for what is left of this batch:
            // halve along the longer side and ship what fits — the rest stays
            // dirty. A batch too full to hold even a quarter-sized part is
            // simply full (refusing an intact op that fits nowhere in
            // the remaining bytes would starve it forever).
            val splittable = rect.h >= 2 * CH || rect.w >= 2 * CW
            if (!splittable) {
                if (overSub) throw LintError("BUD002 a ${rect.w}x${rect.h} delta compresses to ${payload.size} B, past the sub-message cap $MAX_SUB")
                return 0
            }
            if (!overSub && bytesLeft < MIN_SPLIT_BYTES) return 0
            val (a, b) = if (rect.h >= 2 * CH && rect.h >= rect.w / 2) {
                val h1 = Geometry.snapY(rect.h / 2)
                Rect(rect.x, rect.y, rect.w, h1) to Rect(rect.x, rect.y + h1, rect.w, rect.h - h1)
            } else {
                val w1 = Geometry.snapX(rect.w / 2)
                Rect(rect.x, rect.y, w1, rect.h) to Rect(rect.x + w1, rect.y, rect.w - w1, rect.h)
            }
            val before = ops.size
            val used = emitDelta(a, d, ops, touched, fidsLeft, bytesLeft)
            val spent = (before until ops.size).sumOf { sizeOf(ops[it]) }
            return used + emitDelta(b, d, ops, touched, fidsLeft - used, bytesLeft - spent)
        }
        val l = rect.translate(-d, 0).clip()
        val r = rect.translate(d, 0).clip()
        paintNominal(shadowL, rect, -d)
        paintNominal(shadowR, rect, d)
        markKnown(unknownL, l); markKnown(unknownR, r)
        touched.addPair(l, r)
        ops.add(DisplayOp.Delta(rect, payload, d))
        return 1
    }

    /** Sub-messages the batch being assembled can still take ([MAX_BATCH_SUBS], less the one kept
     *  for the mode-24 hint, which is appended last, and — while [motionOpen] — one more for the
     *  CLOSE the transport puts at the batch's head when the flush meets an open motion instance).
     *  Read at every site that appends to an
     *  assemble's `ops`: a cached rect that needs more answers `batch-count` and goes out as one
     *  pixel delta in the same flush (its records end with this assemble, so waiting would send
     *  pixels anyway); a pixel delta and a black box wait for the next flush at none left; a staged
     *  placement takes three, and with one or two left its rect goes on in this same pass as pixels
     *  or draws — it waits only at none. */
    private fun subsLeft(ops: List<DisplayOp>): Int = MAX_BATCH_SUBS - 1 - (if (motionOpen) 1 else 0) - (if (keepOut.isNotEmpty()) wm.damage.core.wire.CfwModes.BIND_TAIL_SUBS else 0) - ops.size   // and room for the local rules' tail while a bound list is in front with BIND in force ([keepOut]'s areas set)

    private fun markUnknown(unknown: BooleanArray, r: Rect) = setCells(unknown, r, true)
    private fun markKnown(unknown: BooleanArray, r: Rect) = setCells(unknown, r, false)

    private fun setCells(cells: BooleanArray, r: Rect, v: Boolean) {
        val c = r.clip()
        if (c.w <= 0 || c.h <= 0) return
        val cx0 = c.x / CW; val cx1 = (c.right + CW - 1) / CW
        val cy0 = c.y / CH; val cy1 = (c.bottom + CH - 1) / CH
        for (cy in cy0 until cy1) java.util.Arrays.fill(cells, cy * cellsW + cx0, cy * cellsW + cx1, v)
    }

    /** Unknown marks travel with a copy: dst takes src's marks. */
    private fun moveCells(cells: BooleanArray, src: Rect, dst: Rect) {
        val s = src.clip(); val t = dst.clip()
        if (s.w <= 0 || s.h <= 0) return
        val cw = minOf(s.w, t.w) / CW; val ch = minOf(s.h, t.h) / CH
        val tmp = BooleanArray(cw * ch)
        for (cy in 0 until ch) for (cx in 0 until cw)
            tmp[cy * cw + cx] = cells[(s.y / CH + cy) * cellsW + s.x / CW + cx]
        for (cy in 0 until ch) for (cx in 0 until cw)
            cells[(t.y / CH + cy) * cellsW + t.x / CW + cx] = tmp[cy * cw + cx]
    }

    private fun paintNominal(dst: Gray8, r: Rect, dx: Int) {
        val x0 = maxOf(0, r.x + dx); val x1 = minOf(width, r.right + dx)
        if (x1 <= x0) return
        for (y in r.y until r.bottom) {
            System.arraycopy(composed.pix, y * width + (x0 - dx), dst.pix, y * width + x0, x1 - x0)
        }
    }

    private fun copyWithin(g: Gray8, src: Rect, dst: Rect) {
        val tmp = ByteArray(src.w * src.h)
        var o = 0
        for (y in src.y until src.bottom) {
            val x0 = maxOf(0, src.x); val x1 = minOf(width, src.right)
            if (y < 0 || y >= height || x1 <= x0) { o += src.w; continue }
            System.arraycopy(g.pix, y * width + x0, tmp, o + (x0 - src.x), x1 - x0)
            o += src.w
        }
        o = 0
        for (y in dst.y until dst.bottom) {
            val x0 = maxOf(0, dst.x); val x1 = minOf(width, dst.right)
            if (y >= 0 && y < height && x1 > x0) {
                System.arraycopy(tmp, o + (x0 - dst.x), g.pix, y * width + x0, x1 - x0)
            }
            o += dst.w
        }
    }

    private fun Rect.clip(): Rect {
        val nx = maxOf(0, x); val ny = maxOf(0, y)
        val nr = minOf(width, right); val nb = minOf(height, bottom)
        return Rect(nx, ny, maxOf(0, nr - nx), maxOf(0, nb - ny))
    }

    /** Widen a nominal rect by the maximum shift on both sides (clipped). */
    private fun widen(r: Rect): Rect =
        Rect(r.x - MAX_SHIFT, r.y, r.w + 2 * MAX_SHIFT, r.h).clip().alignOut()

    // ------------------------------------------------------------------ helpers
    /**
     * Memoised for the length of ONE assemble:
     * `price()` compresses each candidate rect once per pair it appears in and
     * `emitDelta` compresses the survivors again, all on the shell loop, and
     * the phone runs this loop too. `composed` does not change inside an
     * assemble, so a rect's payload is the same bytes every time; the cache is
     * cleared at both ends of [assembleFlush] so it can never serve a stale
     * frame. Pixel-identical by construction.
     */
    private val compressCache = HashMap<Rect, ByteArray>()

    private fun compress(r: Rect): ByteArray =
        compressCache.getOrPut(r) {
            val t0 = System.nanoTime()
            Zl.encodeCfw(Pack.rect(composed, r)).also { lastCompressNs += System.nanoTime() - t0; lastCompressN++ }
        }

    private fun black(w: Int, h: Int): ByteArray =
        Zl.encodeCfw(Pack.rect(Gray8(w, h), Rect(0, 0, w, h)))

    private fun normalize(rects: List<Rect>): List<Rect> {
        val out = ArrayList<Rect>()
        for (r in rects) {
            var cur = r
            var merged = true
            while (merged) {
                merged = false
                val it = out.iterator()
                while (it.hasNext()) {
                    val o = it.next()
                    if (o.overlaps(cur) || touches(o, cur)) {
                        cur = cur.union(o)
                        it.remove()
                        merged = true
                    }
                }
            }
            out.add(cur)
        }
        return out
    }

    private fun touches(a: Rect, b: Rect): Boolean =
        !(a.right < b.x || b.right < a.x || a.bottom < b.y || b.bottom < a.y)

    /** A per-lens rect a flush painted — UNKNOWN again if that flush is lost. [sub]: the drawing sub that wrote it, the
     *  same id on its two lens rects (-1: a riding COMMIT's areas) — the hold loop holds a met sub on both lenses. */
    class Touched(val left: Boolean, val rect: Rect, val sub: Int = -1)

    /** The ids [Touched.sub] carries (wrapping is harmless: only equality inside one flush is read). */
    private var subIds = 0

    /** One drawing sub's two lens rects, [l] on the left and [r] on the right, under one fresh [Touched.sub]. */
    private fun MutableList<Touched>.addPair(l: Rect, r: Rect) { val id = ++subIds; add(Touched(true, l, id)); add(Touched(false, r, id)) }

    data class Assembled(
        val ops: List<DisplayOp>,
        val epoch: Long,
        val touched: List<Touched>,
        /** The nominal hints this flush consumed — re-hinted on rollback. */
        val hints: List<Rect>,
        val keyframe: Boolean = false,
        /** Needs the window drained (depth 1): a keyframe, a budget-limited
         *  flush, or more rects than the pipelined budget — §8.2 #4. */
        val wide: Boolean = false,
        /** The cause of the keyframe or reseed this flush carries ([wholeWhy]); null when it carries neither. */
        val why: String? = null,
    )

    companion object {
        private const val CW = Geometry.X_STEP
        private const val CH = Geometry.Y_STEP
        /** The largest shift on the ladder (§3.3 — the whole inset). */
        private const val MAX_SHIFT = 16
        private const val MAX_ITERATIONS = 6
        /** [assembleHolding]'s backstop: rounds no real frame reaches — every met sub is held at once, so a frame re-holds
         *  only when holding opened a new meeting (across the shell, oracle and fuzz tests: 8 frames re-held, each once;
         *  decisions AQ.1) — and far below the panel's cell count that bounds the loop. */
        internal const val HOLD_ROUNDS_MAX = 32
        /** zlib_glue.c: a mode-8 sub-message is prefixed by rd16 — 65,535 B. */
        private const val MAX_SUB = 0xFFFF
        /** `CfwModes.batch`: a mode-8 batch's count of sub-messages is ONE byte
         *  (`[8][count][len16][submsg]…`, overview.md §4; g2flash/patches/zlib_glue.c :: mode 8).
         *  Past it the encoder refuses the whole flush (`mode-8 count N exceeds the u8 field`). */
        private const val MAX_BATCH_SUBS = 0xFF
        private const val BATCH_HEADER = 118
        /** Below this much room, an op that does not fit waits for the next
         *  flush instead of being split into fragments. */
        private const val MIN_SPLIT_BYTES = 4096
        /** mode-3 sub-message header: mode + box (4) + fid (2) + len16 (2) ~ 15 B. */
        private const val SUB_HEADER = 15
        private const val COARSE_MAX = 24
        private const val PRICE_MAX = 8
        /** More draws than this in one rect is beyond what a batch
         *  should carry as sub-messages — pixels. A Reader page is ~30 lines,
         *  a terminal pane ~40; each draw is 9 B plus its characters. */
        private const val MAX_CACHED_DRAWS = 96
        private const val COPY_HISTORY = 64
        /** `CfwModes.copyStereo`: 33 B, and the batch's 2 B length — the per-lens copy a contract-1
         *  cached rect on a depth plane ends with, as the price counts it. */
        private const val COPY_PAIR_BYTES = 2 + 33
        private const val OWNER_REMAINDER: Short = -1
        private const val OWNER_SEAM: Short = -2
        private const val OWNER_MIXED: Short = -3
    }
}
