package wm.damage.core.shell

import kotlinx.serialization.json.JsonObject
import wm.damage.core.app.Confirm
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.geom.Rect

/**
 * WHY the shell is focusing a window (`HOLDEM.md` §3, verdict 35): from the
 * switcher a window resumes where he left it; from Main it presents its root
 * list (Games: the Games List; Tmux: the list of sessions).
 *
 *  - [SWITCHER]  resume the level the window is on.
 *  - [MAIN]      go to the window's ROOT level (its chooser). Per-item state is
 *                KEPT — the entry point moves, the stored item state does not.
 *  - [DEEP_LINK] a hand-off or a notice tap: [DamageWindow.open] decides, and
 *                with no target the window stays where it is.
 *  - [RESTORE]   shell start-up. Resumes, like [SWITCHER].
 */
enum class ActivationSource { SWITCHER, MAIN, DEEP_LINK, RESTORE }

/**
 * What a window declares to the shell — DESIGN.md §4.6's contract table:
 * mode (via its current view), title, summary, icon, dirty, state blob, actions
 * (a LEVEL reached by wrapping, not a region), and what it NEEDS (§10.5).
 */
abstract class DamageWindow(val id: String, val name: String, val icon: IconKind) {

    /** The current level's view. A window may change mode per level (Reader:
     *  library list -> book document -> actions list). */
    abstract fun view(): WindowView

    /** Top-bar context: "what is inside this window right now" (§4.1). */
    open fun title(): String = ""

    /**
     * Main's dashboard line. MUST be cheap and side-effect-free — called for
     * every window on every Main render; never spawn work here (§4.6, G2CC's
     * hard-won preview()/view() split).
     */
    abstract fun summary(): Summary

    /** Wants attention: the top divider's ticks + switcher dirty tick (§4.1). */
    var dirty: Boolean = false

    /** The per-app typography override (Style.kt), SET BY THE
     *  SHELL from Settings → <app> → Font/Font size/Font style. Windows route
     *  EVERY FontSpec they measure or draw with through this — their local
     *  draw helpers are the natural chokepoint — so wrap and render always
     *  agree. Defaults to the identity (the app's own design). */
    var styleTransform: (wm.damage.core.text.FontSpec) -> wm.damage.core.text.FontSpec = { it }

    /** A rasterizer view through THIS window's live [styleTransform] — the
     *  one chokepoint a window routes its measuring and drawing through. */
    protected fun styledText(base: wm.damage.core.text.TextRasterizer): wm.damage.core.text.TextRasterizer =
        wm.damage.core.text.StyledText(base) { styleTransform(it) }

    /** What this window needs to be fully functional (§10.5). The shell marks
     *  it unavailable/stale in Main when a need is unmet, and says so. */
    open val needs: Set<Need> = emptySet()

    /** §2 per-app height (archive/REFINEMENT.md): the height mode this
     *  window prefers (e.g. 480 for Reader), or null to follow the global
     *  Size setting. Applied when the window takes FOCUS — commit, never a
     *  switcher preview (§4.3 rule 1) — at the cost of one keyframe. */
    open val preferredHeight: Int? get() = null

    /** Rows this window contributes to the Settings window under its own
     *  category (Settings is organized by category — Global,
     *  then one per app). Same contract as host rows: options cycle while
     *  adjusting, the choice is staged, [HostSetting.apply] runs on the tap
     *  that keeps it, on the shell loop. Return STABLE instances — the
     *  Settings window matches its staged row by identity. */
    open fun appSettings(): List<HostSetting> = emptyList()

    /** Full persistence (§9.1): EVERYTHING the user could see or was doing —
     *  mode, offsets, cursor, open level. The WM owns calling these. */
    abstract fun saveState(): JsonObject
    abstract fun restoreState(state: JsonObject)

    /**
     * Per-ITEM state records (EXPLOSION §16.4a): sub-key →
     * blob, saved individually as `window.<id>.<subKey>` in this device's
     * store. Sub-keys are stable item identifiers ("book.<id>"). The shell
     * removes any stored sub-key this map no longer contains (and that it
     * reported this session). Keep it cheap — called on every save.
     */
    open fun saveSubState(): Map<String, JsonObject> = emptyMap()

    /** One sub-record at restore (before the loop runs). An empty [state] is
     *  the removal mark an older build left in the store: treat it as removed. */
    open fun restoreSubState(subKey: String, state: JsonObject) {}

    /**
     * Deep link: open this window AT [target] — an
     * OPAQUE per-window string (Mail: a message id · Reader: "book:<id>").
     * Called on the shell loop, AFTER activation, on the COMMIT path only —
     * never for a switcher preview (§4.3 rule 1). The window synthesizes its
     * internal level path so back behaves as if navigated by hand. Return
     * false when unsupported or unresolvable (the item is gone): the shell
     * reports it loudly and the window stays at its root.
     */
    open fun open(target: String): Boolean = false

    /** Called once at shell start for EVERY registered window, before any
     *  restore — the services handle for background completions. */
    open fun onRegistered(ctx: ShellServices) {}

    /**
     * Lifecycle. Preview is a RENDER, never an ACTIVATION (§4.3 rule 1):
     * activate() runs ONLY on commit — never while the switcher previews.
     *
     * [from] carries the rule of `HOLDEM.md` §3:
     * **switcher = resume, Main = the window's root list.** A window with
     * more than one base function presents its chooser when entered from
     * MAIN and stays exactly where it was for every other source. The rule
     * changes the ENTRY POINT only — per-item state (a reading offset, a
     * running tournament, a queue) is never discarded, so navigating back
     * down lands where it was (§9.1 is not weakened).
     */
    open fun onActivate(ctx: ShellServices, from: ActivationSource) {}
    open fun onDeactivate() {}

    /**
     * §3 depth: extra plane regions this window wants INSIDE the content area,
     * as (rect, disparity) pairs. `HOLDEM.md` §9.2 is the first user — the
     * table sits at the content plane and **your hole cards come forward to
     * plane 0**, so your own hand reads as yours without lighting one extra
     * pixel.
     *
     * Called on the loop while this window is FOCUSED and no overlay owns the
     * depth story (the §4.3 wheel lesson: the switcher, the menu and the
     * keyboard each own it outright while open). Every rect must be grid-legal
     * and wholly inside [content]; disparity is snapped to the 4 px ladder. An
     * illegal region is refused LOUDLY and dropped — never silently clamped.
     */
    open fun contentPlanes(content: Rect): List<Pair<Rect, Int>> = emptyList()

    /**
     * The held lanes this window wants the glasses to animate now (`WindowLanes.kt`) —
     * rects inside [content] (the safe rect in the window's exclusive mode) it goes on painting while the glasses
     * draw them on their own clock, each inside one plane — or null. Called
     * on the loop at each pump while this window is in front (WINDOW mode focused, or exclusive), no overlay, list or
     * transition over it, and [ShellServices.lanesInForce]. Only Music implements it.
     */
    open fun lanes(content: Rect): LaneSpec? = null

    /** The shell layout changed (size mode / safe rect): re-derive any cached
     *  wraps — stale widths would overrun line rects (§2.2b, NO TRUNCATION). */
    open fun onLayoutChanged() {}

    /** Back one level inside the window; false = already at root (the shell
     *  then pops to Main). */
    open fun back(): Boolean = false

    /** How deep the user currently is inside this window (levels on the back
     *  stack) — feeds the bottom divider's depth segments (§4.6). */
    open fun levelDepth(): Int = 1

    /** The global content font scale changed (§4.2 Settings): re-derive any
     *  cached text layout, or overlong lines would clip — NO TRUNCATION. */
    open fun onFontScaleChanged(scale: Double) {}

    /**
     * §4.9 exclusive mode: paint the WHOLE panel ([safe] = the layout's safe
     * rect at the window's height) and return the rects that changed — one
     * per surface (the fid budget: a visualizer painted bar by bar is
     * silently skipped by the firmware). [full] asks for everything (entry,
     * a relayout); otherwise only what moved since the last call. The shell
     * calls this on the loop on every [ShellServices.requestRender] while
     * exclusive.
     */
    open fun paintExclusive(g: Gray8, safe: Rect, full: Boolean): List<Rect> = emptyList()

    /** Exclusive mode entered / left (the window pauses or resumes its own
     *  pacing, e.g. a visualizer's frame ticks). */
    open fun onExclusive(on: Boolean) {}

    /** A typed LINE arrived from a replica (phone strip, browser page,
     *  desktop preview — Transport.injectText). Return true if this window
     *  ACCEPTED it (staged behind its own confirm — text must never run
     *  without one); false lets the shell refuse loudly instead of a typed
     *  line vanishing (the G2CC F10 lesson: an invisible pending state
     *  ambushes later). Only the FOCUSED window is offered text. */
    open fun onTypedText(line: String): Boolean = false

    data class Summary(
        val line: String,
        val detail: String = "",
        val more: Boolean = false,          // draws the ▸ continuation mark
        val progress: Double? = null,       // coarse block bar when present
    )

    enum class Need { HOST, PHONE_APIS, BLE }
}

/** The three content modes declare who owns damage (§4.6). List and Document
 *  are WM-driven (nearly free); Canvas hands damage to the window. */
sealed interface WindowView {
    /** Fixed-cursor panning list — the lens is a WM primitive (§4.2/§4.6). */
    class ListView(
        val model: ListModel,
        val rowCount: () -> Int,
        /** Paint one row's content into [rect] (level pre-chosen by the kit). */
        val paintRow: (g: Gray8, index: Int, rect: Rect, dim: Boolean) -> Unit,
        /** Paint the lens band (2 lines) for the focused row. */
        val paintLens: (g: Gray8, rect: Rect, index: Int) -> Unit,
        /** Tap on the focused row. */
        val onCommit: (index: Int) -> Unit,
    ) : WindowView

    /** Endless-scroll document (mode 8 { mode 9 shift + mode 3 fill }). */
    class DocView(
        val model: DocModel,
        val lineCount: () -> Int,
        val lineHeight: Int,
        val paintLine: (g: Gray8, line: Int, rect: Rect) -> Unit,
        /** Tap descends to the window's actions level (§4.6). */
        val onTap: () -> Unit,
        /** Lines moved per ring notch — the window's setting (archive/REFINEMENT.md
         *  §3b: one line per notch is far too little in a book;
         *  coarse steps are the design because cost is ack-dominated). */
        val stepLines: () -> Int = { 1 },
        /** Firmware-style scroll acceleration:
         *  fast successive notches in one direction multiply the step. The
         *  ramp itself lives in the shell (Shell.docAccelFactor). */
        val accel: () -> Boolean = { false },
        /** Page staging (contract 2): the identity of the layout [paintLine]
         *  paints from — the same object for as long as every line's pixels stay the same, a new
         *  one after a relayout, a rescale or another document. With it the shell pre-renders the
         *  next and previous notch's lines as cached images and turns a notch into one draw; null
         *  (the default) stages nothing. */
        val contentKey: () -> Any? = { null },
        /** The notch toward the end that reaches it, or would pass it, calls this instead of moving — a
         *  document that ends in another view (Tmux's scrollback ends in the live pane). It changes the window's state;
         *  the shell composes after it. Null (the default): the document stops at its end. */
        val onPastEnd: (() -> Unit)? = null,
        /** [paintLine] paints this line as a picture — pixels no text or icon draw carries, so a strip of
         *  them is kilobytes. With `Slide fill` auto such a strip follows the translation that exposed it instead of riding in
         *  its flush, and the page moves at once. */
        val picture: (line: Int) -> Boolean = { false },
        /** The glasses may draw its notches (`FIRMWARE.md` §7.11 "A document"): at ladder stage 6 its lines are staged as
         *  text rows and bound as the list in front, a notch drawn by the glasses at once. False (the default): the phone
         *  draws every notch. */
        val local: Boolean = false,
        /** A line the glasses may stage: text, or a picture whose pixels [paintLine] paints (one PIECE of the line); a
         *  figure's frame or a failed decode's words is not. A document bound on the glasses stages a window of such lines
         *  only (`FIRMWARE.md` §8.9 "A document on text rows"). */
        val textLine: (line: Int) -> Boolean = { !picture(it) },
        /** Why the glasses do not draw its notches now, in the window's words (its lines are pictures; they change faster
         *  than a staging is worth), or null: said once per change in `liststage` at ladder stage 6, the phone drawing every
         *  notch as it does where [local] is false (`FIRMWARE.md` §7.11 "A document"). */
        val unbound: () -> String? = { null },
    ) : WindowView

    /** The window owns everything, including damage (Tmux's live grid is the
     *  first user). Input hooks are optional: a canvas without [onScroll] or
     *  [onTap] simply ignores that gesture, and double-tap stays the shell's
     *  back — the §1 grammar is not negotiable per window. */
    class CanvasView(
        val paint: (g: Gray8, rect: Rect) -> Unit,
        val onScroll: ((delta: Int) -> Unit)? = null,
        val onTap: (() -> Unit)? = null,
    ) : WindowView
}

class ListModel {
    var cursor: Int = 0
}

class DocModel {
    /** The top line as a list's cursor: the one model a document bound on the glasses is known and moved by
     *  (`FIRMWARE.md` §7.11 "A document"). */
    val lines = ListModel()
    var topLine: Int
        get() = lines.cursor
        set(v) { lines.cursor = v }
}

/** What the shell offers a window on activation. */
interface ShellServices {
    fun requestRender(window: DamageWindow)
    fun setOperation(op: String)

    /** True while this session can run held lanes ([DamageWindow.lanes]) — ladder stage 5
     *  on a bit-11 build, the 256 KiB session's slice, the cache count readable, a mirror that models the engine, and the
     *  lanes not off for the session. A window paints the look its lanes draw while it is; otherwise as below stage 5. */
    fun lanesInForce(): Boolean = false
    /** True while this session can hold a window's rows or document bound on the glasses — ladder stage 6's bound lists
     *  (`FIRMWARE.md` §8.9), the same check the shell makes before it offers a window's document. A window whose form differs
     *  there follows it at its next render (Tmux's live pane: a document only while it is true); read at a paint, on the loop. */
    fun boundListsInForce(): Boolean = false
    /** Stage S: the window in front's lanes are open on the glasses now (their cells held): read at a paint, on the loop. */
    fun lanesHeld(): Boolean = false
    /** How long a frame of [bytes] takes to show, by the transport's own running estimate (its floor and
     *  its time a KB) — what a repaint meant to land on a moment is sent ahead by. */
    fun flushMs(bytes: Int): Long = 70L
    /** Stage WF: a line of the journal about the window's lanes, said once a session. */
    fun laneSay(why: String) {}

    /** Raise an internal notification (§4.5):
     *  [thread] is the coalescing key (same source+thread replaces/merges),
     *  [appId] names the window a tap opens, [target] deep-links INTO it
     *  — tap = commit + activate + open(target).
     *  [answer]: the notice answers Adam's own gesture (a refused tap, a typed line
     *  nothing took, an open that failed). It is shown whatever Global `Notify · Damage` says — that row
     *  gates the WM's own courtesy events — and, naming no app, a tap on it only dismisses it. */
    fun notifyInternal(source: String, body: String, urgent: Boolean = false,
        appId: String? = null, thread: String = "", target: String? = null, answer: Boolean = false)

    /**
     * Floating context menu (a tap works like a right-click). Opens [spec]
     * at plane 0 over the focused window's content; scroll moves its cursor, tap commits (the
     * spec's onCommit runs after the menu closed), double-tap cancels. The
     * cursor opens on row 0 — put the primary action (Open) there and keep
     * irreversible rows off 0/1 (§1.7). LOOP-ONLY, WINDOW mode only.
     *
     * Returns whether the menu actually SHOWED: the shell refuses
     * outside WINDOW mode, under the switcher — and, when [owner] is given,
     * whenever [owner] is not the focused window (an ASYNC completion must
     * never open its menu over someone else's content). A false return is the
     * caller's cue to deliver the answer another way (a notice).
     */
    fun openMenu(spec: MenuSurface.Spec, owner: DamageWindow? = null): Boolean {
        wm.damage.core.util.Log.w("shell", "openMenu: not supported by this host")
        return false
    }

    /**
     * Open the card of the deck at [address] (`decks/<id>`) — fetched by its address as a notice's card is, and
     * opened through the one path a notice's tap takes, over [owner] while it is still in front; nothing is sent to the record. A
     * live ask opens its ask instead. [otherwise] runs (on the loop) where the PC reads no card there, or this host fetches none.
     * Returns words for the window to show while the card cannot come now (the PC out of reach, the panel dark), else null.
     */
    fun openCard(address: String, owner: DamageWindow? = null, otherwise: () -> Unit): String? { otherwise(); return null }

    /**
     * CONFIRM (`POPOVER.md` §4.3): ask [c] in the one confirm — its body whole, Cancel at rest, the act under it; asked
     * twice where [Confirm.double] says so ([ConfirmSpec]). [onAct] runs on the loop, once, after the box closed;
     * it acts on what it CAPTURED at this call and re-reads no target; what has gone by then is refused by the act's own
     * door, in words. Any other end of the box runs nothing (the journal says which). [openMenu]'s refusals, and its answer:
     * false where the box did not open — say it another way. A title or a label wider than the widest box raises.
     */
    fun openConfirm(c: Confirm, owner: DamageWindow? = null, onAct: () -> Unit): Boolean = openMenu(
        ConfirmSpec(c, again = { check(openMenu(it, owner)) { "'${c.title}' could not ask again: nothing done" } }, onAct = onAct), owner)

    /**
     * §4.8 the keyboard: open the ring-driven wireframe
     * keyboard over the focused window's content with [spec]'s prompt and
     * draft; `Enter` runs [KeyboardSurface.Spec.onCommit] AFTER the keyboard
     * closed, a cancel hands the draft back through `onCancel`. Same refusal
     * rules as [openMenu] (WINDOW mode, no wheel, no open menu, [owner] must
     * be focused); false = say it another way (a notice). LOOP-ONLY.
     */
    fun openKeyboard(spec: KeyboardSurface.Spec, owner: DamageWindow? = null): Boolean {
        wm.damage.core.util.Log.w("shell", "openKeyboard: not supported by this host")
        return false
    }

    /** The host's theme-icon source (the desktop theme's icons, for
     *  everything in DamageWM that uses icons), or null — callers
     *  fall back to the drawn set. */
    fun icons(): wm.damage.core.gfx.IconSource? = null

    /**
     * §4.9 EXCLUSIVE mode (MUSIC.md §8.3 — Music Mode is its
     * first user): the shell hands the WHOLE panel to [window], which paints
     * it through [DamageWindow.paintExclusive]; every ring input is
     * swallowed except double-tap, which exits back to the window (the
     * §1.5 silent-mode path generalized; the chord cannot fire, a long-press
     * never arms). Temporary notices still show, as in silent mode. LOOP-ONLY;
     * false = refused (not the focused window, or a host without the mode).
     */
    fun enterExclusive(window: DamageWindow): Boolean {
        wm.damage.core.util.Log.w("shell", "enterExclusive: not supported by this host")
        return false
    }

    /** Leave exclusive mode back to the window (LOOP-ONLY; a no-op outside it). */
    fun exitExclusive() {}

    /**
     * Window hand-off: focus window [id] — a full
     * COMMIT (recency, activation, notices marked read) — and, when [target]
     * is given, open it there via [DamageWindow.open]; an unresolvable target
     * is reported loudly and the window stays at its root. Pushes the back
     * stack, so double-tap returns to the caller. LOOP-ONLY: call from
     * gesture/commit handlers, or route through [runOnShell].
     * Returns false when no such window is registered.
     */
    fun openWindow(id: String, target: String? = null): Boolean

    /** Run [action] ON THE SHELL LOOP. Background work (IO, layout) computes
     *  off-loop, then applies its state mutations here — windows' view-facing
     *  fields are read by the loop every frame, and mutating them from an IO
     *  coroutine is a reader race. */
    fun runOnShell(action: () -> Unit)

    /** [runOnShell] for a push whose newest instance SUPERSEDES the older ones (a provider's
     *  snapshot, a state line, a playback tick, a restore's result).
     *  While no session is live the shell keeps only the latest action per
     *  [key] and runs the held ones when the next session is up. So a listener that keeps
     *  pushing through hours without glasses holds one closure per key, not one per push.
     *  A live session runs it at once, like [runOnShell]. Discrete events (an announcement, an
     *  alert) are NOT superseded by their successors and keep using [runOnShell]. Keys carry
     *  the window's id as a prefix ("tmux.frame"). */
    fun runOnShell(key: String, action: () -> Unit) = runOnShell(action)

    /** A glasses presenter's formatter for the PC record's notices that name its
     *  window [app] — what the box shows of a record's body (Torrents: the name fitted to its face, as its own raise
     *  did), run on the loop; null removes it. A host with no notice record ignores it. */
    fun noticeFormatter(app: String, format: ((wm.damage.core.app.NoticeRecord) -> String)?) {}

    /** `FIRMWARE.md` §8.9: the window whose player is Damage's own offers the beats of
     *  what plays — [offer] is asked on the loop once a pump, only while the Global row `Pulse` is on and may send (so what
     *  it asks for, it loads then alone), and answers null where nothing plays there (or the place stands still). null
     *  removes it. The shell owns the fit, the chain and the sending. */
    fun beatsFrom(offer: (() -> BeatsNow?)?) {}

    /** The current document content width in px (safe-rect relative, §2.2b) —
     *  windows must wrap against THIS, never a hardcoded 640-derived number. */
    fun docContentWidth(): Int

    /** The current content HEIGHT in px, same rule — a window positioning a
     *  DocView at its end (Tmux history's live edge) derives the visible-line
     *  count from this, never from a 480-derived constant. */
    fun docContentHeight(): Int
}

/**
 * How a window of the glasses asks before an act, [w] in front (null: Settings is, over one of its
 * rows): [c] (the core's `confirmOf` where there is one; null asks nothing and acts at once) in the one confirm. [act] holds
 * what it acts on from THIS call, so it means what the box said; nothing is asked again at the tap — what has gone by then the
 * provider refuses in its own words. False where the box did not open: the caller says so.
 */
fun ShellServices?.ask(w: DamageWindow?, c: Confirm?, act: () -> Unit): Boolean {
    if (c == null) { act(); return true }
    return this?.openConfirm(c, owner = w, onAct = act) == true
}

/**
 * CONFIRM's box (`POPOVER.md` §4.3): a form of MENU on the shell's one stack that carries the [confirm] it asks
 * — its title, its body whole, Cancel at rest, the act one notch away. A tap on the act runs `onAct`, once, after the box
 * closed; where [confirm] asks twice ([Confirm.double]) the first tap opens the [second] step through `again`, and a close
 * between the two forgets the first. Any other end of the box runs nothing. Opened by [ShellServices.openConfirm].
 */
class ConfirmSpec(val confirm: Confirm, val second: Boolean = false, again: (ConfirmSpec) -> Unit, onAct: () -> Unit) : MenuSurface.Spec(
    confirm.title, listOf(MenuSurface.Item(confirm.cancel), MenuSurface.Item(confirm.act)),
    onCommit = { i -> if (i == ACT) { if (confirm.double && !second) again(ConfirmSpec(confirm, true, again, onAct)) else onAct() } },
    body = listOf(Block.Text(if (second) "$SECOND\n${confirm.body}" else confirm.body))) {

    companion object {
        /** Cancel at rest (row 0), the act under it. */
        const val ACT = 1
        /** The line the second step opens its body with. */
        const val SECOND = "This cannot be undone."
    }
}
