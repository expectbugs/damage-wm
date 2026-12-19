package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Pack
import wm.damage.core.shell.PopoverDim
import wm.damage.core.shell.Shell
import wm.damage.core.shell.WindowLanes
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm
import wm.damage.core.windows.music.Lyrics
import wm.damage.core.windows.music.LyricsSync
import wm.damage.core.windows.music.Mode
import wm.damage.core.windows.music.MusicGlasses
import wm.damage.core.windows.music.MusicMotion
import wm.damage.core.windows.music.MusicWindow
import wm.damage.core.windows.music.PlayState
import wm.damage.core.windows.music.SimMusicPlayer
import wm.damage.core.windows.music.TrackMeta
import wm.damage.core.windows.music.TrackRef
import wm.damage.core.wire.AaFrame
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.wire.Pb
import wm.damage.core.wire.SettingsMsg

/**
 * Music's motion update, stage L, through the real shell, Music's presenter and the firmware model at ladder stage 5 on a
 * 256 KiB session (and at stage 4, where nothing of it runs): the bar on Now Playing is a held lane — its area written
 * and counted, a chain open in slots 0 and 1, the glasses growing the bar while the phone writes nothing into it (the
 * lens's shadow under the bar stays the chain's start while the window's own bar moves on), the elapsed time painted
 * each second — and a pause ends it, the panel then the truth everywhere. One clock: the player's, the window's and the
 * model's engine read the same one.
 */
/** A packed lens buffer's bytes inside [box] (whole bytes: two pixels each). */
private fun cut(packed: ByteArray, box: Rect): ByteArray {
    val stride = (Geometry.PANEL_W + 1) / 2
    val o = java.io.ByteArrayOutputStream()
    for (y in box.y until box.bottom) o.write(packed, y * stride + box.x / 2, (box.w + 1) / 2)
    return o.toByteArray()
}

/** Stage SF2 (`MM-S-V2-review.md` 1): RIGHT's [strip] at every panel change from [watch] to [stop] — a picture only when it
 *  differs from the last — each with whether an instance of the chain that was open at the watch's start ([watch]'s tags,
 *  taken on the loop together with the change that ends it) was still open on RIGHT at that present. */
private class StripRec(val sim: GlassFirmwareSim, val strip: Rect, private val clock: () -> Long) : GlassFirmwareSim.SimDiag {
    class Pic(val atMs: Long, val bytes: ByteArray, val oldOpen: Boolean)
    @Volatile private var old: Set<Int>? = null
    @Volatile var t0 = 0L
    val pics = java.util.concurrent.CopyOnWriteArrayList<Pic>()
    fun watch(oldTags: Set<Int>) { t0 = clock(); old = oldTags }
    fun stop() { old = null }
    override fun event(kind: String, detail: String) {}
    override fun notify(arm: Arm, packet: ByteArray) {}
    override fun panelChanged(arm: Arm) {
        val o = old ?: return
        if (arm != Arm.RIGHT) return
        val c = cut(sim.right.panel.copyOf(), strip)
        if (pics.isNotEmpty() && pics.last().bytes.contentEquals(c)) return
        pics += Pic(clock(), c, (0 until 4).any { s -> sim.motionTagIn(Arm.RIGHT, s)?.let { it in o } == true })
    }
    /** The pictures from the first with nothing of the old chain open on RIGHT: what the panel showed after its close. */
    fun afterClose(): List<Pic> = pics.dropWhile { it.oldOpen }
}

/** MUS-V1cF: each lens's [strip] at every panel change while a lane's chain is open on that lens — a picture only when it differs
 *  from that lens's last, the first one at the attach only noted (the phone never writes a held strip, so each kept picture is a
 *  step the engine drew). Called by the model under its own lock. */
private class LensRec(val sim: GlassFirmwareSim, val strip: Rect) : GlassFirmwareSim.SimDiag {
    private val last = arrayOfNulls<ByteArray>(2)
    val pics = List(2) { java.util.concurrent.CopyOnWriteArrayList<ByteArray>() }
    override fun event(kind: String, detail: String) {}
    override fun notify(arm: Arm, packet: ByteArray) {}
    override fun panelChanged(arm: Arm) {
        val k = if (arm == Arm.LEFT) 0 else 1
        val c = cut((if (k == 0) sim.left else sim.right).panel, strip)
        if (c.contentEquals(last[k])) return
        val first = last[k] == null
        last[k] = c
        if (!first && (0..1).any { s -> sim.motionTagIn(arm, s)?.let { it and 0xF000 == WindowLanes.TAG } == true }) pics[k] += c
    }
}

/** The places in [from]..[to] (5-ms steps, one pixel of Scope's pan) at which [viz]'s own paint of [strip] with [data] is
 *  exactly the picture [pic] (`cut`'s bytes; [strip] starts on an even column). Scope's by default; MUS-V1b: Meter's. */
private fun scopePlaces(pic: ByteArray, strip: Rect, data: wm.damage.core.windows.music.VizData, from: Long, to: Long,
                        viz: wm.damage.core.windows.music.VizRenderer = wm.damage.core.windows.music.ScopeViz): List<Long> {
    check(strip.x % 2 == 0) { "the strip starts on an even column: $strip" }
    val rowB = (strip.w + 1) / 2
    val g = wm.damage.core.gfx.Gray8(Geometry.PANEL_W, Geometry.PANEL_H)
    val out = ArrayList<Long>()
    var q = from
    while (q <= to) {
        g.fillRect(strip, 0)
        viz.paint(g, strip, data, q)
        val same = (0 until strip.h).all { y -> (0 until strip.w).all { x ->
            val b = pic[y * rowB + (x shr 1)].toInt() and 0xFF
            (if (x and 1 == 0) b shr 4 else b and 0x0F) == Pack.level(g[strip.x + x, strip.y + y]) } }
        if (same) out += q
        q += 5
    }
    return out
}

/** The journal's submit records in [lines] with an op whose box meets [r]. */
private fun submitsMeeting(lines: List<String>, r: Rect): List<String> {
    val box = Regex("\"box\":\"\\((-?\\d+),(-?\\d+) (\\d+)x(\\d+)\\)\"")
    return lines.filter { "\"ev\":\"submit\"" in it && box.findAll(it).any { m ->
        val (x, y, w, h) = m.destructured; Rect(x.toInt(), y.toInt(), w.toInt(), h.toInt()).overlaps(r) } }
}

class MusicLaneShellTest {

    internal class Lib : wm.damage.core.windows.music.MusicLibrary {
        val tracks = listOf(
            TrackMeta(1, "Short", "A", "B", 40_000, 4, 1, 2020, listOf("rock")),
            TrackMeta(2, "Shorter", "A", "B", 15_000, 6, 1, 2020, listOf("rock")),
        )
        val cat = wm.damage.core.windows.music.Catalog("c1", 1, tracks)
        override fun stateLine() = ""
        override fun catalog() = cat
        override fun refreshCatalog() {}
        override fun search(q: String) = emptyList<TrackRef>()
        override fun ask(request: String) = wm.damage.core.windows.music.ResolvedQueue()
        override fun similar(trackIds: List<Int>, exclude: List<Int>, n: Int) = emptyList<TrackRef>()
        override fun randomLibrary(n: Int, exclude: List<Int>) = emptyList<TrackRef>()
        override fun playlists() = emptyList<wm.damage.core.windows.music.Playlist>()
        override fun playlistTracks(id: Int) = emptyList<TrackRef>()
        override fun savePlaylist(name: String, trackIds: List<Int>, overwrite: Boolean) = wm.damage.core.windows.music.Playlist(1, name)
        override fun renamePlaylist(id: Int, name: String) {}
        override fun deletePlaylist(id: Int) {}
        override fun setPlaylistTracks(id: Int, trackIds: List<Int>) {}
        /** Stage S: the lyrics and the RMS envelope a test hands the window (none by default), and the listeners it told. */
        @Volatile var lyricsFor: (Int) -> wm.damage.core.windows.music.Lyrics? = { null }
        @Volatile var vizFor: (Int) -> wm.damage.core.windows.music.VizData? = { null }
        val listeners = java.util.concurrent.CopyOnWriteArrayList<wm.damage.core.windows.music.MusicLibrary.Listener>()
        override fun lyrics(trackId: Int): wm.damage.core.windows.music.Lyrics? = lyricsFor(trackId)
        override fun searchLyrics(trackId: Int, query: String) = emptyList<wm.damage.core.windows.music.Lyrics>()
        override fun setLyrics(trackId: Int, choice: wm.damage.core.windows.music.Lyrics) {}
        override fun art(trackId: Int, px: Int): ByteArray? = ByteArray(px * px / 2) { 0x77 }
        override fun viz(trackId: Int): wm.damage.core.windows.music.VizData? = vizFor(trackId)
        override fun ytSearch(q: String) = emptyList<wm.damage.core.windows.music.YtResult>()
        override fun ytGrab(id: String) = "j"
        override fun ytStatus(job: String) = wm.damage.core.windows.music.YtJob(job)
        override fun played(trackId: Int, startedMs: Long, endedMs: Long, completed: Boolean, skipped: Boolean) {}
        override fun streamUrl(trackId: Int, profile: wm.damage.core.windows.music.AudioProfile) = "sim://$trackId"
        override fun pretranscode(profile: wm.damage.core.windows.music.AudioProfile) = ""
        override fun rescan() = ""
        override fun addListener(l: wm.damage.core.windows.music.MusicLibrary.Listener) { listeners += l }
        override fun removeListener(l: wm.damage.core.windows.music.MusicLibrary.Listener) { listeners -= l }
        override fun setFocused(focused: Boolean, paceMs: Long) {}
    }

    /** [vt]: the rig's one clock — the test's scheduler inside [virtualTest], else the system's. */
    private class Rig(stage: Int, val vt: RigTime = RigTime.current()) {
        val scope = vt.newScope()
        val tmp = Files.createTempDirectory("damage-mml")
        /** The one clock the player, the window and the engine read. */
        val clock: () -> Long = vt::millis
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = 0xdff }
        val t = RefusingStartRig(sim, scope, clock = clock, c1StageFile = tmp.resolve("c1-stage").also { f ->
            Files.writeString(f, wm.damage.core.transport.LadderRecord(stage = stage, sessionKib = 256).encode()) }).also { it.eventClock = clock }
        val journal = tmp.resolve("journal.jsonl")
        val ct = wm.damage.core.comp.CachedText(DigitText())
        val shell = Shell(ct, t, vt.persistence(tmp.resolve("state.json")), journal, scope, vt) { Shell.LocalClock(12, 0, "12:00", "PM") }
        val lib = Lib()
        val player = SimMusicPlayer(lib, clock)
        /** Music draws with the shell's text, as the hosts hand it (cached glyph runs while Cached text is on — the time
         *  digits beside the bar go as such, which the transport reads as reaching the panel's edges). */
        val win = MusicWindow(ct, lib, player, scope, clock = clock, io = vt.io, recordExecutor = vt.recordExecutor)

        init {
            shell.register(win)
            t.devProbe("c1", "$stage")
            scope.launch { while (true) { synchronized(sim) { val now = clock(); for (a in Arm.entries) sim.conformanceWake(a, now) }; delay(4) } }  // the time read in the wake's own hold of the model's lock (C3 CKA)
        }

        fun notes(kind: String): List<String> = if (!Files.exists(journal)) emptyList() else Files.readAllLines(journal)
            .filter { "\"ev\":\"note\",\"kind\":\"$kind\"" in it }.map { it.substringAfter("\"detail\":\"").substringBefore("\"") }

        suspend fun until(what: String, maxMs: Long = 30_000, cond: () -> Boolean) =
            vt.until(maxMs, { "$what — lane ${notes("lane").takeLast(5)}; ${onLoop { shell.lanesForTest() }}; ${shell.quiescenceReport()}" }, cond)

        fun <T> onLoop(block: () -> T): T = vt.onLoop(shell, { shell.quiescenceReport() }, block)

        /** Up at 480 with Cached text on, Music open at Now Playing, a track playing. [mainOffered] (stage SBF): Music opens
         *  only once Main's list has been offered on the glasses (the list's rules then hold a record for slot 0). */
        suspend fun up(mainOffered: Boolean = false) {
            shell.start(); until("start") { shell.isQuiescent() }
            shell.updateSettings { it.copy(heightMode = 480, cachedText = "on") }
            until("the atlas goes live") { shell.cachedTextActive && shell.cachedFontsLive.isNotEmpty() }
            until("the idle lanes at rest") { onLoop { shell.noticeLaneDoneForTest() && !shell.cacheWorkInFlight } }
            if (mainOffered) until("Main's list offered") { notes("mainstage").any { it.startsWith("offered") && "Main" in it } }
            shell.postGesture(EvenHubMsg.EV_CLICK)
            until("music open") { shell.currentWindowId() == "music" }
            player.playQueue(lib.tracks.map { it.ref() }, 0, Mode.QUEUE, "test")
            until("playing") { player.state.play == PlayState.PLAYING }
        }

        /** Stage SBF: one notify-114 body handed to the transport at its event seam ([StartRig.deliver]) as RIGHT's, in the
         *  model's own form (`GlassFirmwareSim.sendMotion`: `{1: 3, 2: 0, 114: body}`, the body's fields as an outcome-0
         *  or -1 body carries them, `DamageMsg.Motion`) — but no sequence (field 1), so the gap rule is handed none RIGHT
         *  never sent, and an END CRC no instance of this session wrote (the transport compares nothing). */
        fun body(slot: Int, tag: Int, outcome: Int, steps: Long, stepUs: Long) {
            val b = Pb.cat(Pb.v(2, slot), Pb.v(3, tag), Pb.v(4, outcome), Pb.v(5, 0), Pb.v(6, steps), Pb.v(7, 0L),
                Pb.v(8, 0x5BF05BF0L), Pb.v(9, stepUs), Pb.v(11, 1L))
            t.deliver(Arm.RIGHT, AaFrame.frame(0, SettingsMsg.SID, SettingsMsg.FLAG_RESPONSE,
                Pb.cat(Pb.v(1, 3), Pb.v(2, 0), Pb.l(DamageMsg.MOTION_FIELD, b)), AaFrame.TYPE_RESPONSE).single())
        }

        /** Stage SBF: a body no reader takes (slot 3, a tag no motion of this session uses) at the seam, and its `motion`
         *  note in the journal. The transport emits each body's note and event in order on one flow, and the loop takes
         *  them in that order: once this note is written, every body handed in before it has been read by the shell. */
        suspend fun bodiesRead(marker: Int) {
            body(3, marker, DamageMsg.OUTCOME_DREW, 1, 1)
            val said = "tag 0x%04x".format(marker)
            until("the marker body's note") { notes("motion").any { said in it } }
        }

        fun laneTagIn(arm: Arm): Int? = (0..1).firstNotNullOfOrNull { s -> sim.motionTagIn(arm, s)?.takeIf { it and 0xF000 == WindowLanes.TAG } }
        /** Stage SF2: every lane tag open on [arm] now. */
        fun laneTags(arm: Arm): Set<Int> = (0 until 4).mapNotNull { s -> sim.motionTagIn(arm, s)?.takeIf { it and 0xF000 == WindowLanes.TAG } }.toSet()
        /** The journal's lines. */
        fun lines(): List<String> = if (!Files.exists(journal)) emptyList() else Files.readAllLines(journal)

        /** Open the Music menu at Now Playing and take the row labelled [label] (by name, never by counting notches). */
        suspend fun menuPick(label: String) {
            shell.postGesture(EvenHubMsg.EV_CLICK)
            until("the Music menu") { shell.menuIsOpen && shell.isQuiescent() }
            val i = shell.menuLabels.indexOfFirst { it == label || it.startsWith(label) }
            assertTrue(i >= 0, "menu row '$label' not in ${shell.menuLabels}")
            repeat((i - shell.menuCursor).mod(shell.menuLabels.size)) { shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM) }
            until("the cursor on '$label'") { shell.menuCursor == i }
            shell.postGesture(EvenHubMsg.EV_CLICK)
        }

        /** The elapsed digits on RIGHT's panel: left of the bar on its row ([bar] is RIGHT's rect; the state glyph left of
         *  them is still while the song plays). How many times they changed in [ms], or — [first] — when they first did. */
        suspend fun digitChanges(bar: Rect, ms: Long, first: Boolean = false): Int {
            val box = Rect(maxOf(0, bar.x - 60), bar.y - 8, 56, 20)
            val stride = (Geometry.PANEL_W + 1) / 2
            fun cut(): ByteArray { val p = sim.right.panel.copyOf(); val o = java.io.ByteArrayOutputStream()
                for (y in box.y until box.bottom) o.write(p, y * stride + box.x / 2, (box.w + 1) / 2); return o.toByteArray() }
            var last = cut(); var n = 0
            val end = vt.millis() + ms
            while (vt.millis() < end) {
                delay(10)
                val c = cut()
                if (!c.contentEquals(last)) { n++; last = c; if (first) return n }
            }
            return n
        }

        /** Stage S: Music Mode with Scope as its visualizer, from Now Playing. */
        suspend fun scopeMode() {
            onLoop { for ((row, v) in listOf("Visualizer" to "Scope", "Music Mode · visualizer" to "on")) win.appSettings().first { it.name == row }.apply(v) }
            menuPick("Music Mode")
            until("Music Mode") { shell.exclusiveMode && shell.isQuiescent() }
        }

        fun setRow(row: String, v: String) = onLoop { win.appSettings().first { it.name == row }.apply(v) }

        /** The held set's first lane's rects now (left, right), or null: the bar alone, or Scope's strip (stage L2: the card's
         *  bar beside it is the set's second). */
        fun held(): Pair<Rect, Rect>? = onLoop { shell.comp.laneHold.firstOrNull() }
        /** How many rects the held set has now (stage L2F: Scope's strip, and the card's bar while the card is on). */
        fun holds(): Int = onLoop { shell.comp.laneHold.size }

        /** Stage L2A1Z: [cond] in ONE evaluation ON the loop while the shell is idle apart from that sample
         *  (`Shell.sampleIdle`), within [maxMs] — [cond] runs on the loop, so it reads the shell directly (never [onLoop]).
         *  The form it replaces, `onLoop { … } == x && shell.isQuiescent()`, read quiescence while the loop still handled the
         *  read's own message (`queued` 1, `in=Run`: the pump after it runs before the count drops), so it held only where
         *  the loop won that race — measured 2026-12-07, one poll in 3 to 281 after a Size step, and a 3-s wait that saw
         *  none (`aPartOfMusicMode…`, 1 of 40 runs of the class). */
        suspend fun settledWithin(maxMs: Long, cond: () -> Boolean): Boolean {
            val end = vt.millis() + maxMs
            while (true) {
                // a loop the rig's guard ended answers no sample: ask the guard first
                vt.checkRunning()
                if (shell.sampleIdle { cond() } == true) return true
                if (vt.millis() > end) return false
                delay(5)
            }
        }

        /** How many times RIGHT's panel inside [box] changed in [ms]. */
        suspend fun changes(box: Rect, ms: Long): Int {
            var last = cut(sim.right.panel.copyOf(), box); var n = 0
            val end = vt.millis() + ms
            while (vt.millis() < end) { delay(10); val c = cut(sim.right.panel.copyOf(), box); if (!c.contentEquals(last)) { n++; last = c } }
            return n
        }

        fun starts() = notes("lane").count { "a chain starts" in it }

        /** Stage W, the report's figures: the flushes submitted after the journal's line [from] — label, operations, bytes on the
         *  wire (its `done`) and the ms after the first of them; the flushes a lane's note names say the note's first words. */
        fun flushesSince(from: Int, ms: Long): String {
            val all = lines().drop(from)
            fun num(l: String, k: String) = l.substringAfter("\"$k\":").takeWhile { it.isDigit() }.toLong()
            val subs = all.filter { "\"ev\":\"submit\"" in it }
            val t0 = subs.firstOrNull()?.let { num(it, "t") } ?: return "none"
            return subs.filter { num(it, "t") - t0 <= ms }.joinToString("; ") { l ->
                val id = num(l, "id")
                val b = all.firstOrNull { "\"ev\":\"done\"" in it && num(it, "id") == id }?.let { num(it, "bytes") }
                "#$id +${num(l, "t") - t0} ms ${l.substringAfter("\"label\":\"").substringBefore("\"")} ${b ?: "?"} B (${Regex("\"op\":\"(\\w+)\"").findAll(l).map { it.groupValues[1] }.groupingBy { it }.eachCount()})"
            }
        }

        /** Stage SF (finding 1): pause half a second past a whole second of the place (the strip's last once-a-second
         *  paint is then ≈ 100 px behind), wait for the chain to close on both lenses and the shell to settle, then the
         *  oracle at the pause: both lenses' whole panels are the truth (exclusive mode has no planes: `composed` on each),
         *  and the strip is Scope's own paint at the paused place, within 2 px. Stage SF2 (`MM-S-V2-review.md` 1): and
         *  EVERY picture of RIGHT's strip from the chain's close to the settle is that paint, within 2 px, in ONE flush —
         *  before the cure the release frame showed the strip's last once-a-second paint first (≈ 90 px back) for one flush.
         *  [wait] false (the seek pin, `MM-SF2-V.md` 1): pause at once, with no wait for the place's half second. */
        suspend fun pauseShowsTheTruth(data: wm.damage.core.windows.music.VizData, strip: Rect, what: String, wait: Boolean = true,
                                       viz: wm.damage.core.windows.music.VizRenderer = wm.damage.core.windows.music.ScopeViz) {
            if (wait) until("$what: half a second past a whole second", 3_000) { onLoop { player.positionMs() } % 1000 in 450..600 }
            val rec = StripRec(sim, strip, clock)
            sim.attachListener(rec)
            val j0 = lines().size
            onLoop { rec.watch(laneTags(Arm.RIGHT)); player.pause() }
            until("$what: the chain closed on both lenses") { laneTagIn(Arm.RIGHT) == null && laneTagIn(Arm.LEFT) == null && !onLoop { shell.lanesOpenForTest } }
            until("$what: settled") { shell.isQuiescent() }
            delay(300)
            rec.stop(); sim.detachListener(rec)
            val (truth, pos) = onLoop { assertEquals(emptyList(), shell.comp.planes, "$what: exclusive mode has no planes"); shell.comp.composed.copy() to player.positionMs() }
            val after = rec.afterClose()
            assertTrue(after.isNotEmpty(), "$what: RIGHT's strip was written after the chain closed (${rec.pics.size} picture(s), none after the close)")
            for ((i, p) in after.withIndex()) {
                assertFalse(p.oldOpen, "$what: picture ${i + 1} after the close (+${p.atMs - rec.t0} ms) is a step of the ended chain")
                if (scopePlaces(p.bytes, strip, data, pos - 10, pos + 10, viz).isEmpty()) fail(
                    "$what, paused at $pos ms: picture ${i + 1} of ${after.size} after the chain closed (+${p.atMs - rec.t0} ms) is ${viz.name}'s paint " +
                    "at the paused place within 2 px — it is at ${scopePlaces(p.bytes, strip, data, pos - 1_500, pos + 400, viz).let { q -> if (q.isEmpty()) "no place" else "${q.first() - pos}..${q.last() - pos} ms" }}")
            }
            val flushes = submitsMeeting(lines().drop(j0), strip)
            assertEquals(1, flushes.size, "$what: ONE flush writes the strip from the pause to the settle: ${flushes.map { it.substringAfter("\"label\":").take(160) }}")
            val stride = (Geometry.PANEL_W + 1) / 2
            fun lv(p: ByteArray, x: Int, y: Int): Int { val b = p[y * stride + (x shr 1)].toInt() and 0xFF; return if (x and 1 == 0) b shr 4 else b and 0x0F }
            for ((name, panel) in listOf("LEFT" to sim.left.panel.copyOf(), "RIGHT" to sim.right.panel.copyOf())) {
                val off = ArrayList<String>(); var n = 0
                for (y in 0 until Geometry.PANEL_H) for (x in 0 until Geometry.PANEL_W)
                    if (Pack.level(truth[x, y]) != lv(panel, x, y)) { n++; if (off.size < 4) off += "($x,$y)" }
                assertEquals(0, n, "$what, paused: $name's panel is the truth everywhere — $n pixels off, the first at $off")
            }
            val near = (-2..2).firstOrNull { s ->
                val c = wm.damage.core.gfx.Gray8(Geometry.PANEL_W, Geometry.PANEL_H)
                viz.paint(c, strip, data, pos + s * 5L)
                (strip.y until strip.bottom).all { y -> (strip.x until strip.right).all { x -> Pack.level(c[x, y]) == Pack.level(truth[x, y]) } }
            }
            assertNotNull(near, "$what, paused at ${pos} ms: the strip is ${viz.name}'s paint at the paused place within 2 px")
        }

        suspend fun stop() { shell.stop(); scope.cancel(); tmp.toFile().deleteRecursively() }
    }

    /** [FakeText] whose digits differ — a box whose height follows the digit — so the elapsed time's repaint each second
     *  changes pixels and goes out (as a cached glyph run while Cached text is on). With [FakeText] every digit is the same
     *  box: a time-text repaint changed nothing and sent nothing, and no gate here could see the time text at all. */
    private class DigitText : wm.damage.core.text.TextRasterizer by FakeText() {
        override fun draw(surface: wm.damage.core.gfx.Gray8, x: Int, y: Int, text: String, font: wm.damage.core.text.FontSpec, level: Int) {
            for ((i, ch) in text.withIndex()) if (ch == '#') {     // stage WF: a full cell of noise (a record of about a byte a pixel)
                for (yy in 0 until 12) for (xx in 0 until 8) if (x + i * 8 + xx in 0 until surface.w && y + yy in 0 until surface.h)
                    surface[x + i * 8 + xx, y + yy] = if (level == 0) 0 else level * (1 + (xx * 5 + yy * 3 + xx * yy) % 4) / 4
            } else if (ch != ' ') {
                val h = if (ch.isDigit()) 1 + (ch - '0') else 10
                surface.fillRect(x + i * 8, y + 12 - h, 6, h, level)
            }
        }
    }

    /** The decoded level at (x, y) of a packed lens buffer. */
    private fun lv(packed: ByteArray, x: Int, y: Int): Int { val b = packed[y * ((Geometry.PANEL_W + 1) / 2) + (x shr 1)].toInt() and 0xFF; return if (x and 1 == 0) b shr 4 else b and 0x0F }

    /** The lit pixels of a bar row in a packed buffer: the run from [x0] at [lit]. */
    private fun litRun(packed: ByteArray, x0: Int, w: Int, y: Int, lit: Int): Int = (0 until w).takeWhile { lv(packed, x0 + it, y) == lit }.count()

    @Test
    fun theBarIsAHeldLaneTheGlassesGrowWhileThePhoneWritesNothingIntoIt(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.up()
            assertTrue(r.onLoop { r.shell.services.lanesInForce() }, "stage 5 on 256 KiB: lanes in force")
            r.until("a chain open on the glasses") { r.laneTagIn(Arm.RIGHT) != null && r.laneTagIn(Arm.LEFT) != null }
            val (barL, bar) = assertNotNull(r.onLoop { r.shell.comp.laneHold.firstOrNull() }, "the compositor holds the lane")   // (LEFT's rect, RIGHT's)
            val y = bar.y + bar.h / 2
            // the chain's start: RIGHT's shadow under the bar is the picture the chain started over, and stays so
            val shadow0 = r.sim.right.shadow.copyOf()
            val lit0 = litRun(shadow0, bar.x, bar.w, y, 8)
            delay(2_500)                                         // a 40-s song on a ≈ 400-px bar: ≈ 10 px a second
            val shadow1 = r.sim.right.shadow.copyOf()
            val panel1 = r.sim.right.panel.copyOf()
            for (x in bar.x until bar.right) assertEquals(lv(shadow0, x, y), lv(shadow1, x, y), "no write into the lane at x $x while it is held")
            val litPanel = litRun(panel1, bar.x, bar.w, y, 8)
            assertTrue(litPanel >= lit0 + 15, "the glasses grew the bar: $lit0 px at the start, $litPanel px on RIGHT's panel 2.5 s on")
            // the window's own bar (the truth) moved on with it, within a few pixels of the lens's
            val truthLit = r.onLoop { val c = r.shell.comp.expectedLens(false); c }   // belief: still the start
            assertEquals(lit0, (0 until bar.w).takeWhile { truthLit[bar.x + it, y] / 17 == 8 }.count(), "belief keeps the start under the lane")
            // the chain's start is said in the journal (the time text each second: theElapsedTimeTicksEachSecond…)
            assertTrue(r.notes("lane").any { "a chain starts" in it }, "said: ${r.notes("lane")}")
            // a seek: the chain starts again from the song's new place (a new tag, the bar written from the truth first)
            val tagBefore = r.laneTagIn(Arm.RIGHT)
            val chainsBefore = r.notes("lane").count { "a chain starts" in it }
            // the seek runs inside a message on the loop, as one from another surface arrives (the player moves on its own
            // thread and the window hears of it a message later): the message's own pump comes between. Stage L2F
            // (`MUS-L2-V1-b.md` 2): `aChainRestartInMusicMode…`'s pin in Now Playing, where no paint at the release hides it
            r.onLoop { r.player.seekTo(30_000) }
            // at once — not at the old chain's next PLAY-AFTER, half a stretch on (≈ 12 s here)
            r.until("a new chain after the seek", maxMs = 3_000) { r.notes("lane").count { "a chain starts" in it } > chainsBefore && r.laneTagIn(Arm.RIGHT).let { it != null && it != tagBefore } }
            assertTrue(r.notes("lane").any { "its key changed" in it }, "the seek changed the key: ${r.notes("lane").takeLast(4)}")
            // under the new chain RIGHT's shadow holds what the old chain's end wrote: the seek's place, not the place before
            // it (the panel cannot tell: the new chain draws its bar over whatever the shadow holds)
            val under = litRun(r.sim.right.shadow.copyOf(), bar.x, bar.w, y, 8)
            assertTrue(under >= bar.w * 7 / 10, "under the new chain RIGHT's shadow holds the seek's place: $under px lit of ${bar.w} " +
                "(0:30 of 0:40 is ${bar.w * 3 / 4}) — lane ${r.notes("lane").takeLast(4)}")
            r.until("the seek's bar on the panel") { litRun(r.sim.right.panel.copyOf(), bar.x, bar.w, y, 8) >= bar.w * 7 / 10 }
            // a pause ends the chain: nothing of it open, the panel the truth under the bar
            r.player.pause()
            r.until("the chain closed on both lenses") { r.laneTagIn(Arm.RIGHT) == null && r.laneTagIn(Arm.LEFT) == null && !r.onLoop { r.shell.lanesOpenForTest } }
            r.until("settled") { r.shell.isQuiescent() }
            delay(300)
            val panel2 = r.sim.right.panel.copyOf()
            val belief = r.onLoop { r.shell.comp.expectedLens(false).copy() }
            for (x in bar.x until bar.right) assertEquals(belief[x, y] / 17, lv(panel2, x, y), "paused: the panel is belief at x $x")
            // the window's continuous bar (the truth) at the paused place: its lit run is the place's, within a pixel
            val nominalX = (barL.x + bar.x) / 2
            val (pausedLit, pausedWant) = r.onLoop {
                val dur = r.player.state.durMs.takeIf { it > 0 } ?: r.player.state.track!!.durMs.toLong()
                (0 until bar.w).takeWhile { Pack.level(r.shell.comp.composed[nominalX + it, y]) == 8 }.count() to
                    wm.damage.core.windows.music.MusicMotion.litPx(bar.w, r.player.positionMs(), dur)
            }
            assertTrue(kotlin.math.abs(pausedLit - pausedWant) <= 1, "the window's bar at the paused place: $pausedLit px lit, the place's $pausedWant")
        } finally { r.stop() }
    }

    /** The elapsed time each second after a level is pushed over Now Playing and popped (the first review's finding 2,
     *  `MM-decisions.md` "Stage L, review pass 1" item 2): the push ended the time text's run (its next tick found another
     *  level on top) and the lanes' hook starts it again — RIGHT's panel changes at the digits twice in 2.5 s. */
    @Test
    fun theElapsedTimeTicksEachSecondAfterALevelIsPushedAndPopped(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.up()
            r.until("a chain open on the glasses") { r.laneTagIn(Arm.RIGHT) != null }
            val bar = assertNotNull(r.onLoop { r.shell.comp.laneHold.firstOrNull() }, "the compositor holds the lane").second
            val before = r.digitChanges(bar, 2_200)              // the control: the run before any push
            r.menuPick("Queue")
            r.until("the queue level") { r.win.levelDepth() == 2 && r.shell.isQuiescent() }
            delay(1_500)                                         // past a second: the run's next tick sees the level
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("back at Now Playing") { r.win.levelDepth() == 1 && r.shell.isQuiescent() }
            val composes0 = r.onLoop { r.shell.contentComposesForTest() }
            val changes = r.digitChanges(bar, 2_500)
            val composes = r.onLoop { r.shell.contentComposesForTest() } - composes0
            assertTrue(changes >= 2, "the elapsed digits changed $changes time(s) on RIGHT's panel in 2.5 s after the pop (before the push: $before; " +
                "content composed $composes time(s) meanwhile; ${r.onLoop { r.shell.lanesForTest() }}; lane ${r.notes("lane").takeLast(8)}; local ${r.notes("local").takeLast(4)})")
        } finally { r.stop() }
    }

    /** A chain ended by the menu opening over Now Playing: as the menu settles nothing of the chain is open on RIGHT, and
     *  the bar beside the menu is the window's own, moved on from the chain's start — not the start picture the shadow
     *  held under the chain. The tap comes just after a time-text repaint landed. Measured (MM-LF): this holds with the
     *  release's write removed too (row `MML-release-cells` not caught) — something else in that path writes the bar;
     *  it is the menu path's outcome, not a pin of the release. */
    @Test
    fun theMenuOverNowPlayingEndsTheChainAndTheBarIsWrittenFromTheTruth(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.up()
            r.until("a chain open on the glasses") { r.laneTagIn(Arm.RIGHT) != null && r.laneTagIn(Arm.LEFT) != null }
            val bar = assertNotNull(r.onLoop { r.shell.comp.laneHold.firstOrNull() }, "the compositor holds the lane").second
            val y = bar.y + bar.h / 2
            val lit0 = litRun(r.sim.right.shadow.copyOf(), bar.x, bar.w, y, 8)
            delay(3_000)                                         // ≈ 10 px a second: the window's bar moves on
            r.digitChanges(bar, 1_500, first = true)             // a time-text repaint has just landed
            val t0 = r.vt.millis()
            r.shell.postGesture(EvenHubMsg.EV_CLICK)
            r.until("the menu up and settled") { r.shell.menuIsOpen && r.shell.isQuiescent() }
            val panel = r.sim.right.panel.copyOf()
            val tag = r.laneTagIn(Arm.RIGHT)
            val took = r.vt.millis() - t0
            assertTrue(took < 900, "the menu settled ${took} ms after the tap — past the next time-text repaint, the check cannot tell")
            assertEquals(null, tag, "nothing of the chain open on RIGHT as the menu settles")
            // the content behind the menu is dimmed (stage P2, contract 2): the bar's lit level 8 reads TABLE[8] on the glass
            // (its unlit level 1 reads 0, so the run still ends where the window's bar does)
            assertTrue(r.onLoop { r.shell.comp.v2 }, "stage 5 is contract 2: the dim is in force")
            val lit = litRun(panel, bar.x, bar.w, y, PopoverDim.TABLE[8])
            assertTrue(lit >= lit0 + 15, "the bar beside the menu is the window's own, dimmed: $lit px at level ${PopoverDim.TABLE[8]} on RIGHT's panel, $lit0 lit at the chain's start")
        } finally { r.stop() }
    }

    /** Music Mode at a chain restart (the second review's finding 1, `MM-decisions.md` "Stage L, review pass 2" item 1).
     *  While the chain runs, the window's own bar (the truth) moves on each second with the time line, and no byte goes
     *  into the lane — RIGHT's shadow under it stays the chain's start. Then a seek to 0:30 of 0:40 arrives as one from
     *  another surface does: the player moves on its own thread and the window hears of it a message later, so a pump can
     *  come between (here the seek runs inside a message on the loop, whose own pump follows before the window's state
     *  message). Once the new chain is open, RIGHT's shadow under the bar — what the chain's end wrote, which the new chain
     *  plays over — holds the seek's place, not the card's paint at the song's start nor the place before the seek. */
    @Test
    fun aChainRestartInMusicModeWritesTheCurrentPlaceUnderTheLane(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.up()
            r.menuPick("Music Mode")
            r.until("Music Mode") { r.shell.exclusiveMode && r.shell.isQuiescent() }
            r.until("Music Mode's chain open on the glasses") { r.laneTagIn(Arm.RIGHT) != null && r.laneTagIn(Arm.LEFT) != null &&
                r.onLoop { r.shell.comp.laneHold.isNotEmpty() } }
            val (barL, bar) = r.onLoop { r.shell.comp.laneHold.first() }
            val y = bar.y + bar.h / 2
            val nominalX = (barL.x + bar.x) / 2
            fun truthLit() = r.onLoop { (0 until bar.w).takeWhile { Pack.level(r.shell.comp.composed[nominalX + it, y]) == 6 }.count() }
            val shadow0 = r.sim.right.shadow.copyOf()
            val truth0 = truthLit()
            delay(2_600)                                         // a 40-s song: ≈ bar.w / 40 px a second, two time lines
            val shadow1 = r.sim.right.shadow.copyOf()
            for (x in bar.x until bar.right) assertEquals(lv(shadow0, x, y), lv(shadow1, x, y), "no write into the lane at x $x while it is held")
            val truth1 = truthLit()
            assertTrue(truth1 >= truth0 + bar.w / 40, "the window's own bar moved on with the time line: $truth0 px lit, $truth1 px 2.6 s on (bar ${bar.w} px)")
            val tagBefore = r.laneTagIn(Arm.RIGHT)
            val chainsBefore = r.notes("lane").count { "a chain starts" in it }
            r.onLoop { r.player.seekTo(30_000) }
            r.until("a new chain after the seek", maxMs = 3_000) { r.notes("lane").count { "a chain starts" in it } > chainsBefore &&
                r.laneTagIn(Arm.RIGHT).let { it != null && it != tagBefore } }
            val under = litRun(r.sim.right.shadow.copyOf(), bar.x, bar.w, y, 6)
            assertTrue(under >= bar.w * 7 / 10, "under the new chain RIGHT's shadow holds the seek's place: $under px lit of ${bar.w} " +
                "(0:30 of 0:40 is ${bar.w * 3 / 4}; before the seek ${truth1}) — lane ${r.notes("lane").takeLast(4)}")
        } finally { r.stop() }
    }

    /** A stall while the song plays (the second review's finding 3, `MM-decisions.md` "Stage L, review pass 2" item 3): the
     *  PC stops giving the stream data, so the place stands while the state stays PLAYING. The chain ends once and none
     *  starts over 5 s of it (each start is a release frame and a PLAY); when the place moves again the chain starts. */
    @Test
    fun aStallWhilePlayingStartsNoChainUntilThePlaceMoves(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.up()
            r.until("a chain open on the glasses") { r.laneTagIn(Arm.RIGHT) != null }
            delay(1_200)
            val ends0 = r.notes("lane").count { "the chain ends" in it }
            r.player.pcStopsServing()
            assertEquals(PlayState.PLAYING, r.player.state.play, "the song still plays")
            delay(1_500)                                         // a pump has seen the place stand (the time line each second)
            val starts0 = r.notes("lane").count { "a chain starts" in it }
            delay(5_000)
            val starts = r.notes("lane").count { "a chain starts" in it } - starts0
            val ends = r.notes("lane").count { "the chain ends" in it } - ends0
            assertEquals(0, starts, "no chain starts over 5 s of the stall — lane ${r.notes("lane").takeLast(6)}")
            assertTrue(ends <= 1, "the chain ended once at most: $ends — lane ${r.notes("lane").takeLast(6)}")
            assertFalse(r.onLoop { r.shell.lanesOpenForTest }, "no chain open while the place stands")
            r.player.pcServes = true                             // data again: the place moves
            r.until("a chain again once the place moves", maxMs = 3_000) { r.notes("lane").count { "a chain starts" in it } > starts0 && r.laneTagIn(Arm.RIGHT) != null }
            // once: not a chain on the zero before the stall and a second at the next paint (the time line's each second)
            val after = r.notes("lane").count { "a chain starts" in it }
            delay(2_500)
            assertEquals(after, r.notes("lane").count { "a chain starts" in it }, "one start when the place moves — lane ${r.notes("lane").takeLast(6)}")
        } finally { r.stop() }
    }

    /** The release's write (`MM-decisions.md` "Stage L, the focused read: ruled" item 1; the pin of `MML-release-cells`):
     *  a seek on a stream whose data stops at the seek — the place stands where the seek put it, so the chain the seek
     *  starts is ended by the stall rule with the window's bar exactly the picture under the lane (no cell differs). Only
     *  the release's own write then meets the chain's instance: with it, nothing of the chain stays open and the panel
     *  under the bar is belief; without it the instance keeps drawing the bar on past the place that stands (measured in
     *  the focused read: 1.5 s on, the chain open on both lenses and RIGHT's bar 20 px past belief). */
    @Test
    fun aStallAtASeekIsClosedOnBothLensesByTheReleasesWrite(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.up()
            r.until("a chain open on the glasses") { r.laneTagIn(Arm.RIGHT) != null && r.laneTagIn(Arm.LEFT) != null }
            val bar = assertNotNull(r.onLoop { r.shell.comp.laneHold.firstOrNull() }, "the compositor holds the lane").second
            val y = bar.y + bar.h / 2
            val starts0 = r.notes("lane").count { "a chain starts" in it }
            r.player.pcStopsServing()
            r.player.seekTo(30_000)
            r.until("a chain starts after the seek", maxMs = 3_000) { r.notes("lane").count { "a chain starts" in it } > starts0 }
            val ends0 = r.notes("lane").count { "the chain ends" in it }
            r.until("the stall ends that chain", maxMs = 4_000) { r.notes("lane").count { "the chain ends" in it } > ends0 && !r.onLoop { r.shell.lanesOpenForTest } }
            r.until("settled") { r.shell.isQuiescent() }
            delay(1_500)
            val tagR = r.laneTagIn(Arm.RIGHT); val tagL = r.laneTagIn(Arm.LEFT)
            val panel = r.sim.right.panel.copyOf()
            val belief = r.onLoop { r.shell.comp.expectedLens(false).copy() }
            val off = (bar.x until bar.right).count { belief[it, y] / 17 != lv(panel, it, y) }
            assertTrue(tagR == null && tagL == null && off == 0, "1.5 s into the stall — lane tag on RIGHT $tagR, LEFT $tagL; " +
                "$off px of the bar's row differ from belief on RIGHT's panel (lit: panel ${litRun(panel, bar.x, bar.w, y, 8)}, " +
                "belief ${(0 until bar.w).takeWhile { belief[bar.x + it, y] / 17 == 8 }.count()}) — lane ${r.notes("lane").takeLast(6)}")
        } finally { r.stop() }
    }

    // ------------------------------------------------------------------------------------------------ stage S: Scope
    /** A made-up RMS envelope (40 s: loud and quiet passages and a silence) — never a file of his. */
    private val SCOPE_DATA = wm.damage.core.windows.music.ScopeRehearsal.envelope(IntArray(2_000) { i -> if (i % 500 in 400..449) 0 else 1 + (i * 7 + i / 25) % 15 })
    /** MUS-V1c: Pulse's data — Scope's envelope with a beat every half second (two a second: every beat kept). */
    private val PULSE_DATA = wm.damage.core.windows.music.BarsRehearsal.withBeats(SCOPE_DATA, IntArray(80) { 250 + 500 * it })
    /** MUS-V1cF: Pulse's depth pin — two seconds loud (RMS 15) and one silent, over and over (40 s), a beat every half second: the
     *  swell reaches the peak (pose 8) on the loud beats and rests (pose 0) between the quiet ones. */
    private val PULSE_DEPTH = wm.damage.core.windows.music.BarsRehearsal.withBeats(
        wm.damage.core.windows.music.ScopeRehearsal.envelope(IntArray(2_000) { i -> if (i % 150 < 100) 15 else 0 }), IntArray(80) { 250 + 500 * it })
    /** Stage SF2 (the review's "observed, not chased"): the rig's second track's own made-up envelope (15 s, no silence), so
     *  a picture of the strip shows which track it came from. */
    private val SCOPE_DATA_2 = wm.damage.core.windows.music.ScopeRehearsal.envelope(IntArray(750) { i -> 1 + (i * 11 + i / 7) % 15 })
    /** Stage L2X: Bars' data — 24 bands at 20 frames a second whose levels differ from frame to frame, so each of the
     *  visualizer's frames paints its strip differently (as [MusicModeTest]'s, with varied nibbles). */
    private val BARS_DATA = wm.damage.core.windows.music.VizData(20, 24, 2_000, ByteArray(24_000) { i -> (i * 37 + i / 12).toByte() },
        0, ByteArray(0), intArrayOf())
    /** Synced lyrics whose line changes every 400 ms, each line digits (so [DigitText] draws it differently). */
    private val LYRICS = wm.damage.core.windows.music.Lyrics("test", (0 until 100).joinToString("\n") { i ->
        "[%02d:%02d.%02d]%s".format(i * 400 / 60_000, i * 400 / 1000 % 60, i * 400 % 1000 / 10, "$i".repeat(4)) })

    /** Stage S: in Music Mode with Scope and its data, the glasses pan the strip while the phone writes nothing into it, and
     *  a new area is written at each link through the ring in turn with nothing closed. Stage L2 (MUS-spec §1 points 1–2):
     *  the card's bar is the set's second lane — held, grown by the glasses, nothing written into it — and **the lyrics
     *  between the card and the strip move on on RIGHT's panel while the chain runs** (the program owns the box between
     *  them; its first track passes the live shadow through, `FIRMWARE.md` §7.3's backdrop `new`); a notice whose box, in
     *  the content's middle, meets that box ends the chain (the gate tests the box, MUS-spec §4). Each finding is
     *  collected, so the unfixed tree names every one. */
    @Test
    fun scopeIsMusicModesHeldLaneTheGlassesPanItAndTheLyricsMoveOn(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { SCOPE_DATA }; r.lib.lyricsFor = { LYRICS }
            r.up()
            r.scopeMode()
            r.until("Scope's chain open on the glasses") { r.laneTagIn(Arm.RIGHT) != null && r.laneTagIn(Arm.LEFT) != null && r.held()?.second?.h == 64 }
            val strip = r.held()!!.second
            assertEquals(wm.damage.core.windows.music.ScopeRehearsal.strip(480), strip, "the rehearsal's strip (the fuzz's, the vectors') is Music Mode's")
            val miss = ArrayList<String>()
            val hold = r.onLoop { r.shell.comp.laneHold.toList() }
            val bar = hold.map { it.second }.firstOrNull { it != strip }
            if (hold.size != 2 || bar == null) miss += "the card's bar is not held beside the strip: the hold is $hold"
            val mmLit = wm.damage.core.windows.music.MusicGlasses.MM_BAR_LIT
            val starts0 = r.starts(); val notes0 = r.notes("lane").size; val tag0 = r.laneTagIn(Arm.RIGHT)
            val shadow0 = cut(r.sim.right.shadow.copyOf(), strip)
            val barShadow0 = bar?.let { cut(r.sim.right.shadow.copyOf(), it) }
            val barLit0 = bar?.let { litRun(r.sim.right.panel.copyOf(), it.x, it.w, it.y + it.h / 2, mmLit) }
            val panned = r.changes(strip, 2_000)
            assertContentEquals(shadow0, cut(r.sim.right.shadow.copyOf(), strip), "no write into the strip while it is held")
            assertTrue(panned >= 20, "the glasses moved the strip: RIGHT's panel there changed $panned times in 2 s")
            val lyrics = Rect(strip.x, 160, strip.w, strip.y - 160 - 16)
            // stage L2A1Z: what this reads is the pass-through — a phone write between the lanes reaches RIGHT's panel while the
            // chain runs — not the lyric line's cadence. On this tree the lines (0.4 s apart) reach the shadow once a second,
            // with the time line's repaint (measured 2026-12-07: changes 0.99–1.04 s apart; the line's own repaint is not
            // armed after a load inside Music Mode, decisions D119 item 7), so three in 2.5 s held only by the phase of the
            // window against the song's second (the third change landed 4.41–4.49 s after the chain opened, the window ended
            // at 4.5). The window opens at its worst phase, just past a second's repaint, and asks for two
            r.until("the window just past the song's second", 3_000) { r.onLoop { r.player.positionMs() } % 1000 in 200..300 }
            val moved = r.changes(lyrics, 2_500)
            assertTrue(moved >= 2, "the lyrics between the card and the strip changed $moved time(s) on RIGHT's panel in 2.5 s while Scope's chain ran " +
                "(held ${r.held()}; lane ${r.notes("lane").takeLast(4)})")
            // stage L2F (`MUS-L2-V1-b.md` 3): at T 255 a stretch is ≈ 8.5 s — the chain is seen across its first link: the
            // first stretch drew its last step and RIGHT holds the second's tag, half a second on
            r.until("RIGHT draws the chain's second stretch", maxMs = 12_000) { r.laneTagIn(Arm.RIGHT).let { it != null && it != tag0 } &&
                r.notes("lane").drop(notes0).any { "stretch 1 (tag" in it && "drew its last step" in it } }
            delay(500)
            // the areas from the chain's own first: its start's, then one a link (not an earlier chain's, which the ring also holds)
            val lane = r.notes("lane")
            val first = lane.take(notes0).last { "a chain starts" in it }.substringAfter("area ").substringBefore(",").toInt()
            val areas = listOf(first) + lane.drop(notes0).filter { "written for its programs" in it }.map { it.substringAfter("area ").substringBefore(" ").toInt() }
            assertTrue(areas.size >= 2, "the chain's first area and an area a link: $areas — ${lane.drop(notes0)}")
            assertEquals(areas.indices.map { (areas[0] + it) % WindowLanes.AREAS }, areas, "the areas in turn")
            assertEquals(starts0, r.starts(), "the chain ran on: ${r.notes("lane").drop(notes0)}")
            assertTrue(r.notes("lane").drop(notes0).none { "ends" in it || "strike" in it }, "nothing ended it: ${r.notes("lane").drop(notes0)}")
            if (bar != null) {
                if (!barShadow0!!.contentEquals(cut(r.sim.right.shadow.copyOf(), bar))) miss += "a write went into the card's bar while it is held"
                val lit = litRun(r.sim.right.panel.copyOf(), bar.x, bar.w, bar.y + bar.h / 2, mmLit)
                if (lit < barLit0!! + 5) miss += "the glasses did not grow the card's bar: $barLit0 px lit, $lit px a stretch on"
            }
            // a notice in the content's middle: its box meets the set's box (between the bar and the strip), so the chain ends
            r.shell.postNotice(wm.damage.core.shell.Notifications.Notice("SMS · TEST", "t1", "one line of body", "12:00"))
            delay(2_000)
            if (r.notes("lane").drop(notes0).none { "a notice box over a lane" in it })
                miss += "the notice over the box did not end the chain: ${r.notes("lane").drop(notes0).takeLast(4)}"
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** Stage S: Scope's chain at a seek (a new chain at once from the new place), a pause (nothing of it open on either
     *  lens, the panel under the strip the truth), the play again, and a stall (none while the place stands; one when it
     *  moves). */
    @Test
    fun scopesChainEndsAtASeekAPauseAndAStallAndStartsAgain(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { SCOPE_DATA }
            r.up()
            r.scopeMode()
            r.until("Scope's chain open") { r.laneTagIn(Arm.RIGHT) != null && r.held()?.second?.h == 64 }
            val strip = r.held()!!.second
            // ruling 8: while the chain is open the window paints the strip once a second, with the time line — not at the
            // visualizer's rate (8 a second); no lyrics here, so Music Mode repaints about twice in 2 s (a window-mode compose
            // counter never moves in exclusive mode: the repaints are counted where exclusive mode makes them)
            val paints0 = r.onLoop { r.shell.exclusiveRepaintsForTest() }
            delay(2_000)
            val paints = r.onLoop { r.shell.exclusiveRepaintsForTest() } - paints0
            assertTrue(paints <= 5, "Music Mode repainted $paints times in 2 s while Scope's chain was open")
            val tagBefore = r.laneTagIn(Arm.RIGHT); val starts0 = r.starts()
            r.onLoop { r.player.seekTo(20_100) }
            r.until("a new chain after the seek", maxMs = 3_000) { r.starts() > starts0 && r.laneTagIn(Arm.RIGHT).let { it != null && it != tagBefore } }
            assertTrue(r.notes("lane").any { "its key changed" in it }, "the seek changed the key: ${r.notes("lane").takeLast(4)}")
            // stage SF2 (the focused read, `MM-SF2-V.md` 1): the pause comes at once after the new chain opens. A seek does not
            // restart the time tick, so its first tick lands where the OLD place's second would have turned, anywhere in the
            // second after the seek; a tick between the chain's open and the pause is a held paint, and that paint would let
            // a broken `stripLaned` pass (measured by the read: caught at 1 of 7 phases with the half-second wait, 7 of 7 at
            // once). The once-a-second case stays pinned by [aPauseShowsScopesStripAtThePausedPlaceAtEveryHeight].
            r.pauseShowsTheTruth(SCOPE_DATA, strip, "after the seek", wait = false)
            val starts1 = r.starts()
            r.player.play()
            r.until("a chain again", maxMs = 3_000) { r.starts() > starts1 && r.laneTagIn(Arm.RIGHT) != null }
            delay(800)
            r.player.pcStopsServing()
            delay(1_500)
            val starts2 = r.starts()
            delay(4_000)
            assertEquals(starts2, r.starts(), "no chain starts while the place stands — lane ${r.notes("lane").takeLast(6)}")
            assertFalse(r.onLoop { r.shell.lanesOpenForTest }, "none open during the stall")
            r.player.pcServes = true
            r.until("a chain once the place moves", maxMs = 3_000) { r.starts() > starts2 && r.laneTagIn(Arm.RIGHT) != null }
        } finally { r.stop() }
    }

    /** Stage S: what the lane set is as things change in Music Mode — before Scope's data is in hand the card's bar is the
     *  lane and the strip is the window's; its arrival (the host's `vizReady`) makes the strip the lane; Bars puts the bar
     *  back and Scope the strip again; with the card off the strip stays the lane and runs, and on again; leaving Music Mode
     *  ends Scope's chain (nothing of it open on either lens) and Now Playing's bar is the lane again. */
    @Test
    fun scopesLaneFollowsItsDataTheVisualizerTheCardAndMusicMode(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.up()
            r.scopeMode()
            r.until("the bar's chain (no data yet)") { r.laneTagIn(Arm.RIGHT) != null && r.held()?.second?.h == 6 }
            // stage SF (finding 3): the visualizer changed while the bar is the lane leaves the bar's chain running — no new
            // PLAY, the same instance on the glasses
            for (v in listOf("Bars", "Pulse", "Scope")) {
                val s0 = r.starts(); val tag0 = r.laneTagIn(Arm.RIGHT)
                r.setRow("Visualizer", v)
                delay(800)
                assertEquals(s0, r.starts(), "Visualizer $v with the bar the lane: no new chain — lane ${r.notes("lane").takeLast(4)}")
                assertEquals(tag0, r.laneTagIn(Arm.RIGHT), "Visualizer $v: the bar's chain runs on")
            }
            r.lib.vizFor = { SCOPE_DATA }
            val id = r.onLoop { r.player.state.track!!.id }
            for (l in r.lib.listeners) l.vizReady(id)
            r.until("the data arrived: Scope's chain") { r.laneTagIn(Arm.RIGHT) != null && r.held()?.second?.h == 64 }
            fun endedOpen(before: Set<Int>) = listOfNotNull(r.laneTagIn(Arm.RIGHT), r.laneTagIn(Arm.LEFT)).filter { it in before }
            // stage L2F (`MUS-L2-V1-b.md` 1): and the rects held — with Scope the card's bar is the set's second lane only
            // while the card is on (the strip, the first, is the same either way)
            for ((t, n) in listOf(Triple("Visualizer", "Bars", 6) to 1, Triple("Visualizer", "Scope", 64) to 2, Triple("Music Mode · card", "off", 64) to 1,
                    Triple("Music Mode · card", "on", 64) to 2)) {
                val (row, v, h) = t
                val tags = setOfNotNull(r.laneTagIn(Arm.RIGHT), r.laneTagIn(Arm.LEFT))
                val starts = r.starts()
                r.setRow(row, v)
                r.until("$row $v: a chain on the ${if (h == 6) "bar" else "strip"}, $n rect(s) held", maxMs = 5_000) {
                    r.shell.isQuiescent() && r.held()?.second?.h == h && r.holds() == n && r.laneTagIn(Arm.RIGHT) != null }
                if (r.starts() > starts) assertEquals(emptyList(), endedOpen(tags), "$row $v: the ended chain's instances are closed")
                delay(600)
                assertTrue(r.laneTagIn(Arm.RIGHT) != null, "$row $v: running")
            }
            // stage SF (finding 2): Scope's chain keys on the zero its STRIP was painted at — with the card off nothing
            // paints the bar, so a seek re-keys the lane only through the strip's own zero
            r.setRow("Music Mode · card", "off")
            r.until("card off: Scope's chain, the strip alone", maxMs = 5_000) { r.shell.isQuiescent() && r.held()?.second?.h == 64 && r.holds() == 1 && r.laneTagIn(Arm.RIGHT) != null }
            val seekStarts = r.starts(); val seekNotes = r.notes("lane").size
            r.onLoop { r.player.seekTo(25_000) }
            r.until("card off: a new chain after the seek", maxMs = 1_500) { r.starts() > seekStarts && r.laneTagIn(Arm.RIGHT) != null }
            assertTrue(r.notes("lane").drop(seekNotes).any { "its key changed" in it }, "card off: the seek changed the key: ${r.notes("lane").drop(seekNotes)}")
            r.setRow("Music Mode · card", "on")
            r.until("card on again: the strip and the bar", maxMs = 5_000) { r.shell.isQuiescent() && r.held()?.second?.h == 64 && r.holds() == 2 && r.laneTagIn(Arm.RIGHT) != null }
            val tags = setOfNotNull(r.laneTagIn(Arm.RIGHT), r.laneTagIn(Arm.LEFT))
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("Now Playing") { !r.shell.exclusiveMode && r.shell.isQuiescent() }
            r.until("Now Playing's bar chain") { r.held()?.second?.h == 10 && r.laneTagIn(Arm.RIGHT) != null }
            assertEquals(emptyList(), endedOpen(tags), "Scope's chain is closed on both lenses")
        } finally { r.stop() }
    }

    /** Stage L2X: a part of Music Mode's picture set while the mode is up (from another surface: the latest real input
     *  wins) — the card off and on again, Music's own Size, the visualizer's choice — is painted again, read on RIGHT's
     *  shadow. Before the cure each part's paint was keyed on its content alone, not on the layout it sits in: the card set
     *  off stayed on the lens, set on again it was not painted (its time line stood, its bar was no lane); the Size waited
     *  for the mode's end (the exclusive repaint did not re-lay the shell); a visualizer chosen while the mode was up had
     *  no frame loop. Every observation is taken, and the list of what was wrong asserted at the end. */
    @Test
    fun aPartOfMusicModeSetWhileTheModeIsUpIsPaintedAgain(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { BARS_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Off", "Music Mode · visualizer" to "on", "Music Mode · card" to "on"))
                r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            r.until("Music Mode: the card's bar is the lane") { r.shell.exclusiveMode && r.shell.isQuiescent() && r.held()?.second?.h == 6 && r.laneTagIn(Arm.RIGHT) != null }
            val bar = r.held()!!.second
            fun shadow(box: Rect) = cut(r.sim.right.shadow.copyOf(), box)
            fun level7(box: Rect) = shadow(box).sumOf { b -> (if ((b.toInt() shr 4) and 0xF == 7) 1 else 0) + (if ((b.toInt() and 0xF) == 7) 1 else 0) }
            suspend fun within(ms: Long, cond: () -> Boolean): Boolean {
                val end = r.vt.millis() + ms
                while (true) { if (cond()) return true; if (r.vt.millis() > end) return false; delay(5) }
            }
            suspend fun shadowChanges(box: Rect, ms: Long): Int {
                var last = shadow(box); var n = 0
                val end = r.vt.millis() + ms
                while (r.vt.millis() < end) { delay(10); val c = shadow(box); if (!c.contentEquals(last)) { n++; last = c } }
                return n
            }
            // the card at 480 (`paintMmCard`): its art (the rig's, level 7 throughout) 152 px left of the bar, 120 px square,
            // ending 26 px below the bar's top; its time line 12 px right of the bar, on the bar's row
            val art = Rect(bar.x - 144, bar.y - 80, 104, 96)
            val times = Rect(bar.right + 12, bar.y - 4, 96, 12)
            val art0 = level7(art)
            assertTrue(art0 >= 9_000, "the card's art on RIGHT's shadow: $art0 px of level 7 in $art")
            val wrong = ArrayList<String>()
            r.setRow("Music Mode · card", "off")
            r.until("card off: settled, no chain") { r.shell.isQuiescent() && r.laneTagIn(Arm.RIGHT) == null }
            delay(400)
            // stage L2Z (MUS-L2-V2 finding 1): read as gone (5 %) — without the safe rect's clear the lyrics' paint from y 72 down
            // leaves the art's top rows, 44 % of it (the reader's arithmetic), which a 50 % threshold let through
            level7(art).let { println("card off: $it of $art0 px of the art's level 7 left on RIGHT's shadow")
                if (it > art0 / 20) wrong += "card off: the card's art stays on RIGHT's shadow ($it of $art0 px)" }
            r.setRow("Music Mode · card", "on")
            if (!within(5_000) { r.shell.isQuiescent() && r.held()?.second == bar && r.holds() == 1 && r.laneTagIn(Arm.RIGHT) != null })
                wrong += "card on again: no chain on the card's bar (held ${r.held()}, ${r.holds()} rect(s), RIGHT's tag ${r.laneTagIn(Arm.RIGHT)})"
            delay(300)
            level7(art).let { if (it < art0 * 95 / 100) wrong += "card on again: the card's art is not on RIGHT's shadow ($it of $art0 px; held ${r.onLoop { r.shell.comp.heldRects(false) }})" }
            shadowChanges(times, 2_500).let { if (it < 1) wrong += "card on again: its time line stood on RIGHT's shadow for 2.5 s" }
            r.setRow("Size", "352")
            if (!r.settledWithin(3_000) { r.shell.layout.safe.h == 352 })
                wrong += "Size 352 while the mode is up: the shell is at ${r.onLoop { r.shell.layout.safe.h }} (${r.shell.quiescenceReport()})"
            r.setRow("Visualizer", "Bars")
            val safe = r.onLoop { r.shell.layout.safe }
            val strip = Rect(0, safe.bottom - 60, Geometry.PANEL_W, 52)
            delay(500)
            // MUS-V1a: at stage 5 the glasses play Bars (the phone writes nothing into the strip), so the strip is read on RIGHT's panel
            r.changes(strip, 1_500).let { if (it < 4) wrong += "Visualizer Bars while the mode is up: its strip changed $it time(s) in 1.5 s on RIGHT's panel" }
            assertTrue(r.shell.exclusiveMode, "Music Mode is up throughout")
            assertEquals(emptyList(), wrong, "a part of Music Mode set while the mode is up")
        } finally { r.stop() }
    }

    /** Stage SF (finding 1, the oracle at stage 5): at a pause with Scope's chain ended, both lenses' whole panels are the
     *  truth and the strip is Scope's own paint at the paused place — at every height the lane runs (its strip the
     *  rehearsal's, finding 4). Before the cure the strip stayed its last once-a-second paint, up to ≈ 190 px back. */
    @Test
    fun aPauseShowsScopesStripAtThePausedPlaceAtEveryHeight(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { SCOPE_DATA }
            r.up()
            for (h in listOf(480, 416, 352, 288)) {
                // Music's own Size, set at Now Playing (exclusive mode's repaint does not re-lay the shell), then Music Mode
                r.setRow("Size", "$h")
                assertTrue(r.settledWithin(30_000) { r.shell.layout.safe.h == h }, "at $h: Now Playing laid out at $h — ${r.shell.quiescenceReport()}")
                r.scopeMode()
                val want = wm.damage.core.windows.music.ScopeRehearsal.strip(h)
                r.until("at $h: Scope's chain on the rehearsal's strip $want (held ${r.held()})", maxMs = 8_000) { r.shell.isQuiescent() && r.held()?.second == want && r.laneTagIn(Arm.RIGHT) != null }
                delay(1_200)                                     // a once-a-second paint or more behind the chain's start
                r.pauseShowsTheTruth(SCOPE_DATA, want, "at $h")
                r.player.play()
                r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
                r.until("at $h: back at Now Playing") { !r.shell.exclusiveMode && r.shell.isQuiescent() }
            }
        } finally { r.stop() }
    }

    /** Stage SF2 (`MM-S-V2-review.md` 1, the class swept): a chain that ends with no pause — the visualizer changed away
     *  from Scope through the window's record (as from another surface: the row reaches the presenter, which only posts its
     *  render) — shows no picture of Scope on RIGHT's strip after its close: the strip's first write after the close is
     *  the new visualizer's, not Scope's last once-a-second paint. */
    @Test
    fun aVisualizerChangedAwayFromScopeShowsNoScopePictureAfterTheChainCloses(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { SCOPE_DATA }
            r.up()
            r.scopeMode()
            r.until("Scope's chain open") { r.shell.isQuiescent() && r.held()?.second?.h == 64 && r.laneTagIn(Arm.RIGHT) != null }
            val strip = r.held()!!.second
            delay(1_200)
            r.until("half a second past a whole second", 3_000) { r.onLoop { r.player.positionMs() } % 1000 in 450..600 }
            val rec = StripRec(r.sim, strip, r.clock)
            r.sim.attachListener(rec)
            val pos = r.onLoop { rec.watch(r.laneTags(Arm.RIGHT)); r.win.appSettings().first { it.name == "Visualizer" }.apply("Bars"); r.player.positionMs() }
            r.until("the bar's chain") { r.shell.isQuiescent() && r.held()?.second?.h == 6 && r.laneTagIn(Arm.RIGHT) != null }
            delay(300)
            rec.stop(); r.sim.detachListener(rec)
            val after = rec.afterClose()
            assertTrue(after.isNotEmpty(), "RIGHT's strip was written after Scope's chain closed (${rec.pics.size} picture(s))")
            for ((i, p) in after.withIndex()) {
                val q = scopePlaces(p.bytes, strip, SCOPE_DATA, pos - 1_500, pos + 400)
                if (q.isNotEmpty()) fail("picture ${i + 1} of ${after.size} after Scope's chain closed (+${p.atMs - rec.t0} ms) is Scope's paint at " +
                    "${q.first() - pos}..${q.last() - pos} ms from the change")
            }
        } finally { r.stop() }
    }

    /** Stage SF2 (`MM-S-V2-review.md` 2): with the deflated cache write in force, each of Scope's areas written while its
     *  chain runs goes as ONE stage message, deflated — not a deflated first piece and a raw second — chosen when the
     *  transport says a write submitted now goes deflated (ZWRITE in force, mode 25 not withdrawn this session). Stage L2F:
     *  "deflated" is read against the record's own raw size (`MUS-L2-V1-a.md` 1: a loud song's area is past 1 KB deflated,
     *  and nothing in the product is bounded there), and the writes are ONE chain's, link after link (`MUS-L2-V1-b.md` 4: a
     *  chain that restarts writes an area at each start too). */
    @Test
    fun scopesAreaGoesAsOneDeflatedMessageWhileItsChainRuns(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { SCOPE_DATA }
            r.up()
            r.scopeMode()
            r.until("Scope's chain open") { r.shell.isQuiescent() && r.held()?.second?.h == 64 && r.laneTagIn(Arm.RIGHT) != null }
            val j0 = r.lines().size
            val starts0 = r.starts(); val n0 = r.notes("lane").size
            // two of Scope's stretches and a margin: an area is written once a stretch (stage L2: up to 255 steps at P 34, ≈ 8.5 s)
            delay(2L * wm.damage.core.motion.Motion.MAX_STEPS * wm.damage.core.windows.music.MusicMotion.SCOPE_PERIOD * 1_000 / 1_024 + 1_500)
            val lines = r.lines()
            val done = lines.filter { "\"ev\":\"done\"" in it }.associate {
                Regex("\"id\":(\\d+)").find(it)!!.groupValues[1] to Regex("\"bytes\":(\\d+)").find(it)!!.groupValues[1].toInt() }
            fun stageNote(l: String) = "\"ev\":\"note\",\"kind\":\"stage\"" in l && "the held lanes' area" in l
            val firsts = lines.drop(j0).filter { stageNote(it) && "submitted as flush" in it }
            val more = lines.drop(j0).filter { stageNote(it) && ": piece " in it }
            val said = firsts.map { l ->
                val d = l.substringAfter("\"detail\":\"").substringBefore("\"")
                val id = d.substringAfter("submitted as flush ").substringBefore(" ")
                "$d -> ${done[id]} B on the wire"
            }
            println("SF2 area writes while the chain ran: ${said.joinToString("; ")}; later pieces: ${more.size}")
            assertTrue(firsts.size >= 2, "an area a link while the chain ran: $said")
            assertEquals(emptyList(), more.map { it.substringAfter("\"detail\":\"").substringBefore("\"") }, "no area went as a second piece")
            for (l in firsts) {
                val d = l.substringAfter("\"detail\":\"").substringBefore("\"")
                assertTrue("piece 1 of 1 " in d, "one message: $d")
                val id = d.substringAfter("submitted as flush ").substringBefore(" ")
                val b = assertNotNull(done[id], "flush $id done: $d")
                val raw = d.substringAfter(" (").substringBefore(" B at ").toInt()   // "… area N (RAW B at OFF) submitted as flush …"
                assertTrue(b * 2 < raw, "deflated on the wire: $b B for the record's $raw B — $d")
            }
            assertEquals(starts0, r.starts(), "one chain over the window: ${r.notes("lane").drop(n0)}")
            assertTrue(r.notes("lane").drop(n0).none { "ends" in it || "strike" in it }, "nothing ended it: ${r.notes("lane").drop(n0)}")
        } finally { r.stop() }
    }

    /** Stage SF2 (the review's "observed, not chased"): the rig's two tracks have their own envelopes, so a picture shows
     *  which track it came from; at a track change while Scope's chain runs, no picture of RIGHT's strip after the ended
     *  chain's close is the old track's. Each picture's places on both tracks are printed for the report. */
    @Test
    fun aTrackChangeShowsNoPictureOfTheOldTrackAfterTheChainCloses(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { id -> if (id == 2) SCOPE_DATA_2 else SCOPE_DATA }
            r.up()
            r.scopeMode()
            r.until("Scope's chain open") { r.shell.isQuiescent() && r.held()?.second?.h == 64 && r.laneTagIn(Arm.RIGHT) != null }
            val strip = r.held()!!.second
            r.until("past 2 s, half a second past a whole second", 20_000) { r.onLoop { r.player.positionMs() }.let { it > 2_000 && it % 1000 in 450..600 } }
            val rec = StripRec(r.sim, strip, r.clock)
            r.sim.attachListener(rec)
            val (old, tags) = r.onLoop { val p = r.player.positionMs(); val t = r.laneTags(Arm.RIGHT); rec.watch(t); r.player.next(); p to t }
            r.until("the second track's chain on the strip", maxMs = 8_000) {
                r.shell.isQuiescent() && r.held()?.second?.h == 64 && r.laneTagIn(Arm.RIGHT).let { it != null && it !in tags } }
            delay(300)
            rec.stop(); r.sim.detachListener(rec)
            assertEquals(2, r.onLoop { r.player.state.track?.id }, "the second track plays")
            fun rng(q: List<Long>, ref: Long) = if (q.isEmpty()) "-" else "${q.first() - ref}..${q.last() - ref}"
            println("SF2 track change at the old track's $old ms: " + rec.pics.joinToString("; ") { p ->
                "+${p.atMs - rec.t0} ms ${if (p.oldOpen) "(old chain open)" else ""} old ${rng(scopePlaces(p.bytes, strip, SCOPE_DATA, old - 1_500, old + 400), old)} " +
                    "new ${rng(scopePlaces(p.bytes, strip, SCOPE_DATA_2, -300, 1_000), 0)}" })
            val after = rec.afterClose()
            assertTrue(after.isNotEmpty(), "RIGHT's strip was written after the old chain closed (${rec.pics.size} picture(s))")
            for ((i, p) in after.withIndex()) {
                val q = scopePlaces(p.bytes, strip, SCOPE_DATA, old - 1_500, old + 400)
                if (q.isNotEmpty()) fail("picture ${i + 1} of ${after.size} after the old chain closed (+${p.atMs - rec.t0} ms) is the old track's Scope " +
                    "at ${q.first() - old}..${q.last() - old} ms from the change")
            }
        } finally { r.stop() }
    }

    /** Stage SBF (`C3-SB1-read.md` findings 1, A and D): RIGHT's report of a lane's stretch is the lane's alone. Before the
     *  cure the hand-off gave every body to the list's two readers, which take one by its slot: a lane closed in slot 0
     *  once Main's list had been offered was counted as a list snap-back (`snapback cause=burst-end`: 4 of 4 in 0.85's
     *  first session, measured), a lane's body of exactly Main's T steps became a sample of Main's period (in slot 1
     *  always, in slot 0 while no window list was staged), and one above T wrote a `not a period sample` line. Case 1 is a
     *  real chain closed by a pause in its first stretch (slot 0). No real stretch lands on T by construction, so cases 2
     *  and 3 enter at the transport's event seam in the model's own form ([Rig.body]). Every check's failure is collected,
     *  so that one run on the unfixed tree shows each case. */
    @Test
    fun aLanesReportIsNotTheListsNoSnapBackNoPeriodSampleNoNote(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.up(mainOffered = true)
            r.until("a chain open on the glasses") { r.laneTagIn(Arm.RIGHT) != null && r.laneTagIn(Arm.LEFT) != null }
            val tag = assertNotNull(r.sim.motionTagIn(Arm.RIGHT, WindowLanes.SLOT_A)?.takeIf { it and 0xF000 == WindowLanes.TAG },
                "the chain's first stretch is in slot 0: ${r.onLoop { r.shell.lanesForTest() }}")
            val windows0 = r.onLoop { r.shell.stepWindowsForTest() }
            val bad = ArrayList<String>()
            // case 1: the chain's stop — a pause ends it, the shell closes the stretch, RIGHT reports it (outcome 1)
            r.onLoop { r.player.pause() }
            val closed = "slot ${WindowLanes.SLOT_A} tag 0x%04x closed while drawing".format(tag)
            r.until("RIGHT's body for the closed stretch") { r.notes("motion").any { closed in it } }
            r.bodiesRead(0x0FF1)
            r.notes("snapback").takeIf { it.isNotEmpty() }?.let { bad += "case 1: a lane's stop named a list snap-back: $it" }
            r.onLoop { r.shell.localCountsForTest() }.filterKeys { it.startsWith("snapback.") }.takeIf { it.isNotEmpty() }
                ?.let { bad += "case 1: snap-back counts after a lane's stop: $it" }
            // case 2: a lane's body of exactly Main's T steps with a positive step, in slot 0 (no window list staged) and in slot 1
            val t = r.onLoop { r.shell.mainStagingTForTest() }
            assertTrue(t > 0, "Main's staging is in force: T $t")
            assertEquals(0, r.onLoop { r.shell.windowListStagingsForTest() }, "no window list staged: slot 0's fallback reader is Main's")
            r.body(WindowLanes.SLOT_A, 0xAFF0, DamageMsg.OUTCOME_CLOSED, t.toLong(), 70)   // a bar lane's step: 61–92 µs (measured, 0.85)
            r.body(WindowLanes.SLOT_B, 0xAFF1, DamageMsg.OUTCOME_CLOSED, t.toLong(), 71)
            // case 3: a lane's bodies above T — whole stretches (the bar's 255 steps)
            r.body(WindowLanes.SLOT_A, 0xAFF2, DamageMsg.OUTCOME_DREW, 255, 72)
            r.body(WindowLanes.SLOT_B, 0xAFF3, DamageMsg.OUTCOME_DREW, 255, 73)
            r.bodiesRead(0x0FF2)
            val windows1 = r.onLoop { r.shell.stepWindowsForTest() }
            if (windows1 != windows0) bad += "case 2: a lane's body of T $t steps moved the step windows (Main's, the window list's): $windows0 -> $windows1"
            r.notes("local").filter { "not a period sample" in it && Regex("tag 0xa[0-9a-f]{3} ").containsMatchIn(it) }.takeIf { it.isNotEmpty() }
                ?.let { bad += "case 3: a lane's body above T read by the list's period reader: $it" }
            assertTrue(bad.isEmpty(), bad.joinToString("\n"))
        } finally { r.stop() }
    }

    /** Stage S below stage 5: Scope in Music Mode paints as today — no lane, its frames at the visualizer's rate. */
    @Test
    fun belowStage5ScopePaintsItsOwnFrames(): Unit = virtualTest {
        val r = Rig(stage = 4)
        try {
            r.lib.vizFor = { SCOPE_DATA }
            r.up()
            r.scopeMode()
            delay(1_000)
            val strip = Rect(0, 400, Geometry.PANEL_W, 76)          // the strip's band at 480 on either lens (no lyrics or peek there)
            val frames = r.changes(strip, 2_000)
            assertTrue(frames >= 8, "Scope's own frames on RIGHT's panel: $frames in 2 s")
            assertTrue(r.onLoop { r.shell.comp.laneHold.isEmpty() && !r.shell.lanesOpenForTest } && r.notes("lane").isEmpty(), "nothing of the lanes: ${r.notes("lane")}")
        } finally { r.stop() }
    }

    /** Stage 4 (no EFFECTS): nothing of the lanes — not in force, no lane tag ever, Music's blocks as before. */
    @Test
    fun belowStage5NothingOfTheLanesRuns(): Unit = virtualTest {
        val r = Rig(stage = 4)
        try {
            r.up()
            delay(1_500)
            assertFalse(r.onLoop { r.shell.services.lanesInForce() }, "stage 4: not in force")
            assertEquals(null, r.laneTagIn(Arm.RIGHT), "no lane tag")
            assertTrue(r.onLoop { r.shell.comp.laneHold.isEmpty() && !r.shell.lanesOpenForTest }, "nothing held")
            assertTrue(r.notes("lane").isEmpty(), "nothing said: ${r.notes("lane")}")
        } finally { r.stop() }
    }

    // ------------------------------------------------------------------------------------------------ stage W: the Wipe
    /** Synced lyrics: a line every 2,400 ms from the song's start, each 60 digits of its own (so [DigitText] draws it as a
     *  row of boxes of one height, different from its neighbours'), the fourth an empty one. */
    private val WIPE_LYRICS = wm.damage.core.windows.music.Lyrics("test", (0 until 16).joinToString("\n") { i ->
        "[%02d:%02d.%02d]%s".format(i * 2400 / 60_000, i * 2400 / 1000 % 60, i * 2400 % 1000 / 10, if (i == 3) "" else "${1 + i % 9}".repeat(60)) })

    /** What RIGHT's panel shows of a lyric row at one moment: the song's place, the bright columns and the dim ones (a
     *  column's level is its strongest pixel), and whether every bright one stands left of every dim one. */
    private class Wiped(val place: Long, val bright: Int, val dim: Int, val inOrder: Boolean)

    /** RIGHT's panel inside [row] sampled each ≈ 10 ms for [ms]: [full] is the level the line has once sung. */
    private suspend fun wiped(r: Rig, row: Rect, full: Int, ms: Long, look: (Long) -> Unit = {}): List<Wiped> {
        val out = ArrayList<Wiped>()
        val end = r.vt.millis() + ms
        while (r.vt.millis() < end) {
            val place = r.player.positionMs(); val p = r.sim.right.panel.copyOf()
            look(place)
            val col = IntArray(row.w) { x -> (row.y until row.bottom).maxOf { y -> lv(p, row.x + x, y) } }
            val bright = col.indices.filter { col[it] == full }; val dim = col.indices.filter { col[it] in 1 until full }
            out += Wiped(place, bright.size, dim.size, bright.isEmpty() || dim.isEmpty() || bright.last() < dim.first())
            delay(10)
        }
        return out
    }

    /** Stage WF (review b 4): the glass against the truth while the lanes are held inside areas the window paints — one evaluation
     *  on the loop, the shell at rest with the chain open: outside the held rects (the lanes, and what the hold grew with them)
     *  each lens's shadow is what was composed for it. Empty: nothing is wrong. */
    private suspend fun besideTheLanes(r: Rig, what: String): List<String> {
        fun look(): Pair<Boolean, List<Triple<List<String>, Int, List<Rect>>>> {
            val c = r.shell.comp
            val lens = listOf(true, false).map { left ->
                val held = c.laneHold.map { if (left) it.first else it.second } + c.heldRects(left)
                val shadow = synchronized(r.sim) { (if (left) r.sim.left else r.sim.right).shadow.copyOf() }
                val truth = c.truthForTest(left)
                val off = ArrayList<String>(); var n = 0
                // MUS-V1a (D99 item 2): nothing else is held there — a defect that held too much would hide in what is skipped
                if (c.heldRects(left).isNotEmpty()) off += "rects held beside the lanes: ${c.heldRects(left)}"
                for (y in 0 until Geometry.PANEL_H) for (x in 0 until Geometry.PANEL_W) if (held.none { x >= it.x && x < it.right && y >= it.y && y < it.bottom }) {
                    n++; if (lv(shadow, x, y) != Pack.level(truth[x, y])) off += "($x,$y) shows ${lv(shadow, x, y)} of ${Pack.level(truth[x, y])}" }
                Triple(off, n, held)
            }
            return r.shell.lanesOpenForTest to lens
        }
        var got = r.shell.sampleIdle(::look); var n = 0
        while (got?.first != true && n++ < 100) { delay(10); got = r.shell.sampleIdle(::look) }
        if (got == null) return listOf("$what: the shell never held still long enough to sample")
        return listOfNotNull(if (!got.first) "$what: no chain is open" else null) + got.second.withIndex().flatMap { (k, l) -> listOfNotNull(
            if (l.first.isEmpty()) null else "$what, the ${if (k == 0) "left" else "right"} lens: ${l.first.size} px beside the held rects ${l.third} are not what was composed (${l.first.first()})",
            if (l.second > Geometry.PANEL_W * Geometry.PANEL_H * 3 / 4) null else "$what: only ${l.second} px compared, held ${l.third}") }
    }

    /** What is wrong with [s] as a Wipe of [WIPE_LYRICS] (empty: nothing): the lines are seen part bright, part dim, the
     *  bright part on the left, and as far as the song is into the line — the median within 5 % of a line (120 ms). */
    private fun wipeMisses(what: String, s: List<Wiped>): List<String> {
        val part = s.filter { it.bright > 0 && it.dim > 0 }
        val off = part.map { kotlin.math.abs(it.bright.toDouble() / (it.bright + it.dim) - (it.place % 2400) / 2400.0) }.sorted()
        val lines = part.map { it.place / 2400 }.toSet()
        return listOfNotNull(
            if (part.size < s.size / 4 || lines.size < 2) "$what: part bright and part dim in ${part.size} of ${s.size} samples, over the lines $lines" else null,
            part.count { !it.inOrder }.takeIf { it > 0 }?.let { "$what: in $it of ${part.size} samples a bright column stands right of a dim one" },
            if (off.isNotEmpty() && off[off.size / 2] > 0.05) "$what: the bright part is ${"%.0f".format(off[off.size / 2] * 2400)} ms of a line from the song's place (median)" else null)
    }

    /** Stage W (MUS-spec §3): Now Playing's lyric line is the chain's second lane — the glasses change it at its stamp and
     *  brighten it left to right as it is sung, across two area links, while the phone writes nothing into its row; the bar
     *  grows in the same chain. A pause writes the window's own picture of the line; `Lyrics effect` None leaves the bar
     *  alone held. Every finding is collected, so the unfixed tree names each. */
    @Test
    fun nowPlayingsLyricLineIsWipedByTheGlassesWhileThePhoneWritesNothingIntoIt(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.lyricsFor = { WIPE_LYRICS }
            r.up()
            r.until("a chain open on the glasses") { r.laneTagIn(Arm.RIGHT) != null && r.laneTagIn(Arm.LEFT) != null && r.held()?.second?.h == 10 }
            delay(2_000)                                         // the lyrics in hand, their chain open
            val bar = r.held()!!.second
            val row = Rect(0, bar.y + 74, 640, 18)               // two rows of 40 px under the bar's own (`paintNowPlaying`)
            val miss = ArrayList<String>()
            val hold = r.onLoop { r.shell.comp.laneHold.toList() }
            if (hold.size != 2 || hold[1].second.y != row.y) miss += "the lyric line's row is not held beside the bar: the hold is $hold"
            r.until("early in a line", 6_000) { r.player.positionMs() % 2400 in 300..500 }
            val starts0 = r.starts(); val notes0 = r.notes("lane").size
            val shadow0 = cut(r.sim.right.shadow.copyOf(), row)
            val lit0 = litRun(r.sim.right.panel.copyOf(), bar.x, bar.w, bar.y + bar.h / 2, 8)
            val seen = wiped(r, row, 6, 6_000)
            miss += wipeMisses("Now Playing", seen)
            if (!shadow0.contentEquals(cut(r.sim.right.shadow.copyOf(), row))) miss += "the phone wrote into the lyric row while its chain ran"
            if (r.starts() != starts0) miss += "the chain did not run on: ${r.notes("lane").drop(notes0)}"
            miss += besideTheLanes(r, "Now Playing")
            // stage WF (review b 10): the lead a line's repaint goes ahead by is the transport's own running estimate for its bytes
            val (lead, est) = r.onLoop { r.t.state.value.let { r.shell.services.flushMs(512) to Math.round(it.floorMsEma + it.transferMsPerKbEma * 512 / 1024) } }
            if (lead != est || lead <= 0) miss += "flushMs(512) is $lead ms, the transport's estimate $est"
            val lit = litRun(r.sim.right.panel.copyOf(), bar.x, bar.w, bar.y + bar.h / 2, 8)
            if (lit < lit0 + 30) miss += "the glasses did not grow the bar: $lit0 px lit, $lit px 6 s on"
            // a seek inside the song: a new chain, its first stretch from the new place
            val j0 = r.lines().size; val s0 = r.starts()
            r.onLoop { r.player.seekTo(r.player.positionMs() + 5_000) }
            r.until("a new chain after the seek", maxMs = 4_000) { r.starts() > s0 && r.laneTagIn(Arm.RIGHT) != null }
            delay(300)
            val sent = r.flushesSince(j0, 2_500)
            if (" WINDOW " !in sent.substringBefore(";")) miss += "after a seek something goes before the window's own frame: $sent"
            println("MUSW Now Playing after a seek: $sent — ${r.notes("lane").takeLast(4).map { it.substringAfter("\"detail\":").take(160) }}")
            // a pause in a line: the window's own picture — the whole line at its level, the panel the truth
            r.until("in the middle of a line with words", 12_000) { r.player.positionMs().let { it % 2400 in 900..1300 && it / 2400 != 3L } }
            r.player.pause()
            r.until("the chain closed on both lenses") { r.laneTagIn(Arm.RIGHT) == null && r.laneTagIn(Arm.LEFT) == null && !r.onLoop { r.shell.lanesOpenForTest } }
            r.until("settled") { r.shell.isQuiescent() }
            delay(300)
            val still = wiped(r, row, 6, 50).last()
            if (still.bright < 100 || still.dim > 0) miss += "paused: the row shows ${still.bright} bright and ${still.dim} dim columns, not the whole line"
            // `Lyrics effect` None: the bar alone, at its own period
            if (r.onLoop { r.win.appSettings().none { it.name == "Lyrics effect" } }) miss += "there is no row `Lyrics effect`"
            else {
                r.setRow("Lyrics effect", "None")
                r.player.play()
                r.until("a chain again", maxMs = 5_000) { r.laneTagIn(Arm.RIGHT) != null && r.held() != null }
                delay(800)
                if (r.holds() != 1) miss += "with `Lyrics effect` None ${r.holds()} rects are held"
                if (r.notes("lane").none { "at P 34" in it } || r.notes("lane").last { "a chain starts" in it }.contains("at P 34 ")) miss += "None: the bar's own period is back: ${r.notes("lane").last { "a chain starts" in it }}"
            }
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** Stage W in Music Mode (no Scope): the current line's row is held beside the card's bar and wiped, the other lines
     *  move on as the phone's frames beside it; with the card off the line is the set alone, and a seek inside one line
     *  starts its chain again (the zero the line was painted at: D54 item 8); with Scope chosen the set is L2's. */
    @Test
    fun musicModesCurrentLineIsWipedAndTheOtherLinesMoveOnAsThePhonesFrames(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.lyricsFor = { WIPE_LYRICS }; r.lib.vizFor = { SCOPE_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Scope", "Music Mode · visualizer" to "off")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            r.until("Music Mode's chain open") { r.shell.exclusiveMode && r.shell.isQuiescent() && r.held()?.second?.h == 6 && r.laneTagIn(Arm.RIGHT) != null }
            delay(2_000)
            val miss = ArrayList<String>()
            val hold = r.onLoop { r.shell.comp.laneHold.map { it.second } }
            val row = hold.firstOrNull { it.w > 500 }
            if (hold.size != 2 || row == null) miss += "the current line's row is not held beside the card's bar: the hold is $hold"
            else {
                r.until("early in a line", 6_000) { r.player.positionMs() % 2400 in 300..500 }
                val shadow0 = cut(r.sim.right.shadow.copyOf(), row); val starts0 = r.starts(); val notes0 = r.notes("lane").size
                val below = Rect(row.x, row.bottom, row.w, 2 * row.h)
                val before = cut(r.sim.right.panel.copyOf(), below)
                // stage WF (review b 9): the rows beside the fixed one, read in the middle of each line: the row under it at line i and
                // the row over it at line i + 2 are the same line (its ink, at another level)
                fun ink(at: Rect): List<Boolean> { val sh = r.sim.right.shadow.copyOf(); return (at.y until at.bottom).flatMap { y -> (at.x until at.right).map { x -> lv(sh, x, y) > 0 } } }
                val over = HashMap<Long, List<Boolean>>(); val under = HashMap<Long, List<Boolean>>()
                val look = { place: Long -> if (place % 2400 in 900..1800 && place / 2400 !in over) {
                    over[place / 2400] = ink(Rect(row.x, row.y - row.h, row.w, row.h)); under[place / 2400] = ink(Rect(row.x, row.bottom, row.w, row.h)) } }
                miss += wipeMisses("Music Mode", wiped(r, row, 12, 6_000, look))
                val pairs = under.keys.filter { it + 2 in over }
                if (pairs.isEmpty()) miss += "no line was seen under the current row and again over it: ${under.keys} and ${over.keys}"
                for (i in pairs) if (under[i] != over[i + 2] || under.getValue(i).none { it }) miss += "the row under line $i and the row over line ${i + 2} differ: ${under.getValue(i).count { it }} and ${over.getValue(i + 2).count { it }} px of ink"
                miss += besideTheLanes(r, "Music Mode")
                if (!shadow0.contentEquals(cut(r.sim.right.shadow.copyOf(), row))) miss += "the phone wrote into the current line's row while its chain ran"
                if (before.contentEquals(cut(r.sim.right.panel.copyOf(), below))) miss += "the lines under the current one did not move on in 6 s"
                if (r.starts() != starts0) miss += "the chain did not run on: ${r.notes("lane").drop(notes0)}"
                // ... and at the song's start, where fewer lines than rows have passed: blank rows over it, the next line under it
                val s0 = r.starts()
                r.onLoop { r.player.seekTo(0) }
                r.until("the first line, its chain open", maxMs = 6_000) { r.starts() > s0 && r.holds() == 2 && r.laneTagIn(Arm.RIGHT) != null && r.player.positionMs() in 900..2000 }
                r.until("the first line's frame", maxMs = 1_000) { r.shell.isQuiescent() }
                val top = ink(Rect(row.x, row.y - 2 * row.h, row.w, 2 * row.h)).count { it }; val next = ink(Rect(row.x, row.bottom, row.w, row.h)).count { it }
                if (top != 0 || next == 0 || r.held()!!.let { _ -> r.onLoop { r.shell.comp.laneHold.map { it.second } } } != hold) miss += "at the first line: $top px over the current row, $next under it, the hold ${r.onLoop { r.shell.comp.laneHold }}"
                // (review b 10) with Music Mode's lyrics off there is no line to wipe: the card's bar alone is held
                r.setRow("Music Mode · lyrics", "off")
                r.until("lyrics off: the bar alone", maxMs = 5_000) { r.shell.isQuiescent() && r.holds() == 1 && r.held()!!.second.h == 6 && r.laneTagIn(Arm.RIGHT) != null }
                r.setRow("Music Mode · lyrics", "on")
                r.until("lyrics on: the bar and the line", maxMs = 5_000) { r.shell.isQuiescent() && r.holds() == 2 && r.laneTagIn(Arm.RIGHT) != null }
                r.setRow("Music Mode · card", "off")
                r.until("card off: the line alone", maxMs = 5_000) { r.shell.isQuiescent() && r.holds() == 1 && r.held()!!.second.w > 500 && r.laneTagIn(Arm.RIGHT) != null }
                r.until("early in a line", 6_000) { r.player.positionMs() % 2400 in 300..500 }
                val s1 = r.starts(); val j1 = r.lines().size
                r.onLoop { r.player.seekTo(r.player.positionMs() + 1_200) }
                r.until("card off: a new chain after a seek inside the line", maxMs = 3_000) { r.starts() > s1 && r.laneTagIn(Arm.RIGHT) != null }
                delay(200)
                val sent = r.flushesSince(j1, 2_500)
                if (" EXCLUSIVE " !in sent.substringBefore(";")) miss += "after a seek something goes before Music Mode's own frame: $sent"
                println("MUSW Music Mode after a seek: $sent — ${r.notes("lane").takeLast(4).map { it.substringAfter("\"detail\":").take(160) }}")
                miss += wipeMisses("card off, after the seek", wiped(r, r.held()!!.second, 12, 5_000))
                r.setRow("Music Mode · card", "on")
                r.setRow("Music Mode · visualizer", "on")
                r.until("Scope: the strip and the bar", maxMs = 5_000) { r.shell.isQuiescent() && r.held()?.second?.h == 64 && r.holds() == 2 && r.laneTagIn(Arm.RIGHT) != null }
            }
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** Stage WF (review a F6): a line whose record fits no area is the phone's frames and the journal says so — the line's number, its
     *  bytes and the room — once, not at every pump; the bar goes on alone. */
    @Test
    fun aLineThatFitsNoAreaIsNamedOnceInTheJournal(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.lyricsFor = { wm.damage.core.windows.music.Lyrics("test", "[00:00.00]${"1".repeat(60)}\n[00:07.00]${"#".repeat(70)}\n[00:14.00]${"2".repeat(60)}") }
            r.up()
            r.until("the second line", 12_000) { r.player.positionMs() > 8_500 }
            r.until("the bar alone held", 4_000) { r.holds() == 1 }
            val said = r.notes("lane").filter { "fits no area" in it }
            assertEquals(1, said.size, "named once: $said — ${r.notes("lane").takeLast(6)}")
            val (got, room) = Regex("(\\d+) B of its record and its table, (\\d+) B of room").find(said[0])?.destructured ?: throw AssertionError("no bytes against the room: ${said[0]}")
            assertTrue("line 2 " in said[0] && got.toInt() > room.toInt() && room.toInt() in 3_000..5_440, said[0])
        } finally { r.stop() }
    }

    /** Stage W (MUS-spec §1 point 8): below stage 5 Now Playing loads its lyrics itself and moves its line on at each stamp —
     *  neither the Lyrics level nor Music Mode was opened. */
    @Test
    fun belowStage5NowPlayingLoadsItsLyricsAndMovesItsLineOn(): Unit = virtualTest {
        val r = Rig(stage = 4)
        try {
            r.lib.lyricsFor = { WIPE_LYRICS }
            r.up()
            delay(1_500)
            assertFalse(r.onLoop { r.shell.services.lanesInForce() }, "stage 4: no lanes")
            // the row under the volume's, at 480: below the art's (160 px), the bar's and the volume's rows
            val low = Rect(0, 300, 640, 140)
            val first = cut(r.sim.right.panel.copyOf(), low)
            val p0 = r.player.positionMs()
            val changes = r.changes(low, 6_000)
            val p1 = r.player.positionMs()
            val stamps = (p1 / 2400 - p0 / 2400).toInt()
            assertTrue(first.any { it.toInt() != 0 } && changes >= stamps - 1 && changes >= 2,
                "Now Playing's lyric row changed $changes time(s) while $stamps lines began (an empty row at the start: ${first.all { it.toInt() == 0 }})")
        } finally { r.stop() }
    }

    /** MUS-V1a (D99 item 1): a pause longer than the armed wait spends the lyric arm (it fires while paused and arms nothing);
     *  play arms it again, so the line heard next moves on at its stamp — before, nothing armed it until the player's next tick
     *  (none in this rig: never). Now Playing below stage 5, where nothing else repaints the row. */
    @Test
    fun aLongPauseThenPlayMovesTheLyricLineOnAtItsStamp(): Unit = virtualTest {
        val r = Rig(stage = 4)
        try {
            r.lib.lyricsFor = { WIPE_LYRICS }
            r.up()
            r.until("early in a line", 8_000) { r.player.positionMs() % 2400 in 200..500 }
            r.onLoop { r.player.pause() }
            delay(3_000)                                    // past the next stamp: the arm made before the pause has fired
            r.onLoop { r.player.play() }
            delay(400)
            val low = Rect(0, 300, 640, 140)
            val before = synchronized(r.sim) { cut(r.sim.right.panel.copyOf(), low) }
            val next = (r.player.positionMs() / 2400 + 1) * 2400
            r.until("the next stamp passed", 4_000) { r.player.positionMs() > next + 500 }
            val after = synchronized(r.sim) { cut(r.sim.right.panel.copyOf(), low) }
            assertFalse(before.contentEquals(after), "after a 3-s pause and play, Now Playing's lyric row stood past the next line's stamp ($next ms)")
        } finally { r.stop() }
    }

    /** MUS-V1aF (b7): the same with a queue level open under the Lyrics level — the state change's other path (the queue
     *  cursor's) arms the line too. */
    @Test
    fun aLongPauseThenPlayMovesTheLyricLineOnOverAnOpenQueueLevel(): Unit = virtualTest {
        val r = Rig(stage = 4)
        try {
            r.lib.lyricsFor = { WIPE_LYRICS }
            r.up()
            r.menuPick("Queue")
            r.until("the queue level") { r.shell.isQuiescent() && !r.shell.menuIsOpen }
            r.menuPick("Lyrics")                            // the current entry's row menu
            r.until("the Lyrics level") { r.shell.isQuiescent() && !r.shell.menuIsOpen }
            delay(500)
            r.until("early in a line", 8_000) { r.player.positionMs() % 2400 in 200..500 }
            r.onLoop { r.player.pause() }
            delay(3_000)
            r.onLoop { r.player.play() }
            delay(400)
            val body = Rect(0, 40, 640, 300)
            val before = synchronized(r.sim) { cut(r.sim.right.panel.copyOf(), body) }
            val next = (r.player.positionMs() / 2400 + 1) * 2400
            r.until("the next stamp passed", 4_000) { r.player.positionMs() > next + 500 }
            val after = synchronized(r.sim) { cut(r.sim.right.panel.copyOf(), body) }
            assertFalse(before.contentEquals(after), "after a 3-s pause and play, the Lyrics level over the queue stood past the next line's stamp ($next ms)")
        } finally { r.stop() }
    }

    /** MUS-V1a (D204): in Music Mode with Bars and its band frames the glasses play the strip — the set the card's bar and the
     *  strip, the phone writing nothing into the strip while RIGHT's panel moves, 6 bars there (8 with the card off), and every
     *  pixel beside the held rects the truth; Mirror bars the same, mirrored about the strip's centre row; a pause ends the chain
     *  and the strip is the window's own paint. */
    @Test
    fun barsAndMirrorBarsAreTheGlassesOwnInMusicMode(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Bars", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            fun strip(): Rect? = r.onLoop { r.shell.comp.laneHold.map { it.second }.firstOrNull { it.h == 64 } }
            // MUS-V1aF (b7): before the band data are in hand the card's bar is the lane; their arrival (the host's
            // `vizReady`) re-keys the lane and the strip joins the set
            r.until("the bar's chain (no band data yet)", 10_000) { r.shell.exclusiveMode && r.shell.isQuiescent() && r.holds() == 1 && r.held()?.second?.h == 6 && r.laneTagIn(Arm.RIGHT) != null }
            r.lib.vizFor = { BARS_DATA }
            val id = r.onLoop { r.player.state.track!!.id }
            for (l in r.lib.listeners) l.vizReady(id)
            r.until("the data arrived: the bars' chain open", 5_000) { r.shell.isQuiescent() && r.holds() == 2 && strip() != null && r.laneTagIn(Arm.RIGHT) != null }
            val miss = ArrayList<String>()
            // MUS-V1aF (b7): while the strip is held the window paints Music Mode once a second with its time line, never at
            // the bars' own rate (no lyrics here: about twice in 2 s), as Scope's pin counts it
            val paints0 = r.onLoop { r.shell.exclusiveRepaintsForTest() }
            delay(2_000)
            (r.onLoop { r.shell.exclusiveRepaintsForTest() } - paints0).let { if (it > 5) miss += "Music Mode repainted $it times in 2 s while the bars' chain was open" }
            val a = strip()!!
            fun panel() = synchronized(r.sim) { r.sim.right.panel.copyOf() }
            /** The runs of lit columns in the strip on RIGHT's panel, the most over [k] looks: the bars drawn. */
            suspend fun bars(k: Int = 8): Int = (0 until k).maxOf { val p = panel(); delay(60); var n = 0; var on = false
                for (x in a.x until a.right) { val lit = (a.y until a.bottom).any { y -> lv(p, x, y) > 0 }; if (lit && !on) n++; on = lit }; n }
            suspend fun look(what: String, want: Int) {
                val sh0 = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) }
                r.changes(a, 1_500).let { if (it < 15) miss += "$what: RIGHT's strip moved $it time(s) in 1.5 s" }
                if (!sh0.contentEquals(synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) })) miss += "$what: the phone wrote into the strip while its chain ran"
                bars().let { if (it != want) miss += "$what: $it bars on RIGHT's panel, not $want" }
                miss += besideTheLanes(r, what)
            }
            look("Bars beside the card's bar", 6)
            r.setRow("Visualizer", "Mirror bars")
            r.until("Mirror bars' chain open", 5_000) { r.shell.isQuiescent() && r.holds() == 2 && strip() == a && r.laneTagIn(Arm.RIGHT) != null }
            look("Mirror bars beside the card's bar", 6)
            val cy = a.y + (a.h - 1) / 2
            val p = panel()
            val skew = (a.x until a.right).count { x -> (1..(a.h - 1) / 2).any { k -> (lv(p, x, cy - k) > 0) != (lv(p, x, cy + k) > 0) } }
            if (skew > 0) miss += "Mirror bars: $skew column(s) of RIGHT's strip are not mirrored about row $cy"
            r.setRow("Music Mode · card", "off")
            r.until("card off: the strip alone", 5_000) { r.shell.isQuiescent() && r.holds() == 1 && strip() == a && r.laneTagIn(Arm.RIGHT) != null }
            look("Mirror bars alone", 8)
            // a seek ends the chain and a new one starts from the new place; its first flush printed for the report
            val s1 = r.starts(); val j1 = r.lines().size
            r.onLoop { r.player.seekTo(r.player.positionMs() + 20_000) }
            r.until("a new chain after a seek", 5_000) { r.starts() > s1 && r.laneTagIn(Arm.RIGHT) != null }
            delay(200)
            println("MUSV1A Mirror bars alone after a seek: ${r.flushesSince(j1, 2_500)}")
            r.onLoop { r.player.pause() }
            r.until("paused: the chain ended", 5_000) { r.shell.isQuiescent() && r.laneTagIn(Arm.RIGHT) == null && r.holds() == 0 }
            delay(300)
            val q = panel(); val truth = r.onLoop { r.shell.comp.truthForTest(false) }
            val off = (a.y until a.bottom).sumOf { y -> (a.x until a.right).count { x -> lv(q, x, y) != Pack.level(truth[x, y]) } }
            if (off > 0) miss += "paused: $off px of RIGHT's strip are not the window's paint"
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** MUS-V1aG: the window's own line lane (the function its lanes ask) and Music Mode's strip, read on the loop, so a case is
     *  sized by what the window itself paints — never a copy of its choice (MUS-V1b: plain calls, no reflection). */
    private fun windowLane(w: MusicGlasses): MusicMotion.LineLane? = w.lineLane()
    private fun windowStrip(w: MusicGlasses): Rect? = w.mmStrip

    /** MUS-V1aG (review pass 2, finding 1; D208 as the window must show it): the window's OWN choice of set, line by line
     *  (`MusicGlasses.lanesNow`), read at the shell's outputs. Music Mode at stage 5 with Bars, its band data and the card off
     *  (6 bars beside the Wipe), three lyric lines of 6 s: the first and the third fit the set beside the bars, the middle one
     *  misses it but fits the Wipe's own set — its length chosen with [MusicMotion.LineLane.needs] over the window's own
     *  picture of each candidate (the rig's second track carries them as its lines), so the case follows the face's sizes.
     *  The journal names the middle line once; while it is heard its row is held by the Wipe's own set without the strip, and
     *  the strip moves on RIGHT's panel as the phone's frames in the six-bar form; at the third line the strip is held again
     *  beside the row. */
    @Test
    fun aLineThatMissesTheSetBesideTheBarsKeepsItsWipeAndTheStripIsThePhonesFramesForIt(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            fun stamp(ms: Long) = "[%02d:%02d.%02d]".format(ms / 60_000, ms / 1000 % 60, ms % 1000 / 10)
            val short = listOf("1".repeat(40), "3".repeat(40), "4".repeat(40))
            fun noise(k: Int) = "#".repeat(k)
            // the probe: the short lines, then a candidate of k noise cells for each k (past the second track's end: never heard)
            val probe = Lyrics("test", (short.mapIndexed { i, s -> stamp(i * 1_000L) + s } +
                (1..80).map { k -> stamp(60_000L + k * 100L) + noise(k) }).joinToString("\n"))
            val real = java.util.concurrent.atomic.AtomicReference<Lyrics?>(null)
            r.lib.vizFor = { BARS_DATA }
            r.lib.lyricsFor = { id -> if (id == 2) probe else real.get() }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Bars", "Music Mode · visualizer" to "on", "Music Mode · card" to "off")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            r.until("Music Mode") { r.shell.exclusiveMode && r.shell.isQuiescent() }
            r.player.playQueue(r.lib.tracks.map { it.ref() }, 1, Mode.QUEUE, "test")
            r.until("the probe's lines in the window's own lane", 10_000) { r.onLoop { (windowLane(r.win)?.lines?.size ?: 0) > 80 && windowStrip(r.win) != null } }
            val stamps = listOf(0L, 6_000L, 12_000L, 18_000L)
            fun texts(k: Int) = listOf(short[0], noise(k), short[1], short[2])
            val (fitting, row) = r.onLoop {
                val own = windowLane(r.win)!!
                val six = MusicMotion.BarsSet(windowStrip(r.win)!!, BARS_DATA, MusicMotion.barsCount(false, true), false)
                fun lane(k: Int) = MusicMotion.LineLane("k$k", own.rect, stamps.zip(texts(k)).map { (t, s) -> LyricsSync.Line(t, s) }) { i ->
                    own.picture(own.lines.indexOfFirst { it.text == texts(k)[i] }.also { j -> check(j >= 0) { "no probe line for ${texts(k)[i]}" } }) }
                // MUS-V1b ruling 1: the window's own choice, the one function it asks — beside, the Wipe's own set, beside
                fun set(l: MusicMotion.LineLane, at: Long) = MusicMotion.chooseSet(l, at, null, six).let { it.line to it.strip }
                (1..80).filter { k -> lane(k).let { l -> set(l, 3_000) == (true to true) && set(l, 9_000) == (true to false) && set(l, 15_000) == (true to true) } } to own.rect
            }
            assertTrue(fitting.isNotEmpty(), "no line of noise cells misses the set beside 6 bars and fits the Wipe's own set in a row of ${row.w} px")
            val k = fitting[fitting.size / 2]
            real.set(Lyrics("test", stamps.zip(texts(k)).joinToString("\n") { (t, s) -> stamp(t) + s }))
            r.player.playQueue(r.lib.tracks.map { it.ref() }, 0, Mode.QUEUE, "test")
            val miss = ArrayList<String>()
            suspend fun within(ms: Long, cond: () -> Boolean): Boolean {
                val end = r.vt.millis() + ms
                while (r.vt.millis() < end) { if (cond()) return true; delay(10) }
                return cond()
            }
            fun held() = r.onLoop { r.shell.comp.laneHold.map { it.second } }
            fun open() = r.laneTagIn(Arm.RIGHT) != null
            fun pos() = r.player.positionMs()
            // line 1: the row and the strip in one set
            r.until("the first track again, its first line", 8_000) { r.player.state.track?.id == 1 && pos() < 3_000 && r.onLoop { windowLane(r.win)?.lines?.size } == 4 }
            assertTrue(within(5_000) { pos() < 5_500 && open() && held().let { h -> h.size == 2 && h.any { it.h == 64 } && h.any { it.w > 500 && it.h < 64 } } },
                "line 1: the row and the strip are not held in one set by 5.5 s: ${held()} — ${r.notes("lane").takeLast(4)}")
            val one = held(); val a = one.first { it.h == 64 }; val line = one.first { it.h < 64 }
            // line 2: the row held by the Wipe's own set, the strip out of it — the phone's frames, six bars
            r.until("into the second line", 6_000) { pos() > 6_200 }
            if (!within(3_000) { pos() < 9_000 && open() && held() == listOf(line) })
                miss += "line 2: the row is not held alone by the Wipe's own set by 9 s — held ${held()}, lane ${r.notes("lane").takeLast(4)}"
            else {
                // MUS-V1bF (review b 7): the strip is then the phone's, in the truth — every pixel beside the row held is what was composed
                miss += besideTheLanes(r, "line 2")
                var writes = 0; var last = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) }
                val end = r.vt.millis() + 1_500
                while (r.vt.millis() < end) { delay(10); val c = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) }; if (!c.contentEquals(last)) { writes++; last = c } }
                if (writes < 3) miss += "line 2: the phone wrote the strip $writes time(s) in 1.5 s"
                val bars = (0 until 8).maxOf { val p = synchronized(r.sim) { r.sim.right.panel.copyOf() }; delay(60); var n = 0; var on = false
                    for (x in a.x until a.right) { val lit = (a.y until a.bottom).any { y -> lv(p, x, y) > 0 }; if (lit && !on) n++; on = lit }; n }
                if (bars != 6) miss += "line 2: $bars bars on RIGHT's strip, not the six-bar form"
                if (held().any { it.h == 64 }) miss += "line 2: the strip is held inside the line: ${held()}"
                if (pos() >= 12_000) miss += "line 2: read past its end (${pos()} ms)"
            }
            // line 3: the strip held again beside the row
            r.until("into the third line", 6_000) { pos() > 12_200 }
            if (!within(4_500) { pos() < 16_500 && open() && held().let { h -> h.size == 2 && a in h && line in h } })
                miss += "line 3: the strip is not held again beside the row by 16.5 s — held ${held()}, lane ${r.notes("lane").takeLast(4)}"
            val said = r.notes("lane").filter { "misses the set beside the bars" in it }
            if (said.size != 1 || "lyric line 2 " !in said[0]) miss += "the journal names the line that misses the set beside the bars: $said"
            println("MUSV1AG $k noise cells (of ${fitting.first()}..${fitting.last()}): $said")
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** MUS-V1b ruling 5 (MUS-V1a-V2 finding 6): once the stage lane is off for the session (three of its writes refused) the lanes
     *  are not in force — no area is laid again for a set laid ahead, no chain opens — and Music Mode's strip is the window's own
     *  frames. Bars alone (8), its band data; the refusals start at a seek, whose new chain writes a new area. */
    @Test
    fun aStageOffForTheSessionTurnsTheLanesOffAndTheWindowsFramesShow(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { BARS_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Bars", "Music Mode · visualizer" to "on", "Music Mode · card" to "off")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            r.until("the bars' chain open", 10_000) { r.shell.exclusiveMode && r.shell.isQuiescent() && r.holds() == 1 && r.laneTagIn(Arm.RIGHT) != null }
            r.t.refuse = true
            r.onLoop { r.player.seekTo(r.player.positionMs() + 20_000) }
            r.until("three refused writes: staging off for the session", 30_000) { r.notes("stage").any { "off for the session" in it } }
            delay(1_000)
            val laid = r.notes("lane").count { "written for its programs" in it }
            val miss = ArrayList<String>()
            val strip = r.onLoop { r.win.mmStrip }!!
            var last = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; var n = 0
            val end = r.vt.millis() + 1_500
            while (r.vt.millis() < end) { delay(10); val c = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; if (!c.contentEquals(last)) { n++; last = c } }
            if (n < 4) miss += "the strip changed $n time(s) in 1.5 s in the phone's shadow after staging went off"
            delay(4_500)
            val again = r.notes("lane").count { "written for its programs" in it } - laid
            if (again > 0) miss += "$again area(s) laid again in 6 s after staging went off: ${r.notes("lane").takeLast(3)}"
            if (r.laneTagIn(Arm.RIGHT) != null || r.holds() != 0) miss += "a chain is open after staging went off: ${r.onLoop { r.shell.lanesForTest() }}"
            if (r.onLoop { r.shell.services.lanesInForce() }) miss += "the window is told the lanes are in force"
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** MUS-V1b (D218 rulings 2 and 8; the twin of [barsAndMirrorBarsAreTheGlassesOwnInMusicMode] and
     *  [scopesChainEndsAtASeekAPauseAndAStallAndStartsAgain]): Meter in Music Mode at stage 5 is the glasses' own — its strip held
     *  beside the card's bar and alone, the phone writing nothing into it while RIGHT's panel moves, every pixel beside the held
     *  rects the truth, Music Mode repainting about once a second; a seek starts a new chain, a pause ends it and RIGHT's strip
     *  is the meter's own paint at the paused place, a stall starts none while the place stands, and a notice over the set's box
     *  ends it. */
    @Test
    fun meterIsTheGlassesOwnInMusicModeAndItsChainEndsAsTheStripsDo(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { SCOPE_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Meter", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            fun strip(): Rect? = r.onLoop { r.shell.comp.laneHold.map { it.second }.firstOrNull { it.h == 64 } }
            r.until("the meter's chain beside the card's bar", 10_000) { r.shell.exclusiveMode && r.shell.isQuiescent() && r.holds() == 2 && strip() != null && r.laneTagIn(Arm.RIGHT) != null }
            val a = strip()!!
            val miss = ArrayList<String>()
            val paints0 = r.onLoop { r.shell.exclusiveRepaintsForTest() }
            delay(2_000)
            (r.onLoop { r.shell.exclusiveRepaintsForTest() } - paints0).let { if (it > 5) miss += "Music Mode repainted $it times in 2 s while the meter's chain was open" }
            suspend fun look(what: String) {
                val sh0 = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) }
                r.changes(a, 1_500).let { if (it < 15) miss += "$what: RIGHT's strip moved $it time(s) in 1.5 s" }
                if (!sh0.contentEquals(synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) })) miss += "$what: the phone wrote into the strip while its chain ran"
                miss += besideTheLanes(r, what)
            }
            look("Meter beside the card's bar")
            r.setRow("Music Mode · card", "off")
            r.until("card off: the meter alone", 5_000) { r.shell.isQuiescent() && r.holds() == 1 && strip() == a && r.laneTagIn(Arm.RIGHT) != null }
            look("Meter alone")
            val tag0 = r.laneTagIn(Arm.RIGHT); val s0 = r.starts()
            r.onLoop { r.player.seekTo(r.player.positionMs() + 20_000) }
            r.until("a new chain after a seek", 5_000) { r.starts() > s0 && r.laneTagIn(Arm.RIGHT).let { it != null && it != tag0 } }
            r.pauseShowsTheTruth(SCOPE_DATA, a, "Meter paused", viz = wm.damage.core.windows.music.MeterViz)
            val s1 = r.starts()
            r.player.play()
            r.until("a chain again", maxMs = 3_000) { r.starts() > s1 && r.laneTagIn(Arm.RIGHT) != null }
            delay(800)
            r.player.pcStopsServing()
            delay(1_500)
            val s2 = r.starts()
            delay(4_000)
            if (r.starts() != s2) miss += "a chain started while the place stood: ${r.notes("lane").takeLast(6)}"
            if (r.onLoop { r.shell.lanesOpenForTest }) miss += "a chain is open during the stall"
            r.player.pcServes = true
            r.until("a chain once the place moves", maxMs = 3_000) { r.starts() > s2 && r.laneTagIn(Arm.RIGHT) != null }
            r.setRow("Music Mode · card", "on")
            r.until("card on: the meter beside the bar", 5_000) { r.shell.isQuiescent() && r.holds() == 2 && strip() == a && r.laneTagIn(Arm.RIGHT) != null }
            val notes0 = r.notes("lane").size
            // a notice in the content's middle: its box meets the set's box (between the bar and the strip), so the chain ends
            r.shell.postNotice(wm.damage.core.shell.Notifications.Notice("SMS · TEST", "t1", "one line of body", "12:00"))
            delay(2_000)
            if (r.notes("lane").drop(notes0).none { "a notice box over a lane" in it })
                miss += "the notice over the box did not end the meter's chain: ${r.notes("lane").drop(notes0).takeLast(4)}"
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** MUS-V1b (D218 ruling 3): below stage 5 Meter is the phone's frames in the lanes' own picture — no lanes, RIGHT's strip
     *  moving in the phone's shadow, and each of eight pictures of it the meter's one paint (fixed seams, the fill at its true
     *  width, the ticks: [wm.damage.core.windows.music.MeterViz.paintMeter]) at a place up to 1.5 s before the song's. */
    @Test
    fun belowStage5MeterIsThePhonesFramesInTheLanesPicture(): Unit = virtualTest {
        val r = Rig(stage = 4)
        try {
            r.lib.vizFor = { SCOPE_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Meter", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            r.until("Music Mode", 5_000) { r.shell.exclusiveMode && r.shell.isQuiescent() }
            delay(500)
            val strip = r.onLoop { r.win.mmStrip }!!
            assertFalse(r.onLoop { r.shell.services.lanesInForce() }, "stage 4: no lanes")
            var last = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; var n = 0
            val end = r.vt.millis() + 1_500
            while (r.vt.millis() < end) { delay(10); val c = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; if (!c.contentEquals(last)) { n++; last = c } }
            assertTrue(n >= 4, "Meter below stage 5: its strip changed $n time(s) in 1.5 s in the phone's shadow")
            val miss = ArrayList<String>()
            repeat(8) { k ->
                val (pic, pos) = r.onLoop { synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) } to r.player.positionMs() }
                if (scopePlaces(pic, strip, SCOPE_DATA, pos - 1_500, pos + 100, wm.damage.core.windows.music.MeterViz).isEmpty())
                    miss += "picture ${k + 1} of RIGHT's strip at $pos ms is the meter's paint at no place within 1.5 s"
                delay(130)
            }
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** MUS-V1c (D245 rulings 1, 3 and 9; the twin of [meterIsTheGlassesOwnInMusicModeAndItsChainEndsAsTheStripsDo]): Pulse in Music
     *  Mode at stage 5 is the glasses' own — its strip held beside the card's bar and alone, the phone writing nothing into it while
     *  RIGHT's panel moves, every pixel beside the held rects the truth; a Global `Depth` changed while it plays leaves every chain
     *  at the strip's own disparity (Music Mode is EXCLUSIVE: no planes, so 0 at every Depth — `Shell.updatePlanes`); a seek starts
     *  a new chain, a pause ends it and RIGHT's strip is Pulse's own paint at the paused place, a stall starts none while the place
     *  stands, and a notice over the set's box ends it (in Music Mode no menu opens — every gesture but the double tap is
     *  swallowed — so the notice is the one box that can come over the lane). */
    @Test
    fun pulseIsTheGlassesOwnInMusicModeAndItsChainEndsAsTheStripsDo(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { PULSE_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Pulse", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            fun strip(): Rect? = r.onLoop { r.shell.comp.laneHold.map { it.second }.firstOrNull { it.h == 64 } }
            r.until("Pulse's chain beside the card's bar", 10_000) { r.shell.exclusiveMode && r.shell.isQuiescent() && r.holds() == 2 && strip() != null && r.laneTagIn(Arm.RIGHT) != null }
            val a = strip()!!
            val miss = ArrayList<String>()
            val paints0 = r.onLoop { r.shell.exclusiveRepaintsForTest() }
            delay(2_000)
            (r.onLoop { r.shell.exclusiveRepaintsForTest() } - paints0).let { if (it > 5) miss += "Music Mode repainted $it times in 2 s while Pulse's chain was open" }
            suspend fun look(what: String) {
                val sh0 = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) }
                r.changes(a, 1_500).let { if (it < 10) miss += "$what: RIGHT's strip moved $it time(s) in 1.5 s" }
                if (!sh0.contentEquals(synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) })) miss += "$what: the phone wrote into the strip while its chain ran"
                miss += besideTheLanes(r, what)
            }
            look("Pulse beside the card's bar")
            r.setRow("Music Mode · card", "off")
            r.until("card off: Pulse alone", 5_000) { r.shell.isQuiescent() && r.holds() == 1 && strip() == a && r.laneTagIn(Arm.RIGHT) != null }
            look("Pulse alone")
            val dOf = Regex("at disparity (-?[0-9]+)")
            for (depth in listOf(12, 0)) {
                val n0 = r.notes("lane").size
                r.shell.updateSettings { it.copy(depth = depth) }
                delay(1_200)
                val d = r.onLoop { r.shell.comp.laneDisparity(a) }
                val ds = r.notes("lane").filter { "a chain starts" in it }.mapNotNull { dOf.find(it)?.groupValues?.get(1)?.toInt() }
                println("MusicLaneShellTest: Pulse at Global Depth $depth: the strip's disparity $d, the chains' ${ds.distinct()}, lane notes since: ${r.notes("lane").drop(n0).takeLast(3)}")
                if (ds.any { it != d }) miss += "Depth $depth: a chain started at a disparity other than the strip's $d: ${ds.distinct()}"
                if (r.laneTagIn(Arm.RIGHT) == null) miss += "Depth $depth: no chain open 1.2 s after it"
            }
            look("Pulse after two Depth changes")
            val tag0 = r.laneTagIn(Arm.RIGHT); val s0 = r.starts()
            r.onLoop { r.player.seekTo(r.player.positionMs() + 10_000) }
            r.until("a new chain after a seek", 5_000) { r.starts() > s0 && r.laneTagIn(Arm.RIGHT).let { it != null && it != tag0 } }
            r.pauseShowsTheTruth(PULSE_DATA, a, "Pulse paused", viz = wm.damage.core.windows.music.PulseViz)
            val s1 = r.starts()
            r.player.play()
            r.until("a chain again", maxMs = 3_000) { r.starts() > s1 && r.laneTagIn(Arm.RIGHT) != null }
            delay(800)
            r.player.pcStopsServing()
            delay(1_500)
            val s2 = r.starts()
            delay(4_000)
            if (r.starts() != s2) miss += "a chain started while the place stood: ${r.notes("lane").takeLast(6)}"
            if (r.onLoop { r.shell.lanesOpenForTest }) miss += "a chain is open during the stall"
            r.player.pcServes = true
            r.until("a chain once the place moves", maxMs = 3_000) { r.starts() > s2 && r.laneTagIn(Arm.RIGHT) != null }
            r.setRow("Music Mode · card", "on")
            r.until("card on: Pulse beside the bar", 5_000) { r.shell.isQuiescent() && r.holds() == 2 && strip() == a && r.laneTagIn(Arm.RIGHT) != null }
            val notes0 = r.notes("lane").size
            // a notice in the content's middle: its box meets the set's box (between the bar and the strip), so the chain ends
            r.shell.postNotice(wm.damage.core.shell.Notifications.Notice("SMS · TEST", "t1", "one line of body", "12:00"))
            delay(2_000)
            if (r.notes("lane").drop(notes0).none { "a notice box over a lane" in it })
                miss += "the notice over the box did not end Pulse's chain: ${r.notes("lane").drop(notes0).takeLast(4)}"
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** MUS-V1cF (D248, which replaces D245 ruling 3): in Music Mode — the real path: no planes, every chain at disparity 0 — Pulse
     *  rests 8 px a side BEHIND the plane and its peak pose is AT it, one px a side nearer a pose, on both lenses. Every picture the
     *  engine draws into each lens's strip ([LensRec]) is the one paint of the pose its band's level names
     *  ([wm.damage.core.windows.music.PulseViz.paintPose]) moved 8 − q px outward — the left image left, the right image right — and
     *  the rest and the peak are both seen on both lenses. Red with the shift tied to 0, with the lenses swapped and with the rest
     *  and the peak exchanged. */
    @Test
    fun pulseRestsBehindThePlaneAndPeaksAtItOnBothLenses(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { PULSE_DEPTH }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Pulse", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            fun strip(): Rect? = r.onLoop { r.shell.comp.laneHold.map { it.second }.firstOrNull { it.h == 64 } }
            r.until("Pulse's chain on both lenses", 10_000) { r.shell.exclusiveMode && r.shell.isQuiescent() && strip() != null && r.laneTagIn(Arm.RIGHT) != null && r.laneTagIn(Arm.LEFT) != null }
            val a = strip()!!
            assertEquals(0, r.onLoop { r.shell.comp.laneDisparity(a) }, "Music Mode: the strip's chain at disparity 0 (no planes)")
            val viz = wm.damage.core.windows.music.PulseViz
            val m = wm.damage.core.windows.music.PulseViz.Geo(a)
            val n = viz.POSES
            fun lv(c: ByteArray, x: Int, y: Int): Int { val lx = x - a.x; val b = c[(y - a.y) * ((a.w + 1) / 2) + (lx shr 1)].toInt() and 0xFF; return if (lx and 1 == 0) b shr 4 else b and 0x0F }
            fun pose(c: ByteArray): Int = (a.x until a.right).maxOf { x -> lv(c, x, m.cy) } - viz.REST_LV     // the band's level on its middle row
            // each pose's picture on each lens, written from the ruling: 8 − q px a side behind the plane, the left image left
            val dx = listOf({ q: Int -> -(8 - q) }, { q: Int -> 8 - q })
            val want = (0..n).map { q -> dx.map { f -> wm.damage.core.gfx.Gray8(640, 480).also { viz.paintPose(it, m, q, f(q)) } } }
            val rec = LensRec(r.sim, a)
            r.sim.attachListener(rec)
            val t0 = r.vt.millis()
            fun seen(k: Int) = rec.pics[k].map { pose(it) }.toSet()
            while (r.vt.millis() - t0 < 12_000 && !(r.vt.millis() - t0 > 3_000 && (0..1).all { k -> seen(k).let { 0 in it && n in it } })) delay(200)
            r.sim.detachListener(rec)
            val miss = ArrayList<String>()
            for (k in 0..1) for (c in rec.pics[k]) {
                val lens = if (k == 0) "L" else "R"
                val q = pose(c)
                if (q !in 0..n) { miss += "$lens: the band's level ${q + viz.REST_LV} names no pose"; continue }
                val off = (a.y until a.bottom).sumOf { y -> (a.x until a.right).count { x -> lv(c, x, y) != Pack.level(want[q][k][x, y]) } }
                if (off > 0) miss += "$lens, pose $q: $off px of the strip are not the pose ${8 - q} px a side behind the plane (the band's columns " +
                    "${(a.x until a.right).filter { x -> lv(c, x, m.cy) == q + viz.REST_LV }.let { "${it.first()}..${it.last()}" }}, the pose's ${m.band(q, dx[k](q)).let { "${it.x}..${it.right - 1}" }})"
            }
            println("MusicLaneShellTest: Pulse's depth in Music Mode: ${rec.pics.map { it.size }} pictures of the L and R strips, poses seen L ${seen(0).sorted()} R ${seen(1).sorted()}")
            assertEquals(emptyList(), miss.distinct().take(8), "${miss.size} picture(s) off")
            for (k in 0..1) assertTrue(seen(k).let { 0 in it && n in it }, "${if (k == 0) "L" else "R"}: the rest and the peak both seen: ${seen(k).sorted()}")
        } finally { r.stop() }
    }

    /** MUS-V1c (D245 ruling 2; the twin of [belowStage5MeterIsThePhonesFramesInTheLanesPicture]): below stage 5 Pulse is the phone's
     *  frames in the lanes' own picture — no lanes, RIGHT's strip moving in the phone's shadow, and each of eight pictures of it the
     *  one paint ([wm.damage.core.windows.music.PulseViz.paintPulse]: the pose of the one function) at a place up to 1.5 s before the
     *  song's. */
    @Test
    fun belowStage5PulseIsThePhonesFramesInTheLanesPicture(): Unit = virtualTest {
        val r = Rig(stage = 4)
        try {
            r.lib.vizFor = { PULSE_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Pulse", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            r.until("Music Mode", 5_000) { r.shell.exclusiveMode && r.shell.isQuiescent() }
            delay(500)
            val strip = r.onLoop { r.win.mmStrip }!!
            assertFalse(r.onLoop { r.shell.services.lanesInForce() }, "stage 4: no lanes")
            var last = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; var n = 0
            val end = r.vt.millis() + 1_500
            while (r.vt.millis() < end) { delay(10); val c = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; if (!c.contentEquals(last)) { n++; last = c } }
            assertTrue(n >= 4, "Pulse below stage 5: its strip changed $n time(s) in 1.5 s in the phone's shadow")
            val miss = ArrayList<String>()
            repeat(8) { k ->
                val (pic, pos) = r.onLoop { synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) } to r.player.positionMs() }
                if (scopePlaces(pic, strip, PULSE_DATA, pos - 1_500, pos + 100, wm.damage.core.windows.music.PulseViz).isEmpty())
                    miss += "picture ${k + 1} of RIGHT's strip at $pos ms is Pulse's paint at no place within 1.5 s"
                delay(130)
            }
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    // ------------------------------------------------------------------------------------------------ the speaker ring
    /** The speaker ring's data: kicks two a second under a bass line (100 s; [wm.damage.core.windows.music.BarsRehearsal.kicks]). */
    private val RING_DATA = wm.damage.core.windows.music.BarsRehearsal.kicks(2_000, 500.0)
    /** The ring's depth pin: two seconds of kicks two a second with the bass silent between them, then a silent second, over and
     *  over (40 s) — each kick reaches the peak (pose 8) and the silence the rest (pose 0). */
    private val RING_DEPTH = wm.damage.core.windows.music.BarsRehearsal.bands(800) { fr, b -> if (b >= 8) 6 else if (fr % 60 < 40 && fr % 10 in 0..1) 14 else 0 }

    /** The twin of [pulseIsTheGlassesOwnInMusicModeAndItsChainEndsAsTheStripsDo] for the speaker ring: in Music Mode at stage 5 the
     *  ring is the glasses' own — its strip held beside the card's bar and alone, the phone writing nothing into it while RIGHT's
     *  panel moves, every pixel beside the held rects the truth; a seek starts a new chain; a pause ends it and RIGHT's strip is the
     *  ring's own paint at the paused place. */
    @Test
    fun speakerRingIsTheGlassesOwnInMusicModeAndItsChainEndsAsTheStripsDo(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { RING_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Speaker ring", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            assertEquals("Speaker ring", r.onLoop { r.win.appSettings().first { it.name == "Visualizer" }.current() }, "the row takes the word")
            r.menuPick("Music Mode")
            fun strip(): Rect? = r.onLoop { r.shell.comp.laneHold.map { it.second }.firstOrNull { it.h == 64 } }
            r.until("the ring's chain beside the card's bar", 10_000) { r.shell.exclusiveMode && r.shell.isQuiescent() && r.holds() == 2 && strip() != null && r.laneTagIn(Arm.RIGHT) != null }
            val a = strip()!!
            val miss = ArrayList<String>()
            suspend fun look(what: String) {
                val sh0 = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) }
                r.changes(a, 1_500).let { if (it < 10) miss += "$what: RIGHT's strip moved $it time(s) in 1.5 s" }
                if (!sh0.contentEquals(synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) })) miss += "$what: the phone wrote into the strip while its chain ran"
                miss += besideTheLanes(r, what)
            }
            look("the ring beside the card's bar")
            r.setRow("Music Mode · card", "off")
            r.until("card off: the ring alone", 5_000) { r.shell.isQuiescent() && r.holds() == 1 && strip() == a && r.laneTagIn(Arm.RIGHT) != null }
            look("the ring alone")
            val tag0 = r.laneTagIn(Arm.RIGHT); val s0 = r.starts()
            r.onLoop { r.player.seekTo(r.player.positionMs() + 10_000) }
            r.until("a new chain after a seek", 5_000) { r.starts() > s0 && r.laneTagIn(Arm.RIGHT).let { it != null && it != tag0 } }
            r.pauseShowsTheTruth(RING_DATA, a, "the ring paused", viz = wm.damage.core.windows.music.RingViz)
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** D248 for the speaker ring (the twin of [pulseRestsBehindThePlaneAndPeaksAtItOnBothLenses]): in Music Mode — no planes, every
     *  chain at disparity 0 — the ring rests 8 px a side BEHIND the plane and its peak pose is AT it, one px a side nearer a pose, on
     *  both lenses. Every picture the engine draws into each lens's strip is the one paint of the pose its level names
     *  ([wm.damage.core.windows.music.RingViz.paintPose]) moved 8 − q px outward — the left image left, the right image right — and
     *  the rest and the peak are both seen on both lenses. Red with the shift tied to 0, the lenses swapped, or the size not scaled. */
    @Test
    fun speakerRingRestsBehindThePlaneAndPeaksAtItOnBothLenses(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { RING_DEPTH }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Speaker ring", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            fun strip(): Rect? = r.onLoop { r.shell.comp.laneHold.map { it.second }.firstOrNull { it.h == 64 } }
            r.until("the ring's chain on both lenses", 10_000) { r.shell.exclusiveMode && r.shell.isQuiescent() && strip() != null && r.laneTagIn(Arm.RIGHT) != null && r.laneTagIn(Arm.LEFT) != null }
            val a = strip()!!
            assertEquals(0, r.onLoop { r.shell.comp.laneDisparity(a) }, "Music Mode: the strip's chain at disparity 0 (no planes)")
            val viz = wm.damage.core.windows.music.RingViz
            val m = wm.damage.core.windows.music.RingViz.Geo(a)
            val n = viz.POSES
            fun lv(c: ByteArray, x: Int, y: Int): Int { val lx = x - a.x; val b = c[(y - a.y) * ((a.w + 1) / 2) + (lx shr 1)].toInt() and 0xFF; return if (lx and 1 == 0) b shr 4 else b and 0x0F }
            fun pose(c: ByteArray): Int = (a.y until a.bottom).maxOf { y -> (a.x until a.right).maxOf { x -> lv(c, x, y) } } - viz.REST_LV
            val dx = listOf({ q: Int -> -(8 - q) }, { q: Int -> 8 - q })
            val want = (0..n).map { q -> dx.map { f -> wm.damage.core.gfx.Gray8(640, 480).also { viz.paintPose(it, m, q, f(q)) } } }
            val rec = LensRec(r.sim, a)
            r.sim.attachListener(rec)
            val t0 = r.vt.millis()
            fun seen(k: Int) = rec.pics[k].map { pose(it) }.toSet()
            while (r.vt.millis() - t0 < 12_000 && !(r.vt.millis() - t0 > 3_000 && (0..1).all { k -> seen(k).let { 0 in it && n in it } })) delay(200)
            r.sim.detachListener(rec)
            val miss = ArrayList<String>()
            for (k in 0..1) for (c in rec.pics[k]) {
                val lens = if (k == 0) "L" else "R"
                val q = pose(c)
                if (q !in 0..n) { miss += "$lens: the ring's level ${q + viz.REST_LV} names no pose"; continue }
                val off = (a.y until a.bottom).sumOf { y -> (a.x until a.right).count { x -> lv(c, x, y) != Pack.level(want[q][k][x, y]) } }
                if (off > 0) miss += "$lens, pose $q: $off px of the strip are not the pose ${8 - q} px a side behind the plane (lit columns " +
                    "${(a.x until a.right).filter { x -> (a.y until a.bottom).any { y -> lv(c, x, y) != 0 } }.let { if (it.isEmpty()) "none" else "${it.first()}..${it.last()}" }}, the pose's ${m.drawn(q, dx[k](q)).let { "${it.x}..${it.right - 1}" }})"
            }
            println("MusicLaneShellTest: the speaker ring's depth in Music Mode: ${rec.pics.map { it.size }} pictures of the L and R strips, poses seen L ${seen(0).sorted()} R ${seen(1).sorted()}")
            assertEquals(emptyList(), miss.distinct().take(8), "${miss.size} picture(s) off")
            for (k in 0..1) assertTrue(seen(k).let { 0 in it && n in it }, "${if (k == 0) "L" else "R"}: the rest and the peak both seen: ${seen(k).sorted()}")
        } finally { r.stop() }
    }

    /** The twin of [belowStage5PulseIsThePhonesFramesInTheLanesPicture] for the speaker ring: below stage 5 it is the phone's frames in
     *  the lanes' own picture — no lanes, RIGHT's strip moving in the phone's shadow, and each of eight pictures of it the one paint
     *  ([wm.damage.core.windows.music.RingViz.paintRing]) at a place up to 1.5 s before the song's. */
    @Test
    fun belowStage5TheSpeakerRingIsThePhonesFramesInTheLanesPicture(): Unit = virtualTest {
        val r = Rig(stage = 4)
        try {
            r.lib.vizFor = { RING_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Speaker ring", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            r.until("Music Mode", 5_000) { r.shell.exclusiveMode && r.shell.isQuiescent() }
            delay(500)
            val strip = r.onLoop { r.win.mmStrip }!!
            assertFalse(r.onLoop { r.shell.services.lanesInForce() }, "stage 4: no lanes")
            var last = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; var n = 0
            val end = r.vt.millis() + 1_500
            while (r.vt.millis() < end) { delay(10); val c = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; if (!c.contentEquals(last)) { n++; last = c } }
            assertTrue(n >= 4, "the ring below stage 5: its strip changed $n time(s) in 1.5 s in the phone's shadow")
            val miss = ArrayList<String>()
            repeat(8) { k ->
                val (pic, pos) = r.onLoop { synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) } to r.player.positionMs() }
                if (scopePlaces(pic, strip, RING_DATA, pos - 1_500, pos + 100, wm.damage.core.windows.music.RingViz).isEmpty())
                    miss += "picture ${k + 1} of RIGHT's strip at $pos ms is the ring's paint at no place within 1.5 s"
                delay(130)
            }
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** MUS-V1a (D204 ruling 5): below stage 5 Bars and Mirror bars are the phone's frames — no lanes, the strip moving in the
     *  phone's own shadow. */
    @Test
    fun belowStage5BarsAndMirrorBarsAreThePhonesFrames(): Unit = virtualTest {
        val r = Rig(stage = 4)
        try {
            r.lib.vizFor = { BARS_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Bars", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            r.until("Music Mode", 5_000) { r.shell.exclusiveMode && r.shell.isQuiescent() }
            val safe = r.onLoop { r.shell.layout.safe }
            val strip = Rect(0, safe.bottom - 72, Geometry.PANEL_W, 64)
            for (look in listOf("Bars", "Mirror bars")) {
                r.setRow("Visualizer", look)
                delay(500)
                var last = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; var n = 0
                val end = r.vt.millis() + 1_500
                while (r.vt.millis() < end) { delay(10); val c = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; if (!c.contentEquals(last)) { n++; last = c } }
                assertFalse(r.onLoop { r.shell.services.lanesInForce() }, "stage 4: no lanes")
                assertTrue(n >= 4, "$look below stage 5: its strip changed $n time(s) in 1.5 s in the phone's shadow")
                // MUS-V1aF (b6): the phone's own form, 24 bars — never the glasses' 8/6/5 (the most runs of lit pixels on one
                // row of the strip, over eight looks at RIGHT's panel)
                val rows = IntArray(strip.h)
                repeat(8) { val p = synchronized(r.sim) { r.sim.right.panel.copyOf() }; delay(60)
                    for (dy in 0 until strip.h) { var k = 0; var on = false
                        for (x in strip.x until strip.right) { val lit = lv(p, x, strip.y + dy) > 0; if (lit && !on) k++; on = lit }
                        rows[dy] = maxOf(rows[dy], k) } }
                assertEquals(24, rows.max(), "$look below stage 5: ${rows.max()} bars on RIGHT's panel (runs a row: ${rows.toList()})")
            }
        } finally { r.stop() }
    }

    // ------------------------------------------------------------------------------------------------ MUS-V2a: Depth spectrum
    /** Depth spectrum's data — band frames, no envelope (100 s): a kick on the bass every half second, the mids sweeping every 4 s,
     *  the highs ticking four times a second. */
    private val DEPTH_DATA = wm.damage.core.windows.music.BarsRehearsal.bands(2_000) { fr, b -> when (b / 8) {
        0 -> maxOf(3, 14 - 3 * (fr % 10)); 1 -> Math.round(7 + 5 * kotlin.math.sin(2 * Math.PI * fr / 80.0)).toInt(); else -> if (fr % 5 == 2) 12 else 4 } }
    /** Depth spectrum's depth pin: two seconds loud (every band at 10, each group rising to 15 every half second, the three
     *  groups 150 ms apart) and one silent, over and over (40 s): each band reaches the peak on its own hits and rests in the
     *  silences. */
    private val DEPTH_DEPTH = wm.damage.core.windows.music.BarsRehearsal.bands(800) { fr, b -> if (fr % 60 >= 40) 0 else if ((fr + 3 * (b / 8)) % 10 == 0) 15 else 10 }
    /** The word's renderer, named by the word alone (the row's lookup). */
    private fun depthViz(): wm.damage.core.windows.music.VizRenderer =
        wm.damage.core.windows.music.Viz.byName("Depth spectrum") ?: fail("no visualizer of the word \"Depth spectrum\"")

    /** MUS-V2a (rulings 1, 4, 8; the twin of [pulseIsTheGlassesOwnInMusicModeAndItsChainEndsAsTheStripsDo]): Depth spectrum in
     *  Music Mode at stage 5 is the glasses' own — its strip held beside the card's bar and alone, the phone writing nothing into it
     *  while RIGHT's panel moves, every pixel beside the held rects the truth; a seek starts a new chain, a pause ends it and
     *  RIGHT's strip is Depth spectrum's own paint at the paused place, and a notice over the set's box ends it. */
    @Test
    fun depthSpectrumIsTheGlassesOwnInMusicModeAndItsChainEndsAsTheStripsDo(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { DEPTH_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Depth spectrum", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            fun strip(): Rect? = r.onLoop { r.shell.comp.laneHold.map { it.second }.firstOrNull { it.h == 64 } }
            r.until("Depth spectrum's chain beside the card's bar", 10_000) { r.shell.exclusiveMode && r.shell.isQuiescent() && r.holds() == 2 && strip() != null && r.laneTagIn(Arm.RIGHT) != null }
            val a = strip()!!
            val miss = ArrayList<String>()
            suspend fun look(what: String) {
                val sh0 = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) }
                r.changes(a, 1_500).let { if (it < 10) miss += "$what: RIGHT's strip moved $it time(s) in 1.5 s" }
                if (!sh0.contentEquals(synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) })) miss += "$what: the phone wrote into the strip while its chain ran"
                miss += besideTheLanes(r, what)
            }
            look("Depth spectrum beside the card's bar")
            r.setRow("Music Mode · card", "off")
            r.until("card off: Depth spectrum alone", 5_000) { r.shell.isQuiescent() && r.holds() == 1 && strip() == a && r.laneTagIn(Arm.RIGHT) != null }
            look("Depth spectrum alone")
            val tag0 = r.laneTagIn(Arm.RIGHT); val s0 = r.starts()
            r.onLoop { r.player.seekTo(r.player.positionMs() + 10_000) }
            r.until("a new chain after a seek", 5_000) { r.starts() > s0 && r.laneTagIn(Arm.RIGHT).let { it != null && it != tag0 } }
            r.pauseShowsTheTruth(DEPTH_DATA, a, "Depth spectrum paused", viz = depthViz())
            val s1 = r.starts()
            r.player.play()
            r.until("a chain again", maxMs = 3_000) { r.starts() > s1 && r.laneTagIn(Arm.RIGHT) != null }
            r.setRow("Music Mode · card", "on")
            r.until("card on: Depth spectrum beside the bar", 5_000) { r.shell.isQuiescent() && r.holds() == 2 && strip() == a && r.laneTagIn(Arm.RIGHT) != null }
            val notes0 = r.notes("lane").size
            r.shell.postNotice(wm.damage.core.shell.Notifications.Notice("SMS · TEST", "t1", "one line of body", "12:00"))
            delay(2_000)
            if (r.notes("lane").drop(notes0).none { "a notice box over a lane" in it })
                miss += "the notice over the box did not end Depth spectrum's chain: ${r.notes("lane").drop(notes0).takeLast(4)}"
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** MUS-V2a (ruling 4, D248's rule for each band): in Music Mode — no planes, every chain at disparity 0 — each of Depth
     *  spectrum's three bands rests 8 px a side BEHIND the plane and its peak pose is AT it, one px a side nearer a pose of its
     *  OWN group, on both lenses. Every picture the engine draws into each lens's strip ([LensRec]) is, written here from the
     *  ruling's words (the strip cut in three as the bars cut it, Pulse's band in each third, a band's level 4 + its pose), each
     *  band at the pose its level names moved 8 − q px outward — the left image left, the right image right — and each band's
     *  rest and peak are seen on both lenses. Red with a band's shift tied to 0 and with the lenses swapped. */
    @Test
    fun depthSpectrumsBandsRestBehindThePlaneAndPeakAtItOnBothLenses(): Unit = virtualTest {
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { DEPTH_DEPTH }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Depth spectrum", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            fun strip(): Rect? = r.onLoop { r.shell.comp.laneHold.map { it.second }.firstOrNull { it.h == 64 } }
            r.until("Depth spectrum's chain on both lenses", 10_000) { r.shell.exclusiveMode && r.shell.isQuiescent() && strip() != null && r.laneTagIn(Arm.RIGHT) != null && r.laneTagIn(Arm.LEFT) != null }
            val a = strip()!!
            assertEquals(0, r.onLoop { r.shell.comp.laneDisparity(a) }, "Music Mode: the strip's chain at disparity 0 (no planes)")
            val pulse = wm.damage.core.windows.music.PulseViz
            val n = pulse.POSES
            val cells = wm.damage.core.windows.music.MusicMotion.BarsGeo(a, 3, false).let { g -> (0..2).map { g.cell(it) } }
            val geos = cells.map { wm.damage.core.windows.music.PulseViz.Geo(it) }
            fun lv(c: ByteArray, x: Int, y: Int): Int { val lx = x - a.x; val b = c[(y - a.y) * ((a.w + 1) / 2) + (lx shr 1)].toInt() and 0xFF; return if (lx and 1 == 0) b shr 4 else b and 0x0F }
            // each band's pose: its level on its middle row, over its third
            fun poses(c: ByteArray): List<Int> = (0..2).map { i -> (cells[i].x until cells[i].right).maxOf { x -> lv(c, x, geos[i].cy) } - pulse.REST_LV }
            val dx = listOf({ q: Int -> -(8 - q) }, { q: Int -> 8 - q })
            val rec = LensRec(r.sim, a)
            r.sim.attachListener(rec)
            val t0 = r.vt.millis()
            fun seen(k: Int, i: Int) = rec.pics[k].map { poses(it)[i] }.toSet()
            fun all() = (0..1).all { k -> (0..2).all { i -> seen(k, i).let { 0 in it && n in it } } }
            while (r.vt.millis() - t0 < 15_000 && !(r.vt.millis() - t0 > 3_000 && all())) delay(200)
            r.sim.detachListener(rec)
            val miss = ArrayList<String>()
            for (k in 0..1) for (c in rec.pics[k]) {
                val lens = if (k == 0) "L" else "R"
                val q = poses(c)
                if (q.any { it !in 0..n }) { miss += "$lens: the bands' levels ${q.map { it + pulse.REST_LV }} name no poses"; continue }
                val want = wm.damage.core.gfx.Gray8(640, 480)
                for (i in 0..2) want.fillRect(geos[i].band(q[i], dx[k](q[i])), wm.damage.core.gfx.Level.of(pulse.REST_LV + q[i]))
                val off = (a.y until a.bottom).sumOf { y -> (a.x until a.right).count { x -> lv(c, x, y) != Pack.level(want[x, y]) } }
                if (off > 0) miss += "$lens, poses $q: $off px of the strip are not each band 8 − q px a side behind the plane"
            }
            println("MusicLaneShellTest: Depth spectrum's depth in Music Mode: ${rec.pics.map { it.size }} pictures of the L and R strips, poses seen " +
                (0..1).joinToString("; ") { k -> "${if (k == 0) "L" else "R"} ${(0..2).map { seen(k, it).sorted() }}" })
            assertEquals(emptyList(), miss.distinct().take(8), "${miss.size} picture(s) off")
            for (k in 0..1) for (i in 0..2) assertTrue(seen(k, i).let { 0 in it && n in it }, "${if (k == 0) "L" else "R"}, band $i: the rest and the peak both seen: ${seen(k, i).sorted()}")
        } finally { r.stop() }
    }

    /** MUS-V2a (ruling 8; the twin of [belowStage5PulseIsThePhonesFramesInTheLanesPicture]): below stage 5 Depth spectrum is the
     *  phone's frames in the lanes' own picture — no lanes, RIGHT's strip moving in the phone's shadow, and each of eight pictures
     *  of it the word's one paint at a place up to 1.5 s before the song's. */
    @Test
    fun belowStage5DepthSpectrumIsThePhonesFramesInTheLanesPicture(): Unit = virtualTest {
        val r = Rig(stage = 4)
        try {
            r.lib.vizFor = { DEPTH_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Depth spectrum", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            r.until("Music Mode", 5_000) { r.shell.exclusiveMode && r.shell.isQuiescent() }
            delay(500)
            val strip = r.onLoop { r.win.mmStrip }!!
            assertFalse(r.onLoop { r.shell.services.lanesInForce() }, "stage 4: no lanes")
            val viz = depthViz()
            var last = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; var n = 0
            val end = r.vt.millis() + 1_500
            while (r.vt.millis() < end) { delay(10); val c = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) }; if (!c.contentEquals(last)) { n++; last = c } }
            assertTrue(n >= 4, "Depth spectrum below stage 5: its strip changed $n time(s) in 1.5 s in the phone's shadow")
            val miss = ArrayList<String>()
            repeat(8) { k ->
                val (pic, pos) = r.onLoop { synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), strip) } to r.player.positionMs() }
                if (scopePlaces(pic, strip, DEPTH_DATA, pos - 1_500, pos + 100, viz).isEmpty())
                    miss += "picture ${k + 1} of RIGHT's strip at $pos ms is Depth spectrum's paint at no place within 1.5 s"
                delay(130)
            }
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
    }

    /** Rulings 2 and 8: Rain in tempo in Music Mode at stage 5 is the glasses' own — its strip held beside the card's
     *  bar and alone, RIGHT's strip moving while the phone writes nothing into it, every pixel beside the held rects the truth (the
     *  steps its chains start with printed: that each stretch ends where the rain is drained is `MusicRainTest`'s and the
     *  rehearsal's to check); a pause ends it and RIGHT's strip is the
     *  phone's streaks at the paused place (the window's truth, ruling 8's look). Below stage 5 the streaks are the phone's frames. */
    @Test
    fun rainIsTheGlassesOwnInMusicModeAndThePhonesStreaksBelowStage5(): Unit = virtualTest {
        val rain = wm.damage.core.windows.music.RainViz
        val r = Rig(stage = 5)
        try {
            r.lib.vizFor = { PULSE_DATA }
            r.up()
            r.onLoop { for ((row, v) in listOf("Visualizer" to "Rain in tempo", "Music Mode · visualizer" to "on")) r.win.appSettings().first { it.name == row }.apply(v) }
            r.menuPick("Music Mode")
            fun strip(): Rect? = r.onLoop { r.shell.comp.laneHold.map { it.second }.firstOrNull { it.h == 64 } }
            r.until("the rain's chain beside the card's bar", 10_000) { r.shell.exclusiveMode && r.shell.isQuiescent() && r.holds() == 2 && strip() != null && r.laneTagIn(Arm.RIGHT) != null }
            val a = strip()!!
            val miss = ArrayList<String>()
            suspend fun look(what: String) {
                val sh0 = synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) }
                r.changes(a, 1_500).let { if (it < 10) miss += "$what: RIGHT's strip moved $it time(s) in 1.5 s" }
                if (!sh0.contentEquals(synchronized(r.sim) { cut(r.sim.right.shadow.copyOf(), a) })) miss += "$what: the phone wrote into the strip while its chain ran"
                miss += besideTheLanes(r, what)
            }
            look("the rain beside the card's bar")
            r.setRow("Music Mode · card", "off")
            r.until("card off: the rain alone", 5_000) { r.shell.isQuiescent() && r.holds() == 1 && strip() == a && r.laneTagIn(Arm.RIGHT) != null }
            look("the rain alone")
            delay(9_000)
            val steps = Regex("a chain starts: .*?, ([0-9]+) steps").let { re -> r.notes("lane").mapNotNull { re.find(it)?.groupValues?.get(1)?.toInt() } }
            println("MusicLaneShellTest: the rain's chains start with stretches of ${steps.distinct()} steps; lane notes: ${r.notes("lane").takeLast(3)}")
            r.pauseShowsTheTruth(PULSE_DATA, a, "the rain paused", viz = rain)
            assertEquals(emptyList(), miss)
        } finally { r.stop() }
        val r4 = Rig(stage = 4)
        try {
            r4.lib.vizFor = { PULSE_DATA }
            r4.up()
            r4.onLoop { for ((row, v) in listOf("Visualizer" to "Rain in tempo", "Music Mode · visualizer" to "on")) r4.win.appSettings().first { it.name == row }.apply(v) }
            r4.menuPick("Music Mode")
            r4.until("Music Mode", 5_000) { r4.shell.exclusiveMode && r4.shell.isQuiescent() }
            delay(500)
            val strip = r4.onLoop { r4.win.mmStrip }!!
            assertFalse(r4.onLoop { r4.shell.services.lanesInForce() }, "stage 4: no lanes")
            val miss = ArrayList<String>()
            repeat(8) { k ->
                val (pic, pos) = r4.onLoop { synchronized(r4.sim) { cut(r4.sim.right.shadow.copyOf(), strip) } to r4.player.positionMs() }
                if (scopePlaces(pic, strip, PULSE_DATA, pos - 1_500, pos + 100, rain).isEmpty())
                    miss += "picture ${k + 1} of RIGHT's strip at $pos ms is the rain's streaks at no place within 1.5 s"
                delay(130)
            }
            assertEquals(emptyList(), miss)
        } finally { r4.stop() }
    }
}

/** MUS-V1b ruling 5: a start rig whose stage lane refuses its writes once [refuse] is set (as `StagingTest`'s spy refuses them). */
private class RefusingStartRig(sim: GlassFirmwareSim, scope: CoroutineScope, clock: () -> Long, c1StageFile: java.nio.file.Path) :
    StartRig(sim, scope, clock = clock, c1StageFile = c1StageFile) {
    @Volatile var refuse = false
    override suspend fun submit(flush: wm.damage.core.transport.FlushRequest): Long {
        if (flush.label == "STAGE" && refuse) throw IllegalStateException("test: the lane refuses the write")
        return super.submit(flush)
    }
}
