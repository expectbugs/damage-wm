package wm.damage.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import wm.damage.core.content.LocalContent
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.SimTransport

/**
 * The PC arrangement the snapshot judge's first pass and the film run in (FILM F1, moved out of `Snapshot.script`
 * unchanged): one shell on [transport] over [sim], Reader over [booksDir], Tmux, Files, Torrents, Music, Games and Feed
 * on scripted sources and scene clocks, the shell's settings and every window's notices on one scratch PC record under
 * [tmp] — nothing read from `~/.damage`, nothing started on the PC ([opens] takes every "Open on PC"). The windows are
 * registered in this order (Main's rows), and [Shell.start] is the caller's.
 */
internal class SceneWorld(
    val tmp: Path,
    booksDir: String,
    journal: Path,
    val scope: CoroutineScope,
    val sim: GlassFirmwareSim,
    val transport: SimTransport,
    opens: (String) -> Unit,
    /** FILM F2: the film's song, Music's one track and its player's clock; null: the scripted catalogue, as before. */
    song: FilmSong? = null,
) {
    val text = wm.damage.core.comp.CachedText(AwtText())
    val persistence = Persistence(tmp.resolve("state.json"))
    val shell = Shell(text, transport, persistence, journal, scope)
    // theme icons for the eyeball scenes (2026-09-01): the REAL desktop
    // theme (Papirus-Dark on beardos), drawn fallbacks where it misses
    val icons = ThemeIcons(AwtImages(), tmp.resolve("icons"),
        onLoaded = { shell.requestRepaint() })
    // the snapshot judge's PC arrangement (`CONTRACT.md` §11.1; build S1-1 P4): Reader's presenter over a source on
    // a PC record — a scratch one in this run's temp directory, never the service's
    val pcRecord: wm.damage.core.app.AppHost
    val reader: wm.damage.core.windows.reader.ReaderGlasses
    val tmuxScripted: ScriptedTmux
    val tmuxWin: wm.damage.core.windows.tmux.TmuxGlasses
    val sceneFiles: SceneFiles
    val filesWin: wm.damage.core.windows.files.FilesGlasses
    val torrentsScripted: ScriptedTorrents
    val pcNotices: wm.damage.core.app.NoticeCore
    val pcMirror: wm.damage.core.app.NoticeMirror
    val torrentsCore: wm.damage.core.windows.torrents.TorrentsCore
    val torrentsWin: wm.damage.core.windows.torrents.TorrentsGlasses
    val music: Snapshot.MusicScene
    val gamesWin: wm.damage.core.windows.games.GamesWindow
    // build S1-3 J: Feed on the scene's clock — the scripted feed's stamps and the window's clock from one fixed
    // instant that only the script moves — so every age, flag stamp and archive date reads the same in every run
    // (on the wall clock "fetched 4m ago" turned "5m" once a run took a minute to reach it); the provider counted
    // so a scene waits for its answers ([SceneFeed])
    val feedClock: Snapshot.SceneClock
    val feedScripted: wm.damage.core.windows.feed.ScriptedFeed
    val feedProvider: SceneFeed
    val feedWin: wm.damage.core.windows.feed.FeedGlasses

    private val rows = ArrayList<String>()
    private fun register(w: wm.damage.core.shell.DamageWindow) { rows += w.id; shell.register(w) }

    init {
        shell.iconSource = icons
        pcRecord = wm.damage.core.app.AppHost.inScratchDir(Files.createDirectories(tmp.resolve("record")))
        val pcCore = wm.damage.core.windows.reader.ReaderCore(LocalContent(Path.of(booksDir)), scope)
        reader = wm.damage.core.windows.reader.ReaderGlasses(text, pcCore,
            wm.damage.core.app.LocalWindowSource(pcCore, wm.damage.core.app.HostBackend(pcRecord,
                wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream())), scope, AwtImages())
        register(reader)
        Snapshot.settingsOn(shell, pcRecord)            // build S1-5 S: the shell's settings on the same scratch record
        tmuxScripted = ScriptedTmux()
        // build S1-3 B16: Tmux's presenter over a source on the same scratch record; its alerts raised once into that
        // record by its core (attached below, beside Torrents' notices) and shown from it by this shell's notice mirror
        tmuxWin = Snapshot.tmuxOn(text, tmuxScripted, scope, pcRecord)
        register(tmuxWin)
        // build S1-2 J0, S1-3 close: Files' pinned world (`SceneFiles`: the locations, a made-up root, folder and trash);
        // the provider under it reads no mount table (`SelfCheck`'s precedent)
        sceneFiles = SceneFiles(wm.damage.core.windows.files.LocalFilesProvider(Path.of(booksDir), tmp.resolve("trash"), opens,
            AwtImages(), mountsFile = tmp.resolve("no-mounts")), booksDir)
        // S1-2 Q5: Files' presenter on the scratch PC record (its rows), the provider behind the PC's job slot
        val filesPc = wm.damage.core.windows.files.FilesPc(pcRecord, sceneFiles, booksDir, null, null)
        filesWin = wm.damage.core.windows.files.FilesGlasses(text, filesPc.core, filesPc.glassesSource(), filesPc.slotted,
            scope, AwtImages(), initialBooksDir = booksDir)
        register(filesWin)
        torrentsScripted = ScriptedTorrents()
        // build S1-2 Q4: Torrents' presenter over a source on the same scratch record, its notices raised once into
        // that record by its core and shown from it by this shell's notice mirror (the PC's arrangement, `runShell`'s)
        pcNotices = wm.damage.core.app.NoticeCore(pcRecord)
        pcMirror = wm.damage.core.app.NoticeMirror(wm.damage.core.app.HostBackend(pcRecord,
            wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream()))
        shell.noticeInput = pcMirror
        pcMirror.attach(shell.noticeSink)
        torrentsCore = wm.damage.core.windows.torrents.TorrentsCore()
        torrentsCore.attachNotices(torrentsScripted, torrentsScripted.epoch, pcNotices)
        tmuxWin.core.attachAlerts(tmuxScripted, pcNotices) { Snapshot.tmuxState(pcRecord) }
        torrentsWin = wm.damage.core.windows.torrents.TorrentsGlasses(text, torrentsScripted, scope, torrentsCore,
            wm.damage.core.app.LocalWindowSource(torrentsCore, wm.damage.core.app.HostBackend(pcRecord,
                wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream())), recordNotices = { true })
        register(torrentsWin)
        music = Snapshot.MusicScene(text, scope, song = song)
        register(music.win)
        gamesWin = wm.damage.core.windows.games.GamesWindow(text, scope)
        // A PINNED world (GamesCheck's precedent, `Roster(worldSeed = ...)`).
        // Seeded off the wall clock this harness dealt a different tournament
        // every run, so its scenes were not the same scenes twice and its
        // waits could sit on a legitimate outcome the script did not expect:
        // one run in four the fold ended the whole TOURNAMENT rather than the
        // hand, `table` went null, and "the hand finishes" never became true
        // (review 2026-09-05).
        gamesWin.roster.worldSeed = 20260905L
        register(gamesWin)
        feedClock = Snapshot.SceneClock(Snapshot.FEED_T0)
        feedScripted = wm.damage.core.windows.feed.ScriptedFeed(nowMs = Snapshot.FEED_T0)
        feedProvider = SceneFeed(feedScripted)
        // build S1-3 B16: Feed's presenter over a source on the same scratch record; its core raises the notices once into
        // that record (shown by this shell's mirror), as `runShell` arranges it
        val feedCore = wm.damage.core.windows.feed.FeedCore(feedProvider)
        feedCore.startOnPc(pcRecord, pcNotices) { _, _ -> }
        feedWin = wm.damage.core.windows.feed.FeedGlasses(text, feedProvider, scope, feedCore,
            wm.damage.core.app.LocalWindowSource(feedCore, wm.damage.core.app.HostBackend(pcRecord,
                wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream())), clock = feedClock::now)
        register(feedWin)
        check(rows + "settings" == MAIN) { "Main's rows are $rows and Settings, not $MAIN" }
    }

    /** The shell stopped, every attachment undone, [scope] cancelled and [tmp] removed — in `Snapshot.script`'s order. */
    suspend fun close() {
        shell.stop()
        reader.detach()
        torrentsWin.detach()
        torrentsCore.detachNotices()
        tmuxWin.core.detachAlerts()
        pcMirror.detach(shell.noticeSink)
        pcMirror.close()
        pcRecord.close()
        scope.cancel()
        tmp.toFile().deleteRecursively()
    }

    companion object {
        /** Main's rows in order, by window id — Settings is the shell's own last row (FILM F2: what `open NAME` names). */
        val MAIN = listOf("reader", "tmux", "files", "torrents", "music", "games", "feed", "settings")
    }
}
