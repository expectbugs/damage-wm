package wm.damage.core.shell

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.Icons
import wm.damage.core.gfx.Level
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.text.Wrap

/*
 * The popover family's block renderer (`POPOVER.md` §3.2, §3.6; stage P4b, D96 items 10–12). A box's body is a list of [Block]s laid
 * out as lines of one pitch, its rows stand under it, and [BodyText] is the one paint of both: a menu's rows, a notice's body and
 * rows, a confirm's body and rows, a deck. POP P6b (D209 ruling 3): a deck from Claude adds list items, quotes, code (`mono`)
 * and tables reflowed as cards ([DeckDoc] reads them from the deck's scope). POP P6d (D217): a chart from the deck's own numbers,
 * a line kind with its own height — the body still counts lines of one pitch, a tall block is several of them ([Art]), so a
 * notch moves it by a line as it moves text and nothing is cut.
 */

/** One block of a popover's body. */
sealed class Block {
    /** Plain text, wrapped whole; '\n' is kept. */
    class Text(val text: String) : Block()
    /** What the lines under it are about: the body's face at the level the eye scans for (a second face would go as pixels). */
    class Heading(val text: String) : Block()
    /** A figure and its name on one line; where the two do not fit beside each other the value is wrapped whole under the key. */
    class Kv(val key: String, val value: String) : Block()
    /** A thin line across the body, one pitch high. */
    data object Rule : Block()
    /** POP P6b: a list item at [depth] (1 = the top level): a drawn bullet before its words, or — an ordered item, whose marker
     *  is its first words ("1. Build", P6aF) — that marker; its other lines hang under its words. */
    class Item(val text: String, val depth: Int = 1) : Block()
    /** POP P6b: words quoted from elsewhere, set in from a rule at their left. */
    class Quote(val text: String) : Block()
    /** POP P6b: code and other column-set text, in the mono face: '\n' and leading spaces kept, wrapped at the box's width —
     *  nothing cut, no sideways scroll. */
    class Mono(val text: String) : Block()
    /** POP P6b: a table reflowed as cards ("tables reflow", `POPOVER.md` §5.1) — one card a row, each cell by its header's name
     *  as a [Kv] line (the cell under the name where the two do not fit on one line), a rule between two cards. */
    class Table(val header: List<String>, val rows: List<List<String>>) : Block()
    /** POP P6d: a chart from the deck's own numbers — [form] `bars` (a bar a line, its label and value beside it), `line` (a
     *  plot of [values] in order, the highest and lowest above and below it, the first and last named) or `gauge` (one value on
     *  its scale [min]..[max]). [labels] and [values] as the deck wrote them: a value's digits are its own, never rounded; [unit]
     *  follows each. */
    class Chart(val form: String, val labels: List<String>, val values: List<String>, val unit: String? = null,
                val min: String? = null, val max: String? = null) : Block() {
        /** The values as numbers (the PC took only numbers); a gauge's scale. */
        val numbers: List<Double> = values.map { it.toDouble() }
        val low: Double? = min?.toDouble()
        val high: Double? = max?.toDouble()

        init {
            require(form in FORMS && labels.size == values.size && labels.isNotEmpty()) { "a $form chart of ${labels.size} labels and ${values.size} values" }
            require(form != LINE || labels.size >= 2) { "a line chart has two values at least" }
            require(form != GAUGE || (labels.size == 1 && low != null && high != null && low < high && numbers[0] in low..high)) {
                "a gauge is one value inside its min and max" }
        }

        /** [v] as drawn: the deck's digits, then its unit. */
        fun shown(v: String): String = if (unit.isNullOrEmpty()) v else "$v $unit"

        companion object {
            const val BARS = "bars"
            const val LINE = "line"
            const val GAUGE = "gauge"
            val FORMS = setOf(BARS, LINE, GAUGE)
        }
    }

    /** POP P6d (D217 ruling 4): a picture the PC made for the card, at [ref] (`decks/<id>/<k>`), [w] by [h] px — 0 by 0: the PC
     *  holds none for its place. Its [pixels] come by address after the card, set on the shell's loop; until they are here its
     *  place, held at its height, says [say] (one of [WORDS]). */
    class Image(val ref: String, val w: Int, val h: Int) : Block() {
        @Volatile var pixels: Gray8? = null
        @Volatile var say: String = if (w == 0) NONE else ON_ITS_WAY

        companion object {
            const val ON_ITS_WAY = "The picture is on its way from the PC"
            const val AWAY = "The PC is out of reach; the picture comes when it is back"
            const val FAILED = "The PC could not send the picture; it is asked again"
            const val GONE = "The PC holds no such picture"
            const val NONE = "The PC holds no picture for this place"
            const val UNREAD = "The picture from the PC does not read on this build"
            const val NO_FETCH = "This device fetches no pictures from the PC"
            /** Every word its place may say: each wrapped when the card is laid out, so a change of words never moves a line. */
            val WORDS = listOf(ON_ITS_WAY, AWAY, FAILED, GONE, NONE, UNREAD, NO_FETCH)
            /** The widest and tallest a card's picture is (the PC's rendition: `Deck.PICTURE_W`, `Deck.PICTURE_H`). */
            const val MAX_W = 304
            const val MAX_H = 192
        }
    }

    /** The block as words: a notice's, a harness's. */
    fun words(): String = when (this) {
        is Text -> text; is Heading -> text; is Kv -> "$key $value"; Rule -> ""
        is Item -> text; is Quote -> text; is Mono -> text
        is Chart -> labels.indices.joinToString(" · ") { "${labels[it]} ${shown(values[it])}" }
        is Image -> if (w == 0) "(a picture: $say)" else "(a picture, $w x $h)"
        is Table -> if (rows.isEmpty()) header.joinToString(" ") else rows.joinToString(" · ") { r -> header.indices.joinToString(" ") { "${header[it]} ${r.getOrElse(it) { "" }}" } }
    }
}

/**
 * POP P6b (D209 rulings 2, 3): a deck's card as the glasses draw it — its title and blocks, read from the deck's scope
 * (`decks/<id>`: `title` and `document.blocks`, `CONTRACT.md` §3.2) that the presenter fetched. A block of a kind this build does
 * not draw (the PC refuses those at the raise: a deck kept by a newer PC) is said in words where it stands, never left out.
 */
class DeckDoc(val title: String, val blocks: List<Block>) {
    companion object {
        /** [desc] as a card; one that holds no title or document throws [IllegalArgumentException], said by the caller. */
        fun of(desc: JsonObject): DeckDoc {
            val title = str(desc, "title") ?: throw IllegalArgumentException("the card's description has no title")
            val doc = desc["document"] as? JsonObject ?: throw IllegalArgumentException("the card's description has no document")
            val raw = doc["blocks"] as? JsonArray ?: throw IllegalArgumentException("the card's document has no blocks")
            return DeckDoc(title, raw.map { e -> (e as? JsonObject)?.let(::block) ?: Block.Text("(a block of the card that does not read: $e)") })
        }

        private fun block(b: JsonObject): Block {
            val words = (b["spans"] as? JsonArray).orEmpty().joinToString("") { s -> (s as? JsonObject)?.let { str(it, "text") } ?: "" }
            fun cells(e: kotlinx.serialization.json.JsonElement?) = (e as? JsonArray).orEmpty().map { (it as? JsonPrimitive)?.content ?: "" }
            return when (val kind = str(b, "kind")) {
                "heading" -> Block.Heading(words)
                "para" -> Block.Text(words)
                "item" -> Block.Item(words, (b["level"] as? JsonPrimitive)?.intOrNull ?: 1)
                "quote" -> Block.Quote(words)
                "mono" -> Block.Mono(words)
                "rule" -> Block.Rule
                "kv" -> Block.Kv(str(b, "key") ?: "", str(b, "value") ?: "")
                "table" -> Block.Table(cells(b["header"]), (b["rows"] as? JsonArray).orEmpty().map(::cells))
                "chart" -> chart(b) ?: Block.Text("(a chart of the card that does not read: $b)")
                "image" -> image(b) ?: Block.Text("(a picture of the card that does not read: $b)")
                else -> Block.Text("(a ${kind ?: "nameless"} block: this build of the glasses does not draw it)")
            }
        }

        /** POP P6d: `{chart, unit?, rows [[label, number]], min?, max?}` as the PC describes it — a number kept as the deck wrote
         *  it (its literal); null where it does not read (said where it stands). */
        private fun chart(b: JsonObject): Block.Chart? = try {
            val rows = (b["rows"] as? JsonArray).orEmpty().map { r ->
                val p = r as JsonArray
                (p[0] as JsonPrimitive).content to number(p[1])!!
            }
            Block.Chart(str(b, "chart") ?: "", rows.map { it.first }, rows.map { it.second }, str(b, "unit"), number(b["min"]), number(b["max"]))
        } catch (e: RuntimeException) {
            null
        }

        private fun number(e: kotlinx.serialization.json.JsonElement?): String? =
            (e as? JsonPrimitive)?.takeIf { !it.isString && it.content.toDoubleOrNull()?.isFinite() == true }?.content

        /** POP P6d: a picture's place — its address, and its size where the PC holds one (both or neither). */
        private fun image(b: JsonObject): Block.Image? {
            val ref = str(b, "ref") ?: return null
            val w = (b["w"] as? JsonPrimitive)?.intOrNull ?: 0
            val h = (b["h"] as? JsonPrimitive)?.intOrNull ?: 0
            if (w !in 0..Block.Image.MAX_W || h !in 0..Block.Image.MAX_H || (w == 0) != (h == 0)) return null
            return Block.Image(ref, w, h)
        }

        private fun str(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}

/**
 * POP P6a (D201 L5, L6): what a deck from outside the WM may hold — ONE list of the document kinds (`CONTRACT.md` §3.2, by
 * their names on the wire) this presenter draws today, and the faces a deck's words are drawn in. The PC refuses a deck
 * holding a kind outside [KINDS], or a character its face cannot draw, at the raise and in words (the asker is a program
 * and can rewrite). P6b and P6d extend [KINDS] as [Block] grows.
 */
object DeckVocabulary {
    val KINDS: Set<String> = setOf("heading", "para", "kv", "rule", "item", "quote", "mono", "table", "chart", "image")
    /** POP P6d: the most rows a chart holds — a pixel each across the card's body at 100 % ([BodyText.CHART_W]). */
    const val MAX_CHART_ROWS = BodyText.CHART_W
    /** The box's title band. */
    val TITLE_FACE = FontSpec(Face.SYSTEM, 13, bold = true)
    /** The body's lines and the rows. */
    val BODY_FACE = FontSpec(Face.SYSTEM, 17)

    /** POP P6aF (D206 point 3): every face the glasses may draw a deck's words in — each of [Face.entries], plain and bold.
     *  The chrome follows his Global `Font`, which he may change after the PC took a deck (decks are kept), so a deck is
     *  held against all of them at the PC, once. */
    val FACES: List<FontSpec> = Face.entries.flatMap { f -> listOf(false, true).map { b -> FontSpec(f, BODY_FACE.sizePx, bold = b) } }

    /** What [strings] hold that a face of [FACES] cannot draw, by [covers] (the platform's own check): each character, in the
     *  order met, with the faces that lack it; a control code (no face draws one) with none. Empty when every face draws all. */
    fun missing(strings: Iterable<String>, covers: (String, FontSpec) -> Boolean): Map<Int, List<FontSpec>> {
        val out = LinkedHashMap<Int, List<FontSpec>>()
        val seen = HashSet<Int>()
        for (s in strings) {
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                i += Character.charCount(cp)
                if (!seen.add(cp)) continue
                val c = String(Character.toChars(cp))
                val lack = if (cp < 0x20 || cp == 0x7F) emptyList() else FACES.filter { !covers(c, it) }
                if (cp < 0x20 || cp == 0x7F || lack.isNotEmpty()) out[cp] = lack
            }
        }
        return out
    }

    /** [f] as the refusal names it: its family, and "bold" where it is. */
    fun name(f: FontSpec): String = f.face.family + if (f.bold) " bold" else ""
}

/** A body's words in one line: what a notice says where the deck could not open. */
fun List<Block>.said(): String = map { it.words() }.filter { it.isNotEmpty() }.joinToString(" · ")

/** POP P5: what an ask's choice row draws before its words ([BodyText.row]) — a check (several may be ticked) or a radio (one). */
enum class RowMark { NONE, CHECK, CHECKED, RADIO, RADIOED }

/** One line of a laid-out body ([BodyText.lines]): [text] from the left — [indent] px in at [level] — and [value] at the right end.
 *  POP P6b: [mark] draws a list item's bullet before it, [bar] a quote's rule at the body's left; [face] is the line's own face
 *  (a code line's mono), null the body's. */
class BodyLine(val text: String, val level: Int, val indent: Int = 0, val value: String = "", val rule: Boolean = false,
               val mark: Boolean = false, val bar: Boolean = false, val face: FontSpec? = null,
               /** POP P6d: [value]'s level; flat [fills] inside the line (a chart's bar, a gauge's track); [art]'s [slice]. */
               val valueLevel: Int = Level.BODY, val fills: List<Fill> = emptyList(), val art: Art? = null, val slice: Int = 0)

/** POP P6d: a flat fill inside a body line, [x] from the body's left and [y] from the line's top. */
class Fill(val x: Int, val y: Int, val w: Int, val h: Int, val level: Int)

/** POP P6d (D217 ruling 2): pixels laid over [lines] lines of the body, each line drawing its own pitch-tall slice — a block with
 *  its own height, scrolled by the same notch as text: a line chart's [plot], drawn with the card, or a picture's [image], whose
 *  pixels come after it (until then its place says its words, [said] each wrapped at the card's width). */
class Art(val lines: Int, private val plot: Gray8? = null, val image: Block.Image? = null, val said: Map<String, List<String>> = emptyMap()) {
    fun pixels(): Gray8? = plot ?: image?.pixels
}

/**
 * A popover's body and rows (D96 item 10). The body: whole, its case kept, one pitch; lines past those in sight are reached by the
 * cursor's walk ([walk]), and the box's bottom rule says where in them it is ([scrollRule]). [ink] maps a level to what the surface
 * draws it at (a notice's before its focus).
 */
class BodyText(private val text: TextRasterizer) {
    val font = DeckVocabulary.BODY_FACE
    private val fDetail = FontSpec(Face.SYSTEM, 13)

    /** The body face's MEASURED ink, `ascent + descent`: the height of a row's record (`CachedText`). */
    private fun ink(): Int = text.metrics(font).let { it.ascent + it.descent }

    /** MEASURED from the chrome face, even (the box is a damage rect) and never under its ink: 24 at the design's floor, the ink rounded
     *  UP above it. POP P7c: rounded down, an odd ink (Clear Sans 17 inks 25, measured) left each row's record one px inside the next
     *  row's, and a cached rect's growth climbed the box a row a pass and gave up — the rows went as pixels (`CLAUDE.md`: a band is
     *  sized from the face's measured ink). */
    fun pitch(): Int = maxOf(24, (ink() + 1) / 2 * 2)

    /** POP P7c: what a box's width grows by with the face (review §29, [MenuSurface]'s width): the ink on the grid rounded DOWN, as the
     *  width has read it since — the row of gap the pitch adds over an odd ink is not a larger face. */
    fun faceH(): Int = maxOf(24, ink() / 2 * 2)

    /** [s] as it is drawn: each paragraph substituted (a character the face lacks, a control code, becomes its `?`), '\n' kept. */
    private fun drawn(s: String): String = s.split('\n').joinToString("\n") { Draw.dynamic(text, it, font) }

    /**
     * [blocks] at the width [w], wrapped on the string [paint] DRAWS (R3, review 2 2A-1), '\n' kept for the wrap. A raw wrap
     * measured a joiner as 0 px; drawn as an 8 px `?`, a line that filled the width came back wider and `Draw.fit` cut its tail, on
     * no other line.
     */
    fun lines(blocks: List<Block>, w: Int): List<BodyLine> {
        val mono by lazy { monoFace() }
        fun wrapped(s: String, lv: Int, indent: Int = 0) = Wrap.wrap(drawn(s), font, text, w - indent).map { BodyLine(it, lv, indent) }
        fun kv(key: String, value: String): List<BodyLine> = drawn(value).let { v ->
            if ('\n' !in v && kvWidth(key, value) <= w) listOf(BodyLine(drawn(key), Level.MID, value = v))
            else wrapped(key, Level.MID) + wrapped(value, Level.BODY, KV_INDENT)
        }
        return blocks.flatMap { b ->
            when (b) {
                is Block.Text -> wrapped(b.text, Level.BODY)
                is Block.Heading -> wrapped(b.text, Level.HEAD)
                is Block.Kv -> kv(b.key, b.value)
                Block.Rule -> listOf(BodyLine("", Level.FAINT, rule = true))
                is Block.Item -> item(b, w)
                is Block.Quote -> wrapped(b.text, Level.BODY, QUOTE_INDENT).map { BodyLine(it.text, it.level, it.indent, bar = true) }
                is Block.Mono -> monoLines(b.text, w, mono).map { BodyLine(it, Level.BODY, face = mono) }
                is Block.Table -> if (b.rows.isEmpty()) wrapped(b.header.joinToString(" · "), Level.MID)
                    else b.rows.flatMapIndexed { i, r ->
                        (if (i > 0) listOf(BodyLine("", Level.FAINT, rule = true)) else emptyList()) +
                            b.header.indices.flatMap { c -> kv(b.header[c], r.getOrElse(c) { "" }) }
                    }
                is Block.Chart -> chart(b, w, { k, v -> kv(k, v) }, { t, lv -> wrapped(t, lv) })
                is Block.Image -> picture(b) { t -> wrapped(t, Level.DIM).map { it.text } }
            }
        }
    }

    /**
     * POP P6d (D217 ruling 3): a chart's lines at the width [w], its words and digits the deck's own, drawn as text (the cached
     * path where `Cached text` is on), its marks flat fills of the 16 grays. `bars`: a bar a line — its label, the bar and its
     * value beside each other where the widest label takes at most two fifths of the width and a bar keeps [MIN_BAR] px; else
     * each label and value as a figure beside its name ([kv]) with the bar on a line under it, the whole width. A bar runs from
     * zero to its value over the scale from the least of zero and the values to the greatest; one that is not zero is a pixel
     * at least. `line`: the highest value, the plot ([PLOT_LINES] lines, the values in order across the width, the last one
     * marked), the lowest value, then the first and the last value beside their labels. `gauge`: the value beside its label,
     * the track with the value's share filled, the scale's two ends.
     */
    /** POP P6d (D217 ruling 4): a picture's place — as many lines as its height takes (or as its longest words wrap to, where
     *  more), held from the first paint, so its pixels landing move no line. */
    private fun picture(b: Block.Image, wrapped: (String) -> List<String>): List<BodyLine> {
        val said = Block.Image.WORDS.associateWith(wrapped)
        val art = Art(maxOf((b.h + pitch() - 1) / pitch(), said.values.maxOf { it.size }, 1), image = b, said = said)
        return List(art.lines) { BodyLine("", Level.DIM, art = art, slice = it) }
    }

    private fun chart(b: Block.Chart, w: Int, kv: (String, String) -> List<BodyLine>, wrapped: (String, Int) -> List<BodyLine>): List<BodyLine> {
        val p = pitch()
        val barH = p / 2
        val barY = (p - barH) / 2 - 2
        fun span(lo: Double, hi: Double, v: Double, from: Int, room: Int): Pair<Int, Int> {
            if (hi <= lo) return from to 0
            val z = from + Math.round((0.0.coerceIn(lo, hi) - lo) / (hi - lo) * room).toInt()
            val e = from + Math.round((v - lo) / (hi - lo) * room).toInt()
            val len = kotlin.math.abs(e - z).let { if (it == 0 && v != 0.0 && v.coerceIn(lo, hi) != 0.0) 1 else it }
            return (if (e >= z) z else z - len) to len
        }
        return when (b.form) {
            Block.Chart.BARS -> {
                val lo = minOf(0.0, b.numbers.min())
                val hi = maxOf(0.0, b.numbers.max())
                val shown = b.values.map { drawn(b.shown(it)) }
                val labelW = b.labels.maxOf { text.measure(drawn(it), font) }
                val valueW = shown.maxOf { text.measure(it, font) }
                val room = w - labelW - valueW - 2 * CHART_GAP
                if (labelW <= w * 2 / 5 && room >= MIN_BAR) b.labels.indices.map { i ->
                    val (x, len) = span(lo, hi, b.numbers[i], labelW + CHART_GAP, room)
                    BodyLine(drawn(b.labels[i]), Level.MID, value = shown[i], fills = listOf(Fill(x, barY, len, barH, Level.MID)))
                } else b.labels.indices.flatMap { i ->
                    val (x, len) = span(lo, hi, b.numbers[i], 0, w)
                    kv(b.labels[i], b.shown(b.values[i])) + BodyLine("", Level.MID, fills = listOf(Fill(x, barY, len, barH, Level.MID)))
                }
            }
            Block.Chart.LINE -> {
                val hiAt = b.numbers.indices.maxBy { b.numbers[it] }
                val loAt = b.numbers.indices.minBy { b.numbers[it] }
                val plot = Art(PLOT_LINES, plot(b.numbers, w, PLOT_LINES * p))
                wrapped(b.shown(b.values[hiAt]), Level.DIM) + (0 until PLOT_LINES).map { BodyLine("", Level.MID, art = plot, slice = it) } +
                    wrapped(b.shown(b.values[loAt]), Level.DIM) + kv(b.labels.first(), b.shown(b.values.first())) +
                    kv(b.labels.last(), b.shown(b.values.last()))
            }
            else -> {
                val (x, len) = span(b.low!!, b.high!!, b.numbers[0], 0, w)
                val track = listOf(Fill(0, p / 2 - 3, w, 2, Level.DIM), Fill(x, barY, len, barH, Level.MID))
                val ends = drawn(b.min!!) to drawn(b.max!!)
                kv(b.labels[0], b.shown(b.values[0])) + BodyLine("", Level.MID, fills = track) +
                    (if (text.measure(ends.first, font) + KV_GAP + text.measure(ends.second, font) <= w)
                        listOf(BodyLine(ends.first, Level.DIM, value = ends.second, valueLevel = Level.DIM))
                    else wrapped(b.min!!, Level.DIM) + wrapped(b.max!!, Level.DIM))
            }
        }
    }

    /** POP P6d: a line chart's plot, [w] by [h]: [v] in order across the width (the first at the left edge, the last at the right),
     *  the highest at the top and the lowest at the bottom ([PLOT_PAD] in from each), joined by a 2 px line, the last marked. */
    private fun plot(v: List<Double>, w: Int, h: Int): Gray8 {
        val g = Gray8(w, h)
        val lo = v.min()
        val hi = v.max()
        val inner = h - 1 - 2 * PLOT_PAD
        fun x(i: Int) = 1 + (i.toLong() * (w - 3) / (v.size - 1)).toInt()
        fun y(i: Int) = PLOT_PAD + if (hi > lo) Math.round((hi - v[i]) / (hi - lo) * inner).toInt() else inner / 2
        g.fillRect(0, h - 2, w, 1, Level.FAINT)                       // the plot's floor
        for (i in 1 until v.size) g.line(x(i - 1), y(i - 1), x(i), y(i), Level.MID, width = 2)
        g.fillRect(x(v.size - 1) - 2, y(v.size - 1) - 2, 4, 4, Level.BODY)
        return g
    }

    /** POP P6b: a list item's lines — the bullet's room (or an ordered item's marker) [ITEM_MARK] in from its depth's indent, its
     *  words wrapped beside it and every further line hung under the words. */
    private fun item(b: Block.Item, w: Int): List<BodyLine> {
        val base = (b.depth - 1).coerceIn(0, MAX_DEPTH) * ITEM_STEP
        val m = ORDERED.matchEntire(b.text)
        if (m == null) return Wrap.wrap(drawn(b.text), font, text, w - base - ITEM_MARK)
            .mapIndexed { i, s -> BodyLine(s, Level.BODY, base + ITEM_MARK, mark = i == 0) }
        val marker = drawn(m.groupValues[1] + " ")
        val mw = text.measure(marker, font)
        // the marker and the words' first line are measured apart: two pixels kept for the join, so the line never passes its room
        return Wrap.wrap(drawn(m.groupValues[2]), font, text, maxOf(1, w - base - mw - 2))
            .mapIndexed { i, s -> if (i == 0) BodyLine(marker + s, Level.BODY, base) else BodyLine(s, Level.BODY, base + mw) }
    }

    /** POP P6b: the mono face at the largest size up to the body's whose MEASURED ink fits the body's pitch — the body's lines are
     *  one pitch, so a code line stands in it like any other. */
    fun monoFace(): FontSpec {
        val p = pitch()
        var s = font.sizePx
        while (s > MONO_MIN && text.metrics(FontSpec(Face.MONO, s)).let { it.ascent + it.descent } > p) s--
        return FontSpec(Face.MONO, s)
    }

    /** POP P6b: [s]'s lines in [f], each wrapped at [w] (nothing cut): a line wider than [w] breaks after its last space that leaves
     *  more than its indent on the line, else at the last character that fits; its spaces are kept. */
    internal fun monoLines(s: String, w: Int, f: FontSpec): List<String> {
        val out = ArrayList<String>()
        for (raw in s.split('\n')) {
            val line = Draw.dynamic(text, raw, f)
            if (line.isEmpty()) { out += ""; continue }
            var left = line.codePointCount(0, line.length)   // the rest's code points: the rest is line[p, end)
            var p = 0
            while (p < line.length) {
                // POP P6bF (review item 7): the longest head of the rest that fits, by the search as it was over every code point of
                // the rest — but a head is measured only inside a window that grows until it measures past TWICE the width: no
                // longer head comes back from there (a head is not always narrower than a longer one: AWT kerns a string holding a
                // combining mark), so one past the window is answered "does not fit" unmeasured. It measured its whole rest a line
                // at a time; the same lines now (`WrapWindowTest`)
                val bounds = ArrayList<Int>()            // the rest's code point ends, as far as the window reaches
                var e = p
                var whole = false
                while (true) {
                    val target = bounds.size.coerceAtLeast(MONO_HEAD / 2) * 2
                    while (bounds.size < target && e < line.length) { e += Character.charCount(line.codePointAt(e)); bounds += e - p }
                    val m = text.measure(line.substring(p, e), f)
                    if (e == line.length) { whole = m <= w; break }
                    if (m > 2 * w) break
                }
                if (whole) { out += line.substring(p); break }
                // at least one character (progress is guaranteed)
                var a = 0; var z = left - 1; var fit = bounds[0]
                while (a <= z) {
                    val k = (a + z) / 2
                    if (k < bounds.size && text.measure(line.substring(p, p + bounds[k]), f) <= w) { fit = bounds[k]; a = k + 1 } else z = k - 1
                }
                var indent = 0
                while (indent < fit && line[p + indent] == ' ') indent++
                var sp = fit - 1
                while (sp >= 0 && line[p + sp] != ' ') sp--
                val cut = if (sp >= indent && sp + 1 < fit) sp + 1 else fit
                out += line.substring(p, p + cut)
                left -= line.codePointCount(p, p + cut)
                p += cut
            }
        }
        return out
    }

    /** The widest of [blocks], unwrapped. */
    fun width(blocks: List<Block>): Int = blocks.maxOf(::widthOf)
    private fun widthOf(b: Block): Int = when (b) {
        is Block.Kv -> kvWidth(b.key, b.value)
        is Block.Table -> b.rows.flatMap { r -> b.header.indices.map { c -> kvWidth(b.header[c], r.getOrElse(c) { "" }) } }.maxOrNull()
            ?: text.measure(drawn(b.words()), font)
        is Block.Item -> (b.depth - 1).coerceIn(0, MAX_DEPTH) * ITEM_STEP + ITEM_MARK + text.measure(drawn(b.text), font)
        is Block.Quote -> QUOTE_INDENT + text.measure(drawn(b.text), font)
        is Block.Mono -> monoFace().let { f -> b.text.split('\n').maxOf { text.measure(Draw.dynamic(text, it, f), f) } }
        is Block.Chart -> CHART_W
        is Block.Image -> b.w
        else -> drawn(b.words()).split('\n').maxOf { text.measure(it, font) }
    }
    private fun kvWidth(key: String, value: String): Int = text.measure(drawn(key), font) + KV_GAP + text.measure(drawn(value), font)

    /** The lines from [scroll] on, [visible] of them, the first's top at [y]; none that passes [bottom] (an unfurl's step).
     *  FITTED, not drawn raw: the wrap already fits the width, and the fit is what makes a residue impossible rather than a
     *  matter of the two widths agreeing (review 2026-09-03). Returns how many were drawn. POP P6e: [landed], the picture lines
     *  drawn by their index in [lines] (null: all). */
    fun paint(g: Gray8, x: Int, y: Int, w: Int, lines: List<BodyLine>, scroll: Int, visible: Int, bottom: Int, ink: (Int) -> Int = { it },
              landed: Set<Int>? = null): Int {
        val pitch = pitch()
        var n = 0
        while (n < visible && scroll + n < lines.size && y + n * pitch + pitch - 4 <= bottom) {
            val l = lines[scroll + n]
            val top = y + n * pitch
            val f = l.face ?: font
            val art = l.art
            if (l.rule) g.fillRect(x, top + pitch / 4 * 2, w, 2, ink(l.level))
            else if (art != null) {
                // POP P6d: the line's own slice of the block's pixels, centred in the body
                // POP P6d: a picture's line before its pixels came says its words; one whose pixels have not landed is held blank
                val px = art.pixels()
                val y0 = l.slice * pitch
                if (px == null) art.said[art.image?.say]?.getOrNull(l.slice)?.let { t ->
                    Draw.fit(g, text, x, top, Draw.dynamic(text, t, font), ink(Level.DIM), font, w, ink(Level.DIM))
                } else if ((art.image == null || landed == null || scroll + n in landed) && y0 < px.h)
                    g.blit(px, Rect(0, y0, minOf(px.w, w), minOf(pitch, px.h - y0, bottom - top)), x + maxOf(0, (w - px.w) / 2), top)
            } else Draw.fit(g, text, x + l.indent, top, Draw.dynamic(text, l.text, f), ink(l.level), f, w - l.indent, ink(Level.DIM))
            for (r in l.fills) g.fillRect(x + r.x, top + r.y, r.w, r.h, ink(r.level))
            if (l.value.isNotEmpty()) Draw.right(g, text, x + w, top, l.value, ink(l.valueLevel), font)
            // POP P6b: drawn, never a glyph (SYM002): a bullet at the middle of the words' ink, a quote's rule down its line
            if (l.mark) g.fillRect(x + l.indent - ITEM_MARK + 4, top + text.metrics(font).ascent * 2 / 3 - 2, 4, 4, ink(Level.MID))
            if (l.bar) g.fillRect(x + 2, top, 2, minOf(pitch, bottom - top), ink(Level.DIM))
            n++
        }
        return n
    }

    /**
     * One row of a box at [x], [w] wide, its words' top at [y]: the cursor's lead mark and bright label ([selected]), a row that does
     * not act at the rest level, the [detail] at the right. Every string is DYNAMIC (file names, torrent names, tracker text):
     * sanitized against THIS surface's rasterizer and the exact spec it draws with (review 2026-09-01 R2-W6). POP P5: an ask's
     * choice draws its [mark] before its words ([MARK_W] of the row's room); [cont] is a wrapped row's next line — its words only,
     * at the first line's level and indent; [lead] the cursor's mark (POP P5F: also on a tall row's first line in sight).
     */
    fun row(g: Gray8, x: Int, y: Int, w: Int, label: String, detail: String, selected: Boolean, enabled: Boolean, ink: (Int) -> Int = { it },
            mark: RowMark = RowMark.NONE, cont: Boolean = false, lead: Boolean = selected && !cont) {
        if (lead) Icons.tri(g, x + 6, y + 4, 11, ink(Level.MID))      // focus as brightness plus a small drawn lead mark
        val markW = if (mark == RowMark.NONE) 0 else MARK_W
        // the detail is CAPPED to half the box (review 2026-09-01 F2): an unbounded right-align walked left past the box,
        // painting outside the damage rect and the plane-0 region — undamaged composed ink the mirror check cannot see,
        // shipped as garbage later
        val full = if (detail.isEmpty()) "" else Draw.dynamic(text, detail, fDetail)
        val shown = if (full.isEmpty()) "" else fitEnd(full, fDetail, (w / 2 - 12).coerceAtLeast(0))
        // a detail cut at its HEAD gets the drawn continuation mark on that edge (review §29, the live walk: "nothing queued"
        // read "othing queued" at 130 % with nothing to say it was cut — the §2.4 r3 rule applies to the tail-keeping fit too)
        val cut = shown.length < full.length
        val taken = if (shown.isEmpty()) 0 else text.measure(shown, fDetail) + 8 + (if (cut) 12 else 0)
        val lv = when { !enabled -> Level.REST; selected -> Level.HEAD; else -> Level.BODY }
        // drawn, never a glyph (SYM002; `POPOVER.md` §3.5): a check's box, a radio's diamond, filled when ticked
        if (!cont && mark != RowMark.NONE) {
            val on = mark == RowMark.CHECKED || mark == RowMark.RADIOED
            if (mark == RowMark.CHECK || mark == RowMark.CHECKED) Icons.check(g, x + 20, y + 4, MARK_D, on, ink(lv))
            else Icons.radio(g, x + 20, y + 3, MARK_D + 2, on, ink(lv))
        }
        Draw.fit(g, text, x + 20 + markW, y, Draw.dynamic(text, label, font), ink(lv), font, w - 28 - markW - taken, ink(Level.DIM))
        if (shown.isNotEmpty()) {
            val dlv = ink(if (selected) Level.MID else Level.DIM)
            Draw.right(g, text, x + w - 8, y + 4, shown, dlv, fDetail)
            if (cut) Icons.tri(g, x + w - 8 - text.measure(shown, fDetail) - 4, y + 9, 11, dlv, left = true)
        }
    }

    /** Fit [s] into [maxW] keeping its END (a path/name's tail is the
     *  distinctive part); the caller's row label carries the mark. Cuts on
     *  CODE-POINT boundaries — takeLast on a char index split surrogate
     *  pairs — and binary-searches the fit (log-n measures per paint, was
     *  n² for a long path detail) (R2#20a). */
    private fun fitEnd(s: String, f: FontSpec, maxW: Int): String {
        if (maxW <= 0) return ""
        if (text.measure(s, f) <= maxW) return s
        val bounds = ArrayList<Int>(s.length + 1)
        var i = 0
        while (i < s.length) { bounds.add(i); i += Character.charCount(s.codePointAt(i)) }
        bounds.add(s.length)
        // the tail from bounds[m]: width is monotone in m, so binary-search
        // the SMALLEST start whose tail fits (empty tail always fits)
        var best = s.length
        var a = 0
        var b = bounds.size - 1
        while (a <= b) {
            val m = (a + b) / 2
            if (text.measure(s.substring(bounds[m]), f) <= maxW) { best = bounds[m]; b = m - 1 } else a = m + 1
        }
        return s.substring(best)
    }

    companion object {
        /** Between a key and its value on one line, at least; how far in a value that has its own lines stands. */
        private const val KV_GAP = 12
        private const val KV_INDENT = 16
        /** POP P6b: a list item's bullet room, each level of depth's step (the deepest drawn as [MAX_DEPTH] + 1), a quote's indent
         *  from its rule, and the least mono size before the box's width is the code's only bound. */
        const val ITEM_MARK = 16
        const val ITEM_STEP = 16
        const val MAX_DEPTH = 3
        const val QUOTE_INDENT = 12
        private const val MONO_MIN = 10
        /** POP P6bF: [monoLines]' first window, in code points; it doubles until it measures past twice the width. */
        private const val MONO_HEAD = 32
        /** POP P6d: a chart asks the card's width at 100 % (the confirm's 320 less its margins); a bar keeps [MIN_BAR] px beside
         *  its label and value, [CHART_GAP] apart; a line chart's plot is [PLOT_LINES] lines tall, its values [PLOT_PAD] in from
         *  its top and bottom. */
        const val CHART_W = 304
        const val MIN_BAR = 48
        const val CHART_GAP = 8
        const val PLOT_LINES = 4
        private const val PLOT_PAD = 3
        /** An ordered item's marker, kept as its first words by the PC's parse (P6aF): "1. ", "2) ". */
        private val ORDERED = Regex("^(\\d{1,9}[.)]) (.*)$", RegexOption.DOT_MATCHES_ALL)

        /** The box's bottom rule carries the scroll position within the message (§4.5): nothing where every line is in sight. */
        fun scrollRule(g: Gray8, box: Rect, scroll: Int, visible: Int, lines: Int, lv: Int) {
            if (lines <= visible) return
            val span = box.w * visible / lines
            g.fillRect(box.x + ((box.w - span) * (scroll.toDouble() / (lines - visible))).toInt(), box.bottom - 2, span, 2, lv)
        }

        /** The cursor's row while it walks the body's hidden lines: on the body, no row marked. */
        const val ON_BODY = -1

        /** POP P5: a marked row's words stand this far right of an unmarked row's; the mark is [MARK_D] square. */
        const val MARK_W = 20
        const val MARK_D = 12

        /**
         * R4 (`POPOVER.md` §3.5: "Scroll moves the row cursor … or scrolls the body"): one walk over the body's [hidden]
         * lines — each a scroll position, top first — and then the [rows], wrapping at both ends. A body that fits adds no
         * stop; one with no rows (a deck) stops at its ends. Takes and returns (row, scroll).
         */
        fun walk(row: Int, scroll: Int, delta: Int, hidden: Int, rows: Int): Pair<Int, Int> {
            if (rows == 0) return ON_BODY to (scroll + delta).coerceIn(0, hidden)
            val stops = if (hidden > 0) hidden + 1 else 0
            val next = ((if (row == ON_BODY) scroll else stops + row) + delta).mod(stops + rows)
            return if (next < stops) ON_BODY to next else (next - stops) to scroll
        }
    }
}

/**
 * DECK (`POPOVER.md` §3.1; D96 item 11): blocks to read and nothing to choose — no row, so nothing in it looks selectable. A spec of
 * the menu's surface, so it opens, dims and closes as a menu does ([ShellServices.openMenu]); [PopoverKind.DECK] on the stack. A
 * notch moves its body by a line, a tap closes it as a double-tap does. [title] and the keys are our own words: one the face
 * cannot draw refuses the spawn ([MenuSurface.requireFits]); the rest is data, and a character the face lacks shows as `?`.
 *
 * POP P6b: [data] — a card from an agent (`DeckDoc`): its title and keys are its words, not ours, so a character the face lacks
 * shows as `?` there too, and nothing refuses the card for it (a title wider than the widest box is the shell's to move:
 * `Shell.cardSpec`).
 */
class DeckSpec(title: String, blocks: List<Block>, val data: Boolean = false) :
    MenuSurface.Spec(title, emptyList(), onCommit = {}, body = blocks)
