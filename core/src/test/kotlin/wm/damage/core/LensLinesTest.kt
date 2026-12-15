package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import wm.damage.core.comp.Compositor
import wm.damage.core.comp.IconDraw
import wm.damage.core.comp.PaintDraw
import wm.damage.core.comp.TextDraw
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.ContentKit
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.WindowView
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.wire.EvenHubMsg

/**
 * C4 K4d (D134 item 9): the last line of a three-line lens — Games' tables and standings, Music's queue card, Torrents' listing
 * — lies inside the band with its whole glyph box, so on text rows (`FIRMWARE.md` §8.9) it is text: it scrambles, it changes in
 * place. A line the band's edge cuts stays a picture. Context for the reader: Adam's own glasses on his own firmware fork;
 * nothing here contacts a device.
 */
class LensLinesTest {
    /** The four lists' own faces at the size and weight asked, as the PC draws them: Torrents' Fira Sans, Games' and Music's Clear Sans
     *  (any other face as it: a text-row staging needs a real face's sizes). C4 K4dF: in Clear Sans Torrents draws no third line at all. */
    internal object OwnFaces : TextRasterizer {
        private fun of(f: FontSpec): TextRasterizer = if (f.face == Face.LIST) FiraSansText else ClearSansText
        private fun m(f: FontSpec) = f.copy(face = if (f.face == Face.LIST) Face.LIST else Face.SYSTEM, italic = false)
        override fun measure(text: String, font: FontSpec) = of(font).measure(text, m(font))
        override fun metrics(font: FontSpec) = of(font).metrics(m(font))
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) = of(font).draw(surface, x, y, text, m(font), level)
        override fun covers(text: String, font: FontSpec) = of(font).covers(text, m(font))
    }

    /** [which]'s list in front at 352 by the real shell at ladder stage [stage], bound: its window's own gestures get there. */
    internal suspend fun withList(which: String, stage: Int, act: suspend (WindowListShellTest.Rig, DamageWindow) -> Unit) {
        val r = WindowListShellTest.Rig(stage = stage, features = if (stage == 6) 0x1dff else 0xdff, text = OwnFaces)
        try {
            val lib = MusicWindowTest.TestLib()
            val player = wm.damage.core.windows.music.SimMusicPlayer(lib)
            val games = wm.damage.core.windows.games.GamesCore()
            val win: DamageWindow = when (which) {
                "tables", "standings" -> wm.damage.core.windows.games.GamesGlasses(r.ct, r.scope, games,
                    wm.damage.core.app.LocalWindowSource(games, wm.damage.core.app.MemoryRecord(wm.damage.core.windows.games.GamesCore.ACTIONS)), worldSeed = 4211L)
                "queue" -> wm.damage.core.windows.music.MusicWindow(r.ct, lib, player, r.scope)
                else -> wm.damage.core.windows.torrents.TorrentsWindow(r.ct, TestTorrents(), r.scope)
            }
            r.shell.register(win)
            r.up()
            suspend fun g(e: Int, what: String) { r.shell.postGesture(e); delay(30); r.done(what) }
            suspend fun pick(label: String) {
                r.until("$which: the menu for $label") { r.shell.menuIsOpen }
                val i = r.shell.menuLabels.indexOfFirst { it.startsWith(label) }
                assertTrue(i >= 0, "$which: $label is not in ${r.shell.menuLabels}")
                repeat((i - r.shell.menuCursor).mod(r.shell.menuLabels.size)) { g(EvenHubMsg.EV_SCROLL_BOTTOM, "the menu") }
                g(EvenHubMsg.EV_CLICK, label)
            }
            if (which == "queue") r.onLoop { player.playQueue(lib.tracks.map { it.ref() }, 0, wm.damage.core.windows.music.Mode.entries.first(), "made up") }
            r.open(win.id)
            when (which) {
                "tables" -> { g(EvenHubMsg.EV_CLICK, "Hold'em"); r.until("the tables") { r.onLoop { win.title() } == "hold'em" } }
                "standings" -> { g(EvenHubMsg.EV_SCROLL_BOTTOM, "onto Standings"); g(EvenHubMsg.EV_CLICK, "Standings"); r.until("the standings") { r.onLoop { win.title() } == "standings" } }
                "queue" -> { g(EvenHubMsg.EV_CLICK, "the menu"); pick("Queue"); r.until("the queue") { r.onLoop { win.view() } is WindowView.ListView } }
                else -> { g(EvenHubMsg.EV_SCROLL_TOP, "onto the menu's row"); g(EvenHubMsg.EV_CLICK, "the menu"); pick("Browse"); r.until("browse") { r.onLoop { win.title() } == "browse" }
                    g(EvenHubMsg.EV_CLICK, "Newest"); r.until("the listing") { r.onLoop { win.title() } == "newest" } }
            }
            // a notice of the window's own over the list is left to leave, or closed where it has the focus: decided and posted in one turn of the
            // loop (C4 K4dF) — a double tap that finds no notice goes to the window, one level up
            repeat(40) { if (r.onLoop { r.shell.notificationsUpForTest().also { up ->
                if (up && r.shell.notificationsFocusedForTest()) r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK) } }) delay(1_000) }
            r.windowBound(which); r.done(which)
            r.until("$which: still the list in front") { r.onLoop { when (which) { "tables" -> win.title() == "hold'em"; "standings" -> win.title() == "standings"
                "queue" -> win.title().startsWith("queue"); else -> win.title() == "newest" } } }
            act(r, win)
        } finally { r.close() }
    }

    /** The rows of the list in front whose band form holds a line the band's edge cuts, as "row: the picture's place in the band" — and
     *  (C4 K4dF) the rows whose band form draws a third line at all, text or cut: one that starts 40 px or lower in the band (a second line starts at 26..34). */
    internal fun lines(r: WindowListShellTest.Rig, win: DamageWindow): Pair<List<String>, List<String>> = r.onLoop {
        val l = assertNotNull(r.shell.windowListBinding.staging, "staged").layout
        val v = win.view() as WindowView.ListView
        val kit = ContentKit(Compositor())
        val cut = ArrayList<String>(); val third = ArrayList<String>()
        for (row in 0 until v.rowCount()) {
            val draws = ArrayList<PaintDraw>()
            ListStaging.paintBandForm(v, kit, l, row) { tmp, b -> r.ct.survey(tmp, true, b, null, draws) }
            val words = draws.filterIsInstance<IconDraw>().filter { it.words }
            words.mapTo(cut) { "row $row: ${it.w}×${it.h} px at y ${it.y - l.lens.y} of the band's ${l.lens.h}" }
            (draws.filterIsInstance<TextDraw>().map { it.y to it.text } + words.map { it.y to "cut" }).filter { it.first - l.lens.y >= 40 }
                .mapTo(third) { "row $row at ${it.first - l.lens.y}: ${it.second}" }
        }
        cut to third
    }

    // real time: its windows' acts run on the memory record's executor, Torrents' listing and Music's library calls on
    // Dispatchers.IO and Games' bot on Dispatchers.Default — threads the stepped clock does not see
    @Test
    fun theLastLineOfAThreeLineLensIsTextOnTextRows_K4d(): Unit = runBlocking {
        for (which in listOf("tables", "standings", "queue", "listing")) withList(which, 6) { r, win ->
            val note = r.notes("liststage").last { it.startsWith("staged") }
            println("K4d lens lines, $which at 352: $note")
            assertNotNull(r.onLoop { r.shell.windowListBinding.staging!!.textRows }, "$which: on text rows: $note")
            val (cut, third) = lines(r, win)
            println("K4dF $which: ${third.size} third line(s), the first ${third.firstOrNull()}")
            assertTrue(third.isNotEmpty(), "$which: no row draws a third line, so there is nothing here to check")
            assertEquals(emptyList(), cut, "$which: lines the band's edge cuts")
            assertTrue(", 0 cut line(s))" in note, "$which: the note's count of them: $note")
        }
    }
}
