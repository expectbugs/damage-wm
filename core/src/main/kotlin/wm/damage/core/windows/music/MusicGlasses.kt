package wm.damage.core.windows.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import wm.damage.core.app.Confirm
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.gfx.IconNames
import wm.damage.core.gfx.IconPaint
import wm.damage.core.gfx.Icons
import wm.damage.core.gfx.Level
import wm.damage.core.shell.ActivationSource
import wm.damage.core.shell.BeatsNow
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.DocModel
import wm.damage.core.shell.Draw
import wm.damage.core.shell.HostSetting
import wm.damage.core.shell.KeyboardSurface
import wm.damage.core.shell.LaneSpec
import wm.damage.core.shell.ListModel
import wm.damage.core.shell.MenuSurface
import wm.damage.core.shell.SEEK_SLACK_MS
import wm.damage.core.shell.ShellServices
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowView
import wm.damage.core.shell.ask
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.text.Wrap
import wm.damage.core.util.Log

/**
 * MUSIC — `MUSIC.md` (design settled with Adam 2026-09-02, 29 verdicts):
 * the G2CC music system taken over whole, played on the PHONE, on glass.
 *
 *   NOW PLAYING (Canvas, root — 2026-09-03, verdict 4 REVERSED: the queue was
 *   the root and is now a menu row) ──tap──▶ the Music MENU (§8.2)
 *      │ scroll = the volume, live; there is no cursor on this surface
 *      ├─ QUEUE (List) ──tap row──▶ row MENU · its own wrap-end row = the menu
 *      ├─ BROWSE → ARTISTS → ARTIST (albums + all) → tracks · ALBUMS → ALBUM ·
 *      │   MOODS & GENRES → term · PLAYLISTS → PLAYLIST · COLLECTIONS (folders) ·
 *      │   RECENT · SEARCH (keyboard) → RESULTS · YOUTUBE (keyboard) → results → grab
 *      ├─ LYRICS (canvas: the scheduler advances the line; scroll nudges the
 *      │   per-output offset) · SEEK (list) · VOLUME (canvas, live) · TRACK INFO (doc)
 *      └─ MUSIC MODE (exclusive, §8.3) ── double-tap ──▶ QUEUE
 *
 * Playback truth lives in the [player] (the phone's, or the desktop's
 * mirror of its synced record); library truth in the [library] (local on
 * the PC, the channel + caches on the phone). Every provider/player call is
 * off-loop; every completion applies through `runOnShell` behind a sequence
 * guard; the queue cursor follows its row's IDENTITY (`qid`).
 */
/**
 * Build S1-4: Music built the way it was before its conversion — its presenter over a record of its own in memory
 * (Feed's and Tmux's precedent): the tests, `--selfcheck` and the snapshot judge's first arrangement.
 */
fun MusicWindow(text: TextRasterizer, library: MusicLibrary, player: MusicPlayer, bg: CoroutineScope,
                clock: () -> Long = { System.currentTimeMillis() }, io: CoroutineDispatcher = Dispatchers.IO,
                /** Where the record's ops run: the process's one in-memory record thread on the hosts, a test rig's own. */
                recordExecutor: wm.damage.core.app.CoreExecutor = wm.damage.core.app.MemoryRecord.SHARED): MusicGlasses {
    val core = MusicCore()
    return MusicGlasses(text, library, player, bg, core,
        wm.damage.core.app.LocalWindowSource(core, wm.damage.core.app.MemoryRecord(MusicCore.ACTIONS, executor = recordExecutor)), clock, io)
}

/**
 * Music's glasses presenter (build S1-4: the window above, its rows on the record). The shared rows (Notify, Default
 * mode, Lyrics sources), the lyric offset per output and the glasses rows are read from [source] and written to it as
 * `set` ops (the field first, for the first flush; the op after). Playback comes from [player], on whichever host
 * plays: off that host, the player shows the record's queue and place.
 */
class MusicGlasses(
    private val text: TextRasterizer,
    private val library: MusicLibrary,
    private val player: MusicPlayer,
    private val bg: CoroutineScope,
    val core: MusicCore,
    private val source: wm.damage.core.app.WindowSource,
    private val clock: () -> Long = { System.currentTimeMillis() },
    /** Where the library's and the fetches' blocking work runs (on [bg]): the IO pool on the hosts, a test's scheduler in a rig. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : DamageWindow("music", "Music", IconKind.MUSIC) {

    /** The record's rows as they stand: read at the start and at each change (on this shell's loop). */
    private fun readRows(r: wm.damage.core.app.RecordView) {
        notifyTrack = MusicCore.notify(r, MusicCore.NOTIFY_TRACK)
        notifyQueueEnd = MusicCore.notify(r, MusicCore.NOTIFY_QUEUE)
        notifyRoute = MusicCore.notify(r, MusicCore.NOTIFY_ROUTE)
        notifyPc = MusicCore.notify(r, MusicCore.NOTIFY_PC)
        notifyYt = MusicCore.notify(r, MusicCore.NOTIFY_YT)
        notifyPlaylist = MusicCore.notify(r, MusicCore.NOTIFY_PLAYLIST)
        defaultMode = MusicCore.defaultMode(r)
        val sources = MusicCore.lyricSources(r).takeIf { it in LYRICS_SOURCES } ?: "lrclib+local"
        val sourcesMoved = sources != lyricsSources
        lyricsSources = sources
        if (sourcesMoved && registered) pushLyricsSources()
        lyricsEffect = MusicCore.lyricsEffect(r)
        vizName = MusicCore.viz(r).takeIf { it in VIZ_NAMES } ?: "Off"
        vizRate = MusicCore.vizRate(r)
        mmCard = MusicCore.mm(r, "card"); mmLyrics = MusicCore.mm(r, "lyrics"); mmViz = MusicCore.mm(r, "viz")
        mmPeek = MusicCore.mm(r, "peek"); mmClock = MusicCore.mm(r, "clock"); mmLink = MusicCore.mm(r, "link")
        heightPref = MusicCore.size(r)?.takeIf { it in ShellSettings.HEIGHTS } ?: if (MusicCore.size(r) == null) null else 480
        rowsRead = r
        offsetsAsked.entries.removeIf { (item, v) -> MusicCore.offset(r, item) == v }   // the record shows them now
    }

    /** The record as last read: the lyric offsets are read from it per paint. */
    private var rowsRead: wm.damage.core.app.RecordView = source.state()

    /** A row written: the field is set by the caller first; the record follows. */
    private fun setRow(item: String, v: kotlinx.serialization.json.JsonElement) =
        source.act(wm.damage.core.app.Draft(MusicCore.A_SET, listOf(item), v))

    private val sourceListener = object : wm.damage.core.app.SourceListener {
        override fun changed(state: wm.damage.core.app.WindowState, keys: Set<String>) {
            // the queue, the place and the output reach this presenter through its player: no row reads them here
            if (keys.all { it in PLAYER_KEYS }) return
            onShell("rows") { readRows(state); invalidateRows(); if (active || exclusive) render() }
        }
    }

    private val tx = styledText(text)

    private enum class Kind { NOWPLAYING, QUEUE, BROWSE, ARTISTS, ARTIST, ALBUMS, ALBUM, VOCAB, TERM, PLAYLISTS, PLAYLIST, FOLDER, RECENT, RESULTS, YT, INFO, LYRICS, SEEK, VOLUME }

    /** One level on the back stack. Rows derive from the catalog (cheap,
     *  cached per catalog version + player state) or from an async load. */
    private inner class Frame(val kind: Kind, val key: String = "") {
        val model = ListModel()
        val doc = DocModel()
        var rowsCache: List<Row>? = null
        var rowsKey: Any? = null
        var tracks: List<TrackRef>? = null
        var yt: List<YtResult>? = null
        var loading = false
        var error = ""
        var seq = 0
        var edit = false                        // PLAYLIST: edit mode (reorder/remove)
        var pendingCursor: Int? = null
        var pendingQid: Long? = null
        var pendingTop: Int? = null
        var lines: List<DocLine>? = null        // INFO
    }

    private sealed class Row {
        class Entry(val e: QueueEntry, val idx: Int) : Row()
        class Track(val t: TrackRef, val pos: Int = 0, val qid: Long = 0) : Row()
        class Text(val label: String, val detail: String = "", val icons: List<String> = emptyList(), val lensLine: String = "", val act: () -> Unit) : Row()
        class ArtistRow(val a: Artist) : Row()
        class AlbumRow(val a: Album) : Row()
        class TermRow(val v: VocabTerm) : Row()
        class PlaylistRow(val p: Playlist) : Row()
        class FolderRow(val name: String, val path: String, val count: Int) : Row()
        class YtRow(val r: YtResult) : Row()
        object Menu : Row()
        object Empty : Row()
        object Loading : Row()
    }

    private class DocLine(val s: String, val f: FontSpec, val lv: Int, val indent: Int = 0)

    private val stack = ArrayList<Frame>().apply { add(Frame(Kind.NOWPLAYING)) }
    private val top: Frame get() = stack.last()
    private val root: Frame get() = stack.first()

    /** The QUEUE frame when one is open. Since 2026-09-03 the root is NOW
     *  PLAYING and the queue is a pushed level (Adam: "put the queue as a
     *  menu option rather than the main screen"), so every piece of cursor
     *  bookkeeping addresses the queue frame by kind, never by position. */
    private val queueFrame: Frame? get() = stack.lastOrNull { it.kind == Kind.QUEUE }

    private var services: ShellServices? = null
    private var registered = false
    private var active = false
    private var exclusive = false
    private var st: PlayerState = PlayerState()
    private var stateLine = ""
    private var catalogVersion = ""
    private var notice: String? = null
    private var noticeUntil = 0L
    private var opBusy = false
    private var needsReload = false

    // drafts (kept on cancel — verdict: the keyboard keeps its draft)
    private var askDraft = ""
    private var searchDraft = ""
    private var ytDraft = ""
    private var nameDraft = ""
    private var lyricsDraft = ""

    // settings (window-owned; the player owns volume/boost/hold/output/profile/sleep/prefetch/fallback)
    private var notifyTrack = true
    private var notifyQueueEnd = true
    private var notifyRoute = true
    private var notifyPc = false
    private var notifyYt = true
    private var notifyPlaylist = false
    private var defaultMode = Mode.SHUFFLE
    /** S1-4: the lyric offsets the presenter set and the record has not yet shown (the first flush). */
    private val offsetsAsked = HashMap<String, Int>()
    private var lyricsSources = "lrclib+local"
    /** Stage W: `Lyrics effect`, None or Wipe ([wipeLook]). */
    private var lyricsEffect = "Wipe"
    private var vizName = "Off"
    private var vizRate = 8
    private var mmCard = true
    private var mmLyrics = true
    private var mmViz = false
    private var mmPeek = false
    private var mmClock = true
    private var mmLink = true
    /** 480 by design (`MUSIC.md` §8); "global" is a real choice, stored as 0. */
    private var heightPref: Int? = 480
    private var normalization = true
    private var channels = 1
    private var quality = AudioProfile.Quality.HIGH

    // art + lyrics caches (window-side, per track id)
    /** Keyed `id * 1000 + px` — the card's 56 px and Music Mode's 120 px. */
    private val artCache = HashMap<Int, Gray8?>()
    private val artPending = HashSet<Int>()
    private var lyricsFor = -1
    private var lyricsParsed: LyricsSync.Parsed? = null
    private var lyricsPlain: List<String>? = null           // raw lines; paged by what FITS at paint time
    private var lyricsPlainPage = 0
    private var lyricsPlainPages = 1
    private var plainWrapKey: Any? = null
    private var plainWrapped: List<String> = emptyList()
    private var lyricsState = ""                       // "" · "loading" · "none" · error
    private var lyricsSeq = 0
    private var lyricsGen = 0
    private var lyricsLineShown = -2

    private val ytJobs = LinkedHashMap<String, YtJob>()
    private var pendingGrabOffer: YtJob? = null

    private val fRow = FontSpec(Face.SYSTEM, 18)
    private val fSmall = FontSpec(Face.SYSTEM, 13, bold = true)
    private val fBody = FontSpec(Face.SYSTEM, 15)
    private val fHead = FontSpec(Face.SYSTEM, 18, bold = true)
    private val fLyric = FontSpec(Face.SYSTEM, 22)
    private val fLyricDim = FontSpec(Face.SYSTEM, 18)
    private val fBig = FontSpec(Face.SYSTEM, 36, bold = true)

    override val needs: Set<Need> = emptySet()
    override val preferredHeight: Int? get() = heightPref

    // ================================================================ small helpers
    private fun onShell(action: () -> Unit) { services?.runOnShell(action) ?: action() }
    /** §72: a push whose newest instance supersedes the older ones — held, the latest per key, while no session is live. */
    private fun onShell(key: String, action: () -> Unit) { services?.runOnShell("music.$key", action) ?: action() }
    private fun dn(s: String, f: FontSpec = fRow): String = Draw.dynamic(tx, s, f)
    private fun setNotice(s: String) {
        notice = s
        noticeUntil = clock() + 4_000
        services?.requestRender(this)
    }
    private fun render() { services?.requestRender(this) }
    private val cat: Catalog get() = library.catalog()
    private fun profile(): AudioProfile = AudioProfile(quality, channels, normalization)
    /** S1-4: the record item of the current output's lyric offset (`offset.pc`, `offset.phone/<route>`). */
    private fun outputKey(): String = MusicCore.offsetItem(st.outputs.firstOrNull { it.id == st.output.ifEmpty { Output.AUTO } }
        ?: if (st.output == Output.PC) Output.PC_OUTPUT else null)
    private fun lyricsOffset(): Int = offsetsAsked[outputKey()] ?: MusicCore.offset(rowsRead, outputKey())
    private fun setOffset(item: String, v: Int) { offsetsAsked[item] = v; setRow(item, JsonPrimitive(v)) }

    // ================================================================ provider + player glue
    private val libListener = object : MusicLibrary.Listener {
        override fun catalogChanged(c: Catalog) { onShell("catalog") { catalogVersion = c.version; invalidateRows(); render() } }
        override fun ytJob(j: YtJob) { onShell("yt.${j.job}") { handleYtJob(j) } }
        override fun state(line: String) { onShell("libstate") { if (stateLine != line) { stateLine = line; render() } } }
        override fun vizReady(trackId: Int) { onShell("viz.$trackId") { vizCache.remove(trackId); if (exclusive) { mmVizDue = true; render() } } }
    }

    private val playerListener = object : MusicPlayer.Listener {
        override fun state(s: PlayerState) { onShell("player") { applyState(s) } }
        override fun tick(posMs: Long) { onShell("tick") { onTick(posMs) } }
        override fun event(e: PlayerEvent) { onShell { handleEvent(e) } }
    }

    private var lastCardRepaint = 0L

    private fun applyState(s: PlayerState) {
        val before = st
        st = s
        // the queue cursor follows its row's IDENTITY across a reorder
        val r = queueFrame
        if (r == null) {
            // no queue level open: only the Now Playing surface cares, and it
            // has no cursor — repaint and be done
            invalidateRows()
            if (before.entry?.qid != s.entry?.qid) { lyricsGen++; if (lyricsFront()) loadLyrics() }
            if (s.problem.isNotEmpty() && s.problem != before.problem) setNotice(s.problem)
            if (active || exclusive) render()
            // stage L: the time text's second follows the play state; MUS-V1a (D99 item 1): so does the next lyric line's arm,
            // which a pause longer than the line spent
            if (before.play != s.play) { scheduleTimeTick(); if (lyricsFront()) scheduleLyricFlush() }
            return
        }
        val rowsBefore = r.rowsCache
        val onQid = (rowsBefore?.getOrNull(r.model.cursor) as? Row.Entry)?.e?.qid
        val onMenu = rowsBefore != null && r.model.cursor == rowsBefore.size - 1 && rowsBefore.size > 1
        invalidateRows()
        val after = rows(r)
        val want = r.pendingQid
        r.pendingQid = null
        val trackChanged = before.entry?.qid != s.entry?.qid
        val userMoved = userMovedCursor
        val rest = when {
            want != null && after.any { (it as? Row.Entry)?.e?.qid == want } -> after.indexOfFirst { (it as? Row.Entry)?.e?.qid == want }
            r.pendingCursor != null -> r.pendingCursor!!.coerceIn(0, maxOf(0, after.size - 1)).also { r.pendingCursor = null }
            onMenu -> after.size - 1
            trackChanged && !userMoved -> currentRowIndex(after)      // the cursor RESTS on the current entry (§8.1)
            onQid != null -> after.indexOfFirst { (it as? Row.Entry)?.e?.qid == onQid }.takeIf { it >= 0 } ?: r.model.cursor.coerceIn(0, maxOf(0, after.size - 1))
            else -> r.model.cursor.coerceIn(0, maxOf(0, after.size - 1))
        }
        if (userMoved && !(trackChanged && !userMoved)) r.model.cursor = rest else setQueueCursor(rest)
        if (trackChanged) { lyricsGen++; if (lyricsFront()) loadLyrics() }
        if (s.problem.isNotEmpty() && s.problem != before.problem) setNotice(s.problem)
        if (active || exclusive) render()
        if (before.play != s.play) { scheduleTimeTick(); if (lyricsFront()) scheduleLyricFlush() }   // stage L; MUS-V1a (D99 item 1)
    }

    /** The queue cursor the WINDOW last set: a cursor elsewhere means the
     *  user scrolled away, and a track change must not yank it back under
     *  them (it rests on the current entry on ENTRY, §8.1). */
    private var cursorSetByMe = -1
    private val userMovedCursor: Boolean get() {
        val q = queueFrame ?: return false
        return q.model.cursor != cursorSetByMe
    }
    private fun setQueueCursor(i: Int) { queueFrame?.let { it.model.cursor = i }; cursorSetByMe = i }

    private fun currentRowIndex(rows: List<Row>): Int = rows.indexOfFirst { (it as? Row.Entry)?.idx == st.index }.coerceAtLeast(0)

    private fun onTick(posMs: Long) {
        // the card repaints on a coarse pace (5 s while focused — a lens
        // repaint is a few hundred bytes; 1 Hz would be a 10 % link duty)
        val now = clock()
        val held = lanesOn()
        if ((top.kind == Kind.QUEUE || top.kind == Kind.NOWPLAYING) && active && now - lastCardRepaint >= CARD_PACE_MS &&
            !(held && top.kind == Kind.NOWPLAYING)) { lastCardRepaint = now; render() }
        if (top.kind == Kind.SEEK && active) render()
        if (lyricsFront()) scheduleLyricFlush()
        if (exclusive && !held) exclusiveTick(posMs)              // stage L: the 5 % bucket goes where the glasses grow the bar
    }

    private fun handleEvent(e: PlayerEvent) {
        when (e) {
            is PlayerEvent.TrackChange -> {
                lastCardRepaint = clock()
                // the card shows the change while the window is on screen; the notice is for everywhere else
                if (notifyTrack && !active && !exclusive) {
                    dirty = true
                    services?.notifyInternal("music", "playing · ${dn(Fmt.titleArtist(e.track), fBody)}", appId = id, thread = "track", target = "t:${e.track.id}")
                }
            }
            PlayerEvent.QueueEnd -> if (notifyQueueEnd) { dirty = true; services?.notifyInternal("music", "queue ended", appId = id, thread = "queue") }
            is PlayerEvent.RouteLost -> if (notifyRoute) { dirty = true; services?.notifyInternal("music", "paused — ${dn(e.detail, fBody)}", appId = id, thread = "route") }
            is PlayerEvent.Error -> { setNotice(dn(e.detail, fSmall)); if (!active && !exclusive) services?.notifyInternal("music", dn(e.detail, fBody), appId = id, thread = "error") }
            is PlayerEvent.LimiterUndone -> setNotice("phone lowered the volume — restored to ${e.restoredTo}%")
            is PlayerEvent.LimiterKeeps -> services?.notifyInternal("music", dn(e.detail, fBody), appId = id, thread = "limiter")
            PlayerEvent.BoostOff -> setNotice("boost off")
            is PlayerEvent.BoostLoud -> setNotice("max volume and boost ${e.boost}% — loud")
            // the 2026-09-02 silent session: playing into a stream nobody can
            // hear looks exactly like playing, so it is SAID on glass
            // both follow the Error idiom: the title notice while the window is
            // on screen, a notification when it is NOT — playback can start from
            // an earbud tap with Music nowhere in sight, which is exactly when a
            // silent stream is hardest to explain (review 2026-09-03)
            is PlayerEvent.QuietStream -> {
                setNotice("phone volume ${e.pct}% — nothing will be audible; scroll here to raise it")
                if (!active && !exclusive) services?.notifyInternal("music",
                    "playing at ${e.pct}% phone volume — turn it up", appId = id, thread = "quiet")
            }
            is PlayerEvent.OutputGone -> {
                setNotice("output \"${dn(e.name, fSmall)}\" is not here — back to Auto")
                if (!active && !exclusive) services?.notifyInternal("music",
                    "output \"${dn(e.name, fBody)}\" is not here — back to Auto", appId = id, thread = "output")
            }
            is PlayerEvent.SleepEnded -> services?.notifyInternal("music", dn(e.detail, fBody), appId = id, thread = "sleep")
            is PlayerEvent.BackendChanged -> if (e.automatic) services?.notifyInternal("music", "PC unreachable — switched to Spotify", appId = id, thread = "backend")
                else setNotice(if (e.backend == Backend.SPOTIFY) "Spotify on the phone" else "back to the PC library")
            is PlayerEvent.PcUnreachable -> if (notifyPc) services?.notifyInternal("music", "PC unreachable", appId = id, thread = "pc")
            is PlayerEvent.MovedAway -> services?.notifyInternal("music", dn(e.detail, fBody), appId = id, thread = "output")
        }
        if (active) render()
    }

    private fun handleYtJob(j: YtJob) {
        ytJobs[j.job] = j
        while (ytJobs.size > 20) ytJobs.remove(ytJobs.keys.first())
        when {
            j.done -> {
                if (notifyYt) { dirty = true; services?.notifyInternal("music", "added · ${dn(j.title, fBody)}", appId = id, thread = "yt:${j.job}", target = "t:${j.trackId}") }
                pendingGrabOffer = j
                offerGrabbed()
            }
            j.failed -> { if (notifyYt) { dirty = true; services?.notifyInternal("music", "YouTube grab failed · ${dn(j.error, fBody)}", appId = id, thread = "yt:${j.job}") } }
            else -> setNotice("${j.phase}${if (j.percent in 1..99) " ${j.percent}%" else ""} · ${dn(j.title.ifEmpty { "YouTube" }, fSmall)}")
        }
    }

    /** The new track is offered Play now / Play next (§8.1) — as a menu when
     *  this window is on screen, else it waits for the next activation. */
    private fun offerGrabbed() {
        val j = pendingGrabOffer ?: return
        if (!active || exclusive) return
        val t = cat.track(j.trackId)?.ref() ?: TrackRef(j.trackId, j.title)
        val shown = services?.openMenu(MenuSurface.Spec("added '${j.title}'", listOf(
            MenuSurface.Item("Later"), MenuSurface.Item("Play now"), MenuSurface.Item("Play next"), MenuSurface.Item("Append")),
            onCommit = { i -> when (i) { 1 -> player.playQueue(listOf(t), 0, Mode.QUEUE, j.title); 2 -> player.playNext(listOf(t)); 3 -> player.append(listOf(t)) } }),
            owner = this) == true
        if (shown) pendingGrabOffer = null
    }

    fun detach() {
        active = false
        registered = false
        library.removeListener(libListener)
        player.removeListener(playerListener)
        source.removeListener(sourceListener)
        services?.beatsFrom(null)
        player.setFocused(false)
    }

    override fun onRegistered(ctx: ShellServices) {
        services = ctx
        if (!registered) {
            registered = true
            library.addListener(libListener)
            player.addListener(playerListener)
            source.addListener(sourceListener)
            ctx.beatsFrom(::beatsNow)
            readRows(source.state())
        }
        st = player.state
        catalogVersion = cat.version
    }

    /** The sources choice reaches the host off-loop (a Remote sends an op). */
    private fun pushLyricsSources() {
        val v = lyricsSources
        bg.launch(io) { try { library.setLyricsSources(v) } catch (e: Exception) { Log.w("music", "lyric sources: ${e.message}") } }
    }

    override fun onActivate(ctx: ShellServices, from: ActivationSource) {
        services = ctx
        active = true
        // Adam's rule, 2026-09-04 (HOLDEM.md §3). ⚠ NOW PLAYING *is* the
        // Music root (HANDOFF.md §24.4 reversed verdict 4) — Main entry goes
        // there, never to a browse list.
        if (from == ActivationSource.MAIN) goRoot()
        pushLyricsSources()
        player.setFocused(true)
        library.setFocused(true, CARD_PACE_MS)
        st = player.state
        invalidateRows()
        queueFrame?.let { q -> if (top.kind == Kind.QUEUE) setQueueCursor(q.pendingCursor ?: currentRowIndex(rows(q))) }
        bg.launch(io) { try { library.refreshCatalog() } catch (e: Exception) { Log.w("music", "catalog refresh: ${e.message}") } }
        if (needsReload) { needsReload = false; reloadTop() }
        if (top.kind == Kind.LYRICS) loadLyrics()
        offerGrabbed()
        scheduleTimeTick()
    }

    override fun onDeactivate() {
        active = false
        if (!exclusive) timeGen++
        player.setFocused(false)
        library.setFocused(false, 0)
    }

    /** MAIN entry: pop the whole stack back to the NOW PLAYING root, running
     *  each level's own teardown (its sequence bump, its op word, the lyric
     *  generation) rather than dropping frames on the floor. */
    private fun goRoot() {
        var guard = 0
        while (stack.size > 1 && guard++ < 64) back()
        if (stack.size > 1) Log.w("music", "goRoot: the level stack would not unwind (${stack.size} frames)")
    }

    private fun reloadTop() {
        val f = top
        when (f.kind) {
            Kind.PLAYLIST, Kind.RESULTS, Kind.YT, Kind.RECENT -> ensureLoaded(f)
            Kind.LYRICS -> loadLyrics()
            else -> {}
        }
    }

    /** A level whose rows come from the host holds nothing until [load] runs.
     *  push() loads on the way in, but a RESTORED stack loads only its TOP —
     *  so backing into a restored PLAYLIST / RESULTS / YT / RECENT level found
     *  it empty forever, showing one bare menu row (review 2026-09-03). Called
     *  on the way back down too; a frame that already holds rows, is loading,
     *  or FAILED (its "tap to retry" row) is untouched. */
    private fun ensureLoaded(f: Frame) {
        if (f.loading || f.error.isNotEmpty()) return
        when (f.kind) {
            Kind.PLAYLIST, Kind.RESULTS, Kind.RECENT -> if (f.tracks == null) load(f)
            Kind.YT -> if (f.yt == null) load(f)
            else -> {}
        }
    }

    // ================================================================ contract
    override fun view(): WindowView {
        val f = top
        return when (f.kind) {
            Kind.INFO -> WindowView.DocView(f.doc, { infoLines(f).size }, lineH(fBody), { g, i, r -> infoLines(f).getOrNull(i)?.let { paintDocLine(g, it, r) } },
                { openTrackMenu(cat.track(f.key.toIntOrNull() ?: -1)?.ref() ?: TrackRef(f.key.toIntOrNull() ?: 0, f.key)) }, stepLines = { 5 })
            Kind.LYRICS -> { demandLyrics(); WindowView.CanvasView(::paintLyrics, onScroll = ::nudgeLyrics, onTap = ::openLyricsMenu) }
            Kind.VOLUME -> WindowView.CanvasView(::paintVolume, onScroll = { d -> player.setVolume(st.volume + d * 5, "ring"); render() }, onTap = { back(); render() })
            // the ROOT (2026-09-03): everything worth glancing at, and the
            // ring's two continuous gestures do the two continuous things —
            // scroll is the volume (the 8 % session's lesson: the level must
            // be both visible AND reachable without a menu), tap is the menu
            Kind.NOWPLAYING -> { demandArt(); demandLyrics(); WindowView.CanvasView(::paintNowPlaying,
                onScroll = { d -> player.setVolume(st.volume + d * 5, "ring"); render() },
                onTap = { openMenu() }) }
            else -> {
                demandArt()
                WindowView.ListView(f.model, { rows(f).size }, { g, i, r, dim -> paintRow(f, g, i, r) }, { g, r, i -> paintLens(f, g, r, i) }, { i -> commit(f, i) })
            }
        }
    }

    override fun title(): String {
        val n = notice
        if (n != null && clock() < noticeUntil) return n
        val f = top
        return when (f.kind) {
            Kind.NOWPLAYING -> if (st.entry == null) "music" else "now playing"
            Kind.QUEUE -> if (st.queue.isEmpty()) "queue" else "queue ${st.index + 1}/${st.queue.size}"
            Kind.BROWSE -> "browse"
            Kind.ARTISTS -> "artists"
            Kind.ARTIST -> dn(f.key, fSmall)
            Kind.ALBUMS -> "albums"
            Kind.ALBUM -> dn(f.key, fSmall)
            Kind.VOCAB -> "moods & genres"
            Kind.TERM -> dn(f.key, fSmall)
            Kind.PLAYLISTS -> "playlists"
            Kind.PLAYLIST -> dn((cat.playlists.firstOrNull { it.id == f.key.toIntOrNull() }?.name ?: "playlist") + (if (f.edit) " · edit" else ""), fSmall)
            Kind.FOLDER -> if (f.key.isEmpty()) "collections" else dn(f.key.substringAfterLast('/'), fSmall)
            Kind.RECENT -> "recent"
            Kind.RESULTS -> "\"${dn(f.key, fSmall)}\""
            Kind.YT -> "youtube"
            Kind.INFO -> "track"
            Kind.LYRICS -> "lyrics"
            Kind.SEEK -> "seek"
            Kind.VOLUME -> "volume"
        }
    }

    override fun summary(): Summary {
        val s = st
        val t = s.track
        val line = when {
            stateLine.isNotEmpty() && s.play != PlayState.PLAYING -> stateLine
            s.backend == Backend.SPOTIFY -> "Spotify · phone" + (s.spotify?.title?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "")
            s.play == PlayState.PLAYING && t != null -> "playing · ${Fmt.titleArtist(t)}"
            s.play == PlayState.PAUSED && t != null -> "paused · ${t.title}"
            s.queue.isNotEmpty() -> "${s.queue.size} queued · staged"
            else -> "idle"
        }
        val detail = when {
            t == null -> stateLine
            else -> listOf(t.album, "q ${s.index + 1}/${s.queue.size}", s.mode.label).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        val progress = if (s.play != PlayState.STOPPED && s.durMs > 0) (player.positionMs().toDouble() / s.durMs).coerceIn(0.0, 1.0) else null
        return Summary(dn(line, fBody), detail = dn(detail, fSmall), more = s.queue.isNotEmpty(), progress = progress)
    }

    override fun levelDepth(): Int = stack.size

    override fun back(): Boolean {
        if (stack.size <= 1) return false
        val f = stack.removeAt(stack.size - 1)
        f.seq++
        if (f.loading) services?.setOperation("idle")
        if (f.kind == Kind.LYRICS) lyricsGen++
        queueFrame?.let { q -> if (top.kind == Kind.QUEUE) q.model.cursor = q.model.cursor.coerceIn(0, maxOf(0, rows(q).size - 1)) }
        ensureLoaded(top)          // a RESTORED level below the top has never loaded
        return true
    }

    // the plain-lyrics wrap is keyed on the lyrics and the width only: a typography change, or the
    // layout metric's (`HANDOFF.md` §73), left it standing and Music Mode cut its lines
    override fun onLayoutChanged() { for (f in stack) f.lines = null; lyricsLineShown = -2; plainWrapKey = null }
    override fun onFontScaleChanged(scale: Double) { onLayoutChanged() }

    /** A replica-typed line = an Ask, staged behind a confirm (typed text
     *  always stages; the keyboard's own Enter IS the confirm on glass). */
    override fun onTypedText(line: String): Boolean {
        val q = line.trim()
        if (q.isEmpty()) return false
        val shown = services.ask(this, Confirm("Ask for music?", "'$q' goes to the library, and what answers it plays.", "Ask")) { runAsk(q) }
        if (!shown) setNotice("typed line not delivered — open Music first")
        return shown
    }

    /** §16.1: `t:<id>` (the queue row if queued, else Track info) · `pl:<id>` · `mode:music` · `yt:<job>`. */
    override fun open(target: String): Boolean {
        when {
            target.startsWith("t:") -> {
                // resolve BEFORE touching the stack: a refused target leaves the
                // levels as they were (the half-open-keyboard lesson)
                val tid = target.removePrefix("t:").toIntOrNull() ?: return false
                val queued = st.queue.indexOfFirst { it.track.id == tid }
                if (queued < 0 && cat.track(tid) == null) return false
                for (f in stack.drop(1)) f.seq++
                stack.subList(1, stack.size).clear()
                if (queued >= 0) {
                    // the queue is a LEVEL now (2026-09-03): open it and land
                    // on the row rather than moving a cursor the root no longer has
                    push(Frame(Kind.QUEUE))
                    val q = queueFrame ?: return true
                    val i = rows(q).indexOfFirst { (it as? Row.Entry)?.e?.track?.id == tid }
                    if (i >= 0) { q.model.cursor = i; cursorSetByMe = -1 }   // a deliberate jump: a later track change leaves it
                    return true
                }
                push(Frame(Kind.INFO, "$tid"))
                return true
            }
            target.startsWith("pl:") -> {
                val pid = target.removePrefix("pl:").toIntOrNull() ?: return false
                if (cat.playlists.none { it.id == pid }) return false
                for (f in stack.drop(1)) f.seq++
                stack.subList(1, stack.size).clear()
                push(Frame(Kind.BROWSE)); push(Frame(Kind.PLAYLISTS)); openPlaylist(pid)
                return true
            }
            target == "mode:music" -> return enterMusicMode()
            target.startsWith("yt:") -> {
                val j = ytJobs[target.removePrefix("yt:")] ?: return false
                if (j.done && j.trackId > 0) return open("t:${j.trackId}")
                setNotice("${j.phase} · ${dn(j.title, fSmall)}")
                return true
            }
        }
        return false
    }

    // ================================================================ frames + rows
    private fun push(f: Frame) {
        stack.add(f)
        f.model.cursor = when (f.kind) {
            Kind.SEEK -> 3          // "+10 s": a harmless rest (§1.7)
            // §8.1: the queue opens RESTING on the current track. That was the
            // ROOT's behaviour until 2026-09-03 and it has to survive the move
            // to a pushed level — otherwise opening Queue always lands on row 0
            Kind.QUEUE -> currentRowIndex(rows(f)).also { cursorSetByMe = it }
            else -> 0
        }
        if (f.kind == Kind.PLAYLIST || f.kind == Kind.RESULTS || f.kind == Kind.YT || f.kind == Kind.RECENT) load(f)
        if (f.kind == Kind.LYRICS) { lyricsGen++; loadLyrics() }
    }

    private fun invalidateRows() { for (f in stack) f.rowsCache = null }

    private fun rowsKey(f: Frame): Any = listOf(catalogVersion, f.kind, f.key, f.edit, f.loading, f.error, f.tracks?.size, f.yt?.size,
        if (f.kind == Kind.QUEUE || f.kind == Kind.NOWPLAYING) st.queue.size * 31 + st.index else 0,
        if (f.kind == Kind.QUEUE || f.kind == Kind.NOWPLAYING) st.queue.hashCode() else 0)

    private fun rows(f: Frame): List<Row> {
        val k = rowsKey(f)
        val c = f.rowsCache
        if (c != null && f.rowsKey == k) return c
        val out = buildRows(f)
        f.rowsCache = out
        f.rowsKey = k
        return out
    }

    private fun tracksOf(f: Frame): List<TrackRef> = when (f.kind) {
        Kind.ARTIST -> cat.tracks.filter { it.artist.equals(f.key, true) }.sortedWith(compareBy({ it.album.lowercase() }, { it.discNo }, { it.trackNo }, { it.title.lowercase() })).map { it.ref() }
        Kind.ALBUM -> cat.tracks.filter { it.album.equals(f.key, true) }.sortedWith(compareBy({ it.discNo }, { it.trackNo }, { it.title.lowercase() })).map { it.ref() }
        Kind.TERM -> cat.tracks.filter { t -> t.genres.any { it.equals(f.key, true) } || t.moods.any { it.equals(f.key, true) } || t.styles.any { it.equals(f.key, true) } }
            .sortedWith(compareBy({ it.artist.lowercase() }, { it.album.lowercase() }, { it.discNo }, { it.trackNo })).map { it.ref() }
        Kind.FOLDER -> cat.tracks.filter { it.folder == f.key }.sortedWith(compareBy({ it.discNo }, { it.trackNo }, { it.title.lowercase() })).map { it.ref() }
        Kind.RECENT, Kind.PLAYLIST, Kind.RESULTS -> f.tracks ?: emptyList()
        else -> emptyList()
    }

    private fun buildRows(f: Frame): List<Row> {
        val out = ArrayList<Row>()
        when (f.kind) {
            Kind.QUEUE -> {
                if (st.queue.isEmpty()) out.add(Row.Empty)
                else st.queue.forEachIndexed { i, e -> out.add(Row.Entry(e, i)) }
                out.add(Row.Menu)
            }
            Kind.BROWSE -> {
                out.add(Row.Text("Artists", "${cat.artists.size}", listOf("system-users", "avatar-default"), "every artist, alphabetical") { push(Frame(Kind.ARTISTS)) })
                out.add(Row.Text("Albums", "${cat.albums.size}", listOf("media-optical", "audio-x-generic"), "every album") { push(Frame(Kind.ALBUMS)) })
                out.add(Row.Text("Moods & genres", "${cat.vocab.size}", listOf("emblem-favorite", "tag"), "the library's own words") { push(Frame(Kind.VOCAB)) })
                out.add(Row.Text("Playlists", "${cat.playlists.size}", listOf("audio-x-playlist", "view-list-details"), "manual and adaptive") { push(Frame(Kind.PLAYLISTS)) })
                out.add(Row.Text("Collections", "", listOf("folder-music", "folder"), "the library's folders") { push(Frame(Kind.FOLDER, "")) })
                out.add(Row.Text("Recent", "${cat.recent.size}", listOf("document-open-recent", "appointment-soon"), "what played lately") { push(Frame(Kind.RECENT)) })
                out.add(Row.Text("Search", "keyboard", listOf("edit-find", "system-search"), "titles, artists, albums") { openSearch() })
                out.add(Row.Text("YouTube", "keyboard", listOf("youtube", "video-x-generic"), "search, pick, grab into the library") { openYtSearch() })
                out.add(Row.Menu)
            }
            Kind.ARTISTS -> { cat.artists.forEach { out.add(Row.ArtistRow(it)) }; out.add(Row.Menu) }
            Kind.ARTIST -> {
                val all = tracksOf(f)
                out.add(Row.Text("All tracks", "${all.size}", listOf("audio-x-generic"), "the whole artist") { openTrackSetMenu(all, f.key) })
                cat.albums.filter { a -> cat.tracks.any { it.album.equals(a.name, true) && it.artist.equals(f.key, true) } }.forEach { out.add(Row.AlbumRow(it)) }
                out.add(Row.Menu)
            }
            Kind.ALBUMS -> { cat.albums.forEach { out.add(Row.AlbumRow(it)) }; out.add(Row.Menu) }
            Kind.VOCAB -> { cat.vocab.forEach { out.add(Row.TermRow(it)) }; out.add(Row.Menu) }
            Kind.PLAYLISTS -> {
                cat.playlists.forEach { out.add(Row.PlaylistRow(it)) }
                if (cat.playlists.isEmpty()) out.add(Row.Text("no playlists yet", "", listOf("audio-x-playlist"), "save the queue from the menu") { openMenu() })
                out.add(Row.Menu)
            }
            Kind.PLAYLIST -> {
                val ts = f.tracks
                when {
                    f.loading && ts == null -> out.add(Row.Loading)
                    f.error.isNotEmpty() && ts == null -> out.add(Row.Text("failed: ${f.error}", "tap to retry", emptyList(), "the playlist could not be read") { load(f) })
                    ts != null -> {
                        if (ts.isNotEmpty()) out.add(Row.Text("Play at random", "${ts.size}", listOf("media-playlist-shuffle", "audio-x-generic"), "the house shuffle") { playSet(ts, Mode.SHUFFLE, playlistName(f)) })
                        ts.forEachIndexed { i, t -> out.add(Row.Track(t, i + 1)) }
                        if (ts.isEmpty()) out.add(Row.Text("empty playlist", "", emptyList(), "add the current track from the menu") { openPlaylistMenu(f) })
                    }
                }
                out.add(Row.Menu)
            }
            Kind.FOLDER -> {
                val prefix = if (f.key.isEmpty()) "" else f.key + "/"
                val subs = LinkedHashMap<String, Int>()
                for (t in cat.tracks) {
                    if (f.key.isEmpty() && t.folder.isEmpty()) continue
                    if (!t.folder.startsWith(prefix) || t.folder == f.key) continue
                    val sub = t.folder.removePrefix(prefix).substringBefore('/')
                    subs[sub] = (subs[sub] ?: 0) + 1
                }
                subs.entries.sortedBy { it.key.lowercase() }.forEach { out.add(Row.FolderRow(it.key, if (prefix.isEmpty()) it.key else prefix + it.key, it.value)) }
                tracksOf(f).forEach { out.add(Row.Track(it)) }
                if (out.isEmpty()) out.add(Row.Text("empty folder", "", emptyList(), "") {})
                out.add(Row.Menu)
            }
            Kind.RECENT -> {}
            Kind.TERM -> { tracksOf(f).forEach { out.add(Row.Track(it)) }; out.add(Row.Menu) }
            Kind.ALBUM -> { tracksOf(f).forEach { out.add(Row.Track(it, it.let { tr -> cat.track(tr.id)?.trackNo ?: 0 })) }; out.add(Row.Menu) }
            Kind.RESULTS -> {
                val ts = f.tracks
                when {
                    f.loading && ts == null -> out.add(Row.Loading)
                    f.error.isNotEmpty() && ts == null -> out.add(Row.Text("failed: ${f.error}", "tap to retry", emptyList(), "") { load(f) })
                    ts != null -> {
                        ts.forEach { out.add(Row.Track(it)) }
                        if (ts.isEmpty()) out.add(Row.Text("no results", "", emptyList(), "nothing in the library matched") {})
                        out.add(Row.Text("Search YouTube for this", "", listOf("youtube", "video-x-generic"), "grab it into the library") { ytDraft = f.key; openYtSearch(f.key) })
                    }
                }
                out.add(Row.Menu)
            }
            Kind.YT -> {
                val ys = f.yt
                when {
                    f.loading && ys == null -> out.add(Row.Loading)
                    f.error.isNotEmpty() && ys == null -> out.add(Row.Text("failed: ${f.error}", "tap to retry", emptyList(), "") { load(f) })
                    ys != null -> { ys.forEach { out.add(Row.YtRow(it)) }; if (ys.isEmpty()) out.add(Row.Text("no results", "", emptyList(), "") {}) }
                }
                out.add(Row.Menu)
            }
            Kind.SEEK -> {
                for ((label, ms) in SEEK_ROWS) out.add(Row.Text(label, "", emptyList(), "tap to seek") { if (ms == Long.MIN_VALUE) player.seekTo(0) else player.seekBy(ms); render() })
                out.add(Row.Text("Back", "", emptyList(), "") { back(); render() })
            }
            else -> {}
        }
        if (f.kind == Kind.RECENT) {
            val ts = f.tracks
            when {
                f.loading && ts == null -> out.add(Row.Loading)
                f.error.isNotEmpty() && ts == null -> out.add(Row.Text("failed: ${f.error}", "tap to retry", emptyList(), "") { load(f) })
                ts != null -> { ts.forEach { out.add(Row.Track(it)) }; if (ts.isEmpty()) out.add(Row.Text("nothing played yet", "", emptyList(), "") {}) }
            }
            out.add(Row.Menu)
        }
        return out
    }

    private fun playlistName(f: Frame): String = cat.playlists.firstOrNull { it.id == f.key.toIntOrNull() }?.name ?: "playlist"

    /** Async frame content (playlist rows, search results, YouTube results),
     *  seq-guarded: a late answer never replaces what the user moved on to. */
    private fun load(f: Frame) {
        val seq = ++f.seq
        f.loading = true
        f.error = ""
        f.rowsCache = null
        services?.setOperation(when (f.kind) { Kind.YT -> "youtube"; Kind.RESULTS -> "searching"; else -> "playlist" })
        bg.launch(io) {
            val res: Result<Any> = try {
                Result.success(when (f.kind) {
                    Kind.PLAYLIST -> library.playlistTracks(f.key.toInt())
                    Kind.RESULTS -> library.search(f.key)
                    Kind.YT -> library.ytSearch(f.key)
                    Kind.RECENT -> library.recent(100).let { ids -> val c = cat; ids.mapNotNull { c.track(it)?.ref() } }
                    else -> emptyList<TrackRef>()
                })
            } catch (e: Exception) {
                Log.e("music", "${f.kind} '${f.key}' failed", e)
                Result.failure(e)
            }
            onShell {
                if (seq != f.seq) return@onShell
                services?.setOperation("idle")
                f.loading = false
                res.onSuccess { v ->
                    @Suppress("UNCHECKED_CAST")
                    if (f.kind == Kind.YT) f.yt = v as List<YtResult> else f.tracks = v as List<TrackRef>
                    f.error = ""
                    f.pendingCursor?.let { c -> f.model.cursor = c.coerceIn(0, maxOf(0, rows(f).size - 1)); f.pendingCursor = null }
                }.onFailure { e ->
                    f.error = e.message ?: "${f.kind} failed"
                    setNotice(dn(f.error, fSmall))
                }
                f.rowsCache = null
                render()
            }
        }
    }

    // ================================================================ painting
    private fun rowLabel(r: Row): Pair<String, String> = when (r) {
        is Row.Entry -> Fmt.titleArtist(r.e.track) to Fmt.mmss(r.e.track.durMs.toLong())
        is Row.Track -> (if (r.pos > 0) "${r.pos}. " else "") + Fmt.titleArtist(r.t) to Fmt.mmss(r.t.durMs.toLong())
        is Row.Text -> r.label to r.detail
        is Row.ArtistRow -> r.a.name to "${r.a.tracks}"
        is Row.AlbumRow -> (if (r.a.artist.isNotEmpty()) "${r.a.name} — ${r.a.artist}" else r.a.name) to "${r.a.tracks}"
        is Row.TermRow -> r.v.term to "${r.v.count}"
        is Row.PlaylistRow -> r.p.name to "${r.p.count}${if (r.p.adaptive) " adaptive" else ""}"
        is Row.FolderRow -> r.name to "${r.count}"
        is Row.YtRow -> r.r.title to Fmt.mmss(r.r.durS * 1000L)
        Row.Menu -> "Music" to ""
        Row.Empty -> "Nothing queued — tap for Browse" to ""
        Row.Loading -> "loading" to ""
    }

    private fun rowIcons(r: Row): List<String> = when (r) {
        is Row.Entry, is Row.Track -> listOf("audio-x-generic", "multimedia-audio-player")
        is Row.Text -> r.icons
        is Row.ArtistRow -> listOf("system-users", "avatar-default")
        is Row.AlbumRow -> listOf("media-optical", "audio-x-generic")
        is Row.TermRow -> listOf("emblem-favorite", "tag")
        is Row.PlaylistRow -> listOf("audio-x-playlist", "view-list-details")
        is Row.FolderRow -> listOf("folder-music", "folder")
        is Row.YtRow -> listOf("youtube", "video-x-generic")
        else -> IconNames.forKind(IconKind.MUSIC)
    }

    /** The drawn transport glyphs (UI symbols are drawn, never typed). */
    private fun playGlyph(g: Gray8, x: Int, y: Int, lv: Int) = g.fillPolygon(intArrayOf(x, x + 10, x), intArrayOf(y, y + 5, y + 10), lv)
    private fun pauseGlyph(g: Gray8, x: Int, y: Int, lv: Int) { g.fillRect(x, y, 4, 10, lv); g.fillRect(x + 6, y, 4, 10, lv) }
    private fun stopGlyph(g: Gray8, x: Int, y: Int, lv: Int) = g.fillRect(x, y, 10, 10, lv)
    private fun stateGlyph(g: Gray8, x: Int, y: Int, lv: Int) = when (st.play) {
        PlayState.PLAYING -> playGlyph(g, x, y, lv)
        PlayState.PAUSED -> pauseGlyph(g, x, y, lv)
        PlayState.STOPPED -> stopGlyph(g, x, y, lv)
    }

    private fun paintRow(f: Frame, g: Gray8, i: Int, r: Rect) {
        val row = rows(f).getOrNull(i) ?: return
        val (label, detail) = rowLabel(row)
        val lv = when (row) {
            Row.Menu, Row.Loading -> Level.DIM
            is Row.Entry -> if (row.idx == st.index) Level.HEAD else Level.BODY
            Row.Empty -> Level.DIM
            else -> Level.BODY
        }
        if (row is Row.Entry && row.idx == st.index) stateGlyph(g, r.x + 12, r.y + 11, Level.MID)
        else IconPaint.draw(g, services?.icons(), rowIcons(row), r.x + 8, r.y + 6, 20, IconKind.MUSIC, Level.DIM)
        val dw = if (detail.isEmpty()) 0 else tx.measure(dn(detail, fSmall), fSmall) + 16
        Draw.fit(g, tx, r.x + 40, r.y + 5, dn(label), lv, fRow, r.w - 64 - dw)
        if (detail.isNotEmpty()) Draw.right(g, tx, r.right - 24, r.y + 8, dn(detail, fSmall), Level.DIM, fSmall)
        if (row === Row.Menu || row is Row.FolderRow || row is Row.ArtistRow || row is Row.AlbumRow || row is Row.TermRow || row is Row.PlaylistRow) {
            if (detail.isEmpty()) Icons.tri(g, r.right - 36, r.y + 10, 11, Level.DIM)
        }
    }

    private fun paintLens(f: Frame, g: Gray8, r: Rect, i: Int) {
        val row = rows(f).getOrNull(i) ?: return
        if (row is Row.Entry) { paintCard(g, r, row.e, row.idx); return }
        if (row is Row.Track && st.entry?.track?.id == row.t.id && st.queue.isNotEmpty()) {
            val e = st.entry!!; paintCard(g, r, e, st.index); return
        }
        val (label, detail) = rowLabel(row)
        IconPaint.draw(g, services?.icons(), rowIcons(row), r.x + 8, r.y + 4, 56, IconKind.MUSIC, Level.HEAD)
        Draw.fit(g, tx, r.x + 72, r.y + 6, dn(label, fHead), Level.HEAD, fHead, r.w - 88)
        val line2 = when (row) {
            is Row.Track -> listOf(row.t.album.ifEmpty { row.t.artist }, Fmt.mmss(row.t.durMs.toLong()), lensExtra(row.t)).filter { it.isNotEmpty() }.joinToString(" · ")
            is Row.Text -> row.lensLine.ifEmpty { detail }
            is Row.ArtistRow -> "${row.a.tracks} tracks · ${row.a.albums} albums"
            is Row.AlbumRow -> listOf(row.a.artist, "${row.a.tracks} tracks", if (row.a.year > 0) "${row.a.year}" else "").filter { it.isNotEmpty() }.joinToString(" · ")
            is Row.TermRow -> "${row.v.kind} · ${row.v.count} tracks"
            is Row.PlaylistRow -> "${row.p.count} tracks · ${if (row.p.adaptive) "adaptive (rule-managed)" else row.p.origin}"
            is Row.FolderRow -> "${row.count} tracks inside"
            is Row.YtRow -> "${row.r.channel} · ${Fmt.mmss(row.r.durS * 1000L)} · tap to grab"
            Row.Menu -> menuLensLine()
            Row.Empty -> dn(stateLine, fBody).ifEmpty { "Ask, Browse or a bud tap starts it" }
            Row.Loading -> "asking the host"
            else -> ""
        }
        Draw.fit(g, tx, r.x + 72, Draw.lineBelow(tx, fHead, r.y + 6, r.y + 32), dn(line2, fBody), Level.BODY, fBody, r.w - 88)
    }

    private fun lensExtra(t: TrackRef): String {
        val m = cat.track(t.id) ?: return ""
        return listOf(m.genres.firstOrNull() ?: "", if (m.hasLyrics) "lyrics" else "").filter { it.isNotEmpty() }.joinToString(" · ")
    }

    private fun menuLensLine(): String = when {
        stateLine.isNotEmpty() -> dn(stateLine, fBody)
        st.backend == Backend.SPOTIFY -> "Spotify on the phone · tap for the menu"
        else -> "pause · next · ask · browse · lyrics · mode · music mode"
    }

    private fun linkBadge(): String = when {
        st.backend == Backend.SPOTIFY -> "Spotify"
        !st.pcLink.up -> "PC down ${Fmt.ageShort(st.pcLink.ageS(clock()))}"
        stateLine.isNotEmpty() -> dn(stateLine, fSmall)
        else -> "PC"
    }

    /** The Now Playing CARD — the lens (§8.1): art · title · artist — album ·
     *  a 12-block bar + m:ss / m:ss on the current entry (i/n + the mode on
     *  the others) · the state glyph · the link badge · the boost badge. */
    private fun paintCard(g: Gray8, r: Rect, e: QueueEntry, idx: Int) {
        val t = e.track
        val art = artCache[t.id * 1000 + 56]
        if (art != null) g.blit(art, Rect(0, 0, art.w, art.h), r.x + 4, r.y + 4)
        else IconPaint.draw(g, services?.icons(), IconNames.forKind(IconKind.MUSIC), r.x + 8, r.y + 4, 56, IconKind.MUSIC, Level.HEAD)
        val x0 = r.x + 68
        val badge = linkBadge()
        val bw = tx.measure(badge, fSmall) + 12
        Draw.fit(g, tx, x0, r.y + 4, dn(t.title, fHead), Level.HEAD, fHead, r.w - 68 - 8 - bw)
        Draw.right(g, tx, r.right - 8, r.y + 6, badge, if (st.pcLink.up && stateLine.isEmpty()) Level.DIM else Level.MID, fSmall)
        val boostBadge = if (st.boost > 100) "+${st.boost}%" else if (st.sleep.kind != Sleep.Kind.OFF) "sleep ${st.sleep.label(clock())}" else ""
        val bw2 = if (boostBadge.isEmpty()) 0 else tx.measure(boostBadge, fSmall) + 12
        // the card's three lines from MEASURED ascents (review §29): 26 / 48
        // at 100 %, lower as the app face grows; the third yields to the
        // band's bottom rule rather than crossing it
        val y2 = maxOf(r.y + 26, r.y + 4 + tx.metrics(fHead).ascent + 1)
        Draw.fit(g, tx, x0, y2, dn(Fmt.artistAlbum(t).ifEmpty { "—" }, fBody), Level.BODY, fBody, r.w - 68 - 8 - bw2)
        if (boostBadge.isNotEmpty()) Draw.right(g, tx, r.right - 8, y2 + 2, boostBadge, Level.MID, fSmall)
        val y3 = minOf(maxOf(r.y + 48, y2 + tx.metrics(fBody).ascent + 4), r.bottom - tx.metrics(fSmall).ascent)
        val y3t = Draw.insideBand(tx, fSmall, y3 - 2, r.bottom)      // the words' own place: their whole glyph box inside the band (C4 K4d)
        if (idx == st.index) {
            stateGlyph(g, x0, y3, Level.MID)
            val dur = st.durMs.takeIf { it > 0 } ?: t.durMs.toLong()
            val pos = player.positionMs().coerceIn(0, maxOf(0, dur))
            Icons.blocks(g, x0 + 16, y3 + 2, 144, 6, if (dur > 0) pos.toDouble() / dur else 0.0, n = 12, level = Level.of(6))
            Draw.fit(g, tx, x0 + 172, y3t, "${Fmt.mmss(pos)} / ${Fmt.mmss(dur)}", Level.DIM, fSmall, r.w - 68 - 172 - 8)
        } else {
            Draw.fit(g, tx, x0, y3t, "${idx + 1}/${st.queue.size} · ${st.mode.label}${if (idx > st.index) " · up next" else ""}", Level.DIM, fSmall, r.w - 76)
        }
    }

    /** Demand art for the cursor's and the current entry — from view() on
     *  the loop, never from a paint (the L1 class). */
    private fun demandArt() {
        if (!active && !exclusive) return      // a switcher PREVIEW renders this window too — never a request from a render
        // Now Playing draws the current track's art LARGE (2026-09-03); every
        // list surface keeps the 56 px lens size
        if (top.kind == Kind.NOWPLAYING) {
            st.entry?.track?.id?.let { demandArtPx(it, nowPlayingArtPx()) }
            return
        }
        val want = ArrayList<Int>()
        st.entry?.track?.id?.let { want.add(it) }
        (rows(top).getOrNull(top.model.cursor) as? Row.Entry)?.e?.track?.id?.let { want.add(it) }
        for (id in want.distinct()) demandArtPx(id, 56)
    }

    private fun lineH(f: FontSpec): Int {
        val m = tx.metrics(f)
        return (((m.ascent + m.descent + 3) / 2) * 2).coerceAtLeast(18)
    }

    /** A line's DRAWN extent — ascent plus descent, the rows `Draw.fit` can
     *  actually light. The line HEIGHT adds leading, which is empty; a rect
     *  sized by leading and drawn to ink is how text lands outside its own
     *  damage rect (review 2026-09-05, the Music Mode card). */
    private fun ink(f: FontSpec): Int = tx.metrics(f).let { it.ascent + it.descent }

    private fun paintDocLine(g: Gray8, l: DocLine, r: Rect) {
        if (l.s.isEmpty()) return
        val m = tx.metrics(l.f)
        val off = ((r.h - (m.ascent + m.descent)) / 2).coerceAtLeast(0)
        Draw.fit(g, tx, r.x + 16 + l.indent, r.y + off, l.s, l.lv, l.f, r.w - 32 - l.indent)
    }

    private fun infoLines(f: Frame): List<DocLine> {
        f.lines?.let { return it }
        val out = ArrayList<DocLine>()
        val width = (services?.docContentWidth() ?: 560) - 32
        fun head(s: String) = out.add(DocLine(dn(s, fHead), fHead, Level.HEAD))
        fun line(s: String, fs: FontSpec = fBody, lv: Int = Level.BODY) { for (w in Wrap.wrap(dn(s, fs), fs, tx, width)) out.add(DocLine(w, fs, lv)) }
        val id = f.key.toIntOrNull() ?: -1
        val m = cat.track(id)
        val q = st.queue.firstOrNull { it.track.id == id }?.track
        if (m == null && q == null) line("this track is not in the catalog", lv = Level.DIM)
        else {
            head(m?.title ?: q!!.title)
            line(listOf(m?.artist ?: q?.artist ?: "", m?.album ?: q?.album ?: "").filter { it.isNotEmpty() }.joinToString(" — "))
            if (m != null) {
                line(listOf(if (m.year > 0) "${m.year}" else "", if (m.trackNo > 0) "track ${m.trackNo}${if (m.discNo > 0) " · disc ${m.discNo}" else ""}" else "",
                    Fmt.mmss(m.durMs.toLong()), m.ext.uppercase()).filter { it.isNotEmpty() }.joinToString(" · "), fSmall, Level.DIM)
                if (m.genres.isNotEmpty()) line("genres: " + m.genres.joinToString(", "))
                if (m.moods.isNotEmpty()) line("moods: " + m.moods.joinToString(", "))
                if (m.styles.isNotEmpty()) line("styles: " + m.styles.joinToString(", "))
                if (m.energy > 0 || m.vocals.isNotEmpty()) line(listOf(if (m.energy > 0) "energy ${m.energy}/10" else "", m.vocals).filter { it.isNotEmpty() }.joinToString(" · "))
                line(listOf(if (m.hasLyrics) "lyrics" else "no lyrics", if (m.folder.isNotEmpty()) m.folder else "").filter { it.isNotEmpty() }.joinToString(" · "), fSmall, Level.DIM)
            }
            out.add(DocLine("", fBody, Level.BODY))
            line("tap for Play now · Play next · Append · Add to playlist", fSmall, Level.DIM)
        }
        f.lines = out
        return out
    }

    // ================================================================ commits + menus
    private fun commit(f: Frame, i: Int) {
        when (val row = rows(f).getOrNull(i) ?: return) {
            is Row.Entry -> openEntryMenu(row.e, row.idx)
            is Row.Track -> if (f.kind == Kind.PLAYLIST && f.edit) openEditRowMenu(f, row) else openTrackMenu(row.t, f)
            is Row.Text -> row.act()
            is Row.ArtistRow -> push(Frame(Kind.ARTIST, row.a.name))
            is Row.AlbumRow -> push(Frame(Kind.ALBUM, row.a.name))
            is Row.TermRow -> push(Frame(Kind.TERM, row.v.term))
            is Row.PlaylistRow -> openPlaylist(row.p.id)
            is Row.FolderRow -> push(Frame(Kind.FOLDER, row.path))
            is Row.YtRow -> confirmGrab(row.r)
            Row.Menu -> when (f.kind) { Kind.PLAYLIST -> openPlaylistMenu(f); else -> openMenu() }
            Row.Empty -> push(Frame(Kind.BROWSE))
            Row.Loading -> {}
        }
    }

    private fun items(vararg pairs: Pair<MenuSurface.Item, () -> Unit>): Pair<List<MenuSurface.Item>, List<() -> Unit>> =
        pairs.map { it.first } to pairs.map { it.second }

    private fun menu(title: String, rows: List<Pair<MenuSurface.Item, () -> Unit>>, owner: Boolean = false) {
        val shown = services?.openMenu(MenuSurface.Spec(title, rows.map { it.first }, onCommit = { i -> rows.getOrNull(i)?.second?.invoke() }),
            owner = if (owner) this else null) == true
        if (!shown) setNotice("menu not available here")
    }

    /** POP P4s: this window's confirms (D96; Music's core has no action list: whether each asks, and whether twice, is here). */
    private fun ask(c: Confirm, act: () -> Unit) {
        if (!services.ask(this, c, act)) setNotice("the confirm did not open")
    }

    private fun item(label: String, detail: String = "", enabled: Boolean = true, act: () -> Unit) = MenuSurface.Item(label, detail, enabled) to act

    /** Tap on a queue row (§8.1): Play from here · Play next · Remove (never
     *  the current) · Move up · Move down · Add to playlist… · Track info. */
    private fun openEntryMenu(e: QueueEntry, idx: Int) {
        val current = idx == st.index
        val rows = ArrayList<Pair<MenuSurface.Item, () -> Unit>>()
        rows.add(item(if (current) (if (st.play == PlayState.PLAYING) "Pause" else "Play") else "Play from here") { if (current) player.toggle() else player.playFrom(e.qid) })
        rows.add(item("Track info") { push(Frame(Kind.INFO, "${e.track.id}")) })
        // the target slot is "right after the current": from BEFORE the current the removal
        // shifts the current down one, so the delta is one less
        if (!current) rows.add(item("Play next", "after the current") { player.move(e.qid, if (idx < st.index) st.index - idx else st.index + 1 - idx); render() })
        rows.add(item("Move up", enabled = idx > 0) { player.move(e.qid, -1) })
        rows.add(item("Move down", enabled = idx < st.queue.size - 1) { player.move(e.qid, 1) })
        rows.add(item("Add to playlist") { openAddToPlaylist(listOf(e.track)) })
        rows.add(item("Lyrics") { push(Frame(Kind.LYRICS)) })
        if (!current) rows.add(item("Remove", "from the queue") { player.remove(e.qid) })
        menu(e.track.title, rows)
    }

    /** A browse row's track: Play now · Play next · Append · Replace queue · Add to playlist… · Track info. */
    private fun openTrackMenu(t: TrackRef, f: Frame? = null) {
        val rows = ArrayList<Pair<MenuSurface.Item, () -> Unit>>()
        rows.add(item("Play now", "starts it") { player.playQueue(listOf(t), 0, Mode.QUEUE, t.title) })
        rows.add(item("Play next") { player.playNext(listOf(t)); setNotice("queued next") })
        rows.add(item("Append", "end of the queue") { player.append(listOf(t)); setNotice("appended") })
        if (f != null && f.kind != Kind.INFO) {
            val set = tracksOf(f)
            if (set.size > 1) rows.add(item("Play from here", "${set.size} tracks") { val i = set.indexOfFirst { it.id == t.id }.coerceAtLeast(0); player.playQueue(set, i, Mode.QUEUE, frameLabel(f)) })
        }
        rows.add(item("Add to playlist") { openAddToPlaylist(listOf(t)) })
        rows.add(item("Track info") { push(Frame(Kind.INFO, "${t.id}")) })
        rows.add(item("Replace queue", "this track only") { confirmReplace(listOf(t), t.title) })
        menu(t.title, rows)
    }

    private fun frameLabel(f: Frame): String = when (f.kind) {
        Kind.PLAYLIST -> playlistName(f)
        Kind.FOLDER -> f.key.substringAfterLast('/').ifEmpty { "collections" }
        Kind.RECENT -> "recent"
        Kind.RESULTS -> "\"${f.key}\""
        else -> f.key
    }

    /** A whole set (an artist, an album, a term, a folder): Play now · Play at random · Play next · Append · Replace queue · Add to playlist… */
    private fun openTrackSetMenu(set: List<TrackRef>, label: String) {
        if (set.isEmpty()) { setNotice("nothing here"); return }
        menu(label, listOf(
            item("Play now", "${set.size} in order") { playSet(set, Mode.QUEUE, label) },
            item("Play at random", "${set.size}") { playSet(set, Mode.SHUFFLE, label) },
            item("Play next") { player.playNext(set); setNotice("${set.size} queued next") },
            item("Append") { player.append(set); setNotice("${set.size} appended") },
            item("Add to playlist") { openAddToPlaylist(set) },
            item("Replace queue", "${set.size} tracks") { confirmReplace(set, label) },
        ))
    }

    private fun playSet(set: List<TrackRef>, mode: Mode, label: String) {
        if (st.play == PlayState.PLAYING && st.queue.isNotEmpty()) { confirmReplace(set, label, mode); return }
        player.playQueue(set, 0, mode, label)
        setNotice("playing ${set.size} · ${dn(label, fSmall)}")
    }

    /** Replace-queue-while-playing confirms (§8.1). */
    private fun confirmReplace(set: List<TrackRef>, label: String, mode: Mode = defaultMode) {
        if (st.play != PlayState.PLAYING || st.queue.isEmpty()) { player.playQueue(set, 0, mode, label); return }
        ask(Confirm("Replace the queue?", "The ${st.queue.size} queued now go, and the ${set.size} of '$label' play.", "Replace")) {
            player.playQueue(set, 0, mode, label)
            setNotice("playing ${set.size} · ${dn(label, fSmall)}")
        }
    }

    /** The Music MENU (§8.2, the wrap-end row): the cursor-rest order. */
    private fun openMenu() {
        val rows = ArrayList<Pair<MenuSurface.Item, () -> Unit>>()
        val playing = st.play == PlayState.PLAYING
        // 🔴 the transport rows are DISABLED with an empty queue (review §30):
        // enabled, they said "nothing queued" and then did nothing at all when
        // tapped — the §26 trap, a row that can never succeed. A dim row is a
        // visible no-op; an ordinary one is a silent one.
        val hasQueue = st.queue.isNotEmpty()
        rows.add(item(if (playing) "Pause" else "Resume",
            if (hasQueue) "" else "nothing queued", enabled = hasQueue) { player.toggle() })
        rows.add(item("Next", if (hasQueue) "" else "nothing queued", enabled = hasQueue) { player.next() })
        rows.add(item("Previous", if (hasQueue) "3 s in restarts" else "nothing queued",
            enabled = hasQueue) { player.prev() })
        rows.add(item("Volume", "${st.volume}%") { push(Frame(Kind.VOLUME)) })
        // the queue moved off the root on 2026-09-03 (Adam) — it lives here
        // the queue level's OWN wrap-end row opens this menu, so guard against
        // stacking a second QUEUE frame on top of the one already showing
        rows.add(item("Queue", if (st.queue.isEmpty()) "empty" else "${st.index + 1}/${st.queue.size} · ${st.label.ifEmpty { st.mode.label }}") {
            if (top.kind != Kind.QUEUE) push(Frame(Kind.QUEUE))
        })
        // the root is Now Playing, so the CURRENT track's info belongs here —
        // it used to be one tap away on the queue row menu
        st.track?.let { t -> rows.add(item("Track info", dn(t.title, fSmall)) { push(Frame(Kind.INFO, "${t.id}")) }) }
        rows.add(item("Ask", "keyboard") { openAsk() })
        rows.add(item("Browse") { push(Frame(Kind.BROWSE)) })
        rows.add(item("Playlists", "${cat.playlists.size}") { push(Frame(Kind.PLAYLISTS)) })
        rows.add(item("Moods & genres") { push(Frame(Kind.VOCAB)) })
        rows.add(item("Search", "keyboard") { openSearch() })
        val nextMode = Mode.entries[(st.mode.ordinal + 1) % Mode.entries.size]
        rows.add(item("Mode: ${st.mode.label}", "next: ${nextMode.label}") { player.setMode(nextMode); setNotice("mode: ${nextMode.label}") })
        rows.add(item("Lyrics") { push(Frame(Kind.LYRICS)) })
        rows.add(item("Seek") { push(Frame(Kind.SEEK)) })
        rows.add(item("Save queue as playlist", "keyboard", enabled = st.queue.isNotEmpty()) { openSaveAs() })
        rows.add(item("Music Mode", "double-tap exits") { enterMusicMode() })
        rows.add(item("Output", st.outputs.firstOrNull { it.id == st.output }?.name ?: st.output) { openOutputMenu() })
        rows.add(item("Sleep", st.sleep.label(clock())) { openSleepMenu() })
        rows.add(item("Shuffle the rest", enabled = st.queue.size > 2) { player.shuffleRest(); setNotice("shuffled") })
        rows.add(item("Clear queue", enabled = st.queue.isNotEmpty()) { confirmClear() })
        rows.add(item("Stop", "restarts from the top next time") { player.stop() })
        if (st.backend == Backend.SPOTIFY) rows.add(item("Back to PC library", if (st.pcLink.up) "the PC is reachable" else "PC down") { player.backToPc() })
        else rows.add(item("Switch to Spotify", "on the phone") { player.setBackend(Backend.SPOTIFY) })
        menu("music", rows)
    }

    private fun confirmClear() = ask(Confirm("Clear the queue?", "${st.queue.size} tracks leave the queue, and what plays stops.", "Clear")) {
        player.clear()
        setNotice("queue cleared")
    }

    private fun openOutputMenu() {
        val outs = player.outputs()
        menu("output", outs.map { o -> item(o.name, if (o.id == st.output) "current" else o.kind) { player.setOutput(o.id); setNotice("output: ${dn(o.name, fSmall)}") } })
    }

    private fun openSleepMenu() {
        menu("sleep", Sleep.CHOICES.map { c -> item(c, if (c == st.sleep.choice()) "current" + (if (st.sleep.kind == Sleep.Kind.TIMER) " · ${st.sleep.label(clock())}" else "") else "") { player.setSleep(Sleep.fromChoice(c, clock())); setNotice("sleep: $c") } })
    }

    // ---------------------------------------------------------------- playlists
    private fun openPlaylist(id: Int) {
        push(Frame(Kind.PLAYLIST, "$id"))
    }

    private fun playlistOf(f: Frame): Playlist? = cat.playlists.firstOrNull { it.id == f.key.toIntOrNull() }

    /** The playlist's own menu (its wrap-end row): Play · Play at random ·
     *  Add current · Rename… · Edit · Save queue over this · Delete. */
    private fun openPlaylistMenu(f: Frame) {
        val p = playlistOf(f) ?: run { setNotice("this playlist is gone"); return }
        val ts = f.tracks ?: emptyList()
        val rows = ArrayList<Pair<MenuSurface.Item, () -> Unit>>()
        rows.add(item("Play", "${ts.size} in order", enabled = ts.isNotEmpty()) { playSet(ts, Mode.QUEUE, p.name) })
        rows.add(item("Play at random", enabled = ts.isNotEmpty()) { playSet(ts, Mode.SHUFFLE, p.name) })
        rows.add(item("Play next", enabled = ts.isNotEmpty()) { player.playNext(ts); setNotice("${ts.size} queued next") })
        rows.add(item("Append", enabled = ts.isNotEmpty()) { player.append(ts); setNotice("${ts.size} appended") })
        rows.add(item("Add current", st.track?.title ?: "nothing playing", enabled = st.track != null && !p.adaptive) {
            val t = st.track ?: return@item
            runOp("adding") { library.setPlaylistTracks(p.id, ts.map { it.id } + t.id); f.tracks = null; "added to ${p.name}" }
        })
        rows.add(item("Rename", "keyboard", enabled = !p.adaptive) { openRename(p) })
        rows.add(item(if (f.edit) "Done editing" else "Edit", if (p.adaptive) "adaptive: its rule manages the rows" else "reorder · remove", enabled = !p.adaptive) { f.edit = !f.edit; f.rowsCache = null; render() })
        rows.add(item("Save queue over this", "asks twice", enabled = !p.adaptive && st.queue.isNotEmpty()) { confirmSaveOver(p, p.name, st.queue.map { it.track }) })
        rows.add(item("Delete", "2 confirms", enabled = !p.adaptive) { confirmDeletePlaylist(p) })
        if (p.adaptive) rows.add(item("adaptive playlist", "edits refused — its rule manages the rows", enabled = false) {})
        menu(p.name, rows)
    }

    private fun openEditRowMenu(f: Frame, row: Row.Track) {
        val p = playlistOf(f) ?: return
        val ts = f.tracks ?: return
        val i = row.pos - 1
        fun set(newList: List<TrackRef>) = runOp("saving") { library.setPlaylistTracks(p.id, newList.map { it.id }); f.tracks = newList; f.rowsCache = null; "saved" }
        menu(row.t.title, listOf(
            item("Play now") { player.playQueue(listOf(row.t), 0, Mode.QUEUE, row.t.title) },
            item("Move up", enabled = i > 0) { set(ts.toMutableList().apply { val x = removeAt(i); add(i - 1, x) }) },
            item("Move down", enabled = i < ts.size - 1) { set(ts.toMutableList().apply { val x = removeAt(i); add(i + 1, x) }) },
            item("Remove from playlist") { set(ts.filterIndexed { k, _ -> k != i }) },
        ))
    }

    private fun openAddToPlaylist(tracks: List<TrackRef>) {
        val pls = cat.playlists.filter { !it.adaptive }
        val rows = ArrayList<Pair<MenuSurface.Item, () -> Unit>>()
        rows.add(item("New playlist", "keyboard") { openSaveAs(tracks) })
        for (p in pls) rows.add(item(p.name, "${p.count}") {
            runOp("adding") {
                val have = library.playlistTracks(p.id).map { it.id }
                library.setPlaylistTracks(p.id, have + tracks.map { it.id }.filter { it !in have })
                "added ${tracks.size} to ${p.name}"
            }
        })
        menu("add to playlist", rows)
    }

    private fun confirmDeletePlaylist(p: Playlist) = ask(Confirm("Delete the playlist?",
        "'${p.name}' and its ${p.count} rows go. The tracks stay in the library.", "Delete", double = true)) {
        runOp("deleting", then = {
            if (top.kind == Kind.PLAYLIST && top.key == "${p.id}") back()     // on the loop, never from the IO thread
        }) { library.deletePlaylist(p.id); "deleted ${p.name}" }
    }

    private fun openRename(p: Playlist) {
        val opened = services?.openKeyboard(KeyboardSurface.Spec(title = "rename playlist", initial = p.name,
            onCommit = { n -> if (n.isBlank()) setNotice("empty name") else runOp("renaming") { library.renamePlaylist(p.id, n.trim()); "renamed to ${n.trim()}" } }),
            owner = this) == true
        if (!opened) setNotice("the keyboard is not available here")
    }

    /** Save the queue (or [tracks]) under a typed name; an existing name is asked twice (§8.1). */
    private fun openSaveAs(tracks: List<TrackRef>? = null) {
        val set = tracks ?: st.queue.map { it.track }
        if (set.isEmpty()) { setNotice("nothing to save"); return }
        val opened = services?.openKeyboard(KeyboardSurface.Spec(title = "playlist name", initial = nameDraft,
            onCommit = { n ->
                nameDraft = ""
                val name = n.trim()
                if (name.isEmpty()) { setNotice("empty name"); return@Spec }
                val existing = cat.playlists.firstOrNull { it.name.equals(name, true) }
                if (existing == null) runOp("saving") { library.savePlaylist(name, set.map { it.id }, false); savedNotice(name) }
                else if (existing.adaptive) setNotice("'$name' is adaptive — pick another name")
                else confirmSaveOver(existing, name, set)
            }, onCancel = { d -> nameDraft = d }), owner = this) == true
        if (!opened) setNotice("the keyboard is not available here")
    }

    private fun savedNotice(name: String): String {
        if (notifyPlaylist) services?.notifyInternal("music", "playlist saved · ${dn(name, fBody)}", appId = id, thread = "playlist")
        return "saved $name"
    }

    /** [set] over [p]'s rows; [name] is the line that named it: the library overwrites by NAME, and one gone by then is made anew. */
    private fun confirmSaveOver(p: Playlist, name: String, set: List<TrackRef>) = ask(Confirm("Replace the playlist?",
        "'${p.name}' exists: its ${p.count} rows go, and ${set.size} tracks take their place.", "Replace", double = true)) {
        runOp("saving") { library.savePlaylist(name, set.map { it.id }, true); savedNotice(name) }
    }

    // ---------------------------------------------------------------- ask / search / youtube (the keyboard)
    private fun openAsk() {
        val opened = services?.openKeyboard(KeyboardSurface.Spec(title = "ask for music", initial = askDraft,
            onCommit = { q -> askDraft = ""; if (q.isBlank()) setNotice("empty ask") else runAsk(q.trim()) },
            onCancel = { d -> askDraft = d }), owner = this) == true
        if (!opened) setNotice("the keyboard is not available here — type on the phone strip")
    }

    /** The three lanes: the honest which-lane line rides the title, then the queue plays. */
    private fun runAsk(q: String) {
        if (opBusy) { setNotice("busy — one operation at a time"); return }
        opBusy = true
        services?.setOperation("asking")
        bg.launch(io) {
            val r = try { Result.success(library.ask(q)) } catch (e: Exception) { Log.e("music", "ask '$q' failed", e); Result.failure(e) }
            onShell {
                opBusy = false
                services?.setOperation("idle")
                r.onSuccess { rq ->
                    if (rq.tracks.isEmpty()) setNotice(dn(rq.detail.ifEmpty { "no library match — try Search, then YouTube" }, fSmall))
                    else {
                        setNotice(dn("${rq.lane}: ${rq.tracks.size} · ${rq.label}", fSmall))
                        player.playQueue(rq.tracks, 0, if (rq.lane == "album" || rq.lane == "playlist") Mode.QUEUE else defaultMode, rq.label)
                        Log.i("music", "ask \"$q\": ${rq.detail}")
                    }
                }.onFailure { e -> failed("asking", e) }
                render()
            }
        }
    }

    private fun openSearch() {
        val opened = services?.openKeyboard(KeyboardSurface.Spec(title = "search the library", initial = searchDraft,
            onCommit = { q -> searchDraft = ""; if (q.isBlank()) setNotice("empty search") else push(Frame(Kind.RESULTS, q.trim())) },
            onCancel = { d -> searchDraft = d }), owner = this) == true
        if (!opened) setNotice("the keyboard is not available here")
    }

    private fun openYtSearch(initial: String = ytDraft) {
        val opened = services?.openKeyboard(KeyboardSurface.Spec(title = "search youtube", initial = initial,
            onCommit = { q -> ytDraft = ""; if (q.isBlank()) setNotice("empty search") else push(Frame(Kind.YT, q.trim())) },
            onCancel = { d -> ytDraft = d }), owner = this) == true
        if (!opened) setNotice("the keyboard is not available here")
    }

    /** A grab is an outbound act: it stages a confirm (never the first hit unasked — verdict 7). */
    private fun confirmGrab(r: YtResult) = ask(Confirm("Grab from YouTube?",
        "'${r.title}'\n${r.channel} · ${Fmt.mmss(r.durS * 1000L)}\nThe PC downloads it into the library.", "Grab and add")) {
        val job = java.util.concurrent.atomic.AtomicReference("")
        runOp("grabbing", then = {
            val j = job.get()
            if (j.isNotEmpty() && !ytJobs.containsKey(j)) ytJobs[j] = YtJob(j, r.title, "queued")   // the loop owns the map
        }) { job.set(library.ytGrab(r.id)); "grab started · ${r.title}" }
    }

    // ---------------------------------------------------------------- one op at a time
    /** [op] runs off-loop and returns the notice; [then] runs ON THE LOOP after
     *  a success — the only place a completion may touch window state. */
    private fun runOp(verb: String, then: (() -> Unit)? = null, op: () -> String?) {
        if (opBusy) { setNotice("busy — one operation at a time"); return }
        opBusy = true
        services?.setOperation(verb)
        bg.launch(io) {
            val r = try { Result.success(op()) } catch (e: Exception) { Log.e("music", "$verb failed", e); Result.failure(e) }
            onShell {
                opBusy = false
                services?.setOperation("idle")
                r.onSuccess { msg ->
                    if (msg != null) setNotice(dn(msg, fSmall))
                    invalidateRows()
                    try { then?.invoke() } catch (e: Exception) { Log.e("music", "$verb completion failed", e); failed(verb, e) }
                    if (top.kind == Kind.PLAYLIST && top.tracks == null) load(top)
                }.onFailure { e -> failed(verb, e) }
                render()
            }
        }
    }

    /** P4aF (D110 item 3): a failed act is said in the title line and in an answer notice, which is seen under a later box and
     *  whatever the settings say (as Files' and Torrents' `runOp`). */
    private fun failed(verb: String, e: Throwable) {
        val why = dn(e.message ?: "$verb failed", fSmall)
        setNotice(why)
        services?.notifyInternal("music", "$verb failed: $why", answer = true)
    }

    // ================================================================ lyrics (§3.7 — the scheduler runs from the player's real position)
    /** A synced line is shown now: the Lyrics level, Music Mode and (stage W, MUS-spec §1 point 8) Now Playing — each loads the
     *  track's lyrics, and each has its line moved on at its stamp, a pause's end included. */
    private fun lyricsFront(): Boolean = top.kind == Kind.LYRICS || exclusive || (active && top.kind == Kind.NOWPLAYING)

    private fun demandLyrics() {
        if (!active && !exclusive) return
        val tid = st.track?.id ?: return
        if (lyricsFor != tid && lyricsState != "loading") loadLyrics()
    }

    private fun loadLyrics() {
        val t = st.track ?: run { lyricsFor = -1; lyricsParsed = null; lyricsPlain = null; lyricsState = "none"; return }
        if (lyricsFor == t.id && lyricsState != "" && lyricsState != "loading") return
        val seq = ++lyricsSeq
        lyricsFor = t.id
        lyricsState = "loading"
        lyricsParsed = null; lyricsPlain = null; lyricsPlainPage = 0; lyricsLineShown = -2
        bg.launch(io) {
            val r = try { Result.success(library.lyrics(t.id)) } catch (e: Exception) { Log.w("music", "lyrics for ${t.id}: ${e.message}"); Result.failure(e) }
            onShell {
                if (seq != lyricsSeq) return@onShell
                r.onSuccess { ly ->
                    when {
                        ly == null || !ly.found -> lyricsState = "none"
                        !ly.synced.isNullOrBlank() -> {
                            val p = LyricsSync.parse(ly.synced!!)
                            if (p.isEmpty) { lyricsPlain = ly.synced!!.split('\n'); lyricsState = "plain" }
                            else { lyricsParsed = p; lyricsState = "synced" }
                        }
                        else -> { lyricsPlain = (ly.plain ?: "").split('\n'); lyricsState = "plain" }
                    }
                }.onFailure { e -> lyricsState = "failed: ${e.message}" }
                if (lyricsFront()) { render(); scheduleLyricFlush() }
            }
        }
    }

    /** How far ahead of its stamp a line's repaint goes: the link's own estimate for the bytes it sends (stage W, D11 (7);
     *  an estimate that moves between the arm and the paint arms the rest of the way again). */
    private fun lyricLeadMs(): Long { val b = if (exclusive) MM_LYRIC_BYTES else LYRIC_BYTES; return services?.flushMs(b) ?: LYRIC_DISPLAY_MS }

    /** Arm the next line's repaint AHEAD of its stamp ([lyricLeadMs]);
     *  generation-stamped, one arm at a time. [painted] (stage WF): from a flush's own callback, whose paint already shows the line
     *  heard a lead from now — the next is asked from that place, or it would be armed at 0 ms again through the whole lead. */
    private fun scheduleLyricFlush(painted: Boolean = false) {
        val p = lyricsParsed ?: return
        if (st.play != PlayState.PLAYING) return
        val gen = ++lyricsGen
        val lead = lyricLeadMs(); val off = lyricsOffset().toLong()
        val delay = (if (painted) LyricsSync.nextFlushDelay(p.lines, player.positionMs() + lead, off, 0) else LyricsSync.nextFlushDelay(p.lines, player.positionMs(), off, lead)) ?: return
        bg.launch {
            delay(delay)
            onShell {
                if (gen != lyricsGen) return@onShell
                if (lyricsFront()) render()
                if (st.play == PlayState.PLAYING) scheduleLyricFlush(painted = true)
            }
        }
    }

    /** The line to show NOW: the one heard when the pixels land — the same
     *  display lead the scheduler arms with, so a flush fired early paints
     *  the NEW line instead of the old one and re-arming again (review
     *  2026-09-02: the early render used to spin until the stamp passed). */
    private fun currentLyricLine(): Int {
        val p = lyricsParsed ?: return -1
        return LyricsSync.lineAt(p.lines, LyricsSync.heardPos(player.positionMs() + lyricLeadMs(), lyricsOffset().toLong()))
    }

    private fun paintLyrics(g: Gray8, r: Rect) {
        g.fillRect(r, Level.BG)
        val lh = lineH(fLyric)
        val lhDim = lineH(fLyricDim)
        val x = r.x + 16
        val w = r.w - 32 - 12
        val t = st.track
        when {
            t == null -> Draw.fit(g, tx, x, r.y + 16, "nothing playing", Level.DIM, fBody, w)
            lyricsState == "loading" -> Draw.fit(g, tx, x, r.y + 16, "looking up lyrics", Level.DIM, fBody, w)
            lyricsState == "none" -> {
                Draw.fit(g, tx, x, r.y + 16, "no lyrics for this track", Level.DIM, fBody, w)
                Draw.fit(g, tx, x, r.y + 16 + lhDim, "tap: search lyrics", Level.DIM, fSmall, w)
            }
            lyricsState.startsWith("failed") -> Draw.fit(g, tx, x, r.y + 16, dn(lyricsState, fBody), Level.DIM, fBody, w)
            lyricsState == "plain" -> {
                // pages are made of WRAPPED lines that fit this canvas: every line is reachable (NO TRUNCATION)
                val wrapped = plainWrapped(w, fLyricDim)
                val per = maxOf(1, (r.h - 40) / lhDim)
                lyricsPlainPages = maxOf(1, (wrapped.size + per - 1) / per)
                lyricsPlainPage = lyricsPlainPage.coerceIn(0, lyricsPlainPages - 1)
                var y = r.y + 12
                for (wl in wrapped.drop(lyricsPlainPage * per).take(per)) {
                    tx.draw(g, x / 4 * 4, y / 2 * 2, wl, fLyricDim, Level.BODY); y += lhDim
                }
                Draw.right(g, tx, r.right - 20, r.bottom - 22, "page ${lyricsPlainPage + 1}/$lyricsPlainPages · scroll", Level.DIM, fSmall)
            }
            else -> {
                val p = lyricsParsed ?: return
                val cur = currentLyricLine()
                lyricsLineShown = cur
                val slots = maxOf(3, (r.h - 24) / lhDim)
                val before = if (slots >= 5) 2 else 1
                val range = LyricsSync.window(p.lines, maxOf(0, cur), before, slots)
                var y = r.y + 12
                for (i in range) {
                    val l = p.lines[i]
                    val isCur = i == cur
                    val f = if (isCur) fLyric else fLyricDim
                    val lv = when { isCur -> Level.HEAD; i < cur -> Level.DIM; else -> Level.BODY }
                    val wrapped = Wrap.wrap(dn(l.text.ifEmpty { "…" }.let { if (it == "…") "-" else it }, f), f, tx, w)
                    for (wl in wrapped) {
                        if (y + (if (isCur) lh else lhDim) > r.bottom - 8) break
                        tx.draw(g, x / 4 * 4, y / 2 * 2, wl, f, lv); y += if (isCur) lh else lhDim
                    }
                }
                val off = lyricsOffset()
                Draw.right(g, tx, r.right - 20, r.bottom - 22,
                    (if (cur < 0) "before the first line" else "${cur + 1}/${p.lines.size}") + (if (off != 0) " · offset ${if (off > 0) "+" else ""}$off ms" else ""), Level.DIM, fSmall)
            }
        }
    }

    /** The plain text wrapped for [width] (cached per text + width + font). */
    private fun plainWrapped(width: Int, f: FontSpec): List<String> {
        val raw = lyricsPlain ?: return emptyList()
        val key = listOf(lyricsFor, width, f, raw.size)
        if (plainWrapKey != key) {
            plainWrapped = raw.flatMap { line -> if (line.isBlank()) listOf("") else Wrap.wrap(dn(line, f), f, tx, width) }
            plainWrapKey = key
        }
        return plainWrapped
    }

    /** Scroll on the lyrics: a synced track nudges the per-output offset by
     *  ±50 ms (calibration, remembered per device); plain pages turn. */
    private fun nudgeLyrics(delta: Int) {
        if (lyricsState == "plain") {
            lyricsPlainPage = (lyricsPlainPage + delta).coerceIn(0, maxOf(0, lyricsPlainPages - 1))
            render(); return
        }
        if (lyricsParsed == null) return
        val k = outputKey()
        val v = (lyricsOffset() + delta * 50).coerceIn(-2000, 2000)
        setOffset(k, v)
        setNotice("lyrics offset ${if (v > 0) "+" else ""}$v ms · ${dn(k.substringAfter('/').removePrefix("offset."), fSmall)}")
        scheduleLyricFlush()
        render()
    }

    private fun openLyricsMenu() {
        val t = st.track ?: run { setNotice("nothing playing"); return }
        menu("lyrics", listOf(
            item("Search lyrics", "keyboard") { openLyricsSearch(t) },
            item("Reset offset", "${lyricsOffset()} ms") { setOffset(outputKey(), 0); scheduleLyricFlush(); render() },
            item("Reload") { lyricsFor = -1; loadLyrics() },
            item("Track info") { push(Frame(Kind.INFO, "${t.id}")) },
        ))
    }

    private fun openLyricsSearch(t: TrackRef) {
        val opened = services?.openKeyboard(KeyboardSurface.Spec(title = "search lyrics", initial = lyricsDraft.ifEmpty { Fmt.titleArtist(t) },
            onCommit = { q ->
                lyricsDraft = ""
                if (q.isBlank()) { setNotice("empty search"); return@Spec }
                if (opBusy) { setNotice("busy"); return@Spec }
                opBusy = true
                services?.setOperation("lyrics")
                bg.launch(io) {
                    val r = try { Result.success(library.searchLyrics(t.id, q.trim())) } catch (e: Exception) { Result.failure(e) }
                    onShell {
                        opBusy = false
                        services?.setOperation("idle")
                        r.onSuccess { cands ->
                            if (cands.isEmpty()) { setNotice("no lyrics found"); return@onSuccess }
                            val rows = cands.map { c -> item(c.label.ifEmpty { c.source }, if (c.synced != null) "synced" else "plain") {
                                runOp("saving lyrics") { library.setLyrics(t.id, c); lyricsFor = -1; loadLyrics(); "lyrics: ${c.source}" }
                            } }
                            val shown = services?.openMenu(MenuSurface.Spec("lyrics found", rows.map { it.first }, onCommit = { i -> rows.getOrNull(i)?.second?.invoke() }), owner = this@MusicGlasses) == true
                            if (!shown) setNotice("${cands.size} candidates — open Lyrics again")
                        }.onFailure { e -> setNotice(dn(e.message ?: "search failed", fSmall)) }
                    }
                }
            }, onCancel = { d -> lyricsDraft = d }), owner = this) == true
        if (!opened) setNotice("the keyboard is not available here")
    }

    // ================================================================ volume (canvas: scroll adjusts live, tap keeps)
    /**
     * NOW PLAYING — the window's root since 2026-09-03 (Adam: "the main screen
     * should be a useful, really nice looking Now Playing screen … what is
     * playing and where in the song it is and what the volume level is at").
     * The queue moved to a menu level.
     *
     * One canvas, five bands, all on the 4x2 grid, laid out from the top so a
     * shorter height (the §12 ladder) drops the tail rather than the head:
     *
     *   art + title + artist/album + badges     (the identity)
     *   ▶  1:23 ████████░░░░░░  4:56            (where in the song)
     *   vol ██████░░░░  42%      4/55 · Shuffle (the level, and the queue)
     *   the current lyric line, dim             (only when it fits and exists)
     *
     * Ink stays list-class (~15 %): the art is the only dense element and it
     * is capped at 96 px. Scroll adjusts the volume live; tap opens the menu.
     */
    private fun paintNowPlaying(g: Gray8, r: Rect) {
        g.fillRect(r, Level.BG)
        npBar = null                                          // stage L: set again where the bar is painted as a lane
        npLine = null                                         // stage W: and the lyric line
        val e = st.entry
        if (e == null) {
            // `entry` is queue[index], so this is reached ONLY with an empty
            // queue — a STOPPED player with rows still paints the full surface
            // (with the stop glyph), which is the more useful screen
            val msg = "nothing queued"
            val mw = tx.measure(msg, fBig)
            val y0 = Geometry.snapY(r.y + r.h / 3)
            tx.draw(g, Geometry.snapX(r.x + (r.w - mw) / 2), y0, msg, fBig, Level.HEAD)
            val sub = "tap for Ask or Browse"
            // below the big line's MEASURED ink (review §29, the live walk):
            // 48 at 100 %, lower as the app face grows — at 130 % the caption
            // sat inside the descenders of "nothing queued"
            Draw.fit(g, tx, Geometry.snapX(r.x + (r.w - tx.measure(sub, fSmall)) / 2),
                Draw.lineBelow(tx, fBig, y0, y0 + 48), sub, Level.DIM, fSmall, r.w - 32)
            return
        }
        val t = e.track
        // record the size for demandArt (which runs from view(), on the loop);
        // a paint NEVER launches work of its own — the L1 class
        val artPx = when { r.h >= 380 -> 160; r.h >= 300 -> 120; else -> 88 }
        npArtPx = artPx
        val x = Geometry.snapX(r.x + 16)
        val right = r.right - 16
        // TOP-aligned, always: Adam's fit loses the BOTTOM of the panel
        // (§12 sizes), so the identity sits high and the tail is what a
        // shorter height drops
        var y = Geometry.snapY(r.y + 12)

        // ---- identity: art, and the title block centred against it
        val art = artCache[t.id * 1000 + artPx]
        if (art != null) g.blit(art, Rect(0, 0, art.w, art.h), x, y)
        else IconPaint.draw(g, services?.icons(), IconNames.forKind(IconKind.MUSIC), x, y, artPx, IconKind.MUSIC, Level.DIM)
        val tx0 = Geometry.snapX(x + artPx + 20)
        val tw = right - tx0
        val fTitle = if (artPx >= 160) fBig else fHead
        val titleH = lineH(fTitle)
        val block = titleH + lineH(fBody) + (if (artPx >= 120) lineH(fSmall) else 0)
        var ty = Geometry.snapY(y + ((artPx - block) / 2).coerceAtLeast(0))
        Draw.fit(g, tx, tx0, ty, dn(t.title, fTitle), Level.HEAD, fTitle, tw)
        ty = Geometry.snapY(ty + titleH + 4)
        Draw.fit(g, tx, tx0, ty, dn(Fmt.artistAlbum(t).ifEmpty { "—" }, fBody), Level.BODY, fBody, tw)
        if (artPx >= 120) {
            ty = Geometry.snapY(ty + lineH(fBody) + 4)
            val badges = listOfNotNull(
                linkBadge().takeIf { it.isNotEmpty() },
                "boost +${st.boost}%".takeIf { st.boost > 100 },
                "sleep ${st.sleep.label(clock())}".takeIf { st.sleep.kind != Sleep.Kind.OFF },
            ).joinToString("  ·  ")
            if (badges.isNotEmpty()) Draw.fit(g, tx, tx0, ty, badges, Level.DIM, fSmall, tw)
        }
        y = Geometry.snapY(y + artPx + 28)

        // ---- where in the song: elapsed · bar · total, full width
        val dur = st.durMs.takeIf { it > 0 } ?: t.durMs.toLong()
        val held = lanesOn()
        val pos = (if (held) shownPos() else player.positionMs()).coerceIn(0, maxOf(0, dur))
        stateGlyph(g, x, y + 4, Level.MID)
        val posS = Fmt.mmss(pos)
        val durS = Fmt.mmss(dur)
        tx.draw(g, Geometry.snapX(x + 24), Geometry.snapY(y), posS, fSmall, Level.BODY)
        Draw.right(g, tx, right, y, durS, Level.DIM, fSmall)
        // stage L: with held lanes the bar's place does not follow the elapsed digits' width (a moving bar is a new lane
        // every second): the widest the digits get for this song is kept for them
        val barX = Geometry.snapX(x + 24 + (if (held) digitsReserve(durS) else tx.measure(posS, fSmall)) + 14)
        val barW = Geometry.snapX(right - tx.measure(durS, fSmall) - 14 - barX)
        if (barW > 60 && held) {
            val bar = Rect(barX, Geometry.snapY(y + 6), barW, 10)
            npBar = bar
            barZero = clock() - player.positionMs()
            MusicMotion.paintBar(g, bar, MusicMotion.litPx(barW, pos, dur), Level.of(NP_BAR_LIT), Level.of(BAR_UNLIT))
        } else if (barW > 60) Icons.blocks(g, barX, Geometry.snapY(y + 6), barW, 10,
            if (dur > 0) pos.toDouble() / dur else 0.0, n = barW / 12, level = Level.of(8))
        y = Geometry.snapY(y + 40)

        // ---- the level, and where we are in the queue
        val quiet = st.volume <= PlayerCore.QUIET_PCT
        val volLv = if (quiet) Level.HOT else Level.BODY
        tx.draw(g, x, Geometry.snapY(y), "vol", fSmall, Level.DIM)
        val vX = Geometry.snapX(x + 40)
        val vW = if (r.w >= 500) 240 else 160
        // the 8 % session (2026-09-02): a level this low is HOT, not dim — the
        // one number whose absence made a working player look broken
        Icons.blocks(g, vX, Geometry.snapY(y + 6), vW, 10, st.volume / 100.0, n = 10, level = if (quiet) Level.HOT else Level.of(8))
        val volEnd = Geometry.snapX(vX + vW + 14) + tx.measure("${st.volume}%", fSmall)
        tx.draw(g, Geometry.snapX(vX + vW + 14), Geometry.snapY(y), "${st.volume}%", fSmall, volLv)
        val qPos = if (st.queue.isEmpty()) st.mode.label else "${st.index + 1} of ${st.queue.size}  ·  ${st.mode.label}"
        // BOUNDED: an unbounded right-align walks LEFT over the level readout
        // with a long mode label and a big queue (the F2 class, review 2026-09-03)
        val qMax = right - (volEnd + 16)
        if (tx.measure(qPos, fSmall) <= qMax) Draw.right(g, tx, right, y, qPos, Level.DIM, fSmall)
        else Draw.fit(g, tx, Geometry.snapX(volEnd + 16), y, qPos, Level.DIM, fSmall, qMax)
        y = Geometry.snapY(y + 40)

        // ---- the current lyric line, when there is one and it fits
        if (y + lineH(fLyric) <= r.bottom - 8) {
            paintNpLine(g, x, y, nowPlayingLine(), r.w - 32)
            if (wipeLook() && lyricsParsed != null && lyricsFor == t.id)
                npLine = Rect(x, y, Geometry.snapX(r.w - 32 + Geometry.X_STEP - 1), lineH(fLyric)) to r.w - 32
        }
    }

    /** The art size Now Playing draws at, learned from the last paint — one
     *  field, so the painter and the demand cannot disagree and leave the icon
     *  fallback up forever. Seeded at the size the SHIPPED global height (480)
     *  wants, so the common case demands the right art on the first pass; a
     *  shorter height costs one wasted fetch and one frame of the fallback,
     *  then the demand lands. */
    private var npArtPx = 160
    private fun nowPlayingArtPx(): Int = npArtPx

    /** The synced lyric line for the position (−1: none) — only from lyrics
     *  ALREADY loaded for this track (a paint never fetches: the L1 class;
     *  [view] asks for them). */
    private fun nowPlayingLine(): Int = if (lyricsFor != (st.track?.id ?: -1)) -1 else currentLyricLine()

    /** Now Playing's lyric line [i] at (x, y), [w] wide: its words, nothing where it has none. */
    private fun paintNpLine(g: Gray8, x: Int, y: Int, i: Int, w: Int) {
        val line = lyricsParsed?.lines?.getOrNull(i)?.text ?: ""
        if (line.isNotEmpty()) Draw.fit(g, tx, x, y, dn(line, fLyric), Level.MID, fLyric, w)
    }

    private fun paintVolume(g: Gray8, r: Rect) {
        g.fillRect(r, Level.BG)
        val cx = r.x + r.w / 2
        val label = "${st.volume}%"
        val lw = tx.measure(label, fBig)
        tx.draw(g, Geometry.snapX(cx - lw / 2), Geometry.snapY(r.y + r.h / 2 - 40), label, fBig, Level.HEAD)
        Icons.blocks(g, Geometry.snapX(cx - 160), Geometry.snapY(r.y + r.h / 2 + 8), 320, 10, st.volume / 100.0, n = 20, level = Level.of(7))
        val sub = listOf("scroll adjusts · tap keeps", if (st.boost > 100) "boost +${st.boost}%" else "", if (!st.holdVolume) "hold my volume off" else "").filter { it.isNotEmpty() }.joinToString(" · ")
        Draw.fit(g, tx, Geometry.snapX(cx - 160), r.y + r.h / 2 + 28, sub, Level.DIM, fSmall, 320)
    }

    // ================================================================ Music Mode (§8.3)
    private fun enterMusicMode(): Boolean {
        val ok = services?.enterExclusive(this) == true
        if (!ok) setNotice("Music Mode is not available on this host")
        return ok
    }


    // ================================================================ Music Mode — the exclusive surfaces (§8.3)
    private class MmLayout(val safe: Rect, val card: Rect?, val artPx: Int, val lyrics: Rect?, val lyricLines: Int,
        val viz: Rect?, val peek: Rect?, val clock: Rect?, val link: Rect?)

    private var mmLayoutCache: MmLayout? = null
    /** Everything the layout is derived from besides the safe rect: the
     *  surfaces that are on, the visualizer choice, and the lyric line box
     *  (which moves with the font). Keyed rather than cleared by hand — a
     *  Settings change from the record changes any of them while Music Mode is
     *  ON, and a stale layout then paints lyric lines past the rect it
     *  reports as damaged (review 2026-09-02). */
    private var mmLayoutKey: Any? = null
    /** Stage L2X: the layout the last exclusive paint drew; a new one is painted whole ([paintExclusive]). */
    private var mmPainted: MmLayout? = null
    private var mmCardKey: Any? = null
    private var mmLyricsKey: Any? = null
    private var mmClockKey: Any? = null
    private var mmPeekKey: Any? = null
    private var mmLinkKey: Any? = null
    private var mmVizDue = false
    private var mmVizGen = 0
    private val vizCache = HashMap<Int, VizData?>()
    private val vizPending = HashSet<Int>()

    /** Per height (§8.3): the card on top (large art at 416/480), the clock
     *  + PC link in its top-right, the visualizer strip at the bottom, the
     *  queue peek above it, the lyrics taking the rest in whole lines. Every
     *  rect sits on the 4×2 grid. */
    private fun mmLayout(safe: Rect): MmLayout {
        val on = mmSurfaces().toSet()
        val lh = lineH(fLyric)
        val key = listOf(safe, on, vizName, lh)
        mmLayoutCache?.let { if (mmLayoutKey == key) return it }
        mmLayoutKey = key
        val big = safe.h >= 416
        val x = Geometry.snapX(safe.x + 16)
        val w = Geometry.snapX(safe.w - 32)
        var y = Geometry.snapY(safe.y + 8)
        var bottom = Geometry.snapY(safe.bottom - 8)
        val clock = if ("clock" in on) Rect(Geometry.snapX(safe.right - 16 - 112), y, 112, 34) else null
        // the badge's band is its own MEASURED ink plus the 2 px it is drawn
        // at: a 20 px rect under a 20 px ink put two rows outside the damaged
        // area (review 2026-09-05, the same class as the card's bottom row)
        val linkH = Geometry.snapY(ink(fSmall) + 4)
        val link = if ("link" in on) Rect(Geometry.snapX(safe.right - 16 - 160), Geometry.snapY(y + (if (clock != null) 38 else 0)), 160, linkH) else null
        val artPx = if (big) 120 else 56
        val card = if ("card" in on) {
            // 🔴 MEASURED, not guessed (review 2026-09-05). The small card was
            // 72/88 px and its bottom row is drawn to INK: at 288 and 352 the
            // row's descenders landed 4 px past the card — outside the rect
            // `paintExclusive` reports as damaged, so `composed` held ink the
            // glass never got and the next keyframe produced it out of
            // nowhere. The height now holds exactly what it draws.
            val h = if (big) 136
            else Geometry.snapY(2 + ink(fHead) + 3 + ink(fBody) + 3 + ink(fSmall) + 2)
            Rect(x, y, w, h).also { y += h + 8 }
        } else {
            if (clock != null || link != null) y += 64
            null
        }
        val viz = if ("viz" in on && vizName != "Off") {
            val h = if (big) 64 else 48
            Rect(x, Geometry.snapY(bottom - h), w, h).also { bottom -= h + 8 }
        } else null
        // MEASURED rows, not two guessed 20 px steps: at 44 px the second
        // row's ink ran 3 px into the first row's and one row past the band,
        // into the gap above the visualizer where nothing damages it again.
        // 288 shows ONE row — the same "extra height buys information
        // density" ladder §8.3 applies everywhere else, and buying the second
        // row there would cost a lyric line instead.
        val peekPitch = ink(fBody) + 1
        val peekRows = if (safe.h >= 352) 2 else 1
        val peekH = Geometry.snapY(peekRows * peekPitch + 2)
        val peek = if ("peek" in on && bottom - y >= 100) Rect(x, Geometry.snapY(bottom - peekH), w, peekH).also { bottom -= peekH + 8 } else null
        val lyricLines = if ("lyrics" in on) ((bottom - y - 4) / lh).coerceIn(0, 9) else 0
        val lyrics = if (lyricLines >= 1) Rect(x, y, w, Geometry.snapY(lyricLines * lh + 4)) else null
        return MmLayout(safe, card, artPx, lyrics, lyricLines, viz, peek, clock, link).also { mmLayoutCache = it }
    }

    private fun mmClockText(): Pair<Int, Int> {
        val t = java.time.Instant.ofEpochMilli(clock()).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
        return t.hour to t.minute
    }

    /** Build C4 K5 (`FIRMWARE.md` §8.9; decisions D84 item 4): the beats of what Damage's own player plays, for Global
     *  Pulse — asked by the shell once a pump while the row is on, whichever window is in front. null: paused, another
     *  app's player (Spotify), no track, or the place stands still while it plays (the stream waits for data). */
    private fun beatsNow(): BeatsNow? {
        val stalled = beatStill.stalled(clock(), st.play == PlayState.PLAYING, player.positionMs())
        val t = st.track
        if (stalled || st.play != PlayState.PLAYING || st.backend == Backend.SPOTIFY || t == null) return null
        demandViz(forPulse = true)
        val off = lyricsOffset().toLong()
        return BeatsNow(listOf(st.entry?.qid, t.id), vizCache[t.id]?.beatsMs) { at -> MusicMotion.heardAt(at, clock(), player.positionMs(), true, off) }
    }
    private val beatStill = MusicMotion.StillPlace(SEEK_SLACK_MS)

    private fun demandViz(forPulse: Boolean = false) {
        if (!active && !exclusive && !forPulse) return
        val id = st.track?.id ?: return
        if (vizCache.containsKey(id) || id in vizPending) return
        vizPending.add(id)
        bg.launch(io) {
            val v = try { library.viz(id) } catch (e: Exception) { Log.w("music", "viz for $id: ${e.message}"); null }
            onShell {
                vizPending.remove(id)
                vizCache[id] = v
                if (vizCache.size > 8) vizCache.keys.take(2).forEach { vizCache.remove(it) }
                if (exclusive) { mmVizDue = true; render() }
            }
        }
    }

    override fun onExclusive(on: Boolean) {
        exclusive = on
        mmLayoutCache = null
        mmCardKey = null; mmLyricsKey = null; mmClockKey = null; mmPeekKey = null; mmLinkKey = null; mmTimeKey = null
        scheduleTimeTick()
        val gen = ++mmVizGen
        if (on) {
            player.setFocused(true)
            loadLyrics()
            scheduleLyricFlush()
            // the visualizer's frame ticks — a paced loop with a generation
            // stamp, running only while the mode is on and a track plays
            // stage L2X: started whatever the visualizer's choice — one set while the mode is up (from another surface) has its
            // frames; a tick while it is off posts nothing
            bg.launch {
                while (exclusive && gen == mmVizGen) {
                    delay((1000L / vizRate.coerceIn(1, 30)))
                    if (gen != mmVizGen) break
                    if (vizName == "Off" || !mmViz) continue
                    // KEYED (P7 item 3, OS-4; §72's rule, as the 1 Hz tick): a stop leaves `exclusive` and the
                    // generation as they were, and an unkeyed post queued 8 messages a second while the shell was down
                    // stage S: not while the strip's chain is open (Scope, Bars, Mirror bars, Meter, Pulse) — the glasses draw it; it repaints once a second (ruling 8)
                    onShell("vizframe") { if (exclusive && gen == mmVizGen && st.play == PlayState.PLAYING && !stripHeld()) { mmVizDue = true; render() } }
                }
            }
        } else {
            if (!active) player.setFocused(false)
        }
    }

    private fun exclusiveTick(posMs: Long) {
        // the card follows progress in 5 % steps; the lyrics have their own scheduler
        val dur = st.durMs.takeIf { it > 0 } ?: st.track?.durMs?.toLong() ?: 0L
        val bucket = if (dur > 0) (posMs * 20 / dur).toInt() else 0
        val key = mmCardKey as? List<*>
        if (key == null || key.getOrNull(2) != bucket) render()
    }

    private fun mmCardKeyNow(): List<Any?> {
        val dur = st.durMs.takeIf { it > 0 } ?: st.track?.durMs?.toLong() ?: 0L
        val pos = player.positionMs()
        // stage L: with held lanes no 5 % bucket — the card repaints on its own changes (and on the lanes' look changing)
        val bucket: Any = if (lanesOn()) "held" else if (dur > 0) (pos * 20 / dur).toInt() else 0
        return listOf(st.track?.id, st.play, bucket, st.boost, st.sleep.kind, st.backend, artCache.containsKey(mmArtKey()))
    }

    private fun mmArtKey(): Int = (st.track?.id ?: -1) * 1000 + (mmLayoutCache?.artPx ?: 56)

    // ================================================================ stage L: the bar as a held lane (MUSIC.md §14)
    /** The bars as the last paint drew them with held lanes (nominal, on the grid), and Music Mode's time line. */
    private var npBar: Rect? = null
    private var mmBar: Rect? = null
    private var mmTimes: Rect? = null
    /** Stage W: the current lyric line's row as the last paint drew it with the Wipe on (on the grid), and the width its words
     *  had (Now Playing's is the row's less the grid's step). Null: no synced line there. */
    private var npLine: Pair<Rect, Int>? = null
    private var mmLine: Pair<Rect, Int>? = null
    private var lineLane: MusicMotion.LineLane? = null
    private class MmTimes(val x: Int, val rowTop: Int, val w: Int, val big: Boolean)
    private var mmTimesGeo: MmTimes? = null
    private var mmTimeKey: Any? = null
    /** The song's zero on the phone's clock (now − the place) the lanes were keyed at: a seek or a correction that moves
     *  it by more than [SEEK_SLACK_MS] plans them again — the zero the bar was last painted at ([barZero]). */
    private var laneZero = Long.MIN_VALUE
    private var laneGen = 0
    /** The song's zero when the bar's truth was last painted with held lanes (Now Playing's paint, Music Mode's card or
     *  its bar alone). */
    private var barZero = Long.MIN_VALUE
    /** Stage S: the song's zero when Scope's strip was last painted as its lane's truth ([scopeTruth]), and the second of
     *  the song that paint showed (while the chain is open the strip repaints once a second, ruling 8). */
    private var stripZero = Long.MIN_VALUE
    private var mmVizSecond: Long? = null
    /** Stage SF2: Scope's lane was offered ([lanes]) since the strip was last painted with no chain open — a chain may
     *  have held it since, its picture in the truth as old as that paint (a seek's release paint, then a chain held
     *  until a pause inside the same second, with no once-a-second paint between). */
    private var stripLaned = false
    /** MUS-V1a: [lanes]' last answer held the visualizer's strip (Scope's or the bars' set). */
    private var stripInSet = false
    /** MUS-V1a: the bars' form the strip was last painted in as its truth — the count and the look; a new form is painted at once. */
    private var mmBarsForm: List<Any>? = null
    /** [lanes]' last answer was a spec: while the paint is behind the place an open chain is kept, and none is offered
     *  once there was none (after a pause or a stall). */
    private var lanesAnswered = false
    private val still = MusicMotion.StillPlace(SEEK_SLACK_MS)
    /** The time text's once-a-second repaint ([scheduleTimeTick]), by generation; [timeRunGen] is [timeGen] while a run is
     *  live (a stop, a level on top, a pause or the window leaving the front end it). */
    private var timeGen = 0
    private var timeRunGen = -1

    /** Held lanes run on this session: the bar is a continuous fill the glasses grow, the elapsed time its own repaint
     *  each second. Otherwise everything as below stage 5. */
    private fun lanesOn(): Boolean = services?.lanesInForce() == true

    /** Stage W: the glasses wipe the current lyric line (`Lyrics effect`), where Scope is not the set. */
    private fun wipeLook(): Boolean = lanesOn() && lyricsEffect == "Wipe" && !scopeTruth()

    /** The current line as the Wipe's lane — where the window painted it, its pictures the window's own paint — kept, with the
     *  records made so far, until something they follow moves (the lyrics, the row, the faces). Internal: MUS-V1b's pin sizes its
     *  case by the window's own pictures and asks [MusicMotion.chooseSet] of them. */
    internal fun lineLane(): MusicMotion.LineLane? {
        val (row, w) = (if (exclusive) mmLine else npLine) ?: return null
        val p = lyricsParsed ?: return null
        if (!wipeLook() || lyricsFor != st.track?.id) return null
        val mm = exclusive
        val key = listOf(lyricsFor, lyricsSeq, mm, row, w, styleTransform(fLyric), styleTransform(fLyricDim))
        lineLane?.takeIf { it.key == key }?.let { return it }
        return MusicMotion.LineLane(key, row, p.lines) { i ->
            Gray8(row.w, row.h).also { if (mm) paintMmLine(it, 0, 0, p.lines, i, true, Level.HEAD, w) else paintNpLine(it, 0, 0, i, w) }
        }.also { lineLane = it }
    }

    /** The place the time text and the window's own bar show: the song as heard when this paint's flush lands
     *  ([MusicMotion.heardAt], the one equation, [TIME_LEAD_MS] ahead — the phone path's floor). */
    private fun shownPos(): Long {
        val now = clock()
        return MusicMotion.heardAt(now + TIME_LEAD_MS, now, player.positionMs(), st.play == PlayState.PLAYING, lyricsOffset().toLong())
    }

    /** The widest the elapsed digits get for a song of [durS]'s form: zeros or eights in its places. */
    private fun digitsReserve(durS: String): Int =
        maxOf(tx.measure(durS.replace(Regex("[0-9]"), "0"), fSmall), tx.measure(durS.replace(Regex("[0-9]"), "8"), fSmall))

    override fun lanes(content: Rect): LaneSpec? = lanesNow().also {
        lanesAnswered = it != null
        stripInSet = it != null && mmLayoutCache?.viz?.let { v -> v in it.rects } == true
        if (stripInSet) stripLaned = true      // stage SF2: the strip is in the set (Scope's; MUS-V1a: the bars')
    }

    /** Music Mode's visualizer strip as the last layout placed it (MUS-V1b's pin: the case's strip). */
    internal val mmStrip: Rect? get() = mmLayoutCache?.viz

    private fun lanesNow(): LaneSpec? {
        val now = clock()
        val stalled = still.stalled(now, st.play == PlayState.PLAYING, player.positionMs())
        if (!lanesOn() || st.play != PlayState.PLAYING) return null
        // the time text's run, which ends itself where nothing restarts it (a level pushed over Now Playing and popped, a
        // wake, an app start before the lanes were in force): this hook is asked at every pump while Music is in front with
        // the lanes in force (the first review's finding 2)
        if (timeRunGen != timeGen) scheduleTimeTick()
        if (st.backend == Backend.SPOTIFY) return null
        val t = st.track ?: return null
        val dur = st.durMs.takeIf { it > 0 } ?: t.durMs.toLong()
        if (dur <= 0) return null
        // stage S: Scope is Music Mode's lane once its data is in hand. Stage L2 (MUS-spec §1 point 2): with the card shown its
        // bar is the set's second lane, in the same programs — they own the two lanes' bounding box (`FIRMWARE.md` §7.3) and
        // play first a pass-through track over it, so the lyrics, the peek and the time line between reach the panel at the
        // next step (`WindowLanes`). With the card off the strip is alone
        val strip = mmLayoutCache?.viz
        val scope = if (exclusive && strip != null && scopeTruth()) scopeData() else null
        val barsData = if (exclusive && strip != null && barsTruth()) barsData() else null
        val meterData = if (exclusive && strip != null && meterTruth()) scopeData() else null
        val pulseData = if (exclusive && strip != null && pulseTruth()) scopeData() else null
        val (bar, lit) = when {
            scope != null -> strip!! to 0
            exclusive -> mmBar to MM_BAR_LIT                   // null: the card is off (stage W: the lyric line may be the set alone)
            active && top.kind == Kind.NOWPLAYING && stack.size == 1 -> (npBar ?: return null) to NP_BAR_LIT
            else -> return null
        }
        // the second review's finding 3: the place stands while the song plays (a stall) — no lanes, so the chain ends once
        // and the bar stands; back when the place moves (a zero moving with the stall restarted it each pump)
        if (stalled) return null
        val off = lyricsOffset().toLong()
        // the set is `bar` and `lit`: Scope's strip or the card's bar, so the visualizer, Music Mode's switch for it and
        // Scope's data move the key only where they change the set (`MM-decisions.md`, stage S review pass 1, item 3)
        // stage L2: with Scope, the card's bar too (null: the card is off)
        val cardBar = if (scope != null) mmBar else null
        // stage W: the current lyric line beside the bar, or alone with the card off (with Scope the set is L2's) — while the line
        // heard now fits a stretch's area; one that does not is the phone's frames, and the bar goes on alone (D54 item 1)
        fun barLane() = bar?.let { MusicMotion.BarLane(it, lit, BAR_UNLIT, dur) }
        // MUS-V1a (D204 rulings 2, 3): Bars and Mirror bars are the glasses' own — the strip's bars in the set beside the card's bar
        // and the Wipe, their count fixed by what is shown (the Wipe in play, not whether its line fits: the bars never change
        // form inside a track because of fit)
        // MUS-V1b (D218 ruling 2): Meter the same way, its five tracks in every layout (its count never changes); MUS-V1c (D245
        // ruling 1): Pulse the same way, its two tracks
        val shown: MusicMotion.StripSet? = barsData?.let { MusicMotion.BarsSet(strip!!, it, MusicMotion.barsCount(bar != null, lineLane() != null), vizName == "Mirror bars") }
            ?: meterData?.let { MusicMotion.MeterSet(strip!!, it) }
            ?: pulseData?.let { MusicMotion.PulseSet(strip!!, it) }
        val at = MusicMotion.heardAt(now, now, player.positionMs(), true, off)
        // MUS-V1aF (D208): the line heard now, decided once a line ([MusicMotion.LineLane.needs]) — beside the strip in one set where
        // it fits that set; else on the Wipe's own set as without it, still wiped, and the strip is the phone's frames in the same
        // form for that line (out of the set, the frame loop paints it); a line no set holds is the phone's frames beside the strip's
        // own set (W's path, D54 item 1). At the next line that fits, the shared set again. MUS-V1b ruling 1: the one function
        // [MusicMotion.chooseSet] decides, as the rehearsal and the lane rig ask it
        val ll = lineLane()
        val choice = MusicMotion.chooseSet(ll, at, barLane(), shown)
        if (ll != null && !choice.line) ll.needs(at, barLane()).let { (i, bytes, room) ->
            services?.laneSay("lyric line ${i + 1} fits no area: $bytes B of its record and its table, $room B of room — the phone's frames show it") }
        if (ll != null && shown != null && choice.line && !choice.strip) ll.needs(at, barLane(), shown).let { (i, bytes, room) ->
            services?.laneSay("lyric line ${i + 1} misses the set beside the ${shown.what}: $bytes B of its record and the tables, $room B of room — the Wipe's own set plays it, the strip is the phone's frames for it") }
        val line = ll?.takeIf { choice.line }
        val bars = shown?.takeIf { choice.strip }
        if (bar == null && line == null && bars == null) return null
        fun keyNow() = listOf(st.entry?.qid, st.play, laneGen, st.output, exclusive, off, bar, lit, dur, cardBar, line?.key, bars?.key)
        // finding 1's class: the key moves with the zero the bar's truth was PAINTED at, so a chain that ends on it is written
        // from a truth that shows the new place — a seek reaches the player a message before the window hears of it, and a
        // pump can come between. Until the paint that move brings, an open chain goes on and none starts
        // Scope's truth is its strip, keyed on the zero the strip was painted at (none painted yet: no lane)
        val zero = if (scope != null || bars != null) stripZero else barZero
        if ((scope != null || bars != null) && zero == Long.MIN_VALUE) return null
        if (behind(zero)) return laneSpec?.takeIf { lanesAnswered && it.first == keyNow() }?.second
        if (laneZero == Long.MIN_VALUE || kotlin.math.abs(zero - laneZero) > SEEK_SLACK_MS) { laneZero = zero; laneGen++ }
        val key = keyNow()
        // asked at every pump: made again only when its key moved (the bar's record is a picture of its width)
        laneSpec?.takeIf { it.first == key }?.let { return it.second }
        val heard = { t1: Long -> MusicMotion.heardAt(t1, clock(), player.positionMs(), true, off) }
        return (if (scope != null) MusicMotion.scopeLanes(key, bar!!, scope, cardBar?.let { MusicMotion.BarLane(it, MM_BAR_LIT, BAR_UNLIT, dur) }, heard)
            else if (line != null) MusicMotion.wipeLanes(key, line, barLane(), { !behind(barZero) }, bars, heard)
            else if (bars != null) MusicMotion.stripLanes(key, bars, barLane(), heard)     // the bars', the meter's or Pulse's own set
            else MusicMotion.barLanes(key, bar!!, lit, BAR_UNLIT, dur, heard))
            .also { laneSpec = key to it }
    }
    private var laneSpec: Pair<List<Any?>, LaneSpec>? = null

    /**
     * With held lanes, the time text repaints once a second, each repaint asked [TIME_LEAD_MS] before the song's next
     * whole second so its flush lands as the second turns — paced on the loop by a generation (a stop, a pause, the
     * window leaving the front end the run), never a wait on a send. Started by a play-state change, an activation, Music
     * Mode's entry or exit, and [lanes] at any pump that finds none live.
     */
    private fun scheduleTimeTick() {
        val gen = ++timeGen
        if (!lanesOn() || st.play != PlayState.PLAYING || !(exclusive || (active && top.kind == Kind.NOWPLAYING))) return
        timeRunGen = gen
        val wait = (1000L - Math.floorMod(shownPos(), 1000L)).coerceIn(10L, 1000L)
        bg.launch {
            delay(wait)
            onShell("timetick") { if (gen == timeGen) { render(); scheduleTimeTick() } }
        }
    }

    /** Music Mode's time line alone (stage L): the card's own text in the rect [paintMmCard] gave it. */
    private fun paintMmTimes(g: Gray8) {
        val geo = mmTimesGeo ?: return
        val tr = mmTimes ?: return
        val dur = st.durMs.takeIf { it > 0 } ?: st.track?.durMs?.toLong() ?: 0L
        val times = "${Fmt.mmss(shownPos().coerceIn(0, maxOf(0, dur)))} / ${Fmt.mmss(dur)}"
        g.fillRect(tr, Level.BG)
        if (geo.big) Draw.fit(g, tx, geo.x, geo.rowTop, times, Level.DIM, fSmall, geo.w)
        else Draw.fit(g, tx, geo.x, geo.rowTop, dn((listOf(times) + mmRest()).joinToString(" · "), fSmall), Level.DIM, fSmall, geo.w)
    }

    /** Music Mode's bar alone at the place the time line shows (the rect [paintMmCard] gave it). */
    private fun paintMmBar(g: Gray8, bar: Rect) {
        val dur = st.durMs.takeIf { it > 0 } ?: st.track?.durMs?.toLong() ?: 0L
        barZero = clock() - player.positionMs()
        MusicMotion.paintBar(g, bar, MusicMotion.litPx(bar.w, shownPos().coerceIn(0, maxOf(0, dur)), dur), Level.of(MM_BAR_LIT), Level.of(BAR_UNLIT))
    }

    /** The song's zero has moved past the one the bar's truth was painted at ([barZero]): a seek, a correction, the end
     *  of a stall. */
    private fun barBehind(): Boolean = behind(barZero)
    /** ... past [zero], one a truth was painted at (the bar's, or Scope's strip's: [stripZero]). */
    private fun behind(zero: Long): Boolean = zero != Long.MIN_VALUE && kotlin.math.abs(clock() - player.positionMs() - zero) > SEEK_SLACK_MS

    /** Stage S: Music Mode paints Scope's strip as its lane's truth — held lanes in force, Scope chosen and on. */
    private fun scopeTruth(): Boolean = exclusive && vizName == "Scope" && mmViz && lanesOn()
    /** The playing track's RMS envelope, when it is in hand. */
    private fun scopeData(): VizData? = st.track?.id?.let { vizCache[it] }?.takeIf { it.rmsCount > 0 }
    /** MUS-V1a: Music Mode paints the bars' strip as its lane's truth — held lanes in force, Bars or Mirror bars chosen and on. */
    private fun barsTruth(): Boolean = exclusive && (vizName == "Bars" || vizName == "Mirror bars") && mmViz && lanesOn()
    /** The playing track's band frames, when they are in hand. */
    private fun barsData(): VizData? = st.track?.id?.let { vizCache[it] }?.takeIf { it.frameCount > 0 && it.bands > 0 }
    /** MUS-V1b: Music Mode paints the meter's strip as its lane's truth — held lanes in force, Meter chosen and on (its data is
     *  Scope's, the RMS envelope). */
    private fun meterTruth(): Boolean = exclusive && vizName == "Meter" && mmViz && lanesOn()
    /** MUS-V1c: Music Mode paints Pulse's strip as its lane's truth — held lanes in force, Pulse chosen and on (its data the RMS
     *  envelope with the beats). */
    private fun pulseTruth(): Boolean = exclusive && vizName == "Pulse" && mmViz && lanesOn()
    /** The strip's chain is open on the glasses (Scope's, the bars', the meter's or Pulse's): the strip is held, its truth painted
     *  once a second. */
    private fun stripHeld(): Boolean = (scopeTruth() || barsTruth() || meterTruth() || pulseTruth()) && stripInSet && services?.lanesHeld() == true

    override fun paintExclusive(g: Gray8, safe: Rect, full: Boolean): List<Rect> {
        val l = mmLayout(safe)
        // stage L2X: a part set while the mode is up (the card, the visualizer's choice, the lyrics, the peek, the clock, the
        // link: from another surface, the latest real input wins) moves the layout, and each part's key below follows its
        // content, not its rect — so on a new layout the picture is painted whole: no part left where it no longer is, every
        // part where it now is (the card's bar back in the lanes' set)
        val whole = full || l !== mmPainted
        mmPainted = l
        if (whole && !full) g.fillRect(safe, Level.BG)
        val out = ArrayList<Rect>()
        demandArtPx(l.artPx)
        if (l.viz != null) demandViz()
        if (l.lyrics != null) demandLyrics()
        // card
        val cardKey = mmCardKeyNow()
        val cardPainted = l.card != null && (whole || cardKey != mmCardKey)
        if (cardPainted) { mmCardKey = cardKey; paintMmCard(g, l); out.add(l.card!!) }
        // stage L: with held lanes the elapsed time repaints alone, in its own rect sized from the face's measured ink, once a
        // second (the glasses grow the bar); below stage 5 it rides the card's 5 % bucket as before. The bar's truth repaints
        // with it, and as soon as the song's zero has moved past the one it was painted at (the second review's finding 1):
        // a chain's end writes the lane's cells from this truth, so it holds the place now, not the card's last paint. While
        // a chain is open the compositor holds those cells, so no byte goes (RIGHT's shadow under the lane stays the chain's
        // start: MusicLaneShellTest)
        if (l.card == null) { mmBar = null; mmTimes = null; mmTimesGeo = null }
        val timeKey = if (lanesOn() && l.card != null) Fmt.mmss(shownPos()) else null
        if (cardPainted) mmTimeKey = timeKey
        else if (timeKey != null && mmTimes != null && (timeKey != mmTimeKey || barBehind())) {
            mmTimeKey = timeKey; paintMmTimes(g); out.add(mmTimes!!)
            mmBar?.let { paintMmBar(g, it); out.add(it) }
        }
        // the clock + link ride INSIDE the card's band: a card repaint fills
        // their pixels, so they repaint with it; alone, on their own keys
        val clockKey = mmClockText()
        if (l.clock != null && (whole || clockKey != mmClockKey || (cardPainted && l.card!!.overlaps(l.clock)))) {
            mmClockKey = clockKey
            g.fillRect(l.clock, Level.BG)
            Icons.sevenSegClockMedium(g, l.clock.x + 4, l.clock.y + 2, clockKey.first, clockKey.second)
            if (out.none { it.contains(l.clock) }) out.add(l.clock)
        }
        val linkKey = linkBadge()
        if (l.link != null && (whole || linkKey != mmLinkKey || (cardPainted && l.card!!.overlaps(l.link)))) {
            mmLinkKey = linkKey
            g.fillRect(l.link, Level.BG)
            Draw.right(g, tx, l.link.right - 4, l.link.y + 2, dn(linkKey, fSmall), if (st.pcLink.up && stateLine.isEmpty()) Level.DIM else Level.MID, fSmall)
            if (out.none { it.contains(l.link) }) out.add(l.link)
        }
        // lyrics: the current line index + the load state
        // stage W: whether the Wipe is on (the current line's row stands still then); with the card off the line's own paint
        // carries the song's zero (D54 item 8), so a seek inside a line paints it again
        val lyricsKey = listOf(lyricsFor, lyricsState, if (lyricsState == "synced") currentLyricLine() else lyricsPlainPage, st.track?.id, wipeLook())
        if (l.lyrics == null) mmLine = null
        if (l.lyrics != null && (whole || lyricsKey != mmLyricsKey || (mmLine != null && l.card == null && barBehind()))) { mmLyricsKey = lyricsKey; paintMmLyrics(g, l); out.add(l.lyrics) }
        // queue peek
        val peekKey = st.queue.drop(st.index + 1).take(2).map { it.qid }
        if (l.peek != null && (whole || peekKey != mmPeekKey)) { mmPeekKey = peekKey; paintMmPeek(g, l); out.add(l.peek) }
        // the visualizer: one rect per frame, on its own pacing. Stage S: Scope's strip is its lane's truth — at the place
        // the time line shows, its zero kept — and while its chain is open on the glasses it repaints once a second and as
        // soon as the song's zero moves past it (ruling 8; the compositor holds the cells, so no byte goes). The first paint
        // with no chain open after its lane was offered repaints it once more, at the place shown now ([stripLaned]; stage
        // SF2: the shell makes that paint in the pump that takes the release): a pause starts no frame loop, and the strip
        // there would stay the last paint a chain held — a once-a-second paint, or a seek's release paint
        val held = stripHeld()
        val second = if (held) Math.floorDiv(shownPos(), 1000L) else null
        // MUS-V1a: with held lanes the bars are the glasses' — the strip painted as the set plays it ([MusicMotion.paintBars]), in
        // the form the count and the look give (a new form is painted at once); below stage 5 the phone's frames (D204 ruling 5)
        val barsIn = if (barsTruth()) barsData() else null
        val form = barsIn?.let { listOf(MusicMotion.barsCount(mmBar != null, lineLane() != null), vizName) }
        if (l.viz != null && (whole || mmVizDue || form != mmBarsForm || (held && (second != mmVizSecond || behind(stripZero))) || (!held && stripLaned))) {
            mmVizDue = false; mmVizSecond = second; mmBarsForm = form
            if (!held) stripLaned = false
            val r = Viz.byName(vizName)
            if (barsIn != null && form != null) {
                stripZero = clock() - player.positionMs()
                MusicMotion.paintBars(g, MusicMotion.BarsGeo(l.viz, form[0] as Int, vizName == "Mirror bars"), barsIn, shownPos())
                out.add(l.viz)
            } else if (r != null) {
                // MUS-V1b (ruling 3): Meter's truth is the same paint as its phone's frames, at the place the time line shows;
                // MUS-V1c (ruling 2): Pulse's too, flat at the plane (its depth behind the plane is the lane's alone: D248)
                val truth = scopeTruth() || meterTruth() || pulseTruth()
                if (truth) stripZero = clock() - player.positionMs()
                val painted = try { r.paint(g, l.viz, vizCache[st.track?.id ?: -1], if (truth) shownPos() else player.positionMs()) } catch (e: Exception) {
                    Log.e("music", "visualizer $vizName failed", e); l.viz
                }
                out.add(painted)
            }
        }
        return if (whole) listOf(safe) else out
    }

    private fun demandArtPx(px: Int) { st.track?.id?.let { demandArtPx(it, px) } }

    private fun demandArtPx(id: Int, px: Int) {
        val key = id * 1000 + px
        if (artCache.containsKey(key) || key in artPending) return
        artPending.add(key)
        bg.launch(io) {
            val a = try { library.art(id, px) } catch (e: Exception) { Log.w("music", "art for $id@$px: ${e.message}"); null }
            onShell {
                artPending.remove(key)
                artCache[key] = a?.let { Art.unpack(it, px, px) }
                if (artCache.size > 64) artCache.keys.take(16).forEach { artCache.remove(it) }
                if (a != null && (active || exclusive)) render()
            }
        }
    }

    /** The card's line after the times: the queue's place, the mode, a boost and a sleep timer. */
    private fun mmRest(): List<String> = listOf("${st.index + 1}/${st.queue.size}", st.mode.label,
        if (st.boost > 100) "+${st.boost}%" else "", if (st.sleep.kind != Sleep.Kind.OFF) "sleep ${st.sleep.label(clock())}" else "").filter { it.isNotEmpty() }

    private fun paintMmCard(g: Gray8, l: MmLayout) {
        val r = l.card ?: return
        mmBar = null; mmTimes = null; mmTimesGeo = null
        g.fillRect(r, Level.BG)
        val t = st.track
        val big = l.artPx >= 120
        val fTitle = if (big) FontSpec(Face.SYSTEM, 26, bold = true) else fHead
        val fLine = if (big) FontSpec(Face.SYSTEM, 18) else fBody
        val rightPad = (if (l.clock != null) 128 else 0) + (if (l.link != null && l.clock == null) 176 else 0)
        if (t == null) {
            Draw.fit(g, tx, r.x + 4, r.y + 8, if (st.backend == Backend.SPOTIFY) "Spotify on the phone" else "nothing playing", Level.DIM, fTitle, r.w - 8 - rightPad)
            Draw.fit(g, tx, r.x + 4, r.y + 8 + lineH(fTitle), "double-tap leaves Music Mode", Level.DIM, fSmall, r.w - 8)
            return
        }
        val art = artCache[t.id * 1000 + l.artPx]
        val ay = r.y + (r.h - l.artPx) / 2 / 2 * 2
        if (art != null) g.blit(art, Rect(0, 0, art.w, art.h), r.x, ay)
        else IconPaint.draw(g, services?.icons(), IconNames.forKind(IconKind.MUSIC), r.x + 4, ay, l.artPx.coerceAtMost(56), IconKind.MUSIC, Level.HEAD)
        val x0 = r.x + l.artPx + 16
        val tw = r.w - l.artPx - 16 - rightPad
        // text stacks from the top; the bar and its line sit on the card's
        // BOTTOM edge, so the real font metrics never push them out of the rect
        var ty = r.y + (if (big) 4 else 2)
        Draw.fit(g, tx, x0, ty, dn(t.title, fTitle), Level.HEAD, fTitle, tw)
        ty += lineH(fTitle)
        Draw.fit(g, tx, x0, ty, dn(if (big) t.artist.ifEmpty { "—" } else Fmt.artistAlbum(t).ifEmpty { "—" }, fLine), Level.BODY, fLine, tw)
        ty += lineH(fLine)
        if (big) Draw.fit(g, tx, x0, ty, dn(t.album.ifEmpty { st.label }, fLine), Level.DIM, fLine, tw)
        // 🔴 The progress row sits on the card's bottom edge, placed by the
        // MEASURED ink of the face it draws with. `r.bottom - 14` under a
        // 20 px ink put the row's descenders 4 px past the card, outside the
        // rect this paint reports as damaged (review 2026-09-05).
        val inkS = ink(fSmall)
        // big keeps its two-row spacing exactly as it was, CLAMPED so a larger
        // per-app font size cannot push the second row past the card either
        val rowTop = if (big) minOf(r.bottom - 38, Geometry.snapY(r.bottom - inkS - 18))
        else Geometry.snapY(r.bottom - inkS)
        val restTop = if (big) rowTop + 18 else rowTop
        val y = rowTop + 2                                   // the 10 px glyph, on the row
        val dur = st.durMs.takeIf { it > 0 } ?: t.durMs.toLong()
        val held = lanesOn()
        val pos = (if (held) shownPos() else player.positionMs()).coerceIn(0, maxOf(0, dur))
        val barW = if (big) 200 else 144
        stateGlyph(g, x0, y, Level.MID)
        if (held) {
            val bar = Rect(x0 + 16, y + 2, barW, 6)
            mmBar = bar
            barZero = clock() - player.positionMs()
            MusicMotion.paintBar(g, bar, MusicMotion.litPx(barW, pos, dur), Level.of(MM_BAR_LIT), Level.of(BAR_UNLIT))
        } else Icons.blocks(g, x0 + 16, y + 2, barW, 6, if (dur > 0) pos.toDouble() / dur else 0.0, n = 20, level = Level.of(6))
        val times = "${Fmt.mmss(pos)} / ${Fmt.mmss(dur)}"
        val rest = mmRest()
        val afterBar = r.w - (x0 - r.x) - 16 - barW - 12 - rightPad
        if (held) {
            mmTimesGeo = MmTimes(x0 + 16 + barW + 12, rowTop, afterBar, big)
            mmTimes = Rect(x0 + 16 + barW + 12, rowTop, afterBar, minOf(r.bottom - rowTop, ink(fSmall))).intersect(r)
        }
        if (big) {
            Draw.fit(g, tx, x0 + 16 + barW + 12, rowTop, times, Level.DIM, fSmall, afterBar)
            Draw.fit(g, tx, x0, restTop, dn(rest.joinToString(" · "), fSmall), Level.DIM, fSmall, tw)
        } else {
            Draw.fit(g, tx, x0 + 16 + barW + 12, rowTop, dn((listOf(times) + rest).joinToString(" · "), fSmall), Level.DIM, fSmall, afterBar)
        }
    }

    private fun paintMmLyrics(g: Gray8, l: MmLayout) {
        val r = l.lyrics ?: return
        g.fillRect(r, Level.BG)
        mmLine = null
        val lh = lineH(fLyric)
        val x = r.x
        val w = r.w
        var y = r.y + 2
        when {
            st.track == null -> {}
            lyricsState == "loading" -> Draw.fit(g, tx, x, y, "looking up lyrics", Level.DIM, fBody, w)
            lyricsState == "none" -> Draw.fit(g, tx, x, y, "no lyrics", Level.DIM, fBody, w)
            lyricsState.startsWith("failed") -> Draw.fit(g, tx, x, y, dn(lyricsState, fBody), Level.DIM, fBody, w)
            lyricsState == "plain" -> {
                val wrapped = plainWrapped(w, fLyricDim)
                val per = maxOf(1, l.lyricLines)
                lyricsPlainPages = maxOf(1, (wrapped.size + per - 1) / per)
                lyricsPlainPage = lyricsPlainPage.coerceIn(0, lyricsPlainPages - 1)
                for (line in wrapped.drop(lyricsPlainPage * per).take(per)) { Draw.fit(g, tx, x, y, line, Level.BODY, fLyricDim, w); y += lh }
            }
            else -> {
                val p = lyricsParsed ?: return
                val cur = currentLyricLine()
                val before = if (l.lyricLines >= 5) 2 else if (l.lyricLines >= 3) 1 else 0
                // stage W: while the glasses wipe the current line its row stands still and the lines run past it (blank rows before
                // the first and after the last), so the lane is one rect for the whole song
                val fixed = wipeLook()
                if (fixed) {
                    mmLine = Rect(x, y + before * lh, w, lh) to w
                    if (l.card == null) barZero = clock() - player.positionMs()
                }
                for (i in if (fixed) cur - before until cur - before + l.lyricLines else LyricsSync.window(p.lines, maxOf(0, cur), before, l.lyricLines)) {
                    paintMmLine(g, x, y, p.lines, i, i == cur, when { i == cur -> Level.HEAD; i < cur -> Level.DIM; else -> Level.BODY }, w)
                    y += lh
                }
            }
        }
    }

    /** Music Mode's lyric line [i] of [lines] in its row at (x, y), [w] wide (none: nothing). */
    private fun paintMmLine(g: Gray8, x: Int, y: Int, lines: List<LyricsSync.Line>, i: Int, isCur: Boolean, lv: Int, w: Int) {
        val text = lines.getOrNull(i)?.text ?: return
        // the current line in the large face — unless it would not fit on the
        // one row Music Mode gives it, when the smaller face at HEAD level shows
        // the WHOLE line (never cut; the window's view wraps instead; review 2026-09-02)
        val f = if (isCur && tx.measure(dn(text, fLyric), fLyric) <= w) fLyric else fLyricDim
        val m = tx.metrics(f)
        Draw.fit(g, tx, x, y + (lineH(fLyric) - (m.ascent + m.descent)) / 2, dn(text.ifEmpty { "-" }, f), lv, f, w)
    }

    private fun paintMmPeek(g: Gray8, l: MmLayout) {
        val r = l.peek ?: return
        g.fillRect(r, Level.BG)
        val next = st.queue.drop(st.index + 1).take(2)
        if (next.isEmpty()) { Draw.fit(g, tx, r.x, r.y + 2, if (st.mode == Mode.RADIO || st.mode == Mode.LIBRARY_RANDOM) "then: ${st.mode.label}" else "last in the queue", Level.DIM, fSmall, r.w); return }
        // as many rows as the band MEASURABLY holds — never more
        val pitch = ink(fBody) + 1
        val rows = ((r.h - 2) / pitch).coerceAtLeast(1)
        next.take(rows).forEachIndexed { i, e -> Draw.fit(g, tx, r.x, Geometry.snapY(r.y + 2 + i * pitch), dn("${if (i == 0) "next" else "then"}: ${Fmt.titleArtist(e.track)}", fBody), if (i == 0) Level.BODY else Level.DIM, fBody, r.w) }
    }

    // ================================================================ settings (§8.4)
    private fun onOff(b: Boolean) = if (b) "on" else "off"
    private val settingsRows: List<HostSetting> by lazy {
        listOf(
            HostSetting("Notify · track change", listOf("on", "off"), { onOff(notifyTrack) }, { notifyTrack = it == "on"; setRow(MusicCore.NOTIFY_TRACK, JsonPrimitive(notifyTrack)) }),
            HostSetting("Notify · queue end", listOf("on", "off"), { onOff(notifyQueueEnd) }, { notifyQueueEnd = it == "on"; setRow(MusicCore.NOTIFY_QUEUE, JsonPrimitive(notifyQueueEnd)) }),
            HostSetting("Notify · route loss", listOf("on", "off"), { onOff(notifyRoute) }, { notifyRoute = it == "on"; setRow(MusicCore.NOTIFY_ROUTE, JsonPrimitive(notifyRoute)) }),
            HostSetting("Notify · PC unreachable", listOf("on", "off"), { onOff(notifyPc) }, { notifyPc = it == "on"; setRow(MusicCore.NOTIFY_PC, JsonPrimitive(notifyPc)) }),
            HostSetting("Notify · YouTube", listOf("on", "off"), { onOff(notifyYt) }, { notifyYt = it == "on"; setRow(MusicCore.NOTIFY_YT, JsonPrimitive(notifyYt)) }),
            HostSetting("Notify · playlist saved", listOf("on", "off"), { onOff(notifyPlaylist) }, { notifyPlaylist = it == "on"; setRow(MusicCore.NOTIFY_PLAYLIST, JsonPrimitive(notifyPlaylist)) }),
            // the phone can set any percent (a 15-step stream): the row shows the NEAREST option so a
            // first notch steps from it, never from the list's edge
            HostSetting("Volume", (0..100 step 5).map { "$it%" }, { "${((st.volume + 2) / 5 * 5).coerceIn(0, 100)}%" }, { v -> player.setVolume(v.removeSuffix("%").toIntOrNull() ?: st.volume, "settings") }),
            HostSetting("Volume boost", BOOSTS.map { if (it == 100) "off" else "$it%" }, { if (st.boost <= 100) "off" else "${st.boost}%" },
                { v -> player.setBoost(if (v == "off") 100 else v.removeSuffix("%").toIntOrNull() ?: 100) }),
            HostSetting("Hold my volume", listOf("on", "off"), { onOff(st.holdVolume) }, { player.setHoldVolume(it == "on") }),
            HostSetting("Output", { player.outputs().map { it.name } }, { st.outputs.firstOrNull { it.id == st.output }?.name ?: st.output },
                { v -> player.outputs().firstOrNull { it.name == v }?.let { player.setOutput(it.id) } }, null),
            HostSetting("Quality", AudioProfile.Quality.entries.map { it.label }, { quality.label },
                { v -> AudioProfile.Quality.entries.firstOrNull { it.label == v }?.let { quality = it; player.setProfile(profile()) } }),
            HostSetting("Channels", listOf("mono", "stereo"), { if (channels >= 2) "stereo" else "mono" }, { v -> channels = if (v == "stereo") 2 else 1; player.setProfile(profile()) }),
            HostSetting("Normalization", listOf("on", "off"), { onOff(normalization) }, { v -> normalization = v == "on"; player.setProfile(profile()) }),
            HostSetting("Default mode", Mode.entries.map { it.label }, { defaultMode.label }, { v -> Mode.entries.firstOrNull { it.label == v }?.let { defaultMode = it; setRow(MusicCore.DEFAULT_MODE, JsonPrimitive(it.name)) } }),
            HostSetting("Prefetch", PREFETCHES.map { "$it" }, { "${PREFETCHES.minByOrNull { kotlin.math.abs(it - prefetchPref) } ?: 3}" }, { v -> prefetchPref = v.toIntOrNull() ?: 3; player.setPrefetch(prefetchPref) }),
            HostSetting("Lyrics offset", (-500..500 step 50).map { "${if (it > 0) "+" else ""}$it ms" }, { val o = ((lyricsOffset() + 25).floorDiv(50) * 50).coerceIn(-500, 500); "${if (o > 0) "+" else ""}$o ms" },
                { v -> setOffset(outputKey(), v.removeSuffix(" ms").replace("+", "").toIntOrNull() ?: 0) }),
            HostSetting("Lyrics sources", LYRICS_SOURCES, { lyricsSources }, { v -> lyricsSources = v; pushLyricsSources(); setRow(MusicCore.LYRIC_SOURCES, JsonPrimitive(v)) }),
            HostSetting("Lyrics effect", MusicCore.LYRICS_EFFECTS, { lyricsEffect }, { v -> lyricsEffect = v; setRow(MusicCore.LYRICS_EFFECT, JsonPrimitive(v)) }),
            HostSetting("Visualizer", VIZ_NAMES, { vizName }, { vizName = it; setRow(MusicCore.VIZ, JsonPrimitive(it)) }),
            HostSetting("Visualizer rate", listOf("4", "8", "12"), { "$vizRate" }, { vizRate = it.toIntOrNull() ?: 8; setRow(MusicCore.VIZ_RATE, JsonPrimitive(vizRate)) }),
            HostSetting("Music Mode · card", listOf("on", "off"), { onOff(mmCard) }, { mmCard = it == "on"; setRow(MusicCore.MM + "card", JsonPrimitive(mmCard)) }),
            HostSetting("Music Mode · lyrics", listOf("on", "off"), { onOff(mmLyrics) }, { mmLyrics = it == "on"; setRow(MusicCore.MM + "lyrics", JsonPrimitive(mmLyrics)) }),
            HostSetting("Music Mode · visualizer", listOf("on", "off"), { onOff(mmViz) }, { mmViz = it == "on"; setRow(MusicCore.MM + "viz", JsonPrimitive(mmViz)) }),
            HostSetting("Music Mode · queue peek", listOf("on", "off"), { onOff(mmPeek) }, { mmPeek = it == "on"; setRow(MusicCore.MM + "peek", JsonPrimitive(mmPeek)) }),
            HostSetting("Music Mode · clock", listOf("on", "off"), { onOff(mmClock) }, { mmClock = it == "on"; setRow(MusicCore.MM + "clock", JsonPrimitive(mmClock)) }),
            HostSetting("Music Mode · PC link", listOf("on", "off"), { onOff(mmLink) }, { mmLink = it == "on"; setRow(MusicCore.MM + "link", JsonPrimitive(mmLink)) }),
            HostSetting("Spotify fallback", listOf("auto", "never"), { if (spotifyFallbackPref) "auto" else "never" }, { v -> spotifyFallbackPref = v == "auto"; player.setSpotifyFallback(spotifyFallbackPref) }),
            HostSetting("Sleep", Sleep.CHOICES, { st.sleep.choice() },
                { v -> player.setSleep(Sleep.fromChoice(v, clock())) }),
            HostSetting("Pre-transcode library", listOf("no", "start"), { "no" }, { v -> if (v == "start") runOp("pre-transcode") { library.pretranscode(profile()) } }),
            HostSetting("Rescan library", listOf("no", "start"), { "no" }, { v -> if (v == "start") runOp("rescan") { library.rescan() } }),
            HostSetting("Size", listOf("global") + ShellSettings.HEIGHTS.map { "$it" }, { heightPref?.toString() ?: "global" },
                { heightPref = it.toIntOrNull(); setRow(MusicCore.SIZE, JsonPrimitive(heightPref ?: 0)) }),
        )
    }
    private var prefetchPref = 3
    private var spotifyFallbackPref = true

    override fun appSettings(): List<HostSetting> = settingsRows

    // the exclusive-mode painters read these (M3)
    internal fun mmSurfaces(): List<String> = listOfNotNull(
        "card".takeIf { mmCard }, "lyrics".takeIf { mmLyrics }, "viz".takeIf { mmViz }, "peek".takeIf { mmPeek }, "clock".takeIf { mmClock }, "link".takeIf { mmLink })
    internal fun vizSetting(): Pair<String, Int> = vizName to vizRate

    // ================================================================ persistence
    override fun saveState(): JsonObject = buildJsonObject {
        putJsonArray("stack") {
            for (f in stack) add(buildJsonObject {
                put("kind", f.kind.name); put("key", f.key); put("cursor", f.model.cursor); put("top", f.doc.topLine); put("edit", f.edit)
                if (f.kind == Kind.QUEUE) (rows(f).getOrNull(f.model.cursor) as? Row.Entry)?.e?.qid?.let { put("qid", it) }
            })
        }
        put("askDraft", askDraft); put("searchDraft", searchDraft); put("ytDraft", ytDraft); put("nameDraft", nameDraft); put("lyricsDraft", lyricsDraft)
        // S1-4: the shared rows, the offsets and the glasses rows are the record's (`readRows`); the phone player's
        // rows below stay this device's own
        put("quality", quality.name); put("channels", channels); put("normalization", normalization)
        put("prefetch", prefetchPref); put("spotifyFallback", spotifyFallbackPref)
        put("lyricsPlainPage", lyricsPlainPage)
    }

    override fun restoreState(state: JsonObject) {
        for (f in stack) f.seq++
        stack.clear()
        stack.add(Frame(Kind.NOWPLAYING))
        (state["stack"] as? JsonArray)?.forEachIndexed { i, el ->
            try {
                val o = el.jsonObject
                val kind = Kind.entries.firstOrNull { it.name == o["kind"]?.jsonPrimitive?.contentOrNull } ?: return@forEachIndexed
                // records written before 2026-09-03 have QUEUE at position 0.
                // The root is NOW PLAYING; a leading QUEUE is dropped rather
                // than re-seated, so an old record lands on the new root
                // instead of one level deep in a list it never chose.
                if (i == 0 && kind == Kind.QUEUE) return@forEachIndexed
                val f = if (i == 0 && kind == Kind.NOWPLAYING) stack[0] else Frame(kind, o["key"]?.jsonPrimitive?.contentOrNull ?: "")
                if (f !== stack[0]) { if (kind == Kind.NOWPLAYING) return@forEachIndexed; stack.add(f) }
                f.pendingCursor = o["cursor"]?.jsonPrimitive?.intOrNull
                f.pendingQid = o["qid"]?.jsonPrimitive?.longOrNull
                f.doc.topLine = o["top"]?.jsonPrimitive?.intOrNull ?: 0
                f.edit = o["edit"]?.jsonPrimitive?.booleanOrNull ?: false
                f.model.cursor = f.pendingCursor ?: 0
            } catch (e: Exception) { Log.w("music", "stored level unreadable — dropped: ${e.message}") }
        }
        askDraft = state["askDraft"]?.jsonPrimitive?.contentOrNull ?: ""
        searchDraft = state["searchDraft"]?.jsonPrimitive?.contentOrNull ?: ""
        ytDraft = state["ytDraft"]?.jsonPrimitive?.contentOrNull ?: ""
        nameDraft = state["nameDraft"]?.jsonPrimitive?.contentOrNull ?: ""
        lyricsDraft = state["lyricsDraft"]?.jsonPrimitive?.contentOrNull ?: ""
        quality = state["quality"]?.jsonPrimitive?.contentOrNull?.let { n -> AudioProfile.Quality.entries.firstOrNull { it.name == n } } ?: AudioProfile.Quality.HIGH
        channels = state["channels"]?.jsonPrimitive?.intOrNull?.takeIf { it in 1..2 } ?: 1
        normalization = state["normalization"]?.jsonPrimitive?.booleanOrNull ?: true
        prefetchPref = state["prefetch"]?.jsonPrimitive?.intOrNull ?: 3
        spotifyFallbackPref = state["spotifyFallback"]?.jsonPrimitive?.booleanOrNull ?: true
        lyricsPlainPage = state["lyricsPlainPage"]?.jsonPrimitive?.intOrNull ?: 0
        if (opBusy) services?.setOperation("idle")
        opBusy = false
        lyricsSeq++; lyricsGen++
        lyricsFor = -1; lyricsParsed = null; lyricsPlain = null; lyricsState = ""
        invalidateRows()
        // a restored queue cursor resolves NOW when the player's record is at hand (a boot
        // or keeper restart would otherwise wait for the next state push)
        queueFrame?.let { qf ->
            qf.pendingQid?.let { q -> rows(qf).indexOfFirst { (it as? Row.Entry)?.e?.qid == q }.takeIf { it >= 0 }
                ?.let { setQueueCursor(it); qf.pendingQid = null; qf.pendingCursor = null } }
        }
        needsReload = top.kind in listOf(Kind.PLAYLIST, Kind.RESULTS, Kind.YT, Kind.RECENT, Kind.LYRICS)
    }

    /**
     * The player's local record (§6.2): `window.music.player`.
     *
     * An EMPTY record is never reported: the shell refuses an empty blob as a
     * sub-record (an older store holds one as a removal's mark), and nothing
     * to report is not the same as a removal (review 2026-09-03).
     */
    override fun saveSubState(): Map<String, JsonObject> {
        val rec = player.persist()
        return if (rec.isEmpty()) emptyMap() else mapOf("player" to rec)
    }

    override fun restoreSubState(subKey: String, state: JsonObject) {
        if (subKey != "player" || state.isEmpty()) return
        player.restore(state)
        // the Sim/Android players apply on their own thread and push a state;
        // the mirror applies inline — either way the rows re-derive
        invalidateRows()
        if (active) render()
    }

    companion object {
        /** The record items the player follows (S1-4): a write of only these redraws no row here. */
        private val PLAYER_KEYS = setOf(MusicCore.Q, MusicCore.NOW, MusicCore.OUT).map { wm.damage.core.app.Record.key(MusicCore.WINDOW, it) }.toSet()
        const val CARD_PACE_MS = 5_000L
        /** Stage L: the bar's levels (as below stage 5: Now Playing's lit 8, Music Mode's 6, the unlit FAINT). */
        const val NP_BAR_LIT = 8
        const val MM_BAR_LIT = 6
        const val BAR_UNLIT = 1
        /** The time text is painted this far ahead of its second (the phone path's floor for a small flush, 71 ms on LE
         *  2M, measured, `REMINDER.md`), so its flush lands as the second turns (modeled). */
        const val TIME_LEAD_MS = 70L
        /** A lyric repaint's lead where no link's estimate is at hand (the phone path's floor). */
        const val LYRIC_DISPLAY_MS = 70L
        /** What a line's change sends (modeled, 1x renders of the lyric rows): Music Mode's rows, one line elsewhere. */
        const val MM_LYRIC_BYTES = 1_024
        const val LYRIC_BYTES = 512
        val BOOSTS = listOf(100, 150, 200, 300, 400)
        val PREFETCHES = listOf(1, 2, 3, 5, 10)
        val LYRICS_SOURCES = MusicCore.LYRICS_SOURCES
        val VIZ_NAMES = MusicCore.VIZ_NAMES
        val SEEK_ROWS = listOf("-5 min" to -300_000L, "-30 s" to -30_000L, "-10 s" to -10_000L, "+10 s" to 10_000L, "+30 s" to 30_000L, "+5 min" to 300_000L, "Restart" to Long.MIN_VALUE)
    }
}
