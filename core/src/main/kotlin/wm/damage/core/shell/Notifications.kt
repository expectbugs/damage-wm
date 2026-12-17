package wm.damage.core.shell

import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.text.TextRasterizer

/**
 * Notifications — bespoke, deliberately not the switcher (DESIGN.md §4.5).
 * The box is a HOLE, not a card: it clears its region to transparency and
 * floats marks in the gap, bracketed by two horizontal rules (RLE-cheap).
 * It unfurls downward from a rule (the reveal costs the same bytes as one
 * static paint), arrives at the content plane, and STEPS FORWARD when it takes
 * focus after the grace period — which it shows: its top rule fills and its ink
 * fades in as the timer runs ([graceStep]). One box at a time; queue coalesces by
 * source+thread; emergencies get the 608-wide doubled-rule band at plane +1.
 */
class Notifications(text: TextRasterizer) {

    /** The NOTICE type of the popover family (`Popover.kt`): the box's geometry, paint and under-capture. */
    val surface = NoticeSurface(text)

    data class Notice(
        val source: String,           // "SMS · MOM"
        val thread: String,           // coalescing key
        val body: String,
        val timeHHMM: String,
        val emergency: Boolean = false,
        val appId: String? = null,    // tap opens this app when set
        /** Deep link: tap = commit + activate + open(target)
         *  in [appId]'s window. Null = the window opens at wherever it was. */
        val target: String? = null,
        var read: Boolean = false,
        /** A FAULT's notice (`Shell.raiseFault`): shown whatever Global
         *  `Notify · Damage` says — that row gates the WM's own courtesy notices, never a fault (and
         *  never a notice with an [appId]: an app's own rows gate those). Also set on
         *  the low-battery notice, for that one effect: it opens no
         *  fault episode and the status cell does not say `fault` for it. */
        val fault: Boolean = false,
        /** An ANSWER to Adam's own gesture (`ShellServices.notifyInternal`'s `answer`): shown
         *  whatever Global `Notify · Damage` says. Not a fault: no episode, and a tap only dismisses it. Not
         *  saved — a restored notice does not pass the gate again. */
        val answer: Boolean = false,
        /** The HOST Settings category whose own rows already gated this notice
         *  (`"Bastion"`, the bus alert watcher, which has a category before it has a window — `Shell.hostCategories`,
         *  `Shell.notifyFromHost`). Shown whatever Global `Notify · Damage` says, like an app's notice — except
         *  [GLOBAL] itself, which that row gates; it names no app, so a tap only dismisses it. Saved and
         *  restored with the notice. */
        val gatedBy: String? = null,
        /** The PC record's notice this box shows (its id and occurrence), or null for every notice
         *  raised on this host. A gesture on it sends its reading effect (`Shell.dismissNotice`); a move
         *  elsewhere takes it away ([withdraw]). Saved and restored with the notice. */
        val record: wm.damage.core.app.NoticeRef? = null,
        /** A HOST notice's actions — rows on its box ([rowsOf]); empty for every
         *  other notice, whose box keeps the plain tap: open or dismiss. Saved and restored with the notice. */
        val actions: List<HostAction> = emptyList(),
        /** What the record's ask asks ([rowsOf]: its choices, its text row, Done); null for every other notice. Saved and
         *  restored with the notice. */
        val ask: wm.damage.core.app.NoticeAsk? = null,
        /** The ask's draft before Done — the choice ids ticked and the typed text: this interface's view state,
         *  saved and restored with the notice, gone with the box. */
        var picked: Set<String> = emptySet(),
        var typed: String = "",
        /** The card the record's `doc` names (`decks/<id>`) — a tap on a deck's notice opens it, an
         *  ask's first row does; null for every other notice. Saved and restored with the notice. */
        val doc: String? = null,
        /** The card as fetched for [doc] — kept with the box for its life, never saved (a restored box
         *  fetches it again). Null until it is here. */
        var deck: DeckDoc? = null,
        /** Why a tap opened no card, in words, drawn first on the box; null once the card is here. */
        var say: String? = null,
    )

    /**
     * One action a HOST notice carries ([Notice.actions]) — data, so it is saved and restored with the notice,
     * and run by the host's one door (`Shell.noticeActions`). [id] names the act for the host category that posted the
     * notice ([Notice.gatedBy]); [arg] is its operand (a bus alert's Acknowledge: `ack`, `"<alert id>/<episode>"`).
     */
    data class HostAction(val id: String, val label: String, val arg: String)

    private val queue = ArrayDeque<Notice>()

    /**
     * (`POPOVER.md` §3.5): the box's row cursor — the selected row (0 = [firstRow], then the notice's
     * actions) or [BodyText.ON_BODY] while it walks the body's hidden lines ([moveCursor]). At rest on the first row with the body at
     * its top (every show, and a coalesce that brings other actions: a new episode); kept across one that brings the same.
     */
    var row = 0
        private set
    /** An action row that does not act on a tap — its act in flight, or done — by action id; drawn dim. */
    val rowInert = HashSet<String>()
    /** The words an action row shows in place of its label — the last answer of its act — by action id. */
    val rowWords = HashMap<String, String>()

    /** The rows a box shows under its body: the first ([firstRow]) and [n]'s actions, or none (no action; the emergency band). The quiet
     *  forms never take focus and draw none ([NoticeSurface.paint]). */
    fun rowsOf(n: Notice): Int = NoticeSurface.rowsOf(n)

    /** One notch of a box with rows ([BodyText.walk]); one without scrolls its body ([scrollBody]).
     *  An ask's row taller than its pan has a stop on each line it hides, the pan moving a line a notch, before the
     *  cursor leaves it — entered from above at its first lines, from below at its last. */
    fun moveCursor(delta: Int, l: Layout) {
        val n = current ?: return
        val rows = rowsOf(n)
        if (rows == 0) return
        val w = surface.wrapped(n, l)
        val cap = if (n.ask != null) surface.rowsCap(w, l) else 0
        fun tall(i: Int): Pair<Int, Int>? = if (n.ask == null || i < 0) null
            else surface.askRowAt(w, i).let { (start, h) -> if (h > cap) start to start + h - cap else null }
        tall(row)?.let { (first, last) ->
            val at = surface.askTop(w, l, row, rowTop)
            if (delta > 0 && at < last) { rowTop = at + 1; return }
            if (delta < 0 && at > first) { rowTop = at - 1; return }
        }
        val (r, at) = BodyText.walk(row, scroll, delta, maxOf(0, w.body.size - surface.maxLinesFor(n, l)), rows)
        row = r
        scroll = at
        tall(r)?.let { (first, last) -> rowTop = if (delta > 0) first else last }
    }

    /** The cursor set on [r] by an adopted notch of the glasses or a tap's correction (an ask's bound rows, the rules'
     *  `setRow`): the pan stays, every bound row being wholly in sight in it; the caller paints. */
    fun setRowLocal(r: Int) { row = r }

    /** The pan's top — an ask's first row LINE in sight ([NoticeSurface.askTop]: its rows pan inside the box). */
    var rowTop = 0
        private set

    /** A new box's rows at rest, nothing in flight, nothing said. */
    private fun resetRows() { row = 0; rowTop = 0; rowInert.clear(); rowWords.clear() }
    var current: Notice? = null
        private set

    /** true once the grace has elapsed and gestures land on the box (§4.5). */
    var focused = false
        private set

    /**
     * The focus timer made visible (§4.5): 0 when the box arrives, one more every
     * [GRACE_STEP_MS] with no input; at [GRACE_STEPS] the top rule is whole and the box takes focus. The paint
     * reads it (the bar's share, the ink's level); the shell paces it ([advanceGrace], [resetGrace]).
     */
    var graceStep = 0
        private set

    /** An input restarted the grace: the bar empty, the ink at its arrival level. True when that changed what the box
     *  draws (a repaint is owed). */
    fun resetGrace(): Boolean {
        val was = graceStep
        graceStep = 0
        return was != 0
    }

    /** The phone's steps take over a closed engine timer at the step it had reached (0..last before focus). */
    fun graceStepAt(k: Int) { graceStep = k.coerceIn(0, GRACE_STEPS - 1) }

    /** One step of the timer; true when the bar is whole (the caller gives the box focus). */
    fun advanceGrace(): Boolean {
        if (graceStep < GRACE_STEPS) graceStep++
        return graceStep >= GRACE_STEPS
    }

    /** Set while the user is actively clearing a queue: the NEXT box skips the
     *  grace (§4.5 grace rule 2). */
    private var clearingRun = false

    /** Unfurl animation: 0..4; 4 = fully shown. Furl runs it backward. */
    private var unfurl = 0
    private var furling = false
    var scroll = 0
        private set

    /** Persistence support (§9.1): the queue's contents, and re-adding them at
     *  boot (before the shell loop starts). */
    fun queued(): List<Notice> = queue.toList()

    fun enqueueRestored(n: Notice) {
        queue.addLast(n)
    }

    /** Same-instance session start (the keeper restarts the Shell all day):
     *  the persisted notices about to re-enqueue ARE the in-memory ones —
     *  drop the live set first or restarts duplicate the unread queue. */
    fun resetForRestore() {
        current = null
        furling = false
        unfurl = 0
        clearingRun = false   // a restart mid-clear must not skip the next box's grace
        queue.clear()
        surface.invalidateUnder()
    }

    val active: Boolean get() = current != null
    val animating: Boolean get() = (current != null && unfurl < 4) || furling
    /** Mid-furl: the under snapshot is being consumed strip by strip. */
    val furlingOut: Boolean get() = furling
    val queueDepth: Int get() = queue.size

    /** Coalesce by source+thread (§4.5): a new message in the shown thread
     *  replaces the body; in a queued thread it replaces that entry. Returns
     *  the box rect the replaced current occupied (for union damage) or null.
     *  A FURLING current is mid-dismissal: replacing it would silently drop the
     *  notice when the furl completes — queue instead. */
    /** [show] = false queues only (a notice arriving while the switcher wheel
     *  is open waits behind it — decision 6). */
    fun post(n: Notice, l: Layout, show: Boolean = true): Rect? {
        val cur = current
        if (cur != null && !furling && cur.source == n.source && cur.thread == n.thread) {
            val oldRect = surface.fullRect(cur, l, silent = false)
            current = n
            scroll = 0
            // the same actions (a repeat) leave the cursor where his finger is; others (a new episode) are rows at rest
            // — but one on the body is back on the first row: the body is at its top again and may have no stop
            if (n.actions != cur.actions || n.ask != cur.ask || n.doc != cur.doc) resetRows() else if (row == BodyText.ON_BODY) row = 0
            return oldRect
        }
        val i = queue.indexOfFirst { it.source == n.source && it.thread == n.thread }
        // an emergency jumps the queue (§4.5 — it must never wait behind an
        // ordinary box: the menu-cancel path requeues
        // the parked ordinary box at the head, and addLast would seat it AHEAD of
        // the alert, inverting "the emergency shows now"). One that COALESCES
        // into an existing thread jumps too — replacing in place would keep
        // it parked at the ordinary entry's position.
        when {
            i >= 0 && n.emergency -> { queue.removeAt(i); queue.addFirst(n) }
            i >= 0 -> queue[i] = n
            n.emergency -> queue.addFirst(n)
            else -> queue.addLast(n)
        }
        if (show && current == null) show()
        return null
    }

    /** A furl interrupted by the switcher wheel: the box being dismissed is
     *  dropped as dismissed (never requeued); the next box stays queued until
     *  the wheel closes. The caller restores the under-content first. */
    fun abandonFurl() {
        if (!furling) return
        current = null
        furling = false
        unfurl = 0
        surface.invalidateUnder()
    }

    /** Show the next queued box if nothing is current (leaving silent mode,
     *  or after a requeue). */
    fun showNextIfIdle(): Boolean = if (current == null) show() else false

    /** Entering silent mode: put the current box back at the queue's head,
     *  unread, with no animation — silent shows its own smaller form (§1.5). */
    fun requeueCurrent() {
        val n = current ?: return
        current = null
        furling = false
        unfurl = 0
        surface.invalidateUnder()
        queue.addFirst(n)
    }

    private fun show(): Boolean {
        // a queued notice marked read meanwhile (its app was entered, §4.5) is
        // not shown as new — the next unread one is
        var n = queue.removeFirstOrNull()
        while (n != null && n.read) n = queue.removeFirstOrNull()
        if (n == null) { clearingRun = false; return false }
        current = n
        scroll = 0
        resetRows()
        furling = false
        focused = clearingRun          // an actively-cleared queue skips the grace: bar whole, full ink
        graceStep = if (focused) GRACE_STEPS else 0
        engine = false
        // how this box arrives — the phone's unfurl, or at once (no style on, or the glasses
        // draw its arrival: then the shell plays it, [arrival] says which)
        arrival = if (focused) Arrival.UNFURL else arrivalFor(n)
        unfurl = if (arrival == Arrival.UNFURL) 0 else 4
        return true
    }

    /** A box's arrival (`MOTION.md` §7, the Popups tier) — the phone's frames, at once, or one the glasses
     *  draw from the box's own pixels ([FADE], [SLIDE]: the shell sends the PLAY). */
    enum class Arrival { UNFURL, NONE, FADE, SLIDE }

    /** The arrival the shell picks for a box about to show (its rows, the engine's state); the phone's unfurl by default. */
    var arrivalFor: (Notice) -> Arrival = { Arrival.UNFURL }

    /** The current box's arrival, as picked at its show; the shell takes a FADE or SLIDE once ([takeArrival]). */
    var arrival = Arrival.UNFURL
        private set

    fun takeArrival(): Arrival = arrival.also { if (it == Arrival.FADE || it == Arrival.SLIDE) arrival = Arrival.NONE }

    /**
     * The current box's timer runs on the glasses (one engine program, `PopupPrograms`): while unfocused
     * the box is drawn as that program's END — full ink, the bar whole at [BAR_LIT] — which is what the glasses' shadow
     * holds (`FIRMWARE.md` §5.6) and what each PLAY captures; the fade and the filling bar are the program's steps.
     * Cleared at every show and by the shell's fallback to the phone's steps.
     */
    var engine = false

    /** Grace elapsed with no input: the box takes focus and steps forward. */
    fun takeFocus() {
        if (current != null && unfurl >= 4) { focused = true; graceStep = GRACE_STEPS }
    }

    /** The box is beneath an open menu — there whole at once (no unfurl, no arrival of the glasses'),
     *  without focus, its timer at its start: its grace runs when the menu closes. A box folding away is not touched. */
    fun beneath() {
        if (current == null || furling) return
        focused = false
        graceStep = 0
        engine = false
        unfurl = 4
        arrival = Arrival.NONE
    }

    /** One animation frame. Returns the strip to restore-from-under when a
     *  furl step vacated one (panel coords), via [lastVacated]. */
    var lastVacated: Rect? = null
        private set

    /** Set when a furl just completed — the shell restores the old box's
     *  under-content (restoreUnderFinished) BEFORE painting whatever is next. */
    var furlFinished = false
        private set

    fun consumeFurlFinished(): Boolean {
        val f = furlFinished
        furlFinished = false
        return f
    }

    fun stepUnfurl(l: Layout, silent: Boolean): Boolean {
        lastVacated = null
        if (furling) {
            val before = boxRect(l, silent)
            unfurl--
            if (unfurl <= 0) {
                furling = false
                current = null
                furlFinished = true      // the under snapshot stays valid for the
                show()                   // shell's restore, queue-advance included
                return current != null
            }
            val after = boxRect(l, silent)
            if (before != null && after != null && before.h > after.h) {
                lastVacated = Rect(before.x, after.bottom, before.w, before.bottom - after.bottom)
            }
            return true
        }
        if (unfurl < 4) { unfurl++; return unfurl < 4 }
        return false
    }

    /** Dismiss the current box. [markRead] per gesture (§4.5). Returns the
     *  notice so the shell can update read state. */
    fun dismiss(markRead: Boolean, clearing: Boolean = true): Notice? {
        val n = current ?: return null
        n.read = n.read || markRead
        clearingRun = clearing && queue.isNotEmpty()
        furling = true
        return n
    }

    /** Silent-mode drop: no furl animation, stays unread, next box (if any)
     *  appears fresh (§4.5 silent: "the box is gone in 5 s"). */
    fun dropSilent() {
        current = null
        furling = false
        unfurl = 0
        show()
    }

    fun scrollBody(delta: Int, l: Layout) {
        val n = current ?: return
        val lines = surface.bodyLines(n, l)
        val visible = surface.maxLinesFor(n, l)
        scroll = (scroll + delta).coerceIn(0, maxOf(0, lines.size - visible))
    }

    /** Marks all queued+current notices of [appId] read (activation auto-read,
     *  §4.5 — preview must NOT call this). */
    /** Activating an app marks its notices read (§4.5): the shown box stays
     *  (read), the queued ones LEAVE the queue — `show()` would skip them
     *  anyway, and the badge and the persisted queue must not count them. */
    fun markAppRead(appId: String) {
        current?.let { if (it.appId == appId) it.read = true }
        queue.removeAll { it.appId == appId }
    }

    /** What [withdraw] did, for the shell's repaint. */
    enum class Withdrawn { NOTHING, QUEUED, KEPT, FOLDING, DROPPED }

    /**
     * The record notice [ref] moved on another interface. Its queued entries leave
     * (QUEUED). The shown box: kept and marked read when [queuedOnly] (KEPT — the record turned READ elsewhere, as an
     * activation leaves it); otherwise folded away as a dismissal does, mid-unfurl included (FOLDING: the usual furl, no
     * new pixels), or in the quiet forms' small box dropped as the 5 s drop does ([silent]: DROPPED). A box already
     * furling is left to finish. Sends nothing: the move was another interface's op.
     */
    fun withdraw(ref: wm.damage.core.app.NoticeRef, queuedOnly: Boolean, silent: Boolean): Withdrawn {
        val left = queue.removeAll { it.record == ref }
        val cur = current
        if (cur == null || cur.record != ref || furling) return if (left) Withdrawn.QUEUED else Withdrawn.NOTHING
        if (queuedOnly) {
            cur.read = true
            return if (left) Withdrawn.QUEUED else Withdrawn.KEPT
        }
        if (silent) {
            dropSilent()
            return Withdrawn.DROPPED
        }
        dismiss(markRead = true, clearing = false)
        return Withdrawn.FOLDING
    }

    /** The box rect at the CURRENT unfurl step ([NoticeSurface.boxRect]), or null with no box up. */
    fun boxRect(l: Layout, silent: Boolean, w: NoticeSurface.Wrapped? = null): Rect? = current?.let { surface.boxRect(it, unfurl, l, silent, w) }

    /** Paint the current box (full or partially unfurled) over the content: the family's NOTICE surface draws it, from [w] — its
     *  words wrapped once for this paint ([NoticeSurface.wrapped] when the caller has none). */
    fun paint(g: Gray8, l: Layout, silent: Boolean, w: NoticeSurface.Wrapped? = null): Rect? {
        val n = current ?: return null
        val wrap = w ?: surface.wrapped(n, l, silent)
        val rows = when {
            silent || rowsOf(n) == 0 -> null
            n.ask != null -> { rowTop = surface.askTop(wrap, l, row, rowTop); surface.askRows(n, wrap, row, rowTop) }
            else -> NoticeSurface.Rows(listOf(firstRow(n)) + n.actions.map { rowWords[it.id] ?: it.label },
                row, BooleanArray(rowsOf(n)) { it > 0 && n.actions[it - 1].id in rowInert })
        }
        return surface.paint(g, l, silent, n, surface.boxRect(n, unfurl, l, silent, wrap), focused, engine, graceStep, scroll, queue.size, rows, wrap)
    }

    /** The current ask's box whole, as it paints focused with the cursor on [selected] (−1: on no row) at the pan's top as it
     *  stands, into [g]: the pictures an ask's bound rows stage (`FIRMWARE.md` §8.9 "An ask's rows"). Nothing changes here. */
    fun paintAskForm(g: Gray8, l: Layout, w: NoticeSurface.Wrapped, selected: Int): Rect? {
        val n = current?.takeIf { it.ask != null } ?: return null
        return surface.paint(g, l, false, n, surface.fullRect(n, l, false, w), true, engine, graceStep, scroll, queue.size,
            surface.askRows(n, w, selected, rowTop), w)
    }

    companion object {
        /** The category a notice of Damage's own names (`Notice.gatedBy`; the health record's): gated by
         *  Global's `Notify · Damage`, unlike a host category's, whose own rows gated it. */
        const val GLOBAL = "Global"
        /** The first row of a box with actions — what a tap on a plain box does (the cursor rests on it), and its
         *  word says which: [OPEN] where the notice names a window, [DISMISS] where it names none. */
        fun firstRow(n: Notice): String = if (n.appId == null) DISMISS else OPEN
        const val OPEN = "Open"
        const val DISMISS = "Dismiss"
        /** An action row's words when no door runs it on this device, or its start failed (each fits a row in every
         *  font: `NoticeActionsTest`, desktop). */
        const val NOT_HERE = "Not available"
        const val NOT_SENT = "Not sent"

        /** The grace (§4.5: 2 s flat): [GRACE_STEPS] steps of [GRACE_STEP_MS]. */
        const val GRACE_STEPS = 8
        const val GRACE_STEP_MS = 250L
    }
}
