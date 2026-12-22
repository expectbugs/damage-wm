package wm.damage.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.app.StoredRow
import wm.damage.core.comp.CachedText
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.motion.ListForm
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.motion.ScrollEffects
import wm.damage.core.shell.HostSetting
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.PulseChain
import wm.damage.core.shell.PulseLook
import wm.damage.core.shell.SettingsWindow
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowView
import wm.damage.core.text.Face
import wm.damage.core.text.Faces
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.StyleTransform
import wm.damage.core.text.StyledText
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.LocalInputWords
import wm.damage.core.windows.games.GamesCore
import wm.damage.core.windows.music.AudioProfile
import wm.damage.core.windows.music.MusicCore
import wm.damage.core.windows.music.Sleep

/**
 * Every value and every reason the shell words in Settings, in the room Settings gives it (`SettingsWindow.paintRow`: from 280 px in to 24 px
 * before the row's end, the row the content's width less the rail; `paintLens`: the band beside the row's name, and the line under it) — the
 * real rasterizer, every face, `Font size` and `Font style`, laid out as the shell does with `Cached text` off and on: what does not fit is cut.
 */
class ScrollEffectRowFitTest {
    /** The window's own words, whole: a letter is one pixel wide, so no value is cut. What it draws, in order. */
    private class Words : TextRasterizer {
        val drawn = ArrayList<Pair<String, FontSpec>>()
        override fun measure(text: String, font: FontSpec) = text.length
        override fun metrics(font: FontSpec) = FontMetrics(10, 4, 20)
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) { drawn += text to font }
        override fun covers(text: String, font: FontSpec) = true
    }
    /** A value as the window draws it: in its row's cell ([name] null: the cell is the same whatever the name), or in the band of the row
     *  under the cursor, beside its [name]. A row whose choice is staged for a tap is always the one under the cursor. With [line], [value] is
     *  the line under that row. */
    private data class Cell(val name: Pair<String, FontSpec>?, val value: String, val font: FontSpec, val line: Boolean = false) {
        fun room(tx: TextRasterizer) = when { line -> ROW_W - 16 - 44; name == null -> ROW_W - 24 - 280; else -> ROW_W - 16 - (44 + tx.measure(name.first, name.second) + 16) }
    }
    /** Every row of every category and tier of [w], at every choice it steps through: `SettingsWindow` itself, walked. */
    private fun walk(w: SettingsWindow, words: Words, into: MutableSet<Cell>) {
        val g = Gray8(640, 480); val r = Rect(0, 0, ROW_W, 60)
        fun list() = w.view() as WindowView.ListView
        fun see(i: Int) {
            words.drawn.clear(); list().paintLens(g, r, i)
            words.drawn.let { (name, value, line) -> into += Cell(name, value.first, value.second); into += Cell(null, line.first, line.second, line = true) }
            if (w.isAdjusting && w.adjustingStages) return
            words.drawn.clear(); list().paintRow(g, i, r, false)
            words.drawn.let { (_, value) -> into += Cell(null, value.first, value.second) }
        }
        fun page() {
            for (i in 0 until list().rowCount()) {
                see(i)
                val title = w.title()
                list().onCommit(i)
                if (w.isAdjusting) {
                    for (d in listOf(-1, 1)) repeat(24) {
                        w.onScrollAdjust(d); see(i)
                        if (w.adjustingStages) { w.onTapAdjust(); see(i); list().onCommit(i) }        // the choice kept: no longer staged
                    }
                    w.back()
                }
                else if (w.title() != title) { page(); w.back() }
            }
        }
        for (i in 0 until list().rowCount()) { list().onCommit(i); page(); w.back() }
    }

    /** What the shell gives the window at [stage] with [s] in force (`Shell`'s `motionHint`, `scrollPlaysWords` and `appScrollDefault`, whose
     *  words `ScrollEffectChangeShellTest` holds), and the rows of the hosts and windows with the longest names and choices. */
    private fun window(words: Words, stage: Int, input: String, why: String, get: () -> ShellSettings, set: (ShellSettings) -> Unit): SettingsWindow {
        fun effect() = ScrollEffect.byId(get().scrollEffect)!!
        fun apps() = if (stage >= 6) ScrollEffects.playsOnRows(effect(), ListForm.STRIP_WINDOWS)!! else ScrollEffects.playsFor(effect(), ListForm.STRIP_WINDOWS, null)
        fun main() = (if (stage >= 6) ScrollEffects.playsOnRows(effect()) else null) ?: ScrollEffects.playsAt(effect(), stage >= 5)
        fun raw(f: Face?) = f?.let { FontSpec(it, 18, raw = true) }
        val chosen = HashMap<HostSetting, String>()
        fun row(name: String, options: () -> List<String>, font: ((String) -> FontSpec?)? = null): HostSetting {
            lateinit var h: HostSetting
            h = HostSetting(name, options, { chosen[h] ?: options().first() }, { chosen[h] = it }, font)
            return h
        }
        fun row(name: String, vararg options: String) = row(name, { options.toList() })
        fun rows(vararg of: List<StoredRow>) = of.toList().flatten().map { r -> row(r.label, { r.options.map { it.second } }) }
        val global = listOf(row("Font", { Faces.LABELS }) { raw(Faces.byLabel(it)) }, row("Font size", { ShellSettings.SCALES.map(ShellSettings::scaleLabel) }), row("Font style", { ShellSettings.STYLES }),
            row("Silent clock", { ShellSettings.SILENT_CLOCKS }), row("Slide frames", { ShellSettings.SLIDE_FRAMES }), row("Slide fill", { ShellSettings.SLIDE_FILLS }),
            row("Cached text", { ShellSettings.CACHED_TEXT }), row("Page staging", { ShellSettings.PAGE_STAGING }), row("Link", { ShellSettings.LINK_PRIORITIES }), row("Target", { DesktopStack.MODES }))
        // the rows of the windows' own categories: from the one description where a window has it, else as its `appSettings` names them
        val app = listOf(row("Font", { listOf("default") + Faces.LABELS }) { raw(Faces.byLabel(it)) }, row("Font style", { ShellSettings.STYLES }), row("Depth", "global", "16"), row("Popover width", "global", "608"),
            row("Scroll effect", { listOf(apps().words(effect()).let { if (it.isEmpty()) "default" else "default ($it)" }) + ScrollEffects.APP_EFFECTS.map { it.word } }),
            row("Notify · deck", "on", "off")) + rows(GamesCore.ROWS, MusicCore.ROWS) + listOf(
            row("Volume", "100%"), row("Volume boost", "off", "400%"), row("Hold my volume", "on", "off"), row("Quality", { AudioProfile.Quality.entries.map { it.label } }), row("Channels", "mono", "stereo"),
            row("Normalization", "on", "off"), row("Prefetch", "10"), row("Lyrics offset", "-500 ms"), row("Spotify fallback", "auto", "never"), row("Sleep", { Sleep.CHOICES }),
            row("Pre-transcode library", "no", "start"), row("Rescan library", "no", "start"),
            row("Scroll step", "1 line", "8 lines"), row("Scroll accel", "off", "on"), row("Update", "0.5 s"), row("Context rows", "on", "off"), row("Alerts", "on", "off"), row("Poll", "5 s"),
            row("Images", "on", "off"), row("SMBC art", "auto", "never", "always"), row("Comic levels", "16"), row("Fetch", "60 min"), row("Keep", "90 d"), row("Notify · Slashdot", "off", "on"),
            row("Notify · alerts", "on", "off"), row("Notify · cleared", "on", "off"), row("Phone · alerts", "on", "off"), row("Home unreachable", "off", "30 min"), row("Presence · location", "off", "on"))
        return SettingsWindow(words, get, set, { global }, { listOf("App" to app) }, localInput = { input },
            // the longest words a count of frames gives: two figures of steps, and of milliseconds unless the steps are few
            motionHint = { get().let { s -> (if (s.frames == 0) 19 else s.frames).let { t -> "$t × ${s.scrollLength / t} ms" } } },
            effectsInForce = { stage >= 5 }, effectFeatures = { -1 },
            scrollPlays = { main().words(effect()).ifEmpty { if (stage < 5) "" else apps().effect.let { if (it != effect()) "app ${it.word}" else "" } } },
            trailsWhere = { ScrollEffects.mainTrailsWords(ListStaging.ScrollMotion(get().scrollLength, get().frames, effect(), get().scrollTrails), main()) },
            pulseBuild = { true }, pulseWhy = { why })
    }

    /** Every value the shell words fits its cell, staged or not, and every reason the line under its row. Prints the lines of other words that
     *  do not. Not walked, their words from outside: Music's `Output`, Reader's `Reset progress`, Bastion's `Watcher` and `Position`. */
    @Test
    fun everyValueAndEveryReasonFitsInEveryFaceSizeAndStyle() {
        val words = Words(); val cells = LinkedHashSet<Cell>()
        fun see(stage: Int, input: String, why: String, at: ShellSettings) { var s = at; walk(window(words, stage, input, why, { s }, { s = it }), words, cells) }
        for (stage in 4..6) for (length in ShellSettings.SCROLL_LENGTHS) for (e in ScrollEffect.entries)
            see(stage, LocalInputWords.ON, "", ShellSettings(scrollEffect = e.id, scrollLength = length, selectLength = length, backLength = length, lockLength = length))
        // each state the transport words, and each reason of Pulse's
        val held = listOf(false, true).map { LocalInputWords.held(LocalInputWords.lens(it, "23:59") + " (what was seen)", 3, "Pulse, text rows, effects and local input") }
        val local = listOf("", LocalInputWords.NO_BIT, LocalInputWords.off(7), LocalInputWords.offCache(160)) + held
        for (input in local) see(6, input, "", ShellSettings())
        for (why in PulseChain.WORDS) see(6, LocalInputWords.ON, why, ShellSettings(pulse = PulseLook.SWELL10))
        for (w in listOf("(default)", "(tap)", "(no effect)", "(idle)", " ms)", "(app ", "(as ")) assertTrue(cells.any { w in it.value }, "the walk met \"$w\"")
        val reasons = PulseChain.WORDS + local.map(LocalInputWords::why).filter { it.isNotEmpty() }
        for (w in reasons) assertTrue(cells.any { it.line && w in it.value }, "the walk met the line \"$w\"")
        val awt = AwtText()
        val layouts = listOf("off" to awt, "on" to CachedText(awt).also { it.cacheMetric = true })
        val worst = LinkedHashMap<Pair<String, Boolean>, Pair<Int, String>>()       // what does not fit: by how much at most, and where
        for ((cached, base) in layouts) for (label in Faces.LABELS) for (scale in ShellSettings.SCALES) for (style in ShellSettings.STYLES) {
            val text = StyledText(base) { StyleTransform(face = Faces.byLabel(label), systemOnly = true, scale = scale,
                bold = when (style) { "bold" -> true; "default" -> null; else -> false }, italic = when (style) { "italic" -> true; "default" -> null; else -> false }).apply(it) }
            for (c in cells) {
                val over = text.measure(c.value, c.font) - c.room(text)
                if (over > (worst[c.value to c.line]?.first ?: 0)) worst[c.value to c.line] = over to
                    "\"${c.value}\" $over px over its ${c.room(text)} at $label ${ShellSettings.scaleLabel(scale)} $style, Cached text $cached${c.name?.let { " beside \"${it.first}\"" } ?: ""}"
            }
        }
        val (others, cut) = worst.entries.partition { (k, _) -> k.second && reasons.none { it in k.first } }
        println("${cells.size} cells, ${cells.filter { !it.line }.map { it.value }.distinct().size} values, ${reasons.size} reasons; lines of other words that do not fit: ${others.map { it.value.second }}")
        assertEquals(emptyList(), cut.map { it.value.second }, "wider than its room")
    }

    private companion object {
        /** A row's and the band's width: the content's less the rail, the same at every `Size`. */
        val ROW_W = Layout().content.w - Layout.RAIL_W
    }
}
