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

    /** [base], with every string it draws kept. */
    private class Kept(private val base: TextRasterizer) : TextRasterizer by base {
        val drawn = ArrayList<String>()
        override fun draw(surface: Gray8, x: Int, y: Int, text: String, font: FontSpec, level: Int) { drawn += text; base.draw(surface, x, y, text, font, level) }
    }

    /**
     * POP P7w: every source the product can put in a notice's header, collected from the code: the shell's own sources (each a
     * `"DAMAGE · $source"`: what `notifyInternal`, `notifyFromHost`, `raiseFault` and `raiseHostFault` are called with, a fault's
     * `source = "…"`, a window's id for its own notices, the record's `NOTICE_SOURCE` and `SOURCE` constants, the literal handles) and
     * the phone's error notices (the logged ERROR's tag, through `notifyInternal`). The record's `claude` is a window id's sibling: named.
     */
    /** POP P7w, the lead's FINDING (`POP-P7w-built.md`, said first): the phone's error notices (`ShellService.errorNotice`: a logged
     *  ERROR's tag as the source) whose tag does not fit the header alone in the silent form (200) at some size and badge — and two,
     *  `remote-transport` and `transport-server`, in the window form (248) at 130 % with `+10` or more queued. Ruling 7 raises there. */
    private val RAISED_TAGS = sortedSetOf("content-host", "feed-remote", "music-android", "music-enrich", "music-remote", "remote-transport",
        "tmux-remote", "torrents-remote", "transport-server")

    private fun sources(): Set<String> {
        var root = java.nio.file.Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (!Files.isDirectory(root.resolve("core/src/main/kotlin"))) root = root.parent ?: error("no core/src/main above ${System.getProperty("user.dir")}")
        val calls = Regex("""(?:notifyInternal|notifyFromHost|raiseFault|raiseHostFault)\(\s*"([^"$]+)"""")
        val named = Regex("""(?:source = |NOTICE_SOURCE = |const val SOURCE = |const val WINDOW = |"DAMAGE · )"([^"$]+)"""")
        val handle = Regex(""""DAMAGE · ([a-z]+)"""")
        val tags = Regex("""Log\.e\(\s*"([^"$]+)"""")
        val out = sortedSetOf("claude")
        for (dir in listOf("core/src/main/kotlin", "desktop/src/main/kotlin", "phone/src/main/kotlin")) Files.walk(root.resolve(dir)).use { files ->
            for (f in files.filter { it.toString().endsWith(".kt") }) {
                val t = Files.readString(f)
                for (re in listOf(calls, named, handle)) re.findAll(t).forEach { out += it.groupValues[1] }
                if (!dir.startsWith("desktop")) tags.findAll(t).forEach { out += it.groupValues[1] }     // the PC's logged errors are no notices
            }
        }
        out.removeAll { it.isBlank() || it.length > 40 || ' ' in it }        // a lyric's or a feed item's `source = "…"` is no notice's
        return out
    }

    /**
     * POP P7w (the lead's ruling 7; D200: `DAMAGE · cla▸ +1` on the glass): the header draws its source whole — `DAMAGE · <source>`
     * where that fits, `<source>` alone where it does not — beside the queue badge and the time, in every face, Font size and Font
     * style Global offers, in the window form (248) and the silent form (200), at the four heights, with no badge, `+1` and `+12`,
     * for every source the product can put there ([sources]). The pin: `DAMAGE · claude` with `+1` in Clear Sans at 100 % draws whole.
     * Red on the tree before it (`3737cc7e`): the handle was cut before a badge at the box's middle, a mark after it.
     */
    @Test
    fun theHeaderDrawsItsSourceWholeInEveryFont_P7w() {
        val srcs = sources()
        assertTrue(srcs.containsAll(listOf("claude", "compositor", "transport", "bastion", "health", "feed", "torrent", "tmux", "shell")), "the sources: $srcs")
        val kept = Kept(AwtText())
        val bad = ArrayList<String>()
        val alone = LinkedHashMap<String, MutableSet<String>>()     // the sources drawn alone, by face, size and form, with +1 at 480
        var pin: String? = null
        val fails = sortedMapOf<String, MutableSet<String>>()     // the sources that raise: by size, form (W 248, S 200) and badge
        everyFont(kept) { what, face, scale, _, s ->
            for (l in heights) for (silent in listOf(false, true)) for (q in listOf(0, 1, 12)) for (src in srcs) {
                val n = Notifications.Notice("DAMAGE · $src", "t", "One line", "23:59")
                val g = Gray8(640, 480)
                kept.drawn.clear()
                val form = "$what, ${if (silent) "silent" else "window"} form, height ${l.safe.h}, +$q, \"${n.source}\""
                try {
                    s.paint(g, l, silent, n, s.boxRect(n, 4, l, silent), focused = true, engine = false, graceStep = Notifications.GRACE_STEPS, scroll = 0, queued = q)
                } catch (e: IllegalStateException) {
                    // the lead's FINDING (POP-P7w-built.md): only a phone error notice's log tag may raise, never in the window
                    // form with a one-digit badge, and a raise is the "never cut" one
                    if (src !in RAISED_TAGS || (!silent && q < 10) || "a header is never cut" !in (e.message ?: "")) bad += "$form raises: ${e.message}"
                    fails.getOrPut(src) { sortedSetOf() } += "${Math.round(scale * 100)}% ${if (silent) "S" else "W"}+$q"
                    continue
                }
                val head = kept.drawn.firstOrNull()
                if (head != n.source && head != src) bad += "$form is drawn as \"$head\""
                if (src == "claude" && q == 1 && !silent && l.safe.h == 480 && face == "Clear Sans" && scale == 1.0 && what.endsWith("default")) pin = head
                if (q == 1 && l.safe.h == 480 && head == src)
                    alone.getOrPut("$face ${Math.round(scale * 100)} %, ${if (silent) "silent" else "window"} form") { sortedSetOf() } += src
            }
        }
        println("NoticeActionsTest: P7w, ${srcs.size} sources: $srcs")
        alone.forEach { (k, v) -> println("NoticeActionsTest: P7w, $k, +1: ${v.size} of ${srcs.size} drawn alone: $v") }
        fails.forEach { (k, v) -> println("NoticeActionsTest: P7w raises: \"$k\" at $v") }
        assertEquals("DAMAGE · claude", pin, "the pin: DAMAGE · claude with +1 at 100 % draws whole")
        assertTrue(bad.isEmpty(), "${bad.size} headers not drawn whole: ${bad.take(12).joinToString("; ")}")
        assertEquals(RAISED_TAGS, fails.keys.toSortedSet(), "the sources whose header raises somewhere (a new one, or one cured: the record follows)")
        // a source that does not fit even alone raises, as a row does: nothing is cut
        everyFont(kept) { what, _, _, _, s ->
            if (what != "Clear Sans 100 % default") return@everyFont
            val n = Notifications.Notice("DAMAGE · " + "w".repeat(60), "t", "One line", "23:59")
            val said = try { s.paint(Gray8(640, 480), heights[0], false, n, s.boxRect(n, 4, heights[0], false), true, false, Notifications.GRACE_STEPS, 0, 1); "drawn" }
                catch (e: IllegalStateException) { e.message ?: "" }
            assertTrue("a header is never cut" in said, "a header wider than its box raises: $said")
        }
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
