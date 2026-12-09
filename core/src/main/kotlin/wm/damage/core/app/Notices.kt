package wm.damage.core.app

import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import wm.damage.core.shell.QuietHours
import wm.damage.core.comp.Journal
import wm.damage.core.util.Log

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * Build S1-2, package Q3 (the spec's §2.1, §5 rows N1–N3; `CONTRACT.md` §7; decisions A.1, A.2; S1-2 R0 §2): the PC's
 * notice record. Every notice is an item of the pseudo-window `notices` in the PC record, `rec.notices.<source>:<thread>`,
 * its value {occ, raisedAt, app, source, body, urgency, gatedBy, target, state, heldUntil?, kind, actions?, and for an
 * ask choices, multi, text?, answer?; doc? on either kind}. `occ` is both the occurrence and the unit of each interface's notice cursor, and it is written as TEXT:
 * [Notices.RULE] reads an occurrence only as text, so a number would make every read and dismiss change nothing,
 * unsaid (R0 §2). A core raises on the PC ([NoticeCore]), the agent ([Notices.CLAUDE]) its own source only; reads
 * and dismisses come from input on any interface; a state never moves backwards ([Notices.RULE]).
 * A RAISED record raised inside Quiet hours carries `heldUntil` (the PC's clock, ms): every interface reads it, none
 * decides the hold itself.
 *
 * POP P1 (`final_form.md` §2.5; `CONTRACT.md` §3.2 `question`; POP-spec §1, O1–O3; decisions D11, D15): one record
 * for notices and asks. `kind` is `notice` or `ask` (absent: a notice, as every record written before P1); `actions`
 * are ordinary ops of their own windows; an ask carries `choices`, `multi`, `text` (the label of a typed answer's row,
 * absent when it takes none); either kind may carry `doc` (a deck's document, by address: POP P6a). An ask is ANSWERED by the op `answer` (level
 * control: an answer has consequences) with `answer {choices, text}` in its value; a raiser takes its record back with
 * `withdraw`. ANSWERED and WITHDRAWN end an occurrence as DISMISSED does: the first ending stands. An unanswered ask
 * waits; nothing answers, dismisses or withdraws it on a clock. POP P6b (D209 ruling 1): `open` — his tap on a deck's
 * notice opened its card — ends the occurrence OPENED (level view, as a dismiss), so `--result` tells it from a dismiss.
 */

/** A notice of the record as a presenter names it: its id and the occurrence it saw. */
data class NoticeRef(val id: String, val occ: String)

/** An action a notice carries (C§7.2 item 3): an ordinary op [action] of the window [window], labelled [label]. */
data class NoticeAction(val id: String, val label: String, val window: String, val action: String)

/** One option of an ask. */
data class NoticeChoice(val id: String, val label: String)

/** What an ask asks: its [choices] (one, or several when [multi]), [text] the label of a typed answer's row (null: it
 *  takes none). Its question is the record's `body`; a deck's document is the record's `doc`. */
data class NoticeAsk(val choices: List<NoticeChoice>, val multi: Boolean = false, val text: String? = null)

/** An ask's answer as the record holds it: the choice ids checked and the typed text, if any. */
data class NoticeAnswer(val choices: List<String>, val text: String?)

/** One notice as the record holds it, read from its value; [value] is that whole value (a read or a dismiss carries it
 *  back with its state changed: the result, never a recipe). [thread] is the id's part after `<source>:`. */
data class NoticeRecord(
    val id: String,
    val occ: String,
    val occN: Long,
    val raisedAt: Long,
    val app: String?,
    val source: String,
    val thread: String,
    val body: String,
    val urgency: String,
    val gatedBy: String?,
    val target: String?,
    val state: String,
    val heldUntil: Long?,
    /** [Notices.NOTICE] or [Notices.ASK]. */
    val kind: String,
    val actions: List<NoticeAction>,
    /** What an ask asks; null for a notice. */
    val ask: NoticeAsk?,
    /** An ANSWERED ask's answer, else null. */
    val answer: NoticeAnswer?,
    val value: JsonObject,
    /** POP P6a (L3, L4): a deck's document by address (`decks/<id>`, [DeckDoor]) — a notice's or an ask's; null: none. */
    val doc: String? = null,
) {
    val ref: NoticeRef get() = NoticeRef(id, occ)

    /** In the live table (C§7.2 item 4): raised or read. */
    val live: Boolean get() = state == Notices.RAISED || state == Notices.READ

    /** Held by Quiet hours at device time [now] (R0 §2: the field the record carries, never a device's own call). */
    fun heldAt(now: Long): Boolean = state == Notices.RAISED && heldUntil != null && heldUntil > now
}

/** The notice record's window: its actions and levels, its apply-time rule, its parsing and its drafts. Its
 *  description serves any host (the PC's record, the phone's working copy). */
object Notices : WindowCore {
    const val WINDOW = "notices"

    // the actions (C§7.1; the spec's §2.1)
    const val RAISE = "raise"
    const val MARK_READ = "read"
    const val DISMISS = "dismiss"
    const val ANSWER = "answer"
    const val WITHDRAW = "withdraw"
    /** POP P6b (D209 ruling 1): his tap on a deck's notice opened its card — the occurrence ends there. */
    const val OPEN = "open"

    // the states, upper case as C§7.1 writes them
    const val RAISED = "RAISED"
    const val READ = "READ"
    const val DISMISSED = "DISMISSED"
    const val ANSWERED = "ANSWERED"
    const val WITHDRAWN = "WITHDRAWN"
    const val OPENED = "OPENED"

    // the kinds (`final_form.md` §2.5): absent reads as a notice
    const val NOTICE = "notice"
    const val ASK = "ask"

    const val NORMAL = "NORMAL"
    const val URGENT = "URGENT"

    /** The PC raises as this device, in this stream (any source). */
    const val PC = "pc"
    const val STREAM = "notices"

    /** Claude's fixed device id (O3; D15): like [PC] outside the device table; the agent raises and withdraws only its
     *  own source (the source named by its id) and nothing else (step 5's actor row brings the actor's kind). */
    const val CLAUDE = "claude"
    /** The agent's stream on the PC (POP P6a). */
    const val AGENT_STREAM = "claude"

    /** The state each action writes. */
    val STATE_OF: Map<String, String> = mapOf(RAISE to RAISED, MARK_READ to READ, DISMISS to DISMISSED,
        ANSWER to ANSWERED, WITHDRAW to WITHDRAWN, OPEN to OPENED)

    /** A state's place in a notice's life: an op whose state ranks below the standing one of the same occurrence
     *  would move it backwards (R0 §2) and changes nothing. The four endings share the top: the first stands (D15). */
    private val RANK = mapOf(RAISED to 0, READ to 1, DISMISSED to 2, ANSWERED to 2, WITHDRAWN to 2, OPENED to 2)

    /** Every action is a register (C§2.4), ordered by [RULE]: a new raise supersedes the shown occurrence; `read`,
     *  `dismiss`, `answer` and `withdraw` act on the occurrence their value carries. */
    val ACTIONS = ActionTable { w, a -> if (w == WINDOW && a in STATE_OF) ActionSpec(Kind.REGISTER) else null }

    /** The level [action] needs (C§4.2): reading effects are view; an answer control (O2: it has consequences); a
     *  withdraw control from anyone but its raiser (D15; [PC] is full, an agent's own is checked by [RULE]); `raise`
     *  full, and a raiser's own. */
    fun levelOf(action: String): String? = when (action) {
        MARK_READ, DISMISS, OPEN -> Levels.VIEW
        ANSWER, WITHDRAW -> Levels.CONTROL
        RAISE -> Levels.FULL
        else -> null
    }

    /** The record's apply-time rule for this window (`AppHost`, in the merge rule's place: a notice is ordered by its
     *  occurrence, not by device clocks): a raise only from [PC] or the agent [CLAUDE] for its own source, written only
     *  above its id's standing occurrence; every op carries its whole value (its occurrence as text, its action's
     *  state); any other op is written only on the occurrence it carries and never moves a state backwards — a `read`
     *  after a dismiss of the same occurrence, a dismiss of an occurrence a newer raise replaced, or an answer after
     *  a dismiss, changes nothing (never said). An agent's withdraw names its own source; an answer names choices its
     *  ask offers (none, on a multi-choice ask, is an answer). */
    val RULE = ApplyRule { rec, op -> admit(rec, op) }

    private fun admit(rec: RecordView, op: Op): Admit? {
        val want = STATE_OF[op.action] ?: return null
        val own = op.action == RAISE
        val agent = op.device == CLAUDE
        if (own && op.device != PC && !agent)
            return Admit.Refuse(Answer.Refused("a notice's ${op.action} is a raiser's own, not device ${op.device}'s", Answer.LEVEL))
        if (agent && (op.action != RAISE && op.action != WITHDRAW || op.targets.any { it.substringBefore(':') != op.device }))
            return Admit.Refuse(Answer.Refused("the agent ${op.device} raises and withdraws only its own notices " +
                "(${op.device}:…), not a ${op.action} of ${op.targets.joinToString()}", Answer.LEVEL))
        val r = op.result as? JsonObject
        val occ = r?.let { text(it, "occ") }
        if (r == null || occ == null || text(r, "state") != want || op.targets.size != 1)
            return Admit.Refuse(Answer.Refused("a notice's ${op.action} carries one target and its whole value: occ as " +
                "text and state $want", Answer.INVALID))
        val standing = rec.item(Record.key(WINDOW, op.targets[0]))?.takeIf { !it.gone }?.value as? JsonObject
        if (own) {
            if (agent && text(r, "source").let { it != null && it != op.device })
                return Admit.Refuse(Answer.Refused("the agent ${op.device} raises only its own source, not ${text(r, "source")}", Answer.LEVEL))
            // a raise not above its id's standing occurrence changes nothing: one sent again after a lost reply, or late
            val stood = standing?.let { text(it, "occ")?.toLongOrNull() }
            return if (stood != null && stood >= (occ.toLongOrNull() ?: Long.MIN_VALUE)) Admit.Keep else Admit.Apply
        }
        if (standing == null) return Admit.Keep                            // no notice to act on
        if (text(standing, "occ") != occ) return Admit.Keep               // another occurrence
        val was = text(standing, "state")
        if ((RANK[want] ?: 0) < (RANK[was] ?: 0)) return Admit.Keep
        // the first ending of an occurrence stands (D15): another ending, or another answer, changes nothing
        if (RANK[was] == ENDED && (want != was || r["answer"] != standing["answer"])) return Admit.Keep
        if (op.action == ANSWER) answerProblem(standing, r)?.let { return Admit.Refuse(Answer.Refused(it, Answer.INVALID)) }
        return Admit.Apply
    }

    private const val ENDED = 2

    /** Why [r]'s `answer` is not one [standing] (the ask as the record holds it) can take, or null when it is. */
    private fun answerProblem(standing: JsonObject, r: JsonObject): String? {
        val ask = parse("", standing)?.ask ?: return "only an ask is answered"
        val a = answerOf(r) ?: return "an answer carries answer {choices: [ids], text?}"
        val offered = ask.choices.map { it.id }.toSet()
        a.choices.firstOrNull { it !in offered }?.let { return "the ask offers no choice \"$it\"" }
        if (a.choices.toSet().size != a.choices.size) return "an answer names a choice once"
        if (!ask.multi && a.choices.size > 1) return "the ask takes one choice, not ${a.choices.size}"
        if (a.text != null && ask.text == null) return "the ask takes no typed answer"
        if (!ask.multi && a.choices.isEmpty() && a.text.isNullOrBlank()) return "an answer names a choice or carries text"
        return null
    }

    /** [state]'s notices by id: every value that reads as one (only [NoticeCore] writes them, its occurrence as text). */
    fun records(state: WindowState): Map<String, NoticeRecord> {
        val out = HashMap<String, NoticeRecord>()
        val p = Record.prefix(WINDOW)
        for ((k, item) in state.items) {
            if (item.gone || !k.startsWith(p)) continue
            val id = k.removePrefix(p)
            parse(id, item.value)?.let { out[id] = it }
        }
        return out
    }

    /** One value as a [NoticeRecord], or null when it carries no occurrence as text. */
    fun parse(id: String, v: kotlinx.serialization.json.JsonElement): NoticeRecord? {
        val o = v as? JsonObject ?: return null
        val occ = text(o, "occ") ?: return null
        val n = occ.toLongOrNull() ?: return null
        val kind = text(o, "kind") ?: NOTICE
        val actions = (o["actions"] as? JsonArray).orEmpty().mapNotNull { e ->
            val a = e as? JsonObject ?: return@mapNotNull null
            NoticeAction(text(a, "id") ?: return@mapNotNull null, text(a, "label") ?: "", text(a, "window") ?: return@mapNotNull null,
                text(a, "action") ?: return@mapNotNull null)
        }
        val ask = if (kind != ASK) null else NoticeAsk(
            (o["choices"] as? JsonArray).orEmpty().mapNotNull { e ->
                (e as? JsonObject)?.let { c -> text(c, "id")?.let { NoticeChoice(it, text(c, "label") ?: it) } }
            },
            (o["multi"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: false, text(o, "text"))
        return NoticeRecord(id, occ, n, num(o, "raisedAt") ?: 0L, text(o, "app"), text(o, "source") ?: id.substringBefore(':'),
            id.substringAfter(':', id), text(o, "body") ?: "", text(o, "urgency") ?: NORMAL, text(o, "gatedBy"),
            text(o, "target"), text(o, "state") ?: RAISED, num(o, "heldUntil"), kind, actions, ask, answerOf(o), o, text(o, "doc"))
    }

    /** A value's `answer`, or null when it carries none in the form {choices: [ids as text], text?}. */
    private fun answerOf(o: JsonObject): NoticeAnswer? {
        val a = o["answer"] as? JsonObject ?: return null
        val ids = (a["choices"] as? JsonArray ?: return null).map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }
        return NoticeAnswer(ids, text(a, "text"))
    }

    /** A reading effect on [r] (`read`, `dismiss` or `open`): its whole value, its occurrence included, with the
     *  action's state (C§2.4: the result, never a recipe). */
    fun draft(r: NoticeRecord, action: String): Draft {
        val state = STATE_OF[action] ?: throw IllegalArgumentException("no notice action $action")
        return Draft(action, listOf(r.id), JsonObject(r.value + ("state" to JsonPrimitive(state))))
    }

    fun readDraft(r: NoticeRecord) = draft(r, MARK_READ)
    fun dismissDraft(r: NoticeRecord) = draft(r, DISMISS)
    /** The raiser's own: its record taken back (an ask no longer asked). */
    fun withdrawDraft(r: NoticeRecord) = draft(r, WITHDRAW)

    /** An answer to the ask [r]: its whole value with state ANSWERED and `answer {choices, text}` (the result, never a
     *  recipe); the record judges it against the ask at apply time ([RULE]). */
    fun answerDraft(r: NoticeRecord, a: NoticeAnswer): Draft = Draft(ANSWER, listOf(r.id), JsonObject(r.value +
        ("state" to JsonPrimitive(ANSWERED)) + ("answer" to buildJsonObject {
            put("choices", buildJsonArray { for (c in a.choices) add(JsonPrimitive(c)) })
            a.text?.let { put("text", it) }
        })))

    // ---- the description (C§3.1): the live table ----

    override val window: String = WINDOW

    override fun describe(state: WindowState): JsonObject = buildJsonObject {
        put("id", WINDOW)
        put("name", "Notices")
        put("min", Levels.VIEW)
        put("live", buildJsonArray {
            for (r in records(state).values.filter { it.live }.sortedBy { it.occN }) add(r.value + ("id" to JsonPrimitive(r.id)))
        })
    }

    /** A live notice by its id, or null. */
    override fun level(state: WindowState, addr: String): JsonObject? =
        records(state)[addr]?.takeIf { it.live }?.let { JsonObject(it.value + ("id" to JsonPrimitive(it.id))) }

    private operator fun JsonObject.plus(e: Pair<String, JsonElement>): JsonObject = JsonObject(this.toMap() + e)

    internal fun text(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun num(o: JsonObject, k: String): Long? = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
}

/**
 * The PC's raiser (the spec's `NoticeCore`): a core's event becomes a record of the `notices` window, raised once on
 * the PC as device [Notices.PC] in stream [Notices.STREAM] (a [HostBackend]). Built once per process by the PC's two
 * host builders ([atProcessStart]); its description is [Notices]'.
 *
 * [quietHours] reads the one shared Quiet hours row (its preset id) once per raise; [clock] and [zone] are the PC's.
 * [note] writes a line in the shell journal (none in host-only). Every state field is the core executor's.
 */
class NoticeCore(
    private val host: AppHost,
    private val quietHours: () -> String = { QuietHours.OFF },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val note: (String) -> Unit = {},
) : WindowCore by Notices {

    /** One raise, as the core asked for it; kept whole so a raise the log did not take is minted again. */
    data class Raise(
        val source: String,
        val thread: String,
        val body: String,
        val app: String?,
        val target: String?,
        val gatedBy: String,
        val urgency: String,
        val raisedAt: Long,
        val actions: List<NoticeAction> = emptyList(),
        val ask: NoticeAsk? = null,
        /** The raiser: [Notices.PC], or the agent [Notices.CLAUDE] (POP P6a). */
        val by: String = Notices.PC,
        /** A deck's document by address (POP P6a, L4). */
        val doc: String? = null,
        /** The agent's raise only: told the record's answer and the occurrence it carried; such a raise is never kept for
         *  the tick (its asker is told and sends again). */
        val answered: ((Answer, String) -> Unit)? = null,
    ) {
        val id: String get() = "$source:$thread"
    }

    private val backend = HostBackend(host, Notices.PC, Notices.STREAM)
    /** POP P6a (L1, D15, D26): the agent's own backend — its raises are the record's ops by device [Notices.CLAUDE],
     *  numbered here as the PC's are, so the op log says who and when. */
    private val agent = HostBackend(host, Notices.CLAUDE, Notices.AGENT_STREAM)
    /** Raises handed to the record and not yet answered, by the occurrence they carry. */
    private val inFlight = HashMap<String, Raise>()
    /** §5 N1 (b): raises answered `retry` (the log did not take them), the latest per id, sent again at the
     *  record's pacing tick and never dropped. */
    private val kept = LinkedHashMap<String, Raise>()
    /** The largest occurrence this core minted: a raise not yet applied still holds its number. */
    private var lastOcc = 0L

    private val listener = object : SourceListener {
        override fun answered(op: Op, answer: Answer) = answeredNow(op, answer)
    }

    init {
        host.executor.call {
            backend.watch(Notices.WINDOW, listener)
            agent.watch(Notices.WINDOW, listener)
        }
    }

    /**
     * Raise the notice ([source], [thread]) with [body] (fixed at the raise, never cut), naming the window [app] that
     * a tap opens at [target], gated by the Settings category [gatedBy]. Any thread: handed to the executor. There,
     * [notifyRow] (a record key of the app's Notify row; absent = on) is read once and a row that is off raises
     * nothing; then the occurrence is minted and, for a NORMAL notice inside Quiet hours, `heldUntil` set. [actions]
     * are ops of their own windows the notice offers; [ask] makes it an ask, its question [body] (POP P1).
     */
    fun raise(source: String, thread: String, body: String, app: String?, target: String?, gatedBy: String,
              urgency: String = Notices.NORMAL, notifyRow: String? = null, actions: List<NoticeAction> = emptyList(),
              ask: NoticeAsk? = null) {
        require(':' !in source && source.isNotBlank()) { "a notice's source names no ':' and is not blank: \"$source\"" }
        if (ask != null) {
            require(ask.choices.isNotEmpty() || ask.text != null) { "an ask offers a choice or a typed answer: $source:$thread" }
            require(ask.choices.map { it.id }.toSet().size == ask.choices.size) { "an ask's choice ids are distinct: $source:$thread" }
        }
        val r = Raise(source, thread, body, app, target, gatedBy, urgency, clock(), actions, ask)
        host.executor.execute("notice raise ${r.id}") {
            if (notifyRow != null && !rowOn(notifyRow)) {
                Log.i(TAG, "${r.id} not raised: its Notify row ($notifyRow) is off")
                return@execute
            }
            submit(r)
        }
    }

    /**
     * POP P6a (L1, L9, D26): a raise by the agent [Notices.CLAUDE] of its own source on [thread], NORMAL (an agent has no
     * urgency: Quiet hours hold it as any NORMAL raise), naming no window, gated by its own category ([CLAUDE_CATEGORY]),
     * its document at [doc] and, for an ask, [ask]. ON THE EXECUTOR (the deck door's): the occurrence is minted here, above
     * every one the window holds or this core minted, and [answered] gets the record's answer with that occurrence. A raise
     * the record does not take is answered and never kept.
     */
    fun raiseAgent(thread: String, body: String, doc: String, ask: NoticeAsk?, answered: (Answer, String) -> Unit) {
        check(host.executor.isCurrent()) { "the agent's raise is the deck door's, on the core executor" }
        if (ask != null) require(ask.choices.isNotEmpty() || ask.text != null) { "an ask offers a choice or a typed answer: ${Notices.CLAUDE}:$thread" }
        submit(Raise(Notices.CLAUDE, thread, body, null, null, CLAUDE_CATEGORY, Notices.NORMAL, clock(), ask = ask,
            by = Notices.CLAUDE, doc = doc, answered = answered))
    }

    /** The record's pacing tick (on the executor): kept raises are minted and sent again. */
    fun tick() {
        if (kept.isEmpty()) return
        val again = kept.values.toList()
        kept.clear()
        for (r in again) submit(r)
    }

    /** True unless [key]'s item is a boolean false (absent, removed or not a boolean = on: the rows' default). */
    private fun rowOn(key: String): Boolean {
        val i = host.read(HostBackend.windowOf(key)).third.items[key]
        if (i == null || i.gone) return true
        return (i.value as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: true
    }

    private fun submit(r: Raise) {
        val top = host.read(Notices.WINDOW).third.items.values.maxOfOrNull { occOf(it.value) } ?: 0L
        lastOcc = maxOf(lastOcc, top) + 1
        val occ = lastOcc.toString()
        val held = if (r.urgency == Notices.NORMAL)
            QuietHours.endAfter(quietHours(), Instant.ofEpochMilli(r.raisedAt).atZone(zone()))?.toInstant()?.toEpochMilli()
        else null
        val value = buildJsonObject {
            put("occ", occ)                                   // text: R0 §2
            put("raisedAt", r.raisedAt)
            put("app", r.app?.let { JsonPrimitive(it) } ?: JsonNull)
            put("source", r.source)
            put("body", r.body)
            put("urgency", r.urgency)
            put("gatedBy", r.gatedBy)
            put("target", r.target?.let { JsonPrimitive(it) } ?: JsonNull)
            put("state", Notices.RAISED)
            if (held != null) put("heldUntil", held)
            put("kind", if (r.ask != null) Notices.ASK else Notices.NOTICE)
            r.doc?.let { put("doc", it) }
            if (r.actions.isNotEmpty()) put("actions", buildJsonArray {
                for (a in r.actions) add(buildJsonObject { put("id", a.id); put("label", a.label); put("window", a.window); put("action", a.action) })
            })
            r.ask?.let { k ->
                put("choices", buildJsonArray { for (c in k.choices) add(buildJsonObject { put("id", c.id); put("label", c.label) }) })
                put("multi", k.multi)
                k.text?.let { put("text", it) }
            }
        }
        inFlight[occ] = r
        (if (r.by == Notices.CLAUDE) agent else backend).submit(Notices.WINDOW, Draft(Notices.RAISE, listOf(r.id), value))
    }

    private fun answeredNow(op: Op, a: Answer) {
        if (op.action != Notices.RAISE) return
        val occ = (op.result as? JsonObject)?.let { Notices.text(it, "occ") } ?: return
        val r = inFlight.remove(occ) ?: return
        r.answered?.let { tell ->
            tell(a, occ)
            return
        }
        when {
            a is Answer.Refused && a.code == Answer.RETRY -> {
                // a newer raise of the same id, in flight or kept, supersedes this one
                if (inFlight.values.any { it.id == r.id } || r.id in kept) return
                if (kept.isEmpty()) Log.w(TAG, "the record did not take ${r.id} (${a.reason}): sent again at its pacing tick")
                kept[r.id] = r
            }
            a is Answer.Refused -> {
                val line = "${r.id} was not raised: ${a.reason}"
                Log.w(TAG, line)
                note(line)
            }
            else -> {}
        }
    }

    companion object {
        private const val TAG = "notices"

        /** POP P6a: the Settings category an agent's raise names (`POPOVER.md` §6's `Claude`; its rows are P6c's). */
        const val CLAUDE_CATEGORY = "Claude"

        /** A value's occurrence as a number, or 0 when it carries none as text. */
        fun occOf(v: kotlinx.serialization.json.JsonElement): Long =
            (v as? JsonObject)?.let { Notices.text(it, "occ") }?.toLongOrNull() ?: 0L

        /**
         * At a PROCESS START, in the PC's two host builders only (`runShell`, `hostOnly`; `tools/check_apk_wiring.py`
         * holds the list): the raiser over [host], its kept raises sent again on the record's pacing tick. [journal]:
         * the shell journal (null in host-only, where the log alone hears it).
         */
        fun atProcessStart(host: AppHost, quietHours: () -> String, journal: Path?): NoticeCore {
            val core = NoticeCore(host, quietHours, note = { line -> journal?.let { Journal.appendNote(it, "notices", line) } })
            host.addTickListener(core::tick)
            return core
        }
    }
}
