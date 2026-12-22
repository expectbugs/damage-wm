package wm.damage.core.shell

import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import wm.damage.core.comp.CachedText
import wm.damage.core.comp.CanvasShift
import wm.damage.core.comp.GlyphAtlas
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.LinkState
import wm.damage.core.comp.Compositor
import wm.damage.core.comp.Journal
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.motion.PopupPrograms
import wm.damage.core.gfx.IconKind
import wm.damage.core.gfx.Level
import wm.damage.core.gfx.Pack
import wm.damage.core.gfx.Zl
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.Arm
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.Transport
import wm.damage.core.transport.atlasCapacity
import wm.damage.core.transport.floorMeasured
import wm.damage.core.transport.transferMeasured
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.TextureCache
import wm.damage.core.transport.draw2
import wm.damage.core.transport.bind
import wm.damage.core.transport.effects
import wm.damage.core.transport.pulse
import wm.damage.core.transport.transitionRegion
import wm.damage.core.transport.emblemBlock
import wm.damage.core.transport.TransportEvent
import wm.damage.core.util.Log
import wm.damage.core.util.SystemTime
import wm.damage.core.util.TimeBase
import wm.damage.core.wire.EvenHubMsg

/**
 * The window manager itself: input grammar (§1), the back stack, focus, the
 * surface stack (Main / windows / switcher / notifications / silent), the flush
 * pump, persistence, and error surfacing. One instance == one shell; it runs
 * identically on the desktop and inside the APK (§10.1).
 *
 * Threading: a single event loop (one coroutine on [scope]); everything enters
 * through [post] — including background completions, via
 * [ShellServices.runOnShell]. Compositor state is loop-confined; transport
 * completions arrive as messages. Scheduled UI transitions (grace periods,
 * idle ticks, the minute clock) are exactly that — scheduled UI state changes,
 * which NO TIMEOUTS explicitly permits; no operation is ever time-bounded.
 */
class Shell(
    internal val text: TextRasterizer,
    internal val transport: Transport,
    internal val persistence: Persistence,
    journalPath: Path?,
    internal val scope: CoroutineScope,
    /** Every time the shell reads (one clock a shell): the system's on the hosts, a stepped one in a test rig. */
    internal val time: TimeBase = SystemTime,
    internal val wallClock: () -> LocalClock = { systemClock() },
) {
    data class LocalClock(val hh: Int, val mm: Int, val hhmm: String, val amPm: String)

    // ------------------------------------------------------------------ state
    /** Read from the store at construction — both hosts load it before they build the shell, an
     *  unloaded store answers null and so the defaults — because the phone's error sink and `onUrgent` read
     *  `Phone notifications` between the construction and the first start. `startLocked` reads it again at every
     *  start, so an unreadable record is logged at ERROR twice (here, then there). Written on the loop and the start
     *  path, read from the host's threads: `@Volatile`. */
    @Volatile var settings: ShellSettings = ShellSettings.fromJson(persistence.get("shell.settings"))
        internal set
    var layout = Layout()
        internal set
    val comp = Compositor()
    internal val kit = ContentKit(comp)

    /** Chrome + Main + the shell overlays draw through the GLOBAL style
     *  (Style.kt; not a fixed system face): face swap for SYSTEM specs, the global scale, the global style
     *  force. Windows carry their own per-app transform instead. */
    internal val chromeText = wm.damage.core.text.StyledText(text) { spec -> chromeTransform().apply(spec) }
    private fun chromeTransform(): wm.damage.core.text.StyleTransform = wm.damage.core.text.StyleTransform(
        face = wm.damage.core.text.Faces.byLabel(settings.fontFace),
        systemOnly = true,
        scale = chromeScale(),
        bold = when (settings.fontStyle) { "bold" -> true; "regular", "italic" -> false; else -> null },
        italic = when (settings.fontStyle) { "italic" -> true; "regular", "bold" -> false; else -> null },
    )

    /**
     * The menu family's text — the chrome's ([chromeTransform]: Global `Font`, `Font style` and the scale as far
     * as the bars take it, as every other box), but for a card from Claude (a [DeckSpec] with `data`) measured or drawn
     * while its `Claude` category says otherwise ([claudeTransform]). Each row at "default" keeps the chrome's, so at the defaults a
     * card draws as every other box. Keyed on the spec the menu lays out ([MenuSurface.styled]: the one being fitted, else the
     * one open), so a card's fit is checked in the face it is drawn in.
     */
    private val menuText: wm.damage.core.text.TextRasterizer = wm.damage.core.text.StyledText(text) { spec ->
        ((menu.styled() as? DeckSpec)?.takeIf { it.data }?.let { claudeTransform() } ?: chromeTransform()).apply(spec)
    }

    /** The `Claude` category's style over the chrome's, row by row; null where every row is at "default". The face replaces the
     *  words' face only (a card's code stays in the mono face); a size is the content's ladder, not the bars' cap. */
    private fun claudeTransform(): wm.damage.core.text.StyleTransform? {
        val a = settings.appStyle(SettingsCore.CLAUDE)
        if (a.face == "default" && a.scale == 0.0 && a.style == "default") return null
        val c = chromeTransform()
        return c.copy(
            face = if (a.face == "default") c.face else wm.damage.core.text.Faces.byLabel(a.face),
            scale = if (a.scale == 0.0) c.scale else a.scale,
            bold = when (a.style) { "bold" -> true; "regular", "italic" -> false; else -> c.bold },
            italic = when (a.style) { "italic" -> true; "regular", "bold" -> false; else -> c.italic },
        )
    }

    /** The plane of the card from Claude while it is the open box — its category's `Depth`, or 0 (the focused box's, as
     *  every popover) at "default" and for any other box. Popups stand FORWARD (`DAILY.md`): a value is clamped
     *  forward of the content [contentD] it covers — at least one [PopoverStack.STEP] in front of it, never past the screen plane. */
    internal fun menuPlane(contentD: Int): Int = menu.current()?.takeIf { menu.open }?.let { boxPlane(it, contentD) } ?: 0

    /** The plane box [s] stands at while it is open, over content at [contentD] ([menuPlane]'s rule, for a box not yet open too). */
    private fun boxPlane(s: MenuSurface.Spec, contentD: Int): Int = (s as? DeckSpec)?.takeIf { it.data }
        ?.let { settings.appStyle(SettingsCore.CLAUDE).depth.takeIf { d -> d >= 0 } }
        ?.let { v -> minOf(v, maxOf(0, contentD - PopoverStack.STEP)) } ?: 0

    /**
     * What box [s]'s width reads (verdict 5) — a deck's cap, the `Popover width` row (the `Claude`
     * category's for a card from Claude, "global" its Global row; Global's for every other deck), and the disparity the box stands
     * at: its own plane. The width gives to that edge, never the depth. No stack step is reserved beneath
     * it — the menu's surface holds one box, and only a notice goes beneath one ([updatePlanes]).
     */
    private fun boxLimits(s: MenuSurface.Spec): MenuSurface.Limits {
        val cap = if ((s as? DeckSpec)?.data == true) settings.popoverWidthOf(SettingsCore.CLAUDE) else settings.popoverWidth
        return MenuSurface.Limits(cap, boxPlane(s, contentDepth()))
    }
    /**
     * The global font scale AS FAR AS THE BARS CAN TAKE IT.
     *
     * §4.2's scale ladder reaches 130 % and scales chrome too —
     * but §2.3's bars are a fixed 32 px and 28 px, and a chrome
     * line whose MEASURED ink is taller than its bar draws outside the only
     * rect that paint damages: at 130 % the title would run into the divider, and
     * at a reduced height the status line's descenders would land below the safe
     * rect where nothing ever repaints them. So the
     * chrome grows until its bar is full and then stops; CONTENT keeps the
     * full ladder. Measured against the real rasterizer and the chosen face,
     * cached per (face, scale).
     */
    private var chromeScaleKey: Pair<String, Double>? = null
    private var chromeScaleValue = 1.0
    private fun chromeScale(): Double {
        val key = settings.fontFace to settings.fontScale
        if (chromeScaleKey == key) return chromeScaleValue
        val face = wm.damage.core.text.Faces.byLabel(settings.fontFace) ?: Face.SYSTEM
        // the tallest chrome line is the 16 px title/status face; the shortest
        // bar is the status bar
        val room = Layout.STATUS_H
        var s = settings.fontScale
        while (s > CHROME_SCALE_FLOOR) {
            val px = maxOf(6, Math.round(16 * s).toInt())
            val m = text.metrics(FontSpec(face, px, bold = true))
            if (m.ascent + m.descent <= room) break
            s -= 0.05
        }
        // the step walk can undershoot by one step in floating point; the
        // chrome never renders below its design size
        chromeScaleKey = key
        chromeScaleValue = s.coerceIn(CHROME_SCALE_FLOOR, maxOf(CHROME_SCALE_FLOOR, settings.fontScale))
        return chromeScaleValue
    }

    internal val chrome = Chrome(chromeText, { iconSource })

    /**
     * The clock cell's width for the CURRENT chrome face, cached the way
     * [chromeScale] is. §2.3's 80 px is the floor and holds the
     * widest `h:mm` plus its AM/PM marker at 100 % exactly; a step up the
     * ladder needs more, and without it the time would run into the marker.
     */
    internal var clockWKey: Triple<String, Double, String>? = null
    private var clockWValue = Layout.CLOCK_W
    internal fun clockCellW(): Int {
        val key = Triple(settings.fontFace, settings.fontScale, settings.fontStyle)
        if (clockWKey == key) return clockWValue
        clockWValue = chrome.clockCellWidth()
        clockWKey = key
        return clockWValue
    }

    /** The status cell's width for the CURRENT chrome face, cached the way the
     *  clock cell's is: the widest state word beside the widest input echo
     *  (`Chrome.statusCellWidth`). */
    internal var statusWKey: Triple<String, Double, String>? = null
    private var statusWValue = Layout.STATUS_W
    internal fun statusCellW(): Int {
        val key = Triple(settings.fontFace, settings.fontScale, settings.fontStyle)
        if (statusWKey == key) return statusWValue
        statusWValue = chrome.statusCellWidth()
        statusWKey = key
        return statusWValue
    }

    /** Silent-mode paint plumbing (§1.5 sizes): the "small" size
     *  is the title bar clock's own text at its own cell, drawn by chrome. */
    internal fun silentSmallPainter(c: LocalClock): (wm.damage.core.gfx.Gray8, wm.damage.core.geom.Rect) -> Unit =
        { g, r -> chrome.paintClockText(g, r, c.hhmm, c.amPm) }
    internal val journal = Journal(journalPath, time::millis)

    /** A fact for this host's journal from outside the loop — the keeper's
     *  transitions (a start that fails before its `build` note, a link
     *  end, the pacing between attempts, the reason each carried). The
     *  journal reopens on write, so a stopped shell's keeper still lands. */
    fun journalNote(kind: String, detail: String) = journal.note(kind, detail)
    val notifications = Notifications(chromeText).also { n -> n.arrivalFor = { noticeArrival(it) } }
    internal val switcher = Switcher(chromeText, { iconSource })
    val menu: MenuSurface = MenuSurface(menuText).also { m -> m.limits = { s -> boxLimits(s) } }         // read by the checks of its geometry and words (`ConfirmBoxTest`); the loop's own
    /** §4.8 the keyboard — routed like the menu while open. */
    internal val keyboard = KeyboardSurface(chromeText)
    /** The one modal stack, read once per decision (`Popover.kt`). */
    internal val stack = PopoverStack(menu, keyboard, notifications) { switcher.open }

    /** The host's theme-icon source — set before start; every
     *  icon call site falls back to the drawn set when null or on a miss. */
    @Volatile var iconSource: wm.damage.core.gfx.IconSource? = null

    /** Test/introspection: is the floating context menu open, and whose? */
    val menuIsOpen: Boolean get() = menu.open
    /** Test: the dim in force behind the menu (`MenuSurface.dim`), null with none. Loop-only. */
    internal fun menuDimForTest(): Rect? = menu.dim
    /** The status cell's word as last derived (`Status.kt`: "ok", "ERROR …", "DIVERGE …") — tests, status lines and the
     *  health view (any thread). */
    val statusLine: String get() = statusWord
    val switcherIsOpen: Boolean get() = switcher.open
    /** How many rows the wheel is showing — a harness reads it so a pin that
     *  needs a real spin cannot silently run against a one-entry drum. */
    val switcherEntryCount: Int get() = switcher.entryCount
    val menuTitle: String? get() = menu.current()?.title

    /** The open menu's row labels, and where its cursor rests — test/harness
     *  reach so a script can select a row BY NAME instead of counting notches
     *  (a count goes wrong, without a word, when a row is added). */
    val menuLabels: List<String> get() = menu.current()?.items?.map { it.label } ?: emptyList()
    /** The labels of the menu rows that can actually DO something — a harness
     *  asking "does this row work" must not have to read pixels. */
    val menuEnabled: List<String> get() =
        menu.current()?.items?.filter { it.enabled }?.map { it.label } ?: emptyList()
    /** The open menu's DETAIL column — a row's warning often lives here rather
     *  than in its label (the Games refill confirm). */
    val menuDetails: List<String> get() = menu.current()?.items?.map { it.detail } ?: emptyList()
    val menuCursor: Int get() = menu.cursor
    /** The open deck's blocks as words, a rule's empty; none with no deck open. */
    val deckWords: List<String> get() = (menu.current() as? DeckSpec)?.body?.map { it.words() } ?: emptyList()
    /** The open confirm — what it asks and which step — null with none, or a menu, open. */
    val menuConfirm: ConfirmSpec? get() = menu.current() as? ConfirmSpec
    val keyboardIsOpen: Boolean get() = keyboard.open
    val keyboardTitle: String? get() = keyboard.current()?.title
    fun keyboardDraft(): String = keyboard.draft

    /** An async icon resolve completed: repaint so the theme bitmap replaces
     *  the drawn fallback (posted by the host's IconSource hook). */
    fun requestRepaint() {
        post(Msg.Run {
            chrome.invalidate()
            chromeDirty = true
            if (mode == Mode.EXCLUSIVE) paintExclusiveDelta()     // the window decides what an icon changed
            else if (mode != Mode.SILENT) composeContent()
        })
    }

    internal val windows = ArrayList<DamageWindow>()
    internal val recency = ArrayList<DamageWindow>()          // most recent first
    internal lateinit var settingsWindow: SettingsWindow
    internal val main = MainSurface(chromeText, { mainRows() }, { commitWindow(it, ActivationSource.MAIN) }, { settings.presence }, { iconSource })

    /** EXCLUSIVE (§4.9 — Music Mode): the focused window paints the
     *  whole panel; input is swallowed except double-tap (silent's path). */
    internal enum class Mode { MAIN, WINDOW, SILENT, EXCLUSIVE }
    /** The two quiet modes share the notification form and the input law. */
    internal val quiet: Boolean get() = mode == Mode.SILENT || mode == Mode.EXCLUSIVE
    internal var mode = Mode.MAIN
    internal var current: DamageWindow? = null

    internal var slides: List<Slide> = emptyList()

    internal var inputEcho = ""
    private var opText = "idle"
    /** The status cell's STATE (`Status.kt`): derived on every pump from
     *  conditions that each have their own lifecycle ([refreshStatusWord]) — there is no status
     *  string to set, so nothing to clear and no exit that can clear another state's word. */
    @Volatile internal var statusWord = ShellState.OK.word
    /** One notice per fault class per episode ([raiseFault]); cleared at every session start.
     *  [faultQuietMs] is the quiet period that closes an episode — a pacing knob, like [silentPacingMs]. */
    @Volatile var faultQuietMs = FaultEpisodes.QUIET_MS
    internal val faults = FaultEpisodes { faultQuietMs }
    internal var faultCloseGen = 0
    /** The atlas check found DRAW2 not in force on the glasses while the link state says it is:
     *  the compositor emits v1 shapes until the next session start. Loop-only. */
    internal var v2RefusedThisSession = false
    /** Stamps the minute/idle maintenance loops to ONE shell session. The
     *  keeper stops and restarts this shell all day (WiFi edges, handovers);
     *  a loop that only checked `running` would come back from its sleep to
     *  find the NEXT session running and keep going — every restart added a
     *  loop, accumulating wakeups forever on the all-day driver. A stale
     *  generation exits instead. Bumped at a start's first lines (with `running`), so the loops of
     *  the session before stop through a start in progress; also the identity [requestRebuild]'s coroutine
     *  carries. Written on the start path under `lifecycle`; read by the loops and that coroutine. */
    @Volatile internal var tickGen = 0
    internal var restGen = 0
    internal var graceGen = 0
    /** The notice's next timer step, while one is owed ([armGraceStep]); null when none is — cleared by the step's
     *  handling and by every stop ([stopGrace]). Loop-confined. */
    internal var graceJob: kotlinx.coroutines.Job? = null
    /** When the running grace started (`time.nanos()`): step k is due k × 250 ms after it, so a loop that is late
     *  for one step does not push the rest back. */
    internal var graceT0Ns = 0L
    internal var silentDismissGen = 0
    /** §1.3 chord (long-press OFF): event 9 arms this wall-clock instant,
     *  event 10 refreshes it, a double-tap inside [chordWindowMs] opens the
     *  switcher; 0 = not armed. */
    internal var chordArmedAtMs = 0L
    /** The chord's sequence window — a §4.5-grace-style UI timing, not a
     *  deadline on any wait. */
    internal val chordWindowMs = 800L
    internal var saveGen = 0
    internal var previewPainted: String? = null
    @Volatile internal var running = false
    @Volatile private var loopLaunched = false
    /** The running session's loop, joined by [stopLocked] after its `done` so that a stop
     *  returns only once the loop's drain has run. Written at the launch and read and cleared by the
     *  stop, both under [lifecycle]. */
    private var loopJob: kotlinx.coroutines.Job? = null
    private var collectorLaunched = false

    /** The link cell's tag — the worst health line's, set by the phone's `PhoneHealth` on a change only; its
     *  age is composed at each chrome build ([HostTag.text]), so it moves with the clock cell's minute. */
    @Volatile var hostTag: HostTag = HostTag.NONE

    /** The host's build, as the journal records it at every session start:
     *  the APK's version or the desktop's git stamp — a journal read
     *  a week later says which tree wrote it. Set by the host before start. */
    @Volatile var buildTag: String = ""

    /** Rows the host appends to Settings (the display target); set before start. */
    @Volatile var hostSettings: List<HostSetting> = emptyList()

    /** Settings categories the HOST supplies for a feature that has no window yet — the
     *  phone's "Bastion" (the bus alert watcher, `bastion/BastionRows.kt`). Set before start. Listed after the
     *  windows' categories unless a registered window has the same name (case-insensitive): the window wins, so a
     *  Bastion window built later returns the same rows and nothing migrates ([settingsApps]). Each category's
     *  rows must be ONE stable list: Settings matches a staged row by identity. */
    @Volatile var hostCategories: List<Pair<String, List<HostSetting>>> = emptyList()

    /** §9.3: the phone is the out-of-band error channel — urgent internal
     *  notices also fire this hook (the APK raises a real phone notification). */
    @Volatile var onUrgent: ((source: String, body: String) -> Unit)? = null

    /** `DESIGN.md` §9.3: the host's own alert path for the low-battery
     *  latch — `(true, pct)` when the latch closes (below 20 %, not charging, once per discharge),
     *  `(false, pct)` when it opens again (the host withdraws what it showed). NOT [onUrgent]: it is not
     *  behind Global `Phone notifications`, and it needs no link and no session. Null = this host has no
     *  such path (the PC). Called on the shell's loop, or on the thread that delivers a transport event
     *  while no session runs — the hook must be safe on either; a throw is logged and journaled. It answers
     *  whether the host SHOWED it: a phone with Damage's notifications or the
     *  channel off shows nothing and says no error, and the `lowbatt` note then does not claim the phone.
     *  The answer to `(false, pct)` is not read. */
    @Volatile var onGlassesBattery: ((low: Boolean, pct: Int) -> Boolean)? = null
    internal val batteryLatch = BatteryLatch()
    /** A glasses battery reading was handled by THIS session's loop: the
     *  reading held while no session ran is posted behind whatever the start itself queued, so once a
     *  live reading has been handled the held one is the older of the two and is dropped. Loop-only;
     *  reset on the start path before the loop launches, like the session flags beside `glassesSilent`. */
    internal var batterySeenThisSession = false

    internal val inflightFlushes = HashMap<Long, Compositor.Assembled>()
    internal var flushFailStreak = 0
    internal var chromeDirty = true
    internal var chromeIdleFlush = false
    /** The [flushesSubmitted] number of the latest flush that carried an idle tick's chrome, set where that flush is counted
     *  (loop-only). */
    internal var idleChromeFlush = -1L
    internal val msgs = Channel<Msg>(Channel.UNLIMITED)
    internal val queued = java.util.concurrent.atomic.AtomicInteger(0)

    internal sealed class Msg {
        data class In(val type: Int, val source: Int) : Msg()
        data class Trans(val ev: TransportEvent) : Msg()
        object MinuteTick : Msg()
        object IdleTick : Msg()
        data class RestTick(val gen: Int) : Msg()
        data class GraceTick(val gen: Int) : Msg()
        data class SilentTick(val gen: Int) : Msg()
        data class SaveTick(val gen: Int) : Msg()
        data class Notice(val n: Notifications.Notice) : Msg()
        data class Invalidate(val windowId: String) : Msg()
        /** [dropped] runs INSTEAD of [action] when the message reaches a
         *  stopped loop: a caller awaiting an answer must get one either way,
         *  or it waits for ever (`sampleIdle`'s own hazard). */
        data class Run(val dropped: (() -> Unit)? = null,
            /** Where it was posted from, for the `slow` note ("" untagged). */
            val tag: String = "", val action: () -> Unit) : Msg()
        data class Shutdown(val done: CompletableDeferred<Unit>) : Msg()
        object Pump : Msg()
    }

    /**
     * A notice from a HOST feature that has a Settings category ([hostCategories]) but no
     * window — the phone's bus alert watcher (`bastion/AlertDelivery.kt`, `bastion/HomeWatch.kt`). That category's
     * own rows gated it before it got here, and [gatedBy] names the category, so Global `Notify · Damage` does not
     * gate it ([noticeAllowed]). It names no app: a tap only dismisses it. Never the host's urgent hook. Safe from
     * any thread (posted to the loop). A `Shell` member, not a [ShellServices] one, so the windows' contract and
     * its test fakes keep their shape.
     */
    fun notifyFromHost(source: String, body: String, thread: String, gatedBy: String,
                       actions: List<Notifications.HostAction> = emptyList()) {
        val c = wallClock()
        post(Msg.Notice(Notifications.Notice("DAMAGE · $source", thread.ifEmpty { source }, body, c.hhmm,
            emergency = false, gatedBy = gatedBy, actions = actions)))
    }

    /**
     * The host's ONE door for its notices' actions ([Notifications.HostAction]) — on the phone
     * `bastion/AlertAckDoor`, the alerts' Acknowledge through `RemoteBastion.ack`, the same `ack {id, episode}` the
     * phone's notification button sends. Set by the host builder before the first start; null (a tool, a test, the PC's
     * shell) leaves a tap on an action row saying so on the row, nothing sent.
     */
    @Volatile var noticeActions: NoticeActionDoor? = null

    /** The door of [noticeActions]. */
    fun interface NoticeActionDoor {
        /** Start [a] of [n]. Called on the loop and never blocks it: the act runs elsewhere and calls [answer] once, from
         *  any thread, with whether it was done and the few words its row shows in place of its label. */
        fun start(n: Notifications.Notice, a: Notifications.HostAction, answer: (done: Boolean, words: String) -> Unit)
    }

    /**
     * `CONTRACT.md` §7: the host's notice mirror (`app/NoticeMirror.kt`), set by the
     * host builder before the first start; null (a tool, a test, a host with no record) leaves every notice as it was.
     * Reading effects go to it from input only: [dismissNotice], the tap-through, an activation from input
     * ([activated]); never from Silent Mode's drop, a requeue or an abandoned furl.
     */
    @Volatile var noticeInput: wm.damage.core.app.NoticeInput? = null

    /** The record's settings moved — read on the loop ([settingsFromRecord]); held, the latest, while no session
     *  runs (a keyed push), and run again at the next start. */
    private val settingsListener = object : wm.damage.core.app.SourceListener {
        override fun changed(state: wm.damage.core.app.WindowState, keys: Set<String>) =
            services.runOnShell("settings:record") { settingsFromRecord() }
    }

    /**
     * Settings' values on the PC's record — on the PC its own record, on the phone
     * the working copy. Set by the host builder before the first start, and to null at its stack's stop (the source
     * outlives the stack on the PC). Null (a tool, a test, `--snapshot`'s own shells without one): the local store
     * alone. With it: the start shows the local copy, then the record's values once the source has heard
     * Settings; [applySettings] sends one op per changed item; a record change made elsewhere is applied here.
     */
    @Volatile var settingsSource: wm.damage.core.app.WindowSource? = null
        set(v) {
            field?.removeListener(settingsListener)
            field = v
            v?.addListener(settingsListener)
        }

    /** Per record item, the values this shell wrote and has not yet seen come back, oldest first — an older
     *  write's change that arrives after a newer write is never read as the record moving (a fast adjust is never
     *  stepped back). Games' guard (`GamesGlasses.echo`). On the loop only. */
    internal val settingsInflight = HashMap<String, ArrayDeque<kotlinx.serialization.json.JsonElement>>()

    /** Settings applied because the record moved (a test reads it: an echo of this shell's own write is never
     *  one). */
    @Volatile internal var settingsFromRecordCount = 0
        internal set

    /** The presenters' formatters by window ([ShellServices.noticeFormatter]). */
    private val noticeFormatters = java.util.concurrent.ConcurrentHashMap<String, (wm.damage.core.app.NoticeRecord) -> String>()

    /** What the mirror hands this shell. Each goes to the loop under the notice's own key: while no session
     *  runs the latest per notice is held (a withdraw after a pop of the same occurrence leaves nothing to show; a
     *  newer occurrence replaces the older), exactly as keyed pushes are held ([windowsLive]). */
    val noticeSink: wm.damage.core.app.NoticeSink = object : wm.damage.core.app.NoticeSink {
        override fun pop(rec: wm.damage.core.app.NoticeRecord) = noticeFromRecord(rec)
        override fun withdraw(ref: wm.damage.core.app.NoticeRef, queuedOnly: Boolean) = withdrawNotice(ref, queuedOnly)
        // his answer not taken — one answer notice, in words, where he gave it
        override fun refused(ref: wm.damage.core.app.NoticeRef, why: String) = services.runOnShell("notice:refused") {
            services.notifyInternal(ref.id.substringBefore(':'), "your answer was not taken — $why", answer = true)
        }
    }

    /** Where this host fetches the deck cards its notices name; null: none here (a tap says so). */
    @Volatile var deckFetch: wm.damage.core.app.DeckFetch? = null

    /** A card that landed for [address] — read off the loop, then kept with every box that names it; a box that said
     *  why it could not open says nothing any more. Safe from any thread. */
    val deckSink: wm.damage.core.app.DeckFetch.Sink = object : wm.damage.core.app.DeckFetch.Sink {
      override fun notGot(address: String, why: String) = services.runOnShell("deck:$address") {
        // a file in Files' `Claude` location that the PC reads as no card opens as text, with no refusal box
        val f = filesCard?.takeIf { it.address == address } ?: return@runOnShell
        filesCard = null
        lateBusy(f)?.let { busy -> journal.note("deck", "$address is no card the PC reads ($why), told while $busy: the file is not opened as text"); return@runOnShell }
        Log.i("shell", "$address is no card the PC reads ($why): Files opens the file as text")
        f.otherwise()
      }
      override fun got(address: String, desc: kotlinx.serialization.json.JsonObject) {
        if (desc.containsKey("picture")) return deckPicture(address, desc)
        val doc = try { DeckDoc.of(desc) } catch (e: IllegalArgumentException) {
            Log.e("shell", "the card $address does not read (${e.message}): its box says so at a tap")
            null
        }
        services.runOnShell("deck:$address") {
            filesCard?.takeIf { it.address == address }?.let { f -> filesCard = null; openFilesCard(f, desc, doc) }
            var repaint = false
            for (n in listOfNotNull(notifications.current) + notifications.queued()) {
                if (n.doc != address || n.deck != null) continue
                if (doc == null) { n.say = "The card from the PC does not read on this build"; repaint = repaint || n === notifications.current; continue }
                n.deck = doc
                if (n.say != null) { n.say = null; repaint = repaint || n === notifications.current }
            }
            // a kept card's pictures are fetched at once, by address, as the card was — the card opens on its text either way
            if (doc != null && (listOfNotNull(notifications.current) + notifications.queued()).any { it.deck === doc })
                for (b in doc.blocks) if (b is Block.Image && b.w > 0) deckFetch?.want(b.ref)
            if (repaint && notifications.active && !notifications.furlingOut) composeContent()   // its height may change
        }
      }
    }

    /** Files' open of a deck's file in its `Claude` location, waiting for the card: one at a time (a later
     *  open replaces it), cleared when the card lands or the PC refuses it; loop only. */
    private class FilesCard(val address: String, val owner: DamageWindow?, val otherwise: () -> Unit)
    private var filesCard: FilesCard? = null

    /** A card from Files that landed while he had something else up — kept, so his next open of that file shows
     *  it at once; one, the latest; loop only. */
    private class LandedCard(val address: String, val desc: kotlinx.serialization.json.JsonObject, val doc: DeckDoc)
    private var keptCard: LandedCard? = null

    /** Why a card from Files that lands now would replace what he opened since — a box, the
     *  keyboard, the wheel or a notice in focus up, or the window that asked no longer in front — else null. Loop only. */
    private fun lateBusy(f: FilesCard): String? {
        val top = stack.top()
        return when {
            top != null && (top != PopoverKind.NOTICE || notifications.focused) -> "a ${top.name.lowercase()} is up"
            f.owner != null && (mode != Mode.WINDOW || current !== f.owner) -> "${f.owner.id} is not in front"
            else -> null
        }
    }

    /**
     * The card Files asked for has landed. An ask that is still live opens its ask (the record's box, popped again
     * with every live ask — the shell shows a box it holds once); any other opens as the CARD through [cardSpec], the one path a
     * notice's tap takes, and sends nothing to the record (that occurrence is over): an ended one says how it ended in a last line.
     * A description that does not read as a card opens the file as text. On the dark panel nothing opens (said in the journal).
     */
    private fun openFilesCard(f: FilesCard, desc: kotlinx.serialization.json.JsonObject, doc: DeckDoc?) {
        if (sleep != null) { Log.i("shell", "the card ${f.address} landed on the dark panel: nothing opens"); return }
        val ending = desc["ending"] as? kotlinx.serialization.json.JsonObject
        val state = (desc["state"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val ask = (desc["kind"] as? kotlinx.serialization.json.JsonPrimitive)?.content == wm.damage.core.app.Notices.ASK
        var last = ending?.let { endingLine(it) }
        if (ask && ending == null && (state == wm.damage.core.app.Notices.RAISED || state == wm.damage.core.app.Notices.READ)) {
            // an ask Quiet hours hold is popped by no mirror until they end — its card says so instead
            val held = (desc["heldUntil"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
                ?.takeIf { it > time.millis() }
            val input = noticeInput
            if (held != null) last = "Asked; Quiet hours hold it until ${recordWhen(held)}"
            else if (input != null) { input.reshowAsks(); return }
        }
        // a late card never replaces what he opened since — kept for his next open of the file
        lateBusy(f)?.let { busy ->
            if (doc != null) keptCard = LandedCard(f.address, desc, doc)
            journal.note("deck", "the card ${f.address} landed while $busy: not opened" + if (doc != null) ", kept for his next open of the file" else "")
            return
        }
        if (doc == null) return f.otherwise()
        val card = if (last == null) doc else DeckDoc(doc.title, doc.blocks + Block.Text(last))
        if (!services.openMenu(cardSpec(card), f.owner)) Log.i("shell", "the card ${f.address} did not open: its window is not in front")
    }

    /** How a deck's occurrence ended, in words — the card's last line when Files opens it again. */
    private fun endingLine(e: kotlinx.serialization.json.JsonObject): String {
        fun str(k: String) = (e[k] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val labels = (e["labels"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
        val text = ((e["answer"] as? kotlinx.serialization.json.JsonObject)?.get("text") as? kotlinx.serialization.json.JsonPrimitive)?.content
        val at = (e["at"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()?.let { " · ${recordWhen(it)}" } ?: ""
        return when (str("state")) {
            wm.damage.core.app.Notices.ANSWERED -> "Answered: " + (labels + listOfNotNull(text?.let { "\"$it\"" })).joinToString(", ").ifEmpty { "nothing chosen" } + at
            wm.damage.core.app.Notices.OPENED -> "Opened on the glasses$at"
            wm.damage.core.app.Notices.DISMISSED -> "Dismissed without an answer$at"
            wm.damage.core.app.Notices.WITHDRAWN -> "Withdrawn$at"
            wm.damage.core.app.Decks.SUPERSEDED -> "Replaced by a newer deck on its thread$at"
            else -> "Ended (${str("state")})$at"
        }
    }

    /** A card's picture that landed for [address] — read off the loop, then kept with every place that
     *  names it (the waiting boxes' cards and the open card); the open card draws it a line a flush (the pump). */
    private fun deckPicture(address: String, desc: kotlinx.serialization.json.JsonObject) {
        val px = try { wm.damage.core.windows.feed.Strips.unpack(wm.damage.core.app.Decks.pictureOf(desc)) } catch (e: Exception) {
            Log.e("shell", "the picture $address does not read (${e::class.simpleName}: ${e.message}): its place says so")
            null
        }
        services.runOnShell("picture:$address") {
            val open = (menu.current() as? DeckSpec)?.body.orEmpty()
            var said = false
            for (b in (listOfNotNull(notifications.current) + notifications.queued()).flatMap { it.deck?.blocks.orEmpty() } + open) {
                if (b !is Block.Image || b.ref != address || b.pixels != null) continue
                if (px != null && px.w == b.w && px.h == b.h) b.pixels = px
                else { b.say = Block.Image.UNREAD; said = said || b in open }
            }
            if (said && menu.open) paintMenu()
        }
    }

    /** What a picture's place says at the card's open while its pixels are not here — and the picture asked for again. */
    internal fun pictureWords(b: Block.Image): String {
        if (b.w == 0) return Block.Image.NONE
        if (b.say == Block.Image.UNREAD) return b.say
        return when (deckFetch?.look(b.ref)) {
            null -> Block.Image.NO_FETCH
            wm.damage.core.app.DeckFetch.Look.ON_ITS_WAY -> Block.Image.ON_ITS_WAY
            wm.damage.core.app.DeckFetch.Look.AWAY -> Block.Image.AWAY
            wm.damage.core.app.DeckFetch.Look.FAILED -> Block.Image.FAILED
            wm.damage.core.app.DeckFetch.Look.GONE -> Block.Image.GONE
        }
    }

    /** A picture line of the open card is still to land (read by the harnesses' quiescence alone). */
    @Volatile internal var pictureOwed = false

    /** A record of the PC's notice record, shown as the box its app's own raise showed: the source and thread
     *  as a raise has them (`DAMAGE · <source>`, the thread after `<source>:`), the body through the app's presenter formatter
     *  when one is registered, the time its raise formatted on this device. Safe from any thread. */
    fun noticeFromRecord(rec: wm.damage.core.app.NoticeRecord) = services.runOnShell("notice:${rec.id}") {
        // a record this host shows or queues already (an ask shown again by the queue) is not shown twice — the
        // box there keeps its draft
        if (notifications.current?.record == rec.ref || notifications.queued().any { it.record == rec.ref }) return@runOnShell
        val body = rec.app?.let { noticeFormatters[it] }?.let { f ->
            try { f(rec) } catch (e: Exception) {
                Log.e("shell", "the ${rec.app} notice formatter failed on ${rec.id}: its body is shown as raised", e)
                rec.body
            }
        } ?: rec.body
        // an ask's box names no window — a tap acts on its rows, and entering an app does not read it away
        val ask = rec.ask
        // `Notify · deck` off — a deck's notice from Claude is not raised here, and its card is not fetched; the record,
        // the PC's store and Files' `Claude` location keep it, and the tool said "accepted, not shown". An ask passes
        if (ask == null && rec.doc != null && rec.source == wm.damage.core.app.Notices.CLAUDE && !settings.notifyDeck) {
            Log.i("shell", "the deck notice ${rec.id} is not raised: Notify · deck is off (Settings → Claude)")
            return@runOnShell
        }
        handleNotice(Notifications.Notice("DAMAGE · ${rec.source}", rec.thread, body, recordTime(rec.raisedAt),
            emergency = false, appId = if (ask == null) rec.app else null, target = if (ask == null) rec.target else null,
            gatedBy = if (rec.app == null) rec.gatedBy else null, record = rec.ref, ask = ask, doc = rec.doc))
        rec.doc?.let { deckFetch?.want(it) }      // the card, fetched at the arrival, off the loop
    }

    /** [ref] moved on another interface — queued entries leave; the shown box folds away as a
     *  dismissal does (Silent Mode's small form is dropped), unless [queuedOnly]. Safe from any thread. */
    fun withdrawNotice(ref: wm.damage.core.app.NoticeRef, queuedOnly: Boolean) = services.runOnShell("notice:${ref.id}") {
        val shown = notifications.current?.record == ref && !notifications.furlingOut
        if (shown && !queuedOnly && !quiet) settleSlidesForOverlay()     // the furl restores from a settled base
        // a box beneath a menu is dropped at once (a furl would draw over the menu); the next one shows beneath it
        val beneath = stack.noticeBeneath
        when (notifications.withdraw(ref, queuedOnly, silent = quiet || beneath)) {
            Notifications.Withdrawn.NOTHING -> return@runOnShell
            Notifications.Withdrawn.QUEUED -> if (notifications.active && !notifications.furlingOut) paintNotification()  // its +N
            Notifications.Withdrawn.KEPT -> {}                                     // its timer runs on
            Notifications.Withdrawn.FOLDING -> stopGrace()   // the furl runs via the pump; a box folding away owes no step
            Notifications.Withdrawn.DROPPED -> if (quiet) repaintAfterSilentDrop() else { notifications.beneath(); composeContent() }
        }
        scheduleSave()
    }

    /** H:MM of a record's raise on this device's clock, as [systemClock] writes the time a notice shows. */
    private fun recordTime(ms: Long): String {
        val t = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
        return "%d:%02d".format(if (t.hour % 12 == 0) 12 else t.hour % 12, t.minute)
    }

    /** [recordTime] with its date before it when that is not today on this device's clock
     *  ("Dec 8, 9:14"; the year too when it is not this one) — a card's ending, a hold's end. */
    private fun recordWhen(ms: Long): String {
        val z = java.time.ZoneId.systemDefault()
        val d = java.time.Instant.ofEpochMilli(ms).atZone(z).toLocalDate()
        val today = java.time.LocalDate.now(z)
        if (d == today) return recordTime(ms)
        val month = d.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
        return "$month ${d.dayOfMonth}${if (d.year != today.year) " ${d.year}" else ""}, ${recordTime(ms)}"
    }

    val services: ShellServices = object : ShellServices {
        override fun requestRender(window: DamageWindow) { post(Msg.Invalidate(window.id)) }

        /** Stage L: read at a paint, on the loop (the transport's state one read). */
        override fun lanesInForce(): Boolean = lanesInForce(transport.state.value)
        override fun boundListsInForce(): Boolean = windowRowsInForce()
        override fun lanesHeld(): Boolean = lanes.open
        override fun laneSay(why: String) = this@Shell.laneSay(why)
        override fun flushMs(bytes: Int): Long = transport.state.value.let { Math.round(it.floorMsEma + it.transferMsPerKbEma * bytes / 1024) }

        override fun noticeFormatter(app: String, format: ((wm.damage.core.app.NoticeRecord) -> String)?) {
            if (format == null) noticeFormatters.remove(app) else noticeFormatters[app] = format
        }

        override fun beatsFrom(offer: (() -> BeatsNow?)?) { beatsOffer = offer }

        override fun setOperation(op: String) {
            post(Msg.Run { if (opText != op) { opText = op; chromeDirty = true } })
        }

        override fun notifyInternal(source: String, body: String, urgent: Boolean,
            appId: String?, thread: String, target: String?, answer: Boolean) {
            // the host's hook under the same try as
            // `raiseFault`'s. Called on the start path of a session whose READ says Silent Mode (`enterSleep` →
            // `saySilentOnce`), a throw would leave the start past `transport.start()` and outside both its catches,
            // `running` set. The notice below still goes up; the log holds the hook's failure.
            if (urgent) try { onUrgent?.invoke(source, body) } catch (t: Throwable) {
                Log.e("shell", "the host's urgent hook failed for '$source' — the notice still goes up", t)
            }
            val c = wallClock()
            post(Msg.Notice(Notifications.Notice("DAMAGE · $source", thread.ifEmpty { source },
                body, c.hhmm, emergency = false, appId = appId, target = target, answer = answer)))
        }

        override fun openCard(address: String, owner: DamageWindow?, otherwise: () -> Unit): String? {
            // Files' `Claude` location opens a deck's file as its card, fetched by its address as a notice's is
            val f = deckFetch ?: run { otherwise(); return null }
            if (sleep != null) return "The panel is dark: nothing opens"
            val asked = FilesCard(address, owner, otherwise)
            // the card that landed while he had something else up opens now, with nothing fetched
            keptCard?.takeIf { it.address == address }?.let { k -> keptCard = null; filesCard = null; openFilesCard(asked, k.desc, k.doc); return null }
            filesCard = asked
            f.want(address)
            return if (f.up()) null else wm.damage.core.app.DeckFetch.AWAY_AGAIN
        }

        override fun openMenu(spec: MenuSurface.Spec, owner: DamageWindow?): Boolean {
            // LOOP-ONLY: callers are commit handlers, already on the loop. A card the shell opens itself (a
            // deck's notice, an ask's card row) opens over Main too — the boxes it comes from are up there
            if (!(mode == Mode.WINDOW || (mode == Mode.MAIN && owner == null && spec is DeckSpec)) || switcher.open) {
                Log.w("shell", "openMenu refused: mode=$mode switcher=${switcher.open}")
                return false
            }
            // an async completion may land after the user moved to another
            // window: its menu must not open over someone else's content
            // — the false return tells the caller to say it another way
            if (owner != null && owner !== current) {
                Log.i("shell", "openMenu refused: '${owner.id}' is not the focused window")
                return false
            }
            // a menu already open (an async Stats landing over a re-opened
            // entry menu) is closed PROPERLY first — restore + onClose — or
            // its pixels become the new menu's "under" and get painted back
            // on cancel
            // the keyboard is a modal input surface (§4.8): an async menu
            // landing over it would disturb typing — refuse, the caller says
            // it as a notice. A requester's own menu (Files' rename confirm)
            // runs from the keyboard's commit, AFTER it closed
            if (keyboard.open) {
                Log.w("shell", "openMenu refused: the keyboard is open")
                return false
            }
            menu.requireFits(spec, layout)     // a confirm that cannot be drawn whole raises here, nothing touched yet
            if (menu.open) cancelMenu("another menu opened", keepDim = true)   // the new box opens over the same dim — one table, no repaint
            settleSlidesForOverlay()
            // a box on screen stays in the stack beneath the menu — dim, one step back, no focus, its
            // timer waiting — and comes up when the menu closes ([closeMenuSurface], [commitMenu]). A furl finishes at once
            // (it would draw over the menu); an emergency band goes back to the queue's head and returns first at the
            // close (it is never beneath: one arriving cancels the menu)
            if (notifications.active) {
                if (notifications.furlingOut) {
                    notifications.surface.restoreUnderFinished(comp.composed)?.let { retire(it); comp.damage(it) }
                    notifications.abandonFurl()
                } else if (notifications.current?.emergency == true) {
                    liftNotificationBox()
                    notifications.requeueCurrent()
                } else {
                    stopGrace()
                    notifications.beneath()
                    // its ink without focus, before the dim maps it with the content; over a dim kept for this box (a
                    // commit's confirm, a cancel-first) it is the dimmed box already
                    if (menu.dim == null) paintNotification()
                }
                boxLifted = false
            }
            menu.openWith(spec)
            updatePlanes()
            dimUnderMenu()                 // A1 site (a): the dim's table op — removing the dim deletes this line and site (b)
            paintMenu()
            return true
        }

        override fun openKeyboard(spec: KeyboardSurface.Spec, owner: DamageWindow?): Boolean {
            // LOOP-ONLY (§4.8): the same refusal rules as openMenu
            if (mode != Mode.WINDOW || switcher.open) {
                Log.w("shell", "openKeyboard refused: mode=$mode switcher=${switcher.open}")
                return false
            }
            if (owner != null && owner !== current) {
                Log.i("shell", "openKeyboard refused: '${owner.id}' is not the focused window")
                return false
            }
            if (menu.open) {
                // a menu commit that wants the keyboard runs after the menu
                // closed; anything else asking under an open menu is an async
                // completion that must not take the screen
                Log.w("shell", "openKeyboard refused: ${if (stack.top() == PopoverKind.DECK) "a deck" else "a menu"} is open")
                return false
            }
            // a spec the surface refuses (too many live keys) is a caller
            // defect: say it, return false, touch nothing
            if (spec.extra.size > KeyboardSurface.MAX_EXTRA) {
                Log.e("shell", "openKeyboard refused: ${spec.extra.size} live keys, the keyboard holds ${KeyboardSurface.MAX_EXTRA}")
                return false
            }
            if (keyboard.open) cancelKeyboard()
            settleSlidesForOverlay()
            if (notifications.active) {
                if (notifications.furlingOut) {
                    notifications.surface.restoreUnderFinished(comp.composed)?.let { retire(it); comp.damage(it) }
                    notifications.abandonFurl()
                } else {
                    liftNotificationBox()
                    notifications.requeueCurrent()
                }
                boxLifted = false
            }
            keyboard.openWith(spec, settings.keyboardLayout)
            updatePlanes()
            paintKeyboard()
            return true
        }

        override fun icons(): wm.damage.core.gfx.IconSource? = iconSource

        override fun enterExclusive(window: DamageWindow): Boolean = enterExclusiveMode(window)
        override fun exitExclusive() = exitExclusiveMode()

        override fun openWindow(id: String, target: String?): Boolean {
            // LOOP-ONLY by contract (§16.2): callers are gesture/commit
            // handlers, which already run on the loop
            val w = windows.firstOrNull { it.id == id }
            if (w == null) {
                Log.w("shell", "openWindow('$id'): no such window — hand-off refused")
                return false
            }
            // §16.2's "double-tap returns to the caller": remember who handed
            // off (one level — B→C after A→B returns to B, then Main). Cleared
            // by any EXPLICIT navigation (Main commit, switcher commit).
            val caller = if (mode == Mode.WINDOW) current else null
            commitWindow(w, ActivationSource.DEEP_LINK)
            if (w !== caller) backTarget = caller?.takeIf { it !== w }
            if (target != null) tryOpenTarget(w, target)
            return true
        }

        override fun runOnShell(action: () -> Unit) = post(Msg.Run(tag = "runOnShell", action = action))

        // while no session is live, the latest action per key is HELD (an older one
        // replaced, moved to the end so the flush keeps the order of the last updates) and
        // posted by releaseHeldPushes(); a live session posts it at once
        override fun runOnShell(key: String, action: () -> Unit) {
            synchronized(heldLock) {
                if (!windowsLive) {
                    holdLatestLocked(key, action)
                    return
                }
                // posted under the lock: a push can never overtake the held ones that
                // releaseHeldPushes is posting
                post(Msg.Run(tag = key, action = action))
            }
        }

        override fun docContentWidth(): Int = layout.contentInner.w - 32
        // the same height ContentKit.visibleLines divides by lineHeight
        override fun docContentHeight(): Int = layout.content.h - 2 * wm.damage.core.geom.Layout.CONTENT_PAD
    }

    /**
     * 🔴 A refused post UNDOES its own count and says so. `queued` is what
     * `isQuiescent()` reads, so a message counted but never delivered leaves
     * the shell permanently "busy" to every harness and every gate — a silent
     * failure in the counter whose whole job is to be trusted.
     */
    internal fun post(m: Msg) {
        // a transport event with no session running is about a session that
        // is gone or never came up, and the keeper retrying a start that keeps failing makes them
        // by the thousand. Each kind is decided by [keepWhileDown].
        if (m is Msg.Trans && !running && !keepWhileDown(m)) return
        // the rule above, for the third state. `running` is true from a start's first line,
        // and a ring event that comes while the start is still on its way (a touch on the lens view or a replica while
        // the phone scans for the glasses; the inputs after the one that woke a rest) would be replayed into the new
        // session. Dropped, counted, said in the start's `queue` note; `Msg.In` (the harness entry) is not touched.
        if (m is Msg.Trans && m.ev is TransportEvent.Input && starting) {
            inputDroppedDuringStart.incrementAndGet()
            Log.i("shell", "a ring event (type ${m.ev.type}) came during a start in progress — dropped")
            return
        }
        enqueue(m)
    }

    /** [post] without the decision: for a message [keepWhileDown] has ALREADY kept — it is
     *  asked once per message, so its side effects (a battery reading judged, a note journaled, a count)
     *  are never run twice. */
    internal fun enqueue(m: Msg) {
        queued.incrementAndGet()
        if (msgs.trySend(m).isFailure) {
            queued.decrementAndGet()
            Log.e("shell", "the loop refused $m — the shell is no longer serving messages")
        }
    }

    // ---------------------------------------------------------------- §72: the queue while down
    // Its functions: ShellPower.kt.
    /** True from just before a session's loop launches until that session ends. While it is
     *  false, keyed window pushes ([ShellServices.runOnShell] with a key) are held, the latest
     *  per key. Written under [heldLock] with [held]; read by the services' keyed post.
     *  [holdPushes] clears it, [releaseHeldPushes] sets it. */
    @Volatile internal var windowsLive = false
    internal val heldLock = Any()
    internal val held = LinkedHashMap<String, () -> Unit>()
    /** Pushes a newer push of the same key replaced while down (under [heldLock]). */
    internal var supersededWhileDown = 0
    internal val transEventsDroppedWhileDown = java.util.concurrent.atomic.AtomicInteger(0)
    /** A start is on its way — true from its first line (with `running`) until it has its session, at the
     *  [sessionSerial] bump, so "during a start" means here what it means to a dev probe; false again on both failure
     *  paths. Written on the start path (under `lifecycle`), read by [post] on the collector's thread. */
    @Volatile private var starting = false
    /** Ring events dropped by [post] while [starting]; said and zeroed by the next start's `queue` note. */
    internal val inputDroppedDuringStart = java.util.concurrent.atomic.AtomicInteger(0)

    // ---------------------------------------------------------------- 0.64: the low-battery latch
    // Its functions: ShellPower.kt.
    /** What one battery reading did to the latch, whether a host hook was set, whether it ran, and whether it
     *  answered that the host showed it. */
    internal class BatterySaid(val verdict: BatteryLatch.Verdict, val hookSet: Boolean, val hookRan: Boolean, val shown: Boolean)

    // ---------------------------------------------------------------- 0.64: the `power` notes
    // Its functions: ShellPower.kt.
    internal val powerLock = Any()
    /** The state the last `power` note named; guarded by [powerLock]. */
    internal var lastPower = "down"

    /** Loop liveness, for [quiescenceReport]: a stall that says WHICH — the
     *  loop ended, or it is parked inside a handler — is a stall someone can
     *  act on: a bare `queued=1` with no thread inside our code cannot tell
     *  those two apart. */
    @Volatile private var loopAlive = false
    @Volatile private var loopHandling: String? = null
    @Volatile internal var loopSince = 0L

    /** Build RA-1: the loop's turns, for the host's liveness watcher ([LoopWatch]); a message is described only when
     *  its turn is stuck (the `slow` note's words). The host sets [LoopTurns.clock] before the start. */
    val turns = LoopTurns { m ->
        when (m) {
            is Msg.Trans -> "transport ${m.ev.javaClass.simpleName}"
            is Msg.Run -> "Run " + m.tag.ifEmpty { "(untagged)" }
            else -> m.javaClass.simpleName
        }
    }

    /**
     * Settings' per-app categories, read on every render. Per-app: every registered window gets one —
     * its own rows plus the shell's font/size/style/depth rows (Settings itself renders the global style, so it
     * contributes only its own rows — none). Then each HOST category ([hostCategories]) whose name equals
     * no registered window's name, case-insensitive — the window wins.
     */
    /** Test introspection (`SettingsCoreTest`): the Settings window after a start, and the shell's own Global rows. */
    internal fun settingsWindowForTest(): SettingsWindow = settingsWindow
    internal fun shellRowsForTest(): List<HostSetting> = globalFontRows

    internal fun settingsApps(): List<Pair<String, List<HostSetting>>> {
        // the app's `Scroll effect` row only at ladder stage 5, where a window's list is bound (a
        // row that does nothing is not shown) — left out of the same STABLE set below it, so every row keeps its identity
        val stage5 = transport.state.value.effects
        val own = windows.mapNotNull { w ->
            val rows = w.appSettings() +
                (if (w === settingsWindow) emptyList() else styleRowsFor(w.id).let { s -> if (stage5) s else s.filter { it.name != APP_SCROLL_ROW } })
            rows.takeIf { it.isNotEmpty() }?.let { w.name to it }
        }
        val host = (hostCategories + claudeCategory).filter { (name, _) -> windows.none { it.name.equals(name, ignoreCase = true) } }
        return own + host
    }

    /**
     * The `Claude` category (shaped as `bastion/BastionRows.kt`), owned by the shell — the rows a card from
     * Claude is drawn with (Font, Font size, Font style: the app's rows on `appStyles["claude"]`; Depth, whose "default" is the
     * focused box's own plane; `Popover width`, the card's cap, "global" = Global's row) and `Notify · deck` (shared).
     * No `Ask on glass`. Built once: Settings matches a staged row by identity.
     */
    private val claudeCategory: Pair<String, List<HostSetting>> by lazy {
        val id = SettingsCore.CLAUDE
        wm.damage.core.app.NoticeCore.CLAUDE_CATEGORY to styleRowsFor(id).filter { it.name in setOf("Font", "Font size", "Font style") } + listOf(
            HostSetting("Depth", { listOf("default") + ShellSettings.DEPTHS.map { "$it" } },
                { settings.appStyle(id).depth.let { if (it < 0) "default" else "$it" } },
                { v -> applySettings(settings.withAppStyle(id) { it.copy(depth = v.toIntOrNull() ?: ShellSettings.GLOBAL_DEPTH) }) }),
            HostSetting("Popover width", { listOf("global") + ShellSettings.POPOVER_WIDTHS.map { "$it" } },
                { settings.appStyle(id).popoverWidth.let { if (it < 0) "global" else "$it" } },
                { v -> applySettings(settings.withAppStyle(id) { it.copy(popoverWidth = v.toIntOrNull() ?: ShellSettings.GLOBAL_WIDTH) }) }),
            sharedRow("Notify · deck", listOf("on", "off"), { if (it.notifyDeck) "on" else "off" }, { s, v -> s.copy(notifyDeck = v == "on") }),
        )
    }

    // ------------------------------------------------------------------ set-up
    fun register(w: DamageWindow) {
        // the sub-record key scheme parses `window.<id>.<subKey>` at the FIRST
        // dot — a dotted id would let one window's removal sweep remove
        // another's records. Enforced, not assumed.
        require('.' !in w.id) { "window id '${w.id}' must not contain '.'" }
        require(windows.none { it.id == w.id }) { "window id '${w.id}' already registered" }
        windows.add(w)
    }

    private fun mainRows(): List<DamageWindow> =
        windows.filter { it !== settingsWindow } + settingsWindow

    /** External notice entry (content client, phone bridge, tests). */
    fun postNotice(n: Notifications.Notice) = post(Msg.Notice(n))

    /** A host's failure report as a fault of class [cls] (the phone's line for the last run's
     *  uncaught error, `ShellService.onCreate`): shown whatever Global `Notify · Damage` says, not urgent —
     *  the host's own log sink decides the phone's half. Any thread; posted, and raised on the loop
     *  (`raiseFault` is LOOP-ONLY). Posted before a session runs it waits for the first one; a stop that drains
     *  it first says so in the log (the host's log line and the journal hold the report itself). */
    fun raiseHostFault(cls: String, body: String) = post(Msg.Run(dropped = {
        Log.w("shell", "the host's '$cls' fault was not shown: the session ended before the loop reached it — the log holds it")
    }) { raiseFault(cls, body) })

    /** External input entry (keyboard harness, touch harness, remote shell). */
    fun postGesture(type: Int, source: Int = EvenHubMsg.SRC_RING) =
        post(Msg.In(type, source))

    /** The idle tick, on demand — tests of what may flush alone (§8.3). */
    fun postIdleTick() = post(Msg.IdleTick)

    /** The minute tick, on demand — tests of what runs on the wall-clock minute (the floor watch). */
    fun postMinuteTick() = post(Msg.MinuteTick)

    /** Change the settings from outside the loop (hosts, tests): applied ON
     *  the loop like a Settings row would: persisted, and with a [settingsSource] its changed items go to the record. */
    fun updateSettings(f: (ShellSettings) -> ShellSettings) = post(Msg.Run { applySettings(f(settings)) })

    /** Flushes this shell has submitted, counted ON the loop — a harness
     *  that reads it after a settle sees every flush the settle covered
     *  (a collector on the transport's events can lag the loop). */
    @Volatile var flushesSubmitted = 0L
    /** Rects shipped as cached draws so far (harnesses read it). */
    @Volatile var cachedRectsShipped = 0L
        internal set
    /** Rects shipped as staged draws so far (the self-check's gate reads it). */
    @Volatile var stagedRectsShipped = 0L
        internal set

    /** The throughput readout as the bars show it (tests: §8.3's telemetry rule). */
    val chromeThru: String? get() = chrome.paintedState?.thru
    /** The status cell as last painted: the state word, the input echo, and how often its
     *  paint fell back to the fit path (zero in a correct build). */
    val chromeStatus: String? get() = chrome.paintedState?.status
    val chromeEcho: String? get() = chrome.paintedState?.inputEcho
    val chromeStatusFitRuns: Int get() = chrome.statusFitRuns

    /** start/stop are serialized: a stop arriving while
     *  start is still choreographing the display would otherwise save state
     *  that was never loaded, and leave two drivers on one transport. */
    private val lifecycle = Mutex()
    private var stateLoaded = false

    suspend fun start() = lifecycle.withLock { startLocked() }

    private suspend fun startLocked() {
        check(!running) { "shell already started" }
        running = true
        // the session stamps move HERE, with `running`. Moved only after
        // `transport.start()` returned, the last session's idle and minute loops (keyed on `tickGen`) and its sleep's
        // release and pacing (keyed on `silentGen`) would read their guard as true through a start in progress — a long
        // scan — and post into a queue no loop drains. A failed start leaves them bumped, which is right.
        tickGen++
        silentGen++
        starting = true                   // until the start has its session (the `sessionSerial` bump)
        // the failed start's rollback below covers the prelude too. A throw
        // here (a window's `onRegistered`, the load, a restore) would leave `running` and `starting` set: every later start
        // would read "shell already started" and `post` drop every ring event as a start's.
        val adopted: Boolean
        val restoredId: String?
        val restoredMode: String?
        try {
        // registration happens ONCE per instance: a retried start after a
        // refused transport must not add a second Settings row or a second
        // event collector
        if (!::settingsWindow.isInitialized) {
            settingsWindow = SettingsWindow(chromeText, { settings }, { applySettings(it) },
                // the shell's own global font rows lead the host's rows
                { globalFontRows + hostSettings },
                { settingsApps() },
                localInput = { transport.state.value.localInput },
                // §7.9 as ruled (decisions W, D-2): the row lifts the hold-back and keeps the stored stage
                localRearm = { transport.devProbe("local", "rearm") },
                bindBuild = { transport.state.value.damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_BIND != 0 },
                motionHint = { motionHint() },
                scrollPlays = { scrollPlaysWords() },
                trailsWhere = { mainList.motionInForce().let { m -> wm.damage.core.motion.ScrollEffects.mainTrailsWords(m, mainPlays(m)) } },
                effectsInForce = { transport.state.value.effects },
                effectFeatures = { transport.state.value.damageFeatures },
                pulseBuild = { transport.state.value.damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_PULSE != 0 },
                pulseWhy = { pulseHeld(transport.state.value) ?: pulseChain.why ?: "" })
            register(settingsWindow)
        }
        for (w in windows) w.onRegistered(services)

        // a leftover surface from this instance's PREVIOUS session (the keeper
        // stops and restarts the same Shell on link edges) must not carry a
        // stale under-capture forward — content can change across the gap
        // (a record's change), and the close-restore would blit old pixels.
        // Drop it; reopening costs one tap.
        if (menu.open) menuDropped(closeMenuSurface(restore = false), "a new session")
        dropKeyboard()                    // the same rule for the keyboard (§4.8), draft handed back
        // reported sub-keys are per SESSION: a key
        // restored in session N whose restore THROWS in session N+1 must not
        // stay "reported" — saveAll would remove the real record, exactly what
        // the guard exists to prevent
        subReported.clear()
        badPlaneSaid.clear()          // a new session re-reports a bad region once

        // restore persisted state (§9.1: survives WM restart) BEFORE the loop; a session start over a store already
        // loaded keeps what it holds (Persistence.load)
        persistence.load()
        stateLoaded = true
        settings = ShellSettings.fromJson(persistence.get("shell.settings"))
        // once the source has heard Settings, the record's values over the local copy (and the copy
        // written); until then the local copy shows — never the defaults over his settings
        settingsSource?.takeIf { it.heard() }?.let { src ->
            val r = recordSettingsOver(settings, src.state())
            if (r != settings) { settings = r; persistence.put("shell.settings", r.toJson()) }
        }
        // BEFORE any window restores or wraps — with cached text on, every layout of the
        // session measures by the cache's metric, whether or not its face is uploaded yet
        cachedText?.cacheMetric = settings.cachedText == "on"
        clockWKey = null; statusWKey = null
        layout = layoutFor(settings)
        refreshStyles()   // every window draws through its per-app transform (Style.kt)
        // the same windows live across sessions and keep what they laid out. A typography or
        // Cached text change that reached the store while no session ran (the record's, folded just
        // above) is read just above — and nothing else tells the windows: a book held from the
        // last session would stay wrapped by the old metric, its long lines cut. Keyed on what a layout
        // depends on: an unconditional call would re-wrap the open book at every link edge.
        val styleKey = styleKeyOf(settings)
        if (styleKeyAtLastStart != null && styleKeyAtLastStart != styleKey) {
            for (w in windows) {
                try { w.onFontScaleChanged(effScale(w.id)); w.onLayoutChanged() } catch (e: Exception) {
                    Log.e("shell", "re-layout of ${w.id} at the session start failed", e)
                }
            }
        }
        styleKeyAtLastStart = styleKey
        for (w in windows) {
            // sub-records FIRST (§16.4a): per-item state (reading positions,
            // saves) is in place before the main restore launches any async
            // open that reads it
            val prefix = "window.${w.id}."
            for (k in persistence.keysWithPrefix(prefix)) {
                persistence.get(k)?.let {
                    try { w.restoreSubState(k.removePrefix(prefix), it) } catch (e: Exception) {
                        Log.e("shell", "sub-restore of $k failed", e)
                    }
                }
            }
            persistence.get("window.${w.id}")?.let {
                try { w.restoreState(it) } catch (e: Exception) {
                    Log.e("shell", "restore of ${w.id} failed — window starts fresh", e)
                }
            }
            // keys the window actually HOLDS after restore count as reported:
            // a later removal may remove them, while keys a build
            // ignores (no sub-record support) or failed to restore stay
            // protected — "didn't load it" is never a removal
            try {
                // an empty blob is never a held record (see saveAll)
                subReported.getOrPut(w.id) { HashSet() }
                    .addAll(w.saveSubState().filterValues { it.isNotEmpty() }.keys)
            } catch (e: Exception) {
                Log.e("shell", "saveSubState of ${w.id} at restore failed", e)
            }
        }
        val shellState = persistence.get("shell.state")
        restoredId = shellState?.get("current")?.jsonPrimitive?.contentOrNull
        restoredMode = shellState?.get("mode")?.jsonPrimitive?.contentOrNull
        main.model.cursor = shellState?.get("mainCursor")?.jsonPrimitive?.contentOrNull
            ?.toIntOrNull() ?: 0
        // same-instance restart: the persisted notices ARE the in-memory ones
        // — drop the live set first or every keeper restart duplicates the
        // whole unread queue
        notifications.resetForRestore()
        restoreNotices(shellState)
        // divergence bookkeeping is per session: a restarted shell reports its
        // first disagreement afresh, and a stale report does not linger on the
        // hosts' status lines (the count too)
        lastDivergence = null
        divergencesReported = 0
        divergenceRun = 0
        agreeingChecks = 0

        // UNDISPATCHED: the collector subscribes BEFORE transport.start() can
        // emit, or early events (capability, lease) would vanish silently.
        if (!collectorLaunched) {
            collectorLaunched = true
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                transport.events.collect { post(Msg.Trans(it)) }
            }
        }

        // Start the display — capability gate + carrier + lease + warmup — OR
        // ADOPT a session the transport already runs ("the session outlives
        // the driver"): a takeover or handback skips the whole
        // choreography, and the composeFullSurface + requestKeyframe below
        // rebaseline the glasses from OUR truth in one wide flush. This is
        // what turns a driver change from a multi-second teardown (two
        // blinks per WiFi edge) into a repaint — the G2CC decoupling.
        adopted = transport.state.value.started
        // the radio's priority is a setting — told to the transport before
        // the connect so the first request already asks for it, and again on
        // an adopted session so a handback re-asserts it
        transport.setLinkPriority(settings.linkPriority)
        if (adopted) {
            Log.i("shell", "adopting the transport's live session (a takeover/handback) — no re-choreography, one keyframe")
        } else {
            transport.start(splashFrame())
        }
        } catch (e: Exception) {
            // refuse-to-start (capability gate, link failure): leave the shell
            // stopped, not half-running with no loop
            running = false
            starting = false              // with no session running, `keepWhileDown` decides again
            holdPushes()
            // this attempt's transport events would wait for the next session; a
            // keeper retrying a start that keeps failing must not pile them up
            dropTransportEventsOfFailedStart()
            journal.close()
            throw e
        }
        var loopStartedThisSession = false
        // the rollback after `transport.start()` covers this stretch too
        try {
        // the firmware restores ITS OWN brightness across reboots: push the
        // configured value once per session so the setting always wins
        // (faceclaw pushes force=true on a fresh connection for the same
        // reason). Fire-and-forget on the control lane.
        transport.setBrightness(settings.brightnessAuto, settings.brightness)

        // a same-instance restart carries no sleep over — the keeper
        // restarts this shell on every link end, the wake from Silent Mode
        // included, and the glasses' state is what THIS session's READ said
        // (the transport parses field 4.14 before the capability gate
        // answers, so it is known here). Asleep from before the first frame
        // if they are silent — no keyframe goes out to be refused; otherwise
        // this session paints. The SilentMode event the READ may also have
        // raised is queued behind this and finds the shell already there.
        // the same holds for a REST — it never crosses a session (a link end during one starts
        // an awake session, upstream's trap), and a probe taken before this line is not this session's.
        sleep = null
        silentGen++
        sessionSerial++
        testHold = false                  // the `hold=on` dev probe never crosses a session
        starting = false                  // the start has its session — a ring event from here on is this session's
        restWakeWanted = false
        restAskNotTakenSaid = false
        restartRequested = false
        refusalStreak = 0
        // the other two counts and the halt are per session too — a count of 1 or 2
        // left standing at the next start after a link end would let its first failure make the third of a streak
        flushFailStreak = 0; keyframeFailStreak = 0; haltedEpoch = null
        reserveHeldAt = -1L; reserveYield = false   // the reserve's ticks are per session
        silentNoticeShown = false
        rebuildRefusalShown = false
        faults.clear(); faultCloseGen++       // a new session's faults are news again
        // a failed Shutdown save sets it and its notice goes with that session's queue
        // (the drain): kept, the next session would say nothing for as long as the streak lasts
        saveFailureRaised = false
        batterySeenThisSession = false        // this session's loop has handled no battery reading yet
        v2RefusedThisSession = false          // the start arms DRAW2 afresh, and the atlas check reads it again
        val atStart = transport.state.value   // ONE read for the two decisions below
        // a start whose READ said Silent Mode completes with no carrier
        // (`LinkState.carrierUp` false) — asleep here even when a push off has cleared `glassesSilent` since the
        // start rested and before this read: that push's `SilentMode(false)` is queued behind this and wakes the
        // shell into a rebuild. NOT for an ADOPTED session (its events while no shell ran were dropped, so no wake is
        // queued): with no carrier it holds no lease either, and the branch below rebuilds it at once.
        // a start that RESTED (no carrier) says no notice — with one, every start in the case (the install, an app
        // restart, a reconnect) would post the urgent Silent Mode notice. An awake start that reads Silent Mode here (a push ON
        // in the start's tail) still says it, as a push ON in a live session does.
        if (atStart.glassesSilent || (!atStart.carrierUp && !adopted))
            enterSleep(SleepReason.SILENT, "the glasses say Silent Mode is on (the READ at session start)", notice = atStart.carrierUp)
        else if (adopted && atStart.started && !atStart.leaseHeld) {
            // this start ADOPTED a live session (a keeper resume, a
            // handback) whose lease is not held and whose glasses do not say Silent Mode — the session of a
            // driver that was asleep: a rest, or a refusal-streak sleep. That driver's release stopped the
            // renewals, the keepalive and the carrier refresh and stood the watchdog down, and the
            // transport's `leaseWanted` returns to true only inside `transport.start()`, which an adopted
            // start does not call. This shell starts awake (`sleep = null` above), so it would paint into
            // no lease until the link happened to end. The rebuild is the same one a wake is: the next
            // start is a fresh one and takes the lease. (A lease that LAPSED under the driver before reads
            // the same here and gets the same answer — on a Damage build its flags went with it, which is
            // what a lapse under a running shell rebuilds for.)
            // Keyed on THIS shell's own adoption, not on the state alone: a fresh `transport.start()`
            // returns with the lease held, and a state that says otherwise for an instant must not end a
            // session nobody released. NOT covered: a driver that claims such a session through the seam —
            // there the adoption is the far end's (`RemoteTransportServer`), this flag is false, and the
            // seam carries no word of it (the seam is left as it is); that driver paints into no
            // lease until it leaves, and the owner's own shell rebuilds on the hand-back, here.
            journal.note("keeper", "adopted a session whose lease is not held and whose glasses do not say Silent Mode " +
                "(released by a driver that was asleep, or lapsed) — rebuilding the session")
            Log.w("shell", "adopted a session with no lease and no Silent Mode: rebuilding it")
            requestRebuild("adopted a session whose lease was not held (a driver that was asleep released it, or it lapsed)")
        }

            // initial surface — mode AND window restore (§9.1 rule 1). A SILENT
            // restore must not carry an activated window underneath the clock:
            // silent has no focused window by definition.
            current = if (restoredMode == Mode.SILENT.name) null
            else windows.firstOrNull { it.id == restoredId }
            if (current != null) {
                mode = Mode.WINDOW
                recency.remove(current)
                recency.add(0, current!!)
                current!!.onActivate(services, ActivationSource.RESTORE)
                activated(current!!, ActivationSource.RESTORE)   // a restore is no input — nothing read
            }
            if (restoredMode == Mode.SILENT.name) mode = Mode.SILENT
            // an EXCLUSIVE restore needs its window registered on this host
            // (a driver swap to a host without it lands in the window, or Main)
            if (restoredMode == Mode.EXCLUSIVE.name && current != null) {
                mode = Mode.EXCLUSIVE
                try { current!!.onExclusive(true) } catch (e: Exception) { Log.e("shell", "onExclusive at restore", e) }
            }
            syncLayout()   // §2: a restored window brings its preferred height
            // a new session, a fresh atlas — unless the glasses still
            // hold the old one (the bounded skip: the rebuild's acquire
            // was a renewal on both arms). Decided BEFORE the first compose,
            // so the fonts that compose draws are the ones packed first — or
            // the ones already on the glasses; uploaded AFTER the keyframe
            // below, chunk by chunk, only while nothing else is pending, so
            // the first paint and every gesture come first.
            journal.note("build", buildTag.ifEmpty { "unstamped host" } + " · session start via ${transport.state.value.transportName}")
            linkRegimeSessionStart(adopted)
            inputAwaitsSlot = false; inputFlushPending = false     // a gesture of the last session flags nothing here
            inputWaitSince = -1L                                  // with the flag
            // a completion carries no session, only its id. What the
            // last session left in flight is cleared here — its answers, kept while down or late from a lane, are
            // journaled when they come and judged by nobody (`completeFlush`); every start composes the whole
            // surface and keyframes below, so nothing of an older flush needs a rollback. Said in the start's
            // `queue` note. The map is the loop's, and no loop runs here (the old one was joined by the stop).
            val unanswered = inflightFlushes.keys.sorted()
            inflightFlushes.clear()
            mirrorSpanLo = Int.MAX_VALUE; mirrorSpanHi = -1; mirrorWhole = true    // the first check is whole
            atlasAtSessionStart(adopted)
            composeFullSurface()
            comp.requestKeyframe("session start")
            localSessionStart()                   // the start's bind batch rides the keyframe's tail
            noticeReset(); noticeStepsSaid.clear()  // a fresh lease frees the cache — the notice's programs go again
            emblemReset()                         // and the emblem block
            lanes.reset("session start"); laneSaid.clear()   // and the held lanes' areas; every instance ended with the lease
            pulseChain.reset(time.millis()); pulseFlushes.clear(); flushesOut.clear()      // nothing is sent until a stretch is due (§8.11); no answer of the old session counts
            txb.end("a new session started (the lease's fresh acquire frees the cache)")
            // only an AWAKE start enables the atlas. A start that rests has no flags in force
            // (`draw2` false): it would build a v1 atlas and move the layout metric, every window re-wrapping while asleep,
            // and the wake's session would move it back and re-wrap again before its first flush. Every wake is a
            // session start (`wakeGlasses`, `wakeFromRest`), and that start enables it
            if (settings.cachedText == "on" && sleep == null) post(Msg.Run { atlasEnable() })
            if (notifications.showNextIfIdle()) {
                if (quiet) scheduleSilentDismiss() else scheduleGrace()
                updatePlanes()   // the restored box enters the plane map now
            }
            // every live ask the queue does not hold comes again — this start may be the Silent Mode wake
            noticeInput?.reshowAsks()

            // the session is up and its loop about to run — window pushes run as they
            // come, and the ones held while it was down (the latest per key) run now. Not any
            // earlier: a start that fails before this line keeps them held, bounded by key.
            notePower()                   // the session's state as it starts (`lit`, or asleep from its first frame)
            releaseHeldPushes(unanswered)
            loopAlive = true              // from the launch — a read asked before the loop's first turn is the loop's to answer (`readOnLoopForTest`)
            loopJob = scope.launch { loop() }
            loopLaunched = true
            loopStartedThisSession = true
            val gen = tickGen             // bumped at the start's first lines (a rebuild asked above captured it)
            scheduleMinuteTick(gen)
            scope.launch {
                while (isActive && running && gen == tickGen) {
                    delay(5_000)
                    if (running && gen == tickGen) post(Msg.IdleTick)
                }
            }
            // scheduleRest mutates restGen, which the LOOP also mutates on
            // every input — and the loop is already draining queued messages
            // by this point in the start tail. Post it, so every generation
            // counter stays loop-serial.
            post(Msg.Run { scheduleRest() })
            post(Msg.Pump)
        } catch (e: Exception) {
            // the display is up but the shell could not finish assembling
            // itself (a window's activation or first paint refused): leave
            // nothing running or leased behind — unless the
            // session was ADOPTED, in which case it belongs to the transport's
            // owner and another driver may still claim it
            running = false
            starting = false              // a throw before the session's `sessionSerial` bump leaves it set
            holdPushes()
            if (!loopStartedThisSession) dropTransportEventsOfFailedStart()   // as above
            if (!adopted) {
                try { transport.stop() } catch (s: Exception) {
                    Log.e("shell", "transport stop after a failed start", s)
                }
            }
            journal.close()
            throw e
        }
    }

    /** Orderly shutdown THROUGH the loop, so the final save cannot race a
     *  concurrent SaveTick and no state mutates cross-thread.
     *  If the loop never launched (start() threw first) there is nothing to
     *  post to — awaiting the Shutdown message would hang forever;
     *  clean up directly instead.
     *
     *  [stopTransport] = false is the YIELD form ("the session outlives the
     *  driver"): the shell stops and saves, but the transport's
     *  glasses session — lease renewal included — keeps running for the next
     *  driver to adopt. Only the transport's OWNING host ever passes true
     *  while another driver might still want the session. */
    suspend fun stop(stopTransport: Boolean = true) = lifecycle.withLock { stopLocked(stopTransport) }

    private suspend fun stopLocked(stopTransport: Boolean) {
        if (!running) return
        if (!loopLaunched) {
            running = false
            holdPushes()
            // never write defaults over a state never read. A save that does not land raises the `state` fault
            // HERE, off the loop (`raiseFault` is LOOP-ONLY): no loop exists to share `faults`,
            // `lifecycle` is held, the notice waits in the channel for the next session, and `startLocked`
            // clears the episodes' table first
            if (stateLoaded) saveAll(sync = true)
            if (stopTransport) transport.stop()
            journal.close()              // reopens by itself on the next write
            return
        }
        val done = CompletableDeferred<Unit>()
        post(Msg.Shutdown(done))
        // the loop completes `done`; if the scope that runs the loop has been
        // cancelled out from under us, its job's completion is the other way
        // out — never park a caller forever
        val job = scope.coroutineContext[kotlinx.coroutines.Job]
        if (job == null) {
            done.await()
        } else {
            kotlinx.coroutines.selects.select<Unit> {
                done.onAwait { }
                job.onJoin {
                    Log.e("shell", "shell scope ended before the orderly shutdown ran — final save skipped")
                    running = false
                    holdPushes()          // every place the session ends holds pushes
                }
            }
        }
        // `done` is completed INSIDE the Shutdown's arm; the loop still has its drain to run (a
        // probe's answer, a change from the record applied, a flush's answer kept for the next session). Returned
        // before it, a stop would let a start that followed run beside the old loop's drain. Nothing the drain
        // does waits on this stopper or takes `lifecycle`; no caller of `stop` runs on the loop.
        loopJob?.join()
        loopJob = null
        if (stopTransport) transport.stop()
        if (cachedText != null && wm.damage.core.gfx.IconPaint.recorder === cachedText) wm.damage.core.gfx.IconPaint.recorder = null
        journal.close()
    }

    // ------------------------------------------------------------------ loop
    private suspend fun loop() {
        var leftThroughShutdown = false    // the drain re-posts what it keeps only then
        try {
        for (m in msgs) {
            turns.begin(m)                 // RA-1: a turn begins (the liveness watcher's measure)
            loopHandling = m::class.simpleName
            loopSince = time.millis()
            // a ring event (or a typed line) is the one message whose flush
            // may take the window's last slot — see pump()
            pumpPriority = m is Msg.In || (m is Msg.Trans && marksInput(m.ev))
            if (pumpPriority) inputFlushPending = true
            mirrorNsThisMsg = 0L
            textNsAtMsgStart = wm.damage.core.text.TextProfile.drawNs.get()
            val slowFrom = SlowFrom(loopClock, current?.id, mode)       // read only if the handler is slow
            val handlerT0 = time.nanos()
            if (!running && m !is Msg.Shutdown) {
                // an answer that throws must not end the loop with this message counted
                if (m is Msg.Run && m.dropped != null)
                    try { m.dropped.invoke() } catch (e: Exception) { Log.e("shell", "a dropped message's answer failed", e) }
                queued.decrementAndGet()
                turns.end()                // RA-1: this turn ends here
                continue
            }
            try {
                when (m) {
                    is Msg.In -> handleInput(m.type, m.source)
                    is Msg.Trans -> handleTransport(m.ev)
                    Msg.MinuteTick -> handleMinute()
                    Msg.IdleTick -> {
                        chromeDirty = true
                        chromeIdleFlush = true      // §8.3: chrome-only changes flush HERE
                        reserveCheck()              // the input reserve's way out
                    }
                    is Msg.RestTick -> if (m.gen == restGen && mode == Mode.MAIN && !main.resting) {
                        main.resting = true
                        composeContent()
                    }
                    is Msg.GraceTick -> handleGrace(m.gen)
                    is Msg.SilentTick -> handleSilentTick(m.gen)
                    // the save builds every window's state on the loop (measured up to 86 ms in his use; the disk write is
                    // off it already) — not inside a burst or while Main's motion may still draw: again in 2 s
                    is Msg.SaveTick -> if (m.gen == saveGen) { if (listBindBurstOpen() || listMotionMayDraw()) scheduleSave() else saveAll() }
                    is Msg.Notice -> handleNotice(m.n)
                    // a parked window's request composes nothing; its divider tick rides the chrome
                    is Msg.Invalidate -> if (!showsRequestOf(m.windowId)) chromeDirty = true
                        else if (menu.current()?.body != null) heldRender = m.windowId     // a confirm, a deck
                        // the window's own height (a Size set while its whole-panel mode is up) re-lays the
                        // shell here as in the window mode — the swap repaints the panel whole
                        else if (mode == Mode.EXCLUSIVE) { if (!syncLayout()) paintExclusiveDelta() }
                        else if (mode != Mode.SILENT) { syncLayout(); composeContent() }
                    is Msg.Run -> m.action()
                    is Msg.Shutdown -> try {
                        stopGrace()               // the notice's timer owes no step past its session
                        holdPushes()              // keyed pushes are held from here on
                        dropKeyboard()    // the draft goes back to its requester BEFORE the save
                        // the focused window's session-bound state ends with the
                        // session (a focused poll pace, a pane subscription) —
                        // start() re-activates the restored window
                        try { current?.onDeactivate() } catch (e: Exception) { Log.e("shell", "onDeactivate at shutdown", e) }
                        saveAll(sync = true)      // the last state must be ON DISK before stop() returns
                    } finally {
                        // `running` goes false only AFTER the final save. A
                        // message another thread posts meanwhile (a tick, a probe, a transport event) goes to the
                        // drain, which decides it as `post` would have.
                        // on EVERY exit from the steps above. A throw there (an `Error`, an
                        // encode) would leave `running` true and `done` open: the loop would serve on with the pushes held and
                        // `stop()` would not return. The throw still reaches the catch below and its fault.
                        running = false
                        m.done.complete(Unit)
                    }
                    Msg.Pump -> {}
                }
            } catch (e: Exception) {
                // LOUD AND PROUD: a shell-loop error reaches a notice (and the
                // phone), the journal, and the log — and the loop keeps serving input.
                Log.e("shell", "loop error handling $m", e)
                journal.note("error", e.toString())
                raiseFault("loop", "error handling ${m::class.simpleName}: ${e.message ?: e::class.simpleName}", urgent = true, source = "shell")
            } catch (e: Error) {
                // An ERROR too: a NoClassDefFoundError
                // out of a handler would end this loop and leave the shell frozen on
                // its last frame while the transport keeps the lease renewed and
                // the keeper's status reads "running" — the exact silent failure
                // this project bans. The loop keeps serving and the status says
                // it; whether the process is still healthy after a VM error is
                // for the person to decide, with the display alive to tell them.
                Log.e("shell", "loop ERROR handling $m — the loop keeps serving; restart when convenient", e)
                journal.note("error", e.toString())
                raiseFault("loop", "ERROR handling ${m::class.simpleName}: ${e.message ?: e::class.simpleName} — restart when convenient", urgent = true, source = "shell")
            }
            handlerNsThisMsg = time.nanos() - handlerT0
            if (handlerNsThisMsg >= SLOW_HANDLER_NS) noteSlow(m, handlerNsThisMsg, slowFrom)
            // every handled message's time, whether or not its turn submits
            loopCost.getOrPut(if (m is Msg.Trans) m.ev.javaClass else m.javaClass) { LoopCost() }.add(handlerNsThisMsg)
            val pumpT0 = time.nanos()
            val pumped = running
            try {
                if (pumped) pump()
            } catch (e: Exception) {
                Log.e("shell", "pump error", e)
                journal.note("pump-error", e.toString())
                raiseFault("pump", "pump error: ${e.message ?: e::class.simpleName}", urgent = true, source = "shell")
            } catch (e: Error) {
                Log.e("shell", "pump ERROR — the loop keeps serving; restart when convenient", e)
                journal.note("pump-error", e.toString())
                raiseFault("pump", "pump ERROR: ${e.message ?: e::class.simpleName} — restart when convenient", urgent = true, source = "shell")
            }
            if (pumped) pumpCost.add(time.nanos() - pumpT0)
            notePower()                   // a state change this message made (a string compare, no layout)
            queued.decrementAndGet()
            loopHandling = null
            turns.end()                    // the turn is over; the loop is idle until its next message
            if (!running && m is Msg.Shutdown) { leftThroughShutdown = true; break }
        }
        } finally {
            turns.end()                    // RA-1: a loop that ends mid-turn (its scope cancelled) leaves no open turn
            loopAlive = false
            // whatever is still in the channel will never be handled: the
            // count must not outlive the loop that would have cleared it.
            // a `Run` among them is TOLD — its `dropped` runs here as
            // it does for one that reaches a stopped loop above. Without it a caller's promise "an
            // answer either way" ([Msg.Run], `sampleIdle`) would not hold behind a Shutdown: the probe
            // `rest=…` queued there would leave its `probe` note and nothing else.
            // a transport event is decided by [keepWhileDown], as a post with no session is: a
            // flush's answer or a typed line queued behind the Shutdown is kept for the next session (counted
            // here and gone, the flush's in-flight entry would stay for the life of the process:
            // no quiescence, no mirror check), the rest journaled or counted there. The kept ones go back
            // in the channel after the drain, decided once.
            // kept ones go back only when the loop left through the
            // Shutdown. This `finally` also runs when the loop's scope is cancelled, with no loop left to take a
            // re-posted message: counted in `queued` there, it would read as work forever. Then they are counted
            // with the rest, and the journal names the kinds (not the log line alone).
            val left = LinkedHashMap<String, Int>()
            val keep = ArrayList<Msg.Trans>()
            while (true) {
                val m = msgs.tryReceive().getOrNull() ?: break
                queued.decrementAndGet()
                if (m is Msg.Trans && leftThroughShutdown) { if (keepWhileDown(m)) keep.add(m); continue }
                val kind = if (m is Msg.Trans) "Trans.${m.ev::class.simpleName}" else m::class.simpleName ?: "?"
                left[kind] = (left[kind] ?: 0) + 1
                if (m is Msg.Run && m.dropped != null) {
                    try { m.dropped.invoke() } catch (e: Exception) { Log.e("shell", "a dropped message's answer failed", e) }
                }
            }
            if (left.isNotEmpty()) {
                val kinds = left.entries.joinToString(", ") { "${it.key}×${it.value}" }
                Log.w("shell", "the loop ended with ${left.values.sum()} message(s) unhandled: $kinds")
                journal.note("queue", "the loop ended with ${left.values.sum()} message(s) unhandled" +
                    (if (leftThroughShutdown) "" else " (its scope ended, not a stop)") + ": $kinds")
            }
            if (keep.isNotEmpty()) Log.i("shell", "the loop ended with ${keep.size} transport event(s) kept for the next session")
            for (m in keep) enqueue(m)
        }
    }

    // ------------------------------------------------------------------ input
    // Its functions: ShellInput.kt.
    // §3b acceleration: fast successive notches in ONE direction
    // ramp a multiplier — ≤250 ms apart raises it (to 6), 250–500 ms holds
    // it, a longer pause or a direction change resets it. Time is an input
    // here, not a bound: nothing waits and nothing is abandoned, so the
    // NO-TIMEOUTS rule is untouched.
    internal var docNotchMs = 0L
    internal var docNotchDir = 0
    internal var docNotchMult = 1
    /** Set by a lift, cleared once the box is painted again: a slide that
     *  nets to zero before the pump gets room would otherwise leave the box
     *  lifted with nothing to repaint it. */
    internal var boxLifted = false

    /** §16.2: the hand-off caller a root-level back returns to (one level).
     *  Set by openWindow, consumed on use, cleared by explicit navigation. */
    internal var backTarget: DamageWindow? = null
    /** One visible alarm per save-failure streak. */
    private var saveFailureRaised = false

    /** Per window: the sub-record keys its saveSubState has REPORTED this
     *  session — the only keys the removal sweep may remove. */
    private val subReported = HashMap<String, MutableSet<String>>()

    /** Sub-keys already reported as wrongly-empty — one loud line each. */
    private val emptySubSaid = HashSet<String>()

    /** Illegal depth regions already reported this session (§3,
     *  `DamageWindow.contentPlanes`) — the complaint is loud once, not once a
     *  frame. */
    internal val badPlaneSaid = HashSet<String>()

    // ------------------------------------------------------------------ exclusive (§4.9)
    // Its functions: ShellInput.kt.
    // ------------------------------------------------------------------ menu
    // Its functions: ShellInput.kt.
    /** The body's lines as [notchMenu] read them before its paint — one buffer, kept as [canvasPrev] is. Loop only. */
    internal var menuPrev: Gray8? = null

    /** The window that asked for a render while a confirm or a deck is up, asked again at the box's end. The content behind the
     *  box is dimmed, so a live pane's repaints go out as pixels and the notch inside the box waits behind them. Loop-only. */
    internal var heldRender: String? = null
    // ------------------------------------------------------------------ keyboard (§4.8)
    // Its functions: ShellInput.kt.
    // ------------------------------------------------------------------ modes
    // Its functions: ShellInput.kt.
    // ------------------------------------------------------------------ switcher
    // Its functions: ShellInput.kt.
    // ------------------------------------------------------------------ notices
    // Its functions: ShellNotices.kt.
    // ------------------------------------------------------------------ ticks
    // Its functions: ShellNotices.kt.
    // ------------------------------------------------------------------ build K1-4a: the notice's timer on the engine
    // Its functions: ShellNotices.kt.
    /** The timer's phase on the glasses: an arrival drawn from the box's pixels, then the timer (`PopupPrograms`). */
    internal enum class NoticePhase { TIMER, ARRIVAL }
    internal var noticePhase = NoticePhase.TIMER
    /** The arrival's length on the phone's clock (its steps × its period): when the timer's PLAY goes. */
    internal var noticeArrivalMs = 0L

    /** One program the glasses hold for one box (a line count at the layout in force): its record in the notice region
     *  ([CfwModes.noticeRegion]), written and counted by the stage lane as a staged strip is, and its period and steps. */
    internal class NoticeProg(val style: PopupPrograms.Style, val lines: Int, val program: wm.damage.core.motion.MotionProgram,
        val period: Int, val f: Int, val rec: StagedRecord) {
        val periodMs: Long get() = period * 1000L / 1024
    }
    internal class NoticeStageKey(slot: Int, val style: PopupPrograms.Style) : StageKey(NoticeStageKey::class, slot, 1, 0, 0) {
        override fun toString() = "the notice's ${style.name.lowercase()} program $firstLine"
    }
    internal var noticeProgs: List<NoticeProg> = emptyList()
    /** What [noticeProgs] were laid out for (the box's geometry, the depth, the cache, the arrival rows). */
    internal var noticeProgsFor: List<Any>? = null
    /** The PLAY owed to the next flush's tail, as the style it plays (built from the layout in force when it
     *  goes, after the drawing subs: the shadow holds the box's END picture when the PLAY captures it), the flush that
     *  carried the last one, and that PLAY's tag. */
    internal var noticeOwed: PopupPrograms.Style? = null
    internal var noticePlayFlush: Long? = null
    internal var noticeTag = -1
    internal var noticeTags = 0
    /** The box the engine's timer was refused for (a refused PLAY, a failed flush): the phone's steps until it goes. */
    internal var noticeEngineOff: Notifications.Notice? = null
    /** Each reason the phone's steps were used where the engine is in force, said once a session. */
    internal val noticeStepsSaid = HashSet<String>()

    // ------------------------------------------------------------------ stage A1: the emblem block
    // Its functions: ShellMotion.kt.
    /**
     * The block's one layout (the emblem, then the pop-burst: `Emblem.block`) resident in the
     * emblem block below the transition slots (`LinkState.emblemBlock`) — one record of the stage lane's own books
     * ([ownRecs]), so the ledger counts its write as it counts a notice program's: PROVEN at the field-17 count, WANTED again
     * at a shortfall or a lost base (both act only on an ACKED record, so a counted block is never written again within its
     * session, and no resident act can be drawing from a block being written). Written once a session while ladder stage 5
     * is in force and a tier checks the Batman or an offered Squeeze-pop ([emblemWanted]); null until then and after
     * [emblemReset] (every session start: a fresh lease frees the cache; another writer in the cache). An act draws from
     * it only once it is PROVEN ([emblemSource]).
     */
    internal var emblemRec: StagedRecord? = null
    /** The record could not be read this session (said once; the Batman and Squeeze-pop then leave every act's pick with
     *  the reason). */
    internal var emblemRefused: String? = null
    internal class EmblemStageKey : StageKey(EmblemStageKey::class, 0, 1, 0, 0) { override fun toString() = "the emblem block" }

    /** Tests (on the loop): the block's lane has nothing left to do — no block this session, no tier checks the Batman
     *  or an offered Squeeze-pop ([emblemWanted]), the record was refused, or it is counted. */
    internal fun emblemRecordForTest(): StagedRecord? = emblemRec
    internal fun emblemLaneDoneForTest(): Boolean = transport.state.value.emblemBlock == null || !emblemWanted(transport.state.value.damageFeatures) ||
        emblemRefused != null || emblemRec?.state == StagedRecord.State.PROVEN

    // ------------------------------------------------------------------ Music's motion update, stage L: the held lanes
    // Its functions: ShellMotion.kt.
    /** The window in front's held lanes, animated by the glasses in slots 0 and 1 (`WindowLanes.kt`). */
    internal val lanes = WindowLanes { journal.note("lane", it) }
    /** Each reason a window's lanes were refused, said once a session. */
    internal val laneSaid = HashSet<String>()
    internal var laneWakeAt = 0L
    internal var laneInForceWas = false

    // ------------------------------------------------------------------ C3 stage TXB: the probe `txbench`
    // Its functions: ShellProbe.kt.
    /** The probe's run (`TxBenchRun`; `private/c3-design/TX-spec.md` §1.2): only `probe txbench=<list>` starts one. */
    internal val txb = TxBenchRun { kind, detail -> journal.note(kind, detail) }

    // ------------------------------------------------------------------ build C4 K5: Global Pulse (`FIRMWARE.md` §8.6, §8.9; D84)
    // Its functions: ShellPump.kt, ShellMotion.kt.
    internal val pulseChain = PulseChain { journal.note("pulse", it) }
    /** The window whose player is Damage's own ([ShellServices.beatsFrom]). */
    @Volatile internal var beatsOffer: (() -> BeatsNow?)? = null
    /** The Pulse messages of this session on their way, by flush id. */
    internal val pulseFlushes = java.util.concurrent.ConcurrentHashMap<Long, String>()
    /** Every flush of this session not completed yet: the link's own count knows one only once the lane has taken it. */
    internal val flushesOut: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    internal var pulseWakeAt: Long? = null
    internal var pulseWhyShown: String? = null

    /** Tests: the lanes' chain (open, its (slot, tag)s, its areas' states, strikes off). */
    internal fun lanesForTest(): String = "open ${lanes.open} tags ${lanes.openTags.joinToString { "%d:0x%04x".format(it.first, it.second) }} " +
        "areas ${lanes.records.joinToString { "${it.key.firstLine}:${it.state}" }} off ${lanes.off}"
    internal val lanesOpenForTest: Boolean get() = lanes.open

    // ------------------------------------------------------------------ build C2: local input (`FIRMWARE.md` §6.7)
    // Its functions: ShellMotion.kt, ShellPump.kt.
    /** The phone's rules P1–P11, the tap rule and the table repair. Idle unless BIND is in force at stage 4
     *  on a bit-10 build: below that nothing here sends a byte. Confined to the loop. */
    internal val local = wm.damage.core.local.LocalRules({ kind, detail -> journal.note(kind, detail) },
        { why -> journal.note("local", "keyframe: $why"); comp.requestKeyframe("local input: $why"); post(Msg.Pump) },
        { why -> localTelemetryRead(why) })

    /** The list the rules were last told is in front (identity: a re-stage is a new [BoundList]). */
    internal var localFrontNow: wm.damage.core.local.BoundList? = null
    /** Each recent fire's list by its tag (S), from its 115's field 7 — the last
     *  [REPORT_TAGS_KEPT]; cleared at a session start. A 114 body of that tag is that list's ([localBodyRead]). Loop-only. */
    internal val reportListByTag = object : LinkedHashMap<Int, Int>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Int>?): Boolean = size > REPORT_TAGS_KEPT
    }
    /** §8.9 ("Resident lists", "When a write waits"): what is staged beside Main at ladder stage 6, and which motion may
     *  still draw from it. */
    internal val residents = ResidentRows()
    /** Tail-only flushes (an answer, the lone SETTLE, a re-send with nothing to draw): a failed one keyframes (§6.11). */
    internal val localOnlyFlushes = HashSet<Long>()
    /** Every flush that carried the rules' messages, until its completion: a refused one sends the table again. */
    internal val localTailFlushes = HashSet<Long>()
    internal var localSettleAt = Long.MAX_VALUE
    /** The last `local` counters' note written (AU.4), cleared at a session start. */
    internal var localNoteSaid: String? = null
    /** The held cells' release the loop was last asked back for: one wake per motion end. */
    internal var deferWakeAt = 0L

    /** The place the list last told in front stood in, and whether the rules keep its owes as withdrawn there. */
    internal var localPlaceNow: Any? = null
    internal var localKept = false

    /** For tests: each verdict the rules gave, with the mode it met ("MAIN Adopt(row=3)"); null: not kept. */
    @Volatile internal var localVerdictsForTest: MutableList<String>? = null

    // ------------------------------------------------------------------ transport
    // Its functions: ShellLink.kt.
    /** Whether a transport event's pump is a gesture's (its flush may take the window's last slot and is journaled as
     *  input): a typed line, or an Input — but not one the rules read, which is input only when their verdict applies or
     *  acts on it (`asInput`; decisions AL.5: a consumed echo marks nothing). */
    internal fun marksInput(ev: TransportEvent): Boolean = ev is TransportEvent.Text || (ev is TransportEvent.Input && !localReads(ev))

    internal var keyframeFailStreak = 0
    internal var refusalStreak = 0

    // ------------------------------------------------------------ cached text (§40)
    // Its functions: ShellAtlas.kt.
    /** The recording rasterizer, when the host wrapped its own in one — the
     *  texture-cache path exists only then (`CachedText`). */
    internal val cachedText: CachedText? = text as? CachedText
    internal var atlas: GlyphAtlas? = null
    /** Mode-12 chunks waiting to go, oldest first; one flush in flight at a
     *  time, and only when nothing else is pending — an upload yields to
     *  content and to every gesture (`pumpAtlas`). */
    /** Chunks waiting to go, each with the atlas layout generation it was taken from ([GlyphAtlas.uploadGen]). */
    internal val atlasQueue = ArrayDeque<Pair<ByteArray, Int>>()
    internal var atlasInFlight: Long? = null
    internal var atlasInFlightGen = 0
    /** The fonts the chunks in flight and queued complete: live on the last ack. */
    internal var atlasPendingSpecs = LinkedHashSet<FontSpec>()
    internal var atlasSeenVersion = -1
    /** The recorder's `wantVersion` at the last grow — a face drew a character it had not
     *  drawn before, and a resident face may be able to gain its glyph. Set back to -1 wherever
     *  [atlasSeenVersion] is, and at a promotion (the characters that queued behind it). */
    internal var atlasWantVersion = -1
    /** The faces whose refused extension the journal has already said (one line per face per
     *  atlas; a face that gains its glyphs, or a new atlas, clears it). Journal pacing only. */
    internal val atlasExtRefusedSaid = HashSet<FontSpec>()
    /** The "stays pixels" and "not now" lines already written for this atlas, by face and
     *  reason — one each until a repack or a new atlas. Journal pacing only: nothing reads it to decide. */
    internal val atlasSaid = HashSet<String>()
    internal var atlasBytesSent = 0L
    internal var atlasFailed = false
    /** Chunks that failed without a refusal in a row (a link end, a sweep) — reset
     *  by an ack; at [ATLAS_UNDELIVERED_LIMIT] the feature is switched off like a refusal. */
    internal var atlasUndelivered = 0
    /** When the last repack ran (pacing between rebuilds), and whether a
     *  face is still pixels for want of room after one — the status cell. */
    internal var lastAtlasRepackMs = 0L
    internal var atlasFullShown = false
    /** The frame at which a refused face is tried again (the faces it
     *  needs room from may be stale by then); -1 = no retry pending. */
    internal var atlasRetryAtFrame = -1L

    /** Fonts on the glasses right now (tests, status). */
    val cachedFontsLive: Set<FontSpec> get() = cachedText?.live ?: emptySet()
    val cachedTextActive: Boolean get() = comp.cachedText != null

    /** This shell's mark on every cache write it submits ([FlushRequest.writer]):
     *  the transport remembers the last writer, and a kept cache is trusted only
     *  when that was this shell. One per instance: the keeper restarts the
     *  same instance, a new process starts with no atlas anyway. */
    internal val atlasTag = "shell-" + java.lang.Long.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextLong() and 0xFFFFFFFFL)
    /** The last cache writer the atlas has already accounted for — on record at the session's start or a
     *  fresh atlas, or one it dropped the atlas for — so only a NEW foreign writer drops it. */
    internal var atlasForeignWriter = ""

    /** Extensions promoted so far by this shell — never reset at a session start (harnesses and the self-check count them). */
    @Volatile var atlasExtensionsLive = 0
        internal set
    /** Extensions queued so far by this shell. */
    @Volatile var atlasExtensionsQueued = 0
        internal set

    /** The atlas whose upload was last read back, the epoch that answer belonged to, and the
     *  acked watermark it covered: a fresh atlas, a new epoch, or bytes acked past that mark all
     *  owe their own round trip. Identity, not a generation number — every `GlyphAtlas` starts at
     *  generation 0. */
    internal var atlasCheckedAtlas: wm.damage.core.comp.GlyphAtlas? = null
    internal var atlasCheckedEpoch = -1
    internal var atlasCheckedBytes = -1
    internal var atlasCheckedMsgs = -1
    /** Bumped by every event after which an answer in flight, or the mark one left, no longer says
     *  anything about what the glasses hold: a repack, a lapse, a reset, a session carried across
     *  a rebuild. */
    internal var atlasCheckEpoch = 0
    /** A read-back is on its way; a batch that lands under it asks for its own when it returns. */
    internal var atlasCheckInFlight = false
    internal var atlasCheckWanted = false

    /** A lapse took the glasses' cache and nothing has put it back yet. */
    internal var atlasLapsedOwed = false

    /** The frame at which `pumpAtlas` last looked for a face in use that the atlas does not serve
     *  (a frame number only: nothing to clear at any boundary, the next frame looks again). */
    internal var atlasInUseLookedAt = -1L

    /** The order of the faces one atlas message extends — face, size, bold, italic, raw:
     *  the faces alone. Why: `GlyphAtlas.specs()` is a hash map's keys and a `FontSpec`'s hash starts from its `Face`
     *  enum's identity hash, which differs between builds — the same session would send its table patches (and, with new
     *  glyphs, place each face's records) in another order on another build, and a recorded act could not hold its
     *  bytes. The other walks whose order reaches the wire take it too: the repack's kept faces ([atlasEvictFor], ties
     *  in use) and Matrix's face ([rainFace], ties in its count). */
    internal val atlasFaceOrder: Comparator<FontSpec> =
        compareBy<FontSpec>({ it.face.ordinal }, { it.sizePx }, { it.bold }, { it.italic }, { it.raw })

    // ------------------------------------------------------ page staging (§66)
    /**
     * Page staging: on a contract-2 session with
     * cached text on, the focused document's next and previous strips — one notch's lines each — are
     * painted ahead through the recorder's own path, written as v2 image records into the cache's
     * reserve (`CfwModes.STAGE_RESERVE`, above the atlas's layout) on the idle pump after the atlas's
     * chunks, proven by the generation count ([CacheLedger]), and drawn by a notch as one mode-17
     * pair under a clip (`Compositor.emitStaged`). The registry and the ring are `Staging.kt`.
     *
     * The envelope (`FORK.md` §3.8): (a) every record goes at a session start, a lapse, a reset, a
     * disable, a live-set change, Silent Mode, the row going off, a relayout or another document
     * (`stage.retain`); the ring lies outside the atlas's capacity, so a repack never reaches it.
     * (b) A write's wait is its FlushDone — ok, not ok, or the session's sweep; a failed write goes
     * again, bounded by [STAGE_FAILURES_MAX]; a reading that does not answer is asked again a
     * pace later (`CacheLedger.UNANSWERED_PACE_MS`), bounded the same way; an unproven record is never drawn. (c) A record is keyed
     * on the layout's identity and its lines, on the glasses by the ledger's count
     * ([StagedRecord.ackedAt]); placements are rebuilt from the registry before every assemble. (d) Everything
     * runs on the loop; the lanes are held while a reading is on its way; LEFT cannot report — the
     * atlas's accepted blindness. (e) One read of the link state per pump. (f) The v1 path stages
     * nothing; the atlas's messages and the staged strips are judged by one ledger with ONE reader
     * of the count ([pumpLedger] — the reading is the cache's, not staging's, and a stage
     * clear does not drop it); both lenses through the pair forms.
     */
    internal val stage = Staging()
    internal val cacheLedger = CacheLedger()
    internal var stageInFlight: Long? = null
    internal var stageInFlightRec: StagedRecord? = null

    /** One mode-19 message of a record's write: at most [STAGE_CHUNK] bytes of data; [names]: it names the rest (a band
     *  switch's item word), so it goes alone and only after every piece before it was acknowledged. */
    /** [ranges]: the cache bytes it writes (a wrap may play from a record whose written pieces miss its range). */
    internal class StagePiece(val op: DisplayOp, val bytes: Int, val names: Boolean, val ranges: List<IntRange> = emptyList())

    /**
     * A record written piece by piece: one piece per STAGE flush, the next only after the last one's ack,
     * from the idle pump ([pumpStagePiece]) — so a gesture's flush waits behind one piece, never a whole ~20 KB record.
     * The envelope (`FORK.md` §3.8): (a) cleared with the registry ([stageClear]: a session start, a lapse, a reset, a
     * clear), by a failed or unsubmitted piece, by a reading that re-bases the count or calls the interval of an acked
     * piece short, and when its record leaves the registry (a dropped staging, another layout) — then abandoned, never
     * named; (b) a piece's wait is its FlushDone (ok, not ok, or the session's sweep); a piece that cannot go waits on the
     * idle pump's own gates and [mayGo], each read afresh on every pump; (c) keyed on the record object itself (the
     * registry's identity check); (d) the loop only; the image lane's writes stay in stream order, LEFT cannot report; (e)
     * one read of the link state per pump; (f) every record [stageSubmit] sends — Page staging's strips, Main's base
     * records, re-stages and re-made pans — and the ledger's two verdicts that drop records.
     */
    internal class StageCursor(val rec: StagedRecord, val pieces: List<StagePiece>, val mayGo: () -> Boolean, val onBooked: (() -> Unit)?) {
        /** The next piece to send. */
        var next = 0
        /** The ledger's mark at the last acked piece's ack (-1: none acked yet). */
        var lastAckedAt = -1L
        /** [onBooked] has run (at the naming piece's submission, else at the last piece's ack). */
        var booked = false
        /** [stageHeld]'s wait was said. */
        var heldSaid = false
    }
    internal var stageCursor: StageCursor? = null
    internal var stageFailed = false
    /** Writes that could not be submitted or came back not ok, in a row (a success resets it). */
    internal var stageWriteFailures = 0
    /** Shortfalls this session whose interval held a staged strip's write — a write the glasses
     *  acked and did not keep is never a run of luck. An atlas-only shortfall does not count here
     *  (with the count read everywhere it is the usual kind, and three of them at Main must
     *  not switch Page staging off). */
    internal var stageShortfalls = 0
    /** Strips too large for the reserve this session — not re-rendered on every pump. */
    internal val stageRefused = HashSet<StageKey>()

    // ---- the count's one reader (0.64). The envelope, `FORK.md` §3.8: (a) [ledgerReset] at a session
    // Its functions: ShellLedger.kt.
    // start and a lapse; [ledgerDropReading] at a sleep; [atlasCheckOwed] at a repack and a mid-session
    // reset (the unjudged messages leave the books, the next reading re-bases). (b) A reading's wait is
    // the transport's read: asked again every 2 s until the answer or the session's end; one that is not
    // answered is asked again a pace later ([ledgerRetryNotBeforeMs], on [pumpAfter]'s pump); three without
    // an answer end the asking for the session ([ledgerOff]) and nothing waits on the count after that.
    // (c) A reading is keyed on [ledgerEpoch], checked BEFORE its flag is touched, so an answer clears
    // only its own flag; an unjudged message on [CacheLedger.acked] at its ack. (d) Loop only; RIGHT
    // answers, LEFT cannot. (e) One read of the link state per pump and per handler. (f) Three launch
    // sites — [pumpLedger], and the base backstops in [pumpAtlas] and [pumpStage] — all through
    // [tryLedgerRead]; both write lanes hold on [ledgerReadInFlight].
    /** A reading of the cache generation count is on its way: nothing is written to the cache under it. */
    internal var ledgerReadInFlight = false
    /** Bumped wherever a reading on its way stops meaning anything: a session start, a lapse, a sleep. */
    internal var ledgerEpoch = 0
    /** Readings that did not answer, in a row. */
    internal var ledgerReadFailures = 0
    /** The count cannot be read this session (three readings without an answer): nothing more is asked. */
    internal var ledgerOff = false
    /** The `cache/off` notice has been raised this session (said once per session). Cleared
     *  at a session start only ([stageSessionStart]) — a lapse's [ledgerReset] re-arms the count, not
     *  the notice. Loop-only. */
    internal var cacheOffSaid = false
    /** No reading before this after a pending or short one: a short one `CacheLedger.SETTLE_MS` on; the atlas count's
     *  pending one `REREAD_PACE_MS` on; a staged pending one `EARLY_REREAD_MS` on when it is the first since an ack, else
     *  on that first answer's grid of `REREAD_PACE_MS` ([ledgerEarlyFor]). */
    internal var ledgerReadNotBeforeMs = 0L
    /** The last ack's clock (`CacheLedger.lastAckMs`) whose first staged pending answer was
     *  asked again early, and that answer's clock ([ledgerFirstPendingMs], the origin of the later re-asks' grid). Keyed on
     *  the ack: a new ack, or a session start (which zeroes the clock, and no reading is pending before a new ack), starts
     *  it again with no reset code. Loop-only. */
    internal var ledgerEarlyFor = -1L
    internal var ledgerFirstPendingMs = 0L
    /** No reading at all before this after one that was not answered (`CacheLedger.UNANSWERED_PACE_MS`).
     *  A pace of its own, tested in [tryLedgerRead] so a BASE waits behind it too — the
     *  pending / short pace above is [pumpLedger]'s alone, and a base ignores that one on purpose.
     *  Cleared by [ledgerReset]; loop-only. */
    internal var ledgerRetryNotBeforeMs = 0L
    /** One atlas message acked and not yet covered by a reading that agreed: the ledger's count
     *  right after its ack, and what it wrote (null: a message of a cut since replaced). */
    internal class AtlasWrite(val ledgerAt: Long, val done: GlyphAtlas.Acked?)
    /** Oldest first. At most the messages between two verdicts: emptied up to the judged mark by
     *  every verdict but pending / short, whole by [atlasCheckOwed] and [ledgerReset]; nothing is
     *  appended while the count cannot judge. */
    internal val atlasUnproven = ArrayDeque<AtlasWrite>()
    /** How many writes the shortfall that queued the standing re-send was missing: a later reading
     *  with at least that many extra bumps says the first sends landed late (no keyframe); fewer,
     *  and one of them was absent until the re-send wrote it. Cleared with [atlasUnproven].
     *  While it stands a re-send is owed or unjudged: [pumpStage] takes no new strip, and
     *  [atlasCheckOwed] reads it before its clears. */
    internal var atlasResendMissing = 0L
    /** The last atlas message acked on the layout that stands (the `cache=miscount` dev probe's subject). */
    internal var atlasLastAcked: GlyphAtlas.Acked? = null
    /** Cache writes acked that a reading of the count will still judge — 0 where nothing will be
     *  read (harnesses wait on it: "nothing unread" includes the count). */
    @Volatile var cacheCountUnjudged = 0L
        internal set
    /**
     * Test introspection, LOOP-ONLY: a cache write, a read-back or a count reading is between its
     * launch and the run that applies its result. Each of the four flags is set in the loop turn that
     * sends its work and cleared by the handler that applies the answer (or by the event that makes
     * the answer stale), so read ON the loop with nothing queued behind — inside [sampleIdle]'s block,
     * its only reader — "false" means no cache work is anywhere on its way. None of this is part of
     * quiescence, and a harness that counts answers at the transport cannot see the stall between
     * the transport's return and the run that applies it. Not `@Volatile`
     * and not for another thread: it reads four plain fields of the loop.
     */
    val cacheWorkInFlight: Boolean
        get() = atlasInFlight != null || atlasCheckInFlight || stageInFlight != null || stageCursor != null || ledgerReadInFlight
    /** First-time atlas messages chosen to be written once more after a shortfall, so far (never reset). */
    @Volatile var atlasWritesChosenAgain = 0
        internal set
    /** Extra bumps seen this session (a count anomaly to read, never a reason to drop a record). */
    internal var stageForeignBumps = 0L
    internal var stageFullSaid = false
    /** Records the compositor may draw from right now (harnesses read it across threads). */
    @Volatile var stagedProvenCount = 0
        internal set
    /** Records the ring holds, whatever their state. */
    @Volatile var stagedResidentCount = 0
        internal set
    /** The line ranges the drawable records cover (harnesses wait on the one the next notch needs). */
    @Volatile var stagedProvenLines: List<IntRange> = emptyList()
        internal set
    /** Clears so far this process (harnesses count a boundary by it). */
    @Volatile var stageClears = 0
        internal set

    /** What Page staging stages for [v]: its layout's key, the strips' region, line height and step, the lines on screen,
     *  and the strips the next notches expose — or null when [v] stages nothing (no content key; a region wider, or a step
     *  taller, than a record may be). [pumpStage] writes from it and the wheel's hold reads its first strip
     *  ([pageStagingFirst]): one function, so the hold never waits for a strip the lane would not write. */
    internal class StagePlan(val key: Any, val region: Rect, val lineH: Int, val top: Int, val visible: Int, val wanted: List<StageKey>)
    // ------------------------------------------------------ the cache count's one reader (0.64)
    // Its functions: ShellLedger.kt.
    /** [ListBind.listBind]'s staging is between two of its base records — one sent, one still
     *  WANTED — and its lane can write the next now (no reason [pumpListBind] or the lane's own gate gives: Main writes no
     *  base record under a run, the window list none under the open wheel, no list under a glyph run's hold), so the count
     *  is first read at the last one's acknowledgement, never between two of its records, and a lane that has stopped never
     *  holds the reading. */
    internal fun ListBind.baseRecordsOpen(st: LinkState): Boolean {
        val b = listBind
        if (b.staging == null || b.counted || cacheWritesHeld() || atlasResendMissing > 0L || listBindBlocked(st) != null) return false
        if (if (this === mainList) transition != null else switcher.open) return false
        val recs = b.records.filter { stage.records[it.key] === it }
        return recs.any { it.state == StagedRecord.State.WANTED } && recs.any { it.state != StagedRecord.State.WANTED }
    }

    // ------------------------------------------------------ the shell asleep (§36, §37.0; 0.64: the reason)
    // Its functions: ShellPower.kt.
    /** Why the shell is asleep. SILENT: the firmware's Silent Mode — a push,
     *  the READ at a session start, or three refusals in a row. REST: the shell's own;
     *  only the dev probe `rest=on` starts one — nothing rests by itself. Neither is
     *  `Mode.SILENT` (the shell's own silent clock screen) nor `main.resting` (Main's 12 s dashboard rest). */
    internal enum class SleepReason { SILENT, REST }

    /** The glasses are in the firmware's Silent Mode: they refuse every image
     *  until the both-temple long-press wakes them — and LEAVING the mode ends
     *  the firmware's EvenHub page, so nothing paints again until a CREATE
     *  (measured on glass). The shell
     *  keeps composing and stops SENDING, drops the lease so stock owns the
     *  display and the temples, tells the phone once — and the WAKE is a
     *  session REBUILD (`Transport.restartSession`: the session ends — the phone's
     *  radio link is kept — the keeper stops this shell and starts
     *  it again from the prelude up, G2CC's relayout path), never a keyframe. The new start reads the
     *  glasses' state before its first frame ([startLocked]).
     *
     *  A REST is the same sleep under the shell's own reason — frames stop, the lease is
     *  released, the page traffic and the transport's watchdog sleep with it (`pageTrafficWanted`),
     *  and its wake is the same session rebuild. It posts no notice and never rings the phone.
     *
     *  The envelope (`FORK.md` §3.8) of [sleep] and [silentGen]: (a) `sleep = null` and `silentGen++`
     *  at every session start; a lease lapse does not touch them (a sleep has no lease to lapse).
     *  A start that ADOPTS a live session calls no `transport.start()`, and that is the only place
     *  the transport's `leaseWanted` returns to true — so an adopted session can be one whose lease
     *  the last driver released for its own sleep: [startLocked] rebuilds the session this shell
     *  itself adopts, so a sleep is never inherited and its released
     *  lease does not outlive the hand-back. (b) The release write is
     *  awaited inside the transport and ends on the write, its failure or the scope's end; the wake
     *  is a rebuild asked again on the pacing while the transport refuses it. (c) An episode is
     *  [silentGen]'s: the release coroutine and the pacing loop are keyed on it; a REST that becomes
     *  SILENT keeps the generation on purpose (one episode, one release, one loop). (d) Written on
     *  the loop and the start path, read off the loop by those two coroutines and by status readers
     *  — hence `@Volatile`. (e) [enterSleep] and [restProbe] read [sleep] once. (f) Every reader of
     *  [glassesSilent] means "asleep for either reason"; the sites that differ by reason are the
     *  paced check, the input path, the `SilentMode(false)` event, the notice and the note kinds. */
    @Volatile internal var sleep: SleepReason? = null
    /** Asleep, for either reason: frames stop, the lease is released, the page traffic sleeps. */
    internal val glassesSilent: Boolean get() = sleep != null
    @Volatile internal var silentGen = 0
    internal var silentNoticeShown = false
    /** A refused session rebuild was said; per session, like [silentNoticeShown]. */
    internal var rebuildRefusalShown = false
    /** Checks made during this sleep — journaled by count, not one each. */
    internal var silentChecks = 0
    /** The rebuild has been asked for: this session is over the moment the
     *  transport reports the link down, and nothing more is sent or asked. */
    internal var restartRequested = false
    internal var lastRebuildAskMs = 0L
    /** A rest's wake was asked for and the transport has not taken it yet: the paced check asks again
     *  (as [silentTick] does for a refusal streak). Cleared at a session start and when the reason
     *  becomes SILENT; loop-only. */
    internal var restWakeWanted = false
    /** An input event that asked for a wake and was not taken (one already on its way, or refused inside
     *  the pacing) has been journaled: the next ones of the same wake are consumed without a line.
     *  Cleared at a session start and by every ask that IS taken; loop-only; journal pacing only —
     *  nothing reads it to decide. */
    internal var restAskNotTakenSaid = false
    /** Bumped at every session start — the identity a dev probe carries from the thread that took it
     *  to the loop message that runs it ([devProbe]): a probe taken while a start was still on its
     *  way, or kept in the queue across a start that failed, is not run in the session that follows.
     *  (`tickGen` cannot serve: it moves at a start's first line, before the start has its session — a probe
     *  taken during a start in progress would carry the new value.) */
    @Volatile private var sessionSerial = 0

    /** How the glasses currently read to this shell — for status lines and tests. */
    val glassesAsleep: Boolean get() = glassesSilent
    /** Asleep for the shell's own reason (a rest) — for status lines and tests. */
    val resting: Boolean get() = sleep == SleepReason.REST

    /** The asleep shell's check pacing (a paced loop, never a bound on work):
     *  each tick either waits on — the glasses say they are still silent, or the
     *  shell rests — or asks for the rebuild a refusal streak or a refused wake
     *  calls for. Tests shorten it. */
    @Volatile var silentPacingMs = SILENT_PACING_MS

    /**
     * A dev probe for the SHELL. The host's probe route offers every probe here BEFORE its transport
     * (`ReplicaServer`'s token-gated `probe` message — `tools/glassdrive.py probe:rest=on|off`; the
     * transport's own probes are [wm.damage.core.transport.Transport.devProbe]):
     *
     *   rest = on | off    start or end a rest by hand.
     *                      `on` while awake on a steady link: frames stop, the lease is released on
     *                      purpose, the renewals, the keepalive, the carrier refresh, the poll's
     *                      telemetry read and the transport's watchdog stop with it; the 60 s device-info
     *                      READ goes on and each paced check sends one wear query (op 7). `off` — or ANY
     *                      input event, which is then consumed — rebuilds the session, as the Silent
     *                      Mode wake does. Every other case is a `rest` note saying why nothing was done.
     *                      Sent to glass only on his word (`CLAUDE.md`, his calls).
     *   hold = on | off    for a feel session: no frame is submitted until hold=off or an input event.
     *   txbench = <list>   six test programs at level 0 below row 352, each five times, to time a text
     *                      cell against a picture on the glasses (`TxBenchRun`); <list> is `main` or a Settings category.
     *
     * True when the name is the shell's: the host then does not hand it to the transport. Any thread.
     * The probe is run ON the loop, and only in the session it was taken in ([sessionSerial]): one taken
     * while a start was still on its way, or queued behind a stop, says so in a note and does nothing.
     */
    fun devProbe(name: String, value: String): Boolean {
        if (name == "taps") {
            // `Taps` is a Settings row; the probe goes through the setting's own door
            Log.i("shell", "probe: $name=$value")
            journal.note("probe", "$name=$value")
            val t = wm.damage.core.local.Taps.of(value)
            if (t == null) { journal.note("local", "taps=$value: expected phone | report | glasses — nothing changed"); return true }
            post(Msg.Run { applySettings(settings.copy(taps = t)) })
            return true
        }
        if (name == "hold") {
            Log.i("shell", "probe: $name=$value")
            journal.note("probe", "$name=$value")
            if (!running) {
                journal.note("hold", "hold=$value not taken — no session")
                return true
            }
            val serial = sessionSerial                          // captured once, on the caller's thread
            post(Msg.Run(dropped = { journal.note("hold", "hold=$value not taken — the session ended") }) {
                if (serial != sessionSerial) journal.note("hold", "hold=$value not taken — the session changed")
                else holdProbe(value)
            })
            return true
        }
        if (name == "txbench") {
            // the probe that times text cells against a picture on the glasses (`TxBenchRun`), on his word only
            Log.i("shell", "probe: $name=$value")
            journal.note("probe", "$name=$value")
            if (!running) { journal.note("txbench", "txbench=$value not started — no session"); return true }
            val serial = sessionSerial
            post(Msg.Run(dropped = { journal.note("txbench", "txbench=$value not started — the session ended") }) {
                if (serial != sessionSerial) journal.note("txbench", "txbench=$value not started — the session changed") else txbStart(value)
            })
            return true
        }
        if (name != "rest") return false
        Log.i("shell", "probe: $name=$value")
        journal.note("probe", "$name=$value")
        if (!running) {
            journal.note("rest", "rest=$value not taken — no session")
            return true
        }
        val serial = sessionSerial                              // captured once, on the caller's thread
        post(Msg.Run(dropped = { journal.note("rest", "rest=$value not taken — the session ended") }) {
            if (serial != sessionSerial) journal.note("rest", "rest=$value not taken — the session changed")
            else restProbe(value)
        })
        return true
    }

    /** The `hold=on|off` dev probe (a feel session: the blocks are kept rather than going back
     *  to text each time): while on, [pump] submits no frame, so what a hand-played test program
     *  (`probe motion=NAME`) left on the lenses stays there between plays. The lease, its renewals and the page traffic
     *  go on — they are the transport's own loops — and nothing is sent for the hold itself. It ends at `hold=off`, at
     *  ANY input event (which is then handled as usual) and with the session; the shell then repaints its own picture
     *  over the test's. Loop-confined. */
    internal var testHold = false

    /** Decisions AZ.4: the wrap's PLAY tags (one per PLAY, cycling through 0x1000). */
    internal var wrapTags = 0

    /** Assembles made so far (the pump's), the count at the last edge report's verdict, and the assembles
     *  between that verdict and its wrap's PLAY. */
    internal var assembleCalls = 0
    internal var edgeAssembleMark = 0
    internal var lastWrapAssemblesBefore = -1
    internal var edgeAtMs = 0L
    /** Tests only: run on the loop right after the wrap's flush is submitted — a loaded loop. */
    @Volatile internal var afterWrapSubmitForTest: (() -> Unit)? = null
    /** Tests only: the wrap's END paint throws after the LEFT lens's. */
    @Volatile internal var wrapPaintFailsForTest = false

    /** The last ring event or glasses' report, for the period's quiet rule. */
    internal var lastInputAtMs = 0L
    internal var periodRecheckGen = 0
    internal fun ListBind.listPeriodWanted(): Int? {
        val ms = listBind.staging ?: return null
        val max = stepWindow.maxOrNull() ?: return null
        val need = kotlin.math.ceil(max / 1000.0 * PERIOD_MARGIN_MEASURED * 1.024).toInt()
            .coerceIn(CfwModes.MOTION_PERIODS.first, CfwModes.MOTION_PERIODS.last)
        val p = ms.periodInForce
        return when {
            need > p -> need
            // raised at once whenever the measured step × 1.10 needs more than the period in
            // force; lowered only when idle — [PERIOD_QUIET_MS] with no input, nothing that may still draw, no burst
            // ([listPeriodApply] holds those) — by [PERIOD_LOWER_MIN] ticks or more, never below the staging's own period
            // (the fit with Auto, length over frames with a fixed count). A raise of 1–3 ticks above that floor stays until
            // the next staging: each change is a SET flush landing on the two lenses at different moments
            stepWindow.size >= PERIOD_WINDOW && maxOf(need, ms.period).let { t -> p - t >= PERIOD_LOWER_MIN } -> maxOf(need, ms.period)
            else -> null
        }
    }

    internal fun ListBind.listPeriodApply() {
        if (local.burstOpen) return
        val ms = listBind.staging ?: return
        val want = listPeriodWanted() ?: return
        val was = ms.periodInForce
        if (want < was) {
            // a lowering waits for quiet: no motion that may still draw (the burst is held above; the mirror's open slots
            // keep an instance at its end too, so they are not read), and PERIOD_QUIET_MS since the last input (a re-check)
            val quietAt = lastInputAtMs + PERIOD_QUIET_MS
            val now = time.millis()
            if (listMotionMayDraw() || now < quietAt) { periodRecheck(maxOf(quietAt, now + 250) - now); return }
        }
        ms.periodInForce = want
        periodSamplesSinceChange = 0
        listBind.relisted()
        note("period $was → $want: steps measured up to ${"%.1f".format((stepWindow.maxOrNull() ?: 0L) / 1000.0)} ms " +
            "over the last ${stepWindow.size} motion(s) (×${PERIOD_MARGIN_MEASURED}); the entries are SET again, ${ms.t} frames × ${"%.0f".format(want * 1000.0 / 1024)} ms" +
            // where Auto's re-make for this period is floored at Scramble's noise + 1, said
            (ms.motion?.let { ms.autoFloorWords(it) } ?: ""))
    }

    /** Decisions AZ.4: the wrap's PLAY bytes and its END plan for the assemble. */
    internal class MainWrap(val play: ByteArray, val end: Compositor.EndPlan, val tag: Int)
    /** The last wrap PLAY sent — its tag and the end of the wait its held cells were given ([wrapSent]). */
    internal var wrapTagOut = -1
    internal var wrapHeldUntil = 0L
    // ------------------------------------------------------ Main's bound list (build C2, stage DM2)
    /**
     * Main's list staged on the glasses for local input (`FIRMWARE.md` §6.7 P9). While
     * BIND is in force and Main is in front — or behind the shell's clock screen, which wakes to Main (the
     * base staging only, [listBehindClock]) — the idle pump paints Main's staging from Main's own painters ([ListStaging]),
     * places its records — in the shared stage reserve at 160 KiB (the document's strips go; Reader stages again on its
     * return), in Main's own region at 256 ([CfwModes.mainRegion]) — and writes them through the stage lane; once the
     * count (field 17) has proven every one, `MainSurface.bound()` offers the list and the rules SET its entries. A row
     * whose picture changes is painted again and re-staged, paced per row ([ListBinding.RESTAGE_PACE_MS]), only while
     * no burst is open and nothing is in flight, and never under a table that still names what is written:
     * its band form goes into a free slot and the one item-table word that names it follows in the same flush (the
     * report's P names the slot drawn, before and after); its strip segments — on text rows its records, all that goes
     * there — go only with the list withdrawn — the rules'
     * CLEAR rides a flush between, since the idle step that writes never runs in a pump that flushes, and the SETs come
     * back after the write. A row older than Main's truth is not a reason to discard. A full re-stage (the layout,
     * the planes, the rows or the region changed, a row outgrew its slot) withdraws the list the same way. The envelope
     * is [ListBinding]'s.
     */
    internal val mainList: ListBind = object : ListBind(main, ListStaging.LIST) {
        override val listBind = ListBinding(listNo, ListStaging.ENTRIES)
        override val stageTag = "mainstage"
        override val who = "Main"
        override val listName = "Main's list"
        override val form = wm.damage.core.motion.ListForm.MAIN_BANDS
        /** Main's region moved (the atlas over it, another cache): its staging lies from the region's start. */
        override fun notKept(st: LinkState, ms: ListStaging): String? =
            if (st.cacheSize != ms.cacheSize || listBindRegion(st).first != ms.regionStart) "the session's cache or Main's region changed" else null
        override fun rows(): Int = mainRows().size
        override fun rowKey(index: Int): Any? = main.rowKey(index)
        override fun rowIdentity(index: Int): String? = main.rowIdentity(index)
        override fun inFront(): Boolean = mode == Mode.MAIN

        /** Main's planes as `updatePlanes` gives them while Main is in front with nothing over it: the list at the Global
         *  `Depth`, the band one notch nearer, never nearer than the screen plane (0 / 0 at Depth 0). Read from the setting,
         *  not the plane map, so a cover that drops the band's plane does not re-stage Main. */
        override fun listBindPlanes(): Pair<Int, Int> = settings.depth.let { d -> if (d == 0) 0 to 0 else d to maxOf(0, d - 4) }

        /** Where Main's records lie this session: its own region on a 256 KiB session with BIND in force — unless the atlas
         *  was laid out over it (an atlas made before BIND was armed: the shared reserve then); else the shared reserve. */
        override fun listBindRegion(st: LinkState): IntRange {
            val own = CfwModes.mainRegion(st.cacheSize, st.bind)
            val a = atlas
            return if (own.last + 1 < st.cacheSize && a != null && a.capacity > own.first) CfwModes.mainRegion(st.cacheSize, false) else own
        }

        /** Without it a wake waits on the clock with nothing of Main written (measured in his use: 42 s, then 12.4 s of
         *  notches drawn by the phone after the wake): the shell's own clock screen wakes to Main — its double tap always lands there
         *  (`exitSilent`, `DESIGN.md` §1.5) — so Main's base staging goes behind it, painted for the layout the wake brings
         *  ([listBindLayout]). The list stays unbound until Main is in front: the rules' list in front needs `Mode.MAIN`, and
         *  the wake's first flush SETs it (the return rule). A window's exclusive screen wakes to that window (§4.9):
         *  nothing of Main is staged there. */
        override fun listBehindClock(): Boolean = mode == Mode.SILENT

        /** The layout Main's staging is painted and kept for: the shell's own while Main is in front; elsewhere Main's OWN —
         *  [layoutFor] the settings, the one Main has when it is next in front (behind the clock the one its wake brings,
         *  `exitSilent`'s `syncLayout`: a height set while the clock shows is applied only there, so the staging is not
         *  dropped at the wake). The shell's `layout` follows the window in front, and nothing
         *  of Main's staging needs it while Main is not — its region is the cache's, its pictures are its own records and
         *  the atlas's changes clear the registry by themselves — so a window of another height or face in front keeps
         *  Main's staging, and a Global height or face change (Main's own layout) still drops it. */
        override fun listBindLayout(): Layout = if (mode == Mode.MAIN) layout else layoutFor(settings)

        /** Build ANIM (AV, AW.1): the motion the `Animations` rows ask for. */
        override fun motionInForce() = ListStaging.ScrollMotion(settings.scrollLength, settings.frames,
            wm.damage.core.motion.ScrollEffect.byId(settings.scrollEffect) ?: wm.damage.core.motion.ScrollEffect.DEFAULT,
            // `FIRMWARE.md` §14.9: Trails only with the row on and DamageCaps bit 20 reported (stage 5 is the pans' own gate)
            trails = settings.scrollTrails && transport.state.value.let { st -> st.damageContract >= wm.damage.core.wire.DamageMsg.CONTRACT &&
                st.damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_DECAY != 0 })
    }

    /**
     * One list the glasses hold for local scroll, as the shell keeps
     * it — its staging and binding ([listBind]), the [surface] that offers it, the space its records take this session
     * ([listBindRegion]), its planes, its motion and the key a staging is painted and refused for ([listBindPaintFor],
     * [listBindRefusedFor]) — with the shell's paths over it as its methods, at their places below: the poll
     * ([listBindPoll]), the pump ([pumpListBind]), the staging ([listBindStage]), a row's re-stage ([listBindRow]), the
     * pans' re-make and its poll ([listBindReprogram], [listBindReprogramPoll]), the drop ([listBindDrop]) and the period's
     * apply ([listPeriodApply]). Two instances: Main ([mainList]) and a window's list ([windowList]); which
     * holds slot 0 is [slot0]'s alone. The list's number and its entries' numbers are values (Main: list
     * 0, entries 0–2; the window list list 1 with entries 3–5; the wheel to be list 2 with 6–8), and the space is any range
     * of the cache it is given, from the region's start or below another tenant. What is Main's alone is its instance's: the
     * clock screen it is staged behind, its rows' keys and identities; its staging's form ([ListStaging]: the band forms, the
     * item table, the press, the stage-4 wrap record), the wrap's PLAY and the probe stay outside. Nothing here is new
     * state: the six questions are [ListBinding]'s, the measured period's are [stepWindow]'s. Loop-confined.
     */
    internal abstract inner class ListBind(val surface: ListSurface, val listNo: Int) {
        /** Main's one, or the window list's it speaks for now ([WindowListBind.cur]). */
        abstract val listBind: ListBinding
        /** Its journal notes' kind (`mainstage`, `liststage`), what they call it ("Main", "the window list")
         *  and its list ("Main's list", "the window list"). */
        abstract val stageTag: String
        abstract val who: String
        abstract val listName: String
        /** Its staging's form: Main's band forms, or a window's strip and pan slots alone ([ListStaging.assembleWindow]). */
        abstract val form: wm.damage.core.motion.ListForm
        /** Why its staging [ms] is no longer kept — the cache, its region, a tenant laid over it, another list in front — or
         *  null: the poll's, beside the layout, planes, rows, motion and form it compares for every instance. */
        abstract fun notKept(st: LinkState, ms: ListStaging): String?
        /** A note under its kind. */
        fun note(text: String) = journal.note(stageTag, text)
        /** What a staging is made for beyond its rows' keys (a window list's view), part of its paint's and refusal's key. */
        open fun stagingOf(): Any? = null
        /** For its notes: whose row its effect comes from (a window list: the app's own, or `Animations'` at
         *  "default"); null for Main, whose effect is always `Animations'`. */
        open fun effectFrom(): String? = null
        /** A staging [ms] was laid out and begun. */
        open fun began(ms: ListStaging) {}
        /** Staging [ms]'s records left the registry (a session start, a lapse, a clear), or its bytes went with it. */
        open fun lost(ms: ListStaging) {}
        open fun went() {}
        /** Where a staging of so many bytes ends (a window's list at stage 6: the map's word); null: its region's end. */
        open fun placing(region: IntRange): ((Int) -> Int)? = null
        /** A staging was refused ([listBindRefused]); [pt] its paint where every row was painted, else null. */
        open fun refused(pt: ListStaging.Paint?) {}
        /** Row [row]'s record passes its room ([why]) — true where the staging stands all the same (a window's list
         *  that was staged whole for one already, [WindowListBind.keepsOutgrown]); false: staged whole, as Main always. */
        open fun keepsOutgrown(row: Int, why: String): Boolean = false
        /** The rows it lists now. */
        abstract fun rows(): Int
        /** A row's key ([MainSurface.rowKey]: what a compose compares) and identity ([MainSurface.rowIdentity]: what carries
         *  its segment room into the next staging). */
        abstract fun rowKey(index: Int): Any?
        abstract fun rowIdentity(index: Int): String?
        /** Its window is in front (a staging is made and kept current only then, P9). */
        abstract fun inFront(): Boolean
        /** Whether [ms], ready by its books, may be on offer now. */
        open fun mayOffer(ms: ListStaging): Boolean = true
        /** Its records' space this session. */
        abstract fun listBindRegion(st: LinkState): IntRange
        /** Its planes: the list's disparity and the band's. */
        abstract fun listBindPlanes(): Pair<Int, Int>
        /** It is staged behind a screen that wakes to it: the base staging only, the list bound at the wake. */
        abstract fun listBehindClock(): Boolean
        /** The layout its staging is painted and kept for. */
        abstract fun listBindLayout(): Layout
        /** The motion its pans play. */
        abstract fun motionInForce(): ListStaging.ScrollMotion

        /** A staging the region could not hold, by what it was painted for: not painted again until one of those changes. */
        var listBindRefusedFor: String? = null
        /** Stagings refused this process (tests read it: a refused list is not painted again until what it was refused for
         *  changes). */
        var listBindRefusals = 0
        /** The staging being painted a row per loop turn (AF.8), the key it is painted for, and the atlas's versions at its
         *  start (a change means the paint met characters the atlas did not hold: painted again once it does). */
        var listBindPaint: ListStaging.Paint? = null
        var listBindPaintFor: String? = null
        var listBindPaintVersions: Pair<Any?, Any?>? = null
        /** The list that did not fit (a long one's window of 64; a whole one of 33 to 64 rows), and the window's
         *  size tried next. */
        var longFor: String? = null
        var longSize = RowWindow.SIZE
        /** The last reason it was not staged that the journal was told, cleared at a session start. */
        var listBindBlockedSaid: String? = null
        /** The last "cannot be staged" note (AF.6), said once per change of its reason; cleared at a session start and when
         *  it is staged (decisions AL.1). */
        var listBindRefusalSaid: String? = null
        var listBindWakeAtMs = 0L
        /** Pumps so far: a strip write goes in a later pump than the withdrawal that let the rules' CLEAR go first. */
        var listBindPumps = 0L
        /** The last "plays its fallback" note ([listBindPlaysNote]). */
        var listBindPlaysSaid: String? = null
        /** The reason Main is not on text rows last said, so it is said once per change. */
        var listBindRowsSaid: String? = null

        /**
         * The period follows the MEASURED step. Each complete motion of the bound list (its slot's local
         * instances and the wrap's) gives its largest step time; the last [PERIOD_WINDOW] are kept. The period in force is
         * raised as soon as the window's maximum × [PERIOD_MARGIN_MEASURED] needs more ticks, and lowered — to what it needs,
         * never below the staging's own period — only after [PERIOD_QUIET_MS] with no input, by [PERIOD_LOWER_MIN] ticks
         * or more, with no instance open and no burst. Clamped to the engine's 16..128. Applied with no burst open: new SETs
         * (the records kept); under Auto the pans are then re-made in idle for the steps the new period gives
         * (`listBindReprogram`) — with no spare pan slot their T is kept and a longer period runs the motion longer.
         */
        val stepWindow = ArrayDeque<Long>()
        var periodSamplesSinceChange = 0
    }

    // ------------------------------------------------------ K1-2 stage 3: a window's list, bound (glasses list 1)
    /** What a window list's staging is of (its key, less the effect — an effect change keeps
     *  the staging — and less what the poll compares on the staging itself: its rows, layout, planes and space): the
     *  window, its list level (Settings' `listLevel`: the adjust level is a cover, not a level) and its `ListModel` by
     *  identity (Settings' categories and a category's rows share one). Not its title:
     *  a 4-second notice in a window's title (Files, Torrents, Feed, Music, Games) or Music's queue title
     *  at every track would drop and stage an unchanged list twice; a different list under the same key (Files' sibling
     *  folders of one size, a deep link to another category) is the compose compare's ([WindowListBind.composeCompare]:
     *  every row it compares drawing otherwise is a new staging). [title] rides for the notes only. */
    internal data class WindowListView(val window: String, val level: Int, val model: ListModel) {
        /** The title when it was read — not part of the key (not in the constructor: no part of equality). */
        var title: String = ""
        /** For the notes: "settings level 2 'global'". */
        fun words(): String = "$window level $level${if (title.isNotEmpty()) " '$title'" else ""}"
    }

    /** A window's list in front: [w]'s `ListView` [v] (one per call) of two rows or more — a list of one row is not bound,
     *  its notch does nothing (the spec §1) — and what it is ([id]). */
    internal class WindowFront(val w: DamageWindow, val v: WindowView.ListView, val id: WindowListView,
                               /** A document in front ([docFront]): [v] is then its lines as a list. */ val doc: DocFront? = null)

    /** A document as the list in front (`FIRMWARE.md` §7.11 "A document"): its view and its lines' shape. */
    internal class DocFront(val v: WindowView.DocView, val shape: wm.damage.core.motion.DocShape)

    /** The window's list in front, or null (Main, the clock, an exclusive screen, any view that is not a list of 2+ rows) —
     *  inside a pump the turn's ([frontOfTurn]), elsewhere (a handler, a test's read) as it is now. */
    internal fun windowFront(): WindowFront? = frontOfTurn.let { if (it != null) it.front else windowFrontNow() }

    /** (Measured without it: about 19 evaluations a pump with Settings'
     *  Global in front, each the window's `view()`, `rowCount()` and `title()`, which Settings answers by building its rows
     *  again): the window list in front worked out ONCE a pump, at its start — after the turn's message is handled — and
     *  read by every holder, surface and rule the pump asks. The mode, the window and its list level change only in a
     *  turn's handler, never inside its pump. Null outside a pump. */
    internal class FrontOfTurn(val front: WindowFront?)
    internal var frontOfTurn: FrontOfTurn? = null

    internal fun windowFrontNow(): WindowFront? {
        if (mode != Mode.WINDOW) return null
        return current?.let { frontOf(it) }
    }

    /** [w]'s list as it would stand in front, whatever is in front now. */
    private fun frontOf(w: DamageWindow): WindowFront? {
        val view = w.view()
        if (view is WindowView.DocView) return docFront(w, view)
        val v = view as? WindowView.ListView ?: return null
        if (v.rowCount() < 2) return null
        return WindowFront(w, v, WindowListView(w.id, if (w === settingsWindow) settingsWindow.listLevel() else w.levelDepth(), v.model).also { it.title = w.title() })
    }

    /** The last reason a document the glasses may draw stays unbound, said once per change (`liststage`). */
    private var docUnboundSaid: String? = null

    /** `FIRMWARE.md` §7.11 "A document": [v] as the list in front — its lines as rows, its top line the cursor (the
     *  `DocModel`'s own `ListModel`, so the key holds while the model does) — where text rows are in force (ladder stage
     *  6: below it a document is never a list in front), it lets the glasses draw its notches with no reason against it
     *  ([WindowView.DocView.unbound], said), its scroll acceleration is off (a SET's step is one number: with it on the
     *  phone draws every notch, said), and a window of its lines stands round the top line (none where a line in view is one
     *  the glasses may not stage — a figure's frame before its pixels land, a failed decode — or in a run too short for a
     *  notch: its notches are then the phone's, and nothing waits for it — §8.9 "A document on text rows"). Its tap is report-only: the stock tap reaches [WindowView.DocView.onTap] as today. A
     *  document with an end hook ([WindowView.DocView.onPastEnd], Tmux's history) is a list of its lines less the last:
     *  the notch that reaches its last top line lands outside the count, the staged edge, and the phone runs the hook. */
    private fun docFront(w: DamageWindow, v: WindowView.DocView): WindowFront? {
        if (!windowRowsInForce()) return null
        val visible = kit.visibleLines(layoutOf(w), v)
        val why = if (v.local && v.accel()) "${w.id}'s document is not bound — its scroll acceleration is on, and an entry's step is one number: the phone draws every notch"
            else v.unbound()?.let { "${w.id}'s document is not bound — $it: the phone draws every notch" }
        if (why != docUnboundSaid) { docUnboundSaid = why; if (why != null) journal.note("liststage", why) }
        if (!v.local || why != null || visible < 1) return null
        val shape = wm.damage.core.motion.DocShape(v.lineHeight, visible, v.stepLines().coerceAtLeast(1))
        val lines: () -> Int = if (v.onPastEnd != null) { { v.lineCount() - 1 } } else v.lineCount
        RowWindow.docAt(lines(), visible, v.model.topLine, RowWindow.SIZE, shape.step, v.textLine) ?: return null
        val rows = WindowView.ListView(v.model.lines, lines, { g, i, r, _ -> v.paintLine(g, i, r) }, { _, _, _ -> }, { _ -> v.onTap() })
        return WindowFront(w, rows, WindowListView(w.id, w.levelDepth(), v.model.lines).also { it.title = w.title() }, DocFront(v, shape))
    }

    /** A window's planes as `updatePlanes` gives them while it is in front with nothing over it: its content at the app's
     *  `Depth` (else Global's), the band one notch nearer, never nearer than the screen plane (0 / 0 at Depth 0). */
    private fun windowPlanes(w: DamageWindow): Pair<Int, Int> = settings.appDepthOf(w.id).let { d -> if (d == 0) 0 to 0 else d to maxOf(0, d - Geometry.X_STEP) }

    /** The window list's staging is of the view in front, as it is now — its key whole (the spec §5.1): the view, its row
     *  count, the layout and the planes. What [WindowListSurface.bound] and [slot0] ask; the poll drops a staging that
     *  stops matching while its view is in front, and keeps it while another screen is (kept across Main). */
    internal fun windowListMatches(): Boolean {
        val ms = windowList.listBind.staging ?: return false
        val f = windowList.stagedFront() ?: return false
        if (windowList.cur.other) return false                                                 // back under another title, not yet compared
        return f.v.rowCount() == ms.total && layout == ms.layout && windowPlanes(f.w) == (ms.listD to ms.bandD) && f.doc?.shape == ms.docShape &&
            ms.window.let { w -> w == null || w.cursorOf(f.v.model.cursor) != null }       // the cursor among the bound rows
    }

    /**
     * A window's list staged on the glasses
     * and bound as glasses list 1 (entries 3–5, slot 0) in the window form ([ListStaging.assembleWindow]: its strip and two
     * pan slots, no band forms, no item table, a report-only tap) while it is in front at ladder stage 5 on a 256 KiB
     * session — below that nothing of it is sent ([pumpWindowList]). Its space is Main's region from the wheel's block's
     * base ([wheelBase]) down to Main's staging's end: Main wins an overlap, and a list already staged where the block goes
     * yields (`wheelPlace`, the one place a block is laid out). Kept while Main, the clock or a screen that is not a list is in front (Settings →
     * Main → Settings writes nothing); another list in front replaces it; a row count, layout or planes change of its own
     * view makes a new staging (a new mark). Its effect is its app's own `Scroll effect` ("default": `Animations`'; Settings' lists
     * `Animations`', [motionInForce]), played on the window form as [wm.damage.core.motion.ScrollEffects.playsFor] gives it
     * (an effect outside [wm.damage.core.motion.ScrollEffects.WINDOW_EFFECTS] plays its fallback); an effect change re-makes its pans alone, as Main's. Its rows' keys are null: a changed row
     * is found by the compose compare ([composeCompare]) and the round-robin. Notes under `liststage`.
     */
    internal inner class WindowListBind : ListBind(WindowListSurface({ windowList.viewNow()?.v }, { windowListMatches() }, { windowList.listBind.staging?.window }), WindowListCheck.LIST) {
        // ---- C4 K4c (§8.9 "Resident lists"; the envelope: `C4-K4c-built.md` 1, 2 and 6)
        private val books = ListBinding.Books()
        /** One window's list on the glasses at ladder stage 6: its binding and what is kept for it alone. */
        inner class Resident {
            val bind = ListBinding(WindowListCheck.LIST, WindowListCheck.ENTRIES, books)
            /** The staging and the view it was made for (set when it is staged; the pair holds only while that staging stands). */
            var stagedFor: Pair<ListStaging, WindowListView>? = null
            fun view(): WindowListView? = stagedFor?.takeIf { it.first === bind.staging }?.second
            var wholeFor: WindowListView? = null
            val outgrownSaid = HashSet<Int>()
            var allChangedFor: WindowListView? = null
            /** §8.9 "A return": back under another title than its view had when it was parked, and not yet
             *  compared — not offered ([windowListMatches]) until a compose has compared it, and any row or band that draws
             *  otherwise then is another list under the same key ([composeCompare]). Never a document: its model alone names it, its title
             *  may name its page, and a return at a line the glasses may not stage is compared by no compose. */
            var other = false
            /** Its screen was left (Main, the clock, another list, an adjust level) since a compose last compared it: that compose is its return's
             *  ([returned]); until then it is not offered, painted or written. A document in its own place is not away, whatever line of it is
             *  in view ([docHere]). Only where text rows are in force ([toFront]). */
            var away = false
            /** A long list's rebase in hand ([rebaseStep]). */
            var rebase: Rebase? = null
        }

        /** §8.9 "A long list", *the rebase*: the window the cursor asks for, the slots of the rows it gains
         *  and their paint, one a loop turn; [sent]: their write was submitted. */
        inner class Rebase(val to: RowWindow, val slots: List<Int>, val paint: ListStaging.Paint, val atlas: Pair<Any?, Any?>, val paints: Int) { var sent = false }

        /** One idle step of a rebase of the staging in front, or null where none is due: painted, withdrawn, written; offered again
         *  by the poll once the write is counted ([ListBinding.patchCounted]). */
        suspend fun rebaseStep(st: LinkState, ms: ListStaging): Boolean? {
            val w = ms.window ?: return null
            val b = listBind
            val v = viewNow()?.v ?: return null
            val ct = cachedText ?: return null
            val quiet = !listBindBurstOpen() && !listMotionMayDraw()
            val out = b.withdrawnFor == ListBinding.REBASE
            var rb = cur.rebase
            if (rb?.sent == true) return false                                  // its write is on its way, or waits for the count
            if (rb != null && rb.to.cursorOf(v.model.cursor) == null) { rb = null; cur.rebase = null }       // the cursor went past it: another
            if (rb == null) {
                if (!out && (!quiet || b.withdrawnFor != null || b.patches.isNotEmpty() || b.reprogram != null)) return null
                val to = w.due(v.model.cursor) ?: if (out) w.at(w.first) else return null
                rb = rebaseOf(w, to, v, ct, 0)
            }
            if (!rb.paint.done) {
                try { rb.paint.step(listBindRelay()) } catch (e: wm.damage.core.geom.LintError) {
                    listBindDrop("row ${rb.to.rowOf(rb.slots[rb.paint.next])} cannot be painted for the window's move: ${e.message}")
                    return true
                }
                post(Msg.Pump)
                return true
            }
            if (rb.atlas != ct.wantVersion to ct.seenVersion && rb.paints < ListBinding.PAINTS_MAX) {
                rebaseOf(w, rb.to, v, ct, rb.paints + 1)                        // the atlas first, then its rows again
                post(Msg.Pump)
                return true
            }
            if (!quiet) return false
            if (!out) {
                b.withdraw(ListBinding.REBASE, listBindPumps)
                surface.offered = null
                note("withdrawn — the cursor at row ${v.model.cursor} of ${w.total} nears the end of the window's rows: ${rb.slots.size} row(s) go once the entries are cleared; a notch until it is offered again is the phone's")
                post(Msg.Pump)
                return true
            }
            if (listBindPumps <= b.withdrawnAtPump) return false
            val t0 = time.nanos()
            val r = when (val x = ms.rebase(rb.to, rb.slots, rb.paint, ct)) {
                is ListStaging.Restage.Changed -> x
                is ListStaging.Restage.Outgrown -> { listBindDrop("a full staging is owed, round the cursor: ${x.why}"); return true }
                ListStaging.Restage.Same -> return null
            }
            val rec = StagedRecord(ListStageKey(ms, ListBinding.REBASE_KEY, "the window's move", "$who's"),
                Gray8(1, 1), ByteArray(r.bytes).also { o -> var at = 0; for (x in r.writes) { x.bytes.copyInto(o, at); at += x.bytes.size } }).also { it.off = r.writes.first().off }
            stage.records[rec.key] = rec
            rb.sent = true
            val mine = cur
            stageSubmit(rec, st, r.writes.map { it.off to it.bytes }, mayGo = { !listBindBurstOpen() && !listMotionMayDraw() }) {
                if (b.staging !== ms) return@stageSubmit
                b.rebased(r, rec, time.millis())
                mine.rebase = null
                stageRecount()
                note("window moved — ${rb.slots.size} row(s) written, ${r.bytes} B with ${if (ms.docShape != null) "the row table" else "the two tables"}: rows ${w.rowOf(w.slotAt(0))}.. of ${w.total}, the cursor's in the middle; " +
                    "offered under a new mark once counted; ${b.rebases} move(s); made in ${"%.0f".format((time.nanos() - t0) / 1e6)} ms to the booking")
                post(Msg.Pump)
            }
            return true
        }

        private fun rebaseOf(w: RowWindow, to: RowWindow, v: WindowView.ListView, ct: wm.damage.core.comp.CachedText, paints: Int): Rebase {
            val slots = w.gained(to)
            val doc = listBind.staging?.docShape
            return Rebase(to, slots, ListStaging.Paint(layout, to.view(v, slots), kit, bands = doc == null, runs = ct, rowsPaint = true, doc = doc), ct.wantVersion to ct.seenVersion, paints).also { cur.rebase = it }
        }
        /** The list this holder speaks for — its binding is [listBind] — and the others staged beside it (none below stage 6). */
        var cur = Resident()
            private set
        val parked = ArrayList<Resident>()
        override val listBind: ListBinding get() = cur.bind
        fun stagings(): List<ListStaging> = (parked + cur).mapNotNull { it.bind.staging }
        fun stagedWords(ms: ListStaging): String = (parked + cur).firstOrNull { it.bind.staging === ms }?.view()?.words() ?: "a window"

        private fun park() {
            parked += cur
            cur.wholeFor = null; cur.outgrownSaid.clear()
            cur.allChangedFor = null; cur.other = false                      // what comes back under the key may be another list
            cur.away = true; cur.bind.hold(emptyList(), 0L)
            listBindPaint = null                                            // a paint in hand is the list's that leaves (its key holds no title)
            if (cur.rebase?.sent != true) cur.rebase = null
            surface.offered = null
            cur = Resident()
        }

        /** The list in front is the one spoken for: at a compose of a window and at each poll. One resident comes back with no
         *  write — offered at once where its records are counted (its SETs ride the act's frame, as a list kept across Main's
         *  do) and the act's compose finds its rows as they are ([returned]), its rows painted again in idle — and the list that was in
         *  front stays beside it. */
        fun toFront() {
            if (!windowRowsInForce()) return
            // a staged document with a line in view the glasses may not stage is no list in front, but its screen was not left: the phone's notch
            // off that line composes nothing, so no compare would ever take the mark away. One parked comes back with the return itself, for the
            // same reason: at that notch it would be a return no compose follows
            val here = if (inFront() || stagings().none { it.docShape != null }) null else docHere()?.takeIf { d -> (parked + cur).any { it.view() == d } }
            if (!inFront()) {
                cur.away = here == null || cur.view() != here
                // no compose compares a return here ([returned]), so the pans are asked here: another motion's go off offer until they are re-made
                if (!cur.away && cur.bind.staging?.motion != motionInForce()) surface.offered = null
            }
            val id = windowFront()?.id ?: here ?: return
            val mine = cur.view()
            if (mine == id) {
                if (!cur.other) mine.title = id.title                       // the title its view has in front, kept to date (not before it was compared)
                residents.use(cur)                                          // opened after it was the last one staged behind Main
                return
            }
            val back = parked.firstOrNull { it.view() == id }
            if (mine == null && back == null) return                        // nothing staged here: the next staging is this list's
            if (mine != null) park()
            if (back == null) return
            parked -= back
            cur = back
            listBindPaint = null                                            // as in [park]: one begun for a list that was never staged
            back.other = back.bind.staging?.docShape == null && back.view()?.title != id.title
            residents.use(back); residents.returns++
            stepWindow.clear(); periodSamplesSinceChange = 0                // decisions BF: the measured steps are the list's own
            back.bind.recheckAll()
            surface.offered = back.bind.list?.takeIf { transport.state.value.bind && back.bind.ready }
            note("back — ${id.words()}: ${back.bind.staging?.bytes} B resident at ${back.bind.staging?.start}..${back.bind.staging?.end}, " +
                (if (back.bind.counted) "nothing written" else "${back.bind.records.count { it.state == StagedRecord.State.WANTED }} of ${back.bind.records.size} record(s) still to write, the rest to be counted") +
                (if (back.other) "; under another title: offered once compared" else "") + "; ${parked.size} list(s) beside it")
        }

        /** §8.9 "A return": the compose that compared the list back in front found [rows] drawing otherwise than their records. A notch before
         *  they are written would move the old rows, so the list is off offer until they are, and the notches are the phone's; the same
         *  while its pans are another motion's than the one asked ([mayOffer]). Rows as they are: offered as it stands. */
        private fun returned(ms: ListStaging, rows: List<Int>) {
            cur.away = false
            listBind.hold(rows, time.millis())
            listBindReprogramPoll()                                         // pans counted while it was covered are in force from here (or the staging goes, and the hold with it)
            val pans = ms.motion != motionInForce()
            if (rows.isEmpty() && !pans) return
            surface.offered = null
            note("not offered yet — " + listOfNotNull(rows.size.takeIf { it > 0 }?.let { "$it row(s) on screen draw otherwise than their records: written first" },
                "its pans are ${ms.motion?.words()}, ${motionInForce().words()} asked: re-made first".takeIf { pans }).joinToString("; ") + "; a notch until then is the phone's")
            post(Msg.Pump)
        }

        /** Beyond the books ([ListBinding.ready]): not before the compose of its return; and a list not on offer is not put there inside a
         *  run (no LIST or SET of a list staged under it: an offer standing at the act, a kept staging's, stays) nor with the pans of
         *  another motion than the one asked. */
        override fun mayOffer(ms: ListStaging): Boolean = !(cur.away && inFront()) && (surface.offered != null || transition == null && ms.motion == motionInForce())

        /** Each poll: the lists beside the one spoken for, against the registry, the session, Main's staging and the rules. */
        fun parkedPoll(st: LinkState) {
            for (p in parked.sortedByDescending { residents.usedAt(it) }) {
                val ms = p.bind.staging
                val gone = (p.bind.records + p.bind.patches.map { it.record }).firstOrNull { stage.records[it.key] !== it }
                val why = when {
                    ms == null -> "nothing staged"
                    gone != null -> "$gone left the stage registry (the stage notes say why)".also { lostOne(p) }
                    !windowRowsInForce() -> "text rows are no longer in force"
                    else -> elsewhere(st, ms)
                } ?: continue
                parkedDrop(p, why)
            }
        }

        fun parkedDrop(p: Resident, why: String) {
            val words = p.view()?.words()
            parked -= p
            bindingGoes(p.bind)
            residents.left(p)
            note("left the cache — $words: $why")
        }
        override fun went() = residents.left(cur)

        /** The views whose records left the registry, staged again while Main is in front (§8.9 "After a session's start"), the
         *  most recently used first ([again]). */
        private val lostViews = ArrayList<Pair<Long, WindowListView>>()
        private fun lostOne(p: Resident) {
            val id = p.view() ?: return
            if (p.bind.staging?.textRows == null) return
            lostViews.removeAll { it.second == id }
            lostViews += (residents.usedAt(p) ?: 0L) to id
            lostViews.sortByDescending { it.first }
        }
        override fun lost(ms: ListStaging) = lostOne(cur)

        /** The view being staged again behind Main: this holder's front for the length of one idle step ([stageAgain]). */
        private var behind: WindowFront? = null

        /** One idle step for [lostViews], after everything of Main's, the wheel's and a window's in front: Main in front with
         *  nothing over it and its own staging counted or refused. A view its window no longer shows is left out; any gesture
         *  goes first, as before every step of the idle pump. */
        suspend fun stageAgain(st: LinkState): Boolean {
            val id = lostViews.firstOrNull()?.second ?: return false
            if (mode != Mode.MAIN || listCovered() || transition != null || !windowRowsInForce()) return false
            if (!mainList.listBind.counted && mainList.listBindRefusedFor == null) return false
            val f = windows.firstOrNull { it.id == id.window }?.let { frontOf(it) }?.takeIf { it.id == id && !(it.w === settingsWindow && settingsWindow.isAdjusting) }
            if (f == null || parked.any { it.view() == id } || cur.view() == id && cur.bind.counted) {
                lostViews.removeAt(0)
                post(Msg.Pump)
                return true
            }
            if (cur.view().let { it != null && it != id }) park()
            behind = f
            return try { pumpListBind(st) } finally { behind = null }
        }
        internal fun lostForTest(): List<String> = lostViews.map { it.second.window }

        /** At stage 6 the map's word: where a staging of so many bytes ends, the lists to leave for it noted ([placed], carried
         *  out once the staging is made); a [ListWaits] where only a motion that may draw keeps the room from it. §8.9
         *  "After a session's start": a staging behind Main evicts nothing — a place that would is [ListStays]. */
        private var placed: ResidentRows.Place? = null
        override fun placing(region: IntRange): ((Int) -> Int)? = if (!windowRowsInForce() || region.isEmpty()) null else { need ->
            // a dead document's room is free for this one's place: it leaves first, so no live list is evicted in its stead
            if (docNow() != null) frontNow()?.id?.let { deadDocumentsLeave(it) }
            placed = residents.place(need, region)
            val waits = placed == null && residents.waits(need, region)
            if (behind != null && (waits || placed?.evicted?.isNotEmpty() == true)) { placed = null; throw ListStays() }
            placed?.end ?: if (waits) throw ListWaits() else region.last + 1
        }
        /** [ListStays]: the view staged behind Main is left to its opening. Nothing is kept of the refusal: opened, it evicts as any. */
        fun staysOut() {
            val id = behind?.id ?: return
            lostViews.removeAll { it.second == id }
            note("not staged again behind Main — ${id.words()}: no room without evicting a list; staged when it is opened")
        }
        /** A staging of this holder's that waits for a motion's end, by its paint's key: said once. */
        var waitsFor: String? = null

        private fun frontNow(): WindowFront? = behind ?: windowFront()

        override val stageTag = "liststage"
        override val who = "the window list"
        override val listName = "the window list"
        /** A window's list's form, or a document's where the view the staging is (to be) made of is one. */
        override val form: wm.damage.core.motion.ListForm get() = viewNow()?.let { if (it.doc != null) wm.damage.core.motion.ListForm.DOCUMENT else null }
            ?: listBind.staging?.form?.takeIf { it == wm.damage.core.motion.ListForm.DOCUMENT } ?: wm.damage.core.motion.ListForm.STRIP_WINDOWS
        /** The document in front or being staged, or null. */
        fun docNow(): DocFront? = viewNow()?.doc
        val stagedFor: Pair<ListStaging, WindowListView>? get() = cur.stagedFor

        override fun stagingOf(): Any? = frontNow()?.id
        override fun began(ms: ListStaging) {
            val r = cur
            r.stagedFor = frontNow()?.let { ms to it.id }; refusedRows = null
            if (stagedFor?.second != r.allChangedFor) r.allChangedFor = null
            if (stagedFor?.second != r.wholeFor) r.wholeFor = null
            r.outgrownSaid.clear()
            r.rebase = null; r.other = false; r.away = false
            waitsFor = null
            if (behind == null) lostViews.removeAll { it.second == stagedFor?.second }        // behind Main the view stays until it is counted ([stageAgain])
            if (!windowRowsInForce()) return
            placed?.evicted?.forEach { h -> residents.evictions++; h.leave("evicted, its room is ${stagedFor?.second?.words()}'s (${residents.holders.size} resident)") }
            placed = null
            // §8.9 "Placing and eviction": staged again behind Main it keeps its own last use
            residents.hold(r, ms.start until ms.end, behind?.let { b -> lostViews.firstOrNull { it.second == b.id }?.first }) { why -> parkedDrop(r, why) }
        }

        /** §8.9 "Resident lists": every way into a document makes a fresh model, so a document parked beside another of
         *  its window and level is never in front again — its staging leaves before [id]'s is placed ([placing]: its room
         *  is then free, and no live list is evicted in its stead), as a parked list's drop: a write into its bytes still
         *  waits while a motion may draw from them (`stageHeld`). One that comes back under its own key (a window that
         *  returns) is never parked beside its own key's staging. */
        private fun deadDocumentsLeave(id: WindowListView) {
            parked.filter { p -> p.bind.staging?.docShape != null && p.view().let { it != null && it != id && it.window == id.window && it.level == id.level } }
                .forEach { parkedDrop(it, "another document of its window and level is staged (${id.words()}): it is never in front again") }
        }

        /** §8.9 "A window's changed row": the view staged whole for a record past its room — once while it stays in
         *  front: a list whose rows outgrow their room again and again (a folder of pictures, a thumbnail a row he rests on)
         *  is not staged whole at each. Cleared when another view is staged ([began]). [outgrownSaid]: the rows kept since,
         *  each said once a staging. */
        override fun keepsOutgrown(row: Int, why: String): Boolean {
            if (listBind.staging?.textRows == null) return false
            val id = stagedFor?.second ?: return false
            if (id != cur.wholeFor) { cur.wholeFor = id; return false }
            if (cur.outgrownSaid.add(row)) note("row $row keeps its staged record, and the phone repaints it after a notch — $why; this list was staged whole for one already")
            return true
        }

        /** A staging refused with every row painted — each row form's
         *  hash ([rectHash]), the view and the layout it was painted for. A compose of that view that shows one of those rows
         *  drawing otherwise tries the staging again ([composeCompare]); nothing else does but what its key holds (the
         *  layout, planes, rows, space, motion). Cleared when a staging is begun; replaced at the next refusal. */
        private var refusedRows: Triple<IntArray, WindowListView, Layout>? = null
        override fun refused(pt: ListStaging.Paint?) {
            frontNow()?.let { f -> lostViews.removeAll { it.second == f.id } }              // in front too: one refused there would hold the others back
            refusedRows = pt?.let { p -> frontNow()?.id?.let { id -> Triple(IntArray(p.n) { i -> p.rowForms[i]!!.let { g -> rectHash(g, 0, 0, g.w, g.h) } }, id, p.layout) } }
        }

        /** The band's picture at the last compose compared — what it was compared for (the staging, or the
         *  refused rows), the row under the band and the band's hash. */
        private var bandSeen: Triple<Any, Int, Int>? = null
        /** Decisions CY: the staging whose every row a compose compared drew otherwise — [notKept] drops it (held by
         *  identity: a new staging is never it). */
        private var allChanged: ListStaging? = null
        private var allChangedWhat = ""
        /** The view an every-row-changed drop was made for, kept until
         *  another view is staged ([began]) — a second every-row-changed of that same view is a live list (Torrents' speed
         *  in each downloading row), whose rows go one at a time with the staging and its mark kept. The resident
         *  list's ([Resident.allChangedFor]); cleared when it is parked — what comes back under its key may be another. */

        /**
         * At a compose of the window whose list this holds, the rows its paint just made beside the band are compared with the
         * staged copy ([ListStaging.stagedRowIs]) — a row drawing otherwise is painted again in idle and re-staged by
         * withdrawal ([ListBinding.differs]; the round-robin finds the rows off screen) — and the band's picture with the
         * last compose's for the same row under it: the band paints the lens form, not the row form the strip holds, so a
         * change there with the row unmoved is that row's own (an adjusted value) and marks it the same way. A reorder is
         * found as row changes (no identity is known); every row compared drawing otherwise is another list
         * under the same key (the title is no part of it) — the poll drops the staging and the next is a new
         * one ([notKept]) — once per view (a second time it is a live list, kept, its rows one at a time).
         * For a staging the space refused, a row drawing otherwise than its refused paint tries the staging again (the
         * key is what the rows draw; a row count the form cannot take is refused before any paint, and
         * keeps no rows to compare). Bytes the paint already
         * made, loop-only; the only state is [bandSeen].
         */
        fun composeCompare() {
            toFront()
            val ms = listBind.staging
            val f = (if (ms != null) stagedFront() else windowFront()) ?: return
            if (contentWindow() !== f.w) return
            // a document's picture lines this compose sent coarse are compared by the fill's compose, which owes nothing — and which a notch
            // before it takes away, so a return ends here: nothing held, its pans still asked
            if (f.doc != null && docFillOwed) { if (ms != null && cur.away) returned(ms, emptyList()); return }
            val l = layout
            val rr = refusedRows?.takeIf { ms == null && it.second == f.id && it.third == l && it.first.size == f.v.rowCount() }
            val ref: Any = (if (ms != null && ms.layout == l) ms else rr?.first) ?: run { bandSeen = null; return }
            val g = comp.composed
            val c = f.v.model.cursor
            var retry = false
            var compared = 0
            val off = ArrayList<Int>()                   // the rows on screen that draw otherwise than their records
            val win = ms?.window                         // a long list's rows by their slots
            val doc = f.doc
            // a document's visible lines, each against its staged record (§8.9 "A document on text rows"); it has no band
            if (doc != null && ms != null) {
                val b = doc.shape.body(l)
                for (i in 0 until doc.shape.visible) {
                    val s = win?.slotOf(c + i) ?: continue
                    val same = ms.stagedRowIs(s, g, b.x, b.y + i * doc.shape.lineH) ?: continue
                    compared++
                    if (!same) { off += s; listBind.differs(s) }
                }
            } else if (doc == null) kit.visibleRows(l, f.v.rowCount(), c) { listRow, r ->
                val row = if (win == null) listRow else win.slotOf(listRow) ?: return@visibleRows
                if (ms != null) {
                    val same = ms.stagedRowIs(row, g, r.x, r.y) ?: return@visibleRows
                    compared++
                    if (!same) { off += row; listBind.differs(row) }
                } else if (rr!!.first[row] != rectHash(g, r.x, r.y, r.w, r.h)) retry = true
            }
            // every row compared drawing otherwise is another list under
            // the same key (the title is no part of it) — the poll drops the staging and the next is a new one with a new
            // mark ([notKept]), not every row's re-stage
            // once per view — a second time with no other view staged between, it is a live list: its rows,
            // each marked above, go one at a time and the staging and its mark are kept
            if (ms != null && compared > 0 && off.size == compared && allChanged !== ms && f.id != cur.allChangedFor) { allChanged = ms; allChangedWhat = "every row"; cur.allChangedFor = f.id; post(Msg.Pump) }
            // on text rows the band itself is staged, so it is compared with its picture, as the rows are
            val cs = if (win == null) c else win.slotOf(c)
            val bandIs = if (cs == null) null else ms?.stagedBandIs(cs, g, l.lens.x, l.lens.y)
            // §8.9 "A return": back under another title, one row or the band drawing otherwise is enough
            if (ms != null && cur.other) {
                cur.other = false
                // nothing compared (the cursor outside a long list's window) says nothing for it
                if ((compared == 0 || off.isNotEmpty() || bandIs == false) && allChanged !== ms) {
                    allChanged = ms; cur.allChangedFor = f.id
                    allChangedWhat = "${off.size} of $compared row(s)${if (bandIs == false) " and the band" else ""}, back under another title,"
                }
                post(Msg.Pump)
            }
            if (ms != null && cur.away && inFront() && allChanged !== ms) returned(ms, if (bandIs == false) off + cs!! else off)
            if (doc != null) { bandSeen = null; return }
            if (cs == null) return
            if (bandIs != null) { if (!bandIs) listBind.differs(cs); bandSeen = null; return }
            val band = rectHash(g, l.lens.x, l.lens.y, l.lens.w - Layout.RAIL_W, l.lens.h)
            val b = bandSeen
            if (b != null && b.first === ref && b.second == c && b.third != band) { if (ms != null) listBind.differs(c) else retry = true }
            bandSeen = Triple(ref, c, band)
            if (retry) { listBindRefusedFor = null; refusedRows = null; bandSeen = null; post(Msg.Pump) }
        }

        /** The screen in front is no longer [place], the one the list told in front stood
         *  in ([localPlaceNow], as this holder may speak for another list by now) — another window, another level, or
         *  no list of two rows or more; a cover, the adjust level, a withdrawal, a drop of the same view or a title change are
         *  not. */
        fun screenLeft(place: Any?): Boolean = windowFront()?.id.let { it == null || it != place }

        /** The view its staging is of, when that view is in front; null otherwise (another view, none, no staging). */
        fun stagedFront(): WindowFront? {
            val sf = stagedFor ?: return null
            if (sf.first !== listBind.staging) return null
            return windowFront()?.takeIf { it.id == sf.second }
        }

        /** The view in front for a staging to be made, or the staged view in front — null while the staging stands for
         *  another screen (kept: its own rows, layout and planes are then what it was made for). The surface's view: a
         *  staging is never painted again from a view it is not of. */
        fun viewNow(): WindowFront? = behind?.takeIf { b -> cur.view().let { it == null || it == b.id } } ?: if (listBind.staging == null) windowFront() else stagedFront()

        override fun rows(): Int = viewNow()?.v?.rowCount() ?: listBind.staging?.total ?: 0
        override fun rowKey(index: Int): Any? = null
        override fun rowIdentity(index: Int): String? = null
        override fun inFront(): Boolean = behind != null || windowFront() != null && !(current === settingsWindow && settingsWindow.isAdjusting)
        override fun listBehindClock(): Boolean = false
        override fun listBindLayout(): Layout = listBind.staging?.takeIf { viewNow() == null }?.layout ?: behind?.let { layoutOf(it.w) } ?: layout
        override fun listBindPlanes(): Pair<Int, Int> = viewNow()?.let { windowPlanes(it.w) } ?: listBind.staging?.let { it.listD to it.bandD } ?: (0 to 0)
        /** `Animations`' length and frames, and the effect of the app whose
         *  list it is — its own `Scroll effect` row, `Animations`' at "default"; Settings' own lists play `Animations`'. A
         *  change re-makes the pans alone (the poll, [listBindReprogram]): the staging is kept. */
        override fun motionInForce(): ListStaging.ScrollMotion {
            val g = mainList.motionInForce()
            val id = appId()?.takeIf { it != settingsWindow.id } ?: return g
            return g.copy(effect = settings.scrollEffectOf(id))
        }

        /** The window whose list it is: the view its staging is of (in front or kept), or the list in front before one is
         *  made; null with neither. */
        fun appId(): String? = viewNow()?.w?.id ?: stagedFor?.takeIf { it.first === listBind.staging }?.second?.window

        override fun effectFrom(): String {
            val id = appId()?.takeIf { it != settingsWindow.id } ?: return "Animations'"
            val name = windows.firstOrNull { it.id == id }?.name ?: id
            return if (settings.appStyle(id).scrollEffect == "default") "Animations', the row of $name at default" else "the row of $name"
        }

        /** From the wheel's block's base down to Main's staging's end in Main's own region (Main wins);
         *  the region's start where Main has no staging there, its end where no block is placed. Empty with no region
         *  of Main's own (160 KiB, an atlas over it: [pumpWindowList] tries nothing then). */
        override fun listBindRegion(st: LinkState): IntRange {
            val own = mainList.listBindRegion(st)
            if (own.last + 1 >= st.cacheSize) return IntRange.EMPTY
            val floor = mainList.listBind.staging?.takeIf { it.regionStart == own.first && it.regionEnd == own.last + 1 }?.end ?: own.first
            return floor until wheelBase(st)
        }

        override fun notKept(st: LinkState, ms: ListStaging): String? {
            elsewhere(st, ms)?.let { return it }
            if (allChanged === ms) return "$allChangedWhat on screen draws otherwise than its staged copy — another list under the same key: a new staging"
            val f = windowFront()
            if (f != null && stagedFor?.second != f.id) return "another list is in front (${f.id.words()}): its staging replaces this one"
            if (f == null) docReplaced(ms)?.let { return it }
            docMoved(ms)?.let { return it }
            return null
        }

        /** The document the window in front shows, bound or not (a figure's frame in view, too few lines, its window's reason), as its
         *  staging's key; null with anything else in front. */
        private fun docHere(): WindowListView? {
            val w = current?.takeIf { mode == Mode.WINDOW } ?: return null
            val v = w.view() as? WindowView.DocView ?: return null
            return WindowListView(w.id, w.levelDepth(), v.model.lines).also { it.title = w.title() }
        }

        /** §7.11 "A document": a document's staging whose window stands in front at the staged level showing a document
         *  of another model, with no list in front (it is unbound: a busy pane's newer capture, another file opened on a
         *  figure) — the staged lines are no longer shown, so the staging goes rather than write on, each piece a frame
         *  may wait behind. The same model keeps it: its own lines, unbound for now (a figure's frame in view). */
        private fun docReplaced(ms: ListStaging): String? {
            val id = stagedFor?.takeIf { ms.docShape != null && it.first === ms }?.second ?: return null
            val here = docHere()?.takeIf { it.window == id.window && it.level == id.level } ?: return null
            return if (here.model !== id.model) "${id.words()} shows a document of another model: its staging goes" else null
        }

        /** §8.9 "A document on text rows": why a document's staging gives way to a new one round its top line — its
         *  lines' shape changed, or the top line stands in a run of text lines whose window is of another size than the
         *  staged one (a window of the same size is the rebase's; a line in view the glasses may not stage — a figure's
         *  frame, a failed decode — leaves it unbound, no list in front); or, with the top line inside the window, a line round it
         *  stopped being one the glasses may stage; or null. */
        private fun docMoved(ms: ListStaging): String? {
            val d = ms.docShape ?: return null
            val f = stagedFront() ?: return null
            val fd = f.doc ?: return null
            if (fd.shape != d) return "the document's lines changed shape (${d.lineH}/${d.visible}/${d.step} to ${fd.shape.lineH}/${fd.shape.visible}/${fd.shape.step}: line height, visible lines, lines a notch): a new staging"
            val w = ms.window ?: return null
            val top = f.v.model.cursor
            // read with the top line inside the window too: a figure decoded beside it grows its run (a frame became a
            // picture), and a staged line that stops being one (its pixels dropped) leaves a run of another size or none
            val at = RowWindow.docAt(w.total, d.visible, top, w.cap, d.step, fd.v.textLine)
                ?: return if (w.cursorOf(top) != null) "a line round the top line $top is no longer one the glasses may stage: a new staging" else null
            return if (at.size != w.size) "the top line $top stands in a run of ${at.size} staged lines, the staged window holds ${w.size}: a new staging round it" else null
        }

        /** Why the bytes of [ms] are no longer its own — the session's cache, Main's region, Main's staging — or null. */
        private fun elsewhere(st: LinkState, ms: ListStaging): String? {
            if (st.cacheSize != ms.cacheSize) return "the session's cache changed"
            val own = mainList.listBindRegion(st)
            if (own.last + 1 >= st.cacheSize || ms.start < own.first || ms.end > own.last + 1) return "Main's own region no longer holds it"
            mainList.listBind.staging?.takeIf { it.end > ms.start && it.start < ms.end }?.let { m ->
                return "Main's staging at ${m.start}..${m.end} meets it at ${ms.start}..${ms.end} (Main wins)"
            }
            return null
        }
    }

    /** [g]'s rect ([x], [y], [w], [h]) hashed line by line as `Arrays.hashCode` hashes the same pixels cut
     *  out — a row form painted alone and the same row in a composed frame hash alike. */
    private fun rectHash(g: Gray8, x: Int, y: Int, w: Int, h: Int): Int {
        if (x < 0 || y < 0 || x + w > g.w || y + h > g.h) return 0
        var out = 1
        for (k in 0 until h) { val at = (y + k) * g.w + x; for (i in at until at + w) out = 31 * out + g.pix[i] }
        return out
    }

    internal val windowList = WindowListBind()
    /** Both holders, Main's first. */
    internal val lists: List<ListBind> = listOf(mainList, windowList)

    /** The window list's lane in idle, after the wheel's and before Page staging — only at
     *  stage 5 on a 256 KiB session with a region of Main's own: below that nothing of it is sent.
     *  Under a transition [pumpLane]'s rule. Nothing at all while the switcher is open — an
     *  open wheel is a cover (its list is not in front), and a write then would sit ahead of the wheel's answers and void
     *  the count reading an unbound open's bind waits for (P9). */
    internal suspend fun pumpWindowList(st: LinkState): Boolean {
        if (!st.effects || switcher.open || st.cacheSize != CfwModes.CACHE2_MAX_RIDERS || mainList.listBindRegion(st).last + 1 >= st.cacheSize) return false
        return windowList.pumpLane(st) || windowList.stageAgain(st)
    }

    /** A staging's place waits for a motion's end ([ResidentRows.waits]): its paint is kept, and it is laid out then. */
    private class ListWaits : RuntimeException("the room is a list's whose motion may still draw")
    /** A staging behind Main whose place would need an eviction ([WindowListBind.staysOut]). */
    private class ListStays : RuntimeException("no room behind Main without evicting a list")

    /** §8.9 "When a write waits": a report that its gesture drew — the slot's motion now draws from the staging whose
     *  LIST the report names. */
    internal fun residentFired(r: wm.damage.core.wire.DamageMsg.Applied) {
        val s = r.s ?: return
        if (r.slot != ListStaging.SLOT || r.outcome != wm.damage.core.wire.DamageMsg.APPLIED_DREW || r.isTap && r.params == null) return
        residents.fired(s, residents.sentFor(r.list, r.mark))
    }

    /** The lists' lanes while a transition is in hand (`FIRMWARE.md` §7.11):
     *  a list whose staging is not held and
     *  counted — a level a Select brings, Main arriving with none (a session started inside a window, then Back) — is
     *  PAINTED a row per loop turn as Main's paint, in this lowest-priority step that runs only in a turn with
     *  nothing to send, ahead of [pumpListBind]'s refusals of a flush in flight or pending, which a run's frames meet for
     *  much of it. Once its rows are painted a window's list is laid out and its base records written under the run by
     *  [pumpListBind], behind the gates every writer has (a glyph run's hold, [cacheWritesHeld], keeps it painted only),
     *  and its count read at the last one's ack; it is offered — LIST and its SETs — at the first poll after the run's end
     *  ([listBindPoll]). Main arriving with none is painted only; its layout and writes follow the run's end. A held,
     *  counted staging goes as it does with no run: Main's (its SETs ride the held frame, a changed row re-staged), the
     *  window list's nothing (its rows' repaint and re-stage wait for the run's end). */
    internal suspend fun ListBind.pumpLane(st: LinkState): Boolean = when {
        transition == null -> pumpListBind(st)
        !listBind.counted -> listBindPaintUnderRun(st) || (this !== mainList && pumpListBind(st))
        this === mainList -> pumpListBind(st)
        else -> false
    }

    /** Under a transition, one row of the arriving list's staging painted (loop work only, [pumpLane]) — never
     *  for a list staged already (a window's laid-out list goes on to [pumpListBind]'s writes under a path-effect run;
     *  Main's, and any list under a glyph run's hold, waits for the run's end), never while
     *  [listBindBlocked] gives a reason or for a key refused, and, as Main's paint, not while the atlas is being written
     *  (the atlas goes first) — [listBindStage] with `paintOnly` stops before the layout, after which the records are
     *  wanted. True when a row was painted. */
    private fun ListBind.listBindPaintUnderRun(st: LinkState): Boolean =
        listBind.staging == null && listBindBlocked(st) == null && atlasInFlight == null && atlasQueue.isEmpty() && !atlasLapsedOwed &&
            !atlasCheckInFlight && listBindStage(st, time.millis(), paintOnly = true)

    /** Test introspection, LOOP-ONLY (read inside [sampleIdle]): Main's staging and its counts; what Main offers and its row. */
    internal val mainBinding: ListBinding get() = mainList.listBind
    internal fun mainBoundForTest(): Pair<wm.damage.core.local.BoundList?, Int> = main.bound() to main.row()
    /** Tests (on the loop): the window list's binding; what it offers for the view in front and that view's
     *  row; which list holds slot 0 ("main", "window" or null: [slot0]); the window list's measured window. */
    internal val windowListBinding: ListBinding get() = windowList.listBind
    internal fun windowBoundForTest(): Pair<wm.damage.core.local.BoundList?, Int> = windowList.surface.bound() to windowList.surface.row()
    internal fun slot0ForTest(): String? = when (slot0List()) { mainList.listNo -> "main"; windowList.listNo -> "window"; WHEEL_LIST -> "wheel"; ASK_LIST -> "ask"; else -> null }
    /** Tests (on the loop): what the wheel offers and its row; whether a burst is open and the preview's key. */
    internal fun wheelBoundForTest(): Pair<wm.damage.core.local.BoundList?, Int> = wheelBind.offered to wheelBind.row()
    internal fun previewForTest(): Pair<Boolean, String?> = local.burstOpen to previewPainted
    /** Tests (on the loop): the window list's paint in hand — rows painted, rows in all, rows painted under a
     *  transition — or null. */
    internal fun windowListPaintForTest(): Triple<Int, Int, Int>? = windowList.listBindPaint?.let { Triple(it.next, it.n, it.underRun) }
    /** Tests (on the loop): Main's paint in hand, as [windowListPaintForTest]; Main's region on this session. */
    internal fun mainPaintForTest(): Triple<Int, Int, Int>? = mainList.listBindPaint?.let { Triple(it.next, it.n, it.underRun) }
    internal fun mainRegionForTest(): IntRange = mainList.listBindRegion(transport.state.value)
    /** Tests (on the loop): the window list's refused stagings this process. */
    internal fun windowListRefusalsForTest(): Int = windowList.listBindRefusals
    /** Tests (on the loop): a 114 body read as the transport hands one (a body whose report was
     *  not heard). */
    internal fun localBodyForTest(ev: TransportEvent.LocalBody) = localBodyRead(ev)
    /** Tests (on the loop): a 115 read as the transport hands one; the windows whose lists are resident, the latest used
     *  first; those still to be staged again behind Main. */
    internal fun reportForTest(r: wm.damage.core.wire.DamageMsg.Applied) = handleTransport(TransportEvent.Applied(r, time.millis()))
    internal fun residentListsForTest(): List<String> = residents.holders.sortedByDescending { it.used }.mapNotNull { h -> (windowList.parked + windowList.cur).firstOrNull { it === h.key }?.view()?.window }
    internal fun residentCountsForTest(): Pair<Int, Int> = residents.returns to residents.evictions
    /** The S of the motion the map holds writes for (§8.9 "When a write waits"), or null. */
    internal fun residentMotionForTest(): Int? = residents.holds(listOf(0 until CfwModes.CACHE2_MAX_RIDERS))?.first
    internal fun residentsOwedForTest(): List<String> = windowList.lostForTest()
    /** Tests (on the loop): the cursor of the list view in front (−1: none). */
    internal fun focusedRowForTest(): Int = (focusedView() as? WindowView.ListView)?.model?.cursor ?: -1
    internal fun stepWindowsForTest(): Pair<List<Long>, List<Long>> = mainList.stepWindow.toList() to windowList.stepWindow.toList()
    /** Tests (on the loop): Main's staging's T (0: none staged), and how many times a window's list was staged. */
    internal fun mainStagingTForTest(): Int = mainList.listBind.staging?.t ?: 0
    internal fun windowListStagingsForTest(): Int = windowList.listBind.stagings
    /** Tests (on the loop): the window list's lane has nothing left to write — no window list wanted here (below stage 5,
     *  160 KiB, the window's list not in front: none, or Settings at its adjust level, a cover by design), or a staging for
     *  the view in front counted, offered or refused for its key. Nothing left to write either
     *  while the switcher is open — [pumpWindowList] writes nothing under it (an open wheel is a cover);
     *  met by the oracle walk's chord right after a session start with Settings in front, whose list is staged after the
     *  close. */
    internal fun windowListLaneDoneForTest(): Boolean {
        val st = transport.state.value
        if (!st.effects || !st.bind || st.cacheSize != CfwModes.CACHE2_MAX_RIDERS || !windowList.inFront() || switcher.open) return true
        val b = windowList.listBind
        return (b.staging != null && b.counted && windowList.surface.offered != null && windowListMatches()) ||
            (b.staging == null && windowList.listBindRefusedFor != null && windowList.listBindPaint == null)
    }
    /** Test introspection: Q in force and the bound pan's motion in ms (T × P), loop-only. */
    internal fun localQForTest(): Long = local.q
    /** Whether a burst is open (the rules' P7), loop-only. */
    internal fun localBurstOpenForTest(): Boolean = local.burstOpen
    /** The list the rules hold in front (−1: none), loop-only. */
    internal fun localFrontForTest(): Int = local.front?.list ?: -1
    /** The rules' counters (`unreported`, `lateEcho`, …), read on the loop. */
    internal fun localCountsForTest(): Map<String, Int> = local.counts.toMap()
    internal fun motionMsForTest(): Long = mainList.listBind.staging?.let { it.t * it.periodInForce * 1000L / 1024 } ?: 0L
    /** Assembles the shell made between the last edge report's verdict and its wrap's PLAY (0: the PLAY went
     *  first); the period in force; the measured window. Loop-only. */
    internal fun wrapAssemblesBeforeForTest(): Int = lastWrapAssemblesBefore
    internal fun periodInForceForTest(): Int = mainList.listBind.staging?.periodInForce ?: 0
    internal fun mainRestingForTest(): Boolean = main.resting
    internal fun notificationsUpForTest(): Boolean = notifications.active || notifications.animating
    internal fun notificationsFocusedForTest(): Boolean = notifications.active && notifications.focused
    /** A harness's clock for the notice's timer (the tests, the desktop render harness): while set, a step owed is
     *  marked and not launched, and [graceStepByHand] delivers it as the real one is delivered (a `GraceTick` of the
     *  running grace, handled on the loop). Set before the box arrives. */
    @Volatile var graceByHand = false
    fun graceStepByHand() = post(Msg.Run { if (graceJob != null) post(Msg.GraceTick(graceGen)) })
    /** The timer's step and whether a step is owed — LOOP-ONLY (read it inside [sampleIdle]). */
    fun graceState(): Pair<Int, Boolean> = notifications.graceStep to (graceJob != null)
    /** Tests: the notice's programs as "STYLE lines STATE" (a wait's condition; read off the loop). */
    internal fun noticeProgramsForTest(): List<String> = noticeProgs.map { "${it.style} ${it.lines} ${it.rec.state}" }
    /** Tests (on the loop): each notice program's cache offset, its bytes as written, its state. */
    internal fun noticeProgramRecordsForTest(): List<Triple<Int, ByteArray, String>> = noticeProgs.map { Triple(it.rec.off, it.rec.encoded.copyOf(), it.rec.state.name) }
    /** Tests: the notice lane has nothing left to write this session — no programs here (no region, no engine), the slice
     *  Page staging's while a window that stages pages is in front (the lane yields by design
     *  until it leaves), or every one laid out for the box as it is and counted. A rig's start
     *  waits on it: its writes and their count readings are the start's work. */
    internal fun noticeLaneDoneForTest(): Boolean {
        val key = noticeLayoutKey(transport.state.value) ?: return true
        if (pagingInFront()) return true
        return key == noticeProgsFor && noticeProgs.all { it.rec.state == StagedRecord.State.PROVEN }
    }
    /** Tests (on the loop): the notice lane's state and each of [pumpNoticeStage]'s gates in its order, the
     *  count's paces against the clock — a stall's report. Diagnostic only. */
    internal fun noticeLaneReportForTest(): String {
        val st = transport.state.value
        val key = noticeLayoutKey(st)
        val region = CfwModes.noticeRegion(st.cacheSize, st.bind)
        val now = time.millis()
        return "key ${when { key == null -> "none"; key == noticeProgsFor -> "laid out"; else -> "$key, laid out for $noticeProgsFor" }}, " +
            "programs ${noticeProgs.map { "${it.style} ${it.lines} ${it.rec.state}" }}; gates: paging in front ${pagingInFront()}, " +
            "slice held ${region?.let { sliceHeld(it) }}, writes held ${cacheWritesHeld()} (glyph hold ${glyphHoldUntilMs - now} ms), " +
            "stage failed $stageFailed, silent $glassesSilent, draw2 ${st.draw2}, lease ${st.leaseHeld}, readable ${ledgerReadable(st)}, " +
            "atlas in flight ${atlasInFlight != null} queue ${atlasQueue.size} lapsed $atlasLapsedOwed check $atlasCheckInFlight, " +
            "stage in flight ${stageInFlight != null} cursor ${stageCursor != null} reading $ledgerReadInFlight, link in flight ${st.inFlight}, " +
            "pending ${comp.hasPending} keyframe ${comp.needsKeyframe}, base owed ${ledgerBaseOwed(st)}, acked ${stage.count(StagedRecord.State.ACKED)}" +
            "/${ownRecs().count { it.state == StagedRecord.State.ACKED }}, resend missing $atlasResendMissing; the count: unjudged ${cacheLedger.unjudged}, " +
            "writes open ${cacheLedger.writesOpen}, re-read in ${ledgerReadNotBeforeMs - now} ms, retry in ${ledgerRetryNotBeforeMs - now} ms; " +
            "mode $mode, window ${current?.id}, view ${focusedView()?.let { it::class.simpleName }}"
    }
    /** Tests, on the loop: the first notice program taken as acked now, then a Base or ([shortfall]) a Shortfall
     *  over the interval that holds that ack, judged as the ledger judges it; the program's state after. */
    /** Tests: the slice yields (as Page staging's first strip would make it) with no write over the timer yet. */
    internal fun noticeYieldForTest() = post(Msg.Run { noticeYield("test") })
    internal fun noticeVerdictForTest(shortfall: Boolean): String {
        val p = noticeProgs.firstOrNull() ?: return "none"
        p.rec.state = StagedRecord.State.ACKED; p.rec.ackedAt = cacheLedger.acked
        ledgerVerdict(if (shortfall) CacheLedger.Verdict.Shortfall(1, 0, p.rec.ackedAt - 1, p.rec.ackedAt)
            else CacheLedger.Verdict.Base(0, false), "test", null, false)
        return p.rec.state.name
    }
    /** Tests: Page staging's records in the ring (offset, bytes, state) — the strips a notice must leave alone. */
    internal fun pageStripsForTest(): List<Triple<Int, ByteArray, String>> =
        stage.ring?.resident.orEmpty().filter { it.key !is RegionStageKey }.map { Triple(it.off, it.encoded, it.state.name) }

    /** Why Main's list is not staged now; null when it is wanted. [front] false: every reason but Main being covered
     *  (the pans' re-make runs then too). */
    internal fun ListBind.listBindBlocked(st: LinkState, front: Boolean = true): String? = when {
        !st.bind -> "BIND is not in force"
        !linkUpAndSteady(st) -> "the link is down or the session is rebuilding"
        sleep != null || glassesSilent -> "the glasses are asleep"
        front && !inFront() && !listBehindClock() -> "$who is not in front"
        testHold -> "hold=on is in force"
        stageFailed -> "staging is off for this session"
        !st.draw2 || !st.leaseHeld -> "DRAW2 or the lease is not in force"
        !transport.cacheCheckSupported || !ledgerReadable(st) -> "the cache count cannot be read here"
        else -> null
    }

    /** [ms]'s motion in words ("10 frames × 45 ms"; None's "1 frame × 45 ms"), as the `Scroll frames` row's hint says it. */
    private fun motionWords(ms: ListStaging): String = frameWords(ms.t, ms.periodInForce)
    private fun frameWords(t: Int, p: Int): String = "$t ${if (t == 1) "frame" else "frames"} × ${"%.0f".format(p * 1000.0 / 1024)} ms"

    /** The `Scroll frames` row's hint: the motion in force at Main's height now — the staging's when it was made for these rows,
     *  else what they give at the current layout. In the row's short form, steps × period ("19 × 16 ms"), as the
     *  tiers' `Frames` rows say theirs, so the value fits a row away from the cursor; the journal keeps [frameWords]. */
    private fun motionHint(): String {
        val ms = mainList.listBind.staging
        val (p, t) = if (ms != null && ms.motion == mainList.motionInForce()) ms.periodInForce to ms.t else {
            val (listD, bandD) = mainList.listBindPlanes()
            val m = mainList.motionInForce()
            wm.damage.core.motion.ScrollEffects.timing(m.effect, layout, listD, bandD, m, transport.state.value.effects)
        }
        return "$t × ${"%.0f".format(p * 1000.0 / 1024)} ms"
    }

    /** The relay Main's pictures are painted through (Page staging's): a face the glasses hold blits from the atlas. */
    internal fun listBindRelay(): (Gray8, () -> Unit) -> Unit {
        val ct = cachedText
        return { g, paint -> if (ct != null) ct.via(g, 0, 0, NO_RECORDS) { paint() } else paint() }
    }

    /** Whether a burst is open (`FIRMWARE.md` §6.7 P7): a re-stage waits while one is (P9) — the rules' own state, from
     *  a report until the lone SETTLE. */
    private fun listBindBurstOpen(): Boolean = local.burstOpen

    /** A motion of Main's list may still draw on the glasses — the cells held behind an adopted
     *  motion or the wrap's PLAY wait until its end (the wrap's wait runs past Q by its start allowance), and
     *  a re-stage's next piece waits with them: a cache write meeting the instance's read range closes it (§5.6). */
    internal fun listMotionMayDraw(): Boolean = comp.deferring && comp.deferUntilMs > time.millis()

    /** Each pump, before anything asks: the staging checked against Main as it is now, the re-stages the count has
     *  judged, and what `MainSurface` offers. */
    internal fun ListBind.listBindPoll(st: LinkState) {
        listBindPumps++
        val b = listBind
        val ms = b.staging
        if (ms == null) { surface.offered = null; return }
        val gone = b.records.firstOrNull { stage.records[it.key] !== it }
        val lost = notKept(st, ms)
        val why = when {
            gone != null -> "$gone left the stage registry (the stage notes say why)"
            ms.layout != listBindLayout() -> "$who's layout changed"
            (ms.listD to ms.bandD) != listBindPlanes() -> "$who's planes changed (${ms.listD}/${ms.bandD} staged, ${listBindPlanes().let { "${it.first}/${it.second}" }} now)"
            ms.total != rows() -> "$who's rows changed (${ms.total} staged, ${rows()} now)"
            lost != null -> lost
            // the `Animations` rows changed — the pans alone are re-made into the spare slot
            // (`listBindReprogram`); a staging with none is made again whole; a change in a burst waits for its SETTLE
            ms.progSlots == null && ms.motion != motionInForce() && !listBindBurstOpen() -> "the motion changed (${motionWords(ms)} → ${motionInForce().lengthMs} ms, " +
                "${if (motionInForce().frames == 0) "Auto" else "${motionInForce().frames} frames"})"
            // the staging's form follows EFFECTS in force — a ring staging is never bound without it
            // (a LIST-RING would be refused 15), and a stage-4 form staged before EFFECTS landed gives way to the ring. So
            // does its fit, at every height — the fast path's programs never stay bound while fires run C2's path
            // (a hand disarm), nor C2's fit while every fire runs the fast path (a staging made before EFFECTS landed)
            st.bind && ms.stage5 != st.effects -> "the stage-5 form and fit ${if (ms.stage5) "no longer match: EFFECTS is not in force" else "are wanted: EFFECTS is in force"}"
            // the records rule, left standing while the list is covered (he may only be passing
            // through the row, `listBindReprogram`), is acted on here with the list in front and no burst open — before the
            // offer, so no SET names the old pans then. A burst still open at the return to Main (Main picked from the
            // switcher's wheel during one) waits for its SETTLE, as the re-made pans' switch does: meanwhile the old pans are SET
            // and a notch plays the previous effect over its own records, a consistent picture; the full staging follows the
            // burst (on purpose: no guard is added)
            inFront() && ms.progSlots != null && ms.remakeOwed(motionInForce()) != null && !listBindBurstOpen() ->
                ms.recordsRule(motionInForce(), effectsToken(st))?.let { "the motion changed (${ms.motion?.words()} → ${motionInForce().words()}) and $it: a full staging is owed" }
            else -> null
        }
        if (why != null) { if (gone != null) lost(ms); listBindDrop(why); return }
        for (p in b.patches.toList()) {
            val r = stage.records[p.record.key]
            if (r !== p.record) {
                // a write failed or the count called it short: what the item table and the slots hold is not known
                listBindDrop("row ${p.row}'s re-stage left the stage registry before it was counted (the stage notes say why)")
                return
            }
            // decisions AF.4: a band form's old slot is released only when no report can still name it — the switch
            // acknowledged AND no burst open (a report adopted before the ack may still be COMMITted from that slot)
            b.releaseIfDue(p, r.state == StagedRecord.State.ACKED || r.state == StagedRecord.State.PROVEN, local.burstOpen)
            if (r.state == StagedRecord.State.PROVEN && p.released) {
                b.patchCounted(p)
                stage.remove(r)
                stageRecount()
            }
        }
        listBindReprogramPoll()
        val offer = if (st.bind && b.ready && mayOffer(ms)) b.list else null
        if (offer !== surface.offered) {
            surface.offered = offer
            if (offer != null) note("offered — $who's ${ms.rows} rows counted on the glasses: list ${offer.list} slot ${offer.slot} " +
                "mark ${offer.mark}, ${offer.entries.size} entries (the whole list, P ${ms.periodInForce} T ${ms.t}), items at off4 ${offer.items4}" +
                if (offer.ring) ", a ring list (LIST-RING: the wrap notch fires on the glasses)" else "")
        }
    }

    /** The rules hold the scroll entries of the list Main offers now (their SETs were sent) — or
     *  none of its scroll entries at all (a cover's CLEAR): either way a programs switch's
     *  old pans can no longer be named by a fire after them in stream order. Without the second, a switch made in a
     *  pump with no room, a cover arriving before the next pump, would never release its old pans, and a change made under the
     *  cover would play only after the return. */
    internal fun ListBind.listBindEntriesSent(): Boolean = surface.offered?.let { l ->
        l.entries.filter { !it.isTap }.map { e -> e to local.heldFor(l.list, e.eventId) }.let { es -> es.all { (e, h) -> h?.prog4 == e.prog4 } || es.all { it.second == null } } } == true

    /** The staging goes: its records leave the registry and the list is withdrawn. */
    internal fun ListBind.listBindDrop(why: String) {
        bindingGoes(listBind)
        went()
        surface.offered = null
        note("dropped — $why; $listName is offered again once it is staged and counted")
        post(Msg.Pump)
    }

    /** [b]'s staging goes: its records leave the registry. */
    private fun bindingGoes(b: ListBinding) {
        val was = b.staging
        for (r in b.drop()) if (stage.records[r.key] === r) stage.remove(r)
        // a re-stage still in pieces (not booked) belongs to the staging that goes — this holder's
        // (its key names the staging), never the other list's
        stageCursor?.rec?.let { r -> if (r.key is ListStageKey && r.key.content === was && stage.records[r.key] === r) stage.remove(r) }
        stageRecount()
    }

    /** At a compose of Main: rows whose key changed are marked for their repaint. */
    internal fun ListBind.mainBindKeys() {
        val ms = listBind.staging ?: return
        listBind.keysChanged(List(ms.rows) { rowKey(it) })
    }

    /** The idle pump's step for Main's list, after the atlas's: a staging painted and placed, one record written, a row
     *  painted again, or a row's re-stage written. True when it did something. */
    private suspend fun ListBind.pumpListBind(st: LinkState): Boolean {
        val blocked = listBindBlocked(st)
        // decisions AF.9: why Main is not staged, once per reason, while BIND is in force and Main is in front (or behind
        // the clock, decisions BP)
        if (st.bind && (inFront() || listBehindClock()) && blocked != listBindBlockedSaid) {
            listBindBlockedSaid = blocked
            if (blocked != null) note("not staged — $blocked; $who's scrolls and taps go as today until it is")
        }
        // with Main covered (Settings, where the scroll rows change) only the pans' re-make runs — it
        // paints nothing of Main and writes a slot nothing names — so his return SETs the new pans directly
        val covered = blocked != null && !inFront() && listBindBlocked(st, front = false) == null
        if (blocked != null && !covered) return false
        if (cacheWritesHeld()) return false               // its staging and its re-make wait for the run's end
        if (atlasInFlight != null || atlasQueue.isNotEmpty() || atlasLapsedOwed || atlasCheckInFlight) return false
        if (stageInFlight != null || stageCursor != null || ledgerReadInFlight) return false
        if (st.inFlight != 0 || comp.hasPending || comp.needsKeyframe) return false
        if (ledgerBaseOwed(st)) return tryLedgerRead(st)
        if (atlasResendMissing > 0L) return false
        val b = listBind
        val now = time.millis()
        if (covered) return b.staging?.takeIf { b.counted }?.let { listBindReprogram(st, it) } ?: false
        val ms = b.staging ?: return listBindStage(st, now)
        // the base records, back to back (one reading counts them all; the reading is [pumpLedger]'s)
        val rec = b.records.firstOrNull { it.state == StagedRecord.State.WANTED && stage.records[it.key] === it }
        if (rec != null) { stageSubmit(rec, st); stageRecount(); return true }
        if (!b.counted) return false
        // behind the clock only the base staging goes — no row painted again or re-staged while the list's
        // window is not in front (P9), and no wake is asked for them: the wake's compose compares the rows' keys
        if (listBehindClock()) return false
        // a list back in front is compared before anything of it is painted or written: under another title it may be another list
        if (this === windowList && windowList.cur.away) return false
        if (this === windowList) windowList.rebaseStep(st, ms)?.let { return it }
        b.verifyDue(now)
        b.nextDirty()?.let { row -> return listBindRow(st, ms, row, write = false, now) }
        // a withdrawn list's strip write, in a pump after the one that withdrew it (the rules' CLEAR went between)
        // a re-stage's first piece too waits while a motion of the list may still draw (its later ones: `mayGo`)
        b.withdrawnFor?.let { row -> return if (listBindPumps > b.withdrawnAtPump && !listMotionMayDraw()) listBindRow(st, ms, row, write = true, now) else false }
        // another motion asked: its pans go before any further row (they wait until every row written is counted, and rows that change by
        // themselves, each at its own pace, would leave no such moment). Below ladder stage 5 the rows go first
        val pansFirst = ms.stage5 && b.reprogram == null && ms.motion != motionInForce()
        if (pansFirst && listBindReprogram(st, ms)) return true
        if (!pansFirst && !listBindBurstOpen() && !listMotionMayDraw()) b.nextOwed(now)?.let { row -> return listBindRow(st, ms, row, write = true, now) }
        if (!pansFirst && listBindReprogram(st, ms)) return true
        listOfNotNull(b.dueInMs(now).takeIf { !pansFirst }, b.verifyInMs(now)).minOrNull()?.let { wait ->
            if (listBindWakeAtMs <= now || now + wait < listBindWakeAtMs) { listBindWakeAtMs = now + wait; pumpAfter(wait) }
        }
        return false
    }

    /** A staging refused for [what] (AF.6: tried again when it changes); its [note] said once per change of the reason —
     *  the note without its numbers (the sizes move with the rows' content, the reason does not: decisions AL.1). */
    private fun ListBind.listBindRefused(what: String, note: String, pt: ListStaging.Paint? = null) {
        listBindRefusedFor = what
        listBindRefusals++
        refused(pt?.takeIf { it.done })
        val reason = note.replace(Regex("\\d+"), "#")
        if (reason != listBindRefusalSaid) { listBindRefusalSaid = reason; this.note(note) }
    }

    /** Paints Main's staging and puts its records in the registry at their offsets (WANTED). [paintOnly]
     *  (under a transition): the rows painted, nothing laid out — for Main arriving with no staging and for a list under a
     *  glyph run's hold the layout and its writes follow after the run, for the same key; a window's list under a
     *  path-effect run goes on to its layout and writes in [pumpListBind]. */
    private fun ListBind.listBindStage(st: LinkState, now: Long, paintOnly: Boolean = false): Boolean {
        val region = listBindRegion(st)
        val (listD, bandD) = listBindPlanes()
        val total = rows()
        val lay = listBindLayout()                       // behind the clock, the layout its wake brings
        // the rows' content is part of what a refusal is keyed on — a staging that did not fit is tried
        // again when what it was sized for changes (and at every session start)
        // EFFECTS in force as the transport's state gives it (stage 5 on a bit-11 build) — the staging takes
        // its form (the ring where Main's paint wraps, `ListStaging.ringFits`: 8 rows at 288 and 352) and its fit (the fast
        // DRAW path's) from it; the poll drops a staging made under the other value
        val stage5 = st.effects
        // the gate's token for Crush's and Flip's version-2 pans, made from the link state now and never kept
        val fx = effectsToken(st)
        // Main's rows go on text rows where ROWS is in force for it this session — the gate's
        // token made now and never kept, a refusal of it carried as the reason; elsewhere stage 5's staging byte for byte,
        // the reason said once per change of it where ladder stage 6 is armed (a session below it says nothing new)
        // and a window's list by the same gate, its strip form below it
        val rowsWhy = ResidentRows.notInForce(st, cachedText != null)
        if (st.rowsStage && rowsWhy != listBindRowsSaid) {
            if (rowsWhy != null) note("on pictures, not text rows — $rowsWhy (FIRMWARE.md §8.9)")
            listBindRowsSaid = rowsWhy
        }
        var rowsOff: String? = null
        val rowsTok = if (rowsWhy != null) null else try { wm.damage.core.motion.Motion.rows(wm.damage.core.wire.DamageMsg.Caps(st.damageContract, st.damageFeatures), st.flagsInForce, st.rowsStage) }
            catch (e: wm.damage.core.geom.LintError) { rowsOff = "the text-row gate refuses: ${e.message}"; null }
        // a long list's window — its 64 rows round the cursor (`FIRMWARE.md` §8.9), each a slot of the staging; fewer
        // where 64 did not fit ([longSize])
        val longOf = "$lay $total ${region.first}..${region.last} ${stagingOf()}"
        val size = if (longFor == longOf) longSize else RowWindow.SIZE
        // a document's lines are always a window, inside the run of text lines round its top line and of at most the size
        // asked here (§8.9 "A document on text rows"); a document is in front only where that window stands ([docFront])
        val docW = if (this === windowList) windowList.docNow() else null
        val win = if (docW != null) listBindPaint?.takeIf { it.window?.total == total && it.window?.cap == size && it.layout == lay && it.doc == docW.shape }?.window
                ?: RowWindow.docAt(total, docW.shape.visible, docW.v.model.topLine, size, docW.shape.step, docW.v.textLine) ?: return false
            else if (rowsTok == null || form != wm.damage.core.motion.ListForm.STRIP_WINDOWS || total <= size) null
            else listBindPaint?.takeIf { it.window?.total == total && it.window?.size == size && it.layout == lay }?.window ?: RowWindow.of(total, lay, surface.view()?.model?.cursor ?: return false, size)
        val n = win?.size ?: total
        val what = "$lay $listD/$bandD $total/$n ${region.first}..${region.last} ${st.cacheSize} ${motionInForce()} stage5=$stage5 ${List(n) { rowKey(it) }.hashCode()}${stagingOf()?.let { " $it" } ?: ""}" +
            (if (rowsWhy == null) " rows" else "") +
            // a document's key holds whether its window holds a picture line: the windows over a figure it was refused for
            // share one key (nothing painted or tried again a notch), and the first window of text past it is tried
            (docW?.let { d -> " doc ${d.shape}" + if (win != null && (win.first until win.first + n).any { d.v.picture(it) }) " pictures" else "" } ?: "")
        if (listBindRefusedFor == what) return false
        if (this === mainList && wheelBind.offered != null && mainWaitsForWheel == what) return false     // the wheel's wait, below
        // a row count the window form can never take is refused before any row
        // is painted, and keeps no rows — so no change of what they draw tries it again (that retry is for a list refused for
        // its space, which a change of its content can cure); under a transition too (the paint under a run)
        if (form == wm.damage.core.motion.ListForm.STRIP_WINDOWS && rowsTok == null) ListStaging.windowCountRefusal(lay, n)?.let {
            listBindPaint = null
            listBindRefused(what, "$who's rows cannot be staged: $it — the list stays unbound (its scrolls and taps go as today) until $who's layout or row count changes, or the next session")
            return false
        }
        val ct = cachedText
        // decisions AF.8: one row painted per loop turn (its row form and band form); the staging is laid out once every row
        // is painted for this same key — a change of layout, planes, rows or their content starts the paint again
        val pt = listBindPaint?.takeIf { listBindPaintFor == what && it.n == n } ?: run {
            listBindPaintFor = what; listBindPaintVersions = ct?.wantVersion to ct?.seenVersion
            ListStaging.Paint(lay, surface.view()?.let { v -> win?.view(v) ?: v } ?: return false, kit, window = win, doc = docW?.shape,
                // a document's picture lines (a figure's strips with their pixels): one PIECE each, by the window's rows
                picture = docW?.let { dw -> win?.let { w -> { i: Int -> dw.v.picture(w.rowOf(i)) } } },
                bands = (form == wm.damage.core.motion.ListForm.MAIN_BANDS || rowsTok != null) && docW == null,
                // Scramble's cells are made from the rows' text runs, recorded as they are painted for the staging
                runs = ct?.takeIf { rowsTok != null || form == wm.damage.core.motion.ListForm.MAIN_BANDS && motionInForce().effect == wm.damage.core.motion.ScrollEffect.SCRAMBLE },
                // and on text rows each row's paint as well, which its records are made from (`ListStaging.textRowsOf`)
                rowsPaint = rowsTok != null).also { listBindPaint = it }
        }
        if (!pt.done) {
            val t0 = time.nanos()
            try { pt.step(listBindRelay()) } catch (e: wm.damage.core.geom.LintError) {
                listBindPaint = null
                listBindRefused(what, "$who's row ${pt.next} cannot be painted for staging: ${e.message} — the list stays unbound (its scrolls and taps go as today) until $who's layout, planes or rows change")
                return false
            }
            pt.ns += time.nanos() - t0
            if (transition != null) pt.underRun++
            post(Msg.Pump)
            return true
        }
        // with paintOnly (under a run) nothing is laid out here — for Main arriving with no staging and under a
        // glyph run's hold the layout and every write wait for the run's end, while a window's list under a path-effect run
        // is laid out and written by [pumpListBind]; the atlas-first repaint below goes under the run too where the
        // atlas may extend now (not under a glyph run, which holds the atlas to its end), so the rows laid out later are
        // already painted once the atlas holds what they drew
        if (paintOnly) {
            if (ct == null || listBindPaintVersions == (ct.wantVersion to ct.seenVersion) || cacheWritesHeld() || listBind.paints >= ListBinding.PAINTS_MAX) return false
            listBind.paints++; listBindPaint = null
            note("$who's rows drew characters the atlas does not hold yet — the atlas goes first, then they are painted again (under a transition)")
            post(Msg.Pump)
            return true
        }
        listBindPaint = null
        if (ct != null && listBindPaintVersions != (ct.wantVersion to ct.seenVersion) && ++listBind.paints <= ListBinding.PAINTS_MAX) {
            // Page staging's rule: the atlas goes first, and Main is painted again once it holds what the paint drew
            note("$who's rows drew characters the atlas does not hold yet — the atlas goes first, then they are painted again")
            post(Msg.Pump)
            return true
        }
        // rows whose window changed in an earlier staging start with segment room; and those whose
        // band form changed there with the largest band slot (every other row's its own size)
        val room = listBind.roomFor(List(pt.n) { rowIdentity(it) })
        val bandRoom = listBind.bandRoomFor(List(pt.n) { rowIdentity(it) })
        // the assembly's time on the loop, for the "staged" note (Scramble's measured 34–55 ms on the PC)
        val assembleT0 = time.nanos()
        val ms = try {
            // a window's list in the window form, laid out down from the region's end (the wheel's block's base)
            // and refused below its start (Main's end) — its strip and two pan slots, the spare given up first
            if (form != wm.damage.core.motion.ListForm.MAIN_BANDS) ListStaging.assembleWindow(pt, listD, bandD, st.cacheSize, motionInForce(), fx,
                floor = region.first, top = region.last + 1, room = room, rows = rowsTok, rowsOff = rowsOff, text = chromeText, place = placing(region)) else
            // the bound list's pans only; one strip at every cache size (a row form's
            // change withdraws the list, at 256 KiB as at 160)
            ListStaging.assemble(pt, listD, bandD, st.cacheSize, region.first, region.last + 1, listOf(ListStaging.WHOLE), motion = motionInForce(), room = room, stage5 = stage5, fx = fx, bandRoom = bandRoom,
                text = chromeText, rows = rowsTok, rowsOff = rowsOff)
        } catch (e: ListWaits) {
            listBindPaint = pt
            if (windowList.waitsFor != what) { windowList.waitsFor = what; note("waits — ${e.message}: it is staged after its end") }
            return false
        } catch (e: ListStays) {
            windowList.staysOut()
            post(Msg.Pump)
            return true
        } catch (e: wm.damage.core.geom.LintError) {
            // §8.9 "A long list": the space alone asks for a window of fewer rows, of a list of 33 to 64 rows too; any other refusal ends it
            val fewer = if (form != wm.damage.core.motion.ListForm.MAIN_BANDS && e is ListStaging.DoesNotFit) RowWindow.smaller(n) else null
            if (fewer != null) {
                note((if (win == null) "its $total rows do not fit" else "a window of $n of its $total rows does not fit") + ": ${e.message} — a window of $fewer is tried")
                longFor = longOf; longSize = fewer
                post(Msg.Pump)
                return true
            }
            listBindRefused(what, "$who's rows cannot be staged: ${e.message} — the list stays unbound (its scrolls and taps go as today) until $who's layout, planes, rows or their content change, or the next session", pt)
            return false
        }
        // a staging of Main's that meets the wheel's block does not start while the wheel is bound — its
        // paint is kept and it starts at the first poll after the close (the unbind is never mid-open; Main wins then)
        if (this === mainList && wheelBind.offered != null) wheel.block?.takeIf { ms.end > it.base }?.let { b ->
            listBindPaint = pt
            if (mainWaitsForWheel != what) { mainWaitsForWheel = what; note("waits — its staging ends at ${ms.end}, past the wheel's block's base ${b.base}, and the wheel is bound: it starts after the switcher closes (Main wins then)") }
            return false
        }
        mainWaitsForWheel = null
        val assembleMs = (time.nanos() - assembleT0) / 1_000_000.0
        val recs = ms.blobs.mapIndexed { i, blob -> StagedRecord(ListStageKey(ms, i, blob.name, "$who's"), blob.raw ?: Gray8(1, 1), blob.bytes) }
        val shared = region.last + 1 == st.cacheSize
        if (shared) {
            if (stage.records.isNotEmpty()) stageClear("Main's rows take the shared stage reserve (Reader stages again on its return)")
            val ring = stage.ring?.takeIf { it.start == region.first && it.end == st.cacheSize } ?: StageRing(region.first, st.cacheSize).also { stage.ring = it }
            for ((i, r) in recs.withIndex()) {
                if (ring.placeAt(r, ms.blobs[i].off) == null) {
                    for (q in recs) if (stage.records[q.key] === q) stage.remove(q)
                    listBindRefused(what, "Main's ${ms.blobs[i].name} does not fit the reserve at ${ms.blobs[i].off} — not staged")
                    return false
                }
                stage.records[r.key] = r
            }
        } else {
            // AU.1: a Page staging ring laid out before BIND (the 64 KiB reserve) reaches into Main's own region: its
            // records go, and the ring is laid out again over the bound session's 32 KiB reserve at its next strip
            stage.ring?.takeIf { it.start <= region.last }?.let { stagePagesClear("Main's own region takes the bytes below the stage reserve"); stage.ring = null }
            for ((i, r) in recs.withIndex()) { r.off = ms.blobs[i].off; stage.records[r.key] = r }
        }
        listBindRefusedFor = null
        listBind.begin(ms, recs, List(ms.rows) { rowKey(it) }, now, List(ms.rows) { rowIdentity(it) })
        began(ms)
        stepWindow.clear(); periodSamplesSinceChange = 0          // decisions BF: a staging starts from the fit
        listBindRefusalSaid = null
        stageRecount()
        note((if (form != wm.damage.core.motion.ListForm.MAIN_BANDS) windowStagedWords(ms, st, region, pt) else "staged — ${ms.bytes} B in ${ms.blobs.size} record(s) at ${ms.start}..${ms.end} of the ${st.cacheSize / 1024} KiB cache " +
            "(${if (shared) "the shared reserve" else "Main's own region"}): " +
            // the text-row part, first in the region; and the programs behind it, all there is (§8.9)
            (ms.textRows?.let { tr -> "text rows ${tr.bytes.size} B first at ${tr.at}..${tr.end} (two tables, the face block, ${2 * ms.rows} records, ${tr.cutLines} cut line(s)): " +
                "the glasses draw Main's rows as text (ROWS, FIRMWARE.md §8.4)" +
                // a row form or band form that goes as pixels, each with its reason
                (if (tr.asPixels.isEmpty()) "" else "; ${tr.asPixels.size} of them as pixels (one PIECE of the picture each): ${tr.asPixels.joinToString("; ")}") +
                "; the press and two pan slots of ${ms.progSlot} B; " } ?:
            "the strip ${ms.blobs[0].bytes.size} B, ${ms.rows} band forms " +
            "${ms.blobs.drop(1).take(ms.rows).sumOf { it.bytes.size }} B in ${ms.bands.sumOf { it.slot }} B of slots each its own size " +
            "(two spares of ${ms.free.values.max()} B, the largest; ${ms.bands.count { it.slot == ms.free.values.max() }} row(s) at that size), " +
            "the item table and ${ms.pans.size + 1} programs ${ms.blobs.filter { it.name == "items" || it.name == "programs" }.sumOf { it.bytes.size }} B; " +
            // the record effect's records, laid last
            (ms.recordEffect?.let { e -> "${e.word}'s records ${ms.blobs.last().bytes.size} B last; " } ?: "")) +
            "the region's free span ${ms.freeSpan} B at ${ms.end}..${ms.regionEnd}; " +
            "planes $listD/$bandD, press to ${ms.press.pressD}; ${listBind.stagings} staging(s) and ${listBind.stagedBytes} B this process; " +
            "${motionWords(ms)}${if (ms.stage5) " (the fast DRAW path's fit: EFFECTS in force)" else ""}" +
            (if (ms.ring && ms.textRows != null) "; a ring list (LIST-RING) — the wrap notch fires on the glasses"
                else if (ms.ring) "; the stage-5 form: a ring list (LIST-RING), the strip's margins ${ms.margin} rows of the other end, no wrap record " +
                "— the wrap notch fires on the glasses" else if (ms.textRows == null && ms.wrap == null && ms.rows > ms.layout.rowsAbove + ms.layout.rowsBelow + 1) "; the wrap's own record left out (the region " +
                "does not hold it): the wrap goes as the shell's frames" else "") +
            // why the staging is on pictures where text rows were asked
            (ms.rowsRefused?.let { "; on pictures, not text rows — $it" } ?: "") +
            (if (listBehindClock()) " — behind the clock: the list is bound when Main is in front" else "")) +
            "; assembled in ${"%.0f".format(assembleMs)} ms on the loop")
        listBindPlaysNote(ms)
        post(Msg.Pump)
        return true
    }

    /** The window list's `staged —` note — what it takes of its space and what the space holds (each
     *  list's real rows against the room for list 1). */
    private fun ListBind.windowStagedWords(ms: ListStaging, st: LinkState, region: IntRange, pt: ListStaging.Paint): String {
        val m = mainList.listBind.staging
        val top = region.last + 1
        return "staged — ${ms.bytes} B in ${ms.blobs.size} record(s) at ${ms.start}..${ms.end} of the ${st.cacheSize / 1024} KiB cache: " +
            "${windowList.stagedWords(ms)} — ${ms.rows} ${ms.window?.let { w -> "of ${w.total} rows (from row ${w.rowOf(w.slotAt(0))}, ${w.count} bound) " } ?: "rows "}" + (ms.textRows?.let { tr ->
                "on text rows (§8.9): ${tr.bytes.size} B (${if (ms.docShape != null) "the row table" else "two tables"}, its own face block ${tr.faces?.bytes?.size} B, " +
                    "${tr.recs.size} records, ${tr.cutLines} cut line(s))" +
                    (ms.docShape?.let { d -> ", a document: ${d.visible} lines shown, ${d.step} a notch, ${d.lineH} px a line" } ?: "") +
                    (if (tr.asPixels.isEmpty()) "" else "; ${tr.asPixels.size} of them as pixels (one PIECE of the picture each): ${tr.asPixels.joinToString("; ")}") + ", "
            } ?: "in the window form, the strip ${ms.blobs[0].bytes.size} B in its slot of ${ms.strip.slot} B, ") +
            "${ms.progSlots?.size ?: 1} pan slot(s) of ${ms.progSlot} B${if (ms.progSlots == null) " (no spare: an effect change is a full staging)" else ""}; " +
            "its space ${region.first}..$top (${top - region.first} B, from ${if (m != null && m.end == region.first) "Main's staging's end" else "the region's start"} " +
            "to ${if (wheel.block?.base == top) "the wheel's block's base" else "the region's end"}), ${ms.start - region.first} B of it left below the list; " +
            "planes ${ms.listD}/${ms.bandD}; ${listBind.stagings} staging(s) and ${listBind.stagedBytes} B this process; " +
            "${ms.motion?.effect?.word} (${effectFrom()}), ${motionWords(ms)}" +
            (if (!ms.ring) "; a plain list, its staged edge" else if (ms.textRows != null) "; a ring list (LIST-RING)" else "; a ring list (LIST-RING), the strip's margins ${ms.margin} rows of the other end") +
            (ms.rowsRefused?.let { "; on pictures, not text rows — $it" } ?: "") +
            // what its paint cost the loop, and how much of it went while a transition was in hand
            "; its ${pt.n} rows painted in ${"%.1f".format(pt.ns / 1e6)} ms, one a loop turn, ${pt.underRun} under a transition"
    }

    /** The gate's token ([wm.damage.core.motion.Motion.effects]) from [st] as it is now — null where version 2 is
     *  not in force (below stage 5, a build without DamageCaps bit 11). Made at each staging and re-make, never kept. */
    internal fun effectsToken(st: LinkState): wm.damage.core.motion.Motion.Effects? = if (!st.effects) null else
        try { wm.damage.core.motion.Motion.effects(wm.damage.core.wire.DamageMsg.Caps(st.damageContract, st.damageFeatures), st.flagsInForce) }
        catch (e: wm.damage.core.geom.LintError) { journal.note("mainstage", "the version-2 gate refuses with EFFECTS in force: ${e.message} — Crush, Flip, Scramble and Matrix play their fallbacks"); null }

    /** Why the asked effect plays its fallback, said once per change of what plays and why (the row says
     *  what plays: [scrollPlaysWords]). */
    private fun ListBind.listBindPlaysNote(ms: ListStaging) {
        val asked = ms.motion?.effect ?: return
        val words = ms.plays.words(asked)
        val said = if (words.isEmpty()) null else "${asked.word} $words — ${ms.plays.why}"
        if (said != null && said != listBindPlaysSaid) note("Scroll effect $said")
        listBindPlaysSaid = said
    }

    /** What the `Scroll effect` row adds — "as Slide" while Crush's fallback plays, "height turn"
     *  for Flip's — from the staging made for the rows in force, or before one from the link state; where Main plays it and a
     *  window's own list does not (from ladder stage 5, where one is bound), what those play: "app Slide" for Crush, "app Depth" for Flip; "" otherwise.
     *  The value's cell holds 20 letters of the widest face at the largest font size, with `Cached text` on or off (`ScrollEffectRowFitTest`; measured, PC):
     *  "Scramble (app Depth)" fills it. */
    private fun scrollPlaysWords(): String = mainList.motionInForce().let { m -> mainPlays(m).words(m.effect).ifEmpty {
        windowsPlay(m.effect).effect.let { w -> if (w != m.effect) "app ${w.word}" else "" } } }

    /** What plays on Main for [m]: the staging's pans where it was made for [m]'s effect, else what the next staging
     *  plays — on text rows (version 2) where the text-row gate is in force and [m]'s effect plays there, else from the
     *  link state. */
    private fun mainPlays(m: ListStaging.ScrollMotion): wm.damage.core.motion.ScrollEffects.Plays {
        val ms = mainList.listBind.staging
        return if (ms != null && ms.motion?.effect == m.effect) ms.plays
            else (if (windowRowsInForce()) wm.damage.core.motion.ScrollEffects.playsOnRows(m.effect) else null)
                ?: wm.damage.core.motion.ScrollEffects.playsAt(m.effect, transport.state.value.effects)
    }

    /**
     * The idle step: the pans re-made alone when the scroll rows ask for others, or under Auto the period in force
     * gives another step count (`ListStaging.remakeOwed`) — written into the free pan slot as one record, counted, then
     * switched by the entries' SETs ([listBindReprogramPoll]); never a strip. Only in idle: no burst open, no motion of the
     * list that may still draw (a cache write meeting an instance's read range closes it, §5.6), no row's re-stage on its
     * way. Pans that outgrow the slot owe a full staging (a new mark), said.
     */
    private suspend fun ListBind.listBindReprogram(st: LinkState, ms: ListStaging): Boolean {
        val b = listBind
        if (b.reprogram != null || b.withdrawnFor != null || b.patches.isNotEmpty()) return false
        if (listBindBurstOpen() || listMotionMayDraw()) return false
        val want = motionInForce()
        if (ms.remakeOwed(want) == null) return false
        val p = when (val r = ms.remake(want, effectsToken(st))) {
            is ListStaging.Remake.Owed -> r.programs
            is ListStaging.Remake.NoRoom -> {
                // under a cover the records rule is left standing — the staging stays, his
                // return acts on it ([listBindPoll], before the offer); a step on through the row re-makes the pans alone
                if (r.records && !inFront()) return false
                // Auto's steps alone stay as they are where there is no slot; a change of the rows is a full staging
                if (ms.motion != want) listBindDrop("the motion changed (${ms.motion?.words()} → ${want.words()}) and ${r.why}: a full staging is owed")
                return ms.motion != want
            }
        }
        val rec = StagedRecord(ListStageKey(ms, ListBinding.PROGS_KEY + p.slot, "pans in slot ${p.slot}", "$who's"), Gray8(1, 1), p.bytes).also { it.off = p.off }
        stage.records[rec.key] = rec
        b.reprogramBegun(ListBinding.Reprogram(rec, p))
        stageSubmit(rec, st, mayGo = { !listBindBurstOpen() && !listMotionMayDraw() })
        note("pans re-made — ${p.why}: ${p.motion.effect.word}, ${p.t} frames × ${"%.0f".format(p.periodInForce * 1000.0 / 1024)} ms, " +
            "${p.bytes.size} B into the free slot at ${p.off}; the entries are SET to them once counted (no strip written); " +
            "${b.reprogramCount} re-make(s), ${b.reprogramBytes} B this process" + (effectFrom()?.let { "; the effect from $it" } ?: ""))
        if (!stageTaken(rec)) b.reprogramLost()
        return true
    }

    /** Each poll: the re-made pans' record — gone before its switch: owed again; counted, no burst open: switched
     *  (the list made now names them, and the rules SET the entries); its SETs landed with no burst open: the old pans
     *  released. Counted pans the scroll rows no longer ask for are dropped, never switched, and
     *  none are switched while the list is covered — a change in several steps under a cover goes on the return. */
    private fun ListBind.listBindReprogramPoll() {
        val b = listBind
        val r = b.reprogram ?: return
        if (stage.records[r.record.key] !== r.record) {
            if (!r.switched) { b.reprogramLost(); note("the re-made pans' write did not land (the stage notes say why) — re-made again in idle") }
            else listBindDrop("the pans in force left the stage registry (the stage notes say why)")
            return
        }
        val counted = !r.switched && r.record.state == StagedRecord.State.PROVEN
        // the rows changed again while these were written — the free slot is named by nothing, so they are dropped
        // unswitched and the idle step re-makes into it for the motion asked now (one re-make in flight at a time)
        if (counted && r.programs.motion != motionInForce()) {
            stage.remove(r.record); stageRecount(); b.reprogramLost()
            note("re-made pans dropped unswitched — ${r.programs.motion.words()} is no longer asked (${motionInForce().words()}): re-made for it in idle")
            post(Msg.Pump)
            return
        }
        // the switch waits for the burst's SETTLE, as the period's SETs do (`listPeriodApply`: applied with no burst open);
        // and for the list uncovered — a switch under a cover would keep the old pans' slot until the return (their release
        // needs the SETs, which go only with the list in front), so a second change made there would play only after it. The
        // return's poll runs before its frame: the return's batch SETs these pans (their LIST ahead where the pitch changes, S6)
        if (counted && !local.burstOpen && slot0() === surface) {
            b.reprogramSwitch()
            val ms = b.staging ?: return
            // a new effect draws other areas: its steps are measured afresh from its own fit (decisions BF)
            if (r.programs.reset) { stepWindow.clear(); periodSamplesSinceChange = 0 }
            note("pans switched — ${r.programs.motion.words()}: ${motionWords(ms)}; the entries are SET to them, the old pans kept for reports until the SETs land" +
                (b.list?.previous?.pitch?.takeIf { it != ms.pitch }?.let { was -> "; the list's pitch $was → ${ms.pitch}: its LIST goes ahead of the SETs in their batch, a new mark (S6)" } ?: ""))
            listBindPlaysNote(ms)
        }
        b.reprogramReleaseIfDue(local.burstOpen)?.let { rec -> if (stage.records[rec.key] === rec) stage.remove(rec); stageRecount() }
    }

    /** Row [row] painted again: [write] false — the repaint after its key changed or its round-robin turn (it marks the row
     *  owed or current); true — its re-stage, painted at the write so what goes is what Main shows now. */
    private suspend fun ListBind.listBindRow(st: LinkState, ms: ListStaging, row: Int, write: Boolean, now: Long): Boolean {
        val ct = cachedText
        val want0 = ct?.wantVersion; val seen0 = ct?.seenVersion
        val view = surface.view() ?: return false
        val r = try { ms.restage(row, view, kit, listBindRelay(), runs = cachedText) }
            catch (e: wm.damage.core.geom.LintError) { listBindDrop("$who's row $row cannot be painted again: ${e.message}"); return true }
        if (ct != null && (ct.wantVersion != want0 || ct.seenVersion != seen0)) {
            // the atlas first: the row stays marked, and is painted again once the atlas holds what it drew
            post(Msg.Pump)
            return true
        }
        when (r) {
            ListStaging.Restage.Same -> { listBind.sameWhileWithdrawn(row); post(Msg.Pump) }
            is ListStaging.Restage.Outgrown -> if (keepsOutgrown(row, r.why)) { listBind.sameWhileWithdrawn(row); post(Msg.Pump) }
                else listBindDrop("a full staging is owed (a new mark): ${r.why}")
            is ListStaging.Restage.Changed -> if (!write) { listBind.changed(row); post(Msg.Pump) }
            // a strip write needs the list withdrawn (at every cache size), and so does a
            // text-row record's
            else if ((r.strip.isNotEmpty() || r.rowWrites.isNotEmpty()) && listBind.withdrawnFor != row) {
                // the strip and the records are named only inside the pan programs: written with no entry live (X.2)
                listBind.withdraw(row, listBindPumps)
                surface.offered = null
                note("withdrawn — row $row changed: its ${if (r.strip.isNotEmpty()) "strip segment(s)" else "text-row records"} go once the entries are cleared, and the list is offered again after them")
                post(Msg.Pump)
            } else {
                val key = ListStageKey(ms, ListBinding.PATCH_KEY + row, "row $row's re-stage", "$who's")
                val bytes = ByteArray(r.bytes).also { out -> var o = 0; for (w in r.writes) { w.bytes.copyInto(out, o); o += w.bytes.size } }
                val rec = StagedRecord(key, Gray8(1, 1), bytes).also { it.off = r.writes.first().off }
                stage.records[key] = rec
                // the writes go in pieces (no piece while a burst is open: an instance's read ranges cover the
                // strip and the spare band slot, §5.6); the books take the re-stage — the staging's pictures, the
                // list that names it, the patch — only when nothing unwritten remains: at the item word's submission (it
                // goes alone, after every other piece was acknowledged), else at the last piece's ack
                var pieces = 0
                val b = listBind                                         // another list may be spoken for at the booking
                stageSubmit(rec, st, r.writes.map { it.off to it.bytes }, namesLast = r.band != null, mayGo = { !listBindBurstOpen() && !listMotionMayDraw() }) {
                    if (b.staging !== ms) return@stageSubmit              // the staging went meanwhile (its drop said so)
                    b.submitted(r, rec, time.millis())
                    stageRecount()
                    note("row $row re-staged — ${r.bytes} B in $pieces piece(s) (${r.writes.joinToString { "${it.what} ${it.bytes.size} B" }})" +
                        (r.band?.let { m -> "; its band form moved to off4 ${m.off / 4}, the item table switched by one write after the rest was acknowledged, the old slot free once acknowledged" } ?: "") +
                        "; mark kept; ${b.restageCount} re-stage(s), ${b.restagedBytes} B this process")
                    post(Msg.Pump)
                }
                pieces = stageCursor?.takeIf { it.rec === rec }?.pieces?.size ?: 0
                if (!stageTaken(rec)) { listBind.notWritten(row); return true }   // not submitted: said there, the row stays owed
            }
        }
        return true
    }

    // ------------------------------------------------------ C3 DW-1a: the wheel's block resident in Main's region
    // Its functions: ShellWheel.kt.
    /**
     * The switcher's wheel's pictures and programs resident in Main's region at ladder stage 5:
     * its first tenant from the region's end, laid out by `Wheel.block` with a cell per
     * registered window and the item table in the switcher's order, staged ahead in idle in the lanes' order
     * (Main's, the notice's, then this, then Page staging) and kept current in place while the wheel is closed (the
     * programs re-made in place at another height). Main wins an overlap. It is bound as glasses list 2 while the
     * switcher is open ([wheelBind]): the lane then writes nothing; open and not bound, only what the offer needs.
     * The books and the envelope: [WheelResident].
     */
    internal val wheel = WheelResident()

    /**
     * The wheel bound on the glasses as list
     * [WHEEL_LIST] in slot 0 — the rules' surface for it. [offered] is the list the poll offers ([wheelOfferPoll]) while the
     * switcher is open and every offer condition holds; [row] the switcher's cursor; [setRow] the cursor set and the drum
     * stopped there with no phone frames (an adoption, the tap rule's correction); shift 0. The list itself is the block's
     * ([Wheel.Block.boundList]: entries 6 and 7, its tap entry the rules' own number for it, 0), kept by identity while
     * the block is, with a new mark where the item table's order or n changed. Loop-confined; cleared at a session start.
     */
    internal inner class WheelBind : wm.damage.core.local.BoundSurface {
        var offered: wm.damage.core.local.BoundList? = null
        private var built: wm.damage.core.local.BoundList? = null
        private var builtFrom: wm.damage.core.motion.Wheel.Block? = null
        private var mark = 0
        override fun bound(): wm.damage.core.local.BoundList? = offered
        override fun row(): Int = if (switcher.open) switcher.cursor else -1
        override fun setRow(row: Int) = switcher.setCursor(row)

        /** List 2 for the placed block [b]: the one built for it, or a new one (a new mark where its item table differs). */
        fun listFor(b: wm.damage.core.motion.Wheel.Block): wm.damage.core.local.BoundList {
            built?.takeIf { builtFrom === b }?.let { return it }
            val was = built
            if (was == null || was.items4 != b.itemsOff / 4 || !was.items!!.contentEquals(b.items4)) mark = (mark + 1) and 0xFF
            var image: ByteArray? = null
            return b.boundList(WHEEL_LIST, ListStaging.SLOT, WHEEL_ENTRIES, mark) { image ?: b.cache(CfwModes.CACHE2_MAX_RIDERS).also { image = it } }
                .also { built = it; builtFrom = b }
        }
    }
    internal val wheelBind = WheelBind()

    // ------------------------------------------------------ an ask's rows bound (`FIRMWARE.md` §8.9 "An ask's rows")
    /**
     * A focused ask's rows wholly in sight, bound on the glasses as list [ASK_LIST] in slot 0 at ladder stage 6 — the rules'
     * surface for it. [block] is its staging (in Main's region, a holder of the resident map; [motion.AskRows]), [record] its
     * stage-lane write, [key] what it was painted for, [rows] the ask's rows it binds; [offered] the list the poll offers
     * while the ask is in front ([askInFront]) and the block is counted; [row] the cursor as the list's index, [setRow] the
     * cursor set there with no phone frames. Its functions: ShellNotices.kt. Loop-confined; offered again only after a
     * session start's count.
     */
    internal inner class AskBind : wm.damage.core.local.BoundSurface {
        var offered: wm.damage.core.local.BoundList? = null
        var block: wm.damage.core.motion.AskRows? = null
        var record: StagedRecord? = null
        var key: AskKey? = null
        var rows: IntRange = IntRange.EMPTY
        /** The list built for [block] (its mark one more than the last block's). */
        var list: wm.damage.core.local.BoundList? = null
        var mark = 0
        var serial = 0
        /** The key a staging was refused for, and the note said for it (once a change). */
        var refusedFor: AskKey? = null
        var refusalSaid: String? = null
        override fun bound(): wm.damage.core.local.BoundList? = offered
        override fun row(): Int = if (askInFront() && notifications.row in rows) notifications.row - rows.first else -1
        override fun setRow(row: Int) = notifications.setRowLocal(rows.first + row)
    }
    internal val askBind = AskBind()

    /** What an ask's block is painted for: its notice by identity, its rows' words as wrapped (the card row's words, a
     *  choice's label, the text row with its typed line, Done), its picked set (the marks), whether Done takes an answer
     *  (Done dim or not), the layout and the pan's top — every input of the box's paint inside the rows' area. */
    internal class AskKey(val n: Notifications.Notice, val words: List<List<String>>, val picked: Set<String>, val answerable: Boolean,
                          val layout: Layout, val top: Int) {
        override fun equals(other: Any?) = other is AskKey && other.n === n && other.words == words && other.picked == picked &&
            other.answerable == answerable && other.layout == layout && other.top == top
        override fun hashCode() = System.identityHashCode(n) * 31 + words.hashCode() * 7 + picked.hashCode() * 3 + top
    }

    /** The open the `wheel` note is about: the chord's time (0: none open), when it was bound (−1: not yet), why it was not
     *  offered at its first poll, and its notches — adopted from the glasses and drawn by the phone. */
    internal var wheelOpenAtMs = 0L
    internal var wheelBoundAtMs = -1L
    internal var wheelOpenWhy: String? = null
    internal var wheelLocalNotches = 0
    internal var wheelPhoneNotches = 0
    /** The key of the staging of Main's that waits for the wheel's close (its block met, the wheel bound): not laid out
     *  again for it while the wheel stays bound. */
    private var mainWaitsForWheel: String? = null

    /** What the block is for now (the amendment's §3.4 keys, read without a paint): the registered windows (Main first), the
     *  layout and geometry the wheel would open at, the cells' keys, the item table's order, the motion, the region's end;
     *  [key] all of them. */
    internal class WheelWant(val regs: List<DamageWindow?>, val lay: Layout, val g: wm.damage.core.motion.Wheel.Geo, val keys: List<WheelResident.CellKey>,
                            val order: IntArray, val motion: WheelMotion, val regionEnd: Int) {
        val face: String get() = "${g.w} x ${g.hC} + ${g.hN}"
        val key: WheelKey get() = WheelKey(keys, order.toList(), g.toString(), motion, regionEnd)
        /** The same want with the cells' keys [k] — an open keeps a cell painted for an older key. */
        fun withKeys(k: List<WheelResident.CellKey>) = WheelWant(regs, lay, g, k, order, motion, regionEnd)
    }

    /** What a block is built for ([WheelWant.key]): its cells' keys, its item table's order, its programs' geometry and
     *  motion, the region's end. The offer reads the order and the programs' part ([wheelNotOffered]). */
    internal data class WheelKey(val cells: List<WheelResident.CellKey>, val order: List<Int>, val g: String, val motion: WheelMotion, val regionEnd: Int)

    /** The wheel's programs' timing: the Scroll tier's length and frames, and `Switcher` = None ([none]: the one-step
     *  programs) — a change to or from None is a change of the programs' key, so the offer fails until they are
     *  rewritten ([wheelNotOffered]) and the lane rewrites them in place ([pumpWheel]). */
    internal data class WheelMotion(val scroll: ListStaging.ScrollMotion, val none: Boolean)

    /** Tests (on the loop): the block placed (null: none), its records in the registry, and whether its lane has
     *  nothing left to write — no block wanted here (below stage 5, no region of Main's own), or the block placed for the
     *  keys as they are, counted, with no write in place on its way and none owed. */
    internal fun wheelBlockForTest(): wm.damage.core.motion.Wheel.Block? = wheel.block
    internal fun wheelRecordsForTest(): List<StagedRecord> = stage.records.values.filter { it.key is WheelStageKey }
    internal fun wheelBaseForTest(): Int = wheelBase(transport.state.value)
    /** Tests (on the loop): Page staging's three drops as a book change (`Staging.retain` for another layout),
     *  an Encode act's lists over the whole cache ([stagePagesDropUnder]) and its own clear ([stagePagesClear]) make them. */
    internal fun pageStagingDropsForTest() {
        if (stage.retain(Any(), 0, 0).isNotEmpty()) stageRecount()
        stagePagesDropUnder(0 until transport.state.value.cacheSize)
        stagePagesClear("a test")
    }
    internal fun wheelLaneDoneForTest(): Boolean {
        val st = transport.state.value
        if (!st.effects || !st.bind || mainList.listBindRegion(st).last + 1 >= st.cacheSize) return true
        val b = wheel.block ?: return wheel.notPlacedSaid != null
        val want = wheel.want ?: return false
        return wheel.record?.state == StagedRecord.State.PROVEN && wheel.patches.isEmpty() && wheel.wantFor == wheelWant(st).key &&
            want.parts().all { it.same(wheel.sent[it.name]) } && b === want
    }

    /**
     * The link is SLOW when the transport's measured transfer term says so:
     * ~20 ms/KB on PC-direct BlueZ against
     * ~125 ms/KB through the phone (measured: the production journal). The wheel
     * spins in fewer frames on a slow link; nothing else changes, and nothing
     * changes at all until three isolated flushes of 1 KB or more have been timed
     * against a measured floor (`LinkEstimator`), or the connection parameters say so.
     */
    /** The regime decision has HYSTERESIS and a dwell — measured: the EMA swings
     *  36–68 ms/KB second to second, and without them the wheel changed its
     *  frame count 22 times in 70 s. Slow above 1.3× the line, fast again
     *  below 0.7×, and never twice within [REGIME_DWELL_FLUSHES] flushes. */
    internal var linkSlowState = false
    internal var linkSlowFlipAt = 0L
    internal var linkMeasuredSaid = false

    internal var lastLinkSlow: Boolean? = null
    internal var lastLinkParams = ""
    /** The parameters-slow episode the status cell and the notice track. */
    internal var linkParamsSlowShown = false
    /** Consecutive minute ticks with the ack floor above [FLOOR_ALERT_MS]. */
    internal var slowFloorMinutes = 0
    internal var floorAlerted = false

    /** The last belief/mirror disagreement reported (hosts and tests read it;
     *  null = none, or agreement restored after a keyframe). */
    @Volatile var lastDivergence: String? = null
        internal set

    /** How many disagreement episodes were reported this session. */
    @Volatile var divergencesReported = 0
        internal set

    /** Episodes in a row without a settled stretch of agreement between them:
     *  after [DIVERGE_EPISODES_MAX] the report stays sticky and no further
     *  keyframes or notices are issued until agreement holds for
     *  [DIVERGE_QUIET_CHECKS] checks (no repeating loops). */
    internal var divergenceRun = 0
    internal var agreeingChecks = 0

    /**
     * The divergence check: at rest — nothing in flight, nothing
     * pending, no keyframe owed — the compositor's belief about each lens must
     * equal the transport's mirror (the firmware model fed our exact bytes).
     * A disagreement means the compositor and the model disagree about what
     * our own traffic produced: reported once per EPISODE — on the transition
     * from agreement to disagreement (status, journal, urgent notice) — and
     * answered with one keyframe, which reseeds both. A disagreement that
     * survives its keyframe is left standing (the report stays visible) until
     * agreement returns; keyframing again would only repeat it. Episodes that
     * keep recurring stop issuing notices and keyframes after a few (the
     * report stays sticky) until agreement has held for a while. The belief
     * is compared through the emitter's quantiser (Pack.level): the shadow
     * keeps 8-bit levels, the glass holds nibbles. The mirror is read as a
     * SNAPSHOT under its own lock (a torn read of the live buffer would raise
     * a false alarm). Only exact (local) mirrors are read; a seam-fed mirror
     * lags.
     */
    /** Per-message timers for the journal's split: the handler's own
     *  time and the time inside [checkMirrorAgreement], both reset by the loop. */
    internal var handlerNsThisMsg = 0L
    internal var mirrorNsThisMsg = 0L
    internal var textNsAtMsgStart = 0L
    /** The recorder's count of host-drawn, not-yet-packed characters at the last submitted flush. */
    internal var unpackedAtLastFlush = 0L
    /** A ring event's pump found the window full; the next flush submitted is that gesture's
     *  (the journal's `in`). Set only there — a gesture that painted nothing leaves no mark. */
    internal var inputAwaitsSlot = false
    /** The loop's entry time of the ring event whose pump first found the window full
     *  (-1: none waits). Set with [inputAwaitsSlot] — only the first such pump of a gesture — and cleared wherever it
     *  is; the gesture's flush carries `inWaitMs` = its submit less this. Loop-only; journal only. */
    internal var inputWaitSince = -1L
    internal var slidesNs = 0L
    internal var chromeNs = 0L
    internal var overlaysNs = 0L

    /** The host's clocks for the `slow` note; null
     *  = none (a tool's shell), and the note writes -1 for each figure, said once. Set by the host before start. */
    @Volatile var loopClock: LoopClock? = null
    /** The once-per-process line that this host's clocks cannot answer (loop-only). */
    internal var slowClockSaid = false

    /** What a loop message started from, for the `slow` note: the thread, its CPU and the collector's time, the face
     *  renders so far, the window and the mode. A few reads per message (`clock_gettime` and counters); the note is
     *  built only for a handler of [SLOW_HANDLER_NS] or more. */
    internal class SlowFrom(val clock: LoopClock?, val win: String?, val mode: Mode) {
        val thread: Thread = Thread.currentThread()
        val cpuNs = clock?.threadCpuNs() ?: -1L
        val gcMs = clock?.gcMs() ?: -1L
        val faces = wm.damage.core.text.TextProfile.faceRenders.get()
        val facesNs = wm.damage.core.text.TextProfile.faceRenderNs.get()
    }

    /** A count, a total and a maximum, in ns. */
    internal class LoopCost {
        var n = 0; var totalNs = 0L; var maxNs = 0L
        fun add(ns: Long) { n++; totalNs += ns; if (ns > maxNs) maxNs = ns }
        override fun toString() = "n=$n total=${ms1(totalNs)} max=${ms1(maxNs)}"
        private fun ms1(ns: Long) = "${ns / 1_000_000}.${(ns / 100_000) % 10}"     // tenths of a ms, no locale
    }
    /** The loop's time per message class since the last `loop` note — the handler's time,
     *  keyed by the message's class (a transport event by its own); the pumps and the mirror scans apart. A
     *  message that submits nothing is in no other row: the `submit` line's split carries the time of the
     *  turn that flushed, and the scan an ack at rest runs is in a turn that never submits. Loop thread only:
     *  [loop] adds, [noteLoopCost] (from [handleMinute]) writes one line and clears. */
    internal val loopCost = LinkedHashMap<Class<*>, LoopCost>()
    internal var pumpCost = LoopCost()
    internal var mirrorCost = LoopCost()
    internal var loopCostSince = time.millis()
    /** Set by [checkMirrorAgreementInner] when it reached the compare — the early returns are not scans. */
    internal var mirrorCompared = false
    /** Rows the scans compared since the last `loop` note, both lenses summed (a whole pair is 960). */
    internal var mirrorRowsCompared = 0L
    /** The rows the completed flushes touched
     *  since the last agreeing check (lo > hi: none) — [completeFlush] widens it, an agreeing check clears it.
     *  [mirrorWhole]: the next check compares every row — the session's first, after a failed or rolled-back flush.
     *  [mirrorWholeAtNs]: when the last whole compare ran; one a minute is kept, the one check that does not lean on
     *  this bookkeeping. Loop thread only; a session start resets the span and asks for a whole compare. */
    internal var mirrorSpanLo = Int.MAX_VALUE
    internal var mirrorSpanHi = -1
    internal var mirrorWhole = true
    internal var mirrorWholeAtNs = 0L

    internal var spanBuf = IntArray(16)
    internal var coverBuf = IntArray(16)

    /** Set when the current frame proved undisplayable: assembly pauses until
     *  the compositor epoch moves (any damage or plane change). */
    internal var haltedEpoch: Long? = null

    // ------------------------------------------------------------------ compose
    // Its functions: ShellCompose.kt.
    // ---------------------------------------------------- typography (Style.kt)
    // Its functions: ShellTypography.kt.
    /** [styleKeyOf] at this shell's last session start; null before the first. */
    internal var styleKeyAtLastStart: String? = null

    internal val fontSizeLabels = ShellSettings.SCALES.associateBy { ShellSettings.scaleLabel(it) }

    /** The Global category's font rows (staged like Size — a face change is a
     *  full relayout, not a per-notch step), each option previewed in ITS OWN
     *  font (raw specs — the transforms must not restyle a candidate). */
    private val globalFontRows: List<HostSetting> by lazy {
        listOf(
            HostSetting("Font", { wm.damage.core.text.Faces.LABELS },
                { settings.fontFace },
                { v -> applySettings(settings.copy(fontFace = v)) },
                optionFont = { opt -> wm.damage.core.text.Faces.byLabel(opt)
                    ?.let { wm.damage.core.text.FontSpec(it, 18, raw = true) } }),
            HostSetting("Font size", { fontSizeLabels.keys.toList() },
                { ShellSettings.scaleLabel(settings.fontScale) },
                { v -> fontSizeLabels[v]?.let { applySettings(settings.copy(fontScale = it)) } },
                optionFont = { opt -> fontSizeLabels[opt]?.let {
                    wm.damage.core.text.FontSpec(wm.damage.core.text.Face.SYSTEM,
                        maxOf(6, Math.round(18 * it).toInt()), raw = true) } }),
            HostSetting("Font style", { ShellSettings.STYLES },
                { settings.fontStyle },
                { v -> applySettings(settings.copy(fontStyle = v)) },
                optionFont = { opt -> wm.damage.core.text.FontSpec(
                    wm.damage.core.text.Face.SYSTEM, 18,
                    bold = opt == "bold", italic = opt == "italic", raw = true) }),
            // §1.5 silent-clock size: large = the original
            // seven-segment box, medium = a smaller one, small = the title
            // bar clock's exact size and position
            HostSetting("Silent clock", { ShellSettings.SILENT_CLOCKS },
                { settings.silentClock },
                { v -> applySettings(settings.copy(silentClock = v)) }),
            // frames per notch for list and document
            // slides — off · 2 · 4 · auto · 8 · 12, auto = the halving rule
            HostSetting("Slide frames", { ShellSettings.SLIDE_FRAMES },
                { settings.slideFrames },
                { v -> applySettings(settings.copy(slideFrames = v)) }),
            // a big strip blank-then-fill
            // (split), whole in the first flush (whole), or split only while
            // the cache is off (auto)
            HostSetting("Slide fill", { ShellSettings.SLIDE_FILLS },
                { settings.slideFill },
                { v -> applySettings(settings.copy(slideFill = v)) }),
            // text through the firmware's texture cache —
            // off by default; on = fonts uploaded once
            // per lease, plane-0 strings as mode-14 draws
            HostSetting("Cached text", { ShellSettings.CACHED_TEXT },
                { settings.cachedText },
                { v -> applySettings(settings.copy(cachedText = v)) }),
            // the focused document's next and previous strips
            // staged in the cache's reserve — a notch is one draw. On by default; off
            // for the A/B
            HostSetting("Page staging", { ShellSettings.PAGE_STAGING },
                { settings.pageStaging },
                { v -> applySettings(settings.copy(pageStaging = v)) }),
            // the radio's connection priority — high (the
            // 15 ms regime every fast flush was measured on) or balanced (the
            // on-glass experiment for the ~50-minute arm rebuilds). The phone
            // asks for it at connect and again, paced, whenever the glasses
            // move the link to slower parameters.
            HostSetting("Link", { ShellSettings.LINK_PRIORITIES },
                { settings.linkPriority },
                { v -> applySettings(settings.copy(linkPriority = v)) }),
        )
    }

    /**
     * Build W (dec. B.3): a row for a HOST category ([hostCategories]) whose value is a SHARED setting — a field of
     * [ShellSettings], an item of Settings' record, so the PC holds it too (`Notify · alerts`, `Notify · cleared`).
     * The Settings window calls [HostSetting.apply] on the loop (its tap), and the change goes through
     * [applySettings] like every Global row's. Build each row ONCE and keep it: Settings matches a staged row by
     * identity.
     */
    fun sharedRow(name: String, options: List<String>, current: (ShellSettings) -> String,
        set: (ShellSettings, String) -> ShellSettings): HostSetting =
        HostSetting(name, options, { current(settings) }, { v -> applySettings(set(settings, v)) })

    /** Settings → <app>: font/size/style + depth rows, one STABLE set per
     *  window id (the Settings window matches staged rows by identity). */
    internal val appStyleRows = HashMap<String, List<HostSetting>>()
    /** The content's compositions this process ([composeContent] past its mode checks) — the
     *  pin that a Settings adjust notch composes the content once reads it. Loop-only. */
    internal var contentComposes = 0
    internal fun contentComposesForTest(): Int = contentComposes
    /** Exclusive mode's repaints that changed something ([composeContent] does not run there; the once-a-second pin). */
    internal var exclusiveRepaints = 0
    internal fun exclusiveRepaintsForTest(): Int = exclusiveRepaints

    /** The previous canvas frame, for [paintCanvasOf]'s shift detection — one
     *  buffer, reused, sized to the content area. */
    internal var canvasPrev: Gray8? = null

    /** The same, for exclusive mode's own damage path. */
    internal var exclusivePrev: Gray8? = null

    /** A canvas strip sent blank by [paintCanvasOf] whose content is still
     *  owed. */
    internal var canvasFillOwed = false

    /** A document's picture lines composed coarse ([coarseDoc]) whose full picture is still owed; [docFull] while the
     *  compose that brings it runs. */
    internal var docFillOwed = false
    internal var docFull = false

    /** The notice box's plane in the map [updatePlanes] last set (null: none) — what Encode's cells leave out. */
    internal var noticePlane: Compositor.PlaneRegion? = null
    /** Tests only (on the loop): the notice box's region in the plane map. */
    internal fun noticePlaneForTest(): Rect? = noticePlane?.rect
    /** Tests only (on the loop): the plane map [updatePlanes] last set. */
    internal fun planesForTest(): List<Compositor.PlaneRegion> = comp.planes

    // ------------------------------------------------------------------ slides
    // Its functions: ShellCompose.kt.
    // ------------------------------------------------------------------ pump
    // Its functions: ShellPump.kt.
    /** After every message: animations first (slides under, overlays over),
     *  chrome rides along, then the one atomic flush; preview settles last. */
    /** Set by the loop for the message the coming pump follows: true for a
     *  ring event or a typed line, false for everything else (ticks, pushes,
     *  animation continuations, completions). */
    internal var pumpPriority = false

    /** True from a gesture until its first flush goes out: that flush
     *  never carries telemetry — its bytes decide what the gesture feels
     *  like, and the readout measured 40–230 B of a 184–470 B first flush. */
    internal var inputFlushPending = false

    /** The input reserve's way out. Every pump that
     *  does not follow a ring event stops one short of the window; with that many image messages un-acked and
     *  nothing acked after them, no such pump has room, and the earlier messages can be released only by a later
     *  image ack, whose only source is such a pump — frames stop for everything but input, with no word,
     *  until the msgId counter comes round or the link ends. Keyed on what the room check itself reads
     *  (`inFlight`), not on the display flushes in flight: a staged strip's writes hold slots too.
     *  [completionsSeen]: every completion the loop handles. [reserveHeldAt]: that count at the last idle tick
     *  that found the reserve holding (-1: the last tick did not). [reserveYield]: the next pump may take the
     *  whole window. [reserveSaidAt]: the count at the last `link` note — one note per held episode. Loop-only;
     *  a session start clears the tick state; asleep, nothing is held (nothing is sent). */
    internal var completionsSeen = 0L
    internal var reserveHeldAt = -1L
    internal var reserveYield = false
    internal var reserveSaidAt = -1L

    // ------------------------------------------------------------------ build C3, stage DP2: transitions
    // Its functions: ShellTransitions.kt.
    /** What an act compares before and after: the mode, the window and its list level (Settings' adjust level changes a
     *  row, not the screen). [bottom] is the layout's bottom at the time (not compared). */
    internal data class ScreenKey(val mode: Mode, val window: String?, val level: Int) {
        var bottom = 0
        /** The screen's content plane at the time — 0 on the silent clock (no plane
         *  map), else the focused app's own Depth or Global ([contentDepth], as [updatePlanes] lays it). Not compared. */
        var plane = 0
        /** The act's effect, picked before its handler paints ([transitionPick]); null below stage 5 or with
         *  nothing checked. Not compared. */
        var pick: wm.damage.core.motion.Transitions.Effect? = null
        /** The effects that left the pick before it (an Encode this session cannot play), each with its reason. */
        val leftOut = ArrayList<Pair<wm.damage.core.motion.Transitions.Effect, String>>()
        /** The screen's cells as it stood before the act (Encode's out half), recorded only when Encode is the
         *  pick; not compared. */
        var cells: wm.damage.core.motion.CellLists.Screen? = null
    }

    /** The transition in hand (`FIRMWARE.md` §7.11: the out half, the held frame, the in half); null when none. */
    internal var transition: TransitionRun? = null
    internal var transitionActs = 0
    internal var transitionDeadlineGen = 0
    /** Tests only: the pick among a tier's checked effects (a random one at each use, `MOTION.md` §7). */
    @Volatile internal var transitionRandom: java.util.Random = java.util.Random()
    /** Tests only: RIGHT's in-half body is not read (a lost body) — the deadline's CLOSE of both slots ends it. */
    @Volatile internal var transitionBodyLostForTest = false
    /** Tests only: the in half's PLAY-AFTER is held back (the out half plays to done and keeps owning). */
    @Volatile internal var transitionHoldInHalfForTest = false
    /** Tests only: every pump returns at once, as one does when the window has no room — an act's transition stays
     *  owed while input arrives behind it. */
    @Volatile internal var pumpHeldForTest = false
    /** Tests only: asked in each pump after the poll — true: this pump goes as one with no
     *  room on the link (`pumpHeldForTest` returns before the poll, so it cannot make a switch fall in such a pump). */
    @Volatile internal var noRoomAfterPollForTest: (() -> Boolean)? = null
    internal fun transitionPhaseForTest(): String? = transition?.phase?.name
    /** Transitions that ran whole (RIGHT's in-half body, outcome 0) this process. */
    internal var transitionsWhole = 0
    internal fun transitionCountsForTest(): Pair<Int, Int> = transitionActs to transitionsWhole
    /** The transitions that ran whole, by effect id (tests: the walk's picks). */
    internal val transitionsWholeBy = HashMap<String, Int>()
    internal fun transitionsWholeByEffectForTest(): Map<String, Int> = HashMap(transitionsWholeBy)

    /** Tests only: the atlas reads as busy (a chunk queued or in flight) at the act. */
    @Volatile internal var atlasBusyForTest = false
    /** Tests only: the share of the step budget an Encode or Matrix half may take, in percent (the rule's: 80). */
    @Volatile internal var transitionShareForTest = wm.damage.core.motion.Transitions.SHARE_MAX_PERCENT

    /** The end of the hold's one period after a glyph run's in-half body (0: none); set by [transitionEnd] at
     *  that body, cleared at a session start (its keyframe ends every instance on both lenses). */
    internal var glyphHoldUntilMs = 0L
    /** A glyph hold's period was set and no pump has run since it ended — the held writes have not been
     *  let go yet (harnesses only: [idleApartFromMessages]). */
    internal var glyphHoldPumpOwed = false
    /** Tests only (on the loop): the hold as the five writers read it; the run in hand's programs and lists; page staging's
     *  records. */
    internal fun cacheWritesHeldForTest(): Boolean = cacheWritesHeld()
    internal fun transitionBuiltForTest(): wm.damage.core.motion.Transitions.Built? = transition?.built
    internal fun stagedRecordsForTest(): List<StagedRecord> = stage.records.values.toList()

    /** CLOSEs a transition's end owes: the next pump sends them alone, ahead of its frame; a session's start drops them
     *  (its keyframe ends every instance). */
    internal var transitionCloses: List<ByteArray> = emptyList()

    // ------------------------------------------------------------------ build C3, stage DM-T: Encode's cells
    /**
     * The text runs of the screen as it stands now: painted once into a scratch through [CachedText.survey] — only runs
     * of codes a face the glasses hold packs are recorded (the atlas's own split), into a list of the survey's own, and
     * nothing is counted (no face seen, no use, no character noted, no icon use — a thumbnail shown once is
     * not packed because a screen was recorded; no record in the frame's list). Content only: the chrome's few strings
     * are not cells (they show with the backdrop). The content painters damage the content area as they always do; the
     * screen being painted is the one on the panel or the one about to be, so that costs no byte. [screenRunCount] counts
     * every call (the one entry of both recordings and the test seam).
     */
    internal fun screenRuns(): List<wm.damage.core.comp.TextDraw> {
        val ct = cachedText ?: return emptyList()
        screenRunCount++
        val g = Gray8(comp.width, comp.height)
        return ct.survey(g) {
            if (mode == Mode.SILENT) wallClock().let { c -> SilentMode.paintAll(g, layout, c.hh, c.mm, settings.silentClock, silentSmallPainter(c)) }
            else when (val w = contentWindow()) {
                null -> kit.paintList(g, layout, main.view(), resting = main.resting)
                else -> when (val v = w.view()) {
                    is WindowView.ListView -> kit.paintList(g, layout, v)
                    is WindowView.DocView -> kit.paintDoc(g, layout, v)
                    is WindowView.CanvasView -> v.paint(g, layout.content)
                }
            }
        }
    }

    /** The screens recorded this process — 0 below stage 5 and for every effect
     *  but Encode, 2 per Encode act (the leaving screen at the pick, the arriving one at the act). */
    private var screenRunCount = 0
    internal fun screenRunsForTest(): Int = screenRunCount

    /** [runs] as Encode's cells over [area] ([CellLists.screen]): a face counts when the glasses hold it — live and acked
     *  (`GlyphAtlas.isAcked`) — and a run's track offsets are its plane's disparity (the compositor's last region holding
     *  its rect, as `Compositor.disparityAt` reads it), the notice box's region left out (the
     *  box is lifted at the act, so the text under it shows with its own plane's offset, not the box's). */
    internal fun screenCells(runs: List<wm.damage.core.comp.TextDraw>, area: Rect): wm.damage.core.motion.CellLists.Screen {
        val ct = cachedText; val a = atlas
        if (ct == null || a == null) return wm.damage.core.motion.CellLists.Screen.NoFit("cached text is off")
        val live = ct.live
        // the arriving screen: by value, not by identity — the compositor keeps its old list when
        // a plane map comes in equal (`Compositor.planes`), so after a second [updatePlanes] with nothing changed the
        // region in the map is not [noticePlane]'s object: by identity the box's plane would stay and the arriving text
        // under the box would take the box's offset (8 px off its glyph on each lens, found by a test)
        val box = noticePlane
        val planes = comp.planes.filter { it != box }
        return wm.damage.core.motion.CellLists.screen(runs, { s -> if (s in live && a.isAcked(s)) a.entry(s) else null }, { s -> ct.kernOf(s) },
            { r -> planes.lastOrNull { it.rect.contains(r) }?.disparity ?: 0 }, area)
    }

    /** Tests only: the screen on the panel as Encode's cells (on the loop). */
    internal fun screenCellsForTest(): Pair<List<wm.damage.core.comp.TextDraw>, wm.damage.core.motion.CellLists.Screen> =
        screenRuns().let { it to screenCells(it, Rect(0, 0, comp.width, layout.safe.bottom)) }
    /** Tests only: the atlas's entry of [spec] as the glasses hold it. */
    internal fun atlasEntryForTest(spec: FontSpec): GlyphAtlas.Entry? = atlas?.takeIf { it.isAcked(spec) && spec in cachedFontsLive }?.entry(spec)
    /** Tests only: the atlas lane has nothing queued and nothing in flight (on the loop). */
    internal fun atlasLaneIdleForTest(): Boolean = atlasInFlight == null && atlasQueue.isEmpty()
    /** Tests only: [block] evaluated once ON the loop, answered either way — by the loop's turn, or where a
     *  stopping loop drops it (nothing changes the shell's state there any more); at once with no loop alive, or when
     *  asked from the loop itself. The one door for a test to read what the loop changes in place (`OnLoop.kt`). */
    internal fun <T> readOnLoopForTest(block: () -> T): java.util.concurrent.CompletableFuture<T> {
        val out = java.util.concurrent.CompletableFuture<T>()
        val read: () -> Unit = { try { out.complete(block()) } catch (e: Throwable) { out.completeExceptionally(e) } }
        if (!loopAlive || turns.open()?.thread === Thread.currentThread()) read()
        else post(Msg.Run(dropped = read, tag = "test read", action = read))
        return out
    }

    // ------------------------------------------------------------------ chrome
    internal fun chromeState(): Chrome.State {
        val c = wallClock()
        val st = transport.state.value
        val rows = mainRows()
        val at = when (mode) {
            Mode.WINDOW, Mode.EXCLUSIVE -> rows.indexOf(current).coerceAtLeast(0)
            else -> rows.indexOf(main.focusedWindow()).coerceAtLeast(0)
        }
        val previewTarget = if (switcher.open) switcher.selected() else null
        val name = when {
            previewTarget != null -> previewTarget.name.uppercase()
            mode == Mode.WINDOW -> current?.name?.uppercase() ?: "MAIN"
            else -> "MAIN"
        }
        val icon = when {
            previewTarget != null -> previewTarget.icon
            mode == Mode.WINDOW -> current?.icon ?: IconKind.SETTINGS
            else -> IconKind.SETTINGS
        }
        val context = when {
            previewTarget != null -> "preview"
            mode == Mode.WINDOW -> current?.title() ?: ""
            else -> "${rows.size} windows" +
                (rows.count { it.dirty }.takeIf { it > 0 }?.let { " · $it unread" } ?: "")
        }
        return Chrome.State(
            windowName = name,
            windowIcon = icon,
            context = context,
            clock = c.hhmm,
            clockAmPm = c.amPm,
            glasses = glassesBattery, // sid-0x09 device-info response, f4.12
            phone = phoneBattery,
            windowCount = rows.size,
            windowAt = at,
            dirtyAt = rows.mapIndexedNotNull { i, w -> if (w.dirty) i else null }.toSet(),
            stackDepth = when (mode) {
                Mode.MAIN -> 1
                Mode.WINDOW -> 1 + (current?.levelDepth() ?: 1) + (if (stack.modal) 1 else 0)
                Mode.SILENT, Mode.EXCLUSIVE -> 1
            },
            op = opText,
            status = statusWord,
            inputEcho = inputEcho,
            thru = "${(st.bytesPerSecEma / 1000).toInt()}K/s · ${st.ackMsEma.toInt()}ms",
            compass = null,
            linkBars = if (st.connected) (if (st.leaseHeld) 4 else 2) else 0,
            linkDbm = st.rssiDbm,
            hostState = hostTag.text(time.millis()),
        )
    }

    @Volatile var phoneBattery: Chrome.Battery? = null

    /** Wire-fed batteries: glasses from the settings READ response (start +
     *  the 60 s poll). Blank until the wire reports — never invented. The ring
     *  cell has no working source: the glasses CANNOT relay ring battery (the
     *  stock sid-0x91 service accepts only the EVENT registration and never
     *  fills RingRawData — openCFW pb_service_ring.c on our 2.2.6.10 base +
     *  both captures), the ring has no standard Battery Service / no adv
     *  battery, and its vendor link is request/response with a custom
     *  checksum. The only source is the closed Even SDK. Not pursued
     *  (cosmetic) — `CLAIMS.md`. The relay listener stays wired in the
     *  transport in case a future CFW ever implements the push. */
    @Volatile internal var glassesBattery: Chrome.Battery? = null
    /** The glasses' level as the chrome will next paint it (null until the wire reports) — status lines and tests. */
    val glassesBatteryPct: Int? get() = glassesBattery?.pct

    /** The active window's id, or null at Main/silent — test introspection. */
    fun currentWindowId(): String? = if (mode == Mode.WINDOW || mode == Mode.EXCLUSIVE) current?.id else null
    /** Test introspection: is the shell in exclusive mode (§4.9)? */
    val exclusiveMode: Boolean get() = mode == Mode.EXCLUSIVE

    /** Which quiescence conditions are unmet — for a failed settle's message
     *  and the replica status line. Empty = quiescent. */
    fun quiescenceReport(): String = buildString {
        if (queued.get() != 0) append("queued=${queued.get()} ")
        if (!loopAlive) append("LOOP-ENDED ")
        loopHandling?.let { append("in=$it/${time.millis() - loopSince}ms ") }
        if (comp.hasPending) append("pending ")
        if (comp.needsKeyframe) append("keyframe ")
        if (inflightFlushes.isNotEmpty()) append("inflight=${inflightFlushes.size} ")
        noticePlayFlush?.let { append("noticePlay=$it ") }
        if (notifications.animating) append("notice-anim ")
        if (slides.any { it.active }) append("slides ")
        if (switcher.spinning) append("spin ")
        if (haltedEpoch != null) append("halted ")
        if (glassesSilent) append("glasses-silent ")
        transition?.let { append("transition=${it.phase} ") }
        if (transitionCloses.isNotEmpty()) append("closes=${transitionCloses.size} ")
        lastDivergence?.let { append("diverge[$it] ") }
        append("reports=$divergencesReported status='$statusWord'")
    }

    /** True when nothing is pending anywhere — test/selfcheck introspection. */
    fun isQuiescent(): Boolean = queued.get() == 0 && idleApartFromMessages()

    /** Everything quiescence asks for EXCEPT the message queue.
     *  Not idle while a glyph hold keeps cache writes back — its extra period ([glyphHoldUntilMs]), then until the pump
     *  after it has run and what it let go has landed (a harness that settled at the period's end would act just
     *  as the held atlas chunk went, and the next act would leave Encode and Matrix out). Only in a session that played a glyph
     *  run (the stamp is 0 otherwise). Read by the harnesses only (`isQuiescent`, [sampleIdle]); no product decision
     *  reads it. */
    private fun idleApartFromMessages(): Boolean =
        (glassesSilent || (!comp.hasPending && !comp.needsKeyframe && !comp.deferring)) && inflightFlushes.isEmpty() &&
            noticePlayFlush == null && !pictureOwed &&     // the notice's PLAY alone in flight is a flush in flight
            !notifications.animating && slides.none { it.active } && !switcher.spinning && transition == null && transitionCloses.isEmpty() &&
            !glyphHoldKeepsWritesBack()

    /** A glyph run's hold still keeps cache writes back, or what it let go is still on its way. */
    private fun glyphHoldKeepsWritesBack(): Boolean = glyphHoldUntilMs != 0L &&
        (time.millis() < glyphHoldUntilMs || glyphHoldPumpOwed || atlasQueue.isNotEmpty() || cacheWorkInFlight)

    /**
     * 🔴 An ATOMIC settled sample, for a harness that compares the shell's
     * state to the glass.
     *
     * `isQuiescent()` answers about ONE instant, from another thread, and the
     * caller then reads `comp.composed`, `comp.planes` and the simulator's
     * panels one after the other — three reads across a window in which the
     * shell can start and finish a whole repaint. Read that way, the
     * `--selfcheck` oracle fails about one run in ten with a whole-surface
     * difference that a second look agrees with (measured:
     * 16,963 px at 'scale130-reader-in', and the plane map printed with the
     * failure was one region short of the map the glass had been drawn under).
     * The scan is not wrong; the sample is torn.
     *
     * [block] runs ON the shell loop with NO other message queued and nothing
     * else pending, so nothing can move under it. Returns null when the shell
     * turned out not to be idle — the caller settles again and re-asks.
     */
    suspend fun <T : Any> sampleIdle(block: () -> T): T? {
        val out = kotlinx.coroutines.CompletableDeferred<T?>()
        post(Msg.Run(
            // a shell stopped between the ask and the loop answers "not idle"
            // rather than leaving the caller suspended for ever
            dropped = { out.complete(null) },
            // `queued == 1` is THIS message and nothing behind it
            action = { out.complete(if (queued.get() == 1 && idleApartFromMessages()) block() else null) },
        ))
        return out.await()
    }

    // ------------------------------------------------------------------ misc
    private fun splashFrame(): ByteArray {
        val g = Gray8(comp.width, comp.height)
        val f = FontSpec(Face.SYSTEM, 44, bold = true)
        val label = "DAMAGE"
        val w = text.measure(label, f)
        text.draw(g, Geometry.snapX((g.w - w) / 2), Geometry.snapY(g.h / 2 - 30), label, f, Level.HEAD)
        val f2 = FontSpec(Face.SYSTEM, 16)
        val sub = "damage-wm · first light pending"
        text.draw(g, Geometry.snapX((g.w - text.measure(sub, f2)) / 2), Geometry.snapY(g.h / 2 + 24), sub, f2, Level.DIM)
        return Zl.encodeCfw(Pack.rect(g, Rect(0, 0, g.w, g.h)))
    }

    // ------------------------------------------------------------------ sync
    /** [sync] = the shutdown form: the write has landed when this returns.
     *  The periodic form encodes on the loop and writes on the store's own
     *  thread, reporting a failed write back through the
     *  loop so the notice is raised where every other state mutation is. */
    private fun saveAll(sync: Boolean = false) {
        // settings are NOT re-put here: applySettings already wrote
        // every change, and the stored record keeps any field this build does
        // not know
        persistence.put("shell.state", buildJsonObject {
            put("current", current?.id ?: "")
            put("mode", mode.name)
            put("mainCursor", main.model.cursor.toString())
            put("notices", saveNotices())
        })
        for (w in windows) {
            try {
                persistence.put("window.${w.id}", w.saveState())
                // sub-records: per-item blobs. A stored sub-key the
                // window no longer holds is removed from the store.
                // ⚠ Only keys the window ITSELF reported this session may be
                // removed: a failed restore, or a
                // build that does not speak sub-records, must never turn
                // "didn't load it" into a removal of real data.
                // An EMPTY blob is not a record (an older build's store holds
                // it as a removal's mark): a window that returns one is refused
                // loudly and its stored record kept
                val subs = w.saveSubState().filter { (sk, blob) ->
                    // said ONCE per key per session: saveAll runs every couple
                    // of seconds and a standing defect must not become a stream
                    blob.isNotEmpty().also {
                        if (!it && emptySubSaid.add("${w.id}.$sk"))
                            Log.e("shell", "${w.id}.saveSubState() reported '$sk' as an EMPTY " +
                                "object — that is not a record; refused")
                    }
                }
                val prefix = "window.${w.id}."
                val reported = subReported.getOrPut(w.id) { HashSet() }
                reported.addAll(subs.keys)
                for ((sk, blob) in subs) persistence.put(prefix + sk, blob)
                for (k in persistence.keysWithPrefix(prefix)) {
                    val sk = k.removePrefix(prefix)
                    if (sk !in subs && sk in reported) persistence.remove(k)
                }
            } catch (e: Exception) {
                Log.e("shell", "saveState of ${w.id} failed", e)
            }
        }
        if (sync) {
            noteSaveLanded(persistence.save())
        } else {
            persistence.saveAsync { landed ->
                // back onto the loop; a shell already stopped drops it (the
                // synchronous shutdown save reports for itself)
                if (running) post(Msg.Run(dropped = {}) { noteSaveLanded(landed) })
            }
        }
    }

    /** Raise once per failure streak: an all-day driver on a full
     *  disk must not learn at the next restart that nothing persisted.
     *  A FAULT of class `state`, shown whatever Global `Notify · Damage` says (through the WM's
     *  courtesy door it would be dropped with that row off). LOOP-ONLY like [raiseFault],
     *  with one exception said at its call: `stopLocked`'s no-loop arm. The streak's latch is per
     *  session — cleared at [startLocked] beside the episodes' table. */
    private fun noteSaveLanded(landed: Boolean) {
        if (!landed && !saveFailureRaised) {
            saveFailureRaised = true
            raiseFault("state", "state save FAILED — changes will not survive a restart", urgent = true)
        } else if (landed) saveFailureRaised = false
    }

    /** Unread notifications the user could still see must survive a restart
     *  (§9.1) — current box first, then the queue. */
    private fun saveNotices(): JsonArray = buildJsonArray {
        val all = ArrayList<Notifications.Notice>()
        notifications.current?.let { all.add(it) }
        all.addAll(notifications.queued())
        for (n in all) add(buildJsonObject {
            put("source", n.source)
            put("thread", n.thread)
            put("body", n.body)
            put("time", n.timeHHMM)
            put("emergency", n.emergency)
            put("appId", n.appId ?: "")
            put("target", n.target ?: "")
            put("gatedBy", n.gatedBy ?: "")
            put("read", n.read)
            n.record?.let { put("recordId", it.id); put("recordOcc", it.occ) }
            if (n.actions.isNotEmpty()) put("actions", buildJsonArray {
                for (a in n.actions) add(buildJsonObject { put("id", a.id); put("label", a.label); put("arg", a.arg) })
            })
            n.ask?.let { a ->                                                         // the ask and its draft
                put("ask", buildJsonObject {
                    put("choices", buildJsonArray { for (c in a.choices) add(buildJsonObject { put("id", c.id); put("label", c.label) }) })
                    put("multi", a.multi)
                    a.text?.let { put("text", it) }
                })
                put("picked", buildJsonArray { for (id in n.picked) add(kotlinx.serialization.json.JsonPrimitive(id)) })
                put("typed", n.typed)
            }
            n.doc?.let { put("doc", it) }                                             // the card's address
        })
    }

    private fun restoreNotices(shellState: JsonObject?) {
        val arr = shellState?.get("notices") as? JsonArray ?: return
        for (e in arr) {
            try {
                val o = e.jsonObject
                if (o["read"]?.jsonPrimitive?.booleanOrNull == true) continue
                val recordId = o["recordId"]?.jsonPrimitive?.contentOrNull
                val recordOcc = o["recordOcc"]?.jsonPrimitive?.contentOrNull
                notifications.enqueueRestored(Notifications.Notice(
                    source = o["source"]?.jsonPrimitive?.contentOrNull ?: continue,
                    thread = o["thread"]?.jsonPrimitive?.contentOrNull ?: "",
                    body = o["body"]?.jsonPrimitive?.contentOrNull ?: "",
                    timeHHMM = o["time"]?.jsonPrimitive?.contentOrNull ?: "",
                    emergency = o["emergency"]?.jsonPrimitive?.booleanOrNull ?: false,
                    appId = o["appId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() },
                    target = o["target"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() },
                    gatedBy = o["gatedBy"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() },
                    record = if (recordId != null && recordOcc != null) wm.damage.core.app.NoticeRef(recordId, recordOcc) else null,
                    actions = (o["actions"] as? JsonArray)?.map { a -> a.jsonObject.let { Notifications.HostAction(
                        it["id"]!!.jsonPrimitive.content, it["label"]!!.jsonPrimitive.content, it["arg"]!!.jsonPrimitive.content) } }
                        ?: emptyList(),
                    ask = (o["ask"] as? JsonObject)?.let { a -> wm.damage.core.app.NoticeAsk(
                        (a["choices"] as JsonArray).map { c -> c.jsonObject.let { wm.damage.core.app.NoticeChoice(
                            it["id"]!!.jsonPrimitive.content, it["label"]!!.jsonPrimitive.content) } },
                        a["multi"]?.jsonPrimitive?.booleanOrNull ?: false, a["text"]?.jsonPrimitive?.contentOrNull) },
                    picked = (o["picked"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet(),
                    typed = o["typed"]?.jsonPrimitive?.contentOrNull ?: "",
                    doc = o["doc"]?.jsonPrimitive?.contentOrNull,
                ))
                o["doc"]?.jsonPrimitive?.contentOrNull?.let { deckFetch?.want(it) }   // a restored box fetches its card again
            } catch (ex: Exception) {
                Log.w("shell", "unreadable persisted notice skipped: ${ex.message}")
            }
        }
    }

    companion object {
        /** A card's band where its own title is wider than the widest box (the title is then its first heading). */
        const val CARD = "Claude"
        /** The per-app `Scroll effect` row's name (shown only at ladder stage 5, [settingsApps]). */
        const val APP_SCROLL_ROW = "Scroll effect"
        /** Pack.level for every 8-bit value — the emitter's quantiser, tabled. */
        internal val LEVEL = IntArray(256) { Pack.level(it) }
        /** Above this measured transfer term the link counts as slow:
         *  the two regimes measured 20 and 125 ms/KB; 50 ≈ 20 KB/s. */
        const val SLOW_LINK_MS_PER_KB = 50.0
        /** Flushes between two regime flips, at least. */
        const val REGIME_DWELL_FLUSHES = 10L
        /** Interval × (latency + 1) at or above this is the slow regime
         *  at once. The fast set is 15 ms / 1 (30), Android's balanced grant
         *  30–50 ms / 0; the glasses' idle set 105 ms / 4 (525). */
        const val SLOW_PARAMS_MS = 100.0
        /** An ack floor above this for [FLOOR_ALERT_MINUTES] minute
         *  ticks raises the notice — the fast floor measures ~60 ms, the slow
         *  parameters ~530. */
        const val FLOOR_ALERT_MS = 250.0
        const val FLOOR_ALERT_MINUTES = 2
        /** A face not drawn in this many frames may be evicted from a
         *  full atlas; a repack runs at most once per [ATLAS_REPACK_PACE_MS].
         *  Derived, not measured: a window switch composes a handful of
         *  frames, so the previous window's faces are stale a few notches
         *  in, while the chrome's are drawn every frame and never qualify. */
        /** Undelivered atlas chunks in a row before cached text is switched off. */
        const val ATLAS_UNDELIVERED_LIMIT = 3
        /** The wrap's PLAY tags, apart from the `motion` probe's (1, 2, 3, …); and the allowance for its start after the flush
         *  that carries it (the answer flushes' acks on his glasses, measured: 50–400 ms), added to its steps for how long
         *  the cells inside its areas wait. */
        const val WRAP_TAG = 0xB000
        /** The notice's PLAY tags (one per PLAY, cycling through 0x1000), apart from the wrap's — and apart from
         *  a transition's (its out half plays in the notice's slot 2 from `TransitionRun.TAG_OUT`, 0xC000;
         *  the mirror keeps one END record per (slot, tag) for the session, so a shared range would let an act's out PLAY write
         *  over a live notice timer's record and read its closed body as a divergence). */
        const val NOTICE_TAG = 0xE000
        /** Decisions BF (G4): the measured period's window (complete motions), its margin over the largest step, and how
         *  many ticks lower a window must call for before the period comes down. */
        const val PERIOD_WINDOW = 8
        /** The fires whose list is kept by tag ([reportListByTag]) — more than a burst's motions in flight. */
        const val REPORT_TAGS_KEPT = 64
        /** The wheel's glasses list and its two scroll entries' numbers (down, up); its
         *  tap entry is the rules' own number for a list that stages none (`LocalRules.tapEntry`: 0). */
        const val WHEEL_LIST = 2
        val WHEEL_ENTRIES: IntArray get() = intArrayOf(6, 7)
        /** An ask's rows' glasses list and its entries (down, up, the report-only tap): a window's list's numbers, one bound
         *  at a time (`FIRMWARE.md` §6.7). */
        const val ASK_LIST = 3
        val ASK_ENTRIES: IntArray get() = intArrayOf(3, 4, 5)
        const val PERIOD_MARGIN_MEASURED = 1.10
        /** A lowering waits this long with no input, and goes only by this many ticks or more. */
        const val PERIOD_QUIET_MS = 5_000L
        const val PERIOD_LOWER_MIN = 4
        const val WRAP_START_MS = 400L
        /** A staged record's write goes out in messages of this many bytes (a multiple of 4,
         *  under the atlas's 3,072 B messages). */
        const val STAGE_CHUNK = 3064
        /** Write failures in a row, readings that did not answer in a row, or shortfalls in the
         *  session, before staging is off for the session. */
        const val STAGE_FAILURES_MAX = 3
        /** A relay keep that records nothing — a strip is painted the way a live paint is,
         *  but its draws are not this frame's. */
        internal val NO_RECORDS = Rect(0, 0, 0, 0)
        /** Why Encode and Matrix leave an act's pick while the atlas is writing. */
        internal const val ATLAS_BUSY = "an atlas chunk is queued or in flight — the fonts it reads could move"
        const val ATLAS_RECENT_FRAMES = 12L
        const val ATLAS_REPACK_PACE_MS = 45_000L
        /** The last of the cache a face nobody is drawing may not be packed into — the
         *  faces in use gain glyphs there (a body face gains ~0.1 KB per new character, a
         *  first screen of a new window a few KB). */
        const val ATLAS_GROW_HEADROOM = 4 * 1024
        /** Consecutive ImgResCmd refusals that put the glasses to sleep. */
        const val REFUSALS_TO_SLEEP = 3
        /** The asleep shell's check pacing: the glasses' own state is
         *  read by the 60 s device-info poll, so a check between polls would
         *  learn nothing new. */
        const val SILENT_PACING_MS = 60_000L
        /** A loop message whose handler held the loop this long or more gets a `slow` note. */
        const val SLOW_HANDLER_NS = 250_000_000L
        /** One `silent` note per this many pacing checks while asleep: an
         *  hour at the 60 s pacing. */
        const val SILENT_CHECKS_PER_NOTE = 60
        const val DIVERGE_EPISODES_MAX = 3
        const val DIVERGE_QUIET_CHECKS = 10
        /** The agreement check compares every row at least this often (one a minute). */
        const val MIRROR_WHOLE_EVERY_NS = 60_000_000_000L

        /** How many depth regions a window may ask for inside the content
         *  area (§3, `DamageWindow.contentPlanes`). Every region splits the
         *  panel into more pieces, and the piece count is what the rect budget
         *  is spent on — a window that wants a dozen has misunderstood depth. */
        const val MAX_WINDOW_PLANES = 4

        /** Chrome never shrinks below the design size to fit a bar — the bar
         *  is already sized for it at 100 %; the cap only limits growth. */
        const val CHROME_SCALE_FLOOR = 1.0
        /** The transport faults the phone hears: a feature
         *  held back after a reset, a build without the required capabilities, a stalled window.
         *  Every other transport fault is a notice on the glasses only. */
        val URGENT_TRANSPORT_FAULTS = setOf("holdback", "capability", "stall")
        /** Transport faults that are the EXPECTED answer to a frame that lands after the shell went to
         *  sleep — a journal note, never a notice: the firmware's
         *  own refusal of an image (`imgres`), and the model's refusal of a v2 op, a cached draw or a
         *  cache write decoded with no lease — `decode` from the simulator's transport
         *  (`SimTransport`), `mirror/decode` from a hardware transport's mirror (`CfwTransportBase`). */
        val FAULTS_EXPECTED_ASLEEP = setOf("imgres", "decode", "mirror/decode")
        /** The list rhythm's inputs: the row face every list
         *  draws its main text in (Clear Sans 18 through the window's own
         *  transform — a Fira or Mono list inks a little less at the same
         *  scale and gets that much extra leading), the rows' text offset,
         *  and the lens's slack around two lines — 5 + 27 = 32 and
         *  2 × 27 + 10 = 64 at 100 %. */
        const val ROW_FACE_PX = 18
        const val ROW_TEXT_Y = 5
        const val LENS_SLACK = 10

        fun systemClock(): LocalClock {
            val now = java.time.LocalTime.now()
            val h12 = if (now.hour % 12 == 0) 12 else now.hour % 12
            return LocalClock(now.hour, now.minute,
                "%d:%02d".format(h12, now.minute), if (now.hour < 12) "AM" else "PM")
        }
    }
}
