package wm.damage.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.BodyText
import wm.damage.core.shell.Draw
import wm.damage.core.text.Face
import wm.damage.core.text.FontMetrics
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.text.Wrap

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC (display and interface work).
 * POP P6bF (P6b-V1 item 7): `Wrap.wrap`'s hard break and the card's code lines (`BodyText.monoLines`) search for the longest
 * head that fits inside a window of the run that grows until it measures past twice the width (a head is not always narrower
 * than a longer one in the APK's faces as AWT measures them: a combining mark takes a string onto its kerning path), where each
 * searched the whole rest of the run a line at a time. Pinned here: the lines are the SAME as before for every input — the two
 * algorithms as they
 * were (at `1c1ee3ac`) are kept below as the reference, over seeded strings of words, long runs, kept spaces, zero-advance
 * marks and surrogate pairs, at several widths, in made-up faces and three of the APK's own — and the cost of one unbroken
 * run, COUNTED in measure calls and the characters they measure, grows linearly with its length.
 */
class WrapWindowTest {

    /** Advances by code point, summed: none for the combining marks, the joiners and the variation selector; a lone half of a
     *  pair narrower than the pair — a face without kerning. */
    private open class Marks : TextRasterizer {
        open fun adv(cp: Int): Int = when {
            cp in 0x300..0x36F || cp in 0x200B..0x200D || cp == 0xFE0F -> 0
            cp in 0xD800..0xDFFF -> 7
            cp > 0xFFFF -> 14
            else -> 5 + cp % 7
        }
        override fun measure(text: String, font: FontSpec): Int {
            var s = 0; var i = 0
            while (i < text.length) { val cp = text.codePointAt(i); s += adv(cp); i += Character.charCount(cp) }
            return s
        }
        override fun metrics(font: FontSpec) = FontMetrics(12, 4, 18)
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) {}
        override fun covers(text: String, font: FontSpec) = true
    }

    /** The same, a pixel tighter at every space (the Android direction, as `WrapEstimateTest`'s). */
    private class Kerned : Marks() {
        override fun measure(text: String, font: FontSpec): Int = super.measure(text, font) - text.count { it == ' ' }
    }

    /** Every measure counted: the calls and the characters they were given. */
    private class Counting(private val base: TextRasterizer) : TextRasterizer by base {
        var calls = 0L
        var chars = 0L
        override fun measure(text: String, font: FontSpec): Int { calls++; chars += text.length; return base.measure(text, font) }
    }

    // ---- the two algorithms as they were (`1c1ee3ac`), the reference ----

    private fun wrapBefore(text: String, font: FontSpec, r: TextRasterizer, width: Int): List<String> {
        val out = ArrayList<String>()
        val spaceW = r.measure(" ", font)
        val wordW = HashMap<String, Int>()
        fun wordWidth(w: String): Int = wordW.getOrPut(w) { r.measure(w, font) }
        for (paragraph in text.split('\n')) {
            if (paragraph.isEmpty()) { out.add(""); continue }
            val paraStart = out.size
            var line = StringBuilder()
            var lineW = 0
            for (word in paragraph.split(' ')) {
                var w = word
                while (true) {
                    val est = if (line.isEmpty()) wordWidth(w) else lineW + spaceW + wordWidth(w)
                    var fitW = -1
                    if (est <= width - Wrap.ESTIMATE_SLACK_PX) fitW = est
                    else if (est <= width + Wrap.ESTIMATE_SLACK_PX) {
                        val m = r.measure(if (line.isEmpty()) w else "$line $w", font)
                        if (m <= width) fitW = m
                    }
                    if (fitW >= 0) {
                        if (line.isNotEmpty()) line.append(' ')
                        line.append(w)
                        lineW = fitW
                        break
                    }
                    if (line.isNotEmpty()) {
                        out.add(line.toString())
                        line = StringBuilder()
                        lineW = 0
                        continue
                    }
                    var cut = w.length
                    while (cut > 1 && r.measure(w.substring(0, cut), font) > width) cut--
                    out.add(w.substring(0, cut))
                    w = w.substring(cut)
                    if (w.isEmpty()) break
                }
            }
            if (line.isNotEmpty() || out.size == paraStart) out.add(line.toString())
        }
        if (out.size > 1 && out.last().isEmpty() && text.endsWith('\n')) out.removeAt(out.size - 1)
        return out
    }

    private fun monoBefore(text: TextRasterizer, s: String, w: Int, f: FontSpec): List<String> {
        val out = ArrayList<String>()
        for (raw in s.split('\n')) {
            var rest = Draw.dynamic(text, raw, f)
            if (rest.isEmpty()) { out += ""; continue }
            while (rest.isNotEmpty()) {
                if (text.measure(rest, f) <= w) { out += rest; break }
                val bounds = ArrayList<Int>()
                var i = 0
                while (i < rest.length) { i += Character.charCount(rest.codePointAt(i)); bounds += i }
                var a = 0; var z = bounds.size - 1; var fit = bounds[0]
                while (a <= z) {
                    val k = (a + z) / 2
                    if (text.measure(rest.substring(0, bounds[k]), f) <= w) { fit = bounds[k]; a = k + 1 } else z = k - 1
                }
                val indent = rest.length - rest.trimStart(' ').length
                val sp = rest.lastIndexOf(' ', fit - 1)
                val cut = if (sp >= indent && sp + 1 < fit) sp + 1 else fit
                out += rest.substring(0, cut)
                rest = rest.substring(cut)
            }
        }
        return out
    }

    // ---- the inputs ----

    private val letters = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789,.;:'\"!?()-_/=#"
    private val marks = listOf("́", "̈", "‍", "​", "️")

    /** Paragraphs of words (two spaces now and then, a paragraph set in by spaces as code is), a long unbroken run in about one
     *  word of twelve, some of them mostly zero-advance marks (a window that fits, and grows), marks and pairs among the letters. */
    private fun seeded(rnd: Random, long: Int): String = buildString {
        repeat(1 + rnd.nextInt(3)) { p ->
            if (p > 0) append('\n')
            if (rnd.nextInt(5) == 0) append(" ".repeat(1 + rnd.nextInt(6)))
            repeat(1 + rnd.nextInt(24)) { i ->
                if (i > 0) append(if (rnd.nextInt(8) == 0) "  " else " ")
                val len = when (rnd.nextInt(12)) { 0 -> 33 + rnd.nextInt(long); 1 -> 0; else -> 1 + rnd.nextInt(10) }
                val markRun = rnd.nextInt(6) == 0
                repeat(len) {
                    when {
                        markRun && rnd.nextInt(8) != 0 -> append(marks[rnd.nextInt(marks.size)])
                        rnd.nextInt(15) == 0 -> append(marks[rnd.nextInt(marks.size)])
                        rnd.nextInt(40) == 0 -> appendCodePoint(0x1F600 + rnd.nextInt(40))
                        else -> append(letters[rnd.nextInt(letters.length)])
                    }
                }
            }
        }
        if (rnd.nextInt(5) == 0) append('\n')
    }

    /** [n] cases each of [Wrap.wrap] and of the card's code lines in [r] at [f], every width, against the reference. */
    private fun same(r: TextRasterizer, f: FontSpec, seed: Int, n: Int, long: Int, widths: IntArray) {
        val rnd = Random(seed)
        val body = BodyText(r)
        repeat(n) { c ->
            val s = seeded(rnd, long)
            for (w in widths) {
                assertEquals(wrapBefore(s, f, r, w), Wrap.wrap(s, f, r, w), "Wrap.wrap, case $c at $w: '${s.take(60)}…'")
                assertEquals(monoBefore(r, s, w, f), body.monoLines(s, w, f), "monoLines, case $c at $w: '${s.take(60)}…'")
            }
        }
    }

    private val made = intArrayOf(24, 61, 96, 240, 304, 560)
    private val apk = intArrayOf(96, 304)

    @Test fun theSameLinesInAFixedFace() = same(FakeText(8), FontSpec(Face.SYSTEM, 17), 11, 200, 200, made)
    @Test fun theSameLinesWithZeroAdvanceMarks() = same(Marks(), FontSpec(Face.SYSTEM, 17), 12, 200, 200, made)
    @Test fun theSameLinesKernedAtSpaces() = same(Kerned(), FontSpec(Face.SYSTEM, 17), 13, 200, 200, made)
    @Test fun theSameLinesInTheApksFaces() {
        same(ClearSansText, FontSpec(Face.SYSTEM, 17), 21, 40, 160, apk)
        same(FiraSansText, FontSpec(Face.LIST, 17, bold = true), 22, 25, 160, apk)
        same(FileFaceText(Face.MONO, "JetBrainsMono", "ttf"), FontSpec(Face.MONO, 17), 23, 40, 160, apk)
    }

    /** The cost pin (watched: before the window, one run of 5,000 characters cost Wrap.wrap a measure for nearly every
     *  character of every line's rest, and the code lines their whole rest a line). */
    @Test
    fun oneUnbrokenRunCostsLinearlyInItsLength() {
        val f = FontSpec(Face.SYSTEM, 17)
        fun run(n: Int, before: Boolean): Pair<Counting, Counting> {
            val rnd = Random(n)
            val s = buildString { repeat(n) { append(letters[rnd.nextInt(letters.length)]) } }
            val a = Counting(FakeText(8))
            val b = Counting(FakeText(8))
            if (before) { wrapBefore(s, f, a, 304); monoBefore(b, s, 304, f) }
            else { Wrap.wrap(s, f, a, 304); BodyText(b).monoLines(s, 304, f) }
            return a to b
        }
        val (w5, m5) = run(5_000, false)
        val (w10, m10) = run(10_000, false)
        val (wb, mb) = run(5_000, true)
        println("one unbroken run at 304 px, FakeText(8): Wrap.wrap ${wb.calls} measures of ${wb.chars} chars before, ${w5.calls} of " +
            "${w5.chars} now (10,000: ${w10.calls} of ${w10.chars}); monoLines ${mb.calls} of ${mb.chars} before, ${m5.calls} of " +
            "${m5.chars} now (10,000: ${m10.calls} of ${m10.chars})")
        for ((what, c5, c10) in listOf(Triple("Wrap.wrap", w5, w10), Triple("monoLines", m5, m10))) {
            assertTrue(c5.calls <= 2 * 5_000 && c5.chars <= 200L * 5_000, "$what: ${c5.calls} measures of ${c5.chars} characters for a run of 5,000")
            assertTrue(c10.calls <= 2.1 * c5.calls && c10.chars <= 2.1 * c5.chars,
                "$what: twice the run, ${c10.calls} measures of ${c10.chars} characters against ${c5.calls} of ${c5.chars}")
        }
    }
}
