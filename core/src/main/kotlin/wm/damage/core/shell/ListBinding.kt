package wm.damage.core.shell

import wm.damage.core.local.BoundList

/**
 * Main's bound list (`FIRMWARE.md` §6.7
 * P9): the state of Main's list as the glasses hold it — the staging, its records in the shell's stage registry, which
 * rows are stale and what their re-stage owes. Context for the reader: Adam's own glasses on his own firmware fork
 * (display-rendering work on a personal device). Nothing here sends or waits: the shell's pump writes ([Shell]'s
 * `pumpListBind`), the cache count proves (field 17), and the shell tells this object what happened. Loop-confined.
 *
 * **The six questions (`FORK.md` §3.8) for its state.**
 * - The staged records ([staging], [records]). (a) Written at a full staging — Main in front, BIND in force, the count
 *   readable; or behind the shell's clock screen, which wakes to Main (the base records only, no repaint or
 *   re-stage there, the list bound by the wake's first flush) — and a row's re-stage in place; gone with every registry clear (a session start, a lapse, a sleep, the
 *   atlas reset or its live set changed, cached text off, the Page staging row off), at 160 KiB when a document's strips
 *   take the shared reserve (`Staging.retain`), and at a full re-stage ([drop]: the layout, the planes, the rows or the
 *   region changed, a row outgrew its slot). (b) Each write's wait is the stage lane's — its FlushDone and the count's
 *   reading — and a failed one leaves the registry: a base record's loss drops the staging (it is staged again), and so
 *   does a re-stage's, booked or not (an unbooked one may have left bytes the copy lacks). (c) Keyed on the staging object (`ListStageKey`) and the offsets it laid out;
 *   the list's [BoundList.mark] is the staging's identity. (d) The shell's loop only. (e) One read of the link state per
 *   pump. (f) Its siblings: Page staging (the same registry and lane).
 * - A row's stale mark ([stale]: [dirty], [owed]). Set by a key change at a compose ([keysChanged]; a window's list: its
 *   compose compare, [differs]), the round-robin repaint ([verifyDue]) and a re-stage write that failed; cleared when its re-stage is submitted or a
 *   repaint shows nothing changed. It decides only what is re-staged: a row older than Main's truth is NOT a reason to
 *   discard (the phone's END is taken from its own copy of the staged records, so belief equals what
 *   the lens drew; the ordinary repaint brings the changed cell). Never persisted: a staging is a session's.
 * - A band switch ([previous] on the list, the retired slot): set when its flush is submitted, released when that flush
 *   is acknowledged (no later report names the old slot; a later write into it follows the switch in stream order);
 *   a switch whose write is not counted drops the staging (what the item table holds is then not known).
 * - The withdrawal for a strip write ([withdrawnFor]): the list is not offered from the pump that withdraws it until the
 *   write is submitted, which goes in a LATER pump — the rules' CLEAR rides the flush between (their list in front is
 *   read at the top of every pump's flush section, and the idle step that writes never runs in a pump that flushes).
 * - The rows a return holds ([held], a window's list on text rows): what its first compose found drawing otherwise than their records; the
 *   list is not offered until each was written, or painted again and found alike. Each is owed from there, so a later pump writes it;
 *   a write that is lost or counted short ends the staging, which is then staged whole. Made anew at every return, and by a return alone: a
 *   row that changes again after its write is owed, not held — so a return writes each held row once at most, and the hold ends.
 * - The re-staging's pace ([RESTAGE_PACE_MS] from a row's own last write, none for a held row, the stalest due row first; [VERIFY_PACE_MS]). No wait of its own: the
 *   idle pump decides on each pass and asks the loop back when the next row is due; writes only while the list's window is in front (never
 *   behind the clock), no burst is open (P9) and nothing else is in flight (the stage lane's own rule).
 */
internal class ListBinding(
    /** The list's number on the glasses and its entries' numbers (down, up, tap) — values its holder gives
     *  (Main: [ListStaging.LIST], [ListStaging.ENTRIES]). */
    private val listNo: Int = ListStaging.LIST, private val entryIds: IntArray = ListStaging.ENTRIES, private val books: Books = Books()) {
    /** What the stagings of one glasses list share — every resident window list's, beside each its own rows: the
     *  phone marks from one counter, one in use skipped (a LIST is sent where the mark differs), and the process's counts.
     *  Main's are its own. */
    class Books {
        private var markNext = 1
        private val marks = HashSet<Int>()
        internal fun mark(): Int {
            while (markNext in marks) markNext = (markNext % 0xFF) + 1
            return markNext.also { marks += it; markNext = (markNext % 0xFF) + 1 }       // a u8, never 0 twice in a row
        }
        internal fun gone(mark: Int) { marks -= mark }
        internal var stagedBytes = 0L; internal var stagings = 0
        internal var restagedBytes = 0L; internal var restageCount = 0
        internal var reprogramBytes = 0L; internal var reprogramCount = 0
        internal var composeMarks = 0
        internal var rebases = 0
    }
    var staging: ListStaging? = null
        private set
    /** The base records (the registry's own objects), in [ListStaging.blobs]' order. */
    var records: List<StagedRecord> = emptyList()
        private set
    /** The list the staging makes, offered by `MainSurface` once every base record is counted. */
    var list: BoundList? = null
        private set
    private var mark = 0

    /** The row whose strip segments wait for their write with the list withdrawn, and the pump that withdrew it. */
    var withdrawnFor: Int? = null
        private set
    var withdrawnAtPump = 0L
        private set

    /** A row's re-stage in flight or acked and not yet counted: the registry's record and what it wrote. */
    class Patch(val row: Int, val record: StagedRecord, val restage: ListStaging.Restage.Changed) {
        /** Its band switch has been acknowledged and the old slot released. */
        var released = false
    }
    val patches = ArrayList<Patch>()

    /**
     * A re-make of the pans alone (a change of the scroll rows, or Auto's steps following the period in force) — the
     * six questions (`FORK.md` §3.8): (a) begun in the idle pump with no burst open and no motion of the list that may
     * still draw, no row's re-stage unreleased and the base records counted; gone at the staging's drop, and when
     * it is counted for a motion the rows no longer ask (never switched; the next is made for the rows as they are); switched
     * only with the list uncovered, so a change made under a cover is SET by the return's batch. (b) [record] is
     * written into the free pan slot (nothing names it there); the entries are SET only once it is counted (field 17) —
     * a write that fails or is called short leaves the registry and the re-make is owed again from the start. (c) Keyed
     * on the staging and the slot. (d) The shell's loop only. (e) One read of the record's state per poll. (f) No
     * sibling. The old pans stay a staging a report may name ([BoundList.
     * previous], [ListStaging.programAt]) until the SETs naming the new ones landed with no burst open; their slot is
     * then the next re-make's (P9).
     */
    class Reprogram(val record: StagedRecord, val programs: ListStaging.Programs) {
        var switched = false
        var setsFlush: Long? = null
        var setsLanded = false
    }
    var reprogram: Reprogram? = null
        private set
    /** Bytes of the pans' re-makes this session and how many (the trial reads them beside [restagedBytes]). */
    val reprogramBytes: Long get() = books.reprogramBytes
    val reprogramCount: Int get() = books.reprogramCount

    /** The re-make's record was submitted. */
    fun reprogramBegun(r: Reprogram) { reprogram = r; books.reprogramBytes += r.record.encoded.size; books.reprogramCount++ }

    /** The re-make's record left the registry before its switch (a failed write, a short count): it is owed again. */
    fun reprogramLost() { if (reprogram?.switched == false) reprogram = null }

    /** The re-made pans were counted: they are the pans in force, and the list made now names them — the same mark, the
     *  items as they are, its [BoundList.previous] the list before, until [reprogramReleaseIfDue]. */
    fun reprogramSwitch(): BoundList? {
        val r = reprogram ?: return null
        val ms = staging ?: return null
        if (r.switched) return list
        ms.switchTo(r.programs)
        r.switched = true
        list = ms.boundList(mark, previous = list, list = listNo, entryIds = entryIds)
        return list
    }

    /** The switch's old pans are released once the SETs naming the new ones landed on both lenses and no burst is open (a
     *  report adopted before may still be COMMITted from them): the record leaves the books (returned, for the registry). */
    fun reprogramReleaseIfDue(burstOpen: Boolean): StagedRecord? {
        val r = reprogram ?: return null
        if (!r.switched || !r.setsLanded || burstOpen) return null
        staging?.releasePrograms()
        list?.previous = null
        reprogram = null
        return r.record
    }

    private var keys: Array<Any?> = emptyArray()
    /** The row's key changed or its round-robin repaint is due: its pictures are painted again before anything else. */
    private var dirty = BooleanArray(0)
    /** Its pictures differ from what the glasses were sent: a re-stage is owed. */
    private var owed = BooleanArray(0)
    /** A re-stage write of it failed: what the glasses hold there is not known, so it is written again whatever it shows. */
    /** When each row's re-stage became owed (its staleness, decisions AF.8: the stalest goes first). */
    private var owedSinceMs = LongArray(0)
    /** The rows the last return's compose found drawing otherwise ([hold]). */
    private val held = HashSet<Int>()
    /** When each row was last written, by its slot ([RESTAGE_PACE_MS] counts from it), and the last write of any row. */
    private var rowWriteMs = LongArray(0)
    private var lastWriteMs = NEVER
    private var verifyNext = 0
    private var verifyAtMs = 0L
    /** Paints of the full staging that met characters the atlas did not hold yet (the atlas goes first), this attempt. */
    var paints = 0

    /** Bytes of the full stagings this session and of the row re-stages, and how many of each (the trial reads them). */
    val stagedBytes: Long get() = books.stagedBytes
    val stagings: Int get() = books.stagings
    val restagedBytes: Long get() = books.restagedBytes
    val restageCount: Int get() = books.restageCount

    /** Row slack: the segment room each row's window has earned by changing — the largest picture it drew in the
     *  last staging and a margin ([ListStaging.roomFor]) — carried into the next staging by window, from
     *  that staging alone, so it comes down — a row that keeps changing keeps room for what it drew
     *  lately, one that stopped changing (a long title gone back) loses it, and every step walks less. */
    val roomById = HashMap<String, Int>()
    /** The band form a row's window drew when its band form last changed — the largest in that
     *  staging ([ListStaging.bandSeen]) — carried into the next staging by window, where that row's band slot is the
     *  largest one; from that staging alone, as [roomById] (a row whose band form stopped changing gets its own size). */
    val bandRoomById = HashMap<String, Int>()
    private var ids: List<String?> = emptyList()

    /** The current staging's rows into [roomById] and [bandRoomById] (at a drop and before the next staging): a changed
     *  row's room from the largest picture it drew in this staging, an unchanged row's taken away. Idempotent for one
     *  staging. */
    private fun harvestRoom() {
        val ms = staging ?: return
        for (r in 0 until minOf(ms.rows, ids.size)) {
            val id = ids[r] ?: continue
            if (r < ms.changed.size && ms.changed[r]) roomById[id] = ListStaging.roomFor(ms.seenMax[r]) else roomById.remove(id)
            if (ms.bandSeen[r] > 0) bandRoomById[id] = ms.bandSeen[r] else bandRoomById.remove(id)
        }
    }

    /** The room each row of a staging about to be made gets, by the windows its rows show. */
    fun roomFor(idsNow: List<String?>): IntArray { harvestRoom(); return IntArray(idsNow.size) { idsNow[it]?.let { id -> roomById[id] } ?: 0 } }

    /** The band room each row of a staging about to be made gets (0: a slot of its own size). */
    fun bandRoomFor(idsNow: List<String?>): IntArray { harvestRoom(); return IntArray(idsNow.size) { idsNow[it]?.let { id -> bandRoomById[id] } ?: 0 } }

    /** A new staging and its base records (placed, WANTED): the list made now carries a fresh mark. */
    fun begin(ms: ListStaging, recs: List<StagedRecord>, keysNow: List<Any?>, nowMs: Long, idsNow: List<String?> = emptyList()) {
        harvestRoom()
        ids = idsNow
        staging = ms
        records = recs
        books.gone(mark)
        mark = books.mark()
        list = ms.boundList(mark, list = listNo, entryIds = entryIds)
        withdrawnFor = null
        patches.clear(); held.clear()
        reprogram = null
        keys = keysNow.toTypedArray()
        dirty = BooleanArray(ms.rows); owed = BooleanArray(ms.rows)
        owedSinceMs = LongArray(ms.rows); rowWriteMs = LongArray(ms.rows) { NEVER }
        verifyNext = 0
        verifyAtMs = nowMs + VERIFY_PACE_MS
        paints = 0
        books.stagedBytes += ms.bytes
        books.stagings++
    }

    /** The staging goes (its records are the caller's to take out of the registry): [records] and [patches] as they
     *  were, for that. */
    fun drop(): List<StagedRecord> {
        harvestRoom()
        val out = records + patches.map { it.record } + listOfNotNull(reprogram?.record)
        books.gone(mark)
        staging = null; records = emptyList(); list = null; patches.clear(); held.clear(); withdrawnFor = null; reprogram = null
        keys = emptyArray()
        dirty = BooleanArray(0); owed = BooleanArray(0); owedSinceMs = LongArray(0); rowWriteMs = LongArray(0)
        paints = 0
        return out
    }

    /** Every base record counted (field 17): the list may be offered. */
    val counted: Boolean get() = records.isNotEmpty() && records.all { it.state == StagedRecord.State.PROVEN }

    /** What an offer needs of the books: every base record counted, no row withdrawn for its write, none held. */
    val ready: Boolean get() = counted && withdrawnFor == null && held.isEmpty()
    val heldRows: Int get() = held.size

    /** The list is back in front and its compose found [rows] drawing otherwise than their records: each is owed, and held until it has
     *  gone — written ([submitted]), or painted again and found alike ([same]). What an earlier return held is forgotten. */
    fun hold(rows: Collection<Int>, nowMs: Long) { held.clear(); for (k in rows) { changed(k, nowMs); held += k } }

    fun stale(row: Int): Boolean = row in dirty.indices && (dirty[row] || owed[row])

    /** The list is withdrawn so that row [row]'s strip segments can be written (no table names the strip then). */
    fun withdraw(row: Int, pump: Long) { withdrawnFor = row; withdrawnAtPump = pump }

    /** At a compose of Main: the rows whose key ([MainSurface.rowKey]) changed are marked for a repaint. */
    fun keysChanged(keysNow: List<Any?>) {
        if (staging == null || keysNow.size != keys.size) return
        for (i in keys.indices) if (keysNow[i] != keys[i]) { keys[i] = keysNow[i]; dirty[i] = true }
    }

    /** The round-robin repaint ([VERIFY_PACE_MS]): one row marked for a repaint when due. */
    fun verifyDue(nowMs: Long): Boolean {
        val ms = staging ?: return false
        if (nowMs < verifyAtMs) return false
        dirty[verifyNext] = true
        verifyNext = (verifyNext + 1) % ms.rows
        verifyAtMs = nowMs + VERIFY_PACE_MS
        return true
    }

    /** A compose found row [row] drawing otherwise than its staged copy — painted again
     *  in idle and compared there, as a key change marks it; a row whose re-stage is owed already is not (its write paints
     *  it as it is then). */
    fun differs(row: Int) { if (row in dirty.indices && !owed[row] && !dirty[row]) { dirty[row] = true; books.composeMarks++ } }
    /** Rows [differs] marked this process (tests read it: a compose of rows unchanged marks none — a row's paint in idle
     *  costs the phone's CPU). */
    val composeMarks: Int get() = books.composeMarks

    /** The next row to paint again; none while rows are held (their writes go first: the list waits for them). */
    fun nextDirty(): Int? = if (held.isEmpty()) dirty.indices.firstOrNull { dirty[it] } else null

    /** Decisions AU.2: every row painted again and compared (a live font set changed under the staging's pictures). */
    fun recheckAll() { if (staging != null) for (i in dirty.indices) dirty[i] = true }

    /** A repaint of [row] found its pictures what the glasses hold. */
    fun same(row: Int) { dirty[row] = false; owed[row] = false; held -= row }
    /** A repaint of [row] found them changed: a re-stage is owed (since [nowMs], if it was not already). */
    fun changed(row: Int, nowMs: Long = System.currentTimeMillis()) { dirty[row] = false; if (!owed[row]) owedSinceMs[row] = nowMs; owed[row] = true }

    /** The write row [row]'s pace counts from: its own last one. Below ladder stage 5 Main's is the only bound list and its messages stay as
     *  they were: there it is the last write of any row. */
    private fun paceFrom(row: Int): Long = if (staging?.stage5 == true) rowWriteMs[row] else lastWriteMs
    /** The owed rows a write may take when their pace ends. None while a write is not yet acknowledged; none but a held row while a re-make of
     *  the pans is under way (each ends with a flush, which pumps again) — the re-make's old pans go once its SETs landed, those wait for
     *  the offer and the offer for the held row, whose write on text rows touches no pan and moves no band; not a row whose last write is
     *  not yet counted (its registry key is that write's). */
    private fun writable(): List<Int> = if (patches.any { p -> !p.released }) emptyList()
        else owed.indices.filter { owed[it] && (reprogram == null || it in held) && patches.none { p -> p.row == it } }

    /** The owed row to write at [nowMs], or null: a row is written again no sooner than [RESTAGE_PACE_MS] after its own last write
     *  (`FIRMWARE.md` §6.7 P9), a held one at once (its list is off offer already, which the pace is there to spare), the row owed longest
     *  first; [dueInMs] says when the next one is. */
    fun nextOwed(nowMs: Long): Int? = writable().filter { it in held || nowMs >= paceFrom(it) + RESTAGE_PACE_MS }.minByOrNull { owedSinceMs[it] }

    /** How long until [nextOwed] has a row: the earliest of the rows owed; null with none. */
    fun dueInMs(nowMs: Long): Long? = writable().minOfOrNull { if (it in held) 0L else (paceFrom(it) + RESTAGE_PACE_MS - nowMs).coerceAtLeast(0L) }
    fun verifyInMs(nowMs: Long): Long? = if (staging == null) null else (verifyAtMs - nowMs).coerceAtLeast(0L)

    /** The staging's period in force changed — the same list (mark, items, programs) with its entries at
     *  the new period, so the rules SET them again; a switch's [BoundList.previous] stays. */
    fun relisted(): BoundList? {
        val ms = staging ?: return null
        val l = list ?: return null
        list = ms.boundList(mark, previous = l.previous, list = listNo, entryIds = entryIds)
        return list
    }

    /** [r]'s writes were submitted as [rec]: the pictures and the item table become [r]'s, the row is current; a band
     *  move makes a new list (same mark) whose [BoundList.previous] is the one before, until [switchAcked]; a withdrawal
     *  ends (the list is offered again: its SETs ride a later flush, after these writes in stream order). */
    fun submitted(r: ListStaging.Restage.Changed, rec: StagedRecord, nowMs: Long) {
        val ms = staging!!
        ms.apply(r)
        if (r.band != null) list = ms.boundList(mark, previous = list, list = listNo, entryIds = entryIds)
        if (withdrawnFor == r.row) withdrawnFor = null
        patches += Patch(r.row, rec, r)
        same(r.row)
        rowWriteMs[r.row] = nowMs; lastWriteMs = nowMs
        books.restagedBytes += r.bytes
        books.restageCount++
    }

    /** Decisions AF.4: a band switch's old version (the retired slot) is released only when no report can still name it —
     *  its write [acked] and no burst open (a report adopted before the ack may still be COMMITted from it). */
    fun releaseIfDue(p: Patch, acked: Boolean, burstOpen: Boolean) {
        if (acked && !burstOpen) switchAcked(p)
    }

    /** A flush [id] carrying the rules' messages was submitted; [entriesHeld]: the rules now hold the offered list's scroll
     *  entries (their SETs were in it, or before it). A programs switch waiting for its SETs takes this flush as theirs. */
    fun tailSent(id: Long, entriesHeld: Boolean) {
        // a programs switch's SETs
        reprogram?.let { r -> if (entriesHeld && r.switched && !r.setsLanded && r.setsFlush == null) r.setsFlush = id }
    }

    /** The flush [id] completed: a programs switch's SETs landed ([ok]), or not — a later flush carries them again (the
     *  table sent again after a refusal, a new session's start). */
    fun tailDone(id: Long, ok: Boolean) {
        reprogram?.let { r -> if (r.setsFlush == id) { if (ok) r.setsLanded = true; r.setsFlush = null } }
    }

    /** A new session: the flushes in flight are not this session's; the start's own batch SETs the entries again. */
    fun tailsForgotten() { reprogram?.setsFlush = null }

    /** A re-stage's flush was acknowledged: its band switch (if any) is released — the old slot is free again and the
     *  list forgets its [BoundList.previous]. */
    fun switchAcked(p: Patch) {
        if (p.released) return
        p.released = true
        p.restage.band?.let { m -> staging?.release(m.oldOff4) }
        if (p.restage.band != null) list?.previous = null
    }

    /** A re-stage's record was counted: it leaves the books (its bytes are the staging's now). A rebase's — the moved
     *  window is offered from here, under a new mark (the rules send its LIST). */
    fun patchCounted(p: Patch) {
        patches.remove(p)
        val ms = staging ?: return
        if (p.restage.window == null) return
        books.gone(mark)
        mark = books.mark()
        list = ms.boundList(mark, list = listNo, entryIds = entryIds)
        withdrawnFor = null
    }

    /** A rebase's writes were booked: the staging holds the moved window, and the list stays withdrawn until they are
     *  counted ([patchCounted]). */
    fun rebased(r: ListStaging.Restage.Changed, rec: StagedRecord, nowMs: Long) {
        staging!!.apply(r)
        patches += Patch(REBASE, rec, r)
        // a slot it wrote holds another row now, written now; the slots it kept keep their rows and their times
        for ((k, _) in r.rowRecs) if (k < owed.size) { same(k); rowWriteMs[k] = nowMs }
        lastWriteMs = nowMs
        books.restagedBytes += r.bytes
        books.rebases++
    }
    val rebases: Int get() = books.rebases

    /** A row's re-stage was not written ([withdrawnFor] cleared: the row stays owed). */
    fun notWritten(row: Int) { if (withdrawnFor == row) withdrawnFor = null }

    /** The repaint of a withdrawn row found nothing to write: the list is offered again. */
    fun sameWhileWithdrawn(row: Int) { same(row); if (withdrawnFor == row) withdrawnFor = null }

    companion object {
        /** A row that is not held is written again no sooner than this after its own last write (`FIRMWARE.md` §6.7 P9): a row that changes by
         *  itself would else keep its list withdrawn. The trial reads the bytes. */
        const val RESTAGE_PACE_MS = 5_000L
        /** No write yet: long past, and far enough from the type's end to add a pace to. */
        private const val NEVER = Long.MIN_VALUE / 2
        /** One row's pictures painted again this often while Main is in front and staged — what a row's key does not
         *  carry (a theme icon that resolved, a face) is found within one round of the rows. */
        const val VERIFY_PACE_MS = 5_000L
        /** Paints of a full staging that may meet characters the atlas does not hold before it is staged as painted. */
        const val PAINTS_MAX = 3
        /** A re-stage's record's key index starts here (the base records take 0..n). */
        const val PATCH_KEY = 1_000
        /** Withdrawn for a long list's rebase (no row), and its record's key index. */
        const val REBASE = -2
        const val REBASE_KEY = 100_000
        /** A re-make's record's key index, plus its slot (below [PATCH_KEY]: no row re-stage's rules apply to it). */
        const val PROGS_KEY = 900
    }
}
