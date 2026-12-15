// The shell's typography: the styles and faces it draws with (Style.kt).
// Extensions of `Shell`, cut from Shell.kt by tools/move_functions.py: the state they read and write, the nested
// types and the companion stay in Shell.kt.
package wm.damage.core.shell

import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import wm.damage.core.comp.CanvasShift
import wm.damage.core.comp.Compositor
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.util.Log
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg
import wm.damage.core.shell.Shell.Companion.APP_SCROLL_ROW
import wm.damage.core.shell.Shell.Companion.MAX_WINDOW_PLANES

// ---------------------------------------------------- typography (Style.kt)
/** The per-app transform windows draw through — face/scale/style from
 *  Settings → <app>, over the global scale. */
internal fun Shell.appTransform(id: String): wm.damage.core.text.StyleTransform {
    val a = settings.appStyle(id)
    return wm.damage.core.text.StyleTransform(
        face = if (a.face == "default") null else wm.damage.core.text.Faces.byLabel(a.face),
        systemOnly = false,
        scale = if (a.scale == 0.0) settings.fontScale else a.scale,
        bold = when (a.style) { "bold" -> true; "regular", "italic" -> false; else -> null },
        italic = when (a.style) { "italic" -> true; "regular", "bold" -> false; else -> null },
    )
}

internal fun Shell.refreshStyles() {
    for (w in windows) w.styleTransform = { spec -> appTransform(w.id).apply(spec) }
}

/** Everything a window's layout depends on that a setting can change (the fields `restyle`
 *  compares in [applySettings], and the Cached text row: it picks the layout metric). */
internal fun Shell.styleKeyOf(s: ShellSettings): String =
    "${s.cachedText == "on"}|${s.fontScale}|${s.fontFace}|${s.fontStyle}|" +
        s.appStyles.entries.sortedBy { it.key }.joinToString(";") { "${it.key}:${it.value.face}:${it.value.scale}:${it.value.style}" }

/** Re-derive every layout and repaint whole: a typography change, or the layout metric's
 *  (the Cached text row, the contract the metric follows). Styles first (review §29): the
 *  list rhythm is measured through them, so a face or scale change re-derives the row pitch
 *  and the lens band in `syncLayout` — which re-lays out and repaints whole by itself when
 *  the height or the rhythm moved, and is a no-op otherwise, in which case the restyle
 *  repaints whole here. A settings change from the record can change typography AND height in one apply
 *  (R3s#6): the layout is re-derived BEFORE the full repaint. */
internal fun Shell.relayoutEverything() {
    refreshStyles()
    for (w in windows) w.onFontScaleChanged(effScale(w.id))
    if (!syncLayout()) {
        for (w in windows) w.onLayoutChanged()
        comp.composed.clear(0)
        composeFullSurface()
        comp.requestReseed("the font or the style changed")
    }
}

internal fun Shell.effScale(id: String): Double =
    settings.appStyle(id).scale.takeIf { it != 0.0 } ?: settings.fontScale

/** Content depth for the FOCUSED app (default 8 — in front of the
 *  global-depth chrome); Main and the bars stay on the global setting
 *  (Adam, 2026-08-31). */
internal fun Shell.appDepth(w: DamageWindow): Int = settings.appDepthOf(w.id)

internal fun Shell.styleRowsFor(id: String): List<HostSetting> = appStyleRows.getOrPut(id) {
    listOf(
        HostSetting("Font", { listOf("default") + wm.damage.core.text.Faces.LABELS },
            { settings.appStyle(id).face },
            { v -> applySettings(settings.withAppStyle(id) { it.copy(face = v) }) },
            optionFont = { opt -> wm.damage.core.text.Faces.byLabel(opt)
                ?.let { wm.damage.core.text.FontSpec(it, 18, raw = true) } }),
        HostSetting("Font size", { listOf("default") + fontSizeLabels.keys },
            { settings.appStyle(id).scale.takeIf { it != 0.0 }?.let { ShellSettings.scaleLabel(it) } ?: "default" },
            { v -> applySettings(settings.withAppStyle(id) {
                it.copy(scale = fontSizeLabels[v] ?: 0.0) }) },
            optionFont = { opt -> fontSizeLabels[opt]?.let {
                wm.damage.core.text.FontSpec(wm.damage.core.text.Face.SYSTEM,
                    maxOf(6, Math.round(18 * it).toInt()), raw = true) } }),
        HostSetting("Font style", { ShellSettings.STYLES },
            { settings.appStyle(id).style },
            { v -> applySettings(settings.withAppStyle(id) { it.copy(style = v) }) },
            optionFont = { opt -> wm.damage.core.text.FontSpec(
                wm.damage.core.text.Face.SYSTEM, 18,
                bold = opt == "bold", italic = opt == "italic", raw = true) }),
        // §3.1 (2026-09-06): "global" follows the Global row (the default);
        // a value moves only this app's content — the bars stay global
        HostSetting("Depth", { listOf("global") + ShellSettings.DEPTHS.map { "$it" } },
            { settings.appStyle(id).depth.let { if (it < 0) "global" else "$it" } },
            { v -> applySettings(settings.withAppStyle(id) {
                it.copy(depth = v.toIntOrNull() ?: ShellSettings.GLOBAL_DEPTH) }) }),
        // K1-2 stage 3c (the K1-2 spec §4; decisions BC O8, CV; MOTION.md §7: one Scroll effect per app, in its own
        // category): what this app's list plays on the glasses — "default" is `Animations`' choice, and where that is
        // Crush or Flip (Scramble and Matrix too below ladder stage 6) the row says what a window's list plays instead, as Main's row says its fallback. Shown only at
        // ladder stage 5 ([settingsApps]): below it no window list is bound, so the row would do nothing
        HostSetting(APP_SCROLL_ROW, { appScrollOptions() },
            { settings.appStyle(id).scrollEffect.let { v -> if (v == "default") appScrollDefault() else wm.damage.core.motion.ScrollEffect.byId(v)?.word ?: appScrollDefault() } },
            { v -> applySettings(settings.withAppStyle(id) { s ->
                s.copy(scrollEffect = wm.damage.core.motion.ScrollEffects.APP_EFFECTS.firstOrNull { it.word == v }?.id ?: "default") }) }),
    )
}

/** K1-2 stage 3c: the per-app `Scroll effect` row's name, its options (the "default" option first, then what a window's
 *  list plays itself) and its "default" option's words — "default", or "default (plays …)" where `Animations`' effect
 *  is not one of [wm.damage.core.motion.ScrollEffects.WINDOW_EFFECTS] and a window's list plays its fallback
 *  ([wm.damage.core.motion.ScrollEffects.playsFor]; decisions CV). */
private fun Shell.appScrollOptions(): List<String> = listOf(appScrollDefault()) +
    (if (windowRowsInForce()) wm.damage.core.motion.ScrollEffects.APP_EFFECTS else wm.damage.core.motion.ScrollEffects.WINDOW_EFFECTS).map { it.word }

/** C4 K4b: a window's list goes on text rows this session (§8.9): there it plays Scramble and Matrix too. */
internal fun Shell.windowRowsInForce() = ResidentRows.notInForce(transport.state.value, cachedText != null) == null

private fun Shell.appScrollDefault(): String {
    val g = wm.damage.core.motion.ScrollEffect.byId(settings.scrollEffect) ?: wm.damage.core.motion.ScrollEffect.DEFAULT
    val w = (if (windowRowsInForce()) wm.damage.core.motion.ScrollEffects.playsOnRows(g, wm.damage.core.motion.ListForm.STRIP_WINDOWS)!!
        else wm.damage.core.motion.ScrollEffects.playsFor(g, wm.damage.core.motion.ListForm.STRIP_WINDOWS, null)).words(g)
    return if (w.isEmpty()) "default" else "default ($w)"
}

/**
 * The one door every settings change goes through. [input] = an input on this device: with a [settingsSource] its
 * changed items go to the record as ops after the field is set (the first flush never waits); false = the record's
 * own change ([settingsFromRecord]), which sends nothing back. Either way the local copy is written.
 */
internal fun Shell.applySettings(s: ShellSettings, input: Boolean = true) {
    val old = settings
    val relayout = s.heightMode != settings.heightMode
    // any typography change — global face/scale/style or an app's —
    // re-derives every wrap and repaints whole (the §Type reversal)
    val restyle = s.fontScale != settings.fontScale || s.fontFace != settings.fontFace ||
        s.fontStyle != settings.fontStyle ||
        s.appStyles.any { (id, a) ->
            val o = settings.appStyle(id)
            a.face != o.face || a.scale != o.scale || a.style != o.style
        }
    val redepth = s.appStyles.any { (id, a) -> a.depth != settings.appStyle(id).depth }
    // §4.2's live preview, made real for Brightness (2026-08-31): every
    // step pushes the sid-0x09 write, so the panel changes as you scroll
    val rebright = s.brightness != settings.brightness || s.brightnessAuto != settings.brightnessAuto
    val reclock = s.silentClock != settings.silentClock
    val recache = s.cachedText != settings.cachedText
    val restage = s.pageStaging != settings.pageStaging
    val relink = s.linkPriority != settings.linkPriority
    val retaps = s.taps != settings.taps
    settings = s
    if (input) settingsSource?.let { src -> sendSettings(src, old, s) }
    if (retaps) { local.taps(s.taps); post(Msg.Pump) }     // build C2 (§6.7 Switching): the tap entry's SET or CLEAR only
    if (restage && s.pageStaging != "on") stagePagesClear("the Page staging row is off")     // AU.2: not Main's region
    if (rebright && s.brightnessAuto) pulseStopNow("Brightness becomes auto")     // C4 K5 (§8.9; D84 item 9): before the write below
    if (rebright) transport.setBrightness(s.brightnessAuto, s.brightness)
    if (relink) transport.setLinkPriority(s.linkPriority)
    if (recache) {
        // §73: the row decides the layout metric as well as the upload — set first, so the
        // re-derive below (every wrap, the chrome's measured cells) measures by the new one
        cachedText?.cacheMetric = s.cachedText == "on"
        clockWKey = null; statusWKey = null
        if (s.cachedText == "on") atlasEnable(rederive = false) else atlasDisable("the setting is off")
    }
    persistence.put("shell.settings", s.toJson())
    // the Cached text row moves every string's measure (§73), so it re-derives what a
    // typography change does: every wrap, the row pitch, the chrome's cells, a whole repaint
    if (restyle || (recache && cachedText != null)) {
        relayoutEverything()
        styleKeyAtLastStart = styleKeyOf(s)        // the windows are current with THIS key
        scheduleSave()
        return
    }
    // a global size change under a window that pins its own height changes
    // nothing visible — syncLayout says so and the cheap path runs instead
    if (mode == Mode.SILENT) {
        // the silent surface repaints only when ITS one element changed
        // (a silent-clock size from the record, §1.5) — paintAll clears the
        // whole panel, so the old box never lingers
        if (reclock) composeFullSurface()
    } else if (!relayout || !syncLayout()) {
        updatePlanes()
        if (redepth) composeFullSurface() else composeContent()
    }
    scheduleSave()
}

/** S1-5 S: one `set` per item [new] changes from [old], stamped with the input's time; each value kept until it
 *  comes back ([settingsEcho]). */
private fun Shell.sendSettings(src: wm.damage.core.app.WindowSource, old: ShellSettings, new: ShellSettings) {
    val at = src.now()
    for (d in SettingsCore.diff(old, new, at)) {
        settingsInflight.getOrPut(d.targets.single()) { ArrayDeque() }.addLast(d.result)
        src.act(d)
    }
}

/** S1-5 S (§4.2's (3)), on the loop: every record item that is not this shell's own write coming back and differs
 *  from what is shown is applied — the local copy written, no op sent back. Nothing until the source has heard
 *  Settings: the local copy shows meanwhile. */
internal fun Shell.settingsFromRecord() {
    val src = settingsSource ?: return
    if (!src.heard()) return
    val next = recordSettingsOver(settings, src.state())
    if (next == settings) return
    settingsFromRecordCount++
    Log.i("settings", "settings changed on the record")
    applySettings(next, input = false)
}

/** [shown] with every item of [st] that moved: absent or removed reads as the default; an echo of this shell's own
 *  write is skipped. */
internal fun Shell.recordSettingsOver(shown: ShellSettings, st: wm.damage.core.app.WindowState): ShellSettings {
    val cur = SettingsCore.encode(shown)
    val prefix = wm.damage.core.app.Record.prefix(SettingsCore.WINDOW)
    val names = LinkedHashSet(cur.keys)
    for (k in st.items.keys) if (k.startsWith(prefix)) names += k.removePrefix(prefix)
    val moved = HashMap<String, kotlinx.serialization.json.JsonElement?>()
    for (name in names) {
        if (!SettingsCore.known(name)) continue
        val v = SettingsCore.valueIn(st, name)
        if (v == null || settingsEcho(name, v)) continue
        if (v != (cur[name] ?: SettingsCore.defaultOf(name))) moved[name] = v
    }
    return SettingsCore.with(shown, moved)
}

/** True when [v] is this shell's own write of [name] coming back: it and every older write still in flight leave
 *  the list. */
private fun Shell.settingsEcho(name: String, v: kotlinx.serialization.json.JsonElement): Boolean {
    val q = settingsInflight[name] ?: return false
    val i = q.indexOf(v)
    if (i < 0) return false
    repeat(i + 1) { q.removeFirst() }
    if (q.isEmpty()) settingsInflight.remove(name)
    return true
}

/** Repaint chrome + content from scratch (mode changes, boot, relayout). */
internal fun Shell.composeFullSurface() {
    if (mode == Mode.EXCLUSIVE) { paintExclusiveFull(); return }
    if (mode == Mode.SILENT) {
        val c = wallClock()
        retire(Rect(0, 0, comp.width, comp.height))
        SilentMode.paintAll(comp.composed, layout, c.hh, c.mm, settings.silentClock, silentSmallPainter(c))
        comp.planes = emptyList()
        comp.damageAll()
        // 0.64 R1: the clear took a shown notice with it, and the pump repaints a box only while
        // it animates or after a lift — a shown one is neither, so it was gone from the glass
        // up to its 5 s early (a silent-clock size from the record, a restyle or the Cached text row
        // landing inside them). As every sibling of this arm does after its clear
        // ([enterSilent], [handleSilentTick], the quiet furl's end, [paintExclusiveFull]).
        if (notifications.active) { notifications.surface.invalidateUnder(); paintNotification() }
        return
    }
    retire(Rect(0, 0, comp.width, comp.height))      // the bars' cells and the content: all of it is painted again
    comp.composed.fillRect(Rect(0, 0, comp.width, comp.height), Level.BG)
    chrome.invalidate()
    chromeDirty = true
    composeContent()
}

/** Repaint the content area for the current mode + overlays. */
internal fun Shell.composeContent() {
    if (mode == Mode.EXCLUSIVE) { paintExclusiveFull(); return }
    if (mode == Mode.SILENT) return
    contentComposes++
    slides = emptyList()
    notifications.surface.invalidateUnder()   // the content beneath is repainting
    // while the wheel is open the backdrop belongs to the PREVIEWED entry
    // (§4.3) — an async repaint (an icon resolve, an invalidate) must not
    // swap it back to the current window under a settled preview
    // (review 2026-09-01 F7). Render-only, never an activation.
    paintContentOf(contentWindow())
    // P2F (the first review of P2, finding 1): no reader of the rows while the dim is in force — a dimmed row never
    // matches its staged copy, so every first menu over a bound list dropped its staging; the dismiss's compose reads
    // them undimmed, so a row changed under the menu is still found
    if (menu.dim == null) {
        if (mode == Mode.MAIN) mainList.mainBindKeys()             // build C2, stage DM2: a row whose key changed is re-staged
        else if (mode == Mode.WINDOW) windowList.composeCompare()  // K1-2 stage 3b: a window list's row drawing otherwise, likewise
    }
    if (switcher.open) paintSwitcherFrame()
    if (stack.noticeBeneath) paintNoticeBox()     // P3a: beneath the menu, painted (and dimmed) before it
    if (menu.open) {
        menu.invalidateUnder()        // recapture over the fresh content
        paintMenu()
    }
    if (keyboard.open) {
        keyboard.invalidateUnder()
        paintKeyboard()
    }
    updatePlanes()
    if (notifications.active && !stack.noticeBeneath) paintNoticeBox()
    chromeDirty = true
}

/** The window whose content [composeContent] paints — null for Main's rows. One definition for the compose and
 *  for [showsRequestOf], so the two cannot disagree. R4 item 4 (review 3A-2): while the wheel is open it is the
 *  window the area SHOWS ([previewPainted], set by [settlePreview] before its paint), not the cursor's — a notch
 *  moves the cursor at once, and a push from the window still shown was judged parked and dropped; a notch back
 *  inside the spin then met an unchanged key and the preview stayed stale until the wheel closed. */
internal fun Shell.contentWindow(): DamageWindow? =
    if (switcher.open && previewPainted != null) windows.firstOrNull { it.id == previewPainted }   // "@main": null
    else if (mode == Mode.WINDOW) current else null

/** P6 item 2 (the loop-cost sweep's LC-1): whether a render request from window [id] is for what the content
 *  area shows. Tmux at its session list asks on every status push (2.8 s from the PC), and the arm composed
 *  whatever was on screen for it — Now Playing recomposed and flushed about 1,550 times in four hours (APK
 *  0.63's journal), a running slide ended, an open menu repainted. `CLAUDE.md`: a live window may keep the link
 *  busy only while ACTIVE. True: no id; in EXCLUSIVE the current window; Main's rows (every window's summary);
 *  the window shown (the wheel's previewed entry while one is painted); Settings (it reads every window's
 *  `appSettings()` on each render). A parked window is composed whole when it is next focused. */
internal fun Shell.showsRequestOf(id: String?): Boolean {
    if (id == null) return true
    if (mode == Mode.EXCLUSIVE) return current?.id == id
    val shown = contentWindow() ?: return true
    return shown.id == id || shown === settingsWindow
}

/** Paint [w]'s (or Main's) content into the content area — used both for
 *  the live surface and for switcher preview (render, not activation). */
internal fun Shell.paintContentOf(w: DamageWindow?) {
    kit.resetRail()
    // one drop for the three content painters (a list, a document, a canvas each fill the
    // content first): a tap that opens a window, a menu or the keyboard paints the content
    // twice in its frame, and so does every commit handler that composes by itself
    retire(layout.content)
    if (w == null) {
        kit.paintList(comp.composed, layout, main.view(), resting = main.resting)
    } else when (val v = w.view()) {
        is WindowView.ListView -> kit.paintList(comp.composed, layout, v)
        is WindowView.DocView -> kit.paintDoc(comp.composed, layout, v)
        is WindowView.CanvasView -> { paintCanvasOf(v); return }   // a canvas maps itself before its move is read
    }
    dimAgain()
}

/** Stage P2: content painted again under an open menu (a compose, an invalidate, a canvas that moves by itself) is
 *  mapped through the dim's table at once, so the picture under the box stays dimmed and a canvas's move is read
 *  dimmed against dimmed; its strings' records are retired (their pixels changed). Nothing with no dim in force
 *  (every close drops the record, but a commit's for the box that follows it: `MenuSurface.dim`). */
private fun Shell.dimAgain() {
    val r = menu.dim ?: return
    retire(r)
    PopoverDim.apply(comp.composed, r)
}

/**
 * 🔴 A canvas repaint that TRANSLATED its content is transmitted as the
 * translation (`CLAUDE.md`'s endless-scroll rule: mode 8 { mode 9 rect-copy
 * + mode 3 fill }), not as the whole content area.
 *
 * A `CanvasView` owns its damage, and this arm used to be `paint();
 * damage(content)`. Every row moves in a scroll, so the truth diff
 * correctly found the whole area changed and shipped it: MEASURED, a tmux
 * scroll cost 7.4–10.8 KB, and 6–12 KB measures a **median 1193 ms** on the
 * glasses against 65 ms under 500 B (the production journal, isolated
 * flushes; ~6.9 KB/s on the wire). Lists and documents never paid it —
 * their slides have always declared the shift.
 *
 * Detected rather than declared by the window (`CanvasShift` says why), so
 * every canvas gets it: the tmux pane Adam scrolls, the same pane when the
 * terminal itself scrolls a line in, the Hold'em table, and whatever is
 * written next. The detector verifies the block byte for byte, and
 * `declareShift` replays the copy onto the per-lens shadows before the diff
 * runs — so the worst a wrong answer could do is cost bytes, and a verified
 * one cannot even do that.
 */
private fun Shell.paintCanvasOf(v: WindowView.CanvasView) {
    val r = layout.content
    applyCanvasFill()      // a split's second half still owed lands before this frame is read as "previous"
    val prev = canvasPrev?.takeIf { it.w == r.w && it.h == r.h }
        ?: Gray8(r.w, r.h).also { canvasPrev = it }
    prev.blit(comp.composed, r, 0, 0)
    retire(r)              // `applyCanvasFill` above may have painted this canvas a moment ago
    v.paint(comp.composed, r)
    dimAgain()
    comp.damage(r)
    // the floor is a block worth one copy op; below it the diff is cheaper
    // than the copy plus the repairs behind it
    val exposed = declareTranslation(prev, Rect(0, 0, r.w, r.h), r) ?: return
    // 0.64 R1: nothing splits while a surface floats on the content that the owed fill's run
    // cannot repaint. A canvas that moves by itself under an open menu, the keyboard or the
    // wheel (a lyric line, a terminal's output; the box in `prev` breaks the moved block, so
    // the exposed strip holds rows of the box) sent that strip blank, the surface captured the
    // blank rows as what it covers, and the fill then painted the whole canvas over the surface
    // with nothing to paint it again: a menu that takes input and is not on the glass. Under a
    // FURLING notice the fill left the box's snapshot standing (a furl is not lifted) and the
    // furl put the blank rows back over the fresh canvas. The strip lands whole instead, in the
    // flush that carries the surface.
    if (!surfaceFloats() && splitFills() && exposed.w * exposed.h >= Slide.SPLIT_FILL_PX) {
        // §40: copy first, fill second. The strip goes out BLANK with the
        // translation (a uniform run, a few bytes — the glass moves ~70 ms
        // after the notch) and its content one message on. A tmux history
        // notch measured 352–645 ms to its first visible change as one
        // 2.4–4.3 KB flush.
        retire(exposed)    // the canvas has just drawn the strip's strings; they are not on the blank that ships
        comp.composed.fillRect(exposed.x, exposed.y, exposed.w, exposed.h, Level.BG)
        canvasFillOwed = true
        post(Msg.Run {
            if (!canvasFillOwed) return@Run                      // a later paint of the canvas landed it
            if (surfaceFloats()) {
                // a surface opened, or a furl began, off a message queued ahead of this one: the
                // content, then whatever floats on it, each with a fresh capture. Not from
                // inside `applyCanvasFill` — `paintCanvasOf` calls that from a compose. The
                // flag is cleared first, so the compose finds the block where it already is
                // (no second move against the half-drawn frame) and starts no second split.
                canvasFillOwed = false
                composeContent()
            } else {
                liftNotificationBox()
                applyCanvasFill()
            }
        })
    }
}

/** A surface floats on the content that a bare repaint of the content would paint over and
 *  nothing would paint again: a menu, the keyboard, the wheel, or a notice mid-furl (a shown or
 *  unfurling notice is lifted and repainted by the pump; a furl owns its snapshot strip by
 *  strip). Read on the loop, once per decision. */
internal fun Shell.surfaceFloats(): Boolean = stack.open || notifications.furlingOut

/** The `Slide fill` row's answer for the next strip (§41.9): split only
 *  while the cache is not serving — a cached strip is ~200 B of draws
 *  and rides the translation's flush; a pixel strip is 1–4 KB and the
 *  glass would wait for it. */
internal fun Shell.splitFills(): Boolean = when (settings.slideFill) {
    "split" -> true
    "whole" -> false
    else -> !cachedTextActive
}

/** Land the owed canvas content: the focused canvas repaints (its memo
 *  makes an unchanged frame cheap) and the whole content is damaged —
 *  the diff finds the strip, and anything else the window changed since,
 *  so belief never runs ahead of the shadow. */
private fun Shell.applyCanvasFill() {
    if (!canvasFillOwed) return
    canvasFillOwed = false
    if (mode != Mode.WINDOW) return                          // the surface moved on and painted itself
    val cv = focusedView() as? WindowView.CanvasView ?: return
    retire(layout.content)     // the paint that left the strip owed may be in this frame still
    cv.paint(comp.composed, layout.content)
    comp.damage(layout.content)
}

/**
 * Declare the translation between [prev] (read at [was]) and the freshly
 * repainted `composed` (read at [now]), when this repaint was one, and
 * return the strip it EXPOSED (§40), or null when the repaint was not a
 * translation.
 *
 * The floor is a block worth one copy op — below it the diff is cheaper
 * than the copy plus the repairs behind it.
 */
internal fun Shell.declareTranslation(prev: Gray8, was: Rect, now: Rect): Rect? {
    val (src, dst) = CanvasShift.detect(prev, was, comp.composed, now, minRun = maxOf(32, now.h / 8))
        ?: return null
    comp.declareShift(src, dst, movePending = false)
    // the strip the block does not cover — the larger one when it sits
    // mid-region; the rest is diffed as before
    val top = if (dst.y > now.y) Rect(now.x, now.y, now.w, dst.y - now.y) else null
    val bottom = if (dst.bottom < now.bottom) Rect(now.x, dst.bottom, now.w, now.bottom - dst.bottom) else null
    return listOfNotNull(top, bottom).maxByOrNull { it.h }
}

internal fun Shell.updatePlanes() {
    val d = settings.depth
    val planes = ArrayList<Compositor.PlaneRegion>()
    noticePlane = null
    // content: the FOCUSED app's own depth when it set one, else the
    // Global row; Main is always the Global row
    val contentD = contentDepth()
    if ((d != 0 || contentD != 0) && !quiet) {
        // §3.1 revised 2026-09-06 (Adam, on glass): the Global `Depth`
        // moves EVERYTHING — both bars with their dividers, Main, and every
        // app's content unless the app's own row says otherwise — and the
        // selection bar (the lens) sits ONE notch nearer than the plane it
        // selects on, never nearer than the screen plane. Before, the bars
        // rode one step behind content capped at 16 and app content parked
        // at 8 whatever the row said, so 8/12/16 moved only the bars and 16
        // changed nothing at all. Both bands carry bar + divider as one
        // region; a plane at 0 is the remainder and needs no region.
        if (d != 0) {
            planes.add(Compositor.PlaneRegion(
                Rect(layout.topBar.x, layout.topBar.y, layout.topBar.w,
                    Layout.TOP_H + Layout.DIV_H), d))
            planes.add(Compositor.PlaneRegion(
                Rect(layout.statusBar.x, layout.bottomDivider.y, layout.statusBar.w,
                    Layout.DIV_H + Layout.STATUS_H), d))
        }
        if (contentD != 0) planes.add(Compositor.PlaneRegion(layout.content, contentD))
        // The wheel owns the depth story while it is open (§4.3, corrected
        // 2026-08-31): the window behind it is a PREVIEW, so its lens row
        // is not the focus — and this full-content-width band runs
        // through the wheel's rows, which dragged the whole width forward,
        // background included (Adam's report).
        val lensD = maxOf(0, contentD - 4)
        if (lensD != contentD && !stack.open && focusedView() is WindowView.ListView) {
            planes.add(Compositor.PlaneRegion(layout.lens, lensD))      // the selection, one notch nearer
        }
        // a window's own depth regions (HOLDEM.md §9.2: the hole cards
        // come forward). Validated here, not trusted: an unaligned or
        // escaping box is rejected by the firmware in SILENCE
        if (mode == Mode.WINDOW && !stack.open) {
            current?.let { w ->
                val want = w.contentPlanes(layout.content)
                if (want.size > MAX_WINDOW_PLANES && badPlaneSaid.add("${w.id}#${want.size}")) {
                    Log.e("shell", "window ${w.id} asked for ${want.size} depth regions; " +
                        "the budget is $MAX_WINDOW_PLANES — the rest are dropped")
                }
                for ((r, plane) in want.take(MAX_WINDOW_PLANES)) {
                    val errs = wm.damage.core.geom.Geometry.checkRect(r, "${w.id} depth region")
                    if (errs.isNotEmpty() || !layout.content.contains(r)) {
                        // LOUD, but not once per frame: updatePlanes runs on
                        // every compose, and an unbounded repeat of the same
                        // line is its own failure mode (review pass 3)
                        if (badPlaneSaid.add("${w.id}@$r")) {
                            Log.e("shell", "window ${w.id} asked for an illegal depth region $r " +
                                "(content ${layout.content}): ${errs.joinToString("; ")}")
                        }
                        continue
                    }
                    planes.add(Compositor.PlaneRegion(r, ((plane / 4).coerceIn(0, 4)) * 4))
                }
            }
        }
        val n = notifications.current
        val beneath = stack.noticeBeneath
        // P3a (D54 items 3 and 6, `POPOVER.md` §3.4): a box beneath the menu recedes one step behind the menu's plane 0
        // — never behind the content — and its region goes first: the menu's, after it, wins where the two overlap
        if (n != null && beneath) planes.add(Compositor.PlaneRegion(notifications.surface.fullRect(n, layout, silent = false),
            minOf(menuPlane(contentD) + PopoverStack.STEP, contentD)).also { noticePlane = it })     // POP P6cF: behind a card's own plane
        if (menu.open) {
            // the menu owns the depth story while open (the §4.3 wheel
            // lesson applied): its box is the only plane-0 region
            menu.rect(layout)?.let { planes.add(Compositor.PlaneRegion(it, menuPlane(contentD))) }     // POP P6c: a card from Claude, its Depth
        }
        if (keyboard.open) {
            // the keyboard owns the depth story while open (§4.8): plane 0
            keyboard.rect(layout)?.let { planes.add(Compositor.PlaneRegion(it, 0)) }
        }
        // the panel with the neighbours at content depth, the centre band forward (C3 DW-0: at stage 5 the panel's
        // margins and the band as painted, `Switcher.planes`)
        if (switcher.open) planes.addAll(switcher.planes(layout, d, switcherMargin()))
        if (n != null && !beneath) {
            val box = notifications.surface.fullRect(n, layout, silent = false)
            val plane = when {
                n.emergency && notifications.focused -> -4               // crossed: plane +1
                notifications.focused -> 0
                else -> d                                                // arrives with content
            }
            planes.add(Compositor.PlaneRegion(box, plane).also { noticePlane = it })
        }
    }
    comp.planes = planes   // a changed map re-renders + seam-cleans itself
}
