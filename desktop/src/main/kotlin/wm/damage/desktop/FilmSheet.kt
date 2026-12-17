package wm.damage.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import wm.damage.core.app.StoredRow
import wm.damage.core.shell.ShellSettings
import wm.damage.core.windows.music.MusicCore
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg

/**
 * The cue sheet — plain text, one cue a line, `#` comments (at a line's start or
 * after a space). A cue is `TIME VERB …`; TIME is seconds from the song's start, or `bN`, the Nth beat of the beat list
 * (1-based; `b9.5` halfway between the 9th and the 10th). The film starts at song time L, the logo clip's length (0
 * without one; [Sheet.startMs]): a TIME under the logo is refused. A leading `@` ("land on it") on an input fires it early
 * by the lag the warm-up take measured from that input to its picture ([Film.Take.landed]). Verbs:
 *  - a gesture, glassdrive's words (`tap double up down hold release`), optionally `xN /STEP`: N times, STEP apart (STEP
 *    in seconds, or `Kb` in beats — then TIME is a beat);
 *  - `set K=V …`: [ShellSettings] keys by their stored names; V is JSON, or a bare word read as a string; a key the
 *    settings do not have, a value they cannot hold, and a value `clamped()` would change are each refused here. A K
 *    `music.ROW` is one of Music's own ([musicRow]), V a word that row shows in Settings (`music.viz=Bars`,
 *    `music.mm.viz=on`); a V with a space is written in double quotes (`music.viz="Mirror bars"`, [setArgs]);
 *  - `open NAME [/STEP]`: notches to Main's row NAME (a window's id, [SceneWorld.MAIN]), STEP apart ([OPEN_STEP_S] when
 *    absent), then `tap` at TIME — the number of notches is read from the glasses' list at the run; an `@` is the tap's;
 *  - `cut FILE LEN`: LEN seconds of the clip FILE (a path, from the run's `cuts=` folder) full-frame from TIME; nothing
 *    but a label at TIME may lie under it;
 *  - `label TEXT` · `label -` (no label from there);
 *  - `end`: the film's last instant; nothing may follow it.
 * The header line `height N` (no TIME) sets the shell's height (288/352/416/480) before the takes; the header line
 * `features 0xHEX` the DamageCaps features the model's glasses report (without it, [Film.FEATURES]: the installed
 * build's) — a take of an effect that needs bits the installed build lacks names the candidate image's. An unknown verb, a
 * time going backwards, a beat past the list, a NAME Main does not show, a cue under a cut are each a [SheetError] naming
 * the line: the run stops before it starts.
 */
internal object FilmSheet {
    class SheetError(message: String) : Exception(message)

    sealed interface Act
    /** One ring gesture: the input hook's record id ([eventId]) and the ring's stock message ([stock]). */
    data class Gesture(val word: String, val eventId: Int, val stock: Int) : Act
    data class SetKeys(val kv: List<Pair<String, JsonElement>>) : Act
    /** The taps and notches of `open`: Main's row [row] ([name]); the kth notch before the tap is due at [notchMs]`[k-1]`
     *  (film ms; no entry where it would lie before the film or the first beat). */
    data class Open(val name: String, val row: Int, val notchMs: List<Long>) : Act
    /** [lenMs] of the clip [file], full-frame. */
    data class Cut(val file: String, val lenMs: Long) : Act
    /** [text] null: `label -`. */
    data class Label(val text: String?) : Act
    data object End : Act

    /** One cue at [atMs] (film ms), from sheet line [line] ([source] its text without the comment); [rep] 1..N of a
     *  repeated gesture; [land]: its TIME carries `@`. */
    data class Cue(val line: Int, val atMs: Long, val act: Act, val source: String, val rep: Int = 1, val land: Boolean = false)

    /** [startMs]: the song time of film t = 0 (L, the logo's length). */
    data class Sheet(val height: Int?, val cues: List<Cue>, val endMs: Long, val beatsUsed: List<Pair<String, Double>>, val startMs: Long = 0,
                     /** The header's `features` (null: [Film.FEATURES]). */
                     val features: Int? = null) {
        /** A film time as the sheet writes it: seconds of the song. */
        fun songS(filmMs: Long): String = "%.3f".format(java.util.Locale.ROOT, (filmMs + startMs) / 1000.0)
    }
    /** `open`'s step without a /STEP: the spec's own example. */
    const val OPEN_STEP_S = 0.25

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

    /** `set music.…`: the keys, Music's stored rows ([MusicCore.ROWS]) by their record item, without its `glasses.`. */
    private val MUSIC: Map<String, StoredRow> = MusicCore.ROWS.associateBy { "music." + it.id.removePrefix("glasses.") }
    fun musicRow(key: String): StoredRow? = MUSIC[key]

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

    fun parse(text: String, beatsS: List<Double>, startMs: Long = 0): Sheet {
        var height: Int? = null
        var features: Int? = null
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
            if (toks[0] == "features") {
                if (cues.isNotEmpty() || features != null) err("the header `features` comes once, before every cue")
                val f = toks.getOrNull(1)?.takeIf { toks.size == 2 && it.startsWith("0x") }?.drop(2)?.toIntOrNull(16)
                    ?: err("`features 0xHEX` needs one hex word")
                features = f
                continue
            }
            if (endMs != null) err("a cue after `end`")
            fun beatAt(pos: Double, tok: String): Double {
                if (pos < 1.0 || pos > beatsS.size) err("$tok is past the beat list (${beatsS.size} beats)")
                return beatS(beatsS, pos).also { beatsUsed["b${fmt(pos)}"] = it }
            }
            val land = toks[0].startsWith("@")
            val timeTok = toks[0].removePrefix("@")
            val beatPos: Double? = if (timeTok.startsWith("b")) (timeTok.drop(1).toDoubleOrNull() ?: err("TIME '$timeTok' is not bN")) else null
            val atS = beatPos?.let { beatAt(it, timeTok) } ?: (timeTok.toDoubleOrNull()?.takeIf { it >= 0.0 } ?: err("TIME '$timeTok' is neither seconds nor bN"))
            val atMs = Math.round(atS * 1000) - startMs
            if (atMs < 0) err("${fmt(atS)} s lies under the logo, which ends at ${fmt(startMs / 1000.0)} s")
            if (atMs < lastLineMs) err("the time goes backwards (${fmt(atS)} s after ${fmt((lastLineMs + startMs) / 1000.0)} s)")
            lastLineMs = atMs
            val verb = toks.getOrNull(1) ?: err("a TIME with no verb")
            val args = toks.drop(2)
            if (land && verb !in GESTURES && verb != "open" && verb != "set") err("`@` is for an input (a gesture, `open`, `set`)")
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
                            stepB != null -> Math.round(beatAt(beatPos!! + k * stepB!!, "$timeTok + ${k}×${fmt(stepB!!)}b") * 1000) - startMs
                            else -> Math.round((atS + k * stepS!!) * 1000) - startMs
                        }
                        cues += Cue(n, tMs, Gesture(verb, eventId, stock), line, k + 1, land)
                    }
                }
                verb == "set" -> {
                    val setArgs = setArgs(line.substringAfter(verb))
                    if (setArgs.isEmpty()) err("`set` needs K=V")
                    val kv = setArgs.map { a ->
                        val k = a.substringBefore('=', "")
                        if (k.isEmpty() || '=' !in a) err("'$a' is not K=V")
                        val vText = a.substringAfter('=')
                        if (k.startsWith("music.")) {
                            val row = musicRow(k) ?: err("Music has no '$k' (its keys: ${MUSIC.keys.joinToString(" ")})")
                            val word = vText.removeSurrounding("\"")
                            return@map k to (row.options.firstOrNull { it.second == word }?.first
                                ?: err("'${row.label}' has no '$vText' (${row.options.joinToString(" ") { quoted(it.second) }})"))
                        }
                        // JSON where it is JSON (a number, true/false, an array, a quoted string); any other word is a string
                        // (the parser takes a bare word as an unquoted literal, which the settings' decoder then refuses)
                        val parsed = try { Json.parseToJsonElement(vText) } catch (e: Exception) { null }
                        val bare = parsed is JsonPrimitive && !parsed.isString && parsed.content !in setOf("true", "false", "null") &&
                            parsed.content.toDoubleOrNull() == null
                        val v: JsonElement = if (parsed == null || bare) JsonPrimitive(vText) else parsed
                        k to v
                    }
                    check(kv.filter { musicRow(it.first) == null })?.let { err(it) }
                    cues += Cue(n, atMs, SetKeys(kv), line, land = land)
                }
                verb == "open" -> {
                    val name = args.firstOrNull() ?: err("`open NAME [/STEP]` needs a NAME")
                    val row = SceneWorld.MAIN.indexOf(name)
                    if (row < 0) err("Main shows no '$name' (its rows: ${SceneWorld.MAIN.joinToString(" ")})")
                    val step = args.getOrNull(1)
                    if (args.size > 2 || step?.startsWith("/") == false) err("`open NAME [/STEP]` takes no more")
                    val inBeats = step?.endsWith("b") == true
                    if (inBeats && beatPos == null) err("a step in beats needs a beat TIME (bN)")
                    val by = if (step == null) OPEN_STEP_S else step.drop(1).removeSuffix("b").toDoubleOrNull()?.takeIf { it > 0 } ?: err("'$step' is not /SECONDS or /Kb")
                    val notches = (1 until SceneWorld.MAIN.size).mapNotNull { k ->
                        val s = if (!inBeats) atS - k * by else if (beatPos!! - k * by < 1.0) null else beatS(beatsS, beatPos - k * by)
                        s?.let { Math.round(it * 1000) - startMs }?.takeIf { it >= 0 }
                    }
                    cues += Cue(n, atMs, Open(name, row, notches), line, land = land)
                }
                verb == "cut" -> {
                    if (args.size < 2) err("`cut FILE LEN` needs both")
                    val len = args.last().toDoubleOrNull()?.takeIf { it > 0 } ?: err("'${args.last()}' is not a LEN in seconds")
                    cues += Cue(n, atMs, Cut(line.substringAfter(verb).trim().removeSuffix(args.last()).trim(), Math.round(len * 1000)), line)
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
                else -> err("unknown verb '$verb'")
            }
        }
        val end = endMs ?: throw SheetError("the sheet has no `end`")
        val sorted = cues.sortedBy { it.atMs }     // stable: a repeat lands among the later lines in time order
        sorted.firstOrNull { it.atMs > end }?.let { throw SheetError("line ${it.line} ('${it.source}'): its repeat ${it.rep} at ${fmt((it.atMs + startMs) / 1000.0)} s is after `end`") }
        for (cut in sorted) {
            val len = (cut.act as? Cut)?.lenMs ?: continue
            sorted.firstOrNull { it !== cut && it.atMs in cut.atMs until cut.atMs + len && !(it.act is Label && it.atMs == cut.atMs) }?.let {
                throw SheetError("line ${cut.line} ('${cut.source}'): it would cover line ${it.line} ('${it.source}') at ${fmt((it.atMs + startMs) / 1000.0)} s")
            }
        }
        return Sheet(height, sorted, end, beatsUsed.toList(), startMs, features)
    }

    /** A `set` line's K=V words after the verb: a V in double quotes is one word with its spaces (`music.viz="Mirror bars"`,
     *  `music.defaultMode="library random"`). */
    private fun setArgs(rest: String): List<String> = Regex("""[^\s=]*="[^"]*"|\S+""").findAll(rest).map { it.value }.toList()

    /** A row's word as a `set` line writes it: quoted where it has a space. */
    private fun quoted(word: String) = if (' ' in word) "\"$word\"" else word

    /** Null when every key of [kv] is a stored setting that holds its value unclamped; else why not. */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun check(kv: List<Pair<String, JsonElement>>): String? {
        val names = ShellSettings.serializer().descriptor.let { d -> (0 until d.elementsCount).map { d.getElementName(it) }.toSet() }
        kv.firstOrNull { it.first !in names }?.let { return "'${it.first}' is not a setting" }
        val s = try { apply(ShellSettings(), kv) } catch (e: Exception) { return "a value the settings cannot hold (${e.message?.lineSequence()?.firstOrNull()})" }
        return mismatch(s, kv)?.let { "refused: $it (clamped)" }
    }

    /** The time of beat [pos] (1-based, a fraction between its neighbours) in [beats]. */
    private fun beatS(beats: List<Double>, pos: Double): Double {
        val k = kotlin.math.floor(pos).toInt()
        return if (k >= beats.size) beats[k - 1] else beats[k - 1] + (pos - k) * (beats[k] - beats[k - 1])
    }

    fun fmt(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else "%.3f".format(java.util.Locale.ROOT, v).trimEnd('0')
}
