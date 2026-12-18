package wm.damage.core

import wm.damage.core.geom.Layout
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Level
import wm.damage.core.geom.Rect
import wm.damage.core.motion.DocShape
import wm.damage.core.shell.DocModel
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.MainLocalCheck
import wm.damage.core.shell.RowWindow
import wm.damage.core.shell.WindowListCheck
import wm.damage.core.shell.WindowView
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.wire.CfwModes

/**
 * A scrolled document staged on text rows off the shell (`FIRMWARE.md` §7.11 "A document", §8.9 "A document on text
 * rows"): [lines] lines of prose at [lineH] px a line and [step] lines a notch at [height], drawn through the rig's cached
 * text, the window of its lines round the top line as the shell makes it (`RowWindow.docAt`), staged by
 * `ListStaging.buildWindow` with the document's shape — the shell's own `docPan` programs. Context for the reader: Adam's
 * own glasses on his own firmware fork; nothing here contacts a device.
 */
internal class DocPanRig(private val text: TextRasterizer, val height: Int, val lineH: Int, val step: Int, val lines: Int = 120,
                         /** The lines' face: its ascent and descent inside the line (a glyph the line cuts goes as pixels). */
                         private val face: FontSpec = FontSpec(Face.SYSTEM, lineH * 3 / 5)) {
    private val model = DocModel()
    val rig = WindowListCheck.WindowRig(text, height, WindowListCheck.Sample.GLOBAL, cached = true, own = { tx ->
        WindowView.ListView(model.lines, { lines }, { g, i, r, _ -> paint(tx, g, i, r) }, { _, _, _ -> }, { }) })
    /** The lines the body shows (`ContentKit.visibleLines`'s rule). */
    val visible = (rig.layout.content.h - 2 * Layout.CONTENT_PAD) / lineH
    val shape = DocShape(lineH, visible, step)

    private fun paint(tx: TextRasterizer, g: Gray8, i: Int, r: Rect) {
        val off = ((r.h - tx.metrics(face).let { it.ascent + it.descent }) / 2).coerceAtLeast(0)
        tx.draw(g, r.x + 16, r.y + off, "${DocumentRowsShellTest.ASCII[i % DocumentRowsShellTest.ASCII.size]} $i", face, Level.BODY)
    }

    /** The document staged for [motion] with its top line at [top], in Main's region on 256 KiB as `TrailsTest` stages. */
    fun staging(motion: ListStaging.ScrollMotion, top: Int = 0): ListStaging {
        val region = CfwModes.mainRegion(CfwModes.CACHE2_MAX_RIDERS, bind = true)
        val win = RowWindow.docAt(lines, visible, top, RowWindow.SIZE, step) { true } ?: error("no window of $lines lines at $top")
        return ListStaging.buildWindow(rig.layout, win.view(rig.view), rig.kit, rig.listD, rig.bandD, CfwModes.CACHE2_MAX_RIDERS, motion,
            MainLocalCheck.effectsAt(true), region.first, region.last + 1, rows = MainLocalCheck.rowsAt(), runs = rig.cachedText, text = text,
            window = win, doc = shape)
    }

    companion object {
        /** The shapes the pins stage at [height] (line height, lines a notch): Reader's (30 px, 5) and Files' text (28 px,
         *  5) at 352, a pane's (22 px, 5) and Reader's at 480. */
        fun shapes(height: Int): List<Pair<Int, Int>> = if (height < 480) listOf(30 to 5, 28 to 5) else listOf(22 to 5, 30 to 5)
    }
}
