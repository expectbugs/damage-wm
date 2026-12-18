package wm.damage.core

import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import wm.damage.core.geom.Layout
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.ImageDecoder
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.WindowView
import wm.damage.core.shell.composeContent
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg

/**
 * Stage S2b (`FIRMWARE.md` §7.11 "A document", §8.9 "A document on text rows"): the scrolled documents of Files, Games,
 * Music and Torrents — the eight `DocView` sites beside Reader's — by the real shell with each real window in the
 * window-list rig ([WindowListShellTest.Rig]) at 352, in the windows' own faces ([LensLinesTest.OwnFaces]). Context for
 * the reader: Adam's own glasses on his own firmware fork; nothing here contacts a device; Files reads a temporary tree
 * ([FilesTree]: no program of his is started), Torrents a made-up provider ([TestTorrents]).
 * Real time: the windows' loads and Games' bots run on threads the stepped clock does not see (as [LensLinesTest]).
 */
class DocumentSitesShellTest {
    private val lists = WindowListShellTest()

    /** The eight sites; [local] those the glasses may draw — the others say why not (`DocView.unbound`). */
    enum class Site(val local: Boolean) {
        FILES_TEXT(true), FILES_IMAGE(false), GAMES_CHARACTER(true), GAMES_BANKROLL(true), GAMES_HISTORY(true), MUSIC_INFO(true),
        TORRENTS_DETAILS(false), TORRENTS_PAGE(true)
    }

    /** Any bytes as a grey picture, 560 × 900 (Files' image viewer cuts it into strips). */
    private object Picture : ImageDecoder {
        override fun decode(bytes: ByteArray) = ImageDecoder.Decoded(560, 900, ByteArray(560 * 900) { i -> ((i % 560 / 7 + i / 560 / 5) % 15 * 17).toByte() })
    }

    /** A tracker page with a long description (the made-up provider's is a dozen lines), its words the release's own;
     *  [last] the release last asked for. */
    private class LongPage(val p: TestTorrents) : wm.damage.core.windows.torrents.TorrentsProvider by p {
        @Volatile var last: String? = null
        override fun tlDetail(fid: String) = p.tlDetail(fid).copy(description = (1..30).joinToString("\n") {
            "Paragraph $it of release $fid: what the release holds, how it was made, and what it needs to play." }).also { last = fid }
    }

    /** Files' provider whose text reads wait for [gate] where it is set (a disk that takes its time). */
    private class Gated(val p: wm.damage.core.windows.files.FilesProvider) : wm.damage.core.windows.files.FilesProvider by p {
        @Volatile var gate: CountDownLatch? = null
        override fun readText(path: String, offset: Long, maxBytes: Int) = gate.let { g -> g?.await(); p.readText(path, offset, maxBytes) }
    }

    private class Opened(val r: WindowListShellTest.Rig, val win: DamageWindow, val files: Gated?, val page: LongPage?) {
        fun doc(): WindowView.DocView = r.onLoop { win.view() } as WindowView.DocView
    }

    /** [site]'s document in front by the real shell at ladder stage [stage], reached by the window's own gestures and
     *  menus; [lines] of prose for Files' text; [longInfo]: Music's playing track has genre, mood and style lists that wrap
     *  past the visible lines and a notch; [listing]: the releases Torrents' listing holds; [twoFiles]: Files' folder holds
     *  a second text, `other.txt`, of the same lines, its first 20 (more than the view) the same and the rest in reverse
     *  order — one wrapped line count, other lines past the view. */
    private suspend fun withSite(site: Site, stage: Int, lines: Int = 400, longInfo: Boolean = false, listing: Int = 50, twoFiles: Boolean = false,
                                 act: suspend (Opened) -> Unit) {
        val r = WindowListShellTest.Rig(stage = stage, features = if (stage == 6) 0x1dff else 0xdff, text = LensLinesTest.OwnFaces)
        val tree = if (site == Site.FILES_TEXT || site == Site.FILES_IMAGE) FilesTree() else null
        val files = tree?.let { Gated(it.files) }
        try {
            val lib = MusicWindowTest.TestLib()
            if (longInfo) lib.cat = lib.cat.copy(tracks = lib.cat.tracks.map { t -> if (t.id != 1) t else t.copy(
                genres = List(30) { "made-up genre $it" }, moods = List(30) { "made-up mood $it" }, styles = List(30) { "made-up style $it" }) })
            val page = LongPage(TestTorrents().also { it.listingRows = listing })
            val player = wm.damage.core.windows.music.SimMusicPlayer(lib)
            val games = wm.damage.core.windows.games.GamesCore()
            val win: DamageWindow = when (site) {
                Site.FILES_TEXT, Site.FILES_IMAGE -> wm.damage.core.windows.files.FilesWindow(r.ct, files!!, r.scope, decoder = Picture)
                Site.MUSIC_INFO -> wm.damage.core.windows.music.MusicWindow(r.ct, lib, player, r.scope)
                Site.TORRENTS_DETAILS, Site.TORRENTS_PAGE -> wm.damage.core.windows.torrents.TorrentsWindow(r.ct, page, r.scope)
                else -> wm.damage.core.windows.games.GamesGlasses(r.ct, r.scope, games,
                    wm.damage.core.app.LocalWindowSource(games, wm.damage.core.app.MemoryRecord(wm.damage.core.windows.games.GamesCore.ACTIONS)), worldSeed = 4211L)
            }
            r.shell.register(win)
            r.up()
            suspend fun g(e: Int, what: String) { r.shell.postGesture(e); delay(30); r.done("$site: $what") }
            suspend fun pick(label: String) = menuPick(r, "$site", label)
            fun level(): String = r.onLoop { (win as wm.damage.core.windows.games.GamesGlasses).levelName }
            when (site) {
                Site.FILES_TEXT, Site.FILES_IMAGE -> {
                    fun prose(order: List<Int>) = order.joinToString("\n", postfix = "\n") { "${DocumentRowsShellTest.ASCII[it % 8]} $it" }
                    val f = if (site == Site.FILES_TEXT) tree!!.file("notes.txt", prose((0 until lines).toList()))
                        else tree!!.file("picture.png", "made-up bytes")
                    if (twoFiles) tree!!.file("other.txt", prose((0 until 20) + (lines - 1 downTo 20)))
                    r.onLoop { r.shell.services.openWindow(win.id, "path:$f") }
                    // the listing and the deep link's cursor on the file come in one turn of the loop
                    r.until("$site: the folder listed, the file under the cursor") { r.onLoop { r.shell.currentWindowId() == win.id && win.title() != "locations" &&
                        (win.view() as? WindowView.ListView)?.let { it.rowCount() >= 2 } == true } }
                    r.done("$site: the folder")
                    g(EvenHubMsg.EV_CLICK, "the file's menu"); pick("Open")          // a tap on a file is its menu, Open first
                    r.until("$site: the file's document") { r.onLoop { (win.view() as? WindowView.DocView)?.lineCount()?.let { it > if (site == Site.FILES_TEXT) 100 else 20 } == true } }
                }
                Site.GAMES_BANKROLL -> { r.open(win.id); g(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Standings"); g(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Bankroll")
                    g(EvenHubMsg.EV_CLICK, "Bankroll"); r.until("$site: the bankroll") { level() == "BANKROLL" } }
                Site.GAMES_CHARACTER -> { r.open(win.id); g(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Standings"); g(EvenHubMsg.EV_CLICK, "Standings")
                    r.until("$site: the standings") { r.onLoop { win.title() } == "standings" }
                    g(EvenHubMsg.EV_SCROLL_BOTTOM, "the second character"); g(EvenHubMsg.EV_CLICK, "a character"); r.until("$site: a character") { level() == "CHARACTER" } }
                Site.GAMES_HISTORY -> { r.open(win.id); g(EvenHubMsg.EV_CLICK, "Hold'em"); r.until("$site: the tables") { r.onLoop { win.title() } == "hold'em" }
                    g(EvenHubMsg.EV_CLICK, "the first table"); pick("Sit down")
                    r.until("$site: your turn at the table", 120_000) { r.onLoop { (win as wm.damage.core.windows.games.GamesGlasses).isMyTurn } }
                    r.done("$site: your turn")
                    g(EvenHubMsg.EV_CLICK, "the action menu"); pick("Hand history"); r.until("$site: the hand's history") { level() == "HISTORY" } }
                Site.MUSIC_INFO -> { r.onLoop { player.playQueue(lib.tracks.map { it.ref() }, 0, wm.damage.core.windows.music.Mode.entries.first(), "made up") }
                    r.open(win.id); g(EvenHubMsg.EV_CLICK, "the menu"); pick("Track info"); r.until("$site: the track's info") { r.onLoop { win.title() } == "track" } }
                Site.TORRENTS_DETAILS -> { r.open(win.id); r.until("$site: the transfers") { r.onLoop { (win.view() as? WindowView.ListView)?.rowCount() ?: 0 } >= 3 }
                    g(EvenHubMsg.EV_CLICK, "the first transfer's menu"); pick("Details"); r.until("$site: the details") { r.onLoop { win.title() } == "details" } }
                Site.TORRENTS_PAGE -> { r.open(win.id); g(EvenHubMsg.EV_SCROLL_TOP, "onto the menu's row"); g(EvenHubMsg.EV_CLICK, "the menu"); pick("Browse")
                    r.until("$site: browse") { r.onLoop { win.title() } == "browse" }
                    g(EvenHubMsg.EV_CLICK, "Newest"); r.until("$site: the listing") { r.onLoop { win.title() == "newest" && (win.view() as? WindowView.ListView)?.rowCount()?.let { it > 2 } == true } }
                    g(EvenHubMsg.EV_CLICK, "the first release")
                    r.until("$site: the release's page") { r.onLoop { win.title() == "torrent" && (win.view() as? WindowView.DocView)?.lineCount()?.let { it > 30 } == true } } }
            }
            noNotice(r, "$site in front")
            assertTrue(r.onLoop { win.view() } is WindowView.DocView, "$site: a document in front")
            act(Opened(r, win, files, page))
        } finally { files?.gate?.countDown(); r.close(); tree?.close() }
    }

    /** [label] picked from the menu that opens: the cursor scrolled onto it, then a tap. */
    private suspend fun menuPick(r: WindowListShellTest.Rig, what: String, label: String) {
        suspend fun g(e: Int, x: String) { r.shell.postGesture(e); delay(30); r.done("$what: $x") }
        r.until("$what: the menu for $label") { r.shell.menuIsOpen }
        val i = r.shell.menuLabels.indexOfFirst { it.startsWith(label) }
        assertTrue(i >= 0, "$what: $label is not in ${r.shell.menuLabels}")
        repeat((i - r.shell.menuCursor).mod(r.shell.menuLabels.size)) { g(EvenHubMsg.EV_SCROLL_BOTTOM, "the menu") }
        g(EvenHubMsg.EV_CLICK, label)
    }

    /** A notice of the window's own over the document is left to leave, or closed where it has the focus. */
    private suspend fun noNotice(r: WindowListShellTest.Rig, what: String) {
        repeat(40) { if (r.onLoop { r.shell.notificationsUpForTest().also { up ->
            if (up && r.shell.notificationsFocusedForTest()) r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK) } }) delay(1_000) }
        r.done(what)
    }

    /** END against the window's own paint (the screen composed at the moved top line, shifted to each lens's plane) at every
     *  cursor of [ms]'s window, a notch [step] down and up on each lens — the last frame of every notch the glasses may draw
     *  there, the frames before it the same staged rows moving: where it is not, with the px that differ. */
    private fun endWalk(r: WindowListShellTest.Rig, v: WindowView.DocView, ms: ListStaging, step: Int): List<String> = r.onLoop {
        val w = assertNotNull(ms.window)
        val was = v.model.topLine
        val out = ArrayList<String>()
        for (c in 0 until ms.count) for (s in listOf(step, -step)) {
            val cp = c + s
            if (cp !in 0 until ms.count) continue
            val pan = ms.pan(ListStaging.WHOLE, s)
            val p = assertNotNull(ms.params(pan, cp))
            v.model.topLine = w.rowAt(cp)
            r.shell.composeContent()
            val screen = r.shell.comp.composed
            for (left in listOf(true, false)) {
                val dx = if (left) -ms.listD else ms.listD
                val truth = Gray8(screen.w, screen.h).also { g -> for (y in 0 until g.h) for (x in 0 until g.w) if (x - dx in 0 until g.w) g[x, y] = screen[x - dx, y] }
                val end = truth.copy().also { ms.paintEnd(pan, p, left, it) }
                val px = pan.areas(left).sumOf { a -> (a.y until a.bottom).sumOf { y -> (a.x until a.right).count { x -> end[x, y] != truth[x, y] } } }
                if (px != 0) out += "$c→$cp ${if (left) "LEFT" else "RIGHT"}: $px px"
            }
        }
        v.model.topLine = was
        r.shell.composeContent()
        out
    }

    /** One notch fired and every lane done after it: the images RIGHT took from the fire on (simulator bytes). */
    private suspend fun phoneNotch(o: Opened, eventId: Int, what: String): List<Int> {
        val r = o.r
        r.done("$what: before")
        val at = r.right.size
        r.fire(eventId)
        delay(1_500)
        r.done("$what: after")
        return r.right.drop(at).map { it.size }
    }

    /**
     * Each site at ladder stage 6. A site the glasses may draw whose lines run past the visible ones + a notch is staged
     * on text rows and bound (list 1 in slot 0, steps ± its lines a notch): END equals the window's own paint at every
     * cursor of its staged window both ways on each lens, and a notch down and up is fired and drawn by the glasses —
     * adopted, COMMITted, belief equal to both lenses, nothing drawn by the phone over the rows from the COMMIT on. One
     * whose lines fit (fewer than the visible lines + a notch) is no list in front and nothing is staged for it. Files'
     * image and Torrents' details are never bound: the reason is said in `liststage` and the phone draws the notch. The
     * first flush and all of a notch's images are printed (simulator, measured; the phone's are
     * [atStages4And5NoSiteIsAListInFront_S2b]'s at stage 5).
     */
    @Test
    fun eachSitesDocumentAtStage6_S2b(): Unit = runBlocking {
        val figures = ArrayList<String>()
        val fails = ArrayList<String>()
        // each site, and Music's info once more for a track whose lists wrap past the visible lines and a notch
        for ((site, long) in Site.entries.map { it to false } + (Site.MUSIC_INFO to true)) { val label = if (long) "$site (long)" else "$site"; try { withSite(site, 6, longInfo = long) { o ->
            val r = o.r
            val v = o.doc()
            val (n, visible, step) = r.onLoop { Triple(v.lineCount(), (r.shell.layout.content.h - 2 * Layout.CONTENT_PAD) / v.lineHeight, v.stepLines()) }
            val shape = "$n lines of ${v.lineHeight} px, $visible shown, $step a notch"
            when {
                !site.local -> {
                    val why = assertNotNull(r.onLoop { v.unbound() }, "$site: a reason not to be bound")
                    r.until("$site: its reason said") { r.notes("liststage").any { why in it } }
                    assertNull(r.onLoop { r.shell.windowFront() }, "$site: no list in front")
                    assertNull(r.onLoop { r.shell.windowListBinding.staging?.docShape }, "$site: no document staged")
                    val imgs = phoneNotch(o, CfwModes.EV_UPROLL, "$site: the phone's notch")
                    assertNull(r.onLoop { r.shell.windowListBinding.staging?.docShape }, "$site: still no document staged after a notch")
                    figures += "$site ($shape): never bound — \"$why\"; the phone's notch $imgs"
                }
                n < visible + step -> {
                    assertTrue(!long, "$label ($shape): the long track's lines fit")
                    assertNull(r.onLoop { r.shell.windowFront() }, "$site ($shape): its lines fit — no list in front")
                    assertNull(r.onLoop { r.shell.windowListBinding.staging?.docShape }, "$site ($shape): no document staged")
                    figures += "$site ($shape): fits, nothing to bind"
                }
                else -> {
                    r.windowBound("$site")
                    val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
                    val note = r.notes("liststage").last { it.startsWith("staged") }
                    val d = assertNotNull(ms.docShape, "$site: a document's staging: $note")
                    assertEquals(v.lineHeight to step, d.lineH to d.step, "$site: its shape")
                    val l = r.list()
                    assertEquals(step to -step, l.entryFor(CfwModes.EV_UPROLL)!!.step to l.entryFor(CfwModes.EV_DOWNROLL)!!.step, "$site: its entries step its lines a notch")
                    val w = assertNotNull(ms.window)
                    assertEquals(emptyList(), endWalk(r, v, ms, step), "$site: px where END is not the window's own paint")
                    r.windowBound("$site after the walk")
                    val at = r.right.size
                    lists.notch(r, CfwModes.EV_UPROLL, "$site: a notch down")
                    val down = r.right.drop(at).map { it.size }
                    lists.notch(r, CfwModes.EV_DOWNROLL, "$site: a notch up")
                    figures += "$label ($shape): staged ${ms.bytes} B, a window of ${w.size}; the glasses' notch $down — $note"
                }
            }
        } } catch (e: AssertionError) { fails += "$label: ${e.message}" } }
        println("S2b sites at 352, stage 6 (simulator, measured, DocumentSitesShellTest): ${figures.joinToString(" | ")}")
        assertEquals(emptyList(), fails, "the sites at stage 6")
    }

    /** Below ladder stage 6 no site's document is a list in front: at stages 4 and 5, with each site's document in front,
     *  three notches down and one up — `windowFront` is null after each, no `liststage` note is written, and the shell
     *  sends no message of the bound-list kinds on either lens (`DocumentRowsShellTest`'s stage-4/5 pin over the eight
     *  sites). The phone's notch at stage 5 is printed: the sites' "before" (simulator, measured). */
    @Test
    fun atStages4And5NoSiteIsAListInFront_S2b(): Unit = runBlocking {
        fun kind(s: ByteArray): String? {
            val m = s[0].toInt() and 0x7F
            val sub = if (s.size > 1) s[1].toInt() and 0xFF else -1
            return when {
                m == CfwModes.BIND_MODE -> "mode ${CfwModes.BIND_MODE} sub $sub"
                m == CfwModes.VSCALE_MODE -> "mode ${CfwModes.VSCALE_MODE}"
                m == CfwModes.MOTION_MODE && sub == CfwModes.MOTION_COMMIT -> "COMMIT"
                m == CfwModes.MOTION_MODE && sub == CfwModes.MOTION_DISCARD -> "DISCARD"
                m == CfwModes.MOTION_MODE && sub == CfwModes.MOTION_SETTLE -> (s[5].toInt() and 0xFF).takeIf { it != CfwModes.BIND_ALL }?.let { "SETTLE of list $it" }
                else -> null
            }
        }
        val figures = ArrayList<String>()
        val fails = ArrayList<String>()
        for (stage in listOf(4, 5)) for (site in Site.entries) try { withSite(site, stage) { o ->
            val r = o.r
            val notes0 = r.notes("liststage").size
            val at = r.right.size; val atLeft = r.left.size
            val fronts = ArrayList<String>()
            fun front(what: String) { r.onLoop { r.shell.windowFront() }?.let { fronts += "$what: ${it.id.words()}" } }
            front("in front")
            val first = phoneNotch(o, CfwModes.EV_UPROLL, "stage $stage, $site: notch 0 down")
            front("notch 0 down")
            for (k in 1 until 3) { phoneNotch(o, CfwModes.EV_UPROLL, "stage $stage, $site: notch $k down"); front("notch $k down") }
            phoneNotch(o, CfwModes.EV_DOWNROLL, "stage $stage, $site: a notch up"); front("a notch up")
            val bound = (r.right.drop(at) + r.left.drop(atLeft)).flatMap { r.subs(it) }.mapNotNull { kind(it) }
            assertEquals(emptyList(), fronts, "stage $stage, $site: no document as the list in front")
            assertEquals(emptyList(), r.notes("liststage").drop(notes0), "stage $stage, $site: no liststage note")
            assertEquals(emptyList(), bound, "stage $stage, $site: no message of the bound-list kinds")
            if (stage == 5) figures += "$site: ${first.firstOrNull()} B first, $first"
        } } catch (e: AssertionError) { fails += "stage $stage, $site: ${e.message}" }
        println("S2b sites at 352, stage 5, the phone's notch (simulator, measured, DocumentSitesShellTest): ${figures.joinToString(" | ")}")
        assertEquals(emptyList(), fails, "the sites at stages 4 and 5")
    }

    /**
     * Another document under a site's one window and level, with the same line count as the last one bound there — the
     * same Games character opened again after its career numbers changed, another release's tracker page, another text
     * file in Files' folder — is staged afresh before its first notch: each open is a fresh `DocModel`, so a new key
     * (`FIRMWARE.md` §7.11 "A document"), never the last document's staging offered again with its old rows (Torrents'
     * listing holds 4 releases here, so the first page stays resident beside it: with 35 rows the listing evicts it,
     * measured, simulator; Files' second text has the first one's lines in view, so a compose compares nothing that
     * tells them apart). Once bound: a staging that is not the last one; the last document's staging no longer resident,
     * and no other list left the cache for this one (§8.9 "Resident lists"); END the window's own paint at every cursor
     * both ways on each lens (none of the last document's lines drawn), and a notch the glasses' with nothing drawn by
     * the phone over its rows.
     */
    @Test
    fun anotherDocumentOfTheSameCountIsStagedAfreshBeforeItsFirstNotch_S2b(): Unit = runBlocking {
        val fails = ArrayList<String>()
        for (site in listOf(Site.GAMES_CHARACTER, Site.TORRENTS_PAGE, Site.FILES_TEXT)) try { withSite(site, 6, listing = 4, twoFiles = true) { o ->
            val r = o.r
            suspend fun g(e: Int, what: String) { r.shell.postGesture(e); delay(30); r.done("$site: $what") }
            r.windowBound("$site: the first document")
            val ms0 = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val id0 = assertNotNull(r.onLoop { r.shell.windowList.stagedFor?.second })
            val n0 = r.onLoop { o.doc().lineCount() }
            val notes0 = r.notes("liststage").size
            g(EvenHubMsg.EV_DOUBLE_CLICK, "back")
            when (site) {
                Site.GAMES_CHARACTER -> {
                    val games = o.win as wm.damage.core.windows.games.GamesGlasses
                    r.until("$site: the standings again") { r.onLoop { games.levelName } == "STANDINGS" }
                    // the character's career moves on (a tournament's result): two of its lines change, the count stays
                    r.onLoop { for (c in games.roster.characters) { c.career.wins += 1; c.career.lifetimeNet += 12_345 } }
                    g(EvenHubMsg.EV_CLICK, "the same character")
                    r.until("$site: the character again") { r.onLoop { games.levelName } == "CHARACTER" }
                }
                Site.FILES_TEXT -> {
                    r.until("$site: the folder again") { r.onLoop { o.win.view() is WindowView.ListView } }
                    g(EvenHubMsg.EV_SCROLL_BOTTOM, "onto the second file"); g(EvenHubMsg.EV_CLICK, "the second file's menu"); menuPick(r, "$site", "Open")
                    r.until("$site: the second file's document") { r.onLoop { o.win.title().startsWith("other") &&
                        (o.win.view() as? WindowView.DocView)?.lineCount()?.let { it > 100 } == true } }
                }
                else -> {
                    val page = assertNotNull(o.page)
                    val first = page.last
                    r.until("$site: the listing again") { r.onLoop { o.win.title() } == "newest" }
                    g(EvenHubMsg.EV_SCROLL_BOTTOM, "the second release"); g(EvenHubMsg.EV_CLICK, "the second release")
                    r.until("$site: the second release's page") { r.onLoop { o.win.title() == "torrent" && page.last != first &&
                        (o.win.view() as? WindowView.DocView)?.lineCount()?.let { it > 30 } == true } }
                }
            }
            noNotice(r, "$site: the other document in front")
            val v = o.doc()
            assertEquals(n0, r.onLoop { v.lineCount() }, "$site: the other document's line count (the case is the same count)")
            r.windowBound("$site: the other document")
            // what the resident lists did between the two documents: a list returned to, or one that left the cache
            println("S2b $site, between the two documents (simulator): ${r.notes("liststage").drop(notes0).filter { it.startsWith("back") || it.startsWith("left the cache") }}")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertTrue(ms !== ms0, "$site: the other document offered with the last one's staging")
            // the last document is never in front again: its staging left when this one's began (or was evicted for it)
            val left = r.notes("liststage").drop(notes0).filter { it.startsWith("left the cache") }
            assertTrue(r.onLoop { ms0 !in r.shell.windowList.stagings() }, "$site: the last document's staging still resident beside the other (left the cache: $left)")
            assertEquals(listOf("${id0.window} level ${id0.level}"), left.map { Regex("left the cache — (\\S+ level \\d+)").find(it)?.groupValues?.get(1) },
                "$site: the lists that left the cache between the two documents: $left")
            assertEquals(emptyList(), endWalk(r, v, ms, r.onLoop { v.stepLines() }), "$site: px where END is not the other document's own paint")
            r.windowBound("$site: after the walk")
            lists.notch(r, CfwModes.EV_UPROLL, "$site: the other document's first notch")
        } } catch (e: AssertionError) { fails += "$site: ${e.message}" }
        assertEquals(emptyList(), fails, "a document opened again with other lines")
    }

    /** Files' text grows while it is bound: the next 128 KiB chunk, asked as the top line nears the loaded end, arrives
     *  after the window round that top line is bound — a new staging of the longer text, bound again, and the notch after
     *  it the glasses' with nothing drawn by the phone over its rows ([WindowListShellTest.notch]). */
    @Test
    fun filesNextChunkIsANewStagingBeforeTheNextNotch_S2b(): Unit = runBlocking {
        withSite(Site.FILES_TEXT, 6, lines = 4_000) { o ->
            val r = o.r
            val v = o.doc()
            r.windowBound("the text bound")
            val n0 = r.onLoop { v.lineCount() }
            assertTrue(n0 < 4_000, "one chunk of the file read: $n0 lines")
            // the next chunk waits until the window round the new top line is bound
            val gate = CountDownLatch(1).also { o.files!!.gate = it }
            r.onLoop { v.model.topLine = n0 - 40; r.shell.composeContent() }
            r.windowBound("bound near the loaded end")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertEquals(n0, ms.total, "the staging holds the lines read so far")
            gate.countDown()
            r.until("the next chunk read") { r.onLoop { v.lineCount() } > n0 }
            r.until("a new staging of the longer text") { r.onLoop { r.shell.windowListBinding.staging?.let { it !== ms && it.total == v.lineCount() } == true } }
            r.windowBound("the longer text bound")
            lists.notch(r, CfwModes.EV_UPROLL, "the notch after the chunk")
            println("S2b Files' next chunk (simulator, DocumentSitesShellTest): $n0 → ${r.onLoop { v.lineCount() }} lines, a new staging, the notch the glasses'")
        }
    }
}
