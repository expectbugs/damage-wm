// The shell's layout from the settings, and the host's scroll slides.
// Extensions of `Shell`: the state they read and write, the nested types and the companion are in Shell.kt.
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
// Always TOP-aligned (the top is always visible; the bottom is what
// occlusion takes): there is no vertical-position setting, and every
// reduced band sits at the top of the panel.
internal fun Shell.layoutFor(s: ShellSettings): Layout {
    val (rowH, lensH) = listRhythm(chromeText)          // Main is what boots
    val base = Layout(rowH = rowH, lensH = lensH, clockW = clockCellW(), statusW = statusCellW())
    return if (s.heightMode >= Geometry.PANEL_H) base
    else base.withHeightMode(s.heightMode, wm.damage.core.geom.VPos.TOP)
}

/** Per-app height: the layout the shell
 *  should be in RIGHT NOW — the focused window's preferred height when it
 *  declares one, else the global Size setting. */
internal fun Shell.effectiveLayout(): Layout = layoutOf(if (mode == Mode.WINDOW || mode == Mode.EXCLUSIVE) current else null)

internal fun Shell.layoutOf(focused: DamageWindow?): Layout {
    val h = focused?.preferredHeight ?: settings.heightMode
    // the list rhythm follows the face ON SCREEN: the focused window's
    // per-app transform, or the chrome transform under Main
    val (rowH, lensH) = listRhythm(focused?.let { w ->
        wm.damage.core.text.StyledText(text) { appTransform(w.id).apply(it) }
    } ?: chromeText)
    val base = Layout(rowH = rowH, lensH = lensH, clockW = clockCellW(), statusW = statusCellW())
    return if (h >= Geometry.PANEL_H) base
    else base.withHeightMode(h, wm.damage.core.geom.VPos.TOP)
}

/**
 * The list row pitch and lens band for a rasterizer view.
 *
 * A rect a paint returns is a promise, and the design's 32 px row holds
 * exactly Clear Sans 18's 27 px of ink under the rows' 5 px offset — one
 * step up the ladder (32 px at 115 %) and the row directly above the lens
 * would lose its descenders: the rows above are painted first and the lens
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
    if (wasBeneath) scheduleGrace()     // the box beneath the closed menu comes up with its grace ([graceRuns]: not quiet)
    comp.requestReseed("the height changed")     // a height change re-lays out the whole shell (§4.2); v2: a fill + draws
    return true
}

// ------------------------------------------------------------------ slides
internal fun Shell.snapSlides() {
    for (s in slides) s.snap(comp.composed)
}

internal fun Shell.startListSlide(delta: Int) {
    // the band above hangs from the lens, like ContentKit's rows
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
    // The optimistic lens repaint (icon, bold title, detail — 3–6 KB
    // measured, the heavy part of a notch) on the FIRST flush with the
    // first slide step would leave nothing moving on the glass for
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
                // the row temp lands in the strip temp, which lands on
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
        slides[0].coarse = { g, y0, h -> coarsenDocSlice(g, v, y0, h) }
    }
    slides[0].frames = settings.slideFrameCount()
    slides[0].splitFills = splitFills()
    slides[0].retarget(dyPx)
    val maxTop = maxOf(1, v.lineCount() - lines)
    kit.paintRail(comp.composed, layout, v.model.topLine.toDouble() / maxTop,
        (layout.content.h.toLong() * lines / maxOf(1, v.lineCount())).toInt())
        ?.let { comp.damage(it) }
}

/** A picture enters with the strip of document rows [y0, y0+h): its pixels are kilobytes whatever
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

/** The picture lines among document rows [y0, y0+h) painted in [g] made coarse in place, each on the 4-px grid from its
 *  own corner ([Slide.coarsen]); a line a proven record holds is one draw and stays as it is. */
private fun Shell.coarsenDocSlice(g: Gray8, v: WindowView.DocView, y0: Int, h: Int) {
    val key = if (stage.records.isEmpty()) null else v.contentKey()
    val w = docRegion(v).w
    for (slot in Math.floorDiv(y0, v.lineHeight)..Math.floorDiv(y0 + h - 1, v.lineHeight)) {
        val idx = v.model.topLine + slot
        if (idx !in 0 until v.lineCount() || !v.picture(idx) ||
            stage.recordFor(idx, key, v.lineHeight, w)?.state == StagedRecord.State.PROVEN) continue
        val top = slot * v.lineHeight - y0
        val a = maxOf(0, top); val b = minOf(h, top + v.lineHeight)
        if (b > a) Slide.coarsen(g, Rect(0, a, g.w, b - a), 0, top)
    }
}

/**
 * `FIRMWARE.md` §7.11 "A figure's coarse picture": in a compose of [v]'s body, the lines it paints as a picture that
 * neither lens shows yet and no proven record holds go out coarse where they are [Slide.SPLIT_FILL_PX] or more, and the
 * full picture follows one message on ([docFillOwed]). Read from both lenses' belief, so a line the glasses already show
 * (a compose of the same place, a bound notch's end) is never made coarse; never while the window's list is bound, with
 * `Slide fill` = whole, or under a floating surface; the fill's own compose makes nothing coarse.
 */
internal fun Shell.coarseDoc(v: WindowView.DocView) {
    if (docFull) return
    docFillOwed = false
    if (settings.slideFill == "whole" || surfaceFloats() || windowList.surface.bound() != null) return
    val key = if (stage.records.isEmpty()) null else v.contentKey()
    val body = docRegion(v)
    val rows = (0 until kit.visibleLines(layout, v)).filter { i -> (v.model.topLine + i).let { idx -> idx in 0 until v.lineCount() && v.picture(idx) &&
            stage.recordFor(idx, key, v.lineHeight, body.w)?.state != StagedRecord.State.PROVEN } }
        .map { Rect(body.x, body.y + it * v.lineHeight, body.w, v.lineHeight) }.filterNot { onBothLenses(it) }
    if (rows.sumOf { it.w * it.h } < Slide.SPLIT_FILL_PX) return
    for (r in rows) Slide.coarsen(comp.composed, r, r.x, r.y)
    docFillOwed = true
    post(Msg.Run {
        if (!docFillOwed) return@Run                             // a later compose took it
        docFillOwed = false
        if (slides.any { it.active }) return@Run                 // a notch's slide repaints the body whole at its settle
        docFull = true
        try { composeContent() } finally { docFull = false }
    })
}

/** [r] of the frame being composed is what both lenses are believed to show, at the plane's disparity there. */
private fun Shell.onBothLenses(r: Rect): Boolean {
    val d = comp.laneDisparity(r)
    for (left in listOf(true, false)) {
        val b = comp.expectedLens(left)
        val dx = if (left) -d else d
        for (y in r.y until r.bottom) for (x in r.x until r.right) {
            val bx = x + dx
            if (bx !in 0 until b.w || wm.damage.core.gfx.Pack.level(b[bx, y]) != wm.damage.core.gfx.Pack.level(comp.composed[x, y])) return false
        }
    }
    return true
}

private fun Shell.paintDocSlice(g: Gray8, v: WindowView.DocView, y0: Int, h: Int) {
    g.fillRect(0, 0, g.w, g.h, Level.BG)
    val key = if (stage.records.isEmpty()) null else v.contentKey()
    var slot = Math.floorDiv(y0, v.lineHeight)
    while (slot * v.lineHeight < y0 + h) {
        val idx = v.model.topLine + slot
        if (idx in 0 until v.lineCount()) {
            // a line a PROVEN record holds is blitted from it — the pixels a paint produced
            // through the same path under the same live set — and the rect the compositor then
            // ships as one draw. "The same" is of the SET of faces; a face may have gained a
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
