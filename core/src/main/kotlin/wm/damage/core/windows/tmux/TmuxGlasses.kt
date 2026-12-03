package wm.damage.core.windows.tmux

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonElement
import wm.damage.core.app.Answer
import wm.damage.core.app.LocalWindowSource
import wm.damage.core.app.MemoryRecord
import wm.damage.core.app.Op
import wm.damage.core.app.SourceListener
import wm.damage.core.app.WindowSource
import wm.damage.core.app.WindowState
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.gfx.Level
import wm.damage.core.shell.ActivationSource
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.DocModel
import wm.damage.core.shell.Draw
import wm.damage.core.shell.HostSetting
import wm.damage.core.shell.KeyboardSurface
import wm.damage.core.shell.ListModel
import wm.damage.core.shell.ShellServices
import wm.damage.core.shell.WindowView
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.util.Log

/**
 * TMUX — watch and drive real tmux sessions from the glasses (TMUX.md, all
 * verdicts locked 2026-08-31). Levels, mapped onto the §1 grammar:
 *
 *   SESSIONS (list)  every host's sessions, waiting-first; wrap-to-end rows
 *                    create a session per host (auto-named g2-N)
 *   LIVE (canvas)    the pane as FLOWED TEXT (2026-08-31, the grid
 *                    retirement — Adam: "it's just text ... embrace our
 *                    ability to present the terminal better"): logical lines
 *                    (`-J`), wrapped at our width through the per-app
 *                    font/size/style, SGR -> levels, rule lines drawn as
 *                    rules, a tail cursor marker; the GRID (TermRender)
 *                    survives only for alternate-screen TUIs. Scroll-up
 *                    enters history, tap descends to keys
 *   HISTORY (document, SCR S1a H: the kernel's slide moves it) a FROZEN
 *                    scrollback snapshot (G2CC's lesson: history does not
 *                    shift under the reader) through the SAME flow — same
 *                    face, size, width, colours (Adam 2026-08-31: no font/size
 *                    switch when scrolling); notches move 5 display lines, and
 *                    the notch that reaches the live edge RETURNS TO LIVE;
 *                    double-tap returns too; a single tap does nothing (Adam,
 *                    2026-11-17)
 *   KEYS (list)      the quick dozen (verdict 4) + Snippets/Type/Windows/
 *                    Session…; every send drops back to LIVE to watch it run
 *   plus SNIPPETS, WINDOWS (view any window non-invasively), SESSION_ACTIONS
 *   (mute · fit-to-glass · select-window · rename · kill), KILL_CONFIRM and
 *   TYPE_CONFIRM (typed text ALWAYS stages here before anything runs).
 *
 * Keys reach ONE explicitly opened target only (the G2CC rule). Every
 * provider failure lands in the one-shot [notice] riding the title (their D3
 * lesson: send failures must show ON GLASS, not in a log).
 *
 * Build S1-3 B14 (`CONTRACT.md` §11.1): the glasses' presenter of Tmux's [core]. Alerts, the mutes, Context rows and
 * Size are the core's record items, read through [source] (the PC's record, or the phone's working copy): the fields
 * below stay this presenter's own state, and what input changes goes to the source as an op right after the field
 * changes, so the first flush is today's. Another device's write is taken as it arrives, unless an op of this view on
 * that row is still unanswered (the latest input wins). The PC raises the alerts into its notice record (`TmuxCore`);
 * the waiting mark and Main's tick stay derived here. The local `window.tmux` blob keeps this view's own state only:
 * the open session and the capture pace (one pace per PC, as today).
 */
/** The name the window had before its conversion, kept for the sites that name its type (the tests, the tools). */
typealias TmuxWindow = TmuxGlasses

/** The compatibility factory (build S1-3 B14): Tmux over a record of its own in memory — the test sites, `--selfcheck`
 *  and the tools build it this way; the hosts build the presenter over their own record. It raises no alert. */
fun TmuxWindow(text: TextRasterizer, provider: TmuxProvider, bg: CoroutineScope): TmuxGlasses {
    val core = TmuxCore()
    return TmuxGlasses(text, provider, bg, core, LocalWindowSource(core, MemoryRecord(TmuxCore.ACTIONS)))
}

class TmuxGlasses(
    private val text: TextRasterizer,
    private val provider: TmuxProvider,
    private val bg: CoroutineScope,
    val core: TmuxCore,
    val source: WindowSource,
) : DamageWindow("tmux", "Tmux", IconKind.TERMINAL) {

    private enum class Level_ { SESSIONS, LIVE, HISTORY, KEYS, SNIPPETS, WINDOWS, SESSION_ACTIONS, KILL_CONFIRM, TYPE_CONFIRM }

    private var level = Level_.SESSIONS
    private val sesModel = ListModel()
    private val keysModel = ListModel()
    private val snipModel = ListModel()
    private val winModel = ListModel()
    private val actModel = ListModel()
    private val confirmModel = ListModel()

    /** Every measure/draw goes through the per-app style (Style.kt). */
    private val tx = styledText(text)
    /** The FLOW view (2026-08-31, the grid retirement): normal panes render
     *  as wrapped typographic text; [renderer] (the grid) survives only as
     *  the alternate-screen fallback — a full-screen TUI needs its lattice. */
    private val flow = FlowRender(tx)
    private val renderer = TermRender(tx)
    private var services: ShellServices? = null

    // ---- provider-pushed state (mutated on the shell loop only) ----
    private var sessions: List<TmuxSessionInfo> = emptyList()
    private var cfg = TmuxConfig()
    /** P6 item 2: the ages the session rows printed at the last status push (shell loop only, as the two above). */
    private var shownAges: List<String> = emptyList()
    private var provState = ""
    private var target: TmuxTarget? = null
    private var frame: PaneFrame? = null

    // ---- history (frozen at entry; through the LIVE flow — same face, size
    // and width as the pane; its place is the document's top line) ----
    /** SCR S1a: what HISTORY shows, ONE object per entry and null outside it (shell loop only). The PC's answer and a
     *  wrap on their way name the object they were started for, so once he has left — or is in another session's
     *  history — there is nothing for them to land in. */
    private class Hist {
        /** The PC's answer, until its lines are laid out. */
        var answer: List<String>? = null
        /** The frozen logical lines, the same laid out at [width], and whether a font change left that stale. */
        var raw: List<String>? = null
        var lines: List<FlowRender.DLine>? = null
        /** SCR S1a L: [raw] is the live capture's own lines, this many of them at least above its screen: the PC's answer
         *  goes above them ([joinOlder]), it does not replace them. 0: there were none to start from. */
        var context = 0
        /** What went wrong in THIS history, for the title while he is in it. */
        var said: String? = null
        var width = 0
        var stale = false
        /** The newest wrap asked ([layHistory]): an older one's result is dropped. */
        var ask = 0
    }
    private var hist: Hist? = null
    private val histModel = DocModel()

    // ---- windows level ----
    private var wins: List<TmuxWinInfo> = emptyList()

    // ---- typed text (verdict 1: via the replicas; always confirm-to-run) ----
    private enum class TypedPurpose { SEND, RENAME }
    private var typed: String? = null
    private var typedPurpose = TypedPurpose.SEND
    private var typedReturn = Level_.LIVE
    /** The §4.8 keyboard's draft, kept across a cancel (Adam: draft kept). */
    private var typedDraft = ""
    /** Rename armed from Session… — the NEXT typed line is the new name. */
    private var renameArmed = false

    // ---- settings (the Settings window's Tmux category — verdict 6) ----
    private var wantContext = true            // grid fallback only since the flow rework
    private var alertsOn = true               // verdict 3: on for all + mute
    private var heightPref: Int? = 480        // TMUX.md §3.3: 480 is the design point
    /** Capture pacing (2026-08-31, "1 s configurable"): pushed to the provider
     *  on apply and on restore, so the host polls at the chosen cadence. */
    private var paceMs = 1_000L
    private val muted = LinkedHashSet<String>()   // "host/session"

    /** One-shot failure/notice text riding the title (G2CC D3). */
    private var notice: String? = null

    private val fRow = FontSpec(Face.MONO, 18)
    private val fSmall = FontSpec(Face.MONO, 14)
    private val fRead = FontSpec(Face.MONO, 16)
    private val fBig = FontSpec(Face.MONO, 18, bold = true)

    override val preferredHeight: Int? get() = heightPref
    override val needs: Set<Need> = setOf(Need.HOST)

    private fun mutedKey(s: TmuxSessionInfo) = "${s.host}/${s.name}"
    private fun mutedKey(t: TmuxTarget) = "${t.host}/${t.session}"

    private val listener = object : TmuxProvider.Listener {
        override fun status(sessions: List<TmuxSessionInfo>, cfg: TmuxConfig) {
            onShell("status") {
                // P6 item 2 (the loop-cost sweep's LC-1, its source half): the PC's `statusLoop` sends every 2.8 s,
                // changed or not; ask only when what the list shows changed — the sessions, the config, or an age
                // a row prints (`age()` reads the clock when the row is painted)
                val ages = sessions.map { age(it.activity) }
                val changed = sessions != this@TmuxGlasses.sessions || cfg != this@TmuxGlasses.cfg || ages != shownAges
                shownAges = ages
                this@TmuxGlasses.sessions = sessions
                this@TmuxGlasses.cfg = cfg
                dirty = alertsOn && sessions.any { it.waiting && mutedKey(it) !in muted }
                if (changed && level == Level_.SESSIONS) services?.requestRender(this@TmuxGlasses)
            }
        }

        override fun frame(target: TmuxTarget, frame: PaneFrame) {
            onShell("frame") {
                if (target != this@TmuxGlasses.target) return@onShell
                this@TmuxGlasses.frame = frame
                if (level == Level_.LIVE) services?.requestRender(this@TmuxGlasses)
            }
        }

        /** S1-3 B14: the PC raises the alert into its notice record (`TmuxCore`; deep-linked, one box per session,
         *  today's body); here a waiting edge only marks the window, as before. */
        override fun alert(session: TmuxSessionInfo) {
            onShell {
                if (!alertsOn || mutedKey(session) in muted) return@onShell
                dirty = true
            }
        }

        override fun state(state: String) {
            onShell("state") {
                if (provState != state) {
                    provState = state
                    // every level shows it now (the title carries it off the
                    // live pane, review §30), so every level is re-drawn
                    services?.requestRender(this@TmuxGlasses)
                }
            }
        }
    }

    /** Every provider push hops to the shell loop before touching state the
     *  view reads — the Reader threading rule (review round 1's reader race). */
    private fun onShell(action: () -> Unit) {
        services?.runOnShell(action) ?: action()
    }

    /** §72: a push whose newest instance supersedes the older ones — held, the latest per key, while no session is live. */
    private fun onShell(key: String, action: () -> Unit) {
        services?.runOnShell("tmux.$key", action) ?: action()
    }

    private fun hostSuffix(host: String): String =
        if (hosts().size <= 1) "" else " · $host"

    private fun hosts(): List<String> {
        val fromSessions = sessions.map { it.host }.distinct()
        return fromSessions.ifEmpty { listOf("local") }
    }

    override fun onRegistered(ctx: ShellServices) {
        services = ctx
        fromSource(source.state())
        // S1-3 B14: the PC's record notice of a waiting session marks the window as the raise did; fix A5: its body
        // carries no pane content, so the waiting line is added here from the session this presenter holds at full
        // level — once its status says it waits (the provider sends that status before the alert), never a stale line
        ctx.noticeFormatter(id) { rec ->
            if (alertsOn && rec.thread !in muted) { dirty = true; ctx.requestRender(this) }
            sessions.firstOrNull { it.waiting && mutedKey(it) == rec.thread }?.let { "${rec.body}: ${it.lastLine}" } ?: rec.body
        }
        provider.addListener(listener)   // the waiting mark live from registration on
    }

    /** Unhook from the provider — a rebuilt stack replaces this window while
     *  the provider outlives it (the LensView.detach precedent): a detached
     *  window's listener must not keep receiving pushes. S1-3 B14: and from the
     *  source, which outlives it on the PC. */
    fun detach() {
        provider.subscribe(listener, null)
        provider.removeListener(listener)
        source.removeListener(onSource)
        services?.noticeFormatter(id, null)
    }

    // ================================================================ the record (S1-3 B14)
    /** Per row: ops of this view not yet answered — while one is, the record's value of that row is older than this
     *  view's input and is not taken (the latest input wins). */
    private val sending = HashMap<String, Int>()

    /** The record's state into this view (another device's write, a migrated row, this view's own from an earlier
     *  run); true when something drawn changed. */
    private fun fromSource(st: WindowState): Boolean {
        var drawn = false
        if (TmuxCore.ALERTS !in sending) {
            val v = TmuxCore.alertsOn(st)
            if (v != alertsOn) { alertsOn = v; if (!v) dirty = false; drawn = true }
        }
        if (TmuxCore.CONTEXT !in sending) {
            val v = TmuxCore.context(st)
            if (v != wantContext) { wantContext = v; renderer.invalidate(); drawn = true }
        }
        if (TmuxCore.SIZE !in sending) {
            val v = TmuxCore.size(st).takeIf { it != 0 }
            if (v != heightPref) { heightPref = v; drawn = true }
        }
        val rec = TmuxCore.mutedSet(st)
        for (k in (rec + muted).toList()) {
            if (TmuxCore.MUTE + k in sending) continue
            val on = k in rec
            if (on != (k in muted)) { if (on) muted.add(k) else muted.remove(k); drawn = true }
        }
        return drawn
    }

    /** Input changed [row] to [value] (on the loop, after its field): the op follows at once. */
    private fun send(row: String, value: JsonElement) {
        sending[row] = (sending[row] ?: 0) + 1
        source.act(TmuxCore.setDraft(row, value).let {
            if (row.startsWith(TmuxCore.MUTE)) it.copy(action = TmuxCore.MUTE_ACTION) else it
        })
    }

    private val onSource = object : SourceListener {
        override fun changed(state: WindowState, keys: Set<String>) {
            // before registration nothing reads the fields; `onRegistered` takes the state then
            services?.runOnShell("tmux.source") {
                if (fromSource(source.state())) services?.requestRender(this@TmuxGlasses)
            }
        }

        override fun answered(op: Op, answer: Answer) {
            val s = services
            if (s == null) {
                onAnswer(op, answer)
                return
            }
            s.runOnShell { onAnswer(op, answer) }
        }
    }

    /** An answer to one of this view's ops: its row is free again; a refusal for good is said on the title. */
    private fun onAnswer(op: Op, a: Answer) {
        if (op.window != TmuxCore.WINDOW) return
        val row = op.targets.firstOrNull() ?: return
        val left = (sending[row] ?: 1) - 1
        if (left <= 0) sending.remove(row) else sending[row] = left
        if (a is Answer.Refused) {
            Log.e("tmux", "the record refused $row: ${a.reason}")
            notice = "$row not applied: ${a.reason}"
            services?.requestRender(this)
        }
        if (left <= 0 && fromSource(source.state())) services?.requestRender(this)
    }

    init {
        source.addListener(onSource)
    }

    /** Focused right now — a PARKED window must never resubscribe (R4#2:
     *  the G2CC orphan-poll lesson; onDeactivate unsubscribed on purpose). */
    private var active = false

    override fun onActivate(ctx: ShellServices, from: ActivationSource) {
        services = ctx
        active = true
        // Adam's rule, 2026-09-04 (HOLDEM.md §3): "going to Tmux from Main
        // should present a list of sessions, but Switcher to Tmux should go
        // directly into the last session where I left off".
        if (from == ActivationSource.MAIN) goRoot()
        // the subscription keys to the TARGET, not the level (R6#1): parking
        // at a DEEP level (Snippets, Session…, a confirm) unsubscribed, and
        // returning + backing to LIVE re-armed nothing — a silently frozen
        // pane. While a target exists, focus re-arms it.
        if (target != null) resubscribe()
    }

    /** MAIN entry: the session list. Leaving the session releases the capture
     *  subscription exactly as back() does (R4#2 — a parked target is an
     *  orphan 1 Hz poll); the session we were in is remembered only as the
     *  list cursor, so one tap resumes it. */
    private fun goRoot() {
        if (level == Level_.SESSIONS) return
        val t = target
        target = null
        frame = null
        hist = null
        typed = null
        renameArmed = false
        provider.subscribe(listener, null)
        level = Level_.SESSIONS
        if (t != null) {
            val i = sessions.indexOfFirst { it.host == t.host && it.name == t.session }
            if (i >= 0) sesModel.cursor = i
        }
    }

    override fun onDeactivate() {
        active = false
        provider.subscribe(listener, null)   // parked windows hold no capture loop (G2CC's orphan-poll lesson)
    }

    override fun onLayoutChanged() {
        renderer.invalidate()
        flow.invalidate()
        val h = hist ?: return
        if (h.width != wrapWidth()) layHistoryAgain(h)
        else if (!h.stale) histModel.topLine = minOf(histModel.topLine, histMaxTop(h))      // a taller content shows more lines
    }

    override fun onFontScaleChanged(scale: Double) {
        renderer.invalidate()
        flow.invalidate()
        hist?.let { layHistoryAgain(it) }
    }

    private fun layHistoryAgain(h: Hist) {
        h.stale = true
        layHistory(h)
    }

    /** [FlowRender.wrapWidth] of the content area. */
    private fun wrapWidth(): Int = services?.docContentWidth() ?: 564

    private fun resubscribe() {
        provider.subscribe(listener, target)
    }

    // ------------------------------------------------------------------ views
    override fun view(): WindowView = when (level) {
        Level_.SESSIONS -> sessionsView()
        Level_.LIVE -> WindowView.CanvasView(
            paint = { g, r -> paintLive(g, r) },
            onScroll = { d -> if (d < 0) enterHistory() },   // scroll-up = time; down at live = no-op
            onTap = { level = Level_.KEYS; keysModel.cursor = 0 },
        )
        // a single tap in scrollback does nothing (Adam, 2026-11-17): a swipe read as a tap opened the keys, and
        // backing out of them landed on live, losing his place. Double-tap or a scroll past the end leaves it.
        Level_.HISTORY -> historyView()
        Level_.KEYS -> listView(keysModel, { keysRows().size }, { g, i, r, dim -> paintPlainRow(g, keysRows()[i], i, r, dim) },
            { g, r, i -> paintPlainLens(g, r, keysRows().getOrElse(i) { "" }) }, { i -> keysCommit(i) })
        Level_.SNIPPETS -> listView(snipModel, { cfg.snippets.size + 1 },
            { g, i, r, dim -> paintPlainRow(g, snipRows()[i], i, r, dim) },
            { g, r, i -> paintPlainLens(g, r, snipRows().getOrElse(i) { "" }) }, { i -> snipCommit(i) })
        Level_.WINDOWS -> listView(winModel, { wins.size },
            { g, i, r, dim -> paintWinRow(g, i, r, dim) },
            { g, r, i -> paintPlainLens(g, r, wins.getOrNull(i)?.let { "${it.idx}: ${it.name}" } ?: "") },
            { i -> winCommit(i) })
        Level_.SESSION_ACTIONS -> listView(actModel, { actionRows().size },
            { g, i, r, dim -> paintPlainRow(g, actionRows()[i], i, r, dim) },
            { g, r, i -> paintPlainLens(g, r, actionRows().getOrElse(i) { "" }) }, { i -> actionCommit(i) })
        Level_.KILL_CONFIRM -> listView(confirmModel, { 2 },
            { g, i, r, dim -> paintPlainRow(g, killRows()[i], i, r, dim) },
            { g, r, i -> paintPlainLens(g, r, killRows().getOrElse(i) { "" }) }, { i -> killCommit(i) })
        Level_.TYPE_CONFIRM -> listView(confirmModel, { 2 },
            { g, i, r, dim -> paintPlainRow(g, typeRows()[i], i, r, dim) },
            { g, r, _ -> paintTypedLens(g, r) }, { i -> typeCommit(i) })
    }

    private fun listView(model: ListModel, count: () -> Int,
        row: (Gray8, Int, Rect, Boolean) -> Unit, lens: (Gray8, Rect, Int) -> Unit,
        commit: (Int) -> Unit): WindowView.ListView =
        WindowView.ListView(model, count, row, lens, { i -> notice = null; commit(i) })

    // ------------------------------------------------------------------ sessions
    private fun sessionsView(): WindowView.ListView {
        val hostList = hosts()
        return listView(sesModel, { sessions.size + hostList.size },
            { g, i, r, dim -> paintSessionRow(g, i, r, dim) },
            { g, r, i -> paintSessionLens(g, r, i) },
            { i -> sessionsCommit(i) })
    }

    private fun paintSessionRow(g: Gray8, i: Int, r: Rect, dim: Boolean) {
        val hostList = hosts()
        if (i >= sessions.size) {
            val host = hostList.getOrElse(i - sessions.size) { "local" }
            paintPlainRow(g, "+ new session${hostSuffix(host)}", i, r, dim)
            return
        }
        val s = sessions[i]
        val lv = if (dim) Level.DIM else Level.BODY
        if (s.waiting) g.fillRect(r.x + 8, r.y + r.h / 2 - 4, 8, 8, if (dim) Level.MID else Level.HOT)
        else if (s.attached) g.fillRect(r.x + 10, r.y + r.h / 2 - 3, 6, 6, Level.DIM)
        drawFit(g, r.x + 28, r.y + 5, s.name, if (s.waiting && !dim) Level.HEAD else lv, fRow, r.w - 200)
        drawRight(g, r.right - 16, r.y + 8,
            "${s.windows}w${hostSuffix(s.host)} · ${age(s.activity)}", Level.DIM, fSmall)
    }

    private fun paintSessionLens(g: Gray8, r: Rect, i: Int) {
        if (i >= sessions.size) {
            val host = hosts().getOrElse(i - sessions.size) { "local" }
            drawFit(g, r.x + 16, r.y + 6, "+ new session${hostSuffix(host)}", Level.HEAD, fBig, r.w - 32)
            drawFit(g, r.x + 16, Draw.lineBelow(tx, fBig, r.y + 6, r.y + 34), "tap to create g2-N, detached", Level.BODY, fSmall, r.w - 32)
            return
        }
        val s = sessions[i]
        val head = s.name + hostSuffix(s.host) + (if (s.waiting) " — wants input" else "")
        drawFit(g, r.x + 16, r.y + 6, head, if (s.waiting) Level.HOT else Level.HEAD, fBig, r.w - 32)
        drawFit(g, r.x + 16, Draw.lineBelow(tx, fBig, r.y + 6, r.y + 34), sanitize(s.lastLine).ifEmpty { "(no output)" }, Level.BODY, fSmall, r.w - 32)
    }

    private fun sessionsCommit(i: Int) {
        if (i < sessions.size) {
            open(TmuxTarget(sessions[i].host, sessions[i].name))
            return
        }
        val host = hosts().getOrElse(i - sessions.size) { "local" }
        busy("creating a session on $host") {
            val name = provider.newSession(host)
            // apply-only-if-undisturbed (R3s#2): a slow ssh host must not
            // yank the user out of a session they opened meanwhile
            onShell {
                if (active && level == Level_.SESSIONS) open(TmuxTarget(host, name))
                else {
                    // parked or navigated away (R5#3): never resubscribe a
                    // parked window — the notice waits for the next focus
                    notice = "session $name created on $host"
                    services?.requestRender(this@TmuxGlasses)
                }
            }
        }
    }

    private fun open(t: TmuxTarget) {
        target = t
        frame = null
        hist = null
        level = Level_.LIVE
        renameArmed = false
        resubscribe()
        services?.requestRender(this)
    }

    /** §16.1 deep link — `session:<host>:<name>` (a tmux session name cannot
     *  hold a colon, so the LAST colon splits it): the alert notice's tap
     *  lands in the live view of the session that wants input. The session
     *  list may lag the alert, so the target opens whether or not it is
     *  listed yet — a session that is gone reports through the live view's
     *  own state line, never silently. */
    override fun open(target: String): Boolean {
        val spec = target.removePrefix("session:")
        if (spec == target) return false
        val cut = spec.lastIndexOf(':')
        if (cut <= 0 || cut == spec.length - 1) return false
        typed = null
        open(TmuxTarget(spec.substring(0, cut), spec.substring(cut + 1)))
        return true
    }

    // ------------------------------------------------------------------ live
    private fun paintLive(g: Gray8, rect: Rect) {
        g.fillRect(rect, Level.BG)
        val f = frame
        if (f == null) {
            drawFit(g, rect.x + 16, rect.y + 12, "capturing ${target?.label ?: "?"}…", Level.BODY, fRow, rect.w - 32)
            if (provState.isNotEmpty()) {
                drawFit(g, rect.x + 16, rect.y + 44, provState, Level.DIM, fSmall, rect.w - 32)
            }
            return
        }
        // FLOW for normal panes (the terminal is text); the GRID only when a
        // full-screen TUI owns the pane and flowed text would lie about it
        if (f.alternate) renderer.render(g, rect, f, wantContext)
        else flow.renderTail(g, rect, f)
        if (provState.isNotEmpty()) {
            // the staleness surface (§10.5): the view stays, the trouble is SAID.
            // Placed from the face's MEASURED ink, never a constant: JetBrains
            // Mono 14 inks exactly 20 rows at 100 %, and `rect.bottom - 20`
            // ran 2 rows past the content rect at 115 % and 5 at 130 % —
            // ink outside the damaged rect, the §27 class (review §28 #3)
            val ink = tx.metrics(fSmall).let { it.ascent + it.descent }
            drawFit(g, rect.x + 16, rect.bottom - ink, provState, Level.HOT, fSmall, rect.w - 32)
        }
    }

    // ------------------------------------------------------------------ history
    private fun enterHistory() {
        val t = target ?: return
        val h = Hist()
        val f = frame
        // SCR S1a L: a normal pane's capture carries lines above its screen — the first notch moves in those (already
        // wrapped: the live pane's own layout), and the PC's 1,000 lines go above them when they arrive
        if (f != null && !f.alternate && f.contextRows > 0) {
            h.raw = f.lines
            h.context = f.contextRows
            h.width = wrapWidth()
            h.lines = flow.wrap(f.lines, h.width)
        }
        hist = h
        histModel.topLine = maxOf(0, histMaxTop(h) - HIST_STEP)          // one notch into the past
        level = Level_.HISTORY
        bg.launch {
            try {
                val raw = provider.history(t, HISTORY_LINES)
                onShell { if (hist === h) { h.answer = raw; layHistory(h) } }      // left while capturing: stay left
            } catch (e: Exception) {
                historyFailed(h, "capturing scrollback", e)
            }
        }
    }

    /** SCR S1a W: lay [h]'s lines out — the PC's answer joined above the local ones first — OFF the loop (1,000 lines
     *  parsed, sanitized and measured; WINDOWS.md §6.5), in a renderer of its own. Asked on the loop with the width and
     *  the style of now; a later ask (a font, a width, the answer) supersedes it, so lines of two widths never meet and
     *  an old wrap never lands. Until it lands the lines on screen stay, or — after a font change, which they no longer
     *  fit — a line says what is happening. */
    private fun layHistory(h: Hist) {
        val answer = h.answer
        val local = h.raw
        if (answer == null && local == null) return          // still capturing
        val ask = ++h.ask
        val width = wrapWidth()
        bg.launch {
            try {
                val t0 = System.nanoTime()
                val joined = if (answer != null && local != null) joinOlder(local, h.context, answer) else null
                val unjoined = answer != null && local != null && joined == null
                val raw = joined ?: local ?: answer!!
                val lines = FlowRender(tx).wrap(raw, width)
                Log.i("tmux", "scrollback: ${raw.size} lines laid out as ${lines.size} in ${(System.nanoTime() - t0) / 1_000_000} ms")
                onShell {
                    if (hist !== h || h.ask != ask) return@onShell
                    // his place holds: as many lines below the top one as before (what joins goes above them); the first
                    // lines of an entry start one notch back
                    val below = h.lines?.let { it.size - histModel.topLine }
                    h.raw = raw
                    h.lines = lines
                    h.width = width
                    h.answer = null
                    h.stale = false
                    histModel.topLine = (if (below != null) lines.size - below else histMaxTop(h) - HIST_STEP).coerceIn(0, histMaxTop(h))
                    if (unjoined) {
                        Log.w("tmux", "scrollback: the capture's ${answer!!.size} lines do not hold the pane's top lines — not joined")
                        h.said = "older lines not joined"
                    }
                    services?.requestRender(this@TmuxGlasses)
                }
            } catch (e: Exception) {
                historyFailed(h, "laying the scrollback out", e, ask)
            }
        }
    }

    /** A capture or a wrap that failed must not strand HISTORY (2026-08-31: a flag left set froze the window until a
     *  restart): the lines he is reading stay, and the title says it; without any, back to LIVE with the notice. Any
     *  thread. */
    private fun historyFailed(h: Hist, what: String, e: Exception, ask: Int? = null) {
        Log.e("tmux", "$what failed: ${e.message}")
        onShell {
            if (hist !== h || (ask != null && ask != h.ask)) return@onShell       // he left it, or a newer wrap runs: the log has it
            val said = "$what failed: ${e.message?.take(90)}"
            if (h.lines != null && !h.stale) h.said = said
            else { leaveHistory(); notice = said }
            services?.requestRender(this)
        }
    }

    private fun leaveHistory() {
        hist = null
        level = Level_.LIVE
    }

    /** The document's last top line: the live edge at the foot of the content. */
    private fun histMaxTop(h: Hist): Int =
        maxOf(0, (h.lines?.size ?: 0) - (services?.docContentHeight() ?: 384) / flow.lineH())

    /**
     * Scroll IS time both ways: up goes older, down toward now — and the notch that reaches the live edge RETURNS TO LIVE
     * (the terminal's own wheel grammar; `onPastEnd`). History IS the flow (scrollback is normal-screen text even when
     * the live pane runs a TUI). SCR S1a H: a document, so a notch is the kernel's slide — a declared copy and the lines
     * that come in — not a whole canvas painted, searched for its shift and compared. No content key: no strip of it is
     * staged; no acceleration. Until it has lines to show it is a canvas that says why; a notch down leaves that too.
     */
    private fun historyView(): WindowView {
        val h = hist
        if (h?.lines == null || h.stale) return WindowView.CanvasView(
            paint = { g, r ->
                g.fillRect(r, Level.BG)
                drawFit(g, r.x + 16, r.y + 12, if (h?.lines == null) "capturing scrollback…" else "laying the scrollback out…",
                    Level.DIM, fRow, r.w - 32)
            },
            onScroll = { d -> if (d > 0) leaveHistory() },
        )
        return WindowView.DocView(histModel, { h.lines?.size ?: 0 }, flow.lineH(),
            { g, i, r -> h.lines?.getOrNull(i)?.let { flow.paintLine(g, it, r) } },
            onTap = {}, stepLines = { HIST_STEP }, onPastEnd = { leaveHistory() })
    }

    // ------------------------------------------------------------------ keys
    private fun prettyKey(k: String): String = when (k) {
        "C-c" -> "Ctrl-C"; "Escape" -> "Esc"; else -> k
    }

    private fun keysRows(): List<String> =
        cfg.quickKeys.map { prettyKey(it) } + listOf("Snippets…", "Type…", "Windows…", "Session…")

    private fun keysCommit(i: Int) {
        val t = target ?: return
        val qk = cfg.quickKeys
        when {
            i < qk.size -> {
                val key = qk[i]
                level = Level_.LIVE       // watch it run (G2CC review 2026-07-05)
                busy("sending ${prettyKey(key)}") { provider.sendKeys(t, listOf(key)) }
            }
            i == qk.size -> { level = Level_.SNIPPETS; snipModel.cursor = 0 }
            i == qk.size + 1 -> {
                // the §4.8 keyboard (2026-09-01): the composed line still stages
                // TYPE_CONFIRM exactly like a replica-typed one; the quick keys
                // ride along as the LIVE row (a composed line cannot carry an Esc)
                // the live row: the quick keys a composed line cannot carry
                // (single characters are typed, not sent), HARMLESS ones first
                // so the row's rest position is never Enter or Ctrl-C (§1.7,
                // review 2026-09-01 K2), capped at what the keyboard holds
                val harmless = listOf("Escape", "Tab", "Up", "Down", "Left", "Right", "Home", "End", "PageUp", "PageDown")
                val multi = qk.filter { it.length > 1 }
                val orderedAll = multi.filter { it in harmless }.sortedBy { harmless.indexOf(it) } + multi.filter { it !in harmless }
                val live = orderedAll.take(KeyboardSurface.MAX_EXTRA)
                if (orderedAll.size > live.size) {
                    // never silently (R2-K4): a config with more quick keys than the
                    // keyboard holds is told which ones stayed off it — the ones
                    // dropped from the SEATED order (R3-K1)
                    val off = orderedAll.drop(live.size).joinToString(", ") { prettyKey(it) }
                    Log.w("tmux", "quick keys beyond the keyboard's ${KeyboardSurface.MAX_EXTRA}: $off")
                    notice = "$off: not on the keyboard"   // the names FIRST — the title cell cuts the tail (R4-K1)
                }
                val opened = services?.openKeyboard(KeyboardSurface.Spec(
                    title = "type -> ${t.label}", initial = typedDraft,
                    extra = live.map { KeyboardSurface.ExtraKey(prettyKey(it), it, harmless = it in harmless) },
                    onCommit = { line ->
                        typedDraft = ""
                        if (line.isNotBlank() && !onTypedText(line)) {
                            notice = "typed text not accepted here"
                            services?.requestRender(this)
                        }
                    },
                    onCancel = { d -> typedDraft = d },
                    onExtra = { key -> busy("sending ${prettyKey(key)}") { provider.sendKeys(t, listOf(key)) } },
                ), owner = this) == true
                if (!opened) {
                    notice = "type on the phone strip, browser page or desktop preview — it stages here"
                    services?.requestRender(this)
                }
            }
            i == qk.size + 2 -> {
                busy("listing windows") {
                    val w = provider.windows(t)
                    // only while the user still waits on KEYS for THIS session
                    // (R3s#2 + R4#6) — a late listing must not force WINDOWS,
                    // nor show the OLD session's windows under a new one
                    onShell {
                        val cur = target
                        if (level != Level_.KEYS || cur == null ||
                            cur.host != t.host || cur.session != t.session) return@onShell
                        wins = w; winModel.cursor = 0; level = Level_.WINDOWS; services?.requestRender(this)
                    }
                }
            }
            else -> { level = Level_.SESSION_ACTIONS; actModel.cursor = 0 }
        }
    }

    private fun snipRows(): List<String> = cfg.snippets + listOf("‹ back")

    private fun snipCommit(i: Int) {
        val t = target ?: return
        if (i >= cfg.snippets.size) { level = Level_.KEYS; return }
        val s = cfg.snippets[i]
        level = Level_.LIVE
        busy("sending $s") {
            provider.sendLiteral(t, s)
            provider.sendKeys(t, listOf("Enter"))
        }
    }

    // ------------------------------------------------------------------ windows
    private fun paintWinRow(g: Gray8, i: Int, r: Rect, dim: Boolean) {
        val w = wins.getOrNull(i) ?: return
        val viewing = target?.window == w.idx || (target?.window == -1 && w.active)
        if (w.active) g.fillRect(r.x + 10, r.y + r.h / 2 - 3, 6, 6, Level.MID)
        drawFit(g, r.x + 28, r.y + 5, "${w.idx}: ${w.name}", if (dim) Level.DIM else Level.BODY, fRow, r.w - 160)
        val marks = buildList {
            if (viewing) add("viewing")
            if (w.bell) add("bell")
        }.joinToString(" · ")
        if (marks.isNotEmpty()) drawRight(g, r.right - 16, r.y + 8, marks, Level.DIM, fSmall)
    }

    private fun winCommit(i: Int) {
        val t = target ?: return
        val w = wins.getOrNull(i) ?: return
        // VIEW the window — non-invasive (TMUX.md: select-window is an explicit
        // Session… action; viewing targets `=session:idx` without selecting)
        target = t.copy(window = if (w.active) -1 else w.idx)
        frame = null
        level = Level_.LIVE
        resubscribe()
    }

    // ------------------------------------------------------------------ session actions
    private fun actionRows(): List<String> {
        val t = target ?: return listOf("‹ back")
        val mutedNow = mutedKey(t) in muted
        return buildList {
            add(if (mutedNow) "Alerts: muted — tap to unmute" else "Alerts: on — tap to mute")
            add("Fit pane to glass (${FIT_COLS}×${FIT_ROWS}) — resizes the real window")
            if (t.window >= 0) add("Select window ${t.window} in tmux — the PC view switches too")
            add("Rename (type the new name)")
            add("Kill session…")
            add("‹ back")
        }
    }

    private fun actionCommit(i: Int) {
        val t = target ?: return
        val rows = actionRows()
        val row = rows.getOrNull(i) ?: return
        if (row == "‹ back") { level = Level_.KEYS; return }
        when {
            rows[i].startsWith("Alerts:") -> {
                val k = mutedKey(t)
                if (!muted.remove(k)) muted.add(k)
                send(TmuxCore.MUTE + k, JsonPrimitive(k in muted))   // S1-3 B14: the field first, the op after
                services?.requestRender(this)
            }
            rows[i].startsWith("Fit pane") -> {
                level = Level_.LIVE
                busy("fitting the pane") { provider.resizeWindow(t, FIT_COLS, FIT_ROWS) }
            }
            rows[i].startsWith("Select window") -> {
                level = Level_.LIVE
                busy("selecting the window") {
                    provider.selectWindow(t, t.window)
                    // re-target/resubscribe only if the user still watches
                    // THIS session (R3s#2): after back() the capture loop
                    // must not poll a pane nobody watches
                    onShell {
                        val cur = target
                        if (cur != null && cur.host == t.host && cur.session == t.session) {
                            // retarget is state; the SUBSCRIPTION needs focus
                            // (R5#3) — onActivate re-asserts on the next one
                            target = t.copy(window = -1)
                            if (active) resubscribe()
                        }
                    }
                }
            }
            rows[i].startsWith("Rename") -> {
                renameArmed = true
                notice = "type the new name on the phone strip, browser page or desktop preview"
                services?.requestRender(this)
            }
            rows[i].startsWith("Kill") -> { confirmModel.cursor = 1; level = Level_.KILL_CONFIRM }
        }
    }

    private fun killRows(): List<String> {
        val t = target
        return listOf("KILL '${t?.session}'${hostSuffix(t?.host ?: "")} — tap to confirm", "cancel")
    }

    private fun killCommit(i: Int) {
        val t = target ?: return
        if (i != 0) { level = Level_.SESSION_ACTIONS; return }
        level = Level_.SESSIONS
        target = null
        provider.subscribe(listener, null)
        busy("ending the session") { provider.killSession(t) }
    }

    // ------------------------------------------------------------------ typed text
    override fun onTypedText(line: String): Boolean {
        if (target == null || level == Level_.SESSIONS) return false
        typed = line
        typedPurpose = if (renameArmed) TypedPurpose.RENAME else TypedPurpose.SEND
        renameArmed = false
        typedReturn = if (level == Level_.TYPE_CONFIRM) typedReturn else level
        confirmModel.cursor = 0
        level = Level_.TYPE_CONFIRM
        return true   // staged behind the confirm — nothing has run
    }

    private fun typeRows(): List<String> = listOf(
        if (typedPurpose == TypedPurpose.RENAME) "Rename the session — tap to apply"
        else "Run it (sends + Enter) — tap to confirm",
        "discard",
    )

    private fun paintTypedLens(g: Gray8, r: Rect) {
        val head = if (typedPurpose == TypedPurpose.RENAME) "rename → " else "type → "
        drawFit(g, r.x + 16, r.y + 6, head + (target?.label ?: ""), Level.HEAD, fSmall, r.w - 32)
        drawFit(g, r.x + 16, Draw.lineBelow(tx, fSmall, r.y + 6, r.y + 26), sanitizeKeepMono(typed ?: ""), Level.BODY, fRow, r.w - 32)
    }

    private fun typeCommit(i: Int) {
        val t = target ?: return
        val line = typed
        typed = null
        if (i != 0 || line == null) { level = typedReturn; return }
        if (typedPurpose == TypedPurpose.RENAME) {
            level = Level_.SESSION_ACTIONS
            busy("renaming") {
                provider.renameSession(t, line)
                onShell {
                    val clean = TmuxNames.clean(line) ?: return@onShell
                    val cur = target
                    // the rename happened on the HOST either way; only the
                    // local view re-targets, and only if the user is still
                    // on that session (R3s#2); the subscription needs focus
                    // (R5#3)
                    if (cur != null && cur.host == t.host && cur.session == t.session) {
                        target = t.copy(session = clean)
                        if (active) resubscribe()
                    }
                }
            }
        } else {
            leaveHistory()          // SCR S1F: he may have typed it there; what that history had to say goes with it
            busy("typing into ${t.label}") {
                provider.sendLiteral(t, line)
                provider.sendKeys(t, listOf("Enter"))   // always-run on confirm (G2CC, Adam 2026-06-18)
            }
        }
    }

    // ------------------------------------------------------------------ chrome
    override fun title(): String {
        // §4.1: the Title is "what is inside this window right now" — the
        // chrome already draws the window NAME, so never repeat "Tmux" here
        // (the Reader precedent: "library", not "Reader · library")
        val base = when (level) {
            Level_.SESSIONS -> "sessions"
            Level_.LIVE -> target?.label ?: "sessions"
            Level_.HISTORY -> "${target?.label} · history −${hist?.let { histMaxTop(it) - histModel.topLine } ?: 0}"
            Level_.KEYS -> "${target?.label} · keys"
            Level_.SNIPPETS -> "snippets"
            Level_.WINDOWS -> "${target?.session} · windows"
            Level_.SESSION_ACTIONS -> "${target?.label} · session"
            Level_.KILL_CONFIRM -> "kill?"
            Level_.TYPE_CONFIRM -> "confirm"
        }
        (hist?.said ?: notice)?.let { return "$base · ! $it" }
        // §10.5's staleness surface reaches EVERY level (review §30): the live
        // pane paints `provState` itself, but on the sessions list — and in
        // Main's row — a host that had stopped answering said nothing at all
        // as long as one other host was alive, which is the silent failure the
        // surface exists to prevent. Found on the live walk: `ghost` had been
        // failing its status poll for half an hour and the window read clean.
        if (level != Level_.LIVE && provState.isNotEmpty()) return "$base · ! $provState"
        return base
    }

    override fun summary(): Summary {
        val waiting = sessions.filter { it.waiting }
        val viewing = target?.let { "viewing ${it.label}" } ?: ""
        return Summary(
            line = when {
                sessions.isEmpty() -> if (provState.isEmpty()) "no sessions" else provState
                waiting.isEmpty() -> "${sessions.size} session${if (sessions.size == 1) "" else "s"}"
                else -> "${waiting.joinToString(", ") { it.name }} waiting"
            },
            // the same surface on Main's row: the sessions we DO have never
            // stand in for the host we have lost
            detail = when {
                provState.isEmpty() -> viewing
                viewing.isEmpty() -> "! $provState"
                else -> "$viewing · ! $provState"
            },
            more = waiting.isNotEmpty(),
        )
    }

    override fun levelDepth(): Int = when (level) {
        Level_.SESSIONS -> 1
        Level_.LIVE -> 2
        Level_.HISTORY, Level_.KEYS -> 3
        Level_.SNIPPETS, Level_.WINDOWS, Level_.SESSION_ACTIONS -> 4
        Level_.KILL_CONFIRM, Level_.TYPE_CONFIRM -> 5
    }

    override fun back(): Boolean = when (level) {
        Level_.SESSIONS -> false
        Level_.LIVE -> {
            target = null
            frame = null
            provider.subscribe(listener, null)
            level = Level_.SESSIONS
            true
        }
        Level_.HISTORY -> { leaveHistory(); true }
        Level_.KEYS -> { level = Level_.LIVE; true }
        Level_.SNIPPETS, Level_.WINDOWS -> { level = Level_.KEYS; true }
        Level_.SESSION_ACTIONS -> { renameArmed = false; level = Level_.KEYS; true }
        Level_.KILL_CONFIRM -> { level = Level_.SESSION_ACTIONS; true }
        Level_.TYPE_CONFIRM -> { typed = null; level = typedReturn; true }
    }

    // ------------------------------------------------------------------ settings
    private val settingsRows: List<HostSetting> by lazy {
        listOf(
            HostSetting("Update", PACES.keys.toList(),
                { PACES.entries.firstOrNull { it.value == paceMs }?.key ?: "1 s" },
                { v -> paceMs = PACES[v] ?: 1_000L; provider.setCapturePacing(paceMs) }),
            // S1-3 B14: the three rows below are the record's (the field first, the op after); Update stays this view's
            HostSetting("Context rows", listOf("on", "off"),
                { if (wantContext) "on" else "off" },
                { wantContext = it == "on"; renderer.invalidate(); send(TmuxCore.CONTEXT, JsonPrimitive(wantContext)) }),
            HostSetting("Alerts", listOf("on", "off"),
                { if (alertsOn) "on" else "off" },
                { alertsOn = it == "on"; if (!alertsOn) dirty = false; send(TmuxCore.ALERTS, JsonPrimitive(alertsOn)) }),
            HostSetting("Size", listOf("global") + wm.damage.core.shell.ShellSettings.HEIGHTS.map { "$it" },
                { heightPref?.toString() ?: "global" },
                { heightPref = it.toIntOrNull(); send(TmuxCore.SIZE, JsonPrimitive(heightPref ?: 0)) }),
        )
    }

    override fun appSettings(): List<HostSetting> = settingsRows

    // ------------------------------------------------------------------ persistence
    /** S1-3 B14: this view's own state only — the open session and the capture pace; Alerts, the mutes, Context rows
     *  and Size are the record's (the PC's migration took them from the 0.68 shape once). */
    override fun saveState(): JsonObject = buildJsonObject {
        put("level", if (target != null) "live" else "sessions")
        target?.let {
            put("host", it.host)
            put("session", it.session)
            put("window", it.window)
        }
        put("paceMs", paceMs)
    }

    override fun restoreState(state: JsonObject) {
        paceMs = ((state["paceMs"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 1_000L)
            .coerceIn(250, 30_000)
        provider.setCapturePacing(paceMs)     // the host polls at the chosen cadence
        fromSource(source.state())            // S1-3 B14: the record's rows, never the blob's old copy
        val session = (state["session"] as? JsonPrimitive)?.content
        if ((state["level"] as? JsonPrimitive)?.content == "live" && session != null) {
            target = TmuxTarget(
                (state["host"] as? JsonPrimitive)?.content ?: "local",
                session,
                (state["window"] as? JsonPrimitive)?.content?.toIntOrNull() ?: -1,
            )
            hist = null
            level = Level_.LIVE   // deeper levels restore to the live grid; history re-captures
            renameArmed = false   // a record swap must not leave the NEXT typed line staging a rename (R7 residue)
        } else if (target != null) {
            // the record says the peer LEFT (or ended) the session: keeping
            // the stale target had the new override resubscribe a closed pane —
            // a 1 Hz failing exec forever (R4#2). Gate on HOLDING a target,
            // not on a level list (R6#3): at Snippets/Session…/a confirm the
            // three-level gate skipped this, kept the orphan poll, and the
            // next save re-stamped level=live over the peer's newer record.
            // And UNSUBSCRIBE like back() does (R5#2).
            target = null
            frame = null
            hist = null
            level = Level_.SESSIONS
            renameArmed = false
            provider.subscribe(listener, null)
        }
    }

    // ------------------------------------------------------------------ helpers
    /** Run a provider call off-loop; failures land in the title notice ON
     *  GLASS (G2CC D3 — send failures used to be log-only). */
    private fun busy(what: String, op: () -> Unit) {
        bg.launch {
            try {
                op()
                onShell { services?.requestRender(this@TmuxGlasses) }
            } catch (e: Exception) {
                Log.e("tmux", "$what failed: ${e.message}")
                onShell {
                    notice = "$what failed: ${e.message?.take(90)}"
                    services?.requestRender(this@TmuxGlasses)
                }
            }
        }
    }

    private fun age(activityUnix: Long): String {
        if (activityUnix <= 0) return ""
        val s = maxOf(0, System.currentTimeMillis() / 1000 - activityUnix)
        return when {
            s < 60 -> "${s}s"
            s < 3600 -> "${s / 60}m"
            s < 86_400 -> "${s / 3600}h"
            else -> "${s / 86_400}d"
        }
    }

    /** List rows draw through the shared faces; arbitrary pane text is capped
     *  to Latin-1 there (a '·' per swapped glyph) — the GRID is where content
     *  renders true, with the per-glyph coverage fallback. */
    private fun sanitize(s: String): String = buildString(s.length) {
        for (ch in s) append(if (ch.code in 0x20..0x7E) ch else '·')
    }

    /** History lines keep what JetBrains Mono can draw (box drawing included);
     *  only genuinely uncovered glyphs become '·'. */
    private fun sanitizeKeepMono(s: String): String = buildString(s.length) {
        for (ch in s) {
            append(when {
                ch.code in 0x20..0x7E -> ch
                tx.covers(ch.toString(), fRead) -> ch
                else -> '·'
            })
        }
    }

    /** Through the shared kit (§16.11, 2026-09-01): a cut is ADVERTISED with
     *  the drawn mark, never silent — the §18.1 debt, closed structurally. */
    private fun drawFit(g: Gray8, x: Int, y: Int, s: String, lv: Int, f: FontSpec, maxW: Int) {
        wm.damage.core.shell.Draw.fit(g, tx, x, y, s, lv, f, maxW)
    }

    private fun drawRight(g: Gray8, xRight: Int, y: Int, s: String, lv: Int, f: FontSpec) {
        wm.damage.core.shell.Draw.right(g, tx, xRight, y, s, lv, f)
    }

    private fun paintPlainRow(g: Gray8, label: String, @Suppress("UNUSED_PARAMETER") i: Int, r: Rect, dim: Boolean) {
        drawFit(g, r.x + 16, r.y + 5, label, if (dim) Level.DIM else Level.BODY, fRow, r.w - 32)
    }

    private fun paintPlainLens(g: Gray8, r: Rect, label: String) {
        drawFit(g, r.x + 16, r.y + 14, label, Level.HEAD, fBig, r.w - 32)
    }

    companion object {
        const val HISTORY_LINES = 1000
        /** Display lines per notch in history — the Reader's 5-per-notch feel. */
        const val HIST_STEP = 5

        /** Settings → Tmux → Update: capture pacing choices (default 1 s —
         *  the flow rework's cadence; pushes still happen only on change). */
        val PACES = linkedMapOf("0.5 s" to 500L, "1 s" to 1_000L, "2 s" to 2_000L, "5 s" to 5_000L)
        /** "Fit pane to glass": 64 columns reads at ~9.5 px cells in the 608
         *  content width; 22 rows fit every height mode. Explicit action only
         *  — it resizes the REAL tmux window (TMUX.md verdict 2). */
        const val FIT_COLS = 64
        const val FIT_ROWS = 22
    }
}
