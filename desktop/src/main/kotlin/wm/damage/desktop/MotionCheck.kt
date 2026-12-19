package wm.damage.desktop

import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.awt.image.IndexColorModel
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.gfx.Zl
import wm.damage.core.motion.TestPrograms
import wm.damage.core.motion.TransitionRehearsal
import wm.damage.core.motion.WheelCheck
import wm.damage.core.motion.Transitions
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.shell.WindowListCheck
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.sim.MotionSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.DamageMsg
import wm.damage.core.wire.Pb

/**
 * `desktop --motion-check DIR` (`FORK.md` Phase 3: "renders a program tick by tick to a strip
 * for eyeballing before it goes to glass"). Context for the reader: Adam's own glasses on his own firmware fork; this
 * plays the feel session's test programs ([TestPrograms]) on the simulator's model of the engine and draws what each
 * lens shows after every step.
 *
 * Per program, on a fresh simulator of a C1 build (DamageCaps 0x1ff) with its clock as the OS tick, as the vectors run
 * (`FIRMWARE.md` §5.10): the lease, a 160 KiB cache, DRAW2 and ENGINE armed, the program's stage as a keyframe, its
 * records, then the PLAY (step 1 drawn by its own present) and one wake at each later step's tick. It writes
 * `DIR/NAME.png` — every step's frame (the one before the PLAY first), the left lens above the right, cropped to the
 * program's areas, at true 1x — and `DIR/NAME.txt`, the steps and the checks. Checks, each a failure (exit 1) when it
 * does not hold: every message is taken by both lenses; RIGHT's one notify says the last step was drawn with T steps
 * drawn and none folded; after the last step nothing is planned and each lens shows exactly the shadow (END, §5.6).
 *
 * And Main's Scroll effects ([MainLocalCheck.effectStrips]: each effect's notch from the middle row both ways and
 * the wrap where Main wraps, at the four heights on 256 KiB, fired through the simulator's input hook, the desktop's own
 * faces) as `DIR/scroll-<effect>-h<height>-<notch>.png` and `.txt` beside `DIR/scroll-staging.txt` — the lead's look before
 * Adam's; each case's checks (the last step and COMMIT's END against Main's paint) count as the programs' do. And the
 * same at stage 5, `DIR/scroll-<effect>-h<height>-s5-<notch>`, on the fast DRAW path's fit (the wrap a ring fire at 288/352).
 * And his sequences at 352, stage 5 ([MainLocalCheck.effectBursts]) — `DIR/scroll-<effect>-
 * h352-s5-burst` for None, Depth, Slide, Fall, Crush, Flip and Matrix (six notches down 230 ticks apart — 224 ms, the floor of the
 * stock scroll messages that reach the phone, not his fastest fires —, a pause, six up) and `-fast` and
 * `-fast45` for Depth and Crush (three notches down 120 or 45 ticks apart: his 100–150 ms gaps and his commonest under
 * 224 ms): one strip row a notch, every step, each with its `.txt` (where each notch was cut and the rows' travel left
 * there); their checks count as the strips' do.
 * And the same at ladder stage 6 on a bit-12 build, Main on text rows (`scroll-<effect>-h352-s6-…`, the six effects
 * that play on them, the fast three for Depth).
 * And the bursts with Trails (`FIRMWARE.md` §14.9) on the build with bit 20 (0x11fdff), where the pans are version 2 —
 * `scroll-<effect>-h352-s5-burst-trails` for Crush, Flip, Scramble and Matrix, `-s6-burst-trails` for the six on text rows.
 * And a window's list in the window form ([WindowListCheck.strips]: Settings' Global, a ring list at every
 * height, stage 5, 256 KiB) — `DIR/scroll-list-<none|depth|slide|fall>-h<height>-<down|up>` (the notch from its middle row,
 * every step) beside `DIR/scroll-list-staging.txt`; their checks count as the strips' do.
 *
 * The bounds: `main` hands this the directory before the config is read, so nothing under `~/.damage` is
 * read; no stack, transport, shell or scope is made, so no port is bound and no window opens (the JVM is set headless
 * first); the only files Damage writes are in DIR — the two per program and the scroll section's. The scroll
 * strips draw Main's rows with the desktop's faces (AWT), and the JDK keeps its font configuration cache under the home
 * directory (`~/.java/fonts/<version>/`), creating or refreshing it there on first use: that one path is the JDK's.
 */
object MotionCheck {
    /** The effects whose pans on Main's pictures are version 2 at stage 5 — where Trails draws there (`FIRMWARE.md` §14.9). */
    private val TRAILS_STAGE5 = listOf(wm.damage.core.motion.ScrollEffect.CRUSH, wm.damage.core.motion.ScrollEffect.FLIP,
        wm.damage.core.motion.ScrollEffect.SCRAMBLE, wm.damage.core.motion.ScrollEffect.MATRIX)
    /** The build the programs are checked against: the engine and the riders (`FIRMWARE.md` §5.1, DamageCaps 7 and 8). */
    const val C1_FEATURES = 0x1ff
    private const val CACHE_KIB = 160
    private const val COLS = 9           // frames per row of a strip
    private const val GAP = 4            // px between frames
    private const val PAD = 8            // px around the program's areas
    /** The gaps' entry in [PALETTE]. */
    private const val GAP_INDEX = 16

    /** Every strip's colours — entries 0..15 a lens level on Snapshot's lens tint, so a strip reads as the
     *  scenes do (v = level × 17: red ⌊0.16 v⌋, green min(255, ⌊1.05 v⌋), blue ⌊0.34 v⌋), entry [GAP_INDEX] the gaps
     *  between frames (0x502020: not a lens colour). */
    private val PALETTE: IndexColorModel = run {
        val r = ByteArray(GAP_INDEX + 1); val g = ByteArray(GAP_INDEX + 1); val b = ByteArray(GAP_INDEX + 1)
        for (l in 0 until GAP_INDEX) { val v = l * 17; r[l] = (v * 0.16).toInt().toByte(); g[l] = minOf(255, (v * 1.05).toInt()).toByte(); b[l] = (v * 0.34).toInt().toByte() }
        r[GAP_INDEX] = 0x50; g[GAP_INDEX] = 0x20; b[GAP_INDEX] = 0x20
        IndexColorModel(8, GAP_INDEX + 1, r, g, b)
    }

    /** A strip's image, [w] × [h] px at one byte a pixel on [PALETTE] (a pixel is its lens level, or [GAP_INDEX]), filled
     *  with the gaps. The RGB form, four bytes a pixel, would not fit the desktop test's default heap (a burst strip
     *  is 12,012 × 7,154 px: 344 MB). */
    private fun stripImage(w: Int, h: Int): BufferedImage =
        BufferedImage(w, h, BufferedImage.TYPE_BYTE_INDEXED, PALETTE).also { (it.raster.dataBuffer as DataBufferByte).data.fill(GAP_INDEX.toByte()) }

    /** Plays every test program into [outDir]; returns the exit status (0 all hold, 1 otherwise) after saying why.
     *  [features] is for the tool's own test (a build without the engine must fail every program). */
    fun run(outDir: Path, features: Int = C1_FEATURES, out: java.io.PrintStream = System.out, scroll: Boolean = true): Int {
        Files.createDirectories(outDir)
        val failures = ArrayList<String>()
        for (name in TestPrograms.NAMES) {
            val f = try { one(name, outDir, features, out) } catch (e: Exception) { listOf("$name: ${e.javaClass.simpleName}: ${e.message}") }
            failures += f
        }
        // the notice box's programs (the timer, the Fade and Slide arrivals), for the lead's look
        for (style in wm.damage.core.motion.PopupPrograms.Style.entries) {
            failures += try { popup(style, outDir, features, out) } catch (e: Exception) { listOf("popup-${style.name.lowercase()}: ${e.javaClass.simpleName}: ${e.message}") }
        }
        failures += try { transitions(outDir, out) } catch (e: Exception) { listOf("transitions: ${e.javaClass.simpleName}: ${e.message}") }
        failures += try { musicWipe(outDir, out) } catch (e: Exception) { listOf("music-wipe: ${e.javaClass.simpleName}: ${e.message}") }
        failures += try { musicScope(outDir, out) } catch (e: Exception) { listOf("music-scope: ${e.javaClass.simpleName}: ${e.message}") }
        failures += try { musicBars(outDir, out) } catch (e: Exception) { listOf("music-bars: ${e.javaClass.simpleName}: ${e.message}") }
        if (scroll) failures += scrollEffects(outDir, out)
        if (scroll) failures += wheel(outDir, out)
        if (scroll) failures += scrollBursts(outDir, out)
        if (scroll) failures += windowLists(outDir, out)
        out.println("motion-check: ${TestPrograms.NAMES.size} program(s), 3 notice programs and ${PLAYS.size} transition(s)${if (scroll) ", Main's scroll effects and the switcher's wheel" else ""} into $outDir")
        if (failures.isEmpty()) { out.println("motion-check: ALL HOLD"); return 0 }
        out.println("motion-check: ${failures.size} FAILURE(S):")
        for (f in failures) out.println("  - $f")
        return 1
    }

    /** Scope's lane played at 1× on the model of a C3 build
     *  ([wm.damage.core.windows.music.ScopeRehearsal]: the product's own builder and area layout, three stretches through
     *  the ring of areas), one strip per made-up scene — `DIR/music-scope-SCENE.png`, every third step and each stretch's
     *  last, the left lens above the right, the strip at true 1x — and its `.txt` (each step's place and checks). */
    private fun musicScope(outDir: Path, out: java.io.PrintStream): List<String> {
        val failures = ArrayList<String>()
        for (sc in wm.damage.core.windows.music.ScopeRehearsal.scenes()) {
            val name = "music-scope-${sc.name}"
            val r = wm.damage.core.windows.music.ScopeRehearsal.play(sc)
            failures += r.failures.map { "$name: $it" }
            strip(outDir.resolve("$name.png"), r.frames.map { Triple(it.label, it.l, it.r) }, r.crop)
            Files.writeString(outDir.resolve("$name.txt"), buildString {
                appendLine("$name: Scope's lane in Music Mode, the strip ${r.strip} at height ${sc.height}, the song from ${sc.fromMs} ms, disparity ${wm.damage.core.windows.music.ScopeRehearsal.D}")
                for (n in r.notes) appendLine(n)
                appendLine("strip: ${r.frames.size} frames (stretch/step: every third step and each stretch's last), $COLS per row; in each frame the left lens above the right; the strip at 1x")
                for ((i, f) in r.frames.withIndex()) appendLine("  frame $i (${f.label}) at tick ${f.tick}: L %08x R %08x".format(crc(f.l), crc(f.r)))
                if (r.failures.isEmpty()) appendLine("checks: all hold — ${r.checked} steps each today's Scope on both lenses within 2 px of the song's place; every stretch drew all its steps")
                else for (f in r.failures) appendLine("FAILED: $f")
            })
            out.println("motion-check: $name — ${r.checked} steps checked, ${r.failures.size} failure(s)")
        }
        return failures
    }

    /** Bars, Mirror bars, Meter, Pulse, Depth spectrum, Rain in tempo and the speaker ring played at 1x on the model of a C3 build
     *  ([wm.damage.core.windows.music.BarsRehearsal]: the product's own builders, three stretches through the ring of areas;
     *  beside the Wipe with the PC's face) — `DIR/music-bars-SCENE.png` and `music-mirror-*`, every third step and each
     *  stretch's last, the left lens above the right, at true 1x (`music-meter-*` for Meter, `music-pulse-*` for Pulse, `music-depth-*` for Depth spectrum, `music-rain-*` for Rain in tempo, `music-ring-*` for the speaker ring, each at its scene's disparity) — and its `.txt` (the set, T, the area writes, the checks). */
    private fun musicBars(outDir: Path, out: java.io.PrintStream): List<String> {
        val failures = ArrayList<String>()
        val line = wm.damage.core.windows.music.WipeRehearsal.scenes(AwtText())[1].line
        for (sc in wm.damage.core.windows.music.BarsRehearsal.scenes()) {
            val name = if (sc.mirror || sc.meter || sc.pulse || sc.depth || sc.ring || sc.rain) "music-${sc.name}" else "music-bars-${sc.name}"
            // a scene's fault names that scene, and the rest still play
            val r = try { wm.damage.core.windows.music.BarsRehearsal.play(sc, line = line) } catch (e: Exception) { failures += "$name: ${e.javaClass.simpleName}: ${e.message}"; continue }
            failures += r.failures.map { "$name: $it" }
            strip(outDir.resolve("$name.png"), r.frames.map { Triple(it.label, it.l, it.r) }, r.crop)
            Files.writeString(outDir.resolve("$name.txt"), buildString {
                appendLine("$name: ${if (sc.meter) "Meter" else if (sc.pulse) "Pulse" else if (sc.depth) "Depth spectrum" else if (sc.ring) "Speaker ring" else if (sc.rain) "Rain in tempo" else "${r.n} ${if (sc.mirror) "Mirror bars" else "Bars"}"} in Music Mode, the strip ${r.strip} at height ${sc.height}${if (sc.bar) ", the card's bar" else ""}${if (sc.wipe) ", the Wipe's line ${line.rect}" else ""}, the song from ${sc.fromMs} ms, disparity ${sc.d}")
                for (n in r.notes) appendLine(n)
                appendLine("strip: ${r.frames.size} frames (stretch/step: every third step and each stretch's last), $COLS per row; in each frame the left lens above the right; at 1x")
                for ((i, f) in r.frames.withIndex()) appendLine("  frame $i (${f.label}) at tick ${f.tick}: L %08x R %08x".format(crc(f.l), crc(f.r)))
                if (r.failures.isEmpty()) appendLine("checks: all hold — ${r.checked} steps each the window's strip on both lenses at the song's place; every stretch drew all its steps")
                else for (f in r.failures) appendLine("FAILED: $f")
            })
            out.println("motion-check: $name — ${r.checked} steps checked, ${r.failures.size} failure(s)")
        }
        return failures
    }

    /** The lyric Wipe at 1x with the PC's face ([wm.damage.core.windows.music.WipeRehearsal]: the product's own
     *  planner and area layout), one strip per made-up scene — `DIR/music-wipe-SCENE.png`, every fifteenth step and each
     *  stretch's last, the left lens above the right — and its `.txt` (the areas' bytes and the checks). */
    private fun musicWipe(outDir: Path, out: java.io.PrintStream): List<String> {
        val failures = ArrayList<String>()
        for (sc in wm.damage.core.windows.music.WipeRehearsal.scenes(AwtText())) {
            val name = "music-wipe-${sc.name}"
            val r = wm.damage.core.windows.music.WipeRehearsal.play(sc)
            failures += r.failures.map { "$name: $it" }
            strip(outDir.resolve("$name.png"), r.frames.map { Triple(it.label, it.l, it.r) }, r.crop)
            Files.writeString(outDir.resolve("$name.txt"), buildString {
                appendLine("$name: the lyric Wipe, the line's row ${sc.line.rect}, ${sc.bar?.let { "the bar ${it.rect}" } ?: "no bar"}, the song from ${sc.fromMs} ms, disparity ${wm.damage.core.windows.music.ScopeRehearsal.D}")
                for (n in r.notes) appendLine(n)
                appendLine("line records (v2 image, B): ${sc.line.lines.indices.joinToString { "${sc.line.pic(it).record.size}" }}")
                appendLine("strip: ${r.frames.size} frames (stretch/step: every fifteenth step and each stretch's last), $COLS per row; in each frame the left lens above the right; at 1x")
                for ((i, f) in r.frames.withIndex()) appendLine("  frame $i (${f.label}) at tick ${f.tick}: L %08x R %08x".format(crc(f.l), crc(f.r)))
                if (r.failures.isEmpty()) appendLine("checks: all hold — ${r.checked} steps each the line heard, bright as far as it is sung, on both lenses; every stretch drew all its steps")
                else for (f in r.failures) appendLine("FAILED: $f")
            })
            out.println("motion-check: $name — ${r.checked} steps checked, ${r.failures.size} failure(s)")
        }
        return failures
    }

    /** Main's Scroll effects as strips (see the class's text); the failures. */
    private fun scrollEffects(outDir: Path, out: java.io.PrintStream): List<String> {
        // each strip written as its case is made (six effects' frames held at once would pass the test's heap)
        val r = try { MainLocalCheck.effectStrips(AwtText()) { c -> LocalCheck.writeCase(outDir, c, out) } } catch (e: Exception) { return listOf("scroll effects: ${e.javaClass.simpleName}: ${e.message}") }
        Files.writeString(outDir.resolve("scroll-staging.txt"), r.table.joinToString("\n", postfix = "\n"))
        return r.failures
    }

    /** A window's list in the window form as strips (see the class's text); the failures. */
    private fun windowLists(outDir: Path, out: java.io.PrintStream): List<String> {
        val r = try { WindowListCheck.strips(AwtText()) { c -> LocalCheck.writeCase(outDir, c, out) } } catch (e: Exception) { return listOf("window lists: ${e.javaClass.simpleName}: ${e.message}") }
        Files.writeString(outDir.resolve("scroll-list-staging.txt"), r.table.joinToString("\n", postfix = "\n"))
        return r.failures
    }

    /**
     * The switcher's wheel as the glasses draw it ([WheelCheck.strips]: the desktop's faces, height
     * 352, on a bit-11 build at stage 5 with a 256 KiB cache) — `DIR/wheel-d<D>-n<N>-<down|up|wrap-down|wrap-up>.png` (every
     * step, the left lens above the right, 1x; the frame before the notch first) and `DIR/wheel-d8-n9-burst.png` (his
     * sequence: six notches down at the ring's pace, a pause, six up; one row a notch), each with its `.txt`, and
     * `DIR/wheel-staging.txt` (the block's bytes, timing and geometry per d and n). Each strip's checks (every message
     * taken, END in the shadow, the switcher's paint over the area after the last step) count as the programs' do.
     */
    private fun wheel(outDir: Path, out: java.io.PrintStream): List<String> {
        val (strips, table) = try { WheelCheck.strips(AwtText()) } catch (e: Exception) { return listOf("wheel: ${e.javaClass.simpleName}: ${e.message}") }
        val failures = ArrayList<String>()
        for (s in strips) {
            if (s.rows.size <= 2) strip(outDir.resolve("${s.name}.png"), s.rows.flatten().map { Triple(it.label, it.l, it.r) }, s.crop)
            else rowStrip(outDir.resolve("${s.name}.png"), s.rows, s.crop)
            Files.writeString(outDir.resolve("${s.name}.txt"), buildString {
                appendLine("${s.name}: ${s.about}")
                appendLine("strip: ${s.rows.sumOf { it.size }} frames${if (s.rows.size > 2) ", one row a notch (the first the frame before)" else ", $COLS per row"}; " +
                    "in each frame the left lens above the right; crop ${s.crop} at 1x")
                for (l in s.lines) appendLine(l)
                for (f in s.rows.flatten()) appendLine("  frame (${f.label}) at tick ${f.tick}: L %08x R %08x".format(crc(f.l), crc(f.r)))
                if (s.failures.isEmpty()) appendLine("checks: all hold (every message taken by both lenses; after the last step each lens shows END, the switcher's paint over the area)")
                else for (f in s.failures) appendLine("FAILED: $f")
            })
            failures += s.failures.map { "${s.name}: $it" }
            out.println("  ${if (s.failures.isEmpty()) "held" else "FAILED"}: ${s.name} -> ${s.name}.png, ${s.name}.txt")
        }
        Files.writeString(outDir.resolve("wheel-staging.txt"), table.joinToString("\n", postfix = "\n"))
        return failures
    }

    /** The theme `--wheel-icons` reads — his, by `ThemeIcons`' own record (Papirus-Dark; the name is given, not read
     *  from xfconf) — and the one directory it reads it from. */
    private const val WHEEL_THEME = "Papirus-Dark"
    private val SYSTEM_ICONS = listOf(Path.of("/usr/share/icons"))

    /**
     * `desktop --wheel-icons DIR` — the bytes of his nine windows' wheel cells (the desktop's faces,
     * height 352, d 8; [WheelCheck.cellBytes]) painted with his theme's icons beside the drawn set's, and the block's at a
     * quarter's and an eighth's slack a cell, into `DIR/wheel-icons.txt` (and on [out]). The theme is read through
     * [ThemeIcons] from `/usr/share/icons` only, its bitmaps converted into `DIR/icons` (never `~/.damage/icons`); no config.
     * The paint path returns null for a bitmap not yet resolved (the drawn icon paints that frame and the resolve runs on
     * ThemeIcons' own thread), so each kind's names are first resolved with [ThemeIcons.resolve] — the blocking form the
     * content host serves the phone through — at the two sizes the wheel draws (56 and 20), up to the first the theme holds,
     * as the paint walks them; that the paint then asked for nothing more is checked ([ThemeIcons.pending] and
     * [ThemeIcons.completions] unchanged). Exit 1 when it did.
     */
    fun wheelIcons(outDir: Path, out: java.io.PrintStream = System.out): Int {
        Files.createDirectories(outDir)
        val theme = ThemeIcons(AwtImages(), outDir.resolve("icons"), themeOverride = WHEEL_THEME, roots = SYSTEM_ICONS)
        val lines = ArrayList<String>()
        lines += "the wheel's cells with his theme's icons (C3 X1W, decisions BK (2); measured on the PC, M-PC): theme '$WHEEL_THEME' " +
            "from ${SYSTEM_ICONS.joinToString()} through ThemeIcons, converted into ${outDir.resolve("icons")}; the desktop's faces, height 352, d 8"
        lines += "how each window's icon resolves (the names of its chain in order, the first the theme holds wins; none: the drawn icon):"
        for ((name, kind) in listOf("Main" to wm.damage.core.gfx.IconKind.SETTINGS) + WheelCheck.WINDOWS.take(8)) {
            val chain = wm.damage.core.gfx.IconNames.forKind(kind)
            lines += "  $name (${kind.name}, $chain): " + listOf(56, 20).joinToString("; ") { size ->
                "$size px " + (chain.firstOrNull { theme.resolve(it, size) != null }?.let { "'$it'" } ?: "the drawn icon")
            }
        }
        val drawn = WheelCheck.cellBytes(AwtText(), null)
        val (pending0, done0) = theme.pending() to theme.completions()
        val themed = WheelCheck.cellBytes(AwtText(), theme)
        val asked = theme.pending() != pending0 || theme.completions() != done0
        lines += "the cells (the drawn icons -> his theme's), in the switcher's order:"
        for ((a, b) in drawn.cells.zip(themed.cells)) lines += "  ${a.entry.name}: ${a.encoded.size} B -> ${b.encoded.size} B"
        lines += "  the nine: ${drawn.cells.sumOf { it.encoded.size }} B -> ${themed.cells.sumOf { it.encoded.size }} B"
        lines += "the block (no spare slot; the rule, the item table and the programs' slot as built): a quarter's slack a cell (as built) " +
            "${drawn.block} B -> ${themed.block} B; an eighth's (MainStaging.segSlack) ${drawn.blockEighth} B -> ${themed.blockEighth} B"
        // the block's first staging at his settings — the bytes written (a slot's slack is not), and each write as
        // mode-19 messages of at most `Shell.STAGE_CHUNK` bytes of data with their deflated mode-25 form (an estimate: the
        // stage lane packs consecutive writes into one message, and the transport deflates one message at a time)
        val block = WheelCheck.Rig(AwtText(), 352, 9, 8, icons = theme).block(cells = themed.cells)
        val msgs = block.writes().flatMap { (off, b) -> b.toList().chunked(wm.damage.core.shell.Shell.STAGE_CHUNK).mapIndexed { i, part ->
            CfwModes.cacheUpdate2(listOf(CfwModes.CacheWrite2(off / 4 + i * wm.damage.core.shell.Shell.STAGE_CHUNK / 4, part.toByteArray())), CfwModes.CACHE2_MAX_RIDERS) } }
        lines += "the block's first staging (C3 DW-1a): ${block.writes().sumOf { it.second.size }} B written of its ${block.size} B; as ${msgs.size} mode-19 " +
            "messages ${msgs.sumOf { it.size }} B, deflated (mode 25) ${msgs.sumOf { CfwModes.zwrite(it).size }} B; the largest message ${msgs.maxOf { it.size }} B → " +
            "${CfwModes.zwrite(msgs.maxBy { it.size }).size} B deflated"
        if (asked) lines += "FAILED: the paint asked ThemeIcons for a resolve after the warm-up (pending ${theme.pending()}, completions ${theme.completions()})"
        Files.writeString(outDir.resolve("wheel-icons.txt"), lines.joinToString("\n", postfix = "\n"))
        for (l in lines) out.println(l)
        return if (asked) 1 else 0
    }

    /** [rows] of frames, one strip row each, the left lens above the right in each frame, cropped to [crop] at 1x. */
    private fun rowStrip(file: Path, rows: List<List<WheelCheck.Frame>>, crop: Rect) {
        val cols = rows.maxOf { it.size }
        val cellW = crop.w + GAP
        val cellH = 2 * crop.h + GAP / 2 + GAP
        val img = stripImage(cols * cellW + GAP, rows.size * cellH + GAP)
        val stride = (Geometry.PANEL_W + 1) / 2
        rows.forEachIndexed { ri, row -> row.forEachIndexed { ci, f ->
            val ox = GAP + ci * cellW
            val oy = GAP + ri * cellH
            for ((lens, panel) in listOf(0 to f.l, 1 to f.r)) for (y in 0 until crop.h) for (x in 0 until crop.w) {
                val px = crop.x + x; val py = crop.y + y
                val b = panel[py * stride + (px shr 1)].toInt() and 0xFF
                val lv = if (px and 1 == 0) b shr 4 else b and 0x0F
                img.raster.setSample(ox + x, oy + lens * (crop.h + GAP / 2) + y, 0, lv)
            }
        } }
        ImageIO.write(img, "png", file.toFile())
    }

    /** His sequences (see the class's text) — each strip and its text written as it is made; the failures. */
    private fun scrollBursts(outDir: Path, out: java.io.PrintStream): List<String> {
        val failures = ArrayList<String>()
        try {
            val write: (MainLocalCheck.Burst) -> Unit = { b ->
                if (b.rows.isNotEmpty()) burstStrip(outDir.resolve("${b.name}.png"), b.rows, b.crop)
                Files.writeString(outDir.resolve("${b.name}.txt"), buildString {
                    appendLine("${b.name}: ${b.about}")
                    appendLine("strip: ${b.rows.sumOf { it.size }} frames, one row a notch (the first the frame before); in each frame the left lens " +
                        "above the right; crop ${b.crop.x},${b.crop.y} ${b.crop.w}x${b.crop.h} (and $PAD px around) at 1x")
                    for (l in b.lines) appendLine("  $l")
                    for (f in b.rows.flatten()) appendLine("  frame (${f.label}): L %08x R %08x".format(crc(f.left), crc(f.right)))
                    if (b.failures.isEmpty()) appendLine("checks: all hold (every message taken by both lenses; each report as predicted; " +
                        "the last step Main's paint at the last cursor; COMMIT's END belief's)")
                    else for (f in b.failures) appendLine("FAILED: $f")
                })
                failures += b.failures.map { "${b.name}: $it" }
                out.println("  ${if (b.failures.isEmpty()) "held" else "FAILED"}: ${b.name} -> ${b.name}.png, ${b.name}.txt")
            }
            MainLocalCheck.effectBursts(AwtText(), onBurst = write)
            // and at ladder stage 6 on a bit-12 build, Main on text rows — the effects that play on them
            MainLocalCheck.effectBursts(AwtText(), effects = wm.damage.core.motion.ScrollEffects.ROWS_EFFECTS.toList(), fast = listOf(wm.damage.core.motion.ScrollEffect.DEPTH), rows = true, onBurst = write)
            // and Trails (`FIRMWARE.md` §14.9) on the build with bit 20, where the pans are version 2: Crush, Flip, Scramble and
            // Matrix at stage 5, every text-row effect at stage 6 (`-burst-trails`)
            MainLocalCheck.effectBursts(AwtText(), effects = TRAILS_STAGE5, fast = emptyList(), trails = true, onBurst = write)
            MainLocalCheck.effectBursts(AwtText(), effects = wm.damage.core.motion.ScrollEffects.ROWS_EFFECTS.toList(), fast = emptyList(), rows = true, trails = true, onBurst = write)
        } catch (e: Exception) { return failures + "scroll bursts: ${e.javaClass.simpleName}: ${e.message}" }
        return failures
    }

    /** [rows] of frames, one strip row each, the left lens above the right in each frame, cropped to [crop] and [PAD] px
     *  around it at 1x. */
    private fun burstStrip(file: Path, rows: List<List<MainLocalCheck.Frame>>, crop0: Rect) {
        val full = Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H)
        val crop = Rect(crop0.x - PAD, crop0.y - PAD, crop0.w + 2 * PAD, crop0.h + 2 * PAD).intersect(full) ?: full
        val cols = rows.maxOf { it.size }
        val cellW = crop.w + GAP
        val cellH = 2 * crop.h + GAP / 2 + GAP
        val img = stripImage(cols * cellW + GAP, rows.size * cellH + GAP)
        val stride = (Geometry.PANEL_W + 1) / 2
        rows.forEachIndexed { ri, row -> row.forEachIndexed { ci, f ->
            val ox = GAP + ci * cellW
            val oy = GAP + ri * cellH
            for ((lens, panel) in listOf(0 to f.left, 1 to f.right)) for (y in 0 until crop.h) for (x in 0 until crop.w) {
                val px = crop.x + x; val py = crop.y + y
                val b = panel[py * stride + (px shr 1)].toInt() and 0xFF
                val lv = if (px and 1 == 0) b shr 4 else b and 0x0F
                img.raster.setSample(ox + x, oy + lens * (crop.h + GAP / 2) + y, 0, lv)
            }
        } }
        ImageIO.write(img, "png", file.toFile())
    }

    private class Frame(val label: String, val tick: Long, val l: ByteArray, val r: ByteArray)

    private fun one(name: String, outDir: Path, features: Int, out: java.io.PrintStream): List<String> {
        val cacheSize = CACHE_KIB * 1024
        val tp = TestPrograms.build(name, cacheSize)!!
        val failures = ArrayList<String>()
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features; it.clockIsOsTick = true }
        var now = 1000L
        fun send(what: String, m: ByteArray) {
            for (arm in Arm.entries) if (!sim.conformanceMessage(arm, m, now))
                failures += "$name: $arm refused $what (refusal record ${sim.refusalRecord(arm)})"
        }
        for (arm in Arm.entries) {
            sim.conformanceLease(arm, true, now)
            sim.conformanceControl(arm, DamageMsg.OP_CACHE_SIZE, CACHE_KIB, now)
            sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, DamageMsg.FLAG_DRAW2 or DamageMsg.FLAG_ENGINE, now)
        }
        send("the stage's keyframe", CfwModes.keyframe(Zl.encodeCfw(Pack.rect(tp.stage, Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H)))))
        val msgs = tp.messages()
        msgs.dropLast(1).forEachIndexed { i, m -> send("record write ${i + 1} of ${msgs.size - 1}", m) }
        val frames = ArrayList<Frame>()
        fun take(label: String) { frames += Frame(label, now, sim.snapshot(Arm.LEFT), sim.snapshot(Arm.RIGHT)) }
        take("before")
        val notifies = ArrayList<DamageMsg.Motion>()
        fun notes() { for (b in sim.conformanceNotifies(Arm.RIGHT)) notifies += DamageMsg.parseMotion(Pb.l(DamageMsg.MOTION_FIELD, b))!!
            if (sim.conformanceNotifies(Arm.LEFT).isNotEmpty()) failures += "$name: LEFT sent a notify (only RIGHT can)" }
        now = 2000L
        val t0 = now
        send("the PLAY", tp.play())
        notes(); take("step 1")
        val steps = tp.program.stepsWith(tp.params)
        for (k in 2..steps) {
            now = t0 + (k - 1).toLong() * tp.period
            for (arm in Arm.entries) sim.conformanceWake(arm, now)
            notes(); take("step $k")
        }
        // the checks
        val drew = notifies.filter { it.outcome == DamageMsg.OUTCOME_DREW }
        if (notifies.size != 1 || drew.size != 1) failures += "$name: RIGHT sent ${notifies.size} notify body(ies), not one that drew the last step: ${notifies.map { it.describe() }}"
        drew.singleOrNull()?.let { m ->
            if (m.drawn != steps.toLong() || m.folded != 0L) failures += "$name: the notify says ${m.drawn} drawn and ${m.folded} folded, not $steps and 0"
            if (m.tag != tp.tag) failures += "$name: the notify's tag ${m.tag}, not ${tp.tag}"
        }
        for (arm in Arm.entries) {
            val w = sim.conformancePlan(arm, now)
            if (w != MotionSim.PLAN_FOREVER) failures += "$name: $arm still plans a wait of $w after the last step"
            if (sim.panelCrc32(arm) != sim.shadowCrc32(arm)) failures += "$name: $arm shows something other than END (the shadow) after the last step"
        }
        write(outDir, tp, frames, notifies, failures)
        out.println("  ${if (failures.isEmpty()) "held" else "FAILED"}: ${tp.describe()} -> $name.png, $name.txt")
        return failures
    }

    private fun write(outDir: Path, tp: TestPrograms.TestProgram, frames: List<Frame>, notifies: List<DamageMsg.Motion>, failures: List<String>) {
        val areas = tp.program.tracks.flatMap { listOf(it.areaL, it.areaR) }
        val u = areas.reduce { a, b -> a.union(b) }
        val crop = Rect(u.x - PAD, u.y - PAD, u.w + 2 * PAD, u.h + 2 * PAD).intersect(Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H))!!
        val cols = minOf(COLS, frames.size)
        val rows = (frames.size + cols - 1) / cols
        val cellW = crop.w + GAP
        val cellH = 2 * crop.h + GAP / 2 + GAP
        val img = stripImage(cols * cellW + GAP, rows * cellH + GAP)
        val stride = (Geometry.PANEL_W + 1) / 2
        frames.forEachIndexed { i, f ->
            val ox = GAP + (i % cols) * cellW
            val oy = GAP + (i / cols) * cellH
            for ((lens, panel) in listOf(0 to f.l, 1 to f.r)) for (y in 0 until crop.h) for (x in 0 until crop.w) {
                val px = crop.x + x; val py = crop.y + y
                val b = panel[py * stride + (px shr 1)].toInt() and 0xFF
                val lv = if (px and 1 == 0) b shr 4 else b and 0x0F
                img.raster.setSample(ox + x, oy + lens * (crop.h + GAP / 2) + y, 0, lv)
            }
        }
        ImageIO.write(img, "png", outDir.resolve("${tp.name}.png").toFile())
        val txt = buildString {
            appendLine("${tp.name}: ${tp.about}")
            appendLine(tp.describe())
            appendLine("strip: ${frames.size} frames, $cols per row, left to right then down; in each frame the left lens above the right;")
            appendLine("crop ${crop.x},${crop.y} ${crop.w}x${crop.h} of the 640x480 panel at 1x; tracks: " +
                tp.program.tracks.joinToString("; ") { t -> "${t.areaL}" + if (t.perLens) " / ${t.areaR}" else "" })
            for ((i, f) in frames.withIndex()) appendLine("  frame $i (${f.label}) at tick ${f.tick}: L %08x R %08x".format(crc(f.l), crc(f.r)))
            for (m in notifies) appendLine("notify: ${m.describe()}")
            if (failures.isEmpty()) appendLine("checks: every message taken by both lenses; one notify, T drawn, 0 folded; nothing planned after; each lens shows END")
            else for (f in failures) appendLine("FAILED: $f")
        }
        Files.writeString(outDir.resolve("${tp.name}.txt"), txt)
    }

    private fun crc(b: ByteArray) = java.util.zip.CRC32().also { it.update(b) }.value

    /** Text as blocks of its level, 8 px a character (the tests' fake rasterizer's shape): no font is read. */
    private object BlockText : wm.damage.core.text.TextRasterizer {
        override fun measure(text: String, font: wm.damage.core.text.FontSpec): Int = text.length * 8
        override fun metrics(font: wm.damage.core.text.FontSpec) = wm.damage.core.text.FontMetrics(12, 4, 16)
        override fun draw(surface: wm.damage.core.gfx.Gray8, x: Int, y: Int, text: String, font: wm.damage.core.text.FontSpec, level: Int) {
            for ((i, ch) in text.withIndex()) if (ch != ' ') surface.fillRect(x + i * 8, y + 2, 6, 10, level)
        }
        override fun covers(text: String, font: wm.damage.core.text.FontSpec) = true
    }

    /**
     * One notice program played over a stage holding the box as the programs' END (the shell's paint with
     * the engine's timer: full ink, the bar whole) over a few rows, at disparity 0, in a 256 KiB cache with the records
     * and the capture where the shell puts them (the notice region), its text as blocks. An arrival is played with a hold of 2 steps (the
     * shell's is the rest of the 255 steps, replaced by the timer's PLAY at the arrival's end). Writes
     * `DIR/popup-STYLE.png` (every step, the left lens above the right, cropped to the box) and `.txt`; the same checks
     * as a test program's.
     */
    private fun popup(style: wm.damage.core.motion.PopupPrograms.Style, outDir: Path, features: Int, out: java.io.PrintStream): List<String> {
        val name = "popup-${style.name.lowercase()}"
        val cacheSize = 256 * 1024
        val failures = ArrayList<String>()
        // A.15's bound: no font machinery (AwtText writes under the home directory) — the box's text as blocks, the
        // motion is what the strip shows
        val text = BlockText
        val n = wm.damage.core.shell.Notifications(text)
        val l = wm.damage.core.geom.Layout()
        val notice = wm.damage.core.shell.Notifications.Notice("SMS · MOM", "mom", "on my way, should be there in about twenty minutes", "2:32")
        n.post(notice, l)
        repeat(6) { n.stepUnfurl(l, silent = false) }
        n.engine = true
        val stage = wm.damage.core.gfx.Gray8(Geometry.PANEL_W, Geometry.PANEL_H)
        for (row in 0 until 8) text.draw(stage, 40, 120 + row * 32, "Row $row of the window under the box", wm.damage.core.text.FontSpec(wm.damage.core.text.Face.SYSTEM, 18), 8 * 17)
        n.surface.captureUnder(stage, n.surface.fullRect(notice, l, false))
        n.paint(stage, l, silent = false)
        val geo = wm.damage.core.motion.PopupPrograms.Geo(n.surface.fullRect(notice, l, false), n.surface.ruleOffset(), wm.damage.core.shell.NoticeSurface.BAR_INSET, 0)
        val region = CfwModes.noticeRegion(cacheSize, true)!!
        val at = region.first / 4
        val (pa, fa) = wm.damage.core.shell.ListStaging.timing(geo.areaPx, wm.damage.core.shell.ListStaging.ScrollMotion(300, 0))
        val program = if (style == wm.damage.core.motion.PopupPrograms.Style.TIMER) wm.damage.core.motion.PopupPrograms.timer(at, geo)
            else wm.damage.core.motion.PopupPrograms.arrival(at, geo, style, fa, 2)
        val period = if (style == wm.damage.core.motion.PopupPrograms.Style.TIMER) wm.damage.core.motion.PopupPrograms.TIMER_PERIOD else pa
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features; it.clockIsOsTick = true }
        var now = 1000L
        fun send(what: String, m: ByteArray) {
            for (arm in Arm.entries) if (!sim.conformanceMessage(arm, m, now)) failures += "$name: $arm refused $what (refusal record ${sim.refusalRecord(arm)})"
        }
        for (arm in Arm.entries) {
            sim.conformanceLease(arm, true, now)
            sim.conformanceControl(arm, DamageMsg.OP_CACHE_SIZE, cacheSize / 1024, now)
            sim.conformanceControl(arm, DamageMsg.OP_FLAGS_SET, DamageMsg.FLAG_DRAW2 or DamageMsg.FLAG_ENGINE, now)
        }
        send("the stage's keyframe", CfwModes.keyframe(Zl.encodeCfw(Pack.rect(stage, Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H)))))
        send("the program", CfwModes.cacheUpdate2(listOf(CfwModes.CacheWrite2(at, program.bytes)), cacheSize))
        val frames = ArrayList<Frame>()
        fun take(label: String) { frames += Frame(label, now, sim.snapshot(Arm.LEFT), sim.snapshot(Arm.RIGHT)) }
        take("before")
        now = 2000L
        val t0 = now
        send("the PLAY", wm.damage.core.motion.Motion.play(program, wm.damage.core.motion.PopupPrograms.SLOT, period, 1,
            (region.first + CfwModes.NOTICE_PROGRAMS) / 4, IntArray(4)))
        take("step 1")
        val steps = program.T
        for (k in 2..steps) {
            now = t0 + (k - 1).toLong() * period
            for (arm in Arm.entries) sim.conformanceWake(arm, now)
            take("step $k")
        }
        for (arm in Arm.entries) if (sim.panelCrc32(arm) != sim.shadowCrc32(arm)) failures += "$name: $arm shows something other than END after the last step"
        val crop = Rect(geo.box.x - PAD, geo.box.y - PAD, geo.box.w + 2 * PAD, geo.box.h + 2 * PAD)
        val cols = minOf(COLS, frames.size)
        val rows = (frames.size + cols - 1) / cols
        val cellW = crop.w + GAP
        val cellH = 2 * crop.h + GAP / 2 + GAP
        val img = stripImage(cols * cellW + GAP, rows * cellH + GAP)
        val stride = (Geometry.PANEL_W + 1) / 2
        frames.forEachIndexed { i, f ->
            val ox = GAP + (i % cols) * cellW
            val oy = GAP + (i / cols) * cellH
            for ((lens, panel) in listOf(0 to f.l, 1 to f.r)) for (y in 0 until crop.h) for (x in 0 until crop.w) {
                val px = crop.x + x; val py = crop.y + y
                val b = panel[py * stride + (px shr 1)].toInt() and 0xFF
                val lv = if (px and 1 == 0) b shr 4 else b and 0x0F
                img.raster.setSample(ox + x, oy + lens * (crop.h + GAP / 2) + y, 0, lv)
            }
        }
        ImageIO.write(img, "png", outDir.resolve("$name.png").toFile())
        Files.writeString(outDir.resolve("$name.txt"), buildString {
            appendLine("$name: T $steps at period $period (${"%.1f".format(period * 1000.0 / 1024)} ms), ${program.bytes.size} B program at ${region.first}, " +
                "${program.captureBytes} B capture at ${region.first + CfwModes.NOTICE_PROGRAMS}; the box ${geo.box}, one step paints ${geo.areaPx} px a lens")
            appendLine("strip: ${frames.size} frames, $cols per row; in each frame the left lens above the right; crop $crop at 1x")
            if (failures.isEmpty()) appendLine("checks: every message taken by both lenses; each lens shows END after the last step") else for (f in failures) appendLine("FAILED: $f")
        })
        out.println("  ${if (failures.isEmpty()) "held" else "FAILED"}: $name -> $name.png, $name.txt")
        return failures
    }

    // ------------------------------------------------------------------------------- the transitions
    /** Every transition a C3 session plays: each effect Select offers there, forward and as Back (reversed), and each Lock
     *  offers, entering and leaving. */
    private val PLAYS: List<Triple<Transitions.Tier, Transitions.Effect, Boolean>> =
        // what a C3 session offers ([TransitionRehearsal]'s model reports C3's features; the §12 effects need bits 14–16)
        Transitions.offered(Transitions.Tier.SELECT, TransitionRehearsal.C3_FEATURES).flatMap { listOf(Triple(Transitions.Tier.SELECT, it, false), Triple(Transitions.Tier.BACK, it, true)) } +
            Transitions.offered(Transitions.Tier.LOCK, TransitionRehearsal.C3_FEATURES).flatMap { listOf(Triple(Transitions.Tier.LOCK, it, false), Triple(Transitions.Tier.LOCK, it, true)) }

    /**
     * Each transition played on the model of a C3 build at height 352, 450 ms / 10 frames
     * ([TransitionRehearsal]: the out half's PLAY, the arriving frame in two held batches, the in half by PLAY-AFTER),
     * written as `DIR/transition-TIER-EFFECT[-reversed].png` — every frame from the one before the PLAY to the in half's
     * last step, the left lens above the right, the 640 × 352 area at true 1x — and its `.txt`. Checks, each a failure: the
     * in half lands the arriving frame on both lenses (panel = shadow = the frame), the frame shows nothing of itself
     * before the in half, RIGHT's two bodies say every step was drawn. Encode's strips
     * are of the shell's NOT-compressed order (its in lists written after the out PLAY, [TransitionRehearsal]'s form); the
     * shell's usual form puts them in the records' write, which changes no pixel. Matrix's plays also at 480 and
     * at 8 steps a half ([STRIPS]).
     */
    /** One strip: its base name, the play, the area's height and the timing. */
    private class Strip(val name: String, val tier: Transitions.Tier, val e: Transitions.Effect, val rev: Boolean, val h: Int, val timing: Transitions.Timing,
                        /** The Batman's emblem width when not the committed 160 px (the clip tries 200). */
                        val emblemW: Int = 0)

    /** Every play at 352 and 450 ms / 10 frames (5 steps a half) under their plain names; and Matrix's plays at 352 and
     *  480 at both of his step counts (5 and 8 a half, P 46), named `…-matrix[-reversed]-h<H>-s<steps>` (352 at 5 steps is
     *  the plain name). */
    private val STRIPS: List<Strip> get() {
        fun base(t: Transitions.Tier, e: Transitions.Effect, rev: Boolean) = "transition-${t.word.lowercase()}-${e.id}${if (rev) "-reversed" else ""}"
        val plain = PLAYS.map { (t, e, rev) -> Strip(base(t, e, rev), t, e, rev, HEIGHT, Transitions.timing(450, 10)) }
        val matrix = PLAYS.filter { it.second == Transitions.Effect.MATRIX }.flatMap { (t, e, rev) ->
            listOf(352 to Transitions.timing(720, 16), 480 to Transitions.timing(450, 10), 480 to Transitions.timing(720, 16)).map { (h, tm) ->
                Strip("${base(t, e, rev)}-h$h-s${tm.steps}", t, e, rev, h, tm)
            }
        }
        // the Batman and CRT at 352 and 480, Select and Back, at
        // 450 ms under Auto (their own fit: `Transitions.timingFor`), named `…-<id>[-reversed]-h<H>-<frames>f`; the Batman
        // also with a 200-px emblem (`-e200`)
        val a1 = PLAYS.filter { (t, e, _) -> t != Transitions.Tier.LOCK && (e == Transitions.Effect.BATMAN || e == Transitions.Effect.CRT) }.flatMap { (t, e, rev) ->
            listOf(352, 480).flatMap { h ->
                val tm = Transitions.timingFor(e, 450, 0, Rect(0, 0, Geometry.PANEL_W, h))
                val n = "${base(t, e, rev)}-h$h-${2 * tm.steps}f"
                listOf(Strip(n, t, e, rev, h, tm)) + if (e == Transitions.Effect.BATMAN) listOf(Strip("$n-e200", t, e, rev, h, tm, emblemW = 200)) else emptyList()
            }
        }
        return plain + matrix + a1
    }

    /** The strips' base names, in [STRIPS]' order. */
    internal val TRANSITION_NAMES: List<String> get() = STRIPS.map { it.name }

    private fun transitions(outDir: Path, out: java.io.PrintStream): List<String> {
        val failures = ArrayList<String>()
        val old = Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { g ->
            for (r in 0 until 10) g.fillRect(Rect(40, 44 + r * 30, 300 + (r * 53) % 220, 20), ((r % 11) + 5) * 17)
            g.fillRect(Rect(24, 164, 592, 60), 3 * 17); g.fillRect(Rect(40, 180, 260, 28), 15 * 17)
            g.fillRect(Rect(0, 0, 640, 30), 2 * 17); g.fillRect(Rect(560, 6, 64, 18), 12 * 17)
        }
        val new = Gray8(Geometry.PANEL_W, Geometry.PANEL_H).also { g ->
            for (j in 0 until 5) for (i in 0 until 8) g.fillRect(Rect(24 + i * 76, 40 + j * 60, 60, 44), (((i + 3 * j) % 14) + 2) * 17)
            g.fillRect(Rect(0, 0, 640, 30), 2 * 17); g.fillRect(Rect(24, 6, 200, 18), 13 * 17)
        }
        for (s in STRIPS) {
            val name = s.name; val tier = s.tier; val e = s.e; val rev = s.rev
            val emblem = if (s.emblemW == 0) null else try { EmblemGen.record(EmblemGen.readLogo(EmblemGen.logoPath()), s.emblemW) }
                catch (x: IllegalStateException) { failures += "$name: ${x.message}"; out.println("  FAILED: $name (${x.message})"); continue }
            val r = TransitionRehearsal.play(TransitionRehearsal.Plan(e, rev, s.h, s.timing, batches = 2, emblem = emblem), old, new)
            failures += r.failures.map { "$name: $it" }
            val crop = Rect(0, 0, Geometry.PANEL_W, s.h)
            strip(outDir.resolve("$name.png"), r.frames.map { Triple(it.label, it.l, it.r) }, crop)
            Files.writeString(outDir.resolve("$name.txt"), buildString {
                appendLine("$name: ${tier.word} ${e.label}${if (rev) ", reversed in time" else ""} — ${r.built.describe()}")
                appendLine("strip: ${r.frames.size} frames, $COLS per row; in each frame the left lens above the right; the 640x${s.h} area at 1x")
                for ((i, f) in r.frames.withIndex()) appendLine("  frame $i (${f.label}) at tick ${f.tick}: L %08x R %08x".format(crc(f.l), crc(f.r)))
                for (m in r.notifies) appendLine("notify: ${m.describe()}")
                if (r.failures.isEmpty()) appendLine("checks: the in half lands the arriving frame on both lenses; nothing of it before; both bodies drew every step")
                else for (f in r.failures) appendLine("FAILED: $f")
            })
            out.println("  ${if (r.failures.isEmpty()) "held" else "FAILED"}: $name -> $name.png, $name.txt")
        }
        return failures
    }

    private const val HEIGHT = 352

    private fun strip(file: Path, frames: List<Triple<String, ByteArray, ByteArray>>, crop: Rect) {
        val cols = minOf(COLS, frames.size)
        val rows = (frames.size + cols - 1) / cols
        val cellW = crop.w + GAP
        val cellH = 2 * crop.h + GAP / 2 + GAP
        val img = stripImage(cols * cellW + GAP, rows * cellH + GAP)
        val stride = (Geometry.PANEL_W + 1) / 2
        frames.forEachIndexed { i, (_, l, r) ->
            val ox = GAP + (i % cols) * cellW
            val oy = GAP + (i / cols) * cellH
            for ((lens, panel) in listOf(0 to l, 1 to r)) for (y in 0 until crop.h) for (x in 0 until crop.w) {
                val px = crop.x + x; val py = crop.y + y
                val b = panel[py * stride + (px shr 1)].toInt() and 0xFF
                val lv = if (px and 1 == 0) b shr 4 else b and 0x0F
                img.raster.setSample(ox + x, oy + lens * (crop.h + GAP / 2) + y, 0, lv)
            }
        }
        ImageIO.write(img, "png", file.toFile())
    }
}
