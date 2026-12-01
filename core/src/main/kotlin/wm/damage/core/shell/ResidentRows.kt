package wm.damage.core.shell

import wm.damage.core.geom.LintError
import wm.damage.core.transport.LinkState
import wm.damage.core.transport.bind
import wm.damage.core.transport.rows

/** Build C4 K3b: a record of a text-row list resident in Main's region ([ResidentRows]) — [content] the books it belongs
 *  to, [firstLine] its index there, [name] what the journal calls it, [whose] the list's. A tenant of the region, never a
 *  document's strip (Page staging's filters leave it alone). */
class RowsStageKey(content: Any, index: Int, name: String, private val whose: String) : RegionStageKey(content, index, name) {
    override fun toString() = "$whose text rows' $name"
}

/**
 * Build C4 K3b (`FIRMWARE.md` §8.9, §8.11; `TX-spec.md` §0.7, §2.4; decisions D46): which text-row lists' records the
 * glasses hold, where, and whether each may be offered. Context for the reader: Adam's own glasses on his own firmware
 * fork (display-rendering work on a personal device). Nothing here sends or binds; the shell builds the records, writes
 * them through its stage lane (so the count, field 17, proves them as every staged write) and sends the SETs and LIST an
 * offer names.
 *
 * **The layout** (§8.9: "[program, tables, faces][rows] so the one read range stays tight"; D46 item 10: they take the
 * start of Main's region): the session's [area] begins with the head — the program, tables and face block, appended as
 * parts within [headCap] — and the lists' spans lie above it, placed first-fit and evicted least recently used first
 * (never the list in front, never the one bound on the glasses). A list holds a [Window] of at most [WINDOW_MAX] rows
 * (§8.9: "a long list keeps a window of ≤ 64 rows rebased by LIST"); a rebase places a new span, and the old one is kept
 * as retiring until the caller has sent the LIST or SET that names the new one ([retire]; P9: old space is reused only
 * after it in stream order).
 *
 * **The binding on open** ([open]; TX-spec §2.4: "An open sends SETs and a LIST … and loads nothing"): a resident list
 * whose records and the head parts it may name are all proven is offered; one whose write the count has not proven
 * waits (§8.11 b: "a lost write: field 17 does not count it, the list is not offered; the pacing tick asks again"); one
 * not resident loads (its records in one message, then the offer).
 *
 * **The hold** ([held]; §8.9: "a cache write that meets an open ROWS instance's read range — the whole interval … not
 * only the rows it names — waits for it"): the bound list's read range runs from the area's start (the head) to the
 * farthest byte of its spans, current and retiring.
 *
 * The envelope (`FORK.md` §3.8; `C4-K3b-built.md` §1): (a) [clear] — the registry's clear, i.e. every release point the
 * shell sees (a session start, a lapse, Silent's release, an atlas reset, Cached text off) — drops the head, every span
 * and the binding; the recency of the lists in use survives it (it orders the re-stage: [restageOrder]) but not a
 * process restart. (b) a lost write leaves its record unproven: not offered, written again by the stage lane's rules.
 * (c) keyed on the list's name, the registry's records (no span outlives its session) and the session's [area]. (d) the
 * shell loop only. (e) an offer reads the span and the head once. (f) Main's pictures, a window list's space, the
 * wheel's block, page staging, the atlas.
 */
class ResidentRows {
    /** A list's rows on the glasses: [n] (1..[WINDOW_MAX]) rows from row [first] of [total]; on a RING list the window
     *  may wrap (row (first + i) mod total). */
    data class Window(val first: Int, val n: Int, val total: Int, val ring: Boolean) {
        init {
            if (n !in 1..WINDOW_MAX) throw LintError("a text-row window holds 1..$WINDOW_MAX rows, not $n (FIRMWARE.md §8.9)")
            if (n > total || first !in 0 until total || (!ring && first + n > total))
                throw LintError("a window of $n rows from $first does not lie in a${if (ring) " ring" else ""} list of $total")
        }
        val whole: Boolean get() = n == total
        /** Where [row] lies in the window (0..n − 1), or −1. */
        fun indexOf(row: Int): Int {
            if (row !in 0 until total) return -1
            val i = if (ring) Math.floorMod(row - first, total) else row - first
            return if (i in 0 until n) i else -1
        }
    }

    /** One list's span: [size] bytes at [off] holding its table and the [window]'s row records; [needsHead] the head
     *  parts that existed when it was placed (the glyphs it may name lie in them); [records] what the caller wrote for it. */
    class Span internal constructor(val list: String, val off: Int, val size: Int, val window: Window, val needsHead: Int) {
        val end: Int get() = off + size
        /** The registry records written for this span (empty until the caller writes them). */
        var records: List<StagedRecord> = emptyList()
        /** Every record of it proven by the count (field 17). */
        val proven: Boolean get() = records.isNotEmpty() && records.all { it.state == StagedRecord.State.PROVEN }
        override fun toString() = "${list}'s rows ${window.first}..+${window.n} at $off..${end - 1}"
    }

    /** What an open of a list does ([open]). */
    sealed class Open {
        /** Resident and proven: the caller sends its SETs and the LIST naming [span]. */
        class Offer(val span: Span) : Open()
        /** Resident, a write not yet proven: nothing is offered; the pacing tick's reading asks again. */
        class Wait(val why: String) : Open()
        /** Not resident: the caller places it ([place]) and writes its records in one message. */
        object Load : Open()
    }

    /** What [place] did: the new [span] and the lists it evicted (their records leave the registry: the caller's). */
    class Placed(val span: Span, val evicted: List<Span>)

    /** The bytes this session lays out (inside Main's region); null: none — nothing is placed. */
    var area: IntRange? = null
        private set
    /** The head's room at the area's start: [program, tables, faces]. */
    var headCap: Int = 0
        private set
    private val head = ArrayList<StagedRecord>()
    private var headUsed = 0
    private val spans = LinkedHashMap<String, Span>()
    private val retiring = ArrayList<Span>()
    private val used = LinkedHashMap<String, Long>()
    /** The list whose LIST the glasses hold (set by the caller when it sends it); its motion's read range holds writes. */
    var bound: String? = null

    /** The spans resident now, one a list (retiring ones not counted). */
    val resident: Collection<Span> get() = spans.values
    fun spanOf(list: String): Span? = spans[list]
    /** The head's parts in order. */
    val headParts: List<StagedRecord> get() = head
    /** Where the next head part goes. */
    val headNext: Int get() = (area ?: throw LintError("no text-row area this session")).first + headUsed

    /** The session's [area] with [cap] bytes of head at its start. The same area again keeps everything; another clears
     *  first (§8.11 c: keyed on the session's size). */
    fun begin(area: IntRange, cap: Int) {
        if (area == this.area && cap == headCap) return
        if (cap < 0 || cap % 4 != 0 || cap > area.last + 1 - area.first || area.first % 4 != 0)
            throw LintError("a text-row area $area with a head of $cap B does not lay out (4-byte aligned, the head inside)")
        clear()
        this.area = area
        headCap = cap
    }

    /** A head part the caller made at [headNext] (a face block, a table, a program, or a later append); refused past
     *  [headCap] — the caller then lays the area out again from a [clear]. */
    fun appendHead(rec: StagedRecord) {
        val a = area ?: throw LintError("no text-row area this session")
        if (rec.off != a.first + headUsed) throw LintError("a head part at ${rec.off}, not at the head's next byte ${a.first + headUsed}")
        if (headUsed + rec.size4 > headCap) throw LintError("the head's ${headUsed + rec.size4} B pass its $headCap B")
        head += rec
        headUsed += rec.size4
    }

    /**
     * A span of [size] bytes for [list]'s [window], first-fit above the head; where none is free the least recently used
     * lists go first — never [front], never [bound], never [list] itself. A list already resident keeps its old span as
     * retiring until [retire]. Null where it cannot fit even so (the area is too small for it, or what is left may not
     * go): nothing changes. [now] stamps the list's use.
     */
    fun place(list: String, size: Int, window: Window, front: String?, now: Long): Placed? {
        val a = area ?: throw LintError("no text-row area this session")
        val need = (size + 3) / 4 * 4
        val lo = a.first + headCap
        if (need <= 0 || need > a.last + 1 - lo) return null
        val evicted = ArrayList<Span>()
        fun gap(): Int? {
            var at = lo
            for (s in (spans.values + retiring).sortedBy { it.off }) {
                if (s.off - at >= need) return at
                at = maxOf(at, s.end)
            }
            return if (a.last + 1 - at >= need) at else null
        }
        var off = gap()
        while (off == null) {
            val victim = spans.values.filter { it.list != front && it.list != bound && it.list != list }
                .minByOrNull { used[it.list] ?: Long.MIN_VALUE } ?: break
            spans.remove(victim.list)
            evicted += victim
            off = gap()
        }
        if (off == null) {
            // nothing more may go: put back what was evicted (the caller has not seen it), and refuse
            for (v in evicted) spans[v.list] = v
            return null
        }
        spans.remove(list)?.let { retiring += it }
        val span = Span(list, off, need, window, head.size)
        spans[list] = span
        used[list] = now
        return Placed(span, evicted)
    }

    /** The LIST or SET naming [list]'s current span has gone (stream order, P9): its retiring spans' bytes are free. */
    fun retire(list: String): List<Span> {
        val gone = retiring.filter { it.list == list }
        retiring.removeAll(gone)
        return gone
    }

    /** [list] leaves: its span and its retiring ones (their records leave the registry: the caller's). */
    fun drop(list: String): List<Span> {
        val gone = listOfNotNull(spans.remove(list)) + retire(list)
        if (bound == list) bound = null
        return gone
    }

    /** The binding on open, read once: offered only where its records and the head parts it may name are proven. */
    fun open(list: String, now: Long): Open {
        used[list] = now
        val s = spans[list] ?: return Open.Load
        if (!s.proven) return Open.Wait("its records are not counted yet (${s.records.count { it.state == StagedRecord.State.PROVEN }} of ${s.records.size} proven)")
        val owed = head.take(s.needsHead).count { it.state != StagedRecord.State.PROVEN }
        if (owed > 0) return Open.Wait("$owed part(s) of the head it may name are not counted yet")
        return Open.Offer(s)
    }

    /** The read range of [list]'s instance: from the area's start (the head) to the farthest byte of its spans, current
     *  and retiring — the whole interval, every resident row between (§8.9). Null where it has none. */
    fun readRange(list: String): IntRange? {
        val a = area ?: return null
        val mine = listOfNotNull(spans[list]) + retiring.filter { it.list == list }
        if (mine.isEmpty()) return null
        return a.first until mine.maxOf { it.end }
    }

    /** The hold: a write of [ranges] waits while the [bound] list's motion [mayDraw] and the write meets its read range. */
    fun held(ranges: List<IntRange>, mayDraw: Boolean): IntRange? {
        if (!mayDraw) return null
        val r = bound?.let { readRange(it) } ?: return null
        return r.takeIf { ranges.any { w -> !w.isEmpty() && w.first <= r.last && r.first <= w.last } }
    }

    /** A release point (§5.6: the cache is freed): the head, every span and the binding go; the area with them (the next
     *  session gives its own). The recency of the lists in use stays: it orders the re-stage. */
    fun clear() {
        spans.clear(); retiring.clear(); head.clear(); headUsed = 0; bound = null; area = null; headCap = 0
    }

    /** The order to stage again after a release point (§8.9: "the list in front first"): [front], then the lists used
     *  this process, most recent first, that are not resident. */
    fun restageOrder(front: String?): List<String> =
        (listOfNotNull(front) + used.entries.sortedByDescending { it.value }.map { it.key }).distinct().filter { it !in spans }

    companion object {
        /** §8.9 / TX-spec §2.4: a long list keeps a window of at most 64 rows (I). */
        const val WINDOW_MAX = 64
        /** A rebase is due when the cursor comes within this many rows of an edge of its window that is not the list's
         *  own end (modeled: a quarter of the window, so a run of ring notches reaches a rebased window first). */
        const val REBASE_MARGIN = 16

        /** The window for a list of [total] rows with the cursor at [cursor]: the whole list up to [WINDOW_MAX] rows; past
         *  it, [WINDOW_MAX] rows centred on the cursor — held inside the list on a plain list, wrapping on a RING. */
        fun window(total: Int, cursor: Int, ring: Boolean): Window {
            if (total <= 0) throw LintError("a text-row list of $total rows")
            val n = minOf(total, WINDOW_MAX)
            if (n == total) return Window(0, n, total, ring)
            val c = Math.floorMod(cursor, total)
            val first = if (ring) Math.floorMod(c - n / 2, total) else (c - n / 2).coerceIn(0, total - n)
            return Window(first, n, total, ring)
        }

        /** Whether the cursor at [cursor] calls for a rebase of [w]: outside it, or within [REBASE_MARGIN] rows of an edge
         *  that is not the list's own end. */
        fun rebaseDue(w: Window, cursor: Int): Boolean {
            if (w.whole) return false
            val i = w.indexOf(Math.floorMod(cursor, w.total))
            if (i < 0) return true
            val nearTop = i < REBASE_MARGIN && (w.ring || w.first > 0)
            val nearBottom = w.n - 1 - i < REBASE_MARGIN && (w.ring || w.first + w.n < w.total)
            return nearTop || nearBottom
        }

        /** Why a list may not go on text rows this session (§8.9; D46 items 2 and 9) — null where it may: DamageCaps bit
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
