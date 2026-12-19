package wm.damage.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import wm.damage.core.app.Confirm
import wm.damage.core.content.LocalContent
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.ActivationSource
import wm.damage.core.shell.BodyText
import wm.damage.core.shell.ConfirmSpec
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.KeyboardSurface
import wm.damage.core.shell.MenuSurface
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellServices
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Faces
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.SimTransport
import wm.damage.core.windows.feed.FeedWindow
import wm.damage.core.windows.feed.ScriptedFeed
import wm.damage.core.windows.files.FLocation
import wm.damage.core.windows.files.FilesProvider
import wm.damage.core.windows.files.FilesWindow
import wm.damage.core.windows.files.LocalFilesProvider
import wm.damage.core.windows.games.GamesWindow
import wm.damage.core.windows.games.kit.ActionLevel
import wm.damage.core.windows.music.Mode
import wm.damage.core.windows.music.MusicWindow
import wm.damage.core.windows.music.SimMusicPlayer
import wm.damage.core.windows.reader.ReaderWindow
import wm.damage.core.windows.tmux.TmuxWindow
import wm.damage.core.windows.torrents.TorrentsWindow

/**
 * POP P4a: the one confirm on the REAL rasterizer, in every face, Font size and Font style Global offers (each through a real
 * [Shell]'s own chrome text) at the four heights, with the confirms the windows really open. Tmux's (a kill and its second
 * step, a typed line short and long, a rename) are walked: the box is inside the content, no ink leaves it, its title and rows
 * fit, and the cursor's walk draws every line of the body whole. The other windows' (P4s) are opened the same way and measured:
 * a title or a label wider than the widest box raises, and that act could not be reached in that font.
 *
 * Nothing leaves the test: each shell is built over the firmware model and never started, the windows are over scripted
 * providers, a temp folder and records in memory (no tmux, no socket, no process, no audio), and no confirm's act is run but the
 * model table's buy-in.
 */
class ConfirmBoxTest {

    /** The text as the shell draws it, every string drawn kept: a line cut to fit is another string. */
    private class Taped(private val t: TextRasterizer) : TextRasterizer by t {
        val drawn = ArrayList<String>()
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) { drawn += text; t.draw(surface, x, y, text, font, level) }
    }

    private val longLine = "make " + (1..24).joinToString(" ") { "target-$it" } + " \"" + "x".repeat(70) + "\""

    /** The confirms Tmux opens, as it words them: (what, the box). */
    private fun tmuxConfirms(awt: AwtText, scope: CoroutineScope): List<Pair<String, MenuSurface.Spec>> {
        val out = ArrayList<MenuSurface.Spec>()
        val w = TmuxWindow(awt, ScriptedTmux(), scope)
        w.onRegistered(object : ShellServices {
            override fun requestRender(window: DamageWindow) {}
            override fun setOperation(op: String) {}
            override fun notifyInternal(source: String, body: String, urgent: Boolean, appId: String?, thread: String, target: String?, answer: Boolean) {}
            override fun openWindow(id: String, target: String?): Boolean = false
            override fun runOnShell(action: () -> Unit) = action()
            override fun docContentWidth(): Int = 560
            override fun docContentHeight(): Int = 384
            override fun openMenu(spec: MenuSurface.Spec, owner: DamageWindow?): Boolean { out += spec; return true }
        })
        fun list() = w.view() as WindowView.ListView
        w.open("session:beardos:claude")
        assertTrue(w.onTypedText("ls") && w.onTypedText(longLine), "a typed line asks")
        when (val v = w.view()) { is WindowView.DocView -> v.onTap(); is WindowView.CanvasView -> v.onTap!!(); else -> error("LIVE: $v") }
        list().let { it.onCommit(it.rowCount() - 1) }                    // Session…
        list().let { it.onCommit(it.rowCount() - 2) }                    // Kill session…, the row over "‹ back"
        list().let { it.onCommit(it.rowCount() - 3) }                    // Rename
        assertTrue(w.onTypedText("a new name for it"), "a rename asks")
        out[2].onCommit(ConfirmSpec.ACT)                                 // the kill's second step; its act is never run
        w.detach()
        assertEquals(listOf("Run this line?", "Run this line?", "Kill session?", "Rename the session?", "Kill session?"), out.map { it.title })
        return listOf("a line", "a long line", "a kill", "a rename", "a kill's second step").zip(out)
    }

    /** A window's confirms as it words them, opened through its own views: the boxes and keyboards it asked for, the last last. */
    private class Driven<W : DamageWindow>(val w: W) : ShellServices {
        val boxes = ArrayList<MenuSurface.Spec>()
        private val keys = ArrayList<KeyboardSurface.Spec>()
        override fun requestRender(window: DamageWindow) {}
        override fun setOperation(op: String) {}
        override fun notifyInternal(source: String, body: String, urgent: Boolean, appId: String?, thread: String, target: String?, answer: Boolean) {}
        override fun openWindow(id: String, target: String?): Boolean = false
        override fun runOnShell(action: () -> Unit) = synchronized(this) { action() }
        override fun docContentWidth(): Int = 560
        override fun docContentHeight(): Int = 384
        override fun openMenu(spec: MenuSurface.Spec, owner: DamageWindow?): Boolean { boxes += spec; return true }
        override fun openKeyboard(spec: KeyboardSurface.Spec, owner: DamageWindow?): Boolean { keys += spec; return true }

        init { on { w.onRegistered(this); w.onActivate(this, ActivationSource.MAIN) } }
        fun <T> on(f: () -> T): T = synchronized(this) { f() }
        fun wait(what: String, cond: () -> Boolean) {
            val end = System.currentTimeMillis() + 20_000
            while (!on(cond)) { check(System.currentTimeMillis() < end) { "never: $what — ${on { w.title() }}, ${on { boxes.map { it.title } }}" }; Thread.sleep(10) }
        }
        fun rows(): Int = on { (w.view() as WindowView.ListView).rowCount() }
        fun row(i: Int) = on { (w.view() as WindowView.ListView).let { it.onCommit(if (i < 0) it.rowCount() + i else i) } }
        fun tap() = on { when (val v = w.view()) { is WindowView.DocView -> v.onTap(); is WindowView.CanvasView -> v.onTap!!(); is WindowView.ListView -> v.onCommit(v.model.cursor) } }
        fun pick(label: String) = on { boxes.last().let { b -> b.onCommit(b.items.indexOfFirst { it.label == label }.also { check(it >= 0) { "'$label' not in ${b.items.map { i -> i.label }}" } }) } }
        fun type(line: String) = on { keys.last().onCommit(line) }
        /** The confirm just opened, and its second step where it asks twice (its act is never run). */
        fun asked(): List<MenuSurface.Spec> = on {
            val c = boxes.last() as ConfirmSpec
            if (!c.confirm.double) listOf(c) else { c.onCommit(ConfirmSpec.ACT); listOf(c, boxes.last()) }
        }
    }

    private fun otherConfirms(awt: AwtText, scope: CoroutineScope, tmp: java.nio.file.Path): List<MenuSurface.Spec> {
        val out = ArrayList<MenuSurface.Spec>()
        val name = "Some.Show.S01.Complete.2160p.WEB-DL.Case.Kept"
        // Files: a temp folder and its own trash; nothing is moved by the window
        val root = Files.createDirectories(tmp.resolve("files")); Files.writeString(root.resolve("$name.txt"), "x")
        Files.createDirectories(tmp.resolve("books"))
        val old = Files.writeString(tmp.resolve("$name.old"), "x")
        val local = LocalFilesProvider(tmp.resolve("books"), tmp.resolve("trash"), { error("nothing is opened") }, mountsFile = tmp.resolve("no-mounts"))
        local.trash(old.toString())
        val files = object : FilesProvider by local {
            override fun locations() = listOf(FLocation("SC", root.toString(), "mount", 1_000_000, 500_000)) + local.locations().filter { it.kind == "trash" }
        }
        Driven(FilesWindow(awt, files, scope)).apply {
            wait("the locations") { w.summary().line == "2 locations" }
            row(1); wait("the trash") { w.summary().line == "trash · 1" }
            row(0); pick("Delete forever"); val purge = asked()
            on { w.back() }; wait("the locations again") { w.summary().line == "2 locations" }
            row(0); wait("the folder") { w.summary().detail.contains("1 files") }
            row(0); pick("Delete"); out += asked()
            row(0); pick("Rename"); type("Another name"); out += asked()
            row(-1); pick("New folder"); type("A folder"); out += asked()
            out += purge
        }
        // Torrents: the scripted provider
        val qbt = ScriptedTorrents()
        Driven(TorrentsWindow(awt, qbt, scope)).apply {
            wait("the transfers") { w.open("t:${qbt.snapshot().transfers[0].hash}") }
            tap(); pick("Delete"); out += asked()
            tap(); pick("Delete + files"); out += asked()
            on { w.open("tl:241826800") }
            tap(); pick("Add to qBittorrent"); out += asked()
            tap(); pick("Add stopped"); out += asked()
        }
        // Music: the scripted library and the model player; no audio
        val lib = ScriptedMusic(); val player = SimMusicPlayer(lib)
        Driven(MusicWindow(awt, lib, player, scope)).apply {
            on { w.onTypedText("something loud") }; out += asked()
            player.playQueue(lib.search("e").take(3), 0, Mode.QUEUE, "a queue")
            wait("playing") { w.summary().line.startsWith("playing") }
            tap(); pick("Clear queue"); out += asked()
            on { w.open("pl:1") }; wait("its rows") { (w.view() as WindowView.ListView).rowCount() >= 5 }
            row(-1); pick("Play"); out += asked()
            row(-1); pick("Save queue over this"); out += asked()
            row(-1); pick("Delete"); out += asked()
            on { w.back() }; wait("the root") { if (w.levelDepth() > 1) w.back(); w.levelDepth() == 1 }
            tap(); pick("Browse"); row(-2); type("dragula"); wait("the results") { row(0); boxes.last() is ConfirmSpec }
            out += asked()
        }
        // Feed: the scripted sources
        Driven(FeedWindow(awt, ScriptedFeed(), scope)).apply {
            wait("popular") { w.open("src:popular") }; wait("its items") { w.itemsLoaded() }
            row(-1); pick("Mark all read"); out += asked()
        }
        // Games: a world in memory, the buy-in run so that a table is there to ask about
        Driven(GamesWindow(awt, scope, worldSeed = 1L)).apply {
            wait("the world") { w.bankroll.cash == 1_000 && w.roster.characters.isNotEmpty() }
            row(0); row(0); out += asked(); on { boxes.last().onCommit(ConfirmSpec.ACT) }
            wait("his turn") { w.isMyTurn }
            tap()
            val acts = boxes.last().items.map { it.label }
            for (a in acts.filter { it in setOf("Check", "Fold", "All-in") || it.startsWith("Call") }) { tap(); pick(a); out += asked() }
            tap(); pick("Cash out"); out += asked()
            on { w.back() }; wait("the root") { if (w.levelDepth() > 1) w.back(); w.levelDepth() == 1 }
            on { w.bankroll.cash = 123_400 }
            row(2); tap(); pick("Refill"); out += asked()
            // P4aF (b 7): the refill offered when broke (the tournament's end is a long drive: the call it makes), and the widest
            // rows of a sized action — at the largest amount an Int holds, over any stake the game can deal (modeled)
            on { w.bankroll.cash = 0; w.javaClass.getDeclaredMethod("offerRefillIfBroke").also { it.isAccessible = true }.invoke(w) }; out += asked()
            for (k in listOf(ActionLevel.Kind.CALL, ActionLevel.Kind.BET, ActionLevel.Kind.RAISE, ActionLevel.Kind.ALL_IN))
                out += ConfirmSpec(Confirm("3/4 pot?", (out.first { it.title == "Cash out?" } as ConfirmSpec).confirm.body, ActionLevel.confirmLabel(ActionLevel.Action(k, "", amount = Int.MAX_VALUE))), again = {}) {}
        }
        // Reader: a temp shelf
        val shelf = Files.createDirectories(tmp.resolve("shelf"))
        Files.writeString(shelf.resolve("$name.txt"), (1..200).joinToString("\n\n") { "Paragraph $it of it." })
        val id = LocalContent(shelf).library().single().id
        Driven(ReaderWindow(awt, LocalContent(shelf), scope)).apply {
            wait("the book") { w.open("book:$id") }; wait("its text") { w.title().contains("p.") }
            on { (w.view() as WindowView.DocView).model.topLine = 8; w.saveState() }
            on { w.appSettings().single { it.name == "Reset progress" }.let { it.apply(it.options()[1]) } }; out += asked()
        }
        return out
    }

    @Test
    fun theConfirmsOfTheOtherWindowsFitInEveryFontAndHeight_P4s() {
        val tmp = Files.createTempDirectory("confirm-box-others")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val bad = ArrayList<String>()
        try {
            val specs = otherConfirms(AwtText(), scope, tmp)
            println("ConfirmBoxTest: ${specs.map { "${it.title}${if ((it as ConfirmSpec).second) " (second)" else ""} ${it.items[1].label}" }}")
            assertEquals(listOf("Move to Trash?", "Rename?", "New folder?", "Delete forever?", "Delete forever?", "Delete the torrent?",
                "Delete it and its files?", "Delete it and its files?", "Add the torrent?", "Add it stopped?", "Ask for music?", "Clear the queue?",
                "Replace the queue?", "Replace the playlist?", "Replace the playlist?", "Delete the playlist?", "Delete the playlist?",
                "Grab from YouTube?", "Mark all read?", "Sit down?"), specs.map { it.title }.take(20))
            assertTrue(listOf("Cash out?", "Refill?", "Broke: refill?", "3/4 pot?", "Reset progress?").all { t -> specs.any { it.title == t } } && specs.size >= 29, "${specs.map { it.title }}")
            for (face in Faces.LABELS) for (scale in ShellSettings.SCALES) for (style in ShellSettings.STYLES) {
                val store = Persistence(tmp.resolve("$face-$scale-$style.json"))
                store.put("shell.settings", ShellSettings(fontFace = face, fontScale = scale, fontStyle = style).toJson())
                val m = Shell(AwtText(), SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true)), store, null, scope).menu
                for (l in ShellSettings.HEIGHTS.map { Layout(Rect(0, 0, 640, it)) }) for (spec in specs) {
                    val at = "$face ${Math.round(scale * 100)} % $style, height ${l.safe.h}, ${spec.title}"
                    try { m.requireFits(spec, l) } catch (e: IllegalStateException) { bad += "$at: ${e.message}"; continue }
                    m.openWith(spec)
                    if (!l.content.contains(m.rect(l)!!)) bad += "$at: the box ${m.rect(l)}, the content ${l.content}"
                    val body = (spec as ConfirmSpec).let { (if (it.second) ConfirmSpec.SECOND else "") + it.confirm.body }
                    val lines = m.bodyOf(spec, l)!!.lines.map { it.text }
                    if (lines.joinToString("").filterNot { it.isWhitespace() } != body.filterNot { it.isWhitespace() }) bad += "$at: the body's words are not the confirm's"
                    m.close()
                }
            }
        } finally { scope.cancel(); tmp.toFile().deleteRecursively() }
        assertTrue(bad.isEmpty(), "${bad.size}: ${bad.take(12).joinToString("; ")}")
    }

    @Test
    fun everyConfirmIsWholeInEveryFontAndHeight_P4a() {
        val tape = Taped(AwtText())
        val tmp = Files.createTempDirectory("confirm-box")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val bad = ArrayList<String>()
        var least = Int.MAX_VALUE to ""
        try {
            val specs = tmuxConfirms(AwtText(), scope)
            for (face in Faces.LABELS) for (scale in ShellSettings.SCALES) for (style in ShellSettings.STYLES) {
                val store = Persistence(tmp.resolve("$face-$scale-$style.json"))
                store.put("shell.settings", ShellSettings(fontFace = face, fontScale = scale, fontStyle = style).toJson())
                val m = Shell(tape, SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true)), store, null, scope).menu
                val font = "$face ${Math.round(scale * 100)} % $style"
                for (l in ShellSettings.HEIGHTS.map { Layout(Rect(0, 0, 640, it)) }) for ((what, spec) in specs) {
                    val at = "$font, height ${l.safe.h}, $what"
                    try { m.requireFits(spec, l) } catch (e: IllegalStateException) { bad += "$at: ${e.message}"; continue }
                    m.openWith(spec)
                    val box = m.rect(l)!!
                    if (!l.content.contains(box)) bad += "$at: the box $box, the content ${l.content}"
                    val b = m.bodyOf(spec, l)!!
                    if (b.visible < least.first) least = b.visible to at
                    tape.drawn.clear()
                    var stops = 0
                    do {
                        val g = Gray8(640, 480)
                        m.paint(g, l)
                        if (stops == 0 || stops == b.hidden) {
                            var out = 0
                            for (y in 0 until g.h) for (x in 0 until g.w) if (g[x, y] != 0 && !(x in box.x until box.right && y in box.y until box.bottom)) out++
                            if (out > 0) bad += "$at: $out px of ink outside the box, which nothing sends"
                        }
                        m.scroll(-1, l)
                        stops++
                    } while (m.selected() == BodyText.ON_BODY && stops <= b.hidden + 2)          // one over: the count below is wrong, and says so
                    if (stops != (if (b.hidden > 0) b.hidden + 2 else 1)) bad += "$at: $stops stops for ${b.hidden} hidden lines"
                    val missing = b.lines.map { it.text }.filter { it.isNotEmpty() && it !in tape.drawn }
                    if (missing.isNotEmpty()) bad += "$at: lines never drawn whole: $missing"
                    val body = (spec as ConfirmSpec).let { (if (it.second) ConfirmSpec.SECOND else "") + it.confirm.body }
                    if (b.lines.joinToString("") { it.text }.filterNot { it.isWhitespace() } != body.filterNot { it.isWhitespace() }) bad += "$at: the body's words are not the confirm's"
                    for (t in listOf(spec.title) + spec.items.map { it.label }) if (t !in tape.drawn) bad += "$at: \"$t\" is not drawn whole"
                    m.close()
                }
            }
        } finally { scope.cancel(); tmp.toFile().deleteRecursively() }
        println("ConfirmBoxTest: the fewest body lines in sight are ${least.first} — ${least.second}")
        assertTrue(bad.isEmpty(), "${bad.size}: ${bad.take(12).joinToString("; ")}")
    }
}
