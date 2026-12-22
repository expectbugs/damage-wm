package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.transport.LocalInputWords
import wm.damage.core.shell.SettingsWindow
import wm.damage.core.shell.ShellSettings

/** Build C2, decisions AF.0: the `Taps` and `Local input` rows are shown only on a build that reports DamageCaps bit 10 —
 *  on any other firmware they would be rows that do nothing. */
class SettingsLocalRowsTest {
    @Test
    fun theLocalInputRowsShowOnlyOnABit10Build_AF0() {
        fun rows(bit10: Boolean) = SettingsWindow(FakeText(), { ShellSettings() }, {}, bindBuild = { bit10 }).globalRowNamesForTest()
        assertTrue(rows(false).none { it == "Taps" || it == "Local input" }, "no bit 10: ${rows(false)}")
        assertTrue(rows(true).containsAll(listOf("Taps", "Local input")), "bit 10: ${rows(true)}")
    }

    /** Build ANIM (AV): the `Animations` category, shown on a bit-10 build only, holds `Scroll length` and `Frames`; the
     *  `Frames` row says the motion in force; the rows step along their ladders. */
    @Test
    fun theAnimationsCategoryShowsOnlyOnABit10Build_ANIM() {
        var st = ShellSettings()
        fun w(bit10: Boolean) = SettingsWindow(FakeText(), { st }, { st = it }, bindBuild = { bit10 }, motionHint = { "10 × 45 ms" })
        assertTrue("Animations" !in w(false).categoryNamesForTest(), "no bit 10: ${w(false).categoryNamesForTest()}")
        assertTrue("Animations" in w(true).categoryNamesForTest(), "bit 10: ${w(true).categoryNamesForTest()}")
        // C3 AS: below stage 5 the page is the Scroll tier's row and the Popups tier's (`MOTION.md` §7's order), each
        // saying what is set inside
        assertEquals(listOf("Scroll" to "Depth", "Popups" to "Unfurl"), w(true).rowsForTest("Animations"))
        // the Scroll tier's rows (K1-1; C3 X2T: "(default)" on `Scroll frames` too), then the notice box's (K1-4a: the
        // Popups tier); every row says "(default)" at its default (decisions AM (3), BW (3))
        assertEquals(listOf("Scroll effect" to "Depth (default)", "Scroll length" to "300 ms (default)", "Scroll frames" to "default (10 × 45 ms)",
            "Trails" to "off (default)"),
            w(true).rowsForTest("Animations", "Scroll"))
        assertEquals(listOf("Popup length" to "300 ms (default)", "Popup frames" to "auto (default)", "Popup · Unfurl" to "on (default)",
                "Popup · Fade" to "off (default)", "Popup · Slide" to "off (default)"),
            w(true).rowsForTest("Animations", "Popups"))
        // off its default a Popup row says no default
        st = st.copy(popupFrames = 6, popupUnfurl = false, popupFade = true)
        assertEquals(listOf("Popup frames" to "6", "Popup · Unfurl" to "off", "Popup · Fade" to "on", "Popup · Slide" to "off (default)"),
            w(true).rowsForTest("Animations", "Popups").filter { it.first in setOf("Popup frames", "Popup · Unfurl", "Popup · Fade", "Popup · Slide") })
    }

    /** C3 AS (his word, 2026-11-21: "a sub menu for each tier, rather than dozens of options in one enormous list"): at
     *  stage 5 the `Animations` page is one row per tier, saying what is set inside (the Scroll effect; for a checkbox
     *  tier the one effect checked, how many are, or None); a tap opens the tier's rows as one more list level, the
     *  cursor on its first row and the title naming the tier; Back leaves the adjust level, then the sub menu with the
     *  cursor on the tier's row, then the category; a saved state comes back in the sub menu, and a tier no longer on the
     *  page (stage 5 no longer in force) drops back to the page. */
    @Test
    fun theAnimationsPageOpensOneSubMenuPerTier_AS() {
        var st = ShellSettings()
        var stage5 = true
        fun w() = SettingsWindow(FakeText(), { st }, { st = it }, bindBuild = { true }, effectsInForce = { stage5 })
        assertEquals(listOf("Scroll" to "Depth", "Select" to "Depth", "Close / Back" to "Depth", "Lock Screen" to "Fade", "Popups" to "Unfurl",
            "Switcher" to "Drum (default)"), w().rowsForTest("Animations"))
        st = st.copy(scrollEffect = "none", popupUnfurl = false, popupFade = true, popupSlide = true)
            .withTier(wm.damage.core.motion.Transitions.Tier.SELECT, effects = listOf("depth", "warp", "fall"))
            .withTier(wm.damage.core.motion.Transitions.Tier.LOCK, effects = emptyList())
        assertEquals(listOf("Scroll" to "None", "Select" to "3 on", "Close / Back" to "Depth", "Lock Screen" to "None", "Popups" to "2 on",
            "Switcher" to "Drum (default)"), w().rowsForTest("Animations"))
        st = ShellSettings()
        val win = w()
        fun list() = win.view() as wm.damage.core.shell.WindowView.ListView
        assertTrue(win.open("cat:Animations"))
        assertEquals(Triple("animations", 2, 6), Triple(win.title(), win.levelDepth(), list().rowCount()))
        list().model.cursor = 2; list().onCommit(2)                                   // Close / Back
        assertEquals(Triple("animations · close / back", 3, 3), Triple(win.title(), win.levelDepth(), win.listLevel()))
        assertEquals(0 to 12, list().model.cursor to list().rowCount(), "the cursor at rest on the sub menu's first of twelve rows (A1: The Batman, CRT)")
        list().onCommit(0)                                                            // Close / Back length: adjust
        assertEquals(Triple(true, 4, 3), Triple(win.isAdjusting, win.levelDepth(), win.listLevel()))
        assertTrue(win.onScrollAdjust(1)); assertEquals(600, st.backLength, "the row steps its ladder as before")
        assertTrue(win.back()); assertEquals(450, st.backLength, "double tap reverts"); assertEquals("animations · close / back", win.title())
        val saved = win.saveState()
        assertTrue(win.back())
        assertEquals(Triple("animations", 2, 2), Triple(win.title(), win.levelDepth(), list().model.cursor), "back on the page, the cursor on the tier's row")
        val back = w(); back.restoreState(saved); back.view()
        assertEquals("animations · close / back", back.title(), "a saved state comes back in the sub menu")
        stage5 = false; back.view()
        assertEquals("animations" to 2, back.title() to back.levelDepth(), "the tier gone from the page takes its sub menu with it")
        assertTrue(win.back()); assertEquals("" to 1, win.title() to win.levelDepth())
        // the lead's read: inside a sub menu a row is drawn without its tier's name (Popups': "Popup"); its name stays
        val drawn = ArrayList<String>()
        val rec = object : wm.damage.core.text.TextRasterizer {
            override fun measure(text: String, font: wm.damage.core.text.FontSpec) = text.length * 8
            override fun metrics(font: wm.damage.core.text.FontSpec) = wm.damage.core.text.FontMetrics(12, 4, 16)
            override fun draw(surface: wm.damage.core.gfx.Gray8, x: Int, y: Int, text: String, font: wm.damage.core.text.FontSpec, level: Int) { drawn += text }
            override fun covers(text: String, font: wm.damage.core.text.FontSpec) = true
        }
        stage5 = true
        val rw = SettingsWindow(rec, { st }, { st = it }, bindBuild = { true }, effectsInForce = { stage5 })
        fun names(tier: Int): List<String> {
            assertTrue(rw.open("cat:Animations"))
            if (tier >= 0) (rw.view() as wm.damage.core.shell.WindowView.ListView).onCommit(tier)
            val v = rw.view() as wm.damage.core.shell.WindowView.ListView
            val r = wm.damage.core.geom.Rect(0, 0, 640, 40)
            return (0 until v.rowCount()).map { i -> drawn.clear(); v.paintRow(wm.damage.core.gfx.Gray8(640, 40), i, r, false); drawn.first() }
        }
        assertEquals(listOf("Scroll", "Select", "Close / Back", "Lock Screen", "Popups", "Switcher"), names(-1), "the page: the tiers' names, then its own row (C3 DW-1b-2)")
        assertEquals(listOf("Effect", "Length", "Frames", "Trails"), names(0))
        assertEquals(listOf("Length", "Frames", "Depth", "Warp", "Flip", "Fall", "Glitch", "Encode", "Matrix", "Explode", "The Batman", "CRT"), names(2), "Close / Back (A1: The Batman, CRT at the end)")
        assertEquals(listOf("Length", "Frames", "Fade", "Build", "Matrix", "Encode", "Glitch", "Explode", "The Batman", "CRT"), names(3), "Lock Screen (A1: The Batman, CRT at the end)")
        assertEquals(listOf("Length", "Frames", "Unfurl", "Fade", "Slide"), names(4), "Popups")
        drawn.clear(); (rw.view() as wm.damage.core.shell.WindowView.ListView).paintLens(wm.damage.core.gfx.Gray8(640, 64), wm.damage.core.geom.Rect(0, 0, 640, 64), 2)
        assertEquals(listOf("Unfurl", "on (default)", "tap to adjust"), drawn, "the lens draws the same name, the hint as before")
        assertEquals("Popup · Unfurl", rw.rowsForTest("Animations", "Popups")[2].first, "the row's name stays")
    }

    /** K1-1: `Scroll effect` cycles None · Depth · Slide · Fall (Depth the default); an older record reads Depth, a value
     *  no effect has reads Depth, and the key round-trips. C3 DM-1: Flip and Crush in the order his plan gives (Depth,
     *  Slide, Flip, Fall, …, Crush; None first, as K1-1 put it). C3 DM-2a: Matrix after Crush. C3 DM-2b: Scramble between
     *  them (his plan's order: Crush · Scramble · Matrix). */
    @Test
    fun theScrollEffectRowCyclesTheFourEffects_K11() {
        assertEquals(listOf("none", "depth", "slide", "flip", "fall", "crush", "scramble", "matrix"), ShellSettings.SCROLL_EFFECTS)
        assertEquals("depth", ShellSettings().scrollEffect)
        assertEquals("depth", ShellSettings.fromJson(kotlinx.serialization.json.buildJsonObject { put("taps", kotlinx.serialization.json.JsonPrimitive("report")) }).scrollEffect)
        assertEquals("depth", ShellSettings.fromJson(kotlinx.serialization.json.buildJsonObject { put("scrollEffect", kotlinx.serialization.json.JsonPrimitive("glitch")) }).scrollEffect)
        assertEquals("fall", ShellSettings.fromJson(ShellSettings().copy(scrollEffect = "fall").toJson()).scrollEffect)
        assertTrue("scrollEffect" !in ShellSettings().toJson(), "a default is not written")
        var st = ShellSettings()
        val w = SettingsWindow(FakeText(), { st }, { st = it }, bindBuild = { true })
        val seen = ArrayList<String>()
        repeat(8) { seen += w.rowsForTest("Animations", "Scroll").first().second; st = st.copy(scrollEffect = ShellSettings.SCROLL_EFFECTS[(ShellSettings.SCROLL_EFFECTS.indexOf(st.scrollEffect) + 1) % 8]) }
        assertEquals(listOf("Depth (default)", "Slide", "Flip", "Fall", "Crush", "Scramble", "Matrix", "None"), seen)
        assertEquals("scramble", ShellSettings.fromJson(ShellSettings().copy(scrollEffect = "scramble").toJson()).scrollEffect, "Scramble round-trips")
        assertEquals("matrix", ShellSettings.fromJson(ShellSettings().copy(scrollEffect = "matrix").toJson()).scrollEffect, "Matrix round-trips")
        assertEquals("crush", ShellSettings.fromJson(ShellSettings().copy(scrollEffect = "crush").toJson()).scrollEffect, "Crush round-trips")
    }

    /** C3 DM-1 (D3): the row keeps his choice and says what plays when it is not its own program — the shell's words
     *  ([SettingsWindow]'s `scrollPlays`): Crush below stage 5 "as Slide", Flip there "height turn"; nothing
     *  added when the effect plays itself. The words fit the row (lint SYM002 and the row's own width check). */
    @Test
    fun theScrollEffectRowSaysWhatPlays_DM1() {
        var st = ShellSettings().copy(scrollEffect = "crush")
        var plays = "as Slide"
        val w = SettingsWindow(FakeText(), { st }, { st = it }, bindBuild = { true }, scrollPlays = { plays })
        assertEquals("Scroll effect" to "Crush (as Slide)", w.rowsForTest("Animations", "Scroll").first())
        st = st.copy(scrollEffect = "flip"); plays = wm.damage.core.motion.ScrollEffects.playsAt(wm.damage.core.motion.ScrollEffect.FLIP, false).words(wm.damage.core.motion.ScrollEffect.FLIP)
        assertEquals("Scroll effect" to "Flip (height turn)", w.rowsForTest("Animations", "Scroll").first())
        plays = wm.damage.core.motion.ScrollEffects.playsAt(wm.damage.core.motion.ScrollEffect.FLIP, true).words(wm.damage.core.motion.ScrollEffect.FLIP)
        assertEquals("Scroll effect" to "Flip", w.rowsForTest("Animations", "Scroll").first(), "at stage 5 Flip plays itself")
        st = st.copy(scrollEffect = "crush"); plays = wm.damage.core.motion.ScrollEffects.playsAt(wm.damage.core.motion.ScrollEffect.CRUSH, false).words(wm.damage.core.motion.ScrollEffect.CRUSH)
        assertEquals("Scroll effect" to "Crush (as Slide)", w.rowsForTest("Animations", "Scroll").first(), "the words from what plays below stage 5")
        // C3 DM-2a: Matrix below stage 5 plays Depth, said; at stage 5 itself
        st = st.copy(scrollEffect = "matrix"); plays = wm.damage.core.motion.ScrollEffects.playsAt(wm.damage.core.motion.ScrollEffect.MATRIX, false).words(wm.damage.core.motion.ScrollEffect.MATRIX)
        assertEquals("Scroll effect" to "Matrix (as Depth)", w.rowsForTest("Animations", "Scroll").first(), "Matrix below stage 5")
        plays = wm.damage.core.motion.ScrollEffects.playsAt(wm.damage.core.motion.ScrollEffect.MATRIX, true).words(wm.damage.core.motion.ScrollEffect.MATRIX)
        assertEquals("Scroll effect" to "Matrix", w.rowsForTest("Animations", "Scroll").first(), "at stage 5 Matrix plays itself")
        // C3 DM-2b: Scramble the same
        st = st.copy(scrollEffect = "scramble"); plays = wm.damage.core.motion.ScrollEffects.playsAt(wm.damage.core.motion.ScrollEffect.SCRAMBLE, false).words(wm.damage.core.motion.ScrollEffect.SCRAMBLE)
        assertEquals("Scroll effect" to "Scramble (as Depth)", w.rowsForTest("Animations", "Scroll").first(), "Scramble below stage 5")
        plays = wm.damage.core.motion.ScrollEffects.playsAt(wm.damage.core.motion.ScrollEffect.SCRAMBLE, true).words(wm.damage.core.motion.ScrollEffect.SCRAMBLE)
        assertEquals("Scroll effect" to "Scramble", w.rowsForTest("Animations", "Scroll").first(), "at stage 5 Scramble plays itself")
    }

    /** An older record without the keys reads the defaults (300 ms since decisions AZ.7, Auto); a value off the ladder clamps
     *  onto it. */
    @Test
    fun anOlderRecordReadsTheDefaults_ANIM() {
        val old = kotlinx.serialization.json.buildJsonObject { put("taps", kotlinx.serialization.json.JsonPrimitive("report")) }
        val s = ShellSettings.fromJson(old)
        assertEquals(300 to 0, s.scrollLength to s.frames)
        val odd = ShellSettings.fromJson(kotlinx.serialization.json.buildJsonObject {
            put("scrollLength", kotlinx.serialization.json.JsonPrimitive(500)); put("frames", kotlinx.serialization.json.JsonPrimitive(7)) })
        assertEquals(450 to 0, odd.scrollLength to odd.frames, "500 ms to the nearest rung, 7 frames back to Auto")
        val round = ShellSettings.fromJson(ShellSettings().copy(scrollLength = 800, frames = 12).toJson())
        assertEquals(800 to 12, round.scrollLength to round.frames, "the keys round-trip")
    }
    /** Decisions AZ.7 (his word: "I like 300ms… the perfect length"): `Scroll length` is 300 ms by default — the setting, the
     *  staging's default motion and so, at 352, T 6 at P 46; a record that saved 450 when it was the default (the key left
     *  out) reads 300. */
    @Test
    fun theDefaultScrollLengthIs300_AZ7() {
        assertEquals(300, ShellSettings().scrollLength)
        assertEquals(wm.damage.core.shell.ListStaging.ScrollMotion(300, 0), wm.damage.core.shell.ListStaging.ScrollMotion.DEFAULT)
        assertTrue("scrollLength" !in ShellSettings().toJson(), "a default is not written, so an older record's omitted key reads the new default")
        val rig = wm.damage.core.shell.MainLocalCheck.MainRig(wm.damage.core.motion.BoxFace, 352, wm.damage.core.shell.MainLocalCheck.sampleRows())
        val ms = rig.staging(wm.damage.core.wire.CfwModes.CACHE2_MAX, wm.damage.core.wire.CfwModes.mainRegion(wm.damage.core.wire.CfwModes.CACHE2_MAX, true),
            wm.damage.core.shell.ListStaging.ScrollMotion(ShellSettings().scrollLength, ShellSettings().frames))
        assertEquals(46 to 6, ms.period to ms.t, "the default at 352")
    }

    /** `Local input`'s row: its state's own words in the cell, why on the line under it; `Taps` above says only that it has no effect. A tap
     *  re-arms while it is held back, and is no action otherwise. */
    @Test
    fun theLocalInputRowSaysItsStateAndWhyOnTheLineUnderIt() {
        val held = LocalInputWords.held(LocalInputWords.lens(true, "15:00") + " (what was seen)", 3, "local input")
        assertEquals("held: stage 3 armed · until tomorrow: lens reset? 15:00 · local input held — a lens may have restarted at 15:00 (what was seen)", held)
        assertEquals("until tomorrow: lens reset 15:00", LocalInputWords.why(LocalInputWords.held(LocalInputWords.lens(false, "15:00") + " (what was seen)", 2, "effects")))
        for ((words, value, line) in listOf(Triple("", "no session", "state only"), Triple(LocalInputWords.ON, "on", "state only"), Triple(LocalInputWords.off(3), "off: stage 3", "state only"),
            Triple(LocalInputWords.offCache(64), "off: cache 64 KiB", "DRAW2 needs more: a later start asks again"), Triple(held, "held: stage 3 armed", "until tomorrow: lens reset? 15:00 · tap re-arms"))) {
            var rearmed = 0
            val w = SettingsWindow(FakeText(), { ShellSettings() }, {}, localInput = { words }, localRearm = { rearmed++ }, bindBuild = { true })
            val rows = w.rowsForTest("Global")
            assertEquals(value to line, rows.first { it.first == "Local input" }.second to w.hintForTest("Local input"))
            assertEquals(if (words == LocalInputWords.ON) "report (default)" else "report (no effect)", rows.first { it.first == "Taps" }.second)
            assertTrue(w.open("cat:Global"))
            (w.view() as wm.damage.core.shell.WindowView.ListView).onCommit(rows.indexOfFirst { it.first == "Local input" })
            assertEquals(if (words == held) 1 else 0, rearmed, "a tap at \"$value\"")
        }
    }

    /** C4 K5 (`FIRMWARE.md` §8.9; decisions D84 item 8): the Global row `Pulse`, shown only on a build that reports DamageCaps
     *  bit 13 — Off by default, then each sign at its two depths, one notch each, stopping at the ends; whenever it is on
     *  and nothing is sent the line under it says why (`ScrollEffectRowFitTest` holds the fit). */
    @Test
    fun thePulseRowShowsOnABit13BuildAndSaysWhy_D84_8() {
        var st = ShellSettings()
        var why = ""
        fun w(bit13: Boolean) = SettingsWindow(FakeText(), { st }, { st = it }, bindBuild = { true }, pulseBuild = { bit13 }, pulseWhy = { why })
        assertTrue("Pulse" !in w(false).globalRowNamesForTest(), "no bit 13: no row")
        val win = w(true)
        fun row() = win.rowsForTest("Global").first { it.first == "Pulse" }.second
        assertEquals(wm.damage.core.shell.PulseLook.OFF, st.pulse, "off by default")
        assertEquals("Off (default)", row())
        val seen = wm.damage.core.shell.PulseLook.entries.map { st = st.copy(pulse = it); row() }
        assertEquals(listOf("Off (default)", "Swell 10 %", "Swell 20 %", "Dip 10 %", "Dip 20 %"), seen)
        assertEquals(listOf(0, 10, 20, -10, -20), wm.damage.core.shell.PulseLook.entries.map { it.depth })
        for (reason in wm.damage.core.shell.PulseChain.WORDS) for (look in wm.damage.core.shell.PulseLook.entries.drop(1)) {
            st = st.copy(pulse = look); why = reason
            assertEquals("${look.word} (idle)" to "tap to adjust · $reason", row() to win.hintForTest("Pulse"))
        }
        st = st.copy(pulse = wm.damage.core.shell.PulseLook.OFF)
        assertEquals("Off (default)" to "tap to adjust", row() to win.hintForTest("Pulse"), "off: no reason")
        // an older record reads Off; a newer one's value comes back
        assertEquals(wm.damage.core.shell.PulseLook.OFF, ShellSettings.fromJson(null).pulse)
        st = st.copy(pulse = wm.damage.core.shell.PulseLook.DIP20)
        assertEquals(st.pulse, ShellSettings.fromJson(st.toJson()).pulse)
    }
}
