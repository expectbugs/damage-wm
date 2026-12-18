package wm.damage.core.shell

import wm.damage.core.transport.LinkState
import wm.damage.core.transport.bind
import wm.damage.core.transport.rows

/**
 * `FIRMWARE.md` §8.9 "Resident lists", "When a write waits": what stays staged in Main's region beside Main at
 * ladder stage 6, and which motion may still draw from it. Context for the reader: Adam's own glasses on his own firmware
 * fork (display-rendering work on a personal device). Nothing here sends, waits or reads a clock: the shell asks and tells.
 * A holder is a key, a byte range and how it is made to leave; it need not be a list.
 * Loop-confined; emptied by the shell with the stage registry.
 */
class ResidentRows {
    /** One holder's bytes [at]; [leave]: its owner drops it (its records, its books), told why. */
    class Held(val key: Any, val at: IntRange, val leave: (String) -> Unit) {
        /** The map's count of uses when it was last placed or in front: the smallest is the least recently used. */
        var used = 0L
            internal set
    }

    private val held = ArrayList<Held>()
    private var uses = 0L
    /** This process: returns to a resident list (nothing staged), and the holders [place] made leave. */
    var returns = 0
    var evictions = 0
    val holders: List<Held> get() = held.toList()

    /** [key] holds [at] from now on, the most recently used — or used last when [used] says (staged again behind Main). */
    fun hold(key: Any, at: IntRange, used: Long? = null, leave: (String) -> Unit) { left(key); held += Held(key, at, leave).also { it.used = used ?: ++uses } }
    /** [key] came in front. */
    fun use(key: Any) { held.firstOrNull { it.key === key }?.used = ++uses }
    /** When [key] was last used, as the map counts uses (null: not resident). */
    fun usedAt(key: Any): Long? = held.firstOrNull { it.key === key }?.used
    /** [key] left (its owner dropped it). */
    fun left(key: Any) { held.removeAll { it.key === key } }

    /** Where [place] puts a holder: it ends at the byte [end], once [evicted] have left, in that order. */
    class Place(val end: Int, val evicted: List<Held>)

    /**
     * A place for a holder of [need] bytes in [area]: the highest gap that holds it, after the fewest others whose removal makes
     * one have left — the one used last stays wherever any other choice exists; among choices
     * of equal number that one goes whose most recently used member is the oldest; never one whose motion may draw
     * ([mayDraw]). What makes a gap lies side by side, so every run of neighbours is a choice. Null: none. Nothing is changed
     * here. [waits] then says whether one that may draw stands in the way (the caller asks again after the motion's end).
     */
    fun place(need: Int, area: IntRange): Place? {
        val size = (need + 3) and 3.inv()
        if (size > area.last + 1 - area.first) return null
        gap(size, area, held)?.let { return Place(it, emptyList()) }
        val here = held.filter { meet(it.at, area) }.sortedBy { it.at.first }
        val last = held.maxByOrNull { it.used }
        val go = here.indices.flatMap { a -> (a until here.size).map { b -> here.subList(a, b + 1) } }
            .filter { run -> run.none { mayDraw(it.at) } && gap(size, area, held - run.toSet()) != null }
            .minWithOrNull(compareBy({ last in it }, { it.size }, { run -> run.maxOf { it.used } }, { run -> run.sumOf { it.used } })) ?: return null
        return Place(gap(size, area, held - go.toSet())!!, go.sortedBy { it.used })
    }

    /** A holder whose motion may draw keeps bytes of [area]: what [place] refused may go after its end. */
    fun waits(need: Int, area: IntRange): Boolean = need <= area.last + 1 - area.first && held.any { mayDraw(it.at) && meet(it.at, area) }

    private fun gap(size: Int, area: IntRange, stay: List<Held>): Int? {
        var end = area.last + 1
        for (h in stay.filter { meet(it.at, area) }.sortedByDescending { it.at.first }) {
            if (end - ((h.at.last + 4) and 3.inv()) >= size) return end
            end = minOf(end, h.at.first and 3.inv())
        }
        return end.takeIf { it - area.first >= size }
    }

    // ------------------------------------------------------------------ the hold: the motion that may draw
    /** What a LIST on the glasses was made of: its staging's bytes, its longest T and its phone mark. */
    class Sent(val at: IntRange, val t: Int, val phoneMark: Int)
    /** By the list and the wire mark its LIST carried: a report names both, also after that list left the front. */
    private val sent = HashMap<Pair<Int, Int>, Sent>()
    fun listed(list: Int, mark: Int, s: Sent) {
        if (mark >= 0) sent[list to mark] = sent[list to mark]?.takeIf { it.phoneMark == s.phoneMark && it.at == s.at && it.t > s.t } ?: s
    }
    fun sentFor(list: Int?, mark: Int?): Sent? = if (list == null || mark == null) null else sent[list to mark]

    private class Draws(val tag: Int, val at: IntRange, val t: Int)
    /** Every bound list fires in slot 0, so one local motion at a time: the next fire closes it (§6.2 step 11). */
    private var draws: Draws? = null
    private var releaseBy: Long? = null

    /** A fire [tag] drew from the staging [from] (null: one this map does not know, the wheel's or a strip's): the slot's
     *  earlier motion ended with it either way. */
    fun fired(tag: Int, from: Sent?) {
        draws = from?.let { Draws(tag, it.at, it.t) }; releaseBy = null
        if (from == null) firedFrom.remove(tag) else firedFrom[tag] = from
    }
    /** The staging each recent fire drew from, for its late 114 body (the last [TAGS_KEPT]). */
    private val firedFrom = object : LinkedHashMap<Int, Sent>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Sent>?): Boolean = size > TAGS_KEPT
    }
    fun firedFrom(tag: Int): Sent? = firedFrom[tag]
    /** RIGHT said the instance [tag] ended ([steps] null), or how many of its steps were drawn and passed over: all, and it
     *  ended. */
    fun body(tag: Int, steps: Long?) { draws?.takeIf { it.tag == tag && (steps == null || steps >= it.t) }?.let { draws = null; releaseBy = null } }
    /** A flush [id] went with no burst open: its ack releases. */
    fun submitted(id: Long) { if (draws != null && releaseBy == null) releaseBy = id }
    /** The flush [id] ended: acknowledged ([ok]) it releases the motion; lost, the next one does. */
    fun flushed(id: Long, ok: Boolean) { if (releaseBy == id) { if (ok) draws = null; releaseBy = null } }
    fun mayDraw(at: IntRange): Boolean = draws?.let { meet(it.at, at) } == true
    /** The motion (its S and its bytes) a write of [ranges] waits for, or null. */
    fun holds(ranges: List<IntRange>): Pair<Int, IntRange>? = draws?.takeIf { d -> ranges.any { meet(it, d.at) } }?.let { it.tag to it.at }

    /** A session start, a sleep: no instance of the last session draws. */
    fun motionsForgotten() { draws = null; releaseBy = null; sent.clear(); firedFrom.clear() }

    companion object {
        /** §8.9: a long list's window — the rows it holds, and how near an inner end the cursor may come before it moves. */
        const val WINDOW_MAX = 64
        const val REBASE_MARGIN = 12
        private const val TAGS_KEPT = 64

        private fun meet(a: IntRange, b: IntRange) = !a.isEmpty() && !b.isEmpty() && a.first <= b.last && b.first <= a.last

        /** Why a list may not go on text rows this session (§8.9) — null where it may: DamageCaps bit
         *  12, ladder stage 6 armed by this session's start with EFFECTS in force ([LinkState.rows]), Global `Cached
         *  text` on ([cachedText]), and a 256 KiB session with BIND, which gives Main its own region. Otherwise the list
         *  keeps C3's pictures, and the caller says this reason in the journal. */
        fun notInForce(st: LinkState, cachedText: Boolean): String? = when {
            st.damageContract < wm.damage.core.wire.DamageMsg.CONTRACT || st.damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_ROWS == 0 ->
                "this build reports no text rows (DamageCaps bit 12)"
            !st.rows -> "ladder stage 6 is not in force this session"
            !cachedText -> "Global Cached text is off"
            st.cacheSize < wm.damage.core.wire.CfwModes.CACHE2_MAX_RIDERS || !st.bind ->
                "this session's cache is ${st.cacheSize / 1024} KiB${if (st.bind) "" else " without BIND"} — text rows need the 256 KiB session with Main's own region"
            else -> null
        }
    }
}

/**
 * Which [size] rows of a list of [total] rows its staging holds (§8.9 "A long list"; [SIZE], or fewer where those do not fit: [smaller]; of a list of 33
 * to 64 rows too, where it does not fit whole). [first] is the unrolled row
 * (any integer: row = it mod [total]) of the tables' entry 0; a row's record lies in the SLOT of its unrolled row mod [size]
 * from [base], so a window that moves keeps the records of the rows both hold. The glasses' cursor c stands for the entry
 * c + [lo]: [lo] rows before and [hi] after it stay inside the table at every cursor of 0 until [count].
 */
class RowWindow(val total: Int, val base: Int, first: Int, val lo: Int, val hi: Int, val size: Int = SIZE,
                /** A document's window ([docAt]): which lines are text — the window never holds another, never wraps, and
                 *  may hold the whole document; null for a list's. */
                val text: ((Int) -> Boolean)? = null,
                /** A document's: the size its staging asked for (64, or the space's smaller size) — the window round a top
                 *  line in another run is of at most this many lines, so a short run between two figures does not shrink
                 *  the windows after it — and its lines a notch, the least [margin] (a notch inside the bound lines
                 *  never meets the staged edge before the window moves). */
                val cap: Int = size, val step: Int = 0) {
    /** Moved by a rebase once its write is booked ([ListStaging.apply]). */
    var first = first
        internal set
    val count: Int get() = size - lo - hi
    /** How near an end of the bound rows the cursor may come before the window moves. */
    val margin: Int get() = maxOf(minOf(ResidentRows.REBASE_MARGIN, count / 4), step)
    init { if (text == null && total <= size) throw wm.damage.core.geom.LintError("a list of $total rows needs no window of $size") }

    /** The slot of the tables' entry [i]. */
    fun slotAt(i: Int): Int = Math.floorMod(first - base + i, size)
    /** The list's row whose record the slot [s] holds. */
    fun rowOf(s: Int): Int = Math.floorMod(first + Math.floorMod(s - (first - base), size), total)
    private fun entryOf(row: Int): Int? = Math.floorMod(row - first, total).takeIf { row in 0 until total && it < size }
    /** The slot that holds the list's row [row], or null outside the window. */
    fun slotOf(row: Int): Int? = entryOf(row)?.let { slotAt(it) }
    /** The glasses' cursor for the list's row [row], or null where the bound rows do not hold it. */
    fun cursorOf(row: Int): Int? = entryOf(row)?.let { it - lo }?.takeIf { it in 0 until count }
    /** The list's row the glasses' cursor [c] stands for. */
    fun rowAt(c: Int): Int = Math.floorMod(first + lo + c, total)
    /** The window the cursor's row [row] asks for — its row in the middle of the bound rows — or null while it stands well
     *  inside this one. */
    fun due(row: Int): RowWindow? {
        val c = cursorOf(row)
        if (c != null && c >= margin && c < count - margin) return null
        // a document's: round the top line inside its run of text lines, of the size the staging asked for, or none (a
        // figure in view, a run that holds another size: a new staging, [docAt]); clamped at the run's ends, so near an end
        // of the document it does not move
        if (text != null) return docAt(total, hi + 1, row, cap, step, text)?.takeIf { it.size == size && it.first != first }?.let { at(it.first) }
        val d = Math.floorMod(row - first, total)                        // the unrolled row of it nearest to the window
        val u = first + if (d - size < total - d) d else d - total
        return RowWindow(total, base, u - lo - count / 2, lo, hi, size)
    }
    /** This window moved to [first]. */
    fun at(first: Int): RowWindow = RowWindow(total, base, first, lo, hi, size, text, cap, step)
    /** The slots whose rows [to] holds and this window does not, in [to]'s order. */
    fun gained(to: RowWindow): List<Int> = (0 until size).filter { to.first + it !in first until first + size }.map { to.slotAt(it) }

    /** [v]'s rows as this window's slots: what its staging paints and paints again. [slots]: those alone, in that order. */
    fun view(v: WindowView.ListView, slots: List<Int>? = null): WindowView.ListView {
        fun row(i: Int) = rowOf(slots?.get(i) ?: i)
        return WindowView.ListView(ListModel().also { it.cursor = if (slots == null) slotOf(v.model.cursor) ?: -1 else -1 }, { slots?.size ?: size },
            { g, i, r, dim -> v.paintRow(g, row(i), r, dim) }, { g, r, i -> v.paintLens(g, r, row(i)) }, { })
    }

    companion object {
        const val SIZE = ResidentRows.WINDOW_MAX
        /** The window of a list of [total] rows at [l] with the row [cursor] in the middle of its bound rows. */
        fun of(total: Int, l: wm.damage.core.geom.Layout, cursor: Int, size: Int = SIZE): RowWindow {
            val first = cursor - l.rowsAbove - (size - l.rowsAbove - l.rowsBelow) / 2
            return RowWindow(total, first, first, l.rowsAbove, l.rowsBelow, size)
        }
        /** The window to try where [rows] rows — a window's, or a whole list's of [SIZE] rows or fewer — do not fit the
         *  space: the largest size below them, or null (32 rows or fewer). */
        fun smaller(rows: Int): Int? = intArrayOf(48, 32).firstOrNull { it < rows }

        /** A document's window to try where [rows] lines do not fit the space (§8.9 "A document on text rows"): 32, then 16,
         *  then [least] (the visible lines + its lines a notch: the fewest a notch can be drawn in), each below [rows] and
         *  none below [least]; null past them. */
        fun docSmaller(rows: Int, least: Int): Int? = intArrayOf(32, 16, least).firstOrNull { it in least until rows }

        /** `FIRMWARE.md` §8.9 "A document on text rows": the window of at most [cap] lines of a document of [total] lines
         *  with the top line [top] in the middle of its cursors — inside the run of [text] lines round the [visible] lines
         *  from [top] (cut at a figure and at the document's ends), its cursor the top line (lo 0, hi [visible] − 1), [step]
         *  lines a notch; null where those lines hold a figure, or the run holds fewer than [visible] + [step] lines (no
         *  notch the glasses could draw inside it). Reads at most [cap] lines each side of the visible ones. */
        fun docAt(total: Int, visible: Int, top: Int, cap: Int, step: Int, text: (Int) -> Boolean): RowWindow? {
            if (visible < 1 || top < 0 || top + visible > total || (top until top + visible).any { !text(it) }) return null
            var a = top
            while (a > 0 && top - a < cap && text(a - 1)) a--
            var b = top + visible
            while (b < total && b - (top + visible) < cap && text(b)) b++
            val size = minOf(cap, b - a)
            if (size < visible + maxOf(step, 1)) return null
            val count = size - visible + 1
            // the top line in the middle of the cursors — or, in a window whose count is under twice a notch, where a notch
            // down (the reading direction) still lands inside it
            val first = (top - minOf(count / 2, maxOf(0, count - 1 - step))).coerceIn(a, b - size)
            return RowWindow(total, first, first, 0, visible - 1, size, text, cap, step)
        }
    }
}
