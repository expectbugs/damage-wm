package wm.damage.core

import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import wm.damage.core.content.ContentHostServer
import wm.damage.core.content.LocalContent
import wm.damage.core.net.RemoteWin
import wm.damage.core.net.WinService
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.SimTransport
import wm.damage.core.windows.files.FEntry
import wm.damage.core.windows.files.FLocation
import wm.damage.core.windows.files.FilesProvider
import wm.damage.core.windows.files.PdfInfo
import wm.damage.core.windows.files.FilesService
import wm.damage.core.windows.files.FilesWindow
import wm.damage.core.windows.files.LocalFilesProvider
import wm.damage.core.windows.files.RemoteFilesProvider
import wm.damage.core.wire.EvenHubMsg

/**
 * The Files window (Adam's chosen first conversion, 2026-09-01): the
 * tap-is-a-context-menu grammar, the This-folder wrap row, the clipboard
 * slot, trash → restore, typed rename, viewer position persistence — and the
 * §16.10 window channel it rides (loopback request/blob/failure, and the
 * whole provider remoted through a real server).
 */
class FilesTest {
    /** Stage OP: the "Open on PC" of every real provider here — a test opens nothing on the PC. */
    @get:Rule val pc = NoPcOpen()

    /** Minimal services for the direct-activation checks (the rig's window is
     *  registered in a real shell; these calls only exercise the window). */
    private object FilesProbeServices : wm.damage.core.shell.ShellServices {
        override fun requestRender(window: wm.damage.core.shell.DamageWindow) {}
        override fun setOperation(op: String) {}
        override fun notifyInternal(source: String, body: String, urgent: Boolean,
            appId: String?, thread: String, target: String?, answer: Boolean) {}
        override fun openWindow(id: String, target: String?): Boolean = false
        override fun runOnShell(action: () -> Unit) = action()
        override fun docContentWidth(): Int = 560
        override fun docContentHeight(): Int = 384
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private var dump: () -> String = { "" }

    private suspend fun awaitTrue(what: String, ms: Long = 20_000, cond: () -> Boolean) {
        waitUntil(ms, 25, { "did not converge: $what [state: ${dump()}]" }) { cond() }
    }

    /** A deterministic world: one SC root (+ Trash when non-empty). */
    internal class Harness(tmp: Path, pc: NoPcOpen) {
        val root: Path = tmp.resolve("sc-root")
        val books: Path = tmp.resolve("books")
        val trash: Path = tmp.resolve("trash")
        val local = LocalFilesProvider(books, trash, opener = pc, decoder = null,
            mountsFile = tmp.resolve("no-mounts"))
        /** The calls that change files, as the window made them (P4s). */
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        /** P4aF: while set, a trash call is in flight: recorded, nothing moved yet. */
        @Volatile var hold: java.util.concurrent.CountDownLatch? = null
        val provider = object : FilesProvider by local {
            override fun locations(): List<FLocation> =
                listOf(FLocation("SC", root.toString(), "mount", 1_000_000, 500_000)) +
                    local.locations().filter { it.kind == "trash" }
            override fun thumb(path: String, sizePx: Int): wm.damage.core.gfx.Gray8? {
                thumbsAsked += path.substringAfterLast('/'); return local.thumb(path, sizePx)
            }
            override fun trash(path: String): String {
                calls += "trash:$path"
                hold?.let { check(it.await(30, java.util.concurrent.TimeUnit.SECONDS)) { "the held call was never let go" } }
                return local.trash(path)
            }
            override fun purge(id: String) { calls += "purge:$id"; local.purge(id) }
            override fun rename(path: String, newName: String): String { calls += "rename:$path:$newName"; return local.rename(path, newName) }
            override fun mkdir(dir: String, name: String): String { calls += "mkdir:$dir:$name"; return local.mkdir(dir, name) }
        }
        val thumbsAsked = java.util.concurrent.CopyOnWriteArrayList<String>()

        init {
            Files.createDirectories(root.resolve("sub"))
            Files.createDirectories(books)
            Files.writeString(root.resolve("sub").resolve("inner.txt"), "inner file\n")
            Files.writeString(root.resolve("a.txt"),
                (1..120).joinToString("\n") { "line $it of the a file" } + "\n")
        }
    }

    private class Rig(tmp: Path, pc: NoPcOpen) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val h = Harness(tmp, pc)
        val store = Persistence(tmp.resolve("state.json"))
        val transport = SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true))
        val shell = Shell(FakeText(), transport, store, null, scope)
        val win = FilesWindow(FakeText(), h.provider, scope)

        init {
            shell.register(win)
        }

        suspend fun start() {
            shell.start()
            shell.postGesture(EvenHubMsg.EV_CLICK)     // Main cursor 0 = Files
        }

        suspend fun stop() {
            shell.stop()
            scope.cancel()
        }

        fun tap() = shell.postGesture(EvenHubMsg.EV_CLICK)
        fun back() = shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
        fun down() = shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM)
        fun up() = shell.postGesture(EvenHubMsg.EV_SCROLL_TOP)
    }

    @Test
    fun mainEntryShowsTheLocationsListAndTheSwitcherResumesTheFolder(): Unit = runBlocking {
        // Adam's general rule, 2026-09-04 (HOLDEM.md §3).
        val tmp = Files.createTempDirectory("damage-files-activation")
        val r = Rig(tmp, pc)
        try {
            r.start()
            awaitTrue("locations listed") { r.win.summary().line == "1 locations" }
            r.tap()                                     // enter SC
            awaitTrue("browse lists the root") { r.win.title().endsWith("sc-root") }

            // the switcher RESUMES the open folder
            r.win.onDeactivate()
            r.win.onActivate(FilesProbeServices, wm.damage.core.shell.ActivationSource.SWITCHER)
            assertTrue(r.win.title().endsWith("sc-root"), "the switcher must resume the folder")

            // MAIN goes to the locations list
            r.win.onDeactivate()
            r.win.onActivate(FilesProbeServices, wm.damage.core.shell.ActivationSource.MAIN)
            assertEquals("locations", r.win.title(), "Main entry must land on the locations list")
            assertEquals(1, r.win.levelDepth())
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun twoTapNavigationAndMenuGrammar(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-nav")
        val r = Rig(tmp, pc)
        try {
            r.start()
            awaitTrue("locations listed") { r.win.summary().line == "1 locations" }
            r.tap()                                     // enter SC
            awaitTrue("browse lists the root") { r.win.title().endsWith("sc-root") }
            awaitTrue("entries arrive") { r.win.summary().detail.contains("1 folders") }

            // Adam's grammar: tap = context menu with Open first; two taps enter
            r.tap()
            awaitTrue("menu opens on the folder") { r.shell.menuIsOpen }
            r.tap()                                     // Open (cursor rests on it)
            awaitTrue("descended into sub") { r.win.title().endsWith("/sub") }
            assertFalse(r.shell.menuIsOpen)

            // double-tap ascends and restores the parent cursor
            r.back()
            awaitTrue("back at the root") { r.win.title().endsWith("sc-root") }

            // menu cancel: open on a row, double-tap closes, nothing navigates
            r.tap()
            awaitTrue("menu open") { r.shell.menuIsOpen }
            r.back()
            awaitTrue("menu cancelled") { !r.shell.menuIsOpen }
            assertTrue(r.win.title().endsWith("sc-root"), "cancel must not navigate")

            // back out to locations, then to Main
            r.back()
            awaitTrue("locations again") { r.win.summary().line.contains("locations") }
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    /** C4 K4c (K4b's "for the lead" 1): a list's staging paints every row's lens form; the picture under the cursor alone is loaded. */
    @Test
    fun onlyThePictureUnderTheCursorIsLoadedWhenEveryRowsLensFormIsPainted(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-thumb")
        val r = Rig(tmp, pc)
        try {
            for (i in 1..4) Files.write(r.h.root.resolve("p$i.png"), byteArrayOf(0))
            r.start()
            awaitTrue("locations") { r.win.summary().line == "1 locations" }
            r.tap()
            awaitTrue("entries") { r.win.summary().detail.contains("5 files") }
            r.down(); r.down()                          // sub, a.txt, p1.png
            awaitTrue("the picture under the cursor is asked for") { r.h.thumbsAsked.toList() == listOf("p1.png") }
            val painted = java.util.concurrent.CompletableFuture<Int>()
            r.shell.services.runOnShell {
                val v = r.win.view() as wm.damage.core.shell.WindowView.ListView
                val g = wm.damage.core.gfx.Gray8(640, 480)
                for (i in 0 until v.rowCount()) v.paintLens(g, wm.damage.core.geom.Rect(0, 0, 576, 64), i)
                painted.complete(v.rowCount())
            }
            assertEquals(7, painted.get(20, java.util.concurrent.TimeUnit.SECONDS))
            r.down()
            awaitTrue("the next one when the cursor comes to it") { "p2.png" in r.h.thumbsAsked }
            assertEquals(listOf("p1.png", "p2.png"), r.h.thumbsAsked.toList(), "a lens paint asks for no picture")
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun textViewerScrollAndPersistence(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-view")
        val r = Rig(tmp, pc)
        fun lines() = (r.win.view() as? wm.damage.core.shell.WindowView.DocView)?.lineCount() ?: -1
        dump = { "title='${r.win.title()}' lines=${lines()} state=${r.win.saveState()}" }
        try {
            r.start()
            awaitTrue("locations") { r.win.summary().line == "1 locations" }
            r.tap()
            awaitTrue("entries") { r.win.summary().detail.contains("1 folders") }
            r.down()                                    // cursor: sub → a.txt
            r.tap()
            awaitTrue("menu") { r.shell.menuIsOpen }
            r.tap()                                     // Open
            awaitTrue("text viewer open") { r.win.title() == "a.txt" }
            // the file's 120 lines laid out: the open's top line is 0 before any of them has arrived, and a notch handled
            // before the first chunk has no line to move to (the read is posted to the loop by the IO thread; a loop that
            // handles the Open tap before this test's first look gets the six notches first)
            awaitTrue("content loaded") {
                lines() >= 120 && (r.win.saveState()["viewTop"]?.jsonPrimitive?.intOrNull ?: -1) == 0
            }
            repeat(6) { r.down() }
            // all six notches × the 5-line step — wait for the FINAL position,
            // not the first processed notch (the earlier read raced the queue)
            awaitTrue("scrolled to 30") {
                (r.win.saveState()["viewTop"]?.jsonPrimitive?.intOrNull ?: 0) == 30
            }
            val top = 30
            r.stop()

            // §9.1 + the continuity substrate: a new shell restores the SAME
            // file at the SAME line
            val r2 = Rig(tmp, pc)
            dump = { "title='${r2.win.title()}' state=${r2.win.saveState()}" }
            r2.shell.start()
            awaitTrue("viewer restored") { r2.win.title() == "a.txt" }
            awaitTrue("position restored") {
                (r2.win.saveState()["viewTop"]?.jsonPrimitive?.intOrNull ?: -1) == top
            }
            r2.stop()
        } finally {
            r.scope.cancel()                            // a rig a failed wait left running ends with the test
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun clipboardCopyPasteAndTrashRestore(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-ops")
        val r = Rig(tmp, pc)
        dump = { "title='${r.win.title()}' menu=${r.shell.menuIsOpen} summary='${r.win.summary().line}/${r.win.summary().detail}' state=${r.win.saveState()}" }
        try {
            r.start()
            awaitTrue("locations") { r.win.summary().line == "1 locations" }
            r.tap()
            awaitTrue("entries") { r.win.summary().detail.contains("1 folders") }

            // copy a.txt: rows [sub, a.txt, ThisFolder]
            r.down()
            r.tap()
            awaitTrue("menu opened for a.txt") { r.shell.menuIsOpen && r.shell.menuTitle == "a.txt" }
            repeat(2) { r.down() }                      // Open→OpenOnPC→Copy
            r.tap()
            awaitTrue("clip armed") { r.win.title().contains("copy: a.txt") }

            // paste into sub via the folder menu ("Paste here" after Cut)
            r.up()                                      // cursor back to sub
            r.tap()
            awaitTrue("folder menu") { r.shell.menuIsOpen }
            repeat(4) { r.down() }                      // Open,OpenOnPC,Copy,Cut → Paste here
            r.tap()
            awaitTrue("pasted into sub") { Files.exists(r.h.root.resolve("sub").resolve("a.txt")) }

            // trash the original: a.txt menu → wrap up to Delete → confirm
            r.down()                                    // sub → a.txt
            r.tap()
            awaitTrue("menu") { r.shell.menuIsOpen }
            r.up()                                      // wrap to Delete (last row)
            r.tap()
            awaitTrue("confirm menu") { r.shell.menuIsOpen }
            r.down()                                    // Cancel → Move to Trash
            r.tap()
            awaitTrue("moved to trash") { !Files.exists(r.h.root.resolve("a.txt")) }
            awaitTrue("manifest has it") { r.h.local.trashList().any { it.name == "a.txt" } }

            // back to locations: Trash appears; restore it
            r.back()
            awaitTrue("locations show trash") { r.win.summary().line == "2 locations" }
            r.down()                                    // SC → Trash
            r.tap()
            awaitTrue("trash listed") { r.win.summary().line.startsWith("trash") }
            r.tap()
            awaitTrue("trash menu") { r.shell.menuIsOpen }
            r.tap()                                     // Restore (row 0)
            awaitTrue("restored") { Files.exists(r.h.root.resolve("a.txt")) }
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun typedRenameConfirms(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-rename")
        val r = Rig(tmp, pc)
        try {
            r.start()
            awaitTrue("locations") { r.win.summary().line == "1 locations" }
            r.tap()
            awaitTrue("entries") { r.win.summary().detail.contains("1 folders") }
            r.down()                                    // a.txt
            r.tap()
            awaitTrue("menu") { r.shell.menuIsOpen }
            repeat(4) { r.down() }                      // → Rename
            r.tap()
            awaitTrue("rename armed (menu closed)") { !r.shell.menuIsOpen }
            r.transport.injectText("b.txt")
            awaitTrue("confirm menu for the typed name") { r.shell.menuIsOpen }
            // nothing renamed before the confirm
            assertTrue(Files.exists(r.h.root.resolve("a.txt")))
            r.down()                                    // Cancel → Apply
            r.tap()
            awaitTrue("renamed") { Files.exists(r.h.root.resolve("b.txt")) &&
                !Files.exists(r.h.root.resolve("a.txt")) }
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    /**
     * POP P4s (D96): Files' confirms are the one confirm. At rest on Cancel, where a tap calls nothing; a name is whole in its
     * case, however long; the act is the call it always was, on the path the box was opened on; a file gone from under
     * the box is said in words and nothing is moved. Temp directories; the calls are the provider's, recorded.
     * Seen red on `fe166830` by the box's shape only (its title held the name, its rows "Apply", no body); with the shape
     * checks printed there it is green: the rest, the calls and the refusal stood. What it proves of them is its rows'.
     */
    @Test
    fun filesConfirmsRestOnCancelAndActOnWhatTheyNamed_P4s(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-confirm")
        val r = Rig(tmp, pc)
        val h = ConfirmHands(r.shell)
        val long = "Z Rather Long Name " + "With Its Case Kept ".repeat(4) + "x".repeat(60) + ".txt"
        suspend fun entry(name: String) {
            awaitTrue("the list holds $name") { r.shell.isQuiescent() }
            var n = 0
            while (r.shell.onLoop { r.win.browseCursorName() } != name && n++ < 12) h.down()
            assertEquals(name, r.shell.onLoop { r.win.browseCursorName() })
            h.tap()
        }
        suspend fun typed(menu: String, line: String): BoxNow {
            h.pick(menu)
            awaitTrue("the keyboard for $menu") { r.shell.keyboardIsOpen }
            r.transport.injectText(line)
            return h.asked("$menu $line")
        }
        try {
            Files.writeString(r.h.root.resolve(long), "x")
            r.start()
            awaitTrue("locations listed") { r.win.summary().line == "1 locations" }
            h.tap()
            awaitTrue("entries") { r.win.summary().detail.contains("1 folders") }

            // Move to Trash, the long name
            val path = r.h.root.resolve(long).toString()
            entry(long); h.pick("Delete")
            val trash = h.asked("the trash")
            h.rest("the trash")
            assertEquals("[]", r.h.calls.toString(), "a tap at rest calls nothing")
            h.one(trash, "Move to Trash?", "Move to Trash", false, long)
            entry(long); h.pick("Delete"); h.asked("the trash again"); h.act()
            awaitTrue("trashed") { !Files.exists(Path.of(path)) }
            assertEquals(listOf("trash:$path"), r.h.calls.toList(), "the call it always was, once")
            assertEquals(null, r.shell.boxNow()?.rows, "asked once")

            // a typed rename
            r.h.calls.clear()
            entry("a.txt")
            val ren = typed("Rename", "Other Name.txt")
            h.rest("the rename")
            assertEquals("[]", r.h.calls.toString(), "a tap at rest renames nothing")
            h.one(ren, "Rename?", "Rename", false, "a.txt", "Other Name.txt")
            entry("a.txt"); typed("Rename", "Other Name.txt"); h.act()
            awaitTrue("renamed") { Files.exists(r.h.root.resolve("Other Name.txt")) }
            assertEquals(listOf("rename:${r.h.root.resolve("a.txt")}:Other Name.txt"), r.h.calls.toList())

            // a typed new folder, from the This-folder row
            r.h.calls.clear()
            awaitTrue("relisted") { r.shell.isQuiescent() }
            suspend fun thisFolder() {
                var n = 0
                while (r.shell.onLoop { r.win.browseCursorName() }?.startsWith('\u0000') != true && n++ < 12) h.down()
                h.tap()
            }
            thisFolder()
            val mk = typed("New folder", "Fresh One")
            h.rest("the new folder")
            assertEquals("[]", r.h.calls.toString(), "a tap at rest makes nothing")
            h.one(mk, "New folder?", "Create", false, "Fresh One")
            thisFolder(); typed("New folder", "Fresh One"); h.act()
            awaitTrue("made") { Files.isDirectory(r.h.root.resolve("Fresh One")) }
            assertEquals(listOf("mkdir:${r.h.root}:Fresh One"), r.h.calls.toList())

            // the file goes from under the box: words, and the trash holds what it held
            val held = r.h.local.trashList().map { it.name }
            entry("Other Name.txt"); h.pick("Delete"); h.asked("a file about to go")
            Files.delete(r.h.root.resolve("Other Name.txt"))
            h.act()
            h.said("trashing failed", "Other Name.txt does not exist")
            assertEquals(held, r.h.local.trashList().map { it.name }, "nothing moved")
            r.stop()
        } finally { r.scope.cancel(); tmp.toFile().deleteRecursively() }
    }

    /**
     * POP P4s (D96 item 3): deleting forever asks twice, because `FilesCore` says so (the glasses asked once before); a close
     * between the two steps forgets the first; the act is the entry the box named, and an entry restored meanwhile is
     * said in words, its file untouched. P4aF (D110 item 1): a folder is named as one, with everything in it and no size —
     * red on `9fba16df` ("'sub' (0B) is removed"). The asking twice: red on `fe166830` (the first act purged).
     */
    @Test
    fun deletingForeverAsksTwiceAndACloseForgetsTheFirst_P4s(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-purge")
        val r = Rig(tmp, pc)
        val h = ConfirmHands(r.shell)
        try {
            Files.writeString(r.h.root.resolve("Keep Me.txt"), "kept")
            val keep = r.h.local.trash(r.h.root.resolve("Keep Me.txt").toString())
            delay(5)
            val gone = r.h.local.trash(r.h.root.resolve("a.txt").toString())      // the newest: the list's first row
            r.start()
            awaitTrue("locations listed") { r.win.summary().line == "2 locations" }
            h.down(); h.tap()
            awaitTrue("trash listed") { r.win.summary().line.startsWith("trash") && r.shell.isQuiescent() }
            suspend fun ask(): BoxNow { h.tap(); h.pick("Delete forever"); return h.asked("the purge") }
            ask(); h.rest("the purge")
            assertEquals("[]", r.h.calls.toString(), "a tap at rest deletes nothing")
            h.tap(); h.pick("Stats")                                      // P4b: figures to read, no row to choose; a tap closes
            assertEquals(listOf("a.txt", "Size", "Was", "Trashed") to listOf<String>(), r.shell.deckWords.map { it.substringBefore(' ') } to r.shell.menuLabels)
            h.tap(); assertEquals(null to "[]", r.shell.boxNow() to r.h.calls.toString())
            val b = ask(); h.act()
            h.again("the purge") { r.h.calls }
            h.one(b, "Delete forever?", "Delete forever", true, "a.txt")
            h.back()
            assertEquals(null, r.shell.boxNow()?.rows, "closed between the steps")
            val first = ask()
            assertEquals(false, first.confirm?.second, "the close forgot the first step: it asks from the start")
            h.act(); h.again("the purge, anew") { r.h.calls }
            h.act()
            awaitTrue("deleted") { r.h.local.trashList().none { it.id == gone } }
            assertEquals(listOf("purge:$gone"), r.h.calls.toList(), "the entry the box named, once")

            // the other entry is restored elsewhere under the box
            awaitTrue("the trash relisted") { r.win.summary().line == "trash · 1" && r.shell.isQuiescent() }
            ask(); h.act(); h.asked("the second step over a restored entry")
            r.h.local.restore(keep)
            h.act()
            h.said("deleting forever failed", "no trash entry $keep")
            assertEquals("kept", Files.readString(r.h.root.resolve("Keep Me.txt")), "the restored file stands")

            // a folder: what goes is everything in it, and its row holds no size
            r.h.calls.clear()
            val dir = r.h.local.trash(r.h.root.resolve("sub").toString())
            h.back(); awaitTrue("the locations, the trash among them") { r.win.summary().line == "2 locations" && r.shell.isQuiescent() }
            h.tap(); awaitTrue("the trash holds the folder") { r.win.summary().line == "trash · 1" && r.shell.isQuiescent() }
            val f = ask(); h.act(); h.again("a folder") { r.h.calls }
            h.one(f, "Delete forever?", "Delete forever", true, "The folder 'sub', with everything in it,")
            assertFalse("0B" in f.confirm!!.confirm.body, f.confirm.confirm.body)
            h.act()
            awaitTrue("the folder deleted") { r.h.local.trashList().isEmpty() }
            assertEquals(listOf("purge:$dir"), r.h.calls.toList(), "once")
            r.stop()
        } finally { r.scope.cancel(); tmp.toFile().deleteRecursively() }
    }

    /** P4aF (D110 item 3): a place that has gone is refused in words, at the door every surface's act goes through.
     *  Red on `9fba16df`: the bare path (the JDK's own message), four ways of six. */
    @Test
    fun aPlaceThatHasGoneIsRefusedInWords_P4aF() {
        val tmp = Files.createTempDirectory("damage-files-gone")
        try {
            val local = LocalFilesProvider(Files.createDirectories(tmp.resolve("books")), tmp.resolve("trash"), opener = pc, decoder = null, mountsFile = tmp.resolve("no-mounts"))
            val here = Files.writeString(tmp.resolve("here.txt"), "here").toString()
            val gone = tmp.resolve("gone.txt").toString()
            val dir = tmp.resolve("gone-dir").toString()
            val said = listOf<Pair<String, () -> Unit>>(
                gone to { local.rename(gone, "other.txt") }, dir to { local.mkdir(dir, "new") },
                gone to { local.copy(gone, "$tmp") }, dir to { local.copy(here, dir) },
                gone to { local.move(gone, "$tmp") }, dir to { local.move(here, dir) },
            ).map { (p, act) -> "$p does not exist" to runCatching(act).exceptionOrNull()?.message }
            assertEquals(said.map { it.first }, said.map { it.second }, "rename, mkdir, copy (source, place), move (source, place)")
            assertEquals("here", Files.readString(Path.of(here)), "the file that is there stands")
        } finally { tmp.toFile().deleteRecursively() }
    }

    /** The rows under SC, by name, and the confirm of its Delete row. */
    private suspend fun askTrash(r: Rig, h: ConfirmHands, name: String): BoxNow {
        h.settle("the list")
        var n = 0
        while (r.shell.onLoop { r.win.browseCursorName() } != name && n++ < 12) h.down()
        assertEquals(name, r.shell.onLoop { r.win.browseCursorName() })
        h.tap(); h.pick("Delete")
        return h.asked("the trash of $name")
    }

    /**
     * P4aF (b 4): an act in flight — the provider's call held — refuses a second in words and makes no second call; let go,
     * the window works again. The behaviour stood before the stage: the row `P4aF-files-busy-ignored` is what it catches.
     */
    @Test
    fun anActInFlightRefusesASecondInWords_P4aF(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-flight")
        val r = Rig(tmp, pc)
        val h = ConfirmHands(r.shell)
        try {
            Files.writeString(r.h.root.resolve("b.txt"), "b")
            r.start(); awaitTrue("locations listed") { r.win.summary().line == "1 locations" }
            h.tap(); awaitTrue("entries") { r.win.summary().detail.contains("1 folders") }
            val held = java.util.concurrent.CountDownLatch(1).also { r.h.hold = it }
            val a = "trash:${r.h.root.resolve("a.txt")}"; val b = "trash:${r.h.root.resolve("b.txt")}"
            try {
                askTrash(r, h, "a.txt"); h.act()
                awaitTrue("the call in flight") { r.h.calls.toList() == listOf(a) }
                askTrash(r, h, "b.txt"); h.act()
                awaitTrue("said busy (${r.win.title()})") { "busy" in r.shell.onLoop { r.win.title() } }
                assertEquals(listOf(a), r.h.calls.toList(), "no second call")
            } finally { r.h.hold = null; held.countDown() }
            awaitTrue("the first act ended") { !Files.exists(r.h.root.resolve("a.txt")) && "1 files" in r.win.summary().detail }
            askTrash(r, h, "b.txt"); h.act()
            awaitTrue("the window works again") { !Files.exists(r.h.root.resolve("b.txt")) }
            assertEquals(listOf(a, b), r.h.calls.toList())
            r.stop()
        } finally { r.h.hold?.countDown(); r.scope.cancel(); tmp.toFile().deleteRecursively() }
    }

    /** P4aF (D110 item 7): an act whose answer the session's end dropped leaves Files busy no longer than that: the next
     *  session's restore resets it, as Music's does. Red on `9fba16df`: "busy — one operation at a time" at every act after it. */
    @Test
    fun aSessionsEndUnderAnActLeavesFilesUsable_P4aF(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-dropped")
        val r = Rig(tmp, pc)
        val h = ConfirmHands(r.shell)
        try {
            Files.writeString(r.h.root.resolve("b.txt"), "b")
            r.start(); awaitTrue("locations listed") { r.win.summary().line == "1 locations" }
            h.tap(); awaitTrue("entries") { r.win.summary().detail.contains("1 folders") }
            val held = java.util.concurrent.CountDownLatch(1).also { r.h.hold = it }
            askTrash(r, h, "a.txt"); h.act()
            awaitTrue("the call in flight") { r.h.calls.size == 1 }
            h.stopBeforeTheAnswer {
                r.h.hold = null; held.countDown()
                awaitTrue("it ended") { !Files.exists(r.h.root.resolve("a.txt")) }
            }
            r.shell.start(); h.settle("the next session")
            r.shell.services.runOnShell { r.shell.services.openWindow("files", "path:${r.h.root}/") }
            awaitTrue("the folder again (${r.win.title()})") { r.shell.isQuiescent() && r.shell.onLoop { r.win.browseCursorName() } != null }
            askTrash(r, h, "b.txt"); h.act()
            awaitTrue("the next act goes (${r.win.title()})") { !Files.exists(r.h.root.resolve("b.txt")) }
            r.stop()
        } finally { r.h.hold?.countDown(); r.scope.cancel(); tmp.toFile().deleteRecursively() }
    }

    @Test
    fun menuDefersNotifications(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-menu-notice")
        val r = Rig(tmp, pc)
        try {
            r.start()
            awaitTrue("locations") { r.win.summary().line == "1 locations" }
            r.tap()
            awaitTrue("entries") { r.win.summary().detail.contains("1 folders") }
            r.tap()
            awaitTrue("menu open") { r.shell.menuIsOpen }
            r.shell.postNotice(wm.damage.core.shell.Notifications.Notice(
                "SMS · TEST", "t", "shows beneath the menu", "12:00"))
            // P3a (D54 item 3): shown beneath the menu, without focus — the menu keeps the gestures (decision 6's wait is
            // the wheel's and the keyboard's now)
            awaitTrue("the notice shows beneath the menu") { r.shell.notifications.active }
            assertTrue(r.shell.menuIsOpen && !r.shell.notifications.focused, "the menu keeps focus over the box beneath it")
            // an EMERGENCY cancels the menu and shows FIRST — ahead of the
            // parked ordinary box (R2#3: addLast seated the ordinary box
            // ahead of the alert, inverting "the emergency shows now")
            r.shell.postNotice(wm.damage.core.shell.Notifications.Notice(
                "WEA · ALERT", "e", "tornado warning", "12:01", emergency = true))
            awaitTrue("the emergency cancels the menu") { !r.shell.menuIsOpen }
            // poll for the FINAL state: the test thread can observe the
            // transient mid-handleNotice seat (the parked box) between the
            // menu close and the requeue+post on the loop
            awaitTrue("the EMERGENCY shows first, not the parked ordinary box") {
                r.shell.notifications.current?.emergency == true
            }
            assertTrue(r.shell.queuedNow().any { it.source.startsWith("SMS") },
                "the parked ordinary box waits BEHIND the emergency")
            r.stop()
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun pdfpageRestoreSurvivesActivationAndSavesHonestly(): Unit = runBlocking {
        // R4#1: the pdfpage restore is the ONE async viewer create — level is
        // transiently BROWSE while pdfInfo walks. Before the fix, onActivate's
        // refreshList ++navSeq'd the very open the restore launched (dropped,
        // deterministically), and a save in the window re-stamped BROWSE over
        // the peer's real VIEW state — closing the PDF on the OTHER device.
        val tmp = Files.createTempDirectory("damage-files-pdfrestore")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val h = Harness(tmp, pc)
            val pdf = h.root.resolve("scan.pdf")
            Files.writeString(pdf, "%PDF-1.4 fake")
            val gate = java.util.concurrent.CountDownLatch(1)
            val gated = object : FilesProvider by h.provider {
                override fun pdfInfo(path: String): PdfInfo {
                    gate.await()                    // held until the test releases it
                    return PdfInfo(pages = 2, textChars = 0)   // → pdfpage mode
                }
                override fun pdfPage(path: String, page: Int, widthPx: Int): ByteArray =
                    ByteArray(8)                    // undecodable; the viewer still exists
            }
            val store = Persistence(tmp.resolve("state.json"))
            store.put("window.files", buildJsonObject {
                put("level", "VIEW")
                put("locationPath", h.root.toString())
                put("locationKind", "mount")
                put("cwd", h.root.toString())
                put("viewPath", pdf.toString())
                put("viewName", "scan.pdf")
                put("viewMode", "pdfpage")
                put("viewTop", 30)
            })
            store.put("shell.state", buildJsonObject {
                put("current", "files")
                put("mode", "WINDOW")
                put("mainCursor", "0")
            })
            val shell = Shell(FakeText(), SimTransport(GlassFirmwareSim(), scope,
                SimTransport.Timing(instant = true)), store, null, scope)
            val win = FilesWindow(FakeText(), gated, scope)
            shell.register(win)
            shell.start()                            // restore + onActivate, pdfInfo gated

            // while the open is in flight, the SAVED state must be the VIEW
            // being restored — not the transient BROWSE (the freshen door)
            val mid = win.saveState()
            assertEquals("VIEW", mid["level"]!!.jsonPrimitive.content,
                "mid-restore save must report the VIEW being restored")
            assertEquals("pdfpage", mid["viewMode"]!!.jsonPrimitive.content)

            gate.countDown()
            awaitTrue("the pdfpage viewer survives activation") {
                val s = win.saveState()
                s["level"]!!.jsonPrimitive.content == "VIEW" &&
                    s["viewMode"]!!.jsonPrimitive.content == "pdfpage" &&
                    win.title().contains("p.")       // the viewer EXISTS (titleLine)
            }
            shell.stop()
        } finally {
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }

    // ---------------------------------------------------- the window channel

    @Test
    fun winChannelRoundTripBlobAndFailure(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-winnet")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val port = freePort()
        var host: ContentHostServer? = null
        var ch: RemoteWin? = null
        try {
            val echo = object : WinService {
                override fun request(op: String, args: kotlinx.serialization.json.JsonObject): WinService.Answer =
                    when (op) {
                        "echo" -> WinService.Answer(buildJsonObject {
                            put("said", args["say"]!!.jsonPrimitive.content)
                        })
                        "blob" -> WinService.Answer(buildJsonObject { put("n", 3) },
                            byteArrayOf(1, 2, 3))
                        else -> throw IllegalArgumentException("nope: $op")
                    }
            }
            host = ContentHostServer(LocalContent(tmp), port, "tok", win = mapOf("echo" to echo))
            host.start()
            ch = RemoteWin("127.0.0.1", port, "tok", "echo", scope, retryPacingMs = 200)
            awaitTrue("channel up") { ch!!.stateLine.isEmpty() }

            val a = ch.request("echo", buildJsonObject { put("say", "hi") })
            assertEquals("hi", a.data["said"]!!.jsonPrimitive.content)

            val b = ch.request("blob")
            assertEquals(3, b.data["n"]!!.jsonPrimitive.intOrNull)
            assertTrue(b.blob!!.contentEquals(byteArrayOf(1, 2, 3)))

            val err = try { ch.request("bad"); null } catch (e: Exception) { e.message }
            assertEquals("nope: bad", err, "a refused op carries its reason")
        } finally {
            ch?.close()
            host?.close()
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }

    @Test
    fun remoteFilesProviderOverARealServer(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-remote")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val port = freePort()
        var host: ContentHostServer? = null
        var remote: RemoteFilesProvider? = null
        try {
            val h = Harness(tmp, pc)
            host = ContentHostServer(LocalContent(tmp), port, "tok",
                win = mapOf("files" to FilesService(h.provider)))
            host.start()
            remote = RemoteFilesProvider("127.0.0.1", port, "tok", scope)
            awaitTrue("channel up") { remote!!.stateLine().isEmpty() }

            assertEquals(listOf("SC"), remote.locations().map { it.label })
            val listed = remote.list(h.root.toString(), false)
            assertEquals(setOf("sub", "a.txt"), listed.map(FEntry::name).toSet())

            val chunk = remote.readText(h.root.resolve("a.txt").toString(), 0, 64)
            assertTrue(chunk.text.startsWith("line 1 of"))
            assertTrue(chunk.more)

            val id = remote.trash(h.root.resolve("a.txt").toString())
            assertFalse(Files.exists(h.root.resolve("a.txt")))
            assertEquals(h.root.resolve("a.txt").toString(), remote.restore(id))
            assertTrue(Files.exists(h.root.resolve("a.txt")))

            val refused = try { remote.list("/no/such/dir-xyz", false); null } catch (e: Exception) { e.message }
            assertTrue(refused != null && refused.contains("not a directory"),
                "a bad dir refuses with its reason (was: $refused)")
        } finally {
            remote?.close()
            host?.close()
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }

    /** Stage SBF (`C3-SB1-read.md` E; 0.85's first session, measured: the `E files` line 13 ms after the keeper's start):
     *  Files' quiet ask at registration ran before the PC channel had connected, wrote an ERROR line (a `DAMAGE · files`
     *  notice through the phone service's log sink), and nothing asked again when the channel came up — Main's summary
     *  read "0 locations" until he opened Files. Now the ask waits for the channel's hook. The provider stands for the
     *  channel: its state line is not empty and its `locations()` cannot answer until the test brings it up and calls the
     *  hook, as the channel's healthy flip does (`ShellService`'s `onState`). */
    @Test
    fun theLocationsArriveWhenTheChannelComesUpAndNoErrorLineIsWritten(): Unit = runBlocking {
        val tmp = Files.createTempDirectory("damage-files-channel")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val errors = java.util.concurrent.CopyOnWriteArrayList<String>()
        val sink = wm.damage.core.util.Log.Sink { level, tag, message ->
            if (tag == "files" && level == wm.damage.core.util.Log.Level.ERROR) errors += message
        }
        wm.damage.core.util.Log.addSink(sink)
        try {
            val h = Harness(tmp, pc)
            val up = java.util.concurrent.atomic.AtomicBoolean(false)
            val channel = object : FilesProvider by h.provider {
                override fun stateLine(): String = if (up.get()) "" else "connecting to the PC…"
                override fun locations(): List<FLocation> =
                    if (up.get()) h.provider.locations() else throw IllegalStateException("host is not reachable ('files')")
            }
            val shell = Shell(FakeText(), SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true)),
                Persistence(tmp.resolve("state.json")), null, scope)
            val win = FilesWindow(FakeText(), channel, scope)
            shell.register(win)
            shell.start()                                    // registration: the quiet ask's turn
            awaitTrue("the shell settled at Main") { shell.isQuiescent() }
            assertEquals("connecting to the PC…", win.summary().line, "Main's summary says the channel's line")
            up.set(true)
            win.channelUp()                                  // the channel's healthy flip
            awaitTrue("the locations listed once the channel is up") { win.summary().line == "1 locations" }
            assertEquals(emptyList(), errors.toList(), "no error line for an ask made before the channel was up")
            shell.stop()
        } finally {
            wm.damage.core.util.Log.removeSink(sink)
            scope.cancel()
            tmp.toFile().deleteRecursively()
        }
    }
}
