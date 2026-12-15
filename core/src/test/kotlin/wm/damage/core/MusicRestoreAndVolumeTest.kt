package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import wm.damage.core.shell.WindowView
import wm.damage.core.windows.music.*

/** Music: a restored stack's deeper level loads on the way back; a raised volume arms the quiet notice again. */
class MusicRestoreAndVolumeTest {
    // ------------------------------------------------------------------ F5
    /** A RESTORED stack loads only its top: backing into a restored PLAYLIST
     *  level found it empty forever, showing one bare menu row. */
    @Test
    fun aRestoredDeeperLevelLoadsOnTheWayBack() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val lib = TinyLib()
            val win = MusicWindow(FakeText(), lib, SimMusicPlayer(lib), scope)
            win.restoreState(buildJsonObject {
                putJsonArray("stack") {
                    add(buildJsonObject { put("kind", "NOWPLAYING"); put("key", ""); put("cursor", 0) })
                    add(buildJsonObject { put("kind", "PLAYLIST"); put("key", "7"); put("cursor", 0) })
                    add(buildJsonObject { put("kind", "INFO"); put("key", "1"); put("cursor", 0) })
                }
            })
            assertEquals(3, win.levelDepth())
            assertTrue(win.back())                      // INFO -> PLAYLIST
            val t0 = System.currentTimeMillis()
            var rows = 0
            while (System.currentTimeMillis() - t0 < 5_000) {
                rows = (win.view() as WindowView.ListView).rowCount()
                if (rows > 1) break
                delay(20)
            }
            assertTrue(rows > 1, "the restored playlist level never loaded — $rows row(s), " +
                "just the bare menu row")
        } finally { scope.cancel() }
    }

    // F6 (the desktop mirror's empty record) went with the mirror in S1-4 K: the PC plays through its own player.

    // ------------------------------------------------------------------ F7
    /** The quiet notice says "scroll here to raise it"; doing so left the
     *  once-per-run latch set, so a later drop played silently in silence. */
    @Test
    fun raisingTheVolumeArmsTheQuietNoticeAgain() {
        var now = 1_000_000L
        val lib = TinyLib()
        val p = SimMusicPlayer(lib, { now })
        val ev = ArrayList<PlayerEvent>()
        p.addListener(object : MusicPlayer.Listener {
            override fun state(s: PlayerState) {}
            override fun tick(posMs: Long) {}
            override fun event(e: PlayerEvent) { ev.add(e) }
        })
        p.setVolume(5, "test")
        p.playQueue(lib.tracks.map { it.ref() }, 0, Mode.QUEUE, "q")
        assertEquals(1, ev.count { it is PlayerEvent.QuietStream }, "the first quiet start says so")
        p.setVolume(60, "ring")          // exactly what the notice asks for
        p.setVolume(4, "ring")
        ev.clear()
        p.next()
        assertEquals(1, ev.count { it is PlayerEvent.QuietStream },
            "after a raise the notice must arm again — it stayed latched for the whole run")
    }

    // ------------------------------------------------------------------ helpers
    private class TinyLib : MusicLibrary {
        val tracks = listOf(
            TrackMeta(1, "One", "A", "Al", 200_000, 1, 1, 2000, listOf("rock"), emptyList(), folder = "L"),
            TrackMeta(2, "Two", "A", "Al", 200_000, 2, 1, 2000, listOf("rock"), emptyList(), folder = "L"),
        )
        @Volatile var cat = Catalog("c1", 1, tracks, listOf(Artist("A", 2, 1)),
            listOf(Album("Al", "A", 2, 2000)), listOf(Playlist(7, "P", "manual", false, 2)),
            listOf(VocabTerm("rock", "genre", 2)), listOf(1))
        override fun stateLine() = ""
        override fun catalog() = cat
        override fun refreshCatalog() {}
        override fun search(q: String) = tracks.map { it.ref() }
        override fun ask(request: String) = ResolvedQueue(emptyList(), "empty", request, "none")
        override fun similar(trackIds: List<Int>, exclude: List<Int>, n: Int) = emptyList<TrackRef>()
        override fun randomLibrary(n: Int, exclude: List<Int>) = emptyList<TrackRef>()
        override fun playlists() = cat.playlists
        override fun playlistTracks(id: Int) = tracks.map { it.ref() }
        override fun savePlaylist(name: String, trackIds: List<Int>, overwrite: Boolean) = Playlist(9, name, count = trackIds.size)
        override fun renamePlaylist(id: Int, name: String) {}
        override fun deletePlaylist(id: Int) {}
        override fun setPlaylistTracks(id: Int, trackIds: List<Int>) {}
        override fun lyrics(trackId: Int) = null
        override fun searchLyrics(trackId: Int, query: String) = emptyList<Lyrics>()
        override fun setLyrics(trackId: Int, choice: Lyrics) {}
        override fun art(trackId: Int, px: Int): ByteArray? = null
        override fun viz(trackId: Int) = null
        override fun ytSearch(q: String) = emptyList<YtResult>()
        override fun ytGrab(id: String) = "j"
        override fun ytStatus(job: String) = YtJob(job, "g", "done", 100, 1)
        override fun played(trackId: Int, startedMs: Long, endedMs: Long, completed: Boolean, skipped: Boolean) {}
        override fun streamUrl(trackId: Int, profile: AudioProfile) = "sim://$trackId"
        override fun pretranscode(profile: AudioProfile) = "b"
        override fun rescan() = "r"
        override fun addListener(l: MusicLibrary.Listener) {}
        override fun removeListener(l: MusicLibrary.Listener) {}
        override fun setFocused(focused: Boolean, paceMs: Long) {}
    }
}
