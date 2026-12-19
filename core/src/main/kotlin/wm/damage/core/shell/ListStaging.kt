package wm.damage.core.shell

import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Layout
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.local.BoundList
import wm.damage.core.motion.MainPan
import wm.damage.core.motion.DocShape
import wm.damage.core.motion.ListForm
import wm.damage.core.motion.Motion
import wm.damage.core.motion.MotionProgram
import wm.damage.core.motion.RowRecords
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.motion.ScrollEffects
import wm.damage.core.text.TextRasterizer
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.TextureCache

/**
 * Main's rows staged on the glasses from Main's OWN painters with real text, the pan programs, the press, and the bound
 * list they make. Context for the reader: Adam's own glasses on his own firmware fork (display-rendering work on a
 * personal device); nothing here sends — the shell writes the records through its own stage writes ([ListBinding]).
 *
 * **The records** (one staging = one layout, one pair of planes, one row count), laid out from the start of the region
 * the caller gives (the shared stage reserve at 160 KiB, Main's own region at 256: [CfwModes.mainRegion]), each 4-byte
 * aligned, in this order: the strip, every row's band form, the item table, the programs.
 * - **The strip:** every row in its row form (`MainSurface.paintRow`, not resting) stacked at the row pitch, with
 *   [Layout.rowsAbove] margin rows before row 0 and [Layout.rowsBelow] after the last — the rows Main shows past either
 *   end at the cursor's extremes (the other end's rows where Main wraps, blank where it does not), so a program's END
 *   is Main's own paint at EVERY cursor. The pan ACROSS the wrap (the phone's PLAY) draws a record of its
 *   own ([wrap]): the strips stay `rowsAbove + rows + rowsBelow` rows, since every step walks its record whole.
 *   **Each strip row is one segment of a fixed length** inside the one record: its own token stream (no run crosses it),
 *   padded to its length by splitting runs ([rlePadded]) — so a row whose row form changes is written again in its
 *   segment alone, and the record, its offsets and the list's mark stay. The strip is named only inside the pan
 *   programs (no parameter is free to name it), so that write goes only while the list is withdrawn — its entries
 *   CLEARed first, SET again after (never rewritten under a table that still points at it).
 * - **The band forms:** row i in the lens band as `ContentKit.paintLensBand` paints it with i at the cursor, the rail's
 *   columns aside, each in a slot of its own size with slack ([slack]; the largest
 *   slot only for a row whose band form changed in the last staging, [assemble]'s `bandRoom`); and two spare slots of
 *   the largest size. A row whose band form changes is written
 *   into a free slot and switched by ONE write of its item-table word — the report's P1/P2 (fields 11–12) then name the
 *   slot the lens drew from, before the switch and after it; the old slot is retired ([retired]) until that write is
 *   acknowledged and then is the next spare.
 * - **The item table:** one u16 off4 per row, its band form's slot (`FIRMWARE.md` §6.3 LIST; kind 1's lookup).
 * - **The programs:** for each width k (the band and k rows on each side, capped at what the height shows) one notch
 *   down (step +1) and one up (step −1); the bound list's is [WHOLE], every row Main shows at the height (everything
 *   on the screen moves together),
 *   the probe's test widths are [WIDTHS]; and [Press], the tap's press. A pan has three per-lens tracks, none meeting
 *   another: the rows above the band and the rows below it — the strip drawn twice, one pitch apart —
 *   panned one pitch with ease-out over [t] steps at the period [period] ([timing], one per staging, from the whole
 *   list's area), and the band, where the leaving row's band form goes back to the list plane and dims over
 *   [MainPan.SWAP] steps, then the entering row's comes forward from there to the band's plane and brightens (dxL ≠ dxR),
 *   with no size change.
 *
 * **One program per direction serves every cursor** through the parameters, each computed by the rule its binding entry
 * carries (`FIRMWARE.md` §6.2 step 9: kind 0 the argument, kind 1 the item table's entry at c' + arg, kind 2 c' × pitch +
 * arg, c' the new cursor): P0 the upper strip's start y (kind 2), P1 the entering row's band form (kind 1 at c'), P2 the
 * leaving row's (kind 1 at c' − step), P3 the lower strip's start y (kind 2, the same pitch). A new cursor outside the
 * rows is an edge — the wrap included — and no program plays there (§6.4 "Main's wrap is this edge").
 *
 * END (`FIRMWARE.md` §5.4) of every program is level-0 backdrops and records drawn at level 15, so [paintEnd] puts the
 * pictures' RAW pixels into a lens picture: belief then equals what the lens drew byte for byte — from the PHONE'S OWN
 * COPY of the staged records, never from Main's live paint: a row older than Main's truth still gives a
 * COMMIT, and the ordinary repaint that follows brings the changed cell. A picture is found by the off4 the parameters
 * name, so a fire that drew a retired band slot is painted from that slot's picture.
 *
 * A window's list stages the same strip in the other [form]
 * ([ListForm.STRIP_WINDOWS], [assembleWindow]): the strip and its two pan slots alone, laid out down from the wheel block's
 * base, every pan drawing the strip as source windows at pitch +rowH and the entering row's ROW form in the band — no band
 * forms, no item table, no press, no wrap record. The shell stages one for the window's list in front at stage 5 (glasses list 1).
 *
 * C4 (`FIRMWARE.md` §8.9): Main on text rows (ladder stage 6, an effect of [ScrollEffects.ROWS_EFFECTS]) stages none of the
 * pictures above — its records ([textRows]), the press drawn from the band's records and two pan slots ([assembleRows]); every
 * parameter is kind 3 or 0, the list names no item table, a changed row's records are written in place with the list withdrawn
 * ([restageRows]), and the phone's own copy is [rowPics], never sent. Where text rows are given up it is as above, whole.
 */
class ListStaging private constructor(
    val layout: Layout,
    /** The planes in force: Main's list at [listD], its band at [bandD] (`Shell.updatePlanes`; the left lens at x − d). */
    val listD: Int,
    val bandD: Int,
    val rows: Int,
    val cacheSize: Int,
    /** Every program's period in OS ticks and the pans' steps ([timing] of the whole list's area at this height). */
    period0: Int,
    t0: Int,
    /** The region the records lie in, `[regionStart, regionEnd)`. */
    val regionStart: Int,
    val regionEnd: Int,
    /** The one strip slot at every cache size — a row-form change is written into its segments with the list
     *  withdrawn. Null on a text-row staging ([strip] refuses there: nothing on the glasses draws one). */
    private val strip0: Picture?,
    /** Each row's band form as the item table names it now (a re-stage moves a row to another slot, [apply]). */
    val bands: MutableList<Picture>,
    /** The item table's off4 and its entries (each band form's slot, a u16 off4), as the glasses were last sent them. */
    val items4: Int,
    val itemOffs: IntArray,
    /** Band slots no table names: a re-stage writes into one ([spares]: byte offset to size). */
    private val spares: MutableMap<Int, Int>,
    pans0: List<Pan>,
    /** Main's press; null on a window list (its tap entry is report-only). */
    private val press0: Press?,
    /** What goes into the cache, in write order; [end] is the byte past the last. */
    val blobs: List<Blob>,
    /** Strip row s shows Main's row [stripRow]`[s]` (−1: a blank margin row). */
    private val stripRow: IntArray,
    /** The `Animations` rows the pans were made for; null: the fixed rule (the probes). */
    motion0: ScrollMotion? = null,
    /** Row slack: per row, the largest row-form RLE this staging has seen (its first paint's, then every re-stage's). */
    val seenMax: IntArray = IntArray(0),
    /** The wrap's own record where Main wraps — the `rowsAbove + rowsBelow + 2` rows a pan across either end shows
     *  ([wrapRow]), drawn only by the wrap's pans ([wrapPan]) in slot 1; null where Main does not wrap. */
    val wrap: Picture? = null,
    private val wrapRow: IntArray = IntArray(0),
    /** What every pan is made from ([ScrollEffects.program]), kept for a re-make ([remake]). */
    private val staged: ScrollEffects.Staged,
    /** The two pan slots' byte offsets — the pans in force in [activeProgs], the other free for a re-make — or null
     *  where the region holds only the pans' own (a change of the scroll rows is then a full staging). */
    val progSlots: IntArray? = null,
    /** Each pan slot's size: the largest effect's pans and table at this staging's T, with slack ([slack]). */
    val progSlot: Int = 0,
    /** The stage-5 form — a ring strip, its margins [margin] = k + 1 rows of
     *  the other end each side, no [wrap] record, the list bound with LIST-RING ([boundList]); only where Main's paint wraps
     *  (more rows than it shows) and EFFECTS is in force. False: the plain form (a [wrap] record where Main wraps). */
    val ring: Boolean = false,
    /** EFFECTS was in force when this staging was made (the link state's, [build]'s `stage5`) — its
     *  programs carry the fast DRAW path's fit ([ScrollEffects.timing]), and where Main's paint wraps its form is the ring
     *  ([ring]). False: C2's fit and the plain form. The shell drops a staging whose [stage5] is not EFFECTS in force now. */
    val stage5: Boolean = false,
    /** What the pans in force draw for the asked effect ([motion]'s) — Crush's or Flip's version-2 program
     *  at stage 5, or the fallback with its reason ([ScrollEffects.Plays]). */
    plays0: ScrollEffects.Plays = ScrollEffects.Plays(ScrollEffect.DEPTH, false),
    /** What the staging holds — Main's band forms, item table and press ([ListForm.MAIN_BANDS]), or a window
     *  list's strip and pan slots alone ([ListForm.STRIP_WINDOWS], [assembleWindow]). */
    val form: ListForm = ListForm.MAIN_BANDS,
    /** The records rule ([ScrollEffects.hasRecords]): the effect whose records this staging holds, laid last in
     *  it ([ScrollEffects.EffectRecords]: Matrix's rain, Scramble's cells), or null — a change into or out of it
     *  is a full staging ([remake]). */
    val recordEffect: ScrollEffect? = null,
    /** The cells a step of Scramble's draws on these rows (the fit's cell term, [ScrollEffects.timing]); 0 for
     *  any staging without Scramble's records. */
    private val cellsStep: Int = 0,
    /** Why this staging gave its text rows up (stage 5's form while ROWS is in force for Main); null otherwise. */
    val rowsRefused: String? = null,
    /** The text rows were asked for this staging (ROWS in force for Main when it was made: the gate's token, or
     *  its refusal in [rowsRefused]) — a change of effect onto text rows then stages again whole ([recordsRule]). ROWS in
     *  force changes only at a session start, which stages Main again. */
    val rowsAsked: Boolean = false,
    /** On a text-row staging (`FIRMWARE.md` §8.9), the phone's own picture of each record as it was made — Main's n
     *  row forms, then its n band forms ([ScrollEffects.TextRows.recs]' order) — never sent: belief's END ([paintRows]) and
     *  the re-stage's compare read them, in the raw 8-bit pixels the live paint writes. Empty otherwise. */
    private val rowPics: MutableList<Gray8> = ArrayList(),
) {
    /** §8.9 "A long list": which of the list's rows the tables name — [rows] is then the window's 64 SLOTS, every row index
     *  of this staging a slot, and only the tables are in the window's order; null: the whole list, a slot its row. */
    val window: RowWindow? get() = staged.rows?.window
    /** A document's lines' shape (`FIRMWARE.md` §8.9 "A document on text rows"); null for a list. */
    val docShape: DocShape? get() = staged.doc
    /** The rows the glasses' list has: [rows], or a window's bound ones; and the list's own. */
    val count: Int get() = window?.count ?: rows
    val total: Int get() = window?.total ?: rows
    /** The strip — a picture staging's and a window list's; a text-row staging holds none. */
    val strip: Picture get() = strip0 ?: throw LintError("a text-row staging holds no strip (FIRMWARE.md §8.9)")

    /** The tap's press — Main's alone (a window list stages none). */
    val press: Press get() = press0 ?: throw LintError("a window list stages no press (K1-2: its tap entry is report-only)")

    /** The rows whose picture changed since this staging's first paint (by what was painted, not by window); none on a
     *  text-row staging ([seenMax] is empty there: a picture staging after it starts with the rooms of its own first paint). */
    val changed = BooleanArray(seenMax.size)

    /** Per row, the largest band form (encoded bytes) it has drawn in this staging once its band form
     *  changed — its first paint's included — or 0 while it has not changed: carried into the next staging by window
     *  ([ListBinding.bandRoomFor]), where that row's band slot is the largest one. */
    val bandSeen = IntArray(rows)

    /** Every program's period in OS ticks and the pans' steps — the staging's, then a programs switch's ([switchTo]). */
    var period: Int = period0
        private set
    var t: Int = t0
        private set
    /** The pans in force (a programs switch replaces them, [switchTo]). */
    var pans: List<Pan> = pans0
        private set
    /** The `Animations` rows the pans in force were made for; null: the fixed rule (the probes). */
    var motion: ScrollMotion? = motion0
        private set
    /** What the pans in force draw (their effect, version, and why a fallback plays) — the staging's, then a
     *  programs switch's ([switchTo]). The list's pitch follows it ([pitch]). */
    var plays: ScrollEffects.Plays = plays0
        private set

    /** One notch's motion on a bound list — [lengthMs] (`Scroll length`), [frames]
     *  (`Scroll frames`, 0 = Auto), [effect] (`Scroll effect`) and [trails] (`Trails` on and DamageCaps bit 20 reported,
     *  `FIRMWARE.md` §14.9: the version-2 pans' level-0 tracks take the decay, [ScrollEffects.Plays.trailed]). */
    data class ScrollMotion(val lengthMs: Int, val frames: Int, val effect: ScrollEffect = ScrollEffect.DEFAULT, val trails: Boolean = false) {
        /** In words, for the notes: "Depth 300 ms Auto", "… Trails" with them. */
        fun words(): String = "${effect.word} $lengthMs ms ${if (frames == 0) "Auto" else "$frames frames"}${if (trails) " Trails" else ""}"
        companion object {
            /** `ShellSettings`' defaults: 300 ms, Auto, Depth (T 6 at P 46 at height 352; decisions AY.7, AZ.7). */
            val DEFAULT = ScrollMotion(300, 0)
        }
    }

    /** One picture Main's painters drew: [raw] as painted (8-bit; what [paintEnd] puts into belief), [levels] what the
     *  glasses decode, [encoded] the v2 record (`[w u16][h u16][RLE]`, `FIRMWARE.md` §4) at the byte offset [off] in a
     *  slot of [slot] bytes. The strip's [segOff] / [segLen] are its rows' segments inside the record. [raw], [levels]
     *  and [encoded] change in place at a re-stage ([apply]). */
    class Picture internal constructor(val name: String, val raw: Gray8, val levels: ByteArray, encoded: ByteArray,
        val off: Int, val slot: Int, val segOff: IntArray? = null, val segLen: IntArray? = null) {
        var encoded: ByteArray = encoded
            internal set
        val off4: Int get() = off / 4
        /** The record as a program names it; its read range is the whole slot (a re-stage changes the length inside it). */
        val record: Motion.Source.Record get() = Motion.Source.Record(off4, raw.w, raw.h, slot)
    }

    /** One cache write's worth: [bytes] padded to the next 4-byte boundary with explicit zeros (the live cache is not
     *  zeroed), at the byte offset [off]. */
    class Blob(val name: String, val off: Int, val bytes: ByteArray, val raw: Gray8?)

    /** A parameter's rule (`FIRMWARE.md` §6.2 step 9): [kind] 0 = [arg]; 1 = the item table's entry at c' + [arg];
     *  2 = c' × pitch + [arg]. */
    class Rule(val kind: Int, val arg: Int)

    /** The pan of width [k] (as asked) one notch in [step] (+1 down, −1 up): [kA] / [kB] rows above and below the band
     *  move, [areasL] / [areasR] the tracks' areas on each lens. */
    class Pan(val k: Int, val kA: Int, val kB: Int, val step: Int, val program: MotionProgram, val rules: List<Rule>,
              /** The record it draws: 0 the [strip], [WRAP_STRIP] the [wrap]'s. */
              val strip: Int = 0,
              /** The list's pitch its kind-2 rules are made for (−rowH; +rowH for Crush, `ScrollEffects.pitch`). */
              val pitch: Int) {
        val areasL: List<Rect> get() = program.tracks.map { it.areaL }
        val areasR: List<Rect> get() = program.tracks.map { it.areaR }
        fun areas(left: Boolean) = if (left) areasL else areasR
        /** Pixels one step repaints per lens (the step's cost on the glasses goes with it). */
        val areaPx: Int get() = program.tracks.sumOf { it.areaL.w * it.areaL.h }
        val prog4: Int get() = program.at
    }

    /** The tap's press (`FIRMWARE.md` §6.4 "The tap press", §6.9): the band row at the cursor (P0, kind 1
     *  at c' — a tap's c' is the cursor) moved one more depth notch forward, from [bandD] to [pressD], over [PRESS_T]
     *  steps; the lens then holds it until the slot's DISCARD after the act's first frame. No size change. */
    class Press(val pressD: Int, val program: MotionProgram, val rules: List<Rule>) {
        fun areas(left: Boolean) = program.tracks.map { it.area(left) }
        val prog4: Int get() = program.at
    }

    /** The period the bound list's entries are SET with — the fit's [period] after a staging, then the
     *  measured steps' ([Shell]'s adaptive period). The records do not change with it; under Auto the pans are
     *  re-made for its steps ([remakeOwed], [remake]) where a spare pan slot exists. */
    var periodInForce: Int = period

    /** The list's pitch: the pans' in force (+rowH while Crush plays, −rowH otherwise; S6, `FIRMWARE.md` §7.11). */
    val pitch: Int get() = pans.first().pitch
    /** The strip's rows before row 0 (and after the last): the rows Main shows past an end, k — one more on a ring strip
     *  (at v = n the lower track reads strip row n + M + k). Every rule's P0 and P3 take it. */
    val margin: Int get() = layout.rowsAbove + if (ring) 1 else 0
    val start: Int get() = blobs.minOf { it.off }
    /** The byte past the staging's layout: its last record, or the spare pan slot past it. */
    val end: Int get() = maxOf(blobs.maxOf { it.off + it.bytes.size }, progSlots?.let { it[1] + progSlot } ?: 0)
    val bytes: Int get() = blobs.sumOf { it.bytes.size }
    /** The region's bytes past Main's layout, `[end, regionEnd)` — nothing of Main's is ever written there (a
     *  re-stage writes inside its slots, a re-make into the spare pan slot), so it is constant for the staging's life:
     *  what a window list and the wheel's block may be laid out in. */
    val freeSpan: Int get() = regionEnd - end

    /** The pan for width [k] (capped as built) and [step], drawing the strip (not the wrap's record). */
    fun pan(k: Int, step: Int): Pan {
        // a document's two pans differ by their step alone (`FIRMWARE.md` §7.11 "A document")
        if (form == ListForm.DOCUMENT) return pans.firstOrNull { it.step == step } ?: throw LintError("the document's staging holds no pan in step $step")
        val kA = minOf(k, layout.rowsAbove); val kB = minOf(k, layout.rowsBelow)
        return pans.firstOrNull { it.kA == kA && it.kB == kB && it.step == step && it.strip == 0 }
            ?: throw LintError("Main's staging holds no pan of $kA/$kB rows in step $step")
    }

    /** The wrap's pan in [step] — the whole list's tracks drawing [wrap] — or null where Main does not wrap. Null on
     *  a ring staging too: it holds no wrap record, its wrap notch fires on the glasses, and an
     *  edge reported there goes as the shell's frames, as at 416 and 480. */
    fun wrapPan(step: Int): Pan? = pans.firstOrNull { it.strip == WRAP_STRIP && it.step == step }

    /** PLAY's P0..P3 for [pan] landing on the new cursor [cPrime], by each parameter's rule — null at an edge (a new
     *  cursor, or an item, outside the rows: no local motion there). A kind-2 value outside s16 is the firmware's 12. */
    fun params(pan: Pan, cPrime: Int): IntArray? = paramsBy(pan.rules, cPrime, pan.pitch, pan.step)

    /** Decisions AZ.4: Main wraps here — its strip's margins hold the other end's rows (none blank), one more at each end.
     *  (A ring staging's wrap is the glasses' own: no wrap record, so false there.) */
    val wraps: Boolean get() = wrap != null

    /**
     * PLAY's P0..P3 for [pan] across the wrap — from the end row to the row just past it, [cPrime] −1 (an
     * up notch from row 0) or [rows] (a down notch from the last row) — or null where Main does not wrap or [cPrime] is not
     * that. A kind-1 parameter names the other end's row (the item at c' mod [rows]); a kind-2 one takes c' unwrapped, and
     * the strip's extra margin row is what it shows at the last step — so END is Main's own paint at the wrapped row, the
     * picture slides one row as at every other notch, and the lens's cursor is the answer's to set (its DISCARD names it).
     */
    fun wrapParams(pan: Pan, cPrime: Int): IntArray? {
        if (wrap == null || pan.strip != WRAP_STRIP || (cPrime != -1 && cPrime != rows) || cPrime - pan.step !in 0 until rows) return null
        val c = cPrime - pan.step
        // the wrap record holds rows (n−1−rowsAbove … n−1, 0 … rowsBelow); the start cursor's row sits at index
        // rowsAbove (the last row, a notch down) or rowsAbove + 1 (row 0, a notch up)
        val idx = if (pan.step > 0) layout.rowsAbove else layout.rowsAbove + 1
        return intArrayOf(layout.lens.y - idx * layout.rowH, s16(itemOffs[cPrime.mod(rows)]), s16(itemOffs[c]), layout.lens.bottom - (idx + 1) * layout.rowH)
    }

    /** [step]: the notch's (+1, −1; 0 for the press, which does not move the cursor) — kind 3 is the cursor
     *  before the move, c' − [step] (`FIRMWARE.md` §7.8). */
    private fun paramsBy(rules: List<Rule>, cPrime: Int, pitch: Int, step: Int = 0): IntArray? {
        if (cPrime !in 0 until count) return null
        val p = IntArray(4)
        for ((i, r) in rules.withIndex()) p[i] = when (r.kind) {
            CfwModes.KIND_ARG -> r.arg
            CfwModes.KIND_ITEM -> { val j = cPrime + r.arg; if (j !in 0 until rows) return null; s16(itemOffs[j]) }
            CfwModes.KIND_PITCH -> (cPrime * pitch + r.arg).also { if (it !in Short.MIN_VALUE..Short.MAX_VALUE) throw LintError("P$i = $it is outside s16 — refused (12)") }
            CfwModes.KIND_CURSOR -> ((if (ring) Math.floorMod(cPrime - step, rows) else cPrime - step) + r.arg).also { if (it !in Short.MIN_VALUE..Short.MAX_VALUE) throw LintError("P$i = $it is outside s16 — refused (12)") }
            else -> throw LintError("a parameter rule of kind ${r.kind}")
        }
        return p
    }

    /** END([pan], [p]) on one lens's [pic], as the firmware writes it into that lens's shadow at the PLAY or COMMIT
     *  (`FIRMWARE.md` §5.4, §6.5): per track its level backdrop, then its last segment's final state, clipped to its area. */
    fun paintEnd(pan: Pan, p: IntArray, left: Boolean, pic: Gray8) = paintState(pan.program, p, left, pic, start = false)

    /** END of the program at [prog4] (a pan or the press) — the bound list's [BoundList.paintEnd]. */
    fun paintEndOf(prog4: Int, p: IntArray, left: Boolean, pic: Gray8) = paintState(programAt(prog4), p, left, pic, start = false)

    /** Every track's state before step 1 (its first segment at j = 0) — what the lens shows if step 1 drew nothing new. */
    fun paintStart(pan: Pan, p: IntArray, left: Boolean, pic: Gray8) = paintState(pan.program, p, left, pic, start = true)

    fun programAt(prog4: Int): MotionProgram = if (press0?.prog4 == prog4) press0.program
        else (pans.firstOrNull { it.prog4 == prog4 } ?: retiredPans.firstOrNull { it.prog4 == prog4 })?.program
            ?: throw LintError("Main's staging holds no program at off4 $prog4")

    private fun paintState(program: MotionProgram, p: IntArray, left: Boolean, pic: Gray8, start: Boolean) {
        val segs = program.resolve(p, staticOnly = false)
        program.tracks.forEachIndexed { i, t ->
            val area = t.area(left)
            // Slide's and Fall's second band track draws over the first with no backdrop of its own
            when (val back = t.backdrop) {
                is Motion.Backdrop.Level -> pic.fillRect(area, back.code * 17)
                is Motion.Backdrop.None -> {}
                // Trails' decay (§14.2): step T is a level-0 fill; before it the trail is no picture the phone models (§14.3)
                is Motion.Backdrop.Decay -> pic.fillRect(area, 0)
                else -> throw LintError("Main's programs use level, decay or no backdrops")
            }
            val s = (if (start) segs[i].firstOrNull { it.verb != Motion.WAIT } else segs[i].lastOrNull { it.verb != Motion.WAIT })
                ?: return@forEachIndexed
            // Matrix's rain (reveal 0) lights no cell at step T — every head is at R + trail (§7.6) — and leaves
            // what is under it: END draws nothing of it (the state before step 1 likewise holds nothing it drew)
            if (s.verb == Motion.GLYPHS && s.kind == Motion.RAIN && s.rain?.reveal == 0) return@forEachIndexed
            // Scramble's cells draw nothing before step 1, and at step T every cell is settled (s_c + N ≤ n, §7.6)
            // on its new code 32 — no fill, no glyph: END holds nothing of them. A list settling on another code is not Main's
            if (s.verb == Motion.GLYPHS && s.kind == Motion.CELLS) {
                if (s.cells!!.lists[s.aux0].cells.any { it.new != 32 }) throw LintError("Main's cells settle on code 32 (nothing drawn), not ${s.cells.lists[s.aux0].cells.first { it.new != 32 }.new}")
                return@forEachIndexed
            }
            // a text-row track at END — its leaving rows (role 1) draw nothing (every glyph is past its noise, s + N ≤
            // n, and role 1 draws no PIECE or FILL); the others draw their rows at rest, which are Main's pictures of the rows
            // named, pixel for pixel (`RowRecords.describe` refuses a row otherwise): drawn from the staging's own copies
            if (s.verb == Motion.GLYPHS && s.kind == Motion.ROWS) { paintRows(t, s, left, pic, start); return@forEachIndexed }
            if (s.verb != Motion.DRAW || s.kind != Motion.KIND_RECORD) throw LintError("Main's programs draw records")
            val own = t.perLens && !left
            val x = (if (own) s.xR else s.xL) + (if (start) 0 else if (own) s.dxR else s.dxL)
            val y = s.y + (if (start) 0 else s.dy)
            val pc = pictureAt(s.src) ?: throw LintError("no picture of Main's at off4 ${s.src}")
            // a version-2 DRAW's source window (`FIRMWARE.md` §7.5: rows aux0 .. aux0 + aux1 − 1, aux1 0 the whole
            // record) and a scaled height (§6.6) or width (§7.5) at its first or last state, placed by its anchors
            val r0 = if (s.aux1 != 0) s.aux0 else 0
            val h = if (s.aux1 != 0) s.aux1 else pc.raw.h
            val w = pc.raw.w
            val hOut = if (s.h0 != 0 || s.h1 != 0) (if (start) s.h0 else s.h1) else h
            val wOut = if (s.w0 != 0 || s.w1 != 0) (if (start) s.w0 else s.w1) else w
            val lvl = if (start) s.lvl0 else s.lvl1
            if (r0 == 0 && h == pc.raw.h && hOut == h && wOut == w) blit(pic, pc, x, y, area, lvl, s.opt)
            else {
                val x0 = when ((s.anchor shr 2) and 3) { 1 -> x + ((w - wOut) shr 1); 2 -> x + w - wOut; else -> x }
                blitMapped(pic, pc, x0, Motion.anchoredY(y, h, hOut, s.anchor and 3), r0, h, wOut, hOut, area, lvl, s.opt)
            }
        }
    }

    /** [s], a ROWS segment of [t] (resolved), at END on one lens: row i of the segment (§8.4: (first + i) mod n on
     *  a RING table, nothing past an end on a plain one) drawn as the phone's own picture of its record ([rowPics]) at
     *  (X, Y + i·pitch), clipped to the track's area, its 0 pixels not drawn (§8.5: a source 0 is never drawn), at lvl1 as
     *  [blit] draws (the raw pixels at 15). Before step 1 is not modeled (nothing asks it). */
    private fun paintRows(t: Motion.Track, s: MotionProgram.Resolved, left: Boolean, pic: Gray8, start: Boolean) {
        val tr = staged.rows ?: throw LintError("a text-row segment in a staging that holds no text rows")
        if (start) throw LintError("the state before step 1 of a text-row program is not modeled (END only)")
        if ((s.aux1 shr 8) and 3 == Motion.ROLE_OUT) return
        val table = when (s.src) { tr.rows.off4 -> tr.rows; tr.bands.off4 -> tr.bands; else -> throw LintError("a text-row segment names off4 ${s.src}, not Main's tables") }
        val area = t.area(left)
        val own = t.perLens && !left
        val x = if (own) s.xR + s.dxR else s.xL + s.dxL
        val y = s.y + s.dy
        val first = s16(s.aux0)
        val n = table.rows.size
        for (i in 0 until (s.aux1 and 0x3F)) {
            val r = first + i
            val q = if (table.ring) Math.floorMod(r, n) else if (r in 0 until n) r else continue
            val k = tr.window?.slotAt(q) ?: q
            rowPicture(pic, rowPics[if (table === tr.rows) k else rows + k], x, y + i * table.pitch, area, s.lvl1)
        }
    }

    /** [g] at ([x0], [y0]) clipped to [clip], its level-0 pixels leaving the lens's level as it is; the raw pixels at
     *  [lvl] 15, else ⌊c·lvl / 15⌋ ([paintRows]). A faint raw pixel (level 0: a host-drawn glyph's edge, a PIECE's) over
     *  a level-0 pixel at [lvl] 15 is taken raw — the lens shows level 0 either way, and the phone's own paint holds that
     *  raw value, so a belief without it would differ from the paint where the lens does not and draw it again. */
    private fun rowPicture(pic: Gray8, g: Gray8, x0: Int, y0: Int, clip: Rect, lvl: Int) {
        for (yy in maxOf(clip.y, y0, 0) until minOf(clip.bottom, y0 + g.h, pic.h))
            for (xx in maxOf(clip.x, x0, 0) until minOf(clip.right, x0 + g.w, pic.w)) {
                val v = g[xx - x0, yy - y0]
                val c = Pack.level(v)
                if (c != 0) pic[xx, yy] = if (lvl == 15) v else (c * (lvl and 0x0F) / 15) * 17
                else if (v != 0 && lvl == 15 && Pack.level(pic[xx, yy]) == 0) pic[xx, yy] = v
            }
    }

    /** [pc]'s rows [r0], [r0] + [h]) drawn [wOut] × [hOut] at ([x0], [y0]) clipped to [clip]: output row r takes
     *  source row r0 + ⌊(2r + 1)·h / (2·hOut)⌋, output column c source column ⌊(2c + 1)·w / (2·wOut)⌋ (`FIRMWARE.md` §6.6,
     *  §7.5's maps); levels as [blit]. */
    private fun blitMapped(pic: Gray8, pc: Picture, x0: Int, y0: Int, r0: Int, h: Int, wOut: Int, hOut: Int, clip: Rect, lvl: Int, opt: Int) {
        val raw = lvl == 15 && opt and 0x30 == 0
        val w = pc.raw.w
        for (yy in maxOf(clip.y, y0, 0) until minOf(clip.bottom, y0 + hOut, pic.h)) {
            val sy = r0 + ((2L * (yy - y0) + 1) * h / (2L * hOut)).toInt()
            for (xx in maxOf(clip.x, x0, 0) until minOf(clip.right, x0 + wOut, pic.w)) {
                val sx = ((2L * (xx - x0) + 1) * w / (2L * wOut)).toInt()
                if (raw) { pic[xx, yy] = pc.raw[sx, sy]; continue }
                val c = pc.levels[sy * w + sx].toInt()
                if (opt and 0x10 != 0 && c == 0) continue
                pic[xx, yy] = ((if (opt and 0x20 != 0) 15 - c else c) * (lvl and 0x0F) / 15) * 17
            }
        }
    }

    private fun pictureAt(off4: Int): Picture? = if (strip0?.off4 == off4) strip0
        else if (wrap?.off4 == off4) wrap
        else bands.firstOrNull { it.off4 == off4 } ?: retired[off4]

    /** Band forms a switch has replaced, by off4, kept until the switch's write is acknowledged ([release]): a report from a
     *  fire before the switch names them, and its COMMIT's END draws them. */
    val retired = HashMap<Int, Picture>()

    /** [pc] at ([x0], [y0]) clipped to [clip] at level [lvl]: the raw pixels at 15 with no option bits (what END always
     *  is), else §2's v1 LUT over its levels (a step's intermediate level). */
    private fun blit(pic: Gray8, pc: Picture, x0: Int, y0: Int, clip: Rect, lvl: Int, opt: Int) {
        val raw = lvl == 15 && opt and 0x30 == 0
        for (yy in maxOf(clip.y, y0, 0) until minOf(clip.bottom, y0 + pc.raw.h, pic.h))
            for (xx in maxOf(clip.x, x0, 0) until minOf(clip.right, x0 + pc.raw.w, pic.w)) {
                val sx = xx - x0; val sy = yy - y0
                if (raw) { pic[xx, yy] = pc.raw[sx, sy]; continue }
                val c = pc.levels[sy * pc.raw.w + sx].toInt()
                if (opt and 0x10 != 0 && c == 0) continue
                pic[xx, yy] = ((if (opt and 0x20 != 0) 15 - c else c) * (lvl and 0x0F) / 15) * 17
            }
    }

    // ---------------------------------------------------------------------------------------- the bound list
    /**
     * Main's list as the glasses bind it (`FIRMWARE.md` §6.3): list [LIST] in slot [SLOT], [rows] rows at
     * [pitch], the item table, and three entries — id 4 (UPROLL, the next row: `EV_SCROLL_BOTTOM`) the pan down, id 5
     * (DOWNROLL) the pan up, both of the whole list ([WHOLE]), and the tap entry with the press, all at [period]. Which form of the tap entry is SET is
     * `Taps`' (the rules, §6.7: none under `phone`, report-only under `report`, this one under `glasses`). [mark] is this
     * staging's identity (a full re-stage makes a new one; a row re-staged keeps it, P9). The item table is the one
     * as last sent ([itemOffs]); [BoundList.paintEnd] paints END from the picture each parameter names; [previous] (the
     * list before the last band switch, until its write is acknowledged) lets a report from a fire before the switch be
     * named ([BoundList.names]). The list's number and its entries' numbers are its binding's values
     * ([list], [entryIds] in the order down, up, tap; Main's [LIST] and [ENTRIES]).
     */
    fun boundList(mark: Int, previous: BoundList? = null, list: Int = LIST, entryIds: IntArray = ENTRIES): BoundList {
        // a document's scroll entries step its lines a notch (`FIRMWARE.md` §7.11 "A document"); a list's ±1
        val doc = staged.doc
        val down = pan(WHOLE, doc?.step ?: 1); val up = pan(WHOLE, -(doc?.step ?: 1))
        fun params(rules: List<Rule>) = rules.map { CfwModes.BindParam(it.kind, it.arg) }
        // a window list stages no press — its tap entry is report-only under `glasses` too
        // (`LocalRules.tapEntry` then SETs it as it is), and it has no item table (LIST's items 0xFFFF). Nor has a
        // text-row staging — its programs name their rows by the cursor (kind 3)
        val tap = press0?.let { BoundList.Entry(entryIds[2], CfwModes.EV_TAP, 0, periodInForce, it.prog4, params(it.rules), it.program) }
            ?: BoundList.Entry(entryIds[2], CfwModes.EV_TAP, 0, periodInForce, CfwModes.PROG_NONE, List(4) { CfwModes.BindParam(CfwModes.KIND_ARG, 0) }, null)
        val entries = listOf(
            BoundList.Entry(entryIds[0], CfwModes.EV_UPROLL, BoundList.rowStep(CfwModes.EV_UPROLL) * (doc?.step ?: 1), periodInForce, down.prog4, params(down.rules), down.program),
            BoundList.Entry(entryIds[1], CfwModes.EV_DOWNROLL, BoundList.rowStep(CfwModes.EV_DOWNROLL) * (doc?.step ?: 1), periodInForce, up.prog4, params(up.rules), up.program),
            tap,
        )
        // the pans' own pitch (S6) — a list made after a switch between the two pitch forms has the other one, so
        // the rules write its LIST (a fresh mark) ahead of the SETs in the switch's batch (`LocalRules.front`)
        return BoundList(list, SLOT, count, down.pitch, mark, items4, if (items4 == CfwModes.ITEMS_NONE) null else itemOffs.copyOf(), entries,
            paintEnd = { left, prog4, p, pic -> paintEndOf(prog4, p, left, pic) }, ring = ring, effects = stage5).also { it.previous = previous }
    }

    // -------------------------------------------------------------------------------------- re-staging a row
    /** One write of a re-stage: [bytes] at the byte offset [off] (4-aligned, a multiple of 4 long). */
    class Write(val off: Int, val bytes: ByteArray, val what: String)

    /** A band form's move: its new record written into the free slot at [off] ([slot] bytes), then [switch] — the one
     *  item-table word that names it (two u16 entries, the other one unchanged) — after it in the same flush. */
    class BandMove internal constructor(val row: Int, internal val g: Gray8, val encoded: ByteArray, val off: Int, val slot: Int,
        val write: Write, val switch: Write, val oldOff4: Int)

    /** Row [row]'s pictures painted again ([build]'s painters and relay): [Same] when they are what the glasses were last
     *  sent; [Changed] with what puts them on the glasses — [strip] its row form's segments (in place, written only while
     *  the list is withdrawn) and [band] its band form's move; [Outgrown] when a segment no longer fits or no free slot
     *  holds the band form (a full staging, a new mark). */
    sealed class Restage {
        object Same : Restage()
        class Changed(val row: Int, val strip: List<Write>, internal val stripRows: List<Pair<Int, Gray8>>, val band: BandMove?,
                      /** The strip's segment lengths when its tail was laid out again, else null. */
                      internal val relaid: IntArray? = null,
                      /** The row's writes into the wrap's record, its pictures there, and that record's segment
                       *  lengths when its tail was laid out again. */
                      val wrapWrites: List<Write> = emptyList(), internal val wrapRows: List<Pair<Int, Gray8>> = emptyList(),
                      internal val wrapRelaid: IntArray? = null,
                      /** The row's text-row records written in place, and the records (index into the text rows'). */
                      val rowWrites: List<Write> = emptyList(), internal val rowRecs: List<Pair<Int, Motion.RowRecord>> = emptyList(),
                      /** The phone's own pictures of those records ([rowPics]' index). */
                      internal val rowForms: List<Pair<Int, Gray8>> = emptyList(),
                      /** A rebase's window ([rebase]): its two tables are the last two of [rowWrites]. */
                      internal val window: RowWindow? = null) : Restage() {
            /** In write order: the strip's segments, the wrap record's, the band form, its switch (last: it names the rest) —
             *  or, on a text-row staging, its records' writes alone. */
            val writes: List<Write> get() = strip + wrapWrites + rowWrites + listOfNotNull(band?.write, band?.switch)
            val bytes: Int get() = writes.sumOf { it.bytes.size }
        }
        class Outgrown(val why: String) : Restage() { override fun toString() = "Outgrown($why)" }
    }

    /** Whether the row-form rect of [g] at ([x], [y]) — a row a compose just painted
     *  beside the band, at this staging's layout — holds row [row]'s picture as the glasses were last sent it (the strip's
     *  copy, the first strip row that shows it; on a text-row staging the phone's own picture of its record). Bytes
     *  the paint already made, compared line by line; null where no picture shows [row] or the rect leaves [g]. */
    fun stagedRowIs(row: Int, g: Gray8, x: Int, y: Int): Boolean? {
        val h = staged.doc?.lineH ?: layout.rowH
        val (raw, s) = if (staged.rows != null) (if (row in 0 until rows) rowPics[row] to 0 else return null)
            else strip.raw to (stripRow.indexOf(row).takeIf { row >= 0 && it >= 0 } ?: return null)
        val w = raw.w
        if (x < 0 || y < 0 || x + w > g.w || y + h > g.h) return null
        for (k in 0 until h) {
            val at = (y + k) * g.w + x
            val st = (s * h + k) * w
            if (!java.util.Arrays.equals(g.pix, at, at + w, raw.pix, st, st + w)) return false
        }
        return true
    }

    /** On a text-row staging, whether the band a compose painted at ([x], [y]) of [g] is the phone's own picture of
     *  row [row]'s band record; null on a picture staging (a window's strip holds no band), or where the rect leaves [g]. */
    fun stagedBandIs(row: Int, g: Gray8, x: Int, y: Int): Boolean? {
        if (staged.rows == null || staged.doc != null || row !in 0 until rows) return null
        val b = rowPics[rows + row]
        if (x < 0 || y < 0 || x + b.w > g.w || y + b.h > g.h) return null
        return (0 until b.h).all { k -> java.util.Arrays.equals(g.pix, (y + k) * g.w + x, (y + k) * g.w + x + b.w, b.pix, k * b.w, (k + 1) * b.w) }
    }

    /** Re-paints row [row] (its row form at every strip row that shows it, its band form) and compares the raw pixels
     *  with what the glasses were last sent. [force]: the writes even when nothing changed (a write that failed). */
    fun restage(row: Int, view: WindowView.ListView, kit: ContentKit, relay: (Gray8, () -> Unit) -> Unit, force: Boolean = false,
                /** The cached text the row is painted through again for its text-row records (a text-row staging). */
                runs: wm.damage.core.comp.CachedText? = null): Restage {
        if (row !in 0 until rows) throw LintError("${rowNames(form).first} has no row $row to re-stage (it stages $rows)")
        val tr = staged.rows ?: return restagePictures(row, view, kit, relay, force)
        // on a text-row staging a changed row's records are written in place, in their room ([recordRoom],
        // [wordsRoom]); a record that cannot be (no room, a face the face block lacks) stages Main again whole
        return try { restageRows(tr, row, view, kit, relay, runs, force) }
            catch (e: LintError) { Restage.Outgrown("row $row's text-row records cannot be written in place (${e.message}): ${rowNames(form).first} is staged again whole") }
    }

    /** [restage] on a text-row staging — row [row]'s row form and band form painted again (through [ct]'s survey,
     *  each paint recorded; without it through [relay]) and each compared with the phone's own picture of its record; the
     *  record of one that draws otherwise ([force]: both) made again from its paint against the staged face block and
     *  written at its place, nothing else. A small picture the block does not hold (a title's first curly quote,
     *  drawn by the host; a letter the block lacks, [RowRecords.split]) is laid at the end of the record's own room. Refused
     *  (a LintError) where they do not fit it, or a face is not in the face block. A window's band form (§8.9) is
     *  painted again only for a row whose row form changed or the row under the cursor — a presenter may start a load from
     *  its lens paint (Files' thumbnails), and the round-robin's repaints would ask for one after another without end. */
    private fun restageRows(tr: ScrollEffects.TextRows, row: Int, view: WindowView.ListView, kit: ContentKit, relay: (Gray8, () -> Unit) -> Unit,
                            ct: wm.damage.core.comp.CachedText?, force: Boolean): Restage {
        fun recorded(dx: Int, dy: Int, paint: ((Gray8, () -> Unit) -> Unit) -> Gray8): Pair<Gray8, List<wm.damage.core.comp.PaintDraw>> {
            if (ct == null) return paint(relay) to emptyList()
            var drawn: MutableList<wm.damage.core.comp.PaintDraw>? = null
            val g = paint { tmp, b -> drawn = ArrayList<wm.damage.core.comp.PaintDraw>().also { d -> ct.survey(tmp, true, b, null, d) } }
            return g to movedPaint(drawn ?: throw LintError("its paint went past the cached text"), dx, dy)
        }
        val (rowName, bandName) = rowNames(form)
        val rowForm = recorded(-layout.content.x, 0) { via -> paintStripRow(view, layout, row, staged.doc?.lineH ?: layout.rowH, via) }
        val bandToo = form == ListForm.MAIN_BANDS || form == ListForm.STRIP_WINDOWS && (force || view.model.cursor == row || !rowForm.first.pix.contentEquals(rowPics[row].pix))
        val forms = listOf(Triple(rowName, row, rowForm)) + (if (!bandToo) emptyList() else
            listOf(Triple(bandName, rows + row, recorded(-layout.lens.x, -layout.lens.y) { via -> paintBandForm(view, kit, layout, row, via) })))
        val owed = forms.filter { (_, k, gp) ->
            force || !gp.first.pix.contentEquals(rowPics[k].pix) }
        if (owed.isEmpty()) return Restage.Same
        val ws = ArrayList<Write>()
        val recs = inPlace(tr, row, owed, ct, ws)
        return Restage.Changed(row, emptyList(), emptyList(), null, rowWrites = ws, rowRecs = recs, rowForms = owed.map { (_, k, gp) -> k to gp.first })
    }

    /**
     * The rebase (§8.9 "A long list"): the window moved to [to] — the rows it gains ([paint], their forms in [slots]'
     * order, painted from [to]'s own rows) made into records in the rooms of the rows it loses, and both tables in [to]'s order;
     * the face block and the pans stay. The pans are checked at every cursor of [to] first, on the records and the order as they
     * will be (§7.12's 80 %). Outgrown: a record past its room, a face the block lacks, a pan refused.
     */
    fun rebase(to: RowWindow, slots: List<Int>, paint: Paint, ct: wm.damage.core.comp.CachedText?): Restage {
        val tr = staged.rows ?: throw LintError("a rebase of a staging with no text rows")
        val w = tr.window ?: throw LintError("a rebase of a staging with no window")
        val ws = ArrayList<Write>(); val recs = ArrayList<Pair<Int, Motion.RowRecord>>(); val forms = ArrayList<Pair<Int, Gray8>>()
        val (rowName, bandName) = rowNames(form)
        val at0 = w.first
        val old = tr.recs.toList()
        try {
            for ((i, s) in slots.withIndex()) {
                val gps = listOf(Triple(rowName, s, paint.rowForms[i]!! to paint.rowPaint[i]!!)) +
                    (if (form == ListForm.DOCUMENT) emptyList() else listOf(Triple(bandName, rows + s, paint.bandForms[i]!! to paint.bandPaint[i]!!)))
                recs += inPlace(tr, to.rowOf(s), gps, ct, ws)
                for ((_, k, gp) in gps) forms += k to gp.first
            }
            for ((k, rec) in recs) tr.recs[k] = rec
            w.first = to.first
            for (pan in pans) checkEveryCursor(pan, count, ring, itemOffs)
            ws += Write(tr.rows.off4 * 4, tr.rows.bytes, "the row table")
            if (tr.bands !== tr.rows) ws += Write(tr.bands.off4 * 4, tr.bands.bytes, "the band table")
        } catch (e: LintError) {
            return Restage.Outgrown("its window cannot move in place (${e.message}): ${rowNames(form).first} is staged again whole")
        } finally {
            w.first = at0
            for (k in old.indices) tr.recs[k] = old[k]
        }
        return Restage.Changed(-1, emptyList(), emptyList(), null, rowWrites = ws, rowRecs = recs, rowForms = forms, window = to)
    }

    /** [owed] (a form's name, its record's index, its picture and paint) of the list's row [row], each made into the record that
     *  goes into its own room, its new pictures at that room's end ([ws]). */
    private fun inPlace(tr: ScrollEffects.TextRows, row: Int, owed: List<Triple<String, Int, Pair<Gray8, List<wm.damage.core.comp.PaintDraw>>>>,
                        ct: wm.damage.core.comp.CachedText?, ws: MutableList<Write>): List<Pair<Int, Motion.RowRecord>> {
        val faces = tr.faces ?: throw LintError("no face block")
        val a = (ct ?: throw LintError("no paint was recorded")).atlas ?: throw LintError("no atlas holds its faces")
        val recs = ArrayList<Pair<Int, Motion.RowRecord>>()
        for ((list, k, gp) in owed) {
            val (g, ps) = gp
            val entries = ps.filterIsInstance<wm.damage.core.comp.TextDraw>().map { it.spec }.distinct()
                .associateWith { f -> a.entry(f) ?: throw LintError("its face $f is not in the atlas") }
            val r = RowRecords.split(describedRow(list, row, g, ps, entries, { f -> ct.kernOf(f) }, ArrayList()), faces, entries)
            val at = tr.recAt[k]
            var end = at + tr.recRoom[k]
            val more = LinkedHashMap<Any, Motion.Source.Record>()
            for (it in r.items) if (it is RowRecords.Piece && faces.pieceOf(it) == null && it.key !in more) {
                val b = pad(TextureCache.Image2(it.w, it.h, it.levels).encode())
                end -= b.size
                more[it.key] = Motion.Source.record(end / 4, b)
                ws += Write(end, b, "$list row $row's new ${it.w}x${it.h} picture")
            }
            val rec = RowRecords.record(r, faces, at / 4, more)
            val bytes = pad(rec.bytes)
            if (bytes.size > end - at) throw LintError("$list row $row's record passes its room of ${tr.recRoom[k]} B by ${bytes.size - (end - at)} B")
            ws += Write(at, bytes, "$list row $row's text-row record")
            recs += k to rec
        }
        return recs
    }

    /** [restage]'s pictures: the row form at every strip row that shows it, the band form (stage 5's re-stage). */
    private fun restagePictures(row: Int, view: WindowView.ListView, kit: ContentKit, relay: (Gray8, () -> Unit) -> Unit, force: Boolean): Restage {
        val l = layout
        val c = strip
        val writes = ArrayList<Write>()
        val newStrip = ArrayList<Pair<Int, Gray8>>()
        val w = c.raw.w
        val segLen = c.segLen!!
        val segOff = c.segOff!!
        val g = paintStripRow(view, l, row, relay)
        val lv = levelsOf(g)
        // its band form painted here too: a row whose band form changes keeps the largest it has drawn,
        // before any `Outgrown` below (the full staging it owes is where that row's slot is made the largest)
        // (a window list has no band forms — its re-stage is the strip's part alone)
        val bg = if (form == ListForm.STRIP_WINDOWS) null else paintBandForm(view, kit, l, row, relay)
        val old = bg?.let { bands[row] }
        val bandChanged = bg != null && !bg.pix.contentEquals(old!!.raw.pix)
        val bandEnc = if (bg != null && (force || bandChanged)) TextureCacheImage.encode(bg) else null
        if (bandChanged) bandSeen[row] = maxOf(bandSeen[row], old!!.encoded.size, bandEnc!!.size)
        var outgrown = -1
        val rle = rleSize(lv, 0, lv.size)
        for (s in stripRow.indices) {
            if (stripRow[s] != row) continue
            val same = !force && java.util.Arrays.equals(g.pix, 0, g.pix.size, c.raw.pix, s * l.rowH * w, (s + 1) * l.rowH * w)
            if (same) continue
            // a row that changes keeps the largest picture it has drawn, for the room its segment is given
            if (row < changed.size) { changed[row] = true; seenMax[row] = maxOf(seenMax[row], rle) }
            newStrip += s to g
            val seg = rlePadded(lv, 0, lv.size, segLen[s])
            if (seg == null) { if (outgrown < 0) outgrown = s; continue }
            writes += Write(c.off + segOff[s], seg, "strip row $s")
        }
        var relaid: IntArray? = null
        if (outgrown >= 0) {
            // a segment outgrew its length (a longer title): the strip's tail from that segment is laid out again inside the
            // strip's own slot — its slack is the whole strip's — and written as one piece (the list withdrawn, as every
            // strip write); only when the tail does not fit is a full staging owed
            val first = outgrown
            val segPx = l.rowH * w
            val lens = segLen.copyOf()
            // a row that has changed is laid out with room (the largest it has drawn and a margin), so its next change
            // is its own segment, not the strip's tail again — where the slot holds it; else with plain slack
            fun layTail(room: Boolean): java.io.ByteArrayOutputStream {
                val tail = java.io.ByteArrayOutputStream()
                for (k in first until stripRow.size) {
                    val lk = if (newStrip.any { it.first == k }) lv else c.levels.copyOfRange(k * segPx, (k + 1) * segPx)
                    val r = stripRow[k]
                    lens[k] = maxOf(segSlack(rleSize(lk, 0, lk.size)), if (room && r >= 0 && r < changed.size && changed[r]) roomFor(seenMax[r]) else 0)
                    tail.write(padded(lk, 0, lk.size, lens[k], "strip row $k"))
                }
                return tail
            }
            var tail = layTail(room = true)
            if (segOff[first] + tail.size() > c.slot) tail = layTail(room = false)
            if (segOff[first] + tail.size() > c.slot)
                return Restage.Outgrown("strip row $first (Main's row $row) outgrew its segment and the strip's tail (${tail.size()} B) no longer fits its slot")
            writes.removeAll { it.off >= c.off + segOff[first] }
            writes += Write(c.off + segOff[first], tail.toByteArray(), "strip rows $first..${stripRow.size - 1}, laid out again")
            relaid = lens
        }
        // the wrap's record holds the row too when it lies near either end: its segments in place (laid out again
        // inside the record's own slot if one outgrew); the shell starts no wrap while a re-stage is in pieces, so no wrap
        // draws it part-written
        val wWrites = ArrayList<Write>()
        val wRows = ArrayList<Pair<Int, Gray8>>()
        var wRelaid: IntArray? = null
        val wp = wrap
        if (wp != null) {
            val wLen = wp.segLen!!; val wOff = wp.segOff!!
            var wOut = -1
            for (j in wrapRow.indices) {
                if (wrapRow[j] != row) continue
                if (!force && java.util.Arrays.equals(g.pix, 0, g.pix.size, wp.raw.pix, j * l.rowH * w, (j + 1) * l.rowH * w)) continue
                wRows += j to g
                val seg = rlePadded(lv, 0, lv.size, wLen[j])
                if (seg == null) { if (wOut < 0) wOut = j; continue }
                wWrites += Write(wp.off + wOff[j], seg, "wrap row $j")
            }
            if (wOut >= 0) {
                val segPx = l.rowH * w
                val lens = wLen.copyOf()
                fun layTail(room: Boolean): java.io.ByteArrayOutputStream {
                    val tail = java.io.ByteArrayOutputStream()
                    for (k in wOut until wrapRow.size) {
                        val lk = if (wRows.any { it.first == k }) lv else wp.levels.copyOfRange(k * segPx, (k + 1) * segPx)
                        val r = wrapRow[k]
                        lens[k] = maxOf(segSlack(rleSize(lk, 0, lk.size)), if (room && r < changed.size && changed[r]) roomFor(seenMax[r]) else 0)
                        tail.write(padded(lk, 0, lk.size, lens[k], "wrap row $k"))
                    }
                    return tail
                }
                var tail = layTail(room = true)
                if (wOff[wOut] + tail.size() > wp.slot) tail = layTail(room = false)
                if (wOff[wOut] + tail.size() > wp.slot)
                    return Restage.Outgrown("wrap row $wOut (Main's row $row) outgrew its segment and the wrap record's tail (${tail.size()} B) no longer fits its slot")
                wWrites.removeAll { it.off >= wp.off + wOff[wOut] }
                wWrites += Write(wp.off + wOff[wOut], tail.toByteArray(), "wrap rows $wOut..${wrapRow.size - 1}, laid out again")
                wRelaid = lens
            }
        }
        var band: BandMove? = null
        if (bandEnc != null) {
            val enc = bandEnc
            // the smallest free slot that holds it: two are free between moves — the two spares, or one
            // and the slot a move freed once its switch was acknowledged, which may be a row's own size — so the largest
            // stays free while a smaller one fits; what neither holds owes a full staging, where its row's slot is the
            // largest
            val (off, slot) = spares.entries.filter { it.value >= enc.size }.minByOrNull { it.value }?.toPair()
                ?: return Restage.Outgrown("no free slot holds band form $row's ${enc.size} B (free: ${spares.values.sorted()})")
            // the item table's 4-byte word holding entry [row] and its neighbour (zero past the last: the table's pad)
            val w0 = row and 1.inv()
            val word = ByteArray(4)
            for (k in 0..1) { val v = when (w0 + k) { row -> off / 4; in 0 until rows -> itemOffs[w0 + k]; else -> 0 }
                put16(word, 2 * k, v) }
            band = BandMove(row, bg!!, enc, off, slot, Write(off, pad(enc), "band form $row"), Write(items4 * 4 + 2 * w0, word, "item $row"), old!!.off4)
        }
        return if (writes.isEmpty() && wWrites.isEmpty() && band == null) Restage.Same
            else Restage.Changed(row, writes, newStrip, band, relaid, wWrites, wRows, wRelaid)
    }

    /** The glasses are sent [r]'s writes (one flush, in [Restage.Changed.writes]' order): from now on the pictures and
     *  the item table here are [r]'s — the strip's segments in place (the list withdrawn); the band form at its new slot,
     *  the old slot retired until [release]. */
    fun apply(r: Restage.Changed) {
        // the text rows' records as the writes leave them, and the phone's own pictures of them, all there is
        staged.rows?.let { tr ->
            for ((k, rec) in r.rowRecs) { tr.recs[k] = rec; if (k < rows) tr.rowGlyphs[k] = rowGlyphs(rec) else tr.bandGlyphs[k - rows] = rowGlyphs(rec) }
            for ((k, g) in r.rowForms) rowPics[k] = g
            r.window?.let { tr.window!!.first = it.first }
            return
        }
        val target = strip
        val w = target.raw.w
        for ((s, g) in r.stripRows) {
            System.arraycopy(g.pix, 0, target.raw.pix, s * layout.rowH * w, g.pix.size)
            val lv = levelsOf(g)
            System.arraycopy(lv, 0, target.levels, s * layout.rowH * w, lv.size)
        }
        r.relaid?.let { lens ->
            val so = target.segOff!!; val sl = target.segLen!!
            for (k in lens.indices) { sl[k] = lens[k]; if (k > 0) so[k] = so[k - 1] + sl[k - 1] }
        }
        var enc = target.encoded
        for (wr in r.strip) {
            val at = wr.off - target.off
            enc = enc.copyOf(maxOf(enc.size, at + wr.bytes.size)).also { wr.bytes.copyInto(it, at) }
        }
        target.encoded = enc
        // the wrap's record as its writes leave it
        wrap?.let { wp ->
            for ((j, g) in r.wrapRows) {
                System.arraycopy(g.pix, 0, wp.raw.pix, j * layout.rowH * w, g.pix.size)
                val lv = levelsOf(g)
                System.arraycopy(lv, 0, wp.levels, j * layout.rowH * w, lv.size)
            }
            r.wrapRelaid?.let { lens -> val so = wp.segOff!!; val sl = wp.segLen!!; for (k in lens.indices) { sl[k] = lens[k]; if (k > 0) so[k] = so[k - 1] + sl[k - 1] } }
            var enc = wp.encoded
            for (wr in r.wrapWrites) { val at = wr.off - wp.off; enc = enc.copyOf(maxOf(enc.size, at + wr.bytes.size)).also { wr.bytes.copyInto(it, at) } }
            wp.encoded = enc
        }
        r.band?.let { m ->
            val old = bands[m.row]
            retired[old.off4] = old
            spares.remove(m.off)
            bands[m.row] = Picture("band ${m.row}", m.g, levelsOf(m.g), m.encoded, m.off, m.slot)
            itemOffs[m.row] = m.off / 4
        }
    }

    /** The switch that retired the band slot at [off4] has been acknowledged: no later report can name it, and the next
     *  write into it comes after the switch in stream order (P9) — it is a free slot again. */
    fun release(off4: Int) { retired.remove(off4)?.let { spares[it.off] = it.slot } }

    /** The free band slots (byte offset to size), for the report and the tests. */
    val free: Map<Int, Int> get() = spares

    // ------------------------------------------------------------------------- re-making the pans alone
    /** The pan slot in force (0 or 1 of [progSlots]). */
    var activeProgs = 0
        private set
    /** The pans a programs switch replaced, until [releasePrograms]: a report from a fire before the SETs naming the new
     *  ones landed names one, and its COMMIT's END is painted from it ([programAt]). */
    private var retiredPans: List<Pan> = emptyList()

    /** Pans re-made for [motion] in the free slot [slot] at the byte offset [off]: [bytes] to write there (its table,
     *  then its pans), then [switchTo] once they are counted. [period] is the staging's own (the floor of the measured
     *  one), [periodInForce] what the entries are SET with. */
    class Programs internal constructor(val motion: ScrollMotion, val period: Int, val t: Int, val periodInForce: Int,
        val slot: Int, val off: Int, val bytes: ByteArray, internal val pans: List<Pan>, val why: String,
        /** The motion changed (not only Auto's steps under the period in force): the measured window starts again. */
        val reset: Boolean,
        /** What these pans draw for [motion]'s effect (a fallback with its reason). */
        val plays: ScrollEffects.Plays)

    sealed class Remake {
        class Owed(val programs: Programs) : Remake()
        /** [records]: refused by the records rule ([recordsRule]) — the shell acts on it only with the list in front. */
        class NoRoom(val why: String, val records: Boolean = false) : Remake()
    }

    /** The records rule: an effect's records are part of the staging, so a change into or
     *  out of one is staged again whole — never pans re-made beside records that are not there, or left behind. Why pans
     *  for [want] (with [fx], the gate's token now) break it here, or null. What [want] plays
     *  is [playsHere]'s, so a staging that gave its records up re-makes its fallback's pans alone.
     *  Scramble's noise follows the fit — his change of `Scroll length` or `Scroll frames` (a [want] other than
     *  [motion]) whose T by the fit gives another noise ([ScrollEffects.scrambleNoise]) than the staged lists'
     *  ([scrambleNoise]) is staged again whole; one that keeps it re-makes Scramble's pans alone. Decided here, before any
     *  layout: under a cover the staging stays and his return acts on the value he left the row on, and an idle pump
     *  while the refusal stands adds one [ScrollEffects.timing] (arithmetic over the layout), never a layout. */
    fun recordsRule(want: ScrollMotion, fx: Motion.Effects?): String? {
        // the text rows are staging records — a change to an effect that does not play on them is staged again whole
        if (staged.rows != null) return if (ScrollEffects.playsOnRows(want.effect, form) != null) null
            else "${want.effect.word} does not play on text rows (this staging holds them): a change out of them is staged again whole"
        // and a staging asked on text rows that did not make them for its effect alone is staged again whole for one that plays on them
        if (rowsAsked && rowsRefused == null && want.effect in ScrollEffects.ROWS_EFFECTS)
            return "${want.effect.word} plays on text rows (ROWS is in force for Main): Main is staged again whole on them"
        val asked = playsHere(want, fx)
        val wantRecords = asked.effect.takeIf { ScrollEffects.hasRecords(it) }
        if (wantRecords != recordEffect) return "${(wantRecords ?: recordEffect)!!.word}'s records are staging records " +
            "(${if (wantRecords != null) "this staging holds none" else "this staging holds them"}): a change into or out of it is staged again whole"
        val n = scrambleNoise
        if (wantRecords == ScrollEffect.SCRAMBLE && n != null && want != motion) {
            val t2 = ScrollEffects.timing(asked, layout, listD, bandD, want, stage5, form, cellsStep).second
            val n2 = ScrollEffects.scrambleNoise(t2)
            if (n2 != n) return "Scramble's noise is part of its records (N $n staged; T $t2 asks N $n2): a change of its length " +
                "or frames that changes the noise is staged again whole"
        }
        return null
    }

    /** What [want] plays on this staging — [ScrollEffects.playsFor]'s
     *  answer, except where this staging gave the asked effect's records up (they did not fit, or could not be made:
     *  [recordEffect] null while that effect draws records): it keeps its fallback ([plays], its reason with it) while
     *  the motion it was made for is asked, so Auto's re-makes are the fallback's pans alone, as Depth's are. A change to
     *  an effect without records re-makes the pans alone too ([recordsRule]: no records on either side); a change back
     *  into the effect with records stages again, as do the rows, the cache, the layout, the depth setting, the effects
     *  mode and a session start. Without it every slow notch's re-make would be a full staging that gives the records up again.
     *  His own change of `Scroll length` or `Scroll frames` asks
     *  another motion, so the records are tried once more — one full staging per change he makes. */
    private fun playsHere(want: ScrollMotion, fx: Motion.Effects?): ScrollEffects.Plays {
        if (staged.rows != null) ScrollEffects.playsOnRows(want.effect, form)?.let { return it.trailed(want.trails) }
        val p = ScrollEffects.playsFor(want.effect, form, fx).trailed(want.trails)
        return if (ScrollEffects.hasRecords(p.effect) && recordEffect == null && want == motion) plays else p
    }

    /** Why the pans in force are not what [want] asks — the scroll rows changed, or under Auto the period in force gives
     *  another step count ([autoSteps]) — or null. The probes' fixed rule ([motion] null) is never re-made. */
    fun remakeOwed(want: ScrollMotion): String? {
        val m = motion ?: return null
        if (m != want) return "the motion changed (${m.words()} → ${want.words()})"
        val tp = autoSteps(want)
        return if (tp != t) "the period in force $periodInForce gives Auto $tp steps, not $t${autoFloorWords(want)}" else null
    }

    /** Auto's steps for [want] at the period in force — [ScrollEffects.stepsAt], floored at
     *  N + 1 while Scramble's records are in force, N their lists' noise ([ScrollEffects.CellTables.noise]): fewer steps
     *  leave a cell no step past its noise (T' − N < 1, which the DSL refuses, 12), so a glass slower than the fit would make a
     *  re-make that is refused and laid out again at every idle pump. [remakeOwed] and [remake] both read it. The Frames
     *  and Length rows lay their T by the fit, not here: a T they ask whose noise is another is staged again whole
     *  ([recordsRule]). */
    private fun autoSteps(want: ScrollMotion): Int = maxOf(ScrollEffects.stepsAt(want, periodInForce, t), autoFloor(want))

    private fun autoFloor(want: ScrollMotion): Int =
        if (recordEffect == ScrollEffect.SCRAMBLE && want.effect == ScrollEffect.SCRAMBLE && want.frames == 0) (scrambleNoise ?: 0) + 1 else 0

    /** N, the noise of Scramble's lists in this staging's records ([ScrollEffects.CellTables.noise]); null where
     *  it holds none. */
    internal val scrambleNoise: Int? get() = staged.recs?.cells?.noise
    /** The text-row part of this staging (Main's rows drawn by the glasses as text, §8.4) — null where it was not
     *  made ([rowsRefused] says why when it was asked). */
    val textRows: ScrollEffects.TextRows? get() = staged.rows

    /** The period note's words while [autoSteps]' floor is in force for [want] at the period in force: the floor, and the
     *  notch's length against the length asked; "" otherwise. */
    fun autoFloorWords(want: ScrollMotion): String {
        val f = autoFloor(want)
        if (ScrollEffects.stepsAt(want, periodInForce, t) >= f) return ""
        return " (floored at Scramble's noise + 1 = $f steps: a notch of ${"%.0f".format(f * periodInForce * 1000.0 / 1024)} ms against the ${want.lengthMs} ms asked)"
    }

    /** The pans for [want] laid out in the free slot (the effect's own timing on a change of the rows; under Auto the
     *  steps at the period in force otherwise), or why they cannot be: no spare slot, or they do not fit it (a full
     *  staging is then owed). [fx]: the gate's token as the link state gives it now (null below stage 5) — Crush,
     *  Flip and Matrix are made in version 2 with it and checked at every cursor, their fallback otherwise
     *  ([ScrollEffects.plays]). A change into or out of an effect with records is refused ([recordsRule]). */
    fun remake(want: ScrollMotion, fx: Motion.Effects? = null): Remake {
        val slots = progSlots ?: return Remake.NoRoom("Main's region holds no spare programs slot")
        val why = remakeOwed(want) ?: return Remake.NoRoom("nothing to re-make")
        val reset = motion != want
        val to = 1 - activeProgs
        val specs = pans.map { PanSpec(it.k, it.kA, it.kB, it.step, it.strip) }
        val asked = playsHere(want, fx)
        recordsRule(want, fx)?.let { return Remake.NoRoom(it, records = true) }
        val wantRecords = asked.effect.takeIf { ScrollEffects.hasRecords(it) }
        // the rules' P0 and P3 by the strip's own margin (k + 1 on a ring strip; `layout.rowsAbove` is one row short there)
        // a document's pans have no other form: the check's refusal at a cursor (§7.12's 80 %, the decay's term with Trails)
        // is a refusal of the re-make, its staging staged again whole (and refused there, said) — never a fault in the pump
        val made = try { lay(staged, asked, fx, slots[to], specs, margin, count, ring, itemOffs, { recordOf(it) }) { pl ->
            if (!reset) periodInForce to autoSteps(want)
            // a text-row staging's pans on their own fit (the ROWS term): a document's on its body, as at its staging
            else staged.rows?.let { tr -> staged.doc?.let { d -> ScrollEffects.docTiming(pl, layout, d, want, ScrollEffects.docGlyphsPerStep(tr, d, d.step), ScrollEffects.docWalkPerStep(tr, d, d.step)) }
                ?: ScrollEffects.rowsTiming(pl, layout, listD, bandD, want, ScrollEffects.rowsGlyphsPerStep(pl, tr, layout.rowsAbove, layout.rowsBelow, ring || window != null,
                listD, bandD)) }
                ?: ScrollEffects.timing(pl, layout, listD, bandD, want, stage5, form, cellsStep) }
        } catch (e: LintError) {
            if (staged.doc == null) throw e
            return Remake.NoRoom("the document's re-made pans were refused (${e.message}): staged again whole", records = true)
        }
        // text-row pans refused at a cursor (they came back as a picture fallback) are not made beside the rows
        if (staged.rows != null && made.plays != asked) return Remake.NoRoom("${asked.effect.word}'s text-row pans were refused (${made.plays.why}): staged again whole", records = true)
        // pans of an effect with records that come back as its fallback are not made beside its
        // records: staged again whole, with the reason. The backstop for any fallback the records
        // rule does not decide (the version-2 check at a new T, the step budget among them) — Scramble's noise is decided
        // there, so a reset re-make that gets here keeps N = max(1, ⌊T/3⌋) and T − N ≥ 2. Not a records refusal: the shell
        // drops the staging at once, cover or not
        if (wantRecords != null && made.plays.effect != wantRecords) return Remake.NoRoom("${wantRecords.word}'s re-made pans were refused " +
            "(${made.plays.why}): its records are staging records, so it is staged again whole")
        val bytes = joined(made.parts)
        if (bytes.size > progSlot) return Remake.NoRoom("the re-made pans (${bytes.size} B) do not fit the spare slot ($progSlot B)")
        return Remake.Owed(Programs(want, if (reset) made.period else period, made.t, made.period, to, slots[to], bytes, made.pans, why, reset, made.plays))
    }

    /** The re-made pans are counted on the glasses: they are the pans in force (the entries are SET to them next), the
     *  old ones kept for reports until [releasePrograms]. */
    fun switchTo(p: Programs) {
        if (p.slot == activeProgs) throw LintError("a programs switch into the slot in force")
        retiredPans = pans
        pans = p.pans; period = p.period; t = p.t; motion = p.motion; plays = p.plays
        // a new effect starts from its own fit; Auto's steps keep the period in force as it is now (a raise between the
        // re-make and its count stands, and owes the next re-make)
        if (p.reset) periodInForce = p.periodInForce
        activeProgs = p.slot
    }

    /** The SETs naming the pans in force landed on both lenses with no burst open: no report can name the old ones, and
     *  their slot is free for the next re-make (P9: reused only after the SET in stream order). */
    fun releasePrograms() { retiredPans = emptyList() }

    private fun recordOf(strip: Int): Motion.Source.Record = if (strip == 0) this.strip.record else wrap!!.record

    /** One pan as asked: width [k] (capped to [kA] / [kB]) in [step], drawing strip slot [strip]. */
    internal class PanSpec(val k: Int, val kA: Int, val kB: Int, val step: Int, val strip: Int)

    /**
     * Main's pictures painted a row per call — the shell paints one row per loop turn ([step]), so no
     * handler paints the whole staging (484 ms was measured on his phone for one), then [assemble] lays them out.
     * Each row is painted once: its row form (every strip row that shows it shares it) and its band form.
     */
    class Paint(val layout: Layout, private val view: WindowView.ListView, private val kit: ContentKit,
                /** False for a window list — it stages no band forms, so none is painted. */
                val bands: Boolean = true,
                /** The cached text Main's rows are drawn through, where Scramble is asked — each picture is then
                 *  painted through its counted survey (the relay's own counting) and its text runs kept ([rowRuns],
                 *  [bandRuns]: Scramble's cells), its atlas the faces' glyphs; null: the relay alone, no runs. */
                val runs: wm.damage.core.comp.CachedText? = null,
                /** With [runs], each picture's whole paint is kept too ([rowPaint], [bandPaint]: its text runs, icons
                 *  and fills in paint order, `CachedText.survey`'s paint list) — what Main's text rows are described from. */
                val rowsPaint: Boolean = false,
                /** The window a long list's staging is made for — [view] is then [RowWindow.view], its rows the slots. */
                val window: RowWindow? = null,
                /** A document's lines ([ListForm.DOCUMENT]): each row form a line high; no band form. */
                val doc: DocShape? = null,
                /** A document's: the rows its view paints as a picture with its pixels (`DocView.picture`, by this paint's
                 *  row index) — each staged as one PIECE of its row form, its picture in the face block (`RowRecords`). */
                val picture: ((Int) -> Boolean)? = null) {
        val n = view.rowCount()
        internal val rowForms = arrayOfNulls<Gray8>(n)
        internal val bandForms = arrayOfNulls<Gray8>(n)
        /** Each row's text runs in its row form's and its band form's own coordinates (with [runs]). */
        internal val rowRuns = arrayOfNulls<List<wm.damage.core.comp.TextDraw>>(n)
        internal val bandRuns = arrayOfNulls<List<wm.damage.core.comp.TextDraw>>(n)
        /** Each row's whole paint in its row form's and its band form's own coordinates (with [rowsPaint]). */
        internal val rowPaint = arrayOfNulls<List<wm.damage.core.comp.PaintDraw>>(n)
        internal val bandPaint = arrayOfNulls<List<wm.damage.core.comp.PaintDraw>>(n)
        var next = 0
            private set
        val done: Boolean get() = next >= n
        /** For the staging's note: the time its rows took (the loop's, row by row) and the rows painted while
         *  a transition was in hand. */
        var ns = 0L
        var underRun = 0
        fun step(relay: (Gray8, () -> Unit) -> Unit) {
            var got: List<wm.damage.core.comp.TextDraw> = emptyList()
            var drawn: MutableList<wm.damage.core.comp.PaintDraw>? = null
            val via: (Gray8, () -> Unit) -> Unit = runs?.let { ct -> { g, b ->
                drawn = if (rowsPaint) ArrayList() else null
                got = ct.survey(g, true, b, null, drawn) } } ?: relay
            rowForms[next] = paintStripRow(view, layout, next, doc?.lineH ?: layout.rowH, via)
            if (runs != null) rowRuns[next] = moved(got, -layout.content.x, 0)
            if (runs != null && rowsPaint) rowPaint[next] = movedPaint(drawn!!, -layout.content.x, 0)
            if (bands) bandForms[next] = paintBandForm(view, kit, layout, next, via)
            if (runs != null && bands) bandRuns[next] = moved(got, -layout.lens.x, -layout.lens.y)
            if (runs != null && bands && rowsPaint) bandPaint[next] = movedPaint(drawn!!, -layout.lens.x, -layout.lens.y)
            next++
        }

        /** Runs recorded on a picture before its crop, in the crop's coordinates (`paintStripRow`, `paintBandForm`). */
        private fun moved(rs: List<wm.damage.core.comp.TextDraw>, dx: Int, dy: Int) = rs.map { d ->
            wm.damage.core.comp.TextDraw(Rect(d.rect.x + dx, d.rect.y + dy, d.rect.w, d.rect.h), d.text, d.spec, d.x + dx, d.y + dy, d.level) }

    }

    /** Main's staging past its region's end after everything a staging gives up ([assemble]'s order): the shell
     *  says it and leaves the list unbound (`Shell.listBindStage`); `MainLocalCheck` tells it from a defect by this. */
    class DoesNotFit(message: String) : LintError(message)

    companion object {
        /** The widths the probe plays (as asked; [pan] caps them at what the height shows). */
        val WIDTHS = listOf(1, 2, 3)
        /** The bound list's width: every row Main shows at the height in force ([pan] caps it there; decisions V). */
        const val WHOLE = Int.MAX_VALUE

        /**
         * The period (OS ticks, 1,024 a second: `FIRMWARE.md` §5.2's 90,000-tick lease is 87.9 s) and the steps of a
         * program that repaints [areaPx] pixels a step per lens: the step's drawing time from the fit —
         * ms ≈ [STEP_MS_BASE] + 0.156 per 1,000 area pixels — gives the smallest period P0 that holds it and T, the whole
         * number of steps nearest to 200 ms at P0 (at least the band's swap plus one), times [stepsFactor] (a longer
         * pan by more, smaller steps, never slower ones); the period sent is P0 with [PERIOD_MARGIN] on it (rounded up),
         * inside 16..128 — a step's own time varies from motion to motion. This is the fit of C2's renderer (a step's time
         * on the path an instance opened without EFFECTS runs); the fast DRAW path's is [fastStepMs], on the same rule
         * ([timingOf]).
         */
        fun timing(areaPx: Int, motion: ScrollMotion? = null): Pair<Int, Int> =
            timingOf(STEP_MS_BASE + STEP_MS_PER_KPX * areaPx / 1000.0, motion)

        /** [timing]'s rule on a step's drawing time [stepMs] (ms) from either fit: P0 the smallest period that holds it, the
         *  period sent P0 × [PERIOD_MARGIN] rounded up inside 16..128; Auto's T the most steps in the length at that period;
         *  a fixed count spread over the length, never under it; the probes' fixed rule ([motion] null) T nearest 200 ms. */
        fun timingOf(stepMs: Double, motion: ScrollMotion? = null): Pair<Int, Int> {
            val p0 = kotlin.math.ceil(stepMs * 1024.0 / 1000.0).toInt()
            val pFit = kotlin.math.ceil(p0 * PERIOD_MARGIN).toInt().coerceIn(CfwModes.MOTION_PERIODS.first, CfwModes.MOTION_PERIODS.last)
            // the fixed rule (the checks' stagings with no motion): T nearest 200 ms at P0
            if (motion == null) return pFit to kotlin.math.round(MOTION_MS / (p0 * 1000.0 / 1024.0)).toInt().coerceAtLeast(MIN_STEPS)
            // Auto — the most steps that fit in the length at the fitted period; a fixed count — the
            // period that spreads it over the length, never under the fitted one (the motion may then run longer)
            val lenTicks = motion.lengthMs * 1024.0 / 1000.0
            if (motion.frames <= 0) return pFit to kotlin.math.floor(lenTicks / pFit).toInt().coerceAtLeast(MIN_STEPS)
            val p = maxOf(pFit, kotlin.math.ceil(lenTicks / motion.frames).toInt()).coerceIn(CfwModes.MOTION_PERIODS.first, CfwModes.MOTION_PERIODS.last)
            return p to maxOf(motion.frames, MIN_STEPS)
        }
        /** The fewest steps a pan has: the band's two segments need at least one each (the swap is ≥ 1). */
        const val MIN_STEPS = 3
        /** The band's swap — the leaving row's share of the steps — kept at its 2-of-5 proportion for any T. */
        fun swapOf(t: Int): Int = kotlin.math.round(t * MainPan.SWAP / 5.0).toInt().coerceIn(1, t - 1)
        /** The fit: the slope from the three points measured with the scroll test (the `mainseq` probe) at height 352
         *  (76,544 / 114,688 / 152,832 px a step), the base from the bound list's own steps on glass in the first trial at
         *  stage 4 (height 352, 152,832 px: 38.8–41.4 ms, median 39.5; the three points' fit said 38.2). */
        const val STEP_MS_BASE = 15.66
        const val STEP_MS_PER_KPX = 0.156
        /** AU.3: 13 of the first trial's 32 motions folded a step at P 42 (41.0 ms) — the period carries 10 % over the fit. */
        const val PERIOD_MARGIN = 1.10

        /**
         * A step's drawing time (ms) on the fast
         * DRAW path (`FIRMWARE.md` §7.12) — the path of every instance opened with EFFECTS armed ("the path is the
         * instance's"; the phone arms EFFECTS at the start before any fire, §7.11) — for [areaPx] output pixels written as
         * bytes (an unscaled DRAW of a record writes runs of one level as whole bytes, §7.12 "Runs, not pixels"; Depth,
         * Slide, Fall and None draw no scaled width) and [walkBytes] bytes decoded a step (each DRAW of a record decodes from
         * its kept start to the last source row its output takes, §7.12). **Modeled (I): the contract states none of the
         * three coefficients** (its budget rates, 4 u a pixel and 16 u a walked byte, are upper bounds, not the step's time);
         * they are the DM spec's §1.1 figures, calibrated on §7.12's one modeled figure for Main's pan at 352 (≈ 8 ms against
         * 39.8 and 43.6 ms measured on C2's path). At 352 Depth's pan comes to 8.8 ms (the spec's §1.6). The measured period
         * (the 114's field 9) raises the period from the glasses' own steps, as on C2's path.
         */
        fun fastStepMs(areaPx: Int, walkBytes: Int, pixelPx: Int = 0, rainCells: Int = 0, cells: Int = 0, glyphs: Int = 0, decayPx: Int = 0): Double =
            FAST_STEP_MS + (FAST_US_PER_PX * areaPx + FAST_US_PER_PIXEL * pixelPx + FAST_US_PER_BYTE * walkBytes + FAST_US_PER_RAIN_CELL * rainCells +
                FAST_US_PER_CELL * cells + FAST_US_PER_GLYPH * glyphs + FAST_US_PER_DECAY_PX * decayPx) / 1000.0
        /** µs per pixel a decay track's byte table passes a step (Trails, `FIRMWARE.md` §14.2) — modeled (I): one rate fitted
         *  (least squares) to §14.8's two figures, the decay pass +0.8 / 1.2 ms a step on a window list's area at 352 / 480,
         *  on that list's decay area there ([ScrollEffects.decayPx]: 150,432 / 226,720 px, counted on the model's layout,
         *  `TrailsTest`). It gives 0.80 / 1.20 ms there. The measured period (the 114's field 9) corrects it, as every term
         *  (§14.9 "The fit"). */
        const val FAST_US_PER_DECAY_PX = 0.0053
        /** FF (modeled, the DM spec §1.1): a step's fixed part on the fast path (ms). */
        const val FAST_STEP_MS = 0.5
        /** FF (modeled, the DM spec §1.1): µs per output pixel written as bytes on the fast path. */
        const val FAST_US_PER_PX = 0.036
        /** Modeled (the DM spec §1.1's fourth figure: the measured step fit's slope, [STEP_MS_PER_KPX]): µs per
         *  output pixel written a pixel at a time on the fast path — a draw whose width scales (Flip's turn, §7.12). The
         *  [fastStepMs] of Depth, Slide, Fall, None and Crush has none. */
        const val FAST_US_PER_PIXEL = 0.156
        /** FF (modeled, the DM spec §1.1): µs per byte decoded on the fast path. */
        const val FAST_US_PER_BYTE = 0.20
        /** µs per lit rain cell a step — its box filled and its glyph drawn ([ScrollEffects.rainCells]: every cell of every
         *  trail, lit every step). [FAST_US_PER_CELL]'s figure, the same work — a
         *  box filled at level 0 and a glyph drawn. Matrix on Main at 352 measured up to
         *  16.8 ms a step on his glasses, under this fit (`FitRatesTest`). */
        const val FAST_US_PER_RAIN_CELL = 33.1
        /** µs per drawn cell a step — its box filled and its glyph drawn ([ScrollEffects.ScrambleText.cellsPerStep]). Measured
         *  by the text-rate probe on his glasses (M0: 389 cells inside
         *  the area, five plays a program) — B3, the cells with their boxes filled, less B0, one cell: (13,485 − 645) / 389 =
         *  33.01 µs from B3's longest and B0's shortest play, rounded up to the tenth (the medians give 32.99: 27.19 a glyph,
         *  5.80 a box). No margin on the rate: the period's [PERIOD_MARGIN] is the margin, as for every term.
         *  Scramble on Main at 352 measured up to 23.3 ms a step, under this fit. */
        const val FAST_US_PER_CELL = 33.1
        /** µs per glyph a text-row step draws
         *  ([rowGlyphs] of the rows in the area) — M0's measured X_text on his glasses at 352, 27.19 µs a cell (M,
         *  `M0-result.md`), not the 24.9 µs §8.8 models for ROWS (I). No term for a band-high `box` until the probe's B5b
         *  has measured one on glass (§8.9): with `box` on the fit is short and frames give. */
        const val FAST_US_PER_GLYPH = 27.19

        /** The glyphs [row] draws a step at rest or in a role — every code of its RUNs but 0 and 32, which
         *  draw nothing (§8.4); a PIECE's and a FILL's pixels are the fit's [FAST_US_PER_PX] terms, not glyphs. */
        fun rowGlyphs(row: wm.damage.core.motion.Motion.RowRecord): Int =
            row.items.sumOf { item -> if (item is wm.damage.core.motion.Motion.Run) item.glyphs.count { (c, _) -> c != 0 && c != 32 } else 0 }
        /** (the DM spec §1.6's assumptions, counted on the PC's renderer from a local-check staging with the
         *  desktop's faces, M-PC): a real row of the strip ≈ 1,440 B (1,432–1,457), a band form 2,527 B. */
        const val FAST_ROW_BYTES = 1_440
        const val FAST_BAND_FORM_BYTES = 2_527
        /** The motion's length the steps are chosen for (≈ 200 ms: under the ring's least scroll gap, spec §6.6). */
        const val MOTION_MS = 200.0
        /** Main's list on the glasses and its engine slot (`FIRMWARE.md` §6.3: one slot per list). Main's list's numbers:
         *  [LIST] and [SLOT] index the glasses' lists and engine slots, [ENTRIES] and [ENTRY_DOWN]..[ENTRY_TAP] their
         *  entries — Main's alone; a window's list and the wheel take their own (decisions BD, DZ). */
        const val LIST = 0
        const val SLOT = 0
        /** The phone's PLAY across the wrap goes in a slot no list is bound to (P9: no PLAY into a bound
         *  slot); the next fire in [SLOT] closes it (its close pass meets the same areas), as a PLAY's or COMMIT's would. */
        const val WRAP_SLOT = 1
        /** [Pan.strip] of the wrap's pans — they draw [wrap], not a strip slot. */
        const val WRAP_STRIP = 2
        /** Main's list's entries' numbers (§6.3: 0..7; the lowest-numbered match fires, and each event id has one). */
        const val ENTRY_DOWN = 0
        const val ENTRY_UP = 1
        const val ENTRY_TAP = 2
        /** Main's list's entries' numbers in [boundList]'s order (the pan down, the pan up, the tap) — a value
         *  its binding passes (the window list's are 3–5, the wheel's 6–8). */
        val ENTRIES: IntArray get() = intArrayOf(ENTRY_DOWN, ENTRY_UP, ENTRY_TAP)
        /** The press: T = 3 steps, then HOLD (spec §6.6; decisions B.10). */
        const val PRESS_T = 3
        /** A slot's slack (decisions B.4): a quarter of the picture's record, at least [SLACK_MIN] bytes — what a row's
         *  summary may grow by before its re-stage needs a full staging (a new mark). */
        const val SLACK_DIV = 4
        const val SLACK_MIN = 64
        /** The strip's own slot beyond its segments: an eighth of them (a longer title re-lays the tail into it). */
        const val STRIP_EXTRA_DIV = 8
        /** A strip segment's slack: an eighth of its row form. */
        const val SEG_SLACK_DIV = 8

        private fun s16(v: Int) = v.toShort().toInt()

        /** A slot for a record of [n] bytes: [n] plus the slack, 4-byte aligned. */
        fun slack(n: Int): Int = (n + maxOf(n / SLACK_DIV, SLACK_MIN) + 3) and 3.inv()

        /** A strip segment for a row form of [n] bytes: an eighth more (the strip's own extra room takes a larger growth,
         *  [STRIP_EXTRA_DIV]). */
        fun segSlack(n: Int): Int = (n + maxOf(n / SEG_SLACK_DIV, SLACK_MIN) + 3) and 3.inv()

        /** The segment a changing row is given — the largest picture it has drawn and a quarter more (at least
         *  [ROOM_MIN] B), 4-byte aligned. Only rows that changed get it: every step walks the whole strip (~0.5 µs a byte,
         *  `FIRMWARE.md` §5.6's step cost, measured). */
        fun roomFor(seen: Int): Int = (seen + maxOf(seen / 4, ROOM_MIN) + 3) and 3.inv()
        const val ROOM_MIN = 128
        /** The wrap record's layouts, in the order a short region gives them up ([assemble]'s `wrapFit`). */
        const val WRAP_SLACK = 0
        const val WRAP_TIGHT = 1
        const val WRAP_NONE = 2

        /**
         * Main at [layout] staged for a session cache of [cacheSize] bytes, its records laid out from [regionStart] and
         * refused past [regionEnd] (the shared stage reserve by default; [CfwModes.mainRegion] for the bound list): its
         * pictures painted by [view]'s own painters (`MainSurface.view()`; [kit]'s band paint), each through [relay] —
         * the shell passes its cached-text relay, so a face the glasses hold blits from the atlas here exactly as on the
         * live paint, and nothing is recorded. Refuses, loudly, a staging the region cannot hold or a strip taller than a
         * record.
         */
        fun build(layout: Layout, view: WindowView.ListView, kit: ContentKit, listD: Int, bandD: Int, cacheSize: Int,
                  regionStart: Int = cacheSize - CfwModes.STAGE_RESERVE, regionEnd: Int = cacheSize,
                  relay: (Gray8, () -> Unit) -> Unit = { _, b -> b() }, widths: List<Int> = WIDTHS + WHOLE,
                  motion: ScrollMotion? = null, stage5: Boolean = false, fx: Motion.Effects? = null, text: TextRasterizer? = null,
                  /** The cached text the rows are drawn through, for Scramble's runs ([Paint.runs]). */
                  runs: wm.damage.core.comp.CachedText? = null,
                  /** The text-row gate's token where ROWS is in force for Main ([assemble]'s `rows`; [runs] then needed). */
                  rows: Motion.Rows? = null): ListStaging {
            val p = Paint(layout, view, kit, runs = runs, rowsPaint = rows != null)
            while (!p.done) p.step(relay)
            return assemble(p, listD, bandD, cacheSize, regionStart, regionEnd, widths, motion, stage5 = stage5, fx = fx, text = text, rows = rows)
        }

        /** Whether Main's rows at [layout] take the ring form at stage 5 — only where its own paint
         *  wraps, more rows ([rows]) than it shows (`ContentKit.wrapIndex`): 8 rows at 288 and 352, never at 416 and 480. */
        fun ringFits(layout: Layout, rows: Int): Boolean = rows > layout.rowsAbove + layout.rowsBelow + 1

        /** Why [n] rows at [l] can never be a window list,
         *  whatever they draw — one row (a notch has nowhere to go), more than a bound list holds, or a strip (its rows and
         *  margins, [assembleWindow]'s) past a record's height — or null. The shell asks it before any row is painted;
         *  [assembleWindow] asks it again. */
        fun windowCountRefusal(l: Layout, n: Int): String? {
            if (n < 2) return "a list of $n row(s) is not bound: a notch has nowhere to go (the K1-2 spec §1)"
            if (n > CfwModes.LIST_MAX) return "$n rows are more than a bound list holds"
            val stripRows = l.rowsAbove + l.rowsBelow + n + (if (ringFits(l, n)) 2 else 0)
            if (stripRows * l.rowH > CfwModes.MAX_IMAGE2_H) return "a window list's strip of $stripRows rows is taller than a record (${CfwModes.MAX_IMAGE2_H})"
            return null
        }

        /**
         * [paint]'s pictures laid out from [regionStart] and refused past [regionEnd], with the programs of [widths] (the
         * bound staging builds only [WHOLE]; the probe's test widths are the probe's). One strip slot at every cache size.
         */
        fun assemble(paint: Paint, listD: Int, bandD: Int, cacheSize: Int, regionStart: Int = cacheSize - CfwModes.STAGE_RESERVE,
                     regionEnd: Int = cacheSize, widths: List<Int> = WIDTHS + WHOLE,
                     motion: ScrollMotion? = null,
                     /** Per row, the segment room a row that changed in an earlier staging is given (0: none). */
                     room: IntArray? = null,
                     /** How the wrap's record is laid out — [WRAP_SLACK] with its slot's eighth more, [WRAP_TIGHT] in
                      *  a slot of its segments alone, [WRAP_NONE] left out (the wrap then goes as the shell's frames). */
                     wrapFit: Int = WRAP_SLACK,
                     /** A second pan slot of one size for a re-make of the pans alone (given up first where the
                      *  region is short: a change of the scroll rows is then a full staging). */
                     progSpare: Boolean = true,
                     /** EFFECTS is in force (stage 5 on a bit-11 build) — where Main's paint wraps ([ringFits]) the
                      *  ring form is staged: margins of k + 1 rows of the other end each side, no wrap record. Elsewhere,
                      *  or false, the plain form. And at every height the programs take the fast DRAW
                      *  path's fit ([ScrollEffects.timing]); false: C2's fit. */
                     stage5: Boolean = false,
                     /** The gate's token ([Motion.effects]) as the link state gives it at this staging — Crush, Flip
                      *  and Matrix are staged in version 2 only with it; never kept. */
                     fx: Motion.Effects? = null,
                     /** Per row, the largest band form a row whose band form changed in the last staging
                      *  drew ([bandSeen], carried by window; 0: none) — that row gets the largest slot. */
                     bandRoom: IntArray? = null,
                     /** The text Main's rows are drawn with — Matrix's noise set is drawn in its row face through
                      *  it ([ScrollEffects.rainRecords]); null: no records can be made (Matrix plays Depth, said). */
                     text: TextRasterizer? = null,
                     /** Why the effect in force lays no records — given up first where the
                      *  staging with them does not fit, or refused — so it plays its fallback with this reason; null: laid. */
                     recordsOff: String? = null,
                     /** The text-row gate's token ([Motion.rows], asked at this staging and never
                      *  kept) where ROWS is in force for Main this session (the shell's `ResidentRows.notInForce` holds too) —
                      *  an asked effect of [ScrollEffects.ROWS_EFFECTS] then plays on text rows, a staging of its own
                      *  ([assembleRows]); null: stage 5's staging, byte for byte. */
                     rows: Motion.Rows? = null,
                     /** Why the text rows were given up for this staging (a row a record cannot hold, a refused pan,
                      *  the region) — it is made in stage 5's form and keeps the reason ([rowsRefused]); null: not given up. */
                     rowsOff: String? = null): ListStaging {
            val layout = paint.layout
            if (cacheSize < CfwModes.STAGE_RESERVE || cacheSize > CfwModes.CACHE2_MAX_RIDERS || cacheSize % 4 != 0)
                throw LintError("no staging for a cache of $cacheSize B (a contract-2 session's 64..256 KiB)")
            if (regionStart % 4 != 0 || regionStart < 0 || regionEnd > cacheSize || regionStart >= regionEnd)
                throw LintError("no staging in the region $regionStart..$regionEnd of a $cacheSize B cache")
            if (!paint.done) throw LintError("Main's staging assembled before its ${paint.n} rows were painted (${paint.next} so far)")
            val n = paint.n
            if (n < 1) throw LintError("Main has no rows to stage")
            if (n > CfwModes.LIST_MAX) throw LintError("Main's $n rows are more than a bound list holds")
            // §8.9: where ROWS is in force for Main and the asked effect plays on text rows,
            // Main's staging is its records and programs alone. What refuses it — a row, a pan or the press, the region — leaves
            // Main in stage 5's form, whole: nothing of that form has been given up yet
            val rowsWhy = rowsOff ?: if (rows == null || motion == null || motion.effect !in ScrollEffects.ROWS_EFFECTS) null
                else try { return assembleRows(paint, listD, bandD, cacheSize, regionStart, regionEnd, motion, stage5, rows, text) }
                catch (e: LintError) { "its rows cannot be text rows: ${e.message}" }
            val l = layout
            val cx = l.content.x
            val rowW = l.content.w - Layout.RAIL_W
            val mA = l.rowsAbove; val mB = l.rowsBelow
            val wraps = n > l.rowsAbove + l.rowsBelow + 1             // `ContentKit.wrapIndex`
            // at stage 5 where Main wraps, the ring form — one more row of the other end each
            // side (M = k + 1: at v = n the lower track's END reads strip row n + M + k), no wrap record
            val ring = stage5 && wraps
            // the strip's margins: the rows Main shows past either end (the wrap's rows are a record of their own)
            val sA = mA + (if (ring) 1 else 0); val sB = mB + (if (ring) 1 else 0)
            val stripRows = sA + n + sB
            if (stripRows * l.rowH > CfwModes.MAX_IMAGE2_H) throw LintError("Main's strip of $stripRows rows is taller than a record (${CfwModes.MAX_IMAGE2_H})")
            val askedEffect = motion?.effect ?: ScrollEffect.DEPTH
            var at = regionStart
            fun next(size: Int): Int { val o = at; at += (size + 3) and 3.inv(); return o }
            // what plays for the asked effect — Crush, Flip and Matrix in version 2 with the gate's token [fx], else
            // their fallback, said. An effect with records ([ScrollEffects.hasRecords]) lays
            // them last, and gives them up first — the staging is then made again without them ([withoutRecords]: the effect
            // plays its fallback with the reason), and the order below of what is given up follows
            val askedPlays = ScrollEffects.plays(askedEffect, fx).let { p -> if (recordsOff != null && ScrollEffects.hasRecords(p.effect)) ScrollEffects.fallback(askedEffect, recordsOff) else p }
                .trailed(motion?.trails == true)
            val recEffect = askedPlays.effect.takeIf { ScrollEffects.hasRecords(it) }
            fun withoutRecords(why: String): ListStaging =
                assemble(paint, listD, bandD, cacheSize, regionStart, regionEnd, widths, motion, room, wrapFit, progSpare, stage5, fx, bandRoom, text, why, rows, rowsWhy)

            // the strip: row form at the pitch, margins as Main shows past the ends; one fixed segment per strip row
            val sl = stripOf(paint, n, wraps, sA, sB, room)
            val stripRow = sl.stripRow
            val seen = sl.seen
            val segPx = l.rowH * rowW
            val strip = Picture("strip", sl.g, sl.levels, sl.encoded, next(sl.slot), sl.slot, sl.segOff, sl.segLen)
            // the wrap's record — the rows a pan across either end shows, (n−1−mA … n−1, 0 … mB): a notch down from the
            // last row and a notch up from row 0 both slide over this same sequence — in segments as the strip, its own slot
            val noWrapRecord = !wraps || wrapFit == WRAP_NONE || ring
            val wrapRow = if (noWrapRecord) IntArray(0) else IntArray(mA + mB + 2) { j -> (n - 1 - mA + j).mod(n) }
            val wrapPic = if (noWrapRecord) null else {
                val wg = Gray8(rowW, wrapRow.size * l.rowH)
                for (j in wrapRow.indices) paint.rowForms[wrapRow[j]]!!.pix.copyInto(wg.pix, j * segPx)
                val wlv = levelsOf(wg)
                val wLen = IntArray(wrapRow.size) { j -> maxOf(segSlack(rleSize(wlv, j * segPx, (j + 1) * segPx)), room?.getOrNull(wrapRow[j]) ?: 0) }
                val wOff = IntArray(wrapRow.size)
                val wEnc = ByteArray(4 + wLen.sum())
                put16(wEnc, 0, rowW); put16(wEnc, 2, wg.h)
                var wo = 4
                for (j in wrapRow.indices) { wOff[j] = wo; padded(wlv, j * segPx, (j + 1) * segPx, wLen[j], "wrap row $j").copyInto(wEnc, wo); wo += wLen[j] }
                val wSlot = (wEnc.size + (if (wrapFit == WRAP_TIGHT) 0 else wEnc.size / STRIP_EXTRA_DIV) + 3) and 3.inv()
                Picture("wrap", wg, wlv, wEnc, next(wSlot), wSlot, wOff, wLen)
            }
            // each row's band form, painted where the band is (the painters snap x and y to the panel's grid), in a slot of
            // its own size with a quarter's slack (the wheel's cells' pattern); a row whose
            // band form changed in the last staging ([bandRoom]) in the largest slot — the largest band form drawn, this
            // staging's or a changing row's last one, with its slack — so a row that changes moves between slots of that
            // one size, the spares and its own, as when every slot had it
            val bandPics = (0 until n).map { i -> paint.bandForms[i]!!.let { g -> g to TextureCacheImage.encode(g) } }
            val bandMax = maxOf(bandPics.maxOf { it.second.size }, bandRoom?.maxOrNull() ?: 0)
            val bigSlot = slack(bandMax)
            val bands = bandPics.mapIndexed { i, (g, enc) -> val sz = if ((bandRoom?.getOrNull(i) ?: 0) > 0) bigSlot else slack(enc.size)
                Picture("band $i", g, levelsOf(g), enc, next(sz), sz) }
            // two spare band slots, the largest: a change writes into a free one and switches the item
            // table to it. Two, so a row whose own slot is its own size keeps a free slot of the largest size after its first
            // move — its second change in one staging (a longer title after a detail) moves, not a full staging — while
            // the free slot it left is taken by what fits it ([restage]: the smallest free slot that holds it)
            val spareSlot = bigSlot
            val spareOffs = listOf(next(spareSlot), next(spareSlot))
            val spareOff = spareOffs.last()
            // the item table: each row's band form (kind 1)
            val itemOffs = IntArray(n) { bands[it].off4 }
            val items4 = next(2 * n) / 4
            // what the region cannot hold is given up in this order — the spare pan slot first (a change of the
            // scroll rows is then a full staging), then the rows' room (the strip's and the band
            // slots'), then the wrap record's slack, then the wrap
            // record itself (here, and once the programs are laid out below)
            fun lessOrNull(spareFirst: Boolean): ListStaging? = when {
                spareFirst && progSpare -> assemble(paint, listD, bandD, cacheSize, regionStart, regionEnd, widths, motion, room, wrapFit, false, stage5, fx, bandRoom, text, recordsOff, rows, rowsWhy)
                room != null && room.any { it > 0 } || bandRoom?.any { it > 0 } == true -> assemble(paint, listD, bandD, cacheSize, regionStart, regionEnd, widths, motion, null, wrapFit, false, stage5, fx, text = text, recordsOff = recordsOff, rows = rows, rowsOff = rowsWhy)
                wrapPic != null -> assemble(paint, listD, bandD, cacheSize, regionStart, regionEnd, widths, motion, null, wrapFit + 1, false, stage5, fx, text = text, recordsOff = recordsOff, rows = rows, rowsOff = rowsWhy)
                else -> null
            }
            // (before the programs are laid out the spare slot is not yet taken: the rungs after it)
            if (at > regionEnd || bands.any { it.off4 > 0xFFFF } || spareOff / 4 > 0xFFFF || items4 > 0xFFFF) {
                if (recEffect != null) return withoutRecords("does not fit: Main's records pass its region's end $regionEnd before ${recEffect.word}'s are laid")
                lessOrNull(spareFirst = false)?.let { return it }
            }
            if (bands.any { it.off4 > 0xFFFF } || spareOff / 4 > 0xFFFF || items4 > 0xFFFF) throw LintError("Main's records pass the u16 off4 reach")
            // every slot a band form can be in is a record the programs know (a parameter names one of them)
            val records = listOfNotNull(strip.record, wrapPic?.record) + bands.map { it.record } + spareOffs.map { Motion.Source.Record(it / 4, rowW, l.lens.h, spareSlot) }
            val staged = ScrollEffects.Staged(l, listD, bandD, bands[0].record, records)
            fun stagedWith(r: ScrollEffects.EffectRecords?) = if (r == null) staged else ScrollEffects.Staged(l, listD, bandD, bands[0].record, records, recs = r)

            // the programs after the item table: the press first (no scroll row changes it), then the pans' slot and, where
            // the region holds it, a spare slot of one size (a change of the scroll rows writes the re-made pans there
            // and SETs the entries — never the strips)
            val progs = ArrayList<Pair<Int, ByteArray>>()
            // the press: the band row at the cursor, one depth notch nearer, never nearer than the screen plane (`DESIGN.md`
            // §3.1's rule for the selection, which the press continues; at Global Depth 4 or less it cannot come forward)
            val pressD = maxOf(0, bandD - Geometry.X_STEP)
            val ds = bandD - pressD
            val pressAt4 = at / 4
            val pressProg = Motion.program(pressAt4, records) {
                track(Rect(cx - bandD, l.lens.y, rowW + ds, l.lens.h), Rect(cx + pressD, l.lens.y, rowW + ds, l.lens.h), Motion.Backdrop.Level(0)) {
                    draw(bands[0].record, x = cx - bandD, xR = cx + bandD, y = l.lens.y, dx = ds, dxR = -ds,
                        ease = Motion.Ease.easeOut, n = PRESS_T, prefs = listOf(Motion.Pref(0, Motion.Field.SRC)))
                }
            }
            next(pressProg.bytes.size)
            progs += pressAt4 * 4 to pressProg.bytes
            val press = Press(pressD, pressProg, listOf(Rule(CfwModes.KIND_ITEM, 0), Rule(CfwModes.KIND_ARG, 0), Rule(CfwModes.KIND_ARG, 0), Rule(CfwModes.KIND_ARG, 0)))
            val asked = widths
            // the record each width's pans draw: the strip; the whole list's also the wrap's record where there is one
            val plans = asked.map { minOf(it, mA) to minOf(it, mB) }.distinct().flatMap { kk ->
                val k = asked.first { minOf(it, mA) == kk.first && minOf(it, mB) == kk.second }
                listOf(kk to 0) +
                    (if (k == WHOLE && wrapPic != null) listOf(kk to WRAP_STRIP) else emptyList()) }
            val specs = plans.flatMap { (kk, sx) -> intArrayOf(1, -1).map { step ->
                PanSpec(asked.first { minOf(it, mA) == kk.first && minOf(it, mB) == kk.second }, kk.first, kk.second, step, sx) } }
            fun rec(sx: Int) = if (sx == 0) strip.record else wrapPic!!.record
            // one period and one T for every program of the staging: the whole list's, by the effect in force
            // (its own tracks' area); the probes' fixed rule is Depth's on C2's fit. At stage 5 the fast DRAW
            // path's fit, which every fire there runs (`FIRMWARE.md` §7.12). By what plays ([askedPlays]), a version-2
            // form checked at every cursor and given up for its fallback where the check refuses it, said
            val slotA = at
            // Scramble's text — each row's glyphs from the runs its paint recorded — and the cells a step draws
            val cellText = if (recEffect != ScrollEffect.SCRAMBLE) null else try { scrambleText(paint) }
                catch (e: LintError) { return withoutRecords("its records cannot be made: ${e.message}") }
            val cellsStep = cellText?.cellsPerStep(l, ring) ?: 0
            val timingOf: (ScrollEffects.Plays) -> Pair<Int, Int> = { pl ->
                if (motion == null) timing(ScrollEffects.areaPx(pl.effect, l, listD, bandD), null)
                else ScrollEffects.timing(pl, l, listD, bandD, motion, stage5, cells = cellsStep) }
            // a record effect's records are made first at the pans' place to size the pan slots (no program's
            // bytes depend on the offsets it names), then laid past the slots — last in the staging, so nothing before them
            // moves. Scramble's lists take the staging's T (their noise) and chunks of k strip rows: the largest k whose
            // lists and pans fit (512 cells, the step budget at every cursor), searched
            val tAsked = timingOf(askedPlays).second
            fun recordsAt(at: Int, k: Int): ScrollEffects.EffectRecords = when (recEffect) {
                ScrollEffect.SCRAMBLE -> ScrollEffects.scrambleRecords(l, cellText!!, stripRow, sA, text ?: throw LintError("no face was given to draw its noise in"), at, tAsked, k)
                else -> ScrollEffects.rainRecords(l, text ?: throw LintError("no face was given to draw its noise in"), at)
            }
            var chunk = 0
            val probe = if (recEffect == null) null else if (recEffect != ScrollEffect.SCRAMBLE) try { recordsAt(slotA, 0) }
                catch (e: LintError) { return withoutRecords("its records cannot be made: ${e.message}") } else {
                var why = ""
                fun fits(k: Int): ScrollEffects.EffectRecords? = try {
                    recordsAt(slotA, k).also { r -> layPans(stagedWith(r), askedPlays, tAsked, slotA, specs, sA, fx) { rec(it) }.first.forEach { checkEveryCursor(it, n, ring, itemOffs) } }
                } catch (e: LintError) { why = e.message ?: "refused"; null }
                var lo = maxOf(mA, mB) + 1
                var best = fits(lo) ?: return withoutRecords("its cells fit no chunk of strip rows: $why")
                chunk = lo
                var hi = stripRows; lo++
                while (lo <= hi) { val mid = (lo + hi) / 2; val r = fits(mid); if (r != null) { best = r; chunk = mid; lo = mid + 1 } else hi = mid - 1 }
                best
            }
            val laid0 = lay(stagedWith(probe), askedPlays, fx, slotA, specs, sA, n, ring, itemOffs, { rec(it) }, timingOf)
            if (recEffect != null && laid0.plays.effect != recEffect) return withoutRecords(laid0.plays.why ?: "its pans were refused")
            // each pan slot holds, with slack, the largest pans and tables at their own T of the effects a programs-only re-make
            // can reach from this staging and the one in force: every effect without records
            // where none is in force, and the record effect alone where it
            // is (a change out of it is a full staging). A re-make that outgrows it is a full staging (said); each
            // effect as it would play here (version 2 with [fx])
            val slotEffects = if (recEffect != null) listOf(recEffect) else ScrollEffect.entries.filter { !ScrollEffects.hasRecords(it) }
            val progSlot = if (!progSpare || motion == null) joined(laid0.parts).size
                else slack(slotEffects.maxOf { e -> val pl = ScrollEffects.plays(e, fx)
                    val te = ScrollEffects.timing(pl, l, listD, bandD, motion.copy(effect = e), stage5, cells = cellsStep).second
                    joined(layPans(stagedWith(probe), pl, te, slotA, specs, sA, fx) { rec(it) }.second).size })
            val slots = if (progSpare && motion != null) 2 else 1
            val recs = if (probe == null) null else try { recordsAt(slotA + slots * progSlot, chunk) }
                catch (e: LintError) { return withoutRecords("does not fit: ${e.message}") }
            val laid = if (recs == null) laid0 else lay(stagedWith(recs), askedPlays, fx, slotA, specs, sA, n, ring, itemOffs, { rec(it) }, timingOf)
            if (recEffect != null && laid.plays.effect != recEffect) return withoutRecords(laid.plays.why ?: "its pans were refused")
            val (period, t) = laid.period to laid.t
            val pans = laid.pans
            progs += laid.parts
            next(progSlot)
            val progSlots = if (slots == 2) intArrayOf(slotA, next(progSlot)) else null
            recs?.let { if (next(it.bytes.size) != it.at) throw LintError("${recEffect!!.word}'s records laid at ${it.at}, not past the pan slots") }
            if (at > regionEnd && recEffect != null) return withoutRecords("does not fit: ${recEffect.word}'s records (${recs?.bytes?.size} B) end at $at, " +
                "past Main's region's end $regionEnd")
            if (at > regionEnd) lessOrNull(spareFirst = true)?.let { return it }
            if (at > regionEnd) throw DoesNotFit("Main's staging ends at $at, past its region's end $regionEnd: ${at - regionStart} B " +
                "for a ${regionEnd - regionStart} B region (the strip ${strip.slot} B, $n band forms ${bands.sumOf { it.slot }} B and two spare slots of $spareSlot B)")
            val progBytes = joined(progs)
            val itemBytes = ByteArray(2 * n).also { b -> itemOffs.forEachIndexed { i, v -> put16(b, 2 * i, v) } }
            val blobs = listOf(Blob(strip.name, strip.off, pad(strip.encoded), strip.raw)) +
                // a band form's slack past its record is never read (a record ends at w × h pixels): not sent
                bands.map { Blob(it.name, it.off, pad(it.encoded), it.raw) } +
                listOfNotNull(wrapPic?.let { Blob(it.name, it.off, pad(it.encoded), it.raw) }) +
                Blob("items", items4 * 4, pad(itemBytes), null) +
                Blob("programs", progs.first().first, pad(progBytes), null) +
                // the record effect's records, last
                listOfNotNull(recs?.let { Blob("${recEffect!!.word}'s records", it.at, pad(it.bytes), null) })
            return ListStaging(layout, listD, bandD, n, cacheSize, period, t, regionStart, regionEnd, strip, bands.toMutableList(), items4, itemOffs,
                spareOffs.associateWith { spareSlot }.toMutableMap(), pans, press, blobs, stripRow, motion, seen, wrapPic, wrapRow, stagedWith(recs), progSlots, progSlot,
                ring, stage5, laid.plays, recordEffect = recs?.let { recEffect }, cellsStep = if (recs != null) cellsStep else 0, rowsRefused = rowsWhy, rowsAsked = rows != null || rowsWhy != null)
        }

        /** The strip as both forms stage it — every row's row form ([Paint.rowForms]) at the pitch, with [sA]
         *  margin rows before row 0 and [sB] after the last ([wraps]: the other end's rows; else blank), each strip row one
         *  fixed segment (its own token stream padded to [segSlack], or [room] for a row that changed), and its slot:
         *  the segments and an eighth more, so a row grown past its segment re-lays the tail in place. [StripLaid.seen]: each
         *  row's first picture's size. */
        internal class StripLaid(val stripRow: IntArray, val g: Gray8, val levels: ByteArray, val encoded: ByteArray,
                                 val segOff: IntArray, val segLen: IntArray, val seen: IntArray, val slot: Int)

        internal fun stripOf(paint: Paint, n: Int, wraps: Boolean, sA: Int, sB: Int, room: IntArray?): StripLaid {
            val l = paint.layout
            val rowW = l.content.w - Layout.RAIL_W
            val stripRows = sA + n + sB
            val stripRow = IntArray(stripRows) { s -> val i = s - sA; if (wraps) i.mod(n) else if (i in 0 until n) i else -1 }
            val sg = Gray8(rowW, stripRows * l.rowH)
            for (s in 0 until stripRows) if (stripRow[s] >= 0)
                paint.rowForms[stripRow[s]]!!.pix.copyInto(sg.pix, s * l.rowH * rowW)
            val slv = levelsOf(sg)
            val segPx = l.rowH * rowW
            val segLen = IntArray(stripRows) { s -> maxOf(segSlack(rleSize(slv, s * segPx, (s + 1) * segPx)),
                stripRow[s].let { r -> if (r >= 0) room?.getOrNull(r) ?: 0 else 0 }) }
            // each row's largest picture so far — its first paint's here
            val seen = IntArray(n) { r -> val s = stripRow.indexOfFirst { it == r }; if (s < 0) 0 else rleSize(slv, s * segPx, (s + 1) * segPx) }
            val segOff = IntArray(stripRows)
            val stripEnc = ByteArray(4 + segLen.sum())
            put16(stripEnc, 0, rowW); put16(stripEnc, 2, sg.h)
            var o = 4
            for (s in 0 until stripRows) {
                segOff[s] = o
                padded(slv, s * segPx, (s + 1) * segPx, segLen[s], "strip row $s").copyInto(stripEnc, o)
                o += segLen[s]
            }
            val stripSlot = (stripEnc.size + stripEnc.size / STRIP_EXTRA_DIV + 3) and 3.inv()
            return StripLaid(stripRow, sg, slv, stripEnc, segOff, segLen, seen, stripSlot)
        }

        /**
         * A window list's staging, form
         * [ListForm.STRIP_WINDOWS] — [paint]'s row forms (a [Paint] with `bands = false`) as ONE strip ([stripOf], Main's
         * builder: one fixed segment per strip row, [room]) and then two pan slots of one size (the programs-only
         * re-make), laid out DOWNWARD so that the last byte is [top] — the wheel block's base (the block is the
         * resident tenant at the END of Main's region; the caller passes its base, by default the end of Main's region,
         * [CfwModes.mainRegion]) — and refused when the first byte would lie below [floor] (Main's end: Main wins an
         * overlap; its default the region's start). The spare pan slot is given up first where the space is short (an
         * effect's change is then a full staging). No band forms, no item table, no press, no wrap record.
         *
         * Stage 5 only (its programs are version 2 — source windows, `FIRMWARE.md` §7.5 — built through the gate's
         * token [fx]) and at 256 KiB only (at 160 KiB Main alone fills the shared reserve); refused for a list of one
         * row (a notch has nowhere to go) and for a strip past a record's 2,048 px (64 strip rows at a 32-px pitch: 56 rows
         * on a ring list at 352). Where the list's own paint wraps (more rows than the height shows: [ringFits]) the ring
         * form — margins of k + 1 rows of the other end each side, LIST-RING (§7.8); otherwise k blank margin rows and the
         * staged edge. Every pan checked at every cursor a notch lands on (windows inside the strip, values, the step
         * budget): a refusal refuses the staging (no other form to fall back to). A [LintError] says why.
         */
        fun assembleWindow(paint: Paint, listD: Int, bandD: Int, cacheSize: Int, motion: ScrollMotion, fx: Motion.Effects?,
                           floor: Int = CfwModes.mainRegion(cacheSize, bind = true).first,
                           top: Int = CfwModes.mainRegion(cacheSize, bind = true).last + 1,
                           room: IntArray? = null, progSpare: Boolean = true,
                           /** `FIRMWARE.md` §8.9 "A window's list on text rows": the text-row gate's token — the list is then
                            *  [assembleRows]', and what refuses it leaves the strip form, the reason kept ([rowsRefused]). [rowsOff]:
                            *  why the token was not given where it was asked; [text]: what draws the alphabet's noise. */
                           rows: Motion.Rows? = null, rowsOff: String? = null, text: TextRasterizer? = null,
                           /** §8.9 "Resident lists": where a staging of so many bytes is to end in the space — the map's word;
                            *  null: at [top]. */
                           place: ((Int) -> Int)? = null): ListStaging {
            val l = paint.layout
            if (fx == null) throw LintError("a window list is bound at stage 5 only (decisions BC O2): its programs are version 2, built through the gate")
            if (cacheSize != CfwModes.CACHE2_MAX_RIDERS) throw LintError("no window list in a ${cacheSize / 1024} KiB session (decisions BC O4: 256 KiB only)")
            if (floor % 4 != 0 || top % 4 != 0 || floor < 0 || top > cacheSize || floor >= top)
                throw LintError("no window-list space $floor..$top in a $cacheSize B cache")
            if (!paint.done) throw LintError("a window list's staging assembled before its ${paint.n} rows were painted (${paint.next} so far)")
            val n = paint.n
            // on text rows a list of any length is taken (a long one as a window of its rows); the strip's bound is the strip's
            if (rows == null || n < 2) windowCountRefusal(l, n)?.let { throw LintError(it) }
            // a document is bound on text rows only (`FIRMWARE.md` §7.11 "A document"): there is no strip form of it
            if (paint.doc != null && rows == null) throw LintError("a document is bound on text rows only — ${rowsOff ?: "ROWS is not in force"}")
            val rowsWhy = rowsOff ?: if (rows == null) null
                else try { return assembleRows(paint, listD, bandD, cacheSize, floor, top, motion, true, rows, text, if (paint.doc != null) ListForm.DOCUMENT else ListForm.STRIP_WINDOWS, place) }
                catch (e: LintError) {
                    // §8.9 "A long list": the space alone leaves here typed — the caller tries a window of fewer rows, and
                    // the strip takes only a list that no window is smaller than
                    if (e is DoesNotFit && (paint.window != null || RowWindow.smaller(n) != null)) throw e
                    "its rows cannot be text rows: ${e.message}"
                }
            if (paint.window != null) throw LintError("a list of ${paint.window.total} rows has no other form — $rowsWhy")
            windowCountRefusal(l, n)?.let { throw LintError("$it; $rowsWhy") }
            val mA = l.rowsAbove; val mB = l.rowsBelow
            val ring = ringFits(l, n)                                   // `ContentKit.wrapIndex`: the list's paint wraps
            val sA = mA + (if (ring) 1 else 0); val sB = mB + (if (ring) 1 else 0)
            val stripRows = sA + n + sB
            val sl = stripOf(paint, n, ring, sA, sB, room)
            val specs = intArrayOf(1, -1).map { PanSpec(WHOLE, mA, mB, it, 0) }
            fun stripAt(off: Int) = Picture("strip", sl.g, sl.levels, sl.encoded, off, sl.slot, sl.segOff, sl.segLen)
            fun stagedOf(strip: Picture) = ScrollEffects.Staged(l, listD, bandD, null, listOf(strip.record), ListForm.STRIP_WINDOWS)
            fun fit(pl: ScrollEffects.Plays, m: ScrollMotion) = ScrollEffects.timing(pl, l, listD, bandD, m, true, ListForm.STRIP_WINDOWS)
            // a pan slot holds the largest of the form's own effects' pans and tables at its own T (a program's bytes do not
            // depend on the offsets it names, so they are measured at a place of the right size first)
            val probe = stripAt(floor)
            val panMax = ScrollEffects.WINDOW_EFFECTS.maxOf { e ->
                val pl = ScrollEffects.playsFor(e, ListForm.STRIP_WINDOWS, fx)
                joined(layPans(stagedOf(probe), pl, fit(pl, motion.copy(effect = e)).second, floor + sl.slot, specs, sA, fx) { probe.record }.second).size
            }
            val progSlot = slack(panMax)
            val slots = if (progSpare && top - (sl.slot + 2 * progSlot) >= floor) 2 else 1
            val start = (place?.invoke(sl.slot + slots * progSlot) ?: top) - sl.slot - slots * progSlot
            if (start < floor) throw LintError("a window list of $n rows needs ${top - start} B (its strip ${sl.slot} B, a pan slot of $progSlot B); " +
                "the space from $floor to $top holds ${top - floor} B — not bound")
            val strip = stripAt(start)
            val staged = stagedOf(strip)
            val slotA = start + sl.slot
            val laid = lay(staged, ScrollEffects.playsFor(motion.effect, ListForm.STRIP_WINDOWS, fx).trailed(motion.trails), fx, slotA, specs, sA, n, ring, IntArray(0), { strip.record }) { pl -> fit(pl, motion) }
            val progBytes = joined(laid.parts)
            if (progBytes.size > progSlot) throw LintError("a window list's pans (${progBytes.size} B) pass their slot ($progSlot B)")
            val blobs = listOf(Blob(strip.name, strip.off, pad(strip.encoded), strip.raw), Blob("programs", slotA, pad(progBytes), null))
            return ListStaging(l, listD, bandD, n, cacheSize, laid.period, laid.t, floor, top, strip, ArrayList(), CfwModes.ITEMS_NONE, IntArray(0),
                HashMap(), laid.pans, null, blobs, sl.stripRow, motion, sl.seen, null, IntArray(0), staged,
                if (slots == 2) intArrayOf(slotA, slotA + progSlot) else null, progSlot, ring, true, laid.plays, ListForm.STRIP_WINDOWS,
                rowsRefused = rowsWhy, rowsAsked = rowsWhy != null)
        }

        /** A window list's [view] painted (its row forms alone) and staged by [assembleWindow] — the checks'
         *  door (the shell paints a row per loop turn). */
        fun buildWindow(layout: Layout, view: WindowView.ListView, kit: ContentKit, listD: Int, bandD: Int, cacheSize: Int, motion: ScrollMotion,
                        fx: Motion.Effects?, floor: Int = CfwModes.mainRegion(cacheSize, bind = true).first,
                        top: Int = CfwModes.mainRegion(cacheSize, bind = true).last + 1,
                        relay: (Gray8, () -> Unit) -> Unit = { _, b -> b() },
                        /** At ladder stage 6 — the token, the cached text its rows are recorded through, the noise's text. */
                        rows: Motion.Rows? = null, runs: wm.damage.core.comp.CachedText? = null, text: TextRasterizer? = null, window: RowWindow? = null,
                        doc: DocShape? = null, picture: ((Int) -> Boolean)? = null): ListStaging {
            val p = Paint(layout, view, kit, bands = rows != null && doc == null, runs = runs.takeIf { rows != null }, rowsPaint = rows != null, window = window, doc = doc, picture = picture)
            while (!p.done) p.step(relay)
            return assembleWindow(p, listD, bandD, cacheSize, motion, fx, floor, top, rows = rows, text = text)
        }

        /**
         * `FIRMWARE.md` §8.9 "Main's staging on text rows": [paint]'s rows as Main's
         * whole staging at ladder stage 6 — [textRowsOf]'s tables, face block and records from [regionStart], then the press
         * ([rowsPress]), then two pan slots of one size — and nothing else: no strip, band pictures, spare slots or item table
         * (LIST's items 0xFFFF). The phone keeps the rows' pictures unsent ([rowPics]). Every record has the room its words can
         * need from the start ([wordsRoom]), so a row that changed in an earlier staging takes no more. A [LintError] where a
         * row, a pan or the press is refused, or the region ends before the second pan slot.
         *
         * §8.9 "A window's list on text rows": [form] [ListForm.STRIP_WINDOWS] — the same without a press (its tap
         * entry is report-only), laid DOWNWARD so that the second pan slot ends at [regionEnd], and refused where its first
         * byte would lie below [regionStart] (Main's end: Main wins).
         */
        private fun assembleRows(paint: Paint, listD: Int, bandD: Int, cacheSize: Int, regionStart: Int, regionEnd: Int, motion: ScrollMotion,
                                 stage5: Boolean, rows: Motion.Rows, text: TextRasterizer?, form: ListForm = ListForm.MAIN_BANDS, place: ((Int) -> Int)? = null): ListStaging {
            val window = form != ListForm.MAIN_BANDS
            val l = paint.layout
            val n = paint.n
            val mA = l.rowsAbove; val mB = l.rowsBelow
            val doc = paint.doc
            val ring = stage5 && paint.window == null && doc == null && ringFits(l, n)
            val count = paint.window?.count ?: n                        // the glasses' list's rows
            val d = describeRows(paint, text, form)
            // a document's two pans step its lines a notch, down and up (`FIRMWARE.md` §7.11 "A document")
            val specs = if (doc != null) intArrayOf(doc.step, -doc.step).map { PanSpec(WHOLE, 0, 0, it, 0) } else intArrayOf(1, -1).map { PanSpec(WHOLE, mA, mB, it, 0) }
            fun noPicture(@Suppress("UNUSED_PARAMETER") strip: Int): Motion.Source.Record = throw LintError("a text-row pan names no picture")
            // the fit — a pan's area and its glyphs a step (the ROWS term)
            fun fit(tr: ScrollEffects.TextRows, pl: ScrollEffects.Plays, m: ScrollMotion) = if (doc != null) ScrollEffects.docTiming(pl, l, doc, m, ScrollEffects.docGlyphsPerStep(tr, doc, doc.step), ScrollEffects.docWalkPerStep(tr, doc, doc.step))
                else ScrollEffects.rowsTiming(pl, l, listD, bandD, m, ScrollEffects.rowsGlyphsPerStep(pl, tr, mA, mB, ring || paint.window != null, listD, bandD))
            fun stagedOf(tr: ScrollEffects.TextRows) = ScrollEffects.Staged(l, listD, bandD, null, emptyList(), form, rows = tr, doc = doc)
            // each pan slot holds the largest of the pans a programs-only re-make can reach: a change out of these effects
            // is a full staging ([recordsRule]; on a window's list every effect plays as one of them). Its bytes do not depend
            // on the offsets it names
            fun slotSize(tr: ScrollEffects.TextRows, off: Int) = slack((if (doc != null) ScrollEffects.DOC_EFFECTS else ScrollEffects.ROWS_EFFECTS).maxOf { e -> ScrollEffects.playsOnRows(e, form)!!.let { pl ->
                joined(layPans(stagedOf(tr), pl, fit(tr, pl, motion.copy(effect = e)).second, off, specs, 0, rows.effects, ::noPicture).second).size } })
            val first = layRows(paint, d, regionStart, ring, form)
            val tr = if (!window) first else {
                val need = ((first.bytes.size + 3) and 3.inv()) + 2 * slotSize(first, regionStart)
                if (regionEnd - need < regionStart) throw DoesNotFit("a window's list of $n text rows needs $need B (the face block ${first.faces!!.bytes.size} B); " +
                    "the space from $regionStart to $regionEnd holds ${regionEnd - regionStart} B")
                layRows(paint, d, ((place?.invoke(need) ?: regionEnd) - need) and 3.inv(), ring, form)
            }
            val staged = stagedOf(tr)
            val pressAt = (tr.end + 3) and 3.inv()
            val press = if (window) null else rowsPress(staged, tr, pressAt / 4, rows.effects)
            if (press != null) checkEveryCursor(Pan(WHOLE, 0, 0, 0, press.program, press.rules, pitch = 0), n, ring, IntArray(0))
            val slotA = pressAt + ((press?.program?.bytes?.size ?: 0) + 3 and 3.inv())
            val asked = (ScrollEffects.playsOnRows(motion.effect, form) ?: throw LintError("${motion.effect.word} does not play on text rows")).trailed(motion.trails)
            val laid = lay(staged, asked, rows.effects, slotA, specs, 0, count, ring, IntArray(0), ::noPicture) { pl -> fit(tr, pl, motion) }
            if (laid.plays != asked) throw LintError(laid.plays.why ?: "its text-row pans were refused")
            val progSlot = slotSize(tr, slotA)
            val end = slotA + 2 * progSlot
            if (end > regionEnd || slotA / 4 > 0xFFFF) throw DoesNotFit("${rowNames(form).first}'s text rows (${tr.bytes.size} B), its ${if (window) "" else "press and "}two pan slots of $progSlot B end at $end, past its region's end $regionEnd")
            val blobs = listOf(Blob("text rows", tr.at, pad(tr.bytes), null), Blob("programs", pressAt, pad(joined(listOfNotNull(press?.let { pressAt to it.program.bytes }) + laid.parts)), null))
            return ListStaging(l, listD, bandD, n, cacheSize, laid.period, laid.t, regionStart, regionEnd, null, ArrayList(), CfwModes.ITEMS_NONE, IntArray(0),
                HashMap(), laid.pans, press, blobs, IntArray(0), motion, IntArray(0), null, IntArray(0), staged, intArrayOf(slotA, slotA + progSlot), progSlot,
                ring, stage5, laid.plays, form, rowsAsked = true, rowPics = (0 until (if (doc != null) n else 2 * n)).mapTo(ArrayList()) { (if (it < n) paint.rowForms[it] else paint.bandForms[it - n])!! })
        }

        /** The press of a text-row staging (§8.9; §6.4 "The tap press") — the band table's row at the cursor (kind 3, arg
         *  0: a tap's step is 0), from the band's plane one depth notch forward, as the picture press ([assemble]). */
        private fun rowsPress(s: ScrollEffects.Staged, tr: ScrollEffects.TextRows, at4: Int, fx: Motion.Effects): Press {
            val l = s.layout
            val cx = l.content.x; val rowW = l.content.w - Layout.RAIL_W
            val pressD = maxOf(0, s.bandD - Geometry.X_STEP)
            val ds = s.bandD - pressD
            return Press(pressD, Motion.program2(at4, fx) {
                track(Rect(cx - s.bandD, l.lens.y, rowW + ds, l.lens.h), Rect(cx + pressD, l.lens.y, rowW + ds, l.lens.h), Motion.Backdrop.Level(0)) {
                    rows(tr.bands, 1, n = PRESS_T, ease = Motion.Ease.easeOut, x = cx - s.bandD, xR = cx + s.bandD, y = l.lens.y, dx = ds, dxR = -ds,
                        prefs = listOf(Motion.Pref(0, Motion.Field.AUX0)))
                }
            }, listOf(Rule(CfwModes.KIND_CURSOR, 0), Rule(CfwModes.KIND_ARG, 0), Rule(CfwModes.KIND_ARG, 0), Rule(CfwModes.KIND_ARG, 0)))
        }

        /**
         * Main's text-row part laid from byte [at] (§8.9's layout [tables, faces][rows]) — the row
         * table (one record per row form, pitch rowH), the band table (one per band form, pitch the lens's height), both
         * [ring] as the staging's strip, both naming the alphabet (Scramble's noise, so any effect of
         * [ScrollEffects.ROWS_EFFECTS] plays on one staging), then `RowRecords.lay`'s face block and records: every row
         * form's, then every band form's. Each record is made from the paint the row's picture was drawn with
         * ([Paint.rowPaint], [Paint.bandPaint]) and checked against that picture pixel for pixel (`RowRecords.describe`);
         * refused (the row named) where a row cannot be a text row — the staging is then stage 5's ([rowsRefused]).
         */
        internal fun textRowsOf(paint: Paint, at: Int, ring: Boolean, text: TextRasterizer?, form: ListForm = ListForm.MAIN_BANDS): ScrollEffects.TextRows =
            layRows(paint, describeRows(paint, text, form), at, ring, form)

        /** What a text-row staging calls its rows and its bands: Main's, or a window's list's. */
        internal fun rowNames(form: ListForm): Pair<String, String> =
            when (form) { ListForm.STRIP_WINDOWS -> "the window's list" to "the window's list's band"; ListForm.DOCUMENT -> "the document" to "the document's band"; ListForm.MAIN_BANDS -> "Main" to "Main's band" }

        /** A list's rows as [describeRows] found them — laid at any place by [layRows] without painting or comparing
         *  a pixel again. [beside]: what the face block holds beside the codes drawn (a window's list: [besideOf]). */
        internal class DescribedRows(val rows: List<RowRecords.Row>, val bands: List<RowRecords.Row>, val asPixels: List<String>,
                                     val entries: Map<wm.damage.core.text.FontSpec, wm.damage.core.comp.GlyphAtlas.Entry>, val noise: List<ByteArray>,
                                     val whole: Set<wm.damage.core.text.FontSpec>, val beside: Map<wm.damage.core.text.FontSpec, Set<Int>>)

        /** §8.9 "The face block of a window's list": the characters the formats write — a count,
         *  a size, a rate, a share, a time, an age — which a live row's change brings. */
        internal const val FORMAT_CHARS = "0123456789.,:;%/()+-·KMGTBkisbhmdwago"

        /** What a window's record can always grow by — one character the block lacks: its picture (an accented letter or a
         *  curly quote of an 18 to 22 px face took up to 130 B, measured with Clear Sans), its PIECE and the RUN's second head. */
        internal const val WINDOW_GROWTH = 160

        /** What a window's face block holds beside the codes its rows draw, per face — its line faces (the face that
         *  draws the most characters of the row forms, and that of the band forms: where a title is) every ASCII character;
         *  every other face two rows or more name [FORMAT_CHARS]; a face one row alone names (a font's preview) nothing. */
        internal fun besideOf(rowPaint: List<List<wm.damage.core.comp.PaintDraw>>, bandPaint: List<List<wm.damage.core.comp.PaintDraw>>): Map<wm.damage.core.text.FontSpec, Set<Int>> {
            fun texts(p: List<wm.damage.core.comp.PaintDraw>) = p.filterIsInstance<wm.damage.core.comp.TextDraw>()
            fun line(ps: List<List<wm.damage.core.comp.PaintDraw>>) = ps.flatMap { texts(it) }.groupBy { it.spec }.maxByOrNull { (_, ds) -> ds.sumOf { it.text.length } }?.key
            val lines = setOfNotNull(line(rowPaint), line(bandPaint))
            val named = rowPaint.indices.flatMap { i -> (texts(rowPaint[i]) + texts(bandPaint[i])).map { it.spec }.distinct() }.groupingBy { it }.eachCount()
            return named.filter { (f, k) -> f in lines || k > 1 }.mapValues { (f, _) -> if (f in lines) (33..126).toSet() else FORMAT_CHARS.mapTo(HashSet()) { it.code } }
        }

        /** Each row's and each band's description from its recorded paint, checked against its picture ([textRowsOf]), and
         *  what the face block is to hold. Refused (a [LintError]) where no paint, atlas or noise text is there. */
        private fun describeRows(paint: Paint, text: TextRasterizer?, form: ListForm): DescribedRows {
            val window = form != ListForm.MAIN_BANDS
            val doc = form == ListForm.DOCUMENT                         // no band forms (`FIRMWARE.md` §8.9 "A document on text rows")
            val ct = paint.runs ?: throw LintError("no paint was recorded for them (cached text is off)")
            val a = ct.atlas ?: throw LintError("no atlas holds its faces")
            val noiseText = text ?: throw LintError("no text draws the alphabet's noise")
            val n = paint.n
            fun drawn(i: Int, ps: Array<List<wm.damage.core.comp.PaintDraw>?>, what: String) =
                ps[i] ?: throw LintError("row $i's $what was painted without its paint recorded")
            val specs = (0 until n).flatMap { drawn(it, paint.rowPaint, "row form") + (if (doc) emptyList() else drawn(it, paint.bandPaint, "band form")) }
                .filterIsInstance<wm.damage.core.comp.TextDraw>().map { it.spec }.distinct()
            // the line face's every ASCII character beside what the atlas packs of it — which is only what
            // has been drawn, and a new title brings letters it gains after this staging
            // — a window's list by its own rule ([besideOf]), the entries with every ASCII character beside for its faces
            val whole = if (window) emptySet() else setOf(MainSurface.FACES[1])
            val beside = if (window) besideOf((0 until n).map { drawn(it, paint.rowPaint, "row form") }, (0 until n).map { if (doc) emptyList() else drawn(it, paint.bandPaint, "band form") }) else emptyMap()
            val entries = (specs + whole).distinct().associateWith { f -> (if (f in whole || f in beside) a.withAscii(f) else a.entry(f)) ?: throw LintError("its face $f is not in the atlas") }
            val kern: (wm.damage.core.text.FontSpec) -> (Char, Char) -> Int = { f -> ct.kernOf(f) }
            // the last fallback: a row the description refuses (ink no item records, a glyph the picture cuts) goes
            // as pixels: its record is one PIECE of its own picture at L 15, which draws it pixel for pixel at rest; the
            // reason is kept and said. A character the atlas does not pack is its own small PIECE
            val asPixels = ArrayList<String>()
            val (rowName, bandName) = rowNames(form)
            // a document's picture line (a figure's strip with its pixels) goes straight to that PIECE: no refusal to say
            val pictures = (0 until n).filterTo(HashSet()) { doc && paint.picture?.invoke(it) == true }
            val rows = (0 until n).map { i -> if (i in pictures) asPiece(rowName, i, paint.rowForms[i]!!)
                else describedRow(rowName, i, paint.rowForms[i]!!, drawn(i, paint.rowPaint, "row form"), entries, kern, asPixels) }
            val bands = if (doc) emptyList() else (0 until n).map { i -> describedRow(bandName, i, paint.bandForms[i]!!, drawn(i, paint.bandPaint, "band form"), entries, kern, asPixels) }
            return DescribedRows(rows, bands, asPixels, entries, ScrollEffects.noiseRecords(noiseText, "${rowNames(form).first}'s text rows"), whole, beside)
        }

        /** [d]'s tables, face block and records laid from byte [at], each record in its room: Main's by what its words can need
         *  ([wordsRoom]); a window's by the longest record of its form in the list, so a short row takes a long one's
         *  words, and never under [WINDOW_GROWTH] past its own size; a line the form's edge cuts is a picture, new at every change
         *  (Music's clock under the band), and has its bytes once more. */
        private fun layRows(paint: Paint, d: DescribedRows, at: Int, ring: Boolean, form: ListForm): ScrollEffects.TextRows {
            val n = paint.n
            val rows = d.rows; val bands = d.bands
            val tab = (8 + 2 * n + 3) and 3.inv()
            // [tables][faces][rows] (§8.9): the face block, then each record in its room ([recordRoom], [wordsRoom]: a changed
            // row is written in place while it fits) — rows 0..n − 1, then the bands
            // a document lays its row table alone (no band table, `FIRMWARE.md` §8.9 "A document on text rows")
            val doc = paint.doc
            val tables = if (doc != null) 1 else 2
            // a face block past the cache's reach (a document's pictures are its PIECEs') is the space: a window of fewer rows is tried
            val faces = try { RowRecords.faceBlock(at + tables * tab, rows + bands, d.entries, d.noise, d.whole, d.beside, rainAt = paint.layout) }
                catch (e: RowRecords.PastReach) { if (form == ListForm.MAIN_BANDS) throw e else throw DoesNotFit("${rowNames(form).first} of $n text rows: its face block laid from $at does not fit — ${e.message}") }
            val line = MainSurface.FACES[1]
            val le = d.entries[line]
            val rowW = paint.layout.content.w - Layout.RAIL_W
            fun words(r: RowRecords.Row, band: Boolean) = MainSurface.words(rowW, band,
                r.items.filterIsInstance<RowRecords.Run>().filter { it.face != line }.maxOfOrNull { it.x + it.advs.sum() } ?: 0)
            val largest = if (form == ListForm.MAIN_BANDS) emptyList() else listOf(rows, bands).map { rs -> rs.maxOfOrNull { RowRecords.record(it, faces, faces.end / 4).bytes.size } ?: 0 }
            fun cutWords(r: RowRecords.Row) = r.items.sumOf { if (it is RowRecords.Piece && it.words) pad(TextureCache.Image2(it.w, it.h, it.levels).encode()).size else 0 }
            fun roomOf(r: RowRecords.Row, band: Boolean, size: Int) = maxOf(recordRoom(size),
                if (form != ListForm.MAIN_BANDS) maxOf(recordRoom(largest[if (band) 1 else 0]), size + WINDOW_GROWTH) + cutWords(r) else wordsRoom(r, words(r, band), line, le!!))
            val out = java.io.ByteArrayOutputStream()
            var here = faces.end
            val recs = ArrayList<Motion.RowRecord>(rows.size + bands.size)
            val recAt = IntArray(rows.size + bands.size); val recRoom = IntArray(rows.size + bands.size)
            for ((k, r) in (rows + bands).withIndex()) {
                // a window's list so large that no offset names its last records is a list that does not fit, typed as such
                if (form != ListForm.MAIN_BANDS && here / 4 > 0xFFFF) throw DoesNotFit("${rowNames(form).first} of $n text rows passes the cache's last byte at record ${k + 1} of ${rows.size + bands.size}, laid from $at")
                val rec = RowRecords.record(r, faces, here / 4)
                recAt[k] = here; recRoom[k] = roomOf(r, k >= n, rec.bytes.size)
                out.write(rec.bytes); repeat(recRoom[k] - rec.bytes.size) { out.write(0) }
                recs += rec; here += recRoom[k]
            }
            val l = paint.layout
            // a window's tables name its records in the window's order (read live: a rebase moves it)
            fun named(from: Int): List<Motion.RowRecord> = paint.window?.let { w -> object : AbstractList<Motion.RowRecord>() {
                override val size = n
                override fun get(index: Int) = recs[from + w.slotAt(index)]
            } } ?: recs.subList(from, from + n)
            val rowTable = Motion.RowTable(at / 4, doc?.lineH ?: l.rowH, named(0), ring, faces.alphabet)
            val bandTable = if (doc != null) rowTable else Motion.RowTable((at + tab) / 4, l.lens.h, named(n), ring, faces.alphabet)
            val bytes = rowTable.bytes + (if (doc != null) ByteArray(0) else bandTable.bytes) + faces.bytes + out.toByteArray()
            return ScrollEffects.TextRows(at, bytes, rowTable, bandTable,
                IntArray(n) { rowGlyphs(recs[it]) }, IntArray(bands.size) { rowGlyphs(recs[n + it]) }, d.asPixels,
                faces, recAt, recRoom, recs, paint.window, (rows + bands).count { r -> r.items.any { it is RowRecords.Piece && it.words } },
                // a document's: the PIECE bytes each line's record names, the fit's picture term (`ScrollEffects.docWalkPerStep`)
                if (doc == null) IntArray(0) else IntArray(n) { k -> rows[k].items.sumOf { if (it is RowRecords.Piece) TextureCache.Image2(it.w, it.h, it.levels).encode().size else 0 } })
        }

        /** The letters and digits [e] packs: what the room below measures the line face by. */
        private fun wordCodes(e: wm.damage.core.comp.GlyphAtlas.Entry): List<Int> =
            (33..255).filter { it.toChar().isLetterOrDigit() && e.packs(it.toChar()) }.ifEmpty { throw LintError("the line face packs no letter") }

        /** The longest record [r]'s words can need while they fit its form ([words]): its icon
         *  and its name as they are, and, of the form's cases, the most its lines take — each line the codes of the line
         *  face's narrowest letter its width holds (2 B each, a RUN head a [wm.damage.core.comp.CachedText.MAX_RUN]) —, its
         *  blocks and its lines' marks (a FILL is 10 B, §8.4) and the band's two rules. A line of real text is shorter by a
         *  third (modeled), which is what a character the host draws takes (a PIECE, a RUN head more, its picture). */
        internal fun wordsRoom(r: RowRecords.Row, words: List<MainSurface.Companion.Words>, line: wm.damage.core.text.FontSpec, e: wm.damage.core.comp.GlyphAtlas.Entry): Int {
            val narrow = wordCodes(e).minOf { e.images[it - 32].w }
            val fixed = 4 + 8 + r.items.sumOf { if (it is RowRecords.Run && it.face != line) 10 + 2 * it.codes.size else 0 } + (if (words[0].widths.size > 1) 20 else 0)
            val most = words.maxOf { w -> 10 * w.fills + w.widths.sumOf { px -> (px / narrow).let { c -> 2 * c + 10 * ((c + wm.damage.core.comp.CachedText.MAX_RUN - 1) / wm.damage.core.comp.CachedText.MAX_RUN) } } }
            return (fixed + most + 3) and 3.inv()
        }

        /** A paint list recorded on a picture before its crop, in the crop's coordinates — text runs as `Paint`'s
         *  runs, icons and fills by the same offset. */
        internal fun movedPaint(ps: List<wm.damage.core.comp.PaintDraw>, dx: Int, dy: Int): List<wm.damage.core.comp.PaintDraw> = ps.map { d ->
            when (d) {
                is wm.damage.core.comp.TextDraw -> wm.damage.core.comp.TextDraw(Rect(d.rect.x + dx, d.rect.y + dy, d.rect.w, d.rect.h), d.text, d.spec,
                    d.x + dx, d.y + dy, d.level, d.keep, d.keepEnd)
                is wm.damage.core.comp.IconDraw -> wm.damage.core.comp.IconDraw(d.x + dx, d.y + dy, d.w, d.h, d.levels, d.words)
                is wm.damage.core.comp.FillDraw -> wm.damage.core.comp.FillDraw(Rect(d.rect.x + dx, d.rect.y + dy, d.rect.w, d.rect.h), d.v)
            }
        }

        /** The record room a text row's record is laid in — its size and a quarter more, at least 16 B — so a changed
         *  row's record is written in place ([restage]) while it fits. */
        internal fun recordRoom(size: Int): Int = ((size + 3) and 3.inv()) + (((size / 4 + 16) + 3) and 3.inv())

        /** [list]'s row [i] described from its picture [pic] and the paint [ps] it was drawn with — or, refused
         *  (as pixels), one PIECE of the picture at L 15, the reason added to [asPixels]. */
        internal fun describedRow(list: String, i: Int, pic: Gray8, ps: List<wm.damage.core.comp.PaintDraw>, entries: Map<wm.damage.core.text.FontSpec, wm.damage.core.comp.GlyphAtlas.Entry>,
                                  kern: (wm.damage.core.text.FontSpec) -> (Char, Char) -> Int, asPixels: MutableList<String>): RowRecords.Row =
            try { RowRecords.describe(list, i, pic, ps, entries, kern) } catch (e: LintError) {
                asPixels += e.message ?: "$list row $i"
                asPiece(list, i, pic)
            }

        /** [list]'s row [i] as one PIECE of its picture [pic] at L 15, which draws it pixel for pixel at rest. */
        internal fun asPiece(list: String, i: Int, pic: Gray8): RowRecords.Row =
            RowRecords.Row(list, i, listOf(RowRecords.Piece(pic.w, pic.h, ByteArray(pic.w * pic.h) { Pack.level(pic.pix[it].toInt() and 0xFF).toByte() }, 0, 0, 15)))

        /** Scramble's text from [paint]'s runs ([Paint.runs]: its atlas's entries and its kerning) — refused
         *  where no runs were recorded (cached text off, or no atlas): Scramble then plays Depth, said. */
        internal fun scrambleText(paint: Paint): ScrollEffects.ScrambleText {
            val ct = paint.runs ?: throw LintError("no text runs were recorded for its cells (cached text is off)")
            val a = ct.atlas ?: throw LintError("no atlas holds Main's faces")
            fun glyphs(rs: List<wm.damage.core.comp.TextDraw>?) = wm.damage.core.motion.CellLists.glyphs(rs ?: emptyList(), { a.entry(it) }, { ct.kernOf(it) })
            val rows = List(paint.n) { glyphs(paint.rowRuns[it]) }
            val bands = List(paint.n) { glyphs(paint.bandRuns[it]) }
            return ScrollEffects.ScrambleText(rows, bands, (rows + bands).flatten().map { it.first }.distinct().associateWith { a.entry(it)!! })
        }

        /** What plays' ([plays]) pans for [specs] over [t] steps laid out from the byte offset [off] — its ease tables
         *  first (Fall's one, Flip's two), then the programs back to back, each 4-byte aligned: the pans, and the (offset,
         *  bytes) to write. [fx]: the gate's token, for a version-2 form. */
        internal fun layPans(staged: ScrollEffects.Staged, plays: ScrollEffects.Plays, t: Int, off: Int, specs: List<PanSpec>, marginA: Int,
                             fx: Motion.Effects?, rec: (Int) -> Motion.Source.Record): Pair<List<Pan>, List<Pair<Int, ByteArray>>> {
            var at = off
            val parts = ArrayList<Pair<Int, ByteArray>>()
            val tables = ScrollEffects.tables(plays, t).map { e -> Motion.Ease.Table(at / 4, e).also { tb -> parts += at to pad(tb.record); at += pad(tb.record).size } }
            val pitch = staged.doc?.let { -it.lineH } ?: ScrollEffects.pitch(plays, staged.layout, staged.form)
            val pans = specs.map { sp ->
                // on a text-row staging the pans draw the rows' records (§8.9): no picture of it exists to name ([rec])
                val prog = staged.rows?.let { tr -> (fx ?: throw LintError("§8.4: ROWS is a version-2 verb — text-row pans are built only through the gate (EFFECTS in force)")).let { f ->
                    if (staged.doc != null) ScrollEffects.docPan(plays.effect, staged, tr, sp.step, t, at / 4, f, plays.trails)
                    else ScrollEffects.rowsPan(plays.effect, staged, tr, sp.kA, sp.kB, sp.step, t, at / 4, tables, f, plays.trails) } }
                    ?: ScrollEffects.program(plays, staged, rec(sp.strip), sp.kA, sp.kB, sp.step, t, at / 4, tables, fx)
                parts += at to prog.bytes
                at += (prog.bytes.size + 3) and 3.inv()
                Pan(sp.k, sp.kA, sp.kB, sp.step, prog, if (staged.doc != null) ScrollEffects.docRules(sp.step) else if (staged.rows != null) ScrollEffects.rowsRules(plays.effect, sp.step, sp.kA, staged.rows.window?.lo ?: 0)
                    else ScrollEffects.rules(plays, staged.form, staged.layout, marginA, sp.step, sp.kA), sp.strip, pitch)
            }
            return pans to parts
        }

        /** Pans laid out ([layPans]) with their period and T, and what they draw. */
        internal class Laid(val plays: ScrollEffects.Plays, val period: Int, val t: Int, val pans: List<Pan>, val parts: List<Pair<Int, ByteArray>>)

        /**
         * The pans of [plays0] at the [timing] it gives, laid out from [off] — and a version-2 form
         * checked at every cursor a notch lands on ([checkEveryCursor]); a form the check refuses gives way to its fallback
         * (Crush → Slide, Flip → its height turn, Matrix → Depth), the refusal said in [Laid.plays]. [n] rows, [ring] and [itemOffs] are the
         * staging's (the parameters the glasses compute).
         */
        internal fun lay(staged: ScrollEffects.Staged, plays0: ScrollEffects.Plays, fx: Motion.Effects?, off: Int, specs: List<PanSpec>, marginA: Int,
                         n: Int, ring: Boolean, itemOffs: IntArray, rec: (Int) -> Motion.Source.Record, timing: (ScrollEffects.Plays) -> Pair<Int, Int>): Laid {
            fun once(p: ScrollEffects.Plays): Laid {
                val (period, t) = timing(p)
                val (pans, parts) = layPans(staged, p, t, off, specs, marginA, fx, rec)
                if (p.v2) for (pan in pans) checkEveryCursor(pan, n, ring, itemOffs)
                return Laid(p, period, t, pans, parts)
            }
            // a window list's every strip form is version 2 and has no other to fall back to — a refusal refuses
            // the staging (the caller says why). On text rows a refused pan comes back as its fallback, as Main's, and
            // the caller gives the text rows up (a re-make: staged again whole)
            // a document has no other form either: a refused pan (the 80 % check) refuses its staging, the reason said
            if (!plays0.v2 || staged.form == ListForm.STRIP_WINDOWS && staged.rows == null || staged.doc != null) return once(plays0)
            return try { once(plays0) } catch (e: LintError) {
                once(ScrollEffects.fallback(plays0.effect, "the offline check refuses its version-2 pans: ${e.message}"))
            }
        }

        /** The share of the step budget's cap one bound program may take at any cursor, with
         *  20 % left for anything else drawing, the notice's timer among them. */
        const val BUDGET_PCT = 80

        /**
         * [pan] with the parameters the glasses
         * compute at EVERY cursor a notch of its step lands on (`FIRMWARE.md` §6.2 step 9; on a [ring] list kinds 1 and 2 at
         * the virtual row, §7.8) — every source window inside its record (5), every value (12), and its step budget C at
         * most [BUDGET_PCT] % of the cap (§7.12, the DSL's calculator). A [LintError] names the first that is not.
         * And no seed mixed with the fire's tag — a bound fire's tag is each lens's own S (§6.4), which can
         * differ between the lenses, so a seed with it (opt bit 7 of PIECES or GLYPHS, §7.2) would draw each eye its own.
         */
        internal fun checkEveryCursor(pan: Pan, n: Int, ring: Boolean, itemOffs: IntArray) {
            if (pan.program.tracks.any { t -> t.segments.any { (it.verb == Motion.PIECES || it.verb == Motion.GLYPHS) && it.opt and 0x80 != 0 } })
                throw LintError("a bound program's seed mixes the fire's tag (opt bit 7, §7.2): a local fire's tag is each lens's own S (§6.4), so each eye would draw its own")
            cursors@ for (c in 0 until n) {
                val v = c + pan.step
                if (!ring && v !in 0 until n) continue                   // the edge: nothing plays there
                val p = IntArray(4)
                for ((i, r) in pan.rules.withIndex()) p[i] = when (r.kind) {
                    CfwModes.KIND_ARG -> r.arg
                    CfwModes.KIND_ITEM -> { val j = if (ring) Math.floorMod(v + r.arg, n) else v + r.arg; if (j !in 0 until n) continue@cursors; s16(itemOffs[j]) }
                    CfwModes.KIND_PITCH -> (v.toLong() * pan.pitch + r.arg).let { x ->
                        if (x !in Short.MIN_VALUE..Short.MAX_VALUE) throw LintError("P$i = $x at cursor $c step ${pan.step} is outside s16 (12)"); x.toInt() }
                    // §7.8: kind 3 — the cursor before the move, on any list
                    CfwModes.KIND_CURSOR -> (c.toLong() + r.arg).let { x ->
                        if (x !in Short.MIN_VALUE..Short.MAX_VALUE) throw LintError("P$i = $x at cursor $c step ${pan.step} is outside s16 (12)"); x.toInt() }
                    else -> throw LintError("a parameter rule of kind ${r.kind}")
                }
                val cost = pan.program.cost(p)                           // the walk: every window and value at these P
                if (cost * 100 > Motion.BUDGET_CAP * BUDGET_PCT) throw LintError("§7.12: C ${"%,d".format(cost)} u at cursor $c step ${pan.step} " +
                    "is past $BUDGET_PCT % of the cap ${"%,d".format(Motion.BUDGET_CAP)}")
            }
        }

        /** (offset, bytes) parts as one span from the first part's offset to the last one's end. */
        internal fun joined(parts: List<Pair<Int, ByteArray>>): ByteArray =
            ByteArray(parts.maxOf { (o, b) -> o + b.size } - parts.first().first).also { out -> for ((o, b) in parts) b.copyInto(out, o - parts.first().first) }

        /** Main's row [row] in its row form, [l.rowH] tall and the row's width (the rail aside), at y 0 — the pitch is
         *  even (`Layout`), so the painters' 2-px snap lands as at its place in the strip. */
        internal fun paintStripRow(view: WindowView.ListView, l: Layout, row: Int, relay: (Gray8, () -> Unit) -> Unit): Gray8 =
            paintStripRow(view, l, row, l.rowH, relay)

        /** The same [h] tall: a document's line (`FIRMWARE.md` §8.9 "A document on text rows"). */
        internal fun paintStripRow(view: WindowView.ListView, l: Layout, row: Int, h: Int, relay: (Gray8, () -> Unit) -> Unit): Gray8 {
            val cx = l.content.x
            val rowW = l.content.w - Layout.RAIL_W
            val g = Gray8(cx + rowW, h)
            relay(g) { view.paintRow(g, row, Rect(cx, 0, rowW, h), false) }
            return crop(g, Rect(cx, 0, rowW, h))
        }

        /** Main's row [row] in the band, as `ContentKit.paintLensBand` paints it, cropped to the band (the rail aside). */
        internal fun paintBandForm(view: WindowView.ListView, kit: ContentKit, l: Layout, row: Int, relay: (Gray8, () -> Unit) -> Unit): Gray8 {
            val rowW = l.content.w - Layout.RAIL_W
            val g = Gray8(l.content.x + l.lens.w, l.lens.bottom)
            relay(g) { kit.paintLensBand(g, l, view, row) }
            return crop(g, Rect(l.lens.x, l.lens.y, rowW, l.lens.h))
        }

        private fun levelsOf(g: Gray8) = ByteArray(g.pix.size) { Pack.level(g.pix[it].toInt() and 0xFF).toByte() }

        private fun cost(n: Int) = if (n <= 15) 1 else if (n <= 255) 2 else 4

        /** The natural length of `levels[from, to)`'s token stream (`Rle`'s forms, no run crossing the ends). */
        internal fun rleSize(levels: ByteArray, from: Int, to: Int): Int {
            var size = 0
            var i = from
            while (i < to) {
                val c = levels[i]
                var n = 1
                while (i + n < to && levels[i + n] == c && n < 65535) n++
                size += cost(n); i += n
            }
            return size
        }

        /**
         * `levels[from, to)` as one RLE token stream (`FIRMWARE.md` §4's v2 tokens, `Rle.encodeLevels`' canonical forms:
         * a run of 1..15 in one byte, 16..255 in two, 256..65535 in four; no run crosses the ends) made exactly [size]
         * bytes long by splitting runs: a single pixel peeled off a run, the rest kept in its own class, adds exactly one
         * byte. Null when the natural stream is longer than [size] or the runs cannot give the bytes asked. Every token
         * stays canonical, so the decoder sees nothing it does not see in any record.
         */
        internal fun rlePadded(levels: ByteArray, from: Int, to: Int, size: Int): ByteArray? {
            var d = size - rleSize(levels, from, to)
            if (d < 0) return null
            val out = ByteArray(size)
            var o = 0
            fun put(c: Int, n: Int) {
                when {
                    n <= 15 -> out[o++] = ((n shl 4) or c).toByte()
                    n <= 255 -> { out[o++] = c.toByte(); out[o++] = n.toByte() }
                    else -> { out[o++] = c.toByte(); out[o++] = 0; out[o++] = (n and 0xFF).toByte(); out[o++] = ((n shr 8) and 0xFF).toByte() }
                }
            }
            var i = from
            while (i < to) {
                val c = levels[i].toInt() and 0x0F
                var n = 1
                while (i + n < to && levels[i + n] == levels[i] && n < 65535) n++
                i += n
                val floor = if (n <= 15) 1 else if (n <= 255) 16 else 256
                val peel = minOf(d, n - floor)
                d -= peel
                repeat(peel) { put(c, 1) }
                put(c, n - peel)
            }
            return if (d == 0 && o == size) out else null
        }

        /** [rlePadded] where its segment was sized from these runs (never shorter than them): null there means the runs
         *  cannot give the bytes — a row of one-pixel runs has none to split — and that is a [LintError] naming [what], so
         *  the staging is refused (a re-stage: dropped) through the path that exists, never a fault in the pump. */
        internal fun padded(levels: ByteArray, from: Int, to: Int, size: Int, what: String): ByteArray =
            rlePadded(levels, from, to, size) ?: throw LintError("$what cannot be padded to its segment of $size B (its runs take " +
                "${rleSize(levels, from, to)} B and padding splits runs: a run of one pixel has none to give)")

        private fun put16(b: ByteArray, at: Int, v: Int) { b[at] = (v and 0xFF).toByte(); b[at + 1] = ((v shr 8) and 0xFF).toByte() }

        private fun crop(g: Gray8, r: Rect): Gray8 = Gray8(r.w, r.h).also { out ->
            for (y in 0 until r.h) System.arraycopy(g.pix, (r.y + y) * g.w + r.x, out.pix, y * r.w, r.w)
        }

        private fun pad(b: ByteArray) = if (b.size % 4 == 0) b else b.copyOf((b.size + 3) / 4 * 4)
    }
}

/** A v2 record of a picture's levels (`[w u16][h u16][RLE]`, `TextureCache.Image2`). */
internal object TextureCacheImage {
    fun encode(g: Gray8): ByteArray = wm.damage.core.wire.TextureCache.Image2(g.w, g.h,
        ByteArray(g.pix.size) { Pack.level(g.pix[it].toInt() and 0xFF).toByte() }).encode()
}

/**
 * RIGHT's notify-114 (`FIRMWARE.md` §5.8) as the transport's `motion` note says it — its form is
 * `DamageMsg.Motion.describe()`'s, which `MainStagingTest` pins. The notice box reads it for a refused PLAY.

 */
internal object MotionNotify {
    data class Notify(val tag: Int, val outcome: String, val drawn: Long?, val folded: Long?, val stepUs: Long?)

    private val NOTIFY = Regex("""^seq \S+ slot \S+ tag 0x([0-9a-f]{4}) (?:(drew its last step|closed while drawing|outcome \S+) ordinal \S+ drawn (\S+) folded (\S+) stepUs (\S+)|refused \((.*)\))""")

    fun parse(detail: String): Notify? {
        val m = NOTIFY.find(detail) ?: return null
        val g = m.groupValues
        val outcome = when {
            g[2] == "drew its last step" -> "drew"
            g[2] == "closed while drawing" -> "closed"
            g[2].isNotEmpty() -> g[2]
            else -> "refused: ${g[6]}"
        }
        return Notify(g[1].toInt(16), outcome, g[3].toLongOrNull(), g[4].toLongOrNull(), g[5].toLongOrNull())
    }
}
