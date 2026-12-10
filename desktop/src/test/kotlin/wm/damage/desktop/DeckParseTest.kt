package wm.damage.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import wm.damage.core.app.Deck
import wm.damage.core.app.DeckRefused
import wm.damage.core.shell.DeckVocabulary
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P6a (`POPOVER.md` §5.1; D201 L5–L7): `deck.v1` parsed on the PC — the whole form into `CONTRACT.md` §3.2's document
 * and the record's ask; a field the form does not know refused by name; a kind the glasses do not draw yet refused by
 * name; a character the faces cannot draw refused by name. Made-up decks; nothing is sent or stored.
 */
class DeckParseTest {
    private fun j(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    /** Every face draws everything but `¤`. */
    private val noCurrency: (String, FontSpec) -> Boolean = { s, _ -> '¤' !in s }

    private fun refused(src: String, covers: ((String, FontSpec) -> Boolean)? = noCurrency): String =
        assertFailsWith<DeckRefused> { DeckParse.parse(j(src), covers) }.reasons.joinToString(" | ")

    private fun kinds(d: Deck) = d.blocks.map { Deck.kindOf(it) }

    private fun spans(b: JsonObject) = b["spans"]!!.jsonArray.map { s ->
        s.jsonObject["text"]!!.jsonPrimitive.content to s.jsonObject["marks"]!!.jsonArray.map { it.jsonPrimitive.content } }

    @Test
    fun theWholeFormParsesIntoTheDocumentAndTheAsk() {
        val d = DeckParse.parse(j("""{"id":"shortlist-0912","thread":"van-shortlist","title":"Shortlist · 9 Prevosts",
            "blocks":[{"t":"markdown","md":"# Two left\n**#16 1996 Marathon XL40** · ${'$'}109,500 · TX\n- Series 60\n  - Allison\n> seller says\n```\na\tb\n```\n---\n| coach | price |\n|---|---|\n| #16 | 109.5 |\nsee [the page](https://example.org/16) and [a file](file:///x)"},
              {"t":"kv","rows":[["Miles","412k"]]},
              {"t":"chart","kind":"bars","unit":"${'$'}k","rows":[["#16",109.5],["#12",89.9]]},
              {"t":"image","path":"/home/user/pictures/16.jpg"}],
            "rows":[{"t":"check","id":"16","label":"#16 Marathon"},{"t":"check","id":"12","label":"#12"},
              {"t":"text","id":"other","label":"Other…"},{"t":"done"}]}"""), null)
        assertEquals("van-shortlist", d.thread)
        assertEquals(listOf("heading", "para", "item", "item", "quote", "mono", "rule", "table", "para", "kv", "chart", "image"), kinds(d))
        assertEquals((0 until d.blocks.size).map { "b$it" }, d.blocks.map { it["id"]!!.jsonPrimitive.content })
        assertEquals(1, d.blocks[0]["level"]!!.jsonPrimitive.content.toInt())
        assertEquals(listOf("#16 1996 Marathon XL40" to listOf("strong"), " · \$109,500 · TX" to emptyList()), spans(d.blocks[1]))
        assertEquals(listOf(1, 2), d.blocks.subList(2, 4).map { it["level"]!!.jsonPrimitive.content.toInt() }, "bullets by depth")
        assertEquals("a    b", spans(d.blocks[5]).single().first, "code kept whole, a tab as spaces")
        assertEquals(listOf("#16", "109.5"), d.blocks[7]["rows"]!!.jsonArray[0].jsonArray.map { it.jsonPrimitive.content })
        val link = d.blocks[8]["spans"]!!.jsonArray.map { it.jsonObject }
        assertEquals("https://example.org/16", link.single { it["href"] != null }["href"]!!.jsonPrimitive.content)
        assertEquals("see the page and a file", link.joinToString("") { it["text"]!!.jsonPrimitive.content }, "links render as text")
        assertEquals("412k", d.blocks[9]["value"]!!.jsonPrimitive.content)
        val ask = d.ask!!
        assertTrue(ask.multi)
        assertEquals(listOf("16", "12"), ask.choices.map { it.id })
        assertEquals("Other…", ask.text)
        assertEquals("Shortlist · 9 Prevosts\nTwo left", d.body())
        assertEquals("document", d.document()["kind"]!!.jsonPrimitive.content)
    }

    @Test
    fun aDeckWithoutRowsIsADeckAndRadiosAskForOne() {
        val deck = DeckParse.parse(j("""{"id":"a","title":"T"}"""), noCurrency)
        assertNull(deck.ask)
        assertEquals("a", deck.thread, "the thread defaults to the id")
        val ask = DeckParse.parse(j("""{"id":"b","title":"Which?","rows":[{"t":"radio","id":"x","label":"X"},{"t":"radio","id":"y","label":"Y"}]}"""), noCurrency).ask!!
        assertEquals(false, ask.multi)
        assertNull(ask.text)
    }

    @Test
    fun aFieldTheFormDoesNotKnowIsRefusedByName() {
        val why = refused("""{"id":"a","title":"T","widthCap":480,"notify":true,"colour":"red",
            "blocks":[{"t":"markdown","md":"x","style":"big"}],"rows":[{"t":"done","label":"OK"},{"t":"radio","id":"r","label":"R"}]}""")
        for (f in listOf("'widthCap'", "'notify'", "'colour'", "'style'", "row 0 (done) has no field 'label'", "'done' is the last row"))
            assertTrue(f in why, "$f in: $why")
    }

    @Test
    fun aKindTheGlassesDoNotDrawYetIsRefusedNamingIt() {
        // POP P6b (D209 ruling 3): items, quotes, code and tables are drawn; POP P6d: charts and images too — the refusal list
        // names no kind the glasses cannot draw, and a fourth picture is refused in words
        DeckParse.parse(j("""{"id":"a","title":"T","blocks":[{"t":"markdown","md":"- one\n\n| a |\n|---|\n| 1 |"},
            {"t":"chart","kind":"gauge","min":0,"max":1,"rows":[["fuel",0.6]]}]}"""), noCurrency)
        DeckParse.parse(j("""{"id":"a","title":"T","blocks":[{"t":"markdown","md":"- one\n\n> said\n\n```\ncode\n```\n\n| a |\n|---|\n| 1 |"}]}"""), noCurrency)
        val three = (1..3).joinToString(",") { """{"t":"image","path":"/p$it.png"}""" }
        assertEquals(listOf("image", "image", "image"), DeckParse.parse(j("""{"id":"a","title":"T","blocks":[$three]}"""), noCurrency).blocks.map { Deck.kindOf(it) })
        assertTrue("4 images; a card holds at most 3: keep the ones he needs to see" in refused("""{"id":"a","title":"T","blocks":[$three,{"t":"image","path":"/p4.png"}]}"""))
        assertTrue("block 0 (image): 'path' is an absolute path" in refused("""{"id":"a","title":"T","blocks":[{"t":"image","path":"p.png"}]}"""))
        DeckParse.parse(j("""{"id":"a","title":"T","blocks":[{"t":"markdown","md":"## H\n\npara **b**\n\n***"},{"t":"kv","rows":[["k","v"]]}]}"""), noCurrency)
    }

    /**
     * POP P6d (D217 ruling 3): a chart's numbers reach the glasses as the deck wrote them — each its own JSON literal, never a
     * double printed again ("2.50" stays "2.50", "1e3" stays "1e3") — and what cannot be drawn is refused in words, all at once.
     */
    @Test
    fun aChartKeepsTheDecksOwnDigitsAndWhatCannotBeDrawnIsRefusedInWords() {
        val d = DeckParse.parse(j("""{"id":"c","title":"T","blocks":[{"t":"chart","kind":"bars","unit":"${'$'}","rows":[["tea",2.50],["vat",1e3],["back",-4]]},
            {"t":"chart","kind":"gauge","min":0.0,"max":100,"rows":[["fill",62]]}]}"""), noCurrency)
        val bars = d.blocks[0]
        assertEquals(listOf("2.50", "1e3", "-4"), bars["rows"]!!.jsonArray.map { it.jsonArray[1].jsonPrimitive.content })
        assertEquals("""[["tea",2.50],["vat",1e3],["back",-4]]""", bars["rows"].toString(), "the literals, as the description is sent")
        assertEquals(listOf("0.0", "100"), listOf("min", "max").map { d.blocks[1][it]!!.jsonPrimitive.content })
        assertEquals("""{"id":"b1","kind":"chart","chart":"gauge","min":0.0,"max":100,"rows":[["fill",62]]}""", d.blocks[1].toString())
        fun chart(c: String) = refused("""{"id":"c","title":"T","blocks":[{"t":"chart",$c}]}""")
        assertTrue("every number written out as a JSON number" in chart(""""kind":"bars","rows":[["a","2.5"]]"""))
        assertTrue("every number written out as a JSON number" in chart(""""kind":"bars","rows":[]"""))
        assertTrue("every number written out as a JSON number" in chart(""""kind":"bars","rows":[["a",true]]"""))
        assertTrue("every number written out as a JSON number" in chart(""""kind":"line","rows":[["a",1],["b",null]]"""))
        val many = (0..DeckVocabulary.MAX_CHART_ROWS).joinToString(",") { "[\"r$it\",$it]" }
        assertTrue("305 rows; a chart holds at most 304" in chart(""""kind":"line","rows":[$many]"""), chart(""""kind":"line","rows":[$many]"""))
        assertTrue("a line has two rows at least" in chart(""""kind":"line","rows":[["a",1]]"""))
        assertTrue("a gauge names its scale" in chart(""""kind":"gauge","rows":[["a",1]]"""))
        assertTrue("a gauge's 'min' is below its 'max'" in chart(""""kind":"gauge","min":5,"max":5,"rows":[["a",5]]"""))
        assertTrue("the gauge's value 101 is outside its scale 0..100" in chart(""""kind":"gauge","min":0,"max":100,"rows":[["a",101]]"""))
        assertTrue("a gauge has one row" in chart(""""kind":"gauge","min":0,"max":9,"rows":[["a",1],["b",2]]"""))
        assertTrue("'max' belong to a gauge" in chart(""""kind":"bars","max":9,"rows":[["a",1]]"""))
        assertTrue("'kind' is one of bars, line, gauge" in chart(""""kind":"pie","rows":[["a",1]]"""))
        assertTrue("¤ (U+00A4)" in chart(""""kind":"bars","unit":"¤","rows":[["a",1]]"""), "the unit is held against the faces")
    }

    @Test
    fun aCharacterTheFacesCannotDrawIsRefusedNamingIt() {
        val why = refused("""{"id":"a","title":"Tab\there","blocks":[{"t":"kv","rows":[["price","12 ¤"]]}],
            "rows":[{"t":"check","id":"c","label":"pay ¤"}]}""")
        assertTrue("¤ (U+00A4)" in why && "U+0009" in why, why)
        val real = AwtText()
        val pua = refused("""{"id":"a","title":"plain","blocks":[{"t":"markdown","md":"x  y"}]}""", real::covers)
        assertTrue("U+E000" in pua, pua)
        DeckParse.parse(j("""{"id":"a","title":"Café · 9 Prevosts","blocks":[{"t":"markdown","md":"déjà vu — 3 €"}]}"""), real::covers)
    }

    /** D206 point 3: a deck is held against every face the glasses may draw it in, plain and bold (his Global `Font` may
     *  change after the deck is kept): a character Clear Sans draws and another face lacks is refused, the face named. The
     *  character is found through the platform's own check, from a few the faces are likely to differ on. */
    @Test
    fun aCharacterAnotherFaceLacksIsRefusedNamingTheFace() {
        val real = AwtText()
        val candidates = "′″‼≡∩─│┌✓✗"
        val found = candidates.codePoints().toArray().asSequence().map { String(Character.toChars(it)) }.mapNotNull { c ->
            val sys = listOf(false, true).all { b -> real.covers(c, FontSpec(Face.SYSTEM, 17, bold = b)) }
            val lack = Face.entries.filter { it != Face.SYSTEM }
                .flatMap { f -> listOf(false, true).filter { b -> !real.covers(c, FontSpec(f, 17, bold = b)) }.map { f to it } }
            if (sys && lack.isNotEmpty()) c to lack.first() else null
        }.firstOrNull()
        val (c, face) = assertNotNull(found, "one of $candidates is drawn by Clear Sans and lacked by another face (the faces as installed)")
        val why = refused("""{"id":"a","title":"plain","blocks":[{"t":"markdown","md":"a $c b"}]}""", real::covers)
        val name = DeckVocabulary.name(FontSpec(face.first, 17, bold = face.second))
        assertTrue("U+%04X".format(c.codePointAt(0)) in why && name in why, "$c and $name in: $why")
    }

    /** D206 point 1: a heading loses only a closing run of `#` after a space; a word ending in `#` and a `#12` are kept. */
    @Test
    fun aHeadingKeepsEveryWordAndLosesOnlyItsClosingRun() {
        fun heading(md: String): String {
            val b = DeckParse.markdown(md).single()
            assertEquals("heading", Deck.kindOf(b), md)
            return spans(b).joinToString("") { it.first }
        }
        assertEquals("Learn C#", heading("## Learn C#"))
        assertEquals("Done", heading("## Done ##"))
        assertEquals("Issue #12", heading("## Issue #12"))
        assertEquals("##", heading("## ##"), "a heading of # signs only keeps them")
        assertEquals("#", heading("#  #"))
        assertEquals("#", heading("# # #"))
    }

    /** D206 point 2: an ordered item keeps its marker as its first words; a prose line that opens with a number and a full
     *  stop loses nothing. */
    @Test
    fun anOrderedItemKeepsItsMarker() {
        val b = DeckParse.markdown("1. Build\n2) Ship **it**\n\n2024. A good year\n- a bullet")
        assertEquals(listOf("item", "item", "item", "item"), b.map { Deck.kindOf(it) })
        assertEquals(listOf("1. Build", "2) Ship it", "2024. A good year", "a bullet"), b.map { x -> spans(x).joinToString("") { it.first } })
    }

    @Test
    fun idsRowsAndBlocksAreCheckedInWords() {
        val why = refused("""{"id":"../x","thread":"a:b","title":" ",
            "blocks":[{"t":"chart","kind":"pie","rows":[["a","1"]]},{"t":"image","path":"rel/x.png"},{"t":"markdown","md":"```\nopen"},{"t":"video"}],
            "rows":[{"t":"check","id":"a","label":"A"},{"t":"radio","id":"a","label":"B"},{"t":"text","id":"t","label":"T"},{"t":"text","id":"u","label":"U"}]}""")
        for (f in listOf("'id' \"../x\"", "'thread'", "'title'", "'kind' is one of", "'path' is an absolute path",
                "never closed", "block 3: 't' is one of", "used twice", "one 'text' row", "all 'check'"))
            assertTrue(f in why, "$f in: $why")
        assertTrue("offers a 'check'" in refused("""{"id":"a","title":"T","rows":[{"t":"done"}]}"""))
    }

    @Test
    fun inlineMarksAreReadAsTheSubsetSays() {
        assertEquals(listOf(DeckParse.Span("snake_case_name and 2 * 3")), DeckParse.inline("snake_case_name and 2 * 3"))
        assertEquals(listOf(DeckParse.Span("a "), DeckParse.Span("b", setOf("em")), DeckParse.Span(" "), DeckParse.Span("c", setOf("code"))),
            DeckParse.inline("a _b_ `c`"))
        assertEquals(listOf(DeckParse.Span("**open")), DeckParse.inline("**open"), "a marker with no closer is its own text")
    }
}
