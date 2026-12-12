package wm.damage.desktop

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import wm.damage.core.app.Deck
import wm.damage.core.app.DeckRefused
import wm.damage.core.app.NoticeAsk
import wm.damage.core.app.NoticeChoice
import wm.damage.core.shell.DeckVocabulary
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P6a (`POPOVER.md` §5.1; D201 L5–L7, L11): a deck as a Claude Code session sends it, `deck.v1` (JSON), parsed on the
 * PC into `CONTRACT.md` §3.2's document — its blocks in Feed's shape (`FeedScopes.block`: `{id, kind, level?, spans[{text,
 * marks, href?}]}`) — and, when it carries rows, the ask the record holds ([Deck], the door's: `app/Decks.kt`). The WHOLE form is parsed: `id`, `thread?`,
 * `title`, `blocks?` (`markdown` · `kv` · `chart` · `image`), `rows?` (`check` · `radio` · `text` · `done`); a field the
 * form does not know is refused by name, never ignored. A parsed deck is then held against what the glasses draw today
 * ([DeckVocabulary.KINDS]: a kind outside it is refused, named) and against the faces (a character a face cannot draw is
 * refused, named; never shown as `?`). Every refusal is collected and said at once, in words: the asker is a program and
 * rewrites. Nothing here is cut: a string that does not fit the glasses is theirs to wrap or scroll.
 */

object DeckParse {
    private val ID_RULE = Deck.ID_RULE
    private val DECK_FIELDS = setOf("id", "thread", "title", "blocks", "rows")
    private val WHY_NOT = mapOf(
        "widthCap" to "a card's width is his Settings row (Claude's `Popover width`); there is no width field",
        "notify" to "every deck is raised as a notice whose tap opens it; leave the field out",
    )
    private val BLOCK_FIELDS = mapOf(
        "markdown" to setOf("t", "md"), "kv" to setOf("t", "rows"), "chart" to setOf("t", "kind", "unit", "rows", "min", "max"),
        "image" to setOf("t", "path"),
    )
    private val CHARTS = setOf("bars", "line", "gauge")
    private val ROW_FIELDS = mapOf("check" to setOf("t", "id", "label"), "radio" to setOf("t", "id", "label"),
        "text" to setOf("t", "id", "label"), "done" to setOf("t"))

    /**
     * [src] as a [Deck], or [DeckRefused] with every reason. [covers] (a face covers a string) is asked for every drawn string
     * against every face of [DeckVocabulary.FACES]; null skips the kinds' and the faces' checks (a stored deck read again,
     * already taken once).
     */
    fun parse(src: JsonObject, covers: ((String, FontSpec) -> Boolean)?): Deck {
        val no = ArrayList<String>()
        for (k in src.keys - DECK_FIELDS) no += "deck.v1 has no field '$k'" + (WHY_NOT[k]?.let { ": $it" } ?: " (a field the form does not know is refused, never ignored)")
        val id = text(src, "id")
        if (id == null) no += "'id' is required, as text ($ID_RULE)"
        else if (!Deck.validId(id)) no += "'id' \"$id\" is not $ID_RULE"
        val thread = if (src.containsKey("thread")) text(src, "thread").also {
            if (it == null || !Deck.validId(it)) no += "'thread' must be $ID_RULE"
        } else id
        val title = text(src, "title")
        if (title.isNullOrBlank()) no += "'title' is required, as text that is not blank"
        val blocks = ArrayList<JsonObject>()
        val raw = src["blocks"]
        if (raw != null && raw !is JsonArray) no += "'blocks' is a list"
        for ((i, b) in (raw as? JsonArray).orEmpty().withIndex()) block(i, b, blocks, no)
        val pictures = blocks.count { kindOf(it) == "image" }
        if (pictures > Deck.MAX_PICTURES)        // POP P6d (D217 ruling 4): each is read, kept and sent; the skill says two or three
            no += "$pictures images; a card holds at most ${Deck.MAX_PICTURES}: keep the ones he needs to see"
        val ask = src["rows"]?.let { rows(it, no) }
        if (no.isNotEmpty()) throw DeckRefused(no)
        val deck = Deck(id!!, thread!!, title!!, blocks.mapIndexed { i, b -> JsonObject(mapOf("id" to JsonPrimitive("b$i")) + b) }, ask, src)
        if (covers != null) {
            for (k in deck.blocks.map { kindOf(it) }.distinct()) if (k !in DeckVocabulary.KINDS)
                no += "the glasses draw no '$k' block yet (they draw ${DeckVocabulary.KINDS.joinToString()})"
            // every face the glasses may draw it in, plain and bold (D206 point 3): his Global `Font` may change after a deck is kept
            val strings = listOf(deck.title) + deck.blocks.flatMap { drawn(it) } + ask?.let { a -> a.choices.map { it.label } + listOfNotNull(a.text) }.orEmpty()
            val missing = DeckVocabulary.missing(strings, covers).map { (cp, lack) ->
                val u = "U+%04X".format(cp)
                when {
                    cp < 0x20 || cp == 0x7F -> "$u (a control code)"
                    lack.size == DeckVocabulary.FACES.size -> String(Character.toChars(cp)) + " ($u) in any face"
                    else -> String(Character.toChars(cp)) + " ($u) in ${lack.joinToString(", ") { DeckVocabulary.name(it) }}"
                }
            }
            if (missing.isNotEmpty()) no += "the glasses' faces cannot draw ${missing.joinToString("; ")}: write it with other characters " +
                "(a deck is drawn in the face his Settings choose, plain or bold: ${Face.entries.joinToString { it.family }})"
            if (no.isNotEmpty()) throw DeckRefused(no)
        }
        return deck
    }

    // ---- blocks ----

    private fun block(i: Int, e: JsonElement, out: MutableList<JsonObject>, no: MutableList<String>) {
        val b = e as? JsonObject
        val t = b?.let { text(it, "t") }
        val fields = t?.let { BLOCK_FIELDS[it] }
        if (b == null || fields == null) {
            no += "block $i: 't' is one of ${BLOCK_FIELDS.keys.joinToString()}"
            return
        }
        for (k in b.keys - fields) no += "block $i ($t) has no field '$k'"
        when (t) {
            "markdown" -> {
                val md = text(b, "md")
                if (md == null) no += "block $i (markdown): 'md' is required, as text"
                else try {
                    out += markdown(md)
                } catch (x: IllegalArgumentException) {
                    no += "block $i (markdown): ${x.message}"
                }
            }
            "kv" -> pairs(i, t, b["rows"], no)?.let { rows ->
                for ((k, v) in rows) out += buildJsonObject { put("kind", "kv"); put("key", k); put("value", v) }
            }
            "chart" -> chart(i, b, out, no)
            "image" -> {
                val path = text(b, "path")
                if (path == null || !path.startsWith("/")) no += "block $i (image): 'path' is an absolute path"
                else out += buildJsonObject { put("kind", "image"); put("path", path) }
            }
        }
    }

    /**
     * POP P6d (D217 ruling 3): a chart drawn from the deck's own numbers — each kept as the deck wrote it (its JSON literal: the
     * glasses draw those digits, never a rounding of them). What cannot be drawn is refused in words, never drawn as something
     * else: a value that is not a number, a chart of no rows, more rows than the card's width holds at a pixel each
     * ([DeckVocabulary.MAX_CHART_ROWS]), a line of one value, a gauge that is not one value inside its `min` and `max`.
     */
    private fun chart(i: Int, b: JsonObject, out: MutableList<JsonObject>, no: MutableList<String>) {
        val kind = text(b, "kind")
        val before = no.size
        if (kind !in CHARTS) no += "block $i (chart): 'kind' is one of ${CHARTS.joinToString()}"
        val unit = if (b.containsKey("unit")) text(b, "unit").also { if (it == null) no += "block $i (chart): 'unit' is text" } else null
        val raw = b["rows"] as? JsonArray
        val rows = raw?.map { r ->
            val p = r as? JsonArray
            val label = (p?.getOrNull(0) as? JsonPrimitive)?.takeIf { it.isString }?.content
            val n = number(p?.getOrNull(1))
            if (p?.size != 2 || label == null || n == null) null else label to n
        }
        val max = DeckVocabulary.MAX_CHART_ROWS
        when {
            rows == null || rows.isEmpty() || rows.any { it == null } ->
                no += "block $i (chart): 'rows' is a list of [label, number], at least one, every number written out as a JSON number"
            rows.size > max -> no += "block $i (chart): ${rows.size} rows; a chart holds at most $max (a pixel each across the card)"
            kind == "line" && rows.size < 2 -> no += "block $i (chart): a line has two rows at least"
            kind == "gauge" && rows.size != 1 -> no += "block $i (chart): a gauge has one row"
        }
        val scale = listOf("min", "max").filter { b.containsKey(it) }
        if (kind == "gauge") {
            val lo = number(b["min"])
            val hi = number(b["max"])
            val v = rows?.singleOrNull()?.second
            if (lo == null || hi == null) no += "block $i (chart): a gauge names its scale, 'min' and 'max', as JSON numbers"
            else if (lo.content.toDouble() >= hi.content.toDouble()) no += "block $i (chart): a gauge's 'min' is below its 'max'"
            else if (v != null && v.content.toDouble() !in lo.content.toDouble()..hi.content.toDouble())
                no += "block $i (chart): the gauge's value ${v.content} is outside its scale ${lo.content}..${hi.content}"
        } else if (kind in CHARTS && scale.isNotEmpty()) no += "block $i (chart): ${scale.joinToString(" and ") { "'$it'" }} belong to a gauge"
        if (no.size > before) return
        out += buildJsonObject {
            put("kind", "chart"); put("chart", kind); unit?.let { put("unit", it) }
            if (kind == "gauge") { put("min", b["min"]!!); put("max", b["max"]!!) }
            put("rows", buildJsonArray { for ((l, n) in rows!!.filterNotNull()) add(buildJsonArray { add(JsonPrimitive(l)); add(n) }) })
        }
    }

    /** A JSON number as the deck wrote it (its literal, kept), or null: text, `true`, a number past a double's range. */
    private fun number(e: JsonElement?): JsonPrimitive? =
        (e as? JsonPrimitive)?.takeIf { !it.isString && it.doubleOrNull?.isFinite() == true }

    private fun pairs(i: Int, t: String, e: JsonElement?, no: MutableList<String>): List<Pair<String, String>>? {
        val rows = (e as? JsonArray)?.map { r ->
            val p = r as? JsonArray
            val a = (p?.getOrNull(0) as? JsonPrimitive)?.takeIf { it.isString }?.content
            val b = (p?.getOrNull(1) as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (p?.size != 2 || a == null || b == null) null else a to b
        }
        if (rows == null || rows.isEmpty() || rows.any { it == null }) {
            no += "block $i ($t): 'rows' is a list of [text, text], at least one"
            return null
        }
        return rows.filterNotNull()
    }

    // ---- rows: the ask ----

    private fun rows(e: JsonElement, no: MutableList<String>): NoticeAsk? {
        val rows = e as? JsonArray
        if (rows == null) {
            no += "'rows' is a list"
            return null
        }
        val choices = ArrayList<NoticeChoice>()
        var text: String? = null
        val kinds = HashSet<String>()
        val ids = HashSet<String>()
        for ((i, r) in rows.withIndex()) {
            val o = r as? JsonObject
            val t = o?.let { text(it, "t") }
            val fields = t?.let { ROW_FIELDS[it] }
            if (o == null || fields == null) {
                no += "row $i: 't' is one of ${ROW_FIELDS.keys.joinToString()}"
                continue
            }
            for (k in o.keys - fields) no += "row $i ($t) has no field '$k'"
            kinds += t
            if (t == "done") {
                if (i != rows.size - 1) no += "row $i: 'done' is the last row, once"
                continue
            }
            val id = text(o, "id")
            val label = text(o, "label")
            if (id == null || !Deck.validId(id)) no += "row $i ($t): 'id' is $ID_RULE"
            else if (!ids.add(id)) no += "row $i ($t): the id \"$id\" is used twice"
            if (label.isNullOrBlank()) no += "row $i ($t): 'label' is required, as text that is not blank"
            if (id == null || label.isNullOrBlank()) continue
            if (t == "text") {
                if (text != null) no += "row $i: an ask takes one 'text' row"
                text = label
            } else choices += NoticeChoice(id, label)
        }
        if ("check" in kinds && "radio" in kinds) no += "an ask's choices are all 'check' (several may be picked) or all 'radio' (one)"
        if (choices.isEmpty() && text == null) no += "an ask offers a 'check' or 'radio' choice or a 'text' row"
        return NoticeAsk(choices, multi = "check" in kinds, text = text)
    }

    // ---- the markdown subset (`POPOVER.md` §5.1: headings, paragraphs, bullets, bold; tables; links as text) ----

    private val HEADING = Regex("^ {0,3}(#{1,6})\\s+(.*?)\\s*$")
    /** A heading's closing `#`s: only after a space ("## Done ##"); "C#" and "#12" are words, kept (D206 point 1). */
    private val CLOSING = Regex("\\s+#+$")
    private val RULE = Regex("^ {0,3}([-*_])(\\s*\\1){2,}\\s*$")
    private val ITEM = Regex("^(\\s*)([-*+]|\\d{1,9}[.)])\\s+(.*)$")
    private val QUOTE = Regex("^ {0,3}>\\s?(.*)$")
    private val FENCE = Regex("^ {0,3}(```|~~~)")
    private val TABLE_SEP = Regex("^\\s*\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?\\s*$")

    /** [md] as document blocks (no ids yet). A code block never closed throws [IllegalArgumentException]. */
    fun markdown(md: String): List<JsonObject> {
        val lines = md.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = ArrayList<JsonObject>()
        var i = 0
        fun startsBlock(l: String) = l.isBlank() || HEADING.matches(l) || RULE.matches(l) || ITEM.matches(l) ||
            QUOTE.matches(l) || FENCE.containsMatchIn(l) || l.trimStart().startsWith("|")
        while (i < lines.size) {
            val l = lines[i]
            when {
                l.isBlank() -> i++
                FENCE.containsMatchIn(l) -> {
                    val fence = FENCE.find(l)!!.groupValues[1]
                    val end = (i + 1 until lines.size).firstOrNull { lines[it].trimStart().startsWith(fence) }
                        ?: throw IllegalArgumentException("the code block opened at line ${i + 1} is never closed")
                    val code = lines.subList(i + 1, end).joinToString("\n") { it.replace("\t", "    ") }
                    out += spansBlock("mono", null, listOf(Span(code)))
                    i = end + 1
                }
                HEADING.matches(l) -> {
                    val m = HEADING.matchEntire(l)!!
                    out += spansBlock("heading", m.groupValues[1].length, inline(CLOSING.replace(m.groupValues[2], "")))
                    i++
                }
                RULE.matches(l) -> {
                    out += buildJsonObject { put("kind", "rule"); put("spans", JsonArray(emptyList())) }
                    i++
                }
                ITEM.matches(l) -> {
                    val m = ITEM.matchEntire(l)!!
                    val depth = m.groupValues[1].replace("\t", "    ").length / 2
                    // an ordered item keeps its marker as its first words ("1. Build"; "2024. A good year" loses nothing)
                    val marker = m.groupValues[2].takeIf { it[0].isDigit() }?.let { "$it " } ?: ""
                    val words = StringBuilder(marker + m.groupValues[3].trim())
                    i++
                    while (i < lines.size && !startsBlock(lines[i])) words.append(' ').append(lines[i].trim()).also { i++ }
                    out += spansBlock("item", depth + 1, inline(words.toString()))
                }
                QUOTE.matches(l) -> {
                    val words = ArrayList<String>()
                    while (i < lines.size && QUOTE.matches(lines[i])) words += QUOTE.matchEntire(lines[i])!!.groupValues[1].trim().also { i++ }
                    out += spansBlock("quote", null, inline(words.filter { it.isNotEmpty() }.joinToString(" ")))
                }
                l.trimStart().startsWith("|") && i + 1 < lines.size && TABLE_SEP.matches(lines[i + 1]) -> {
                    val header = cells(l)
                    val rows = ArrayList<List<String>>()
                    i += 2
                    while (i < lines.size && lines[i].trimStart().startsWith("|")) {
                        val c = cells(lines[i])
                        if (c.size > header.size) throw IllegalArgumentException(
                            "the table row at line ${i + 1} has ${c.size} cells, its header ${header.size}")
                        rows += c + List(header.size - c.size) { "" }
                        i++
                    }
                    out += buildJsonObject {
                        put("kind", "table")
                        put("header", buildJsonArray { for (h in header) add(JsonPrimitive(h)) })
                        put("rows", buildJsonArray { for (r in rows) add(buildJsonArray { for (c in r) add(JsonPrimitive(c)) }) })
                    }
                }
                else -> {
                    val words = StringBuilder(l.trim())
                    i++
                    while (i < lines.size && !startsBlock(lines[i])) words.append(' ').append(lines[i].trim()).also { i++ }
                    out += spansBlock("para", null, inline(words.toString()))
                }
            }
        }
        return out
    }

    /** A table line's cells, each as its words (marks are not kept in a cell). */
    private fun cells(l: String): List<String> {
        val t = l.trim().removePrefix("|").let { if (it.endsWith("|") && !it.endsWith("\\|")) it.dropLast(1) else it }
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < t.length) {
            if (t[i] == '\\' && i + 1 < t.length && t[i + 1] == '|') { cur.append('|'); i += 2; continue }
            if (t[i] == '|') { out += cur.toString(); cur.clear() } else cur.append(t[i])
            i++
        }
        out += cur.toString()
        return out.map { c -> inline(c.trim()).joinToString("") { it.text } }
    }

    /** A run of text and its marks (`em`, `strong`, `code`, `link`), and a link's http(s) address. */
    data class Span(val text: String, val marks: Set<String> = emptySet(), val href: String? = null)

    private val MARK_ORDER = listOf("em", "strong", "code", "link")
    private const val ESCAPABLE = "\\`*_[]()#+-.!|>~"

    private fun spansBlock(kind: String, level: Int?, spans: List<Span>): JsonObject = buildJsonObject {
        put("kind", kind)
        level?.let { put("level", it) }
        put("spans", buildJsonArray {
            for (s in spans) add(buildJsonObject {
                put("text", s.text)
                put("marks", buildJsonArray { for (m in MARK_ORDER) if (m in s.marks) add(JsonPrimitive(m)) })
                s.href?.let { put("href", it) }
            })
        })
    }

    /** [s]'s inline marks as spans, adjacent ones with the same marks joined. A marker with no closer is its own text. */
    fun inline(s: String): List<Span> {
        val out = ArrayList<Span>()
        spans(s, emptySet(), null, out)
        val joined = ArrayList<Span>()
        for (sp in out) {
            val last = joined.lastOrNull()
            if (last != null && last.marks == sp.marks && last.href == sp.href) joined[joined.size - 1] = last.copy(text = last.text + sp.text)
            else joined += sp
        }
        return joined.filter { it.text.isNotEmpty() }
    }

    private fun alnum(c: Char?) = c != null && c.isLetterOrDigit()

    private fun spans(s: String, marks: Set<String>, href: String?, out: MutableList<Span>) {
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotEmpty()) out += Span(buf.toString(), marks, href)
            buf.clear()
        }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length && s[i + 1] in ESCAPABLE -> { buf.append(s[i + 1]); i += 2 }
                c == '`' -> {
                    val j = s.indexOf('`', i + 1)
                    if (j > i + 1) { flush(); out += Span(s.substring(i + 1, j), marks + "code", href); i = j + 1 } else { buf.append(c); i++ }
                }
                s.startsWith("**", i) || (s.startsWith("__", i) && !alnum(s.getOrNull(i - 1))) -> {
                    val d = s.substring(i, i + 2)
                    val j = s.indexOf(d, i + 2)
                    if (j > i + 2) { flush(); spans(s.substring(i + 2, j), marks + "strong", href, out); i = j + 2 } else { buf.append(d); i += 2 }
                }
                (c == '*' || (c == '_' && !alnum(s.getOrNull(i - 1)))) && i + 1 < s.length && !s[i + 1].isWhitespace() -> {
                    var j = i + 1
                    while (j < s.length && !(s[j] == c && !s[j - 1].isWhitespace() && (c != '_' || !alnum(s.getOrNull(j + 1))) &&
                            s.getOrNull(j + 1) != c)) j++
                    if (j < s.length && j > i + 1) { flush(); spans(s.substring(i + 1, j), marks + "em", href, out); i = j + 1 } else { buf.append(c); i++ }
                }
                c == '[' -> {
                    val close = s.indexOf("](", i + 1)
                    val end = if (close > i) s.indexOf(')', close + 2) else -1
                    if (close > i && end > close) {
                        flush()
                        val url = s.substring(close + 2, end).trim()
                        val link = url.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                        spans(s.substring(i + 1, close), if (link != null) marks + "link" else marks, link ?: href, out)
                        i = end + 1
                    } else { buf.append(c); i++ }
                }
                else -> { buf.append(c); i++ }
            }
        }
        flush()
    }

    // ---- reading a block back ----

    private fun kindOf(b: JsonObject): String = Deck.kindOf(b)

    /** Every string a block draws, each a line's worth or more (a code block's lines one by one). */
    private fun drawn(b: JsonObject): List<String> = when (kindOf(b)) {
        "kv" -> listOfNotNull(text(b, "key"), text(b, "value"))
        "table" -> ((b["header"] as? JsonArray).orEmpty() + (b["rows"] as? JsonArray).orEmpty().flatMap { (it as? JsonArray).orEmpty() })
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        "chart" -> listOfNotNull(text(b, "unit")) + (b["rows"] as? JsonArray).orEmpty().mapNotNull { r ->
            ((r as? JsonArray)?.getOrNull(0) as? JsonPrimitive)?.contentOrNull
        }
        "image", "rule" -> emptyList()
        "mono" -> (b["spans"] as? JsonArray).orEmpty().flatMap { s -> ((s as? JsonObject)?.let { text(it, "text") } ?: "").split('\n') }
        else -> listOf((b["spans"] as? JsonArray).orEmpty().joinToString("") { s -> (s as? JsonObject)?.let { text(it, "text") } ?: "" })
    }

    private fun text(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
