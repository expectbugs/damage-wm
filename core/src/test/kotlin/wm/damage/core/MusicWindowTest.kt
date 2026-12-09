package wm.damage.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellSettings
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.SimTransport
import wm.damage.core.windows.music.Backend
import wm.damage.core.windows.music.LyricsSync
import wm.damage.core.windows.music.Mode
import wm.damage.core.windows.music.MusicPlayer
import wm.damage.core.windows.music.MusicWindow
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.gfx.Gray8
import wm.damage.core.geom.Rect
import wm.damage.core.shell.WindowView
import wm.damage.core.windows.music.PlayState
import wm.damage.core.windows.music.PlayerEvent
import wm.damage.core.windows.music.QueueEngine
import wm.damage.core.windows.music.SimMusicPlayer
import wm.damage.core.windows.music.Sleep
import wm.damage.core.windows.music.TrackRef
import wm.damage.core.wire.EvenHubMsg

/**
 * MUSIC (MUSIC.md §10) — M2: the pure queue engine, the player core over
 * the in-memory sink (transport rules, the low-water fill, sleep, boost
 * reset, the hold-my-volume classification with its pacing, the Spotify
 * switch/switchback, restore never auto-plays), the LRC parser + scheduler
 * math, the window grammar at 288 and 480 (the card, the row menu, the
 * wrap-end menu, browse → artist → play, playlists, the keyboard asks,
 * lyrics, confirms, deep links), persistence + the continuity test, and
 * the desktop mirror's loud refusals.
 */
class MusicWindowTest {

    private suspend fun awaitTrue(what: String, ms: Long = 20_000, cond: () -> Boolean) {
        // 0.64 R1: a miss says what the shell and the link were doing (`P4-verify.md` §5.1's instrument); built only on a miss.
        // 0.65 P7 item 10 (RD-7): decided on the answer that ended the wait ([waitUntil])
        waitUntil(ms, 20, { "did not converge: $what" + (lastRig?.let { " — the last rig built: ${it.shell.quiescenceReport()} link=${it.transport.state.value}" } ?: "") }) { cond() }
    }
    /** Stage FLK3B: [awaitTrue] deciding on ONE evaluation ON this rig's loop while its shell is idle apart from it
     *  ([waitIdle]): [cond] runs on the loop and reads the window directly (never `shell.onLoop`). */
    private suspend fun Rig.awaitIdle(what: String, ms: Long = 20_000, cond: () -> Boolean) =
        shell.waitIdle(ms, 20, { "did not converge: $what — ${shell.quiescenceReport()} link=${transport.state.value}" }, cond = cond)
    /** The rig a failed [awaitTrue] reports on: this helper holds no shell, and a test's rigs are built one after the other. */
    private companion object { @Volatile var lastRig: Rig? = null }

    private fun t(id: Int, artist: String = "A", dur: Int = 200_000) = TrackRef(id, "T$id", artist, "Al", dur)

    // =========================================================== the queue engine
    private object MusicProbeServices : wm.damage.core.shell.ShellServices {
        override fun requestRender(window: wm.damage.core.shell.DamageWindow) {}
        override fun setOperation(op: String) {}
        override fun notifyInternal(source: String, body: String, urgent: Boolean,
            appId: String?, thread: String, target: String?, answer: Boolean) {}
        override fun openWindow(id: String, target: String?): Boolean = false
        override fun runOnShell(action: () -> Unit) = action()
        override fun docContentWidth(): Int = 560
        override fun docContentHeight(): Int = 384
    }

    /**
     * 🔴 A row that can never succeed is DIM, not silent (the §26 trap, found
     * again on the live walk — review §30).
     *
     * With nothing queued the Music menu offered Resume / Next / Previous as
     * ordinary rows: each said "nothing queued" in its detail and then did
     * absolutely nothing when tapped. A dim row is a visible no-op; an
     * ordinary one is a silent failure.
     */
    @Test
    fun theTransportRowsAreDimWhenNothingIsQueued(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-music-emptyqueue")
        val r = Rig(tmp)
        try {
            r.start()
            r.toMenuRow()
            r.tap()
            waitUntil(20_000, 10, { "the Music menu did not open" }) { r.shell.menuIsOpen }
            val enabled = r.shell.menuEnabled
            for (row in listOf("Resume", "Next", "Previous")) {
                assertTrue(r.shell.menuLabels.any { it == row },
                    "the Music menu lost its '$row' row: ${r.shell.menuLabels}")
                assertTrue(enabled.none { it == row },
                    "'$row' is offered with an empty queue and does nothing when tapped: $enabled")
            }
            // and the rows that DO work are still offered
            assertTrue(enabled.any { it == "Browse" }, "Browse must stay live: $enabled")
            // the cursor opens on a row that can act, not on the dim first one
            assertTrue(r.shell.menuLabels[r.shell.menuCursor] in enabled,
                "the menu opened on '${r.shell.menuLabels[r.shell.menuCursor]}', which does nothing")
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun mainEntryReturnsToNowPlayingNotABrowseList(): Unit = runBlocking {
        // Adam's general rule, 2026-09-04 (HOLDEM.md §3) — with the Music
        // trap: NOW PLAYING *is* the root (HANDOFF.md §24.4 reversed verdict
        // 4), so Main entry goes there and never to a chooser.
        val tmp = Files.createTempDirectory("damage-music-activation")
        val r = Rig(tmp)
        try {
            r.start()
            r.toMenuRow()
            r.menuPick("Browse")
            r.toMenuRow()
            assertEquals("browse", r.win.title(), "the test never reached a deep level")

            // the switcher RESUMES the level
            r.win.onDeactivate()
            r.win.onActivate(MusicProbeServices, wm.damage.core.shell.ActivationSource.SWITCHER)
            assertEquals("browse", r.win.title(), "the switcher must resume the level")

            // MAIN pops the whole stack back to the root
            r.win.onDeactivate()
            r.win.onActivate(MusicProbeServices, wm.damage.core.shell.ActivationSource.MAIN)
            assertEquals(1, r.win.levelDepth(), "Main entry must land on the Music root")
            assertTrue(r.win.title() == "music" || r.win.title() == "now playing",
                "the Music root is NOW PLAYING, not a browse list: ${r.win.title()}")
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun queueEngineModesIdentityAndFill() {
        val q = QueueEngine(java.util.Random(1))
        val tracks = (1..6).map { t(it, if (it % 2 == 0) "A" else "B") }
        q.set(tracks, 2, Mode.QUEUE, "six")
        assertEquals(2, q.index); assertEquals(3, q.current!!.track.id); assertEquals(6, q.size)
        val qids = q.entries.map { it.qid }
        assertEquals(qids.toSet().size, 6, "qids are unique")
        // shuffle keeps the current entry first
        q.set(tracks, 2, Mode.SHUFFLE, "six")
        assertEquals(0, q.index); assertEquals(3, q.current!!.track.id)
        assertEquals(tracks.map { it.id }.toSet(), q.ids().toSet())
        // next/prev + bounds
        assertTrue(q.next()); assertEquals(1, q.index)
        assertTrue(q.prev()); assertFalse(q.prev())
        // remove never the current; move keeps the current's identity
        val cur = q.current!!
        assertFalse(q.remove(cur.qid))
        val second = q.entries[1]
        assertTrue(q.remove(second.qid)); assertEquals(5, q.size); assertEquals(cur.qid, q.current!!.qid)
        val last = q.entries.last()
        assertTrue(q.move(last.qid, -10)); assertEquals(last.qid, q.entries[0].qid); assertEquals(cur.qid, q.current!!.qid); assertEquals(1, q.index)
        assertTrue(q.playFrom(last.qid)); assertEquals(0, q.index)
        assertFalse(q.playFrom(999L))
        // "play next" from BEFORE the current is one row less than from after (the removal shifts the current)
        q.set((1..5).map { t(it) }, 2, Mode.QUEUE, "pn")
        val a = q.entries[0]; val e5 = q.entries[4]
        assertTrue(q.move(a.qid, 2 - 0)); assertEquals(listOf(2, 3, 1, 4, 5), q.ids()); assertEquals(1, q.index)
        assertTrue(q.move(e5.qid, q.index + 1 - 4)); assertEquals(listOf(2, 3, 5, 1, 4), q.ids()); assertEquals(1, q.index)
        q.set(tracks, 2, Mode.SHUFFLE, "six"); q.remove(q.entries[1].qid); q.move(q.entries.last().qid, -10); q.playFrom(q.entries[0].qid)
        // insert next lands after the current
        val fresh = q.insertNext(listOf(t(7), t(8)))
        assertEquals(fresh.map { it.qid }, q.entries.subList(1, 3).map { it.qid })
        // the fill request
        q.set(tracks, 5, Mode.QUEUE, "x"); assertFalse(q.needsFill())
        q.setMode(Mode.RADIO); assertTrue(q.needsFill()); assertEquals(listOf(2, 3, 4, 5, 6), q.seedIds())
        q.setMode(Mode.SHUFFLE)     // reshuffles the remainder only (none here) and stays consistent
        assertEquals(6, q.current!!.track.id)
        // json round trip keeps qids, index, mode, label
        val j = q.toJson()
        val q2 = QueueEngine(); q2.fromJson(j)
        assertEquals(q.entries.map { it.qid }, q2.entries.map { it.qid }); assertEquals(q.index, q2.index); assertEquals(Mode.SHUFFLE, q2.mode); assertEquals("x", q2.label)
        val minted = q2.append(listOf(t(9)))
        // S1-4 K: an id is a random 64-bit number minted by the adding device — distinct, not counted up
        assertTrue(minted[0].qid > 0 && minted[0].qid !in q.entries.map { it.qid })
        q.clear(); assertTrue(q.isEmpty); assertFalse(q.needsFill())
    }

    @Test fun radioFillLandingAfterAUserPickKeepsThePick() {
        // ultrareview 2026-09-02: an end-of-queue Radio fill carries "advance when you land";
        // a Play-from meanwhile must not be stepped past when the rows arrive
        var now = 1_000_000L
        val lib = Lib(); lib.similarAnswer = emptyList()
        val p = SimMusicPlayer(lib, { now })
        p.playQueue(listOf(t(1, "A", 50_000), t(2, "A", 50_000)), 1, Mode.RADIO, "radio")   // the open's fill finds nothing
        assertEquals(2, p.state.queue.size); assertEquals(1, p.state.index)
        lib.similarAnswer = listOf(TrackRef(50, "N50"), TrackRef(51, "N51"))
        p.deferAsync = true
        now += 60_000; p.advance()                       // track 2 ends at the end of the queue: fill dispatched, advance pending
        assertEquals(2, p.state.queue.size)
        p.playFrom(p.state.queue[0].qid)                 // the user picks row 1 while the fill is in flight
        assertEquals(0, p.state.index); assertEquals(1, p.state.queue[p.state.index].track.id)
        p.flushAsync()                                   // the fill lands
        assertEquals(4, p.state.queue.size, "the fetched rows are kept")
        assertEquals(0, p.state.index, "the pick stands — the stale advance is dropped")
        assertEquals(1, p.state.queue[p.state.index].track.id); assertEquals(PlayState.PLAYING, p.state.play)
        // with no pick meanwhile the landing fill still advances into the new rows
        val lib2 = Lib(); lib2.similarAnswer = emptyList()
        val p2 = SimMusicPlayer(lib2, { now })
        p2.playQueue(listOf(t(1, "A", 50_000), t(2, "A", 50_000)), 1, Mode.RADIO, "radio")
        lib2.similarAnswer = listOf(TrackRef(50, "N50"), TrackRef(51, "N51"))
        p2.deferAsync = true
        now += 60_000; p2.advance()
        p2.flushAsync()
        assertEquals(4, p2.state.queue.size); assertEquals(2, p2.state.index); assertEquals(50, p2.state.queue[2].track.id)
    }

    // =========================================================== the player core over the sim sink
    private class Lib : wm.damage.core.windows.music.MusicLibrary {
        val played = ArrayList<String>()
        var similarAnswer: List<TrackRef> = listOf(TrackRef(50, "N50"), TrackRef(51, "N51"))
        var fail = false
        override fun stateLine() = ""
        override fun catalog() = wm.damage.core.windows.music.Catalog.EMPTY
        override fun refreshCatalog() {}
        override fun search(q: String) = emptyList<TrackRef>()
        override fun ask(request: String) = wm.damage.core.windows.music.ResolvedQueue()
        override fun similar(trackIds: List<Int>, exclude: List<Int>, n: Int): List<TrackRef> { if (fail) throw IllegalStateException("qdrant down"); return similarAnswer.filter { it.id !in exclude } }
        override fun randomLibrary(n: Int, exclude: List<Int>) = listOf(TrackRef(60, "R60"), TrackRef(61, "R61")).filter { it.id !in exclude }
        override fun playlists() = emptyList<wm.damage.core.windows.music.Playlist>()
        override fun playlistTracks(id: Int) = emptyList<TrackRef>()
        override fun savePlaylist(name: String, trackIds: List<Int>, overwrite: Boolean) = wm.damage.core.windows.music.Playlist(1, name)
        override fun renamePlaylist(id: Int, name: String) {}
        override fun deletePlaylist(id: Int) {}
        override fun setPlaylistTracks(id: Int, trackIds: List<Int>) {}
        override fun lyrics(trackId: Int) = null
        override fun searchLyrics(trackId: Int, query: String) = emptyList<wm.damage.core.windows.music.Lyrics>()
        override fun setLyrics(trackId: Int, choice: wm.damage.core.windows.music.Lyrics) {}
        override fun art(trackId: Int, px: Int): ByteArray? = null
        override fun viz(trackId: Int) = null
        override fun ytSearch(q: String) = emptyList<wm.damage.core.windows.music.YtResult>()
        override fun ytGrab(id: String) = "j"
        override fun ytStatus(job: String) = wm.damage.core.windows.music.YtJob(job)
        override fun played(trackId: Int, startedMs: Long, endedMs: Long, completed: Boolean, skipped: Boolean) { played.add("$trackId:$completed:$skipped") }
        override fun streamUrl(trackId: Int, profile: wm.damage.core.windows.music.AudioProfile) = "sim://$trackId?${profile.name}"
        override fun pretranscode(profile: wm.damage.core.windows.music.AudioProfile) = ""
        override fun rescan() = ""
        override fun addListener(l: wm.damage.core.windows.music.MusicLibrary.Listener) {}
        override fun removeListener(l: wm.damage.core.windows.music.MusicLibrary.Listener) {}
        override fun setFocused(focused: Boolean, paceMs: Long) {}
    }

    private class Events : MusicPlayer.Listener {
        val events = ArrayList<PlayerEvent>()
        override fun event(e: PlayerEvent) { events.add(e) }
    }

    /** APK 0.65, P6 item 3 (the loop-cost sweep's LC-6, step 1): a save while music plays rebuilt one JSON object per
     *  queue entry on the shell loop (1,415 entries, 191 KB on 2026-11-10), every save, though the queue had not
     *  changed — the player's 10 s tick makes a NEW snapshot list of the same entries. Fixed: the queue array is kept
     *  beside the list it was built from and reused while the lists are equal; the small wrapper is rebuilt. Unfixed:
     *  two saves 10 s apart carry two arrays. */
    @Test
    fun twoSavesOfAnUnchangedThousandEntryQueueBuildTheQueueArrayOnce() {
        var now = 1_000_000L
        val p = SimMusicPlayer(Lib(), { now })
        p.playQueue((1..1000).map { t(it, "A", 50_000_000) }, 0, Mode.QUEUE, "big")
        val list0 = p.state.queue
        val rec0 = p.persist()
        now += 10_000; p.advance()                               // the 10 s tick: a new snapshot of the same entries
        assertTrue(p.state.queue !== list0 && p.state.queue == list0, "the tick made a new list of the same entries")
        val rec1 = p.persist()
        assertNotEquals(rec0, rec1, "the position moved (the record differs and is saved)")
        val q0 = (rec0["engine"] as kotlinx.serialization.json.JsonObject)["queue"]
        val q1 = (rec1["engine"] as kotlinx.serialization.json.JsonObject)["queue"]
        assertTrue(q0 === q1, "the second save reuses the queue array the first built")
        p.next()                                                 // the index moves: the array stays, the wrapper says so
        val rec2 = p.persist()
        assertTrue((rec2["engine"] as kotlinx.serialization.json.JsonObject)["queue"] === q0, "an index change keeps the array")
        assertEquals("1", (rec2["engine"] as kotlinx.serialization.json.JsonObject)["index"].toString(), "the wrapper is rebuilt")
        p.playQueue((1..999).map { t(it, "A", 50_000_000) }, 0, Mode.QUEUE, "smaller")
        val rec3 = p.persist()
        val q3 = (rec3["engine"] as kotlinx.serialization.json.JsonObject)["queue"] as kotlinx.serialization.json.JsonArray
        assertTrue(q3 !== q0 && q3.size == 999, "a changed queue builds a new array")
    }

    @Test
    fun playerCoreTransportFillSleepBoostHoldAndSpotify() {
        var now = 1_000_000L
        val lib = Lib()
        val p = SimMusicPlayer(lib, { now }, spotify = "Spotify Song")
        val ev = Events(); p.addListener(ev)
        assertEquals(PlayState.STOPPED, p.state.play)
        // a queue in Shuffle keeps its start first; play opens + prefetches the next 3
        p.playQueue((1..5).map { t(it, "A$it", 100_000) }, 0, Mode.SHUFFLE, "five")
        assertEquals(PlayState.PLAYING, p.state.play); assertEquals(1, p.state.track!!.id)
        assertEquals(3, p.prefetched.size)
        assertTrue(ev.events.any { it is PlayerEvent.TrackChange })
        // position runs on the clock; pause freezes; seek moves
        now += 10_000; assertEquals(10_000L, p.positionMs())
        p.pause(); now += 5_000; assertEquals(10_000L, p.positionMs()); assertEquals(PlayState.PAUSED, p.state.play)
        p.play(); now += 1_000; assertEquals(11_000L, p.positionMs())
        p.seekBy(-100_000); assertEquals(0L, p.positionMs())
        // prev ≥ 3 s in restarts; at the head it restarts; next advances; a skip before 80 % is 'skipped'
        now += 5_000; p.prev(); assertEquals(0L, p.positionMs()); assertEquals(0, p.state.index)
        p.next(); assertEquals(1, p.state.index)
        assertTrue(lib.played.last().endsWith(":false:true"), lib.played.toString())
        now += 2_000; p.prev(); assertEquals(0, p.state.index)          // < 3 s in: back a track
        // the track ends on its own: completed, not skipped
        now += 100_001; p.advance(); assertEquals(1, p.state.index)
        assertTrue(lib.played.last() == "1:true:false", lib.played.toString())
        // boost goes with the track; a boost at max volume raises the loud notice
        p.setVolume(100, "test"); p.setBoost(200); assertEquals(200, p.state.boost); assertTrue(ev.events.any { it is PlayerEvent.BoostLoud })
        p.next(); assertEquals(100, p.state.boost); assertTrue(ev.events.any { it is PlayerEvent.BoostOff })
        // hold my volume: a large instant drop is the limiter → re-set; single steps are the user
        p.setVolume(80, "settings"); assertEquals(80, p.sinkVolume)
        p.observeVolume(75, "user-button"); assertEquals(75, p.state.volume)
        p.observeVolume(40, "unknown"); assertEquals(75, p.state.volume); assertEquals(75, p.sinkVolume)
        assertTrue(ev.events.any { it is PlayerEvent.LimiterUndone && it.restoredTo == 75 })
        // pacing: the 4th re-set within 10 minutes is left alone, said loudly
        p.observeVolume(40); p.observeVolume(40)
        p.observeVolume(40); assertEquals(40, p.state.volume)
        assertTrue(ev.events.any { it is PlayerEvent.LimiterKeeps })
        // the listener's notice restores too (after the window moves on)
        now += 11 * 60_000; p.setVolume(70, "settings"); p.observeVolume(30); p.onLimiterNotice("Volume lowered to a safer level"); assertEquals(70, p.state.volume)
        p.setHoldVolume(false); p.observeVolume(20); assertEquals(20, p.state.volume)
        // the radio low-water fill appends neighbours when ≤ 2 remain; the queue never ends while it can fill
        p.playQueue((1..3).map { t(it, "A", 50_000) }, 0, Mode.QUEUE, "three")
        p.setMode(Mode.RADIO)
        assertEquals(5, p.state.queue.size)          // appended at once (1 unplayed left)
        lib.fail = true
        p.playQueue((1..2).map { t(it, "A", 50_000) }, 1, Mode.RADIO, "two")
        p.next()                                       // no fill possible → the queue ends honestly
        assertEquals(PlayState.STOPPED, p.state.play)
        assertTrue(ev.events.any { it is PlayerEvent.QueueEnd })
        lib.fail = false
        // sleep: a timer deadline pauses on a tick; after-this-track stops at the end
        p.playQueue((1..3).map { t(it, "A", 50_000) }, 0, Mode.QUEUE, "s")
        p.setSleep(Sleep(Sleep.Kind.TIMER, now + 1_000))
        now += 2_000; p.advance()
        assertEquals(PlayState.PAUSED, p.state.play); assertEquals(Sleep.Kind.OFF, p.state.sleep.kind)
        assertTrue(ev.events.any { it is PlayerEvent.SleepEnded })
        p.play(); p.setSleep(Sleep(Sleep.Kind.AFTER_TRACK))
        now += 60_000; p.advance()
        assertEquals(PlayState.PAUSED, p.state.play); assertEquals(1, p.state.index)
        // a route loss after the sink already paused itself still says so (the buds-gone notice)
        p.play(); p.pause(); val n0 = ev.events.size
        p.onRouteLost("earbuds gone"); assertTrue(ev.events.drop(n0).any { it is PlayerEvent.RouteLost })
        p.stop(); p.onRouteLost("earbuds gone"); assertFalse(ev.events.drop(n0 + 1).any { it is PlayerEvent.RouteLost })   // nothing loaded: silent by design
        // persist reads the cached snapshot (the saver is not the player's thread) and round-trips the queue
        p.playQueue((1..3).map { t(it, "A", 50_000) }, 1, Mode.QUEUE, "persist")
        val rec0 = p.persist()
        val q0 = QueueEngine(); q0.fromJson(rec0["engine"] as kotlinx.serialization.json.JsonObject)
        assertEquals(p.state.queue.map { it.qid }, q0.entries.map { it.qid }); assertEquals(1, q0.index)
        // outputs: a refused one is an error, never silently "set"
        p.refuseOutput = "speaker"; p.setOutput("speaker"); assertEquals("auto", p.state.output); assertTrue(ev.events.last() is PlayerEvent.Error)
        p.setOutput("buds"); assertEquals("buds", p.state.output)
        // Spotify: a deliberate switch, then the deliberate switchback; the automatic fallback marks itself
        p.setBackend(Backend.SPOTIFY); assertEquals(Backend.SPOTIFY, p.state.backend); assertFalse(p.state.spotifyAuto); assertEquals("Spotify Song", p.state.spotify!!.title)
        p.next(); assertTrue(p.cmds.contains("spotify:next"))
        p.backToPc(); assertEquals(Backend.LIBRARY, p.state.backend)
        p.pretendPcDown(); assertEquals(Backend.SPOTIFY, p.state.backend); assertTrue(p.state.spotifyAuto); assertFalse(p.state.pcLink.up)
        assertTrue(ev.events.any { it is PlayerEvent.BackendChanged && it.automatic })
        p.pretendPcUp(); assertTrue(p.state.pcLink.up); assertEquals(Backend.SPOTIFY, p.state.backend)   // switchback is DELIBERATE
        p.backToPc(); assertEquals(Backend.LIBRARY, p.state.backend)
        // persist → restore never auto-plays, keeps the queue, index and settings
        val rec = p.persist()
        assertNotEquals(PlayState.STOPPED, p.state.play)
        assertEquals(p.state.play.name, (rec["play"] as kotlinx.serialization.json.JsonPrimitive).content)   // the truth travels (never forced to STOPPED); restore never plays
        val p2 = SimMusicPlayer(Lib(), { now })
        p2.setVolume(30, "the phone's real level")
        p2.restore(rec)
        assertEquals(PlayState.STOPPED, p2.state.play)
        assertEquals(30, p2.state.volume, "a record's volume never replaces the sink's level")
        // our own echo clears the marker even when the level already matches (no stale held level)
        p2.setHoldVolume(true)   // p turned it off above; the record carried that
        p2.setVolume(60, "settings"); p2.observeVolume(60, "broadcast"); p2.observeVolume(60, "user-button"); p2.observeVolume(35, "unknown")
        assertEquals(60, p2.state.volume, "a large drop from the held level is still the limiter")
        assertEquals(p.state.queue.map { it.qid }, p2.state.queue.map { it.qid })
        assertEquals(p.state.index, p2.state.index)
        assertEquals("buds", p2.state.output)
        assertTrue(p2.opened.isEmpty(), "a restore opens nothing")
        p2.toggle(); assertEquals(PlayState.PLAYING, p2.state.play)   // the bud tap / Play starts the staged queue
        // a fallback with the setting off is an error, not a switch
        val p3 = SimMusicPlayer(Lib(), { now }, spotify = "S"); val e3 = Events(); p3.addListener(e3)
        p3.setSpotifyFallback(false); p3.pretendPcDown(); assertEquals(Backend.LIBRARY, p3.state.backend); assertTrue(e3.events.last() is PlayerEvent.Error)
        // an open that fails is loud and leaves the state honest
        val p4 = SimMusicPlayer(object : wm.damage.core.windows.music.MusicLibrary by Lib() {
            override fun streamUrl(trackId: Int, profile: wm.damage.core.windows.music.AudioProfile) = "sim://fail/$trackId"
        }, { now }); val e4 = Events(); p4.addListener(e4)
        p4.playQueue(listOf(TrackRef(1, "fail me")), 0, Mode.QUEUE, "x")
        assertTrue(e4.events.any { it is PlayerEvent.Error }, e4.events.toString())
    }

    // =========================================================== build Q: the switch to Spotify (MUSIC.md 3, 20, 25)
    /** The window's notices, recorded: the title notice rides `title()`, the rest arrive here. */
    private class NoticeServices : wm.damage.core.shell.ShellServices {
        val notices = ArrayList<String>()
        override fun requestRender(window: wm.damage.core.shell.DamageWindow) {}
        override fun setOperation(op: String) {}
        override fun notifyInternal(source: String, body: String, urgent: Boolean,
            appId: String?, thread: String, target: String?, answer: Boolean) { notices.add(body) }
        override fun openWindow(id: String, target: String?): Boolean = false
        override fun runOnShell(action: () -> Unit) = action()
        override fun docContentWidth(): Int = 560
        override fun docContentHeight(): Int = 384
    }

    /** Q M1 (a), 2026-11-16: every open streamed from a PC that did not answer ended as a failed stream, which paused
     *  with an error and never switched. Now the player library's I/O error on a STREAMED track goes to the switch;
     *  the setting off, or a track from the cache, keeps today's behaviour (the error is said). */
    @Test
    fun aStreamThePcCannotServeSwitchesToSpotify() {
        var now = 1_000_000L
        val p = SimMusicPlayer(Lib(), { now }, spotify = "Spotify Song"); val ev = Events(); p.addListener(ev)
        val notes = ArrayList<String>(); p.journal = { notes.add(it) }
        p.playQueue((1..3).map { t(it) }, 0, Mode.QUEUE, "q")
        now += 30_000; p.advance()
        p.pretendSinkError("playback failed: ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT", sourceFailed = true)
        assertEquals(Backend.SPOTIFY, p.state.backend, "an I/O error on a streamed track switches")
        assertTrue(p.state.spotifyAuto, "the switch is the automatic one (the way back is deliberate)")
        assertTrue(ev.events.any { it is PlayerEvent.BackendChanged && it.automatic }, ev.events.toString())
        assertTrue(notes.any { it.startsWith("stall: 'T1': the stream failed") }, notes.toString())
        assertTrue(notes.any { it.startsWith("switched to Spotify (automatic)") }, notes.toString())
        // the library stopped where it was: back on the PC, a play opens the track again at its place
        p.backToPc(); p.play()
        assertEquals("1@30000", p.opened.last(), "the library resumes the track where the stream failed")

        val off = SimMusicPlayer(Lib(), { now }, spotify = "S"); val evOff = Events(); off.addListener(evOff)
        off.setSpotifyFallback(false)
        off.playQueue(listOf(t(1)), 0, Mode.QUEUE, "q")
        off.pretendSinkError("playback failed: ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", sourceFailed = true)
        assertEquals(Backend.LIBRARY, off.state.backend, "the setting off: no switch")
        assertTrue(evOff.events.last() is PlayerEvent.Error, "the setting off: the error is said")

        val cached = SimMusicPlayer(Lib(), { now }, spotify = "S"); cached.cachedTracks.add(1)
        cached.playQueue(listOf(t(1)), 0, Mode.QUEUE, "q")
        cached.pretendSinkError("playback failed: ERROR_CODE_IO_FILE_NOT_FOUND", sourceFailed = true)
        assertEquals(Backend.LIBRARY, cached.state.backend, "a track from the cache is not the PC's to serve")

        // M5: a switch that cannot start Spotify says why
        val none = SimMusicPlayer(Lib(), { now }, spotify = null); val evNone = Events(); none.addListener(evNone)
        none.playQueue(listOf(t(1)), 0, Mode.QUEUE, "q")
        none.pretendSinkError("playback failed: ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT", sourceFailed = true)
        assertEquals(Backend.LIBRARY, none.state.backend)
        assertEquals("PC unreachable — ${wm.damage.core.windows.music.PlayerCore.SPOTIFY_NOT_STARTED}",
            (evNone.events.last() as PlayerEvent.Error).detail)
    }

    /** Q M1 (b) and M2: a streamed track that gets no data for 15 s while it should play — at its open, or stalled
     *  mid-song — switches; a track from the cache plays on with the PC silent. */
    @Test
    fun aStreamWithNoDataFor15SecondsSwitchesAndACachedTrackPlaysOn() {
        var now = 1_000_000L
        // at its open: the PC holds the connection and sends nothing
        val p = SimMusicPlayer(Lib(), { now }, spotify = "S"); val ev = Events(); p.addListener(ev)
        p.pcServes = false
        p.playQueue((1..3).map { t(it) }, 0, Mode.QUEUE, "q")
        p.advance(); now += 14_000; p.advance()
        assertEquals(Backend.LIBRARY, p.state.backend, "14 s without data is still a stream that may come")
        now += 1_000; p.advance()
        assertEquals(Backend.SPOTIFY, p.state.backend, "15 s without data at the open switches")
        assertTrue(ev.events.any { it is PlayerEvent.BackendChanged && it.automatic })

        // mid-song: the stream played a minute, then the PC stopped sending
        val q = SimMusicPlayer(Lib(), { now }, spotify = "S")
        q.playQueue((1..3).map { t(it) }, 0, Mode.QUEUE, "q")
        now += 60_000; q.advance()
        q.pcStopsServing()
        q.advance(); now += 16_000; q.advance()
        assertEquals(Backend.SPOTIFY, q.state.backend, "a stall mid-song switches too")

        // M2: the cached track plays while the PC serves nothing; the switch waits for the first that cannot be served
        val c = SimMusicPlayer(Lib(), { now }, spotify = "S"); c.cachedTracks.add(1); c.pcServes = false
        c.playQueue((1..2).map { t(it, dur = 100_000) }, 0, Mode.QUEUE, "q")
        repeat(4) { c.advance(); now += 20_000 }
        assertEquals(Backend.LIBRARY, c.state.backend, "a cached track is played, never switched away from")
        now += 30_000; c.advance()                        // track 1 ends; track 2 streams and gets nothing
        c.advance(); now += 16_000; c.advance()
        assertEquals(Backend.SPOTIFY, c.state.backend, "the first track that cannot be served switches")
    }

    /** Q M3: nothing switches while nothing is playing or asked for — no notice when he merely leaves home. */
    @Test
    fun aPcThatGoesDownWhileNothingPlaysSwitchesNothingAndSaysNothing() {
        var now = 1_000_000L
        val lib = Lib()
        val p = SimMusicPlayer(lib, { now }, spotify = "S"); val ev = Events(); p.addListener(ev)
        val svc = NoticeServices()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val win = MusicWindow(FakeText(), lib, p, scope, clock = { now })
            win.onRegistered(svc)
            p.playQueue((1..3).map { t(it) }, 0, Mode.QUEUE, "q")
            now += 10_000; p.advance()
            svc.notices.clear(); ev.events.clear()
            // stopped, the queue staged: the link drops and nothing is served
            p.stop()
            p.pretendLinkDown(); p.pcServes = false
            repeat(3) { p.advance(); now += 10_000 }
            // paused on a streamed track: the link drops, the data stops, the player waits for it — nothing plays
            p.pretendPcUp(); p.pcServes = true
            p.play(); now += 10_000; p.advance(); p.pause()
            p.pretendLinkDown(); p.pcStopsServing()
            repeat(3) { p.advance(); now += 10_000 }
            assertEquals(Backend.LIBRARY, p.state.backend, "nothing switches while nothing plays")
            assertTrue(ev.events.none { it is PlayerEvent.BackendChanged || it is PlayerEvent.Error }, ev.events.toString())
            assertTrue(svc.notices.none { "Spotify" in it || "PC" in it }, "no notice: ${svc.notices}")
            assertFalse(win.title().contains("Spotify") || win.title().contains("PC"), "no title notice: '${win.title()}'")
        } finally {
            scope.cancel()
        }
    }

    /** Q M4 (his "yes to both", 2026-11-17): a Spotify he starts himself is followed, whenever he starts it — the
     *  library paused, Spotify the backend as a deliberate choice, no notice; the controls act on Spotify. */
    @Test
    fun aSpotifyHeStartsHimselfIsFollowedWithoutANotice() {
        var now = 1_000_000L
        val lib = Lib()
        val p = SimMusicPlayer(lib, { now }, spotify = "S"); val ev = Events(); p.addListener(ev)
        val notes = ArrayList<String>(); p.journal = { notes.add(it) }
        val svc = NoticeServices()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val win = MusicWindow(FakeText(), lib, p, scope, clock = { now })
            win.onRegistered(svc)
            p.playQueue((1..3).map { t(it) }, 0, Mode.QUEUE, "q")
            now += 20_000; p.advance()
            svc.notices.clear(); ev.events.clear(); p.cmds.clear()
            p.pretendSpotifySession(playing = false)          // a session that is there but not playing changes nothing
            assertEquals(Backend.LIBRARY, p.state.backend)
            p.pretendSpotifySession(playing = true, title = "His Song")
            assertEquals(Backend.SPOTIFY, p.state.backend, "his Spotify is followed")
            assertFalse(p.state.spotifyAuto, "a deliberate choice: no automatic way back is offered")
            assertEquals(listOf("pause"), p.cmds, "the library paused")
            assertEquals("His Song", p.state.spotify?.title, "the window shows Spotify's track")
            assertEquals(PlayState.PLAYING, p.state.play)
            assertTrue(ev.events.none { it is PlayerEvent.BackendChanged }, "no notice event: ${ev.events}")
            assertTrue(svc.notices.isEmpty(), "no notice: ${svc.notices}")
            assertFalse(win.title().contains("Spotify"), "no title notice: '${win.title()}'")
            assertTrue(notes.any { it.startsWith("switched to Spotify (followed") }, notes.toString())
            p.next(); assertTrue(p.cmds.contains("spotify:next"), "the controls act on Spotify")
            // a deliberate library play leaves it, as today
            p.playQueue(listOf(t(9)), 0, Mode.QUEUE, "back")
            assertEquals(Backend.LIBRARY, p.state.backend)
        } finally {
            scope.cancel()
        }
    }

    // =========================================================== lyrics math
    @Test
    fun lrcParsingAndSchedulerMath() {
        val p = LyricsSync.parse("[ar:X]\n[00:01.50][00:20.00] twice\n[00:05.00] <00:05.00> hello <00:05.50> world\n\n[01:00.1] late\nno stamp here\n")
        assertEquals(listOf(1_500L, 5_000L, 20_000L, 60_100L), p.lines.map { it.tMs })
        assertTrue(p.enhanced)
        assertEquals("hello world", p.lines[1].text)
        assertEquals(2, p.lines[1].words.size); assertEquals(5_500L, p.lines[1].words[1].tMs)
        assertEquals("twice", p.lines[2].text)
        assertEquals(-1, LyricsSync.lineAt(p.lines, 0)); assertEquals(0, LyricsSync.lineAt(p.lines, 1_500)); assertEquals(1, LyricsSync.lineAt(p.lines, 19_999)); assertEquals(3, LyricsSync.lineAt(p.lines, 999_999))
        assertEquals(1, LyricsSync.wordAt(p.lines[1], 5_600))
        // a positive device offset: the sound lags the position, so the heard line is earlier
        assertEquals(4_800L, LyricsSync.heardPos(5_000, 200))
        // next flush: line at 5 000 heard at 5 200 (offset 200) — from position 4 000 the flush is due in 5200-4000-70 = 1130 ms
        assertEquals(1_130L, LyricsSync.nextFlushDelay(p.lines, 4_000, 200, 70))
        assertEquals(0L, LyricsSync.nextFlushDelay(p.lines, 5_150, 200, 70))       // never in the past: inside a line's lead, the tick's own question
        // stage WF: the flush's callback asks from the place its paint used (the lead on the place, no display time): the line after
        assertEquals(15_000L, LyricsSync.nextFlushDelay(p.lines, 5_130 + 70, 200, 0))
        assertNull(LyricsSync.nextFlushDelay(p.lines, 70_000, 0, 70))               // nothing follows
        assertEquals(0..2, LyricsSync.window(p.lines, 0, 2, 3)); assertEquals(1..3, LyricsSync.window(p.lines, 3, 2, 3))
        assertEquals(2, LyricsSync.pages("a\nb\nc\nd\ne", 2).size + 0 - 1)
        assertTrue(LyricsSync.parse("just text").isEmpty)
    }

    /** A test's one clock and thread: what is launched on it, and each delay, runs at its own moment ([run]). */
    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    private class Ticks(@Volatile var now: Long) : kotlinx.coroutines.CoroutineDispatcher(), kotlinx.coroutines.Delay {
        private class Ev(val t: Long, val n: Long, val f: () -> Unit)
        private val q = java.util.PriorityQueue<Ev>(compareBy<Ev>({ it.t }, { it.n }))
        private var n = 0L
        fun at(t: Long, f: () -> Unit): Unit = synchronized(q) { q += Ev(t, n++, f) }
        fun armed(at: LongRange): Boolean = synchronized(q) { q.any { it.t in at } }
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) = at(now) { block.run() }
        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: kotlinx.coroutines.CancellableContinuation<Unit>) =
            at(now + timeMillis) { continuation.resumeWith(Result.success(Unit)) }
        fun run(until: Long) {
            while (true) { val e = synchronized(q) { q.peek()?.takeIf { it.t <= until }?.also { q.poll() } } ?: break; now = maxOf(now, e.t); e.f() }
            now = maxOf(now, until)
        }
    }

    /** Stage WF (review a F1): the line's repaint goes a lead ahead of its stamp, and the next is armed from the place that paint used —
     *  one render a line, not one after another through the whole lead (each takes the loop's time: 5 ms here). A player's tick
     *  inside the lead adds its own two: the card's pace and one flush at once. */
    @Test
    fun aLineChangeIsRenderedOnceWhateverItsLead() {
        val got = LinkedHashMap<String, Int>()
        for (tick in listOf(false, true)) for (lead in listOf(70L, 130L, 370L)) {
            val ticks = Ticks(1_000_000)
            val lib = TestLib()
            val player = SimMusicPlayer(lib, { ticks.now })
            player.cachedTracks += 1
            val scope = CoroutineScope(SupervisorJob() + ticks)
            try {
                val win = MusicWindow(ScalingText(), lib, player, scope, clock = { ticks.now })
                var renders = 0
                val svc = object : wm.damage.core.shell.ShellServices by MusicProbeServices {
                    override fun requestRender(window: wm.damage.core.shell.DamageWindow) { renders++; ticks.now += 5 }
                    override fun runOnShell(action: () -> Unit) = ticks.at(ticks.now, action)
                    override fun runOnShell(key: String, action: () -> Unit) = ticks.at(ticks.now, action)
                    override fun flushMs(bytes: Int): Long { assertEquals(512, bytes, "Now Playing's line change"); return lead }
                }
                win.onRegistered(svc)
                player.playQueue(listOf(lib.tracks[0].ref()), 0, Mode.QUEUE, "test")
                val zero = ticks.now - player.positionMs()
                win.onActivate(svc, wm.damage.core.shell.ActivationSource.SWITCHER)
                ticks.run(ticks.now); win.view()
                // the lyrics come from a thread of their own: their arm for the first stamp says they are in hand
                val stop = System.currentTimeMillis() + 20_000
                val arm = (zero + 1_000 - lead).let { it..it + 40 }    // each render before it took the loop 5 ms
                while (!ticks.armed(arm) && System.currentTimeMillis() < stop) { Thread.sleep(2); ticks.run(ticks.now) }
                assertTrue(ticks.armed(arm), "the first line's flush is armed (lead $lead)")
                ticks.run(zero + 4_000)
                val before = renders
                if (tick) ticks.at(zero + 5_000 - lead / 2) { player.advance() }
                ticks.run(zero + 6_500)
                got["lead $lead${if (tick) ", a tick inside it" else ""}"] = renders - before
            } finally { scope.cancel() }
        }
        println("MusicWindowTest: renders over one line change: $got")
        assertEquals(listOf(1, 1, 1), got.filterKeys { "tick" !in it }.values.toList(), "one a line change: $got")
        assertEquals(listOf(3, 3, 3), got.filterKeys { "tick" in it }.values.toList(), "a tick inside the lead adds two, whatever the lead: $got")
    }

    /** Review §29 (the live walk): the idle Now Playing caption sat at a
     *  constant 48 px under "nothing queued" and, at 130 %, inside its
     *  descenders. It is placed below the big line's MEASURED ink now. With a
     *  rasterizer whose ink follows the size, the two lines' inked rows must
     *  span both inks (less the design's 2 px overlap), not just the first. */
    @Test
    fun theIdleCaptionSitsBelowTheBigLinesInk() {
        val text = ScalingText()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val lib = TestLib()
            val win = MusicWindow(text, lib, SimMusicPlayer(lib), scope)
            val scale = wm.damage.core.text.StyleTransform(scale = 1.3)
            win.styleTransform = { scale.apply(it) }
            val v = win.view() as WindowView.CanvasView
            val g = Gray8(640, 480)
            val r = Rect(16, 34, 608, 416)
            v.paint(g, r)
            val inked = (r.y until r.bottom).count { y -> (r.x until r.right).any { x -> g[x, y] != 0 } }
            val big = text.metrics(scale.apply(FontSpec(Face.SYSTEM, 36, bold = true))).let { it.ascent + it.descent }
            val cap = text.metrics(scale.apply(FontSpec(Face.SYSTEM, 13, bold = true))).let { it.ascent + it.descent }
            // less the design's 2 px overlap and the caption's even-row snap
            assertTrue(inked >= big + cap - 4, "the caption sits below the big line's ink ($inked inked rows, big $big + caption $cap)")
        } finally {
            scope.cancel()
        }
    }

    // =========================================================== the window
    private class Rig(tmp: Path, val height: Int = 480, val lib: wm.damage.core.windows.music.MusicLibrary = TestLib(), player: MusicPlayer? = null) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = Persistence(tmp.resolve("state.json"))
        val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
        val shell = Shell(FakeText(), transport, store, null, scope)
        var skew = 0L
        val now: () -> Long = { System.currentTimeMillis() + skew }
        val player: MusicPlayer = player ?: SimMusicPlayer(lib, now)
        val win = MusicWindow(FakeText(), lib, this.player, scope, clock = now)
        init {
            if (height != 480) store.put("shell.settings", ShellSettings(heightMode = height).toJson())
            shell.register(win)
            lastRig = this
        }
        suspend fun start() { shell.start(); shell.postGesture(EvenHubMsg.EV_CLICK) }   // Main row 0 = Music
        suspend fun stop() { shell.stop(); scope.cancel() }
        fun tap() = shell.postGesture(EvenHubMsg.EV_CLICK)
        fun back() = shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
        fun down() = shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM)
        fun up() = shell.postGesture(EvenHubMsg.EV_SCROLL_TOP)
        /** The root is NOW PLAYING since 2026-09-03: a tap there IS the Music
         *  menu (the queue is a level inside it), so no cursor walk is needed. */
        /** Bounded like the outer class's — an unbounded spin in here hung the
         *  whole suite once (2026-09-03). */
        private suspend fun until(what: String, ms: Long = 20_000, cond: () -> Boolean) {
            // 0.64 R1: a miss says what the shell and the link were doing (`P4-verify.md` §5.1's instrument); built only on a miss.
            // 0.65 P7 item 10 (RD-7): decided on the answer that ended the wait ([waitUntil])
            waitUntil(ms, 20, { "did not converge: $what — ${shell.quiescenceReport()} link=${transport.state.value}" }) { cond() }
        }
        suspend fun toMenuRow() {
            until("quiescent") { shell.isQuiescent() }
        }
        /** Open the Music menu and land on the row LABELLED [label] — by name,
         *  never by counting notches, so a new menu row cannot silently move
         *  what a test selects (2026-09-03). */
        suspend fun menuPick(label: String) {
            if (!shell.menuIsOpen) {
                // the Music menu lives at the ROOT: a tap inside a level opens
                // that level's own menu, so come back up first
                // SETTLE between backs: reading levelDepth() before the loop
                // has processed the previous back over-backs, and a back at
                // depth 1 leaves the window entirely (2026-09-03)
                until("settled before backing out") { shell.isQuiescent() }
                var n = 0
                while (win.levelDepth() > 1 && n++ < 8) {
                    back()
                    until("back settled") { shell.isQuiescent() }
                }
                // BOUNDED like every other wait in this file: an unbounded
                // spin here hung the whole suite once (2026-09-03)
                until("root quiescent before the menu") { shell.isQuiescent() }
                tap()
                until("the Music menu opened for '$label' (depth ${win.levelDepth()}, title ${win.title()})") { shell.menuIsOpen }
            }
            val i = shell.menuLabels.indexOfFirst { it == label || it.startsWith(label) }
            assertTrue(i >= 0, "menu row '$label' not in ${shell.menuLabels}")
            val n = shell.menuLabels.size
            repeat((i - shell.menuCursor).mod(n)) { down() }
            tap()
        }
        suspend fun backToMain() {
            var n = 0
            while (shell.currentWindowId() != null && n++ < 10) { back(); delay(150) }
        }
    }

    /** A small catalog-backed library for the window (the desktop's ScriptedMusic shape, in core). */
    internal class TestLib : wm.damage.core.windows.music.MusicLibrary {
        val ops = ArrayList<String>()
        val tracks = listOf(
            wm.damage.core.windows.music.TrackMeta(1, "Time", "Pink Floyd", "Dark Side", 413_000, 4, 1, 1973, listOf("rock"), listOf("reflective"), hasLyrics = true, folder = "Library/PF"),
            wm.damage.core.windows.music.TrackMeta(2, "Money", "Pink Floyd", "Dark Side", 382_000, 6, 1, 1973, listOf("rock"), emptyList(), folder = "Library/PF"),
            wm.damage.core.windows.music.TrackMeta(3, "Dragula", "Rob Zombie", "Hellbilly", 222_000, 3, 1, 1998, listOf("metal"), listOf("aggressive"), folder = "Library/RZ"),
            wm.damage.core.windows.music.TrackMeta(4, "Superbeast", "Rob Zombie", "Hellbilly", 220_000, 2, 1, 1998, listOf("metal"), emptyList(), folder = "Library/RZ"),
        )
        @Volatile var cat = wm.damage.core.windows.music.Catalog("c1", 1, tracks,
            listOf(wm.damage.core.windows.music.Artist("Pink Floyd", 2, 1), wm.damage.core.windows.music.Artist("Rob Zombie", 2, 1)),
            listOf(wm.damage.core.windows.music.Album("Dark Side", "Pink Floyd", 2, 1973), wm.damage.core.windows.music.Album("Hellbilly", "Rob Zombie", 2, 1998)),
            listOf(wm.damage.core.windows.music.Playlist(7, "Hard Stuff", "manual", false, 2), wm.damage.core.windows.music.Playlist(8, "Rules", "rule", true, 1)),
            listOf(wm.damage.core.windows.music.VocabTerm("rock", "genre", 2), wm.damage.core.windows.music.VocabTerm("metal", "genre", 2)), listOf(3, 1))
        val listeners = java.util.concurrent.CopyOnWriteArrayList<wm.damage.core.windows.music.MusicLibrary.Listener>()
        override fun stateLine() = ""
        override fun catalog() = cat
        override fun refreshCatalog() { ops.add("refresh") }
        override fun search(q: String) = tracks.filter { it.title.contains(q, true) }.map { it.ref() }
        /** P4aF: while set, an act of the library's fails with these words. */
        @Volatile var refuse: String? = null
        override fun ask(request: String) = if (refuse?.let { throw IllegalStateException(it) } ?: request.contains("metal").also { ops.add("ask:$request") }) wm.damage.core.windows.music.ResolvedQueue(listOf(tracks[2].ref(), tracks[3].ref()), "vocab", "metal", "lane vocab [metal]: 2 matched → 2 queued")
            else wm.damage.core.windows.music.ResolvedQueue(emptyList(), "empty", request, "no library match for \"$request\" (all lanes)")
        override fun similar(trackIds: List<Int>, exclude: List<Int>, n: Int) = tracks.map { it.ref() }.filter { it.id !in exclude }.take(n)
        override fun randomLibrary(n: Int, exclude: List<Int>) = tracks.map { it.ref() }.filter { it.id !in exclude }.take(n)
        override fun playlists() = cat.playlists
        override fun playlistTracks(id: Int) = when (id) { 7 -> listOf(tracks[2].ref(), tracks[3].ref()); 8 -> listOf(tracks[0].ref()); else -> throw IllegalStateException("no playlist $id") }
        override fun savePlaylist(name: String, trackIds: List<Int>, overwrite: Boolean): wm.damage.core.windows.music.Playlist { ops.add("save:$name:$trackIds:$overwrite"); return wm.damage.core.windows.music.Playlist(9, name, count = trackIds.size) }
        override fun renamePlaylist(id: Int, name: String) { ops.add("rename:$id:$name") }
        override fun deletePlaylist(id: Int) { refuse?.let { throw IllegalStateException(it) }; ops.add("delete:$id") }
        override fun setPlaylistTracks(id: Int, trackIds: List<Int>) { if (id == 8) throw IllegalStateException("adaptive playlist"); ops.add("set:$id:$trackIds") }
        override fun lyrics(trackId: Int) = if (trackId == 1) wm.damage.core.windows.music.Lyrics("lrclib", "[00:01.00] one\n[00:05.00] two\n[00:09.00] three") else null
        override fun searchLyrics(trackId: Int, query: String) = listOf(wm.damage.core.windows.music.Lyrics("netease", "[00:01.00] x", null, "found · netease"))
        override fun setLyrics(trackId: Int, choice: wm.damage.core.windows.music.Lyrics) { ops.add("lyrics.set:$trackId:${choice.source}") }
        override fun art(trackId: Int, px: Int): ByteArray? = if (trackId == 1) ByteArray(px * px / 2) { 0x99.toByte() } else null
        override fun viz(trackId: Int) = null
        override fun ytSearch(q: String) = listOf(wm.damage.core.windows.music.YtResult("v1", "$q video", "chan", 180, "u"))
        override fun ytGrab(id: String): String { ops.add("grab:$id"); return "j1" }
        override fun ytStatus(job: String) = wm.damage.core.windows.music.YtJob(job, "grab", "done", 100, 4)
        override fun played(trackId: Int, startedMs: Long, endedMs: Long, completed: Boolean, skipped: Boolean) {}
        override fun streamUrl(trackId: Int, profile: wm.damage.core.windows.music.AudioProfile) = "sim://$trackId"
        override fun pretranscode(profile: wm.damage.core.windows.music.AudioProfile) = "building"
        override fun rescan() = "rescan: 4 files"
        override fun addListener(l: wm.damage.core.windows.music.MusicLibrary.Listener) { listeners.addIfAbsent(l) }
        override fun removeListener(l: wm.damage.core.windows.music.MusicLibrary.Listener) { listeners.remove(l) }
        override fun setFocused(focused: Boolean, paceMs: Long) { ops.add("focus:$focused") }
        fun grabDone() { for (l in listeners) l.ytJob(wm.damage.core.windows.music.YtJob("j1", "Grabbed", "done", 100, 4)) }
    }

    private fun grammar(height: Int): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-music-win-$height")
        val lib = TestLib()
        val r = Rig(tmp, height, lib)
        val player = r.player as SimMusicPlayer
        try {
            r.start()
            awaitTrue("music opens empty") { r.win.title() == "music" && r.shell.currentWindowId() == "music" }
            assertEquals("idle", r.win.summary().line)
            assertTrue(lib.ops.contains("focus:true"))
            // the ROOT is Now Playing (2026-09-03): a tap opens the Music menu
            // → Browse → Artists → Pink Floyd → All tracks → Play now
            r.menuPick("Browse"); awaitTrue("browse") { r.win.title() == "browse" }
            r.tap(); awaitTrue("artists") { r.win.title() == "artists" }
            r.tap(); awaitTrue("artist") { r.win.title() == "Pink Floyd" }
            r.tap(); awaitTrue("set menu") { r.shell.menuIsOpen && r.shell.menuTitle == "Pink Floyd" }
            r.tap()                                                   // Play now
            awaitTrue("playing") { player.state.play == PlayState.PLAYING && player.state.queue.size == 2 }
            assertEquals(1, player.state.track!!.id)
            awaitTrue("the summary follows the player") { r.win.summary().line.startsWith("playing · Time") }
            repeat(3) { r.back() }
            awaitTrue("back at Now Playing") { r.win.title() == "now playing" && r.win.levelDepth() == 1 }
            // the queue is a LEVEL now: open it from the menu, and the cursor
            // rests on the current entry; the row menu opens with Pause first
            r.menuPick("Queue")
            awaitTrue("the queue level") { r.win.title().startsWith("queue 1/2") && r.win.levelDepth() == 2 }
            r.tap(); awaitTrue("entry menu") { r.shell.menuIsOpen && r.shell.menuTitle == "Time" }
            r.tap(); awaitTrue("paused") { player.state.play == PlayState.PAUSED }
            // the second row: Play from here
            r.down(); r.tap(); awaitTrue("row 2 menu") { r.shell.menuIsOpen && r.shell.menuTitle == "Money" }
            r.tap(); awaitTrue("play from here") { player.state.index == 1 && player.state.play == PlayState.PLAYING }
            // one up from the top wraps to the Music menu; Ask via the keyboard (a replica line commits the draft)
            r.menuPick("Ask")
            awaitTrue("keyboard") { r.shell.keyboardIsOpen && r.shell.keyboardTitle == "ask for music" }
            r.transport.injectText("hard metal")
            awaitTrue("the ask played the vocab lane") { player.state.label == "metal" && player.state.queue.size == 2 && player.state.track!!.id == 3 }
            assertTrue(lib.ops.contains("ask:hard metal"))
            // Lyrics: the current track has none → the honest line
            r.menuPick("Lyrics")
            awaitTrue("lyrics level") { r.win.title() == "lyrics" && r.win.levelDepth() == 2 }
            r.back(); awaitTrue("back from lyrics") { r.win.levelDepth() == 1 }
            // Seek: rest on +10 s; tap seeks
            r.menuPick("Seek")
            awaitTrue("seek") { r.win.title() == "seek" }
            r.tap(); awaitTrue("sought +10 s") { player.positionMs() >= 10_000 }
            r.back()
            // Playlists → Hard Stuff → Play at random (a replace while playing CONFIRMS)
            r.menuPick("Playlists")
            awaitTrue("playlists") { r.win.title() == "playlists" }
            r.tap(); awaitTrue("playlist rows") { r.win.title() == "Hard Stuff" && r.win.saveState()["stack"]!!.jsonArray.size == 3 }
            awaitTrue("rows loaded") { r.shell.isQuiescent() }
            r.tap(); awaitTrue("replace confirm") { r.shell.menuIsOpen && r.shell.menuTitle == "Replace the queue?" }
            r.down(); r.tap()
            awaitTrue("played at random") { player.state.label == "Hard Stuff" && player.state.mode == Mode.SHUFFLE }
            r.up(); r.tap(); awaitTrue("playlist menu") { r.shell.menuIsOpen && r.shell.menuTitle == "Hard Stuff" }
            r.back()
            // Save queue as playlist: an existing name asks TWICE
            r.back(); r.back(); awaitTrue("back at Now Playing") { r.win.levelDepth() == 1 }
            r.menuPick("Save queue as playlist")
            awaitTrue("name keyboard") { r.shell.keyboardIsOpen && r.shell.keyboardTitle == "playlist name" }
            r.transport.injectText("hard stuff")
            awaitTrue("first confirm") { r.shell.menuIsOpen && r.shell.menuConfirm?.second == false && r.shell.menuTitle == "Replace the playlist?" }
            assertTrue(lib.ops.none { it.startsWith("save:") })
            r.down(); r.tap()
            awaitTrue("second confirm") { r.shell.menuIsOpen && r.shell.menuConfirm?.second == true }
            r.down(); r.tap()
            awaitTrue("saved over") { lib.ops.any { it.startsWith("save:hard stuff:[") && it.endsWith("]:true") } }
            // a YouTube result grab stages a confirm; the done push offers the track
            r.menuPick("Browse")
            awaitTrue("browse 2") { r.win.title() == "browse" }
            repeat(7) { r.down() }; r.tap()                            // YouTube
            awaitTrue("yt keyboard") { r.shell.keyboardIsOpen && r.shell.keyboardTitle == "search youtube" }
            r.transport.injectText("dragula live")
            awaitTrue("yt results") { r.win.title() == "youtube" && r.shell.isQuiescent() }
            r.tap(); awaitTrue("grab confirm") { r.shell.menuIsOpen && r.shell.menuTitle == "Grab from YouTube?" }
            assertTrue(lib.ops.none { it.startsWith("grab:") })
            r.down(); r.tap(); awaitTrue("grab started") { lib.ops.contains("grab:v1") }
            lib.grabDone()
            awaitTrue("the finished grab is offered") { r.shell.menuIsOpen && (r.shell.menuTitle ?: "").startsWith("added ") }
            r.back()
            // deep links: t:<queued id> lands on the row; pl:<id> opens the playlist; a gone id refuses
            val links = java.util.concurrent.CopyOnWriteArrayList<String>()
            r.shell.services.runOnShell {
                for (t in listOf("t:3", "pl:7", "t:999", "pl:999")) links.add("$t=" + try { r.win.open(t) } catch (e: Throwable) { "threw ${e.message}" })
            }
            awaitTrue("deep links answered") { links.size == 4 }
            assertEquals(listOf("t:3=true", "pl:7=true", "t:999=false", "pl:999=false"), links.toList())
            awaitTrue("pl deep link (title was '${r.win.title()}', depth ${r.win.levelDepth()})") { r.win.title() == "Hard Stuff" }
            // the track-change notice fires only while the window is NOT on screen
            r.backToMain()
            awaitTrue("at Main") { r.shell.currentWindowId() == null }
            player.next()
            awaitTrue("track change notice") { r.shell.notifications.active && r.shell.notifications.current?.body?.startsWith("playing · ") == true }
            assertTrue(r.win.dirty)
            // the mirror rule: Music Mode is not available on this host → said, not silent (the exclusive shell lands with M3)
            r.stop()
        } catch (e: Throwable) {
            r.stop(); throw e
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    /**
     * POP P4s (D96): Music's confirms are the one confirm. Each rests on Cancel, where a tap calls nothing; a name is whole in
     * its case; the act is the call it always was, on what the box named. Deleting a playlist and replacing one ask
     * twice, and a close between the steps forgets the first. The test library and the model player; no audio. Seen
     * red on `fe166830` by the boxes' shape only (names in their titles, a third row at the second step); with the shape
     * checks printed there it is green: the rest, the two steps, the forgotten first and the calls stood. What it
     * proves of them is its rows': the delete and the save-over asked once, the save's rows read at the act, and the clear,
     * the replace and the grab unasked (`P4s-music-…`, `P4aF-music-…`).
     */
    @Test
    fun musicConfirmsRestOnCancelAndActOnWhatTheyNamed_P4s(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-music-confirm")
        val lib = TestLib()
        val long = "Hard Stuff Of The Long Name " + "Case Kept ".repeat(6) + "x".repeat(50)
        val base = lib.cat
        lib.cat = base.copy(playlists = base.playlists.map { if (it.id == 7) it.copy(name = long) else it })
        val r = Rig(tmp, 480, lib)
        val h = ConfirmHands(r.shell)
        val player = r.player as SimMusicPlayer
        val acts = { lib.ops.filter { o -> listOf("ask:", "save:", "delete:", "grab:").any { o.startsWith(it) } } }
        fun queue() = player.state.queue.map { it.track.id }
        suspend fun playlist(menu: String) {                    // the playlist level's own menu: its wrap-end row
            r.shell.services.runOnShell { r.win.open("pl:7") }
            r.awaitIdle("the playlist and its rows") {           // stage FLK3B: one evaluation on the loop ([waitIdle])
                r.win.title().startsWith("Hard") && ((r.win.view() as? WindowView.ListView)?.rowCount?.invoke() ?: 0) >= 4
            }
            h.up(1); h.tap(); h.pick(menu)
        }
        try {
            r.start()
            awaitTrue("music opens") { r.win.title() == "music" && r.shell.isQuiescent() }

            // a typed line = an Ask: outbound, staged
            r.transport.injectText("Some Metal please")
            val q = h.asked("the typed ask"); h.rest("the typed ask")
            assertEquals(emptyList(), acts(), "a tap at rest asks nothing")
            h.one(q, "Ask for music?", "Ask", false, "Some Metal please")
            r.transport.injectText("Some Metal please"); h.asked("again"); h.act()
            awaitTrue("asked") { acts().isNotEmpty() }
            assertEquals(listOf("ask:Some Metal please"), acts())

            // clear the queue
            player.playQueue(listOf(t(1), t(2)), 0, Mode.QUEUE, "Q One")
            awaitTrue("playing") { queue() == listOf(1, 2) && player.state.play == PlayState.PLAYING }
            r.menuPick("Clear queue")
            val c = h.asked("the clear"); h.rest("the clear")
            assertEquals(listOf(1, 2), queue(), "a tap at rest clears nothing")
            h.one(c, "Clear the queue?", "Clear", false, "2 tracks")
            r.menuPick("Clear queue"); h.asked("the clear"); h.act()
            awaitTrue("cleared") { queue().isEmpty() }

            // replace the queue while something plays
            player.playQueue(listOf(t(1), t(2)), 0, Mode.QUEUE, "Q One")
            awaitTrue("playing again") { queue() == listOf(1, 2) && player.state.play == PlayState.PLAYING }
            playlist("Play at random")
            val rep = h.asked("the replace"); h.rest("the replace")
            assertEquals(listOf(1, 2), queue(), "a tap at rest replaces nothing")
            h.one(rep, "Replace the queue?", "Replace", false, long)
            playlist("Play at random"); h.asked("the replace"); h.act()
            awaitTrue("replaced") { queue().sorted() == listOf(3, 4) && player.state.mode == Mode.SHUFFLE && player.state.label == long }

            // save the queue over the playlist: twice
            lib.ops.clear()
            playlist("Save queue over this")
            val sv = h.asked("the save"); h.rest("the save")
            assertEquals(emptyList(), acts(), "a tap at rest saves nothing")
            playlist("Save queue over this"); h.asked("the save"); h.act()
            h.again("the save", acts)
            h.one(sv, "Replace the playlist?", "Replace", true, long)
            h.back()
            playlist("Save queue over this")
            assertEquals(false, h.asked("anew").confirm?.second, "the close forgot the first step")
            h.act(); h.again("the save anew", acts)
            val want = queue()
            // the queue moves on under the box: what is saved is what the box counted
            player.playQueue(listOf(t(1)), 0, Mode.QUEUE, "Q Three"); awaitTrue("the queue moved") { queue() == listOf(1) }
            h.settle("the queue moved")
            h.act()
            awaitTrue("saved over") { acts().isNotEmpty() }
            assertEquals(listOf("save:$long:$want:true"), acts(), "what the box was asked about, once")
            lib.ops.clear()

            // delete the playlist: twice
            playlist("Delete")
            val d = h.asked("the delete"); h.rest("the delete")
            assertEquals(emptyList(), acts(), "a tap at rest deletes nothing")
            playlist("Delete"); h.asked("the delete"); h.act(); h.again("the delete", acts)
            h.one(d, "Delete the playlist?", "Delete", true, long)
            h.back()
            playlist("Delete")
            assertEquals(false, h.asked("anew").confirm?.second, "the close forgot the first step")
            h.act(); h.again("the delete anew", acts); h.act()
            awaitTrue("deleted") { acts() == listOf("delete:7") }

            // a grab from YouTube: outbound, once
            lib.ops.clear()
            r.menuPick("Browse"); awaitTrue("browse") { r.win.title() == "browse" && r.shell.isQuiescent() }
            h.down(7); h.tap()
            awaitTrue("yt keyboard") { r.shell.keyboardIsOpen && r.shell.keyboardTitle == "search youtube" }
            r.transport.injectText("Dragula Live")
            awaitTrue("yt results") { r.win.title() == "youtube" && r.shell.isQuiescent() }
            h.tap()
            val g = h.asked("the grab"); h.rest("the grab")
            assertEquals(emptyList(), acts(), "a tap at rest grabs nothing")
            h.one(g, "Grab from YouTube?", "Grab and add", false, "Dragula Live video", "chan")
            h.tap(); h.asked("the grab"); h.act()
            awaitTrue("grabbed") { acts() == listOf("grab:v1") }
            r.stop()
        } catch (e: Throwable) {
            r.stop(); throw e
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    /**
     * P4aF (D110 item 3): an act that failed is an answer notice with the library's own words, as Files' and Torrents' are: a
     * playlist's delete, a typed ask. Red on `9fba16df`: no notice, only the title line for its seconds.
     */
    @Test
    fun aFailedMusicActIsSaidAsAnAnswer_P4aF(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-music-failed")
        val lib = TestLib()
        val r = Rig(tmp, 480, lib)
        val h = ConfirmHands(r.shell)
        try {
            r.start()
            awaitTrue("music opens") { r.win.title() == "music" && r.shell.isQuiescent() }
            lib.refuse = "no such playlist: 7"
            r.shell.services.runOnShell { r.win.open("pl:7") }
            r.awaitIdle("the playlist and its rows") {           // stage FLK3B: one evaluation on the loop ([waitIdle])
                r.win.title().startsWith("Hard") && ((r.win.view() as? WindowView.ListView)?.rowCount?.invoke() ?: 0) >= 4
            }
            h.up(1); h.tap(); h.pick("Delete"); h.asked("the delete"); h.act(); h.asked("the delete, again"); h.act()
            h.said("deleting failed", "no such playlist: 7")
            lib.refuse = "the PC has no answer"
            r.transport.injectText("Some metal please"); h.asked("the typed ask"); h.act()
            h.said("asking failed", "the PC has no answer")
            r.stop()
        } catch (e: Throwable) {
            r.stop(); throw e
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    @Test fun windowGrammarAt480() = grammar(480)
    @Test fun windowGrammarAt288() = grammar(288)

    @Test
    fun persistenceRoundTripKeepsThePlayerRecordAndTheLevel(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-music-persist")
        val lib = TestLib()
        val r = Rig(tmp, 480, lib)
        val player = r.player as SimMusicPlayer
        try {
            r.start()
            awaitTrue("music opens") { r.shell.currentWindowId() == "music" }
            player.playQueue(lib.tracks.map { it.ref() }, 2, Mode.QUEUE, "all")
            awaitTrue("playing") { r.win.summary().line.startsWith("playing · Dragula") }
            // the root is Now Playing (2026-09-03): the CURRENT track's info is
            // a Music-menu row, picked by name
            r.menuPick("Track info")
            awaitTrue("info") { r.win.title() == "track" && r.win.levelDepth() == 2 }
            val saved = r.win.saveState()
            checkNotNull(r.win.saveSubState()["player"]) { "the player's record is reported" }
            assertEquals("INFO", saved["stack"]!!.jsonArray[1].jsonObject["kind"]?.jsonPrimitive?.contentOrNull)
            assertEquals("3", saved["stack"]!!.jsonArray[1].jsonObject["key"]?.jsonPrimitive?.contentOrNull)
            r.stop()
            // a NEW shell over the same store: the level returns; the queue is STAGED (never auto-played)
            val r2 = Rig(tmp, 480, TestLib())
            r2.shell.start()
            awaitTrue("info restored") { r2.win.title() == "track" && r2.win.levelDepth() == 2 }
            val p2 = r2.player as SimMusicPlayer
            awaitTrue("queue restored, staged") { p2.state.queue.size == 4 && p2.state.index == 2 && p2.state.play == PlayState.STOPPED }
            awaitTrue("the summary reads the staged queue") { r2.win.summary().line.contains("queued") }
            r2.stop()
            // S1-4 K: the desktop mirror is gone (the PC plays through its own player on the record)
        } catch (e: Throwable) {
            r.stop(); throw e
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }
}
