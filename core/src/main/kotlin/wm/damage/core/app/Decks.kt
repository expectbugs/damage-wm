package wm.damage.core.app

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import wm.damage.core.util.Log

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P6a (`POPOVER.md` §5.1–§5.4; POP-spec O3, O9; D201 L1–L4, L10–L12): the PC's half of the Claude path — the deck door,
 * the store `<dataDir>/decks/` and each deck's scope. Built by both PC host builders (`desktop`'s `deckParts`), which hand
 * in the parse (`deck.v1`, the glasses' kinds and faces: `desktop`'s `DeckParse`) and the writer (`Persistence.writeAtomic`).
 *  - The door ([show], on the core executor, one call at a time): the deck held to its bounds in words ([Deck.MAX_BYTES],
 *    [Deck.MAX_BODY]) and parsed; its file `<id>.json`
 *    written when absent and never over another (the same id with other content is refused in words); a deck whose ending
 *    stands, or that the record shows already, or whose raise is in flight, raises nothing — so one deck sent twice is ONE
 *    occurrence and an answered ask is never raised again; else raised as the agent `claude` ([NoticeCore.raiseAgent],
 *    the PC numbers it). The answer carries the deck's state and whether the phone is connected now (exit 3's test).
 *  - The endings (`<id>.answer.json`): written from the record's change flow on the executor, whether or not a tool
 *    waits — the record's first ending of the deck's occurrence (with who and when), or SUPERSEDED when a new deck on its
 *    thread replaced it unended; once, never written over; caught up at the process start. A write that fails is said
 *    (log and journal) and tried again at the next start while the thread's record still shows that deck; the scope
 *    derives the ending from the record meanwhile.
 *  - The scope `decks/<id>` (level view): the deck's document, its ask, its state and ending, described again on every
 *    change to an agent's record. The tool's wait reads it; the glasses' presenter fetches the document there (P6b).
 * Nothing here moves or deletes a file; the only writes are new files under the store.
 */
/** One deck as the PC took it (`deck.v1`, `POPOVER.md` §5.1): [blocks] `CONTRACT.md` §3.2's document's, in Feed's shape
 *  (`{id, kind, level?, spans[{text, marks, href?}]}`; a `kv`'s `key` and `value`); [ask] the record's ask (null: a deck);
 *  [source] as sent, the store's `<id>.json`. */
class Deck(
    val id: String,
    val thread: String,
    val title: String,
    val blocks: List<JsonObject>,
    val ask: NoticeAsk?,
    val source: JsonObject,
) {
    val kind: String get() = if (ask != null) Notices.ASK else "deck"

    /** `CONTRACT.md` §3.2's document. */
    fun document(): JsonObject = buildJsonObject {
        put("kind", "document")
        put("id", id)
        put("extractor", EXTRACTOR)
        put("blocks", JsonArray(blocks))
    }

    /** The record's body (D201 L3): the title, then the first block's words when it is a heading or a paragraph, whole. */
    fun body(): String {
        val first = blocks.firstOrNull()?.takeIf { kindOf(it) == "heading" || kindOf(it) == "para" }
        val words = first?.let { b -> (b["spans"] as? JsonArray).orEmpty().joinToString("") { s ->
            ((s as? JsonObject)?.get("text") as? JsonPrimitive)?.content ?: "" } }?.takeIf { it.isNotBlank() }
        return if (words == null) title else "$title\n$words"
    }

    companion object {
        /** The document's extractor version (`CONTRACT.md` §3.2). */
        const val EXTRACTOR = 1
        private val ID = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")
        /** How an id is written, in the refusal's words. */
        const val ID_RULE = "1–64 letters, digits, '-' or '_', starting with a letter or digit"
        /** POP P6aF (D206 point 4): the bounds the door holds a deck to, said in words when met. The deck as sent (its JSON,
         *  UTF-8 bytes; `tools/damage-show` checks it before it sends, far under the lane's `AppWire.MAX_FRAME`) ... */
        const val MAX_BYTES = 64 * 1024
        /** ... and the notice's words ([body]: the title with the first heading or paragraph), in characters. */
        const val MAX_BODY = 600

        /** True when [s] is a deck's id or thread as the form takes it (a file name under the store, a record id's part). */
        fun validId(s: String): Boolean = ID.matches(s)

        fun kindOf(b: JsonObject): String = (b["kind"] as? JsonPrimitive)?.content ?: ""
    }
}

/** A deck the PC does not take: every reason, in words (the asker is a program and rewrites). */
class DeckRefused(val reasons: List<String>) : Exception(reasons.joinToString("; "))

class Decks(
    private val host: AppHost,
    private val notices: NoticeCore,
    /** The store: `<dataDir>/decks`, made at the first write. */
    val dir: Path,
    /** `deck.v1` as a [Deck], [checked] at the door (against the kinds the glasses draw and their faces), not for a stored
     *  deck read again; a deck it does not take throws [DeckRefused] with every reason. */
    private val parse: (src: JsonObject, checked: Boolean) -> Deck,
    /** Writes a NEW file whole, synced (`Persistence.writeAtomic`); called only where no file is. */
    private val write: (Path, String) -> Unit,
    /** True while the phone holds a connection (`AppNet.connected`; any thread). */
    private val phoneUp: () -> Boolean,
    /** A line in the PC's journal. */
    private val note: (String) -> Unit = {},
    /** POP P6c (L8): Settings → Claude's `Notify · deck` now (any thread): off, a deck's notice is not raised on the glasses. */
    private val notify: () -> Boolean = { true },
) : DeckDoor, AppNet.Described {

    /** The deck a thread's record shows and whether its occurrence ended, as last seen (executor only). */
    private class Shown(val deck: String?, val ended: Boolean)
    private val shown = HashMap<String, Shown>()
    /** Decks whose raise is in flight, and the calls waiting on its answer (executor only). */
    private val joining = HashMap<String, MutableList<(Answer, JsonElement?) -> Unit>>()

    init {
        host.executor.call {
            // the catch-up: an ending the last process applied and did not write; then every change, in `seq` order
            for ((k, item) in host.read(Notices.WINDOW).third.items) {
                if (!k.startsWith(PREFIX) || item.gone) continue
                val r = Notices.parse(k.removePrefix(WINDOW_PREFIX), item.value) ?: continue
                val d = deckOf(r)
                shown[r.thread] = Shown(d, !r.live)
                if (d != null && !r.live) writeOnce(endingFile(d), ending(d, r, item), "the ending of deck $d")
            }
            host.addListener(::changed)
        }
    }

    // ---- the door ----

    override fun show(op: Op, reply: (Answer, JsonElement?) -> Unit) {
        val src = op.params["deck"] as? JsonObject
            ?: return reply(Answer.Refused("the op carries the deck as params.deck", Answer.INVALID), null)
        val bytes = src.toString().toByteArray(Charsets.UTF_8).size
        if (bytes > Deck.MAX_BYTES) return reply(Answer.Refused("the deck is $bytes bytes as sent (its JSON); the PC takes " +
            "at most ${Deck.MAX_BYTES} (64 KiB): keep what he reads at a glance and leave the rest out", Answer.INVALID), null)
        val deck = try {
            parse(src, true)
        } catch (e: DeckRefused) {
            return reply(Answer.Refused(e.reasons.joinToString("; "), Answer.INVALID), null)
        }
        val body = deck.body()
        val chars = body.codePointCount(0, body.length)
        if (chars > Deck.MAX_BODY) return reply(Answer.Refused("the notice's words (the title with the first heading or " +
            "paragraph) are $chars characters; a notice takes at most ${Deck.MAX_BODY}: write a shorter title or first " +
            "paragraph, or put a short heading first (the rest of the deck is not counted)", Answer.INVALID), null)
        if (op.targets != listOf(deck.id))
            return reply(Answer.Refused("the op's one target is the deck's id \"${deck.id}\"", Answer.INVALID), null)
        val file = deckFile(deck.id)
        val stored = try {
            readJson(file)
        } catch (e: Exception) {
            return reply(Answer.Refused("the PC could not read $file (${e::class.simpleName}: ${e.message}); nothing was raised", Answer.RETRY), null)
        }
        if (stored != null && stored != src)
            return reply(Answer.Refused("the id \"${deck.id}\" holds another deck ($file); give this deck an id of its own", Answer.INVALID), null)
        if (stored == null && !writeOnce(file, src, "deck ${deck.id}"))
            return reply(Answer.Refused("the PC could not keep the deck in $dir (see its journal); nothing was raised: send it again", Answer.RETRY), null)
        // a deck whose ending stands, that the record shows, or whose raise is in flight raises nothing (pin 1)
        val ended = try {
            readJson(endingFile(deck.id))
        } catch (e: Exception) {
            return reply(Answer.Refused("the PC could not read the ending of ${deck.id} (${e::class.simpleName}: ${e.message})", Answer.RETRY), null)
        }
        if (ended != null) return reply(Answer.Seen, made(deck, raised = false))
        joining[deck.id]?.let { it += reply; return }
        if (current(deck.thread).first?.let { deckOf(it) } == deck.id) return reply(Answer.Seen, made(deck, raised = false))
        val waiting = mutableListOf(reply)
        joining[deck.id] = waiting
        notices.raiseAgent(deck.thread, deck.body(), DeckDoor.scopeOf(deck.id), deck.ask) { a, _ ->
            joining.remove(deck.id)
            val told = if (a is Answer.Refused) Answer.Refused("the PC's record did not take the deck (${a.reason}); nothing " +
                "was raised: send it again", a.code) else a
            val made = if (a is Answer.Refused) null else made(deck, raised = true)
            for (w in waiting) w(told, made)
        }
    }

    /** The door's answer: the deck's state now, whether this call raised it, whether the phone is connected, and (a deck) whether
     *  `Notify · deck` lets its notice show (POP P6c: off, the tool says "accepted, not shown"). */
    private fun made(deck: Deck, raised: Boolean): JsonObject = JsonObject(status(deck) + mapOf(
        "raised" to JsonPrimitive(raised), "phone" to JsonPrimitive(phoneUp())) +
        (if (deck.ask == null) mapOf("notify" to JsonPrimitive(notify())) else emptyMap()))

    // ---- the endings ----

    private fun changed(c: Change) {
        for ((k, item) in c.effect.items) {
            if (!k.startsWith(PREFIX)) continue
            val id = k.removePrefix(WINDOW_PREFIX)
            val r = if (item.gone) null else Notices.parse(id, item.value)
            val thread = id.substringAfter(':')
            val d = r?.let { deckOf(it) }
            val was = shown[thread]
            if (was?.deck != null && was.deck != d && !was.ended)
                writeOnce(endingFile(was.deck), superseded(was.deck, thread, d, item), "the ending of deck ${was.deck}")
            shown[thread] = Shown(d, r == null || !r.live)
            if (r != null && d != null && !r.live) writeOnce(endingFile(d), ending(d, r, item), "the ending of deck $d")
        }
    }

    /** The record's first ending of [d]'s occurrence, as `<id>.answer.json` holds it and `--result` prints it. */
    private fun ending(d: String, r: NoticeRecord, item: Item): JsonObject = buildJsonObject {
        put("id", d)
        put("thread", r.thread)
        put("kind", r.kind)
        put("occ", r.occ)
        put("state", r.state)
        r.answer?.let { a ->
            put("answer", buildJsonObject {
                put("choices", buildJsonArray { for (c in a.choices) add(JsonPrimitive(c)) })
                a.text?.let { put("text", it) }
            })
            put("labels", buildJsonArray {
                for (c in a.choices) add(JsonPrimitive(r.ask?.choices?.firstOrNull { it.id == c }?.label ?: c))
            })
        }
        put("by", item.by)
        put("at", item.at)
    }

    private fun superseded(d: String, thread: String, by: String?, item: Item): JsonObject = buildJsonObject {
        put("id", d)
        put("thread", thread)
        put("state", SUPERSEDED)
        by?.let { put("supersededBy", it) }
        put("by", item.by)
        put("at", item.at)
    }

    /** Writes [o] to [file] when no file is there (never over one: the first stands); false when it could not, said. */
    private fun writeOnce(file: Path, o: JsonObject, what: String): Boolean = try {
        if (!Files.exists(file)) {
            if (!Files.notExists(file)) throw IOException("cannot tell whether it exists")
            write(file, PRETTY.encodeToString(JsonObject.serializer(), o) + "\n")
        }
        true
    } catch (e: Exception) {
        val line = "$what could not be written to $file (${e::class.simpleName}: ${e.message})"
        Log.w(TAG, line)
        try { note(line) } catch (n: Exception) { Log.e(TAG, "the journal did not take the line", n) }
        false
    }

    // ---- the scope ----

    override fun gate(scope: String): AppNet.Gate? =
        if (scope.startsWith(DeckDoor.SCOPE) && Deck.validId(scope.removePrefix(DeckDoor.SCOPE))) AppNet.Gate(null, Levels.VIEW) else null

    override fun describe(scope: String): JsonObject? {
        val id = scope.removePrefix(DeckDoor.SCOPE)
        val src = readJson(deckFile(id)) ?: return null
        val deck = parse(src, false)
        return buildJsonObject {
            put("id", id)
            put("thread", deck.thread)
            put("title", deck.title)
            put("kind", deck.kind)
            put("document", deck.document())
            deck.ask?.let { a ->
                put("choices", buildJsonArray { for (c in a.choices) add(buildJsonObject { put("id", c.id); put("label", c.label) }) })
                put("multi", a.multi)
                a.text?.let { put("text", it) }
            }
            for ((k, v) in status(deck)) put(k, v)
        }
    }

    override fun follows(scope: String, c: Change?): Boolean =
        c != null && scope.startsWith(DeckDoor.SCOPE) && c.effect.items.keys.any { it.startsWith(PREFIX) }

    /** The store has no source of its own that moves: every description follows the record. */
    override fun addListener(l: () -> Unit) {}

    // ---- reading ----

    /** [deck]'s state: from the record while it shows the deck, else its ending file, else derived. Any thread. */
    private fun status(deck: Deck): JsonObject {
        val (r, item, pending) = host.executor.call { current(deck.thread).let { Triple(it.first, it.second, deck.id in joining) } }
        val mine = r != null && deckOf(r) == deck.id
        val file = if (mine) null else readJson(endingFile(deck.id))
        return buildJsonObject {
            when {
                mine -> {
                    put("state", r!!.state)
                    put("occ", r.occ)
                    r.heldUntil?.let { put("heldUntil", it) }
                    if (!r.live) put("ending", ending(deck.id, r, item!!))
                }
                file != null -> {
                    put("state", file["state"] ?: JsonPrimitive(SUPERSEDED))
                    put("ending", file)
                }
                pending -> put("state", RAISING)
                r != null -> {
                    put("state", SUPERSEDED)
                    put("ending", superseded(deck.id, deck.thread, deckOf(r), item!!))
                }
                else -> put("state", NOT_RAISED)
            }
        }
    }

    /** The agent's record on [thread] and its item, or nulls. */
    private fun current(thread: String): Pair<NoticeRecord?, Item?> {
        val item = host.read(Notices.WINDOW).third.items[PREFIX + thread]?.takeIf { !it.gone } ?: return null to null
        return Notices.parse(Notices.CLAUDE + ":" + thread, item.value) to item
    }

    private fun deckOf(r: NoticeRecord): String? =
        r.doc?.takeIf { r.source == Notices.CLAUDE && it.startsWith(DeckDoor.SCOPE) }?.removePrefix(DeckDoor.SCOPE)

    fun deckFile(id: String): Path = dir.resolve("$id.json")
    fun endingFile(id: String): Path = dir.resolve("$id.answer.json")

    /** [file] as a JSON object, or null when it is not there; a file that cannot be read or told apart throws. */
    private fun readJson(file: Path): JsonObject? {
        if (Files.notExists(file)) return null
        return Json.parseToJsonElement(Files.readString(file)) as? JsonObject
            ?: throw IOException("$file does not hold a JSON object")
    }

    companion object {
        private const val TAG = "decks"
        private val WINDOW_PREFIX = Record.prefix(Notices.WINDOW)
        /** An agent's record keys. */
        private val PREFIX = WINDOW_PREFIX + Notices.CLAUDE + ":"
        private val PRETTY = Json { prettyPrint = true }

        /** A deck a newer deck on its thread replaced before it ended. */
        const val SUPERSEDED = "SUPERSEDED"
        /** The PC holds the deck's file and no raise of it (one the log did not take): sending it again raises it. */
        const val NOT_RAISED = "NOT_RAISED"
        /** Its raise is in flight. */
        const val RAISING = "RAISING"
    }
}
