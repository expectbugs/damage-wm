package wm.damage.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.motion.ListForm
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.motion.ScrollEffects
import wm.damage.core.shell.HostSetting
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.PulseChain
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
import wm.damage.core.windows.music.MusicCore

/**
 * The `Scroll effect` row's words where a window's own list plays another effect than Main, in the value cell Settings gives a row
 * (`SettingsWindow.paintRow`: from 280 px in to 24 px before the row's end, the row the content's width less the rail) — the real rasterizer,
 * every word at every face and every font size of the Settings rows, none left out: a value that does not fit is cut. The row's width is the same at every `Size`.
 */
class ScrollEffectRowFitTest {
    @Test
    fun whatAWindowsListPlaysFitsBesideTheEffectInEveryFaceAtEverySize() {
        val awt = AwtText()
        val room = Layout().content.w - Layout.RAIL_W - 24 - 280
        val words = listOf(ScrollEffect.CRUSH to ScrollEffect.SLIDE, ScrollEffect.FLIP to ScrollEffect.DEPTH, ScrollEffect.MATRIX to ScrollEffect.DEPTH, ScrollEffect.SCRAMBLE to ScrollEffect.DEPTH)
            .map { (a, w) -> "${a.word} (apps ${w.word})" }
        for (label in Faces.LABELS) for (scale in ShellSettings.SCALES) {
            val text = StyledText(awt) { StyleTransform(face = Faces.byLabel(label), scale = scale).apply(it) }
            val widths = words.associateWith { text.measure(it, FontSpec(Face.SYSTEM, 18)) }
            println("$label ${Math.round(scale * 100)} %: $widths in $room px")
            for ((w, px) in widths) assertTrue(px <= room, "$label at $scale: \"$w\" is $px px of $room")
        }
    }

    /** The window's own words, whole: a letter is one pixel wide, so no value is cut. What it draws, in order. */
    private class Words : TextRasterizer {
        val drawn = ArrayList<Pair<String, FontSpec>>()
        override fun measure(text: String, font: FontSpec) = text.length
        override fun metrics(font: FontSpec) = FontMetrics(10, 4, 20)
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) { drawn += text to font }
        override fun covers(text: String, font: FontSpec) = true
    }
    /** A value as the window draws it: in its row's cell ([name] null: the cell is the same whatever the name), or in the band of the row
     *  under the cursor, beside its [name]. A row whose choice is staged for a tap is always the one under the cursor. */
    private data class Cell(val name: Pair<String, FontSpec>?, val value: String, val font: FontSpec) {
        fun room(tx: TextRasterizer) = if (name == null) ROW_W - 24 - 280 else ROW_W - 16 - (44 + tx.measure(name.first, name.second) + 16)
    }
    /** Every row of every category and tier of [w], at every choice it steps through: `SettingsWindow` itself, walked. */
    private fun walk(w: SettingsWindow, words: Words, into: MutableSet<Cell>) {
        val g = Gray8(640, 480); val r = Rect(0, 0, ROW_W, 60)
        fun list() = w.view() as WindowView.ListView
        fun see(i: Int) {
            words.drawn.clear(); list().paintLens(g, r, i)
            words.drawn.let { (name, value) -> into += Cell(name, value.first, value.second) }
            if (w.isAdjusting && w.adjustingStages) return
            words.drawn.clear(); list().paintRow(g, i, r, false)
            words.drawn.let { (_, value) -> into += Cell(null, value.first, value.second) }
        }
        fun page() {
            for (i in 0 until list().rowCount()) {
                see(i)
                val title = w.title()
                list().onCommit(i)
                if (w.isAdjusting) { for (d in listOf(-1, 1)) repeat(24) { w.onScrollAdjust(d); see(i) }; w.back() }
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
        val global = listOf(row("Font", { Faces.LABELS }) { raw(Faces.byLabel(it)) }, row("Font size", { ShellSettings.SCALES.map(ShellSettings::scaleLabel) }), row("Font style", { ShellSettings.STYLES }),
            row("Silent clock", { ShellSettings.SILENT_CLOCKS }), row("Slide frames", { ShellSettings.SLIDE_FRAMES }), row("Slide fill", { ShellSettings.SLIDE_FILLS }),
            row("Page staging", { ShellSettings.PAGE_STAGING }), row("Link", { ShellSettings.LINK_PRIORITIES }), row("Target", { DesktopStack.MODES }),
            row("Home unreachable", "off", "10 min"), row("Presence · location", "off", "on"))
        val app = listOf(row("Font", { listOf("default") + Faces.LABELS }) { raw(Faces.byLabel(it)) }, row("Font style", { ShellSettings.STYLES }), row("Depth", "global", "16"), row("Popover width", "global", "608"),
            row("Scroll effect", { listOf(apps().words(effect()).let { if (it.isEmpty()) "default" else "default ($it)" }) + ScrollEffects.APP_EFFECTS.map { it.word } }),
            row("Scroll step", "1 line", "8 lines"), row("Notify · track change", "on", "off"), row("Notify · playlist saved", "on", "off"), row("Notify · PC unreachable", "on", "off"),
            row("Lyrics offset", "-500 ms"), row("Lyrics sources", { MusicCore.LYRICS_SOURCES }), row("Visualizer", { MusicCore.VIZ_NAMES }), row("Visualizer rate", "12"),
            row("Music Mode · visualizer", "on", "off"), row("Music Mode · queue peek", "on", "off"), row("Default mode", "library random"), row("Sleep", "after this track"),
            row("Pre-transcode library", "no", "start"), row("Spotify fallback", "auto", "never"))
        return SettingsWindow(words, get, set, { global }, { listOf("App" to app) }, localInput = { input },
            // the longest words a count of frames gives: two figures of steps, and of milliseconds unless the steps are few
            motionHint = { get().let { s -> (if (s.frames == 0) 19 else s.frames).let { t -> "$t × ${s.scrollLength / t} ms" } } },
            effectsInForce = { stage >= 5 }, effectFeatures = { -1 },
            scrollPlays = { main().words(effect()).ifEmpty { if (stage < 5) "" else apps().effect.let { if (it != effect()) "apps ${it.word}" else "" } } },
            trailsWhere = { ScrollEffects.mainTrailsWords(ListStaging.ScrollMotion(get().scrollLength, get().frames, effect(), get().scrollTrails), main()) },
            pulseBuild = { true }, pulseWhy = { why })
    }

    /** Every value with words in brackets fits its cell, in every face at every `Font size` and `Font style`. Prints the others that do not:
     *  what the cell's own cut is left for. */
    @Test
    fun everyBracketedValueFitsItsCellInEveryFaceSizeAndStyle() {
        val awt = AwtText(); val words = Words(); val cells = LinkedHashSet<Cell>()
        for (stage in 4..6) for (length in ShellSettings.SCROLL_LENGTHS) for (e in ScrollEffect.entries) for (input in if (length == 300) listOf("on", "held back", "off") else listOf("on")) {
            var s = ShellSettings(scrollEffect = e.id, scrollLength = length, selectLength = length, backLength = length, lockLength = length)
            walk(window(words, stage, input, PulseChain.WORDS[cells.size % PulseChain.WORDS.size], { s }, { s = it }), words, cells)
        }
        val asked = cells.filter { "(" in it.value }
        for (w in listOf("(default)", "(tap", "(no effect", "ms", "apps ", "(")) assertTrue(asked.any { w in it.value }, "the walk met \"$w\"")
        val worst = LinkedHashMap<String, Pair<Int, String>>()       // a value that does not fit: by how much at most, and where
        for (label in Faces.LABELS) for (scale in ShellSettings.SCALES) for (style in ShellSettings.STYLES) {
            val text = StyledText(awt) { StyleTransform(face = Faces.byLabel(label), systemOnly = true, scale = scale,
                bold = when (style) { "bold" -> true; "default" -> null; else -> false }, italic = when (style) { "italic" -> true; "default" -> null; else -> false }).apply(it) }
            for (c in cells) {
                val over = text.measure(c.value, c.font) - c.room(text)
                if (over > (worst[c.value]?.first ?: 0)) worst[c.value] = over to "$over px over its ${c.room(text)} at $label ${ShellSettings.scaleLabel(scale)} $style${c.name?.let { " beside \"${it.first}\"" } ?: ""}"
            }
        }
        val (bracketed, others) = worst.entries.partition { "(" in it.key }
        println("${cells.size} cells, ${asked.map { it.value }.distinct().size} bracketed values; cut without brackets: ${others.map { "\"${it.key}\" ${it.value.second}" }}")
        assertEquals(emptyList(), bracketed.map { "\"${it.key}\" ${it.value.second}" }, "cut in their cell")
    }

    private companion object {
        /** A row's and the band's width: the content's less the rail, the same at every `Size`. */
        val ROW_W = Layout().content.w - Layout.RAIL_W
    }
}
