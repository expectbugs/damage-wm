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
    private fun everyFont(body: (what: String, face: String, scale: Double, style: String, s: NoticeSurface) -> Unit) {
        val awt = AwtText()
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
