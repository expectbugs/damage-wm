package wm.damage.core.windows.files

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconRaster
import wm.damage.core.gfx.ImageDecoder
import wm.damage.core.shell.Persistence
import wm.damage.core.util.Log
import wm.damage.core.web.Uploads

/**
 * The host-side filesystem provider. Lineage: G2CC `files.ts` (read for facts
 * — the locations shape, the /proc/mounts rule, the dirent lesson), rebuilt
 * on java.nio for the DamageWindow contract.
 *
 * Trash is Damage's OWN (`~/.damage/trash/<id>/…` + `manifest.json`) — never
 * G2CC's, never the desktop's. Restore is a first-class verb (an upgrade over
 * G2CC's navigate-and-move-out); purge is the one unrecoverable op and lives
 * behind the window's double confirm.
 *
 * Cross-device DIRECTORY trash/move is refused loudly (a recursive
 * copy+delete of a whole tree from a cold HDD is not a glasses-sized op);
 * a cross-device FILE is copied whole under a temporary name, forced, named,
 * and only then is its source deleted (L1 R1 B2). Known limit, stated.
 */
class LocalFilesProvider(
    private val booksDir: Path,
    private val trashDir: Path,
    /** "Open on PC" (§16.11): the host's opener of a path on its display. Required, never defaulted (`C3-decisions`
     *  Part DG): the PC's host passes `xdg-open` (`desktop/Main.kt`); every test and check passes one that opens nothing. */
    private val opener: (String) -> Unit,
    private val decoder: ImageDecoder? = null,
    private val extraRoots: List<Pair<String, String>> = emptyList(),
    /** POP P6c (ruling 3): the PC's deck store (`<dataDir>/decks`), listed as the location `Claude` while it exists; null: none. */
    private val decksDir: Path? = null,
    /** Writes the trash's manifest whole (L1 B-S6: atomically, synced); injected for tests. */
    private val manifestWriter: (Path, String) -> Unit = { f, text -> Persistence.writeAtomic(f, text, sync = true) },
    /** True when two folders are on one volume (a move between them is a rename); injected for tests. */
    private val sameVolume: (Path, Path) -> Boolean = { a, b -> Files.getFileStore(a) == Files.getFileStore(b) },
    /** Injected for tests: mounts source + exec runner. */
    private val mountsFile: Path = Path.of("/proc/mounts"),
    private val exec: (List<String>) -> ExecResult = ::runExec,
) : FilesProvider, CountedFiles {

    class ExecResult(val code: Int, val stdout: ByteArray, val stderr: String)

    @Serializable
    private data class Manifest(val entries: List<FTrashEntry> = emptyList())

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val manifestPath: Path get() = trashDir.resolve("manifest.json")
    private val trashLock = Any()
    private val trashRoot: Path = trashDir.toAbsolutePath().normalize()

    // ------------------------------------------------------------- locations
    override fun locations(): List<FLocation> {
        val home = System.getProperty("user.home")
        val out = ArrayList<FLocation>()
        fun add(label: String, path: String, kind: String) {
            val p = Path.of(path)
            if (!Files.isDirectory(p)) return
            val (total, free) = space(p)
            out.add(FLocation(label, path, kind, total, free))
        }
        add("Root", "/", "root")
        add("Home", home, "home")
        add("Downloads", "$home/Downloads", "downloads")
        add("Books", booksDir.toString(), "books")
        add("damagewm", "$home/damagewm", "project")
        decksDir?.let { add("Claude", it.toString(), "claude") }     // POP P6c: a location like any other, Files' own ops as built
        for ((label, path) in extraRoots) add(label, path, "mount")
        // mounted volumes per /proc/mounts (G2CC rule: an unmounted mountpoint
        // is just an empty dir — never list it); mountpoints octal-escape
        // spaces etc. (\040)
        try {
            val seen = HashSet<String>()
            for (line in Files.readAllLines(mountsFile)) {
                val mp = line.split(' ').getOrNull(1) ?: continue
                val path = mp.replace(Regex("\\\\([0-7]{3})")) {
                    it.groupValues[1].toInt(8).toChar().toString()
                }
                if ((path.startsWith("/mnt/") || path.startsWith("/run/media/")) && seen.add(path)) {
                    add(path.substringAfterLast('/'), path, "mount")
                }
            }
        } catch (e: Exception) {
            Log.w("files", "cannot read $mountsFile: ${e.message}")
        }
        // Trash appears once something is in it, or when its manifest cannot be read (opening it says why)
        val trashShown = try { trashList().isNotEmpty() } catch (e: IllegalStateException) { true }
        if (trashShown) out.add(FLocation("Trash", trashDir.toString(), "trash"))
        return out
    }

    private fun space(p: Path): Pair<Long, Long> = try {
        val fs = Files.getFileStore(p)
        fs.totalSpace to fs.usableSpace
    } catch (e: Exception) {
        0L to 0L
    }

    // --------------------------------------------------------------- browse
    override fun list(dir: String, showHidden: Boolean): List<FEntry> {
        val d = Path.of(dir)
        require(Files.isDirectory(d)) { "$dir is not a directory" }
        val out = ArrayList<FEntry>()
        Files.newDirectoryStream(d).use { stream ->
            for (p in stream) {
                val name = p.fileName?.toString() ?: continue
                if (!showHidden && name.startsWith('.')) continue
                // NOFOLLOW so a broken symlink still lists (as a file) instead
                // of throwing the whole listing away
                val a = try {
                    Files.readAttributes(p, BasicFileAttributes::class.java)
                } catch (e: IOException) {
                    try {
                        Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    } catch (e2: IOException) {
                        Log.w("files", "unreadable entry $p: ${e2.message}")
                        continue
                    }
                }
                out.add(FEntry(name, a.isDirectory, if (a.isDirectory) 0 else a.size(),
                    a.lastModifiedTime().toMillis()))
            }
        }
        return out
    }

    override fun stat(path: String): FStat {
        val p = Path.of(path)
        val a = Files.readAttributes(p, BasicFileAttributes::class.java)
        val posix = try {
            Files.getFileAttributeView(p, PosixFileAttributeView::class.java)?.readAttributes()
        } catch (e: Exception) { null }
        return FStat(
            size = if (a.isDirectory) 0 else a.size(),
            mtimeMs = a.lastModifiedTime().toMillis(),
            mode = posix?.permissions()?.let { fmtMode(it) } ?: "",
            owner = posix?.owner()?.name ?: "",
            dir = a.isDirectory,
        )
    }

    override fun du(path: String): Long = du(path, FilesProgress.NONE)

    /** S1-2 Q5: the bytes seen so far go to [progress] as the walk goes (a stalled mount shows where it stopped). */
    override fun du(path: String, progress: FilesProgress): Long {
        var total = 0L
        Files.walkFileTree(Path.of(path), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                total += attrs.size()
                progress.at(total, null, "counting")
                return FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                Log.w("files", "du: $file unreadable (${exc.message})")
                return FileVisitResult.CONTINUE
            }
        })
        return total
    }

    // -------------------------------------------------------------- viewers
    override fun readText(path: String, offset: Long, maxBytes: Int): TextChunk {
        val p = Path.of(path)
        val total = Files.size(p)
        require(offset in 0..total) { "offset $offset outside $total-byte file" }
        var n = minOf(maxBytes.toLong(), total - offset).toInt()
        val buf = ByteArray(n)
        java.io.RandomAccessFile(p.toFile(), "r").use { raf ->
            raf.seek(offset)
            raf.readFully(buf)
        }
        // never cut a UTF-8 character at the chunk seam (review 2026-09-01
        // Fi#2): back off over a trailing partial sequence unless this is the
        // file's end. The walk examines up to 3 continuation bytes AND the
        // lead (cap 4 — R2#1: cap 3 exited before the lead of a COMPLETE
        // 4-byte character, stripping its continuations and mangling the char
        // into four replacement chars across the seam). Binary junk stays
        // lossy but [bytesRead] keeps the offset truthful either way.
        if (offset + n < total) {
            var trim = 0
            while (trim < 4 && n - 1 - trim >= 0) {
                val b = buf[n - 1 - trim].toInt() and 0xFF
                if (b and 0xC0 == 0x80) { trim++; continue }        // continuation byte
                // a lead byte whose sequence would run past the end is dropped
                val need = when {
                    b and 0x80 == 0 -> 1
                    b and 0xE0 == 0xC0 -> 2
                    b and 0xF0 == 0xE0 -> 3
                    b and 0xF8 == 0xF0 -> 4
                    else -> 1
                }
                if (need > trim + 1) trim++ else trim = -trim       // sequence complete: keep all
                break
            }
            if (trim > 0 && trim < n) n -= trim
        }
        return TextChunk(String(buf, 0, n, Charsets.UTF_8), offset + n < total, total, n.toLong())
    }

    override fun readBytes(path: String, maxBytes: Int): ByteArray {
        val p = Path.of(path)
        val size = Files.size(p)
        require(size <= maxBytes) { "${fmtBytes(size)} is over the ${fmtBytes(maxBytes.toLong())} viewer cap" }
        return Files.readAllBytes(p)
    }

    override fun thumb(path: String, sizePx: Int): Gray8? {
        val dec = decoder ?: return null
        val bytes = try { readBytes(path, 24 shl 20) } catch (e: Exception) { return null }
        val d = dec.decode(bytes) ?: return null
        return IconRaster.toSquare(d, sizePx.coerceIn(16, 128))
    }

    // ------------------------------------------------------------------ pdf
    override fun pdfInfo(path: String): PdfInfo {
        val r = exec(listOf("pdfinfo", path))
        require(r.code == 0) { "pdfinfo failed: ${r.stderr.take(200)}" }
        val pages = Regex("Pages:\\s+(\\d+)").find(r.stdout.toString(Charsets.UTF_8))
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: throw IllegalStateException("pdfinfo gave no page count")
        // extractability probe: the first two pages' text volume
        val t = exec(listOf("pdftotext", "-l", "2", path, "-"))
        val chars = if (t.code == 0) t.stdout.size.toLong() else 0L
        return PdfInfo(pages, chars)
    }

    override fun pdfText(path: String): String {
        val r = exec(listOf("pdftotext", "-layout", path, "-"))
        require(r.code == 0) { "pdftotext failed: ${r.stderr.take(200)}" }
        require(r.stdout.size <= (16 shl 20)) { "extracted text over the 16 MB cap" }
        return r.stdout.toString(Charsets.UTF_8)
    }

    override fun pdfPage(path: String, page: Int, widthPx: Int): ByteArray {
        val r = exec(listOf("pdftoppm", "-png", "-f", "$page", "-l", "$page",
            "-scale-to-x", "$widthPx", "-scale-to-y", "-1", path))
        require(r.code == 0 && r.stdout.isNotEmpty()) { "pdftoppm page $page failed: ${r.stderr.take(200)}" }
        return r.stdout
    }

    // ---------------------------------------------------------------- trash
    /** The last manifest seen — READ paths serve from this without taking
     *  [trashLock] (R2#20c): a multi-GB cross-volume trash/restore holds the
     *  lock for its whole move, and locations()/trashList() from the phone
     *  channel were parked behind it for minutes. A reader mid-op sees the
     *  pre-op manifest — the same view it had a second earlier. */
    @Volatile private var manifestCache: Manifest? = null

    /** The manifest on disk (none yet: empty). L1 B-S6: one that cannot be read or decoded throws with the reason, so
     *  trash, restore and delete forever refuse instead of writing a manifest without its entries. */
    private fun readManifest(): Manifest = synchronized(trashLock) {
        // L1 R1 B4: only a manifest known to be absent reads as empty; a stat that cannot tell falls to the read, which says why
        val m = if (Files.notExists(manifestPath, LinkOption.NOFOLLOW_LINKS)) Manifest() else try {
            json.decodeFromString(Manifest.serializer(), Files.readString(manifestPath))
        } catch (e: Exception) {
            throw IllegalStateException("the trash's manifest $manifestPath cannot be read (${e::class.simpleName}: " +
                "${e.message}); trash, restore and delete forever are refused until it reads", e)
        }
        manifestCache = m
        m
    }

    /** L1 B-S6: [m] written whole; when it cannot be, [undo] puts the files back as the manifest on disk names them
     *  and the refusal says so. */
    private fun writeManifest(m: Manifest, undo: () -> String) = synchronized(trashLock) {
        try {
            manifestWriter(manifestPath, json.encodeToString(Manifest.serializer(), m))
        } catch (x: Exception) {
            throw IllegalStateException("the trash's manifest could not be written (${x::class.simpleName}: ${x.message}); ${undo()}", x)
        }
        manifestCache = m
    }

    /** L1 B-S6: [from] moved back to [to] after the manifest could not be written; the words for the refusal. */
    private fun putBack(from: Path, to: Path): String = try {
        moveEntry(from, to, what = "the way back crosses volumes")
        "${to.fileName} was moved back to $to"
    } catch (e: IOException) {
        "${to.fileName} could not be moved back (${e.message}); it is at $from"
    }

    /** L1 B-M2: a write at or under the trash's own folder would leave its manifest naming what is no longer there. */
    override fun refuseTrashStore(path: String, what: String) =
        require(!Path.of(path).toAbsolutePath().normalize().startsWith(trashRoot)) {
            "$what refused: $path is inside the trash's own folder; use Restore or Delete forever"
        }

    // Every trash op holds [trashLock] across its WHOLE read-modify-write:
    // the provider is shared by the local shell and the phone's channel
    // (review 2026-09-01 Fi#9 — two near-simultaneous trashes lost the first
    // manifest entry, leaving an invisible, un-restorable payload).
    override fun trash(path: String): String = synchronized(trashLock) {
        val p = Path.of(path).toAbsolutePath()
        require(Files.exists(p, LinkOption.NOFOLLOW_LINKS)) { "$path does not exist" }
        refuseTrashStore(path, "Move to Trash")
        val m = readManifest()                     // L1 B-S6: an unreadable manifest refuses before anything moves
        val a = Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        val id = "${System.currentTimeMillis()}-${counter.incrementAndGet()}"
        val destDir = trashDir.resolve(id)
        val e = FTrashEntry(id, p.fileName.toString(), p.toString(), a.isDirectory,
            if (a.isDirectory) 0 else a.size(), System.currentTimeMillis())
        // L1 R1 B1: the row first, then the file — a stop between leaves a row whose file is not in the trash (listed
        // as such, Delete forever clears it), never a file in the trash that no row names
        writeManifest(Manifest(m.entries + e)) { "nothing was moved" }
        try {
            Files.createDirectories(destDir)
            moveEntry(p, destDir.resolve(e.name), "trash of a folder on another volume — delete it on the PC instead")
        } catch (x: Exception) {
            destDir.toFile().delete()                                      // empty: the move left nothing there
            writeManifest(m) { "the trash failed (${x.message}) and its row stays, naming a file not in the trash: " +
                "Delete forever clears it" }
            throw x
        }
        id
    }

    override fun trashList(): List<FTrashEntry> =
        (manifestCache ?: readManifest()).entries.sortedByDescending { it.atMs }.map {
            if (Files.notExists(trashDir.resolve(it.id).resolve(it.name), LinkOption.NOFOLLOW_LINKS)) it.copy(missing = true) else it
        }

    override fun restore(id: String): String = synchronized(trashLock) {
        val m = readManifest()
        val e = m.entries.firstOrNull { it.id == id } ?: throw IllegalArgumentException("no trash entry $id")
        val src = trashDir.resolve(id).resolve(e.name)
        require(Files.exists(src, LinkOption.NOFOLLOW_LINKS)) {
            "${e.name} is not in the trash (a trash cut off before it arrived): restore refused; Delete forever clears its row"
        }
        val dest = Path.of(e.origPath)
        require(Files.notExists(dest, LinkOption.NOFOLLOW_LINKS)) { "${e.origPath} already exists — restore refused" }
        dest.parent?.let { Files.createDirectories(it) }
        moveEntry(src, dest, "restore of a folder across volumes — move it on the PC instead")
        writeManifest(Manifest(m.entries.filterNot { it.id == id })) { putBack(dest, src) }   // the manifest names it still
        try { Files.deleteIfExists(trashDir.resolve(id)) } catch (e2: IOException) {
            Log.w("files", "empty trash slot $id not removed: ${e2.message}")
        }
        dest.toString()
    }

    override fun purge(id: String): Unit = synchronized(trashLock) {
        val m = readManifest()
        require(m.entries.any { it.id == id }) { "no trash entry $id" }
        deleteRecursively(trashDir.resolve(id))
        writeManifest(Manifest(m.entries.filterNot { it.id == id })) { "it was deleted; its entry stays until Delete forever runs again" }
    }

    // ------------------------------------------------------------------ ops
    /** P4aF (D110 item 3): a place that has gone is refused in words, as [trash] does: the JDK's own message is the bare path. */
    private fun requireThere(vararg places: String) {
        for (p in places) require(Files.exists(Path.of(p), LinkOption.NOFOLLOW_LINKS)) { "$p does not exist" }
    }

    override fun rename(path: String, newName: String): String {
        require(newName.isNotBlank() && !newName.contains('/')) { "'$newName' is not a valid name" }
        refuseTrashStore(path, "a rename")
        requireThere(path)
        val p = Path.of(path)
        val dest = p.resolveSibling(newName)
        require(Files.notExists(dest, LinkOption.NOFOLLOW_LINKS)) { "$newName already exists here" }
        Files.move(p, dest)
        return dest.toString()
    }

    override fun mkdir(dir: String, name: String): String {
        require(name.isNotBlank() && !name.contains('/')) { "'$name' is not a valid name" }
        refuseTrashStore(dir, "a new folder")
        requireThere(dir)
        val dest = Path.of(dir).resolve(name)
        require(Files.notExists(dest, LinkOption.NOFOLLOW_LINKS)) { "$name already exists here" }
        Files.createDirectory(dest)
        return dest.toString()
    }

    override fun copy(src: String, destDir: String): String = copy(src, destDir, FilesProgress.NONE)

    /** S1-2 Q5 (the spec's §4.1): a counted copy — a tree is walked first ("counting"), then each file's bytes are
     *  added as it lands ("copying"; a file is copied whole as before, so one large file shows its bytes at its end). */
    override fun copy(src: String, destDir: String, progress: FilesProgress): String {
        refuseTrashStore(destDir, "a copy")
        requireThere(src, destDir)
        val s = Path.of(src)
        val dest = Path.of(destDir).resolve(s.fileName.toString())
        require(Files.notExists(dest, LinkOption.NOFOLLOW_LINKS)) { "${s.fileName} already exists there" }
        require(!dest.toAbsolutePath().startsWith(s.toAbsolutePath())) { "cannot copy a folder into itself" }
        if (Files.isDirectory(s, LinkOption.NOFOLLOW_LINKS)) {
            val total = treeBytes(s, progress)
            Files.createDirectory(dest)               // L1 R1 B3: made here, so the cleanup below deletes only what this copy made
            try {
                copyTree(s, dest, total, progress)
            } catch (e: IOException) {
                // no half-copied tree left behind (review 2026-09-01 Fi#14)
                try { deleteRecursively(dest) } catch (r: IOException) {
                    Log.w("files", "partial copy at $dest not removed: ${r.message}")
                }
                throw e
            }
        } else {
            val size = try { Files.size(s) } catch (e: IOException) { null }
            progress.at(0, size, "copying")
            copyThroughTemp(s, dest, "copy")          // L1 R2 A5: no partial file under its real name, as a move's (B2)
            size?.let { progress.at(it, it, "copying") }
        }
        return dest.toString()
    }

    override fun move(src: String, destDir: String): String = move(src, destDir, FilesProgress.NONE)

    /** S1-2 Q5: a rename is at once; a file moved across volumes is a copy, its bytes at its end. */
    override fun move(src: String, destDir: String, progress: FilesProgress): String {
        refuseTrashStore(src, "a move")
        refuseTrashStore(destDir, "a move")
        requireThere(src, destDir)
        progress.at(0, null, "moving")
        val s = Path.of(src)
        val dest = Path.of(destDir).resolve(s.fileName.toString())
        require(Files.notExists(dest, LinkOption.NOFOLLOW_LINKS)) { "${s.fileName} already exists there" }
        require(!dest.toAbsolutePath().startsWith(s.toAbsolutePath())) { "cannot move a folder into itself" }
        moveEntry(s, dest, "move of a folder across volumes — do it on the PC instead")
        return dest.toString()
    }

    override fun openOnPc(path: String) = opener(path)

    // -------------------------------------------------------------- helpers
    /** Move [src] to [dest] (L1 R1 B2). On one volume, or a folder: a rename (a folder across volumes is refused with
     *  [what]: a whole-tree copy is not a glasses-sized op). A FILE across volumes is copied by [copyThroughTemp], and
     *  only then is [src] deleted; a source that cannot be deleted deletes the copy this call made. */
    private fun moveEntry(src: Path, dest: Path, what: String) {
        val dir = Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS)
        if (dir || sameVolume(src.toAbsolutePath().parent, dest.toAbsolutePath().parent)) {
            try { Files.move(src, dest) } catch (e: IOException) { throw if (dir) IOException("$what (${e.message})", e) else e }
            return
        }
        copyThroughTemp(src, dest, "move")
        try {
            Files.delete(src)
        } catch (e: Exception) {
            try { Files.deleteIfExists(dest) } catch (r: IOException) { Log.w("files", "the copy at $dest stays: ${r.message}") }
            throw e
        }
    }

    /** Copies the FILE [src] to [dest] (L1 R1 B2, R2 A5): to a hidden temporary name beside [dest]
     *  (`.damage-<kind>-<ms>-<n>.part`, made exclusively), forced to disk, then given [dest]'s name only if no file has
     *  it. A failure leaves nothing under [dest]; a stop leaves at most the temporary name, never a partial file under a
     *  real name. This call always deletes its temporary name. */
    private fun copyThroughTemp(src: Path, dest: Path, kind: String) {
        val part = dest.resolveSibling(".damage-$kind-${System.currentTimeMillis()}-${counter.incrementAndGet()}.part")
        Files.copy(src, part, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)   // a link AS a link (Fi#14)
        try {
            if (!Files.isSymbolicLink(part)) FileChannel.open(part, StandardOpenOption.READ).use { it.force(true) }
            Uploads.placeNoReplace(part, dest)
        } finally {
            try { Files.deleteIfExists(part) } catch (r: IOException) { Log.w("files", "the temporary $part stays: ${r.message}") }
        }
    }

    private fun copyTree(src: Path, dest: Path, total: Long? = null, progress: FilesProgress = FilesProgress.NONE) {
        var done = 0L
        // symlinks inside the tree copy AS links (Fi#14): walkFileTree does
        // not follow them, and the file copy must not either
        Files.walkFileTree(src, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.createDirectories(dest.resolve(src.relativize(dir).toString()))
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.copy(file, dest.resolve(src.relativize(file).toString()),
                    StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
                done += attrs.size()
                progress.at(done, total, "copying")
                return FileVisitResult.CONTINUE
            }
        })
    }

    /** S1-2 Q5: a tree's bytes, walked before its copy ("counting"); an unreadable entry is left out of the count (its
     *  copy then fails loudly, as before). */
    private fun treeBytes(src: Path, progress: FilesProgress): Long {
        var n = 0L
        Files.walkFileTree(src, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                n += attrs.size()
                progress.at(n, null, "counting")
                return FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
        })
        return n
    }

    private fun deleteRecursively(p: Path) {
        if (Files.notExists(p, LinkOption.NOFOLLOW_LINKS)) return       // L1 R1 B4: a stat that cannot tell walks, and says why
        Files.walkFileTree(p, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    companion object {
        private val counter = java.util.concurrent.atomic.AtomicLong(0)

        /** Through the deadlock-proof runner (review 2026-09-01: the old
         *  stdout-then-stderr read hung on chatty children — pdftoppm on a
         *  damaged PDF fills stderr while streaming the PNG). */
        fun runExec(cmd: List<String>): ExecResult {
            val r = wm.damage.core.util.Exec.run(cmd)
            return ExecResult(r.code, r.stdout, r.stderr)
        }
    }
}
