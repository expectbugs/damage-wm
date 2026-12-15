package wm.damage.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import wm.damage.core.bastion.AlertDelivery
import wm.damage.core.bastion.AlertRecord
import wm.damage.core.bastion.AlertState
import wm.damage.core.bastion.Severity
import wm.damage.core.geom.Layout
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.shell.NoticeSurface
import wm.damage.core.app.NoticeAsk
import wm.damage.core.app.NoticeChoice
import wm.damage.core.shell.Notifications
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellSettings
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.text.Faces
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.SimTransport

/**
 * POP P3bF (D80 items 1 and 3; `bastion/AlertDelivery` names this class): the rows of a notice's box on the REAL rasterizer,
 * in every face, Font size and Font style Global offers — each through a real [Shell]'s own chrome text, so the chrome's
 * scale cap is the shell's. Every label and every answer a row shows fits the row (a wider one raises in the paint, and the
 * next tap then sends nothing); the box with its rows stays inside the content at the four heights, with the body's own
 * lines kept, and no ink leaves it.
 *
 * The desktop's text has no kerning and the phone's has: this is the model of the phone's widths, not a measurement of
 * them, and kerning as a rule takes pixels away. The margin the widest word leaves is printed, per face, at each size.
 *
 * Nothing leaves the test: each shell is built over the firmware model and never started, its store is in a temp directory,
 * it has no door and no phone.
 */
class NoticeActionsTest {

    private val alert = AlertRecord("grey_full", 3, Severity.NORMAL, 0L, AlertState.RAISED, 0L, "Grey tank nearly full", "88", 0, false)

    /** Every label a row shows, and every answer an action's row shows in its place. */
    private val labels = listOf(Notifications.OPEN, Notifications.DISMISS, AlertDelivery.ackAction(alert).label)
    private val answers = listOf(AlertDelivery.ACKED_WORDS, AlertDelivery.ENDED_WORDS, AlertDelivery.HOME_DOWN_WORDS,
        Notifications.NOT_HERE, Notifications.NOT_SENT)

    private val heights = ShellSettings.HEIGHTS.map { Layout(Rect(0, 0, 640, it)) }

    /** [body] with the surface of a shell whose Global Font, Font size and Font style are these, for every one there is. */
    private fun everyFont(awt: TextRasterizer = AwtText(), body: (what: String, face: String, scale: Double, style: String, s: NoticeSurface) -> Unit) {
        val tmp = Files.createTempDirectory("notice-actions")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            for (face in Faces.LABELS) for (scale in ShellSettings.SCALES) for (style in ShellSettings.STYLES) {
                val store = Persistence(tmp.resolve("$face-$scale-$style.json"))
                store.put("shell.settings", ShellSettings(fontFace = face, fontScale = scale, fontStyle = style).toJson())
                val shell = Shell(awt, SimTransport(GlassFirmwareSim(), scope, SimTransport.Timing(instant = true)), store, null, scope)
                assertEquals(Triple(face, scale, style), shell.settings.let { Triple(it.fontFace, it.fontScale, it.fontStyle) }, "the shell took the font")
                body("$face ${Math.round(scale * 100)} % $style", face, scale, style, shell.notifications.surface)
            }
        } finally { scope.cancel(); tmp.toFile().deleteRecursively() }
    }

    /** [base], with every string it draws kept: the words, their x and the font the base is asked for (the shell's text scales it). */
    private class Kept(private val base: TextRasterizer) : TextRasterizer by base {
        data class At(val text: String, val x: Int, val y: Int, val font: FontSpec)
        val drawn = ArrayList<At>()
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) { drawn += At(text, x, y, font); base.draw(surface, x, y, text, font, level) }
    }

    /**
     * POP P7w: every source the product can put in a notice's header, collected from the code: the shell's own sources (each a
     * `"DAMAGE · $source"`: what `notifyInternal`, `notifyFromHost`, `raiseFault` and `raiseHostFault` are called with, a fault's
     * `source = "…"`, a window's id for its own notices, the record's `NOTICE_SOURCE` and `SOURCE` constants, the literal handles) and
     * the phone's error notices (the logged ERROR's tag, through `notifyInternal`: written in the call or as the file's `const val TAG`). The record's `claude` is a window id's sibling: named.
     */
    private fun sources(): Set<String> {
        var root = java.nio.file.Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (!Files.isDirectory(root.resolve("core/src/main/kotlin"))) root = root.parent ?: error("no core/src/main above ${System.getProperty("user.dir")}")
        val calls = Regex("""(?:notifyInternal|notifyFromHost|raiseFault|raiseHostFault)\(\s*"([^"$]+)"""")
        val named = Regex("""(?:source = |NOTICE_SOURCE = |const val SOURCE = |const val WINDOW = |"DAMAGE · )"([^"$]+)"""")
        val handle = Regex(""""DAMAGE · ([a-z]+)"""")
        val tags = Regex("""Log\.e\(\s*"([^"$]+)"""")
        val tagConst = Regex("""const val TAG = "([^"$]+)"""")       // POP P7G (the P7w review's finding 3): `Log.e(TAG, …)`
        val out = sortedSetOf("claude")
        for (dir in listOf("core/src/main/kotlin", "desktop/src/main/kotlin", "phone/src/main/kotlin")) Files.walk(root.resolve(dir)).use { files ->
            for (f in files.filter { it.toString().endsWith(".kt") }) {
                val t = Files.readString(f)
                for (re in listOf(calls, named, handle)) re.findAll(t).forEach { out += it.groupValues[1] }
                if (!dir.startsWith("desktop")) for (re in listOf(tags, tagConst)) re.findAll(t).forEach { out += it.groupValues[1] }     // the PC's logged errors are no notices
            }
        }
        out.removeAll { it.isBlank() || it.length > 40 || ' ' in it }        // a lyric's or a feed item's `source = "…"` is no notice's
        return out
    }

    /**
     * POP P7wF (the lead's D249, in place of P7w's ruling 7, whose header raised where its source did not fit alone — nine of the
     * phone's error tags in the silent form, a loop error at each compose while such a notice was up): a notice's header NEVER
     * raises. The forms in order, the first that fits is drawn: (1) `DAMAGE · <source>`, the badge, the time; (2) `<source>`, the
     * badge, the time; (3) `<source>` and the badge at the right, the time giving way; (4) `<source>` cut to its longest prefix with
     * the mark (`Draw.fit`'s form; `DESIGN.md` §2.4 rule 3: a handle, whole in the Notifications window's row) and the badge.
     * For every source the product can put there ([sources]), in every face, Font size and Font style Global offers, in the window
     * form (248) and the silent form (200), with no badge, `+1`, `+12` and `+99`: no raise; the words, the badge and the time where
     * their form puts them, none under another; the form drawn is the first that fits — the rooms are the layout's: the words 8 px
     * in, the time 8 px in from the right, 6 px between the words, the badge and the time; a cut leaves 14 px for its mark, which
     * is inked. At 100 % every source is whole (forms 1–3) in both forms. The box is 248 or 200 wide at all four heights, so the
     * header is drawn at 480. P7w's pin holds: `DAMAGE · claude` with `+1` at 100 % draws whole. Red on `37782d78` (P7w's raise):
     * the nine tags raise. The sources that reach forms 3 and 4 are printed, by size and form.
     */
    @Test
    fun theHeaderDrawsTheFirstFormThatFitsAndNeverRaises_P7wF() {
        val srcs = sources()
        assertTrue(srcs.containsAll(listOf("claude", "compositor", "transport", "bastion", "health", "feed", "torrent", "tmux", "shell")), "the sources: $srcs")
        val awt = AwtText()
        val kept = Kept(awt)
        val l = heights.last()
        val time = "23:59"
        val bad = ArrayList<String>()
        val reached = sortedMapOf<String, MutableMap<String, MutableSet<String>>>()     // "115 % silent, form 3" -> source -> its badges
        var pin: String? = null
        var longCut: String? = null
        val raised = sortedSetOf<String>()                                              // the sources whose header raised anywhere
        everyFont(kept) { what, face, scale, _, s ->
            for (silent in listOf(false, true)) {
                val boxForm = if (silent) "silent" else "window"
                // the two fonts the header is drawn in, as the shell's text asks its rasterizer for them: read off a header of form 1
                val ref = Notifications.Notice("DAMAGE · x", "t", "One line", time)
                kept.drawn.clear()
                s.paint(Gray8(640, 480), l, silent, ref, s.boxRect(ref, 4, l, silent), true, false, Notifications.GRACE_STEPS, 0, 1)
                assertEquals(listOf("DAMAGE · x", "+1", time), kept.drawn.take(3).map { it.text }, "$what, $boxForm form: the reference header")
                val small = kept.drawn[0].font
                val tiny = kept.drawn[2].font
                fun w(t: String) = awt.measure(t, small)
                for (q in listOf(0, 1, 12, 99)) for (src in srcs + (if (what == "Clear Sans 100 % default") listOf("w".repeat(60)) else emptyList())) {
                    val n = Notifications.Notice("DAMAGE · $src", "t", "One line", time)
                    val full = s.fullRect(n, l, silent)
                    val g = Gray8(640, 480)
                    val form = "$what, $boxForm form, +$q, \"${n.source}\""
                    kept.drawn.clear()
                    try {
                        s.paint(g, l, silent, n, s.boxRect(n, 4, l, silent), focused = true, engine = false, graceStep = Notifications.GRACE_STEPS, scroll = 0, queued = q)
                    } catch (e: IllegalStateException) { bad += "$form raises: ${e.message}"; raised += src; continue }
                    // the layout's rooms: with the time (the badge left of it) and without (the badge at the right)
                    val x = full.x + 8
                    val badge = if (q > 0) "+$q" else null
                    val timeX = full.right - 8 - awt.measure(time, tiny)
                    val besideTime = badge?.let { timeX - 6 - awt.measure(it, tiny) }
                    val atRight = badge?.let { full.right - 8 - awt.measure(it, tiny) }
                    val withTime = (besideTime ?: timeX) - 6 - x
                    val without = (atRight?.let { it - 6 } ?: (full.right - 8)) - x
                    val want = when { w(n.source) <= withTime -> 1; w(src) <= withTime -> 2; w(src) <= without -> 3; else -> 4 }
                    val words = kept.drawn.first()
                    val timeAt = kept.drawn.firstOrNull { it.text == time && it.font == tiny }?.x
                    val badgeAt = badge?.let { b -> kept.drawn.firstOrNull { it.text == b && it.font == tiny }?.x }
                    val got = when {
                        timeAt != null && words.text == n.source -> 1
                        timeAt != null && words.text == src -> 2
                        timeAt == null && words.text == src -> 3
                        timeAt == null && src.startsWith(words.text) -> 4
                        else -> 0
                    }
                    if (got != want) { bad += "$form is drawn as form $got (\"${words.text}\", the time ${if (timeAt == null) "gone" else "at $timeAt"}), the first that fits is form $want"; continue }
                    // each where its form puts it (the paint's 4 px grid), none under another
                    val wantBadge = (if (want <= 2) besideTime else atRight)?.let { it / 4 * 4 }
                    if (words.x != x / 4 * 4 || badgeAt != wantBadge || timeAt != (if (want <= 2) timeX / 4 * 4 else null))
                        bad += "$form: the words at ${words.x}, the badge at $badgeAt, the time at $timeAt; the layout's ${x / 4 * 4}, $wantBadge, ${if (want <= 2) timeX / 4 * 4 else null}"
                    val wordsEnd = words.x + w(words.text) + (if (want == 4) 14 else 0)
                    val next = badgeAt ?: timeAt ?: full.right
                    if (wordsEnd > next || (badgeAt != null && timeAt != null && badgeAt + awt.measure(badge, tiny) > timeAt) || (timeAt ?: 0) + awt.measure(time, tiny) > full.right)
                        bad += "$form: the words end at $wordsEnd, the badge at $badgeAt, the time at $timeAt — one under another (the box ends at ${full.right})"
                    if (want == 4) {
                        // the cut: the longest prefix in the room less the mark's 14 px, and the mark inked in its place
                        val cp = words.text.length.let { k -> if (k < src.length) src.offsetByCodePoints(k, 1) else k }
                        if (w(words.text) > without - 14 || (cp > words.text.length && w(src.substring(0, cp)) <= without - 14))
                            bad += "$form: \"${words.text}\" is not the longest prefix in ${without - 14} px"
                        val mx = x + without - 10                               // Draw.fit's mark, on the words' rows above the rule
                        if ((words.y + 4 until words.y + 17).none { yy -> g[full.x + 1, yy] == 0 && (mx until mx + 6).any { xx -> g[xx, yy] != 0 } })
                            bad += "$form: the cut has no mark at x $mx"
                    }
                    if (src.length < 60 && want >= 3) reached.getOrPut("${Math.round(scale * 100)} % $boxForm, form $want") { sortedMapOf() }
                        .getOrPut(src) { sortedSetOf() } += if (q > 0) "+$q" else "no badge"
                    if (src.length < 60 && scale == 1.0 && want == 4) bad += "$form: at 100 % a source is cut (${w(src)} px, the room ${without - 14} with its mark)"
                    if (src == "claude" && q == 1 && !silent && face == "Clear Sans" && scale == 1.0 && what.endsWith("default")) pin = words.text
                    if (src.length == 60 && q == 1 && !silent) longCut = words.text
                }
            }
        }
        println("NoticeActionsTest: P7wF, ${srcs.size} sources: $srcs")
        reached.forEach { (k, v) -> println("NoticeActionsTest: P7wF, $k: ${v.entries.joinToString(", ") { (src, qs) -> "$src (${qs.joinToString(" ")})" }}") }
        assertTrue(bad.isEmpty(), "${bad.size} headers not as their form${if (raised.isEmpty()) "" else ", ${raised.size} sources raise: $raised"}: ${bad.take(12).joinToString("; ")}")
        assertEquals("DAMAGE · claude", pin, "the pin: DAMAGE · claude with +1 at 100 % draws whole")
        assertTrue(longCut != null && longCut!!.isNotEmpty() && longCut!!.length < 60, "a source wider than any box is cut with the mark: \"$longCut\"")
    }

    @Test
    fun everyLabelAndAnswerFitsItsRowInEveryFont_P3bF() {
        val bad = ArrayList<String>()
        val margins = LinkedHashMap<String, Pair<Int, String>>()      // the least room left, by face and size
        everyFont { what, face, scale, _, s ->
            for (l in heights) {
                val room = s.rowRoom(l)
                for (w in labels + answers) {
                    val px = s.rowWidth(w)
                    if (px > room) bad += "$what: \"$w\" is $px px, the row's room $room (height ${l.safe.h})"
                    val k = "$face ${Math.round(scale * 100)} %"
                    if (room - px < (margins[k]?.first ?: Int.MAX_VALUE)) margins[k] = (room - px) to "\"$w\" $px of $room px"
                }
            }
        }
        margins.forEach { (k, v) -> println("NoticeActionsTest: $k: the widest is ${v.second}, ${v.first} px left") }
        assertTrue(bad.isEmpty(), "${bad.size} do not fit, the paint raises on each: ${bad.distinctBy { it.substringBefore(" (height") }.joinToString("; ")}")
    }

    /**
     * POP P7n (his ruling 2026-12-12, "3 is good"): in every face, Font size and Font style Global offers, at the four heights, a
     * notice shows at least as many body lines as before P7c rounded its pitch up (the face's measured ink rounded DOWN to the grid,
     * floored at 24: three at Clear Sans 100 %), its box stays inside the bound the glasses' capture region gives
     * ([Layout.notificationMax]: `PopupPrograms`), each line it draws stands between its rules, and every box of the face — each line
     * count and the silent form — keeps one padding. Watched red on main's rule (the padding fixed at 12): Clear Sans 100 % showed 2.
     */
    @Test
    fun aNoticeShowsItsBodyLinesInEveryFontInsideTheBound_P7n() {
        val awt = AwtText()
        val kept = Kept(awt)
        val words = listOf("one", "two", "three", "four")
        val n = Notifications.Notice("SMS · MOM", "t", words.joinToString("\n"), "12:34")
        val table = sortedMapOf<String, MutableSet<String>>()
        val bad = ArrayList<String>()
        everyFont(kept) { what, face, scale, style, s ->
            for (l in heights) {
                val h = l.safe.h
                val box = s.fullRect(n, l, false)
                kept.drawn.clear()
                s.paint(Gray8(640, 480), l, false, n, box, true, false, Notifications.GRACE_STEPS, 0, 0)
                val body = kept.drawn.filter { it.text in words }
                assertTrue(body.isNotEmpty(), "$what, height $h: the body drew no line (${kept.drawn.map { it.text }})")
                val ink = awt.metrics(body.first().font).let { it.ascent + it.descent }
                val before = ((l.notificationMax.h - s.ruleOffset() - 16) / maxOf(24, ink / 2 * 2)).coerceIn(1, 3)
                table.getOrPut("$face ${Math.round(scale * 100)} %") { sortedSetOf() } += "${body.size} (ink $ink, pad ${s.bodyPad(l)}, box ${box.h})"
                if (body.size != s.maxLines(l)) bad += "$what, height $h: ${body.size} lines drawn, ${s.maxLines(l)} in sight"
                if (body.size < before) bad += "$what, height $h: ${body.size} body lines, $before before P7c"
                if (face == "Clear Sans" && scale == 1.0 && style == "default" && body.size != 3) bad += "$what, height $h: ${body.size} body lines, not 3"
                if (box.h > l.notificationMax.h) bad += "$what, height $h: the box is ${box.h} px, over the bound ${l.notificationMax.h}"
                for (b in body) if (b.y < box.y + s.ruleOffset() + 2 || b.y + ink > box.bottom - 2) bad += "$what, height $h: \"${b.text}\" at ${b.y}..${b.y + ink} outside the rules of $box"
                val pitch = s.windowBox(2, l).h - s.windowBox(1, l).h
                for (k in 1..s.maxLines(l)) if (s.windowBox(k, l).h - k * pitch != s.windowBox(1, l).h - pitch) bad += "$what: the $k-line box another padding"
                if (s.fullRect(n, l, true).h != s.windowBox(1, l).h) bad += "$what: the silent box ${s.fullRect(n, l, true).h} px, the one-line box ${s.windowBox(1, l).h}"
            }
        }
        table.forEach { (k, v) -> println("NoticeActionsTest P7n: $k: ${v.joinToString("; ")}") }
        assertTrue(bad.isEmpty(), "${bad.size}: ${bad.distinct().take(12).joinToString("; ")}")
    }

    /**
     * POP P7nF (`decisions.md` D269 item 2): an ask follows the notice's padding ([NoticeSurface.bodyPad]) — one rule for every
     * notice-style box of a face — so in every face, Font size and Font style Global offers, at the four heights, an ask with a long
     * body shows the body lines a plain notice shows, its rows go under them inside the content 4 px clear ([NoticeSurface.rowsCap]:
     * the bound), and its box is the box of its line count the engine's programs are laid out for. Printed per face and size: the
     * body lines after and before (P7n's head: an ask at the design's 12, computed from the same measured band and pitch) and the
     * row lines the box can show under them ([NoticeSurface.rowsCap]) per height, after and before. Watched red on P7n's head: two body lines at Clear Sans 100 %.
     */
    @Test
    fun anAskShowsTheNoticesBodyLinesInEveryFont_P7nF() {
        val n = Notifications.Notice("SMS · MOM", "t", "one\ntwo\nthree\nfour", "12:34",
            ask = NoticeAsk(listOf(NoticeChoice("y", "Yes"), NoticeChoice("n", "No"), NoticeChoice("l", "Later"))))
        val table = sortedMapOf<String, MutableSet<String>>()
        val bad = ArrayList<String>()
        everyFont { what, face, scale, _, s ->
            val rows = ArrayList<String>()
            for (l in heights) {
                val h = l.safe.h
                val w = s.wrapped(n, l)
                val inSight = minOf(w.rows.sumOf { it.size }, s.rowsCap(w, l))
                val body = s.linesFor(n, l, w) - inSight
                val pitch = s.windowBox(2, l).h - s.windowBox(1, l).h
                val before = ((l.notificationMax.h - s.ruleOffset() - 4 - NoticeSurface.PAD) / pitch).coerceIn(1, 3)
                val rowsBefore = maxOf(1, (l.content.h - 8 - s.ruleOffset() - 4 - NoticeSurface.PAD) / pitch - before)
                val box = s.fullRect(n, l, false)
                table.getOrPut("$face ${Math.round(scale * 100)} %") { sortedSetOf() } += "$body (before $before)"
                rows += "$h: ${s.rowsCap(w, l)} (before $rowsBefore)"
                if (body != s.maxLines(l)) bad += "$what, height $h: an ask shows $body body lines, a notice ${s.maxLines(l)}"
                if (body < before) bad += "$what, height $h: $body body lines, $before before"
                if (box != s.windowBox(s.linesFor(n, l, w), l)) bad += "$what, height $h: the ask's box $box is not the program's box"
                if (box.y < l.content.y + 4 || box.bottom > l.content.bottom - 4) bad += "$what, height $h: the box $box is not inside the content ${l.content} 4 px clear"
            }
            table.getOrPut("$face ${Math.round(scale * 100)} % row cap") { sortedSetOf() } += rows.joinToString(", ")
        }
        table.forEach { (k, v) -> println("NoticeActionsTest P7nF ask: $k: ${v.joinToString("; ")}") }
        assertTrue(bad.isEmpty(), "${bad.size}: ${bad.distinct().take(12).joinToString("; ")}")
    }

    @Test
    fun theBoxWithItsRowsStaysInTheContentWithTheBodysLinesKept_P3bF() {
        var tallest = 0 to ""
        everyFont { what, _, _, _, s ->
            for (l in heights) for (body in listOf("one", "one\ntwo", "one\ntwo\nthree", "one\ntwo\nthree\nfour\nfive")) {
                val h = l.safe.h
                val n = Notifications.Notice("DAMAGE · bastion", "grey_full", body, "14:32", gatedBy = "Bastion", actions = listOf(AlertDelivery.ackAction(alert)))
                val plain = n.copy(actions = emptyList())
                val inSight = minOf(body.lines().size, s.maxLines(l))
                assertEquals(s.linesFor(plain, l), inSight, "$what, height $h: the box without rows shows $inSight lines")
                assertEquals(inSight + 2, s.linesFor(n, l), "$what, height $h: the body keeps its $inSight lines and the two rows go under them")
                val box = s.fullRect(n, l, false)
                assertTrue(l.content.contains(box) && l.safe.contains(box), "$what: the box $box inside the content ${l.content} of height $h")
                if (box.h > tallest.first) tallest = box.h to "$what, height $h, ${inSight} lines and 2 rows: $box in ${l.content}"
                if (h == 288 && what == "Clear Sans 100 % default") println("NoticeActionsTest: $what at 288: content ${l.content.y}..${l.content.bottom}, $inSight line(s) and 2 rows: box ${box.y}..${box.bottom} (${box.h} px)")
                for (words in answers) for (row in 0..1) {
                    val g = Gray8(640, 480)
                    s.paint(g, l, false, n, box, focused = true, engine = false, graceStep = Notifications.GRACE_STEPS, scroll = 0, queued = 1,
                        rows = NoticeSurface.Rows(listOf(Notifications.DISMISS, words), row, booleanArrayOf(false, row == 0)))
                    var out = 0
                    for (y in 0 until g.h) for (x in 0 until g.w) if (g[x, y] != 0 && !(x in box.x until box.right && y in box.y until box.bottom)) out++
                    assertEquals(0, out, "$what, height $h, \"$words\": ink outside the box, which nothing sends")
                }
            }
        }
        println("NoticeActionsTest: the tallest box with rows is ${tallest.first} px — ${tallest.second}")
    }
}
