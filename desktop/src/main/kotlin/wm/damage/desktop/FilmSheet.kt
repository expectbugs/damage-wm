package wm.damage.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import wm.damage.core.shell.ShellSettings
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg

/**
 * FILM F1: the cue sheet (`FILM-spec.md` §1.5) — plain text, one cue a line, `#` comments (at a line's start or after a
 * space). A cue is `TIME VERB …`; TIME is seconds from the song's start, or `bN`, the Nth beat of the beat list (1-based;
 * `b9.5` halfway between the 9th and the 10th). Film time is song time (F1 joins no logo). Verbs:
 *  - a gesture, glassdrive's words (`tap double up down hold release`), optionally `xN /STEP`: N times, STEP apart (STEP
 *    in seconds, or `Kb` in beats — then TIME is a beat);
 *  - `set K=V …`: [ShellSettings] keys by their stored names; V is JSON, or a bare word read as a string; a key the
 *    settings do not have, a value they cannot hold, and a value `clamped()` would change are each refused here;
 *  - `label TEXT` · `label -` (no label from there);
 *  - `end`: the film's last instant; nothing may follow it.
 * The header line `height N` (no TIME) sets the shell's height (288/352/416/480) before the takes. An unknown verb, a
 * time going backwards, a beat past the list, F2's `@`, `open` and `cut` are each a [SheetError] naming the line: the
 * run stops before it starts.
 */
internal object FilmSheet {
    class SheetError(message: String) : Exception(message)

    sealed interface Act
    /** One ring gesture: the input hook's record id ([eventId]) and the ring's stock message ([stock]). */
    data class Gesture(val word: String, val eventId: Int, val stock: Int) : Act
    data class SetKeys(val kv: List<Pair<String, JsonElement>>) : Act
    /** [text] null: `label -`. */
    data class Label(val text: String?) : Act
    data object End : Act

    /** One cue at [atMs] (film ms), from sheet line [line] ([source] its text without the comment); [rep] 1..N of a
     *  repeated gesture. */
    data class Cue(val line: Int, val atMs: Long, val act: Act, val source: String, val rep: Int = 1)

    data class Sheet(val height: Int?, val cues: List<Cue>, val endMs: Long, val beatsUsed: List<Pair<String, Double>>)

    /** The gestures: glassdrive's words (`tools/glassdrive.py` GESTURES) → the hook's record id and the stock message.
     *  Ids: `CfwModes` for the three the binding table holds (§6.1: a tap 0, the notches 4 and 5 — the stock pairing is
     *  `BoundList.stockEvent`'s); the other three by stock's own names (`FIRMWARE.md` §6.1's table: 1 DOUBLE_CLICK,
     *  3 LONG_PRESS, 0xE RELEASE), which no table entry holds, so the hook hands them on. The stock messages are the
     *  replica's words (`ReplicaServer`: up EV_SCROLL_TOP, down EV_SCROLL_BOTTOM, hold and release the long press's). */
    val GESTURES: Map<String, Pair<Int, Int>> = mapOf(
        "tap" to (CfwModes.EV_TAP to EvenHubMsg.EV_CLICK),
        "double" to (1 to EvenHubMsg.EV_DOUBLE_CLICK),
        "up" to (CfwModes.EV_DOWNROLL to EvenHubMsg.EV_SCROLL_TOP),
        "down" to (CfwModes.EV_UPROLL to EvenHubMsg.EV_SCROLL_BOTTOM),
        "hold" to (3 to EvenHubMsg.EV_RING_LONG_PRESS),
        "release" to (0xE to EvenHubMsg.EV_RING_LONG_PRESS_RELEASE),
    )
    val HEIGHTS = listOf(288, 352, 416, 480)

    private val strict = Json { ignoreUnknownKeys = false }
    private val all = Json { encodeDefaults = true }

    /** Every stored setting of [s] by name, defaults included (`toJson` leaves the defaults out). */
    fun stored(s: ShellSettings): JsonObject = all.encodeToJsonElement(ShellSettings.serializer(), s).jsonObject

    /** [s] with [kv] set and clamped — the run's own step; [check] and the parse refuse what it would change. */
    fun apply(s: ShellSettings, kv: List<Pair<String, JsonElement>>): ShellSettings =
        strict.decodeFromJsonElement(ShellSettings.serializer(), JsonObject(stored(s) + kv)).clamped()

    /** Null when every key of [kv] reads back from [s] as given; else the first key that does not, with what it reads. */
    fun mismatch(s: ShellSettings, kv: List<Pair<String, JsonElement>>): String? {
        val back = stored(s)
        return kv.firstOrNull { (k, v) -> back[k] != v }?.let { (k, v) -> "$k=$v reads back as ${back[k]}" }
    }

    fun parse(text: String, beatsS: List<Double>): Sheet {
        var height: Int? = null
        val cues = ArrayList<Cue>()
        val beatsUsed = LinkedHashMap<String, Double>()
        var lastLineMs = -1L
        var endMs: Long? = null
        for ((idx, raw) in text.lines().withIndex()) {
            val n = idx + 1
            val line = raw.replace(Regex("""(^|\s)#.*$"""), "").trim()
            if (line.isEmpty()) continue
            fun err(what: String): Nothing = throw SheetError("line $n ('$line'): $what")
            val toks = line.split(Regex("""\s+"""))
            if (toks[0] == "height") {
                if (cues.isNotEmpty() || height != null) err("the header `height` comes once, before every cue")
                val h = toks.getOrNull(1)?.toIntOrNull() ?: err("`height N` needs N")
                if (toks.size != 2 || h !in HEIGHTS) err("the height is one of $HEIGHTS")
                height = h
                continue
            }
            if (toks[0].startsWith("@")) err("`@` (land on the cue) is F2's, not built in F1")
            if (endMs != null) err("a cue after `end`")
            fun beatAt(pos: Double, tok: String): Double {
                if (pos < 1.0 || pos > beatsS.size) err("$tok is past the beat list (${beatsS.size} beats)")
                val k = kotlin.math.floor(pos).toInt()
                val t = if (k >= beatsS.size) beatsS[k - 1] else beatsS[k - 1] + (pos - k) * (beatsS[k] - beatsS[k - 1])
                beatsUsed["b${fmt(pos)}"] = t
                return t
            }
            val timeTok = toks[0]
            val beatPos: Double? = if (timeTok.startsWith("b")) (timeTok.drop(1).toDoubleOrNull() ?: err("TIME '$timeTok' is not bN")) else null
            val atS = beatPos?.let { beatAt(it, timeTok) } ?: (timeTok.toDoubleOrNull()?.takeIf { it >= 0.0 } ?: err("TIME '$timeTok' is neither seconds nor bN"))
            val atMs = Math.round(atS * 1000)
            if (atMs < lastLineMs) err("the time goes backwards (${fmt(atS)} s after ${fmt(lastLineMs / 1000.0)} s)")
            lastLineMs = atMs
            val verb = toks.getOrNull(1) ?: err("a TIME with no verb")
            val args = toks.drop(2)
            when {
                verb in GESTURES -> {
                    val (eventId, stock) = GESTURES.getValue(verb)
                    var times = 1
                    var stepS: Double? = null
                    var stepB: Double? = null
                    for (a in args) when {
                        a.startsWith("x") -> times = a.drop(1).toIntOrNull()?.takeIf { it >= 1 } ?: err("'$a' is not xN (N ≥ 1)")
                        a.startsWith("/") && a.endsWith("b") -> stepB = a.drop(1).dropLast(1).toDoubleOrNull()?.takeIf { it > 0 } ?: err("'$a' is not /Kb")
                        a.startsWith("/") -> stepS = a.drop(1).toDoubleOrNull()?.takeIf { it > 0 } ?: err("'$a' is not /SECONDS")
                        else -> err("'$a' is not xN or /STEP")
                    }
                    if (times > 1 && stepS == null && stepB == null) err("x$times needs a /STEP")
                    if (stepB != null && beatPos == null) err("a step in beats needs a beat TIME (bN)")
                    for (k in 0 until times) {
                        val tMs = when {
                            k == 0 -> atMs
                            stepB != null -> Math.round(beatAt(beatPos!! + k * stepB!!, "$timeTok + ${k}×${fmt(stepB!!)}b") * 1000)
                            else -> Math.round((atS + k * stepS!!) * 1000)
                        }
                        cues += Cue(n, tMs, Gesture(verb, eventId, stock), line, k + 1)
                    }
                }
                verb == "set" -> {
                    if (args.isEmpty()) err("`set` needs K=V")
                    val kv = args.map { a ->
                        val k = a.substringBefore('=', "")
                        if (k.isEmpty() || '=' !in a) err("'$a' is not K=V")
                        val vText = a.substringAfter('=')
                        // JSON where it is JSON (a number, true/false, an array, a quoted string); any other word is a string
                        // (the parser takes a bare word as an unquoted literal, which the settings' decoder then refuses)
                        val parsed = try { Json.parseToJsonElement(vText) } catch (e: Exception) { null }
                        val bare = parsed is JsonPrimitive && !parsed.isString && parsed.content !in setOf("true", "false", "null") &&
                            parsed.content.toDoubleOrNull() == null
                        val v: JsonElement = if (parsed == null || bare) JsonPrimitive(vText) else parsed
                        k to v
                    }
                    check(kv)?.let { err(it) }
                    cues += Cue(n, atMs, SetKeys(kv), line)
                }
                verb == "label" -> {
                    val t = line.substringAfter(verb).trim()
                    if (t.isEmpty()) err("`label TEXT` or `label -`")
                    cues += Cue(n, atMs, Label(if (t == "-") null else t), line)
                }
                verb == "end" -> {
                    if (args.isNotEmpty()) err("`end` takes nothing")
                    endMs = atMs
                    cues += Cue(n, atMs, End, line)
                }
                verb == "open" || verb == "cut" -> err("`$verb` is F2's, not built in F1")
                else -> err("unknown verb '$verb'")
            }
        }
        val end = endMs ?: throw SheetError("the sheet has no `end`")
        val sorted = cues.sortedBy { it.atMs }     // stable: a repeat lands among the later lines in time order
        sorted.firstOrNull { it.atMs > end }?.let { throw SheetError("line ${it.line} ('${it.source}'): its repeat ${it.rep} at ${fmt(it.atMs / 1000.0)} s is after `end`") }
        return Sheet(height, sorted, end, beatsUsed.toList())
    }

    /** Null when every key of [kv] is a stored setting that holds its value unclamped; else why not. */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun check(kv: List<Pair<String, JsonElement>>): String? {
        val names = ShellSettings.serializer().descriptor.let { d -> (0 until d.elementsCount).map { d.getElementName(it) }.toSet() }
        kv.firstOrNull { it.first !in names }?.let { return "'${it.first}' is not a setting" }
        val s = try { apply(ShellSettings(), kv) } catch (e: Exception) { return "a value the settings cannot hold (${e.message?.lineSequence()?.firstOrNull()})" }
        return mismatch(s, kv)?.let { "refused: $it (clamped)" }
    }

    fun fmt(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else "%.3f".format(java.util.Locale.ROOT, v).trimEnd('0')
}
