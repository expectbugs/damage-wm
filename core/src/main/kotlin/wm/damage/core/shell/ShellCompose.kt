// The shell's layout from the settings, and the host's scroll slides.
// Extensions of `Shell`, cut from Shell.kt by tools/move_functions.py: the state they read and write, the nested
// types and the companion stay in Shell.kt.
package wm.damage.core.shell

import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg
import wm.damage.core.shell.Shell.Companion.LENS_SLACK
import wm.damage.core.shell.Shell.Companion.ROW_FACE_PX
import wm.damage.core.shell.Shell.Companion.ROW_TEXT_Y

// ------------------------------------------------------------------ compose
// Always TOP-aligned since 2026-08-31 (Adam: the top is always visible;
// the bottom is what occlusion takes) — the vertical-position setting is
// retired and every reduced band sits at the top of the panel.
internal fun Shell.layoutFor(s: ShellSettings): Layout {
    val (rowH, lensH) = listRhythm(chromeText)          // Main is what boots
    val base = Layout(rowH = rowH, lensH = lensH, clockW = clockCellW(), statusW = statusCellW())
    return if (s.heightMode >= Geometry.PANEL_H) base
    else base.withHeightMode(s.heightMode, wm.damage.core.geom.VPos.TOP)
}

/** §2 per-app height (archive/REFINEMENT.md, 2026-08-31): the layout the shell
 *  should be in RIGHT NOW — the focused window's preferred height when it
 *  declares one, else the global Size setting. */
internal fun Shell.effectiveLayout(): Layout = layoutOf(if (mode == Mode.WINDOW || mode == Mode.EXCLUSIVE) current else null)

internal fun Shell.layoutOf(focused: DamageWindow?): Layout {
    val h = focused?.preferredHeight ?: settings.heightMode
    // the list rhythm follows the face ON SCREEN: the focused window's
    // per-app transform, or the chrome transform under Main (review §29)
    val (rowH, lensH) = listRhythm(focused?.let { w ->
        wm.damage.core.text.StyledText(text) { appTransform(w.id).apply(it) }
    } ?: chromeText)
    val base = Layout(rowH = rowH, lensH = lensH, clockW = clockCellW(), statusW = statusCellW())
    return if (h >= Geometry.PANEL_H) base
    else base.withHeightMode(h, wm.damage.core.geom.VPos.TOP)
}

/**
 * The list row pitch and lens band for a rasterizer view (review §29).
 *
 * A rect a paint returns is a promise, and the design's 32 px row held
 * exactly Clear Sans 18's 27 px of ink under the rows' 5 px offset — one
 * step up the ladder (32 px at 115 %) and the row directly above the lens
 * lost its descenders: the rows above are painted first and the lens
 * band then clears itself over them. The row grows with the MEASURED ink
 * of the row face (regular and bold, whichever inks taller) and the lens
 * with two of them; the design numbers are the floors, so 100 % is
 * pixel-identical. Windows place their lens lines from the same ink
 * (`Draw.lineBelow`), never at a constant.
 */
private fun Shell.listRhythm(tx: TextRasterizer): Pair<Int, Int> {
    val ink = maxOf(
        tx.metrics(FontSpec(Face.SYSTEM, ROW_FACE_PX)).let { it.ascent + it.descent },
        tx.metrics(FontSpec(Face.SYSTEM, ROW_FACE_PX, bold = true)).let { it.ascent + it.descent })
    val rowH = maxOf(Layout.ROW_H, (ROW_TEXT_Y + ink + 1) / 2 * 2)
    val lensH = maxOf(Layout.LENS_H, (2 * ink + LENS_SLACK + 1) / 2 * 2)
    return rowH to lensH
}

/** Swap to [effectiveLayout] if it differs: the full §4.2 size-change
 *  path (re-wrap, resurface, keyframe). Called on every focus commit and
 *  on Invalidate; cheap when nothing changed. Returns true on a swap. */
internal fun Shell.syncLayout(): Boolean {
    val want = effectiveLayout()
    if (want == layout) return false
    layout = want
    chrome.invalidate()
    kit.resetRail()
    slides = emptyList()
    dropKeyboard()                    // the geometry under it changed (§4.8)
    val wasBeneath = stack.noticeBeneath
    dropMenu("a new height")          // the geometry under it changed
    for (w in windows) w.onLayoutChanged()
    comp.composed.clear(0)
    composeFullSurface()
    if (wasBeneath) scheduleGrace()     // P3a: the box beneath the closed menu comes up with its grace ([graceRuns]: not quiet)
    comp.requestReseed("the height changed")     // a height change re-lays out the whole shell (§4.2); v2: a fill + draws
    return true
}

// ------------------------------------------------------------------ slides
internal fun Shell.snapSlides() {
    for (s in slides) s.snap(comp.composed)
}

internal fun Shell.startListSlide(delta: Int) {
    // the band above hangs from the lens, like ContentKit's rows (review §29)
    val bandAbove = Rect(layout.content.x, layout.lens.y - layout.rowsAbove * layout.rowH,
        layout.content.w - Layout.RAIL_W, layout.rowsAbove * layout.rowH)
    val bandBelow = Rect(layout.content.x, layout.lens.bottom,
        layout.content.w - Layout.RAIL_W, layout.rowsBelow * layout.rowH)
    if (slides.size != 2 || slides[0].region != bandAbove) {
        slides = listOf(
            Slide(comp, bandAbove, cachedText) { g, y0, h -> paintListSlice(g, y0, h, above = true) },
            Slide(comp, bandBelow, cachedText) { g, y0, h -> paintListSlice(g, y0, h, above = false) },
        )
    }
    for (s in slides) { s.frames = settings.slideFrameCount(); s.splitFills = splitFills(); s.retarget(delta * layout.rowH) }
    // §40: the optimistic lens repaint (icon, bold title, detail — 3–6 KB
    // measured, the heavy part of a notch) used to ride the FIRST flush
    // with the first slide step, so nothing moved on the glass for
    // 830–860 ms. It is posted one message on: the first flush is the two
    // band copies and a half-row strip (< 500 B, ~70 ms), the lens
    // follows with the second frame. The Run lands before any later
    // gesture (it is queued ahead of them) and paints from the model as
    // it is then, so a fast spin repaints the newest cursor.
    post(Msg.Run { paintOptimisticLens() })
}

/** The lens band for the focused row of the focused list, plus the rail
 *  (§5.11: the model already moved). */
private fun Shell.paintOptimisticLens() {
    if (stack.open) return   // an overlay took the surface; it painted itself
    liftNotificationBox()
    val v = focusedView()
    if (v is WindowView.ListView) {
        retire(layout.lens)    // with the window full, the lens repaints of several notches share a frame
        comp.composed.fillRect(layout.lens, Level.BG)
        comp.composed.fillRect(layout.lens.x, layout.lens.y, layout.lens.w - Layout.RAIL_W, 2, Level.DIM)
        comp.composed.fillRect(layout.lens.x, layout.lens.bottom - 2, layout.lens.w - Layout.RAIL_W, 2, Level.DIM)
        v.paintLens(comp.composed, Rect(layout.lens.x, layout.lens.y,
            layout.lens.w - Layout.RAIL_W, layout.lens.h), v.model.cursor)
        comp.damage(layout.lens)
        val n = v.rowCount()
        kit.paintRail(comp.composed, layout,
            if (n > 1) v.model.cursor.toDouble() / (n - 1) else 0.0,
            layout.content.h * (layout.rowsAbove + layout.rowsBelow + 1) / maxOf(1, n))
            ?.let { comp.damage(it) }
    }
}

/** Paint target-state list rows for a band-relative y-range. */
private fun Shell.paintListSlice(g: Gray8, y0: Int, h: Int, above: Boolean) {
    val v = focusedView() as? WindowView.ListView ?: return
    val n = v.rowCount()
    g.fillRect(0, 0, g.w, g.h, Level.BG)
    if (n == 0) return
    val slots = layout.rowsAbove + layout.rowsBelow + 1
    val c = v.model.cursor
    val bandSlots = if (above) layout.rowsAbove else layout.rowsBelow
    val rowH = layout.rowH
    var slot = Math.floorDiv(y0, rowH)
    while (slot * rowH < y0 + h) {
        if (slot in -1..bandSlots) {   // one extra row either side for slide overlap
            val idx = if (above) c - layout.rowsAbove + slot else c + 1 + slot
            val real = if (n > slots) idx.mod(n) else if (idx in 0 until n) idx else null
            if (real != null) {
                val tmp = Gray8(g.w, rowH)
                // §41: the row temp lands in the strip temp, which lands on
                // the target — the recorder composes the offsets
                val paint = { v.paintRow(tmp, real, Rect(0, 0, g.w, rowH), false) }
                cachedText?.viaInto(g, tmp, 0, slot * rowH - y0, paint) ?: paint()
                g.blit(tmp, Rect(0, 0, g.w, rowH), 0, slot * rowH - y0)
            }
        }
        slot++
    }
}

internal fun Shell.startDocSlide(v: WindowView.DocView, dyPx: Int) {
    val lines = kit.visibleLines(layout, v)
    val region = Rect(layout.content.x, layout.content.y + Layout.CONTENT_PAD,
        layout.content.w - Layout.RAIL_W, lines * v.lineHeight)
    if (slides.size != 1 || slides[0].region != region) {
        slides = listOf(Slide(comp, region, cachedText) { g, y0, h -> paintDocSlice(g, v, y0, h) })
        slides[0].splitStrip = { y0, h -> pictureEnters(v, y0, h) }
    }
    slides[0].frames = settings.slideFrameCount()
    slides[0].splitFills = splitFills()
    slides[0].retarget(dyPx)
    val maxTop = maxOf(1, v.lineCount() - lines)
    kit.paintRail(comp.composed, layout, v.model.topLine.toDouble() / maxTop,
        (layout.content.h.toLong() * lines / maxOf(1, v.lineCount())).toInt())
        ?.let { comp.damage(it) }
}

/** SCR S1b (D114 C 7): a picture enters with the strip of document rows [y0, y0+h): its pixels are kilobytes whatever
 *  the text cache does, so the translation goes first ([splitFills] is no for them while the cache serves). A line a
 *  proven record holds is one draw and no picture here. `Slide fill` = whole keeps every strip whole; and nothing splits
 *  while a surface floats on the content, as in [paintCanvasOf]. */
private fun Shell.pictureEnters(v: WindowView.DocView, y0: Int, h: Int): Boolean {
    if (settings.slideFill == "whole" || surfaceFloats()) return false
    val key = if (stage.records.isEmpty()) null else v.contentKey()
    val region = docRegion(v)
    return (Math.floorDiv(y0, v.lineHeight)..Math.floorDiv(y0 + h - 1, v.lineHeight)).map { v.model.topLine + it }.any {
        it in 0 until v.lineCount() && v.picture(it) &&
            stage.recordFor(it, key, v.lineHeight, region.w)?.state != StagedRecord.State.PROVEN
    }
}

private fun Shell.paintDocSlice(g: Gray8, v: WindowView.DocView, y0: Int, h: Int) {
    g.fillRect(0, 0, g.w, g.h, Level.BG)
    val key = if (stage.records.isEmpty()) null else v.contentKey()
    var slot = Math.floorDiv(y0, v.lineHeight)
    while (slot * v.lineHeight < y0 + h) {
        val idx = v.model.topLine + slot
        if (idx in 0 until v.lineCount()) {
            // §66: a line a PROVEN record holds is blitted from it — the pixels a paint produced
            // through the same path under the same live set — and the rect the compositor then
            // ships as one draw. §73: "the same" is of the SET of faces; a face may have gained a
            // glyph since the strip was staged, and the record then holds that character as the
            // host drew it where a fresh paint would blit it (a level's rounding apart at its
            // edges). The record is what goes on the glass and belief is taken from it, so the
            // two agree; a later full repaint of the line draws the cached glyph and the diff
            // carries the few cells that differ, once.
            val rec = stage.recordFor(idx, key, v.lineHeight, g.w)?.takeIf { it.state == StagedRecord.State.PROVEN }
            if (rec != null) {
                g.blit(rec.pixels, Rect(0, (idx - rec.firstLine) * v.lineHeight, g.w, v.lineHeight), 0, slot * v.lineHeight - y0)
            } else {
                val tmp = Gray8(g.w, v.lineHeight)
                val paint = { v.paintLine(tmp, idx, Rect(0, 0, g.w, v.lineHeight)) }
                cachedText?.viaInto(g, tmp, 0, slot * v.lineHeight - y0, paint) ?: paint()
                g.blit(tmp, Rect(0, 0, g.w, v.lineHeight), 0, slot * v.lineHeight - y0)
            }
        }
        slot++
    }
}
