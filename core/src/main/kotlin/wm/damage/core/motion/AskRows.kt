package wm.damage.core.motion

import wm.damage.core.geom.Geometry
import wm.damage.core.geom.LintError
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Pack
import wm.damage.core.wire.CfwModes

/**
 * An ask's rows bound on the glasses at ladder stage 6 (`FIRMWARE.md` §8.9 "An ask's rows", `POPOVER.md` §3.5): the block
 * the shell stages for a focused ask's rows in sight, and its two programs. Context for the reader: Adam's own glasses on
 * his own firmware fork (display-rendering work on a personal device). Pure: no clock, no I/O.
 *
 * In one piece from [base]: the notch's program (both directions: the step is in the parameters), the item table (each bound row's top y), the row table, the row
 * records, then their pictures. The row table's first [lines] records are the rows' [area] line by line with no cursor
 * (the rest form); after them one record per bound row in its cursor form — a level-0 FILL of its lines, then its
 * picture. Every picture is the phone's own paint of the box cropped to its ink, and the cursor's paint may differ from
 * the rest only inside its own row ([build] refuses otherwise), so a notch's END is the phone's paint at the moved cursor.
 * A notch's program: a level-0 backdrop over the area and every line at rest (one ROWS segment, m = [lines]); inside it
 * the entering row's cursor form — one ROWS segment of m 1, the press's shape: its record by kind 3 (the cursor before
 * the move, plus the step, plus [lines]) and its top by kind 1 (the item table's entry at c'). One step at level 15.
 */
class AskRows private constructor(
    val base: Int,
    /** The rows' area in sight, at the box's plane 0 (both lenses' pixels are the frame's). */
    val area: Rect,
    /** The rows' line pitch, and the lines of [area]. */
    val pitch: Int,
    val lines: Int,
    /** Each bound row's lines inside [area] (0 = its first line). */
    val rowLines: List<IntRange>,
    /** The one program both scroll entries name. */
    val notch: MotionProgram,
    val itemsOff: Int,
    private val tops: IntArray,
    private val writes: List<Pair<Int, ByteArray>>,
    /** The block's end (4-byte aligned). */
    val end: Int,
) {
    /** The bound rows. */
    val n: Int get() = rowLines.size
    val size: Int get() = end - base
    fun writes(): List<Pair<Int, ByteArray>> = writes

    /** A cache image holding this block (and nothing else): what [paintEnd] reads. */
    fun cache(cacheSize: Int): ByteArray = ByteArray(cacheSize).also { c -> for ((o, b) in writes) b.copyInto(c, o) }

    /** The bound list for this block: [entryIds] down, up and the report-only tap; a plain list (an ask's wrap onto Done
     *  is the phone's edge), with kind-3 and kind-1 parameters (EFFECTS is in force at stage 6). */
    fun boundList(list: Int, slot: Int, entryIds: IntArray, mark: Int, image: () -> ByteArray): wm.damage.core.local.BoundList {
        fun params(step: Int) = listOf(CfwModes.BindParam(CfwModes.KIND_CURSOR, step + lines), CfwModes.BindParam(CfwModes.KIND_ITEM, 0),
            CfwModes.BindParam(CfwModes.KIND_ARG, 0), CfwModes.BindParam(CfwModes.KIND_ARG, 0))
        val entries = listOf(
            wm.damage.core.local.BoundList.Entry(entryIds[0], CfwModes.EV_UPROLL, 1, PERIOD, notch.at, params(1), notch),
            wm.damage.core.local.BoundList.Entry(entryIds[1], CfwModes.EV_DOWNROLL, -1, PERIOD, notch.at, params(-1), notch),
            wm.damage.core.local.BoundList.Entry(entryIds[2], CfwModes.EV_TAP, 0, PERIOD, CfwModes.PROG_NONE, List(4) { CfwModes.BindParam(CfwModes.KIND_ARG, 0) }, null))
        return wm.damage.core.local.BoundList(list, slot, n, pitch, mark, itemsOff / 4, tops, entries,
            paintEnd = { left, prog4, p, pic -> paintEnd(image(), prog4, p, left, pic) }, effects = true)
    }

    /** END of the program at [prog4] with [p] on one lens's model [pic] (8 bits a pixel, the compositor's shadow) inside
     *  [area], drawn by the simulator's renderers over [image] (a cache holding this block) as the lens writes it at the
     *  COMMIT (`Motion.endOnModel`): the first track's level-0 backdrop covers the area, so nothing under it is read. */
    fun paintEnd(image: ByteArray, prog4: Int, p: IntArray, left: Boolean, pic: Gray8) {
        if (prog4 != notch.at) throw LintError("an ask's block holds no program at off4 $prog4")
        val stride = Geometry.PANEL_W / 2
        val bg = ByteArray(stride * Geometry.PANEL_H)
        val out = Motion.endOnModel(notch, p, image, bg, bg, left)
        for (y in maxOf(0, area.y) until minOf(pic.h, area.bottom, Geometry.PANEL_H))
            for (x in maxOf(0, area.x) until minOf(pic.w, area.right, Geometry.PANEL_W)) {
                val b = out[y * stride + (x shr 1)].toInt() and 0xFF
                pic[x, y] = (if (x and 1 == 0) b shr 4 else b and 0x0F) * 17
            }
    }

    fun describe(): String = "an ask's block at $base..$end: $size B — $n bound row(s) over $lines line(s) of ${area.w}x${area.h} at (${area.x}, ${area.y}), " +
        "its program ${notch.bytes.size} B"

    companion object {
        /** One step: the notch is the phone's own instant repaint, drawn by the lens (`MOTION.md` P5: the box does not move). */
        const val T = 1
        /** The entries' period in ticks (1024 a second): one step's time, the 30 Hz frame ([Motion.PERIOD_30HZ]). Modeled,
         *  not measured: a window's list SETs a period measured from its own steps; this one-step ROWS over the whole rows'
         *  area (the largest at 416 and 480) is priced only by the simulator's budget model (`FIRMWARE.md` §7.12) until the
         *  fork's fill of the ask's vector and a notch on the glass say more. */
        const val PERIOD = Motion.PERIOD_30HZ

        /**
         * The block for [area] (absolute, at plane 0) of [pitch]-high lines, from the box's paint with no cursor [rest] and
         * with the cursor on each bound row [cursor] (each [area]-sized, cropped from the frame), the bound rows' lines
         * [rowLines] in order. Refused ([LintError]): a cursor paint that differs from the rest outside its row, a row
         * taller than a record's band, more lines than a ROWS segment draws, or what the DSL refuses.
         */
        fun build(base: Int, area: Rect, pitch: Int, rest: Gray8, cursor: List<Gray8>, rowLines: List<IntRange>, fx: Motion.Effects): AskRows {
            if (base and 3 != 0) throw LintError("an ask's block starts on a 4-byte boundary, not $base")
            if (pitch < 1 || area.h % pitch != 0) throw LintError("the rows' area of ${area.h} px is not whole lines of $pitch px")
            val lines = area.h / pitch
            if (lines !in 1..32) throw LintError("an ask's $lines lines in sight pass the 32 rows a ROWS segment draws (§8.4)")
            if (rowLines.isEmpty() || cursor.size != rowLines.size) throw LintError("an ask's block needs a cursor paint per bound row")
            for (g in cursor + rest) if (g.w != area.w || g.h != area.h) throw LintError("an ask's paint of ${g.w}x${g.h} is not its area's ${area.w}x${area.h}")
            for ((i, r) in rowLines.withIndex()) {
                if (r.first < 0 || r.last >= lines || r.isEmpty()) throw LintError("bound row $i's lines $r are not in sight")
                if (r.count() * pitch > 255) throw LintError("bound row $i is ${r.count() * pitch} px high, past a row record's band of 255 (§8.4)")
                val g = cursor[i]
                for (y in 0 until area.h) if (y / pitch !in r) for (x in 0 until area.w) if (g[x, y] != rest[x, y])
                    throw LintError("the cursor on bound row $i changes ($x, ${area.y + y}), outside its lines: its END would not be the paint")
            }
            // the pictures, each a line's or a row's ink as a v2 image record
            class Ink(val x: Int, val y: Int, val bytes: ByteArray)
            fun inkOf(g: Gray8, y0: Int, h: Int): Ink? {
                var x0 = Int.MAX_VALUE; var x1 = -1; var ya = Int.MAX_VALUE; var yb = -1
                for (y in y0 until y0 + h) for (x in 0 until g.w) if (Pack.level(g[x, y]) != 0) {
                    if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < ya) ya = y; if (y > yb) yb = y }
                if (x1 < 0) return null
                val w = x1 - x0 + 1; val hh = yb - ya + 1
                val lv = ByteArray(w * hh) { k -> Pack.level(g[x0 + k % w, ya + k / w]).toByte() }
                return Ink(x0, ya - y0, CfwModes.image2Bytes(w, hh, wm.damage.core.gfx.Rle.encodeLevels(lv)))
            }
            val restInk = (0 until lines).map { inkOf(rest, it * pitch, pitch) }
            val rowInk = rowLines.mapIndexed { i, r -> inkOf(cursor[i], r.first * pitch, r.count() * pitch) }
            fun pad4(n: Int) = (n + 3) and 3.inv()
            val imgs = restInk.map { it?.bytes } + rowInk.map { it?.bytes }
            // the row table for given places (off4 units): the rest lines, then each bound row's cursor form
            fun table(tableAt4: Int, recAt4: List<Int>, imgAt4: List<Int>): Motion.RowTable {
                fun piece(k: Int, ink: Ink?) = ink?.let { Motion.Piece(Motion.Source.record(imgAt4[k], it.bytes), it.x, it.y) }
                val rest = restInk.mapIndexed { k, ink -> Motion.RowRecord(recAt4[k], 0, pitch, listOfNotNull(piece(k, ink))) }
                val rows = rowInk.mapIndexed { i, ink -> val h = rowLines[i].count() * pitch
                    Motion.RowRecord(recAt4[lines + i], 0, h, listOf<Motion.RowItem>(Motion.FillItem(0, 0, area.w, h, 0)) + listOfNotNull(piece(lines + i, ink))) }
                return Motion.RowTable(tableAt4, pitch, rest + rows)
            }
            fun records(imgAt4: List<Int>) = imgs.mapIndexedNotNull { k, b -> b?.let { Motion.Source.record(imgAt4[k], it) } }
            // sizes first, from a probe at offset 0: no size here depends on where things lie
            val zeros = List(imgs.size) { 0 }
            val probe = table(0, zeros, zeros)
            val progSize = pad4(program(0, area, lines, probe, fx, records(zeros)).bytes.size)
            // the layout: [program][item table][row table][row records][pictures]
            val itemsOff = base + progSize
            val tableOff = itemsOff + pad4(2 * rowLines.size)
            var off = tableOff + pad4(8 + 2 * imgs.size)
            val recOffs = probe.rows.map { r -> off.also { off += pad4(r.length) } }
            val imgOffs = imgs.map { b -> off.also { if (b != null) off += pad4(b.size) } }
            if (off > CfwModes.OFF4_REACH) throw LintError("an ask's block ends at $off, past the u16 off4 reach")
            val t = table(tableOff / 4, recOffs.map { it / 4 }, imgOffs.map { it / 4 })
            val notch = program(base / 4, area, lines, t, fx, records(imgOffs.map { it / 4 }))
            if (pad4(notch.bytes.size) != progSize) throw LintError("an ask's program changed size with its offsets")
            val tops = IntArray(rowLines.size) { area.y + rowLines[it].first * pitch }
            val itemBytes = ByteArray(pad4(2 * tops.size)).also { b -> tops.forEachIndexed { i, y -> b[2 * i] = y.toByte(); b[2 * i + 1] = (y shr 8).toByte() } }
            val writes = ArrayList<Pair<Int, ByteArray>>()
            writes += base to notch.bytes.copyOf(progSize)
            writes += itemsOff to itemBytes
            writes += tableOff to t.bytes
            for ((k, r) in t.rows.withIndex()) writes += recOffs[k] to r.bytes
            for ((k, b) in imgs.withIndex()) if (b != null) writes += imgOffs[k] to b.copyOf(pad4(b.size))
            return AskRows(base, area, pitch, lines, rowLines, notch, itemsOff, tops, writes, off)
        }

        /** One notch's program ([T] steps): the rest lines under a level-0 backdrop, then the entering row's cursor form —
         *  its record (P0: kind 3) at its top (P1: kind 1). */
        private fun program(at4: Int, area: Rect, lines: Int, table: Motion.RowTable, fx: Motion.Effects, records: List<Motion.Source.Record>): MotionProgram =
            Motion.program2(at4, fx, records = records) {
                track(area, Motion.Backdrop.Level(0)) { rows(table, m = lines, first = 0, n = T, x = area.x, y = area.y) }
                track(area, Motion.Backdrop.None) {
                    rows(table, m = 1, first = 0, n = T, x = area.x, y = area.y,
                        prefs = listOf(Motion.Pref(0, Motion.Field.AUX0), Motion.Pref(1, Motion.Field.Y)))
                }
            }
    }
}
