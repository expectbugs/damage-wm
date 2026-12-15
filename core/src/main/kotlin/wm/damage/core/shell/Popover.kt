package wm.damage.core.shell

import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer

/*
 * The popover family's surface (`POPOVER.md` §3; stage P2, `private/build087/POP-P0-design.md` §1): one modal stack
 * the shell reads once per decision, one under-capture, the dim behind an open popover, MENU — the first type,
 * [MenuSurface] below (its name kept: the presenters build `MenuSurface.Spec`s, D15) — NOTICE (stage P3a,
 * [NoticeSurface]: the box's geometry, paint and capture; `Notifications` keeps the policy) and CONFIRM (stage P4a, D96 item
 * 6: a form of MENU on the stack — a spec with a body, [ConfirmSpec]) and DECK (P4b: a body and no rows, [DeckSpec]). The
 * bodies' and rows' one paint is `PopoverBlocks.kt`. ASK (P5) is the NOTICE box with an ask's rows ([NoticeSurface.askRows]).
 */

/** The stack's entries, top first when read ([PopoverStack.top]). */
enum class PopoverKind { WHEEL, MENU, DECK, KEYBOARD, NOTICE }

/**
 * The one modal stack (design §1). Its state is the surfaces' own `open` and the notice's `active` — no second copy to
 * fall out of step — and the rules of what may open over what are the shell's: MENU and the keyboard refuse each other
 * and the wheel, the wheel displaces both, and a notice sits under whichever is up (P3a, D54 item 3: beneath a menu,
 * shown; behind the wheel or the keyboard, queued — but an ask stays beneath the keyboard its own text row opened, POP P5).
 * [top] is the one that has focus. Loop-only.
 */
class PopoverStack(private val menu: MenuSurface, private val keyboard: KeyboardSurface, private val notice: Notifications,
                   private val wheelOpen: () -> Boolean) {
    fun top(): PopoverKind? = when {
        wheelOpen() -> PopoverKind.WHEEL
        menu.open -> if (menu.current() is DeckSpec) PopoverKind.DECK else PopoverKind.MENU
        keyboard.open -> PopoverKind.KEYBOARD
        notice.active -> PopoverKind.NOTICE
        else -> null
    }
    /** Up over the window and over any notice: the wheel, a menu or the keyboard. */
    val open: Boolean get() = top().let { it != null && it != PopoverKind.NOTICE }
    /** A box on the menu's surface is on top: MENU (a confirm too) or DECK. */
    val box: Boolean get() = top().let { it == PopoverKind.MENU || it == PopoverKind.DECK }
    /** A popover the window owns (a [box] or the keyboard), the wheel not counted. */
    val modal: Boolean get() = box || top() == PopoverKind.KEYBOARD
    /** P3a (D54 items 3 and 7): a notice shown beneath an open menu — no focus, its timer waiting, one [STEP] back; it
     *  comes up when the menu closes. A furl never runs beneath (a withdraw there drops the box at once). POP P5 (ruling 7):
     *  and an ask beneath the keyboard its text row opened — it keeps its focus there, and has it again at the close. */
    val noticeBeneath: Boolean get() = (menu.open || keyboard.open) && notice.active && !notice.furlingOut

    companion object {
        /** `Popover step` (`POPOVER.md` §3.4; D54 item 6): how far behind the top popover's plane 0 the one beneath
         *  sits — one notch, one constant until his look on glass. */
        const val STEP = 4
    }
}

/** What a surface covered, captured before its first paint and put back at its close (MENU, the keyboard and the
 *  notice: the furl puts it back strip by strip, [restorePart]). One snapshot per box rect; a compose under the box or a layout change invalidates it, and
 *  a null [restore] tells the caller to repaint the content instead. */
class UnderCapture {
    private var under: Gray8? = null
    private var underRect: Rect? = null

    fun capture(g: Gray8, box: Rect) {
        if (underRect == box && under != null) return
        val u = Gray8(box.w, box.h)
        u.blit(g, box, 0, 0)
        under = u
        underRect = box
    }

    fun invalidate() { under = null; underRect = null }

    /** Put back the part [r] (panel coordinates) and keep the snapshot; false where no snapshot covers it. */
    fun restorePart(g: Gray8, r: Rect): Boolean {
        val u = under ?: return false
        val ur = underRect ?: return false
        if (!ur.contains(r)) return false
        g.blit(u, Rect(r.x - ur.x, r.y - ur.y, r.w, r.h), r.x, r.y)
        return true
    }

    fun restore(g: Gray8): Rect? {
        val u = under
        val ur = underRect
        invalidate()
        if (u == null || ur == null) return null
        g.blit(u, Rect(0, 0, ur.w, ur.h), ur.x, ur.y)
        return ur
    }
}

/**
 * The dim behind an open popover (`POPOVER.md` §1 verdict 3 as replaced, `MOTION.md` §6 B2: "one step with the
 * popover's open, not animated"; D15: one content rect, the bars not dimmed). The table is the fork's mode 22's
 * (`FIRMWARE.md` §4: every pixel p becomes lut[p]); its values are ⌊level/2⌋ until his eye on the glass says otherwise
 * (D15, `POPOVER.md` §10 A5). [apply] maps the shell's truth the same way the compositor's shadows replay the op
 * ([wm.damage.core.comp.Compositor.declareLut]), so where they agreed before they agree after.
 */
object PopoverDim {
    val TABLE: IntArray = IntArray(16) { it / 2 }

    fun apply(g: Gray8, r: Rect, table: IntArray = TABLE) = wm.damage.core.gfx.Pack.applyLut(g, r, table)
}

/**
 * The floating CONTEXT MENU (EXPLOSION §16.11, Adam's Files design 2026-09-01:
 * "a tap should work like a right-click"). A bespoke surface in the house
 * language — a HOLE, not a card (level 0 is see-through), bracketed by two
 * horizontal rules, floated at plane 0 over the content dimmed at −1, the
 * content still visible around it. Shell furniture like the switcher and the
 * notification box: drawn in the system face, its own geometry, deliberately
 * NOT a generic overlay abstraction (§0) — the shell routes input to it while
 * open, and it shares only the compositor plumbing.
 *
 * Grammar while open: scroll moves the cursor (wraps), tap commits the row
 * (menu closes FIRST, then the callback runs), double-tap closes = cancel.
 * The cursor OPENS at row 0 — Open sits there by Files' contract, which makes
 * tap-tap navigation nearly one gesture and keeps §1.7 (irreversible rows
 * never at rest, never index 0/1).
 */
class MenuSurface(private val text: TextRasterizer) {

    private val body = BodyText(text)

    class Item(val label: String, val detail: String = "", val enabled: Boolean = true)

    open class Spec(
        val title: String,
        val items: List<Item>,
        /** Runs on the shell loop AFTER the menu closed and its under-content
         *  was restored — the handler may open another menu or navigate. */
        val onCommit: (Int) -> Unit,
        /** Every close that is not a commit (double-tap, the wheel, silent, another window, a new height, a new session). */
        val onClose: (() -> Unit)? = null,
        /** P4a: what a confirm's box draws over its rows ([ConfirmSpec]), and all a deck's draws ([DeckSpec]); null for a menu. A box
         *  with one keeps the case of its words, cuts none of them, and grows in width with them. */
        val body: List<Block>? = null,
    )

    var open = false
        private set
    var cursor = 0
        private set
    private var spec: Spec? = null
    private var top = 0
    /** P4a: a confirm's first body line in sight. */
    var scroll = 0
        private set

    private val under = UnderCapture()

    private val fTitle = DeckVocabulary.TITLE_FACE
    private val fRow = body.font

    /**
     * The box's vertical rhythm, MEASURED from the chrome face (review §28
     * #7). The design numbers — an 18 px title band and a 24 px row pitch —
     * are the floors, kept exactly on a face that inks 24 or less; above them
     * the band and the pitch follow the measured ink (Clear Sans 17 inks 25:
     * a 26 pitch at 100 %), since under the global font scale the
     * title's baseline fell below its own rule and the rows' descenders ran
     * into the next row's caps. Even values only (the box is a damage rect).
     */
    private fun titleH(): Int = maxOf(TITLE_H, evenUp(text.metrics(fTitle).ascent + 2))

    /** Where the title is drawn so its BASELINE lands on the band's last row
     *  — the rule below it then clears every cap. 🔴 A constant `+4` put
     *  Clear Sans 13 bold's caps on rows 9..19 under a rule at 18..19, so
     *  the rule struck straight through the title (review §30, visible in
     *  `snapshots/13-files-menu.png`). Measured, so it holds at every step of
     *  the font ladder. */
    private fun titleY(): Int = titleH() - text.metrics(fTitle).ascent
    private fun rowH(): Int = body.pitch()               // one face, one pitch: the rows' and a confirm's body's
    private fun chromeH(): Int = titleH() + 4 + 8
    private fun evenUp(v: Int): Int = (v + 1) / 2 * 2

    /**
     * POP P7w (verdict 5; the lead's rulings 2 and 5): what a box's width reads besides its words, asked at each wrap — a deck's [Limits.cap]
     * (the `Popover width` row: Global's, or the `Claude` category's for a card from Claude) and the [Limits.disparity] the box stands
     * at (its own plane; POP P7G: no step reserved beneath it). The shell sets it ([Shell]); a surface on its own takes
     * Global's default cap at plane 0.
     */
    data class Limits(val cap: Int, val disparity: Int)
    var limits: (Spec) -> Limits = { Limits(ShellSettings.DEFAULT_POPOVER_WIDTH, 0) }

    fun openWith(s: Spec) {
        require(s.items.isNotEmpty() || !s.body.isNullOrEmpty()) { "a menu needs at least one item, a deck at least one block" }
        spec = s
        // the cursor opens on the first row that can DO something (review
        // §30): a menu whose first row is dim opens on a tap that is a no-op,
        // and the Music menu with an empty queue is exactly that. Every menu
        // whose first row is live — which is all of them but that one — is
        // unchanged, the safety Cancels included.
        cursor = s.items.indexOfFirst { it.enabled }.coerceAtLeast(0)
        if (s.items.isEmpty()) cursor = BodyText.ON_BODY
        top = 0
        scroll = 0
        open = true
        laid = null                                     // the next wrap clears the landed lines ([laid])
        invalidateUnder()
    }

    /** Stage P2: the content rect the dim behind this menu covers (`PopoverDim`; the shell's two sites), null with no dim
     *  in force. Every [close] drops it but one that keeps it for the box that replaces this one over the same dim (a
     *  commit's confirm, an async menu over an open one: P2F) — so no close can leave it behind. */
    var dim: Rect? = null

    /** Close without running anything (the cancel/displaced path). The caller
     *  restores the under-content via [restoreUnderFinished]. */
    fun close(keepDim: Boolean = false): Spec? {
        val s = spec
        open = false
        spec = null
        laid = null                                     // the next wrap clears the landed lines ([laid])
        if (!keepDim) dim = null
        return s
    }

    /** One notch: the rows, and before them a confirm's hidden body lines ([BodyText.walk]). POP P6e (ruling 1): the picture lines
     *  still in sight stay drawn — they move with the text, in the shell's copy — and one that enters lands after the notch. */
    fun scroll(delta: Int, l: Layout) {
        val s = spec ?: return
        val b = bodyOf(s, l)
        val (c, at) = BodyText.walk(cursor, scroll, delta, b?.hidden ?: 0, s.items.size)
        cursor = c
        if (at != scroll && b != null) drawn.retainAll { it >= at && it < at + b.visible }
        scroll = at
    }

    /** POP P6d (D217 ruling 4), P6e (ruling 1): the body's picture lines drawn, by their index in the wrap — a picture line in sight
     *  whose pixels are here and whose index is not here is held blank and lands one a flush ([landNext], the shell's pump), so the
     *  card's own flush, and a notch's, carry its text alone. A notch keeps those still in sight; a new wrap clears it ([laid]) — and
     *  an open and a close drop the wrap, so every reader ([scroll], [owed], [landNext], [paint]) meets it cleared. */
    private val drawn = HashSet<Int>()
    /** Tests and harnesses: [drawn], a copy — empty unless the box is open on the wrap the set belongs to. */
    val landed: Set<Int> get() = if (open && laid?.spec === spec) HashSet(drawn) else emptySet()

    /** The first picture line in sight that has its pixels and is not drawn, top first; -1: none. */
    private fun owed(l: Layout): Int {
        val s = spec?.takeIf { open } ?: return -1
        val b = bodyOf(s, l) ?: return -1
        for (i in scroll until minOf(b.lines.size, scroll + b.visible)) if (i !in drawn && b.lines[i].art?.image?.pixels != null) return i
        return -1
    }

    /** A picture line in sight has its pixels and is not drawn yet. */
    fun owes(l: Layout): Boolean = owed(l) >= 0

    /** The first owed picture line drawn at the next paint; false when none is owed. */
    fun landNext(l: Layout): Boolean = owed(l).let { it >= 0 && drawn.add(it) }

    /** POP P6e (ruling 2): the body's lines in sight, inside the box's margins — under its title, over its rows and its scroll rule:
     *  what a notch moves ([Shell]'s copy); null with no body. */
    fun bodyRect(l: Layout): Rect? {
        val s = spec ?: return null
        val b = bodyOf(s, l) ?: return null
        val box = rect(l) ?: return null
        return Rect(box.x + 8, box.y + titleH() + 6, box.w - 16, b.visible * rowH())
    }

    /** The row under the cursor; [BodyText.ON_BODY] while it walks a confirm's body (a tap there does nothing). */
    fun selected(): Int = cursor
    fun current(): Spec? = spec

    // ------------------------------------------------------------------ the confirm's form (P4a)
    /** A confirm's body at a layout: its wrapped lines, how many of them are in sight, and the height they take with the gap
     *  over the rows. */
    class Body(val lines: List<BodyLine>, val visible: Int, val h: Int) { val hidden: Int get() = lines.size - visible }

    /** Wrapped once per (spec, layout, face) — [laid]: a font changed under the box never draws an old wrap. */
    fun bodyOf(s: Spec, l: Layout): Body? {
        if (s.body == null) return null
        val lines = laid(s, l).lines
        val room = (l.content.h - 32 - chromeH() - BODY_GAP - s.items.size * rowH()) / rowH()
        val visible = minOf(lines.size, maxOf(1, room))
        return Body(lines, visible, visible * rowH() + BODY_GAP)
    }

    /** POP P7w (ruling 5; `POPOVER.md` §3.3, "the box plus its disparity stays inside x 16–624"): the widest box centred on [l]'s axis
     *  whose extent at [disparity] either side stays inside that edge, ×4 down — the width gives, never the depth. */
    private fun edgeW(l: Layout, disparity: Int): Int {
        val cx = l.safe.x + l.safe.w / 2
        return Geometry.snapX(2 * minOf(cx - EDGE - disparity, Geometry.PANEL_W - EDGE - disparity - cx))
    }

    /** The widest [s]'s box is at [l], inside the edge at its disparity ([limits]): a menu's the edge's; a confirm's [CONFIRM_W] at 100 %,
     *  grown with the face as [W] is (D96 item 7); a deck's its cap, the row's (POP P7w, ruling 2) — POP P7G (D253 ruling 1): never
     *  narrower than its widest picture + 16, on the grid; the cap gives, the picture never (a picture is pixels: its columns past the
     *  body are not drawn), and the edge holds over both (a picture is at most 304 wide, the edge at least 576). */
    private fun widest(l: Layout, s: Spec): Int {
        val lim = limits(s)
        val edge = edgeW(l, lim.disparity)
        return when {
            s.body == null -> edge
            s is DeckSpec -> minOf(maxOf(lim.cap, pictureW(s)), edge)
            else -> Geometry.snapX((CONFIRM_W * body.faceH() / ROW_H).coerceAtMost(edge))
        }
    }

    /** POP P7G: the least box that holds [s]'s widest picture whole (its described width + 16, up to the grid); 0 for none. */
    private fun pictureW(s: DeckSpec): Int =
        s.body?.filterIsInstance<Block.Image>()?.maxOfOrNull { Geometry.snapX(it.w + 16 + Geometry.X_STEP - 1) } ?: 0

    /** "Nothing is cut": a confirm's or a deck's title and rows are one line each (the body wraps); one wider than the widest box raises
     *  — asked by the shell before it touches anything for the box. */
    fun requireFits(s: Spec, l: Layout) {
        val told = s.body ?: return
        fitting = s
        try { fitsOf(s, l, told) } finally { fitting = null }
    }

    /** POP P6c: the spec whose words are being measured — the one [requireFits] checks, else the one open (the shell styles its
     *  text by it: a card from Claude in its category's face). */
    fun styled(): Spec? = fitting ?: spec
    private var fitting: Spec? = null

    private fun fitsOf(s: Spec, l: Layout, told: List<Block>) {
        val box = if (s is DeckSpec) "deck" else "confirm"
        fun fits(what: String, t: String, f: FontSpec, room: Int) {
            val w = text.measure(Draw.dynamic(text, t, f), f)
            check(w <= room) { "the $box's $what \"$t\" is $w px wide, its room $room: a $box is never cut" }
        }
        val widest = widest(l, s)
        fits("title", s.title, fTitle, widest - 16)
        for (i in s.items) fits("row", i.label, fRow, widest - 28)
        if (s is DeckSpec && !s.data) for (t in listOf(s.title to fTitle) + told.filterIsInstance<Block.Kv>().map { it.key to fRow })
            check(text.covers(t.first, t.second)) { "the deck's \"${t.first}\" has a character its face cannot draw" }
    }

    // ------------------------------------------------------------------ paint
    /** Rows that fit the content area, given the box chrome. */
    private fun visibleRows(l: Layout, n: Int): Int {
        val maxH = l.content.h - 32
        return minOf(n, maxOf(1, (maxH - chromeH()) / rowH()))
    }

    /** The box's WIDTH follows the row face too (review §29, the live walk):
     *  the design's 248 at 100 %, grown by the same ratio the face grew ([BodyText.faceH]),
     *  so a label keeps the room it was designed with under a bigger chrome
     *  face — at 120 % the fixed box cut "Fold and leave" to "Fold and ▸".
     *  Grid-legal, and never wider than the edge at its disparity ([edgeW]). P4a: a confirm's grows with its words from there to
     *  [widest]; POP P7w: a deck's to its cap. */
    private fun boxW(l: Layout, s: Spec): Int = if (s.body == null) leastW(l, s) else laid(s, l).w

    private fun leastW(l: Layout, s: Spec): Int = Geometry.snapX((W * body.faceH() / ROW_H).coerceIn(W, edgeW(l, limits(s).disparity)))

    /**
     * POP P6b (D209 ruling 4): a body's width and wrap kept per (spec, layout, face) — a long deck is measured and wrapped once,
     * not at every notch and paint (each asks [rect] and [bodyOf] several times). The face is read as its MEASURED ink and a
     * probe's width, so a font scale changed under an open box wraps again; [openWith] and [close] drop it. POP P7w (ruling 6): and
     * the widest the box may be ([widest]: the `Popover width` row, the edge at its plane), so a row changed under an open box — from
     * any surface — wraps it again at the next paint.
     */
    private class Laid(val spec: Spec, val l: Layout, val face: List<Any>, val widest: Int, val w: Int, val lines: List<BodyLine>)
    private var laid: Laid? = null

    private fun laid(s: Spec, l: Layout): Laid {
        val face = listOf(text.metrics(fRow), text.metrics(fTitle), text.measure(Draw.dynamic(text, PROBE, fRow), fRow),
            text.measure(Draw.dynamic(text, PROBE, fTitle), fTitle))
        val widest = widest(l, s)
        laid?.let { if (it.spec === s && it.l == l && it.face == face && it.widest == widest) return it }
        val w = measuredW(l, s, widest)
        return Laid(s, l, face, widest, w, body.lines(s.body!!, w - 16)).also { laid = it; drawn.clear() }
    }

    private fun measuredW(l: Layout, s: Spec, widest: Int): Int {
        val least = leastW(l, s)
        val told = s.body!!
        val rows = (s.items.maxOfOrNull { text.measure(Draw.dynamic(text, it.label, fRow), fRow) } ?: 0) + 28
        val words = maxOf(text.measure(Draw.dynamic(text, s.title, fTitle), fTitle), body.width(told)) + 16
        return Geometry.snapX(maxOf(rows, words) + Geometry.X_STEP - 1).coerceIn(least, maxOf(least, widest))
    }

    fun rect(l: Layout): Rect? {
        val s = spec ?: return null
        val rows = visibleRows(l, s.items.size)
        val h = Geometry.snapY(chromeH() + (bodyOf(s, l)?.h ?: 0) + rows * rowH())
        val w = boxW(l, s)
        val cx = l.safe.x + l.safe.w / 2
        val cy = l.content.y + l.content.h / 2
        return Rect(Geometry.snapX(cx - w / 2), Geometry.snapY(cy - h / 2), w, h)
    }

    fun captureUnder(g: Gray8, box: Rect) = under.capture(g, box)
    fun invalidateUnder() = under.invalidate()
    /** Restore what the menu covered; null when the snapshot was invalidated
     *  (the caller repaints the content instead). */
    fun restoreUnderFinished(g: Gray8): Rect? = under.restore(g)

    /** Paint the menu (capture the under-content first). Returns the box. */
    fun paint(g: Gray8, l: Layout): Rect? {
        val s = spec ?: return null
        val box = rect(l) ?: return null
        captureUnder(g, box)
        g.fillRect(box, Level.BG)                       // the hole
        // bracketing rules — the shell's motif
        g.fillRect(box.x, box.y, box.w, 2, Level.DIM)
        g.fillRect(box.x, box.bottom - 2, box.w, 2, Level.DIM)
        // every string here is DYNAMIC (file names, torrent names, tracker
        // text): sanitized against THIS surface's rasterizer and the exact
        // spec it draws with — the chrome face and weight can differ from the
        // caller's (review 2026-09-01 R2-W6)
        val titleH = titleH()
        val rowH = rowH()
        // the rule FIRST, then the title over it: a rule painted last would
        // silently clip whatever it lands on, which is exactly how the
        // strikethrough below went unseen for so long (review §30)
        g.fillRect(box.x + 8, box.y + titleH, box.w - 16, 2, Level.FAINT)
        Draw.fit(g, text, box.x + 8, box.y + titleY(), Draw.dynamic(text, if (s.body == null) s.title.uppercase() else s.title, fTitle), Level.DIM, fTitle, box.w - 16)

        // P4a: a confirm's body, its rows under it
        val told = bodyOf(s, l)
        if (told != null) {
            scroll = minOf(scroll, told.hidden)                 // a font changed under the box can leave fewer hidden lines
            body.paint(g, box.x + 8, box.y + titleH + 6, box.w - 16, told.lines, scroll, told.visible, box.bottom, landed = drawn)
            BodyText.scrollRule(g, box, scroll, told.visible, told.lines.size, Level.HEAD)
        }
        val rowsY = box.y + titleH + 4 + (told?.h ?: 0)
        val rows = visibleRows(l, s.items.size)
        // the pan window follows the cursor
        if (cursor in 0 until top) top = cursor
        if (cursor >= top + rows) top = cursor - rows + 1
        for (i in 0 until rows) {
            val idx = top + i
            val it = s.items.getOrNull(idx) ?: break
            body.row(g, box.x, rowsY + i * rowH + 2, box.w, it.label, it.detail, selected = idx == cursor, enabled = it.enabled)
        }
        if (s.items.size > rows) {
            // more rows exist above/below the pan window — advertise, never hide
            if (top > 0) g.fillRect(box.x + box.w / 2 - 8, box.y + titleH + 2, 16, 2, Level.MID)
            if (top + rows < s.items.size) g.fillRect(box.x + box.w / 2 - 8, box.bottom - 6, 16, 2, Level.MID)
        }
        return box
    }

    companion object {
        const val W = 248                      // ×4 ✓ — the notification box's width
        /** The 100 % rhythm — the FLOOR of the measured values above. */
        const val ROW_H = 24
        const val TITLE_H = 18
        /** POP P6b: the words a kept wrap measures to know its face is the one it was wrapped in ([laid]). */
        private const val PROBE = "Hamburgefontsiv 0123456789"
        const val CHROME_H = TITLE_H + 4 + 8   // title + rule gap + bottom pad (kept even)

        /** P4a (D96 item 7): a confirm's widest box at 100 % — one constant until his look on glass; [W] is its least. A deck's widest
         *  is the `Popover width` row's (POP P7w). */
        const val CONFIRM_W = 320
        /** POP P7w (`POPOVER.md` §3.3): a box plus its disparity stays this far inside each side of the panel — x 16–624. */
        const val EDGE = 16
        /** Between a confirm's body and its rows. */
        private const val BODY_GAP = 4
    }
}

/**
 * NOTICE — the family's box for a notice (stage P3a; `POPOVER.md` §4.2: `Notifications` keeps the policy — the queue,
 * coalescing, focus and its grace, the unfurl's step — and the presentation is here). Bespoke, deliberately not the
 * switcher (`DESIGN.md` §4.5): the box is a HOLE, not a card — it clears its region to transparency and floats marks in
 * the gap, bracketed by two horizontal rules (RLE-cheap). It unfurls downward from a rule (the reveal costs the same bytes
 * as one static paint), arrives at the content plane, and STEPS FORWARD when it takes focus after the grace — which it
 * shows: its top rule fills and its ink fades in as the timer runs. Emergencies get the 608-wide doubled-rule band at
 * plane +1. Its under-capture is the family's [UnderCapture].
 */
class NoticeSurface(private val text: TextRasterizer) {

    private val under = UnderCapture()

    /** Capture the under-content from [g] for [box] if not yet captured. Call BEFORE the first paint of a new box. */
    fun captureUnder(g: Gray8, box: Rect) = under.capture(g, box)
    /** The content beneath changed (composeContent while a box is up): the snapshot no longer restores truthfully. */
    fun invalidateUnder() = under.invalidate()
    /** Restore the under-content region [r] (panel coords) into [g] — a furl's vacated strip; false if no valid snapshot
     *  covers it. */
    fun restoreUnder(g: Gray8, r: Rect): Boolean = under.restorePart(g, r)
    /** The furl finished: restore the whole covered region and clear the snapshot. Returns the restored rect for damage,
     *  or null when the snapshot was invalidated (caller repaints instead). */
    fun restoreUnderFinished(g: Gray8): Rect? = under.restore(g)

    private val fSmall = FontSpec(Face.SYSTEM, 13, bold = true)
    private val fTiny = FontSpec(Face.SYSTEM, 12, bold = true)
    private val body = BodyText(text)
    private val fBody = body.font
    private val fBig = FontSpec(Face.SYSTEM, 21, bold = true)

    /**
     * The box's vertical rhythm, MEASURED from the chrome face (review §28
     * #10, the menu's rule applied here): a 16 px source band and a 24 px
     * body pitch are the floors, kept exactly on a face that inks 24 or less;
     * above them both follow the ink (Clear Sans 17 inks 25, measured on the PC's rasterizer: a 26 pitch at
     * 100 %), since under the global font scale the source line's baseline
     * fell below its rule and the body lines ran into each other. Even values
     * only (the box is a damage rect). The line count follows from the room
     * the layout gives the box ([bodyPad]), never the other way round.
     */
    private fun srcH(): Int = maxOf(16, evenUp(text.metrics(fSmall).ascent))

    /**
     * Where a line of [f] is drawn so its BASELINE lands on the source band's
     * last row — i.e. so the rule below the band is clear of every cap.
     *
     * 🔴 The band is 16 px and the face INKS 20 (Clear Sans 13 bold: ascent 16,
     * descent 4), so a constant offset cannot place it: drawn at `+2` the caps
     * ran to row 17 and the rule at 16-17 struck straight through the source
     * line, the queue badge and the timestamp (review §30, seen in
     * `snapshots/08-notification-focused.png`). Placed from the MEASURED
     * ascent the ink ends at `srcH - 1`, one row above the rule, at every
     * step of the font ladder; descenders still hang into the rule, which is
     * the same overlap `Draw.lineBelow` allows everywhere else.
     */
    private fun srcY(f: FontSpec): Int = srcH() - text.metrics(f).ascent
    private fun pitch(): Int = body.pitch()
    private fun evenUp(v: Int): Int = (v + 1) / 2 * 2
    /** Body lines the WINDOW form can show inside [Layout.notificationMax] (the engine's capture bound, `PopupPrograms`) with [pad]
     *  between the rules and the body ([bodyPad]). */
    private fun roomFor(l: Layout, pad: Int): Int = ((l.notificationMax.h - srcH() - RULES - pad) / pitch()).coerceIn(1, 3)

    /**
     * The room between a notice's rules and its body, a function of the face alone as [pitch] is — [PAD] where that already gives
     * the most body lines the bound allows, [PAD_TIGHT] where the smaller padding buys a line. Clear Sans 17 inks 25 (measured, the
     * PC's rasterizer): three pitches of 26 make a 110 px box at [PAD], 104 at [PAD_TIGHT], so it shows three lines; a face that
     * inks 24 or less, 115 % and 130 % keep [PAD] and their pictures. The same for every notice of the face, whatever its line
     * count and form, an ask's too: one rule for every notice-style box of a face, so a box is the box the program of its line
     * count was laid out for (the glasses play a timer only for a count that has a program).
     */
    fun bodyPad(l: Layout): Int = if (roomFor(l, PAD_TIGHT) > roomFor(l, PAD)) PAD_TIGHT else PAD
    /** The part of [pad] above the body: half, on the row grid (6 of 12, 2 of 6); the rest is below it. */
    private fun above(pad: Int): Int = pad / 2 / Geometry.Y_STEP * Geometry.Y_STEP

    // ------------------------------------------------------------------ paint
    /** The box rect at the CURRENT unfurl step (grows downward from its top
     *  rule, §4.5), in whole lines so it quantizes for free. */
    fun boxRect(n: Notifications.Notice, unfurl: Int, l: Layout, silent: Boolean, w: Wrapped? = null): Rect {
        val full = fullRect(n, l, silent, w)
        if (unfurl >= 4) return full
        val h = maxOf(2, Geometry.snapY(full.h * unfurl / 4))
        return Rect(full.x, full.y, full.w, h)
    }

    fun fullRect(n: Notifications.Notice, l: Layout, silent: Boolean, w: Wrapped? = null): Rect {
        if (n.emergency) {
            // full-content-width band, doubled rules, plane +1 (§4.5)
            return Rect(l.content.x, Geometry.snapY(l.content.y + l.content.h / 2 - 38), 608.coerceAtMost(l.content.w), 76)
        }
        if (silent) {
            val cx = l.safe.x + l.safe.w / 2
            val h = srcH() + RULES + bodyPad(l) + pitch()        // 56 on a face that inks 24 or less, 52 at Clear Sans 17 (measured, the PC's rasterizer)
            return Rect(Geometry.snapX(cx - SILENT_W / 2), Geometry.snapY(l.content.y + l.content.h / 2 - h / 2), SILENT_W, h)
        }
        return windowBox(linesFor(n, l, w ?: wrapped(n, l)), l)
    }

    /** Build K1-4a: the window form's box rect for a body of [lines] visible lines at [l] (the engine's programs are
     *  laid out per line count), the visible lines of [n], the most a box holds, and its top rule's row offset. */
    fun linesFor(n: Notifications.Notice, l: Layout, w: Wrapped = wrapped(n, l)): Int =
        bodyIn(w, l) + if (isAsk(n)) minOf(w.rows.sumOf { it.size }, rowsCap(w, l)) else rowsOf(n)   // D80 item 3: the body keeps its room, the rows go under it
    /** The most body lines a notice's box shows at [l], an ask's too: the line counts the engine's programs are laid out for. */
    fun maxLines(l: Layout): Int = roomFor(l, bodyPad(l))
    /** The body's lines in sight in the window form. */
    private fun bodyIn(w: Wrapped, l: Layout): Int = w.body.size.coerceIn(1, maxLines(l))

    /** POP P5F (review item 8: "never wrap … what did not change"): a box's words wrapped ONCE — its body at its form's width
     *  ([bodyLines]) and an ask's rows ([askLines]; none in the silent form, which draws no rows) — and passed on to every
     *  measure and the paint of that one paint. */
    class Wrapped(val body: List<BodyLine>, val rows: List<List<String>>)
    fun wrapped(n: Notifications.Notice, l: Layout, silent: Boolean = false): Wrapped =
        Wrapped(bodyLines(n, l, silent), if (silent || !isAsk(n)) emptyList() else askLines(n, l))

    // ------------------------------------------------------------------ POP P5: an ask's rows
    private fun isAsk(n: Notifications.Notice) = n.ask != null && !n.emergency

    /** The most lines a box holds inside the content at [l], 4 px clear of each edge (an ask's rows are the one thing that grows it). */
    private fun boxLinesMax(l: Layout): Int = (l.content.h - 8 - srcH() - RULES - bodyPad(l)) / pitch()

    /** An ask's row lines in sight under its body (the pan): what the content leaves, at least one; the rest pan ([askTop]). */
    fun rowsCap(w: Wrapped, l: Layout): Int = maxOf(1, boxLinesMax(l) - bodyIn(w, l))

    /**
     * POP P5 (ruling 5: the notice box's own width; nothing is cut): an ask's rows' words, each row wrapped to its room — its
     * choices (a mark before each), the text row (its label, then the draft after it), and [DONE] last.
     */
    private fun askLines(n: Notifications.Notice, l: Layout): List<List<String>> {
        val ask = n.ask ?: return emptyList()
        val room = rowRoom(l)
        fun wrap(s: String, w: Int) = body.lines(listOf(Block.Text(s)), w).map { it.text }
        val card = if (n.doc != null) listOf(wrap(n.say ?: CARD, room)) else emptyList()    // POP P6b (ruling 5): the card's row first
        return card + ask.choices.map { wrap(it.label, room - BodyText.MARK_W) } +
            listOfNotNull(ask.text?.let { wrap(if (n.typed.isEmpty()) it else "$it: ${n.typed}", room) }) + listOf(listOf(DONE))
    }

    /** An ask's rows as [paint] draws them: [w]'s lines, the marks, Done dim until an answer can be given, the pan from [top]. */
    fun askRows(n: Notifications.Notice, w: Wrapped, selected: Int, top: Int): Rows {
        val ask = n.ask!!
        val lines = w.rows
        val marks = (if (n.doc != null) listOf(RowMark.NONE) else emptyList()) + ask.choices.map { c ->
            val on = c.id in n.picked
            if (ask.multi) (if (on) RowMark.CHECKED else RowMark.CHECK) else (if (on) RowMark.RADIOED else RowMark.RADIO)
        }
        return Rows(lines.map { it.first() }, selected, BooleanArray(lines.size) { it == lines.size - 1 && !answerable(n) }, lines, marks, top)
    }

    /**
     * The pan's top, in the rows' LINES (POP P5F, review item 1: nothing is cut), for the cursor on [selected]: [top] kept while
     * that row stays whole in the pan; a row taller than the pan is seen a pan at a time, the top inside it — each of its
     * hidden lines a stop of the cursor ([Notifications.moveCursor]), as the body's are ([BodyText.walk]). On the body: 0.
     */
    fun askTop(w: Wrapped, l: Layout, selected: Int, top: Int): Int {
        if (selected == BodyText.ON_BODY) return 0
        val (start, h) = askRowAt(w, selected)
        val cap = rowsCap(w, l)
        val t = if (h > cap) top.coerceIn(start, start + h - cap) else top.coerceIn(maxOf(0, start + h - cap), start)
        return minOf(t, maxOf(0, w.rows.sumOf { it.size } - cap))     // never past the last line: the pan stays full
    }

    /** Row [i]'s first line among the rows' lines, and its height in lines. */
    fun askRowAt(w: Wrapped, i: Int): Pair<Int, Int> = (0 until i).sumOf { w.rows[it].size } to w.rows[i].size
    fun ruleOffset(): Int = srcH()

    /** The window form's box of [lines] body lines and rows at [l], the face's padding ([bodyPad]) between its rules and the
     *  body: every notice's and ask's, and the boxes the engine's programs are laid out for. */
    fun windowBox(lines: Int, l: Layout): Rect {
        val h = srcH() + RULES + bodyPad(l) + lines * pitch()
        val m = l.notificationMax
        // CENTRED on its own height, the way the silent box two lines above
        // already is (review §30): the tallest box the bound holds is 104 —
        // three lines at 100 % on a face that inks 24 or less (the design's
        // own number) and on Clear Sans 17 with [PAD_TIGHT] — but a shorter
        // box (a one-liner, or the two lines a 115 % or 130 % face leaves room
        // for) hung from the design box's TOP edge and sat above the axis every
        // other surface shares
        return Rect(m.x, Geometry.snapY(l.content.y + l.content.h / 2 - h / 2), m.w, h)
    }

    /** The body lines in sight: the band's one, or the room's. With rows under them (D80 item 3) a box of more lines than the
     *  room is taller than [Layout.notificationMax] — inside the content at every height and font (`NoticeActionsTest`) —
     *  and its timer is the phone's steps (no program is laid out for its line count). */
    internal fun maxLinesFor(n: Notifications.Notice, l: Layout) = if (n.emergency) 1 else maxLines(l)

    /** P3b: what a row's words may take on the box at [l], and what [label] takes as [paint] draws it: the paint raises
     *  where the second passes the first, and `NoticeActionsTest` reads both on the real rasterizer. */
    fun rowRoom(l: Layout): Int = l.notificationMax.w - 28
    fun rowWidth(label: String): Int = text.measure(Draw.dynamic(text, label, fBody), fBody)

    /** P3b: the rows a box with actions draws under its body — their words ([Notifications.firstRow], then each action's label or its
     *  last answer), the cursor's row ([BodyText.ON_BODY]: on the body, none marked), and the rows that do not act now. */
    class Rows(val labels: List<String>, val selected: Int, val inert: BooleanArray,
               /** POP P5: each row's lines (an ask's wrap; one line a row otherwise), the marks before them, the first row in sight. */
               val lines: List<List<String>> = labels.map { listOf(it) }, val marks: List<RowMark> = emptyList(), val top: Int = 0)

    /** Wrapped against the box's fixed width — NOT fullRect, whose height
     *  depends on this count (that cycle was a real stack overflow, caught by
     *  the first selfcheck run).
     *
     *  ⚠ The width is per FORM (review 2026-09-03): the window box is 248 px,
     *  the silent one only [SILENT_W]. Wrapping the silent form to the window
     *  width ran its body up to 40 px past its own box — cut on the glass with
     *  no mark, and the part outside the damaged rect was ink in `composed`
     *  that nothing would ever send. */
    fun bodyLines(n: Notifications.Notice, l: Layout, silent: Boolean = false): List<BodyLine> =
        body.lines(listOfNotNull(n.say?.takeIf { n.ask == null }?.let { Block.Text(it) }, Block.Text(n.body)), bodyWidth(l, silent))

    private fun bodyWidth(l: Layout, silent: Boolean): Int =
        (if (silent) SILENT_W else l.notificationMax.w) - 16

    /** Paint [n]'s box at [box] (its rect at the unfurl's step: [boxRect]) over the content, as the policy's state says:
     *  [focused], its timer on the glasses ([engine]) or at [graceStep], its body at [scroll], [queued] behind it. */
    fun paint(g: Gray8, l: Layout, silent: Boolean, n: Notifications.Notice, box: Rect, focused: Boolean, engine: Boolean,
              graceStep: Int, scroll: Int, queued: Int, rows: Rows? = null, wrap: Wrapped = wrapped(n, l, silent)): Rect {
        g.fillRect(box, Level.BG)                        // the hole — level 0 is see-through
        val full = fullRect(n, l, silent, wrap)

        if (n.emergency) {
            for (yy in intArrayOf(full.y, full.y + 4, full.bottom - 6, full.bottom - 2)) {
                if (yy < box.bottom) g.fillRect(full.x, yy, full.w, 2, Level.HOT)
            }
            // the same grace, so the same timer (§4.5 rule 3): the outer top rule is its bar — dim, and lit at its
            // own level under the text column to the timer's share — until the band takes focus. No fade: level 15 is
            // spent here.
            if (!focused) {
                g.fillRect(full.x, full.y, full.w, 2, Level.MID)
                g.fillRect(full.x + BAND_INSET, full.y, barShare(full.w - 2 * BAND_INSET, focused, graceStep), 2, Level.HOT)
            }
            if (box.h >= 30) drawStr(g, full.x + 16, full.y + 12, "EMERGENCY ALERT", Level.HOT, fSmall)
            // FITTED: the band is 608 px and the body is external text — an
            // unbounded draw at fBig walks off the band into undamaged pixels
            // (review 2 2026-09-02, the same class as the source line below)
            if (box.h >= 56) Draw.fit(g, text, full.x + 16, full.y + 32,
                Draw.dynamic(text, n.body, fBig), Level.HOT, fBig, full.w - 32, Level.HOT)
            return box
        }

        // dim until focus (§4.5): the window form fades in with the timer ([graceInk]); the quiet forms never take
        // focus and have no timer — they keep the one dim level they always had
        val bright = if (focused) 1.0 else 0.6
        fun lv(base: Int) = when {
            silent -> (base * bright).toInt()
            focused || engine -> base
            else -> graceInk(base, graceStep)
        }
        val srcH = srcH()
        val pitch = pitch()
        val pad = bodyPad(l)
        val bodyY = full.y + srcH + 2 + above(pad)           // the body's first line, under the top rule and the padding above it
        // top rule + source line. In the window form before focus the rule is the timer's bar (2026-11-19): level 1,
        // and lit at [BAR_LIT] under the text column to the timer's share — one run a row more, no new mark; at focus
        // the rule as it always was, whole at its own level. Drawn once the box has grown past it (the unfurl's first frames are shorter: ink
        // outside the box is never sent)
        if (box.h >= srcH + 2) {
            if (silent || focused) g.fillRect(full.x, full.y + srcH, full.w, 2, lv(Level.DIM))
            else {
                g.fillRect(full.x, full.y + srcH, full.w, 2, Level.FAINT)
                g.fillRect(full.x + BAR_INSET, full.y + srcH, if (engine) full.w - 2 * BAR_INSET else barShare(full.w - 2 * BAR_INSET, focused, graceStep), 2, BAR_LIT)
            }
        }
        if (box.h >= 16) {
            // the source is a HANDLE and shares its line with the queue badge and the clock. POP P7w (D200's `DAMAGE · cla▸ +1`): the
            // badge stands beside the time at the right, the handle has the room left of them. POP P7wF (D249: a header never
            // raises): the first of [header]'s four forms that fits is drawn — the time gives way before the source is cut
            val tinyY = full.y + srcY(fTiny)
            val badge = if (queued > 0) "+$queued" else null
            val h = header(n.source, n.timeHHMM, badge, full)
            if (h.cut) Draw.fit(g, text, full.x + 8, full.y + srcY(fSmall), Draw.dynamic(text, h.words, fSmall), lv(Level.HEAD), fSmall, h.room, lv(Level.DIM))
            else drawStr(g, full.x + 8, full.y + srcY(fSmall), h.words, lv(Level.HEAD), fSmall)
            if (badge != null) drawStr(g, h.badgeX!!, tinyY, badge, lv(Level.DIM), fTiny)
            if (h.timeX != null) drawStr(g, h.timeX, tinyY, n.timeHHMM, lv(Level.DIM), fTiny)
        }
        val lines = wrap.body
        val visible = if (silent) 1 else maxLinesFor(n, l)
        // the silent box holds exactly ONE body line by height: when more
        // exist, reserve the continuation mark's own room so it can never
        // land on the tail of the text
        val markRoom = if (silent && lines.size > 1) 16 else 0
        val drawn = body.paint(g, full.x + 8, bodyY, full.w - 16 - markRoom, lines, scroll, visible, box.bottom, ::lv)
        // the SILENT form shows one line and has no scroll rule to advertise
        // the rest: mark the cut, never hide it (§2.4 r3 — the box is still in
        // the queue and shows in full on wake)
        if (silent && drawn > 0 && scroll + drawn < lines.size) {
            wm.damage.core.gfx.Icons.tri(g, full.right - 14, bodyY + (drawn - 1) * pitch + 5, 11, lv(Level.DIM))
        }
        // P3b: the rows under the body, on the body's pitch (the face's measured ink), inside the box's rect — its capture,
        // plane, dim and grace ink are theirs too. The menu's marks: the cursor's lead triangle and bright label, a row that
        // does not act now at the rest level. Nothing is cut: a label wider than its room raises
        if (rows != null) {
            val room = rowRoom(l)
            val first = lines.size.coerceIn(1, visible)          // the body's lines in sight, as [linesFor] counts them
            val rowsY = bodyY + first * pitch
            val cap = linesFor(n, l, wrap) - first               // the pan: the rows' lines in sight (all of them but an ask's)
            // POP P5F (review item 1): the pan's top is a LINE ([Rows.top]), so a row taller than the pan is seen a pan at a
            // time; a line outside it is out of sight, never cut off — the bars below say where more is
            var at = 0                                           // each line's index among the rows' lines
            for (i in rows.lines.indices) {
                val mark = rows.marks.getOrElse(i) { RowMark.NONE }
                val markW = if (mark == RowMark.NONE) 0 else BodyText.MARK_W
                for ((k, t) in rows.lines[i].withIndex()) {
                    val line = at++
                    if (line < rows.top || line >= rows.top + cap) continue
                    val y = rowsY + (line - rows.top) * pitch
                    if (y + pitch - 4 > box.bottom) continue      // the unfurl's shorter frames
                    val w = rowWidth(t) + markW
                    check(w <= room) { "the notice row \"$t\" is $w px wide, its room $room: a row is never cut" }
                    // the cursor's lead on the selected row's first line in sight (a tall row panned inside still shows it)
                    body.row(g, full.x, y, full.w, t, "", selected = i == rows.selected, enabled = !rows.inert[i], ink = ::lv, mark = mark,
                        cont = k > 0, lead = i == rows.selected && (k == 0 || line == rows.top))
                }
            }
            // rows out of sight are advertised, never hidden (the menu's marks)
            if (box.h >= full.h) {
                if (rows.top > 0) g.fillRect(full.x + full.w / 2 - 8, rowsY - 2, 16, 2, lv(Level.MID))
                if (rows.top + cap < at) g.fillRect(full.x + full.w / 2 - 8, full.bottom - 6, 16, 2, lv(Level.MID))
            }
        }
        // bottom rule carries scroll position within the message (§4.5). POP P7cF: its lit part inside the bar's inset, as the top
        // rule's timer is (build NT): it fades with the timer, and from the box's edge column every step's rect reached the edge,
        // where a nearer plane's band beside the box takes it to pixels (`two-planes`: 883–986 B a step for a three-line body at
        // Clear Sans 17, which shows two lines and this rule since P7c's pitch). The rule's FAINT ends stay at one level
        if (box.h >= full.h) {
            g.fillRect(full.x, full.bottom - 2, full.w, 2, Level.FAINT)
            BodyText.scrollRule(g, Rect(full.x + BAR_INSET, full.y, full.w - 2 * BAR_INSET, full.h), scroll, visible, lines.size, lv(Level.HEAD))
        }
        return box
    }

    /** POP P7wF: the header as [header] lays it out — its [words] in [room] px (cut to it with the mark where [cut]), the badge's x
     *  (null: no badge) and the time's (null: the time gave way). */
    data class Header(val words: String, val cut: Boolean, val room: Int, val badgeX: Int?, val timeX: Int?)

    /** POP P7wF (the lead's D249, in place of ruling 7's raise: a notice's header never raises). The forms in order; the first whose
     *  words fit the room left of what stands beside them is drawn:
     *  1. [source] whole (`DAMAGE · claude`), the [badge], the [time];
     *  2. its source alone (`claude`, [HANDLE] left out), the badge, the time;
     *  3. the source alone and the badge at the right — the time gives way;
     *  4. the source alone cut to its longest prefix with the mark ([Draw.fit]) and the badge — `DESIGN.md` §2.4 rule 3: the source
     *     is a handle and the cut is advertised (D249). Measured (`NoticeActionsTest`): only the silent form reaches it, at 130 %
     *     with a two-digit badge. After a wake only the box still up is drawn again, in the window form, where every source the
     *     product holds is whole; a box the silent drop took after its 5 s ([Notifications.dropSilent]) is not shown again on the
     *     glasses (POP P7G, D253 ruling 4: nothing built for it).
     *  In [box]: the words from 8 px in, the time 8 px in from the right, 6 px between the words, the badge and the time. */
    fun header(source: String, time: String, badge: String?, box: Rect): Header {
        fun w(s: String) = text.measure(Draw.dynamic(text, s, fSmall), fSmall)
        val x = box.x + 8
        val timeX = box.right - 8 - text.measure(time, fTiny)
        val badgeW = badge?.let { text.measure(it, fTiny) }
        val besideTime = badgeW?.let { timeX - 6 - it }                // forms 1 and 2: the badge left of the time
        val atRight = badgeW?.let { box.right - 8 - it }                // forms 3 and 4: the badge in the time's place
        val withTime = (besideTime ?: timeX) - 6 - x
        val without = (atRight?.let { it - 6 } ?: (box.right - 8)) - x
        val alone = source.removePrefix(HANDLE)
        return when {
            w(source) <= withTime -> Header(source, false, withTime, besideTime, timeX)
            w(alone) <= withTime -> Header(alone, false, withTime, besideTime, timeX)
            w(alone) <= without -> Header(alone, false, without, atRight, null)
            else -> Header(alone, true, without, atRight, null)
        }
    }

    /** The width of the bar's run [span] the timer has lit: [GRACE_STEPS] equal parts, each a multiple of 4 px. */
    fun barShare(span: Int, focused: Boolean, graceStep: Int): Int =
        if (focused) span else span * graceStep / Notifications.GRACE_STEPS / 4 * 4

    companion object {
        /** The silent/exclusive box's width (§1.5) — narrower than the window
         *  form's [Layout.notificationMax], which is why [bodyLines] must know
         *  which form it is wrapping for. */
        const val SILENT_W = 200

        /** The shell's own sources' handle before the source (`Shell`'s notices: `"DAMAGE · $source"`) — what [header] leaves out where
         *  the whole does not fit. */
        const val HANDLE = "DAMAGE · "

        /** POP P3b: the rows a box shows under its body — the first and [n]'s actions — or none (no action; the emergency band).
         *  POP P5: an ask's — its choices, its text row, Done. */
        fun rowsOf(n: Notifications.Notice): Int = when {
            n.emergency -> 0
            n.ask != null -> (if (n.doc != null) 1 else 0) + n.ask.choices.size + (if (n.ask.text != null) 1 else 0) + 1
            n.actions.isEmpty() -> 0
            else -> 1 + n.actions.size
        }

        /** POP P5: the last row of an ask. */
        const val DONE = "Done"
        /** POP P6b (ruling 5): an ask's first row where its record carries a document — it opens the card over the box. */
        const val CARD = "Open card"

        /** POP P5: whether [n]'s draft is an answer its ask takes (`Notices.RULE`'s check, kept here so Done is dim, not refused):
         *  on a multi-choice ask any ticks, none included; on another one choice, or typed text where it takes some. */
        fun answerable(n: Notifications.Notice): Boolean {
            val a = n.ask ?: return false
            return a.multi || n.picked.isNotEmpty() || (a.text != null && n.typed.isNotBlank())
        }
        /**
         * How far in from each end of its rule the bar runs: under the text column (the box's text is 8 px in, the
         * band's 16), so a step never changes the rule's ends. Measured (build NT, `NoticeTimerRenderTest`): with the
         * bar running from the box's edge, a step that changed the rule's first pixels — the first step, an input's
         * reset — reached, through the box's depth shift, cells the plane beside it owns; the compositor then refused
         * the box's strings as draws and sent its text as pixels (437 B for a one-line box where a step is 80).
         */
        const val BAR_INSET = 8
        /** A notice's two rules (the top one under the source band, the bottom one), 2 px each; [bodyPad] reads them. */
        const val RULES = 4
        /** The design's padding between the rules and the body: 6 above, 6 below. */
        const val PAD = 12
        /** Where it buys a body line ([bodyPad]): 2 above, 4 below. */
        const val PAD_TIGHT = 6
        /** The bar's lit part: the body's reading level, so it reads against the level-1 rule it fills — "make the
         *  focus timer more obvious" (the lead's look at the renders, 2026-11-19: the rule's own level 3 on 1 was too
         *  close). Not faded: the bar is the timer, not the box's ink. */
        val BAR_LIT = Level.BODY
        const val BAND_INSET = 16
        /** The window form's ink before focus: "from like 30% to 90% gradually as the timer goes" (his words). */
        const val ARRIVAL_PCT = 30
        const val LAST_PCT = 90

        /**
         * The ink of a mark whose focused level is [base] (a [Level] value) at grace step [step]: [ARRIVAL_PCT] % of
         * its level at arrival (step 0), rising evenly to [LAST_PCT] % at the last step before focus
         * ([GRACE_STEPS] − 1), rounded to the nearest of the 16 levels and never below level 1 — a mark that shows
         * at focus shows throughout. At focus the box draws its full levels. The table per element is
         * `DESIGN.md` §4.5's "The timer is visible" (pinned by `NoticeTimerTest`).
         */
        fun graceInk(base: Int, step: Int): Int {
            val lvl = (base + 8) / 17
            if (lvl == 0) return 0
            val span = Notifications.GRACE_STEPS - 1
            val pctSpan = ARRIVAL_PCT * span + (LAST_PCT - ARRIVAL_PCT) * step.coerceIn(0, span)   // percent × span
            return Level.of(maxOf(1, (2 * lvl * pctSpan + 100 * span) / (200 * span)))
        }
    }

    private fun drawStr(g: Gray8, x: Int, y: Int, s: String, lv: Int, f: FontSpec) {
        // notice text is external (SMS bodies, session tails): '?'-substitute
        // uncoverable glyphs — silent tofu on glass is the §Type failure
        // (review 2026-09-01 L1)
        text.draw(g, x / 4 * 4, y / 2 * 2, Draw.dynamic(text, s, f), f, lv)
    }
}
